package com.mattar.app.features.create.scanner

import android.graphics.Bitmap
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mattar.app.BuildConfig
import com.mattar.app.R
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarDropdownMenu
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.springClick
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarDarkSurfaceTheme
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.features.create.ScannedPageItem
import com.mattar.app.features.create.ScannerCaptureErrorBanner
import com.mattar.app.features.create.ScannerPageCache
import com.mattar.app.features.create.ScannerPermissionFallback
import com.mattar.app.features.create.ViewfinderZoomPills
import com.mattar.app.features.create.computeFittedViewfinderSize
import com.mattar.app.features.create.computeViewfinderZoomPresets
import com.mattar.app.features.create.generateSyntheticScanBitmap
import com.mattar.app.features.create.openScannerAppSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.concurrent.TimeUnit

@Composable
internal fun CameraScannerViewfinderScreen(
    state: CameraScannerState,
    pageCache: ScannerPageCache,
    autoScanTracker: AutoScanTracker,
    imageCapture: ImageCapture,
    animatedFlashAlpha: Float,
    onRequestClose: () -> Unit,
    onTriggerCapture: (Long?) -> Unit,
    onIngestCapturedBitmap: (Bitmap, Boolean) -> Unit,
    onLaunchGalleryPicker: () -> Unit,
    onRequestCameraPermission: () -> Unit,
) {
    val context = LocalContext.current
    // =========================================================================================
    // 3:4 viewfinder and live thumbnail strip camera screen
    // =========================================================================================
    MattarDarkSurfaceTheme {
        val viewfinderScheme = MaterialTheme.colorScheme
        val viewfinderExtended = LocalMattarExtendedColors.current

        fun focusCameraAt(offset: Offset) {
            state.focusTapPoint = offset
            val pv = state.previewViewRef
            val cam = state.boundCamera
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
            state.focusTapToken += 1
        }

        fun focusCameraAtDefault() {
            val width = state.previewSize.width.toFloat()
            val height = state.previewSize.height.toFloat()
            if (width <= 0f || height <= 0f) return
            val centerNorm = if (state.liveDetected) {
                val cx = (state.liveQuad.topLeft.x + state.liveQuad.topRight.x + state.liveQuad.bottomRight.x + state.liveQuad.bottomLeft.x) * 0.25f
                val cy = (state.liveQuad.topLeft.y + state.liveQuad.topRight.y + state.liveQuad.bottomRight.y + state.liveQuad.bottomLeft.y) * 0.25f
                Offset(cx.coerceIn(0.05f, 0.95f), cy.coerceIn(0.05f, 0.95f))
            } else {
                Offset(0.5f, 0.5f)
            }
            focusCameraAt(Offset(centerNorm.x * width, centerNorm.y * height))
        }

        val liveHintText = stringResource(state.liveHintKind.labelRes)
        var announcedHint by remember { mutableStateOf(liveHintText) }
        var lastHintAnnouncementMs by remember { mutableLongStateOf(0L) }
        val idCardFrontPrompt = stringResource(R.string.scanner_id_card_prompt_front)
        val idCardBackPrompt = stringResource(R.string.scanner_id_card_prompt_back)
        val pageScannedHint = stringResource(R.string.scanner_page_scanned_hint)
        val displayedHint = when {
            state.captureMode == ScanCaptureMode.ID_CARD && state.idCardState.isCapturingBack -> idCardBackPrompt
            state.captureMode == ScanCaptureMode.ID_CARD -> idCardFrontPrompt
            state.showCaptureCheckmark -> pageScannedHint
            else -> liveHintText
        }
        LaunchedEffect(displayedHint, state.showCaptureCheckmark) {
            if (state.showCaptureCheckmark) {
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

        val reducedMotion = LocalReducedMotion.current
        val viewfinderFilmstripState = rememberLazyListState()
        LaunchedEffect(state.pages.size, reducedMotion) {
            if (state.pages.isNotEmpty()) {
                if (reducedMotion) {
                    viewfinderFilmstripState.scrollToItem(state.pages.lastIndex)
                } else {
                    viewfinderFilmstripState.animateScrollToItem(state.pages.lastIndex)
                }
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
                    if (state.hasCameraPermission && state.cameraError == null) {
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
                                    .onSizeChanged { state.previewSize = it },
                            ) {
                                AndroidView(
                                    modifier = Modifier.fillMaxSize(),
                                    factory = { ctx ->
                                        PreviewView(ctx).apply {
                                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                            scaleType = PreviewView.ScaleType.FIT_CENTER
                                        }.also { created ->
                                            state.previewViewRef = created
                                        }
                                    },
                                    update = { view ->
                                        if (state.previewViewRef !== view) {
                                            state.previewViewRef = view
                                        }
                                        imageCapture.flashMode = state.flashMode
                                    },
                                )

                                // Live detected quad(s) with theme-accent animated wash & capture checkmarks
                                val isIdCardMode = state.captureMode == ScanCaptureMode.ID_CARD
                                val viewfinderCd = stringResource(R.string.scanner_camera_viewfinder_cd)
                                val focusCameraLabel = stringResource(R.string.scanner_focus_camera)
                                LiveDocumentOverlayCanvas(
                                    quad = state.liveQuad,
                                    secondaryQuad = if (isIdCardMode) null else state.liveSecondaryQuad,
                                    spineX = if (isIdCardMode) null else state.liveSpineX,
                                    detected = state.liveDetected,
                                    phase = state.livePhase,
                                    showGrid = state.showGrid,
                                    showCheckmark = state.showCaptureCheckmark || state.liveIsDuplicate,
                                    showIdCardGuide = isIdCardMode,
                                    focusPoint = state.focusTapPoint,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .semantics {
                                            contentDescription = viewfinderCd
                                            customActions = listOf(
                                                CustomAccessibilityAction(label = focusCameraLabel) {
                                                    focusCameraAtDefault()
                                                    true
                                                },
                                            )
                                        }
                                        .pointerInput(state.boundCamera, state.previewViewRef) {
                                            detectTapGestures { offset ->
                                                focusCameraAt(offset)
                                            }
                                        }
                                        .pointerInput(state.boundCamera, state.viewfinderMinZoomRatio, state.viewfinderMaxZoomRatio) {
                                            awaitEachGesture {
                                                awaitFirstDown(requireUnconsumed = false)
                                                var gestureZoom = state.viewfinderZoomRatio
                                                try {
                                                    while (true) {
                                                        val event = awaitPointerEvent()
                                                        val pressedCount = event.changes.count { it.pressed }
                                                        if (pressedCount == 0) break
                                                        if (pressedCount >= 2 && state.viewfinderMaxZoomRatio > state.viewfinderMinZoomRatio + 0.05f) {
                                                            val zoomChange = event.calculateZoom()
                                                            if (zoomChange != 1f) {
                                                                if (!state.isPinchZooming) {
                                                                    state.isPinchZooming = true
                                                                    gestureZoom = state.viewfinderZoomRatio
                                                                }
                                                                val cam = state.boundCamera
                                                                if (cam != null) {
                                                                    gestureZoom = (gestureZoom * zoomChange)
                                                                        .coerceIn(state.viewfinderMinZoomRatio, state.viewfinderMaxZoomRatio)
                                                                    state.viewfinderZoomRatio = gestureZoom
                                                                    runCatching { cam.cameraControl.setZoomRatio(gestureZoom) }
                                                                }
                                                                event.changes.forEach { it.consume() }
                                                            }
                                                        }
                                                    }
                                                } finally {
                                                    state.isPinchZooming = false
                                                }
                                            }
                                        },
                                )

                                // Retake banner when replacing a specific page in place
                                val activeRetakeIdx = state.retakeTargetPageId?.let { targetId ->
                                    state.pages.indexOfFirst { it.id == targetId }.takeIf { it >= 0 }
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
                                                    state.retakeTargetPageId = null
                                                    state.reviewMode = true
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
                            hasCameraPermission = state.hasCameraPermission,
                            isPermanentlyDenied = state.isPermissionPermanentlyDenied,
                            cameraError = state.cameraError,
                            onRequestPermission = { onRequestCameraPermission() },
                            onOpenSettings = { openScannerAppSettings(context) },
                            onRetryCamera = {
                                state.cameraError = null
                                state.captureError = null
                                state.cameraBindAttempt += 1
                            },
                            onImportFromGallery = {
                                if (!state.isImportingGallery && state.galleryImportJob?.isActive != true) {
                                    state.captureError = null
                                    onLaunchGalleryPicker()
                                }
                            },
                            onSampleScan = {
                                val bmp = generateSyntheticScanBitmap(state.pages.size + 1)
                                onIngestCapturedBitmap(bmp, true)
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
                    if (state.flyCardBitmaps.isNotEmpty()) {
                        CapturedPageFlyOverlay(
                            bitmaps = state.flyCardBitmaps,
                            animationKey = state.flyCardAnimKey,
                            onFinished = { state.flyCardBitmaps = emptyList() },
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
                        val closeScannerCd = stringResource(R.string.scanner_close_cd)
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    contentDescription = closeScannerCd
                                }
                                .springClick(role = Role.Button, onClick = onRequestClose),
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
                            val scanModeCd = stringResource(R.string.scanner_scan_mode_cd)
                            val scanModeStateDesc = stringResource(
                                if (state.batchMode) R.string.scanner_mode_batch else R.string.scanner_mode_single_page,
                            )
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(CircleShape)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Switch
                                        contentDescription = scanModeCd
                                        stateDescription = scanModeStateDesc
                                    }
                                    .springClick(role = Role.Switch) {
                                        state.batchMode = !state.batchMode
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    modifier = Modifier.height(40.dp),
                                    color = if (state.batchMode) {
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
                                            imageVector = if (state.batchMode) MaterialSymbols.Layers else MaterialSymbols.CropSquare,
                                            contentDescription = null,
                                            tint = if (state.batchMode) viewfinderScheme.onPrimary else viewfinderScheme.onSurface,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = stringResource(
                                                if (state.batchMode) R.string.scanner_mode_batch else R.string.scanner_mode_single,
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (state.batchMode) viewfinderScheme.onPrimary else viewfinderScheme.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

                            val flashStateLabel = when (state.flashMode) {
                                ImageCapture.FLASH_MODE_ON -> "On"
                                ImageCapture.FLASH_MODE_OFF -> "Off"
                                else -> "Auto"
                            }
                            val flashModeCd = stringResource(R.string.scanner_flash_mode_cd)
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Button
                                        contentDescription = flashModeCd
                                        stateDescription = flashStateLabel
                                    }
                                    .springClick(role = Role.Button) {
                                        state.flashMode = when (state.flashMode) {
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
                                        val icon = when (state.flashMode) {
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
                                val hasActiveSecondaryOption = state.torchEnabled || state.showGrid
                                val moreCameraOptionsCd = stringResource(R.string.scanner_more_camera_options_cd)
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .testTag("scanner_more_options_button")
                                        .semantics(mergeDescendants = true) {
                                            role = Role.Button
                                            contentDescription = moreCameraOptionsCd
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
                                    if (state.hasCameraPermission && state.cameraError == null) {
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
                                        if (state.boundCamera?.cameraInfo?.hasFlashUnit() == true) {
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
                                                            if (state.torchEnabled) R.string.scanner_torch_on else R.string.scanner_torch_off,
                                                        ),
                                                    )
                                                },
                                                onClick = {
                                                    state.torchEnabled = !state.torchEnabled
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
                                                    if (state.showGrid) R.string.scanner_grid_on else R.string.scanner_grid_off,
                                                ),
                                            )
                                        },
                                        onClick = {
                                            state.showGrid = !state.showGrid
                                            showViewfinderMoreMenu = false
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // Gallery import progress banner
                    if (state.isImportingGallery) {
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
                                val importProgress = state.galleryImportProgress
                                val importLabel = if (importProgress != null && importProgress.second > 1) {
                                    stringResource(
                                        R.string.scanner_importing_photos_progress,
                                        importProgress.first,
                                        importProgress.second,
                                    )
                                } else {
                                    stringResource(R.string.scanner_importing_photos)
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
                    val zoomPresets = remember(state.viewfinderMinZoomRatio, state.viewfinderMaxZoomRatio) {
                        computeViewfinderZoomPresets(state.viewfinderMinZoomRatio, state.viewfinderMaxZoomRatio)
                    }
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = if (isLandscape) 8.dp else 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (state.hasCameraPermission && state.cameraError == null && zoomPresets.size > 1) {
                            ViewfinderZoomPills(
                                presets = zoomPresets,
                                currentZoomRatio = state.viewfinderZoomRatio,
                                onSelectZoom = { target ->
                                    val clamped = target.coerceIn(state.viewfinderMinZoomRatio, state.viewfinderMaxZoomRatio)
                                    state.viewfinderZoomRatio = clamped
                                    runCatching { state.boundCamera?.cameraControl?.setZoomRatio(clamped) }
                                },
                            )
                        }

                        val activeCaptureError = state.captureError
                        if (activeCaptureError != null) {
                            ScannerCaptureErrorBanner(
                                message = activeCaptureError,
                                onRetry = {
                                    state.captureError = null
                                    if (state.hasCameraPermission && state.cameraError == null) {
                                        onTriggerCapture(null)
                                    } else {
                                        state.cameraError = null
                                        state.cameraBindAttempt += 1
                                    }
                                },
                                onDismiss = { state.captureError = null },
                            )
                        }

                        if (state.hasCameraPermission && state.cameraError == null) {
                            val showIdCardBackState = state.captureMode == ScanCaptureMode.ID_CARD &&
                                state.idCardState.isCapturingBack
                            Surface(
                                modifier = Modifier
                                    .testTag(if (showIdCardBackState) "scanner_id_card_back_prompt" else "scanner_status_pill")
                                    .semantics(mergeDescendants = true) {
                                        liveRegion = LiveRegionMode.Polite
                                        contentDescription = announcedHint
                                    },
                                shape = CircleShape,
                                color = viewfinderScheme.surfaceContainerHigh.copy(alpha = 0.88f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(
                                        start = if (showIdCardBackState) 10.dp else 16.dp,
                                        end = if (showIdCardBackState) 6.dp else 16.dp,
                                        top = if (showIdCardBackState) 4.dp else 9.dp,
                                        bottom = if (showIdCardBackState) 4.dp else 9.dp,
                                    ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (showIdCardBackState) {
                                        val frontThumb = state.idCardState.frontThumbnail
                                        val frontImg = remember(frontThumb) {
                                            if (frontThumb != null && !frontThumb.isRecycled) frontThumb.asImageBitmap() else null
                                        }
                                        if (frontImg != null) {
                                            Image(
                                                bitmap = frontImg,
                                                contentDescription = stringResource(R.string.scanner_id_card_front_thumb_cd),
                                                modifier = Modifier
                                                    .size(width = 36.dp, height = 24.dp)
                                                    .clip(MaterialTheme.shapes.extraSmall)
                                                    .border(1.dp, viewfinderScheme.primary, MaterialTheme.shapes.extraSmall),
                                                contentScale = ContentScale.Crop,
                                            )
                                        }
                                    } else {
                                        Icon(
                                            imageVector = if (state.liveIsDuplicate || state.showCaptureCheckmark) MaterialSymbols.Check else MaterialSymbols.DocumentScanner,
                                            contentDescription = null,
                                            tint = if (state.liveIsDuplicate || state.showCaptureCheckmark) {
                                                viewfinderExtended.success
                                            } else {
                                                viewfinderScheme.onSurface.copy(alpha = 0.90f)
                                            },
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    Text(
                                        text = displayedHint,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Medium,
                                        color = viewfinderScheme.onSurface,
                                    )
                                    if (showIdCardBackState) {
                                        TextButton(
                                            onClick = {
                                                state.clearPendingIdCardFront(recycleBitmaps = true)
                                                autoScanTracker.clearDuplicateGuard()
                                                autoScanTracker.reset()
                                            },
                                            modifier = Modifier.testTag("scanner_id_card_cancel_button"),
                                        ) {
                                            Text(stringResource(R.string.scanner_id_card_cancel))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val captureModeSelector: @Composable () -> Unit = {
                val modeLabels = listOf(
                    Triple(ScanCaptureMode.DOCUMENT, stringResource(R.string.scanner_capture_mode_document), "scanner_mode_document"),
                    Triple(ScanCaptureMode.BOOK, stringResource(R.string.scanner_capture_mode_book), "scanner_mode_book"),
                    Triple(ScanCaptureMode.ID_CARD, stringResource(R.string.scanner_capture_mode_id_card), "scanner_mode_id_card"),
                )
                val renderModePills: @Composable () -> Unit = {
                    modeLabels.forEach { (mode, label, tag) ->
                        val isSelected = state.captureMode == mode
                        Surface(
                            modifier = Modifier
                                .testTag(tag)
                                .heightIn(min = 48.dp)
                                .clip(CircleShape)
                                .semantics(mergeDescendants = true) {
                                    role = Role.RadioButton
                                    selected = isSelected
                                    contentDescription = label
                                }
                                .springClick(role = Role.RadioButton) {
                                    if (state.captureMode != mode) {
                                        state.clearPendingIdCardFront(recycleBitmaps = true)
                                        state.captureMode = mode
                                        autoScanTracker.clearDuplicateGuard()
                                        autoScanTracker.reset()
                                    }
                                },
                            shape = CircleShape,
                            color = if (isSelected) {
                                viewfinderScheme.primaryContainer
                            } else {
                                viewfinderScheme.surfaceContainerHigh.copy(alpha = 0.72f)
                            },
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isSelected) {
                                        viewfinderScheme.onPrimaryContainer
                                    } else {
                                        viewfinderScheme.onSurface.copy(alpha = 0.86f)
                                    },
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                if (isLandscape) {
                    Column(
                        modifier = Modifier
                            .testTag("scanner_capture_mode_selector")
                            .selectableGroup()
                            .padding(bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        renderModePills()
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .testTag("scanner_capture_mode_selector")
                            .selectableGroup()
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        renderModePills()
                    }
                }
            }

            val importScanControl: @Composable () -> Unit = {
                val importPhotosCd = stringResource(R.string.scanner_import_photos_cd)
                val importEnabled = !state.isImportingGallery && state.galleryImportJob?.isActive != true
                // Document Scan Gallery Import (edge detection + Studio filter pipeline)
                Column(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = importPhotosCd
                        }
                        .springClick(
                            enabled = importEnabled,
                            role = Role.Button,
                        ) {
                            if (importEnabled) {
                                state.captureError = null
                                onLaunchGalleryPicker()
                            }
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Surface(
                        modifier = Modifier.size(50.dp),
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
                    isCapturing = state.isCapturing,
                    autoScanProgress = state.liveStability,
                    autoScanActive = state.autoScanEnabled && state.liveDetected && !state.liveIsDuplicate,
                    onClick = { onTriggerCapture(null) },
                    enabled = state.hasCameraPermission && state.cameraError == null && !state.isCapturing,
                )
            }

            val autoScanControl: @Composable () -> Unit = {
                AutoScanModeButton(
                    autoEnabled = state.autoScanEnabled,
                    isLockingOn = state.liveDetected && !state.liveIsDuplicate,
                    onClick = {
                        state.autoScanEnabled = !state.autoScanEnabled
                        autoScanTracker.reset()
                    },
                )
            }

            val reviewPagesButton: @Composable () -> Unit = {
                val reviewPagesCd = pluralStringResource(
                    R.plurals.scanner_review_pages_cd,
                    state.pages.size,
                    state.pages.size,
                )
                Surface(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = reviewPagesCd
                        }
                        .springClick(role = Role.Button) {
                            state.selectedPageIndex = state.pages.lastIndex
                            state.reviewMode = true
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
                val reviewPageCd = stringResource(R.string.scanner_review_page_cd, idx + 1)
                Box(
                    modifier = Modifier
                        .size(width = 48.dp, height = 56.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .border(
                            width = if (idx == state.pages.lastIndex) 2.dp else 1.dp,
                            color = if (idx == state.pages.lastIndex) {
                                viewfinderScheme.primary
                            } else {
                                viewfinderScheme.outlineVariant
                            },
                            shape = MaterialTheme.shapes.extraSmall,
                        )
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = reviewPageCd
                        }
                        .springClick(role = Role.Button) {
                            state.selectedPageIndex = idx
                            state.reviewMode = true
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
                        val reducedMotion = LocalReducedMotion.current
                        AnimatedVisibility(
                            visible = state.pages.isNotEmpty(),
                            enter = MattarMotion.enter(reducedMotion, fadeIn() + expandHorizontally()),
                            exit = MattarMotion.exit(reducedMotion, fadeOut() + shrinkHorizontally()),
                        ) {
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
                                    itemsIndexed(state.pages, key = { _, p -> p.id }) { idx, item ->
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
                            captureModeSelector()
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
                        captureModeSelector()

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
                        val reducedMotion = LocalReducedMotion.current
                        AnimatedVisibility(
                            visible = state.pages.isNotEmpty(),
                            enter = MattarMotion.enter(reducedMotion, fadeIn() + expandVertically()),
                            exit = MattarMotion.exit(reducedMotion, fadeOut() + shrinkVertically()),
                        ) {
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
                                    itemsIndexed(state.pages, key = { _, p -> p.id }) { idx, item ->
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
}
