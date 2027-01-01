package com.mattar.app

import android.graphics.RectF
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.EditorTopBar
import com.mattar.app.features.viewer.ExternalLinkConfirmDialog
import com.mattar.app.features.viewer.ReadSelectionTeardropHandle
import com.mattar.app.features.viewer.ReadTextSelectionActionBar
import com.mattar.app.features.viewer.SelectiveMarkupSpan
import com.mattar.app.features.viewer.SelectiveTextSelectionResult
import com.mattar.app.features.viewer.normalizeExternalLinkUri
import com.mattar.app.features.viewer.viewport.FastScrollScrubber
import com.mattar.app.features.viewer.viewport.PageGeometry
import com.mattar.app.features.viewer.viewport.PageOverlayHostScopeImpl
import com.mattar.app.features.viewer.viewport.computeAnchoredVerticalScrollTarget
import com.mattar.app.features.viewer.viewport.detectSingleFingerDragGestures
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfLinkTarget
import com.mattar.app.model.findPdfLinkAt
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfFilePrintDocumentAdapter
import com.mattar.app.pdf.streamPdfFileToOutput
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewerGesturesLinksAndPrintTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ---------------------------------------------------------------------------------------------
    // Two-Finger Scroll & Zoom While Annotating
    // ---------------------------------------------------------------------------------------------

    @Test
    fun singleFingerDragCancelsCleanlyOnSecondFingerWithoutCommitting() {
        var starts = 0
        var ends = 0
        var cancels = 0

        composeRule.setContent {
            MattarTheme {
                Box(
                    modifier = Modifier
                        .size(240.dp)
                        .testTag("single_finger_canvas")
                        .pointerInput(Unit) {
                            detectSingleFingerDragGestures(
                                onDragStart = { starts++ },
                                onDragEnd = { ends++ },
                                onDragCancel = { cancels++ },
                                onDrag = { change, _ -> change.consume() },
                            )
                        },
                )
            }
        }

        // 1-finger drag starts, then a 2nd finger lands -> must cancel and NOT commit
        composeRule.onNodeWithTag("single_finger_canvas").performTouchInput {
            down(pointerId = 0, position = Offset(40f, 40f))
            moveTo(pointerId = 0, position = Offset(100f, 40f))
            down(pointerId = 1, position = Offset(150f, 150f))
            moveTo(pointerId = 1, position = Offset(160f, 160f))
            up(pointerId = 1)
            moveTo(pointerId = 0, position = Offset(120f, 40f))
            up(pointerId = 0)
        }
        composeRule.waitForIdle()

        assertEquals("1-finger drag should have started before 2nd finger landed", 1, starts)
        assertEquals("2nd finger must cancel in-progress stroke", 1, cancels)
        assertEquals("Cancelled stroke must never commit via onDragEnd", 0, ends)
    }

    @Test
    fun anchoredVerticalScrollRollsForwardAcrossPageBoundaries() {
        val fakeItems = listOf(
            object : androidx.compose.foundation.lazy.LazyListItemInfo {
                override val index: Int = 0
                override val key: Any = 0
                override val offset: Int = 0
                override val size: Int = 500
            },
            object : androidx.compose.foundation.lazy.LazyListItemInfo {
                override val index: Int = 1
                override val key: Any = 1
                override val offset: Int = 514
                override val size: Int = 500
            },
        )
        // Two-finger pan upward (negative panY = scroll down past page 0 into page 1)
        val target = computeAnchoredVerticalScrollTarget(
            visibleItems = fakeItems,
            viewportStartOffset = 0,
            mainAxisItemSpacing = 14,
            fallbackIndex = 0,
            fallbackScrollOffset = 0,
            pageCount = 3,
            focalY = 250f,
            panY = -600f,
            oldZoom = 1f,
            newZoom = 1f,
        )
        assertNotNull(target)
        assertEquals("Panning down 600px past 514px page 0 should advance to page 1", 1, target!!.index)
        assertEquals(86, target.scrollOffset)
    }

    // ---------------------------------------------------------------------------------------------
    // Clickable PDF Hyperlinks & Internal Cross-References
    // ---------------------------------------------------------------------------------------------

    @Test
    fun extractLinkAnnotationsResolvesExternalUriAndInternalPageAndHitTests() {
        PdfBoxRuntime.ensureInitialized()
        val tempPdf = File.createTempFile("pdf_links_", ".pdf")
        try {
            PDDocument().use { doc ->
                val p0 = PDPage(PDRectangle.LETTER)
                val p1 = PDPage(PDRectangle.LETTER)
                val p2 = PDPage(PDRectangle.LETTER)
                doc.addPage(p0)
                doc.addPage(p1)
                doc.addPage(p2)

                // External URI link at top-left visual area (PDF y = 700..730 on 792pt page => visual y = 62..92)
                val extLink = PDAnnotationLink().apply {
                    rectangle = PDRectangle(50f, 700f, 150f, 30f)
                    action = PDActionURI().apply { uri = "https://example.com/docs" }
                }
                // Internal GoTo link to page 3 (index 2) at PDF y = 600..630 => visual y = 162..192
                val intLink = PDAnnotationLink().apply {
                    rectangle = PDRectangle(50f, 600f, 120f, 30f)
                    action = PDActionGoTo().apply {
                        destination = PDPageFitDestination().apply { page = p2 }
                    }
                }
                p0.annotations = listOf(extLink, intLink)
                doc.save(tempPdf)
            }

            val links = PdfDocumentOperations().extractLinkAnnotations(tempPdf, pageIndices = setOf(0))
            assertEquals(2, links.size)

            val extHit = findPdfLinkAt(links, ptX = 100f, ptY = 75f)
            assertNotNull(extHit)
            assertEquals(PdfLinkTarget.ExternalUri("https://example.com/docs"), extHit!!.target)

            val intHit = findPdfLinkAt(links, ptX = 80f, ptY = 175f)
            assertNotNull(intHit)
            assertEquals(PdfLinkTarget.InternalPage(2), intHit!!.target)

            // Non-link area returns null so chrome toggle still works
            assertNull(findPdfLinkAt(links, ptX = 400f, ptY = 400f))
        } finally {
            tempPdf.delete()
        }
    }

    @Test
    fun externalLinkConfirmDialogDisplaysFullUrlAndBlocksUnsafeSchemes() {
        assertEquals("https://example.com/a", normalizeExternalLinkUri("https://example.com/a"))
        assertEquals("https://www.example.com", normalizeExternalLinkUri("www.example.com"))
        assertNull(normalizeExternalLinkUri("javascript:alert(1)"))
        assertNull(normalizeExternalLinkUri("file:///etc/passwd"))
        assertNull(normalizeExternalLinkUri("content://com.example/secret"))

        var openedUri: String? = null
        composeRule.setContent {
            MattarTheme {
                ExternalLinkConfirmDialog(
                    uri = "https://example.com/report?id=42",
                    onDismiss = {},
                    onOpen = { openedUri = it },
                )
            }
        }
        composeRule.onNodeWithTag("external_link_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("https://example.com/report?id=42").assertIsDisplayed()
        composeRule.onNodeWithTag("external_link_open_button").performClick()
        composeRule.waitForIdle()
        assertEquals("https://example.com/report?id=42", openedUri)
    }

    @Test
    fun externalLinkConfirmDialogDisablesOpenForUnsafeUri() {
        composeRule.setContent {
            MattarTheme {
                ExternalLinkConfirmDialog(
                    uri = "javascript:alert(1)",
                    onDismiss = {},
                    onOpen = {},
                )
            }
        }
        composeRule.onNodeWithTag("external_link_open_button").assertIsNotEnabled()
    }

    // ---------------------------------------------------------------------------------------------
    // Native Android Printing Support
    // ---------------------------------------------------------------------------------------------

    @Test
    fun printDocumentAdapterStreamsPreparedPdfAndCleansUpTempFile() {
        val sourceFile = File.createTempFile("pdf_print_src_", ".pdf")
        val destFile = File.createTempFile("pdf_print_dst_", ".pdf")
        val payload = "%PDF-1.4\n%PrintPayload\n%%EOF\n".toByteArray()
        sourceFile.writeBytes(payload)

        try {
            val adapter = PdfFilePrintDocumentAdapter(
                pdfFile = sourceFile,
                documentName = "Contract.pdf",
                deleteOnFinish = true,
            )
            val completed = destFile.outputStream().use { out ->
                streamPdfFileToOutput(sourceFile, out) { false }
            }
            assertTrue(completed)
            assertEquals(payload.toList(), destFile.readBytes().toList())

            val canceled = destFile.outputStream().use { out ->
                streamPdfFileToOutput(sourceFile, out) { true }
            }
            assertFalse(canceled)

            adapter.onFinish()
            assertFalse("Temporary print file should be cleaned up onFinish", sourceFile.exists())
        } finally {
            sourceFile.delete()
            destFile.delete()
        }
    }

    @Test
    fun editorTopBarOverflowMenuShowsPrintAction() {
        var printClicked = false
        composeRule.setContent {
            MattarTheme {
                EditorTopBar(
                    title = "Spec.pdf",
                    mode = EditorMode.Read,
                    dirty = false,
                    isSaving = false,
                    isSourceLinked = false,
                    isSourceWritable = false,
                    canUndo = false,
                    canRedo = false,
                    moreExpanded = true,
                    onBack = {},
                    onTitleClick = {},
                    onExitMode = {},
                    onSaveOnly = {},
                    onUndo = {},
                    onRedo = {},
                    onMoreClick = {},
                    onMoreDismiss = {},
                    onOutlineBookmarks = {},
                    onComments = {},
                    onViewSettings = {},
                    onSearchClick = {},
                    onExport = {},
                    onConvert = {},
                    onShare = {},
                    onPrint = { printClicked = true },
                    onPages = {},
                    onWatermark = {},
                    onProtect = {},
                    onMetadata = {},
                )
            }
        }
        composeRule.onNodeWithText("Print").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("Tapping Print in overflow menu should trigger onPrint", printClicked)
    }

    // ---------------------------------------------------------------------------------------------
    // Read-Mode Text Selection Handles & Action Bar
    // ---------------------------------------------------------------------------------------------

    @Test
    fun readSelectionActionBarOffersAllFiveActionsIncludingSearch() {
        var searched = false
        val selection = SelectiveTextSelectionResult(
            spans = listOf(
                SelectiveMarkupSpan(
                    pageIndex = 0,
                    rectPt = RectF(40f, 100f, 180f, 118f),
                    baselinePt = 114f,
                    fontSizePt = 12f,
                ),
            ),
            selectedText = "quantum",
        )
        val hostScope = PageOverlayHostScopeImpl(
            pageIndex = 0,
            pageWidthDp = 360.dp,
            pageHeightDp = 480.dp,
            scaleFactor = 1f,
            zoom = 1f,
            density = Density(1f),
            geometry = PageGeometry(pageIndex = 0, widthPt = 360f, heightPt = 480f),
        )

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.size(360.dp, 480.dp)) {
                    ReadSelectionTeardropHandle(
                        isStart = true,
                        anchorXPt = 40f,
                        anchorBottomYPt = 118f,
                        hostScope = hostScope,
                        fixedOtherEndPdf = Offset(180f, 109f),
                        currentSelfPdf = Offset(40f, 109f),
                        onDragToPdfPoint = { _, _ -> },
                    )
                    ReadSelectionTeardropHandle(
                        isStart = false,
                        anchorXPt = 180f,
                        anchorBottomYPt = 118f,
                        hostScope = hostScope,
                        fixedOtherEndPdf = Offset(40f, 109f),
                        currentSelfPdf = Offset(180f, 109f),
                        onDragToPdfPoint = { _, _ -> },
                    )
                    ReadTextSelectionActionBar(
                        selection = selection,
                        hostScope = hostScope,
                        pageWidthDp = 360.dp,
                        pageHeightDp = 480.dp,
                        onCopy = {},
                        onHighlight = {},
                        onUnderline = {},
                        onStrikeout = {},
                        onSearch = { searched = true },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("read_selection_handle_start").assertIsDisplayed()
        composeRule.onNodeWithTag("read_selection_handle_end").assertIsDisplayed()
        composeRule.onNodeWithTag("read_sel_copy").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("read_sel_highlight").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("read_sel_underline").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("read_sel_strikeout").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("read_sel_search").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("Tapping Search in Read selection action bar should trigger onSearch", searched)
    }

    // ---------------------------------------------------------------------------------------------
    // Horizontal Single-Page Mode Navigation & Scrubber
    // ---------------------------------------------------------------------------------------------

    @Test
    fun horizontalFastScrollScrubberRendersHorizontalTrackAndHandlesClick() {
        var indicatorClicked = false
        var scrubbedPage = -1
        composeRule.setContent {
            MattarTheme {
                val listState = rememberLazyListState()
                Box(modifier = Modifier.size(360.dp, 200.dp)) {
                    FastScrollScrubber(
                        pageCount = 5,
                        currentPage = 1,
                        listState = listState,
                        onScrubToPage = { scrubbedPage = it },
                        onPageIndicatorClick = { indicatorClicked = true },
                        progressOverride = 0.25f,
                        isHorizontal = true,
                    )
                }
            }
        }

        composeRule.onNodeWithTag("fast_scroll_horizontal_track").assertIsDisplayed()
        composeRule.onNodeWithTag("fast_scroll_pill").assertIsDisplayed()
        composeRule.onNodeWithText("2 / 5").assertIsDisplayed()
        composeRule.onNodeWithTag("fast_scroll_pill").performClick()
        composeRule.waitForIdle()
        assertTrue("Tapping horizontal scrubber pill should invoke onPageIndicatorClick", indicatorClicked)
    }
}
