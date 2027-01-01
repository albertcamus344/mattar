package com.mattar.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfPointSize
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.PDFRenderer
import io.legere.pdfiumandroid.PdfDocument
import io.legere.pdfiumandroid.PdfiumCore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal interface PdfNativePage : AutoCloseable {
    fun renderRegion(
        bitmap: Bitmap,
        startX: Int,
        startY: Int,
        fullPageWidth: Int,
        fullPageHeight: Int,
        renderAnnot: Boolean,
        backgroundColor: Int,
    )
}

internal interface PdfNativeDocument : AutoCloseable {
    fun getPageCount(): Int

    fun readPageInfo(index: Int): PdfPageInfo

    fun renderPageBitmap(
        index: Int,
        bitmap: Bitmap,
        renderWidth: Int,
        renderHeight: Int,
        renderAnnot: Boolean,
        backgroundColor: Int,
    )

    val supportsRegionRendering: Boolean get() = true

    fun renderPageRegion(
        index: Int,
        bitmap: Bitmap,
        startX: Int,
        startY: Int,
        fullPageWidth: Int,
        fullPageHeight: Int,
        renderAnnot: Boolean,
        backgroundColor: Int,
    ) {
        // Default fallback for non-PDFium test backends: render full page scaled to bitmap.
        renderPageBitmap(
            index = index,
            bitmap = bitmap,
            renderWidth = bitmap.width,
            renderHeight = bitmap.height,
            renderAnnot = renderAnnot,
            backgroundColor = backgroundColor,
        )
    }

    fun openPageForRegionRendering(index: Int): PdfNativePage = object : PdfNativePage {
        override fun renderRegion(
            bitmap: Bitmap,
            startX: Int,
            startY: Int,
            fullPageWidth: Int,
            fullPageHeight: Int,
            renderAnnot: Boolean,
            backgroundColor: Int,
        ) {
            renderPageRegion(
                index = index,
                bitmap = bitmap,
                startX = startX,
                startY = startY,
                fullPageWidth = fullPageWidth,
                fullPageHeight = fullPageHeight,
                renderAnnot = renderAnnot,
                backgroundColor = backgroundColor,
            )
        }

        override fun close() = Unit
    }
}

internal interface PdfNativeBackend {
    fun openDocument(file: File): PdfNativeDocument

    fun openDocument(file: File, password: String?): PdfNativeDocument = openDocument(file)

    fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument
}

private class PdfiumNativeDocument(
    private val document: PdfDocument,
    private val pfd: ParcelFileDescriptor? = null,
) : PdfNativeDocument {
    override fun getPageCount(): Int = document.getPageCount()

    override fun readPageInfo(index: Int): PdfPageInfo {
        return document.openPage(index).use { page ->
            PdfPageInfo(
                index = index,
                widthPt = page.getPageWidthPoint().toFloat().coerceAtLeast(1f),
                heightPt = page.getPageHeightPoint().toFloat().coerceAtLeast(1f),
            )
        }
    }

    override fun renderPageBitmap(
        index: Int,
        bitmap: Bitmap,
        renderWidth: Int,
        renderHeight: Int,
        renderAnnot: Boolean,
        backgroundColor: Int,
    ) {
        document.openPage(index).use { page ->
            page.renderPageBitmap(
                bitmap,
                0,
                0,
                renderWidth,
                renderHeight,
                renderAnnot,
                false,
                backgroundColor,
                backgroundColor,
            )
        }
    }

    override fun renderPageRegion(
        index: Int,
        bitmap: Bitmap,
        startX: Int,
        startY: Int,
        fullPageWidth: Int,
        fullPageHeight: Int,
        renderAnnot: Boolean,
        backgroundColor: Int,
    ) {
        openPageForRegionRendering(index).use { page ->
            page.renderRegion(
                bitmap = bitmap,
                startX = startX,
                startY = startY,
                fullPageWidth = fullPageWidth,
                fullPageHeight = fullPageHeight,
                renderAnnot = renderAnnot,
                backgroundColor = backgroundColor,
            )
        }
    }

    override fun openPageForRegionRendering(index: Int): PdfNativePage {
        val page = document.openPage(index)
        return object : PdfNativePage {
            override fun renderRegion(
                bitmap: Bitmap,
                startX: Int,
                startY: Int,
                fullPageWidth: Int,
                fullPageHeight: Int,
                renderAnnot: Boolean,
                backgroundColor: Int,
            ) {
                page.renderPageBitmap(
                    bitmap,
                    startX,
                    startY,
                    fullPageWidth,
                    fullPageHeight,
                    renderAnnot,
                    false,
                    backgroundColor,
                    backgroundColor,
                )
            }

            override fun close() {
                page.close()
            }
        }
    }

    override fun close() {
        runCatching { document.close() }
        pfd?.let { descriptor -> runCatching { descriptor.close() } }
    }
}

internal class PdfiumNativeBackend(context: Context) : PdfNativeBackend {
    private val core = PdfiumCore(context.applicationContext)

    override fun openDocument(file: File): PdfNativeDocument = openDocument(file, password = null)

    override fun openDocument(file: File, password: String?): PdfNativeDocument {
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return try {
            val doc = if (password.isNullOrEmpty()) {
                core.newDocument(pfd)
            } else {
                core.newDocument(pfd, password)
            }
            PdfiumNativeDocument(doc, pfd)
        } catch (t: Throwable) {
            runCatching { pfd.close() }
            throw t
        }
    }

    override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument {
        return PdfiumNativeDocument(core.newDocument(pdfBytes))
    }
}

