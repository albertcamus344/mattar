package com.mattar.app.features.create

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Looper
import android.util.LruCache
import androidx.annotation.StringRes
import androidx.camera.core.ImageProxy
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import com.mattar.app.R
import com.mattar.app.data.BoundedBitmapDecoder
import com.mattar.app.data.ScannedPageEncoding
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.FingerRemovalReport
import com.mattar.app.features.create.scanner.LitertDocumentDetector
import com.mattar.app.features.create.scanner.LitertUvdocDewarper
import com.mattar.app.features.create.scanner.NativeScannerBridge
import com.mattar.app.model.formatScanRecordTimestamp
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

enum class ScanFilterPreset(@param:StringRes val labelRes: Int) {
    ENHANCED_COLOR(R.string.scanner_filter_enhanced_color),
    BW_DOCUMENT(R.string.scanner_filter_bw_document),
    GRAYSCALE(R.string.scanner_filter_grayscale),
    WHITEBOARD(R.string.scanner_filter_whiteboard),
    WARM_PAPER(R.string.scanner_filter_warm_paper),
    ORIGINAL(R.string.scanner_original),
    ;

    fun toPdfEncoding(): ScannedPageEncoding = when (this) {
        BW_DOCUMENT -> ScannedPageEncoding.MONOCHROME_CCITT
        GRAYSCALE -> ScannedPageEncoding.GRAYSCALE_JPEG
        ENHANCED_COLOR, WHITEBOARD, WARM_PAPER, ORIGINAL -> ScannedPageEncoding.COLOR_JPEG
    }
}

data class ScannedPageItem(
    val id: String = java.util.UUID.randomUUID().toString(),
    val rawBitmap: Bitmap,
    val filter: ScanFilterPreset = ScanFilterPreset.ENHANCED_COLOR,
    val rotationDeg: Int = 0,
    val cropLeftPct: Float = 0.04f,
    val cropTopPct: Float = 0.04f,
    val cropRightPct: Float = 0.96f,
    val cropBottomPct: Float = 0.96f,
    val quad: DocumentQuad? = null,
    val cleanPage: Boolean = true,
    val cleanStrength: Float = 0.72f,
    val flattenPage: Boolean = false,
    val flattenStrength: Float = 0.65f,
    val removeFingers: Boolean = true,
    val autoCropConfidence: Float = 0f,
    val rawCacheKey: String? = null,
    val thumbnailBitmap: Bitmap? = null,
    val processedSignature: Int = 0,
    val cachedFingerReport: FingerRemovalReport = FingerRemovalReport(),
    val cachedDewarpStatus: DewarpStatus = DewarpStatus.NOT_REQUESTED,
    val isPendingProcessing: Boolean = false,
    val isPendingSplitRender: Boolean = false,
    val pendingSpreadHint: Pair<DocumentQuad, DocumentQuad>? = null,
) {
    fun effectiveQuad(): DocumentQuad = quad ?: DocumentQuad.fromRectPct(
        left = cropLeftPct,
        top = cropTopPct,
        right = cropRightPct,
        bottom = cropBottomPct,
    )

    /**
     * Deterministic hash of geometry & finger-removal parameters (stages 1-4):
     * perspective warp, orthogonal rotation, page flattening/dewarp, and finger removal.
     * Tone and filter edits with an identical geometry signature reuse the cached
     * post-geometry intermediate bitmap without re-running warp, dewarp, or inpainting.
     */
    fun geometrySignature(): Int {
        var h = effectiveQuad().hashCode()
        h = 31 * h + rotationDeg
        h = 31 * h + if (flattenPage) 1 else 0
        h = 31 * h + (flattenStrength * 100f).roundToInt()
        h = 31 * h + if (removeFingers) 1 else 0
        return h
    }

    /**
     * Deterministic hash of geometry + page-cleaning parameters (stages 1-5) so filter preset
     * switches with identical cleaning settings can reuse the post-clean intermediate bitmap
     * without re-running CIE LAB shadow/illumination cleaning. Whiteboard uses widened
     * board-cast neutralization thresholds in cleaning, so it hashes into its own bucket.
     */
    fun cleanSignature(): Int {
        var h = geometrySignature()
        h = 31 * h + if (cleanPage) 1 else 0
        h = 31 * h + (cleanStrength * 100f).roundToInt()
        h = 31 * h + if (filter == ScanFilterPreset.WHITEBOARD) 1 else 0
        return h
    }

    /**
     * Deterministic hash of all image-processing parameters (geometry + tone/filter)
     * so Studio and PDF export can reuse the already-processed page bitmap without reprocessing.
     */
    fun processingSignature(): Int {
        var h = cleanSignature()
        h = 31 * h + filter.ordinal
        return h
    }

    fun displayThumbnail(): Bitmap = thumbnailBitmap ?: rawBitmap
}

internal const val SCANNER_PREVIEW_RAW_MAX_LONG_EDGE = 1600
internal const val SCANNER_EXPORT_RAW_MAX_LONG_EDGE = 2800
private const val SCANNER_MEM_CACHE_MIN_KB = 32 * 1024
private const val SCANNER_MEM_CACHE_MAX_KB = 48 * 1024
private const val SCANNER_PENDING_WRITE_MIN_BYTES = 2L * 1024L * 1024L
private const val SCANNER_PENDING_WRITE_MAX_BYTES = 24L * 1024L * 1024L
private const val SCANNER_DEFAULT_MAX_PENDING_DISK_WRITE_ENTRIES = 8
private const val ORPHAN_SCAN_DIR_MAX_AGE_MS = 2L * 60L * 60L * 1000L

internal fun computeScannerCacheBudgetKb(
    maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
): Int {
    val eighthHeapKb = ((maxHeapBytes / 8L) / 1024L)
        .coerceIn(0L, Int.MAX_VALUE.toLong())
        .toInt()
    return eighthHeapKb.coerceIn(SCANNER_MEM_CACHE_MIN_KB, SCANNER_MEM_CACHE_MAX_KB)
}

internal fun computeScannerPendingWriteBudgetBytes(maxMemoryCacheKb: Int): Long {
    val halfMemCacheBytes = (maxMemoryCacheKb.toLong().coerceAtLeast(1L) * 1024L) / 2L
    return halfMemCacheBytes.coerceIn(SCANNER_PENDING_WRITE_MIN_BYTES, SCANNER_PENDING_WRITE_MAX_BYTES)
}

enum class DewarpStatus {
    NOT_REQUESTED,
    PENDING,
    APPLIED,
    ALREADY_FLAT,
    UNAVAILABLE,
}

internal data class GeometryStageMetadata(
    val fingerReport: FingerRemovalReport = FingerRemovalReport(),
    val dewarpStatus: DewarpStatus = DewarpStatus.NOT_REQUESTED,
)

internal data class PendingCaptureUserOverrides(
    val filter: ScanFilterPreset? = null,
    val cleanPage: Boolean? = null,
    val cleanStrength: Float? = null,
    val flattenPage: Boolean? = null,
    val flattenStrength: Float? = null,
    val removeFingers: Boolean? = null,
    val rotationDeg: Int? = null,
) {
    fun hasAny(): Boolean =
        filter != null ||
            cleanPage != null ||
            cleanStrength != null ||
            flattenPage != null ||
            flattenStrength != null ||
            removeFingers != null ||
            rotationDeg != null

    fun recordDiff(before: ScannedPageItem, after: ScannedPageItem): PendingCaptureUserOverrides = copy(
        filter = if (after.filter != before.filter) after.filter else filter,
        cleanPage = if (after.cleanPage != before.cleanPage) after.cleanPage else cleanPage,
        cleanStrength = if (after.cleanStrength != before.cleanStrength) after.cleanStrength else cleanStrength,
        flattenPage = if (after.flattenPage != before.flattenPage) after.flattenPage else flattenPage,
        flattenStrength = if (after.flattenStrength != before.flattenStrength) after.flattenStrength else flattenStrength,
        removeFingers = if (after.removeFingers != before.removeFingers) after.removeFingers else removeFingers,
        rotationDeg = if (after.rotationDeg != before.rotationDeg) after.rotationDeg else rotationDeg,
    )

    fun applyTo(item: ScannedPageItem): ScannedPageItem {
        val merged = item.copy(
            filter = filter ?: item.filter,
            cleanPage = cleanPage ?: item.cleanPage,
            cleanStrength = cleanStrength ?: item.cleanStrength,
            flattenPage = flattenPage ?: item.flattenPage,
            flattenStrength = flattenStrength ?: item.flattenStrength,
            removeFingers = removeFingers ?: item.removeFingers,
            rotationDeg = rotationDeg ?: item.rotationDeg,
            isPendingProcessing = false,
        )
        return if (merged.processingSignature() != item.processingSignature()) {
            merged.copy(processedSignature = 0)
        } else {
            merged
        }
    }
}

internal fun mergePendingCaptureResults(
    detectedItems: List<ScannedPageItem>,
    overrides: PendingCaptureUserOverrides?,
): List<ScannedPageItem> {
    if (overrides == null || !overrides.hasAny()) return detectedItems
    return detectedItems.map { overrides.applyTo(it) }
}

private val SCANNER_TEARDOWN_THREAD_ID = AtomicInteger(0)
private val SCANNER_TEARDOWN_EXECUTOR: Executor = Executors.newCachedThreadPool { runnable ->
    Thread(runnable, "mattar-scanner-teardown-${SCANNER_TEARDOWN_THREAD_ID.incrementAndGet()}").apply {
        isDaemon = true
    }
}

private fun isAndroidMainThread(): Boolean {
    return runCatching {
        Looper.getMainLooper()?.thread === Thread.currentThread()
    }.getOrDefault(false)
}

/**
 * Session-scoped disk + bounded in-memory LRU cache for raw, geometry-stage, post-clean,
 * and processed scan bitmaps. Persists upright captures to disk at export resolution
 * ([SCANNER_EXPORT_RAW_MAX_LONG_EDGE]), caches interactive Studio raw bitmaps at a
 * [SCANNER_PREVIEW_RAW_MAX_LONG_EDGE] preview tier under distinct keys, keeps export
 * decoding disk-backed without polluting [memCache], decouples stage disk spills onto a
 * coalescing single-threaded background writer with an in-memory file index, and
 * automatically prunes superseded processed files and stale geometry intermediates.
 */
