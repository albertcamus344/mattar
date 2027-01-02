package com.mattar.app.features.create.scanner

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.data.ScanExportFormat
import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.ScanExportProgress
import com.mattar.app.data.ScannedPagePayload
import com.mattar.app.data.ScannedPageSource
import com.mattar.app.designsystem.components.DelayedIndicator
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarDropdownMenu
import com.mattar.app.designsystem.components.MattarFilterChip
import com.mattar.app.designsystem.components.MattarSelectableMenuItem
import com.mattar.app.designsystem.components.MattarSwitchRow
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.PredictiveBackContainer
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.features.create.DewarpStatus
import com.mattar.app.features.create.PendingCaptureUserOverrides
import com.mattar.app.features.create.SCANNER_PREVIEW_RAW_MAX_LONG_EDGE
import com.mattar.app.features.create.ScanCropNudgePopover
import com.mattar.app.features.create.ScanCropRotateControls
import com.mattar.app.features.create.ScanCropToolPanel
import com.mattar.app.features.create.ScanFilmstrip
import com.mattar.app.features.create.ScanFilterPreset
import com.mattar.app.features.create.ScanPreviewTopHud
import com.mattar.app.features.create.ScanToolButton
import com.mattar.app.features.create.ScannedPageItem
import com.mattar.app.features.create.ScannerPageCache
import com.mattar.app.features.create.ScannerSessionResources
import com.mattar.app.features.create.buildScanStatusBadgeLabel
import com.mattar.app.features.create.renderScannedPageForExport
import com.mattar.app.features.create.resolveScanAutoCropQuad
import com.mattar.app.features.create.sanitizeScanPdfTitle
import com.mattar.app.features.create.shouldShowAlreadyFlatSubtitle
import com.mattar.app.features.rememberConvertedFilesSaver
import com.mattar.app.features.shareFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Size as ComposeSize

private data class ScanRenderRequest(
    val page: ScannedPageItem,
    val fullSig: Int,
)

