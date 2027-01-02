package com.mattar.app.features.create

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CaptureResult
import android.media.Image
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.camera.core.impl.TagBundle
import androidx.camera.core.impl.utils.ExifData
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.create.scanner.AutoScanPhase
import com.mattar.app.features.create.scanner.AutoScanTracker
import com.mattar.app.features.create.scanner.CameraAfFocusMonitor
import com.mattar.app.features.create.scanner.DocumentEdgeDetector
import com.mattar.app.features.create.scanner.DocumentImageProcessor
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.LitertDocumentDetector
import com.mattar.app.features.create.scanner.NativeScannerBridge
import com.mattar.app.features.create.scanner.NormalizedPoint
import com.mattar.app.features.create.scanner.PageDetectionResult
import com.mattar.app.features.create.scanner.ScannerCoordinateMapper
import com.mattar.app.features.create.scanner.mapPointRawToRotated
import com.mattar.app.features.create.scanner.mapQuadRawToRotated
import com.mattar.app.features.create.scanner.mapQuadRotatedToRaw
import com.mattar.app.features.create.scanner.normalizeRotationDegrees
import com.mattar.app.features.create.scanner.rotateBitmapOrthogonal
import com.mattar.app.features.create.scanner.splitQuadAlongDisplaySpine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DocumentScannerEngineTest {
    private fun buildPixelDocumentBitmap(w: Int = 400, h: Int = 560): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        val desk = Color.rgb(34, 37, 42)
        val paper = Color.rgb(245, 243, 236)
        val ink = Color.rgb(30, 34, 40)

        for (y in 0 until h) {
            for (x in 0 until w) {
                val insidePaper = x in (w / 10)..(w * 9 / 10) && y in (h / 12)..(h * 11 / 12)
                var c = if (insidePaper) paper else desk
                if (insidePaper && y in (h / 4)..(h * 3 / 4) && y % 28 in 0..4 && x in (w / 6)..(w * 5 / 6)) {
                    c = ink
                }
                pixels[y * w + x] = c
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }

    @Test
    fun edgeDetectorFindsBrightDocumentOnDarkDesk() {
        val bmp = buildPixelDocumentBitmap()
        val result = DocumentEdgeDetector.detectFromBitmap(bmp)
        assertTrue("Expected document to be detected, got conf=${result.confidence}", result.detected)
        assertTrue("Expected plausible page quad", result.quad.isPlausiblePage())
        assertTrue("Expected quad topLeft near 0.10, got ${result.quad.topLeft}", result.quad.topLeft.x in 0.05f..0.16f)
        assertTrue("Expected quad bottomRight near 0.90, got ${result.quad.bottomRight}", result.quad.bottomRight.x in 0.84f..0.95f)
    }

    @Test
    fun perspectiveAutocropProducesUprightRectangularPage() {
        val bmp = buildPixelDocumentBitmap(900, 1240)
        val quad = DocumentQuad(
            topLeft = NormalizedPoint(0.10f, 0.08f),
            topRight = NormalizedPoint(0.90f, 0.08f),
            bottomRight = NormalizedPoint(0.90f, 0.92f),
            bottomLeft = NormalizedPoint(0.10f, 0.92f),
        )
        val warped = DocumentImageProcessor.warpPerspective(bmp, quad)
        assertTrue(warped.width > 500)
        assertTrue(warped.height > 800)
    }

    @Test
    fun fingerAutoRemovalDetectsAndCleansEdgeThumb() {
        val w = 400
        val h = 560
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        val paper = Color.rgb(246, 245, 240)
        val skin = Color.rgb(205, 148, 118)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = (x - 385f) / 48f
                val dy = (y - 280f) / 56f
                pixels[y * w + x] = if (dx * dx + dy * dy <= 1f) skin else paper
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)

        val (cleaned, report) = DocumentImageProcessor.removeFingersAndThumbs(bmp)
        assertTrue("Expected thumb to be detected", report.fingersDetected)
        assertTrue("Expected non-zero removed area", report.removedAreaPct > 0.2f)

        val sample = cleaned.getPixel(375, 280)
        val lum = (Color.red(sample) * 77 + Color.green(sample) * 150 + Color.blue(sample) * 29) shr 8
        assertTrue("Expected thumb region to be inpainted to paper brightness, got lum=$lum", lum > 200)
    }

    @Test
    fun pageCleaningRemovesUnevenShadowGradient() {
        val bmp = Bitmap.createBitmap(320, 420, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(320 * 420)
        for (y in 0 until 420) {
            for (x in 0 until 320) {
                val v = (135 + (x * 105) / 320).coerceIn(0, 255)
                pixels[y * 320 + x] = Color.rgb(v, v, v)
            }
        }
        bmp.setPixels(pixels, 0, 320, 0, 0, 320, 420)

        val cleaned = DocumentImageProcessor.cleanDocumentPage(bmp, 0.9f)
        val leftSample = Color.red(cleaned.getPixel(40, 210))
        val rightSample = Color.red(cleaned.getPixel(280, 210))
        assertTrue("Expected left shadowed side to brighten significantly, got $leftSample", leftSample > 210)
        assertTrue("Expected uniform paper brightness, diff=${abs(rightSample - leftSample)}", abs(rightSample - leftSample) < 25)
    }

    @Test
    fun flatteningAndAllFilterPresetsExecuteCleanly() {
        val bmp = buildPixelDocumentBitmap(320, 440)
        val flattened = DocumentImageProcessor.flattenCurvedPage(bmp, 0.7f)
        assertEquals(bmp.width, flattened.width)
        assertEquals(bmp.height, flattened.height)

        for (preset in ScanFilterPreset.entries) {
            val out = NativeScannerBridge.processPage(
                rawBitmap = bmp,
                quad = DocumentQuad.FULL_FRAME,
                rotationDeg = 0,
                filter = preset,
                cleanPage = true,
                cleanStrength = 0.65f,
                flattenPage = true,
                flattenStrength = 0.65f,
                removeFingers = true,
                maxOutputLongEdge = 1600,
            ).bitmap
            assertTrue("Filter ${preset.name} returned invalid bitmap", out.width >= 64 && out.height >= 64)
        }
    }

    @Test
    fun autoScanTrackerLocksAndTriggersAfterSteadyHold() {
        val tracker = AutoScanTracker(holdDurationMs = 1000L, cooldownMs = 2000L)
        val quad = DocumentQuad.DEFAULT_INSET
        val det = PageDetectionResult(quad = quad, confidence = 0.85f, detected = true, edgeStrength = 0.8f)

        val s1 = tracker.update(det, autoScanEnabled = true, nowMs = 5000L)
        assertFalse(s1.shouldAutoCapture)
        assertEquals(AutoScanPhase.ALIGNING, s1.phase)

        val s2 = tracker.update(det, autoScanEnabled = true, nowMs = 5500L)
        assertFalse(s2.shouldAutoCapture)
        assertEquals(AutoScanPhase.HOLD_STEADY, s2.phase)

        val s3 = tracker.update(det, autoScanEnabled = true, nowMs = 6600L)
        assertTrue("Expected autoscan to trigger after steady hold", s3.shouldAutoCapture)
        assertEquals(AutoScanPhase.CAPTURING, s3.phase)

        val s4 = tracker.update(det, autoScanEnabled = true, nowMs = 7000L)
        assertFalse(s4.shouldAutoCapture)
    }

    @Test
    fun autoScanTrackerBlocksWhenUnfocusedOrMovingOrBlurry() {
        val tracker = AutoScanTracker(holdDurationMs = 500L, cooldownMs = 1000L)
        val quad = DocumentQuad.DEFAULT_INSET
        val sharpDet = PageDetectionResult(quad = quad, confidence = 0.9f, detected = true, sharpness = 120f)
        val blurryDet = sharpDet.copy(sharpness = 5f)

        tracker.update(sharpDet, autoScanEnabled = true, nowMs = 5000L)
        val unfocused = tracker.update(sharpDet, autoScanEnabled = true, nowMs = 5800L, isFocusLocked = false)
        assertFalse(unfocused.shouldAutoCapture)
        assertEquals("Focusing…", unfocused.statusHint)

        val moving = tracker.update(sharpDet, autoScanEnabled = true, nowMs = 6200L, isGyroSteady = false)
        assertFalse(moving.shouldAutoCapture)
        assertEquals("Hold phone steady", moving.statusHint)

        val blurry = tracker.update(blurryDet, autoScanEnabled = true, nowMs = 6600L)
        assertFalse(blurry.shouldAutoCapture)
        assertTrue(blurry.statusHint.contains("blurry", ignoreCase = true))
    }

    @Test
    fun litertHeatmapDecoderExtractsSubpixelCornersAccurately() {
        val w = 128
        val h = 128
        val heatmaps = FloatArray(w * h * 4)
        // Expected normalized corners: TL(0.14, 0.12), TR(0.86, 0.15), BR(0.88, 0.89), BL(0.11, 0.86)
        val targets = arrayOf(
            0.14f to 0.12f,
            0.86f to 0.15f,
            0.88f to 0.89f,
            0.11f to 0.86f,
        )
        for (ch in 0 until 4) {
            val cx = targets[ch].first * w - 0.5f
            val cy = targets[ch].second * h - 0.5f
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val dx = x - cx
                    val dy = y - cy
                    // Realistic DocAligner FP16 peak amplitude (~0.09) with sigma = 1.6 px
                    val v = 0.09f * kotlin.math.exp(-(dx * dx + dy * dy) / (2f * 1.6f * 1.6f))
                    heatmaps[(y * w + x) * 4 + ch] = v
                }
            }
        }

        val res = LitertDocumentDetector.decodeCornerHeatmaps(heatmaps, w, h)
        assertTrue("Expected valid heatmap decode, got $res", res.valid)
        assertTrue("Expected high confidence >= 0.70, got ${res.confidence}", res.confidence >= 0.70f)
        assertEquals(0.14f, res.quad.topLeft.x, 0.01f)
        assertEquals(0.12f, res.quad.topLeft.y, 0.01f)
        assertEquals(0.86f, res.quad.topRight.x, 0.01f)
        assertEquals(0.15f, res.quad.topRight.y, 0.01f)
        assertEquals(0.88f, res.quad.bottomRight.x, 0.01f)
        assertEquals(0.89f, res.quad.bottomRight.y, 0.01f)
        assertEquals(0.11f, res.quad.bottomLeft.x, 0.01f)
        assertEquals(0.86f, res.quad.bottomLeft.y, 0.01f)
    }

    @Test
    fun litertHeatmapDecoderRejectsDeadAndDegenerateHeatmaps() {
        val w = 128
        val h = 128
        // Dead / empty heatmap
        val dead = FloatArray(w * h * 4)
        val deadRes = LitertDocumentDetector.decodeCornerHeatmaps(dead, w, h)
        assertFalse("Expected dead heatmap to be rejected", deadRes.valid)

        // Degenerate: all 4 corners stacked at the center
        val stacked = FloatArray(w * h * 4)
        for (ch in 0 until 4) {
            stacked[(64 * w + 64) * 4 + ch] = 0.12f
        }
        val stackedRes = LitertDocumentDetector.decodeCornerHeatmaps(stacked, w, h)
        assertFalse("Expected collapsed quad to be rejected", stackedRes.valid)
    }

    @Test
    fun bookSpreadDetectorFindsSpineAndSplitsIntoTwoPages() {
        val w = 480
        val h = 360
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val inBook = x in 28..(w - 28) && y in 24..(h - 24)
                val v = if (!inBook) {
                    42
                } else {
                    // Dark binding valley centered at x = 240
                    val distSpine = kotlin.math.abs(x - w / 2)
                    if (distSpine < 18) (135 + distSpine * 5).coerceAtMost(238) else 238
                }
                pixels[y * w + x] = Color.rgb(v, v, v)
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)

        val res = DocumentEdgeDetector.detectBookFromBitmap(bmp, twoPageSpread = true)
        assertTrue("Expected 2-page book spread to be detected, got $res", res.detected)
        val spine = res.spineX ?: 0f
        assertTrue("Expected spine near 0.50, got $spine", spine in 0.42f..0.58f)

        val (leftQ, rightQ) = DocumentQuad.splitAlongSpine(res.quad, spine)
        assertTrue(leftQ.isPlausiblePage())
        assertTrue(rightQ.isPlausiblePage())
        assertTrue(leftQ.topRight.x < rightQ.topRight.x)
    }

    @Test
    fun singleBookPageDetectorHandlesCloseUpPageWithSideGutter() {
        val w = 360
        val h = 480
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Close-up book page filling ~90% of frame with left binding gutter at x = 45..62
                val v = when {
                    x < 12 || x > w - 12 || y < 14 || y > h - 14 -> 45
                    x in 46..62 -> 128
                    else -> 240
                }
                pixels[y * w + x] = Color.rgb(v, v, v)
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)

        val res = DocumentEdgeDetector.detectBookFromBitmap(bmp, twoPageSpread = false)
        assertTrue("Expected single book page to be detected, got $res", res.detected)
        assertTrue("Expected left edge to snap near gutter (>= 0.10), got ${res.quad.topLeft.x}", res.quad.topLeft.x >= 0.10f)
    }

    @Test
    fun autoScanTrackerHysteresisSurvivesTransientFlicker() {
        val tracker = AutoScanTracker(holdDurationMs = 800L, cooldownMs = 1500L, maxGraceFrames = 2)
        val quad = DocumentQuad.DEFAULT_INSET
        val good = PageDetectionResult(quad = quad, confidence = 0.88f, detected = true, sharpness = 110f)
        val miss = PageDetectionResult(quad = quad, confidence = 0.10f, detected = false, sharpness = 110f)

        tracker.update(good, autoScanEnabled = true, nowMs = 5000L)
        val steady = tracker.update(good, autoScanEnabled = true, nowMs = 5300L)
        assertEquals(AutoScanPhase.HOLD_STEADY, steady.phase)

        // Single dropped frame should hold lock-on smoothly without resetting
        val flicker = tracker.update(miss, autoScanEnabled = true, nowMs = 5450L)
        assertTrue("Expected hysteresis to keep page detected on 1-frame flicker", flicker.detected)
        assertEquals(AutoScanPhase.HOLD_STEADY, flicker.phase)
        assertTrue("Expected stability progress preserved > 0", flicker.stabilityProgress > 0f)

        // Next good frame completes auto-capture smoothly
        val done = tracker.update(good, autoScanEnabled = true, nowMs = 6200L)
        assertTrue("Expected auto-capture to fire after brief flicker", done.shouldAutoCapture)
    }

    @Test
    fun recommendFilterPresetPicksBwForPureTextAndEnhancedColorForIllustratedPage() {
        // Pure monochrome printed book page (white paper + dark gray text lines)
        val bwBmp = Bitmap.createBitmap(160, 200, Bitmap.Config.ARGB_8888)
        for (y in 0 until 200) {
            for (x in 0 until 160) {
                val isInk = y in 24..176 && x in 20..140 && (y % 14) < 3
                val v = if (isInk) 32 else 242
                bwBmp.setPixel(x, y, Color.rgb(v, v, v))
            }
        }
        assertEquals(
            ScanFilterPreset.BW_DOCUMENT,
            DocumentImageProcessor.recommendFilterPreset(bwBmp),
        )

        // Illustrated textbook page with vivid colored chart
        val colorBmp = Bitmap.createBitmap(160, 200, Bitmap.Config.ARGB_8888)
        for (y in 0 until 200) {
            for (x in 0 until 160) {
                val c = when {
                    x in 40..120 && y in 50..120 -> Color.rgb(220, 48, 48)
                    else -> Color.rgb(242, 240, 236)
                }
                colorBmp.setPixel(x, y, c)
            }
        }
        assertEquals(
            ScanFilterPreset.ENHANCED_COLOR,
            DocumentImageProcessor.recommendFilterPreset(colorBmp),
        )
    }

    @Test
    fun fitCenterCoordinateMapperPreservesExact3x4FovAndLetterboxesCorrectly() {
        val quad = DocumentQuad.fromRectPct(0.10f, 0.15f, 0.90f, 0.85f)
        // Exact 3:4 match -> 1:1 identity (zero crop / zero zoom mismatch)
        val same = ScannerCoordinateMapper.mapAnalysisQuadToFitCenterPreview(
            quad = quad,
            analysisUprightW = 480,
            analysisUprightH = 640,
            previewW = 900,
            previewH = 1200,
        )
        assertEquals(0.10f, same.topLeft.x, 1e-4f)
        assertEquals(0.15f, same.topLeft.y, 1e-4f)
        assertEquals(0.90f, same.bottomRight.x, 1e-4f)
        assertEquals(0.85f, same.bottomRight.y, 1e-4f)

        // Taller container (9:16) with 3:4 source -> letterboxed vertically, X unchanged
        val letterboxed = ScannerCoordinateMapper.mapAnalysisQuadToFitCenterPreview(
            quad = quad,
            analysisUprightW = 480,
            analysisUprightH = 640,
            previewW = 900,
            previewH = 1600,
        )
        assertEquals(0.10f, letterboxed.topLeft.x, 1e-4f)
        assertTrue("Expected Y inset for vertical letterbox", letterboxed.topLeft.y > 0.20f)
        assertTrue("Expected bottom Y inset for vertical letterbox", letterboxed.bottomRight.y < 0.80f)
    }

    @Test
    fun autoScanTrackerTracksDoublePageSpreadAndGuardsDuplicatePageUntilFlipped() {
        val tracker = AutoScanTracker(holdDurationMs = 500L, cooldownMs = 600L)
        val leftQ = DocumentQuad.fromRectPct(0.04f, 0.15f, 0.49f, 0.85f)
        val rightQ = DocumentQuad.fromRectPct(0.51f, 0.15f, 0.96f, 0.85f)
        val fpPage1 = FloatArray(256) { i -> if (i % 2 == 0) 25f else -25f }
        val fpPage2 = FloatArray(256) { i -> if (i % 3 == 0) -30f else 15f }

        val spread1 = PageDetectionResult(
            quad = leftQ,
            secondaryQuad = rightQ,
            isDoublePage = true,
            confidence = 0.88f,
            detected = true,
            sharpness = 120f,
            lumaFingerprint = fpPage1,
        )

        tracker.update(spread1, autoScanEnabled = true, nowMs = 1000L)
        val locking = tracker.update(spread1, autoScanEnabled = true, nowMs = 1250L)
        assertTrue("Expected double page flag preserved", locking.isDoublePage)
        assertTrue("Expected secondaryQuad present", locking.secondaryQuad != null)

        val fired = tracker.update(spread1, autoScanEnabled = true, nowMs = 1750L)
        assertTrue("Expected auto-capture to fire", fired.shouldAutoCapture)
        assertTrue("Expected in-flight capture token", fired.captureToken != null)
        tracker.commitCapturedFingerprint(
            pageKey = "spread-1",
            fp = fpPage1,
            captureToken = fired.captureToken,
        )

        // Holding the exact same page after cooldown should show "Page already scanned" and not re-fire
        val dup = tracker.update(spread1, autoScanEnabled = true, nowMs = 3000L)
        assertEquals(AutoScanPhase.ALREADY_SCANNED, dup.phase)
        assertTrue("Expected duplicate page guard active", dup.isDuplicatePage)
        assertEquals("Page already scanned", dup.statusHint)
        assertTrue("Should not re-capture same page", !dup.shouldAutoCapture)

        // Flipping to a new page clears duplicate guard after 3 consecutive steady frames
        val spread2 = spread1.copy(lumaFingerprint = fpPage2)
        tracker.update(spread2, autoScanEnabled = true, nowMs = 3200L)
        tracker.update(spread2, autoScanEnabled = true, nowMs = 3300L)
        val cleared = tracker.update(spread2, autoScanEnabled = true, nowMs = 3400L)
        assertTrue("Duplicate guard should clear after flipping page", !cleared.isDuplicatePage)
    }

    @Test
    fun autoScanTrackerShiftTolerantHighPassZnccBlocksJitterRescanAndAllowsNewPage() {
        val tracker = AutoScanTracker(holdDurationMs = 400L, cooldownMs = 500L)
        val q = DocumentQuad.fromRectPct(0.08f, 0.12f, 0.92f, 0.88f)
        val n = 20

        // Deterministic 20x20 ink pattern for Page A
        val pageA = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            (((x * 17 + y * 31) % 13) - 6).toFloat()
        }
        // Page A shifted by (+1, +1) cell (simulating handheld jitter / slight corner drift)
        val pageAShifted = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            val sx = (x - 1).coerceAtLeast(0)
            val sy = (y - 1).coerceAtLeast(0)
            pageA[sy * n + sx]
        }
        // Completely different 20x20 ink pattern for Page B
        val pageB = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            (((x * 23 + y * 7 + x * y) % 11) - 5).toFloat()
        }

        val detA = PageDetectionResult(
            quad = q, confidence = 0.90f, detected = true, sharpness = 140f, lumaFingerprint = pageA,
        )
        tracker.update(detA, autoScanEnabled = true, nowMs = 1000L)
        tracker.update(detA, autoScanEnabled = true, nowMs = 1200L)
        val cap1 = tracker.update(detA, autoScanEnabled = true, nowMs = 1600L)
        assertTrue("First capture should fire", cap1.shouldAutoCapture)
        tracker.commitCapturedFingerprint(
            pageKey = "page-a",
            fp = pageA,
            captureToken = cap1.captureToken,
        )

        // Holding over Page A with +-1 cell shift for 10 frames must NEVER re-capture
        val detAShifted = detA.copy(lumaFingerprint = pageAShifted)
        for (i in 1..10) {
            val s = tracker.update(detAShifted, autoScanEnabled = true, nowMs = 2200L + i * 150L)
            assertEquals(AutoScanPhase.ALREADY_SCANNED, s.phase)
            assertTrue("Shifted same page must stay locked", s.isDuplicatePage)
            assertTrue("Shifted same page must never re-capture", !s.shouldAutoCapture)
        }

        // Switching to Page B unlocks cleanly within 3 frames and does NOT falsely show already scanned
        val detB = detA.copy(lumaFingerprint = pageB)
        tracker.update(detB, autoScanEnabled = true, nowMs = 4000L)
        tracker.update(detB, autoScanEnabled = true, nowMs = 4150L)
        val unlocked = tracker.update(detB, autoScanEnabled = true, nowMs = 4300L)
        assertTrue("New page should unlock duplicate guard", !unlocked.isDuplicatePage)
        assertTrue("New page should not show ALREADY_SCANNED", unlocked.phase != AutoScanPhase.ALREADY_SCANNED)
    }

    @Test
    fun yuvExtractMatchesReferenceAcrossAllRotations() {
        val srcW = 64
        val srcH = 48
        val halfW = (srcW + 1) / 2
        val halfH = (srcH + 1) / 2
        val yBytes = ByteArray(srcW * srcH) { idx -> ((idx * 13 + 29) and 0xFF).toByte() }
        val uBytes = ByteArray(halfW * halfH) { idx -> (100 + (idx % 50)).toByte() }
        val vBytes = ByteArray(halfW * halfH) { idx -> (140 - (idx % 40)).toByte() }

        val outRgb = FloatArray(LitertDocumentDetector.INPUT_SIZE * LitertDocumentDetector.INPUT_SIZE * 3)
        val outLuma = ByteArray(LitertDocumentDetector.LUMA_MAX_DIM * LitertDocumentDetector.LUMA_MAX_DIM)
        val inv255 = 1f / 255f

        for (rotation in intArrayOf(0, 90, 180, 270)) {
            val lw = if (rotation == 90 || rotation == 270) 180 else 240
            val lh = if (rotation == 90 || rotation == 270) 240 else 180
            LitertDocumentDetector.extractYuvToRgbFloatsAndLuma(
                yBytes = yBytes,
                yLimit = yBytes.size,
                yRowStride = srcW,
                yPixelStride = 1,
                uBytes = uBytes,
                uLimit = uBytes.size,
                uRowStride = halfW,
                uPixelStride = 1,
                vBytes = vBytes,
                vLimit = vBytes.size,
                vRowStride = halfW,
                vPixelStride = 1,
                srcW = srcW,
                srcH = srcH,
                rotation = rotation,
                outRgbFloats = outRgb,
                outLuma = outLuma,
                lumaW = lw,
                lumaH = lh,
            )

            // Spot-check RGB pixels against direct unhoisted rotation math
            for (uy in intArrayOf(0, 37, 128, 255)) {
                val ny = (uy + 0.5f) / LitertDocumentDetector.INPUT_SIZE
                for (ux in intArrayOf(0, 53, 128, 255)) {
                    val nx = (ux + 0.5f) / LitertDocumentDetector.INPUT_SIZE
                    val sxNorm = when (rotation) {
                        90 -> ny
                        180 -> 1f - nx
                        270 -> 1f - ny
                        else -> nx
                    }
                    val syNorm = when (rotation) {
                        90 -> 1f - nx
                        180 -> 1f - ny
                        270 -> nx
                        else -> ny
                    }
                    val sx = (sxNorm * srcW).toInt().coerceIn(0, srcW - 1)
                    val sy = (syNorm * srcH).toInt().coerceIn(0, srcH - 1)
                    val yVal = yBytes[sy * srcW + sx].toInt() and 0xFF
                    val cx = (sx shr 1).coerceIn(0, halfW - 1)
                    val cy = (sy shr 1).coerceIn(0, halfH - 1)
                    val uVal = (uBytes[cy * halfW + cx].toInt() and 0xFF) - 128
                    val vVal = (vBytes[cy * halfW + cx].toInt() and 0xFF) - 128
                    val expR = (yVal + ((359 * vVal) shr 8)).coerceIn(0, 255) * inv255
                    val expG = (yVal - ((88 * uVal + 183 * vVal) shr 8)).coerceIn(0, 255) * inv255
                    val expB = (yVal + ((454 * uVal) shr 8)).coerceIn(0, 255) * inv255
                    val base = (uy * LitertDocumentDetector.INPUT_SIZE + ux) * 3
                    assertEquals("rot=$rotation R at ($ux,$uy)", expR, outRgb[base], 1e-6f)
                    assertEquals("rot=$rotation G at ($ux,$uy)", expG, outRgb[base + 1], 1e-6f)
                    assertEquals("rot=$rotation B at ($ux,$uy)", expB, outRgb[base + 2], 1e-6f)
                }
            }

            // Spot-check luma grid pixels
            for (uy in intArrayOf(0, lh / 2, lh - 1)) {
                val ny = (uy + 0.5f) / lh
                for (ux in intArrayOf(0, lw / 2, lw - 1)) {
                    val nx = (ux + 0.5f) / lw
                    val sxNorm = when (rotation) {
                        90 -> ny
                        180 -> 1f - nx
                        270 -> 1f - ny
                        else -> nx
                    }
                    val syNorm = when (rotation) {
                        90 -> 1f - nx
                        180 -> 1f - ny
                        270 -> nx
                        else -> ny
                    }
                    val sx = (sxNorm * srcW).toInt().coerceIn(0, srcW - 1)
                    val sy = (syNorm * srcH).toInt().coerceIn(0, srcH - 1)
                    assertEquals(
                        "rot=$rotation luma at ($ux,$uy)",
                        yBytes[sy * srcW + sx],
                        outLuma[uy * lw + ux],
                    )
                }
            }
        }
    }

    @Test
    fun unifiedNativeBridgeDetectWithSharpnessHandlesNativeOrFallback() {
        val w = 160
        val h = 200
        val luma = ByteArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val inside = x in 20..140 && y in 20..180
            val v = if (inside) {
                if (y % 10 == 0 && x in 32..128) 40 else 230
            } else {
                45
            }
            v.toByte()
        }
        val unified = NativeScannerBridge.detectPageQuadWithSharpness(
            luma = luma,
            width = w,
            height = h,
            sharpnessQuad = DocumentQuad.DEFAULT_INSET,
        )
        if (unified != null) {
            assertTrue("Expected document detected via unified native call", unified.detected)
            assertTrue("Expected positive sharpness, got ${unified.sharpness}", unified.sharpness > 0f)
        }
    }

    @Test
    fun cameraAfFocusMonitorUnblocksPassiveUnfocusedAfterTimeoutAndBlocksActiveScans() {
        var nowMs = 1000L
        val monitor = CameraAfFocusMonitor(
            passiveUnfocusedGraceMs = 900L,
            clockMs = { nowMs },
        )

        // Initially unblocked before first Camera2 AF callback
        assertTrue(monitor.isFocusLockedOrPassive)

        // PASSIVE_UNFOCUSED blocks during the grace window, then unblocks
        monitor.onAfState(CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, nowMs)
        assertFalse("Should block immediately upon entering PASSIVE_UNFOCUSED", monitor.isFocusLockedOrPassive)

        nowMs = 1899L
        assertFalse("Should still block just before settle timeout", monitor.isFocusLockedOrPassive)

        nowMs = 1900L
        assertTrue("Should unblock once settle timeout elapses", monitor.isFocusLockedOrPassive)

        // ACTIVE_SCAN and PASSIVE_SCAN must continue blocking regardless of elapsed time
        monitor.onAfState(CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN, nowMs)
        assertFalse(monitor.isFocusLockedOrPassive)
        nowMs += 5000L
        assertFalse("ACTIVE_SCAN must never time out into focused", monitor.isFocusLockedOrPassive)

        monitor.onAfState(CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN, nowMs)
        assertFalse(monitor.isFocusLockedOrPassive)
        nowMs += 5000L
        assertFalse("PASSIVE_SCAN must never time out into focused", monitor.isFocusLockedOrPassive)

        // Re-entering PASSIVE_UNFOCUSED restarts the grace window cleanly
        monitor.onAfState(CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, nowMs)
        assertFalse("Re-entering PASSIVE_UNFOCUSED must restart settle timer", monitor.isFocusLockedOrPassive)
        nowMs += 900L
        assertTrue(monitor.isFocusLockedOrPassive)

        // Locked/passive/inactive/null states unblock immediately
        monitor.onAfState(CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN, nowMs)
        assertFalse(monitor.isFocusLockedOrPassive)
        monitor.onAfState(CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED, nowMs)
        assertTrue(monitor.isFocusLockedOrPassive)
        monitor.onAfState(CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED, nowMs)
        assertTrue(monitor.isFocusLockedOrPassive)
        monitor.onAfState(CaptureResult.CONTROL_AF_STATE_INACTIVE, nowMs)
        assertTrue(monitor.isFocusLockedOrPassive)
        monitor.onAfState(null, nowMs)
        assertTrue(monitor.isFocusLockedOrPassive)

        // Negative monotonic timestamps (including -1L) must never collide with an unset sentinel
        var negNowMs = -1L
        val negMonitor = CameraAfFocusMonitor(
            passiveUnfocusedGraceMs = 500L,
            clockMs = { negNowMs },
        )
        negMonitor.onAfState(CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED, negNowMs)
        assertFalse("Should block immediately at timestamp -1L", negMonitor.isFocusLockedOrPassive)
        negNowMs = 498L
        assertFalse("Should still block just before grace elapses from -1L", negMonitor.isFocusLockedOrPassive)
        negNowMs = 499L
        assertTrue("Should unblock once grace elapses from -1L", negMonitor.isFocusLockedOrPassive)
    }

    @Test
    fun autoScanTrackerRejectsRawCornerJumpOfSevenPointNinePercentWhileSmoothingQuad() {
        val tracker = AutoScanTracker(holdDurationMs = 500L, cooldownMs = 1000L, maxJitterDelta = 0.036f)
        val quadA = DocumentQuad.fromRectPct(0.10f, 0.10f, 0.85f, 0.85f)
        // Shift corners by 0.079 (7.9%): previously alpha=0.45 smoothed delta to 0.03555 <= 0.036!
        val quadB = DocumentQuad(
            topLeft = NormalizedPoint(0.179f, 0.10f),
            topRight = NormalizedPoint(0.929f, 0.10f),
            bottomRight = NormalizedPoint(0.929f, 0.85f),
            bottomLeft = NormalizedPoint(0.179f, 0.85f),
        )
        val detA = PageDetectionResult(quad = quadA, confidence = 0.90f, detected = true, sharpness = 120f)
        val detB = detA.copy(quad = quadB)

        // Establish steady hold on quadA
        tracker.update(detA, autoScanEnabled = true, nowMs = 1000L)
        val steady = tracker.update(detA, autoScanEnabled = true, nowMs = 1250L)
        assertEquals(AutoScanPhase.HOLD_STEADY, steady.phase)

        // 7.9% raw corner jump MUST be rejected as unsteady and reset hold progress
        val jumped = tracker.update(detB, autoScanEnabled = true, nowMs = 1600L)
        assertFalse("7.9% raw corner jump must not trigger auto-capture", jumped.shouldAutoCapture)
        assertEquals(AutoScanPhase.ALIGNING, jumped.phase)
        assertEquals(0f, jumped.stabilityProgress, 1e-4f)
        // EMA smoothing for visual quad rendering must still be active (between quadA and quadB)
        assertTrue(
            "Rendered quad should still be EMA-smoothed between quadA (0.10) and quadB (0.179), got ${jumped.quad.topLeft.x}",
            jumped.quad.topLeft.x > 0.11f && jumped.quad.topLeft.x < 0.17f,
        )
    }

    @Test
    fun autoScanTrackerAdaptiveSharpnessAcceptsSparseLowContrastPagesAndRejectsBlurryDensePages() {
        val tracker = AutoScanTracker(holdDurationMs = 400L, cooldownMs = 800L)
        val quad = DocumentQuad.DEFAULT_INSET

        // Sparse/nearly-blank receipt: low interiorContrast (5f), low Laplacian variance (6.5f)
        val sparsePage = PageDetectionResult(
            quad = quad,
            confidence = 0.88f,
            detected = true,
            sharpness = 6.5f,
            interiorContrast = 5f,
        )

        // Unfocused or moving sparse page must still be blocked
        tracker.update(sparsePage, autoScanEnabled = true, nowMs = 1000L, isFocusLocked = true, isGyroSteady = true)
        val unfocused = tracker.update(sparsePage, autoScanEnabled = true, nowMs = 1200L, isFocusLocked = false, isGyroSteady = true)
        assertFalse(unfocused.shouldAutoCapture)
        assertEquals("Focusing…", unfocused.statusHint)

        val moving = tracker.update(sparsePage, autoScanEnabled = true, nowMs = 1300L, isFocusLocked = true, isGyroSteady = false)
        assertFalse(moving.shouldAutoCapture)
        assertEquals("Hold phone steady", moving.statusHint)

        // Steady & focused sparse page passes adaptive sharpness gate and triggers capture
        val hold = tracker.update(sparsePage, autoScanEnabled = true, nowMs = 1400L, isFocusLocked = true, isGyroSteady = true)
        assertEquals(AutoScanPhase.HOLD_STEADY, hold.phase)
        val captured = tracker.update(sparsePage, autoScanEnabled = true, nowMs = 1900L, isFocusLocked = true, isGyroSteady = true)
        assertTrue("Sparse low-contrast page should capture when steady & focused", captured.shouldAutoCapture)

        // Dense high-contrast page that is genuinely blurry (sharpness=15 < 28) must still be rejected
        val trackerDense = AutoScanTracker(holdDurationMs = 400L, cooldownMs = 800L)
        val blurryDense = PageDetectionResult(
            quad = quad,
            confidence = 0.90f,
            detected = true,
            sharpness = 15f,
            interiorContrast = 48f,
        )
        trackerDense.update(blurryDense, autoScanEnabled = true, nowMs = 1000L)
        val rejected = trackerDense.update(blurryDense, autoScanEnabled = true, nowMs = 1600L)
        assertFalse("Blurry dense page must be rejected", rejected.shouldAutoCapture)
        assertTrue("Expected blurry hint, got ${rejected.statusHint}", rejected.statusHint.contains("blurry", ignoreCase = true))
    }

    @Test
    fun autoScanTrackerIsThreadSafeUnderConcurrentMutations() {
        val tracker = AutoScanTracker(holdDurationMs = 300L, cooldownMs = 200L)
        val quad = DocumentQuad.DEFAULT_INSET
        val fpA = FloatArray(400) { i -> ((i * 13) % 11 - 5).toFloat() }
        val fpB = FloatArray(400) { i -> ((i * 29) % 13 - 6).toFloat() }
        val detA = PageDetectionResult(quad = quad, confidence = 0.9f, detected = true, sharpness = 100f, lumaFingerprint = fpA)
        val detB = detA.copy(lumaFingerprint = fpB)

        val pool = Executors.newFixedThreadPool(4)
        val failure = AtomicReference<Throwable?>(null)
        val latch = CountDownLatch(4)

        try {
            // Thread 1: continuous analysisExecutor updates
            pool.execute {
                try {
                    for (i in 0 until 500) {
                        val snap = tracker.update(
                            detection = if (i % 2 == 0) detA else detB,
                            autoScanEnabled = true,
                            nowMs = 10_000L + i * 50L,
                        )
                        assertTrue(snap.stabilityProgress in 0f..1f)
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
            // Thread 2: Main-thread resets
            pool.execute {
                try {
                    for (i in 0 until 500) {
                        tracker.reset(10_000L + i * 50L)
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
            // Thread 3: Main-thread commitCapturedFingerprint, cancelInFlightCapture, and removeCapturedFingerprint
            pool.execute {
                try {
                    for (i in 0 until 500) {
                        val key = "page-${i % 6}"
                        val fp = if (i % 2 == 0) fpA else fpB
                        when (i % 4) {
                            0 -> {
                                val token = tracker.beginInFlightCapture(10_000L + i * 50L)
                                tracker.commitCapturedFingerprint(
                                    pageKey = key,
                                    fp = fp,
                                    captureToken = token,
                                    nowMs = 10_000L + i * 50L,
                                )
                            }
                            1 -> {
                                val token = tracker.beginInFlightCapture(10_000L + i * 50L)
                                tracker.cancelInFlightCapture(token, nowMs = 10_000L + i * 50L)
                            }
                            2 -> tracker.removeCapturedFingerprint(key)
                            else -> tracker.commitCapturedFingerprint(
                                pageKey = key,
                                fp = fp,
                                lockCurrentScene = false,
                            )
                        }
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
            // Thread 4: clearDuplicateGuard + updates
            pool.execute {
                try {
                    for (i in 0 until 500) {
                        if (i % 25 == 0) tracker.clearDuplicateGuard()
                        tracker.update(detA, autoScanEnabled = (i % 3 != 0), nowMs = 10_000L + i * 50L)
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }

            assertTrue("Concurrent stress test timed out", latch.await(10, TimeUnit.SECONDS))
            val err = failure.get()
            assertTrue("Unexpected concurrency error: $err", err == null)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun autoScanTrackerFailedCaptureRollsBackInFlightWithoutCommittingFingerprint() {
        val tracker = AutoScanTracker(holdDurationMs = 400L, cooldownMs = 500L)
        val q = DocumentQuad.fromRectPct(0.08f, 0.12f, 0.92f, 0.88f)
        val n = 20
        val pageA = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            (((x * 17 + y * 31) % 13) - 6).toFloat()
        }
        val detA = PageDetectionResult(
            quad = q,
            confidence = 0.90f,
            detected = true,
            sharpness = 140f,
            lumaFingerprint = pageA,
        )

        tracker.update(detA, autoScanEnabled = true, nowMs = 1000L)
        tracker.update(detA, autoScanEnabled = true, nowMs = 1200L)
        val fired = tracker.update(detA, autoScanEnabled = true, nowMs = 1600L)
        assertTrue("Expected initial auto-capture trigger", fired.shouldAutoCapture)
        assertTrue("Expected capture token", fired.captureToken != null)

        // While capture is in flight, tracker must not re-fire or show ALREADY_SCANNED
        val inFlight = tracker.update(detA, autoScanEnabled = true, nowMs = 1750L)
        assertFalse("Must not double-fire while capture is in flight", inFlight.shouldAutoCapture)
        assertFalse("In-flight capture must not report ALREADY_SCANNED", inFlight.isDuplicatePage)
        assertEquals(AutoScanPhase.CAPTURING, inFlight.phase)

        // Simulate ImageCaptureException / JPEG decode failure rollback
        tracker.cancelInFlightCapture(fired.captureToken, nowMs = 1800L)

        // After cooldown, same page must NOT report ALREADY_SCANNED and must auto-capture cleanly
        val afterCooldown1 = tracker.update(detA, autoScanEnabled = true, nowMs = 2400L)
        assertFalse("Rolled-back capture must not lock duplicate guard", afterCooldown1.isDuplicatePage)
        assertTrue(afterCooldown1.phase != AutoScanPhase.ALREADY_SCANNED)

        val retryFired = tracker.update(detA, autoScanEnabled = true, nowMs = 2850L)
        assertTrue("Expected auto-scan retry to trigger on same page after failure", retryFired.shouldAutoCapture)
        assertEquals(AutoScanPhase.CAPTURING, retryFired.phase)
    }

    @Test
    fun autoScanTrackerInFlightTimeoutAutoRecoversIfCallbackDropped() {
        val tracker = AutoScanTracker(
            holdDurationMs = 400L,
            cooldownMs = 500L,
            inFlightTimeoutMs = 2000L,
        )
        val q = DocumentQuad.fromRectPct(0.08f, 0.12f, 0.92f, 0.88f)
        val fp = FloatArray(400) { i -> ((i * 19 + 5) % 13 - 6).toFloat() }
        val det = PageDetectionResult(
            quad = q,
            confidence = 0.90f,
            detected = true,
            sharpness = 140f,
            lumaFingerprint = fp,
        )

        tracker.update(det, autoScanEnabled = true, nowMs = 1000L)
        tracker.update(det, autoScanEnabled = true, nowMs = 1200L)
        val fired = tracker.update(det, autoScanEnabled = true, nowMs = 1600L)
        assertTrue("Expected auto-capture trigger", fired.shouldAutoCapture)

        // Still blocked before timeout
        val stillInFlight = tracker.update(det, autoScanEnabled = true, nowMs = 3000L)
        assertFalse(stillInFlight.shouldAutoCapture)
        assertEquals(AutoScanPhase.CAPTURING, stillInFlight.phase)

        // After inFlightTimeoutMs elapses without commit/cancel, tracker recovers automatically
        val recovered = tracker.update(det, autoScanEnabled = true, nowMs = 3700L)
        assertFalse("Expired in-flight capture must not lock as duplicate", recovered.isDuplicatePage)
        assertEquals(AutoScanPhase.HOLD_STEADY, recovered.phase)

        val retried = tracker.update(det, autoScanEnabled = true, nowMs = 4200L)
        assertTrue("Expected auto-capture to fire after timeout recovery", retried.shouldAutoCapture)
    }

    @Test
    fun autoScanTrackerTargetedDeleteUnblocksOnlyDeletedPageAndUndoRestoresGuard() {
        val tracker = AutoScanTracker(holdDurationMs = 400L, cooldownMs = 500L)
        val q = DocumentQuad.fromRectPct(0.08f, 0.12f, 0.92f, 0.88f)
        val n = 20
        val pageA = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            (((x * 17 + y * 31) % 13) - 6).toFloat()
        }
        val pageB = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            (((x * 23 + y * 7 + x * y) % 11) - 5).toFloat()
        }
        val detA = PageDetectionResult(quad = q, confidence = 0.90f, detected = true, sharpness = 140f, lumaFingerprint = pageA)
        val detB = detA.copy(lumaFingerprint = pageB)

        // Capture & commit Page A
        tracker.update(detA, autoScanEnabled = true, nowMs = 1000L)
        tracker.update(detA, autoScanEnabled = true, nowMs = 1200L)
        val capA = tracker.update(detA, autoScanEnabled = true, nowMs = 1600L)
        assertTrue(capA.shouldAutoCapture)
        tracker.commitCapturedFingerprint(pageKey = "raw-a", fp = pageA, captureToken = capA.captureToken)

        // Flip to Page B (3 frames unlock) and capture & commit Page B
        tracker.update(detB, autoScanEnabled = true, nowMs = 2200L)
        tracker.update(detB, autoScanEnabled = true, nowMs = 2300L)
        tracker.update(detB, autoScanEnabled = true, nowMs = 2400L)
        val capB = tracker.update(detB, autoScanEnabled = true, nowMs = 2900L)
        assertTrue(capB.shouldAutoCapture)
        tracker.commitCapturedFingerprint(pageKey = "raw-b", fp = pageB, captureToken = capB.captureToken)

        // Confirm Page B is currently locked as ALREADY_SCANNED
        val dupB = tracker.update(detB, autoScanEnabled = true, nowMs = 3600L)
        assertEquals(AutoScanPhase.ALREADY_SCANNED, dupB.phase)
        assertTrue(dupB.isDuplicatePage)

        // Delete Page B in Studio -> removes "raw-b" and unlocks active lock on Page B
        val removedFpB = tracker.removeCapturedFingerprint("raw-b")
        assertTrue("Expected removed normalized fingerprint for Undo", removedFpB != null)

        // Returning to viewfinder over Page B must allow immediate retake
        val retakeHold = tracker.update(detB, autoScanEnabled = true, nowMs = 3800L)
        assertFalse("Deleted Page B must not show ALREADY_SCANNED", retakeHold.isDuplicatePage)
        assertEquals(AutoScanPhase.HOLD_STEADY, retakeHold.phase)
        val retakeFired = tracker.update(detB, autoScanEnabled = true, nowMs = 4300L)
        assertTrue("Deleted Page B must auto-capture again", retakeFired.shouldAutoCapture)
        tracker.cancelInFlightCapture(retakeFired.captureToken, nowMs = 4350L)

        // Meanwhile Page A must still be protected as ALREADY_SCANNED
        val dupA = tracker.update(detA, autoScanEnabled = true, nowMs = 5000L)
        assertEquals(AutoScanPhase.ALREADY_SCANNED, dupA.phase)
        assertTrue("Retained Page A must remain duplicate-locked", dupA.isDuplicatePage)

        // Undo deleting Page B -> re-commits Page B fingerprint and restores duplicate protection
        tracker.commitCapturedFingerprint(pageKey = "raw-b", fp = removedFpB, lockCurrentScene = false)
        val restoredDupB = tracker.update(detB, autoScanEnabled = true, nowMs = 5500L)
        assertEquals(AutoScanPhase.ALREADY_SCANNED, restoredDupB.phase)
        assertTrue("Undo must restore duplicate protection for Page B", restoredDupB.isDuplicatePage)
    }

    @Test
    fun autoScanTrackerDoublePageSpreadSharesRawCacheKeyUntilBothHalvesDeleted() {
        val tracker = AutoScanTracker(holdDurationMs = 400L, cooldownMs = 500L)
        val q = DocumentQuad.fromRectPct(0.08f, 0.12f, 0.92f, 0.88f)
        val n = 20
        val spreadFp = FloatArray(n * n) { idx ->
            val x = idx % n
            val y = idx / n
            (((x * 13 + y * 29) % 15) - 7).toFloat()
        }
        val detSpread = PageDetectionResult(
            quad = q,
            confidence = 0.90f,
            detected = true,
            sharpness = 140f,
            lumaFingerprint = spreadFp,
        )

        tracker.update(detSpread, autoScanEnabled = true, nowMs = 1000L)
        tracker.update(detSpread, autoScanEnabled = true, nowMs = 1200L)
        val cap = tracker.update(detSpread, autoScanEnabled = true, nowMs = 1600L)
        assertTrue(cap.shouldAutoCapture)
        tracker.commitCapturedFingerprint(pageKey = "spread-raw-1", fp = spreadFp, captureToken = cap.captureToken)

        // Two split pages share rawCacheKey = "spread-raw-1".
        // Deleting the left half leaves the right half referencing "spread-raw-1" -> keep fingerprint!
        val afterFirstDelete = tracker.releaseFingerprintIfUnreferenced(
            removedRawCacheKey = "spread-raw-1",
            remainingRawCacheKeys = listOf("spread-raw-1"),
        )
        assertTrue("Fingerprint must stay committed while sibling half remains", afterFirstDelete == null)
        val stillLocked = tracker.update(detSpread, autoScanEnabled = true, nowMs = 2300L)
        assertEquals(AutoScanPhase.ALREADY_SCANNED, stillLocked.phase)
        assertTrue(stillLocked.isDuplicatePage)

        // Deleting the second half leaves no remaining page with "spread-raw-1" -> release fingerprint!
        val afterSecondDelete = tracker.releaseFingerprintIfUnreferenced(
            removedRawCacheKey = "spread-raw-1",
            remainingRawCacheKeys = emptyList(),
        )
        assertTrue("Expected released fingerprint once last half is deleted", afterSecondDelete != null)
        val unlocked = tracker.update(detSpread, autoScanEnabled = true, nowMs = 2500L)
        assertFalse("Spread must unlock once both halves are deleted", unlocked.isDuplicatePage)
        assertEquals(AutoScanPhase.HOLD_STEADY, unlocked.phase)

        // Undo restoring the second half re-commits the shared fingerprint
        tracker.commitCapturedFingerprint(pageKey = "spread-raw-1", fp = afterSecondDelete, lockCurrentScene = false)
        val relocked = tracker.update(detSpread, autoScanEnabled = true, nowMs = 2600L)
        assertEquals(AutoScanPhase.ALREADY_SCANNED, relocked.phase)
        assertTrue(relocked.isDuplicatePage)
    }

    @Test
    fun litertAndEdgeDetectorRespectImageProxyCropRectAndAlignWithViewport() {
        val srcW = 640
        val srcH = 480
        // Crop vertical bars off top & bottom: cropRect = [0, 60, 640, 420] -> 640x360.
        // With 90-degree sensor rotation, cropped upright dimensions must be 360x640 (9:16 portrait).
        val crop = Rect(0, 60, 640, 420)
        val yData = ByteArray(srcW * srcH)
        for (y in 0 until srcH) {
            for (x in 0 until srcW) {
                val value = if (y < crop.top || y >= crop.bottom) {
                    // Sentinel out-of-crop border that MUST NOT be sampled
                    255
                } else {
                    // Inside cropRect: dark desk (32) with centered bright paper (230) in inner [15%..85%]
                    val relX = (x - crop.left).toFloat() / crop.width()
                    val relY = (y - crop.top).toFloat() / crop.height()
                    if (relX in 0.15f..0.85f && relY in 0.15f..0.85f) 230 else 32
                }
                yData[y * srcW + x] = value.toByte()
            }
        }

        val proxy = createFakeYuvImageProxy(
            width = srcW,
            height = srcH,
            cropRect = crop,
            rotationDegrees = 90,
            yPlaneBytes = yData,
        )

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val detector = LitertDocumentDetector(context)
        try {
            // 1. Verify LitertDocumentDetector's own YUV sampling loop stays strictly inside cropRect
            val sampled = detector.sampleCroppedLumaForTest(proxy)
            assertNotNull("Expected cropped luma grid", sampled)
            val (lumaBytes, lw, lh) = sampled!!
            assertTrue("Expected portrait cropped luma grid (lw < lh), got ${lw}x$lh", lw < lh)
            for (b in lumaBytes) {
                val v = b.toInt() and 0xFF
                assertTrue("Out-of-crop sentinel pixel (255) leaked into sampled luma grid!", v != 255)
            }

            // 2. Verify detectFromImageProxy reports cropped upright dimensions (360x640, not 480x640)
            val det = detector.detectFromImageProxy(proxy)
            assertTrue("Expected document detected inside cropRect", det.detected)
            assertEquals("Expected cropped uprightWidth = 360", 360, det.uprightWidth)
            assertEquals("Expected cropped uprightHeight = 640", 640, det.uprightHeight)

            // 3. Verify ScannerCoordinateMapper aligns 1:1 with a matching 9:16 PreviewView viewport
            val mapped = ScannerCoordinateMapper.mapAnalysisQuadToFitCenterPreview(
                quad = det.quad,
                analysisUprightW = det.uprightWidth,
                analysisUprightH = det.uprightHeight,
                previewW = 900,
                previewH = 1600,
            )
            assertEquals(det.quad.topLeft.x, mapped.topLeft.x, 1e-4f)
            assertEquals(det.quad.topLeft.y, mapped.topLeft.y, 1e-4f)
            assertEquals(det.quad.bottomRight.x, mapped.bottomRight.x, 1e-4f)
            assertEquals(det.quad.bottomRight.y, mapped.bottomRight.y, 1e-4f)
        } finally {
            detector.close()
        }
    }

    @Test
    fun normalizeRotationDegreesWrapsPositiveAndNegativeAnglesToOrthogonalSteps() {
        assertEquals(0, normalizeRotationDegrees(0))
        assertEquals(90, normalizeRotationDegrees(90))
        assertEquals(180, normalizeRotationDegrees(180))
        assertEquals(270, normalizeRotationDegrees(270))
        assertEquals(0, normalizeRotationDegrees(360))
        assertEquals(90, normalizeRotationDegrees(450))
        assertEquals(270, normalizeRotationDegrees(-90))
        assertEquals(180, normalizeRotationDegrees(-180))
        assertEquals(90, normalizeRotationDegrees(-270))
        assertEquals(0, normalizeRotationDegrees(-360))
        assertEquals(270, normalizeRotationDegrees(-450))
    }

    @Test
    fun quadRotationCoordinateMappingRoundTripsAcross90_180_270Degrees() {
        val rawQuad = DocumentQuad(
            topLeft = NormalizedPoint(0.12f, 0.08f),
            topRight = NormalizedPoint(0.84f, 0.14f),
            bottomRight = NormalizedPoint(0.91f, 0.87f),
            bottomLeft = NormalizedPoint(0.09f, 0.93f),
        )

        // Verify exact clockwise mapping for 90, 180, 270
        val rot90 = mapQuadRawToRotated(rawQuad, 90)
        assertEquals(1f - 0.08f, rot90.topLeft.x, 1e-5f)
        assertEquals(0.12f, rot90.topLeft.y, 1e-5f)
        assertEquals(1f - 0.14f, rot90.topRight.x, 1e-5f)
        assertEquals(0.84f, rot90.topRight.y, 1e-5f)

        val rot180 = mapQuadRawToRotated(rawQuad, 180)
        assertEquals(1f - 0.12f, rot180.topLeft.x, 1e-5f)
        assertEquals(1f - 0.08f, rot180.topLeft.y, 1e-5f)

        val rot270 = mapQuadRawToRotated(rawQuad, 270)
        assertEquals(0.08f, rot270.topLeft.x, 1e-5f)
        assertEquals(1f - 0.12f, rot270.topLeft.y, 1e-5f)

        // Verify exact round-trip preserving corner indices for all orthogonal angles (including wrapped/negative)
        for (deg in listOf(0, 90, 180, 270, -90, -180, 450)) {
            val rotated = mapQuadRawToRotated(rawQuad, deg)
            assertTrue("Rotated quad at $deg deg should stay convex", rotated.isConvex())
            assertEquals("Area should be preserved at $deg deg", rawQuad.area(), rotated.area(), 1e-4f)

            val roundTripped = mapQuadRotatedToRaw(rotated, deg)
            assertEquals("TL.x mismatch at $deg", rawQuad.topLeft.x, roundTripped.topLeft.x, 1e-5f)
            assertEquals("TL.y mismatch at $deg", rawQuad.topLeft.y, roundTripped.topLeft.y, 1e-5f)
            assertEquals("TR.x mismatch at $deg", rawQuad.topRight.x, roundTripped.topRight.x, 1e-5f)
            assertEquals("TR.y mismatch at $deg", rawQuad.topRight.y, roundTripped.topRight.y, 1e-5f)
            assertEquals("BR.x mismatch at $deg", rawQuad.bottomRight.x, roundTripped.bottomRight.x, 1e-5f)
            assertEquals("BR.y mismatch at $deg", rawQuad.bottomRight.y, roundTripped.bottomRight.y, 1e-5f)
            assertEquals("BL.x mismatch at $deg", rawQuad.bottomLeft.x, roundTripped.bottomLeft.x, 1e-5f)
            assertEquals("BL.y mismatch at $deg", rawQuad.bottomLeft.y, roundTripped.bottomLeft.y, 1e-5f)

            // Dragging corner 0 in rotated space should update only corner 0 in raw space
            val nudgedRotated = rotated.withCorner(
                0,
                NormalizedPoint(
                    (rotated.topLeft.x + 0.03f).coerceIn(0f, 1f),
                    (rotated.topLeft.y - 0.02f).coerceIn(0f, 1f),
                ),
            )
            val nudgedRaw = mapQuadRotatedToRaw(nudgedRotated, deg)
            assertEquals(rawQuad.topRight.x, nudgedRaw.topRight.x, 1e-5f)
            assertEquals(rawQuad.topRight.y, nudgedRaw.topRight.y, 1e-5f)
            assertEquals(rawQuad.bottomRight.x, nudgedRaw.bottomRight.x, 1e-5f)
            assertEquals(rawQuad.bottomRight.y, nudgedRaw.bottomRight.y, 1e-5f)
            assertEquals(rawQuad.bottomLeft.x, nudgedRaw.bottomLeft.x, 1e-5f)
            assertEquals(rawQuad.bottomLeft.y, nudgedRaw.bottomLeft.y, 1e-5f)
        }
    }

    @Test
    fun inMemoryJpegCaptureExtractsBytesAndDecodesUprightWithoutTempFiles() {
        val landscape = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        landscape.eraseColor(Color.rgb(240, 236, 228))
        val baos = ByteArrayOutputStream()
        landscape.compress(Bitmap.CompressFormat.JPEG, 92, baos)
        val jpegBytes = baos.toByteArray()

        val jpegProxy = createFakeJpegImageProxy(
            width = 120,
            height = 80,
            rotationDegrees = 90,
            jpegBytes = jpegBytes,
        )
        val extracted = extractJpegBytes(jpegProxy)
        assertNotNull(extracted)
        assertEquals(jpegBytes.size, extracted!!.size)

        // Decode in memory with fallbackRotationDegrees = 90 (when EXIF orientation is UNDEFINED)
        val upright = decodeUprightBitmapFromBytes(
            bytes = extracted,
            maxLongEdge = 2800,
            fallbackRotationDegrees = 90,
        )
        assertNotNull(upright)
        assertEquals("Expected 90-deg rotated upright width = 80", 80, upright!!.width)
        assertEquals("Expected 90-deg rotated upright height = 120", 120, upright.height)

        // Decode with ViewPort cropRect [10, 0, 110, 80] (100x80) + 90-deg rotation -> 80x100 upright
        val croppedUpright = decodeUprightBitmapFromBytes(
            bytes = extracted,
            maxLongEdge = 2800,
            fallbackRotationDegrees = 90,
            cropRect = Rect(10, 0, 110, 80),
            srcWidth = 120,
            srcHeight = 80,
        )
        assertNotNull(croppedUpright)
        assertEquals("Expected cropped & rotated upright width = 80", 80, croppedUpright!!.width)
        assertEquals("Expected cropped & rotated upright height = 100", 100, croppedUpright.height)
    }

    @Test
    fun rotateBitmapOrthogonalMatchesNormalizedPointMapping() {
        val w = 40
        val h = 60
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val rot90 = rotateBitmapOrthogonal(bmp, 90)
        assertEquals(h, rot90.width)
        assertEquals(w, rot90.height)

        val rot180 = rotateBitmapOrthogonal(bmp, 180)
        assertEquals(w, rot180.width)
        assertEquals(h, rot180.height)

        val rot270 = rotateBitmapOrthogonal(bmp, -90)
        assertEquals(h, rot270.width)
        assertEquals(w, rot270.height)

        // Normalized top-left (0, 0) maps to top-right (1, 0) at 90 deg, bottom-right (1, 1) at 180, bottom-left (0, 1) at 270
        assertEquals(NormalizedPoint(1f, 0f), mapPointRawToRotated(NormalizedPoint(0f, 0f), 90))
        assertEquals(NormalizedPoint(1f, 1f), mapPointRawToRotated(NormalizedPoint(0f, 0f), 180))
        assertEquals(NormalizedPoint(0f, 1f), mapPointRawToRotated(NormalizedPoint(0f, 0f), -90))
    }

    @Test
    fun splitQuadAlongDisplaySpineRespectsRotationAcrossOrthogonalAndNegativeAngles() {
        val rawQuad = DocumentQuad(
            topLeft = NormalizedPoint(0.12f, 0.08f),
            topRight = NormalizedPoint(0.84f, 0.14f),
            bottomRight = NormalizedPoint(0.91f, 0.87f),
            bottomLeft = NormalizedPoint(0.09f, 0.93f),
        )
        val spineX = 0.5f

        for (deg in listOf(0, 90, 180, 270, -90, -180, -270, 360, 450)) {
            val (leftRaw, rightRaw) = splitQuadAlongDisplaySpine(rawQuad, deg, spineX)

            assertTrue("Left raw quad at $deg deg should stay convex", leftRaw.isConvex())
            assertTrue("Right raw quad at $deg deg should stay convex", rightRaw.isConvex())
            assertEquals(
                "Split areas should sum to original quad area at $deg deg",
                rawQuad.area(),
                leftRaw.area() + rightRaw.area(),
                1e-4f,
            )

            val leftDisplay = mapQuadRawToRotated(leftRaw, deg)
            val rightDisplay = mapQuadRawToRotated(rightRaw, deg)
            assertTrue("Left display quad at $deg deg should stay convex", leftDisplay.isConvex())
            assertTrue("Right display quad at $deg deg should stay convex", rightDisplay.isConvex())

            // Verify left and right halves map to visual left (x <= spineX) and visual right (x >= spineX)
            val leftPts = leftDisplay.points()
            val rightPts = rightDisplay.points()
            assertTrue(
                "All left display points should have x <= $spineX at $deg deg, got $leftPts",
                leftPts.all { it.x <= spineX + 1e-4f },
            )
            assertTrue(
                "All right display points should have x >= $spineX at $deg deg, got $rightPts",
                rightPts.all { it.x >= spineX - 1e-4f },
            )

            val leftMeanX = leftPts.map { it.x }.average().toFloat()
            val rightMeanX = rightPts.map { it.x }.average().toFloat()
            assertTrue(
                "Left half mean x ($leftMeanX) should be strictly left of right half mean x ($rightMeanX) at $deg deg",
                leftMeanX < spineX && rightMeanX > spineX && leftMeanX < rightMeanX,
            )

            // Verify raw corner indices are preserved for NativeScannerBridge:
            // in rotated display space, index (4 - steps) % 4 is the visual top-left corner (smallest x + y)
            val steps = normalizeRotationDegrees(deg) / 90
            val expectedVisualTlIdx = (4 - steps) % 4
            val leftMinSumIdx = leftPts.indices.minByOrNull { i -> leftPts[i].x + leftPts[i].y }
            val rightMinSumIdx = rightPts.indices.minByOrNull { i -> rightPts[i].x + rightPts[i].y }
            assertEquals(
                "Left quad visual top-left corner index should align with NativeScannerBridge at $deg deg",
                expectedVisualTlIdx,
                leftMinSumIdx,
            )
            assertEquals(
                "Right quad visual top-left corner index should align with NativeScannerBridge at $deg deg",
                expectedVisualTlIdx,
                rightMinSumIdx,
            )
        }
    }

    @Test
    fun splitQuadAlongDisplaySpineAlignsCornersWithNativeScannerBridgeWarpTargets() {
        val spineX = 0.4f
        for (deg in listOf(0, 90, 180, 270, -90, -180, -270)) {
            val (leftRaw, rightRaw) = splitQuadAlongDisplaySpine(DocumentQuad.FULL_FRAME, deg, spineX)
            val steps = normalizeRotationDegrees(deg) / 90

            // In NativeScannerBridge.kt, raw corners [0=TL, 1=TR, 2=BR, 3=BL] warp to rotated destination corners:
            // steps=0 -> [TL, TR, BR, BL], steps=1 -> [TR, BR, BL, TL], steps=2 -> [BR, BL, TL, TR], steps=3 -> [BL, TL, TR, BR].
            // Verify each raw corner maps into display space at the exact destination corner of its half.
            val expectedLeftDisplayCorners = listOf(
                NormalizedPoint(0f, 0f),
                NormalizedPoint(spineX, 0f),
                NormalizedPoint(spineX, 1f),
                NormalizedPoint(0f, 1f),
            )
            val expectedRightDisplayCorners = listOf(
                NormalizedPoint(spineX, 0f),
                NormalizedPoint(1f, 0f),
                NormalizedPoint(1f, 1f),
                NormalizedPoint(spineX, 1f),
            )

            val leftDisplayPts = mapQuadRawToRotated(leftRaw, deg).points()
            val rightDisplayPts = mapQuadRawToRotated(rightRaw, deg).points()
            for (rawIdx in 0..3) {
                val expectedVisualIdx = (rawIdx + steps) % 4
                assertEquals(
                    "Left raw corner $rawIdx display x mismatch at $deg deg",
                    expectedLeftDisplayCorners[expectedVisualIdx].x,
                    leftDisplayPts[rawIdx].x,
                    1e-5f,
                )
                assertEquals(
                    "Left raw corner $rawIdx display y mismatch at $deg deg",
                    expectedLeftDisplayCorners[expectedVisualIdx].y,
                    leftDisplayPts[rawIdx].y,
                    1e-5f,
                )
                assertEquals(
                    "Right raw corner $rawIdx display x mismatch at $deg deg",
                    expectedRightDisplayCorners[expectedVisualIdx].x,
                    rightDisplayPts[rawIdx].x,
                    1e-5f,
                )
                assertEquals(
                    "Right raw corner $rawIdx display y mismatch at $deg deg",
                    expectedRightDisplayCorners[expectedVisualIdx].y,
                    rightDisplayPts[rawIdx].y,
                    1e-5f,
                )
            }
        }
    }

    @Test
    fun scannerPageCacheGetRawReturnsFullUncroppedPhotoForAutoCropAndFallsBackWhenMissing() {
        val tempDir: File = Files.createTempDirectory("scanner_cache_test").toFile()
        val cache = ScannerPageCache(tempDir)
        try {
            val fullRaw = buildPixelDocumentBitmap(w = 400, h = 560)
            val croppedThumb = Bitmap.createBitmap(180, 260, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(245, 243, 236))
            }
            val rawKey = "page-raw-1"
            cache.saveRaw(rawKey, fullRaw)

            val pageWithThumb = ScannedPageItem(
                rawBitmap = croppedThumb,
                thumbnailBitmap = croppedThumb,
                rawCacheKey = rawKey,
            )

            // Auto-crop should receive the cached full-resolution raw photo, not the 260 px cropped thumbnail
            val resolvedRaw = cache.getRaw(pageWithThumb)
            assertEquals(400, resolvedRaw.width)
            assertEquals(560, resolvedRaw.height)

            val detection = DocumentEdgeDetector.detectFromBitmap(resolvedRaw)
            assertTrue("Expected full raw photo to detect page edges", detection.detected)
            assertTrue("Expected detected topLeft.x near 0.10, got ${detection.quad.topLeft}", detection.quad.topLeft.x in 0.05f..0.16f)

            // When cache is cleared or key is missing, getRaw falls back to item.rawBitmap
            val uncachedItem = ScannedPageItem(rawBitmap = croppedThumb, rawCacheKey = "missing-key")
            val fallback = cache.getRaw(uncachedItem)
            assertEquals(croppedThumb.width, fallback.width)
            assertEquals(croppedThumb.height, fallback.height)
        } finally {
            cache.clear()
            tempDir.deleteRecursively()
        }
    }

    private fun createFakeYuvImageProxy(
        width: Int,
        height: Int,
        cropRect: Rect,
        rotationDegrees: Int,
        yPlaneBytes: ByteArray,
    ): ImageProxy {
        val yBuf = ByteBuffer.wrap(yPlaneBytes)
        val yPlane = object : ImageProxy.PlaneProxy {
            override fun getRowStride(): Int = width

            override fun getPixelStride(): Int = 1

            override fun getBuffer(): ByteBuffer = yBuf
        }
        return object : ImageProxy {
            private var crop = Rect(cropRect)

            override fun close() = Unit

            override fun getCropRect(): Rect = Rect(crop)

            override fun setCropRect(rect: Rect?) {
                crop = rect?.let { Rect(it) } ?: Rect(0, 0, width, height)
            }

            override fun getFormat(): Int = ImageFormat.YUV_420_888

            override fun getHeight(): Int = height

            override fun getWidth(): Int = width

            override fun getPlanes(): Array<ImageProxy.PlaneProxy> = arrayOf(yPlane)

            override fun getImageInfo(): ImageInfo = object : ImageInfo {
                override fun getTagBundle(): TagBundle = TagBundle.emptyBundle()

                override fun getTimestamp(): Long = 0L

                override fun getRotationDegrees(): Int = rotationDegrees

                override fun populateExifData(exifBuilder: ExifData.Builder) = Unit
            }

            @androidx.camera.core.ExperimentalGetImage
            override fun getImage(): Image? = null
        }
    }

    private fun createFakeJpegImageProxy(
        width: Int,
        height: Int,
        rotationDegrees: Int,
        jpegBytes: ByteArray,
    ): ImageProxy {
        val buf = ByteBuffer.wrap(jpegBytes)
        val plane = object : ImageProxy.PlaneProxy {
            override fun getRowStride(): Int = jpegBytes.size

            override fun getPixelStride(): Int = 1

            override fun getBuffer(): ByteBuffer = buf
        }
        return object : ImageProxy {
            private var crop = Rect(0, 0, width, height)

            override fun close() = Unit

            override fun getCropRect(): Rect = Rect(crop)

            override fun setCropRect(rect: Rect?) {
                crop = rect?.let { Rect(it) } ?: Rect(0, 0, width, height)
            }

            override fun getFormat(): Int = ImageFormat.JPEG

            override fun getHeight(): Int = height

            override fun getWidth(): Int = width

            override fun getPlanes(): Array<ImageProxy.PlaneProxy> = arrayOf(plane)

            override fun getImageInfo(): ImageInfo = object : ImageInfo {
                override fun getTagBundle(): TagBundle = TagBundle.emptyBundle()

                override fun getTimestamp(): Long = 0L

                override fun getRotationDegrees(): Int = rotationDegrees

                override fun populateExifData(exifBuilder: ExifData.Builder) = Unit
            }

            @androidx.camera.core.ExperimentalGetImage
            override fun getImage(): Image? = null
        }
    }

    @Test
    fun scannerMlUtils_packsRgbFloatsAndComputesLumaSharpnessAndContrastIdentically() {
        val pixels = intArrayOf(
            Color.rgb(0, 128, 255),
            Color.rgb(255, 64, 32),
            Color.rgb(16, 32, 48),
        )
        val scratch = FloatArray(pixels.size * 3)
        val direct = java.nio.ByteBuffer.allocateDirect(pixels.size * 3 * 4)
            .order(java.nio.ByteOrder.nativeOrder())
        val floatView = direct.asFloatBuffer()
        com.mattar.app.features.create.scanner.ScannerMlUtils.packArgbPixelsToRgbFloats(
            pixels = pixels,
            outFloats = scratch,
            targetBuffer = floatView,
        )
        direct.rewind()
        val unpacked = FloatArray(pixels.size * 3)
        direct.asFloatBuffer().get(unpacked)
        assertEquals(0f, unpacked[0], 1e-6f)
        assertEquals(128f / 255f, unpacked[1], 1e-6f)
        assertEquals(1f, unpacked[2], 1e-6f)
        assertEquals(1f, unpacked[3], 1e-6f)
        assertEquals(64f / 255f, unpacked[4], 1e-6f)
        assertEquals(32f / 255f, unpacked[5], 1e-6f)

        // Build a synthetic 24x24 checkerboard luma grid in both ByteArray and IntArray forms
        val w = 24
        val h = 24
        val intLuma = IntArray(w * h)
        val byteLuma = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = if ((x + y) % 2 == 0) 240 else 20
                intLuma[y * w + x] = v
                byteLuma[y * w + x] = v.toByte()
            }
        }
        val quad = DocumentQuad.DEFAULT_INSET
        val intSharp = com.mattar.app.features.create.scanner.ScannerMlUtils.computeLumaSharpness(intLuma, w, h, quad)
        val byteSharp = com.mattar.app.features.create.scanner.ScannerMlUtils.computeLumaSharpness(byteLuma, w, h, quad)
        assertEquals("ByteArray and IntArray sharpness must match", intSharp, byteSharp, 1e-5f)
        assertTrue("Checkerboard grid should have high sharpness", intSharp > 0.5f)

        val intContrast = com.mattar.app.features.create.scanner.ScannerMlUtils.computeInteriorContrast(intLuma, w, h, quad)
        val byteContrast = com.mattar.app.features.create.scanner.ScannerMlUtils.computeInteriorContrast(byteLuma, w, h, quad)
        assertEquals("ByteArray and IntArray interior contrast must match", intContrast, byteContrast, 1e-5f)
        assertTrue("Checkerboard interior contrast should be high", intContrast > 0.5f)
    }

    @Test
    fun scannerMlUtils_computeLumaSharpnessReturnsZeroForEdgeAlignedAndDegenerateQuads() {
        val w = 24
        val h = 24
        val intLuma = IntArray(w * h)
        val byteLuma = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = if ((x + y) % 2 == 0) 240 else 20
                intLuma[y * w + x] = v
                byteLuma[y * w + x] = v.toByte()
            }
        }

        val edgeQuads = listOf(
            // Right edge (x0 == w - 2)
            DocumentQuad(
                topLeft = NormalizedPoint(1f, 0.1f),
                topRight = NormalizedPoint(1f, 0.1f),
                bottomRight = NormalizedPoint(1f, 0.9f),
                bottomLeft = NormalizedPoint(1f, 0.9f),
            ),
            // Bottom edge (y0 == h - 2)
            DocumentQuad(
                topLeft = NormalizedPoint(0.1f, 1f),
                topRight = NormalizedPoint(0.9f, 1f),
                bottomRight = NormalizedPoint(0.9f, 1f),
                bottomLeft = NormalizedPoint(0.1f, 1f),
            ),
            // Left edge (x0 == 1, x1 == 1)
            DocumentQuad(
                topLeft = NormalizedPoint(0f, 0.1f),
                topRight = NormalizedPoint(0f, 0.1f),
                bottomRight = NormalizedPoint(0f, 0.9f),
                bottomLeft = NormalizedPoint(0f, 0.9f),
            ),
            // Top edge (y0 == 1, y1 == 1)
            DocumentQuad(
                topLeft = NormalizedPoint(0.1f, 0f),
                topRight = NormalizedPoint(0.9f, 0f),
                bottomRight = NormalizedPoint(0.9f, 0f),
                bottomLeft = NormalizedPoint(0.1f, 0f),
            ),
            // Bottom-right corner degenerate point
            DocumentQuad(
                topLeft = NormalizedPoint(1f, 1f),
                topRight = NormalizedPoint(1f, 1f),
                bottomRight = NormalizedPoint(1f, 1f),
                bottomLeft = NormalizedPoint(1f, 1f),
            ),
        )

        for (quad in edgeQuads) {
            assertEquals(
                "ByteArray sharpness should be 0f for edge-aligned quad $quad",
                0f,
                com.mattar.app.features.create.scanner.ScannerMlUtils.computeLumaSharpness(byteLuma, w, h, quad),
                0f,
            )
            assertEquals(
                "IntArray sharpness should be 0f for edge-aligned quad $quad",
                0f,
                com.mattar.app.features.create.scanner.ScannerMlUtils.computeLumaSharpness(intLuma, w, h, quad),
                0f,
            )
        }
    }

    @Test
    fun litertDocumentDetector_mlOnlyPathPropagatesLumaFingerprint() {
        val w = 400
        val h = 560
        val yData = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val insidePaper = x in (w / 10)..(w * 9 / 10) && y in (h / 12)..(h * 11 / 12)
                val v = if (!insidePaper) {
                    32
                } else if (y in (h / 5)..(h * 4 / 5) && (y % 24) < 6 && x in (w / 6)..(w * 5 / 6) && (x % 18) < 10) {
                    30
                } else {
                    236
                }
                yData[y * w + x] = v.toByte()
            }
        }
        val proxy = createFakeYuvImageProxy(
            width = w,
            height = h,
            cropRect = Rect(0, 0, w, h),
            rotationDegrees = 0,
            yPlaneBytes = yData,
        )

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val detector = LitertDocumentDetector(context)
        try {
            val mlDecoded = LitertDocumentDetector.HeatmapDecodeResult(
                quad = DocumentQuad.fromRectPct(0.10f, 0.08f, 0.90f, 0.92f),
                confidence = 0.86f,
                minPeak = 0.08f,
                meanPeak = 0.10f,
                valid = true,
            )
            val result = detector.detectFromImageProxyForTest(
                image = proxy,
                decodedOverride = mlDecoded,
                useNativeFusion = false,
            )
            assertTrue("Expected ML-only detection to succeed", result.detected)
            assertNotNull("Expected lumaFingerprint to be populated on ML-only path", result.lumaFingerprint)
            assertEquals(
                LitertDocumentDetector.FP_GRID * LitertDocumentDetector.FP_GRID,
                result.lumaFingerprint!!.size,
            )
            assertTrue("Expected positive sharpness on ML-only path", result.sharpness > 0f)
        } finally {
            detector.close()
        }
    }

    @Test
    fun litertDocumentDetector_lowConfidenceFallbackReusesLumaGridWithoutRereadingImageProxy() {
        val w = 400
        val h = 560
        val docY = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val insidePaper = x in (w / 10)..(w * 9 / 10) && y in (h / 12)..(h * 11 / 12)
                val v = if (!insidePaper) {
                    34
                } else if (y in (h / 4)..(h * 3 / 4) && y % 28 in 0..4 && x in (w / 6)..(w * 5 / 6)) {
                    30
                } else {
                    242
                }
                docY[y * w + x] = v.toByte()
            }
        }

        val docBufferReads = java.util.concurrent.atomic.AtomicInteger(0)
        val docProxy = createCountingYuvImageProxy(
            width = w,
            height = h,
            cropRect = Rect(0, 0, w, h),
            rotationDegrees = 0,
            yPlaneBytes = docY,
            bufferAccessCounter = docBufferReads,
        )

        val emptyY = ByteArray(w * h) { 30.toByte() }
        val emptyBufferReads = java.util.concurrent.atomic.AtomicInteger(0)
        val emptyProxy = createCountingYuvImageProxy(
            width = w,
            height = h,
            cropRect = Rect(0, 0, w, h),
            rotationDegrees = 0,
            yPlaneBytes = emptyY,
            bufferAccessCounter = emptyBufferReads,
        )

        val lowConfidenceDecoded = LitertDocumentDetector.HeatmapDecodeResult(
            quad = DocumentQuad.DEFAULT_INSET,
            confidence = 0.10f,
            minPeak = 0.002f,
            meanPeak = 0.003f,
            valid = false,
        )

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val detector = LitertDocumentDetector(context)
        try {
            val docResult = detector.detectFromImageProxyForTest(
                image = docProxy,
                decodedOverride = lowConfidenceDecoded,
                useNativeFusion = false,
            )
            assertTrue("Expected fallback to detect bright document from reused lumaGrid", docResult.detected)
            assertTrue("Expected plausible fallback quad", docResult.quad.isPlausiblePage())
            assertEquals(w, docResult.uprightWidth)
            assertEquals(h, docResult.uprightHeight)
            assertEquals(
                "Expected Y-plane buffer to be read exactly once during fallback",
                1,
                docBufferReads.get(),
            )

            // Even when both document and book fallbacks fail on an empty dark frame,
            // ImageProxy Y-plane must still be read only once.
            val emptyResult = detector.detectFromImageProxyForTest(
                image = emptyProxy,
                decodedOverride = lowConfidenceDecoded,
                useNativeFusion = false,
            )
            assertFalse("Expected empty dark frame not to detect a document", emptyResult.detected)
            assertEquals(
                "Expected Y-plane buffer to be read exactly once even when both fallbacks run",
                1,
                emptyBufferReads.get(),
            )
        } finally {
            detector.close()
        }
    }

    private fun createCountingYuvImageProxy(
        width: Int,
        height: Int,
        cropRect: Rect,
        rotationDegrees: Int,
        yPlaneBytes: ByteArray,
        bufferAccessCounter: java.util.concurrent.atomic.AtomicInteger,
    ): ImageProxy {
        val yBuf = ByteBuffer.wrap(yPlaneBytes)
        val yPlane = object : ImageProxy.PlaneProxy {
            override fun getRowStride(): Int = width

            override fun getPixelStride(): Int = 1

            override fun getBuffer(): ByteBuffer {
                bufferAccessCounter.incrementAndGet()
                return yBuf
            }
        }
        return object : ImageProxy {
            private var crop = Rect(cropRect)

            override fun close() = Unit

            override fun getCropRect(): Rect = Rect(crop)

            override fun setCropRect(rect: Rect?) {
                crop = rect?.let { Rect(it) } ?: Rect(0, 0, width, height)
            }

            override fun getFormat(): Int = ImageFormat.YUV_420_888

            override fun getHeight(): Int = height

            override fun getWidth(): Int = width

            override fun getPlanes(): Array<ImageProxy.PlaneProxy> = arrayOf(yPlane)

            override fun getImageInfo(): ImageInfo = object : ImageInfo {
                override fun getTagBundle(): TagBundle = TagBundle.emptyBundle()

                override fun getTimestamp(): Long = 0L

                override fun getRotationDegrees(): Int = rotationDegrees

                override fun populateExifData(exifBuilder: ExifData.Builder) = Unit
            }

            @androidx.camera.core.ExperimentalGetImage
            override fun getImage(): Image? = null
        }
    }

    @Test
    fun directByteBufferYuvSamplingHandlesRotationsStridesCropPositionLimitAndMissingChroma() {
        val srcW = 40
        val srcH = 30
        val halfW = (srcW + 1) / 2
        val halfH = (srcH + 1) / 2
        val yRowStride = srcW + 12 // padded row stride
        val yPixelStride = 1
        val uvPixelStride = 2 // interleaved NV21/NV12-style pixel stride
        val uvRowStride = halfW * uvPixelStride + 6

        val yArr = ByteArray(yRowStride * srcH) { idx -> ((idx * 17 + 11) and 0xFF).toByte() }
        val uArr = ByteArray(uvRowStride * halfH) { idx -> (96 + (idx % 64)).toByte() }
        val vArr = ByteArray(uvRowStride * halfH) { idx -> (160 - (idx % 64)).toByte() }

        val yDirect = ByteBuffer.allocateDirect(yArr.size).apply {
            put(yArr)
            position(7) // non-zero position must not affect absolute get(index) sampling
        }
        val uDirect = ByteBuffer.allocateDirect(uArr.size).apply {
            put(uArr)
            position(5)
        }
        val vDirect = ByteBuffer.allocateDirect(vArr.size).apply {
            put(vArr)
            position(3)
        }

        val outRgbBuf = FloatArray(LitertDocumentDetector.INPUT_SIZE * LitertDocumentDetector.INPUT_SIZE * 3)
        val outLumaBuf = ByteArray(LitertDocumentDetector.LUMA_MAX_DIM * LitertDocumentDetector.LUMA_MAX_DIM)
        val outRgbArr = FloatArray(LitertDocumentDetector.INPUT_SIZE * LitertDocumentDetector.INPUT_SIZE * 3)
        val outLumaArr = ByteArray(LitertDocumentDetector.LUMA_MAX_DIM * LitertDocumentDetector.LUMA_MAX_DIM)

        for (rotation in intArrayOf(0, 90, 180, 270)) {
            val lw = if (rotation == 90 || rotation == 270) 120 else 160
            val lh = if (rotation == 90 || rotation == 270) 160 else 120
            LitertDocumentDetector.extractYuvToRgbFloatsAndLuma(
                yBuffer = yDirect,
                yLimit = yDirect.limit(),
                yRowStride = yRowStride,
                yPixelStride = yPixelStride,
                uBuffer = uDirect,
                uLimit = uDirect.limit(),
                uRowStride = uvRowStride,
                uPixelStride = uvPixelStride,
                vBuffer = vDirect,
                vLimit = vDirect.limit(),
                vRowStride = uvRowStride,
                vPixelStride = uvPixelStride,
                srcW = srcW,
                srcH = srcH,
                rotation = rotation,
                outRgbFloats = outRgbBuf,
                outLuma = outLumaBuf,
                lumaW = lw,
                lumaH = lh,
                cropLeft = 4,
                cropTop = 3,
                cropRight = 36,
                cropBottom = 27,
            )
            LitertDocumentDetector.extractYuvToRgbFloatsAndLuma(
                yBytes = yArr,
                yLimit = yArr.size,
                yRowStride = yRowStride,
                yPixelStride = yPixelStride,
                uBytes = uArr,
                uLimit = uArr.size,
                uRowStride = uvRowStride,
                uPixelStride = uvPixelStride,
                vBytes = vArr,
                vLimit = vArr.size,
                vRowStride = uvRowStride,
                vPixelStride = uvPixelStride,
                srcW = srcW,
                srcH = srcH,
                rotation = rotation,
                outRgbFloats = outRgbArr,
                outLuma = outLumaArr,
                lumaW = lw,
                lumaH = lh,
                cropLeft = 4,
                cropTop = 3,
                cropRight = 36,
                cropBottom = 27,
            )
            org.junit.Assert.assertArrayEquals("Direct ByteBuffer RGB must match array overload at rot=$rotation", outRgbArr, outRgbBuf, 0f)
            org.junit.Assert.assertArrayEquals("Direct ByteBuffer luma must match array overload at rot=$rotation", outLumaArr, outLumaBuf)
            assertEquals("Direct Y buffer position must not be mutated", 7, yDirect.position())
            assertEquals("Direct U buffer position must not be mutated", 5, uDirect.position())
            assertEquals("Direct V buffer position must not be mutated", 3, vDirect.position())
        }

        // Missing chroma planes + tight limit must clamp safely to 0 without throwing.
        val tightY = ByteBuffer.allocateDirect(yArr.size).apply {
            put(yArr)
            limit(yRowStride * 4) // tighter than full frame
            position(2)
        }
        LitertDocumentDetector.extractYuvToRgbFloatsAndLuma(
            yBuffer = tightY,
            yLimit = yArr.size, // intentionally larger than tightY.limit()
            yRowStride = yRowStride,
            yPixelStride = yPixelStride,
            uBuffer = null,
            uLimit = 0,
            uRowStride = 0,
            uPixelStride = 0,
            vBuffer = null,
            vLimit = 0,
            vRowStride = 0,
            vPixelStride = 0,
            srcW = srcW,
            srcH = srcH,
            rotation = 0,
            outRgbFloats = outRgbBuf,
            outLuma = outLumaBuf,
            lumaW = 80,
            lumaH = 60,
        )
        // Bottom row falls beyond tightY.limit(), so grayscale RGB channels must equal 0f.
        val lastPixelBase = (LitertDocumentDetector.INPUT_SIZE * LitertDocumentDetector.INPUT_SIZE - 1) * 3
        assertEquals(0f, outRgbBuf[lastPixelBase], 0f)
        assertEquals(0f, outRgbBuf[lastPixelBase + 1], 0f)
        assertEquals(0f, outRgbBuf[lastPixelBase + 2], 0f)
        assertEquals(0.toByte(), outLumaBuf[60 * 80 - 1])

        // Closing detector is safe and idempotent after sampling frames.
        val detector = LitertDocumentDetector(ApplicationProvider.getApplicationContext())
        detector.close()
        detector.close()
        assertFalse(detector.isModelReady)
    }

    @Test
    fun rotationLuts_matchReferenceAcrossAllOrientationsWithNonUnitStridesAndCropRect() {
        val srcW = 64
        val srcH = 48
        val yPixelStride = 2
        val yRowStride = srcW * yPixelStride + 11
        val cropLeft = 8
        val cropTop = 6
        val cropRight = 56
        val cropBottom = 42
        val cropW = cropRight - cropLeft
        val cropH = cropBottom - cropTop
        val maxCropX = cropRight - 1
        val maxCropY = cropBottom - 1

        val yArr = ByteArray(yRowStride * srcH)
        for (sy in 0 until srcH) {
            for (sx in 0 until srcW) {
                yArr[sy * yRowStride + sx * yPixelStride] = ((sx * 3 + sy * 5 + 17) and 0xFF).toByte()
            }
        }

        val lumaW = 24
        val lumaH = 18
        val inputSize = LitertDocumentDetector.INPUT_SIZE

        for (rotation in intArrayOf(0, 90, 180, 270)) {
            val lumaSxLut = IntArray(maxOf(lumaW, lumaH)) { -1 }
            val lumaSyLut = IntArray(maxOf(lumaW, lumaH)) { -1 }
            val outLuma = ByteArray(lumaW * lumaH)

            LitertDocumentDetector.extractUprightLumaGrid(
                yBytes = yArr,
                yLimit = yArr.size,
                yRowStride = yRowStride,
                yPixelStride = yPixelStride,
                srcW = srcW,
                srcH = srcH,
                rotation = rotation,
                outLuma = outLuma,
                lumaW = lumaW,
                lumaH = lumaH,
                cropLeft = cropLeft,
                cropTop = cropTop,
                cropRight = cropRight,
                cropBottom = cropBottom,
                lumaSxLut = lumaSxLut,
                lumaSyLut = lumaSyLut,
            )

            // Verify every output luma pixel matches the reference coordinate transform with non-unit strides & crop.
            for (uy in 0 until lumaH) {
                for (ux in 0 until lumaW) {
                    val (refSx, refSy) = when (rotation) {
                        90 -> {
                            (cropLeft + (((uy + 0.5f) / lumaH) * cropW).toInt()).coerceIn(cropLeft, maxCropX) to
                                (cropTop + ((1f - (ux + 0.5f) / lumaW) * cropH).toInt()).coerceIn(cropTop, maxCropY)
                        }
                        180 -> {
                            (cropLeft + ((1f - (ux + 0.5f) / lumaW) * cropW).toInt()).coerceIn(cropLeft, maxCropX) to
                                (cropTop + ((1f - (uy + 0.5f) / lumaH) * cropH).toInt()).coerceIn(cropTop, maxCropY)
                        }
                        270 -> {
                            (cropLeft + ((1f - (uy + 0.5f) / lumaH) * cropW).toInt()).coerceIn(cropLeft, maxCropX) to
                                (cropTop + (((ux + 0.5f) / lumaW) * cropH).toInt()).coerceIn(cropTop, maxCropY)
                        }
                        else -> {
                            (cropLeft + (((ux + 0.5f) / lumaW) * cropW).toInt()).coerceIn(cropLeft, maxCropX) to
                                (cropTop + (((uy + 0.5f) / lumaH) * cropH).toInt()).coerceIn(cropTop, maxCropY)
                        }
                    }
                    val expectedByte = yArr[refSy * yRowStride + refSx * yPixelStride]
                    assertEquals(
                        "Luma mismatch at rot=$rotation ux=$ux uy=$uy",
                        expectedByte,
                        outLuma[uy * lumaW + ux],
                    )
                }
            }

            // Also verify RGB + luma combined extraction populates unit-stride input LUTs accurately.
            val inputSxLut = IntArray(inputSize) { -1 }
            val inputSyLut = IntArray(inputSize) { -1 }
            val outRgb = FloatArray(inputSize * inputSize * 3)
            val combinedLuma = ByteArray(lumaW * lumaH)
            LitertDocumentDetector.extractYuvToRgbFloatsAndLuma(
                yBytes = yArr,
                yLimit = yArr.size,
                yRowStride = yRowStride,
                yPixelStride = yPixelStride,
                uBytes = null,
                uLimit = 0,
                uRowStride = 0,
                uPixelStride = 0,
                vBytes = null,
                vLimit = 0,
                vRowStride = 0,
                vPixelStride = 0,
                srcW = srcW,
                srcH = srcH,
                rotation = rotation,
                outRgbFloats = outRgb,
                outLuma = combinedLuma,
                lumaW = lumaW,
                lumaH = lumaH,
                cropLeft = cropLeft,
                cropTop = cropTop,
                cropRight = cropRight,
                cropBottom = cropBottom,
                inputSxLut = inputSxLut,
                inputSyLut = inputSyLut,
                lumaSxLut = lumaSxLut,
                lumaSyLut = lumaSyLut,
            )
            org.junit.Assert.assertArrayEquals("Combined luma must match standalone luma at rot=$rotation", outLuma, combinedLuma)
            for (i in 0 until inputSize) {
                assertTrue("inputSxLut[$i] out of crop bounds at rot=$rotation", inputSxLut[i] in cropLeft..maxCropX)
                assertTrue("inputSyLut[$i] out of crop bounds at rot=$rotation", inputSyLut[i] in cropTop..maxCropY)
            }
            // Spot-check corner RGB sample against reference grayscale luma.
            val (cornerSx, cornerSy) = when (rotation) {
                90 -> cropLeft to maxCropY
                180 -> maxCropX to maxCropY
                270 -> maxCropX to cropTop
                else -> cropLeft to cropTop
            }
            val expectedCornerY = (yArr[cornerSy * yRowStride + cornerSx * yPixelStride].toInt() and 0xFF) / 255f
            assertEquals("Top-left RGB sample mismatch at rot=$rotation", expectedCornerY, outRgb[0], 1e-5f)
        }
    }
}
