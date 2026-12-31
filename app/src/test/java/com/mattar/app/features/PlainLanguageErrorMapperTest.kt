package com.mattar.app.features

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class PlainLanguageErrorMapperTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val bannedTechnicalTerms = listOf(
        "rust",
        "native engine",
        "camerax",
        "xref",
        "stacktrace",
        "exception",
        "dewarp",
        "bates",
        "aes",
    )

    @Test
    fun redactionErrorMessagesHideRawDiagnosticsAndTechnicalJargon() {
        val messages = listOf(
            PlainLanguageErrorMapper.mapRedactionEngineUnavailable(),
            PlainLanguageErrorMapper.mapRedactionFailure("Report.pdf", rawError = "Rust FFI panic at xref offset 0x42"),
            PlainLanguageErrorMapper.mapRedactionFailure("Report.pdf", throwable = SecurityException("AES key required")),
            PlainLanguageErrorMapper.mapRedactionFailure("Report.pdf", throwable = FileNotFoundException("/data/user/0/Report.pdf")),
            PlainLanguageErrorMapper.mapRedactionFailure("Report.pdf", throwable = OutOfMemoryError("bitmap alloc failed")),
            PlainLanguageErrorMapper.mapRedactionFailure("Report.pdf", throwable = IOException("corrupt xref table")),
            PlainLanguageErrorMapper.mapRedactionFailure("Report.pdf", throwable = IllegalStateException("internal JNI fault")),
        ).map { it.asString(context) }

        messages.forEach { message ->
            assertPlainLanguage(message)
            assertFalse("Raw diagnostic leaked in: $message", message.contains("0x42", ignoreCase = true))
            assertFalse("Raw diagnostic leaked in: $message", message.contains("/data/user/0", ignoreCase = true))
            assertFalse("Raw diagnostic leaked in: $message", message.contains("JNI", ignoreCase = true))
        }
    }

    @Test
    fun editorAndDecryptErrorMessagesArePlainLanguage() {
        val messages = listOf(
            PlainLanguageErrorMapper.mapEditorUnsupportedError(UnsupportedOperationException("Unsupported XFA stream")),
            PlainLanguageErrorMapper.mapDocumentReloadError(IOException("Corrupt trailer")),
            PlainLanguageErrorMapper.mapDecryptError("Invalid AES-256 user password"),
            PlainLanguageErrorMapper.mapDecryptError("ENOENT: no such file"),
            PlainLanguageErrorMapper.mapDecryptError("Corrupt PDF header"),
            PlainLanguageErrorMapper.mapDecryptError("Native decrypt error code -17"),
        ).map { it.asString(context) }

        messages.forEach { message ->
            assertPlainLanguage(message)
            assertFalse("Raw error code leaked in: $message", message.contains("-17"))
            assertFalse("Raw XFA diagnostic leaked in: $message", message.contains("XFA"))
        }
    }

    @Test
    fun cameraBindingAndFallbackMessagesHideRawCameraErrors() {
        val messages = listOf(
            PlainLanguageErrorMapper.mapCameraBindingError(SecurityException("android.permission.CAMERA denied")),
            PlainLanguageErrorMapper.mapCameraBindingError(IllegalStateException("CameraX hardware busy in use")),
            PlainLanguageErrorMapper.mapCameraBindingError(RuntimeException("SurfaceProvider bindToLifecycle failed")),
            PlainLanguageErrorMapper.mapCameraFallbackMessage(hasCameraError = true),
            PlainLanguageErrorMapper.mapCameraFallbackMessage(hasCameraError = false),
        ).map { it.asString(context) }

        messages.forEach { message ->
            assertPlainLanguage(message)
            assertFalse("Raw CameraX message leaked in: $message", message.contains("bindToLifecycle"))
            assertFalse("Raw permission constant leaked in: $message", message.contains("android.permission"))
        }
    }

    @Test
    fun sourceScan_blocksInternalJargonInUserFacingMessages() {
        val mainSrcDir = listOf(
            File("src/main/java"),
            File("app/src/main/java"),
        ).firstOrNull { it.isDirectory }
        requireNotNull(mainSrcDir) { "Could not locate app/src/main/java from ${File(".").absolutePath}" }

        val targetChecks = mapOf(
            "com/mattar/app/features/AppViewModel.kt" to listOf(
                "native Rust engine",
                "Bates numbering",
                "AES password protection",
                "Metadata updated",
                "Couldn't flatten PDF",
            ),
            "com/mattar/app/features/home/HomeScreen.kt" to listOf(
                "Select file to OCR",
                "run OCR",
            ),
            "com/mattar/app/features/create/CameraScannerSheet.kt" to listOf(
                "Searchable PDF (OCR)",
                "Dewarp skipped",
                "Camera unavailable: \$cameraError",
            ),
            "com/mattar/app/features/viewer/ViewerScreen.kt" to listOf(
                "paneTitle = \"Vector style\"",
            ),
            "com/mattar/app/features/viewer/PdfPageItem.kt" to listOf(
                "Vector shape.",
                "Selected vector shape.",
            ),
        )

        val violations = mutableListOf<String>()
        targetChecks.forEach { (relativePath, bannedStrings) ->
            val file = File(mainSrcDir, relativePath)
            assertTrue("Expected source file to exist: ${file.path}", file.isFile)
            val text = file.readText()
            bannedStrings.forEach { banned ->
                if (text.contains(banned)) {
                    violations += "$relativePath still contains banned string: \"$banned\""
                }
            }
        }

        assertTrue(
            "Found plain-language copy regressions:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun assertPlainLanguage(message: String) {
        assertTrue("Message should not be blank", message.isNotBlank())
        val lower = message.lowercase()
        bannedTechnicalTerms.forEach { term ->
            assertFalse("Message \"$message\" should not contain technical term \"$term\"", lower.contains(term))
        }
    }
}
