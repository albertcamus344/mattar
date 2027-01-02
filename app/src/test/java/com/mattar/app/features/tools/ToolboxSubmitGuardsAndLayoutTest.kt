package com.mattar.app.features.tools

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfDocument
import com.mattar.app.pdf.BatesPosition
import com.mattar.app.pipelines.OcrDocumentResult
import com.mattar.app.pipelines.OcrPageResult
import com.mattar.app.testing.MattarA11yTestHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ToolboxSubmitGuardsAndLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleDoc = PdfDocument(
        id = "doc-1",
        name = "Contract_2026.pdf",
        filePath = "/tmp/Contract_2026.pdf",
        sizeBytes = 2_400_000L,
        pageCount = 6,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )

    @Test
    fun splitExtractSheet_disablesAllInteractiveControlsWhileSubmitting() {
        composeRule.setContent {
            MattarTheme {
                SplitExtractToolboxSheet(
                    doc = sampleDoc,
                    onDismiss = {},
                    onSplitRanges = { _, _ -> },
                    isSubmitting = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Ranges").assertIsNotEnabled()
        composeRule.onNodeWithText("Every N").assertIsNotEnabled()
        composeRule.onNodeWithText("Pick pages").assertIsNotEnabled()
        composeRule.onNodeWithText("Page ranges (1-6)").assertIsNotEnabled()
        composeRule.onNodeWithText("Merge all ranges into a single extracted PDF").assertIsNotEnabled()
        composeRule.onNodeWithText("Splitting PDF…").assertIsDisplayed()
        composeRule.onNodeWithTag("toolbox_sheet_progress_bar").assertIsDisplayed()
    }

    @Test
    fun splitExtractSheet_pickPagesChipsAndTilesDisabledWhileSubmitting() {
        composeRule.setContent {
            MattarTheme {
                SplitExtractToolboxSheet(
                    doc = sampleDoc,
                    onDismiss = {},
                    onSplitRanges = { _, _ -> },
                    isSubmitting = true,
                    startWithPagePicker = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("All").assertIsNotEnabled()
        composeRule.onNodeWithText("Odd").assertIsNotEnabled()
        composeRule.onNodeWithText("Even").assertIsNotEnabled()
        composeRule.onNodeWithText("Clear").assertIsNotEnabled()
        composeRule.onNodeWithText("1").assertIsNotEnabled()
        composeRule.onNodeWithText("Combine selected pages into 1 PDF").assertIsNotEnabled()
    }

    @Test
    fun compressSheet_disablesAllInteractiveControlsWhileSubmitting() {
        composeRule.setContent {
            MattarTheme {
                CompressToolboxSheetContent(
                    doc = sampleDoc,
                    onDismiss = {},
                    onCompress = { _, _ -> },
                    isSubmitting = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Light").assertIsNotEnabled()
        composeRule.onNodeWithText("Balanced").assertIsNotEnabled()
        composeRule.onNodeWithText("Maximum").assertIsNotEnabled()
        composeRule.onNodeWithText("Advanced").assertIsNotEnabled()
        composeRule.onNodeWithText("Remove hidden document details").assertIsNotEnabled()
    }

    @Test
    fun ocrSheet_disablesFilterInputAndPageChipsWhileSubmitting() {
        val result = OcrDocumentResult(
            pages = listOf(
                OcrPageResult(
                    pageIndex = 0,
                    text = "Hello recognized world",
                    lines = emptyList(),
                    wordCount = 3,
                    charCount = 22,
                    wasRasterScanned = true,
                ),
            ),
            totalWords = 3,
            totalChars = 22,
            scannedPagesCount = 1,
        )

        composeRule.setContent {
            MattarTheme {
                OcrToolboxSheetContent(
                    doc = sampleDoc,
                    scanning = false,
                    progressPage = 1,
                    totalPages = 1,
                    ocrResult = result,
                    onRetry = {},
                    onDismiss = {},
                    onEmbedSearchablePdf = {},
                    onExportDocx = {},
                    onExportTxt = {},
                    onNotify = {},
                    isSubmitting = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Filter recognized text…").assertIsNotEnabled()
        composeRule.onNodeWithText("All pages").assertIsNotEnabled()
        composeRule.onNodeWithText("1").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Copy text").assertIsNotEnabled()
    }

    @Test
    fun redactSheet_disablesKeywordInputClearButtonAndPatternRowsWhileSubmitting() {
        composeRule.setContent {
            MattarTheme {
                RedactToolboxSheetContent(
                    docName = sampleDoc.name,
                    matchCount = 2,
                    redactEmails = true,
                    onRedactEmailsChange = {},
                    redactPhones = false,
                    onRedactPhonesChange = {},
                    redactSsn = false,
                    onRedactSsnChange = {},
                    redactCards = false,
                    onRedactCardsChange = {},
                    customKeyword = "Confidential",
                    onCustomKeywordChange = {},
                    onDismiss = {},
                    onConfirmScrub = {},
                    onOpenInteractiveRedact = {},
                    isSubmitting = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Custom word or phrase to redact").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Clear keyword").assertIsNotEnabled()
        composeRule.onNodeWithText("Email addresses").assertIsNotEnabled()
        composeRule.onNodeWithText("Phone numbers").assertIsNotEnabled()
        composeRule.onNodeWithText("Tax IDs").assertIsNotEnabled()
        composeRule.onNodeWithText("Credit card and account numbers").assertIsNotEnabled()
    }

    @Test
    fun watermarkBatesSheet_disablesControlsWhileSubmitting() {
        composeRule.setContent {
            MattarTheme {
                WatermarkBatesToolboxSheetContent(
                    docName = sampleDoc.name,
                    preview = null,
                    onDismiss = {},
                    isSubmitting = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Text watermark").assertIsNotEnabled()
        composeRule.onNodeWithText("Page numbering").assertIsNotEnabled()
        composeRule.onNodeWithText("DRAFT").assertIsNotEnabled()
        composeRule.onNodeWithText("Watermark text").assertIsNotEnabled()
        composeRule.onNodeWithText("Diagonal 45° stamp").assertIsNotEnabled()
    }

    @Test
    fun watermarkBatesSheet_batesPositionsRenderUnclippedWithoutNestedScrollAt2xFontScale() {
        composeRule.setContent {
            MattarA11yTestHost(fontScale = 2.0f) {
                WatermarkBatesToolboxSheetContent(
                    docName = sampleDoc.name,
                    preview = null,
                    onDismiss = {},
                    isSubmitting = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Page numbering").performClick()
        composeRule.waitForIdle()

        // The 2x3 position picker must not be a nested vertical scrollable container.
        composeRule.onNodeWithTag("bates_position_picker")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.VerticalScrollAxisRange))

        BatesPosition.entries.forEach { pos ->
            composeRule.onNodeWithText(pos.label)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun digitalSignSheet_disablesControlsWhileSubmitting() {
        composeRule.setContent {
            MattarTheme {
                DigitalSignSheetContent(
                    docName = sampleDoc.name,
                    onDismiss = {},
                    onCertifyDocument = {},
                    isSubmitting = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Open interactive Fill and Sign").assertDoesNotExist()
        composeRule.onNodeWithText("Import certificate").assertIsNotEnabled()
        composeRule.onNodeWithText("On-device signature").assertIsNotEnabled()
        composeRule.onNodeWithText("Choose").assertIsNotEnabled()
        composeRule.onNodeWithText("Certificate password").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Show password").assertIsNotEnabled()
        composeRule.onNodeWithText("Reason for signing").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("Location (optional)").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("Embed visible signature stamp on page 1").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun saveDestinationSection_showsInlineOverwriteWarningWhenCopyDisabled() {
        var saveAsCopy by mutableStateOf(true)
        composeRule.setContent {
            MattarTheme {
                SaveDestinationSection(
                    saveAsCopy = saveAsCopy,
                    onSaveAsCopyChange = { saveAsCopy = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("save_destination_overwrite_warning").assertDoesNotExist()
        composeRule.onNodeWithText("Save as new copy").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("save_destination_overwrite_warning").assertIsDisplayed()
        composeRule.onNodeWithText("Replaces the original PDF in place. This can't be undone.").assertIsDisplayed()
    }

    @Test
    fun compressSheet_showsNeutralInfoBannerWithoutErrorAndProgressCancelControls() {
        var cancelled = false
        composeRule.setContent {
            MattarTheme {
                CompressToolboxSheetContent(
                    doc = sampleDoc,
                    onDismiss = {},
                    onCompress = { _, _ -> },
                    isSubmitting = true,
                    progress = 0.42f,
                    infoMessage = "Already optimized: no smaller file produced",
                    onCancel = { cancelled = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Already optimized: no smaller file produced").assertIsDisplayed()
        composeRule.onNodeWithTag("toolbox_sheet_progress_section").assertIsDisplayed()
        composeRule.onNodeWithTag("toolbox_sheet_progress_bar").assertIsDisplayed()
        composeRule.onNodeWithText("42%").assertIsDisplayed()
        composeRule.onNodeWithTag("toolbox_sheet_cancel_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(true, cancelled)
    }

    @Test
    fun convertSheet_showsDeterminateProgressAndCancelWhileSubmitting() {
        var cancelled = false
        composeRule.setContent {
            MattarTheme {
                ConvertToolboxSheetContent(
                    doc = sampleDoc,
                    onDismiss = {},
                    isSubmitting = true,
                    progress = 0.65f,
                    onCancel = { cancelled = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("toolbox_sheet_progress_bar").assertIsDisplayed()
        composeRule.onNodeWithText("65%").assertIsDisplayed()
        composeRule.onNodeWithTag("toolbox_sheet_cancel_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(true, cancelled)
    }

    @Test
    fun mergeSheet_showsProgressAndCancelWhileSubmitting() {
        var cancelled = false
        val secondDoc = sampleDoc.copy(id = "doc-2", name = "Appendix.pdf")
        composeRule.setContent {
            MattarTheme {
                MergeOrderToolboxSheetContent(
                    initialDocs = listOf(sampleDoc, secondDoc),
                    onDismiss = {},
                    onConfirmMerge = { _, _ -> },
                    isSubmitting = true,
                    progress = 0.5f,
                    onCancel = { cancelled = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("toolbox_sheet_progress_section").assertIsDisplayed()
        composeRule.onNodeWithTag("toolbox_sheet_progress_bar").assertIsDisplayed()
        composeRule.onNodeWithText("50%").assertIsDisplayed()
        composeRule.onNodeWithTag("toolbox_sheet_cancel_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(true, cancelled)
    }

    @Test
    fun watermarkSheet_showsIndeterminateProgressAndCancelWhileSubmitting() {
        var cancelled = false
        composeRule.setContent {
            MattarTheme {
                WatermarkBatesToolboxSheetContent(
                    docName = sampleDoc.name,
                    preview = null,
                    onDismiss = {},
                    isSubmitting = true,
                    progress = null,
                    onCancel = { cancelled = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("toolbox_sheet_progress_section").assertIsDisplayed()
        composeRule.onNodeWithTag("toolbox_sheet_progress_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("toolbox_sheet_cancel_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(true, cancelled)
    }

    @Test
    fun mergeSheet_supportsCustomAccessibilityReorderActionsAndDisablesWhileSubmitting() {
        val doc1 = sampleDoc.copy(id = "doc-1", name = "First.pdf")
        val doc2 = sampleDoc.copy(id = "doc-2", name = "Second.pdf")
        val doc3 = sampleDoc.copy(id = "doc-3", name = "Third.pdf")
        var isSubmitting by mutableStateOf(false)
        var mergedIds by mutableStateOf<List<String>>(emptyList())

        composeRule.setContent {
            MattarTheme {
                MergeOrderToolboxSheetContent(
                    initialDocs = listOf(doc1, doc2, doc3),
                    onDismiss = {},
                    onConfirmMerge = { docs, _ -> mergedIds = docs.map { it.id } },
                    isSubmitting = isSubmitting,
                )
            }
        }
        composeRule.waitForIdle()

        fun rowMatcher(docId: String) =
            hasParent(hasTestTag("merge_queue_list")) and hasAnyDescendant(hasTestTag("merge_item_thumbnail_$docId"))

        val doc1Actions = composeRule.onNode(rowMatcher("doc-1"))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .map { it.label }
        assertFalse(doc1Actions.contains("Move up"))
        assertTrue(doc1Actions.contains("Move down"))

        val doc2Actions = composeRule.onNode(rowMatcher("doc-2"))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .map { it.label }
        assertTrue(doc2Actions.contains("Move up"))
        assertTrue(doc2Actions.contains("Move down"))

        val doc3Actions = composeRule.onNode(rowMatcher("doc-3"))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .map { it.label }
        assertTrue(doc3Actions.contains("Move up"))
        assertFalse(doc3Actions.contains("Move down"))

        val moveDownDoc1 = composeRule.onNode(rowMatcher("doc-1"))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .first { it.label == "Move down" }
        composeRule.runOnUiThread { moveDownDoc1.action() }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Combine 3 files", substring = true).performClick()
        composeRule.runOnIdle {
            assertEquals(listOf("doc-2", "doc-1", "doc-3"), mergedIds)
        }

        // Submitting removes custom reorder actions so assistive tech cannot mutate queue mid-flight
        isSubmitting = true
        composeRule.waitForIdle()
        assertFalse(SemanticsActions.CustomActions in composeRule.onNode(rowMatcher("doc-2")).fetchSemanticsNode().config)
        assertFalse(SemanticsActions.CustomActions in composeRule.onNode(rowMatcher("doc-1")).fetchSemanticsNode().config)
    }
}
