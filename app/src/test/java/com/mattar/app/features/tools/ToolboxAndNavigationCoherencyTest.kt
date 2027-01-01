package com.mattar.app.features.tools

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.designsystem.components.DocumentRow
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.home.HomeScreen
import com.mattar.app.features.search.GlobalSearchSheet
import com.mattar.app.features.viewer.ProtectDocumentSheet
import com.mattar.app.model.PdfDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ToolboxAndNavigationCoherencyTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleDoc(
        id: String,
        name: String = "$id.pdf",
        isEncrypted: Boolean = false,
    ): PdfDocument = PdfDocument(
        id = id,
        name = name,
        filePath = "/tmp/$name",
        sizeBytes = 64_000L,
        pageCount = 3,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
        isEncrypted = isEncrypted,
    )

    @Test
    fun toolboxSheetHostState_unlockOpenAndSerializeRoundTrip() {
        val doc = sampleDoc("locked-1", "Secret.pdf", isEncrypted = true)
        val state = ToolboxSheetHostState()
        state.openUnlock(doc)
        assertEquals(ActiveToolboxSheet.Unlock(doc), state.activeSheet)

        val serialized = serializeActiveToolboxSheet(state.activeSheet)
        assertEquals("unlock", serialized?.firstOrNull())
        val restored = restoreActiveToolboxSheet(serialized, listOf(doc))
        assertEquals(ActiveToolboxSheet.Unlock(doc), restored)
    }

    @Test
    fun toolDocumentPickerHost_unlockFiltersToEncryptedAndShowsEmptyState() {
        val plainDoc = sampleDoc("plain-1", "Plain.pdf", isEncrypted = false)
        val lockedDoc = sampleDoc("locked-1", "Locked.pdf", isEncrypted = true)

        composeRule.setContent {
            MattarTheme {
                val hostState = rememberToolboxSheetHostState()
                ToolDocumentPickerHost(
                    activeToolKey = "unlock",
                    onDismiss = {},
                    toolboxHostState = hostState,
                    vm = null,
                    documents = listOf(plainDoc, lockedDoc),
                    onOpenDocumentWithMode = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Locked", substring = true).assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Plain", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun toolDocumentPickerHost_unlockShowsHelpfulEmptyMessageWhenNoEncryptedPdfs() {
        val plainDoc = sampleDoc("plain-1", "Plain.pdf", isEncrypted = false)

        composeRule.setContent {
            MattarTheme {
                val hostState = rememberToolboxSheetHostState()
                ToolDocumentPickerHost(
                    activeToolKey = "unlock",
                    onDismiss = {},
                    toolboxHostState = hostState,
                    vm = null,
                    documents = listOf(plainDoc),
                    onOpenDocumentWithMode = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("No password-protected PDFs in your library", substring = true).assertIsDisplayed()
    }

    @Test
    fun unlockDocumentSheet_confirmsOverwriteWhenSaveAsCopyDisabled() {
        val lockedDoc = sampleDoc("locked-2", "Confidential.pdf", isEncrypted = true)
        var submittedSaveAsCopy: Boolean? = null

        composeRule.setContent {
            MattarTheme {
                UnlockDocumentSheet(
                    doc = lockedDoc,
                    onUnlock = { saveAsCopy -> submittedSaveAsCopy = saveAsCopy },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Default is saveAsCopy = true; toggle switch off to replace original
        composeRule.onNodeWithText("Save as new copy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("save_destination_overwrite_warning").assertIsDisplayed()
        composeRule.onNodeWithText("Unlock and overwrite").assertIsDisplayed()

        // Tapping submit dispatches directly without a redundant overwrite modal
        composeRule.onNodeWithTag("unlock_submit_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Overwrite original PDF?").assertDoesNotExist()
        assertEquals(false, submittedSaveAsCopy)
    }

    @Test
    fun unlockDocumentSheet_showsUnlockingProgressLabelWhenSubmitting() {
        val lockedDoc = sampleDoc("locked-3", "Encrypted.pdf", isEncrypted = true)
        var cancelled = false

        composeRule.setContent {
            MattarTheme {
                UnlockDocumentSheet(
                    doc = lockedDoc,
                    isSubmitting = true,
                    progress = 0.5f,
                    onCancel = { cancelled = true },
                    onUnlock = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Unlocking PDF…").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        assertTrue(cancelled)
    }

    @Test
    fun protectDocumentSheet_showsUnlockingProgressLabelOnRemovePassword() {
        val lockedDoc = sampleDoc("locked-4", "Protected.pdf", isEncrypted = true)
        var removeCalled = false
        var submitting by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme {
                ProtectDocumentSheet(
                    docName = lockedDoc.name,
                    isAlreadyProtected = true,
                    isSubmitting = submitting,
                    dismissOnSubmit = false,
                    onProtect = { _, _ -> },
                    onRemovePassword = {
                        removeCalled = true
                        submitting = true
                    },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Remove password").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Remove").performClick()
        composeRule.waitForIdle()

        assertTrue(removeCalled)
        composeRule.onNodeWithText("Unlocking PDF…").assertIsDisplayed()
    }

    @Test
    fun globalSearchSheet_exposesMoveToFolderOverflowAction() {
        val doc = sampleDoc("search-1", "Quarterly_Report.pdf")
        var movedDocId: String? = null

        composeRule.setContent {
            MattarTheme {
                GlobalSearchSheet(
                    documents = listOf(doc),
                    onSearchDeepContent = { emptyList() },
                    onOpenDocumentAtPage = { _, _ -> },
                    onLaunchTool = {},
                    onMoveToFolder = { movedDocId = it.id },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("More actions for Quarterly_Report.pdf").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Move to folder").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals("search-1", movedDocId)
    }

    @Test
    fun documentRow_withNullOnOpenOmitsRowClickActionWhileKeepingTrailingActionsClickable() {
        val trashedDoc = sampleDoc("trash-1", "Trashed_File.pdf")
        var restored = false

        composeRule.setContent {
            MattarTheme {
                DocumentRow(
                    doc = trashedDoc,
                    onOpen = null,
                    modifier = Modifier.testTag("trash_row"),
                    trailingActions = {
                        TextButton(
                            onClick = { restored = true },
                            modifier = Modifier.testTag("trash_restore_btn"),
                        ) {
                            Text("Restore")
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val hasClickOnRow = composeRule.onNodeWithTag("trash_row")
            .fetchSemanticsNode()
            .config
            .contains(SemanticsActions.OnClick)
        assertFalse("Non-interactive Trash DocumentRow should not expose a dead row click action", hasClickOnRow)

        composeRule.onNodeWithTag("trash_restore_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(restored)
    }

    @Test
    fun homeScreen_delegatesQuickToolsToOnLaunchToolWhenProvided() {
        val doc = sampleDoc("home-1", "Welcome.pdf")
        val launchedKeys = mutableListOf<String>()

        composeRule.setContent {
            MattarTheme {
                val rootHost = rememberToolboxSheetHostState()
                HomeScreen(
                    documents = listOf(doc),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                    onLaunchTool = { key -> launchedKeys += key },
                    toolboxHostState = rootHost,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Compress").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("compress"), launchedKeys)
        assertEquals(
            0,
            composeRule.onAllNodes(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.PaneTitle, "Select file to compress"))
                .fetchSemanticsNodes().size,
        )
    }
}