internal class ScannerPageCache(
    private val cacheDir: File,
    private val maxGeometryDiskEntries: Int = 4,
    internal val maxMemoryCacheKb: Int = computeScannerCacheBudgetKb(),
    internal val maxPendingDiskWriteBytes: Long = computeScannerPendingWriteBudgetBytes(maxMemoryCacheKb),
    internal val maxPendingDiskWriteEntries: Int = SCANNER_DEFAULT_MAX_PENDING_DISK_WRITE_ENTRIES,
    private val diskWriteCompressor: (Bitmap, Int, OutputStream) -> Boolean = { bitmap, quality, out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
    },
    private val rawJpegWriter: (File, ByteArray) -> Unit = { file, bytes ->
        FileOutputStream(file).use { out -> out.write(bytes) }
    },
    private val isMainThreadCheck: () -> Boolean = ::isAndroidMainThread,
    private val isMainThread: () -> Boolean = ::isAndroidMainThread,
    private val cleanupExecutor: Executor = SCANNER_TEARDOWN_EXECUTOR,
    private val rawDirOverride: File? = null,
) {
    internal data class RawCaptureMetadata(
        val fallbackRotationDegrees: Int = 0,
        val cropRect: Rect? = null,
        val srcWidth: Int = 0,
        val srcHeight: Int = 0,
    )

    private class PendingRawJpegWrite(
        val rawKey: String,
        val bytes: ByteArray,
        val metadata: RawCaptureMetadata,
        @Volatile var cancelled: Boolean = false,
    ) {
        val byteCount: Long get() = bytes.size.toLong().coerceAtLeast(1L)
    }

    private enum class DiskWriteKind { GEOMETRY, PROCESSED }

    private data class StageBucketKey(
        val pageId: String,
        val maxLongEdge: Int,
    )

    private data class GeomDiskEntry(
        val bucket: StageBucketKey,
        val file: File,
    )

    private class PendingDiskWrite(
        val kind: DiskWriteKind,
        val pageId: String,
        val maxLongEdge: Int,
        val sig: Int,
        val bitmap: Bitmap,
        val byteCount: Long,
        var recycleAfterWrite: Boolean,
    )

    private val sessionDir = File(cacheDir, "mattar_scan_${System.currentTimeMillis()}_${System.nanoTime()}").apply { mkdirs() }
    private val rawDir: File = (rawDirOverride ?: sessionDir).apply { mkdirs() }
    private val activeExports = AtomicInteger(0)
    private val clearRequested = AtomicBoolean(false)
    private val prunePending = AtomicBoolean(false)
    private val lifecycleLock = Any()
    private var clearDispatched = false
    private val clearDoneLatch = CountDownLatch(1)
    private val diskLock = Any()
    private val writeLock = ReentrantLock()
    private val writeSpaceAvailable = writeLock.newCondition()
    private val rawWriteDrained = writeLock.newCondition()
    private val activeProcSigByPage = HashMap<StageBucketKey, Int>()
    private val activeGeomSigByPage = HashMap<StageBucketKey, Int>()
    private val activeCleanSigByPage = HashMap<StageBucketKey, Int>()
    private val procDiskFilesByPage = HashMap<StageBucketKey, MutableList<File>>()
    private val geomDiskFilesByPage = HashMap<StageBucketKey, MutableList<File>>()
    private val geomDiskLru = LinkedHashMap<String, GeomDiskEntry>(16, 0.75f, true)
    private val geomMetadata = ConcurrentHashMap<String, GeometryStageMetadata>()
    private val cleanMetadata = ConcurrentHashMap<String, GeometryStageMetadata>()
    private val rawMetadata = ConcurrentHashMap<String, RawCaptureMetadata>()
    private val pendingRawWrites = LinkedHashMap<String, PendingRawJpegWrite>()
    private val inFlightRawWrites = ArrayList<PendingRawJpegWrite>(2)
    private var pendingRawWriteBytes = 0L
    private var peakPendingRawWriteBytes = 0L
    private val pendingWrites = LinkedHashMap<String, PendingDiskWrite>()
    private val inFlightWrites = ArrayList<PendingDiskWrite>(2)
    private var pendingWriteBytes = 0L
    private var reservedWriteBytes = 0L
    private var reservedWriteEntries = 0
    private var peakPendingWriteBytes = 0L
    private var writerScheduled = false
    private val diskWriterExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mattar-scanner-disk-cache").apply { isDaemon = true }
    }
    private val memCache = object : LruCache<String, Bitmap>(maxMemoryCacheKb) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    init {
        activeSessionDirPaths.add(sessionDirKey(sessionDir))
        if (rawDirOverride != null) {
            activeSessionDirPaths.add(sessionDirKey(rawDir))
        }
        runCatching {
            diskWriterExecutor.execute { sweepOrphanedScanDirs() }
        }
    }

    private fun sweepOrphanedScanDirs() {
        val cutoffMs = System.currentTimeMillis() - ORPHAN_SCAN_DIR_MAX_AGE_MS
        val candidates = cacheDir.listFiles { file ->
            file.isDirectory &&
                file.name.startsWith("mattar_scan_") &&
                file.name != sessionDir.name &&
                file.lastModified() < cutoffMs
        } ?: return
        for (dir in candidates) {
            if (clearRequested.get()) break
            runCatching { dir.deleteRecursively() }
        }
    }

    private fun rawFile(rawKey: String) = File(rawDir, "raw_$rawKey.jpg")

    private fun procFile(
        pageId: String,
        sig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ) = File(sessionDir, "proc_${pageId}_${maxLongEdge}_$sig.jpg")

    private fun procMemKey(
        pageId: String,
        sig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ) = "proc:$pageId:$maxLongEdge:$sig"

    private fun rawPreviewMemKey(rawKey: String, maxLongEdge: Int) = "raw_preview:$rawKey:$maxLongEdge"

    private fun rawFullMemKey(rawKey: String) = "raw_full:$rawKey"

    private fun geomFile(
        pageId: String,
        geomSig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ) = File(sessionDir, "geom_${pageId}_${maxLongEdge}_$geomSig.jpg")

    private fun geomKey(
        pageId: String,
        geomSig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ) = "geom:$pageId:$maxLongEdge:$geomSig"

    private fun cleanKey(
        pageId: String,
        cleanSig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ) = "clean:$pageId:$maxLongEdge:$cleanSig"

    private fun pendingWriteKey(
        kind: DiskWriteKind,
        pageId: String,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ) = "${kind.name}:$pageId:$maxLongEdge"

    internal fun sessionDirForTest(): File = sessionDir

    internal fun peakPendingWriteBytesForTest(): Long = writeLock.withLock { peakPendingWriteBytes }

    internal fun pendingWriteCountForTest(): Int = writeLock.withLock { pendingWrites.size }

    internal fun peakPendingRawWriteBytesForTest(): Long = writeLock.withLock { peakPendingRawWriteBytes }

    internal fun pendingRawWriteCountForTest(): Int = writeLock.withLock {
        pendingRawWrites.size + inFlightRawWrites.size
    }

    internal fun indexedGeomDiskCountForTest(): Int = synchronized(diskLock) { geomDiskLru.size }

    internal fun indexedProcDiskCountForTest(
        pageId: String,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ): Int = synchronized(diskLock) {
        procDiskFilesByPage[StageBucketKey(pageId, maxLongEdge)]?.size ?: 0
    }

    /**
     * Waits until all currently queued background disk spill writes have completed.
     */
    internal fun awaitDiskWritesForTest(timeoutMs: Long = 5_000L) {
        val latch = CountDownLatch(1)
        val submitted = runCatching {
            diskWriterExecutor.execute { latch.countDown() }
            true
        }.getOrDefault(false)
        if (submitted) {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        }
    }

    internal fun awaitClearForTest(timeoutMs: Long = 5_000L): Boolean =
        clearDoneLatch.await(timeoutMs, TimeUnit.MILLISECONDS)

    fun rawFileForKey(rawKey: String): File = rawFile(rawKey)

    /**
     * Stages raw encoded bytes directly into the disk-backed raw file for [rawKey] via [writer]
     * (e.g., single-pass gallery URI copy + 480 px thumbnail decode) without allocating a full
     * `ARGB_8888` bitmap or re-encoding JPEG bytes.
     */
    fun stageRawFile(rawKey: String, writer: (File) -> Bitmap?): Bitmap? {
        if (clearRequested.get()) return null
        cancelPendingRawWrite(rawKey)
        val target = rawFile(rawKey)
        val previewThumb = runCatching { writer(target) }.getOrNull()
        if (previewThumb == null || previewThumb.isRecycled || clearRequested.get() || !target.exists() || target.length() <= 0L) {
            runCatching { target.delete() }
            if (previewThumb != null && !previewThumb.isRecycled) {
                previewThumb.recycle()
            }
            return null
        }
        rawMetadata.remove(rawKey)
        return previewThumb
    }

    private fun cancelPendingRawWrite(rawKey: String) {
        writeLock.withLock {
            val removed = pendingRawWrites.remove(rawKey)
            if (removed != null) {
                removed.cancelled = true
                pendingRawWriteBytes = (pendingRawWriteBytes - removed.byteCount).coerceAtLeast(0L)
                writeSpaceAvailable.signalAll()
            }
            inFlightRawWrites.forEach { w ->
                if (w.rawKey == rawKey) {
                    w.cancelled = true
                }
            }
            if (pendingRawWrites.isEmpty() && inFlightRawWrites.isEmpty()) {
                rawWriteDrained.signalAll()
            }
        }
    }

    private fun canFitRawLocked(rawKey: String, byteCount: Long): Boolean {
        val existingBytes = pendingRawWrites[rawKey]?.byteCount ?: 0L
        val deltaEntries = if (pendingRawWrites.containsKey(rawKey)) 0 else 1
        val projectedBytes = pendingRawWriteBytes - existingBytes + byteCount
        val projectedEntries = pendingRawWrites.size + deltaEntries
        return projectedBytes <= maxPendingDiskWriteBytes &&
            projectedEntries <= maxPendingDiskWriteEntries
    }

    private fun findPendingOrInFlightRawJpeg(rawKey: String): PendingRawJpegWrite? = writeLock.withLock {
        pendingRawWrites[rawKey]?.takeIf { !it.cancelled }
            ?: inFlightRawWrites.lastOrNull { it.rawKey == rawKey && !it.cancelled }
    }

    /**
     * Enqueues raw CameraX JPEG bytes for bounded asynchronous disk persistence while immediately
     * exposing them for read-your-writes lookup in [getRaw] and [decodeRawForExport].
     *
     * Never blocks the main thread; applies backpressure on background workers when the raw write
     * byte or entry budget is saturated.
     */
    fun enqueueRawJpegBytes(
        rawKey: String,
        bytes: ByteArray,
        fallbackRotationDegrees: Int = 0,
        cropRect: Rect? = null,
        srcWidth: Int = 0,
        srcHeight: Int = 0,
    ): Boolean {
        if (clearRequested.get() || bytes.isEmpty()) return false
        val meta = RawCaptureMetadata(
            fallbackRotationDegrees = fallbackRotationDegrees,
            cropRect = cropRect?.let { Rect(it) },
            srcWidth = srcWidth,
            srcHeight = srcHeight,
        )
        val newWrite = PendingRawJpegWrite(
            rawKey = rawKey,
            bytes = bytes,
            metadata = meta,
        )
        val byteCount = newWrite.byteCount
        val onMainThread = isMainThreadCheck()

        if (byteCount > maxPendingDiskWriteBytes) {
            if (onMainThread) return false
            val registered = writeLock.withLock {
                if (clearRequested.get()) {
                    false
                } else {
                    val superseded = pendingRawWrites.remove(rawKey)
                    if (superseded != null) {
                        superseded.cancelled = true
                        pendingRawWriteBytes = (pendingRawWriteBytes - superseded.byteCount).coerceAtLeast(0L)
                    }
                    inFlightRawWrites.forEach { if (it.rawKey == rawKey) it.cancelled = true }
                    rawMetadata[rawKey] = meta
                    inFlightRawWrites.add(newWrite)
                    true
                }
            }
            if (!registered) return false
            return executeRawDiskWrite(newWrite)
        }

        var shouldSchedule = false
        val enqueued = writeLock.withLock {
            if (clearRequested.get()) {
                false
            } else if (onMainThread && !canFitRawLocked(rawKey, byteCount)) {
                false
            } else {
                while (!clearRequested.get() && !canFitRawLocked(rawKey, byteCount)) {
                    try {
                        writeSpaceAvailable.await()
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
                if (clearRequested.get()) {
                    false
                } else {
                    val superseded = pendingRawWrites.put(rawKey, newWrite)
                    if (superseded != null) {
                        superseded.cancelled = true
                        pendingRawWriteBytes = (pendingRawWriteBytes - superseded.byteCount).coerceAtLeast(0L)
                    }
                    inFlightRawWrites.forEach { if (it.rawKey == rawKey) it.cancelled = true }
                    pendingRawWriteBytes += byteCount
                    if (pendingRawWriteBytes > peakPendingRawWriteBytes) {
                        peakPendingRawWriteBytes = pendingRawWriteBytes
                    }
                    rawMetadata[rawKey] = meta
                    if (!writerScheduled) {
                        writerScheduled = true
                        shouldSchedule = true
                    }
                    true
                }
            }
        }
        if (!enqueued) return false

        if (shouldSchedule) {
            val submitted = runCatching {
                diskWriterExecutor.execute { drainPendingDiskWrites() }
                true
            }.getOrDefault(false)
            if (!submitted) {
                writeLock.withLock {
                    writerScheduled = false
                    writeSpaceAvailable.signalAll()
                    rawWriteDrained.signalAll()
                }
            }
        }
        return true
    }

    /**
     * Waits for queued/in-flight async raw JPEG writes to flush to disk. Safe no-op on the main
     * thread or when no raw writes are pending.
     */
    fun flushPendingRawWrites(timeoutMs: Long = 10_000L): Boolean {
        if (isMainThreadCheck()) return false
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0L))
        return writeLock.withLock {
            while (!clearRequested.get() && (pendingRawWrites.isNotEmpty() || inFlightRawWrites.isNotEmpty())) {
                val remaining = deadlineNanos - System.nanoTime()
                if (remaining <= 0L) return@withLock false
                try {
                    rawWriteDrained.awaitNanos(remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@withLock false
                }
            }
            pendingRawWrites.isEmpty() && inFlightRawWrites.isEmpty()
        }
    }

    fun awaitPendingRawWrites(timeoutMs: Long = 5_000L): Boolean = flushPendingRawWrites(timeoutMs)

    private fun executeRawDiskWrite(write: PendingRawJpegWrite): Boolean {
        return try {
            if (clearRequested.get() || write.cancelled) return false
            val target = rawFile(write.rawKey)
            val tmpFile = File(target.parentFile ?: rawDir, "${target.name}.${System.nanoTime()}.tmp")
            val published = runCatching {
                if (clearRequested.get() || write.cancelled) return@runCatching false
                rawJpegWriter(tmpFile, write.bytes)
                if (clearRequested.get() || write.cancelled || !tmpFile.exists() || tmpFile.length() <= 0L) {
                    runCatching { tmpFile.delete() }
                    return@runCatching false
                }
                target.delete()
                val moved = if (tmpFile.renameTo(target)) {
                    true
                } else {
                    runCatching {
                        tmpFile.copyTo(target, overwrite = true)
                        true
                    }.getOrDefault(false).also {
                        runCatching { tmpFile.delete() }
                    }
                }
                if (!moved || clearRequested.get() || write.cancelled || !target.exists() || target.length() <= 0L) {
                    runCatching { tmpFile.delete() }
                    if (clearRequested.get()) {
                        runCatching { target.delete() }
                    }
                    false
                } else {
                    true
                }
            }.getOrElse {
                runCatching { tmpFile.delete() }
                false
            }
            published
        } finally {
            writeLock.withLock {
                inFlightRawWrites.removeAll { it === write }
                writeSpaceAvailable.signalAll()
                if (pendingRawWrites.isEmpty() && inFlightRawWrites.isEmpty()) {
                    rawWriteDrained.signalAll()
                }
            }
        }
    }

    /**
     * Persists raw CameraX JPEG bytes directly to disk without re-encoding a decoded bitmap,
     * while recording sensor rotation and [cropRect] metadata so later [getRaw] and
     * [decodeRawForExport] calls match the captured viewport.
     */
    fun saveRawJpegBytes(
        rawKey: String,
        bytes: ByteArray,
        fallbackRotationDegrees: Int = 0,
        cropRect: Rect? = null,
        srcWidth: Int = 0,
        srcHeight: Int = 0,
    ): Boolean {
        if (clearRequested.get() || bytes.isEmpty()) return false
        cancelPendingRawWrite(rawKey)
        return runCatching {
            val f = rawFile(rawKey)
            rawJpegWriter(f, bytes)
            if (clearRequested.get() || !f.exists() || f.length() <= 0L) {
                return@runCatching false
            }
            rawMetadata[rawKey] = RawCaptureMetadata(
                fallbackRotationDegrees = fallbackRotationDegrees,
                cropRect = cropRect?.let { Rect(it) },
                srcWidth = srcWidth,
                srcHeight = srcHeight,
            )
            true
        }.getOrDefault(false)
    }

    fun cacheRawInMemory(rawKey: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            memCache.put(rawFullMemKey(rawKey), bitmap)
        }
    }

    fun cacheRawPreview(
        rawKey: String,
        sourceBitmap: Bitmap,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ): Bitmap {
        if (sourceBitmap.isRecycled) return sourceBitmap
        val preview = scaleBitmapDownToMaxLongEdge(sourceBitmap, maxLongEdge)
        memCache.put(rawPreviewMemKey(rawKey, maxLongEdge), preview)
        return preview
    }

    fun saveRaw(rawKey: String, bitmap: Bitmap, keepInMemCache: Boolean = false): Boolean {
        if (keepInMemCache && !bitmap.isRecycled) {
            memCache.put(rawFullMemKey(rawKey), bitmap)
        }
        if (clearRequested.get() || bitmap.isRecycled) return false
        cancelPendingRawWrite(rawKey)
        return runCatching {
            val f = rawFile(rawKey)
            val compressed = FileOutputStream(f).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            val ok = compressed && f.exists() && f.length() > 0L
            if (ok) {
                rawMetadata.remove(rawKey)
            }
            ok
        }.getOrDefault(false)
    }

    internal fun getRawPreviewMemOnly(
        rawKey: String,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ): Bitmap? = memCache.get(rawPreviewMemKey(rawKey, maxLongEdge))?.takeIf { !it.isRecycled }

    internal fun getRawFullMemOnly(rawKey: String): Bitmap? =
        memCache.get(rawFullMemKey(rawKey))?.takeIf { !it.isRecycled }

    fun getRaw(
        item: ScannedPageItem,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
        insertIntoMemCache: Boolean = true,
    ): Bitmap = getRawWithOwnership(
        item = item,
        maxLongEdge = maxLongEdge,
        insertIntoMemCache = insertIntoMemCache,
    ).first

    internal fun getRawWithOwnership(
        item: ScannedPageItem,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
        insertIntoMemCache: Boolean = true,
    ): Pair<Bitmap, Boolean> {
        val key = item.rawCacheKey ?: return item.rawBitmap to false
        val memKey = rawPreviewMemKey(key, maxLongEdge)
        memCache.get(memKey)?.takeIf { !it.isRecycled }?.let { return it to false }
        findPendingOrInFlightRawJpeg(key)?.let { pending ->
            val decoded = decodeUprightBitmapFromBytes(
                bytes = pending.bytes,
                maxLongEdge = maxLongEdge,
                fallbackRotationDegrees = pending.metadata.fallbackRotationDegrees,
                cropRect = pending.metadata.cropRect,
                srcWidth = pending.metadata.srcWidth,
                srcHeight = pending.metadata.srcHeight,
            )
            if (decoded != null) {
                if (insertIntoMemCache) {
                    memCache.put(memKey, decoded)
                    return decoded to false
                }
                return decoded to true
            }
        }
        val f = rawFile(key)
        if (f.exists()) {
            val meta = rawMetadata[key]
            val decoded = decodeUprightBitmap(
                file = f,
                maxLongEdge = maxLongEdge,
                fallbackRotationDegrees = meta?.fallbackRotationDegrees ?: 0,
                cropRect = meta?.cropRect,
                srcWidth = meta?.srcWidth ?: 0,
                srcHeight = meta?.srcHeight ?: 0,
            )
            if (decoded != null) {
                if (insertIntoMemCache) {
                    memCache.put(memKey, decoded)
                    return decoded to false
                }
                return decoded to true
            }
        }
        memCache.get(rawFullMemKey(key))?.takeIf { !it.isRecycled }?.let { return it to false }
        return item.rawBitmap to false
    }

    /**
     * Decodes the raw page capture directly from pending raw write bytes or disk without
     * inserting into [memCache], returning `(bitmap, shouldRecycle)` so PDF export holds at
     * most one export-tier bitmap in RAM.
     */
    fun decodeRawForExport(
        item: ScannedPageItem,
        maxLongEdge: Int = SCANNER_EXPORT_RAW_MAX_LONG_EDGE,
    ): Pair<Bitmap, Boolean> {
        val key = item.rawCacheKey
        if (key != null) {
            findPendingOrInFlightRawJpeg(key)?.let { pending ->
                val decoded = decodeUprightBitmapFromBytes(
                    bytes = pending.bytes,
                    maxLongEdge = maxLongEdge,
                    fallbackRotationDegrees = pending.metadata.fallbackRotationDegrees,
                    cropRect = pending.metadata.cropRect,
                    srcWidth = pending.metadata.srcWidth,
                    srcHeight = pending.metadata.srcHeight,
                )
                if (decoded != null) {
                    return decoded to true
                }
            }
            val f = rawFile(key)
            if (f.exists()) {
                val meta = rawMetadata[key]
                val decoded = decodeUprightBitmap(
                    file = f,
                    maxLongEdge = maxLongEdge,
                    fallbackRotationDegrees = meta?.fallbackRotationDegrees ?: 0,
                    cropRect = meta?.cropRect,
                    srcWidth = meta?.srcWidth ?: 0,
                    srcHeight = meta?.srcHeight ?: 0,
                )
                if (decoded != null) {
                    return decoded to true
                }
            }
            memCache.get(rawFullMemKey(key))?.takeIf { !it.isRecycled }?.let { return it to false }
            memCache.get(rawPreviewMemKey(key, SCANNER_PREVIEW_RAW_MAX_LONG_EDGE))
                ?.takeIf { !it.isRecycled }
                ?.let { return it to false }
        }
        return item.rawBitmap to false
    }

    private fun canFitLocked(key: String, byteCount: Long): Boolean {
        val existing = pendingWrites[key]
        val existingBytes = existing?.byteCount ?: 0L
        val deltaEntries = if (existing == null) 1 else 0
        val projectedBytes = pendingWriteBytes + reservedWriteBytes - existingBytes + byteCount
        val projectedEntries = pendingWrites.size + reservedWriteEntries + deltaEntries
        return projectedBytes <= maxPendingDiskWriteBytes &&
            projectedEntries <= maxPendingDiskWriteEntries
    }

    private fun evictToFitLocked(
        key: String,
        byteCount: Long,
        bitmapsToRecycle: MutableList<Bitmap>,
    ): Boolean {
        val iter = pendingWrites.entries.iterator()
        while (!canFitLocked(key, byteCount) && iter.hasNext()) {
            val oldest = iter.next()
            if (oldest.key == key) continue
            iter.remove()
            pendingWriteBytes = (pendingWriteBytes - oldest.value.byteCount).coerceAtLeast(0L)
            if (oldest.value.recycleAfterWrite && !oldest.value.bitmap.isRecycled) {
                bitmapsToRecycle.add(oldest.value.bitmap)
            }
        }
        if (bitmapsToRecycle.isNotEmpty()) {
            writeSpaceAvailable.signalAll()
        }
        return canFitLocked(key, byteCount)
    }

    private fun waitForOrMakeSpaceLocked(
        key: String,
        byteCount: Long,
        onMainThread: Boolean,
        bitmap: Bitmap,
        bitmapsToRecycle: MutableList<Bitmap>,
    ): Boolean {
        if (clearRequested.get() || bitmap.isRecycled) return false
        if (onMainThread) {
            return canFitLocked(key, byteCount) || evictToFitLocked(key, byteCount, bitmapsToRecycle)
        }
        while (!clearRequested.get() && !bitmap.isRecycled && !canFitLocked(key, byteCount)) {
            try {
                writeSpaceAvailable.await()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return !clearRequested.get() && !bitmap.isRecycled
    }

    private fun commitPendingWriteLocked(
        key: String,
        newWrite: PendingDiskWrite,
        bitmapsToRecycle: MutableList<Bitmap>,
    ): Boolean {
        val superseded = pendingWrites.put(key, newWrite)
        if (superseded != null) {
            pendingWriteBytes = (pendingWriteBytes - superseded.byteCount).coerceAtLeast(0L)
            if (superseded.recycleAfterWrite && !superseded.bitmap.isRecycled) {
                bitmapsToRecycle.add(superseded.bitmap)
            }
        }
        pendingWriteBytes += newWrite.byteCount
        if (pendingWriteBytes > peakPendingWriteBytes) {
            peakPendingWriteBytes = pendingWriteBytes
        }
        return if (!writerScheduled) {
            writerScheduled = true
            true
        } else {
            false
        }
    }

    private fun findPendingOrInFlightBitmap(
        kind: DiskWriteKind,
        pageId: String,
        sig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ): Bitmap? {
        val key = pendingWriteKey(kind, pageId, maxLongEdge)
        return writeLock.withLock {
            val candidate = pendingWrites[key]?.takeIf { it.sig == sig && it.maxLongEdge == maxLongEdge }
                ?: inFlightWrites.lastOrNull {
                    it.kind == kind && it.pageId == pageId && it.maxLongEdge == maxLongEdge && it.sig == sig
                }
            if (candidate != null && !candidate.bitmap.isRecycled) {
                // Transfer ownership away from background writer so post-write cleanup cannot
                // recycle a bitmap that has been handed back to a reader.
                candidate.recycleAfterWrite = false
                candidate.bitmap
            } else {
                null
            }
        }
    }

    private fun enqueueDiskWrite(
        kind: DiskWriteKind,
        pageId: String,
        maxLongEdge: Int,
        sig: Int,
        bitmap: Bitmap,
        keepInMemCache: Boolean,
    ) {
        if (clearRequested.get() || bitmap.isRecycled) return
        val estimatedBytes = runCatching { bitmap.allocationByteCount.toLong() }
            .getOrDefault(0L)
            .coerceAtLeast(1L)
        val key = pendingWriteKey(kind, pageId, maxLongEdge)
        val onMainThread = isMainThreadCheck()

        if (!onMainThread && estimatedBytes > maxPendingDiskWriteBytes) {
            // Single bitmap exceeds the queue byte budget: write synchronously on the caller's
            // background thread without allocating an extra copy.
            val syncWrite = PendingDiskWrite(
                kind = kind,
                pageId = pageId,
                maxLongEdge = maxLongEdge,
                sig = sig,
                bitmap = bitmap,
                byteCount = estimatedBytes,
                recycleAfterWrite = false,
            )
            val registered = writeLock.withLock {
                if (clearRequested.get() || bitmap.isRecycled) {
                    false
                } else {
                    inFlightWrites.add(syncWrite)
                    true
                }
            }
            if (registered) {
                executeDiskWrite(syncWrite)
            }
            return
        }

        if (onMainThread && estimatedBytes > maxPendingDiskWriteBytes) {
            return
        }

        val bitmapsToRecycle = mutableListOf<Bitmap>()
        var shouldSchedule = false

        if (keepInMemCache) {
            writeLock.withLock {
                if (waitForOrMakeSpaceLocked(key, estimatedBytes, onMainThread, bitmap, bitmapsToRecycle)) {
                    val newWrite = PendingDiskWrite(
                        kind = kind,
                        pageId = pageId,
                        maxLongEdge = maxLongEdge,
                        sig = sig,
                        bitmap = bitmap,
                        byteCount = estimatedBytes,
                        recycleAfterWrite = false,
                    )
                    shouldSchedule = commitPendingWriteLocked(key, newWrite, bitmapsToRecycle)
                }
            }
        } else {
            while (true) {
                var reserveBytes = 0L
                var reserveEntries = 0
                val canProceed = writeLock.withLock {
                    if (!waitForOrMakeSpaceLocked(key, estimatedBytes, onMainThread, bitmap, bitmapsToRecycle)) {
                        false
                    } else {
                        val existing = pendingWrites[key]
                        reserveBytes = (estimatedBytes - (existing?.byteCount ?: 0L)).coerceAtLeast(0L)
                        reserveEntries = if (existing == null) 1 else 0
                        reservedWriteBytes += reserveBytes
                        reservedWriteEntries += reserveEntries
                        true
                    }
                }
                if (!canProceed) break

                val copy = runCatching {
                    if (clearRequested.get() || bitmap.isRecycled) {
                        null
                    } else {
                        bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    }
                }.getOrNull()

                var retry = false
                writeLock.withLock {
                    reservedWriteBytes = (reservedWriteBytes - reserveBytes).coerceAtLeast(0L)
                    reservedWriteEntries = (reservedWriteEntries - reserveEntries).coerceAtLeast(0)
                    if (copy == null || copy.isRecycled || clearRequested.get()) {
                        if (copy != null && !copy.isRecycled) {
                            bitmapsToRecycle.add(copy)
                        }
                        writeSpaceAvailable.signalAll()
                    } else {
                        val actualBytes = runCatching { copy.allocationByteCount.toLong() }
                            .getOrDefault(estimatedBytes)
                            .coerceAtLeast(1L)
                        if (actualBytes > maxPendingDiskWriteBytes) {
                            bitmapsToRecycle.add(copy)
                            writeSpaceAvailable.signalAll()
                        } else if (
                            canFitLocked(key, actualBytes) ||
                            (onMainThread && evictToFitLocked(key, actualBytes, bitmapsToRecycle))
                        ) {
                            val newWrite = PendingDiskWrite(
                                kind = kind,
                                pageId = pageId,
                                maxLongEdge = maxLongEdge,
                                sig = sig,
                                bitmap = copy,
                                byteCount = actualBytes,
                                recycleAfterWrite = true,
                            )
                            shouldSchedule = commitPendingWriteLocked(key, newWrite, bitmapsToRecycle)
                        } else {
                            bitmapsToRecycle.add(copy)
                            writeSpaceAvailable.signalAll()
                            retry = true
                        }
                    }
                }
                if (bitmapsToRecycle.isNotEmpty()) {
                    bitmapsToRecycle.forEach { if (!it.isRecycled) it.recycle() }
                    bitmapsToRecycle.clear()
                }
                if (!retry) break
            }
        }

        if (bitmapsToRecycle.isNotEmpty()) {
            bitmapsToRecycle.forEach { if (!it.isRecycled) it.recycle() }
        }

        if (shouldSchedule) {
            val submitted = runCatching {
                diskWriterExecutor.execute { drainPendingDiskWrites() }
                true
            }.getOrDefault(false)
            if (!submitted) {
                writeLock.withLock {
                    writerScheduled = false
                    writeSpaceAvailable.signalAll()
                }
            }
        }
    }

    private fun drainPendingDiskWrites() {
        while (true) {
            val droppedToRecycle = mutableListOf<Bitmap>()
            var nextRaw: PendingRawJpegWrite? = null
            var nextBitmapWrite: PendingDiskWrite? = null
            writeLock.withLock {
                if (clearRequested.get()) {
                    pendingRawWrites.values.forEach { it.cancelled = true }
                    pendingRawWrites.clear()
                    pendingRawWriteBytes = 0L
                    pendingWrites.values.forEach { w ->
                        if (w.recycleAfterWrite && !w.bitmap.isRecycled) {
                            droppedToRecycle.add(w.bitmap)
                        }
                    }
                    pendingWrites.clear()
                    pendingWriteBytes = 0L
                    writerScheduled = false
                    writeSpaceAvailable.signalAll()
                    rawWriteDrained.signalAll()
                } else {
                    val rawIter = pendingRawWrites.entries.iterator()
                    if (rawIter.hasNext()) {
                        val rawEntry = rawIter.next()
                        rawIter.remove()
                        pendingRawWriteBytes = (pendingRawWriteBytes - rawEntry.value.byteCount).coerceAtLeast(0L)
                        inFlightRawWrites.add(rawEntry.value)
                        writeSpaceAvailable.signalAll()
                        nextRaw = rawEntry.value
                    } else {
                        val iter = pendingWrites.entries.iterator()
                        if (!iter.hasNext()) {
                            writerScheduled = false
                            writeSpaceAvailable.signalAll()
                            if (inFlightRawWrites.isEmpty()) {
                                rawWriteDrained.signalAll()
                            }
                        } else {
                            val entry = iter.next()
                            iter.remove()
                            pendingWriteBytes = (pendingWriteBytes - entry.value.byteCount).coerceAtLeast(0L)
                            inFlightWrites.add(entry.value)
                            writeSpaceAvailable.signalAll()
                            nextBitmapWrite = entry.value
                        }
                    }
                }
            }
            if (droppedToRecycle.isNotEmpty()) {
                droppedToRecycle.forEach { if (!it.isRecycled) it.recycle() }
            }
            val rawToWrite = nextRaw
            if (rawToWrite != null) {
                executeRawDiskWrite(rawToWrite)
                continue
            }
            val bmpToWrite = nextBitmapWrite ?: return
            executeDiskWrite(bmpToWrite)
        }
    }

    private fun executeDiskWrite(write: PendingDiskWrite) {
        try {
            if (clearRequested.get() || write.bitmap.isRecycled) return
            val bucket = StageBucketKey(write.pageId, write.maxLongEdge)
            val isStillActive = synchronized(diskLock) {
                when (write.kind) {
                    DiskWriteKind.GEOMETRY -> activeGeomSigByPage[bucket] == write.sig
                    DiskWriteKind.PROCESSED -> activeProcSigByPage[bucket] == write.sig
                }
            }
            if (!isStillActive) return

            val target = when (write.kind) {
                DiskWriteKind.GEOMETRY -> geomFile(write.pageId, write.sig, write.maxLongEdge)
                DiskWriteKind.PROCESSED -> procFile(write.pageId, write.sig, write.maxLongEdge)
            }
            val quality = if (write.kind == DiskWriteKind.GEOMETRY) 95 else 92
            val tmpFile = File(sessionDir, "${target.name}.${System.nanoTime()}.tmp")
            val written = runCatching {
                if (clearRequested.get() || write.bitmap.isRecycled) return@runCatching false
                val compressed = FileOutputStream(tmpFile).use { out ->
                    if (write.bitmap.isRecycled) return@use false
                    diskWriteCompressor(write.bitmap, quality, out)
                }
                if (!compressed || clearRequested.get() || !tmpFile.exists() || tmpFile.length() <= 0L) {
                    runCatching { tmpFile.delete() }
                    return@runCatching false
                }
                target.delete()
                val published = if (tmpFile.renameTo(target)) {
                    true
                } else {
                    runCatching {
                        tmpFile.copyTo(target, overwrite = true)
                        true
                    }.getOrDefault(false).also {
                        runCatching { tmpFile.delete() }
                    }
                }
                if (!published || !target.exists() || target.length() <= 0L) {
                    runCatching { tmpFile.delete() }
                    runCatching { target.delete() }
                    false
                } else {
                    true
                }
            }.getOrElse {
                runCatching { tmpFile.delete() }
                false
            }
            if (!written) return

            synchronized(diskLock) {
                if (clearRequested.get()) {
                    runCatching { target.delete() }
                    return
                }
                when (write.kind) {
                    DiskWriteKind.GEOMETRY -> {
                        val key = geomKey(write.pageId, write.sig, write.maxLongEdge)
                        geomDiskLru[key] = GeomDiskEntry(bucket = bucket, file = target)
                        val list = geomDiskFilesByPage.getOrPut(bucket) { mutableListOf() }
                        if (list.none { it.name == target.name }) {
                            list.add(target)
                        }
                        pruneGeometryDiskLocked(
                            bucket = bucket,
                            activeGeomSig = activeGeomSigByPage[bucket],
                        )
                    }
                    DiskWriteKind.PROCESSED -> {
                        val list = procDiskFilesByPage.getOrPut(bucket) { mutableListOf() }
                        if (list.none { it.name == target.name }) {
                            list.add(target)
                        }
                        val activeSig = activeProcSigByPage[bucket]
                        if (activeSig != null) {
                            pruneProcessedForPageLocked(bucket = bucket, activeSig = activeSig)
                        }
                        pruneGeometryDiskLocked(
                            bucket = bucket,
                            activeGeomSig = activeGeomSigByPage[bucket],
                        )
                    }
                }
            }
        } finally {
            val shouldRecycle = writeLock.withLock {
                inFlightWrites.removeAll { it === write }
                writeSpaceAvailable.signalAll()
                write.recycleAfterWrite
            }
            if (shouldRecycle && !write.bitmap.isRecycled) {
                write.bitmap.recycle()
            }
        }
    }

    fun saveGeometryIntermediate(
        pageId: String,
        geomSig: Int,
        bitmap: Bitmap,
        metadata: GeometryStageMetadata,
        keepInMemCache: Boolean = true,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ) {
        val bucket = StageBucketKey(pageId, maxLongEdge)
        val key = geomKey(pageId, geomSig, maxLongEdge)
        geomMetadata[key] = metadata
        val prevGeomSig = synchronized(diskLock) {
            activeGeomSigByPage.put(bucket, geomSig)
        }
        if (prevGeomSig != null && prevGeomSig != geomSig) {
            val oldKey = geomKey(pageId, prevGeomSig, maxLongEdge)
            memCache.remove(oldKey)
            geomMetadata.remove(oldKey)
            val prevCleanSig = synchronized(diskLock) { activeCleanSigByPage.remove(bucket) }
            if (prevCleanSig != null) {
                val oldCleanKey = cleanKey(pageId, prevCleanSig, maxLongEdge)
                memCache.remove(oldCleanKey)
                cleanMetadata.remove(oldCleanKey)
            }
        }
        if (keepInMemCache && !bitmap.isRecycled) {
            memCache.put(key, bitmap)
        }
        enqueueDiskWrite(
            kind = DiskWriteKind.GEOMETRY,
            pageId = pageId,
            maxLongEdge = maxLongEdge,
            sig = geomSig,
            bitmap = bitmap,
            keepInMemCache = keepInMemCache,
        )
    }

    fun getGeometryIntermediate(
        pageId: String,
        geomSig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
        insertIntoMemCache: Boolean = true,
    ): Pair<Bitmap, GeometryStageMetadata>? =
        getGeometryIntermediateWithOwnership(
            pageId = pageId,
            geomSig = geomSig,
            maxLongEdge = maxLongEdge,
            insertIntoMemCache = insertIntoMemCache,
        )?.let { (bmp, meta, _) -> bmp to meta }

    internal fun getGeometryIntermediateWithOwnership(
        pageId: String,
        geomSig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
        insertIntoMemCache: Boolean = true,
    ): Triple<Bitmap, GeometryStageMetadata, Boolean>? {
        val bucket = StageBucketKey(pageId, maxLongEdge)
        val key = geomKey(pageId, geomSig, maxLongEdge)
        val meta = geomMetadata[key] ?: GeometryStageMetadata()
        memCache.get(key)?.takeIf { !it.isRecycled }?.let { bmp ->
            synchronized(diskLock) {
                geomDiskLru[key] // touch LRU access order
            }
            return Triple(bmp, meta, false)
        }
        findPendingOrInFlightBitmap(DiskWriteKind.GEOMETRY, pageId, geomSig, maxLongEdge)?.let { pendingBmp ->
            if (insertIntoMemCache) {
                memCache.put(key, pendingBmp)
            }
            return Triple(pendingBmp, meta, false)
        }
        val f = geomFile(pageId, geomSig, maxLongEdge)
        if (f.exists()) {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(f.absolutePath, opts)
            if (decoded != null) {
                if (insertIntoMemCache) {
                    memCache.put(key, decoded)
                }
                synchronized(diskLock) {
                    geomDiskLru[key] = GeomDiskEntry(bucket = bucket, file = f)
                }
                return Triple(decoded, meta, !insertIntoMemCache)
            }
        }
        return null
    }

    /**
     * Caches the post-clean intermediate bitmap in memory so rapid Studio filter preset switches
     * reuse the cleaned page without re-running CIE LAB shadow/illumination cleaning.
     */
    fun saveCleanedIntermediate(
        pageId: String,
        cleanSig: Int,
        bitmap: Bitmap,
        metadata: GeometryStageMetadata? = null,
        keepInMemCache: Boolean = true,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ) {
        val bucket = StageBucketKey(pageId, maxLongEdge)
        val prevCleanSig = synchronized(diskLock) {
            activeCleanSigByPage.put(bucket, cleanSig)
        }
        if (prevCleanSig != null && prevCleanSig != cleanSig) {
            val oldCleanKey = cleanKey(pageId, prevCleanSig, maxLongEdge)
            memCache.remove(oldCleanKey)
            cleanMetadata.remove(oldCleanKey)
        }
        if (keepInMemCache && !bitmap.isRecycled) {
            val key = cleanKey(pageId, cleanSig, maxLongEdge)
            memCache.put(key, bitmap)
            if (metadata != null) {
                cleanMetadata[key] = metadata
            }
        }
    }

    fun getCleanedIntermediate(
        pageId: String,
        cleanSig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ): Bitmap? = memCache.get(cleanKey(pageId, cleanSig, maxLongEdge))?.takeIf { !it.isRecycled }

    fun getCleanedIntermediateMetadata(
        pageId: String,
        cleanSig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ): GeometryStageMetadata? = cleanMetadata[cleanKey(pageId, cleanSig, maxLongEdge)]

    fun saveProcessed(
        pageId: String,
        sig: Int,
        bitmap: Bitmap,
        keepInMemCache: Boolean = true,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ) {
        val bucket = StageBucketKey(pageId, maxLongEdge)
        val prevSig = synchronized(diskLock) {
            activeProcSigByPage.put(bucket, sig)
        }
        if (prevSig != null && prevSig != sig) {
            memCache.remove(procMemKey(pageId, prevSig, maxLongEdge))
        }
        if (keepInMemCache && !bitmap.isRecycled) {
            memCache.put(procMemKey(pageId, sig, maxLongEdge), bitmap)
        }
        enqueueDiskWrite(
            kind = DiskWriteKind.PROCESSED,
            pageId = pageId,
            maxLongEdge = maxLongEdge,
            sig = sig,
            bitmap = bitmap,
            keepInMemCache = keepInMemCache,
        )
    }

    private fun pruneProcessedForPageLocked(bucket: StageBucketKey, activeSig: Int) {
        if (activeExports.get() > 0) {
            prunePending.set(true)
            return
        }
        val keepName = procFile(bucket.pageId, activeSig, bucket.maxLongEdge).name
        val tracked = procDiskFilesByPage[bucket] ?: return
        val iter = tracked.iterator()
        while (iter.hasNext()) {
            val file = iter.next()
            if (file.name != keepName) {
                runCatching { file.delete() }
                iter.remove()
            }
        }
    }

    private fun pruneGeometryDiskLocked(bucket: StageBucketKey, activeGeomSig: Int?) {
        if (activeExports.get() > 0) {
            prunePending.set(true)
            return
        }
        val keepName = activeGeomSig?.let { geomFile(bucket.pageId, it, bucket.maxLongEdge).name }
        val tracked = geomDiskFilesByPage[bucket]
        if (tracked != null) {
            val iter = tracked.iterator()
            while (iter.hasNext()) {
                val file = iter.next()
                if (file.name != keepName) {
                    runCatching { file.delete() }
                    iter.remove()
                }
            }
        }
        val bucketPrefix = "geom:${bucket.pageId}:${bucket.maxLongEdge}:"
        val activeKey = activeGeomSig?.let { geomKey(bucket.pageId, it, bucket.maxLongEdge) }
        val staleKeys = geomDiskLru.keys.filter { k ->
            k.startsWith(bucketPrefix) && (activeKey == null || k != activeKey)
        }
        for (k in staleKeys) {
            geomDiskLru.remove(k)
            geomMetadata.remove(k)
        }
        val cap = maxGeometryDiskEntries.coerceAtLeast(1)
        val iter = geomDiskLru.entries.iterator()
        while (geomDiskLru.size > cap && iter.hasNext()) {
            val oldest = iter.next()
            iter.remove()
            runCatching { oldest.value.file.delete() }
            geomMetadata.remove(oldest.key)
            geomDiskFilesByPage[oldest.value.bucket]?.removeAll { it.name == oldest.value.file.name }
        }
    }

    private fun pruneAllSupersededLocked() {
        if (activeExports.get() > 0) return
        for ((bucket, activeSig) in activeProcSigByPage) {
            pruneProcessedForPageLocked(bucket, activeSig)
        }
        for ((bucket, activeGeomSig) in activeGeomSigByPage) {
            pruneGeometryDiskLocked(bucket, activeGeomSig)
        }
    }

    fun getProcessedMemOnly(
        pageId: String,
        sig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ): Bitmap? {
        return memCache.get(procMemKey(pageId, sig, maxLongEdge))?.takeIf { !it.isRecycled }
    }

    fun getProcessed(
        pageId: String,
        sig: Int,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    ): Bitmap? {
        val memKey = procMemKey(pageId, sig, maxLongEdge)
        memCache.get(memKey)?.takeIf { !it.isRecycled }?.let { return it }
        findPendingOrInFlightBitmap(DiskWriteKind.PROCESSED, pageId, sig, maxLongEdge)?.let { pendingBmp ->
            memCache.put(memKey, pendingBmp)
            return pendingBmp
        }
        val f = procFile(pageId, sig, maxLongEdge)
        if (f.exists()) {
            val decoded = BitmapFactory.decodeFile(f.absolutePath)
            if (decoded != null) {
                memCache.put(memKey, decoded)
                return decoded
            }
        }
        return null
    }

    fun beginExport() {
        synchronized(lifecycleLock) {
            activeExports.incrementAndGet()
        }
    }

    fun endExport(asyncClear: Boolean = false) {
        val shouldClear: Boolean
        val shouldPrune: Boolean
        synchronized(lifecycleLock) {
            val remaining = activeExports.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
            if (remaining > 0) {
                return
            }
            if (clearRequested.get() && !clearDispatched) {
                clearDispatched = true
                shouldClear = true
                shouldPrune = false
            } else {
                shouldClear = false
                shouldPrune = !clearRequested.get() && prunePending.compareAndSet(true, false)
            }
        }
        if (shouldClear) {
            dispatchPerformClear(forceAsync = asyncClear)
        } else if (shouldPrune) {
            synchronized(diskLock) {
                pruneAllSupersededLocked()
            }
        }
    }

    fun clear(async: Boolean = false) {
        val shouldClear = synchronized(lifecycleLock) {
            clearRequested.set(true)
            if (activeExports.get() <= 0 && !clearDispatched) {
                clearDispatched = true
                true
            } else {
                false
            }
        }
        writeLock.withLock {
            writeSpaceAvailable.signalAll()
            rawWriteDrained.signalAll()
        }
        if (shouldClear) {
            dispatchPerformClear(forceAsync = async)
        }
    }

    private fun dispatchPerformClear(forceAsync: Boolean = false) {
        if (forceAsync || isMainThread()) {
            val submitted = runCatching {
                cleanupExecutor.execute { performClear() }
                true
            }.getOrDefault(false)
            if (!submitted) {
                Thread({ performClear() }, "mattar-scanner-cache-cleanup").apply {
                    isDaemon = true
                    start()
                }
            }
        } else {
            performClear()
        }
    }

    private fun performClear() {
        try {
            val bitmapsToRecycle: List<Bitmap> = writeLock.withLock {
                pendingRawWrites.values.forEach { it.cancelled = true }
                pendingRawWrites.clear()
                pendingRawWriteBytes = 0L
                inFlightRawWrites.forEach { it.cancelled = true }
                val owned = pendingWrites.values
                    .filter { it.recycleAfterWrite }
                    .map { it.bitmap }
                pendingWrites.clear()
                pendingWriteBytes = 0L
                writerScheduled = false
                writeSpaceAvailable.signalAll()
                rawWriteDrained.signalAll()
                owned
            }
            bitmapsToRecycle.forEach { bmp ->
                if (!bmp.isRecycled) {
                    bmp.recycle()
                }
            }
            diskWriterExecutor.shutdown()
            runCatching { diskWriterExecutor.awaitTermination(2L, TimeUnit.SECONDS) }
            memCache.evictAll()
            rawMetadata.clear()
            geomMetadata.clear()
            cleanMetadata.clear()
            synchronized(diskLock) {
                activeProcSigByPage.clear()
                activeGeomSigByPage.clear()
                activeCleanSigByPage.clear()
                procDiskFilesByPage.clear()
                geomDiskFilesByPage.clear()
                geomDiskLru.clear()
            }
            runCatching { sessionDir.deleteRecursively() }
        } finally {
            activeSessionDirPaths.remove(sessionDirKey(sessionDir))
            if (rawDirOverride != null) {
                activeSessionDirPaths.remove(sessionDirKey(rawDir))
            }
            clearDoneLatch.countDown()
        }
    }

    companion object {
        private val activeSessionDirPaths = ConcurrentHashMap.newKeySet<String>()

        private fun sessionDirKey(dir: File): String =
            runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }

        fun isActiveSessionDir(dir: File): Boolean =
            activeSessionDirPaths.contains(sessionDirKey(dir))
    }
}

