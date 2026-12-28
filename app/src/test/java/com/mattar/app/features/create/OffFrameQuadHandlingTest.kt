package com.mattar.app.features.create

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Rect
import com.mattar.app.features.create.scanner.CropHandle
import com.mattar.app.features.create.scanner.DocumentImageProcessor
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.NormalizedPoint
import com.mattar.app.features.create.scanner.QUAD_COORD_MAX
import com.mattar.app.features.create.scanner.QUAD_COORD_MIN
import com.mattar.app.features.create.scanner.ScannerCoordinateMapper
import com.mattar.app.features.create.scanner.clipPolygonToUnitSquare
import com.mattar.app.features.create.scanner.formatCropHandleReadout
import com.mattar.app.features.create.scanner.mapQuadRawToRotated
import com.mattar.app.features.create.scanner.mapQuadRotatedToRaw
import com.mattar.app.features.create.scanner.nudgeDocumentQuad
import com.mattar.app.features.create.scanner.visibleCropHandleOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OffFrameQuadHandlingTest {
    @Test
    fun documentQuadPreservesBoundedOffFrameCornersThroughOrderWithCornerAndRotations() {
        val offFrame = DocumentQuad(
            topLeft = NormalizedPoint(0.18f, 0.06f),
            topRight = NormalizedPoint(1.06f, 0.12f),
            bottomRight = NormalizedPoint(0.94f, 0.96f),
            bottomLeft = NormalizedPoint(-0.04f, 0.88f),
        )
        assertTrue(offFrame.isWithinBounds())
        assertTrue(offFrame.isPlausiblePage())
        assertTrue(offFrame.visibleIntersectionArea() in 0.5f..0.95f)

        // orderCorners preserves off-frame coordinates within [-0.15, 1.15]
        val ordered = DocumentQuad.orderCorners(offFrame.points().reversed())
        assertEquals(1.06f, ordered.topRight.x, 1e-4f)
        assertEquals(-0.04f, ordered.bottomLeft.x, 1e-4f)

        // withCorner clamps only to [-0.15, 1.15], not [0, 1]
        val updated = offFrame.withCorner(1, NormalizedPoint(1.12f, -0.08f))
        assertEquals(1.12f, updated.topRight.x, 1e-4f)
        assertEquals(-0.08f, updated.topRight.y, 1e-4f)

        val clampedRunaway = offFrame.withCorner(1, NormalizedPoint(1.50f, -0.50f))
        assertEquals(QUAD_COORD_MAX, clampedRunaway.topRight.x, 1e-4f)
        assertEquals(QUAD_COORD_MIN, clampedRunaway.topRight.y, 1e-4f)

        // mapQuadRawToRotated <-> mapQuadRotatedToRaw round-trips across all 4 rotations
        for (deg in listOf(0, 90, 180, 270)) {
            val mapped = mapQuadRawToRotated(offFrame, deg)
            val back = mapQuadRotatedToRaw(mapped, deg)
            assertEquals(offFrame.topRight.x, back.topRight.x, 1e-4f)
            assertEquals(offFrame.bottomLeft.x, back.bottomLeft.x, 1e-4f)
        }

        // Out-of-bounds quad fails isPlausiblePage
        val runaway = offFrame.copy(topRight = NormalizedPoint(1.30f, 0.10f))
        assertFalse(runaway.isWithinBounds())
        assertFalse(runaway.isPlausiblePage())
    }

    @Test
    fun coordinateMapperPreservesCollinearityWithoutPerVertexClamping() {
        val tilted = DocumentQuad(
            topLeft = NormalizedPoint(0.20f, 0.05f),
            topRight = NormalizedPoint(1.05f, 0.15f),
            bottomRight = NormalizedPoint(0.95f, 0.95f),
            bottomLeft = NormalizedPoint(0.10f, 0.85f),
        )

        val fitMapped = ScannerCoordinateMapper.mapAnalysisQuadToFitCenterPreview(
            quad = tilted,
            analysisUprightW = 480,
            analysisUprightH = 640,
            previewW = 900,
            previewH = 1600,
        )
        assertEquals(1.05f, fitMapped.topRight.x, 1e-4f)

        // Sutherland-Hodgman clips polygon cleanly into [0, 1]^2
        val clipped = clipPolygonToUnitSquare(fitMapped.points())
        assertTrue("Expected at least 5 vertices when one corner is clipped", clipped.size >= 5)
        assertTrue(clipped.all { it.x in -1e-5f..1.00001f && it.y in -1e-5f..1.00001f })
    }

    @Test
    fun nudgeReadoutAndVisibleHandleOffsetSupportOffFrameCorners() {
        val offFrame = DocumentQuad(
            topLeft = NormalizedPoint(0.15f, 0.08f),
            topRight = NormalizedPoint(1.08f, 0.10f),
            bottomRight = NormalizedPoint(0.96f, 0.92f),
            bottomLeft = NormalizedPoint(-0.06f, 0.90f),
        )

        val readout = formatCropHandleReadout(offFrame, rotationDeg = 0, handle = CropHandle.TOP_RIGHT)
        assertTrue("Expected readout to report 108% across, got $readout", readout.contains("108%"))

        val blReadout = formatCropHandleReadout(offFrame, rotationDeg = 0, handle = CropHandle.BOTTOM_LEFT)
        assertTrue("Expected readout to report -6% across, got $blReadout", blReadout.contains("-6%"))

        // Nudging an off-frame corner slightly further or inward keeps other corners untouched
        val nudgedInward = nudgeDocumentQuad(
            rawQuad = offFrame,
            rotationDeg = 0,
            handle = CropHandle.TOP_RIGHT,
            dxNorm = -0.04f,
            dyNorm = 0f,
        )
        assertNotNull(nudgedInward)
        assertEquals(1.04f, nudgedInward!!.topRight.x, 1e-4f)
        assertEquals(-0.06f, nudgedInward.bottomLeft.x, 1e-4f)

        // Visible handle anchor stays reachable inside both imageRect and canvas bounds
        val imageRect = Rect(left = 40f, top = 80f, right = 440f, bottom = 680f)
        val canvasW = 480f
        val canvasH = 760f
        val inset = 12f
        val trHandle = visibleCropHandleOffset(offFrame.topRight, imageRect, canvasW, canvasH, inset)
        val blHandle = visibleCropHandleOffset(offFrame.bottomLeft, imageRect, canvasW, canvasH, inset)
        assertTrue(trHandle.x in imageRect.left..imageRect.right && trHandle.y in imageRect.top..imageRect.bottom)
        assertTrue(blHandle.x in imageRect.left..imageRect.right && blHandle.y in imageRect.top..imageRect.bottom)
        assertEquals(imageRect.right, trHandle.x, 1e-3f)
        assertEquals(imageRect.left, blHandle.x, 1e-3f)
    }

    @Test
    fun kotlinFallbackWarpHandlesOffFrameCornersCleanly() {
        val src = Bitmap.createBitmap(160, 200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(src)
        canvas.drawColor(Color.rgb(30, 30, 30))
        val paperPaint = Paint().apply { color = Color.rgb(240, 240, 236) }
        canvas.drawRect(12f, 12f, 148f, 188f, paperPaint)

        val offFrame = DocumentQuad(
            topLeft = NormalizedPoint(-0.10f, -0.06f),
            topRight = NormalizedPoint(1.10f, 0.04f),
            bottomRight = NormalizedPoint(1.05f, 1.08f),
            bottomLeft = NormalizedPoint(-0.04f, 1.04f),
        )
        val warped = DocumentImageProcessor.warpPerspective(src, offFrame, maxOutputLongEdge = 240)
        assertTrue(warped !== src)
        assertTrue(warped.width in 64..240 && warped.height in 64..240)
        // Out-of-frame corner fills cleanly with white background instead of smearing dark border
        assertEquals(Color.WHITE, warped.getPixel(0, 0))
    }
}
