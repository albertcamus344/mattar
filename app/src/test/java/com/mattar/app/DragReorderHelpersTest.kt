package com.mattar.app

import androidx.compose.foundation.lazy.LazyListItemInfo
import com.mattar.app.designsystem.components.computeEdgeAutoScrollDelta
import com.mattar.app.designsystem.components.findListSwapTarget
import com.mattar.app.designsystem.components.runEdgeAutoScrollLoop
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DragReorderHelpersTest {
    private data class FakeListItemInfo(
        override val index: Int,
        override val offset: Int,
        override val size: Int,
        override val key: Any = index,
    ) : LazyListItemInfo

    @Test
    fun computeEdgeAutoScrollDelta_computesSignedEdgeVelocity() {
        val downward = computeEdgeAutoScrollDelta(
            draggedStart = 160f,
            draggedEnd = 200f,
            viewportStart = 0f,
            viewportEnd = 200f,
            edgeMarginPx = 40f,
            maxAutoScrollPx = 10f,
        )
        assertEquals(10f, downward, 0.01f)

        val upward = computeEdgeAutoScrollDelta(
            draggedStart = 0f,
            draggedEnd = 40f,
            viewportStart = 0f,
            viewportEnd = 200f,
            edgeMarginPx = 40f,
            maxAutoScrollPx = 10f,
        )
        assertEquals(-10f, upward, 0.01f)

        val middle = computeEdgeAutoScrollDelta(
            draggedStart = 80f,
            draggedEnd = 120f,
            viewportStart = 0f,
            viewportEnd = 200f,
            edgeMarginPx = 40f,
            maxAutoScrollPx = 10f,
        )
        assertEquals(0f, middle, 0.01f)
    }

    @Test
    fun findListSwapTarget_matchesHorizontalCenterWithinInnerBandAndRespectsBounds() {
        // Horizontal LazyRow items: 48px wide with 8px spacing -> [0..48], [56..104], [112..160]
        val visible = listOf(
            FakeListItemInfo(index = 0, offset = 0, size = 48, key = "page-0"),
            FakeListItemInfo(index = 1, offset = 56, size = 48, key = "page-1"),
            FakeListItemInfo(index = 2, offset = 112, size = 48, key = "page-2"),
        )

        // Center of item 1 is 56 + 24 = 80 -> matches item 1 when dragging item 0
        val hitNext = findListSwapTarget(
            visibleItems = visible,
            currentIndex = 0,
            itemCount = 3,
            draggedCenter = 80f,
        )
        assertEquals(1, hitNext?.index)

        // Center inside currentIndex (item 0) -> excluded
        val hitSelf = findListSwapTarget(
            visibleItems = visible,
            currentIndex = 0,
            itemCount = 3,
            draggedCenter = 24f,
        )
        assertNull(hitSelf)

        // Center in the outer 15% dead-zone of item 1 (56 + 48 * 0.15 = 63.2) -> null
        val hitOuterMargin = findListSwapTarget(
            visibleItems = visible,
            currentIndex = 0,
            itemCount = 3,
            draggedCenter = 58f,
        )
        assertNull(hitOuterMargin)

        // Center inside item 2, but itemCount = 2 -> out-of-bounds excluded
        val hitOutOfBounds = findListSwapTarget(
            visibleItems = visible,
            currentIndex = 0,
            itemCount = 2,
            draggedCenter = 136f,
        )
        assertNull(hitOutOfBounds)
    }

    @Test
    fun runEdgeAutoScrollLoop_evaluatesSwapOnEveryConsumedScrollTick() = runTest {
        var ticks = 0
        var totalScrolled = 0f
        var swapEvaluations = 0

        runEdgeAutoScrollLoop(
            isActive = { ticks <= 4 },
            computeScrollDelta = { 8f },
            scrollBy = { delta -> delta },
            onScrolled = { consumed -> totalScrolled += consumed },
            onEvaluateSwap = { swapEvaluations++ },
            awaitFrame = { ticks++ },
        )

        assertEquals(32f, totalScrolled, 0.01f)
        assertEquals(4, swapEvaluations)
        assertTrue(ticks == 5)
    }
}
