package com.mattar.app.features.tools

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.designsystem.components.DelayedIndicator
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarDestructiveDialogButton
import com.mattar.app.designsystem.components.MattarErrorBanner
import com.mattar.app.designsystem.components.MattarFullScreenDialog
import com.mattar.app.designsystem.components.MattarInfoBanner
import com.mattar.app.designsystem.components.MattarSheetPrimaryButton
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.model.PdfDocument
import com.mattar.app.pdf.PagePreviewResult
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal enum class CropHandle {
    TopLeft,
    TopRight,
    BottomLeft,
    BottomRight,
    Top,
    Bottom,
    Left,
    Right,
    Move,
}

@Immutable
internal data class CropRectState(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val widthFraction: Float get() = (right - left).coerceAtLeast(0f)
    val heightFraction: Float get() = (bottom - top).coerceAtLeast(0f)
    val isFullPage: Boolean
        get() = left <= 0.001f && top <= 0.001f && right >= 0.999f && bottom >= 0.999f
}

internal fun detectCropHandle(
    touch: Offset,
    canvasWidth: Float,
    canvasHeight: Float,
    rect: CropRectState,
    hitRadiusPx: Float,
): CropHandle? {
    if (canvasWidth <= 0f || canvasHeight <= 0f) return null
    val l = rect.left * canvasWidth
    val t = rect.top * canvasHeight
    val r = rect.right * canvasWidth
    val b = rect.bottom * canvasHeight

    // Check 4 corners first so corner drags take precedence over edges, while shrinking corner
    // capture radius on narrow/short crop boxes so grabbing an edge midpoint still selects the edge.
    val cornerHitRadiusPx = minOf(hitRadiusPx, (r - l).coerceAtLeast(0f) * 0.28f, (b - t).coerceAtLeast(0f) * 0.28f)
    val corners = listOf(
        CropHandle.TopLeft to Offset(l, t),
        CropHandle.TopRight to Offset(r, t),
        CropHandle.BottomLeft to Offset(l, b),
        CropHandle.BottomRight to Offset(r, b),
    )
    var bestCorner: CropHandle? = null
    var bestCornerDist = cornerHitRadiusPx
    for ((handle, pos) in corners) {
        val dist = hypot(touch.x - pos.x, touch.y - pos.y)
        if (dist <= bestCornerDist) {
            bestCornerDist = dist
            bestCorner = handle
        }
    }
    if (bestCorner != null) return bestCorner

    // Check 4 edges and pick the closest edge within hitRadiusPx so overlapping edges (e.g. top vs bottom)
    // never bias against the bottom edge.
    val edgeCandidates = buildList {
        if (touch.x in (l - hitRadiusPx)..(r + hitRadiusPx)) {
            val topDist = abs(touch.y - t)
            if (topDist <= hitRadiusPx) add(CropHandle.Top to topDist)
            val bottomDist = abs(touch.y - b)
            if (bottomDist <= hitRadiusPx) add(CropHandle.Bottom to bottomDist)
        }
        if (touch.y in (t - hitRadiusPx)..(b + hitRadiusPx)) {
            val leftDist = abs(touch.x - l)
            if (leftDist <= hitRadiusPx) add(CropHandle.Left to leftDist)
            val rightDist = abs(touch.x - r)
            if (rightDist <= hitRadiusPx) add(CropHandle.Right to rightDist)
        }
    }
    val bestEdge = edgeCandidates.minByOrNull { it.second }?.first
    if (bestEdge != null) return bestEdge

    return if (touch.x in l..r && touch.y in t..b) CropHandle.Move else null
}

internal fun applyCropDragDelta(
    rect: CropRectState,
    handle: CropHandle,
    deltaXFrac: Float,
    deltaYFrac: Float,
    minFraction: Float = 0.12f,
): CropRectState {
    val safeMin = minFraction.coerceIn(0.05f, 0.5f)
    return when (handle) {
        CropHandle.TopLeft -> rect.copy(
            left = (rect.left + deltaXFrac).coerceIn(0f, rect.right - safeMin),
            top = (rect.top + deltaYFrac).coerceIn(0f, rect.bottom - safeMin),
        )
        CropHandle.TopRight -> rect.copy(
            right = (rect.right + deltaXFrac).coerceIn(rect.left + safeMin, 1f),
            top = (rect.top + deltaYFrac).coerceIn(0f, rect.bottom - safeMin),
        )
        CropHandle.BottomLeft -> rect.copy(
            left = (rect.left + deltaXFrac).coerceIn(0f, rect.right - safeMin),
            bottom = (rect.bottom + deltaYFrac).coerceIn(rect.top + safeMin, 1f),
        )
        CropHandle.BottomRight -> rect.copy(
            right = (rect.right + deltaXFrac).coerceIn(rect.left + safeMin, 1f),
            bottom = (rect.bottom + deltaYFrac).coerceIn(rect.top + safeMin, 1f),
        )
        CropHandle.Top -> rect.copy(
            top = (rect.top + deltaYFrac).coerceIn(0f, rect.bottom - safeMin),
        )
        CropHandle.Bottom -> rect.copy(
            bottom = (rect.bottom + deltaYFrac).coerceIn(rect.top + safeMin, 1f),
        )
        CropHandle.Left -> rect.copy(
            left = (rect.left + deltaXFrac).coerceIn(0f, rect.right - safeMin),
        )
        CropHandle.Right -> rect.copy(
            right = (rect.right + deltaXFrac).coerceIn(rect.left + safeMin, 1f),
        )
        CropHandle.Move -> {
            val w = rect.widthFraction
            val h = rect.heightFraction
            val newLeft = (rect.left + deltaXFrac).coerceIn(0f, (1f - w).coerceAtLeast(0f))
            val newTop = (rect.top + deltaYFrac).coerceIn(0f, (1f - h).coerceAtLeast(0f))
            CropRectState(
                left = newLeft,
                top = newTop,
                right = (newLeft + w).coerceAtMost(1f),
                bottom = (newTop + h).coerceAtMost(1f),
            )
        }
    }
}

