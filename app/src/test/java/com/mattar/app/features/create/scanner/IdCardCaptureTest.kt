package com.mattar.app.features.create.scanner

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class IdCardCaptureTest {
    @Test
    fun compositeIdCardSides_createsPortraitWhiteCanvasWithBothSidesCenteredAndBounded() {
        val front = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(20, 90, 180))
        }
        val back = Bitmap.createBitmap(480, 300, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(180, 60, 40))
        }

        val composite = DocumentImageProcessor.compositeIdCardSides(
            front = front,
            back = back,
            maxOutputLongEdge = 1000,
        )

        assertTrue("Composite must be portrait (h > w)", composite.height > composite.width)
        assertTrue(
            "Composite long edge must not exceed maxOutputLongEdge",
            maxOf(composite.width, composite.height) <= 1000,
        )
        // Outer corner must be white margin
        assertEquals(Color.WHITE, composite.getPixel(2, 2))
        assertEquals(Color.WHITE, composite.getPixel(composite.width - 3, composite.height - 3))
        // Upper middle should contain front card color; lower middle should contain back card color
        val centerX = composite.width / 2
        val upperPixel = composite.getPixel(centerX, composite.height / 3)
        val lowerPixel = composite.getPixel(centerX, (composite.height * 2) / 3)
        assertTrue("Upper half should contain front card pixels", upperPixel != Color.WHITE)
        assertTrue("Lower half should contain back card pixels", lowerPixel != Color.WHITE)

        front.recycle()
        back.recycle()
        composite.recycle()
    }

    @Test
    fun idCardCaptureState_transitionsFrontToBackAndRecyclesOnReset() {
        val front = Bitmap.createBitmap(200, 126, Bitmap.Config.ARGB_8888)
        val thumb = Bitmap.createBitmap(80, 50, Bitmap.Config.ARGB_8888)

        val initial = IdCardCaptureState()
        assertFalse(initial.isCapturingBack)
        assertEquals(IdCardCaptureStep.CAPTURE_FRONT, initial.step)

        val afterFront = initial.withFrontCaptured(front = front, thumbnail = thumb)
        assertTrue(afterFront.isCapturingBack)
        assertEquals(IdCardCaptureStep.CAPTURE_BACK, afterFront.step)
        assertEquals(front, afterFront.frontBitmap)
        assertEquals(thumb, afterFront.frontThumbnail)

        val reset = afterFront.reset(recycleBitmaps = true)
        assertFalse(reset.isCapturingBack)
        assertNull(reset.frontBitmap)
        assertNull(reset.frontThumbnail)
        assertTrue(front.isRecycled)
        assertTrue(thumb.isRecycled)
    }

    @Test
    fun captureCoordinator_inIdCardMode_skipsSpreadSplitAndAutoFlatten() {
        val leftQuad = DocumentQuad(
            NormalizedPoint(0.05f, 0.10f),
            NormalizedPoint(0.48f, 0.10f),
            NormalizedPoint(0.48f, 0.90f),
            NormalizedPoint(0.05f, 0.90f),
        )
        val rightQuad = DocumentQuad(
            NormalizedPoint(0.52f, 0.10f),
            NormalizedPoint(0.95f, 0.10f),
            NormalizedPoint(0.95f, 0.90f),
            NormalizedPoint(0.52f, 0.90f),
        )
        val detection = PageDetectionResult(
            detected = true,
            quad = leftQuad,
            secondaryQuad = rightQuad,
            confidence = 0.92f,
            isDoublePage = true,
            isBookPage = true,
        )

        val idQuads = resolveCaptureQuads(
            detection = detection,
            liveSpreadHint = leftQuad to rightQuad,
            captureMode = ScanCaptureMode.ID_CARD,
        ) { it }
        assertEquals("ID card mode must not split into two book-spread pages", 1, idQuads.size)
        assertFalse(
            "ID card mode must disable book-curve auto-flatten",
            shouldAutoFlattenPage(detection, leftQuad to rightQuad, ScanCaptureMode.ID_CARD),
        )

        val docQuads = resolveCaptureQuads(
            detection = detection,
            liveSpreadHint = leftQuad to rightQuad,
            captureMode = ScanCaptureMode.BOOK,
        ) { it }
        assertEquals("Book mode should keep two-page spread split", 2, docQuads.size)
        assertTrue(
            "Book mode should enable auto-flatten for open book spread",
            shouldAutoFlattenPage(detection, leftQuad to rightQuad, ScanCaptureMode.BOOK),
        )
    }
}
