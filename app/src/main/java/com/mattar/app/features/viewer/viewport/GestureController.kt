package com.mattar.app.features.viewer.viewport

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Controller interface exposed to editing and annotation overlay layers
 * and UI components to query and control the viewport canvas state.
 *
 */
@Stable
interface PdfViewportController {
    val zoomState: StateFlow<Float>
    val currentPageState: StateFlow<Int>
    val pageCountState: StateFlow<Int>
    val previousPageBeforeJump: StateFlow<Int?> get() = MutableStateFlow(null)
    val nextPageAfterJumpBack: StateFlow<Int?> get() = MutableStateFlow(null)

    fun recordJumpOrigin(fromPage: Int) {}

    fun stepJumpBack(fromCurrentPage: Int): Int? = null

    fun stepJumpForward(fromCurrentPage: Int): Int? = null

    fun clearJumpBack() {}

    val zoom: Float
    val currentPage: Int
    val pageCount: Int
    val listState: LazyListState
    val horizontalScrollState: ScrollState

    fun setZoom(zoom: Float)

    fun setZoom(scale: Float, pivot: Offset)

    fun animateZoom(targetZoom: Float, animationSpec: AnimationSpec<Float>? = null)

    fun resetZoom()

    fun toggleZoom(focalPoint: Offset = Offset.Zero)

    fun scrollToPage(pageIndex: Int)

    fun scrollToPage(pageIndex: Int, animated: Boolean = false)

    fun animateScrollToPage(pageIndex: Int)

    fun restoreViewportState(zoom: Float, horizontalScrollPx: Int) {}

    suspend fun restoreViewportStateSuspend(zoom: Float, horizontalScrollPx: Int) {
        restoreViewportState(zoom, horizontalScrollPx)
    }

    suspend fun scrollToPositionSuspend(pageIndex: Int, scrollOffsetPx: Int = 0) {
        scrollToPage(pageIndex, animated = false)
    }

    fun screenToPdfPoints(pageIndex: Int, screenOffset: Offset): Offset

    fun pdfPointsToScreen(pageIndex: Int, pdfOffset: Offset): Offset
}

/**
 * Implementation of [PdfViewportController] with spring-back physics,
 * gesture handling, and coordinate mapping.
 */
