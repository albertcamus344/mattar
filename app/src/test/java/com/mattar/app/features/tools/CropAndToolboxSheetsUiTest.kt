package com.mattar.app.features.tools

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.ProtectDocumentSheetContent
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.PdfDocument
import com.mattar.app.pdf.PagePreviewResult
import com.mattar.app.pipelines.OcrDocumentResult
import com.mattar.app.pipelines.OcrPageResult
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
class CropAndToolboxSheetsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleDoc = PdfDocument(
        id = "doc-ui-1",
        name = "Annual_Report.pdf",
        filePath = "/tmp/Annual_Report.pdf",
        sizeBytes = 2_400_000L,
        pageCount = 4,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )

    private val switchMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)

    @Test
    fun cropRectGeometry_dragHandlesAndMoveRespectMinBounds() {
        val full = CropRectState()
        // Dragging top-left corner inward shrinks left and top
        val afterTl = applyCropDragDelta(
            rect = full,
            handle = CropHandle.TopLeft,
            deltaXFrac = 0.2f,
            deltaYFrac = 0.15f,
        )
        assertEquals(0.2f, afterTl.left, 0.001f)
        assertEquals(0.15f, afterTl.top, 0.001f)
        assertEquals(1f, afterTl.right, 0.001f)
        assertEquals(1f, afterTl.bottom, 0.001f)

        // Dragging right edge past left edge clamps to minFraction
        val clamped = applyCropDragDelta(
            rect = afterTl,
            handle = CropHandle.Right,
            deltaXFrac = -0.95f,
            deltaYFrac = 0f,
            minFraction = 0.15f,
        )
        assertEquals(0.35f, clamped.right, 0.001f)

        // Moving the whole box preserves width and height within [0, 1]
        val subBox = CropRectState(0.1f, 0.1f, 0.6f, 0.6f)
        val moved = applyCropDragDelta(
            rect = subBox,
            handle = CropHandle.Move,
            deltaXFrac = 0.5f,
            deltaYFrac = 0.5f,
        )
        assertEquals(0.5f, moved.left, 0.001f)
        assertEquals(0.5f, moved.top, 0.001f)
        assertEquals(1.0f, moved.right, 0.001f)
        assertEquals(1.0f, moved.bottom, 0.001f)
    }

    @Test
    fun cropFullScreenContent_showsPreviewScopeAndAppliesCrop() {
        val previewBmp = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        val preview = PagePreviewResult(bitmap = previewBmp, widthPt = 612f, heightPt = 792f)
        var capturedRect: CropRectState? = null
        var capturedTargets: Set<Int>? = setOf(99)
        var currentPage by mutableStateOf(0)

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                CropToolFullScreenContent(
                    doc = sampleDoc,
                    preview = preview,
                    currentPageIndex = currentPage,
                    onChangePage = { currentPage = it },
                    initialCropRect = CropRectState(0.1f, 0.1f, 0.9f, 0.9f),
                    onDismiss = {},
                    onApply = { l, t, r, b, targets ->
                        capturedRect = CropRectState(l, t, r, b)
                        capturedTargets = targets
                    },
                )
            }
        }

        composeRule.onNodeWithText("Crop").assertIsDisplayed()
        composeRule.onNodeWithTag("crop_tool_fullscreen").assertIsDisplayed()
        composeRule.onNodeWithTag("crop_dimensions_label").assertDoesNotExist()
        composeRule.onNodeWithText("1 / 4").assertIsDisplayed()
        composeRule.onNodeWithText("Reset").assertIsEnabled()

        // Verify per-page batch helpers exist and apply current page crop directly
        composeRule.onNodeWithText("Apply to all pages").assertIsDisplayed()
        composeRule.onNodeWithText("Apply to odd pages").assertIsDisplayed()
        composeRule.onNodeWithText("Apply to even pages").assertIsDisplayed()
        composeRule.onNodeWithText("Apply crop").assertIsEnabled().performClick()

        assertEquals(CropRectState(0.1f, 0.1f, 0.9f, 0.9f), capturedRect)
        assertEquals(setOf(0), capturedTargets)

        // Reset restores full bounds and disables Reset and Apply crop
        composeRule.onNodeWithText("Reset").performClick()
        composeRule.onNodeWithText("Reset").assertIsNotEnabled()
        composeRule.onNodeWithText("Apply crop").assertIsNotEnabled()
        previewBmp.recycle()
    }

    @Test
    fun redactSheet_requiresConfirmationBeforeScrubbing() {
        var scrubbed = false
        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                RedactToolboxSheetContent(
                    docName = sampleDoc.name,
                    matchCount = 3,
                    redactEmails = true,
                    onRedactEmailsChange = {},
                    redactPhones = true,
                    onRedactPhonesChange = {},
                    redactSsn = true,
                    onRedactSsnChange = {},
                    redactCards = false,
                    onRedactCardsChange = {},
                    customKeyword = "",
                    onCustomKeywordChange = {},
                    onDismiss = {},
                    onConfirmScrub = { scrubbed = true },
                    onOpenInteractiveRedact = {},
                )
            }
        }

        composeRule.onNodeWithText("Redact").assertIsDisplayed()
        composeRule.onNodeWithText("3 matches found").assertIsDisplayed()
        composeRule.onNodeWithText("Matched text is permanently removed from the PDF stream.").assertDoesNotExist()
        composeRule.onNodeWithText("Tax IDs").assertIsDisplayed()
        composeRule.onNodeWithText("user@domain.com").assertDoesNotExist()
        composeRule.onNodeWithText("Credit card and account numbers").assertIsDisplayed()

        // Toggle off Save as new copy so in-place redaction requires confirmation
        composeRule.onNodeWithText("Save as new copy").performScrollTo().performClick()
        composeRule.onNodeWithText("Permanently redact 3 matches").performClick()
        composeRule.onNodeWithText("Permanently redact matches?").assertIsDisplayed()
        composeRule.onNodeWithText("screen-reader tags throughout the PDF", substring = true).assertIsDisplayed()
        assertFalse(scrubbed)

        // Confirm triggers scrub
        composeRule.onNodeWithText("Redact permanently").performClick()
        assertTrue(scrubbed)
    }

    @Test
    fun convertSheet_selectsDpiAndConfirmsFlattenOverwrite() {
        var capturedFormat: String? = null
        var capturedDpi: Float? = null
        var capturedCopy: Boolean? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                ConvertToolboxSheetContent(
                    doc = sampleDoc,
                    onDismiss = {},
                    showFlattenCopyToggle = true,
                    onConvert = { format, dpi, copy ->
                        capturedFormat = format
                        capturedDpi = dpi
                        capturedCopy = copy
                    },
                )
            }
        }

        composeRule.onAllNodesWithText("Convert").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Output format").assertIsDisplayed()
        composeRule.onNodeWithText("Word document").assertIsDisplayed()
        composeRule.onNodeWithText("PNG images").assertIsDisplayed()
        composeRule.onNodeWithText("Permanent PDF").assertIsDisplayed()
        composeRule.onNodeWithText("Word document keeping headings, styles, and tables").assertDoesNotExist()
        composeRule.onNodeWithText("Save highlights, stamps, and filled fields directly onto pages").assertDoesNotExist()

        // Selecting PNG images reveals Image quality toggle; select High
        composeRule.onNodeWithText("PNG images").performScrollTo().performClick()
        composeRule.onNodeWithText("High").performScrollTo().performClick()

        // Selecting Permanent PDF reveals Save as new copy toggle; turn it off
        composeRule.onNodeWithText("Permanent PDF").performScrollTo().performClick()
        composeRule.onNode(switchMatcher).performScrollTo().performClick()
        composeRule.onNodeWithText("Replaces the original PDF in place. This can't be undone.").assertIsDisplayed()

        // Tapping Overwrite with permanent PDF submits directly without a redundant modal dialog
        composeRule.onNode(hasText("Overwrite with permanent PDF") and hasClickAction()).performClick()
        composeRule.onNodeWithText("Overwrite original PDF?").assertDoesNotExist()
        assertEquals("flatten", capturedFormat)
        assertEquals(300f, capturedDpi)
        assertEquals(false, capturedCopy)
    }

    @Test
    fun detectCropHandle_selectsBottomEdgeCleanlyEvenAtFullPageBottom() {
        val fullPage = CropRectState(left = 0f, top = 0f, right = 1f, bottom = 1f)
        val width = 400f
        val height = 600f
        val hitRadius = 40f

        // Touching right on the bottom edge at y = 600 should select Bottom
        val onBottom = detectCropHandle(
            touch = androidx.compose.ui.geometry.Offset(200f, 600f),
            canvasWidth = width,
            canvasHeight = height,
            rect = fullPage,
            hitRadiusPx = hitRadius,
        )
        assertEquals(CropHandle.Bottom, onBottom)

        // Touching slightly outside the bottom edge (within extended touch pad) should also select Bottom
        val belowBottom = detectCropHandle(
            touch = androidx.compose.ui.geometry.Offset(200f, 616f),
            canvasWidth = width,
            canvasHeight = height,
            rect = fullPage,
            hitRadiusPx = hitRadius,
        )
        assertEquals(CropHandle.Bottom, belowBottom)

        // When crop box is short and touch is closer to bottom than top, bottom wins (no top bias)
        val shortBox = CropRectState(left = 0.2f, top = 0.45f, right = 0.8f, bottom = 0.55f)
        val closerToBottom = detectCropHandle(
            touch = androidx.compose.ui.geometry.Offset(200f, 0.54f * height),
            canvasWidth = width,
            canvasHeight = height,
            rect = shortBox,
            hitRadiusPx = hitRadius,
        )
        assertEquals(CropHandle.Bottom, closerToBottom)
    }

    @Test
    fun protectSheet_validatesPasswordMatchAndSubmitsPermissions() {
        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                ProtectDocumentSheetContent(
                    docName = sampleDoc.name,
                    isAlreadyProtected = false,
                    onDismiss = {},
                    onRemovePassword = {},
                    onProtect = { _, _ -> },
                )
            }
        }

        composeRule.onNodeWithText("Protect PDF").assertIsDisplayed()
        composeRule.onNodeWithText("High-resolution printing enabled").assertDoesNotExist()
        composeRule.onNodeWithText("Copy text and graphics from pages").assertDoesNotExist()
        composeRule.onNodeWithText("Keep original untouched", substring = true).assertDoesNotExist()
        composeRule.onNode(switchMatcher).assertIsOn()
        composeRule.onNodeWithText("Save locked copy").assertIsNotEnabled()

        // Enter strong password and mismatched confirmation
        composeRule.onNodeWithText("Open password").performTextInput("Str0ng!Pass99")
        composeRule.onNodeWithText("Strong", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Confirm password").performTextInput("WrongPass")
        composeRule.onNodeWithText("Passwords do not match").assertIsDisplayed()
        composeRule.onNodeWithText("Save locked copy").assertIsNotEnabled()
    }

    @Test
    fun protectSheet_matchingPasswordDefaultsToSafeCopyAndCapturesConfig() {
        var capturedConfig: EncryptionConfig? = null
        var capturedSaveAsCopy: Boolean? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                ProtectDocumentSheetContent(
                    docName = sampleDoc.name,
                    isAlreadyProtected = false,
                    onDismiss = {},
                    onRemovePassword = {},
                    onProtect = { cfg, saveCopy ->
                        capturedConfig = cfg
                        capturedSaveAsCopy = saveCopy
                    },
                )
            }
        }

        composeRule.onNodeWithText("Open password").performTextInput("Str0ng!Pass99")
        composeRule.onNodeWithText("Confirm password").performTextInput("Str0ng!Pass99")
        composeRule.onNodeWithText("Save locked copy").assertIsEnabled().performClick()

        assertNotNull(capturedConfig)
        assertEquals("Str0ng!Pass99", capturedConfig?.userPassword)
        assertEquals(true, capturedSaveAsCopy)
    }

    @Test
    fun protectSheet_overwriteRequiresConfirmationAndRespectsSubmittingAndErrorState() {
        var capturedSaveAsCopy: Boolean? = null
        var dismissed = false
        var isSubmitting by mutableStateOf(false)
        var errorMessage by mutableStateOf<String?>(null)

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                ProtectDocumentSheetContent(
                    docName = sampleDoc.name,
                    isAlreadyProtected = false,
                    onDismiss = { dismissed = true },
                    onRemovePassword = {},
                    isSubmitting = isSubmitting,
                    errorMessage = errorMessage,
                    dismissOnSubmit = false,
                    onProtect = { _, saveCopy ->
                        capturedSaveAsCopy = saveCopy
                    },
                )
            }
        }

        composeRule.onNodeWithText("Open password").performTextInput("Str0ng!Pass99")
        composeRule.onNodeWithText("Confirm password").performTextInput("Str0ng!Pass99")

        // Turn off Save as encrypted copy -> inline warning appears, button updates, and submits directly in place
        composeRule.onNode(switchMatcher).performClick()
        composeRule.onNodeWithText("Replaces the original PDF in place. This can't be undone.").assertIsDisplayed()
        composeRule.onNodeWithText("Lock and overwrite").assertIsEnabled().performClick()
        assertEquals(false, capturedSaveAsCopy)
        assertFalse(dismissed)

        // Submitting state disables Close and shows loading text
        isSubmitting = true
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close protect PDF").assertIsNotEnabled()
        composeRule.onNodeWithText("Locking PDF…").assertIsDisplayed()

        // Failure state restores Close and shows inline error banner
        isSubmitting = false
        errorMessage = "Could not lock this document. Please try again."
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close protect PDF").assertIsEnabled()
        composeRule.onNodeWithText("Could not lock this document. Please try again.").assertIsDisplayed()
    }

    @Test
    fun mergeSheet_compactViewportWithExpandedLibraryPickerKeepsQueueAndCombineReachable() {
        val libraryDocs = (1..25).map { idx ->
            PdfDocument(
                id = "lib-$idx",
                name = "Library_Doc_$idx.pdf",
                filePath = "/tmp/Library_Doc_$idx.pdf",
                sizeBytes = 512_000L,
                pageCount = idx,
                addedAt = 1_700_000_000_000L,
                modifiedAt = 1_700_000_000_000L,
            )
        }
        var mergedDocs: List<PdfDocument>? = null
        var isSubmitting by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                // Constrained height simulating a 390x844 compact phone with soft keyboard open
                Box(modifier = Modifier.size(390.dp, 500.dp)) {
                    MergeOrderToolboxSheetContent(
                        initialDocs = listOf(sampleDoc),
                        allLibraryDocs = libraryDocs,
                        onDismiss = {},
                        isSubmitting = isSubmitting,
                        dismissOnSubmit = false,
                        onConfirmMerge = { docs, _ -> mergedDocs = docs },
                    )
                }
            }
        }

        // Single unified "Add files" button opens DocumentPickerDialog (no duplicate + From library / + Browse device)
        composeRule.onNodeWithText("+ From library").assertDoesNotExist()
        composeRule.onNodeWithText("+ Browse device").assertDoesNotExist()
        composeRule.onNodeWithTag("merge_add_files_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Select a library PDF from the unified picker and confirm
        composeRule.onNodeWithText("Library_Doc_1").performClick()
        composeRule.onNodeWithTag("picker_confirm_selection_button").performClick()
        composeRule.waitForIdle()

        // Anchored primary Combine button remains immediately visible without scrolling,
        // and the queue shows thumbnails without a header subtitle
        composeRule.onNodeWithText("2 documents · 5 total pages").assertDoesNotExist()
        composeRule.onNodeWithText("Combine 2 files (5 pages)").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(2, mergedDocs?.size)
        composeRule.onNodeWithTag("merge_queue_list").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("merge_item_thumbnail_${sampleDoc.id}").assertIsDisplayed()

        // Close button disables while submitting
        isSubmitting = true
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close Merge").assertIsNotEnabled()
        composeRule.onNodeWithText("Merging files…").assertIsDisplayed()
    }

    @Test
    fun ocrSheet_perActionSubmittingSpinsOnlyActiveButtonAndDisablesClose() {
        val ocrResult = OcrDocumentResult(
            pages = listOf(
                OcrPageResult(
                    pageIndex = 0,
                    text = "Sample recognized invoice text for testing",
                    lines = emptyList(),
                    wordCount = 6,
                    charCount = 42,
                    wasRasterScanned = false,
                ),
            ),
            totalWords = 6,
            totalChars = 42,
            scannedPagesCount = 0,
        )
        var submittingAction by mutableStateOf(OcrSubmitAction.NONE)

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                OcrToolboxSheetContent(
                    doc = sampleDoc,
                    scanning = false,
                    progressPage = 1,
                    totalPages = 1,
                    ocrResult = ocrResult,
                    onRetry = {},
                    onDismiss = {},
                    onNotify = {},
                    submittingAction = submittingAction,
                )
            }
        }

        composeRule.onNodeWithContentDescription("Close Scan text").assertIsEnabled()
        composeRule.onNodeWithText("Export text").assertIsEnabled()
        composeRule.onNodeWithText("Export Word").assertIsEnabled()
        composeRule.onNodeWithText("Make PDF searchable").assertIsEnabled()

        // Export text swaps footer actions for ToolboxSheetProgressSection and disables close
        submittingAction = OcrSubmitAction.EXPORT_TXT
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close Scan text").assertIsNotEnabled()
        composeRule.onAllNodesWithText("Exporting text…").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Export Word").assertDoesNotExist()
        composeRule.onNodeWithText("Make PDF searchable").assertDoesNotExist()
        composeRule.onNodeWithText("Making PDF searchable…").assertDoesNotExist()

        // Export Word shows Exporting Word… progress section and hides footer actions
        submittingAction = OcrSubmitAction.EXPORT_DOCX
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Exporting Word…").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Export text").assertDoesNotExist()
        composeRule.onNodeWithText("Make PDF searchable").assertDoesNotExist()

        // Stats badges and Share/Save toggle are removed
        composeRule.onNodeWithText("1 Pages").assertDoesNotExist()
        composeRule.onNodeWithText("6 Words").assertDoesNotExist()
        composeRule.onNodeWithText("42 Chars").assertDoesNotExist()
        composeRule.onNodeWithText("Save to device").assertDoesNotExist()
        composeRule.onNodeWithText("Share").assertDoesNotExist()

        // Embed PDF shows Making PDF searchable… progress section and hides footer actions
        submittingAction = OcrSubmitAction.EMBED_PDF
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Making PDF searchable…").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Export text").assertDoesNotExist()
        composeRule.onNodeWithText("Export Word").assertDoesNotExist()
    }

    @Test
    fun ocrSheet_alwaysExportsToDeviceWithoutToggle() {
        val ocrResult = OcrDocumentResult(
            pages = listOf(
                OcrPageResult(
                    pageIndex = 0,
                    text = "Sample recognized text",
                    lines = emptyList(),
                    wordCount = 3,
                    charCount = 22,
                    wasRasterScanned = false,
                ),
            ),
            totalWords = 3,
            totalChars = 22,
            scannedPagesCount = 0,
        )
        var capturedTxtSaveToDevice: Boolean? = null
        var capturedDocxSaveToDevice: Boolean? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                OcrToolboxSheetContent(
                    doc = sampleDoc,
                    scanning = false,
                    progressPage = 1,
                    totalPages = 1,
                    ocrResult = ocrResult,
                    onRetry = {},
                    onDismiss = {},
                    onNotify = {},
                    dismissOnSubmit = false,
                    onExportTxtResultWithSaveOption = { _, saveToDevice ->
                        capturedTxtSaveToDevice = saveToDevice
                    },
                    onExportDocxResultWithSaveOption = { _, saveToDevice ->
                        capturedDocxSaveToDevice = saveToDevice
                    },
                )
            }
        }

        composeRule.onNodeWithText("Save to device").assertDoesNotExist()
        composeRule.onNodeWithText("Share").assertDoesNotExist()
        composeRule.onNodeWithText("Export text").performClick()
        assertEquals(true, capturedTxtSaveToDevice)

        composeRule.onNodeWithText("Export Word").performClick()
        assertEquals(true, capturedDocxSaveToDevice)
    }

    @Test
    fun cropFullScreenContent_whileApplyingLocksOutGesturesAndControls() {
        val previewBmp = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        val preview = PagePreviewResult(bitmap = previewBmp, widthPt = 612f, heightPt = 792f)
        var pageChangeCount = 0
        var applyCount = 0
        var dismissCount = 0

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                CropToolFullScreenContent(
                    doc = sampleDoc,
                    preview = preview,
                    currentPageIndex = 1,
                    onChangePage = { pageChangeCount += 1 },
                    initialCropRect = CropRectState(0.1f, 0.1f, 0.9f, 0.9f),
                    showSaveDestinationToggle = true,
                    isApplying = true,
                    onDismiss = { dismissCount += 1 },
                    onApply = { _, _, _, _, _ -> applyCount += 1 },
                )
            }
        }

        // Attempting to drag the crop canvas while applying does not trigger apply or page changes
        composeRule.onNodeWithTag("crop_overlay_canvas").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()

        // Controls are disabled while applying, and action buttons are replaced by in-sheet progress
        composeRule.onNodeWithContentDescription("Cancel crop").assertIsNotEnabled()
        composeRule.onNodeWithText("Reset").assertIsNotEnabled()
        composeRule.onNodeWithTag("toolbox_sheet_progress_section").assertIsDisplayed()
        composeRule.onNodeWithText("Applying crop…").assertIsDisplayed()
        composeRule.onNodeWithText("Apply crop").assertDoesNotExist()
        composeRule.onNodeWithText("Apply to all pages").assertIsNotEnabled()
        composeRule.onNodeWithText("Apply to odd pages").assertIsNotEnabled()
        composeRule.onNodeWithText("Apply to even pages").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Previous page").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Next page").assertIsNotEnabled()
        composeRule.onNode(switchMatcher).assertIsNotEnabled()

        assertEquals(0, pageChangeCount)
        assertEquals(0, applyCount)
        assertEquals(0, dismissCount)
        previewBmp.recycle()
    }

    @Test
    fun convertToolboxSheet_fullModalRendersWithoutNestedScrollCrash() {
        var capturedFormat: String? = null
        var capturedDpi: Float? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                ConvertToolboxSheet(
                    doc = sampleDoc,
                    onDismiss = {},
                    dismissOnSubmit = false,
                    onConvert = { formatKey, dpi, _ ->
                        capturedFormat = formatKey
                        capturedDpi = dpi
                    },
                )
            }
        }

        composeRule.onAllNodesWithText("Convert").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("PNG images").performScrollTo().performClick()
        composeRule.onNode(hasText("Convert") and hasClickAction()).performClick()

        assertEquals("png", capturedFormat)
        assertEquals(150f, capturedDpi)
    }

    @Test
    fun cropFullScreenContent_hidesDimensionsLabelUnderTitle() {
        val previewBmp = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        val preview = PagePreviewResult(bitmap = previewBmp, widthPt = 612f, heightPt = 792f)

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                CropToolFullScreenContent(
                    doc = sampleDoc,
                    preview = preview,
                    currentPageIndex = 0,
                    onChangePage = {},
                    initialCropRect = CropRectState(0.1f, 0.1f, 0.9f, 0.9f),
                    onDismiss = {},
                    onApply = { _, _, _, _, _ -> },
                )
            }
        }

        composeRule.onNodeWithTag("crop_dimensions_label").assertDoesNotExist()
        composeRule.onNodeWithText("80% × 80%").assertDoesNotExist()
        composeRule.onNodeWithText("Reset").performClick()
        composeRule.onNodeWithText("Full page").assertDoesNotExist()
        previewBmp.recycle()
    }

    @Test
    fun redactSheet_placesInteractiveButtonAbovePatternRedactionDivider() {
        var interactiveClicks = 0

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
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
                    customKeyword = "",
                    onCustomKeywordChange = {},
                    onDismiss = {},
                    onConfirmScrub = {},
                    onOpenInteractiveRedact = { interactiveClicks += 1 },
                )
            }
        }

        val interactiveBounds = composeRule.onNodeWithText("Select on page")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val dividerLabelBounds = composeRule.onNodeWithText("Auto-find sensitive info")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Interactive redaction button should sit above Auto-find sensitive info divider like Sign",
            interactiveBounds.bottom <= dividerLabelBounds.top + 4f,
        )

        composeRule.onNodeWithText("Select on page").performClick()
        assertEquals(1, interactiveClicks)
    }

    @Test
    fun viewerToolboxConfig_defaultsShowFlattenCopyToggleToTrue() {
        val config = ViewerToolboxConfig()
        assertTrue(
            "ViewerToolboxConfig should default showFlattenCopyToggle to true",
            config.showFlattenCopyToggle,
        )
    }

    @Test
    fun viewerShareOptionsSheet_offersOriginalAndFlattenedShareCallbacks() {
        var originalClicks = 0
        var flattenedClicks = 0

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                com.mattar.app.features.viewer.ViewerShareOptionsSheet(
                    onDismiss = {},
                    onShareOriginal = { originalClicks += 1 },
                    onShareFlattened = { flattenedClicks += 1 },
                )
            }
        }

        composeRule.onNodeWithTag("viewer_share_options_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("viewer_share_original_option").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("viewer_share_flattened_option").assertIsDisplayed().performClick()

        assertEquals(1, originalClicks)
        assertEquals(1, flattenedClicks)
    }

    @Test
    fun redactToolboxSheet_reducedMotionUpdatesMatchBannerState() {
        var matchCount by mutableStateOf<Int?>(0)

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    RedactToolboxSheetContent(
                        docName = "Confidential.pdf",
                        matchCount = matchCount,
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
                    )
                }
            }
        }

        composeRule.onNodeWithText("No matches found").assertIsDisplayed()
        matchCount = 3
        composeRule.waitForIdle()
        composeRule.onNodeWithText("3 matches found").assertIsDisplayed()
    }

    @Test
    fun protectDocumentSheet_reducedMotionUpdatesPasswordStrengthIndicator() {
        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    ProtectDocumentSheetContent(
                        docName = "Contract.pdf",
                        isAlreadyProtected = false,
                        onDismiss = {},
                        onProtect = { _, _ -> },
                        onRemovePassword = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("Open password").performTextInput("Str0ng!Pass#2027")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Strong", substring = true).assertIsDisplayed()
    }

    @Test
    fun documentPickerDialog_reducedMotionTransitionsSearchAndViewModeCleanly() {
        val doc = sampleDoc.copy(id = "picker-doc-1", name = "Quarterly_Report.pdf")
        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    com.mattar.app.designsystem.components.DocumentPickerDialog(
                        documents = listOf(doc),
                        title = "Select PDF",
                        multiSelect = false,
                        onDismiss = {},
                        onConfirm = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("picker_search_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("picker_search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("picker_search_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("picker_search_button").assertIsDisplayed()

        composeRule.onNodeWithTag("picker_view_grid_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("picker_view_list_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Quarterly_Report", substring = true).assertIsDisplayed()
    }
}
