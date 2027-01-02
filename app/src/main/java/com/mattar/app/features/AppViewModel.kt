package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.util.LruCache
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.mattar.app.R
import com.mattar.app.data.BoundedBitmapDecoder
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.ImportUriValidator
import com.mattar.app.data.PdfImportResult
import com.mattar.app.data.PendingSharedImageBatch
import com.mattar.app.data.SafeFilePaths
import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.SharedImageImportStaging
import com.mattar.app.data.SharedPdfPreview
import com.mattar.app.data.SignatureStore
import com.mattar.app.data.runSuspendCatching
import com.mattar.app.document.notifications.PdfNotificationHelper
import com.mattar.app.document.session.CommandUndoRedoJournal
import com.mattar.app.document.session.IncrementalPdfEditCommand
import com.mattar.app.document.session.SnapshotEditCommand
import com.mattar.app.document.session.linkOrCopyPdfSnapshot
import com.mattar.app.document.session.movePdfRevision
import com.mattar.app.features.create.scanner.ScanDraftRepository
import com.mattar.app.features.create.scanner.ScanDraftSummary
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.DocumentMetadata
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfLinkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfOutlineItem
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfStrikeoutAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.PdfUnderlineAnnotation
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.SavedSignature
import com.mattar.app.model.ShapeType
import com.mattar.app.model.SignTool
import com.mattar.app.model.TextAlignment
import com.mattar.app.model.UiText
import com.mattar.app.model.WatermarkConfig
import com.mattar.app.model.pageLabelText
import com.mattar.app.model.resolvedBold
import com.mattar.app.model.resolvedItalic
import com.mattar.app.pdf.AddTextRequest
import com.mattar.app.pdf.BatesNumberingConfig
import com.mattar.app.pdf.DigitalCertConfig
import com.mattar.app.pdf.EditorMetadataLoader
import com.mattar.app.pdf.EditorMetadataSnapshot
import com.mattar.app.pdf.EditorRefreshDomain
import com.mattar.app.pdf.InlineStyleOp
import com.mattar.app.pdf.PdfBoxContentEngine
import com.mattar.app.pdf.PdfDecryptResult
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfPasswordHelper
import com.mattar.app.pdf.PreparedPrintDocument
import com.mattar.app.pdf.splicePageItems
import com.mattar.app.pipelines.CompressionConfig
import com.mattar.app.pipelines.CompressionPipeline
import com.mattar.app.pipelines.CompressionResult
import com.mattar.app.pipelines.ExportImageFormat
import com.mattar.app.pipelines.FormatConverter
import com.mattar.app.pipelines.ImagePdfOrientation
import com.mattar.app.pipelines.ImagePdfQuality
import com.mattar.app.pipelines.OcrDocumentResult
import com.mattar.app.pipelines.OcrPipeline
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

sealed interface CompressionOutcome {
    data class Compressed(
        val document: PdfDocument,
        val result: CompressionResult,
    ) : CompressionOutcome

    data class AlreadyOptimized(
        val message: String,
    ) : CompressionOutcome

    data object Cancelled : CompressionOutcome

    data class Failed(
        val message: String,
    ) : CompressionOutcome
}

class AppViewModel internal constructor(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
    bootstrapDispatcher: CoroutineDispatcher,
) : AndroidViewModel(application) {
    constructor(
        application: Application,
        savedStateHandle: SavedStateHandle,
    ) : this(application, savedStateHandle, Dispatchers.IO)

    constructor(application: Application) : this(application, SavedStateHandle(), Dispatchers.IO)

    internal constructor(
        application: Application,
        bootstrapDispatcher: CoroutineDispatcher,
    ) : this(application, SavedStateHandle(), bootstrapDispatcher)

    private val app = application
    val prefsStore = com.mattar.app.data.UserPreferencesStore(application, deferInitialization = true)

    @Volatile
    internal var rustBackendOverride: com.mattar.app.pdf.scene.RustPdfEditingBackend? = null

    @Volatile
    internal var disableRustBackendForTest: Boolean = false
    private val rustBackendDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.mattar.app.pdf.scene.RustPdfEditingBackend.tryCreate()
    }
    val rustBackend: com.mattar.app.pdf.scene.RustPdfEditingBackend?
        get() = if (disableRustBackendForTest) null else (rustBackendOverride ?: rustBackendDelegate.value)
    val store = DocumentStore.createWithLazyBackend(application) { rustBackend }
    val sigStore = SignatureStore(application)
    private val engine: PdfBoxContentEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PdfBoxContentEngine(application)
    }
    val pdfOps: PdfDocumentOperations by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PdfDocumentOperations(application, rustBackend)
    }
    private val defaultMetadataLoader: EditorMetadataLoader by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        EditorMetadataLoader(engine, pdfOps)
    }

    @Volatile
    private var metadataLoaderOverride: EditorMetadataLoader? = null
    internal var metadataLoader: EditorMetadataLoader
        get() = metadataLoaderOverride ?: defaultMetadataLoader
        set(value) {
            metadataLoaderOverride = value
        }
    val compressionPipeline: CompressionPipeline by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CompressionPipeline(application)
    }
    val formatConverter: FormatConverter by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        FormatConverter(application, rustBackend)
    }
    val ocrPipeline: OcrPipeline by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OcrPipeline(application, rustBackend)
    }

    private val _documents = MutableStateFlow<List<PdfDocument>>(emptyList())
    val documents: StateFlow<List<PdfDocument>> = _documents.asStateFlow()
    val trashedDocuments: StateFlow<List<PdfDocument>> = store.trashedDocumentsFlow
    val customFolders: StateFlow<List<String>> = prefsStore.folders

    private val _thumbnailPaths = MutableStateFlow<Map<String, String>>(emptyMap())
    val thumbnailPaths: StateFlow<Map<String, String>> = _thumbnailPaths.asStateFlow()

    val userProfile = prefsStore.profile
    val recentTools = prefsStore.recentTools

    private val scanExportLock = Any()
    private val importMutex = Mutex()
    private var activeScanExportJob: Job? = null

    private val inFlightThumbnails = ConcurrentHashMap.newKeySet<String>()
    private val thumbnailQueue = Channel<PdfDocument>(Channel.UNLIMITED)
    internal val pendingThumbnailPaths = ConcurrentHashMap<String, String>()
    private val thumbnailFlushLock = Any()
    internal var thumbnailFlushJob: kotlinx.coroutines.Job? = null
    internal var thumbnailIdleFlushDelayMs: Long = THUMBNAIL_IDLE_FLUSH_DELAY_MS
    internal var thumbnailDrainFlushDelayMs: Long = THUMBNAIL_DRAIN_FLUSH_DELAY_MS
    internal var thumbnailRendererOverride: ((PdfDocument) -> File?)? = null

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private fun defaultBusyStatus(): String = app.getString(R.string.vm_busy_processing_pdf)

    private val _busyStatus = MutableStateFlow(defaultBusyStatus())
    val busyStatus: StateFlow<String> = _busyStatus.asStateFlow()

    private data class BusyEntry(
        val id: Long,
        var status: String,
        val showGlobalOverlay: Boolean = true,
    )

    private val busyLock = Any()
    private val busySeq = AtomicLong(0L)
    private val activeBusyEntries = ArrayList<BusyEntry>()

    private fun syncBusyLocked() {
        val globalEntries = activeBusyEntries.filter { it.showGlobalOverlay }
        _busy.value = globalEntries.isNotEmpty()
        _busyStatus.value = globalEntries.lastOrNull()?.status ?: defaultBusyStatus()
    }

    private fun pushBusyEntry(
        status: String,
        showGlobalOverlay: Boolean = true,
    ): BusyEntry {
        val entry = BusyEntry(busySeq.incrementAndGet(), status, showGlobalOverlay)
        synchronized(busyLock) {
            activeBusyEntries.add(entry)
            syncBusyLocked()
        }
        return entry
    }

    private fun updateBusyEntry(entry: BusyEntry, newStatus: String) {
        synchronized(busyLock) {
            if (activeBusyEntries.any { it.id == entry.id }) {
                entry.status = newStatus
                syncBusyLocked()
            }
        }
    }

    private fun popBusyEntry(entry: BusyEntry) {
        synchronized(busyLock) {
            activeBusyEntries.removeAll { it.id == entry.id }
            syncBusyLocked()
        }
    }

    internal suspend fun <T> withBusy(
        status: String = defaultBusyStatus(),
        showGlobalOverlay: Boolean = true,
        block: suspend ((String) -> Unit) -> T,
    ): T {
        val entry = pushBusyEntry(status, showGlobalOverlay = showGlobalOverlay)
        return try {
            block { nextStatus -> updateBusyEntry(entry, nextStatus) }
        } finally {
            popBusyEntry(entry)
        }
    }

    private inline fun <T> withBusyBlocking(
        status: String = defaultBusyStatus(),
        block: ((String) -> Unit) -> T,
    ): T {
        val entry = pushBusyEntry(status)
        return try {
            block { nextStatus -> updateBusyEntry(entry, nextStatus) }
        } finally {
            popBusyEntry(entry)
        }
    }

    private val _libraryLoaded = MutableStateFlow(false)
    val libraryLoaded: StateFlow<Boolean> = _libraryLoaded.asStateFlow()

    private val _editor = MutableStateFlow(EditorUiState())
    val editor: StateFlow<EditorUiState> = _editor.asStateFlow()

    private val _passwordPrompt = MutableStateFlow<PendingPasswordPrompt?>(null)
    val passwordPrompt: StateFlow<PendingPasswordPrompt?> = _passwordPrompt.asStateFlow()

    // Session-only in-memory password & encryption policy caches (never persisted or logged)
    private val sessionPasswords = ConcurrentHashMap<String, String>()
    private val sessionEncryptionPolicies = ConcurrentHashMap<String, EncryptionConfig>()
    private var pendingPasswordDocs: List<PdfDocument> = emptyList()
    private var pendingPasswordActionLabel: String = ""
    private var pendingPasswordContinuation: (() -> Unit)? = null
    private var pendingPasswordCancellation: (() -> Unit)? = null
    private var pendingPasswordOwnerJob: Job? = null

    private val activeToolOpsLock = Any()
    private val activeToolOpsByDocId = HashMap<String, Job>()

    private var editorSessionFactoryOverridden = false
    internal var editorSessionFactory: (File) -> PdfDocumentSession = { file ->
        PdfDocumentSession(app, file)
    }
        set(value) {
            editorSessionFactoryOverridden = true
            field = value
        }
    internal var editorSessionWithPreloadFactory: ((File, Set<Int>?) -> PdfDocumentSession)? = null

    private fun createEditorSession(file: File, preloadPages: Set<Int>? = null): PdfDocumentSession {
        editorSessionWithPreloadFactory?.let { return it(file, preloadPages) }
        return if (editorSessionFactoryOverridden) {
            editorSessionFactory(file)
        } else {
            PdfDocumentSession(app, file, preloadPages = preloadPages, textBackend = rustBackend)
        }
    }

    private fun computePreloadWindow(targetPage: Int, estimatedPageCount: Int): Set<Int> {
        return if (estimatedPageCount > 0) {
            PdfDocumentSession.defaultPreloadWindow(targetPage = targetPage, pageCount = estimatedPageCount)
        } else {
            val clamped = targetPage.coerceAtLeast(0)
            if (clamped <= 0) setOf(0, 1, 2) else setOf(clamped - 1, clamped, clamped + 1)
        }
    }

    private val _snackbarEvents = MutableSharedFlow<AppSnackbarEvent>(extraBufferCapacity = 8)
    val snackbarEvents = _snackbarEvents.asSharedFlow()

    private val _openDocumentEvents = Channel<PdfDocument>(Channel.BUFFERED)
    val openDocumentEvents: Flow<PdfDocument> = _openDocumentEvents.receiveAsFlow()

    private val _systemSaveEvents = Channel<PendingSystemSaveRequest>(Channel.BUFFERED)
    val systemSaveEvents: Flow<PendingSystemSaveRequest> = _systemSaveEvents.receiveAsFlow()

    private val systemSaveLock = Any()
    private val _activeSystemSave = MutableStateFlow(restoreActiveSystemSaveFromHandle())
    val activeSystemSave: StateFlow<ActiveSystemSaveState?> = _activeSystemSave.asStateFlow()

    private data class PendingScanExportAction(
        val source: com.mattar.app.data.ScannedPageSource,
        val title: String,
        val exportOptions: ScanExportOptions,
        val onProgress: (com.mattar.app.data.ScanExportProgress) -> Unit,
        val onFailureMessage: ((String) -> Unit)? = null,
        val onFinished: (Boolean) -> Unit,
    )

    private var pendingScanExportAction: PendingScanExportAction? = null

    private fun restoreActiveSystemSaveFromHandle(): ActiveSystemSaveState? {
        val docIds = savedStateHandle.get<ArrayList<String>>(KEY_ACTIVE_SYSTEM_SAVE_DOC_IDS)
            ?.filter { it.isNotBlank() }
            ?: return null
        if (docIds.isEmpty()) return null
        val suggested = savedStateHandle.get<String>(KEY_ACTIVE_SYSTEM_SAVE_SUGGESTED_NAME)
        val openDocId = savedStateHandle.get<String>(KEY_ACTIVE_SYSTEM_SAVE_OPEN_DOC_ID)?.takeIf { it.isNotBlank() }
        val modeName = savedStateHandle.get<String>(KEY_ACTIVE_SYSTEM_SAVE_MODE)?.takeIf { it.isNotBlank() }
        val mode = modeName?.let { runCatching { EditorMode.valueOf(it) }.getOrNull() }
        val dispatched = savedStateHandle.get<Boolean>(KEY_ACTIVE_SYSTEM_SAVE_DISPATCHED) ?: false
        return ActiveSystemSaveState(
            docIds = docIds,
            suggestedFileName = suggested,
            openAfterSaveDocId = openDocId,
            modeAfterSave = mode,
            launchDispatched = dispatched,
        )
    }

    private fun persistActiveSystemSaveLocked(state: ActiveSystemSaveState?) {
        if (state == null) {
            savedStateHandle.remove<ArrayList<String>>(KEY_ACTIVE_SYSTEM_SAVE_DOC_IDS)
            savedStateHandle.remove<String>(KEY_ACTIVE_SYSTEM_SAVE_SUGGESTED_NAME)
            savedStateHandle.remove<String>(KEY_ACTIVE_SYSTEM_SAVE_OPEN_DOC_ID)
            savedStateHandle.remove<String>(KEY_ACTIVE_SYSTEM_SAVE_MODE)
            savedStateHandle.remove<Boolean>(KEY_ACTIVE_SYSTEM_SAVE_DISPATCHED)
        } else {
            savedStateHandle[KEY_ACTIVE_SYSTEM_SAVE_DOC_IDS] = ArrayList(state.docIds)
            savedStateHandle[KEY_ACTIVE_SYSTEM_SAVE_SUGGESTED_NAME] = state.suggestedFileName
            savedStateHandle[KEY_ACTIVE_SYSTEM_SAVE_OPEN_DOC_ID] = state.openAfterSaveDocId
            savedStateHandle[KEY_ACTIVE_SYSTEM_SAVE_MODE] = state.modeAfterSave?.name
            savedStateHandle[KEY_ACTIVE_SYSTEM_SAVE_DISPATCHED] = state.launchDispatched
        }
        _activeSystemSave.value = state
    }

    private fun encodeQueuedSystemSave(state: ActiveSystemSaveState): String {
        val ids = state.docIds.joinToString(",")
        val suggested = android.net.Uri.encode(state.suggestedFileName.orEmpty())
        val openId = state.openAfterSaveDocId.orEmpty()
        val mode = state.modeAfterSave?.name.orEmpty()
        return "$ids|$suggested|$openId|$mode"
    }

    private fun decodeQueuedSystemSave(encoded: String): ActiveSystemSaveState? {
        val parts = encoded.split('|')
        if (parts.size < 4) return null
        val docIds = parts[0].split(',').filter { it.isNotBlank() }
        if (docIds.isEmpty()) return null
        val suggested = android.net.Uri.decode(parts[1]).takeIf { it.isNotBlank() }
        val openId = parts[2].takeIf { it.isNotBlank() }
        val mode = parts[3].takeIf { it.isNotBlank() }?.let { runCatching { EditorMode.valueOf(it) }.getOrNull() }
        return ActiveSystemSaveState(
            docIds = docIds,
            suggestedFileName = suggested,
            openAfterSaveDocId = openId,
            modeAfterSave = mode,
            launchDispatched = false,
        )
    }

    private fun promoteNextSystemSaveLocked() {
        if (_activeSystemSave.value != null) return
        val queue = savedStateHandle.get<ArrayList<String>>(KEY_PENDING_SYSTEM_SAVES)
            ?.toMutableList()
            ?: return
        while (queue.isNotEmpty()) {
            val next = decodeQueuedSystemSave(queue.removeAt(0))
            if (next != null) {
                savedStateHandle[KEY_PENDING_SYSTEM_SAVES] = ArrayList(queue)
                persistActiveSystemSaveLocked(next)
                return
            }
        }
        savedStateHandle.remove<ArrayList<String>>(KEY_PENDING_SYSTEM_SAVES)
    }

    private fun resolveDocumentsByIds(docIds: List<String>): List<PdfDocument> {
        val currentById = _documents.value.associateBy { it.id }
        val missingAny = docIds.any { !currentById.containsKey(it) }
        val byId = if (missingAny) {
            store.listDocuments().associateBy { it.id }
        } else {
            currentById
        }
        return docIds.mapNotNull { byId[it] }
    }

    fun requestSystemSave(
        docs: List<PdfDocument>,
        openAfterSave: PdfDocument? = null,
        modeAfterSave: EditorMode? = null,
    ) {
        val valid = docs.filter { it.file.exists() }
        if (valid.isEmpty()) return
        _systemSaveEvents.trySend(
            PendingSystemSaveRequest(
                documents = valid,
                openAfterSave = openAfterSave,
                modeAfterSave = modeAfterSave,
            ),
        )
        val firstRawName = valid.first().name
        val suggested = if (valid.size == 1) {
            if (firstRawName.endsWith(".pdf", ignoreCase = true)) firstRawName else "$firstRawName.pdf"
        } else {
            null
        }
        val entry = ActiveSystemSaveState(
            docIds = valid.map { it.id },
            suggestedFileName = suggested,
            openAfterSaveDocId = openAfterSave?.id,
            modeAfterSave = modeAfterSave,
            launchDispatched = false,
        )
        synchronized(systemSaveLock) {
            if (_activeSystemSave.value == null) {
                persistActiveSystemSaveLocked(entry)
            } else {
                val queue = savedStateHandle.get<ArrayList<String>>(KEY_PENDING_SYSTEM_SAVES)
                    ?.let(::ArrayList)
                    ?: ArrayList()
                queue.add(encodeQueuedSystemSave(entry))
                savedStateHandle[KEY_PENDING_SYSTEM_SAVES] = queue
            }
        }
    }

    fun markActiveSystemSaveDispatched() {
        synchronized(systemSaveLock) {
            val current = _activeSystemSave.value ?: return
            if (!current.launchDispatched) {
                persistActiveSystemSaveLocked(current.copy(launchDispatched = true))
            }
        }
    }

    fun onSystemSaveLaunchFailed(
        defaultMode: EditorMode,
        onOpenDocument: (PdfDocument, EditorMode) -> Unit,
    ) {
        val finished = synchronized(systemSaveLock) {
            val current = _activeSystemSave.value
            persistActiveSystemSaveLocked(null)
            promoteNextSystemSaveLocked()
            current
        } ?: return
        notify(UiText.StringResource(R.string.nav_file_picker_failed))
        val openId = finished.openAfterSaveDocId ?: return
        val mode = finished.modeAfterSave ?: defaultMode
        viewModelScope.launch(Dispatchers.IO) {
            val openDoc = resolveDocumentsByIds(listOf(openId)).firstOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                onOpenDocument(openDoc, mode)
            }
        }
    }

    fun onSystemSavePdfResult(
        targetUri: Uri?,
        defaultMode: EditorMode,
        onOpenDocument: (PdfDocument, EditorMode) -> Unit,
    ) {
        val request = synchronized(systemSaveLock) {
            val current = _activeSystemSave.value
            persistActiveSystemSaveLocked(null)
            promoteNextSystemSaveLocked()
            current
        } ?: return
        val mode = request.modeAfterSave ?: defaultMode
        viewModelScope.launch(Dispatchers.IO) {
            val targetDoc = resolveDocumentsByIds(request.docIds).firstOrNull()
            val openDoc = request.openAfterSaveDocId?.let { id ->
                resolveDocumentsByIds(listOf(id)).firstOrNull()
            }
            if (targetDoc == null || !targetDoc.file.exists()) {
                val missingName = request.suggestedFileName ?: app.getString(R.string.common_files)
                notify(UiText.StringResource(R.string.vm_save_missing_document, missingName))
                if (openDoc != null) {
                    withContext(Dispatchers.Main) { onOpenDocument(openDoc, mode) }
                }
                return@launch
            }
            if (targetUri != null) {
                saveDocumentToUri(targetDoc, targetUri) { linked ->
                    if (openDoc != null) {
                        onOpenDocument(linked ?: openDoc, mode)
                    }
                }
            } else {
                notify(UiText.StringResource(R.string.nav_saved_in_library, targetDoc.name))
                if (openDoc != null) {
                    withContext(Dispatchers.Main) { onOpenDocument(openDoc, mode) }
                }
            }
        }
    }

    fun onSystemSaveTreeResult(
        treeUri: Uri?,
        defaultMode: EditorMode,
        onOpenDocument: (PdfDocument, EditorMode) -> Unit,
    ) {
        val request = synchronized(systemSaveLock) {
            val current = _activeSystemSave.value
            persistActiveSystemSaveLocked(null)
            promoteNextSystemSaveLocked()
            current
        } ?: return
        val mode = request.modeAfterSave ?: defaultMode
        viewModelScope.launch(Dispatchers.IO) {
            val resolvedDocs = resolveDocumentsByIds(request.docIds).filter { it.file.exists() }
            val openDoc = request.openAfterSaveDocId?.let { id ->
                resolveDocumentsByIds(listOf(id)).firstOrNull()
            }
            if (resolvedDocs.isEmpty()) {
                notify(UiText.StringResource(R.string.vm_save_missing_documents))
                if (openDoc != null) {
                    withContext(Dispatchers.Main) { onOpenDocument(openDoc, mode) }
                }
                return@launch
            }
            if (treeUri != null) {
                saveDocumentsToTreeUri(resolvedDocs, treeUri) {
                    if (openDoc != null) {
                        onOpenDocument(openDoc, mode)
                    }
                }
            } else {
                notify(
                    UiText.PluralResource(
                        R.plurals.nav_saved_pdfs_in_library,
                        resolvedDocs.size,
                        resolvedDocs.size,
                    ),
                )
                if (openDoc != null) {
                    withContext(Dispatchers.Main) { onOpenDocument(openDoc, mode) }
                }
            }
        }
    }

    fun stagePendingMergeAction(docs: List<PdfDocument>) {
        pendingScanExportAction = null
        savedStateHandle[KEY_PENDING_NOTIF_ACTION_KIND] = NOTIF_ACTION_MERGE
        savedStateHandle[KEY_PENDING_NOTIF_ACTION_DOC_IDS] = ArrayList(docs.map { it.id })
    }

    fun stagePendingCompressAction(doc: PdfDocument) {
        pendingScanExportAction = null
        savedStateHandle[KEY_PENDING_NOTIF_ACTION_KIND] = NOTIF_ACTION_COMPRESS
        savedStateHandle[KEY_PENDING_NOTIF_ACTION_DOC_IDS] = arrayListOf(doc.id)
    }

    fun stagePendingSplitAction(doc: PdfDocument) {
        pendingScanExportAction = null
        savedStateHandle[KEY_PENDING_NOTIF_ACTION_KIND] = NOTIF_ACTION_SPLIT
        savedStateHandle[KEY_PENDING_NOTIF_ACTION_DOC_IDS] = arrayListOf(doc.id)
    }

    fun stagePendingScanExportAction(
        source: com.mattar.app.data.ScannedPageSource,
        title: String,
        exportOptions: ScanExportOptions = ScanExportOptions(),
        onProgress: (com.mattar.app.data.ScanExportProgress) -> Unit = {},
        onFailureMessage: ((String) -> Unit)? = null,
        onFinished: (Boolean) -> Unit,
    ) {
        pendingScanExportAction = PendingScanExportAction(
            source = source,
            title = title,
            exportOptions = exportOptions,
            onProgress = onProgress,
            onFailureMessage = onFailureMessage,
            onFinished = onFinished,
        )
        savedStateHandle[KEY_PENDING_NOTIF_ACTION_KIND] = NOTIF_ACTION_SCAN
        savedStateHandle.remove<ArrayList<String>>(KEY_PENDING_NOTIF_ACTION_DOC_IDS)
    }

    fun clearPendingNotificationAction() {
        pendingScanExportAction = null
        savedStateHandle.remove<String>(KEY_PENDING_NOTIF_ACTION_KIND)
        savedStateHandle.remove<ArrayList<String>>(KEY_PENDING_NOTIF_ACTION_DOC_IDS)
    }

    fun executeMergeQuickAction(docs: List<PdfDocument>) {
        viewModelScope.launch {
            val merged = mergeNow(docs)
            if (merged == null) {
                notify(UiText.StringResource(R.string.nav_merge_failed))
            }
        }
    }

    fun executeCompressQuickAction(doc: PdfDocument) {
        compressDocumentWithConfig(doc, CompressionConfig(), saveAsCopy = true)
    }

    fun executeSplitQuickAction(doc: PdfDocument) {
        viewModelScope.launch {
            val indices = if (doc.pageCount > 1) (0 until (doc.pageCount + 1) / 2).toList() else listOf(0)
            val res = withContext(Dispatchers.IO) {
                extractPagesToNewDocument(doc, indices, openAfterSave = true)
            }
            if (res != null) {
                notify(UiText.StringResource(R.string.nav_extracted_pages_from, doc.name))
            } else {
                notify(UiText.StringResource(R.string.nav_extract_pages_failed))
            }
        }
    }

    fun executePendingNotificationAction() {
        val kind = savedStateHandle.get<String>(KEY_PENDING_NOTIF_ACTION_KIND) ?: return
        val docIds = savedStateHandle.get<ArrayList<String>>(KEY_PENDING_NOTIF_ACTION_DOC_IDS)?.toList().orEmpty()
        val scanAction = pendingScanExportAction
        clearPendingNotificationAction()
        when (kind) {
            NOTIF_ACTION_MERGE -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val docs = resolveDocumentsByIds(docIds)
                    if (docs.isEmpty()) {
                        notify(UiText.StringResource(R.string.nav_merge_failed))
                    } else {
                        val merged = mergeNow(docs)
                        if (merged == null) {
                            notify(UiText.StringResource(R.string.nav_merge_failed))
                        }
                    }
                }
            }
            NOTIF_ACTION_COMPRESS -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val doc = resolveDocumentsByIds(docIds).firstOrNull()
                    if (doc != null) {
                        withContext(Dispatchers.Main) {
                            compressDocumentWithConfig(doc, CompressionConfig(), saveAsCopy = true)
                        }
                    }
                }
            }
            NOTIF_ACTION_SPLIT -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val doc = resolveDocumentsByIds(docIds).firstOrNull()
                    if (doc == null) {
                        notify(UiText.StringResource(R.string.nav_extract_pages_failed))
                    } else {
                        val indices = if (doc.pageCount > 1) (0 until (doc.pageCount + 1) / 2).toList() else listOf(0)
                        val res = extractPagesToNewDocument(doc, indices, openAfterSave = true)
                        if (res != null) {
                            notify(UiText.StringResource(R.string.nav_extracted_pages_from, doc.name))
                        } else {
                            notify(UiText.StringResource(R.string.nav_extract_pages_failed))
                        }
                    }
                }
            }
            NOTIF_ACTION_SCAN -> {
                if (scanAction == null) {
                    notify(UiText.StringResource(R.string.vm_scan_retry_after_restart))
                } else {
                    createScannedDocument(
                        source = scanAction.source,
                        title = scanAction.title,
                        exportOptions = scanAction.exportOptions,
                        suppressFailureNotification = true,
                        onProgress = scanAction.onProgress,
                        onFailureMessage = scanAction.onFailureMessage,
                    ) { doc ->
                        scanAction.onFinished(doc != null)
                    }
                }
            }
        }
    }

    fun saveDocumentToUri(
        doc: PdfDocument,
        uri: Uri,
        onComplete: ((PdfDocument?) -> Unit)? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val writable = com.mattar.app.MainActivity.takePersistableUriPermissionAndCheckWritable(app, uri)
            val wrote = writeExportedFileToUri(app, uri, doc.file)
            if (!wrote) {
                notify(UiText.StringResource(R.string.vm_save_location_failed, doc.name))
                withContext(Dispatchers.Main) { onComplete?.invoke(null) }
                return@launch
            }
            val label = store.inferSourceLabelFromUri(uri) ?: app.getString(R.string.common_files)
            val linked = store.updateSourceLink(
                docId = doc.id,
                sourceUri = uri.toString(),
                sourceWritable = writable,
                sourceDisplayLabel = label,
                sourceContentSha256 = doc.sourceContentSha256,
            ) ?: doc.copy(
                sourceUri = uri.toString(),
                sourceWritable = writable,
                sourceDisplayLabel = label,
            )
            synchronized(lock) {
                if (_editor.value.doc?.id == linked.id) {
                    _editor.value = _editor.value.copy(doc = linked)
                }
            }
            refresh()
            notify(UiText.StringResource(R.string.vm_saved_to_location, linked.name, label))
            withContext(Dispatchers.Main) { onComplete?.invoke(linked) }
        }
    }

    fun saveDocumentsToTreeUri(
        docs: List<PdfDocument>,
        treeUri: Uri,
        onComplete: ((Int) -> Unit)? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.takePersistableUriPermission(
                    treeUri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val resolver = app.contentResolver
            val parentDocId = android.provider.DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            val label = store.inferSourceLabelFromUri(treeUri) ?: app.getString(R.string.common_files)
            var savedCount = 0
            for (doc in docs) {
                if (!doc.file.exists()) continue
                val fileName = if (doc.name.endsWith(".pdf", ignoreCase = true)) doc.name else "${doc.name}.pdf"
                val createdUri = runCatching {
                    android.provider.DocumentsContract.createDocument(
                        resolver,
                        parentDocUri,
                        "application/pdf",
                        fileName,
                    )
                }.getOrNull() ?: continue
                if (writeExportedFileToUri(app, createdUri, doc.file)) {
                    store.updateSourceLink(
                        docId = doc.id,
                        sourceUri = createdUri.toString(),
                        sourceWritable = true,
                        sourceDisplayLabel = label,
                        sourceContentSha256 = doc.sourceContentSha256,
                    )
                    savedCount++
                }
            }
            refresh()
            notify(
                if (savedCount > 0) {
                    UiText.StringResource(R.string.vm_saved_pdfs_to_folder, savedCount, docs.size, label)
                } else {
                    UiText.StringResource(R.string.vm_save_pdfs_folder_failed)
                },
            )
            withContext(Dispatchers.Main) { onComplete?.invoke(savedCount) }
        }
    }

    private val _pendingExternalShare = MutableStateFlow<PendingExternalShare?>(null)
    val pendingExternalShare: StateFlow<PendingExternalShare?> = _pendingExternalShare.asStateFlow()

    private val _pendingDuplicateImport = MutableStateFlow<PendingDuplicateImport?>(null)
    val pendingDuplicateImport: StateFlow<PendingDuplicateImport?> = _pendingDuplicateImport.asStateFlow()

    private val _pendingCrashRecovery = MutableStateFlow<PendingCrashRecovery?>(null)
    val pendingCrashRecovery: StateFlow<PendingCrashRecovery?> = _pendingCrashRecovery.asStateFlow()

    private var startupRecoveryChecked = false
    private var autoSaveJob: kotlinx.coroutines.Job? = null
    internal var autoSaveDebounceMs: Long = 2000L
    private val isCleared = java.util.concurrent.atomic.AtomicBoolean(false)
    private val inFlightAutoSaveCount = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    private var activeDraftCommitHook: (suspend () -> Boolean)? = null

    fun registerDraftCommitHook(hook: suspend () -> Boolean) {
        activeDraftCommitHook = hook
    }

    fun unregisterDraftCommitHook(hook: suspend () -> Boolean) {
        if (activeDraftCommitHook === hook) {
            activeDraftCommitHook = null
        }
    }

    fun setAutoSaveEnabled(enabled: Boolean) {
        prefsStore.updateProfile { it.copy(autoSaveEnabled = enabled) }
        if (enabled && _editor.value.dirty) {
            scheduleAutoSaveIfEnabled()
        } else if (!enabled) {
            autoSaveJob?.cancel()
            autoSaveJob = null
        }
    }

    private data class QueuedBatchDuplicate(
        val pending: PendingDuplicateImport,
        val onResolved: (PdfDocument?) -> Unit,
    )

    private val duplicateQueueLock = Any()
    private val pendingDuplicateQueue = ArrayDeque<QueuedBatchDuplicate>()
    private var activeBatchDuplicateCallback: ((PdfDocument?) -> Unit)? = null

    private val workSessionId = "session-${UUID.randomUUID()}".also { activeWorkSessions.add(it) }
    private val workDirDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        File(File(app.filesDir, "working"), workSessionId).apply { mkdirs() }
    }
    private val workDir: File by workDirDelegate
    private val snapshotDir: File by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        File(app.filesDir, "snapshots").apply { mkdirs() }
    }
    private val legacyUndoJournal: CommandUndoRedoJournal by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CommandUndoRedoJournal(
            sessionDir = snapshotDir,
            maxSteps = 25,
            maxSnapshotBytes = TOTAL_TAB_SNAPSHOT_BUDGET_BYTES,
        )
    }
    private val undoJournalsByDocId = mutableMapOf<String, CommandUndoRedoJournal>()
    private val openTabSnapshots = LinkedHashMap<String, DocumentTabSnapshot>()
    private val _openTabs = MutableStateFlow<List<DocumentTabSnapshot>>(emptyList())
    val openTabs: StateFlow<List<DocumentTabSnapshot>> = _openTabs.asStateFlow()
    private val redactedDocIds = mutableSetOf<String>()

    private fun snapshotDirForDoc(docId: String): File =
        File(snapshotDir, SafeFilePaths.sanitizeFileSegment(docId, "doc"))

    private fun undoJournalForDoc(docId: String): CommandUndoRedoJournal =
        undoJournalsByDocId.getOrPut(docId) {
            CommandUndoRedoJournal(
                sessionDir = snapshotDirForDoc(docId),
                maxSteps = 25,
                maxSnapshotBytes = PER_TAB_MAX_SNAPSHOT_BYTES,
            )
        }

    private fun activeUndoJournal(): CommandUndoRedoJournal {
        val docId = _editor.value.doc?.id ?: return legacyUndoJournal
        return undoJournalForDoc(docId)
    }

    private fun activeSnapshotDir(): File {
        val docId = _editor.value.doc?.id ?: return snapshotDir
        return snapshotDirForDoc(docId)
    }

    private fun clearDocUndoJournalLocked(docId: String) {
        undoJournalsByDocId.remove(docId)?.clear()
        redactedDocIds.remove(docId)
        val docDir = snapshotDirForDoc(docId)
        runCatching { docDir.deleteRecursively() }
    }

    private fun enforceTotalUndoStorageBudgetLocked(protectedDocId: String?) {
        var totalBytes = undoJournalsByDocId.values.sumOf { it.totalUndoStorageBytes() }
        if (totalBytes <= TOTAL_TAB_SNAPSHOT_BUDGET_BYTES) return
        val candidates = openTabSnapshots.values
            .filter { it.docId != protectedDocId }
            .sortedWith(compareBy<DocumentTabSnapshot> { it.dirty }.thenBy { it.lastAccessedMs })
        for (candidate in candidates) {
            if (totalBytes <= TOTAL_TAB_SNAPSHOT_BUDGET_BYTES) break
            val journal = undoJournalsByDocId[candidate.docId] ?: continue
            val bytes = journal.totalUndoStorageBytes()
            if (bytes > 0L) {
                journal.clear()
                val dir = snapshotDirForDoc(candidate.docId)
                runCatching { dir.deleteRecursively() }
                totalBytes -= bytes
            }
        }
    }

    private fun publishOpenTabsLocked() {
        val list = openTabSnapshots.values.toList()
        _openTabs.value = list
        if (_editor.value.openTabs != list) {
            _editor.value = _editor.value.copy(openTabs = list)
        }
    }

    internal data class TabViewportState(
        val currentPage: Int = 0,
        val scrollOffset: Int = 0,
        val zoom: Float = 1.0f,
        val horizontalScroll: Int = 0,
    )

    internal val tabViewportStates = ConcurrentHashMap<String, TabViewportState>()
    private val saveMutexesByDocId = ConcurrentHashMap<String, Mutex>()

    @Volatile
    internal var onBeforeOffLockPersistHook: (suspend (docId: String) -> Unit)? = null

    private fun saveMutexForDoc(docId: String): Mutex =
        saveMutexesByDocId.computeIfAbsent(docId) { Mutex() }

    private fun cleanupIdleSaveMutex(docId: String, mutex: Mutex) {
        if (!mutex.isLocked) {
            saveMutexesByDocId.remove(docId, mutex)
        }
    }

    private fun syncActiveTabSnapshotLocked(
        overrideDoc: PdfDocument? = null,
        overrideMode: EditorMode? = null,
        touchTimestamp: Boolean = false,
    ) {
        val state = _editor.value
        val doc = overrideDoc ?: state.doc ?: return
        val existing = openTabSnapshots[doc.id]
        val liveViewport = tabViewportStates[doc.id]
        val now = if (touchTimestamp || existing == null) System.currentTimeMillis() else existing.lastAccessedMs
        openTabSnapshots[doc.id] = DocumentTabSnapshot(
            docId = doc.id,
            doc = doc,
            workingFile = state.workingFile,
            workingFileOwned = state.workingFileOwned,
            isEditorHydrated = state.isEditorHydrated,
            currentPage = liveViewport?.currentPage ?: existing?.currentPage ?: state.initialPage,
            scrollOffset = liveViewport?.scrollOffset ?: existing?.scrollOffset ?: state.restoredScrollOffset,
            zoom = liveViewport?.zoom ?: existing?.zoom ?: state.restoredZoom,
            horizontalScroll = liveViewport?.horizontalScroll ?: existing?.horizontalScroll ?: state.restoredHorizontalScroll,
            dirty = state.dirty,
            mode = overrideMode ?: state.mode,
            version = state.version,
            hasAutoSavedInSession = state.hasAutoSavedInSession,
            lastAccessedMs = now,
        )
        publishOpenTabsLocked()
    }

    private fun anyTabHasDirtyOrUndoStateLocked(): Boolean =
        _editor.value.dirty ||
            openTabSnapshots.values.any { it.dirty } ||
            legacyUndoJournal.canUndo ||
            legacyUndoJournal.canRedo ||
            undoJournalsByDocId.values.any { it.canUndo || it.canRedo }

    private val lock = Any()
    internal val lockForTest: Any
        get() = lock
    private val undoRedoMutex = Mutex()
    private val pageTextCache = object : LruCache<CachedPageTextKey, CachedPageText>(SEARCH_CACHE_BYTES) {
        override fun sizeOf(key: CachedPageTextKey, value: CachedPageText): Int = value.weight
    }
    private val pageTextCacheLock = Any()
    private val pageTextCacheEpoch = AtomicLong(0L)
    internal var searchPageTextExtractor: ((work: File?, session: PdfDocumentSession?, pageIndex: Int) -> String)? = null

    @Volatile
    internal var hydrationJob: kotlinx.coroutines.Job? = null
        private set

    @Volatile
    internal var deferredMaintenanceJob: kotlinx.coroutines.Job? = null
        private set

    private val _pendingSharedImages = MutableStateFlow<PendingSharedImageBatch?>(null)
    val pendingSharedImages: StateFlow<PendingSharedImageBatch?> = _pendingSharedImages.asStateFlow()

    private val _pendingScanDraft = MutableStateFlow<ScanDraftSummary?>(null)
    val pendingScanDraft: StateFlow<ScanDraftSummary?> = _pendingScanDraft.asStateFlow()

    private val _scanDraftToResume = MutableStateFlow<ScanDraftSummary?>(null)
    val scanDraftToResume: StateFlow<ScanDraftSummary?> = _scanDraftToResume.asStateFlow()

    init {
        viewModelScope.launch(bootstrapDispatcher) {
            val maintenanceJob = viewModelScope.launch(
                context = Dispatchers.IO,
                start = kotlinx.coroutines.CoroutineStart.LAZY,
            ) {
                runCatching { PdfNotificationHelper.ensureChannel(application) }
                checkCrashRecoveryOnStartup()
                sweepWorkDirIfExists()
                runCatching { SharedImageImportStaging.sweepStaleStagingDirs(application) }
                runCatching { ScanDraftRepository.sweepAbandonedDraftsAndLegacyCache(application) }
                runCatching {
                    _pendingScanDraft.value = ScanDraftRepository.findLatestRecoverableDraft(application.filesDir)
                }
                sigStore.bootstrap()
                val maintenanceChanged = runCatching { store.runDeferredMaintenance() }.getOrDefault(false)
                if (maintenanceChanged) {
                    _documents.value = store.documentsFlow.value
                }
            }
            deferredMaintenanceJob = maintenanceJob
            try {
                prefsStore.initialize()
                val initialSnapshot = store.bootstrapIndex()
                _documents.value = initialSnapshot.documents
                val hasCustomDownloadsFolder = prefsStore.folders.value.any {
                    it.equals("Downloads", ignoreCase = true)
                }
                if (!hasCustomDownloadsFolder) {
                    val welcomeInDownloads = initialSnapshot.documents.firstOrNull {
                        it.name == com.mattar.app.data.WelcomePdfGenerator.FILE_NAME &&
                            it.folderName == "Downloads"
                    }
                    if (welcomeInDownloads != null) {
                        store.setDocumentFolder(welcomeInDownloads.id, null)
                        _documents.value = store.documentsFlow.value
                    }
                }
                if (!prefsStore.welcomeSampleSeeded.value) {
                    if (initialSnapshot.documents.isNotEmpty() || store.trashedDocumentsFlow.value.isNotEmpty()) {
                        prefsStore.markWelcomeSampleSeeded()
                    } else {
                        val seeded = store.ensureSampleDocument()
                        _documents.value = store.documentsFlow.value
                        if (seeded != null) {
                            prefsStore.markWelcomeSampleSeeded()
                        }
                    }
                }
            } finally {
                _libraryLoaded.value = true
                maintenanceJob.start()
            }
        }

        repeat(THUMBNAIL_WORKER_COUNT) {
            viewModelScope.launch(Dispatchers.IO) {
                for (doc in thumbnailQueue) {
                    try {
                        val thumbFile = thumbnailRendererOverride?.invoke(doc) ?: store.renderThumbnailFile(doc)
                        if (thumbFile != null) {
                            val path = thumbFile.absolutePath
                            applyThumbnailPathInMemory(doc.id, path)
                            pendingThumbnailPaths[doc.id] = path
                        }
                    } finally {
                        inFlightThumbnails.remove(doc.id)
                        if (pendingThumbnailPaths.isNotEmpty()) {
                            scheduleThumbnailMetadataFlush()
                        }
                    }
                }
            }
        }
    }

    private fun checkCrashRecoveryOnStartup() {
        synchronized(lock) {
            if (startupRecoveryChecked) return
            startupRecoveryChecked = true
            runCatching {
                val candidateJournals = buildList {
                    add(legacyUndoJournal)
                    snapshotDir.listFiles()
                        ?.filter { it.isDirectory }
                        ?.forEach { dir ->
                            add(
                                CommandUndoRedoJournal(
                                    sessionDir = dir,
                                    maxSteps = 25,
                                    maxSnapshotBytes = PER_TAB_MAX_SNAPSHOT_BYTES,
                                ),
                            )
                        }
                }
                val matchedPair = candidateJournals.firstNotNullOfOrNull { journal ->
                    journal.readRecoveryInfo()?.let { info -> journal to info }
                } ?: return
                val (recoveryJournal, info) = matchedPair
                val workPath = info.workingPdfPath ?: return
                val workFile = File(workPath)
                val parentSessionName = workFile.parentFile?.name
                if (parentSessionName != null && activeWorkSessions.contains(parentSessionName)) return
                if (!workFile.exists() || workFile.length() <= 0L) {
                    val missingDocName = info.documentId?.let { id ->
                        _documents.value.firstOrNull { it.id == id }?.name ?: store.getDocument(id)?.name
                    }
                    recoveryJournal.clear()
                    notify(
                        if (!missingDocName.isNullOrBlank()) {
                            UiText.StringResource(R.string.vm_recovery_missing_temp_named, missingDocName)
                        } else {
                            UiText.StringResource(R.string.vm_recovery_missing_temp_generic)
                        },
                    )
                    return
                }
                val matchedDoc = info.documentId?.let { id ->
                    _documents.value.firstOrNull { it.id == id } ?: store.getDocument(id)
                }
                if (matchedDoc == null) {
                    runCatching { workFile.delete() }
                    recoveryJournal.clear()
                    return
                }
                val count = info.editCount.coerceAtLeast(1)
                val countLabel = UiText.PluralResource(R.plurals.vm_unsaved_edit_count, count, count).asString(app)
                val summary = info.lastEditLabel?.takeIf { it.isNotBlank() }?.let { label ->
                    UiText.StringResource(R.string.vm_unsaved_edit_summary_with_last, countLabel, label).asString(app)
                } ?: countLabel
                _pendingCrashRecovery.value = PendingCrashRecovery(
                    documentId = matchedDoc.id,
                    documentName = matchedDoc.name,
                    workingPdfPath = workFile.absolutePath,
                    editCount = count,
                    summary = summary,
                )
            }
        }
    }

    fun restoreCrashRecovery() {
        val recovery = _pendingCrashRecovery.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val sourceWork = File(recovery.workingPdfPath)
            val doc = recovery.documentId?.let { store.getDocument(it) }
            if (doc == null || !sourceWork.exists() || sourceWork.length() <= 0L) {
                discardCrashRecovery()
                notify(UiText.StringResource(R.string.vm_recovery_file_unavailable))
                return@launch
            }
            synchronized(lock) {
                if (_pendingCrashRecovery.value != recovery) return@launch
                val restoredWork = File(workDir, "${doc.id}_recovered_${UUID.randomUUID()}.pdf")
                val copied = runCatching {
                    sourceWork.copyTo(restoredWork, overwrite = true)
                    restoredWork.exists() && restoredWork.length() > 0L
                }.getOrDefault(false)
                if (!copied) {
                    runCatching { restoredWork.delete() }
                    notify(UiText.StringResource(R.string.vm_recovery_restore_failed))
                    return@launch
                }
                _pendingCrashRecovery.value = null
                closeEditorInternal()
                val oldParent = sourceWork.parentFile
                runCatching { sourceWork.delete() }
                if (oldParent != null && oldParent.name != workSessionId && oldParent.listFiles()?.isEmpty() == true) {
                    runCatching { oldParent.delete() }
                }
                openUnlockedWorkingFileLocked(
                    doc = doc,
                    mode = prefsStore.profile.value.defaultEditorMode,
                    work = restoredWork,
                    markDirty = true,
                )
            }
            _openDocumentEvents.trySend(doc)
            notify(UiText.StringResource(R.string.vm_recovery_restored, doc.name))
        }
    }

    fun discardCrashRecovery() {
        val recovery = _pendingCrashRecovery.value ?: return
        if (!_pendingCrashRecovery.compareAndSet(recovery, null)) return
        viewModelScope.launch(Dispatchers.IO) {
            val staleFile = File(recovery.workingPdfPath)
            val staleParent = staleFile.parentFile
            runCatching { staleFile.delete() }
            if (staleParent != null && staleParent.name != workSessionId && staleParent.listFiles()?.isEmpty() == true) {
                runCatching { staleParent.delete() }
            }
            synchronized(lock) {
                if (legacyUndoJournal.readRecoveryInfo()?.workingPdfPath == recovery.workingPdfPath) {
                    legacyUndoJournal.clear()
                }
                recovery.documentId?.let { docId ->
                    val docJournal = undoJournalForDoc(docId)
                    if (docJournal.readRecoveryInfo()?.workingPdfPath == recovery.workingPdfPath) {
                        clearDocUndoJournalLocked(docId)
                    }
                }
            }
        }
    }

    private fun scheduleAutoSaveIfEnabled() {
        autoSaveJob?.cancel()
        if (!prefsStore.profile.value.autoSaveEnabled) return
        autoSaveJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(autoSaveDebounceMs)
            if (_editor.value.dirty && prefsStore.profile.value.autoSaveEnabled) {
                saveEditorAwait(silent = true)
            }
        }
    }

    fun flushAutoSaveIfDirty(): kotlinx.coroutines.Job? {
        autoSaveJob?.cancel()
        autoSaveJob = null
        if (!prefsStore.profile.value.autoSaveEnabled) return null
        val draftHook = activeDraftCommitHook
        val state = _editor.value
        if (!state.dirty && !state.isAutoSaving && draftHook == null) return null
        inFlightAutoSaveCount.incrementAndGet()
        return appAutoSaveScope.launch(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
            try {
                if (draftHook != null) {
                    runCatching { draftHook() }
                }
                if (_editor.value.dirty && prefsStore.profile.value.autoSaveEnabled) {
                    saveEditorAwait(silent = true)
                } else {
                    val activeDocId = _editor.value.doc?.id
                    if (activeDocId != null) {
                        saveMutexesByDocId[activeDocId]?.withLock {}
                    }
                }
            } finally {
                val remaining = inFlightAutoSaveCount.decrementAndGet()
                if (isCleared.get() && remaining == 0) {
                    sessionPasswords.clear()
                    sessionEncryptionPolicies.clear()
                    if (!_editor.value.dirty) {
                        activeWorkSessions.remove(workSessionId)
                        sweepWorkDir(force = true)
                    }
                }
            }
        }
    }

    private fun sweepWorkDirIfExists() {
        runCatching {
            val protectedPath = _pendingCrashRecovery.value?.workingPdfPath?.let { File(it).parent }
            val workingRoot = File(app.filesDir, "working")
            if (workingRoot.exists()) {
                workingRoot.listFiles()?.forEach { file ->
                    if (!activeWorkSessions.contains(file.name) && file.absolutePath != protectedPath) {
                        runCatching {
                            if (file.isDirectory) file.deleteRecursively() else file.delete()
                        }
                    }
                }
            }
            val legacyWorkingRoot = File(app.cacheDir, "working")
            if (legacyWorkingRoot.exists()) {
                legacyWorkingRoot.listFiles()?.forEach { file ->
                    if (!activeWorkSessions.contains(file.name) && file.absolutePath != protectedPath) {
                        runCatching {
                            if (file.isDirectory) file.deleteRecursively() else file.delete()
                        }
                    }
                }
                if (legacyWorkingRoot.listFiles()?.isEmpty() == true) {
                    runCatching { legacyWorkingRoot.delete() }
                }
            }
            synchronized(lock) {
                if (_pendingCrashRecovery.value == null &&
                    !anyTabHasDirtyOrUndoStateLocked() &&
                    inFlightAutoSaveCount.get() == 0
                ) {
                    val currentSnapshotDir = File(app.filesDir, "snapshots")
                    if (currentSnapshotDir.exists()) {
                        currentSnapshotDir.listFiles()?.forEach { file ->
                            runCatching {
                                if (file.isDirectory) file.deleteRecursively() else file.delete()
                            }
                        }
                    }
                    val legacySnapshotDir = File(app.cacheDir, "snapshots")
                    if (legacySnapshotDir.exists()) {
                        legacySnapshotDir.listFiles()?.forEach { file ->
                            runCatching {
                                if (file.isDirectory) file.deleteRecursively() else file.delete()
                            }
                        }
                        if (legacySnapshotDir.listFiles()?.isEmpty() == true) {
                            runCatching { legacySnapshotDir.delete() }
                        }
                    }
                }
            }
        }
    }

    private fun sweepWorkDir(force: Boolean = false) {
        runCatching {
            File(app.cacheDir, "shared").deleteRecursively()
        }
        if (!workDirDelegate.isInitialized()) return
        if (!force && (_editor.value.dirty || inFlightAutoSaveCount.get() > 0)) return
        runCatching {
            workDir.deleteRecursively()
        }
    }

    private fun resolveEncryptionConfig(doc: PdfDocument): EncryptionConfig? {
        val isProtected = doc.isEncrypted ||
            sessionEncryptionPolicies.containsKey(doc.id) ||
            sessionPasswords.containsKey(doc.id)
        if (!isProtected) return null
        return sessionEncryptionPolicies[doc.id]
            ?: sessionPasswords[doc.id]?.let { EncryptionConfig(userPassword = it) }
    }

    private fun resolveMergedEncryptionConfig(docs: List<PdfDocument>): EncryptionConfig? {
        for (doc in docs) {
            resolveEncryptionConfig(doc)?.let { return it }
        }
        return null
    }

    private fun writeProtectedOutput(
        doc: PdfDocument,
        plainSource: File,
        targetFile: File,
    ): Boolean {
        val encConfig = resolveEncryptionConfig(doc)
        if (doc.isEncrypted && encConfig == null) {
            return false
        }
        return if (encConfig != null) {
            PdfPasswordHelper.encryptFile(
                source = plainSource,
                destination = targetFile,
                config = encConfig,
            ) && targetFile.exists()
        } else {
            runCatching {
                plainSource.copyTo(targetFile, overwrite = true)
                targetFile.exists()
            }.getOrDefault(false)
        }
    }

    fun getCachedPassword(docId: String): String? = sessionPasswords[docId]

    fun isDocumentUnlockedInSession(doc: PdfDocument): Boolean {
        if (sessionPasswords.containsKey(doc.id)) return true
        val editorSnapshot = _editor.value
        if (editorSnapshot.doc?.id == doc.id && editorSnapshot.workingFile?.exists() == true) return true
        return false
    }

    fun requireUnlockedForTool(
        docs: List<PdfDocument>,
        actionLabel: String,
        onCancelled: (() -> Unit)? = null,
        onAllUnlocked: () -> Unit,
    ) {
        requireUnlockedForToolInternal(
            docs = docs,
            actionLabel = actionLabel,
            ownerJob = null,
            onCancelled = onCancelled,
            onAllUnlocked = onAllUnlocked,
        )
    }

    private fun requireUnlockedForToolInternal(
        docs: List<PdfDocument>,
        actionLabel: String,
        ownerJob: Job?,
        onCancelled: (() -> Unit)? = null,
        onAllUnlocked: () -> Unit,
    ) {
        viewModelScope.launch {
            if (ownerJob != null && !ownerJob.isActive) return@launch
            val nextLocked = nextLockedDocument(docs)
            if (ownerJob != null && !ownerJob.isActive) return@launch
            if (nextLocked == null) {
                onAllUnlocked()
            } else {
                val supersededCancellation = pendingPasswordCancellation
                clearToolPasswordPrompt()
                supersededCancellation?.invoke()
                pendingPasswordDocs = docs
                pendingPasswordActionLabel = actionLabel
                pendingPasswordContinuation = onAllUnlocked
                pendingPasswordCancellation = onCancelled
                pendingPasswordOwnerJob = ownerJob
                _passwordPrompt.value = PendingPasswordPrompt(
                    doc = nextLocked,
                    actionLabel = actionLabel,
                )
            }
        }
    }

    private suspend fun nextLockedDocument(docs: List<PdfDocument>): PdfDocument? = withContext(Dispatchers.IO) {
        docs.firstOrNull { doc ->
            !isDocumentUnlockedInSession(doc) &&
                (doc.isEncrypted || PdfPasswordHelper.isPasswordProtected(doc.file))
        }
    }

    fun submitToolPassword(password: String) {
        val prompt = _passwordPrompt.value ?: return
        if (prompt.isVerifying) return
        if (password.isEmpty()) {
            _passwordPrompt.value = prompt.copy(error = app.getString(R.string.vm_enter_document_password))
            return
        }
        val verifying = prompt.copy(isVerifying = true, error = null)
        _passwordPrompt.value = verifying
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { PdfPasswordHelper.verifyPassword(prompt.doc.file, password) }
            if (_passwordPrompt.value !== verifying) return@launch
            when (res) {
                is PdfDecryptResult.Success -> {
                    sessionPasswords[prompt.doc.id] = password
                    sessionEncryptionPolicies[prompt.doc.id] = res.encryptionConfig
                    if (prompt.doc.pageCount <= 0 || !prompt.doc.isEncrypted) {
                        withContext(Dispatchers.IO) {
                            store.updateDocumentSecurityMetadata(
                                id = prompt.doc.id,
                                pageCount = res.pageCount,
                                isEncrypted = true,
                            )
                        }
                        refresh()
                    }
                    val nextLocked = nextLockedDocument(pendingPasswordDocs)
                    if (_passwordPrompt.value !== verifying) return@launch
                    if (nextLocked != null) {
                        _passwordPrompt.value = PendingPasswordPrompt(
                            doc = nextLocked,
                            actionLabel = pendingPasswordActionLabel,
                        )
                    } else {
                        val continuation = pendingPasswordContinuation
                        clearToolPasswordPrompt()
                        continuation?.invoke()
                    }
                }
                PdfDecryptResult.WrongPassword -> {
                    _passwordPrompt.value = prompt.copy(
                        isVerifying = false,
                        error = app.getString(R.string.error_decrypt_incorrect_password),
                    )
                }
                is PdfDecryptResult.Error -> {
                    _passwordPrompt.value = prompt.copy(
                        isVerifying = false,
                        error = PlainLanguageErrorMapper.mapDecryptError(res.message).asString(app),
                    )
                }
            }
        }
    }

    fun dismissToolPasswordPrompt() {
        val onCancelled = pendingPasswordCancellation
        clearToolPasswordPrompt()
        onCancelled?.invoke()
    }

    private fun clearToolPasswordPrompt() {
        _passwordPrompt.value = null
        pendingPasswordDocs = emptyList()
        pendingPasswordActionLabel = ""
        pendingPasswordContinuation = null
        pendingPasswordCancellation = null
        pendingPasswordOwnerJob = null
    }

    fun refresh() {
        val docs = store.listDocuments()
        _documents.value = docs
        reconcileThumbnailPathsWithStore(docs)
    }

    fun refreshIfStoreChanged() {
        if (!store.isMetadataStale()) return
        viewModelScope.launch(Dispatchers.IO) {
            if (store.reloadIfChangedExternally()) {
                val docs = store.documentsFlow.value
                _documents.value = docs
                reconcileThumbnailPathsWithStore(docs)
            }
        }
    }

    private fun reconcileThumbnailPathsWithStore(
        docs: List<PdfDocument>,
    ) {
        if (_thumbnailPaths.value.isEmpty()) return
        val storeThumbById = HashMap<String, String?>(docs.size)
        for (doc in docs) storeThumbById[doc.id] = doc.thumbnailPath
        _thumbnailPaths.update { current ->
            if (current.isEmpty()) return@update current
            var changed = false
            val next = HashMap<String, String>(current.size)
            for ((docId, path) in current) {
                val keep = pendingThumbnailPaths.containsKey(docId) ||
                    (storeThumbById.containsKey(docId) && storeThumbById[docId] == null)
                if (keep) {
                    next[docId] = path
                } else {
                    changed = true
                }
            }
            if (changed) next else current
        }
    }

    fun requestThumbnailIfMissing(doc: PdfDocument) {
        if (!inFlightThumbnails.add(doc.id)) return
        thumbnailQueue.trySend(doc)
    }

    private fun applyThumbnailPathInMemory(docId: String, thumbPath: String) {
        _thumbnailPaths.update { current ->
            if (current[docId] == thumbPath) current else current + (docId to thumbPath)
        }
    }

    internal fun scheduleThumbnailMetadataFlush() {
        val delayMs = if (inFlightThumbnails.isEmpty()) {
            thumbnailDrainFlushDelayMs
        } else {
            thumbnailIdleFlushDelayMs
        }
        synchronized(thumbnailFlushLock) {
            thumbnailFlushJob?.cancel()
            thumbnailFlushJob = viewModelScope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(delayMs)
                flushPendingThumbnailPathsNow()
            }
        }
    }

    internal fun flushPendingThumbnailPathsNow() {
        val batch = HashMap<String, String>()
        val iterator = pendingThumbnailPaths.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            batch[entry.key] = entry.value
            iterator.remove()
        }
        if (batch.isNotEmpty()) {
            store.updateThumbnailPaths(batch)
        }
    }

    fun notify(
        message: UiText,
        actionLabel: UiText? = null,
        postSystemNotificationTitle: UiText? = null,
        onAction: (() -> Unit)? = null,
    ) {
        notify(
            message = message.asString(app),
            actionLabel = actionLabel?.asString(app),
            postSystemNotificationTitle = postSystemNotificationTitle?.asString(app),
            onAction = onAction,
        )
    }

    fun notify(
        message: String,
        actionLabel: String? = null,
        postSystemNotificationTitle: String? = null,
        onAction: (() -> Unit)? = null,
    ) {
        _snackbarEvents.tryEmit(AppSnackbarEvent(message, actionLabel, onAction))
        if (postSystemNotificationTitle != null) {
            PdfNotificationHelper.postTaskCompleted(app, postSystemNotificationTitle, message)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // External intent ingestion
    // ---------------------------------------------------------------------------------------------

    fun handleIncomingExternalUris(
        uris: List<Uri>,
        writableByUri: Map<Uri, Boolean> = emptyMap(),
    ) {
        val distinct = uris
            .filter { uri -> ImportUriValidator.isAllowedExternalUri(app, uri) }
            .distinct()
        when {
            distinct.isEmpty() -> return
            distinct.size == 1 -> {
                val uri = distinct.first()
                importExternalSingleAndOpen(uri, sourceWritable = writableByUri[uri] == true)
            }
            else -> presentExternalMultiShare(distinct, writableByUri)
        }
    }

    private fun upgradeSourceWritabilityIfNeeded(
        doc: PdfDocument,
        uri: Uri,
        sourceWritable: Boolean,
    ): PdfDocument {
        if (!sourceWritable || doc.sourceWritable) return doc
        val upgraded = store.updateSourceLink(
            docId = doc.id,
            sourceUri = doc.sourceUri?.takeIf { it.isNotBlank() } ?: uri.toString(),
            sourceWritable = true,
            sourceDisplayLabel = doc.sourceDisplayLabel,
        ) ?: return doc
        refresh()
        return upgraded
    }

    private fun importExternalSingleAndOpen(
        uri: Uri,
        sourceWritable: Boolean = false,
        bypassDuplicateCheck: Boolean = false,
        preStagedFile: File? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            importMutex.withLock {
                withBusy(app.getString(R.string.vm_busy_importing_pdf)) {
                    val staged = preStagedFile ?: if (!bypassDuplicateCheck) store.stageUriToTempFile(uri) else null
                    var keepStagedForDialog = false
                    try {
                        if (!bypassDuplicateCheck) {
                            val match = if (staged != null) {
                                store.findMatchingExternalDocumentForFile(staged, uri)
                            } else {
                                store.findMatchingExternalDocument(uri)
                            }
                            if (match != null) {
                                if (!match.hasLocalEdits) {
                                    val resolved = upgradeSourceWritabilityIfNeeded(
                                        doc = match.existingDocument,
                                        uri = uri,
                                        sourceWritable = sourceWritable,
                                    )
                                    _openDocumentEvents.trySend(resolved)
                                    return@withBusy
                                } else {
                                    keepStagedForDialog = true
                                    enqueueDuplicateImport(
                                        PendingDuplicateImport(
                                            uri = uri,
                                            sourceWritable = sourceWritable,
                                            existingDocument = match.existingDocument,
                                            stagedFile = staged,
                                        ),
                                        onResolved = null,
                                    )
                                    return@withBusy
                                }
                            }
                        }
                        when (
                            val result = store.importFromUriDetailed(
                                uri = uri,
                                sourceWritable = sourceWritable,
                                preStagedFile = staged,
                                recordSourceIdentity = !bypassDuplicateCheck,
                            )
                        ) {
                            is PdfImportResult.Success -> {
                                refresh()
                                if (result.document.isEncrypted) {
                                    notify(UiText.StringResource(R.string.vm_pdf_password_protected_prompt))
                                }
                                _openDocumentEvents.trySend(result.document)
                            }
                            is PdfImportResult.Failure -> {
                                refresh()
                                notify(result.userMessage())
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("AppViewModel", "Failed to open external PDF URI", e)
                        notify(UiText.StringResource(R.string.vm_open_corrupt_pdf_failed))
                    } finally {
                        if (!keepStagedForDialog && staged != null) {
                            runCatching { staged.delete() }
                        }
                    }
                }
            }
        }
    }

    private fun presentExternalMultiShare(
        uris: List<Uri>,
        writableByUri: Map<Uri, Boolean> = emptyMap(),
    ) {
        val initialItems = uris.map { uri ->
            SharedPdfPreview(
                uri = uri,
                displayName = store.previewDisplayName(uri),
            )
        }
        _pendingExternalShare.value = PendingExternalShare(
            uris = uris,
            items = initialItems,
            isLoadingPreviews = true,
            writableByUri = writableByUri,
        )
        viewModelScope.launch(Dispatchers.IO) {
            val inspected = uris.map { uri -> store.inspectSharedUriPreview(uri) }
            val current = _pendingExternalShare.value
            if (current != null && current.uris == uris) {
                _pendingExternalShare.value = current.copy(
                    items = inspected,
                    isLoadingPreviews = false,
                )
            }
        }
    }

    private fun enqueueDuplicateImport(
        pending: PendingDuplicateImport,
        onResolved: ((PdfDocument?) -> Unit)?,
    ) {
        synchronized(duplicateQueueLock) {
            if (_pendingDuplicateImport.value == null) {
                activeBatchDuplicateCallback = onResolved
                _pendingDuplicateImport.value = pending
            } else {
                pendingDuplicateQueue.addLast(QueuedBatchDuplicate(pending) { doc -> onResolved?.invoke(doc) })
            }
        }
    }

    private fun advanceDuplicateImportQueue() {
        synchronized(duplicateQueueLock) {
            val next = pendingDuplicateQueue.removeFirstOrNull()
            if (next != null) {
                activeBatchDuplicateCallback = next.onResolved
                _pendingDuplicateImport.value = next.pending
            } else {
                activeBatchDuplicateCallback = null
                _pendingDuplicateImport.value = null
            }
        }
    }

    fun dismissPendingDuplicateImport() {
        val pending: PendingDuplicateImport?
        val batchCallback: ((PdfDocument?) -> Unit)?
        synchronized(duplicateQueueLock) {
            pending = _pendingDuplicateImport.value
            batchCallback = activeBatchDuplicateCallback
        }
        advanceDuplicateImportQueue()
        pending?.stagedFile?.let { f -> runCatching { f.delete() } }
        batchCallback?.invoke(null)
    }

    fun confirmOpenExistingDuplicate() {
        val pending: PendingDuplicateImport
        val batchCallback: ((PdfDocument?) -> Unit)?
        synchronized(duplicateQueueLock) {
            pending = _pendingDuplicateImport.value ?: return
            batchCallback = activeBatchDuplicateCallback
        }
        advanceDuplicateImportQueue()
        pending.stagedFile?.let { f -> runCatching { f.delete() } }
        if (batchCallback != null) {
            batchCallback.invoke(pending.existingDocument)
        } else {
            _openDocumentEvents.trySend(pending.existingDocument)
        }
    }

    fun confirmImportFreshDuplicate() {
        val pending: PendingDuplicateImport
        val batchCallback: ((PdfDocument?) -> Unit)?
        synchronized(duplicateQueueLock) {
            pending = _pendingDuplicateImport.value ?: return
            batchCallback = activeBatchDuplicateCallback
        }
        advanceDuplicateImportQueue()
        if (batchCallback != null) {
            viewModelScope.launch(Dispatchers.IO) {
                val doc = withBusy(app.getString(R.string.vm_busy_importing_pdf)) {
                    try {
                        when (
                            val result = store.importFromUriDetailed(
                                uri = pending.uri,
                                sourceWritable = pending.sourceWritable,
                                preStagedFile = pending.stagedFile,
                                recordSourceIdentity = false,
                            )
                        ) {
                            is PdfImportResult.Success -> {
                                refresh()
                                result.document
                            }
                            is PdfImportResult.Failure -> {
                                refresh()
                                notify(result.userMessage())
                                null
                            }
                        }
                    } finally {
                        pending.stagedFile?.let { f -> runCatching { f.delete() } }
                    }
                }
                withContext(Dispatchers.Main) { batchCallback.invoke(doc) }
            }
        } else {
            importExternalSingleAndOpen(
                uri = pending.uri,
                sourceWritable = pending.sourceWritable,
                bypassDuplicateCheck = true,
                preStagedFile = pending.stagedFile,
            )
        }
    }

    fun resolveLastReadPage(doc: PdfDocument): Int {
        val pos = store.getReadingPosition(doc.id) ?: return doc.lastReadPage
        return pos.pageIndex.coerceAtLeast(0).let { idx ->
            if (doc.pageCount > 0) idx.coerceAtMost(doc.pageCount - 1) else idx
        }
    }

    fun updateReadingPosition(
        docId: String,
        pageIndex: Int,
        scrollOffset: Int,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = store.updateReadingPosition(docId, pageIndex, scrollOffset) ?: return@launch
            _editor.update { state ->
                val current = state.doc
                if (current?.id == docId &&
                    (
                        current.lastReadPage != updated.lastReadPage ||
                            current.lastReadScrollOffset != updated.lastReadScrollOffset
                    )
                ) {
                    state.copy(
                        doc = current.copy(
                            lastReadPage = updated.lastReadPage,
                            lastReadScrollOffset = updated.lastReadScrollOffset,
                        ),
                    )
                } else {
                    state
                }
            }
        }
    }

    fun setKeepScreenOnWhileReading(enabled: Boolean) {
        prefsStore.updateProfile { it.copy(keepScreenOnWhileReading = enabled) }
    }

    fun dismissPendingExternalShare() {
        _pendingExternalShare.value = null
    }

    fun confirmExternalShareImportSeparately() {
        val share = _pendingExternalShare.value ?: return
        _pendingExternalShare.value = null
        importExternalUris(share.uris, writableByUri = share.writableByUri) { }
    }

    fun confirmExternalShareMerge() {
        val uris = _pendingExternalShare.value?.uris ?: return
        _pendingExternalShare.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val merged = importMultipleAndMerge(uris)
            if (merged != null) {
                _openDocumentEvents.trySend(merged)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Library operations
    // ---------------------------------------------------------------------------------------------

    suspend fun importAndOpen(
        uri: Uri,
        sourceWritable: Boolean = false,
    ): PdfDocument? = withContext(Dispatchers.IO) {
        importMutex.withLock {
            withBusy(app.getString(R.string.vm_busy_importing_pdf)) {
                val staged = store.stageUriToTempFile(uri)
                var keepStagedForDialog = false
                try {
                    val match = if (staged != null) {
                        store.findMatchingExternalDocumentForFile(staged, uri)
                    } else {
                        store.findMatchingExternalDocument(uri)
                    }
                    if (match != null) {
                        if (!match.hasLocalEdits) {
                            return@withBusy upgradeSourceWritabilityIfNeeded(
                                doc = match.existingDocument,
                                uri = uri,
                                sourceWritable = sourceWritable,
                            )
                        } else {
                            keepStagedForDialog = true
                            enqueueDuplicateImport(
                                pending = PendingDuplicateImport(
                                    uri = uri,
                                    sourceWritable = sourceWritable,
                                    existingDocument = match.existingDocument,
                                    stagedFile = staged,
                                ),
                                onResolved = null,
                            )
                            return@withBusy null
                        }
                    }
                    when (val result = store.importFromUriDetailed(uri, sourceWritable = sourceWritable, preStagedFile = staged)) {
                        is PdfImportResult.Success -> {
                            refresh()
                            if (result.document.isEncrypted) {
                                notify(UiText.StringResource(R.string.vm_pdf_password_protected_prompt))
                            }
                            result.document
                        }
                        is PdfImportResult.Failure -> {
                            refresh()
                            notify(result.userMessage())
                            null
                        }
                    }
                } finally {
                    if (!keepStagedForDialog && staged != null) {
                        runSuspendCatching { staged.delete() }
                    }
                }
            }
        }
    }

    suspend fun createBlankNow(): PdfDocument? = createTemplateNow(com.mattar.app.model.PageTemplate.BLANK)

    suspend fun createTemplateNow(
        template: com.mattar.app.model.PageTemplate,
        pageCount: Int = 1,
        pageSize: String = prefsStore.profile.value.defaultPageSize,
        isLandscape: Boolean = false,
        customTitle: String? = null,
    ): PdfDocument? =
        withContext(Dispatchers.IO) {
            withBusy(app.getString(R.string.vm_busy_creating_pdf)) {
                val trimmedTitle = customTitle?.trim().orEmpty()
                val title = when {
                    trimmedTitle.isNotEmpty() -> if (trimmedTitle.endsWith(".pdf", ignoreCase = true)) {
                        trimmedTitle
                    } else {
                        "$trimmedTitle.pdf"
                    }
                    template == com.mattar.app.model.PageTemplate.BLANK -> "Untitled.pdf"
                    else -> "${template.label} note.pdf"
                }
                val baseRect = if (pageSize.equals("US Letter", ignoreCase = true)) {
                    PDRectangle.LETTER
                } else {
                    PDRectangle.A4
                }
                val effectiveRect = if (isLandscape) {
                    PDRectangle(baseRect.height, baseRect.width)
                } else {
                    baseRect
                }
                val safePages = pageCount.coerceIn(1, 100)
                val doc = store.createTemplateDocument(title, template, safePages, effectiveRect)
                refresh()
                doc
            }
        }

    fun cancelScannedDocumentExport() {
        val pending = pendingScanExportAction
        if (pending != null) {
            clearPendingNotificationAction()
            runCatching { pending.source.close() }
            pending.onFinished(false)
            return
        }
        val job = synchronized(scanExportLock) { activeScanExportJob }
        job?.cancel()
    }

    fun createScannedDocument(
        source: com.mattar.app.data.ScannedPageSource,
        title: String,
        exportOptions: ScanExportOptions = ScanExportOptions(),
        suppressFailureNotification: Boolean = false,
        onProgress: (com.mattar.app.data.ScanExportProgress) -> Unit = {},
        onFailureMessage: ((String) -> Unit)? = null,
        onComplete: (PdfDocument?) -> Unit,
    ) {
        if (source.pageCount <= 0) {
            runCatching { source.close() }
            onComplete(null)
            return
        }
        synchronized(scanExportLock) {
            if (activeScanExportJob?.isActive == true) {
                runCatching { source.close() }
                onComplete(null)
                return
            }
            lateinit var launchedJob: Job
            launchedJob = viewModelScope.launch(Dispatchers.IO) {
                val exportContext = coroutineContext
                val initialStatus = if (exportOptions.embedOcrText) {
                    app.resources.getQuantityString(
                        R.plurals.vm_busy_building_searchable_scanned_pdf,
                        source.pageCount,
                        source.pageCount,
                    )
                } else {
                    app.resources.getQuantityString(
                        R.plurals.vm_busy_building_scanned_pdf,
                        source.pageCount,
                        source.pageCount,
                    )
                }
                var wasCancelled = false
                val result = withBusy(initialStatus) { updateStatus ->
                    try {
                        store.exportScannedPages(
                            source = source,
                            title = title,
                            exportOptions = exportOptions,
                            onProgress = { progress ->
                                updateStatus(progress.statusUiText().asString(app))
                                onProgress(progress)
                            },
                            checkCancelled = { exportContext.ensureActive() },
                        )
                    } catch (e: CancellationException) {
                        wasCancelled = true
                        throw e
                    } catch (e: Exception) {
                        // exportScannedPages already closes the source and cleans up temp files;
                        // report the failure through onComplete so the caller can keep the sheet open.
                        android.util.Log.w("AppViewModel", "Scanned page export failed", e)
                        null
                    } finally {
                        withContext(NonCancellable) {
                            refresh()
                            synchronized(scanExportLock) {
                                if (activeScanExportJob === launchedJob) {
                                    activeScanExportJob = null
                                }
                            }
                            if (wasCancelled) {
                                withContext(Dispatchers.Main) { onComplete(null) }
                            }
                        }
                    }
                }
                if (result != null) {
                    val doc = result.document
                    refresh()
                    val message = when (result.imageOnlyPages) {
                        0 -> UiText.StringResource(
                            R.string.vm_scan_created_searchable,
                            doc.name,
                            pageLabelText(doc.pageCount),
                        )
                        doc.pageCount -> UiText.StringResource(
                            R.string.vm_scan_created_image_only,
                            doc.name,
                        )
                        else -> UiText.PluralResource(
                            R.plurals.vm_scan_created_partial_ocr,
                            doc.pageCount,
                            doc.name,
                            result.imageOnlyPages,
                            doc.pageCount,
                        )
                    }
                    notify(
                        message = message,
                        postSystemNotificationTitle = UiText.StringResource(R.string.vm_scan_saved_notification_title),
                    )
                    requestSystemSave(listOf(doc), openAfterSave = doc)
                    withContext(Dispatchers.Main) { onComplete(doc) }
                } else {
                    val storageErr = store.consumeLastStorageError()
                    if (storageErr != null) {
                        if (suppressFailureNotification) {
                            withContext(Dispatchers.Main) { onFailureMessage?.invoke(storageErr) }
                        } else {
                            notify(storageErr)
                        }
                    } else if (!suppressFailureNotification) {
                        notify(UiText.StringResource(R.string.vm_scan_save_failed))
                    }
                    withContext(Dispatchers.Main) { onComplete(null) }
                }
            }
            activeScanExportJob = launchedJob
        }
    }

    private fun importSingleUriWithDedup(
        uri: Uri,
        sourceWritable: Boolean = false,
        onEditedDuplicate: ((PdfDocument, File?) -> Unit)? = null,
    ): PdfImportResult? {
        val staged = store.stageUriToTempFile(uri)
        var keepStaged = false
        return try {
            val match = if (staged != null) {
                store.findMatchingExternalDocumentForFile(staged, uri)
            } else {
                store.findMatchingExternalDocument(uri)
            }
            if (match != null) {
                if (!match.hasLocalEdits) {
                    PdfImportResult.Success(
                        upgradeSourceWritabilityIfNeeded(
                            doc = match.existingDocument,
                            uri = uri,
                            sourceWritable = sourceWritable,
                        ),
                    )
                } else if (onEditedDuplicate != null) {
                    keepStaged = true
                    onEditedDuplicate(match.existingDocument, staged)
                    null
                } else {
                    PdfImportResult.Success(match.existingDocument)
                }
            } else {
                store.importFromUriDetailed(uri, sourceWritable = sourceWritable, preStagedFile = staged)
            }
        } finally {
            if (!keepStaged && staged != null) {
                runCatching { staged.delete() }
            }
        }
    }

    fun importExternalUris(
        uris: List<Uri>,
        writableByUri: Map<Uri, Boolean> = emptyMap(),
        onImported: (List<PdfDocument>) -> Unit,
    ) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            importMutex.withLock {
                val imported = mutableListOf<PdfDocument>()
                val seenIds = mutableSetOf<String>()
                var firstFailure: PdfImportResult.Failure? = null
                var failureCount = 0
                var queuedDuplicates = 0
                val statusLabel = UiText.PluralResource(R.plurals.vm_importing_pdfs_status, uris.size, uris.size).asString(app)
                withBusy(statusLabel) {
                    for (uri in uris) {
                        val isWritable = writableByUri[uri]
                            ?: com.mattar.app.MainActivity.takePersistableUriPermissionAndCheckWritable(app, uri)
                        val res = importSingleUriWithDedup(
                            uri = uri,
                            sourceWritable = isWritable,
                            onEditedDuplicate = { existingDoc, stagedFile ->
                                queuedDuplicates++
                                enqueueDuplicateImport(
                                    pending = PendingDuplicateImport(
                                        uri = uri,
                                        sourceWritable = isWritable,
                                        existingDocument = existingDoc,
                                        stagedFile = stagedFile,
                                    ),
                                    onResolved = { resolved ->
                                        if (resolved != null) {
                                            onImported(listOf(resolved))
                                        }
                                    },
                                )
                            },
                        )
                        when (res) {
                            is PdfImportResult.Success -> if (seenIds.add(res.document.id)) imported.add(res.document)
                            is PdfImportResult.Failure -> {
                                failureCount++
                                if (firstFailure == null) firstFailure = res
                            }
                            null -> Unit
                        }
                    }
                    refresh()
                }
                when {
                    imported.isNotEmpty() && failureCount > 0 -> {
                        notify(
                            UiText.PluralResource(
                                R.plurals.vm_imported_pdfs_with_failures,
                                imported.size,
                                imported.size,
                                failureCount,
                            ),
                        )
                    }
                    imported.isNotEmpty() -> {
                        notify(
                            UiText.PluralResource(
                                R.plurals.vm_imported_pdfs,
                                imported.size,
                                imported.size,
                            ),
                        )
                    }
                    firstFailure != null -> notify(firstFailure.userMessage())
                    queuedDuplicates == 0 -> notify(UiText.PluralResource(R.plurals.vm_import_pdfs_failed, uris.size))
                }
                if (imported.isNotEmpty() || queuedDuplicates == 0) {
                    withContext(Dispatchers.Main) { onImported(imported) }
                }
            }
        }
    }

    suspend fun importMultipleAndMerge(uris: List<Uri>): PdfDocument? = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext null
        importMutex.withLock {
            withBusy(app.resources.getQuantityString(R.plurals.vm_busy_merging_pdfs, uris.size, uris.size)) {
                val imported = mutableListOf<PdfDocument>()
                val seenIds = mutableSetOf<String>()
                var firstFailure: PdfImportResult.Failure? = null
                for (uri in uris) {
                    when (val res = importSingleUriWithDedup(uri)) {
                        is PdfImportResult.Success -> if (seenIds.add(res.document.id)) imported.add(res.document)
                        is PdfImportResult.Failure -> if (firstFailure == null) firstFailure = res
                        null -> Unit
                    }
                }
                val result = when {
                    imported.isEmpty() -> {
                        notify(
                            firstFailure?.userMessage()?.let { UiText.DynamicString(it) }
                                ?: UiText.PluralResource(R.plurals.vm_import_pdfs_failed, uris.size),
                        )
                        null
                    }
                    imported.size == 1 -> imported.first()
                    else -> {
                        val merged = store.mergeDocuments(imported, "Merged Import.pdf")
                        if (merged == null) {
                            val storageErr = store.consumeLastStorageError()
                            if (storageErr != null) {
                                notify(storageErr)
                            } else if (imported.any { it.isEncrypted }) {
                                notify(UiText.StringResource(R.string.vm_merge_locked_imported_separately))
                            } else {
                                notify(UiText.StringResource(R.string.vm_merge_pdfs_failed))
                            }
                            null
                        } else {
                            requestSystemSave(listOf(merged))
                            merged
                        }
                    }
                }
                refresh()
                result
            }
        }
    }

    fun mergeDocuments(
        docs: List<PdfDocument>,
        onCancelled: (() -> Unit)? = null,
    ) {
        if (docs.isEmpty()) return
        requireUnlockedForTool(docs, "Merge", onCancelled = onCancelled) {
            viewModelScope.launch(Dispatchers.IO) {
                val merged = withBusy(
                    app.resources.getQuantityString(R.plurals.vm_busy_merging_pdfs, docs.size, docs.size),
                ) {
                    val passwords = docs.mapNotNull { d -> sessionPasswords[d.id]?.let { d.id to it } }.toMap()
                    val outputEncConfig = resolveMergedEncryptionConfig(docs)
                    val res = store.mergeDocuments(
                        docs = docs,
                        customTitle = null,
                        passwords = passwords,
                        outputEncryptionConfig = outputEncConfig,
                    )?.also { created ->
                        if (created.isEncrypted && outputEncConfig != null) {
                            sessionPasswords[created.id] = outputEncConfig.userPassword
                            sessionEncryptionPolicies[created.id] = outputEncConfig
                        }
                    }
                    refresh()
                    res
                }
                if (merged != null) {
                    requestSystemSave(listOf(merged))
                    notify(UiText.PluralResource(R.plurals.vm_merged_documents_into, docs.size, docs.size, merged.name))
                } else {
                    val storageErr = store.consumeLastStorageError()
                    if (storageErr != null) {
                        notify(storageErr)
                    } else {
                        notify(UiText.StringResource(R.string.nav_merge_failed))
                    }
                }
            }
        }
    }

    suspend fun mergeNow(docs: List<PdfDocument>): PdfDocument? = withContext(Dispatchers.IO) {
        if (docs.isEmpty()) return@withContext null
        val merged = withBusy(app.resources.getQuantityString(R.plurals.vm_busy_merging_pdfs, docs.size, docs.size)) {
            val passwords = docs.mapNotNull { d -> sessionPasswords[d.id]?.let { d.id to it } }.toMap()
            val outputEncConfig = resolveMergedEncryptionConfig(docs)
            val res = store.mergeDocuments(
                docs = docs,
                customTitle = null,
                passwords = passwords,
                outputEncryptionConfig = outputEncConfig,
            )?.also { created ->
                if (created.isEncrypted && outputEncConfig != null) {
                    sessionPasswords[created.id] = outputEncConfig.userPassword
                    sessionEncryptionPolicies[created.id] = outputEncConfig
                }
            }
            refresh()
            res
        }
        if (merged != null) {
            requestSystemSave(listOf(merged), openAfterSave = merged)
        }
        merged
    }

    fun deleteDocument(doc: PdfDocument) {
        moveToTrash(doc)
    }

    private fun removeTabsForDeletedDocsLocked(deletedDocIds: Set<String>) {
        if (deletedDocIds.isEmpty()) return
        var activeRemoved = false
        for (docId in deletedDocIds) {
            if (_editor.value.doc?.id == docId) {
                activeRemoved = true
            }
            val removed = openTabSnapshots.remove(docId)
            tabViewportStates.remove(docId)
            if (removed != null) {
                val work = removed.workingFile
                if (removed.workingFileOwned && work != null && work != removed.doc.file) {
                    runCatching { work.delete() }
                }
            }
            clearDocUndoJournalLocked(docId)
        }
        if (activeRemoved) {
            autoSaveJob?.cancel()
            autoSaveJob = null
            hydrationJob?.cancel()
            hydrationJob = null
            clearPageTextCache()
            rustBackend?.resetSession()
            val activeState = _editor.value
            val activeWork = activeState.workingFile
            if (activeState.workingFileOwned && activeWork != null && activeWork != activeState.doc?.file) {
                runCatching { activeWork.delete() }
            }
            val oldSession = activeState.session
            if (oldSession != null) {
                _editor.value = activeState.copy(session = null)
                runCatching { oldSession.close() }
            }
            val nextTab = openTabSnapshots.values.maxByOrNull { it.lastAccessedMs }
            if (nextTab != null) {
                exitReflowLayoutIfNeeded(nextTab.mode)
                hydrateTabSnapshotLocked(nextTab)
            } else {
                _editor.value = EditorUiState()
                publishOpenTabsLocked()
            }
        } else {
            publishOpenTabsLocked()
        }
    }

    private fun updateRenamedDocInTabsLocked(updatedDoc: PdfDocument) {
        val existing = openTabSnapshots[updatedDoc.id]
        if (existing != null) {
            openTabSnapshots[updatedDoc.id] = existing.copy(doc = updatedDoc)
        }
        if (_editor.value.doc?.id == updatedDoc.id) {
            _editor.value = _editor.value.copy(doc = updatedDoc)
        }
        publishOpenTabsLocked()
    }

    fun moveToTrash(doc: PdfDocument) {
        viewModelScope.launch(Dispatchers.IO) {
            val trashed = store.moveToTrash(doc.id)
            if (trashed != null) {
                synchronized(lock) {
                    removeTabsForDeletedDocsLocked(setOf(doc.id))
                }
            }
            refresh()
            if (trashed != null) {
                notify(
                    message = UiText.StringResource(R.string.vm_moved_to_trash, doc.name),
                    actionLabel = UiText.StringResource(R.string.common_undo),
                    onAction = { restoreFromTrash(trashed) },
                )
            } else {
                notify(UiText.StringResource(R.string.vm_remove_document_failed, doc.name))
            }
        }
    }

    fun moveToTrashBatch(docs: List<PdfDocument>) {
        if (docs.isEmpty()) return
        if (docs.size == 1) {
            moveToTrash(docs.first())
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val ids = docs.map { it.id }
            val count = store.moveToTrash(ids)
            if (count > 0) {
                synchronized(lock) {
                    removeTabsForDeletedDocsLocked(ids.toSet())
                }
            }
            refresh()
            if (count > 0) {
                notify(
                    message = UiText.PluralResource(R.plurals.vm_moved_files_to_trash, count, count),
                    actionLabel = UiText.StringResource(R.string.common_undo),
                    onAction = { restoreFromTrashBatch(docs) },
                )
            } else {
                notify(UiText.StringResource(R.string.vm_remove_selected_files_failed))
            }
        }
    }

    fun restoreFromTrash(doc: PdfDocument) {
        viewModelScope.launch(Dispatchers.IO) {
            val restored = store.restoreFromTrash(doc.id)
            refresh()
            if (restored != null) {
                notify(UiText.StringResource(R.string.vm_restored_from_trash, restored.name))
            }
        }
    }

    fun restoreFromTrashBatch(docs: List<PdfDocument>) {
        if (docs.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val count = store.restoreFromTrash(docs.map { it.id })
            refresh()
            if (count > 0) {
                notify(UiText.PluralResource(R.plurals.vm_restored_files_from_trash, count, count))
            }
        }
    }

    fun emptyTrash() {
        viewModelScope.launch(Dispatchers.IO) {
            val trashedIds = store.trashedDocumentsFlow.value.map { it.id }
            val count = store.emptyTrash()
            trashedIds.forEach { id ->
                sessionPasswords.remove(id)
                sessionEncryptionPolicies.remove(id)
            }
            if (trashedIds.isNotEmpty()) {
                synchronized(lock) {
                    removeTabsForDeletedDocsLocked(trashedIds.toSet())
                }
            }
            refresh()
            if (count > 0) {
                notify(UiText.PluralResource(R.plurals.vm_emptied_trash_count, count, count))
            }
        }
    }

    fun addFolder(name: String): Boolean = prefsStore.addFolder(name)

    fun renameFolder(oldName: String, newName: String): Boolean {
        val cleanOld = oldName.trim()
        val cleanNew = newName.trim()
        if (cleanOld.isEmpty() || cleanNew.isEmpty()) return false
        val currentFolders = prefsStore.folders.value
        val existsInPrefs = currentFolders.any { it.equals(cleanOld, ignoreCase = true) }
        val updated = if (existsInPrefs) {
            prefsStore.renameFolder(cleanOld, cleanNew)
        } else {
            if (currentFolders.any { it.equals(cleanNew, ignoreCase = true) }) {
                false
            } else {
                prefsStore.addFolder(cleanNew)
            }
        }
        if (!updated) return false
        viewModelScope.launch(Dispatchers.IO) {
            val affectedIds = store.listDocuments()
                .filter { it.folderName.equals(cleanOld, ignoreCase = true) }
                .map { it.id }
            if (affectedIds.isNotEmpty()) {
                store.setDocumentsFolder(affectedIds, cleanNew)
            }
            refresh()
        }
        return true
    }

    private class PendingFolderRestore(
        val folderName: String,
        val deleteJob: Job,
        val affectedDocumentIds: CompletableDeferred<List<String>>,
    )

    private val folderRestoreLock = Any()
    private var pendingFolderRestore: PendingFolderRestore? = null

    fun deleteFolder(folderName: String, emitRootSnackbar: Boolean = true) {
        val clean = folderName.trim()
        if (clean.isEmpty()) return
        prefsStore.deleteFolder(clean)
        val affectedIdsDeferred = CompletableDeferred<List<String>>()
        val deleteJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val affectedIds = store.listDocuments()
                    .filter { it.folderName.equals(clean, ignoreCase = true) }
                    .map { it.id }
                affectedIdsDeferred.complete(affectedIds)
                if (affectedIds.isNotEmpty()) {
                    store.setDocumentsFolder(affectedIds, null)
                }
                refresh()
                if (emitRootSnackbar) {
                    notify(
                        message = UiText.StringResource(R.string.vm_deleted_folder, clean),
                        actionLabel = UiText.StringResource(R.string.common_undo),
                        onAction = { undoLastFolderDelete() },
                    )
                }
            } catch (ce: CancellationException) {
                affectedIdsDeferred.complete(emptyList())
                throw ce
            } catch (t: Throwable) {
                affectedIdsDeferred.complete(emptyList())
                throw t
            }
        }
        synchronized(folderRestoreLock) {
            pendingFolderRestore = PendingFolderRestore(
                folderName = clean,
                deleteJob = deleteJob,
                affectedDocumentIds = affectedIdsDeferred,
            )
        }
    }

    fun undoLastFolderDelete() {
        val snapshot = synchronized(folderRestoreLock) {
            pendingFolderRestore.also { pendingFolderRestore = null }
        } ?: return
        prefsStore.addFolder(snapshot.folderName)
        viewModelScope.launch(Dispatchers.IO) {
            snapshot.deleteJob.join()
            val affectedIds = snapshot.affectedDocumentIds.await()
            if (affectedIds.isNotEmpty()) {
                store.setDocumentsFolder(affectedIds, snapshot.folderName)
            }
            refresh()
            notify(UiText.StringResource(R.string.vm_restored_folder, snapshot.folderName))
        }
    }

    fun moveDocumentToFolder(doc: PdfDocument, folderName: String?) {
        val normalized = folderName?.trim()?.takeIf { it.isNotEmpty() }
        if (normalized != null) {
            prefsStore.addFolder(normalized)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val updated = store.setDocumentFolder(doc.id, normalized)
            refresh()
            if (updated != null) {
                notify(
                    if (normalized != null) {
                        UiText.StringResource(R.string.vm_moved_document_to_folder, doc.name, normalized)
                    } else {
                        UiText.StringResource(R.string.vm_removed_document_from_folder, doc.name)
                    },
                )
            }
        }
    }

    fun moveDocumentsToFolder(docs: List<PdfDocument>, folderName: String?) {
        if (docs.isEmpty()) return
        if (docs.size == 1) {
            moveDocumentToFolder(docs.first(), folderName)
            return
        }
        val normalized = folderName?.trim()?.takeIf { it.isNotEmpty() }
        if (normalized != null) {
            prefsStore.addFolder(normalized)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val count = store.setDocumentsFolder(docs.map { it.id }, normalized)
            refresh()
            if (count > 0) {
                notify(
                    if (normalized != null) {
                        UiText.PluralResource(R.plurals.vm_moved_files_to_folder, count, count, normalized)
                    } else {
                        UiText.PluralResource(R.plurals.vm_removed_files_from_folder, count, count)
                    },
                )
            }
        }
    }

    fun permanentlyDeleteDocument(doc: PdfDocument) {
        viewModelScope.launch(Dispatchers.IO) {
            val deleted = store.permanentlyDeleteDocument(doc.id)
            sessionPasswords.remove(doc.id)
            sessionEncryptionPolicies.remove(doc.id)
            if (deleted) {
                synchronized(lock) {
                    removeTabsForDeletedDocsLocked(setOf(doc.id))
                }
            }
            refresh()
            notify(
                if (deleted) {
                    UiText.StringResource(R.string.vm_removed_document, doc.name)
                } else {
                    UiText.StringResource(R.string.vm_remove_document_failed, doc.name)
                },
            )
        }
    }

    fun permanentlyDeleteBatch(docs: List<PdfDocument>) {
        if (docs.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val ids = docs.map { it.id }.toSet()
            val count = store.permanentlyDeleteDocuments(ids)
            ids.forEach { id ->
                sessionPasswords.remove(id)
                sessionEncryptionPolicies.remove(id)
            }
            if (count > 0) {
                synchronized(lock) {
                    removeTabsForDeletedDocsLocked(ids)
                }
            }
            refresh()
            notify(
                if (count > 0) {
                    UiText.PluralResource(R.plurals.vm_removed_files, count, count)
                } else {
                    UiText.StringResource(R.string.vm_remove_selected_files_failed)
                },
            )
        }
    }

    fun renameDocument(doc: PdfDocument, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = store.renameDocument(doc.id, newName)
            if (updated != null) {
                synchronized(lock) {
                    updateRenamedDocInTabsLocked(updated)
                }
            }
            refresh()
            notify(
                if (updated != null) {
                    UiText.StringResource(R.string.vm_renamed_document, updated.name)
                } else {
                    UiText.StringResource(R.string.vm_rename_document_failed)
                },
            )
        }
    }

    suspend fun duplicateDocumentNow(
        doc: PdfDocument,
        openAfterSave: Boolean = false,
    ): PdfDocument? = withContext(Dispatchers.IO) {
        val copy = store.duplicateDocument(doc)
        refresh()
        if (copy != null && !openAfterSave) {
            requestSystemSave(docs = listOf(copy))
        }
        copy
    }

    fun duplicateDocument(doc: PdfDocument) {
        viewModelScope.launch {
            val copy = duplicateDocumentNow(doc)
            notify(
                if (copy != null) {
                    UiText.StringResource(R.string.vm_duplicated_document, doc.name)
                } else {
                    UiText.StringResource(R.string.vm_duplicate_document_failed)
                },
            )
        }
    }

    fun toggleFavorite(doc: PdfDocument) {
        viewModelScope.launch(Dispatchers.IO) {
            store.toggleFavorite(doc)
            refresh()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Editor lifecycle
    // ---------------------------------------------------------------------------------------------

    private fun extractTextBlocksUnified(work: File): List<PdfTextBlock> {
        val rb = rustBackend
        if (rb == null) {
            android.util.Log.e("AppViewModel", "rustBackend is null; native libmattar_ffi.so did not load")
            return emptyList()
        }
        return runCatching { rb.extractTextBlocksForActiveSession(work) }
            .onFailure { err ->
                android.util.Log.e("AppViewModel", "extractTextBlocks failed for ${work.name}", err)
            }
            .getOrDefault(emptyList())
    }

    private fun extractTextBlocksForPageUnified(
        work: File,
        pageIndex: Int,
        readingOrder: Boolean = false,
    ): List<PdfTextBlock> {
        val rb = rustBackend
        if (rb == null) {
            android.util.Log.e("AppViewModel", "rustBackend is null; native libmattar_ffi.so did not load")
            return emptyList()
        }
        return runCatching { rb.extractTextBlocksForPage(work, pageIndex, readingOrder = readingOrder) }
            .onFailure { err ->
                android.util.Log.e("AppViewModel", "extractTextBlocksForPage($pageIndex) failed for ${work.name}", err)
            }
            .getOrDefault(emptyList())
    }

    suspend fun loadReflowTextBlocksForPage(pageIndex: Int): Result<List<PdfTextBlock>> = withContext(Dispatchers.IO) {
        val state = _editor.value
        if (pageIndex < 0 || (state.pageCount > 0 && pageIndex >= state.pageCount)) {
            return@withContext Result.failure(IndexOutOfBoundsException("Page $pageIndex out of bounds"))
        }
        val sourceFile = state.workingFile ?: state.doc?.file
        if (sourceFile == null || !sourceFile.exists()) {
            return@withContext Result.failure(java.io.FileNotFoundException("Document file unavailable"))
        }
        val rb = rustBackend
        if (rb == null) {
            android.util.Log.e("AppViewModel", "rustBackend is null; native libmattar_ffi.so did not load")
            return@withContext Result.failure(IllegalStateException("Text engine unavailable"))
        }
        runSuspendCatching { rb.extractTextBlocksForPage(sourceFile, pageIndex, readingOrder = true) }
            .onFailure { err ->
                android.util.Log.e("AppViewModel", "loadReflowTextBlocksForPage($pageIndex) failed for ${sourceFile.name}", err)
            }
    }

    private fun exitReflowLayoutIfNeeded(targetMode: EditorMode) {
        val currentProfile = prefsStore.profile.value
        val currentLayout = com.mattar.app.model.PdfViewLayoutMode.fromKey(currentProfile.pdfViewLayoutMode)
        val lastFixed = com.mattar.app.model.PdfViewLayoutMode.fixedFromKey(currentProfile.lastFixedPdfViewLayoutMode)
        val resolved = com.mattar.app.features.viewer.viewport.resolveLayoutModeForEditorMode(
            currentLayout = currentLayout,
            lastFixedLayout = lastFixed,
            editorMode = targetMode,
        )
        if (resolved != currentLayout) {
            prefsStore.updateProfile { it.copy(pdfViewLayoutMode = resolved.key) }
        }
    }

    fun updateActiveTabViewportState(
        docId: String,
        currentPage: Int,
        scrollOffset: Int = 0,
        zoom: Float = 1.0f,
        horizontalScroll: Int = 0,
    ) {
        tabViewportStates[docId] = TabViewportState(
            currentPage = currentPage.coerceAtLeast(0),
            scrollOffset = scrollOffset.coerceAtLeast(0),
            zoom = zoom.coerceIn(1.0f, com.mattar.app.pdf.TiledPageLayout.MAX_ZOOM_RESTING),
            horizontalScroll = horizontalScroll.coerceAtLeast(0),
        )
    }

    private suspend fun enforceTabLimitOffLockAwait(incomingDocId: String): Boolean {
        val autoSaveOn = prefsStore.profile.value.autoSaveEnabled
        while (true) {
            val evictionCandidate = synchronized(lock) {
                if (openTabSnapshots.size < MAX_OPEN_TABS || openTabSnapshots.containsKey(incomingDocId)) {
                    return true
                }
                val activeDocId = _editor.value.doc?.id
                val candidates = openTabSnapshots.values.filter {
                    it.docId != incomingDocId && it.docId != activeDocId
                }
                val cleanVictim = candidates
                    .filter { !it.dirty }
                    .minByOrNull { it.lastAccessedMs }
                if (cleanVictim != null) {
                    cleanVictim to false
                } else if (!autoSaveOn) {
                    null
                } else {
                    val oldestDirty = candidates.minByOrNull { it.lastAccessedMs }
                    oldestDirty?.let { it to true }
                }
            }
            if (evictionCandidate == null) {
                if (!autoSaveOn) {
                    notify(UiText.StringResource(R.string.viewer_tab_limit_all_dirty))
                }
                return false
            }
            val (victim, needsSave) = evictionCandidate
            if (needsSave) {
                val saved = saveTabOffLockAwait(victim.docId, silent = true)
                if (!saved.savedLocally) {
                    return false
                }
            }
            val docMutex = saveMutexForDoc(victim.docId)
            val evicted = try {
                docMutex.withLock {
                    synchronized(lock) {
                        val current = openTabSnapshots[victim.docId] ?: return@synchronized true
                        if (current.docId == _editor.value.doc?.id || current.dirty) {
                            return@synchronized false
                        }
                        openTabSnapshots.remove(current.docId)
                        tabViewportStates.remove(current.docId)
                        val victimWork = current.workingFile
                        if (current.workingFileOwned && victimWork != null && victimWork != current.doc.file) {
                            runCatching { victimWork.delete() }
                        }
                        clearDocUndoJournalLocked(current.docId)
                        true
                    }
                }
            } finally {
                cleanupIdleSaveMutex(victim.docId, docMutex)
            }
            if (!evicted) {
                return false
            }
        }
    }

    private fun parkActiveTabLocked(
        previousDocOverride: PdfDocument? = null,
        previousModeOverride: EditorMode? = null,
    ) {
        checkCrashRecoveryOnStartup()
        autoSaveJob?.cancel()
        autoSaveJob = null
        val activeState = _editor.value
        val activeDoc = previousDocOverride ?: activeState.doc
        if (activeDoc != null) {
            syncActiveTabSnapshotLocked(
                overrideDoc = activeDoc,
                overrideMode = previousModeOverride,
                touchTimestamp = true,
            )
        }
        clearPageTextCache()
        hydrationJob?.cancel()
        hydrationJob = null
        rustBackend?.resetSession()
        val oldSession = _editor.value.session
        if (oldSession != null) {
            _editor.value = _editor.value.copy(session = null)
            runCatching { oldSession.close() }
        }
    }

    private fun hydrateTabSnapshotLocked(
        snapshot: DocumentTabSnapshot,
        modeOverride: EditorMode? = null,
        pageOverride: Int? = null,
    ) {
        val latestDoc = store.getDocument(snapshot.docId) ?: snapshot.doc
        val targetMode = modeOverride ?: snapshot.mode
        val liveViewport = tabViewportStates[snapshot.docId]
        val targetPage = (pageOverride ?: liveViewport?.currentPage ?: snapshot.currentPage).coerceAtLeast(0)
        val existingWork = snapshot.workingFile
        val canReuseWork = existingWork != null && existingWork.exists() && existingWork.length() > 0L
        val resolvedWork: File
        val resolvedOwned: Boolean
        when {
            canReuseWork && (snapshot.workingFileOwned || targetMode == EditorMode.Read) -> {
                resolvedWork = existingWork
                resolvedOwned = snapshot.workingFileOwned
            }
            targetMode == EditorMode.Read -> {
                resolvedWork = latestDoc.file
                resolvedOwned = false
            }
            else -> {
                val candidate = File(workDir, "${latestDoc.id}_${UUID.randomUUID()}.pdf")
                val copied = runCatching {
                    latestDoc.file.copyTo(candidate, overwrite = true)
                    true
                }.getOrDefault(false)
                if (!copied) {
                    runCatching { candidate.delete() }
                    _editor.value = EditorUiState(
                        doc = latestDoc,
                        mode = targetMode,
                        isLoading = false,
                        openTabs = openTabSnapshots.values.toList(),
                        error = app.getString(R.string.vm_save_document_failed),
                    )
                    return
                }
                resolvedWork = candidate
                resolvedOwned = true
            }
        }
        openUnlockedWorkingFileLocked(
            doc = latestDoc,
            mode = targetMode,
            work = resolvedWork,
            initialPage = targetPage,
            markDirty = snapshot.dirty,
            initialVersion = snapshot.version,
            workingFileOwned = resolvedOwned,
            preserveExistingJournal = true,
            restoredScrollOffset = if (pageOverride != null) 0 else (liveViewport?.scrollOffset ?: snapshot.scrollOffset),
            restoredZoom = liveViewport?.zoom ?: snapshot.zoom,
            restoredHorizontalScroll = liveViewport?.horizontalScroll ?: snapshot.horizontalScroll,
            restoredHasAutoSavedInSession = snapshot.hasAutoSavedInSession,
        )
    }

    fun switchToTab(docId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runSuspendCatching { activeDraftCommitHook?.invoke() }
            val shouldFlushActive = synchronized(lock) {
                val activeId = _editor.value.doc?.id
                activeId != null &&
                    activeId != docId &&
                    openTabSnapshots.containsKey(docId) &&
                    prefsStore.profile.value.autoSaveEnabled &&
                    _editor.value.dirty
            }
            if (shouldFlushActive) {
                saveActiveEditorOffLockAwait(silent = true)
            }
            synchronized(lock) {
                if (_editor.value.doc?.id == docId) return@synchronized
                val target = openTabSnapshots[docId] ?: return@synchronized
                parkActiveTabLocked()
                exitReflowLayoutIfNeeded(target.mode)
                hydrateTabSnapshotLocked(target)
            }
        }
    }

    suspend fun closeTabAwait(
        docId: String,
        flushAutoSave: Boolean = true,
        discardDirty: Boolean = false,
    ): Boolean = withContext(Dispatchers.IO) {
        if (_editor.value.doc?.id == docId && !discardDirty) {
            runSuspendCatching { activeDraftCommitHook?.invoke() }
        }
        if (flushAutoSave && !discardDirty && prefsStore.profile.value.autoSaveEnabled) {
            val needsFlush = synchronized(lock) {
                if (_editor.value.doc?.id == docId) {
                    _editor.value.dirty
                } else {
                    openTabSnapshots[docId]?.dirty == true
                }
            }
            if (needsFlush) {
                val saveResult = saveTabOffLockAwait(docId, silent = true)
                if (!saveResult.savedLocally) {
                    return@withContext false
                }
            }
        }
        var closed = false
        val docMutex = saveMutexForDoc(docId)
        val closedActiveDocId = try {
            docMutex.withLock {
                synchronized(lock) {
                    val isClosingActive = _editor.value.doc?.id == docId
                    if (isClosingActive) {
                        val closedActive = closeEditorInternal(
                            discardDirty = discardDirty,
                        )
                        if (!closedActive) {
                            return@synchronized null
                        }
                        openTabSnapshots.remove(docId)
                        tabViewportStates.remove(docId)
                        if (discardDirty || !_editor.value.dirty) {
                            clearDocUndoJournalLocked(docId)
                        }
                        val nextTab = openTabSnapshots.values.maxByOrNull { it.lastAccessedMs }
                        if (nextTab != null) {
                            hydrateTabSnapshotLocked(nextTab)
                        } else {
                            _editor.value = EditorUiState()
                            publishOpenTabsLocked()
                        }
                        closed = true
                        docId
                    } else {
                        val target = openTabSnapshots[docId] ?: return@synchronized null
                        val stillDirty = target.dirty
                        val removed = openTabSnapshots.remove(docId)
                        tabViewportStates.remove(docId)
                        if (removed != null) {
                            val shouldDeleteWork = (!stillDirty || discardDirty) &&
                                removed.workingFileOwned &&
                                removed.workingFile != null &&
                                removed.workingFile != removed.doc.file
                            if (shouldDeleteWork) {
                                removed.workingFile?.let { runSuspendCatching { it.delete() } }
                            }
                            if (!stillDirty || discardDirty) {
                                clearDocUndoJournalLocked(docId)
                            }
                            publishOpenTabsLocked()
                            closed = true
                        }
                        null
                    }
                }
            }
        } finally {
            cleanupIdleSaveMutex(docId, docMutex)
        }
        if (closedActiveDocId != null && store.markDocumentOpened(closedActiveDocId) != null) {
            _documents.value = store.documentsFlow.value
        }
        closed
    }

    /**
     * Cancels a pending password prompt or open error. If parked tabs exist, restores the
     * most recently accessed parked tab and returns `true`; otherwise closes the editor
     * and returns `false` so the caller can exit the viewer.
     */
    fun cancelPendingOpenAndRestoreTab(): Boolean {
        val pendingDocId = _editor.value.doc?.id
        val hasParkedTab = synchronized(lock) {
            openTabSnapshots.values.any { it.docId != pendingDocId }
        }
        if (!hasParkedTab) {
            closeEditor()
            return false
        }
        _editor.value = _editor.value.copy(
            isLoading = true,
            requiresPassword = false,
            passwordError = null,
            isUnlocking = false,
            error = null,
            openTabs = _openTabs.value,
        )
        viewModelScope.launch(Dispatchers.IO) {
            synchronized(lock) {
                val target = openTabSnapshots.values
                    .filter { it.docId != pendingDocId }
                    .maxByOrNull { it.lastAccessedMs }
                if (target != null) {
                    exitReflowLayoutIfNeeded(target.mode)
                    hydrateTabSnapshotLocked(target)
                } else {
                    _editor.value = EditorUiState()
                    publishOpenTabsLocked()
                }
            }
        }
        return true
    }

    fun openEditor(doc: PdfDocument, mode: EditorMode = EditorMode.Edit, initialPage: Int = 0) {
        exitReflowLayoutIfNeeded(mode)
        val initialDoc = store.getReadingPosition(doc.id)?.let { pos ->
            val clampedPage = pos.pageIndex.coerceAtLeast(0).let { idx ->
                if (doc.pageCount > 0) idx.coerceAtMost(doc.pageCount - 1) else idx
            }
            doc.copy(
                lastReadPage = clampedPage,
                lastReadScrollOffset = pos.scrollOffset.coerceAtLeast(0),
            )
        } ?: doc
        val requestedPage = initialPage.coerceAtLeast(0)
        val previousDocForFlush = _editor.value.doc?.takeIf { it.id != initialDoc.id }
        val previousModeForPark = if (previousDocForFlush != null) _editor.value.mode else null
        _editor.value = _editor.value.copy(
            doc = initialDoc,
            mode = mode,
            isLoading = true,
            requiresPassword = false,
            passwordError = null,
            error = null,
        )
        viewModelScope.launch(Dispatchers.IO) {
            if (previousDocForFlush != null) {
                runSuspendCatching { activeDraftCommitHook?.invoke() }
            }
            store.markDocumentOpened(doc.id)?.let {
                _documents.value = store.documentsFlow.value
            }
            val latestDoc = store.getDocument(doc.id) ?: initialDoc
            if (prefsStore.profile.value.autoSaveEnabled && _editor.value.dirty) {
                if (previousDocForFlush != null) {
                    saveActiveEditorOffLockAwait(silent = true, overrideDoc = previousDocForFlush)
                } else if (_editor.value.session != null && _editor.value.doc?.id == latestDoc.id) {
                    saveActiveEditorOffLockAwait(silent = true)
                }
            }
            val alreadyHandledExistingTab = synchronized(lock) {
                if (previousDocForFlush != null) {
                    parkActiveTabLocked(
                        previousDocOverride = previousDocForFlush,
                        previousModeOverride = previousModeForPark,
                    )
                } else if (_editor.value.session != null && _editor.value.doc?.id == latestDoc.id) {
                    closeEditorInternal()
                }

                val existingTab = openTabSnapshots[latestDoc.id]
                if (existingTab != null && previousDocForFlush != null) {
                    hydrateTabSnapshotLocked(
                        snapshot = existingTab,
                        modeOverride = mode,
                        pageOverride = if (requestedPage > 0) requestedPage else null,
                    )
                    true
                } else {
                    false
                }
            }
            if (alreadyHandledExistingTab) {
                return@launch
            }
            if (!enforceTabLimitOffLockAwait(latestDoc.id)) {
                synchronized(lock) {
                    val previousTab = previousDocForFlush?.id?.let { openTabSnapshots[it] }
                    if (previousTab != null) {
                        hydrateTabSnapshotLocked(previousTab)
                    } else {
                        _editor.value = _editor.value.copy(
                            isLoading = false,
                            openTabs = openTabSnapshots.values.toList(),
                        )
                    }
                }
                return@launch
            }
            synchronized(lock) {
                _editor.value = EditorUiState(
                    doc = latestDoc,
                    mode = mode,
                    isLoading = true,
                    initialPage = requestedPage,
                    openTabs = openTabSnapshots.values.toList(),
                )
                val isProtected = latestDoc.isEncrypted || PdfPasswordHelper.isPasswordProtected(latestDoc.file)
                if (isProtected) {
                    val cachedPassword = sessionPasswords[latestDoc.id]
                    if (cachedPassword != null) {
                        val work = File(workDir, "${latestDoc.id}_${UUID.randomUUID()}.pdf")
                        when (val decryptResult = PdfPasswordHelper.decryptToFile(latestDoc.file, work, cachedPassword)) {
                            is PdfDecryptResult.Success -> {
                                sessionEncryptionPolicies[latestDoc.id] = decryptResult.encryptionConfig
                                val effectiveDoc = if (latestDoc.pageCount != decryptResult.pageCount || !latestDoc.isEncrypted) {
                                    store.updateDocumentSecurityMetadata(
                                        id = latestDoc.id,
                                        pageCount = decryptResult.pageCount,
                                        isEncrypted = true,
                                    )?.also { refresh() } ?: latestDoc.copy(
                                        pageCount = decryptResult.pageCount,
                                        isEncrypted = true,
                                    )
                                } else {
                                    latestDoc
                                }
                                openUnlockedWorkingFileLocked(
                                    doc = effectiveDoc,
                                    mode = mode,
                                    work = work,
                                    initialPage = requestedPage,
                                    workingFileOwned = true,
                                )
                                return@synchronized
                            }
                            else -> {
                                runCatching { work.delete() }
                                sessionPasswords.remove(latestDoc.id)
                                sessionEncryptionPolicies.remove(latestDoc.id)
                            }
                        }
                    }
                    _editor.value = EditorUiState(
                        doc = latestDoc.copy(isEncrypted = true),
                        mode = mode,
                        isLoading = false,
                        requiresPassword = true,
                        passwordError = null,
                        initialPage = requestedPage,
                        openTabs = openTabSnapshots.values.toList(),
                    )
                    return@synchronized
                }

                if (mode == EditorMode.Read) {
                    openUnlockedWorkingFileLocked(
                        doc = latestDoc,
                        mode = mode,
                        work = latestDoc.file,
                        initialPage = requestedPage,
                        workingFileOwned = false,
                    )
                    return@synchronized
                }

                val work = File(workDir, "${latestDoc.id}_${UUID.randomUUID()}.pdf")
                runCatching {
                    latestDoc.file.copyTo(work, overwrite = true)
                }.onFailure { error ->
                    runCatching { work.delete() }
                    android.util.Log.e("AppViewModel", "Failed to open document ${latestDoc.id}", error)
                    _editor.value = EditorUiState(
                        doc = latestDoc,
                        mode = mode,
                        isLoading = false,
                        openTabs = openTabSnapshots.values.toList(),
                        error = com.mattar.app.features.viewer.ViewerErrorMapper.mapThrowable(
                            error,
                            com.mattar.app.features.viewer.ViewerErrorCode.DOCUMENT_OPEN_FAILED,
                        ).message.asString(app),
                    )
                    return@synchronized
                }
                openUnlockedWorkingFileLocked(
                    doc = latestDoc,
                    mode = mode,
                    work = work,
                    initialPage = requestedPage,
                    workingFileOwned = true,
                )
            }
        }
    }

    fun unlockEditorDocument(password: String) {
        val current = _editor.value
        val doc = current.doc ?: return
        if (password.isEmpty()) {
            _editor.value = current.copy(passwordError = app.getString(R.string.vm_enter_document_password))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            store.markDocumentOpened(doc.id)?.let {
                _documents.value = store.documentsFlow.value
            }
            synchronized(lock) {
                val active = _editor.value
                val activeDoc = active.doc ?: return@synchronized
                if (activeDoc.id != doc.id) return@synchronized
                _editor.value = active.copy(isUnlocking = true, passwordError = null)
                val work = File(workDir, "${activeDoc.id}_${UUID.randomUUID()}.pdf")
                when (val decryptResult = PdfPasswordHelper.decryptToFile(activeDoc.file, work, password)) {
                    is PdfDecryptResult.Success -> {
                        sessionPasswords[activeDoc.id] = password
                        sessionEncryptionPolicies[activeDoc.id] = decryptResult.encryptionConfig
                        val effectiveDoc = if (activeDoc.pageCount != decryptResult.pageCount || !activeDoc.isEncrypted) {
                            store.updateDocumentSecurityMetadata(
                                id = activeDoc.id,
                                pageCount = decryptResult.pageCount,
                                isEncrypted = true,
                            )?.also { refresh() } ?: activeDoc.copy(
                                pageCount = decryptResult.pageCount,
                                isEncrypted = true,
                            )
                        } else {
                            activeDoc
                        }
                        openUnlockedWorkingFileLocked(
                            doc = effectiveDoc,
                            mode = active.mode,
                            work = work,
                            initialPage = active.initialPage,
                            workingFileOwned = true,
                        )
                    }
                    PdfDecryptResult.WrongPassword -> {
                        runCatching { work.delete() }
                        _editor.value = active.copy(
                            isUnlocking = false,
                            requiresPassword = true,
                            passwordError = app.getString(R.string.error_decrypt_incorrect_password),
                        )
                    }
                    is PdfDecryptResult.Error -> {
                        runCatching { work.delete() }
                        _editor.value = active.copy(
                            isUnlocking = false,
                            requiresPassword = true,
                            passwordError = PlainLanguageErrorMapper.mapDecryptError(decryptResult.message).asString(app),
                        )
                    }
                }
            }
        }
    }

    fun linkDocumentSourceUri(docId: String, uri: Uri, writable: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            val label = store.inferSourceLabelFromUri(uri)
            val updated = store.updateSourceLink(
                docId = docId,
                sourceUri = uri.toString(),
                sourceWritable = writable,
                sourceDisplayLabel = label,
            )
            if (updated != null) {
                synchronized(lock) {
                    if (_editor.value.doc?.id == docId) {
                        _editor.value = _editor.value.copy(doc = updated)
                    }
                }
                refresh()
                notify(
                    UiText.StringResource(
                        R.string.vm_linked_to_location,
                        label ?: app.getString(R.string.vm_selected_location_fallback),
                    ),
                )
            }
        }
    }

    private fun openUnlockedWorkingFileLocked(
        doc: PdfDocument,
        mode: EditorMode,
        work: File,
        initialPage: Int = 0,
        markDirty: Boolean = false,
        initialVersion: Int = 0,
        workingFileOwned: Boolean = true,
        preserveExistingJournal: Boolean = false,
        restoredScrollOffset: Int = 0,
        restoredZoom: Float = 1.0f,
        restoredHorizontalScroll: Int = 0,
        restoredHasAutoSavedInSession: Boolean = false,
    ) {
        val docJournal = undoJournalForDoc(doc.id)
        if (!preserveExistingJournal) {
            redactedDocIds.remove(doc.id)
        }
        clearPageTextCache()
        runCatching {
            val preloadWindow = computePreloadWindow(initialPage, doc.pageCount)
            if (mode == EditorMode.Read) {
                if (!preserveExistingJournal) {
                    docJournal.clear()
                }
                val session = createEditorSession(work, preloadWindow)
                val clampedInitialPage = if (session.pageCount > 0) {
                    initialPage.coerceIn(0, session.pageCount - 1)
                } else {
                    0
                }
                _editor.value = buildInitialEditorUiState(
                    doc = doc,
                    work = work,
                    workingFileOwned = workingFileOwned,
                    isEditorHydrated = false,
                    session = session,
                    mode = mode,
                    markDirty = markDirty,
                    restoredHasAutoSavedInSession = restoredHasAutoSavedInSession,
                    initialVersion = initialVersion,
                    docJournal = docJournal,
                    clampedInitialPage = clampedInitialPage,
                    restoredScrollOffset = restoredScrollOffset,
                    restoredZoom = restoredZoom,
                    restoredHorizontalScroll = restoredHorizontalScroll,
                )
                syncActiveTabSnapshotLocked(overrideDoc = doc, touchTimestamp = true)
                hydrationJob?.cancel()
                hydrationJob = viewModelScope.launch(Dispatchers.IO) {
                    if (session.pageCount > PdfDocumentSession.EAGER_PRELOAD_THRESHOLD) {
                        runSuspendCatching {
                            session.hydratePageDimensions(shouldContinue = { isActive })
                        }
                    }
                }
                return
            }

            rustBackend?.let { rb ->
                runCatching { rb.ensureSession(work) }.onFailure { error ->
                    if (error.javaClass.simpleName == "Unsupported") {
                        notify(PlainLanguageErrorMapper.mapEditorUnsupportedError(error))
                    }
                }
            }
            if (!preserveExistingJournal) {
                docJournal.clear()
                snapshotDirForDoc(doc.id).listFiles()?.forEach { it.delete() }
            }
            docJournal.setSessionContext(doc.id, work.absolutePath)
            val session = createEditorSession(work, preloadWindow)
            val clampedInitialPage = if (session.pageCount > 0) {
                initialPage.coerceIn(0, session.pageCount - 1)
            } else {
                0
            }
            val sigs = sigStore.listSignatures()
            if (session.pageCount <= 3) {
                val (textBlocks, metadata, vectorBlocks) = loadSmallDocumentEditorDataLocked(work, session.pageCount)
                _editor.value = buildInitialEditorUiState(
                    doc = doc,
                    work = work,
                    workingFileOwned = workingFileOwned,
                    isEditorHydrated = true,
                    session = session,
                    mode = mode,
                    markDirty = markDirty,
                    restoredHasAutoSavedInSession = restoredHasAutoSavedInSession,
                    initialVersion = initialVersion,
                    docJournal = docJournal,
                    clampedInitialPage = clampedInitialPage,
                    restoredScrollOffset = restoredScrollOffset,
                    restoredZoom = restoredZoom,
                    restoredHorizontalScroll = restoredHorizontalScroll,
                    textBlocks = textBlocks,
                    vectorBlocks = vectorBlocks,
                    metadata = metadata,
                    areAnnotationsHydrated = true,
                    savedSignatures = sigs,
                )
                syncActiveTabSnapshotLocked(overrideDoc = doc, touchTimestamp = true)
            } else {
                // Progressive instant open: parse the target initial page immediately so the viewer
                // renders without stalling on 50–200 page PDFs, then hydrate remaining pages in IO.
                val targetPageText = extractTextBlocksForPageUnified(work, clampedInitialPage)
                val targetPageVectors = rustBackend?.listVectorNodes(work, clampedInitialPage) ?: emptyList()
                _editor.value = buildInitialEditorUiState(
                    doc = doc,
                    work = work,
                    workingFileOwned = workingFileOwned,
                    isEditorHydrated = false,
                    session = session,
                    mode = mode,
                    markDirty = markDirty,
                    restoredHasAutoSavedInSession = restoredHasAutoSavedInSession,
                    initialVersion = initialVersion,
                    docJournal = docJournal,
                    clampedInitialPage = clampedInitialPage,
                    restoredScrollOffset = restoredScrollOffset,
                    restoredZoom = restoredZoom,
                    restoredHorizontalScroll = restoredHorizontalScroll,
                    textBlocks = targetPageText,
                    vectorBlocks = targetPageVectors,
                    savedSignatures = sigs,
                )
                syncActiveTabSnapshotLocked(overrideDoc = doc, touchTimestamp = true)
                launchBackgroundEditorHydrationLocked(
                    docId = doc.id,
                    work = work,
                    session = session,
                    expectedVersion = initialVersion,
                    initialPage = clampedInitialPage,
                    initialPageText = targetPageText,
                    initialPageVectors = targetPageVectors,
                )
            }
        }.onFailure { error ->
            if (workingFileOwned && work != doc.file) {
                runCatching { work.delete() }
            }
            android.util.Log.e("AppViewModel", "Failed to open document ${doc.id}", error)
            _editor.value = EditorUiState(
                doc = doc,
                mode = mode,
                isLoading = false,
                openTabs = openTabSnapshots.values.toList(),
                error = com.mattar.app.features.viewer.ViewerErrorMapper.mapThrowable(
                    error,
                    com.mattar.app.features.viewer.ViewerErrorCode.DOCUMENT_OPEN_FAILED,
                ).message.asString(app),
            )
        }
    }

    private fun buildInitialEditorUiState(
        doc: PdfDocument,
        work: File,
        workingFileOwned: Boolean,
        isEditorHydrated: Boolean,
        session: PdfDocumentSession,
        mode: EditorMode,
        markDirty: Boolean,
        restoredHasAutoSavedInSession: Boolean,
        initialVersion: Int,
        docJournal: CommandUndoRedoJournal,
        clampedInitialPage: Int,
        restoredScrollOffset: Int,
        restoredZoom: Float,
        restoredHorizontalScroll: Int,
        textBlocks: List<PdfTextBlock> = emptyList(),
        vectorBlocks: List<PdfVectorBlock> = emptyList(),
        metadata: EditorMetadataSnapshot? = null,
        areAnnotationsHydrated: Boolean = false,
        savedSignatures: List<SavedSignature> = emptyList(),
    ): EditorUiState = EditorUiState(
        doc = doc,
        workingFile = work,
        workingFileOwned = workingFileOwned,
        isEditorHydrated = isEditorHydrated,
        session = session,
        pageCount = session.pageCount,
        textBlocks = textBlocks,
        imageBlocks = metadata?.imageBlocks ?: emptyList(),
        inkAnnotations = metadata?.inkAnnotations ?: emptyList(),
        shapeAnnotations = metadata?.shapeAnnotations ?: emptyList(),
        stampAnnotations = metadata?.stampAnnotations ?: emptyList(),
        noteAnnotations = metadata?.noteAnnotations ?: emptyList(),
        markupAnnotations = metadata?.markupAnnotations ?: emptyList(),
        freeTextAnnotations = metadata?.freeTextAnnotations ?: emptyList(),
        formFields = metadata?.formFields ?: emptyList(),
        trackedFormMarks = metadata?.trackedFormMarks ?: emptyList(),
        vectorBlocks = vectorBlocks,
        outlineItems = metadata?.outlineItems ?: emptyList(),
        areAnnotationsHydrated = areAnnotationsHydrated,
        documentMetadata = metadata?.documentMetadata,
        savedSignatures = savedSignatures,
        mode = mode,
        dirty = markDirty,
        hasAutoSavedInSession = restoredHasAutoSavedInSession,
        version = initialVersion,
        canUndo = docJournal.canUndo,
        canRedo = docJournal.canRedo,
        isLoading = false,
        requiresPassword = false,
        passwordError = null,
        isUnlocking = false,
        initialPage = clampedInitialPage,
        restoredScrollOffset = restoredScrollOffset,
        restoredZoom = restoredZoom,
        restoredHorizontalScroll = restoredHorizontalScroll,
        openTabs = openTabSnapshots.values.toList(),
    )

    private data class FullEditorHydrationData(
        val textBlocks: List<PdfTextBlock>,
        val metadata: EditorMetadataSnapshot,
        val vectorBlocks: List<PdfVectorBlock>,
    )

    private fun loadSmallDocumentEditorDataLocked(
        work: File,
        pageCount: Int,
    ): FullEditorHydrationData {
        val vectorBlocks = (0 until pageCount).flatMap { pageIndex ->
            rustBackend?.listVectorNodes(work, pageIndex) ?: emptyList()
        }
        val textBlocks = extractTextBlocksUnified(work)
        val metadata = metadataLoader.load(work)
        return FullEditorHydrationData(
            textBlocks = textBlocks,
            metadata = metadata,
            vectorBlocks = vectorBlocks,
        )
    }

    private fun launchBackgroundEditorHydrationLocked(
        docId: String,
        work: File,
        session: PdfDocumentSession,
        expectedVersion: Int,
        initialPage: Int,
        initialPageText: List<PdfTextBlock>? = null,
        initialPageVectors: List<PdfVectorBlock>? = null,
    ) {
        hydrationJob?.cancel()
        val job = viewModelScope.launch(
            context = Dispatchers.IO,
            start = kotlinx.coroutines.CoroutineStart.LAZY,
        ) {
            runCatching {
                session.hydratePageDimensions(shouldContinue = { isActive })
                ensureActive()
                val allText = (0 until session.pageCount).flatMap { pageIndex ->
                    ensureActive()
                    if (pageIndex == initialPage && initialPageText != null) {
                        initialPageText
                    } else {
                        extractTextBlocksForPageUnified(work, pageIndex)
                    }
                }
                ensureActive()
                val metadata = metadataLoader.load(work)
                val allVectors = (0 until session.pageCount).flatMap { pageIndex ->
                    ensureActive()
                    if (pageIndex == initialPage && initialPageVectors != null) {
                        initialPageVectors
                    } else {
                        rustBackend?.listVectorNodes(work, pageIndex) ?: emptyList()
                    }
                }
                synchronized(lock) {
                    val cur = _editor.value
                    if (cur.doc?.id == docId && cur.workingFile == work && cur.version == expectedVersion) {
                        _editor.value = cur.copy(
                            isEditorHydrated = true,
                            isAnnotationsLoading = false,
                            areAnnotationsHydrated = true,
                            textBlocks = allText,
                            imageBlocks = metadata.imageBlocks,
                            inkAnnotations = metadata.inkAnnotations,
                            shapeAnnotations = metadata.shapeAnnotations,
                            stampAnnotations = metadata.stampAnnotations,
                            noteAnnotations = metadata.noteAnnotations,
                            markupAnnotations = metadata.markupAnnotations,
                            freeTextAnnotations = metadata.freeTextAnnotations,
                            formFields = metadata.formFields,
                            trackedFormMarks = metadata.trackedFormMarks,
                            vectorBlocks = allVectors,
                            outlineItems = metadata.outlineItems,
                            documentMetadata = metadata.documentMetadata,
                        )
                        seedLinkIndex(docId, expectedVersion, metadata.linkAnnotations)
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }
        }
        hydrationJob = job
        job.start()
    }

    /**
     * Idempotent promotion helper that converts a Read-only session into an owned,
     * editable working-file session with Rust backend initialization and progressive hydration.
     * Must be called while holding [lock].
     */
    private fun ensureEditableSessionLocked(
        currentPage: Int? = null,
        launchHydration: Boolean = true,
    ): File? {
        val state = _editor.value
        val doc = state.doc ?: return null
        val session = state.session ?: return null

        val work: File = if (!state.workingFileOwned || state.workingFile == null || state.workingFile == doc.file) {
            val candidate = File(workDir, "${doc.id}_${UUID.randomUUID()}.pdf")
            val copied = runCatching {
                doc.file.copyTo(candidate, overwrite = true)
                true
            }.getOrDefault(false)
            if (!copied) {
                runCatching { candidate.delete() }
                return null
            }
            val docJournal = undoJournalForDoc(doc.id)
            docJournal.clear()
            redactedDocIds.remove(doc.id)
            docJournal.setSessionContext(doc.id, candidate.absolutePath)
            snapshotDirForDoc(doc.id).listFiles()?.forEach { runCatching { it.delete() } }
            _editor.value = _editor.value.copy(
                workingFile = candidate,
                workingFileOwned = true,
            )
            syncActiveTabSnapshotLocked()
            candidate
        } else {
            state.workingFile
        }

        val active = _editor.value
        if (!active.isEditorHydrated) {
            rustBackend?.let { rb ->
                runCatching { rb.ensureSession(work) }.onFailure { error ->
                    if (error.javaClass.simpleName == "Unsupported") {
                        notify(PlainLanguageErrorMapper.mapEditorUnsupportedError(error))
                    }
                }
            }
            val sigs = sigStore.listSignatures()
            if (launchHydration) {
                val targetPage = if (session.pageCount > 0) {
                    (currentPage ?: active.initialPage).coerceIn(0, session.pageCount - 1)
                } else {
                    0
                }
                if (session.pageCount <= 3) {
                    val (textBlocks, metadata, vectorBlocks) = loadSmallDocumentEditorDataLocked(work, session.pageCount)
                    _editor.value = _editor.value.copy(
                        isEditorHydrated = true,
                        isAnnotationsLoading = false,
                        areAnnotationsHydrated = true,
                        textBlocks = textBlocks,
                        imageBlocks = metadata.imageBlocks,
                        inkAnnotations = metadata.inkAnnotations,
                        shapeAnnotations = metadata.shapeAnnotations,
                        stampAnnotations = metadata.stampAnnotations,
                        noteAnnotations = metadata.noteAnnotations,
                        markupAnnotations = metadata.markupAnnotations,
                        freeTextAnnotations = metadata.freeTextAnnotations,
                        formFields = metadata.formFields,
                        trackedFormMarks = metadata.trackedFormMarks,
                        vectorBlocks = vectorBlocks,
                        outlineItems = metadata.outlineItems,
                        documentMetadata = metadata.documentMetadata,
                        savedSignatures = sigs,
                    )
                } else {
                    val targetPageText = extractTextBlocksForPageUnified(work, targetPage)
                    val targetPageVectors = rustBackend?.listVectorNodes(work, targetPage) ?: emptyList()
                    val expectedVersion = _editor.value.version
                    _editor.value = _editor.value.copy(
                        textBlocks = targetPageText,
                        vectorBlocks = targetPageVectors,
                        savedSignatures = sigs,
                    )
                    launchBackgroundEditorHydrationLocked(
                        docId = doc.id,
                        work = work,
                        session = session,
                        expectedVersion = expectedVersion,
                        initialPage = targetPage,
                        initialPageText = targetPageText,
                        initialPageVectors = targetPageVectors,
                    )
                }
            } else {
                _editor.value = _editor.value.copy(savedSignatures = sigs)
            }
        }
        return work
    }

    /** Loads the PDF outline asynchronously without blocking document open or running full editor hydration. */
    fun ensureOutlineLoaded() {
        val snapshot = _editor.value
        if (snapshot.isEditorHydrated || snapshot.outlineItems.isNotEmpty() || snapshot.isOutlineLoading) return
        val docId = snapshot.doc?.id ?: return
        val sourceFile = (snapshot.workingFile ?: snapshot.doc.file).takeIf { it.exists() } ?: return
        _editor.update { cur ->
            if (cur.doc?.id == docId) cur.copy(isOutlineLoading = true) else cur
        }
        viewModelScope.launch(Dispatchers.IO) {
            val items = runSuspendCatching { metadataLoader.loadOutline(sourceFile) }.getOrDefault(emptyList())
            synchronized(lock) {
                val cur = _editor.value
                if (cur.doc?.id == docId) {
                    _editor.value = cur.copy(
                        outlineItems = if (cur.outlineItems.isEmpty()) items else cur.outlineItems,
                        isOutlineLoading = false,
                    )
                }
            }
        }
    }

    /** Loads PDF document properties metadata on demand in Read mode without running full editor hydration. */
    fun ensureDocumentMetadataLoaded() {
        val snapshot = _editor.value
        if (snapshot.isEditorHydrated || snapshot.documentMetadata != null) return
        val docId = snapshot.doc?.id ?: return
        val sourceFile = (snapshot.workingFile ?: snapshot.doc.file).takeIf { it.exists() } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val meta = metadataLoader.loadDocumentMetadata(sourceFile)
            synchronized(lock) {
                val cur = _editor.value
                if (cur.doc?.id == docId && cur.documentMetadata == null) {
                    _editor.value = cur.copy(documentMetadata = meta)
                }
            }
        }
    }

    /** Loads all annotation domains on demand in Read mode without running full editor hydration. */
    fun ensureAnnotationsLoaded() {
        val snapshot = _editor.value
        if (snapshot.isEditorHydrated || snapshot.areAnnotationsHydrated || snapshot.isAnnotationsLoading) return
        val docId = snapshot.doc?.id ?: return
        val expectedVersion = snapshot.version
        val sourceFile = (snapshot.workingFile ?: snapshot.doc.file).takeIf { it.exists() } ?: return
        _editor.update { cur ->
            if (cur.doc?.id == docId && cur.version == expectedVersion) {
                cur.copy(isAnnotationsLoading = true)
            } else {
                cur
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = runSuspendCatching { metadataLoader.loadAnnotations(sourceFile) }
                .getOrDefault(com.mattar.app.pdf.AnnotationMetadataSnapshot())
            synchronized(lock) {
                val cur = _editor.value
                if (cur.doc?.id == docId && cur.version == expectedVersion) {
                    if (!cur.isEditorHydrated) {
                        _editor.value = cur.copy(
                            inkAnnotations = loaded.inkAnnotations,
                            shapeAnnotations = loaded.shapeAnnotations,
                            stampAnnotations = loaded.stampAnnotations,
                            noteAnnotations = loaded.noteAnnotations,
                            markupAnnotations = loaded.markupAnnotations,
                            freeTextAnnotations = loaded.freeTextAnnotations,
                            isAnnotationsLoading = false,
                            areAnnotationsHydrated = true,
                        )
                    } else if (cur.isAnnotationsLoading) {
                        _editor.value = cur.copy(
                            isAnnotationsLoading = false,
                            areAnnotationsHydrated = true,
                        )
                    }
                } else if (cur.doc?.id == docId && cur.isAnnotationsLoading) {
                    _editor.value = cur.copy(isAnnotationsLoading = false)
                }
            }
        }
    }

    /** Loads text blocks for a single page on demand (e.g. Read-mode long-press text selection). */
    suspend fun loadTextBlocksForPageIfNeeded(pageIndex: Int): List<PdfTextBlock> = withContext(Dispatchers.IO) {
        val snapshot = _editor.value
        val existing = snapshot.textBlocks.filter { it.pageIndex == pageIndex }
        if (existing.isNotEmpty() || snapshot.isEditorHydrated) return@withContext existing
        val docId = snapshot.doc?.id ?: return@withContext emptyList()
        val expectedVersion = snapshot.version
        val sourceFile = (snapshot.workingFile ?: snapshot.doc.file).takeIf { it.exists() } ?: return@withContext emptyList()
        val loaded = extractTextBlocksForPageUnified(sourceFile, pageIndex)
        if (loaded.isNotEmpty()) {
            synchronized(lock) {
                val cur = _editor.value
                if (cur.doc?.id == docId && cur.version == expectedVersion && cur.textBlocks.none { it.pageIndex == pageIndex }) {
                    _editor.value = cur.copy(
                        textBlocks = splicePageItems(cur.textBlocks, loaded, setOf(pageIndex)) { it.pageIndex },
                    )
                }
            }
        }
        loaded
    }

    fun closeEditor(
        flushAutoSave: Boolean = true,
        discardDirty: Boolean = false,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val autoSaveOn = prefsStore.profile.value.autoSaveEnabled
            val activeId = synchronized(lock) { _editor.value.doc?.id }
            if (activeId != null) {
                if (flushAutoSave && !discardDirty && autoSaveOn && _editor.value.dirty) {
                    val activeSave = saveActiveEditorOffLockAwait(silent = true)
                    if (!activeSave.savedLocally) {
                        synchronized(lock) { publishOpenTabsLocked() }
                        return@launch
                    }
                }
                val activeMutex = saveMutexForDoc(activeId)
                try {
                    activeMutex.withLock {
                        synchronized(lock) {
                            if (_editor.value.doc?.id == activeId) {
                                closeEditorInternal(discardDirty = discardDirty)
                                openTabSnapshots.remove(activeId)
                                tabViewportStates.remove(activeId)
                            }
                        }
                    }
                } finally {
                    cleanupIdleSaveMutex(activeId, activeMutex)
                }
            } else {
                synchronized(lock) {
                    closeEditorInternal(discardDirty = discardDirty)
                }
            }

            // Clean up parked tabs when leaving the viewer; never delete dirty parked tabs if auto-save fails or is bypassed.
            val parkedIds = synchronized(lock) { openTabSnapshots.keys.toList() }
            for (parkedId in parkedIds) {
                val parkedDirty = synchronized(lock) { openTabSnapshots[parkedId]?.dirty == true }
                if (parkedDirty && !discardDirty && flushAutoSave && autoSaveOn) {
                    val saved = saveTabOffLockAwait(parkedId, silent = true)
                    if (!saved.savedLocally) {
                        continue
                    }
                }
                val tabMutex = saveMutexForDoc(parkedId)
                try {
                    tabMutex.withLock {
                        synchronized(lock) {
                            val tab = openTabSnapshots[parkedId] ?: return@synchronized
                            val stillDirty = tab.dirty
                            if (stillDirty && !discardDirty && flushAutoSave && autoSaveOn) {
                                return@synchronized
                            }
                            openTabSnapshots.remove(parkedId)
                            tabViewportStates.remove(parkedId)
                            val work = tab.workingFile
                            val canDeleteWork = (!stillDirty || discardDirty) &&
                                tab.workingFileOwned &&
                                work != null &&
                                work != tab.doc.file
                            if (canDeleteWork) {
                                work?.let { runCatching { it.delete() } }
                            }
                            if (!stillDirty || discardDirty) {
                                clearDocUndoJournalLocked(parkedId)
                            }
                        }
                    }
                } finally {
                    cleanupIdleSaveMutex(parkedId, tabMutex)
                }
            }

            synchronized(lock) {
                if (openTabSnapshots.isEmpty()) {
                    _editor.value = EditorUiState()
                    publishOpenTabsLocked()
                } else {
                    val nextTab = openTabSnapshots.values.maxByOrNull { it.lastAccessedMs }
                    if (nextTab != null) {
                        hydrateTabSnapshotLocked(nextTab)
                    } else {
                        publishOpenTabsLocked()
                    }
                }
            }
            if (activeId != null && store.markDocumentOpened(activeId) != null) {
                _documents.value = store.documentsFlow.value
            }
        }
    }

    /**
     * Discards uncommitted working-file edits and reloads the document in [EditorMode.Read]
     * without leaving the viewer.
     */
    suspend fun discardChangesToReadModeAwait(currentPage: Int = 0): Boolean = withContext(Dispatchers.IO) {
        autoSaveJob?.cancel()
        autoSaveJob = null
        val targetDocId = synchronized(lock) { _editor.value.doc?.id } ?: return@withContext false
        val docMutex = saveMutexForDoc(targetDocId)
        docMutex.withLock {
            synchronized(lock) {
                val current = _editor.value
                val doc = current.doc ?: return@synchronized false
                val targetPage = currentPage.coerceAtLeast(0)
                val nextVersion = current.version + 1
                val isProtected = doc.isEncrypted || PdfPasswordHelper.isPasswordProtected(doc.file)
                if (isProtected) {
                    val cachedPassword = sessionPasswords[doc.id] ?: return@synchronized false
                    val work = File(workDir, "${doc.id}_${UUID.randomUUID()}.pdf")
                    val effectiveDoc = when (val decryptResult = PdfPasswordHelper.decryptToFile(doc.file, work, cachedPassword)) {
                        is PdfDecryptResult.Success -> {
                            sessionEncryptionPolicies[doc.id] = decryptResult.encryptionConfig
                            doc
                        }
                        else -> {
                            runSuspendCatching { work.delete() }
                            return@synchronized false
                        }
                    }
                    closeEditorInternal(discardDirty = true)
                    openUnlockedWorkingFileLocked(
                        doc = effectiveDoc,
                        mode = EditorMode.Read,
                        work = work,
                        initialPage = targetPage,
                        markDirty = false,
                        initialVersion = nextVersion,
                        workingFileOwned = true,
                    )
                } else {
                    if (!doc.file.exists()) return@synchronized false
                    closeEditorInternal(discardDirty = true)
                    openUnlockedWorkingFileLocked(
                        doc = doc,
                        mode = EditorMode.Read,
                        work = doc.file,
                        initialPage = targetPage,
                        markDirty = false,
                        initialVersion = nextVersion,
                        workingFileOwned = false,
                    )
                }
                true
            }
        }
    }

    private fun closeEditorInternal(
        discardDirty: Boolean = false,
    ): Boolean {
        // Opening a document can beat deferred startup. Capture the previous session
        // before this editor resets the shared journal, even if doc is already published.
        checkCrashRecoveryOnStartup()
        autoSaveJob?.cancel()
        autoSaveJob = null
        val preserveDirtyWork = !discardDirty && _editor.value.dirty
        clearPageTextCache()
        clearLinkIndex()
        hydrationJob?.cancel()
        hydrationJob = null
        rustBackend?.resetSession()
        val oldSession = _editor.value.session
        val oldWork = _editor.value.workingFile
        val currentDocFile = _editor.value.doc?.file
        val shouldDeleteWork = !preserveDirtyWork && _editor.value.workingFileOwned && oldWork != null && oldWork != currentDocFile
        if (!preserveDirtyWork) {
            val closingDocId = _editor.value.doc?.id
            if (closingDocId != null) {
                clearDocUndoJournalLocked(closingDocId)
            } else {
                legacyUndoJournal.clear()
                snapshotDir.listFiles()?.forEach { runCatching { if (!it.isDirectory) it.delete() } }
            }
        }
        if (oldSession != null) {
            _editor.value = _editor.value.copy(session = null)
            runCatching { oldSession.close() }
        }
        if (shouldDeleteWork) {
            oldWork?.let { runCatching { it.delete() } }
        }
        return true
    }

    fun setMode(mode: EditorMode, currentPage: Int? = null) {
        exitReflowLayoutIfNeeded(mode)
        _editor.value = _editor.value.copy(mode = mode)
        synchronized(lock) {
            syncActiveTabSnapshotLocked()
        }
        if (mode != EditorMode.Read) {
            viewModelScope.launch(Dispatchers.IO) {
                synchronized(lock) {
                    val cur = _editor.value
                    if (cur.mode != EditorMode.Read && cur.doc != null && (!cur.workingFileOwned || !cur.isEditorHydrated)) {
                        ensureEditableSessionLocked(currentPage = currentPage, launchHydration = true)
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Editing
    // ---------------------------------------------------------------------------------------------

    /** Moves a text box by a page-point offset, keeping its font and style. */
    suspend fun moveTextBlockAwait(block: PdfTextBlock, dxPt: Float, dyPt: Float): Boolean = withContext(Dispatchers.IO) {
        var outcome: com.mattar.app.pdf.TextEditOutcome? = null
        mutate(
            "Text moved",
            editedPageIndex = block.pageIndex,
            isTextOnly = true,
            silentSuccess = true,
            successMessage = { outcome?.userMessage ?: "" },
            failureMessage = { outcome?.userMessage ?: "That text couldn't be moved" },
        ) { work ->
            val rb = rustBackend
            if (rb == null) {
                outcome = com.mattar.app.pdf.TextEditOutcome.Unsupported(
                    com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.EDITING_UNAVAILABLE,
                    ).message.asString(app),
                )
                false
            } else if (rb.moveTextBlock(work, block, dxPt, dyPt)) {
                outcome = com.mattar.app.pdf.TextEditOutcome.Applied()
                true
            } else {
                outcome = com.mattar.app.pdf.TextEditOutcome.Failed("That text couldn't be moved")
                false
            }
        }
    }

    /** Reflows a text box to a new width in page points. */
    suspend fun resizeTextBlockWidthAwait(
        block: PdfTextBlock,
        newWidthPt: Float,
        deltaXPt: Float = 0f,
    ): Boolean = withContext(Dispatchers.IO) {
        val rb = rustBackend
        if (rb == null) {
            notify(
                com.mattar.app.features.viewer.ViewerErrorMapper.map(
                    com.mattar.app.features.viewer.ViewerErrorCode.EDITING_UNAVAILABLE,
                ).message,
            )
            return@withContext false
        }
        var outcome: com.mattar.app.pdf.TextEditOutcome? = null
        mutate(
            "Text box resized",
            editedPageIndex = block.pageIndex,
            isTextOnly = true,
            silentSuccess = true,
            successMessage = { outcome?.userMessage ?: "" },
            failureMessage = { outcome?.userMessage ?: "Couldn't resize text box without overlapping nearby content" },
        ) { work ->
            val result = rb.resizeTextBoxWidthOutcome(work, block, newWidthPt, deltaXPt)
            outcome = result
            result.applied
        }
    }

    /** Rotates a text box by [deltaDegrees] counter-clockwise. */
    suspend fun rotateTextBlockAwait(block: PdfTextBlock, deltaDegrees: Float): Boolean = withContext(Dispatchers.IO) {
        val rb = rustBackend
        if (rb == null) {
            notify(
                com.mattar.app.features.viewer.ViewerErrorMapper.map(
                    com.mattar.app.features.viewer.ViewerErrorCode.EDITING_UNAVAILABLE,
                ).message,
            )
            return@withContext false
        }
        var outcome: com.mattar.app.pdf.TextEditOutcome? = null
        mutate(
            "Text rotated",
            editedPageIndex = block.pageIndex,
            isTextOnly = true,
            silentSuccess = true,
            successMessage = { outcome?.userMessage ?: "Text rotated" },
            failureMessage = { outcome?.userMessage ?: app.getString(R.string.vm_rotate_text_failed) },
        ) { work ->
            val result = rb.rotateTextBlockOutcome(work, block, deltaDegrees)
            outcome = result
            result.applied
        }
    }

    fun deleteTextBlock(block: PdfTextBlock) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate("Text deleted", editedPageIndex = block.pageIndex, isTextOnly = true, silentSuccess = true) { work ->
                rustBackend?.deleteTextBlock(work, block) == true
            }
        }
    }

    /** Recolors a vector node's fill / stroke / stroke width and persists the mutation. */
    fun recolorVector(block: PdfVectorBlock, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Vector recolored",
                editedPageIndex = block.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.VECTORS),
                silentSuccess = true,
            ) { work ->
                rustBackend?.recolorVectorNode(work, block.pageIndex, block.id, fillArgb, strokeArgb, strokeWidthPt) == true
            }
        }
    }

    /** Moves a vector node by a page-point offset. */
    fun moveVector(block: PdfVectorBlock, deltaXPt: Float, deltaYPt: Float) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Vector moved",
                editedPageIndex = block.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.VECTORS),
                silentSuccess = true,
            ) { work ->
                rustBackend?.moveVectorNode(work, block.pageIndex, block.id, deltaXPt, deltaYPt) == true
            }
        }
    }

    /** Deletes a vector node from the page. */
    fun deleteVector(block: PdfVectorBlock) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Vector deleted",
                editedPageIndex = block.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.VECTORS),
                silentSuccess = true,
            ) { work ->
                rustBackend?.deleteVectorNode(work, block.pageIndex, block.id) == true
            }
        }
    }

    /**
     * Awaited variant used by the on-canvas editor. It carries every formatting attribute so
     * the original font, size, alignment, weight and decoration survive the edit.
     */
    suspend fun applyTextEditAwait(
        block: PdfTextBlock,
        newText: String,
        fontScale: Float,
        color: Int,
        alignment: com.mattar.app.model.TextAlignment,
        bold: Boolean,
        italic: Boolean,
        underline: Boolean,
        fontNameOverride: String?,
        strikethrough: Boolean = false,
        highlightColor: Int? = null,
        letterSpacingPt: Float = 0f,
        lineSpacingScale: Float = 1.25f,
        selectionRange: IntRange? = null,
        inlineStyleOps: List<InlineStyleOp> = emptyList(),
    ): Boolean = withContext(Dispatchers.IO) {
        var outcome: com.mattar.app.pdf.TextEditOutcome? = null
        mutate(
            "Text updated",
            editedPageIndex = block.pageIndex,
            isTextOnly = true,
            silentSuccess = true,
            // Only notify if the engine reports an important caveat (e.g. font substitution).
            successMessage = { outcome?.userMessage ?: "" },
            failureMessage = { outcome?.userMessage ?: "That edit couldn't be applied" },
        ) { work ->
            val request = com.mattar.app.pdf.TextEditRequest(
                block = block,
                text = newText,
                fontScale = fontScale,
                color = color,
                alignment = alignment,
                bold = bold,
                italic = italic,
                underline = underline,
                fontName = fontNameOverride,
                strikethrough = strikethrough,
                highlightColor = highlightColor,
                // The format bar sources its state from the block's own formatting, so a null
                // highlight on a highlighted block means the user picked "None", not "unchanged".
                clearHighlight = highlightColor == null && block.highlightColorArgb != null,
                letterSpacingPt = letterSpacingPt,
                lineSpacingScale = lineSpacingScale,
                selectionRange = selectionRange,
                inlineStyleOps = inlineStyleOps,
            )
            val rb = rustBackend
            val result = rb?.commitTextEdit(work, request)
                ?: com.mattar.app.pdf.TextEditOutcome.Unsupported(
                    com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.EDITING_UNAVAILABLE,
                    ).message.asString(app),
                )
            result.also { outcome = it }.applied
        }
    }

    /** Persists the isolated Rust draft that produced the live bitmap. */
    suspend fun applyCompiledTextEditAwait(
        block: PdfTextBlock,
        sourceFile: File,
        payload: com.mattar.app.pdf.scene.CompiledSavePayload,
        baseRevisionStamp: com.mattar.app.pdf.scene.BaseRevisionFileStamp,
    ): Boolean = withContext(Dispatchers.IO) {
        var failure: String? = null
        mutate(
            "Text updated",
            editedPageIndex = block.pageIndex,
            isTextOnly = true,
            silentSuccess = true,
            failureMessage = { failure ?: app.getString(R.string.vm_save_live_text_failed) },
        ) { work ->
            if (work != sourceFile) {
                failure = "The document changed while editing. Reopen the text to try again."
                return@mutate false
            }
            val outcome = rustBackend?.commitCompiledTextRevision(work, payload, baseRevisionStamp)
            failure = outcome?.userMessage
            outcome?.applied == true
        }
    }

    private fun buildAddTextRequest(
        pageIndex: Int,
        text: String,
        x: Float,
        y: Float,
        width: Float,
        fontSize: Float,
        color: Int,
        fontName: String,
        alignment: com.mattar.app.model.TextAlignment,
        bold: Boolean,
        italic: Boolean,
        underline: Boolean,
        strikethrough: Boolean,
        highlightColor: Int?,
        letterSpacingPt: Float,
        lineSpacingScale: Float,
    ) = com.mattar.app.pdf.AddTextRequest(
        pageIndex = pageIndex,
        text = text,
        xPt = x,
        yPt = y,
        widthPt = width,
        fontSizePt = fontSize,
        colorArgb = color,
        fontFamily = fontName,
        alignment = alignment,
        bold = bold,
        italic = italic,
        underline = underline,
        strikethrough = strikethrough,
        highlightColorArgb = highlightColor,
        letterSpacingPt = letterSpacingPt,
        lineSpacingScale = lineSpacingScale,
    )

    /** Awaited insert used by the live on-canvas text box so its success flag is truthful. */
    suspend fun addTextAwait(
        pageIndex: Int,
        text: String,
        x: Float,
        y: Float,
        width: Float,
        fontSize: Float,
        color: Int,
        fontName: String = "Helvetica",
        alignment: com.mattar.app.model.TextAlignment = com.mattar.app.model.TextAlignment.Left,
        bold: Boolean = false,
        italic: Boolean = false,
        underline: Boolean = false,
        strikethrough: Boolean = false,
        highlightColor: Int? = null,
        letterSpacingPt: Float = 0f,
        lineSpacingScale: Float = 1.25f,
    ): Boolean = withContext(Dispatchers.IO) {
        val req = buildAddTextRequest(
            pageIndex, text, x, y, width, fontSize, color, fontName, alignment,
            bold, italic, underline, strikethrough, highlightColor, letterSpacingPt, lineSpacingScale,
        )
        var outcome: com.mattar.app.pdf.TextEditOutcome? = null
        mutate(
            "Text added",
            editedPageIndex = pageIndex,
            isTextOnly = true,
            silentSuccess = true,
            failureMessage = { outcome?.userMessage ?: "Couldn't add the text" },
        ) { work ->
            outcome = rustBackend?.addTextOutcome(work, req)
                ?: com.mattar.app.pdf.TextEditOutcome.Unsupported(
                    com.mattar.app.features.viewer.ViewerErrorMapper.map(
                        com.mattar.app.features.viewer.ViewerErrorCode.EDITING_UNAVAILABLE,
                    ).message.asString(app),
                )
            outcome.applied
        }
    }

    fun moveImage(block: PdfImageBlock, deltaXPt: Float, deltaYPt: Float) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Image moved",
                editedPageIndex = block.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.IMAGES),
                silentSuccess = true,
            ) { work -> engine.moveImage(work, block, deltaXPt, deltaYPt) }
        }
    }

    fun resizeImage(block: PdfImageBlock, newX: Float, newY: Float, newWidth: Float, newHeight: Float) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Image resized",
                editedPageIndex = block.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.IMAGES),
                silentSuccess = true,
            ) { work ->
                engine.resizeImage(work, block, newX, newY, newWidth, newHeight)
            }
        }
    }

    fun rotateImage(block: PdfImageBlock, deltaDegrees: Float) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Image rotated",
                editedPageIndex = block.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.IMAGES),
                silentSuccess = true,
            ) { work ->
                engine.rotateImage(work, block, deltaDegrees)
            }
        }
    }

    fun flipImage(block: PdfImageBlock, horizontal: Boolean, vertical: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Image flipped",
                editedPageIndex = block.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.IMAGES),
                silentSuccess = true,
            ) { work ->
                engine.flipImage(work, block, horizontal, vertical)
            }
        }
    }

    fun cropImage(block: PdfImageBlock, cropX: Float, cropY: Float, cropWidth: Float, cropHeight: Float) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Image cropped",
                editedPageIndex = block.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.IMAGES),
                silentSuccess = true,
            ) { work ->
                engine.cropImage(work, block, cropX, cropY, cropWidth, cropHeight)
            }
        }
    }

    fun deleteImage(block: PdfImageBlock) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Image deleted",
                editedPageIndex = block.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.IMAGES),
                silentSuccess = true,
            ) { work -> engine.deleteImage(work, block) }
        }
    }

    fun replaceImage(block: PdfImageBlock, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val bitmap = store.decodeBitmapFromUri(uri)
            if (bitmap == null) {
                notify(UiText.StringResource(R.string.vm_read_image_failed))
                return@launch
            }
            mutate(
                "Image replaced",
                editedPageIndex = block.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.IMAGES),
                silentSuccess = true,
            ) { work -> engine.replaceImage(work, block, bitmap) }
            bitmap.recycle()
        }
    }

    fun addImage(
        pageIndex: Int,
        uri: Uri,
        centerX: Float,
        centerY: Float,
        maxWidth: Float,
        onFailed: (() -> Unit)? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val bitmap = store.decodeBitmapFromUri(uri)
            if (bitmap == null) {
                notify(UiText.StringResource(R.string.vm_read_image_failed))
                withContext(Dispatchers.Main) { onFailed?.invoke() }
                return@launch
            }
            val aspect = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
            val width = maxWidth.coerceAtLeast(24f)
            val height = (width / aspect).coerceAtLeast(24f)
            val x = centerX - width / 2f
            val y = centerY - height / 2f
            val ok = mutate(
                "Image added",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.IMAGES),
                silentSuccess = true,
            ) { work -> engine.addImage(work, pageIndex, bitmap, x, y, width, height) }
            bitmap.recycle()
            if (!ok) {
                withContext(Dispatchers.Main) { onFailed?.invoke() }
            }
        }
    }

    fun rotatePage(pageIndex: Int, deltaDegrees: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Page rotated",
                editedPageIndex = pageIndex,
                affectedDomains = EditorRefreshDomain.ALL,
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Edit,
            ) { work -> engine.rotatePage(work, pageIndex, deltaDegrees) }
        }
    }

    fun rotatePages(pageIndices: Set<Int>, deltaDegrees: Int) {
        if (pageIndices.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Pages rotated",
                editedPages = pageIndices,
                affectedDomains = EditorRefreshDomain.ALL,
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Edit,
            ) { work -> engine.rotatePages(work, pageIndices, deltaDegrees) }
        }
    }

    fun deletePage(pageIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = mutate(
                "Page deleted",
                promoteReadModeTo = EditorMode.Edit,
            ) { work -> engine.deletePage(work, pageIndex) }
            if (ok) {
                remapActiveDocBookmarks { docId -> store.remapBookmarksOnPagesDeleted(docId, setOf(pageIndex)) }
            }
        }
    }

    fun deletePages(pageIndices: Set<Int>) {
        if (pageIndices.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val ok = mutate(
                "Pages deleted",
                promoteReadModeTo = EditorMode.Edit,
            ) { work -> engine.deletePages(work, pageIndices) }
            if (ok) {
                remapActiveDocBookmarks { docId -> store.remapBookmarksOnPagesDeleted(docId, pageIndices) }
            }
        }
    }

    fun movePage(from: Int, to: Int) {
        if (from == to) return
        viewModelScope.launch(Dispatchers.IO) {
            val ok = mutate(
                "Page moved",
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Edit,
            ) { work ->
                val count = _editor.value.pageCount
                if (from !in 0 until count || to !in 0 until count) return@mutate false
                val order = (0 until count).toMutableList()
                val page = order.removeAt(from)
                order.add(to, page)
                engine.reorderPages(work, order)
            }
            if (ok) {
                remapActiveDocBookmarks { docId -> store.remapBookmarksOnPageMove(docId, from, to) }
            }
        }
    }

    private fun remapActiveDocBookmarks(remap: (String) -> PdfDocument?) {
        val docId = _editor.value.doc?.id ?: return
        val updated = remap(docId) ?: return
        synchronized(lock) {
            if (_editor.value.doc?.id == docId) {
                _editor.value = _editor.value.copy(doc = updated)
            }
        }
        _documents.value = store.documentsFlow.value
    }

    fun addBookmark(pageIndex: Int, title: String) {
        val docId = _editor.value.doc?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = store.addBookmark(docId, pageIndex, title) ?: return@launch
            synchronized(lock) {
                if (_editor.value.doc?.id == docId) {
                    _editor.value = _editor.value.copy(doc = updated)
                }
            }
            _documents.value = store.documentsFlow.value
            notify(UiText.StringResource(R.string.vm_bookmark_added_for_page, pageIndex + 1))
        }
    }

    fun renameBookmark(bookmarkId: String, title: String) {
        val docId = _editor.value.doc?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = store.renameBookmark(docId, bookmarkId, title) ?: return@launch
            synchronized(lock) {
                if (_editor.value.doc?.id == docId) {
                    _editor.value = _editor.value.copy(doc = updated)
                }
            }
            _documents.value = store.documentsFlow.value
        }
    }

    fun deleteBookmark(bookmarkId: String) {
        val docId = _editor.value.doc?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = store.deleteBookmark(docId, bookmarkId) ?: return@launch
            synchronized(lock) {
                if (_editor.value.doc?.id == docId) {
                    _editor.value = _editor.value.copy(doc = updated)
                }
            }
            _documents.value = store.documentsFlow.value
        }
    }

    private fun mutate(
        label: String,
        editedPageIndex: Int? = null,
        editedPages: Set<Int>? = editedPageIndex?.let(::setOf),
        isTextOnly: Boolean = false,
        affectedDomains: Set<EditorRefreshDomain> = if (isTextOnly) {
            setOf(EditorRefreshDomain.TEXT, EditorRefreshDomain.VECTORS)
        } else {
            EditorRefreshDomain.ALL
        },
        silentSuccess: Boolean = false,
        promoteReadModeTo: EditorMode? = null,
        appendMarkups: List<PdfTextMarkupAnnotation> = emptyList(),
        // Read after [operation] runs, so an operation can explain its own result.
        successMessage: () -> String = { label },
        failureMessage: () -> String = { "That edit couldn't be applied" },
        operation: (File) -> Boolean,
    ): Boolean {
        synchronized(lock) {
            val targetPage = editedPages?.firstOrNull() ?: editedPageIndex
            val work = ensureEditableSessionLocked(
                currentPage = targetPage,
                launchHydration = false,
            ) ?: return false
            val state = _editor.value
            if (state.session == null) return false

            val normalizedEditedPages = editedPages?.takeIf { it.isNotEmpty() }
            val singleEditedPage = normalizedEditedPages?.singleOrNull()
            val cmdId = UUID.randomUUID().toString()
            val docSnapshotDir = activeSnapshotDir()
            val docJournal = activeUndoJournal()
            val tempBefore = File(docSnapshotDir, "snapshot_before_$cmdId.pdf")
            val revisionPage = singleEditedPage.takeIf { isTextOnly }
            val backupReady = runCatching {
                docSnapshotDir.mkdirs()
                // Production mutators replace working.pdf atomically, so hardlinking preserves the
                // pre-edit inode without copying and falls back to copying if hardlinks are blocked.
                linkOrCopyPdfSnapshot(work, tempBefore)
                true
            }.getOrDefault(false)

            val ok = if (revisionPage != null && !backupReady) {
                false
            } else {
                try {
                    operation(work)
                } catch (ce: CancellationException) {
                    runCatching { tempBefore.delete() }
                    throw ce
                } catch (e: Exception) {
                    android.util.Log.w("AppViewModel", "Editor mutation failed", e)
                    false
                }
            }
            val journaled = ok && runCatching {
                if (revisionPage != null) {
                    val baseLength = tempBefore.length()
                    check(work.length() >= baseLength)
                    if (work.length() > baseLength) {
                        val revisionFile = File(docSnapshotDir, "revision_$cmdId.pdfdelta")
                        try {
                            java.io.FileInputStream(work).use { input ->
                                input.channel.position(baseLength)
                                revisionFile.outputStream().use { output -> input.copyTo(output) }
                            }
                            docJournal.pushCommand(
                                IncrementalPdfEditCommand(label, revisionPage, cmdId, baseLength, revisionFile),
                            )
                        } catch (error: Exception) {
                            revisionFile.delete()
                            throw error
                        }
                    }
                    tempBefore.delete()
                } else if (backupReady) {
                    docJournal.pushCommand(
                        SnapshotEditCommand(
                            label = label,
                            pageIndex = singleEditedPage,
                            snapshotDir = docSnapshotDir,
                            initialBeforeSnapshot = tempBefore,
                            initialAfterSnapshot = null,
                            isTextOnly = isTextOnly,
                            editedPages = normalizedEditedPages,
                            affectedDomains = affectedDomains,
                            id = cmdId,
                        ),
                    )
                }
                enforceTotalUndoStorageBudgetLocked(protectedDocId = state.doc?.id)
                Unit
            }.isSuccess
            if (!journaled) {
                if (backupReady && tempBefore.exists()) {
                    runCatching {
                        movePdfRevision(tempBefore, work)
                        tempBefore.delete()
                    }
                    rustBackend?.resetSession()
                }
                _editor.value = _editor.value.copy(
                    canUndo = docJournal.canUndo,
                    canRedo = docJournal.canRedo,
                )
                notify(failureMessage())
                return false
            }

            if (!isTextOnly) {
                // Non-text mutations rewrite via PDFBox outside rustBackend; explicitly invalidate
                // the cached Rust session instead of relying solely on mtime:length.
                rustBackend?.resetSession()
            }
            reloadEditorLocked(
                editedPages = normalizedEditedPages,
                affectedDomains = affectedDomains,
                markDirty = true,
                promoteReadModeTo = promoteReadModeTo,
                appendMarkups = appendMarkups,
            )
            scheduleAutoSaveIfEnabled()
            val msg = successMessage()
            if (!silentSuccess && msg.isNotBlank()) {
                notify(msg)
            } else if (silentSuccess && msg.isNotBlank() && msg != label) {
                // Important engine notice (e.g., font substitution warning) still surfaces.
                notify(msg)
            }
            return true
        }
    }

    private fun reloadEditorLocked(
        editedPages: Set<Int>? = null,
        affectedDomains: Set<EditorRefreshDomain> = EditorRefreshDomain.ALL,
        markDirty: Boolean = false,
        promoteReadModeTo: EditorMode? = null,
        appendMarkups: List<PdfTextMarkupAnnotation> = emptyList(),
    ) {
        val state = _editor.value
        val work = state.workingFile ?: return
        val oldSession = state.session
        runCatching {
            val scopedPages = editedPages?.takeIf { it.isNotEmpty() }
            val previousPageCount = oldSession?.pageCount ?: state.pageCount
            val preloadTargetPage = scopedPages?.firstOrNull() ?: state.initialPage
            val preloadWindow = computePreloadWindow(preloadTargetPage, previousPageCount)
            val reusedSession = if (
                scopedPages != null &&
                oldSession != null &&
                oldSession.reloadDocument(work, invalidatedPages = scopedPages, preloadPages = preloadWindow)
            ) {
                oldSession
            } else {
                null
            }
            val reused = reusedSession != null
            val session = reusedSession ?: createEditorSession(work, preloadWindow)
            val canUseScopedRefresh = scopedPages != null &&
                reused &&
                session.pageCount == previousPageCount &&
                (state.isEditorHydrated || session.pageCount > PdfDocumentSession.EAGER_PRELOAD_THRESHOLD)
            val validScopedPages = if (canUseScopedRefresh) {
                scopedPages?.filter { it in 0 until session.pageCount }?.toSet().orEmpty()
            } else {
                emptySet()
            }

            val textBlocks = if (canUseScopedRefresh) {
                if (EditorRefreshDomain.TEXT in affectedDomains) {
                    invalidatePageTextCache(searchCacheDocumentKey(state), validScopedPages)
                    val refreshedText = validScopedPages.sorted().flatMap { pageIdx ->
                        extractTextBlocksForPageUnified(work, pageIdx)
                    }
                    splicePageItems(state.textBlocks, refreshedText, validScopedPages) { it.pageIndex }
                } else {
                    state.textBlocks
                }
            } else {
                clearPageTextCache()
                extractTextBlocksUnified(work)
            }

            val imageBlocks: List<PdfImageBlock>
            val inkAnnotations: List<PdfInkAnnotation>
            val shapeAnnotations: List<PdfShapeAnnotation>
            val stampAnnotations: List<PdfStampAnnotation>
            val noteAnnotations: List<PdfNoteAnnotation>
            val markupAnnotations: List<PdfTextMarkupAnnotation>
            val freeTextAnnotations: List<com.mattar.app.model.PdfFreeTextAnnotation>
            val formFields: List<AcroFormFieldInfo>
            val trackedFormMarks: List<com.mattar.app.model.PdfTrackedFormMark>
            val outlineItems: List<PdfOutlineItem>
            val documentMetadata: DocumentMetadata?

            if (canUseScopedRefresh) {
                val pdfBoxDomains = affectedDomains.intersect(EditorRefreshDomain.PDFBOX_DOMAINS)
                outlineItems = state.outlineItems
                documentMetadata = state.documentMetadata
                if (pdfBoxDomains.isEmpty() || validScopedPages.isEmpty()) {
                    imageBlocks = state.imageBlocks
                    inkAnnotations = state.inkAnnotations
                    shapeAnnotations = state.shapeAnnotations
                    stampAnnotations = state.stampAnnotations
                    noteAnnotations = state.noteAnnotations
                    markupAnnotations = state.markupAnnotations
                    freeTextAnnotations = state.freeTextAnnotations
                    formFields = state.formFields
                    trackedFormMarks = state.trackedFormMarks
                } else {
                    val refreshed = metadataLoader.loadPages(work, validScopedPages, pdfBoxDomains)
                    imageBlocks = if (EditorRefreshDomain.IMAGES in pdfBoxDomains) {
                        splicePageItems(state.imageBlocks, refreshed.imageBlocks, validScopedPages) { it.pageIndex }
                    } else {
                        state.imageBlocks
                    }
                    inkAnnotations = if (EditorRefreshDomain.INK in pdfBoxDomains) {
                        splicePageItems(state.inkAnnotations, refreshed.inkAnnotations, validScopedPages) { it.pageIndex }
                    } else {
                        state.inkAnnotations
                    }
                    shapeAnnotations = if (EditorRefreshDomain.SHAPES in pdfBoxDomains) {
                        splicePageItems(state.shapeAnnotations, refreshed.shapeAnnotations, validScopedPages) { it.pageIndex }
                    } else {
                        state.shapeAnnotations
                    }
                    stampAnnotations = if (EditorRefreshDomain.STAMPS in pdfBoxDomains) {
                        splicePageItems(state.stampAnnotations, refreshed.stampAnnotations, validScopedPages) { it.pageIndex }
                    } else {
                        state.stampAnnotations
                    }
                    noteAnnotations = if (EditorRefreshDomain.NOTES in pdfBoxDomains) {
                        splicePageItems(state.noteAnnotations, refreshed.noteAnnotations, validScopedPages) { it.pageIndex }
                    } else {
                        state.noteAnnotations
                    }
                    markupAnnotations = if (EditorRefreshDomain.MARKUPS in pdfBoxDomains) {
                        splicePageItems(state.markupAnnotations, refreshed.markupAnnotations, validScopedPages) { it.pageIndex }
                    } else {
                        state.markupAnnotations
                    }
                    freeTextAnnotations = if (EditorRefreshDomain.FREE_TEXT in pdfBoxDomains) {
                        splicePageItems(state.freeTextAnnotations, refreshed.freeTextAnnotations, validScopedPages) { it.pageIndex }
                    } else {
                        state.freeTextAnnotations
                    }
                    formFields = if (EditorRefreshDomain.FORMS in pdfBoxDomains) {
                        splicePageItems(state.formFields, refreshed.formFields, validScopedPages) { it.pageIndex }
                    } else {
                        state.formFields
                    }
                    trackedFormMarks = if (EditorRefreshDomain.FORM_MARKS in pdfBoxDomains) {
                        splicePageItems(state.trackedFormMarks, refreshed.trackedFormMarks, validScopedPages) { it.pageIndex }
                    } else {
                        state.trackedFormMarks
                    }
                }
            } else {
                val metadata = metadataLoader.load(work)
                imageBlocks = metadata.imageBlocks
                inkAnnotations = metadata.inkAnnotations
                shapeAnnotations = metadata.shapeAnnotations
                stampAnnotations = metadata.stampAnnotations
                noteAnnotations = metadata.noteAnnotations
                markupAnnotations = metadata.markupAnnotations
                freeTextAnnotations = metadata.freeTextAnnotations
                formFields = metadata.formFields
                trackedFormMarks = metadata.trackedFormMarks
                outlineItems = metadata.outlineItems
                documentMetadata = metadata.documentMetadata
            }

            val vectorBlocks = if (canUseScopedRefresh) {
                if (EditorRefreshDomain.VECTORS in affectedDomains) {
                    val refreshedVectors = validScopedPages.sorted().flatMap { pageIdx ->
                        rustBackend?.listVectorNodes(work, pageIdx).orEmpty()
                    }
                    splicePageItems(state.vectorBlocks, refreshedVectors, validScopedPages) { it.pageIndex }
                } else {
                    state.vectorBlocks
                }
            } else {
                (0 until session.pageCount).flatMap { pageIndex ->
                    rustBackend?.listVectorNodes(work, pageIndex) ?: emptyList()
                }
            }

            val nextVersion = state.version + 1
            val nextDirty = state.dirty || markDirty
            val nextMode = if (state.mode == EditorMode.Read && promoteReadModeTo != null) {
                promoteReadModeTo
            } else {
                state.mode
            }
            val nextMarkups = if (appendMarkups.isNotEmpty() && canUseScopedRefresh && EditorRefreshDomain.MARKUPS !in affectedDomains) {
                val existingIds = markupAnnotations.mapTo(HashSet()) { it.id }
                markupAnnotations + appendMarkups.filterNot { it.id in existingIds }
            } else {
                markupAnnotations
            }
            _editor.value = state.copy(
                isEditorHydrated = if (canUseScopedRefresh) state.isEditorHydrated else true,
                session = session,
                pageCount = session.pageCount,
                textBlocks = textBlocks,
                imageBlocks = imageBlocks,
                inkAnnotations = inkAnnotations,
                shapeAnnotations = shapeAnnotations,
                stampAnnotations = stampAnnotations,
                noteAnnotations = noteAnnotations,
                markupAnnotations = nextMarkups,
                freeTextAnnotations = freeTextAnnotations,
                formFields = formFields,
                trackedFormMarks = trackedFormMarks,
                vectorBlocks = vectorBlocks,
                outlineItems = outlineItems,
                documentMetadata = documentMetadata,
                version = nextVersion,
                dirty = nextDirty,
                mode = nextMode,
                canUndo = activeUndoJournal().canUndo,
                canRedo = activeUndoJournal().canRedo,
                isLoading = false,
            )
            syncActiveTabSnapshotLocked()
            val docId = state.doc?.id
            if (canUseScopedRefresh && !state.isEditorHydrated && docId != null) {
                launchBackgroundEditorHydrationLocked(
                    docId = docId,
                    work = work,
                    session = session,
                    expectedVersion = nextVersion,
                    initialPage = preloadTargetPage.coerceIn(0, (session.pageCount - 1).coerceAtLeast(0)),
                )
            } else if (!reused) {
                hydrationJob?.cancel()
                if (session.pageCount > PdfDocumentSession.EAGER_PRELOAD_THRESHOLD) {
                    val job = viewModelScope.launch(
                        context = Dispatchers.IO,
                        start = kotlinx.coroutines.CoroutineStart.LAZY,
                    ) {
                        runCatching {
                            session.hydratePageDimensions(shouldContinue = { isActive })
                        }.onFailure { error ->
                            if (error is CancellationException) throw error
                        }
                    }
                    hydrationJob = job
                    job.start()
                } else {
                    hydrationJob = null
                }
            }
            if (oldSession != null && oldSession !== session) {
                viewModelScope.launch(Dispatchers.IO) {
                    kotlinx.coroutines.delay(750)
                    runCatching { oldSession.close() }
                }
            }
        }.onFailure { error ->
            _editor.value = state.copy(
                dirty = state.dirty || markDirty,
                isLoading = false,
                error = PlainLanguageErrorMapper.mapDocumentReloadError(error).asString(app),
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Annotations & Tools
    // ---------------------------------------------------------------------------------------------

    fun setEditTool(tool: EditTool) {
        _editor.value = _editor.value.copy(editTool = tool)
    }

    fun setPenColor(color: Int) {
        _editor.value = _editor.value.copy(penColor = color)
    }

    fun setPenStrokeWidth(width: Float) {
        _editor.value = _editor.value.copy(penStrokeWidth = width.coerceIn(1f, 20f))
    }

    fun setPenOpacity(opacity: Float) {
        _editor.value = _editor.value.copy(penOpacity = opacity.coerceIn(0.15f, 1.0f))
    }

    fun setStylusOnlyMode(enabled: Boolean) {
        _editor.value = _editor.value.copy(stylusOnlyMode = enabled)
    }

    fun setHighlighterColor(color: Int) {
        _editor.value = _editor.value.copy(highlighterColor = color)
    }

    fun setHighlighterStrokeWidth(width: Float) {
        _editor.value = _editor.value.copy(highlighterStrokeWidth = width.coerceIn(6f, 36f))
    }

    fun setHighlighterOpacity(opacity: Float) {
        _editor.value = _editor.value.copy(highlighterOpacity = opacity.coerceIn(0.15f, 0.75f))
    }

    fun setUnderlineColor(color: Int) {
        _editor.value = _editor.value.copy(underlineColor = color)
    }

    fun setStrikeoutColor(color: Int) {
        _editor.value = _editor.value.copy(strikeoutColor = color)
    }

    fun setShapeColor(color: Int) {
        _editor.value = _editor.value.copy(shapeColor = color)
    }

    fun setShapeFillColor(color: Int?) {
        _editor.value = _editor.value.copy(shapeFillColor = color)
    }

    fun setShapeStrokeWidth(width: Float) {
        _editor.value = _editor.value.copy(shapeStrokeWidth = width.coerceIn(1f, 12f))
    }

    fun setShapeOpacity(opacity: Float) {
        _editor.value = _editor.value.copy(shapeOpacity = opacity.coerceIn(0.15f, 1.0f))
    }

    fun setShapeType(shapeType: ShapeType) {
        _editor.value = _editor.value.copy(shapeType = shapeType, annotateTool = AnnotateTool.Shape)
    }

    fun setFreeTextColor(color: Int) {
        _editor.value = _editor.value.copy(freeTextColor = color)
    }

    fun setFreeTextFontSize(size: Float) {
        _editor.value = _editor.value.copy(freeTextFontSize = size.coerceIn(8f, 48f))
    }

    fun setFreeTextFontFamily(fontFamily: String) {
        _editor.value = _editor.value.copy(freeTextFontFamily = fontFamily)
    }

    fun setFreeTextAlignment(alignment: TextAlignment) {
        _editor.value = _editor.value.copy(freeTextAlignment = alignment)
    }

    fun setFreeTextFillColor(color: Int?) {
        _editor.value = _editor.value.copy(freeTextFillColor = color)
    }

    fun setFreeTextBorderColor(color: Int?) {
        _editor.value = _editor.value.copy(freeTextBorderColor = color)
    }

    fun setFreeTextBorderWidth(width: Float) {
        _editor.value = _editor.value.copy(freeTextBorderWidth = width.coerceIn(0.5f, 8f))
    }

    fun setFreeTextOpacity(opacity: Float) {
        _editor.value = _editor.value.copy(freeTextOpacity = opacity.coerceIn(0.15f, 1.0f))
    }

    fun setAnnotateTool(tool: AnnotateTool) {
        _editor.value = _editor.value.copy(annotateTool = tool)
    }

    fun setSignTool(tool: SignTool) {
        _editor.value = _editor.value.copy(signTool = tool)
    }

    fun setSignDateFormat(format: String) {
        _editor.value = _editor.value.copy(signDateFormat = format)
    }

    fun setSignMarkColor(color: Int) {
        _editor.value = _editor.value.copy(signMarkColor = color)
    }

    fun setSignMarkSize(size: Float) {
        _editor.value = _editor.value.copy(signMarkSize = size.coerceIn(10f, 36f))
    }

    private fun dispatchTextMarkups(
        label: String,
        markups: List<PdfTextMarkupAnnotation>,
        applyToFile: (File) -> Boolean,
    ) {
        if (markups.isEmpty()) return
        val pages = markups.map { it.pageIndex }.toSet()
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                label,
                editedPages = pages,
                affectedDomains = emptySet(),
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Annotate,
                appendMarkups = markups,
            ) { work -> applyToFile(work) }
        }
    }

    fun addHighlight(highlight: PdfHighlightAnnotation) = addHighlights(listOf(highlight))

    fun addHighlights(highlights: List<PdfHighlightAnnotation>) {
        if (highlights.isEmpty()) return
        dispatchTextMarkups(
            label = "Highlight added",
            markups = highlights.map { h ->
                PdfTextMarkupAnnotation(
                    id = h.id,
                    pageIndex = h.pageIndex,
                    type = com.mattar.app.model.TextMarkupType.HIGHLIGHT,
                    x = h.x,
                    y = h.y,
                    width = h.width,
                    height = h.height,
                    color = h.color,
                    opacity = h.opacity,
                )
            },
        ) { work -> pdfOps.addHighlights(work, highlights) }
    }

    fun addUnderline(underline: PdfUnderlineAnnotation) = addUnderlines(listOf(underline))

    fun addUnderlines(underlines: List<PdfUnderlineAnnotation>) {
        if (underlines.isEmpty()) return
        dispatchTextMarkups(
            label = "Underline added",
            markups = underlines.map { u ->
                PdfTextMarkupAnnotation(
                    id = u.id,
                    pageIndex = u.pageIndex,
                    type = com.mattar.app.model.TextMarkupType.UNDERLINE,
                    x = u.x,
                    y = u.y,
                    width = u.width,
                    height = u.height,
                    color = u.color,
                    opacity = 1f,
                )
            },
        ) { work -> pdfOps.addUnderlines(work, underlines) }
    }

    fun addStrikeout(strikeout: PdfStrikeoutAnnotation) = addStrikeouts(listOf(strikeout))

    fun addStrikeouts(strikeouts: List<PdfStrikeoutAnnotation>) {
        if (strikeouts.isEmpty()) return
        dispatchTextMarkups(
            label = "Strikethrough added",
            markups = strikeouts.map { s ->
                PdfTextMarkupAnnotation(
                    id = s.id,
                    pageIndex = s.pageIndex,
                    type = com.mattar.app.model.TextMarkupType.STRIKEOUT,
                    x = s.x,
                    y = s.y,
                    width = s.width,
                    height = s.height,
                    color = s.color,
                    opacity = 1f,
                )
            },
        ) { work -> pdfOps.addStrikeouts(work, strikeouts) }
    }

    fun updateTextMarkupColor(pageIndex: Int, markupId: String, newColor: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Markup color updated",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.MARKUPS),
                silentSuccess = true,
            ) { work -> pdfOps.updateTextMarkupColor(work, markupId, pageIndex, newColor) }
        }
    }

    fun updateTextMarkupContents(pageIndex: Int, markupId: String, contents: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Markup note updated",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.MARKUPS),
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Annotate,
            ) { work -> pdfOps.updateTextMarkupContents(work, pageIndex, markupId, contents) }
        }
    }

    fun deleteTextMarkupAnnotation(pageIndex: Int, markupId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Markup deleted",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.MARKUPS),
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Annotate,
            ) { work -> pdfOps.deleteTextMarkupAnnotation(work, markupId, pageIndex) }
        }
    }

    fun addInkAnnotation(ink: PdfInkAnnotation) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Drawing saved",
                editedPageIndex = ink.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.INK),
                silentSuccess = true,
            ) { work -> pdfOps.addInkAnnotation(work, ink) }
        }
    }

    fun updateInkAnnotation(ink: PdfInkAnnotation) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Drawing updated",
                editedPageIndex = ink.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.INK),
                silentSuccess = true,
            ) { work -> pdfOps.updateInkAnnotation(work, ink) }
        }
    }

    fun deleteInkAnnotation(pageIndex: Int, annotationId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Drawing deleted",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.INK),
                silentSuccess = true,
            ) { work -> pdfOps.deleteInkAnnotation(work, pageIndex, annotationId) }
        }
    }

    fun deleteInkAnnotations(pageIndex: Int, annotationIds: Set<String>) {
        if (annotationIds.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Drawings erased",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.INK),
                silentSuccess = true,
            ) { work -> pdfOps.deleteInkAnnotations(work, pageIndex, annotationIds) }
        }
    }

    fun addShapeAnnotation(shape: PdfShapeAnnotation) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "${shape.type.name} added",
                editedPageIndex = shape.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.SHAPES),
                silentSuccess = true,
            ) { work -> pdfOps.addShapeAnnotation(work, shape) }
        }
    }

    fun updateShapeAnnotation(shape: PdfShapeAnnotation) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Shape updated",
                editedPageIndex = shape.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.SHAPES),
                silentSuccess = true,
            ) { work -> pdfOps.updateShapeAnnotation(work, shape) }
        }
    }

    fun deleteShapeAnnotation(pageIndex: Int, annotationId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Shape deleted",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.SHAPES),
                silentSuccess = true,
            ) { work -> pdfOps.deleteShapeAnnotation(work, pageIndex, annotationId) }
        }
    }

    fun addNoteAnnotation(note: PdfNoteAnnotation) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Note added",
                editedPageIndex = note.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.NOTES),
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Annotate,
            ) { work -> pdfOps.addNoteAnnotation(work, note) }
        }
    }

    fun updateNoteAnnotation(note: PdfNoteAnnotation) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Note updated",
                editedPageIndex = note.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.NOTES),
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Annotate,
            ) { work -> pdfOps.updateNoteAnnotation(work, note) }
        }
    }

    fun deleteNoteAnnotation(pageIndex: Int, noteId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Note deleted",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.NOTES),
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Annotate,
            ) { work ->
                pdfOps.deleteNoteAnnotation(work, noteId, pageIndex)
            }
        }
    }

    fun addStampAnnotation(stamp: PdfStampAnnotation) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Stamp added",
                editedPageIndex = stamp.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.STAMPS),
                silentSuccess = true,
            ) { work -> pdfOps.addStampAnnotation(work, stamp) }
        }
    }

    fun updateStampAnnotation(stamp: PdfStampAnnotation) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Stamp updated",
                editedPageIndex = stamp.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.STAMPS),
                silentSuccess = true,
            ) { work -> pdfOps.updateStampAnnotation(work, stamp) }
        }
    }

    fun deleteStampAnnotation(pageIndex: Int, annotationId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Stamp deleted",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.STAMPS),
                silentSuccess = true,
            ) { work -> pdfOps.deleteStampAnnotation(work, pageIndex, annotationId) }
        }
    }

    fun addFreeTextAnnotation(freeText: com.mattar.app.model.PdfFreeTextAnnotation) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Text note added",
                editedPageIndex = freeText.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.FREE_TEXT),
                silentSuccess = true,
            ) { work -> pdfOps.addFreeTextAnnotation(work, freeText) }
        }
    }

    fun updateFreeTextAnnotation(freeText: com.mattar.app.model.PdfFreeTextAnnotation) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Text note updated",
                editedPageIndex = freeText.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.FREE_TEXT),
                silentSuccess = true,
            ) { work -> pdfOps.updateFreeTextAnnotation(work, freeText) }
        }
    }

    fun deleteFreeTextAnnotation(pageIndex: Int, annotationId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Text note deleted",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.FREE_TEXT),
                silentSuccess = true,
            ) { work -> pdfOps.deleteFreeTextAnnotation(work, pageIndex, annotationId) }
        }
    }

    fun deleteAnnotationsBatch(items: Collection<com.mattar.app.pdf.AnnotationDeleteRef>) {
        if (items.isEmpty()) return
        val editedPages = items.mapTo(mutableSetOf()) { it.pageIndex }
        val affectedDomains = items.mapTo(mutableSetOf()) { ref ->
            when (ref.type) {
                com.mattar.app.pdf.AnnotationDeleteType.NOTE -> EditorRefreshDomain.NOTES
                com.mattar.app.pdf.AnnotationDeleteType.MARKUP -> EditorRefreshDomain.MARKUPS
                com.mattar.app.pdf.AnnotationDeleteType.INK -> EditorRefreshDomain.INK
                com.mattar.app.pdf.AnnotationDeleteType.SHAPE -> EditorRefreshDomain.SHAPES
                com.mattar.app.pdf.AnnotationDeleteType.STAMP -> EditorRefreshDomain.STAMPS
                com.mattar.app.pdf.AnnotationDeleteType.FREE_TEXT -> EditorRefreshDomain.FREE_TEXT
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            var removedCount = 0
            mutate(
                label = "Annotations cleared",
                editedPages = editedPages,
                affectedDomains = affectedDomains,
                silentSuccess = false,
                promoteReadModeTo = EditorMode.Annotate,
                successMessage = {
                    app.resources.getQuantityString(
                        R.plurals.vm_annotations_cleared,
                        removedCount,
                        removedCount,
                    )
                },
            ) { work ->
                removedCount = pdfOps.deleteAnnotationsBatch(work, items)
                removedCount > 0
            }
        }
    }

    suspend fun addSignaturePlacementAwait(
        pageIndex: Int,
        bitmap: Bitmap,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
    ): String? = withContext(Dispatchers.IO) {
        val existingIds = _editor.value.imageBlocks
            .filter { it.pageIndex == pageIndex }
            .map { it.id }
            .toSet()
        val ok = mutate(
            "Signature placed",
            editedPageIndex = pageIndex,
            affectedDomains = setOf(EditorRefreshDomain.IMAGES),
            silentSuccess = true,
        ) { work ->
            pdfOps.addSignaturePlacement(work, pageIndex, bitmap, x, y, width, height)
        }
        if (!ok) return@withContext null
        val pageImages = _editor.value.imageBlocks.filter { it.pageIndex == pageIndex }
        pageImages.firstOrNull { it.id !in existingIds }?.id ?: pageImages.lastOrNull()?.id
    }

    fun importSignatureFromUri(
        uri: Uri,
        isInitials: Boolean = false,
        onResult: (Bitmap?) -> Unit = {},
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = runCatching { store.decodeBitmapFromUri(uri) }.getOrNull()
            if (bmp != null) {
                val saved = sigStore.saveSignature(bmp, isInitials)
                if (saved != null) {
                    _editor.value = _editor.value.copy(savedSignatures = sigStore.signaturesFlow.value)
                    notify(
                        UiText.StringResource(
                            if (isInitials) R.string.vm_initials_saved else R.string.vm_signature_saved,
                        ),
                    )
                }
            } else {
                notify(UiText.StringResource(R.string.vm_read_image_failed))
            }
            withContext(Dispatchers.Main) { onResult(bmp) }
        }
    }

    suspend fun addFormMarkAwait(
        pageIndex: Int,
        markType: String,
        text: String,
        x: Float,
        y: Float,
        fontSize: Float = 14f,
        color: Int = 0x1A1A1E,
        widthPt: Float? = null,
        heightPt: Float? = null,
    ): String? = withContext(Dispatchers.IO) {
        var createdId: String? = null
        val ok = mutate(
            "Mark placed",
            editedPageIndex = pageIndex,
            affectedDomains = setOf(EditorRefreshDomain.FORM_MARKS, EditorRefreshDomain.TEXT),
            silentSuccess = true,
        ) { work ->
            val created = pdfOps.addTrackedFormMark(
                file = work,
                pageIndex = pageIndex,
                markType = markType,
                text = text,
                x = x,
                y = y,
                fontSize = fontSize,
                color = color,
                widthPt = widthPt,
                heightPt = heightPt,
            )
            createdId = created?.id
            created != null
        }
        if (ok) createdId else null
    }

    fun addFormMark(
        pageIndex: Int,
        markType: String,
        text: String,
        x: Float,
        y: Float,
        fontSize: Float = 14f,
        color: Int = 0x1A1A1E,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Mark placed",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.FORM_MARKS, EditorRefreshDomain.TEXT),
                silentSuccess = true,
            ) { work ->
                pdfOps.addFormMark(work, pageIndex, markType, text, x, y, fontSize, color)
            }
        }
    }

    fun updateTrackedFormMark(mark: com.mattar.app.model.PdfTrackedFormMark) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Mark updated",
                editedPageIndex = mark.pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.FORM_MARKS, EditorRefreshDomain.TEXT),
                silentSuccess = true,
            ) { work -> pdfOps.updateTrackedFormMark(work, mark) }
        }
    }

    fun deleteTrackedFormMark(pageIndex: Int, markId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Mark deleted",
                editedPageIndex = pageIndex,
                affectedDomains = setOf(EditorRefreshDomain.FORM_MARKS, EditorRefreshDomain.TEXT),
                silentSuccess = true,
            ) { work -> pdfOps.deleteTrackedFormMark(work, pageIndex, markId) }
        }
    }

    suspend fun fillAcroFormFieldAwait(fieldName: String, value: String): Boolean =
        withContext(Dispatchers.IO) {
            val resolvedPages = _editor.value.formFields
                .asSequence()
                .filter { it.fullyQualifiedName == fieldName }
                .map { it.pageIndex }
                .toSet()
            val scopedPages = resolvedPages.takeIf { it.isNotEmpty() }
            val affectedDomains = if (scopedPages != null) {
                setOf(EditorRefreshDomain.FORMS)
            } else {
                EditorRefreshDomain.ALL
            }
            mutate(
                label = "Field updated",
                editedPages = scopedPages,
                affectedDomains = affectedDomains,
                silentSuccess = true,
            ) { work -> pdfOps.fillAcroFormField(work, fieldName, value) }
        }

    fun fillAcroFormField(fieldName: String, value: String) {
        viewModelScope.launch {
            fillAcroFormFieldAwait(fieldName, value)
        }
    }

    suspend fun resetAllFormFieldsAwait(): Boolean =
        withContext(Dispatchers.IO) {
            val resolvedPages = _editor.value.formFields
                .asSequence()
                .filter { it.isMutableNonSignature }
                .map { it.pageIndex }
                .toSet()
            val scopedPages = resolvedPages.takeIf { it.isNotEmpty() }
            val affectedDomains = if (scopedPages != null) {
                setOf(EditorRefreshDomain.FORMS)
            } else {
                EditorRefreshDomain.ALL
            }
            mutate(
                label = app.getString(R.string.viewer_form_reset_undo_label),
                editedPages = scopedPages,
                affectedDomains = affectedDomains,
                successMessage = { app.getString(R.string.vm_form_fields_reset) },
            ) { work -> pdfOps.resetAllAcroFormFields(work) }
        }

    fun resetAllFormFields() {
        viewModelScope.launch {
            resetAllFormFieldsAwait()
        }
    }

    fun saveSignatureToLibrary(bitmap: Bitmap, isInitials: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val sig = sigStore.saveSignature(bitmap, isInitials)
            if (sig != null) {
                _editor.value = _editor.value.copy(savedSignatures = sigStore.signaturesFlow.value)
                notify(
                    UiText.StringResource(
                        if (isInitials) R.string.vm_initials_saved else R.string.vm_signature_saved,
                    ),
                )
            }
        }
    }

    fun deleteSignatureFromLibrary(sig: SavedSignature) {
        viewModelScope.launch(Dispatchers.IO) {
            sigStore.deleteSignature(sig)
            _editor.value = _editor.value.copy(savedSignatures = sigStore.signaturesFlow.value)
            notify(
                UiText.StringResource(
                    if (sig.isInitials) R.string.vm_initials_deleted else R.string.vm_signature_deleted,
                ),
            )
        }
    }

    fun deleteSignatureFromLibrary(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val sig = sigStore.signaturesFlow.value.firstOrNull { it.id == id }
            if (sig != null) {
                sigStore.deleteSignature(sig)
                _editor.value = _editor.value.copy(savedSignatures = sigStore.signaturesFlow.value)
                notify(
                    UiText.StringResource(
                        if (sig.isInitials) R.string.vm_initials_deleted else R.string.vm_signature_deleted,
                    ),
                )
            } else if (sigStore.deleteSignatureById(id)) {
                _editor.value = _editor.value.copy(savedSignatures = sigStore.signaturesFlow.value)
                notify(UiText.StringResource(R.string.vm_signature_deleted))
            }
        }
    }

    fun redactArea(pageIndex: Int, bounds: RectF) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = mutate(
                "Area redacted",
                editedPageIndex = pageIndex,
                affectedDomains = EditorRefreshDomain.ALL,
                silentSuccess = true,
            ) { work ->
                rustBackend?.redactAreaTrue(
                    file = work,
                    pageIndex = pageIndex,
                    rectPt = com.mattar.app.model.PdfRect(bounds.left, bounds.top, bounds.right, bounds.bottom),
                ) == true
            }
            if (ok) {
                synchronized(lock) {
                    _editor.value.doc?.id?.let { redactedDocIds.add(it) }
                }
            }
        }
    }

    fun addWatermark(
        config: WatermarkConfig,
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<Unit>) -> Unit)? = null,
        onComplete: ((Boolean) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        targetDocIds = listOfNotNull(_editor.value.doc?.id),
        onProgress = onProgress,
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { docName ->
            val msg = app.getString(R.string.vm_tool_operation_in_progress, docName)
            if (onOutcome != null) onOutcome(ToolOperationOutcome.Info(msg)) else notify(msg)
            onComplete?.invoke(false)
        },
    ) {
        reportProgress(null)
        val ok = mutate(
            "Watermark added",
            promoteReadModeTo = EditorMode.Edit,
        ) { work -> pdfOps.addWatermark(work, config, ensureActive = ::ensureActive) }
        ensureActive()
        reportProgress(1f)
        val outcome = if (ok) {
            ToolOperationOutcome.Success(Unit)
        } else {
            ToolOperationOutcome.Failed(app.getString(R.string.tools_watermark_error))
        }
        withContext(Dispatchers.Main) {
            onOutcome?.invoke(outcome)
            onComplete?.invoke(ok)
        }
    }

    fun insertBlankPage(atIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = mutate(
                "Blank page inserted",
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Edit,
            ) { work -> pdfOps.insertBlankPage(work, atIndex) }
            if (ok) {
                remapActiveDocBookmarks { docId -> store.remapBookmarksOnPageInserted(docId, atIndex) }
            }
        }
    }

    suspend fun stageExternalPdfForInsert(uri: Uri): Pair<File, Int>? = withContext(Dispatchers.IO) {
        val staged = store.stageUriToTempFile(uri) ?: return@withContext null
        val pageCount = runSuspendCatching {
            com.mattar.app.pdf.PdfBoxMemory.withDocument(staged, 0) { it.numberOfPages }
        }.getOrDefault(0)
        if (pageCount <= 0) {
            runSuspendCatching { staged.delete() }
            return@withContext null
        }
        staged to pageCount
    }

    fun insertPagesFromPdfFile(
        sourceFile: File,
        sourcePageIndices: List<Int>,
        atIndex: Int,
        sourcePassword: String? = null,
        deleteSourceAfter: Boolean = false,
    ) {
        if (sourcePageIndices.isEmpty()) {
            if (deleteSourceAfter) runCatching { sourceFile.delete() }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ok = mutate(
                    UiText.PluralResource(
                        R.plurals.vm_inserted_pages,
                        sourcePageIndices.size,
                        sourcePageIndices.size,
                    ).asString(app),
                    silentSuccess = false,
                    promoteReadModeTo = EditorMode.Edit,
                ) { work ->
                    pdfOps.insertPagesFromPdf(
                        targetFile = work,
                        sourceFile = sourceFile,
                        sourcePageIndices = sourcePageIndices,
                        atIndex = atIndex,
                        sourcePassword = sourcePassword,
                    )
                }
                if (ok) {
                    remapActiveDocBookmarks { docId ->
                        var updated: PdfDocument? = null
                        repeat(sourcePageIndices.size) {
                            updated = store.remapBookmarksOnPageInserted(docId, atIndex)
                        }
                        updated
                    }
                }
            } finally {
                if (deleteSourceAfter) {
                    runCatching { sourceFile.delete() }
                }
            }
        }
    }

    fun insertPagesFromPdf(
        sourceDoc: PdfDocument,
        sourcePageIndices: List<Int>,
        atIndex: Int,
    ) {
        insertPagesFromPdfFile(
            sourceFile = File(sourceDoc.filePath),
            sourcePageIndices = sourcePageIndices,
            atIndex = atIndex,
            sourcePassword = sessionPasswords[sourceDoc.id],
            deleteSourceAfter = false,
        )
    }

    fun insertPagesFromImages(
        uris: List<Uri>,
        atIndex: Int,
    ) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val encodedList = uris.mapNotNull { uri ->
                runCatching {
                    val decoded = BoundedBitmapDecoder.decodeStream(
                        openStream = { app.contentResolver.openInputStream(uri) },
                        maxLongEdge = 2400,
                        enforceRawBounds = false,
                    ) ?: return@runCatching null
                    val orientation = app.contentResolver.openInputStream(uri)?.use { stream ->
                        BoundedBitmapDecoder.readExifOrientation(stream)
                    } ?: ExifInterface.ORIENTATION_NORMAL
                    val upright = BoundedBitmapDecoder.applyExifOrientation(decoded, orientation)
                    try {
                        val baos = ByteArrayOutputStream()
                        val fmt = if (upright.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                        val quality = if (upright.hasAlpha()) 100 else 90
                        upright.compress(fmt, quality, baos)
                        baos.toByteArray().takeIf { it.isNotEmpty() }
                    } finally {
                        if (!upright.isRecycled) upright.recycle()
                    }
                }.getOrNull()
            }
            if (encodedList.isEmpty()) {
                notify(UiText.StringResource(R.string.vm_read_selected_images_failed))
                return@launch
            }
            var insertedCount = 0
            val ok = mutate(
                "Inserted photo pages",
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Edit,
            ) { work ->
                insertedCount = pdfOps.insertImagesAsPagesCount(
                    targetFile = work,
                    imageBytesList = encodedList,
                    atIndex = atIndex,
                )
                insertedCount > 0
            }
            if (ok && insertedCount > 0) {
                notify(UiText.PluralResource(R.plurals.vm_inserted_photo_pages, insertedCount, insertedCount))
                remapActiveDocBookmarks { docId ->
                    var updated: PdfDocument? = null
                    repeat(insertedCount) {
                        updated = store.remapBookmarksOnPageInserted(docId, atIndex)
                    }
                    updated
                }
            }
        }
    }

    fun duplicatePage(pageIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = mutate(
                "Page duplicated",
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Edit,
            ) { work -> pdfOps.duplicatePage(work, pageIndex) }
            if (ok) {
                remapActiveDocBookmarks { docId -> store.remapBookmarksOnPagesDuplicated(docId, setOf(pageIndex)) }
            }
        }
    }

    fun duplicatePages(pageIndices: Set<Int>) {
        if (pageIndices.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val ok = mutate(
                "Pages duplicated",
                silentSuccess = true,
                promoteReadModeTo = EditorMode.Edit,
            ) { work -> pdfOps.duplicatePages(work, pageIndices) }
            if (ok) {
                remapActiveDocBookmarks { docId -> store.remapBookmarksOnPagesDuplicated(docId, pageIndices) }
            }
        }
    }

    fun extractWorkingPagesToNewDocument(
        pageIndices: List<Int>,
        onComplete: (PdfDocument?) -> Unit,
    ) {
        if (pageIndices.isEmpty()) {
            onComplete(null)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val state = _editor.value
            val doc = state.doc
            val work = (state.workingFile ?: doc?.file)?.takeIf { it.exists() }
            if (doc == null || work == null) {
                withContext(Dispatchers.Main) { onComplete(null) }
                return@launch
            }
            val created = withBusy(app.getString(R.string.vm_busy_extracting_pages)) {
                val id = UUID.randomUUID().toString()
                val name = SafeFilePaths.sanitizeDocumentName("Extracted pages - ${doc.name}", "Extracted pages.pdf")
                val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
                val safeFileName = SafeFilePaths.sanitizeFileSegment(name, "Extracted.pdf")
                val dest = SafeFilePaths.resolveConfinedFile(docsDir, "${id}_$safeFileName")
                val ok = pdfOps.extractPages(work, pageIndices.distinct().sorted(), dest)
                if (!ok) {
                    runCatching { dest.delete() }
                    null
                } else {
                    store.registerNewDocument(id, name, dest)
                }
            }
            refresh()
            if (created != null) {
                requestSystemSave(listOf(created))
                notify(
                    UiText.PluralResource(
                        R.plurals.vm_extracted_pages_to_doc,
                        pageIndices.size,
                        pageIndices.size,
                        created.name,
                    ),
                )
            } else {
                notify(UiText.StringResource(R.string.vm_extract_selected_pages_failed))
            }
            withContext(Dispatchers.Main) { onComplete(created) }
        }
    }

    fun updateMetadata(meta: DocumentMetadata) {
        viewModelScope.launch(Dispatchers.IO) {
            mutate(
                "Document properties updated",
                promoteReadModeTo = EditorMode.Edit,
            ) { work -> pdfOps.updateMetadata(work, meta) }
        }
    }

    fun getMetadata(): DocumentMetadata {
        val state = _editor.value
        val work = state.workingFile ?: state.doc?.file ?: return DocumentMetadata()
        return pdfOps.getMetadata(work)
    }

    fun protectDocumentNow(
        doc: PdfDocument,
        config: EncryptionConfig,
        saveAsCopy: Boolean = false,
    ): PdfDocument? {
        val protectedFile = File(workDir, "protected_${UUID.randomUUID()}_${doc.id}.pdf")
        return try {
            val activeEditor = _editor.value
            val activeWorkingFile = activeEditor.workingFile?.takeIf { activeEditor.doc?.id == doc.id && it.exists() }
            val isOpenInEditor = activeWorkingFile != null
            val sourceFile = activeWorkingFile ?: doc.file
            val sourcePassword = if (isOpenInEditor) null else sessionPasswords[doc.id]
            val knownPages = if (isOpenInEditor) {
                activeEditor.session?.pageCount?.takeIf { it > 0 } ?: doc.pageCount.takeIf { it > 0 }
            } else {
                doc.pageCount.takeIf { it > 0 }
            }

            val ok = pdfOps.protectDocument(
                file = sourceFile,
                outputFile = protectedFile,
                config = config,
                sourcePassword = sourcePassword,
            )
            if (!ok || !protectedFile.exists()) return null

            val resultDoc = if (saveAsCopy) {
                val id = UUID.randomUUID().toString()
                val name = SafeFilePaths.sanitizeDocumentName("Protected - ${doc.name}", "Protected.pdf")
                val safeFileName = SafeFilePaths.sanitizeFileSegment(name, "Protected.pdf")
                val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
                val dest = SafeFilePaths.resolveConfinedFile(docsDir, "${id}_$safeFileName")
                protectedFile.copyTo(dest, overwrite = true)
                store.registerNewDocument(
                    id = id,
                    name = name,
                    file = dest,
                    knownPageCount = knownPages,
                    isEncrypted = true,
                )?.also { newDoc ->
                    sessionPasswords[newDoc.id] = config.userPassword
                    sessionEncryptionPolicies[newDoc.id] = config
                    requestSystemSave(listOf(newDoc))
                }
            } else {
                store.replaceFile(
                    doc = doc,
                    source = protectedFile,
                    knownPageCount = knownPages,
                    isEncrypted = true,
                )?.also { updated ->
                    sessionPasswords[updated.id] = config.userPassword
                    sessionEncryptionPolicies[updated.id] = config
                    synchronized(lock) {
                        if (_editor.value.doc?.id == updated.id) {
                            _editor.value = _editor.value.copy(doc = updated, dirty = false)
                        }
                    }
                }
            }
            refresh()
            resultDoc
        } finally {
            runCatching { protectedFile.delete() }
        }
    }

    private fun prepareEditableWorkFile(doc: PdfDocument, tempPrefix: String): File? {
        val temp = File(workDir, "${tempPrefix}_${UUID.randomUUID()}.pdf")
        val activeEditor = _editor.value
        val activeWork = activeEditor.workingFile
        val ready = if (activeEditor.doc?.id == doc.id && activeWork != null && activeWork.exists()) {
            runCatching { activeWork.copyTo(temp, overwrite = true) }.isSuccess
        } else {
            val password = sessionPasswords[doc.id]
            if (password != null) {
                PdfPasswordHelper.decryptToFile(doc.file, temp, password) is PdfDecryptResult.Success
            } else {
                runCatching { doc.file.copyTo(temp, overwrite = true) }.isSuccess
            }
        }
        if (!ready) {
            runCatching { temp.delete() }
            return null
        }
        return temp
    }

    private fun persistMutatedPdf(
        doc: PdfDocument,
        mutatedFile: File,
        saveAsCopy: Boolean,
        copyPrefix: String,
    ): PdfDocument? {
        val encPolicy = resolveEncryptionConfig(doc)
        val password = sessionPasswords[doc.id]
        var reencTemp: File? = null
        val expectsEncrypted = doc.isEncrypted || encPolicy != null || !password.isNullOrEmpty()
        val alreadyEncrypted = if (expectsEncrypted) {
            PdfPasswordHelper.isPasswordProtected(mutatedFile)
        } else {
            false
        }
        val finalSource = if (encPolicy != null && !alreadyEncrypted) {
            val reenc = File(workDir, "reenc_${UUID.randomUUID()}.pdf")
            if (PdfPasswordHelper.encryptFile(mutatedFile, reenc, encPolicy)) {
                reencTemp = reenc
                reenc
            } else {
                runCatching { reenc.delete() }
                null
            }
        } else {
            mutatedFile
        }
        val finalEncrypted = finalSource != null &&
            finalSource.exists() &&
            (alreadyEncrypted || (encPolicy != null && PdfPasswordHelper.isPasswordProtected(finalSource)))
        if (doc.isEncrypted && !finalEncrypted) {
            reencTemp?.let { runCatching { it.delete() } }
            return null
        }
        return try {
            if (finalSource == null || !finalSource.exists()) {
                null
            } else if (saveAsCopy) {
                val id = UUID.randomUUID().toString()
                val name = SafeFilePaths.sanitizeDocumentName("$copyPrefix${doc.name}", "Document.pdf")
                val safeFileName = SafeFilePaths.sanitizeFileSegment(name, "Document.pdf")
                val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
                val dest = SafeFilePaths.resolveConfinedFile(docsDir, "${id}_$safeFileName")
                finalSource.copyTo(dest, overwrite = true)
                store.registerNewDocument(
                    id = id,
                    name = name,
                    file = dest,
                    knownPageCount = doc.pageCount.takeIf { it > 0 },
                    isEncrypted = finalEncrypted,
                ).also { registered ->
                    if (registered == null) {
                        dest.delete()
                    } else {
                        if (finalEncrypted && password != null) {
                            sessionPasswords[registered.id] = password
                            encPolicy?.let { sessionEncryptionPolicies[registered.id] = it }
                        }
                        requestSystemSave(listOf(registered))
                    }
                }
            } else {
                store.replaceFile(
                    doc = doc,
                    source = finalSource,
                    knownPageCount = doc.pageCount.takeIf { it > 0 },
                    isEncrypted = finalEncrypted,
                )
            }
        } finally {
            reencTemp?.let { runCatching { it.delete() } }
        }
    }

    suspend fun extractRedactionTextBlocksForDocument(
        doc: PdfDocument,
    ): List<com.mattar.app.model.PdfTextBlock> = withContext(Dispatchers.IO) {
        val password = sessionPasswords[doc.id]
        runSuspendCatching {
            PdfPasswordHelper.withDecryptedTempFile(doc.file, password, workDir) { readableFile ->
                pdfOps.extractRedactionTextBlocks(readableFile)
            }
        }.getOrDefault(emptyList())
    }

    fun addWatermarkToDocument(
        doc: PdfDocument,
        config: WatermarkConfig,
        saveAsCopy: Boolean = true,
        ensureActive: () -> Unit = {},
    ): PdfDocument? {
        val watermarkedFile = prepareEditableWorkFile(doc, "wm") ?: return null
        return try {
            ensureActive()
            val ok = pdfOps.addWatermark(watermarkedFile, config, ensureActive = ensureActive)
            ensureActive()
            if (!ok) return null
            val updated = persistMutatedPdf(
                doc = doc,
                mutatedFile = watermarkedFile,
                saveAsCopy = saveAsCopy,
                copyPrefix = "Watermarked - ",
            )
            refresh()
            updated
        } finally {
            runCatching { watermarkedFile.delete() }
        }
    }

    fun extractPagesToNewDocument(
        doc: PdfDocument,
        pageIndices: List<Int>,
        promptSystemSave: Boolean = true,
        openAfterSave: Boolean = false,
        ensureActive: () -> Unit = {},
    ): PdfDocument? {
        val id = UUID.randomUUID().toString()
        val name = SafeFilePaths.sanitizeDocumentName("Extracted pages - ${doc.name}", "Extracted pages.pdf")
        val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
        val safeFileName = SafeFilePaths.sanitizeFileSegment(name, "Extracted.pdf")
        val dest = SafeFilePaths.resolveConfinedFile(docsDir, "${id}_$safeFileName")
        val ok = pdfOps.extractPages(
            file = doc.file,
            pageIndices = pageIndices,
            destination = dest,
            password = sessionPasswords[doc.id],
            ensureActive = ensureActive,
        )
        if (!ok) return null
        val newDoc = store.registerNewDocument(id, name, dest)
        refresh()
        if (newDoc != null && promptSystemSave) {
            requestSystemSave(
                docs = listOf(newDoc),
                openAfterSave = if (openAfterSave) newDoc else null,
            )
        }
        return newDoc
    }

    private suspend fun applyJournalStep(isUndo: Boolean): Boolean = withContext(Dispatchers.IO) {
        undoRedoMutex.withLock {
            val (work, docJournal) = synchronized(lock) {
                val state = _editor.value
                if (!state.workingFileOwned) return@synchronized null
                val file = state.workingFile ?: return@synchronized null
                file to activeUndoJournal()
            } ?: return@withLock false
            val step = if (isUndo) docJournal.undo(work) else docJournal.redo(work)
            if (step == null) return@withLock false
            synchronized(lock) {
                val state = _editor.value
                if (!state.workingFileOwned || state.workingFile !== work) return@synchronized false
                rustBackend?.resetSession()
                reloadEditorLocked(
                    editedPages = step.editedPages,
                    affectedDomains = step.affectedDomains,
                    markDirty = true,
                )
                scheduleAutoSaveIfEnabled()
                true
            }
        }
    }

    suspend fun undoAwait(): Boolean = applyJournalStep(isUndo = true)

    fun undo() {
        viewModelScope.launch { undoAwait() }
    }

    suspend fun redoAwait(): Boolean = applyJournalStep(isUndo = false)

    fun redo() {
        viewModelScope.launch { redoAwait() }
    }

    // ---------------------------------------------------------------------------------------------
    // Save / export
    // ---------------------------------------------------------------------------------------------

    /**
     * Persists the current working PDF over [EditorUiState.doc] and clears [EditorUiState.dirty]
     * only if the write succeeds, leaving dirty state intact on failure so the user can retry.
     */
    suspend fun saveEditorAwait(silent: Boolean = false): Boolean =
        saveEditorDetailedAwait(silent = silent).savedLocally

    suspend fun saveTabAwait(docId: String, silent: Boolean = false): SaveEditorResult = withContext(Dispatchers.IO) {
        saveTabOffLockAwait(docId = docId, silent = silent)
    }

    suspend fun saveAllDirtyTabsAwait(silent: Boolean = false): BatchSaveTabsResult = withContext(Dispatchers.IO) {
        autoSaveJob?.cancel()
        autoSaveJob = null
        val savedDocIds = mutableListOf<String>()
        val failedDocs = linkedMapOf<String, String>()
        val (activeDocId, activeDirty, parkedDirtyIds) = synchronized(lock) {
            val activeId = _editor.value.doc?.id
            val parked = openTabSnapshots.values
                .filter { it.docId != activeId && it.dirty }
                .map { it.docId }
            Triple(activeId, _editor.value.dirty, parked)
        }
        if (activeDocId != null && activeDirty) {
            val res = saveActiveEditorOffLockAwait(silent = silent)
            if (res.savedLocally) {
                savedDocIds.add(activeDocId)
            } else {
                failedDocs[activeDocId] = res.errorMessage ?: app.getString(R.string.vm_save_document_failed)
            }
        }
        parkedDirtyIds.forEach { tabDocId ->
            val res = saveTabOffLockAwait(docId = tabDocId, silent = silent)
            if (res.savedLocally) {
                savedDocIds.add(tabDocId)
            } else {
                failedDocs[tabDocId] = res.errorMessage ?: app.getString(R.string.vm_save_document_failed)
            }
        }
        if (failedDocs.isNotEmpty() && !silent) {
            val count = failedDocs.size
            notify(
                UiText.DynamicString(
                    app.resources.getQuantityString(R.plurals.viewer_save_tabs_failed, count, count),
                ),
            )
        }
        BatchSaveTabsResult(
            savedDocIds = savedDocIds,
            failedDocErrors = failedDocs,
        )
    }

    private data class CapturedSaveInputs(
        val docId: String,
        val doc: PdfDocument,
        val version: Int,
        val workingFile: File,
        val stagedFile: File,
        val knownPageCount: Int?,
        val encryptionConfig: EncryptionConfig?,
        val redactedInSession: Boolean,
        val isActiveEditor: Boolean,
        val reportReadOnlyExternalFallback: Boolean,
    )

    private sealed interface SaveCaptureResult {
        data object NoOpSuccess : SaveCaptureResult

        data class Failed(val errorMessage: String, val notifyUser: Boolean) : SaveCaptureResult

        data class Captured(val inputs: CapturedSaveInputs) : SaveCaptureResult
    }

    private data class PersistedSaveOutcome(
        val updatedDoc: PdfDocument?,
        val redactedInSession: Boolean = false,
        val savedExternally: Boolean = false,
        val needsSaveAsFallback: Boolean = false,
        val externalError: String? = null,
    )

    private fun captureActiveSaveInputsLocked(
        silent: Boolean,
        overrideDoc: PdfDocument? = null,
    ): SaveCaptureResult {
        val state = _editor.value
        val doc = overrideDoc ?: state.doc
        val work = state.workingFile ?: doc?.file
        val errMsg = app.getString(R.string.vm_save_document_failed)
        if (doc == null || work == null || !work.exists() || work.length() <= 0L) {
            return SaveCaptureResult.Failed(errorMessage = errMsg, notifyUser = true)
        }
        if (!state.workingFileOwned && !state.dirty && work == doc.file) {
            return SaveCaptureResult.NoOpSuccess
        }
        val staged = File(workDir, ".save_stage_${doc.id}_${UUID.randomUUID()}.pdf")
        val stagedOk = runCatching {
            linkOrCopyPdfSnapshot(work, staged)
            staged.exists() && staged.length() > 0L
        }.getOrDefault(false)
        if (!stagedOk) {
            runCatching { staged.delete() }
            return SaveCaptureResult.Failed(errorMessage = errMsg, notifyUser = true)
        }
        val latestDoc = store.getDocument(doc.id) ?: doc
        if (silent && overrideDoc == null) {
            _editor.value = _editor.value.copy(isAutoSaving = true)
        }
        return SaveCaptureResult.Captured(
            CapturedSaveInputs(
                docId = latestDoc.id,
                doc = latestDoc,
                version = state.version,
                workingFile = work,
                stagedFile = staged,
                knownPageCount = if (overrideDoc == null) state.session?.pageCount else null,
                encryptionConfig = resolveEncryptionConfig(latestDoc),
                redactedInSession = redactedDocIds.contains(latestDoc.id),
                isActiveEditor = overrideDoc == null,
                reportReadOnlyExternalFallback = overrideDoc == null,
            ),
        )
    }

    private fun captureParkedTabSaveInputsLocked(
        docId: String,
        silent: Boolean,
    ): SaveCaptureResult {
        if (_editor.value.doc?.id == docId) {
            return captureActiveSaveInputsLocked(silent = silent)
        }
        val errMsg = app.getString(R.string.vm_save_document_failed)
        val snapshot = openTabSnapshots[docId]
            ?: return SaveCaptureResult.Failed(errorMessage = errMsg, notifyUser = !silent)
        val doc = store.getDocument(snapshot.docId) ?: snapshot.doc
        val work = snapshot.workingFile ?: doc.file
        if (!work.exists() || work.length() <= 0L) {
            return SaveCaptureResult.Failed(errorMessage = errMsg, notifyUser = !silent)
        }
        if (!snapshot.workingFileOwned && !snapshot.dirty && work == doc.file) {
            return SaveCaptureResult.NoOpSuccess
        }
        val staged = File(workDir, ".save_stage_${doc.id}_${UUID.randomUUID()}.pdf")
        val stagedOk = runCatching {
            linkOrCopyPdfSnapshot(work, staged)
            staged.exists() && staged.length() > 0L
        }.getOrDefault(false)
        if (!stagedOk) {
            runCatching { staged.delete() }
            return SaveCaptureResult.Failed(errorMessage = errMsg, notifyUser = !silent)
        }
        return SaveCaptureResult.Captured(
            CapturedSaveInputs(
                docId = doc.id,
                doc = doc,
                version = snapshot.version,
                workingFile = work,
                stagedFile = staged,
                knownPageCount = null,
                encryptionConfig = resolveEncryptionConfig(doc),
                redactedInSession = redactedDocIds.contains(doc.id),
                isActiveEditor = false,
                reportReadOnlyExternalFallback = false,
            ),
        )
    }

    private suspend fun persistCapturedDocumentOffLock(
        captured: CapturedSaveInputs,
        silent: Boolean,
    ): PersistedSaveOutcome {
        val docMutex = saveMutexForDoc(captured.docId)
        return try {
            docMutex.withLock {
                onBeforeOffLockPersistHook?.invoke(captured.docId)
                val doPersist: () -> PdfDocument? = {
                    val encryptionConfig = captured.encryptionConfig
                    if (encryptionConfig != null) {
                        val reencrypted = File(workDir, "reenc_${UUID.randomUUID()}_${captured.docId}.pdf")
                        try {
                            val ok = PdfPasswordHelper.encryptFile(
                                source = captured.stagedFile,
                                destination = reencrypted,
                                config = encryptionConfig,
                            )
                            if (ok && reencrypted.exists()) {
                                store.replaceFile(
                                    doc = captured.doc,
                                    source = reencrypted,
                                    knownPageCount = captured.knownPageCount,
                                    isEncrypted = true,
                                )
                            } else {
                                null
                            }
                        } finally {
                            runCatching { reencrypted.delete() }
                        }
                    } else {
                        store.replaceFile(
                            doc = captured.doc,
                            source = captured.stagedFile,
                            knownPageCount = captured.knownPageCount,
                            isEncrypted = false,
                        )
                    }
                }
                val updated = if (silent) {
                    doPersist()
                } else {
                    withBusyBlocking(app.getString(R.string.vm_busy_saving_pdf)) { doPersist() }
                }
                if (updated == null) {
                    return@withLock PersistedSaveOutcome(updatedDoc = null)
                }

                var finalDoc = updated
                var savedExternally = false
                var needsSaveAsFallback = false
                var externalError: String? = null
                val sourceUriString = updated.sourceUri
                if (!sourceUriString.isNullOrBlank() && updated.sourceWritable) {
                    val writeOutcome = runSuspendCatching {
                        val targetUri = sourceUriString.toUri()
                        if (!ImportUriValidator.isAllowedExternalUri(app, targetUri)) {
                            throw SecurityException("Disallowed source URI for write-back")
                        }
                        val out = app.contentResolver.openOutputStream(targetUri, "wt")
                            ?: throw java.io.IOException("Unable to open output stream for source URI")
                        out.use { output ->
                            updated.file.inputStream().use { input ->
                                input.copyTo(output)
                            }
                            output.flush()
                        }
                    }
                    if (writeOutcome.isSuccess) {
                        savedExternally = true
                    } else {
                        needsSaveAsFallback = true
                        externalError = app.getString(R.string.vm_permission_expired_saved_locally)
                        finalDoc = store.updateSourceLink(
                            docId = updated.id,
                            sourceUri = sourceUriString,
                            sourceWritable = false,
                            sourceDisplayLabel = updated.sourceDisplayLabel,
                        ) ?: updated.copy(sourceWritable = false)
                    }
                } else if (captured.reportReadOnlyExternalFallback && !silent && !sourceUriString.isNullOrBlank() && !updated.sourceWritable) {
                    needsSaveAsFallback = true
                    externalError = app.getString(R.string.vm_readonly_saved_in_library)
                }

                PersistedSaveOutcome(
                    updatedDoc = finalDoc,
                    redactedInSession = captured.redactedInSession,
                    savedExternally = savedExternally,
                    needsSaveAsFallback = needsSaveAsFallback,
                    externalError = externalError,
                )
            }
        } finally {
            runCatching { captured.stagedFile.delete() }
        }
    }

    private suspend fun executeThreePhaseSave(
        capture: SaveCaptureResult,
        silent: Boolean,
    ): SaveEditorResult {
        val captured = when (capture) {
            SaveCaptureResult.NoOpSuccess -> return SaveEditorResult(savedLocally = true)
            is SaveCaptureResult.Failed -> {
                if (capture.notifyUser) {
                    notify(capture.errorMessage)
                }
                return SaveEditorResult(savedLocally = false, errorMessage = capture.errorMessage)
            }
            is SaveCaptureResult.Captured -> capture.inputs
        }
        val outcome = try {
            persistCapturedDocumentOffLock(captured = captured, silent = silent)
        } catch (ce: CancellationException) {
            if (captured.isActiveEditor && silent) {
                synchronized(lock) {
                    if (_editor.value.doc?.id == captured.docId && _editor.value.isAutoSaving) {
                        _editor.value = _editor.value.copy(isAutoSaving = false)
                    }
                }
            }
            throw ce
        }
        val (result, shouldRescheduleAutoSave) = synchronized(lock) {
            val finalDoc = outcome.updatedDoc
            if (finalDoc == null) {
                if (captured.isActiveEditor && silent && _editor.value.doc?.id == captured.docId) {
                    _editor.value = _editor.value.copy(isAutoSaving = false)
                }
                val errMsg = app.getString(R.string.vm_save_document_failed)
                return@synchronized SaveEditorResult(savedLocally = false, errorMessage = errMsg) to false
            }

            var rescheduleAutoSave = false
            val currentEditor = _editor.value
            if (currentEditor.doc?.id == captured.docId) {
                val versionMatches = currentEditor.version == captured.version
                if (versionMatches) {
                    if (outcome.redactedInSession) {
                        clearDocUndoJournalLocked(captured.docId)
                        undoJournalForDoc(finalDoc.id).setSessionContext(
                            finalDoc.id,
                            (currentEditor.workingFile ?: finalDoc.file).absolutePath,
                        )
                    } else {
                        undoJournalForDoc(captured.docId).clearRecoveryPointer()
                    }
                    _editor.value = if (outcome.redactedInSession) {
                        currentEditor.copy(
                            doc = finalDoc,
                            dirty = false,
                            isAutoSaving = false,
                            hasAutoSavedInSession = true,
                            canUndo = false,
                            canRedo = false,
                        )
                    } else {
                        currentEditor.copy(
                            doc = finalDoc,
                            dirty = false,
                            isAutoSaving = false,
                            hasAutoSavedInSession = true,
                        )
                    }
                } else {
                    _editor.value = currentEditor.copy(
                        doc = finalDoc,
                        isAutoSaving = false,
                        hasAutoSavedInSession = true,
                    )
                    rescheduleAutoSave = prefsStore.profile.value.autoSaveEnabled
                }
                syncActiveTabSnapshotLocked(overrideDoc = finalDoc)
            } else {
                val currentSnap = openTabSnapshots[captured.docId]
                if (currentSnap != null) {
                    val versionMatches = currentSnap.version == captured.version
                    if (versionMatches) {
                        if (outcome.redactedInSession) {
                            clearDocUndoJournalLocked(captured.docId)
                        } else {
                            undoJournalForDoc(captured.docId).clearRecoveryPointer()
                        }
                        openTabSnapshots[captured.docId] = currentSnap.copy(
                            doc = finalDoc,
                            dirty = false,
                            hasAutoSavedInSession = true,
                        )
                    } else {
                        openTabSnapshots[captured.docId] = currentSnap.copy(
                            doc = finalDoc,
                            hasAutoSavedInSession = true,
                        )
                    }
                    publishOpenTabsLocked()
                }
            }
            _documents.value = store.documentsFlow.value
            SaveEditorResult(
                savedLocally = true,
                savedExternally = outcome.savedExternally,
                needsSaveAsFallback = outcome.needsSaveAsFallback,
                errorMessage = outcome.externalError,
            ) to rescheduleAutoSave
        }
        if (shouldRescheduleAutoSave) {
            scheduleAutoSaveIfEnabled()
        }
        if (!result.savedLocally) {
            result.errorMessage?.let { notify(it) }
            return result
        }
        val finalDoc = outcome.updatedDoc
        if (finalDoc != null) {
            when {
                captured.isActiveEditor && outcome.needsSaveAsFallback -> notify(
                    outcome.externalError?.let { UiText.DynamicString(it) }
                        ?: UiText.StringResource(R.string.vm_saved_locally_external_failed),
                )
                captured.isActiveEditor && !silent && outcome.savedExternally -> notify(
                    UiText.StringResource(
                        R.string.vm_saved_to_external,
                        finalDoc.sourceDisplayLabel ?: finalDoc.name,
                    ),
                )
                !silent -> notify(UiText.StringResource(R.string.vm_saved_document, finalDoc.name))
            }
        }
        return result
    }

    private suspend fun saveTabOffLockAwait(
        docId: String,
        silent: Boolean,
    ): SaveEditorResult {
        val capture = synchronized(lock) {
            if (_editor.value.doc?.id == docId) {
                autoSaveJob?.cancel()
                autoSaveJob = null
            }
            captureParkedTabSaveInputsLocked(docId = docId, silent = silent)
        }
        return executeThreePhaseSave(capture = capture, silent = silent)
    }

    private suspend fun saveActiveEditorOffLockAwait(
        silent: Boolean,
        overrideDoc: PdfDocument? = null,
    ): SaveEditorResult {
        autoSaveJob?.cancel()
        autoSaveJob = null
        val capture = synchronized(lock) {
            captureActiveSaveInputsLocked(silent = silent, overrideDoc = overrideDoc)
        }
        return executeThreePhaseSave(capture = capture, silent = silent)
    }

    suspend fun saveEditorDetailedAwait(silent: Boolean = false): SaveEditorResult = withContext(Dispatchers.IO) {
        saveActiveEditorOffLockAwait(silent = silent)
    }

    fun exportEditor(uri: Uri, onComplete: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val state = _editor.value
            val doc = state.doc
            val work = state.workingFile ?: doc?.file
            if (work == null || !work.exists()) {
                notify(UiText.StringResource(R.string.vm_export_document_failed))
                withContext(Dispatchers.Main) { onComplete?.invoke(false) }
                return@launch
            }
            val name = doc?.name ?: "Mattar.pdf"
            val encConfig = doc?.let { resolveEncryptionConfig(it) }
            val needsEncryption = (doc?.isEncrypted == true) || encConfig != null
            val tempEncrypted = if (needsEncryption) {
                File(workDir, "export_enc_${UUID.randomUUID()}.pdf")
            } else {
                null
            }
            val ok = try {
                val sourceToExport = if (needsEncryption) {
                    val dest = requireNotNull(tempEncrypted)
                    val targetDoc = requireNotNull(doc)
                    if (!writeProtectedOutput(targetDoc, work, dest)) {
                        null
                    } else {
                        dest
                    }
                } else {
                    work
                }
                if (sourceToExport == null) {
                    false
                } else {
                    runCatching {
                        app.contentResolver.openOutputStream(uri)?.use { output ->
                            sourceToExport.inputStream().use { it.copyTo(output) }
                        } != null
                    }.getOrDefault(false)
                }
            } finally {
                if (tempEncrypted != null) {
                    runCatching { tempEncrypted.delete() }
                }
            }
            notify(
                if (ok) {
                    UiText.StringResource(R.string.vm_exported_document, name)
                } else {
                    UiText.StringResource(R.string.vm_export_document_failed)
                },
            )
            withContext(Dispatchers.Main) { onComplete?.invoke(ok) }
        }
    }

    fun shareFile(): File? {
        val state = _editor.value
        val doc = state.doc
        val work = (state.workingFile ?: doc?.file)?.takeIf { it.exists() }
        if (!state.dirty && doc != null && doc.file.exists()) {
            return doc.file
        }
        if (work == null) return null
        val sharedDir = File(app.cacheDir, "shared").apply { mkdirs() }
        val safeName = SafeFilePaths.sanitizeFileSegment(
            raw = doc?.name ?: "Shared.pdf",
            fallback = "Shared.pdf",
        ).let { if (it.endsWith(".pdf", ignoreCase = true)) it else "$it.pdf" }
        val sharedFile = SafeFilePaths.resolveConfinedFile(
            sharedDir,
            "${UUID.randomUUID()}_$safeName",
        )
        val ok = if (doc != null) {
            writeProtectedOutput(doc, work, sharedFile)
        } else {
            runCatching {
                work.copyTo(sharedFile, overwrite = true)
                sharedFile.exists()
            }.getOrDefault(false)
        }
        if (!ok) {
            runCatching { sharedFile.delete() }
            return null
        }
        return sharedFile
    }

    fun shareFlattenedFile(): File? {
        val state = _editor.value
        val doc = state.doc
        val work = state.workingFile?.takeIf { it.exists() }
        val source = work ?: doc?.file?.takeIf { it.exists() } ?: return null
        val sharedDir = File(app.cacheDir, "shared").apply { mkdirs() }
        val tempFile = SafeFilePaths.resolveConfinedFile(
            sharedDir,
            ".tmp_flat_share_${UUID.randomUUID()}.pdf",
        )
        val flattenedName = flattenedCopyName(doc?.name ?: "Shared.pdf")
        val safeName = SafeFilePaths.sanitizeFileSegment(
            raw = flattenedName,
            fallback = "Flattened.pdf",
        ).let { if (it.endsWith(".pdf", ignoreCase = true)) it else "$it.pdf" }
        val sharedFile = SafeFilePaths.resolveConfinedFile(
            sharedDir,
            "${UUID.randomUUID()}_$safeName",
        )
        try {
            val needsDecrypt = work == null && doc != null && doc.isEncrypted
            val prepared = if (needsDecrypt) {
                val password = sessionPasswords[doc.id]
                password != null &&
                    PdfPasswordHelper.decryptToFile(source, tempFile, password) is PdfDecryptResult.Success &&
                    tempFile.exists() && tempFile.length() > 0L
            } else {
                runCatching {
                    source.copyTo(tempFile, overwrite = true)
                    tempFile.exists() && tempFile.length() > 0L
                }.getOrDefault(false)
            }
            if (!prepared) {
                return null
            }
            val flattenResult = pdfOps.flattenDocumentDetailed(tempFile)
            if (!flattenResult.success) {
                return null
            }
            val ok = if (doc != null) {
                writeProtectedOutput(doc, tempFile, sharedFile)
            } else {
                runCatching {
                    tempFile.copyTo(sharedFile, overwrite = true)
                    sharedFile.exists()
                }.getOrDefault(false)
            }
            if (!ok) {
                runCatching { sharedFile.delete() }
                return null
            }
            return sharedFile
        } catch (t: Throwable) {
            runCatching { sharedFile.delete() }
            if (t is CancellationException) throw t
            return null
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    /**
     * Prepares a print-ready unencrypted PDF reflecting the current editor state,
     * including any pending/unsaved edits, document metadata title, and password-unlocked sessions.
     */
    fun preparePrintFile(): PreparedPrintDocument? {
        val state = _editor.value
        val doc = state.doc
        val work = state.workingFile?.takeIf { it.exists() }
        val source = work ?: doc?.file?.takeIf { it.exists() } ?: return null
        val rawJobName = doc?.name?.removeSuffix(".pdf")?.removeSuffix(".PDF")?.trim().orEmpty()
            .ifBlank { "Mattar PDF" }
        val safeFileSegment = SafeFilePaths.sanitizeFileSegment(
            raw = rawJobName,
            fallback = "Mattar_PDF",
        ).let { if (it.endsWith(".pdf", ignoreCase = true)) it else "$it.pdf" }

        val printDir = File(app.cacheDir, "print").apply { mkdirs() }
        val printFile = SafeFilePaths.resolveConfinedFile(
            printDir,
            "${UUID.randomUUID()}_$safeFileSegment",
        )

        val needsDecrypt = work == null && doc != null && doc.isEncrypted
        val preparedOk = if (needsDecrypt) {
            val password = sessionPasswords[doc.id]
            if (password != null) {
                PdfPasswordHelper.decryptToFile(source, printFile, password) is PdfDecryptResult.Success &&
                    printFile.exists() && printFile.length() > 0L
            } else {
                false
            }
        } else {
            runCatching {
                source.copyTo(printFile, overwrite = true)
                printFile.exists() && printFile.length() > 0L
            }.getOrDefault(false)
        }
        if (!preparedOk) {
            runCatching { printFile.delete() }
            return null
        }
        val metadataTitle = runCatching { pdfOps.getMetadata(printFile).title.trim() }.getOrDefault("")
        val resolvedPageCount = state.pageCount.takeIf { it > 0 }
            ?: doc?.pageCount?.takeIf { it > 0 }
            ?: android.print.PrintDocumentInfo.PAGE_COUNT_UNKNOWN
        return PreparedPrintDocument(
            file = printFile,
            jobName = metadataTitle.ifBlank { rawJobName },
            isTemporary = true,
            pageCount = resolvedPageCount,
        )
    }

    private data class DocumentLinksKey(
        val documentKey: String,
        val version: Int,
    )

    private val linkIndexLock = Any()
    private var cachedLinkIndexKey: DocumentLinksKey? = null
    private var cachedLinkIndex: Map<Int, List<PdfLinkAnnotation>>? = null
    private var inFlightLinkIndexKey: DocumentLinksKey? = null
    private var inFlightLinkIndex: CompletableDeferred<Map<Int, List<PdfLinkAnnotation>>>? = null
    private var inFlightLinkIndexJob: Job? = null

    private fun clearLinkIndex() {
        val jobToCancel: Job?
        val deferredToCancel: CompletableDeferred<Map<Int, List<PdfLinkAnnotation>>>?
        synchronized(linkIndexLock) {
            cachedLinkIndexKey = null
            cachedLinkIndex = null
            inFlightLinkIndexKey = null
            jobToCancel = inFlightLinkIndexJob
            inFlightLinkIndexJob = null
            deferredToCancel = inFlightLinkIndex
            inFlightLinkIndex = null
        }
        jobToCancel?.cancel()
        deferredToCancel?.cancel()
    }

    private fun seedLinkIndex(
        documentKey: String,
        version: Int,
        links: List<PdfLinkAnnotation>,
    ) {
        val key = DocumentLinksKey(documentKey, version)
        val byPage = links.groupBy { it.pageIndex }.filterValues { it.isNotEmpty() }
        val jobToCancel: Job?
        val deferredToComplete: CompletableDeferred<Map<Int, List<PdfLinkAnnotation>>>?
        synchronized(linkIndexLock) {
            cachedLinkIndexKey = key
            cachedLinkIndex = byPage
            if (inFlightLinkIndexKey == key) {
                deferredToComplete = inFlightLinkIndex
                jobToCancel = inFlightLinkIndexJob
                inFlightLinkIndexKey = null
                inFlightLinkIndex = null
                inFlightLinkIndexJob = null
            } else {
                deferredToComplete = null
                jobToCancel = null
            }
        }
        deferredToComplete?.complete(byPage)
        jobToCancel?.cancel()
    }

    suspend fun loadLinksForPage(pageIndex: Int): List<PdfLinkAnnotation> {
        val state = _editor.value
        val doc = state.doc
        val file = (state.workingFile ?: doc?.file)?.takeIf { it.exists() } ?: return emptyList()
        val docKey = doc?.id ?: file.absolutePath
        val key = DocumentLinksKey(docKey, state.version)

        var supersededJob: Job? = null
        var supersededDeferred: CompletableDeferred<Map<Int, List<PdfLinkAnnotation>>>? = null
        var startedDeferred: CompletableDeferred<Map<Int, List<PdfLinkAnnotation>>>? = null
        val deferred: CompletableDeferred<Map<Int, List<PdfLinkAnnotation>>> = synchronized(linkIndexLock) {
            if (cachedLinkIndexKey == key) {
                cachedLinkIndex?.let { return it[pageIndex].orEmpty() }
            }
            if (inFlightLinkIndexKey == key) {
                inFlightLinkIndex?.let { return@synchronized it }
            }
            if (cachedLinkIndexKey != key) {
                cachedLinkIndexKey = null
                cachedLinkIndex = null
            }
            if (inFlightLinkIndexKey != null && inFlightLinkIndexKey != key) {
                supersededJob = inFlightLinkIndexJob
                supersededDeferred = inFlightLinkIndex
                inFlightLinkIndexKey = null
                inFlightLinkIndex = null
                inFlightLinkIndexJob = null
            }
            val newDeferred = CompletableDeferred<Map<Int, List<PdfLinkAnnotation>>>()
            inFlightLinkIndexKey = key
            inFlightLinkIndex = newDeferred
            startedDeferred = newDeferred
            newDeferred
        }

        supersededJob?.cancel()
        supersededDeferred?.cancel()

        val ownedDeferred = startedDeferred
        if (ownedDeferred != null) {
            val password = if (state.workingFile == null && doc != null && doc.isEncrypted) {
                sessionPasswords[doc.id]
            } else {
                null
            }
            val job = viewModelScope.launch(Dispatchers.IO) {
                try {
                    val extracted = pdfOps.extractLinkAnnotations(
                        file = file,
                        pageIndices = null,
                        password = password,
                    )
                    val byPage = extracted.groupBy { it.pageIndex }.filterValues { it.isNotEmpty() }
                    synchronized(linkIndexLock) {
                        if (inFlightLinkIndex === ownedDeferred) {
                            cachedLinkIndexKey = key
                            cachedLinkIndex = byPage
                            inFlightLinkIndexKey = null
                            inFlightLinkIndex = null
                            inFlightLinkIndexJob = null
                        }
                    }
                    ownedDeferred.complete(byPage)
                } catch (ce: CancellationException) {
                    synchronized(linkIndexLock) {
                        if (inFlightLinkIndex === ownedDeferred) {
                            inFlightLinkIndexKey = null
                            inFlightLinkIndex = null
                            inFlightLinkIndexJob = null
                        }
                    }
                    ownedDeferred.cancel(ce)
                    throw ce
                } catch (e: Exception) {
                    android.util.Log.w("AppViewModel", "Failed to extract PDF link annotations", e)
                    synchronized(linkIndexLock) {
                        if (inFlightLinkIndex === ownedDeferred) {
                            inFlightLinkIndexKey = null
                            inFlightLinkIndex = null
                            inFlightLinkIndexJob = null
                        }
                    }
                    ownedDeferred.complete(emptyMap())
                }
            }
            synchronized(linkIndexLock) {
                if (inFlightLinkIndex === ownedDeferred) {
                    inFlightLinkIndexJob = job
                }
            }
        }

        val index = deferred.await()
        return index[pageIndex].orEmpty()
    }

    fun flattenCurrentDocument(
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<Unit>) -> Unit)? = null,
        onComplete: ((Boolean) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        targetDocIds = listOfNotNull(_editor.value.doc?.id),
        onProgress = onProgress,
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { docName ->
            val msg = app.getString(R.string.vm_tool_operation_in_progress, docName)
            if (onOutcome != null) onOutcome(ToolOperationOutcome.Info(msg)) else notify(msg)
            onComplete?.invoke(false)
        },
    ) {
        reportProgress(null)
        var lastResult: PdfDocumentOperations.FlattenResult? = null
        val ok = mutate(
            label = "Flatten document",
            successMessage = {
                val res = lastResult
                if (res != null) {
                    formatViewerFlattenMessage(res).asString(app)
                } else {
                    app.getString(R.string.vm_flatten_changes_permanent)
                }
            },
        ) { file ->
            val res = pdfOps.flattenDocumentDetailed(file, ensureActive = ::ensureActive)
            lastResult = res
            res.success
        }
        ensureActive()
        reportProgress(1f)
        val outcome = if (ok) {
            ToolOperationOutcome.Success(Unit)
        } else {
            ToolOperationOutcome.Failed(app.getString(R.string.vm_flatten_failed))
        }
        withContext(Dispatchers.Main) {
            onOutcome?.invoke(outcome)
            onComplete?.invoke(ok)
        }
    }

    fun flattenCurrentDocumentAsCopy(
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<PdfDocument>) -> Unit)? = null,
        onComplete: ((PdfDocument?) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        targetDocIds = listOfNotNull(_editor.value.doc?.id),
        onProgress = onProgress,
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { docName ->
            val msg = app.getString(R.string.vm_tool_operation_in_progress, docName)
            if (onOutcome != null) onOutcome(ToolOperationOutcome.Info(msg)) else notify(msg)
            onComplete?.invoke(null)
        },
    ) {
        val state = _editor.value
        val doc = state.doc
        val work = state.workingFile?.takeIf { it.exists() }
        val source = work ?: doc?.file?.takeIf { it.exists() }
        if (doc == null || source == null) {
            val err = app.getString(R.string.vm_flatten_failed)
            if (onOutcome == null) notify(err)
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                onComplete?.invoke(null)
            }
            return@launchCancellableToolOperation
        }
        val (flattenResult, savedDoc) = withBusy(app.getString(R.string.vm_busy_flattening, doc.name)) {
            val temp = File(workDir, "flat_copy_${UUID.randomUUID()}.pdf")
            var reencTemp: File? = null
            try {
                ensureActive()
                reportProgress(0.15f)
                val password = sessionPasswords[doc.id]
                val needsDecrypt = work == null && doc.isEncrypted
                val ready = if (needsDecrypt) {
                    password != null &&
                        PdfPasswordHelper.decryptToFile(source, temp, password) is PdfDecryptResult.Success &&
                        temp.exists() && temp.length() > 0L
                } else {
                    source.copyTo(temp, overwrite = true)
                    temp.exists() && temp.length() > 0L
                }
                ensureActive()
                reportProgress(0.5f)
                val res = if (ready) {
                    pdfOps.flattenDocumentDetailed(temp, ensureActive = ::ensureActive)
                } else {
                    PdfDocumentOperations.FlattenResult(success = false)
                }
                ensureActive()
                reportProgress(0.85f)
                val outDoc = if (res.success) {
                    val encPolicy = resolveEncryptionConfig(doc)
                    val finalSource = if (encPolicy != null || doc.isEncrypted) {
                        val reenc = File(workDir, "flat_copy_enc_${UUID.randomUUID()}.pdf")
                        if (encPolicy != null && PdfPasswordHelper.encryptFile(temp, reenc, encPolicy)) {
                            reencTemp = reenc
                            reenc
                        } else {
                            runCatching { reenc.delete() }
                            null
                        }
                    } else {
                        temp
                    }
                    if (finalSource == null) {
                        null
                    } else {
                        val id = UUID.randomUUID().toString()
                        val name = SafeFilePaths.sanitizeDocumentName(flattenedCopyName(doc.name), "Flattened.pdf")
                        val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
                        val safeFileName = SafeFilePaths.sanitizeFileSegment(name, "Flattened.pdf")
                        val dest = SafeFilePaths.resolveConfinedFile(docsDir, "${id}_$safeFileName")
                        finalSource.copyTo(dest, overwrite = true)
                        store.registerNewDocument(
                            id = id,
                            name = name,
                            file = dest,
                            knownPageCount = state.pageCount.takeIf { it > 0 } ?: doc.pageCount.takeIf { it > 0 },
                            isEncrypted = encPolicy != null,
                        ).also { registered ->
                            if (registered == null) {
                                runCatching { dest.delete() }
                            } else {
                                if (encPolicy != null && password != null) {
                                    sessionPasswords[registered.id] = password
                                    sessionEncryptionPolicies[registered.id] = encPolicy
                                }
                                requestSystemSave(listOf(registered))
                            }
                        }
                    }
                } else {
                    null
                }
                reportProgress(1f)
                res to outDoc
            } finally {
                runCatching { temp.delete() }
                reencTemp?.let { runCatching { it.delete() } }
                if (isActive) refresh()
            }
        }
        if (savedDoc != null) {
            notify(formatLibraryFlattenMessage(savedDoc.name, flattenResult, savedAsCopy = true))
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Success(savedDoc))
                onComplete?.invoke(savedDoc)
            }
        } else {
            val err = store.consumeLastStorageError() ?: app.getString(R.string.vm_flatten_failed)
            if (onOutcome == null) notify(err)
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                onComplete?.invoke(null)
            }
        }
    }

    private data class CachedPageTextKey(
        val documentKey: String,
        val pageIndex: Int,
    )

    private data class CachedPageText(
        val original: String,
        val lowercased: String,
    ) {
        // Charge both UTF-16 strings plus an entry allowance, even for empty pages.
        val weight: Int = (128L + 2L * (original.length.toLong() + lowercased.length))
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun searchCacheDocumentKey(state: EditorUiState): String? {
        (state.workingFile ?: state.doc?.file)?.absolutePath?.let { return it }
        state.doc?.id?.let { return it }
        return state.session?.let { "session:${System.identityHashCode(it)}" }
    }

    private fun getOrExtractPageText(
        documentKey: String?,
        work: File?,
        session: PdfDocumentSession?,
        pageIndex: Int,
    ): CachedPageText {
        val cacheKey = documentKey?.let { CachedPageTextKey(it, pageIndex) }
        if (cacheKey != null) {
            pageTextCache[cacheKey]?.let { return it }
        }
        val epochBefore = pageTextCacheEpoch.get()
        val text = extractPageTextForSearch(work, session, pageIndex)
        val entry = CachedPageText(
            original = text,
            lowercased = text.lowercase(),
        )
        if (cacheKey != null && entry.weight <= SEARCH_CACHE_BYTES) {
            synchronized(pageTextCacheLock) {
                if (pageTextCacheEpoch.get() == epochBefore) {
                    pageTextCache.put(cacheKey, entry)
                }
            }
        }
        return entry
    }

    private fun extractPageTextForSearch(
        work: File?,
        session: PdfDocumentSession?,
        pageIndex: Int,
    ): String {
        searchPageTextExtractor?.let { extractor ->
            return extractor(work, session, pageIndex)
        }
        val rb = rustBackend
        return if (rb != null && work != null) {
            runCatching { rb.extractPageText(work, pageIndex) }.getOrNull()
                ?: session?.extractText(pageIndex).orEmpty()
        } else {
            session?.extractText(pageIndex).orEmpty()
        }
    }

    private fun invalidatePageTextCache(documentKey: String?, pages: Set<Int>) {
        if (pages.isEmpty()) return
        if (documentKey == null) {
            clearPageTextCache()
            return
        }
        synchronized(pageTextCacheLock) {
            pageTextCacheEpoch.incrementAndGet()
            for (page in pages) {
                pageTextCache.remove(CachedPageTextKey(documentKey, page))
            }
        }
    }

    private fun clearPageTextCache() {
        synchronized(pageTextCacheLock) {
            pageTextCacheEpoch.incrementAndGet()
            pageTextCache.evictAll()
        }
    }

    internal fun cachedPageTextCountForTesting(): Int = pageTextCache.snapshot().size

    internal fun hasCachedPageTextForTesting(pageIndex: Int): Boolean {
        val documentKey = searchCacheDocumentKey(_editor.value) ?: return false
        return pageTextCache.snapshot().containsKey(CachedPageTextKey(documentKey, pageIndex))
    }

    suspend fun searchPage(
        query: String,
        matchCase: Boolean,
        offset: Int,
    ): SearchPage = searchPage(query, matchCase, matchWholeWord = false, offset = offset)

    suspend fun searchPage(
        query: String,
        matchCase: Boolean,
        matchWholeWord: Boolean,
        offset: Int,
    ): SearchPage {
        // Look one match ahead so an exact multiple of the page size never offers an empty page.
        val hits = search(query, matchCase, DEFAULT_MAX_SEARCH_HITS + 1, offset, matchWholeWord)
        return SearchPage(hits.take(DEFAULT_MAX_SEARCH_HITS), hits.size > DEFAULT_MAX_SEARCH_HITS)
    }

    suspend fun search(
        query: String,
        matchCase: Boolean = false,
        maxHits: Int = DEFAULT_MAX_SEARCH_HITS,
        offset: Int = 0,
        matchWholeWord: Boolean = false,
    ): List<SearchHit> = withContext(Dispatchers.IO) {
        val state = _editor.value
        val work = state.workingFile ?: state.doc?.file
        val session = state.session
        val totalPages = session?.pageCount ?: state.pageCount
        val trimmedQuery = query.trim()
        if (totalPages <= 0 || trimmedQuery.isEmpty() || maxHits <= 0) return@withContext emptyList()
        val needle = if (matchCase) trimmedQuery else trimmedQuery.lowercase()
        val documentKey = searchCacheDocumentKey(state)
        val hits = mutableListOf<SearchHit>()
        var remainingSkip = offset.coerceAtLeast(0)
        var blocksByPage: Map<Int, List<PdfTextBlock>>? = null
        val extractedSearchBlocks = HashMap<Int, List<PdfTextBlock>>()
        for (page in 0 until totalPages) {
            ensureActive()
            val cachedText = getOrExtractPageText(documentKey, work, session, page)
            val text = cachedText.original
            if (text.isBlank()) continue
            val haystack = if (matchCase) text else cachedText.lowercased
            var index = com.mattar.app.features.viewer.findNextSearchMatch(
                haystack = haystack,
                needle = needle,
                startIndex = 0,
                matchWholeWord = matchWholeWord,
            )
            var skippedOnPage = 0
            while (index >= 0 && remainingSkip > 0) {
                ensureActive()
                remainingSkip--
                skippedOnPage++
                index = com.mattar.app.features.viewer.findNextSearchMatch(
                    haystack = haystack,
                    needle = needle,
                    startIndex = index + needle.length,
                    matchWholeWord = matchWholeWord,
                )
            }
            if (index < 0) continue

            // Extract reading-order blocks on demand when Read mode or unhydrated pages lack textBlocks.
            val pageBlocks = extractedSearchBlocks[page] ?: run {
                val fromWork = work?.takeIf { it.isFile }?.let { file ->
                    extractTextBlocksForPageUnified(file, page, readingOrder = true)
                }.orEmpty()
                val resolved = if (fromWork.isNotEmpty()) {
                    fromWork
                } else {
                    val groupedBlocks = blocksByPage ?: state.textBlocks.groupBy { it.pageIndex }.also {
                        blocksByPage = it
                    }
                    groupedBlocks[page].orEmpty()
                }
                extractedSearchBlocks[page] = resolved
                resolved
            }
            val pageMatchBounds = computeSearchMatchBounds(
                blocks = pageBlocks,
                query = trimmedQuery,
                matchCase = matchCase,
                skip = skippedOnPage,
                limit = maxHits - hits.size,
                matchWholeWord = matchWholeWord,
            )
            var pageMatchIdx = 0
            while (index >= 0 && hits.size < maxHits) {
                ensureActive()
                val start = (index - 36).coerceIn(0, text.length)
                val end = (index + trimmedQuery.length + 48).coerceAtMost(text.length)
                val snippet = text.substring(start, end).replace('\n', ' ').trim()
                val bounds = pageMatchBounds.getOrNull(pageMatchIdx).orEmpty()
                hits += SearchHit(
                    pageIndex = page,
                    snippet = snippet,
                    matchStart = index,
                    matchBounds = bounds,
                )
                pageMatchIdx++
                val nextFrom = index + needle.length
                index = if (hits.size < maxHits && nextFrom <= haystack.length) {
                    com.mattar.app.features.viewer.findNextSearchMatch(
                        haystack = haystack,
                        needle = needle,
                        startIndex = nextFrom,
                        matchWholeWord = matchWholeWord,
                    )
                } else {
                    -1
                }
            }
            if (hits.size >= maxHits) break
        }
        hits
    }

    internal fun computeSearchMatchBounds(
        blocks: List<PdfTextBlock>,
        query: String,
        matchCase: Boolean,
        skip: Int = 0,
        limit: Int = Int.MAX_VALUE,
        matchWholeWord: Boolean = false,
    ): List<List<RectF>> {
        val trimmedQuery = query.trim()
        if (blocks.isEmpty() || trimmedQuery.isEmpty()) return emptyList()
        val needle = if (matchCase) trimmedQuery else trimmedQuery.lowercase()
        val results = mutableListOf<List<RectF>>()
        var remainingSkip = skip
        for (block in blocks) {
            if (block.lines.isNotEmpty()) {
                val joinedBuilder = StringBuilder()
                val lineRanges = ArrayList<Pair<IntRange, com.mattar.app.model.PdfTextLine>>(block.lines.size)
                block.lines.forEachIndexed { lineIdx, line ->
                    if (lineIdx > 0) joinedBuilder.append('\n')
                    val startOff = joinedBuilder.length
                    joinedBuilder.append(line.text)
                    lineRanges.add((startOff until (startOff + line.text.length)) to line)
                }
                val joined = joinedBuilder.toString()
                val joinedHaystack = if (matchCase) joined else joined.lowercase()
                var from = 0
                var matchedInJoined = false
                while (true) {
                    val idx = com.mattar.app.features.viewer.findNextSearchMatch(
                        haystack = joinedHaystack,
                        needle = needle,
                        startIndex = from,
                        matchWholeWord = matchWholeWord,
                    )
                    if (idx < 0) break
                    matchedInJoined = true
                    val endIdx = (idx + needle.length).coerceAtMost(joined.length)
                    from = idx + needle.length
                    if (remainingSkip > 0) {
                        remainingSkip--
                        continue
                    }
                    val rects = ArrayList<RectF>(2)
                    for ((range, line) in lineRanges) {
                        val overlapStart = maxOf(idx, range.first)
                        val overlapEnd = minOf(endIdx, range.last + 1)
                        if (overlapStart < overlapEnd) {
                            computeLineMatchRect(
                                line = line,
                                startIdx = overlapStart - range.first,
                                endIdx = overlapEnd - range.first,
                            )?.let(rects::add)
                        }
                    }
                    if (rects.isNotEmpty()) {
                        results += rects
                        if (results.size >= limit) return results
                    }
                }
                if (matchedInJoined) continue
            }
            val blockHaystack = if (matchCase) block.text else block.text.lowercase()
            var from = 0
            while (true) {
                val idx = com.mattar.app.features.viewer.findNextSearchMatch(
                    haystack = blockHaystack,
                    needle = needle,
                    startIndex = from,
                    matchWholeWord = matchWholeWord,
                )
                if (idx < 0) break
                from = idx + needle.length
                if (remainingSkip > 0) {
                    remainingSkip--
                    continue
                }
                val fallbackRect = RectF(
                    block.x,
                    block.y,
                    block.x + block.width,
                    block.y + block.height,
                )
                results += listOf(fallbackRect)
                if (results.size >= limit) return results
            }
        }
        return results
    }

    private fun computeLineMatchRect(
        line: com.mattar.app.model.PdfTextLine,
        startIdx: Int,
        endIdx: Int,
    ): RectF? {
        val len = line.text.length
        if (len <= 0) return null
        val safeStart = startIdx.coerceIn(0, len)
        val safeEnd = endIdx.coerceIn(safeStart, len)
        if (safeStart < safeEnd && line.charBounds.size == len) {
            var left = Float.POSITIVE_INFINITY
            var top = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            var bottom = Float.NEGATIVE_INFINITY
            for (i in safeStart until safeEnd) {
                val cb = line.charBounds[i]
                if (cb.width() > 0f || cb.height() > 0f) {
                    if (cb.left < left) left = cb.left
                    if (cb.top < top) top = cb.top
                    if (cb.right > right) right = cb.right
                    if (cb.bottom > bottom) bottom = cb.bottom
                }
            }
            if (left.isFinite() && right > left && bottom > top) {
                return RectF(left, top, right, bottom)
            }
        }
        val b = line.bounds
        if (b.width() <= 0f || b.height() <= 0f) return null
        val startFrac = (safeStart.toFloat() / len).coerceIn(0f, 1f)
        val endFrac = (safeEnd.toFloat() / len).coerceIn(startFrac, 1f)
        val matchLeft = b.left + b.width() * startFrac
        val matchRight = (b.left + b.width() * endFrac).coerceAtLeast(matchLeft + 4f)
        return RectF(matchLeft, b.top, matchRight, b.bottom)
    }

    suspend fun replaceTextInDocument(
        findQuery: String,
        replaceWith: String,
        matchCase: Boolean = false,
        matchWholeWord: Boolean = false,
    ): Int = withContext(Dispatchers.IO) {
        if (findQuery.isBlank()) return@withContext 0
        val state = _editor.value
        val rb = rustBackend ?: return@withContext 0
        val workFile = state.workingFile?.takeIf { it.exists() }
        val blocks = if (!state.isEditorHydrated && workFile != null) {
            runSuspendCatching {
                rb.extractDocumentTextBlocksIsolated(workFile, readingOrder = false).blocks
            }.getOrDefault(state.textBlocks).ifEmpty { state.textBlocks }
        } else {
            state.textBlocks
        }
        if (blocks.isEmpty()) return@withContext 0
        val candidates = blocks.filter {
            com.mattar.app.features.viewer.findNextSearchMatch(
                haystack = it.text,
                needle = findQuery,
                startIndex = 0,
                matchWholeWord = matchWholeWord,
                ignoreCase = !matchCase,
            ) >= 0
        }
        if (candidates.isEmpty()) return@withContext 0

        var replacedOccurrences = 0
        var appliedBlocks = 0
        mutate(
            label = "Find & replace",
            isTextOnly = true,
            silentSuccess = true,
        ) { work ->
            val planned = candidates.mapNotNull { block ->
                val text = block.text
                val builder = StringBuilder(text.length)
                var from = 0
                var matches = 0
                while (from <= text.length) {
                    val idx = com.mattar.app.features.viewer.findNextSearchMatch(
                        haystack = text,
                        needle = findQuery,
                        startIndex = from,
                        matchWholeWord = matchWholeWord,
                        ignoreCase = !matchCase,
                    )
                    if (idx < 0) {
                        builder.append(text, from, text.length)
                        break
                    }
                    builder.append(text, from, idx)
                    builder.append(replaceWith)
                    matches++
                    from = idx + findQuery.length
                }
                if (matches == 0) {
                    null
                } else {
                    matches to replacementTextEditRequest(block, builder.toString())
                }
            }
            if (planned.isEmpty()) return@mutate false
            val batchResult = rb.commitTextEditsBatch(
                file = work,
                requests = planned.map { it.second },
            )
            if (!batchResult.saved) return@mutate false
            batchResult.outcomes.forEachIndexed { index, outcome ->
                if (outcome is com.mattar.app.pdf.TextEditOutcome.Applied) {
                    replacedOccurrences += planned[index].first
                    appliedBlocks++
                }
            }
            appliedBlocks > 0
        }
        replacedOccurrences
    }

    // ---------------------------------------------------------------------------------------------
    // Tools
    // ---------------------------------------------------------------------------------------------

    private inner class ToolRunnerScope(
        private val operationJob: kotlinx.coroutines.CompletableJob,
        private val reportProgressFn: (Float?) -> Unit,
    ) {
        val isActive: Boolean
            get() = operationJob.isActive

        fun ensureActive() {
            if (!operationJob.isActive) throw CancellationException()
        }

        fun reportProgress(fraction: Float?) {
            reportProgressFn(fraction)
        }

        fun reportDeterminateProgress(fraction: Float) {
            reportProgressFn(fraction)
        }

        suspend fun <T> withBusy(
            status: String = app.getString(R.string.vm_busy_processing_pdf),
            block: suspend () -> T,
        ): T = this@AppViewModel.withBusy(status = status, showGlobalOverlay = false) { block() }
    }

    private fun wrapDeterminateProgress(onProgress: ((Float) -> Unit)?): ((Float?) -> Unit)? {
        if (onProgress == null) return null
        return { fraction ->
            if (fraction != null) {
                onProgress(fraction)
            }
        }
    }

    private fun launchCancellableToolOperation(
        unlockDocs: List<PdfDocument> = emptyList(),
        unlockActionLabel: String = "",
        targetDocIds: Collection<String> = unlockDocs.map { it.id },
        onProgress: ((Float?) -> Unit)? = null,
        onUnlockCancelled: (() -> Unit)? = null,
        onExecutionCancelled: (() -> Unit)? = null,
        onBusyConflict: ((String) -> Unit)? = null,
        beforeUnlock: (suspend () -> Boolean)? = null,
        block: suspend ToolRunnerScope.() -> Unit,
    ): Job {
        val operationJob = Job(viewModelScope.coroutineContext[Job])
        val guardedIds = targetDocIds.filter { it.isNotBlank() }.distinct()
        if (guardedIds.isNotEmpty()) {
            val conflict = synchronized(activeToolOpsLock) {
                val hasActive = guardedIds.any { id ->
                    val existing = activeToolOpsByDocId[id]
                    if (existing != null && existing.isActive) {
                        true
                    } else {
                        if (existing != null) activeToolOpsByDocId.remove(id)
                        false
                    }
                }
                if (hasActive) {
                    true
                } else {
                    for (id in guardedIds) {
                        activeToolOpsByDocId[id] = operationJob
                    }
                    false
                }
            }
            if (conflict) {
                val msg = app.getString(R.string.vm_tool_operation_in_progress)
                if (onBusyConflict != null) {
                    onBusyConflict(msg)
                } else {
                    notify(msg)
                }
                operationJob.complete()
                return operationJob
            }
        }

        val cancelledCallbackFired = AtomicBoolean(false)
        operationJob.invokeOnCompletion { cause ->
            if (guardedIds.isNotEmpty()) {
                synchronized(activeToolOpsLock) {
                    for (id in guardedIds) {
                        if (activeToolOpsByDocId[id] === operationJob) {
                            activeToolOpsByDocId.remove(id)
                        }
                    }
                }
            }
            if (cause is CancellationException) {
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    if (pendingPasswordOwnerJob === operationJob) {
                        clearToolPasswordPrompt()
                    }
                    if (cancelledCallbackFired.compareAndSet(false, true)) {
                        onExecutionCancelled?.invoke()
                    }
                }
            }
        }

        val reportProgress: (Float?) -> Unit = { fraction ->
            if (onProgress != null) {
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    if (operationJob.isActive) {
                        onProgress(fraction?.coerceIn(0f, 1f))
                    }
                }
            }
        }
        val scope = ToolRunnerScope(operationJob, reportProgress)
        val startExecution = {
            if (operationJob.isActive) {
                viewModelScope.launch(operationJob + Dispatchers.IO) {
                    try {
                        scope.block()
                    } finally {
                        operationJob.complete()
                    }
                }
            }
        }
        val launchWithUnlockGate = {
            if (unlockDocs.isNotEmpty()) {
                requireUnlockedForToolInternal(
                    docs = unlockDocs,
                    actionLabel = unlockActionLabel,
                    ownerJob = operationJob,
                    onCancelled = {
                        if (cancelledCallbackFired.compareAndSet(false, true)) {
                            onUnlockCancelled?.invoke()
                        }
                        operationJob.cancel()
                    },
                ) {
                    startExecution()
                }
            } else {
                startExecution()
            }
        }
        if (beforeUnlock != null) {
            viewModelScope.launch(operationJob) {
                val proceed = withContext(Dispatchers.IO) { beforeUnlock() }
                if (!operationJob.isActive) return@launch
                if (!proceed) {
                    operationJob.complete()
                    return@launch
                }
                launchWithUnlockGate()
            }
        } else {
            launchWithUnlockGate()
        }
        return operationJob
    }

    fun compressDocumentWithConfig(
        doc: PdfDocument,
        config: CompressionConfig,
        saveAsCopy: Boolean = true,
        onProgress: ((Float) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((CompressionOutcome) -> Unit)? = null,
        onComplete: ((PdfDocument?) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        unlockDocs = listOf(doc),
        unlockActionLabel = "Compress",
        targetDocIds = listOf(doc.id),
        onProgress = wrapDeterminateProgress(onProgress),
        onUnlockCancelled = {
            onOutcome?.invoke(CompressionOutcome.Cancelled)
            if (onCancelled != null) onCancelled() else onComplete?.invoke(null)
        },
        onExecutionCancelled = {
            onOutcome?.invoke(CompressionOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { msg ->
            if (onOutcome == null) notify(msg)
            onOutcome?.invoke(CompressionOutcome.Failed(msg))
            onComplete?.invoke(null)
        },
    ) {
        val optimized = File(workDir, "optimized_${UUID.randomUUID()}_${doc.id}.pdf")
        var failureMessage: String? = null
        var alreadyOptimizedMessage: String? = null
        var outDoc: PdfDocument? = null
        var stats: CompressionResult? = null
        withBusy(app.getString(R.string.vm_busy_compressing, doc.name)) {
            try {
                ensureActive()
                val password = sessionPasswords[doc.id]
                val encConfig = resolveEncryptionConfig(doc)
                val result = compressionPipeline.compress(
                    inputFile = doc.file,
                    outputFile = optimized,
                    config = config,
                    onProgress = ::reportDeterminateProgress,
                    password = password,
                    encryptionConfig = encConfig,
                )
                ensureActive()
                stats = result.getOrNull()
                val resolvedStats = stats
                if (result.isFailure || resolvedStats == null) {
                    failureMessage = result.exceptionOrNull()?.let {
                        PlainLanguageErrorMapper.mapOperationFailure(it).asString(app)
                    } ?: app.getString(R.string.vm_compress_failed, doc.name)
                    return@withBusy
                }
                if (resolvedStats.wasAlreadyOptimized || resolvedStats.compressedSizeBytes >= resolvedStats.originalSizeBytes) {
                    alreadyOptimizedMessage = app.getString(R.string.vm_compress_already_optimized)
                    return@withBusy
                }
                if (!optimized.exists()) {
                    failureMessage = app.getString(R.string.vm_compress_failed, doc.name)
                    return@withBusy
                }
                val expectsEncrypted = doc.isEncrypted || encConfig != null || !password.isNullOrEmpty()
                val outEncrypted = if (expectsEncrypted) {
                    PdfPasswordHelper.isPasswordProtected(optimized)
                } else {
                    false
                }
                if (doc.isEncrypted && !outEncrypted) {
                    failureMessage = app.getString(R.string.vm_compress_failed, doc.name)
                    return@withBusy
                }
                ensureActive()
                val knownPages = doc.pageCount.takeIf { it > 0 }
                outDoc = if (saveAsCopy) {
                    val id = UUID.randomUUID().toString()
                    val name = SafeFilePaths.sanitizeDocumentName("Compressed - ${doc.name}", "Compressed.pdf")
                    val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
                    val safeFileName = SafeFilePaths.sanitizeFileSegment(name, "Compressed.pdf")
                    val dest = SafeFilePaths.resolveConfinedFile(docsDir, "${id}_$safeFileName")
                    optimized.copyTo(dest, overwrite = true)
                    store.registerNewDocument(id, name, dest, knownPageCount = knownPages, isEncrypted = outEncrypted)
                        ?.also { created ->
                            if (outEncrypted && password != null) {
                                sessionPasswords[created.id] = password
                                (encConfig ?: sessionEncryptionPolicies[doc.id])?.let {
                                    sessionEncryptionPolicies[created.id] = it
                                }
                            }
                            requestSystemSave(listOf(created))
                        }
                } else {
                    store.replaceFile(doc, optimized, knownPageCount = knownPages, isEncrypted = outEncrypted)
                }
                if (outDoc == null) {
                    failureMessage = store.consumeLastStorageError()
                        ?: app.getString(R.string.vm_save_compressed_failed)
                }
                refresh()
            } finally {
                runCatching { optimized.delete() }
            }
        }
        val resolvedOut = outDoc
        val resolvedStats = stats
        val resolvedAlreadyOptimized = alreadyOptimizedMessage
        val resolvedFailure = failureMessage
        val outcome: CompressionOutcome = when {
            resolvedAlreadyOptimized != null -> {
                if (onOutcome == null) notify(resolvedAlreadyOptimized)
                CompressionOutcome.AlreadyOptimized(resolvedAlreadyOptimized)
            }
            resolvedFailure != null -> {
                if (onOutcome == null) notify(resolvedFailure)
                CompressionOutcome.Failed(resolvedFailure)
            }
            resolvedOut != null && resolvedStats != null -> {
                val savedBytes = (resolvedStats.originalSizeBytes - resolvedStats.compressedSizeBytes).coerceAtLeast(0L)
                val pct = resolvedStats.savingsPercent.toInt()
                notify(
                    message = UiText.StringResource(
                        R.string.vm_compressed_summary,
                        doc.name,
                        com.mattar.app.model.formatBytes(savedBytes),
                        pct,
                    ),
                    postSystemNotificationTitle = UiText.StringResource(R.string.vm_compression_complete_title),
                )
                CompressionOutcome.Compressed(resolvedOut, resolvedStats)
            }
            else -> {
                val msg = store.consumeLastStorageError()
                    ?: app.getString(R.string.vm_save_compressed_failed)
                if (onOutcome == null) notify(msg)
                CompressionOutcome.Failed(msg)
            }
        }
        withContext(Dispatchers.Main) {
            onOutcome?.invoke(outcome)
            onComplete?.invoke(resolvedOut)
        }
    }

    fun splitDocumentByRanges(
        doc: PdfDocument,
        ranges: List<IntRange>,
        extractIntoSingleDoc: Boolean = false,
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<List<PdfDocument>>) -> Unit)? = null,
        onComplete: ((List<PdfDocument>) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        unlockDocs = listOf(doc),
        unlockActionLabel = "Split",
        targetDocIds = listOf(doc.id),
        onProgress = onProgress,
        onUnlockCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            if (onCancelled != null) onCancelled() else onComplete?.invoke(emptyList())
        },
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { msg ->
            if (onOutcome == null) notify(msg)
            onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
            onComplete?.invoke(emptyList())
        },
    ) {
        val created = mutableListOf<PdfDocument>()
        reportProgress(0.1f)
        withBusy(app.getString(R.string.vm_busy_splitting, doc.name)) {
            if (extractIntoSingleDoc) {
                val indices = ranges.flatMap { it.toList() }.distinct().sorted()
                reportProgress(0.4f)
                val res = extractPagesToNewDocument(
                    doc = doc,
                    pageIndices = indices,
                    promptSystemSave = false,
                    ensureActive = ::ensureActive,
                )
                if (res != null) created.add(res)
                reportProgress(0.95f)
            } else {
                val tempSplitDir = File(workDir, "split_${UUID.randomUUID()}").apply { mkdirs() }
                try {
                    val files = pdfOps.splitDocument(
                        file = doc.file,
                        splitRanges = ranges,
                        outputDirectory = tempSplitDir,
                        password = sessionPasswords[doc.id],
                        ensureActive = ::ensureActive,
                    )
                    ensureActive()
                    val baseName = SafeFilePaths.sanitizeFileSegment(doc.name.removeSuffix(".pdf"), "Document")
                    val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
                    val totalFiles = files.size.coerceAtLeast(1)
                    files.forEachIndexed { idx, partFile ->
                        ensureActive()
                        val id = UUID.randomUUID().toString()
                        val r = ranges.getOrNull(idx)
                        val rangeLabel = if (r != null) {
                            if (r.first == r.last) "p${r.first + 1}" else "p${r.first + 1}-${r.last + 1}"
                        } else {
                            "part_${idx + 1}"
                        }
                        val name = SafeFilePaths.sanitizeDocumentName("$baseName ($rangeLabel).pdf", "Split.pdf")
                        val safeFileName = SafeFilePaths.sanitizeFileSegment(name, "Split.pdf")
                        val dest = SafeFilePaths.resolveConfinedFile(docsDir, "${id}_$safeFileName")
                        partFile.copyTo(dest, overwrite = true)
                        partFile.delete()
                        store.registerNewDocument(id, name, dest)?.let { created.add(it) }
                        reportProgress(0.3f + 0.65f * ((idx + 1).toFloat() / totalFiles.toFloat()))
                    }
                } finally {
                    tempSplitDir.deleteRecursively()
                }
            }
            refresh()
        }
        ensureActive()
        reportProgress(1f)
        if (created.isNotEmpty()) {
            requestSystemSave(
                docs = created,
                openAfterSave = created.first(),
                modeAfterSave = EditorMode.Read,
            )
            val msg = if (created.size == 1) {
                UiText.StringResource(R.string.vm_created_document, created.first().name)
            } else {
                UiText.PluralResource(R.plurals.vm_split_into_documents, created.size, created.size)
            }
            notify(
                message = msg,
                postSystemNotificationTitle = UiText.StringResource(R.string.vm_split_complete_title),
            )
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Success(created.toList()))
                onComplete?.invoke(created)
            }
        } else {
            val err = store.consumeLastStorageError()
                ?: app.getString(R.string.vm_split_document_failed, doc.name)
            if (onOutcome == null) notify(err)
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                onComplete?.invoke(created)
            }
        }
    }

    fun cropDocumentPerPage(
        doc: PdfDocument,
        cropBoxesByPage: Map<Int, PdfDocumentOperations.CropBoxFractions>,
        saveAsCopy: Boolean = true,
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<PdfDocument>) -> Unit)? = null,
        onComplete: ((PdfDocument?) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        unlockDocs = listOf(doc),
        unlockActionLabel = "Crop",
        targetDocIds = listOf(doc.id),
        onProgress = onProgress,
        onUnlockCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            if (onCancelled != null) onCancelled() else onComplete?.invoke(null)
        },
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { msg ->
            if (onOutcome == null) notify(msg)
            onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
            onComplete?.invoke(null)
        },
    ) {
        reportProgress(null)
        val updated = withBusy(app.getString(R.string.vm_busy_cropping, doc.name)) {
            val tempFile = prepareEditableWorkFile(doc, "crop")
            try {
                if (tempFile != null) {
                    ensureActive()
                    val ok = pdfOps.cropPagesPerPage(
                        file = tempFile,
                        cropBoxesByPage = cropBoxesByPage,
                        ensureActive = ::ensureActive,
                    )
                    ensureActive()
                    if (ok) {
                        persistMutatedPdf(
                            doc = doc,
                            mutatedFile = tempFile,
                            saveAsCopy = saveAsCopy,
                            copyPrefix = "Cropped - ",
                        )
                    } else {
                        null
                    }
                } else {
                    null
                }
            } finally {
                tempFile?.let { runCatching { it.delete() } }
                refresh()
            }
        }
        ensureActive()
        reportProgress(1f)
        if (updated != null) {
            notify(
                if (saveAsCopy) {
                    UiText.StringResource(R.string.vm_crop_saved_copy, updated.name)
                } else {
                    UiText.StringResource(R.string.vm_cropped_document, doc.name)
                },
            )
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Success(updated))
                onComplete?.invoke(updated)
            }
        } else {
            val err = store.consumeLastStorageError() ?: app.getString(R.string.vm_crop_failed)
            if (onOutcome == null) notify(err)
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                onComplete?.invoke(null)
            }
        }
    }

    fun applyBatesToDocument(
        doc: PdfDocument,
        config: BatesNumberingConfig,
        saveAsCopy: Boolean = true,
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<PdfDocument>) -> Unit)? = null,
        onComplete: ((PdfDocument?) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        unlockDocs = listOf(doc),
        unlockActionLabel = "page numbering",
        targetDocIds = listOf(doc.id),
        onProgress = onProgress,
        onUnlockCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            if (onCancelled != null) onCancelled() else onComplete?.invoke(null)
        },
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { msg ->
            if (onOutcome == null) notify(msg)
            onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
            onComplete?.invoke(null)
        },
    ) {
        reportProgress(null)
        val updated = withBusy(app.getString(R.string.vm_busy_adding_page_numbering)) {
            val tempFile = prepareEditableWorkFile(doc, "bates")
            try {
                if (tempFile != null && pdfOps.addBatesNumbering(tempFile, config, ensureActive = ::ensureActive)) {
                    ensureActive()
                    persistMutatedPdf(
                        doc = doc,
                        mutatedFile = tempFile,
                        saveAsCopy = saveAsCopy,
                        copyPrefix = "Numbered - ",
                    )
                } else {
                    null
                }
            } finally {
                tempFile?.let { runCatching { it.delete() } }
                refresh()
            }
        }
        ensureActive()
        reportProgress(1f)
        if (updated != null) {
            notify(
                if (saveAsCopy) {
                    UiText.StringResource(R.string.vm_page_numbering_saved_copy, updated.name)
                } else if (config.mode == com.mattar.app.pdf.PageNumberingMode.STANDARD) {
                    UiText.StringResource(R.string.vm_standard_page_numbering_added)
                } else {
                    UiText.StringResource(R.string.vm_page_numbering_added, config.prefix)
                },
            )
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Success(updated))
                onComplete?.invoke(updated)
            }
        } else {
            val err = store.consumeLastStorageError() ?: app.getString(R.string.vm_page_numbering_failed)
            if (onOutcome == null) notify(err)
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                onComplete?.invoke(null)
            }
        }
    }

    fun addBatesNumberingInEditor(
        config: BatesNumberingConfig,
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<Unit>) -> Unit)? = null,
        onComplete: ((Boolean) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        targetDocIds = listOfNotNull(_editor.value.doc?.id),
        onProgress = onProgress,
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { msg ->
            if (onOutcome == null) notify(msg)
            onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
            onComplete?.invoke(false)
        },
    ) {
        reportProgress(null)
        val ok = mutate(
            "Page numbering added",
            promoteReadModeTo = EditorMode.Edit,
        ) { work -> pdfOps.addBatesNumbering(work, config, ensureActive = ::ensureActive) }
        ensureActive()
        reportProgress(1f)
        withContext(Dispatchers.Main) {
            if (ok) {
                onOutcome?.invoke(ToolOperationOutcome.Success(Unit))
            } else {
                val err = app.getString(R.string.vm_page_numbering_failed)
                onOutcome?.invoke(ToolOperationOutcome.Failed(err))
            }
            onComplete?.invoke(ok)
        }
    }

    fun applyWatermarkAsync(
        doc: PdfDocument,
        config: WatermarkConfig,
        saveAsCopy: Boolean = true,
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<PdfDocument>) -> Unit)? = null,
        onComplete: ((PdfDocument?) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        unlockDocs = listOf(doc),
        unlockActionLabel = "Watermark",
        targetDocIds = listOf(doc.id),
        onProgress = onProgress,
        onUnlockCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            if (onCancelled != null) onCancelled() else onComplete?.invoke(null)
        },
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { msg ->
            if (onOutcome == null) notify(msg)
            onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
            onComplete?.invoke(null)
        },
    ) {
        reportProgress(null)
        val updated = withBusy(app.getString(R.string.vm_busy_applying_watermark)) {
            addWatermarkToDocument(doc, config, saveAsCopy = saveAsCopy, ensureActive = ::ensureActive)
        }
        ensureActive()
        reportProgress(1f)
        if (updated != null) {
            notify(
                if (saveAsCopy) {
                    UiText.StringResource(R.string.vm_watermark_saved_copy, updated.name)
                } else if (config.isImageWatermark) {
                    UiText.StringResource(R.string.vm_watermark_image_applied, doc.name)
                } else {
                    UiText.StringResource(R.string.vm_watermark_applied, config.text, doc.name)
                },
            )
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Success(updated))
                onComplete?.invoke(updated)
            }
        } else {
            val err = store.consumeLastStorageError() ?: app.getString(R.string.vm_watermark_failed)
            if (onOutcome == null) notify(err)
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                onComplete?.invoke(null)
            }
        }
    }

    fun protectDocumentAsync(
        doc: PdfDocument,
        config: EncryptionConfig,
        saveAsCopy: Boolean = false,
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<PdfDocument>) -> Unit)? = null,
        onComplete: ((PdfDocument?) -> Unit)? = null,
    ): Job {
        val isOpenInEditor = _editor.value.doc?.id == doc.id && _editor.value.workingFile?.exists() == true
        return launchCancellableToolOperation(
            unlockDocs = if (isOpenInEditor) emptyList() else listOf(doc),
            unlockActionLabel = "Protect",
            targetDocIds = listOf(doc.id),
            onProgress = onProgress,
            onUnlockCancelled = {
                onOutcome?.invoke(ToolOperationOutcome.Cancelled)
                if (onCancelled != null) onCancelled() else onComplete?.invoke(null)
            },
            onExecutionCancelled = {
                onOutcome?.invoke(ToolOperationOutcome.Cancelled)
                onCancelled?.invoke()
            },
            onBusyConflict = { msg ->
                if (onOutcome == null) notify(msg)
                onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
                onComplete?.invoke(null)
            },
        ) {
            reportProgress(null)
            var failureMessage: String? = null
            val updated = withBusy(app.getString(R.string.vm_busy_protecting, doc.name)) {
                try {
                    protectDocumentNow(doc, config, saveAsCopy = saveAsCopy)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failureMessage = PlainLanguageErrorMapper.mapOperationFailure(e).asString(app)
                    null
                }
            }
            ensureActive()
            reportProgress(1f)
            if (updated != null) {
                notify(
                    if (saveAsCopy) {
                        UiText.StringResource(R.string.vm_protect_saved_copy, updated.name)
                    } else {
                        UiText.StringResource(R.string.vm_protected_document, updated.name)
                    },
                )
                withContext(Dispatchers.Main) {
                    onOutcome?.invoke(ToolOperationOutcome.Success(updated))
                    onComplete?.invoke(updated)
                }
            } else {
                val err = failureMessage
                    ?: store.consumeLastStorageError()
                    ?: app.getString(R.string.vm_protect_failed)
                if (onOutcome == null) notify(err)
                withContext(Dispatchers.Main) {
                    onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                    onComplete?.invoke(null)
                }
            }
        }
    }

    fun removePasswordFromDocumentAsync(
        doc: PdfDocument,
        saveAsCopy: Boolean = true,
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<PdfDocument>) -> Unit)? = null,
        onComplete: ((PdfDocument?) -> Unit)? = null,
    ): Job {
        val activeEditorSnapshot = _editor.value
        val isOpenInEditor = activeEditorSnapshot.doc?.id == doc.id && activeEditorSnapshot.workingFile?.exists() == true
        return launchCancellableToolOperation(
            unlockDocs = if (isOpenInEditor) emptyList() else listOf(doc),
            unlockActionLabel = "Unlock",
            targetDocIds = listOf(doc.id),
            onProgress = onProgress,
            onUnlockCancelled = {
                onOutcome?.invoke(ToolOperationOutcome.Cancelled)
                if (onCancelled != null) onCancelled() else onComplete?.invoke(null)
            },
            onExecutionCancelled = {
                onOutcome?.invoke(ToolOperationOutcome.Cancelled)
                onCancelled?.invoke()
            },
            onBusyConflict = { msg ->
                if (onOutcome == null) notify(msg)
                onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
                onComplete?.invoke(null)
            },
            beforeUnlock = {
                val isProtected = doc.isEncrypted || PdfPasswordHelper.isPasswordProtected(doc.file)
                if (!isProtected) {
                    val infoMsg = app.getString(R.string.vm_document_not_password_protected, doc.name)
                    if (onOutcome == null) notify(infoMsg)
                    withContext(Dispatchers.Main) {
                        onOutcome?.invoke(ToolOperationOutcome.Info(infoMsg))
                        onComplete?.invoke(null)
                    }
                    false
                } else {
                    true
                }
            },
        ) {
            val tempOut = File(workDir, "unlocked_${UUID.randomUUID()}.pdf")
            var destCopy: File? = null
            var decryptFailureMessage: String? = null
            try {
                reportProgress(null)
                val updated = withBusy(app.getString(R.string.vm_busy_unlocking, doc.name)) {
                    val activeEditor = _editor.value
                    val activeWork = activeEditor.workingFile?.takeIf { it.exists() }
                    val decryptedResult: Pair<File, Int?>? = if (activeEditor.doc?.id == doc.id && activeWork != null) {
                        activeWork to (activeEditor.session?.pageCount ?: doc.pageCount.takeIf { it > 0 })
                    } else {
                        val password = sessionPasswords[doc.id].orEmpty()
                        when (val decryptRes = PdfPasswordHelper.decryptToFile(doc.file, tempOut, password)) {
                            is PdfDecryptResult.Success -> tempOut to decryptRes.pageCount
                            is PdfDecryptResult.WrongPassword -> {
                                decryptFailureMessage = app.getString(R.string.error_decrypt_incorrect_password)
                                null
                            }
                            is PdfDecryptResult.Error -> {
                                decryptFailureMessage = decryptRes.message.takeIf { it.isNotBlank() }
                                    ?: app.getString(R.string.vm_password_remove_failed)
                                null
                            }
                        }
                    }
                    ensureActive()
                    if (decryptedResult != null) {
                        val (sourceFile, knownPageCount) = decryptedResult
                        if (saveAsCopy) {
                            val id = UUID.randomUUID().toString()
                            val name = SafeFilePaths.sanitizeDocumentName("Unlocked - ${doc.name}", "Unlocked.pdf")
                            val safeFileName = SafeFilePaths.sanitizeFileSegment(name, "Unlocked.pdf")
                            val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
                            val dest = SafeFilePaths.resolveConfinedFile(docsDir, "${id}_$safeFileName")
                            destCopy = dest
                            sourceFile.copyTo(dest, overwrite = true)
                            ensureActive()
                            store.registerNewDocument(
                                id = id,
                                name = name,
                                file = dest,
                                knownPageCount = knownPageCount,
                                isEncrypted = false,
                            )?.also { newDoc ->
                                destCopy = null
                                requestSystemSave(listOf(newDoc))
                            }
                        } else {
                            store.replaceFile(
                                doc = doc,
                                source = sourceFile,
                                knownPageCount = knownPageCount,
                                isEncrypted = false,
                            )
                        }
                    } else {
                        null
                    }
                }
                ensureActive()
                reportProgress(1f)
                if (updated != null) {
                    if (!saveAsCopy) {
                        sessionPasswords.remove(doc.id)
                        sessionEncryptionPolicies.remove(doc.id)
                        if (_editor.value.doc?.id == doc.id) {
                            _editor.value = _editor.value.copy(doc = updated, dirty = false)
                        }
                    }
                    _documents.value = store.documentsFlow.value
                    notify(
                        if (saveAsCopy) {
                            UiText.StringResource(R.string.vm_unlock_saved_copy, updated.name)
                        } else {
                            UiText.StringResource(R.string.vm_password_removed, updated.name)
                        },
                    )
                    withContext(Dispatchers.Main) {
                        onOutcome?.invoke(ToolOperationOutcome.Success(updated))
                        onComplete?.invoke(updated)
                    }
                } else {
                    val err = decryptFailureMessage
                        ?: store.consumeLastStorageError()
                        ?: app.getString(R.string.vm_password_remove_failed)
                    if (onOutcome == null) notify(err)
                    withContext(Dispatchers.Main) {
                        onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                        onComplete?.invoke(null)
                    }
                }
            } catch (e: CancellationException) {
                destCopy?.let { runCatching { it.delete() } }
                throw e
            } catch (e: Exception) {
                destCopy?.let { runCatching { it.delete() } }
                val err = PlainLanguageErrorMapper.mapOperationFailure(e).asString(app)
                if (onOutcome == null) notify(err)
                withContext(Dispatchers.Main) {
                    onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                    onComplete?.invoke(null)
                }
            } finally {
                runCatching { tempOut.delete() }
            }
        }
    }

    fun signDocumentWithCertAsync(
        doc: PdfDocument,
        config: DigitalCertConfig,
        saveAsCopy: Boolean = true,
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<PdfDocument>) -> Unit)? = null,
        onComplete: ((PdfDocument?) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        unlockDocs = listOf(doc),
        unlockActionLabel = "Sign",
        targetDocIds = listOf(doc.id),
        onProgress = onProgress,
        onUnlockCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            if (onCancelled != null) onCancelled() else onComplete?.invoke(null)
        },
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { msg ->
            if (onOutcome == null) notify(msg)
            onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
            onComplete?.invoke(null)
        },
    ) {
        reportProgress(null)
        var failureMessage: String? = null
        val updated = withBusy(app.getString(R.string.vm_busy_signing, doc.name)) {
            val inputWorkFile = prepareEditableWorkFile(doc, "sign_in")
            val tempOut = File(workDir, "signed_${UUID.randomUUID()}.pdf")
            try {
                ensureActive()
                val ok = inputWorkFile != null && pdfOps.signDocument(inputWorkFile, tempOut, config)
                ensureActive()
                if (ok && tempOut.exists() && tempOut.length() > 0L) {
                    persistMutatedPdf(
                        doc = doc,
                        mutatedFile = tempOut,
                        saveAsCopy = saveAsCopy,
                        copyPrefix = "Signed - ",
                    )
                } else {
                    null
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                failureMessage = PlainLanguageErrorMapper.mapOperationFailure(t).asString(app)
                null
            } finally {
                config.certificateSource?.clearSensitiveMaterial()
                inputWorkFile?.let { runCatching { it.delete() } }
                runCatching { tempOut.delete() }
                refresh()
            }
        }
        ensureActive()
        reportProgress(1f)
        if (updated != null) {
            notify(
                if (saveAsCopy) {
                    UiText.StringResource(R.string.vm_sign_cert_saved_copy, updated.name)
                } else {
                    val label = config.signerName.ifBlank {
                        app.getString(R.string.vm_selected_certificate_fallback)
                    }
                    UiText.StringResource(R.string.vm_signed_document_with, doc.name, label)
                },
            )
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Success(updated))
                onComplete?.invoke(updated)
            }
        } else {
            val err = failureMessage
                ?: store.consumeLastStorageError()
                ?: app.getString(R.string.vm_sign_cert_failed)
            if (onOutcome == null) notify(err)
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                onComplete?.invoke(null)
            }
        }
    }

    fun redactDocumentByPatternsAsync(
        doc: PdfDocument,
        regexes: List<Regex>,
        customQuery: String,
        saveAsCopy: Boolean = true,
        precomputedMatches: com.mattar.app.pdf.PrecomputedRedactionMatches? = null,
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<Pair<Int, PdfDocument>>) -> Unit)? = null,
        onComplete: ((Int, PdfDocument?) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        unlockDocs = listOf(doc),
        unlockActionLabel = "Redact",
        targetDocIds = listOf(doc.id),
        onProgress = onProgress,
        onUnlockCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            if (onCancelled != null) onCancelled() else onComplete?.invoke(0, null)
        },
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { msg ->
            if (onOutcome == null) notify(msg)
            onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
            onComplete?.invoke(0, null)
        },
    ) {
        var redactedCount = 0
        var updated: PdfDocument? = null
        var failureMessage: UiText? = null
        reportProgress(0.15f)
        withBusy(app.getString(R.string.vm_busy_redacting, doc.name)) {
            val backend = rustBackend
            if (backend == null) {
                failureMessage = PlainLanguageErrorMapper.mapRedactionEngineUnavailable()
                return@withBusy
            }
            val tempFile = prepareEditableWorkFile(doc, "redact")
            try {
                if (tempFile == null) {
                    failureMessage = UiText.StringResource(R.string.vm_redact_prepare_failed, doc.name)
                } else {
                    ensureActive()
                    val verifiedPrecomputed = precomputedMatches?.takeIf { pre ->
                        doc.file.exists() &&
                            doc.file.lastModified() == pre.fileLastModified &&
                            doc.file.length() == pre.fileLength
                    }
                    val matches = if (verifiedPrecomputed != null) {
                        verifiedPrecomputed.matches.map { it.pageIndex to it.boundsPt }
                    } else {
                        pdfOps.findPatternMatches(tempFile, regexes, customQuery)
                    }
                    reportProgress(0.5f)
                    ensureActive()
                    if (matches.isEmpty()) {
                        updated = doc
                    } else {
                        val regions = matches.map { (pageIdx, rect) ->
                            pageIdx to com.mattar.app.model.PdfRect(rect.left, rect.top, rect.right, rect.bottom)
                        }
                        val result = backend.redactAreasTrue(tempFile, regions)
                        reportProgress(0.85f)
                        ensureActive()
                        if (result.applied) {
                            val savedDoc = persistMutatedPdf(
                                doc = doc,
                                mutatedFile = tempFile,
                                saveAsCopy = saveAsCopy,
                                copyPrefix = "Redacted - ",
                            )
                            if (savedDoc != null) {
                                updated = savedDoc
                                redactedCount = matches.size
                            } else {
                                failureMessage = store.consumeLastStorageError()?.let { UiText.DynamicString(it) }
                                    ?: UiText.StringResource(R.string.vm_redact_save_failed, doc.name)
                            }
                        } else {
                            failureMessage = PlainLanguageErrorMapper.mapRedactionFailure(
                                docName = doc.name,
                                rawError = result.errorMessage,
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                failureMessage = PlainLanguageErrorMapper.mapRedactionFailure(
                    docName = doc.name,
                    throwable = t,
                )
            } finally {
                tempFile?.let { runCatching { it.delete() } }
                refresh()
            }
        }
        ensureActive()
        reportProgress(1f)
        val resolvedFailure = failureMessage
        val resolvedDoc = updated
        when {
            resolvedFailure != null -> {
                val errText = resolvedFailure.asString(app)
                if (onOutcome == null) notify(resolvedFailure)
                withContext(Dispatchers.Main) {
                    onOutcome?.invoke(ToolOperationOutcome.Failed(errText))
                    onComplete?.invoke(redactedCount, resolvedDoc)
                }
            }
            redactedCount > 0 && resolvedDoc != null -> {
                notify(
                    if (saveAsCopy) {
                        UiText.PluralResource(
                            R.plurals.vm_redacted_copy_saved,
                            redactedCount,
                            resolvedDoc.name,
                            redactedCount,
                        )
                    } else {
                        UiText.PluralResource(
                            R.plurals.vm_redacted_in_place,
                            redactedCount,
                            redactedCount,
                            doc.name,
                        )
                    },
                )
                withContext(Dispatchers.Main) {
                    onOutcome?.invoke(ToolOperationOutcome.Success(redactedCount to resolvedDoc))
                    onComplete?.invoke(redactedCount, resolvedDoc)
                }
            }
            else -> {
                val infoMsg = app.getString(R.string.vm_redact_no_matches, doc.name)
                if (onOutcome == null) notify(infoMsg)
                withContext(Dispatchers.Main) {
                    onOutcome?.invoke(ToolOperationOutcome.Info(infoMsg))
                    onComplete?.invoke(0, resolvedDoc)
                }
            }
        }
    }

    fun embedOcrLayerAsync(
        doc: PdfDocument,
        ocrResult: OcrDocumentResult,
        saveAsCopy: Boolean = true,
        onProgress: ((Float) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<PdfDocument>) -> Unit)? = null,
        onComplete: ((PdfDocument?) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        unlockDocs = listOf(doc),
        unlockActionLabel = "scan text",
        targetDocIds = listOf(doc.id),
        onProgress = wrapDeterminateProgress(onProgress),
        onUnlockCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            if (onCancelled != null) onCancelled() else onComplete?.invoke(null)
        },
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { msg ->
            if (onOutcome == null) notify(msg)
            onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
            onComplete?.invoke(null)
        },
    ) {
        val updated = withBusy(app.getString(R.string.vm_busy_adding_searchable_text)) {
            val tempOut = File(workDir, "ocr_${UUID.randomUUID()}.pdf")
            val password = sessionPasswords[doc.id]
            val encConfig = resolveEncryptionConfig(doc)
            try {
                ensureActive()
                val ok = ocrPipeline.injectSearchableTextLayer(
                    pdfFile = doc.file,
                    outputFile = tempOut,
                    ocrResult = ocrResult,
                    password = password,
                    encryptionConfig = encConfig,
                    onProgress = ::reportDeterminateProgress,
                )
                ensureActive()
                val expectsEncrypted = doc.isEncrypted || encConfig != null || !password.isNullOrEmpty()
                val outEncrypted = ok && tempOut.exists() && expectsEncrypted && PdfPasswordHelper.isPasswordProtected(tempOut)
                if (ok && tempOut.exists() && (!doc.isEncrypted || outEncrypted)) {
                    persistMutatedPdf(
                        doc = doc,
                        mutatedFile = tempOut,
                        saveAsCopy = saveAsCopy,
                        copyPrefix = "Searchable - ",
                    )
                } else {
                    null
                }
            } finally {
                runCatching { tempOut.delete() }
                if (isActive) refresh()
            }
        }
        if (updated != null) {
            notify(
                if (saveAsCopy) {
                    UiText.StringResource(R.string.vm_ocr_embed_saved_copy, updated.name)
                } else {
                    UiText.StringResource(R.string.vm_ocr_embed_added, doc.name)
                },
            )
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Success(updated))
                onComplete?.invoke(updated)
            }
        } else {
            val err = store.consumeLastStorageError() ?: app.getString(R.string.vm_ocr_embed_failed)
            if (onOutcome == null) notify(err)
            withContext(Dispatchers.Main) {
                onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                onComplete?.invoke(null)
            }
        }
    }

    fun exportOcrResultAsync(
        doc: PdfDocument,
        ocrResult: OcrDocumentResult,
        formatKey: String,
        onProgress: ((Float) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<ToolExportFiles>) -> Unit)? = null,
        onExportReady: (List<File>, String) -> Unit = { _, _ -> },
        onError: ((String) -> Unit)? = null,
    ): Job = launchCancellableToolOperation(
        targetDocIds = listOf(doc.id),
        onProgress = wrapDeterminateProgress(onProgress),
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { msg ->
            if (onOutcome == null) notify(msg)
            onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
            onError?.invoke(msg)
        },
    ) {
        val exportDir = File(File(app.cacheDir, "exports"), "ocr_${System.currentTimeMillis()}").apply { mkdirs() }
        val base = SafeFilePaths.sanitizeFileSegment(doc.name.removeSuffix(".pdf"), fallback = "Document")
        try {
            when (formatKey) {
                "docx" -> {
                    val out = SafeFilePaths.resolveConfinedFile(exportDir, "${base}_text.docx")
                    val res = withBusy(app.getString(R.string.vm_busy_exporting_recognized_text)) {
                        formatConverter.exportOcrResultToDocx(ocrResult, out, onProgress = ::reportDeterminateProgress)
                    }
                    if (res.isSuccess && out.exists()) {
                        val mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        notify(UiText.StringResource(R.string.vm_ocr_export_docx_success))
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Success(ToolExportFiles(listOf(out), mime)))
                            onExportReady(listOf(out), mime)
                        }
                    } else {
                        val err = res.exceptionOrNull()?.let { PlainLanguageErrorMapper.mapOperationFailure(it).asString(app) }
                            ?: app.getString(R.string.vm_ocr_export_docx_failed)
                        if (onOutcome == null) notify(err)
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                            onError?.invoke(err)
                        }
                    }
                }
                else -> {
                    val out = SafeFilePaths.resolveConfinedFile(exportDir, "${base}_ocr.txt")
                    val res = withBusy(app.getString(R.string.vm_busy_exporting_recognized_text)) {
                        formatConverter.exportOcrResultToPlainText(ocrResult, out, onProgress = ::reportDeterminateProgress)
                    }
                    if (res.isSuccess && out.exists()) {
                        notify(UiText.StringResource(R.string.vm_ocr_export_txt_success))
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Success(ToolExportFiles(listOf(out), "text/plain")))
                            onExportReady(listOf(out), "text/plain")
                        }
                    } else {
                        val err = res.exceptionOrNull()?.let { PlainLanguageErrorMapper.mapOperationFailure(it).asString(app) }
                            ?: app.getString(R.string.vm_ocr_export_txt_failed)
                        if (onOutcome == null) notify(err)
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                            onError?.invoke(err)
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            runCatching { exportDir.deleteRecursively() }
            throw ce
        }
    }

    fun convertDocumentAsync(
        doc: PdfDocument,
        formatKey: String,
        dpi: Float = 150f,
        saveAsCopy: Boolean = true,
        onFlattenComplete: ((PdfDocument?) -> Unit)? = null,
        onError: ((String) -> Unit)? = null,
        pageIndices: List<Int>? = null,
        onProgress: ((Float) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<ToolConversionResult>) -> Unit)? = null,
        onExportReady: (List<File>, String) -> Unit = { _, _ -> },
    ): Job = launchCancellableToolOperation(
        unlockDocs = listOf(doc),
        unlockActionLabel = "Convert",
        targetDocIds = listOf(doc.id),
        onProgress = wrapDeterminateProgress(onProgress),
        onUnlockCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            if (onCancelled != null) onCancelled() else onFlattenComplete?.invoke(null)
        },
        onExecutionCancelled = {
            onOutcome?.invoke(ToolOperationOutcome.Cancelled)
            onCancelled?.invoke()
        },
        onBusyConflict = { msg ->
            if (onOutcome == null) notify(msg)
            onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
            onError?.invoke(msg)
        },
    ) {
        val password = sessionPasswords[doc.id]
        val exportDir = File(File(app.cacheDir, "exports"), "conv_${System.currentTimeMillis()}").apply { mkdirs() }
        val base = SafeFilePaths.sanitizeFileSegment(doc.name.removeSuffix(".pdf"), fallback = "Document")
        try {
            when (formatKey) {
                "docx" -> {
                    val out = SafeFilePaths.resolveConfinedFile(exportDir, "$base.docx")
                    val res = withBusy(app.getString(R.string.vm_busy_converting_docx)) {
                        formatConverter.exportToDocx(doc.file, out, password = password, onProgress = ::reportDeterminateProgress)
                    }
                    if (res.isSuccess && out.exists()) {
                        val mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        notify(UiText.StringResource(R.string.vm_convert_docx_success, doc.name))
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Success(ToolConversionResult.Exported(listOf(out), mime)))
                            onExportReady(listOf(out), mime)
                        }
                    } else {
                        val err = res.exceptionOrNull()?.let { PlainLanguageErrorMapper.mapOperationFailure(it).asString(app) }
                            ?: app.getString(R.string.vm_convert_docx_failed)
                        if (onOutcome == null) notify(err)
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                            onError?.invoke(err)
                        }
                    }
                }
                "csv" -> {
                    val out = SafeFilePaths.resolveConfinedFile(exportDir, "$base.csv")
                    val res = withBusy(app.getString(R.string.vm_busy_converting_csv)) {
                        formatConverter.exportToCsv(doc.file, out, password = password, onProgress = ::reportDeterminateProgress)
                    }
                    if (res.isSuccess && out.exists()) {
                        notify(UiText.StringResource(R.string.vm_convert_csv_success, doc.name))
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Success(ToolConversionResult.Exported(listOf(out), "text/csv")))
                            onExportReady(listOf(out), "text/csv")
                        }
                    } else {
                        val err = res.exceptionOrNull()?.let { PlainLanguageErrorMapper.mapOperationFailure(it).asString(app) }
                            ?: app.getString(R.string.vm_convert_csv_failed)
                        if (onOutcome == null) notify(err)
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                            onError?.invoke(err)
                        }
                    }
                }
                "txt" -> {
                    val out = SafeFilePaths.resolveConfinedFile(exportDir, "$base.txt")
                    val res = withBusy(app.getString(R.string.vm_busy_extracting_text)) {
                        formatConverter.exportToPlainText(doc.file, out, password = password, onProgress = ::reportDeterminateProgress)
                    }
                    if (res.isSuccess && out.exists()) {
                        notify(UiText.StringResource(R.string.vm_convert_txt_success))
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Success(ToolConversionResult.Exported(listOf(out), "text/plain")))
                            onExportReady(listOf(out), "text/plain")
                        }
                    } else {
                        val err = res.exceptionOrNull()?.let { PlainLanguageErrorMapper.mapOperationFailure(it).asString(app) }
                            ?: app.getString(R.string.vm_convert_txt_failed)
                        if (onOutcome == null) notify(err)
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                            onError?.invoke(err)
                        }
                    }
                }
                "png", "jpg" -> {
                    val imgFmt = if (formatKey == "jpg") ExportImageFormat.JPEG else ExportImageFormat.PNG
                    val res = withBusy(app.getString(R.string.vm_busy_exporting_images)) {
                        formatConverter.exportPagesToImages(
                            pdfFile = doc.file,
                            outputDirectory = exportDir,
                            format = imgFmt,
                            dpi = dpi,
                            onProgress = { cur, tot ->
                                reportDeterminateProgress(cur.toFloat() / tot.coerceAtLeast(1).toFloat())
                            },
                            password = password,
                            pageIndices = pageIndices,
                        )
                    }
                    val files = res.getOrDefault(emptyList())
                    if (files.isNotEmpty()) {
                        notify(
                            UiText.PluralResource(
                                R.plurals.vm_exported_page_images,
                                files.size,
                                files.size,
                                imgFmt.extension.uppercase(),
                            ),
                        )
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Success(ToolConversionResult.Exported(files, imgFmt.mimeType)))
                            onExportReady(files, imgFmt.mimeType)
                        }
                    } else {
                        val err = res.exceptionOrNull()?.let { PlainLanguageErrorMapper.mapOperationFailure(it).asString(app) }
                            ?: app.getString(R.string.vm_convert_images_failed)
                        if (onOutcome == null) notify(err)
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                            onError?.invoke(err)
                        }
                    }
                }
                "extract_images" -> {
                    val res = withBusy(app.getString(R.string.vm_busy_extracting_images)) {
                        formatConverter.extractEmbeddedImages(
                            pdfFile = doc.file,
                            outputDirectory = exportDir,
                            format = ExportImageFormat.PNG,
                            password = password,
                            onProgress = ::reportDeterminateProgress,
                        )
                    }
                    val files = res.getOrDefault(emptyList())
                    if (files.isNotEmpty()) {
                        notify(
                            UiText.PluralResource(
                                R.plurals.vm_extracted_images_from_doc,
                                files.size,
                                files.size,
                                doc.name,
                            ),
                        )
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Success(ToolConversionResult.Exported(files, "image/png")))
                            onExportReady(files, "image/png")
                        }
                    } else {
                        val err = app.getString(R.string.vm_extract_images_none_found)
                        if (onOutcome == null) notify(err)
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Info(err))
                            onError?.invoke(err)
                        }
                    }
                }
                "flatten" -> {
                    val (result, savedDoc) = withBusy(app.getString(R.string.vm_busy_flattening, doc.name)) {
                        val temp = File(workDir, "flat_${UUID.randomUUID()}.pdf")
                        try {
                            ensureActive()
                            reportDeterminateProgress(0.15f)
                            val ready = if (password != null) {
                                PdfPasswordHelper.decryptToFile(doc.file, temp, password) is PdfDecryptResult.Success
                            } else {
                                doc.file.copyTo(temp, overwrite = true)
                                true
                            }
                            ensureActive()
                            reportDeterminateProgress(0.5f)
                            val flattenResult = if (ready) {
                                pdfOps.flattenDocumentDetailed(temp, ensureActive = ::ensureActive)
                            } else {
                                PdfDocumentOperations.FlattenResult(success = false)
                            }
                            ensureActive()
                            reportDeterminateProgress(0.85f)
                            val outDoc = if (flattenResult.success) {
                                val encPolicy = resolveEncryptionConfig(doc)
                                var reencTemp: File? = null
                                val finalSource = if (encPolicy != null || doc.isEncrypted) {
                                    val reenc = File(workDir, "flat_enc_${UUID.randomUUID()}.pdf")
                                    if (encPolicy != null && PdfPasswordHelper.encryptFile(temp, reenc, encPolicy)) {
                                        reencTemp = reenc
                                        reenc
                                    } else {
                                        runCatching { reenc.delete() }
                                        null
                                    }
                                } else {
                                    temp
                                }
                                try {
                                    if (finalSource == null) {
                                        null
                                    } else if (saveAsCopy) {
                                        val id = UUID.randomUUID().toString()
                                        val name = SafeFilePaths.sanitizeDocumentName(flattenedCopyName(doc.name), "Flattened.pdf")
                                        val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
                                        val safeFileName = SafeFilePaths.sanitizeFileSegment(name, "Flattened.pdf")
                                        val dest = SafeFilePaths.resolveConfinedFile(docsDir, "${id}_$safeFileName")
                                        finalSource.copyTo(dest, overwrite = true)
                                        store.registerNewDocument(
                                            id = id,
                                            name = name,
                                            file = dest,
                                            knownPageCount = doc.pageCount.takeIf { it > 0 },
                                            isEncrypted = encPolicy != null,
                                        ).also { registered ->
                                            if (registered == null) {
                                                dest.delete()
                                            } else {
                                                if (encPolicy != null && password != null) {
                                                    sessionPasswords[registered.id] = password
                                                    sessionEncryptionPolicies[registered.id] = encPolicy
                                                }
                                                requestSystemSave(listOf(registered))
                                            }
                                        }
                                    } else {
                                        store.replaceFile(
                                            doc = doc,
                                            source = finalSource,
                                            knownPageCount = doc.pageCount.takeIf { it > 0 },
                                            isEncrypted = encPolicy != null,
                                        )
                                    }
                                } finally {
                                    reencTemp?.let { runCatching { it.delete() } }
                                }
                            } else {
                                null
                            }
                            reportDeterminateProgress(1f)
                            flattenResult to outDoc
                        } finally {
                            runCatching { temp.delete() }
                            if (isActive) refresh()
                        }
                    }
                    if (savedDoc != null) {
                        notify(formatLibraryFlattenMessage(savedDoc.name, result, saveAsCopy))
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Success(ToolConversionResult.Flattened(savedDoc)))
                            onFlattenComplete?.invoke(savedDoc)
                        }
                    } else {
                        val err = store.consumeLastStorageError() ?: app.getString(R.string.vm_flatten_failed)
                        if (onOutcome == null) notify(err)
                        withContext(Dispatchers.Main) {
                            onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                            onFlattenComplete?.invoke(null)
                            onError?.invoke(err)
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            runCatching { exportDir.deleteRecursively() }
            throw ce
        }
    }

    fun handleIncomingSharedImageUris(
        uris: List<Uri>,
        skippedNonImageCount: Int = 0,
    ): Job = viewModelScope.launch(Dispatchers.IO) {
        if (uris.isEmpty()) {
            notify(app.getString(R.string.vm_shared_images_none_valid))
            return@launch
        }
        val staged = SharedImageImportStaging.stageImageUris(app, uris)
        val totalSkipped = skippedNonImageCount + staged.skippedCount
        val batch = staged.batch
        if (batch == null || batch.uris.isEmpty()) {
            notify(app.getString(R.string.vm_shared_images_none_valid))
            return@launch
        }
        val previous = _pendingSharedImages.value
        _pendingSharedImages.value = batch
        if (previous != null && previous.batchDir != batch.batchDir) {
            SharedImageImportStaging.cleanupBatchDir(app, previous.batchDir.absolutePath)
        }
        if (totalSkipped > 0) {
            notify(
                app.resources.getQuantityString(
                    R.plurals.vm_shared_images_skipped,
                    totalSkipped,
                    totalSkipped,
                ),
            )
        }
    }

    fun consumePendingSharedImages(): PendingSharedImageBatch? {
        val current = _pendingSharedImages.value ?: return null
        _pendingSharedImages.value = null
        return current
    }

    fun cleanupSharedImageBatch(batchDirPath: String?) {
        if (batchDirPath.isNullOrBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            SharedImageImportStaging.cleanupBatchDir(app, batchDirPath)
        }
    }

    fun refreshPendingScanDraft() {
        viewModelScope.launch(Dispatchers.IO) {
            _pendingScanDraft.value = runCatching {
                ScanDraftRepository.findLatestRecoverableDraft(app.filesDir)
            }.getOrNull()
        }
    }

    fun requestResumeScanDraft(draft: ScanDraftSummary) {
        _scanDraftToResume.value = draft
    }

    fun consumeScanDraftToResume(): ScanDraftSummary? {
        val draft = _scanDraftToResume.value ?: return null
        _scanDraftToResume.value = null
        return draft
    }

    fun discardPendingScanDraft(sessionId: String) {
        if (_pendingScanDraft.value?.sessionId == sessionId) {
            _pendingScanDraft.value = null
        }
        if (_scanDraftToResume.value?.sessionId == sessionId) {
            _scanDraftToResume.value = null
        }
        viewModelScope.launch(Dispatchers.IO) {
            ScanDraftRepository.deleteDraft(app.filesDir, sessionId)
            _pendingScanDraft.value = runCatching {
                ScanDraftRepository.findLatestRecoverableDraft(app.filesDir)
            }.getOrNull()
        }
    }

    fun onScanDraftCompletedOrDiscarded(sessionId: String) {
        if (_pendingScanDraft.value?.sessionId == sessionId) {
            _pendingScanDraft.value = null
        }
        if (_scanDraftToResume.value?.sessionId == sessionId) {
            _scanDraftToResume.value = null
        }
        refreshPendingScanDraft()
    }

    fun createPdfFromImagesConfigured(
        uris: List<Uri>,
        title: String,
        pageSize: com.tom_roush.pdfbox.pdmodel.common.PDRectangle?,
        marginPt: Float,
        rotationsByIndex: List<Int> = emptyList(),
        orientation: ImagePdfOrientation = ImagePdfOrientation.AUTO,
        quality: ImagePdfQuality = ImagePdfQuality.STANDARD,
        onProgress: ((Float) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<PdfDocument>) -> Unit)? = null,
        onComplete: (PdfDocument?) -> Unit = {},
    ): Job {
        if (uris.isEmpty()) {
            onOutcome?.invoke(ToolOperationOutcome.Failed(app.getString(R.string.vm_create_from_images_failed)))
            onComplete(null)
            return Job().apply { complete() }
        }
        return launchCancellableToolOperation(
            onProgress = wrapDeterminateProgress(onProgress),
            onExecutionCancelled = {
                onOutcome?.invoke(ToolOperationOutcome.Cancelled)
                onCancelled?.invoke()
            },
        ) {
            val cleanName = SafeFilePaths.sanitizeDocumentName(
                raw = title.trim().ifEmpty { "Image Gallery" },
                fallback = "Image Gallery.pdf",
            )
            val id = UUID.randomUUID().toString()
            val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
            val safeFileName = SafeFilePaths.sanitizeFileSegment(cleanName, "Image_Gallery.pdf")
            val dest = SafeFilePaths.resolveConfinedFile(docsDir, "${id}_$safeFileName")
            var failureMessage: String? = null
            try {
                val (created, newDoc) = withBusy(app.getString(R.string.vm_busy_creating_pdf_from_images)) {
                    ensureActive()
                    val res = formatConverter.createPdfFromImageUris(
                        imageUris = uris,
                        outputFile = dest,
                        pageSize = pageSize,
                        marginPt = marginPt,
                        rotationsByIndex = rotationsByIndex,
                        orientation = orientation,
                        quality = quality,
                        onProgress = { cur, tot ->
                            reportDeterminateProgress(cur.toFloat() / tot.coerceAtLeast(1).toFloat())
                        },
                    )
                    ensureActive()
                    if (res.isFailure) {
                        failureMessage = res.exceptionOrNull()?.let {
                            PlainLanguageErrorMapper.mapOperationFailure(it).asString(app)
                        }
                    }
                    val createdResult = res.getOrNull()
                    val registered = if (createdResult != null && dest.exists()) store.registerNewDocument(id, cleanName, dest) else null
                    refresh()
                    createdResult to registered
                }
                if (newDoc != null && created != null) {
                    requestSystemSave(
                        docs = listOf(newDoc),
                        openAfterSave = newDoc,
                        modeAfterSave = EditorMode.Read,
                    )
                    notify(
                        UiText.StringResource(
                            R.string.vm_created_from_images,
                            newDoc.name,
                            pageLabelText(created.pageCount),
                        ),
                    )
                    withContext(Dispatchers.Main) {
                        onOutcome?.invoke(ToolOperationOutcome.Success(newDoc))
                        onComplete(newDoc)
                    }
                } else {
                    runCatching { dest.delete() }
                    val err = failureMessage
                        ?: store.consumeLastStorageError()
                        ?: app.getString(R.string.vm_create_from_images_failed)
                    if (onOutcome == null) notify(err)
                    withContext(Dispatchers.Main) {
                        onOutcome?.invoke(ToolOperationOutcome.Failed(err))
                        onComplete(null)
                    }
                }
            } catch (ce: CancellationException) {
                runCatching { dest.delete() }
                throw ce
            }
        }
    }

    fun mergeDocumentsConfigured(
        docs: List<PdfDocument>,
        outputTitle: String,
        onProgress: ((Float?) -> Unit)? = null,
        onCancelled: (() -> Unit)? = null,
        onOutcome: ((ToolOperationOutcome<PdfDocument>) -> Unit)? = null,
        onComplete: (PdfDocument?) -> Unit = {},
    ): Job {
        if (docs.isEmpty()) {
            onOutcome?.invoke(ToolOperationOutcome.Failed(app.getString(R.string.vm_merge_documents_failed)))
            onComplete(null)
            return Job().apply { complete() }
        }
        prefsStore.recordToolUsed("merge")
        return launchCancellableToolOperation(
            unlockDocs = docs,
            unlockActionLabel = "Merge",
            targetDocIds = docs.map { it.id },
            onProgress = onProgress,
            onUnlockCancelled = {
                onOutcome?.invoke(ToolOperationOutcome.Cancelled)
                if (onCancelled != null) onCancelled() else onComplete(null)
            },
            onExecutionCancelled = {
                onOutcome?.invoke(ToolOperationOutcome.Cancelled)
                onCancelled?.invoke()
            },
            onBusyConflict = { msg ->
                if (onOutcome == null) notify(msg)
                onOutcome?.invoke(ToolOperationOutcome.Failed(msg))
                onComplete(null)
            },
        ) {
            reportProgress(null)
            val merged = withBusy(app.resources.getQuantityString(R.plurals.vm_busy_merging_pdfs, docs.size, docs.size)) {
                val passwords = docs.mapNotNull { d -> sessionPasswords[d.id]?.let { d.id to it } }.toMap()
                val outputEncConfig = resolveMergedEncryptionConfig(docs)
                val res = store.mergeDocuments(
                    docs = docs,
                    customTitle = outputTitle,
                    passwords = passwords,
                    outputEncryptionConfig = outputEncConfig,
                    ensureActive = ::ensureActive,
                )?.also { created ->
                    if (created.isEncrypted && outputEncConfig != null) {
                        sessionPasswords[created.id] = outputEncConfig.userPassword
                        sessionEncryptionPolicies[created.id] = outputEncConfig
                    }
                }
                refresh()
                res
            }
            ensureActive()
            reportProgress(1f)
            if (merged != null) {
                requestSystemSave(
                    docs = listOf(merged),
                    openAfterSave = merged,
                    modeAfterSave = EditorMode.Read,
                )
                notify(
                    message = UiText.StringResource(R.string.vm_merged_pdfs_into, docs.size, merged.name),
                    postSystemNotificationTitle = UiText.StringResource(R.string.vm_merge_complete_title),
                )
                withContext(Dispatchers.Main) {
                    onOutcome?.invoke(ToolOperationOutcome.Success(merged))
                    onComplete(merged)
                }
            } else {
                val storageErr = store.consumeLastStorageError()
                val errText = storageErr ?: app.getString(R.string.vm_merge_documents_failed)
                if (onOutcome == null) notify(errText)
                withContext(Dispatchers.Main) {
                    onOutcome?.invoke(ToolOperationOutcome.Failed(errText))
                    onComplete(null)
                }
            }
        }
    }

    fun openWelcomeGuide(onReady: (PdfDocument) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val doc = store.openOrCreateWelcomeGuide()
            if (doc != null) {
                prefsStore.markWelcomeSampleSeeded()
                _documents.value = store.documentsFlow.value
                withContext(Dispatchers.Main) {
                    onReady(doc)
                }
            } else {
                notify(UiText.StringResource(R.string.vm_welcome_guide_failed))
            }
        }
    }

    override fun onCleared() {
        isCleared.set(true)
        activeDraftCommitHook = null
        tabViewportStates.clear()
        val canRemoveWorkSession = inFlightAutoSaveCount.get() == 0 && !_editor.value.dirty
        if (canRemoveWorkSession) {
            activeWorkSessions.remove(workSessionId)
        }
        clearPageTextCache()
        synchronized(thumbnailFlushLock) {
            thumbnailFlushJob?.cancel()
            thumbnailFlushJob = null
        }
        thumbnailQueue.close()
        runCatching { flushPendingThumbnailPathsNow() }
        if (inFlightAutoSaveCount.get() == 0) {
            sessionPasswords.clear()
            sessionEncryptionPolicies.clear()
            synchronized(lock) {
                if (!anyTabHasDirtyOrUndoStateLocked()) {
                    legacyUndoJournal.clear()
                    undoJournalsByDocId.values.forEach { it.clear() }
                    undoJournalsByDocId.clear()
                    val currentSnapshotDir = File(app.filesDir, "snapshots")
                    if (currentSnapshotDir.exists()) {
                        currentSnapshotDir.listFiles()?.forEach { file ->
                            runCatching {
                                if (file.isDirectory) file.deleteRecursively() else file.delete()
                            }
                        }
                    }
                }
            }
        }
        sweepWorkDir()
        if (rustBackendDelegate.isInitialized()) {
            runCatching { rustBackendDelegate.value?.close() }
        }
        runCatching { rustBackendOverride?.close() }
        super.onCleared()
    }

    companion object {
        // Tracks live ViewModel session prefixes so one instance's sweep never removes another's working files.
        internal val activeWorkSessions: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        // Survives ViewModel cancellation so an onStop auto-save flush can finish writing safely.
        internal val appAutoSaveScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + Dispatchers.IO,
        )
        private const val THUMBNAIL_WORKER_COUNT = 2
        private const val THUMBNAIL_IDLE_FLUSH_DELAY_MS = 1_500L
        private const val THUMBNAIL_DRAIN_FLUSH_DELAY_MS = 250L
        internal const val DEFAULT_MAX_SEARCH_HITS = 200
        private const val SEARCH_CACHE_BYTES = 4 * 1024 * 1024
        internal const val MAX_OPEN_TABS = 8
        private const val PER_TAB_MAX_SNAPSHOT_BYTES = 32L * 1024L * 1024L
        private const val TOTAL_TAB_SNAPSHOT_BUDGET_BYTES = 96L * 1024L * 1024L

        internal const val KEY_ACTIVE_SYSTEM_SAVE_DOC_IDS = "active_system_save_doc_ids"
        internal const val KEY_ACTIVE_SYSTEM_SAVE_SUGGESTED_NAME = "active_system_save_suggested_name"
        internal const val KEY_ACTIVE_SYSTEM_SAVE_OPEN_DOC_ID = "active_system_save_open_doc_id"
        internal const val KEY_ACTIVE_SYSTEM_SAVE_MODE = "active_system_save_mode"
        internal const val KEY_ACTIVE_SYSTEM_SAVE_DISPATCHED = "active_system_save_dispatched"
        internal const val KEY_PENDING_SYSTEM_SAVES = "pending_system_saves"
        internal const val KEY_PENDING_NOTIF_ACTION_KIND = "pending_notif_action_kind"
        internal const val KEY_PENDING_NOTIF_ACTION_DOC_IDS = "pending_notif_action_doc_ids"
        internal const val NOTIF_ACTION_MERGE = "merge"
        internal const val NOTIF_ACTION_COMPRESS = "compress"
        internal const val NOTIF_ACTION_SPLIT = "split"
        internal const val NOTIF_ACTION_SCAN = "scan"
    }
}

/**
 * Request for a find-and-replace text rewrite that preserves every existing decoration.
 *
 * Find-and-replace only changes characters, so every style field is seeded from [block]. Passing
 * bare defaults here would make the engine treat the block's underline, strikethrough, highlight,
 * bold or italic as an explicit removal and silently strip them from the page.
 */
internal fun replacementTextEditRequest(block: PdfTextBlock, updatedText: String): com.mattar.app.pdf.TextEditRequest =
    com.mattar.app.pdf.TextEditRequest(
        block = block,
        text = updatedText,
        fontScale = 1f,
        color = block.colorArgb,
        alignment = block.alignment,
        bold = block.resolvedBold,
        italic = block.resolvedItalic,
        underline = block.isUnderline,
        strikethrough = block.isStrikethrough,
        highlightColor = block.highlightColorArgb,
        fontName = null,
    )

internal fun flattenedCopyName(originalName: String): String =
    if (originalName.startsWith("Flattened - ")) originalName else "Flattened - $originalName"

internal fun formatLibraryFlattenMessage(
    targetName: String,
    result: PdfDocumentOperations.FlattenResult,
    savedAsCopy: Boolean,
): UiText {
    val count = result.totalFlattened
    val countLabel = UiText.PluralResource(R.plurals.vm_items_made_permanent, count, count)
    return if (savedAsCopy) {
        if (count > 0) {
            UiText.StringResource(R.string.vm_flatten_saved_with_count, targetName, countLabel)
        } else {
            UiText.StringResource(R.string.vm_flatten_saved_none, targetName)
        }
    } else {
        if (count > 0) {
            UiText.StringResource(R.string.vm_flatten_updated_with_count, targetName, countLabel)
        } else {
            UiText.StringResource(R.string.vm_flatten_updated_none, targetName)
        }
    }
}

internal fun formatViewerFlattenMessage(result: PdfDocumentOperations.FlattenResult): UiText {
    val count = result.totalFlattened
    return if (count > 0) {
        val countLabel = UiText.PluralResource(R.plurals.vm_items_made_permanent, count, count)
        UiText.StringResource(R.string.vm_flatten_viewer_with_count, countLabel)
    } else {
        UiText.StringResource(R.string.vm_flatten_viewer_none)
    }
}
