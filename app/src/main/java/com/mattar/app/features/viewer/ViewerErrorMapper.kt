package com.mattar.app.features.viewer

import androidx.annotation.StringRes
import com.mattar.app.R
import com.mattar.app.model.UiText
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.NoSuchFileException

/** Typed failure codes for viewer, rendering, and live text editing flows. */
enum class ViewerErrorCode {
    LIVE_SESSION_CLOSED,
    LIVE_SESSION_UNAVAILABLE,
    LIVE_PREVIEW_COMPILER_UNAVAILABLE,
    LIVE_PREVIEW_BLOCK_UNAVAILABLE,
    LIVE_PREVIEW_RENDER_FAILED,
    LIVE_PREVIEW_NOT_READY,
    LIVE_LAYOUT_COLLISION,
    LIVE_EDIT_UNSUPPORTED_CHARACTER,
    LIVE_EDIT_COMPILE_FAILED,
    LIVE_EDIT_PAGE_NOT_OPEN,
    READ_ONLY_SCRIPT_EDIT,
    READ_ONLY_SCRIPT_MODIFY,
    UNSUPPORTED_SCRIPT_INPUT,
    UNSUPPORTED_SCRIPT_SAVE,
    UNSUPPORTED_SCRIPT_INSERT,
    DOCUMENT_OPEN_FAILED,
    DOCUMENT_UNAVAILABLE,
    PAGE_RENDER_FAILED,
    EDITING_UNAVAILABLE,
}

/** Direct recovery actions presented alongside viewer errors. */
enum class ViewerRecoveryAction(@param:StringRes val labelRes: Int) {
    RETRY_LIVE_PREVIEW(R.string.common_retry),
    EDIT_IN_SHEET(R.string.common_open_editor),
    RETRY_PAGE_RENDER(R.string.common_retry),
    RETRY_OPEN_DOCUMENT(R.string.common_try_again),
    GO_BACK(R.string.common_go_back),
    ;

    val label: UiText
        get() = UiText.StringResource(labelRes)
}

/** User-facing plain-language error copy and recovery actions. */
data class ViewerErrorPresentation(
    val code: ViewerErrorCode,
    val message: UiText,
    val actions: List<ViewerRecoveryAction> = emptyList(),
)

/**
 * Centralized error copy and recovery mapper for the PDF viewer and live text editor.
 *
 * Translates typed failure codes and raw exceptions into calm, plain-language guidance
 * without exposing internal engine, cryptography, or PDF specification terminology.
 */
