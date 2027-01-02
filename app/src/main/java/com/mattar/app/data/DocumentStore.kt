package com.mattar.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.mattar.app.R
import com.mattar.app.model.DeepSearchHit
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.PdfBookmark
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.UiText
import com.mattar.app.model.formatFileTimestamp
import com.mattar.app.pdf.GrayscaleJpegEncoder
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfDecryptResult
import com.mattar.app.pdf.PdfInspectionResult
import com.mattar.app.pdf.PdfPasswordHelper
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.filter.FilterFactory
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class SearchIndexSyncState(
    val isIndexing: Boolean = false,
    val indexedCount: Int = 0,
    val totalCount: Int = 0,
)

enum class ScannedPageEncoding {
    COLOR_JPEG,
    GRAYSCALE_JPEG,
    MONOCHROME_CCITT,
}

data class ScannedPagePayload(
    val bitmap: Bitmap,
    val encoding: ScannedPageEncoding = ScannedPageEncoding.COLOR_JPEG,
    val recycleAfterEmbed: Boolean = true,
)

interface ScannedPageSource {
    val pageCount: Int

    fun renderPage(index: Int): ScannedPagePayload?

    fun close() {}
}

/** Target page geometry applied when exporting scanned pages into a PDF. */
enum class ScanPdfPageSize {
    /** Fixed ISO A4 page with symmetric margins (current default behaviour). */
    A4,

    /** Fixed US Letter page with symmetric margins. */
    LETTER,

    /** Page sized to each scan's aspect ratio (A4 long edge) with zero letterbox margins. */
    FIT_SCAN,
}

/** JPEG compression and resolution presets applied to scanned page images on export. */
enum class ScanPdfQuality(
    val jpegQuality: Float,
    val decodeMaxLongEdge: Int,
    val outputMaxLongEdge: Int,
) {
    COMPACT(jpegQuality = 0.70f, decodeMaxLongEdge = 1800, outputMaxLongEdge = 1600),
    STANDARD(jpegQuality = 0.85f, decodeMaxLongEdge = 2400, outputMaxLongEdge = 2000),
    HIGH(jpegQuality = 0.95f, decodeMaxLongEdge = 2800, outputMaxLongEdge = 2400),
}

/** Output format applied when exporting scanned pages from the Camera Scanner. */
enum class ScanExportFormat {
    PDF,
    JPEG,
}

/**
 * Page size, compression, searchable-text, and output format options for Camera Scanner export.
 *
 * All values are optional so existing export callers keep their current behaviour
 * (PDF, A4 pages, 85% JPEG quality, image-only output).
 */
data class ScanExportOptions(
    val pageSize: ScanPdfPageSize = ScanPdfPageSize.A4,
    val quality: ScanPdfQuality = ScanPdfQuality.STANDARD,
    val embedOcrText: Boolean = false,
    val format: ScanExportFormat = ScanExportFormat.PDF,
)

enum class ScanExportStage {
    RENDERING,
    OCR,
    FINALIZING,
}

data class ScanExportProgress(
    val completedPages: Int,
    val totalPages: Int,
    val currentPage: Int,
    val stage: ScanExportStage,
) {
    val fraction: Float
        get() = if (totalPages <= 0) 0f else (completedPages.toFloat() / totalPages.toFloat()).coerceIn(0f, 1f)

    fun statusUiText(): UiText = when (stage) {
        ScanExportStage.RENDERING -> UiText.StringResource(R.string.scan_export_stage_rendering, currentPage, totalPages)
        ScanExportStage.OCR -> UiText.StringResource(R.string.scan_export_stage_ocr, currentPage, totalPages)
        ScanExportStage.FINALIZING -> UiText.StringResource(R.string.scan_export_stage_finalizing)
    }

    fun statusMessage(): String = when (stage) {
        ScanExportStage.RENDERING -> "Rendering page $currentPage of $totalPages…"
        ScanExportStage.OCR -> "Running OCR on page $currentPage of $totalPages…"
        ScanExportStage.FINALIZING -> "Finalizing PDF…"
    }
}

internal data class ScannedPdfExport(
    val document: PdfDocument,
    val imageOnlyPages: Int,
)

enum class PdfImportFailureReason {
    UnreadableUri,
    EmptyFile,
    PasswordProtected,
    CorruptedOrInvalid,
    InsufficientStorage,
}

sealed class PdfImportResult {
    data class Success(val document: PdfDocument) : PdfImportResult()

    data class Failure(
        val reason: PdfImportFailureReason,
        val displayName: String? = null,
        val detailMessage: String? = null,
    ) : PdfImportResult() {
        fun userMessage(): String = when (reason) {
            PdfImportFailureReason.UnreadableUri ->
                "Couldn't read that file. The source app may not have granted access."
            PdfImportFailureReason.EmptyFile ->
                "Couldn't open that PDF because the file is empty."
            PdfImportFailureReason.PasswordProtected ->
                "This PDF is password-protected and needs to be unlocked to open."
            PdfImportFailureReason.CorruptedOrInvalid ->
                "Couldn't open that file. It may be corrupted or not a valid PDF."
            PdfImportFailureReason.InsufficientStorage ->
                detailMessage
                    ?: "Not enough free storage space to complete this operation. Free up space on your device and try again."
        }
    }
}

data class SharedPdfPreview(
    val uri: Uri,
    val displayName: String,
    val pageCount: Int? = null,
    val isEncrypted: Boolean = false,
)

data class DocumentLibrarySnapshot(
    val documents: List<PdfDocument>,
)

/**
 * Thread-safe, crash-resilient document repository implementation.
 *
 * All file replacements and metadata saves are executed using atomic rename operations
 * (temp write -> atomic move) to avoid partial writes if the process terminates.
 */
data class ExternalImportMatch(
    val existingDocument: PdfDocument,
    val hasLocalEdits: Boolean,
)