internal sealed interface CropPreviewState {
    data object Loading : CropPreviewState

    data class Ready(val result: PagePreviewResult) : CropPreviewState

    data object Error : CropPreviewState
}

internal const val CROP_PREVIEW_SCALE = 1.5f

private val cropSessionCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private class ScopedCropSessionRef {
    val lock = Any()
    var session: PdfDocumentSession? = null
    var disposed: Boolean = false
}

internal fun renderCropPreviewFromSession(
    session: PdfDocumentSession,
    pageIndex: Int,
): PagePreviewResult? {
    if (session.isSessionClosed) return null
    if (pageIndex !in 0 until session.pageCount) return null
    val info = session.ensurePageInfo(pageIndex)
    val targetWidthPx = (info.widthPt * CROP_PREVIEW_SCALE)
        .roundToInt()
        .coerceIn(PdfDocumentSession.MIN_RENDER_WIDTH, PdfDocumentSession.MAX_RENDER_WIDTH)
    val bitmap = session.renderPage(pageIndex, targetWidthPx) ?: return null
    return PagePreviewResult(
        bitmap = bitmap,
        widthPt = info.widthPt,
        heightPt = info.heightPt,
    )
}

private fun getOrOpenScopedCropSession(
    ref: ScopedCropSessionRef,
    context: Context,
    file: File,
    password: String?,
): PdfDocumentSession? {
    synchronized(ref.lock) {
        if (ref.disposed) return null
        val existing = ref.session
        if (existing != null && !existing.isSessionClosed) return existing
    }
    val opened = runCatching {
        PdfDocumentSession.openWithFallback(
            context = context,
            file = file,
            password = password,
            textBackend = null,
        )
    }.getOrNull() ?: return null

    val shouldCloseOpened = synchronized(ref.lock) {
        if (ref.disposed) {
            true
        } else {
            val existing = ref.session
            if (existing != null && !existing.isSessionClosed) {
                true
            } else {
                ref.session = opened
                false
            }
        }
    }
    if (shouldCloseOpened) {
        runCatching { opened.close() }
        return synchronized(ref.lock) {
            if (ref.disposed) null else ref.session?.takeUnless { it.isSessionClosed }
        }
    }
    return opened
}

internal fun applyCropToAllPages(
    current: Map<Int, CropRectState>,
    sourceRect: CropRectState,
    pageCount: Int,
): Map<Int, CropRectState> {
    val next = current.toMutableMap()
    for (i in 0 until pageCount.coerceAtLeast(1)) {
        if (sourceRect.isFullPage) next.remove(i) else next[i] = sourceRect
    }
    return next
}

internal fun applyCropToParityPages(
    current: Map<Int, CropRectState>,
    sourceRect: CropRectState,
    pageCount: Int,
    oddPages: Boolean,
): Map<Int, CropRectState> {
    val next = current.toMutableMap()
    val targetRemainder = if (oddPages) 0 else 1 // 1-based odd pages are 0-based even indices (0, 2, 4...)
    for (i in 0 until pageCount.coerceAtLeast(1)) {
        if (i % 2 == targetRemainder) {
            if (sourceRect.isFullPage) next.remove(i) else next[i] = sourceRect
        }
    }
    return next
}

