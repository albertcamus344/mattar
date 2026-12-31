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
import androidx.camera.core.FocusMeteringAction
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
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mattar.app.BuildConfig
import com.mattar.app.R
import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.ScanExportProgress
import com.mattar.app.data.ScanExportStage
import com.mattar.app.data.ScanPdfPageSize
import com.mattar.app.data.ScanPdfQuality
import com.mattar.app.data.ScannedPagePayload
import com.mattar.app.data.ScannedPageSource
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.DelayedIndicator
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarDestructiveDialogButton
import com.mattar.app.designsystem.components.MattarDropdownMenu
import com.mattar.app.designsystem.components.MattarFilterChip
import com.mattar.app.designsystem.components.MattarOutlinedTextField
import com.mattar.app.designsystem.components.MattarProgressBar
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.designsystem.components.MattarSwitchRow
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.PredictiveBackContainer
import com.mattar.app.designsystem.components.computeEdgeAutoScrollDelta
import com.mattar.app.designsystem.components.computeViewportDragVisualOffset
import com.mattar.app.designsystem.components.findTightListSwapTarget
import com.mattar.app.designsystem.components.predictiveBackTransform
import com.mattar.app.designsystem.components.runEdgeAutoScrollLoop
import com.mattar.app.designsystem.components.springClick
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarDarkSurfaceTheme
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.features.PlainLanguageErrorMapper
import com.mattar.app.features.create.scanner.AutoScanModeButton
import com.mattar.app.features.create.scanner.AutoScanPhase
import com.mattar.app.features.create.scanner.AutoScanTracker
import com.mattar.app.features.create.scanner.CameraAfFocusMonitor
import com.mattar.app.features.create.scanner.CameraBindingCoordinator
import com.mattar.app.features.create.scanner.CapturedPageFlyOverlay
import com.mattar.app.features.create.scanner.CropHandle
import com.mattar.app.features.create.scanner.DocumentImageProcessor
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.GyroStabilityMonitor
import com.mattar.app.features.create.scanner.InteractiveQuadCropCanvas
import com.mattar.app.features.create.scanner.LitertDocumentDetector
import com.mattar.app.features.create.scanner.LitertUvdocDewarper
import com.mattar.app.features.create.scanner.LiveDetectionSnapshot
import com.mattar.app.features.create.scanner.LiveDocumentOverlayCanvas
import com.mattar.app.features.create.scanner.NativeScannerBridge
import com.mattar.app.features.create.scanner.PageDetectionResult
import com.mattar.app.features.create.scanner.ScanEditorTool
import com.mattar.app.features.create.scanner.ScanRenderQueue
import com.mattar.app.features.create.scanner.ScannerCaptureCoordinator
import com.mattar.app.features.create.scanner.ScannerCoordinateMapper
import com.mattar.app.features.create.scanner.ShutterButton
import com.mattar.app.features.create.scanner.formatCropHandleReadout
import com.mattar.app.features.create.scanner.normalizeRotationDegrees
import com.mattar.app.features.create.scanner.nudgeDocumentQuad
import com.mattar.app.features.create.scanner.rememberRotatedBitmap
import com.mattar.app.features.create.scanner.resolveCaptureQuads
import com.mattar.app.features.create.scanner.shouldAutoFlattenPage
import com.mattar.app.features.create.scanner.splitQuadAlongDisplaySpine
import com.mattar.app.model.formatFileTimestamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Size as ComposeSize

private data class ScanRenderRequest(
    val page: ScannedPageItem,
    val fullSig: Int,
)

