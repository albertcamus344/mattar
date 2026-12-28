package com.mattar.app.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfBoxMemoryImageBoundsTest {
    @Test
    fun normalImages_useFullResolutionWhenWithinBudget() {
        assertEquals(1, PdfBoxMemory.computeSafeImageSubsampling(1600, 1200, targetMaxLongEdge = 1200))
        assertEquals(1, PdfBoxMemory.computeSafeImageSubsampling(2000, 1500, targetMaxLongEdge = 4096))
        assertEquals(1, PdfBoxMemory.computeSafeImageSubsampling(4000, 4000, targetMaxLongEdge = 4096))
    }

    @Test
    fun highResolutionImages_subsampleToStayWithinTargetAndPixelCap() {
        // 4800x3600 targeting 1200 long edge -> subsampling 4 (1200x900)
        assertEquals(4, PdfBoxMemory.computeSafeImageSubsampling(4800, 3600, targetMaxLongEdge = 1200))

        // 8000x8000 (64 MP) with default 4096 edge / 16 MP cap -> subsampling >= 2 (4000x4000 = 16 MP)
        val sub8k = PdfBoxMemory.computeSafeImageSubsampling(8000, 8000)
        assertNotNull(sub8k)
        assertTrue("Expected subsampling >= 2 for 8000x8000, got $sub8k", sub8k!! >= 2)
        val decodedW = (8000L + sub8k - 1L) / sub8k
        val decodedH = (8000L + sub8k - 1L) / sub8k
        assertTrue(decodedW <= PdfBoxMemory.DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE)
        assertTrue(decodedH <= PdfBoxMemory.DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE)
        assertTrue(decodedW * decodedH <= PdfBoxMemory.DEFAULT_MAX_EMBEDDED_IMAGE_PIXELS)

        // 10000x10000 (100 MP, under 256 MP raw cap) -> subsampling 3 -> 3334x3334 = 11.1M px <= 16M px
        val sub10k = PdfBoxMemory.computeSafeImageSubsampling(10_000, 10_000)
        assertNotNull(sub10k)
        val dec10kW = (10_000L + sub10k!! - 1L) / sub10k
        val dec10kH = (10_000L + sub10k - 1L) / sub10k
        assertTrue(dec10kW <= PdfBoxMemory.DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE)
        assertTrue(dec10kH <= PdfBoxMemory.DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE)
        assertTrue(dec10kW * dec10kH <= PdfBoxMemory.DEFAULT_MAX_EMBEDDED_IMAGE_PIXELS)
    }

    @Test
    fun hugeTargetLongEdge_isStillCappedByMaxDecodedDimensionAndPixels() {
        // Even if a caller passes an oversized page-derived targetMaxLongEdge (e.g. 30000),
        // decoded dimensions must still stay within DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE and pixels.
        val sub = PdfBoxMemory.computeSafeImageSubsampling(
            rawWidth = 8000,
            rawHeight = 8000,
            targetMaxLongEdge = 30_000,
        )
        assertNotNull(sub)
        val decW = (8000L + sub!! - 1L) / sub
        val decH = (8000L + sub - 1L) / sub
        assertTrue(decW <= PdfBoxMemory.DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE)
        assertTrue(decH <= PdfBoxMemory.DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE)
        assertTrue(decW * decH <= PdfBoxMemory.DEFAULT_MAX_EMBEDDED_IMAGE_PIXELS)
    }

    @Test
    fun extremeOrOverflowingDimensions_areRejectedSafely() {
        // Exceeds hard raw pixel cap (256 MP): 20000 x 20000 = 400 MP
        assertNull(PdfBoxMemory.computeSafeImageSubsampling(20_000, 20_000))
        // Exceeds hard raw dimension cap (32768)
        assertNull(PdfBoxMemory.computeSafeImageSubsampling(40_000, 100))
        assertNull(PdfBoxMemory.computeSafeImageSubsampling(100, 40_000))
        // Integer overflow safety: 65536 * 65536 wraps to 0 in 32-bit Int, must still be rejected
        assertNull(PdfBoxMemory.computeSafeImageSubsampling(65_536, 65_536))
        assertNull(PdfBoxMemory.computeSafeImageSubsampling(Int.MAX_VALUE, 2))
        assertNull(PdfBoxMemory.computeSafeImageSubsampling(Int.MAX_VALUE, Int.MAX_VALUE))
        // Non-positive dimensions
        assertNull(PdfBoxMemory.computeSafeImageSubsampling(0, 100))
        assertNull(PdfBoxMemory.computeSafeImageSubsampling(100, 0))
        assertNull(PdfBoxMemory.computeSafeImageSubsampling(-100, 100))
        assertNull(PdfBoxMemory.computeSafeImageSubsampling(100, -100))
    }
}
