package com.mattar.app.features.viewer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.viewport.DefaultContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.LiveCommitAttempt
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.formatDisplayFontName
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ViewerErrorMapperTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val forbiddenTerms = listOf(
        "rust",
        "working copy",
        "complex-script",
        "aes-128",
        "aes-256",
        "acroform",
    )

    @Test
    fun allErrorCodes_producePlainLanguageWithoutForbiddenJargon() {
        for (code in ViewerErrorCode.entries) {
            val presentation = ViewerErrorMapper.map(code)
            val resolved = presentation.message.asString(context)
            assertTrue("Message for $code must not be blank", resolved.isNotBlank())
            val lower = resolved.lowercase()
            for (term in forbiddenTerms) {
                assertFalse(
                    "Message for $code should not contain '$term': $resolved",
                    lower.contains(term),
                )
            }
        }
    }

    @Test
    fun readOnlyScriptMapping_normalizesComplexScriptAndScriptSuffixes() {
        assertEquals(
            "This text can't be edited yet. You can still select and copy it.",
            ViewerErrorMapper.map(ViewerErrorCode.READ_ONLY_SCRIPT_EDIT, "Complex-script").message.asString(context),
        )
        assertEquals(
            "Arabic text can't be edited yet. You can still select and copy it.",
            ViewerErrorMapper.map(ViewerErrorCode.READ_ONLY_SCRIPT_EDIT, "Arabic-script").message.asString(context),
        )
        assertEquals(
            "This text is read-only.",
            ViewerErrorMapper.map(ViewerErrorCode.READ_ONLY_SCRIPT_MODIFY, null).message.asString(context),
        )
        assertEquals(
            "Hebrew text is read-only.",
            ViewerErrorMapper.map(ViewerErrorCode.READ_ONLY_SCRIPT_MODIFY, "Hebrew").message.asString(context),
        )
    }

    @Test
    fun mapThrowable_convertsRawExceptionsToPlainLanguageWithRetryAction() {
        val cases = listOf(
            SecurityException("Encrypted PDF: AES-256 password required") to "password-protected",
            FileNotFoundException("/data/user/0/com.mattar.app/files/missing.pdf") to "couldn't be found",
            OutOfMemoryError("Failed to allocate 512MB") to "too large",
            IOException("Invalid PDF header / missing xref") to "damaged or unreadable",
            IllegalStateException("Native Rust bridge panic") to "couldn't open this PDF",
        )
        for ((throwable, expectedFragment) in cases) {
            val presentation = ViewerErrorMapper.mapThrowable(throwable)
            val resolved = presentation.message.asString(context)
            assertTrue(
                "Expected '$resolved' to contain '$expectedFragment'",
                resolved.lowercase().contains(expectedFragment.lowercase()),
            )
            assertTrue(
                "Document open error must offer Try again",
                ViewerRecoveryAction.RETRY_OPEN_DOCUMENT in presentation.actions,
            )
            assertTrue(
                "Document open error must offer Go back",
                ViewerRecoveryAction.GO_BACK in presentation.actions,
            )
            val lower = resolved.lowercase()
            for (term in forbiddenTerms) {
                assertFalse("Mapped throwable should not contain '$term'", lower.contains(term))
            }
        }
    }

    @Test
    fun previewUnavailableCodes_offerRetryAndEditInSheetRecoveryActions() {
        val codes = listOf(
            ViewerErrorCode.LIVE_SESSION_UNAVAILABLE,
            ViewerErrorCode.LIVE_PREVIEW_COMPILER_UNAVAILABLE,
            ViewerErrorCode.LIVE_PREVIEW_BLOCK_UNAVAILABLE,
            ViewerErrorCode.LIVE_PREVIEW_RENDER_FAILED,
        )
        for (code in codes) {
            val presentation = ViewerErrorMapper.map(code)
            assertEquals(
                listOf(ViewerRecoveryAction.RETRY_LIVE_PREVIEW, ViewerRecoveryAction.EDIT_IN_SHEET),
                presentation.actions,
            )
        }
    }

    @Test
    fun formatDisplayFontName_stripsSubsetPrefixAndPreservesCleanNames() {
        assertEquals("Helvetica-Bold", formatDisplayFontName("ABCDEF+Helvetica-Bold"))
        assertEquals("Inter-Regular", formatDisplayFontName("XKCDQP+Inter-Regular"))
        assertEquals("Times-Roman", formatDisplayFontName("Times-Roman"))
        assertEquals("", formatDisplayFontName(""))
    }

    @Test
    fun sanitizeForDisplay_rewritesLegacyInternalMessages() {
        assertEquals(
            ViewerErrorMapper.map(ViewerErrorCode.LIVE_PREVIEW_BLOCK_UNAVAILABLE).message.asString(context),
            ViewerErrorMapper.sanitizeForDisplay("Native Rust live preview is unavailable for this block").asString(context),
        )
        assertEquals(
            ViewerErrorMapper.map(ViewerErrorCode.LIVE_LAYOUT_COLLISION).message.asString(context),
            ViewerErrorMapper.sanitizeForDisplay("Downward expansion overlaps text or layout bounds below").asString(context),
        )
        assertEquals(
            ViewerErrorMapper.map(ViewerErrorCode.READ_ONLY_SCRIPT_EDIT).message.asString(context),
            ViewerErrorMapper.sanitizeForDisplay("Complex-script line editing is not yet supported").asString(context),
        )
    }

    @Test
    fun mapThrowable_distinguishesPermissionAndStorageErrorsFromEncryptedAndDamagedPdfs() {
        val permMsg = ViewerErrorMapper.mapThrowable(
            SecurityException("Permission Denial: reading content://com.android.providers.downloads/1"),
        ).message.asString(context)
        assertTrue("Expected permission error message, got: $permMsg", permMsg.contains("permission", ignoreCase = true))
        assertFalse("Generic SecurityException must not claim PDF is password-protected", permMsg.contains("password", ignoreCase = true))

        val storageFullMsg = ViewerErrorMapper.mapThrowable(
            IOException("write failed: ENOSPC (No space left on device)"),
        ).message.asString(context)
        assertTrue("Expected storage full message, got: $storageFullMsg", storageFullMsg.contains("storage", ignoreCase = true))
        assertFalse("ENOSPC must not claim PDF is damaged", storageFullMsg.contains("damaged", ignoreCase = true))

        val genericIoMsg = ViewerErrorMapper.mapThrowable(
            IOException("Read timed out on external USB volume"),
        ).message.asString(context)
        assertFalse("Generic IOException must not claim PDF is damaged: $genericIoMsg", genericIoMsg.contains("damaged", ignoreCase = true))
    }

    @Test
    fun bypassLivePreview_commitsViaStandardOnCommitTextEvenWhenLiveHandlerBlocked() = runTest(StandardTestDispatcher()) {
        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 12f,
            fontName = "ABCDEF+Helvetica",
            lineCount = 1,
        )
        var committedViaStandardPath: String? = null
        val blockedAlerts = mutableListOf<String>()
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitText = { _, newText, _, _, _ ->
                committedViaStandardPath = newText
                true
            },
            onCommitCompiledText = { _, _, _, _ -> false },
            onEditBlocked = { blockedAlerts += it },
            resolveUiText = { it.asString(context) },
        )
        coordinator.setLiveCompiledCommitHandler(block.id) { _, _, _, _ ->
            LiveCommitAttempt.Blocked(
                ViewerErrorMapper.map(ViewerErrorCode.LIVE_PREVIEW_BLOCK_UNAVAILABLE).message.asString(context),
            )
        }
        coordinator.selectText(block, startInPlaceEditing = true)
        coordinator.updateLiveText("Hello updated")

        // Standard live commit is blocked while live preview is unavailable.
        assertFalse(coordinator.finishEditing().await())
        assertEquals(1, blockedAlerts.size)
        assertEquals(null, committedViaStandardPath)

        // Fallback commit from TextEditSheet bypasses live preview and commits via onCommitText.
        val ok = coordinator.commitInPlaceText(
            block = block,
            newText = "Hello updated",
            formatting = TextFormattingState(fontSize = 12f, fontName = "Helvetica"),
            bypassLivePreview = true,
        )
        assertTrue(ok)
        assertEquals("Hello updated", committedViaStandardPath)
        assertFalse(coordinator.selectionState.value.isEditingInPlace)
    }

    @Test
    fun updateLiveText_suppressesDuplicateOnEditBlockedDuringInPlaceEditing() = runTest(StandardTestDispatcher()) {
        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 12f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val alerts = mutableListOf<String>()
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onEditBlocked = { alerts += it },
        )
        coordinator.selectText(block, startInPlaceEditing = true)
        coordinator.updateLiveText("Hello 你好")

        assertTrue(
            "In-place unsupported character warnings must be routed to the inline banner, not snackbars",
            alerts.isEmpty(),
        )
    }

    @Test
    fun targetViewerSources_containNoForbiddenUserFacingJargonLiterals() {
        val root = File(System.getProperty("user.dir") ?: ".").let { dir ->
            if (File(dir, "src/main/java").exists()) dir else File(dir, "app")
        }
        val filesToCheck = listOf(
            "src/main/java/com/mattar/app/pdf/LivePdfGlyphSession.kt",
            "src/main/java/com/mattar/app/features/viewer/PdfPageItem.kt",
            "src/main/java/com/mattar/app/features/viewer/viewport/ContentEditingCoordinator.kt",
            "src/main/java/com/mattar/app/features/viewer/ViewerScreen.kt",
            "src/main/java/com/mattar/app/features/viewer/EditorSheets.kt",
            "src/main/java/com/mattar/app/features/viewer/DocumentActionSheets.kt",
        )
        val stringLiteralRegex = Regex("\"([^\"\\\\]|\\\\.)*\"")
        val disallowedUiTerms = listOf(
            "Native Rust",
            "working copy",
            "Complex-script",
            "AES-128",
            "AES-256",
            "AcroForm Fields",
            "Live preview compiler",
        )
        for (relPath in filesToCheck) {
            val file = File(root, relPath)
            assertTrue("Expected source file to exist: ${file.absolutePath}", file.exists())
            val content = file.readText()
            val literals = stringLiteralRegex.findAll(content).map { it.value }.toList()
            for (literal in literals) {
                for (term in disallowedUiTerms) {
                    assertFalse(
                        "Found disallowed user-facing jargon '$term' in $relPath: $literal",
                        literal.contains(term, ignoreCase = true),
                    )
                }
            }
        }
    }
}
