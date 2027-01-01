package com.mattar.app.features.viewer.viewport

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.PdfPageEditingBindings
import com.mattar.app.features.viewer.PdfPageItem
import com.mattar.app.features.viewer.PdfPageRenderConfig
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfViewportZoomResetAndScrubberTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun createTestSession(pageCount: Int = 5): PdfDocumentSession {
        val pageInfos = (0 until pageCount).map { idx ->
            PdfPageInfo(index = idx, widthPt = 612f, heightPt = 792f)
        }
        val bitmap = Bitmap.createBitmap(200, 260, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        return PdfDocumentSession.createForTesting(pageInfos = pageInfos, pageBitmap = bitmap)
    }

    @Test
    fun zoomResetPill_appearsWhenZoomed_resetsZoomAndClearsHorizontalScroll() {
        val session = createTestSession(pageCount = 4)
        val listState = LazyListState()
        val horizontalScrollState = ScrollState(0)
        lateinit var controller: PdfViewportControllerImpl

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 4 },
                    scope = scope,
                )
            }
            MattarTheme {
                Box(Modifier.size(width = 400.dp, height = 700.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 4,
                        version = 1,
                        controller = controller,
                    ) { pageIndex, pageWidth, hostScope ->
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Read,
                            ),
                            editing = PdfPageEditingBindings(
                                hostScope = hostScope,
                            ),
                        )
                    }
                }
            }
        }

        // Hidden at 1.0x resting zoom
        composeRule.onNodeWithTag("zoom_reset_pill").assertDoesNotExist()

        // Zoom to 1.75x at an off-center pivot
        composeRule.runOnIdle {
            controller.setZoom(1.75f, Offset(300f, 400f))
        }
        composeRule.waitForIdle()

        // Pill is displayed with live percentage, >= 48dp height, and accessible description
        composeRule.onNodeWithTag("zoom_reset_pill")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals("Reset zoom from 175% to 100%")
            .assertTextContains("175%", substring = true)

        assertTrue(
            "Expected horizontal scroll to shift when zooming at off-center pivot",
            horizontalScrollState.value > 0,
        )

        // Tapping the pill resets zoom to 1.0x, clears horizontal scroll, and hides the pill
        composeRule.onNodeWithTag("zoom_reset_pill").performClick()
        composeRule.waitForIdle()

        assertEquals(1.0f, controller.zoom, 0.01f)
        assertEquals(0, horizontalScrollState.value)
        composeRule.onNodeWithTag("zoom_reset_pill").assertDoesNotExist()
    }

    @Test
    fun fastScrollPillTap_doesNotResetZoom_andShowScrubberFalseHidesScrubber() {
        val session = createTestSession(pageCount = 5)
        val listState = LazyListState()
        val horizontalScrollState = ScrollState(0)
        var showScrubber by mutableStateOf(true)
        lateinit var controller: PdfViewportControllerImpl

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 5 },
                    scope = scope,
                )
            }
            MattarTheme {
                Box(Modifier.size(width = 400.dp, height = 700.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 5,
                        version = 1,
                        controller = controller,
                        showScrubber = showScrubber,
                    ) { pageIndex, pageWidth, hostScope ->
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Read,
                            ),
                            editing = PdfPageEditingBindings(
                                hostScope = hostScope,
                            ),
                        )
                    }
                }
            }
        }

        // Zoom to 2.0x
        composeRule.runOnIdle { controller.setZoom(2.0f, Offset(200f, 300f)) }
        composeRule.waitForIdle()
        assertEquals(2.0f, controller.zoom, 0.01f)

        // Tapping the FastScrollScrubber page counter pill must NOT reset zoom
        composeRule.onNodeWithTag("fast_scroll_pill")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(2.0f, controller.zoom, 0.01f)

        // Setting showScrubber = false removes the scrubber pill from composition
        composeRule.runOnIdle { showScrubber = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("fast_scroll_pill").assertDoesNotExist()

        // Restoring showScrubber = true brings the scrubber pill back
        composeRule.runOnIdle { showScrubber = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("fast_scroll_pill").assertIsDisplayed()
    }

    @Test
    fun anchoredZoom_compensatesBothHorizontalAndVerticalScrollInLaidOutCanvas() {
        val session = createTestSession(pageCount = 4)
        val listState = LazyListState()
        val horizontalScrollState = ScrollState(0)
        lateinit var controller: PdfViewportControllerImpl

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 4 },
                    scope = scope,
                )
            }
            MattarTheme {
                Box(Modifier.size(width = 400.dp, height = 700.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 4,
                        version = 1,
                        controller = controller,
                    ) { pageIndex, pageWidth, hostScope ->
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Read,
                            ),
                            editing = PdfPageEditingBindings(
                                hostScope = hostScope,
                            ),
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(0, horizontalScrollState.value)
        assertEquals(0, listState.firstVisibleItemScrollOffset)

        // Double-tap / toggleZoom at off-center bottom-right quadrant anchors both horizontal and vertical scroll
        composeRule.runOnIdle {
            controller.toggleZoom(Offset(300f, 350f))
        }
        composeRule.waitForIdle()

        assertEquals(2.0f, controller.zoom, 0.01f)
        assertTrue(
            "Expected horizontal scroll > 0 after off-center toggleZoom, got ${horizontalScrollState.value}",
            horizontalScrollState.value > 0,
        )
        assertTrue(
            "Expected vertical scroll > 0 after off-center toggleZoom, got ${listState.firstVisibleItemScrollOffset}",
            listState.firstVisibleItemScrollOffset > 0,
        )

        // Double-tap again resets cleanly to 1.0x and clears horizontal scroll
        composeRule.runOnIdle {
            controller.toggleZoom(Offset(300f, 350f))
        }
        composeRule.waitForIdle()
        assertEquals(1.0f, controller.zoom, 0.01f)
        assertEquals(0, horizontalScrollState.value)
    }

    @Test
    fun fastScrollScrubber_verticalScrollWithinSamePage_causesZeroRecompositionsAndMovesPill() {
        val listState = LazyListState()
        var scrubberCompositions = 0
        var showPopover by mutableStateOf(false)
        var scrubbedPage = -1

        composeRule.setContent {
            MattarTheme {
                Box(Modifier.size(width = 400.dp, height = 700.dp)) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(10) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(600.dp),
                            )
                        }
                    }
                    CompositionLocalProvider(
                        LocalScrubberRecompositionObserver provides { scrubberCompositions++ },
                    ) {
                        FastScrollScrubber(
                            pageCount = 10,
                            currentPage = 0,
                            listState = listState,
                            onScrubToPage = { scrubbedPage = it },
                            showPageZoomPopover = showPopover,
                            onTogglePageZoomPopover = { showPopover = it },
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val initialTop = composeRule.onNodeWithTag("fast_scroll_pill").getUnclippedBoundsInRoot().top
        val baselineCompositions = scrubberCompositions
        assertTrue("Expected initial composition of FastScrollScrubber", baselineCompositions > 0)

        // Scroll through multiple pixel offsets within page 0
        for (offsetPx in listOf(40, 120, 240, 380, 480)) {
            composeRule.runOnIdle {
                runBlocking {
                    listState.scrollToItem(0, offsetPx)
                }
            }
            composeRule.waitForIdle()
        }

        assertEquals(
            "FastScrollScrubber must not recompose during same-page vertical scroll",
            baselineCompositions,
            scrubberCompositions,
        )

        val scrolledTop = composeRule.onNodeWithTag("fast_scroll_pill").getUnclippedBoundsInRoot().top
        assertTrue(
            "Expected fast_scroll_pill vertical offset to increase after scrolling (initial=$initialTop, scrolled=$scrolledTop)",
            scrolledTop > initialTop,
        )

        // Verify popover toggle still opens without an X close button and works
        composeRule.onNodeWithTag("fast_scroll_pill").performClick()
        composeRule.waitForIdle()
        assertTrue("Tapping fast_scroll_pill should open PageZoomPopover", showPopover)
        composeRule.onNodeWithTag("page_zoom_popover").assertIsDisplayed()
        composeRule.onNodeWithTag("popover_next_page").performClick()
        composeRule.waitForIdle()
        assertEquals(1, scrubbedPage)
    }

    @Test
    fun fastScrollScrubberHelpers_mapCoordinatesFractionsAndLabelsConsistently() {
        assertEquals(0f, scrubCoordinateToFraction(-20f, 200f), 0.0001f)
        assertEquals(0.5f, scrubCoordinateToFraction(100f, 200f), 0.0001f)
        assertEquals(1f, scrubCoordinateToFraction(250f, 200f), 0.0001f)
        assertEquals(0f, scrubCoordinateToFraction(0f, 0f), 0.0001f)

        assertEquals(0, scrubFractionToPage(0.5f, 1))
        assertEquals(0, scrubFractionToPage(-0.2f, 10))
        assertEquals(0, scrubFractionToPage(0f, 10))
        assertEquals(5, scrubFractionToPage(0.5f, 10))
        assertEquals(9, scrubFractionToPage(1f, 10))
        assertEquals(9, scrubFractionToPage(1.5f, 10))

        assertEquals("1 / 10", formatScrubberPageLabel(0, 10))
        assertEquals("10 / 10", formatScrubberPageLabel(9, 10))
    }
}