private class PdfBoxNativeDocument(
    private val document: PDDocument,
    private val maxWidthPx: Int = PdfDocumentSession.MAX_RENDER_WIDTH,
    private val maxHeightPx: Int = PdfDocumentSession.MAX_RENDER_HEIGHT,
    private val maxPixels: Long = PdfDocumentSession.MAX_RENDER_PIXELS,
    private val closeDocument: Boolean = true,
) : PdfNativeDocument {
    private val renderer = PDFRenderer(document)

    // PDFBox renders full pages only; disabling viewport tiling avoids drawing mini full-pages in each tile slot.
    override val supportsRegionRendering: Boolean = false

    override fun getPageCount(): Int = document.numberOfPages

    override fun readPageInfo(index: Int): PdfPageInfo {
        val page = document.getPage(index)
        val box = page.cropBox ?: page.mediaBox
        val normalizedRotation = ((page.rotation % 360) + 360) % 360
        val isQuarterTurn = normalizedRotation == 90 || normalizedRotation == 270
        val visualWidthPt = (if (isQuarterTurn) box.height else box.width).coerceAtLeast(1f)
        val visualHeightPt = (if (isQuarterTurn) box.width else box.height).coerceAtLeast(1f)
        return PdfPageInfo(
            index = index,
            widthPt = visualWidthPt,
            heightPt = visualHeightPt,
        )
    }

    override fun renderPageBitmap(
        index: Int,
        bitmap: Bitmap,
        renderWidth: Int,
        renderHeight: Int,
        renderAnnot: Boolean,
        backgroundColor: Int,
    ) {
        val page = document.getPage(index)
        val box = page.cropBox ?: page.mediaBox ?: return
        val info = readPageInfo(index)
        val requestedScale = (renderWidth.toFloat() / info.widthPt.coerceAtLeast(1f)).coerceAtLeast(0.1f)
        val safeScale = PdfBoxRenderBounds.computeSafeScale(
            pageWidthPt = box.width,
            pageHeightPt = box.height,
            rotationDegrees = page.rotation,
            requestedScale = requestedScale,
            maxWidthPx = maxWidthPx,
            maxHeightPx = maxHeightPx,
            maxPixels = maxPixels,
        ) ?: return
        val rendered = renderer.renderImage(index, safeScale)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(backgroundColor)
            canvas.drawBitmap(
                rendered,
                null,
                Rect(0, 0, renderWidth, renderHeight),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
        } finally {
            if (rendered !== bitmap && !rendered.isRecycled) {
                rendered.recycle()
            }
        }
    }

    override fun close() {
        if (closeDocument) {
            runCatching { document.close() }
        }
    }
}

internal class PdfBoxNativeBackend(
    private val maxWidthPx: Int = PdfDocumentSession.MAX_RENDER_WIDTH,
    private val maxHeightPx: Int = PdfDocumentSession.MAX_RENDER_HEIGHT,
    private val maxPixels: Long = PdfDocumentSession.MAX_RENDER_PIXELS,
) : PdfNativeBackend {
    override fun openDocument(file: File): PdfNativeDocument = openDocument(file, password = null)

    override fun openDocument(file: File, password: String?): PdfNativeDocument {
        val doc = PdfBoxMemory.load(file, password)
        return PdfBoxNativeDocument(doc, maxWidthPx, maxHeightPx, maxPixels)
    }

    override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument {
        PdfBoxRuntime.ensureInitialized()
        return PdfBoxNativeDocument(PDDocument.load(pdfBytes), maxWidthPx, maxHeightPx, maxPixels)
    }

    fun wrapExistingDocument(document: PDDocument): PdfNativeDocument =
        PdfBoxNativeDocument(document, maxWidthPx, maxHeightPx, maxPixels, closeDocument = false)
}

/**
 * Thread-safe PDFium document session.
 *
 * Page dimensions are preloaded off the main thread into an immutable, lock-free snapshot so
 * synchronous UI layout reads (`pageInfo` / `pageSize`) never contend with background rendering.
 * Native PDFium JNI calls are serialized behind [nativeLock], while LRU bitmap cache access and
 * byte accounting are protected by [cacheLock]. Cache hits and bitmap allocations never acquire
 * [nativeLock]; only document swap/close acquire [cacheLock] inside [nativeLock] (strict lock
 * order [nativeLock] -> [cacheLock]) so document replacement and cache invalidation are atomic.
 */