@Stable
class PdfViewportControllerImpl(
    override val listState: LazyListState,
    override val horizontalScrollState: ScrollState,
    val sessionProvider: () -> PdfDocumentSession?,
    val pageCountProvider: () -> Int,
    val scope: CoroutineScope,
    val minZoomOverscroll: Float = 0.85f,
    val minZoomResting: Float = 1.0f,
    val maxZoomResting: Float = com.mattar.app.pdf.TiledPageLayout.MAX_ZOOM_RESTING,
    val maxZoomOverscroll: Float = com.mattar.app.pdf.TiledPageLayout.MAX_ZOOM_OVERSCROLL,
) : PdfViewportController {
    private val zoomAnimatable = Animatable(1.0f)

    private val _zoomState = MutableStateFlow(1.0f)
    override val zoomState: StateFlow<Float> = _zoomState.asStateFlow()

    private val _currentPageState = MutableStateFlow(0)
    override val currentPageState: StateFlow<Int> = _currentPageState.asStateFlow()

    private val _pageCountState = MutableStateFlow(0)
    override val pageCountState: StateFlow<Int> = _pageCountState.asStateFlow()

    private val backStack = ArrayDeque<Int>()
    private val forwardStack = ArrayDeque<Int>()

    private val _previousPageBeforeJump = MutableStateFlow<Int?>(null)
    override val previousPageBeforeJump: StateFlow<Int?> = _previousPageBeforeJump.asStateFlow()

    private val _nextPageAfterJumpBack = MutableStateFlow<Int?>(null)
    override val nextPageAfterJumpBack: StateFlow<Int?> = _nextPageAfterJumpBack.asStateFlow()

    internal var fitToWidthLocked: Boolean = false
    internal var horizontalPagerActive: Boolean = false
    internal var pagerJumpHandler: ((Int, Boolean) -> Unit)? = null
    internal var pagerJumpSuspendHandler: (suspend (Int, Boolean) -> Unit)? = null
    internal var pagerTwoFingerStepHandler: ((Int) -> Unit)? = null
    internal var activePagerScrollStates: Pair<ScrollState, ScrollState>? = null

    private fun pushBoundedHistory(stack: ArrayDeque<Int>, page: Int) {
        if (page < 0) return
        if (stack.lastOrNull() == page) return
        stack.addLast(page)
        while (stack.size > MAX_JUMP_HISTORY_ENTRIES) {
            stack.removeFirst()
        }
    }

    private fun syncJumpHistoryFlows() {
        _previousPageBeforeJump.value = backStack.lastOrNull()
        _nextPageAfterJumpBack.value = forwardStack.lastOrNull()
    }

    override fun recordJumpOrigin(fromPage: Int) {
        if (fromPage < 0) return
        pushBoundedHistory(backStack, fromPage)
        forwardStack.clear()
        syncJumpHistoryFlows()
    }

    override fun stepJumpBack(fromCurrentPage: Int): Int? {
        val target = backStack.removeLastOrNull() ?: return null
        if (fromCurrentPage >= 0 && fromCurrentPage != target) {
            pushBoundedHistory(forwardStack, fromCurrentPage)
        }
        syncJumpHistoryFlows()
        return target
    }

    override fun stepJumpForward(fromCurrentPage: Int): Int? {
        val target = forwardStack.removeLastOrNull() ?: return null
        if (fromCurrentPage >= 0 && fromCurrentPage != target) {
            pushBoundedHistory(backStack, fromCurrentPage)
        }
        syncJumpHistoryFlows()
        return target
    }

    override fun clearJumpBack() {
        backStack.clear()
        forwardStack.clear()
        syncJumpHistoryFlows()
    }

    private companion object {
        private const val MAX_JUMP_HISTORY_ENTRIES = 20
    }

    internal fun updateCurrentPageFromPager(page: Int) {
        if (horizontalPagerActive) {
            _currentPageState.value = page.coerceIn(0, (pageCountProvider() - 1).coerceAtLeast(0))
        }
    }

    override val zoom: Float get() = zoomAnimatable.value
    override val currentPage: Int get() = _currentPageState.value
    override val pageCount: Int get() = _pageCountState.value

    private var viewportWidthPx: Float = 0f
    private var horizontalMarginPx: Float = 0f
    private var lastPinchFocalPoint: Offset? = null
    private var pendingHorizontalScrollTarget: Int? = null
    private var activeZoomJob: Job? = null
    private var pagerTwoFingerSwipeDx: Float = 0f
    private var pagerTwoFingerTurnedInGesture: Boolean = false

    init {
        scope.launch {
            snapshotFlow {
                val info = listState.layoutInfo
                computeVisibleCurrentPage(
                    visibleItems = info.visibleItemsInfo,
                    viewportStartOffset = info.viewportStartOffset,
                    viewportEndOffset = info.viewportEndOffset,
                    canScrollForward = listState.canScrollForward,
                    canScrollBackward = listState.canScrollBackward,
                    fallbackIndex = listState.firstVisibleItemIndex,
                    pageCount = pageCountProvider(),
                )
            }.collect { page ->
                if (!horizontalPagerActive) {
                    _currentPageState.value = page
                }
            }
        }
        scope.launch {
            snapshotFlow { pageCountProvider() }.collect { count ->
                _pageCountState.value = count
            }
        }
        scope.launch {
            snapshotFlow { horizontalScrollState.maxValue }.collect { maxVal ->
                val pending = pendingHorizontalScrollTarget ?: return@collect
                if (maxVal > 0 || pending == 0) {
                    val clamped = pending.coerceIn(0, maxVal)
                    horizontalScrollState.scrollTo(clamped)
                    if (clamped == pending) {
                        pendingHorizontalScrollTarget = null
                    }
                }
            }
        }
    }

    internal fun updateViewportMetrics(viewportWidthPx: Float, horizontalMarginPx: Float) {
        this.viewportWidthPx = viewportWidthPx.coerceAtLeast(0f)
        this.horizontalMarginPx = horizontalMarginPx.coerceAtLeast(0f)
    }

    private fun expectedMaxHorizontalScrollPx(zoomValue: Float): Int {
        if (viewportWidthPx <= 0f) return horizontalScrollState.maxValue.coerceAtLeast(0)
        val availableWidth = (viewportWidthPx - 2f * horizontalMarginPx).coerceAtLeast(0f)
        val totalRowWidth = availableWidth * zoomValue + 2f * horizontalMarginPx
        return (totalRowWidth - viewportWidthPx).coerceAtLeast(0f).roundToInt()
    }

    private suspend fun applyHorizontalScrollTarget(targetX: Int) {
        val currentMax = horizontalScrollState.maxValue.coerceAtLeast(0)
        val safeTarget = targetX.coerceAtLeast(0)
        if (safeTarget <= currentMax) {
            pendingHorizontalScrollTarget = null
            horizontalScrollState.scrollTo(safeTarget)
        } else {
            pendingHorizontalScrollTarget = safeTarget
            horizontalScrollState.scrollTo(currentMax)
        }
    }

    private suspend fun applyAnchoredScrollCompensation(
        oldZoom: Float,
        newZoom: Float,
        focalPoint: Offset,
        panDelta: Offset = Offset.Zero,
    ) {
        if (oldZoom <= 0f || newZoom <= 0f) return
        if (horizontalPagerActive) {
            val pagerScrolls = activePagerScrollStates
            if (pagerScrolls != null) {
                val (vScroll, hScroll) = pagerScrolls
                val zoomRatio = if (oldZoom > 0f) newZoom / oldZoom else 1f
                if (zoomRatio != 1f || panDelta != Offset.Zero) {
                    val vMax = vScroll.maxValue.coerceAtLeast(0)
                    val hMax = hScroll.maxValue.coerceAtLeast(0)
                    val targetV = (((vScroll.value + focalPoint.y) * zoomRatio) - focalPoint.y - panDelta.y)
                        .roundToInt()
                        .coerceIn(0, vMax)
                    val targetH = (((hScroll.value + focalPoint.x) * zoomRatio) - focalPoint.x - panDelta.x)
                        .roundToInt()
                        .coerceIn(0, hMax)
                    if (vMax > 0) vScroll.scrollTo(targetV)
                    if (hMax > 0) hScroll.scrollTo(targetH)
                }
            }
            // In unzoomed horizontal single-page mode (e.g. Annotate mode where 1-finger draws),
            // let a deliberate 2-finger horizontal swipe turn to the previous/next page.
            val zoomChange = newZoom / oldZoom
            if (newZoom <= 1.01f && !pagerTwoFingerTurnedInGesture && kotlin.math.abs(zoomChange - 1f) < 0.04f) {
                pagerTwoFingerSwipeDx += panDelta.x
                val swipeThresholdPx = (viewportWidthPx * 0.18f).coerceIn(96f, 180f)
                if (kotlin.math.abs(pagerTwoFingerSwipeDx) >= swipeThresholdPx) {
                    val delta = if (pagerTwoFingerSwipeDx < 0f) 1 else -1
                    pagerTwoFingerTurnedInGesture = true
                    pagerTwoFingerSwipeDx = 0f
                    val stepHandler = pagerTwoFingerStepHandler
                    if (stepHandler != null) {
                        stepHandler(delta)
                    } else {
                        val count = pageCountProvider()
                        val targetPage = (_currentPageState.value + delta).coerceIn(0, (count - 1).coerceAtLeast(0))
                        if (targetPage != _currentPageState.value) {
                            pagerJumpHandler?.invoke(targetPage, true)
                        }
                    }
                }
            }
            return
        }

        val currentScrollX = (pendingHorizontalScrollTarget ?: horizontalScrollState.value).toFloat()
        val maxScrollX = if (fitToWidthLocked && newZoom <= 1.01f) {
            0
        } else {
            expectedMaxHorizontalScrollPx(newZoom)
        }
        val targetX = computeAnchoredHorizontalScrollPx(
            currentScrollX = currentScrollX,
            focalX = focalPoint.x,
            panX = panDelta.x,
            oldZoom = oldZoom,
            newZoom = newZoom,
            viewportWidthPx = viewportWidthPx,
            horizontalMarginPx = horizontalMarginPx,
            maxScrollX = maxScrollX,
        )
        applyHorizontalScrollTarget(targetX)

        val layoutInfo = listState.layoutInfo
        val targetVertical = computeAnchoredVerticalScrollTarget(
            visibleItems = layoutInfo.visibleItemsInfo,
            viewportStartOffset = layoutInfo.viewportStartOffset,
            mainAxisItemSpacing = layoutInfo.mainAxisItemSpacing,
            fallbackIndex = listState.firstVisibleItemIndex,
            fallbackScrollOffset = listState.firstVisibleItemScrollOffset,
            pageCount = pageCountProvider(),
            focalY = focalPoint.y,
            panY = panDelta.y,
            oldZoom = oldZoom,
            newZoom = newZoom,
        )
        if (targetVertical != null && layoutInfo.totalItemsCount > 0) {
            listState.scrollToItem(targetVertical.index, targetVertical.scrollOffset)
        }
    }

    override fun setZoom(zoom: Float) {
        val clamped = zoom.coerceIn(minZoomOverscroll, maxZoomOverscroll)
        activeZoomJob?.cancel()
        activeZoomJob = scope.launch {
            zoomAnimatable.snapTo(clamped)
            _zoomState.value = clamped
            if (clamped <= minZoomResting) {
                pendingHorizontalScrollTarget = null
                if (horizontalScrollState.value != 0) {
                    horizontalScrollState.scrollTo(0)
                }
            }
        }
    }

    override fun restoreViewportState(zoom: Float, horizontalScrollPx: Int) {
        val clampedZoom = zoom.coerceIn(minZoomResting, maxZoomResting)
        val safeScrollX = if (clampedZoom <= minZoomResting) 0 else horizontalScrollPx.coerceAtLeast(0)
        _zoomState.value = clampedZoom
        activeZoomJob?.cancel()
        activeZoomJob = scope.launch {
            restoreViewportStateSuspend(clampedZoom, safeScrollX)
        }
    }

    override suspend fun restoreViewportStateSuspend(zoom: Float, horizontalScrollPx: Int) {
        val clampedZoom = zoom.coerceIn(minZoomResting, maxZoomResting)
        val safeScrollX = if (clampedZoom <= minZoomResting) 0 else horizontalScrollPx.coerceAtLeast(0)
        activeZoomJob?.cancel()
        activeZoomJob = null
        _zoomState.value = clampedZoom
        zoomAnimatable.snapTo(clampedZoom)
        if (horizontalPagerActive) {
            activePagerScrollStates?.second?.let { pagerH ->
                pagerH.scrollTo(safeScrollX.coerceIn(0, pagerH.maxValue.coerceAtLeast(0)))
            }
        } else {
            applyHorizontalScrollTarget(safeScrollX)
        }
    }

    override suspend fun scrollToPositionSuspend(pageIndex: Int, scrollOffsetPx: Int) {
        val count = pageCountProvider()
        if (count <= 0) return
        val target = pageIndex.coerceIn(0, count - 1)
        val safeOffset = scrollOffsetPx.coerceAtLeast(0)
        val suspendPagerHandler = pagerJumpSuspendHandler
        val pagerHandler = pagerJumpHandler
        if (horizontalPagerActive) {
            if (suspendPagerHandler != null) {
                suspendPagerHandler(target, false)
            } else if (pagerHandler != null) {
                pagerHandler(target, false)
            }
            _currentPageState.value = target
            return
        }
        listState.scrollToItem(target, safeOffset)
        _currentPageState.value = target
    }

    internal fun cancelActiveAnimations() {
        activeZoomJob?.cancel()
        activeZoomJob = null
        pendingHorizontalScrollTarget = null
    }

    override fun setZoom(scale: Float, pivot: Offset) {
        val clamped = scale.coerceIn(minZoomOverscroll, maxZoomOverscroll)
        activeZoomJob?.cancel()
        activeZoomJob = scope.launch {
            val oldZoom = zoomAnimatable.value
            zoomAnimatable.snapTo(clamped)
            _zoomState.value = clamped
            applyAnchoredScrollCompensation(
                oldZoom = oldZoom,
                newZoom = clamped,
                focalPoint = pivot,
            )
            if (clamped <= minZoomResting) {
                pendingHorizontalScrollTarget = null
                if (horizontalScrollState.value != 0) {
                    horizontalScrollState.scrollTo(0)
                }
            }
        }
    }

    override fun animateZoom(targetZoom: Float, animationSpec: AnimationSpec<Float>?) {
        animateZoomInternal(targetZoom = targetZoom, animationSpec = animationSpec, pivot = null)
    }

    private fun animateZoomInternal(
        targetZoom: Float,
        animationSpec: AnimationSpec<Float>?,
        pivot: Offset?,
    ) {
        val spec = animationSpec ?: com.mattar.app.designsystem.theme.MattarMotion.defaultSpatialSpec()
        val clamped = targetZoom.coerceIn(minZoomResting, maxZoomResting)
        activeZoomJob?.cancel()
        activeZoomJob = scope.launch {
            pendingHorizontalScrollTarget = null
            val startZoom = zoomAnimatable.value
            val startScrollX = horizontalScrollState.value.toFloat()
            val startLayoutInfo = listState.layoutInfo
            val startVisibleItems = startLayoutInfo.visibleItemsInfo.toList()
            val startViewportStartOffset = startLayoutInfo.viewportStartOffset
            val startSpacing = startLayoutInfo.mainAxisItemSpacing
            val startIndex = listState.firstVisibleItemIndex
            val startOffset = listState.firstVisibleItemScrollOffset
            val count = pageCountProvider()
            val startPagerV = activePagerScrollStates?.first?.value?.toFloat() ?: 0f
            val startPagerH = activePagerScrollStates?.second?.value?.toFloat() ?: 0f

            zoomAnimatable.animateTo(clamped, spec) {
                _zoomState.value = value
                if (pivot != null && startZoom > 0f && value > 0f) {
                    if (horizontalPagerActive) {
                        val pagerScrolls = activePagerScrollStates
                        if (pagerScrolls != null) {
                            val ratio = value / startZoom
                            val (vScroll, hScroll) = pagerScrolls
                            val vTarget = (((startPagerV + pivot.y) * ratio) - pivot.y).coerceIn(0f, vScroll.maxValue.toFloat())
                            val hTarget = (((startPagerH + pivot.x) * ratio) - pivot.x).coerceIn(0f, hScroll.maxValue.toFloat())
                            vScroll.dispatchRawDelta(vTarget - vScroll.value)
                            hScroll.dispatchRawDelta(hTarget - hScroll.value)
                        }
                    } else {
                        val maxScrollX = expectedMaxHorizontalScrollPx(value)
                        val targetX = computeAnchoredHorizontalScrollPx(
                            currentScrollX = startScrollX,
                            focalX = pivot.x,
                            panX = 0f,
                            oldZoom = startZoom,
                            newZoom = value,
                            viewportWidthPx = viewportWidthPx,
                            horizontalMarginPx = horizontalMarginPx,
                            maxScrollX = maxScrollX,
                        )
                        val currentMax = horizontalScrollState.maxValue.coerceAtLeast(0)
                        if (targetX <= currentMax) {
                            pendingHorizontalScrollTarget = null
                            horizontalScrollState.dispatchRawDelta((targetX - horizontalScrollState.value).toFloat())
                        } else {
                            pendingHorizontalScrollTarget = targetX
                            horizontalScrollState.dispatchRawDelta((currentMax - horizontalScrollState.value).toFloat())
                        }
                    }
                }
            }
            _zoomState.value = clamped
            if (pivot != null && startZoom > 0f) {
                if (horizontalPagerActive) {
                    val pagerScrolls = activePagerScrollStates
                    if (pagerScrolls != null) {
                        val ratio = clamped / startZoom
                        val (vScroll, hScroll) = pagerScrolls
                        val vTarget = (((startPagerV + pivot.y) * ratio) - pivot.y).roundToInt().coerceIn(0, vScroll.maxValue.coerceAtLeast(0))
                        val hTarget = (((startPagerH + pivot.x) * ratio) - pivot.x).roundToInt().coerceIn(0, hScroll.maxValue.coerceAtLeast(0))
                        vScroll.scrollTo(vTarget)
                        hScroll.scrollTo(hTarget)
                    }
                } else {
                    val finalMaxScrollX = expectedMaxHorizontalScrollPx(clamped)
                    val finalTargetX = computeAnchoredHorizontalScrollPx(
                        currentScrollX = startScrollX,
                        focalX = pivot.x,
                        panX = 0f,
                        oldZoom = startZoom,
                        newZoom = clamped,
                        viewportWidthPx = viewportWidthPx,
                        horizontalMarginPx = horizontalMarginPx,
                        maxScrollX = finalMaxScrollX,
                    )
                    applyHorizontalScrollTarget(finalTargetX)

                    val finalVertical = computeAnchoredVerticalScrollTarget(
                        visibleItems = startVisibleItems,
                        viewportStartOffset = startViewportStartOffset,
                        mainAxisItemSpacing = startSpacing,
                        fallbackIndex = startIndex,
                        fallbackScrollOffset = startOffset,
                        pageCount = count,
                        focalY = pivot.y,
                        panY = 0f,
                        oldZoom = startZoom,
                        newZoom = clamped,
                    )
                    if (finalVertical != null && startLayoutInfo.totalItemsCount > 0) {
                        listState.scrollToItem(finalVertical.index, finalVertical.scrollOffset)
                    }
                }
            }
            if (clamped <= minZoomResting) {
                pendingHorizontalScrollTarget = null
                if (!horizontalPagerActive && horizontalScrollState.value != 0) {
                    horizontalScrollState.animateScrollTo(0)
                }
            }
        }
    }

    override fun resetZoom() {
        val centerPivot = if (viewportWidthPx > 0f) {
            val viewportHeight = (listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset)
                .toFloat()
                .coerceAtLeast(0f)
            Offset(viewportWidthPx / 2f, viewportHeight / 2f)
        } else {
            null
        }
        animateZoomInternal(targetZoom = 1.0f, animationSpec = null, pivot = centerPivot)
    }

    override fun toggleZoom(focalPoint: Offset) {
        val targetZoom = if (zoom > 1.15f) 1.0f else 2.0f
        animateZoomInternal(targetZoom = targetZoom, animationSpec = null, pivot = focalPoint)
    }

    fun applyZoomDelta(
        factor: Float,
        focalPoint: Offset = Offset.Zero,
        panDelta: Offset = Offset.Zero,
    ) {
        if (factor <= 0f) return
        lastPinchFocalPoint = focalPoint
        activeZoomJob?.cancel()
        activeZoomJob = scope.launch {
            val current = zoomAnimatable.value
            val next = (current * factor).coerceIn(minZoomOverscroll, maxZoomOverscroll)
            zoomAnimatable.snapTo(next)
            _zoomState.value = next
            applyAnchoredScrollCompensation(
                oldZoom = current,
                newZoom = next,
                focalPoint = focalPoint,
                panDelta = panDelta,
            )
        }
    }

    fun onPinchGestureEnded() {
        pagerTwoFingerSwipeDx = 0f
        pagerTwoFingerTurnedInGesture = false
        val current = zoomAnimatable.value
        val pivot = lastPinchFocalPoint
        if (current <= minZoomResting) {
            pendingHorizontalScrollTarget = null
        }
        if (current < minZoomResting) {
            animateZoomInternal(targetZoom = minZoomResting, animationSpec = null, pivot = pivot)
        } else if (current > maxZoomResting) {
            animateZoomInternal(targetZoom = maxZoomResting, animationSpec = null, pivot = pivot)
        }
    }

    override fun scrollToPage(pageIndex: Int) {
        scrollToPage(pageIndex, animated = false)
    }

    override fun scrollToPage(pageIndex: Int, animated: Boolean) {
        val count = pageCountProvider()
        if (count <= 0) return
        val target = pageIndex.coerceIn(0, count - 1)
        val pagerHandler = pagerJumpHandler
        if (horizontalPagerActive && pagerHandler != null) {
            pagerHandler(target, animated)
            _currentPageState.value = target
            return
        }
        scope.launch {
            if (animated) {
                listState.animateScrollToItem(target)
            } else {
                listState.scrollToItem(target)
            }
            _currentPageState.value = target
        }
    }

    override fun animateScrollToPage(pageIndex: Int) {
        scrollToPage(pageIndex, animated = true)
    }

    override fun screenToPdfPoints(pageIndex: Int, screenOffset: Offset): Offset {
        sessionProvider() ?: return screenOffset
        // Default scale assuming standard width calculation
        val currentZoom = zoom
        val safeScale = (1.0f * currentZoom).coerceAtLeast(0.001f)
        return Offset(screenOffset.x / safeScale, screenOffset.y / safeScale)
    }

    override fun pdfPointsToScreen(pageIndex: Int, pdfOffset: Offset): Offset {
        val currentZoom = zoom
        return Offset(pdfOffset.x * currentZoom, pdfOffset.y * currentZoom)
    }
}

