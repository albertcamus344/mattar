package com.mattar.app.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Reusable 1D drag-to-reorder state for vertical (`LazyColumn`) and horizontal (`LazyRow`)
 * lists. Delegates viewport translation math, swap hit-testing, and edge auto-scrolling to
 * [DragReorderHelpers.kt].
 */
@Stable
class LazyListDragReorderState<K : Any> internal constructor(
    val listState: LazyListState,
    val isVertical: Boolean,
    internal val edgeMarginPx: Float,
    internal val maxAutoScrollPx: Float,
    private val coroutineScope: CoroutineScope,
    private val haptic: HapticFeedback,
    internal var settleAnimationSpec: AnimationSpec<Float> = spring(),
    internal var isEnabled: Boolean = true,
    internal var itemKeysProvider: () -> List<K>,
    internal var onMove: (fromIndex: Int, toIndex: Int) -> Unit,
) {
    /** Key of the item currently being dragged, or `null` when idle. */
    var draggedKey: K? by mutableStateOf(null)
        private set

    /** Key of the item currently running its post-drop settle animation, or `null`. */
    var settlingKey: K? by mutableStateOf(null)
        private set

    internal var dragVisualOrigin: Float by mutableFloatStateOf(0f)
    internal val settleOffset = Animatable(0f)

    fun isDragging(key: K): Boolean = draggedKey == key

    fun isSettling(key: K): Boolean = settlingKey == key

    internal fun onDragStart(startOffset: Offset) {
        val keys = itemKeysProvider()
        if (keys.size <= 1 || !isEnabled) return
        val padStart = listState.layoutInfo.beforeContentPadding
        val hitPos = (if (isVertical) startOffset.y else startOffset.x) - padStart
        val hit = listState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
            hitPos >= item.offset && hitPos <= item.offset + item.size
        }
        if (hit != null && hit.index in keys.indices) {
            settlingKey = null
            draggedKey = keys[hit.index]
            dragVisualOrigin = hit.offset.toFloat()
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    internal fun onDragDelta(dragAmount: Offset): Boolean {
        val activeKey = draggedKey ?: return false
        if (!isEnabled) {
            settleActiveDrag()
            return false
        }
        dragVisualOrigin += if (isVertical) dragAmount.y else dragAmount.x
        evaluateSwap(activeKey)
        return true
    }

    internal fun evaluateSwap(activeKey: K) {
        val keys = itemKeysProvider()
        val curIdx = keys.indexOf(activeKey)
        if (curIdx < 0) return
        val visible = listState.layoutInfo.visibleItemsInfo
        // Wait for layout to settle on curIdx before allowing another swap.
        val currentInfo = visible.firstOrNull { it.key == activeKey } ?: return
        if (currentInfo.index != curIdx) return
        val draggedCenter = dragVisualOrigin + currentInfo.size / 2f
        val targetInfo = findTightListSwapTarget(
            visibleItems = visible,
            currentIndex = curIdx,
            itemCount = keys.size,
            draggedCenter = draggedCenter,
        )
        if (targetInfo != null) {
            val anchorIdx = listState.firstVisibleItemIndex
            val anchorOffset = listState.firstVisibleItemScrollOffset
            onMove(curIdx, targetInfo.index)
            listState.requestScrollToItem(anchorIdx, anchorOffset)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    internal fun settleActiveDrag() {
        val activeKey = draggedKey ?: return
        val curInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == activeKey }
        val residual = if (curInfo != null) {
            computeViewportDragVisualOffset(
                currentItemOffset = curInfo.offset.toFloat(),
                dragVisualOrigin = dragVisualOrigin,
            )
        } else {
            0f
        }
        settlingKey = activeKey
        draggedKey = null
        coroutineScope.launch {
            settleOffset.snapTo(residual)
            settleOffset.animateTo(
                targetValue = 0f,
                animationSpec = settleAnimationSpec,
            )
            if (settlingKey == activeKey) {
                settlingKey = null
            }
        }
    }

    internal suspend fun runAutoScroll(activeKey: K) {
        runEdgeAutoScrollLoop(
            isActive = { draggedKey == activeKey && isEnabled && itemKeysProvider().contains(activeKey) },
            computeScrollDelta = {
                val layout = listState.layoutInfo
                val curInfo = layout.visibleItemsInfo.firstOrNull { it.key == activeKey }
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
            onEvaluateSwap = { evaluateSwap(activeKey) },
        )
    }
}

@Composable
fun <K : Any> rememberLazyListDragReorderState(
    listState: LazyListState,
    itemKeys: () -> List<K>,
    onMove: (fromIndex: Int, toIndex: Int) -> Unit,
    isVertical: Boolean = true,
    enabled: Boolean = true,
    edgeMargin: Dp = 36.dp,
    maxAutoScroll: Dp = 10.dp,
): LazyListDragReorderState<K> {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val dragScope = rememberCoroutineScope()
    val settleSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val edgeMarginPx = with(density) { edgeMargin.toPx() }
    val maxAutoScrollPx = with(density) { maxAutoScroll.toPx() }

    val state = remember(listState, isVertical, edgeMarginPx, maxAutoScrollPx, dragScope, haptic) {
        LazyListDragReorderState(
            listState = listState,
            isVertical = isVertical,
            edgeMarginPx = edgeMarginPx,
            maxAutoScrollPx = maxAutoScrollPx,
            coroutineScope = dragScope,
            haptic = haptic,
            settleAnimationSpec = settleSpec,
            isEnabled = enabled,
            itemKeysProvider = itemKeys,
            onMove = onMove,
        )
    }
    state.settleAnimationSpec = settleSpec
    state.isEnabled = enabled
    state.itemKeysProvider = itemKeys
    state.onMove = onMove

    LaunchedEffect(state, state.draggedKey) {
        val activeKey = state.draggedKey ?: return@LaunchedEffect
        state.runAutoScroll(activeKey)
    }

    return state
}

/**
 * Attaches long-press drag-to-reorder gesture handling to a `LazyColumn` or `LazyRow`.
 */
fun <K : Any> Modifier.dragReorderContainer(
    state: LazyListDragReorderState<K>,
): Modifier = pointerInput(state, state.isVertical) {
    detectDragGesturesAfterLongPress(
        onDragStart = { startOffset -> state.onDragStart(startOffset) },
        onDrag = { change, dragAmount ->
            if (state.onDragDelta(dragAmount)) {
                change.consume()
            }
        },
        onDragEnd = { state.settleActiveDrag() },
        onDragCancel = { state.settleActiveDrag() },
    )
}

/**
 * Applies drag elevation, viewport-pinned translation, settle animation, and sibling
 * `animateItem()` placement for an item inside a reorderable `LazyColumn` or `LazyRow`.
 */
fun <K : Any> Modifier.dragReorderItem(
    lazyItemScope: LazyItemScope,
    state: LazyListDragReorderState<K>,
    key: K,
    dragScale: Float = 1.02f,
    shadowElevation: Float = 10f,
): Modifier {
    val isDragging = state.isDragging(key)
    val isSettling = state.isSettling(key)
    return this
        .zIndex(if (isDragging || isSettling) 1f else 0f)
        .then(
            when {
                isDragging -> Modifier.graphicsLayer {
                    val curOffset = state.listState.layoutInfo.visibleItemsInfo
                        .firstOrNull { it.key == key }
                        ?.offset
                        ?.toFloat()
                    val delta = if (curOffset != null) {
                        computeViewportDragVisualOffset(curOffset, state.dragVisualOrigin)
                    } else {
                        0f
                    }
                    if (state.isVertical) {
                        translationY = delta
                    } else {
                        translationX = delta
                    }
                    scaleX = dragScale
                    scaleY = dragScale
                    this.shadowElevation = shadowElevation
                }
                isSettling -> Modifier.graphicsLayer {
                    if (state.isVertical) {
                        translationY = state.settleOffset.value
                    } else {
                        translationX = state.settleOffset.value
                    }
                }
                else -> with(lazyItemScope) { Modifier.animateItem() }
            },
        )
}
