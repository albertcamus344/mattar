package com.mattar.app.features.viewer

import android.graphics.RectF
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.DocumentTabSnapshot
import com.mattar.app.features.viewer.viewport.PageGeometry
import com.mattar.app.features.viewer.viewport.PageOverlayHostScope
import com.mattar.app.features.viewer.viewport.PageOverlayHostScopeImpl
import com.mattar.app.features.viewer.viewport.PageZoomPopover
import com.mattar.app.features.viewer.viewport.ReflowParagraph
import com.mattar.app.features.viewer.viewport.buildReflowHighlightedParagraphs
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfViewLayoutMode
import com.mattar.app.model.ReflowLineSpacing
import com.mattar.app.model.ShapeType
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
@Config(sdk = [34])
class ViewerChromeReflowAndAccessibilityUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleHostScope(pageW: Float = 400f, pageH: Float = 600f): PageOverlayHostScope =
        PageOverlayHostScopeImpl(
            pageIndex = 0,
            pageWidthDp = pageW.dp,
            pageHeightDp = pageH.dp,
            scaleFactor = 1f,
            zoom = 1f,
            density = Density(1f),
            geometry = PageGeometry(pageIndex = 0, widthPt = pageW, heightPt = pageH),
        )

    private fun dummyDoc(id: String, name: String): PdfDocument = PdfDocument(
        id = id,
        name = name,
        filePath = "/tmp/$id.pdf",
        pageCount = 4,
        sizeBytes = 2048L,
        addedAt = 1000L,
        modifiedAt = 1000L,
    )

    // ── Task 1: Multi-tab guard & DocumentTabStrip semantics ───────────────────────────────

    @Test
    fun shouldGuardViewerClose_guardsWhenParkedTabIsDirty() {
        assertFalse(
            shouldGuardViewerClose(
                dirty = false,
                hasUnsavedCoordinatorChanges = false,
                hasUnsavedDraft = false,
                hasDirtyParkedTabs = false,
            ),
        )
        assertTrue(
            shouldGuardViewerClose(
                dirty = false,
                hasUnsavedCoordinatorChanges = false,
                hasUnsavedDraft = false,
                hasDirtyParkedTabs = true,
            ),
        )
    }

    @Test
    fun documentTabStrip_exposesSelectableTabSemantics() {
        val tabs = listOf(
            DocumentTabSnapshot(docId = "d1", doc = dummyDoc("d1", "First.pdf"), dirty = false),
            DocumentTabSnapshot(docId = "d2", doc = dummyDoc("d2", "Second.pdf"), dirty = true),
        )
        composeRule.setContent {
            MattarTheme {
                DocumentTabStrip(
                    tabs = tabs,
                    activeDocId = "d1",
                    activeTabDirty = false,
                    onSelectTab = {},
                    onCloseTab = {},
                    onAddTab = {},
                )
            }
        }
        composeRule.onNodeWithTag("viewer_tab_d1")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsSelected()
        composeRule.onNodeWithTag("viewer_tab_d2")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsNotSelected()
    }

    // ── Task 2: Unified active-mode top-bar save slot & overflow save actions ──────────────

    @Test
    fun editorTopBar_unifiesSaveSlotAcrossAutoSaveModes() {
        var autoSaveEnabled by mutableStateOf(true)
        var dirty by mutableStateOf(true)
        var isAutoSaving by mutableStateOf(false)
        var moreExpanded by mutableStateOf(false)
        var saveClicked = 0
        var exportClicked = 0

        composeRule.setContent {
            MattarTheme {
                EditorTopBar(
                    title = "Contract.pdf",
                    mode = EditorMode.Edit,
                    dirty = dirty,
                    isSaving = false,
                    isSourceLinked = false,
                    isSourceWritable = false,
                    canUndo = true,
                    canRedo = false,
                    moreExpanded = moreExpanded,
                    autoSaveEnabled = autoSaveEnabled,
                    isAutoSaving = isAutoSaving,
                    hasAutoSavedInSession = true,
                    onToggleAutoSave = { autoSaveEnabled = it },
                    onBack = {},
                    onTitleClick = {},
                    onExitMode = {},
                    onSaveOnly = { saveClicked++ },
                    onUndo = {},
                    onRedo = {},
                    onMoreClick = { moreExpanded = true },
                    onMoreDismiss = { moreExpanded = false },
                    onOutlineBookmarks = {},
                    onComments = {},
                    onViewSettings = {},
                    onSearchClick = {},
                    onExport = { exportClicked++ },
                    onConvert = {},
                    onShare = {},
                    onPages = {},
                    onWatermark = {},
                    onProtect = {},
                    onMetadata = {},
                )
            }
        }

        // Auto-save ON + dirty (debouncing, not actively saving): no SaveSplitButton and no false Saving…/Saved pill
        composeRule.onNodeWithTag("viewer_save_button").assertDoesNotExist()
        composeRule.onNodeWithTag("viewer_autosave_status").assertDoesNotExist()

        // Overflow menu offers Save and Save as copy when auto-save is ON
        composeRule.onNodeWithTag("viewer_more_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Save").assertIsDisplayed().performClick()
        assertEquals(1, saveClicked)

        composeRule.onNodeWithTag("viewer_more_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Save as copy").assertIsDisplayed().performClick()
        assertEquals(1, exportClicked)

        // Actively auto-saving -> shows Saving… pill, still no SaveSplitButton
        isAutoSaving = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("viewer_autosave_status").assertIsDisplayed()
        composeRule.onNodeWithTag("viewer_save_button").assertDoesNotExist()

        // Auto-save OFF + dirty -> shows SaveSplitButton and hides autosave status
        autoSaveEnabled = false
        isAutoSaving = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("viewer_save_button").assertIsDisplayed()
        composeRule.onNodeWithTag("viewer_autosave_status").assertDoesNotExist()
    }

    // ── Task 3: Capability-aware Reflow chrome, scrubber text size, inline search ──────────

    @Test
    fun viewSettingsSheet_disablesReflowWhenUnavailableAndHidesFitToWidthInReflow() {
        var layoutMode by mutableStateOf(PdfViewLayoutMode.CONTINUOUS_VERTICAL)
        var reflowAvailable by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme {
                ViewSettingsSheet(
                    pageColorTheme = PdfPageColorTheme.DAY,
                    layoutMode = layoutMode,
                    reflowAvailable = reflowAvailable,
                    fitToWidthLocked = false,
                    keepScreenOnWhileReading = false,
                    reflowFontSizeSp = 18f,
                    reflowLineSpacing = ReflowLineSpacing.COMFORTABLE,
                    onPageColorThemeChange = {},
                    onLayoutModeChange = { layoutMode = it },
                    onReflowFontSizeChange = {},
                    onReflowLineSpacingChange = {},
                    onFitToWidthLockedChange = {},
                    onKeepScreenOnWhileReadingChange = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("view_layout_reflow").assertIsNotEnabled()
        composeRule.onNodeWithTag("view_layout_reflow_unavailable_caption").assertIsDisplayed()
        composeRule.onNodeWithTag("view_fit_width_switch").performScrollTo().assertIsDisplayed()

        // Switch to Read mode + Reflow layout -> Reflow enabled, Fit to width hidden
        reflowAvailable = true
        layoutMode = PdfViewLayoutMode.REFLOW
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("view_layout_reflow").assertIsEnabled()
        composeRule.onNodeWithTag("view_fit_width_switch").assertDoesNotExist()
    }

    @Test
    fun pageZoomPopover_replacesZoomControlsWithReflowTextSizeStepperInReflowMode() {
        var fontSize by mutableStateOf(18f)
        composeRule.setContent {
            MattarTheme {
                PageZoomPopover(
                    currentPage = 1,
                    pageCount = 10,
                    zoom = 1f,
                    onScrubToPage = {},
                    onZoomOut = null,
                    onZoomIn = null,
                    onResetZoom = null,
                    reflowFontSizeSp = fontSize,
                    onDecreaseReflowFontSize = { fontSize -= 2f },
                    onIncreaseReflowFontSize = { fontSize += 2f },
                    onResetReflowFontSize = { fontSize = 18f },
                )
            }
        }

        composeRule.onNodeWithContentDescription("Zoom in").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Zoom out").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Increase text size").assertIsDisplayed().performClick()
        assertEquals(20f, fontSize, 0.01f)
        composeRule.onNodeWithContentDescription("Decrease text size").assertIsDisplayed().performClick()
        assertEquals(18f, fontSize, 0.01f)
    }

    @Test
    fun buildReflowHighlightedParagraphs_highlightsMatchesAndTracksActiveOrdinal() {
        val paragraphs = listOf(
            ReflowParagraph("Alpha beta alpha gamma"),
            ReflowParagraph("Delta ALPHA epsilon"),
        )
        val highlighted = buildReflowHighlightedParagraphs(
            paragraphs = paragraphs,
            query = "alpha",
            matchCase = false,
            activeOrdinalOnPage = 2,
            pageColorTheme = PdfPageColorTheme.NIGHT_INVERT,
        )
        assertEquals(2, highlighted[0].matchCount)
        assertFalse(highlighted[0].containsActiveMatch)
        assertEquals(1, highlighted[1].matchCount)
        assertTrue(highlighted[1].containsActiveMatch)
        assertEquals(1, highlighted[1].annotatedText.spanStyles.size)
    }

    @Test
    fun buildReflowHighlightedParagraphs_respectsWholeWordAndCaseSensitivity() {
        val paragraphs = listOf(
            ReflowParagraph("The cat saw a catalog and scatter"),
            ReflowParagraph("Another Cat. sat nearby"),
        )
        val wholeWordInsensitive = buildReflowHighlightedParagraphs(
            paragraphs = paragraphs,
            query = "cat",
            matchCase = false,
            activeOrdinalOnPage = 1,
            pageColorTheme = PdfPageColorTheme.DAY,
            matchWholeWord = true,
        )
        assertEquals(1, wholeWordInsensitive[0].matchCount)
        assertFalse(wholeWordInsensitive[0].containsActiveMatch)
        assertEquals(1, wholeWordInsensitive[1].matchCount)
        assertTrue(wholeWordInsensitive[1].containsActiveMatch)

        val wholeWordSensitive = buildReflowHighlightedParagraphs(
            paragraphs = paragraphs,
            query = "cat",
            matchCase = true,
            activeOrdinalOnPage = 0,
            pageColorTheme = PdfPageColorTheme.DAY,
            matchWholeWord = true,
        )
        assertEquals(1, wholeWordSensitive[0].matchCount)
        assertTrue(wholeWordSensitive[0].containsActiveMatch)
        assertEquals(0, wholeWordSensitive[1].matchCount)
        assertFalse(wholeWordSensitive[1].containsActiveMatch)
    }

    // ── Task 4: CommentsSheet, OutlineAndBookmarksSheet, Eraser popover ────────────────────

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h360dp")
    fun commentsSheet_placesExportInHeaderAndScrollsFiltersInLandscape() {
        val notes = (1..8).map { i ->
            PdfNoteAnnotation(id = "n$i", pageIndex = i - 1, x = 20f, y = 20f, contents = "Note item $i")
        }
        composeRule.setContent {
            MattarTheme {
                CommentsSheet(
                    notes = notes,
                    markups = emptyList(),
                    inks = emptyList(),
                    shapes = emptyList(),
                    stamps = emptyList(),
                    documentName = "Review.pdf",
                    onJumpToNote = {},
                    onEditNote = {},
                    onDeleteNote = {},
                    onJumpToMarkup = {},
                    onEditMarkupNote = {},
                    onDeleteMarkup = {},
                    onJumpToInk = {},
                    onDeleteInk = {},
                    onJumpToShape = {},
                    onDeleteShape = {},
                    onJumpToStamp = {},
                    onDeleteStamp = {},
                    onExportAnnotations = { _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithTag("comments_export_button").assertIsDisplayed().performClick()
        composeRule.onNode(
            hasScrollToIndexAction() and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        ).performScrollToIndex(8)
        composeRule.onNodeWithText("Note item 8").assertIsDisplayed()
    }

    @Test
    fun annotateStylePopover_supportsEraserWithStylusOnlySwitchAndNoColorOrSliders() {
        var stylusOnly by mutableStateOf(false)
        composeRule.setContent {
            MattarTheme {
                AnnotateStylePopover(
                    tool = AnnotateTool.Eraser,
                    penColor = 0xFF000000.toInt(),
                    penWidth = 3f,
                    penOpacity = 1f,
                    highlighterColor = 0xFFFFEB3B.toInt(),
                    highlighterWidth = 14f,
                    highlighterOpacity = 0.4f,
                    underlineColor = 0xFF1D4ED8.toInt(),
                    strikeoutColor = 0xFFDC2626.toInt(),
                    shapeColor = 0xFF1D4ED8.toInt(),
                    shapeWidth = 2.5f,
                    shapeType = ShapeType.Rectangle,
                    onPenColor = {},
                    onPenWidth = {},
                    onPenOpacity = {},
                    onHighlighterColor = {},
                    onHighlighterWidth = {},
                    onHighlighterOpacity = {},
                    onUnderlineColor = {},
                    onStrikeoutColor = {},
                    onShapeColor = {},
                    onShapeWidth = {},
                    onShapeType = {},
                    onClose = {},
                    stylusOnlyMode = stylusOnly,
                    onStylusOnlyModeChange = { stylusOnly = it },
                )
            }
        }
        composeRule.onNodeWithText("Eraser").assertIsDisplayed()
        composeRule.onNodeWithTag("annotate_stroke_size_slider").assertDoesNotExist()
        composeRule.onNodeWithTag("annotate_opacity_slider").assertDoesNotExist()
        composeRule.onNodeWithTag("annotate_stylus_only_switch").assertIsDisplayed().performClick()
        assertTrue(stylusOnly)
    }

    // ── Task 5: LiveAddTextOverlay, InteractiveImageOverlay, EditableRectBoxOverlay ────────

    @Test
    fun liveAddTextOverlay_widthHandleExposesA11yActionsAndAdjustsWidth() {
        var draft by mutableStateOf(
            NewTextDraft(pageIndex = 0, xPt = 20f, yPt = 10f, widthPt = 140f, text = "Hello"),
        )
        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.size(400.dp, 600.dp)) {
                    LiveAddTextOverlay(
                        draft = draft,
                        hostScope = sampleHostScope(),
                        onDraftChange = { draft = it },
                    )
                }
            }
        }
        val widthHandle = composeRule.onNodeWithTag("live_add_text_width_handle")
        widthHandle.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val actions = widthHandle.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val widen = actions.firstOrNull { it.label == "Widen text box" }
        assertNotNull(widen)
        composeRule.runOnIdle { widen!!.action() }
        assertEquals(164f, draft.widthPt, 0.01f)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun interactiveImageOverlay_supportsKeyboardNudgeAndCropCustomActions() {
        var movedDx = 0f
        var cropMode by mutableStateOf(false)
        var cropRect by mutableStateOf(RectF(50f, 50f, 250f, 200f))
        val block = PdfImageBlock(
            id = "img1",
            pageIndex = 0,
            x = 50f,
            y = 50f,
            width = 200f,
            height = 150f,
            resourceName = "Im0",
            occurrence = 0,
        )
        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.size(400.dp, 600.dp)) {
                    InteractiveImageOverlay(
                        block = block,
                        hostScope = sampleHostScope(),
                        selected = true,
                        cropMode = cropMode,
                        aspectLocked = true,
                        cropRectPt = cropRect,
                        onTap = {},
                        onMoved = { dx, _ -> movedDx += dx },
                        onResized = { _, _, _, _ -> },
                        onRotated = {},
                        onCropRectChanged = { cropRect = it },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("image_block_img1")
            .requestFocus()
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.waitForIdle()
        assertEquals(12f, movedDx, 0.01f)

        cropMode = true
        composeRule.waitForIdle()
        val cropActions = composeRule.onNodeWithTag("image_block_img1")
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
        val shrinkLeft = cropActions.firstOrNull { it.label == "Shrink crop left" }
        assertNotNull(shrinkLeft)
        composeRule.runOnIdle { shrinkLeft!!.action() }
        assertEquals(62f, cropRect.left, 0.01f)
    }

    @Test
    fun editableShapeOverlay_exposesRotate90TalkBackAction() {
        var rotatedTo: Float? = null
        val shape = PdfShapeAnnotation(
            id = "s1",
            pageIndex = 0,
            type = ShapeType.Rectangle,
            x = 40f,
            y = 40f,
            width = 120f,
            height = 80f,
        )
        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.size(400.dp, 600.dp)) {
                    EditableShapeAnnotationOverlay(
                        shapes = listOf(shape),
                        selectedShapeId = "s1",
                        hostScope = sampleHostScope(),
                        pageWidthDp = 400.dp,
                        interactiveSelection = true,
                        onSelectShape = {},
                        onUpdateShape = { rotatedTo = it.rotationDegrees },
                        onDeleteShape = {},
                    )
                }
            }
        }
        val actions = composeRule.onNodeWithTag("shape_annotation_s1")
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
        val rotateAction = actions.firstOrNull { it.label == "Rotate 90 degrees" }
        assertNotNull(rotateAction)
        composeRule.runOnIdle { rotateAction!!.action() }
        assertEquals(90f, rotatedTo!!, 0.01f)
    }
}
