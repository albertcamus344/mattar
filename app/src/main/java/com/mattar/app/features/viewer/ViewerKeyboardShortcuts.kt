package com.mattar.app.features.viewer

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

internal enum class ViewerKeyboardAction {
    OpenSearch,
    CloseSearch,
    Save,
    Undo,
    Redo,
    ZoomIn,
    ZoomOut,
    ResetZoom,
    PreviousPage,
    NextPage,
    FirstPage,
    LastPage,
    NextTab,
    PreviousTab,
    CloseTab,
    JumpHistoryBack,
    JumpHistoryForward,
}

internal data class ViewerKeyboardShortcutContext(
    val isTextInputActive: Boolean = false,
    val hasBlockingModalOpen: Boolean = false,
    val isReflowMode: Boolean = false,
    val isInlineSearchOpen: Boolean = false,
    val hasAnyUnsavedChanges: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val pageCount: Int = 0,
    val openTabCount: Int = 0,
)

internal fun resolveViewerKeyboardShortcut(
    event: KeyEvent,
    context: ViewerKeyboardShortcutContext,
): ViewerKeyboardAction? = resolveViewerKeyboardShortcut(
    key = event.key,
    type = event.type,
    isCtrlPressed = event.isCtrlPressed,
    isMetaPressed = event.isMetaPressed,
    isShiftPressed = event.isShiftPressed,
    isAltPressed = event.isAltPressed,
    context = context,
)

internal fun resolveViewerKeyboardShortcut(
    key: Key,
    type: KeyEventType,
    isCtrlPressed: Boolean,
    isMetaPressed: Boolean,
    isShiftPressed: Boolean,
    isAltPressed: Boolean,
    context: ViewerKeyboardShortcutContext,
): ViewerKeyboardAction? {
    if (type != KeyEventType.KeyDown) return null
    if (context.hasBlockingModalOpen) return null
    if (isAltPressed) {
        if (isCtrlPressed || isMetaPressed || isShiftPressed || context.isTextInputActive) {
            return null
        }
        return when (key) {
            Key.DirectionLeft -> ViewerKeyboardAction.JumpHistoryBack
            Key.DirectionRight -> ViewerKeyboardAction.JumpHistoryForward
            else -> null
        }
    }

    val hasPrimaryModifier = isCtrlPressed || isMetaPressed
    if (hasPrimaryModifier) {
        return when (key) {
            Key.F -> if (!isShiftPressed) ViewerKeyboardAction.OpenSearch else null
            Key.S -> if (!isShiftPressed && context.hasAnyUnsavedChanges) ViewerKeyboardAction.Save else null
            Key.W -> if (!isShiftPressed && !context.isTextInputActive) ViewerKeyboardAction.CloseTab else null
            Key.Tab -> if (isCtrlPressed && !isMetaPressed && context.openTabCount >= 2) {
                if (isShiftPressed) ViewerKeyboardAction.PreviousTab else ViewerKeyboardAction.NextTab
            } else {
                null
            }
            Key.Z -> when {
                context.isTextInputActive -> null
                isShiftPressed -> if (context.canRedo) ViewerKeyboardAction.Redo else null
                else -> if (context.canUndo) ViewerKeyboardAction.Undo else null
            }
            Key.Y -> if (!isShiftPressed && !context.isTextInputActive && context.canRedo) {
                ViewerKeyboardAction.Redo
            } else {
                null
            }
            Key.Equals, Key.Plus, Key.NumPadAdd -> if (!context.isTextInputActive && !context.isReflowMode) {
                ViewerKeyboardAction.ZoomIn
            } else {
                null
            }
            Key.Minus, Key.NumPadSubtract -> if (!isShiftPressed && !context.isTextInputActive && !context.isReflowMode) {
                ViewerKeyboardAction.ZoomOut
            } else {
                null
            }
            Key.Zero, Key.NumPad0 -> if (!isShiftPressed && !context.isTextInputActive && !context.isReflowMode) {
                ViewerKeyboardAction.ResetZoom
            } else {
                null
            }
            else -> null
        }
    }

    if (isShiftPressed) return null

    return when (key) {
        Key.Escape -> if (context.isInlineSearchOpen) ViewerKeyboardAction.CloseSearch else null
        Key.PageUp -> if (!context.isTextInputActive && context.pageCount > 0) {
            ViewerKeyboardAction.PreviousPage
        } else {
            null
        }
        Key.PageDown -> if (!context.isTextInputActive && context.pageCount > 0) {
            ViewerKeyboardAction.NextPage
        } else {
            null
        }
        Key.MoveHome -> if (!context.isTextInputActive && context.pageCount > 0) {
            ViewerKeyboardAction.FirstPage
        } else {
            null
        }
        Key.MoveEnd -> if (!context.isTextInputActive && context.pageCount > 0) {
            ViewerKeyboardAction.LastPage
        } else {
            null
        }
        else -> null
    }
}

internal fun resolveShortcutTargetPage(
    currentPage: Int,
    pageCount: Int,
    delta: Int,
): Int? {
    if (pageCount <= 0) return null
    return (currentPage + delta).coerceIn(0, pageCount - 1)
}

internal fun resolveAdjacentTabDocId(
    tabDocIds: List<String>,
    activeDocId: String,
    delta: Int,
): String? {
    if (tabDocIds.size < 2) return null
    val currentIndex = tabDocIds.indexOf(activeDocId)
    if (currentIndex < 0) return tabDocIds.firstOrNull { it != activeDocId }
    val targetIndex = Math.floorMod(currentIndex + delta, tabDocIds.size)
    return tabDocIds[targetIndex].takeIf { it != activeDocId }
}

internal fun Modifier.viewerKeyboardShortcuts(
    contextProvider: () -> ViewerKeyboardShortcutContext,
    onAction: (ViewerKeyboardAction) -> Unit,
): Modifier = onPreviewKeyEvent { event ->
    val action = resolveViewerKeyboardShortcut(event = event, context = contextProvider())
        ?: return@onPreviewKeyEvent false
    onAction(action)
    true
}
