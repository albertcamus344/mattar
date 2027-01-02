package com.mattar.app.features.tools

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfDocument
import com.mattar.app.pipelines.OcrDocumentResult
import com.mattar.app.pipelines.OcrPageResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class OcrToolboxSheetPerformanceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleDoc = PdfDocument(
        id = "doc_ocr_perf",
        name = "Large_Scanned_Report.pdf",
        filePath = "/tmp/large_scanned_report.pdf",
        pageCount = 300,
        sizeBytes = 25_000_000L,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )

    private fun referenceFormatOcrText(
        res: OcrDocumentResult,
        selectedPageTab: Int,
        filterQuery: String,
    ): String {
        val basePages = if (selectedPageTab == -1) res.pages else res.pages.filter { it.pageIndex == selectedPageTab }
        val raw = basePages.joinToString("\n\n") { pg ->
            "--- Page ${pg.pageIndex + 1} (${pg.wordCount} words) ---\n${pg.text}"
        }
        return if (filterQuery.isBlank()) {
            raw
        } else {
            raw.lines().filter { it.contains(filterQuery, ignoreCase = true) }.joinToString("\n")
        }
    }

    private fun createSyntheticLargeOcrResult(pageCount: Int = 300, linesPerPage: Int = 35): OcrDocumentResult {
        val pages = (0 until pageCount).map { pageIdx ->
            val text = buildString {
                for (lineIdx in 0 until linesPerPage) {
                    if (lineIdx > 0) append('\n')
                    if (pageIdx == pageCount - 1 && lineIdx == linesPerPage - 1) {
                        append("TARGET_TOKEN_LAST_PAGE unique invoice total 999")
                    } else {
                        append("Page ${pageIdx + 1} line ${lineIdx + 1} recognized sample text")
                    }
                }
            }
            OcrPageResult(
                pageIndex = pageIdx,
                text = text,
                lines = emptyList(),
                wordCount = linesPerPage * 6,
                charCount = text.length,
                wasRasterScanned = true,
            )
        }
        return OcrDocumentResult(
            pages = pages,
            totalWords = pages.sumOf { it.wordCount },
            totalChars = pages.sumOf { it.charCount },
            scannedPagesCount = pageCount,
        )
    }

    @Test
    fun buildFilteredOcrLines_matchesReferenceOutputAcrossAllTabsAndQueries() {
        val result = OcrDocumentResult(
            pages = listOf(
                OcrPageResult(
                    pageIndex = 0,
                    text = "Alpha invoice line\nSecond beta line",
                    lines = emptyList(),
                    wordCount = 6,
                    charCount = 35,
                    wasRasterScanned = true,
                ),
                OcrPageResult(
                    pageIndex = 1,
                    text = "Gamma summary\nALPHA case insensitive match",
                    lines = emptyList(),
                    wordCount = 6,
                    charCount = 42,
                    wasRasterScanned = false,
                ),
            ),
            totalWords = 12,
            totalChars = 77,
            scannedPagesCount = 1,
        )

        val cases = listOf(
            -1 to "",
            -1 to "   ",
            -1 to "alpha",
            -1 to "Page 2",
            -1 to "nonexistent_term_xyz",
            0 to "",
            1 to "",
            1 to "ALPHA",
            1 to "beta",
        )

        for ((tab, query) in cases) {
            val expected = referenceFormatOcrText(result, tab, query)
            val lines = buildFilteredOcrLines(result, tab, query)
            val actual = joinOcrPreviewLines(lines)
            assertEquals("Mismatch for tab=$tab query='$query'", expected, actual)
        }

        // Empty-match produces empty list so UI shows empty-state copy.
        assertTrue(buildFilteredOcrLines(result, -1, "nonexistent_term_xyz").isEmpty())
    }

    @Test
    fun ocrToolboxSheet_300Pages_usesLazyChipsDebouncedFilteringAndExactClipboardCopy() {
        val largeResult = createSyntheticLargeOcrResult(pageCount = 300, linesPerPage = 35)
        var lastNotification by mutableStateOf<String?>(null)

        composeRule.setContent {
            MattarTheme {
                OcrToolboxSheetContent(
                    doc = sampleDoc,
                    scanning = false,
                    progressPage = 300,
                    totalPages = 300,
                    ocrResult = largeResult,
                    onRetry = {},
                    onDismiss = {},
                    onNotify = { lastNotification = it },
                )
            }
        }

        composeRule.waitForIdle()

        // LazyRow composes initial visible chips but does NOT eagerly compose page 300 chip.
        composeRule.onNodeWithTag("ocr_page_chips_row").assertIsDisplayed()
        composeRule.onNodeWithTag("ocr_preview_lines_list").assertIsDisplayed()
        composeRule.onNodeWithText("All pages").assertIsDisplayed()
        composeRule.onNodeWithText("1").assertIsDisplayed()
        composeRule.onNodeWithText("300").assertDoesNotExist()

        // Type a filter query that matches only the final line of page 300.
        composeRule.onNodeWithText("Filter recognized text…").performTextInput("TARGET_TOKEN_LAST_PAGE")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                composeRule.onNodeWithText("TARGET_TOKEN_LAST_PAGE unique invoice total 999").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("TARGET_TOKEN_LAST_PAGE unique invoice total 999").assertIsDisplayed()

        // Copy text must assemble the exact filtered string off the main thread and notify character count.
        composeRule.onNodeWithContentDescription("Copy text").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { lastNotification != null }

        val expectedCopied = "TARGET_TOKEN_LAST_PAGE unique invoice total 999"
        assertEquals("Copied ${expectedCopied.length} characters to clipboard", lastNotification)

        val clipboard = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        assertEquals(expectedCopied, clipText)
    }
}