@Composable
fun rememberPdfViewportController(
    sessionProvider: () -> PdfDocumentSession?,
    pageCountProvider: () -> Int,
    listState: LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    horizontalScrollState: ScrollState = rememberScrollState(),
): PdfViewportController {
    val scope = rememberCoroutineScope()
    val controller = remember(listState, horizontalScrollState, scope) {
        PdfViewportControllerImpl(
            listState = listState,
            horizontalScrollState = horizontalScrollState,
            sessionProvider = sessionProvider,
            pageCountProvider = pageCountProvider,
            scope = scope,
        )
    }
    DisposableEffect(controller) {
        onDispose {
            controller.cancelActiveAnimations()
        }
    }
    return controller
}

/**
 * Modifier detecting multi-touch pinch-to-zoom gestures with rubber-banding at boundaries
 * ([0.85f] to [3.2f]), focal-point anchoring, two-finger panning, and smooth spring-back
 * to [1.0f] .. [3.0f].
 */
fun Modifier.pdfViewportPinchGesture(
    controller: PdfViewportControllerImpl,
): Modifier = this.pointerInput(controller) {
    awaitEachGesture {
        var isPinching = false
        do {
            // Listen on Initial pass so 2-finger pan/scroll and pinch-zoom always work
            // even while a 1-finger annotation/drawing/markup tool is active on child pages.
            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
            val downPointers = event.changes.filter { it.pressed }

            if (downPointers.size >= 2) {
                isPinching = true
                val first = downPointers[0]
                val second = downPointers[1]
                if (first.previousPressed && second.previousPressed) {
                    val p1 = first.position
                    val p2 = second.position
                    val prevP1 = first.previousPosition
                    val prevP2 = second.previousPosition

                    val currentDist = (p1 - p2).getDistance()
                    val prevDist = (prevP1 - prevP2).getDistance()

                    val factor = if (prevDist > 1f && currentDist > 1f) {
                        currentDist / prevDist
                    } else {
                        1f
                    }
                    val currentCentroid = (p1 + p2) / 2f
                    val prevCentroid = (prevP1 + prevP2) / 2f
                    val panDelta = currentCentroid - prevCentroid
                    controller.applyZoomDelta(
                        factor = factor,
                        focalPoint = currentCentroid,
                        panDelta = panDelta,
                    )
                    downPointers.forEach { it.consume() }
                } else {
                    downPointers.forEach { it.consume() }
                }
            } else if (isPinching) {
                // Drain remaining single finger after a 2-finger gesture without letting it
                // trigger an accidental 1-finger stroke until all fingers lift.
                downPointers.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })

        if (isPinching) {
            controller.onPinchGestureEnded()
        }
    }
}

