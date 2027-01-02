package com.mattar.app.features.viewer

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.library.FilesScreen
import com.mattar.app.features.viewer.viewport.PdfViewportCanvas
import com.mattar.app.features.viewer.viewport.PdfViewportControllerImpl
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AcroFormFieldKind
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PdfDocumentSession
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
class ViewerTopBarAndToolStripUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun editorTopBar_readModeHasSingleSearchAndDeclutteredOverflowMenu() {
        var searchClicks = 0
        composeRule.setContent {
            var moreExpanded by remember { mutableStateOf(false) }
            MattarTheme {
                EditorTopBar(
                    title = "Sample.pdf",
                    mode = EditorMode.Read,
                    dirty = false,
                    isSaving = false,
                    isSourceLinked = false,
                    isSourceWritable = false,
                    canUndo = false,
                    canRedo = false,
                    moreExpanded = moreExpanded,
                    onBack = {},
                    onTitleClick = {},
                    onExitMode = {},
                    onSaveOnly = {},
                    onUndo = {},
                    onRedo = {},
                    onMoreClick = { moreExpanded = true },
                    onMoreDismiss = { moreExpanded = false },
                    onOutlineBookmarks = {},
                    onComments = {},
                    onViewSettings = {},
                    onSearchClick = { searchClicks++ },
                    onExport = {},
                    onConvert = {},
                    onShare = {},
                    onPages = {},
                    onWatermark = {},
                    onProtect = {},
                    onMetadata = {},
                )
            }
        }

        // Single search control in View mode top bar
        composeRule.onAllNodesWithContentDescription("Find in document").assertCountEquals(1)
        composeRule.onNodeWithTag("viewer_search_button").assertIsDisplayed().performClick()
        assertEquals(1, searchClicks)

        // Open 3-dot overflow menu and verify essential actions remain while redundant ones are removed
        composeRule.onNodeWithTag("viewer_more_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Bookmarks").assertIsDisplayed()
        composeRule.onNodeWithText("Comments").assertIsDisplayed()
        composeRule.onNodeWithText("Pages").assertIsDisplayed()
        composeRule.onNodeWithText("View").assertIsDisplayed()
        composeRule.onNodeWithText("Convert").assertIsDisplayed()
        composeRule.onNodeWithText("Properties").assertIsDisplayed()

