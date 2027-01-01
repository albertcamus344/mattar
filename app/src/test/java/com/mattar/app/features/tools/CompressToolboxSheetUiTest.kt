package com.mattar.app.features.tools

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.formatBytes
import com.mattar.app.pipelines.CompressionConfig
import com.mattar.app.pipelines.CompressionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class CompressToolboxSheetUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleDoc = PdfDocument(
        id = "doc-1",
        name = "Quarterly_Report_2026.pdf",
        filePath = "/tmp/Quarterly_Report_2026.pdf",
        sizeBytes = 4_800_000L,
        pageCount = 12,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )

    private val switchMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)

    @Test
    fun defaultsToSafeCopyShowsVerifiedSizeAndDpiPresetsWithoutEstimateBanner() {
        var capturedConfig: CompressionConfig? = null
        var capturedSaveAsCopy: Boolean? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                CompressToolboxSheetContent(
                    doc = sampleDoc,
                    onDismiss = {},
                    onCompress = { config, saveAsCopy ->
                        capturedConfig = config
                        capturedSaveAsCopy = saveAsCopy
                    },
                )
            }
        }

        composeRule.onNodeWithText("Compress").assertIsDisplayed()
        composeRule.onNodeWithText("Quarterly_Report_2026.pdf · ${formatBytes(sampleDoc.sizeBytes)}").assertDoesNotExist()
        composeRule.onNodeWithText("Estimated", substring = true).assertDoesNotExist()

        // Advanced DPI selector is collapsed by default
        composeRule.onNodeWithText("Advanced").assertIsDisplayed()
        composeRule.onNodeWithText("Image quality").assertDoesNotExist()

        composeRule.onNodeWithText("Save as new copy").assertIsDisplayed()
        composeRule.onNodeWithText("Keeps original file intact").assertDoesNotExist()
        composeRule.onNode(switchMatcher).assertIsOn()

        // Selecting Maximum preset sets both STRONG level and 96 DPI (DPI_WEB)
        composeRule.onNodeWithText("Maximum").performClick()
        composeRule.onNodeWithText("Compress PDF").performClick()

        assertNotNull(capturedConfig)
        assertEquals(CompressionConfig.DPI_WEB, capturedConfig?.targetDpi)
        assertEquals(CompressionLevel.STRONG, capturedConfig?.level)
        assertEquals(true, capturedSaveAsCopy)
    }

    @Test
    fun expandingAdvancedRevealsDpiSelectorAndAllowsOverridingPresetDpi() {
        var capturedConfig: CompressionConfig? = null
        var capturedSaveAsCopy: Boolean? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                CompressToolboxSheetContent(
                    doc = sampleDoc,
                    onDismiss = {},
                    onCompress = { config, saveAsCopy ->
                        capturedConfig = config
                        capturedSaveAsCopy = saveAsCopy
                    },
                )
            }
        }

        // Turn off Save as new copy -> inline overwrite warning appears and CTA updates
        composeRule.onNode(switchMatcher).performClick()
        composeRule.onNode(switchMatcher).assertIsOff()
        composeRule.onNodeWithText("Replaces the original PDF in place. This can't be undone.").assertIsDisplayed()

        // Expand Advanced to reveal Image quality DPI selector
        composeRule.onNodeWithText("Advanced").performClick()
        composeRule.onNodeWithText("Image quality").assertIsDisplayed()
        composeRule.onNodeWithText("High").assertIsDisplayed()
        composeRule.onNodeWithText("Standard").assertIsDisplayed()
        composeRule.onNodeWithText("Compact").assertIsDisplayed()

        composeRule.onNodeWithText("High").performClick()
        composeRule.onNodeWithText("Compress and overwrite").performClick()

        // Submits directly without a secondary modal dialog
        composeRule.onNodeWithText("Overwrite original PDF?").assertDoesNotExist()
        assertNotNull(capturedConfig)
        assertEquals(CompressionConfig.DPI_PRINT, capturedConfig?.targetDpi)
        assertFalse(capturedSaveAsCopy ?: true)
    }

    @Test
    fun convertSheetRendersCompactTwoColumnRadioGrid() {
        var capturedFormat: String? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                ConvertToolboxSheetContent(
                    doc = sampleDoc,
                    onDismiss = {},
                    onConvert = { formatKey, _, _ -> capturedFormat = formatKey },
                )
            }
        }

        val radioNodes = composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
        )
        assertEquals(6, radioNodes.fetchSemanticsNodes().size)

        val wordBounds = composeRule.onNodeWithText("Word document").fetchSemanticsNode().boundsInRoot
        val sheetBounds = composeRule.onNodeWithText("Spreadsheet").fetchSemanticsNode().boundsInRoot
        // Word document and Spreadsheet sit side-by-side on the first row of the 2-column grid
        assertEquals(wordBounds.top, sheetBounds.top, 4f)
        assert(sheetBounds.left > wordBounds.left)

        composeRule.onNodeWithText("Plain text").performClick()
        composeRule.onNode(
            androidx.compose.ui.test.hasText("Convert") and androidx.compose.ui.test.hasClickAction(),
        ).performClick()
        assertEquals("txt", capturedFormat)
    }
}