class PdfDocumentSession internal constructor(
    val file: File,
    private val backend: PdfNativeBackend,
    private val maxCacheMemoryBytes: Long = DEFAULT_MAX_CACHE_BYTES,
    private val maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
    private val textBackend: RustPdfEditingBackend? = RustPdfEditingBackend.tryCreate(),
    private val bitmapFactory: (width: Int, height: Int, backgroundColor: Int) -> Bitmap = { w, h, bg ->
        createBitmap(w, h).apply { eraseColor(bg) }
    },
    private val password: String? = null,
    preloadPages: Set<Int>? = null,
) : AutoCloseable {
    private class DocumentState(
        val file: File,
        val document: PdfNativeDocument,
        val pageCount: Int,
        val pageInfos: AtomicReferenceArray<PdfPageInfo?>,
        val defaultWidthPt: Float,
        val defaultHeightPt: Float,
    ) {
        fun pageInfoOrDefault(index: Int): PdfPageInfo {
            if (index !in 0 until pageCount) {
                return PdfPageInfo(
                    index = index.coerceAtLeast(0),
                    widthPt = defaultWidthPt,
                    heightPt = defaultHeightPt,
                )
            }
            return pageInfos.get(index) ?: PdfPageInfo(
                index = index,
                widthPt = defaultWidthPt,
                heightPt = defaultHeightPt,
            )
        }
    }

    private class PreloadedDocument(
        val state: DocumentState,
        val reusedPriorDimensions: Boolean,
    )

    @JvmOverloads
    constructor(
        context: Context,
        file: File,
        maxCacheMemoryBytes: Long = DEFAULT_MAX_CACHE_BYTES,
        maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
        textBackend: RustPdfEditingBackend? = RustPdfEditingBackend.tryCreate(),
        password: String? = null,
        preloadPages: Set<Int>? = null,
    ) : this(
        file = file,
        backend = PdfiumNativeBackend(context),
        maxCacheMemoryBytes = maxCacheMemoryBytes,
        maxCacheEntries = maxCacheEntries,
        textBackend = textBackend,
        password = password,
        preloadPages = preloadPages,
    )

    private sealed interface InFlightRenderOutcome {
        data class Completed(val bitmap: Bitmap?) : InFlightRenderOutcome

        data object Retry : InFlightRenderOutcome
    }

    internal val nativeLock = Any()
    private val cacheLock = Any()
    private val inFlightLock = Any()
    private val renderMutex = Mutex()
    private val inFlightRenders = HashMap<String, CompletableDeferred<InFlightRenderOutcome>>()

    @Volatile
    private var documentState: DocumentState? = null

    @Volatile
    private var isClosed = false

    private val _pageInfoVersion = MutableStateFlow(0)
    val pageInfoVersion: StateFlow<Int> = _pageInfoVersion.asStateFlow()

    private var currentCacheBytes: Long = 0L
    private var cacheEpoch: Long = 0L

    /**
     * Memory-bounded and count-bounded LRU bitmap cache.
     * Retains active rendering bitmaps with strict byte-accounting.
     * Evicted bitmaps are dereferenced to allow ART GC collection via NativeAllocationRegistry,
     * preventing 'Cannot draw recycled bitmap' crashes on active Compose render passes.
     */
    private val bitmapCache = LinkedHashMap<String, Bitmap>(16, 0.75f, true)

    @Volatile
    var pageCount: Int = 0
        private set

    init {
        val opened = openAndPreloadDocument(file, preloadPages = preloadPages)
        documentState = opened.state
        pageCount = opened.state.pageCount
    }

    val cachedEntriesCount: Int
        get() = synchronized(cacheLock) { bitmapCache.size }

    val currentCacheSizeBytes: Long
        get() = synchronized(cacheLock) { currentCacheBytes }

    val isSessionClosed: Boolean
        get() = isClosed

    /**
     * Returns page dimension metadata in PDF points from the lock-free snapshot.
     * Never acquires the native PDFium render lock on the caller thread.
     * Returns exact hydrated dimensions when available, or seeded default dimensions for
     * valid unhydrated indices.
     */
    fun pageInfo(index: Int): PdfPageInfo {
        if (isClosed) return fallbackPageInfo(index)
        val state = documentState ?: return fallbackPageInfo(index)
        if (index !in 0 until state.pageCount) return fallbackPageInfo(index)
        return state.pageInfoOrDefault(index)
    }

    /**
     * Returns the size of the given page in PDF points.
     */
    fun pageSize(index: Int): PdfPointSize {
        val info = pageInfo(index)
        return PdfPointSize(info.widthPt, info.heightPt)
    }

    /**
     * Returns exact hydrated page metadata for [index], loading it under [nativeLock] if not yet
     * hydrated. Intended for background/IO callers (such as preview generators) that need exact
     * rotated dimensions before rendering; Compose UI callers should use lock-free [pageInfo].
     */
    fun ensurePageInfo(index: Int): PdfPageInfo {
        if (isClosed) return fallbackPageInfo(index)
        val state = documentState ?: return fallbackPageInfo(index)
        if (index !in 0 until state.pageCount) return fallbackPageInfo(index)
        state.pageInfos.get(index)?.let { return it }

        var changedFromDefault = false
        val hydrated = synchronized(nativeLock) {
            if (isClosed || documentState !== state) return state.pageInfoOrDefault(index)
            state.pageInfos.get(index) ?: readSafePageInfo(state.document, index).also { loaded ->
                state.pageInfos.set(index, loaded)
                changedFromDefault = dimensionsDifferFromDefault(loaded, state)
            }
        }
        if (changedFromDefault) {
            _pageInfoVersion.update { it + 1 }
        }
        return hydrated
    }

    /**
     * Cooperatively hydrates remaining unhydrated page dimensions in small batches while
     * yielding [nativeLock] between batches so active page renders take priority.
     */
    fun hydratePageDimensions(
        batchSize: Int = DEFAULT_HYDRATION_BATCH_SIZE,
        shouldContinue: () -> Boolean = { true },
    ) {
        val clampedBatchSize = batchSize.coerceAtLeast(1)
        val state = documentState ?: return
        val total = state.pageCount
        if (isClosed || total <= 0) return

        var cursor = 0
        while (cursor < total && !isClosed && shouldContinue() && !Thread.currentThread().isInterrupted) {
            if (documentState !== state) return
            val batch = ArrayList<Int>(clampedBatchSize)
            while (cursor < total && batch.size < clampedBatchSize) {
                if (state.pageInfos.get(cursor) == null) {
                    batch.add(cursor)
                }
                cursor++
            }
            if (batch.isEmpty()) break

            var changedFromDefault = false
            val aborted = synchronized(nativeLock) {
                if (isClosed || documentState !== state || !shouldContinue()) {
                    true
                } else {
                    for (idx in batch) {
                        if (state.pageInfos.get(idx) == null) {
                            val loaded = readSafePageInfo(state.document, idx)
                            state.pageInfos.set(idx, loaded)
                            if (dimensionsDifferFromDefault(loaded, state)) {
                                changedFromDefault = true
                            }
                        }
                    }
                    false
                }
            }
            if (changedFromDefault) {
                _pageInfoVersion.update { it + 1 }
            }
            if (aborted) return
            if (cursor < total) {
                Thread.yield()
            }
        }
    }

    private data class RenderCacheRequest(
        val alignedWidth: Int,
        val key: String,
    )

    private sealed interface SingleRenderAttempt {
        data class Rendered(val bitmap: Bitmap?) : SingleRenderAttempt

        data object RetryGeneration : SingleRenderAttempt
    }

    private fun buildRenderCacheRequest(
        index: Int,
        targetWidthPx: Int,
        renderAnnot: Boolean,
        backgroundColor: Int,
    ): RenderCacheRequest {
        // Align width to 4 pixels (16 bytes in ARGB_8888) for 16k kernel stride alignment
        val requested = targetWidthPx.coerceIn(MIN_RENDER_WIDTH, MAX_RENDER_WIDTH)
        val alignedWidth = (requested + 3) and 3.inv()
        val key = "$index@${alignedWidth}_${renderAnnot}_$backgroundColor"
        return RenderCacheRequest(alignedWidth = alignedWidth, key = key)
    }

    private inline fun executeSingleRenderAttempt(
        index: Int,
        alignedWidth: Int,
        renderAnnot: Boolean,
        backgroundColor: Int,
        key: String,
        checkActive: () -> Unit = {},
    ): SingleRenderAttempt {
        val state: DocumentState
        val startEpoch: Long
        synchronized(cacheLock) {
            if (isClosed) return SingleRenderAttempt.Rendered(null)
            state = documentState ?: return SingleRenderAttempt.Rendered(null)
            if (index !in 0 until state.pageCount) return SingleRenderAttempt.Rendered(null)

            val cached = bitmapCache[key]
            if (cached != null) {
                if (!cached.isRecycled) return SingleRenderAttempt.Rendered(cached)
                bitmapCache.remove(key)
                currentCacheBytes = (currentCacheBytes - bitmapByteCount(cached)).coerceAtLeast(0L)
            }
            startEpoch = cacheEpoch
        }

        var info = state.pageInfos.get(index)
        return try {
            if (info == null) {
                var infoGenMismatch = false
                val hydrated = synchronized(nativeLock) {
                    val current = documentState
                    if (isClosed || current == null) {
                        null
                    } else if (current !== state) {
                        infoGenMismatch = true
                        null
                    } else {
                        current.pageInfos.get(index) ?: readSafePageInfo(current.document, index).also { loaded ->
                            current.pageInfos.set(index, loaded)
                        }
                    }
                }
                if (infoGenMismatch) {
                    return SingleRenderAttempt.RetryGeneration
                }
                if (hydrated == null) return SingleRenderAttempt.Rendered(null)
                if (dimensionsDifferFromDefault(hydrated, state)) {
                    _pageInfoVersion.update { it + 1 }
                }
                info = hydrated
            }

            checkActive()
            if (isClosed) return SingleRenderAttempt.Rendered(null)
            if (documentState !== state) return SingleRenderAttempt.RetryGeneration

            val (renderW, renderH) = computeSafeRenderDimensions(info, alignedWidth)
            val bitmap = bitmapFactory(renderW, renderH, backgroundColor)

            var generationMismatch = false
            val rendered = try {
                synchronized(nativeLock) {
                    val current = documentState
                    if (isClosed || current == null) {
                        false
                    } else if (current !== state) {
                        // Document was reloaded between snapshot read and nativeLock acquisition;
                        // retry against the new DocumentState so geometry and document stay matched.
                        generationMismatch = true
                        false
                    } else {
                        current.document.renderPageBitmap(index, bitmap, renderW, renderH, renderAnnot, backgroundColor)
                        true
                    }
                }
            } catch (t: Throwable) {
                recycleUnpublishedBitmap(bitmap)
                throw t
            }
            if (generationMismatch) {
                recycleUnpublishedBitmap(bitmap)
                return SingleRenderAttempt.RetryGeneration
            }
            if (!rendered) {
                recycleUnpublishedBitmap(bitmap)
                return SingleRenderAttempt.Rendered(null)
            }

            // Track memory and store in LRU cache under cacheLock only
            val bytes = bitmapByteCount(bitmap)
            synchronized(cacheLock) {
                if (!isClosed && documentState === state && cacheEpoch == startEpoch) {
                    val old = bitmapCache.put(key, bitmap)
                    if (old != null) {
                        currentCacheBytes = (currentCacheBytes - bitmapByteCount(old)).coerceAtLeast(0L)
                    }
                    currentCacheBytes += bytes
                    trimCacheLocked()
                }
            }
            SingleRenderAttempt.Rendered(bitmap)
        } catch (_: OutOfMemoryError) {
            clearCache()
            SingleRenderAttempt.Rendered(null)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            runCatching { android.util.Log.w("PdfDocumentSession", "Page render failed for page $index", e) }
            SingleRenderAttempt.Rendered(null)
        }
    }

    /**
     * Renders a page bitmap at the requested width in pixels.
     * Aligns bitmap width to a 4-pixel (16-byte ARGB_8888) row stride and backs results
     * with a memory-bounded LRU cache.
     */
    fun renderPage(
        index: Int,
        targetWidthPx: Int,
        renderAnnot: Boolean = true,
        backgroundColor: Int = Color.WHITE,
    ): Bitmap? {
        val request = buildRenderCacheRequest(index, targetWidthPx, renderAnnot, backgroundColor)
        while (true) {
            when (
                val attempt = executeSingleRenderAttempt(
                    index = index,
                    alignedWidth = request.alignedWidth,
                    renderAnnot = renderAnnot,
                    backgroundColor = backgroundColor,
                    key = request.key,
                )
            ) {
                is SingleRenderAttempt.Rendered -> return attempt.bitmap
                SingleRenderAttempt.RetryGeneration -> continue
            }
        }
    }

    /**
     * Overload matching 2-parameter signature for backwards compatibility.
     */
    fun renderPage(index: Int, targetWidthPx: Int): Bitmap? =
        renderPage(index, targetWidthPx, renderAnnot = true, backgroundColor = Color.WHITE)

    /**
     * Coroutine-friendly suspending page render path.
     *
     * Fast-paths LRU cache hits under [cacheLock] without acquiring [renderMutex] or [nativeLock].
     * Concurrent requests for the same cache key coalesce onto a single in-flight render.
     * Waiting callers gate behind cancellable [renderMutex] before allocating any [Bitmap] or
     * entering [nativeLock], so cancelled off-screen requests perform zero bitmap allocations
     * and zero native PDFium render calls.
     */
    suspend fun renderPageSuspend(
        index: Int,
        targetWidthPx: Int,
        renderAnnot: Boolean = true,
        backgroundColor: Int = Color.WHITE,
    ): Bitmap? {
        val request = buildRenderCacheRequest(index, targetWidthPx, renderAnnot, backgroundColor)
        val alignedWidth = request.alignedWidth
        val key = request.key

        while (true) {
            currentCoroutineContext().ensureActive()

            // Fast path: cache hit without touching renderMutex or nativeLock.
            synchronized(cacheLock) {
                if (isClosed) {
                    return null
                }
                val state = documentState ?: return null
                if (index !in 0 until state.pageCount) {
                    return null
                }
                val cached = bitmapCache[key]
                if (cached != null) {
                    if (!cached.isRecycled) return cached
                    bitmapCache.remove(key)
                    currentCacheBytes = (currentCacheBytes - bitmapByteCount(cached)).coerceAtLeast(0L)
                }
            }

            // Coalesce concurrent suspending requests with the same cache key.
            var existingInFlight: CompletableDeferred<InFlightRenderOutcome>? = null
            var ownDeferred: CompletableDeferred<InFlightRenderOutcome>? = null
            synchronized(inFlightLock) {
                val active = inFlightRenders[key]
                if (active != null && !active.isCompleted) {
                    existingInFlight = active
                } else {
                    val created = CompletableDeferred<InFlightRenderOutcome>()
                    inFlightRenders[key] = created
                    ownDeferred = created
                }
            }

            val inFlight = existingInFlight
            if (inFlight != null) {
                when (val outcome = inFlight.await()) {
                    is InFlightRenderOutcome.Completed -> return outcome.bitmap
                    InFlightRenderOutcome.Retry -> continue
                }
            }

            val deferred = ownDeferred ?: continue
            var completedOutcome: InFlightRenderOutcome = InFlightRenderOutcome.Retry
            try {
                val result = renderPageSuspendExclusive(
                    index = index,
                    alignedWidth = alignedWidth,
                    renderAnnot = renderAnnot,
                    backgroundColor = backgroundColor,
                    key = key,
                )
                completedOutcome = InFlightRenderOutcome.Completed(result)
                return result
            } finally {
                synchronized(inFlightLock) {
                    if (inFlightRenders[key] === deferred) {
                        inFlightRenders.remove(key)
                    }
                }
                deferred.complete(completedOutcome)
            }
        }
    }

    /**
     * Renders a single high-DPI tile region of a zoomed PDF page using the session's
     * serialized native mutex and stores it in [tileCache]. Returns null if canceled,
     * closed, or out of bounds.
     */
    suspend fun renderTileSuspend(
        spec: TileSpec,
        tileCache: TiledPageBitmapCache,
        renderAnnot: Boolean = true,
        backgroundColor: Int = Color.WHITE,
    ): Bitmap? {
        return renderTilesSuspend(
            specs = listOf(spec),
            tileCache = tileCache,
            renderAnnot = renderAnnot,
            backgroundColor = backgroundColor,
        )[spec.key]
    }

    /**
     * Renders a batch of high-DPI tile regions grouped by page index so the native PDFium page
     * handle is opened once per page batch and always closed in a `finally` block. Checks
     * coroutine cancellation between tiles so stale viewports bail out promptly.
     */
    suspend fun renderTilesSuspend(
        specs: List<TileSpec>,
        tileCache: TiledPageBitmapCache,
        renderAnnot: Boolean = true,
        backgroundColor: Int = Color.WHITE,
    ): Map<TileKey, Bitmap> {
        if (specs.isEmpty()) return emptyMap()

        val results = LinkedHashMap<TileKey, Bitmap>(specs.size)
        val uncached = ArrayList<TileSpec>(specs.size)
        val seenUncached = HashSet<TileKey>(specs.size)
        for (spec in specs) {
            val cached = tileCache.get(spec.key)
            if (cached != null) {
                results[spec.key] = cached
            } else if (seenUncached.add(spec.key)) {
                uncached.add(spec)
            }
        }
        if (uncached.isEmpty()) return results
        currentCoroutineContext().ensureActive()

        return withContext(Dispatchers.IO) {
            renderMutex.withLock {
                val ctx = currentCoroutineContext()
                ctx.ensureActive()

                val remainingByPage = LinkedHashMap<Int, MutableList<TileSpec>>()
                for (spec in uncached) {
                    val cached = tileCache.get(spec.key)
                    if (cached != null) {
                        results[spec.key] = cached
                    } else {
                        remainingByPage.getOrPut(spec.key.pageIndex) { ArrayList() }.add(spec)
                    }
                }
                if (remainingByPage.isEmpty()) return@withLock results

                val state = synchronized(cacheLock) {
                    if (isClosed) null else documentState
                } ?: return@withLock results
                if (!state.document.supportsRegionRendering) return@withLock results

                for ((pageIndex, pageSpecs) in remainingByPage) {
                    ctx.ensureActive()
                    if (pageIndex !in 0 until state.pageCount) continue

                    val renderedForPage = ArrayList<Pair<TileKey, Bitmap>>(pageSpecs.size)
                    var outOfMemory = false
                    try {
                        synchronized(nativeLock) {
                            if (isClosed || documentState !== state) return@synchronized
                            val nativePage = try {
                                state.document.openPageForRegionRendering(pageIndex)
                            } catch (ce: kotlinx.coroutines.CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                android.util.Log.w("PdfDocumentSession", "Tile page open failed on page $pageIndex", t)
                                null
                            } ?: return@synchronized

                            try {
                                for (spec in pageSpecs) {
                                    ctx.ensureActive()
                                    if (isClosed || documentState !== state) break
                                    val tileW = spec.widthPx.coerceIn(1, TiledPageLayout.TILE_SIZE_PX * 2)
                                    val tileH = spec.heightPx.coerceIn(1, TiledPageLayout.TILE_SIZE_PX * 2)
                                    val bmp = try {
                                        bitmapFactory(tileW, tileH, backgroundColor)
                                    } catch (_: OutOfMemoryError) {
                                        outOfMemory = true
                                        break
                                    }
                                    try {
                                        nativePage.renderRegion(
                                            bitmap = bmp,
                                            startX = -spec.srcX,
                                            startY = -spec.srcY,
                                            fullPageWidth = spec.fullPageWidthPx,
                                            fullPageHeight = spec.fullPageHeightPx,
                                            renderAnnot = renderAnnot,
                                            backgroundColor = backgroundColor,
                                        )
                                        if (!bmp.isRecycled) {
                                            renderedForPage.add(spec.key to bmp)
                                        }
                                    } catch (ce: kotlinx.coroutines.CancellationException) {
                                        recycleUnpublishedBitmap(bmp)
                                        throw ce
                                    } catch (_: OutOfMemoryError) {
                                        recycleUnpublishedBitmap(bmp)
                                        outOfMemory = true
                                        break
                                    } catch (t: Throwable) {
                                        recycleUnpublishedBitmap(bmp)
                                        android.util.Log.w(
                                            "PdfDocumentSession",
                                            "Tile render failed on page $pageIndex",
                                            t,
                                        )
                                    }
                                }
                            } finally {
                                runCatching { nativePage.close() }
                            }
                        }
                    } finally {
                        for ((key, bmp) in renderedForPage) {
                            if (!bmp.isRecycled) {
                                tileCache.put(key, bmp)
                                results[key] = bmp
                            }
                        }
                    }
                    if (outOfMemory) {
                        tileCache.clear()
                        break
                    }
                }
                results
            }
        }
    }

    private suspend fun renderPageSuspendExclusive(
        index: Int,
        alignedWidth: Int,
        renderAnnot: Boolean,
        backgroundColor: Int,
        key: String,
    ): Bitmap? {
        while (true) {
            currentCoroutineContext().ensureActive()
            val attempt = renderMutex.withLock {
                currentCoroutineContext().ensureActive()
                executeSingleRenderAttempt(
                    index = index,
                    alignedWidth = alignedWidth,
                    renderAnnot = renderAnnot,
                    backgroundColor = backgroundColor,
                    key = key,
                    checkActive = { currentCoroutineContext().ensureActive() },
                )
            }
            when (attempt) {
                is SingleRenderAttempt.Rendered -> return attempt.bitmap
                SingleRenderAttempt.RetryGeneration -> continue
            }
        }
    }

    private fun recycleUnpublishedBitmap(bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            runCatching { bitmap.recycle() }
        }
    }

    /**
     * Renders [pageIndex] from an in-memory compiled PDF byte array using this session's
     * PDFium instance and exact dimension/stride-alignment sampling as [renderPage], avoiding
     * disk scratch files. When [reuseBitmap] is mutable, non-recycled, ARGB_8888, and matches
     * the computed render dimensions, it is cleared and reused in place instead of allocating
     * a fresh [Bitmap].
     */
    fun renderMemoryPdfPage(
        pdfBytes: ByteArray,
        pageIndex: Int = 0,
        targetWidthPx: Int,
        renderAnnot: Boolean = true,
        backgroundColor: Int = Color.WHITE,
        reuseBitmap: Bitmap? = null,
    ): Bitmap? {
        if (isClosed || pdfBytes.isEmpty()) return null
        val requested = targetWidthPx.coerceIn(MIN_RENDER_WIDTH, MAX_RENDER_WIDTH)
        val alignedWidth = (requested + 3) and 3.inv()
        var memDoc: PdfNativeDocument? = null
        return try {
            val info = synchronized(nativeLock) {
                if (isClosed) return null
                val doc = backend.openMemoryDocument(pdfBytes)
                memDoc = doc
                val count = doc.getPageCount()
                if (pageIndex !in 0 until count) return null
                doc.readPageInfo(pageIndex)
            }
            val (renderW, renderH) = computeSafeRenderDimensions(info, alignedWidth)
            val reusableBitmap = reuseBitmap?.takeIf {
                !it.isRecycled &&
                    it.isMutable &&
                    it.width == renderW &&
                    it.height == renderH &&
                    it.config == Bitmap.Config.ARGB_8888
            }
            val canReuse = reusableBitmap != null
            val bitmap = reusableBitmap?.apply { eraseColor(backgroundColor) }
                ?: bitmapFactory(renderW, renderH, backgroundColor)

            val rendered = try {
                synchronized(nativeLock) {
                    val doc = memDoc
                    if (isClosed || doc == null) {
                        false
                    } else {
                        doc.renderPageBitmap(pageIndex, bitmap, renderW, renderH, renderAnnot, backgroundColor)
                        true
                    }
                }
            } catch (t: Throwable) {
                if (!canReuse && !bitmap.isRecycled) bitmap.recycle()
                throw t
            }
            if (rendered) {
                bitmap
            } else {
                if (!canReuse && !bitmap.isRecycled) bitmap.recycle()
                null
            }
        } catch (_: OutOfMemoryError) {
            clearCache()
            null
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            runCatching { android.util.Log.w("PdfDocumentSession", "Memory page render failed for page $pageIndex", e) }
            null
        } finally {
            memDoc?.let { doc ->
                synchronized(nativeLock) {
                    runCatching { doc.close() }
                }
            }
        }
    }

    /** Extracts page text through the same native engine used by the editor. */
    fun extractText(index: Int): String {
        val state = documentState ?: return ""
        if (isClosed || index !in 0 until state.pageCount) return ""
        val targetFile = state.file

        return runCatching {
            textBackend?.openIsolatedSession(targetFile)?.use { it.extractPageText(index) }.orEmpty()
        }.getOrDefault("")
    }

    private fun invalidatePagesLocked(pages: Set<Int>) {
        if (pages.isEmpty()) return
        val prefixes = pages.map { "$it@" }
        val iterator = bitmapCache.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (prefixes.any { entry.key.startsWith(it) }) {
                currentCacheBytes = (currentCacheBytes - bitmapByteCount(entry.value)).coerceAtLeast(0L)
                iterator.remove()
            }
        }
        cacheEpoch++
    }

    /**
     * Reopens the native PDFium handle against [newFile] in place while preserving cached bitmaps
     * and preloaded page dimensions for untouched pages whenever [invalidatedPages] is provided
     * and page count is unchanged.
     * Opens the new file descriptor, native document, and page-dimension snapshot before acquiring
     * the swap lock, updates the document snapshot and cache invalidation atomically (falling back
     * to full preloading outside [nativeLock] if a concurrent reload raced), then closes old
     * handles after releasing all locks.
     */
    fun reloadDocument(
        newFile: File = file,
        invalidatedPages: Set<Int>? = null,
        preloadPages: Set<Int>? = null,
    ): Boolean {
        if (isClosed) return false
        val priorSnapshot = documentState
        val opened = runCatching {
            openAndPreloadDocument(
                targetFile = newFile,
                priorState = priorSnapshot,
                invalidatedPages = invalidatedPages,
                preloadPages = preloadPages,
            )
        }.getOrNull() ?: return false

        var candidateState = opened.state
        var usedPriorSnapshot = opened.reusedPriorDimensions
        var oldState: DocumentState? = null

        try {
            while (true) {
                var needsRaceRefresh = false
                val committed = synchronized(nativeLock) {
                    if (isClosed) {
                        false
                    } else {
                        val current = documentState
                        if (usedPriorSnapshot && current !== priorSnapshot) {
                            needsRaceRefresh = true
                            false
                        } else {
                            oldState = current
                            val oldPageCount = current?.pageCount ?: 0
                            val newPageCount = candidateState.pageCount
                            synchronized(cacheLock) {
                                documentState = candidateState
                                pageCount = newPageCount
                                if (current === priorSnapshot && invalidatedPages != null && newPageCount == oldPageCount) {
                                    invalidatePagesLocked(invalidatedPages)
                                } else {
                                    clearCacheLocked()
                                }
                            }
                            true
                        }
                    }
                }
                if (committed) {
                    break
                }
                if (!needsRaceRefresh || isClosed) {
                    runCatching { candidateState.document.close() }
                    return false
                }
                // Another reload replaced documentState while we preloaded outside nativeLock.
                // Discard any dimensions copied from the stale priorSnapshot, keeping already-read
                // invalidatedPages and preloading only the bounded window (all pages if <= threshold)
                // outside nativeLock so unhydrated slots remain lazy without committing stale data.
                val count = candidateState.pageCount
                val refreshedInfos = AtomicReferenceArray<PdfPageInfo?>(count)
                val targetWindow = if (count <= EAGER_PRELOAD_THRESHOLD) {
                    (0 until count).toSet()
                } else {
                    resolvePreloadPages(count, preloadPages)
                }
                var seededDefault: PdfPageInfo? = null
                if (invalidatedPages != null) {
                    for (idx in invalidatedPages) {
                        if (idx in 0 until count) {
                            val existing = candidateState.pageInfos.get(idx)
                            if (existing != null) {
                                refreshedInfos.set(idx, existing)
                                if (seededDefault == null) seededDefault = existing
                            }
                        }
                    }
                }
                for (idx in targetWindow.sorted()) {
                    if (idx in 0 until count && refreshedInfos.get(idx) == null) {
                        val loaded = readSafePageInfo(candidateState.document, idx)
                        refreshedInfos.set(idx, loaded)
                        if (seededDefault == null) seededDefault = loaded
                    }
                }
                val fallback = seededDefault ?: fallbackPageInfo(0)
                candidateState = DocumentState(
                    file = candidateState.file,
                    document = candidateState.document,
                    pageCount = count,
                    pageInfos = refreshedInfos,
                    defaultWidthPt = fallback.widthPt,
                    defaultHeightPt = fallback.heightPt,
                )
                usedPriorSnapshot = false
            }
        } catch (e: Exception) {
            runCatching { android.util.Log.w("PdfDocumentSession", "Failed to reload PDF document", e) }
            runCatching { candidateState.document.close() }
            return false
        }

        _pageInfoVersion.update { it + 1 }
        runCatching { oldState?.document?.close() }
        return true
    }

    /**
     * Clears all cached bitmaps from the cache map.
     * Bitmaps are dereferenced for ART GC reclamation without calling .recycle(),
     * preventing 'Canvas: trying to use a recycled bitmap' crashes on active Compose render passes.
     */
    fun clearCache() = synchronized(cacheLock) {
        clearCacheLocked()
    }

    private fun clearCacheLocked() {
        bitmapCache.clear()
        currentCacheBytes = 0L
        cacheEpoch++
    }

    private fun openAndPreloadDocument(
        targetFile: File,
        priorState: DocumentState? = null,
        invalidatedPages: Set<Int>? = null,
        preloadPages: Set<Int>? = null,
    ): PreloadedDocument {
        val doc = backend.openDocument(targetFile, password)
        return try {
            val count = doc.getPageCount().coerceAtLeast(0)
            val canReusePrior = count > 0 &&
                invalidatedPages != null &&
                priorState != null &&
                priorState.pageCount == count
            val infos = AtomicReferenceArray<PdfPageInfo?>(count)
            var defaultWidthPt = DEFAULT_PAGE_WIDTH_PT
            var defaultHeightPt = DEFAULT_PAGE_HEIGHT_PT

            if (count > 0) {
                if (canReusePrior) {
                    defaultWidthPt = priorState.defaultWidthPt
                    defaultHeightPt = priorState.defaultHeightPt
                    for (index in 0 until count) {
                        if (index in invalidatedPages) {
                            infos.set(index, readSafePageInfo(doc, index))
                        } else {
                            infos.set(index, priorState.pageInfos.get(index))
                        }
                    }
                } else {
                    val pagesToPreload = resolvePreloadPages(count, preloadPages)
                    var seeded = false
                    for (index in pagesToPreload.sorted()) {
                        val loaded = readSafePageInfo(doc, index)
                        infos.set(index, loaded)
                        if (!seeded) {
                            defaultWidthPt = loaded.widthPt
                            defaultHeightPt = loaded.heightPt
                            seeded = true
                        }
                    }
                }
            }

            PreloadedDocument(
                state = DocumentState(
                    file = targetFile,
                    document = doc,
                    pageCount = count,
                    pageInfos = infos,
                    defaultWidthPt = defaultWidthPt,
                    defaultHeightPt = defaultHeightPt,
                ),
                reusedPriorDimensions = canReusePrior,
            )
        } catch (t: Throwable) {
            runCatching { doc.close() }
            throw t
        }
    }

    private fun resolvePreloadPages(pageCount: Int, requested: Set<Int>?): Set<Int> {
        if (pageCount <= 0) return emptySet()
        if (requested != null) {
            val valid = requested.filterTo(LinkedHashSet()) { it in 0 until pageCount }
            return if (valid.isNotEmpty()) valid else setOf(0)
        }
        return defaultPreloadWindow(targetPage = 0, pageCount = pageCount)
    }

    private fun dimensionsDifferFromDefault(info: PdfPageInfo, state: DocumentState): Boolean {
        return abs(info.widthPt - state.defaultWidthPt) > DIMENSION_EPSILON_PT ||
            abs(info.heightPt - state.defaultHeightPt) > DIMENSION_EPSILON_PT
    }

    private fun readSafePageInfo(doc: PdfNativeDocument, index: Int): PdfPageInfo {
        return runCatching {
            val raw = doc.readPageInfo(index)
            PdfPageInfo(
                index = index,
                widthPt = raw.widthPt.takeIf { it.isFinite() && it > 0f }?.coerceAtLeast(1f) ?: DEFAULT_PAGE_WIDTH_PT,
                heightPt = raw.heightPt.takeIf { it.isFinite() && it > 0f }?.coerceAtLeast(1f) ?: DEFAULT_PAGE_HEIGHT_PT,
            )
        }.getOrElse { fallbackPageInfo(index) }
    }

    private fun fallbackPageInfo(index: Int): PdfPageInfo = PdfPageInfo(
        index = index.coerceAtLeast(0),
        widthPt = 612f,
        heightPt = 792f,
    )

    private fun trimCacheLocked() {
        while (bitmapCache.size > maxCacheEntries || (currentCacheBytes > maxCacheMemoryBytes && bitmapCache.isNotEmpty())) {
            val iterator = bitmapCache.entries.iterator()
            if (!iterator.hasNext()) break
            val eldest = iterator.next()
            val bmp = eldest.value
            currentCacheBytes = (currentCacheBytes - bitmapByteCount(bmp)).coerceAtLeast(0L)
            iterator.remove()
        }
    }

    private fun bitmapByteCount(bitmap: Bitmap): Long {
        return bitmap.allocationByteCount.toLong().coerceAtLeast(bitmap.byteCount.toLong())
    }

    override fun close() {
        val docToClose = synchronized(nativeLock) {
            if (isClosed) {
                null
            } else {
                val existing = documentState
                synchronized(cacheLock) {
                    isClosed = true
                    documentState = null
                    pageCount = 0
                    clearCacheLocked()
                }
                existing?.document
            }
        }
        runCatching { docToClose?.close() }
    }

    companion object {
        const val DEFAULT_MAX_CACHE_BYTES = 48L * 1024L * 1024L // 48 MB
        const val DEFAULT_MAX_CACHE_ENTRIES = 16
        const val EAGER_PRELOAD_THRESHOLD = 3
        const val DEFAULT_HYDRATION_BATCH_SIZE = 8
        private const val DEFAULT_PAGE_WIDTH_PT = 612f
        private const val DEFAULT_PAGE_HEIGHT_PT = 792f
        private const val DIMENSION_EPSILON_PT = 0.5f
        const val MIN_RENDER_WIDTH = 120
        const val MAX_RENDER_WIDTH = 2048
        const val MIN_RENDER_HEIGHT = 120
        const val MAX_RENDER_HEIGHT = 3072
        const val MAX_RENDER_PIXELS = 4_194_304L // ~16.8 MB max per ARGB_8888 bitmap, safely under GL texture limits

        /**
         * Returns a bounded O(1) preload window (at most [EAGER_PRELOAD_THRESHOLD] pages)
         * centered around [targetPage], or all pages when [pageCount] <= [EAGER_PRELOAD_THRESHOLD].
         */
        fun defaultPreloadWindow(targetPage: Int, pageCount: Int): Set<Int> {
            if (pageCount <= 0) return emptySet()
            if (pageCount <= EAGER_PRELOAD_THRESHOLD) {
                return (0 until pageCount).toSet()
            }
            val clamped = targetPage.coerceIn(0, pageCount - 1)
            return when {
                clamped <= 0 -> setOf(0, 1, 2)
                clamped >= pageCount - 1 -> setOf(pageCount - 3, pageCount - 2, pageCount - 1)
                else -> setOf(clamped - 1, clamped, clamped + 1)
            }
        }

        internal fun computeSafeRenderDimensions(info: PdfPageInfo, targetWidthPx: Int): Pair<Int, Int> {
            val safeWidthPt = info.widthPt.coerceAtLeast(1f).toDouble()
            val safeHeightPt = info.heightPt.coerceAtLeast(1f).toDouble()
            val aspect = safeHeightPt / safeWidthPt
            val maxWForHeight = MAX_RENDER_HEIGHT / aspect
            val maxWForPixels = sqrt(MAX_RENDER_PIXELS.toDouble() / aspect)
            val idealW = minOf(
                targetWidthPx.coerceIn(MIN_RENDER_WIDTH, MAX_RENDER_WIDTH).toDouble(),
                maxWForHeight,
                maxWForPixels,
            )
            var renderW = (idealW.toInt().coerceIn(MIN_RENDER_WIDTH, MAX_RENDER_WIDTH)) and 3.inv()
            var renderH = (renderW * aspect).roundToInt().coerceIn(MIN_RENDER_HEIGHT, MAX_RENDER_HEIGHT)
            if (renderW.toLong() * renderH.toLong() > MAX_RENDER_PIXELS) {
                renderH = (MAX_RENDER_PIXELS / renderW).toInt().coerceIn(MIN_RENDER_HEIGHT, MAX_RENDER_HEIGHT)
            }
            return renderW to renderH
        }

        fun safePageSize(info: PdfPageInfo, maxWidth: Int): Pair<Int, Int> {
            val width = max(1, maxWidth)
            val alignedWidth = (width + 3) and 3.inv()
            val height = (alignedWidth * info.heightPt / info.widthPt).roundToInt().coerceAtLeast(1)
            return alignedWidth to height
        }

        internal fun isAndroidDeviceRuntime(): Boolean =
            android.os.Build.FINGERPRINT != null &&
                !android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true) &&
                System.getProperty("java.vm.name")?.contains("Dalvik", ignoreCase = true) == true

        /**
         * Opens a [PdfDocumentSession] preferring native PDFium on Android devices and falling
         * back to a single scoped PDFBox session when PDFium rejects the document/password or when
         * running on JVM/Robolectric without native PDFium libraries.
         */
        fun openWithFallback(
            context: Context,
            file: File,
            password: String? = null,
            maxCacheMemoryBytes: Long = DEFAULT_MAX_CACHE_BYTES,
            maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
            textBackend: RustPdfEditingBackend? = null,
            preloadPages: Set<Int>? = null,
        ): PdfDocumentSession {
            PdfBoxRuntime.registerContext(context)
            if (isAndroidDeviceRuntime()) {
                val pdfiumSession = runCatching {
                    PdfDocumentSession(
                        context = context,
                        file = file,
                        maxCacheMemoryBytes = maxCacheMemoryBytes,
                        maxCacheEntries = maxCacheEntries,
                        textBackend = textBackend,
                        password = password,
                        preloadPages = preloadPages,
                    )
                }.getOrNull()
                if (pdfiumSession != null) return pdfiumSession
            }
            return PdfDocumentSession(
                file = file,
                backend = PdfBoxNativeBackend(),
                maxCacheMemoryBytes = maxCacheMemoryBytes,
                maxCacheEntries = maxCacheEntries,
                textBackend = textBackend,
                password = password,
                preloadPages = preloadPages,
            )
        }

        internal fun createForTesting(
            pageInfos: List<PdfPageInfo>,
            pageBitmap: Bitmap? = null,
            file: File = File("test.pdf"),
        ): PdfDocumentSession {
            val orderedInfos = pageInfos.sortedBy { it.index }
            val testDoc = object : PdfNativeDocument {
                override fun getPageCount(): Int = orderedInfos.size

                override fun readPageInfo(index: Int): PdfPageInfo =
                    orderedInfos.firstOrNull { it.index == index }
                        ?: orderedInfos.getOrNull(index)
                        ?: PdfPageInfo(index = index.coerceAtLeast(0), widthPt = 612f, heightPt = 792f)

                override fun renderPageBitmap(
                    index: Int,
                    bitmap: Bitmap,
                    renderWidth: Int,
                    renderHeight: Int,
                    renderAnnot: Boolean,
                    backgroundColor: Int,
                ) {
                    if (pageBitmap == null) {
                        error("No test bitmap configured")
                    }
                }

                override fun close() = Unit
            }
            val testBackend = object : PdfNativeBackend {
                override fun openDocument(file: File): PdfNativeDocument = testDoc

                override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument = testDoc
            }
            return PdfDocumentSession(
                file = file,
                backend = testBackend,
                textBackend = null,
                bitmapFactory = { w, h, bg ->
                    pageBitmap ?: createBitmap(w, h).apply { eraseColor(bg) }
                },
                preloadPages = orderedInfos.indices.toSet(),
            )
        }
    }
}
