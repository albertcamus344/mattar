package com.mattar.app.features.create

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.ScanPdfQuality
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.LitertDocumentDetector
import com.mattar.app.features.create.scanner.LiveDetectionSnapshot
import com.mattar.app.features.create.scanner.NativeScannerBridge
import com.mattar.app.features.create.scanner.PageDetectionResult
import com.mattar.app.features.create.scanner.ScannerCaptureCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScannerPipelineQualityAndCachingTest {
    private fun buildDocumentPageBitmap(w: Int = 960, h: Int = 1280): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(36, 40, 48))
        val paperPaint = Paint().apply { color = Color.rgb(244, 240, 232) }
        canvas.drawRect(w * 0.12f, h * 0.10f, w * 0.88f, h * 0.90f, paperPaint)
        val textPaint = Paint().apply { color = Color.rgb(28, 30, 34) }
        for (i in 0 until 14) {
            val y = h * 0.18f + i * (h * 0.045f)
            canvas.drawRect(w * 0.20f, y, w * 0.80f, y + h * 0.012f, textPaint)
        }
        return bmp
    }

    @Test
    fun stageGalleryImageUriOpensStreamOnceAppliesExifRejectsDisallowedAndPersistsRawForCache() {
        val context = RuntimeEnvironment.getApplication()
        val tempDir: File = Files.createTempDirectory("gallery_stage_test").toFile()
        val sourceJpeg = File(tempDir, "source_exif90.jpg")
        val cache = ScannerPageCache(tempDir)
        try {
            // Create a 320x200 landscape JPEG with EXIF ROTATE_90 -> upright should be 200x320
            val bmp = buildDocumentPageBitmap(320, 200)
            FileOutputStream(sourceJpeg).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            bmp.recycle()
            ExifInterface(sourceJpeg.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }

            CountingTestFileProvider.backingFile = sourceJpeg
            CountingTestFileProvider.openCount.set(0)
            Robolectric.buildContentProvider(CountingTestFileProvider::class.java)
                .create("com.example.externalgallery.provider")

            val store = DocumentStore(context)
            val contentUri = Uri.parse("content://com.example.externalgallery.provider/photo.jpg")
            val thumb = cache.stageRawFile("gallery-1") { targetFile ->
                store.stageGalleryImageUri(contentUri, targetFile, thumbnailMaxLongEdge = 160)
            }

            assertNotNull("Expected upright thumbnail from stageGalleryImageUri", thumb)
            assertEquals("ContentResolver stream must be opened exactly once", 1, CountingTestFileProvider.openCount.get())
            assertTrue("Expected portrait upright thumbnail after EXIF 90", thumb!!.height > thumb.width)
            assertTrue("Thumbnail long edge must be <= 160", maxOf(thumb.width, thumb.height) <= 160)

            val rawOnDisk = cache.rawFileForKey("gallery-1")
            assertTrue("Staged raw file must exist on disk", rawOnDisk.exists())
            assertArrayEquals("Raw bytes must be streamed verbatim without re-encoding", sourceJpeg.readBytes(), rawOnDisk.readBytes())

            // getRaw and decodeRawForExport must decode upright from the staged disk file
            val item = ScannedPageItem(
                rawBitmap = thumb,
                thumbnailBitmap = thumb,
                rawCacheKey = "gallery-1",
            )
            val decoded = cache.getRaw(item, maxLongEdge = 1600)
            assertEquals(200, decoded.width)
            assertEquals(320, decoded.height)

            val (exportBmp, shouldRecycle) = cache.decodeRawForExport(item, maxLongEdge = 1600)
            assertTrue(shouldRecycle)
            assertEquals(200, exportBmp.width)
            assertEquals(320, exportBmp.height)
            exportBmp.recycle()

            // Disallowed file:// URI pointing to private app data must be rejected
            val disallowedTarget = File(tempDir, "disallowed.jpg")
            val disallowedUri = Uri.fromFile(File(context.filesDir, "secret.jpg"))
            assertNull(
                "Disallowed file:// URI must be rejected by ImportUriValidator",
                store.stageGalleryImageUri(disallowedUri, disallowedTarget),
            )
            assertFalse("Disallowed URI must not leave target file behind", disallowedTarget.exists())
            thumb.recycle()
        } finally {
            CountingTestFileProvider.backingFile = null
            cache.clear()
            cache.awaitClearForTest()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun preparedLumaMatchesRefineQuadHighResWithSingleScaleAndConcurrentSafety() = runBlocking {
        val raw = buildDocumentPageBitmap(960, 1280)
        val detector = LitertDocumentDetector(RuntimeEnvironment.getApplication())
        try {
            val initQuad = DocumentQuad.fromRectPct(0.10f, 0.08f, 0.90f, 0.92f)
            val direct = NativeScannerBridge.refineQuadHighRes(raw, initQuad, maxLongEdge = 640)

            NativeScannerBridge.bitmapScaleCountForTest = 0
            val prepared = requireNotNull(NativeScannerBridge.prepareBitmapLuma(raw, maxLongEdge = 640))
            assertEquals("prepareBitmapLuma should scale bitmap exactly once", 1, NativeScannerBridge.bitmapScaleCountForTest)

            val fromPrepared1 = NativeScannerBridge.refineQuadHighResFromLuma(prepared, initQuad)
            val fromPrepared2 = NativeScannerBridge.refineQuadHighResFromLuma(prepared, initQuad)
            assertEquals("refineQuadHighResFromLuma must perform zero additional bitmap scales", 1, NativeScannerBridge.bitmapScaleCountForTest)
            assertEquals("Prepared luma refinement must match direct refineQuadHighRes", direct, fromPrepared1)
            assertEquals("Repeated prepared luma refinement must be deterministic", fromPrepared1, fromPrepared2)

            // Full detectFromBitmap must scale the full-resolution bitmap at most once
            NativeScannerBridge.bitmapScaleCountForTest = 0
            val detected = detector.detectFromBitmap(raw)
            assertTrue(
                "detectFromBitmap must scale full bitmap at most once, observed ${NativeScannerBridge.bitmapScaleCountForTest}",
                NativeScannerBridge.bitmapScaleCountForTest <= 1,
            )
            assertNotNull(detected.quad)

            // Concurrent detectFromBitmap calls must complete cleanly without deadlock or corruption
            val results = (1..4).map {
                async(Dispatchers.Default) {
                    detector.detectFromBitmap(raw)
                }
            }.awaitAll()
            assertEquals(4, results.size)
            for (r in results) {
                assertEquals(detected.detected, r.detected)
                assertEquals(detected.quad, r.quad)
            }
        } finally {
            detector.close()
            raw.recycle()
        }
    }

    @Test
    fun liveDetectionSnapshotClearsOnUndetectedOrBlankAndRejectsStaleTimestamps() {
        val leftQ = DocumentQuad.fromRectPct(0.05f, 0.10f, 0.49f, 0.90f)
        val rightQ = DocumentQuad.fromRectPct(0.51f, 0.10f, 0.95f, 0.90f)
        val fp = FloatArray(16) { it * 0.05f }

        val spreadResult = PageDetectionResult(
            quad = leftQ,
            secondaryQuad = rightQ,
            confidence = 0.90f,
            detected = true,
            isDoublePage = true,
            lumaFingerprint = fp,
        )
        val snap1 = LiveDetectionSnapshot.fromDetection(spreadResult, capturedAtMs = 1_000L)
        assertTrue(snap1.detected)
        assertEquals(leftQ to rightQ, snap1.freshSpreadQuadsAt(1_200L))
        assertArrayEquals(fp, snap1.freshFingerprintCopyAt(1_200L), 1e-6f)

        // Age > LIVE_SNAPSHOT_MAX_AGE_MS (500 ms) must return null for both spread and fingerprint
        val staleTime = 1_000L + LiveDetectionSnapshot.LIVE_SNAPSHOT_MAX_AGE_MS + 1L
        assertFalse(snap1.isFreshAt(staleTime))
        assertNull("Stale snapshot must not supply spread quads", snap1.freshSpreadQuadsAt(staleTime))
        assertNull("Stale snapshot must not supply fingerprint", snap1.freshFingerprintCopyAt(staleTime))

        // Transition: spread -> detected == false must clear both spreadQuads and lumaFingerprint
        val undetected = PageDetectionResult(
            quad = DocumentQuad.DEFAULT_INSET,
            confidence = 0.05f,
            detected = false,
            isDoublePage = true,
            secondaryQuad = rightQ,
            lumaFingerprint = fp,
        )
        val snap2 = LiveDetectionSnapshot.fromDetection(undetected, capturedAtMs = 1_100L)
        assertFalse(snap2.detected)
        assertNull("Undetected frame must clear spread quads", snap2.freshSpreadQuadsAt(1_150L))
        assertNull("Undetected frame must clear luma fingerprint", snap2.freshFingerprintCopyAt(1_150L))

        // Transition: textured page -> blank page (lumaFingerprint == null) overwrites prior fingerprint
        val blankSingle = PageDetectionResult(
            quad = DocumentQuad.DEFAULT_INSET,
            confidence = 0.85f,
            detected = true,
            isDoublePage = false,
            lumaFingerprint = null,
        )
        val snap3 = LiveDetectionSnapshot.fromDetection(blankSingle, capturedAtMs = 1_200L)
        assertTrue(snap3.detected)
        assertNull("Single page must clear prior spread quads", snap3.freshSpreadQuadsAt(1_250L))
        assertNull("Blank page must clear prior luma fingerprint", snap3.freshFingerprintCopyAt(1_250L))

        // EMPTY snapshot is never fresh
        assertFalse(LiveDetectionSnapshot.EMPTY.isFreshAt(1_000L))
        assertNull(LiveDetectionSnapshot.EMPTY.freshSpreadQuadsAt(1_000L))
        assertNull(LiveDetectionSnapshot.EMPTY.freshFingerprintCopyAt(1_000L))
    }

    @Test
    fun captureCoordinatorTaggedJobsSupportIndependentSplitHalvesAndPageScopedCancellation() = runBlocking {
        val coordinator = ScannerCaptureCoordinator(
            scope = this,
            maxConcurrentProcessing = 2,
            processingDispatcher = Dispatchers.Default,
        )
        val leftGate = CompletableDeferred<Unit>()
        val rightGate = CompletableDeferred<Unit>()
        val completed = mutableListOf<String>()

        // Enqueue two split halves + a second tag on leftPage
        coordinator.enqueue(pageId = "left-half", tag = "split") {
            leftGate.await()
            if (isActive) synchronized(completed) { completed.add("left-split") }
        }
        coordinator.enqueue(pageId = "left-half", tag = "thumb") {
            leftGate.await()
            if (isActive) synchronized(completed) { completed.add("left-thumb") }
        }
        coordinator.enqueue(pageId = "right-half", tag = "split") {
            rightGate.await()
            if (isActive) synchronized(completed) { completed.add("right-split") }
        }

        assertTrue(coordinator.isPending("left-half"))
        assertTrue(coordinator.isPending("right-half"))

        // Replacing ("left-half", "thumb") must NOT cancel ("left-half", "split")
        coordinator.enqueue(pageId = "left-half", tag = "thumb") {
            delay(5L)
            if (isActive) synchronized(completed) { completed.add("left-thumb-v2") }
        }
        assertTrue(coordinator.isPending("left-half"))

        // Cancelling "left-half" cancels all tags for "left-half" without cancelling "right-half"
        coordinator.cancelPage("left-half")
        assertFalse("Cancelled left-half must not be pending", coordinator.isPending("left-half"))
        assertTrue("Sibling right-half must remain pending", coordinator.isPending("right-half"))

        leftGate.complete(Unit)
        rightGate.complete(Unit)
        coordinator.awaitAllPending()

        assertFalse(coordinator.isPending("right-half"))
        assertTrue("right-split must complete cleanly", completed.contains("right-split"))
        assertFalse("Cancelled left-split must not commit", completed.contains("left-split"))
    }

    @Test
    fun resolveStudioAutoCropQuad_refinesDetectedQuadAndFallsBackToDefaultInset() {
        val raw = buildDocumentPageBitmap(960, 1280)
        try {
            val coarseQuad = DocumentQuad.fromRectPct(0.10f, 0.08f, 0.90f, 0.92f)
            val refinedMarkerQuad = DocumentQuad.fromRectPct(0.12f, 0.10f, 0.88f, 0.90f)
            var refineCalls = 0

            val detectedResult = PageDetectionResult(
                quad = coarseQuad,
                confidence = 0.88f,
                detected = true,
            )
            val resolvedDetected = resolveScanAutoCropQuad(
                rawBitmap = raw,
                detection = detectedResult,
                refineQuad = { _, q ->
                    refineCalls++
                    assertEquals(coarseQuad, q)
                    refinedMarkerQuad
                },
            )
            assertEquals("Studio auto-crop must invoke high-res refinement when detected", 1, refineCalls)
            assertEquals(refinedMarkerQuad, resolvedDetected)

            val undetectedResult = PageDetectionResult(
                quad = coarseQuad,
                confidence = 0.05f,
                detected = false,
            )
            val resolvedUndetected = resolveScanAutoCropQuad(
                rawBitmap = raw,
                detection = undetectedResult,
                refineQuad = { _, _ ->
                    refineCalls++
                    refinedMarkerQuad
                },
            )
            assertEquals("Undetected auto-crop must not invoke refinement", 1, refineCalls)
            assertEquals(DocumentQuad.DEFAULT_INSET, resolvedUndetected)

            // Shared luma cache helper must prepare luma once across multiple quads and match refineQuadHighRes.
            NativeScannerBridge.bitmapScaleCountForTest = 0
            var cachedLuma: NativeScannerBridge.PreparedBitmapLuma? = null
            val first = refineQuadHighResWithLumaCache(raw, coarseQuad, cachedLuma) { cachedLuma = it }
            val second = refineQuadHighResWithLumaCache(raw, refinedMarkerQuad, cachedLuma) { cachedLuma = it }
            assertNotNull("Expected prepared luma to be cached", cachedLuma)
            assertEquals("Luma preparation must scale bitmap at most once", 1, NativeScannerBridge.bitmapScaleCountForTest)
            assertEquals(NativeScannerBridge.refineQuadHighRes(raw, coarseQuad), first)
            assertEquals(NativeScannerBridge.refineQuadHighRes(raw, refinedMarkerQuad), second)
        } finally {
            raw.recycle()
        }
    }

    @Test
    fun renderScannedPageForExport_reusesCached1600PxForCompactAndRendersHigherTiersFromRaw() {
        val tempDir: File = Files.createTempDirectory("scanner_export_cache_hit").toFile()
        val cache = ScannerPageCache(tempDir, maxMemoryCacheKb = 32 * 1024)
        val raw = buildDocumentPageBitmap(960, 1280)
        val cachedProcessed = buildDocumentPageBitmap(600, 800)
        try {
            val rawKey = "export-page-raw"
            assertTrue(cache.saveRaw(rawKey, raw, keepInMemCache = false))
            val page = ScannedPageItem(
                id = "export-p1",
                rawBitmap = raw,
                quad = DocumentQuad.fromRectPct(0.12f, 0.10f, 0.88f, 0.90f),
                filter = ScanFilterPreset.ENHANCED_COLOR,
                rawCacheKey = rawKey,
            )
            cache.saveProcessed(
                pageId = page.id,
                sig = page.processingSignature(),
                bitmap = cachedProcessed,
                keepInMemCache = true,
                maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
            )

            // Compact quality (1600px) must hit cached 1600px processed bitmap without calling native processPage.
            NativeScannerBridge.nativeProcessPageCallCountForTest = 0
            val compactPayload = renderScannedPageForExport(
                page = page,
                pageCache = cache,
                sessionResources = null,
                decodeMaxLongEdge = ScanPdfQuality.COMPACT.decodeMaxLongEdge,
                outputMaxLongEdge = ScanPdfQuality.COMPACT.outputMaxLongEdge,
            )
            assertFalse("Cached Compact export bitmap must not be recycled after embed", compactPayload.recycleAfterEmbed)
            assertEquals(cachedProcessed, compactPayload.bitmap)
            assertEquals(
                "Compact export cache hit must skip NativeScannerBridge.processPage",
                0,
                NativeScannerBridge.nativeProcessPageCallCountForTest,
            )

            // Standard quality (2000px > 1600px) must decode from raw and return an owned bitmap.
            val standardPayload = renderScannedPageForExport(
                page = page,
                pageCache = cache,
                sessionResources = null,
                decodeMaxLongEdge = ScanPdfQuality.STANDARD.decodeMaxLongEdge,
                outputMaxLongEdge = ScanPdfQuality.STANDARD.outputMaxLongEdge,
            )
            try {
                assertTrue("Standard export must own and recycle its freshly rendered bitmap", standardPayload.recycleAfterEmbed)
                assertTrue(
                    "Standard export bitmap must be distinct from cached 1600px bitmap",
                    standardPayload.bitmap !== cachedProcessed,
                )
            } finally {
                if (standardPayload.recycleAfterEmbed && !standardPayload.bitmap.isRecycled) {
                    standardPayload.bitmap.recycle()
                }
            }
            assertFalse("Cached 1600px bitmap must remain unrecycled", cachedProcessed.isRecycled)
        } finally {
            cache.clear()
            cache.awaitClearForTest()
            raw.recycle()
            if (!cachedProcessed.isRecycled) cachedProcessed.recycle()
            tempDir.deleteRecursively()
        }
    }
}

class CountingTestFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        openCount.incrementAndGet()
        val file = requireNotNull(backingFile) { "backingFile not set" }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    companion object {
        @Volatile
        var backingFile: File? = null
        val openCount = AtomicInteger(0)
    }
}
