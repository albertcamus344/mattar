package com.mattar.app.features.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.mattar.app.designsystem.components.DocumentRow
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.library.FilesScreen
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.SavedSignature
import com.mattar.app.model.UserProfilePreferences
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class TrashAndSettingsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleDoc = PdfDocument(
        id = "doc-1",
        name = "Old_Draft.pdf",
        filePath = "/tmp/Old_Draft.pdf",
        sizeBytes = 128_000L,
        pageCount = 2,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )

    @Test
    fun filesScreen_removesDocumentAfterConfirmationAndHidesTrashTab() {
        var removedId: String? = null

        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = listOf(sampleDoc),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = { removedId = it.id },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Trash").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("More actions for Old_Draft.pdf").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Remove").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(null, removedId)
        composeRule.onNodeWithTag("confirm_remove_documents_button").performClick()
        composeRule.waitForIdle()
        assertEquals("doc-1", removedId)
    }

    @Test
    fun profileSettingsSheet_confirmsSignatureDeleteAndHidesStorageSection() {
        var deletedSigId: String? = null
        val sig = SavedSignature(
            id = "sig-1",
            filePath = "/tmp/nonexistent_sig.png",
            createdAt = 1_700_000_000_000L,
            isInitials = false,
        )

        composeRule.setContent {
            MattarTheme {
                ProfileSettingsSheet(
                    profile = UserProfilePreferences(),
                    savedSignatures = listOf(sig),
                    onUpdateProfile = {},
                    onDeleteSignature = { deletedSigId = it },
                    onLoadSignatureBitmap = { null },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Appearance theme options open in a centered radio-button dialog directly from Settings
        composeRule.onNodeWithTag("settings_theme_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("theme_mode_system").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_mode_light").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_mode_dark").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_mode_dark").performClick()
        composeRule.waitForIdle()

        // Storage & backup section is removed
        composeRule.onNodeWithTag("settings_category_storage").assertDoesNotExist()
        composeRule.onNodeWithText("Storage & backup").assertDoesNotExist()

        // Manage signatures sheet directly on Settings + confirmed delete
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_manage_signatures_button"))
        composeRule.onNodeWithTag("settings_manage_signatures_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("manage_signatures_sheet").assertIsDisplayed()
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Saved signatures"),
        ).assertExists()
        composeRule.onNodeWithTag("delete_signature_sig-1").performClick()
        composeRule.waitForIdle()
        assertEquals(null, deletedSigId)
        composeRule.onNodeWithTag("confirm_delete_signature_button").performClick()
        composeRule.waitForIdle()
        assertEquals("sig-1", deletedSigId)
    }

    @Test
    fun documentRow_withNullMenuCallbacks_hidesOverflowButton() {
        composeRule.setContent {
            MattarTheme {
                DocumentRow(
                    doc = sampleDoc,
                    onOpen = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("More options").assertDoesNotExist()
    }
}