/**
 * Reference-counted session lifecycle coordinator unifying [LitertDocumentDetector],
 * [LitertUvdocDewarper], `uvdocGridCache`, and [ScannerPageCache].
 *
 * - On UI disposal ([onUiDisposed]), closes the live edge detector immediately on a background
 *   I/O thread while deferring dewarper closure, grid cache clearing, and cache directory deletion
 *   until all active PDF exports release their [ExportLease].
 * - All blocking ML lock waits, executor termination, and recursive file deletion run off the
 *   caller/main thread and are strictly idempotent.
 */
internal class ScannerSessionResources internal constructor(
    val pageCache: ScannerPageCache,
    private val detectorResource: AutoCloseable,
    private val dewarperResource: AutoCloseable,
    private val uvdocPredictor: (Bitmap) -> LitertUvdocDewarper.PredictedGrid?,
    private val teardownExecutor: Executor = SCANNER_TEARDOWN_EXECUTOR,
) {
    constructor(
        mlDetector: LitertDocumentDetector,
        uvdocDewarper: LitertUvdocDewarper,
        pageCache: ScannerPageCache,
        teardownExecutor: Executor = SCANNER_TEARDOWN_EXECUTOR,
    ) : this(
        pageCache = pageCache,
        detectorResource = mlDetector,
        dewarperResource = uvdocDewarper,
        uvdocPredictor = uvdocDewarper::predictGrid,
        teardownExecutor = teardownExecutor,
    )

    internal class ExportLease internal constructor(
        private val owner: ScannerSessionResources,
    ) : AutoCloseable {
        private val closed = AtomicBoolean(false)

        val isClosed: Boolean
            get() = closed.get()

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                owner.endExport()
            }
        }
    }

    private val lock = Any()
    private val uvdocGridCache = HashMap<String, LitertUvdocDewarper.PredictedGrid>()
    private var uiDisposed = false
    private var activeExports = 0
    private var detectorCloseDispatched = false
    private var exportResourcesCloseDispatched = false
    private val detectorClosedLatch = CountDownLatch(1)
    private val exportResourcesClosedLatch = CountDownLatch(1)

    fun getCachedUvdocGrid(gridKey: String): LitertUvdocDewarper.PredictedGrid? {
        synchronized(lock) {
            if (exportResourcesCloseDispatched) return null
            return uvdocGridCache[gridKey]
        }
    }

    fun evictUvdocGridsForPage(pageId: String) {
        synchronized(lock) {
            val prefix = "${pageId}_"
            uvdocGridCache.keys.removeAll { it.startsWith(prefix) }
        }
    }

    fun predictAndCacheUvdocGrid(
        gridKey: String,
        preview: Bitmap,
    ): LitertUvdocDewarper.PredictedGrid? {
        val existing = synchronized(lock) {
            if (exportResourcesCloseDispatched) return null
            uvdocGridCache[gridKey]
        }
        if (existing != null) return existing
        val predicted = uvdocPredictor(preview) ?: return null
        synchronized(lock) {
            if (!exportResourcesCloseDispatched) {
                uvdocGridCache[gridKey] = predicted
            }
        }
        return predicted
    }

    fun tryBeginExport(): ExportLease? {
        synchronized(lock) {
            if (exportResourcesCloseDispatched) {
                return null
            }
            activeExports += 1
            pageCache.beginExport()
        }
        return ExportLease(this)
    }

    internal fun endExport() {
        val shouldCloseExportResources: Boolean
        synchronized(lock) {
            if (activeExports <= 0) return
            activeExports -= 1
            shouldCloseExportResources = uiDisposed && activeExports == 0 && !exportResourcesCloseDispatched
            if (shouldCloseExportResources) {
                exportResourcesCloseDispatched = true
            }
        }
        if (shouldCloseExportResources) {
            dispatchExportResourcesTeardown(releasePageCacheExportRef = true)
        } else {
            pageCache.endExport()
        }
    }

    fun onUiDisposed() {
        val shouldCloseDetector: Boolean
        val shouldCloseExportResources: Boolean
        synchronized(lock) {
            uiDisposed = true
            shouldCloseDetector = !detectorCloseDispatched
            if (shouldCloseDetector) {
                detectorCloseDispatched = true
            }
            shouldCloseExportResources = activeExports == 0 && !exportResourcesCloseDispatched
            if (shouldCloseExportResources) {
                exportResourcesCloseDispatched = true
            }
        }
        if (shouldCloseDetector) {
            dispatchTeardown("mattar-scanner-detector-close") {
                try {
                    runCatching { detectorResource.close() }
                } finally {
                    detectorClosedLatch.countDown()
                }
            }
        }
        if (shouldCloseExportResources) {
            dispatchExportResourcesTeardown(releasePageCacheExportRef = false)
        }
    }

    private fun dispatchExportResourcesTeardown(releasePageCacheExportRef: Boolean) {
        dispatchTeardown("mattar-scanner-export-teardown") {
            try {
                synchronized(lock) {
                    uvdocGridCache.clear()
                }
                runCatching { dewarperResource.close() }
                if (releasePageCacheExportRef) {
                    pageCache.clear()
                    pageCache.endExport()
                } else {
                    pageCache.clear()
                }
            } finally {
                exportResourcesClosedLatch.countDown()
            }
        }
    }

    private fun dispatchTeardown(fallbackThreadName: String, task: () -> Unit) {
        val submitted = runCatching {
            teardownExecutor.execute(task)
            true
        }.getOrDefault(false)
        if (!submitted) {
            Thread(task, fallbackThreadName).apply {
                isDaemon = true
                start()
            }
        }
    }

    internal fun awaitDetectorClosedForTest(timeoutMs: Long = 5_000L): Boolean =
        detectorClosedLatch.await(timeoutMs, TimeUnit.MILLISECONDS)

    internal fun awaitExportResourcesClosedForTest(timeoutMs: Long = 5_000L): Boolean =
        exportResourcesClosedLatch.await(timeoutMs, TimeUnit.MILLISECONDS)

    internal fun cachedUvdocGridCountForTest(): Int = synchronized(lock) { uvdocGridCache.size }

    internal fun activeExportCountForTest(): Int = synchronized(lock) { activeExports }
}