@Composable
internal fun CameraScannerReviewScreen(
    state: CameraScannerState,
    sheetScope: kotlinx.coroutines.CoroutineScope,
    pageCache: ScannerPageCache,
    sessionResources: ScannerSessionResources,
    mlDetector: LitertDocumentDetector,
    captureCoordinator: ScannerCaptureCoordinator,
    autoScanTracker: AutoScanTracker,
    onUpdatePageById: (pageId: String, cancelPendingIngestion: Boolean, transform: (ScannedPageItem) -> ScannedPageItem) -> Unit,
    onProcessAndCachePage: (
        rawBitmap: Bitmap?,
        item: ScannedPageItem,
        maxLongEdge: Int,
        keepInMemCache: Boolean,
        cacheStageResults: Boolean,
    ) -> Pair<ScannedPageItem, Bitmap>,
    onEnqueueSplitHalfRender: (splitItem: ScannedPageItem, preLoadedRawBitmap: Bitmap?) -> Unit,
    onProcessPendingCapture: (pendingItem: ScannedPageItem, preDecodedFullBitmap: Bitmap?, recyclePreDecodedFull: Boolean) -> Unit,
    onSaveScannedPdf: (source: ScannedPageSource, title: String, onFinished: (Boolean) -> Unit) -> Unit,
    onSaveScannedPdfWithOptions: (
        (source: ScannedPageSource, title: String, options: ScanExportOptions, onFinished: (Boolean) -> Unit) -> Unit
    )?,
    onSaveScannedPdfWithProgress: (
        (
            source: ScannedPageSource,
            title: String,
            options: ScanExportOptions,
            onProgress: (ScanExportProgress) -> Unit,
            onFinished: (Boolean) -> Unit,
        ) -> Unit
    )?,
    onSaveScannedPdfWithProgressAndError: (
        (
            source: ScannedPageSource,
            title: String,
            options: ScanExportOptions,
            onProgress: (ScanExportProgress) -> Unit,
            onFinished: (Boolean, String?) -> Unit,
        ) -> Unit
    )? = null,
    onExportSucceeded: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val haptic = LocalHapticFeedback.current
    val scope = sheetScope

    var showOverflowMenu by remember { mutableStateOf(false) }
    var pendingSafKeepReviewOpen by remember { mutableStateOf(false) }
    var pendingSafTempFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    val saveJpegFilesViaSaf = rememberConvertedFilesSaver(
        onSaved = { count ->
            val keepOpen = pendingSafKeepReviewOpen
            pendingSafKeepReviewOpen = false
            val filesToClean = pendingSafTempFiles
            pendingSafTempFiles = emptyList()
            filesToClean.forEach { runCatching { it.delete() } }
            if (!keepOpen) {
                onExportSucceeded?.invoke()
                onDismiss()
            } else {
                scope.launch {
                    state.snackbarHostState.currentSnackbarData?.dismiss()
                    state.snackbarHostState.showSnackbar(
                        resources.getQuantityString(R.plurals.viewer_saved_converted_files, count, count),
                    )
                }
            }
        },
        onError = { msg ->
            pendingSafKeepReviewOpen = false
            val filesToClean = pendingSafTempFiles
            pendingSafTempFiles = emptyList()
            filesToClean.forEach { runCatching { it.delete() } }
            scope.launch {
                state.snackbarHostState.currentSnackbarData?.dismiss()
                state.snackbarHostState.showSnackbar(msg)
            }
        },
    )

    fun launchJpegExport(
        targetPages: List<ScannedPageItem>,
        keepReviewOpen: Boolean,
        shareMode: Boolean,
    ) {
        if (state.isSavingPdf || state.isCapturing || state.isImportingGallery || targetPages.isEmpty()) return
        state.exportProgress = null
        state.isCancellingExport = false
        state.isExportingJpeg = true
        state.isSavingPdf = true
        state.snackbarHostState.currentSnackbarData?.dismiss()

        val title = sanitizeScanPdfTitle(state.outputTitle) ?: "Scanned Document"
        val optionsSnapshot = state.exportOptions
        val lowStorageMessage = resources.getString(R.string.scanner_export_insufficient_storage)
        val saveFailedMessage = resources.getString(R.string.scanner_save_jpeg_failed)
        val shareFailedMessage = resources.getString(R.string.scanner_share_jpeg_failed)
        val shareChooserTitle = resources.getQuantityString(
            R.plurals.scanner_share_jpegs_chooser,
            targetPages.size,
            targetPages.size,
        )

        val job = scope.launch {
            var exportLease: ScannerSessionResources.ExportLease? = null
            try {
                captureCoordinator.awaitAllPending()
                if (state.isCancellingExport) return@launch
                exportLease = sessionResources.tryBeginExport() ?: return@launch
                val lease = exportLease
                val decodeMaxLongEdge = optionsSnapshot.quality.decodeMaxLongEdge
                val outputMaxLongEdge = optionsSnapshot.quality.outputMaxLongEdge
                val exportSource = object : ScannedPageSource {
                    override val pageCount: Int = targetPages.size

                    override fun renderPage(index: Int): ScannedPagePayload? {
                        if (lease.isClosed) return null
                        val page = targetPages.getOrNull(index) ?: return null
                        return renderScannedPageForExport(
                            page = page,
                            pageCache = pageCache,
                            sessionResources = sessionResources,
                            decodeMaxLongEdge = decodeMaxLongEdge,
                            outputMaxLongEdge = outputMaxLongEdge,
                        )
                    }

                    override fun close() {
                        lease.close()
                    }
                }
                state.activeExportSource = exportSource
                val onProgress: (ScanExportProgress) -> Unit = { progress ->
                    scope.launch(Dispatchers.Main.immediate) {
                        if (state.isSavingPdf && !state.isCancellingExport) {
                            state.exportProgress = progress
                        }
                    }
                }
                val checkCancelled: () -> Unit = {
                    if (state.isCancellingExport) {
                        throw CancellationException("JPEG export cancelled")
                    }
                }
                if (shareMode) {
                    val shareDir = File(context.cacheDir, "shared").apply { mkdirs() }
                    val result = ScannerJpegExporter.exportPagesToTempJpegFiles(
                        targetDir = shareDir,
                        source = exportSource,
                        baseName = title,
                        quality = optionsSnapshot.quality,
                        onProgress = onProgress,
                        checkCancelled = checkCancelled,
                    )
                    result.onSuccess { files ->
                        state.activeExportSource = null
                        state.exportProgress = null
                        state.isSavingPdf = false
                        state.isExportingJpeg = false
                        state.isCancellingExport = false
                        shareFiles(
                            context = context,
                            files = files,
                            chooserTitle = shareChooserTitle,
                            mimeType = "image/jpeg",
                        )
                    }.onFailure { err ->
                        val msg = if (err is ScannerJpegExporter.InsufficientStorageException) {
                            lowStorageMessage
                        } else {
                            shareFailedMessage
                        }
                        state.snackbarHostState.currentSnackbarData?.dismiss()
                        state.snackbarHostState.showSnackbar(msg)
                    }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val result = ScannerJpegExporter.exportPagesToMediaStoreJpegs(
                        context = context,
                        source = exportSource,
                        baseName = title,
                        quality = optionsSnapshot.quality,
                        onProgress = onProgress,
                        checkCancelled = checkCancelled,
                    )
                    result.onSuccess { savedCount ->
                        state.activeExportSource = null
                        state.exportProgress = null
                        state.isSavingPdf = false
                        state.isExportingJpeg = false
                        state.isCancellingExport = false
                        if (!keepReviewOpen) {
                            onExportSucceeded?.invoke()
                            onDismiss()
                        } else {
                            state.snackbarHostState.currentSnackbarData?.dismiss()
                            state.snackbarHostState.showSnackbar(
                                resources.getQuantityString(
                                    R.plurals.scanner_saved_jpegs_to_pictures,
                                    savedCount,
                                    savedCount,
                                ),
                            )
                        }
                    }.onFailure { err ->
                        val msg = if (err is ScannerJpegExporter.InsufficientStorageException) {
                            lowStorageMessage
                        } else {
                            saveFailedMessage
                        }
                        state.snackbarHostState.currentSnackbarData?.dismiss()
                        state.snackbarHostState.showSnackbar(msg)
                    }
                } else {
                    val safTempDir = File(context.cacheDir, "scan_jpeg_saf_export").apply { mkdirs() }
                    val result = ScannerJpegExporter.exportPagesToTempJpegFiles(
                        targetDir = safTempDir,
                        source = exportSource,
                        baseName = title,
                        quality = optionsSnapshot.quality,
                        onProgress = onProgress,
                        checkCancelled = checkCancelled,
                    )
                    result.onSuccess { files ->
                        pendingSafKeepReviewOpen = keepReviewOpen
                        pendingSafTempFiles = files
                        state.activeExportSource = null
                        state.exportProgress = null
                        state.isSavingPdf = false
                        state.isExportingJpeg = false
                        state.isCancellingExport = false
                        saveJpegFilesViaSaf(files, "image/jpeg")
                    }.onFailure { err ->
                        val msg = if (err is ScannerJpegExporter.InsufficientStorageException) {
                            lowStorageMessage
                        } else {
                            saveFailedMessage
                        }
                        state.snackbarHostState.currentSnackbarData?.dismiss()
                        state.snackbarHostState.showSnackbar(msg)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                android.util.Log.w("CameraScannerReview", "JPEG export failed", e)
                if (!state.isCancellingExport) {
                    state.snackbarHostState.currentSnackbarData?.dismiss()
                    state.snackbarHostState.showSnackbar(saveFailedMessage)
                }
            } finally {
                exportLease?.close()
                state.activeExportSource = null
                state.activeJpegExportJob = null
                state.exportProgress = null
                state.isSavingPdf = false
                state.isExportingJpeg = false
                state.isCancellingExport = false
            }
        }
        state.activeJpegExportJob = job
    }

    fun updatePageById(
        pageId: String,
        cancelPendingIngestion: Boolean = false,
        transform: (ScannedPageItem) -> ScannedPageItem,
    ) = onUpdatePageById(pageId, cancelPendingIngestion, transform)

    fun processAndCachePage(
        rawBitmap: Bitmap? = null,
        item: ScannedPageItem,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
        keepInMemCache: Boolean = true,
        cacheStageResults: Boolean = false,
    ): Pair<ScannedPageItem, Bitmap> = onProcessAndCachePage(rawBitmap, item, maxLongEdge, keepInMemCache, cacheStageResults)

    fun enqueueSplitHalfRender(
        splitItem: ScannedPageItem,
        preLoadedRawBitmap: Bitmap? = null,
    ) = onEnqueueSplitHalfRender(splitItem, preLoadedRawBitmap)

    fun processPendingCapture(
        pendingItem: ScannedPageItem,
        preDecodedFullBitmap: Bitmap? = null,
        recyclePreDecodedFull: Boolean = false,
    ) = onProcessPendingCapture(pendingItem, preDecodedFullBitmap, recyclePreDecodedFull)
    // =========================================================================================
    // Scan review and enhancement screen
    // =========================================================================================
    val currentIdx = state.selectedPageIndex.coerceIn(0, state.pages.lastIndex)
    val currentPage = state.pages[currentIdx]

    val currentSig = currentPage.processingSignature()
    var processedBitmap by remember(currentPage.id) {
        mutableStateOf(pageCache.getProcessedMemOnly(currentPage.id, currentSig))
    }
    var rawForCropOrCompare by remember(currentPage.id) { mutableStateOf<Bitmap?>(null) }
    var holdCompareOriginal by remember(currentPage.id) { mutableStateOf(false) }
    var holdCompareJob by remember(currentPage.id) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val isComparingOriginal = state.compareOriginal || holdCompareOriginal
    var fingerReport by remember(currentPage.id) { mutableStateOf(currentPage.cachedFingerReport) }
    var dewarpStatus by remember(currentPage.id) {
        mutableStateOf(
            if (currentPage.isPendingProcessing && currentPage.flattenPage) {
                DewarpStatus.PENDING
            } else {
                currentPage.cachedDewarpStatus
            },
        )
    }
    var isProcessingPreview by remember { mutableStateOf(false) }

    // Load raw image lazily ONLY when user enters Crop mode or holds/toggles Compare Original
    LaunchedEffect(currentPage.id, state.activeTool, isComparingOriginal) {
        val existingRaw = rawForCropOrCompare
        if ((state.activeTool == ScanEditorTool.CROP || isComparingOriginal) && (existingRaw == null || existingRaw.isRecycled)) {
            rawForCropOrCompare = withContext(Dispatchers.IO) { pageCache.getRaw(currentPage) }
        }
    }

    var selectedCropHandle by remember(currentPage.id) { mutableStateOf(CropHandle.TOP_LEFT) }
    var fineCropNudge by remember { mutableStateOf(false) }
    var showCropNudgePopover by remember { mutableStateOf(false) }
    var cropNudgeLoupePulse by remember { mutableIntStateOf(0) }
    var isCropPopoverNudging by remember { mutableStateOf(false) }

    LaunchedEffect(state.activeTool, state.reviewMode) {
        if (state.activeTool != ScanEditorTool.CROP || !state.reviewMode) {
            showCropNudgePopover = false
            isCropPopoverNudging = false
        }
    }

    LaunchedEffect(showCropNudgePopover) {
        if (!showCropNudgePopover) {
            isCropPopoverNudging = false
        }
    }

    LaunchedEffect(cropNudgeLoupePulse) {
        if (cropNudgeLoupePulse > 0) {
            delay(1_200L)
            isCropPopoverNudging = false
        }
    }

    val popoverReducedMotion = LocalReducedMotion.current
    val popoverBackEnabled = showCropNudgePopover && !state.isSavingPdf
    if (popoverReducedMotion) {
        BackHandler(enabled = popoverBackEnabled) {
            showCropNudgePopover = false
        }
    } else {
        PredictiveBackHandler(enabled = popoverBackEnabled) { progressFlow ->
            try {
                progressFlow.collect { }
                showCropNudgePopover = false
            } catch (_: CancellationException) {
                // Back gesture cancelled; keep crop nudge popover open.
            }
        }
    }

    val latestCurrentPageId by rememberUpdatedState(currentPage.id)
    val latestCurrentSig by rememberUpdatedState(currentSig)
    val latestActiveTool by rememberUpdatedState(state.activeTool)
    val latestCurrentPagePending by rememberUpdatedState(currentPage.isPendingProcessing)

    // Route queue callbacks through rememberUpdatedState so switching pages updates the
    // active page's remember(currentPage.id) state holders rather than the first page's.
    val latestOnRenderResult by rememberUpdatedState<
        (ScanRenderRequest, Pair<ScannedPageItem, Bitmap>, Boolean) -> Unit,
    >(
        { req, (updatedItem, newBmp), hasMorePending ->
            val idxNow = state.pages.indexOfFirst { it.id == req.page.id }
            if (idxNow >= 0 && state.pages[idxNow].processingSignature() == req.fullSig) {
                state.pages[idxNow] = state.pages[idxNow].copy(
                    rawBitmap = updatedItem.rawBitmap,
                    thumbnailBitmap = updatedItem.thumbnailBitmap,
                    processedSignature = req.fullSig,
                    cachedFingerReport = updatedItem.cachedFingerReport,
                    cachedDewarpStatus = updatedItem.cachedDewarpStatus,
                )
            }
            if (
                latestCurrentPageId == req.page.id &&
                latestCurrentSig == req.fullSig &&
                latestActiveTool != ScanEditorTool.CROP
            ) {
                processedBitmap = newBmp
                fingerReport = updatedItem.cachedFingerReport
                dewarpStatus = updatedItem.cachedDewarpStatus
                isProcessingPreview = hasMorePending
            } else if (!hasMorePending && !latestCurrentPagePending) {
                isProcessingPreview = false
            }
        },
    )
    val latestOnRenderError by rememberUpdatedState<() -> Unit>({
        if (!latestCurrentPagePending) {
            isProcessingPreview = false
        }
    })

    val studioRenderQueue = remember(pageCache, scope) {
        ScanRenderQueue<ScanRenderRequest, Pair<ScannedPageItem, Bitmap>>(
            scope = scope,
            workerDispatcher = Dispatchers.Default,
            debounceMs = 55L,
            render = { req ->
                processAndCachePage(
                    rawBitmap = null,
                    item = req.page,
                    maxLongEdge = 1600,
                )
            },
            onResult = { req, result, hasMorePending ->
                withContext(Dispatchers.Main) {
                    latestOnRenderResult(req, result, hasMorePending)
                }
            },
            onError = { _, _ ->
                withContext(Dispatchers.Main) {
                    latestOnRenderError()
                }
            },
        )
    }

    DisposableEffect(studioRenderQueue) {
        onDispose { studioRenderQueue.close() }
    }

    LaunchedEffect(currentPage.id, currentSig, currentPage.isPendingProcessing, state.activeTool) {
        if (state.activeTool == ScanEditorTool.CROP) {
            studioRenderQueue.cancelPending()
            isProcessingPreview = false
            return@LaunchedEffect
        }
        if (currentPage.isPendingProcessing) {
            // Background capture ingestion is still running for this page: display the fast
            // preview thumbnail immediately and swap in the processed bitmap once ingestion completes.
            studioRenderQueue.cancelPending()
            processedBitmap = null
            if (currentPage.flattenPage) {
                dewarpStatus = DewarpStatus.PENDING
            }
            isProcessingPreview = true
            return@LaunchedEffect
        }
        // Fast path 1: instant 0 ms hit from in-memory LRU cache
        val memHit = pageCache.getProcessedMemOnly(currentPage.id, currentSig)
        if (memHit != null) {
            studioRenderQueue.cancelPending()
            processedBitmap = memHit
            fingerReport = currentPage.cachedFingerReport
            dewarpStatus = currentPage.cachedDewarpStatus
            isProcessingPreview = false
            return@LaunchedEffect
        }
        // Fast path 2: ~20 ms load from disk cache (still ZERO reprocessing!)
        val diskHit = withContext(Dispatchers.IO) { pageCache.getProcessed(currentPage.id, currentSig) }
        if (diskHit != null) {
            studioRenderQueue.cancelPending()
            processedBitmap = diskHit
            fingerReport = currentPage.cachedFingerReport
            dewarpStatus = currentPage.cachedDewarpStatus
            isProcessingPreview = false
            return@LaunchedEffect
        }
        // Single-flight queue: coalesce rapid slider/filter ticks and run at most one native job at a time
        if (currentPage.flattenPage) {
            dewarpStatus = DewarpStatus.PENDING
        } else {
            dewarpStatus = DewarpStatus.NOT_REQUESTED
        }
        isProcessingPreview = true
        studioRenderQueue.submit(
            request = ScanRenderRequest(page = currentPage, fullSig = currentSig),
            debounce = processedBitmap != null,
        )
    }

    fun exitStudioToCamera(retakePageId: String? = null) {
        state.retakeTargetPageId = retakePageId
        state.reviewMode = false
        state.compareOriginal = false
        state.activeTool = ScanEditorTool.FILTERS
    }

    PredictiveBackContainer(
        enabled = !state.isSavingPdf && !showCropNudgePopover,
        onBack = {
            if (!state.isSavingPdf) {
                if (showCropNudgePopover) {
                    showCropNudgePopover = false
                } else {
                    exitStudioToCamera()
                }
            }
        },
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                val isCompactHeight = maxHeight < 480.dp
                val isCompactLandscape = maxWidth > maxHeight && isCompactHeight
                val showBottomFilmstrip = state.activeTool != ScanEditorTool.CROP && !isCompactLandscape
                val showLeadingPageStrip = state.activeTool != ScanEditorTool.CROP && isCompactLandscape
                val studioFilmstripState = rememberLazyListState()
                val onSelectReviewPage: (Int) -> Unit = { idx ->
                    state.selectedPageIndex = idx
                    state.compareOriginal = false
                }
                val onSwapReviewPage: (Int, Int) -> Unit = { fromIdx, toIdx ->
                    if (fromIdx in state.pages.indices && toIdx in state.pages.indices && fromIdx != toIdx) {
                        val moved = state.pages.removeAt(fromIdx)
                        state.pages.add(toIdx, moved)
                        state.selectedPageIndex = toIdx
                    }
                }
                val onAddReviewPage: () -> Unit = {
                    exitStudioToCamera()
                }
                val onRetakeReviewPage: () -> Unit = {
                    if (currentIdx in state.pages.indices) {
                        exitStudioToCamera(retakePageId = state.pages[currentIdx].id)
                    }
                }
                val onDeleteReviewPage: () -> Unit = {
                    val removedIndex = currentIdx
                    val removedPage = state.pages[removedIndex]
                    val wasPending = removedPage.isPendingProcessing
                    val wasSinglePageInStudio = state.reviewMode && state.pages.size == 1
                    captureCoordinator.cancelPage(removedPage.id)
                    val removedOverrides = state.pendingUserOverrides.remove(removedPage.id)
                    sessionResources.evictUvdocGridsForPage(removedPage.id)
                    state.pages.removeAt(removedIndex)
                    val removedRawKey = removedPage.rawCacheKey
                    val removedFingerprint = autoScanTracker.releaseFingerprintIfUnreferenced(
                        removedRawCacheKey = removedRawKey,
                        remainingRawCacheKeys = state.pages.map { it.rawCacheKey },
                    )
                    state.compareOriginal = false
                    state.selectedPageIndex = removedIndex
                        .coerceAtMost(state.pages.lastIndex)
                        .coerceAtLeast(0)
                    if (state.pages.isEmpty()) {
                        exitStudioToCamera()
                    }
                    scope.launch {
                        state.snackbarHostState.currentSnackbarData?.dismiss()
                        val result = state.snackbarHostState.showSnackbar(
                            message = resources.getString(R.string.scanner_page_deleted, removedIndex + 1),
                            actionLabel = resources.getString(R.string.common_undo),
                            duration = SnackbarDuration.Short,
                        )
                        if (result == SnackbarResult.ActionPerformed && !state.isSavingPdf) {
                            val restoreIndex = removedIndex.coerceIn(0, state.pages.size)
                            val shouldStayInStudio = state.reviewMode || (wasSinglePageInStudio && state.pages.isEmpty())
                            state.pages.add(restoreIndex, removedPage)
                            if (removedRawKey != null && removedFingerprint != null) {
                                autoScanTracker.commitCapturedFingerprint(
                                    pageKey = removedRawKey,
                                    fp = removedFingerprint,
                                    lockCurrentScene = false,
                                )
                            }
                            state.selectedPageIndex = restoreIndex
                            if (shouldStayInStudio) {
                                state.reviewMode = true
                            }
                            if (wasPending) {
                                if (removedOverrides != null) {
                                    state.pendingUserOverrides[removedPage.id] = removedOverrides
                                }
                                if (removedPage.isPendingSplitRender) {
                                    enqueueSplitHalfRender(removedPage)
                                } else {
                                    processPendingCapture(removedPage)
                                }
                            }
                        }
                    }
                }
                val sectionSpacerDp = if (isCompactHeight) {
                    4.dp
                } else if (state.activeTool == ScanEditorTool.CROP) {
                    8.dp
                } else {
                    10.dp
                }

                Column(modifier = Modifier.fillMaxSize()) {
                    // STUDIO TOP BAR
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = 16.dp,
                                vertical = if (isCompactHeight) 2.dp else 10.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            onClick = { exitStudioToCamera() },
                            enabled = !state.isSavingPdf,
                            modifier = Modifier.size(48.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = CircleShape,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    MaterialSymbols.ArrowBack,
                                    contentDescription = stringResource(R.string.scanner_back_to_camera_cd),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        // Editable title pill
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable { state.showRenameDialog = true }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = state.outputTitle.removeSuffix(".pdf"),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    MaterialSymbols.Edit,
                                    contentDescription = stringResource(R.string.scanner_rename_scan_cd),
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val importProgress = state.galleryImportProgress
                            val studioSubtitle = if (state.isImportingGallery) {
                                if (importProgress != null && importProgress.second > 1) {
                                    stringResource(
                                        R.string.scanner_importing_photos_progress,
                                        importProgress.first,
                                        importProgress.second,
                                    )
                                } else {
                                    stringResource(R.string.scanner_importing_photos)
                                }
                            } else {
                                "${currentIdx + 1} / ${state.pages.size} · ${stringResource(currentPage.filter.labelRes)}"
                            }
                            Text(
                                text = studioSubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        val hasCustomExportOptions = state.exportOptions != state.sessionDefaultExportOptions
                        val exportSettingsCd = stringResource(R.string.scanner_export_settings)
                        val customExportSettingsActiveState =
                            stringResource(R.string.scanner_export_custom_settings_active_state)
                        Surface(
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(MaterialTheme.shapes.small)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = exportSettingsCd
                                    if (hasCustomExportOptions) {
                                        stateDescription = customExportSettingsActiveState
                                    }
                                }
                                .clickable(
                                    enabled = !state.isSavingPdf,
                                    role = Role.Button,
                                    onClick = { state.showExportOptionsDialog = true },
                                ),
                            shape = MaterialTheme.shapes.small,
                            color = Color.Transparent,
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                BadgedBox(
                                    badge = {
                                        if (hasCustomExportOptions) {
                                            Badge(
                                                modifier = Modifier.testTag("export_options_active_badge"),
                                            )
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Tune,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.scanner_options),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Box {
                            IconButton(
                                onClick = { showOverflowMenu = true },
                                enabled = !state.isSavingPdf && !state.isCapturing && !state.isImportingGallery,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("scanner_review_overflow_button"),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.MoreVert,
                                    contentDescription = stringResource(R.string.scanner_more_review_actions_cd),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            MattarDropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false },
                            ) {
                                MattarSelectableMenuItem(
                                    text = stringResource(R.string.scanner_save_page_as_jpeg),
                                    selected = false,
                                    onClick = {
                                        showOverflowMenu = false
                                        launchJpegExport(
                                            targetPages = listOf(currentPage),
                                            keepReviewOpen = true,
                                            shareMode = false,
                                        )
                                    },
                                )
                                MattarSelectableMenuItem(
                                    text = stringResource(
                                        if (state.pages.size > 1) {
                                            R.string.scanner_share_all_as_jpeg
                                        } else {
                                            R.string.scanner_share_page_as_jpeg
                                        },
                                    ),
                                    selected = false,
                                    onClick = {
                                        showOverflowMenu = false
                                        launchJpegExport(
                                            targetPages = state.pages.toList(),
                                            keepReviewOpen = true,
                                            shareMode = true,
                                        )
                                    },
                                )
                            }
                        }

                        // Primary Save CTA pill (Save PDF or Save JPEG / Save JPEGs)
                        val savePdfFailedMessage = stringResource(R.string.scanner_save_pdf_failed)
                        val isJpegFormat = state.exportOptions.format == ScanExportFormat.JPEG
                        Button(
                            onClick = {
                                if (state.isSavingPdf || state.isCapturing || state.isImportingGallery || state.pages.isEmpty()) return@Button
                                if (state.exportOptions.format == ScanExportFormat.JPEG) {
                                    launchJpegExport(
                                        targetPages = state.pages.toList(),
                                        keepReviewOpen = false,
                                        shareMode = false,
                                    )
                                    return@Button
                                }
                                state.exportProgress = null
                                state.isCancellingExport = false
                                state.isExportingJpeg = false
                                state.isSavingPdf = true
                                state.snackbarHostState.currentSnackbarData?.dismiss()
                                val title = sanitizeScanPdfTitle(state.outputTitle) ?: "Scanned Document.pdf"
                                val optionsSnapshot = state.exportOptions
                                scope.launch {
                                    captureCoordinator.awaitAllPending()
                                    if (state.isCancellingExport) {
                                        state.exportProgress = null
                                        state.isSavingPdf = false
                                        state.isCancellingExport = false
                                        return@launch
                                    }
                                    val snapshotPages = state.pages.toList()
                                    if (snapshotPages.isEmpty()) {
                                        state.exportProgress = null
                                        state.isSavingPdf = false
                                        state.isCancellingExport = false
                                        return@launch
                                    }
                                    val exportLease = sessionResources.tryBeginExport() ?: run {
                                        state.exportProgress = null
                                        state.isSavingPdf = false
                                        state.isCancellingExport = false
                                        return@launch
                                    }
                                    val decodeMaxLongEdge = optionsSnapshot.quality.decodeMaxLongEdge
                                    val outputMaxLongEdge = optionsSnapshot.quality.outputMaxLongEdge
                                    val exportSource = object : ScannedPageSource {
                                        override val pageCount: Int = snapshotPages.size

                                        override fun renderPage(index: Int): ScannedPagePayload? {
                                            if (exportLease.isClosed) return null
                                            val page = snapshotPages.getOrNull(index) ?: return null
                                            return renderScannedPageForExport(
                                                page = page,
                                                pageCache = pageCache,
                                                sessionResources = sessionResources,
                                                decodeMaxLongEdge = decodeMaxLongEdge,
                                                outputMaxLongEdge = outputMaxLongEdge,
                                            )
                                        }

                                        override fun close() {
                                            exportLease.close()
                                        }
                                    }
                                    if (state.isCancellingExport) {
                                        exportSource.close()
                                        state.activeExportSource = null
                                        state.exportProgress = null
                                        state.isSavingPdf = false
                                        state.isCancellingExport = false
                                        return@launch
                                    }
                                    state.activeExportSource = exportSource
                                    val onSaveCompleteWithError: (Boolean, String?) -> Unit = { saved, failureMessage ->
                                        val cancelled = state.isCancellingExport
                                        state.activeExportSource = null
                                        state.exportProgress = null
                                        state.isSavingPdf = false
                                        state.isCancellingExport = false
                                        if (saved) {
                                            onExportSucceeded?.invoke()
                                            onDismiss()
                                        } else {
                                            exportSource.close()
                                            if (!cancelled) {
                                                val resolvedError = failureMessage?.takeIf { it.isNotBlank() }
                                                    ?: savePdfFailedMessage
                                                scope.launch {
                                                    state.snackbarHostState.currentSnackbarData?.dismiss()
                                                    state.snackbarHostState.showSnackbar(resolvedError)
                                                }
                                            }
                                        }
                                    }
                                    val onSaveComplete: (Boolean) -> Unit = { saved ->
                                        onSaveCompleteWithError(saved, null)
                                    }
                                    val onExportProgress: (ScanExportProgress) -> Unit = { progress ->
                                        scope.launch(Dispatchers.Main.immediate) {
                                            if (state.isSavingPdf && !state.isCancellingExport) {
                                                state.exportProgress = progress
                                            }
                                        }
                                    }
                                    try {
                                        val saveWithProgressAndError = onSaveScannedPdfWithProgressAndError
                                        val saveWithProgress = onSaveScannedPdfWithProgress
                                        val saveWithOptions = onSaveScannedPdfWithOptions
                                        if (saveWithProgressAndError != null) {
                                            saveWithProgressAndError(
                                                exportSource,
                                                title,
                                                optionsSnapshot,
                                                onExportProgress,
                                                onSaveCompleteWithError,
                                            )
                                        } else if (saveWithProgress != null) {
                                            saveWithProgress(exportSource, title, optionsSnapshot, onExportProgress, onSaveComplete)
                                        } else if (saveWithOptions != null) {
                                            saveWithOptions(exportSource, title, optionsSnapshot, onSaveComplete)
                                        } else {
                                            onSaveScannedPdf(exportSource, title, onSaveComplete)
                                        }
                                    } catch (t: Throwable) {
                                        val cancelled = state.isCancellingExport
                                        exportSource.close()
                                        state.activeExportSource = null
                                        state.exportProgress = null
                                        state.isSavingPdf = false
                                        state.isCancellingExport = false
                                        if (t is kotlinx.coroutines.CancellationException) throw t
                                        if (!cancelled) {
                                            state.snackbarHostState.showSnackbar(savePdfFailedMessage)
                                        }
                                    }
                                }
                            },
                            enabled = !state.isCapturing && !state.isImportingGallery,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(MaterialSymbols.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (isJpegFormat) {
                                    stringResource(
                                        if (state.pages.size > 1) {
                                            R.string.scanner_save_jpeg_multiple
                                        } else {
                                            R.string.scanner_save_jpeg_single
                                        },
                                    )
                                } else {
                                    stringResource(R.string.scanner_save_pdf)
                                },
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    // STUDIO BODY: optional leading page strip + stage/tool panel + trailing tool rail in compact landscape
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        if (showLeadingPageStrip) {
                            ScanFilmstrip(
                                pages = state.pages,
                                currentIdx = currentIdx,
                                listState = studioFilmstripState,
                                isVertical = true,
                                onSelectPage = onSelectReviewPage,
                                onSwapPage = onSwapReviewPage,
                                onAddPage = onAddReviewPage,
                                onRetakePage = onRetakeReviewPage,
                                onDeletePage = onDeleteReviewPage,
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(start = 8.dp, bottom = 4.dp),
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        ) {
                            // MAIN INTERACTIVE DOCUMENT STAGE
                            var stageSize by remember { mutableStateOf(IntSize.Zero) }
                            var previewZoom by remember(currentPage.id) { mutableFloatStateOf(1f) }
                            var previewPan by remember(currentPage.id) { mutableStateOf(Offset.Zero) }
                            val stageInnerPadding = when {
                                state.activeTool == ScanEditorTool.CROP -> 0.dp
                                isCompactHeight -> 4.dp
                                else -> 10.dp
                            }
                            val stageHorizontalPadding = if (showLeadingPageStrip) 8.dp else 16.dp
                            if (state.activeTool != ScanEditorTool.CROP) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = stageHorizontalPadding)
                                        .testTag("scan_preview_hud_strip"),
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    ScanPreviewTopHud(
                                        statusLabel = if (isComparingOriginal) {
                                            null
                                        } else {
                                            buildScanStatusBadgeLabel(
                                                page = currentPage,
                                                dewarpStatus = dewarpStatus,
                                                fingersDetected = fingerReport.fingersDetected,
                                            )?.let { stringResource(it) }
                                        },
                                        compareOriginal = isComparingOriginal,
                                        onToggleCompare = {
                                            holdCompareJob?.cancel()
                                            holdCompareJob = null
                                            holdCompareOriginal = false
                                            state.compareOriginal = !state.compareOriginal
                                        },
                                        onRotateLeft = {
                                            updatePageById(currentPage.id) {
                                                it.copy(rotationDeg = normalizeRotationDegrees(it.rotationDeg - 90))
                                            }
                                        },
                                        onRotateRight = {
                                            updatePageById(currentPage.id) {
                                                it.copy(rotationDeg = normalizeRotationDegrees(it.rotationDeg + 90))
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(horizontal = stageHorizontalPadding)
                                    .testTag("scan_preview_canvas_box")
                                    .clip(MaterialTheme.shapes.large)
                                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                                    .onSizeChanged { stageSize = it }
                                    .padding(stageInnerPadding),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (state.activeTool == ScanEditorTool.CROP) {
                                    val cropRawBitmap = rawForCropOrCompare?.takeIf { !it.isRecycled }
                                    val nudgeCurrentHandle: (Int, Int) -> Unit = { dx, dy ->
                                        val step = if (fineCropNudge) 0.01f else 0.05f
                                        val nudged = nudgeDocumentQuad(
                                            rawQuad = currentPage.effectiveQuad(),
                                            rotationDeg = currentPage.rotationDeg,
                                            handle = selectedCropHandle,
                                            dxNorm = dx * step,
                                            dyNorm = dy * step,
                                        )
                                        if (nudged != null) {
                                            isCropPopoverNudging = true
                                            cropNudgeLoupePulse++
                                            updatePageById(currentPage.id, cancelPendingIngestion = true) {
                                                it.copy(quad = nudged)
                                            }
                                        }
                                    }
                                    if (cropRawBitmap != null) {
                                        InteractiveQuadCropCanvas(
                                            bitmap = cropRawBitmap,
                                            quad = currentPage.effectiveQuad(),
                                            rotationDeg = currentPage.rotationDeg,
                                            onQuadChange = { newQuad ->
                                                updatePageById(currentPage.id, cancelPendingIngestion = true) {
                                                    it.copy(quad = newQuad)
                                                }
                                            },
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .testTag("crop_canvas"),
                                            selectedHandle = selectedCropHandle,
                                            onSelectedHandleChange = { handle ->
                                                if (handle != null) {
                                                    selectedCropHandle = handle
                                                }
                                            },
                                            nudgeStep = if (fineCropNudge) 0.01f else 0.05f,
                                            showMagnifierLoupe = isCropPopoverNudging,
                                        )
                                    } else {
                                        MiniLoader(
                                            size = 28.dp,
                                            primaryColor = MaterialTheme.colorScheme.primary,
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        )
                                    }

                                    // Top-right quick rotate controls directly accessible in Crop mode
                                    ScanCropRotateControls(
                                        onRotateLeft = {
                                            updatePageById(currentPage.id) {
                                                it.copy(rotationDeg = normalizeRotationDegrees(it.rotationDeg - 90))
                                            }
                                        },
                                        onRotateRight = {
                                            updatePageById(currentPage.id) {
                                                it.copy(rotationDeg = normalizeRotationDegrees(it.rotationDeg + 90))
                                            }
                                        },
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(6.dp),
                                    )

                                    // On-demand precision Nudge popover anchored above the dock
                                    if (showCropNudgePopover) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .testTag("crop_nudge_dismiss_scrim")
                                                .clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null,
                                                    onClick = { showCropNudgePopover = false },
                                                ),
                                        )
                                        ScanCropNudgePopover(
                                            selectedHandle = selectedCropHandle,
                                            onSelectedHandleChange = { selectedCropHandle = it },
                                            fineStep = fineCropNudge,
                                            onToggleFineStep = { fineCropNudge = !fineCropNudge },
                                            handleReadout = formatCropHandleReadout(
                                                rawQuad = currentPage.effectiveQuad(),
                                                rotationDeg = currentPage.rotationDeg,
                                                handle = selectedCropHandle,
                                            ),
                                            onNudge = nudgeCurrentHandle,
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(8.dp),
                                        )
                                    }
                                } else {
                                    val rawCompareBitmap = if (isComparingOriginal) {
                                        rawForCropOrCompare?.takeIf { !it.isRecycled }
                                    } else {
                                        null
                                    }
                                    if (isComparingOriginal && rawCompareBitmap == null) {
                                        MiniLoader(
                                            size = 28.dp,
                                            primaryColor = MaterialTheme.colorScheme.primary,
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        )
                                    } else {
                                        val rotatedCompareBitmap = rawCompareBitmap?.let { rawBmp ->
                                            rememberRotatedBitmap(rawBmp, currentPage.rotationDeg).first
                                        }
                                        val displayBmp = if (isComparingOriginal) {
                                            rotatedCompareBitmap
                                        } else {
                                            processedBitmap ?: currentPage.displayThumbnail()
                                        }
                                        val previewImageBitmap = remember(displayBmp) {
                                            if (displayBmp != null && !displayBmp.isRecycled) displayBmp.asImageBitmap() else null
                                        }
                                        if (previewImageBitmap != null) {
                                            Image(
                                                bitmap = previewImageBitmap,
                                                contentDescription = stringResource(R.string.scanner_scanned_page_preview_cd),
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .graphicsLayer {
                                                        scaleX = previewZoom
                                                        scaleY = previewZoom
                                                        translationX = previewPan.x
                                                        translationY = previewPan.y
                                                    }
                                                    .pointerInput(currentPage.id) {
                                                        detectTapGestures(
                                                            onDoubleTap = {
                                                                if (previewZoom > 1.05f) {
                                                                    previewZoom = 1f
                                                                    previewPan = Offset.Zero
                                                                } else {
                                                                    previewZoom = 2.5f
                                                                }
                                                            },
                                                            onPress = {
                                                                holdCompareJob?.cancel()
                                                                val pendingHold = scope.launch {
                                                                    delay(200L)
                                                                    holdCompareOriginal = true
                                                                }
                                                                holdCompareJob = pendingHold
                                                                try {
                                                                    tryAwaitRelease()
                                                                } finally {
                                                                    pendingHold.cancel()
                                                                    if (holdCompareJob === pendingHold) {
                                                                        holdCompareJob = null
                                                                    }
                                                                    holdCompareOriginal = false
                                                                }
                                                            },
                                                        )
                                                    }
                                                    .pointerInput(currentPage.id, stageSize) {
                                                        detectTransformGestures { _, pan, zoom, _ ->
                                                            if (zoom != 1f || pan != Offset.Zero) {
                                                                holdCompareJob?.cancel()
                                                                holdCompareJob = null
                                                                holdCompareOriginal = false
                                                            }
                                                            val newZoom = (previewZoom * zoom).coerceIn(1f, 4f)
                                                            previewZoom = newZoom
                                                            if (newZoom <= 1.02f) {
                                                                previewZoom = 1f
                                                                previewPan = Offset.Zero
                                                            } else {
                                                                val maxX = ((stageSize.width * (newZoom - 1f)) * 0.5f).coerceAtLeast(0f)
                                                                val maxY = ((stageSize.height * (newZoom - 1f)) * 0.5f).coerceAtLeast(0f)
                                                                previewPan = Offset(
                                                                    x = (previewPan.x + pan.x).coerceIn(-maxX, maxX),
                                                                    y = (previewPan.y + pan.y).coerceIn(-maxY, maxY),
                                                                )
                                                            }
                                                        }
                                                    },
                                                contentScale = ContentScale.Fit,
                                            )
                                        }
                                    }

                                    // Processing spinner overlay
                                    if (isProcessingPreview && !isComparingOriginal) {
                                        Surface(
                                            modifier = Modifier.align(Alignment.Center),
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                                        ) {
                                            Box(modifier = Modifier.padding(12.dp)) {
                                                DelayedIndicator {
                                                    MiniLoader(
                                                        size = 24.dp,
                                                        primaryColor = MaterialTheme.colorScheme.primary,
                                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(sectionSpacerDp))

                            // COMPACT MULTI-PAGE FILMSTRIP + PINNED TRAILING ACTION DOCK
                            // (rendered at bottom in portrait/tablet; moved to leading vertical rail in compact landscape; hidden in Crop mode)
                            if (showBottomFilmstrip) {
                                ScanFilmstrip(
                                    pages = state.pages,
                                    currentIdx = currentIdx,
                                    listState = studioFilmstripState,
                                    onSelectPage = onSelectReviewPage,
                                    onSwapPage = onSwapReviewPage,
                                    onAddPage = onAddReviewPage,
                                    onRetakePage = onRetakeReviewPage,
                                    onDeletePage = onDeleteReviewPage,
                                )
                                Spacer(Modifier.height(sectionSpacerDp))
                            }

                            // ACTIVE TOOL CONTROL CARD (tonal surface)
                            fun applySettingToAllPages(
                                updateOverrides: (PendingCaptureUserOverrides) -> PendingCaptureUserOverrides,
                                transform: (ScannedPageItem) -> ScannedPageItem,
                            ) {
                                state.compareOriginal = false
                                for (i in state.pages.indices) {
                                    val before = state.pages[i]
                                    val after = transform(before)
                                    if (after.processingSignature() == before.processingSignature()) continue
                                    state.pages[i] = after
                                    if (after.isPendingProcessing) {
                                        val existing = state.pendingUserOverrides[after.id] ?: PendingCaptureUserOverrides()
                                        state.pendingUserOverrides[after.id] = updateOverrides(existing)
                                    } else if (after.id != currentPage.id) {
                                        val expectedSig = after.processingSignature()
                                        captureCoordinator.enqueue(pageId = after.id, tag = "thumb") {
                                            val (updated, processedBmp) = processAndCachePage(
                                                rawBitmap = null,
                                                item = after,
                                                maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                                                keepInMemCache = false,
                                                cacheStageResults = true,
                                            )
                                            try {
                                                withContext(Dispatchers.Main) {
                                                    val idxNow = state.pages.indexOfFirst { it.id == after.id }
                                                    if (idxNow >= 0 && state.pages[idxNow].processingSignature() == expectedSig) {
                                                        state.pages[idxNow] = state.pages[idxNow].copy(
                                                            thumbnailBitmap = updated.thumbnailBitmap,
                                                            processedSignature = expectedSig,
                                                            cachedFingerReport = updated.cachedFingerReport,
                                                            cachedDewarpStatus = updated.cachedDewarpStatus,
                                                        )
                                                    }
                                                }
                                            } finally {
                                                if (!processedBmp.isRecycled && processedBmp !== updated.thumbnailBitmap) {
                                                    processedBmp.recycle()
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                val toolPanelReducedMotion = LocalReducedMotion.current
                                val toolPanelFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                                AnimatedContent(
                                    targetState = state.activeTool,
                                    transitionSpec = {
                                        MattarMotion.fadeContentTransform(toolPanelReducedMotion, toolPanelFadeSpec)
                                    },
                                    label = "scanToolPanel",
                                ) { tool ->
                                    when (tool) {
                                        ScanEditorTool.FILTERS -> {
                                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                ) {
                                                    Text(
                                                        stringResource(R.string.scanner_document_filter),
                                                        style = MaterialTheme.typography.labelLarge,
                                                        fontWeight = FontWeight.SemiBold,
                                                    )
                                                    if (state.pages.size > 1) {
                                                        TextButton(
                                                            onClick = {
                                                                val f = currentPage.filter
                                                                applySettingToAllPages(
                                                                    updateOverrides = { it.copy(filter = f) },
                                                                    transform = { it.copy(filter = f) },
                                                                )
                                                            },
                                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                        ) {
                                                            Text(
                                                                stringResource(R.string.scanner_apply_to_all),
                                                                style = MaterialTheme.typography.labelSmall,
                                                            )
                                                        }
                                                    }
                                                }
                                                Spacer(Modifier.height(6.dp))
                                                val filterRowState = rememberLazyListState()
                                                val filterCardBg = MaterialTheme.colorScheme.surfaceContainerLow
                                                LazyRow(
                                                    state = filterRowState,
                                                    contentPadding = PaddingValues(horizontal = 4.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("scan_filter_lazy_row")
                                                        .drawWithContent {
                                                            drawContent()
                                                            val fadeWidth = 24.dp.toPx().coerceAtMost(size.width * 0.2f)
                                                            if (filterRowState.canScrollBackward && fadeWidth > 0f) {
                                                                drawRect(
                                                                    brush = Brush.horizontalGradient(
                                                                        colors = listOf(filterCardBg, Color.Transparent),
                                                                        startX = 0f,
                                                                        endX = fadeWidth,
                                                                    ),
                                                                    topLeft = Offset.Zero,
                                                                    size = ComposeSize(fadeWidth, size.height),
                                                                )
                                                            }
                                                            if (filterRowState.canScrollForward && fadeWidth > 0f) {
                                                                drawRect(
                                                                    brush = Brush.horizontalGradient(
                                                                        colors = listOf(Color.Transparent, filterCardBg),
                                                                        startX = size.width - fadeWidth,
                                                                        endX = size.width,
                                                                    ),
                                                                    topLeft = Offset(size.width - fadeWidth, 0f),
                                                                    size = ComposeSize(fadeWidth, size.height),
                                                                )
                                                            }
                                                        },
                                                ) {
                                                    items(
                                                        items = ScanFilterPreset.entries,
                                                        key = { it.name },
                                                    ) { preset ->
                                                        MattarFilterChip(
                                                            selected = currentPage.filter == preset,
                                                            onClick = {
                                                                state.compareOriginal = false
                                                                updatePageById(currentPage.id) { it.copy(filter = preset) }
                                                            },
                                                            label = stringResource(preset.labelRes),
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        ScanEditorTool.CROP -> {
                                            ScanCropToolPanel(
                                                onAutoCrop = {
                                                    val targetPage = currentPage
                                                    val expectedQuad = targetPage.quad
                                                    val expectedRot = targetPage.rotationDeg
                                                    captureCoordinator.cancelPage(targetPage.id)
                                                    state.pendingUserOverrides.remove(targetPage.id)
                                                    val cachedRaw = rawForCropOrCompare?.takeIf { !it.isRecycled }
                                                    captureCoordinator.enqueue(pageId = targetPage.id, tag = "autocrop") {
                                                        val rawBmp = cachedRaw ?: withContext(Dispatchers.IO) {
                                                            pageCache.getRaw(targetPage)
                                                        }
                                                        val det = mlDetector.detectFromBitmap(rawBmp)
                                                        if (!isActive) return@enqueue
                                                        val q = resolveScanAutoCropQuad(rawBmp, det)
                                                        if (!isActive) return@enqueue
                                                        withContext(Dispatchers.Main) {
                                                            val idxNow = state.pages.indexOfFirst { it.id == targetPage.id }
                                                            if (idxNow >= 0 &&
                                                                state.pages[idxNow].quad == expectedQuad &&
                                                                state.pages[idxNow].rotationDeg == expectedRot
                                                            ) {
                                                                state.pages[idxNow] = state.pages[idxNow].copy(
                                                                    quad = q,
                                                                    autoCropConfidence = if (det.detected) det.confidence else 0f,
                                                                    isPendingProcessing = false,
                                                                )
                                                            }
                                                        }
                                                    }
                                                },
                                                onFullFrame = {
                                                    updatePageById(currentPage.id, cancelPendingIngestion = true) {
                                                        it.copy(quad = DocumentQuad.FULL_FRAME)
                                                    }
                                                },
                                                onSplitSpread = {
                                                    captureCoordinator.cancelPage(currentPage.id)
                                                    state.pendingUserOverrides.remove(currentPage.id)
                                                    val (leftQ, rightQ) = splitQuadAlongDisplaySpine(
                                                        rawQuad = currentPage.effectiveQuad(),
                                                        rotationDeg = currentPage.rotationDeg,
                                                        spineX = 0.5f,
                                                    )
                                                    val leftItem = currentPage.copy(
                                                        quad = leftQ,
                                                        flattenPage = true,
                                                        isPendingProcessing = true,
                                                        isPendingSplitRender = true,
                                                        pendingSpreadHint = null,
                                                    )
                                                    val rightItem = currentPage.copy(
                                                        id = java.util.UUID.randomUUID().toString(),
                                                        quad = rightQ,
                                                        flattenPage = true,
                                                        isPendingProcessing = true,
                                                        isPendingSplitRender = true,
                                                        pendingSpreadHint = null,
                                                    )
                                                    state.pages[currentIdx] = leftItem
                                                    state.pages.add(currentIdx + 1, rightItem)
                                                    val cachedRaw = rawForCropOrCompare?.takeIf { !it.isRecycled }
                                                    enqueueSplitHalfRender(leftItem, cachedRaw)
                                                    enqueueSplitHalfRender(rightItem, cachedRaw)
                                                },
                                                nudgeExpanded = showCropNudgePopover,
                                                onToggleNudge = { showCropNudgePopover = !showCropNudgePopover },
                                                compact = isCompactHeight,
                                            )
                                        }

                                        ScanEditorTool.CLEAN -> {
                                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                ) {
                                                    MattarSwitchRow(
                                                        title = stringResource(R.string.scanner_page_cleaning_title),
                                                        subtitle = stringResource(R.string.scanner_page_cleaning_subtitle),
                                                        checked = currentPage.cleanPage,
                                                        onCheckedChange = { enabled ->
                                                            state.compareOriginal = false
                                                            updatePageById(currentPage.id) { it.copy(cleanPage = enabled) }
                                                        },
                                                        modifier = Modifier.weight(1f),
                                                        titleStyle = MaterialTheme.typography.labelLarge,
                                                        titleFontWeight = FontWeight.SemiBold,
                                                        contentPadding = PaddingValues(vertical = 2.dp),
                                                    )
                                                    if (state.pages.size > 1) {
                                                        TextButton(
                                                            onClick = {
                                                                val c = currentPage.cleanPage
                                                                val s = currentPage.cleanStrength
                                                                applySettingToAllPages(
                                                                    updateOverrides = { it.copy(cleanPage = c, cleanStrength = s) },
                                                                    transform = { it.copy(cleanPage = c, cleanStrength = s) },
                                                                )
                                                            },
                                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                        ) {
                                                            Text(
                                                                stringResource(R.string.scanner_apply_to_all),
                                                                style = MaterialTheme.typography.labelSmall,
                                                            )
                                                        }
                                                    }
                                                }
                                                if (currentPage.cleanPage) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        Text(
                                                            stringResource(
                                                                R.string.scanner_strength_percent,
                                                                (currentPage.cleanStrength * 100).roundToInt(),
                                                            ),
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.widthIn(min = 86.dp),
                                                        )
                                                        Slider(
                                                            value = currentPage.cleanStrength,
                                                            onValueChange = { v ->
                                                                state.compareOriginal = false
                                                                updatePageById(currentPage.id) { it.copy(cleanStrength = v) }
                                                            },
                                                            valueRange = 0.15f..1f,
                                                            modifier = Modifier.weight(1f),
                                                            colors = SliderDefaults.colors(
                                                                thumbColor = MaterialTheme.colorScheme.primary,
                                                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                                            ),
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        ScanEditorTool.FLATTEN -> {
                                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                ) {
                                                    MattarSwitchRow(
                                                        title = stringResource(R.string.scanner_page_flattening_title),
                                                        subtitle = stringResource(
                                                            if (shouldShowAlreadyFlatSubtitle(currentPage.flattenPage, dewarpStatus)) {
                                                                R.string.scanner_page_already_flat_subtitle
                                                            } else {
                                                                R.string.scanner_page_flattening_subtitle
                                                            },
                                                        ),
                                                        checked = currentPage.flattenPage,
                                                        onCheckedChange = { enabled ->
                                                            state.compareOriginal = false
                                                            val nextStatus = if (enabled) DewarpStatus.PENDING else DewarpStatus.NOT_REQUESTED
                                                            dewarpStatus = nextStatus
                                                            updatePageById(currentPage.id) {
                                                                it.copy(
                                                                    flattenPage = enabled,
                                                                    cachedDewarpStatus = nextStatus,
                                                                )
                                                            }
                                                        },
                                                        modifier = Modifier.weight(1f),
                                                        titleStyle = MaterialTheme.typography.labelLarge,
                                                        titleFontWeight = FontWeight.SemiBold,
                                                        contentPadding = PaddingValues(vertical = 2.dp),
                                                    )
                                                    if (state.pages.size > 1) {
                                                        TextButton(
                                                            onClick = {
                                                                val f = currentPage.flattenPage
                                                                val s = currentPage.flattenStrength
                                                                applySettingToAllPages(
                                                                    updateOverrides = { it.copy(flattenPage = f, flattenStrength = s) },
                                                                    transform = { it.copy(flattenPage = f, flattenStrength = s) },
                                                                )
                                                            },
                                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                        ) {
                                                            Text(
                                                                stringResource(R.string.scanner_apply_to_all),
                                                                style = MaterialTheme.typography.labelSmall,
                                                            )
                                                        }
                                                    }
                                                }
                                                if (currentPage.flattenPage) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        Text(
                                                            stringResource(
                                                                R.string.scanner_strength_percent,
                                                                (currentPage.flattenStrength * 100).roundToInt(),
                                                            ),
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.widthIn(min = 86.dp),
                                                        )
                                                        Slider(
                                                            value = currentPage.flattenStrength,
                                                            onValueChange = { v ->
                                                                state.compareOriginal = false
                                                                updatePageById(currentPage.id) { it.copy(flattenStrength = v) }
                                                            },
                                                            valueRange = 0.15f..1f,
                                                            modifier = Modifier.weight(1f),
                                                            colors = SliderDefaults.colors(
                                                                thumbColor = MaterialTheme.colorScheme.primary,
                                                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                                            ),
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        ScanEditorTool.FINGERS -> {
                                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                ) {
                                                    MattarSwitchRow(
                                                        title = stringResource(R.string.scanner_remove_edge_fingers_title),
                                                        subtitle = when {
                                                            !currentPage.removeFingers -> stringResource(R.string.scanner_disabled_for_page_subtitle)
                                                            fingerReport.fingersDetected -> stringResource(R.string.scanner_edge_fingers_removed_subtitle)
                                                            else -> null
                                                        },
                                                        subtitleColor = if (currentPage.removeFingers && fingerReport.fingersDetected) {
                                                            LocalMattarExtendedColors.current.success
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurfaceVariant
                                                        },
                                                        checked = currentPage.removeFingers,
                                                        onCheckedChange = { enabled ->
                                                            state.compareOriginal = false
                                                            updatePageById(currentPage.id) { it.copy(removeFingers = enabled) }
                                                        },
                                                        modifier = Modifier.weight(1f),
                                                        titleStyle = MaterialTheme.typography.labelLarge,
                                                        titleFontWeight = FontWeight.SemiBold,
                                                        contentPadding = PaddingValues(vertical = 2.dp),
                                                    )
                                                    if (state.pages.size > 1) {
                                                        TextButton(
                                                            onClick = {
                                                                val r = currentPage.removeFingers
                                                                applySettingToAllPages(
                                                                    updateOverrides = { it.copy(removeFingers = r) },
                                                                    transform = { it.copy(removeFingers = r) },
                                                                )
                                                            },
                                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                        ) {
                                                            Text(
                                                                stringResource(R.string.scanner_apply_to_all),
                                                                style = MaterialTheme.typography.labelSmall,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // SIDE TOOL NAVIGATION RAIL IN COMPACT LANDSCAPE
                        if (isCompactLandscape) {
                            StudioToolRail(
                                currentPage = currentPage,
                                activeTool = state.activeTool,
                                isVertical = true,
                                isCompactHeight = isCompactHeight,
                                onSelectTool = { tool ->
                                    if (tool == ScanEditorTool.CROP) {
                                        state.compareOriginal = false
                                    }
                                    state.activeTool = tool
                                },
                            )
                        }
                    }

                    // BOTTOM TOOL NAVIGATION RAIL (portrait / non-compact)
                    if (!isCompactLandscape) {
                        Spacer(Modifier.height(sectionSpacerDp))
                        StudioToolRail(
                            currentPage = currentPage,
                            activeTool = state.activeTool,
                            isVertical = false,
                            isCompactHeight = isCompactHeight,
                            onSelectTool = { tool ->
                                if (tool == ScanEditorTool.CROP) {
                                    state.compareOriginal = false
                                }
                                state.activeTool = tool
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioToolRail(
    currentPage: ScannedPageItem,
    activeTool: ScanEditorTool,
    isVertical: Boolean,
    isCompactHeight: Boolean,
    onSelectTool: (ScanEditorTool) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasCustomCrop = currentPage.quad != null &&
        currentPage.quad != DocumentQuad.FULL_FRAME &&
        currentPage.quad != DocumentQuad.DEFAULT_INSET
    val tools = listOf(
        Triple(ScanEditorTool.FILTERS, MaterialSymbols.PhotoFilter, currentPage.filter != ScanFilterPreset.ORIGINAL),
        Triple(ScanEditorTool.CROP, MaterialSymbols.Crop, hasCustomCrop),
        Triple(ScanEditorTool.CLEAN, MaterialSymbols.CleaningServices, currentPage.cleanPage),
        Triple(ScanEditorTool.FLATTEN, MaterialSymbols.Straighten, currentPage.flattenPage),
        Triple(ScanEditorTool.FINGERS, MaterialSymbols.PanToolAlt, currentPage.removeFingers),
    )

    if (isVertical) {
        Column(
            modifier = modifier
                .width(72.dp)
                .fillMaxHeight()
                .padding(end = 12.dp, bottom = 4.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tools.forEach { (tool, icon, badgeActive) ->
                ScanToolButton(
                    label = tool.label,
                    icon = icon,
                    selected = activeTool == tool,
                    badgeActive = badgeActive,
                    onClick = { onSelectTool(tool) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    } else {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(
                    horizontal = 14.dp,
                    vertical = if (isCompactHeight) 2.dp else 6.dp,
                ),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tools.forEach { (tool, icon, badgeActive) ->
                ScanToolButton(
                    label = tool.label,
                    icon = icon,
                    selected = activeTool == tool,
                    badgeActive = badgeActive,
                    onClick = { onSelectTool(tool) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun FilmstripActionDock(
    hasPages: Boolean,
    onAddPage: () -> Unit,
    onRetakePage: (() -> Unit)?,
    onDeletePage: () -> Unit,
    isVertical: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.testTag("scan_filmstrip_action_dock"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        val dockActions: @Composable () -> Unit = {
            val scanAnotherPageCd = stringResource(R.string.scanner_scan_another_page_cd)
            Surface(
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = scanAnotherPageCd
                    }
                    .clickable(role = Role.Button, onClick = onAddPage),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Column(
                    modifier = Modifier.padding(
                        horizontal = 6.dp,
                        vertical = if (isVertical) 4.dp else 6.dp,
                    ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        MaterialSymbols.AddAPhoto,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        stringResource(R.string.scanner_add),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (hasPages && onRetakePage != null) {
                val retakePageCd = stringResource(R.string.scanner_retake_page_cd)
                Surface(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(MaterialTheme.shapes.small)
                        .testTag("scan_retake_page_button")
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = retakePageCd
                        }
                        .clickable(role = Role.Button, onClick = onRetakePage),
                    shape = MaterialTheme.shapes.small,
                    color = Color.Transparent,
                ) {
                    Column(
                        modifier = Modifier.padding(
                            horizontal = 6.dp,
                            vertical = if (isVertical) 4.dp else 6.dp,
                        ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            MaterialSymbols.Refresh,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            stringResource(R.string.scanner_retake),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (hasPages) {
                val deletePageCd = stringResource(R.string.scanner_delete_page_cd)
                Surface(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(MaterialTheme.shapes.small)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = deletePageCd
                        }
                        .clickable(role = Role.Button, onClick = onDeletePage),
                    shape = MaterialTheme.shapes.small,
                    color = Color.Transparent,
                ) {
                    Column(
                        modifier = Modifier.padding(
                            horizontal = 6.dp,
                            vertical = if (isVertical) 4.dp else 6.dp,
                        ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            MaterialSymbols.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            stringResource(R.string.action_delete),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (isVertical) {
            Column(
                modifier = Modifier.padding(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                dockActions()
            }
        } else {
            Row(
                modifier = Modifier.padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                dockActions()
            }
        }
    }
}
