package com.mattar.app.features.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-Kotlin unit tests verifying full-range render width quantization buckets with no raw
 * pass-through below 1120px.
 */
class RenderWidthQuantizationTest {
    private val expectedBuckets = setOf(512, 768, 1024, 1536, 2048)

    @Test
    fun quantizeRenderWidthPx_mapsFullRange120To2048IntoDiscreteBuckets() {
        val observedBuckets = mutableSetOf<Int>()
        var previous = 0
        for (widthPx in 120..2048) {
            val quantized = quantizeRenderWidthPx(widthPx)
            assertTrue(
                "Width $widthPx mapped to unexpected bucket $quantized",
                quantized in expectedBuckets,
            )
            assertTrue(
                "Quantized width must be monotonically non-decreasing: prev=$previous, curr=$quantized at $widthPx",
                quantized >= previous,
            )
            assertTrue(
                "Quantized width $quantized must be >= requested width $widthPx so settled text stays crisp",
                quantized >= widthPx,
            )
            observedBuckets += quantized
            previous = quantized
        }
        assertEquals(expectedBuckets, observedBuckets)
    }

    @Test
    fun quantizeRenderWidthPx_noRawPassThroughBelow1120Pixels() {
        // Verify representative 720p and 1080p pinch widths below 1120px collapse into discrete buckets
        assertEquals(512, quantizeRenderWidthPx(120))
        assertEquals(512, quantizeRenderWidthPx(400))
        assertEquals(512, quantizeRenderWidthPx(512))

        assertEquals(768, quantizeRenderWidthPx(513))
        assertEquals(768, quantizeRenderWidthPx(664)) // 720p 1.0x
        assertEquals(768, quantizeRenderWidthPx(768))

        assertEquals(1024, quantizeRenderWidthPx(769))
        assertEquals(1024, quantizeRenderWidthPx(996)) // 1080p 1.0x
        assertEquals(1024, quantizeRenderWidthPx(1024))

        assertEquals(1536, quantizeRenderWidthPx(1025))
        assertEquals(1536, quantizeRenderWidthPx(1116))
        assertEquals(1536, quantizeRenderWidthPx(1120))
        assertEquals(1536, quantizeRenderWidthPx(1536))

        assertEquals(2048, quantizeRenderWidthPx(1537))
        assertEquals(2048, quantizeRenderWidthPx(2048))
    }

    @Test
    fun quantizeRenderWidthPx_clampsOutOfRangeInputsSafely() {
        assertEquals(512, quantizeRenderWidthPx(0))
        assertEquals(512, quantizeRenderWidthPx(-50))
        assertEquals(2048, quantizeRenderWidthPx(2500))
        assertEquals(2048, quantizeRenderWidthPx(10_000))
    }
}
