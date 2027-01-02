package com.mattar.app.accessibility

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.DocumentSortViewBar
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarDropdownMenu
import com.mattar.app.designsystem.components.MattarSelectableMenuItem
import com.mattar.app.designsystem.components.MattarSelectionBadge
import com.mattar.app.designsystem.components.MattarSheetActionRow
import com.mattar.app.designsystem.components.MattarSwitchMenuItem
import com.mattar.app.designsystem.components.MattarSwitchRow
import com.mattar.app.designsystem.components.MoveToFolderSheet
import com.mattar.app.features.create.TemplateCreationOptions
import com.mattar.app.features.create.TemplateCreationSetupSheet
import com.mattar.app.features.tools.CompressToolboxSheetContent
import com.mattar.app.model.DocumentSortField
import com.mattar.app.model.PageTemplate
import com.mattar.app.model.PdfDocument
import com.mattar.app.testing.MattarA11yTestHost
import com.mattar.app.testing.assertMinTouchTarget48dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class SelectionMenuAndSheetCoherencyTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun mattarSelectableMenuItem_exposesSelectedSemanticsAndInvokesClick() {
        var selectedOption by mutableIntStateOf(0)

        composeRule.setContent {
            MattarA11yTestHost {
                Box(modifier = Modifier.padding(16.dp)) {
                    MattarDropdownMenu(
                        expanded = true,
                        onDismissRequest = {},
                    ) {
                        Column(modifier = Modifier.selectableGroup()) {
                            MattarSelectableMenuItem(
                                text = "Name",
                                selected = selectedOption == 0,
                                onClick = { selectedOption = 0 },
                                modifier = Modifier.testTag("menu_option_name"),
                            )
                            MattarSelectableMenuItem(
                                text = "Size",
                                selected = selectedOption == 1,
                                onClick = { selectedOption = 1 },
                                modifier = Modifier.testTag("menu_option_size"),
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("menu_option_name")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .assertIsSelected()
        composeRule.onNodeWithTag("menu_option_size")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .assertIsNotSelected()
            .performClick()

        composeRule.waitForIdle()
        assertEquals(1, selectedOption)
        composeRule.onNodeWithTag("menu_option_size").assertIsSelected()
        composeRule.onNodeWithTag("menu_option_name").assertIsNotSelected()
    }

    @Test
    fun mattarSwitchMenuItem_exposesSingleSwitchSemanticsNode() {
        var checked by mutableStateOf(false)

        composeRule.setContent {
            MattarA11yTestHost {
                Box(modifier = Modifier.padding(16.dp)) {
                    MattarDropdownMenu(
                        expanded = true,
                        onDismissRequest = {},
                    ) {
                        MattarSwitchMenuItem(
                            text = "Auto-save edits",
                            checked = checked,
                            onCheckedChange = { checked = it },
                            leadingIcon = { Icon(MaterialSymbols.Check, contentDescription = null) },
                            modifier = Modifier.testTag("auto_save_menu_item"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Exactly one switch semantics node (no duplicate nested switch)
        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch),
        ).assertCountEquals(1)

        composeRule.onNodeWithTag("auto_save_menu_item")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOff()
            .performClick()

        composeRule.waitForIdle()
        assertTrue(checked)
        composeRule.onNodeWithTag("auto_save_menu_item").assertIsOn()
    }

    @Test
    fun connectedButtonGroup_exposesSelectableGroupWithoutDuplicateSelectedSemantics() {
        var selectedIndex by mutableIntStateOf(0)

        composeRule.setContent {
            MattarA11yTestHost {
                ConnectedButtonGroup(
                    options = listOf("Portrait", "Landscape"),
                    selectedIndex = selectedIndex,
                    onSelect = { selectedIndex = it },
                    itemTestTag = { index, _ -> "orientation_$index" },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
        ).assertExists()

        // ToggleButton should expose ToggleableState without duplicating Selected semantics
        composeRule.onNodeWithTag("orientation_0")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))

        composeRule.onNodeWithTag("orientation_1")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .performClick()

        composeRule.waitForIdle()
        assertEquals(1, selectedIndex)
        composeRule.onNodeWithTag("orientation_1")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test
    fun documentSortViewBar_sortMenuItemsExposeSelectedStateInGroups() {
        var sortField by mutableStateOf(DocumentSortField.NAME)
        var sortAscending by mutableStateOf(true)

        composeRule.setContent {
            MattarA11yTestHost {
                DocumentSortViewBar(
                    sortField = sortField,
                    sortAscending = sortAscending,
                    isGridView = false,
                    onSortOrderChange = { field, asc ->
                        sortField = field
                        sortAscending = asc
                    },
                    onToggleGridView = {},
                    listButtonTestTag = "sort_list_btn",
                    gridButtonTestTag = "sort_grid_btn",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Name").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Size")
            .assertIsDisplayed()
            .assertIsNotSelected()
            .performClick()

        composeRule.waitForIdle()
        assertEquals(DocumentSortField.SIZE, sortField)
    }

    @Test
    fun moveToFolderSheet_exposesRadioSemantics48dpTargetsAndPreservesTestTags() {
        var movedToFolder: String? = "unset"
        val doc = PdfDocument(
            id = "doc-folder-1",
            name = "Contract.pdf",
            filePath = "/tmp/Contract.pdf",
            sizeBytes = 1024L,
            pageCount = 2,
            addedAt = 1L,
            modifiedAt = 1L,
            folderName = "Work",
        )

        composeRule.setContent {
            MattarA11yTestHost {
                MoveToFolderSheet(
                    targetDocuments = listOf(doc),
                    allDocuments = listOf(doc),
                    customFolders = listOf("Work", "Taxes"),
                    onSelectFolder = { movedToFolder = it },
                    onCreateFolder = { true },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("move_to_folder_sheet").assertIsDisplayed()
        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
        ).assertExists()

        composeRule.onNodeWithTag("move_folder_option_work")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()

        composeRule.onNodeWithTag("move_folder_option_unfiled")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()

        composeRule.waitForIdle()
        assertEquals(null, movedToFolder)
    }

    @Test
    fun mattarSwitchRow_disabledStateExposesDisabledSemanticsAndBlocksToggle() {
        var toggled = false

        composeRule.setContent {
            MattarA11yTestHost {
                MattarSwitchRow(
                    title = "Preserve links",
                    subtitle = "Unavailable for image-only PDFs",
                    checked = false,
                    onCheckedChange = { toggled = true },
                    enabled = false,
                    leadingIcon = { Icon(MaterialSymbols.Folder, contentDescription = null) },
                    modifier = Modifier.testTag("disabled_switch_row"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("disabled_switch_row")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .performClick()

        composeRule.waitForIdle()
        assertFalse(toggled)
    }

    @Test
    fun mattarSelectionBadge_isPurelyVisualWithoutOwnToggleSemantics() {
        composeRule.setContent {
            MattarA11yTestHost {
                Column(modifier = Modifier.padding(16.dp)) {
                    MattarSelectionBadge(
                        selected = true,
                        modifier = Modifier.testTag("badge_selected"),
                    )
                    MattarSelectionBadge(
                        selected = false,
                        modifier = Modifier.testTag("badge_unselected"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("badge_selected")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))

        composeRule.onNodeWithTag("badge_unselected")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))
    }

    @Test
    fun templateCreationSetupSheet_validatesPageCountRangeInline() {
        var confirmed: TemplateCreationOptions? = null

        composeRule.setContent {
            MattarA11yTestHost {
                TemplateCreationSetupSheet(
                    template = PageTemplate.BLANK,
                    defaultPageSize = "A4",
                    onConfirm = { confirmed = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val pageInput = composeRule.onNodeWithTag("template_pages_input")
        val confirmButton = composeRule.onNodeWithTag("template_create_confirm")

        // Blank input disables confirm and shows inline error
        pageInput.performTextClearance()
        composeRule.waitForIdle()
        confirmButton.assertIsNotEnabled()
        composeRule.onNodeWithTag("template_pages_error").assertIsDisplayed()

        // Zero disables confirm and shows inline error
        pageInput.performTextInput("0")
        composeRule.waitForIdle()
        confirmButton.assertIsNotEnabled()
        composeRule.onNodeWithTag("template_pages_error").assertIsDisplayed()

        // Above 100 disables confirm and shows inline error
        pageInput.performTextClearance()
        pageInput.performTextInput("101")
        composeRule.waitForIdle()
        confirmButton.assertIsNotEnabled()
        composeRule.onNodeWithTag("template_pages_error").assertIsDisplayed()

        // Valid 1..100 clears error, enables confirm, and submits exact value
        pageInput.performTextClearance()
        pageInput.performTextInput("5")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("template_pages_error").assertDoesNotExist()
        confirmButton.assertIsEnabled().performClick()

        composeRule.waitForIdle()
        assertNotNull(confirmed)
        assertEquals(5, confirmed!!.pageCount)
    }

    @Test
    fun mattarSheetActionRow_enforces52dpHeightsAndDispatchesBothActions() {
        var secondaryClicked = false
        var primaryClicked = false

        composeRule.setContent {
            MattarA11yTestHost {
                MattarSheetActionRow(
                    secondaryLabel = "Cancel",
                    onSecondaryClick = { secondaryClicked = true },
                    primaryLabel = "Save",
                    onPrimaryClick = { primaryClicked = true },
                    secondaryModifier = Modifier.testTag("sheet_action_secondary"),
                    primaryModifier = Modifier.testTag("sheet_action_primary"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sheet_action_secondary")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(52.dp)
            .performClick()

        composeRule.onNodeWithTag("sheet_action_primary")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(52.dp)
            .performClick()

        assertTrue(secondaryClicked)
        assertTrue(primaryClicked)
    }

    @Test
    fun compressToolboxSheetSubmittingFooter_swapsCtaForProgressSection() {
        val sampleDoc = PdfDocument(
            id = "doc-compress-1",
            name = "Summary.pdf",
            filePath = "/tmp/Summary.pdf",
            sizeBytes = 1_200_000L,
            pageCount = 4,
            addedAt = 1L,
            modifiedAt = 1L,
        )
        var isSubmitting by mutableStateOf(false)

        composeRule.setContent {
            MattarA11yTestHost {
                CompressToolboxSheetContent(
                    doc = sampleDoc,
                    onDismiss = {},
                    onCompress = { _, _ -> },
                    isSubmitting = isSubmitting,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Compress PDF").assertIsDisplayed()
        composeRule.onNodeWithTag("toolbox_sheet_progress_section").assertDoesNotExist()

        isSubmitting = true
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("toolbox_sheet_progress_section").assertIsDisplayed()
        composeRule.onNodeWithText("Compress PDF").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Close Compress").assertIsNotEnabled()
    }
}
