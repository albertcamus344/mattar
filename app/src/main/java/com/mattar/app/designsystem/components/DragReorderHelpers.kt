package com.mattar.app.designsystem.components

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import kotlin.math.abs

/** Tighter inner hit-box band fraction shared by drag-and-drop reorder surfaces. */
const val TightListSwapBandFraction: Float = 0.22f

/** Tighter inner 2D hit-box band fraction shared by drag-and-drop grid reorder surfaces. */
const val TightGridSwapBandFraction: Float = 0.22f

/**
 * Computes the single-axis `graphicsLayer` translation needed to keep a dragged item pinned at
 * [dragVisualOrigin] in viewport space even before a reorder swap updates [currentItemOffset].
 */
fun computeViewportDragVisualOffset(
    currentItemOffset: Float,
    dragVisualOrigin: Float,
): Float = dragVisualOrigin - currentItemOffset

/**
 * Computes the 2D `graphicsLayer` translation needed to keep a dragged grid item pinned at
 * [dragVisualOrigin] in viewport space even before a reorder swap updates [currentItemOffset].
 */
fun computeViewportDragVisualOffset(
    currentItemOffset: IntOffset,
    dragVisualOrigin: Offset,
): Offset = Offset(
    x = dragVisualOrigin.x - currentItemOffset.x,
    y = dragVisualOrigin.y - currentItemOffset.y,
)

/**
 * Computes the per-frame auto-scroll delta (in pixels) when a dragged item approaches the
 * leading or trailing edge of a scrollable viewport.
 */
fun computeEdgeAutoScrollDelta(
    draggedStart: Float,
    draggedEnd: Float,
    viewportStart: Float,
    viewportEnd: Float,
    edgeMarginPx: Float,
    maxAutoScrollPx: Float,
): Float {
    if (edgeMarginPx <= 0f || maxAutoScrollPx <= 0f) return 0f
    return when {
        draggedEnd > viewportEnd - edgeMarginPx ->
            ((draggedEnd - (viewportEnd - edgeMarginPx)) / edgeMarginPx)
                .coerceIn(0f, 1f) * maxAutoScrollPx
        draggedStart < viewportStart + edgeMarginPx ->
            -(((viewportStart + edgeMarginPx) - draggedStart) / edgeMarginPx)
                .coerceIn(0f, 1f) * maxAutoScrollPx
        else -> 0f
    }
}

/**
 * Finds the first visible list item whose inner main-axis band contains [draggedCenter],
 * excluding [currentIndex]. Works for both vertical (`LazyColumn`) and horizontal (`LazyRow`) lists.
 */
fun findListSwapTarget(
    visibleItems: List<LazyListItemInfo>,
    currentIndex: Int,
    itemCount: Int,
    draggedCenter: Float,
    bandFraction: Float = 0.15f,
): LazyListItemInfo? {
    val upperFraction = 1f - bandFraction
    return visibleItems.firstOrNull { item ->
        item.index != currentIndex &&
            item.index in 0 until itemCount &&
            draggedCenter >= item.offset + item.size * bandFraction &&
            draggedCenter <= item.offset + item.size * upperFraction
    }
}

/**
 * Finds the first visible grid item whose inner 2D hit box contains ([draggedCenterX], [draggedCenterY]),
 * excluding [currentIndex].
 */
fun findGridSwapTarget(
    visibleItems: List<LazyGridItemInfo>,
    currentIndex: Int,
    itemCount: Int,
    draggedCenterX: Float,
    draggedCenterY: Float,
    bandFraction: Float = 0.12f,
): LazyGridItemInfo? {
    val upperFraction = 1f - bandFraction
    return visibleItems.firstOrNull { item ->
        item.index != currentIndex &&
            item.index in 0 until itemCount &&
            draggedCenterX >= item.offset.x + item.size.width * bandFraction &&
            draggedCenterX <= item.offset.x + item.size.width * upperFraction &&
            draggedCenterY >= item.offset.y + item.size.height * bandFraction &&
            draggedCenterY <= item.offset.y + item.size.height * upperFraction
    }
}

/**
 * Tight-band wrapper over [findListSwapTarget] for smooth zero-jump reordering across list queues.
 */
fun findTightListSwapTarget(
    visibleItems: List<LazyListItemInfo>,
    currentIndex: Int,
    itemCount: Int,
    draggedCenter: Float,
    bandFraction: Float = TightListSwapBandFraction,
): LazyListItemInfo? = findListSwapTarget(
    visibleItems = visibleItems,
    currentIndex = currentIndex,
    itemCount = itemCount,
    draggedCenter = draggedCenter,
    bandFraction = bandFraction,
)

/**
 * Runs a frame-paced edge auto-scroll loop while a drag gesture is active, re-evaluating item
 * swaps on every auto-scroll tick so stationary edge holds continuously reorder items.
 */
suspend fun runEdgeAutoScrollLoop(
    isActive: () -> Boolean,
    computeScrollDelta: () -> Float,
    scrollBy: suspend (Float) -> Float,
    onScrolled: (Float) -> Unit,
    onEvaluateSwap: () -> Unit,
    awaitFrame: suspend () -> Unit = { withFrameNanos { } },
) {
    while (isActive()) {
        awaitFrame()
        if (!isActive()) break
        val scrollDelta = computeScrollDelta()
        if (abs(scrollDelta) > 0.5f) {
            val consumed = scrollBy(scrollDelta)
            if (abs(consumed) > 0.1f) {
                onScrolled(consumed)
                onEvaluateSwap()
            }
        }
    }
}
