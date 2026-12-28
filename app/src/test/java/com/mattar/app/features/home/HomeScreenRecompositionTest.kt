package com.mattar.app.features.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class HomeScreenRecompositionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleDocs(count: Int = 20): List<PdfDocument> =
        (1..count).map { index ->
            PdfDocument(
                id = "doc_$index",
                name = "Document $index.pdf",
                filePath = "/tmp/doc_$index.pdf",
                sizeBytes = 1024L * index,
                pageCount = index,
                isFavorite = index % 2 == 0,
                addedAt = 1_700_000_000_000L + index,
                modifiedAt = 1_700_000_000_000L + index,
            )
        }

    @Test
    fun verticalScrollThroughQuickToolsCollapseRange_doesNotRecomposeHomeRootOrDocumentList() {
        var rootCompositions = 0
        var topBarCompositions = 0
        var quickToolsHeaderCompositions = 0
        var documentListCompositions = 0
        val topBarScrolledStates = mutableListOf<Boolean>()

        val observer = object : HomeRecompositionObserver {
            override fun onRootCompose() {
                rootCompositions++
            }

            override fun onTopBarCompose(isScrolled: Boolean) {
                topBarCompositions++
                topBarScrolledStates.add(isScrolled)
            }

            override fun onQuickToolsHeaderCompose() {
                quickToolsHeaderCompositions++
            }

            override fun onDocumentListCompose() {
                documentListCompositions++
            }
        }

        val docs = sampleDocs(25)

        composeRule.setContent {
            MattarTheme(darkTheme = false) {
                CompositionLocalProvider(LocalHomeRecompositionObserver provides observer) {
                    HomeScreen(
                        documents = docs,
                        onOpenDocument = {},
                        onToggleFavorite = {},
                        onDuplicate = {},
                        onDelete = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Reset counters after initial composition settles
        rootCompositions = 0
        topBarCompositions = 0
        quickToolsHeaderCompositions = 0
        documentListCompositions = 0
        topBarScrolledStates.clear()

        // Scroll down smoothly across multiple frames to collapse Quick Tools past -4f
        composeRule.onNodeWithTag("home_document_list_Recent").performTouchInput {
            down(center)
            repeat(12) { step ->
                advanceEventTime(16L)
                moveBy(Offset(0f, -25f))
            }
            up()
        }
        composeRule.waitForIdle()

        val downRoot = rootCompositions
        val downTopBar = topBarCompositions
        val downQuickTools = quickToolsHeaderCompositions
        val downDocList = documentListCompositions
        val downScrolledStates = topBarScrolledStates.toList()

        println(
            "HomeScreen scroll-down recompositions: root=$downRoot, topBar=$downTopBar " +
                "(states=$downScrolledStates), quickToolsHeader=$downQuickTools, documentList=$downDocList",
        )

        assertEquals("HomeScreen root must not recompose during vertical scroll collapse", 0, downRoot)
        assertEquals("Document list must not recompose during vertical scroll collapse", 0, downDocList)
        assertEquals("QuickTools header must not recompose during vertical scroll collapse", 0, downQuickTools)
        assertTrue(
            "Top bar should recompose at most once when crossing -4f downward, got $downTopBar",
            downTopBar <= 1,
        )
        assertEquals(listOf(true), downScrolledStates)

        // Reset counters before scrolling back up to expand Quick Tools
        rootCompositions = 0
        topBarCompositions = 0
        quickToolsHeaderCompositions = 0
        documentListCompositions = 0
        topBarScrolledStates.clear()

        // Scroll back up past the top of the list to expand Quick Tools back above -4f
        composeRule.onNodeWithTag("home_document_list_Recent").performTouchInput {
            down(center)
            repeat(20) {
                advanceEventTime(16L)
                moveBy(Offset(0f, 35f))
            }
            up()
        }
        composeRule.waitForIdle()

        val upRoot = rootCompositions
        val upTopBar = topBarCompositions
        val upQuickTools = quickToolsHeaderCompositions
        val upDocList = documentListCompositions
        val upScrolledStates = topBarScrolledStates.toList()

        println(
            "HomeScreen scroll-up recompositions: root=$upRoot, topBar=$upTopBar " +
                "(states=$upScrolledStates), quickToolsHeader=$upQuickTools, documentList=$upDocList",
        )

        assertEquals("HomeScreen root must not recompose during vertical scroll expand", 0, upRoot)
        assertEquals("Document list must not recompose during vertical scroll expand", 0, upDocList)
        assertEquals("QuickTools header must not recompose during vertical scroll expand", 0, upQuickTools)
        assertTrue(
            "Top bar should recompose at most once when crossing -4f upward, got $upTopBar",
            upTopBar <= 1,
        )
        assertEquals(listOf(false), upScrolledStates)
    }

    @Test
    fun homeScreen_preservesSelectionModeQuickToolsTabsGridToggleAndEmptyReset() {
        var docs by mutableStateOf(sampleDocs(16))
        val triggeredTools = mutableListOf<String>()

        composeRule.setContent {
            MattarTheme(darkTheme = false) {
                HomeScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onTool = { triggeredTools.add(it) },
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Quick Tools action triggers callback
        composeRule.onNodeWithText("Scan").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("scan"), triggeredTools)

        // 2. Selection mode activates ContextualTopBar on long-press and clears
        composeRule.onNodeWithText("Document 16").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()
        composeRule.onNodeWithText("Hi there").assertDoesNotExist()

        // Exit selection mode by tapping the same item again (or clear button)
        composeRule.onNodeWithText("Document 16").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Hi there").assertIsDisplayed()

        // 3. Grid / List toggle works
        composeRule.onNodeWithTag("home_view_grid_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_view_list_button").performClick()
        composeRule.waitForIdle()

        // 4. Collapse Quick Tools via scroll, then switch to Starred tab: Quick Tools stays collapsed
        val initialHeaderHeight = composeRule.onNodeWithTag("home_quick_tools_header")
            .getUnclippedBoundsInRoot().height
        assertTrue("Initial Quick Tools header should be visible", initialHeaderHeight > 50.dp)

        composeRule.onNodeWithTag("home_document_list_Recent").performTouchInput {
            swipeUp(startY = bottom * 0.8f, endY = top)
        }
        composeRule.waitForIdle()

        val collapsedHeight = composeRule.onNodeWithTag("home_quick_tools_header")
            .getUnclippedBoundsInRoot().height
        assertTrue(
            "Quick Tools header should collapse after scrolling down (was $initialHeaderHeight, now $collapsedHeight)",
            collapsedHeight < initialHeaderHeight,
        )

        composeRule.onNodeWithTag("home_tab_starred").performClick()
        composeRule.waitForIdle()

        val afterTabSwitchHeight = composeRule.onNodeWithTag("home_quick_tools_header")
            .getUnclippedBoundsInRoot().height
        assertEquals(
            "Switching from scrolled-down Recent to Starred must not auto-expand Quick Tools",
            collapsedHeight,
            afterTabSwitchHeight,
        )

        // 5. Clearing all documents resets Quick Tools header to expanded state
        docs = emptyList()
        composeRule.waitForIdle()

        val afterEmptyHeight = composeRule.onNodeWithTag("home_quick_tools_header")
            .getUnclippedBoundsInRoot().height
        assertEquals(
            "Empty documents must reset Quick Tools header back to full height",
            initialHeaderHeight,
            afterEmptyHeight,
        )
    }
}
