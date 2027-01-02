package com.mattar.app.features.tools

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.WatermarkConfig
import com.mattar.app.pdf.BatesNumberingConfig
import com.mattar.app.pdf.BatesPosition
import com.mattar.app.pdf.PagePreviewResult
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.computeCroppedPdfBox
import com.mattar.app.pipelines.PageSizePreset
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ToolboxPreviewsAndImageWorkflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleDoc = PdfDocument(
        id = "doc-preview-1",
        name = "A4_Landscape_Deck.pdf",
        filePath = "/tmp/A4_Landscape_Deck.pdf",
        sizeBytes = 512_000L,
        pageCount = 4,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )

    @Test
    fun batesPositionLabelsAreHumanReadable() {
        assertEquals("Top left", BatesPosition.TopLeft.label)
        assertEquals("Top center", BatesPosition.TopCenter.label)
        assertEquals("Top right", BatesPosition.TopRight.label)
        assertEquals("Bottom left", BatesPosition.BottomLeft.label)
        assertEquals("Bottom center", BatesPosition.BottomCenter.label)
        assertEquals("Bottom right", BatesPosition.BottomRight.label)
    }

    @Test
    fun computeCroppedPdfBoxMapsVisualFractionsAcrossRotations() {
        val letter = PDRectangle(0f, 0f, 612f, 792f)

        // 0° rotation: trim 10% left, 20% top, 10% right, 20% bottom
        val rot0 = computeCroppedPdfBox(letter, 0, 0.1f, 0.2f, 0.9f, 0.8f)
        assertEquals(61.2f, rot0.lowerLeftX, 0.1f)
        assertEquals(158.4f, rot0.lowerLeftY, 0.1f)
        assertEquals(550.8f, rot0.upperRightX, 0.1f)
        assertEquals(633.6f, rot0.upperRightY, 0.1f)

        // 90° CW rotation: visual width is 792, visual height is 612
        val rot90 = computeCroppedPdfBox(letter, 90, 0.25f, 0.0f, 1.0f, 0.5f)
        assertEquals(306f, rot90.width, 0.2f)
        assertEquals(594f, rot90.height, 0.2f)

        // 180° rotation: visual top maps to PDF bottom
        val rot180 = computeCroppedPdfBox(letter, 180, 0.0f, 0.25f, 0.5f, 1.0f)
        assertEquals(306f, rot180.lowerLeftX, 0.2f)
        assertEquals(198f, rot180.lowerLeftY, 0.2f)
        assertEquals(612f, rot180.upperRightX, 0.2f)
        assertEquals(792f, rot180.upperRightY, 0.2f)

        // 270° rotation
        val rot270 = computeCroppedPdfBox(letter, 270, 0.0f, 0.25f, 0.5f, 1.0f)
        assertEquals(459f, rot270.width, 0.2f)
        assertEquals(396f, rot270.height, 0.2f)
    }

    @Test
    fun renderPagePreviewReturnsRealPointDimensionsForA4AndLetter() {
        val context = RuntimeEnvironment.getApplication()
        PdfBoxRuntime.ensureInitialized(context)
        val engine = PdfDocumentOperations(context = context)

        val a4LandscapeFile = File.createTempFile("a4_landscape_", ".pdf", context.cacheDir)
        val rotatedLetterFile = File.createTempFile("letter_rot90_", ".pdf", context.cacheDir)
        try {
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle(842f, 595f)))
                doc.save(a4LandscapeFile)
            }
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.LETTER)
                page.rotation = 90
                doc.addPage(page)
                doc.save(rotatedLetterFile)
            }

            val a4Preview = engine.renderPagePreview(a4LandscapeFile, 0, 0.25f)
            assertNotNull(a4Preview)
            assertEquals(842f, a4Preview!!.widthPt, 0.5f)
            assertEquals(595f, a4Preview.heightPt, 0.5f)
            a4Preview.bitmap.recycle()

            val letterPreview = engine.renderPagePreview(rotatedLetterFile, 0, 0.25f)
            assertNotNull(letterPreview)
            // US Letter (612 x 792) with 90° page rotation has visual dimensions 792 x 612
            assertEquals(792f, letterPreview!!.widthPt, 0.5f)
            assertEquals(612f, letterPreview.heightPt, 0.5f)
            letterPreview.bitmap.recycle()
        } finally {
            a4LandscapeFile.delete()
            rotatedLetterFile.delete()
        }
    }

    @Test
    fun cropPagesModifiesOnlyTargetedPageCropBox() {
        val context = RuntimeEnvironment.getApplication()
        PdfBoxRuntime.ensureInitialized(context)
        val engine = PdfDocumentOperations(context = context)

        val pdfFile = File.createTempFile("crop_target_", ".pdf", context.cacheDir)
        try {
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.LETTER))
                doc.addPage(PDPage(PDRectangle.LETTER))
                doc.save(pdfFile)
            }

            val cropped = engine.cropPagesPerPage(
                file = pdfFile,
                cropBoxesByPage = mapOf(
                    0 to PdfDocumentOperations.CropBoxFractions(
                        leftFrac = 0.1f,
                        topFrac = 0.1f,
                        rightFrac = 0.9f,
                        bottomFrac = 0.9f,
                    ),
                ),
            )
            assertTrue("Expected cropPagesPerPage to succeed", cropped)

            PDDocument.load(pdfFile).use { doc ->
                val page0Box = doc.getPage(0).cropBox
                val page1Box = doc.getPage(1).cropBox
                assertEquals(612f * 0.8f, page0Box.width, 0.5f)
                assertEquals(792f * 0.8f, page0Box.height, 0.5f)
                assertEquals(612f, page1Box.width, 0.5f)
                assertEquals(792f, page1Box.height, 0.5f)
            }
        } finally {
            pdfFile.delete()
        }
    }

    @Test
    fun imagePdfSheetShowsThumbnailsReorderRemoveAndHumanReadablePresetLabels() {
        val uri1 = Uri.parse("content://media/photo/1")
        val uri2 = Uri.parse("content://media/photo/2")
        val uri3 = Uri.parse("content://media/photo/3")

        var capturedUris: List<Uri>? = null
        var capturedPreset: PageSizePreset? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                ImagePdfToolboxSheetContent(
                    initialUris = listOf(uri1, uri2, uri3),
                    onDismiss = {},
                    onCreatePdfFromImages = { uris, _, preset, _ ->
                        capturedUris = uris
                        capturedPreset = preset
                    },
                )
            }
        }

        // Thumbnail strip and count are shown
        composeRule.onNodeWithTag("image_pdf_thumbnail_strip").assertIsDisplayed()
        composeRule.onNodeWithText("3 images selected · Add more").assertIsDisplayed()

        // Human-readable PageSizePreset.label values are displayed
        composeRule.onNodeWithText(PageSizePreset.A4.label).assertIsDisplayed()
        composeRule.onNodeWithText(PageSizePreset.LETTER.label).assertIsDisplayed()
        composeRule.onNodeWithText(PageSizePreset.FIT_IMAGE.label).assertIsDisplayed()
        composeRule.onNodeWithText("FIT IMAGE").assertDoesNotExist()

        // Arrow reorder buttons are removed in favor of drag-and-drop
        composeRule.onNodeWithContentDescription("Move image 1 right").assertDoesNotExist()

        // Remove image 3 -> [uri1, uri2]
        composeRule.onNodeWithContentDescription("Remove image 3").performClick()
        composeRule.onNodeWithText("2 images selected · Add more").assertIsDisplayed()

        // Choose US Letter and create PDF
        composeRule.onNodeWithText(PageSizePreset.LETTER.label).performClick()
        composeRule.onNodeWithText("Create PDF (2 pages)").performClick()

        assertEquals(listOf(uri1, uri2), capturedUris)
        assertEquals(PageSizePreset.LETTER, capturedPreset)
    }

    @Test
    fun imagePdfSheetRemovesPdfToImagesTabAndUsesCleanImagesToPdfHeader() {
        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                ImagePdfToolboxSheetContent(
                    onDismiss = {},
                    isSubmitting = false,
                    dismissOnSubmit = false,
                    onCreatePdfFromImages = { _, _, _, _ -> },
                )
            }
        }

        composeRule.onNodeWithText("Images").assertIsDisplayed()
        composeRule.onNodeWithText("PDF → Images").assertDoesNotExist()
        composeRule.onNodeWithText("Select images from gallery").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithText("Create PDF (0 pages)").assertIsNotEnabled()
    }

    @Test
    fun imagePdfSheetImagesToPdfSubmittingDisablesInputsAndShowsErrorPreservingSelection() {
        val uri1 = Uri.parse("content://media/photo/1")
        val uri2 = Uri.parse("content://media/photo/2")
        var dismissed = false
        var isSubmitting by mutableStateOf(false)
        var errorMessage by mutableStateOf<String?>(null)

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                ImagePdfToolboxSheetContent(
                    initialUris = listOf(uri1, uri2),
                    onDismiss = { dismissed = true },
                    isSubmitting = isSubmitting,
                    errorMessage = errorMessage,
                    dismissOnSubmit = false,
                    onCreatePdfFromImages = { _, _, _, _ -> },
                )
            }
        }

        // Submitting disables controls and shows loading label without dismissing
        isSubmitting = true
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close Images").assertIsNotEnabled()
        composeRule.onNodeWithText("2 images selected · Add more").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Remove image 1").assertIsNotEnabled()
        composeRule.onNodeWithText(PageSizePreset.LETTER.label).assertIsNotEnabled()
        composeRule.onAllNodesWithText("Creating PDF…")[0].assertIsDisplayed()

        // Error state restores controls, shows inline error, and keeps the 2 selected images intact
        isSubmitting = false
        errorMessage = "Could not create PDF from selected images."
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Close Images").assertIsEnabled()
        composeRule.onNodeWithText("Could not create PDF from selected images.").assertIsDisplayed()
        composeRule.onNodeWithText("2 images selected · Add more").assertIsDisplayed().assertIsEnabled()
        assertEquals(true, !dismissed)
    }

    @Test
    fun imagePdfSheet_supportsCustomAccessibilityReorderActionsSyncingRotationsAndDisablesWhileSubmitting() {
        val uri1 = Uri.parse("content://media/photo/1")
        val uri2 = Uri.parse("content://media/photo/2")
        val uri3 = Uri.parse("content://media/photo/3")
        var isSubmitting by mutableStateOf(false)
        var capturedUris: List<Uri>? = null
        var capturedRotations: List<Int>? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                ImagePdfToolboxSheetContent(
                    initialUris = listOf(uri1, uri2, uri3),
                    onDismiss = {},
                    isSubmitting = isSubmitting,
                    dismissOnSubmit = false,
                    onCreatePdfFromImages = { _, _, _, _ -> },
                    onCreatePdfFromImagesConfigured = { uris, _, _, _, rotations, _, _ ->
                        capturedUris = uris
                        capturedRotations = rotations
                    },
                )
            }
        }
        composeRule.waitForIdle()

        fun thumbMatcher(slotOneBased: Int) =
            hasParent(hasTestTag("image_pdf_thumbnail_strip")) and
                hasAnyDescendant(hasContentDescription("Selected image $slotOneBased"))

        // Rotate image 1 by 90 degrees so we can verify rotations stay synced with URIs on reorder
        composeRule.onNodeWithContentDescription("Rotate image 1 90 degrees clockwise").performClick()
        composeRule.waitForIdle()

        val firstActions = composeRule.onNode(thumbMatcher(1))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .map { it.label }
        assertFalse(firstActions.contains("Move earlier"))
        assertTrue(firstActions.contains("Move later"))

        val middleActions = composeRule.onNode(thumbMatcher(2))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .map { it.label }
        assertTrue(middleActions.contains("Move earlier"))
        assertTrue(middleActions.contains("Move later"))

        val lastActions = composeRule.onNode(thumbMatcher(3))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .map { it.label }
        assertTrue(lastActions.contains("Move earlier"))
        assertFalse(lastActions.contains("Move later"))

        // Move image 1 later -> order becomes [uri2 (0°), uri1 (90°), uri3 (0°)]
        val moveLaterFirst = composeRule.onNode(thumbMatcher(1))
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .first { it.label == "Move later" }
        composeRule.runOnUiThread { moveLaterFirst.action() }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Create PDF (3 pages)").performClick()
        composeRule.runOnIdle {
            assertEquals(listOf(uri2, uri1, uri3), capturedUris)
            assertEquals(listOf(0, 90, 0), capturedRotations)
        }

        // Submitting removes custom reorder actions
        isSubmitting = true
        composeRule.waitForIdle()
        assertFalse(SemanticsActions.CustomActions in composeRule.onNode(thumbMatcher(1)).fetchSemanticsNode().config)
        assertFalse(SemanticsActions.CustomActions in composeRule.onNode(thumbMatcher(2)).fetchSemanticsNode().config)
    }

    @Test
    fun watermarkBatesSheetUpdatesLivePreviewAndShowsReadableBatesLabels() {
        val previewBmp = Bitmap.createBitmap(60, 84, Bitmap.Config.ARGB_8888)
        val preview = PagePreviewResult(bitmap = previewBmp, widthPt = 595f, heightPt = 842f)

        var capturedWatermark: WatermarkConfig? = null
        var capturedBates: BatesNumberingConfig? = null

        composeRule.setContent {
            MattarTheme(darkTheme = true) {
                WatermarkBatesToolboxSheetContent(
                    docName = sampleDoc.name,
                    preview = preview,
                    onDismiss = {},
                    onApplyWatermark = { capturedWatermark = it },
                    onApplyBates = { capturedBates = it },
                )
            }
        }

        // Live watermark preview starts with CONFIDENTIAL
        composeRule.onNodeWithTag("watermark_bates_preview_page").assertIsDisplayed()
        composeRule.onNodeWithTag("watermark_preview_overlay").assertTextEquals("CONFIDENTIAL")

        // Tapping DRAFT preset updates live preview
        composeRule.onNodeWithText("DRAFT").performClick()
        composeRule.onNodeWithTag("watermark_preview_overlay").assertTextEquals("DRAFT")

        // Switch to Page numbering tab
        composeRule.onNodeWithText("Page numbering").performClick()
        composeRule.onNodeWithTag("bates_preview_overlay").assertTextEquals("DOC-000001")

        // Readable labels shown instead of raw enum names
        composeRule.onNodeWithText("Top left").assertIsDisplayed()
        composeRule.onNodeWithText("Bottom right").assertIsDisplayed()
        composeRule.onNodeWithText("TopLeft").assertDoesNotExist()
        composeRule.onNodeWithText("BottomRight").assertDoesNotExist()

        // Select Top left and stamp
        composeRule.onNodeWithText("Top left").performClick()
        composeRule.onNodeWithText("Add numbering (DOC-000001)").performClick()

        assertNotNull(capturedBates)
        assertEquals(BatesPosition.TopLeft, capturedBates?.position)
        assertEquals(null, capturedWatermark)

        previewBmp.recycle()
    }
}
