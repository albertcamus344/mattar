package com.mattar.app.features.viewer

import androidx.compose.runtime.Stable
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.model.EditorMode

internal sealed interface ViewerAnnotationSelection {
    val id: String

    data class Markup(override val id: String) : ViewerAnnotationSelection

    data class Ink(override val id: String) : ViewerAnnotationSelection

    data class Shape(override val id: String) : ViewerAnnotationSelection

    data class Stamp(override val id: String) : ViewerAnnotationSelection

    data class FreeText(override val id: String) : ViewerAnnotationSelection
}

/**
 * Action callbacks shared across [ViewerScreen] chrome, canvas, and sheet host composables.
 */
@Stable
internal class ViewerScreenActions(
    val jumpToPage: (Int) -> Unit,
    val jumpToPageWithHistory: (Int) -> Unit,
    private val enterModeImpl: (targetMode: EditorMode, preservedSelection: ViewerAnnotationSelection?) -> Unit,
    private val applyModeTransitionImpl: (targetMode: EditorMode, preservedSelection: ViewerAnnotationSelection?) -> Unit,
    val requestClose: () -> Unit,
    val requestCloseTab: (String) -> Unit,
    val requestExitEditMode: () -> Unit,
    private val performOrderedSaveImpl: (exitToReadMode: Boolean, closeAfterSave: Boolean, forceSaveEvenIfClean: Boolean) -> Unit,
    val commitNewTextDraftIfPresent: () -> Unit,
    val commitNewTextDraftIfPresentAwait: suspend () -> Boolean,
    val commitPendingFormMarkDraftIfPresent: () -> Unit = {},
    val commitPendingFormMarkDraftIfPresentAwait: suspend () -> Boolean = { true },
    private val flushActiveFormFieldAwaitImpl: suspend (clearSelection: Boolean) -> Boolean,
    val flushPendingEditsAwait: suspend () -> Boolean,
    val commitAndSavePendingEditsAwait: suspend () -> Boolean,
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
        preservedSelection: ViewerAnnotationSelection? = null,
    ) = enterModeImpl(targetMode, preservedSelection)

    fun applyModeTransition(
        targetMode: EditorMode,
        preservedSelection: ViewerAnnotationSelection? = null,
    ) = applyModeTransitionImpl(targetMode, preservedSelection)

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