/**
 * Multi-stage Studio page processor backed by [ScannerPageCache].
 *
 * - On a post-clean cache hit (`pageId` + `item.cleanSignature()`), skips geometry AND
 *   CIE LAB cleaning, applying only the fast native document filter pass.
 * - On a geometry cache hit (`pageId` + `item.geometrySignature()`), skips decoding raw pixels
 *   and skips perspective warp, rotation, dewarp, and finger removal, running cleaning (caching
 *   the post-clean intermediate) and/or document filter.
 * - On a geometry cache miss, runs stages 1-4 (`NativeScannerBridge.processPage` with
 *   `cleanPage = false`, `filter = ORIGINAL`), caches the post-geometry intermediate in
 *   [ScannerPageCache], and then runs cleaning and filter stages.
 */
internal fun processPageWithStageCache(
    pageCache: ScannerPageCache,
    item: ScannedPageItem,
    rawBitmapProvider: () -> Bitmap,
    maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
    keepInMemCache: Boolean = true,
    cacheStageResults: Boolean = true,
    cachedNeuralGrid: LitertUvdocDewarper.PredictedGrid? = null,
    neuralGridProvider: ((Bitmap) -> LitertUvdocDewarper.PredictedGrid?)? = null,
    rawBitmapWithOwnershipProvider: (() -> Pair<Bitmap, Boolean>)? = null,
): Pair<ScannedPageItem, Bitmap> {
    val resolveRawBitmap: () -> Pair<Bitmap, Boolean> = rawBitmapWithOwnershipProvider ?: { rawBitmapProvider() to false }
    val geomSig = item.geometrySignature()
    val cleanSig = item.cleanSignature()
    val fullSig = item.processingSignature()
    val needsClean = item.cleanPage && item.cleanStrength > 0.02f
    val needsFilter = item.filter != ScanFilterPreset.ORIGINAL
    val usesFilterSpecificClean = needsClean && item.filter == ScanFilterPreset.WHITEBOARD

    if (!cacheStageResults) {
        val (rawBitmap, shouldRecycleRaw) = resolveRawBitmap()
        val outcome = try {
            NativeScannerBridge.processPage(
                rawBitmap = rawBitmap,
                quad = item.effectiveQuad(),
                rotationDeg = item.rotationDeg,
                filter = item.filter,
                cleanPage = item.cleanPage,
                cleanStrength = item.cleanStrength,
                flattenPage = item.flattenPage,
                flattenStrength = item.flattenStrength,
                removeFingers = item.removeFingers,
                maxOutputLongEdge = maxLongEdge,
                cachedNeuralGrid = cachedNeuralGrid,
                neuralGridProvider = neuralGridProvider,
            )
        } finally {
            if (shouldRecycleRaw && !rawBitmap.isRecycled) {
                rawBitmap.recycle()
            }
        }
        val thumb = createScaledThumbnail(outcome.bitmap, 260)
        val updated = item.copy(
            rawBitmap = thumb,
            thumbnailBitmap = thumb,
            processedSignature = fullSig,
            cachedFingerReport = outcome.fingerReport,
            cachedDewarpStatus = outcome.dewarpStatus,
        )
        return updated to outcome.bitmap
    }

    val cachedClean = if (needsClean && !usesFilterSpecificClean) {
        pageCache.getCleanedIntermediate(item.id, cleanSig, maxLongEdge = maxLongEdge)
    } else {
        null
    }

    val (finalBmp, geomMeta) = if (cachedClean != null) {
        val meta = pageCache.getCleanedIntermediateMetadata(item.id, cleanSig, maxLongEdge = maxLongEdge)
            ?: GeometryStageMetadata(
                fingerReport = item.cachedFingerReport,
                dewarpStatus = item.cachedDewarpStatus,
            )
        val bmp = if (!needsFilter) {
            cachedClean.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            NativeScannerBridge.applyToneAndFilter(
                geometryBitmap = cachedClean,
                filter = item.filter,
                cleanPage = true,
                cleanStrength = 0f,
            ).bitmap
        }
        bmp to meta
    } else {
        val cachedGeom = pageCache.getGeometryIntermediateWithOwnership(
            pageId = item.id,
            geomSig = geomSig,
            maxLongEdge = maxLongEdge,
            insertIntoMemCache = keepInMemCache,
        )
        val wasGeometryCacheHit = cachedGeom != null
        val (geomBmp, resolvedGeomMeta, recycleGeomAfterUse) = cachedGeom ?: run {
            val (rawBitmap, shouldRecycleRaw) = resolveRawBitmap()
            val geomOutcome = try {
                NativeScannerBridge.processPage(
                    rawBitmap = rawBitmap,
                    quad = item.effectiveQuad(),
                    rotationDeg = item.rotationDeg,
                    filter = ScanFilterPreset.ORIGINAL,
                    cleanPage = false,
                    cleanStrength = 0f,
                    flattenPage = item.flattenPage,
                    flattenStrength = item.flattenStrength,
                    removeFingers = item.removeFingers,
                    maxOutputLongEdge = maxLongEdge,
                    cachedNeuralGrid = cachedNeuralGrid,
                    neuralGridProvider = neuralGridProvider,
                )
            } finally {
                if (shouldRecycleRaw && !rawBitmap.isRecycled) {
                    rawBitmap.recycle()
                }
            }
            val meta = GeometryStageMetadata(
                fingerReport = geomOutcome.fingerReport,
                dewarpStatus = geomOutcome.dewarpStatus,
            )
            pageCache.saveGeometryIntermediate(
                pageId = item.id,
                geomSig = geomSig,
                bitmap = geomOutcome.bitmap,
                metadata = meta,
                keepInMemCache = keepInMemCache,
                maxLongEdge = maxLongEdge,
            )
            Triple(geomOutcome.bitmap, meta, !keepInMemCache)
        }

        val bmp = try {
            when {
                !needsClean && !needsFilter -> {
                    if (recycleGeomAfterUse) geomBmp else geomBmp.copy(Bitmap.Config.ARGB_8888, false)
                }
                !needsClean -> {
                    NativeScannerBridge.applyToneAndFilter(
                        geometryBitmap = geomBmp,
                        filter = item.filter,
                        cleanPage = false,
                        cleanStrength = 0f,
                    ).bitmap
                }
                usesFilterSpecificClean -> {
                    // Whiteboard uses widened board-cast neutralization during CIE LAB cleaning;
                    // run cleaning and filter in one pass on the geometry intermediate so Studio
                    // matches export byte-for-byte without displacing the shared post-clean cache.
                    NativeScannerBridge.applyToneAndFilter(
                        geometryBitmap = geomBmp,
                        filter = item.filter,
                        cleanPage = true,
                        cleanStrength = item.cleanStrength,
                    ).bitmap
                }
                !needsFilter -> {
                    val cleaned = NativeScannerBridge.applyToneAndFilter(
                        geometryBitmap = geomBmp,
                        filter = ScanFilterPreset.ORIGINAL,
                        cleanPage = true,
                        cleanStrength = item.cleanStrength,
                    ).bitmap
                    pageCache.saveCleanedIntermediate(
                        pageId = item.id,
                        cleanSig = cleanSig,
                        bitmap = cleaned,
                        metadata = resolvedGeomMeta,
                        keepInMemCache = keepInMemCache,
                        maxLongEdge = maxLongEdge,
                    )
                    if (keepInMemCache) {
                        cleaned.copy(Bitmap.Config.ARGB_8888, false)
                    } else {
                        cleaned
                    }
                }
                !wasGeometryCacheHit -> {
                    // Cold render with both cleaning and a non-ORIGINAL filter: fuse cleaning and
                    // filtering into one applyToneAndFilter pass on the cached geometry intermediate
                    // (2 total UniFFI calls instead of 3). Post-clean cache is populated lazily if
                    // the user later switches filters in Studio.
                    NativeScannerBridge.applyToneAndFilter(
                        geometryBitmap = geomBmp,
                        filter = item.filter,
                        cleanPage = true,
                        cleanStrength = item.cleanStrength,
                    ).bitmap
                }
                else -> {
                    // Subsequent Studio filter/tone edit on a cached geometry intermediate:
                    // lazily populate the post-clean cache so further filter switches skip LAB cleaning.
                    val cleaned = NativeScannerBridge.applyToneAndFilter(
                        geometryBitmap = geomBmp,
                        filter = ScanFilterPreset.ORIGINAL,
                        cleanPage = true,
                        cleanStrength = item.cleanStrength,
                    ).bitmap
                    pageCache.saveCleanedIntermediate(
                        pageId = item.id,
                        cleanSig = cleanSig,
                        bitmap = cleaned,
                        metadata = resolvedGeomMeta,
                        keepInMemCache = keepInMemCache,
                        maxLongEdge = maxLongEdge,
                    )
                    try {
                        NativeScannerBridge.applyToneAndFilter(
                            geometryBitmap = cleaned,
                            filter = item.filter,
                            cleanPage = true,
                            cleanStrength = 0f,
                        ).bitmap
                    } finally {
                        if (!keepInMemCache && !cleaned.isRecycled) {
                            cleaned.recycle()
                        }
                    }
                }
            }
        } finally {
            if (recycleGeomAfterUse && (needsClean || needsFilter) && !geomBmp.isRecycled) {
                geomBmp.recycle()
            }
        }
        bmp to resolvedGeomMeta
    }

    pageCache.saveProcessed(
        pageId = item.id,
        sig = fullSig,
        bitmap = finalBmp,
        keepInMemCache = keepInMemCache,
        maxLongEdge = maxLongEdge,
    )
    val thumb = createScaledThumbnail(finalBmp, 260)
    val updated = item.copy(
        rawBitmap = thumb,
        thumbnailBitmap = thumb,
        processedSignature = fullSig,
        cachedFingerReport = geomMeta.fingerReport,
        cachedDewarpStatus = geomMeta.dewarpStatus,
    )
    return updated to finalBmp
}

