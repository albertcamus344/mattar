package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.SafeFilePaths
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfRect
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.mattar.app.pdf.scene.NativeLayerPreviewPdfs
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.NativeRedactionResult
import com.mattar.app.pdf.scene.NativeTextNode
import com.mattar.app.pdf.scene.NativeVectorNode
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pdf.scene.SaveMode
import com.mattar.app.pdf.scene.SceneMutationResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppViewModelSnapshotTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        File(app.filesDir, "snapshots").deleteRecursively()
    }

    private class FakePdfBackend : PdfNativeBackend {
        override fun openDocument(file: File): PdfNativeDocument {
            val pageInfos = PdfBoxMemory.withDocument(file, emptyList()) { doc ->
                (0 until doc.numberOfPages).map { idx ->
                    val page = doc.getPage(idx)
                    val crop = page.cropBox ?: page.mediaBox
                    PdfPageInfo(index = idx, widthPt = crop.width, heightPt = crop.height)
                }
            }
            return object : PdfNativeDocument {
                override fun getPageCount(): Int = pageInfos.size

                override fun readPageInfo(index: Int): PdfPageInfo = pageInfos[index]

                override fun renderPageBitmap(
                    index: Int,
                    bitmap: Bitmap,
                    renderWidth: Int,
                    renderHeight: Int,
                    renderAnnot: Boolean,
                    backgroundColor: Int,
                ) {
                    bitmap.eraseColor(Color.WHITE)
                }

                override fun close() {}
            }
        }

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument {
            throw UnsupportedOperationException("Not used in test")
        }
    }

    private fun buildSinglePagePdf(name: String): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("Snapshot test page")
                cs.endText()
            }
            doc.save(file)
        }
        return file
    }

    private fun awaitCondition(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private fun fileKeyOf(file: File): Any? =
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java).fileKey()

    private fun openTestViewModel(pdfFile: File): AppViewModel {
        val viewModel = AppViewModel(app)
        runBlocking { viewModel.libraryLoaded.first { it } }
        val fakeBackend = FakePdfBackend()
        viewModel.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = fakeBackend, textBackend = null)
        }
        val now = System.currentTimeMillis()
        val doc = PdfDocument(
            id = "doc_snapshot_test_${System.nanoTime()}",
            name = pdfFile.name,
            filePath = pdfFile.absolutePath,
            pageCount = 1,
            sizeBytes = pdfFile.length(),
            addedAt = now,
            modifiedAt = now,
        )
        viewModel.openEditor(doc)
        awaitCondition {
            val s = viewModel.editor.value
            !s.isLoading && s.session != null && s.workingFile != null
        }
        return viewModel
    }

    @Test
    fun nonTextEditCreatesHardlinkedBeforeSnapshotAndLazyAfterSnapshotWithAtomicUndoRedo() {
        val pdfFile = buildSinglePagePdf("non_text_snapshot.pdf")
        val viewModel = openTestViewModel(pdfFile)
        val docId = requireNotNull(viewModel.editor.value.doc).id
        val snapshotDir = File(File(app.filesDir, "snapshots"), SafeFilePaths.sanitizeFileSegment(docId, "doc"))
        val workingFile = viewModel.editor.value.workingFile!!

        val preEditBytes = workingFile.readBytes()
        val preEditKey = fileKeyOf(workingFile)
        assertNotNull(preEditKey)

        val versionBefore = viewModel.editor.value.version
        viewModel.addInkAnnotation(
            PdfInkAnnotation(
                id = "ink_snap_1",
                pageIndex = 0,
                paths = listOf(
                    InkPath(
                        points = listOf(InkPoint(50f, 100f), InkPoint(160f, 220f)),
                        color = 0xFF1D4ED8.toInt(),
                        strokeWidth = 3f,
                    ),
                ),
            ),
        )
        awaitCondition { viewModel.editor.value.version == versionBefore + 1 }

        val beforeFiles = snapshotDir.listFiles { f -> f.name.startsWith("snapshot_before_") }.orEmpty()
        val afterFiles = snapshotDir.listFiles { f -> f.name.startsWith("snapshot_after_") }.orEmpty()
        assertEquals("Non-text edit must create exactly one before-snapshot", 1, beforeFiles.size)
        assertEquals("Non-text edit must not create an eager after-snapshot", 0, afterFiles.size)

        val beforeSnapshot = beforeFiles.single()
        assertEquals(
            "before-snapshot must share the pre-edit inode of working.pdf",
            preEditKey,
            fileKeyOf(beforeSnapshot),
        )
        assertArrayEquals("before-snapshot bytes must remain intact after mutation", preEditBytes, beforeSnapshot.readBytes())

        val postEditBytes = workingFile.readBytes()
        val postEditKey = fileKeyOf(workingFile)
        assertNotEquals("Mutator must replace working.pdf with a new inode", preEditKey, postEditKey)
        assertFalse("Post-edit PDF bytes should differ from pre-edit bytes", preEditBytes.contentEquals(postEditBytes))

        // Undo must capture after-snapshot lazily and restore pre-edit bytes atomically.
        val versionBeforeUndo = viewModel.editor.value.version
        viewModel.undo()
        awaitCondition { viewModel.editor.value.version == versionBeforeUndo + 1 }

        val lazyAfterFiles = snapshotDir.listFiles { f -> f.name.startsWith("snapshot_after_") }.orEmpty()
        assertEquals("Undo must lazily create after-snapshot", 1, lazyAfterFiles.size)
        val afterSnapshot = lazyAfterFiles.single()
        assertEquals("Lazy after-snapshot must share post-edit inode", postEditKey, fileKeyOf(afterSnapshot))
        assertArrayEquals("Lazy after-snapshot must preserve post-edit bytes", postEditBytes, afterSnapshot.readBytes())
        assertArrayEquals("Undo must restore exact pre-edit bytes", preEditBytes, workingFile.readBytes())
        assertEquals("Undo must restore working.pdf atomically via before-snapshot inode", preEditKey, fileKeyOf(workingFile))
        assertArrayEquals("before-snapshot must remain intact after undo", preEditBytes, beforeSnapshot.readBytes())

        // Redo must restore post-edit bytes atomically without mutating either snapshot.
        val versionBeforeRedo = viewModel.editor.value.version
        viewModel.redo()
        awaitCondition { viewModel.editor.value.version == versionBeforeRedo + 1 }

        assertArrayEquals("Redo must restore exact post-edit bytes", postEditBytes, workingFile.readBytes())
        assertEquals("Redo must restore working.pdf atomically via after-snapshot inode", postEditKey, fileKeyOf(workingFile))
        assertArrayEquals("before-snapshot must remain intact after redo", preEditBytes, beforeSnapshot.readBytes())
        assertArrayEquals("after-snapshot must remain intact after redo", postEditBytes, afterSnapshot.readBytes())

        viewModel.closeEditor()
        runBlocking { viewModel.deferredMaintenanceJob?.join() }
    }

    @Test
    fun failedEditRollsBackWorkingPdfAndCleansUpTempBeforeSnapshot() {
        val pdfFile = buildSinglePagePdf("rollback_snapshot.pdf")
        val viewModel = openTestViewModel(pdfFile)
        val snapshotDir = File(app.filesDir, "snapshots")
        val workingFile = viewModel.editor.value.workingFile!!

        val preEditBytes = workingFile.readBytes()
        val preEditKey = fileKeyOf(workingFile)

        // Deleting the only page in a 1-page PDF fails inside mutate and triggers rollback.
        val failureMessage = runBlocking {
            val messageDeferred = async(Dispatchers.Unconfined) {
                withTimeout(10_000L) { viewModel.snackbarEvents.first().message }
            }
            viewModel.deletePage(0)
            messageDeferred.await()
        }
        assertTrue("Expected failure message on rollback", failureMessage.isNotBlank())

        assertArrayEquals("Failed edit must roll back working.pdf bytes", preEditBytes, workingFile.readBytes())
        assertEquals("Rollback via movePdfRevision must restore pre-edit inode", preEditKey, fileKeyOf(workingFile))
        val leakedSnapshots = snapshotDir.listFiles { f -> f.name.startsWith("snapshot_") }.orEmpty()
        assertTrue("Failed edit must not leave snapshot files behind", leakedSnapshots.isEmpty())
        assertFalse(viewModel.editor.value.canUndo)

        viewModel.closeEditor()
        runBlocking { viewModel.deferredMaintenanceJob?.join() }
    }

    @Test
    fun savingAfterRedactAreaClearsUndoAndPurgesSnapshotFiles() {
        val pdfFile = buildSinglePagePdf("redaction_purge_snapshot.pdf")
        val viewModel = openTestViewModel(pdfFile)
        val snapshotDir = File(app.filesDir, "snapshots")

        val redactedPdf = buildSinglePagePdf("redacted_output.pdf")
        val redactedBytes = redactedPdf.readBytes()
        viewModel.rustBackendOverride = RustPdfEditingBackend(
            NativePdfSessionFactory {
                object : NativePdfSession {
                    override fun pageCount(): Int = 1

                    override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

                    override fun promoteNode(pageIndex: Int, nodeId: String) =
                        SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(redactedBytes, null)

                    override fun setSelection(
                        pageIndex: Int,
                        nodeId: String,
                        caretIndex: Int,
                        selectionStart: Int?,
                        selectionEnd: Int?,
                    ) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun replaceText(
                        pageIndex: Int,
                        nodeId: String,
                        newText: String,
                        caretIndex: Int,
                        selectionStart: Int?,
                        selectionEnd: Int?,
                        timestampMs: Long,
                    ) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun applyInlineStyle(
                        pageIndex: Int,
                        nodeId: String,
                        startChar: Int,
                        endChar: Int,
                        bold: Boolean?,
                        italic: Boolean?,
                        underline: Boolean?,
                        colorArgb: Int?,
                        fontSizePt: Float?,
                        timestampMs: Long,
                        strikethrough: Boolean?,
                        fontFamily: String?,
                        highlightColorArgb: Int?,
                        clearHighlight: Boolean,
                        charSpacingPt: Float?,
                        leadingPt: Float?,
                    ) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun transformNode(
                        pageIndex: Int,
                        nodeId: String,
                        dxPt: Float,
                        dyPt: Float,
                        scaleX: Float,
                        scaleY: Float,
                        timestampMs: Long,
                    ) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                        SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

                    override fun recolorVectorNode(
                        pageIndex: Int,
                        nodeId: String,
                        fillArgb: Int?,
                        strokeArgb: Int?,
                        strokeWidthPt: Float?,
                        timestampMs: Long,
                    ) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun redactRegion(
                        pageIndex: Int,
                        rectPt: PdfRect,
                        fillColorArgb: Int,
                        timestampMs: Long,
                    ) = NativeRedactionResult(
                        mutation = SceneMutationResult(1, pageIndex, 1, null, true, false, true),
                        strippedNodeCount = 1,
                    )

                    override fun compileSave(mode: SaveMode): ByteArray = redactedBytes

                    override fun close() = Unit
                }
            },
        )

        val versionBefore = viewModel.editor.value.version
        viewModel.redactArea(0, RectF(10f, 10f, 100f, 40f))
        awaitCondition { viewModel.editor.value.version == versionBefore + 1 }

        val docId = requireNotNull(viewModel.editor.value.doc).id
        val docSnapshotDir = File(snapshotDir, SafeFilePaths.sanitizeFileSegment(docId, "doc"))
        assertTrue("Redaction should be undoable before saving", viewModel.editor.value.canUndo)
        val beforeSaveSnapshots = docSnapshotDir.listFiles { f -> f.name.startsWith("snapshot_before_") }.orEmpty()
        assertEquals("Redaction edit should create a before-snapshot prior to save", 1, beforeSaveSnapshots.size)

        val saved = runBlocking { viewModel.saveEditorAwait(silent = true) }
        assertTrue("Save after redaction should succeed", saved)
        assertFalse("canUndo must be false after saving a redacted document", viewModel.editor.value.canUndo)
        assertFalse("canRedo must be false after saving a redacted document", viewModel.editor.value.canRedo)
        val remainingSnapshots = docSnapshotDir.listFiles { f -> f.name.startsWith("snapshot_before_") }.orEmpty()
        assertTrue("All snapshot_before_*.pdf files must be purged on save after redaction", remainingSnapshots.isEmpty())
        assertTrue("docSnapshotDir must be empty after redaction save purge", docSnapshotDir.listFiles().orEmpty().isEmpty())

        viewModel.closeEditor()
        runBlocking { viewModel.deferredMaintenanceJob?.join() }
    }

    @Test
    fun startupCleanupRemovesOrphanedSnapshotsWhenHasUnsavedChangesIsFalse() {
        val snapshotDir = File(app.filesDir, "snapshots").apply { mkdirs() }
        val orphanSnapshot = File(snapshotDir, "snapshot_before_orphan.pdf").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val journalFile = File(snapshotDir, "journal.json").apply {
            writeText(
                """
                {
                  "updatedAt": 1700000000000,
                  "hasUnsavedChanges": false,
                  "documentId": "doc_old",
                  "workingPdfPath": "/tmp/nonexistent.pdf",
                  "undoCount": 1,
                  "undoStack": [{"id": "orphan", "label": "Area redacted", "pageIndex": 0, "timestamp": 1700000000000}],
                  "redoStack": []
                }
                """.trimIndent(),
            )
        }
        val legacySnapshotDir = File(app.cacheDir, "snapshots").apply { mkdirs() }
        val legacyOrphan = File(legacySnapshotDir, "snapshot_before_legacy.pdf").apply {
            writeBytes(byteArrayOf(5, 6, 7, 8))
        }

        val viewModel = AppViewModel(app)
        runBlocking {
            viewModel.libraryLoaded.first { it }
            viewModel.deferredMaintenanceJob?.join()
        }

        assertFalse("Orphaned snapshot in filesDir/snapshots must be removed on startup", orphanSnapshot.exists())
        assertFalse("Stale journal.json with hasUnsavedChanges=false must be removed on startup", journalFile.exists())
        assertFalse("Legacy orphaned snapshot in cacheDir/snapshots must be removed on startup", legacyOrphan.exists())
    }
}
