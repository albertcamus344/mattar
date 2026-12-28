package com.mattar.app.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.roundToLong

class PdfBoxRenderBoundsTest {
    @Test
    fun standardLetterPage_preservesRequestedScalesAcrossAllPipelines() {
        val letterW = 612f
        val letterH = 792f

        // OCR: 216 DPI (3.0f) -> 1836 x 2376 = 4.36M px (well under 12M px / 4096 px cap)
        val ocrScale = PdfBoxRenderBounds.computeSafeScale(
            pageWidthPt = letterW,
            pageHeightPt = letterH,
            rotationDegrees = 0,
            requestedScale = 3.0f,
            maxWidthPx = PdfBoxRenderBounds.OCR_MAX_WIDTH,
            maxHeightPx = PdfBoxRenderBounds.OCR_MAX_HEIGHT,
            maxPixels = PdfBoxRenderBounds.OCR_MAX_PIXELS,
        )
        assertEquals(3.0f, ocrScale!!, 1e-6f)

        // Export: 150 DPI (2.0833f) -> 1275 x 1650 = 2.10M px (well under 16M px / 4096 px cap)
        val exportScale = PdfBoxRenderBounds.computeSafeScale(
            pageWidthPt = letterW,
            pageHeightPt = letterH,
            rotationDegrees = 0,
            requestedScale = 150f / 72f,
            maxWidthPx = PdfBoxRenderBounds.EXPORT_MAX_WIDTH,
            maxHeightPx = PdfBoxRenderBounds.EXPORT_MAX_HEIGHT,
            maxPixels = PdfBoxRenderBounds.EXPORT_MAX_PIXELS,
        )
        assertEquals(150f / 72f, exportScale!!, 1e-6f)

        // Preview: 0.55f to 1.5f
        for (req in listOf(0.55f, 0.75f, 1.5f)) {
            val previewScale = PdfBoxRenderBounds.computeSafeScale(
                pageWidthPt = letterW,
                pageHeightPt = letterH,
                rotationDegrees = 0,
                requestedScale = req,
                maxWidthPx = PdfDocumentSession.MAX_RENDER_WIDTH,
                maxHeightPx = PdfDocumentSession.MAX_RENDER_HEIGHT,
                maxPixels = PdfDocumentSession.MAX_RENDER_PIXELS,
            )
            assertEquals(req, previewScale!!, 1e-6f)
        }
    }

    @Test
    fun hugeSquarePage_14400x14400_isClampedWithinPixelAndDimensionCaps() {
        val budgets = listOf(
            Triple(PdfBoxRenderBounds.OCR_MAX_WIDTH, PdfBoxRenderBounds.OCR_MAX_HEIGHT, PdfBoxRenderBounds.OCR_MAX_PIXELS),
            Triple(PdfBoxRenderBounds.EXPORT_MAX_WIDTH, PdfBoxRenderBounds.EXPORT_MAX_HEIGHT, PdfBoxRenderBounds.EXPORT_MAX_PIXELS),
            Triple(PdfDocumentSession.MAX_RENDER_WIDTH, PdfDocumentSession.MAX_RENDER_HEIGHT, PdfDocumentSession.MAX_RENDER_PIXELS),
        )
        for ((maxW, maxH, maxPixels) in budgets) {
            for (rotation in listOf(0, 90, 180, 270, -90, 450)) {
                val scale = PdfBoxRenderBounds.computeSafeScale(
                    pageWidthPt = 14400f,
                    pageHeightPt = 14400f,
                    rotationDegrees = rotation,
                    requestedScale = 3.0f,
                    maxWidthPx = maxW,
                    maxHeightPx = maxH,
                    maxPixels = maxPixels,
                )
                assertNotNull("Expected bounded scale for 14400x14400 at rotation $rotation", scale)
                assertBounded(14400f, 14400f, rotation, scale!!, maxW, maxH, maxPixels)
            }
        }
    }

    @Test
    fun extremeAspectRatioPage_10x100000_isClampedWithAndWithoutRotation() {
        val budgets = listOf(
            Triple(PdfBoxRenderBounds.OCR_MAX_WIDTH, PdfBoxRenderBounds.OCR_MAX_HEIGHT, PdfBoxRenderBounds.OCR_MAX_PIXELS),
            Triple(PdfBoxRenderBounds.EXPORT_MAX_WIDTH, PdfBoxRenderBounds.EXPORT_MAX_HEIGHT, PdfBoxRenderBounds.EXPORT_MAX_PIXELS),
            Triple(PdfDocumentSession.MAX_RENDER_WIDTH, PdfDocumentSession.MAX_RENDER_HEIGHT, PdfDocumentSession.MAX_RENDER_PIXELS),
        )
        for ((maxW, maxH, maxPixels) in budgets) {
            for (rotation in listOf(0, 90, 180, 270)) {
                val scale = PdfBoxRenderBounds.computeSafeScale(
                    pageWidthPt = 10f,
                    pageHeightPt = 100_000f,
                    rotationDegrees = rotation,
                    requestedScale = 102.4f,
                    maxWidthPx = maxW,
                    maxHeightPx = maxH,
                    maxPixels = maxPixels,
                )
                assertNotNull("Expected bounded scale for 10x100000 at rotation $rotation", scale)
                assertBounded(10f, 100_000f, rotation, scale!!, maxW, maxH, maxPixels)
            }
        }
    }

