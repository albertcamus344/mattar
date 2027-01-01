package com.mattar.app.features.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfTextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class SmartGuidesAndContextualMenuTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun block(
        id: String,
        x: Float,
        y: Float,
        width: Float = 100f,
        height: Float = 20f,
    ): PdfTextBlock = PdfTextBlock(
        id = id,
        pageIndex = 0,
        text = id,
        x = x,
        y = y,
        width = width,
        height = height,
        fontSize = 12f,
        fontName = "Helvetica",
        lineCount = 1,
    )

    @Test
    fun computeSmartSnapAndGuides_tracksXAndYIndependentlyAcrossSiblingsWithoutGhostGuides() {
        // Active block starts at (100, 200), size 100x20.
        // Sibling 1 aligns on X (left = 110) while Sibling 2 aligns on Y (top = 210).
        // With raw delta (+8pt, +9pt) at scaleFactor = 2f -> candidate is (108, 209),
        // within 3.5pt of sibling1.left (110) AND sibling2.top (210).
        val active = block(id = "active", x = 100f, y = 200f)
        val siblingX = block(id = "sib_x", x = 110f, y = 400f)
        val siblingY = block(id = "sib_y", x = 350f, y = 210f)

        val (snappedPx, guides) = computeSmartSnapAndGuides(
            block = active,
            rawDxPx = 16f, // +8pt
            rawDyPx = 18f, // +9pt
            scaleFactor = 2f,
            pageWidthPt = 612f,
            pageHeightPt = 792f,
            siblingBlocks = listOf(siblingX, siblingY),
        )

        // Snaps both X (+10pt = 20px) and Y (+10pt = 20px) without breaking after siblingX.
        assertEquals(Offset(20f, 20f), snappedPx)
        // Emits at most one vertical guide and one horizontal guide (no ghost guides).
        val vertical = guides.filter { !it.isHorizontal }
        val horizontal = guides.filter { it.isHorizontal }
        assertEquals(1, vertical.size)
        assertEquals(1, horizontal.size)
        assertEquals(110f, vertical.single().positionPt, 0.01f)
        assertEquals(210f, horizontal.single().positionPt, 0.01f)
    }

    @Test
    fun computeSmartSnapAndGuides_guardsZeroAndNonFiniteScaleFactor() {
        val active = block(id = "active", x = 100f, y = 200f)
        val sibling = block(id = "sib", x = 100f, y = 200f)

        for (badScale in listOf(0f, -1f, 1e-6f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val (snapped, guides) = computeSmartSnapAndGuides(
                block = active,
                rawDxPx = 5f,
                rawDyPx = 7f,
                scaleFactor = badScale,
                pageWidthPt = 612f,
                pageHeightPt = 792f,
                siblingBlocks = listOf(sibling),
            )
            assertEquals(Offset(5f, 7f), snapped)
            assertTrue("Expected no guides for invalid scaleFactor=$badScale", guides.isEmpty())
        }
    }

    @Test
    fun editorTopBar_contextualMenuActionUsesDestructiveFlagForLocalizedLabels() {
        var clickedLocalizedDestructive = false
        var clickedNonDestructiveDeletePrefix = false

        composeRule.setContent {
            var moreExpanded by remember { mutableStateOf(false) }
            MattarTheme {
                EditorTopBar(
                    title = "Sample.pdf",
                    mode = EditorMode.Edit,
                    dirty = false,
                    isSaving = false,
                    isSourceLinked = false,
                    isSourceWritable = false,
                    canUndo = false,
                    canRedo = false,
                    moreExpanded = moreExpanded,
                    contextualActions = listOf(
                        ContextualMenuAction(
                            label = "Delete history info",
                            destructive = false,
                            onClick = { clickedNonDestructiveDeletePrefix = true },
                        ),
                        ContextualMenuAction(
                            label = "Supprimer le bloc",
                            destructive = true,
                            onClick = { clickedLocalizedDestructive = true },
                        ),
                    ),
                    onBack = {},
                    onTitleClick = {},
                    onExitMode = {},
                    onSaveOnly = {},
                    onUndo = {},
                    onRedo = {},
                    onMoreClick = { moreExpanded = true },
                    onMoreDismiss = { moreExpanded = false },
                    onOutlineBookmarks = {},
                    onComments = {},
                    onViewSettings = {},
                    onSearchClick = {},
                    onExport = {},
                    onConvert = {},
                    onShare = {},
                    onPages = {},
                    onWatermark = {},
                    onProtect = {},
                    onMetadata = {},
                )
            }
        }

        composeRule.onNodeWithTag("viewer_more_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Supprimer le bloc").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(clickedLocalizedDestructive)

        composeRule.onNodeWithTag("viewer_more_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Delete history info").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(clickedNonDestructiveDeletePrefix)
    }
}
