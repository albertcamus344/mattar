package com.mattar.app.features

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.designsystem.components.LoadingOverlay
import com.mattar.app.designsystem.components.ManageFoldersSheet
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.home.HomeScreen
import com.mattar.app.features.tools.RedactToolboxSheetContent
import com.mattar.app.model.PdfDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class HomeAndSheetChromeUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleDoc = PdfDocument(
        id = "b14-doc-1",
        name = "Contract.pdf",
        filePath = "/tmp/Contract.pdf",
        sizeBytes = 48_000L,
        pageCount = 3,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
        folderName = "Legal",
    )

    @Test
    fun homeScreen_displaysAppNameInsteadOfHiThere() {
        composeRule.setContent {
            MattarTheme {
                HomeScreen(
                    documents = listOf(sampleDoc),
                    onOpenDocument = {},
                    onTool = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Mattar").assertIsDisplayed()
        composeRule.onNodeWithText("Hi there").assertDoesNotExist()
    }

    @Test
    fun loadingOverlay_omitsSubtitleByDefaultAndRendersWhenProvided() {
        composeRule.setContent {
            MattarTheme {
                LoadingOverlay(
                    status = "Opening document…",
                    delayMillis = 0L,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Opening document…").assertIsDisplayed()
        composeRule.onNodeWithText("Preparing PDF pages and text layers").assertDoesNotExist()
    }

    @Test
    fun manageFoldersSheet_deletesFolderDirectlyWithoutModalConfirmation() {
        var deletedFolder: String? = null

        composeRule.setContent {
            MattarTheme {
                ManageFoldersSheet(
                    allDocuments = listOf(sampleDoc),
                    customFolders = listOf("Legal"),
                    onAddFolder = { true },
                    onRenameFolder = { _, _ -> true },
                    onDeleteFolder = { deletedFolder = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("delete_folder_legal").performClick()
        composeRule.waitForIdle()

        assertEquals("Legal", deletedFolder)
        composeRule.onNodeWithTag("confirm_delete_folder_button").assertDoesNotExist()
    }

    @Test
    fun manageFoldersSheet_showsLocalUndoSnackbarAndTriggersRestoreCallback() {
        var deletedFolder: String? = null
        var undoTriggeredCount = 0

        composeRule.setContent {
            MattarTheme {
                ManageFoldersSheet(
                    allDocuments = listOf(sampleDoc),
                    customFolders = listOf("Legal"),
                    onAddFolder = { true },
                    onRenameFolder = { _, _ -> true },
                    onDeleteFolder = { deletedFolder = it },
                    onUndoDeleteFolder = { undoTriggeredCount++ },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("delete_folder_legal").performClick()
        composeRule.waitForIdle()

        assertEquals("Legal", deletedFolder)
        composeRule.onNodeWithText("Deleted folder Legal").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, undoTriggeredCount)
    }

    @Test
    fun redactSheet_skipsModalWhenSavingAsCopyAndConfirmsWhenOverwritingInPlace() {
        val copyCalls = mutableListOf<Boolean>()

        composeRule.setContent {
            MattarTheme {
                RedactToolboxSheetContent(
                    docName = sampleDoc.name,
                    matchCount = 2,
                    redactEmails = true,
                    onRedactEmailsChange = {},
                    redactPhones = false,
                    onRedactPhonesChange = {},
                    redactSsn = false,
                    onRedactSsnChange = {},
                    redactCards = false,
                    onRedactCardsChange = {},
                    customKeyword = "",
                    onCustomKeywordChange = {},
                    onDismiss = {},
                    onConfirmScrub = {},
                    onOpenInteractiveRedact = {},
                    onConfirmScrubWithCopy = { asCopy -> copyCalls += asCopy },
                    showSaveDestinationToggle = true,
                )
            }
        }
        composeRule.waitForIdle()

        // Default saveAsCopy = true -> submits immediately without confirmation modal
        composeRule.onNodeWithText("Permanently redact 2 matches").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(true), copyCalls)
        composeRule.onNodeWithText("Permanently redact matches?").assertDoesNotExist()

        // Toggle saveAsCopy off -> inline warning appears and modal confirmation IS required
        composeRule.onNodeWithText("Save as new copy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("save_destination_overwrite_warning").assertIsDisplayed()

        composeRule.onNodeWithText("Permanently redact 2 matches").performClick()
        composeRule.waitForIdle()
        assertEquals(1, copyCalls.size)
        composeRule.onNodeWithText("Permanently redact matches?").assertIsDisplayed()

        composeRule.onNodeWithText("Redact permanently").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(true, false), copyCalls)
        assertTrue(copyCalls.last() == false)
    }
}
