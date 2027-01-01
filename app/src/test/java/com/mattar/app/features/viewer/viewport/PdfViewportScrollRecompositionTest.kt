package com.mattar.app.features.viewer.viewport

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.PdfPageContentData
import com.mattar.app.features.viewer.PdfPageEditingBindings
import com.mattar.app.features.viewer.PdfPageItem
import com.mattar.app.features.viewer.PdfPageRenderConfig
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfViewportScrollRecompositionTest {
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

    private fun createSampleTextBlocks(pageCount: Int = 5, blocksPerPage: Int = 8): List<PdfTextBlock> {
        return buildList {
            for (page in 0 until pageCount) {
                for (i in 0 until blocksPerPage) {
                    add(
                        PdfTextBlock(
                            id = "p${page}_b$i",
                            pageIndex = page,
                            text = "Page $page paragraph $i sample text",
                            x = 48f,
                            y = 60f + i * 80f,
                            width = 480f,
                            height = 28f,
                            fontSize = 14f,
                            fontName = "Helvetica",
                            lineCount = 1,
                        ),
                    )
                }
            }
        }
    }

    @Test
    fun scrollingVerticallyAndHorizontally_doesNotRecomposeVisiblePdfPageItems() {
        val session = createTestSession(pageCount = 4)
        val textBlocks = createSampleTextBlocks(pageCount = 4, blocksPerPage = 6)
        val itemContentCounts = ConcurrentHashMap<Int, AtomicInteger>()
        val pageBodyOverlayCounts = ConcurrentHashMap<Int, AtomicInteger>()
        val listState = LazyListState()
        val horizontalScrollState = ScrollState(0)
        var currentMode by mutableStateOf(EditorMode.Read)
        lateinit var uiScope: CoroutineScope
        lateinit var controller: PdfViewportControllerImpl

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            uiScope = scope
            controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 4 },
                    scope = scope,
                )
            }
            val countingOverlay: PageOverlayComposable = remember {
                {
                    SideEffect {
                        pageBodyOverlayCounts.computeIfAbsent(pageIndex) { AtomicInteger(0) }.incrementAndGet()
                    }
                }
            }
            val customOverlays = remember(countingOverlay) { listOf(countingOverlay) }

            MattarTheme {
                Box(Modifier.size(width = 400.dp, height = 700.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 4,
                        version = 1,
                        controller = controller,
                    ) { pageIndex, pageWidth, hostScope ->
                        SideEffect {
                            itemContentCounts.computeIfAbsent(pageIndex) { AtomicInteger(0) }.incrementAndGet()
                        }
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = currentMode,
                            ),
                            content = PdfPageContentData(
                                textBlocks = textBlocks,
                                customOverlays = customOverlays,
                            ),
                            editing = PdfPageEditingBindings(
                                hostScope = hostScope,
                            ),
                        )
                    }
                }
            }
        }

        // Zoom in to 2.0f so both vertical and horizontal scrolling are active, then settle
        // past ZOOM_RENDER_DEBOUNCE_MS and initial async Dispatchers.IO bitmap delivery.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnIdle { controller.setZoom(2.0f) }
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        for (mode in listOf(EditorMode.Read, EditorMode.Edit, EditorMode.Annotate, EditorMode.Sign)) {
            composeRule.runOnIdle { currentMode = mode }
            composeRule.waitForIdle()

            val initialItemCountPage0 = itemContentCounts[0]?.get() ?: 0
            val initialOverlayCountPage0 = pageBodyOverlayCounts[0]?.get() ?: 0
            assertTrue("Expected page 0 to compose initially in $mode", initialItemCountPage0 > 0)
            assertTrue("Expected page 0 overlay to compose initially in $mode", initialOverlayCountPage0 > 0)

            // Perform multi-step vertical and horizontal scrolls while page 0 remains visible.
            val dir = if (mode.ordinal % 2 == 0) 1f else -1f
            repeat(6) {
                composeRule.runOnIdle {
                    uiScope.launch {
                        listState.scrollBy(15f * dir)
                        horizontalScrollState.scrollBy(12f * dir)
                    }
                }
                composeRule.waitForIdle()
            }

            val afterItemCountPage0 = itemContentCounts[0]?.get() ?: 0
            val afterOverlayCountPage0 = pageBodyOverlayCounts[0]?.get() ?: 0
            val itemRecompositions = afterItemCountPage0 - initialItemCountPage0
            val overlayRecompositions = afterOverlayCountPage0 - initialOverlayCountPage0

            assertEquals(
                "[$mode] PdfViewportCanvas item lambda must not recompose visible page 0 during scroll",
                0,
                itemRecompositions,
            )
            assertEquals(
                "[$mode] PdfPageItem must not recompose visible page 0 during scroll",
                0,
                overlayRecompositions,
            )
        }
    }

    @Test
    fun editModeSelectedTextBlock_scrollingUpdatesFloatingPillOffsetWithoutRecomposingPdfPageItem() {
        val session = createTestSession(pageCount = 3)
        val targetBlock = PdfTextBlock(
            id = "p0_target",
            pageIndex = 0,
            text = "Selected editable paragraph",
            x = 60f,
            y = 120f,
            width = 320f,
            height = 36f,
            fontSize = 16f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val siblingBlock = PdfTextBlock(
            id = "p0_sibling",
            pageIndex = 0,
            text = "Sibling paragraph below",
            x = 60f,
            y = 260f,
            width = 320f,
            height = 36f,
            fontSize = 16f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val textBlocks = listOf(targetBlock, siblingBlock)

        val itemContentCount = AtomicInteger(0)
        val overlayCount = AtomicInteger(0)
        val listState = LazyListState()
        val horizontalScrollState = ScrollState(0)
        lateinit var uiScope: CoroutineScope
        lateinit var controller: PdfViewportControllerImpl
        lateinit var coordinator: ContentEditingCoordinator

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            uiScope = scope
            controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 3 },
                    scope = scope,
                )
            }
            coordinator = rememberContentEditingCoordinator(
                scope = scope,
                textBlocksProvider = { textBlocks },
            )
            val countingOverlay: PageOverlayComposable = remember {
                {
                    if (pageIndex == 0) {
                        SideEffect { overlayCount.incrementAndGet() }
                    }
                }
            }
            val customOverlays = remember(countingOverlay) { listOf(countingOverlay) }

            MattarTheme {
                Box(Modifier.size(width = 400.dp, height = 700.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 3,
                        version = 1,
                        controller = controller,
                    ) { pageIndex, pageWidth, hostScope ->
                        if (pageIndex == 0) {
                            SideEffect { itemContentCount.incrementAndGet() }
                        }
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Edit,
                            ),
                            content = PdfPageContentData(
                                textBlocks = textBlocks,
                                customOverlays = customOverlays,
                            ),
                            editing = PdfPageEditingBindings(
                                hostScope = hostScope,
                                coordinator = coordinator,
                            ),
                        )
                    }
                }
            }
        }

        // Select the text block in Edit mode (not in-place editing) so FloatingTextActionPill appears.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnIdle {
            coordinator.selectText(targetBlock, startInPlaceEditing = false)
        }
        composeRule.waitForIdle()

        val pillNode = composeRule.onNodeWithTag("floating_text_action_pill")
        pillNode.assertIsDisplayed()
        val initialBounds = pillNode.getUnclippedBoundsInRoot()

        val itemCountBeforeScroll = itemContentCount.get()
        val overlayCountBeforeScroll = overlayCount.get()

        // Scroll page 0 upward past the selected block's top so the pill must clamp inside visible bounds.
        repeat(8) {
            composeRule.runOnIdle {
                uiScope.launch { listState.scrollBy(45f) }
            }
            composeRule.waitForIdle()
        }

        val afterScrollBounds = pillNode.getUnclippedBoundsInRoot()
        assertTrue(
            "FloatingTextActionPill should remain clamped inside visible viewport top (top=${afterScrollBounds.top})",
            afterScrollBounds.top >= 0.dp,
        )
        assertTrue(
            "FloatingTextActionPill should remain clamped inside visible viewport bottom (bottom=${afterScrollBounds.bottom})",
            afterScrollBounds.bottom <= 700.dp,
        )
        assertNotEquals(
            "FloatingTextActionPill should update its offset during scroll",
            initialBounds.top,
            afterScrollBounds.top,
        )

        assertEquals(
            "PdfViewportCanvas item lambda must not recompose page 0 while pill repositions on scroll",
            0,
            itemContentCount.get() - itemCountBeforeScroll,
        )
        assertEquals(
            "PdfPageItem must not recompose page 0 while pill repositions on scroll",
            0,
            overlayCount.get() - overlayCountBeforeScroll,
        )
    }

    @Test
    fun scrollBenchmark_recordsRecompositionCountsAndFrameDurations() {
        val session = createTestSession(pageCount = 5)
        val textBlocks = createSampleTextBlocks(pageCount = 5, blocksPerPage = 12)
        val formFields = (0 until 5).map { page ->
            AcroFormFieldInfo(
                fullyQualifiedName = "field_$page",
                partialName = "field_$page",
                fieldType = "Tx",
                value = "",
                pageIndex = page,
                x = 50f,
                y = 650f,
                width = 200f,
                height = 24f,
            )
        }
        val itemCounts = ConcurrentHashMap<Int, AtomicInteger>()
        val overlayCounts = ConcurrentHashMap<Int, AtomicInteger>()
        val listState = LazyListState()
        val horizontalScrollState = ScrollState(0)
        lateinit var uiScope: CoroutineScope
        lateinit var controller: PdfViewportControllerImpl

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            uiScope = scope
            controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 5 },
                    scope = scope,
                )
            }
            val countingOverlay: PageOverlayComposable = remember {
                {
                    SideEffect {
                        overlayCounts.computeIfAbsent(pageIndex) { AtomicInteger(0) }.incrementAndGet()
                    }
                }
            }
            val customOverlays = remember(countingOverlay) { listOf(countingOverlay) }

            MattarTheme {
                Box(Modifier.size(width = 400.dp, height = 700.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 5,
                        version = 1,
                        controller = controller,
                    ) { pageIndex, pageWidth, hostScope ->
                        SideEffect {
                            itemCounts.computeIfAbsent(pageIndex) { AtomicInteger(0) }.incrementAndGet()
                        }
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Edit,
                            ),
                            content = PdfPageContentData(
                                textBlocks = textBlocks,
                                formFields = formFields,
                                customOverlays = customOverlays,
                            ),
                            editing = PdfPageEditingBindings(
                                hostScope = hostScope,
                            ),
                        )
                    }
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnIdle { controller.setZoom(2.0f) }
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        val startItemPage0 = itemCounts[0]?.get() ?: 0
        val startOverlayPage0 = overlayCounts[0]?.get() ?: 0

        val frameDurationsNs = LongArray(60)
        for (frame in frameDurationsNs.indices) {
            val deltaY = if (frame < 30) 10f else -10f
            val deltaX = if (frame < 30) 6f else -6f
            val t0 = System.nanoTime()
            composeRule.runOnIdle {
                uiScope.launch {
                    listState.scrollBy(deltaY)
                    horizontalScrollState.scrollBy(deltaX)
                }
            }
            composeRule.waitForIdle()
            frameDurationsNs[frame] = System.nanoTime() - t0
        }

        val sortedMs = frameDurationsNs.map { it / 1_000_000.0 }.sorted()
        val p50Ms = sortedMs[sortedMs.size / 2]
        val p95Ms = sortedMs[(sortedMs.size * 95) / 100]
        val itemRecompositions = (itemCounts[0]?.get() ?: 0) - startItemPage0
        val overlayRecompositions = (overlayCounts[0]?.get() ?: 0) - startOverlayPage0

        println(
            "SCROLL_BENCHMARK frames=${frameDurationsNs.size} " +
                "itemRecompositionsPage0=$itemRecompositions " +
                "overlayRecompositionsPage0=$overlayRecompositions " +
                "p50Ms=${"%.3f".format(p50Ms)} p95Ms=${"%.3f".format(p95Ms)}",
        )

        assertEquals("Expected 0 PdfViewportCanvas item recompositions during scroll", 0, itemRecompositions)
        assertEquals("Expected 0 PdfPageItem recompositions during scroll", 0, overlayRecompositions)
    }

    @Test
    fun replacingHostScopeWithNewVisibleBoundsProvider_updatesFloatingPillOffset() {
        val session = createTestSession(pageCount = 1)
        val targetBlock = PdfTextBlock(
            id = "p0_target",
            pageIndex = 0,
            text = "Selected editable paragraph",
            x = 60f,
            y = 120f,
            width = 320f,
            height = 36f,
            fontSize = 16f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val textBlocks = listOf(targetBlock)
        val pageWidthDp = 380.dp
        val pageHeightDp = 380.dp * (792f / 612f)
        val geometry = PageGeometry(pageIndex = 0, widthPt = 612f, heightPt = 792f)

        var useSecondProvider by mutableStateOf(false)
        lateinit var coordinator: ContentEditingCoordinator

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            val density = LocalDensity.current
            val scaleFactor = with(density) { pageWidthDp.toPx() } / 612f
            coordinator = rememberContentEditingCoordinator(
                scope = scope,
                textBlocksProvider = { textBlocks },
            )
            val providerA: () -> Rect? = remember { { Rect(0f, 0f, pageWidthDp.value, pageHeightDp.value) } }
            val providerB: () -> Rect? = remember { { Rect(0f, 240f, pageWidthDp.value, pageHeightDp.value) } }
            val hostScope = if (!useSecondProvider) {
                remember(density, scaleFactor, providerA) {
                    PageOverlayHostScopeImpl(
                        pageIndex = 0,
                        pageWidthDp = pageWidthDp,
                        pageHeightDp = pageHeightDp,
                        scaleFactor = scaleFactor,
                        zoom = 1f,
                        density = density,
                        geometry = geometry,
                        visiblePageBoundsDpProvider = providerA,
                    )
                }
            } else {
                remember(density, scaleFactor, providerB) {
                    PageOverlayHostScopeImpl(
                        pageIndex = 0,
                        pageWidthDp = pageWidthDp,
                        pageHeightDp = pageHeightDp,
                        scaleFactor = scaleFactor,
                        zoom = 1f,
                        density = density,
                        geometry = geometry,
                        visiblePageBoundsDpProvider = providerB,
                    )
                }
            }

            MattarTheme {
                Box(Modifier.size(width = pageWidthDp, height = pageHeightDp)) {
                    PdfPageItem(
                        renderConfig = PdfPageRenderConfig(
                            session = session,
                            pageIndex = 0,
                            widthDp = pageWidthDp,
                            version = 1,
                            mode = EditorMode.Edit,
                        ),
                        content = PdfPageContentData(
                            textBlocks = textBlocks,
                        ),
                        editing = PdfPageEditingBindings(
                            hostScope = hostScope,
                            coordinator = coordinator,
                        ),
                    )
                }
            }
        }

        composeRule.runOnIdle {
            coordinator.selectText(targetBlock, startInPlaceEditing = false)
        }
        composeRule.waitForIdle()

        val pillNode = composeRule.onNodeWithTag("floating_text_action_pill")
        pillNode.assertIsDisplayed()
        val initialBounds = pillNode.getUnclippedBoundsInRoot()
        assertTrue("Expected initial pill near top of block (< 120.dp), got ${initialBounds.top}", initialBounds.top < 120.dp)

        // Replace hostScope with an equal-geometry scope carrying a new visible-bounds provider.
        composeRule.runOnIdle { useSecondProvider = true }
        composeRule.waitForIdle()

        val replacedBounds = pillNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected pill top to clamp to new visibleBoundsDpProvider top (>= 240.dp), got ${replacedBounds.top}",
            replacedBounds.top >= 240.dp,
        )
    }

    @Test
    fun viewportHeightResize_updatesFloatingPillOffsetWithoutRecomposingPdfPageItem() {
        val session = createTestSession(pageCount = 2)
        val targetBlock = PdfTextBlock(
            id = "p0_bottom",
            pageIndex = 0,
            text = "Lower paragraph",
            x = 60f,
            y = 680f,
            width = 320f,
            height = 36f,
            fontSize = 16f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val textBlocks = listOf(targetBlock)
        val overlayCount = AtomicInteger(0)
        val listState = LazyListState()
        val horizontalScrollState = ScrollState(0)
        var viewportHeight by mutableStateOf(460.dp)
        lateinit var controller: PdfViewportControllerImpl
        lateinit var coordinator: ContentEditingCoordinator

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 2 },
                    scope = scope,
                )
            }
            coordinator = rememberContentEditingCoordinator(
                scope = scope,
                textBlocksProvider = { textBlocks },
            )
            val countingOverlay: PageOverlayComposable = remember {
                {
                    if (pageIndex == 0) {
                        SideEffect { overlayCount.incrementAndGet() }
                    }
                }
            }
            val customOverlays = remember(countingOverlay) { listOf(countingOverlay) }

            MattarTheme {
                Box(Modifier.size(width = 400.dp, height = viewportHeight)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 2,
                        version = 1,
                        controller = controller,
                    ) { pageIndex, pageWidth, hostScope ->
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Edit,
                            ),
                            content = PdfPageContentData(
                                textBlocks = textBlocks,
                                customOverlays = customOverlays,
                            ),
                            editing = PdfPageEditingBindings(
                                hostScope = hostScope,
                                coordinator = coordinator,
                            ),
                        )
                    }
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnIdle {
            coordinator.selectText(targetBlock, startInPlaceEditing = false)
        }
        composeRule.waitForIdle()

        val pillNode = composeRule.onNodeWithTag("floating_text_action_pill")
        pillNode.assertIsDisplayed()
        val initialBounds = pillNode.getUnclippedBoundsInRoot()
        val overlayCountBeforeResize = overlayCount.get()

        composeRule.runOnIdle { viewportHeight = 260.dp }
        composeRule.waitForIdle()

        val resizedBounds = pillNode.getUnclippedBoundsInRoot()
        assertTrue(
            "FloatingTextActionPill should clamp inside resized viewport bottom (<= 260.dp), got ${resizedBounds.bottom}",
            resizedBounds.bottom <= 260.dp,
        )
        assertTrue(
            "FloatingTextActionPill should move upward when viewport shrinks (before=${initialBounds.top}, after=${resizedBounds.top})",
            resizedBounds.top < initialBounds.top,
        )
        assertEquals(
            "PdfPageItem must not recompose when visibleBoundsState refreshes on viewport resize",
            0,
            overlayCount.get() - overlayCountBeforeResize,
        )
    }
}
