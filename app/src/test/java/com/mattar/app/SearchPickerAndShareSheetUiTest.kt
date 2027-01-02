package com.mattar.app

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.input.ImeAction
import com.mattar.app.data.SearchIndexSyncState
import com.mattar.app.data.SharedPdfPreview
import com.mattar.app.designsystem.components.DocumentPickerDialog
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.PendingExternalShare
import com.mattar.app.features.search.GlobalSearchSheet
import com.mattar.app.model.DeepSearchHit
import com.mattar.app.model.PdfDocument
import com.mattar.app.navigation.ExternalShareImportSheet
import com.mattar.app.navigation.formatSharedPdfPreviewLabel
import com.mattar.app.testing.assertMinTouchTarget48dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchPickerAndShareSheetUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleDoc(
        id: String,
        name: String,
        folderName: String? = null,
    ): PdfDocument = PdfDocument(
        id = id,
        name = name,
        filePath = "/tmp/$name",
        sizeBytes = 4096L,
        pageCount = 3,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
        folderName = folderName,
    )

    @Test
    fun globalSearchSheet_clearsStaleHitsAndSuppressesEmptyStateDuringDebounce() {
        val doc = sampleDoc(id = "doc-1", name = "Budget.pdf")

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MattarTheme {
                GlobalSearchSheet(
                    documents = listOf(doc),
                    onSearchDeepContent = { query ->
                        if (query == "alpha") {
                            listOf(DeepSearchHit(doc, pageIndex = 1, snippet = "Alpha revenue details"))
                        } else {
                            emptyList()
                        }
                    },
                    onOpenDocumentAtPage = { _, _ -> },
                    onLaunchTool = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(100)
        composeRule.waitForIdle()

        // Verify Search IME action is configured on the search input
        composeRule.onNodeWithTag("global_search_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ImeAction, ImeAction.Search))

        // First query that produces a deep hit
        composeRule.onNodeWithTag("global_search_input").performTextInput("alpha")
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.mainClock.advanceTimeByFrame()
            runCatching {
                composeRule.onNodeWithText("Alpha revenue details").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // Replace with a non-matching 2+ char query: stale hits clear immediately and
        // zero-results empty state stays hidden during the 220ms debounce window.
        composeRule.onNodeWithTag("global_search_input").performTextReplacement("zzzz")
        composeRule.mainClock.advanceTimeBy(50)
        composeRule.onNodeWithText("Alpha revenue details").assertDoesNotExist()
        composeRule.onNodeWithTag("global_search_empty_state").assertDoesNotExist()

        // After the debounce window and scan completion, the empty state appears.
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.mainClock.advanceTimeByFrame()
            runCatching {
                composeRule.onNodeWithTag("global_search_empty_state").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // Triggering the Search IME action executes cleanly without crashing.
        composeRule.onNodeWithTag("global_search_input").performImeAction()
    }

    @Test
    fun globalSearchSheet_triggersOpenSyncRefreshesOnRevisionAndSubmitsOnImeSearch() {
        val doc = sampleDoc(id = "doc-1", name = "Budget.pdf")
        var openSyncCount = 0
        var revision by mutableLongStateOf(0L)
        var submitCallCount = 0

        composeRule.setContent {
            MattarTheme {
                GlobalSearchSheet(
                    documents = listOf(doc),
                    searchIndexRevision = revision,
                    onOpenSearch = { openSyncCount++ },
                    onSearchDeepContent = { query ->
                        if (query == "needle" && revision >= 1L) {
                            listOf(DeepSearchHit(doc, pageIndex = 0, snippet = "Newly indexed needle hit"))
                        } else {
                            emptyList()
                        }
                    },
                    onSubmitDeepContentSearch = { query ->
                        submitCallCount++
                        if (query == "submatch") {
                            listOf(DeepSearchHit(doc, pageIndex = 2, snippet = "Fallback submatch hit"))
                        } else {
                            emptyList()
                        }
                    },
                    onOpenDocumentAtPage = { _, _ -> },
                    onLaunchTool = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals("Opening GlobalSearchSheet should trigger background sync once", 1, openSyncCount)

        // Type query before background indexing finishes -> no hits yet
        composeRule.onNodeWithTag("global_search_input").performTextInput("needle")
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Newly indexed needle hit").assertDoesNotExist()

        // Background indexing commits -> revision increments -> active query refreshes automatically
        Snapshot.withMutableSnapshot {
            revision = 1L
        }
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText("Newly indexed needle hit").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // Mid-word query returns empty during live typing, then succeeds on explicit Search IME submit
        composeRule.onNodeWithTag("global_search_input").performTextReplacement("submatch")
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Fallback submatch hit").assertDoesNotExist()

        composeRule.onNodeWithTag("global_search_input").performImeAction()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText("Fallback submatch hit").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        assertEquals(1, submitCallCount)
    }

    @Test
    fun globalSearchSheet_showsErrorCardWithRetryAndSuppressesEmptyState() {
        val doc = sampleDoc(id = "doc-1", name = "Budget.pdf")
        var shouldFail = true
        var retryIndexCalls = 0

        composeRule.setContent {
            MattarTheme {
                GlobalSearchSheet(
                    documents = listOf(doc),
                    onSearchDeepContent = { query ->
                        if (shouldFail) {
                            throw android.database.sqlite.SQLiteException("Simulated index read error")
                        }
                        if (query == "revenue") {
                            listOf(DeepSearchHit(doc, pageIndex = 0, snippet = "Recovered revenue match"))
                        } else {
                            emptyList()
                        }
                    },
                    onRetrySearchIndex = { retryIndexCalls++ },
                    onOpenDocumentAtPage = { _, _ -> },
                    onLaunchTool = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("global_search_input").performTextInput("revenue")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithTag("global_search_error_card").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("global_search_empty_state").assertDoesNotExist()

        shouldFail = false
        composeRule.onNodeWithTag("global_search_retry_button").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText("Recovered revenue match").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        assertEquals(1, retryIndexCalls)
        composeRule.onNodeWithTag("global_search_error_card").assertDoesNotExist()
    }

    @Test
    fun globalSearchSheet_showsIndexingCardDuringBackgroundSyncAndPartialWordCueAfterZeroHitLiveSearch() {
        val doc = sampleDoc(id = "doc-1", name = "Budget.pdf")
        var syncState by mutableStateOf(
            SearchIndexSyncState(isIndexing = true, indexedCount = 1, totalCount = 3),
        )
        var submitCallCount = 0

        composeRule.setContent {
            MattarTheme {
                GlobalSearchSheet(
                    documents = listOf(doc),
                    searchIndexSyncState = syncState,
                    onSearchDeepContent = { emptyList() },
                    onSubmitDeepContentSearch = { query ->
                        submitCallCount++
                        if (query == "needle") {
                            listOf(DeepSearchHit(doc, pageIndex = 1, snippet = "Partial word needle hit"))
                        } else {
                            emptyList()
                        }
                    },
                    onOpenDocumentAtPage = { _, _ -> },
                    onLaunchTool = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("global_search_input").performTextInput("needle")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithTag("global_search_indexing_card").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Indexing PDF pages (1 of 3)…").assertIsDisplayed()
        composeRule.onNodeWithTag("global_search_empty_state").assertDoesNotExist()

        // Once background indexing finishes, zero-hit live search shows the partial-word cue
        Snapshot.withMutableSnapshot {
            syncState = SearchIndexSyncState(isIndexing = false, indexedCount = 0, totalCount = 0)
        }
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithTag("global_search_partial_word_button").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        composeRule.onNodeWithTag("global_search_partial_word_button").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText("Partial word needle hit").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        assertEquals(1, submitCallCount)
    }

    @Test
    fun documentPickerDialog_crossTabSelectAllPreservesOtherTabsAndUsesTabSemantics() {
        val workDoc = sampleDoc(id = "work-1", name = "WorkPlan.pdf", folderName = "Work")
        val personalDoc1 = sampleDoc(id = "pers-1", name = "ReceiptOne.pdf", folderName = "Personal")
        val personalDoc2 = sampleDoc(id = "pers-2", name = "ReceiptTwo.pdf", folderName = "Personal")
        var confirmedIds: Set<String> = emptySet()

        composeRule.setContent {
            MattarTheme {
                DocumentPickerDialog(
                    documents = listOf(workDoc, personalDoc1, personalDoc2),
                    title = "Select PDFs to merge",
                    multiSelect = true,
                    onDismiss = {},
                    onConfirm = { docs -> confirmedIds = docs.map { it.id }.toSet() },
                )
            }
        }
        composeRule.waitForIdle()

        // Tabs expose Role.Tab semantics and All is initially selected
        composeRule.onNodeWithText("All")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsSelected()
        composeRule.onNodeWithText("Work")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        composeRule.onNodeWithText("Personal")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

        // Switch to Work tab and select WorkPlan
        composeRule.onNodeWithText("Work").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("WorkPlan").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1 selected").assertIsDisplayed()
        // Redundant MoreVert overflow button is removed
        composeRule.onNodeWithContentDescription("More actions").assertDoesNotExist()
        composeRule.onNodeWithTag("picker_select_all_button").assertMinTouchTarget48dp()
        composeRule.onNodeWithTag("picker_confirm_selection_button").assertMinTouchTarget48dp()

        // Switch to Personal tab and tap Select all -> adds both Personal docs while preserving WorkPlan
        composeRule.onNodeWithText("Personal").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("picker_select_all_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("3 selected").assertIsDisplayed()

        // Tap Select all again (now Deselect all for Personal) -> removes Personal docs, keeps WorkPlan
        composeRule.onNodeWithTag("picker_select_all_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()

        // Confirm selection returns WorkPlan
        composeRule.onNodeWithTag("picker_confirm_selection_button").performClick()
        composeRule.waitForIdle()
        assertEquals(setOf("work-1"), confirmedIds)
    }

    @Test
    fun documentPickerDialog_singleSelectEnforcesSingleSelectionOnLongPressAndTap() {
        val doc1 = sampleDoc(id = "doc-1", name = "AlphaReport.pdf")
        val doc2 = sampleDoc(id = "doc-2", name = "BetaReport.pdf")
        val confirmedBatches = mutableListOf<List<String>>()

        composeRule.setContent {
            MattarTheme {
                DocumentPickerDialog(
                    documents = listOf(doc1, doc2),
                    title = "Select PDF",
                    multiSelect = false,
                    onDismiss = {},
                    onConfirm = { docs -> confirmedBatches += docs.map { it.id } },
                )
            }
        }
        composeRule.waitForIdle()

        // Long-pressing in single-select mode selects only that single document
        composeRule.onNodeWithText("AlphaReport").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()

        // Tapping another document replaces the selection instead of appending a second ID
        composeRule.onNodeWithText("BetaReport").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()
        composeRule.onNodeWithText("2 selected").assertDoesNotExist()

        // Confirming selection returns only the single selected document
        composeRule.onNodeWithTag("picker_confirm_selection_button").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf("doc-2")), confirmedBatches)
    }

    @Test
    fun externalShareImportSheet_showsBadgesForLongNamesAndExpressiveProgressBar() {
        val longLocked = SharedPdfPreview(
            uri = Uri.parse("content://docs/locked.pdf"),
            displayName = "Quarterly_Financial_Consolidation_Report_2026_Confidential_Final_v9.pdf",
            isEncrypted = true,
        )
        val longPages = SharedPdfPreview(
            uri = Uri.parse("content://docs/pages.pdf"),
            displayName = "Enterprise_Architecture_Specification_Document_Revision_14.pdf",
            pageCount = 12,
        )
        val pending = PendingExternalShare(
            uris = listOf(longLocked.uri, longPages.uri),
            items = listOf(longLocked, longPages),
            isLoadingPreviews = true,
        )

        composeRule.setContent {
            MattarTheme {
                ExternalShareImportSheet(
                    pendingShare = pending,
                    onMergeIntoOne = {},
                    onImportSeparately = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // MattarProgressBar renders while loading previews
        composeRule.onNodeWithTag("external_share_loading_progress").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Operation in progress").assertIsDisplayed()

        // Trailing badges remain visible alongside long filenames
        composeRule.onNodeWithText("Locked", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("12 pages", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        // Merged accessibility contentDescription preserves formatSharedPdfPreviewLabel
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        composeRule.onNodeWithContentDescription(formatSharedPdfPreviewLabel(context, longLocked)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription(formatSharedPdfPreviewLabel(context, longPages)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun globalSearchSheet_recentAndDocumentsUseOnOpenDocument_andPageMatchesUsePageCallback() {
        val doc = sampleDoc(id = "doc-1", name = "Budget.pdf")
        val openedDocuments = mutableListOf<String>()
        val openedAtPageWithQuery = mutableListOf<Triple<String, Int, String>>()

        composeRule.setContent {
            MattarTheme {
                GlobalSearchSheet(
                    documents = listOf(doc),
                    onSearchDeepContent = { query ->
                        if (query == "budget") {
                            listOf(DeepSearchHit(doc, pageIndex = 0, snippet = "Budget overview page one"))
                        } else {
                            emptyList()
                        }
                    },
                    onOpenDocument = { openedDoc -> openedDocuments += openedDoc.id },
                    onOpenDocumentAtPage = { _, _ -> },
                    onOpenDocumentAtPageWithQuery = { openedDoc, pageIndex, q ->
                        openedAtPageWithQuery += Triple(openedDoc.id, pageIndex, q)
                    },
                    onLaunchTool = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Tapping a Recent document row invokes onOpenDocument (resuming last-read page)
        composeRule.onNodeWithText("Budget").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("doc-1"), openedDocuments)
        assertEquals(emptyList<Triple<String, Int, String>>(), openedAtPageWithQuery)

        // 2. Typing a query shows both matching Documents row and Page Matches row (pageIndex = 0)
        composeRule.onNodeWithTag("global_search_input").performTextInput("budget")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText("Budget overview page one").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // Tapping Page Matches row calls onOpenDocumentAtPageWithQuery with pageIndex = 0
        composeRule.onNodeWithText("Budget overview page one").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Triple("doc-1", 0, "budget")), openedAtPageWithQuery)
    }

    @Test
    fun globalSearchSheet_reconcilesLiveDeepHitsOnRenameAndDelete_andUsesLocalizedPageLabel() {
        val doc1 = sampleDoc(id = "doc-1", name = "Budget.pdf")
        val doc2 = sampleDoc(id = "doc-2", name = "Receipt.pdf")
        var liveDocs by mutableStateOf(listOf(doc1, doc2))
        var deepSearchCount = 0
        var lastOpenedDocName: String? = null

        composeRule.setContent {
            MattarTheme {
                GlobalSearchSheet(
                    documents = liveDocs,
                    onSearchDeepContent = { query ->
                        deepSearchCount++
                        if (query == "revenue") {
                            listOf(
                                DeepSearchHit(doc1, pageIndex = 0, snippet = "First revenue summary"),
                                DeepSearchHit(doc2, pageIndex = 2, snippet = "Third page receipt revenue"),
                            )
                        } else {
                            emptyList()
                        }
                    },
                    onOpenDocumentAtPage = { openedDoc, _ -> lastOpenedDocName = openedDoc.name },
                    onLaunchTool = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("global_search_input").performTextInput("revenue")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText("Matches inside PDF pages (2)").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        assertEquals(1, deepSearchCount)

        // Localized "Page %1$d" labels are shown instead of bare numbers
        composeRule.onNodeWithText("Page 1").assertIsDisplayed()
        composeRule.onNodeWithText("Page 3").assertIsDisplayed()
        composeRule.onNodeWithText("1").assertDoesNotExist()
        composeRule.onNodeWithText("3").assertDoesNotExist()

        // Rename doc1 and delete doc2 without incrementing searchIndexRevision or re-querying SQLite
        Snapshot.withMutableSnapshot {
            liveDocs = listOf(doc1.copy(name = "AnnualBudget.pdf"))
        }
        composeRule.waitForIdle()

        assertEquals("Live reconciliation should not re-query SQLite", 1, deepSearchCount)
        composeRule.onNodeWithText("Matches inside PDF pages (1)").assertIsDisplayed()
        composeRule.onNodeWithText("AnnualBudget").assertIsDisplayed()
        composeRule.onNodeWithText("Third page receipt revenue").assertDoesNotExist()

        // Clicking the reconciled hit passes the live renamed document snapshot
        composeRule.onNodeWithText("First revenue summary").performClick()
        composeRule.waitForIdle()
        assertEquals("AnnualBudget.pdf", lastOpenedDocName)

        // Deleting the last matching document transitions cleanly to zero-results empty state
        Snapshot.withMutableSnapshot {
            liveDocs = emptyList()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("global_search_empty_state").assertIsDisplayed()
    }

    @Test
    fun globalSearchSheet_oneCharQueryShowsInlineHintWithMatchesAndInEmptyState() {
        val doc = sampleDoc(id = "doc-1", name = "Budget.pdf")
        var deepSearchCount = 0

        composeRule.setContent {
            MattarTheme {
                GlobalSearchSheet(
                    documents = listOf(doc),
                    onSearchDeepContent = {
                        deepSearchCount++
                        emptyList()
                    },
                    onOpenDocumentAtPage = { _, _ -> },
                    onLaunchTool = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // 1-char query that matches filename/tools still shows inline hint
        composeRule.onNodeWithTag("global_search_input").performTextInput("b")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Budget").assertIsDisplayed()
        composeRule.onNodeWithTag("global_search_min_chars_hint").assertIsDisplayed()
        composeRule.onNodeWithText("Type at least 2 characters to search inside PDF pages.").assertIsDisplayed()
        assertEquals(0, deepSearchCount)

        // 1-char query with zero matches shows inline hint inside zero-results empty state
        composeRule.onNodeWithTag("global_search_input").performTextReplacement("q")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("global_search_empty_state").assertIsDisplayed()
        composeRule.onNodeWithTag("global_search_min_chars_hint").assertIsDisplayed()
        assertEquals(0, deepSearchCount)
    }
}