/**
 * Single-finger drag detector for annotation/drawing/markup tools that yields cleanly to
 * 2-finger pan/scroll and pinch-zoom.
 *
 * - Never starts a drag when 2+ pointers are down or when a pointer is already consumed.
 * - Immediately cancels (and never commits) an in-progress 1-finger stroke if a 2nd finger
 *   touches down, then waits until all pointers lift so no stray stroke starts on release.
 */
suspend fun PointerInputScope.detectSingleFingerDragGestures(
    onDragStart: (Offset) -> Unit = {},
    onDragEnd: () -> Unit = {},
    onDragCancel: () -> Unit = {},
    onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit,
) {
    val touchSlop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        val pointerId = down.id
        val startPosition = down.position
        var dragStarted = false
        var cancelledByMultiTouch = false

        while (true) {
            val event = awaitPointerEvent()
            val pressedPointers = event.changes.filter { it.pressed }

            if (pressedPointers.size >= 2) {
                if (dragStarted) {
                    onDragCancel()
                }
                cancelledByMultiTouch = true
                break
            }

            val change = event.changes.firstOrNull { it.id == pointerId }
            if (change == null || !change.pressed) {
                if (dragStarted) {
                    onDragEnd()
                }
                break
            }

            if (change.isConsumed) {
                if (dragStarted) {
                    onDragCancel()
                }
                cancelledByMultiTouch = true
                break
            }

            val delta = change.position - change.previousPosition
            if (!dragStarted) {
                if ((change.position - startPosition).getDistance() >= touchSlop) {
                    dragStarted = true
                    onDragStart(startPosition)
                    onDrag(change, change.position - startPosition)
                }
            } else if (delta != Offset.Zero) {
                onDrag(change, delta)
            }
        }

        if (cancelledByMultiTouch) {
            // Drain all remaining pointers until the screen is completely released.
            while (true) {
                val drainEvent = awaitPointerEvent()
                if (drainEvent.changes.none { it.pressed }) break
            }
        }
    }
}

