package com.mattar.app.features

import android.util.Log
import com.mattar.app.features.viewer.ViewerErrorCode
import com.mattar.app.features.viewer.ViewerErrorMapper
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.NoSuchFileException

/**
 * Shared plain-language error mapper for runtime operations across redaction, document unlocking,
 * editor open/reload flows, and CameraX scanner binding.
 *
 * Raw exception messages and engine diagnostics are recorded only to system logs and never
 * interpolated into user-facing snackbars, dialogs, or fallback screens.
 */
object PlainLanguageErrorMapper {
    private const val TAG = "MattarErrors"

    fun mapRedactionEngineUnavailable(): String {
        logWarn("Redaction backend unavailable")
        return "Permanent redaction isn't available right now. Restart or update the app and try again."
    }

    fun mapRedactionFailure(
        docName: String,
        rawError: String? = null,
        throwable: Throwable? = null,
    ): String {
        if (throwable != null) {
            logError("Redaction failed for $docName", throwable)
        } else {
            logWarn("Redaction failed for $docName: ${rawError.orEmpty()}")
        }
        val combined = listOfNotNull(rawError, throwable?.message)
            .joinToString(" ")
            .lowercase()
        return when {
            throwable is SecurityException ||
                combined.contains("password") ||
                combined.contains("encrypted") ||
                combined.contains("decrypt") ->
                "Unlock $docName before redacting. No changes were saved."
            throwable is FileNotFoundException ||
                throwable is NoSuchFileException ||
                combined.contains("no such file") ||
                combined.contains("not found") ->
                "Couldn't find $docName. No changes were saved."
            throwable is OutOfMemoryError ->
                "$docName is too large to redact right now. Close other apps and try again. No changes were saved."
            throwable is IOException ||
                combined.contains("corrupt") ||
                combined.contains("invalid pdf") ||
                combined.contains("xref") ->
                "Couldn't read $docName for redaction because the file appears damaged. No changes were saved."
            else ->
                "Couldn't redact $docName right now. No changes were saved."
        }
    }

    fun mapEditorUnsupportedError(throwable: Throwable?): String {
        logWarn("Editor opened read-only due to unsupported document feature: ${throwable?.message.orEmpty()}")
        return "This PDF is read-only in the editor."
    }

    fun mapDocumentReloadError(throwable: Throwable?): String {
        if (throwable != null) {
            logError("Failed to reload document in editor", throwable)
        }
        return ViewerErrorMapper.mapThrowable(
            error = throwable,
            fallbackCode = ViewerErrorCode.DOCUMENT_UNAVAILABLE,
        ).message
    }

    fun mapDecryptError(rawMessage: String?): String {
        logWarn("PDF unlock error: ${rawMessage.orEmpty()}")
        val lower = rawMessage.orEmpty().lowercase()
        return when {
            lower.contains("password") || lower.contains("incorrect") ->
                "Incorrect password. Please try again."
            lower.contains("not found") || lower.contains("no such file") ->
                "This file couldn't be found. It may have been moved or deleted."
            lower.contains("corrupt") || lower.contains("invalid") || lower.contains("damaged") ->
                "This PDF appears to be damaged or unreadable."
            else ->
                "Couldn't unlock this PDF right now. Please try again."
        }
    }

    fun mapCameraBindingError(throwable: Throwable?): String {
        if (throwable != null) {
            logError("CameraX binding failed", throwable)
        }
        val lower = throwable?.message.orEmpty().lowercase()
        return when {
            lower.contains("permission") || throwable is SecurityException ->
                "Allow camera access to scan documents, or import photos from your gallery."
            lower.contains("in use") || lower.contains("busy") || lower.contains("disabled") ->
                "The camera is busy. Close other camera apps and try again, or import photos from your gallery."
            else ->
                "Couldn't start the camera. Try again or import photos from your gallery."
        }
    }

    fun mapCameraFallbackMessage(hasCameraError: Boolean): String = if (hasCameraError) {
        "Couldn't start the camera. Try again or import photos from your gallery."
    } else {
        "The camera isn't available right now. Try again or import photos from your gallery."
    }

    private fun logWarn(message: String) {
        runCatching { Log.w(TAG, message) }
    }

    private fun logError(message: String, throwable: Throwable) {
        runCatching { Log.e(TAG, message, throwable) }
    }
}
