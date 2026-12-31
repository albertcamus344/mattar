package com.mattar.app.features.viewer

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class PagesSheetBoundsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createFakeSession(pageCount: Int): PdfDocumentSession {
        val dummyFile = tempFolder.newFile("nan_aspect_${System.nanoTime()}.pdf")
        val fakeDoc = object : PdfNativeDocument {
            override fun getPageCount(): Int = pageCount

            override fun readPageInfo(index: Int): PdfPageInfo = PdfPageInfo(
                index = index,
                widthPt = Float.NaN,
                heightPt = Float.NaN,
            )

            override fun renderPageBitmap(
                index: Int,
                bitmap: Bitmap,
                renderWidth: Int,
                renderHeight: Int,
                renderAnnot: Boolean,
                backgroundColor: Int,
            ) = Unit

            override fun close() = Unit
        }
        val fakeBackend = object : PdfNativeBackend {
            override fun openDocument(file: File): PdfNativeDocument = fakeDoc

            override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument = fakeDoc
        }
        return PdfDocumentSession(file = dummyFile, backend = fakeBackend, textBackend = null)
    }

    @Test
    fun pagesSheet_handlesNanPageAspectAndShrinkingPageCount() {
        val session = createFakeSession(3)
        var pageCount by mutableIntStateOf(3)
        var version by mutableIntStateOf(1)
        val moves = mutableListOf<Pair<Int, Int>>()

        try {
            composeRule.setContent {
                MattarTheme {
                    PagesSheet(
                        session = session,
                        version = version,
                        pageCount = pageCount,
                        onDismiss = {},
                        onRotate = { _, _ -> },
                        canUndo = false,
                        onUndo = {},
                        onDelete = {},
                        onMove = { from, to -> moves.add(from to to) },
                    )
                }
            }

            // Hidden placeholder page numbers are silenced so each page number appears once in semantics
            composeRule.onAllNodesWithText("1").assertCountEquals(1)
            composeRule.onAllNodesWithText("2").assertCountEquals(1)
            composeRule.onAllNodesWithText("3").assertCountEquals(1)

            // Verify custom accessibility actions at boundary and middle slots
            val page1Actions = composeRule.onNodeWithTag("page_thumb_card_1")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .map { it.label }
            assertFalse(page1Actions.contains("Move earlier"))
            assertTrue(page1Actions.contains("Move later"))

            val page2Actions = composeRule.onNodeWithTag("page_thumb_card_2")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .map { it.label }
            assertTrue(page2Actions.contains("Move earlier"))
            assertTrue(page2Actions.contains("Move later"))

            val page3Actions = composeRule.onNodeWithTag("page_thumb_card_3")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .map { it.label }
            assertTrue(page3Actions.contains("Move earlier"))
            assertFalse(page3Actions.contains("Move later"))

            // Select page 3 (last page): Move earlier is enabled, Move later is disabled
            composeRule.onNodeWithTag("page_thumb_card_3").assertIsDisplayed().performClick()
            composeRule.onNodeWithContentDescription("Selection and page order").performClick()
            composeRule.onNodeWithText("Move earlier").assertIsDisplayed().assertIsEnabled()
            composeRule.onNodeWithText("Move later").assertIsDisplayed().assertIsNotEnabled()
            composeRule.onNodeWithText("Move earlier").performClick()
            composeRule.runOnIdle { assertEquals(listOf(2 to 1), moves) }

            // After moving 3 -> 2, selection follows to slot 1 (page 2): both Move earlier and Move later enabled
            composeRule.onNodeWithContentDescription("Selection and page order").performClick()
            composeRule.onNodeWithText("Move earlier").assertIsEnabled()
            composeRule.onNodeWithText("Move later").assertIsEnabled().performClick()
            composeRule.runOnIdle { assertEquals(listOf(2 to 1, 1 to 2), moves) }

            // Trigger custom accessibility action on page 1 ("Move later")
            val moveLaterAction = composeRule.onNodeWithTag("page_thumb_card_1")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                .first { it.label == "Move later" }
            composeRule.runOnUiThread { moveLaterAction.action() }
            composeRule.runOnIdle { assertEquals(listOf(2 to 1, 1 to 2, 0 to 1), moves) }

            // Shrink pageCount to 1 while item was selected -> no crash or out-of-bounds
            composeRule.runOnUiThread {
                pageCount = 1
                version = 2
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("page_thumb_card_1").assertIsDisplayed()
            composeRule.onNodeWithTag("page_thumb_card_3").assertDoesNotExist()
            val singlePageNode = composeRule.onNodeWithTag("page_thumb_card_1").fetchSemanticsNode()
            assertFalse(SemanticsActions.CustomActions in singlePageNode.config)
        } finally {
            session.close()
        }
    }
}
