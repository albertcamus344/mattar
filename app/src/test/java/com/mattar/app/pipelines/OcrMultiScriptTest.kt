package com.mattar.app.pipelines

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OcrMultiScriptTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
    }

    @Test
    fun ocrScript_fromKey_roundTripsAllFiveScriptsAndFallsBackToLatin() {
        OcrScript.entries.forEach { script ->
            assertEquals(script, OcrScript.fromKey(script.key))
            assertEquals(script, OcrScript.fromKey(script.name))
        }
        assertEquals(OcrScript.LATIN, OcrScript.fromKey("unknown_script"))
        assertEquals(OcrScript.LATIN, OcrScript.fromKey(null))
    }

    @Test
    fun ocrPipeline_passesSelectedScriptToEngineFactoryAndResult() = runBlocking<Unit> {
        val pdfFile = File.createTempFile("ocr_script_test_", ".pdf", context.cacheDir)
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.save(pdfFile)
        }
        try {
            var requestedScript: OcrScript? = null
            val pipeline = OcrPipeline(
                context = context,
                textBackend = null,
                scriptOcrEngineFactory = { script ->
                    requestedScript = script
                    object : OcrEngine {
                        override suspend fun recognize(
                            bitmap: Bitmap,
                            pageWidthPt: Float,
                            pageHeightPt: Float,
                        ): List<OcrLineBox> = listOf(
                            OcrLineBox(
                                text = "請求書 2026",
                                boundsPt = RectF(72f, 100f, 220f, 118f),
                                confidence = 0.95f,
                            ),
                        )
                    }
                },
            )

            val result = pipeline.recognizeDocument(
                pdfFile = pdfFile,
                script = OcrScript.JAPANESE,
            ).getOrThrow()

            assertEquals(OcrScript.JAPANESE, requestedScript)
            assertEquals(OcrScript.JAPANESE, result.script)
            assertTrue(result.pages.first().text.contains("請求書"))
        } finally {
            pdfFile.delete()
        }
    }

    @Test
    fun ocrPipeline_injectSearchableTextLayer_embedsUnicodeAndBestEffortWriterNeverCrashes() = runBlocking<Unit> {
        val pdfFile = File.createTempFile("ocr_unicode_in_", ".pdf", context.cacheDir)
        val outFile = File.createTempFile("ocr_unicode_out_", ".pdf", context.cacheDir)
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.save(pdfFile)
        }
        try {
            val latinUnicodeResult = OcrDocumentResult(
                pages = listOf(
                    OcrPageResult(
                        pageIndex = 0,
                        text = "Café résumé naïve 2026",
                        lines = listOf(
                            OcrLineBox(
                                text = "Café résumé naïve 2026",
                                boundsPt = RectF(72f, 100f, 340f, 118f),
                                confidence = 0.92f,
                            ),
                        ),
                        wordCount = 4,
                        charCount = 22,
                        wasRasterScanned = true,
                    ),
                ),
                totalWords = 4,
                totalChars = 22,
                scannedPagesCount = 1,
                script = OcrScript.LATIN,
            )

            val pipeline = OcrPipeline(context = context, textBackend = null)
            val ok = pipeline.injectSearchableTextLayer(pdfFile, outFile, latinUnicodeResult)
            assertTrue("Expected Unicode searchable text layer injection to succeed", ok)
            assertTrue("Output PDF should be written and non-empty", outFile.length() > 0L)

            // Best-effort scan writer path (strictUnicodeFailure = false) should never crash even on
            // hosts without system CJK/Devanagari fonts.
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                val font = OcrUnicodeFontResolver.loadFont(doc, context, OcrScript.JAPANESE)
                val wrote = OcrSearchableTextLayerWriter.writeSpans(
                    doc = doc,
                    page = page,
                    spans = listOf(
                        SearchableTextSpan(
                            text = "日本語 テスト 한국어 हिन्दी 2026",
                            pdfX = 72f,
                            pdfBaselineY = 700f,
                            fontSize = 12f,
                            targetWidthPt = 240f,
                        ),
                    ),
                    unicodeFont = font,
                    strictUnicodeFailure = false,
                )
                assertTrue("Best-effort scan text layer writer should succeed cleanly", wrote)
            }
        } finally {
            pdfFile.delete()
            outFile.delete()
        }
    }
}
