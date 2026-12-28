package com.mattar.app.features.viewer

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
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

    @Test
    fun pagesSheet_handlesNanPageAspectAndShrinkingPageCount() {
        val dummyFile = tempFolder.newFile("nan_aspect.pdf")
        val fakeDoc = object : PdfNativeDocument {
            override fun getPageCount(): Int = 3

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
        val session = PdfDocumentSession(file = dummyFile, backend = fakeBackend, textBackend = null)
        var pageCount by mutableIntStateOf(3)
        var version by mutableIntStateOf(1)
        var lastMove: Pair<Int, Int>? = null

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
                        onMove = { from, to -> lastMove = from to to },
                    )
                }
            }

            // Select page 3 and verify redundant Move earlier/Move later items are removed from overflow menu
            composeRule.onNodeWithTag("page_thumb_card_3").assertIsDisplayed().performClick()
            composeRule.onNodeWithContentDescription("Selection and page order").performClick()
            composeRule.onNodeWithText("Move earlier").assertDoesNotExist()
            composeRule.onNodeWithText("Move later").assertDoesNotExist()
            composeRule.onNodeWithText("Deselect").performClick()
            composeRule.runOnIdle { assertEquals(null, lastMove) }

            // Shrink pageCount to 1 while item was selected -> no crash or out-of-bounds
            composeRule.runOnUiThread {
                pageCount = 1
                version = 2
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("page_thumb_card_1").assertIsDisplayed()
            composeRule.onNodeWithTag("page_thumb_card_3").assertDoesNotExist()
        } finally {
            session.close()
        }
    }
}
