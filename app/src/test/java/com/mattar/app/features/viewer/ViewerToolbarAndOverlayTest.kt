package com.mattar.app.features.viewer

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.editor.ContentFormatBar
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.viewport.PageGeometry
import com.mattar.app.features.viewer.viewport.PageOverlayHostScopeImpl
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.ShapeType
import com.mattar.app.model.SignTool
import com.mattar.app.model.TextMarkupType
import com.mattar.app.testing.assertMinTouchTarget48dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class ViewerToolbarAndOverlayTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun floatingToolbarStripMaxWidth_computesExactWidthsForFourAndFiveIcons() {
        assertEquals(202.dp, floatingToolbarStripMaxWidth(4))
        assertEquals(252.dp, floatingToolbarStripMaxWidth(5))
    }

    @Test
    fun annotateToolStrip_fitsFourUnclippedIconsAndExpandsToFiveForStamp() {
        composeRule.setContent {
            MattarTheme {
                AnnotateToolStrip(
                    activeTool = AnnotateTool.Select,
                    highlighterColor = Color.YELLOW,
                    penColor = Color.BLUE,
                    underlineColor = Color.RED,
                    strikeoutColor = Color.RED,
                    shapeColor = Color.BLUE,
                    onSelectTool = { _, _ -> },
                )
            }
        }

        val stripBounds = composeRule.onNodeWithTag("annotate_toolbar_scroll").getUnclippedBoundsInRoot()
        val underlineBounds = composeRule.onNodeWithTag("tool_annotate_underline").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected 4th icon right (${underlineBounds.right}) <= strip right (${stripBounds.right})",
            underlineBounds.right <= stripBounds.right + 0.5.dp,
        )
    }

    @Test
    fun annotateToolStrip_stampSelectionUsesFiveIconWidthWithoutClipping() {
        composeRule.setContent {
            MattarTheme {
                AnnotateToolStrip(
                    activeTool = AnnotateTool.Stamp,
                    highlighterColor = Color.YELLOW,
                    penColor = Color.BLUE,
                    underlineColor = Color.RED,
                    strikeoutColor = Color.RED,
                    shapeColor = Color.BLUE,
                    onSelectTool = { _, _ -> },
                    hasCompanionTuneButton = false,
                )
            }
        }

        val stripBounds = composeRule.onNodeWithTag("annotate_toolbar_scroll").getUnclippedBoundsInRoot()
        val stripWidth = stripBounds.right - stripBounds.left
        assertTrue(
            "Expected 5-icon strip width == 252.dp for Stamp, was $stripWidth",
            stripWidth in 251.dp..253.dp,
        )
        composeRule.onNodeWithTag("tool_annotate_stamp")
            .performScrollTo()
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
    }

    @Test
    fun contentFormatBar_reportsExpandedChangesAndExposes48dpStepperTargetsSideBySide() {
        val expandedEvents = mutableListOf<Boolean>()
        composeRule.setContent {
            MattarTheme {
                ContentFormatBar(
                    formatState = TextFormattingState(fontSize = 14f),
                    fontLabel = "Helvetica",
                    onFormatChange = {},
                    onFormatPanelExpandedChange = { expandedEvents += it },
                )
            }
        }

        composeRule.onNodeWithTag("format_bar_more")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.waitForIdle()

        assertTrue("Expected expanded callback true", expandedEvents.lastOrNull() == true)

        val letterDecrease = composeRule.onNodeWithContentDescription("Decrease Letter spacing")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .getUnclippedBoundsInRoot()
        composeRule.onNodeWithContentDescription("Increase Letter spacing")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
        val lineDecrease = composeRule.onNodeWithContentDescription("Decrease Line spacing")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .getUnclippedBoundsInRoot()
        val lineIncrease = composeRule.onNodeWithContentDescription("Increase Line spacing")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .getUnclippedBoundsInRoot()

        assertTrue(
            "Expected Letter and Line spacing side by side within 360dp width",
            letterDecrease.left < lineDecrease.left && lineIncrease.right <= 360.dp,
        )

        composeRule.onNodeWithTag("format_bar_more").performClick()
        composeRule.waitForIdle()
        assertTrue("Expected expanded callback false", expandedEvents.lastOrNull() == false)
    }

    @Test
    fun imageSelectionActionBar_cropModeScrollsCleanlyAtLargeFontScale() {
        var cancelled = false
        var reset = false
        var applied = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.5f),
            ) {
                MattarTheme {
                    Box(modifier = Modifier.fillMaxWidth()) {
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
            }
        }

        composeRule.onNodeWithTag("image_crop_cancel")
            .performScrollTo()
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.onNodeWithText("Reset")
            .performScrollTo()
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.onNodeWithTag("image_crop_apply")
            .performScrollTo()
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(cancelled)
        assertTrue(reset)
        assertTrue(applied)
    }

    @Test
    fun editableTextMarkupOverlay_exposes48dpTapTargetAndClampsPillAtLargeFontScale() {
        val tinyHighlight = PdfTextMarkupAnnotation(
            id = "hl_tiny",
            pageIndex = 0,
            type = TextMarkupType.HIGHLIGHT,
            x = 300f,
            y = 400f,
            width = 8f,
            height = 8f,
            color = Color.YELLOW,
            opacity = 0.4f,
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            val largeFontDensity = Density(baseDensity.density, fontScale = 1.5f)
            val hostScope = PageOverlayHostScopeImpl(
                pageIndex = 0,
                pageWidthDp = 360.dp,
                pageHeightDp = 640.dp,
                scaleFactor = with(largeFontDensity) { 1.dp.toPx() },
                zoom = 1f,
                density = largeFontDensity,
                geometry = PageGeometry(pageIndex = 0, widthPt = 360f, heightPt = 640f),
            )
            CompositionLocalProvider(
                LocalDensity provides largeFontDensity,
            ) {
                MattarTheme {
                    Box(modifier = Modifier.size(360.dp, 640.dp)) {
                        EditableTextMarkupOverlay(
                            markups = listOf(tinyHighlight),
                            selectedMarkupId = tinyHighlight.id,
                            hostScope = hostScope,
                            pageWidthDp = 360.dp,
                            pageHeightDp = 640.dp,
                            onSelectMarkup = {},
                            onRecolorMarkup = { _, _ -> },
                            onDeleteMarkup = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("markup_target_hl_tiny")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()

        val pillBounds = composeRule.onNodeWithTag("markup_action_pill")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Expected markup pill left >= 0.dp, was ${pillBounds.left}", pillBounds.left >= 0.dp)
        assertTrue("Expected markup pill right <= 360.dp, was ${pillBounds.right}", pillBounds.right <= 360.dp)
    }

    @Test
    fun standaloneOverlayHandles_meet48dpMinimumTouchTargets() {
        val sigBitmap = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        val textDraft = NewTextDraft(
            pageIndex = 0,
            xPt = 60f,
            yPt = 500f,
            widthPt = 160f,
            text = "Hello",
        )
        val sigDraft = PendingSignatureDraft(
            pageIndex = 0,
            bitmap = sigBitmap,
            xPt = 80f,
            yPt = 200f,
            widthPt = 120f,
            heightPt = 60f,
        )

        composeRule.setContent {
            val density = LocalDensity.current
            val hostScope = PageOverlayHostScopeImpl(
                pageIndex = 0,
                pageWidthDp = 360.dp,
                pageHeightDp = 640.dp,
                scaleFactor = with(density) { 1.dp.toPx() },
                zoom = 1f,
                density = density,
                geometry = PageGeometry(pageIndex = 0, widthPt = 360f, heightPt = 640f),
            )
            MattarTheme {
                Box(modifier = Modifier.size(360.dp, 640.dp)) {
                    LiveAddTextOverlay(
                        draft = textDraft,
                        hostScope = hostScope,
                        onDraftChange = {},
                    )
                    SignatureDraftOverlay(
                        draft = sigDraft,
                        hostScope = hostScope,
                        onDraftChange = {},
                        onConfirm = {},
                        onCancel = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("live_add_text_width_handle")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
        composeRule.onNodeWithTag("signature_draft_resize_handle")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
    }

    @Test
    fun hitTestRectBoxHandle_supportsOutward24dpReachAndPreservesCentralMove() {
        val pad = 24f
        val visualW = 60f
        val visualH = 40f
        val hitRadiusPx = 24f

        // Outward top-left touch (inside the 24px outward padding) still hits TopLeft
        assertEquals(
            InkHandle.TopLeft,
            hitTestRectBoxHandle(
                touchX = 4f,
                touchY = 4f,
                visualW = visualW,
                visualH = visualH,
                padPx = pad,
                hitRadiusPx = hitRadiusPx,
            ),
        )
        // Outward bottom-right touch still hits BottomRight
        assertEquals(
            InkHandle.BottomRight,
            hitTestRectBoxHandle(
                touchX = pad + visualW + 20f,
                touchY = pad + visualH + 20f,
                visualW = visualW,
                visualH = visualH,
                padPx = pad,
                hitRadiusPx = hitRadiusPx,
            ),
        )
        // Center of the rect hits Move
        assertEquals(
            InkHandle.Move,
            hitTestRectBoxHandle(
                touchX = pad + visualW / 2f,
                touchY = pad + visualH / 2f,
                visualW = visualW,
                visualH = visualH,
                padPx = pad,
                hitRadiusPx = hitRadiusPx,
            ),
        )
    }

    @Test
    fun hitTestImageHandles_supportOutwardReachAndCentralMove() {
        val boxW = 80f
        val boxH = 60f
        val topOffsetPx = 36f
        val hitRadiusPx = 24f
        val rotateClearancePx = 12f

        // Outward top-left corner touch (localX = -20f, localY = -20f) hits TopLeft
        assertEquals(
            ImageDragHandle.TopLeft,
            hitTestImageHandle(
                localX = -20f,
                localY = -20f,
                startY = topOffsetPx - 20f,
                boxW = boxW,
                boxH = boxH,
                topOffsetPx = topOffsetPx,
                hitRadiusPx = hitRadiusPx,
                rotateClearancePx = rotateClearancePx,
            ),
        )
        // Center of the image hits Move
        assertEquals(
            ImageDragHandle.Move,
            hitTestImageHandle(
                localX = boxW / 2f,
                localY = boxH / 2f,
                startY = topOffsetPx + boxH / 2f,
                boxW = boxW,
                boxH = boxH,
                topOffsetPx = topOffsetPx,
                hitRadiusPx = hitRadiusPx,
                rotateClearancePx = rotateClearancePx,
            ),
        )
        // Crop handle outward top-left touch hits TopLeft
        assertEquals(
            ImageDragHandle.TopLeft,
            hitTestImageCropHandle(
                localX = -18f,
                localY = -18f,
                cl = 0f,
                ct = 0f,
                cr = boxW,
                cb = boxH,
                hitRadiusPx = hitRadiusPx,
            ),
        )
        // Center of crop region hits Move
        assertEquals(
            ImageDragHandle.Move,
            hitTestImageCropHandle(
                localX = boxW / 2f,
                localY = boxH / 2f,
                cl = 0f,
                ct = 0f,
                cr = boxW,
                cb = boxH,
                hitRadiusPx = hitRadiusPx,
            ),
        )
    }

    @Test
    fun resolveAutoSelectedAddedImage_returnsOnlyNewImageOnTargetPage() {
        val existing = PdfImageBlock(
            id = "img_old",
            pageIndex = 1,
            x = 10f,
            y = 10f,
            width = 100f,
            height = 100f,
            resourceName = "Im0",
        )
        val added = PdfImageBlock(
            id = "img_new",
            pageIndex = 1,
            x = 40f,
            y = 40f,
            width = 120f,
            height = 120f,
            resourceName = "Im1",
        )
        val otherPage = PdfImageBlock(
            id = "img_other",
            pageIndex = 2,
            x = 20f,
            y = 20f,
            width = 80f,
            height = 80f,
            resourceName = "Im2",
        )

        assertEquals(
            added,
            resolveAutoSelectedAddedImage(
                pageIndex = 1,
                imageBlocks = listOf(existing, added, otherPage),
                knownIds = setOf("img_old"),
            ),
        )
        assertNull(
            resolveAutoSelectedAddedImage(
                pageIndex = 1,
                imageBlocks = listOf(existing, added, otherPage),
                knownIds = setOf("img_old", "img_new"),
            ),
        )
    }

    @Test
    fun annotateStylePopover_scrollsVerticallyAndHorizontallyInTightViewport() {
        var pickedPenColor: Int? = null

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.width(300.dp)) {
                    AnnotateStylePopover(
                        tool = AnnotateTool.Pen,
                        penColor = 0xFF111827.toInt(),
                        penWidth = 3f,
                        penOpacity = 1f,
                        highlighterColor = 0xFFFFEB3B.toInt(),
                        highlighterWidth = 14f,
                        highlighterOpacity = 0.4f,
                        underlineColor = 0xFF2563EB.toInt(),
                        strikeoutColor = 0xFFDC2626.toInt(),
                        shapeColor = 0xFF2563EB.toInt(),
                        shapeWidth = 2f,
                        shapeType = ShapeType.Rectangle,
                        onPenColor = { pickedPenColor = it },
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
                        maxHeight = 180.dp,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Vertical scroll reaches bottom opacity slider inside 180dp max height
        composeRule.onNodeWithTag("annotate_opacity_slider")
            .performScrollTo()
            .assertIsDisplayed()

        // Horizontal scroll reaches trailing 6th swatch in 300dp split-screen width with 48dp target
        composeRule.onNodeWithTag("annotate_color_orange")
            .performScrollTo()
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        assertTrue(pickedPenColor != null)
    }

    @Test
    fun signStylePopover_scrollsVerticallyAndHorizontallyInTightViewport() {
        var pickedSignColor: Int? = null

        composeRule.setContent {
            MattarTheme {
                Box(modifier = Modifier.width(260.dp)) {
                    SignStylePopover(
                        signTool = SignTool.Check,
                        signDateFormat = "yyyy-MM-dd",
                        signMarkColor = 0xFF111827.toInt(),
                        onSelectSignTool = {},
                        onSelectDateFormat = {},
                        onSelectMarkColor = { pickedSignColor = it },
                        onClose = {},
                        maxHeight = 160.dp,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sign_color_green")
            .performScrollTo()
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .performClick()
        assertTrue(pickedSignColor != null)
    }

    @Test
    fun editableTextMarkupOverlay_keepsDeletePinnedAndTappableOnNarrowViewport() {
        var deleted = false
        val markup = PdfTextMarkupAnnotation(
            id = "mk_narrow",
            pageIndex = 0,
            type = TextMarkupType.HIGHLIGHT,
            x = 120f,
            y = 200f,
            width = 80f,
            height = 18f,
            color = Color.YELLOW,
            opacity = 0.4f,
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            val largeFontDensity = Density(baseDensity.density, fontScale = 2.0f)
            val hostScope = PageOverlayHostScopeImpl(
                pageIndex = 0,
                pageWidthDp = 320.dp,
                pageHeightDp = 640.dp,
                scaleFactor = with(largeFontDensity) { 1.dp.toPx() },
                zoom = 1f,
                density = largeFontDensity,
                geometry = PageGeometry(pageIndex = 0, widthPt = 320f, heightPt = 640f),
            )
            CompositionLocalProvider(LocalDensity provides largeFontDensity) {
                MattarTheme {
                    Box(modifier = Modifier.size(320.dp, 640.dp)) {
                        EditableTextMarkupOverlay(
                            markups = listOf(markup),
                            selectedMarkupId = markup.id,
                            hostScope = hostScope,
                            pageWidthDp = 320.dp,
                            pageHeightDp = 640.dp,
                            onSelectMarkup = {},
                            onRecolorMarkup = { _, _ -> },
                            onDeleteMarkup = { deleted = true },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val pillBounds = composeRule.onNodeWithTag("markup_action_pill")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Pill left >= 0.dp", pillBounds.left >= 0.dp)
        assertTrue("Pill right <= 320.dp, was ${pillBounds.right}", pillBounds.right <= 320.dp)

        // Delete is pinned outside horizontal scroll and immediately visible/tappable
        val deleteBounds = composeRule.onNodeWithTag("markup_action_delete")
            .assertIsDisplayed()
            .assertMinTouchTarget48dp()
            .getUnclippedBoundsInRoot()
        assertTrue("Delete right <= pill right", deleteBounds.right <= pillBounds.right + 1.dp)
        composeRule.onNodeWithTag("markup_action_delete").performClick()
        assertTrue(deleted)
    }

    @Test
    fun signatureDraftOverlay_flipsPillBelowAtTopEdgeClampsAtRightEdgeAndSupportsCustomActions() {
        val sigBitmap = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        var draft by mutableStateOf(
            PendingSignatureDraft(
                pageIndex = 0,
                bitmap = sigBitmap,
                xPt = 250f,
                yPt = 10f,
                widthPt = 100f,
                heightPt = 50f,
            ),
        )
        var confirmed = false
        var cancelled = false

        composeRule.setContent {
            val density = LocalDensity.current
            val hostScope = PageOverlayHostScopeImpl(
                pageIndex = 0,
                pageWidthDp = 360.dp,
                pageHeightDp = 640.dp,
                scaleFactor = with(density) { 1.dp.toPx() },
                zoom = 1f,
                density = density,
                geometry = PageGeometry(pageIndex = 0, widthPt = 360f, heightPt = 640f),
            )
            MattarTheme {
                Box(modifier = Modifier.size(360.dp, 640.dp)) {
                    SignatureDraftOverlay(
                        draft = draft,
                        hostScope = hostScope,
                        onDraftChange = { draft = it },
                        onConfirm = { confirmed = true },
                        onCancel = { cancelled = true },
                        pageWidthDp = 360.dp,
                        pageHeightDp = 640.dp,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val boxBounds = composeRule.onNodeWithTag("signature_draft_box")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val pillBounds = composeRule.onNodeWithTag("signature_draft_actions")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        // Signature box stays at draft.yPt (~10dp), not shifted down
        assertTrue("Expected signature box top near 10.dp, was ${boxBounds.top}", boxBounds.top in 9.dp..11.dp)
        // Pill flips below the signature box near the top edge and clamps inside 360dp page width
        assertTrue("Expected actions pill below signature box (${pillBounds.top} >= ${boxBounds.bottom})", pillBounds.top >= boxBounds.bottom)
        assertTrue("Expected actions pill right <= 360.dp, was ${pillBounds.right}", pillBounds.right <= 360.dp)

        // Verify TalkBack custom actions nudge, aspect-locked resize, confirm, and cancel
        val semanticsNode = composeRule.onNodeWithTag("signature_draft_box").fetchSemanticsNode()
        val actions = semanticsNode.config[SemanticsActions.CustomActions]
        val actionMap = actions.associateBy { it.label }

        val origX = draft.xPt
        val origY = draft.yPt
        actionMap.getValue("Move left").action()
        composeRule.waitForIdle()
        assertEquals(origX - 12f, draft.xPt, 0.01f)

        actionMap.getValue("Move down").action()
        composeRule.waitForIdle()
        assertEquals(origY + 12f, draft.yPt, 0.01f)

        val origAspect = draft.widthPt / draft.heightPt
        val origW = draft.widthPt
        actionMap.getValue("Grow").action()
        composeRule.waitForIdle()
        assertTrue("Expected width to grow", draft.widthPt > origW)
        assertEquals(origAspect, draft.widthPt / draft.heightPt, 0.05f)

        val grownW = draft.widthPt
        actionMap.getValue("Shrink").action()
        composeRule.waitForIdle()
        assertTrue("Expected width to shrink", draft.widthPt < grownW)
        assertEquals(origAspect, draft.widthPt / draft.heightPt, 0.05f)

        actionMap.getValue("Place signature").action()
        assertTrue(confirmed)

        actionMap.getValue("Cancel signature").action()
        assertTrue(cancelled)
    }
}
