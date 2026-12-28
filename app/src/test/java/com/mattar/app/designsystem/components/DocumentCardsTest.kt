package com.mattar.app.designsystem.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfDocument
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class DocumentCardsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleDoc(
        id: String = "doc-1",
        name: String = "Quarterly Report.pdf",
        isFavorite: Boolean = false,
    ) = PdfDocument(
        id = id,
        name = name,
        filePath = "/tmp/$name",
        sizeBytes = 256_000L,
        pageCount = 6,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
        isFavorite = isFavorite,
    )

    @Test
    fun documentRow_swipeStartToEnd_invokesToggleFavoriteAndResets() {
        val doc = sampleDoc(id = "swipe-fav", name = "StarMe.pdf")
        var favoriteCount = 0
        var deleteCount = 0

        composeRule.setContent {
            MattarTheme {
                DocumentRow(
                    doc = doc,
                    onOpen = {},
                    modifier = Modifier.fillMaxWidth(),
                    onToggleFavorite = { favoriteCount++ },
                    onDelete = { deleteCount++ },
                    enableSwipeActions = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("StarMe").performTouchInput {
            swipeRight(startX = left + 16f, endX = right - 16f)
        }
        composeRule.waitForIdle()

        assertEquals(1, favoriteCount)
        assertEquals(0, deleteCount)
        composeRule.onNodeWithText("StarMe").assertIsDisplayed()
    }

    @Test
    fun documentRow_swipeEndToStart_invokesDeleteAndResets() {
        val doc = sampleDoc(id = "swipe-del", name = "DeleteMe.pdf")
        var favoriteCount = 0
        var deleteCount = 0

        composeRule.setContent {
            MattarTheme {
                DocumentRow(
                    doc = doc,
                    onOpen = {},
                    modifier = Modifier.fillMaxWidth(),
                    onToggleFavorite = { favoriteCount++ },
                    onDelete = { deleteCount++ },
                    enableSwipeActions = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("DeleteMe").performTouchInput {
            swipeLeft(startX = right - 16f, endX = left + 16f)
        }
        composeRule.waitForIdle()

        assertEquals(0, favoriteCount)
        assertEquals(1, deleteCount)
        composeRule.onNodeWithText("DeleteMe").assertIsDisplayed()
    }

    @Test
    fun documentRow_swipeDisabled_skipsSwipeCallbacks() {
        val disabledDoc = sampleDoc(id = "swipe-disabled", name = "DisabledSwipe.pdf")
        var favoriteCount = 0
        var deleteCount = 0

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.fillMaxWidth()) {
                    DocumentRow(
                        doc = disabledDoc,
                        onOpen = {},
                        onToggleFavorite = { favoriteCount++ },
                        onDelete = { deleteCount++ },
                        enableSwipeActions = false,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("DisabledSwipe").performTouchInput {
            swipeRight(startX = left + 16f, endX = right - 16f)
            swipeLeft(startX = right - 16f, endX = left + 16f)
        }
        composeRule.waitForIdle()
        assertEquals(0, favoriteCount)
        assertEquals(0, deleteCount)
    }

    @Test
    fun documentRow_selectMode_skipsSwipeCallbacks() {
        val selectDoc = sampleDoc(id = "swipe-select", name = "SelectSwipe.pdf")
        var favoriteCount = 0
        var deleteCount = 0

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.fillMaxWidth()) {
                    DocumentRow(
                        doc = selectDoc,
                        onOpen = {},
                        onToggleFavorite = { favoriteCount++ },
                        onDelete = { deleteCount++ },
                        isSelectMode = true,
                        enableSwipeActions = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("SelectSwipe").performTouchInput {
            swipeRight(startX = left + 16f, endX = right - 16f)
            swipeLeft(startX = right - 16f, endX = left + 16f)
        }
        composeRule.waitForIdle()
        assertEquals(0, favoriteCount)
        assertEquals(0, deleteCount)
    }

    @Test
    fun documentRow_overflowMenu_invokesAllNineActions() {
        val doc = sampleDoc(id = "row-menu", name = "RowMenu.pdf", isFavorite = false)
        val invoked = mutableListOf<String>()

        composeRule.setContent {
            MattarTheme {
                DocumentRow(
                    doc = doc,
                    onOpen = {},
                    onToggleFavorite = { invoked.add("favorite") },
                    onRename = { invoked.add("rename") },
                    onExportAs = { invoked.add("export") },
                    onCompress = { invoked.add("compress") },
                    onProtect = { invoked.add("protect") },
                    onDuplicate = { invoked.add("duplicate") },
                    onShare = { invoked.add("share") },
                    onDelete = { invoked.add("delete") },
                )
            }
        }
        composeRule.waitForIdle()

        val expectedLabels = listOf(
            "Add star" to "favorite",
            "Rename" to "rename",
            "Export as…" to "export",
            "Compress PDF" to "compress",
            "Protect PDF" to "protect",
            "Duplicate" to "duplicate",
            "Share" to "share",
            "Remove" to "delete",
        )
        expectedLabels.forEach { (label, key) ->
            composeRule.onNodeWithContentDescription("More actions for ${doc.name}").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(label).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(key, invoked.last())
        }
        assertEquals(expectedLabels.map { it.second }, invoked)
    }

    @Test
    fun documentGridCard_overflowMenu_preservesTestTagAndInvokesAllNineActions() {
        val doc = sampleDoc(id = "grid-menu", name = "GridMenu.pdf", isFavorite = true)
        val invoked = mutableListOf<String>()

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.width(180.dp)) {
                    DocumentGridCard(
                        doc = doc,
                        onOpen = {},
                        onToggleFavorite = { invoked.add("favorite") },
                        onRename = { invoked.add("rename") },
                        onExportAs = { invoked.add("export") },
                        onCompress = { invoked.add("compress") },
                        onProtect = { invoked.add("protect") },
                        onDuplicate = { invoked.add("duplicate") },
                        onShare = { invoked.add("share") },
                        onDelete = { invoked.add("delete") },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val expectedLabels = listOf(
            "Remove star" to "favorite",
            "Rename" to "rename",
            "Export as…" to "export",
            "Compress PDF" to "compress",
            "Protect PDF" to "protect",
            "Duplicate" to "duplicate",
            "Share" to "share",
            "Remove" to "delete",
        )
        expectedLabels.forEach { (label, key) ->
            composeRule.onNodeWithTag("grid_card_menu_${doc.id}").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("grid_card_delete_divider_${doc.id}").assertExists()
            composeRule.onNodeWithText(label).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(key, invoked.last())
        }
        assertEquals(expectedLabels.map { it.second }, invoked)
    }

    @Test
    fun documentRow_deleteOnly_rendersDeleteWithoutLeadingDivider() {
        val deleteOnlyRowDoc = sampleDoc(id = "row-del-only", name = "RowDeleteOnly.pdf")
        var deleted = false
        composeRule.setContent {
            MattarTheme {
                DocumentRow(
                    doc = deleteOnlyRowDoc,
                    onOpen = {},
                    onDelete = { deleted = true },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("More actions for ${deleteOnlyRowDoc.name}")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Remove").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(true, deleted)
    }

    @Test
    fun documentGridCard_deleteOnly_omitsLeadingDivider() {
        val deleteOnlyGridDoc = sampleDoc(id = "grid-del-only", name = "GridDeleteOnly.pdf")
        var deleted = false
        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.width(180.dp)) {
                    DocumentGridCard(
                        doc = deleteOnlyGridDoc,
                        onOpen = {},
                        onDelete = { deleted = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("grid_card_menu_${deleteOnlyGridDoc.id}")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("grid_card_delete_divider_${deleteOnlyGridDoc.id}").assertDoesNotExist()
        composeRule.onNodeWithText("Remove").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(true, deleted)
    }

    @Test
    fun documentCards_noMenuCallbacks_hideOverflowButton() {
        val noActionsRowDoc = sampleDoc(id = "row-no-actions", name = "NoActionsRow.pdf")
        val noActionsGridDoc = sampleDoc(id = "grid-no-actions", name = "NoActionsGrid.pdf")
        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.width(180.dp)) {
                    DocumentRow(
                        doc = noActionsRowDoc,
                        onOpen = {},
                    )
                    DocumentGridCard(
                        doc = noActionsGridDoc,
                        onOpen = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("More actions for ${noActionsRowDoc.name}").assertDoesNotExist()
        composeRule.onNodeWithTag("grid_card_menu_${noActionsGridDoc.id}").assertDoesNotExist()
    }
}
