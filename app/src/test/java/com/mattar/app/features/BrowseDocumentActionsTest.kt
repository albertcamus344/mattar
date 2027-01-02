package com.mattar.app.features

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.designsystem.components.DocumentSelectionState
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.library.FilesScreen
import com.mattar.app.features.tools.ToolboxSheetHostState
import com.mattar.app.model.PdfDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class BrowseDocumentActionsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleDoc(id: String, name: String) = PdfDocument(
        id = id,
        name = name,
        filePath = "/tmp/$name",
        sizeBytes = 64_000L,
        pageCount = 3,
        addedAt = 1_700_000_000_000L,
        modifiedAt = 1_700_000_000_000L,
    )

    @Test
    fun controller_whenVmIsNull_guardsVmOnlyRowActionsAndUsesFallbacks() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val selectionState = DocumentSelectionState()
        val toolboxHostState = ToolboxSheetHostState()
        val doc1 = sampleDoc("d1", "One.pdf")
        val doc2 = sampleDoc("d2", "Two.pdf")
        val deleted = mutableListOf<String>()
        val merged = mutableListOf<List<String>>()

        val controller = BrowseDocumentActionController(
            context = context,
            vm = null,
            selectionState = selectionState,
            toolboxHostState = toolboxHostState,
            onOpenDocument = {},
            onToggleFavorite = {},
            onDuplicate = {},
            onDelete = { deleted.add(it.id) },
            onMergeFallback = { docs -> merged.add(docs.map { it.id }) },
        )

        assertNull(controller.documentRowActions.onRename)
        assertNull(controller.documentRowActions.onMoveToFolder)
        assertNull(controller.documentRowActions.onExportAs)
        assertNull(controller.documentRowActions.onCompress)
        assertNull(controller.documentRowActions.onProtect)
        assertFalse(controller.canMoveSelected)

        controller.documentRowActions.onDelete(doc1)
        assertEquals(listOf("d1"), deleted)

        controller.toggleSelectAll(listOf(doc1, doc2))
        assertEquals(setOf("d1", "d2"), selectionState.selectedIds)

        controller.requestMoveSelected(listOf(doc1, doc2))
        assertNull(controller.moveToFolderTargets)

        controller.mergeSelected(listOf(doc1))
        assertEquals(emptyList<List<String>>(), merged)
        assertEquals(setOf("d1", "d2"), selectionState.selectedIds)

        controller.mergeSelected(listOf(doc1, doc2))
        assertEquals(listOf(listOf("d1", "d2")), merged)
        assertEquals(emptySet<String>(), selectionState.selectedIds)

        selectionState.select("d1")
        selectionState.select("d2")
        deleted.clear()
        controller.deleteSelected(listOf(doc1, doc2))
        assertEquals(emptySet<String>(), selectionState.selectedIds)
        assertEquals(listOf("d1", "d2"), deleted)
    }

    @Test
    fun filesScreen_whenVmIsNull_hidesRenameAndVmOnlyOverflowActions() {
        val doc = sampleDoc("d-files", "NoVmReport.pdf")

        composeRule.setContent {
            MattarTheme {
                FilesScreen(
                    documents = listOf(doc),
                    onOpenDocument = {},
                    onToggleFavorite = {},
                    onDuplicate = {},
                    onDelete = {},
                    vm = null,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("More actions for ${doc.name}").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Add star").assertIsDisplayed()
        composeRule.onNodeWithText("Rename").assertDoesNotExist()
        composeRule.onNodeWithText("Move to folder").assertDoesNotExist()
        composeRule.onNodeWithText("Export as…").assertDoesNotExist()
        composeRule.onNodeWithText("Compress PDF").assertDoesNotExist()
        composeRule.onNodeWithText("Protect PDF").assertDoesNotExist()
    }
}
