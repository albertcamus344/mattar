package com.mattar.app.features.viewer

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.editor.ContentFormatBar
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.viewport.ContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.PdfViewportCanvas
import com.mattar.app.features.viewer.viewport.PdfViewportControllerImpl
import com.mattar.app.features.viewer.viewport.rememberContentEditingCoordinator
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.ShapeType
import com.mattar.app.model.TextAlignment
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.testing.assertMinTouchTarget48dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class ViewerOverlayAndFormatBarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun contentFormatBar_hidesDoneAndCancelAndPlacesFormatTunerOnRight() {
        composeRule.setContent {
            MattarTheme {
                ContentFormatBar(
                    formatState = TextFormattingState(fontSize = 14f),
                    fontLabel = "Helvetica",
                    onFormatChange = {},
                )
            }
        }

        composeRule.onNodeWithTag("format_bar_discard").assertDoesNotExist()
        composeRule.onNodeWithTag("format_bar_done").assertDoesNotExist()
        composeRule.onNodeWithText("Done").assertDoesNotExist()
        composeRule.onNodeWithText("Cancel").assertDoesNotExist()

        val tunerBounds = composeRule.onNodeWithTag("format_bar_more").assertIsDisplayed().getUnclippedBoundsInRoot()
        val boldBounds = composeRule.onNodeWithContentDescription("Bold").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "Expected format tuner on the right of Bold (${tunerBounds.left} > ${boldBounds.right})",
            tunerBounds.left > boldBounds.right,
        )

        // Tapping the tuner opens the formatting sheet without crashing
        composeRule.onNodeWithTag("format_bar_more").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun formatExpandedPanel_placesFontSizeOnRightAndSpacingSideBySide() {
        composeRule.setContent {
            MattarTheme {
                ContentFormatBar(
                    formatState = TextFormattingState(fontSize = 14f),
                    fontLabel = "Helvetica",
                    onFormatChange = {},
                )
            }
        }

        composeRule.onNodeWithTag("format_bar_more").performClick()
        composeRule.waitForIdle()

        val fontBounds = composeRule.onNodeWithContentDescription("Font family: Helvetica")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val sizeBounds = composeRule.onNodeWithContentDescription("Font size: 14 pt")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected font size on the right of the font family (${sizeBounds.left} > ${fontBounds.right})",
            sizeBounds.left > fontBounds.right,
        )

        val letterBounds = composeRule.onNodeWithContentDescription("Letter spacing:", substring = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val lineBounds = composeRule.onNodeWithContentDescription("Line spacing:", substring = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Letter and Line spacing side by side (${letterBounds.top} ~ ${lineBounds.top})",
            letterBounds.left < lineBounds.left && letterBounds.top == lineBounds.top,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h360dp")
    fun formatExpandedPanel_capsHeightInLandscapeAndUpdatesAlignmentViaConnectedGroup() {
        var latestFormat = TextFormattingState(fontSize = 14f, alignment = TextAlignment.Left)

        composeRule.setContent {
            MattarTheme {
                ContentFormatBar(
                    formatState = latestFormat,
                    fontLabel = "Helvetica",
                    onFormatChange = { latestFormat = it },
                )
            }
        }

        composeRule.onNodeWithTag("format_bar_more").performClick()
        composeRule.waitForIdle()

        val panelBounds = composeRule.onNodeWithTag("format_expanded_panel")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val panelHeight = panelBounds.bottom - panelBounds.top
        assertTrue(
            "Expected FormatExpandedPanel height <= 160.dp in 360dp-tall landscape, was $panelHeight",
            panelHeight <= 160.dp,
        )

        composeRule.onNodeWithContentDescription("Align center")
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(TextAlignment.Center, latestFormat.alignment)
    }

    @Test
    fun annotateStylePopover_usesConnectedButtonGroupForHighlightModes() {
        var selectedMode: AnnotateTool? = null

        composeRule.setContent {
            MattarTheme {
                AnnotateStylePopover(
                    tool = AnnotateTool.Highlight,
                    penColor = Color.BLUE,
                    penWidth = 3f,
                    penOpacity = 1f,
                    highlighterColor = Color.YELLOW,
                    highlighterWidth = 14f,
                    highlighterOpacity = 0.4f,
                    underlineColor = Color.RED,
                    strikeoutColor = Color.RED,
                    shapeColor = Color.BLUE,
                    shapeWidth = 2f,
                    shapeType = ShapeType.Rectangle,
                    onPenColor = {},
                    onPenWidth = {},
                    onPenOpacity = {},
                    onHighlighterColor = {},
                    onHighlighterWidth = {},
                    onHighlighterOpacity = {},
                    onUnderlineColor = {},
                    onStrikeoutColor = {},
                    onShapeColor = {},
                    onShapeWidth = {},
                    onShapeType = {},
                    onClose = {},
                    onSelectHighlightMode = { selectedMode = it },
                )
            }
        }

        composeRule.onNodeWithTag("highlight_mode_text")
            .assertIsDisplayed()
            .assertIsSelected()
            .assertMinTouchTarget48dp()
        composeRule.onNodeWithTag("highlight_mode_freehand")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(AnnotateTool.Highlighter, selectedMode)
    }

    @Test
    fun imageSelectionActionBar_cropModeUsesStandard48dpButtonsWithPreservedTags() {
        var cancelled = false
        var reset = false
        var applied = false

        composeRule.setContent {
            MattarTheme {
                ImageSelectionActionBar(
                    cropMode = true,
                    aspectLocked = true,
                    onToggleCrop = { cancelled = true },
                    onApplyCrop = { applied = true },
                    onResetCrop = { reset = true },
                    onRotate90 = {},
                    onFlipHorizontal = {},
                    onToggleAspectLock = {},
                    onReplace = {},
                    onDelete = {},
                )
            }
        }

        composeRule.onNodeWithTag("image_crop_cancel")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.onNodeWithText("Reset")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.onNodeWithTag("image_crop_apply")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(cancelled)
        assertTrue(reset)
        assertTrue(applied)
    }

    @Test
    fun hitTestEditPageTarget_prioritizesImageOverTextOverVectorAndSkipsBackdrops() {
        val textBlock = PdfTextBlock(
            id = "t1",
            pageIndex = 0,
            text = "Hello",
            x = 100f,
            y = 100f,
            width = 120f,
            height = 24f,
            fontSize = 14f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val imageBlock = PdfImageBlock(
            id = "i1",
            pageIndex = 0,
            resourceName = "Im1",
            x = 90f,
            y = 90f,
            width = 180f,
            height = 140f,
        )
        val vectorBlock = PdfVectorBlock(
            id = "v1",
            pageIndex = 0,
            leftPt = 80f,
            topPt = 80f,
            rightPt = 300f,
            bottomPt = 260f,
        )

        // Point inside text + image + vector -> image wins (added images render on top of text)
        assertEquals(
            EditPageHitTarget.Image(imageBlock),
            hitTestEditPageTarget(
                ptX = 120f,
                ptY = 110f,
                minHitSizePt = 24f,
                textBlocks = listOf(textBlock),
                nonBackdropImages = listOf(imageBlock),
                nonBackdropVectors = listOf(vectorBlock),
                editTool = EditTool.Select,
                hasNewTextDraft = false,
            ),
        )
        // Point inside text + vector (outside image) -> text wins
        assertEquals(
            EditPageHitTarget.Text(textBlock),
            hitTestEditPageTarget(
                ptX = 120f,
                ptY = 110f,
                minHitSizePt = 24f,
                textBlocks = listOf(textBlock),
                nonBackdropImages = emptyList(),
                nonBackdropVectors = listOf(vectorBlock),
                editTool = EditTool.Select,
                hasNewTextDraft = false,
            ),
        )
        // Point inside image + vector (outside text) -> image wins
        assertEquals(
            EditPageHitTarget.Image(imageBlock),
            hitTestEditPageTarget(
                ptX = 240f,
                ptY = 180f,
                minHitSizePt = 24f,
                textBlocks = listOf(textBlock),
                nonBackdropImages = listOf(imageBlock),
                nonBackdropVectors = listOf(vectorBlock),
                editTool = EditTool.Select,
                hasNewTextDraft = false,
            ),
        )
        // Point inside vector only -> vector wins
        assertEquals(
            EditPageHitTarget.Vector(vectorBlock),
            hitTestEditPageTarget(
                ptX = 290f,
                ptY = 250f,
                minHitSizePt = 24f,
                textBlocks = listOf(textBlock),
                nonBackdropImages = listOf(imageBlock),
                nonBackdropVectors = listOf(vectorBlock),
                editTool = EditTool.Select,
                hasNewTextDraft = false,
            ),
        )
        // Point outside all -> EmptyPage
        assertEquals(
            EditPageHitTarget.EmptyPage,
            hitTestEditPageTarget(
                ptX = 500f,
                ptY = 700f,
                minHitSizePt = 24f,
                textBlocks = listOf(textBlock),
                nonBackdropImages = listOf(imageBlock),
                nonBackdropVectors = listOf(vectorBlock),
                editTool = EditTool.Select,
                hasNewTextDraft = false,
            ),
        )
    }

    @Test
    fun pdfPageItem_gatesAccessibleNodesAndSkipsSiblingRecompositionWhileTyping() {
        val pageInfos = listOf(
            PdfPageInfo(index = 0, widthPt = 612f, heightPt = 792f),
            PdfPageInfo(index = 1, widthPt = 612f, heightPt = 792f),
        )
        val bitmap = Bitmap.createBitmap(200, 260, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val session = PdfDocumentSession.createForTesting(pageInfos = pageInfos, pageBitmap = bitmap)
        val page0Blocks = (0 until 25).map { i ->
            PdfTextBlock(
                id = "p0_b$i",
                pageIndex = 0,
                text = "Paragraph $i content",
                x = 40f,
                y = 40f + i * 28f,
                width = 480f,
                height = 20f,
                fontSize = 12f,
                fontName = "Helvetica",
                lineCount = 1,
            )
        }
        val page1Blocks = listOf(
            PdfTextBlock(
                id = "p1_b0",
                pageIndex = 1,
                text = "Sibling page block",
                x = 40f,
                y = 40f,
                width = 480f,
                height = 20f,
                fontSize = 12f,
                fontName = "Helvetica",
                lineCount = 1,
            ),
        )
        val blocksByPage = mapOf(0 to page0Blocks, 1 to page1Blocks)
        val pageRecompCounts = ConcurrentHashMap<Int, AtomicInteger>()
        lateinit var coordinator: ContentEditingCoordinator

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            val listState = remember { LazyListState() }
            val horizontalScrollState = remember { ScrollState(0) }
            val controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 2 },
                    scope = scope,
                )
            }
            coordinator = rememberContentEditingCoordinator(
                scope = scope,
                textBlocksProvider = { page0Blocks + page1Blocks },
            )
            MattarTheme {
                Box(Modifier.size(width = 360.dp, height = 780.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 2,
                        version = 1,
                        controller = controller,
                    ) { pageIndex, pageWidth, hostScope ->
                        SideEffect {
                            pageRecompCounts.getOrPut(pageIndex) { AtomicInteger(0) }.incrementAndGet()
                        }
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Edit,
                                accessibleInputEnabled = false,
                            ),
                            content = PdfPageContentData(
                                textBlocks = blocksByPage[pageIndex].orEmpty(),
                            ),
                            editing = PdfPageEditingBindings(
                                hostScope = hostScope,
                                coordinator = coordinator,
                            ),
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        // Unified page-level hit overlay exists, while assistive text block nodes are NOT emitted.
        composeRule.onNodeWithTag("page_unified_hit_overlay_0").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription("Text block 1: Paragraph 0 content").assertCountEquals(0)

        // Start in-place editing on page 0 and make one initial edit so hasUnsavedChanges/canUndo are set.
        composeRule.runOnIdle {
            coordinator.selectText(page0Blocks.first(), startInPlaceEditing = true)
            coordinator.updateLiveText("Paragraph 0 content!")
        }
        composeRule.waitForIdle()

        val page0CountBeforeTyping = pageRecompCounts[0]?.get() ?: 0
        val page1CountBeforeTyping = pageRecompCounts[1]?.get() ?: 0

        // Rapid keystrokes must NOT recompose sibling page 1 or outer page 0 container.
        composeRule.runOnIdle {
            coordinator.updateLiveText("Paragraph 0 content! More")
            coordinator.updateLiveText("Paragraph 0 content! More text")
            coordinator.updateLiveText("Paragraph 0 content! More text typed")
        }
        composeRule.waitForIdle()

        assertEquals(
            "Typing in page 0 must not recompose outer page 0 PdfPageItem slot",
            page0CountBeforeTyping,
            pageRecompCounts[0]?.get() ?: 0,
        )
        assertEquals(
            "Typing in page 0 must not recompose sibling page 1",
            page1CountBeforeTyping,
            pageRecompCounts[1]?.get() ?: 0,
        )
        assertTrue(coordinator.selectionState.value.liveText.endsWith("typed"))
    }

    @Test
    fun contentFormatBar_perAttributeMixedStateAnnouncesMixedOnlyForMixedAttributesAndTappingTurnsOn() {
        var latestFormatting: TextFormattingState? = null
        val mixedBoldOnly = TextFormattingState(
            isBold = false,
            isBoldMixed = true,
            isItalic = false,
            isItalicMixed = false,
            isUnderline = false,
            isUnderlineMixed = false,
            isStrikethrough = false,
            isStrikethroughMixed = false,
            hasMixedStyles = true,
        )

        composeRule.setContent {
            MattarTheme {
                ContentFormatBar(
                    formatState = mixedBoldOnly,
                    fontLabel = "Helvetica",
                    onFormatChange = { latestFormatting = it },
                )
            }
        }

        val stateMixed = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Mixed")
        val stateOff = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off")

        composeRule.onNodeWithContentDescription("Bold").assert(stateMixed)
        composeRule.onNodeWithContentDescription("Italic").assert(stateOff)
        composeRule.onNodeWithContentDescription("Underline").assert(stateOff)
        composeRule.onNodeWithContentDescription("Strikethrough").assert(stateOff)

        composeRule.onNodeWithContentDescription("Bold").performClick()
        composeRule.waitForIdle()

        assertEquals(true, latestFormatting?.isBold)
        assertEquals(false, latestFormatting?.isBoldMixed)
    }
}
