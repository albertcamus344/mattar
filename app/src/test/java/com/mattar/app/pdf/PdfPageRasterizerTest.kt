package com.mattar.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pipelines.ExportImageFormat
import com.mattar.app.pipelines.FormatConverter
import com.mattar.app.pipelines.OcrEngine
import com.mattar.app.pipelines.OcrLineBox
import com.mattar.app.pipelines.OcrPipeline
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfPageRasterizerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
    }

    private data class RecordedRenderCall(
        val pageIndex: Int,
        val renderWidth: Int,
        val renderHeight: Int,
        val renderAnnot: Boolean,
        val backgroundColor: Int,
    )

    private class FakeNativeBackend(
        private val pageInfos: List<PdfPageInfo>,
    ) : PdfNativeBackend {
        val openCalls = AtomicInteger(0)
        val closeCalls = AtomicInteger(0)
        var lastPassword: String? = null
        val renderCalls = mutableListOf<RecordedRenderCall>()

        override fun openDocument(file: File): PdfNativeDocument = openDocument(file, null)

        override fun openDocument(file: File, password: String?): PdfNativeDocument {
            openCalls.incrementAndGet()
            lastPassword = password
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
                    renderCalls.add(
                        RecordedRenderCall(
                            pageIndex = index,
                            renderWidth = renderWidth,
                            renderHeight = renderHeight,
                            renderAnnot = renderAnnot,
                            backgroundColor = backgroundColor,
                        ),
                    )
                    Canvas(bitmap).drawColor(Color.rgb(240, 240, 240))
                }

                override fun close() {
                    closeCalls.incrementAndGet()
                }
            }
        }

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument =
            throw UnsupportedOperationException()
    }

    private fun createBlankPdf(name: String, pageCount: Int, rotation: Int = 0): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            repeat(pageCount) {
                val page = PDPage(PDRectangle.LETTER).apply {
                    this.rotation = rotation
                }
                doc.addPage(page)
            }
            doc.save(file)
        }
        return file
    }

    @Test
    fun computeAlignedRenderDimensions_enforces4PxAlignmentAndBounds() {
        // US Letter 612x792 at 300 DPI -> 2550x3300 -> 4px aligned width 2552.
        val export300 = PdfPageRasterizer.computeAlignedRenderDimensions(
            pageWidthPt = 612f,
            pageHeightPt = 792f,
            requestedScale = 300f / 72f,
            maxWidthPx = PdfBoxRenderBounds.EXPORT_MAX_WIDTH,
            maxHeightPx = PdfBoxRenderBounds.EXPORT_MAX_HEIGHT,
            maxPixels = PdfBoxRenderBounds.EXPORT_MAX_PIXELS,
        )
        assertNotNull(export300)
        val (w300, h300) = export300!!
        assertEquals(0, w300 % 4)
        assertTrue(w300 in 2548..2556)
        assertTrue(h300 in 3296..3308)
        assertTrue(w300.toLong() * h300.toLong() <= PdfBoxRenderBounds.EXPORT_MAX_PIXELS)

        // Malformed oversized MediaBox must be clamped strictly within EXPORT_MAX_*.
        val oversized = PdfPageRasterizer.computeAlignedRenderDimensions(
            pageWidthPt = 50_000f,
            pageHeightPt = 50_000f,
            requestedScale = 4f,
            maxWidthPx = PdfBoxRenderBounds.EXPORT_MAX_WIDTH,
            maxHeightPx = PdfBoxRenderBounds.EXPORT_MAX_HEIGHT,
            maxPixels = PdfBoxRenderBounds.EXPORT_MAX_PIXELS,
        )
        assertNotNull(oversized)
        val (ow, oh) = oversized!!
        assertEquals(0, ow % 4)
        assertTrue(ow <= PdfBoxRenderBounds.EXPORT_MAX_WIDTH)
        assertTrue(oh <= PdfBoxRenderBounds.EXPORT_MAX_HEIGHT)
        assertTrue(ow.toLong() * oh.toLong() <= PdfBoxRenderBounds.EXPORT_MAX_PIXELS)

        // Non-positive scale returns null.
        assertNull(
            PdfPageRasterizer.computeAlignedRenderDimensions(
                pageWidthPt = 612f,
                pageHeightPt = 792f,
                requestedScale = 0f,
                maxWidthPx = 4096,
                maxHeightPx = 4096,
                maxPixels = 16_000_000L,
            ),
        )
    }

    @Test
    fun formatConverter_exportPagesToImages_routesThroughPdfPageRasterizerWithExportBounds() = runBlocking {
        val pdfFile = createBlankPdf("export_fake.pdf", pageCount = 2)
        val outDir = tempFolder.newFolder("export_out")
        val fakeBackend = FakeNativeBackend(
            listOf(
                PdfPageInfo(0, 612f, 792f),
                PdfPageInfo(1, 792f, 612f),
            ),
        )
        val recycled = AtomicInteger(0)
        val converter = FormatConverter(context, textBackend = null).apply {
            rasterizerBackendOverride = fakeBackend
            onBitmapRecycledForTest = { recycled.incrementAndGet() }
        }

        val result = converter.exportPagesToImages(
            pdfFile = pdfFile,
            outputDirectory = outDir,
            format = ExportImageFormat.PNG,
            dpi = 300f,
            password = "secret",
        )

        assertTrue("Export should succeed: ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(2, result.getOrThrow().size)
        assertEquals(1, fakeBackend.openCalls.get())
        assertEquals(1, fakeBackend.closeCalls.get())
        assertEquals("secret", fakeBackend.lastPassword)
        assertEquals(2, fakeBackend.renderCalls.size)
        assertEquals(2, recycled.get())
        // 300 DPI US Letter must NOT be downscaled to viewer MAX_RENDER_WIDTH (2048).
        assertTrue(fakeBackend.renderCalls[0].renderWidth > PdfDocumentSession.MAX_RENDER_WIDTH)
        assertEquals(0, fakeBackend.renderCalls[0].renderWidth % 4)
    }

    @Test
    fun ocrPipeline_recognizeDocument_routesScannedPagesThroughPdfPageRasterizerAndClosesInFinally() = runBlocking {
        val pdfFile = createBlankPdf("scanned_fake.pdf", pageCount = 1)
        val fakeBackend = FakeNativeBackend(
            listOf(PdfPageInfo(0, 612f, 792f)),
        )
        val recognizedDims = mutableListOf<Pair<Float, Float>>()
        val engineClosed = AtomicBoolean(false)
        val pipeline = OcrPipeline(
            context = context,
            textBackend = null,
            ocrEngineFactory = {
                object : OcrEngine {
                    override suspend fun recognize(
                        bitmap: Bitmap,
                        pageWidthPt: Float,
                        pageHeightPt: Float,
                    ): List<OcrLineBox> {
                        recognizedDims.add(pageWidthPt to pageHeightPt)
                        return listOf(OcrLineBox("Scanned hello", android.graphics.RectF(10f, 10f, 100f, 24f)))
                    }

                    override fun close() {
                        engineClosed.set(true)
                    }
                }
            },
        ).apply {
            rasterizerBackendOverride = fakeBackend
        }

        val result = pipeline.recognizeDocument(pdfFile)
        assertTrue("OCR should succeed: ${result.exceptionOrNull()}", result.isSuccess)
        val docResult = result.getOrThrow()
        assertEquals(1, docResult.scannedPagesCount)
        assertEquals("Scanned hello", docResult.pages.single().text)
        assertEquals(1, fakeBackend.openCalls.get())
        assertEquals(1, fakeBackend.closeCalls.get())
        assertEquals(1, fakeBackend.renderCalls.size)
        assertEquals(listOf(612f to 792f), recognizedDims)
        assertTrue(engineClosed.get())
        // 216 DPI US Letter = 1836x2376 (4px aligned).
        assertEquals(1836, fakeBackend.renderCalls.single().renderWidth)
        assertEquals(2376, fakeBackend.renderCalls.single().renderHeight)
    }

    @Test
    fun pdfDocumentOperations_renderPagePreview_routesThroughPdfPageRasterizerAndPreservesRotation() {
        val fakeBackend = FakeNativeBackend(
            listOf(PdfPageInfo(0, 792f, 612f)),
        )
        val pdfFile = createBlankPdf("rotated_preview.pdf", pageCount = 1, rotation = 90)
        val engine = PdfDocumentOperations(context = context, textBackend = null).apply {
            rasterizerBackendOverride = fakeBackend
        }

        val preview = engine.renderPagePreview(pdfFile, pageIndex = 0, scale = 0.55f, password = "pw")
        assertNotNull(preview)
        try {
            assertEquals(792f, preview!!.widthPt, 0.5f)
            assertEquals(612f, preview.heightPt, 0.5f)
            assertEquals(1, fakeBackend.openCalls.get())
            assertEquals(1, fakeBackend.closeCalls.get())
            assertEquals("pw", fakeBackend.lastPassword)
            assertEquals(1, fakeBackend.renderCalls.size)
            assertEquals(0, fakeBackend.renderCalls.single().renderWidth % 4)
        } finally {
            preview?.bitmap?.recycle()
        }

        // Also verify real PDFBox fallback preserves visual dimensions for 90-degree rotated page.
        val fallbackEngine = PdfDocumentOperations(context = context, textBackend = null)
        val fallbackPreview = fallbackEngine.renderPagePreview(pdfFile, pageIndex = 0, scale = 0.5f)
        assertNotNull(fallbackPreview)
        try {
            assertEquals(792f, fallbackPreview!!.widthPt, 1f)
            assertEquals(612f, fallbackPreview.heightPt, 1f)
        } finally {
            fallbackPreview?.bitmap?.recycle()
        }
    }
}
