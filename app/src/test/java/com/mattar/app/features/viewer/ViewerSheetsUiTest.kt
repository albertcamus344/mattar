package com.mattar.app.features.viewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.PdfBookmark
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfOutlineItem
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.PdfViewLayoutMode
import com.mattar.app.model.SavedSignature
import com.mattar.app.model.StampType
import com.mattar.app.model.TextAlignment
import com.mattar.app.testing.assertMinTouchTarget48dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class ViewerSheetsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun vectorStyleSheet_rendersStackedColorsUnclippedReadoutAndCommitsStrokeOnlyOnFinish() {
        val committedWidths = mutableListOf<Float>()
        val vector = PdfVectorBlock(
            id = "v1",
            pageIndex = 0,
            leftPt = 20f,
            topPt = 30f,
            rightPt = 140f,
            bottomPt = 110f,
            fillColorArgb = 0xFF1565C0.toInt(),
            strokeColorArgb = 0xFF000000.toInt(),
            strokeWidthPt = 2f,
        )

        composeRule.setContent {
            MattarTheme {
                Box(Modifier.fillMaxSize()) {
                    VectorStyleSheet(
                        vector = vector,
                        onFillChange = {},
                        onStrokeChange = {},
                        onStrokeWidthChange = { committedWidths.add(it) },
                        onDelete = {},
                        onDone = {},
                    )
                }
            }
        }

        val fillNode = composeRule.onNodeWithText("Fill").assertIsDisplayed()
        val strokeNode = composeRule.onNodeWithText("Stroke").assertIsDisplayed()
        val readoutNode = composeRule.onNodeWithTag("vector_stroke_width_readout").assertIsDisplayed()

        // Fill and Stroke rows are stacked vertically (Stroke is below Fill).
        val fillBounds = fillNode.getUnclippedBoundsInRoot()
        val strokeBounds = strokeNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Stroke row should be stacked below Fill row (fill.bottom=${fillBounds.bottom}, stroke.top=${strokeBounds.top})",
            strokeBounds.top >= fillBounds.bottom,
        )

        // Readout fits cleanly inside the 360dp viewport without right-edge clipping.
        val readoutBounds = readoutNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Stroke width readout must not clip past 360dp viewport (right=${readoutBounds.right})",
            readoutBounds.right <= 360.dp,
        )

        // Intermediate drag moves must NOT invoke onStrokeWidthChange; commit happens once on release.
        composeRule.onNodeWithTag("vector_stroke_width_slider")
            .performTouchInput {
                down(center)
                moveBy(androidx.compose.ui.geometry.Offset(60f, 0f))
            }
        composeRule.waitForIdle()
        assertEquals(
            "onStrokeWidthChange must not fire while slider drag is in progress",
            0,
            committedWidths.size,
        )

        composeRule.onNodeWithTag("vector_stroke_width_slider")
            .performTouchInput { up() }
        composeRule.waitForIdle()
        assertEquals(
            "onStrokeWidthChange should commit exactly once on gesture finish",
            1,
            committedWidths.size,
        )
    }

    @Test
    fun stampPickerSheet_customStampColorSelectorPropagatesSelectedStampType() {
        var placedType: StampType? = null
        var placedText: String? = null

        composeRule.setContent {
            MattarTheme {
                StampPickerSheet(
                    onSelectStamp = { type, text ->
                        placedType = type
                        placedText = text
                    },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("Custom stamp").performClick()
        composeRule.onNodeWithTag("custom_stamp_color_${StampType.CONFIDENTIAL.name}")
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText("Stamp label").performTextInput("VERIFIED")
        composeRule.onNodeWithTag("custom_stamp_preview").assertIsDisplayed()
        composeRule.onNodeWithText("Place custom stamp").performClick()
        composeRule.waitForIdle()

        assertEquals(StampType.CONFIDENTIAL, placedType)
        assertEquals("VERIFIED", placedText)
    }

    @Test
    fun acroFormCheckboxHelperAndSheets_usePdfStandardYesOffValues() {
        assertTrue(isAcroFormCheckboxChecked("Yes"))
        assertTrue(isAcroFormCheckboxChecked("yes"))
        assertTrue(isAcroFormCheckboxChecked("true"))
        assertTrue(isAcroFormCheckboxChecked("TRUE"))
        assertTrue(isAcroFormCheckboxChecked("On"))
        assertTrue(isAcroFormCheckboxChecked("on"))
        assertFalse(isAcroFormCheckboxChecked("Off"))
        assertFalse(isAcroFormCheckboxChecked("false"))
        assertFalse(isAcroFormCheckboxChecked(""))
        assertFalse(isAcroFormCheckboxChecked(null))

        val updates = mutableListOf<Pair<String, String>>()
        val fields = listOf(
            AcroFormFieldInfo(
                fullyQualifiedName = "agree_terms",
                partialName = "Agree to Terms",
                fieldType = "CheckBox",
                value = "Off",
            ),
            AcroFormFieldInfo(
                fullyQualifiedName = "subscribe",
                partialName = "Subscribe",
                fieldType = "CheckBox",
                value = "true",
            ),
        )

        composeRule.setContent {
            MattarTheme {
                FillAcroFormSheet(
                    fields = fields,
                    onUpdateField = { name, value -> updates.add(name to value) },
                    onDismiss = {},
                )
            }
        }

        // Inline checkboxes toggle directly without opening a dialog and emit "Yes"/"Off".
        composeRule.onNodeWithTag("form_checkbox_agree_terms")
            .assertIsDisplayed()
            .assertIsOff()
            .performClick()
        composeRule.onNodeWithTag("form_checkbox_subscribe")
            .assertIsDisplayed()
            .assertIsOn()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("agree_terms" to "Yes", "subscribe" to "Off"), updates)
    }

    @Test
    fun quickEditFormFieldDialog_parsesOnAndSavesStandardYesOff() {
        var savedValue: String? = null
        val field = AcroFormFieldInfo(
            fullyQualifiedName = "consent",
            partialName = "Consent",
            fieldType = "CheckBox",
            value = "On",
        )

        composeRule.setContent {
            MattarTheme {
                QuickEditFormFieldDialog(
                    field = field,
                    onSave = { savedValue = it },
                    onDismiss = {},
                )
            }
        }

        // Initialized as checked ("On"), clicking the Checkbox toggles to unchecked -> saves "Off".
        composeRule.onNodeWithText("Checked (Yes)").assertIsDisplayed()
        composeRule.onNode(isToggleable()).assertIsOn().performClick()
        composeRule.onNodeWithText("Save").performClick()
        composeRule.waitForIdle()

        assertEquals("Off", savedValue)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h360dp")
    fun stampPickerSheet_scrollsPresetsAndUses48dpAccessibleColorSwatchesInLandscape() {
        var placedType: StampType? = null

        composeRule.setContent {
            MattarTheme {
                StampPickerSheet(
                    onSelectStamp = { type, _ -> placedType = type },
                    onDismiss = {},
                )
            }
        }

        // Presets render in bounded non-lazy rows inside scrollable = true sheet without crashing
        composeRule.onNodeWithText(StampType.APPROVED.label).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(StampType.CONFIDENTIAL.label).performScrollTo().assertIsDisplayed()

        // Custom stamp tab uses 48dp AccessibleColorSwatch with Role.RadioButton
        composeRule.onNodeWithText("Custom stamp").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("custom_stamp_color_${StampType.CONFIDENTIAL.name}")
            .performScrollTo()
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        composeRule.onNodeWithText("Stamp label").performScrollTo().performTextInput("OK")
        composeRule.onNodeWithText("Place custom stamp").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(StampType.CONFIDENTIAL, placedType)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h360dp")
    fun commentsSheet_scrollsInLandscapeAndUses48dpAccessibleColorSwatches() {
        val notes = listOf(
            PdfNoteAnnotation(id = "n1", pageIndex = 0, x = 0.2f, y = 0.2f, contents = "Yellow note", color = 0xFFFFD54F.toInt()),
            PdfNoteAnnotation(id = "n2", pageIndex = 1, x = 0.3f, y = 0.3f, contents = "Blue note", color = 0xFF2563EB.toInt()),
        )

        composeRule.setContent {
            MattarTheme {
                CommentsSheet(
                    notes = notes,
                    markups = emptyList(),
                    onJumpToNote = {},
                    onJumpToMarkup = {},
                    onDeleteNote = {},
                    onDeleteMarkup = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Comments"),
        ).assertExists()

        composeRule.onNodeWithContentDescription("Filter by color #2563EB")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Blue note").assertIsDisplayed()
        composeRule.onNodeWithText("Yellow note").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h360dp")
    fun outlineAndBookmarksSheet_composesCleanlyInLandscape() {
        val outlineItems = (1..15).map { idx -> PdfOutlineItem(title = "Chapter $idx", pageIndex = idx - 1) }
        val bookmarks = (1..12).map { idx -> PdfBookmark(id = "b$idx", pageIndex = idx - 1, title = "Bookmark $idx") }
        composeRule.setContent {
            MattarTheme {
                OutlineAndBookmarksSheet(
                    outlineItems = outlineItems,
                    bookmarks = bookmarks,
                    currentPage = 0,
                    onJumpToPage = {},
                    onAddBookmark = { _, _ -> },
                    onRenameBookmark = { _, _ -> },
                    onDeleteBookmark = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Contents"),
        ).assertExists()
        composeRule.onNodeWithText("Chapter 1").assertIsDisplayed()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(14)
        composeRule.onNodeWithText("Chapter 15").assertIsDisplayed()

        composeRule.onNodeWithText("Bookmarks (12)").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Bookmarks"),
        ).assertExists()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(11)
        composeRule.onNodeWithText("Bookmark 12").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h360dp")
    fun viewSettingsSheet_scrollsAndPreservesThemeTagsInLandscape() {
        var selectedTheme: PdfPageColorTheme? = null

        composeRule.setContent {
            MattarTheme {
                ViewSettingsSheet(
                    pageColorTheme = PdfPageColorTheme.DAY,
                    layoutMode = PdfViewLayoutMode.CONTINUOUS_VERTICAL,
                    fitToWidthLocked = false,
                    onPageColorThemeChange = { selectedTheme = it },
                    onLayoutModeChange = {},
                    onFitToWidthLockedChange = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "View settings"),
        ).assertExists()
        composeRule.onNodeWithTag("view_theme_sepia").performScrollTo().performClick()
        assertEquals(PdfPageColorTheme.SEPIA, selectedTheme)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h360dp")
    fun fillAndSignPickerSheet_imageImportUsesSecondaryButtonInLandscape() {
        var importedImage = false

        composeRule.setContent {
            MattarTheme {
                FillAndSignPickerSheet(
                    savedSignatures = emptyList(),
                    loadBitmapAsync = { null },
                    onDismiss = {},
                    onDrawNew = {},
                    onImportImage = { importedImage = true },
                    onSelectSignature = {},
                    onDeleteSignature = {},
                )
            }
        }
        composeRule.onNodeWithText("Image").performScrollTo().assertMinTouchTarget48dp().performClick()
        assertTrue(importedImage)
    }

    @Test
    fun fillAndSignPickerSheet_confirmsBeforeDeletingSignatureAndInitials() {
        val deleted = mutableListOf<SavedSignature>()
        val sig = SavedSignature(id = "sig-1", filePath = "/tmp/sig1.png", isInitials = false)
        val initials = SavedSignature(id = "init-1", filePath = "/tmp/init1.png", isInitials = true)

        composeRule.setContent {
            MattarTheme {
                FillAndSignPickerSheet(
                    savedSignatures = listOf(sig, initials),
                    loadBitmapAsync = { null },
                    onDismiss = {},
                    onDrawNew = {},
                    onSelectSignature = {},
                    onDeleteSignature = { deleted.add(it) },
                )
            }
        }

        // Tapping delete opens confirmation dialog without deleting immediately.
        composeRule.onNodeWithContentDescription("Delete saved signature")
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.waitForIdle()
        assertTrue(deleted.isEmpty())
        composeRule.onNodeWithText("Delete signature?").assertIsDisplayed()

        // Cancel dismisses dialog without deleting.
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        assertTrue(deleted.isEmpty())
        composeRule.onNodeWithText("Delete signature?").assertDoesNotExist()

        // Confirming deletes the signature.
        composeRule.onNodeWithContentDescription("Delete saved signature").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_delete_signature_button").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(sig), deleted)

        // Switch to Initials tab and verify initials delete confirmation flow.
        composeRule.onNodeWithText("Initials (1)").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Delete saved initials")
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(sig), deleted)
        composeRule.onNodeWithText("Delete initials?").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_delete_signature_button").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(sig, initials), deleted)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h360dp")
    fun fillAcroFormSheet_usesResponsiveBoundedListInLandscape() {
        val fields = (1..12).map { idx ->
            AcroFormFieldInfo(
                fullyQualifiedName = "field_$idx",
                partialName = "Field $idx",
                fieldType = "Text",
                value = "Value $idx",
            )
        }

        composeRule.setContent {
            MattarTheme {
                FillAcroFormSheet(
                    fields = fields,
                    onUpdateField = { _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Form fields"),
        ).assertExists()
        composeRule.onNodeWithText("Field 1").assertIsDisplayed()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(11)
        composeRule.onNodeWithText("Field 12").assertIsDisplayed()
    }

    @Test
    fun commentsSheet_scrollsLongListInPortrait() {
        val notes = (1..15).map { idx ->
            PdfNoteAnnotation(
                id = "n$idx",
                pageIndex = 0,
                x = 0.2f,
                y = 0.2f,
                contents = "Comment item $idx",
                color = 0xFFFFD54F.toInt(),
            )
        }

        composeRule.setContent {
            MattarTheme {
                CommentsSheet(
                    notes = notes,
                    markups = emptyList(),
                    onJumpToNote = {},
                    onJumpToMarkup = {},
                    onDeleteNote = {},
                    onDeleteMarkup = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Comments"),
        ).assertExists()
        composeRule.onNodeWithText("Comment item 1").assertIsDisplayed()
        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
                .and(hasScrollToIndexAction()),
        ).performScrollToIndex(14)
        composeRule.onNodeWithText("Comment item 15").assertIsDisplayed()
    }

    @Test
    fun textEditSheet_usesMaterialToggleButtonsAndConnectedAlignmentGroup() {
        var committedFormat: TextFormattingState? = null
        val block = PdfTextBlock(
            id = "t1",
            pageIndex = 0,
            text = "Editable text",
            x = 20f,
            y = 40f,
            width = 200f,
            height = 30f,
            fontSize = 14f,
            fontName = "Helvetica",
            lineCount = 1,
        )

        composeRule.setContent {
            MattarTheme {
                TextEditSheet(
                    block = block,
                    onDismiss = {},
                    onApply = { _, fmt -> committedFormat = fmt },
                    onDelete = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription("Bold").assertMinTouchTarget48dp().performClick()
        composeRule.onNodeWithContentDescription("Italic").assertMinTouchTarget48dp().performClick()
        composeRule.onNodeWithContentDescription("Underline").assertMinTouchTarget48dp().performClick()
        composeRule.onNodeWithContentDescription("Align right").performScrollTo().assertMinTouchTarget48dp().performClick()
        composeRule.onNodeWithText("Apply").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(true, committedFormat?.isBold)
        assertEquals(true, committedFormat?.isItalic)
        assertEquals(true, committedFormat?.isUnderline)
        assertEquals(TextAlignment.Right, committedFormat?.alignment)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w240dp-h640dp")
    fun pagesSheet_floatingToolbarScrollsHorizontallyOnNarrowViewport() {
        composeRule.setContent {
            MattarTheme {
                PagesSheet(
                    session = null,
                    pageCount = 3,
                    version = 1,
                    onDismiss = {},
                    onRotate = { _, _ -> },
                    onDelete = {},
                    onDuplicate = {},
                    onInsertBlank = {},
                    onMove = { _, _ -> },
                    canUndo = false,
                    onUndo = {},
                    onExtractPages = {},
                )
            }
        }

        composeRule.onNodeWithTag("pages_extract_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Rotate selected pages clockwise")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun fillAcroFormSheet_showsClearAllOnlyWhenMutableFieldsExist() {
        var resetClicks = 0
        val mutableFields = listOf(
            AcroFormFieldInfo(
                fullyQualifiedName = "full_name",
                partialName = "Full Name",
                fieldType = "Text",
                value = "Ada",
            ),
            AcroFormFieldInfo(
                fullyQualifiedName = "sig_1",
                partialName = "Signature",
                fieldType = "Signature",
                value = "",
            ),
        )

        composeRule.setContent {
            MattarTheme {
                FillAcroFormSheet(
                    fields = mutableFields,
                    onUpdateField = { _, _ -> },
                    onResetAllFields = { resetClicks += 1 },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("form_sheet_clear_all_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, resetClicks)
    }

    @Test
    fun fillAcroFormSheet_hidesClearAllWhenOnlySignatureOrReadOnlyFieldsExist() {
        val nonMutableFields = listOf(
            AcroFormFieldInfo(
                fullyQualifiedName = "sig_1",
                partialName = "Signature",
                fieldType = "Signature",
                value = "",
            ),
            AcroFormFieldInfo(
                fullyQualifiedName = "ref_id",
                partialName = "Ref ID",
                fieldType = "Text",
                value = "REF-9",
                isReadOnly = true,
            ),
        )

        composeRule.setContent {
            MattarTheme {
                FillAcroFormSheet(
                    fields = nonMutableFields,
                    onUpdateField = { _, _ -> },
                    onResetAllFields = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("form_sheet_clear_all_button").assertDoesNotExist()
    }
}
