package com.mattar.app.features.viewer

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import com.mattar.app.designsystem.theme.MattarTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewerKeyboardShortcutsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val defaultContext = ViewerKeyboardShortcutContext(
        isTextInputActive = false,
        hasBlockingModalOpen = false,
        isReflowMode = false,
        isInlineSearchOpen = false,
        hasAnyUnsavedChanges = true,
        canUndo = true,
        canRedo = true,
        pageCount = 5,
        openTabCount = 3,
    )

    @Test
    fun ignoresKeyUpAndAltModifiedEvents() {
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.F,
                type = KeyEventType.KeyUp,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.F,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = true,
                context = defaultContext,
            ),
        )
    }

    @Test
    fun resolvesCtrlAndMetaSearchAndSave() {
        assertEquals(
            ViewerKeyboardAction.OpenSearch,
            resolveViewerKeyboardShortcut(
                key = Key.F,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertEquals(
            ViewerKeyboardAction.OpenSearch,
            resolveViewerKeyboardShortcut(
                key = Key.F,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = true,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertEquals(
            ViewerKeyboardAction.Save,
            resolveViewerKeyboardShortcut(
                key = Key.S,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertEquals(
            ViewerKeyboardAction.Save,
            resolveViewerKeyboardShortcut(
                key = Key.S,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = true,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.S,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(hasAnyUnsavedChanges = false),
            ),
        )
    }

    @Test
    fun resolvesUndoAndRedoAndSuppressesWhenTextInputActive() {
        assertEquals(
            ViewerKeyboardAction.Undo,
            resolveViewerKeyboardShortcut(
                key = Key.Z,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertEquals(
            ViewerKeyboardAction.Undo,
            resolveViewerKeyboardShortcut(
                key = Key.Z,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = true,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertEquals(
            ViewerKeyboardAction.Redo,
            resolveViewerKeyboardShortcut(
                key = Key.Z,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = true,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertEquals(
            ViewerKeyboardAction.Redo,
            resolveViewerKeyboardShortcut(
                key = Key.Z,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = true,
                isShiftPressed = true,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertEquals(
            ViewerKeyboardAction.Redo,
            resolveViewerKeyboardShortcut(
                key = Key.Y,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )

        val textActiveContext = defaultContext.copy(isTextInputActive = true)
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Z,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = textActiveContext,
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Z,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = true,
                isAltPressed = false,
                context = textActiveContext,
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Y,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = textActiveContext,
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Z,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(canUndo = false),
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Y,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(canRedo = false),
            ),
        )
    }

    @Test
    fun resolvesZoomShortcutsAndSuppressesInReflowOrTextInput() {
        val zoomInKeys = listOf(Key.Equals, Key.Plus, Key.NumPadAdd)
        for (key in zoomInKeys) {
            assertEquals(
                ViewerKeyboardAction.ZoomIn,
                resolveViewerKeyboardShortcut(
                    key = key,
                    type = KeyEventType.KeyDown,
                    isCtrlPressed = true,
                    isMetaPressed = false,
                    isShiftPressed = key == Key.Equals,
                    isAltPressed = false,
                    context = defaultContext,
                ),
            )
        }
        val zoomOutKeys = listOf(Key.Minus, Key.NumPadSubtract)
        for (key in zoomOutKeys) {
            assertEquals(
                ViewerKeyboardAction.ZoomOut,
                resolveViewerKeyboardShortcut(
                    key = key,
                    type = KeyEventType.KeyDown,
                    isCtrlPressed = true,
                    isMetaPressed = false,
                    isShiftPressed = false,
                    isAltPressed = false,
                    context = defaultContext,
                ),
            )
        }
        val resetZoomKeys = listOf(Key.Zero, Key.NumPad0)
        for (key in resetZoomKeys) {
            assertEquals(
                ViewerKeyboardAction.ResetZoom,
                resolveViewerKeyboardShortcut(
                    key = key,
                    type = KeyEventType.KeyDown,
                    isCtrlPressed = true,
                    isMetaPressed = false,
                    isShiftPressed = false,
                    isAltPressed = false,
                    context = defaultContext,
                ),
            )
        }

        // Suppressed in Reflow mode
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Equals,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(isReflowMode = true),
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Minus,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(isReflowMode = true),
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Zero,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(isReflowMode = true),
            ),
        )

        // Suppressed when text input is active
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Equals,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(isTextInputActive = true),
            ),
        )
    }

    @Test
    fun resolvesPageNavigationAndClampsBounds() {
        assertEquals(
            ViewerKeyboardAction.PreviousPage,
            resolveViewerKeyboardShortcut(
                key = Key.PageUp,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertEquals(
            ViewerKeyboardAction.NextPage,
            resolveViewerKeyboardShortcut(
                key = Key.PageDown,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        // Modified PageUp/PageDown should not trigger unmodified page jump
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.PageDown,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        // Suppressed when pageCount == 0 or text input active
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.PageDown,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(pageCount = 0),
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.PageUp,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(isTextInputActive = true),
            ),
        )

        assertNull(resolveShortcutTargetPage(currentPage = 0, pageCount = 0, delta = 1))
        assertEquals(0, resolveShortcutTargetPage(currentPage = 0, pageCount = 3, delta = -1))
        assertEquals(1, resolveShortcutTargetPage(currentPage = 0, pageCount = 3, delta = 1))
        assertEquals(2, resolveShortcutTargetPage(currentPage = 2, pageCount = 3, delta = 1))
        assertEquals(1, resolveShortcutTargetPage(currentPage = 2, pageCount = 3, delta = -1))
    }

    @Test
    fun suppressesAllShortcutsWhenBlockingModalIsOpen() {
        val modalContext = defaultContext.copy(hasBlockingModalOpen = true)
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.F,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = modalContext,
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.S,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = modalContext,
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.PageDown,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = modalContext,
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Escape,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = modalContext.copy(isInlineSearchOpen = true, isTextInputActive = true),
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.W,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = modalContext,
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Tab,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = modalContext,
            ),
        )
    }

    @Test
    fun resolvesEscapeToCloseInlineSearchEvenWhenTextInputActive() {
        // Closed search -> Escape does nothing
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Escape,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(isInlineSearchOpen = false),
            ),
        )
        // Open search with text input active -> CloseSearch
        assertEquals(
            ViewerKeyboardAction.CloseSearch,
            resolveViewerKeyboardShortcut(
                key = Key.Escape,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(isInlineSearchOpen = true, isTextInputActive = true),
            ),
        )
        // Open search without text input active -> CloseSearch
        assertEquals(
            ViewerKeyboardAction.CloseSearch,
            resolveViewerKeyboardShortcut(
                key = Key.Escape,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(isInlineSearchOpen = true, isTextInputActive = false),
            ),
        )
        // Modified Escape -> ignored
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Escape,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(isInlineSearchOpen = true),
            ),
        )
    }

    @Test
    fun resolvesHomeAndEndPageBoundShortcuts() {
        assertEquals(
            ViewerKeyboardAction.FirstPage,
            resolveViewerKeyboardShortcut(
                key = Key.MoveHome,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertEquals(
            ViewerKeyboardAction.LastPage,
            resolveViewerKeyboardShortcut(
                key = Key.MoveEnd,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        // Suppressed when text input is active or document has no pages
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.MoveHome,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(isTextInputActive = true),
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.MoveEnd,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(pageCount = 0),
            ),
        )
        // Modified Home/End -> ignored
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.MoveHome,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
    }

    @Test
    fun resolvesTabCycleAndCloseTabShortcuts() {
        // Ctrl+Tab / Ctrl+Shift+Tab cycle tabs when >= 2 tabs open
        assertEquals(
            ViewerKeyboardAction.NextTab,
            resolveViewerKeyboardShortcut(
                key = Key.Tab,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(openTabCount = 2),
            ),
        )
        assertEquals(
            ViewerKeyboardAction.PreviousTab,
            resolveViewerKeyboardShortcut(
                key = Key.Tab,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = true,
                isAltPressed = false,
                context = defaultContext.copy(openTabCount = 2),
            ),
        )
        // Suppressed with single tab or Meta+Tab
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Tab,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(openTabCount = 1),
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.Tab,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = true,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(openTabCount = 3),
            ),
        )

        // Adjacent tab resolution wraps cleanly in both directions
        val tabs = listOf("a", "b", "c")
        assertEquals("b", resolveAdjacentTabDocId(tabs, "a", 1))
        assertEquals("c", resolveAdjacentTabDocId(tabs, "a", -1))
        assertEquals("a", resolveAdjacentTabDocId(tabs, "c", 1))
        assertNull(resolveAdjacentTabDocId(listOf("a"), "a", 1))

        // Ctrl+W / Meta+W close tab when text input is inactive
        assertEquals(
            ViewerKeyboardAction.CloseTab,
            resolveViewerKeyboardShortcut(
                key = Key.W,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        assertEquals(
            ViewerKeyboardAction.CloseTab,
            resolveViewerKeyboardShortcut(
                key = Key.W,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = true,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
        // Suppressed when text input is active or Shift is held
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.W,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                context = defaultContext.copy(isTextInputActive = true),
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.W,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = true,
                isAltPressed = false,
                context = defaultContext,
            ),
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun composeHost_ctrlFOpensInlineSearchAndPageKeysNavigatePages() {
        var showInlineSearch by mutableStateOf(false)
        var readChromeVisible by mutableStateOf(false)
        var currentPage by mutableIntStateOf(0)
        val totalPages = 3

        composeRule.setContent {
            val focusRequester = remember { FocusRequester() }
            MattarTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("viewer_shortcut_host")
                        .focusRequester(focusRequester)
                        .focusable()
                        .viewerKeyboardShortcuts(
                            contextProvider = {
                                ViewerKeyboardShortcutContext(
                                    isTextInputActive = showInlineSearch,
                                    hasBlockingModalOpen = false,
                                    isReflowMode = false,
                                    hasAnyUnsavedChanges = false,
                                    canUndo = false,
                                    canRedo = false,
                                    pageCount = totalPages,
                                )
                            },
                            onAction = { action ->
                                when (action) {
                                    ViewerKeyboardAction.OpenSearch -> {
                                        showInlineSearch = true
                                        readChromeVisible = true
                                    }
                                    ViewerKeyboardAction.NextPage -> {
                                        resolveShortcutTargetPage(currentPage, totalPages, 1)?.let {
                                            currentPage = it
                                        }
                                    }
                                    ViewerKeyboardAction.PreviousPage -> {
                                        resolveShortcutTargetPage(currentPage, totalPages, -1)?.let {
                                            currentPage = it
                                        }
                                    }
                                    else -> Unit
                                }
                            },
                        ),
                )
                LaunchedEffect(Unit) {
                    focusRequester.requestFocus()
                }
            }
        }
        composeRule.waitForIdle()

        // PageDown / PageUp navigate within 0 until totalPages
        composeRule.onNodeWithTag("viewer_shortcut_host").performKeyInput {
            pressKey(Key.PageDown)
        }
        composeRule.waitForIdle()
        assertEquals(1, currentPage)

        composeRule.onNodeWithTag("viewer_shortcut_host").performKeyInput {
            pressKey(Key.PageDown)
            pressKey(Key.PageDown)
        }
        composeRule.waitForIdle()
        assertEquals(2, currentPage)

        composeRule.onNodeWithTag("viewer_shortcut_host").performKeyInput {
            pressKey(Key.PageUp)
        }
        composeRule.waitForIdle()
        assertEquals(1, currentPage)

        // Ctrl+F opens inline search and reveals read chrome
        assertFalse(showInlineSearch)
        assertFalse(readChromeVisible)
        composeRule.onNodeWithTag("viewer_shortcut_host").performKeyInput {
            withKeyDown(Key.CtrlLeft) {
                pressKey(Key.F)
            }
        }
        composeRule.waitForIdle()
        assertTrue(showInlineSearch)
        assertTrue(readChromeVisible)

        // While inline search is active, PageDown must not hijack navigation
        composeRule.onNodeWithTag("viewer_shortcut_host").performKeyInput {
            pressKey(Key.PageDown)
        }
        composeRule.waitForIdle()
        assertEquals(1, currentPage)
    }

    @Test
    fun resolvesAltLeftAndAltRightJumpHistoryShortcuts() {
        assertEquals(
            ViewerKeyboardAction.JumpHistoryBack,
            resolveViewerKeyboardShortcut(
                key = Key.DirectionLeft,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = true,
                context = defaultContext,
            ),
        )
        assertEquals(
            ViewerKeyboardAction.JumpHistoryForward,
            resolveViewerKeyboardShortcut(
                key = Key.DirectionRight,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = true,
                context = defaultContext,
            ),
        )
        // Suppressed when text input is active, blocking modal is open, or extra modifiers are held
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.DirectionLeft,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = true,
                context = defaultContext.copy(isTextInputActive = true),
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.DirectionRight,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = true,
                context = defaultContext.copy(hasBlockingModalOpen = true),
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.DirectionLeft,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                isMetaPressed = false,
                isShiftPressed = false,
                isAltPressed = true,
                context = defaultContext,
            ),
        )
        assertNull(
            resolveViewerKeyboardShortcut(
                key = Key.DirectionRight,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = true,
                isAltPressed = true,
                context = defaultContext,
            ),
        )
    }
}
