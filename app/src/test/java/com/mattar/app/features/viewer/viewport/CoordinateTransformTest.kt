package com.mattar.app.features.viewer.viewport

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CoordinateTransformTest {
    private val testDensity = Density(density = 2.0f, fontScale = 1.0f)

    @Test
    fun testVisualPdfToScreenMatrixAndScreenPxToVisualPdf() {
        val geometry = PageGeometry(
            pageIndex = 0,
            widthPt = 600f,
            heightPt = 800f,
        )
        val converter = PdfCoordinateConverter(
            geometry = geometry,
            scaleFactor = 1.5f,
            density = testDensity,
        )

        val screenX = converter.visualPdfToScreenMatrix.mapX(100f, 200f)
        val screenY = converter.visualPdfToScreenMatrix.mapY(100f, 200f)
        assertEquals(150f, screenX, 0.001f)
        assertEquals(300f, screenY, 0.001f)

        val backToPdf = converter.screenPxToVisualPdf(screenX, screenY)
        assertEquals(100f, backToPdf.x, 0.001f)
        assertEquals(200f, backToPdf.y, 0.001f)
    }

    @Test
    fun testPointsToDpConversion() {
        val geometry = PageGeometry(pageIndex = 0, widthPt = 612f, heightPt = 792f)
        val converter = PdfCoordinateConverter(
            geometry = geometry,
            scaleFactor = 2.0f,
            density = testDensity,
        )

        assertEquals(36.dp, converter.pointsToDp(36f))
    }

    @Test
    fun testVisualAffineMatrixRoundTripAcrossZoomsRotationsCropBoxAndPan() {
        val zooms = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f, 4.0f, 5.0f)
        val rotations = listOf(0, 90, 180, 270)
        val cropConfigs = listOf(
            // Uncropped Letter
            PageGeometry(0, 612f, 792f, 0f, 0f, 612f, 792f),
            // Non-zero CropBox offset
            PageGeometry(0, 612f, 792f, 36f, 48f, 576f, 744f),
            // Asymmetric CropBox on A4
            PageGeometry(0, 595f, 842f, 24.5f, 31.25f, 560.5f, 810.75f),
        )
        val pans = listOf(
            0f to 0f,
            -120.5f to 45.25f,
            240f to -310.75f,
        )
        val samplePoints = listOf(
            0f to 0f,
            72f to 72f,
            306f to 396f,
            540f to 720f,
            612f to 792f,
            123.45f to 678.9f,
        )

        for (baseGeom in cropConfigs) {
            for (rot in rotations) {
                val geom = baseGeom.copy(rotationDegrees = rot)
                for (zoom in zooms) {
                    val scaleFactor = 1.75f * zoom
                    for ((panX, panY) in pans) {
                        val converter = PdfCoordinateConverter(
                            geometry = geom,
                            scaleFactor = scaleFactor,
                            density = testDensity,
                            panX = panX,
                            panY = panY,
                            zoom = zoom,
                        )
                        for ((px, py) in samplePoints) {
                            // 1. Visual PDF <-> Screen round-trip via visualPdfToScreenMatrix / screenPxToVisualPdf
                            val screenX = converter.visualPdfToScreenMatrix.mapX(px, py)
                            val screenY = converter.visualPdfToScreenMatrix.mapY(px, py)
                            val backVis = converter.screenPxToVisualPdf(screenX, screenY)
                            assertEquals(
                                "Visual X round-trip failed for rot=$rot zoom=$zoom pan=($panX,$panY)",
                                px,
                                backVis.x,
                                0.01f,
                            )
                            assertEquals(
                                "Visual Y round-trip failed for rot=$rot zoom=$zoom pan=($panX,$panY)",
                                py,
                                backVis.y,
                                0.01f,
                            )

                            // 2. Screen -> Visual PDF -> Screen round-trip
                            val rtScreenX = converter.visualPdfToScreenMatrix.mapX(backVis.x, backVis.y)
                            val rtScreenY = converter.visualPdfToScreenMatrix.mapY(backVis.x, backVis.y)
                            assertEquals(screenX, rtScreenX, 0.01f)
                            assertEquals(screenY, rtScreenY, 0.01f)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun testFourCornerCroppedPageExtractionAndScreenHitTesting() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context)
        val tempPdf = java.io.File.createTempFile("four_corners_crop", ".pdf")
        try {
            // Create a page with non-zero CropBox (40, 50) -> (572, 742) (width=532, height=692)
            // and place text runs near all 4 corners of the CropBox!
            com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
                val page = com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle.LETTER)
                page.cropBox = com.tom_roush.pdfbox.pdmodel.common.PDRectangle(40f, 50f, 532f, 692f)
                doc.addPage(page)
                com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { cs ->
                    // Top-Left corner of CropBox: PDF (40 + 20 = 60, 50 + 692 - 30 = 712) -> visual (20, 30)
                    cs.beginText()
                    cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA_BOLD, 12f)
                    cs.newLineAtOffset(60f, 712f)
                    cs.showText("TOP_LEFT_CORNER")
                    cs.endText()

                    // Top-Right corner of CropBox: PDF (40 + 400 = 440, 712) -> visual (400, 30)
                    cs.beginText()
                    cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA_BOLD, 12f)
                    cs.newLineAtOffset(440f, 712f)
                    cs.showText("TOP_RIGHT")
                    cs.endText()

                    // Bottom-Left corner of CropBox: PDF (60, 50 + 30 = 80) -> visual (20, 662)
                    cs.beginText()
                    cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA_BOLD, 12f)
                    cs.newLineAtOffset(60f, 80f)
                    cs.showText("BOTTOM_LEFT")
                    cs.endText()

                    // Bottom-Right corner of CropBox: PDF (440, 80) -> visual (400, 662)
                    cs.beginText()
                    cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA_BOLD, 12f)
                    cs.newLineAtOffset(440f, 80f)
                    cs.showText("BOTTOM_RIGHT")
                    cs.endText()
                }
                doc.save(tempPdf)
            }

            // Read CropBox-relative text positions via read-only PDFTextStripper for screen-space coordinate validation
            val extracted = mutableListOf<com.mattar.app.model.PdfTextBlock>()
            com.tom_roush.pdfbox.pdmodel.PDDocument.load(tempPdf).use { doc ->
                object : com.tom_roush.pdfbox.text.PDFTextStripper() {
                    override fun writeString(
                        text: String?,
                        textPositions: MutableList<com.tom_roush.pdfbox.text.TextPosition>?,
                    ) {
                        val positions = textPositions ?: return
                        val clean = text?.trim().orEmpty()
                        if (clean.isEmpty() || positions.isEmpty()) return
                        val first = positions.first()
                        val last = positions.last()
                        val left = first.xDirAdj
                        val baseline = first.yDirAdj
                        val fs = first.fontSizeInPt.takeIf { it > 0f } ?: 12f
                        val width = (last.xDirAdj + last.widthDirAdj - first.xDirAdj).coerceAtLeast(10f)
                        val top = baseline - fs * 0.85f
                        val bottom = baseline + fs * 0.25f
                        extracted.add(
                            com.mattar.app.model.PdfTextBlock(
                                id = "p0_${extracted.size}",
                                pageIndex = 0,
                                text = clean,
                                x = left,
                                y = top,
                                width = width,
                                height = bottom - top,
                                fontSize = fs,
                                fontName = "Helvetica-Bold",
                                lineCount = 1,
                                baseline = baseline,
                            ),
                        )
                    }
                }.apply {
                    startPage = 1
                    endPage = 1
                }.getText(doc)
            }

            val tl = extracted.first { it.text.contains("TOP_LEFT_CORNER") }
            val tr = extracted.first { it.text.contains("TOP_RIGHT") }
            val bl = extracted.first { it.text.contains("BOTTOM_LEFT") }
            val br = extracted.first { it.text.contains("BOTTOM_RIGHT") }

            // Verify CropBox-relative visual coordinates match expected (20, 30), (400, 30), (20, 662), (400, 662)
            assertEquals(20f, tl.x, 1.0f)
            assertEquals(30f, tl.baseline, 1.0f)
            assertEquals(400f, tr.x, 1.0f)
            assertEquals(30f, tr.baseline, 1.0f)
            assertEquals(20f, bl.x, 1.0f)
            assertEquals(662f, bl.baseline, 1.0f)
            assertEquals(400f, br.x, 1.0f)
            assertEquals(662f, br.baseline, 1.0f)

            // Verify screen-to-page hit-testing across zoom levels 0.5x..5.0x hits each corner block and glyph
            val geom = PageGeometry(0, 612f, 792f, 40f, 50f, 572f, 742f)
            for (zoom in listOf(0.5f, 1.0f, 2.0f, 5.0f)) {
                val conv = PdfCoordinateConverter(geom, scaleFactor = 2.0f * zoom, density = testDensity, zoom = zoom)
                for (cornerBlock in listOf(tl, tr, bl, br)) {
                    val centerX = cornerBlock.bounds.centerX()
                    val centerY = cornerBlock.bounds.centerY()
                    val tapCenterScreenX = conv.visualPdfToScreenMatrix.mapX(centerX, centerY)
                    val tapCenterScreenY = conv.visualPdfToScreenMatrix.mapY(centerX, centerY)
                    val pagePt = conv.screenPxToVisualPdf(tapCenterScreenX, tapCenterScreenY)
                    assertTrue(
                        "Tap center on ${cornerBlock.text} at zoom=$zoom must fall inside block bounds",
                        cornerBlock.bounds.contains(pagePt.x, pagePt.y),
                    )
                    val charIdx = cornerBlock.hitTestCharacterIndex(pagePt.x, pagePt.y)
                    assertTrue(
                        "Hit-tested character index on ${cornerBlock.text} must be inside string",
                        charIdx in 0..cornerBlock.text.length,
                    )
                }
            }
        } finally {
            tempPdf.delete()
        }
    }
}