class DocumentStore private constructor(
    private val context: Context,
    private val textBackendProvider: () -> RustPdfEditingBackend?,
) {
    constructor(context: Context) : this(
        context = context,
        textBackendProvider = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            RustPdfEditingBackend.tryCreate()
        }::value,
    )

    constructor(
        context: Context,
        textBackend: RustPdfEditingBackend?,
    ) : this(
        context = context,
        textBackendProvider = { textBackend },
    )

    private val rootDir: File by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        File(context.filesDir, "documents")
    }
    internal var storagePreflightChecker: StoragePreflightChecker = StoragePreflightChecker()
    private val lastStorageErrorRef = AtomicReference<String?>(null)

    fun consumeLastStorageError(): String? = lastStorageErrorRef.getAndSet(null)

    private val thumbDir: File by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        File(context.cacheDir, "thumbnails")
    }
    private val tempDir: File by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        File(context.cacheDir, "store_temp")
    }
    private val metadataFile: File by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        File(context.filesDir, "documents.json")
    }
    private val metadataBackupFile: File by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        File(context.filesDir, "documents.json.bak")
    }
    internal val searchIndex: DocumentSearchIndex by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DocumentSearchIndex(
            context = context.applicationContext,
            onIndexMutated = { _searchIndexRevision.update { it + 1L } },
            onCorruptionReset = { scheduleLibraryIndexSync() },
        )
    }
    internal val readingPositionStore: ReadingPositionStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ReadingPositionStore(context = context.applicationContext)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val indexScope: CoroutineScope by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val thumbnailScope: CoroutineScope by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    }

    private val indexingJobsByDocId = ConcurrentHashMap<String, Job>()
    private val thumbnailJobsByDocId = ConcurrentHashMap<String, Job>()

    @Volatile
    internal var onBeforeBackgroundThumbnailRender: ((docId: String) -> Unit)? = null

    @Volatile
    internal var onBeforeBackgroundIndex: (suspend (docId: String) -> Unit)? = null

    internal fun activeIndexingJobForTest(docId: String): Job? = indexingJobsByDocId[docId]

    internal fun activeThumbnailJobForTest(docId: String): Job? = thumbnailJobsByDocId[docId]

    private val librarySyncLock = Any()

    @Volatile
    internal var librarySyncJob: Job? = null
        private set

    private val _searchIndexRevision = MutableStateFlow(0L)
    val searchIndexRevision: StateFlow<Long> = _searchIndexRevision.asStateFlow()

    private val _searchIndexSyncState = MutableStateFlow(SearchIndexSyncState())
    val searchIndexSyncState: StateFlow<SearchIndexSyncState> = _searchIndexSyncState.asStateFlow()

    private val metadataKey: String by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching { metadataFile.canonicalPath }.getOrElse { metadataFile.absolutePath }
    }
    private val metadataLock: Any by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        metadataLocksByPath.computeIfAbsent(metadataKey) { Any() }
    }
    private val maintenanceLock: Any by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        maintenanceLocksByPath.computeIfAbsent(metadataKey) { Any() }
    }
    private val metadataGeneration: AtomicLong by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        metadataGenerationsByPath.computeIfAbsent(metadataKey) { AtomicLong(0L) }
    }
    private val documentFileLocks = ConcurrentHashMap<String, Any>()

    @Volatile
    internal var onReconcileDiskScan: (() -> Unit)? = null

    @Volatile
    private var metadataCache: LinkedHashMap<String, PdfDocument>? = null

    @Volatile
    private var loadedMetadataGeneration: Long = -1L

    @Volatile
    private var dirsReady: Boolean = false

    @Volatile
    private var indexLoaded: Boolean = false

    @Volatile
    private var maintenanceCompleted: Boolean = false

    private var startupRawMetadata: List<PdfDocument>? = null
    private var startupLegacyTrashedDocs: List<PdfDocument> = emptyList()
    private var startupMetadataStamp: Pair<Long, Long>? = null

    @Volatile
    internal var metadataReadCount: Int = 0
        private set

    private fun fileLockFor(docId: String): Any =
        documentFileLocks.computeIfAbsent(docId) { Any() }

    private val _documentsFlow = MutableStateFlow<List<PdfDocument>>(emptyList())
    val documentsFlow: StateFlow<List<PdfDocument>> = _documentsFlow.asStateFlow()

    private val _trashedDocumentsFlow = MutableStateFlow<List<PdfDocument>>(emptyList())
    val trashedDocumentsFlow: StateFlow<List<PdfDocument>> = _trashedDocumentsFlow.asStateFlow()

    private fun ensureDirectories() {
        if (dirsReady) return
        synchronized(metadataLock) {
            ensureDirectoriesLocked()
        }
    }

    private fun ensureDirectoriesLocked() {
        if (dirsReady) return
        rootDir.mkdirs()
        thumbDir.mkdirs()
        tempDir.mkdirs()
        dirsReady = true
    }

    private fun ensureCacheLoadedLocked(): LinkedHashMap<String, PdfDocument> {
        val currentGen = metadataGeneration.get()
        val existingCache = metadataCache
        if (existingCache != null && loadedMetadataGeneration == currentGen) return existingCache
        val loaded = readMetadataWithLegacyTrash()
        val existing = overlayReadingPositions(loaded.docs.filter { File(it.filePath).exists() })
        val map = LinkedHashMap<String, PdfDocument>(existing.size)
        existing.forEach { map[it.id] = it }
        metadataCache = map
        loadedMetadataGeneration = currentGen
        publishSnapshotLocked(existing)
        indexLoaded = true
        return map
    }

    private fun applyReadingPosition(doc: PdfDocument, pos: ReadingPosition?): PdfDocument {
        if (pos == null) return doc
        val clampedPage = pos.pageIndex.coerceAtLeast(0).let { idx ->
            if (doc.pageCount > 0) idx.coerceAtMost(doc.pageCount - 1) else idx
        }
        val clampedOffset = pos.scrollOffset.coerceAtLeast(0)
        return if (doc.lastReadPage == clampedPage && doc.lastReadScrollOffset == clampedOffset) {
            doc
        } else {
            doc.copy(lastReadPage = clampedPage, lastReadScrollOffset = clampedOffset)
        }
    }

    private fun overlayReadingPositions(docs: List<PdfDocument>): List<PdfDocument> {
        val positions = readingPositionStore.getAll()
        if (positions.isEmpty()) return docs
        return docs.map { doc -> applyReadingPosition(doc, positions[doc.id]) }
    }

    internal fun getReadingPosition(id: String): ReadingPosition? = readingPositionStore.get(id)

    private fun replaceCacheLocked(docs: List<PdfDocument>): LinkedHashMap<String, PdfDocument> {
        val map = LinkedHashMap<String, PdfDocument>(docs.size)
        docs.forEach { map[it.id] = it }
        metadataCache = map
        return map
    }

    private fun persistCacheLocked(cache: LinkedHashMap<String, PdfDocument>): Boolean {
        startupRawMetadata = null
        startupMetadataStamp = null
        val snapshot = cache.values.toList()
        if (!writeMetadata(snapshot)) {
            android.util.Log.e("DocumentStore", "Failed to persist documents.json; skipping cache publish")
            return false
        }
        publishSnapshotLocked(snapshot)
        indexLoaded = true
        return true
    }

    internal fun isMetadataStale(): Boolean =
        metadataCache == null || loadedMetadataGeneration != metadataGeneration.get()

    internal fun reloadIfChangedExternally(): Boolean {
        if (!isMetadataStale()) return false
        return synchronized(metadataLock) {
            val currentGen = metadataGeneration.get()
            if (metadataCache != null && loadedMetadataGeneration == currentGen) {
                return@synchronized false
            }
            ensureCacheLoadedLocked()
            true
        }
    }

    /**
     * Fast startup index load: ensures storage directories exist, reads `documents.json` once,
     * publishes [documentsFlow], and returns the loaded snapshot.
     * Idempotent unless [forceReload] is true.
     */
    fun bootstrapIndex(forceReload: Boolean = false): DocumentLibrarySnapshot = synchronized(metadataLock) {
        ensureDirectoriesLocked()
        val currentGen = metadataGeneration.get()
        if (!indexLoaded || forceReload || metadataCache == null || loadedMetadataGeneration != currentGen) {
            val loaded = readMetadataWithLegacyTrash()
            startupRawMetadata = loaded.docs
            startupLegacyTrashedDocs = loaded.legacyTrashedDocs
            startupMetadataStamp = currentMetadataStamp()
            val existing = overlayReadingPositions(loaded.docs.filter { File(it.filePath).exists() })
            replaceCacheLocked(existing)
            loadedMetadataGeneration = currentGen
            publishSnapshotLocked(existing)
            indexLoaded = true
        }
        DocumentLibrarySnapshot(
            documents = _documentsFlow.value,
        )
    }

    /**
     * Deferred startup maintenance: sweeps temporary files and runs storage reconciliation
     * (including recovery of unrecorded PDFs and removal of obsolete metadata fields).
     *
     * Disk/PDF inspection I/O executes outside [metadataLock] under a per-path [maintenanceLock]
     * using a 3-phase optimistic merge against [metadataGeneration] so foreground reads and
     * mutations are never blocked during startup reconciliation.
     * Refreshes flows only when reconciliation modifies metadata. Returns true if metadata changed.
     */
    fun runDeferredMaintenance(): Boolean {
        ensureDirectories()
        if (maintenanceCompleted) return false
        var validDocIds: Set<String> = emptySet()
        val changed = synchronized(maintenanceLock) {
            if (maintenanceCompleted) return@synchronized false
            sweepTemporaryFiles()

            // Phase 1: Locked snapshot of metadata and generation counter.
            val snapshot = synchronized(metadataLock) {
                ensureDirectoriesLocked()
                if (maintenanceCompleted) return@synchronized null
                val gen = metadataGeneration.get()
                val useStartupCache = startupRawMetadata != null &&
                    startupMetadataStamp == currentMetadataStamp() &&
                    loadedMetadataGeneration == gen
                val cachedRaw = if (useStartupCache) startupRawMetadata else null
                val cachedLegacyTrash = if (useStartupCache) startupLegacyTrashedDocs else emptyList()
                startupRawMetadata = null
                startupLegacyTrashedDocs = emptyList()
                startupMetadataStamp = null
                val loaded = if (cachedRaw != null) {
                    MetadataLoadResult(cachedRaw, cachedLegacyTrash)
                } else {
                    readMetadataWithLegacyTrash()
                }
                ReconciliationSnapshot(
                    generation = gen,
                    rawDocs = loaded.docs,
                    legacyTrashedDocs = loaded.legacyTrashedDocs,
                )
            } ?: return@synchronized false

            // Phase 2: Unlocked disk I/O scan, trash deletion, and unrecorded PDF inspection.
            val diskResult = performReconciliationDiskIo(snapshot)

            // Phase 3: Locked optimistic merge against metadataGeneration.
            val (mergedDocs, reconciledChanged) = synchronized(metadataLock) {
                if (maintenanceCompleted) {
                    return@synchronized ensureCacheLoadedLocked().values.toList() to false
                }
                val currentGen = metadataGeneration.get()
                if (currentGen == snapshot.generation) {
                    val overlaid = overlayReadingPositions(diskResult.reconciledDocs)
                    if (diskResult.changed) {
                        writeMetadata(overlaid)
                    }
                    maintenanceCompleted = true
                    if (diskResult.changed || !indexLoaded || metadataCache == null) {
                        replaceCacheLocked(overlaid)
                        publishSnapshotLocked(overlaid)
                        indexLoaded = true
                    }
                    overlaid to diskResult.changed
                } else {
                    val cache = ensureCacheLoadedLocked()
                    var mergedChanged = snapshot.legacyTrashedDocs.isNotEmpty()

                    for (missingId in diskResult.missingDocIds) {
                        val current = cache[missingId] ?: continue
                        if (!File(current.filePath).exists()) {
                            cache.remove(missingId)
                            mergedChanged = true
                        }
                    }

                    val existingCanonicalPaths = cache.values.mapTo(HashSet()) { doc ->
                        runCatching { File(doc.filePath).canonicalPath }.getOrDefault(doc.filePath)
                    }
                    for (recovered in diskResult.recoveredDocs) {
                        val f = File(recovered.filePath)
                        if (!f.exists()) continue
                        val canonical = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                        if (canonical in existingCanonicalPaths) continue
                        var id = recovered.id
                        while (id in cache) {
                            id = UUID.randomUUID().toString()
                        }
                        val entry = if (id == recovered.id) recovered else recovered.copy(id = id)
                        cache[entry.id] = entry
                        existingCanonicalPaths.add(canonical)
                        mergedChanged = true
                    }

                    val overlaid = overlayReadingPositions(cache.values.toList())
                    if (mergedChanged) {
                        val updatedCache = replaceCacheLocked(overlaid)
                        persistCacheLocked(updatedCache)
                    } else if (!indexLoaded) {
                        publishSnapshotLocked(overlaid)
                        indexLoaded = true
                    }
                    maintenanceCompleted = true
                    overlaid to mergedChanged
                }
            }
            validDocIds = mergedDocs.filter { !it.isTrashed }.map { it.id }.toSet()
            reconciledChanged
        }
        val purgedCount = purgeExpiredTrash()
        val finalValidIds = if (purgedCount > 0) {
            _documentsFlow.value.map { it.id }.toSet()
        } else {
            validDocIds
        }
        if (finalValidIds.isNotEmpty() || maintenanceCompleted) {
            searchIndex.retainOnly(finalValidIds)
            val allKnownIds = (_documentsFlow.value + _trashedDocumentsFlow.value).map { it.id }.toSet()
            readingPositionStore.retainOnly(allKnownIds)
        }
        scheduleLibraryIndexSync()
        return changed || purgedCount > 0
    }

    private data class ReconciliationSnapshot(
        val generation: Long,
        val rawDocs: List<PdfDocument>,
        val legacyTrashedDocs: List<PdfDocument>,
    )

    private data class ReconciliationDiskResult(
        val reconciledDocs: List<PdfDocument>,
        val missingDocIds: Set<String>,
        val recoveredDocs: List<PdfDocument>,
        val changed: Boolean,
    )

    private fun performReconciliationDiskIo(snapshot: ReconciliationSnapshot): ReconciliationDiskResult {
        val recordedDocs = mutableListOf<PdfDocument>()
        val existingIds = mutableSetOf<String>()
        val missingDocIds = mutableSetOf<String>()
        val recoveredDocs = mutableListOf<PdfDocument>()
        var changed = snapshot.legacyTrashedDocs.isNotEmpty()

        for (trashed in snapshot.legacyTrashedDocs) {
            runCatching { File(trashed.filePath).delete() }
            trashed.thumbnailPath?.let { runCatching { File(it).delete() } }
            documentFileLocks.remove(trashed.id)
        }

        for (doc in snapshot.rawDocs) {
            if (!File(doc.filePath).exists()) {
                missingDocIds.add(doc.id)
                changed = true
                continue
            }
            var d = doc
            if (d.id in existingIds) {
                d = d.copy(id = UUID.randomUUID().toString())
                changed = true
            }
            existingIds.add(d.id)
            recordedDocs.add(d)
        }

        val recordedPaths = recordedDocs.map { path ->
            runCatching { File(path.filePath).canonicalPath }.getOrDefault(path.filePath)
        }.toSet()
        onReconcileDiskScan?.invoke()
        val diskFiles = rootDir.listFiles { f ->
            f.isFile &&
                f.extension.equals("pdf", ignoreCase = true) &&
                !f.name.startsWith(".") &&
                f.name !in activeTempNames
        } ?: emptyArray()

        // Recover unrecorded files on disk (crash recovery)
        for (f in diskFiles) {
            val canonical = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
            if (canonical !in recordedPaths) {
                val inspection = inspectPdfFile(f)
                val isEncrypted = inspection is PdfInspectionResult.Encrypted
                val pageCount = when (inspection) {
                    is PdfInspectionResult.Unencrypted -> inspection.pageCount.coerceAtLeast(1)
                    PdfInspectionResult.Encrypted -> 0
                    PdfInspectionResult.Invalid -> 1
                }
                val prefix = f.name.substringBefore("_")
                val isUuid = runCatching { UUID.fromString(prefix) }.isSuccess
                var id = if (isUuid && prefix !in existingIds) prefix else UUID.randomUUID().toString()
                while (id in existingIds) {
                    id = UUID.randomUUID().toString()
                }
                existingIds.add(id)
                val name = if (isUuid && f.name.contains("_")) f.name.substringAfter("_") else f.name
                val recovered = PdfDocument(
                    id = id,
                    name = name,
                    filePath = f.absolutePath,
                    sizeBytes = f.length(),
                    pageCount = pageCount,
                    addedAt = f.lastModified(),
                    modifiedAt = f.lastModified(),
                    isEncrypted = isEncrypted,
                )
                recordedDocs.add(recovered)
                recoveredDocs.add(recovered)
                changed = true
            }
        }

        return ReconciliationDiskResult(
            reconciledDocs = recordedDocs,
            missingDocIds = missingDocIds,
            recoveredDocs = recoveredDocs,
            changed = changed,
        )
    }

    private fun currentMetadataStamp(): Pair<Long, Long> {
        return if (metadataFile.exists()) {
            metadataFile.lastModified() to metadataFile.length()
        } else {
            -1L to -1L
        }
    }

    private fun publishSnapshotLocked(allExistingDocs: List<PdfDocument>): DocumentLibrarySnapshot {
        val active = allExistingDocs
            .filter { !it.isTrashed }
            .sortedByDescending { maxOf(it.lastOpenedAt ?: 0L, it.modifiedAt) }
        val trashed = allExistingDocs
            .filter { it.isTrashed }
            .sortedByDescending { it.trashedAt ?: 0L }
        _documentsFlow.value = active
        _trashedDocumentsFlow.value = trashed
        return DocumentLibrarySnapshot(documents = active)
    }

    private fun refreshFlowLocked() {
        val all = ensureCacheLoadedLocked().values.toList()
        publishSnapshotLocked(all)
        indexLoaded = true
    }

    private fun sweepTemporaryFiles() {
        val dirs = listOf(rootDir, thumbDir, tempDir, context.filesDir)
        dirs.forEach { dir ->
            runCatching {
                dir.listFiles { f -> f.name.startsWith(".tmp_") || f.name.startsWith(".documents.json.tmp.") }
                    ?.filterNot { it.name in activeTempNames }
                    ?.forEach { runCatching { it.delete() } }
            }
        }
    }

    private inline fun <T> withActiveTempFiles(vararg files: File, block: () -> T): T {
        for (file in files) {
            activeTempNames.add(file.name)
        }
        return try {
            block()
        } finally {
            for (file in files) {
                activeTempNames.remove(file.name)
            }
        }
    }

    internal companion object {
        internal const val THUMBNAIL_MAX_WIDTH = 220
        internal const val THUMBNAIL_MAX_HEIGHT = 440
        internal const val TRASH_RETENTION_DAYS = 30
        internal const val TRASH_RETENTION_MILLIS = TRASH_RETENTION_DAYS * 24L * 60L * 60L * 1000L

        // Stores share the same directories. Deferred startup cleanup can overlap active writes/imports.
        private val activeTempNames = ConcurrentHashMap.newKeySet<String>()

        // SingleTop tasks create separate DocumentStore instances in the same process over the
        // same documents.json; share a canonical-path lock and generation counter so resuming a
        // task sees external imports and never overwrites them with a stale snapshot.
        private val metadataLocksByPath = ConcurrentHashMap<String, Any>()
        private val maintenanceLocksByPath = ConcurrentHashMap<String, Any>()
        private val metadataGenerationsByPath = ConcurrentHashMap<String, AtomicLong>()

        internal fun createWithLazyBackend(
            context: Context,
            textBackendProvider: () -> RustPdfEditingBackend?,
        ): DocumentStore = DocumentStore(context, textBackendProvider)

        /**
         * Computes bounded thumbnail bitmap dimensions (`width to height`) that fit a PDF page
         * proportionally inside `maxWidth x maxHeight`, or returns `null` when page or bound
         * dimensions are non-positive.
         */
        internal fun computeThumbnailDimensions(
            pageWidth: Int,
            pageHeight: Int,
            maxWidth: Int = THUMBNAIL_MAX_WIDTH,
            maxHeight: Int = THUMBNAIL_MAX_HEIGHT,
        ): Pair<Int, Int>? {
            if (pageWidth <= 0 || pageHeight <= 0 || maxWidth <= 0 || maxHeight <= 0) {
                return null
            }
            val scale = min(
                maxWidth.toDouble() / pageWidth.toDouble(),
                maxHeight.toDouble() / pageHeight.toDouble(),
            )
            if (!scale.isFinite() || scale <= 0.0) {
                return null
            }
            val targetW = (pageWidth.toDouble() * scale).roundToInt().coerceIn(1, maxWidth)
            val targetH = (pageHeight.toDouble() * scale).roundToInt().coerceIn(1, maxHeight)
            return targetW to targetH
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Querying
    // ---------------------------------------------------------------------------------------------

    fun listDocuments(): List<PdfDocument> = synchronized(metadataLock) {
        ensureDirectoriesLocked()
        listDocumentsInternalLocked()
    }

    private fun listDocumentsInternalLocked(): List<PdfDocument> {
        return overlayReadingPositions(ensureCacheLoadedLocked().values.filter { !it.isTrashed })
            .sortedByDescending { maxOf(it.lastOpenedAt ?: 0L, it.modifiedAt) }
    }

    fun getDocument(id: String): PdfDocument? = synchronized(metadataLock) {
        ensureDirectoriesLocked()
        val doc = ensureCacheLoadedLocked()[id] ?: return@synchronized null
        applyReadingPosition(doc, readingPositionStore.get(id))
    }

    fun ensureSampleDocument(): PdfDocument? {
        ensureDirectories()
        val hasExisting = synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            cache.isNotEmpty()
        }
        if (hasExisting) return null
        return runCatching {
            val sample = createSamplePdf(requireEmptyCache = true) ?: return@runCatching null
            scheduleBackgroundIndex(sample)
            sample
        }.getOrNull()
    }

    /**
     * Returns an existing non-trashed `Welcome.pdf` if its file is present, or regenerates a
     * fresh unfiled `Welcome.pdf` via [WelcomePdfGenerator] even when the library is non-empty.
     */
    fun openOrCreateWelcomeGuide(): PdfDocument? {
        ensureDirectories()
        val existing = synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            cache.values.firstOrNull { doc ->
                !doc.isTrashed &&
                    doc.name == WelcomePdfGenerator.FILE_NAME &&
                    doc.file.exists() &&
                    doc.file.length() > 0L
            }?.let { applyReadingPosition(it, readingPositionStore.get(it.id)) }
        }
        if (existing != null) return existing
        return runCatching {
            val created = createSamplePdf(requireEmptyCache = false) ?: return@runCatching null
            scheduleBackgroundIndex(created)
            created
        }.getOrNull()
    }

    // ---------------------------------------------------------------------------------------------
    // Import & Creation
    // ---------------------------------------------------------------------------------------------

    fun computeFileSha256(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().joinToString("") { String.format(Locale.US, "%02x", it) }
        }.getOrNull()
    }

    fun computeUriSha256(uri: Uri): String? {
        if (!ImportUriValidator.isAllowedExternalUri(context, uri)) return null
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            } ?: return null
            digest.digest().joinToString("") { String.format(Locale.US, "%02x", it) }
        }.getOrNull()
    }

    fun stageUriToTempFile(uri: Uri): File? {
        ensureDirectories()
        if (!ImportUriValidator.isAllowedExternalUri(context, uri)) return null
        val staged = File(tempDir, ".staged_import_${UUID.randomUUID()}.pdf")
        return try {
            val stream = context.contentResolver.openInputStream(uri) ?: return null
            stream.use { input ->
                staged.outputStream().use { output -> input.copyTo(output) }
            }
            if (staged.exists() && staged.length() > 0L) {
                staged
            } else {
                runCatching { staged.delete() }
                null
            }
        } catch (e: Exception) {
            runCatching { android.util.Log.w("DocumentStore", "Failed to stage URI to temp file", e) }
            runCatching { staged.delete() }
            null
        }
    }

    fun findMatchingExternalDocumentForFile(
        stagedFile: File,
        uri: Uri,
        sourceUri: String? = null,
    ): ExternalImportMatch? {
        val effectiveSourceUri = sourceUri ?: uri.toString().takeIf { it.startsWith("content://", ignoreCase = true) }
        val incomingSha = if (stagedFile.exists()) computeFileSha256(stagedFile) else null
        val incomingSize = if (stagedFile.exists()) stagedFile.length() else -1L
        return findMatchingExternalDocumentInternal(effectiveSourceUri, incomingSha, incomingSize)
    }

    fun findMatchingExternalDocument(
        uri: Uri,
        sourceUri: String? = null,
    ): ExternalImportMatch? {
        val effectiveSourceUri = sourceUri ?: uri.toString().takeIf { it.startsWith("content://", ignoreCase = true) }
        val incomingSha = computeUriSha256(uri)
        return findMatchingExternalDocumentInternal(effectiveSourceUri, incomingSha, -1L)
    }

    private fun findMatchingExternalDocumentInternal(
        effectiveSourceUri: String?,
        incomingSha: String?,
        incomingSize: Long,
    ): ExternalImportMatch? {
        if (effectiveSourceUri == null && incomingSha == null) return null

        val activeDocs = listDocuments()
        // First pass: exact sourceUri or stored sourceContentSha256 match
        val directMatch = activeDocs.firstOrNull { doc ->
            (effectiveSourceUri != null && doc.sourceUri == effectiveSourceUri) ||
                (incomingSha != null && doc.sourceContentSha256 == incomingSha)
        }
        val matchedDoc = directMatch ?: if (incomingSha != null) {
            // Only hash unindexed library files that match the exact byte length when known.
            activeDocs.firstOrNull { doc ->
                doc.file.exists() &&
                    (incomingSize <= 0L || doc.file.length() == incomingSize) &&
                    computeFileSha256(doc.file) == incomingSha
            }
        } else {
            null
        } ?: return null

        val alreadyMarkedEdited = matchedDoc.hasLocalEdits ||
            matchedDoc.isSigned ||
            matchedDoc.bookmarks.isNotEmpty()
        val edited = if (alreadyMarkedEdited) {
            true
        } else {
            val currentFileSha = if (incomingSha != null && matchedDoc.file.exists()) {
                computeFileSha256(matchedDoc.file)
            } else {
                null
            }
            incomingSha != null && currentFileSha != null && currentFileSha != incomingSha
        }
        return ExternalImportMatch(
            existingDocument = matchedDoc,
            hasLocalEdits = edited,
        )
    }

    fun importFromUriDetailed(
        uri: Uri,
        allowEncrypted: Boolean = true,
        sourceUri: String? = null,
        sourceWritable: Boolean = false,
        sourceDisplayLabel: String? = null,
        preStagedFile: File? = null,
        recordSourceIdentity: Boolean = true,
    ): PdfImportResult {
        ensureDirectories()
        if (preStagedFile == null && !ImportUriValidator.isAllowedExternalUri(context, uri)) {
            return PdfImportResult.Failure(PdfImportFailureReason.UnreadableUri, null)
        }
        val resolver = context.contentResolver
        val rawDisplayName = queryDisplayName(uri) ?: "Imported document.pdf"
        val displayName = SafeFilePaths.sanitizeDocumentName(rawDisplayName, "Imported document.pdf")
        val estimatedBytes = preStagedFile?.takeIf { it.exists() }?.length()
            ?: queryUriByteSize(uri)
            ?: StoragePreflightChecker.DEFAULT_FALLBACK_IMPORT_ESTIMATE_BYTES
        val storageCheck = storagePreflightChecker.checkAvailableSpaceSync(context, estimatedBytes)
        if (!storageCheck.hasEnoughSpace) {
            val msg = storagePreflightChecker.formatLowStorageMessage(context, storageCheck)
            lastStorageErrorRef.set(msg)
            return PdfImportResult.Failure(
                reason = PdfImportFailureReason.InsufficientStorage,
                displayName = displayName,
                detailMessage = msg,
            )
        }
        val safe = sanitizeFileName(displayName)
        val id = UUID.randomUUID().toString()

        val tempImport = SafeFilePaths.resolveConfinedFile(rootDir, ".tmp_import_${id}_$safe")
        activeTempNames.add(tempImport.name)
        return try {
            if (preStagedFile != null && preStagedFile.exists() && preStagedFile.length() > 0L) {
                try {
                    preStagedFile.copyTo(tempImport, overwrite = true)
                } catch (e: Exception) {
                    runCatching { android.util.Log.w("DocumentStore", "Failed to copy pre-staged import file", e) }
                    return PdfImportResult.Failure(PdfImportFailureReason.UnreadableUri, displayName)
                }
            } else {
                val stream = try {
                    resolver.openInputStream(uri)
                } catch (e: Exception) {
                    runCatching { android.util.Log.w("DocumentStore", "Failed to open import URI stream", e) }
                    return PdfImportResult.Failure(PdfImportFailureReason.UnreadableUri, displayName)
                } ?: return PdfImportResult.Failure(PdfImportFailureReason.UnreadableUri, displayName)

                try {
                    stream.use { input ->
                        tempImport.outputStream().use { output -> input.copyTo(output) }
                    }
                } catch (e: Exception) {
                    runCatching { android.util.Log.w("DocumentStore", "Failed to copy import URI stream", e) }
                    return PdfImportResult.Failure(PdfImportFailureReason.UnreadableUri, displayName)
                }
            }

            if (!tempImport.exists() || tempImport.length() == 0L) {
                return PdfImportResult.Failure(PdfImportFailureReason.EmptyFile, displayName)
            }

            val inspection = inspectPdfFile(tempImport)
            val (pageCount, isEncrypted) = when (inspection) {
                is PdfInspectionResult.Unencrypted -> inspection.pageCount to false
                PdfInspectionResult.Encrypted -> {
                    if (!allowEncrypted) {
                        return PdfImportResult.Failure(PdfImportFailureReason.PasswordProtected, displayName)
                    }
                    0 to true
                }
                PdfInspectionResult.Invalid -> {
                    return PdfImportResult.Failure(PdfImportFailureReason.CorruptedOrInvalid, displayName)
                }
            }

            val destination = SafeFilePaths.resolveConfinedFile(rootDir, "${id}_$safe")
            withActiveTempFiles(destination) {
                replaceFileAtomically(tempImport, destination, AtomicMoveFallback.ANY_EXCEPTION)

                val inferredCat = inferCategoryFromName(displayName)
                val sourceFolder = inferSourceFolderFromUri(uri)
                val effectiveSourceUri = if (recordSourceIdentity) {
                    sourceUri ?: uri.toString().takeIf { it.startsWith("content://", ignoreCase = true) }
                } else {
                    null
                }
                val effectiveSourceLabel = sourceDisplayLabel ?: sourceFolder ?: inferSourceLabelFromUri(uri)
                val thumbPath = renderThumbnailFileForPath(id, destination, isEncrypted)?.absolutePath
                val contentSha256 = if (recordSourceIdentity) computeFileSha256(destination) else null
                val imported = addDocument(
                    id = id,
                    name = displayName,
                    file = destination,
                    pageCount = pageCount,
                    folderName = sourceFolder,
                    categoryTag = inferredCat,
                    isEncrypted = isEncrypted,
                    sourceUri = effectiveSourceUri,
                    sourceWritable = if (recordSourceIdentity) sourceWritable else false,
                    sourceDisplayLabel = effectiveSourceLabel,
                    sourceContentSha256 = contentSha256,
                    thumbnailPath = thumbPath,
                )
                scheduleBackgroundIndex(imported)
                PdfImportResult.Success(imported)
            }
        } catch (e: Exception) {
            runCatching { android.util.Log.w("DocumentStore", "Failed to import PDF from URI", e) }
            PdfImportResult.Failure(PdfImportFailureReason.CorruptedOrInvalid, displayName)
        } finally {
            activeTempNames.remove(tempImport.name)
            runCatching { tempImport.delete() }
        }
    }

    fun previewDisplayName(uri: Uri): String {
        val queried = queryDisplayName(uri)?.trim()?.takeIf { it.isNotEmpty() }
        if (queried != null) return queried
        val lastSegment = uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
        return lastSegment ?: "Shared document.pdf"
    }

    fun inspectSharedUriPreview(uri: Uri): SharedPdfPreview {
        if (!ImportUriValidator.isAllowedExternalUri(context, uri)) {
            return SharedPdfPreview(
                uri = uri,
                displayName = "Shared document.pdf",
                pageCount = null,
                isEncrypted = false,
            )
        }
        val displayName = SafeFilePaths.sanitizeDocumentName(previewDisplayName(uri), "Shared document.pdf")
        var pageCount: Int? = null
        var isEncrypted = false
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount > 0) {
                        pageCount = renderer.pageCount
                    }
                }
            }
        } catch (_: SecurityException) {
            isEncrypted = true
        } catch (e: Exception) {
            // Fallback for file:// URIs or environments where PdfRenderer is unavailable
            runCatching { android.util.Log.d("DocumentStore", "PdfRenderer preview failed; falling back to PDFBox", e) }
            val uriPath = uri.path
            if (uri.scheme == "file" && uriPath != null) {
                PdfBoxRuntime.ensureInitialized(context)
                val file = File(uriPath)
                when (val res = PdfPasswordHelper.inspectPdf(file)) {
                    is PdfInspectionResult.Unencrypted -> pageCount = res.pageCount
                    PdfInspectionResult.Encrypted -> isEncrypted = true
                    PdfInspectionResult.Invalid -> Unit
                }
            }
        }
        return SharedPdfPreview(
            uri = uri,
            displayName = displayName,
            pageCount = pageCount,
            isEncrypted = isEncrypted,
        )
    }

    private fun inferCategoryFromName(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.contains("scan") || lower.contains("receipt") -> "Scans"
            lower.contains("contract") || lower.contains("agreement") || lower.contains("nda") || lower.contains("invoice") -> "Contracts"
            else -> "PDFs"
        }
    }

    fun createTemplateDocument(
        name: String,
        template: com.mattar.app.model.PageTemplate,
        pageCount: Int = 1,
        pageSize: PDRectangle = PDRectangle.A4,
    ): PdfDocument? {
        ensureDirectories()
        PdfBoxRuntime.ensureInitialized(context)
        val id = UUID.randomUUID().toString()
        val safeName = SafeFilePaths.sanitizeDocumentName(name)
        val destination = File(rootDir, "${id}_${sanitizeFileName(safeName)}")
        val temp = File(rootDir, ".tmp_blank_$id.pdf")
        val scratchDir = File(tempDir, ".tmp_blank_scratch_$id").apply { mkdirs() }
        return try {
            runCatching {
                PdfBoxMemory.createDocument(tempDir = scratchDir).use { doc ->
                    val count = pageCount.coerceAtLeast(1)
                    for (i in 0 until count) {
                        val page = PDPage(pageSize)
                        doc.addPage(page)
                        if (template != com.mattar.app.model.PageTemplate.BLANK) {
                            drawPageTemplate(doc, page, template)
                        }
                    }
                    doc.save(temp)
                }
                replaceFileAtomically(temp, destination, AtomicMoveFallback.ANY_EXCEPTION)
                val thumbPath = renderThumbnailFileForPath(id, destination, false)?.absolutePath
                val doc = addDocument(id, safeName, destination, pageCount.coerceAtLeast(1), thumbnailPath = thumbPath)
                scheduleBackgroundIndex(doc)
                doc
            }.getOrNull()
        } finally {
            if (temp.exists()) runCatching { temp.delete() }
            if (scratchDir.exists()) runCatching { scratchDir.deleteRecursively() }
        }
    }

    private fun drawPageTemplate(
        doc: com.tom_roush.pdfbox.pdmodel.PDDocument,
        page: PDPage,
        template: com.mattar.app.model.PageTemplate,
    ) {
        val box = page.mediaBox
        val w = box.width
        val h = box.height
        val margin = 36f
        com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { cs ->
            cs.setStrokingColor(0.76f, 0.78f, 0.82f)
            cs.setNonStrokingColor(0.70f, 0.73f, 0.78f)
            cs.setLineWidth(0.75f)
            when (template) {
                com.mattar.app.model.PageTemplate.BLANK -> Unit
                com.mattar.app.model.PageTemplate.LINED -> {
                    val step = 24f
                    var y = h - 56f
                    while (y >= 40f) {
                        cs.moveTo(margin, y)
                        cs.lineTo(w - margin, y)
                        y -= step
                    }
                    cs.stroke()
                }
                com.mattar.app.model.PageTemplate.GRID -> {
                    val step = 20f
                    var x = margin
                    while (x <= w - margin + 0.1f) {
                        cs.moveTo(x, margin)
                        cs.lineTo(x, h - margin)
                        x += step
                    }
                    var y = margin
                    while (y <= h - margin + 0.1f) {
                        cs.moveTo(margin, y)
                        cs.lineTo(w - margin, y)
                        y += step
                    }
                    cs.stroke()
                }
                com.mattar.app.model.PageTemplate.CORNELL -> {
                    val headerY = h - 96f
                    val summaryY = 128f
                    val cueX = (w * 0.28f).coerceIn(110f, 200f)
                    cs.setLineWidth(1.0f)
                    cs.moveTo(margin, headerY)
                    cs.lineTo(w - margin, headerY)
                    cs.moveTo(margin, summaryY)
                    cs.lineTo(w - margin, summaryY)
                    cs.moveTo(cueX, summaryY)
                    cs.lineTo(cueX, headerY)
                    cs.stroke()
                }
                com.mattar.app.model.PageTemplate.DOTTED -> {
                    val step = 24f
                    val dot = 1.6f
                    var y = h - margin
                    while (y >= margin - 0.1f) {
                        var x = margin
                        while (x <= w - margin + 0.1f) {
                            cs.addRect(x - dot * 0.5f, y - dot * 0.5f, dot, dot)
                            x += step
                        }
                        y -= step
                    }
                    cs.fill()
                }
                com.mattar.app.model.PageTemplate.CHECKLIST -> {
                    val step = 32f
                    val boxSize = 12f
                    var y = h - 64f
                    while (y >= 48f) {
                        cs.addRect(margin, y, boxSize, boxSize)
                        cs.moveTo(margin + boxSize + 14f, y)
                        cs.lineTo(w - margin, y)
                        y -= step
                    }
                    cs.stroke()
                }
            }
        }
    }

    private fun orientedPageBox(bitmapWidth: Int, bitmapHeight: Int, pageSize: PDRectangle): PDRectangle {
        val shortEdge = min(pageSize.width, pageSize.height)
        val longEdge = max(pageSize.width, pageSize.height)
        return if (bitmapWidth > bitmapHeight) {
            PDRectangle(longEdge, shortEdge)
        } else {
            PDRectangle(shortEdge, longEdge)
        }
    }

    private sealed class EncodedScannedImage(
        val width: Int,
        val height: Int,
    ) {
        class ColorJpeg(
            val bytes: ByteArray,
            width: Int,
            height: Int,
        ) : EncodedScannedImage(width, height)

        class GrayscaleJpeg(
            val bytes: ByteArray,
            width: Int,
            height: Int,
        ) : EncodedScannedImage(width, height)

        class CcittGroup4(
            val bytes: ByteArray,
            width: Int,
            height: Int,
        ) : EncodedScannedImage(width, height)
    }

    private class PreparedExportPage(
        val index: Int,
        val encoded: EncodedScannedImage,
        val ocrBitmap: Bitmap?,
        val recycleAfterEmbed: Boolean,
    ) {
        fun recycleOwnedBitmap() {
            if (recycleAfterEmbed && ocrBitmap != null && !ocrBitmap.isRecycled) {
                ocrBitmap.recycle()
            }
        }
    }

    private class ExportPageRenderFailedException : Exception()

    /**
     * Builds a page box whose aspect ratio matches the scan exactly and whose long edge
     * equals the A4 long edge. Images drawn into this box fill it edge to edge, so
     * [ScanPdfPageSize.FIT_SCAN] exports have zero letterbox margins.
     */
    private fun computeFitScanPageBox(
        bitmapWidth: Int,
        bitmapHeight: Int,
    ): PDRectangle {
        if (bitmapWidth <= 0 || bitmapHeight <= 0) return PDRectangle.A4
        val longEdge = max(PDRectangle.A4.width, PDRectangle.A4.height)
        val bitmapLong = max(bitmapWidth, bitmapHeight).toFloat()
        val bitmapShort = min(bitmapWidth, bitmapHeight).toFloat()
        val shortEdge = longEdge * (bitmapShort / bitmapLong)
        return if (bitmapWidth >= bitmapHeight) {
            PDRectangle(longEdge, shortEdge)
        } else {
            PDRectangle(shortEdge, longEdge)
        }
    }

    internal suspend fun exportScannedPages(
        source: ScannedPageSource,
        title: String,
        exportOptions: ScanExportOptions,
        marginPt: Float = 24f,
        basePageSize: PDRectangle = if (exportOptions.pageSize == ScanPdfPageSize.LETTER) PDRectangle.LETTER else PDRectangle.A4,
        onProgress: (ScanExportProgress) -> Unit = {},
        checkCancelled: () -> Unit = {},
        ocrFactory: () -> ScanOcr = ::ScannedPageOcr,
    ): ScannedPdfExport? {
        suspend fun ensureNotCancelled() {
            currentCoroutineContext().ensureActive()
            checkCancelled()
        }
        if (source.pageCount <= 0) {
            runCatching { source.close() }
            return null
        }
        val estimatedScanBytes = source.pageCount.toLong() * StoragePreflightChecker.ESTIMATED_BYTES_PER_SCAN_PAGE
        val storageCheck = storagePreflightChecker.checkAvailableSpaceSync(context, estimatedScanBytes)
        if (!storageCheck.hasEnoughSpace) {
            lastStorageErrorRef.set(storagePreflightChecker.formatLowStorageMessage(context, storageCheck))
            runCatching { source.close() }
            return null
        }
        ensureDirectories()
        PdfBoxRuntime.ensureInitialized(context)
        val id = UUID.randomUUID().toString()
        val cleanName = if (title.trim().endsWith(".pdf", true)) {
            title.trim()
        } else {
            "${title.trim().ifEmpty { "Scan ${formatFileTimestamp()}" }}.pdf"
        }
        val destination = File(rootDir, "${id}_${sanitizeFileName(cleanName)}")
        val temp = File(rootDir, ".tmp_scan_$id.pdf")
        val scratchDir = File(tempDir, ".tmp_scan_scratch_$id").apply { mkdirs() }
        // FIT_SCAN pages match the scan aspect ratio, so the image is drawn edge to edge.
        val fitScanToPage = exportOptions.pageSize == ScanPdfPageSize.FIT_SCAN
        val effectiveMarginPt = if (fitScanToPage) 0f else marginPt.coerceAtLeast(0f)
        val ocrSession = if (exportOptions.embedOcrText) ocrFactory() else null
        var imageOnlyPages = 0

        return try {
            runSuspendCatching {
                PdfBoxMemory.createDocument(
                    maxMainMemoryBytes = PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES,
                    tempDir = scratchDir,
                ).use { doc ->
                    coroutineScope {
                        val channel = Channel<PreparedExportPage>(
                            capacity = 1,
                            onUndeliveredElement = { it.recycleOwnedBitmap() },
                        )
                        val keepBitmapForOcr = ocrSession != null
                        val producer = launch(Dispatchers.Default) {
                            try {
                                for (index in 0 until source.pageCount) {
                                    ensureNotCancelled()
                                    val payload = source.renderPage(index)
                                    if (payload == null) {
                                        channel.close(ExportPageRenderFailedException())
                                        return@launch
                                    }
                                    val bitmap = payload.bitmap
                                    var ownershipTransferred = false
                                    try {
                                        ensureNotCancelled()
                                        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
                                            channel.close(ExportPageRenderFailedException())
                                            return@launch
                                        }
                                        val encoded = encodeScannedPageBytes(
                                            bitmap = bitmap,
                                            encoding = payload.encoding,
                                            jpegQuality = exportOptions.quality.jpegQuality,
                                        )
                                        val prepared = if (keepBitmapForOcr) {
                                            PreparedExportPage(
                                                index = index,
                                                encoded = encoded,
                                                ocrBitmap = bitmap,
                                                recycleAfterEmbed = payload.recycleAfterEmbed,
                                            )
                                        } else {
                                            if (payload.recycleAfterEmbed && !bitmap.isRecycled) {
                                                bitmap.recycle()
                                            }
                                            PreparedExportPage(
                                                index = index,
                                                encoded = encoded,
                                                ocrBitmap = null,
                                                recycleAfterEmbed = false,
                                            )
                                        }
                                        ensureNotCancelled()
                                        ownershipTransferred = true
                                        channel.send(prepared)
                                    } finally {
                                        if (!ownershipTransferred && payload.recycleAfterEmbed && !bitmap.isRecycled) {
                                            bitmap.recycle()
                                        }
                                    }
                                }
                                channel.close()
                            } catch (e: CancellationException) {
                                channel.close(e)
                                throw e
                            } catch (t: Throwable) {
                                channel.close(t)
                            }
                        }

                        try {
                            for (index in 0 until source.pageCount) {
                                ensureNotCancelled()
                                val pageNumber = index + 1
                                onProgress(
                                    ScanExportProgress(
                                        completedPages = index,
                                        totalPages = source.pageCount,
                                        currentPage = pageNumber,
                                        stage = ScanExportStage.RENDERING,
                                    ),
                                )
                                val received = channel.receiveCatching()
                                val prepared = received.getOrNull()
                                if (prepared == null) {
                                    val cause = received.exceptionOrNull()
                                    if (cause is CancellationException) throw cause
                                    return@coroutineScope
                                }
                                try {
                                    ensureNotCancelled()
                                    val bmpW = prepared.encoded.width
                                    val bmpH = prepared.encoded.height
                                    val resolvedPageSize = if (fitScanToPage) {
                                        computeFitScanPageBox(
                                            bitmapWidth = bmpW,
                                            bitmapHeight = bmpH,
                                        )
                                    } else {
                                        orientedPageBox(bmpW, bmpH, basePageSize)
                                    }
                                    val page = PDPage(resolvedPageSize)
                                    doc.addPage(page)
                                    val pageW = page.mediaBox.width
                                    val pageH = page.mediaBox.height
                                    val maxW = (pageW - effectiveMarginPt * 2f).coerceAtLeast(1f)
                                    val maxH = (pageH - effectiveMarginPt * 2f).coerceAtLeast(1f)
                                    val scale = min(maxW / bmpW.toFloat(), maxH / bmpH.toFloat())
                                    val drawW = bmpW * scale
                                    val drawH = bmpH * scale
                                    val x = (pageW - drawW) / 2f
                                    val y = (pageH - drawH) / 2f
                                    val image = createPdfImageFromEncoded(doc, prepared.encoded)
                                    PDPageContentStream(doc, page).use { cs ->
                                        cs.drawImage(image, x, y, drawW, drawH)
                                    }
                                    if (ocrSession != null) {
                                        ensureNotCancelled()
                                        onProgress(
                                            ScanExportProgress(
                                                completedPages = index,
                                                totalPages = source.pageCount,
                                                currentPage = pageNumber,
                                                stage = ScanExportStage.OCR,
                                            ),
                                        )
                                        val ocrBitmap = prepared.ocrBitmap ?: return@coroutineScope
                                        val lines = ocrSession.recognize(ocrBitmap).mapNotNull { line ->
                                            val text = sanitizePdfWinAnsi(line.text).trim()
                                            if (text.isEmpty()) null else line.copy(text = text)
                                        }
                                        if (lines.isEmpty()) {
                                            imageOnlyPages++
                                        } else {
                                            writeSearchableOcrText(
                                                doc = doc,
                                                page = page,
                                                lines = lines,
                                                bitmapWidth = bmpW,
                                                bitmapHeight = bmpH,
                                                drawX = x,
                                                drawY = y,
                                                drawW = drawW,
                                                drawH = drawH,
                                            )
                                        }
                                    }
                                } finally {
                                    prepared.recycleOwnedBitmap()
                                }
                            }
                        } finally {
                            channel.cancel()
                            producer.cancel()
                            withContext(NonCancellable) {
                                producer.join()
                            }
                        }
                    }
                    if (doc.numberOfPages != source.pageCount) return@runSuspendCatching null
                    ensureNotCancelled()
                    onProgress(
                        ScanExportProgress(
                            completedPages = source.pageCount,
                            totalPages = source.pageCount,
                            currentPage = source.pageCount,
                            stage = ScanExportStage.FINALIZING,
                        ),
                    )
                    doc.save(temp)
                }
                ensureNotCancelled()
                val pageCount = readPageCount(temp)
                if (pageCount <= 0) return@runSuspendCatching null
                ensureNotCancelled()
                replaceFileAtomically(temp, destination, AtomicMoveFallback.ANY_EXCEPTION)
                val thumbPath = renderThumbnailFileForPath(id, destination, false)?.absolutePath
                val doc = addDocument(
                    id = id,
                    name = cleanName,
                    file = destination,
                    pageCount = pageCount,
                    folderName = "Camera Scans",
                    categoryTag = "Scans",
                    thumbnailPath = thumbPath,
                )
                // Index after saving so any embedded OCR text layer is immediately searchable.
                scheduleBackgroundIndex(doc)
                ScannedPdfExport(doc, imageOnlyPages)
            }.getOrNull()
        } finally {
            ocrSession?.close()
            runCatching { source.close() }
            if (temp.exists()) runCatching { temp.delete() }
            if (scratchDir.exists()) runCatching { scratchDir.deleteRecursively() }
        }
    }

    private fun encodeScannedPageBytes(
        bitmap: Bitmap,
        encoding: ScannedPageEncoding,
        jpegQuality: Float,
    ): EncodedScannedImage {
        val quality = jpegQuality.coerceIn(0.10f, 1f)
        return when (encoding) {
            ScannedPageEncoding.MONOCHROME_CCITT -> {
                runCatching { encodeCcittGroup4Bytes(bitmap) }
                    .getOrElse { encodeColorJpegBytes(bitmap, quality) }
            }
            ScannedPageEncoding.GRAYSCALE_JPEG -> {
                runCatching { encodeGrayscaleJpegBytes(bitmap, quality) }
                    .getOrElse { encodeColorJpegBytes(bitmap, quality) }
            }
            ScannedPageEncoding.COLOR_JPEG -> encodeColorJpegBytes(bitmap, quality)
        }
    }

    private fun createPdfImageFromEncoded(
        doc: PDDocument,
        encoded: EncodedScannedImage,
    ): PDImageXObject = when (encoded) {
        is EncodedScannedImage.ColorJpeg -> {
            JPEGFactory.createFromStream(doc, ByteArrayInputStream(encoded.bytes))
        }
        is EncodedScannedImage.GrayscaleJpeg -> {
            PDImageXObject(
                doc,
                ByteArrayInputStream(encoded.bytes),
                COSName.DCT_DECODE,
                encoded.width,
                encoded.height,
                8,
                PDDeviceGray.INSTANCE,
            )
        }
        is EncodedScannedImage.CcittGroup4 -> {
            val decodeParms = COSDictionary().apply {
                setInt(COSName.COLUMNS, encoded.width)
                setInt(COSName.ROWS, encoded.height)
                setInt(COSName.K, -1)
            }
            val image = PDImageXObject(
                doc,
                ByteArrayInputStream(encoded.bytes),
                COSName.CCITTFAX_DECODE,
                encoded.width,
                encoded.height,
                1,
                PDDeviceGray.INSTANCE,
            )
            image.cosObject.setItem(COSName.DECODE_PARMS, decodeParms)
            image
        }
    }

    private fun encodeColorJpegBytes(
        bitmap: Bitmap,
        jpegQuality: Float,
    ): EncodedScannedImage.ColorJpeg {
        val qualityPercent = (jpegQuality * 100f).roundToInt().coerceIn(1, 100)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, qualityPercent, out)
        return EncodedScannedImage.ColorJpeg(
            bytes = out.toByteArray(),
            width = bitmap.width,
            height = bitmap.height,
        )
    }

    private fun encodeGrayscaleJpegBytes(
        bitmap: Bitmap,
        jpegQuality: Float,
    ): EncodedScannedImage.GrayscaleJpeg {
        val qualityPercent = (jpegQuality * 100f).roundToInt().coerceIn(1, 100)
        val encodedBytes = GrayscaleJpegEncoder.encode(bitmap, quality = qualityPercent)
        return EncodedScannedImage.GrayscaleJpeg(
            bytes = encodedBytes,
            width = bitmap.width,
            height = bitmap.height,
        )
    }

    private fun encodeCcittGroup4Bytes(bitmap: Bitmap): EncodedScannedImage.CcittGroup4 {
        val width = bitmap.width
        val height = bitmap.height
        val rowBytes = (width + 7) / 8
        val packed = ByteArray(rowBytes * height)
        val lumaBytes = ByteArray(width * height)
        val histogram = IntArray(256)
        val stripRows = min(CCITT_STRIP_ROWS, height.coerceAtLeast(1))
        val stripPixels = IntArray(width * stripRows)

        // Single strip-batched luma pass: builds the Otsu histogram and caches 8-bit luma
        // so bit-packing needs zero additional Bitmap.getPixels JNI calls.
        var y = 0
        while (y < height) {
            val rowsToRead = min(stripRows, height - y)
            bitmap.getPixels(stripPixels, 0, width, 0, y, width, rowsToRead)
            val pixelCount = rowsToRead * width
            val lumaBase = y * width
            for (i in 0 until pixelCount) {
                val px = stripPixels[i]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val luma = (r * 77 + g * 150 + b * 29) shr 8
                histogram[luma]++
                lumaBytes[lumaBase + i] = luma.toByte()
            }
            y += rowsToRead
        }

        // Otsu thresholding keeps anti-aliased BW_DOCUMENT strokes at their original weight
        // instead of clipping them at a fixed 128 luma.
        val threshold = computeBilevelThresholdFromHistogram(
            histogram = histogram,
            totalPixels = width.toLong() * height.toLong(),
        )

        for (row in 0 until height) {
            val lumaRowOffset = row * width
            val packedRowOffset = row * rowBytes
            for (x in 0 until width) {
                val luma = lumaBytes[lumaRowOffset + x].toInt() and 0xFF
                // CCITTFaxEncoderStream expects 1 = black, 0 = white (matching PDF BlackIs1=false)
                // Otsu includes the threshold bin in the darker class.
                if (luma <= threshold) {
                    val byteIdx = packedRowOffset + (x ushr 3)
                    packed[byteIdx] = (packed[byteIdx].toInt() or (0x80 ushr (x and 7))).toByte()
                }
            }
        }

        val decodeParms = COSDictionary().apply {
            setInt(COSName.COLUMNS, width)
            setInt(COSName.ROWS, height)
            // Group 4 (2D) must be declared before the filter writes the stream so the
            // encoder emits a G4-coded stream that matches the decoder parameters.
            setInt(COSName.K, -1)
        }
        val encodedOut = ByteArrayOutputStream()
        FilterFactory.INSTANCE.getFilter(COSName.CCITTFAX_DECODE).encode(
            ByteArrayInputStream(packed),
            encodedOut,
            decodeParms,
            0,
        )
        return EncodedScannedImage.CcittGroup4(
            bytes = encodedOut.toByteArray(),
            width = width,
            height = height,
        )
    }

    /**
     * Otsu's method over the luma histogram. Scanned bilevel pages are strongly bimodal
     * (ink vs. paper), so the class-separating threshold preserves stroke weight for
     * anti-aliased edges. Falls back to a mid-gray threshold for degenerate histograms.
     */
    internal fun computeBilevelThresholdFromHistogram(
        histogram: IntArray,
        totalPixels: Long,
    ): Int {
        if (totalPixels <= 0L) return DEFAULT_BILEVEL_THRESHOLD
        val total = totalPixels.coerceAtLeast(1L)
        var weightedSum = 0.0
        for (level in 0..255) {
            weightedSum += level.toDouble() * histogram[level]
        }
        var backgroundWeight = 0L
        var backgroundSum = 0.0
        var bestVariance = -1.0
        var bestThreshold = DEFAULT_BILEVEL_THRESHOLD
        for (level in 0..255) {
            backgroundWeight += histogram[level]
            if (backgroundWeight == 0L) continue
            val foregroundWeight = total - backgroundWeight
            if (foregroundWeight == 0L) break
            backgroundSum += level.toDouble() * histogram[level]
            val backgroundMean = backgroundSum / backgroundWeight
            val foregroundMean = (weightedSum - backgroundSum) / foregroundWeight
            val meanDelta = backgroundMean - foregroundMean
            val variance = backgroundWeight.toDouble() * foregroundWeight.toDouble() * meanDelta * meanDelta
            if (variance > bestVariance) {
                bestVariance = variance
                bestThreshold = level
            }
        }
        return bestThreshold.coerceIn(MIN_BILEVEL_THRESHOLD, MAX_BILEVEL_THRESHOLD)
    }

    private fun sanitizePdfWinAnsi(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when {
                ch.code in 32..126 -> sb.append(ch)
                ch == '\t' -> sb.append("    ")
                ch == '•' || ch == '·' -> sb.append("-")
                ch == '“' || ch == '”' -> sb.append('"')
                ch == '‘' || ch == '’' -> sb.append('\'')
                ch == '—' || ch == '–' -> sb.append('-')
                ch.code in 160..255 -> sb.append(ch)
                else -> sb.append(' ')
            }
        }
        return sb.toString()
    }

    /**
     * Appends an invisible (RenderingMode.NEITHER) searchable text layer for the OCR lines found
     * in [bitmapWidth] x [bitmapHeight]. Bounding boxes are mapped from bitmap pixels into the
     * image's PDF placement rectangle ([drawX], [drawY], [drawW], [drawH]) so selection and
     * extraction line up with the visible scan.
     */
    private fun writeSearchableOcrText(
        doc: PDDocument,
        page: PDPage,
        lines: List<ScannedOcrLine>,
        bitmapWidth: Int,
        bitmapHeight: Int,
        drawX: Float,
        drawY: Float,
        drawW: Float,
        drawH: Float,
    ) {
        if (lines.isEmpty() || bitmapWidth <= 0 || bitmapHeight <= 0 || drawW <= 0f || drawH <= 0f) {
            return
        }
        val scaleX = drawW / bitmapWidth.toFloat()
        val scaleY = drawH / bitmapHeight.toFloat()
        val font = PDType1Font.HELVETICA
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.saveGraphicsState()
            cs.setRenderingMode(RenderingMode.NEITHER)
            for (line in lines) {
                val text = line.text
                val fontSize = ((line.bottom - line.top) * scaleY).coerceIn(2f, 96f)
                val textX = (drawX + line.left * scaleX).coerceIn(drawX, drawX + drawW)
                val baselineY = (drawY + drawH - line.bottom * scaleY).coerceIn(drawY, drawY + drawH)
                val targetWidth = (line.right - line.left) * scaleX
                val naturalWidth = runCatching { font.getStringWidth(text) }
                    .getOrNull()
                    ?.let { width -> width / 1000f * fontSize }
                    ?: 0f
                cs.beginText()
                cs.setFont(font, fontSize)
                cs.newLineAtOffset(textX, baselineY)
                if (naturalWidth > 0f && targetWidth > 1f) {
                    cs.setHorizontalScaling((targetWidth / naturalWidth * 100f).coerceIn(20f, 400f))
                } else {
                    cs.setHorizontalScaling(100f)
                }
                cs.showText(text)
                cs.endText()
            }
            cs.restoreGraphicsState()
        }
    }

    /**
     * Merges 1 or more PDF documents into a single output PDF document.
     *
     * Keeps all source [PDDocument] instances open until *after* `output.save(temp)`
     * completes (and also uses [PDFMergerUtility] where applicable) so imported page streams
     * (`COSStream`) are never closed prematurely before serialization.
     */
    fun mergeDocuments(docs: List<PdfDocument>): PdfDocument? =
        mergeDocuments(docs, null)

    fun mergeDocuments(docs: List<PdfDocument>, customTitle: String?): PdfDocument? =
        mergeDocuments(docs, customTitle, emptyMap())

    fun mergeDocuments(
        docs: List<PdfDocument>,
        customTitle: String?,
        passwords: Map<String, String>,
        outputEncryptionConfig: EncryptionConfig? = null,
        ensureActive: () -> Unit = {},
    ): PdfDocument? {
        ensureDirectories()
        PdfBoxRuntime.ensureInitialized(context)
        val validDocs = docs.filter { it.file.exists() && it.file.length() > 0L }
        if (validDocs.isEmpty()) return null
        ensureActive()
        val estimatedMergeBytes = validDocs.sumOf { it.file.length() }
        val storageCheck = storagePreflightChecker.checkAvailableSpaceSync(context, estimatedMergeBytes)
        if (!storageCheck.hasEnoughSpace) {
            lastStorageErrorRef.set(storagePreflightChecker.formatLowStorageMessage(context, storageCheck))
            return null
        }

        val id = UUID.randomUUID().toString()
        val rawName = customTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Merged ${formatFileTimestamp()}.pdf"
        val cleanName = SafeFilePaths.sanitizeDocumentName(rawName, "Merged.pdf")
        val destination = SafeFilePaths.resolveConfinedFile(rootDir, "${id}_${sanitizeFileName(cleanName)}")
        val temp = File(rootDir, ".tmp_merge_$id.pdf")
        val reencTemp = File(rootDir, ".tmp_merge_enc_$id.pdf")
        val mergeScratchDir = File(tempDir, ".tmp_merge_scratch_$id").apply { mkdirs() }
        val tempDecryptedFiles = mutableListOf<File>()

        return try {
            try {
                val hasEncryptedOrPasswords = outputEncryptionConfig != null ||
                    passwords.isNotEmpty() ||
                    validDocs.any { it.isEncrypted || PdfPasswordHelper.isPasswordProtected(it.file) }

                var detectedEncConfig: EncryptionConfig? = outputEncryptionConfig
                val mergeSourceFiles = mutableListOf<File>()

                if (hasEncryptedOrPasswords) {
                    for ((index, sourceDoc) in validDocs.withIndex()) {
                        ensureActive()
                        val pw = passwords[sourceDoc.id]
                        val isSourceEncrypted = sourceDoc.isEncrypted || PdfPasswordHelper.isPasswordProtected(sourceDoc.file)
                        if (isSourceEncrypted) {
                            val decryptedFile = File(mergeScratchDir, ".tmp_merge_dec_${index}_$id.pdf")
                            tempDecryptedFiles.add(decryptedFile)
                            when (val res = PdfPasswordHelper.decryptToFile(sourceDoc.file, decryptedFile, pw.orEmpty())) {
                                is PdfDecryptResult.Success -> {
                                    if (detectedEncConfig == null && !pw.isNullOrEmpty()) {
                                        detectedEncConfig = res.encryptionConfig
                                    }
                                    mergeSourceFiles.add(decryptedFile)
                                }
                                is PdfDecryptResult.WrongPassword, is PdfDecryptResult.Error -> return null
                            }
                        } else {
                            mergeSourceFiles.add(sourceDoc.file)
                        }
                    }
                } else {
                    validDocs.forEach { mergeSourceFiles.add(it.file) }
                }

                ensureActive()

                // Strategy 1: Bounded PDFMergerUtility handles cross-document resource cloning, AcroForms, and streams
                var mergedPageCount = runCatching {
                    val merger = PDFMergerUtility()
                    mergeSourceFiles.forEach { sourceFile ->
                        merger.addSource(sourceFile)
                    }
                    merger.destinationFileName = temp.absolutePath
                    merger.mergeDocuments(PdfBoxMemory.createMergeMemoryUsageSetting(tempDir = mergeScratchDir))
                    if (temp.exists()) readPageCount(temp) else 0
                }.getOrDefault(0)

                ensureActive()

                // Strategy 2: Bounded fallback only if PDFMergerUtility throws or yields 0 pages on malformed inputs
                if (mergedPageCount <= 0) {
                    if (temp.exists()) runCatching { temp.delete() }
                    val openedSources = mutableListOf<PDDocument>()
                    try {
                        PdfBoxMemory.createDocument(tempDir = mergeScratchDir).use { output ->
                            for (sourceFile in mergeSourceFiles) {
                                ensureActive()
                                val src = PdfBoxMemory.load(sourceFile, tempDir = mergeScratchDir)
                                openedSources.add(src)
                                for (page in src.pages) {
                                    ensureActive()
                                    output.importPage(page)
                                }
                            }
                            if (output.numberOfPages == 0) return null
                            mergedPageCount = output.numberOfPages
                            ensureActive()
                            output.save(temp)
                        }
                    } finally {
                        openedSources.forEach { src -> runCatching { src.close() } }
                    }
                }

                if (mergedPageCount <= 0) return null
                ensureActive()

                val isOutputEncrypted: Boolean
                val finalSource = if (hasEncryptedOrPasswords) {
                    val encCfg = detectedEncConfig ?: return null
                    val ok = PdfPasswordHelper.encryptFile(
                        source = temp,
                        destination = reencTemp,
                        config = encCfg,
                    )
                    runCatching { temp.delete() }
                    if (!ok || !reencTemp.exists()) return null
                    isOutputEncrypted = true
                    reencTemp
                } else {
                    isOutputEncrypted = false
                    temp
                }

                ensureActive()
                replaceFileAtomically(finalSource, destination, AtomicMoveFallback.ANY_EXCEPTION)
                val thumbPath = renderThumbnailFileForPath(id, destination, isOutputEncrypted)?.absolutePath
                val doc = addDocument(
                    id = id,
                    name = cleanName,
                    file = destination,
                    pageCount = mergedPageCount,
                    isEncrypted = isOutputEncrypted,
                    thumbnailPath = thumbPath,
                )
                scheduleBackgroundIndex(doc)
                doc
            } catch (ce: kotlinx.coroutines.CancellationException) {
                if (destination.exists()) runCatching { destination.delete() }
                throw ce
            } catch (e: Exception) {
                android.util.Log.w("DocumentStore", "Failed to merge documents", e)
                null
            }
        } finally {
            tempDecryptedFiles.forEach { file ->
                if (file.exists()) runCatching { file.delete() }
            }
            if (temp.exists()) runCatching { temp.delete() }
            if (reencTemp.exists()) runCatching { reencTemp.delete() }
            if (mergeScratchDir.exists()) runCatching { mergeScratchDir.deleteRecursively() }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Deep PDF Content Search
    // ---------------------------------------------------------------------------------------------

    suspend fun searchDocumentsDeepSuspend(
        query: String,
        syncBeforeSearch: Boolean = true,
        allowSubstringFallback: Boolean = true,
    ): List<DeepSearchHit> {
        val ctx = currentCoroutineContext()
        return searchDocumentsDeepInternal(
            query = query,
            syncBeforeSearch = syncBeforeSearch,
            allowSubstringFallback = allowSubstringFallback,
            checkCancelled = { ctx.ensureActive() },
        )
    }

    fun scheduleLibraryIndexSync(): Job {
        synchronized(librarySyncLock) {
            val active = librarySyncJob
            if (active != null && active.isActive) {
                return active
            }
            val job = indexScope.launch {
                val ctx = coroutineContext
                try {
                    syncLibrarySearchIndex(
                        checkCancelled = { ctx.ensureActive() },
                        reportProgress = true,
                    )
                } finally {
                    _searchIndexSyncState.value = SearchIndexSyncState()
                }
            }
            librarySyncJob = job
            return job
        }
    }

    private fun syncLibrarySearchIndex(
        activeDocs: List<PdfDocument> = listDocuments(),
        checkCancelled: () -> Unit,
        reportProgress: Boolean = false,
    ) {
        val backend = textBackendProvider() ?: return
        checkCancelled()
        if (activeDocs.isEmpty()) return

        val indexedFingerprints = searchIndex.getIndexedFingerprints()
        val docsToIndex = activeDocs.filter { doc ->
            !doc.isEncrypted &&
                doc.file.exists() &&
                indexedFingerprints[doc.id] != DocumentFingerprint.from(doc.id, doc.file)
        }
        if (docsToIndex.isEmpty()) return

        if (reportProgress) {
            _searchIndexSyncState.value = SearchIndexSyncState(
                isIndexing = true,
                indexedCount = 0,
                totalCount = docsToIndex.size,
            )
        }
        var processedCount = 0
        var pendingNotifications = 0
        var lastNotifyNanos = System.nanoTime()
        try {
            for (doc in docsToIndex) {
                checkCancelled()
                val indexed = indexDocumentWithBackend(
                    backend = backend,
                    doc = doc,
                    checkCancelled = checkCancelled,
                    notifyMutated = false,
                )
                processedCount++
                if (reportProgress) {
                    _searchIndexSyncState.value = SearchIndexSyncState(
                        isIndexing = true,
                        indexedCount = processedCount,
                        totalCount = docsToIndex.size,
                    )
                }
                if (indexed) {
                    pendingNotifications++
                    val nowNanos = System.nanoTime()
                    val elapsedMs = (nowNanos - lastNotifyNanos) / 1_000_000L
                    if (pendingNotifications >= SEARCH_SYNC_NOTIFY_BATCH_DOCS ||
                        elapsedMs >= SEARCH_SYNC_NOTIFY_INTERVAL_MS
                    ) {
                        _searchIndexRevision.update { it + 1L }
                        pendingNotifications = 0
                        lastNotifyNanos = nowNanos
                    }
                }
            }
        } finally {
            if (pendingNotifications > 0) {
                _searchIndexRevision.update { it + 1L }
            }
            if (reportProgress) {
                _searchIndexSyncState.value = SearchIndexSyncState()
            }
        }
    }

    private fun searchDocumentsDeepInternal(
        query: String,
        syncBeforeSearch: Boolean,
        allowSubstringFallback: Boolean,
        checkCancelled: () -> Unit,
    ): List<DeepSearchHit> {
        val trimmed = query.trim()
        if (trimmed.length < 2) return emptyList()
        checkCancelled()

        val activeDocs = listDocuments()
        if (activeDocs.isEmpty()) return emptyList()

        if (syncBeforeSearch) {
            if (textBackendProvider() == null) return emptyList()
            syncLibrarySearchIndex(
                activeDocs = activeDocs,
                checkCancelled = checkCancelled,
            )
        }

        checkCancelled()
        return searchIndex.search(
            query = trimmed,
            orderedActiveDocs = activeDocs,
            maxHits = DocumentSearchIndex.DEFAULT_MAX_HITS,
            allowSubstringFallback = allowSubstringFallback,
            checkCancelled = checkCancelled,
        )
    }

    private fun indexDocumentWithBackend(
        backend: RustPdfEditingBackend,
        doc: PdfDocument,
        checkCancelled: () -> Unit,
        notifyMutated: Boolean = true,
    ): Boolean {
        if (doc.isEncrypted) return false
        val file = doc.file
        if (!file.exists()) return false
        val fingerprintBefore = DocumentFingerprint.from(doc.id, file)
        checkCancelled()

        val extractedPages = try {
            backend.openIsolatedSession(file).use { session ->
                val pageCount = session.pageCount()
                val pages = ArrayList<String>(pageCount.coerceAtLeast(0))
                for (pageIndex in 0 until pageCount) {
                    checkCancelled()
                    val pageText = try {
                        session.extractPageText(pageIndex)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        runCatching { android.util.Log.w("DocumentStore", "Failed to extract page $pageIndex text for search index", e) }
                        ""
                    }
                    pages.add(pageText)
                }
                pages
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            runCatching { android.util.Log.w("DocumentStore", "Failed to index document ${doc.id}", e) }
            searchIndex.markDocumentFailed(fingerprintBefore)
            return false
        }

        checkCancelled()
        if (!file.exists()) return false
        val fingerprintAfter = DocumentFingerprint.from(doc.id, file)
        if (fingerprintAfter != fingerprintBefore) {
            return false
        }
        val latest = getDocument(doc.id)
        if (latest == null) {
            return false
        }
        searchIndex.upsertDocument(fingerprintBefore, extractedPages, notifyMutated = notifyMutated)
        return true
    }

    internal fun scheduleBackgroundIndex(doc: PdfDocument) {
        if (doc.isEncrypted) return
        val docId = doc.id
        val job = indexScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = currentCoroutineContext()[Job]
            try {
                onBeforeBackgroundIndex?.invoke(docId)
                currentCoroutineContext().ensureActive()
                val backend = textBackendProvider() ?: return@launch
                if (!doc.file.exists()) return@launch
                val currentFp = DocumentFingerprint.from(doc.id, doc.file)
                if (searchIndex.isDocumentIndexed(currentFp)) return@launch
                val ctx = coroutineContext
                indexDocumentWithBackend(
                    backend = backend,
                    doc = doc,
                    checkCancelled = { ctx.ensureActive() },
                )
            } finally {
                if (currentJob != null) {
                    indexingJobsByDocId.remove(docId, currentJob)
                }
            }
        }
        indexingJobsByDocId.put(docId, job)?.cancel()
        job.start()
    }

    private fun scheduleBackgroundThumbnail(doc: PdfDocument) {
        val docId = doc.id
        val job = thumbnailScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = currentCoroutineContext()[Job]
            try {
                onBeforeBackgroundThumbnailRender?.invoke(docId)
                currentCoroutineContext().ensureActive()
                val thumbPath = synchronized(fileLockFor(docId)) {
                    val latest = getDocument(docId) ?: return@synchronized null
                    if (!latest.file.exists()) return@synchronized null
                    renderThumbnailFileForPath(latest.id, latest.file, latest.isEncrypted)?.absolutePath
                } ?: return@launch
                currentCoroutineContext().ensureActive()
                synchronized(metadataLock) {
                    ensureDirectoriesLocked()
                    val cache = ensureCacheLoadedLocked()
                    val current = cache[docId] ?: return@synchronized
                    if (current.thumbnailPath != thumbPath) {
                        cache[docId] = current.copy(thumbnailPath = thumbPath)
                        persistCacheLocked(cache)
                    }
                }
            } finally {
                if (currentJob != null) {
                    thumbnailJobsByDocId.remove(docId, currentJob)
                }
            }
        }
        thumbnailJobsByDocId.put(docId, job)?.cancel()
        job.start()
    }

    // ---------------------------------------------------------------------------------------------
    // Document Lifecycle, Folders, Categories & Trash Mutations
    // ---------------------------------------------------------------------------------------------

    fun duplicateDocument(doc: PdfDocument): PdfDocument? = duplicateDocument(doc.id)

    fun duplicateDocument(id: String): PdfDocument? {
        ensureDirectories()
        val original = getDocument(id) ?: return null
        val newId = UUID.randomUUID().toString()
        val name = "Copy of ${original.name}"
        val destination = File(rootDir, "${newId}_${sanitizeFileName(name)}")
        val temp = File(rootDir, ".tmp_dup_$newId.pdf")

        return runCatching {
            original.file.copyTo(temp, overwrite = true)
            replaceFileAtomically(temp, destination, AtomicMoveFallback.ANY_EXCEPTION)
            val thumbPath = renderThumbnailFileForPath(newId, destination, original.isEncrypted)?.absolutePath
            val copy = addDocument(
                id = newId,
                name = name,
                file = destination,
                pageCount = original.pageCount,
                folderName = original.folderName,
                categoryTag = original.categoryTag,
                isEncrypted = original.isEncrypted,
                thumbnailPath = thumbPath,
            )
            scheduleBackgroundIndex(copy)
            copy
        }.getOrNull().also {
            if (temp.exists()) temp.delete()
        }
    }

    fun permanentlyDeleteDocument(id: String): Boolean = permanentlyDeleteDocuments(setOf(id)) > 0

    fun moveToTrash(id: String, nowMillis: Long = System.currentTimeMillis()): PdfDocument? {
        val trashed = synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            val existing = cache[id] ?: return@synchronized null
            if (existing.isTrashed) return@synchronized existing
            val updated = existing.copy(trashedAt = nowMillis)
            cache[id] = updated
            persistCacheLocked(cache)
            updated
        }
        if (trashed != null) {
            searchIndex.deleteDocument(id)
        }
        return trashed
    }

    fun moveToTrash(ids: Collection<String>, nowMillis: Long = System.currentTimeMillis()): Int {
        if (ids.isEmpty()) return 0
        val trashedIds = synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            val moved = mutableListOf<String>()
            for (id in ids) {
                val existing = cache[id] ?: continue
                if (existing.isTrashed) continue
                cache[id] = existing.copy(trashedAt = nowMillis)
                moved.add(id)
            }
            if (moved.isNotEmpty()) {
                persistCacheLocked(cache)
            }
            moved
        }
        if (trashedIds.isNotEmpty()) {
            searchIndex.deleteDocuments(trashedIds)
        }
        return trashedIds.size
    }

    fun restoreFromTrash(id: String): PdfDocument? {
        val restored = synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            val existing = cache[id] ?: return@synchronized null
            if (!existing.isTrashed) return@synchronized existing
            val updated = existing.copy(trashedAt = null)
            cache[id] = updated
            persistCacheLocked(cache)
            updated
        }
        if (restored != null) {
            scheduleBackgroundIndex(restored)
        }
        return restored
    }

    fun restoreFromTrash(ids: Collection<String>): Int {
        if (ids.isEmpty()) return 0
        val restoredDocs = synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            val restored = mutableListOf<PdfDocument>()
            for (id in ids) {
                val existing = cache[id] ?: continue
                if (!existing.isTrashed) continue
                val updated = existing.copy(trashedAt = null)
                cache[id] = updated
                restored.add(updated)
            }
            if (restored.isNotEmpty()) {
                persistCacheLocked(cache)
            }
            restored
        }
        restoredDocs.forEach { scheduleBackgroundIndex(it) }
        return restoredDocs.size
    }

    fun emptyTrash(): Int {
        val trashedIds = synchronized(metadataLock) {
            ensureDirectoriesLocked()
            ensureCacheLoadedLocked().values.filter { it.isTrashed }.map { it.id }.toSet()
        }
        return permanentlyDeleteDocuments(trashedIds)
    }

    fun purgeExpiredTrash(
        nowMillis: Long = System.currentTimeMillis(),
        retentionMillis: Long = TRASH_RETENTION_MILLIS,
    ): Int {
        val expiredIds = synchronized(metadataLock) {
            ensureDirectoriesLocked()
            ensureCacheLoadedLocked().values
                .filter { doc ->
                    val trashedAt = doc.trashedAt
                    trashedAt != null && (nowMillis - trashedAt) >= retentionMillis
                }
                .map { it.id }
                .toSet()
        }
        return permanentlyDeleteDocuments(expiredIds)
    }

    fun permanentlyDeleteDocuments(ids: Set<String>): Int {
        if (ids.isEmpty()) return 0
        val deletedIds = synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            val toDelete = ids.mapNotNull { cache.remove(it) }
            if (toDelete.isEmpty()) return@synchronized emptyList<String>()
            toDelete.forEach { doc ->
                runCatching { doc.file.delete() }
                doc.thumbnailPath?.let { runCatching { File(it).delete() } }
                documentFileLocks.remove(doc.id)
            }
            persistCacheLocked(cache)
            toDelete.map { it.id }
        }
        if (deletedIds.isNotEmpty()) {
            searchIndex.deleteDocuments(deletedIds)
            readingPositionStore.deleteAll(deletedIds)
        }
        return deletedIds.size
    }

    fun renameDocument(id: String, newName: String): PdfDocument? {
        val clean = newName.trim().ifEmpty { return null }
        val finalName = SafeFilePaths.sanitizeDocumentName(clean)
        return synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            val existing = cache[id] ?: return@synchronized null
            val updated = existing.copy(name = finalName, modifiedAt = System.currentTimeMillis())
            cache[id] = updated
            persistCacheLocked(cache)
            updated
        }
    }

    fun setDocumentFolder(id: String, folderName: String?): PdfDocument? {
        val normalized = folderName?.takeIf { f -> f.isNotBlank() }
        return synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            val existing = cache[id] ?: return@synchronized null
            val updated = existing.copy(folderName = normalized)
            cache[id] = updated
            persistCacheLocked(cache)
            updated
        }
    }

    fun setDocumentsFolder(ids: Collection<String>, folderName: String?): Int {
        if (ids.isEmpty()) return 0
        val normalized = folderName?.takeIf { f -> f.isNotBlank() }
        return synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            var count = 0
            for (id in ids) {
                val existing = cache[id] ?: continue
                cache[id] = existing.copy(folderName = normalized)
                count++
            }
            if (count > 0) {
                persistCacheLocked(cache)
            }
            count
        }
    }

    fun deleteDocument(doc: PdfDocument) {
        deleteDocument(doc.id)
    }

    fun deleteDocument(id: String) {
        val removed = synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            val doc = cache.remove(id)
            if (doc != null) {
                persistCacheLocked(cache)
            }
            doc
        }
        if (removed != null) {
            runCatching { removed.file.delete() }
            removed.thumbnailPath?.let { runCatching { File(it).delete() } }
        }
        searchIndex.deleteDocument(id)
        readingPositionStore.delete(id)
    }

    fun toggleFavorite(doc: PdfDocument): PdfDocument =
        toggleFavorite(doc.id) ?: doc

    fun toggleFavorite(id: String): PdfDocument? = synchronized(metadataLock) {
        ensureDirectoriesLocked()
        val cache = ensureCacheLoadedLocked()
        val existing = cache[id] ?: return@synchronized null
        val updated = existing.copy(isFavorite = !existing.isFavorite)
        cache[id] = updated
        persistCacheLocked(cache)
        updated
    }

    fun markDocumentOpened(id: String): PdfDocument? = synchronized(metadataLock) {
        ensureDirectoriesLocked()
        val cache = ensureCacheLoadedLocked()
        val existing = cache[id] ?: return@synchronized null
        val updated = existing.copy(lastOpenedAt = System.currentTimeMillis())
        cache[id] = updated
        persistCacheLocked(cache)
        updated
    }

    fun updateReadingPosition(
        id: String,
        pageIndex: Int,
        scrollOffset: Int,
    ): PdfDocument? {
        val existing = _documentsFlow.value.firstOrNull { it.id == id }
            ?: getDocument(id)
            ?: return null
        val clampedPage = pageIndex.coerceAtLeast(0).let { idx ->
            if (existing.pageCount > 0) idx.coerceAtMost(existing.pageCount - 1) else idx
        }
        val clampedOffset = scrollOffset.coerceAtLeast(0)
        readingPositionStore.upsert(id, clampedPage, clampedOffset)
        return existing.copy(
            lastReadPage = clampedPage,
            lastReadScrollOffset = clampedOffset,
        )
    }

    fun registerNewDocument(
        id: String,
        name: String,
        file: File,
        knownPageCount: Int? = null,
        isEncrypted: Boolean? = null,
    ): PdfDocument? {
        ensureDirectories()
        PdfBoxRuntime.ensureInitialized(context)
        val detectedEncrypted = isEncrypted ?: PdfPasswordHelper.isPasswordProtected(file)
        val pageCount = knownPageCount?.takeIf { it > 0 }
            ?: if (detectedEncrypted) 0 else readPageCount(file)
        if (!detectedEncrypted && pageCount <= 0) return null
        val thumbPath = renderThumbnailFileForPath(id, file, detectedEncrypted)?.absolutePath
        val registered = addDocument(
            id = id,
            name = name,
            file = file,
            pageCount = pageCount,
            isEncrypted = detectedEncrypted,
            thumbnailPath = thumbPath,
        )
        scheduleBackgroundIndex(registered)
        return registered
    }

    fun updateDocumentSecurityMetadata(
        id: String,
        pageCount: Int? = null,
        isEncrypted: Boolean? = null,
    ): PdfDocument? = synchronized(metadataLock) {
        ensureDirectoriesLocked()
        val cache = ensureCacheLoadedLocked()
        val existing = cache[id] ?: return@synchronized null
        val updated = existing.copy(
            pageCount = pageCount?.takeIf { it > 0 } ?: existing.pageCount,
            isEncrypted = isEncrypted ?: existing.isEncrypted,
        )
        cache[id] = updated
        persistCacheLocked(cache)
        updated
    }

    fun replaceFile(doc: PdfDocument, source: File): PdfDocument? =
        replaceFile(doc, source, knownPageCount = null, isEncrypted = null)

    internal fun replaceFile(
        doc: PdfDocument,
        source: File,
        knownPageCount: Int?,
        isEncrypted: Boolean? = null,
    ): PdfDocument? {
        ensureDirectories()
        PdfBoxRuntime.ensureInitialized(context)
        return synchronized(fileLockFor(doc.id)) {
            val effectiveEncrypted = isEncrypted ?: PdfPasswordHelper.isPasswordProtected(source)
            val pageCount = knownPageCount?.takeIf { it > 0 }
                ?: if (effectiveEncrypted) doc.pageCount.coerceAtLeast(0) else readPageCount(source).coerceAtLeast(1)
            val temp = File(doc.file.parentFile ?: rootDir, ".tmp_replace_${UUID.randomUUID()}.pdf")
            withActiveTempFiles(temp) {
                runCatching {
                    source.copyTo(temp, overwrite = true)
                    replaceFileAtomically(temp, doc.file, AtomicMoveFallback.ANY_EXCEPTION)
                    PdfPasswordHelper.invalidateCache(doc.file)
                    val newSize = doc.file.length()
                    val resultDoc = synchronized(metadataLock) {
                        ensureDirectoriesLocked()
                        val cache = ensureCacheLoadedLocked()
                        val current = cache[doc.id] ?: doc
                        val updated = current.copy(
                            sizeBytes = newSize,
                            modifiedAt = System.currentTimeMillis(),
                            pageCount = pageCount,
                            isEncrypted = effectiveEncrypted,
                            thumbnailPath = current.thumbnailPath,
                            hasLocalEdits = true,
                        )
                        cache[doc.id] = updated
                        persistCacheLocked(cache)
                        updated
                    }
                    searchIndex.deleteDocument(doc.id)
                    scheduleBackgroundIndex(resultDoc)
                    scheduleBackgroundThumbnail(resultDoc)
                    resultDoc
                }.getOrNull().also {
                    if (temp.exists()) temp.delete()
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Thumbnails
    // ---------------------------------------------------------------------------------------------

    internal fun renderThumbnailFile(doc: PdfDocument): File? =
        renderThumbnailFileForPath(doc.id, doc.file, doc.isEncrypted)

    internal data class ThumbnailEncodingSpec(
        val format: Bitmap.CompressFormat,
        val extension: String,
        val quality: Int = THUMBNAIL_COMPRESS_QUALITY,
    )

    internal fun thumbnailEncodingSpec(): ThumbnailEncodingSpec =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ThumbnailEncodingSpec(
                format = Bitmap.CompressFormat.WEBP_LOSSY,
                extension = "webp",
            )
        } else {
            ThumbnailEncodingSpec(
                format = Bitmap.CompressFormat.JPEG,
                extension = "jpg",
            )
        }

    private fun cleanupStaleThumbnails(docId: String, keepExtension: String) {
        for (ext in THUMBNAIL_EXTENSIONS) {
            if (ext == keepExtension) continue
            val staleFile = File(thumbDir, "$docId.$ext")
            if (staleFile.exists()) {
                runCatching { staleFile.delete() }
            }
        }
    }

    private fun renderThumbnailFileForPath(docId: String, pdfFile: File, isEncrypted: Boolean): File? {
        if (isEncrypted) {
            return renderLockedPlaceholderThumbnail(docId)
        }
        val spec = thumbnailEncodingSpec()
        return runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) return@runCatching null
                    renderer.openPage(0).use { page ->
                        val (targetW, targetH) = computeThumbnailDimensions(page.width, page.height)
                            ?: return@runCatching null
                        val bitmap = createBitmap(targetW, targetH)
                        thumbDir.mkdirs()
                        val thumbFile = File(thumbDir, "$docId.${spec.extension}")
                        val tempThumb = File(thumbDir, ".tmp_thumb_${docId}_${UUID.randomUUID()}.${spec.extension}")
                        withActiveTempFiles(tempThumb) {
                            try {
                                Canvas(bitmap).drawColor(Color.WHITE)
                                val renderScale = min(
                                    targetW.toFloat() / page.width.toFloat(),
                                    targetH.toFloat() / page.height.toFloat(),
                                )
                                val renderMatrix = Matrix().apply {
                                    setScale(renderScale, renderScale)
                                    postTranslate(
                                        (targetW - page.width * renderScale) / 2f,
                                        (targetH - page.height * renderScale) / 2f,
                                    )
                                }
                                page.render(bitmap, null, renderMatrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                                FileOutputStream(tempThumb).use { out ->
                                    bitmap.compress(spec.format, spec.quality, out)
                                }
                                replaceFileAtomically(tempThumb, thumbFile, AtomicMoveFallback.ANY_EXCEPTION)
                                cleanupStaleThumbnails(docId, keepExtension = spec.extension)
                                thumbFile
                            } finally {
                                bitmap.recycle()
                                if (tempThumb.exists()) tempThumb.delete()
                            }
                        }
                    }
                }
            }
        }.getOrNull()
    }

    private fun renderLockedPlaceholderThumbnail(docId: String): File? {
        val spec = thumbnailEncodingSpec()
        return runCatching {
            val targetW = 220
            val targetH = 280
            val bitmap = createBitmap(targetW, targetH)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(26, 28, 32))

            val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(102, 0, 76, 105)
                style = Paint.Style.FILL
            }
            val cx = targetW / 2f
            val cy = targetH / 2f - 10f
            canvas.drawCircle(cx, cy, 42f, circlePaint)

            val lockStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(142, 213, 255)
                style = Paint.Style.STROKE
                strokeWidth = 6f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            // Lock shackle
            canvas.drawArc(
                RectF(cx - 14f, cy - 26f, cx + 14f, cy + 2f),
                180f,
                180f,
                false,
                lockStroke,
            )
            // Lock body
            canvas.drawRoundRect(
                RectF(cx - 20f, cy - 8f, cx + 20f, cy + 22f),
                6f,
                6f,
                lockStroke,
            )

            thumbDir.mkdirs()
            val thumbFile = File(thumbDir, "$docId.${spec.extension}")
            val tempThumb = File(thumbDir, ".tmp_thumb_${docId}_${UUID.randomUUID()}.${spec.extension}")
            withActiveTempFiles(tempThumb) {
                try {
                    FileOutputStream(tempThumb).use { out ->
                        bitmap.compress(spec.format, spec.quality, out)
                    }
                    replaceFileAtomically(tempThumb, thumbFile, AtomicMoveFallback.ANY_EXCEPTION)
                    cleanupStaleThumbnails(docId, keepExtension = spec.extension)
                    thumbFile
                } finally {
                    bitmap.recycle()
                    if (tempThumb.exists()) tempThumb.delete()
                }
            }
        }.getOrNull()
    }

    fun updateThumbnailPaths(updates: Map<String, String>) {
        if (updates.isEmpty()) return
        synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            var changed = false
            for ((docId, thumbPath) in updates) {
                val existing = cache[docId] ?: continue
                if (existing.thumbnailPath != thumbPath) {
                    cache[docId] = existing.copy(thumbnailPath = thumbPath)
                    changed = true
                }
            }
            if (changed) {
                persistCacheLocked(cache)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Default starter PDF shown when the library is empty
    // ---------------------------------------------------------------------------------------------

    private fun queryUriByteSize(uri: Uri): Long? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) {
                    cursor.getLong(idx).takeIf { it > 0L }
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private fun createSamplePdf(requireEmptyCache: Boolean = true): PdfDocument? {
        PdfBoxRuntime.ensureInitialized(context)
        val id = UUID.randomUUID().toString()
        val name = WelcomePdfGenerator.FILE_NAME
        val destination = File(rootDir, "${id}_${sanitizeFileName(name)}")
        val temp = File(rootDir, ".tmp_sample_$id.pdf")
        val scratchDir = File(tempDir, ".tmp_sample_scratch_$id").apply { mkdirs() }

        try {
            val pageCount = WelcomePdfGenerator.write(context, temp, scratchDir)
            replaceFileAtomically(temp, destination, AtomicMoveFallback.ANY_EXCEPTION)
            val thumbPath = renderThumbnailFileForPath(id, destination, false)?.absolutePath
            val committed = synchronized(metadataLock) {
                ensureDirectoriesLocked()
                val cache = ensureCacheLoadedLocked()
                if (requireEmptyCache && cache.isNotEmpty()) {
                    null
                } else {
                    val now = System.currentTimeMillis()
                    val doc = PdfDocument(
                        id = id,
                        name = name,
                        filePath = destination.absolutePath,
                        sizeBytes = destination.length(),
                        pageCount = pageCount,
                        addedAt = now,
                        modifiedAt = now,
                        thumbnailPath = thumbPath,
                        folderName = null,
                        categoryTag = "PDFs",
                        isEncrypted = false,
                    )
                    cache[doc.id] = doc
                    persistCacheLocked(cache)
                    doc
                }
            }
            if (committed == null) {
                runCatching { destination.delete() }
                thumbPath?.let { runCatching { File(it).delete() } }
            }
            return committed
        } finally {
            if (temp.exists()) runCatching { temp.delete() }
            if (scratchDir.exists()) runCatching { scratchDir.deleteRecursively() }
        }
    }

    @Synchronized
    fun updateSourceLink(
        docId: String,
        sourceUri: String?,
        sourceWritable: Boolean,
        sourceDisplayLabel: String? = null,
        sourceContentSha256: String? = null,
    ): PdfDocument? {
        return synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            val existing = cache[docId] ?: return@synchronized null
            val updated = existing.copy(
                sourceUri = sourceUri,
                sourceWritable = sourceWritable,
                sourceDisplayLabel = sourceDisplayLabel ?: existing.sourceDisplayLabel,
                sourceContentSha256 = sourceContentSha256 ?: existing.sourceContentSha256,
            )
            cache[docId] = updated
            persistCacheLocked(cache)
            updated
        }
    }

    @Synchronized
    fun addBookmark(docId: String, pageIndex: Int, title: String): PdfDocument? {
        ensureDirectoriesLocked()
        val cleanTitle = title.trim().ifEmpty { "Page ${pageIndex + 1}" }
        val bookmark = PdfBookmark(
            id = UUID.randomUUID().toString(),
            pageIndex = pageIndex.coerceAtLeast(0),
            title = cleanTitle,
        )
        return updateBookmarksLocked(docId) { current ->
            (current + bookmark).sortedWith(compareBy<PdfBookmark> { it.pageIndex }.thenBy { it.createdAt })
        }
    }

    @Synchronized
    fun renameBookmark(docId: String, bookmarkId: String, newTitle: String): PdfDocument? {
        ensureDirectoriesLocked()
        val cleanTitle = newTitle.trim()
        if (cleanTitle.isEmpty()) return getDocument(docId)
        return updateBookmarksLocked(docId) { current ->
            current.map { if (it.id == bookmarkId) it.copy(title = cleanTitle) else it }
        }
    }

    @Synchronized
    fun deleteBookmark(docId: String, bookmarkId: String): PdfDocument? {
        ensureDirectoriesLocked()
        return updateBookmarksLocked(docId) { current ->
            current.filterNot { it.id == bookmarkId }
        }
    }

    @Synchronized
    fun remapBookmarksOnPageMove(docId: String, fromIndex: Int, toIndex: Int): PdfDocument? {
        ensureDirectoriesLocked()
        if (fromIndex == toIndex) return getDocument(docId)
        return updateBookmarksLocked(docId) { current ->
            current.map { bm ->
                val mapped = when {
                    bm.pageIndex == fromIndex -> toIndex
                    fromIndex < toIndex && bm.pageIndex in (fromIndex + 1)..toIndex -> bm.pageIndex - 1
                    fromIndex > toIndex && bm.pageIndex in toIndex until fromIndex -> bm.pageIndex + 1
                    else -> bm.pageIndex
                }
                bm.copy(pageIndex = mapped)
            }.sortedWith(compareBy<PdfBookmark> { it.pageIndex }.thenBy { it.createdAt })
        }
    }

    @Synchronized
    fun remapBookmarksOnPagesDeleted(docId: String, deletedIndices: Set<Int>): PdfDocument? {
        ensureDirectoriesLocked()
        if (deletedIndices.isEmpty()) return getDocument(docId)
        return updateBookmarksLocked(docId) { current ->
            current.mapNotNull { bm ->
                if (bm.pageIndex in deletedIndices) {
                    null
                } else {
                    val shift = deletedIndices.count { it < bm.pageIndex }
                    bm.copy(pageIndex = (bm.pageIndex - shift).coerceAtLeast(0))
                }
            }.sortedWith(compareBy<PdfBookmark> { it.pageIndex }.thenBy { it.createdAt })
        }
    }

    @Synchronized
    fun remapBookmarksOnPageInserted(docId: String, insertedAtIndex: Int): PdfDocument? {
        ensureDirectoriesLocked()
        return updateBookmarksLocked(docId) { current ->
            current.map { bm ->
                if (bm.pageIndex >= insertedAtIndex) {
                    bm.copy(pageIndex = bm.pageIndex + 1)
                } else {
                    bm
                }
            }.sortedWith(compareBy<PdfBookmark> { it.pageIndex }.thenBy { it.createdAt })
        }
    }

    @Synchronized
    fun remapBookmarksOnPagesDuplicated(docId: String, duplicatedIndices: Set<Int>): PdfDocument? {
        ensureDirectoriesLocked()
        if (duplicatedIndices.isEmpty()) return getDocument(docId)
        return updateBookmarksLocked(docId) { current ->
            current.map { bm ->
                // Each duplicated page inserts a copy immediately after itself, so pages strictly after it shift right.
                val shift = duplicatedIndices.count { it < bm.pageIndex }
                bm.copy(pageIndex = bm.pageIndex + shift)
            }.sortedWith(compareBy<PdfBookmark> { it.pageIndex }.thenBy { it.createdAt })
        }
    }

    private fun updateBookmarksLocked(
        docId: String,
        transform: (List<PdfBookmark>) -> List<PdfBookmark>,
    ): PdfDocument? {
        return synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            val existing = cache[docId] ?: return@synchronized null
            val nextBookmarks = transform(existing.bookmarks)
            val updated = if (nextBookmarks != existing.bookmarks) {
                existing.copy(bookmarks = nextBookmarks)
            } else {
                existing
            }
            cache[docId] = updated
            persistCacheLocked(cache)
            updated
        }
    }

    internal fun inferSourceLabelFromUri(uri: Uri): String? {
        val auth = uri.authority?.lowercase().orEmpty()
        return when {
            auth.contains("google") && auth.contains("docs") -> "Google Drive"
            auth.contains("onedrive") || auth.contains("skydrive") -> "OneDrive"
            auth.contains("dropbox") -> "Dropbox"
            auth.contains("externalstorage") || auth.contains("downloads") -> "Files"
            auth.contains("media") -> "Device storage"
            auth.isNotBlank() -> "External file"
            else -> null
        }
    }

    private fun addDocument(
        id: String,
        name: String,
        file: File,
        pageCount: Int,
        folderName: String? = null,
        categoryTag: String = "PDFs",
        isEncrypted: Boolean = false,
        sourceUri: String? = null,
        sourceWritable: Boolean = false,
        sourceDisplayLabel: String? = null,
        sourceContentSha256: String? = null,
        thumbnailPath: String? = null,
    ): PdfDocument {
        val now = System.currentTimeMillis()
        val doc = PdfDocument(
            id = id,
            name = name,
            filePath = file.absolutePath,
            sizeBytes = file.length(),
            pageCount = pageCount,
            addedAt = now,
            modifiedAt = now,
            thumbnailPath = thumbnailPath,
            folderName = folderName,
            categoryTag = categoryTag,
            isEncrypted = isEncrypted,
            sourceUri = sourceUri,
            sourceWritable = sourceWritable,
            sourceDisplayLabel = sourceDisplayLabel,
            sourceContentSha256 = sourceContentSha256,
        )
        synchronized(metadataLock) {
            ensureDirectoriesLocked()
            val cache = ensureCacheLoadedLocked()
            val previous = cache[id]
            cache[id] = doc
            if (!persistCacheLocked(cache)) {
                if (previous != null) {
                    cache[id] = previous
                } else {
                    cache.remove(id)
                }
            }
        }
        return doc
    }

    // ---------------------------------------------------------------------------------------------
    // Resilient Metadata Storage with Atomic Replace and Backup
    // ---------------------------------------------------------------------------------------------

    private data class MetadataLoadResult(
        val docs: List<PdfDocument>,
        val legacyTrashedDocs: List<PdfDocument> = emptyList(),
    )

    private fun readMetadataWithLegacyTrash(): MetadataLoadResult {
        val fileToRead = when {
            metadataFile.exists() && metadataFile.length() > 0L -> metadataFile
            metadataBackupFile.exists() && metadataBackupFile.length() > 0L -> metadataBackupFile
            else -> return MetadataLoadResult(emptyList())
        }
        metadataReadCount += 1
        return runCatching {
            parseMetadataJson(fileToRead.readText())
        }.getOrElse {
            if (fileToRead === metadataFile && metadataBackupFile.exists()) {
                runCatching { parseMetadataJson(metadataBackupFile.readText()) }.getOrDefault(MetadataLoadResult(emptyList()))
            } else {
                MetadataLoadResult(emptyList())
            }
        }
    }

    private fun parseMetadataJson(rawJson: String): MetadataLoadResult {
        val array = JSONArray(rawJson)
        val active = ArrayList<PdfDocument>(array.length())
        val legacyTrashed = ArrayList<PdfDocument>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val parsedTrashedAt = obj.optLong("trashedAt", 0L).takeIf { it > 0L }
                ?: if (obj.optBoolean("isTrashed", false)) System.currentTimeMillis() else null
            val doc = PdfDocument(
                id = obj.optString("id"),
                name = SafeFilePaths.sanitizeDocumentName(obj.optString("name")),
                filePath = obj.optString("filePath"),
                sizeBytes = obj.optLong("sizeBytes"),
                pageCount = obj.optInt("pageCount", 1),
                addedAt = obj.optLong("addedAt"),
                modifiedAt = obj.optLong("modifiedAt"),
                lastOpenedAt = obj.optLong("lastOpenedAt", 0L).takeIf { it > 0L },
                isFavorite = obj.optBoolean("isFavorite"),
                isSigned = obj.optBoolean("isSigned"),
                thumbnailPath = obj.optString("thumbnailPath").takeIf { it.isNotBlank() },
                folderName = obj.optString("folderName").takeIf { it.isNotBlank() },
                categoryTag = obj.optString("categoryTag", "PDFs").ifBlank { "PDFs" },
                isEncrypted = obj.optBoolean("isEncrypted", false),
                sourceUri = obj.optString("sourceUri").takeIf { it.isNotBlank() },
                sourceWritable = obj.optBoolean("sourceWritable", false),
                sourceDisplayLabel = obj.optString("sourceDisplayLabel").takeIf { it.isNotBlank() },
                sourceContentSha256 = obj.optString("sourceContentSha256").takeIf { it.isNotBlank() },
                hasLocalEdits = obj.optBoolean("hasLocalEdits", false),
                lastReadPage = obj.optInt("lastReadPage", 0).coerceAtLeast(0),
                lastReadScrollOffset = obj.optInt("lastReadScrollOffset", 0).coerceAtLeast(0),
                bookmarks = parseBookmarksArray(obj.optJSONArray("bookmarks")),
                trashedAt = parsedTrashedAt,
            )
            active.add(doc)
        }
        return MetadataLoadResult(docs = active, legacyTrashedDocs = legacyTrashed)
    }

    private fun parseBookmarksArray(arr: JSONArray?): List<PdfBookmark> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id").ifBlank { UUID.randomUUID().toString() }
                val pageIndex = item.optInt("pageIndex", -1)
                if (pageIndex < 0) continue
                val title = item.optString("title").ifBlank { "Page ${pageIndex + 1}" }
                val createdAt = item.optLong("createdAt", System.currentTimeMillis())
                add(PdfBookmark(id = id, pageIndex = pageIndex, title = title, createdAt = createdAt))
            }
        }.sortedWith(compareBy<PdfBookmark> { it.pageIndex }.thenBy { it.createdAt })
    }

    private fun writeMetadata(docs: List<PdfDocument>): Boolean {
        startupRawMetadata = null
        startupLegacyTrashedDocs = emptyList()
        startupMetadataStamp = null
        val array = JSONArray()
        docs.forEach { doc ->
            array.put(
                JSONObject().apply {
                    put("id", doc.id)
                    put("name", doc.name)
                    put("filePath", doc.filePath)
                    put("sizeBytes", doc.sizeBytes)
                    put("pageCount", doc.pageCount)
                    put("addedAt", doc.addedAt)
                    put("modifiedAt", doc.modifiedAt)
                    put("lastOpenedAt", doc.lastOpenedAt ?: 0L)
                    put("isFavorite", doc.isFavorite)
                    put("isSigned", doc.isSigned)
                    put("thumbnailPath", doc.thumbnailPath ?: "")
                    put("folderName", doc.folderName ?: "")
                    put("categoryTag", doc.categoryTag)
                    put("isEncrypted", doc.isEncrypted)
                    put("sourceUri", doc.sourceUri ?: "")
                    put("sourceWritable", doc.sourceWritable)
                    put("sourceDisplayLabel", doc.sourceDisplayLabel ?: "")
                    put("sourceContentSha256", doc.sourceContentSha256 ?: "")
                    put("hasLocalEdits", doc.hasLocalEdits)
                    put("lastReadPage", doc.lastReadPage)
                    put("lastReadScrollOffset", doc.lastReadScrollOffset)
                    if (doc.trashedAt != null) {
                        put("trashedAt", doc.trashedAt)
                    }
                    put(
                        "bookmarks",
                        JSONArray().apply {
                            doc.bookmarks.forEach { bm ->
                                put(
                                    JSONObject().apply {
                                        put("id", bm.id)
                                        put("pageIndex", bm.pageIndex)
                                        put("title", bm.title)
                                        put("createdAt", bm.createdAt)
                                    },
                                )
                            }
                        },
                    )
                },
            )
        }
        val tempMeta = File(context.filesDir, ".documents.json.tmp.${UUID.randomUUID()}")
        return withActiveTempFiles(tempMeta) {
            val result = runCatching {
                tempMeta.writeText(array.toString())
                if (metadataFile.exists() && metadataFile.length() > 0L) {
                    runCatching { metadataFile.copyTo(metadataBackupFile, overwrite = true) }
                }
                replaceFileAtomically(tempMeta, metadataFile, AtomicMoveFallback.ANY_EXCEPTION)
            }
            if (tempMeta.exists()) tempMeta.delete()
            result.onFailure { error ->
                android.util.Log.e("DocumentStore", "Failed to write documents.json", error)
            }
            if (result.isSuccess) {
                loadedMetadataGeneration = metadataGeneration.incrementAndGet()
            }
            result.isSuccess
        }
    }

    internal fun documentsDirectory(): File {
        ensureDirectories()
        return rootDir
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
        }.getOrNull()
    }

    private fun inferSourceFolderFromUri(uri: Uri): String {
        // 1. Check RELATIVE_PATH or DATA column via ContentResolver if exposed by provider
        val queriedFolder = runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val relIdx = cursor.getColumnIndex("relative_path")
                    val relPath = if (relIdx >= 0) cursor.getString(relIdx) else null
                    val dataIdx = cursor.getColumnIndex("_data")
                    val dataPath = if (dataIdx >= 0) cursor.getString(dataIdx) else null
                    val candidate = relPath?.trim('/') ?: dataPath?.substringBeforeLast('/', "")?.trim('/')
                    extractFolderDisplayName(candidate)
                } else {
                    null
                }
            }
        }.getOrNull()
        if (!queriedFolder.isNullOrBlank()) return queriedFolder

        // 2. Check DocumentsContract documentId (e.g. "primary:Download/file.pdf" or "primary:WhatsApp/Media/WhatsApp Documents/doc.pdf")
        val docId = runCatching {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                DocumentsContract.getDocumentId(uri)
            } else {
                uri.lastPathSegment
            }
        }.getOrNull() ?: uri.path

        if (!docId.isNullOrBlank()) {
            val decoded = Uri.decode(docId)
            val afterColon = if (decoded.contains(':')) decoded.substringAfter(':') else decoded
            val parentPath = afterColon.substringBeforeLast('/', "")
            val extracted = extractFolderDisplayName(parentPath)
            if (!extracted.isNullOrBlank()) return extracted
            if (decoded.startsWith("home:", ignoreCase = true)) return "Documents"
            if (decoded.startsWith("raw:", ignoreCase = true)) {
                val rawParent = afterColon.substringBeforeLast('/', "")
                val rawFolder = extractFolderDisplayName(rawParent)
                if (!rawFolder.isNullOrBlank()) return rawFolder
            }
        }

        // 3. Inspect URI authority
        val auth = uri.authority?.lowercase().orEmpty()
        return when {
            auth.contains("downloads") -> "Downloads"
            auth.contains("whatsapp") -> "WhatsApp Documents"
            auth.contains("telegram") -> "Telegram"
            auth.contains("docs.storage") || auth.contains("google.android.apps.docs") -> "Google Drive"
            auth.contains("externalstorage") -> "Internal storage"
            else -> "Downloads"
        }
    }

    private fun extractFolderDisplayName(rawParentPath: String?): String? {
        if (rawParentPath.isNullOrBlank()) return null
        val segments = rawParentPath.split('/')
            .map { it.trim() }
            .filter {
                it.isNotEmpty() &&
                    !it.equals("storage", ignoreCase = true) &&
                    !it.equals("emulated", ignoreCase = true) &&
                    !it.equals("0", ignoreCase = true) &&
                    !it.equals("document", ignoreCase = true)
            }
        val leaf = segments.lastOrNull() ?: return null
        return when {
            leaf.equals("Download", ignoreCase = true) || leaf.equals("Downloads", ignoreCase = true) -> "Downloads"
            leaf.equals("WhatsApp Documents", ignoreCase = true) -> "WhatsApp Documents"
            leaf.all { it.isDigit() } -> null
            else -> leaf
        }
    }

    private fun sanitizeFileName(name: String): String {
        val base = SafeFilePaths.sanitizeFileSegment(
            raw = name.substringBeforeLast('.', name),
            fallback = "Document",
            maxLength = 80,
        )
        return "$base.pdf"
    }

    private fun inspectPdfFile(file: File): PdfInspectionResult {
        PdfBoxRuntime.ensureInitialized(context)
        when (val res = PdfPasswordHelper.inspectPdf(file)) {
            is PdfInspectionResult.Unencrypted -> return res
            PdfInspectionResult.Encrypted -> return res
            PdfInspectionResult.Invalid -> Unit
        }
        runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount > 0) {
                        return PdfInspectionResult.Unencrypted(renderer.pageCount)
                    }
                }
            }
        }
        return PdfInspectionResult.Invalid
    }

    @Volatile
    internal var onReadPageCount: ((File) -> Unit)? = null

    private fun readPageCount(file: File): Int {
        onReadPageCount?.invoke(file)
        return when (val res = inspectPdfFile(file)) {
            is PdfInspectionResult.Unencrypted -> res.pageCount
            PdfInspectionResult.Encrypted, PdfInspectionResult.Invalid -> 0
        }
    }

    fun decodeBitmapFromUri(uri: Uri, maxLongEdge: Int = 2400): Bitmap? = decodeBitmap(uri, maxLongEdge)

    /**
     * Stages a gallery photo in a single [android.content.ContentResolver.openInputStream] pass:
     * validates [uri] with [ImportUriValidator.isAllowedExternalUri], copies the raw encoded bytes
     * (JPEG, PNG, WebP, HEIC) directly to [targetFile] without decoding a full-resolution bitmap,
     * and decodes an upright preview thumbnail bounded to [thumbnailMaxLongEdge] pixels.
     */
    fun stageGalleryImageUri(
        uri: Uri,
        targetFile: File,
        thumbnailMaxLongEdge: Int = 480,
    ): Bitmap? {
        if (!ImportUriValidator.isAllowedExternalUri(context, uri)) return null
        return runCatching {
            targetFile.parentFile?.mkdirs()
            val copiedBytes = context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output)
                }
            } ?: 0L
            if (copiedBytes <= 0L || !targetFile.exists() || targetFile.length() <= 0L) {
                runCatching { targetFile.delete() }
                return null
            }
            val thumb = decodeUprightBitmapFromFile(targetFile, maxLongEdge = thumbnailMaxLongEdge)
            if (thumb == null) {
                runCatching { targetFile.delete() }
            }
            thumb
        }.getOrElse {
            runCatching { targetFile.delete() }
            null
        }
    }

    private fun decodeUprightBitmapFromFile(file: File, maxLongEdge: Int): Bitmap? {
        val bounded = BoundedBitmapDecoder.decodeFile(
            file = file,
            maxLongEdge = maxLongEdge,
            enforceRawBounds = false,
        ) ?: return null
        val orientation = BoundedBitmapDecoder.readExifOrientation(file)
        return BoundedBitmapDecoder.applyExifOrientation(bounded, orientation)
    }

    internal fun calculateInSampleSize(rawWidth: Int, rawHeight: Int, maxLongEdge: Int): Int =
        BoundedBitmapDecoder.calculateInSampleSize(rawWidth, rawHeight, maxLongEdge)

    private fun decodeBitmap(uri: Uri, maxLongEdge: Int = 2400): Bitmap? {
        if (!ImportUriValidator.isAllowedExternalUri(context, uri)) return null
        return runCatching {
            val bounded = BoundedBitmapDecoder.decodeStream(
                openStream = { context.contentResolver.openInputStream(uri) },
                maxLongEdge = maxLongEdge,
                enforceRawBounds = false,
            ) ?: return null
            val orientation = context.contentResolver.openInputStream(uri)?.use { stream ->
                BoundedBitmapDecoder.readExifOrientation(stream)
            } ?: ExifInterface.ORIENTATION_NORMAL
            BoundedBitmapDecoder.applyExifOrientation(bounded, orientation)
        }.getOrNull()
    }
}