internal fun createScaledThumbnail(src: Bitmap, maxEdge: Int = 260): Bitmap {
    val w = src.width
    val h = src.height
    val longEdge = maxOf(w, h)
    if (longEdge <= maxEdge) return src.copy(Bitmap.Config.ARGB_8888, false)
    val scale = maxEdge.toFloat() / longEdge.toFloat()
    val tw = (w * scale).roundToInt().coerceAtLeast(32)
    val th = (h * scale).roundToInt().coerceAtLeast(32)
    return src.scale(tw, th)
}

/**
 * Generates a realistic synthetic document page bitmap with desk margins, subtle uneven shadow,
 * and a right-edge thumb occlusion so autocrop, cleaning, flattening, and finger removal can
 * be verified immediately on emulators without a physical camera.
 */
fun generateSyntheticScanBitmap(pageNumber: Int): Bitmap {
    val w = 900
    val h = 1240
    val bmp = createBitmap(w, h)
    val canvas = Canvas(bmp)
    // Dark desk background around document edges
    canvas.drawColor(android.graphics.Color.rgb(34, 37, 42))

    // Paper sheet with clear margin for edge detection & autocrop
    val paperRect = RectF(56f, 64f, w - 56f, h - 64f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = android.graphics.Color.rgb(245, 242, 234)
    canvas.drawRoundRect(paperRect, 6f, 6f, paint)

    // Subtle uneven desk shadow across bottom-left corner (demonstrates Page Cleaning)
    val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            paperRect.left,
            paperRect.bottom,
            paperRect.left + 420f,
            paperRect.top + 380f,
            android.graphics.Color.argb(62, 30, 32, 38),
            android.graphics.Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(paperRect, shadowPaint)

    // Header band
    paint.color = android.graphics.Color.rgb(24, 58, 94)
    canvas.drawRect(96f, 112f, w - 96f, 184f, paint)

    paint.color = android.graphics.Color.WHITE
    paint.textSize = 30f
    paint.isFakeBoldText = true
    canvas.drawText("NORTHSIDE SUPPLY  ·  PAGE $pageNumber", 118f, 158f, paint)

    // Document body lines
    paint.color = android.graphics.Color.rgb(30, 33, 38)
    paint.textSize = 24f
    canvas.drawText("Invoice Summary", 100f, 250f, paint)

    paint.isFakeBoldText = false
    paint.color = android.graphics.Color.rgb(58, 63, 72)
    paint.textSize = 19f
    val lines = listOf(
        "Date: ${formatScanRecordTimestamp()}",
        "Account: 4082-19",
        "Terms: Net 30",
        "",
        "Item Description                                     Amount",
        "-----------------------------------------------------------",
        "1. Paper stock (10 reams)                           \$180.00",
        "2. Shipping & handling                               \$45.00",
        "3. Binding supplies                                  \$95.00",
        "-----------------------------------------------------------",
        "Total Due                                           \$320.00",
    )
    lines.forEachIndexed { idx, line ->
        canvas.drawText(line, 100f, 304f + idx * 42f, paint)
    }

    // Stamp box at bottom
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 4f
    paint.color = android.graphics.Color.rgb(28, 128, 86)
    canvas.drawRoundRect(RectF(100f, h - 236f, 316f, h - 146f), 10f, 10f, paint)
    paint.style = Paint.Style.FILL
    paint.isFakeBoldText = true
    paint.textSize = 23f
    canvas.drawText("RECEIVED", 128f, h - 182f, paint)

    // Small realistic thumb encroaching on the right edge of the paper (tests Finger Auto-Removal)
    paint.color = android.graphics.Color.rgb(206, 152, 120)
    canvas.drawOval(RectF(w - 118f, h * 0.56f, w - 34f, h * 0.68f), paint)
    paint.color = android.graphics.Color.rgb(226, 180, 152)
    canvas.drawOval(RectF(w - 112f, h * 0.585f, w - 82f, h * 0.655f), paint)

    return bmp
}

internal fun extractJpegBytes(image: ImageProxy): ByteArray? {
    val buffer = image.planes.firstOrNull()?.buffer ?: return null
    buffer.rewind()
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    return bytes
}

private fun scaleBitmapDownToMaxLongEdge(source: Bitmap, maxLongEdge: Int): Bitmap {
    val longEdge = maxOf(source.width, source.height)
    if (maxLongEdge <= 0 || longEdge <= maxLongEdge) return source
    val scale = maxLongEdge.toFloat() / longEdge.toFloat()
    val targetW = (source.width * scale).roundToInt().coerceAtLeast(1)
    val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
    return source.scale(targetW, targetH)
}

internal fun computeDecodeSampleSize(rawWidth: Int, rawHeight: Int, maxLongEdge: Int): Int =
    BoundedBitmapDecoder.calculateInSampleSize(rawWidth, rawHeight, maxLongEdge)

private fun transformDecodedBitmap(
    bmp: Bitmap,
    orientation: Int,
    fallbackRotationDegrees: Int,
    maxLongEdge: Int,
    cropRect: Rect? = null,
    refWidth: Int = 0,
    refHeight: Int = 0,
): Bitmap {
    var cropX = 0
    var cropY = 0
    var cropW = bmp.width
    var cropH = bmp.height
    if (cropRect != null && refWidth > 0 && refHeight > 0) {
        val cl = cropRect.left.coerceIn(0, refWidth)
        val ct = cropRect.top.coerceIn(0, refHeight)
        val cr = cropRect.right.coerceIn(cl, refWidth)
        val cb = cropRect.bottom.coerceIn(ct, refHeight)
        if (cr > cl && cb > ct && (cl > 0 || ct > 0 || cr < refWidth || cb < refHeight)) {
            val scaleX = bmp.width.toFloat() / refWidth.toFloat()
            val scaleY = bmp.height.toFloat() / refHeight.toFloat()
            cropX = (cl * scaleX).roundToInt().coerceIn(0, (bmp.width - 1).coerceAtLeast(0))
            cropY = (ct * scaleY).roundToInt().coerceIn(0, (bmp.height - 1).coerceAtLeast(0))
            cropW = ((cr - cl) * scaleX).roundToInt().coerceIn(1, (bmp.width - cropX).coerceAtLeast(1))
            cropH = ((cb - ct) * scaleY).roundToInt().coerceIn(1, (bmp.height - cropY).coerceAtLeast(1))
        }
    }

    val needsCrop = cropX != 0 || cropY != 0 || cropW != bmp.width || cropH != bmp.height
    val matrix = Matrix()
    val needsOrientation = BoundedBitmapDecoder.applyExifOrientationToMatrix(
        matrix = matrix,
        orientation = orientation,
        fallbackRotationDegrees = fallbackRotationDegrees,
    )
    val cropLong = maxOf(cropW, cropH)
    val needsScale = maxLongEdge > 0 && cropLong > maxLongEdge
    if (needsScale) {
        val scale = maxLongEdge.toFloat() / cropLong.toFloat()
        matrix.postScale(scale, scale)
    }

    if (!needsCrop && !needsOrientation && !needsScale) return bmp
    val transformMatrix = if (needsOrientation || needsScale) matrix else null
    val transformed = runCatching {
        Bitmap.createBitmap(bmp, cropX, cropY, cropW, cropH, transformMatrix, true)
    }.getOrDefault(bmp)
    if (transformed !== bmp) bmp.recycle()
    return transformed
}

private fun decodeSampledAndTransform(
    maxLongEdge: Int,
    fallbackRotationDegrees: Int,
    cropRect: Rect?,
    srcWidth: Int,
    srcHeight: Int,
    readBounds: () -> BoundedBitmapDecoder.ImageBounds?,
    decode: (BitmapFactory.Options) -> Bitmap?,
    readOrientation: () -> Int,
): Bitmap? {
    val bounds = readBounds()
    val rawWidth = bounds?.width ?: 0
    val rawHeight = bounds?.height ?: 0
    val sampleSize = computeDecodeSampleSize(rawWidth, rawHeight, maxLongEdge)
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bmp = decode(opts) ?: return null
    val orientation = readOrientation()
    val refW = if (srcWidth > 0) srcWidth else rawWidth
    val refH = if (srcHeight > 0) srcHeight else rawHeight
    return transformDecodedBitmap(
        bmp = bmp,
        orientation = orientation,
        fallbackRotationDegrees = fallbackRotationDegrees,
        maxLongEdge = maxLongEdge,
        cropRect = cropRect,
        refWidth = refW,
        refHeight = refH,
    )
}

internal fun decodeUprightBitmapFromBytes(
    bytes: ByteArray,
    maxLongEdge: Int = SCANNER_EXPORT_RAW_MAX_LONG_EDGE,
    fallbackRotationDegrees: Int = 0,
    cropRect: Rect? = null,
    srcWidth: Int = 0,
    srcHeight: Int = 0,
): Bitmap? {
    if (bytes.isEmpty()) return null
    return decodeSampledAndTransform(
        maxLongEdge = maxLongEdge,
        fallbackRotationDegrees = fallbackRotationDegrees,
        cropRect = cropRect,
        srcWidth = srcWidth,
        srcHeight = srcHeight,
        readBounds = { BoundedBitmapDecoder.readBounds(bytes) },
        decode = { opts -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) },
        readOrientation = {
            BoundedBitmapDecoder.readExifOrientation(bytes, ExifInterface.ORIENTATION_UNDEFINED)
        },
    )
}

internal fun decodeUprightBitmap(
    file: File,
    maxLongEdge: Int = SCANNER_EXPORT_RAW_MAX_LONG_EDGE,
    fallbackRotationDegrees: Int = 0,
    cropRect: Rect? = null,
    srcWidth: Int = 0,
    srcHeight: Int = 0,
): Bitmap? = decodeSampledAndTransform(
    maxLongEdge = maxLongEdge,
    fallbackRotationDegrees = fallbackRotationDegrees,
    cropRect = cropRect,
    srcWidth = srcWidth,
    srcHeight = srcHeight,
    readBounds = { BoundedBitmapDecoder.readBounds(file) },
    decode = { opts -> BitmapFactory.decodeFile(file.absolutePath, opts) },
    readOrientation = {
        BoundedBitmapDecoder.readExifOrientation(file, ExifInterface.ORIENTATION_UNDEFINED)
    },
)
