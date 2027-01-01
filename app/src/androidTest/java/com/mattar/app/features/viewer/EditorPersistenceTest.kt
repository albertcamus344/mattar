package com.mattar.app.features.viewer

import android.app.Application
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.viewer.viewport.DefaultContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.LiveCommitAttempt
import com.mattar.app.features.viewer.viewport.OrderedSaveResult
import com.mattar.app.features.viewer.viewport.commitPendingAndSave
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.model.PdfDocument
import com.mattar.app.pdf.AddTextRequest
import com.mattar.app.pdf.LivePdfGlyphSession
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.TextEditOutcome
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pipelines.FormatConverter
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class EditorPersistenceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    @Before
    fun verifyPageSize() {
        val expected = InstrumentationRegistry.getArguments().getString("mattarPageSize")?.toLong() ?: return
        assertEquals(expected, Os.sysconf(OsConstants._SC_PAGESIZE))
    }

    @Test
    fun encryptedPdfReturnsReadOnlyOutcomeAndPreservesItsBytes() {
        PDFBoxResourceLoader.init(app)
        val source = File.createTempFile("mattar-encrypted-", ".pdf", app.cacheDir)
        val backend = requireNotNull(RustPdfEditingBackend.tryCreate())
        try {
            PDDocument().use { pdf ->
                pdf.addPage(PDPage())
                val policy = StandardProtectionPolicy("test-owner", "test-user", AccessPermission())
                policy.encryptionKeyLength = 128
                pdf.protect(policy)
                pdf.save(source)
            }
            val original = source.readBytes()
            val request = AddTextRequest(0, "Text", 20f, 30f, 120f, 12f, 0xFF000000.toInt())
            assertTrue(backend.addTextOutcome(source, request) is TextEditOutcome.Unsupported)
            assertArrayEquals(original, source.readBytes())
        } finally {
            backend.close()
            source.delete()
        }
    }

    @Test
    fun pendingEditSurvivesFailedSaveThenPersistsAndCanBeUndone() = runBlocking {
        withEditor { vm, doc ->
            val before = doc.file.readBytes()
            val block = vm.editor.value.textBlocks.single()
            val correctedText = "Edited paragraph"
            val coordinator = DefaultContentEditingCoordinator(
                scope = this,
                textBlocksProvider = { vm.editor.value.textBlocks },
                onCommitText = { editedBlock, text, formatting, selection, operations ->
                    vm.applyTextEditAwait(
                        block = editedBlock,
                        newText = text,
                        fontScale = 1f,
                        color = formatting.color,
                        alignment = formatting.alignment,
                        bold = formatting.isBold,
                        italic = formatting.isItalic,
                        underline = formatting.isUnderline,
                        fontNameOverride = formatting.fontName,
                        selectionRange = selection,
                        inlineStyleOps = operations,
                    )
                },
            )
            coordinator.selectText(block, startInPlaceEditing = true)
            coordinator.updateLiveText(correctedText)

            // A nonempty directory at the destination makes replacement fail even on emulators
            // whose test user can otherwise write all app-owned files.
            val backup = File(doc.file.parentFile, "original.pdf")
            assertTrue(doc.file.renameTo(backup))
            val blocker = File(doc.file, "blocker")
            try {
                assertTrue(doc.file.mkdir())
                assertTrue(blocker.createNewFile())
                assertEquals(
                    OrderedSaveResult.SaveFailed,
                    commitPendingAndSave(coordinator, isDirty = { vm.editor.value.dirty }, saveDocument = vm::saveEditorAwait),
                )
                assertArrayEquals(before, backup.readBytes())
                assertTrue(vm.editor.value.dirty)
                assertTrue(vm.editor.value.canUndo)
                assertEquals(correctedText, reopenText(requireNotNull(vm.editor.value.workingFile)))
            } finally {
                if (blocker.exists()) assertTrue(blocker.delete())
                if (doc.file.isDirectory) assertTrue(doc.file.delete())
                assertTrue(backup.renameTo(doc.file))
            }

            assertEquals(
                OrderedSaveResult.Saved,
                commitPendingAndSave(coordinator, isDirty = { vm.editor.value.dirty }, saveDocument = vm::saveEditorAwait),
            )
            assertFalse(vm.editor.value.dirty)
            assertEquals(correctedText, reopenText(doc.file))
            val export = File(doc.file.parentFile, "editor.txt")
            val converter = FormatConverter(app, vm.rustBackend)
            assertEquals(correctedText, converter.exportToPlainText(doc.file, export, false).getOrThrow().readText().trim())
            val csv = converter.exportToCsv(doc.file, File(doc.file.parentFile, "editor.csv")).getOrThrow()
            assertEquals(correctedText, csv.readText().trim())
            val docx = converter.exportToDocx(doc.file, File(doc.file.parentFile, "editor.docx")).getOrThrow()
            ZipFile(docx).use { archive ->
                val document = archive.getInputStream(archive.getEntry("word/document.xml")).bufferedReader().use { it.readText() }
                assertTrue(document.contains(correctedText))
            }

            val version = vm.editor.value.version
            vm.undo()
            val undone = withTimeout(10_000) { vm.editor.first { it.version > version } }
            assertEquals(block.text, undone.textBlocks.single().text)
            assertFalse(undone.canUndo)
            assertTrue(vm.saveEditorAwait())
            assertEquals(block.text, reopenText(doc.file))
        }
    }

    @Test
    fun compiledPreviewMatchesTheCommittedReopenedPage() = runBlocking {
        withEditor { vm, _ ->
            val work = requireNotNull(vm.editor.value.workingFile)
            val viewer = requireNotNull(vm.editor.value.session)
            val block = vm.editor.value.textBlocks.single()
            val before = work.readBytes()
            LivePdfGlyphSession.open(work, block, requireNotNull(vm.rustBackend)).use { live ->
                val editedText = "Edited paragraph with a new ending"
                assertEquals(editedText, live.layoutText(editedText).text)
                val preview = live.compilePreviewPdf() as LivePdfGlyphSession.PreviewCompileResult.Compiled
                val bitmap = requireNotNull(viewer.renderMemoryPdfPage(preview.pdfBytes, preview.pageIndex, 720))
                live.markPreviewRendered(preview.contentRevision)
                val prepared = live.prepareCompiledCommitAwaitingPreview(
                    expectedText = editedText,
                    expectedFormatting = block.defaultFormatting(),
                    expectedInlineStyleOps = emptyList(),
                    expectedCaretIndex = editedText.length,
                ) as LiveCommitAttempt.Compiled
                val expectedBytes = when (val payload = prepared.payload) {
                    com.mattar.app.pdf.scene.CompiledSavePayload.NoChange -> before
                    is com.mattar.app.pdf.scene.CompiledSavePayload.FullDocument -> payload.pdfBytes
                    is com.mattar.app.pdf.scene.CompiledSavePayload.IncrementalDelta -> before + payload.deltaBytes
                }

                assertTrue(vm.applyCompiledTextEditAwait(block, work, prepared.payload, prepared.baseRevisionStamp))
                assertArrayEquals(expectedBytes, work.readBytes())
                PdfDocumentSession(app, work).use { reopened ->
                    val saved = requireNotNull(reopened.renderPage(0, 720))
                    assertTrue("The live edit and saved PDF rendered different pixels", bitmap.sameAs(saved))
                }
                bitmap.recycle()
                assertFalse(
                    vm.applyCompiledTextEditAwait(
                        block,
                        work,
                        com.mattar.app.pdf.scene.CompiledSavePayload.FullDocument(before),
                        prepared.baseRevisionStamp,
                    ),
                )
                assertArrayEquals(expectedBytes, work.readBytes())
            }
        }
    }

    @Test
    fun measuresWarmEditPreviewAndSaveOnDevice() = runBlocking {
        withEditor(appendCorpus = true) { vm, doc ->
            assertTrue(vm.editor.value.pageCount >= 50)
            val block = vm.editor.value.textBlocks.single { it.pageIndex == 0 }
            val backend = requireNotNull(vm.rustBackend)
            val typing = LivePdfGlyphSession.open(
                requireNotNull(vm.editor.value.workingFile), block, backend,
            ).use { live ->
                val viewer = requireNotNull(vm.editor.value.session)
                p95Millis { index ->
                    assertEquals("Edited paragraph $index", live.layoutText("Edited paragraph $index").text)
                    val preview = live.compilePreviewPdf() as LivePdfGlyphSession.PreviewCompileResult.Compiled
                    val bitmap = requireNotNull(viewer.renderMemoryPdfPage(preview.pdfBytes, preview.pageIndex, 720))
                    bitmap.recycle()
                }
            }
            val commitAndSave = p95Millis { index ->
                val state = vm.editor.value
                val work = requireNotNull(state.workingFile)
                val currentBlock = state.textBlocks.single { it.pageIndex == 0 }
                LivePdfGlyphSession.open(work, currentBlock, backend).use { live ->
                    val savedText = "Saved paragraph $index"
                    live.layoutText(savedText)
                    live.markPreviewRendered(live.contentRevision.value)
                    val prepared = live.prepareCompiledCommitAwaitingPreview(
                        expectedText = savedText,
                        expectedFormatting = currentBlock.defaultFormatting(),
                        expectedInlineStyleOps = emptyList(),
                        expectedCaretIndex = savedText.length,
                    ) as LiveCommitAttempt.Compiled
                    assertTrue(
                        vm.applyCompiledTextEditAwait(
                            currentBlock,
                            work,
                            prepared.payload,
                            prepared.baseRevisionStamp,
                        ),
                    )
                }
                assertTrue(vm.saveEditorAwait())
            }
            assertEquals("Saved paragraph 19", reopenText(doc.file))
            Log.i("MattarEditorTiming", "p95_ms typing_to_bitmap=$typing commit_and_save=$commitAndSave")
            assertTrue("Typing-to-bitmap p95 was $typing ms", typing <= 150.0)
            assertTrue("Commit-and-save p95 was $commitAndSave ms", commitAndSave <= 1_000.0)
        }
    }

    private suspend fun p95Millis(measure: suspend (Int) -> Unit): Double {
        val samples = List(20) { index ->
            val start = SystemClock.elapsedRealtimeNanos()
            measure(index)
            SystemClock.elapsedRealtimeNanos() - start
        }.sorted()
        return samples[18] / 1_000_000.0
    }

    private fun reopenText(file: File): String {
        val backend = requireNotNull(RustPdfEditingBackend.tryCreate())
        return try {
            backend.extractTextBlocksForPage(file, 0).single().text
        } finally {
            backend.close()
        }
    }

    private suspend fun withEditor(
        appendCorpus: Boolean = false,
        test: suspend (AppViewModel, PdfDocument) -> Unit,
    ) {
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "mattar-editor-").toFile()
        val source = File(directory, "editor.pdf")
        PDFBoxResourceLoader.init(app)
        PDDocument().use { pdf ->
            val page = PDPage()
            pdf.addPage(page)
            PDPageContentStream(pdf, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.newLineAtOffset(72f, 720f)
                stream.showText("Original paragraph")
                stream.endText()
            }
            if (appendCorpus) {
                repeat(49) { pageNum ->
                    val extraPage = PDPage()
                    pdf.addPage(extraPage)
                    PDPageContentStream(pdf, extraPage).use { stream ->
                        stream.beginText()
                        stream.setFont(PDType1Font.HELVETICA, 12f)
                        stream.newLineAtOffset(72f, 720f)
                        stream.showText("Additional page ${pageNum + 2}")
                        stream.endText()
                    }
                }
            }
            pdf.save(source)
        }
        val vm = AppViewModel(app)
        val doc = requireNotNull(vm.store.registerNewDocument(UUID.randomUUID().toString(), "Editor smoke.pdf", source))
        try {
            assertNotNull(vm.rustBackend)
            vm.openEditor(doc)
            withTimeout(10_000) { vm.editor.first { it.doc?.id == doc.id && !it.isLoading && it.session != null } }
            test(vm, doc)
        } finally {
            vm.closeEditor()
            withTimeout(10_000) { vm.editor.first { it.doc == null } }
            vm.store.deleteDocument(doc.id)
            directory.deleteRecursively()
        }
    }
}
