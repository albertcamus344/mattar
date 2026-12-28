package com.mattar.app.features.create

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.hardware.camera2.CaptureResult
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.create.scanner.CameraAfFocusMonitor
import com.mattar.app.features.create.scanner.CameraBindingCoordinator
import com.mattar.app.features.create.scanner.LitertDocumentDetector
import com.mattar.app.features.create.scanner.NativeScannerBridge
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScannerFocusCacheAndFallbackTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun afMonitor_unblocksAfterNotFocusedLockedGracePeriod_andResetsOnCoordinatorLifecycle() {
        var nowMs = 1_000L
        val afMonitor = CameraAfFocusMonitor(
            passiveUnfocusedGraceMs = 800L,
            clockMs = { nowMs },
        )

        // Fresh monitor starts unblocked before any Camera2 callback fires
        assertTrue(afMonitor.isFocusLockedOrPassive)

        // Tap-to-focus miss enters NOT_FOCUSED_LOCKED -> blocks initially, unblocks after grace period
        afMonitor.onAfState(CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED, nowMs)
        assertFalse(afMonitor.isFocusLockedOrPassiveAt(1_400L))
        nowMs = 1_850L
        assertTrue(afMonitor.isFocusLockedOrPassive)

        // Active AF scan keeps blocking past the grace period
        afMonitor.onAfState(CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN, nowMs)
        nowMs = 5_000L
        assertFalse(afMonitor.isFocusLockedOrPassive)

        // Binding coordinator resets AF monitor on beginSession() and releaseSession()
        val coordinator = CameraBindingCoordinator<Unit, String>(
            attachAnalyzer = {},
            unbindAll = {},
            clearAnalyzer = {},
            bind = { "camera" },
            afMonitor = afMonitor,
        )
        val token = coordinator.beginSession()
        assertTrue("beginSession must reset stale ACTIVE_SCAN block", afMonitor.isFocusLockedOrPassive)

        afMonitor.onAfState(CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN, nowMs)
        assertFalse(afMonitor.isFocusLockedOrPassive)
        coordinator.releaseSession(token)
        assertTrue("releaseSession must reset AF state", afMonitor.isFocusLockedOrPassive)
    }

    @Test
    fun nativeBridge_compositesPremultipliedAlphaOnWhite_andOnlyFallsBackWhenLibraryAbsent() {
        val opaque = byteArrayOf(10, 20, 30, 0xFF.toByte(), 40, 50, 60, 0xFF.toByte())
        assertFalse(NativeScannerBridge.compositePremultipliedRgbaOnWhite(opaque))

        // Pixel 0: premultiplied (100, 50, 0) with alpha 128 -> background white adds (255 - 128) = 127
        // Pixel 1: transparent (0, 0, 0, 0) -> pure opaque white (255, 255, 255, 255)
        val premul = byteArrayOf(
            100,
            50,
            0,
            128.toByte(),
            0,
            0,
            0,
            0,
        )
        assertTrue(NativeScannerBridge.compositePremultipliedRgbaOnWhite(premul))
        assertArrayEquals(
            byteArrayOf(
                227.toByte(),
                177.toByte(),
                127.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
            ),
            premul,
        )

        assertTrue(NativeScannerBridge.isNativeLibraryUnavailable(UnsatisfiedLinkError("missing libmattar_ffi.so")))
        assertTrue(
            NativeScannerBridge.isNativeLibraryUnavailable(
                IllegalStateException("wrapped", NoClassDefFoundError("uniffi/mattar_ffi")),
            ),
        )
        assertFalse(NativeScannerBridge.isNativeLibraryUnavailable(IllegalArgumentException("bad grid dims")))
    }

    @Test
    fun pageCache_saveRawReportsFailureWhenCleared_defersCleanupDuringExport_andSweepsOrphans() {
        val cacheRoot = tempFolder.newFolder("scanner_cache_root")

        // Create one stale (>2h) orphan dir and one fresh sibling session dir before init
        val staleOrphan = File(cacheRoot, "mattar_scan_1000_1").apply {
            mkdirs()
            File(this, "leftover.jpg").writeText("old")
            setLastModified(System.currentTimeMillis() - 3L * 60L * 60L * 1000L)
        }
        val freshSibling = File(cacheRoot, "mattar_scan_2000_2").apply {
            mkdirs()
            File(this, "active.jpg").writeText("active")
        }

        val cache = ScannerPageCache(cacheDir = cacheRoot)
        cache.awaitDiskWritesForTest()
        assertFalse("Stale orphaned scan dir should be swept on init", staleOrphan.exists())
        assertTrue("Fresh active scan dir must be preserved", freshSibling.exists())

        val bmp: Bitmap = createBitmap(64, 64)
        Canvas(bmp).drawColor(Color.WHITE)

        assertTrue(cache.saveRaw("k1", bmp, keepInMemCache = false))
        assertTrue(cache.rawFileForKey("k1").exists())

        // Defer cleanup while export is in flight; clear completes off-thread when export ends
        cache.beginExport()
        cache.clear(async = true)
        assertTrue("Session dir must remain until endExport", cache.sessionDirForTest().exists())
        assertFalse("saveRaw must return false once clear is requested", cache.saveRaw("k2", bmp))
        cache.endExport(asyncClear = true)

        val deadline = System.currentTimeMillis() + 5_000L
        while (cache.sessionDirForTest().exists() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L)
        }
        assertFalse("Session dir must be removed after endExport(asyncClear = true)", cache.sessionDirForTest().exists())
        bmp.recycle()
    }

    @Test
    fun pageCache_saveRawJpegBytesRejectsAfterClear_andSaveRawClearsStaleMetadata() {
        val cacheRoot = tempFolder.newFolder("scanner_raw_meta_root")
        val cache = ScannerPageCache(cacheDir = cacheRoot)
        val landscapeBmp = createBitmap(80, 40)
        Canvas(landscapeBmp).drawColor(Color.WHITE)
        val jpegBytes = ByteArrayOutputStream().use { out ->
            landscapeBmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
            out.toByteArray()
        }

        try {
            // Save raw JPEG bytes with 90-degree fallback rotation metadata -> decoded upright is 40x80
            assertTrue(cache.saveRawJpegBytes("shared_key", jpegBytes, fallbackRotationDegrees = 90))
            val placeholder = createBitmap(16, 16)
            val item = ScannedPageItem(id = "p1", rawBitmap = placeholder, rawCacheKey = "shared_key")
            val (firstExport, recycleFirst) = cache.decodeRawForExport(item, maxLongEdge = 200)
            assertEquals(40, firstExport.width)
            assertEquals(80, firstExport.height)
            if (recycleFirst) firstExport.recycle()

            // Overwrite same key with an already-upright 80x40 bitmap via saveRaw -> stale 90-deg metadata must be cleared
            assertTrue(cache.saveRaw("shared_key", landscapeBmp, keepInMemCache = false))
            val (secondExport, recycleSecond) = cache.decodeRawForExport(item, maxLongEdge = 200)
            assertEquals(80, secondExport.width)
            assertEquals(40, secondExport.height)
            if (recycleSecond) secondExport.recycle()
            placeholder.recycle()

            // Once clear is requested, saveRawJpegBytes must refuse to write
            cache.clear(async = false)
            cache.awaitClearForTest()
            assertFalse(cache.saveRawJpegBytes("late_key", jpegBytes, fallbackRotationDegrees = 90))
            assertFalse(cache.rawFileForKey("late_key").exists())
        } finally {
            landscapeBmp.recycle()
        }
    }

    @Test
    fun sanitizeScanPdfTitle_rejectsEmptyStems_stripsUnsafeChars_andAppendsPdfExtension() {
        assertNull(sanitizeScanPdfTitle(""))
        assertNull(sanitizeScanPdfTitle("   "))
        assertNull(sanitizeScanPdfTitle(".pdf"))
        assertNull(sanitizeScanPdfTitle("   .PDF  "))
        assertNull(sanitizeScanPdfTitle("///\\:*?\"<>|"))
        assertNull(sanitizeScanPdfTitle("...pdf"))

        assertEquals("Invoice Q4 2026.pdf", sanitizeScanPdfTitle("  Invoice / Q4 : 2026  "))
        assertEquals("Notes.pdf", sanitizeScanPdfTitle("Notes.PDF"))
        assertEquals("hidden.pdf", sanitizeScanPdfTitle("..hidden.pdf"))
        assertEquals("Meeting Notes.pdf", sanitizeScanPdfTitle("Meeting\n\tNotes"))
    }

    @Test
    fun litertDetector_withoutModelAsset_stillDetectsPageAndProducesInteriorFingerprint() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val detector = LitertDocumentDetector(context, assetPath = "models/missing_for_test.tflite")
        val bmp = createBitmap(240, 320)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(24, 26, 30))
        val paperPaint = Paint().apply { color = Color.rgb(244, 244, 240) }
        canvas.drawRect(36f, 44f, 204f, 276f, paperPaint)
        val textPaint = Paint().apply { color = Color.rgb(28, 30, 34) }
        for (row in 0 until 8) {
            val y = 72f + row * 22f
            canvas.drawRect(54f, y, 184f, y + 6f, textPaint)
        }

        val lumaBytes = ByteArray(240 * 320)
        val px = IntArray(240 * 320)
        bmp.getPixels(px, 0, 240, 0, 0, 240, 320)
        for (i in px.indices) {
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            lumaBytes[i] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
        }
        val imageProxy = createSyntheticLumaImageProxy(240, 320, lumaBytes)

        try {
            val bmpResult = detector.detectFromBitmap(bmp)
            assertTrue("Detector should still detect document bitmap without LiteRT model", bmpResult.detected)

            val liveResult = detector.detectFromImageProxy(imageProxy)
            assertTrue("Detector should still detect document ImageProxy without LiteRT model", liveResult.detected)
            assertNotNull(
                "Detector must attach interior ZNCC fingerprint even when LiteRT model is unavailable",
                liveResult.lumaFingerprint,
            )
        } finally {
            detector.close()
            bmp.recycle()
        }
    }

    private fun createSyntheticLumaImageProxy(width: Int, height: Int, yBytes: ByteArray): ImageProxy {
        val plane = Proxy.newProxyInstance(
            ImageProxy.PlaneProxy::class.java.classLoader,
            arrayOf(ImageProxy.PlaneProxy::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getRowStride" -> width
                "getPixelStride" -> 1
                "getBuffer" -> ByteBuffer.wrap(yBytes)
                else -> null
            }
        } as ImageProxy.PlaneProxy
        val imageInfo = Proxy.newProxyInstance(
            ImageInfo::class.java.classLoader,
            arrayOf(ImageInfo::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getRotationDegrees" -> 0
                "getTimestamp" -> 0L
                else -> null
            }
        } as ImageInfo
        return Proxy.newProxyInstance(
            ImageProxy::class.java.classLoader,
            arrayOf(ImageProxy::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getWidth" -> width
                "getHeight" -> height
                "getCropRect" -> Rect(0, 0, width, height)
                "getPlanes" -> arrayOf(plane)
                "getImageInfo" -> imageInfo
                else -> null
            }
        } as ImageProxy
    }
}
