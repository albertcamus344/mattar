package com.mattar.app.features.create

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Looper
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import com.mattar.app.features.create.scanner.LitertUvdocDewarper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScannerDecodeAndTieredCacheTest {
    private fun writeSyntheticExifJpeg(
        dir: File,
        name: String,
        width: Int,
        height: Int,
        orientation: Int,
    ): File {
        val file = File(dir, name)
        val bmp = createBitmap(width, height)
        try {
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            // Solid red marker in the top-left quadrant (in sensor coordinates)
            val markerW = (width * 0.25f).coerceAtLeast(32f)
            val markerH = (height * 0.25f).coerceAtLeast(32f)
            val redPaint = Paint().apply { color = Color.RED }
            canvas.drawRect(0f, 0f, markerW, markerH, redPaint)
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
        } finally {
            bmp.recycle()
        }
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
        return file
    }

    private fun assertRedPixel(bitmap: Bitmap, x: Int, y: Int, label: String) {
        val px = bitmap.getPixel(x.coerceIn(0, bitmap.width - 1), y.coerceIn(0, bitmap.height - 1))
        assertTrue(
            "$label expected RED at ($x, $y), got R=${Color.red(px)} G=${Color.green(px)} B=${Color.blue(px)}",
            Color.red(px) > 180 && Color.green(px) < 80 && Color.blue(px) < 80,
        )
    }

    @Test
    fun decodeUprightBitmapFromBytesAndFile_clamps12MpAnd16MpAcrossExifRotationsAndCrop() {
        val tempDir = Files.createTempDirectory("scanner_decode_12_16mp").toFile()
        try {
            val sensors = listOf(
                Triple("12mp", 4032, 3024),
                Triple("16mp", 4608, 3456),
            )
            val orientations = listOf(
                ExifInterface.ORIENTATION_NORMAL to false,
                ExifInterface.ORIENTATION_ROTATE_90 to true,
                ExifInterface.ORIENTATION_ROTATE_180 to false,
                ExifInterface.ORIENTATION_ROTATE_270 to true,
            )

            for ((label, sensorW, sensorH) in sensors) {
                for ((orientation, swapsAxes) in orientations) {
                    val file = writeSyntheticExifJpeg(
                        dir = tempDir,
                        name = "${label}_o$orientation.jpg",
                        width = sensorW,
                        height = sensorH,
                        orientation = orientation,
                    )
                    val bytes = file.readBytes()

                    // 1. Export tier (2800 px) from bytes without crop
                    val exportFromBytes = decodeUprightBitmapFromBytes(
                        bytes = bytes,
                        maxLongEdge = SCANNER_EXPORT_RAW_MAX_LONG_EDGE,
                    )
                    assertNotNull("$label o=$orientation bytes export decode failed", exportFromBytes)
                    try {
                        val longEdge = max(exportFromBytes!!.width, exportFromBytes.height)
                        assertEquals(
                            "$label o=$orientation export long edge must clamp to 2800",
                            SCANNER_EXPORT_RAW_MAX_LONG_EDGE,
                            longEdge,
                        )
                        if (swapsAxes) {
                            assertTrue(
                                "$label o=$orientation should be portrait after 90/270 rotation",
                                exportFromBytes.height > exportFromBytes.width,
                            )
                        } else {
                            assertTrue(
                                "$label o=$orientation should remain landscape",
                                exportFromBytes.width > exportFromBytes.height,
                            )
                        }
                    } finally {
                        exportFromBytes?.recycle()
                    }

                    // 2. Export tier (2800 px) from bytes with non-empty viewfinder crop rectangle
                    val cropRect = Rect(
                        sensorW / 10,
                        sensorH / 12,
                        sensorW - sensorW / 10,
                        sensorH - sensorH / 12,
                    )
                    val croppedFromBytes = decodeUprightBitmapFromBytes(
                        bytes = bytes,
                        maxLongEdge = SCANNER_EXPORT_RAW_MAX_LONG_EDGE,
                        cropRect = cropRect,
                        srcWidth = sensorW,
                        srcHeight = sensorH,
                    )
                    assertNotNull("$label o=$orientation cropped decode failed", croppedFromBytes)
                    try {
                        val longEdge = max(croppedFromBytes!!.width, croppedFromBytes.height)
                        assertTrue(
                            "$label o=$orientation cropped long edge ($longEdge) must be <= 2800",
                            longEdge <= SCANNER_EXPORT_RAW_MAX_LONG_EDGE,
                        )
                        val expectedAspect = if (swapsAxes) {
                            cropRect.height().toFloat() / cropRect.width().toFloat()
                        } else {
                            cropRect.width().toFloat() / cropRect.height().toFloat()
                        }
                        val actualAspect = croppedFromBytes.width.toFloat() / croppedFromBytes.height.toFloat()
                        assertTrue(
                            "$label o=$orientation cropped aspect mismatch: expected=$expectedAspect actual=$actualAspect",
                            abs(expectedAspect - actualAspect) < 0.02f,
                        )
                    } finally {
                        croppedFromBytes?.recycle()
                    }

                    // 3. Preview tier (1600 px) from file via decodeUprightBitmap
                    val previewFromFile = decodeUprightBitmap(
                        file = file,
                        maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                    )
                    assertNotNull("$label o=$orientation file preview decode failed", previewFromFile)
                    try {
                        val longEdge = max(previewFromFile!!.width, previewFromFile.height)
                        assertEquals(
                            "$label o=$orientation file preview long edge must clamp to 1600",
                            SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                            longEdge,
                        )
                        // Verify red corner marker landed in the expected upright corner
                        when (orientation) {
                            ExifInterface.ORIENTATION_NORMAL ->
                                assertRedPixel(previewFromFile, 40, 40, "$label NORMAL")
                            ExifInterface.ORIENTATION_ROTATE_90 ->
                                assertRedPixel(previewFromFile, previewFromFile.width - 40, 40, "$label ROTATE_90")
                            ExifInterface.ORIENTATION_ROTATE_180 ->
                                assertRedPixel(
                                    previewFromFile,
                                    previewFromFile.width - 40,
                                    previewFromFile.height - 40,
                                    "$label ROTATE_180",
                                )
                            ExifInterface.ORIENTATION_ROTATE_270 ->
                                assertRedPixel(previewFromFile, 40, previewFromFile.height - 40, "$label ROTATE_270")
                        }
                    } finally {
                        previewFromFile?.recycle()
                    }

                    file.delete()
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun decodeUprightBitmap_handlesFlippedAndTransposedExifOrientationsWithScaling() {
        val tempDir = Files.createTempDirectory("scanner_decode_exif_flips").toFile()
        try {
            val cases = listOf(
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
                ExifInterface.ORIENTATION_FLIP_VERTICAL,
                ExifInterface.ORIENTATION_TRANSPOSE,
                ExifInterface.ORIENTATION_TRANSVERSE,
            )
            for (orientation in cases) {
                val file = writeSyntheticExifJpeg(
                    dir = tempDir,
                    name = "flip_o$orientation.jpg",
                    width = 800,
                    height = 400,
                    orientation = orientation,
                )
                val decoded = decodeUprightBitmap(file, maxLongEdge = 400)
                assertNotNull("Expected decoded bitmap for orientation=$orientation", decoded)
                try {
                    assertEquals(400, max(decoded!!.width, decoded.height))
                    when (orientation) {
                        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> {
                            assertEquals(400, decoded.width)
                            assertEquals(200, decoded.height)
                            assertRedPixel(decoded, decoded.width - 20, 20, "FLIP_HORIZONTAL")
                        }
                        ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                            assertEquals(400, decoded.width)
                            assertEquals(200, decoded.height)
                            assertRedPixel(decoded, 20, decoded.height - 20, "FLIP_VERTICAL")
                        }
                        ExifInterface.ORIENTATION_TRANSPOSE -> {
                            assertEquals(200, decoded.width)
                            assertEquals(400, decoded.height)
                            assertRedPixel(decoded, 20, 20, "TRANSPOSE")
                        }
                        ExifInterface.ORIENTATION_TRANSVERSE -> {
                            assertEquals(200, decoded.width)
                            assertEquals(400, decoded.height)
                            assertRedPixel(decoded, decoded.width - 20, decoded.height - 20, "TRANSVERSE")
                        }
                    }
                } finally {
                    decoded?.recycle()
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun computeScannerCacheBudgetKb_clampsEighthOfHeapBetween32MbAnd48Mb() {
        val mb = 1024L * 1024L
        // 128 MB heap -> 16 MB -> clamped up to 32 MB
        assertEquals(32 * 1024, computeScannerCacheBudgetKb(128L * mb))
        // 256 MB heap -> 32 MB
        assertEquals(32 * 1024, computeScannerCacheBudgetKb(256L * mb))
        // 320 MB heap -> 40 MB
        assertEquals(40 * 1024, computeScannerCacheBudgetKb(320L * mb))
        // 512 MB heap -> 64 MB -> clamped down to 48 MB
        assertEquals(48 * 1024, computeScannerCacheBudgetKb(512L * mb))
    }

    @Test
    fun scannerPageCache_separatesPreviewAndExportTiersAndHitsMemoryOnRepeatedStudioReads() {
        val tempDir = Files.createTempDirectory("scanner_tiered_cache_test").toFile()
        val cache = ScannerPageCache(tempDir, maxMemoryCacheKb = 48 * 1024)
        val thumb = createBitmap(180, 240)
        val fullExportCapture = createBitmap(2800, 2100)
        try {
            val rawKey = "page-12mp-capture"
            // Default saveRaw persists to disk at export tier without polluting memCache
            cache.saveRaw(rawKey, fullExportCapture)
            assertNull(
                "2800 px capture must not be inserted into full memCache by default",
                cache.getRawFullMemOnly(rawKey),
            )
            assertNull(
                "saveRaw must not populate preview memCache before Studio access",
                cache.getRawPreviewMemOnly(rawKey),
            )
            assertTrue("Raw capture must be persisted to disk", cache.rawFileForKey(rawKey).exists())

            val item = ScannedPageItem(
                rawBitmap = thumb,
                thumbnailBitmap = thumb,
                rawCacheKey = rawKey,
            )

            // First Studio getRaw decodes from disk at 1600 px preview tier and caches in memory
            val studioFirst = cache.getRaw(item)
            assertEquals(1600, studioFirst.width)
            assertEquals(1200, studioFirst.height)
            assertSame(
                "Preview raw bitmap must be stored under preview memCache tier",
                studioFirst,
                cache.getRawPreviewMemOnly(rawKey),
            )

            // Export decodes directly from disk at 2800 px without inserting into or evicting memCache
            val (exportBmp, shouldRecycle) = cache.decodeRawForExport(item)
            assertTrue("Export bitmap decoded from disk must be marked recyclable", shouldRecycle)
            assertEquals(2800, exportBmp.width)
            assertEquals(2100, exportBmp.height)
            assertNotSame("Export bitmap must be distinct from cached Studio preview", studioFirst, exportBmp)
            assertNull(
                "decodeRawForExport must not insert export bitmap into memCache",
                cache.getRawFullMemOnly(rawKey),
            )
            exportBmp.recycle()

            // Remove the disk file to prove the second Studio getRaw hits memCache without disk decode
            assertTrue(cache.rawFileForKey(rawKey).delete())
            val studioSecond = cache.getRaw(item)
            assertSame(
                "Repeated Studio getRaw must return the cached 1600 px in-memory bitmap",
                studioFirst,
                studioSecond,
            )
            assertFalse("Cached Studio preview bitmap must remain unrecycled", studioSecond.isRecycled)
        } finally {
            fullExportCapture.recycle()
            thumb.recycle()
            cache.clear()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun scannerPageCache_coexistsMultiple1600PxRawsAndProcessedPreviewsWithoutThrashing() {
        val tempDir = Files.createTempDirectory("scanner_coexist_cache_test").toFile()
        val cache = ScannerPageCache(tempDir, maxMemoryCacheKb = 48 * 1024)
        val thumb = createBitmap(180, 240)
        try {
            // 2 pages x (1600x1200 raw ~7.3 MB + 1600x1200 processed ~7.3 MB) = ~29.3 MB < 48 MB
            val pageRawKeys = listOf("p1", "p2")
            val cachedRaws = mutableMapOf<String, Bitmap>()
            for (key in pageRawKeys) {
                val exportRaw = createBitmap(2800, 2100)
                cache.saveRaw(key, exportRaw, keepInMemCache = false)
                val preview = cache.cacheRawPreview(key, exportRaw)
                exportRaw.recycle()
                assertEquals(1600, preview.width)
                assertEquals(1200, preview.height)
                cachedRaws[key] = preview

                val processed = createBitmap(1600, 1200)
                cache.saveProcessed(key, sig = 42, bitmap = processed, keepInMemCache = true)
            }

            for (key in pageRawKeys) {
                val item = ScannedPageItem(id = key, rawBitmap = thumb, rawCacheKey = key)
                assertSame(
                    "1600 px raw for $key should remain resident in memCache",
                    cachedRaws[key],
                    cache.getRaw(item),
                )
                assertNotNull(
                    "1600 px processed preview for $key should remain resident in memCache",
                    cache.getProcessedMemOnly(key, sig = 42),
                )
            }
        } finally {
            thumb.recycle()
            cache.clear()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun computeDecodeSampleSize_usesSampleSize2For12MpPreviewAnd1ForExport() {
        assertEquals(
            "12MP preview decode (1600px) must use inSampleSize = 2 to cut decode RAM by 4x",
            2,
            computeDecodeSampleSize(4000, 3000, SCANNER_PREVIEW_RAW_MAX_LONG_EDGE),
        )
        assertEquals(
            "12MP export decode (2800px) must preserve full sharpness with inSampleSize = 1",
            1,
            computeDecodeSampleSize(4000, 3000, SCANNER_EXPORT_RAW_MAX_LONG_EDGE),
        )
    }

    @Test
    fun computeScannerPendingWriteBudgetBytes_staysBoundedRelativeToMemCache() {
        val mb = 1024L * 1024L
        assertEquals(16L * mb, computeScannerPendingWriteBudgetBytes(32 * 1024))
        assertEquals(20L * mb, computeScannerPendingWriteBudgetBytes(40 * 1024))
        assertEquals(24L * mb, computeScannerPendingWriteBudgetBytes(48 * 1024))
    }

    @Test
    fun scannerPageCache_boundsQueuedBitmapBytesAcross40PlusKeepInMemFalseWrites() {
        val tempDir = Files.createTempDirectory("scanner_bounded_queue_test").toFile()
        val sampleBmp = createBitmap(200, 200)
        val singleBmpBytes = sampleBmp.allocationByteCount.toLong()
        val maxQueueBytes = singleBmpBytes * 3L
        val maxQueueEntries = 4
        val cache = ScannerPageCache(
            cacheDir = tempDir,
            maxMemoryCacheKb = 32 * 1024,
            maxPendingDiskWriteBytes = maxQueueBytes,
            maxPendingDiskWriteEntries = maxQueueEntries,
            diskWriteCompressor = { bitmap, quality, out ->
                java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2L))
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            },
            isMainThreadCheck = { false },
        )
        try {
            val producerError = AtomicReference<Throwable?>(null)
            val producerDone = CountDownLatch(1)
            thread(name = "test-batch-importer") {
                try {
                    // 24 pages x (geometry + processed) = 48 distinct keepInMemCache=false writes
                    for (idx in 1..24) {
                        val pageId = "batch-page-$idx"
                        val geom = createBitmap(200, 200).apply { eraseColor(Color.WHITE) }
                        val proc = createBitmap(200, 200).apply { eraseColor(Color.LTGRAY) }
                        try {
                            cache.saveGeometryIntermediate(
                                pageId = pageId,
                                geomSig = idx * 10,
                                bitmap = geom,
                                metadata = GeometryStageMetadata(),
                                keepInMemCache = false,
                            )
                            cache.saveProcessed(
                                pageId = pageId,
                                sig = idx * 10 + 1,
                                bitmap = proc,
                                keepInMemCache = false,
                            )
                        } finally {
                            geom.recycle()
                            proc.recycle()
                        }
                    }
                } catch (t: Throwable) {
                    producerError.set(t)
                } finally {
                    producerDone.countDown()
                }
            }

            assertTrue("Batch producer should finish within timeout", producerDone.await(15, TimeUnit.SECONDS))
            assertNull("Batch producer must not throw", producerError.get())

            val peakBytes = cache.peakPendingWriteBytesForTest()
            assertTrue("Expected queued writes to be tracked (peak=$peakBytes)", peakBytes > 0L)
            assertTrue(
                "Peak queued bitmap bytes ($peakBytes) must not exceed budget ($maxQueueBytes)",
                peakBytes <= maxQueueBytes,
            )

            cache.awaitDiskWritesForTest(timeoutMs = 15_000L)
            val lastProcessed = cache.getProcessed("batch-page-24", sig = 241)
            assertNotNull("Final imported page must be readable after queue drain", lastProcessed)
            assertFalse(lastProcessed!!.isRecycled)
        } finally {
            sampleBmp.recycle()
            cache.clear()
            cache.awaitClearForTest()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun scannerSessionResources_defersDewarperGridCacheAndPageCacheTeardownUntilActiveExportsClose() {
        val tempDir = Files.createTempDirectory("scanner_deferred_export_teardown").toFile()
        val cache = ScannerPageCache(tempDir)
        val previewBmp = createBitmap(128, 160)
        val detectorCloseCount = AtomicInteger(0)
        val dewarperClosed = AtomicBoolean(false)
        val dewarperCloseCount = AtomicInteger(0)
        val predictCount = AtomicInteger(0)

        val session = ScannerSessionResources(
            pageCache = cache,
            detectorResource = AutoCloseable { detectorCloseCount.incrementAndGet() },
            dewarperResource = AutoCloseable {
                dewarperClosed.set(true)
                dewarperCloseCount.incrementAndGet()
            },
            uvdocPredictor = {
                if (dewarperClosed.get()) {
                    null
                } else {
                    val idx = predictCount.incrementAndGet()
                    LitertUvdocDewarper.PredictedGrid(
                        gridW = 2,
                        gridH = 2,
                        coords = floatArrayOf(idx.toFloat(), 0f, 0f, 1f, 1f, 0f, 1f, 1f),
                    )
                }
            },
        )
        try {
            cache.saveRaw("raw-1", previewBmp)
            val preCachedGrid = session.predictAndCacheUvdocGrid("page-1_grid", previewBmp)
            assertNotNull("Expected initial grid prediction to succeed", preCachedGrid)
            assertEquals(1, predictCount.get())

            // Start two overlapping exports before UI disposal.
            val export1 = session.tryBeginExport()
            val export2 = session.tryBeginExport()
            assertNotNull(export1)
            assertNotNull(export2)
            assertEquals(2, session.activeExportCountForTest())

            // Dispose UI while exports are active: live detector closes immediately, export resources stay open.
            session.onUiDisposed()
            assertTrue("Detector should close asynchronously on UI disposal", session.awaitDetectorClosedForTest())
            assertEquals(1, detectorCloseCount.get())
            assertEquals(0, dewarperCloseCount.get())
            assertFalse("Dewarper must remain open while exports are active", dewarperClosed.get())
            assertTrue("Session cache directory must remain intact while exports are active", cache.sessionDirForTest().exists())

            // Cached grid hit and uncached page prediction must both succeed after UI disposal.
            assertSame(
                "Cached UVDoc grid must remain readable during active export after UI disposal",
                preCachedGrid,
                session.getCachedUvdocGrid("page-1_grid"),
            )
            val uncachedGrid = session.predictAndCacheUvdocGrid("page-2_grid", previewBmp)
            assertNotNull("Uncached page prediction must succeed while export lease is held", uncachedGrid)
            assertEquals(2, predictCount.get())
            assertEquals(2, session.cachedUvdocGridCountForTest())

            // Closing the first export must still keep resources alive for the second export.
            export1!!.close()
            assertEquals(1, session.activeExportCountForTest())
            assertEquals(0, dewarperCloseCount.get())
            assertTrue(cache.sessionDirForTest().exists())

            // Closing the last export triggers async teardown of dewarper, grid cache, and page cache.
            export2!!.close()
            assertTrue(
                "Export resources should close asynchronously once last export finishes",
                session.awaitExportResourcesClosedForTest(),
            )
            assertEquals(0, session.activeExportCountForTest())
            assertEquals(1, dewarperCloseCount.get())
            assertTrue(dewarperClosed.get())
            assertEquals(0, session.cachedUvdocGridCountForTest())
            assertNull(session.getCachedUvdocGrid("page-1_grid"))
            assertNull("New exports must be rejected after session teardown", session.tryBeginExport())
            assertFalse("Session cache directory must be deleted after last export closes", cache.sessionDirForTest().exists())
        } finally {
            previewBmp.recycle()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun scannerSessionResources_closeOperationsAreIdempotentAndCleanUpOnExportFailure() {
        val tempDir = Files.createTempDirectory("scanner_idempotent_close_test").toFile()
        val cache = ScannerPageCache(tempDir)
        val detectorCloseCount = AtomicInteger(0)
        val dewarperCloseCount = AtomicInteger(0)

        val session = ScannerSessionResources(
            pageCache = cache,
            detectorResource = AutoCloseable { detectorCloseCount.incrementAndGet() },
            dewarperResource = AutoCloseable { dewarperCloseCount.incrementAndGet() },
            uvdocPredictor = { null },
        )
        try {
            val exportLease = session.tryBeginExport()
            assertNotNull(exportLease)

            // Repeated onUiDisposed calls must not double-close detector or throw.
            session.onUiDisposed()
            session.onUiDisposed()
            session.onUiDisposed()
            assertTrue(session.awaitDetectorClosedForTest())
            assertEquals(1, detectorCloseCount.get())
            assertEquals(0, dewarperCloseCount.get())

            // Simulate an export failure whose finally block closes the lease (and callers double-close).
            runCatching {
                try {
                    throw IllegalStateException("Simulated PDF export failure")
                } finally {
                    exportLease!!.close()
                }
            }
            exportLease!!.close()
            exportLease.close()
            session.onUiDisposed()
            cache.clear()
            cache.endExport()

            assertTrue(session.awaitExportResourcesClosedForTest())
            assertTrue(cache.awaitClearForTest())
            assertEquals(1, detectorCloseCount.get())
            assertEquals(1, dewarperCloseCount.get())
            assertEquals(0, session.activeExportCountForTest())
            assertFalse("Session directory must not leak after failed export", cache.sessionDirForTest().exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun scannerPageCache_readYourWritesReturnsQueuedAndInFlightBitmapsSafelyWithoutDiskDecode() {
        val tempDir = Files.createTempDirectory("scanner_ryw_test").toFile()
        val inFlightEntered = CountDownLatch(1)
        val releaseCompressor = CountDownLatch(1)
        val cache = ScannerPageCache(
            cacheDir = tempDir,
            maxMemoryCacheKb = 32 * 1024,
            diskWriteCompressor = { bitmap, quality, out ->
                inFlightEntered.countDown()
                releaseCompressor.await(5, TimeUnit.SECONDS)
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            },
            isMainThreadCheck = { false },
        )
        try {
            val geomSource = createBitmap(120, 160).apply { eraseColor(Color.BLUE) }
            cache.saveGeometryIntermediate(
                pageId = "page-ryw",
                geomSig = 11,
                bitmap = geomSource,
                metadata = GeometryStageMetadata(dewarpStatus = DewarpStatus.APPLIED),
                keepInMemCache = false,
            )
            // Caller recycles its own source bitmap immediately, matching batch import behavior.
            geomSource.recycle()

            // Wait until the geometry write is actively in flight inside executeDiskWrite.
            assertTrue(
                "Geometry write should enter diskWriteCompressor",
                inFlightEntered.await(5, TimeUnit.SECONDS),
            )

            // Queue a processed write while diskWriterExecutor is blocked on the geometry write.
            val procSource = createBitmap(120, 160).apply { eraseColor(Color.GREEN) }
            cache.saveProcessed(
                pageId = "page-ryw",
                sig = 22,
                bitmap = procSource,
                keepInMemCache = false,
            )
            procSource.recycle()

            // Confirm neither target file exists on disk yet.
            assertFalse(File(cache.sessionDirForTest(), "geom_page-ryw_11.jpg").exists())
            assertFalse(File(cache.sessionDirForTest(), "proc_page-ryw_22.jpg").exists())

            // Read-your-writes must hit both the in-flight geometry write and queued processed write.
            val geomHit = cache.getGeometryIntermediateWithOwnership("page-ryw", 11)
            assertNotNull("getGeometryIntermediateWithOwnership must hit in-flight write", geomHit)
            assertFalse("Returned in-flight geometry bitmap must not be recycled", geomHit!!.first.isRecycled)
            assertEquals(DewarpStatus.APPLIED, geomHit.second.dewarpStatus)
            assertEquals(Color.BLUE, geomHit.first.getPixel(10, 10))

            val procHit = cache.getProcessed("page-ryw", 22)
            assertNotNull("getProcessed must hit queued pending write", procHit)
            assertFalse("Returned queued processed bitmap must not be recycled", procHit!!.isRecycled)
            assertEquals(Color.GREEN, procHit.getPixel(10, 10))

            // Allow background disk writes to finish; ownership transfer must prevent recycling.
            releaseCompressor.countDown()
            cache.awaitDiskWritesForTest()

            assertFalse(
                "In-flight geometry bitmap returned to reader must remain unrecycled after disk write finishes",
                geomHit.first.isRecycled,
            )
            assertFalse(
                "Queued processed bitmap returned to reader must remain unrecycled after disk write finishes",
                procHit.isRecycled,
            )
        } finally {
            releaseCompressor.countDown()
            cache.clear()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun scannerPageCache_compressionFailureDeletesTmpFileAndSkipsDiskIndexRegistration() {
        val tempDir = Files.createTempDirectory("scanner_compress_fail_test").toFile()
        val failFalseDir = File(tempDir, "fail_false").apply { mkdirs() }
        val zeroByteDir = File(tempDir, "zero_byte").apply { mkdirs() }
        val failFalseCache = ScannerPageCache(
            cacheDir = failFalseDir,
            maxMemoryCacheKb = 32 * 1024,
            diskWriteCompressor = { _, _, _ -> false },
            isMainThreadCheck = { false },
        )
        val zeroByteCache = ScannerPageCache(
            cacheDir = zeroByteDir,
            maxMemoryCacheKb = 32 * 1024,
            diskWriteCompressor = { _, _, _ -> true },
            isMainThreadCheck = { false },
        )
        val bmp = createBitmap(100, 100).apply { eraseColor(Color.RED) }
        try {
            // Case 1: Bitmap.compress() returns false
            failFalseCache.saveGeometryIntermediate(
                pageId = "fail-page",
                geomSig = 101,
                bitmap = bmp,
                metadata = GeometryStageMetadata(),
                keepInMemCache = false,
            )
            failFalseCache.saveProcessed(
                pageId = "fail-page",
                sig = 202,
                bitmap = bmp,
                keepInMemCache = false,
            )
            failFalseCache.awaitDiskWritesForTest()

            val remainingFilesFalse = failFalseCache.sessionDirForTest().listFiles().orEmpty()
            assertEquals(
                "No tmp or target files may remain after compress() returns false",
                emptyList<String>(),
                remainingFilesFalse.map { it.name },
            )
            assertEquals(0, failFalseCache.indexedGeomDiskCountForTest())
            assertEquals(0, failFalseCache.indexedProcDiskCountForTest("fail-page"))
            assertNull(failFalseCache.getGeometryIntermediateWithOwnership("fail-page", 101))
            assertNull(failFalseCache.getProcessed("fail-page", 202))

            // Case 2: Compressor returns true but writes 0 bytes
            zeroByteCache.saveGeometryIntermediate(
                pageId = "empty-page",
                geomSig = 303,
                bitmap = bmp,
                metadata = GeometryStageMetadata(),
                keepInMemCache = false,
            )
            zeroByteCache.saveProcessed(
                pageId = "empty-page",
                sig = 404,
                bitmap = bmp,
                keepInMemCache = false,
            )
            zeroByteCache.awaitDiskWritesForTest()

            val remainingFilesEmpty = zeroByteCache.sessionDirForTest().listFiles().orEmpty()
            assertEquals(
                "0-byte tmp files must be deleted and never promoted to target files",
                emptyList<String>(),
                remainingFilesEmpty.map { it.name },
            )
            assertEquals(0, zeroByteCache.indexedGeomDiskCountForTest())
            assertEquals(0, zeroByteCache.indexedProcDiskCountForTest("empty-page"))
            assertNull(zeroByteCache.getGeometryIntermediateWithOwnership("empty-page", 303))
            assertNull(zeroByteCache.getProcessed("empty-page", 404))
        } finally {
            bmp.recycle()
            failFalseCache.clear()
            zeroByteCache.clear()
            runCatching { tempDir.deleteRecursively() }
        }
    }

    @Test
    fun scannerPageCache_clearUnblocksProducerWaitingOnBackpressureCleanly() {
        val tempDir = Files.createTempDirectory("scanner_clear_backpressure_test").toFile()
        val inFlightEntered = CountDownLatch(1)
        val releaseCompressor = CountDownLatch(1)
        val sampleBmp = createBitmap(160, 160)
        val singleBmpBytes = sampleBmp.allocationByteCount.toLong()
        val cache = ScannerPageCache(
            cacheDir = tempDir,
            maxMemoryCacheKb = 32 * 1024,
            maxPendingDiskWriteBytes = singleBmpBytes * 2L,
            maxPendingDiskWriteEntries = 2,
            diskWriteCompressor = { bitmap, quality, out ->
                inFlightEntered.countDown()
                releaseCompressor.await(5, TimeUnit.SECONDS)
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            },
            isMainThreadCheck = { false },
        )
        try {
            val producerAboutToBlock = CountDownLatch(1)
            val producerFinished = CountDownLatch(1)
            val producerError = AtomicReference<Throwable?>(null)

            thread(name = "test-blocked-producer") {
                try {
                    val bmp1 = createBitmap(160, 160)
                    val bmp2 = createBitmap(160, 160)
                    val bmp3 = createBitmap(160, 160)
                    val bmp4 = createBitmap(160, 160)
                    try {
                        // Write 1 enters diskWriterExecutor and blocks in diskWriteCompressor.
                        cache.saveProcessed("p1", 1, bmp1, keepInMemCache = false)
                        assertTrue(inFlightEntered.await(5, TimeUnit.SECONDS))

                        // Writes 2 and 3 fill pendingWrites to maxPendingDiskWriteEntries (2).
                        cache.saveProcessed("p2", 2, bmp2, keepInMemCache = false)
                        cache.saveProcessed("p3", 3, bmp3, keepInMemCache = false)

                        // Write 4 must block on backpressure until space frees or clear() is called.
                        producerAboutToBlock.countDown()
                        cache.saveProcessed("p4", 4, bmp4, keepInMemCache = false)
                    } finally {
                        bmp1.recycle()
                        bmp2.recycle()
                        bmp3.recycle()
                        bmp4.recycle()
                    }
                } catch (t: Throwable) {
                    producerError.set(t)
                } finally {
                    producerFinished.countDown()
                }
            }

            assertTrue(producerAboutToBlock.await(5, TimeUnit.SECONDS))
            assertFalse(
                "Producer should be blocked waiting on queue backpressure before clear()",
                producerFinished.await(100, TimeUnit.MILLISECONDS),
            )

            // clear() must immediately unblock the waiting producer even while the in-flight
            // write is still blocked; then release the in-flight write so performClear() finishes.
            cache.clear()

            assertTrue(
                "clear() must unblock waiting producer cleanly",
                producerFinished.await(5, TimeUnit.SECONDS),
            )
            releaseCompressor.countDown()
            assertNull("Waiting producer must not throw when unblocked by clear()", producerError.get())
            assertTrue("Async clear() must complete cleanly", cache.awaitClearForTest())
            assertEquals(0, cache.pendingWriteCountForTest())
            assertFalse("sessionDir must be deleted after clear()", cache.sessionDirForTest().exists())
        } finally {
            releaseCompressor.countDown()
            sampleBmp.recycle()
            cache.clear()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun scannerPageCache_neverBlocksMainThreadWhenQueueIsFull() {
        val tempDir = Files.createTempDirectory("scanner_main_thread_nonblocking_test").toFile()
        val inFlightEntered = CountDownLatch(1)
        val releaseCompressor = CountDownLatch(1)
        val sampleBmp = createBitmap(160, 160)
        val singleBmpBytes = sampleBmp.allocationByteCount.toLong()
        val cache = ScannerPageCache(
            cacheDir = tempDir,
            maxMemoryCacheKb = 32 * 1024,
            maxPendingDiskWriteBytes = singleBmpBytes * 2L,
            maxPendingDiskWriteEntries = 2,
            diskWriteCompressor = { bitmap, quality, out ->
                inFlightEntered.countDown()
                releaseCompressor.await(5, TimeUnit.SECONDS)
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            },
            isMainThreadCheck = { true },
        )
        try {
            val bmp = createBitmap(160, 160)
            try {
                cache.saveProcessed("m1", 1, bmp, keepInMemCache = false)
                assertTrue(inFlightEntered.await(5, TimeUnit.SECONDS))

                // Enqueue well past the queue cap on the main thread — must return immediately
                // without waiting on backpressure while keeping pendingWrites strictly bounded.
                for (i in 2..10) {
                    cache.saveProcessed("m$i", i, bmp, keepInMemCache = false)
                }
                assertTrue(
                    "Main-thread enqueues must respect maxPendingDiskWriteEntries",
                    cache.pendingWriteCountForTest() <= 2,
                )
                assertTrue(
                    "Main-thread enqueues must respect maxPendingDiskWriteBytes",
                    cache.peakPendingWriteBytesForTest() <= singleBmpBytes * 2L,
                )
            } finally {
                bmp.recycle()
            }
        } finally {
            releaseCompressor.countDown()
            sampleBmp.recycle()
            cache.clear()
            cache.awaitClearForTest()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun scannerSessionResources_onUiDisposedIsNonBlockingOnMainThreadDuringActiveMlInference() {
        val mainThread = Thread.currentThread()
        assertSame("Robolectric test must execute on Android main thread", Looper.getMainLooper().thread, mainThread)

        val tempDir = Files.createTempDirectory("scanner_nonblocking_dispose_test").toFile()
        val cache = ScannerPageCache(tempDir)
        val detectorEnteredClose = CountDownLatch(1)
        val dewarperEnteredClose = CountDownLatch(1)
        val releaseMlLocks = CountDownLatch(1)
        val detectorCloseThread = AtomicReference<Thread?>()
        val dewarperCloseThread = AtomicReference<Thread?>()

        val session = ScannerSessionResources(
            pageCache = cache,
            detectorResource = AutoCloseable {
                detectorCloseThread.set(Thread.currentThread())
                detectorEnteredClose.countDown()
                releaseMlLocks.await(5L, TimeUnit.SECONDS)
            },
            dewarperResource = AutoCloseable {
                dewarperCloseThread.set(Thread.currentThread())
                dewarperEnteredClose.countDown()
                releaseMlLocks.await(5L, TimeUnit.SECONDS)
            },
            uvdocPredictor = { null },
        )
        try {
            // If onUiDisposed() ran close() synchronously on the main thread, this call would deadlock/block for 5s.
            session.onUiDisposed()

            assertTrue("Detector close must start on a background thread", detectorEnteredClose.await(2L, TimeUnit.SECONDS))
            assertTrue("Dewarper close must start on a background thread", dewarperEnteredClose.await(2L, TimeUnit.SECONDS))
            assertNotSame("Detector close must not run on main thread", mainThread, detectorCloseThread.get())
            assertNotSame("Dewarper close must not run on main thread", mainThread, dewarperCloseThread.get())

            releaseMlLocks.countDown()
            assertTrue(session.awaitDetectorClosedForTest())
            assertTrue(session.awaitExportResourcesClosedForTest())
            assertFalse(cache.sessionDirForTest().exists())
        } finally {
            releaseMlLocks.countDown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun scannerPageCache_clearFromMainThreadOffloadsAwaitTerminationAndDeletionToBackgroundThread() {
        val mainThread = Thread.currentThread()
        assertSame("Robolectric test must execute on Android main thread", Looper.getMainLooper().thread, mainThread)

        val tempDir = Files.createTempDirectory("scanner_main_thread_cache_clear").toFile()
        val cleanupStarted = CountDownLatch(1)
        val allowCleanupToFinish = CountDownLatch(1)
        val cleanupThread = AtomicReference<Thread?>()
        val testExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "test-scanner-cleanup").apply { isDaemon = true }
        }
        val cache = ScannerPageCache(
            cacheDir = tempDir,
            cleanupExecutor = { task ->
                testExecutor.execute {
                    cleanupThread.set(Thread.currentThread())
                    cleanupStarted.countDown()
                    allowCleanupToFinish.await(5L, TimeUnit.SECONDS)
                    task.run()
                }
            },
        )
        val bmp = createBitmap(120, 160)
        try {
            for (sig in 1..10) {
                cache.saveProcessed("p1", sig, bmp)
            }

            // clear() on the main thread must return immediately without awaiting disk writer or deleting sessionDir.
            cache.clear()
            assertTrue("Cleanup task should be dispatched to background thread", cleanupStarted.await(2L, TimeUnit.SECONDS))
            assertNotSame("Cache cleanup must not run on the main thread", mainThread, cleanupThread.get())
            assertTrue(
                "sessionDir deletion should be deferred to the background cleanup task",
                cache.sessionDirForTest().exists(),
            )

            allowCleanupToFinish.countDown()
            assertTrue("Background cache clear should complete cleanly", cache.awaitClearForTest())
            assertFalse("sessionDir must be deleted once background cleanup completes", cache.sessionDirForTest().exists())
        } finally {
            allowCleanupToFinish.countDown()
            testExecutor.shutdownNow()
            bmp.recycle()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun enqueueRawJpegBytes_providesReadYourWritesBeforeDiskFlushAndPreservesOrientationAndCrop() {
        val tempDir = Files.createTempDirectory("scanner_async_raw_ryw").toFile()
        val writeStarted = CountDownLatch(1)
        val allowWriteToFinish = CountDownLatch(1)
        val cache = ScannerPageCache(
            cacheDir = tempDir,
            rawJpegWriter = { file, bytes ->
                writeStarted.countDown()
                allowWriteToFinish.await(5L, TimeUnit.SECONDS)
                FileOutputStream(file).use { out -> out.write(bytes) }
            },
            isMainThreadCheck = { false },
        )
        val placeholder = createBitmap(32, 32)
        try {
            val jpegFile = writeSyntheticExifJpeg(
                dir = tempDir,
                name = "source_200x120.jpg",
                width = 200,
                height = 120,
                orientation = ExifInterface.ORIENTATION_UNDEFINED,
            )
            val rawBytes = jpegFile.readBytes()
            val cropRect = Rect(20, 0, 180, 120) // 160x120 -> rotate 90 -> 120x160 upright
            val rawKey = "async-raw-1"

            assertTrue(
                "enqueueRawJpegBytes must accept raw JPEG bytes asynchronously",
                cache.enqueueRawJpegBytes(
                    rawKey = rawKey,
                    bytes = rawBytes,
                    fallbackRotationDegrees = 90,
                    cropRect = cropRect,
                    srcWidth = 200,
                    srcHeight = 120,
                ),
            )
            assertTrue("Background raw writer should start promptly", writeStarted.await(2L, TimeUnit.SECONDS))
            assertFalse(
                "Raw file must not be published on disk while write is paused",
                cache.rawFileForKey(rawKey).exists(),
            )

            val item = ScannedPageItem(
                id = "p-async",
                rawBitmap = placeholder,
                thumbnailBitmap = placeholder,
                rawCacheKey = rawKey,
            )

            // Read-your-writes: decodeRawForExport must read queued/in-flight bytes before disk flush
            val (exportBmp, recycleExport) = cache.decodeRawForExport(item, maxLongEdge = 2800)
            assertTrue("Export bitmap from queued raw bytes must be recyclable", recycleExport)
            assertEquals(120, exportBmp.width)
            assertEquals(160, exportBmp.height)
            exportBmp.recycle()

            // Read-your-writes: getRaw must also work before disk flush
            val studioBmp = cache.getRaw(item, maxLongEdge = 1600, insertIntoMemCache = false)
            assertEquals(120, studioBmp.width)
            assertEquals(160, studioBmp.height)
            studioBmp.recycle()

            allowWriteToFinish.countDown()
            cache.awaitDiskWritesForTest(5_000L)
            assertTrue("Raw file must exist on disk after flush", cache.rawFileForKey(rawKey).exists())
            assertEquals(rawBytes.size.toLong(), cache.rawFileForKey(rawKey).length())
            assertEquals(0, cache.pendingRawWriteCountForTest())
        } finally {
            allowWriteToFinish.countDown()
            placeholder.recycle()
            cache.clear()
            cache.awaitClearForTest()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun enqueueRawJpegBytes_appliesBoundedBackpressureOffMainThreadAndNeverBlocksMainThread() {
        val tempDir = Files.createTempDirectory("scanner_async_raw_backpressure").toFile()
        val firstWriteStarted = CountDownLatch(1)
        val releaseWrites = CountDownLatch(1)
        val payloadBytes = ByteArray(1024) { (it % 251).toByte() }
        val onMainThreadFlag = AtomicBoolean(false)
        val cache = ScannerPageCache(
            cacheDir = tempDir,
            maxPendingDiskWriteBytes = 2048L,
            maxPendingDiskWriteEntries = 2,
            rawJpegWriter = { file, bytes ->
                firstWriteStarted.countDown()
                releaseWrites.await(5L, TimeUnit.SECONDS)
                FileOutputStream(file).use { out -> out.write(bytes) }
            },
            isMainThreadCheck = { onMainThreadFlag.get() },
        )
        try {
            // Item 1 moves to inFlight; items 2 and 3 fill the 2-entry / 2048-byte pending queue.
            assertTrue(cache.enqueueRawJpegBytes("r1", payloadBytes))
            assertTrue(firstWriteStarted.await(2L, TimeUnit.SECONDS))
            assertTrue(cache.enqueueRawJpegBytes("r2", payloadBytes))
            assertTrue(cache.enqueueRawJpegBytes("r3", payloadBytes))

            // Main thread must NEVER block when queue is full (returns false immediately).
            onMainThreadFlag.set(true)
            assertFalse(
                "enqueueRawJpegBytes must not block on main thread when queue is full",
                cache.enqueueRawJpegBytes("r_main", payloadBytes),
            )
            onMainThreadFlag.set(false)

            // Background worker must apply backpressure until space frees up.
            val fourthCompleted = CountDownLatch(1)
            val fourthResult = AtomicBoolean(false)
            val worker = thread(isDaemon = true) {
                fourthResult.set(cache.enqueueRawJpegBytes("r4", payloadBytes))
                fourthCompleted.countDown()
            }
            assertFalse(
                "4th enqueue must block under backpressure while queue is full",
                fourthCompleted.await(150L, TimeUnit.MILLISECONDS),
            )

            releaseWrites.countDown()
            assertTrue("4th enqueue must unblock once writes drain", fourthCompleted.await(3L, TimeUnit.SECONDS))
            worker.join(2_000L)
            assertTrue("4th enqueue must succeed after backpressure clears", fourthResult.get())
            cache.awaitDiskWritesForTest(5_000L)
            assertEquals(0, cache.pendingRawWriteCountForTest())
            assertTrue(
                "Peak queued raw bytes must stay within budget (${cache.peakPendingRawWriteBytesForTest()} <= 2048)",
                cache.peakPendingRawWriteBytesForTest() <= 2048L,
            )
            for (k in listOf("r1", "r2", "r3", "r4")) {
                assertTrue("Expected raw file $k on disk", cache.rawFileForKey(k).exists())
            }
        } finally {
            releaseWrites.countDown()
            cache.clear()
            cache.awaitClearForTest()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun singlePassPreviewDecode_caches1600PxAndDerives480PxThumbWithoutSecondDiskDecode() {
        val tempDir = Files.createTempDirectory("scanner_single_pass_preview").toFile()
        val cache = ScannerPageCache(tempDir, maxMemoryCacheKb = 48 * 1024)
        try {
            val jpegFile = writeSyntheticExifJpeg(
                dir = tempDir,
                name = "capture_2400x1800.jpg",
                width = 2400,
                height = 1800,
                orientation = ExifInterface.ORIENTATION_NORMAL,
            )
            val bytes = jpegFile.readBytes()
            val rawKey = "single-pass-1"

            // Decode once at 1600px, cache under preview tier, and derive 480px fly-card thumbnail in memory.
            val preview1600 = decodeUprightBitmapFromBytes(
                bytes = bytes,
                maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
            )
            assertNotNull(preview1600)
            val cachedPreview = cache.cacheRawPreview(rawKey, preview1600!!, SCANNER_PREVIEW_RAW_MAX_LONG_EDGE)
            assertSame("1600px preview should be cached in place without extra copy", preview1600, cachedPreview)
            assertEquals(1600, max(cachedPreview.width, cachedPreview.height))

            val flyThumb = createScaledThumbnail(cachedPreview, 480)
            try {
                assertEquals(480, max(flyThumb.width, flyThumb.height))
                assertNotSame(cachedPreview, flyThumb)

                // Even without any raw file on disk, getRaw hits the cached 1600px preview directly.
                val pendingItem = ScannedPageItem(
                    id = "p-single",
                    rawBitmap = flyThumb,
                    thumbnailBitmap = flyThumb,
                    rawCacheKey = rawKey,
                )
                assertFalse(cache.rawFileForKey(rawKey).exists())
                assertSame(
                    "Ingestion/Studio must reuse the cached 1600px preview without disk decode",
                    cachedPreview,
                    cache.getRaw(pendingItem, maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE),
                )
            } finally {
                flyThumb.recycle()
            }
        } finally {
            cache.clear()
            cache.awaitClearForTest()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun getRawWithInsertIntoMemCacheFalse_doesNotInsertOnMissAndPreservesActive1600PxPreview() {
        val tempDir = Files.createTempDirectory("scanner_getraw_no_pollute").toFile()
        // Budget fits ~2 1600x1200 ARGB bitmaps (~15 MB), so inserting 4 misses would evict page 0.
        val cache = ScannerPageCache(tempDir, maxMemoryCacheKb = 16 * 1024)
        val thumb = createBitmap(64, 64)
        try {
            val activePreview = createBitmap(1600, 1200)
            cache.cacheRawPreview("page-0", activePreview, SCANNER_PREVIEW_RAW_MAX_LONG_EDGE)
            assertSame(activePreview, cache.getRawPreviewMemOnly("page-0"))

            val sampleJpeg = writeSyntheticExifJpeg(
                dir = tempDir,
                name = "batch_raw.jpg",
                width = 1600,
                height = 1200,
                orientation = ExifInterface.ORIENTATION_NORMAL,
            ).readBytes()

            for (i in 1..4) {
                val key = "page-$i"
                assertTrue(cache.enqueueRawJpegBytes(key, sampleJpeg))
                cache.awaitDiskWritesForTest()
                val item = ScannedPageItem(id = key, rawBitmap = thumb, rawCacheKey = key)
                val (decoded, shouldRecycle) = cache.getRawWithOwnership(
                    item = item,
                    maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                    insertIntoMemCache = false,
                )
                assertTrue("Non-cached miss must be marked recyclable", shouldRecycle)
                assertEquals(1600, decoded.width)
                assertEquals(1200, decoded.height)
                assertNull(
                    "getRaw(insertIntoMemCache=false) must not insert $key into memCache",
                    cache.getRawPreviewMemOnly(key),
                )
                decoded.recycle()
            }

            assertSame(
                "Active page-0 1600px preview must remain resident in memCache",
                activePreview,
                cache.getRawPreviewMemOnly("page-0"),
            )
        } finally {
            thumb.recycle()
            cache.clear()
            cache.awaitClearForTest()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun batchFilterEditWithKeepInMemCacheFalse_reuses1600PxStageCacheAndPreservesCurrentPreview() {
        val tempDir = Files.createTempDirectory("scanner_batch_stage_reuse").toFile()
        // Tight memCache (~12 MB) so current page 1600x1200 preview (~7.3 MB) would be evicted
        // if batch pages inserted their 1600px bitmaps into memCache.
        val cache = ScannerPageCache(
            cacheDir = tempDir,
            maxGeometryDiskEntries = 8,
            maxMemoryCacheKb = 12 * 1024,
            isMainThreadCheck = { false },
        )
        val thumb = createBitmap(64, 64)
        try {
            val activePreview = createBitmap(1600, 1200)
            cache.cacheRawPreview("current-page", activePreview, SCANNER_PREVIEW_RAW_MAX_LONG_EDGE)

            // Seed 3 batch pages with 1600px geometry intermediates on disk only (keepInMemCache = false).
            val batchPages = (1..3).map { idx ->
                val pageId = "batch-$idx"
                val baseItem = ScannedPageItem(
                    id = pageId,
                    rawBitmap = thumb,
                    thumbnailBitmap = thumb,
                    rawCacheKey = pageId,
                    filter = ScanFilterPreset.ENHANCED_COLOR,
                    cleanPage = false,
                    flattenPage = false,
                    removeFingers = false,
                )
                val geomBmp = createBitmap(1600, 1200)
                Canvas(geomBmp).drawColor(Color.WHITE)
                cache.saveGeometryIntermediate(
                    pageId = pageId,
                    geomSig = baseItem.geometrySignature(),
                    bitmap = geomBmp,
                    metadata = GeometryStageMetadata(),
                    keepInMemCache = false,
                    maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                )
                geomBmp.recycle()
                baseItem
            }
            cache.awaitDiskWritesForTest()

            // Apply a filter-only change across all batch pages with keepInMemCache = false & cacheStageResults = true.
            val rawDecodeCount = AtomicInteger(0)
            for (page in batchPages) {
                val edited = page.copy(filter = ScanFilterPreset.GRAYSCALE)
                val (updated, processedBmp) = processPageWithStageCache(
                    pageCache = cache,
                    item = edited,
                    rawBitmapProvider = {
                        rawDecodeCount.incrementAndGet()
                        thumb
                    },
                    maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                    keepInMemCache = false,
                    cacheStageResults = true,
                )
                try {
                    assertEquals(edited.processingSignature(), updated.processedSignature)
                    assertEquals(1600, max(processedBmp.width, processedBmp.height))
                } finally {
                    if (!processedBmp.isRecycled && processedBmp !== updated.thumbnailBitmap) {
                        processedBmp.recycle()
                    }
                    updated.thumbnailBitmap?.takeIf { !it.isRecycled && it !== thumb }?.recycle()
                }
            }
            cache.awaitDiskWritesForTest()

            assertEquals(
                "Filter-only batch edit must reuse 1600px geometry stage cache without decoding raw",
                0,
                rawDecodeCount.get(),
            )
            assertSame(
                "Current page 1600px preview must remain in memCache after batch edit",
                activePreview,
                cache.getRawPreviewMemOnly("current-page"),
            )

            // Navigating to each batch-edited page must find a valid 1600px processed entry in pageCache.
            for (page in batchPages) {
                val edited = page.copy(filter = ScanFilterPreset.GRAYSCALE)
                val loaded = cache.getProcessed(
                    pageId = edited.id,
                    sig = edited.processingSignature(),
                    maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                )
                assertNotNull("Expected cached 1600px processed bitmap for ${edited.id}", loaded)
                assertEquals(1600, max(loaded!!.width, loaded.height))
            }
        } finally {
            thumb.recycle()
            cache.clear()
            cache.awaitClearForTest()
            tempDir.deleteRecursively()
        }
    }
}
