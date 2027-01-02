package com.mattar.app.accessibility

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.CircularTonalToolbarButton
import com.mattar.app.features.viewer.CommentsSheet
import com.mattar.app.features.viewer.EditableTextMarkupOverlay
import com.mattar.app.features.viewer.FillAcroFormSheet
import com.mattar.app.features.viewer.FormFieldKeyboardAccessoryBar
import com.mattar.app.features.viewer.OutlineAndBookmarksSheet
import com.mattar.app.features.viewer.ProtectDocumentSheetContent
import com.mattar.app.features.viewer.QuickEditFormFieldDialog
import com.mattar.app.features.viewer.SignStylePopover
import com.mattar.app.features.viewer.StickyNoteSheet
import com.mattar.app.features.viewer.TextEditSheet
import com.mattar.app.features.viewer.VectorStyleSheet
import com.mattar.app.features.viewer.ViewSettingsSheet
import com.mattar.app.features.viewer.editor.TextAlignmentControlItem
import com.mattar.app.features.viewer.editor.labelRes
import com.mattar.app.features.viewer.editor.textAlignmentControlItems
import com.mattar.app.features.viewer.viewport.FastScrollScrubber
import com.mattar.app.features.viewer.viewport.PageGeometry
import com.mattar.app.features.viewer.viewport.PageOverlayHostScopeImpl
import com.mattar.app.features.viewer.viewport.PageZoomPopover
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.PdfBookmark
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfOutlineItem
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.PdfViewLayoutMode
import com.mattar.app.model.SignTool
import com.mattar.app.model.TextAlignment
import com.mattar.app.model.TextMarkupType
import com.mattar.app.testing.MattarA11yTestHost
import com.mattar.app.testing.assertMinTouchTarget48dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewerAndSheetsAccessibilityTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun pageZoomPopover_allControlsMeet48dpAndWorkViaSingleTapAt200PercentScale() {
        var page by mutableIntStateOf(1)
        var zoom by mutableFloatStateOf(1.5f)

        composeRule.setContent {
            MattarA11yTestHost(fontScale = 2.0f) {
                PageZoomPopover(
                    currentPage = page,
                    pageCount = 5,
                    zoom = zoom,
                    onScrubToPage = { page = it },
                    onZoomIn = { zoom = (zoom + 0.25f).coerceAtMost(3f) },
                    onZoomOut = { zoom = (zoom - 0.25f).coerceAtLeast(1f) },
                    onResetZoom = { zoom = 1f },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("popover_prev_page").assertMinTouchTarget48dp().performClick()
        composeRule.waitForIdle()
        assertEquals(0, page)

        composeRule.onNodeWithTag("popover_next_page").assertMinTouchTarget48dp().performClick()
        composeRule.waitForIdle()
        assertEquals(1, page)

        composeRule.onNodeWithTag("popover_zoom_in").assertMinTouchTarget48dp().performClick()
        composeRule.waitForIdle()
        assertEquals(1.75f, zoom, 0.01f)

        composeRule.onNodeWithTag("popover_zoom_out").assertMinTouchTarget48dp().performClick()
        composeRule.waitForIdle()
        assertEquals(1.5f, zoom, 0.01f)

        composeRule.onNodeWithTag("popover_zoom_reset").assertMinTouchTarget48dp().performClick()
        composeRule.waitForIdle()
        assertEquals(1.0f, zoom, 0.01f)

        composeRule.onNodeWithTag("popover_close").assertDoesNotExist()
    }

    @Test
    fun protectDocumentSheet_validatesInlineErrorsAndAnnouncesPasswordStrength() {
        var protectedSubmitted = false

        composeRule.setContent {
            MattarA11yTestHost {
                Column(
                    modifier = Modifier.padding(16.dp),
                ) {
                    ProtectDocumentSheetContent(
                        onDismiss = {},
                        onProtect = { _, _ -> protectedSubmitted = true },
                        docName = "Contract.pdf",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Contextual close button
        composeRule.onNodeWithContentDescription("Close protect PDF")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()

        // Submit disabled when empty
        composeRule.onNodeWithText("Save locked copy").assertIsNotEnabled()
        assertEquals(false, protectedSubmitted)

        // Enter password -> polite live region announces password strength
        composeRule.onNodeWithText("Open password").performScrollTo().performTextInput("Str0ng!Pass")
        composeRule.waitForIdle()
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
        ).assertExists()

        // Enter mismatched confirmation -> inline mismatch error + semantic Error property
        composeRule.onNodeWithText("Confirm password").performScrollTo().performTextInput("Different1")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Passwords do not match").performScrollTo().assertIsDisplayed()
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Error, "Passwords do not match"),
        ).assertExists()
    }

    @Test
    fun stickyNoteSheet_exposesNamed48dpSwatchesAndPaneTitle() {
        composeRule.setContent {
            MattarA11yTestHost {
                StickyNoteSheet(
                    onDismiss = {},
                    onSave = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Sticky Note"),
        ).assertExists()

        listOf("Amber", "Sky Blue", "Emerald", "Rose", "Ochre").forEach { colorName ->
            composeRule.onNodeWithContentDescription("$colorName note color")
                .assertExists()
                .assertMinTouchTarget48dp()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }
    }

    @Test
    fun quickEditFormFieldDialog_checkboxRowMeets48dpAndToggleableSemantics() {
        var savedValue = ""
        val field = AcroFormFieldInfo(
            fullyQualifiedName = "agree_terms",
            partialName = "Agree to Terms",
            fieldType = "Checkbox",
            value = "false",
        )

        composeRule.setContent {
            MattarA11yTestHost {
                QuickEditFormFieldDialog(
                    field = field,
                    onDismiss = {},
                    onSave = { savedValue = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Edit form field"),
        ).assertExists()

        val checkboxRow = composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox),
        )
        checkboxRow
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()

        composeRule.waitForIdle()
        checkboxRow.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))

        composeRule.onNodeWithText("Save").performClick()
        composeRule.waitForIdle()
        assertEquals("Yes", savedValue)
    }

    @Test
    fun vectorStyleSheet_named48dpSwatchesAt200PercentFontScale() {
        var selectedFill: Int? = null
        val vector = PdfVectorBlock(
            id = "v1",
            pageIndex = 0,
            leftPt = 10f,
            topPt = 10f,
            rightPt = 100f,
            bottomPt = 80f,
            fillColorArgb = 0xFF2563EB.toInt(),
            strokeColorArgb = 0xFF111827.toInt(),
            strokeWidthPt = 2f,
        )

        composeRule.setContent {
            MattarA11yTestHost(fontScale = 2.0f) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    VectorStyleSheet(
                        vector = vector,
                        onFillChange = { selectedFill = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Red Fill color")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()

        composeRule.waitForIdle()
        assertEquals(0xFFDC2626.toInt(), selectedFill)

        composeRule.onNodeWithContentDescription("Blue Stroke color")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
    }

    @Test
    fun fillAcroFormSheet_usesPlainLanguageLabelsAndSingleNode48dpCheckboxAt200PercentScale() {
        val updates = mutableListOf<Pair<String, String>>()
        val fields = listOf(
            AcroFormFieldInfo(
                fullyQualifiedName = "full_name",
                partialName = "Full Name",
                fieldType = "PDTextField",
                value = "Ada Lovelace",
            ),
            AcroFormFieldInfo(
                fullyQualifiedName = "birth_date",
                partialName = "Birth Date",
                fieldType = "PDTextField",
                value = "",
                isDateField = true,
            ),
            AcroFormFieldInfo(
                fullyQualifiedName = "accept_terms",
                partialName = "Accept Terms",
                fieldType = "PDCheckBox",
                value = "Off",
            ),
            AcroFormFieldInfo(
                fullyQualifiedName = "country",
                partialName = "Country",
                fieldType = "PDComboBox",
                value = "UK",
                options = listOf("UK", "US"),
            ),
        )

        composeRule.setContent {
            MattarA11yTestHost(darkTheme = true, fontScale = 2.0f) {
                FillAcroFormSheet(
                    fields = fields,
                    onDismiss = {},
                    onUpdateField = { name, value -> updates.add(name to value) },
                )
            }
        }
        composeRule.waitForIdle()

        // No raw PDFBox class names or raw "Value: Off" strings.
        composeRule.onNodeWithText("PDTextField", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("PDCheckBox", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Value: Off", substring = true).assertDoesNotExist()

        composeRule.onNodeWithText("Text · Page 1").assertExists()
        composeRule.onNodeWithText("Date · Page 1").assertExists()
        composeRule.onNodeWithText("Checkbox · Page 1").assertExists()
        composeRule.onNodeWithText("Unchecked").assertExists()

        // Single merged Role.Checkbox node (no nested duplicate focusable child).
        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox),
        ).assertCountEquals(1)

        composeRule.onNodeWithTag("form_checkbox_accept_terms")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("accept_terms" to "Yes"), updates)
    }

    @Test
    fun quickEditFormFieldDialog_radioRowsAndPrevNextButtonsMeet48dpAndSelectableSemantics() {
        var savedValue = ""
        val radioField = AcroFormFieldInfo(
            fullyQualifiedName = "delivery_speed",
            partialName = "Delivery Speed",
            fieldType = "PDRadioButton",
            value = "Standard",
            options = listOf("Standard", "Express"),
        )

        composeRule.setContent {
            MattarA11yTestHost(darkTheme = false, fontScale = 2.0f) {
                QuickEditFormFieldDialog(
                    field = radioField,
                    onDismiss = {},
                    onSave = { savedValue = it },
                    fieldIndex = 1,
                    totalFields = 3,
                    onPrevField = {},
                    onNextField = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("form_field_prev").assertMinTouchTarget48dp()
        composeRule.onNodeWithTag("form_field_next").assertMinTouchTarget48dp()

        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
        ).assertExists()

        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
        ).assertCountEquals(2)

        composeRule.onNodeWithText("Standard")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()

        composeRule.onNodeWithText("Express")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Express").assertIsSelected()
        composeRule.onNodeWithText("Save").performClick()
        composeRule.waitForIdle()
        assertEquals("Express", savedValue)
    }

    @Test
    fun quickEditFormFieldDialog_singleAndMultiSelectListRowsMeet48dpAndSemantics() {
        var savedSingle = ""
        val singleListField = AcroFormFieldInfo(
            fullyQualifiedName = "department",
            partialName = "Department",
            fieldType = "PDListBox",
            value = "Design",
            options = listOf("Design", "Engineering"),
            isMultiSelect = false,
        )

        composeRule.setContent {
            MattarA11yTestHost(darkTheme = true, fontScale = 2.0f) {
                QuickEditFormFieldDialog(
                    field = singleListField,
                    onDismiss = {},
                    onSave = { savedSingle = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
        ).assertExists()

        composeRule.onNodeWithText("Design")
            .assertMinTouchTarget48dp()
            .assertIsSelected()
        composeRule.onNodeWithText("Engineering")
            .assertMinTouchTarget48dp()
            .assertIsNotSelected()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Save").performClick()
        composeRule.waitForIdle()
        assertEquals("Engineering", savedSingle)
    }

    @Test
    fun quickEditFormFieldDialog_multiSelectListRowsExposeSingleNode48dpCheckboxSemantics() {
        var savedMulti = ""
        val multiListField = AcroFormFieldInfo(
            fullyQualifiedName = "topics",
            partialName = "Topics",
            fieldType = "PDListBox",
            value = "Security",
            options = listOf("Security", "Accessibility"),
            isMultiSelect = true,
        )

        composeRule.setContent {
            MattarA11yTestHost(darkTheme = false, fontScale = 2.0f) {
                QuickEditFormFieldDialog(
                    field = multiListField,
                    onDismiss = {},
                    onSave = { savedMulti = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox),
        ).assertCountEquals(2)

        composeRule.onNodeWithText("Security")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        composeRule.onNodeWithText("Accessibility")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Save").performClick()
        composeRule.waitForIdle()
        assertTrue(savedMulti.contains("Security") && savedMulti.contains("Accessibility"))
    }

    @Test
    fun viewSettingsSheet_exposesPaneTitleAndSingleSwitchNodeForFitToWidth() {
        var fitToWidthLocked by mutableStateOf(false)

        composeRule.setContent {
            MattarA11yTestHost {
                ViewSettingsSheet(
                    pageColorTheme = PdfPageColorTheme.DAY,
                    layoutMode = PdfViewLayoutMode.CONTINUOUS_VERTICAL,
                    fitToWidthLocked = fitToWidthLocked,
                    onPageColorThemeChange = {},
                    onLayoutModeChange = {},
                    onFitToWidthLockedChange = { fitToWidthLocked = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "View settings"),
        ).assertExists()

        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch),
        ).assertCountEquals(1)

        val switchRow = composeRule.onNodeWithTag("view_fit_width_switch")
        switchRow
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()

        composeRule.waitForIdle()
        assertTrue(fitToWidthLocked)
        switchRow.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test
    fun textEditSheet_keepsPositiveSpacingBetweenSizeControlsAndColorSwatches() {
        val block = PdfTextBlock(
            id = "tb-1",
            pageIndex = 0,
            text = "Sample heading",
            x = 24f,
            y = 40f,
            width = 240f,
            height = 24f,
            fontSize = 14f,
            fontName = "Helvetica",
            lineCount = 1,
        )

        composeRule.setContent {
            MattarA11yTestHost {
                TextEditSheet(
                    block = block,
                    onDismiss = {},
                    onApply = { _, _ -> },
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        val largerBounds = composeRule.onNodeWithContentDescription("Larger").getUnclippedBoundsInRoot()
        val firstSwatchBounds = composeRule.onNodeWithContentDescription("Ink text color").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Larger button right (${largerBounds.right}) to be strictly less than first color swatch left (${firstSwatchBounds.left})",
            largerBounds.right < firstSwatchBounds.left,
        )
    }

    @Test
    fun outlineAndBookmarksSheet_exposesHeadingAnd48dpTargetsAt200PercentScale() {
        val outlineItems = listOf(
            PdfOutlineItem(
                title = "Chapter 1",
                pageIndex = 0,
                children = listOf(PdfOutlineItem(title = "Section 1.1", pageIndex = 1)),
            ),
        )
        val bookmarks = listOf(
            PdfBookmark(id = "bm1", pageIndex = 2, title = "Key clause"),
        )

        composeRule.setContent {
            MattarA11yTestHost(fontScale = 2.0f) {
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
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Contents")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithContentDescription("Close")
            .assertMinTouchTarget48dp()
        composeRule.onNodeWithText("Chapter 1")
            .assertMinTouchTarget48dp()
        composeRule.onNodeWithContentDescription("Collapse")
            .assertMinTouchTarget48dp()

        composeRule.onNodeWithText("Bookmarks (1)").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Bookmarks")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithContentDescription("Rename bookmark")
            .assertMinTouchTarget48dp()
        composeRule.onNodeWithContentDescription("Delete bookmark")
            .assertMinTouchTarget48dp()
    }

    @Test
    fun viewSettingsSheet_exposesHeadingAndRadioGroupThemeCardsAt200PercentScale() {
        var selectedTheme by mutableStateOf(PdfPageColorTheme.DAY)

        composeRule.setContent {
            MattarA11yTestHost(fontScale = 2.0f) {
                ViewSettingsSheet(
                    pageColorTheme = selectedTheme,
                    layoutMode = PdfViewLayoutMode.CONTINUOUS_VERTICAL,
                    fitToWidthLocked = false,
                    onPageColorThemeChange = { selectedTheme = it },
                    onLayoutModeChange = {},
                    onFitToWidthLockedChange = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("View settings")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithContentDescription("Close")
            .assertMinTouchTarget48dp()
        composeRule.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
        ).fetchSemanticsNodes().let { nodes ->
            assertTrue("Expected at least one SelectableGroup in ViewSettingsSheet", nodes.isNotEmpty())
        }

        composeRule.onNodeWithTag("view_theme_day")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule.onNodeWithTag("view_theme_sepia")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(PdfPageColorTheme.SEPIA, selectedTheme)
        composeRule.onNodeWithTag("view_theme_sepia").assertIsSelected()
        composeRule.onNodeWithTag("view_theme_night_invert")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
    }

    @Test
    fun commentsSheet_exposesHeadingAnd48dpDeleteActionAt200PercentScale() {
        val notes = listOf(
            PdfNoteAnnotation(
                id = "note-1",
                pageIndex = 0,
                x = 20f,
                y = 20f,
                contents = "Review signature clause",
                color = 0xFFFFD54F.toInt(),
            ),
        )

        composeRule.setContent {
            MattarA11yTestHost(darkTheme = true, fontScale = 2.0f) {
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
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Comments")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithContentDescription("Close")
            .assertMinTouchTarget48dp()
        composeRule.onNodeWithContentDescription("Delete annotation")
            .assertMinTouchTarget48dp()
    }

    @Test
    fun editableTextMarkupOverlay_exposesTalkBackDescriptionAndRadioSwatches() {
        val markup = PdfTextMarkupAnnotation(
            id = "mk-1",
            pageIndex = 2,
            type = TextMarkupType.HIGHLIGHT,
            x = 40f,
            y = 120f,
            width = 100f,
            height = 18f,
            color = 0xFFFFEB3B.toInt(),
            opacity = 0.4f,
            contents = "Important clause",
        )

        composeRule.setContent {
            val density = LocalDensity.current
            val hostScope = PageOverlayHostScopeImpl(
                pageIndex = 2,
                pageWidthDp = 360.dp,
                pageHeightDp = 640.dp,
                scaleFactor = with(density) { 1.dp.toPx() },
                zoom = 1f,
                density = density,
                geometry = PageGeometry(pageIndex = 2, widthPt = 360f, heightPt = 640f),
            )
            MattarA11yTestHost {
                Box(modifier = Modifier.size(360.dp, 640.dp)) {
                    EditableTextMarkupOverlay(
                        markups = listOf(markup),
                        selectedMarkupId = markup.id,
                        hostScope = hostScope,
                        pageWidthDp = 360.dp,
                        pageHeightDp = 640.dp,
                        onSelectMarkup = {},
                        onRecolorMarkup = { _, _ -> },
                        onDeleteMarkup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Highlight on page 3: Important clause")
            .assertExists()
            .assertIsSelected()
            .assertMinTouchTarget48dp()

        composeRule.onNodeWithContentDescription("Yellow color")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule.onNodeWithContentDescription("Mint color")
            .assertMinTouchTarget48dp()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
    }

    @Test
    fun fastScrollScrubberAndToolbarButton_renderAndToggleCleanlyUnderReducedMotion() {
        var showPopover by mutableStateOf(false)
        var toolSelected by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                val listState = rememberLazyListState()
                Box(modifier = Modifier.size(360.dp, 640.dp)) {
                    CircularTonalToolbarButton(
                        icon = MaterialSymbols.Tune,
                        contentDescription = "Customize tool",
                        selected = toolSelected,
                        tag = "reduced_motion_toolbar_btn",
                        onClick = { toolSelected = !toolSelected },
                    )
                    FastScrollScrubber(
                        pageCount = 10,
                        currentPage = 2,
                        listState = listState,
                        onScrubToPage = {},
                        showPageZoomPopover = showPopover,
                        onTogglePageZoomPopover = { showPopover = it },
                        onZoomIn = {},
                        onZoomOut = {},
                        onResetZoom = {},
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reduced_motion_toolbar_btn")
            .assertIsDisplayed()
            .assertIsNotSelected()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reduced_motion_toolbar_btn").assertIsSelected()

        composeRule.runOnIdle { showPopover = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("popover_next_page").assertIsDisplayed()

        composeRule.runOnIdle { showPopover = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("popover_next_page").assertDoesNotExist()
    }

    @Test
    fun formFieldKeyboardAccessoryBar_meets48dpTouchTargetsAndFitsOnNarrowPhone() {
        var prevClicks = 0
        var nextClicks = 0
        var doneClicks = 0

        composeRule.setContent {
            MattarA11yTestHost {
                Box(modifier = Modifier.width(360.dp)) {
                    FormFieldKeyboardAccessoryBar(
                        fieldLabel = "Date of Birth",
                        currentIndex = 1,
                        totalFields = 5,
                        canGoPrev = true,
                        canGoNext = true,
                        onPrev = { prevClicks++ },
                        onNext = { nextClicks++ },
                        onDone = { doneClicks++ },
                        isDateField = true,
                        onDateSelected = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("form_accessory_prev")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.onNodeWithTag("form_accessory_next")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.onNodeWithTag("form_accessory_date_picker")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()

        val labelBounds = composeRule.onNodeWithText("2/5 · Date of Birth")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val doneBounds = composeRule.onNodeWithTag("form_accessory_done")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Expected label to have positive width", labelBounds.right > labelBounds.left)
        assertTrue("Expected Done button to fit within 360dp width", doneBounds.right <= 360.dp)

        composeRule.onNodeWithTag("form_accessory_done").performClick()
        composeRule.waitForIdle()

        assertEquals(1, prevClicks)
        assertEquals(1, nextClicks)
        assertEquals(1, doneClicks)
    }

    @Test
    fun signStylePopoverAndTextAlignmentControls_exposeLocalizedLabelsAndUpdateSelection() {
        var selectedSignTool by mutableStateOf(SignTool.Check)
        var resolvedAlignments: List<TextAlignmentControlItem> = emptyList()

        composeRule.setContent {
            MattarA11yTestHost {
                resolvedAlignments = textAlignmentControlItems()
                SignStylePopover(
                    signTool = selectedSignTool,
                    signDateFormat = "MM/dd/yyyy",
                    signMarkColor = 0xFF000000.toInt(),
                    onSelectSignTool = { selectedSignTool = it },
                    onSelectDateFormat = {},
                    onSelectMarkColor = {},
                    onClose = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Checkmark").assertIsDisplayed().assertIsOn()
        composeRule.onNodeWithContentDescription("Cross mark").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(SignTool.Cross, selectedSignTool)

        composeRule.onNodeWithContentDescription("Dot mark").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Circle mark").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Line mark").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(SignTool.Line, selectedSignTool)

        assertEquals(R.string.editor_align_left, TextAlignment.Left.labelRes())
        assertEquals(R.string.editor_align_center, TextAlignment.Center.labelRes())
        assertEquals(R.string.editor_align_right, TextAlignment.Right.labelRes())
        assertEquals(R.string.editor_align_justify, TextAlignment.Justified.labelRes())
        assertEquals(
            listOf("Align left", "Align center", "Align right", "Justify"),
            resolvedAlignments.map { it.label },
        )
    }
}
