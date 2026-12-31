package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.DocumentMetadata
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.WatermarkConfig
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReadModeEditProtectionTest {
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
                cs.showText("Read mode protection test")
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

    private fun openInReadMode(pdfFile: File): AppViewModel {
        val viewModel = AppViewModel(app)
        runBlocking {
            kotlinx.coroutines.withTimeout(10_000L) { viewModel.libraryLoaded.first { it } }
        }
        val fakeBackend = FakePdfBackend()
        viewModel.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = fakeBackend, textBackend = null)
        }
        val now = System.currentTimeMillis()
        val doc = PdfDocument(
            id = "doc_read_guard_${System.nanoTime()}",
            name = pdfFile.name,
            filePath = pdfFile.absolutePath,
            pageCount = 1,
            sizeBytes = pdfFile.length(),
            addedAt = now,
            modifiedAt = now,
        )
        viewModel.openEditor(doc, mode = EditorMode.Read)
        awaitCondition {
            val s = viewModel.editor.value
            !s.isLoading && s.session != null && s.workingFile != null
        }
        assertEquals(EditorMode.Read, viewModel.editor.value.mode)
        assertFalse(viewModel.editor.value.dirty)
        return viewModel
    }

    @Test
    fun readModeHighlight_transitionsToAnnotateAndMarksDirty() {
        val vm = openInReadMode(buildSinglePagePdf("highlight.pdf"))
        val startVersion = vm.editor.value.version

        vm.addHighlights(
            listOf(
                PdfHighlightAnnotation(
                    id = "hl-1",
                    pageIndex = 0,
                    x = 72f,
                    y = 90f,
                    width = 120f,
                    height = 18f,
                    color = 0xFFFFEB3B.toInt(),
                ),
            ),
        )

        awaitCondition { vm.editor.value.version > startVersion }
        assertEquals(EditorMode.Annotate, vm.editor.value.mode)
        assertTrue(vm.editor.value.dirty)
        assertTrue(vm.editor.value.canUndo)
        vm.closeEditor()
    }

    @Test
    fun readModeNoteMutation_transitionsToAnnotateAndMarksDirty() {
        val vm = openInReadMode(buildSinglePagePdf("note.pdf"))
        val startVersion = vm.editor.value.version

        vm.addNoteAnnotation(
            PdfNoteAnnotation(
                id = "note-1",
                pageIndex = 0,
                x = 100f,
                y = 120f,
                contents = "Review this section",
                color = 0xFFFFF59D.toInt(),
            ),
        )

        awaitCondition { vm.editor.value.version > startVersion }
        assertEquals(EditorMode.Annotate, vm.editor.value.mode)
        assertTrue(vm.editor.value.dirty)
        vm.closeEditor()
    }

    @Test
    fun readModePageRotateWatermarkAndMetadata_transitionToEditAndMarkDirty() {
        val vmRotate = openInReadMode(buildSinglePagePdf("rotate.pdf"))
        val rotateStartVersion = vmRotate.editor.value.version
        vmRotate.rotatePage(0, 90)
        awaitCondition { vmRotate.editor.value.version > rotateStartVersion }
        assertEquals(EditorMode.Edit, vmRotate.editor.value.mode)
        assertTrue(vmRotate.editor.value.dirty)
        vmRotate.closeEditor()

        val vmWatermark = openInReadMode(buildSinglePagePdf("watermark.pdf"))
        val watermarkStartVersion = vmWatermark.editor.value.version
        vmWatermark.addWatermark(WatermarkConfig(text = "CONFIDENTIAL"))
        awaitCondition { vmWatermark.editor.value.version > watermarkStartVersion }
        assertEquals(EditorMode.Edit, vmWatermark.editor.value.mode)
        assertTrue(vmWatermark.editor.value.dirty)
        vmWatermark.closeEditor()

        val vmMetadata = openInReadMode(buildSinglePagePdf("metadata.pdf"))
        val metadataStartVersion = vmMetadata.editor.value.version
        vmMetadata.updateMetadata(DocumentMetadata(title = "Updated Title"))
        awaitCondition { vmMetadata.editor.value.version > metadataStartVersion }
        assertEquals(EditorMode.Edit, vmMetadata.editor.value.mode)
        assertTrue(vmMetadata.editor.value.dirty)
        vmMetadata.closeEditor()
    }

    @Test
    fun readModeFailedMutation_keepsReadModeAndCleanState() = runBlocking {
        val vm = openInReadMode(buildSinglePagePdf("failed_move.pdf"))
        val failureMessage = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            kotlinx.coroutines.withTimeout(10_000L) { vm.snackbarEvents.first().message }
        }
        vm.movePage(0, 99)
        assertEquals("That edit couldn't be applied", failureMessage.await())
        assertEquals(EditorMode.Read, vm.editor.value.mode)
        assertFalse(vm.editor.value.dirty)
        vm.closeEditor()
    }
}