internal data class VerticalScrollTarget(
    val index: Int,
    val scrollOffset: Int,
)

internal fun computeAnchoredHorizontalScrollPx(
    currentScrollX: Float,
    focalX: Float,
    panX: Float,
    oldZoom: Float,
    newZoom: Float,
    viewportWidthPx: Float,
    horizontalMarginPx: Float,
    maxScrollX: Int,
): Int {
    if (oldZoom <= 0f || newZoom <= 0f) return currentScrollX.roundToInt().coerceIn(0, maxScrollX.coerceAtLeast(0))
    val ratio = newZoom / oldZoom
    val safeMax = maxScrollX.coerceAtLeast(0)
    if (viewportWidthPx <= 0f) {
        val raw = (currentScrollX + focalX) * ratio - (focalX + panX)
        return raw.roundToInt().coerceIn(0, safeMax)
    }
    val availableWidth = (viewportWidthPx - 2f * horizontalMarginPx).coerceAtLeast(0f)
    val oldRowWidth = availableWidth * oldZoom + 2f * horizontalMarginPx
    val newRowWidth = availableWidth * newZoom + 2f * horizontalMarginPx
    val oldRowLeftOffset = ((viewportWidthPx - oldRowWidth) / 2f).coerceAtLeast(0f)
    val newRowLeftOffset = ((viewportWidthPx - newRowWidth) / 2f).coerceAtLeast(0f)
    val pageXAtOldZoom = currentScrollX + focalX - oldRowLeftOffset - horizontalMarginPx
    val desiredScrollX = newRowLeftOffset + horizontalMarginPx + pageXAtOldZoom * ratio - (focalX + panX)
    return desiredScrollX.roundToInt().coerceIn(0, safeMax)
}

