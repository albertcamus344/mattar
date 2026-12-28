package com.mattar.app.features.viewer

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
enum class ViewerRecoveryAction(val label: String) {
    RETRY_LIVE_PREVIEW("Retry"),
    EDIT_IN_SHEET("Open editor"),
    RETRY_PAGE_RENDER("Retry"),
    RETRY_OPEN_DOCUMENT("Try again"),
    GO_BACK("Go back"),
}

/** User-facing plain-language error copy and recovery actions. */
data class ViewerErrorPresentation(
    val code: ViewerErrorCode,
    val message: String,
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
                message = "Tap the text again to keep editing.",
                actions = listOf(ViewerRecoveryAction.RETRY_LIVE_PREVIEW, ViewerRecoveryAction.EDIT_IN_SHEET),
            )
            ViewerErrorCode.LIVE_SESSION_UNAVAILABLE,
            ViewerErrorCode.LIVE_PREVIEW_COMPILER_UNAVAILABLE,
            ViewerErrorCode.LIVE_PREVIEW_BLOCK_UNAVAILABLE,
            -> ViewerErrorPresentation(
                code = code,
                message = "Inline editing isn't available for this text.",
                actions = listOf(ViewerRecoveryAction.RETRY_LIVE_PREVIEW, ViewerRecoveryAction.EDIT_IN_SHEET),
            )
            ViewerErrorCode.LIVE_PREVIEW_RENDER_FAILED -> ViewerErrorPresentation(
                code = code,
                message = "Couldn't show your changes here.",
                actions = listOf(ViewerRecoveryAction.RETRY_LIVE_PREVIEW, ViewerRecoveryAction.EDIT_IN_SHEET),
            )
            ViewerErrorCode.LIVE_PREVIEW_NOT_READY -> ViewerErrorPresentation(
                code = code,
                message = "Still getting ready to edit. Try again in a moment.",
                actions = listOf(ViewerRecoveryAction.RETRY_LIVE_PREVIEW, ViewerRecoveryAction.EDIT_IN_SHEET),
            )
            ViewerErrorCode.LIVE_LAYOUT_COLLISION -> ViewerErrorPresentation(
                code = code,
                message = "Text doesn't fit here without overlapping content below. Shorten it to save.",
            )
            ViewerErrorCode.LIVE_EDIT_UNSUPPORTED_CHARACTER -> ViewerErrorPresentation(
                code = code,
                message = "This character isn't supported by the current font.",
            )
            ViewerErrorCode.LIVE_EDIT_COMPILE_FAILED -> ViewerErrorPresentation(
                code = code,
                message = "Couldn't update this text.",
                actions = listOf(ViewerRecoveryAction.RETRY_LIVE_PREVIEW, ViewerRecoveryAction.EDIT_IN_SHEET),
            )
            ViewerErrorCode.LIVE_EDIT_PAGE_NOT_OPEN -> ViewerErrorPresentation(
                code = code,
                message = "Scroll back to the edited page to finish saving your changes.",
            )
            ViewerErrorCode.READ_ONLY_SCRIPT_EDIT -> ViewerErrorPresentation(
                code = code,
                message = if (cleanScript != null) {
                    "$cleanScript text can't be edited yet. You can still select and copy it."
                } else {
                    "This text can't be edited yet. You can still select and copy it."
                },
            )
            ViewerErrorCode.READ_ONLY_SCRIPT_MODIFY -> ViewerErrorPresentation(
                code = code,
                message = if (cleanScript != null) {
                    "$cleanScript text is read-only."
                } else {
                    "This text is read-only."
                },
            )
            ViewerErrorCode.UNSUPPORTED_SCRIPT_INPUT -> ViewerErrorPresentation(
                code = code,
                message = if (cleanScript != null) {
                    "$cleanScript characters aren't supported for PDF editing yet."
                } else {
                    "These characters aren't supported for PDF editing yet."
                },
            )
            ViewerErrorCode.UNSUPPORTED_SCRIPT_SAVE -> ViewerErrorPresentation(
                code = code,
                message = if (cleanScript != null) {
                    "$cleanScript text can't be saved yet."
                } else {
                    "This text can't be saved yet."
                },
            )
            ViewerErrorCode.UNSUPPORTED_SCRIPT_INSERT -> ViewerErrorPresentation(
                code = code,
                message = if (cleanScript != null) {
                    "$cleanScript text can't be inserted yet."
                } else {
                    "This text can't be inserted yet."
                },
            )
            ViewerErrorCode.DOCUMENT_OPEN_FAILED -> ViewerErrorPresentation(
                code = code,
                message = "We couldn't open this PDF right now. Try again in a moment.",
                actions = listOf(ViewerRecoveryAction.RETRY_OPEN_DOCUMENT, ViewerRecoveryAction.GO_BACK),
            )
            ViewerErrorCode.DOCUMENT_UNAVAILABLE -> ViewerErrorPresentation(
                code = code,
                message = "This document couldn't be loaded. Try opening it again.",
                actions = listOf(ViewerRecoveryAction.RETRY_OPEN_DOCUMENT, ViewerRecoveryAction.GO_BACK),
            )
            ViewerErrorCode.PAGE_RENDER_FAILED -> ViewerErrorPresentation(
                code = code,
                message = "Couldn't display this page.",
                actions = listOf(ViewerRecoveryAction.RETRY_PAGE_RENDER),
            )
            ViewerErrorCode.EDITING_UNAVAILABLE -> ViewerErrorPresentation(
                code = code,
                message = "Text editing isn't available for this document right now.",
            )
        }
    }

    fun mapThrowable(
        error: Throwable?,
        fallbackCode: ViewerErrorCode = ViewerErrorCode.DOCUMENT_OPEN_FAILED,
    ): ViewerErrorPresentation {
        val raw = error?.message?.lowercase().orEmpty()
        val message = when {
            error is SecurityException ||
                raw.contains("password") ||
                raw.contains("encrypted") ||
                raw.contains("decrypt") ->
                "This PDF is password-protected or can't be opened right now."
            error is FileNotFoundException ||
                error is NoSuchFileException ||
                raw.contains("no such file") ||
                raw.contains("not found") ||
                raw.contains("enoent") ->
                "This file couldn't be found. It may have been moved or deleted."
            error is OutOfMemoryError ->
                "This PDF is too large to open right now. Close other apps and try again."
            error is IOException ||
                raw.contains("invalid pdf") ||
                raw.contains("corrupt") ||
                raw.contains("xref") ||
                raw.contains("trailer") ||
                raw.contains("eof") ->
                "This PDF appears to be damaged or unreadable."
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
    fun sanitizeForDisplay(rawMessage: String): String {
        val trimmed = rawMessage.trim()
        if (trimmed.isEmpty()) return map(ViewerErrorCode.LIVE_EDIT_COMPILE_FAILED).message
        val lower = trimmed.lowercase()
        return when {
            lower.contains("native rust") || lower.contains("live preview compiler") ->
                map(ViewerErrorCode.LIVE_PREVIEW_BLOCK_UNAVAILABLE).message
            lower.contains("downward expansion") ->
                map(ViewerErrorCode.LIVE_LAYOUT_COLLISION).message
            lower.contains("complex-script") ->
                trimmed.replace(Regex("complex-script", RegexOption.IGNORE_CASE), "This")
            lower.contains("working copy") ->
                map(ViewerErrorCode.DOCUMENT_UNAVAILABLE).message
            else -> trimmed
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
