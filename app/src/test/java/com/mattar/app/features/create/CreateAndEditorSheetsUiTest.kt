package com.mattar.app.features.create

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.tools.SplitExtractToolboxSheet
import com.mattar.app.features.viewer.DocumentMetadataSheet
import com.mattar.app.features.viewer.SignaturePadSheet
import com.mattar.app.model.DocumentMetadata
import com.mattar.app.model.PageTemplate
import com.mattar.app.model.PdfDocument
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class CreateAndEditorSheetsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val first = PdfDocument("a", "Notes.pdf", "/tmp/a.pdf", 1024, 3, 1000, 2000)
    private val second = first.copy(id = "b", name = "Receipt.pdf", filePath = "/tmp/b.pdf")

    private fun showCreate(
        onCopy: (PdfDocument) -> Unit = {},
        onConvert: (PdfDocument) -> Unit = {},
        onMerge: (List<PdfDocument>) -> Unit = {},
        onExtract: (PdfDocument) -> Unit = {},
        onCreateTemplate: (PageTemplate) -> Unit = {},
    ) {
        composeRule.setContent {
            MattarTheme {
                CreateScreen(
                    documents = listOf(first, second),
                    onMakeCopy = onCopy,
                    onConvertDocument = onConvert,
                    onMergeDocuments = onMerge,
                    onExtractPages = onExtract,
                    onImportExternalUris = { _, _ -> },
                    onBlankPage = {},
                    onCreateTemplate = onCreateTemplate,
                    onImportFile = {},
                    onImages = {},
                    onOpenScanner = {},
                )
            }
        }
    }

    @Test
    fun createScreen_showsCompactQuickActionsAndTemplatesAndConvertsChosenPdf() {
        var converted: PdfDocument? = null
        var createdTemplate: PageTemplate? = null
        showCreate(
            onConvert = { converted = it },
            onCreateTemplate = { createdTemplate = it },
        )
        listOf("Scan", "Convert", "Images", "Merge", "Page templates", "Blank", "Lined", "Grid", "Cornell", "Dotted", "Checklist").forEach { label ->
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(label))
            composeRule.onNodeWithText(label).assertIsDisplayed()
        }
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Cornell"))
        composeRule.onNodeWithText("Cornell").performClick()
        composeRule.waitForIdle()
        // Tapping a template opens the template setup sheet before generating.
        composeRule.onNodeWithTag("template_create_confirm").performClick()
        composeRule.runOnIdle { assertEquals(PageTemplate.CORNELL, createdTemplate) }

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Convert"))
        composeRule.onNodeWithText("Convert").performClick()
        composeRule.onNodeWithText("Receipt").performClick()
        composeRule.runOnIdle { assertEquals(second, converted) }
    }

    @Test
    fun createScreen_mergeConfirmsMultiplePdfs() {
        var chosen = emptyList<PdfDocument>()
        showCreate(onMerge = { chosen = it })
        composeRule.onNodeWithText("Merge").performClick()
        composeRule.onNodeWithText("Notes").performClick()
        composeRule.onNodeWithText("Receipt").performClick()
        composeRule.onNodeWithContentDescription("Confirm selection").performClick()
        composeRule.runOnIdle { assertEquals(listOf(first, second), chosen) }
    }

    @Test
    fun extractPages_opensPagePickerAndCombinesSelectedPages() {
        var result: Pair<List<IntRange>, Boolean>? = null
        composeRule.setContent {
            MattarTheme {
                SplitExtractToolboxSheet(
                    doc = first,
                    startWithPagePicker = true,
                    onDismiss = {},
                    onSplitRanges = { ranges, single -> result = ranges to single },
                )
            }
        }
        composeRule.onNodeWithText("Select pages to extract").assertIsNotEnabled()
        composeRule.onNodeWithText("1").performClick()
        composeRule.onNodeWithText("3").performClick()
        composeRule.onNodeWithText("Extract into 1 new PDF").performClick()
        composeRule.runOnIdle { assertEquals(listOf(0..0, 2..2) to true, result) }
    }

    @Test
    fun documentMetadataSheet_displaysReadOnlyFileSummary() {
        composeRule.setContent {
            MattarTheme {
                DocumentMetadataSheet(
                    metadata = DocumentMetadata(
                        title = "Quarterly Report",
                        author = "Alex",
                        subject = "Finance",
                        keywords = "Q4",
                    ),
                    sizeBytes = 2048L,
                    pageCount = 7,
                    isEncrypted = true,
                    onSave = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("7 pages", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Password protected", substring = true).assertIsDisplayed()
    }

    @Test
    fun signaturePadSheet_undoStrokeDisabledWhenEmpty() {
        composeRule.setContent {
            MattarTheme {
                SignaturePadSheet(
                    isInitials = false,
                    onConfirm = { _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Undo last stroke").assertIsDisplayed().assertIsNotEnabled()
    }
}
