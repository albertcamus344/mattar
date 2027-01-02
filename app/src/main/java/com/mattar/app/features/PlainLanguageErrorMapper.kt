package com.mattar.app.features

import android.util.Log
import com.mattar.app.R
import com.mattar.app.features.viewer.ViewerErrorCode
import com.mattar.app.features.viewer.ViewerErrorMapper
import com.mattar.app.model.UiText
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

    fun mapRedactionEngineUnavailable(): UiText {
        logWarn("Redaction backend unavailable")
        return UiText.StringResource(R.string.error_redaction_engine_unavailable)
    }

    fun mapRedactionFailure(
        docName: String,
        rawError: String? = null,
        throwable: Throwable? = null,
    ): UiText {
        if (throwable != null) {
            logError("Redaction failed for $docName", throwable)
        } else {
            logWarn("Redaction failed for $docName: ${rawError.orEmpty()}")
        }
        val combined = listOfNotNull(rawError, throwable?.message)
            .joinToString(" ")
            .lowercase()
        val hasEncryptionSignal = combined.contains("password") ||
            combined.contains("encrypted") ||
            combined.contains("decrypt")
        val hasCorruptionSignal = combined.contains("corrupt") ||
            combined.contains("invalid pdf") ||
            combined.contains("xref")
        return when {
            hasEncryptionSignal ->
                UiText.StringResource(R.string.error_redaction_locked, docName)
            throwable is SecurityException ->
                UiText.StringResource(R.string.error_redaction_permission, docName)
            throwable is FileNotFoundException ||
                throwable is NoSuchFileException ||
                combined.contains("no such file") ||
                combined.contains("not found") ->
                UiText.StringResource(R.string.error_redaction_not_found, docName)
            throwable is OutOfMemoryError ->
                UiText.StringResource(R.string.error_redaction_too_large, docName)
            combined.contains("enospc") || combined.contains("no space") ->
                UiText.StringResource(R.string.error_redaction_storage_full, docName)
            hasCorruptionSignal ->
                UiText.StringResource(R.string.error_redaction_damaged, docName)
            throwable is IOException ->
                UiText.StringResource(R.string.error_redaction_storage_io, docName)
            else ->
                UiText.StringResource(R.string.error_redaction_generic, docName)
        }
    }

    fun mapEditorUnsupportedError(throwable: Throwable?): UiText {
        logWarn("Editor opened read-only due to unsupported document feature: ${throwable?.message.orEmpty()}")
        return UiText.StringResource(R.string.error_editor_read_only)
    }

    fun mapDocumentReloadError(throwable: Throwable?): UiText {
        if (throwable != null) {
            logError("Failed to reload document in editor", throwable)
        }
        return ViewerErrorMapper.mapThrowable(
            error = throwable,
            fallbackCode = ViewerErrorCode.DOCUMENT_UNAVAILABLE,
        ).message
    }

    fun mapOperationFailure(throwable: Throwable?): UiText {
        if (throwable != null) {
            logError("Tool operation failed", throwable)
        }
        return ViewerErrorMapper.mapThrowable(
            error = throwable,
            fallbackCode = ViewerErrorCode.DOCUMENT_UNAVAILABLE,
        ).message
    }

    fun mapDecryptError(rawMessage: String?): UiText {
        logWarn("PDF unlock error: ${rawMessage.orEmpty()}")
        val lower = rawMessage.orEmpty().lowercase()
        val isWrongPassword = lower.contains("wrong password") ||
            lower.contains("incorrect password") ||
            lower.contains("bad password") ||
            lower.contains("invalid password") ||
            lower.contains("incorrect")
        return when {
            isWrongPassword ->
                UiText.StringResource(R.string.error_decrypt_incorrect_password)
            lower.contains("not found") || lower.contains("no such file") ->
                UiText.StringResource(R.string.error_decrypt_file_not_found)
            lower.contains("corrupt") || lower.contains("invalid") || lower.contains("damaged") ->
                UiText.StringResource(R.string.error_decrypt_damaged)
            else ->
                UiText.StringResource(R.string.error_decrypt_generic)
        }
    }

    fun mapCameraBindingError(throwable: Throwable?): UiText {
        if (throwable != null) {
            logError("CameraX binding failed", throwable)
        }
        val lower = throwable?.message.orEmpty().lowercase()
        return when {
            lower.contains("permission") || throwable is SecurityException ->
                UiText.StringResource(R.string.error_camera_permission)
            lower.contains("disabled") ->
                UiText.StringResource(R.string.error_camera_unavailable)
            lower.contains("in use") || lower.contains("busy") ->
                UiText.StringResource(R.string.error_camera_busy)
            else ->
                UiText.StringResource(R.string.error_camera_start_failed)
        }
    }

    fun mapCameraFallbackMessage(hasCameraError: Boolean): UiText = if (hasCameraError) {
        UiText.StringResource(R.string.error_camera_start_failed)
    } else {
        UiText.StringResource(R.string.error_camera_unavailable)
    }

    fun mapCameraFallbackMessage(cameraError: UiText?): UiText = when (cameraError) {
        is UiText.StringResource -> cameraError
        null -> mapCameraFallbackMessage(hasCameraError = false)
        is UiText.DynamicString -> mapCameraFallbackMessage(hasCameraError = cameraError.value.isNotBlank())
        else -> mapCameraFallbackMessage(hasCameraError = true)
    }

    private fun logWarn(message: String) {
        runCatching { Log.w(TAG, message) }
    }

    private fun logError(message: String, throwable: Throwable) {
        runCatching { Log.e(TAG, message, throwable) }
    }
}
