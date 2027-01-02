package com.mattar.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.viewer.viewport.PageGeometry
import com.mattar.app.features.viewer.viewport.PdfCoordinateConverter
import com.mattar.app.model.WatermarkConfig
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Batch57PaginationWatermarkAndMarginTrimTest {
    private lateinit var context: Context
    private lateinit var ops: PdfDocumentOperations

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        ops = PdfDocumentOperations(context)
    }

    private fun createBlankMultiPagePdf(pageCount: Int): File {
        val file = File.createTempFile("batch57_test_", ".pdf", context.cacheDir)
        PDDocument().use { doc ->
            repeat(pageCount) {
                doc.addPage(PDPage(PDRectangle.A4))
            }
            doc.save(file)
        }
        return file
    }

    private fun extractPageText(file: File, zeroBasedPage: Int): String {
        return PDDocument.load(file).use { doc ->
            PDFTextStripper().apply {
                startPage = zeroBasedPage + 1
                endPage = zeroBasedPage + 1
            }.getText(doc).trim()
        }
    }

    @Test
    fun standardPageNumbering_supportsAllFormatsAndRomanNumerals() {
        assertEquals("i", toRomanNumeral(1, uppercase = false))
        assertEquals("iv", toRomanNumeral(4, uppercase = false))
        assertEquals("IX", toRomanNumeral(9, uppercase = true))
        assertEquals("XLII", toRomanNumeral(42, uppercase = true))

        assertEquals(
            "3",
            formatPageNumberText(
                pageIndex = 2,
                totalPages = 10,
                config = BatesNumberingConfig(mode = PageNumberingMode.STANDARD, standardFormat = StandardPageNumberFormat.PLAIN),
            ),
        )
        assertEquals(
            "Page 3 of 10",
            formatPageNumberText(
                pageIndex = 2,
                totalPages = 10,
                config = BatesNumberingConfig(mode = PageNumberingMode.STANDARD, standardFormat = StandardPageNumberFormat.PAGE_OF_TOTAL),
            ),
        )
        assertEquals(
            "3 / 10",
            formatPageNumberText(
                pageIndex = 2,
                totalPages = 10,
                config = BatesNumberingConfig(mode = PageNumberingMode.STANDARD, standardFormat = StandardPageNumberFormat.SLASH_TOTAL),
            ),
        )
        assertEquals(
            "iii",
            formatPageNumberText(
                pageIndex = 2,
                totalPages = 10,
                config = BatesNumberingConfig(mode = PageNumberingMode.STANDARD, standardFormat = StandardPageNumberFormat.ROMAN_LOWER),
            ),
        )
        assertEquals(
            "III",
            formatPageNumberText(
                pageIndex = 2,
                totalPages = 10,
                config = BatesNumberingConfig(mode = PageNumberingMode.STANDARD, standardFormat = StandardPageNumberFormat.ROMAN_UPPER),
            ),
        )
    }

    @Test
    fun standardPageNumbering_skipsCoverPageAndRespectsPageRange() {
        val pdf = createBlankMultiPagePdf(4)
        try {
            val ok = ops.addBatesNumbering(
                file = pdf,
                config = BatesNumberingConfig(
                    mode = PageNumberingMode.STANDARD,
                    standardFormat = StandardPageNumberFormat.PAGE_OF_TOTAL,
                    startNumber = 1,
                    skipCoverPage = true,
                    pageIndices = setOf(0, 1, 2),
                    fontSize = 12f,
                ),
            )
            assertTrue(ok)
            assertEquals("", extractPageText(pdf, 0))
            assertTrue(extractPageText(pdf, 1).contains("Page 1 of 3"))
            assertTrue(extractPageText(pdf, 2).contains("Page 2 of 3"))
            assertEquals("", extractPageText(pdf, 3))
        } finally {
            pdf.delete()
        }
    }

    @Test
    fun textWatermark_appliesOpacityExtGStateAndPageRange() {
        val pdf = createBlankMultiPagePdf(3)
        try {
            val ok = ops.addWatermark(
                file = pdf,
                config = WatermarkConfig(
                    text = "CONFIDENTIAL",
                    opacity = 0.25f,
                    pageIndices = setOf(1),
                ),
            )
            assertTrue(ok)
            assertEquals("", extractPageText(pdf, 0))
            val p1Text = extractPageText(pdf, 1).replace("\\s+".toRegex(), "")
            assertTrue("Expected CONFIDENTIAL on page 1, got: $p1Text", p1Text.contains("CONFIDENTIAL"))
            assertEquals("", extractPageText(pdf, 2))

            PDDocument.load(pdf).use { doc ->
                val gsNames = doc.getPage(1).resources.extGStateNames.toList()
                assertTrue("Expected ExtGState with non-stroking alpha on watermarked page", gsNames.isNotEmpty())
                val alphas = gsNames.mapNotNull { name ->
                    doc.getPage(1).resources.getExtGState(name)?.nonStrokingAlphaConstant
                }
                assertTrue("Expected /ca ~ 0.25, got $alphas", alphas.any { kotlin.math.abs(it - 0.25f) < 0.02f })
            }
        } finally {
            pdf.delete()
        }
    }

    @Test
    fun imageWatermark_embedsSingleSharedImageXObjectAcrossTargetPages() {
        val pdf = createBlankMultiPagePdf(3)
        val bmp = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.RED)
        val pngBytes = ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
        bmp.recycle()

        try {
            val ok = ops.addWatermark(
                file = pdf,
                config = WatermarkConfig(
                    text = "",
                    opacity = 0.4f,
                    pageIndices = setOf(0, 2),
                    imageBytes = pngBytes,
                    imageScale = 0.35f,
                    diagonal = true,
                ),
            )
            assertTrue(ok)

            PDDocument.load(pdf).use { doc ->
                fun firstImageStream(pageIdx: Int) = doc.getPage(pageIdx).resources?.xObjectNames
                    ?.mapNotNull { name -> doc.getPage(pageIdx).resources.getXObject(name) as? PDImageXObject }
                    ?.firstOrNull()
                    ?.cosObject

                val p0Stream = firstImageStream(0)
                val p1Stream = firstImageStream(1)
                val p2Stream = firstImageStream(2)
                assertNotNull("Page 0 should have watermark image XObject", p0Stream)
                assertNull("Page 1 should not be watermarked", p1Stream)
                assertNotNull("Page 2 should have watermark image XObject", p2Stream)
                assertSame(
                    "Target pages should reuse a single shared PDImageXObject COSStream",
                    p0Stream,
                    p2Stream,
                )
                assertNotNull(doc.getPage(0).resources.cosObject.getDictionaryObject(COSName.EXT_G_STATE))
            }
        } finally {
            pdf.delete()
        }
    }

    @Test
    fun marginTrimDetector_detectsWideMarginContentBounds() {
        val w = 200
        val h = 300
        val pixels = IntArray(w * h) { Color.WHITE }
        // Content occupies [40..160) horizontally (0.20..0.80) and [60..240) vertically (0.20..0.80).
        for (y in 60 until 240) {
            val row = y * w
            for (x in 40 until 160) {
                pixels[row + x] = Color.BLACK
            }
        }
        val bitmap = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)

        val bounds = MarginTrimDetector.detectNormalizedContentBounds(bitmap, paddingFraction = 0.02f)
        bitmap.recycle()

        assertEquals(0.18f, bounds.left, 0.02f)
        assertEquals(0.18f, bounds.top, 0.02f)
        assertEquals(0.82f, bounds.right, 0.02f)
        assertEquals(0.82f, bounds.bottom, 0.02f)
    }

    @Test
    fun marginTrimDetector_fallsBackToFullPageForBlankDarkAndFullBleed() {
        val blank = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val blankBounds = MarginTrimDetector.detectNormalizedContentBounds(blank)
        blank.recycle()
        assertEquals(RectF(0f, 0f, 1f, 1f), blankBounds)

        val dark = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(20, 20, 24))
            val c = Canvas(this)
            c.drawRect(30f, 40f, 90f, 120f, Paint().apply { color = Color.WHITE })
        }
        val darkBounds = MarginTrimDetector.detectNormalizedContentBounds(dark)
        dark.recycle()
        assertEquals(RectF(0f, 0f, 1f, 1f), darkBounds)

        val fullBleed = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            val c = Canvas(this)
            c.drawRect(1f, 1f, 119f, 159f, Paint().apply { color = Color.DKGRAY })
        }
        val fullBounds = MarginTrimDetector.detectNormalizedContentBounds(fullBleed)
        fullBleed.recycle()
        assertEquals(RectF(0f, 0f, 1f, 1f), fullBounds)
    }

    @Test
    fun pageMarginTrimCache_cachesAndEvictsByDocumentAndCapacity() {
        val cache = PageMarginTrimCache(maxEntries = 2)
        val k1 = PageMarginTrimCacheKey("docA", 1, 0, 2)
        val k2 = PageMarginTrimCacheKey("docA", 1, 1, 2)
        val k3 = PageMarginTrimCacheKey("docB", 1, 0, 2)

        cache.put(k1, RectF(0.1f, 0.1f, 0.9f, 0.9f))
        cache.put(k2, RectF(0.15f, 0.15f, 0.85f, 0.85f))
        // Access k1 so k2 becomes least-recently-used.
        assertNotNull(cache.get(k1))
        cache.put(k3, RectF(0.2f, 0.2f, 0.8f, 0.8f))

        assertNotNull(cache.get(k1))
        assertNull("LRU entry k2 should have been evicted", cache.get(k2))
        assertNotNull(cache.get(k3))

        cache.evictDocument("docA")
        assertNull(cache.get(k1))
        assertNotNull(cache.get(k3))
    }

    @Test
    fun coordinateConverter_withViewCrop_roundTripsScreenAndVisualPdf() {
        val geometry = PageGeometry(
            pageIndex = 0,
            widthPt = 600f,
            heightPt = 800f,
            cropLeftNorm = 0.10f,
            cropTopNorm = 0.15f,
            cropRightNorm = 0.90f,
            cropBottomNorm = 0.85f,
        )
        assertTrue(geometry.hasViewCrop)
        assertEquals(60f, geometry.cropOffsetXPt, 0.01f)
        assertEquals(120f, geometry.cropOffsetYPt, 0.01f)
        assertEquals(480f, geometry.croppedVisualWidthPt, 0.01f)
        assertEquals(560f, geometry.croppedVisualHeightPt, 0.01f)

        val scale = 2.0f
        val converter = PdfCoordinateConverter(
            geometry = geometry,
            scaleFactor = scale,
            density = Density(2f),
        )
        // Top-left of crop rect maps to screen (0, 0)
        assertEquals(0f, converter.visualPdfToScreenMatrix.mapX(60f, 120f), 0.01f)
        assertEquals(0f, converter.visualPdfToScreenMatrix.mapY(60f, 120f), 0.01f)
        // Bottom-right of crop rect maps to (480*2, 560*2) = (960, 1120)
        assertEquals(960f, converter.visualPdfToScreenMatrix.mapX(540f, 680f), 0.01f)
        assertEquals(1120f, converter.visualPdfToScreenMatrix.mapY(540f, 680f), 0.01f)

        // Round-trip arbitrary interior point
        val screenPt = converter.visualPdfToScreenMatrix.let { m ->
            m.mapX(300f, 400f) to m.mapY(300f, 400f)
        }
        val backToPdf = converter.screenPxToVisualPdf(screenPt.first, screenPt.second)
        assertEquals(300f, backToPdf.x, 0.01f)
        assertEquals(400f, backToPdf.y, 0.01f)
    }

    @Test
    fun tiledPageLayout_intersectsVisibleRectWithViewCrop() {
        val crop = RectF(0.25f, 0.25f, 0.75f, 0.75f)
        val specs = TiledPageLayout.computeVisibleTileSpecs(
            pageIndex = 0,
            docVersion = 1,
            zoom = 2.0f,
            basePageWidthPx = 1024,
            basePageHeightPx = 1024,
            visibleNormRect = RectF(0f, 0f, 1f, 1f),
            viewCropNorm = crop,
        )
        assertTrue(specs.isNotEmpty())
        assertTrue(
            "All returned tiles must intersect the view-crop region",
            specs.all { it.normRight > crop.left && it.normLeft < crop.right && it.normBottom > crop.top && it.normTop < crop.bottom },
        )
        val outsideSpecs = TiledPageLayout.computeVisibleTileSpecs(
            pageIndex = 0,
            docVersion = 1,
            zoom = 2.0f,
            basePageWidthPx = 1024,
            basePageHeightPx = 1024,
            visibleNormRect = RectF(0f, 0f, 0.2f, 0.2f),
            viewCropNorm = crop,
        )
        assertFalse("Tiles completely outside view-crop should not be requested", outsideSpecs.isNotEmpty())
    }
}