object ViewerErrorMapper {
    fun map(
        code: ViewerErrorCode,
        scriptName: String? = null,
    ): ViewerErrorPresentation {
        val cleanScript = normalizeScriptLabel(scriptName)
        return when (code) {
            ViewerErrorCode.LIVE_SESSION_CLOSED -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_live_session_closed),
                actions = listOf(ViewerRecoveryAction.RETRY_LIVE_PREVIEW, ViewerRecoveryAction.EDIT_IN_SHEET),
            )
            ViewerErrorCode.LIVE_SESSION_UNAVAILABLE,
            ViewerErrorCode.LIVE_PREVIEW_COMPILER_UNAVAILABLE,
            ViewerErrorCode.LIVE_PREVIEW_BLOCK_UNAVAILABLE,
            -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_inline_editing_unavailable),
                actions = listOf(ViewerRecoveryAction.RETRY_LIVE_PREVIEW, ViewerRecoveryAction.EDIT_IN_SHEET),
            )
            ViewerErrorCode.LIVE_PREVIEW_RENDER_FAILED -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_live_preview_render_failed),
                actions = listOf(ViewerRecoveryAction.RETRY_LIVE_PREVIEW, ViewerRecoveryAction.EDIT_IN_SHEET),
            )
            ViewerErrorCode.LIVE_PREVIEW_NOT_READY -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_live_preview_not_ready),
                actions = listOf(ViewerRecoveryAction.RETRY_LIVE_PREVIEW, ViewerRecoveryAction.EDIT_IN_SHEET),
            )
            ViewerErrorCode.LIVE_LAYOUT_COLLISION -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_live_layout_collision),
            )
            ViewerErrorCode.LIVE_EDIT_UNSUPPORTED_CHARACTER -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_unsupported_character),
            )
            ViewerErrorCode.LIVE_EDIT_COMPILE_FAILED -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_compile_failed),
                actions = listOf(ViewerRecoveryAction.RETRY_LIVE_PREVIEW, ViewerRecoveryAction.EDIT_IN_SHEET),
            )
            ViewerErrorCode.LIVE_EDIT_PAGE_NOT_OPEN -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_page_not_open),
            )
            ViewerErrorCode.READ_ONLY_SCRIPT_EDIT -> ViewerErrorPresentation(
                code = code,
                message = if (cleanScript != null) {
                    UiText.StringResource(R.string.viewer_error_read_only_script_edit_named, cleanScript)
                } else {
                    UiText.StringResource(R.string.viewer_error_read_only_script_edit_generic)
                },
            )
            ViewerErrorCode.READ_ONLY_SCRIPT_MODIFY -> ViewerErrorPresentation(
                code = code,
                message = if (cleanScript != null) {
                    UiText.StringResource(R.string.viewer_error_read_only_script_modify_named, cleanScript)
                } else {
                    UiText.StringResource(R.string.viewer_error_read_only_script_modify_generic)
                },
            )
            ViewerErrorCode.UNSUPPORTED_SCRIPT_INPUT -> ViewerErrorPresentation(
                code = code,
                message = if (cleanScript != null) {
                    UiText.StringResource(R.string.viewer_error_unsupported_script_input_named, cleanScript)
                } else {
                    UiText.StringResource(R.string.viewer_error_unsupported_script_input_generic)
                },
            )
            ViewerErrorCode.UNSUPPORTED_SCRIPT_SAVE -> ViewerErrorPresentation(
                code = code,
                message = if (cleanScript != null) {
                    UiText.StringResource(R.string.viewer_error_unsupported_script_save_named, cleanScript)
                } else {
                    UiText.StringResource(R.string.viewer_error_unsupported_script_save_generic)
                },
            )
            ViewerErrorCode.UNSUPPORTED_SCRIPT_INSERT -> ViewerErrorPresentation(
                code = code,
                message = if (cleanScript != null) {
                    UiText.StringResource(R.string.viewer_error_unsupported_script_insert_named, cleanScript)
                } else {
                    UiText.StringResource(R.string.viewer_error_unsupported_script_insert_generic)
                },
            )
            ViewerErrorCode.DOCUMENT_OPEN_FAILED -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_document_open_failed),
                actions = listOf(ViewerRecoveryAction.RETRY_OPEN_DOCUMENT, ViewerRecoveryAction.GO_BACK),
            )
            ViewerErrorCode.DOCUMENT_UNAVAILABLE -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_document_unavailable),
                actions = listOf(ViewerRecoveryAction.RETRY_OPEN_DOCUMENT, ViewerRecoveryAction.GO_BACK),
            )
            ViewerErrorCode.PAGE_RENDER_FAILED -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_page_render_failed),
                actions = listOf(ViewerRecoveryAction.RETRY_PAGE_RENDER),
            )
            ViewerErrorCode.EDITING_UNAVAILABLE -> ViewerErrorPresentation(
                code = code,
                message = UiText.StringResource(R.string.viewer_error_editing_unavailable),
            )
        }
    }

    fun mapThrowable(
        error: Throwable?,
        fallbackCode: ViewerErrorCode = ViewerErrorCode.DOCUMENT_OPEN_FAILED,
    ): ViewerErrorPresentation {
        val raw = error?.message?.lowercase().orEmpty()
        val hasEncryptionSignal = raw.contains("password") ||
            raw.contains("encrypted") ||
            raw.contains("decrypt")
        val hasCorruptionSignal = raw.contains("invalid pdf") ||
            raw.contains("corrupt") ||
            raw.contains("xref") ||
            raw.contains("trailer") ||
            raw.contains("eof")
        val message = when {
            hasEncryptionSignal ->
                UiText.StringResource(R.string.viewer_error_password_protected)
            error is SecurityException ->
                UiText.StringResource(R.string.viewer_error_permission_denied)
            error is FileNotFoundException ||
                error is NoSuchFileException ||
                raw.contains("no such file") ||
                raw.contains("not found") ||
                raw.contains("enoent") ->
                UiText.StringResource(R.string.viewer_error_file_not_found)
            error is OutOfMemoryError ->
                UiText.StringResource(R.string.viewer_error_document_too_large)
            raw.contains("enospc") || raw.contains("no space") ->
                UiText.StringResource(R.string.viewer_error_storage_full)
            hasCorruptionSignal ->
                UiText.StringResource(R.string.viewer_error_document_damaged)
            error is IOException ->
                UiText.StringResource(R.string.viewer_error_storage_io)
            else -> map(fallbackCode).message
        }
        return ViewerErrorPresentation(
            code = fallbackCode,
            message = message,
            actions = listOf(ViewerRecoveryAction.RETRY_OPEN_DOCUMENT, ViewerRecoveryAction.GO_BACK),
        )
    }

    /**
     * Ensures any raw message surfaced in the viewer banner or alert channel is free of
     * internal engine jargon.
     */
    fun sanitizeForDisplay(rawMessage: String): UiText {
        val trimmed = rawMessage.trim()
        if (trimmed.isEmpty()) return map(ViewerErrorCode.LIVE_EDIT_COMPILE_FAILED).message
        val lower = trimmed.lowercase()
        return when {
            lower.contains("native rust") ->
                map(ViewerErrorCode.LIVE_PREVIEW_BLOCK_UNAVAILABLE).message
            lower.contains("downward expansion") ->
                map(ViewerErrorCode.LIVE_LAYOUT_COLLISION).message
            lower.contains("complex-script") ->
                map(ViewerErrorCode.READ_ONLY_SCRIPT_EDIT).message
            else -> UiText.DynamicString(trimmed)
        }
    }

    internal fun normalizeScriptLabel(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.equals("complex-script", ignoreCase = true)) return null
        val cleaned = trimmed.removeSuffix("-script").removeSuffix(" script").trim()
        return cleaned.takeIf { it.isNotEmpty() && !it.equals("complex", ignoreCase = true) }
    }
}
