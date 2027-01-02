package com.mattar.app.features.create

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mattar.app.BuildConfig
import com.mattar.app.R
import com.mattar.app.data.ScanExportFormat
import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.ScanExportProgress
import com.mattar.app.data.ScanExportStage
import com.mattar.app.data.ScanPdfPageSize
import com.mattar.app.data.ScanPdfQuality
import com.mattar.app.data.ScannedPagePayload
import com.mattar.app.data.ScannedPageSource
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarActionSheetScaffold
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarDestructiveDialogButton
import com.mattar.app.designsystem.components.MattarFilterChip
import com.mattar.app.designsystem.components.MattarOutlinedTextField
import com.mattar.app.designsystem.components.MattarProgressBar
import com.mattar.app.designsystem.components.MattarSheetActionRow
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.designsystem.components.MattarSwitchRow
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.dragReorderContainer
import com.mattar.app.designsystem.components.dragReorderItem
import com.mattar.app.designsystem.components.predictiveBackTransform
import com.mattar.app.designsystem.components.rememberLazyListDragReorderState
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.features.PlainLanguageErrorMapper
import com.mattar.app.features.create.scanner.AutoScanTracker
import com.mattar.app.features.create.scanner.CameraAfFocusMonitor
import com.mattar.app.features.create.scanner.CameraBindingCoordinator
import com.mattar.app.features.create.scanner.CameraScannerReviewScreen
import com.mattar.app.features.create.scanner.CameraScannerViewfinderScreen
import com.mattar.app.features.create.scanner.CropHandle
import com.mattar.app.features.create.scanner.DocumentImageProcessor
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.FilmstripActionDock
import com.mattar.app.features.create.scanner.GyroStabilityMonitor
import com.mattar.app.features.create.scanner.IdCardCaptureState
import com.mattar.app.features.create.scanner.LitertDocumentDetector
import com.mattar.app.features.create.scanner.LitertUvdocDewarper
import com.mattar.app.features.create.scanner.LiveDetectionSnapshot
import com.mattar.app.features.create.scanner.NativeScannerBridge
import com.mattar.app.features.create.scanner.PageDetectionResult
import com.mattar.app.features.create.scanner.ScanCaptureMode
import com.mattar.app.features.create.scanner.ScanDraftRepository
import com.mattar.app.features.create.scanner.ScanDraftSummary
import com.mattar.app.features.create.scanner.ScannerCaptureCoordinator
import com.mattar.app.features.create.scanner.ScannerCoordinateMapper
import com.mattar.app.features.create.scanner.rememberCameraScannerState
import com.mattar.app.features.create.scanner.resolveCaptureQuads
import com.mattar.app.features.create.scanner.shouldAutoFlattenPage
import com.mattar.app.model.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@Composable
fun CameraScannerSheet(
    onDismiss: () -> Unit,
    onDecodeUri: (android.net.Uri) -> Bitmap?,
    onSaveScannedPdf: (source: ScannedPageSource, title: String, onFinished: (Boolean) -> Unit) -> Unit,
    onSaveScannedPdfWithOptions: (
        (source: ScannedPageSource, title: String, options: ScanExportOptions, onFinished: (Boolean) -> Unit) -> Unit
    )? = null,
    onSaveScannedPdfWithProgress: (
        (
            source: ScannedPageSource,
            title: String,
            options: ScanExportOptions,
            onProgress: (ScanExportProgress) -> Unit,
            onFinished: (Boolean) -> Unit,
        ) -> Unit
    )? = null,
    onSaveScannedPdfWithProgressAndError: (
        (
            source: ScannedPageSource,
            title: String,
            options: ScanExportOptions,
            onProgress: (ScanExportProgress) -> Unit,
            onFinished: (Boolean, String?) -> Unit,
        ) -> Unit
    )? = null,
    onStageGalleryUri: ((android.net.Uri, File) -> Bitmap?)? = null,
    onCancelScannedPdfExport: (() -> Unit)? = null,
    initialExportOptions: ScanExportOptions = ScanExportOptions(),
    onSaveExportDefaults: ((ScanExportOptions) -> Unit)? = null,
    initialDraftToResume: ScanDraftSummary? = null,
    recoverableDraftOnEntry: ScanDraftSummary? = null,
    onDraftChanged: (() -> Unit)? = null,
    onDraftDeletedOrCompleted: ((String) -> Unit)? = null,
    onDiscardExternalDraft: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val scannerState = rememberCameraScannerState(
        initialExportOptions = initialExportOptions,
        initialDraftSessionId = initialDraftToResume?.sessionId,
    )
    var draftToRehydrate by remember { mutableStateOf(initialDraftToResume) }
    LaunchedEffect(recoverableDraftOnEntry, initialDraftToResume) {
        if (
            initialDraftToResume == null &&
            draftToRehydrate == null &&
            recoverableDraftOnEntry != null &&
            scannerState.pages.isEmpty() &&
            scannerState.pendingDraftPromptOnEntry == null
        ) {
            scannerState.pendingDraftPromptOnEntry = recoverableDraftOnEntry
        }
    }
    // Live edge-detection (LiteRT DocAligner + fallback), sensor stability, autofocus & autoscan state
    val mlDetector = remember(context) { LitertDocumentDetector(context) }
    val sessionResources = remember(context, mlDetector, scannerState.draftSessionId) {
        ScannerSessionResources(
            mlDetector = mlDetector,
            uvdocDewarper = LitertUvdocDewarper(context),
            pageCache = ScannerPageCache(
                cacheDir = context.cacheDir,
                rawDirOverride = ScanDraftRepository.sessionDir(context.filesDir, scannerState.draftSessionId),
            ),
        )
    }
    val pageCache = sessionResources.pageCache
    val autoScanTracker = remember { AutoScanTracker() }
    val afMonitor = remember { CameraAfFocusMonitor() }
    val gyroMonitor = remember(context) { GyroStabilityMonitor(context) }
    val latestLiveSnapshot = remember { AtomicReference(LiveDetectionSnapshot.EMPTY) }
    val lastAnalysisMs = remember { AtomicLong(0L) }
    val latestPreviewSize by rememberUpdatedState(scannerState.previewSize)
    DisposableEffect(gyroMonitor, sessionResources) {
        gyroMonitor.start()
        onDispose {
            gyroMonitor.stop()
            sessionResources.onUiDisposed()
        }
    }
    val latestAutoScanEnabled by rememberUpdatedState(scannerState.autoScanEnabled)
    val latestIsCapturing by rememberUpdatedState(scannerState.isCapturing)
    val latestReviewMode by rememberUpdatedState(scannerState.reviewMode)

    LaunchedEffect(scannerState.flyCardAnimKey) {
        if (scannerState.flyCardAnimKey > 0) {
            delay(1100L)
            scannerState.showCaptureCheckmark = false
        }
    }

    LaunchedEffect(scannerState.focusTapToken) {
        if (scannerState.focusTapToken > 0) {
            delay(900L)
            scannerState.focusTapPoint = null
        }
    }

    LaunchedEffect(scannerState.isViewfinderActive) {
        if (!scannerState.isViewfinderActive) {
            scannerState.previewViewRef = null
            latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
        }
    }

    LaunchedEffect(scannerState.reviewMode) {
        latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
    }

    LaunchedEffect(scannerState.boundCamera, scannerState.torchEnabled, scannerState.isViewfinderActive) {
        val cam = scannerState.boundCamera ?: return@LaunchedEffect
        val targetTorch = scannerState.torchEnabled && scannerState.isViewfinderActive
        runCatching { cam.cameraControl.enableTorch(targetTorch) }
    }

    DisposableEffect(scannerState.boundCamera) {
        val cam = scannerState.boundCamera
        if (cam == null) {
            scannerState.viewfinderZoomRatio = 1f
            scannerState.viewfinderMinZoomRatio = 1f
            scannerState.viewfinderMaxZoomRatio = 1f
            onDispose {}
        } else {
            val zoomLiveData = cam.cameraInfo.zoomState
            val initialZoom = zoomLiveData.value
            if (initialZoom != null) {
                scannerState.viewfinderZoomRatio = initialZoom.zoomRatio
                scannerState.viewfinderMinZoomRatio = initialZoom.minZoomRatio
                scannerState.viewfinderMaxZoomRatio = initialZoom.maxZoomRatio
            }
            val observer = androidx.lifecycle.Observer<androidx.camera.core.ZoomState> { zs ->
                if (!scannerState.isPinchZooming) {
                    scannerState.viewfinderZoomRatio = zs.zoomRatio
                }
                scannerState.viewfinderMinZoomRatio = zs.minZoomRatio
                scannerState.viewfinderMaxZoomRatio = zs.maxZoomRatio
            }
            zoomLiveData.observeForever(observer)
            onDispose {
                zoomLiveData.removeObserver(observer)
            }
        }
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val captureExecutor = remember { Executors.newSingleThreadExecutor() }
    val captureCoordinator = remember(scope) {
        ScannerCaptureCoordinator(scope = scope, maxConcurrentProcessing = 1)
    }
    val isAnalyzing = remember { AtomicBoolean(false) }

    // Shared 4:3 aspect-ratio strategy so Preview and ImageCapture share
    // an identical un-zoomed 1:1 field of view.
    val shared43ResolutionSelector = remember {
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()
    }

    // Bounded 4:3 resolution strategy for live ImageAnalysis only (~640x480) so live edge
    // detection never decodes multi-megapixel YUV frames while ImageCapture/Preview stay crisp.
    val analysisResolutionSelector = remember {
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(640, 480),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                ),
            )
            .build()
    }

    val imageCapture = remember(shared43ResolutionSelector) {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(shared43ResolutionSelector)
            .build()
    }

    val imageAnalysis = remember(analysisResolutionSelector) {
        ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(analysisResolutionSelector)
            .build()
    }

    fun processAndCachePage(
        rawBitmap: Bitmap? = null,
        item: ScannedPageItem,
        maxLongEdge: Int = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
        keepInMemCache: Boolean = true,
        cacheStageResults: Boolean = true,
    ): Pair<ScannedPageItem, Bitmap> {
        val effectiveQuad = item.effectiveQuad()
        val gridKey = "${item.id}_${effectiveQuad}_${item.rotationDeg}"
        val cachedGrid = if (item.flattenPage && item.flattenStrength > 0.02f) {
            sessionResources.getCachedUvdocGrid(gridKey)
        } else {
            null
        }
        return processPageWithStageCache(
            pageCache = pageCache,
            item = item,
            rawBitmapProvider = { rawBitmap ?: pageCache.getRaw(item, maxLongEdge = maxLongEdge, insertIntoMemCache = keepInMemCache) },
            maxLongEdge = maxLongEdge,
            keepInMemCache = keepInMemCache,
            cacheStageResults = cacheStageResults,
            cachedNeuralGrid = cachedGrid,
            neuralGridProvider = if (cachedGrid != null) {
                null
            } else {
                { preview ->
                    sessionResources.predictAndCacheUvdocGrid(gridKey, preview)
                }
            },
            rawBitmapWithOwnershipProvider = {
                rawBitmap?.let { it to false }
                    ?: pageCache.getRawWithOwnership(
                        item = item,
                        maxLongEdge = maxLongEdge,
                        insertIntoMemCache = keepInMemCache,
                    )
            },
        )
    }

    fun updatePageById(
        pageId: String,
        cancelPendingIngestion: Boolean = false,
        transform: (ScannedPageItem) -> ScannedPageItem,
    ) {
        val idxNow = scannerState.pages.indexOfFirst { it.id == pageId }
        if (idxNow < 0) {
            if (cancelPendingIngestion) {
                captureCoordinator.cancelPage(pageId)
                scannerState.pendingUserOverrides.remove(pageId)
            }
            return
        }
        val before = scannerState.pages[idxNow]
        val after = transform(before)
        if (cancelPendingIngestion) {
            captureCoordinator.cancelPage(pageId)
            scannerState.pendingUserOverrides.remove(pageId)
            scannerState.pages[idxNow] = after.copy(
                isPendingProcessing = false,
                isPendingSplitRender = false,
            )
        } else {
            if (before.isPendingProcessing) {
                val existing = scannerState.pendingUserOverrides[pageId] ?: PendingCaptureUserOverrides()
                scannerState.pendingUserOverrides[pageId] = existing.recordDiff(before, after)
            }
            scannerState.pages[idxNow] = after.copy(
                isPendingProcessing = before.isPendingProcessing,
                isPendingSplitRender = before.isPendingSplitRender,
            )
        }
    }

    fun enqueueSplitHalfRender(
        splitItem: ScannedPageItem,
        preLoadedRawBitmap: Bitmap? = null,
    ) {
        val targetId = splitItem.id
        val expectedSig = splitItem.processingSignature()
        captureCoordinator.enqueue(pageId = targetId, tag = "split") {
            val rawBmp = preLoadedRawBitmap?.takeIf { !it.isRecycled } ?: withContext(Dispatchers.IO) {
                pageCache.getRaw(splitItem, maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE)
            }
            if (!isActive) return@enqueue
            val renderInput = splitItem.copy(
                isPendingProcessing = false,
                isPendingSplitRender = false,
            )
            val (updated, _) = processAndCachePage(
                rawBitmap = rawBmp,
                item = renderInput,
                maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
            )
            if (!isActive) return@enqueue
            withContext(Dispatchers.Main) {
                if (!isActive) return@withContext
                val overrides = scannerState.pendingUserOverrides.remove(targetId)
                val idxNow = scannerState.pages.indexOfFirst { it.id == targetId }
                if (idxNow < 0 || !scannerState.pages[idxNow].isPendingProcessing) return@withContext
                val finalItem = if (overrides != null && overrides.hasAny()) {
                    overrides.applyTo(updated).copy(
                        isPendingProcessing = false,
                        isPendingSplitRender = false,
                    )
                } else if (scannerState.pages[idxNow].processingSignature() == expectedSig) {
                    updated.copy(
                        isPendingProcessing = false,
                        isPendingSplitRender = false,
                    )
                } else {
                    return@withContext
                }
                scannerState.pages[idxNow] = finalItem
            }
        }
    }

    // The initial capture and Undo must use the same detection, split and override logic.
    fun processPendingCapture(
        pendingItem: ScannedPageItem,
        preDecodedFullBitmap: Bitmap? = null,
        recyclePreDecodedFull: Boolean = false,
    ) {
        val pendingId = pendingItem.id
        val rawKey = requireNotNull(pendingItem.rawCacheKey)
        val liveSpreadHint = pendingItem.pendingSpreadHint
        captureCoordinator.enqueue(pendingId) {
            var studioRaw: Bitmap? = null
            try {
                // Decode disk-backed captures directly at 1600px preview resolution (4x fewer
                // pixels than 2800px) and cache under the preview key so Studio reuses it cleanly.
                // PDF export continues to decode raw_*.jpg from disk at 2800px via decodeRawForExport.
                val preview = if (preDecodedFullBitmap != null && !preDecodedFullBitmap.isRecycled) {
                    pageCache.cacheRawPreview(
                        rawKey = rawKey,
                        sourceBitmap = preDecodedFullBitmap,
                        maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                    )
                } else {
                    withContext(Dispatchers.IO) {
                        pageCache.getRaw(
                            item = pendingItem,
                            maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                        )
                    }
                }
                studioRaw = preview
                if (!isActive) return@enqueue

                val detection = mlDetector.detectFromBitmap(preview)
                if (!isActive) return@enqueue

                var preparedLuma: NativeScannerBridge.PreparedBitmapLuma? = null
                val activeCaptureMode = scannerState.captureMode
                val quadsToSave = resolveCaptureQuads(
                    detection = detection,
                    liveSpreadHint = liveSpreadHint,
                    captureMode = activeCaptureMode,
                ) { hint ->
                    refineQuadHighResWithLumaCache(
                        bitmap = preview,
                        quad = hint,
                        preparedLuma = preparedLuma,
                        onLumaPrepared = { preparedLuma = it },
                    )
                }

                val autoFlatten = shouldAutoFlattenPage(detection, liveSpreadHint, activeCaptureMode)
                val newItems = quadsToSave.mapIndexed { quadIdx, q ->
                    if (!isActive) return@enqueue
                    val autoFilter = DocumentImageProcessor.recommendFilterPreset(preview, q)
                    val baseItem = ScannedPageItem(
                        id = if (quadIdx == 0) pendingId else java.util.UUID.randomUUID().toString(),
                        rawBitmap = preview,
                        quad = q,
                        filter = autoFilter,
                        cleanPage = true,
                        cleanStrength = 0.74f,
                        flattenPage = autoFlatten,
                        flattenStrength = if (autoFlatten) 0.78f else 0.65f,
                        removeFingers = true,
                        autoCropConfidence = if (detection.detected) detection.confidence else 0f,
                        rawCacheKey = rawKey,
                        isPendingProcessing = false,
                    )
                    processAndCachePage(preview, baseItem, maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE).first
                }

                if (!isActive) return@enqueue
                withContext(Dispatchers.Main) {
                    if (!isActive) return@withContext
                    val overrides = scannerState.pendingUserOverrides.remove(pendingId)
                    val idxNow = scannerState.pages.indexOfFirst { it.id == pendingId }
                    // If user deleted or explicitly overrode crop while ingestion ran, discard stale results cleanly.
                    if (idxNow < 0 || !scannerState.pages[idxNow].isPendingProcessing) return@withContext
                    val mergedItems = mergePendingCaptureResults(newItems, overrides)
                    scannerState.pages[idxNow] = mergedItems[0]
                    if (mergedItems.size > 1) {
                        val extras = mergedItems.drop(1)
                        scannerState.pages.addAll(idxNow + 1, extras)
                        if (scannerState.selectedPageIndex > idxNow) {
                            scannerState.selectedPageIndex += extras.size
                        }
                    }
                }
            } finally {
                val bmp = preDecodedFullBitmap
                if (recyclePreDecodedFull && bmp != null && bmp !== studioRaw && !bmp.isRecycled) {
                    bmp.recycle()
                }
            }
        }
    }

    /**
     * Inserts a pending [ScannedPageItem] with a fast decoded thumbnail into [scannerState.pages] immediately,
     * triggers the fly-card animation or Studio view right away, and schedules heavy ML detection,
     * Rust processing, and `pageCache.saveProcessed` asynchronously under bounded concurrency.
     *
     * Must be invoked on `Dispatchers.Main`.
     */
    fun enqueuePendingCapture(
        rawKey: String,
        previewThumb: Bitmap,
        jumpToReview: Boolean,
        liveSpreadHint: Pair<DocumentQuad, DocumentQuad>? = null,
        preDecodedFullBitmap: Bitmap? = null,
        recyclePreDecodedFull: Boolean = false,
        selectInsertedPage: Boolean = true,
        showFlyAnimation: Boolean = !jumpToReview,
        flyCardBitmapsOverride: List<Bitmap>? = null,
    ) {
        val pendingId = java.util.UUID.randomUUID().toString()
        val resolvedFlyBitmaps = flyCardBitmapsOverride?.takeIf { it.isNotEmpty() }
            ?: if (liveSpreadHint != null) {
                listOf(previewThumb, previewThumb)
            } else {
                listOf(previewThumb)
            }
        val initialThumb = if (liveSpreadHint == null && flyCardBitmapsOverride?.size == 1) {
            flyCardBitmapsOverride.first()
        } else {
            previewThumb
        }
        val pendingItem = ScannedPageItem(
            id = pendingId,
            rawBitmap = previewThumb,
            thumbnailBitmap = initialThumb,
            rawCacheKey = rawKey,
            isPendingProcessing = true,
            pendingSpreadHint = liveSpreadHint,
        )
        val activeRetakeId = scannerState.retakeTargetPageId
        val retakeIndex = if (activeRetakeId != null) {
            scannerState.pages.indexOfFirst { it.id == activeRetakeId }
        } else {
            -1
        }
        if (retakeIndex >= 0) {
            val replaced = scannerState.pages[retakeIndex]
            captureCoordinator.cancelPage(replaced.id)
            scannerState.pendingUserOverrides.remove(replaced.id)
            sessionResources.evictUvdocGridsForPage(replaced.id)
            scannerState.pages[retakeIndex] = pendingItem
            autoScanTracker.releaseFingerprintIfUnreferenced(
                removedRawCacheKey = replaced.rawCacheKey,
                remainingRawCacheKeys = scannerState.pages.map { it.rawCacheKey },
            )
            scannerState.selectedPageIndex = retakeIndex
            scannerState.retakeTargetPageId = null
            scannerState.reviewMode = true
        } else {
            scannerState.retakeTargetPageId = null
            scannerState.pages.add(pendingItem)
            if (selectInsertedPage) {
                scannerState.selectedPageIndex = scannerState.pages.lastIndex
            }
            if (jumpToReview) {
                scannerState.reviewMode = true
            } else if (showFlyAnimation) {
                scannerState.showCaptureCheckmark = true
                scannerState.flyCardBitmaps = resolvedFlyBitmaps
                scannerState.flyCardAnimKey += 1
            }
        }

        processPendingCapture(pendingItem, preDecodedFullBitmap, recyclePreDecodedFull)
    }

    fun ingestIdCardSideBitmap(
        rawBitmap: Bitmap,
        jumpToReview: Boolean,
        livePrimaryQuadHint: DocumentQuad? = null,
        recycleInput: Boolean = false,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val detection = mlDetector.detectFromBitmap(rawBitmap)
                val cropQuad = when {
                    detection.detected -> detection.quad
                    livePrimaryQuadHint != null -> livePrimaryQuadHint
                    else -> DocumentQuad.FULL_FRAME
                }
                val processedSide = DocumentImageProcessor.processPage(
                    rawBitmap = rawBitmap,
                    quad = cropQuad,
                    rotationDeg = 0,
                    filter = ScanFilterPreset.ENHANCED_COLOR,
                    cleanPage = true,
                    cleanStrength = 0.62f,
                    flattenPage = false,
                    flattenStrength = 0f,
                    removeFingers = false,
                    maxOutputLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                ).bitmap

                val pendingFront = scannerState.idCardState.frontBitmap?.takeIf { !it.isRecycled }
                if (!scannerState.idCardState.isCapturingBack || pendingFront == null) {
                    val frontThumb = createScaledThumbnail(processedSide, 160)
                    withContext(NonCancellable + Dispatchers.Main) {
                        scannerState.clearPendingIdCardFront(recycleBitmaps = true)
                        scannerState.idCardState = scannerState.idCardState.withFrontCaptured(
                            front = processedSide,
                            thumbnail = frontThumb,
                        )
                        scannerState.showCaptureCheckmark = true
                        autoScanTracker.clearDuplicateGuard()
                        autoScanTracker.reset()
                        latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
                    }
                } else {
                    val composite = DocumentImageProcessor.compositeIdCardSides(
                        front = pendingFront,
                        back = processedSide,
                        maxOutputLongEdge = DocumentImageProcessor.MAX_OUTPUT_LONG_EDGE,
                    )
                    if (!processedSide.isRecycled && processedSide !== composite) {
                        processedSide.recycle()
                    }
                    val rawKey = java.util.UUID.randomUUID().toString()
                    val savedRaw = pageCache.saveRaw(rawKey, composite, keepInMemCache = false)
                    if (!savedRaw) {
                        pageCache.cacheRawInMemory(rawKey, composite)
                    }
                    val previewBmp = pageCache.cacheRawPreview(
                        rawKey = rawKey,
                        sourceBitmap = composite,
                        maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                    )
                    val compositeThumb = createScaledThumbnail(previewBmp, 480)
                    val pageId = java.util.UUID.randomUUID().toString()
                    val finalItem = ScannedPageItem(
                        id = pageId,
                        rawBitmap = previewBmp,
                        thumbnailBitmap = compositeThumb,
                        quad = DocumentQuad.FULL_FRAME,
                        filter = ScanFilterPreset.ORIGINAL,
                        cleanPage = false,
                        cleanStrength = 0f,
                        flattenPage = false,
                        flattenStrength = 0f,
                        removeFingers = false,
                        autoCropConfidence = 1f,
                        rawCacheKey = rawKey,
                        isPendingProcessing = false,
                    )
                    val (cachedItem, _) = processAndCachePage(
                        rawBitmap = previewBmp,
                        item = finalItem,
                        maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                    )
                    if (savedRaw && composite !== previewBmp && !composite.isRecycled) {
                        composite.recycle()
                    }
                    withContext(NonCancellable + Dispatchers.Main) {
                        scannerState.clearPendingIdCardFront(recycleBitmaps = true)
                        scannerState.idCardState = IdCardCaptureState()
                        val activeRetakeId = scannerState.retakeTargetPageId
                        val retakeIndex = if (activeRetakeId != null) {
                            scannerState.pages.indexOfFirst { it.id == activeRetakeId }
                        } else {
                            -1
                        }
                        if (retakeIndex >= 0) {
                            val replaced = scannerState.pages[retakeIndex]
                            captureCoordinator.cancelPage(replaced.id)
                            scannerState.pendingUserOverrides.remove(replaced.id)
                            sessionResources.evictUvdocGridsForPage(replaced.id)
                            scannerState.pages[retakeIndex] = cachedItem
                            scannerState.selectedPageIndex = retakeIndex
                            scannerState.retakeTargetPageId = null
                            scannerState.reviewMode = true
                        } else {
                            scannerState.retakeTargetPageId = null
                            scannerState.pages.add(cachedItem)
                            scannerState.selectedPageIndex = scannerState.pages.lastIndex
                            if (jumpToReview) {
                                scannerState.reviewMode = true
                            } else {
                                scannerState.showCaptureCheckmark = true
                                scannerState.flyCardBitmaps = listOf(compositeThumb)
                                scannerState.flyCardAnimKey += 1
                            }
                        }
                        autoScanTracker.clearDuplicateGuard()
                        autoScanTracker.reset()
                        latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
                    }
                }
            } finally {
                if (recycleInput && !rawBitmap.isRecycled) {
                    rawBitmap.recycle()
                }
            }
        }
    }

    fun ingestCapturedBitmap(
        rawBitmap: Bitmap,
        jumpToReview: Boolean,
        liveSpreadHint: Pair<DocumentQuad, DocumentQuad>? = null,
        preSavedRawKey: String? = null,
        livePrimaryQuadHint: DocumentQuad? = null,
    ) {
        if (scannerState.captureMode == ScanCaptureMode.ID_CARD && preSavedRawKey == null) {
            ingestIdCardSideBitmap(
                rawBitmap = rawBitmap,
                jumpToReview = jumpToReview,
                livePrimaryQuadHint = livePrimaryQuadHint,
                recycleInput = true,
            )
            return
        }
        scope.launch(Dispatchers.IO) {
            val rawKey = preSavedRawKey ?: java.util.UUID.randomUUID().toString()
            val savedRaw = if (preSavedRawKey == null) {
                pageCache.saveRaw(rawKey, rawBitmap, keepInMemCache = false)
            } else {
                true
            }
            if (!savedRaw) {
                pageCache.cacheRawInMemory(rawKey, rawBitmap)
            }
            val fastThumb = createScaledThumbnail(rawBitmap, 480)
            val warpedFlyCards = if (!jumpToReview && (liveSpreadHint != null || livePrimaryQuadHint != null)) {
                runCatching {
                    buildWarpedFlyCardBitmaps(
                        src = rawBitmap,
                        primaryQuad = livePrimaryQuadHint,
                        spreadQuads = liveSpreadHint,
                    )
                }.getOrNull()
            } else {
                null
            }
            withContext(Dispatchers.Main) {
                enqueuePendingCapture(
                    rawKey = rawKey,
                    previewThumb = fastThumb,
                    jumpToReview = jumpToReview,
                    liveSpreadHint = liveSpreadHint,
                    preDecodedFullBitmap = rawBitmap,
                    recyclePreDecodedFull = savedRaw,
                    flyCardBitmapsOverride = warpedFlyCards,
                )
            }
        }
    }

    fun triggerCapture(captureToken: Long? = null) {
        if (scannerState.isCapturing || scannerState.isSavingPdf || scannerState.reviewMode || !scannerState.hasCameraPermission || scannerState.cameraError != null) {
            if (captureToken != null) {
                autoScanTracker.cancelInFlightCapture(captureToken)
            }
            return
        }
        scannerState.captureError = null
        val captureReadMs = System.currentTimeMillis()
        val liveSnapshot = latestLiveSnapshot.getAndSet(LiveDetectionSnapshot.EMPTY)
        val activeCaptureMode = scannerState.captureMode
        val livePrimaryQuadAtCapture = liveSnapshot.freshPrimaryQuadAt(captureReadMs)
        val liveSpreadAtCapture = if (activeCaptureMode == ScanCaptureMode.ID_CARD) {
            null
        } else {
            liveSnapshot.freshSpreadQuadsAt(captureReadMs)
        }
        val fingerprintAtCapture = liveSnapshot.freshFingerprintCopyAt(captureReadMs)
        val activeCaptureToken = captureToken ?: autoScanTracker.beginInFlightCapture()
        val jumpToReview = !scannerState.batchMode
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        scannerState.captureFlashAlpha = 0.32f
        scope.launch {
            delay(110)
            scannerState.captureFlashAlpha = 0f
        }

        scannerState.isCapturing = true
        imageCapture.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    var jpegBytes: ByteArray? = null
                    var rotationDegrees = 0
                    var cropRect: Rect? = null
                    var srcWidth = 0
                    var srcHeight = 0
                    try {
                        rotationDegrees = image.imageInfo.rotationDegrees
                        cropRect = Rect(image.cropRect)
                        srcWidth = image.width
                        srcHeight = image.height
                        jpegBytes = runCatching { extractJpegBytes(image) }.getOrNull()
                    } catch (oom: OutOfMemoryError) {
                        runCatching { android.util.Log.w("CameraScannerSheet", "OutOfMemoryError extracting captured JPEG", oom) }
                        jpegBytes = null
                    } catch (e: Exception) {
                        runCatching { android.util.Log.w("CameraScannerSheet", "Failed to extract captured JPEG", e) }
                        jpegBytes = null
                    } finally {
                        image.close()
                    }
                    // Release shutter lock immediately after JPEG extraction & image.close()
                    // without waiting on background disk persistence or bitmap decoding.
                    scope.launch(NonCancellable + Dispatchers.Main.immediate) {
                        scannerState.isCapturing = false
                    }
                    scope.launch(Dispatchers.IO) {
                        var resolvedCaptureToken = false
                        try {
                            val bytes = jpegBytes
                            if (bytes != null && bytes.isNotEmpty()) {
                                val rawKey = java.util.UUID.randomUUID().toString()
                                val queuedRaw = pageCache.enqueueRawJpegBytes(
                                    rawKey = rawKey,
                                    bytes = bytes,
                                    fallbackRotationDegrees = rotationDegrees,
                                    cropRect = cropRect,
                                    srcWidth = srcWidth,
                                    srcHeight = srcHeight,
                                )
                                val preview1600 = runCatching {
                                    decodeUprightBitmapFromBytes(
                                        bytes = bytes,
                                        maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                                        fallbackRotationDegrees = rotationDegrees,
                                        cropRect = cropRect,
                                        srcWidth = srcWidth,
                                        srcHeight = srcHeight,
                                    )
                                }.getOrNull()

                                if (preview1600 != null) {
                                    if (activeCaptureMode == ScanCaptureMode.ID_CARD) {
                                        withContext(NonCancellable + Dispatchers.Main) {
                                            autoScanTracker.cancelInFlightCapture(activeCaptureToken)
                                            resolvedCaptureToken = true
                                        }
                                        ingestIdCardSideBitmap(
                                            rawBitmap = preview1600,
                                            jumpToReview = jumpToReview,
                                            livePrimaryQuadHint = livePrimaryQuadAtCapture,
                                            recycleInput = true,
                                        )
                                        return@launch
                                    }
                                    val cachedPreview = pageCache.cacheRawPreview(
                                        rawKey = rawKey,
                                        sourceBitmap = preview1600,
                                        maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
                                    )
                                    if (!queuedRaw) {
                                        runCatching {
                                            decodeUprightBitmapFromBytes(
                                                bytes = bytes,
                                                maxLongEdge = SCANNER_EXPORT_RAW_MAX_LONG_EDGE,
                                                fallbackRotationDegrees = rotationDegrees,
                                                cropRect = cropRect,
                                                srcWidth = srcWidth,
                                                srcHeight = srcHeight,
                                            )
                                        }.getOrNull()?.also { pageCache.cacheRawInMemory(rawKey, it) }
                                    }
                                    val fastThumb = createScaledThumbnail(cachedPreview, 480)
                                    val warpedFlyCards = if (!jumpToReview && (liveSpreadAtCapture != null || livePrimaryQuadAtCapture != null)) {
                                        runCatching {
                                            buildWarpedFlyCardBitmaps(
                                                src = cachedPreview,
                                                primaryQuad = livePrimaryQuadAtCapture,
                                                spreadQuads = liveSpreadAtCapture,
                                            )
                                        }.getOrNull()
                                    } else {
                                        null
                                    }
                                    withContext(NonCancellable + Dispatchers.Main) {
                                        enqueuePendingCapture(
                                            rawKey = rawKey,
                                            previewThumb = fastThumb,
                                            jumpToReview = jumpToReview,
                                            liveSpreadHint = liveSpreadAtCapture,
                                            preDecodedFullBitmap = cachedPreview,
                                            recyclePreDecodedFull = false,
                                            flyCardBitmapsOverride = warpedFlyCards,
                                        )
                                        autoScanTracker.commitCapturedFingerprint(
                                            pageKey = rawKey,
                                            fp = fingerprintAtCapture,
                                            captureToken = activeCaptureToken,
                                            nowMs = System.currentTimeMillis(),
                                        )
                                        latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
                                        resolvedCaptureToken = true
                                    }
                                    return@launch
                                }
                            }

                            withContext(NonCancellable + Dispatchers.Main) {
                                scannerState.captureError = "Couldn't read the captured photo. Hold steady and try again."
                                autoScanTracker.cancelInFlightCapture(activeCaptureToken)
                                resolvedCaptureToken = true
                            }
                        } finally {
                            if (!resolvedCaptureToken) {
                                withContext(NonCancellable + Dispatchers.Main) {
                                    autoScanTracker.cancelInFlightCapture(activeCaptureToken)
                                }
                            }
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    scope.launch(NonCancellable + Dispatchers.Main) {
                        scannerState.captureError = "Couldn't capture page. Hold steady and try again."
                        autoScanTracker.cancelInFlightCapture(activeCaptureToken)
                        scannerState.isCapturing = false
                    }
                }
            },
        )
    }

    val latestTriggerCapture by rememberUpdatedState(::triggerCapture)

    val cameraBindingCoordinator = remember(
        imageAnalysis,
        imageCapture,
        shared43ResolutionSelector,
        afMonitor,
        gyroMonitor,
        mlDetector,
        analysisExecutor,
        context,
        lifecycleOwner,
    ) {
        CameraBindingCoordinator<ProcessCameraProvider, androidx.camera.core.Camera>(
            attachAnalyzer = {
                imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                    val nowMs = System.currentTimeMillis()
                    if (latestReviewMode || latestIsCapturing ||
                        (nowMs - lastAnalysisMs.get()) < 110L ||
                        !isAnalyzing.compareAndSet(false, true)
                    ) {
                        imageProxy.close()
                        return@setAnalyzer
                    }
                    lastAnalysisMs.set(nowMs)
                    try {
                        val detection = mlDetector.detectFromImageProxy(imageProxy)
                        latestLiveSnapshot.set(
                            LiveDetectionSnapshot.fromDetection(
                                detection = detection,
                                capturedAtMs = System.currentTimeMillis(),
                            ),
                        )
                        val snap = autoScanTracker.update(
                            detection = detection,
                            autoScanEnabled = latestAutoScanEnabled,
                            isFocusLocked = afMonitor.isFocusLockedOrPassive,
                            isGyroSteady = gyroMonitor.isDeviceSteady,
                        )
                        val pSize = latestPreviewSize
                        val mappedQuad = ScannerCoordinateMapper.mapAnalysisQuadToFitCenterPreview(
                            quad = snap.quad,
                            analysisUprightW = detection.uprightWidth,
                            analysisUprightH = detection.uprightHeight,
                            previewW = pSize.width,
                            previewH = pSize.height,
                        )
                        val mappedSecondary = snap.secondaryQuad?.let { sq ->
                            ScannerCoordinateMapper.mapAnalysisQuadToFitCenterPreview(
                                quad = sq,
                                analysisUprightW = detection.uprightWidth,
                                analysisUprightH = detection.uprightHeight,
                                previewW = pSize.width,
                                previewH = pSize.height,
                            )
                        }
                        val mappedSpineX = if (mappedSecondary != null) {
                            0.5f * (mappedQuad.topRight.x + mappedQuad.bottomRight.x)
                        } else {
                            null
                        }
                        ContextCompat.getMainExecutor(context).execute {
                            scannerState.liveQuad = mappedQuad
                            scannerState.liveSecondaryQuad = mappedSecondary
                            scannerState.liveSpineX = mappedSpineX
                            scannerState.liveDetected = snap.detected
                            scannerState.livePhase = snap.phase
                            scannerState.liveStability = snap.stabilityProgress
                            scannerState.liveHint = snap.statusHint
                            scannerState.liveHintKind = snap.statusHintKind
                            scannerState.liveIsDuplicate = snap.isDuplicatePage
                            if (snap.shouldAutoCapture) {
                                if (!latestReviewMode && !latestIsCapturing) {
                                    latestTriggerCapture(snap.captureToken)
                                } else {
                                    autoScanTracker.cancelInFlightCapture(snap.captureToken)
                                }
                            }
                        }
                    } finally {
                        imageProxy.close()
                        isAnalyzing.set(false)
                    }
                }
            },
            clearAnalyzer = {
                latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
                imageAnalysis.clearAnalyzer()
            },
            unbindAll = { provider -> provider.unbindAll() },
            bind = { provider ->
                val pv = requireNotNull(scannerState.previewViewRef) { "PreviewView unavailable" }
                val previewBuilder = Preview.Builder()
                    .setResolutionSelector(shared43ResolutionSelector)
                    .also { afMonitor.attachToPreviewBuilder(it) }
                val preview = previewBuilder.build().also {
                    it.surfaceProvider = pv.surfaceProvider
                }
                imageCapture.flashMode = scannerState.flashMode
                val groupBuilder = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(imageCapture)
                    .addUseCase(imageAnalysis)
                pv.viewPort?.let { vp ->
                    groupBuilder.setViewPort(vp)
                }
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    groupBuilder.build(),
                )
            },
            afMonitor = afMonitor,
        )
    }

    val latestCameraBindingCoordinator by rememberUpdatedState(cameraBindingCoordinator)

    DisposableEffect(Unit) {
        onDispose {
            scannerState.clearPendingIdCardFront(recycleBitmaps = true)
            scannerState.galleryImportJob?.cancel()
            scannerState.galleryImportJob = null
            latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
            latestCameraBindingCoordinator.releaseSession()
            scannerState.boundCamera = null
            scannerState.previewViewRef = null
            scannerState.pendingUserOverrides.clear()
            captureCoordinator.cancelAll()
            analysisExecutor.shutdown()
            captureExecutor.shutdown()
        }
    }

    DisposableEffect(cameraBindingCoordinator, lifecycleOwner, scannerState.previewViewRef, scannerState.isViewfinderActive, scannerState.cameraBindAttempt) {
        val pv = scannerState.previewViewRef
        if (!scannerState.isViewfinderActive || pv == null) {
            latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
            cameraBindingCoordinator.releaseSession()
            scannerState.boundCamera = null
            onDispose { }
        } else {
            latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
            val sessionToken = cameraBindingCoordinator.beginSession()
            val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
            var layoutListener: android.view.View.OnLayoutChangeListener? = null

            fun attemptBind() {
                val outcome = try {
                    val provider = cameraProviderFuture.get()
                    cameraBindingCoordinator.onProviderReady(sessionToken, provider)
                } catch (err: Throwable) {
                    cameraBindingCoordinator.onProviderFailure(sessionToken, err)
                }
                when (outcome) {
                    is CameraBindingCoordinator.BindOutcome.Bound -> {
                        scannerState.boundCamera = outcome.camera
                    }
                    CameraBindingCoordinator.BindOutcome.InactiveUnbound -> {
                        scannerState.boundCamera = null
                    }
                    CameraBindingCoordinator.BindOutcome.StaleIgnored -> Unit
                    is CameraBindingCoordinator.BindOutcome.Failed -> {
                        scannerState.boundCamera = null
                        scannerState.cameraError = PlainLanguageErrorMapper.mapCameraBindingError(outcome.error)
                    }
                }
            }
            cameraProviderFuture.addListener({
                pv.post {
                    if (pv.viewPort != null || (pv.width > 0 && pv.height > 0)) {
                        attemptBind()
                    } else {
                        val listener = object : android.view.View.OnLayoutChangeListener {
                            override fun onLayoutChange(
                                v: android.view.View?,
                                left: Int,
                                top: Int,
                                right: Int,
                                bottom: Int,
                                oldLeft: Int,
                                oldTop: Int,
                                oldRight: Int,
                                oldBottom: Int,
                            ) {
                                if ((right - left) > 0 && (bottom - top) > 0) {
                                    pv.removeOnLayoutChangeListener(this)
                                    layoutListener = null
                                    attemptBind()
                                }
                            }
                        }
                        layoutListener = listener
                        pv.addOnLayoutChangeListener(listener)
                    }
                }
            }, ContextCompat.getMainExecutor(context))
            onDispose {
                layoutListener?.let { pv.removeOnLayoutChangeListener(it) }
                latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
                cameraBindingCoordinator.releaseSession(sessionToken)
                scannerState.boundCamera = null
                if (!scannerState.isViewfinderActive) {
                    scannerState.previewViewRef = null
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        scannerState.hasCameraPermission = granted
        scannerState.isPermissionPermanentlyDenied = if (granted) {
            false
        } else {
            val activity = context.findScannerActivity()
            activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val grantedNow = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA,
                ) == PackageManager.PERMISSION_GRANTED
                scannerState.hasCameraPermission = grantedNow
                if (grantedNow) {
                    scannerState.isPermissionPermanentlyDenied = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val galleryPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20),
    ) { uris ->
        val effectiveUris = if (scannerState.retakeTargetPageId != null) uris.take(1) else uris
        if (effectiveUris.isNotEmpty() && !scannerState.isImportingGallery && scannerState.galleryImportJob?.isActive != true) {
            scannerState.captureError = null
            scannerState.isImportingGallery = true
            scannerState.galleryImportProgress = 0 to effectiveUris.size
            scannerState.galleryImportJob = scope.launch(Dispatchers.IO) {
                var stagedCount = 0
                try {
                    effectiveUris.forEachIndexed { index, uri ->
                        ensureActive()
                        val rawKey = java.util.UUID.randomUUID().toString()
                        val previewThumb: Bitmap?
                        val fallbackFull: Bitmap?
                        val recycleFallback: Boolean
                        if (onStageGalleryUri != null) {
                            previewThumb = pageCache.stageRawFile(rawKey) { targetFile ->
                                onStageGalleryUri(uri, targetFile)
                            }
                            fallbackFull = null
                            recycleFallback = false
                        } else {
                            val bmp = onDecodeUri(uri)
                            if (bmp == null) {
                                previewThumb = null
                                fallbackFull = null
                                recycleFallback = false
                            } else {
                                val savedRaw = pageCache.saveRaw(rawKey, bmp, keepInMemCache = false)
                                if (!savedRaw) {
                                    pageCache.cacheRawInMemory(rawKey, bmp)
                                }
                                previewThumb = createScaledThumbnail(bmp, 480)
                                fallbackFull = bmp
                                recycleFallback = savedRaw
                            }
                        }

                        if (previewThumb != null) {
                            val isFirstStaged = stagedCount == 0
                            stagedCount += 1
                            withContext(Dispatchers.Main) {
                                ensureActive()
                                scannerState.galleryImportProgress = (index + 1) to effectiveUris.size
                                enqueuePendingCapture(
                                    rawKey = rawKey,
                                    previewThumb = previewThumb,
                                    jumpToReview = isFirstStaged,
                                    liveSpreadHint = null,
                                    preDecodedFullBitmap = fallbackFull,
                                    recyclePreDecodedFull = recycleFallback,
                                    selectInsertedPage = isFirstStaged,
                                    showFlyAnimation = false,
                                )
                            }
                        } else {
                            withContext(Dispatchers.Main) {
                                if (isActive) {
                                    scannerState.galleryImportProgress = (index + 1) to effectiveUris.size
                                }
                            }
                        }
                    }
                    if (stagedCount == 0) {
                        withContext(Dispatchers.Main) {
                            if (isActive) {
                                scannerState.snackbarHostState.currentSnackbarData?.dismiss()
                                scannerState.snackbarHostState.showSnackbar(
                                    resources.getString(R.string.scanner_load_selected_images_failed),
                                )
                            }
                        }
                    }
                } finally {
                    withContext(NonCancellable + Dispatchers.Main) {
                        scannerState.isImportingGallery = false
                        scannerState.galleryImportProgress = null
                        scannerState.galleryImportJob = null
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!scannerState.hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(draftToRehydrate, pageCache) {
        val targetDraft = draftToRehydrate ?: return@LaunchedEffect
        val result = withContext(Dispatchers.IO) {
            ScanDraftRepository.rehydrateDraft(
                draftDir = targetDraft.draftDir,
                pageCache = pageCache,
            )
        }
        draftToRehydrate = null
        if (result == null || result.pages.isEmpty()) {
            withContext(Dispatchers.IO) {
                ScanDraftRepository.deleteDraft(context.filesDir, targetDraft.sessionId)
            }
            onDraftDeletedOrCompleted?.invoke(targetDraft.sessionId)
            return@LaunchedEffect
        }
        scannerState.pages.clear()
        scannerState.pages.addAll(result.pages)
        scannerState.outputTitle = result.manifest.outputTitle
        scannerState.exportOptions = result.manifest.exportOptions
        scannerState.captureMode = result.manifest.captureMode
        scannerState.selectedPageIndex = result.manifest.selectedPageIndex.coerceIn(0, result.pages.lastIndex)
        scannerState.reviewMode = true
        if (result.skippedPages > 0) {
            scannerState.snackbarHostState.currentSnackbarData?.dismiss()
            scannerState.snackbarHostState.showSnackbar(
                resources.getQuantityString(
                    R.plurals.scanner_draft_skipped_missing_pages,
                    result.skippedPages,
                    result.skippedPages,
                ),
            )
        }
    }

    val draftPersistKey = remember(
        scannerState.pages.toList(),
        scannerState.outputTitle,
        scannerState.exportOptions,
        scannerState.selectedPageIndex,
        scannerState.draftSessionId,
    ) {
        listOf(
            scannerState.draftSessionId,
            scannerState.outputTitle,
            scannerState.exportOptions,
            scannerState.selectedPageIndex,
            scannerState.pages.map { page ->
                listOf(
                    page.id,
                    page.rawCacheKey,
                    page.processingSignature(),
                    page.filter,
                    page.rotationDeg,
                    page.quad,
                    page.cropLeftPct,
                    page.cropTopPct,
                    page.cropRightPct,
                    page.cropBottomPct,
                    page.cleanPage,
                    page.cleanStrength,
                    page.flattenPage,
                    page.flattenStrength,
                    page.removeFingers,
                    page.isPendingProcessing,
                )
            },
        )
    }

    LaunchedEffect(draftPersistKey) {
        if (
            scannerState.pages.isEmpty() ||
            scannerState.hasCompletedOrDiscardedSession ||
            scannerState.isSavingPdf ||
            scannerState.isExportingJpeg ||
            draftToRehydrate != null
        ) {
            return@LaunchedEffect
        }
        val snapshotPages = scannerState.pages.toList()
        if (snapshotPages.none { !it.rawCacheKey.isNullOrBlank() }) return@LaunchedEffect
        delay(350L)
        val saved = withContext(Dispatchers.IO) {
            ScanDraftRepository.saveDraft(
                filesDir = context.filesDir,
                pageCache = pageCache,
                sessionId = scannerState.draftSessionId,
                outputTitle = scannerState.outputTitle,
                selectedPageIndex = scannerState.selectedPageIndex,
                reviewMode = scannerState.reviewMode,
                captureMode = scannerState.captureMode,
                exportOptions = scannerState.exportOptions,
                pages = snapshotPages,
            )
        }
        if (saved) {
            onDraftChanged?.invoke()
        }
    }

    fun cancelActiveExport() {
        if (!scannerState.isSavingPdf || scannerState.isCancellingExport) return
        scannerState.isCancellingExport = true
        val jpegJob = scannerState.activeJpegExportJob
        if (scannerState.isExportingJpeg && jpegJob != null) {
            jpegJob.cancel()
            return
        }
        val externalCancel = onCancelScannedPdfExport
        if (externalCancel != null) {
            externalCancel()
        } else {
            scannerState.activeExportSource?.close()
            scannerState.activeExportSource = null
            scannerState.exportProgress = null
            scannerState.isSavingPdf = false
            scannerState.isExportingJpeg = false
            scannerState.isCancellingExport = false
        }
    }

    fun requestCloseScanner() {
        if (scannerState.isSavingPdf) {
            cancelActiveExport()
            return
        }
        if (scannerState.retakeTargetPageId != null && scannerState.pages.isNotEmpty()) {
            scannerState.retakeTargetPageId = null
            scannerState.reviewMode = true
            return
        }
        if (scannerState.pages.isNotEmpty()) {
            scannerState.showDiscardDialog = true
        } else {
            onDismiss()
        }
    }

    val reducedMotion = LocalReducedMotion.current
    val closeBackEnabled = scannerState.isSavingPdf || (scannerState.pages.isNotEmpty() && !scannerState.reviewMode)
    val closeBackProgress = remember { Animatable(0f) }
    var closeBackEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    val closeBackCancelSpec = MattarMotion.PredictiveBack.cancelSpec()
    LaunchedEffect(closeBackEnabled, scannerState.isSavingPdf) {
        if ((!closeBackEnabled || scannerState.isSavingPdf) && closeBackProgress.value > 0f) {
            closeBackProgress.snapTo(0f)
        }
    }
    if (reducedMotion) {
        BackHandler(enabled = closeBackEnabled) {
            if (scannerState.isSavingPdf) {
                cancelActiveExport()
            } else {
                requestCloseScanner()
            }
        }
    } else {
        PredictiveBackHandler(enabled = closeBackEnabled) { progressFlow ->
            try {
                progressFlow.collect { backEvent ->
                    if (!scannerState.isSavingPdf) {
                        closeBackEdge = backEvent.swipeEdge
                        closeBackProgress.snapTo(backEvent.progress.coerceIn(0f, 1f))
                    }
                }
                if (scannerState.isSavingPdf) {
                    cancelActiveExport()
                } else {
                    requestCloseScanner()
                    if (closeBackProgress.value > 0f) {
                        scope.launch {
                            closeBackProgress.animateTo(
                                targetValue = 0f,
                                animationSpec = closeBackCancelSpec,
                            )
                        }
                    }
                }
            } catch (_: CancellationException) {
                if (closeBackProgress.value > 0f) {
                    scope.launch {
                        closeBackProgress.animateTo(
                            targetValue = 0f,
                            animationSpec = closeBackCancelSpec,
                        )
                    }
                }
            }
        }
    }

    val entryDraft = scannerState.pendingDraftPromptOnEntry
    if (entryDraft != null) {
        ScanDraftRecoveryDialog(
            draft = entryDraft,
            onResume = {
                scannerState.pendingDraftPromptOnEntry = null
                scannerState.draftSessionId = entryDraft.sessionId
                draftToRehydrate = entryDraft
            },
            onDiscard = {
                scannerState.pendingDraftPromptOnEntry = null
                onDiscardExternalDraft?.invoke(entryDraft.sessionId)
            },
            onDismiss = {
                scannerState.pendingDraftPromptOnEntry = null
            },
        )
    }

    if (scannerState.showDiscardDialog) {
        DiscardScanConfirmDialog(
            pageCount = scannerState.pages.size,
            onKeepScanning = { scannerState.showDiscardDialog = false },
            onConfirmDiscard = {
                scannerState.showDiscardDialog = false
                scannerState.hasCompletedOrDiscardedSession = true
                scannerState.galleryImportJob?.cancel()
                scannerState.galleryImportJob = null
                captureCoordinator.cancelAll()
                scannerState.pages.clear()
                autoScanTracker.clearDuplicateGuard()
                val sessionIdToDelete = scannerState.draftSessionId
                scope.launch(Dispatchers.IO) {
                    ScanDraftRepository.deleteDraft(context.filesDir, sessionIdToDelete)
                }
                onDraftDeletedOrCompleted?.invoke(sessionIdToDelete)
                onDismiss()
            },
        )
    }

    if (scannerState.showRenameDialog) {
        val initialStem = remember(scannerState.outputTitle) {
            scannerState.outputTitle.replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "")
        }
        var draftName by remember(scannerState.outputTitle) { mutableStateOf(initialStem) }
        val sanitizedTitle = sanitizeScanPdfTitle(draftName)
        val validationError = if (sanitizedTitle == null) "Enter a valid filename" else null

        fun commitRename() {
            val valid = sanitizedTitle ?: return
            scannerState.outputTitle = valid
            scannerState.showRenameDialog = false
        }

        MattarAlertDialog(
            onDismissRequest = { scannerState.showRenameDialog = false },
            paneTitle = stringResource(R.string.scanner_rename_title),
            title = {
                Text(
                    stringResource(R.string.scanner_rename_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                MattarOutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it },
                    label = { Text(stringResource(R.string.scanner_pdf_filename_label)) },
                    errorText = validationError,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { commitRename() }),
                )
            },
            confirmButton = {
                Button(
                    onClick = ::commitRename,
                    enabled = sanitizedTitle != null,
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { scannerState.showRenameDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    if (scannerState.showExportOptionsDialog) {
        ScanExportOptionsDialog(
            options = scannerState.exportOptions,
            onDismiss = { scannerState.showExportOptionsDialog = false },
            onSaveAsDefault = if (onSaveExportDefaults != null) {
                { updated ->
                    scannerState.sessionDefaultExportOptions = updated
                    onSaveExportDefaults(updated)
                }
            } else {
                null
            },
            onConfirm = { updated ->
                scannerState.exportOptions = updated
                scannerState.showExportOptionsDialog = false
            },
        )
    }

    val animatedFlashAlpha by animateFloatAsState(
        targetValue = if (reducedMotion) 0f else scannerState.captureFlashAlpha,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "captureFlash",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .predictiveBackTransform(
                progressProvider = { closeBackProgress.value },
                swipeEdgeProvider = { closeBackEdge },
            ),
    ) {
        if (scannerState.isSavingPdf) {
            // Remove editing controls from both hit testing and accessibility until the export finishes.
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                ) {
                    MiniLoader(
                        size = 32.dp,
                        primaryColor = MaterialTheme.colorScheme.primary,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    )
                    val progress = scannerState.exportProgress
                    if (progress == null) {
                        Text(
                            stringResource(
                                if (scannerState.isExportingJpeg) {
                                    if (scannerState.pages.size > 1) {
                                        R.string.scanner_save_jpeg_multiple
                                    } else {
                                        R.string.scanner_save_jpeg_single
                                    }
                                } else {
                                    R.string.vm_busy_saving_pdf
                                },
                            ),
                        )
                    } else {
                        Text(
                            text = progress.statusUiText().asString(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        MattarProgressBar(
                            progress = progress.fraction,
                            modifier = Modifier.width(200.dp),
                        )
                        Text(
                            text = if (progress.stage == ScanExportStage.FINALIZING) {
                                stringResource(R.string.scanner_writing_pdf_file)
                            } else {
                                pluralStringResource(
                                    R.plurals.scanner_pages_complete,
                                    progress.totalPages,
                                    progress.completedPages,
                                    progress.totalPages,
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MattarSheetSecondaryButton(
                        onClick = { cancelActiveExport() },
                        enabled = !scannerState.isCancellingExport,
                        fillMaxWidth = false,
                        modifier = Modifier.padding(top = 8.dp),
                    ) {
                        Text(
                            stringResource(
                                if (scannerState.isCancellingExport) R.string.scanner_cancelling else R.string.common_cancel,
                            ),
                        )
                    }
                }
            }
        } else if (!scannerState.reviewMode || scannerState.pages.isEmpty()) {
            CameraScannerViewfinderScreen(
                state = scannerState,
                pageCache = pageCache,
                autoScanTracker = autoScanTracker,
                imageCapture = imageCapture,
                animatedFlashAlpha = animatedFlashAlpha,
                onRequestClose = ::requestCloseScanner,
                onTriggerCapture = ::triggerCapture,
                onIngestCapturedBitmap = { bmp, jump -> ingestCapturedBitmap(bmp, jumpToReview = jump) },
                onLaunchGalleryPicker = {
                    galleryPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
                onRequestCameraPermission = {
                    permissionLauncher.launch(Manifest.permission.CAMERA)
                },
            )
        } else {
            CameraScannerReviewScreen(
                state = scannerState,
                sheetScope = scope,
                pageCache = pageCache,
                sessionResources = sessionResources,
                mlDetector = mlDetector,
                captureCoordinator = captureCoordinator,
                autoScanTracker = autoScanTracker,
                onUpdatePageById = ::updatePageById,
                onProcessAndCachePage = ::processAndCachePage,
                onEnqueueSplitHalfRender = ::enqueueSplitHalfRender,
                onProcessPendingCapture = ::processPendingCapture,
                onSaveScannedPdf = onSaveScannedPdf,
                onSaveScannedPdfWithOptions = onSaveScannedPdfWithOptions,
                onSaveScannedPdfWithProgress = onSaveScannedPdfWithProgress,
                onSaveScannedPdfWithProgressAndError = onSaveScannedPdfWithProgressAndError,
                onExportSucceeded = {
                    scannerState.hasCompletedOrDiscardedSession = true
                    val completedSessionId = scannerState.draftSessionId
                    scope.launch(Dispatchers.IO) {
                        ScanDraftRepository.deleteDraft(context.filesDir, completedSessionId)
                    }
                    onDraftDeletedOrCompleted?.invoke(completedSessionId)
                },
                onDismiss = onDismiss,
            )
        }

        SnackbarHost(
            hostState = scannerState.snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) { data ->
            val scheme = MaterialTheme.colorScheme
            Snackbar(
                snackbarData = data,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                shape = MaterialTheme.shapes.medium,
                containerColor = scheme.inverseSurface,
                contentColor = scheme.inverseOnSurface,
                actionColor = scheme.inversePrimary,
                dismissActionContentColor = scheme.inverseOnSurface.copy(alpha = 0.72f),
            )
        }
    }
}

/**
 * Computes fitted viewfinder preview bounds from both available width and available height
 * (4:3 in landscape, 3:4 in portrait) so the live camera feed never overflows vertically.
 */
internal fun computeFittedViewfinderSize(
    availableWidth: Dp,
    availableHeight: Dp,
    isLandscape: Boolean,
): DpSize {
    if (availableWidth <= 0.dp || availableHeight <= 0.dp) return DpSize.Zero
    val targetAspect = if (isLandscape) 4f / 3f else 3f / 4f
    val fittedWidth = minOf(availableWidth, availableHeight * targetAspect)
    val fittedHeight = fittedWidth / targetAspect
    return DpSize(width = fittedWidth, height = fittedHeight)
}

internal fun Context.findScannerActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

internal fun openScannerAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

internal fun shouldShowAlreadyFlatSubtitle(
    flattenPage: Boolean,
    dewarpStatus: DewarpStatus,
): Boolean = flattenPage && dewarpStatus == DewarpStatus.ALREADY_FLAT

/** Minimum auto-crop detection confidence required to show the "Auto-cropped" status badge. */
internal const val AUTO_CROP_BADGE_MIN_CONFIDENCE: Float = 0.40f

@androidx.annotation.StringRes
internal fun buildScanStatusBadgeLabel(
    page: ScannedPageItem,
    dewarpStatus: DewarpStatus,
    fingersDetected: Boolean,
): Int? {
    return when {
        page.cleanPage || (page.flattenPage && dewarpStatus == DewarpStatus.APPLIED) || (page.removeFingers && fingersDetected) ->
            R.string.scanner_status_badge_enhanced
        page.autoCropConfidence >= AUTO_CROP_BADGE_MIN_CONFIDENCE -> R.string.scanner_status_badge_auto_cropped
        else -> null
    }
}

@Composable
internal fun DiscardScanConfirmDialog(
    pageCount: Int,
    onKeepScanning: () -> Unit,
    onConfirmDiscard: () -> Unit,
) {
    val pageLabel = pluralStringResource(R.plurals.scanner_captured_pages_count, pageCount, pageCount)
    MattarAlertDialog(
        onDismissRequest = onKeepScanning,
        paneTitle = stringResource(R.string.scanner_discard_pane_title),
        title = {
            Text(
                text = stringResource(R.string.scanner_discard_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.scanner_discard_body, pageLabel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            MattarDestructiveDialogButton(
                label = stringResource(R.string.common_discard),
                onClick = onConfirmDiscard,
            )
        },
        dismissButton = {
            TextButton(
                onClick = onKeepScanning,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.scanner_keep_scanning))
            }
        },
    )
}

@Composable
internal fun ScannerCaptureErrorBanner(
    message: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.large,
        color = scheme.errorContainer,
        contentColor = scheme.onErrorContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = MaterialSymbols.Error,
                contentDescription = null,
                tint = scheme.onErrorContainer,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onRetry,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.common_retry),
                    color = scheme.onErrorContainer,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = MaterialSymbols.Close,
                    contentDescription = stringResource(R.string.scanner_dismiss_error_cd),
                    tint = scheme.onErrorContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
internal fun ScannerPermissionFallback(
    hasCameraPermission: Boolean,
    isPermanentlyDenied: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onSampleScan: () -> Unit,
    modifier: Modifier = Modifier,
    cameraError: UiText? = null,
    onRetryCamera: () -> Unit = {},
    onImportFromGallery: () -> Unit = {},
    showSampleScan: Boolean = BuildConfig.DEBUG,
) {
    val scheme = MaterialTheme.colorScheme
    val bodyCopy = when {
        !hasCameraPermission && isPermanentlyDenied ->
            "Enable camera permission in Android Settings for live scanning, or import photos from your gallery."
        !hasCameraPermission ->
            "Grant camera permission for live scanning, or import photos from your gallery."
        else ->
            PlainLanguageErrorMapper.mapCameraFallbackMessage(cameraError).asString()
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            modifier = Modifier.size(72.dp),
            shape = MaterialTheme.shapes.large,
            color = scheme.primaryContainer.copy(alpha = 0.28f),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = MaterialSymbols.DocumentScanner,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(
                if (!hasCameraPermission) {
                    R.string.scanner_camera_access_needed
                } else {
                    R.string.scanner_camera_preview_unavailable
                },
            ),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = scheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = bodyCopy,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (!hasCameraPermission) {
                    Button(
                        onClick = if (isPermanentlyDenied) onOpenSettings else onRequestPermission,
                        shape = CircleShape,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (isPermanentlyDenied) {
                                    R.string.scanner_open_settings
                                } else {
                                    R.string.scanner_grant_camera
                                },
                            ),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                } else {
                    Button(
                        onClick = onRetryCamera,
                        shape = CircleShape,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.scanner_retry_camera),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                FilledTonalButton(
                    onClick = onImportFromGallery,
                    shape = CircleShape,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        MaterialSymbols.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.scanner_import_from_gallery),
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            if (showSampleScan) {
                TextButton(
                    onClick = onSampleScan,
                    shape = CircleShape,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        MaterialSymbols.DocumentScanner,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.scanner_sample_scan),
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ScanPreviewTopHud(
    statusLabel: String?,
    compareOriginal: Boolean,
    onToggleCompare: () -> Unit,
    modifier: Modifier = Modifier,
    onRotateLeft: (() -> Unit)? = null,
    onRotateRight: (() -> Unit)? = null,
) {
    val reducedMotion = LocalReducedMotion.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            androidx.compose.animation.AnimatedVisibility(
                visible = statusLabel != null,
                enter = MattarMotion.enter(reducedMotion, fadeIn()),
                exit = MattarMotion.exit(reducedMotion, fadeOut()),
            ) {
                if (statusLabel != null) {
                    Surface(
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = statusLabel,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (onRotateLeft != null && onRotateRight != null) {
            IconButton(
                onClick = onRotateLeft,
                modifier = Modifier.size(48.dp),
            ) {
                Surface(
                    modifier = Modifier.size(34.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = MaterialSymbols.RotateLeft,
                            contentDescription = stringResource(R.string.scanner_rotate_left_90_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            IconButton(
                onClick = onRotateRight,
                modifier = Modifier.size(48.dp),
            ) {
                Surface(
                    modifier = Modifier.size(34.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = MaterialSymbols.RotateRight,
                            contentDescription = stringResource(R.string.scanner_rotate_right_90_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        val compareOriginalCd = stringResource(R.string.scanner_compare_original_cd)
        val compareStateDesc = stringResource(
            if (compareOriginal) R.string.scanner_compare_state_original else R.string.scanner_compare_state_enhanced,
        )
        Box(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .semantics(mergeDescendants = true) {
                    role = Role.Switch
                    contentDescription = compareOriginalCd
                    stateDescription = compareStateDesc
                }
                .clickable(role = Role.Switch, onClick = onToggleCompare),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = if (compareOriginal) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        MaterialSymbols.Compare,
                        contentDescription = null,
                        tint = if (compareOriginal) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = stringResource(
                            if (compareOriginal) R.string.scanner_original else R.string.scanner_compare,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (compareOriginal) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ScanFilmstrip(
    pages: List<ScannedPageItem>,
    currentIdx: Int,
    onSelectPage: (Int) -> Unit,
    onSwapPage: (fromIndex: Int, toIndex: Int) -> Unit,
    onAddPage: () -> Unit,
    onDeletePage: () -> Unit,
    modifier: Modifier = Modifier,
    onRetakePage: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    isVertical: Boolean = false,
) {
    val reducedMotion = LocalReducedMotion.current
    val dragState = rememberLazyListDragReorderState(
        listState = listState,
        itemKeys = { pages.map { it.id } },
        onMove = onSwapPage,
        isVertical = isVertical,
    )

    val activePageId = pages.getOrNull(currentIdx)?.id
    LaunchedEffect(currentIdx, pages.size, activePageId, dragState.draggedKey, reducedMotion) {
        if (dragState.draggedKey == null && currentIdx in pages.indices) {
            if (reducedMotion) {
                listState.scrollToItem(currentIdx)
            } else {
                listState.animateScrollToItem(currentIdx)
            }
        }
    }

    val containerDragModifier = Modifier.dragReorderContainer(dragState)
    val moveEarlierLabel = stringResource(R.string.editor_move_earlier)
    val moveLaterLabel = stringResource(R.string.editor_move_later)

    val renderThumbItem: @Composable androidx.compose.foundation.lazy.LazyItemScope.(Int, ScannedPageItem) -> Unit = { idx, item ->
        val isSel = idx == currentIdx
        val isDragging = dragState.isDragging(item.id)
        val thumbScale by animateFloatAsState(
            targetValue = if (isDragging) 1.08f else 1f,
            animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "filmstripDragScale",
        )
        val thumbPageCd = stringResource(R.string.scanner_page_cd, idx + 1)
        val reorderActions = remember(idx, pages.lastIndex, moveEarlierLabel, moveLaterLabel, onSwapPage) {
            buildList {
                if (idx > 0) {
                    add(
                        CustomAccessibilityAction(label = moveEarlierLabel) {
                            onSwapPage(idx, idx - 1)
                            true
                        },
                    )
                }
                if (idx < pages.lastIndex) {
                    add(
                        CustomAccessibilityAction(label = moveLaterLabel) {
                            onSwapPage(idx, idx + 1)
                            true
                        },
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .size(width = 48.dp, height = 62.dp)
                .dragReorderItem(
                    lazyItemScope = this,
                    state = dragState,
                    key = item.id,
                    dragScale = thumbScale,
                    shadowElevation = 10f,
                )
                .clip(RectangleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .then(
                    when {
                        isDragging -> Modifier.border(
                            width = 2.dp,
                            color = MaterialTheme.colorScheme.tertiary,
                            shape = RectangleShape,
                        )
                        isSel -> Modifier.border(
                            width = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                            shape = RectangleShape,
                        )
                        else -> Modifier
                    },
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = thumbPageCd
                    if (reorderActions.isNotEmpty()) {
                        customActions = reorderActions
                    }
                }
                .selectable(
                    selected = isSel,
                    role = Role.Tab,
                    onClick = { onSelectPage(idx) },
                ),
        ) {
            val thumbBmp = item.displayThumbnail()
            val thumbImg = remember(thumbBmp) {
                if (!thumbBmp.isRecycled) thumbBmp.asImageBitmap() else null
            }
            if (thumbImg != null) {
                Image(
                    bitmap = thumbImg,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd),
                shape = RectangleShape,
                color = if (isSel) MaterialTheme.colorScheme.primary else LocalMattarExtendedColors.current.mediaOverlayScrimStrong,
            ) {
                Text(
                    "${idx + 1}",
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isSel) MaterialTheme.colorScheme.onPrimary else LocalMattarExtendedColors.current.onMediaOverlay,
                )
            }
        }
    }

    if (isVertical) {
        Column(
            modifier = modifier
                .width(72.dp)
                .fillMaxHeight()
                .testTag("scan_vertical_page_strip"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .width(72.dp)
                    .selectableGroup()
                    .testTag("scan_filmstrip_list")
                    .then(containerDragModifier),
                contentPadding = PaddingValues(top = 4.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                itemsIndexed(pages, key = { _, item -> item.id }) { idx, item ->
                    renderThumbItem(idx, item)
                }
            }

            // Pinned bottom action dock keeps Add and Delete reachable >= 48dp; drag thumbnails to reorder.
            FilmstripActionDock(
                hasPages = pages.isNotEmpty(),
                onAddPage = onAddPage,
                onRetakePage = onRetakePage,
                onDeletePage = onDeletePage,
                isVertical = true,
            )
        }
    } else {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LazyRow(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .selectableGroup()
                    .testTag("scan_filmstrip_list")
                    .then(containerDragModifier),
                contentPadding = PaddingValues(start = 16.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(pages, key = { _, item -> item.id }) { idx, item ->
                    renderThumbItem(idx, item)
                }
            }

            // Pinned trailing action dock keeps Add and Delete reachable; drag thumbnails to reorder.
            FilmstripActionDock(
                hasPages = pages.isNotEmpty(),
                onAddPage = onAddPage,
                onRetakePage = onRetakePage,
                onDeletePage = onDeletePage,
                isVertical = false,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScanExportOptionsDialog(
    options: ScanExportOptions,
    onDismiss: () -> Unit,
    onConfirm: (ScanExportOptions) -> Unit,
    onSaveAsDefault: ((ScanExportOptions) -> Unit)? = null,
) {
    var format by remember(options) { mutableStateOf(options.format) }
    var pageSize by remember(options) { mutableStateOf(options.pageSize) }
    var quality by remember(options) { mutableStateOf(options.quality) }
    var embedOcr by remember(options) { mutableStateOf(options.embedOcrText) }
    var ocrScript by remember(options) { mutableStateOf(options.ocrScript) }
    var saveAsDefault by remember(options) { mutableStateOf(false) }

    val formats = ScanExportFormat.entries
    val pageSizes = ScanPdfPageSize.entries
    val qualities = ScanPdfQuality.entries
    val title = stringResource(R.string.scanner_export_settings)

    MattarActionSheetScaffold(
        title = title,
        onDismissRequest = onDismiss,
        paneTitle = title,
        bodyVerticalArrangement = Arrangement.spacedBy(12.dp),
        footer = {
            MattarSheetActionRow(
                secondaryLabel = stringResource(R.string.common_cancel),
                onSecondaryClick = onDismiss,
                primaryLabel = stringResource(R.string.common_apply),
                onPrimaryClick = {
                    val updated = ScanExportOptions(
                        pageSize = pageSize,
                        quality = quality,
                        embedOcrText = embedOcr,
                        format = format,
                        ocrScript = ocrScript,
                    )
                    if (saveAsDefault) {
                        onSaveAsDefault?.invoke(updated)
                    }
                    onConfirm(updated)
                },
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.scanner_export_format),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            ConnectedButtonGroup(
                options = formats.map { fmt ->
                    when (fmt) {
                        ScanExportFormat.PDF -> stringResource(R.string.scanner_export_format_pdf)
                        ScanExportFormat.JPEG -> stringResource(R.string.scanner_export_format_jpeg)
                    }
                },
                selectedIndex = formats.indexOf(format).coerceAtLeast(0),
                onSelect = { index -> format = formats[index] },
            )
        }

        if (format == ScanExportFormat.PDF) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.tools_image_pdf_page_size),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                ConnectedButtonGroup(
                    options = pageSizes.map { sizeOption ->
                        when (sizeOption) {
                            ScanPdfPageSize.A4 -> stringResource(R.string.settings_page_size_a4)
                            ScanPdfPageSize.LETTER -> stringResource(R.string.scanner_page_size_letter)
                            ScanPdfPageSize.FIT_SCAN -> stringResource(R.string.settings_scan_page_size_fit_scan)
                        }
                    },
                    selectedIndex = pageSizes.indexOf(pageSize).coerceAtLeast(0),
                    onSelect = { index -> pageSize = pageSizes[index] },
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.scanner_quality),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            ConnectedButtonGroup(
                options = qualities.map { qualityOption ->
                    when (qualityOption) {
                        ScanPdfQuality.COMPACT -> stringResource(R.string.settings_scan_quality_compact)
                        ScanPdfQuality.STANDARD -> stringResource(R.string.settings_scan_quality_standard)
                        ScanPdfQuality.HIGH -> stringResource(R.string.settings_scan_quality_high)
                    }
                },
                selectedIndex = qualities.indexOf(quality).coerceAtLeast(0),
                onSelect = { index -> quality = qualities[index] },
            )
        }

        if (format == ScanExportFormat.PDF) {
            MattarSwitchRow(
                title = stringResource(R.string.scanner_searchable_pdf_title),
                checked = embedOcr,
                onCheckedChange = { embedOcr = it },
                titleStyle = MaterialTheme.typography.labelLarge,
                titleFontWeight = FontWeight.SemiBold,
                contentPadding = PaddingValues(vertical = 4.dp),
            )
            if (embedOcr) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.ocr_script_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .testTag("scan_export_ocr_script_row"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        com.mattar.app.pipelines.OcrScript.entries.forEach { scriptOption ->
                            com.mattar.app.designsystem.components.MattarFilterChip(
                                selected = ocrScript == scriptOption,
                                onClick = { ocrScript = scriptOption },
                                label = stringResource(scriptOption.labelRes),
                                modifier = Modifier.testTag("scan_export_ocr_script_${scriptOption.key.lowercase()}"),
                            )
                        }
                    }
                }
            }
        }

        if (onSaveAsDefault != null) {
            MattarSwitchRow(
                title = stringResource(R.string.scanner_save_as_default_title),
                checked = saveAsDefault,
                onCheckedChange = { saveAsDefault = it },
                modifier = Modifier.testTag("scan_export_save_as_default_switch"),
                titleStyle = MaterialTheme.typography.labelLarge,
                titleFontWeight = FontWeight.SemiBold,
                contentPadding = PaddingValues(vertical = 4.dp),
            )
        }
    }
}

@Composable
internal fun ScanDraftRecoveryDialog(
    draft: ScanDraftSummary,
    onResume: () -> Unit,
    onDiscard: () -> Unit,
    onDismiss: () -> Unit,
) {
    val bodyText = pluralStringResource(
        R.plurals.nav_scan_draft_recovery_body,
        draft.pageCount,
        draft.pageCount,
    )
    val resumeLabel = pluralStringResource(
        R.plurals.nav_scan_draft_resume_action,
        draft.pageCount,
        draft.pageCount,
    )
    MattarAlertDialog(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.nav_scan_draft_recovery_title),
        title = {
            Text(
                text = stringResource(R.string.nav_scan_draft_recovery_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Text(
                text = bodyText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            Button(
                onClick = onResume,
                shape = CircleShape,
            ) {
                Text(resumeLabel)
            }
        },
        dismissButton = {
            MattarDestructiveDialogButton(
                label = stringResource(R.string.common_discard),
                onClick = onDiscard,
            )
        },
    )
}

@Composable
internal fun ScanCropRotateControls(
    onRotateLeft: () -> Unit,
    onRotateRight: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onRotateLeft,
            modifier = Modifier.size(48.dp),
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = CircleShape,
                color = LocalMattarExtendedColors.current.mediaOverlayScrimStrong,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = MaterialSymbols.RotateLeft,
                        contentDescription = stringResource(R.string.scanner_rotate_left_90_cd),
                        tint = LocalMattarExtendedColors.current.onMediaOverlay,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        IconButton(
            onClick = onRotateRight,
            modifier = Modifier.size(48.dp),
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = CircleShape,
                color = LocalMattarExtendedColors.current.mediaOverlayScrimStrong,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = MaterialSymbols.RotateRight,
                        contentDescription = stringResource(R.string.scanner_rotate_right_90_cd),
                        tint = LocalMattarExtendedColors.current.onMediaOverlay,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ScanCropNudgePopover(
    selectedHandle: CropHandle,
    onSelectedHandleChange: (CropHandle) -> Unit,
    fineStep: Boolean,
    onToggleFineStep: () -> Unit,
    handleReadout: String?,
    onNudge: (dx: Int, dy: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .widthIn(max = 336.dp)
            .fillMaxWidth()
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (keyEvent.key) {
                    Key.DirectionLeft -> {
                        onNudge(-1, 0)
                        true
                    }
                    Key.DirectionUp -> {
                        onNudge(0, -1)
                        true
                    }
                    Key.DirectionDown -> {
                        onNudge(0, 1)
                        true
                    }
                    Key.DirectionRight -> {
                        onNudge(1, 0)
                        true
                    }
                    else -> false
                }
            },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CropHandle.entries.forEach { handle ->
                    MattarFilterChip(
                        selected = selectedHandle == handle,
                        onClick = { onSelectedHandleChange(handle) },
                        label = handle.label,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = { onNudge(-1, 0) },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Icon(
                        MaterialSymbols.ChevronLeft,
                        contentDescription = stringResource(R.string.scanner_nudge_left_cd, selectedHandle.label),
                    )
                }
                IconButton(
                    onClick = { onNudge(0, -1) },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Icon(
                        MaterialSymbols.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.scanner_nudge_up_cd, selectedHandle.label),
                    )
                }
                IconButton(
                    onClick = { onNudge(0, 1) },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Icon(
                        MaterialSymbols.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.scanner_nudge_down_cd, selectedHandle.label),
                    )
                }
                IconButton(
                    onClick = { onNudge(1, 0) },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Icon(
                        MaterialSymbols.ChevronRight,
                        contentDescription = stringResource(R.string.scanner_nudge_right_cd, selectedHandle.label),
                    )
                }
                Spacer(Modifier.weight(1f))
                val fineStepStateDesc = stringResource(
                    if (fineStep) R.string.scanner_nudge_step_fine_state else R.string.scanner_nudge_step_coarse_state,
                )
                FilledTonalButton(
                    onClick = onToggleFineStep,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            role = Role.Switch
                            stateDescription = fineStepStateDesc
                        },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = if (fineStep) "1%" else "5%",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (!handleReadout.isNullOrBlank()) {
                Text(
                    text = handleReadout,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

@Composable
internal fun ScanCropToolPanel(
    onAutoCrop: () -> Unit,
    onFullFrame: () -> Unit,
    onSplitSpread: () -> Unit,
    nudgeExpanded: Boolean,
    onToggleNudge: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = if (compact) 4.dp else 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(
            onClick = onAutoCrop,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        ) {
            Text(
                stringResource(R.string.scanner_crop_auto),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FilledTonalButton(
            onClick = onFullFrame,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        ) {
            Text(
                stringResource(R.string.scanner_crop_full),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FilledTonalButton(
            onClick = onSplitSpread,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        ) {
            Text(
                stringResource(R.string.scanner_crop_split),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val nudgeControlsStateDesc = stringResource(
            if (nudgeExpanded) R.string.scanner_nudge_controls_open_state else R.string.scanner_nudge_controls_closed_state,
        )
        val nudgeModifier = Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .semantics {
                role = Role.Switch
                stateDescription = nudgeControlsStateDesc
            }
        if (nudgeExpanded) {
            Button(
                onClick = onToggleNudge,
                modifier = nudgeModifier,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Text(
                    stringResource(R.string.scanner_crop_nudge),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            FilledTonalButton(
                onClick = onToggleNudge,
                modifier = nudgeModifier,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Text(
                    stringResource(R.string.scanner_crop_nudge),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun ScanToolButton(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    badgeActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    val toolBadgeStateDesc = stringResource(
        if (badgeActive) R.string.scanner_tool_state_active else R.string.scanner_tool_state_default,
    )
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                this.selected = selected
                stateDescription = toolBadgeStateDesc
            }
            .clickable(role = Role.Tab, onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp),
                )
                if (badgeActive && !selected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(8.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Sanitizes a user-entered PDF scan title by stripping control characters and path separators,
 * collapsing whitespace, rejecting empty stems (such as `".pdf"`), and ensuring a `.pdf` suffix.
 */
private val SCAN_TITLE_WHITESPACE_REGEX = Regex("\\s+")

internal fun sanitizeScanPdfTitle(rawInput: String): String? {
    val cleaned = rawInput
        .map { ch ->
            when {
                ch.isISOControl() -> ' '
                ch == '/' || ch == '\\' || ch == ':' || ch == '*' || ch == '?' || ch == '"' || ch == '<' || ch == '>' || ch == '|' -> ' '
                else -> ch
            }
        }
        .joinToString("")
        .trim()
        .replace(SCAN_TITLE_WHITESPACE_REGEX, " ")
    if (cleaned.isEmpty()) return null
    val withoutExt = if (cleaned.endsWith(".pdf", ignoreCase = true)) {
        cleaned.dropLast(4).trim()
    } else {
        cleaned
    }
    val stem = withoutExt.trimStart('.').trim()
    if (stem.isEmpty()) return null
    return "$stem.pdf"
}

/**
 * Runs high-resolution native edge refinement for [quad] on [bitmap], reusing [preparedLuma]
 * when available and falling back to [NativeScannerBridge.refineQuadHighRes] if luma preparation
 * returns null.
 */
internal fun refineQuadHighResWithLumaCache(
    bitmap: Bitmap,
    quad: DocumentQuad,
    preparedLuma: NativeScannerBridge.PreparedBitmapLuma? = null,
    onLumaPrepared: ((NativeScannerBridge.PreparedBitmapLuma) -> Unit)? = null,
): DocumentQuad {
    val luma = preparedLuma ?: NativeScannerBridge.prepareBitmapLuma(bitmap)?.also {
        onLumaPrepared?.invoke(it)
    }
    return if (luma != null) {
        NativeScannerBridge.refineQuadHighResFromLuma(luma, quad)
    } else {
        NativeScannerBridge.refineQuadHighRes(bitmap, quad)
    }
}

/**
 * Resolves the Studio Auto-Crop quad from [detection], applying high-resolution native corner
 * refinement when a document was detected and falling back to [DocumentQuad.DEFAULT_INSET]
 * otherwise.
 */
internal fun resolveScanAutoCropQuad(
    rawBitmap: Bitmap,
    detection: PageDetectionResult,
    refineQuad: (Bitmap, DocumentQuad) -> DocumentQuad = { bmp, q ->
        refineQuadHighResWithLumaCache(bmp, q)
    },
): DocumentQuad = if (detection.detected) {
    refineQuad(rawBitmap, detection.quad)
} else {
    DocumentQuad.DEFAULT_INSET
}

/**
 * Renders a single page for PDF export, reusing a matching 1600px processed bitmap from
 * [pageCache] when [outputMaxLongEdge] is within [SCANNER_PREVIEW_RAW_MAX_LONG_EDGE] (never
 * recycling cached bitmaps), and falling back to full-resolution raw decode + processing
 * otherwise.
 */
internal fun renderScannedPageForExport(
    page: ScannedPageItem,
    pageCache: ScannerPageCache,
    sessionResources: ScannerSessionResources?,
    decodeMaxLongEdge: Int,
    outputMaxLongEdge: Int,
): ScannedPagePayload {
    if (outputMaxLongEdge <= SCANNER_PREVIEW_RAW_MAX_LONG_EDGE) {
        val cachedProcessed = pageCache.getProcessed(
            pageId = page.id,
            sig = page.processingSignature(),
            maxLongEdge = SCANNER_PREVIEW_RAW_MAX_LONG_EDGE,
        )
        if (cachedProcessed != null && !cachedProcessed.isRecycled) {
            return ScannedPagePayload(
                bitmap = cachedProcessed,
                encoding = page.filter.toPdfEncoding(),
                recycleAfterEmbed = false,
            )
        }
    }
    val (rawBmp, recycleRaw) = pageCache.decodeRawForExport(
        item = page,
        maxLongEdge = decodeMaxLongEdge,
    )
    return try {
        val effectiveQuad = page.effectiveQuad()
        val gridKey = "${page.id}_${effectiveQuad}_${page.rotationDeg}"
        val cachedGrid = if (page.flattenPage && page.flattenStrength > 0.02f) {
            sessionResources?.getCachedUvdocGrid(gridKey)
        } else {
            null
        }
        val outcome = NativeScannerBridge.processPage(
            rawBitmap = rawBmp,
            quad = effectiveQuad,
            rotationDeg = page.rotationDeg,
            filter = page.filter,
            cleanPage = page.cleanPage,
            cleanStrength = page.cleanStrength,
            flattenPage = page.flattenPage,
            flattenStrength = page.flattenStrength,
            removeFingers = page.removeFingers,
            maxOutputLongEdge = outputMaxLongEdge,
            cachedNeuralGrid = cachedGrid,
            neuralGridProvider = if (cachedGrid != null || sessionResources == null) {
                null
            } else {
                { preview ->
                    sessionResources.predictAndCacheUvdocGrid(gridKey, preview)
                }
            },
        )
        ScannedPagePayload(
            bitmap = outcome.bitmap,
            encoding = page.filter.toPdfEncoding(),
            recycleAfterEmbed = true,
        )
    } finally {
        if (recycleRaw && !rawBmp.isRecycled) {
            rawBmp.recycle()
        }
    }
}

internal fun computeViewfinderZoomPresets(
    minZoomRatio: Float,
    maxZoomRatio: Float,
): List<Float> = buildList {
    if (minZoomRatio <= 0.65f) {
        add(0.5f)
    }
    add(1.0f)
    if (maxZoomRatio >= 2.0f) {
        add(2.0f)
    }
}

private fun buildWarpedFlyCardBitmaps(
    src: Bitmap,
    primaryQuad: DocumentQuad?,
    spreadQuads: Pair<DocumentQuad, DocumentQuad>?,
): List<Bitmap> {
    if (spreadQuads != null) {
        val left = DocumentImageProcessor.warpPerspective(src, spreadQuads.first, maxOutputLongEdge = 480)
        val right = DocumentImageProcessor.warpPerspective(src, spreadQuads.second, maxOutputLongEdge = 480)
        return listOf(left, right)
    }
    if (primaryQuad != null && primaryQuad.isConvex() && primaryQuad.area() > 0.02f) {
        return listOf(DocumentImageProcessor.warpPerspective(src, primaryQuad, maxOutputLongEdge = 480))
    }
    return emptyList()
}

internal fun formatZoomPresetLabel(ratio: Float): String =
    if (kotlin.math.abs(ratio - ratio.toInt()) < 0.05f) {
        "${ratio.toInt()}x"
    } else {
        "${"%.1f".format(java.util.Locale.US, ratio)}x"
    }

@Composable
internal fun ViewfinderZoomPills(
    presets: List<Float>,
    currentZoomRatio: Float,
    onSelectZoom: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalMattarExtendedColors.current
    Surface(
        modifier = modifier.testTag("scanner_zoom_pills"),
        shape = CircleShape,
        color = extendedColors.mediaOverlayScrim,
        contentColor = extendedColors.onMediaOverlay,
    ) {
        Row(
            modifier = Modifier
                .selectableGroup()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val activePreset = presets.minByOrNull { kotlin.math.abs(it - currentZoomRatio) }
            presets.forEach { preset ->
                val selected = preset == activePreset
                val label = formatZoomPresetLabel(preset)
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(CircleShape)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onSelectZoom(preset) },
                        )
                        .testTag("scanner_zoom_pill_$label"),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier.sizeIn(minWidth = 40.dp, minHeight = 36.dp),
                        shape = CircleShape,
                        color = if (selected) extendedColors.onMediaOverlay else Color.Transparent,
                        contentColor = if (selected) extendedColors.mediaOverlayScrim.copy(alpha = 1f) else extendedColors.onMediaOverlay,
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
