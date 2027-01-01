package com.mattar.app.features.library

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.home.HomeScreen
import com.mattar.app.model.PdfDocument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class FilesAndHomeTabNavigationUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun sampleDoc(
        id: String,
        name: String,
        folderName: String? = null,
        isFavorite: Boolean = false,
    ) = PdfDocument(
        id = id,
        name = name,
        filePath = "/tmp/$name",
        sizeBytes = 512_000L,
        pageCount = 4,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
        folderName = folderName,
        isFavorite = isFavorite,
    )

    @Test
    fun filesScreen_backFromCustomFolderAndTrashReturnsToAll() {
        val docs = listOf(sampleDoc("d1", "Invoice.pdf", folderName = "Work"))
        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Navigate to custom folder tab "Work"
        composeRule.onNodeWithText("Work").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Work").assertIsSelected()

        // System Back returns to "All"
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("All").assertIsSelected()

        // Navigate to "Trash" tab
        composeRule.onNodeWithTag("files_tab_trash").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("files_tab_trash").assertIsSelected()

        // System Back returns to "All"
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("All").assertIsSelected()
    }

    @Test
    fun filesScreen_reducedMotionBackReturnsToAll() {
        val docs = listOf(sampleDoc("d1", "Contract.pdf", folderName = "Legal"))
        composeRule.setContent {
            MattarTheme(reduceMotion = true) {
                FilesScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Legal").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Legal").assertIsSelected()

        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("All").assertIsSelected()
    }

    @Test
    fun filesScreen_multiSelectBackClearsSelectionBeforeReturningToAll() {
        val docs = listOf(sampleDoc("d1", "Brief.pdf", folderName = "Work"))
        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Work").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Work").assertIsSelected()

        // Enter multi-select on the "Work" folder tab
        composeRule.onNodeWithText("Brief").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()

        // First Back exits multi-select and keeps the user on "Work"
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertDoesNotExist()
        composeRule.onNodeWithText("Work").assertIsSelected()

        // Second Back navigates from "Work" back to "All"
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("All").assertIsSelected()
    }

    @Test
    fun filesScreen_emptyCustomFolderShowsGuidanceAndBackToAllAction() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        vm.addFolder("Invoices")
        val docs = listOf(sampleDoc("d1", "Unfiled.pdf"))

        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = docs,
                    vm = vm,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Invoices").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("No PDFs in Invoices").assertIsDisplayed()
        composeRule.onNodeWithText("Move PDFs into this folder from any document menu.").assertIsDisplayed()
        composeRule.onNodeWithTag("empty_state_action_button").assertIsDisplayed()
        composeRule.onNodeWithText("Back to All").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("All").assertIsSelected()
        composeRule.onNodeWithText("Unfiled").assertIsDisplayed()
    }

    @Test
    fun homeScreen_emptyStarredShowsGuidanceAndBackToRecentAction() {
        val docs = listOf(sampleDoc("d1", "RecentDoc.pdf", isFavorite = false))
        composeRule.setContent {
            MattarTheme {
                HomeScreen(
                    documents = docs,
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Starred").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("No starred documents").assertIsDisplayed()
        composeRule.onNodeWithText("Star a PDF from its menu to keep it pinned here.").assertIsDisplayed()
        composeRule.onNodeWithTag("empty_state_action_button").assertIsDisplayed()
        composeRule.onNodeWithText("Back to Recent").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Recent").assertIsSelected()
        composeRule.onNodeWithText("RecentDoc").assertIsDisplayed()
    }
}
