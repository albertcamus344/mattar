package com.mattar.app.features.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayBoundsGeometryTest {
    private val pageW = 612f
    private val pageH = 792f

    @Test
    fun clampMove_keepsRectStrictlyWithinPageBounds() {
        val rect = OverlayRectPt(100f, 100f, 200f, 180f)

        val pushedTopLeft = OverlayBoundsGeometry.clampMove(rect, -500f, -500f, pageW, pageH)
        assertEquals(0f, pushedTopLeft.left, 0.01f)
        assertEquals(0f, pushedTopLeft.top, 0.01f)
        assertEquals(100f, pushedTopLeft.width, 0.01f)
        assertEquals(80f, pushedTopLeft.height, 0.01f)

        val pushedBottomRight = OverlayBoundsGeometry.clampMove(rect, 900f, 900f, pageW, pageH)
        assertEquals(pageW, pushedBottomRight.right, 0.01f)
        assertEquals(pageH, pushedBottomRight.bottom, 0.01f)
        assertEquals(100f, pushedBottomRight.width, 0.01f)
        assertEquals(80f, pushedBottomRight.height, 0.01f)
    }

    @Test
    fun clampMoveDelta_returnsZeroWhenAlreadyAtEdge() {
        val rect = OverlayRectPt(0f, 0f, 100f, 80f)
        val (dx, dy) = OverlayBoundsGeometry.clampMoveDelta(rect, -24f, -12f, pageW, pageH)
        assertEquals(0f, dx, 0.01f)
        assertEquals(0f, dy, 0.01f)
    }

    @Test
    fun scaleFromTopLeft_clampsToRemainingPageSpaceAndPreservesAspectWhenLocked() {
        val rect = OverlayRectPt(500f, 700f, 580f, 740f) // 80x40 (aspect = 2.0), remaining = 112x92
        val grown = OverlayBoundsGeometry.scaleFromTopLeft(
            rect = rect,
            scaleFactor = 3.0f,
            pageWidthPt = pageW,
            pageHeightPt = pageH,
            aspectLocked = true,
            aspect = 2f,
        )
        assertTrue(grown.right <= pageW + 0.01f)
        assertTrue(grown.bottom <= pageH + 0.01f)
        assertEquals(2f, grown.width / grown.height, 0.02f)
    }

    @Test
    fun resizeHandle_edgeHandlesHonorAspectLockAndStayWithinPageBounds() {
        val rect = OverlayRectPt(200f, 200f, 400f, 300f) // 200x100, aspect = 2.0
        val edgeHandles = listOf(
            ImageDragHandle.TopCenter to (0f to -40f),
            ImageDragHandle.BottomCenter to (0f to 40f),
            ImageDragHandle.MidLeft to (-40f to 0f),
            ImageDragHandle.MidRight to (40f to 0f),
        )
        for ((handle, delta) in edgeHandles) {
            val resized = OverlayBoundsGeometry.resizeHandle(
                rect = rect,
                handle = handle,
                dxPt = delta.first,
                dyPt = delta.second,
                pageWidthPt = pageW,
                pageHeightPt = pageH,
                aspectLocked = true,
                aspect = 2f,
            )
            assertTrue("handle=$handle left=${resized.left}", resized.left >= 0f)
            assertTrue("handle=$handle top=${resized.top}", resized.top >= 0f)
            assertTrue("handle=$handle right=${resized.right}", resized.right <= pageW + 0.01f)
            assertTrue("handle=$handle bottom=${resized.bottom}", resized.bottom <= pageH + 0.01f)
            assertEquals("handle=$handle aspect", 2f, resized.width / resized.height, 0.03f)
        }
    }

    @Test
    fun resizeHandle_unlockedEdgeHandleOnlyChangesDraggedAxis() {
        val rect = OverlayRectPt(200f, 200f, 400f, 300f)
        val stretched = OverlayBoundsGeometry.resizeHandle(
            rect = rect,
            handle = ImageDragHandle.MidRight,
            dxPt = 50f,
            dyPt = 0f,
            pageWidthPt = pageW,
            pageHeightPt = pageH,
            aspectLocked = false,
            aspect = 2f,
        )
        assertEquals(200f, stretched.left, 0.01f)
        assertEquals(450f, stretched.right, 0.01f)
        assertEquals(200f, stretched.top, 0.01f)
        assertEquals(300f, stretched.bottom, 0.01f)
    }
}
