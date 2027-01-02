package com.mattar.app.designsystem.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfDocument
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class DocumentCardsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleDoc(
        id: String = "doc-1",
        name: String = "Quarterly Report.pdf",
        isFavorite: Boolean = false,
        isEncrypted: Boolean = false,
    ) = PdfDocument(
        id = id,
        name = name,
        filePath = "/tmp/$name",
        sizeBytes = 256_000L,
        pageCount = 6,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
        isFavorite = isFavorite,
        isEncrypted = isEncrypted,
    )

    @Test
    fun documentRow_swipeStartToEnd_invokesToggleFavoriteAndResets() {
        val doc = sampleDoc(id = "swipe-fav", name = "StarMe.pdf")
        var favoriteCount = 0
        var deleteCount = 0

        composeRule.setContent {
            MattarTheme {
                DocumentRow(
                    doc = doc,
                    onOpen = {},
                    modifier = Modifier.fillMaxWidth(),
                    onToggleFavorite = { favoriteCount++ },
                    onDelete = { deleteCount++ },
                    enableSwipeActions = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("StarMe").performTouchInput {
            swipeRight(startX = left + 16f, endX = right - 16f)
        }
        composeRule.waitForIdle()

        assertEquals(1, favoriteCount)
        assertEquals(0, deleteCount)
        composeRule.onNodeWithText("StarMe").assertIsDisplayed()
    }

    @Test
    fun documentRow_swipeEndToStart_invokesDeleteAndResets() {
        val doc = sampleDoc(id = "swipe-del", name = "DeleteMe.pdf")
        var favoriteCount = 0
        var deleteCount = 0

        composeRule.setContent {
            MattarTheme {
                DocumentRow(
                    doc = doc,
                    onOpen = {},
                    modifier = Modifier.fillMaxWidth(),
                    onToggleFavorite = { favoriteCount++ },
                    onDelete = { deleteCount++ },
                    enableSwipeActions = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("DeleteMe").performTouchInput {
            swipeLeft(startX = right - 16f, endX = left + 16f)
        }
        composeRule.waitForIdle()

        assertEquals(0, favoriteCount)
        assertEquals(1, deleteCount)
        composeRule.onNodeWithText("DeleteMe").assertIsDisplayed()
    }

    @Test
    fun documentRow_swipeDisabled_skipsSwipeCallbacks() {
        val disabledDoc = sampleDoc(id = "swipe-disabled", name = "DisabledSwipe.pdf")
        var favoriteCount = 0
        var deleteCount = 0

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.fillMaxWidth()) {
                    DocumentRow(
                        doc = disabledDoc,
                        onOpen = {},
                        onToggleFavorite = { favoriteCount++ },
                        onDelete = { deleteCount++ },
                        enableSwipeActions = false,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("DisabledSwipe").performTouchInput {
            swipeRight(startX = left + 16f, endX = right - 16f)
            swipeLeft(startX = right - 16f, endX = left + 16f)
        }
        composeRule.waitForIdle()
        assertEquals(0, favoriteCount)
        assertEquals(0, deleteCount)
    }

    @Test
    fun documentRow_selectMode_skipsSwipeCallbacks() {
        val selectDoc = sampleDoc(id = "swipe-select", name = "SelectSwipe.pdf")
        var favoriteCount = 0
        var deleteCount = 0

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.fillMaxWidth()) {
                    DocumentRow(
                        doc = selectDoc,
                        onOpen = {},
                        onToggleFavorite = { favoriteCount++ },
                        onDelete = { deleteCount++ },
                        isSelectMode = true,
                        enableSwipeActions = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("SelectSwipe").performTouchInput {
            swipeRight(startX = left + 16f, endX = right - 16f)
            swipeLeft(startX = right - 16f, endX = left + 16f)
        }
        composeRule.waitForIdle()
        assertEquals(0, favoriteCount)
        assertEquals(0, deleteCount)
    }

    @Test
    fun documentRow_overflowMenu_invokesAllNineActions() {
        val doc = sampleDoc(id = "row-menu", name = "RowMenu.pdf", isFavorite = false)
        val invoked = mutableListOf<String>()

        composeRule.setContent {
            MattarTheme {
                DocumentRow(
                    doc = doc,
                    onOpen = {},
                    onToggleFavorite = { invoked.add("favorite") },
                    onRename = { invoked.add("rename") },
                    onExportAs = { invoked.add("export") },
                    onCompress = { invoked.add("compress") },
                    onProtect = { invoked.add("protect") },
                    onDuplicate = { invoked.add("duplicate") },
                    onShare = { invoked.add("share") },
                    onDelete = { invoked.add("delete") },
                )
            }
        }
        composeRule.waitForIdle()

        val expectedLabels = listOf(
            "Add star" to "favorite",
            "Rename" to "rename",
            "Export as…" to "export",
            "Compress PDF" to "compress",
            "Protect PDF" to "protect",
            "Duplicate" to "duplicate",
            "Share" to "share",
            "Remove" to "delete",
        )
        expectedLabels.forEach { (label, key) ->
            composeRule.onNodeWithContentDescription("More actions for ${doc.name}").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(label).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(key, invoked.last())
        }
        assertEquals(expectedLabels.map { it.second }, invoked)
    }

    @Test
    fun documentGridCard_overflowMenu_preservesTestTagAndInvokesAllNineActions() {
        val doc = sampleDoc(id = "grid-menu", name = "GridMenu.pdf", isFavorite = true)
        val invoked = mutableListOf<String>()

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.width(180.dp)) {
                    DocumentGridCard(
                        doc = doc,
                        onOpen = {},
                        onToggleFavorite = { invoked.add("favorite") },
                        onRename = { invoked.add("rename") },
                        onExportAs = { invoked.add("export") },
                        onCompress = { invoked.add("compress") },
                        onProtect = { invoked.add("protect") },
                        onDuplicate = { invoked.add("duplicate") },
                        onShare = { invoked.add("share") },
                        onDelete = { invoked.add("delete") },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val expectedLabels = listOf(
            "Remove star" to "favorite",
            "Rename" to "rename",
            "Export as…" to "export",
            "Compress PDF" to "compress",
            "Protect PDF" to "protect",
            "Duplicate" to "duplicate",
            "Share" to "share",
            "Remove" to "delete",
        )
        expectedLabels.forEach { (label, key) ->
            composeRule.onNodeWithTag("grid_card_menu_${doc.id}").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("grid_card_delete_divider_${doc.id}").assertExists()
            composeRule.onNodeWithText(label).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(key, invoked.last())
        }
        assertEquals(expectedLabels.map { it.second }, invoked)
    }

    @Test
    fun documentRow_deleteOnly_rendersDeleteWithoutLeadingDivider() {
        val deleteOnlyRowDoc = sampleDoc(id = "row-del-only", name = "RowDeleteOnly.pdf")
        var deleted = false
        composeRule.setContent {
            MattarTheme {
                DocumentRow(
                    doc = deleteOnlyRowDoc,
                    onOpen = {},
                    onDelete = { deleted = true },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("More actions for ${deleteOnlyRowDoc.name}")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Remove").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(true, deleted)
    }

    @Test
    fun documentGridCard_deleteOnly_omitsLeadingDivider() {
        val deleteOnlyGridDoc = sampleDoc(id = "grid-del-only", name = "GridDeleteOnly.pdf")
        var deleted = false
        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.width(180.dp)) {
                    DocumentGridCard(
                        doc = deleteOnlyGridDoc,
                        onOpen = {},
                        onDelete = { deleted = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("grid_card_menu_${deleteOnlyGridDoc.id}")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("grid_card_delete_divider_${deleteOnlyGridDoc.id}").assertDoesNotExist()
        composeRule.onNodeWithText("Remove").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(true, deleted)
    }

    @Test
    fun documentCards_noMenuCallbacks_hideOverflowButton() {
        val noActionsRowDoc = sampleDoc(id = "row-no-actions", name = "NoActionsRow.pdf")
        val noActionsGridDoc = sampleDoc(id = "grid-no-actions", name = "NoActionsGrid.pdf")
        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.width(180.dp)) {
                    DocumentRow(
                        doc = noActionsRowDoc,
                        onOpen = {},
                    )
                    DocumentGridCard(
                        doc = noActionsGridDoc,
                        onOpen = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("More actions for ${noActionsRowDoc.name}").assertDoesNotExist()
        composeRule.onNodeWithTag("grid_card_menu_${noActionsGridDoc.id}").assertDoesNotExist()
    }

    @Test
    fun documentRow_actionsOverload_invokesOpenAndAllOverflowCallbacks() {
        val doc = sampleDoc(id = "row-actions", name = "RowActions.pdf", isFavorite = false)
        val invoked = mutableListOf<Pair<String, String>>()
        val actions = DocumentRowActions(
            onOpen = { invoked.add("open" to it.id) },
            onToggleFavorite = { invoked.add("favorite" to it.id) },
            onDuplicate = { invoked.add("duplicate" to it.id) },
            onDelete = { invoked.add("delete" to it.id) },
            onShare = { invoked.add("share" to it.id) },
            onRename = { invoked.add("rename" to it.id) },
            onExportAs = { invoked.add("export" to it.id) },
            onCompress = { invoked.add("compress" to it.id) },
            onProtect = { invoked.add("protect" to it.id) },
        )

        composeRule.setContent {
            MattarTheme {
                DocumentRow(
                    doc = doc,
                    actions = actions,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("RowActions").performClick()
        composeRule.waitForIdle()
        assertEquals("open" to doc.id, invoked.last())

        val expectedLabels = listOf(
            "Add star" to "favorite",
            "Rename" to "rename",
            "Export as…" to "export",
            "Compress PDF" to "compress",
            "Protect PDF" to "protect",
            "Duplicate" to "duplicate",
            "Share" to "share",
            "Remove" to "delete",
        )
        expectedLabels.forEach { (label, key) ->
            composeRule.onNodeWithContentDescription("More actions for ${doc.name}").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(label).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(key to doc.id, invoked.last())
        }
    }

    @Test
    fun documentGridCard_actionsOverload_invokesOpenAndAllOverflowCallbacks() {
        val doc = sampleDoc(id = "grid-actions", name = "GridActions.pdf", isFavorite = true)
        val invoked = mutableListOf<Pair<String, String>>()
        val actions = DocumentRowActions(
            onOpen = { invoked.add("open" to it.id) },
            onToggleFavorite = { invoked.add("favorite" to it.id) },
            onDuplicate = { invoked.add("duplicate" to it.id) },
            onDelete = { invoked.add("delete" to it.id) },
            onShare = { invoked.add("share" to it.id) },
            onRename = { invoked.add("rename" to it.id) },
            onExportAs = { invoked.add("export" to it.id) },
            onCompress = { invoked.add("compress" to it.id) },
            onProtect = { invoked.add("protect" to it.id) },
        )

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.width(180.dp)) {
                    DocumentGridCard(
                        doc = doc,
                        actions = actions,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("GridActions").performClick()
        composeRule.waitForIdle()
        assertEquals("open" to doc.id, invoked.last())

        val expectedLabels = listOf(
            "Remove star" to "favorite",
            "Rename" to "rename",
            "Export as…" to "export",
            "Compress PDF" to "compress",
            "Protect PDF" to "protect",
            "Duplicate" to "duplicate",
            "Share" to "share",
            "Remove" to "delete",
        )
        expectedLabels.forEach { (label, key) ->
            composeRule.onNodeWithTag("grid_card_menu_${doc.id}").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(label).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(key to doc.id, invoked.last())
        }
    }

    @Test
    fun documentCards_actionsOverload_omitsNullOptionalMenuActions() {
        val rowDoc = sampleDoc(id = "row-null-opt", name = "RowNullOpt.pdf")
        val gridDoc = sampleDoc(id = "grid-null-opt", name = "GridNullOpt.pdf")
        val actions = DocumentRowActions(
            onOpen = {},
            onToggleFavorite = {},
            onDuplicate = {},
            onDelete = {},
            onShare = {},
            onRename = null,
            onExportAs = null,
            onCompress = null,
            onProtect = null,
        )

        composeRule.setContent {
            MattarTheme {
                androidx.compose.foundation.layout.Column(modifier = Modifier.width(240.dp)) {
                    DocumentRow(
                        doc = rowDoc,
                        actions = actions,
                    )
                    DocumentGridCard(
                        doc = gridDoc,
                        actions = actions,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("More actions for ${rowDoc.name}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Add star").assertIsDisplayed()
        composeRule.onNodeWithText("Rename").assertDoesNotExist()
        composeRule.onNodeWithText("Export as…").assertDoesNotExist()
        composeRule.onNodeWithText("Compress PDF").assertDoesNotExist()
        composeRule.onNodeWithText("Protect PDF").assertDoesNotExist()
        composeRule.onNodeWithText("Duplicate").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("grid_card_menu_${gridDoc.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Add star").assertIsDisplayed()
        composeRule.onNodeWithText("Rename").assertDoesNotExist()
        composeRule.onNodeWithText("Export as…").assertDoesNotExist()
        composeRule.onNodeWithText("Compress PDF").assertDoesNotExist()
        composeRule.onNodeWithText("Protect PDF").assertDoesNotExist()
        composeRule.onNodeWithText("Share").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun documentGridCard_actionsOverload_selectModeTapTogglesSelectionInsteadOfOpening() {
        val doc = sampleDoc(id = "grid-select", name = "GridSelect.pdf")
        var openCount = 0
        var toggleCount = 0
        val actions = DocumentRowActions(
            onOpen = { openCount++ },
            onToggleFavorite = {},
            onDuplicate = {},
            onDelete = {},
            onShare = {},
        )

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.width(180.dp)) {
                    DocumentGridCard(
                        doc = doc,
                        actions = actions,
                        isSelectMode = true,
                        isSelected = false,
                        onToggleSelect = { toggleCount++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("GridSelect").performClick()
        composeRule.waitForIdle()
        assertEquals(0, openCount)
        assertEquals(1, toggleCount)
    }

    @Test
    fun documentRow_selectionCheckbox_exposesSemanticsAndHandlesNullToggleSelect() {
        val interactiveDoc = sampleDoc(id = "row-chk-1", name = "RowCheckInteractive.pdf")
        val disabledDoc = sampleDoc(id = "row-chk-2", name = "RowCheckDisabled.pdf")
        var toggleCount = 0

        composeRule.setContent {
            MattarTheme {
                androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxWidth()) {
                    DocumentRow(
                        doc = interactiveDoc,
                        onOpen = {},
                        isSelectMode = true,
                        isSelected = false,
                        onToggleSelect = { toggleCount++ },
                    )
                    DocumentRow(
                        doc = disabledDoc,
                        onOpen = {},
                        isSelectMode = true,
                        isSelected = true,
                        onToggleSelect = null,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Select ${interactiveDoc.name}", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, toggleCount)

        composeRule.onNodeWithContentDescription("Deselect ${disabledDoc.name}", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOn()
            .assertIsNotEnabled()
    }

    @Test
    fun documentGridCard_selectionCheckbox_exposesSemanticsAndFallsBackToOnOpenWhenToggleNull() {
        val toggleDoc = sampleDoc(id = "grid-chk-1", name = "GridCheckToggle.pdf")
        val fallbackDoc = sampleDoc(id = "grid-chk-2", name = "GridCheckFallback.pdf")
        var toggleCount = 0
        var openCount = 0

        composeRule.setContent {
            MattarTheme {
                androidx.compose.foundation.layout.Column(modifier = Modifier.width(180.dp)) {
                    DocumentGridCard(
                        doc = toggleDoc,
                        onOpen = {},
                        isSelectMode = true,
                        isSelected = true,
                        onToggleSelect = { toggleCount++ },
                    )
                    DocumentGridCard(
                        doc = fallbackDoc,
                        onOpen = { openCount++ },
                        isSelectMode = true,
                        isSelected = false,
                        onToggleSelect = null,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Deselect ${toggleDoc.name}", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOn()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, toggleCount)

        composeRule.onNodeWithContentDescription("Select ${fallbackDoc.name}", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, openCount)
    }

    @Test
    fun documentCards_metadataRow_displaysEncryptedAndStarredIconsAndRespectsSubtitleOverride() {
        val rowDoc = sampleDoc(id = "meta-row", name = "SecretRow.pdf", isFavorite = true, isEncrypted = true)
        val gridDoc = sampleDoc(id = "meta-grid", name = "SecretGrid.pdf", isFavorite = true, isEncrypted = true)
        val overrideDoc = sampleDoc(id = "meta-override", name = "OverrideRow.pdf", isFavorite = true, isEncrypted = true)

        composeRule.setContent {
            MattarTheme {
                androidx.compose.foundation.layout.Column(modifier = Modifier.width(240.dp)) {
                    DocumentRow(
                        doc = rowDoc,
                        onOpen = {},
                    )
                    DocumentGridCard(
                        doc = gridDoc,
                        onOpen = {},
                    )
                    DocumentRow(
                        doc = overrideDoc,
                        onOpen = {},
                        subtitleOverride = "Custom subtitle",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            2,
            composeRule.onAllNodes(
                SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Password protected")),
                useUnmergedTree = true,
            ).fetchSemanticsNodes().size,
        )
        assertEquals(
            2,
            composeRule.onAllNodes(
                SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Starred")),
                useUnmergedTree = true,
            ).fetchSemanticsNodes().size,
        )
        composeRule.onNodeWithText("Custom subtitle").assertIsDisplayed()
    }
}