private const val CCITT_STRIP_ROWS = 64
private const val DEFAULT_BILEVEL_THRESHOLD = 128
private const val MIN_BILEVEL_THRESHOLD = 40
private const val MAX_BILEVEL_THRESHOLD = 210
private const val SCAN_OCR_TIMEOUT_SECONDS = 20L
private const val THUMBNAIL_COMPRESS_QUALITY = 82
private val THUMBNAIL_EXTENSIONS = listOf("png", "jpg", "webp")
private const val SEARCH_SYNC_NOTIFY_BATCH_DOCS = 8
private const val SEARCH_SYNC_NOTIFY_INTERVAL_MS = 500L

/** A single OCR text line in source bitmap pixel coordinates. */
internal data class ScannedOcrLine(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

internal fun interface ScanOcr : Closeable {
    fun recognize(bitmap: Bitmap): List<ScannedOcrLine>

    override fun close() = Unit
}

/**
 * On-device ML Kit recognizer used to add a searchable text layer to scans.
 *
 * Any initialization or recognition failure degrades gracefully to an image-only scan, which
 * keeps export working on hosts without bundled ML Kit native libraries (e.g. Robolectric/JVM).
 */
private class ScannedPageOcr : ScanOcr {
    private val recognizer: TextRecognizer? = runCatching {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }.getOrNull()

    override fun recognize(bitmap: Bitmap): List<ScannedOcrLine> {
        val client = recognizer ?: return emptyList()
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return emptyList()
        return runCatching {
            val image = InputImage.fromBitmap(bitmap, 0)
            val result = Tasks.await(client.process(image), SCAN_OCR_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            result.textBlocks.flatMap { block ->
                block.lines.mapNotNull { line ->
                    val box = line.boundingBox
                    val cleaned = line.text.trim()
                    if (box == null || cleaned.isEmpty() || box.width() <= 0 || box.height() <= 0) {
                        null
                    } else {
                        ScannedOcrLine(
                            text = cleaned,
                            left = box.left.toFloat(),
                            top = box.top.toFloat(),
                            right = box.right.toFloat(),
                            bottom = box.bottom.toFloat(),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    override fun close() {
        runCatching { recognizer?.close() }
    }
}
