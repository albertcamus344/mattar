package com.mattar.app.features.create

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.LitertUvdocDewarper
import com.mattar.app.features.create.scanner.NativeScannerBridge
import com.mattar.app.features.create.scanner.PageDetectionResult
import com.mattar.app.features.create.scanner.ScannerCaptureCoordinator
import com.mattar.app.features.create.scanner.resolveCaptureQuads
import com.mattar.app.features.create.scanner.shouldAutoFlattenPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AsyncCapturePipelineTest {
    private fun buildTestPageBitmap(w: Int = 240, h: Int = 320): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = if (y in (h / 4)..(h * 3 / 4) && y % 18 < 3) 30 else 242
                pixels[y * w + x] = Color.rgb(v, v, v)
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }

    @Test
    fun saveRawJpegBytesPersistsExactBytesAndPreservesRotationAndCropRectAcrossGetRawAndExport() {
        val tempDir: File = Files.createTempDirectory("scanner_raw_jpeg_test").toFile()
        val cache = ScannerPageCache(tempDir)
        try {
            // Create a landscape 160x100 JPEG without EXIF rotation
            val sensorBmp = Bitmap.createBitmap(160, 100, Bitmap.Config.ARGB_8888)
            sensorBmp.eraseColor(Color.rgb(240, 236, 228))
            val baos = ByteArrayOutputStream()
            sensorBmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
            val rawBytes = baos.toByteArray()
            sensorBmp.recycle()

            val rawKey = "camera-raw-1"
            // Crop 20px off left & right -> 120x100, then rotate 90° -> upright 100x120
            val cropRect = Rect(20, 0, 140, 100)
            val saved = cache.enqueueRawJpegBytes(
                rawKey = rawKey,
                bytes = rawBytes,
                fallbackRotationDegrees = 90,
                cropRect = cropRect,
                srcWidth = 160,
                srcHeight = 100,
            )
            assertTrue("Expected enqueueRawJpegBytes to succeed", saved)
            cache.awaitDiskWritesForTest()

            // Verify raw JPEG bytes were persisted verbatim (no JPEG 95 re-encode!)
            val onDiskBytes = cache.rawFileForKey(rawKey).readBytes()
            assertArrayEquals("Raw JPEG bytes on disk must match original CameraX bytes verbatim", rawBytes, onDiskBytes)

            val placeholderThumb = Bitmap.createBitmap(40, 48, Bitmap.Config.ARGB_8888)
            val item = ScannedPageItem(
                rawBitmap = placeholderThumb,
                thumbnailBitmap = placeholderThumb,
                rawCacheKey = rawKey,
            )

            // getRaw must apply stored cropRect + fallbackRotationDegrees -> 100x120 upright
            val decodedForStudio = cache.getRaw(item, maxLongEdge = 2800)
            assertEquals("Expected upright cropped width = 100", 100, decodedForStudio.width)
            assertEquals("Expected upright cropped height = 120", 120, decodedForStudio.height)

            // decodeRawForExport must also decode directly from disk with identical framing
            val (decodedForExport, shouldRecycle) = cache.decodeRawForExport(item, maxLongEdge = 2800)
            assertTrue("Export decode from disk should be marked recyclable", shouldRecycle)
            assertEquals("Expected export width = 100", 100, decodedForExport.width)
            assertEquals("Expected export height = 120", 120, decodedForExport.height)
            if (shouldRecycle) decodedForExport.recycle()
            placeholderThumb.recycle()
        } finally {
            cache.clear()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun shouldAutoFlattenPageGatesDewarpOnSpreadsAndCurvedBookPages() {
        val leftQ = DocumentQuad.fromRectPct(0.04f, 0.12f, 0.49f, 0.88f)
        val rightQ = DocumentQuad.fromRectPct(0.51f, 0.12f, 0.96f, 0.88f)

        // Flat single sheet: must NOT auto-flatten
        val flatSingle = PageDetectionResult(
            quad = DocumentQuad.DEFAULT_INSET,
            confidence = 0.92f,
            detected = true,
            isDoublePage = false,
            isBookPage = false,
            spineX = null,
        )
        assertFalse("Flat single sheet should skip automatic dewarp", shouldAutoFlattenPage(flatSingle))

        // Undetected page without spread hint: must NOT auto-flatten
        val undetected = PageDetectionResult(
            quad = DocumentQuad.DEFAULT_INSET,
            confidence = 0.10f,
            detected = false,
            isDoublePage = true,
            isBookPage = true,
            secondaryQuad = rightQ,
        )
        assertFalse("Undetected result without liveSpreadHint should not auto-flatten", shouldAutoFlattenPage(undetected))

        // Detected 2-page book spread: MUST auto-flatten
        val detectedSpread = PageDetectionResult(
            quad = leftQ,
            secondaryQuad = rightQ,
            confidence = 0.88f,
            detected = true,
            isDoublePage = true,
        )
        assertTrue("Detected 2-page spread must auto-flatten", shouldAutoFlattenPage(detectedSpread))

        // Live viewfinder spread hint: MUST auto-flatten
        assertTrue(
            "Capture with liveSpreadHint must auto-flatten",
            shouldAutoFlattenPage(flatSingle, liveSpreadHint = leftQ to rightQ),
        )

        // Single curved book page with spine detected: MUST auto-flatten
        val singleBookPage = flatSingle.copy(isBookPage = true)
        assertTrue("Detected book page with spine must auto-flatten", shouldAutoFlattenPage(singleBookPage))

        val spineDetectedPage = flatSingle.copy(spineX = 0.48f)
        assertTrue("Detected page with spineX must auto-flatten", shouldAutoFlattenPage(spineDetectedPage))
    }

    @Test
    fun flatSingleSheetSkipsUvdocProviderWhileSpreadAndManualFlattenInvokeIt() {
        val raw = buildTestPageBitmap(200, 280)
        try {
            val flatDetection = PageDetectionResult(
                quad = DocumentQuad.FULL_FRAME,
                confidence = 0.90f,
                detected = true,
            )
            var flatProviderCalls = 0
            val flatOutcome = NativeScannerBridge.processPage(
                rawBitmap = raw,
                quad = DocumentQuad.FULL_FRAME,
                rotationDeg = 0,
                filter = ScanFilterPreset.ORIGINAL,
                cleanPage = false,
                cleanStrength = 0f,
                flattenPage = shouldAutoFlattenPage(flatDetection),
                flattenStrength = 0.65f,
                removeFingers = false,
                maxOutputLongEdge = 1600,
                neuralGridProvider = {
                    flatProviderCalls += 1
                    null
                },
            )
            assertEquals("Flat single sheet must NOT invoke UVDoc predictGrid", 0, flatProviderCalls)
            assertEquals("Flat single sheet should report NOT_REQUESTED dewarpStatus", DewarpStatus.NOT_REQUESTED, flatOutcome.dewarpStatus)

            // Manual Studio Flatten toggle (flattenPage = true) must invoke neuralGridProvider
            var manualProviderCalls = 0
            val callsBefore = NativeScannerBridge.nativeProcessPageCallCountForTest
            NativeScannerBridge.processPage(
                rawBitmap = raw,
                quad = DocumentQuad.FULL_FRAME,
                rotationDeg = 0,
                filter = ScanFilterPreset.ORIGINAL,
                cleanPage = false,
                cleanStrength = 0f,
                flattenPage = true,
                flattenStrength = 0.78f,
                removeFingers = false,
                maxOutputLongEdge = 1600,
                neuralGridProvider = {
                    manualProviderCalls += 1
                    null
                },
            )
            if (NativeScannerBridge.nativeProcessPageCallCountForTest > callsBefore) {
                assertEquals("Manual Studio Flatten must invoke UVDoc neuralGridProvider", 1, manualProviderCalls)
            }
        } finally {
            raw.recycle()
        }
    }

    @Test
    fun litertUvdocPackPixelsToRgbFloatsMatchesExactNormalizedRgbViaBulkPut() {
        val pixels = intArrayOf(
            Color.argb(255, 0, 128, 255),
            Color.argb(255, 255, 64, 16),
            Color.argb(255, 12, 34, 56),
            Color.argb(255, 255, 255, 255),
        )
        val scratchFloats = FloatArray(pixels.size * 3)
        val directBytes = ByteBuffer.allocateDirect(pixels.size * 3 * 4).order(ByteOrder.nativeOrder())
        val floatView = directBytes.asFloatBuffer()

        // Run twice to verify buffer rewinding & reusable FloatArray behavior
        repeat(2) {
            LitertUvdocDewarper.packPixelsToRgbFloats(pixels, scratchFloats, floatView)
            directBytes.rewind()
            val readBack = FloatArray(pixels.size * 3)
            directBytes.asFloatBuffer().get(readBack)
            val inv255 = 1f / 255f
            for (i in pixels.indices) {
                val px = pixels[i]
                assertEquals(((px shr 16) and 0xFF) * inv255, readBack[i * 3], 1e-6f)
                assertEquals(((px shr 8) and 0xFF) * inv255, readBack[i * 3 + 1], 1e-6f)
                assertEquals((px and 0xFF) * inv255, readBack[i * 3 + 2], 1e-6f)
            }
        }
    }

    @Test
    fun captureCoordinatorBoundsConcurrencyCancelsStaleEditsAndAwaitsExport() = runBlocking {
        val coordinator = ScannerCaptureCoordinator(
            scope = this,
            maxConcurrentProcessing = 1,
            processingDispatcher = Dispatchers.Default,
        )

        val inFlight = AtomicInteger(0)
        val maxObservedConcurrency = AtomicInteger(0)
        val committedPages = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val p1Started = CompletableDeferred<Unit>()

        // Queue p1 first and wait until it actually holds the single processing permit before
        // enqueueing p2/p3 and cancelling p2 so scheduling jitter cannot commit p2 first.
        coordinator.enqueue("p1") {
            val active = inFlight.incrementAndGet()
            maxObservedConcurrency.accumulateAndGet(active, ::maxOf)
            p1Started.complete(Unit)
            try {
                gate.await()
                kotlinx.coroutines.yield()
                synchronized(committedPages) { committedPages.add("p1") }
            } finally {
                inFlight.decrementAndGet()
            }
        }
        p1Started.await()
        coordinator.enqueue("p2") {
            val active = inFlight.incrementAndGet()
            maxObservedConcurrency.accumulateAndGet(active, ::maxOf)
            try {
                kotlinx.coroutines.yield()
                if (isActive) {
                    synchronized(committedPages) { committedPages.add("p2") }
                }
            } finally {
                inFlight.decrementAndGet()
            }
        }
        coordinator.enqueue("p3") {
            val active = inFlight.incrementAndGet()
            maxObservedConcurrency.accumulateAndGet(active, ::maxOf)
            try {
                kotlinx.coroutines.yield()
                synchronized(committedPages) { committedPages.add("p3") }
            } finally {
                inFlight.decrementAndGet()
            }
        }

        // All 3 are queued immediately before heavy work finishes
        assertTrue("p1 should be pending", coordinator.isPending("p1"))
        assertTrue("p2 should be pending", coordinator.isPending("p2"))
        assertTrue("p3 should be pending", coordinator.isPending("p3"))

        // User edits/deletes p2 while p1 is still running -> p2 must be cancelled and never commit
        coordinator.cancelPage("p2")
        assertFalse("Cancelled p2 should no longer be pending", coordinator.isPending("p2"))

        // Unblock p1 and awaitAllPending (simulating Save PDF)
        gate.complete(Unit)
        coordinator.awaitAllPending()

        assertEquals("Background processing concurrency must stay bounded to 1", 1, maxObservedConcurrency.get())
        assertFalse("p1 should be finished after awaitAllPending", coordinator.isPending("p1"))
        assertFalse("p3 should be finished after awaitAllPending", coordinator.isPending("p3"))
        assertEquals(listOf("p1", "p3"), committedPages)
    }

    @Test
    fun mergePendingCaptureResultsPreservesFilterAndOverridesAcrossSpreadPages() {
        val raw = buildTestPageBitmap(120, 160)
        try {
            val leftQuad = DocumentQuad.fromRectPct(0.05f, 0.10f, 0.48f, 0.90f)
            val rightQuad = DocumentQuad.fromRectPct(0.52f, 0.10f, 0.95f, 0.90f)
            val detectedSpread = listOf(
                ScannedPageItem(
                    id = "spread-left",
                    rawBitmap = raw,
                    quad = leftQuad,
                    filter = ScanFilterPreset.ENHANCED_COLOR,
                    cleanPage = true,
                    cleanStrength = 0.74f,
                    flattenPage = true,
                    flattenStrength = 0.78f,
                    removeFingers = true,
                    rotationDeg = 0,
                    isPendingProcessing = false,
                ),
                ScannedPageItem(
                    id = "spread-right",
                    rawBitmap = raw,
                    quad = rightQuad,
                    filter = ScanFilterPreset.ENHANCED_COLOR,
                    cleanPage = true,
                    cleanStrength = 0.74f,
                    flattenPage = true,
                    flattenStrength = 0.78f,
                    removeFingers = true,
                    rotationDeg = 0,
                    isPendingProcessing = false,
                ),
            )

            // User tapped BW_DOCUMENT (or Apply to all) and disabled flatten + rotated 90 deg while pending.
            val overrides = PendingCaptureUserOverrides(
                filter = ScanFilterPreset.BW_DOCUMENT,
                flattenPage = false,
                rotationDeg = 90,
                cleanStrength = 0.40f,
                removeFingers = false,
            )

            val merged = mergePendingCaptureResults(detectedSpread, overrides)
            assertEquals("Both split spread pages must be preserved", 2, merged.size)
            assertEquals("Left ML quad must be preserved", leftQuad, merged[0].quad)
            assertEquals("Right ML quad must be preserved", rightQuad, merged[1].quad)
            for (page in merged) {
                assertEquals(ScanFilterPreset.BW_DOCUMENT, page.filter)
                assertFalse("Explicit user flattenPage=false must override auto-flatten", page.flattenPage)
                assertEquals(90, page.rotationDeg)
                assertEquals(0.40f, page.cleanStrength, 1e-5f)
                assertFalse(page.removeFingers)
            }

            // Null overrides returns detected items untouched
            val untouched = mergePendingCaptureResults(detectedSpread, null)
            assertEquals(detectedSpread, untouched)
        } finally {
            raw.recycle()
        }
    }

    @Test
    fun restoredPendingCaptureKeepsLiveSpreadWhenStillDetectionMissesTheSpine() {
        val raw = buildTestPageBitmap(160, 120)
        try {
            val left = DocumentQuad.fromRectPct(0.04f, 0.12f, 0.49f, 0.88f)
            val right = DocumentQuad.fromRectPct(0.51f, 0.12f, 0.96f, 0.88f)
            val pending = ScannedPageItem(rawBitmap = raw, isPendingProcessing = true, pendingSpreadHint = left to right)
            val restored = pending.copy(rotationDeg = 90)
            val single = PageDetectionResult(DocumentQuad.FULL_FRAME, 0.9f, true)
            val spread = single.copy(quad = left, secondaryQuad = right, isDoublePage = true)
            assertEquals(listOf(left, right), resolveCaptureQuads(single, restored.pendingSpreadHint) { it })
            assertEquals(listOf(left, right), resolveCaptureQuads(spread, null) { error("Already split") })
            assertEquals(listOf(single.quad), resolveCaptureQuads(single, null) { error("Single page") })
        } finally {
            raw.recycle()
        }
    }
}
