package com.mattar.app.features.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
    fun verticalScrollThroughDocumentList_doesNotRecomposeHomeRootOrDocumentList() {
        var rootCompositions = 0
        var topBarCompositions = 0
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

        composeRule.onNodeWithTag("home_quick_tools_header").assertDoesNotExist()

        // Reset counters after initial composition settles
        rootCompositions = 0
        topBarCompositions = 0
        documentListCompositions = 0
        topBarScrolledStates.clear()

        // Scroll down smoothly across multiple frames
        composeRule.onNodeWithTag("home_document_list_Recent").performTouchInput {
            down(center)
            repeat(12) {
                advanceEventTime(16L)
                moveBy(Offset(0f, -25f))
            }
            up()
        }
        composeRule.waitForIdle()

        val downRoot = rootCompositions
        val downTopBar = topBarCompositions
        val downDocList = documentListCompositions
        val downScrolledStates = topBarScrolledStates.toList()

        assertEquals("HomeScreen root must not recompose during vertical scroll", 0, downRoot)
        assertEquals("Document list must not recompose during vertical scroll", 0, downDocList)
        assertTrue(
            "Top bar should recompose at most once when crossing scroll threshold downward, got $downTopBar",
            downTopBar <= 1,
        )
        assertEquals(listOf(true), downScrolledStates)

        // Reset counters before scrolling back up to top
        rootCompositions = 0
        topBarCompositions = 0
        documentListCompositions = 0
        topBarScrolledStates.clear()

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
        val upDocList = documentListCompositions
        val upScrolledStates = topBarScrolledStates.toList()

        assertEquals("HomeScreen root must not recompose during vertical scroll back to top", 0, upRoot)
        assertEquals("Document list must not recompose during vertical scroll back to top", 0, upDocList)
        assertTrue(
            "Top bar should recompose at most once when returning to top, got $upTopBar",
            upTopBar <= 1,
        )
        assertEquals(listOf(false), upScrolledStates)
    }

    @Test
    fun homeScreen_omitsQuickToolsAndPreservesSelectionTabsGridToggleAndEmptyActions() {
        var docs by mutableStateOf(sampleDocs(16))
        var openPdfClicks = 0
        var scanClicks = 0

        composeRule.setContent {
            MattarTheme(darkTheme = false) {
                HomeScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                    onOpenPdf = { openPdfClicks++ },
                    onScanDocument = { scanClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Static Quick Tools header is removed so recent documents appear immediately above the fold
        composeRule.onNodeWithTag("home_quick_tools_header").assertDoesNotExist()
        composeRule.onNodeWithText("Quick tools").assertDoesNotExist()
        composeRule.onNodeWithText("Document 16").assertIsDisplayed()

        // 2. Selection mode activates ContextualTopBar on long-press and clears
        composeRule.onNodeWithText("Document 16").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()
        composeRule.onNodeWithText("Mattar").assertDoesNotExist()

        // Exit selection mode by tapping the same item again
        composeRule.onNodeWithText("Document 16").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Mattar").assertIsDisplayed()

        // 3. Grid / List toggle works
        composeRule.onNodeWithTag("home_view_grid_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_view_list_button").performClick()
        composeRule.waitForIdle()

        // 4. Tab switching to Starred works cleanly
        composeRule.onNodeWithTag("home_tab_starred").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_tab_recent").performClick()
        composeRule.waitForIdle()

        // 5. Empty state retains Open PDF and Scan document actions
        docs = emptyList()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Open PDF").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Scan document").assertIsDisplayed().performClick()
        assertEquals(1, openPdfClicks)
        assertEquals(1, scanClicks)
    }

    @Test
    fun homeScreen_selectionReconcilesWhenSelectedDocumentsAreRemoved() {
        var docs by mutableStateOf(sampleDocs(4))

        composeRule.setContent {
            MattarTheme(darkTheme = false) {
                HomeScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Select two documents
        composeRule.onNodeWithText("Document 4").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Document 3").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2 selected").assertIsDisplayed()

        // Remove Document 4 -> count reconciles to 1
        docs = docs.filterNot { it.id == "doc_4" }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()

        // Remove Document 3 -> selection mode auto-exits
        docs = docs.filterNot { it.id == "doc_3" }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertDoesNotExist()
        composeRule.onNodeWithText("Mattar").assertIsDisplayed()
    }
}