internal fun computeAnchoredVerticalScrollTarget(
    visibleItems: List<LazyListItemInfo>,
    viewportStartOffset: Int,
    mainAxisItemSpacing: Int,
    fallbackIndex: Int,
    fallbackScrollOffset: Int,
    pageCount: Int,
    focalY: Float,
    panY: Float,
    oldZoom: Float,
    newZoom: Float,
): VerticalScrollTarget? {
    if (pageCount <= 0 || oldZoom <= 0f || newZoom <= 0f) return null
    val ratio = newZoom / oldZoom
    val maxIndex = (pageCount - 1).coerceAtLeast(0)

    if (visibleItems.isEmpty()) {
        val safeIndex = fallbackIndex.coerceIn(0, maxIndex)
        val rawOffset = (fallbackScrollOffset + focalY) * ratio - (focalY + panY)
        return VerticalScrollTarget(
            index = safeIndex,
            scrollOffset = rawOffset.roundToInt().coerceAtLeast(0),
        )
    }

    val anchorItem = visibleItems.firstOrNull { item ->
        val topInViewport = item.offset - viewportStartOffset
        val bottomInViewport = topInViewport + item.size
        focalY >= topInViewport && focalY <= bottomInViewport
    } ?: visibleItems.minByOrNull { item ->
        val topInViewport = item.offset - viewportStartOffset
        val bottomInViewport = topInViewport + item.size
        when {
            focalY < topInViewport -> topInViewport - focalY
            focalY > bottomInViewport -> focalY - bottomInViewport
            else -> 0f
        }
    } ?: return null

    val oldItemTopInViewport = (anchorItem.offset - viewportStartOffset).toFloat()
    val yWithinItem = focalY - oldItemTopInViewport
    val newYWithinItem = yWithinItem * ratio
    val desiredItemTopInViewport = (focalY + panY) - newYWithinItem

    var targetIndex = anchorItem.index.coerceIn(0, maxIndex)
    var desiredScrollOffset = (-viewportStartOffset - desiredItemTopInViewport)

    val sizeByIndex = visibleItems.associate { it.index to it.size }
    val fallbackItemSize = anchorItem.size.coerceAtLeast(1)

    while (desiredScrollOffset < 0f && targetIndex > 0) {
        val prevIndex = targetIndex - 1
        val prevItemNewSize = (sizeByIndex[prevIndex] ?: fallbackItemSize) * ratio
        desiredScrollOffset += prevItemNewSize + mainAxisItemSpacing
        targetIndex = prevIndex
    }

    while (targetIndex < maxIndex) {
        val curItemNewSize = (sizeByIndex[targetIndex] ?: fallbackItemSize) * ratio + mainAxisItemSpacing
        if (desiredScrollOffset < curItemNewSize) break
        desiredScrollOffset -= curItemNewSize
        targetIndex += 1
    }

    return VerticalScrollTarget(
        index = targetIndex.coerceIn(0, maxIndex),
        scrollOffset = desiredScrollOffset.roundToInt().coerceAtLeast(0),
    )
}

