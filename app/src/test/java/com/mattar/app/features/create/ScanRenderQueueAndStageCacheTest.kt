package com.mattar.app.features.create

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.FingerRemovalReport
import com.mattar.app.features.create.scanner.NativeScannerBridge
import com.mattar.app.features.create.scanner.NormalizedPoint
import com.mattar.app.features.create.scanner.ScanRenderQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanRenderQueueAndStageCacheTest {
    private fun buildSyntheticPage(w: Int = 240, h: Int = 320): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val inside = x in (w / 10)..(w * 9 / 10) && y in (h / 12)..(h * 11 / 12)
                val color = if (!inside) {
                    Color.rgb(34, 38, 44)
                } else {
                    val shade = (x * 48) / w
                    val r = (192 + shade).coerceAtMost(255)
                    val g = (188 + shade).coerceAtMost(255)
                    val b = (176 + shade).coerceAtMost(255)
                    if (y in (h / 4)..(h * 3 / 4) && y % 20 < 3 && x in (w / 6)..(w * 5 / 6)) {
                        Color.rgb(26, 30, 36)
                    } else if (x in (w / 5)..(w * 2 / 5) && y in (h * 3 / 4)..(h * 5 / 6)) {
                        Color.rgb(30, 128, 86)
                    } else {
                        Color.rgb(r, g, b)
                    }
                }
                pixels[y * w + x] = color
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }

    @Test
    fun geometrySignatureSeparatesGeometryFromToneAndFilterParameters() {
        val raw = buildSyntheticPage(120, 160)
        try {
            val base = ScannedPageItem(
                id = "sig-page",
                rawBitmap = raw,
                quad = DocumentQuad.DEFAULT_INSET,
                rotationDeg = 0,
                filter = ScanFilterPreset.ENHANCED_COLOR,
                cleanPage = true,
                cleanStrength = 0.72f,
                flattenPage = false,
                flattenStrength = 0.65f,
                removeFingers = true,
            )

            // Changing filter, cleanPage, or cleanStrength must preserve geometrySignature
            // while changing processingSignature.
            val filterChanged = base.copy(filter = ScanFilterPreset.BW_DOCUMENT)
            assertEquals(base.geometrySignature(), filterChanged.geometrySignature())
            assertNotEquals(base.processingSignature(), filterChanged.processingSignature())

            val cleanToggleChanged = base.copy(cleanPage = false)
            assertEquals(base.geometrySignature(), cleanToggleChanged.geometrySignature())
            assertNotEquals(base.processingSignature(), cleanToggleChanged.processingSignature())

            val cleanStrengthChanged = base.copy(cleanStrength = 0.35f)
            assertEquals(base.geometrySignature(), cleanStrengthChanged.geometrySignature())
            assertNotEquals(base.processingSignature(), cleanStrengthChanged.processingSignature())

            // Changing quad, rotationDeg, flattenPage, flattenStrength, or removeFingers
            // must change BOTH geometrySignature and processingSignature.
            val quadChanged = base.copy(
                quad = DocumentQuad(
                    topLeft = NormalizedPoint(0.10f, 0.10f),
                    topRight = NormalizedPoint(0.90f, 0.10f),
                    bottomRight = NormalizedPoint(0.90f, 0.90f),
                    bottomLeft = NormalizedPoint(0.10f, 0.90f),
                ),
            )
            assertNotEquals(base.geometrySignature(), quadChanged.geometrySignature())
            assertNotEquals(base.processingSignature(), quadChanged.processingSignature())

            val rotChanged = base.copy(rotationDeg = 90)
            assertNotEquals(base.geometrySignature(), rotChanged.geometrySignature())
            assertNotEquals(base.processingSignature(), rotChanged.processingSignature())

            val flattenToggleChanged = base.copy(flattenPage = true)
            assertNotEquals(base.geometrySignature(), flattenToggleChanged.geometrySignature())
            assertNotEquals(base.processingSignature(), flattenToggleChanged.processingSignature())

            val flattenStrengthChanged = base.copy(flattenStrength = 0.90f)
            assertNotEquals(base.geometrySignature(), flattenStrengthChanged.geometrySignature())
            assertNotEquals(base.processingSignature(), flattenStrengthChanged.processingSignature())

            val fingersChanged = base.copy(removeFingers = false)
            assertNotEquals(base.geometrySignature(), fingersChanged.geometrySignature())
            assertNotEquals(base.processingSignature(), fingersChanged.processingSignature())
        } finally {
            raw.recycle()
        }
    }

    @Test
    fun studioRenderQueueSerializesExecutionAndDropsIntermediateTicks() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val executedRequests = Collections.synchronizedList(mutableListOf<Int>())
        val deliveredResults = Collections.synchronizedList(mutableListOf<Int>())
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val finalDelivered = CountDownLatch(1)

        val queue = ScanRenderQueue<Int, Int>(
            scope = scope,
            workerDispatcher = Dispatchers.Default,
            debounceMs = 15L,
            render = { req ->
                val cur = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur, ::maxOf)
                executedRequests.add(req)
                try {
                    if (req == 1) {
                        firstStarted.countDown()
                        releaseFirst.await(3, TimeUnit.SECONDS)
                    } else {
                        Thread.yield()
                    }
                    req * 10
                } finally {
                    inFlight.decrementAndGet()
                }
            },
            onResult = { req, res, _ ->
                deliveredResults.add(res)
                if (req == 30) {
                    finalDelivered.countDown()
                }
            },
        )

        try {
            // Kick off render #1 without debounce so it starts immediately and blocks.
            queue.submit(1, debounce = false)
            assertTrue("First render should start promptly", firstStarted.await(3, TimeUnit.SECONDS))

            // Rapidly submit ticks 2..30 while render #1 is in flight.
            for (tick in 2..30) {
                queue.submit(tick, debounce = true)
            }

            // Release render #1; only the latest pending tick (30) should execute next.
            releaseFirst.countDown()
            assertTrue("Final tick 30 should be delivered", finalDelivered.await(3, TimeUnit.SECONDS))

            assertEquals("At most one render must execute concurrently", 1, maxConcurrent.get())
            assertEquals("Expected only initial (1) and final (30) ticks to execute", listOf(1, 30), executedRequests)
            assertEquals(listOf(10, 300), deliveredResults)
        } finally {
            queue.close()
            scope.cancel()
        }
    }

    @Test
    fun toneAndFilterEditsHitGeometryCacheWithoutRawDecodeAndMatchFullPipeline() {
        val tempDir: File = Files.createTempDirectory("stage_cache_match").toFile()
        val cache = ScannerPageCache(tempDir)
        val raw = buildSyntheticPage(240, 320)
        try {
            val baseItem = ScannedPageItem(
                id = "page-stage-1",
                rawBitmap = raw,
                quad = DocumentQuad.DEFAULT_INSET,
                rotationDeg = 0,
                filter = ScanFilterPreset.ENHANCED_COLOR,
                cleanPage = true,
                cleanStrength = 0.65f,
                flattenPage = false,
                flattenStrength = 0.50f,
                removeFingers = true,
            )

            // 1. Initial cold render: geometry cache miss -> decodes raw once, runs processPage once + fused applyToneAndFilter once.
            var rawDecodeCount = 0
            NativeScannerBridge.nativeProcessPageCallCountForTest = 0
            NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest = 0

            val (firstItem, firstBmp) = processPageWithStageCache(
                pageCache = cache,
                item = baseItem,
                rawBitmapProvider = {
                    rawDecodeCount += 1
                    raw
                },
                maxLongEdge = 320,
            )
            assertEquals(1, rawDecodeCount)
            assertEquals(1, NativeScannerBridge.nativeProcessPageCallCountForTest)
            // Cold default render fuses cleaning + non-ORIGINAL filtering into one applyToneAndFilter call (2 UniFFI calls total).
            assertEquals(1, NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest)
            assertNull(
                "Cold render fuses clean+filter without eagerly populating post-clean cache",
                cache.getCleanedIntermediate(baseItem.id, baseItem.cleanSignature(), maxLongEdge = 320),
            )

            // Verify pixel-for-pixel identity against full single-call pipeline.
            val processCallsBefore = NativeScannerBridge.nativeProcessPageCallCountForTest
            val fullReference = NativeScannerBridge.processPage(
                rawBitmap = raw,
                quad = baseItem.effectiveQuad(),
                rotationDeg = baseItem.rotationDeg,
                filter = baseItem.filter,
                cleanPage = baseItem.cleanPage,
                cleanStrength = baseItem.cleanStrength,
                flattenPage = baseItem.flattenPage,
                flattenStrength = baseItem.flattenStrength,
                removeFingers = baseItem.removeFingers,
                maxOutputLongEdge = 320,
            )
            assertTrue(
                "Expected native Rust execution",
                NativeScannerBridge.nativeProcessPageCallCountForTest > processCallsBefore,
            )
            assertEquals(fullReference.bitmap.width, firstBmp.width)
            assertEquals(fullReference.bitmap.height, firstBmp.height)
            val stagedPixels = IntArray(firstBmp.width * firstBmp.height)
            val fullPixels = IntArray(fullReference.bitmap.width * fullReference.bitmap.height)
            firstBmp.getPixels(stagedPixels, 0, firstBmp.width, 0, 0, firstBmp.width, firstBmp.height)
            fullReference.bitmap.getPixels(fullPixels, 0, fullReference.bitmap.width, 0, 0, fullReference.bitmap.width, fullReference.bitmap.height)
            assertArrayEquals("Two-stage Studio output must match full-pipeline output", fullPixels, stagedPixels)

            // 2. Tone & filter edits with unchanged geometry MUST hit geometry cache:
            //    0 raw decodes, 0 scannerProcessPage calls, +1 scannerApplyToneAndFilter per edit.
            rawDecodeCount = 0
            NativeScannerBridge.nativeProcessPageCallCountForTest = 0
            NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest = 0

            val bwItem = firstItem.copy(filter = ScanFilterPreset.BW_DOCUMENT, cleanStrength = 0.85f)
            val (_, bwBmp) = processPageWithStageCache(
                pageCache = cache,
                item = bwItem,
                rawBitmapProvider = {
                    rawDecodeCount += 1
                    raw
                },
                maxLongEdge = 320,
            )
            assertEquals("Geometry cache hit must not decode raw pixels", 0, rawDecodeCount)
            assertEquals("Geometry cache hit must not call scannerProcessPage", 0, NativeScannerBridge.nativeProcessPageCallCountForTest)
            // cleanStrength changed (0.65 -> 0.85), so post-clean cache misses and caches new clean stage + applies BW_DOCUMENT.
            assertEquals("Tone/filter edit with new cleanStrength caches clean stage then applies filter", 2, NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest)

            val fullBwRef = NativeScannerBridge.processPage(
                rawBitmap = raw,
                quad = bwItem.effectiveQuad(),
                rotationDeg = bwItem.rotationDeg,
                filter = bwItem.filter,
                cleanPage = bwItem.cleanPage,
                cleanStrength = bwItem.cleanStrength,
                flattenPage = bwItem.flattenPage,
                flattenStrength = bwItem.flattenStrength,
                removeFingers = bwItem.removeFingers,
                maxOutputLongEdge = 320,
            )
            val bwStagedPx = IntArray(bwBmp.width * bwBmp.height)
            val bwFullPx = IntArray(fullBwRef.bitmap.width * fullBwRef.bitmap.height)
            bwBmp.getPixels(bwStagedPx, 0, bwBmp.width, 0, 0, bwBmp.width, bwBmp.height)
            fullBwRef.bitmap.getPixels(bwFullPx, 0, fullBwRef.bitmap.width, 0, 0, fullBwRef.bitmap.width, fullBwRef.bitmap.height)
            assertArrayEquals("Cached-geometry B&W edit must match full-pipeline output", bwFullPx, bwStagedPx)

            // 3. Geometry edit (rotationDeg changed) MUST invalidate old geometry intermediate
            //    and regenerate both intermediate and final processed bitmap.
            cache.awaitDiskWritesForTest()
            val oldGeomName = "geom_${baseItem.id}_320_${baseItem.geometrySignature()}.jpg"
            assertTrue(File(cache.sessionDirForTest(), oldGeomName).exists())

            rawDecodeCount = 0
            NativeScannerBridge.nativeProcessPageCallCountForTest = 0
            NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest = 0

            val rotatedItem = bwItem.copy(rotationDeg = 90)
            processPageWithStageCache(
                pageCache = cache,
                item = rotatedItem,
                rawBitmapProvider = {
                    rawDecodeCount += 1
                    raw
                },
                maxLongEdge = 320,
            )
            cache.awaitDiskWritesForTest()
            assertEquals(1, rawDecodeCount)
            assertEquals(1, NativeScannerBridge.nativeProcessPageCallCountForTest)
            assertEquals(1, NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest)
            assertFalse("Stale geometry intermediate should be deleted", File(cache.sessionDirForTest(), oldGeomName).exists())
            val newGeomName = "geom_${rotatedItem.id}_320_${rotatedItem.geometrySignature()}.jpg"
            assertTrue("New geometry intermediate should exist", File(cache.sessionDirForTest(), newGeomName).exists())
        } finally {
            cache.clear()
            cache.awaitClearForTest()
            raw.recycle()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun fiftySliderEditsPruneSupersededProcessedFilesAndEnforceGeometryLruAndExportGuard() {
        val tempDir: File = Files.createTempDirectory("lru_pruning_test").toFile()
        val cache = ScannerPageCache(tempDir, maxGeometryDiskEntries = 2)
        val bmp = buildSyntheticPage(80, 100)
        try {
            val sessionDir = cache.sessionDirForTest()

            // Simulate 50 rapid slider/filter edits on page-1
            for (sig in 1..50) {
                cache.saveProcessed("page-1", sig, bmp)
            }
            // Immediate memory visibility before background disk flush completes
            assertNotNull(cache.getProcessedMemOnly("page-1", 50))
            cache.awaitDiskWritesForTest()

            val procFilesAfter50 = sessionDir.listFiles { _, name -> name.startsWith("proc_page-1_") && name.endsWith(".jpg") }
                ?.map { it.name }
                .orEmpty()
            assertEquals("Only the active processed file should remain after 50 edits", listOf("proc_page-1_1600_50.jpg"), procFilesAfter50)
            assertNotNull(cache.getProcessed("page-1", 50))

            // Multi-page geometry intermediates must be capped by maxGeometryDiskEntries (2),
            // while preserving every page's active proc_<pageId>_<sig>.jpg file.
            cache.saveProcessed("page-2", 1, bmp)
            cache.saveProcessed("page-3", 1, bmp)
            cache.saveGeometryIntermediate("page-1", 101, bmp, GeometryStageMetadata())
            cache.saveGeometryIntermediate("page-2", 201, bmp, GeometryStageMetadata())
            cache.saveGeometryIntermediate("page-3", 301, bmp, GeometryStageMetadata())
            cache.awaitDiskWritesForTest()

            val geomFiles = sessionDir.listFiles { _, name -> name.startsWith("geom_") && name.endsWith(".jpg") }
                ?.map { it.name }
                ?.sorted()
                .orEmpty()
            assertEquals(2, geomFiles.size)
            assertEquals(listOf("geom_page-2_1600_201.jpg", "geom_page-3_1600_301.jpg"), geomFiles)

            // Active processed files for all 3 pages must still exist.
            assertTrue(File(sessionDir, "proc_page-1_1600_50.jpg").exists())
            assertTrue(File(sessionDir, "proc_page-2_1600_1.jpg").exists())
            assertTrue(File(sessionDir, "proc_page-3_1600_1.jpg").exists())

            // Export guard: while activeExports > 0, no proc_<pageId>_<sig>.jpg may be deleted.
            cache.beginExport()
            cache.saveProcessed("page-1", 51, bmp)
            cache.awaitDiskWritesForTest()
            cache.saveProcessed("page-1", 52, bmp)
            cache.awaitDiskWritesForTest()
            val procDuringExport = sessionDir.listFiles { _, name -> name.startsWith("proc_page-1_") && name.endsWith(".jpg") }
                ?.map { it.name }
                ?.sorted()
                .orEmpty()
            assertEquals(
                "Superseded processed files must not be deleted while export is active",
                listOf("proc_page-1_1600_50.jpg", "proc_page-1_1600_51.jpg", "proc_page-1_1600_52.jpg"),
                procDuringExport,
            )

            // Ending export flushes deferred pruning so only the active file remains.
            cache.endExport()
            cache.awaitDiskWritesForTest()
            val procAfterExport = sessionDir.listFiles { _, name -> name.startsWith("proc_page-1_") && name.endsWith(".jpg") }
                ?.map { it.name }
                .orEmpty()
            assertEquals(listOf("proc_page-1_1600_52.jpg"), procAfterExport)
        } finally {
            cache.clear()
            cache.awaitClearForTest()
            bmp.recycle()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun postCleanCacheReusesCleanedIntermediateAcrossFilterSwitchesWithExactPixels() {
        val tempDir: File = Files.createTempDirectory("post_clean_cache_match").toFile()
        val cache = ScannerPageCache(tempDir)
        val raw = buildSyntheticPage(240, 320)
        try {
            val baseItem = ScannedPageItem(
                id = "clean-stage-1",
                rawBitmap = raw,
                quad = DocumentQuad.DEFAULT_INSET,
                rotationDeg = 0,
                filter = ScanFilterPreset.ENHANCED_COLOR,
                cleanPage = true,
                cleanStrength = 0.74f,
                flattenPage = false,
                flattenStrength = 0.65f,
                removeFingers = true,
            )

            // Initial cold render populates geometry cache with fused clean+filter (2 UniFFI calls).
            val (firstItem, _) = processPageWithStageCache(
                pageCache = cache,
                item = baseItem,
                rawBitmapProvider = { raw },
                maxLongEdge = 320,
            )
            assertNull(cache.getCleanedIntermediate(baseItem.id, baseItem.cleanSignature(), maxLongEdge = 320))

            // Switching filter presets with identical cleanStrength:
            // - First filter switch hits geometry cache and lazily populates post-clean cache (2 applyToneAndFilter calls).
            // - All subsequent filter switches hit post-clean cache (1 fast filter-only call).
            val switchPresets = ScanFilterPreset.entries.filter {
                it != ScanFilterPreset.ORIGINAL && it != ScanFilterPreset.ENHANCED_COLOR
            }
            var postCleanPopulated = false
            for (preset in switchPresets) {
                var rawDecodes = 0
                NativeScannerBridge.nativeProcessPageCallCountForTest = 0
                NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest = 0

                val switchedItem = firstItem.copy(filter = preset)
                val (_, switchedBmp) = processPageWithStageCache(
                    pageCache = cache,
                    item = switchedItem,
                    rawBitmapProvider = {
                        rawDecodes += 1
                        raw
                    },
                    maxLongEdge = 320,
                )
                assertEquals("Filter switch to $preset must not decode raw", 0, rawDecodes)
                assertEquals("Filter switch to $preset must not run geometry warp", 0, NativeScannerBridge.nativeProcessPageCallCountForTest)
                val expectedToneCalls = if (!postCleanPopulated && preset != ScanFilterPreset.WHITEBOARD) 2 else 1
                assertEquals(
                    "Filter switch to $preset should run $expectedToneCalls native tone/filter pass(es)",
                    expectedToneCalls,
                    NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest,
                )
                if (preset != ScanFilterPreset.WHITEBOARD) {
                    postCleanPopulated = true
                    assertNotNull(cache.getCleanedIntermediate(baseItem.id, baseItem.cleanSignature(), maxLongEdge = 320))
                }

                // Verify exact pixel match with full single-call pipeline.
                val fullRef = NativeScannerBridge.processPage(
                    rawBitmap = raw,
                    quad = switchedItem.effectiveQuad(),
                    rotationDeg = switchedItem.rotationDeg,
                    filter = switchedItem.filter,
                    cleanPage = switchedItem.cleanPage,
                    cleanStrength = switchedItem.cleanStrength,
                    flattenPage = switchedItem.flattenPage,
                    flattenStrength = switchedItem.flattenStrength,
                    removeFingers = switchedItem.removeFingers,
                    maxOutputLongEdge = 320,
                )
                val cachedPx = IntArray(switchedBmp.width * switchedBmp.height)
                val fullPx = IntArray(fullRef.bitmap.width * fullRef.bitmap.height)
                switchedBmp.getPixels(cachedPx, 0, switchedBmp.width, 0, 0, switchedBmp.width, switchedBmp.height)
                fullRef.bitmap.getPixels(fullPx, 0, fullRef.bitmap.width, 0, 0, fullRef.bitmap.width, fullRef.bitmap.height)
                assertArrayEquals("Post-clean cached $preset output must match full pipeline byte-for-byte", fullPx, cachedPx)
            }
        } finally {
            cache.clear()
            cache.awaitClearForTest()
            raw.recycle()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun writeBehindQueueRecoversEvictedBitmapsFromDiskAndClearsSafely() {
        val tempDir: File = Files.createTempDirectory("write_behind_evict_test").toFile()
        // Tiny 1 KB memory cache forces immediate eviction from LruCache so getProcessed/getGeometryIntermediate read disk.
        val cache = ScannerPageCache(tempDir, maxMemoryCacheKb = 1)
        val bmp = buildSyntheticPage(120, 160)
        try {
            cache.saveGeometryIntermediate("p1", 10, bmp, GeometryStageMetadata(dewarpStatus = DewarpStatus.APPLIED))
            cache.saveProcessed("p1", 20, bmp)
            cache.awaitDiskWritesForTest()

            val recoveredGeom = cache.getGeometryIntermediateWithOwnership("p1", 10)
            assertNotNull("Evicted geometry intermediate should recover from JPEG 95 disk spill", recoveredGeom)
            assertEquals(DewarpStatus.APPLIED, recoveredGeom!!.second.dewarpStatus)

            val recoveredProc = cache.getProcessed("p1", 20)
            assertNotNull("Evicted processed preview should recover from disk spill", recoveredProc)

            // Queue more writes and immediately clear() — must cancel cleanly and remove sessionDir.
            for (sig in 21..40) {
                cache.saveProcessed("p1", sig, bmp)
            }
            cache.clear()
            assertTrue("Async cache clear should complete promptly", cache.awaitClearForTest())
            assertFalse("sessionDir must be deleted cleanly after clear()", cache.sessionDirForTest().exists())
        } finally {
            bmp.recycle()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun postCleanHitSkipsGeometryAfterEvictionAndDiskPruningWithPreservedMetadata() {
        val tempDir: File = Files.createTempDirectory("post_clean_after_geom_evict").toFile()
        val raw = buildSyntheticPage(240, 320)
        // Measure the exact warped bitmap allocation so maxMemoryCacheKb holds 2 bitmaps
        // (clean + processed), guaranteeing geom is evicted from memCache on saveProcessed.
        val sampleGeom = NativeScannerBridge.processPage(
            rawBitmap = raw,
            quad = DocumentQuad.DEFAULT_INSET,
            rotationDeg = 0,
            filter = ScanFilterPreset.ORIGINAL,
            cleanPage = false,
            cleanStrength = 0f,
            flattenPage = false,
            flattenStrength = 0.65f,
            removeFingers = true,
            maxOutputLongEdge = 320,
        )
        val stageBmpKb = (sampleGeom.bitmap.allocationByteCount / 1024).coerceAtLeast(1)
        val twoStageBudgetKb = stageBmpKb * 2 + (stageBmpKb / 2).coerceAtLeast(16)
        val cache = ScannerPageCache(
            cacheDir = tempDir,
            maxGeometryDiskEntries = 1,
            maxMemoryCacheKb = twoStageBudgetKb,
        )
        val expectedMeta = GeometryStageMetadata(
            fingerReport = FingerRemovalReport(fingersDetected = true, removedAreaPct = 4.25f),
            dewarpStatus = DewarpStatus.APPLIED,
        )
        try {
            val baseItem = ScannedPageItem(
                id = "evicted-geom-page",
                rawBitmap = raw,
                quad = DocumentQuad.DEFAULT_INSET,
                rotationDeg = 0,
                filter = ScanFilterPreset.ENHANCED_COLOR,
                cleanPage = true,
                cleanStrength = 0.74f,
                flattenPage = false,
                flattenStrength = 0.65f,
                removeFingers = true,
            )

            // Seed geometry with non-default stage metadata so initial render populates clean + cleanMetadata,
            // and saveProcessed evicts geom from memCache under the 2-bitmap memory budget.
            cache.saveGeometryIntermediate(
                pageId = baseItem.id,
                geomSig = baseItem.geometrySignature(),
                bitmap = sampleGeom.bitmap,
                metadata = expectedMeta,
                maxLongEdge = 320,
                keepInMemCache = true,
            )
            val (firstItem, _) = processPageWithStageCache(
                pageCache = cache,
                item = baseItem,
                rawBitmapProvider = { raw },
                maxLongEdge = 320,
            )
            assertEquals(expectedMeta.fingerReport, firstItem.cachedFingerReport)
            assertEquals(DewarpStatus.APPLIED, firstItem.cachedDewarpStatus)
            cache.awaitDiskWritesForTest()

            // Prune geom_evicted-geom-page_*.jpg and geomMetadata from disk using another page
            // (keepInMemCache = false keeps evicted-geom-page's clean bitmap resident in memCache).
            cache.saveGeometryIntermediate(
                pageId = "other-page",
                geomSig = 999,
                bitmap = raw,
                metadata = GeometryStageMetadata(),
                keepInMemCache = false,
            )
            cache.awaitDiskWritesForTest()

            val prunedGeomFile = File(
                cache.sessionDirForTest(),
                "geom_${baseItem.id}_320_${baseItem.geometrySignature()}.jpg",
            )
            assertFalse("Geometry disk file must be pruned", prunedGeomFile.exists())
            assertNull(
                "Geometry entry must be absent from both memCache and disk",
                cache.getGeometryIntermediateWithOwnership(baseItem.id, baseItem.geometrySignature(), maxLongEdge = 320),
            )
            assertNotNull(
                "Cleaned intermediate must remain resident in memCache",
                cache.getCleanedIntermediate(baseItem.id, baseItem.cleanSignature(), maxLongEdge = 320),
            )

            // 1. Switch filter to BW_DOCUMENT (even with default metadata on the input item):
            //    must hit post-clean cache with 0 raw decodes, 0 processPage, 1 applyToneAndFilter,
            //    preserved GeometryStageMetadata, and exact pixel match.
            var rawDecodes = 0
            NativeScannerBridge.nativeProcessPageCallCountForTest = 0
            NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest = 0

            val bwInput = baseItem.copy(
                filter = ScanFilterPreset.BW_DOCUMENT,
                cachedFingerReport = FingerRemovalReport(),
                cachedDewarpStatus = DewarpStatus.NOT_REQUESTED,
            )
            val (bwUpdated, bwBmp) = processPageWithStageCache(
                pageCache = cache,
                item = bwInput,
                rawBitmapProvider = {
                    rawDecodes += 1
                    raw
                },
                maxLongEdge = 320,
            )
            assertEquals("Post-clean hit must not decode raw", 0, rawDecodes)
            assertEquals("Post-clean hit must not recompute geometry", 0, NativeScannerBridge.nativeProcessPageCallCountForTest)
            assertEquals("Post-clean hit should run exactly one filter pass", 1, NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest)
            assertEquals("Finger report must be preserved after geometry pruning", expectedMeta.fingerReport, bwUpdated.cachedFingerReport)
            assertEquals("dewarpStatus must be preserved after geometry pruning", DewarpStatus.APPLIED, bwUpdated.cachedDewarpStatus)

            val fullBwRef = NativeScannerBridge.processPage(
                rawBitmap = raw,
                quad = bwInput.effectiveQuad(),
                rotationDeg = bwInput.rotationDeg,
                filter = bwInput.filter,
                cleanPage = bwInput.cleanPage,
                cleanStrength = bwInput.cleanStrength,
                flattenPage = bwInput.flattenPage,
                flattenStrength = bwInput.flattenStrength,
                removeFingers = bwInput.removeFingers,
                maxOutputLongEdge = 320,
            )
            val bwCachedPx = IntArray(bwBmp.width * bwBmp.height)
            val bwFullPx = IntArray(fullBwRef.bitmap.width * fullBwRef.bitmap.height)
            bwBmp.getPixels(bwCachedPx, 0, bwBmp.width, 0, 0, bwBmp.width, bwBmp.height)
            fullBwRef.bitmap.getPixels(bwFullPx, 0, fullBwRef.bitmap.width, 0, 0, fullBwRef.bitmap.width, fullBwRef.bitmap.height)
            assertArrayEquals("Post-clean BW output must match full pipeline byte-for-byte", bwFullPx, bwCachedPx)

            // 2. Toggle filter to ORIGINAL with cleaning still enabled:
            //    must return a copy of cachedClean with 0 raw decodes, 0 processPage, 0 applyToneAndFilter.
            rawDecodes = 0
            NativeScannerBridge.nativeProcessPageCallCountForTest = 0
            NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest = 0

            val origInput = baseItem.copy(filter = ScanFilterPreset.ORIGINAL)
            val (origUpdated, origBmp) = processPageWithStageCache(
                pageCache = cache,
                item = origInput,
                rawBitmapProvider = {
                    rawDecodes += 1
                    raw
                },
                maxLongEdge = 320,
            )
            assertEquals("ORIGINAL post-clean hit must not decode raw", 0, rawDecodes)
            assertEquals("ORIGINAL post-clean hit must not recompute geometry", 0, NativeScannerBridge.nativeProcessPageCallCountForTest)
            assertEquals("ORIGINAL post-clean hit must not run filter pass", 0, NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest)
            assertEquals(expectedMeta.fingerReport, origUpdated.cachedFingerReport)
            assertEquals(DewarpStatus.APPLIED, origUpdated.cachedDewarpStatus)

            val residentClean = cache.getCleanedIntermediate(baseItem.id, baseItem.cleanSignature(), maxLongEdge = 320)
            assertNotNull("Cached cleaned bitmap must stay resident", residentClean)
            assertFalse("Cached cleaned bitmap must not be recycled", residentClean!!.isRecycled)

            val fullOrigRef = NativeScannerBridge.processPage(
                rawBitmap = raw,
                quad = origInput.effectiveQuad(),
                rotationDeg = origInput.rotationDeg,
                filter = origInput.filter,
                cleanPage = origInput.cleanPage,
                cleanStrength = origInput.cleanStrength,
                flattenPage = origInput.flattenPage,
                flattenStrength = origInput.flattenStrength,
                removeFingers = origInput.removeFingers,
                maxOutputLongEdge = 320,
            )
            val origCachedPx = IntArray(origBmp.width * origBmp.height)
            val origFullPx = IntArray(fullOrigRef.bitmap.width * fullOrigRef.bitmap.height)
            origBmp.getPixels(origCachedPx, 0, origBmp.width, 0, 0, origBmp.width, origBmp.height)
            fullOrigRef.bitmap.getPixels(origFullPx, 0, fullOrigRef.bitmap.width, 0, 0, fullOrigRef.bitmap.width, fullOrigRef.bitmap.height)
            assertArrayEquals("Post-clean ORIGINAL output must match full pipeline byte-for-byte", origFullPx, origCachedPx)
        } finally {
            cache.clear()
            cache.awaitClearForTest()
            raw.recycle()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun constrainedMemCacheDoesNotDecodeGeometryOrEvictCleanedBitmapOnFilterSwitch() {
        val tempDir: File = Files.createTempDirectory("post_clean_constrained_mem").toFile()
        val raw = buildSyntheticPage(240, 320)
        val probeGeom = NativeScannerBridge.processPage(
            rawBitmap = raw,
            quad = DocumentQuad.DEFAULT_INSET,
            rotationDeg = 0,
            filter = ScanFilterPreset.ORIGINAL,
            cleanPage = false,
            cleanStrength = 0f,
            flattenPage = false,
            flattenStrength = 0.65f,
            removeFingers = true,
            maxOutputLongEdge = 320,
        )
        val stageBmpKb = (probeGeom.bitmap.allocationByteCount / 1024).coerceAtLeast(1)
        probeGeom.bitmap.recycle()
        // Holds exactly 2 stage bitmaps (clean + processed), NOT 3 (geom + clean + processed).
        // If filter switching decoded geom_*.jpg into memCache before checking clean, it would
        // evict the resident cleaned bitmap and force a redundant CIE LAB cleaning pass.
        val twoStageBudgetKb = stageBmpKb * 2 + (stageBmpKb / 2).coerceAtLeast(16)
        val cache = ScannerPageCache(tempDir, maxMemoryCacheKb = twoStageBudgetKb)
        try {
            val baseItem = ScannedPageItem(
                id = "constrained-mem-page",
                rawBitmap = raw,
                quad = DocumentQuad.DEFAULT_INSET,
                rotationDeg = 0,
                filter = ScanFilterPreset.ENHANCED_COLOR,
                cleanPage = true,
                cleanStrength = 0.72f,
                flattenPage = false,
                flattenStrength = 0.65f,
                removeFingers = true,
            )

            val (firstItem, _) = processPageWithStageCache(
                pageCache = cache,
                item = baseItem,
                rawBitmapProvider = { raw },
                maxLongEdge = 320,
            )
            cache.awaitDiskWritesForTest()

            val geomFile = File(
                cache.sessionDirForTest(),
                "geom_${baseItem.id}_320_${baseItem.geometrySignature()}.jpg",
            )
            assertTrue("geom_*.jpg should still exist on disk", geomFile.exists())

            // First filter switch lazily populates the post-clean intermediate from geom.
            processPageWithStageCache(
                pageCache = cache,
                item = firstItem.copy(filter = ScanFilterPreset.BW_DOCUMENT),
                rawBitmapProvider = { raw },
                maxLongEdge = 320,
            )
            assertNotNull(
                "Cleaned bitmap must remain resident after lazy population",
                cache.getCleanedIntermediate(baseItem.id, baseItem.cleanSignature(), maxLongEdge = 320),
            )

            for (preset in listOf(ScanFilterPreset.GRAYSCALE, ScanFilterPreset.WARM_PAPER, ScanFilterPreset.BW_DOCUMENT)) {
                var rawDecodes = 0
                NativeScannerBridge.nativeProcessPageCallCountForTest = 0
                NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest = 0

                processPageWithStageCache(
                    pageCache = cache,
                    item = firstItem.copy(filter = preset),
                    rawBitmapProvider = {
                        rawDecodes += 1
                        raw
                    },
                    maxLongEdge = 320,
                )
                assertEquals("Filter switch to $preset must not decode raw", 0, rawDecodes)
                assertEquals("Filter switch to $preset must not run geometry", 0, NativeScannerBridge.nativeProcessPageCallCountForTest)
                assertEquals(
                    "Filter switch to $preset must hit post-clean cache without evicting clean or re-running LAB cleaning",
                    1,
                    NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest,
                )
                assertNotNull(
                    "Cleaned bitmap must remain resident in memCache after switching to $preset",
                    cache.getCleanedIntermediate(baseItem.id, baseItem.cleanSignature(), maxLongEdge = 320),
                )
            }
        } finally {
            cache.clear()
            cache.awaitClearForTest()
            raw.recycle()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun whiteboardCleanStageMatchesFullPipelineOnCoolFluorescentBoardWithoutDisplacingPostCleanCache() {
        val tempDir: File = Files.createTempDirectory("whiteboard_clean_match").toFile()
        val cache = ScannerPageCache(tempDir)
        // Cool fluorescent whiteboard cast (b* ~ -14): Whiteboard cleaning neutralizes this cast
        // while Enhanced Color treats it as tinted paper, so stage caching must not reuse Enhanced Color's
        // cleaned intermediate for Whiteboard.
        val raw = createBitmap(240, 320)
        val canvas = Canvas(raw)
        canvas.drawColor(Color.rgb(34, 38, 44))
        val boardPaint = Paint().apply { color = Color.rgb(206, 224, 248) }
        canvas.drawRect(14f, 18f, 226f, 302f, boardPaint)
        val markerPaint = Paint().apply { color = Color.rgb(30, 56, 150) }
        for (i in 0 until 7) {
            val y = 48f + i * 32f
            canvas.drawRect(36f, y, 204f, y + 8f, markerPaint)
        }
        try {
            val magicItem = ScannedPageItem(
                id = "wb-clean-page",
                rawBitmap = raw,
                quad = DocumentQuad.DEFAULT_INSET,
                rotationDeg = 0,
                filter = ScanFilterPreset.ENHANCED_COLOR,
                cleanPage = true,
                cleanStrength = 0.74f,
                flattenPage = false,
                flattenStrength = 0.65f,
                removeFingers = true,
            )

            // Populate geometry cache via ENHANCED_COLOR cold render, then lazily populate shared
            // post-clean cache by switching to GRAYSCALE.
            val (afterMagic, _) = processPageWithStageCache(
                pageCache = cache,
                item = magicItem,
                rawBitmapProvider = { raw },
                maxLongEdge = 320,
            )
            processPageWithStageCache(
                pageCache = cache,
                item = afterMagic.copy(filter = ScanFilterPreset.GRAYSCALE),
                rawBitmapProvider = { raw },
                maxLongEdge = 320,
            )
            assertNotNull(cache.getCleanedIntermediate(magicItem.id, magicItem.cleanSignature(), maxLongEdge = 320))

            // Switch to WHITEBOARD: must run 1 single-pass tone+filter on geometry cache and match full export byte-for-byte
            var rawDecodes = 0
            NativeScannerBridge.nativeProcessPageCallCountForTest = 0
            NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest = 0
            val wbItem = afterMagic.copy(filter = ScanFilterPreset.WHITEBOARD)
            val (_, wbBmp) = processPageWithStageCache(
                pageCache = cache,
                item = wbItem,
                rawBitmapProvider = {
                    rawDecodes += 1
                    raw
                },
                maxLongEdge = 320,
            )
            assertEquals("Whiteboard switch must not decode raw", 0, rawDecodes)
            assertEquals("Whiteboard switch must not re-run geometry warp", 0, NativeScannerBridge.nativeProcessPageCallCountForTest)
            assertEquals("Whiteboard switch must run a single native clean+filter pass", 1, NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest)

            val fullWbRef = NativeScannerBridge.processPage(
                rawBitmap = raw,
                quad = wbItem.effectiveQuad(),
                rotationDeg = wbItem.rotationDeg,
                filter = ScanFilterPreset.WHITEBOARD,
                cleanPage = wbItem.cleanPage,
                cleanStrength = wbItem.cleanStrength,
                flattenPage = wbItem.flattenPage,
                flattenStrength = wbItem.flattenStrength,
                removeFingers = wbItem.removeFingers,
                maxOutputLongEdge = 320,
            )
            val cachedPx = IntArray(wbBmp.width * wbBmp.height)
            val fullPx = IntArray(fullWbRef.bitmap.width * fullWbRef.bitmap.height)
            wbBmp.getPixels(cachedPx, 0, wbBmp.width, 0, 0, wbBmp.width, wbBmp.height)
            fullWbRef.bitmap.getPixels(fullPx, 0, fullWbRef.bitmap.width, 0, 0, fullWbRef.bitmap.width, fullWbRef.bitmap.height)
            assertArrayEquals("Whiteboard stage-cached preview must match full pipeline byte-for-byte on tinted boards", fullPx, cachedPx)

            // Switching next to BW_DOCUMENT must still hit the preserved shared post-clean intermediate in 1 pass
            NativeScannerBridge.nativeProcessPageCallCountForTest = 0
            NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest = 0
            processPageWithStageCache(
                pageCache = cache,
                item = afterMagic.copy(filter = ScanFilterPreset.BW_DOCUMENT),
                rawBitmapProvider = { raw },
                maxLongEdge = 320,
            )
            assertEquals(0, NativeScannerBridge.nativeProcessPageCallCountForTest)
            assertEquals(1, NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest)
        } finally {
            cache.clear()
            cache.awaitClearForTest()
            raw.recycle()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun thumbnailRenderDoesNotPoisonOrEvictFullPreviewStageCache() {
        val tempDir: File = Files.createTempDirectory("res_scoped_stage_cache").toFile()
        val cache = ScannerPageCache(tempDir, maxGeometryDiskEntries = 1)
        val raw = buildSyntheticPage(600, 800)
        try {
            val item = ScannedPageItem(
                id = "res-page-1",
                rawBitmap = raw,
                quad = DocumentQuad.DEFAULT_INSET,
                rotationDeg = 0,
                filter = ScanFilterPreset.ENHANCED_COLOR,
                cleanPage = true,
                cleanStrength = 0.74f,
                flattenPage = false,
                flattenStrength = 0.65f,
                removeFingers = true,
            )

            // 1. Render full preview at 800 px -> populates geom/proc for 800 px; switch filter once to populate clean.
            val (fullItem, fullBmp) = processPageWithStageCache(
                pageCache = cache,
                item = item,
                rawBitmapProvider = { raw },
                maxLongEdge = 800,
                cacheStageResults = true,
            )
            val active800Item = fullItem.copy(filter = ScanFilterPreset.GRAYSCALE)
            processPageWithStageCache(
                pageCache = cache,
                item = active800Item,
                rawBitmapProvider = { raw },
                maxLongEdge = 800,
                cacheStageResults = true,
            )
            cache.awaitDiskWritesForTest()
            val fullLongEdge = maxOf(fullBmp.width, fullBmp.height)
            assertTrue("Expected full preview near 800 px, got $fullLongEdge", fullLongEdge >= 700)

            // 2. Simulate Apply to all on another setting at 480 px with cacheStageResults = false:
            //    must execute a SINGLE processPage call (0 applyToneAndFilter) and NOT write
            //    480 px geom/clean/proc or evict the 800 px geom disk entry.
            NativeScannerBridge.nativeProcessPageCallCountForTest = 0
            NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest = 0
            val thumbItem = item.copy(filter = ScanFilterPreset.BW_DOCUMENT)
            val (_, thumbBmp) = processPageWithStageCache(
                pageCache = cache,
                item = thumbItem,
                rawBitmapProvider = { raw },
                maxLongEdge = 480,
                cacheStageResults = false,
            )
            assertEquals("cacheStageResults=false must run a single processPage call", 1, NativeScannerBridge.nativeProcessPageCallCountForTest)
            assertEquals("cacheStageResults=false must not run separate applyToneAndFilter calls", 0, NativeScannerBridge.nativeApplyToneAndFilterCallCountForTest)
            cache.awaitDiskWritesForTest()
            assertTrue("Expected thumbnail render <= 480 px", maxOf(thumbBmp.width, thumbBmp.height) <= 480)
            thumbBmp.recycle()

            assertNull(
                "cacheStageResults=false must not write 480 px geometry intermediate",
                cache.getGeometryIntermediateWithOwnership(item.id, item.geometrySignature(), maxLongEdge = 480),
            )
            assertNull(
                "cacheStageResults=false must not write 480 px cleaned intermediate",
                cache.getCleanedIntermediate(item.id, item.cleanSignature(), maxLongEdge = 480),
            )
            assertNull(
                "cacheStageResults=false must not write 480 px processed preview",
                cache.getProcessed(thumbItem.id, thumbItem.processingSignature(), maxLongEdge = 480),
            )

            // 800 px stage entries must remain completely intact and full-resolution.
            val cachedFullGeom = cache.getGeometryIntermediateWithOwnership(item.id, item.geometrySignature(), maxLongEdge = 800)
            assertNotNull("800 px geometry intermediate must remain intact", cachedFullGeom)
            assertTrue(maxOf(cachedFullGeom!!.first.width, cachedFullGeom.first.height) >= 700)
            val cachedFullClean = cache.getCleanedIntermediate(item.id, item.cleanSignature(), maxLongEdge = 800)
            assertNotNull("800 px cleaned intermediate must remain intact", cachedFullClean)
            assertTrue(maxOf(cachedFullClean!!.width, cachedFullClean.height) >= 700)

            // 3. Even if a 480 px render DOES cache stage results, it must stay isolated from 800 px.
            processPageWithStageCache(
                pageCache = cache,
                item = active800Item,
                rawBitmapProvider = { raw },
                maxLongEdge = 480,
                cacheStageResults = true,
            )
            val cached480Proc = cache.getProcessed(active800Item.id, active800Item.processingSignature(), maxLongEdge = 480)
            val cached800Proc = cache.getProcessed(active800Item.id, active800Item.processingSignature(), maxLongEdge = 800)
            assertNotNull(cached480Proc)
            assertNotNull(cached800Proc)
            assertTrue("480 px bucket must hold <= 480 px bitmap", maxOf(cached480Proc!!.width, cached480Proc.height) <= 480)
            assertTrue("800 px bucket must still hold >= 700 px bitmap", maxOf(cached800Proc!!.width, cached800Proc.height) >= 700)
        } finally {
            cache.clear()
            cache.awaitClearForTest()
            raw.recycle()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun nativeOutputsClearHasAlphaAndSkipAlphaFlatteningWhileTranslucentInputsCompositeOnWhite() {
        val raw = buildSyntheticPage(160, 200)
        val translucent = createBitmap(160, 200)
        translucent.setHasAlpha(true)
        val canvas = Canvas(translucent)
        canvas.drawColor(Color.TRANSPARENT)
        val inkPaint = Paint().apply { color = Color.argb(255, 20, 20, 20) }
        canvas.drawRect(60f, 80f, 100f, 120f, inkPaint)

        try {
            val geomOutcome = NativeScannerBridge.processPage(
                rawBitmap = raw,
                quad = DocumentQuad.FULL_FRAME,
                rotationDeg = 0,
                filter = ScanFilterPreset.ORIGINAL,
                cleanPage = false,
                cleanStrength = 0f,
                flattenPage = false,
                flattenStrength = 0f,
                removeFingers = false,
                maxOutputLongEdge = 200,
            )
            assertFalse("processPage output must clear hasAlpha()", geomOutcome.bitmap.hasAlpha())

            // Passing the opaque Rust output into applyToneAndFilter must NOT run compositePremultipliedRgbaOnWhite.
            NativeScannerBridge.alphaFlattenCallCountForTest = 0
            val toneOutcome = NativeScannerBridge.applyToneAndFilter(
                geometryBitmap = geomOutcome.bitmap,
                filter = ScanFilterPreset.ENHANCED_COLOR,
                cleanPage = true,
                cleanStrength = 0.65f,
            )
            assertEquals(
                "Opaque Rust output passed to applyToneAndFilter must skip Kotlin alpha flattening",
                0,
                NativeScannerBridge.alphaFlattenCallCountForTest,
            )
            assertFalse("applyToneAndFilter output must clear hasAlpha()", toneOutcome.bitmap.hasAlpha())

            // Passing a translucent bitmap (e.g. imported PNG) must still composite transparent pixels onto white.
            NativeScannerBridge.alphaFlattenCallCountForTest = 0
            val translucentOutcome = NativeScannerBridge.processPage(
                rawBitmap = translucent,
                quad = DocumentQuad.FULL_FRAME,
                rotationDeg = 0,
                filter = ScanFilterPreset.ORIGINAL,
                cleanPage = false,
                cleanStrength = 0f,
                flattenPage = false,
                flattenStrength = 0f,
                removeFingers = false,
                maxOutputLongEdge = 200,
            )
            assertTrue(
                "Translucent input must run compositePremultipliedRgbaOnWhite",
                NativeScannerBridge.alphaFlattenCallCountForTest > 0,
            )
            val cornerPixel = translucentOutcome.bitmap.getPixel(4, 4)
            assertEquals("Transparent corner must composite onto white R", 255, Color.red(cornerPixel))
            assertEquals("Transparent corner must composite onto white G", 255, Color.green(cornerPixel))
            assertEquals("Transparent corner must composite onto white B", 255, Color.blue(cornerPixel))

            geomOutcome.bitmap.recycle()
            toneOutcome.bitmap.recycle()
            translucentOutcome.bitmap.recycle()
        } finally {
            raw.recycle()
            translucent.recycle()
        }
    }
}
