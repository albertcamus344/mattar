package com.mattar.app.features.create.scanner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * Decides whether a captured or imported page should automatically run neural UVDoc dewarping.
 *
 * Flat single-sheet captures skip the 16 MB `uvdoc_grid_fp16.tflite` inference by default
 * (users can still enable Flatten manually in Studio), while detected 2-page book spreads
 * and curved book pages with a detected binding spine enable automatic flattening.
 */
internal fun shouldAutoFlattenPage(
    detection: PageDetectionResult,
    liveSpreadHint: Pair<DocumentQuad, DocumentQuad>? = null,
    captureMode: ScanCaptureMode = ScanCaptureMode.DOCUMENT,
): Boolean {
    if (captureMode == ScanCaptureMode.ID_CARD) return false
    val isDetectedSpread = detection.detected && detection.isDoublePage && detection.secondaryQuad != null
    val hasBookSpine = detection.detected && (detection.isBookPage || detection.spineX != null)
    return isDetectedSpread || liveSpreadHint != null || hasBookSpine
}

/** Retain both halves of a live spread even if the still-image detector misses the spine. */
internal fun resolveCaptureQuads(
    detection: PageDetectionResult,
    liveSpreadHint: Pair<DocumentQuad, DocumentQuad>?,
    captureMode: ScanCaptureMode = ScanCaptureMode.DOCUMENT,
    refine: (DocumentQuad) -> DocumentQuad,
): List<DocumentQuad> {
    if (captureMode == ScanCaptureMode.ID_CARD) {
        return if (detection.detected) listOf(detection.quad) else listOf(DocumentQuad.DEFAULT_INSET)
    }
    val secondary = detection.secondaryQuad
    return when {
        detection.detected && detection.isDoublePage && secondary != null -> listOf(detection.quad, secondary)
        liveSpreadHint != null -> listOf(refine(liveSpreadHint.first), refine(liveSpreadHint.second))
        detection.detected -> listOf(detection.quad)
        else -> listOf(DocumentQuad.DEFAULT_INSET)
    }
}

/**
 * Immutable timestamped snapshot of the most recent live `ImageAnalysis` detection frame.
 *
 * Replaces split `AtomicReference` fields so spread quads and interior fingerprints are always
 * observed and cleared atomically, and stale frames older than [LIVE_SNAPSHOT_MAX_AGE_MS] are
 * rejected at shutter press.
 */
internal data class LiveDetectionSnapshot(
    val primaryQuad: DocumentQuad? = null,
    val spreadQuads: Pair<DocumentQuad, DocumentQuad>? = null,
    val lumaFingerprint: FloatArray? = null,
    val detected: Boolean = false,
    val capturedAtMs: Long = 0L,
) {
    fun isFreshAt(nowMs: Long, maxAgeMs: Long = LIVE_SNAPSHOT_MAX_AGE_MS): Boolean =
        detected && capturedAtMs > 0L && (nowMs - capturedAtMs) in 0L..maxAgeMs

    fun freshPrimaryQuadAt(
        nowMs: Long,
        maxAgeMs: Long = LIVE_SNAPSHOT_MAX_AGE_MS,
    ): DocumentQuad? = if (isFreshAt(nowMs, maxAgeMs)) primaryQuad else null

    fun freshSpreadQuadsAt(
        nowMs: Long,
        maxAgeMs: Long = LIVE_SNAPSHOT_MAX_AGE_MS,
    ): Pair<DocumentQuad, DocumentQuad>? = if (isFreshAt(nowMs, maxAgeMs)) spreadQuads else null

    fun freshFingerprintCopyAt(
        nowMs: Long,
        maxAgeMs: Long = LIVE_SNAPSHOT_MAX_AGE_MS,
    ): FloatArray? = if (isFreshAt(nowMs, maxAgeMs)) lumaFingerprint?.copyOf() else null

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiveDetectionSnapshot) return false
        if (primaryQuad != other.primaryQuad) return false
        if (spreadQuads != other.spreadQuads) return false
        if (detected != other.detected) return false
        if (capturedAtMs != other.capturedAtMs) return false
        if (lumaFingerprint == null && other.lumaFingerprint == null) return true
        if (lumaFingerprint == null || other.lumaFingerprint == null) return false
        return lumaFingerprint.contentEquals(other.lumaFingerprint)
    }

    override fun hashCode(): Int {
        var result = primaryQuad?.hashCode() ?: 0
        result = 31 * result + (spreadQuads?.hashCode() ?: 0)
        result = 31 * result + (lumaFingerprint?.contentHashCode() ?: 0)
        result = 31 * result + detected.hashCode()
        result = 31 * result + capturedAtMs.hashCode()
        return result
    }

    companion object {
        const val LIVE_SNAPSHOT_MAX_AGE_MS: Long = 500L
        val EMPTY = LiveDetectionSnapshot()

        fun fromDetection(
            detection: PageDetectionResult,
            capturedAtMs: Long,
        ): LiveDetectionSnapshot {
            if (!detection.detected) {
                return LiveDetectionSnapshot(
                    primaryQuad = null,
                    spreadQuads = null,
                    lumaFingerprint = null,
                    detected = false,
                    capturedAtMs = capturedAtMs,
                )
            }
            val secDet = detection.secondaryQuad
            val spread = if (detection.isDoublePage && secDet != null) {
                detection.quad to secDet
            } else {
                null
            }
            return LiveDetectionSnapshot(
                primaryQuad = detection.quad,
                spreadQuads = spread,
                lumaFingerprint = detection.lumaFingerprint,
                detected = true,
                capturedAtMs = capturedAtMs,
            )
        }
    }
}

