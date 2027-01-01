package com.mattar.app.features.viewer

import androidx.compose.runtime.Stable
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.model.EditorMode

/**
 * Action callbacks shared across [ViewerScreen] chrome, canvas, and sheet host composables.
 */
@Stable
internal class ViewerScreenActions(
    val jumpToPage: (Int) -> Unit,
    val jumpToPageWithHistory: (Int) -> Unit,
    private val enterModeImpl: (targetMode: EditorMode, preservedMarkupId: String?) -> Unit,
    private val applyModeTransitionImpl: (targetMode: EditorMode, preservedMarkupId: String?) -> Unit,
    val requestClose: () -> Unit,
    val requestCloseTab: (String) -> Unit,
    val requestExitEditMode: () -> Unit,
    private val performOrderedSaveImpl: (exitToReadMode: Boolean, closeAfterSave: Boolean, forceSaveEvenIfClean: Boolean) -> Unit,
    val commitNewTextDraftIfPresent: () -> Unit,
    val commitNewTextDraftIfPresentAwait: suspend () -> Boolean,
    private val flushActiveFormFieldAwaitImpl: suspend (clearSelection: Boolean) -> Boolean,
    private val placeNewTextDraftImpl: (
        pageIndex: Int,
        xPt: Float,
        yPt: Float,
        maxWidth: Float,
        formatting: TextFormattingState,
    ) -> Unit,
    val dirtyTabDocIds: () -> List<String>,
    val launchImagePicker: () -> Unit,
    val launchExport: (defaultFileName: String) -> Unit,
) {
    fun enterMode(
        targetMode: EditorMode,
        preservedMarkupId: String? = null,
    ) = enterModeImpl(targetMode, preservedMarkupId)

    fun applyModeTransition(
        targetMode: EditorMode,
        preservedMarkupId: String? = null,
    ) = applyModeTransitionImpl(targetMode, preservedMarkupId)

    fun performOrderedSave(
        exitToReadMode: Boolean,
        closeAfterSave: Boolean = false,
        forceSaveEvenIfClean: Boolean = false,
    ) = performOrderedSaveImpl(exitToReadMode, closeAfterSave, forceSaveEvenIfClean)

    suspend fun flushActiveFormFieldAwait(clearSelection: Boolean = true): Boolean =
        flushActiveFormFieldAwaitImpl(clearSelection)

    fun placeNewTextDraft(
        pageIndex: Int,
        xPt: Float,
        yPt: Float,
        maxWidth: Float = 260f,
        formatting: TextFormattingState = TextFormattingState(
            fontSize = 14f,
            color = 0xFF1A1A1E.toInt(),
            fontName = "Helvetica",
            lineSpacingScale = 1.25f,
        ),
    ) = placeNewTextDraftImpl(pageIndex, xPt, yPt, maxWidth, formatting)
}
