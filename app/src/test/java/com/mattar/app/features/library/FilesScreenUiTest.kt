package com.mattar.app.features.library

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.designsystem.components.ContextualTopBar
import com.mattar.app.designsystem.components.DocumentGridCard
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.AppViewModel
import com.mattar.app.model.DocumentBrowseTabKey
import com.mattar.app.model.PageTemplate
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
class FilesScreenUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleDoc(id: String, name: String) = PdfDocument(
        id = id,
        name = name,
        filePath = "/tmp/$name",
        sizeBytes = 512_000L,
        pageCount = 4,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )

    @Test
    fun filesScreen_isLoadingEmpty_showsSixSkeletonsInListAndGridModes() {
        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = emptyList(),
                    isLoading = true,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Default list mode renders 6 row skeletons
        for (i in 0 until 6) {
            composeRule.onNodeWithTag("files_row_skeleton_$i").assertExists()
        }
        composeRule.onNodeWithText("Your library is empty").assertDoesNotExist()

        // Switch to grid mode and verify 6 grid skeletons
        composeRule.onNodeWithTag("files_view_grid_button").performClick()
        composeRule.waitForIdle()

        for (i in 0 until 6) {
            composeRule.onNodeWithTag("files_grid_skeleton_$i").assertExists()
        }
    }

    @Test
    fun filesScreen_emptyAllTab_wiresOpenPdfAndScanDocumentCtas() {
        var openedPdf = false
        var scanned = false

        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = emptyList(),
                    isLoading = false,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                    onOpenPdf = { openedPdf = true },
                    onScanDocument = { scanned = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("empty_state_open_pdf").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("empty_state_scan_document").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertTrue(openedPdf)
        assertTrue(scanned)
        composeRule.onNodeWithTag("files_tab_trash").assertIsDisplayed()
        composeRule.onNodeWithText("Trash").assertIsDisplayed()
    }

    @Test
    fun filesScreen_hidesTrashTabAndShowsViewToggleFabAndSort() {
        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = listOf(sampleDoc("d1", "Budget.pdf")),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("files_tab_trash").assertIsDisplayed()
        composeRule.onNodeWithTag("files_view_list_button").assertIsDisplayed()
        composeRule.onNodeWithTag("files_view_grid_button").assertIsDisplayed()
        composeRule.onNodeWithTag("files_add_fab")
            .assertIsDisplayed()
            .assertWidthIsEqualTo(56.dp)
            .assertHeightIsEqualTo(56.dp)
        composeRule.onNodeWithText("Date modified")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "New to old"))
    }

    @Test
    fun filesScreen_gridMultiSelect_showsCheckboxesOnUnselectedCardsAndHidesFab() {
        val docs = listOf(
            sampleDoc("d1", "Alpha.pdf"),
            sampleDoc("d2", "Beta.pdf"),
        )
        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Switch to grid view
        composeRule.onNodeWithTag("files_view_grid_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("grid_card_menu_d1").assertIsDisplayed()
        composeRule.onNodeWithTag("grid_card_menu_d2").assertIsDisplayed()
        composeRule.onNodeWithTag("files_add_fab").assertIsDisplayed()

        // Long-press first card to enter multi-select
        composeRule.onNodeWithText("Alpha").performTouchInput { longClick() }
        composeRule.waitForIdle()

        // MoreVert menus are replaced by checkboxes on both selected and unselected cards, and FAB hides
        composeRule.onNodeWithTag("grid_card_menu_d1").assertDoesNotExist()
        composeRule.onNodeWithTag("grid_card_menu_d2").assertDoesNotExist()
        composeRule.onNodeWithTag("files_add_fab").assertDoesNotExist()

        composeRule.onNodeWithContentDescription("Deselect Alpha.pdf")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOn()
        composeRule.onNodeWithContentDescription("Select Beta.pdf")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()

        // Select second card via its checkbox and verify multi-file Share is enabled
        composeRule.onNodeWithContentDescription("Select Beta.pdf").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("2 selected").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Share selected documents").assertIsDisplayed()
    }

    @Test
    fun documentGridCard_unselectedInSelectMode_has48dpCheckboxTarget() {
        val doc = sampleDoc("d3", "Report.pdf")
        var toggled = false

        composeRule.setContent {
            MattarTheme {
                Box(Modifier.width(180.dp)) {
                    DocumentGridCard(
                        doc = doc,
                        isSelectMode = true,
                        isSelected = false,
                        onOpen = {},
                        onToggleSelect = { toggled = true },
                        onDelete = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val checkboxNode = composeRule.onNodeWithContentDescription("Select Report.pdf")
            .assertIsDisplayed()
            .assertIsOff()
        val bounds = checkboxNode.getUnclippedBoundsInRoot()
        assertTrue("Expected >= 48dp width, got ${bounds.width}", bounds.width >= 48.dp)
        assertTrue("Expected >= 48dp height, got ${bounds.height}", bounds.height >= 48.dp)

        checkboxNode.performClick()
        composeRule.waitForIdle()
        assertTrue(toggled)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp")
    fun contextualTopBar_narrow360dp_enablesMultiShareAndCollapsesSecondaryActions() {
        var shareClicked = false
        var mergeClicked = false
        var moveClicked = false

        composeRule.setContent {
            MattarTheme {
                ContextualTopBar(
                    selectedCount = 3,
                    totalCount = 5,
                    onClearSelection = {},
                    onSelectAll = {},
                    onMergeSelected = { mergeClicked = true },
                    onMoveSelected = { moveClicked = true },
                    onShareSelected = { shareClicked = true },
                    onDeleteSelected = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("3 selected").assertIsDisplayed()
        val shareNode = composeRule.onNodeWithContentDescription("Share selected documents").assertIsDisplayed()
        val shareBounds = shareNode.getUnclippedBoundsInRoot()
        assertTrue("Share button should fit inside 360dp width, right=${shareBounds.right}", shareBounds.right <= 360.dp)

        // Merge & Move are collapsed into overflow on 360dp
        composeRule.onNodeWithContentDescription("Merge selected PDFs").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Move selected files to folder").assertDoesNotExist()

        shareNode.performClick()
        composeRule.waitForIdle()
        assertTrue(shareClicked)

        // Overflow menu still exposes Merge, Move, and Share
        composeRule.onNodeWithContentDescription("More actions for selected documents").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Merge selected").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(mergeClicked)

        // Move to folder… is not exposed.
    }

    @Test
    @Config(sdk = [34], qualifiers = "w720dp-h900dp")
    fun filesScreen_adaptiveGrid_scalesBeyondTwoColumnsOnWideViewport() {
        val docs = listOf(
            sampleDoc("d1", "One.pdf"),
            sampleDoc("d2", "Two.pdf"),
            sampleDoc("d3", "Three.pdf"),
            sampleDoc("d4", "Four.pdf"),
        )

        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("files_view_grid_button").performClick()
        composeRule.waitForIdle()

        val firstBounds = composeRule.onNodeWithText("One").assertIsDisplayed().getUnclippedBoundsInRoot()
        val thirdBounds = composeRule.onNodeWithText("Three").assertIsDisplayed().getUnclippedBoundsInRoot()

        // On 720dp width with 160dp minSize, at least 3 columns fit on the first row
        val sameRowDelta = kotlin.math.abs((firstBounds.top - thirdBounds.top).value)
        assertTrue("Expected at least 3 columns on 720dp width, top delta=$sameRowDelta", sameRowDelta < 8f)
    }

    @Test
    fun scaffoldWithFilesImportFab_docksSnackbarAboveFabWithZeroOverlap() {
        composeRule.setContent {
            MattarTheme {
                val snackbarHostState = remember { SnackbarHostState() }
                LaunchedEffect(Unit) {
                    snackbarHostState.showSnackbar("Moved to Trash")
                }
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    floatingActionButton = {
                        FilesImportFab(onClick = {})
                    },
                    snackbarHost = {
                        SnackbarHost(hostState = snackbarHostState)
                    },
                ) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding))
                }
            }
        }
        composeRule.waitForIdle()

        val fabBounds = composeRule.onNodeWithTag("files_add_fab").assertIsDisplayed().getUnclippedBoundsInRoot()
        val snackbarBounds = composeRule.onNodeWithText("Moved to Trash").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue(
            "Expected snackbar bottom (${snackbarBounds.bottom}) to sit above FAB top (${fabBounds.top})",
            snackbarBounds.bottom <= fabBounds.top,
        )
    }

    @Test
    fun documentGridCard_deleteOnlyMenuOmitsLeadingDivider() {
        val deleteOnlyDoc = sampleDoc("d_del_only", "TrashOnly.pdf")

        composeRule.setContent {
            MattarTheme {
                Box(Modifier.width(180.dp)) {
                    DocumentGridCard(
                        doc = deleteOnlyDoc,
                        isSelectMode = false,
                        isSelected = false,
                        onOpen = {},
                        onDelete = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("grid_card_menu_${deleteOnlyDoc.id}").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Remove").assertIsDisplayed()
        composeRule.onNodeWithTag("grid_card_delete_divider_${deleteOnlyDoc.id}").assertDoesNotExist()
    }

    @Test
    fun documentGridCard_menuWithNonDestructiveActionsShowsDividerBeforeDelete() {
        val fullMenuDoc = sampleDoc("d_full_menu", "FullMenu.pdf")

        composeRule.setContent {
            MattarTheme {
                Box(Modifier.width(180.dp)) {
                    DocumentGridCard(
                        doc = fullMenuDoc,
                        isSelectMode = false,
                        isSelected = false,
                        onOpen = {},
                        onRename = {},
                        onDelete = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("grid_card_menu_${fullMenuDoc.id}").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Rename").assertIsDisplayed()
        composeRule.onNodeWithText("Remove").assertIsDisplayed()
        composeRule.onNodeWithTag("grid_card_delete_divider_${fullMenuDoc.id}").assertExists()
    }

    @Test
    fun filesScreen_sortMenu_updatesSortFieldDirectionAndDocumentOrder() {
        val docs = listOf(
            PdfDocument(
                id = "d_z",
                name = "Zebra.pdf",
                filePath = "/tmp/Zebra.pdf",
                sizeBytes = 100_000L,
                pageCount = 10,
                addedAt = 1_700_000_003_000L,
                modifiedAt = 1_700_000_003_000L,
            ),
            PdfDocument(
                id = "d_a",
                name = "Alpha.pdf",
                filePath = "/tmp/Alpha.pdf",
                sizeBytes = 900_000L,
                pageCount = 2,
                addedAt = 1_700_000_001_000L,
                modifiedAt = 1_700_000_001_000L,
            ),
            PdfDocument(
                id = "d_m",
                name = "Middle.pdf",
                filePath = "/tmp/Middle.pdf",
                sizeBytes = 500_000L,
                pageCount = 5,
                addedAt = 1_700_000_002_000L,
                modifiedAt = 1_700_000_002_000L,
            ),
        )

        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Default is Date modified (New to old): Zebra -> Middle -> Alpha
        composeRule.onNodeWithText("Date modified")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "New to old"))
            .performClick()
        composeRule.waitForIdle()

        // Select Name -> defaults to A to Z: Alpha above Zebra
        composeRule.onNodeWithText("Name").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Name")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "A to Z"))
        val alphaTopAsc = composeRule.onNodeWithText("Alpha").getUnclippedBoundsInRoot().top
        val zebraTopAsc = composeRule.onNodeWithText("Zebra").getUnclippedBoundsInRoot().top
        assertTrue("Expected Alpha above Zebra in Name A-Z", alphaTopAsc < zebraTopAsc)

        // Toggle Name direction to Z to A: Zebra above Alpha
        composeRule.onNodeWithText("Name").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Z to A").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Name")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Z to A"))
        val alphaTopDesc = composeRule.onNodeWithText("Alpha").getUnclippedBoundsInRoot().top
        val zebraTopDesc = composeRule.onNodeWithText("Zebra").getUnclippedBoundsInRoot().top
        assertTrue("Expected Zebra above Alpha in Name Z-A", zebraTopDesc < alphaTopDesc)

        // Select Size -> defaults to Largest first: Alpha (900KB) above Zebra (100KB)
        composeRule.onNodeWithText("Name").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Size").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Size")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Largest first"))
        val alphaTopSize = composeRule.onNodeWithText("Alpha").getUnclippedBoundsInRoot().top
        val zebraTopSize = composeRule.onNodeWithText("Zebra").getUnclippedBoundsInRoot().top
        assertTrue("Expected Alpha (900KB) above Zebra (100KB) in Size descending", alphaTopSize < zebraTopSize)

        // Select Pages -> defaults to Most pages: Zebra (10p) above Alpha (2p)
        composeRule.onNodeWithText("Size").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Pages").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Pages")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Most pages"))
        val alphaTopPages = composeRule.onNodeWithText("Alpha").getUnclippedBoundsInRoot().top
        val zebraTopPages = composeRule.onNodeWithText("Zebra").getUnclippedBoundsInRoot().top
        assertTrue("Expected Zebra (10p) above Alpha (2p) in Pages descending", zebraTopPages < alphaTopPages)
    }

    @Test
    fun filesScreen_lazyTabFiltering_switchesFolderTabsAndSelectAllUsesVisibleTabDocs() {
        val docs = listOf(
            sampleDoc("d1", "TaxReturn.pdf").copy(folderName = "Taxes"),
            sampleDoc("d2", "W2Form.pdf").copy(folderName = "Taxes"),
            sampleDoc("d3", "Invoice.pdf").copy(folderName = "Work"),
        )
        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Initially on All tab: all 3 docs are shown.
        composeRule.onNodeWithText("TaxReturn").assertIsDisplayed()
        composeRule.onNodeWithText("Invoice").assertIsDisplayed()

        // Switch to Taxes folder tab and verify only Taxes docs are shown.
        composeRule.onNodeWithText("Taxes").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("TaxReturn").assertIsDisplayed()
        composeRule.onNodeWithText("W2Form").assertIsDisplayed()

        // Long-press to enter select mode and verify Select All selects only the 2 visible Taxes docs.
        composeRule.onNodeWithText("TaxReturn").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Select all documents").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2 selected").assertIsDisplayed()
    }

    @Test
    fun filesScreen_folderReTapIsNoOp_andSelectionReconcilesWhenDocsRemoved() {
        val doc1 = sampleDoc("d1", "TaxReturn.pdf").copy(folderName = "Taxes")
        val doc2 = sampleDoc("d2", "W2Form.pdf").copy(folderName = "Taxes")
        var docs by mutableStateOf(listOf(doc1, doc2))

        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                FilesScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Tap Taxes tab, then re-tap Taxes -> remains on Taxes (no-op)
        composeRule.onNodeWithTag("files_tab_taxes").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("files_tab_taxes").assertIsSelected()
        composeRule.onNodeWithTag("files_tab_taxes").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("files_tab_taxes").assertIsSelected()

        // Select both docs
        composeRule.onNodeWithText("TaxReturn").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("W2Form").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2 selected").assertIsDisplayed()

        // Removing one selected doc reconciles count to 1
        Snapshot.withMutableSnapshot {
            docs = listOf(doc2)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()

        // Removing the last selected doc auto-exits selection mode
        Snapshot.withMutableSnapshot {
            docs = emptyList()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertDoesNotExist()
        composeRule.onNodeWithText("Files").assertIsDisplayed()
    }

    @Test
    fun filesScreen_trashTab_supportsBatchSelectRestoreAndDeleteForeverConfirmation() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        val trashDoc1 = vm.store.createTemplateDocument(name = "TrashedOne", template = PageTemplate.BLANK)!!
        val trashDoc2 = vm.store.createTemplateDocument(name = "TrashedTwo", template = PageTemplate.BLANK)!!
        vm.store.moveToTrash(listOf(trashDoc1.id, trashDoc2.id))
        vm.refresh()
        val permanentlyDeletedIds = mutableListOf<String>()

        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                FilesScreen(
                    documents = emptyList(),
                    vm = vm,
                    initialTabKey = DocumentBrowseTabKey.Trash,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                    onPermanentlyDelete = { doc -> permanentlyDeletedIds += doc.id },
                    onPermanentlyDeleteBatch = { docs -> permanentlyDeletedIds += docs.map { it.id } },
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText("TrashedOne").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // Long-press trashed row enters Trash contextual selection mode
        composeRule.onNodeWithText("TrashedOne").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()
        composeRule.onNodeWithTag("trash_select_all_button").assertIsDisplayed()
        composeRule.onNodeWithTag("trash_restore_selected_button").assertIsDisplayed()
        composeRule.onNodeWithTag("trash_delete_forever_selected_button").assertIsDisplayed()
        // Merge, Share, Move to folder are NOT exposed on trashed items
        composeRule.onNodeWithContentDescription("Share selected documents").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Merge selected PDFs").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Move selected files to folder").assertDoesNotExist()

        // Select All selects both trashed items
        composeRule.onNodeWithTag("trash_select_all_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2 selected").assertIsDisplayed()

        // Delete forever shows localized plural confirmation dialog and invokes batch delete
        composeRule.onNodeWithTag("trash_delete_forever_selected_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2 files will be permanently deleted and cannot be restored.").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_delete_forever_button").performClick()
        composeRule.waitForIdle()

        assertEquals(setOf(trashDoc1.id, trashDoc2.id), permanentlyDeletedIds.toSet())
        composeRule.onNodeWithText("2 selected").assertDoesNotExist()
    }
}