@OptIn(ExperimentalMaterial3Api::class)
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
    onStageGalleryUri: ((android.net.Uri, File) -> Bitmap?)? = null,
    onCancelScannedPdfExport: (() -> Unit)? = null,
    initialExportOptions: ScanExportOptions = ScanExportOptions(),
    onSaveExportDefaults: ((ScanExportOptions) -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var isPermissionPermanentlyDenied by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var captureError by remember { mutableStateOf<String?>(null) }
    var cameraBindAttempt by remember { mutableIntStateOf(0) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }
    var torchEnabled by remember { mutableStateOf(false) }
    var showGrid by remember { mutableStateOf(false) }
    var autoScanEnabled by remember { mutableStateOf(true) }
    var batchMode by remember { mutableStateOf(true) }
    var isCapturing by remember { mutableStateOf(false) }
    var isImportingGallery by remember { mutableStateOf(false) }
    var galleryImportProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var galleryImportJob by remember { mutableStateOf<Job?>(null) }
    var isSavingPdf by remember { mutableStateOf(false) }
    var isCancellingExport by remember { mutableStateOf(false) }
    var activeExportSource by remember { mutableStateOf<ScannedPageSource?>(null) }
    var exportProgress by remember { mutableStateOf<ScanExportProgress?>(null) }
    var captureFlashAlpha by remember { mutableFloatStateOf(0f) }
    var sessionDefaultExportOptions by remember { mutableStateOf(initialExportOptions) }
    var exportOptions by remember { mutableStateOf(initialExportOptions) }
    var showExportOptionsDialog by remember { mutableStateOf(false) }

    val pages = remember { mutableStateListOf<ScannedPageItem>() }
    var selectedPageIndex by remember { mutableIntStateOf(0) }
    var reviewMode by remember { mutableStateOf(false) }
    var retakeTargetPageId by remember { mutableStateOf<String?>(null) }
    var viewfinderZoomRatio by remember { mutableFloatStateOf(1f) }
    var viewfinderMinZoomRatio by remember { mutableFloatStateOf(1f) }
    var viewfinderMaxZoomRatio by remember { mutableFloatStateOf(1f) }
    var isPinchZooming by remember { mutableStateOf(false) }
    var activeTool by remember { mutableStateOf(ScanEditorTool.FILTERS) }
    var compareOriginal by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    var outputTitle by remember {
        mutableStateOf("Scan ${formatFileTimestamp()}.pdf")
    }

    // Live edge-detection (LiteRT DocAligner + fallback), sensor stability, autofocus & autoscan state
    val mlDetector = remember(context) { LitertDocumentDetector(context) }
    val sessionResources = remember(context, mlDetector) {
        ScannerSessionResources(
            mlDetector = mlDetector,
            uvdocDewarper = LitertUvdocDewarper(context),
            pageCache = ScannerPageCache(context.cacheDir),
        )
    }
    val pageCache = sessionResources.pageCache
    val autoScanTracker = remember { AutoScanTracker() }
    val afMonitor = remember { CameraAfFocusMonitor() }
    val gyroMonitor = remember(context) { GyroStabilityMonitor(context) }
    val latestLiveSnapshot = remember { AtomicReference(LiveDetectionSnapshot.EMPTY) }
    val lastAnalysisMs = remember { AtomicLong(0L) }
    var previewSize by remember { mutableStateOf(IntSize.Zero) }
    val latestPreviewSize by rememberUpdatedState(previewSize)

    DisposableEffect(gyroMonitor, sessionResources) {
        gyroMonitor.start()
        onDispose {
            gyroMonitor.stop()
            sessionResources.onUiDisposed()
        }
    }
    var liveQuad by remember { mutableStateOf(DocumentQuad.DEFAULT_INSET) }
    var liveSecondaryQuad by remember { mutableStateOf<DocumentQuad?>(null) }
    var liveSpineX by remember { mutableStateOf<Float?>(null) }
    var liveDetected by remember { mutableStateOf(false) }
    var livePhase by remember { mutableStateOf(AutoScanPhase.SEARCHING) }
    var liveStability by remember { mutableFloatStateOf(0f) }
    var liveHint by remember { mutableStateOf("Position page in frame") }
    var liveIsDuplicate by remember { mutableStateOf(false) }
    var showCaptureCheckmark by remember { mutableStateOf(false) }
    var flyCardBitmaps by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    var flyCardAnimKey by remember { mutableIntStateOf(0) }
    var boundCamera by remember { mutableStateOf<androidx.camera.core.Camera?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var focusTapPoint by remember { mutableStateOf<Offset?>(null) }
    var focusTapToken by remember { mutableIntStateOf(0) }
    val pendingUserOverrides = remember { HashMap<String, PendingCaptureUserOverrides>() }

    val latestAutoScanEnabled by rememberUpdatedState(autoScanEnabled)
    val latestIsCapturing by rememberUpdatedState(isCapturing)
    val latestReviewMode by rememberUpdatedState(reviewMode)
    val isViewfinderActive = hasCameraPermission && cameraError == null && (!reviewMode || pages.isEmpty())

    LaunchedEffect(flyCardAnimKey) {
        if (flyCardAnimKey > 0) {
            delay(1100L)
            showCaptureCheckmark = false
        }
    }

    LaunchedEffect(focusTapToken) {
        if (focusTapToken > 0) {
            delay(900L)
            focusTapPoint = null
        }
    }

    LaunchedEffect(isViewfinderActive) {
        if (!isViewfinderActive) {
            previewViewRef = null
            latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
        }
    }

    LaunchedEffect(reviewMode) {
        latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
    }

    LaunchedEffect(boundCamera, torchEnabled, isViewfinderActive) {
        val cam = boundCamera ?: return@LaunchedEffect
        val targetTorch = torchEnabled && isViewfinderActive
        runCatching { cam.cameraControl.enableTorch(targetTorch) }
    }

    DisposableEffect(boundCamera) {
        val cam = boundCamera
        if (cam == null) {
            viewfinderZoomRatio = 1f
            viewfinderMinZoomRatio = 1f
            viewfinderMaxZoomRatio = 1f
            onDispose {}
        } else {
            val zoomLiveData = cam.cameraInfo.zoomState
            val initialZoom = zoomLiveData.value
            if (initialZoom != null) {
                viewfinderZoomRatio = initialZoom.zoomRatio
                viewfinderMinZoomRatio = initialZoom.minZoomRatio
                viewfinderMaxZoomRatio = initialZoom.maxZoomRatio
            }
            val observer = androidx.lifecycle.Observer<androidx.camera.core.ZoomState> { zs ->
                if (!isPinchZooming) {
                    viewfinderZoomRatio = zs.zoomRatio
                }
                viewfinderMinZoomRatio = zs.minZoomRatio
                viewfinderMaxZoomRatio = zs.maxZoomRatio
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
        val idxNow = pages.indexOfFirst { it.id == pageId }
        if (idxNow < 0) {
            if (cancelPendingIngestion) {
                captureCoordinator.cancelPage(pageId)
                pendingUserOverrides.remove(pageId)
            }
            return
        }
        val before = pages[idxNow]
        val after = transform(before)
        if (cancelPendingIngestion) {
            captureCoordinator.cancelPage(pageId)
            pendingUserOverrides.remove(pageId)
            pages[idxNow] = after.copy(
                isPendingProcessing = false,
                isPendingSplitRender = false,
            )
        } else {
            if (before.isPendingProcessing) {
                val existing = pendingUserOverrides[pageId] ?: PendingCaptureUserOverrides()
                pendingUserOverrides[pageId] = existing.recordDiff(before, after)
            }
            pages[idxNow] = after.copy(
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
                val overrides = pendingUserOverrides.remove(targetId)
                val idxNow = pages.indexOfFirst { it.id == targetId }
                if (idxNow < 0 || !pages[idxNow].isPendingProcessing) return@withContext
                val finalItem = if (overrides != null && overrides.hasAny()) {
                    overrides.applyTo(updated).copy(
                        isPendingProcessing = false,
                        isPendingSplitRender = false,
                    )
                } else if (pages[idxNow].processingSignature() == expectedSig) {
                    updated.copy(
                        isPendingProcessing = false,
                        isPendingSplitRender = false,
                    )
                } else {
                    return@withContext
                }
                pages[idxNow] = finalItem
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
                val quadsToSave = resolveCaptureQuads(detection, liveSpreadHint) { hint ->
                    refineQuadHighResWithLumaCache(
                        bitmap = preview,
                        quad = hint,
                        preparedLuma = preparedLuma,
                        onLumaPrepared = { preparedLuma = it },
                    )
                }

                val autoFlatten = shouldAutoFlattenPage(detection, liveSpreadHint)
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
                    val overrides = pendingUserOverrides.remove(pendingId)
                    val idxNow = pages.indexOfFirst { it.id == pendingId }
                    // If user deleted or explicitly overrode crop while ingestion ran, discard stale results cleanly.
                    if (idxNow < 0 || !pages[idxNow].isPendingProcessing) return@withContext
                    val mergedItems = mergePendingCaptureResults(newItems, overrides)
                    pages[idxNow] = mergedItems[0]
                    if (mergedItems.size > 1) {
                        val extras = mergedItems.drop(1)
                        pages.addAll(idxNow + 1, extras)
                        if (selectedPageIndex > idxNow) {
                            selectedPageIndex += extras.size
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
     * Inserts a pending [ScannedPageItem] with a fast decoded thumbnail into [pages] immediately,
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
        val activeRetakeId = retakeTargetPageId
        val retakeIndex = if (activeRetakeId != null) {
            pages.indexOfFirst { it.id == activeRetakeId }
        } else {
            -1
        }
        if (retakeIndex >= 0) {
            val replaced = pages[retakeIndex]
            captureCoordinator.cancelPage(replaced.id)
            pendingUserOverrides.remove(replaced.id)
            sessionResources.evictUvdocGridsForPage(replaced.id)
            pages[retakeIndex] = pendingItem
            autoScanTracker.releaseFingerprintIfUnreferenced(
                removedRawCacheKey = replaced.rawCacheKey,
                remainingRawCacheKeys = pages.map { it.rawCacheKey },
            )
            selectedPageIndex = retakeIndex
            retakeTargetPageId = null
            reviewMode = true
        } else {
            retakeTargetPageId = null
            pages.add(pendingItem)
            if (selectInsertedPage) {
                selectedPageIndex = pages.lastIndex
            }
            if (jumpToReview) {
                reviewMode = true
            } else if (showFlyAnimation) {
                showCaptureCheckmark = true
                flyCardBitmaps = resolvedFlyBitmaps
                flyCardAnimKey += 1
            }
        }

        processPendingCapture(pendingItem, preDecodedFullBitmap, recyclePreDecodedFull)
    }

    fun ingestCapturedBitmap(
        rawBitmap: Bitmap,
        jumpToReview: Boolean,
        liveSpreadHint: Pair<DocumentQuad, DocumentQuad>? = null,
        preSavedRawKey: String? = null,
        livePrimaryQuadHint: DocumentQuad? = null,
    ) {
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
        if (isCapturing || isSavingPdf || reviewMode || !hasCameraPermission || cameraError != null) {
            if (captureToken != null) {
                autoScanTracker.cancelInFlightCapture(captureToken)
            }
            return
        }
        captureError = null
        val captureReadMs = System.currentTimeMillis()
        val liveSnapshot = latestLiveSnapshot.getAndSet(LiveDetectionSnapshot.EMPTY)
        val livePrimaryQuadAtCapture = liveSnapshot.freshPrimaryQuadAt(captureReadMs)
        val liveSpreadAtCapture = liveSnapshot.freshSpreadQuadsAt(captureReadMs)
        val fingerprintAtCapture = liveSnapshot.freshFingerprintCopyAt(captureReadMs)
        val activeCaptureToken = captureToken ?: autoScanTracker.beginInFlightCapture()
        val jumpToReview = !batchMode
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        captureFlashAlpha = 0.32f
        scope.launch {
            delay(110)
            captureFlashAlpha = 0f
        }

        isCapturing = true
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
                    } catch (_: Throwable) {
                        jpegBytes = null
                    } finally {
                        image.close()
                    }
                    // Release shutter lock immediately after JPEG extraction & image.close()
                    // without waiting on background disk persistence or bitmap decoding.
                    scope.launch(NonCancellable + Dispatchers.Main.immediate) {
                        isCapturing = false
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
                                captureError = "Couldn't read the captured photo. Hold steady and try again."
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
                        captureError = "Couldn't capture page. Hold steady and try again."
                        autoScanTracker.cancelInFlightCapture(activeCaptureToken)
                        isCapturing = false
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
                            liveQuad = mappedQuad
                            liveSecondaryQuad = mappedSecondary
                            liveSpineX = mappedSpineX
                            liveDetected = snap.detected
                            livePhase = snap.phase
                            liveStability = snap.stabilityProgress
                            liveHint = snap.statusHint
                            liveIsDuplicate = snap.isDuplicatePage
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
                val pv = requireNotNull(previewViewRef) { "PreviewView unavailable" }
                val previewBuilder = Preview.Builder()
                    .setResolutionSelector(shared43ResolutionSelector)
                    .also { afMonitor.attachToPreviewBuilder(it) }
                val preview = previewBuilder.build().also {
                    it.surfaceProvider = pv.surfaceProvider
                }
                imageCapture.flashMode = flashMode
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
            galleryImportJob?.cancel()
            galleryImportJob = null
            latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
            latestCameraBindingCoordinator.releaseSession()
            boundCamera = null
            previewViewRef = null
            pendingUserOverrides.clear()
            captureCoordinator.cancelAll()
            analysisExecutor.shutdown()
            captureExecutor.shutdown()
        }
    }

    DisposableEffect(cameraBindingCoordinator, lifecycleOwner, previewViewRef, isViewfinderActive, cameraBindAttempt) {
        val pv = previewViewRef
        if (!isViewfinderActive || pv == null) {
            latestLiveSnapshot.set(LiveDetectionSnapshot.EMPTY)
            cameraBindingCoordinator.releaseSession()
            boundCamera = null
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
                        boundCamera = outcome.camera
                    }
                    CameraBindingCoordinator.BindOutcome.InactiveUnbound -> {
                        boundCamera = null
                    }
                    CameraBindingCoordinator.BindOutcome.StaleIgnored -> Unit
                    is CameraBindingCoordinator.BindOutcome.Failed -> {
                        boundCamera = null
                        cameraError = PlainLanguageErrorMapper.mapCameraBindingError(outcome.error).asString(context)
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
                boundCamera = null
                if (!isViewfinderActive) {
                    previewViewRef = null
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        isPermissionPermanentlyDenied = if (granted) {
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
                hasCameraPermission = grantedNow
                if (grantedNow) {
                    isPermissionPermanentlyDenied = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val galleryPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20),
    ) { uris ->
        val effectiveUris = if (retakeTargetPageId != null) uris.take(1) else uris
        if (effectiveUris.isNotEmpty() && !isImportingGallery && galleryImportJob?.isActive != true) {
            captureError = null
            isImportingGallery = true
            galleryImportProgress = 0 to effectiveUris.size
            galleryImportJob = scope.launch(Dispatchers.IO) {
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
                                galleryImportProgress = (index + 1) to effectiveUris.size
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
                                    galleryImportProgress = (index + 1) to effectiveUris.size
                                }
                            }
                        }
                    }
                    if (stagedCount == 0) {
                        withContext(Dispatchers.Main) {
                            if (isActive) {
                                snackbarHostState.currentSnackbarData?.dismiss()
                                snackbarHostState.showSnackbar("Couldn't load the selected images.")
                            }
                        }
                    }
                } finally {
                    withContext(NonCancellable + Dispatchers.Main) {
                        isImportingGallery = false
                        galleryImportProgress = null
                        galleryImportJob = null
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun cancelActiveExport() {
        if (!isSavingPdf || isCancellingExport) return
        isCancellingExport = true
        val externalCancel = onCancelScannedPdfExport
        if (externalCancel != null) {
            externalCancel()
        } else {
            activeExportSource?.close()
            activeExportSource = null
            exportProgress = null
            isSavingPdf = false
            isCancellingExport = false
        }
    }

    fun requestCloseScanner() {
        if (isSavingPdf) {
            cancelActiveExport()
            return
        }
        if (retakeTargetPageId != null && pages.isNotEmpty()) {
            retakeTargetPageId = null
            reviewMode = true
            return
        }
        if (pages.isNotEmpty()) {
            showDiscardDialog = true
        } else {
            onDismiss()
        }
    }

    val reducedMotion = LocalReducedMotion.current
    val closeBackEnabled = isSavingPdf || (pages.isNotEmpty() && !reviewMode)
    val closeBackProgress = remember { Animatable(0f) }
    var closeBackEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    val closeBackCancelSpec = MattarMotion.PredictiveBack.cancelSpec()
    LaunchedEffect(closeBackEnabled, isSavingPdf) {
        if ((!closeBackEnabled || isSavingPdf) && closeBackProgress.value > 0f) {
            closeBackProgress.snapTo(0f)
        }
    }
    if (reducedMotion) {
        BackHandler(enabled = closeBackEnabled) {
            if (isSavingPdf) {
                cancelActiveExport()
            } else {
                requestCloseScanner()
            }
        }
    } else {
        PredictiveBackHandler(enabled = closeBackEnabled) { progressFlow ->
            try {
                progressFlow.collect { backEvent ->
                    if (!isSavingPdf) {
                        closeBackEdge = backEvent.swipeEdge
                        closeBackProgress.snapTo(backEvent.progress.coerceIn(0f, 1f))
                    }
                }
                if (isSavingPdf) {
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

    if (showDiscardDialog) {
        DiscardScanConfirmDialog(
            pageCount = pages.size,
            onKeepScanning = { showDiscardDialog = false },
            onConfirmDiscard = {
                showDiscardDialog = false
                galleryImportJob?.cancel()
                galleryImportJob = null
                captureCoordinator.cancelAll()
                pages.clear()
                autoScanTracker.clearDuplicateGuard()
                onDismiss()
            },
        )
    }

    if (showRenameDialog) {
        val initialStem = remember(outputTitle) {
            outputTitle.replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "")
        }
        var draftName by remember(outputTitle) { mutableStateOf(initialStem) }
        val sanitizedTitle = sanitizeScanPdfTitle(draftName)
        val validationError = if (sanitizedTitle == null) "Enter a valid filename" else null

        fun commitRename() {
            val valid = sanitizedTitle ?: return
            outputTitle = valid
            showRenameDialog = false
        }

        MattarAlertDialog(
            onDismissRequest = { showRenameDialog = false },
            paneTitle = "Rename scan",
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
                TextButton(onClick = { showRenameDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    if (showExportOptionsDialog) {
        ScanExportOptionsDialog(
            options = exportOptions,
            onDismiss = { showExportOptionsDialog = false },
            onSaveAsDefault = if (onSaveExportDefaults != null) {
                { updated ->
                    sessionDefaultExportOptions = updated
                    onSaveExportDefaults(updated)
                }
            } else {
                null
            },
            onConfirm = { updated ->
                exportOptions = updated
                showExportOptionsDialog = false
            },
        )
    }

    val animatedFlashAlpha by animateFloatAsState(
        targetValue = captureFlashAlpha,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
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
        if (isSavingPdf) {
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
                    val progress = exportProgress
                    if (progress == null) {
                        Text(stringResource(R.string.scanner_saving_pdf))
                    } else {
                        Text(
                            text = progress.statusMessage(),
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
                                stringResource(
                                    R.string.scanner_pages_complete,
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
                        enabled = !isCancellingExport,
                        fillMaxWidth = false,
                        modifier = Modifier.padding(top = 8.dp),
                    ) {
                        Text(
                            stringResource(
                                if (isCancellingExport) R.string.scanner_cancelling else R.string.common_cancel,
                            ),
                        )
                    }
                }
            }
        } else if (!reviewMode || pages.isEmpty()) {
            // =========================================================================================
            // 3:4 viewfinder and live thumbnail strip camera screen
            // =========================================================================================
            MattarDarkSurfaceTheme {
                val viewfinderScheme = MaterialTheme.colorScheme
                val viewfinderExtended = LocalMattarExtendedColors.current

                fun focusCameraAt(offset: Offset) {
                    focusTapPoint = offset
                    val pv = previewViewRef
                    val cam = boundCamera
                    if (pv != null && cam != null) {
                        val pt = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                        val action = FocusMeteringAction.Builder(
                            pt,
                            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
                        )
                            .setAutoCancelDuration(3, TimeUnit.SECONDS)
                            .build()
                        runCatching { cam.cameraControl.startFocusAndMetering(action) }
                    }
                    focusTapToken += 1
                }

                fun focusCameraAtDefault() {
                    val width = previewSize.width.toFloat()
                    val height = previewSize.height.toFloat()
                    if (width <= 0f || height <= 0f) return
                    val centerNorm = if (liveDetected) {
                        val cx = (liveQuad.topLeft.x + liveQuad.topRight.x + liveQuad.bottomRight.x + liveQuad.bottomLeft.x) * 0.25f
                        val cy = (liveQuad.topLeft.y + liveQuad.topRight.y + liveQuad.bottomRight.y + liveQuad.bottomLeft.y) * 0.25f
                        Offset(cx.coerceIn(0.05f, 0.95f), cy.coerceIn(0.05f, 0.95f))
                    } else {
                        Offset(0.5f, 0.5f)
                    }
                    focusCameraAt(Offset(centerNorm.x * width, centerNorm.y * height))
                }

                var announcedHint by remember { mutableStateOf(liveHint) }
                var lastHintAnnouncementMs by remember { mutableLongStateOf(0L) }
                val displayedHint = if (showCaptureCheckmark) "Page scanned" else liveHint
                LaunchedEffect(displayedHint, showCaptureCheckmark) {
                    if (showCaptureCheckmark) {
                        announcedHint = displayedHint
                        lastHintAnnouncementMs = System.currentTimeMillis()
                    } else if (displayedHint != announcedHint) {
                        val elapsed = System.currentTimeMillis() - lastHintAnnouncementMs
                        if (elapsed < 1200L) {
                            delay(1200L - elapsed)
                        }
                        announcedHint = displayedHint
                        lastHintAnnouncementMs = System.currentTimeMillis()
                    }
                }

                val viewfinderFilmstripState = rememberLazyListState()
                LaunchedEffect(pages.size) {
                    if (pages.isNotEmpty()) {
                        viewfinderFilmstripState.animateScrollToItem(pages.lastIndex)
                    }
                }

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(viewfinderScheme.surfaceContainerLowest)
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    val isLandscape = maxWidth > maxHeight
                    val viewfinderCardShape = if (isLandscape) {
                        MaterialTheme.shapes.extraLarge.copy(
                            topStart = MaterialTheme.shapes.small.topStart,
                            bottomStart = MaterialTheme.shapes.small.bottomStart,
                        )
                    } else {
                        MaterialTheme.shapes.extraLarge.copy(
                            topStart = MaterialTheme.shapes.small.topStart,
                            topEnd = MaterialTheme.shapes.small.topEnd,
                        )
                    }

                    val viewfinderCard: @Composable (Modifier) -> Unit = { cardModifier ->
                        // Fitted 3:4 (portrait) / 4:3 (landscape) Viewfinder Card (exact 1:1 FOV with sensor)
                        Box(
                            modifier = cardModifier
                                .testTag("camera_viewfinder_card")
                                .clip(viewfinderCardShape)
                                .background(Color.Black),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (hasCameraPermission && cameraError == null) {
                                BoxWithConstraints(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val fittedPreviewSize = remember(maxWidth, maxHeight, isLandscape) {
                                        computeFittedViewfinderSize(
                                            availableWidth = maxWidth,
                                            availableHeight = maxHeight,
                                            isLandscape = isLandscape,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(fittedPreviewSize)
                                            .testTag("camera_viewfinder_preview")
                                            .onSizeChanged { previewSize = it },
                                    ) {
                                        AndroidView(
                                            modifier = Modifier.fillMaxSize(),
                                            factory = { ctx ->
                                                PreviewView(ctx).apply {
                                                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                                    scaleType = PreviewView.ScaleType.FIT_CENTER
                                                }.also { created ->
                                                    previewViewRef = created
                                                }
                                            },
                                            update = { view ->
                                                if (previewViewRef !== view) {
                                                    previewViewRef = view
                                                }
                                                imageCapture.flashMode = flashMode
                                            },
                                        )

                                        // Live detected quad(s) with theme-accent animated wash & capture checkmarks
                                        LiveDocumentOverlayCanvas(
                                            quad = liveQuad,
                                            secondaryQuad = liveSecondaryQuad,
                                            spineX = liveSpineX,
                                            detected = liveDetected,
                                            phase = livePhase,
                                            showGrid = showGrid,
                                            showCheckmark = showCaptureCheckmark || liveIsDuplicate,
                                            focusPoint = focusTapPoint,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .semantics {
                                                    contentDescription = "Camera viewfinder"
                                                    customActions = listOf(
                                                        CustomAccessibilityAction(label = "Focus camera") {
                                                            focusCameraAtDefault()
                                                            true
                                                        },
                                                    )
                                                }
                                                .pointerInput(boundCamera, previewViewRef) {
                                                    detectTapGestures { offset ->
                                                        focusCameraAt(offset)
                                                    }
                                                }
                                                .pointerInput(boundCamera, viewfinderMinZoomRatio, viewfinderMaxZoomRatio) {
                                                    awaitEachGesture {
                                                        awaitFirstDown(requireUnconsumed = false)
                                                        var gestureZoom = viewfinderZoomRatio
                                                        try {
                                                            while (true) {
                                                                val event = awaitPointerEvent()
                                                                val pressedCount = event.changes.count { it.pressed }
                                                                if (pressedCount == 0) break
                                                                if (pressedCount >= 2 && viewfinderMaxZoomRatio > viewfinderMinZoomRatio + 0.05f) {
                                                                    val zoomChange = event.calculateZoom()
                                                                    if (zoomChange != 1f) {
                                                                        if (!isPinchZooming) {
                                                                            isPinchZooming = true
                                                                            gestureZoom = viewfinderZoomRatio
                                                                        }
                                                                        val cam = boundCamera
                                                                        if (cam != null) {
                                                                            gestureZoom = (gestureZoom * zoomChange)
                                                                                .coerceIn(viewfinderMinZoomRatio, viewfinderMaxZoomRatio)
                                                                            viewfinderZoomRatio = gestureZoom
                                                                            runCatching { cam.cameraControl.setZoomRatio(gestureZoom) }
                                                                        }
                                                                        event.changes.forEach { it.consume() }
                                                                    }
                                                                }
                                                            }
                                                        } finally {
                                                            isPinchZooming = false
                                                        }
                                                    }
                                                },
                                        )

                                        // Retake banner when replacing a specific page in place
                                        val activeRetakeIdx = retakeTargetPageId?.let { targetId ->
                                            pages.indexOfFirst { it.id == targetId }.takeIf { it >= 0 }
                                        }
                                        if (activeRetakeIdx != null) {
                                            Surface(
                                                modifier = Modifier
                                                    .align(Alignment.TopCenter)
                                                    .padding(top = 62.dp)
                                                    .testTag("scanner_retake_banner"),
                                                shape = CircleShape,
                                                color = viewfinderScheme.primaryContainer.copy(alpha = 0.94f),
                                                contentColor = viewfinderScheme.onPrimaryContainer,
                                                shadowElevation = 4.dp,
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.scanner_retaking_page, activeRetakeIdx + 1),
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.SemiBold,
                                                    )
                                                    TextButton(
                                                        onClick = {
                                                            retakeTargetPageId = null
                                                            reviewMode = true
                                                        },
                                                    ) {
                                                        Text(stringResource(R.string.common_cancel))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                // Clean fallback when camera permission is denied or unavailable
                                ScannerPermissionFallback(
                                    hasCameraPermission = hasCameraPermission,
                                    isPermanentlyDenied = isPermissionPermanentlyDenied,
                                    cameraError = cameraError,
                                    onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                                    onOpenSettings = { openScannerAppSettings(context) },
                                    onRetryCamera = {
                                        cameraError = null
                                        captureError = null
                                        cameraBindAttempt += 1
                                    },
                                    onImportFromGallery = {
                                        if (!isImportingGallery && galleryImportJob?.isActive != true) {
                                            captureError = null
                                            galleryPicker.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                            )
                                        }
                                    },
                                    onSampleScan = {
                                        val bmp = generateSyntheticScanBitmap(pages.size + 1)
                                        ingestCapturedBitmap(bmp, jumpToReview = true)
                                    },
                                    showSampleScan = BuildConfig.DEBUG,
                                    modifier = Modifier.align(Alignment.Center),
                                )
                            }

                            // Soft capture flash feedback
                            if (animatedFlashAlpha > 0.01f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .alpha(animatedFlashAlpha)
                                        .background(Color.White),
                                )
                            }

                            // Captured page card(s) fly-to-filmstrip animation
                            if (flyCardBitmaps.isNotEmpty()) {
                                CapturedPageFlyOverlay(
                                    bitmaps = flyCardBitmaps,
                                    animationKey = flyCardAnimKey,
                                    onFinished = { flyCardBitmaps = emptyList() },
                                    flyToEnd = isLandscape,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }

                            // Top Viewfinder HUD: 4 primary controls (Close, Batch/Single, Flash, More)
                            var showViewfinderMoreMenu by remember { mutableStateOf(false) }
                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                                    .semantics {
                                        isTraversalGroup = true
                                        traversalIndex = 0f
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .semantics(mergeDescendants = true) {
                                            role = Role.Button
                                            contentDescription = "Close scanner"
                                        }
                                        .springClick(role = Role.Button, onClick = ::requestCloseScanner),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Surface(
                                        modifier = Modifier.size(40.dp),
                                        color = viewfinderScheme.scrim.copy(alpha = 0.56f),
                                        shape = CircleShape,
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = MaterialSymbols.Close,
                                                contentDescription = null,
                                                tint = viewfinderScheme.onSurface,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clip(CircleShape)
                                            .semantics(mergeDescendants = true) {
                                                role = Role.Switch
                                                contentDescription = "Scan mode"
                                                stateDescription = if (batchMode) "Batch" else "Single page"
                                            }
                                            .springClick(role = Role.Switch) {
                                                batchMode = !batchMode
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Surface(
                                            modifier = Modifier.height(40.dp),
                                            color = if (batchMode) {
                                                viewfinderScheme.primary.copy(alpha = 0.85f)
                                            } else {
                                                viewfinderScheme.scrim.copy(alpha = 0.56f)
                                            },
                                            shape = CircleShape,
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(
                                                    imageVector = if (batchMode) MaterialSymbols.Layers else MaterialSymbols.CropSquare,
                                                    contentDescription = null,
                                                    tint = if (batchMode) viewfinderScheme.onPrimary else viewfinderScheme.onSurface,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Text(
                                                    text = stringResource(
                                                        if (batchMode) R.string.scanner_mode_batch else R.string.scanner_mode_single,
                                                    ),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (batchMode) viewfinderScheme.onPrimary else viewfinderScheme.onSurface,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }

                                    val flashStateLabel = when (flashMode) {
                                        ImageCapture.FLASH_MODE_ON -> "On"
                                        ImageCapture.FLASH_MODE_OFF -> "Off"
                                        else -> "Auto"
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .semantics(mergeDescendants = true) {
                                                role = Role.Button
                                                contentDescription = "Flash mode"
                                                stateDescription = flashStateLabel
                                            }
                                            .springClick(role = Role.Button) {
                                                flashMode = when (flashMode) {
                                                    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                                                    ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                                                    else -> ImageCapture.FLASH_MODE_AUTO
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Surface(
                                            modifier = Modifier.size(40.dp),
                                            color = viewfinderScheme.scrim.copy(alpha = 0.56f),
                                            shape = CircleShape,
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                val icon = when (flashMode) {
                                                    ImageCapture.FLASH_MODE_ON -> MaterialSymbols.FlashOn
                                                    ImageCapture.FLASH_MODE_OFF -> MaterialSymbols.FlashOff
                                                    else -> MaterialSymbols.FlashAuto
                                                }
                                                Icon(
                                                    icon,
                                                    contentDescription = null,
                                                    tint = viewfinderScheme.onSurface,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
                                        }
                                    }

                                    Box {
                                        val hasActiveSecondaryOption = torchEnabled || showGrid
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(CircleShape)
                                                .testTag("scanner_more_options_button")
                                                .semantics(mergeDescendants = true) {
                                                    role = Role.Button
                                                    contentDescription = "More camera options"
                                                }
                                                .springClick(role = Role.Button) { showViewfinderMoreMenu = true },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Surface(
                                                modifier = Modifier.size(40.dp),
                                                color = if (hasActiveSecondaryOption) {
                                                    viewfinderScheme.primary.copy(alpha = 0.85f)
                                                } else {
                                                    viewfinderScheme.scrim.copy(alpha = 0.56f)
                                                },
                                                shape = CircleShape,
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(
                                                        imageVector = MaterialSymbols.MoreVert,
                                                        contentDescription = null,
                                                        tint = if (hasActiveSecondaryOption) {
                                                            viewfinderScheme.onPrimary
                                                        } else {
                                                            viewfinderScheme.onSurface
                                                        },
                                                        modifier = Modifier.size(20.dp),
                                                    )
                                                }
                                            }
                                        }

                                        MattarDropdownMenu(
                                            expanded = showViewfinderMoreMenu,
                                            onDismissRequest = { showViewfinderMoreMenu = false },
                                            modifier = Modifier.widthIn(min = 216.dp),
                                        ) {
                                            if (hasCameraPermission && cameraError == null) {
                                                DropdownMenuItem(
                                                    leadingIcon = {
                                                        Icon(
                                                            imageVector = MaterialSymbols.FitScreen,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(20.dp),
                                                        )
                                                    },
                                                    text = { Text(stringResource(R.string.scanner_focus_camera)) },
                                                    onClick = {
                                                        showViewfinderMoreMenu = false
                                                        focusCameraAtDefault()
                                                    },
                                                )
                                                if (boundCamera?.cameraInfo?.hasFlashUnit() == true) {
                                                    DropdownMenuItem(
                                                        leadingIcon = {
                                                            Icon(
                                                                imageVector = MaterialSymbols.LightMode,
                                                                contentDescription = null,
                                                                modifier = Modifier.size(20.dp),
                                                            )
                                                        },
                                                        text = {
                                                            Text(
                                                                stringResource(
                                                                    if (torchEnabled) R.string.scanner_torch_on else R.string.scanner_torch_off,
                                                                ),
                                                            )
                                                        },
                                                        onClick = {
                                                            torchEnabled = !torchEnabled
                                                            showViewfinderMoreMenu = false
                                                        },
                                                    )
                                                }
                                            }
                                            DropdownMenuItem(
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = MaterialSymbols.GridOn,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(20.dp),
                                                    )
                                                },
                                                text = {
                                                    Text(
                                                        stringResource(
                                                            if (showGrid) R.string.scanner_grid_on else R.string.scanner_grid_off,
                                                        ),
                                                    )
                                                },
                                                onClick = {
                                                    showGrid = !showGrid
                                                    showViewfinderMoreMenu = false
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            // Gallery import progress banner
                            if (isImportingGallery) {
                                Surface(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                    shape = CircleShape,
                                    color = viewfinderScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        MiniLoader(
                                            size = 20.dp,
                                            primaryColor = viewfinderScheme.primary,
                                            containerColor = viewfinderScheme.primaryContainer,
                                        )
                                        val importProgress = galleryImportProgress
                                        val importLabel = if (importProgress != null && importProgress.second > 1) {
                                            "Importing photos (${importProgress.first} of ${importProgress.second})…"
                                        } else {
                                            "Importing photos…"
                                        }
                                        Text(
                                            text = importLabel,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Medium,
                                            color = viewfinderScheme.onSurface,
                                        )
                                    }
                                }
                            }

                            // Bottom-center status stack: zoom pills + inline capture error recovery banner + dark frosted status pill
                            val zoomPresets = remember(viewfinderMinZoomRatio, viewfinderMaxZoomRatio) {
                                computeViewfinderZoomPresets(viewfinderMinZoomRatio, viewfinderMaxZoomRatio)
                            }
                            Column(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = if (isLandscape) 8.dp else 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (hasCameraPermission && cameraError == null && zoomPresets.size > 1) {
                                    ViewfinderZoomPills(
                                        presets = zoomPresets,
                                        currentZoomRatio = viewfinderZoomRatio,
                                        onSelectZoom = { target ->
                                            val clamped = target.coerceIn(viewfinderMinZoomRatio, viewfinderMaxZoomRatio)
                                            viewfinderZoomRatio = clamped
                                            runCatching { boundCamera?.cameraControl?.setZoomRatio(clamped) }
                                        },
                                    )
                                }

                                val activeCaptureError = captureError
                                if (activeCaptureError != null) {
                                    ScannerCaptureErrorBanner(
                                        message = activeCaptureError,
                                        onRetry = {
                                            captureError = null
                                            if (hasCameraPermission && cameraError == null) {
                                                triggerCapture()
                                            } else {
                                                cameraError = null
                                                cameraBindAttempt += 1
                                            }
                                        },
                                        onDismiss = { captureError = null },
                                    )
                                }

                                if (hasCameraPermission && cameraError == null) {
                                    Surface(
                                        modifier = Modifier.semantics(mergeDescendants = true) {
                                            liveRegion = LiveRegionMode.Polite
                                            contentDescription = announcedHint
                                        },
                                        shape = CircleShape,
                                        color = viewfinderScheme.surfaceContainerHigh.copy(alpha = 0.86f),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (liveIsDuplicate || showCaptureCheckmark) MaterialSymbols.Check else MaterialSymbols.DocumentScanner,
                                                contentDescription = null,
                                                tint = if (liveIsDuplicate || showCaptureCheckmark) {
                                                    viewfinderExtended.success
                                                } else {
                                                    viewfinderScheme.onSurface.copy(alpha = 0.90f)
                                                },
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = displayedHint,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Medium,
                                                color = viewfinderScheme.onSurface,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val importScanControl: @Composable () -> Unit = {
                        // Document Scan Gallery Import (edge detection + Studio filter pipeline)
                        Column(
                            modifier = Modifier
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = "Import photos as scanned document pages"
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Surface(
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(CircleShape)
                                    .springClick(
                                        enabled = !isImportingGallery && galleryImportJob?.isActive != true,
                                        role = Role.Button,
                                    ) {
                                        if (!isImportingGallery && galleryImportJob?.isActive != true) {
                                            captureError = null
                                            galleryPicker.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                            )
                                        }
                                    },
                                shape = CircleShape,
                                color = viewfinderScheme.primaryContainer,
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        MaterialSymbols.PhotoLibrary,
                                        contentDescription = null,
                                        tint = viewfinderScheme.onPrimaryContainer,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.scanner_import_scan),
                                style = MaterialTheme.typography.labelSmall,
                                color = viewfinderScheme.onSurface.copy(alpha = 0.88f),
                                maxLines = 1,
                            )
                        }
                    }

                    val shutterControl: @Composable () -> Unit = {
                        ShutterButton(
                            isCapturing = isCapturing,
                            autoScanProgress = liveStability,
                            autoScanActive = autoScanEnabled && liveDetected && !liveIsDuplicate,
                            onClick = { triggerCapture() },
                            enabled = hasCameraPermission && cameraError == null && !isCapturing,
                        )
                    }

                    val autoScanControl: @Composable () -> Unit = {
                        AutoScanModeButton(
                            autoEnabled = autoScanEnabled,
                            isLockingOn = liveDetected && !liveIsDuplicate,
                            onClick = {
                                autoScanEnabled = !autoScanEnabled
                                autoScanTracker.reset()
                            },
                        )
                    }

                    val reviewPagesButton: @Composable () -> Unit = {
                        Surface(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = "Review ${pages.size} scanned pages"
                                }
                                .springClick(role = Role.Button) {
                                    selectedPageIndex = pages.lastIndex
                                    reviewMode = true
                                },
                            shape = CircleShape,
                            color = viewfinderScheme.primaryContainer,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = MaterialSymbols.ArrowForward,
                                    contentDescription = null,
                                    tint = viewfinderScheme.onPrimaryContainer,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }

                    val viewfinderThumbItem: @Composable (Int, ScannedPageItem) -> Unit = { idx, item ->
                        Box(
                            modifier = Modifier
                                .size(width = 48.dp, height = 56.dp)
                                .clip(MaterialTheme.shapes.extraSmall)
                                .border(
                                    width = if (idx == pages.lastIndex) 2.dp else 1.dp,
                                    color = if (idx == pages.lastIndex) {
                                        viewfinderScheme.primary
                                    } else {
                                        viewfinderScheme.outlineVariant
                                    },
                                    shape = MaterialTheme.shapes.extraSmall,
                                )
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = "Review page ${idx + 1}"
                                }
                                .springClick(role = Role.Button) {
                                    selectedPageIndex = idx
                                    reviewMode = true
                                },
                        ) {
                            val vfThumb = item.displayThumbnail()
                            val vfImageBmp = remember(vfThumb) {
                                if (!vfThumb.isRecycled) vfThumb.asImageBitmap() else null
                            }
                            if (vfImageBmp != null) {
                                Image(
                                    bitmap = vfImageBmp,
                                    contentDescription = null,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                            Surface(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 2.dp),
                                shape = CircleShape,
                                color = viewfinderScheme.scrim.copy(alpha = 0.72f),
                            ) {
                                Text(
                                    text = "${idx + 1}",
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = viewfinderScheme.onSurface,
                                )
                            }
                        }
                    }

                    if (isLandscape) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("camera_landscape_layout"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            viewfinderCard(
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
                            )

                            // TRAILING CAMERA CONTROL RAIL (Live Thumbnail Strip + Auto · Shutter · Import)
                            Row(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                                    .testTag("camera_control_dock")
                                    .semantics {
                                        isTraversalGroup = true
                                        traversalIndex = 1f
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                AnimatedVisibility(visible = pages.isNotEmpty()) {
                                    Column(
                                        modifier = Modifier
                                            .width(56.dp)
                                            .fillMaxHeight(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        LazyColumn(
                                            state = viewfinderFilmstripState,
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            contentPadding = PaddingValues(vertical = 2.dp),
                                        ) {
                                            itemsIndexed(pages, key = { _, p -> p.id }) { idx, item ->
                                                viewfinderThumbItem(idx, item)
                                            }
                                        }
                                        reviewPagesButton()
                                    }
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .verticalScroll(rememberScrollState()),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    autoScanControl()
                                    shutterControl()
                                    importScanControl()
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            viewfinderCard(
                                Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(horizontal = 4.dp),
                            )

                            // BOTTOM CAMERA CONTROL DOCK (Gallery · Shutter · Auto Toggle + Live Thumbnail Strip)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 14.dp)
                                    .testTag("camera_control_dock")
                                    .semantics {
                                        isTraversalGroup = true
                                        traversalIndex = 1f
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    importScanControl()
                                    shutterControl()
                                    autoScanControl()
                                }

                                // Live Scanned Pages Thumbnail Strip + Next (->) Button
                                AnimatedVisibility(visible = pages.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        LazyRow(
                                            state = viewfinderFilmstripState,
                                            modifier = Modifier.weight(1f),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            contentPadding = PaddingValues(horizontal = 2.dp),
                                        ) {
                                            itemsIndexed(pages, key = { _, p -> p.id }) { idx, item ->
                                                viewfinderThumbItem(idx, item)
                                            }
                                        }
                                        reviewPagesButton()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // =========================================================================================
            // Scan review and enhancement screen
            // =========================================================================================
            val currentIdx = selectedPageIndex.coerceIn(0, pages.lastIndex)
            val currentPage = pages[currentIdx]

            val currentSig = currentPage.processingSignature()
            var processedBitmap by remember(currentPage.id) {
                mutableStateOf(pageCache.getProcessedMemOnly(currentPage.id, currentSig))
            }
            var rawForCropOrCompare by remember(currentPage.id) { mutableStateOf<Bitmap?>(null) }
            var holdCompareOriginal by remember(currentPage.id) { mutableStateOf(false) }
            var holdCompareJob by remember(currentPage.id) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
            val isComparingOriginal = compareOriginal || holdCompareOriginal
            var fingerReport by remember(currentPage.id) { mutableStateOf(currentPage.cachedFingerReport) }
            var dewarpApplied by remember(currentPage.id) { mutableStateOf(currentPage.cachedDewarpApplied) }
            var isProcessingPreview by remember { mutableStateOf(false) }

            // Load raw image lazily ONLY when user enters Crop mode or holds/toggles Compare Original
            LaunchedEffect(currentPage.id, activeTool, isComparingOriginal) {
                val existingRaw = rawForCropOrCompare
                if ((activeTool == ScanEditorTool.CROP || isComparingOriginal) && (existingRaw == null || existingRaw.isRecycled)) {
                    rawForCropOrCompare = withContext(Dispatchers.IO) { pageCache.getRaw(currentPage) }
                }
            }

            var selectedCropHandle by remember(currentPage.id) { mutableStateOf(CropHandle.TOP_LEFT) }
            var fineCropNudge by remember { mutableStateOf(false) }
            var showCropNudgePopover by remember { mutableStateOf(false) }
            var cropNudgeLoupePulse by remember { mutableIntStateOf(0) }
            var isCropPopoverNudging by remember { mutableStateOf(false) }

            LaunchedEffect(activeTool, reviewMode) {
                if (activeTool != ScanEditorTool.CROP || !reviewMode) {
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
            val popoverBackEnabled = showCropNudgePopover && !isSavingPdf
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
            val latestActiveTool by rememberUpdatedState(activeTool)
            val latestCurrentPagePending by rememberUpdatedState(currentPage.isPendingProcessing)

            // Route queue callbacks through rememberUpdatedState so switching pages updates the
            // active page's remember(currentPage.id) state holders rather than the first page's.
            val latestOnRenderResult by rememberUpdatedState<
                (ScanRenderRequest, Pair<ScannedPageItem, Bitmap>, Boolean) -> Unit,
            >(
                { req, (updatedItem, newBmp), hasMorePending ->
                    val idxNow = pages.indexOfFirst { it.id == req.page.id }
                    if (idxNow >= 0 && pages[idxNow].processingSignature() == req.fullSig) {
                        pages[idxNow] = pages[idxNow].copy(
                            rawBitmap = updatedItem.rawBitmap,
                            thumbnailBitmap = updatedItem.thumbnailBitmap,
                            processedSignature = req.fullSig,
                            cachedFingerReport = updatedItem.cachedFingerReport,
                            cachedDewarpApplied = updatedItem.cachedDewarpApplied,
                        )
                    }
                    if (
                        latestCurrentPageId == req.page.id &&
                        latestCurrentSig == req.fullSig &&
                        latestActiveTool != ScanEditorTool.CROP
                    ) {
                        processedBitmap = newBmp
                        fingerReport = updatedItem.cachedFingerReport
                        dewarpApplied = updatedItem.cachedDewarpApplied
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

            LaunchedEffect(currentPage.id, currentSig, currentPage.isPendingProcessing, activeTool) {
                if (activeTool == ScanEditorTool.CROP) {
                    studioRenderQueue.cancelPending()
                    isProcessingPreview = false
                    return@LaunchedEffect
                }
                if (currentPage.isPendingProcessing) {
                    // Background capture ingestion is still running for this page: display the fast
                    // preview thumbnail immediately and swap in the processed bitmap once ingestion completes.
                    studioRenderQueue.cancelPending()
                    processedBitmap = null
                    isProcessingPreview = true
                    return@LaunchedEffect
                }
                // Fast path 1: instant 0 ms hit from in-memory LRU cache
                val memHit = pageCache.getProcessedMemOnly(currentPage.id, currentSig)
                if (memHit != null) {
                    studioRenderQueue.cancelPending()
                    processedBitmap = memHit
                    fingerReport = currentPage.cachedFingerReport
                    dewarpApplied = currentPage.cachedDewarpApplied
                    isProcessingPreview = false
                    return@LaunchedEffect
                }
                // Fast path 2: ~20 ms load from disk cache (still ZERO reprocessing!)
                val diskHit = withContext(Dispatchers.IO) { pageCache.getProcessed(currentPage.id, currentSig) }
                if (diskHit != null) {
                    studioRenderQueue.cancelPending()
                    processedBitmap = diskHit
                    fingerReport = currentPage.cachedFingerReport
                    dewarpApplied = currentPage.cachedDewarpApplied
                    isProcessingPreview = false
                    return@LaunchedEffect
                }
                // Single-flight queue: coalesce rapid slider/filter ticks and run at most one native job at a time
                isProcessingPreview = true
                studioRenderQueue.submit(
                    request = ScanRenderRequest(page = currentPage, fullSig = currentSig),
                    debounce = processedBitmap != null,
                )
            }

            fun exitStudioToCamera(retakePageId: String? = null) {
                retakeTargetPageId = retakePageId
                reviewMode = false
                compareOriginal = false
                activeTool = ScanEditorTool.FILTERS
            }

            PredictiveBackContainer(
                enabled = !isSavingPdf && !showCropNudgePopover,
                onBack = {
                    if (!isSavingPdf) {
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
                        val showBottomFilmstrip = activeTool != ScanEditorTool.CROP && !isCompactLandscape
                        val showLeadingPageStrip = activeTool != ScanEditorTool.CROP && isCompactLandscape
                        val studioFilmstripState = rememberLazyListState()
                        val onSelectReviewPage: (Int) -> Unit = { idx ->
                            selectedPageIndex = idx
                            compareOriginal = false
                        }
                        val onSwapReviewPage: (Int, Int) -> Unit = { fromIdx, toIdx ->
                            if (fromIdx in pages.indices && toIdx in pages.indices && fromIdx != toIdx) {
                                val moved = pages.removeAt(fromIdx)
                                pages.add(toIdx, moved)
                                selectedPageIndex = toIdx
                            }
                        }
                        val onAddReviewPage: () -> Unit = {
                            exitStudioToCamera()
                        }
                        val onRetakeReviewPage: () -> Unit = {
                            if (currentIdx in pages.indices) {
                                exitStudioToCamera(retakePageId = pages[currentIdx].id)
                            }
                        }
                        val onDeleteReviewPage: () -> Unit = {
                            val removedIndex = currentIdx
                            val removedPage = pages[removedIndex]
                            val wasPending = removedPage.isPendingProcessing
                            val wasSinglePageInStudio = reviewMode && pages.size == 1
                            captureCoordinator.cancelPage(removedPage.id)
                            val removedOverrides = pendingUserOverrides.remove(removedPage.id)
                            sessionResources.evictUvdocGridsForPage(removedPage.id)
                            pages.removeAt(removedIndex)
                            val removedRawKey = removedPage.rawCacheKey
                            val removedFingerprint = autoScanTracker.releaseFingerprintIfUnreferenced(
                                removedRawCacheKey = removedRawKey,
                                remainingRawCacheKeys = pages.map { it.rawCacheKey },
                            )
                            compareOriginal = false
                            selectedPageIndex = removedIndex
                                .coerceAtMost(pages.lastIndex)
                                .coerceAtLeast(0)
                            if (pages.isEmpty()) {
                                exitStudioToCamera()
                            }
                            scope.launch {
                                snackbarHostState.currentSnackbarData?.dismiss()
                                val result = snackbarHostState.showSnackbar(
                                    message = "Page ${removedIndex + 1} deleted",
                                    actionLabel = "Undo",
                                    duration = SnackbarDuration.Short,
                                )
                                if (result == SnackbarResult.ActionPerformed && !isSavingPdf) {
                                    val restoreIndex = removedIndex.coerceIn(0, pages.size)
                                    val shouldStayInStudio = reviewMode || (wasSinglePageInStudio && pages.isEmpty())
                                    pages.add(restoreIndex, removedPage)
                                    if (removedRawKey != null && removedFingerprint != null) {
                                        autoScanTracker.commitCapturedFingerprint(
                                            pageKey = removedRawKey,
                                            fp = removedFingerprint,
                                            lockCurrentScene = false,
                                        )
                                    }
                                    selectedPageIndex = restoreIndex
                                    if (shouldStayInStudio) {
                                        reviewMode = true
                                    }
                                    if (wasPending) {
                                        if (removedOverrides != null) {
                                            pendingUserOverrides[removedPage.id] = removedOverrides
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
                        } else if (activeTool == ScanEditorTool.CROP) {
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
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .springClick(enabled = !isSavingPdf) {
                                            exitStudioToCamera()
                                        },
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    shape = CircleShape,
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            MaterialSymbols.ArrowBack,
                                            contentDescription = "Back to camera",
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
                                        .clickable { showRenameDialog = true }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = outputTitle.removeSuffix(".pdf"),
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            MaterialSymbols.Edit,
                                            contentDescription = "Rename scan",
                                            modifier = Modifier.size(14.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    val importProgress = galleryImportProgress
                                    val studioSubtitle = if (isImportingGallery) {
                                        if (importProgress != null && importProgress.second > 1) {
                                            "Importing photos (${importProgress.first} of ${importProgress.second})…"
                                        } else {
                                            "Importing photos…"
                                        }
                                    } else {
                                        "${currentIdx + 1} / ${pages.size} · ${currentPage.filter.label}"
                                    }
                                    Text(
                                        text = studioSubtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }

                                val hasCustomExportOptions = exportOptions != sessionDefaultExportOptions
                                Surface(
                                    modifier = Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .semantics(mergeDescendants = true) {
                                            role = Role.Button
                                            contentDescription = "PDF export settings"
                                            if (hasCustomExportOptions) {
                                                stateDescription = "Custom export settings active"
                                            }
                                        }
                                        .clickable(
                                            enabled = !isSavingPdf,
                                            role = Role.Button,
                                            onClick = { showExportOptionsDialog = true },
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

                                // Save PDF primary CTA pill
                                Button(
                                    onClick = {
                                        if (isSavingPdf || isCapturing || isImportingGallery || pages.isEmpty()) return@Button
                                        exportProgress = null
                                        isSavingPdf = true
                                        snackbarHostState.currentSnackbarData?.dismiss()
                                        val title = sanitizeScanPdfTitle(outputTitle) ?: "Scanned Document.pdf"
                                        val optionsSnapshot = exportOptions
                                        scope.launch {
                                            captureCoordinator.awaitAllPending()
                                            val snapshotPages = pages.toList()
                                            if (snapshotPages.isEmpty()) {
                                                isSavingPdf = false
                                                return@launch
                                            }
                                            val exportLease = sessionResources.tryBeginExport() ?: run {
                                                isSavingPdf = false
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
                                            activeExportSource = exportSource
                                            isCancellingExport = false
                                            val onSaveComplete: (Boolean) -> Unit = { saved ->
                                                val cancelled = isCancellingExport
                                                activeExportSource = null
                                                exportProgress = null
                                                isSavingPdf = false
                                                isCancellingExport = false
                                                if (saved) {
                                                    onDismiss()
                                                } else {
                                                    exportSource.close()
                                                    if (!cancelled) {
                                                        scope.launch {
                                                            snackbarHostState.currentSnackbarData?.dismiss()
                                                            snackbarHostState.showSnackbar("Couldn't save PDF. Please try again.")
                                                        }
                                                    }
                                                }
                                            }
                                            val onExportProgress: (ScanExportProgress) -> Unit = { progress ->
                                                scope.launch(Dispatchers.Main.immediate) {
                                                    if (isSavingPdf && !isCancellingExport) {
                                                        exportProgress = progress
                                                    }
                                                }
                                            }
                                            try {
                                                val saveWithProgress = onSaveScannedPdfWithProgress
                                                val saveWithOptions = onSaveScannedPdfWithOptions
                                                if (saveWithProgress != null) {
                                                    saveWithProgress(exportSource, title, optionsSnapshot, onExportProgress, onSaveComplete)
                                                } else if (saveWithOptions != null) {
                                                    saveWithOptions(exportSource, title, optionsSnapshot, onSaveComplete)
                                                } else {
                                                    onSaveScannedPdf(exportSource, title, onSaveComplete)
                                                }
                                            } catch (t: Throwable) {
                                                val cancelled = isCancellingExport
                                                exportSource.close()
                                                activeExportSource = null
                                                exportProgress = null
                                                isSavingPdf = false
                                                isCancellingExport = false
                                                if (t is kotlinx.coroutines.CancellationException) throw t
                                                if (!cancelled) {
                                                    snackbarHostState.showSnackbar("Couldn't save PDF. Please try again.")
                                                }
                                            }
                                        }
                                    },
                                    enabled = !isCapturing && !isImportingGallery,
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(MaterialSymbols.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.scanner_save_pdf), fontWeight = FontWeight.Bold)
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
                                        pages = pages,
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
                                        activeTool == ScanEditorTool.CROP -> 0.dp
                                        isCompactHeight -> 4.dp
                                        else -> 10.dp
                                    }
                                    val stageHorizontalPadding = if (showLeadingPageStrip) 8.dp else 16.dp
                                    if (activeTool != ScanEditorTool.CROP) {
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
                                                        dewarpApplied = dewarpApplied,
                                                        fingersDetected = fingerReport.fingersDetected,
                                                    )
                                                },
                                                compareOriginal = isComparingOriginal,
                                                onToggleCompare = {
                                                    holdCompareJob?.cancel()
                                                    holdCompareJob = null
                                                    holdCompareOriginal = false
                                                    compareOriginal = !compareOriginal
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
                                        if (activeTool == ScanEditorTool.CROP) {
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
                                                        contentDescription = "Scanned page preview",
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
                                            pages = pages,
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
                                        compareOriginal = false
                                        for (i in pages.indices) {
                                            val before = pages[i]
                                            val after = transform(before)
                                            if (after.processingSignature() == before.processingSignature()) continue
                                            pages[i] = after
                                            if (after.isPendingProcessing) {
                                                val existing = pendingUserOverrides[after.id] ?: PendingCaptureUserOverrides()
                                                pendingUserOverrides[after.id] = updateOverrides(existing)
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
                                                            val idxNow = pages.indexOfFirst { it.id == after.id }
                                                            if (idxNow >= 0 && pages[idxNow].processingSignature() == expectedSig) {
                                                                pages[idxNow] = pages[idxNow].copy(
                                                                    thumbnailBitmap = updated.thumbnailBitmap,
                                                                    processedSignature = expectedSig,
                                                                    cachedFingerReport = updated.cachedFingerReport,
                                                                    cachedDewarpApplied = updated.cachedDewarpApplied,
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
                                        AnimatedContent(
                                            targetState = activeTool,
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
                                                            if (pages.size > 1) {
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
                                                                        compareOriginal = false
                                                                        updatePageById(currentPage.id) { it.copy(filter = preset) }
                                                                    },
                                                                    label = preset.label,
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
                                                            pendingUserOverrides.remove(targetPage.id)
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
                                                                    val idxNow = pages.indexOfFirst { it.id == targetPage.id }
                                                                    if (idxNow >= 0 &&
                                                                        pages[idxNow].quad == expectedQuad &&
                                                                        pages[idxNow].rotationDeg == expectedRot
                                                                    ) {
                                                                        pages[idxNow] = pages[idxNow].copy(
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
                                                            pendingUserOverrides.remove(currentPage.id)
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
                                                            pages[currentIdx] = leftItem
                                                            pages.add(currentIdx + 1, rightItem)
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
                                                                title = "Page cleaning",
                                                                subtitle = "Balances lighting and whitens paper",
                                                                checked = currentPage.cleanPage,
                                                                onCheckedChange = { enabled ->
                                                                    compareOriginal = false
                                                                    updatePageById(currentPage.id) { it.copy(cleanPage = enabled) }
                                                                },
                                                                modifier = Modifier.weight(1f),
                                                                titleStyle = MaterialTheme.typography.labelLarge,
                                                                titleFontWeight = FontWeight.SemiBold,
                                                                contentPadding = PaddingValues(vertical = 2.dp),
                                                            )
                                                            if (pages.size > 1) {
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
                                                                        compareOriginal = false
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
                                                                title = "Page flattening",
                                                                subtitle = if (currentPage.flattenPage && !dewarpApplied) {
                                                                    "Page is already flat"
                                                                } else {
                                                                    "Straightens curved pages and text lines"
                                                                },
                                                                checked = currentPage.flattenPage,
                                                                onCheckedChange = { enabled ->
                                                                    compareOriginal = false
                                                                    updatePageById(currentPage.id) { it.copy(flattenPage = enabled) }
                                                                },
                                                                modifier = Modifier.weight(1f),
                                                                titleStyle = MaterialTheme.typography.labelLarge,
                                                                titleFontWeight = FontWeight.SemiBold,
                                                                contentPadding = PaddingValues(vertical = 2.dp),
                                                            )
                                                            if (pages.size > 1) {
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
                                                                        compareOriginal = false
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
                                                                title = "Remove edge fingers",
                                                                subtitle = when {
                                                                    !currentPage.removeFingers -> "Disabled for this page"
                                                                    fingerReport.fingersDetected -> "Edge fingers removed"
                                                                    else -> null
                                                                },
                                                                subtitleColor = if (currentPage.removeFingers && fingerReport.fingersDetected) {
                                                                    LocalMattarExtendedColors.current.success
                                                                } else {
                                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                                },
                                                                checked = currentPage.removeFingers,
                                                                onCheckedChange = { enabled ->
                                                                    compareOriginal = false
                                                                    updatePageById(currentPage.id) { it.copy(removeFingers = enabled) }
                                                                },
                                                                modifier = Modifier.weight(1f),
                                                                titleStyle = MaterialTheme.typography.labelLarge,
                                                                titleFontWeight = FontWeight.SemiBold,
                                                                contentPadding = PaddingValues(vertical = 2.dp),
                                                            )
                                                            if (pages.size > 1) {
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
                                        activeTool = activeTool,
                                        isVertical = true,
                                        isCompactHeight = isCompactHeight,
                                        onSelectTool = { tool ->
                                            if (tool == ScanEditorTool.CROP) {
                                                compareOriginal = false
                                            }
                                            activeTool = tool
                                        },
                                    )
                                }
                            }

                            // BOTTOM TOOL NAVIGATION RAIL (portrait / non-compact)
                            if (!isCompactLandscape) {
                                Spacer(Modifier.height(sectionSpacerDp))
                                StudioToolRail(
                                    currentPage = currentPage,
                                    activeTool = activeTool,
                                    isVertical = false,
                                    isCompactHeight = isCompactHeight,
                                    onSelectTool = { tool ->
                                        if (tool == ScanEditorTool.CROP) {
                                            compareOriginal = false
                                        }
                                        activeTool = tool
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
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

internal fun buildScanStatusBadgeLabel(
    page: ScannedPageItem,
    dewarpApplied: Boolean,
    fingersDetected: Boolean,
): String? {
    return when {
        page.cleanPage || (page.flattenPage && dewarpApplied) || (page.removeFingers && fingersDetected) -> "Enhanced"
        page.autoCropConfidence >= 0.40f -> "Auto-cropped"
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
        paneTitle = "Discard scan",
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
                label = "Discard",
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
                    contentDescription = "Dismiss error",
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
    cameraError: String? = null,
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
        !cameraError.isNullOrBlank() ->
            PlainLanguageErrorMapper.mapCameraFallbackMessage(hasCameraError = true).asString()
        else ->
            PlainLanguageErrorMapper.mapCameraFallbackMessage(hasCameraError = false).asString()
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
                        MaterialSymbols.AutoAwesome,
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
                enter = fadeIn(),
                exit = fadeOut(),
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
                            contentDescription = "Rotate left 90 degrees",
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
                            contentDescription = "Rotate right 90 degrees",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .semantics(mergeDescendants = true) {
                    role = Role.Switch
                    contentDescription = "Compare original"
                    stateDescription = if (compareOriginal) "Showing original" else "Showing enhanced"
                }
                .springClick(role = Role.Switch, onClick = onToggleCompare),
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
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val dragScope = rememberCoroutineScope()
    val settleSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val latestSettleSpec by rememberUpdatedState(settleSpec)
    val edgeMarginPx = with(density) { 36.dp.toPx() }
    val maxAutoScrollPx = with(density) { 10.dp.toPx() }
    var draggedPageId by remember { mutableStateOf<String?>(null) }
    var dragVisualOrigin by remember { mutableFloatStateOf(0f) }
    var settlingPageId by remember { mutableStateOf<String?>(null) }
    val settleOffset = remember { Animatable(0f) }
    val latestPages by rememberUpdatedState(pages)
    val latestOnSwapPage by rememberUpdatedState(onSwapPage)

    val activePageId = pages.getOrNull(currentIdx)?.id
    LaunchedEffect(currentIdx, pages.size, activePageId, draggedPageId) {
        if (draggedPageId == null && currentIdx in pages.indices) {
            listState.animateScrollToItem(currentIdx)
        }
    }

    fun evaluateSwap(activeId: String) {
        val snapshot = latestPages
        val curIdx = snapshot.indexOfFirst { it.id == activeId }
        if (curIdx < 0) return
        val visible = listState.layoutInfo.visibleItemsInfo
        // Wait for layout to settle on curIdx before allowing another swap
        val currentInfo = visible.firstOrNull { it.key == activeId } ?: return
        if (currentInfo.index != curIdx) return
        val draggedCenter = dragVisualOrigin + currentInfo.size / 2f
        val targetInfo = findTightListSwapTarget(
            visibleItems = visible,
            currentIndex = curIdx,
            itemCount = snapshot.size,
            draggedCenter = draggedCenter,
        )
        if (targetInfo != null) {
            val anchorIdx = listState.firstVisibleItemIndex
            val anchorOffset = listState.firstVisibleItemScrollOffset
            latestOnSwapPage(curIdx, targetInfo.index)
            listState.requestScrollToItem(anchorIdx, anchorOffset)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    fun settleActiveDrag() {
        val activeId = draggedPageId ?: return
        val curInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == activeId }
        val residual = if (curInfo != null) {
            computeViewportDragVisualOffset(
                currentItemOffset = curInfo.offset.toFloat(),
                dragVisualOrigin = dragVisualOrigin,
            )
        } else {
            0f
        }
        settlingPageId = activeId
        draggedPageId = null
        dragScope.launch {
            settleOffset.snapTo(residual)
            settleOffset.animateTo(
                targetValue = 0f,
                animationSpec = latestSettleSpec,
            )
            if (settlingPageId == activeId) {
                settlingPageId = null
            }
        }
    }

    LaunchedEffect(draggedPageId) {
        val activeId = draggedPageId ?: return@LaunchedEffect
        runEdgeAutoScrollLoop(
            isActive = { draggedPageId == activeId && latestPages.any { it.id == activeId } },
            computeScrollDelta = {
                val layout = listState.layoutInfo
                val curInfo = layout.visibleItemsInfo.firstOrNull { it.key == activeId }
                    ?: return@runEdgeAutoScrollLoop 0f
                computeEdgeAutoScrollDelta(
                    draggedStart = dragVisualOrigin,
                    draggedEnd = dragVisualOrigin + curInfo.size,
                    viewportStart = layout.viewportStartOffset.toFloat(),
                    viewportEnd = (layout.viewportEndOffset - layout.afterContentPadding).toFloat(),
                    edgeMarginPx = edgeMarginPx,
                    maxAutoScrollPx = maxAutoScrollPx,
                )
            },
            scrollBy = { delta -> listState.scrollBy(delta) },
            onScrolled = { /* dragVisualOrigin stays anchored in viewport space */ },
            onEvaluateSwap = { evaluateSwap(activeId) },
        )
    }

    val containerDragModifier = Modifier.pointerInput(isVertical) {
        detectDragGesturesAfterLongPress(
            onDragStart = { startOffset ->
                val snapshot = latestPages
                if (snapshot.size <= 1) return@detectDragGesturesAfterLongPress
                val padStart = listState.layoutInfo.beforeContentPadding
                val hitPos = (if (isVertical) startOffset.y else startOffset.x) - padStart
                val hit = listState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                    hitPos >= item.offset && hitPos <= item.offset + item.size
                }
                if (hit != null && hit.index in snapshot.indices) {
                    settlingPageId = null
                    draggedPageId = snapshot[hit.index].id
                    dragVisualOrigin = hit.offset.toFloat()
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            },
            onDrag = { change, dragAmount ->
                val activeId = draggedPageId ?: return@detectDragGesturesAfterLongPress
                change.consume()
                dragVisualOrigin += if (isVertical) dragAmount.y else dragAmount.x
                evaluateSwap(activeId)
            },
            onDragEnd = { settleActiveDrag() },
            onDragCancel = { settleActiveDrag() },
        )
    }

    val renderThumbItem: @Composable androidx.compose.foundation.lazy.LazyItemScope.(Int, ScannedPageItem) -> Unit = { idx, item ->
        val isSel = idx == currentIdx
        val isDragging = draggedPageId == item.id
        val isSettling = settlingPageId == item.id
        val thumbScale by animateFloatAsState(
            targetValue = if (isDragging) 1.08f else 1f,
            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "filmstripDragScale",
        )
        Box(
            modifier = Modifier
                .size(width = 48.dp, height = 62.dp)
                .zIndex(if (isDragging || isSettling) 1f else 0f)
                .then(
                    when {
                        isDragging -> Modifier.graphicsLayer {
                            val curOffset = listState.layoutInfo.visibleItemsInfo
                                .firstOrNull { it.key == item.id }
                                ?.offset
                                ?.toFloat()
                            val delta = if (curOffset != null) {
                                computeViewportDragVisualOffset(curOffset, dragVisualOrigin)
                            } else {
                                0f
                            }
                            if (isVertical) {
                                translationY = delta
                            } else {
                                translationX = delta
                            }
                            scaleX = thumbScale
                            scaleY = thumbScale
                            shadowElevation = 10f
                        }
                        isSettling -> Modifier.graphicsLayer {
                            if (isVertical) {
                                translationY = settleOffset.value
                            } else {
                                translationX = settleOffset.value
                            }
                        }
                        else -> Modifier.animateItem()
                    },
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
                    contentDescription = "Page ${idx + 1}"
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
                .widthIn(min = 104.dp)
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

@Composable
internal fun ScanExportOptionsDialog(
    options: ScanExportOptions,
    onDismiss: () -> Unit,
    onConfirm: (ScanExportOptions) -> Unit,
    onSaveAsDefault: ((ScanExportOptions) -> Unit)? = null,
) {
    var pageSize by remember(options) { mutableStateOf(options.pageSize) }
    var quality by remember(options) { mutableStateOf(options.quality) }
    var embedOcr by remember(options) { mutableStateOf(options.embedOcrText) }
    var saveAsDefault by remember(options) { mutableStateOf(false) }

    val pageSizes = ScanPdfPageSize.entries
    val qualities = ScanPdfQuality.entries

    MattarAlertDialog(
        onDismissRequest = onDismiss,
        paneTitle = "PDF export settings",
        scrollable = true,
        title = {
            Text(
                text = stringResource(R.string.scanner_pdf_export_settings),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.tools_image_pdf_page_size),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    ConnectedButtonGroup(
                        options = pageSizes.map { sizeOption ->
                            when (sizeOption) {
                                ScanPdfPageSize.A4 -> "A4"
                                ScanPdfPageSize.LETTER -> "Letter"
                                ScanPdfPageSize.FIT_SCAN -> "Fit to scan"
                            }
                        },
                        selectedIndex = pageSizes.indexOf(pageSize).coerceAtLeast(0),
                        onSelect = { index -> pageSize = pageSizes[index] },
                    )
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
                                ScanPdfQuality.COMPACT -> "Compact"
                                ScanPdfQuality.STANDARD -> "Standard"
                                ScanPdfQuality.HIGH -> "High"
                            }
                        },
                        selectedIndex = qualities.indexOf(quality).coerceAtLeast(0),
                        onSelect = { index -> quality = qualities[index] },
                    )
                }

                MattarSwitchRow(
                    title = stringResource(R.string.scanner_searchable_pdf_title),
                    subtitle = stringResource(R.string.scanner_searchable_pdf_subtitle),
                    checked = embedOcr,
                    onCheckedChange = { embedOcr = it },
                    titleStyle = MaterialTheme.typography.labelLarge,
                    titleFontWeight = FontWeight.SemiBold,
                    contentPadding = PaddingValues(vertical = 4.dp),
                )

                if (onSaveAsDefault != null) {
                    MattarSwitchRow(
                        title = stringResource(R.string.scanner_save_as_default_title),
                        subtitle = stringResource(R.string.scanner_save_as_default_subtitle),
                        checked = saveAsDefault,
                        onCheckedChange = { saveAsDefault = it },
                        modifier = Modifier.testTag("scan_export_save_as_default_switch"),
                        titleStyle = MaterialTheme.typography.labelLarge,
                        titleFontWeight = FontWeight.SemiBold,
                        contentPadding = PaddingValues(vertical = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val updated = ScanExportOptions(
                        pageSize = pageSize,
                        quality = quality,
                        embedOcrText = embedOcr,
                    )
                    if (saveAsDefault) {
                        onSaveAsDefault?.invoke(updated)
                    }
                    onConfirm(updated)
                },
                shape = CircleShape,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.common_apply), fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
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
                        contentDescription = "Rotate left 90 degrees",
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
                        contentDescription = "Rotate right 90 degrees",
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
                        contentDescription = "Nudge ${selectedHandle.label} left",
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
                        contentDescription = "Nudge ${selectedHandle.label} up",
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
                        contentDescription = "Nudge ${selectedHandle.label} down",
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
                        contentDescription = "Nudge ${selectedHandle.label} right",
                    )
                }
                Spacer(Modifier.weight(1f))
                FilledTonalButton(
                    onClick = onToggleFineStep,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            role = Role.Switch
                            stateDescription = if (fineStep) "Fine 1 percent step" else "Coarse 5 percent step"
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
        val nudgeModifier = Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .semantics {
                role = Role.Switch
                stateDescription = if (nudgeExpanded) "Nudge controls open" else "Nudge controls closed"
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

    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .semantics(mergeDescendants = true) {
                role = Role.Tab
                this.selected = selected
                stateDescription = if (badgeActive) "Active" else "Default"
            }
            .springClick(role = Role.Tab, onClick = onClick),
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
private fun FilmstripActionDock(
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
        Row(
            modifier = Modifier.padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "Scan another page"
                    }
                    .springClick(role = Role.Button, onClick = onAddPage),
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
                Surface(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(MaterialTheme.shapes.small)
                        .testTag("scan_retake_page_button")
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "Retake page"
                        }
                        .springClick(role = Role.Button, onClick = onRetakePage),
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
                Surface(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(MaterialTheme.shapes.small)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "Delete page"
                        }
                        .springClick(role = Role.Button, onClick = onDeletePage),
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
    }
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
