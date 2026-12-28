package com.mattar.app.pdf

import com.mattar.app.model.PdfPageInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfDocumentSessionHelperTest {
    @Test
    fun testSafePageSizeCalculations() {
        // Standard A4 aspect ratio: ~1.4142
        val a4 = PdfPageInfo(index = 0, widthPt = 600f, heightPt = 800f)
        val (w, h) = PdfDocumentSession.safePageSize(a4, maxWidth = 1200)

        assertEquals(1200, w)
        assertEquals(1600, h)

        // Landscape page
        val landscape = PdfPageInfo(index = 1, widthPt = 1000f, heightPt = 500f)
        val (wLand, hLand) = PdfDocumentSession.safePageSize(landscape, maxWidth = 800)

        assertEquals(800, wLand)
        assertEquals(400, hLand)
    }

    @Test
    fun testSafePageSizeBoundary() {
        val tiny = PdfPageInfo(index = 0, widthPt = 1f, heightPt = 1f)
        val (w, h) = PdfDocumentSession.safePageSize(tiny, maxWidth = 0)

        assertTrue(w >= 1)
        assertTrue(h >= 1)
    }

    @Test
    fun testComputeSafeRenderDimensions_capsBelowGlAndMemoryLimits() {
        val tallBanner = PdfPageInfo(index = 0, widthPt = 200f, heightPt = 3000f)
        val (w, h) = PdfDocumentSession.computeSafeRenderDimensions(tallBanner, targetWidthPx = 3600)
        assertTrue("Width must respect MAX_RENDER_WIDTH", w <= PdfDocumentSession.MAX_RENDER_WIDTH)
        assertTrue("Height must stay safely under 4096 GL max texture", h <= PdfDocumentSession.MAX_RENDER_HEIGHT)
        assertTrue("Pixel budget must stay bounded", w.toLong() * h.toLong() <= PdfDocumentSession.MAX_RENDER_PIXELS)

        val portrait = PdfPageInfo(index = 1, widthPt = 612f, heightPt = 792f)
        val (pw, ph) = PdfDocumentSession.computeSafeRenderDimensions(portrait, targetWidthPx = 3200)
        assertTrue("Portrait zoomed pixel count bounded", pw.toLong() * ph.toLong() <= PdfDocumentSession.MAX_RENDER_PIXELS)
        assertEquals(0, pw % 4)

        val wideBanner = PdfPageInfo(index = 2, widthPt = 3000f, heightPt = 200f)
        val (ww, wh) = PdfDocumentSession.computeSafeRenderDimensions(wideBanner, targetWidthPx = 3600)
        assertTrue("Wide width bounded", ww <= PdfDocumentSession.MAX_RENDER_WIDTH)
        assertTrue("Wide pixel budget bounded", ww.toLong() * wh.toLong() <= PdfDocumentSession.MAX_RENDER_PIXELS)
        assertEquals(0, ww % 4)
    }
}
