package com.mattar.app.features

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.UiText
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
    fun mapCameraFallbackMessage_preservesMappedStringResourceAndSanitizesDynamicErrors() {
        val busy = PlainLanguageErrorMapper.mapCameraBindingError(
            IllegalStateException("Camera hardware busy in use"),
        )
        assertTrue(
            "Expected busy camera mapping to be preserved directly",
            PlainLanguageErrorMapper.mapCameraFallbackMessage(busy) == busy,
        )

        val unavailable = PlainLanguageErrorMapper.mapCameraBindingError(
            IllegalStateException("Camera disabled by device policy"),
        )
        assertTrue(
            "Expected unavailable camera mapping to be preserved directly",
            PlainLanguageErrorMapper.mapCameraFallbackMessage(unavailable) == unavailable,
        )

        val permission = PlainLanguageErrorMapper.mapCameraBindingError(
            SecurityException("android.permission.CAMERA denied"),
        )
        assertTrue(
            "Expected permission camera mapping to be preserved directly",
            PlainLanguageErrorMapper.mapCameraFallbackMessage(permission) == permission,
        )

        val nullFallback = PlainLanguageErrorMapper.mapCameraFallbackMessage(cameraError = null)
        assertTrue(
            "Null cameraError must fall back to error_camera_unavailable",
            nullFallback == PlainLanguageErrorMapper.mapCameraFallbackMessage(hasCameraError = false),
        )

        val blankFallback = PlainLanguageErrorMapper.mapCameraFallbackMessage(UiText.DynamicString("   "))
        assertTrue(
            "Blank dynamic cameraError must fall back to error_camera_unavailable",
            blankFallback == PlainLanguageErrorMapper.mapCameraFallbackMessage(hasCameraError = false),
        )

        val dynamicFallback = PlainLanguageErrorMapper.mapCameraFallbackMessage(
            UiText.DynamicString("CameraX bindToLifecycle raw failure"),
        )
        assertTrue(
            "Non-blank dynamic cameraError must map to generic start failure without leaking raw text",
            dynamicFallback == PlainLanguageErrorMapper.mapCameraFallbackMessage(hasCameraError = true),
        )
        assertFalse(
            "Raw dynamic error text must not leak",
            dynamicFallback.asString(context).contains("bindToLifecycle"),
        )
    }

    @Test
    fun narrowedErrorMappers_distinguishPermissionStoragePasswordAndCameraDisabled() {
        val redactionPerm = PlainLanguageErrorMapper.mapRedactionFailure(
            "Report.pdf",
            throwable = SecurityException("Permission Denial on URI"),
        ).asString(context)
        assertTrue("Expected permission error, got: $redactionPerm", redactionPerm.contains("permission", ignoreCase = true))
        assertFalse("Generic SecurityException must not claim locked/protected", redactionPerm.contains("password", ignoreCase = true))

        val redactionEnospc = PlainLanguageErrorMapper.mapRedactionFailure(
            "Report.pdf",
            throwable = IOException("write failed: ENOSPC (No space left on device)"),
        ).asString(context)
        assertTrue("Expected storage full message, got: $redactionEnospc", redactionEnospc.contains("storage", ignoreCase = true))
        assertFalse("ENOSPC must not claim damaged PDF", redactionEnospc.contains("damaged", ignoreCase = true))

        val redactionIo = PlainLanguageErrorMapper.mapRedactionFailure(
            "Report.pdf",
            throwable = IOException("I/O read error on external SD"),
        ).asString(context)
        assertFalse("Generic IOException must not claim damaged PDF: $redactionIo", redactionIo.contains("damaged", ignoreCase = true))

        val wrongPass = PlainLanguageErrorMapper.mapDecryptError("Wrong password supplied").asString(context)
        val nonWrongPass = PlainLanguageErrorMapper.mapDecryptError("Password dictionary metadata unsupported").asString(context)
        assertTrue("Expected wrong-password hint, got: $wrongPass", wrongPass.contains("password", ignoreCase = true))
        assertFalse(
            "Non-wrong-password error containing 'password' should not claim incorrect password: $nonWrongPass",
            nonWrongPass.contains("incorrect", ignoreCase = true) || nonWrongPass.contains("wrong", ignoreCase = true),
        )

        val disabledCamera = PlainLanguageErrorMapper.mapCameraBindingError(
            IllegalStateException("Camera disabled by device policy"),
        ).asString(context)
        val busyCamera = PlainLanguageErrorMapper.mapCameraBindingError(
            IllegalStateException("Camera hardware busy in use"),
        ).asString(context)
        assertFalse(
            "Disabled camera must map to unavailable rather than busy: $disabledCamera",
            disabledCamera == busyCamera,
        )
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

    @Test
    fun stringsXml_enforcesConciseToneEllipsisAndNoRoboticFiller() {
        val stringsFile = listOf(
            File("src/main/res/values/strings.xml"),
            File("app/src/main/res/values/strings.xml"),
        ).firstOrNull { it.isFile }
        requireNotNull(stringsFile) { "Could not locate strings.xml from ${File(".").absolutePath}" }

        val xmlText = stringsFile.readText()
        val bannedPatterns = listOf(
            "Please try again",
            "Please enter",
            "Please check",
            "We couldn't",
            "We couldn\\'t",
            "Could not ",
            "tools:ignore=\"TypographyEllipsis\"",
        )
        val violations = mutableListOf<String>()
        bannedPatterns.forEach { banned ->
            if (xmlText.contains(banned)) {
                violations += "strings.xml still contains banned pattern: \"$banned\""
            }
        }
        val stringEntryRegex = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""")
        stringEntryRegex.findAll(xmlText).forEach { match ->
            val name = match.groupValues[1]
            val body = match.groupValues[2]
            if (body.contains("...")) {
                violations += "strings.xml entry \"$name\" uses ASCII '...' instead of Unicode '…': $body"
            }
            if (body.contains("—") && (name.startsWith("vm_") || name.startsWith("viewer_") || name.startsWith("tools_"))) {
                violations += "strings.xml entry \"$name\" uses an em-dash in UI feedback copy: $body"
            }
        }

        assertTrue(
            "Found microcopy normalization regressions:\n${violations.joinToString("\n")}",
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
