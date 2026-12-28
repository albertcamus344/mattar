package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfRect
import com.mattar.app.pdf.EditorMetadataLoader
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
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppViewModelProgressiveVectorHydrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
    }

    private class FakePdfNativeBackend(private val pageCount: Int) : PdfNativeBackend {
        override fun openDocument(file: File): PdfNativeDocument = object : PdfNativeDocument {
            override fun getPageCount(): Int = pageCount

            override fun readPageInfo(index: Int): PdfPageInfo =
                PdfPageInfo(index = index, widthPt = 595f, heightPt = 842f)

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

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument =
            throw UnsupportedOperationException("Not used in test")
    }

    private class CountingNativePdfSession(
        private val totalPages: Int,
        private val onListVectorNodes: (Int) -> Unit = {},
    ) : NativePdfSession {
        val vectorNodeCalls = CopyOnWriteArrayList<Int>()

        override fun pageCount(): Int = totalPages

        override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

        override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> {
            vectorNodeCalls.add(pageIndex)
            onListVectorNodes(pageIndex)
            return listOf(
                NativeVectorNode(
                    id = "vec_p$pageIndex",
                    pageIndex = pageIndex,
                    leftPt = 10f + pageIndex,
                    topPt = 20f,
                    rightPt = 110f + pageIndex,
                    bottomPt = 80f,
                    fillColorArgb = 0xFF0000FF.toInt(),
                    strokeColorArgb = null,
                    strokeWidthPt = 1f,
                ),
            )
        }

        override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult =
            throw UnsupportedOperationException("Not used in test")

        override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs =
            throw UnsupportedOperationException("Not used in test")

        override fun setSelection(
            pageIndex: Int,
            nodeId: String,
            caretIndex: Int,
            selectionStart: Int?,
            selectionEnd: Int?,
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

        override fun replaceText(
            pageIndex: Int,
            nodeId: String,
            newText: String,
            caretIndex: Int,
            selectionStart: Int?,
            selectionEnd: Int?,
            timestampMs: Long,
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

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
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

        override fun transformNode(
            pageIndex: Int,
            nodeId: String,
            dxPt: Float,
            dyPt: Float,
            scaleX: Float,
            scaleY: Float,
            timestampMs: Long,
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

        override fun deleteNode(
            pageIndex: Int,
            nodeId: String,
            timestampMs: Long,
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

        override fun recolorVectorNode(
            pageIndex: Int,
            nodeId: String,
            fillArgb: Int?,
            strokeArgb: Int?,
            strokeWidthPt: Float?,
            timestampMs: Long,
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

        override fun redactRegion(
            pageIndex: Int,
            rectPt: PdfRect,
            fillColorArgb: Int,
            timestampMs: Long,
        ): NativeRedactionResult = throw UnsupportedOperationException("Not used in test")

        override fun compileSave(mode: SaveMode): ByteArray = ByteArray(0)

        override fun close() {}
    }

    private fun buildBlankPdf(name: String, pageCount: Int): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            repeat(pageCount) { doc.addPage(PDPage(PDRectangle.A4)) }
            doc.save(file)
        }
        return file
    }

    private fun createNoOpMetadataLoader(onLoad: () -> Unit = {}): EditorMetadataLoader =
        EditorMetadataLoader(
            documentLoader = { file ->
                onLoad()
                PdfBoxMemory.load(file)
            },
            extractImages = { emptyList() },
            extractInk = { emptyList() },
            extractShapes = { emptyList() },
            extractStamps = { emptyList() },
            extractFormFields = { emptyList() },
        )

    private fun awaitCondition(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(15)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private fun createDocument(id: String, file: File, pageCount: Int): PdfDocument {
        val now = System.currentTimeMillis()
        return PdfDocument(
            id = id,
            name = file.name,
            filePath = file.absolutePath,
            pageCount = pageCount,
            sizeBytes = file.length(),
            addedAt = now,
            modifiedAt = now,
        )
    }

    @Test
    fun multiPageOpenExtractsOnlyInitialPageSynchronouslyAndReusesItDuringHydration() {
        val pageCount = 6
        val initialPage = 2
        val pdfFile = buildBlankPdf("multipage_vectors_6p.pdf", pageCount)
        val countingSession = CountingNativePdfSession(totalPages = pageCount)
        val hydrationEntered = CountDownLatch(1)
        val allowHydrationToProceed = CountDownLatch(1)

        val viewModel = AppViewModel(app)
        viewModel.rustBackendOverride = RustPdfEditingBackend(NativePdfSessionFactory { countingSession })
        viewModel.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = FakePdfNativeBackend(pageCount), textBackend = null)
        }
        val hydrationTimedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        viewModel.metadataLoader = createNoOpMetadataLoader {
            hydrationEntered.countDown()
            if (!allowHydrationToProceed.await(10, TimeUnit.SECONDS)) {
                hydrationTimedOut.set(true)
            }
        }

        val doc = createDocument("doc_multipage_vectors", pdfFile, pageCount)
        viewModel.openEditor(doc, initialPage = initialPage)

        // Wait until first-page display is published and hydration is paused before its vector loop.
        awaitCondition {
            val state = viewModel.editor.value
            !state.isLoading && state.session != null
        }
        assertTrue("Expected hydration job to start", hydrationEntered.await(10, TimeUnit.SECONDS))

        // Before hydration extracts remaining pages, only clampedInitialPage should have been queried (1 sync call, not P + 1).
        assertEquals(listOf(initialPage), countingSession.vectorNodeCalls.toList())
        assertEquals(listOf("vec_p$initialPage"), viewModel.editor.value.vectorBlocks.map { it.id })

        // Release background hydration and wait for it to finish.
        allowHydrationToProceed.countDown()
        awaitCondition { viewModel.hydrationJob?.isCompleted == true }
        assertTrue("Timed out waiting to release background hydration", !hydrationTimedOut.get())

        // Total calls must equal P (once per page, not 2P + 1), with ascending page order in EditorUiState.
        assertEquals(pageCount, countingSession.vectorNodeCalls.size)
        assertEquals((0 until pageCount).toList(), countingSession.vectorNodeCalls.sorted())
        assertEquals(
            (0 until pageCount).map { "vec_p$it" },
            viewModel.editor.value.vectorBlocks.map { it.id },
        )
        assertEquals(
            (0 until pageCount).toList(),
            viewModel.editor.value.vectorBlocks.map { it.pageIndex },
        )
    }

    @Test
    fun shortPdfExtractsAllPagesSynchronouslyWithoutLaunchingHydrationJob() {
        val pageCount = 3
        val pdfFile = buildBlankPdf("short_vectors_3p.pdf", pageCount)
        val countingSession = CountingNativePdfSession(totalPages = pageCount)

        val viewModel = AppViewModel(app)
        viewModel.rustBackendOverride = RustPdfEditingBackend(NativePdfSessionFactory { countingSession })
        viewModel.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = FakePdfNativeBackend(pageCount), textBackend = null)
        }
        viewModel.metadataLoader = createNoOpMetadataLoader()

        val doc = createDocument("doc_short_vectors", pdfFile, pageCount)
        viewModel.openEditor(doc, initialPage = 1)

        awaitCondition {
            val state = viewModel.editor.value
            !state.isLoading && state.session != null
        }

        assertNull("Short PDFs (<= 3 pages) must not launch background hydration", viewModel.hydrationJob)
        assertEquals(listOf(0, 1, 2), countingSession.vectorNodeCalls.toList())
        assertEquals(listOf("vec_p0", "vec_p1", "vec_p2"), viewModel.editor.value.vectorBlocks.map { it.id })
    }

    @Test
    fun cancelingHydrationMidLoopStopsRemainingVectorExtractionCalls() {
        val pageCount = 8
        val pdfFile = buildBlankPdf("cancel_hydration_8p.pdf", pageCount)
        val reachedPage1InHydration = CountDownLatch(1)
        val allowPage1ToFinish = CountDownLatch(1)

        val countingSession = CountingNativePdfSession(
            totalPages = pageCount,
            onListVectorNodes = { pageIndex ->
                if (pageIndex == 1) {
                    reachedPage1InHydration.countDown()
                    allowPage1ToFinish.await(10, TimeUnit.SECONDS)
                }
            },
        )

        val viewModel = AppViewModel(app)
        viewModel.rustBackendOverride = RustPdfEditingBackend(NativePdfSessionFactory { countingSession })
        viewModel.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = FakePdfNativeBackend(pageCount), textBackend = null)
        }
        viewModel.metadataLoader = createNoOpMetadataLoader()

        val doc = createDocument("doc_cancel_hydration", pdfFile, pageCount)
        viewModel.openEditor(doc, initialPage = 0)

        assertTrue(
            "Timed out waiting for hydration to reach page 1",
            reachedPage1InHydration.await(10, TimeUnit.SECONDS),
        )
        awaitCondition { viewModel.hydrationJob != null }
        val job = viewModel.hydrationJob!!

        // Close editor while page 1 is in flight so hydrationJob is cancelled before page 2.
        viewModel.closeEditor()
        awaitCondition { job.isCancelled }
        allowPage1ToFinish.countDown()
        awaitCondition { job.isCompleted }

        assertEquals(
            "Only synchronous page 0 and in-flight page 1 should have been queried before cancellation halted the loop",
            listOf(0, 1),
            countingSession.vectorNodeCalls.toList(),
        )
    }
}