@Composable
fun CropToolFullScreenDialog(
    doc: PdfDocument,
    onDismiss: () -> Unit,
    onApply: (leftFrac: Float, topFrac: Float, rightFrac: Float, bottomFrac: Float, targetIndices: Set<Int>?) -> Unit = { _, _, _, _, _ -> },
    password: String? = null,
    activeSession: PdfDocumentSession? = null,
    onApplyWithCopy: ((leftFrac: Float, topFrac: Float, rightFrac: Float, bottomFrac: Float, targetIndices: Set<Int>?, saveAsCopy: Boolean) -> Unit)? = null,
    onApplyPerPage: ((cropBoxesByPage: Map<Int, PdfDocumentOperations.CropBoxFractions>, saveAsCopy: Boolean) -> Unit)? = null,
    showSaveDestinationToggle: Boolean = true,
    isApplying: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val appContext = LocalContext.current.applicationContext
    val pageCount = doc.pageCount.coerceAtLeast(1)
    var currentPageIndex by rememberSaveable(doc.id) { mutableIntStateOf(0) }
    var retryNonce by remember(doc.id) { mutableIntStateOf(0) }
    var cropRectsByPage by rememberSaveable(doc.id, stateSaver = CropRectMapSaver) {
        mutableStateOf<Map<Int, CropRectState>>(emptyMap())
    }
    var showDiscardConfirm by remember(doc.id) { mutableStateOf(false) }
    val hasAnyCrop = cropRectsByPage.values.any { !it.isFullPage }

    val borrowedSession = activeSession?.takeUnless { it.isSessionClosed }
    val scopedSessionRef = remember(doc.id, password, borrowedSession) { ScopedCropSessionRef() }
    DisposableEffect(scopedSessionRef) {
        onDispose {
            val toClose = synchronized(scopedSessionRef.lock) {
                scopedSessionRef.disposed = true
                val existing = scopedSessionRef.session
                scopedSessionRef.session = null
                existing
            }
            if (toClose != null) {
                cropSessionCleanupScope.launch {
                    runCatching { toClose.close() }
                }
            }
        }
    }

    val previewState by produceState<CropPreviewState>(
        CropPreviewState.Loading,
        doc.id,
        currentPageIndex,
        password,
        borrowedSession,
        retryNonce,
    ) {
        value = CropPreviewState.Loading
        val rendered = withContext(Dispatchers.IO) {
            val session = borrowedSession?.takeUnless { it.isSessionClosed }
                ?: getOrOpenScopedCropSession(
                    ref = scopedSessionRef,
                    context = appContext,
                    file = doc.file,
                    password = password,
                )
                ?: return@withContext null
            renderCropPreviewFromSession(session, currentPageIndex)
        }
        value = if (rendered != null) CropPreviewState.Ready(rendered) else CropPreviewState.Error
    }

    fun requestDismiss() {
        if (isApplying) return
        if (hasAnyCrop) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    MattarFullScreenDialog(
        onDismissRequest = ::requestDismiss,
        predictiveBackEnabled = !showDiscardConfirm && !isApplying,
        resetOnCommit = hasAnyCrop,
        onBack = ::requestDismiss,
    ) {
        CropToolFullScreenContent(
            doc = doc,
            preview = (previewState as? CropPreviewState.Ready)?.result,
            previewState = previewState,
            onRetryPreview = { retryNonce += 1 },
            currentPageIndex = currentPageIndex,
            onChangePage = { idx -> currentPageIndex = idx.coerceIn(0, pageCount - 1) },
            cropRectsByPageExternal = cropRectsByPage,
            onCropRectsByPageChange = { cropRectsByPage = it },
            showDiscardConfirmExternal = showDiscardConfirm,
            onShowDiscardConfirmChange = { showDiscardConfirm = it },
            onDismiss = onDismiss,
            onApply = onApply,
            onApplyWithCopy = onApplyWithCopy,
            onApplyPerPage = onApplyPerPage,
            showSaveDestinationToggle = showSaveDestinationToggle,
            isApplying = isApplying,
            isCancelling = isCancelling,
            progress = progress,
            infoMessage = infoMessage,
            errorMessage = errorMessage,
            onCancel = onCancel,
            dismissOnSubmit = dismissOnSubmit,
        )
    }
}

@Composable
internal fun CropToolFullScreenContent(
    doc: PdfDocument,
    preview: PagePreviewResult?,
    currentPageIndex: Int = 0,
    onChangePage: (Int) -> Unit = {},
    initialCropRect: CropRectState = CropRectState(),
    onDismiss: () -> Unit,
    onApply: (leftFrac: Float, topFrac: Float, rightFrac: Float, bottomFrac: Float, targetIndices: Set<Int>?) -> Unit = { _, _, _, _, _ -> },
    previewState: CropPreviewState = if (preview != null) CropPreviewState.Ready(preview) else CropPreviewState.Loading,
    onRetryPreview: () -> Unit = {},
    cropRectState: CropRectState? = null,
    onCropRectChange: ((CropRectState) -> Unit)? = null,
    cropRectsByPageExternal: Map<Int, CropRectState>? = null,
    onCropRectsByPageChange: ((Map<Int, CropRectState>) -> Unit)? = null,
    showDiscardConfirmExternal: Boolean? = null,
    onShowDiscardConfirmChange: ((Boolean) -> Unit)? = null,
    onApplyWithCopy: ((leftFrac: Float, topFrac: Float, rightFrac: Float, bottomFrac: Float, targetIndices: Set<Int>?, saveAsCopy: Boolean) -> Unit)? = null,
    onApplyPerPage: ((cropBoxesByPage: Map<Int, PdfDocumentOperations.CropBoxFractions>, saveAsCopy: Boolean) -> Unit)? = null,
    showSaveDestinationToggle: Boolean = true,
    isApplying: Boolean = false,
    isCancelling: Boolean = false,
    progress: Float? = null,
    infoMessage: String? = null,
    errorMessage: String? = null,
    onCancel: (() -> Unit)? = null,
    dismissOnSubmit: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val pageCount = doc.pageCount.coerceAtLeast(1)

    var internalCropRects by rememberSaveable(doc.id, stateSaver = CropRectMapSaver) {
        mutableStateOf<Map<Int, CropRectState>>(
            if (initialCropRect.isFullPage) emptyMap() else mapOf(currentPageIndex to initialCropRect),
        )
    }
    val cropRectsByPage = cropRectsByPageExternal ?: internalCropRects
    val cropRect = cropRectState ?: (cropRectsByPage[currentPageIndex] ?: CropRectState())
    val hasAnyCrop = if (cropRectState != null) {
        !cropRectState.isFullPage
    } else {
        cropRectsByPage.values.any { !it.isFullPage }
    }
    val croppedPageCount = if (cropRectState != null) {
        if (cropRectState.isFullPage) 0 else 1
    } else {
        cropRectsByPage.count { !it.value.isFullPage }
    }

    var activeHandle by remember { mutableStateOf<CropHandle?>(null) }
    var batchFeedback by remember { mutableStateOf<String?>(null) }
    var saveAsCopy by rememberSaveable(doc.id) { mutableStateOf(true) }

    fun updateCropMap(nextMap: Map<Int, CropRectState>) {
        if (onCropRectsByPageChange != null) {
            onCropRectsByPageChange(nextMap)
        } else {
            internalCropRects = nextMap
        }
    }

    fun updateCropRect(next: CropRectState) {
        batchFeedback = null
        if (onCropRectChange != null) {
            onCropRectChange(next)
        } else {
            val mutable = cropRectsByPage.toMutableMap()
            if (next.isFullPage) mutable.remove(currentPageIndex) else mutable[currentPageIndex] = next
            updateCropMap(mutable)
        }
    }

    fun resetAllCrops() {
        batchFeedback = null
        if (onCropRectChange != null && onCropRectsByPageChange == null) {
            onCropRectChange(CropRectState())
        } else {
            updateCropMap(emptyMap())
        }
    }

    LaunchedEffect(currentPageIndex) {
        batchFeedback = null
    }

    var internalShowDiscard by remember(doc.id) { mutableStateOf(false) }
    val showDiscardConfirm = showDiscardConfirmExternal ?: internalShowDiscard

    fun setShowDiscardConfirm(show: Boolean) {
        if (onShowDiscardConfirmChange != null) onShowDiscardConfirmChange(show) else internalShowDiscard = show
    }

    LaunchedEffect(isApplying) {
        if (isApplying) {
            activeHandle = null
        }
    }

    fun requestDismiss() {
        if (isApplying) return
        if (hasAnyCrop) {
            setShowDiscardConfirm(true)
        } else {
            onDismiss()
        }
    }

    val readyPreview = (previewState as? CropPreviewState.Ready)?.result ?: preview
    val pageWidthPt = (readyPreview?.widthPt ?: 595f).coerceAtLeast(1f)
    val pageHeightPt = (readyPreview?.heightPt ?: 842f).coerceAtLeast(1f)

    fun submitCrop(asCopy: Boolean) {
        if (dismissOnSubmit) onDismiss()
        if (onApplyPerPage != null) {
            val perPage = cropRectsByPage
                .filterValues { !it.isFullPage }
                .mapValues { (_, r) ->
                    PdfDocumentOperations.CropBoxFractions(r.left, r.top, r.right, r.bottom)
                }
            onApplyPerPage(perPage, asCopy)
            return
        }
        val targetIndices = if (cropRectsByPage.isNotEmpty()) {
            cropRectsByPage.filterValues { !it.isFullPage }.keys.takeIf { it.isNotEmpty() }
        } else {
            setOf(currentPageIndex)
        }
        onApplyWithCopy?.invoke(cropRect.left, cropRect.top, cropRect.right, cropRect.bottom, targetIndices, asCopy)
            ?: onApply(cropRect.left, cropRect.top, cropRect.right, cropRect.bottom, targetIndices)
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("crop_tool_fullscreen"),
        color = scheme.surfaceContainerLowest,
        contentColor = scheme.onSurface,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isCompactHeight = maxHeight < 480.dp
            val isCompactLandscape = maxWidth > maxHeight && isCompactHeight
            val topBarHeight = if (isCompactHeight) 52.dp else 64.dp
            val compactDockOptionsMaxHeight = (maxHeight - 324.dp).coerceAtLeast(72.dp)

            @Composable
            fun PreviewStage(stageModifier: Modifier) {
                Box(
                    modifier = stageModifier,
                    contentAlignment = Alignment.Center,
                ) {
                    when (previewState) {
                        is CropPreviewState.Ready -> {
                            val currentPreview = previewState.result
                            val bmp = currentPreview.bitmap.takeUnless { it.isRecycled }
                            if (bmp != null) {
                                val pageAspect = (pageWidthPt / pageHeightPt).coerceAtLeast(0.1f)
                                BoxWithConstraints(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val handleTouchPad = ((maxHeight - 160.dp) / 2f).coerceIn(0.dp, 16.dp)
                                    val availableWidth = (maxWidth - handleTouchPad * 2).coerceAtLeast(1.dp)
                                    val availableHeight = (maxHeight - handleTouchPad * 2).coerceAtLeast(1.dp)
                                    val boxAspect = if (availableHeight.value > 0f) {
                                        availableWidth.value / availableHeight.value
                                    } else {
                                        1f
                                    }
                                    val fittedWidth = if (boxAspect > pageAspect) {
                                        availableHeight * pageAspect
                                    } else {
                                        availableWidth
                                    }
                                    val fittedHeight = if (boxAspect > pageAspect) {
                                        availableHeight
                                    } else {
                                        availableWidth / pageAspect
                                    }

                                    val currentCrop by rememberUpdatedState(cropRect)
                                    val currentIsApplying by rememberUpdatedState(isApplying)
                                    val hitRadiusPx = with(density) { 40.dp.toPx() }
                                    val containerWidthPx = with(density) { maxWidth.toPx() }
                                    val containerHeightPx = with(density) { maxHeight.toPx() }
                                    val fittedWidthPx = with(density) { fittedWidth.toPx() }
                                    val fittedHeightPx = with(density) { fittedHeight.toPx() }
                                    val pageOffsetX = (containerWidthPx - fittedWidthPx) / 2f
                                    val pageOffsetY = (containerHeightPx - fittedHeightPx) / 2f

                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .testTag("crop_overlay_canvas")
                                            .pointerInput(isApplying, fittedWidthPx, fittedHeightPx, pageOffsetX, pageOffsetY) {
                                                if (isApplying) return@pointerInput
                                                detectDragGestures(
                                                    onDragStart = { offset ->
                                                        if (currentIsApplying) return@detectDragGestures
                                                        val pageTouch = Offset(
                                                            x = offset.x - pageOffsetX,
                                                            y = offset.y - pageOffsetY,
                                                        )
                                                        activeHandle = detectCropHandle(
                                                            touch = pageTouch,
                                                            canvasWidth = fittedWidthPx,
                                                            canvasHeight = fittedHeightPx,
                                                            rect = currentCrop,
                                                            hitRadiusPx = hitRadiusPx,
                                                        )
                                                    },
                                                    onDragEnd = { activeHandle = null },
                                                    onDragCancel = { activeHandle = null },
                                                    onDrag = { change, dragAmount ->
                                                        if (currentIsApplying) {
                                                            activeHandle = null
                                                            return@detectDragGestures
                                                        }
                                                        val handle = activeHandle ?: return@detectDragGestures
                                                        if (fittedWidthPx > 0f && fittedHeightPx > 0f) {
                                                            change.consume()
                                                            updateCropRect(
                                                                applyCropDragDelta(
                                                                    rect = currentCrop,
                                                                    handle = handle,
                                                                    deltaXFrac = dragAmount.x / fittedWidthPx,
                                                                    deltaYFrac = dragAmount.y / fittedHeightPx,
                                                                ),
                                                            )
                                                        }
                                                    },
                                                )
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(fittedWidth, fittedHeight)
                                                .testTag("crop_page_stage"),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Image(
                                                bitmap = bmp.asImageBitmap(),
                                                contentDescription = stringResource(R.string.tools_page_preview_cd, currentPageIndex + 1),
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.FillBounds,
                                            )

                                            val scrimColor = scheme.scrim.copy(alpha = 0.56f)
                                            val primaryColor = scheme.primary
                                            val gridColor = scheme.onPrimary.copy(
                                                alpha = if (activeHandle != null) 0.45f else 0.22f,
                                            )
                                            val handleOutlineColor = scheme.surfaceContainerLowest

                                            Canvas(
                                                modifier = Modifier.fillMaxSize(),
                                            ) {
                                                val w = size.width
                                                val h = size.height
                                                val l = cropRect.left * w
                                                val t = cropRect.top * h
                                                val r = cropRect.right * w
                                                val b = cropRect.bottom * h
                                                val cw = (r - l).coerceAtLeast(1f)
                                                val ch = (b - t).coerceAtLeast(1f)

                                                // Dimmed outside region (4 non-overlapping rectangles)
                                                if (t > 0f) {
                                                    drawRect(color = scrimColor, topLeft = Offset.Zero, size = Size(w, t))
                                                }
                                                if (b < h) {
                                                    drawRect(color = scrimColor, topLeft = Offset(0f, b), size = Size(w, h - b))
                                                }
                                                if (l > 0f) {
                                                    drawRect(color = scrimColor, topLeft = Offset(0f, t), size = Size(l, ch))
                                                }
                                                if (r < w) {
                                                    drawRect(color = scrimColor, topLeft = Offset(r, t), size = Size(w - r, ch))
                                                }

                                                // Rule-of-thirds interior guide lines
                                                val gridStroke = 1.dp.toPx()
                                                for (i in 1..2) {
                                                    val gx = l + cw * (i / 3f)
                                                    drawLine(
                                                        color = gridColor,
                                                        start = Offset(gx, t),
                                                        end = Offset(gx, b),
                                                        strokeWidth = gridStroke,
                                                    )
                                                    val gy = t + ch * (i / 3f)
                                                    drawLine(
                                                        color = gridColor,
                                                        start = Offset(l, gy),
                                                        end = Offset(r, gy),
                                                        strokeWidth = gridStroke,
                                                    )
                                                }

                                                // Main crop rectangle border
                                                val borderWidth = if (activeHandle != null) 2.5.dp.toPx() else 2.dp.toPx()
                                                drawRect(
                                                    color = primaryColor,
                                                    topLeft = Offset(l, t),
                                                    size = Size(cw, ch),
                                                    style = Stroke(width = borderWidth),
                                                )

                                                // 4 Corner L-bracket handles
                                                val cornerLen = minOf(22.dp.toPx(), cw * 0.3f, ch * 0.3f)
                                                val cornerStroke = 4.5.dp.toPx()
                                                val cornerOutline = 6.5.dp.toPx()

                                                fun drawCornerBracket(
                                                    cx: Float,
                                                    cy: Float,
                                                    dx: Float,
                                                    dy: Float,
                                                ) {
                                                    drawLine(
                                                        color = handleOutlineColor,
                                                        start = Offset(cx, cy),
                                                        end = Offset(cx + dx, cy),
                                                        strokeWidth = cornerOutline,
                                                        cap = StrokeCap.Round,
                                                    )
                                                    drawLine(
                                                        color = handleOutlineColor,
                                                        start = Offset(cx, cy),
                                                        end = Offset(cx, cy + dy),
                                                        strokeWidth = cornerOutline,
                                                        cap = StrokeCap.Round,
                                                    )
                                                    drawLine(
                                                        color = primaryColor,
                                                        start = Offset(cx, cy),
                                                        end = Offset(cx + dx, cy),
                                                        strokeWidth = cornerStroke,
                                                        cap = StrokeCap.Round,
                                                    )
                                                    drawLine(
                                                        color = primaryColor,
                                                        start = Offset(cx, cy),
                                                        end = Offset(cx, cy + dy),
                                                        strokeWidth = cornerStroke,
                                                        cap = StrokeCap.Round,
                                                    )
                                                }

                                                drawCornerBracket(l, t, cornerLen, cornerLen)
                                                drawCornerBracket(r, t, -cornerLen, cornerLen)
                                                drawCornerBracket(l, b, cornerLen, -cornerLen)
                                                drawCornerBracket(r, b, -cornerLen, -cornerLen)

                                                // 4 Edge midpoint pill handles
                                                val pillLong = minOf(28.dp.toPx(), cw * 0.35f, ch * 0.35f)
                                                val pillShort = 6.dp.toPx()
                                                val pillRadius = CornerRadius(pillShort / 2f, pillShort / 2f)
                                                val midX = (l + r) / 2f
                                                val midY = (t + b) / 2f

                                                fun drawEdgePill(centerX: Float, centerY: Float, horizontal: Boolean) {
                                                    val pw = if (horizontal) pillLong else pillShort
                                                    val ph = if (horizontal) pillShort else pillLong
                                                    val topLeft = Offset(centerX - pw / 2f, centerY - ph / 2f)
                                                    drawRoundRect(
                                                        color = handleOutlineColor,
                                                        topLeft = Offset(topLeft.x - 1.5.dp.toPx(), topLeft.y - 1.5.dp.toPx()),
                                                        size = Size(pw + 3.dp.toPx(), ph + 3.dp.toPx()),
                                                        cornerRadius = CornerRadius(pillShort, pillShort),
                                                    )
                                                    drawRoundRect(
                                                        color = primaryColor,
                                                        topLeft = topLeft,
                                                        size = Size(pw, ph),
                                                        cornerRadius = pillRadius,
                                                    )
                                                }

                                                drawEdgePill(midX, t, horizontal = true)
                                                drawEdgePill(midX, b, horizontal = true)
                                                drawEdgePill(l, midY, horizontal = false)
                                                drawEdgePill(r, midY, horizontal = false)
                                            }
                                        }
                                    }
                                }
                            } else {
                                DelayedIndicator {
                                    MiniLoader(size = 32.dp)
                                }
                            }
                        }

                        CropPreviewState.Loading -> {
                            DelayedIndicator {
                                MiniLoader(size = 32.dp)
                            }
                        }

                        CropPreviewState.Error -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.large)
                                    .background(scheme.surfaceContainerLow)
                                    .padding(20.dp)
                                    .testTag("crop_preview_error"),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Warning,
                                    contentDescription = null,
                                    tint = scheme.error,
                                    modifier = Modifier.size(28.dp),
                                )
                                Text(
                                    text = stringResource(R.string.crop_preview_load_error),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.onSurface,
                                )
                                MattarSheetSecondaryButton(
                                    onClick = onRetryPreview,
                                    fillMaxWidth = false,
                                    minHeight = 48.dp,
                                ) {
                                    Icon(MaterialSymbols.Refresh, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.common_retry), fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }

            @Composable
            fun DockOptionsContent() {
                if (pageCount > 1) {
                    val canGoPrev = currentPageIndex > 0 && !isApplying
                    val canGoNext = currentPageIndex < pageCount - 1 && !isApplying
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.crop_preview_page),
                            style = MaterialTheme.typography.labelLarge,
                            color = scheme.onSurfaceVariant,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            IconButton(
                                onClick = { onChangePage(currentPageIndex - 1) },
                                enabled = canGoPrev,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.ChevronLeft,
                                    contentDescription = stringResource(R.string.tools_crop_previous_page_cd),
                                    tint = if (canGoPrev) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.35f),
                                )
                            }
                            Text(
                                text = "${currentPageIndex + 1} / $pageCount",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                            )
                            IconButton(
                                onClick = { onChangePage(currentPageIndex + 1) },
                                enabled = canGoNext,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.ChevronRight,
                                    contentDescription = stringResource(R.string.tools_crop_next_page_cd),
                                    tint = if (canGoNext) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.35f),
                                )
                            }
                        }
                    }

                    val cropResources = LocalResources.current
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AssistChip(
                            onClick = {
                                if (!isApplying) {
                                    updateCropMap(applyCropToAllPages(cropRectsByPage, cropRect, pageCount))
                                    batchFeedback = cropResources.getQuantityString(
                                        R.plurals.crop_batch_applied_all,
                                        pageCount,
                                        currentPageIndex + 1,
                                        pageCount,
                                    )
                                }
                            },
                            label = { Text(stringResource(R.string.crop_apply_all_pages)) },
                            enabled = !isApplying && !cropRect.isFullPage,
                            modifier = Modifier.testTag("crop_apply_all_pages"),
                        )
                        AssistChip(
                            onClick = {
                                if (!isApplying) {
                                    updateCropMap(applyCropToParityPages(cropRectsByPage, cropRect, pageCount, oddPages = true))
                                    batchFeedback = cropResources.getString(
                                        R.string.crop_batch_applied_odd,
                                        currentPageIndex + 1,
                                    )
                                }
                            },
                            label = { Text(stringResource(R.string.crop_apply_odd_pages)) },
                            enabled = !isApplying && !cropRect.isFullPage,
                            modifier = Modifier.testTag("crop_apply_odd_pages"),
                        )
                        AssistChip(
                            onClick = {
                                if (!isApplying) {
                                    updateCropMap(applyCropToParityPages(cropRectsByPage, cropRect, pageCount, oddPages = false))
                                    batchFeedback = cropResources.getString(
                                        R.string.crop_batch_applied_even,
                                        currentPageIndex + 1,
                                    )
                                }
                            },
                            label = { Text(stringResource(R.string.crop_apply_even_pages)) },
                            enabled = !isApplying && !cropRect.isFullPage,
                            modifier = Modifier.testTag("crop_apply_even_pages"),
                        )
                    }
                    if (croppedPageCount > 0 || batchFeedback != null) {
                        Text(
                            text = batchFeedback ?: pluralStringResource(
                                R.plurals.crop_custom_boxes_count,
                                croppedPageCount,
                                croppedPageCount,
                                pageCount,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.testTag("crop_per_page_status"),
                        )
                    }
                }

                if (showSaveDestinationToggle) {
                    SaveDestinationSection(
                        saveAsCopy = saveAsCopy,
                        onSaveAsCopyChange = { saveAsCopy = it },
                        enabled = !isApplying,
                    )
                }

                if (infoMessage != null) {
                    MattarInfoBanner(message = infoMessage)
                }

                if (errorMessage != null) {
                    MattarErrorBanner(message = errorMessage)
                }
            }

            @Composable
            fun DockActionButtons() {
                if (isApplying) {
                    ToolboxSheetProgressSection(
                        statusLabel = stringResource(R.string.crop_applying),
                        progress = progress,
                        isCancelling = isCancelling,
                        onCancel = onCancel,
                    )
                    return
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MattarSheetSecondaryButton(
                        onClick = ::requestDismiss,
                        enabled = true,
                        fillMaxWidth = false,
                        minHeight = 52.dp,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = stringResource(R.string.common_cancel),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    val effectiveSaveAsCopy = if (showSaveDestinationToggle) saveAsCopy else true
                    MattarSheetPrimaryButton(
                        onClick = { submitCrop(effectiveSaveAsCopy) },
                        enabled = hasAnyCrop,
                        fillMaxWidth = false,
                        modifier = Modifier.weight(1.4f),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Crop,
                            contentDescription = null,
                            tint = LocalContentColor.current,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (effectiveSaveAsCopy) R.string.editor_apply_crop else R.string.crop_overwrite_action,
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Column(modifier = Modifier.fillMaxSize()) {
                // Top App Bar
                Surface(
                    color = scheme.surfaceContainer,
                    contentColor = scheme.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.statusBars.union(
                                    WindowInsets.displayCutout.only(
                                        WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                                    ),
                                ),
                            )
                            .height(topBarHeight)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = ::requestDismiss, enabled = !isApplying) {
                            Icon(
                                imageVector = MaterialSymbols.Close,
                                contentDescription = stringResource(R.string.tools_crop_cancel_cd),
                                tint = LocalContentColor.current,
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.crop_title),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                                maxLines = 1,
                            )
                        }
                        if (croppedPageCount > 1 || (croppedPageCount == 1 && cropRect.isFullPage)) {
                            TextButton(
                                onClick = ::resetAllCrops,
                                enabled = !isApplying,
                                shape = CircleShape,
                                modifier = Modifier.testTag("crop_reset_all_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.crop_reset_all),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        TextButton(
                            onClick = { updateCropRect(CropRectState()) },
                            enabled = !cropRect.isFullPage && !isApplying,
                            shape = CircleShape,
                        ) {
                            Text(
                                text = stringResource(R.string.common_reset),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                if (isCompactLandscape) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        PreviewStage(
                            stageModifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .windowInsetsPadding(
                                    WindowInsets.navigationBars.union(
                                        WindowInsets.displayCutout,
                                    ).only(WindowInsetsSides.Bottom + WindowInsetsSides.Start),
                                )
                                .padding(12.dp),
                        )

                        Surface(
                            color = scheme.surfaceContainer,
                            contentColor = scheme.onSurface,
                            shape = MaterialTheme.shapes.extraLarge.copy(
                                topEnd = CornerSize(0.dp),
                                bottomStart = CornerSize(0.dp),
                                bottomEnd = CornerSize(0.dp),
                            ),
                            modifier = Modifier
                                .width(320.dp)
                                .fillMaxHeight(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .windowInsetsPadding(
                                        WindowInsets.navigationBars.union(
                                            WindowInsets.displayCutout,
                                        ).only(WindowInsetsSides.Bottom + WindowInsetsSides.End),
                                    )
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                            ) {
                                val landscapeDockScroll = rememberScrollState()
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .alwaysVerticalStretchOverscroll(allowDownwardOverscroll = false) {
                                            landscapeDockScroll.canScrollForward || landscapeDockScroll.canScrollBackward
                                        }
                                        .verticalScroll(landscapeDockScroll),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    DockOptionsContent()
                                }
                                Spacer(Modifier.height(10.dp))
                                DockActionButtons()
                            }
                        }
                    }
                } else {
                    // Full-Screen Interactive PDF Page Canvas with Draggable Handles
                    PreviewStage(
                        stageModifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(
                                horizontal = 20.dp,
                                vertical = if (isCompactHeight) 12.dp else 20.dp,
                            ),
                    )

                    // Bottom Control Dock
                    Surface(
                        color = scheme.surfaceContainer,
                        contentColor = scheme.onSurface,
                        shape = MaterialTheme.shapes.extraLarge.copy(
                            bottomStart = CornerSize(0.dp),
                            bottomEnd = CornerSize(0.dp),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .windowInsetsPadding(
                                    WindowInsets.navigationBars.union(
                                        WindowInsets.displayCutout.only(
                                            WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal,
                                        ),
                                    ),
                                )
                                .padding(
                                    horizontal = 20.dp,
                                    vertical = if (isCompactHeight) 12.dp else 16.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (isCompactHeight) {
                                val compactDockScroll = rememberScrollState()
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = compactDockOptionsMaxHeight)
                                        .alwaysVerticalStretchOverscroll(allowDownwardOverscroll = false) {
                                            compactDockScroll.canScrollForward || compactDockScroll.canScrollBackward
                                        }
                                        .verticalScroll(compactDockScroll),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    DockOptionsContent()
                                }
                            } else {
                                DockOptionsContent()
                            }
                            DockActionButtons()
                        }
                    }
                }
            }
        }
    }

    if (showDiscardConfirm) {
        MattarAlertDialog(
            onDismissRequest = { setShowDiscardConfirm(false) },
            paneTitle = stringResource(R.string.crop_discard_pane_title),
            title = { Text(stringResource(R.string.crop_discard_title)) },
            text = {
                Text(stringResource(R.string.crop_discard_body, doc.name))
            },
            confirmButton = {
                MattarDestructiveDialogButton(
                    label = stringResource(R.string.common_discard),
                    onClick = {
                        setShowDiscardConfirm(false)
                        onDismiss()
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { setShowDiscardConfirm(false) }) {
                    Text(stringResource(R.string.crop_keep_editing))
                }
            },
        )
    }
}
