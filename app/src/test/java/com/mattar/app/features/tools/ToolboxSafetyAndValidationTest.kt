package com.mattar.app.features.tools

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfDocument
import com.mattar.app.pdf.PagePreviewResult
import com.mattar.app.pdf.PatternMatchDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ToolboxSafetyAndValidationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleDoc = PdfDocument(
        id = "doc-safety-1",
        name = "Contract.pdf",
        filePath = "/tmp/Contract.pdf",
        sizeBytes = 512_000L,
        pageCount = 4,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )

    @Test
    fun parsePageRangesValidated_rejectsInvalidAndAcceptsValidRanges() {
        val blank = parsePageRangesValidated("   ", maxPages = 5)
        assertTrue(blank.ranges.isEmpty())
        assertNotNull(blank.errorMessage)

        val badToken = parsePageRangesValidated("1, abc", maxPages = 5)
        assertTrue(badToken.ranges.isEmpty())
        assertNotNull(badToken.errorMessage)

        val reversed = parsePageRangesValidated("4-2", maxPages = 5)
        assertTrue(reversed.ranges.isEmpty())
        assertNotNull(reversed.errorMessage)

        val outOfBounds = parsePageRangesValidated("1-7", maxPages = 5)
        assertTrue(outOfBounds.ranges.isEmpty())
        assertNotNull(outOfBounds.errorMessage)

        val valid = parsePageRangesValidated("1-2, 4", maxPages = 5)
        assertNull(valid.errorMessage)
        assertEquals(listOf(0..1, 3..3), valid.ranges)
    }

    @Test
    fun cropToolScreen_previewErrorShowsRetryAndRetriesLoad() {
        var retryCalls = 0
        composeRule.setContent {
            MattarTheme {
                CropToolFullScreenContent(
                    doc = sampleDoc,
                    preview = null,
                    previewState = CropPreviewState.Error,
                    onRetryPreview = { retryCalls++ },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, retryCalls)
    }

    @Test
    fun cropToolScreen_discardConfirmationProtectsNonFullCrop() {
        var dismissed = false
        val bmp = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        composeRule.setContent {
            MattarTheme {
                CropToolFullScreenContent(
                    doc = sampleDoc.copy(pageCount = 1),
                    preview = PagePreviewResult(bmp, 612f, 792f),
                    initialCropRect = CropRectState(0.1f, 0.1f, 0.9f, 0.9f),
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Discard crop changes?").assertIsDisplayed()
        assertFalse(dismissed)

        composeRule.onNodeWithText("Keep editing").performClick()
        composeRule.waitForIdle()
        assertFalse(dismissed)

        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Discard").performClick()
        composeRule.waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    fun redactSheet_showsMatchPreviewSnippetsWithOneBasedPageBadge() {
        composeRule.setContent {
            MattarTheme {
                RedactToolboxSheetContent(
                    docName = sampleDoc.name,
                    matchCount = 1,
                    redactEmails = true,
                    onRedactEmailsChange = {},
                    redactPhones = false,
                    onRedactPhonesChange = {},
                    redactSsn = false,
                    onRedactSsnChange = {},
                    redactCards = false,
                    onRedactCardsChange = {},
                    customKeyword = "",
                    onCustomKeywordChange = {},
                    onDismiss = {},
                    onConfirmScrub = {},
                    onOpenInteractiveRedact = {},
                    matchDetails = listOf(
                        PatternMatchDetail(
                            pageIndex = 1,
                            matchedText = "alice@example.com",
                            boundsPt = RectF(10f, 10f, 120f, 24f),
                        ),
                    ),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("redact_match_preview_list").assertIsDisplayed()
        composeRule.onNodeWithText("2").assertIsDisplayed()
        composeRule.onNodeWithText("alice@example.com").assertIsDisplayed()
        composeRule.onNodeWithText("Save as new copy").assertIsDisplayed()
        composeRule.onNodeWithText("Permanently redact 1 match").assertIsEnabled()
    }
}