    @Test
    fun quarterTurnRotation_swapsWidthAndHeightAgainstAsymmetricLimits() {
        // Preview limits are asymmetric: maxWidth = 2048, maxHeight = 2560
        // A 1000 x 2500 page at rotation 0 fits within 2048 x 2560 at scale 1.0f (2.5M px <= 3.14M px).
        val upright = PdfBoxRenderBounds.computeSafeScale(
            pageWidthPt = 1000f,
            pageHeightPt = 2500f,
            rotationDegrees = 0,
            requestedScale = 1.0f,
            maxWidthPx = PdfDocumentSession.MAX_RENDER_WIDTH,
            maxHeightPx = PdfDocumentSession.MAX_RENDER_HEIGHT,
            maxPixels = PdfDocumentSession.MAX_RENDER_PIXELS,
        )
        assertEquals(1.0f, upright!!, 1e-6f)

        // Rotated 90 or 270 degrees, visual dimensions become 2500 x 1000, so width 2500 must clamp to <= 2048.
        for (rot in listOf(90, 270, -90, 450)) {
            val rotated = PdfBoxRenderBounds.computeSafeScale(
                pageWidthPt = 1000f,
                pageHeightPt = 2500f,
                rotationDegrees = rot,
                requestedScale = 1.0f,
                maxWidthPx = PdfDocumentSession.MAX_RENDER_WIDTH,
                maxHeightPx = PdfDocumentSession.MAX_RENDER_HEIGHT,
                maxPixels = PdfDocumentSession.MAX_RENDER_PIXELS,
            )
            assertNotNull(rotated)
            assertTrue("Expected scale < 1.0 for rotated 2500-wide page, got $rotated", rotated!! < 0.85f)
            assertBounded(
                1000f,
                2500f,
                rot,
                rotated,
                PdfDocumentSession.MAX_RENDER_WIDTH,
                PdfDocumentSession.MAX_RENDER_HEIGHT,
                PdfDocumentSession.MAX_RENDER_PIXELS,
            )
        }
    }

    @Test
    fun invalidOrNonFiniteInputs_returnNull() {
        assertNull(PdfBoxRenderBounds.computeSafeScale(0f, 792f, 0, 1f, 2048, 2560, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(612f, 0f, 0, 1f, 2048, 2560, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(-612f, 792f, 0, 1f, 2048, 2560, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(612f, -792f, 0, 1f, 2048, 2560, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(Float.NaN, 792f, 0, 1f, 2048, 2560, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(612f, Float.POSITIVE_INFINITY, 0, 1f, 2048, 2560, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(612f, 792f, 0, 0f, 2048, 2560, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(612f, 792f, 0, -1f, 2048, 2560, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(612f, 792f, 0, Float.NaN, 2048, 2560, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(612f, 792f, 0, Float.POSITIVE_INFINITY, 2048, 2560, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(612f, 792f, 0, 1f, 0, 2560, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(612f, 792f, 0, 1f, 2048, 0, 3_145_728L))
        assertNull(PdfBoxRenderBounds.computeSafeScale(612f, 792f, 0, 1f, 2048, 2560, 0L))
    }

    private fun assertBounded(
        pageWidthPt: Float,
        pageHeightPt: Float,
        rotationDegrees: Int,
        scale: Float,
        maxW: Int,
        maxH: Int,
        maxPixels: Long,
    ) {
        val normRot = ((rotationDegrees % 360) + 360) % 360
        val visualW = if (normRot == 90 || normRot == 270) pageHeightPt else pageWidthPt
        val visualH = if (normRot == 90 || normRot == 270) pageWidthPt else pageHeightPt
        val renderedW = max(1L, (visualW.toDouble() * scale.toDouble()).roundToLong())
        val renderedH = max(1L, (visualH.toDouble() * scale.toDouble()).roundToLong())
        assertTrue("Rendered width $renderedW exceeds maxW $maxW (rot=$rotationDegrees)", renderedW <= maxW)
        assertTrue("Rendered height $renderedH exceeds maxH $maxH (rot=$rotationDegrees)", renderedH <= maxH)
        assertTrue(
            "Rendered pixels ${renderedW * renderedH} exceed maxPixels $maxPixels (rot=$rotationDegrees)",
            renderedW * renderedH <= maxPixels,
        )
    }
}
