package com.mattar.app

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.mattar.app.designsystem.components.DocumentPickerDialog
import com.mattar.app.designsystem.components.SectionHeader
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.library.FilesScreen
import com.mattar.app.features.tools.DigitalSignSheetContent
import com.mattar.app.features.tools.DigitalSignToolboxSheet
import com.mattar.app.model.PdfDocument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class BrowsingChromeAndSignSheetUiTest {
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
    fun documentPickerDialog_gridMultiSelectShowsCheckboxesAndCustomFolderTabs() {
        val docA = sampleDoc(id = "doc-a", name = "Alpha.pdf", folderName = "Downloads")
        val docB = sampleDoc(id = "doc-b", name = "Beta.pdf")

        composeRule.setContent {
            MattarTheme {
                DocumentPickerDialog(
                    documents = listOf(docA, docB),
                    title = "Select files to merge",
                    multiSelect = true,
                    onDismiss = {},
                    onConfirm = {},
                )
            }
        }

        // Source-folder tab is derived from document metadata.
        composeRule.onNodeWithText("Downloads").assertIsDisplayed()

        // Switch picker to grid view
        composeRule.onNodeWithContentDescription("Grid view").performClick()

        // Both unselected grid cards expose checkbox controls in multi-select mode
        composeRule.onNodeWithContentDescription("Select Alpha.pdf")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()
        composeRule.onNodeWithContentDescription("Select Beta.pdf")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()

        // Selecting Alpha.pdf flips its checkbox on while Beta.pdf remains visible & unchecked
        composeRule.onNodeWithContentDescription("Select Alpha.pdf").performClick()
        composeRule.onNodeWithContentDescription("Deselect Alpha.pdf")
            .assertIsDisplayed()
            .assertIsOn()
        composeRule.onNodeWithContentDescription("Select Beta.pdf")
            .assertIsDisplayed()
            .assertIsOff()
        composeRule.onNodeWithTag("picker_confirm_selection_button").assertIsDisplayed()
    }

    @Test
    fun filesScreen_showsSourceFolderTabsFromDocumentsOnly() {
        val doc = sampleDoc(id = "doc-1", name = "Notes.pdf", folderName = "Documents")

        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = listOf(doc),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }

        composeRule.onNodeWithText("Documents").assertIsDisplayed()
        composeRule.onNodeWithText("Notes").assertIsDisplayed()
    }

    @Test
    fun filesScreen_selectionUsesSharedContextualTopBarAndCheckboxRow() {
        val doc = sampleDoc(id = "doc-sel-1", name = "OldReport.pdf")

        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = listOf(doc),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }

        composeRule.onNodeWithText("Trash").assertDoesNotExist()
        composeRule.onNodeWithText("OldReport").assertIsDisplayed()
        composeRule.onNodeWithText("OldReport").performTouchInput { longClick() }

        composeRule.onNodeWithText("1 selected").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Deselect OldReport.pdf")
            .assertIsDisplayed()
            .assertIsOn()
    }

    @Test
    fun digitalSignSheet_exposesPaneTitleAndSingleCheckboxToggleRow() {
        val doc = sampleDoc(id = "doc-1", name = "Contract.pdf")

        composeRule.setContent {
            MattarTheme {
                DigitalSignToolboxSheet(
                    doc = doc,
                    onDismiss = {},
                    onOpenInteractiveSign = {},
                )
            }
        }

        composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Sign"))
            .assertExists()

        // Visual stamp row is a single toggleable Checkbox node that flips state on click
        composeRule.onAllNodesWithText("Embed visible signature stamp on page 1")
            .assertCountEquals(1)
        val stampRow = composeRule.onNodeWithText("Embed visible signature stamp on page 1")
        stampRow
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOn()
        stampRow.performClick()
        stampRow.assertIsOff()
    }

    @Test
    fun digitalSignSheetContent_placesLabelsInsideOutlinedTextFields() {
        composeRule.setContent {
            MattarTheme {
                DigitalSignSheetContent(
                    docName = "Contract.pdf",
                    onDismiss = {},
                    onOpenInteractiveSign = {},
                )
            }
        }

        composeRule.onNodeWithText("Certificate password").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Reason for signing").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Location (optional)").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun groupedSectionHeader_exposesHeadingAndOptionalLiveRegionSemantics() {
        composeRule.setContent {
            MattarTheme {
                SectionHeader(
                    title = "Documents (2)",
                    grouped = true,
                    liveRegion = LiveRegionMode.Polite,
                )
            }
        }

        composeRule.onNodeWithText("Documents (2)")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }
}
