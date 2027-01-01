package com.mattar.app.pipelines

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PdfRect
import com.mattar.app.pdf.PdfBoxMemory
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
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OcrPipelineTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
    }

    private fun createTempPdf(textOnPage: String?): File {
        val file = File.createTempFile("ocr_test_", ".pdf", context.cacheDir)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            if (!textOnPage.isNullOrEmpty()) {
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText(textOnPage)
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    @Test
    fun scannedPage_invokesOcrEngineAndCountsScannedPage() = runBlocking<Unit> {
        val pdfFile = createTempPdf(textOnPage = null)
        var engineCalls = 0
        val fakeEngine = object : OcrEngine {
            override suspend fun recognize(
                bitmap: Bitmap,
                pageWidthPt: Float,
                pageHeightPt: Float,
            ): List<OcrLineBox> {
                engineCalls++
                return listOf(
                    OcrLineBox(
                        text = "Invoice Total 2026",
                        boundsPt = RectF(72f, 100f, 272f, 116f),
                        confidence = 0.98f,
                    ),
                )
            }
        }

        val pipeline = OcrPipeline(
            context = context,
            textBackend = null,
            ocrEngineFactory = { fakeEngine },
        )
        val result = pipeline.recognizeDocument(pdfFile).getOrThrow()

        assertEquals(1, engineCalls)
        assertEquals(1, result.pages.size)
        assertEquals(0, result.nativePagesCount)
        assertEquals(1, result.scannedPagesCount)
        assertEquals(3, result.totalWords)
        assertTrue(result.pages.first().wasRasterScanned)
        assertTrue(result.pages.joinToString("\n") { it.text }.contains("Invoice Total 2026"))
        pdfFile.delete()
    }

    @Test
    fun nativeTextPage_skipsOcrEngineAndCountsNativePage() = runBlocking<Unit> {
        val pdfFile = createTempPdf(
            textOnPage = "This PDF already contains plenty of selectable native text for testing.",
        )
        val backend = stubRustBackend(
            pageCount = 1,
            nodesByPage = mapOf(
                0 to listOf(
                    stubTextNode(
                        id = "p0_native_1",
                        pageIndex = 0,
                        text = "This PDF already contains plenty of selectable native text for testing.",
                    ),
                ),
            ),
        )
        var engineCalls = 0
        val fakeEngine = object : OcrEngine {
            override suspend fun recognize(
                bitmap: Bitmap,
                pageWidthPt: Float,
                pageHeightPt: Float,
            ): List<OcrLineBox> {
                engineCalls++
                return listOf(OcrLineBox("Should not run", RectF(0f, 0f, 100f, 12f)))
            }
        }

        val pipeline = OcrPipeline(
            context = context,
            textBackend = backend,
            ocrEngineFactory = { fakeEngine },
        )
        val result = pipeline.recognizeDocument(pdfFile).getOrThrow()

        assertEquals(0, engineCalls)
        assertEquals(1, result.nativePagesCount)
        assertEquals(0, result.scannedPagesCount)
        assertFalse(result.pages.first().wasRasterScanned)
        assertTrue(result.pages.joinToString("\n") { it.text }.contains("selectable native text"))
        pdfFile.delete()
    }

    @Test
    fun injectSearchableTextLayer_embedsUnicodeTextIntoScannedPdf() = runBlocking<Unit> {
        val pdfFile = createTempPdf(textOnPage = null)
        val outFile = File.createTempFile("ocr_searchable_", ".pdf", context.cacheDir)
        val ocrResult = OcrDocumentResult(
            pages = listOf(
                OcrPageResult(
                    pageIndex = 0,
                    text = "Café résumé 2026",
                    lines = listOf(
                        OcrLineBox(
                            text = "Café résumé 2026",
                            boundsPt = RectF(72f, 100f, 252f, 114f),
                            confidence = 0.95f,
                        ),
                    ),
                    wordCount = 3,
                    charCount = 16,
                    wasRasterScanned = true,
                ),
            ),
            totalWords = 3,
            totalChars = 16,
            scannedPagesCount = 1,
        )

        val pipeline = OcrPipeline(context = context, textBackend = null)
        val injected = pipeline.injectSearchableTextLayer(pdfFile, outFile, ocrResult)
        assertTrue("Expected searchable text layer injection to succeed", injected)

        val extracted = PDDocument.load(outFile).use { doc ->
            PDFTextStripper().getText(doc)
        }
        assertTrue("Expected embedded text to be extractable: $extracted", extracted.contains("2026"))
        pdfFile.delete()
        outFile.delete()
    }

    @Test
    fun exportOcrResult_writesTxtAndValidDocx() = runBlocking<Unit> {
        val outDir = File(context.cacheDir, "ocr_export_test").apply { mkdirs() }
        val ocrResult = OcrDocumentResult(
            pages = listOf(
                OcrPageResult(
                    pageIndex = 0,
                    text = "Quarterly Summary\nRevenue grew 18%",
                    lines = listOf(
                        OcrLineBox("Quarterly Summary", RectF(72f, 100f, 240f, 114f)),
                        OcrLineBox("Revenue grew 18%", RectF(72f, 120f, 240f, 134f)),
                    ),
                    wordCount = 5,
                    charCount = 34,
                    wasRasterScanned = true,
                ),
            ),
            totalWords = 5,
            totalChars = 34,
            scannedPagesCount = 1,
        )

        val txtTarget = File(outDir, "Report_ocr.txt")
        val txtResult = FormatConverter(context).exportOcrResultToPlainText(ocrResult, txtTarget)
        assertTrue(txtResult.isSuccess)
        assertTrue(txtTarget.exists())
        assertTrue(txtTarget.readText().contains("Revenue grew 18%"))

        val docxTarget = File(outDir, "Report_ocr.docx")
        val docxResult = FormatConverter(context).exportOcrResultToDocx(ocrResult, docxTarget)
        assertTrue(docxResult.isSuccess)
        assertTrue(docxTarget.exists())
        ZipFile(docxTarget).use { zip ->
            val docXmlEntry = zip.getEntry("word/document.xml")
            assertNotNull("Expected word/document.xml in .docx", docXmlEntry)
            val xml = zip.getInputStream(docXmlEntry).bufferedReader().use { it.readText() }
            assertTrue(xml.contains("Quarterly Summary"))
            assertTrue(xml.contains("Revenue grew 18%"))
        }

        txtTarget.delete()
        docxTarget.delete()
    }

    private fun stubTextNode(
        id: String,
        pageIndex: Int,
        text: String,
        leftPt: Float = 72f,
        topPt: Float = 100f,
    ): NativeTextNode = NativeTextNode(
        id = id,
        pageIndex = pageIndex,
        text = text,
        leftPt = leftPt,
        topPt = topPt,
        rightPt = leftPt + 180f,
        bottomPt = topPt + 14f,
        pageWidthPt = 595f,
        pageHeightPt = 842f,
        fontKey = "Helvetica",
        fontFamily = "Helvetica",
        fontSizePt = 12f,
        colorArgb = 0xFF000000.toInt(),
        isBold = false,
        isItalic = false,
    )

    private fun stubRustBackend(
        pageCount: Int,
        nodesByPage: Map<Int, List<NativeTextNode>>,
    ): RustPdfEditingBackend {
        val session = object : NativePdfSession {
            override fun pageCount(): Int = pageCount

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> =
                nodesByPage[pageIndex].orEmpty()

            override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult =
                throw UnsupportedOperationException()

            override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs =
                throw UnsupportedOperationException()

            override fun setSelection(
                pageIndex: Int,
                nodeId: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
            ): SceneMutationResult = throw UnsupportedOperationException()

            override fun replaceText(
                pageIndex: Int,
                nodeId: String,
                newText: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
                timestampMs: Long,
            ): SceneMutationResult = throw UnsupportedOperationException()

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
            ): SceneMutationResult = throw UnsupportedOperationException()

            override fun transformNode(
                pageIndex: Int,
                nodeId: String,
                dxPt: Float,
                dyPt: Float,
                scaleX: Float,
                scaleY: Float,
                timestampMs: Long,
            ): SceneMutationResult = throw UnsupportedOperationException()

            override fun deleteNode(
                pageIndex: Int,
                nodeId: String,
                timestampMs: Long,
            ): SceneMutationResult = throw UnsupportedOperationException()

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(
                pageIndex: Int,
                nodeId: String,
                fillArgb: Int?,
                strokeArgb: Int?,
                strokeWidthPt: Float?,
                timestampMs: Long,
            ): SceneMutationResult = throw UnsupportedOperationException()

            override fun redactRegion(
                pageIndex: Int,
                rectPt: PdfRect,
                fillColorArgb: Int,
                timestampMs: Long,
            ): NativeRedactionResult = throw UnsupportedOperationException()

            override fun compileSave(mode: SaveMode): ByteArray = ByteArray(0)

            override fun close() = Unit
        }
        return RustPdfEditingBackend(NativePdfSessionFactory { session })
    }

    @Test
    fun nativeTextPdf_withRustBackend_skipsPdfBoxLoad() = runBlocking<Unit> {
        val pdfFile = createTempPdf(textOnPage = "Placeholder PDF")
        val backend = stubRustBackend(
            pageCount = 3,
            nodesByPage = mapOf(
                0 to listOf(
                    stubTextNode("p0_b1", 0, "Page zero line one", topPt = 100f),
                    stubTextNode("p0_blank", 0, "   ", topPt = 120f),
                ),
                1 to listOf(stubTextNode("p1_b1", 1, "Page one content", topPt = 100f)),
                2 to listOf(stubTextNode("p2_b1", 2, "Page two finale", topPt = 100f)),
            ),
        )
        val prevLoadHook = PdfBoxMemory.onLoadFile
        var pdfBoxLoadCount = 0
        PdfBoxMemory.onLoadFile = { _, _ -> pdfBoxLoadCount++ }
        val progressEvents = mutableListOf<Pair<Int, Int>>()
        try {
            val pipeline = OcrPipeline(context = context, textBackend = backend)
            val result = pipeline.recognizeDocument(
                pdfFile = pdfFile,
                onProgress = { cur, total -> progressEvents.add(cur to total) },
            ).getOrThrow()

            assertEquals("Expected zero PDFBox loads when Rust extracts all pages", 0, pdfBoxLoadCount)
            assertEquals(3, result.pages.size)
            assertEquals(3, result.nativePagesCount)
            assertEquals(0, result.scannedPagesCount)
            assertEquals("Page zero line one", result.pages[0].text)
            assertEquals("Page one content", result.pages[1].text)
            assertEquals("Page two finale", result.pages[2].text)
            assertEquals(10, result.totalWords)
            assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), progressEvents)
            assertTrue(
                context.cacheDir.listFiles { f -> f.name.startsWith(".tmp_ocr_recognize_scratch_") }.orEmpty().isEmpty(),
            )
        } finally {
            PdfBoxMemory.onLoadFile = prevLoadHook
            pdfFile.delete()
        }
    }

    @Test
    fun mixedPdf_withRustBackend_routesBlankNativePagesDirectlyToRasterOcrWithZeroPdfBoxLoads() = runBlocking<Unit> {
        val pdfFile = File.createTempFile("ocr_mixed_", ".pdf", context.cacheDir)
        PDDocument().use { doc ->
            val p0 = PDPage(PDRectangle.A4)
            val p1 = PDPage(PDRectangle.A4)
            val p2 = PDPage(PDRectangle.A4)
            doc.addPage(p0)
            doc.addPage(p1)
            doc.addPage(p2)
            doc.save(pdfFile)
        }

        val backend = stubRustBackend(
            pageCount = 3,
            nodesByPage = mapOf(
                0 to listOf(stubTextNode("p0_b1", 0, "Rust extracted page zero")),
            ),
        )
        var engineCalls = 0
        val fakeEngine = object : OcrEngine {
            override suspend fun recognize(
                bitmap: Bitmap,
                pageWidthPt: Float,
                pageHeightPt: Float,
            ): List<OcrLineBox> {
                engineCalls++
                return listOf(OcrLineBox("Scanned page $engineCalls", RectF(72f, 100f, 240f, 114f)))
            }
        }

        val prevLoadHook = PdfBoxMemory.onLoadFile
        var pdfBoxLoadCount = 0
        PdfBoxMemory.onLoadFile = { _, _ -> pdfBoxLoadCount++ }
        try {
            val pipeline = OcrPipeline(
                context = context,
                textBackend = backend,
                ocrEngineFactory = { fakeEngine },
            )
            val result = pipeline.recognizeDocument(pdfFile).getOrThrow()

            assertEquals("Expected PDFBox to be loaded lazily once for rasterization", 1, pdfBoxLoadCount)
            assertEquals(2, engineCalls)
            assertEquals(3, result.pages.size)
            assertEquals(1, result.nativePagesCount)
            assertEquals(2, result.scannedPagesCount)
            assertEquals("Rust extracted page zero", result.pages[0].text)
            assertFalse(result.pages[0].wasRasterScanned)
            assertEquals("Scanned page 1", result.pages[1].text)
            assertTrue(result.pages[1].wasRasterScanned)
            assertEquals("Scanned page 2", result.pages[2].text)
            assertTrue(result.pages[2].wasRasterScanned)
            assertTrue(
                context.cacheDir.listFiles { f -> f.name.startsWith(".tmp_ocr_recognize_scratch_") }.orEmpty().isEmpty(),
            )
        } finally {
            PdfBoxMemory.onLoadFile = prevLoadHook
            pdfFile.delete()
        }
    }

    @Test
    fun injectSearchableTextLayer_returnsFalseInsteadOfStrippingUnencodableNonAscii() = runBlocking<Unit> {
        val pdfFile = createTempPdf(textOnPage = null)
        val outFile = File.createTempFile("ocr_non_ascii_fail_", ".pdf", context.cacheDir)
        val ocrResult = OcrDocumentResult(
            pages = listOf(
                OcrPageResult(
                    pageIndex = 0,
                    text = "Invoice 日本語 2026",
                    lines = listOf(
                        OcrLineBox(
                            text = "Invoice 日本語 2026",
                            boundsPt = RectF(72f, 100f, 252f, 114f),
                            confidence = 0.95f,
                        ),
                    ),
                    wordCount = 3,
                    charCount = 16,
                    wasRasterScanned = true,
                ),
            ),
            totalWords = 3,
            totalChars = 16,
            scannedPagesCount = 1,
        )

        try {
            val pipeline = OcrPipeline(context = context, textBackend = null)
            val injected = pipeline.injectSearchableTextLayer(pdfFile, outFile, ocrResult)
            assertFalse(
                "Expected searchable text layer injection to fail rather than silently strip non-ASCII text",
                injected,
            )
        } finally {
            pdfFile.delete()
            outFile.delete()
        }
    }

    @Test
    fun largeMultiPageDataset_200Pages20000Blocks_preservesExactOutputAndZeroPdfBoxLoads() = runBlocking<Unit> {
        val pdfFile = createTempPdf(textOnPage = "Placeholder")
        val totalPages = 200
        val blocksPerPage = 100
        val nodesByPage = (0 until totalPages).associateWith { pageIdx ->
            // Insert in reverse vertical order so sorting by (y / 6f).roundToInt(), x is exercised.
            (blocksPerPage - 1 downTo 0).map { lineIdx ->
                stubTextNode(
                    id = "p${pageIdx}_l$lineIdx",
                    pageIndex = pageIdx,
                    text = "Page$pageIdx Line$lineIdx",
                    leftPt = 72f,
                    topPt = 40f + lineIdx * 12f,
                )
            }
        }
        val backend = stubRustBackend(pageCount = totalPages, nodesByPage = nodesByPage)

        val prevLoadHook = PdfBoxMemory.onLoadFile
        var pdfBoxLoadCount = 0
        PdfBoxMemory.onLoadFile = { _, _ -> pdfBoxLoadCount++ }
        var progressCount = 0
        var lastProgress: Pair<Int, Int>? = null
        try {
            val pipeline = OcrPipeline(context = context, textBackend = backend)
            val result = pipeline.recognizeDocument(
                pdfFile = pdfFile,
                onProgress = { cur, total ->
                    progressCount++
                    lastProgress = cur to total
                },
            ).getOrThrow()

            assertEquals(0, pdfBoxLoadCount)
            assertEquals(totalPages, result.pages.size)
            assertEquals(totalPages, result.nativePagesCount)
            assertEquals(0, result.scannedPagesCount)
            assertEquals(totalPages * blocksPerPage * 2, result.totalWords)
            assertEquals(totalPages, progressCount)
            assertEquals(totalPages to totalPages, lastProgress)

            val firstPage = result.pages.first()
            assertEquals(blocksPerPage, firstPage.lines.size)
            assertEquals("Page0 Line0", firstPage.lines.first().text)
            assertEquals("Page0 Line99", firstPage.lines.last().text)
            assertEquals(blocksPerPage * 2, firstPage.wordCount)

            val lastPage = result.pages.last()
            assertEquals(blocksPerPage, lastPage.lines.size)
            assertEquals("Page199 Line0", lastPage.lines.first().text)
            assertEquals("Page199 Line99", lastPage.lines.last().text)
        } finally {
            PdfBoxMemory.onLoadFile = prevLoadHook
            pdfFile.delete()
        }
    }

    @Test
    fun injectSearchableTextLayer_withOpenDocument_avoidsReloadAndNormalizesControlChars() = runBlocking<Unit> {
        val pdfFile = createTempPdf(textOnPage = null)
        val outFile = File.createTempFile("ocr_reused_doc_", ".pdf", context.cacheDir)
        val ocrResult = OcrDocumentResult(
            pages = listOf(
                OcrPageResult(
                    pageIndex = 0,
                    text = "Alpha\tBeta\r\nGamma",
                    lines = listOf(
                        OcrLineBox(
                            text = "Alpha\tBeta\r\nGamma",
                            boundsPt = RectF(72f, 100f, 252f, 114f),
                            confidence = 0.95f,
                        ),
                    ),
                    wordCount = 3,
                    charCount = 16,
                    wasRasterScanned = true,
                ),
            ),
            totalWords = 3,
            totalChars = 16,
            scannedPagesCount = 1,
        )

        val prevLoadHook = PdfBoxMemory.onLoadFile
        var pdfBoxLoadCount = 0
        PdfBoxMemory.onLoadFile = { _, _ -> pdfBoxLoadCount++ }
        try {
            val pipeline = OcrPipeline(context = context, textBackend = null)
            val injected = PDDocument.load(pdfFile).use { openDoc ->
                pipeline.injectSearchableTextLayer(
                    doc = openDoc,
                    outputFile = outFile,
                    ocrResult = ocrResult,
                )
            }
            assertTrue("Expected injection with open PDDocument to succeed", injected)
            assertEquals("Expected zero PdfBoxMemory.load calls when reusing open PDDocument", 0, pdfBoxLoadCount)

            val extracted = PDDocument.load(outFile).use { doc ->
                PDFTextStripper().getText(doc)
            }
            assertTrue("Expected normalized text in output PDF: $extracted", extracted.contains("Alpha Beta Gamma"))
        } finally {
            PdfBoxMemory.onLoadFile = prevLoadHook
            pdfFile.delete()
            outFile.delete()
        }
    }

    @Test
    fun recognizeDocument_propagatesCancellationExceptionFromOcrEngine() = runBlocking<Unit> {
        val pdfFile = createTempPdf(textOnPage = null)
        val cancellingEngine = object : OcrEngine {
            override suspend fun recognize(
                bitmap: Bitmap,
                pageWidthPt: Float,
                pageHeightPt: Float,
            ): List<OcrLineBox> {
                throw CancellationException("User cancelled OCR")
            }
        }

        val pipeline = OcrPipeline(
            context = context,
            textBackend = null,
            ocrEngineFactory = { cancellingEngine },
        )
        try {
            pipeline.recognizeDocument(pdfFile)
            fail("Expected CancellationException to propagate out of recognizeDocument")
        } catch (e: CancellationException) {
            assertEquals("User cancelled OCR", e.message)
        } finally {
            pdfFile.delete()
        }
    }

    @Test
    fun injectSearchableTextLayer_propagatesCancellationExceptionInsteadOfReturningFalse() = runBlocking<Unit> {
        val pdfFile = createTempPdf(textOnPage = null)
        val outFile = File.createTempFile("ocr_cancel_inject_", ".pdf", context.cacheDir)
        val ocrResult = OcrDocumentResult(
            pages = listOf(
                OcrPageResult(
                    pageIndex = 0,
                    text = "Cancelled OCR Line",
                    lines = listOf(
                        OcrLineBox(
                            text = "Cancelled OCR Line",
                            boundsPt = RectF(72f, 100f, 252f, 114f),
                            confidence = 0.95f,
                        ),
                    ),
                    wordCount = 3,
                    charCount = 18,
                    wasRasterScanned = true,
                ),
            ),
            totalWords = 3,
            totalChars = 18,
            scannedPagesCount = 1,
        )

        val pipeline = OcrPipeline(context = context, textBackend = null)
        try {
            pipeline.injectSearchableTextLayer(
                pdfFile = pdfFile,
                outputFile = outFile,
                ocrResult = ocrResult,
                onProgress = { throw CancellationException("User cancelled searchable layer injection") },
            )
            fail("Expected CancellationException to propagate out of injectSearchableTextLayer")
        } catch (e: CancellationException) {
            assertEquals("User cancelled searchable layer injection", e.message)
        } finally {
            pdfFile.delete()
            outFile.delete()
        }
    }
}