internal fun computeVisibleCurrentPage(
    visibleItems: List<LazyListItemInfo>,
    viewportStartOffset: Int,
    viewportEndOffset: Int,
    canScrollForward: Boolean,
    canScrollBackward: Boolean,
    fallbackIndex: Int,
    pageCount: Int,
): Int {
    val safeCount = pageCount.coerceAtLeast(1)
    if (visibleItems.isEmpty()) return fallbackIndex.coerceIn(0, safeCount - 1)
    if (!canScrollBackward) return visibleItems.first().index.coerceIn(0, safeCount - 1)
    if (!canScrollForward) {
        val last = visibleItems.last()
        val viewportCenter = (viewportStartOffset + viewportEndOffset) / 2
        if (last.offset <= viewportCenter || (last.offset + last.size) <= viewportEndOffset + 8) {
            return last.index.coerceIn(0, safeCount - 1)
        }
    }
    val viewportCenter = (viewportStartOffset + viewportEndOffset) / 2
    val centerItem = visibleItems.firstOrNull { item ->
        viewportCenter in item.offset..(item.offset + item.size)
    }
    if (centerItem != null) {
        return centerItem.index.coerceIn(0, safeCount - 1)
    }
    val best = visibleItems.maxByOrNull { item ->
        val visTop = maxOf(item.offset, viewportStartOffset)
        val visBottom = minOf(item.offset + item.size, viewportEndOffset)
        (visBottom - visTop).coerceAtLeast(0)
    }
    return (best?.index ?: fallbackIndex).coerceIn(0, safeCount - 1)
}
