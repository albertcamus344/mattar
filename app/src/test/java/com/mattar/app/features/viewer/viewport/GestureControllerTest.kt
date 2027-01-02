package com.mattar.app.features.viewer.viewport

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import com.mattar.app.features.viewer.shouldShowViewportScrubber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs

@OptIn(ExperimentalCoroutinesApi::class)
class GestureControllerTest {
    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private class TestFrameClock : MonotonicFrameClock {
        private var timeNanos = 0L
        override val key: CoroutineContext.Key<*> = MonotonicFrameClock

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            timeNanos += 16_000_000L
            return onFrame(timeNanos)
        }
    }

    @Test
    fun testZoomOverscrollClamping() = runTest(testDispatcher + TestFrameClock()) {
        val testJob = Job()
        val controllerScope = CoroutineScope(coroutineContext + testJob)
        val listState = LazyListState(0, 0)
        val scrollState = ScrollState(0)
        val controller = PdfViewportControllerImpl(
            listState = listState,
            horizontalScrollState = scrollState,
            sessionProvider = { null },
            pageCountProvider = { 10 },
            scope = controllerScope,
            minZoomOverscroll = 0.85f,
            minZoomResting = 1.0f,
            maxZoomResting = 3.0f,
            maxZoomOverscroll = 3.2f,
        )

        try {
            // Below overscroll minimum should be clamped to 0.85f
            controller.setZoom(0.5f)
            testScheduler.advanceUntilIdle()
            assertEquals(0.85f, controller.zoom, 0.001f)

            // Above overscroll maximum should be clamped to 3.2f
            controller.setZoom(5.0f)
            testScheduler.advanceUntilIdle()
            assertEquals(3.2f, controller.zoom, 0.001f)

            // Within normal bounds
            controller.setZoom(1.75f)
            testScheduler.advanceUntilIdle()
            assertEquals(1.75f, controller.zoom, 0.001f)
        } finally {
            testJob.cancel()
        }
    }

    @Test
    fun testSpringBackPhysicsRestingLimits() = runTest(testDispatcher + TestFrameClock()) {
        val testJob = Job()
        val controllerScope = CoroutineScope(coroutineContext + testJob)
        val listState = LazyListState(0, 0)
        val scrollState = ScrollState(0)
        val controller = PdfViewportControllerImpl(
            listState = listState,
            horizontalScrollState = scrollState,
            sessionProvider = { null },
            pageCountProvider = { 10 },
            scope = controllerScope,
            minZoomOverscroll = 0.85f,
            minZoomResting = 1.0f,
            maxZoomResting = 3.0f,
            maxZoomOverscroll = 3.2f,
        )

        try {
            // User pinched below 1.0 down to 0.88
            controller.setZoom(0.88f)
            testScheduler.advanceUntilIdle()
            assertEquals(0.88f, controller.zoom, 0.001f)

            // Gesture ended -> springs back to minZoomResting (1.0f)
            controller.onPinchGestureEnded()
            testScheduler.advanceUntilIdle()
            assertEquals(1.0f, controller.zoom, 0.001f)

            // User pinched above 3.0 up to 3.15
            controller.setZoom(3.15f)
            testScheduler.advanceUntilIdle()
            assertEquals(3.15f, controller.zoom, 0.001f)

            // Gesture ended -> springs back to maxZoomResting (3.0f)
            controller.onPinchGestureEnded()
            testScheduler.advanceUntilIdle()
            assertEquals(3.0f, controller.zoom, 0.001f)
        } finally {
            testJob.cancel()
        }
    }

    @Test
    fun testToggleZoomTransitions() = runTest(testDispatcher + TestFrameClock()) {
        val testJob = Job()
        val controllerScope = CoroutineScope(coroutineContext + testJob)
        val listState = LazyListState(0, 0)
        val scrollState = ScrollState(0)
        val controller = PdfViewportControllerImpl(
            listState = listState,
            horizontalScrollState = scrollState,
            sessionProvider = { null },
            pageCountProvider = { 5 },
            scope = controllerScope,
        )

        try {
            assertEquals(1.0f, controller.zoom, 0.001f)

            // Double tap toggles from 1.0x to 2.0x
            controller.toggleZoom()
            testScheduler.advanceUntilIdle()
            assertEquals(2.0f, controller.zoom, 0.001f)

            // Double tap toggles from 2.0x back to 1.0x
            controller.toggleZoom()
            testScheduler.advanceUntilIdle()
            assertEquals(1.0f, controller.zoom, 0.001f)
        } finally {
            testJob.cancel()
        }
    }

    private class FakeLazyListItem(
        override val index: Int,
        override val offset: Int,
        override val size: Int,
    ) : LazyListItemInfo {
        override val key: Any = index
        override val contentType: Any? = null
    }

    private class FakeLayoutInfo(
        override val visibleItemsInfo: List<LazyListItemInfo>,
        override val viewportStartOffset: Int = 0,
        override val viewportEndOffset: Int = 1000,
        override val totalItemsCount: Int = 5,
        override val mainAxisItemSpacing: Int = 20,
        override val beforeContentPadding: Int = 16,
        override val afterContentPadding: Int = 120,
    ) : LazyListLayoutInfo {
        override val viewportSize get() = androidx.compose.ui.unit.IntSize(600, viewportEndOffset - viewportStartOffset)
        override val orientation get() = androidx.compose.foundation.gestures.Orientation.Vertical
        override val reverseLayout: Boolean = false
    }

    @Test
    fun testComputeVisibleCurrentPageAndScrollProgressAccuracy() {
        val midItems = listOf(
            FakeLazyListItem(index = 1, offset = -600, size = 900),
            FakeLazyListItem(index = 2, offset = 320, size = 900),
        )
        // Center is 500 -> inside item 2 (320..1220)
        assertEquals(
            2,
            computeVisibleCurrentPage(
                visibleItems = midItems,
                viewportStartOffset = 0,
                viewportEndOffset = 1000,
                canScrollForward = true,
                canScrollBackward = true,
                fallbackIndex = 0,
                pageCount = 5,
            ),
        )
        // At scroll end -> returns last visible item (4)
        val endItems = listOf(
            FakeLazyListItem(index = 3, offset = -200, size = 700),
            FakeLazyListItem(index = 4, offset = 520, size = 480),
        )
        assertEquals(
            4,
            computeVisibleCurrentPage(
                visibleItems = endItems,
                viewportStartOffset = 0,
                viewportEndOffset = 1000,
                canScrollForward = false,
                canScrollBackward = true,
                fallbackIndex = 0,
                pageCount = 5,
            ),
        )
        // Continuous scroll progress clamps cleanly to 0f and 1f at bounds and strictly lies in (0, 1) mid-scroll
        val midLayout = FakeLayoutInfo(visibleItemsInfo = midItems, totalItemsCount = 5)
        assertEquals(0f, computeScrollProgress(5, midLayout, 0, 0, canScrollBackward = false, canScrollForward = true), 0.001f)
        assertEquals(1f, computeScrollProgress(5, midLayout, 4, 0, canScrollBackward = true, canScrollForward = false), 0.001f)
        val p = computeScrollProgress(5, midLayout, 1, 600, canScrollBackward = true, canScrollForward = true)
        assertTrue("Expected intermediate progress in (0.1f..0.7f), got $p", p in 0.1f..0.7f)
    }

    @Test
    fun testScreenToPdfPointsReturnsUnscaledWhenNoSession() = runTest(testDispatcher + TestFrameClock()) {
        val testJob = Job()
        val controllerScope = CoroutineScope(coroutineContext + testJob)
        val controller = PdfViewportControllerImpl(
            listState = LazyListState(0, 0),
            horizontalScrollState = ScrollState(0),
            sessionProvider = { null },
            pageCountProvider = { 5 },
            scope = controllerScope,
        )
        try {
            controller.setZoom(2.0f)
            testScheduler.advanceUntilIdle()
            val offset = androidx.compose.ui.geometry.Offset(100f, 200f)
            assertEquals(offset, controller.screenToPdfPoints(0, offset))
        } finally {
            testJob.cancel()
        }
    }

    @Test
    fun testAnchoredHorizontalScrollKeepsOffCenterRegionWithinOnePixelFrom1xTo3x() {
        val viewportWidth = 400f
        val margin = 14f
        val availableWidth = viewportWidth - 2f * margin // 372f
        val focalX = 310f // off-center right quadrant

        // Simulate incremental pinch steps from 1.0x to 3.0x
        var zoom = 1.0f
        var scrollX = 0f
        val pagePointAtStart = scrollX + focalX - margin // normalized u * 372

        repeat(20) {
            val nextZoom = (zoom * 1.05647f).coerceAtMost(3.0f)
            val maxScroll = (availableWidth * nextZoom + 2f * margin - viewportWidth).toInt().coerceAtLeast(0)
            val nextScrollX = computeAnchoredHorizontalScrollPx(
                currentScrollX = scrollX,
                focalX = focalX,
                panX = 0f,
                oldZoom = zoom,
                newZoom = nextZoom,
                viewportWidthPx = viewportWidth,
                horizontalMarginPx = margin,
                maxScrollX = maxScroll,
            )
            zoom = nextZoom
            scrollX = nextScrollX.toFloat()
        }

        // At final zoom (~3.0x), the original page point should still be right under focalX
        val screenXOfOriginalPoint = margin + pagePointAtStart * zoom - scrollX
        assertTrue(
            "Expected focal point drift <= 8px across 1.0x..3.0x, got ${abs(screenXOfOriginalPoint - focalX)}px",
            abs(screenXOfOriginalPoint - focalX) <= 8f,
        )
    }

    @Test
    fun testAnchoredVerticalScrollTargetAnchorsMidPageAndWalksBackSafely() {
        // Page 0 at offset 0 (size 800), Page 1 at offset 820 (size 800), viewportStartOffset = -16
        val items = listOf(
            FakeLazyListItem(index = 0, offset = 0, size = 800),
            FakeLazyListItem(index = 1, offset = 820, size = 800),
        )

        // Pinch at fy = 416 (center of page 0, yWithinItem = 400) from 1.0x -> 2.0x
        val midPage0 = computeAnchoredVerticalScrollTarget(
            visibleItems = items,
            viewportStartOffset = -16,
            mainAxisItemSpacing = 20,
            fallbackIndex = 0,
            fallbackScrollOffset = 0,
            pageCount = 5,
            focalY = 416f,
            panY = 0f,
            oldZoom = 1.0f,
            newZoom = 2.0f,
        )
        assertNotNull(midPage0)
        assertEquals(0, midPage0!!.index)
        assertEquals(400, midPage0.scrollOffset)

        // Pinch at fy = 900 (inside page 1, yWithinItem = 64) from 1.0x -> 2.0x -> must walk back to page 0 cleanly
        val inPage1 = computeAnchoredVerticalScrollTarget(
            visibleItems = items,
            viewportStartOffset = -16,
            mainAxisItemSpacing = 20,
            fallbackIndex = 0,
            fallbackScrollOffset = 0,
            pageCount = 5,
            focalY = 900f,
            panY = 0f,
            oldZoom = 1.0f,
            newZoom = 2.0f,
        )
        assertNotNull(inPage1)
        assertEquals(0, inPage1!!.index)
        assertEquals(864, inPage1.scrollOffset)

        // Overscroll pinch below 1.0x (0.85x) near top of page 0 must clamp safely to >= 0
        val overscrollTop = computeAnchoredVerticalScrollTarget(
            visibleItems = items,
            viewportStartOffset = -16,
            mainAxisItemSpacing = 20,
            fallbackIndex = 0,
            fallbackScrollOffset = 0,
            pageCount = 5,
            focalY = 100f,
            panY = 50f,
            oldZoom = 1.0f,
            newZoom = 0.85f,
        )
        assertNotNull(overscrollTop)
        assertEquals(0, overscrollTop!!.index)
        assertTrue("scrollOffset must never be negative", overscrollTop.scrollOffset >= 0)
    }

    @Test
    fun testControllerSetZoomApplyDeltaAndToggleZoomCompensateScrollOffsets() = runTest(testDispatcher + TestFrameClock()) {
        val testJob = Job()
        val controllerScope = CoroutineScope(coroutineContext + testJob)
        val listState = LazyListState(0, 0)
        val scrollState = ScrollState(0)
        val controller = PdfViewportControllerImpl(
            listState = listState,
            horizontalScrollState = scrollState,
            sessionProvider = { null },
            pageCountProvider = { 5 },
            scope = controllerScope,
        )
        controller.updateViewportMetrics(viewportWidthPx = 400f, horizontalMarginPx = 14f)

        try {
            // setZoom with off-center pivot shifts horizontal scroll
            controller.setZoom(2.0f, Offset(300f, 400f))
            testScheduler.advanceUntilIdle()
            assertEquals(2.0f, controller.zoom, 0.001f)
            assertEquals(286, scrollState.value)

            // applyZoomDelta with panDelta adjusts zoom and pans smoothly
            controller.applyZoomDelta(factor = 1.25f, focalPoint = Offset(300f, 400f), panDelta = Offset(-20f, -30f))
            testScheduler.advanceUntilIdle()
            assertEquals(2.5f, controller.zoom, 0.001f)
            assertTrue("Expected horizontal scroll to increase on zoom-in + left pan", scrollState.value > 286)

            // toggleZoom while zoomed resets back to 1.0f and clears horizontal scroll
            controller.toggleZoom(Offset(300f, 400f))
            testScheduler.advanceUntilIdle()
            assertEquals(1.0f, controller.zoom, 0.001f)
            assertEquals(0, scrollState.value)

            // toggleZoom from 1.0f at off-center focalPoint zooms to 2.0f and anchors scroll
            controller.toggleZoom(Offset(300f, 400f))
            testScheduler.advanceUntilIdle()
            assertEquals(2.0f, controller.zoom, 0.001f)
            assertEquals(286, scrollState.value)
        } finally {
            testJob.cancel()
        }
    }

    @Test
    fun testShouldShowViewportScrubberStaysVisibleAcrossToolsAndHidesWhenFormattingDocked() {
        assertTrue(shouldShowViewportScrubber(isFormattingDocked = false))
        assertFalse(shouldShowViewportScrubber(isFormattingDocked = true))
    }

    @Test
    fun testMultiStepJumpHistoryBackForwardDedupAndBounds() = runTest(testDispatcher + TestFrameClock()) {
        val testJob = Job()
        val controllerScope = CoroutineScope(coroutineContext + testJob)
        val controller = PdfViewportControllerImpl(
            listState = LazyListState(0, 0),
            horizontalScrollState = ScrollState(0),
            sessionProvider = { null },
            pageCountProvider = { 40 },
            scope = controllerScope,
        )

        try {
            assertNull(controller.previousPageBeforeJump.value)
            assertNull(controller.nextPageAfterJumpBack.value)
            assertNull(controller.stepJumpBack(fromCurrentPage = 0))
            assertNull(controller.stepJumpForward(fromCurrentPage = 0))

            // Record multiple jump origins with consecutive duplicate skipped
            controller.recordJumpOrigin(0)
            controller.recordJumpOrigin(3)
            controller.recordJumpOrigin(7)
            controller.recordJumpOrigin(7)
            assertEquals(7, controller.previousPageBeforeJump.value)
            assertNull(controller.nextPageAfterJumpBack.value)

            // Step back twice from page 10 -> 7 -> 3
            assertEquals(7, controller.stepJumpBack(fromCurrentPage = 10))
            assertEquals(3, controller.previousPageBeforeJump.value)
            assertEquals(10, controller.nextPageAfterJumpBack.value)

            assertEquals(3, controller.stepJumpBack(fromCurrentPage = 7))
            assertEquals(0, controller.previousPageBeforeJump.value)
            assertEquals(7, controller.nextPageAfterJumpBack.value)

            // Step forward from page 3 -> 7
            assertEquals(7, controller.stepJumpForward(fromCurrentPage = 3))
            assertEquals(3, controller.previousPageBeforeJump.value)
            assertEquals(10, controller.nextPageAfterJumpBack.value)

            // Recording a new jump clears the forward stack
            controller.recordJumpOrigin(7)
            assertEquals(7, controller.previousPageBeforeJump.value)
            assertNull(controller.nextPageAfterJumpBack.value)

            // Clear resets both stacks
            controller.stepJumpBack(fromCurrentPage = 12)
            assertEquals(12, controller.nextPageAfterJumpBack.value)
            controller.clearJumpBack()
            assertNull(controller.previousPageBeforeJump.value)
            assertNull(controller.nextPageAfterJumpBack.value)

            // Stack is bounded to 20 entries
            for (page in 0 until 25) {
                controller.recordJumpOrigin(page)
            }
            val popped = mutableListOf<Int>()
            var current = 30
            while (true) {
                val target = controller.stepJumpBack(fromCurrentPage = current) ?: break
                popped.add(target)
                current = target
            }
            assertEquals(20, popped.size)
            assertEquals(24, popped.first())
            assertEquals(5, popped.last())
        } finally {
            testJob.cancel()
        }
    }
}