        // Redundant items removed
        composeRule.onNodeWithText("Page & zoom").assertDoesNotExist()
        composeRule.onNodeWithText("Zoom in").assertDoesNotExist()
        composeRule.onNodeWithText("Zoom out").assertDoesNotExist()
        composeRule.onNodeWithText("Reset zoom").assertDoesNotExist()
        composeRule.onNodeWithText("Find & replace").assertDoesNotExist()
        composeRule.onNodeWithText("Save as copy").assertDoesNotExist()
        composeRule.onNodeWithText("Share").assertDoesNotExist()
    }

    @Test
    fun editorTopBar_activeModeRemovesBadgeAndDoneAndSwapsBackForSaveWhenDirty() {
        var saveClicks = 0
        var saveCopyClicks = 0
        var exitClicks = 0
        var isDirty by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme {
                EditorTopBar(
                    title = "Sample.pdf",
                    mode = EditorMode.Edit,
                    dirty = isDirty,
                    isSaving = false,
                    isSourceLinked = false,
                    isSourceWritable = false,
                    canUndo = true,
                    canRedo = false,
                    moreExpanded = false,
                    onBack = {},
                    onTitleClick = {},
                    onExitMode = { exitClicks++ },
                    onSaveOnly = { saveClicks++ },
                    onUndo = {},
                    onRedo = {},
                    onMoreClick = {},
                    onMoreDismiss = {},
                    onOutlineBookmarks = {},
                    onComments = {},
                    onViewSettings = {},
                    onSearchClick = {},
                    onExport = { saveCopyClicks++ },
                    onConvert = {},
                    onShare = {},
                    onPages = {},
                    onWatermark = {},
                    onProtect = {},
                    onMetadata = {},
                )
            }
        }

        // No mode badge and no Done button
        composeRule.onNodeWithText("Edit").assertDoesNotExist()
        composeRule.onNodeWithText("Annotate").assertDoesNotExist()
        composeRule.onNodeWithText("Sign").assertDoesNotExist()
        composeRule.onNodeWithText("Done").assertDoesNotExist()

        // Clean state: Back button exits mode and Save button is hidden
        composeRule.onNodeWithContentDescription("Exit mode").assertIsDisplayed().performClick()
        assertEquals(1, exitClicks)
        composeRule.onNodeWithTag("viewer_save_button").assertDoesNotExist()

        // Dirty state: Save split button appears beside persistent Exit mode button on the left
        isDirty = true
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Exit mode").assertIsDisplayed().performClick()
        assertEquals(2, exitClicks)

        // Primary Save segment is text-only and triggers Save
        composeRule.onNodeWithTag("viewer_save_button").assertIsDisplayed().performClick()
        assertEquals(1, saveClicks)

        // Split chevron opens dropdown offering Save copy (without duplicating Save)
        composeRule.onNodeWithTag("viewer_save_split_menu").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("viewer_save_menu_save").assertDoesNotExist()
        composeRule.onNodeWithTag("viewer_save_menu_save_copy").assertIsDisplayed().performClick()
        assertEquals(1, saveCopyClicks)
    }

    @Test
    fun annotateToolStrip_hasNoMoreOverflowButtonAndScrollsWithFourVisibleTools() {
        var selectedTool: AnnotateTool? = null
        composeRule.setContent {
            MattarTheme {
                AnnotateToolStrip(
                    activeTool = AnnotateTool.Select,
                    highlighterColor = Color.YELLOW,
                    penColor = Color.BLUE,
                    underlineColor = Color.RED,
                    strikeoutColor = Color.RED,
                    shapeColor = Color.BLUE,
                    onSelectTool = { tool, _ -> selectedTool = tool },
                )
            }
        }

        // 3-dot overflow button is removed
        composeRule.onNodeWithTag("tool_annotate_more").assertDoesNotExist()

        // Viewport width is constrained to 4 unclipped 48dp tools + spacing + inner padding (202.dp)
        val stripBounds = composeRule.onNodeWithTag("annotate_toolbar_scroll").getUnclippedBoundsInRoot()
        val stripWidth = stripBounds.right - stripBounds.left
        assertTrue(
            "Expected annotate strip width == 202.dp (4 unclipped icons), was $stripWidth",
            stripWidth in 201.dp..203.dp,
        )

        // First 4 tools are visible immediately
        composeRule.onNodeWithTag("tool_annotate_select").assertIsDisplayed()
        composeRule.onNodeWithTag("tool_annotate_text_highlight").assertIsDisplayed()
        composeRule.onNodeWithTag("tool_annotate_pen").assertIsDisplayed()
        composeRule.onNodeWithTag("tool_annotate_underline").assertIsDisplayed()

        // Remaining tools are reachable by horizontal scroll
        composeRule.onNodeWithTag("tool_annotate_stamp").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(AnnotateTool.Stamp, selectedTool)
    }

    @Test
    fun zoomResetPill_rendersNearTopWhenZoomedIn() {
        val pageInfos = listOf(PdfPageInfo(index = 0, widthPt = 612f, heightPt = 792f))
        val bitmap = Bitmap.createBitmap(200, 260, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val session = PdfDocumentSession.createForTesting(pageInfos = pageInfos, pageBitmap = bitmap)
        lateinit var controller: PdfViewportControllerImpl

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            val listState = remember { LazyListState() }
            val horizontalScrollState = remember { ScrollState(0) }
            controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 1 },
                    scope = scope,
                )
            }
            MattarTheme {
                Box(Modifier.size(width = 360.dp, height = 780.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 1,
                        version = 1,
                        controller = controller,
                    ) { _, _, _ -> }
                }
            }
        }

        composeRule.runOnIdle {
            controller.animateZoom(2.0f)
        }
        composeRule.waitForIdle()

        val fitBounds = composeRule.onNodeWithTag("zoom_reset_pill").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Expected Fit button near top of viewport, top was ${fitBounds.top}", fitBounds.top < 120.dp)
    }

    @Test
    fun filesScreen_doesNotShowAddNewFolderButton() {
        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = emptyList(),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }

        composeRule.onNodeWithTag("files_new_folder_button").assertDoesNotExist()
        composeRule.onNodeWithText("New folder").assertDoesNotExist()
    }

    @Test
    fun editorTopBar_dirtyReadModeShowsSaveUndoRedoAndMovesFindShareToOverflow() {
        var backClicks = 0
        var exitModeClicks = 0
        var undoClicks = 0
        var saveClicks = 0
        var searchClicks = 0
        var shareClicks = 0
        composeRule.setContent {
            var moreExpanded by remember { mutableStateOf(false) }
            val currentDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = currentDensity.density, fontScale = 1.3f),
            ) {
                MattarTheme {
                    EditorTopBar(
                        title = "Sample.pdf",
                        mode = EditorMode.Read,
                        dirty = true,
                        isSaving = false,
                        isSourceLinked = false,
                        isSourceWritable = false,
                        canUndo = true,
                        canRedo = false,
                        moreExpanded = moreExpanded,
                        onBack = { backClicks++ },
                        onTitleClick = {},
                        onExitMode = { exitModeClicks++ },
                        onSaveOnly = { saveClicks++ },
                        onUndo = { undoClicks++ },
                        onRedo = {},
                        onMoreClick = { moreExpanded = true },
                        onMoreDismiss = { moreExpanded = false },
                        onOutlineBookmarks = {},
                        onComments = {},
                        onViewSettings = {},
                        onSearchClick = { searchClicks++ },
                        onExport = {},
                        onConvert = {},
                        onShare = { shareClicks++ },
                        onPages = {},
                        onWatermark = {},
                        onProtect = {},
                        onMetadata = {},
                    )
                }
            }
        }

        // Dirty Read mode shows Save split button and Undo/Redo, and moves Search/Share into More overflow.
        composeRule.onNodeWithTag("viewer_save_button").assertIsDisplayed().performClick()
        assertEquals(1, saveClicks)
        composeRule.onNodeWithTag("viewer_undo_button").assertIsDisplayed().performClick()
        assertEquals(1, undoClicks)
        composeRule.onNodeWithTag("viewer_redo_button").assertIsDisplayed()
        composeRule.onNodeWithTag("viewer_search_button").assertDoesNotExist()
        composeRule.onNodeWithTag("viewer_share_button").assertDoesNotExist()

        // Leading button remains Back (onBack, not onExitMode) and fits within 360dp viewport at 1.3x font scale.
        composeRule.onNodeWithContentDescription("Navigate back").assertIsDisplayed().performClick()
        assertEquals(1, backClicks)
        assertEquals(0, exitModeClicks)
        val moreBounds = composeRule.onNodeWithTag("viewer_more_button").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Expected More button within 360dp at 1.3x font scale, right=${moreBounds.right}", moreBounds.right <= 360.dp)

        // Overflow menu surfaces Save, Save as copy, Find, and Share.
        composeRule.onNodeWithTag("viewer_more_button").performClick()
        // Both the top-bar SaveSplitButton and the More overflow menu item display "Save".
        composeRule.onAllNodesWithText("Save").assertCountEquals(2)
        composeRule.onNodeWithText("Save as copy").assertIsDisplayed()
        composeRule.onNodeWithText("Find").assertIsDisplayed().performClick()
        assertEquals(1, searchClicks)

        composeRule.onNodeWithTag("viewer_more_button").performClick()
        composeRule.onNodeWithText("Share").assertIsDisplayed().performClick()
        assertEquals(1, shareClicks)
    }

    @Test
    fun editorTopBar_dirtyReadModeWithAutoSaveShowsStatusAndOverflowSaveActions() {
        composeRule.setContent {
            var moreExpanded by remember { mutableStateOf(false) }
            MattarTheme {
                EditorTopBar(
                    title = "Form.pdf",
                    mode = EditorMode.Read,
                    dirty = true,
                    isSaving = false,
                    autoSaveEnabled = true,
                    isAutoSaving = true,
                    isSourceLinked = false,
                    isSourceWritable = false,
                    canUndo = true,
                    canRedo = false,
                    moreExpanded = moreExpanded,
                    onBack = {},
                    onTitleClick = {},
                    onExitMode = {},
                    onSaveOnly = {},
                    onUndo = {},
                    onRedo = {},
                    onMoreClick = { moreExpanded = true },
                    onMoreDismiss = { moreExpanded = false },
                    onOutlineBookmarks = {},
                    onComments = {},
                    onViewSettings = {},
                    onSearchClick = {},
                    onExport = {},
                    onConvert = {},
                    onShare = {},
                    onPages = {},
                    onWatermark = {},
                    onProtect = {},
                    onMetadata = {},
                )
            }
        }

        composeRule.onNodeWithTag("viewer_autosave_status").assertIsDisplayed()
        composeRule.onNodeWithTag("viewer_save_button").assertDoesNotExist()
        composeRule.onNodeWithTag("viewer_undo_button").assertIsDisplayed()

        composeRule.onNodeWithTag("viewer_more_button").performClick()
        composeRule.onNodeWithText("Save").assertIsDisplayed()
        composeRule.onNodeWithText("Save as copy").assertIsDisplayed()
    }

    @Test
    fun formDraftUndoAndAccessoryBarGuard_matchBatch51Contract() {
        val textField = AcroFormFieldInfo(
            fullyQualifiedName = "applicant.name",
            partialName = "name",
            fieldType = "Tx",
            value = "Alice",
            fieldKind = AcroFormFieldKind.TEXT,
        )
        val checkboxField = AcroFormFieldInfo(
            fullyQualifiedName = "applicant.agree",
            partialName = "agree",
            fieldType = "Btn",
            value = "Off",
            fieldKind = AcroFormFieldKind.CHECKBOX,
        )

        // Accessory bar only shows in Read and Sign modes for text fields.
        assertTrue(shouldShowFormFieldAccessoryBar(EditorMode.Read, textField))
        assertTrue(shouldShowFormFieldAccessoryBar(EditorMode.Sign, textField))
        assertFalse(shouldShowFormFieldAccessoryBar(EditorMode.Edit, textField))
        assertFalse(shouldShowFormFieldAccessoryBar(EditorMode.Annotate, textField))
        assertFalse(shouldShowFormFieldAccessoryBar(EditorMode.Read, checkboxField))
        assertFalse(shouldShowFormFieldAccessoryBar(EditorMode.Read, null))

        // Dirty active form draft is reverted cleanly before falling back to document undo.
        val uiState = ViewerUiState(openOrganizerOnStart = false).apply {
            activeFormFieldName = textField.fullyQualifiedName
            activeFormDraftText = "Alice Updated"
        }
        assertTrue(revertDirtyFormDraftIfPresent(uiState, listOf(textField)))
        assertEquals("Alice", uiState.activeFormDraftText)
        assertFalse(revertDirtyFormDraftIfPresent(uiState, listOf(textField)))
    }

    @Test
    fun imageSelectionActionBar_nonCropUsesIconOnlyRoundTonalsWithoutDoneButton() {
        composeRule.setContent {
            MattarTheme {
                ImageSelectionActionBar(
                    cropMode = false,
                    aspectLocked = true,
                    onToggleCrop = {},
                    onApplyCrop = {},
                    onResetCrop = {},
                    onRotate90 = {},
                    onFlipHorizontal = {},
                    onToggleAspectLock = {},
                    onReplace = {},
                    onDelete = {},
                )
            }
        }

        composeRule.onNodeWithTag("image_action_crop").assertIsDisplayed()
        composeRule.onNodeWithTag("image_action_rotate").assertIsDisplayed()
        composeRule.onNodeWithTag("image_action_flip").assertIsDisplayed()
        composeRule.onNodeWithTag("image_action_lock").assertIsDisplayed()
        composeRule.onNodeWithTag("image_action_replace").assertIsDisplayed()
        composeRule.onNodeWithTag("image_action_delete").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("image_action_done").assertDoesNotExist()
        composeRule.onNodeWithText("Crop").assertDoesNotExist()
        composeRule.onNodeWithText("Rotate").assertDoesNotExist()
    }

    @Test
    fun annotateToolStrip_expandsForStampWithoutClipWhenTuneHidden() {
        composeRule.setContent {
            MattarTheme {
                AnnotateToolStrip(
                    activeTool = AnnotateTool.Stamp,
                    hasCompanionTuneButton = false,
                    highlighterColor = Color.YELLOW,
                    penColor = Color.BLUE,
                    underlineColor = Color.RED,
                    strikeoutColor = Color.RED,
                    shapeColor = Color.BLUE,
                    onSelectTool = { _, _ -> },
                )
            }
        }

        composeRule.waitForIdle()
        val stripBounds = composeRule.onNodeWithTag("annotate_toolbar_scroll").getUnclippedBoundsInRoot()
        val stripWidth = stripBounds.right - stripBounds.left
        assertTrue("Expected expanded strip width > 200.dp for 5 tools, was $stripWidth", stripWidth > 200.dp)
        assertTrue("Expected expanded strip width <= 260.dp, was $stripWidth", stripWidth <= 260.dp)
        composeRule.onNodeWithTag("tool_annotate_stamp").assertIsDisplayed()
    }

    @Test
    fun editorTopBarAndModeMenuButton_composeCleanlyWithReducedMotionEnabled() {
        var mode by mutableStateOf(EditorMode.Read)

        composeRule.setContent {
            MattarTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    androidx.compose.foundation.layout.Column {
                        EditorTopBar(
                            title = "Sample.pdf",
                            mode = mode,
                            dirty = false,
                            isSaving = false,
                            isSourceLinked = false,
                            isSourceWritable = false,
                            canUndo = false,
                            canRedo = false,
                            moreExpanded = false,
                            onBack = {},
                            onTitleClick = {},
                            onExitMode = { mode = EditorMode.Read },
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
                            onPages = {},
                            onWatermark = {},
                            onProtect = {},
                            onMetadata = {},
                        )
                        EditorModeMenuButton(
                            currentMode = mode,
                            expanded = false,
                            onToggle = {},
                            onDismiss = {},
                            onSelectMode = { mode = it },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("viewer_search_button").assertIsDisplayed()
        composeRule.onNodeWithTag("viewer_mode_switcher").assertIsDisplayed()

        mode = EditorMode.Edit
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("viewer_mode_switcher").assertIsDisplayed()
    }
}