/**
 * Coordinates background capture ingestion jobs with bounded concurrency so heavy ML detection,
 * Rust page processing, and disk caching never starve the live camera preview or `ImageAnalysis`
 * thread, while allowing Studio edits, page deletion, reordering, and PDF export to cleanly
 * cancel or await pending pages.
 */
internal class ScannerCaptureCoordinator(
    private val scope: CoroutineScope,
    maxConcurrentProcessing: Int = 1,
    private val processingDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private data class JobKey(
        val pageId: String,
        val tag: String,
    )

    private val permit = Semaphore(maxConcurrentProcessing.coerceAtLeast(1))
    private val activeJobs = ConcurrentHashMap<JobKey, Job>()

    /**
     * Enqueues background processing for `(pageId, tag)`. If a prior pending job exists for the
     * same `(pageId, tag)`, it is cancelled first while jobs with other tags for [pageId] remain
     * untouched. The returned [Job] runs [block] under the concurrency [permit].
     */
    fun enqueue(
        pageId: String,
        tag: String = DEFAULT_TAG,
        block: suspend CoroutineScope.() -> Unit,
    ): Job {
        val key = JobKey(pageId = pageId, tag = tag)
        var jobRef: Job? = null
        val job = scope.launch(processingDispatcher) {
            try {
                permit.withPermit {
                    block()
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                val current = jobRef
                if (current != null) {
                    activeJobs.remove(key, current)
                }
            }
        }
        jobRef = job
        val previous = activeJobs.put(key, job)
        previous?.cancel()
        if (job.isCompleted) {
            activeJobs.remove(key, job)
        }
        return job
    }

    /**
     * Cancels all in-flight background jobs registered for [pageId] across all tags (capture
     * ingestion, split rendering, auto-crop detection, and background thumbnail updates).
     */
    fun cancelPage(pageId: String) {
        val matchingKeys = activeJobs.keys.filter { it.pageId == pageId }
        for (key in matchingKeys) {
            activeJobs.remove(key)?.cancel()
        }
    }

    /**
     * Returns true if [pageId] still has any active in-flight background job.
     */
    fun isPending(pageId: String): Boolean =
        activeJobs.entries.any { (key, job) -> key.pageId == pageId && job.isActive }

    /**
     * Suspends until all currently queued background jobs across all tags have finished (or been
     * cancelled), ensuring PDF export snapshots finalized pages.
     */
    suspend fun awaitAllPending() {
        while (true) {
            val snapshot = activeJobs.values.filter { it.isActive }
            if (snapshot.isEmpty()) break
            for (job in snapshot) {
                job.join()
            }
        }
    }

    /**
     * Cancels all in-flight background jobs (e.g., when the scanner sheet is disposed).
     */
    fun cancelAll() {
        val keys = activeJobs.keys.toList()
        for (k in keys) {
            activeJobs.remove(k)?.cancel()
        }
    }

    companion object {
        const val DEFAULT_TAG = "capture"
    }
}
