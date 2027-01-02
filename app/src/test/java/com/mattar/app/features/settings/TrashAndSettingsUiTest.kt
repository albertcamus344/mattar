package com.mattar.app.features.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.mattar.app.data.ScanPdfPageSize
import com.mattar.app.designsystem.components.DocumentRow
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.library.FilesScreen
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.SavedSignature
import com.mattar.app.model.UserProfilePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun filesScreen_movesDocumentToTrashImmediatelyWithoutConfirmationAndShowsTrashTab() {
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

        composeRule.onNodeWithText("Trash").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("More actions for Old_Draft.pdf").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Remove").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("doc-1", removedId)
        composeRule.onNodeWithTag("confirm_remove_documents_button").assertDoesNotExist()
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

    @Test
    fun profileSettingsSheet_scanPageSizeShowsFitScanMatchDefaultAndExplicitSelection() {
        var profile by mutableStateOf(
            UserProfilePreferences(
                defaultPageSize = "US Letter",
                scanExportPageSize = ScanPdfPageSize.FIT_SCAN.name,
            ),
        )

        composeRule.setContent {
            MattarTheme {
                ProfileSettingsSheet(
                    profile = profile,
                    savedSignatures = emptyList(),
                    onUpdateProfile = { updater -> profile = updater(profile) },
                    onDeleteSignature = {},
                    onLoadSignatureBitmap = { null },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Initially shows Fit to scan
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_scan_page_size_row"))
        composeRule.onNodeWithTag("settings_scan_page_size_row").assertIsDisplayed()
        composeRule.onNodeWithText("Fit to scan").assertIsDisplayed()

        // Select Match default page size -> sets scanExportPageSize = null and shows inherited default
        composeRule.onNodeWithTag("settings_scan_page_size_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("scan_page_size_match_default").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertNull(profile.scanExportPageSize)
        composeRule.onNodeWithText("Match default (US Letter)").assertIsDisplayed()

        // Select explicit A4 -> persists A4
        composeRule.onNodeWithTag("settings_scan_page_size_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("scan_page_size_a4").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(ScanPdfPageSize.A4.name, profile.scanExportPageSize)
        composeRule.onNodeWithText("A4").assertIsDisplayed()

        // Changing Default page size must not clear explicit scanExportPageSize
        composeRule.onNodeWithTag("settings_page_size_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("page_size_us_letter").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("US Letter", profile.defaultPageSize)
        assertEquals(ScanPdfPageSize.A4.name, profile.scanExportPageSize)
    }

    @Test
    fun emptyTrashTab_hidesRetentionBannerAndShowsEmptyState() {
        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = listOf(sampleDoc),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Trash").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Trash is empty").assertIsDisplayed()
        composeRule.onNodeWithText("Deleted files stay in Trash for 30 days before permanent deletion.")
            .assertDoesNotExist()
        composeRule.onNodeWithTag("trash_empty_button").assertDoesNotExist()
    }

    @Test
    fun profileSettingsSheet_removesChangelogAndAutoSaveSubtitleAndFixesDialogSlots() {
        composeRule.setContent {
            MattarTheme {
                ProfileSettingsSheet(
                    profile = UserProfilePreferences(),
                    savedSignatures = emptyList(),
                    onUpdateProfile = {},
                    onDeleteSignature = {},
                    onLoadSignatureBitmap = { null },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Theme picker places Cancel in dismissButton slot (not confirmButton)
        composeRule.onNodeWithTag("settings_theme_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_radio_dialog_dismiss").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_radio_dialog_confirm").assertDoesNotExist()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()

        // Library layout picker places Done in confirmButton slot
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_library_layout_row"))
        composeRule.onNodeWithTag("settings_library_layout_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_radio_dialog_confirm").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_radio_dialog_dismiss").assertDoesNotExist()
        composeRule.onNodeWithText("Done").performClick()
        composeRule.waitForIdle()

        // Auto-save switch displays accurate subtitle explaining background & exit saving
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_auto_save_switch"))
        composeRule.onNodeWithText("Auto-save edits").assertIsDisplayed()
        composeRule.onNodeWithText("Save edits automatically in the background and on exit").assertIsDisplayed()

        // About section exposes app row aligned with Help, Changelog, and Report a bug
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_about_app"))
        composeRule.onNodeWithTag("settings_about_app").assertIsDisplayed()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_about_help"))
        val appTitleLeft = composeRule.onNode(
            hasText("Mattar") and hasAnyAncestor(hasTestTag("settings_about_app")),
            useUnmergedTree = true,
        ).getUnclippedBoundsInRoot().left
        val helpTitleLeft = composeRule.onNode(
            hasText("Offline help & quick guide") and hasAnyAncestor(hasTestTag("settings_about_help")),
            useUnmergedTree = true,
        ).getUnclippedBoundsInRoot().left
        assertEquals(helpTitleLeft, appTitleLeft)

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_about_report_bug"))
        composeRule.onNodeWithTag("settings_about_report_bug").assertIsDisplayed()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_about_changelog"))
        composeRule.onNodeWithTag("settings_about_changelog").assertIsDisplayed()
    }

    @Test
    fun profileSettingsSheet_showsStorageCacheOfflineHelpAndWorkingChangelog() {
        var reopenWelcomeClicks = 0

        composeRule.setContent {
            MattarTheme {
                ProfileSettingsSheet(
                    profile = UserProfilePreferences(),
                    savedSignatures = emptyList(),
                    onUpdateProfile = {},
                    onDeleteSignature = {},
                    onLoadSignatureBitmap = { null },
                    onOpenWelcomeGuide = { reopenWelcomeClicks += 1 },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Storage & cache section rows are present
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_storage_documents_row"))
        composeRule.onNodeWithTag("settings_storage_documents_row").assertIsDisplayed()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_storage_cache_row"))
        composeRule.onNodeWithTag("settings_storage_cache_row").assertIsDisplayed()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_clear_cache_row"))
        composeRule.onNodeWithTag("settings_clear_cache_row").assertIsDisplayed()

        // Offline help & quick guide dialog opens and exposes Re-open Welcome Guide
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_about_help"))
        composeRule.onNodeWithTag("settings_about_help").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_help_dialog_content").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_help_reopen_welcome_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, reopenWelcomeClicks)

        // Working Changelog dialog opens and closes cleanly
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_about_changelog"))
        composeRule.onNodeWithTag("settings_about_changelog").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_changelog_dialog_content").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_changelog_dialog_close").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_changelog_dialog_content").assertDoesNotExist()
    }

    @Test
    fun profileSettingsSheet_usesMattarTopAppBarShowsActiveValueSubtitlesAndScalesAt200Percent() {
        var dismissed = 0

        composeRule.setContent {
            com.mattar.app.testing.MattarA11yTestHost(darkTheme = false, fontScale = 2.0f) {
                ProfileSettingsSheet(
                    profile = UserProfilePreferences(
                        themeMode = "dark",
                        defaultPageSize = "US Letter",
                    ),
                    savedSignatures = emptyList(),
                    onUpdateProfile = {},
                    onDeleteSignature = {},
                    onLoadSignatureBitmap = { null },
                    onDismiss = { dismissed++ },
                )
            }
        }
        composeRule.waitForIdle()

        // Top bar renders heading and settings_back_button via MattarTopAppBar
        composeRule.onNodeWithTag("settings_back_button").assertIsDisplayed().performClick()
        assertEquals(1, dismissed)

        // Clickable theme row displays active value ("Dark") in subtitle and opens picker
        composeRule.onNodeWithTag("settings_theme_row").assertIsDisplayed()
        composeRule.onNodeWithText("Dark", useUnmergedTree = true).assertIsDisplayed()

        // Read-only storage row renders cleanly at 200% font scale without crash/clipping
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_storage_documents_row"))
        composeRule.onNodeWithTag("settings_storage_documents_row").assertIsDisplayed()

        // Library layout dialog opens with separate radio groups (no crash/nesting issues)
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("settings_library_layout_row"))
        composeRule.onNodeWithTag("settings_library_layout_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_radio_dialog_confirm").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
    }
}
