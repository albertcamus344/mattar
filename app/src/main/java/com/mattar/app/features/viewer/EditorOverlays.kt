package com.mattar.app.features.viewer

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.mattar.app.R
import com.mattar.app.designsystem.components.AccessibleColorSwatch
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.MattarEditorSwatches
import com.mattar.app.designsystem.theme.contrastInkFor
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.viewport.PageOverlayHostScope
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfFreeTextAnnotation
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfTrackedFormMark
import com.mattar.app.model.ShapeType
import com.mattar.app.model.SignTool
import com.mattar.app.model.TextAlignment
import com.mattar.app.model.formatSignDate
import com.mattar.app.pdf.PdfDocumentOperations
import java.time.Instant
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import androidx.compose.foundation.Canvas as ComposeCanvas

// =================================================================================================
// 0. Shared Overlay Keyboard Navigation
// =================================================================================================

internal fun Modifier.overlayKeyboardNavigation(
    enabled: Boolean = true,
    canTransform: Boolean = true,
    onMove: (dxPt: Float, dyPt: Float) -> Unit,
    onResize: ((scaleFactor: Float) -> Unit)? = null,
    onConfirmOrToggle: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    stepPt: Float = 12f,
): Modifier = onKeyEvent { event ->
    if (!enabled || event.type != KeyEventType.KeyUp) return@onKeyEvent false
    when (event.key) {
        Key.Enter, Key.NumPadEnter -> {
            if (onConfirmOrToggle != null) {
                onConfirmOrToggle()
                true
            } else {
                false
            }
        }
        Key.DirectionUp -> {
            if (canTransform) {
                onMove(0f, -stepPt)
                true
            } else {
                false
            }
        }
        Key.DirectionDown -> {
            if (canTransform) {
                onMove(0f, stepPt)
                true
            } else {
                false
            }
        }
        Key.DirectionLeft -> {
            if (canTransform) {
                onMove(-stepPt, 0f)
                true
            } else {
                false
            }
        }
        Key.DirectionRight -> {
            if (canTransform) {
                onMove(stepPt, 0f)
                true
            } else {
                false
            }
        }
        Key.Equals, Key.Plus, Key.NumPadAdd -> {
            if (canTransform && onResize != null) {
                onResize(1.15f)
                true
            } else {
                false
            }
        }
        Key.Minus, Key.NumPadSubtract -> {
            if (canTransform && onResize != null) {
                onResize(0.85f)
                true
            } else {
                false
            }
        }
        Key.Escape -> {
            if (canTransform && onDismiss != null) {
                onDismiss()
                true
            } else {
                false
            }
        }
        Key.Delete, Key.Backspace -> {
            if (canTransform && onDelete != null) {
                onDelete()
                true
            } else {
                false
            }
        }
        else -> false
    }
}

// =================================================================================================
// 1. Live In-Place New Text Draft + On-Canvas Overlay
// =================================================================================================

data class NewTextDraft(
    val pageIndex: Int,
    val xPt: Float,
    val yPt: Float,
    val widthPt: Float,
    val text: String = "",
    val formatting: TextFormattingState = TextFormattingState(
        fontSize = 14f,
        color = 0xFF1A1A1E.toInt(),
        fontName = "Helvetica",
        lineSpacingScale = 1.25f,
    ),
    val id: String = java.util.UUID.randomUUID().toString(),
)

@Composable
fun LiveAddTextOverlay(
    draft: NewTextDraft,
    hostScope: PageOverlayHostScope,
    onDraftChange: (NewTextDraft) -> Unit,
    keyboardRequestNonce: Int = 0,
    formatPanelExpanded: Boolean = false,
    formatPanelRequestNonce: Int = 0,
    pageColorTheme: com.mattar.app.model.PdfPageColorTheme = com.mattar.app.model.PdfPageColorTheme.DAY,
) {
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val s = hostScope.scaleFactor
    val pageW = hostScope.geometry.widthPt
    val pageH = hostScope.geometry.heightPt

    LaunchedEffect(draft.id, keyboardRequestNonce) {
        kotlinx.coroutines.yield()
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
    }

    LaunchedEffect(
        draft.id,
        imeBottomPx,
        draft.text.length,
        keyboardRequestNonce,
        formatPanelExpanded,
        formatPanelRequestNonce,
    ) {
        kotlinx.coroutines.delay(60)
        runCatching { bringIntoViewRequester.bringIntoView() }
        if (formatPanelExpanded) {
            kotlinx.coroutines.delay(220)
            runCatching { bringIntoViewRequester.bringIntoView() }
        }
    }

    val boxLeftDp = hostScope.toScreenDp(draft.xPt)
    val boxTopDp = hostScope.toScreenDp(draft.yPt)
    val boxWidthDp = hostScope.toScreenDp(draft.widthPt).coerceAtLeast(90.dp)

    val fontSizeSp = with(density) { (draft.formatting.fontSize * s).toSp() }
    val lineHeightSp = with(density) { (draft.formatting.fontSize * draft.formatting.lineSpacingScale * s).toSp() }
    val letterSpacingSp = with(density) { (draft.formatting.letterSpacingPt * s).toSp() }
    val fontFamily = when {
        draft.formatting.fontName.contains("Times", ignoreCase = true) ||
            draft.formatting.fontName.contains("Serif", ignoreCase = true) -> FontFamily.Serif
        draft.formatting.fontName.contains("Courier", ignoreCase = true) ||
            draft.formatting.fontName.contains("Mono", ignoreCase = true) -> FontFamily.Monospace
        else -> FontFamily.SansSerif
    }
    val textDecoration = when {
        draft.formatting.isUnderline && draft.formatting.isStrikethrough ->
            TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
        draft.formatting.isUnderline -> TextDecoration.Underline
        draft.formatting.isStrikethrough -> TextDecoration.LineThrough
        else -> TextDecoration.None
    }
    val textAlign = when (draft.formatting.alignment) {
        TextAlignment.Center -> TextAlign.Center
        TextAlignment.Right -> TextAlign.End
        TextAlignment.Justified -> TextAlign.Justify
        else -> TextAlign.Start
    }
    val pageThemeTokens = com.mattar.app.designsystem.theme.PdfPageThemeTokens.forTheme(pageColorTheme)
    val rawTextColor = Color(draft.formatting.color or (0xFF shl 24))
    val textColor = transformColorForPageTheme(rawTextColor, pageColorTheme)
    val bgHighlight = draft.formatting.highlightColor?.let {
        transformColorForPageTheme(Color(it or (0xFF shl 24)), pageColorTheme)
    }
    val draftBoxBackground = bgHighlight ?: pageThemeTokens.pageContainer.copy(alpha = 0.88f)
    val placeholderColor = contrastInkFor(draftBoxBackground).copy(alpha = 0.62f)
    val latestDraft by rememberUpdatedState(draft)
    val latestOnDraftChange by rememberUpdatedState(onDraftChange)

    val moveUpLabel = stringResource(R.string.action_move_up)
    val moveDownLabel = stringResource(R.string.action_move_down)
    val moveLeftLabel = stringResource(R.string.action_move_left)
    val moveRightLabel = stringResource(R.string.action_move_right)
    val growLabel = stringResource(R.string.action_grow)
    val shrinkLabel = stringResource(R.string.action_shrink)
    val resizeWidthCd = stringResource(R.string.action_resize_width_cd)
    val widenLabel = stringResource(R.string.action_widen_text_box)
    val narrowLabel = stringResource(R.string.action_narrow_text_box)

    val placeHandleAbove = boxTopDp >= 52.dp
    val containerTopDp = if (placeHandleAbove) boxTopDp - 52.dp else boxTopDp

    @Composable
    fun MoveHandle() {
        val moveTextBoxCd = stringResource(R.string.viewer_overlay_move_text_box_cd)
        // Compact circular move-arrows badge with 48dp hit target and non-gesture customActions
        Box(
            modifier = Modifier
                .size(48.dp)
                .focusable()
                .semantics {
                    contentDescription = moveTextBoxCd
                    role = Role.Button
                    customActions = listOf(
                        CustomAccessibilityAction(moveUpLabel) {
                            val cur = latestDraft
                            latestOnDraftChange(cur.copy(yPt = (cur.yPt - 12f).coerceIn(12f, (pageH - 24f).coerceAtLeast(12f))))
                            true
                        },
                        CustomAccessibilityAction(moveDownLabel) {
                            val cur = latestDraft
                            latestOnDraftChange(cur.copy(yPt = (cur.yPt + 12f).coerceIn(12f, (pageH - 24f).coerceAtLeast(12f))))
                            true
                        },
                        CustomAccessibilityAction(moveLeftLabel) {
                            val cur = latestDraft
                            latestOnDraftChange(cur.copy(xPt = (cur.xPt - 12f).coerceIn(12f, (pageW - 60f).coerceAtLeast(12f))))
                            true
                        },
                        CustomAccessibilityAction(moveRightLabel) {
                            val cur = latestDraft
                            latestOnDraftChange(cur.copy(xPt = (cur.xPt + 12f).coerceIn(12f, (pageW - 60f).coerceAtLeast(12f))))
                            true
                        },
                        CustomAccessibilityAction(growLabel) {
                            val cur = latestDraft
                            val maxW = (pageW - cur.xPt - 12f).coerceAtLeast(72f)
                            latestOnDraftChange(cur.copy(widthPt = (cur.widthPt + 24f).coerceIn(72f, maxW)))
                            true
                        },
                        CustomAccessibilityAction(shrinkLabel) {
                            val cur = latestDraft
                            val maxW = (pageW - cur.xPt - 12f).coerceAtLeast(72f)
                            latestOnDraftChange(cur.copy(widthPt = (cur.widthPt - 24f).coerceIn(72f, maxW)))
                            true
                        },
                    )
                }
                .pointerInput(draft.id, s) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        val cur = latestDraft
                        val nx = (cur.xPt + dragAmount.x / s).coerceIn(12f, (pageW - 60f).coerceAtLeast(12f))
                        val ny = (cur.yPt + dragAmount.y / s).coerceIn(12f, (pageH - 24f).coerceAtLeast(12f))
                        latestOnDraftChange(cur.copy(xPt = nx, yPt = ny))
                    }
                }
                .testTag("live_add_text_move_handle"),
            contentAlignment = if (placeHandleAbove) Alignment.BottomStart else Alignment.TopStart,
        ) {
            Surface(
                shape = CircleShape,
                color = scheme.primary,
                contentColor = scheme.onPrimary,
                shadowElevation = 4.dp,
                modifier = Modifier.size(28.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = MaterialSymbols.OpenWith,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .zIndex(35f)
            .offset(x = boxLeftDp, y = containerTopDp)
            .width(boxWidthDp + 48.dp)
            .padding(bottom = 44.dp)
            .bringIntoViewRequester(bringIntoViewRequester)
            .semantics {
                isTraversalGroup = true
                traversalIndex = 2f
            },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (placeHandleAbove) {
                MoveHandle()
                Spacer(Modifier.height(4.dp))
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 32.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(draftBoxBackground)
                        .border(1.5.dp, scheme.primary, MaterialTheme.shapes.extraSmall)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            runCatching { focusRequester.requestFocus() }
                            keyboardController?.show()
                        }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    BasicTextField(
                        value = draft.text,
                        onValueChange = { latestOnDraftChange(latestDraft.copy(text = it)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .testTag("live_add_text_input"),
                        textStyle = TextStyle(
                            color = textColor,
                            fontSize = fontSizeSp,
                            lineHeight = lineHeightSp,
                            letterSpacing = letterSpacingSp,
                            fontFamily = fontFamily,
                            fontWeight = if (draft.formatting.isBold) FontWeight.Bold else FontWeight.Normal,
                            fontStyle = if (draft.formatting.isItalic) FontStyle.Italic else FontStyle.Normal,
                            textDecoration = textDecoration,
                            textAlign = textAlign,
                        ),
                        cursorBrush = SolidColor(scheme.primary),
                        decorationBox = { innerTextField ->
                            if (draft.text.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.editor_type_here_placeholder),
                                    style = TextStyle(
                                        color = placeholderColor,
                                        fontSize = fontSizeSp,
                                        fontFamily = fontFamily,
                                    ),
                                )
                            }
                            innerTextField()
                        },
                    )
                }

                // Right-edge width resize handle (48dp touch target, compact 6x20dp visual pill)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .focusable()
                        .semantics {
                            contentDescription = resizeWidthCd
                            role = Role.Button
                            customActions = listOf(
                                CustomAccessibilityAction(widenLabel) {
                                    val cur = latestDraft
                                    val maxW = (pageW - cur.xPt - 12f).coerceAtLeast(72f)
                                    latestOnDraftChange(cur.copy(widthPt = (cur.widthPt + 24f).coerceIn(72f, maxW)))
                                    true
                                },
                                CustomAccessibilityAction(narrowLabel) {
                                    val cur = latestDraft
                                    val maxW = (pageW - cur.xPt - 12f).coerceAtLeast(72f)
                                    latestOnDraftChange(cur.copy(widthPt = (cur.widthPt - 24f).coerceIn(72f, maxW)))
                                    true
                                },
                            )
                        }
                        .testTag("live_add_text_width_handle")
                        .pointerInput(draft.id, s) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                val cur = latestDraft
                                val maxW = (pageW - cur.xPt - 12f).coerceAtLeast(72f)
                                val nextW = (cur.widthPt + dragAmount.x / s).coerceIn(72f, maxW)
                                latestOnDraftChange(cur.copy(widthPt = nextW))
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 6.dp, height = 20.dp)
                            .clip(CircleShape)
                            .background(scheme.primary),
                    )
                }
            }

            if (!placeHandleAbove) {
                Spacer(Modifier.height(4.dp))
                MoveHandle()
            }
        }
    }
}

// =================================================================================================
// 2. Selectable / Movable / Resizable / Deletable Drawn Ink Stroke Overlay
// =================================================================================================

internal enum class InkHandle { Move, Rotate, TopLeft, TopRight, BottomLeft, BottomRight }

internal fun normalizeFreeRotationDegrees(degrees: Float): Float {
    if (!degrees.isFinite()) return 0f
    val mod = ((degrees % 360f) + 360f) % 360f
    return if (mod > 180f) mod - 360f else mod
}

/**
 * Hit-tests a rectangular annotation overlay with symmetric outward touch padding [padPx]
 * and optional top rotation handle clearance [rotateStemPx].
 */
internal fun hitTestRectBoxHandle(
    touchX: Float,
    touchY: Float,
    visualW: Float,
    visualH: Float,
    padPx: Float,
    hitRadiusPx: Float,
    rotateStemPx: Float = 0f,
): InkHandle {
    if (rotateStemPx > 0f) {
        val rotCenterX = padPx + visualW / 2f
        val rotCenterY = padPx
        val distToRotate = kotlin.math.hypot(
            (touchX - rotCenterX).toDouble(),
            (touchY - rotCenterY).toDouble(),
        ).toFloat()
        if (distToRotate <= hitRadiusPx) {
            return InkHandle.Rotate
        }
    }
    val minBodyW = min(visualW * 0.4f, hitRadiusPx * 0.85f)
    val minBodyH = min(visualH * 0.4f, hitRadiusPx * 0.85f)
    val inwardX = min(hitRadiusPx, ((visualW - minBodyW) / 2f).coerceAtLeast(4f))
    val inwardY = min(hitRadiusPx, ((visualH - minBodyH) / 2f).coerceAtLeast(4f))
    val localX = touchX - padPx
    val localY = touchY - (padPx + rotateStemPx)
    val nearLeft = localX in -hitRadiusPx..inwardX
    val nearRight = localX in (visualW - inwardX)..(visualW + hitRadiusPx)
    val nearTop = localY in -hitRadiusPx..inwardY
    val nearBottom = localY in (visualH - inwardY)..(visualH + hitRadiusPx)
    return when {
        nearLeft && nearTop -> InkHandle.TopLeft
        nearRight && nearTop -> InkHandle.TopRight
        nearLeft && nearBottom -> InkHandle.BottomLeft
        nearRight && nearBottom -> InkHandle.BottomRight
        else -> InkHandle.Move
    }
}

@Composable
fun EditableInkAnnotationOverlay(
    annotations: List<PdfInkAnnotation>,
    selectedInkId: String?,
    hostScope: PageOverlayHostScope,
    pageWidthDp: Dp,
    interactiveSelection: Boolean,
    onSelectInk: (String?) -> Unit,
    onUpdateInk: (PdfInkAnnotation) -> Unit,
    onDeleteInk: (PdfInkAnnotation) -> Unit,
    onSelectedBodyTapAt: ((ptX: Float, ptY: Float) -> Unit)? = null,
    onStyleInk: ((PdfInkAnnotation) -> Unit)? = null,
) {
    val s = hostScope.scaleFactor

    annotations.forEach { ink ->
        val bounds = remember(ink) { ink.boundsPt() }
        if (bounds.isEmpty && bounds.width() <= 0f && bounds.height() <= 0f) return@forEach

        val preparedStrokes = remember(ink.id, ink.paths, bounds) {
            buildPreparedInkStrokes(ink.paths, bounds)
        }
        val transformMatrix = remember(ink.id) { Matrix() }

        EditableRectBoxOverlay(
            id = ink.id,
            boundsPt = bounds,
            rotationDegrees = ink.rotationDegrees,
            isSelected = selectedInkId == ink.id,
            interactiveSelection = interactiveSelection,
            hostScope = hostScope,
            pageWidthDp = pageWidthDp,
            testTag = "ink_annotation_${ink.id}",
            deleteTestTag = "delete_ink_button",
            accessibilityLabel = "Ink annotation",
            onSelect = onSelectInk,
            onSelectedBodyTapAt = onSelectedBodyTapAt,
            onBoundsCommitted = { oldBounds, newBounds, isMoveOnly ->
                val oldW = max(oldBounds.width(), 1f)
                val oldH = max(oldBounds.height(), 1f)
                val newW = max(newBounds.width(), 1f)
                val newH = max(newBounds.height(), 1f)
                val sx = if (isMoveOnly) 1f else newW / oldW
                val sy = if (isMoveOnly) 1f else newH / oldH
                val strokeScale = if (isMoveOnly) 1f else sqrt(sx * sy).coerceIn(0.4f, 4f)
                val updatedPaths = ink.paths.map { p ->
                    p.copy(
                        strokeWidth = (p.strokeWidth * strokeScale).coerceIn(1f, 48f),
                        points = p.points.map { pt ->
                            InkPoint(
                                x = newBounds.left + (pt.x - oldBounds.left) * sx,
                                y = newBounds.top + (pt.y - oldBounds.top) * sy,
                                pressure = pt.pressure,
                            )
                        },
                    )
                }
                onUpdateInk(ink.copy(paths = updatedPaths))
            },
            onRotationCommitted = { newRotation ->
                onUpdateInk(ink.copy(rotationDegrees = newRotation))
            },
            onStyle = onStyleInk?.let { cb -> { cb(ink) } },
            onDelete = { onDeleteInk(ink) },
        ) { activeRect, activeRot ->
            ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                val pivot = Offset(activeRect.centerX() * s, activeRect.centerY() * s)
                rotate(degrees = activeRot, pivot = pivot) {
                    val oldW = max(bounds.width(), 1f)
                    val oldH = max(bounds.height(), 1f)
                    val newW = max(activeRect.width(), 1f)
                    val newH = max(activeRect.height(), 1f)
                    val sx = newW / oldW
                    val sy = newH / oldH
                    val strokeScale = sqrt(sx * sy).coerceIn(0.4f, 4f)
                    transformMatrix.reset()
                    transformMatrix.setScale(sx * s, sy * s)
                    transformMatrix.postTranslate(activeRect.left * s, activeRect.top * s)
                    preparedStrokes.forEach { prepared ->
                        val sw = (prepared.strokeWidth * strokeScale * s).coerceAtLeast(1.5f)
                        if (prepared.hasVaryingPressure && prepared.normalizedPoints.size >= 2) {
                            val scaleX = sx * s
                            val scaleY = sy * s
                            val offsetX = activeRect.left * s
                            val offsetY = activeRect.top * s
                            val pts = prepared.normalizedPoints
                            val prs = prepared.pressures
                            for (i in 0 until pts.size - 1) {
                                val a = pts[i]
                                val b = pts[i + 1]
                                drawLine(
                                    color = prepared.color,
                                    start = Offset(a.x * scaleX + offsetX, a.y * scaleY + offsetY),
                                    end = Offset(b.x * scaleX + offsetX, b.y * scaleY + offsetY),
                                    strokeWidth = computeVariableStrokeSegmentWidthPx(sw, prs[i], prs[i + 1]),
                                    cap = StrokeCap.Round,
                                    blendMode = prepared.blendMode,
                                )
                            }
                        } else {
                            val drawPath = prepared.drawPath
                            drawPath.rewind()
                            prepared.normalizedPath.asAndroidPath().transform(transformMatrix, drawPath.asAndroidPath())
                            drawPath(
                                path = drawPath,
                                color = prepared.color,
                                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
                                blendMode = prepared.blendMode,
                            )
                        }
                    }
                }
            }
        }
    }
}

internal class PreparedInkStroke(
    val normalizedPath: Path,
    val drawPath: Path,
    val strokeWidth: Float,
    val color: Color,
    val blendMode: BlendMode,
    val normalizedPoints: List<Offset> = emptyList(),
    val pressures: List<Float> = emptyList(),
    val hasVaryingPressure: Boolean = false,
)

internal fun buildPreparedInkStrokes(
    paths: List<InkPath>,
    bounds: RectF,
    pathFactory: () -> Path = { Path() },
): List<PreparedInkStroke> {
    if (paths.isEmpty()) return emptyList()
    val result = ArrayList<PreparedInkStroke>(paths.size)
    for (inkPath in paths) {
        if (inkPath.points.size < 2) continue
        val normalized = pathFactory()
        val p0 = inkPath.points[0]
        normalized.moveTo(p0.x - bounds.left, p0.y - bounds.top)
        for (i in 1 until inkPath.points.size) {
            val pt = inkPath.points[i]
            normalized.lineTo(pt.x - bounds.left, pt.y - bounds.top)
        }
        val rawPressures = inkPath.points.map { it.pressure }
        val varying = hasVaryingPressure(rawPressures)
        val normalizedPoints = if (varying) {
            inkPath.points.map { Offset(it.x - bounds.left, it.y - bounds.top) }
        } else {
            emptyList()
        }
        val alpha = inkPath.opacity.coerceIn(0.15f, 1f)
        result.add(
            PreparedInkStroke(
                normalizedPath = normalized,
                drawPath = pathFactory(),
                strokeWidth = inkPath.strokeWidth,
                color = Color(inkPath.color or (0xFF shl 24)).copy(alpha = alpha),
                blendMode = if (inkPath.isHighlighter) BlendMode.Multiply else BlendMode.SrcOver,
                normalizedPoints = normalizedPoints,
                pressures = if (varying) rawPressures else emptyList(),
                hasVaryingPressure = varying,
            ),
        )
    }
    return result
}

@Composable
private fun AnnotationFloatingDeletePill(
    boxLeftDp: Dp,
    boxTopDp: Dp,
    boxWidthDp: Dp,
    boxHeightDp: Dp,
    pageWidthDp: Dp,
    pageHeightDp: Dp,
    hostScope: PageOverlayHostScope,
    sizeKey: Any? = Unit,
    anchorTopClearanceDp: Dp = 0.dp,
    deleteTestTag: String,
    onStyle: (() -> Unit)? = null,
    onDelete: () -> Unit,
    onDone: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    FloatingOverlayActionPill(
        anchorLeftDp = boxLeftDp,
        anchorTopDp = boxTopDp,
        anchorWidthDp = boxWidthDp,
        anchorHeightDp = boxHeightDp,
        pageWidthDp = pageWidthDp,
        pageHeightDp = pageHeightDp,
        hostScope = hostScope,
        zIndex = 32f,
        fallbackWidthDp = if (onStyle != null) 220f else 160f,
        fallbackHeightDp = 52f,
        anchorTopClearanceDp = anchorTopClearanceDp,
        sizeKey = sizeKey,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (onStyle != null) {
            PillActionItem(
                label = stringResource(R.string.action_style),
                contentColor = scheme.onSurface,
                isBold = true,
                testTag = "annotation_style_button",
                onClick = onStyle,
            )
        }
        PillActionItem(
            label = stringResource(R.string.common_done),
            contentColor = scheme.primary,
            isBold = true,
            onClick = onDone,
        )
        PillActionItem(
            label = stringResource(R.string.action_delete),
            contentColor = scheme.error,
            isBold = true,
            testTag = deleteTestTag,
            onClick = onDelete,
        )
    }
}

private fun rotatedBoundsPt(rect: RectF, rotationDegrees: Float): RectF {
    val normalized = rotationDegrees % 360f
    if (abs(normalized) < 0.5f) return rect
    val rad = Math.toRadians(normalized.toDouble())
    val c = abs(cos(rad)).toFloat()
    val s = abs(sin(rad)).toFloat()
    val hw = rect.width() / 2f
    val hh = rect.height() / 2f
    val cx = rect.centerX()
    val cy = rect.centerY()
    val newHw = hw * c + hh * s
    val newHh = hw * s + hh * c
    return RectF(cx - newHw, cy - newHh, cx + newHw, cy + newHh)
}

@Composable
private fun EditableRectBoxOverlay(
    id: String,
    boundsPt: RectF,
    rotationDegrees: Float = 0f,
    isSelected: Boolean,
    interactiveSelection: Boolean,
    hostScope: PageOverlayHostScope,
    pageWidthDp: Dp,
    testTag: String,
    deleteTestTag: String,
    accessibilityLabel: String = "Annotation",
    onSelect: (String?) -> Unit,
    onSelectedBodyTapAt: ((ptX: Float, ptY: Float) -> Unit)? = null,
    onBoundsCommitted: (oldBounds: RectF, newBounds: RectF, isMoveOnly: Boolean) -> Unit,
    onRotationCommitted: ((Float) -> Unit)? = null,
    onStyle: (() -> Unit)? = null,
    onDelete: () -> Unit,
    dragPreviewContent: @Composable (activeRectPt: RectF, activeRotationDeg: Float) -> Unit,
) {
    if (!interactiveSelection && !isSelected) return
    val scheme = MaterialTheme.colorScheme
    val s = hostScope.scaleFactor
    val pageW = hostScope.geometry.widthPt
    val pageH = hostScope.geometry.heightPt
    val padPt = 8f
    var focused by remember(id) { mutableStateOf(false) }

    val moveUpLabel = stringResource(R.string.action_move_up)
    val moveDownLabel = stringResource(R.string.action_move_down)
    val moveLeftLabel = stringResource(R.string.action_move_left)
    val moveRightLabel = stringResource(R.string.action_move_right)
    val growLabel = stringResource(R.string.action_grow)
    val shrinkLabel = stringResource(R.string.action_shrink)
    val rotate90Label = stringResource(R.string.action_rotate_90)
    val deleteLabel = stringResource(R.string.action_delete)

    var dragHandle by remember(id) { mutableStateOf<InkHandle?>(null) }
    var dragLeftPt by remember(id) { mutableFloatStateOf(boundsPt.left) }
    var dragTopPt by remember(id) { mutableFloatStateOf(boundsPt.top) }
    var dragRightPt by remember(id) { mutableFloatStateOf(boundsPt.right) }
    var dragBottomPt by remember(id) { mutableFloatStateOf(boundsPt.bottom) }
    var dragRotationDeg by remember(id) { mutableFloatStateOf(rotationDegrees) }
    var rotateStartPointerAngleDeg by remember(id) { mutableFloatStateOf(0f) }
    var rotateStartBaseDeg by remember(id) { mutableFloatStateOf(rotationDegrees) }

    val latestBounds by rememberUpdatedState(boundsPt)
    val latestRotation by rememberUpdatedState(rotationDegrees)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestOnSelectedBodyTapAt by rememberUpdatedState(onSelectedBodyTapAt)
    val latestOnBoundsCommitted by rememberUpdatedState(onBoundsCommitted)
    val latestOnRotationCommitted by rememberUpdatedState(onRotationCommitted)
    val latestOnDelete by rememberUpdatedState(onDelete)
    val activeRect = if (dragHandle != null) {
        RectF(dragLeftPt, dragTopPt, dragRightPt, dragBottomPt)
    } else {
        boundsPt
    }
    val activeRotation = if (dragHandle == InkHandle.Rotate) dragRotationDeg else rotationDegrees

    val boxLeftDp = hostScope.toScreenDp(activeRect.left - padPt)
    val boxTopDp = hostScope.toScreenDp(activeRect.top - padPt)
    val boxWidthDp = hostScope.toScreenDp(max(activeRect.width(), 16f) + padPt * 2f).coerceAtLeast(24.dp)
    val boxHeightDp = hostScope.toScreenDp(max(activeRect.height(), 16f) + padPt * 2f).coerceAtLeast(24.dp)
    val rotateStemDp = if (isSelected && onRotationCommitted != null) 28.dp else 0.dp
    val touchPadX = if (isSelected) 24.dp else ((48.dp - boxWidthDp) / 2f).coerceAtLeast(0.dp)
    val touchPadY = if (isSelected) 24.dp else ((48.dp - boxHeightDp) / 2f).coerceAtLeast(0.dp)
    val totalW = boxWidthDp + touchPadX * 2
    val totalH = boxHeightDp + touchPadY * 2 + rotateStemDp
    val pivotFracY = if (totalH.value > 0f) {
        (touchPadY.value + rotateStemDp.value + boxHeightDp.value / 2f) / totalH.value
    } else {
        0.5f
    }

    if (isSelected && dragHandle != null) {
        dragPreviewContent(activeRect, activeRotation)
    }

    val overlayCd = if (isSelected) {
        stringResource(R.string.viewer_overlay_selected_item_cd, accessibilityLabel)
    } else {
        accessibilityLabel
    }
    Box(
        modifier = Modifier
            .zIndex(if (isSelected) 28f else 18f)
            .offset(x = boxLeftDp - touchPadX, y = boxTopDp - touchPadY - rotateStemDp)
            .size(totalW, totalH)
            .graphicsLayer {
                rotationZ = activeRotation
                transformOrigin = TransformOrigin(0.5f, pivotFracY)
            }
            .testTag(testTag)
            .onFocusChanged { focused = it.isFocused }
            .drawBehind {
                if (focused) {
                    val padXPx = touchPadX.toPx()
                    val padYPx = touchPadY.toPx()
                    val stemPx = rotateStemDp.toPx()
                    val visualW = (size.width - padXPx * 2f).coerceAtLeast(1f)
                    val visualH = (size.height - padYPx * 2f - stemPx).coerceAtLeast(1f)
                    drawRect(
                        color = scheme.primary,
                        topLeft = Offset(padXPx, padYPx + stemPx),
                        size = Size(visualW, visualH),
                        style = Stroke(2.dp.toPx()),
                    )
                }
            }
            .semantics {
                contentDescription = overlayCd
                role = Role.Button
                selected = isSelected
                onClick {
                    latestOnSelect(if (isSelected) null else id)
                    true
                }
                customActions = buildList {
                    fun commitClampedMove(dxPt: Float, dyPt: Float) {
                        val b = latestBounds
                        val moved = OverlayBoundsGeometry.clampMove(
                            rect = OverlayRectPt(b.left, b.top, b.right, b.bottom),
                            dxPt = dxPt,
                            dyPt = dyPt,
                            pageWidthPt = pageW,
                            pageHeightPt = pageH,
                        )
                        latestOnBoundsCommitted(b, RectF(moved.left, moved.top, moved.right, moved.bottom), true)
                    }

                    fun commitClampedScale(scaleFactor: Float) {
                        val b = latestBounds
                        val scaled = OverlayBoundsGeometry.scaleFromTopLeft(
                            rect = OverlayRectPt(b.left, b.top, b.right, b.bottom),
                            scaleFactor = scaleFactor,
                            pageWidthPt = pageW,
                            pageHeightPt = pageH,
                            aspectLocked = false,
                            minSpanPt = 16f,
                        )
                        latestOnBoundsCommitted(b, RectF(scaled.left, scaled.top, scaled.right, scaled.bottom), false)
                    }
                    add(
                        CustomAccessibilityAction(moveUpLabel) {
                            commitClampedMove(0f, -12f)
                            true
                        },
                    )
                    add(
                        CustomAccessibilityAction(moveDownLabel) {
                            commitClampedMove(0f, 12f)
                            true
                        },
                    )
                    add(
                        CustomAccessibilityAction(moveLeftLabel) {
                            commitClampedMove(-12f, 0f)
                            true
                        },
                    )
                    add(
                        CustomAccessibilityAction(moveRightLabel) {
                            commitClampedMove(12f, 0f)
                            true
                        },
                    )
                    add(
                        CustomAccessibilityAction(growLabel) {
                            commitClampedScale(1.15f)
                            true
                        },
                    )
                    add(
                        CustomAccessibilityAction(shrinkLabel) {
                            commitClampedScale(0.85f)
                            true
                        },
                    )
                    if (latestOnRotationCommitted != null) {
                        add(
                            CustomAccessibilityAction(rotate90Label) {
                                latestOnRotationCommitted?.invoke(normalizeFreeRotationDegrees(latestRotation + 90f))
                                true
                            },
                        )
                    }
                    add(
                        CustomAccessibilityAction(deleteLabel) {
                            latestOnDelete()
                            true
                        },
                    )
                }
            }
            .overlayKeyboardNavigation(
                canTransform = isSelected,
                onMove = { dxPt, dyPt ->
                    val b = latestBounds
                    val moved = OverlayBoundsGeometry.clampMove(
                        rect = OverlayRectPt(b.left, b.top, b.right, b.bottom),
                        dxPt = dxPt,
                        dyPt = dyPt,
                        pageWidthPt = pageW,
                        pageHeightPt = pageH,
                    )
                    latestOnBoundsCommitted(b, RectF(moved.left, moved.top, moved.right, moved.bottom), true)
                },
                onResize = { scaleFactor ->
                    val b = latestBounds
                    val scaled = OverlayBoundsGeometry.scaleFromTopLeft(
                        rect = OverlayRectPt(b.left, b.top, b.right, b.bottom),
                        scaleFactor = scaleFactor,
                        pageWidthPt = pageW,
                        pageHeightPt = pageH,
                        aspectLocked = false,
                        minSpanPt = 16f,
                    )
                    latestOnBoundsCommitted(b, RectF(scaled.left, scaled.top, scaled.right, scaled.bottom), false)
                },
                onConfirmOrToggle = { latestOnSelect(if (isSelected) null else id) },
                onDismiss = { latestOnSelect(null) },
                onDelete = { latestOnDelete() },
            )
            .focusable()
            .then(
                if (isSelected) {
                    Modifier.pointerInput(id, s) {
                        detectTapGestures { offset ->
                            val callback = latestOnSelectedBodyTapAt
                            if (callback != null) {
                                val pivotX = size.width * 0.5f
                                val pivotY = size.height * pivotFracY
                                val relX = offset.x - pivotX
                                val relY = offset.y - pivotY
                                val rad = Math.toRadians(latestRotation.toDouble())
                                val unrotX = relX * cos(rad) - relY * sin(rad)
                                val unrotY = relX * sin(rad) + relY * cos(rad)
                                val b = latestBounds
                                val safeScale = s.coerceAtLeast(0.001f)
                                callback(
                                    b.centerX() + unrotX.toFloat() / safeScale,
                                    b.centerY() + unrotY.toFloat() / safeScale,
                                )
                            } else {
                                latestOnSelect(null)
                            }
                        }
                    }
                } else {
                    Modifier
                },
            )
            .then(
                if (isSelected) {
                    Modifier.pointerInput(id, s) {
                        detectDragGestures(
                            onDragStart = { start ->
                                val padPx = 24.dp.toPx()
                                val stemPx = rotateStemDp.toPx()
                                val visualW = (size.width - padPx * 2f).coerceAtLeast(1f)
                                val visualH = (size.height - padPx * 2f - stemPx).coerceAtLeast(1f)
                                val b = latestBounds
                                dragLeftPt = b.left
                                dragTopPt = b.top
                                dragRightPt = b.right
                                dragBottomPt = b.bottom
                                dragRotationDeg = latestRotation
                                val detected = hitTestRectBoxHandle(
                                    touchX = start.x,
                                    touchY = start.y,
                                    visualW = visualW,
                                    visualH = visualH,
                                    padPx = padPx,
                                    hitRadiusPx = 24.dp.toPx(),
                                    rotateStemPx = stemPx,
                                )
                                dragHandle = detected
                                if (detected == InkHandle.Rotate) {
                                    val cx = padPx + visualW / 2f
                                    val cy = padPx + stemPx + visualH / 2f
                                    val localAngle = Math.toDegrees(
                                        kotlin.math.atan2((start.y - cy).toDouble(), (start.x - cx).toDouble()),
                                    ).toFloat()
                                    rotateStartBaseDeg = latestRotation
                                    rotateStartPointerAngleDeg = latestRotation + localAngle
                                }
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                val padPx = 24.dp.toPx()
                                val stemPx = rotateStemDp.toPx()
                                val visualW = (size.width - padPx * 2f).coerceAtLeast(1f)
                                val visualH = (size.height - padPx * 2f - stemPx).coerceAtLeast(1f)
                                val dxPt = amount.x / s
                                val dyPt = amount.y / s
                                val minSpan = 16f
                                when (dragHandle) {
                                    InkHandle.Rotate -> {
                                        val cx = padPx + visualW / 2f
                                        val cy = padPx + stemPx + visualH / 2f
                                        val localAngle = Math.toDegrees(
                                            kotlin.math.atan2(
                                                (change.position.y - cy).toDouble(),
                                                (change.position.x - cx).toDouble(),
                                            ),
                                        ).toFloat()
                                        val parentAngle = dragRotationDeg + localAngle
                                        dragRotationDeg = normalizeFreeRotationDegrees(
                                            rotateStartBaseDeg + (parentAngle - rotateStartPointerAngleDeg),
                                        )
                                    }
                                    InkHandle.Move -> {
                                        val rad = Math.toRadians(latestRotation.toDouble())
                                        val cosA = kotlin.math.cos(rad).toFloat()
                                        val sinA = kotlin.math.sin(rad).toFloat()
                                        val pageDx = (amount.x * cosA - amount.y * sinA) / s
                                        val pageDy = (amount.x * sinA + amount.y * cosA) / s
                                        val clamped = OverlayBoundsGeometry.clampMove(
                                            rect = OverlayRectPt(dragLeftPt, dragTopPt, dragRightPt, dragBottomPt),
                                            dxPt = pageDx,
                                            dyPt = pageDy,
                                            pageWidthPt = pageW,
                                            pageHeightPt = pageH,
                                        )
                                        dragLeftPt = clamped.left
                                        dragRightPt = clamped.right
                                        dragTopPt = clamped.top
                                        dragBottomPt = clamped.bottom
                                    }
                                    InkHandle.TopLeft,
                                    InkHandle.TopRight,
                                    InkHandle.BottomLeft,
                                    InkHandle.BottomRight,
                                    -> {
                                        val oldW = (dragRightPt - dragLeftPt).coerceAtLeast(minSpan)
                                        val oldH = (dragBottomPt - dragTopPt).coerceAtLeast(minSpan)
                                        val oldCx = (dragLeftPt + dragRightPt) / 2f
                                        val oldCy = (dragTopPt + dragBottomPt) / 2f
                                        val newW = when (dragHandle) {
                                            InkHandle.TopLeft, InkHandle.BottomLeft -> (oldW - dxPt).coerceAtLeast(minSpan)
                                            else -> (oldW + dxPt).coerceAtLeast(minSpan)
                                        }
                                        val newH = when (dragHandle) {
                                            InkHandle.TopLeft, InkHandle.TopRight -> (oldH - dyPt).coerceAtLeast(minSpan)
                                            else -> (oldH + dyPt).coerceAtLeast(minSpan)
                                        }
                                        val localShiftX = when (dragHandle) {
                                            InkHandle.TopLeft, InkHandle.BottomLeft -> (oldW - newW) / 2f
                                            else -> (newW - oldW) / 2f
                                        }
                                        val localShiftY = when (dragHandle) {
                                            InkHandle.TopLeft, InkHandle.TopRight -> (oldH - newH) / 2f
                                            else -> (newH - oldH) / 2f
                                        }
                                        val rad = Math.toRadians(latestRotation.toDouble())
                                        val cosA = kotlin.math.cos(rad).toFloat()
                                        val sinA = kotlin.math.sin(rad).toFloat()
                                        val newCx = oldCx + (localShiftX * cosA - localShiftY * sinA)
                                        val newCy = oldCy + (localShiftX * sinA + localShiftY * cosA)
                                        val clamped = OverlayBoundsGeometry.clampResize(
                                            rect = OverlayRectPt(
                                                left = newCx - newW / 2f,
                                                top = newCy - newH / 2f,
                                                right = newCx + newW / 2f,
                                                bottom = newCy + newH / 2f,
                                            ),
                                            pageWidthPt = pageW,
                                            pageHeightPt = pageH,
                                            minSpanPt = minSpan,
                                        )
                                        dragLeftPt = clamped.left
                                        dragRightPt = clamped.right
                                        dragTopPt = clamped.top
                                        dragBottomPt = clamped.bottom
                                    }
                                    null -> Unit
                                }
                            },
                            onDragEnd = {
                                val completed = dragHandle
                                dragHandle = null
                                if (completed == InkHandle.Rotate) {
                                    val finalRot = normalizeFreeRotationDegrees(dragRotationDeg)
                                    if (abs(finalRot - latestRotation) > 0.1f) {
                                        latestOnRotationCommitted?.invoke(finalRot)
                                    }
                                } else if (completed != null) {
                                    val b = latestBounds
                                    val changed = abs(dragLeftPt - b.left) > 0.5f ||
                                        abs(dragTopPt - b.top) > 0.5f ||
                                        abs(dragRightPt - b.right) > 0.5f ||
                                        abs(dragBottomPt - b.bottom) > 0.5f
                                    if (changed) {
                                        latestOnBoundsCommitted(
                                            b,
                                            RectF(dragLeftPt, dragTopPt, dragRightPt, dragBottomPt),
                                            completed == InkHandle.Move,
                                        )
                                    }
                                }
                            },
                            onDragCancel = {
                                dragHandle = null
                                val b = latestBounds
                                dragLeftPt = b.left
                                dragTopPt = b.top
                                dragRightPt = b.right
                                dragBottomPt = b.bottom
                                dragRotationDeg = latestRotation
                            },
                        )
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        ComposeCanvas(modifier = Modifier.fillMaxSize()) {
            val padXPx = touchPadX.toPx()
            val padYPx = touchPadY.toPx()
            val stemPx = rotateStemDp.toPx()
            val boxTopPx = padYPx + stemPx
            val visualW = (size.width - padXPx * 2f).coerceAtLeast(1f)
            val visualH = (size.height - padYPx * 2f - stemPx).coerceAtLeast(1f)
            val topLeft = Offset(padXPx, boxTopPx)
            val visualSize = Size(visualW, visualH)
            if (isSelected) {
                drawRoundRect(
                    color = scheme.primary.copy(alpha = 0.08f),
                    topLeft = topLeft,
                    size = visualSize,
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
                drawRoundRect(
                    color = scheme.primary,
                    topLeft = topLeft,
                    size = visualSize,
                    cornerRadius = CornerRadius(4.dp.toPx()),
                    style = Stroke(width = 1.6.dp.toPx()),
                )
                val r = 5.5.dp.toPx()
                val stroke = Stroke(width = 2.dp.toPx())
                val tl = Offset(padXPx, boxTopPx)
                val tr = Offset(padXPx + visualW, boxTopPx)
                val bl = Offset(padXPx, boxTopPx + visualH)
                val br = Offset(padXPx + visualW, boxTopPx + visualH)
                drawCircle(color = scheme.surface, radius = r, center = tl)
                drawCircle(color = scheme.primary, radius = r, center = tl, style = stroke)
                drawCircle(color = scheme.surface, radius = r, center = tr)
                drawCircle(color = scheme.primary, radius = r, center = tr, style = stroke)
                drawCircle(color = scheme.surface, radius = r, center = bl)
                drawCircle(color = scheme.primary, radius = r, center = bl, style = stroke)
                drawCircle(color = scheme.surface, radius = r, center = br)
                drawCircle(color = scheme.primary, radius = r, center = br, style = stroke)
                if (stemPx > 0f) {
                    val rotCenter = Offset(padXPx + visualW / 2f, padYPx)
                    val rotRadius = 8.dp.toPx()
                    drawLine(
                        color = scheme.primary,
                        start = Offset(rotCenter.x, boxTopPx),
                        end = Offset(rotCenter.x, rotCenter.y + rotRadius),
                        strokeWidth = 1.6.dp.toPx(),
                    )
                    drawCircle(color = scheme.surface, radius = rotRadius, center = rotCenter)
                    drawCircle(
                        color = scheme.primary,
                        radius = rotRadius,
                        center = rotCenter,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                    val arcR = rotRadius * 0.48f
                    drawArc(
                        color = scheme.primary,
                        startAngle = -60f,
                        sweepAngle = 250f,
                        useCenter = false,
                        topLeft = Offset(rotCenter.x - arcR, rotCenter.y - arcR),
                        size = Size(arcR * 2f, arcR * 2f),
                        style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            } else {
                drawRoundRect(
                    color = scheme.primary.copy(alpha = 0.22f),
                    topLeft = topLeft,
                    size = visualSize,
                    cornerRadius = CornerRadius(4.dp.toPx()),
                    style = Stroke(
                        width = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
                    ),
                )
            }
        }
    }

    if (isSelected && dragHandle == null) {
        val pillAnchorPt = rotatedBoundsPt(activeRect, activeRotation)
        val pillAnchorLeftDp = hostScope.toScreenDp(pillAnchorPt.left - padPt)
        val pillAnchorTopDp = hostScope.toScreenDp(pillAnchorPt.top - padPt)
        val pillAnchorWidthDp = hostScope.toScreenDp(max(pillAnchorPt.width(), 16f) + padPt * 2f).coerceAtLeast(24.dp)
        val pillAnchorHeightDp = hostScope.toScreenDp(max(pillAnchorPt.height(), 16f) + padPt * 2f).coerceAtLeast(24.dp)
        AnnotationFloatingDeletePill(
            boxLeftDp = pillAnchorLeftDp,
            boxTopDp = pillAnchorTopDp,
            boxWidthDp = pillAnchorWidthDp,
            boxHeightDp = pillAnchorHeightDp,
            pageWidthDp = pageWidthDp,
            pageHeightDp = hostScope.toScreenDp(hostScope.geometry.heightPt),
            hostScope = hostScope,
            sizeKey = id,
            anchorTopClearanceDp = if (onRotationCommitted != null) 36.dp else 0.dp,
            deleteTestTag = deleteTestTag,
            onStyle = onStyle,
            onDelete = onDelete,
            onDone = { onSelect(null) },
        )
    }
}

@Composable
fun EditableShapeAnnotationOverlay(
    shapes: List<PdfShapeAnnotation>,
    selectedShapeId: String?,
    hostScope: PageOverlayHostScope,
    pageWidthDp: Dp,
    interactiveSelection: Boolean,
    onSelectShape: (String?) -> Unit,
    onUpdateShape: (PdfShapeAnnotation) -> Unit,
    onDeleteShape: (PdfShapeAnnotation) -> Unit,
    onSelectedBodyTapAt: ((ptX: Float, ptY: Float) -> Unit)? = null,
    onStyleShape: ((PdfShapeAnnotation) -> Unit)? = null,
) {
    val s = hostScope.scaleFactor
    shapes.forEach { shape ->
        val rawMinX = min(shape.x, shape.x + shape.width)
        val rawMaxX = max(shape.x, shape.x + shape.width)
        val rawMinY = min(shape.y, shape.y + shape.height)
        val rawMaxY = max(shape.y, shape.y + shape.height)
        val bounds = remember(shape) {
            RectF(
                rawMinX,
                rawMinY,
                max(rawMaxX, rawMinX + 16f),
                max(rawMaxY, rawMinY + 16f),
            )
        }
        EditableRectBoxOverlay(
            id = shape.id,
            boundsPt = bounds,
            rotationDegrees = shape.rotationDegrees,
            isSelected = selectedShapeId == shape.id,
            interactiveSelection = interactiveSelection,
            hostScope = hostScope,
            pageWidthDp = pageWidthDp,
            testTag = "shape_annotation_${shape.id}",
            deleteTestTag = "delete_shape_button",
            accessibilityLabel = "Shape annotation",
            onSelect = onSelectShape,
            onSelectedBodyTapAt = onSelectedBodyTapAt,
            onBoundsCommitted = { oldBounds, newBounds, isMoveOnly ->
                val updated = if (isMoveOnly) {
                    val dx = newBounds.left - oldBounds.left
                    val dy = newBounds.top - oldBounds.top
                    shape.copy(x = shape.x + dx, y = shape.y + dy)
                } else if (shape.type == ShapeType.Line || shape.type == ShapeType.Arrow) {
                    val oldW = max(oldBounds.width(), 1f)
                    val oldH = max(oldBounds.height(), 1f)
                    val sx = newBounds.width() / oldW
                    val sy = newBounds.height() / oldH
                    val nx1 = newBounds.left + (shape.x - oldBounds.left) * sx
                    val ny1 = newBounds.top + (shape.y - oldBounds.top) * sy
                    val nx2 = newBounds.left + ((shape.x + shape.width) - oldBounds.left) * sx
                    val ny2 = newBounds.top + ((shape.y + shape.height) - oldBounds.top) * sy
                    shape.copy(x = nx1, y = ny1, width = nx2 - nx1, height = ny2 - ny1)
                } else {
                    shape.copy(
                        x = newBounds.left,
                        y = newBounds.top,
                        width = max(newBounds.width(), 12f),
                        height = max(newBounds.height(), 12f),
                    )
                }
                onUpdateShape(updated)
            },
            onRotationCommitted = { newRotation ->
                onUpdateShape(shape.copy(rotationDegrees = newRotation))
            },
            onStyle = onStyleShape?.let { cb -> { cb(shape) } },
            onDelete = { onDeleteShape(shape) },
        ) { activeRect, activeRot ->
            ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                val pivot = Offset(activeRect.centerX() * s, activeRect.centerY() * s)
                rotate(degrees = activeRot, pivot = pivot) {
                    val alpha = shape.opacity.coerceIn(0.15f, 1f)
                    val c = Color(shape.strokeColor or (0xFF shl 24)).copy(alpha = alpha)
                    val fillColor = shape.fillColor?.let { Color(it or (0xFF shl 24)).copy(alpha = alpha) }
                    val sw = (shape.strokeWidth * s).coerceAtLeast(2f)
                    val l = activeRect.left * s
                    val t = activeRect.top * s
                    val w = max(activeRect.width() * s, 4f)
                    val h = max(activeRect.height() * s, 4f)
                    when (shape.type) {
                        ShapeType.Rectangle -> {
                            if (fillColor != null) drawRect(fillColor, Offset(l, t), Size(w, h))
                            drawRect(c, Offset(l, t), Size(w, h), style = Stroke(sw))
                        }
                        ShapeType.Circle -> {
                            if (fillColor != null) drawOval(fillColor, Offset(l, t), Size(w, h))
                            drawOval(c, Offset(l, t), Size(w, h), style = Stroke(sw))
                        }
                        ShapeType.Line, ShapeType.Arrow -> {
                            val oldW = max(bounds.width(), 1f)
                            val oldH = max(bounds.height(), 1f)
                            val sx = activeRect.width() / oldW
                            val sy = activeRect.height() / oldH
                            val x1 = (activeRect.left + (shape.x - bounds.left) * sx) * s
                            val y1 = (activeRect.top + (shape.y - bounds.top) * sy) * s
                            val x2 = (activeRect.left + ((shape.x + shape.width) - bounds.left) * sx) * s
                            val y2 = (activeRect.top + ((shape.y + shape.height) - bounds.top) * sy) * s
                            drawLine(c, Offset(x1, y1), Offset(x2, y2), strokeWidth = sw, cap = StrokeCap.Round)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EditableStampAnnotationOverlay(
    stamps: List<PdfStampAnnotation>,
    selectedStampId: String?,
    hostScope: PageOverlayHostScope,
    pageWidthDp: Dp,
    interactiveSelection: Boolean,
    onSelectStamp: (String?) -> Unit,
    onUpdateStamp: (PdfStampAnnotation) -> Unit,
    onDeleteStamp: (PdfStampAnnotation) -> Unit,
    onSelectedBodyTapAt: ((ptX: Float, ptY: Float) -> Unit)? = null,
    onStyleStamp: ((PdfStampAnnotation) -> Unit)? = null,
) {
    val s = hostScope.scaleFactor
    stamps.forEach { stamp ->
        val bounds = remember(stamp) {
            RectF(stamp.x, stamp.y, stamp.x + stamp.width, stamp.y + stamp.height)
        }
        EditableRectBoxOverlay(
            id = stamp.id,
            boundsPt = bounds,
            rotationDegrees = stamp.rotationDegrees,
            isSelected = selectedStampId == stamp.id,
            interactiveSelection = interactiveSelection,
            hostScope = hostScope,
            pageWidthDp = pageWidthDp,
            testTag = "stamp_annotation_${stamp.id}",
            deleteTestTag = "delete_stamp_button",
            accessibilityLabel = "Stamp annotation",
            onSelect = onSelectStamp,
            onSelectedBodyTapAt = onSelectedBodyTapAt,
            onBoundsCommitted = { _, newBounds, _ ->
                onUpdateStamp(
                    stamp.copy(
                        x = newBounds.left,
                        y = newBounds.top,
                        width = max(newBounds.width(), 24f),
                        height = max(newBounds.height(), 16f),
                    ),
                )
            },
            onRotationCommitted = { newRotation ->
                onUpdateStamp(stamp.copy(rotationDegrees = newRotation))
            },
            onStyle = onStyleStamp?.let { cb -> { cb(stamp) } },
            onDelete = { onDeleteStamp(stamp) },
        ) { activeRect, activeRot ->
            ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                val pivot = Offset(activeRect.centerX() * s, activeRect.centerY() * s)
                rotate(degrees = activeRot, pivot = pivot) {
                    val effectiveColor = stamp.colorArgb ?: stamp.stampType.colorArgb
                    val c = Color(effectiveColor or (0xFF shl 24)).copy(alpha = stamp.opacity.coerceIn(0.15f, 1f))
                    drawRect(
                        color = c,
                        topLeft = Offset(activeRect.left * s, activeRect.top * s),
                        size = Size(max(activeRect.width() * s, 8f), max(activeRect.height() * s, 8f)),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
        }
    }
}

@Composable
fun EditableFreeTextAnnotationOverlay(
    freeTexts: List<PdfFreeTextAnnotation>,
    selectedFreeTextId: String?,
    hostScope: PageOverlayHostScope,
    pageWidthDp: Dp,
    interactiveSelection: Boolean,
    onSelectFreeText: (String?) -> Unit,
    onUpdateFreeText: (PdfFreeTextAnnotation) -> Unit,
    onDeleteFreeText: (PdfFreeTextAnnotation) -> Unit,
    onSelectedBodyTapAt: ((ptX: Float, ptY: Float) -> Unit)? = null,
    onStyleFreeText: ((PdfFreeTextAnnotation) -> Unit)? = null,
) {
    val s = hostScope.scaleFactor
    val a11yLabel = stringResource(R.string.viewer_freetext_a11y_label)
    val placeholder = stringResource(R.string.viewer_freetext_placeholder)
    freeTexts.forEach { freeText ->
        val isSelected = selectedFreeTextId == freeText.id
        val bounds = remember(freeText.x, freeText.y, freeText.width, freeText.height) {
            RectF(
                freeText.x,
                freeText.y,
                freeText.x + max(freeText.width, 48f),
                freeText.y + max(freeText.height, 24f),
            )
        }
        var draftText by remember(freeText.id, freeText.contents) { mutableStateOf(freeText.contents) }
        val latestFreeText by rememberUpdatedState(freeText)
        val latestDraftText by rememberUpdatedState(draftText)
        val latestOnUpdate by rememberUpdatedState(onUpdateFreeText)

        DisposableEffect(freeText.id, isSelected) {
            onDispose {
                if (isSelected && latestDraftText != latestFreeText.contents) {
                    latestOnUpdate(latestFreeText.copy(contents = latestDraftText))
                }
            }
        }

        EditableRectBoxOverlay(
            id = freeText.id,
            boundsPt = bounds,
            rotationDegrees = freeText.rotationDegrees,
            isSelected = isSelected,
            interactiveSelection = interactiveSelection,
            hostScope = hostScope,
            pageWidthDp = pageWidthDp,
            testTag = "freetext_annotation_${freeText.id}",
            deleteTestTag = "delete_freetext_button",
            accessibilityLabel = a11yLabel,
            onSelect = { nextId ->
                if (isSelected && nextId != freeText.id && draftText != freeText.contents) {
                    onUpdateFreeText(freeText.copy(contents = draftText))
                }
                onSelectFreeText(nextId)
            },
            onSelectedBodyTapAt = onSelectedBodyTapAt,
            onBoundsCommitted = { _, newBounds, _ ->
                onUpdateFreeText(
                    freeText.copy(
                        contents = draftText,
                        x = newBounds.left,
                        y = newBounds.top,
                        width = max(newBounds.width(), 48f),
                        height = max(newBounds.height(), 24f),
                    ),
                )
            },
            onRotationCommitted = { newRotation ->
                onUpdateFreeText(freeText.copy(contents = draftText, rotationDegrees = newRotation))
            },
            onStyle = onStyleFreeText?.let { cb ->
                {
                    val current = if (draftText != freeText.contents) {
                        freeText.copy(contents = draftText).also { onUpdateFreeText(it) }
                    } else {
                        freeText
                    }
                    cb(current)
                }
            },
            onDelete = { onDeleteFreeText(freeText) },
        ) { activeRect, activeRot ->
            ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                val pivot = Offset(activeRect.centerX() * s, activeRect.centerY() * s)
                rotate(degrees = activeRot, pivot = pivot) {
                    val alpha = freeText.opacity.coerceIn(0.15f, 1f)
                    val l = activeRect.left * s
                    val t = activeRect.top * s
                    val w = max(activeRect.width() * s, 8f)
                    val h = max(activeRect.height() * s, 8f)
                    freeText.fillColor?.let { fill ->
                        drawRect(
                            color = Color(fill or (0xFF shl 24)).copy(alpha = alpha),
                            topLeft = Offset(l, t),
                            size = Size(w, h),
                        )
                    }
                    freeText.borderColor?.let { border ->
                        drawRect(
                            color = Color(border or (0xFF shl 24)).copy(alpha = alpha),
                            topLeft = Offset(l, t),
                            size = Size(w, h),
                            style = Stroke(width = (freeText.borderWidth * s).coerceAtLeast(1.5f)),
                        )
                    }
                }
            }
        }

        if (isSelected) {
            val leftDp = hostScope.toScreenDp(bounds.left)
            val topDp = hostScope.toScreenDp(bounds.top)
            val widthDp = hostScope.toScreenDp(bounds.width()).coerceAtLeast(48.dp)
            val heightDp = hostScope.toScreenDp(bounds.height()).coerceAtLeast(28.dp)
            val fontFamily = when (freeText.fontFamily.lowercase()) {
                "times", "times-roman", "serif" -> FontFamily.Serif
                "courier", "monospace", "mono" -> FontFamily.Monospace
                else -> FontFamily.SansSerif
            }
            val textAlign = when (freeText.alignment) {
                TextAlignment.Center -> TextAlign.Center
                TextAlignment.Right -> TextAlign.End
                else -> TextAlign.Start
            }
            val alpha = freeText.opacity.coerceIn(0.15f, 1f)
            val textColor = Color(freeText.textColor or (0xFF shl 24)).copy(alpha = alpha)
            val fillBg = freeText.fillColor?.let { Color(it or (0xFF shl 24)).copy(alpha = alpha) }
                ?: Color.White.copy(alpha = 0.88f)
            val fontSizeSp = (hostScope.toScreenDp(freeText.fontSize).value).coerceIn(10f, 48f).sp
            Box(
                modifier = Modifier
                    .zIndex(28f)
                    .offset(x = leftDp, y = topDp)
                    .size(width = widthDp, height = heightDp)
                    .background(fillBg)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                BasicTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    textStyle = TextStyle(
                        color = textColor,
                        fontSize = fontSizeSp,
                        fontFamily = fontFamily,
                        textAlign = textAlign,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("freetext_inline_input_${freeText.id}"),
                    decorationBox = { inner ->
                        if (draftText.isEmpty()) {
                            Text(
                                text = placeholder,
                                style = TextStyle(
                                    color = textColor.copy(alpha = 0.45f),
                                    fontSize = fontSizeSp,
                                    fontFamily = fontFamily,
                                    textAlign = textAlign,
                                ),
                            )
                        }
                        inner()
                    },
                )
            }
        }
    }
}

// =================================================================================================
// 3. Interactive Image Overlay (Move, 8-Point Resize, Rotate, Inline Crop)
// =================================================================================================

internal enum class ImageDragHandle {
    Move,
    Rotate,
    TopLeft,
    TopCenter,
    TopRight,
    MidLeft,
    MidRight,
    BottomLeft,
    BottomCenter,
    BottomRight,
}

/**
 * Hit-tests an image overlay in normal (non-crop) transform mode with symmetric outward touch
 * padding. Corner and edge handles reach [hitRadiusPx] (24dp) outward from the image frame while
 * inward reach is capped so central body-move drags remain reliable on small images.
 */
internal fun hitTestImageHandle(
    localX: Float,
    localY: Float,
    startY: Float,
    boxW: Float,
    boxH: Float,
    topOffsetPx: Float,
    hitRadiusPx: Float,
    rotateClearancePx: Float,
): ImageDragHandle {
    // Keep rotation hit zone strictly in the knob/stem above the top border so
    // dragging the TopCenter edge handle stretches height instead of rotating.
    if (startY <= topOffsetPx - rotateClearancePx && abs(localX - boxW / 2f) <= hitRadiusPx) {
        return ImageDragHandle.Rotate
    }
    val minBodyW = min(boxW * 0.4f, hitRadiusPx * 0.85f)
    val minBodyH = min(boxH * 0.4f, hitRadiusPx * 0.85f)
    val inwardCornerX = min(hitRadiusPx, ((boxW - minBodyW) / 2f).coerceAtLeast(6f))
    val inwardCornerY = min(hitRadiusPx, ((boxH - minBodyH) / 2f).coerceAtLeast(6f))
    val inwardEdgeX = min(hitRadiusPx, ((boxW - minBodyW) / 2f).coerceAtLeast(4f))
    val inwardEdgeY = min(hitRadiusPx, ((boxH - minBodyH) / 2f).coerceAtLeast(4f))

    val nearLeftCorner = localX in -hitRadiusPx..inwardCornerX
    val nearRightCorner = localX in (boxW - inwardCornerX)..(boxW + hitRadiusPx)
    val nearTopCorner = localY in -hitRadiusPx..inwardCornerY
    val nearBottomCorner = localY in (boxH - inwardCornerY)..(boxH + hitRadiusPx)

    return when {
        nearLeftCorner && nearTopCorner -> ImageDragHandle.TopLeft
        nearRightCorner && nearTopCorner -> ImageDragHandle.TopRight
        nearLeftCorner && nearBottomCorner -> ImageDragHandle.BottomLeft
        nearRightCorner && nearBottomCorner -> ImageDragHandle.BottomRight
        localY in -hitRadiusPx..inwardEdgeY && localX in -hitRadiusPx..(boxW + hitRadiusPx) -> ImageDragHandle.TopCenter
        localY in (boxH - inwardEdgeY)..(boxH + hitRadiusPx) && localX in -hitRadiusPx..(boxW + hitRadiusPx) -> ImageDragHandle.BottomCenter
        localX in -hitRadiusPx..inwardEdgeX && localY in -hitRadiusPx..(boxH + hitRadiusPx) -> ImageDragHandle.MidLeft
        localX in (boxW - inwardEdgeX)..(boxW + hitRadiusPx) && localY in -hitRadiusPx..(boxH + hitRadiusPx) -> ImageDragHandle.MidRight
        else -> ImageDragHandle.Move
    }
}

/**
 * Hit-tests an image overlay in crop mode around the current crop rectangle (`cl..cr`, `ct..cb`).
 */
internal fun hitTestImageCropHandle(
    localX: Float,
    localY: Float,
    cl: Float,
    ct: Float,
    cr: Float,
    cb: Float,
    hitRadiusPx: Float,
): ImageDragHandle? {
    val cropW = (cr - cl).coerceAtLeast(1f)
    val cropH = (cb - ct).coerceAtLeast(1f)
    val minBodyW = min(cropW * 0.4f, hitRadiusPx * 0.85f)
    val minBodyH = min(cropH * 0.4f, hitRadiusPx * 0.85f)
    val inwardX = min(hitRadiusPx, ((cropW - minBodyW) / 2f).coerceAtLeast(6f))
    val inwardY = min(hitRadiusPx, ((cropH - minBodyH) / 2f).coerceAtLeast(6f))

    val nearLeft = localX in (cl - hitRadiusPx)..(cl + inwardX)
    val nearRight = localX in (cr - inwardX)..(cr + hitRadiusPx)
    val nearTop = localY in (ct - hitRadiusPx)..(ct + inwardY)
    val nearBottom = localY in (cb - inwardY)..(cb + hitRadiusPx)

    return when {
        nearLeft && nearTop -> ImageDragHandle.TopLeft
        nearRight && nearTop -> ImageDragHandle.TopRight
        nearLeft && nearBottom -> ImageDragHandle.BottomLeft
        nearRight && nearBottom -> ImageDragHandle.BottomRight
        nearTop && localX in (cl - hitRadiusPx)..(cr + hitRadiusPx) -> ImageDragHandle.TopCenter
        nearBottom && localX in (cl - hitRadiusPx)..(cr + hitRadiusPx) -> ImageDragHandle.BottomCenter
        nearLeft && localY in (ct - hitRadiusPx)..(cb + hitRadiusPx) -> ImageDragHandle.MidLeft
        nearRight && localY in (ct - hitRadiusPx)..(cb + hitRadiusPx) -> ImageDragHandle.MidRight
        localX in (cl - hitRadiusPx)..(cr + hitRadiusPx) && localY in (ct - hitRadiusPx)..(cb + hitRadiusPx) -> ImageDragHandle.Move
        else -> null
    }
}

@Composable
fun InteractiveImageOverlay(
    block: PdfImageBlock,
    hostScope: PageOverlayHostScope,
    selected: Boolean,
    cropMode: Boolean,
    aspectLocked: Boolean,
    cropRectPt: RectF,
    onTap: () -> Unit,
    onMoved: (dxPt: Float, dyPt: Float) -> Unit,
    onResized: (newX: Float, newY: Float, newW: Float, newH: Float) -> Unit,
    onRotated: (deltaDegrees: Float) -> Unit,
    onCropRectChanged: (RectF) -> Unit,
    onSelectedBodyTapAt: ((ptX: Float, ptY: Float) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val latestBlock by rememberUpdatedState(block)
    val latestScale by rememberUpdatedState(hostScope.scaleFactor)
    val latestAspectLocked by rememberUpdatedState(aspectLocked)
    val latestCropMode by rememberUpdatedState(cropMode)
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnSelectedBodyTapAt by rememberUpdatedState(onSelectedBodyTapAt)
    val latestOnMoved by rememberUpdatedState(onMoved)
    val latestOnResized by rememberUpdatedState(onResized)
    val latestOnRotated by rememberUpdatedState(onRotated)
    val s = hostScope.scaleFactor
    val pageW = hostScope.geometry.widthPt
    val pageH = hostScope.geometry.heightPt
    val aspect = (block.width / block.height.coerceAtLeast(1f)).coerceIn(0.1f, 10f)

    var activeHandle by remember(block.id) { mutableStateOf<ImageDragHandle?>(null) }
    var draftLeft by remember(block.id) { mutableFloatStateOf(block.x) }
    var draftTop by remember(block.id) { mutableFloatStateOf(block.y) }
    var draftRight by remember(block.id) { mutableFloatStateOf(block.x + block.width) }
    var draftBottom by remember(block.id) { mutableFloatStateOf(block.y + block.height) }
    var draftRotateDeg by remember(block.id) { mutableFloatStateOf(0f) }

    LaunchedEffect(block.id, block.x, block.y, block.width, block.height) {
        if (activeHandle == null) {
            draftLeft = block.x
            draftTop = block.y
            draftRight = block.x + block.width
            draftBottom = block.y + block.height
            draftRotateDeg = 0f
        }
    }

    val curLeft = if (activeHandle != null && !cropMode) draftLeft else block.x
    val curTop = if (activeHandle != null && !cropMode) draftTop else block.y
    val curRight = if (activeHandle != null && !cropMode) draftRight else (block.x + block.width)
    val curBottom = if (activeHandle != null && !cropMode) draftBottom else (block.y + block.height)

    val xDp = hostScope.toScreenDp(curLeft)
    val yDp = hostScope.toScreenDp(curTop)
    val wDp = hostScope.toScreenDp((curRight - curLeft).coerceAtLeast(24f)).coerceAtLeast(24.dp)
    val hDp = hostScope.toScreenDp((curBottom - curTop).coerceAtLeast(24f)).coerceAtLeast(24.dp)

    val latestCropRect by rememberUpdatedState(cropRectPt)
    val latestOnCropRectChanged by rememberUpdatedState(onCropRectChanged)
    var cropDragLeft by remember(block.id) { mutableFloatStateOf(cropRectPt.left) }
    var cropDragTop by remember(block.id) { mutableFloatStateOf(cropRectPt.top) }
    var cropDragRight by remember(block.id) { mutableFloatStateOf(cropRectPt.right) }
    var cropDragBottom by remember(block.id) { mutableFloatStateOf(cropRectPt.bottom) }

    // Extra top room for rotation handle when selected and not cropping; symmetric 24dp outward
    // touch padding whenever selected so corner/edge handles reach 48dp without eating body drags.
    val extendedColors = LocalMattarExtendedColors.current
    val rotStemDp = if (selected && !cropMode) 36.dp else 0.dp
    val touchPadDp = if (selected) 24.dp else 0.dp
    var focused by remember(block.id) { mutableStateOf(false) }

    val moveUpLabel = stringResource(R.string.action_move_up)
    val moveDownLabel = stringResource(R.string.action_move_down)
    val moveLeftLabel = stringResource(R.string.action_move_left)
    val moveRightLabel = stringResource(R.string.action_move_right)
    val growLabel = stringResource(R.string.action_grow)
    val shrinkLabel = stringResource(R.string.action_shrink)
    val rotate90Label = stringResource(R.string.action_rotate_90)
    val cropInsetLeftLabel = stringResource(R.string.action_crop_shrink_left)
    val cropExpandLeftLabel = stringResource(R.string.action_crop_expand_left)
    val cropInsetRightLabel = stringResource(R.string.action_crop_shrink_right)
    val cropExpandRightLabel = stringResource(R.string.action_crop_expand_right)
    val cropInsetTopLabel = stringResource(R.string.action_crop_shrink_top)
    val cropExpandTopLabel = stringResource(R.string.action_crop_expand_top)
    val cropInsetBottomLabel = stringResource(R.string.action_crop_shrink_bottom)
    val cropExpandBottomLabel = stringResource(R.string.action_crop_expand_bottom)

    fun nudgeImageClamped(dxPt: Float, dyPt: Float) {
        val cur = latestBlock
        val (clampedDx, clampedDy) = OverlayBoundsGeometry.clampMoveDelta(
            rect = OverlayRectPt(cur.x, cur.y, cur.x + cur.width, cur.y + cur.height),
            dxPt = dxPt,
            dyPt = dyPt,
            pageWidthPt = pageW,
            pageHeightPt = pageH,
        )
        if (abs(clampedDx) > 0.01f || abs(clampedDy) > 0.01f) {
            latestOnMoved(clampedDx, clampedDy)
        }
    }

    fun scaleImageClamped(scaleFactor: Float) {
        val cur = latestBlock
        val scaled = OverlayBoundsGeometry.scaleFromTopLeft(
            rect = OverlayRectPt(cur.x, cur.y, cur.x + cur.width, cur.y + cur.height),
            scaleFactor = scaleFactor,
            pageWidthPt = pageW,
            pageHeightPt = pageH,
            aspectLocked = latestAspectLocked,
            minSpanPt = 16f,
        )
        latestOnResized(scaled.left, scaled.top, scaled.width, scaled.height)
    }

    fun adjustCropEdge(dLeft: Float = 0f, dTop: Float = 0f, dRight: Float = 0f, dBottom: Float = 0f) {
        val curBlock = latestBlock
        val curCrop = latestCropRect
        val minSpan = 16f.coerceAtMost(min(curBlock.width, curBlock.height) * 0.45f).coerceAtLeast(2f)
        val bL = curBlock.x
        val bT = curBlock.y
        val bR = curBlock.x + curBlock.width
        val bB = curBlock.y + curBlock.height
        val nextLeft = (curCrop.left + dLeft).coerceIn(bL, (curCrop.right - minSpan).coerceAtLeast(bL))
        val nextRight = (curCrop.right + dRight).coerceIn((nextLeft + minSpan).coerceAtMost(bR), bR)
        val nextTop = (curCrop.top + dTop).coerceIn(bT, (curCrop.bottom - minSpan).coerceAtLeast(bT))
        val nextBottom = (curCrop.bottom + dBottom).coerceIn((nextTop + minSpan).coerceAtMost(bB), bB)
        latestOnCropRectChanged(RectF(nextLeft, nextTop, nextRight, nextBottom))
    }

    val imageCd = stringResource(if (selected) R.string.viewer_overlay_selected_image_cd else R.string.viewer_overlay_image_cd)
    Box(
        modifier = Modifier
            .zIndex(if (selected) 26f else 12f)
            .offset(x = xDp - touchPadDp, y = yDp - rotStemDp - touchPadDp)
            .size(width = wDp + touchPadDp * 2, height = hDp + rotStemDp + touchPadDp * 2)
            .testTag("image_block_${block.id}")
            .onFocusChanged { focused = it.isFocused }
            .drawBehind {
                if (focused) {
                    val padPx = touchPadDp.toPx()
                    val topOffsetPx = rotStemDp.toPx() + padPx
                    val boxW = (size.width - padPx * 2f).coerceAtLeast(1f)
                    val boxH = (size.height - topOffsetPx - padPx).coerceAtLeast(1f)
                    drawRect(
                        color = scheme.primary,
                        topLeft = Offset(padPx, topOffsetPx),
                        size = Size(boxW, boxH),
                        style = Stroke(2.dp.toPx()),
                    )
                }
            }
            .semantics {
                contentDescription = imageCd
                role = Role.Button
                this.selected = selected
                onClick {
                    if (!cropMode) onTap()
                    true
                }
                if (cropMode) {
                    val stepPt = 12f
                    customActions = listOf(
                        CustomAccessibilityAction(cropInsetLeftLabel) {
                            adjustCropEdge(dLeft = stepPt)
                            true
                        },
                        CustomAccessibilityAction(cropExpandLeftLabel) {
                            adjustCropEdge(dLeft = -stepPt)
                            true
                        },
                        CustomAccessibilityAction(cropInsetRightLabel) {
                            adjustCropEdge(dRight = -stepPt)
                            true
                        },
                        CustomAccessibilityAction(cropExpandRightLabel) {
                            adjustCropEdge(dRight = stepPt)
                            true
                        },
                        CustomAccessibilityAction(cropInsetTopLabel) {
                            adjustCropEdge(dTop = stepPt)
                            true
                        },
                        CustomAccessibilityAction(cropExpandTopLabel) {
                            adjustCropEdge(dTop = -stepPt)
                            true
                        },
                        CustomAccessibilityAction(cropInsetBottomLabel) {
                            adjustCropEdge(dBottom = -stepPt)
                            true
                        },
                        CustomAccessibilityAction(cropExpandBottomLabel) {
                            adjustCropEdge(dBottom = stepPt)
                            true
                        },
                    )
                } else {
                    customActions = listOf(
                        CustomAccessibilityAction(moveUpLabel) {
                            nudgeImageClamped(0f, -12f)
                            true
                        },
                        CustomAccessibilityAction(moveDownLabel) {
                            nudgeImageClamped(0f, 12f)
                            true
                        },
                        CustomAccessibilityAction(moveLeftLabel) {
                            nudgeImageClamped(-12f, 0f)
                            true
                        },
                        CustomAccessibilityAction(moveRightLabel) {
                            nudgeImageClamped(12f, 0f)
                            true
                        },
                        CustomAccessibilityAction(growLabel) {
                            scaleImageClamped(1.15f)
                            true
                        },
                        CustomAccessibilityAction(shrinkLabel) {
                            scaleImageClamped(0.85f)
                            true
                        },
                        CustomAccessibilityAction(rotate90Label) {
                            latestOnRotated(90f)
                            true
                        },
                    )
                }
            }
            .overlayKeyboardNavigation(
                enabled = !cropMode,
                canTransform = selected && !cropMode,
                onMove = { dxPt, dyPt -> nudgeImageClamped(dxPt, dyPt) },
                onResize = { scaleFactor -> scaleImageClamped(scaleFactor) },
                onConfirmOrToggle = { latestOnTap() },
                onDismiss = { if (selected) latestOnTap() },
            )
            .focusable()
            .pointerInput(block.id, selected, cropMode, s) {
                if (!cropMode) {
                    detectTapGestures { offset ->
                        val callback = latestOnSelectedBodyTapAt
                        if (selected && callback != null) {
                            val safeScale = s.coerceAtLeast(0.001f)
                            val ptX = curLeft + (offset.x - touchPadDp.toPx()) / safeScale
                            val ptY = curTop + (offset.y - rotStemDp.toPx() - touchPadDp.toPx()) / safeScale
                            callback(ptX, ptY)
                        } else {
                            latestOnTap()
                        }
                    }
                }
            }
            .pointerInput(block.id, selected, cropMode) {
                if (!selected) return@pointerInput
                detectDragGestures(
                    onDragStart = { start ->
                        val curBlock = latestBlock
                        val isCrop = latestCropMode
                        val padPx = touchPadDp.toPx()
                        val topOffsetPx = rotStemDp.toPx() + padPx
                        val localX = start.x - padPx
                        val localY = start.y - topOffsetPx
                        val boxW = (size.width - padPx * 2f).coerceAtLeast(1f)
                        val boxH = (size.height - topOffsetPx - padPx).coerceAtLeast(1f)
                        val hitRadiusPx = 24.dp.toPx()

                        if (isCrop) {
                            val sc = latestScale
                            val init = latestCropRect
                            val bL = curBlock.x
                            val bT = curBlock.y
                            val bR = curBlock.x + curBlock.width
                            val bB = curBlock.y + curBlock.height
                            cropDragLeft = init.left.coerceIn(bL, bR)
                            cropDragTop = init.top.coerceIn(bT, bB)
                            cropDragRight = init.right.coerceIn(cropDragLeft, bR)
                            cropDragBottom = init.bottom.coerceIn(cropDragTop, bB)
                            val cl = (cropDragLeft - curBlock.x) * sc
                            val ct = (cropDragTop - curBlock.y) * sc
                            val cr = (cropDragRight - curBlock.x) * sc
                            val cb = (cropDragBottom - curBlock.y) * sc
                            activeHandle = hitTestImageCropHandle(
                                localX = localX,
                                localY = localY,
                                cl = cl,
                                ct = ct,
                                cr = cr,
                                cb = cb,
                                hitRadiusPx = hitRadiusPx,
                            )
                        } else {
                            draftLeft = curBlock.x
                            draftTop = curBlock.y
                            draftRight = curBlock.x + curBlock.width
                            draftBottom = curBlock.y + curBlock.height
                            draftRotateDeg = 0f
                            activeHandle = hitTestImageHandle(
                                localX = localX,
                                localY = localY,
                                startY = start.y,
                                boxW = boxW,
                                boxH = boxH,
                                topOffsetPx = topOffsetPx,
                                hitRadiusPx = hitRadiusPx,
                                rotateClearancePx = 10.dp.toPx(),
                            )
                        }
                    },
                    onDrag = { change, amount ->
                        val handle = activeHandle ?: return@detectDragGestures
                        change.consume()
                        val curBlock = latestBlock
                        val sc = latestScale.coerceAtLeast(0.001f)
                        val curAspect = (curBlock.width / curBlock.height.coerceAtLeast(1f)).coerceIn(0.1f, 10f)
                        val locked = latestAspectLocked
                        val dxPt = amount.x / sc
                        val dyPt = amount.y / sc
                        val minSpan = 16f.coerceAtMost(min(curBlock.width, curBlock.height) * 0.45f).coerceAtLeast(2f)

                        if (latestCropMode) {
                            val bL = curBlock.x
                            val bT = curBlock.y
                            val bR = curBlock.x + curBlock.width
                            val bB = curBlock.y + curBlock.height
                            when (handle) {
                                ImageDragHandle.TopLeft -> {
                                    cropDragLeft = (cropDragLeft + dxPt).coerceIn(bL, cropDragRight - minSpan)
                                    cropDragTop = (cropDragTop + dyPt).coerceIn(bT, cropDragBottom - minSpan)
                                }
                                ImageDragHandle.TopRight -> {
                                    cropDragRight = (cropDragRight + dxPt).coerceIn(cropDragLeft + minSpan, bR)
                                    cropDragTop = (cropDragTop + dyPt).coerceIn(bT, cropDragBottom - minSpan)
                                }
                                ImageDragHandle.BottomLeft -> {
                                    cropDragLeft = (cropDragLeft + dxPt).coerceIn(bL, cropDragRight - minSpan)
                                    cropDragBottom = (cropDragBottom + dyPt).coerceIn(cropDragTop + minSpan, bB)
                                }
                                ImageDragHandle.BottomRight -> {
                                    cropDragRight = (cropDragRight + dxPt).coerceIn(cropDragLeft + minSpan, bR)
                                    cropDragBottom = (cropDragBottom + dyPt).coerceIn(cropDragTop + minSpan, bB)
                                }
                                ImageDragHandle.TopCenter ->
                                    cropDragTop = (cropDragTop + dyPt).coerceIn(bT, cropDragBottom - minSpan)
                                ImageDragHandle.BottomCenter ->
                                    cropDragBottom = (cropDragBottom + dyPt).coerceIn(cropDragTop + minSpan, bB)
                                ImageDragHandle.MidLeft ->
                                    cropDragLeft = (cropDragLeft + dxPt).coerceIn(bL, cropDragRight - minSpan)
                                ImageDragHandle.MidRight ->
                                    cropDragRight = (cropDragRight + dxPt).coerceIn(cropDragLeft + minSpan, bR)
                                ImageDragHandle.Move -> {
                                    val w = cropDragRight - cropDragLeft
                                    val h = cropDragBottom - cropDragTop
                                    cropDragLeft = (cropDragLeft + dxPt).coerceIn(bL, bR - w)
                                    cropDragTop = (cropDragTop + dyPt).coerceIn(bT, bB - h)
                                    cropDragRight = cropDragLeft + w
                                    cropDragBottom = cropDragTop + h
                                }
                                else -> Unit
                            }
                            latestOnCropRectChanged(RectF(cropDragLeft, cropDragTop, cropDragRight, cropDragBottom))
                        } else {
                            when (handle) {
                                ImageDragHandle.Move -> {
                                    val moved = OverlayBoundsGeometry.clampMove(
                                        rect = OverlayRectPt(draftLeft, draftTop, draftRight, draftBottom),
                                        dxPt = dxPt,
                                        dyPt = dyPt,
                                        pageWidthPt = pageW,
                                        pageHeightPt = pageH,
                                    )
                                    draftLeft = moved.left
                                    draftRight = moved.right
                                    draftTop = moved.top
                                    draftBottom = moved.bottom
                                }
                                ImageDragHandle.Rotate -> {
                                    val topOffsetPx = rotStemDp.toPx()
                                    val cx = size.width / 2f
                                    val cy = topOffsetPx + (size.height - topOffsetPx) / 2f
                                    val angleRad = atan2(change.position.y - cy, change.position.x - cx)
                                    var deg = Math.toDegrees(angleRad.toDouble()).toFloat() + 90f
                                    while (deg > 180f) deg -= 360f
                                    while (deg < -180f) deg += 360f
                                    // Soft snap to cardinal angles
                                    val snapped = listOf(-180f, -90f, 0f, 90f, 180f).firstOrNull { abs(deg - it) <= 4f }
                                    draftRotateDeg = snapped ?: deg
                                }
                                ImageDragHandle.TopLeft,
                                ImageDragHandle.TopRight,
                                ImageDragHandle.BottomLeft,
                                ImageDragHandle.BottomRight,
                                ImageDragHandle.TopCenter,
                                ImageDragHandle.BottomCenter,
                                ImageDragHandle.MidLeft,
                                ImageDragHandle.MidRight,
                                -> {
                                    val resized = OverlayBoundsGeometry.resizeHandle(
                                        rect = OverlayRectPt(draftLeft, draftTop, draftRight, draftBottom),
                                        handle = handle,
                                        dxPt = dxPt,
                                        dyPt = dyPt,
                                        pageWidthPt = pageW,
                                        pageHeightPt = pageH,
                                        aspectLocked = locked,
                                        aspect = curAspect,
                                        minSpanPt = minSpan,
                                    )
                                    draftLeft = resized.left
                                    draftTop = resized.top
                                    draftRight = resized.right
                                    draftBottom = resized.bottom
                                }
                            }
                        }
                    },
                    onDragEnd = {
                        val curBlock = latestBlock
                        val completed = activeHandle
                        activeHandle = null
                        if (!latestCropMode && completed != null) {
                            when (completed) {
                                ImageDragHandle.Move -> {
                                    val dx = draftLeft - curBlock.x
                                    val dy = draftTop - curBlock.y
                                    if (abs(dx) > 0.5f || abs(dy) > 0.5f) {
                                        latestOnMoved(dx, dy)
                                    }
                                }
                                ImageDragHandle.Rotate -> {
                                    val deg = draftRotateDeg
                                    draftRotateDeg = 0f
                                    if (abs(deg) >= 1f) {
                                        latestOnRotated(deg)
                                    }
                                }
                                else -> {
                                    val minCommitW = minOf(16f, curBlock.width.coerceAtLeast(1f))
                                    val minCommitH = minOf(16f, curBlock.height.coerceAtLeast(1f))
                                    val nw = (draftRight - draftLeft).coerceIn(minCommitW, pageW)
                                    val nh = (draftBottom - draftTop).coerceIn(minCommitH, pageH)
                                    if (abs(draftLeft - curBlock.x) > 0.5f || abs(draftTop - curBlock.y) > 0.5f ||
                                        abs(nw - curBlock.width) > 0.5f || abs(nh - curBlock.height) > 0.5f
                                    ) {
                                        latestOnResized(draftLeft, draftTop, nw, nh)
                                    }
                                }
                            }
                        }
                    },
                    onDragCancel = {
                        val curBlock = latestBlock
                        activeHandle = null
                        draftLeft = curBlock.x
                        draftTop = curBlock.y
                        draftRight = curBlock.x + curBlock.width
                        draftBottom = curBlock.y + curBlock.height
                        draftRotateDeg = 0f
                    },
                )
            },
    ) {
        ComposeCanvas(modifier = Modifier.fillMaxSize()) {
            val padPx = touchPadDp.toPx()
            val topOffset = rotStemDp.toPx() + padPx
            val boxW = (size.width - padPx * 2f).coerceAtLeast(1f)
            val boxH = (size.height - topOffset - padPx).coerceAtLeast(1f)

            if (cropMode && selected) {
                val cl = padPx + ((cropRectPt.left - block.x) * s).coerceIn(0f, boxW)
                val ct = ((cropRectPt.top - block.y) * s).coerceIn(0f, boxH)
                val cr = padPx + ((cropRectPt.right - block.x) * s).coerceIn((cl - padPx), boxW)
                val cb = ((cropRectPt.bottom - block.y) * s).coerceIn(ct, boxH)

                val scrim = scheme.scrim.copy(alpha = 0.52f)
                // Top, bottom, left, right dimmed regions
                drawRect(scrim, Offset(padPx, topOffset), Size(boxW, ct))
                drawRect(scrim, Offset(padPx, topOffset + cb), Size(boxW, (boxH - cb).coerceAtLeast(0f)))
                drawRect(scrim, Offset(padPx, topOffset + ct), Size((cl - padPx).coerceAtLeast(0f), (cb - ct).coerceAtLeast(0f)))
                drawRect(scrim, Offset(cr, topOffset + ct), Size((padPx + boxW - cr).coerceAtLeast(0f), (cb - ct).coerceAtLeast(0f)))

                // Rule of thirds grid inside crop rect
                val cropW = (cr - cl).coerceAtLeast(1f)
                val cropH = (cb - ct).coerceAtLeast(1f)
                val gridColor = extendedColors.documentPaper.copy(alpha = 0.45f)
                for (i in 1..2) {
                    val gx = cl + cropW * (i / 3f)
                    val gy = topOffset + ct + cropH * (i / 3f)
                    drawLine(gridColor, Offset(gx, topOffset + ct), Offset(gx, topOffset + cb), strokeWidth = 0.8.dp.toPx())
                    drawLine(gridColor, Offset(cl, gy), Offset(cr, gy), strokeWidth = 0.8.dp.toPx())
                }

                // Crop border
                drawRect(
                    color = extendedColors.documentPaper,
                    topLeft = Offset(cl, topOffset + ct),
                    size = Size(cropW, cropH),
                    style = Stroke(width = 1.8.dp.toPx()),
                )

                // L-shaped corner handles + edge midpoint bars
                val arm = 14.dp.toPx().coerceAtMost(min(cropW, cropH) / 2.5f)
                val thick = 3.5.dp.toPx()
                val edgeBar = 16.dp.toPx().coerceAtMost(cropW * 0.35f)
                val edgeBarV = 16.dp.toPx().coerceAtMost(cropH * 0.35f)
                // Top-left
                drawLine(scheme.primary, Offset(cl, topOffset + ct), Offset(cl + arm, topOffset + ct), thick, StrokeCap.Round)
                drawLine(scheme.primary, Offset(cl, topOffset + ct), Offset(cl, topOffset + ct + arm), thick, StrokeCap.Round)
                // Top-right
                drawLine(scheme.primary, Offset(cr, topOffset + ct), Offset(cr - arm, topOffset + ct), thick, StrokeCap.Round)
                drawLine(scheme.primary, Offset(cr, topOffset + ct), Offset(cr, topOffset + ct + arm), thick, StrokeCap.Round)
                // Bottom-left
                drawLine(scheme.primary, Offset(cl, topOffset + cb), Offset(cl + arm, topOffset + cb), thick, StrokeCap.Round)
                drawLine(scheme.primary, Offset(cl, topOffset + cb), Offset(cl, topOffset + cb - arm), thick, StrokeCap.Round)
                // Bottom-right
                drawLine(scheme.primary, Offset(cr, topOffset + cb), Offset(cr - arm, topOffset + cb), thick, StrokeCap.Round)
                drawLine(scheme.primary, Offset(cr, topOffset + cb), Offset(cr, topOffset + cb - arm), thick, StrokeCap.Round)
                // Edge midpoint bars
                if (edgeBar >= 6.dp.toPx()) {
                    val midX = (cl + cr) / 2f
                    drawLine(extendedColors.documentPaper, Offset(midX - edgeBar / 2f, topOffset + ct), Offset(midX + edgeBar / 2f, topOffset + ct), thick, StrokeCap.Round)
                    drawLine(extendedColors.documentPaper, Offset(midX - edgeBar / 2f, topOffset + cb), Offset(midX + edgeBar / 2f, topOffset + cb), thick, StrokeCap.Round)
                }
                if (edgeBarV >= 6.dp.toPx()) {
                    val midY = topOffset + (ct + cb) / 2f
                    drawLine(extendedColors.documentPaper, Offset(cl, midY - edgeBarV / 2f), Offset(cl, midY + edgeBarV / 2f), thick, StrokeCap.Round)
                    drawLine(extendedColors.documentPaper, Offset(cr, midY - edgeBarV / 2f), Offset(cr, midY + edgeBarV / 2f), thick, StrokeCap.Round)
                }
            } else {
                val pivot = Offset(padPx + boxW / 2f, topOffset + boxH / 2f)
                // Clean translucent transform frame while dragging/resizing/rotating so rotated images
                // never drag a cutout of surrounding page text or objects.
                if (selected && activeHandle != null) {
                    rotate(
                        degrees = draftRotateDeg,
                        pivot = pivot,
                    ) {
                        drawRect(
                            color = scheme.primary.copy(alpha = 0.14f),
                            topLeft = Offset(padPx, topOffset),
                            size = Size(boxW, boxH),
                        )
                    }
                }

                rotate(
                    degrees = draftRotateDeg,
                    pivot = pivot,
                ) {
                    if (selected) {
                        drawRect(
                            color = scheme.primary.copy(alpha = 0.06f),
                            topLeft = Offset(padPx, topOffset),
                            size = Size(boxW, boxH),
                        )
                    }
                    drawRect(
                        color = if (selected) scheme.primary else scheme.primary.copy(alpha = 0.35f),
                        topLeft = Offset(padPx, topOffset),
                        size = Size(boxW, boxH),
                        style = Stroke(
                            width = if (selected) 1.8.dp.toPx() else 0.9.dp.toPx(),
                            pathEffect = if (selected) null else PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())),
                        ),
                    )
                    if (selected) {
                        // 8 resize handles
                        val r = 5.dp.toPx()
                        val handles = listOf(
                            Offset(padPx, topOffset),
                            Offset(padPx + boxW / 2f, topOffset),
                            Offset(padPx + boxW, topOffset),
                            Offset(padPx, topOffset + boxH / 2f),
                            Offset(padPx + boxW, topOffset + boxH / 2f),
                            Offset(padPx, topOffset + boxH),
                            Offset(padPx + boxW / 2f, topOffset + boxH),
                            Offset(padPx + boxW, topOffset + boxH),
                        )
                        handles.forEach { pt ->
                            drawCircle(scheme.surface, radius = r, center = pt)
                            drawCircle(scheme.primary, radius = r, center = pt, style = Stroke(width = 1.8.dp.toPx()))
                        }
                        // Top rotation stem + knob
                        val knobCenter = Offset(padPx + boxW / 2f, padPx + 12.dp.toPx())
                        drawLine(
                            color = scheme.primary,
                            start = Offset(padPx + boxW / 2f, topOffset),
                            end = knobCenter,
                            strokeWidth = 1.6.dp.toPx(),
                        )
                        drawCircle(scheme.primary, radius = 9.dp.toPx(), center = knobCenter)
                        drawCircle(scheme.onPrimary, radius = 3.dp.toPx(), center = knobCenter)
                    }
                }
            }
        }

        // Live degree readout badge while rotating
        if (selected && activeHandle == ImageDragHandle.Rotate) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 0.dp),
                shape = CircleShape,
                color = scheme.inverseSurface,
            ) {
                Text(
                    text = "${draftRotateDeg.roundToInt()}°",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.inverseOnSurface,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

// =================================================================================================
// 4. Image Selection Contextual Action Bar (Capsule)
// =================================================================================================

@Composable
fun ImageSelectionActionBar(
    cropMode: Boolean,
    aspectLocked: Boolean,
    onToggleCrop: () -> Unit,
    onApplyCrop: () -> Unit,
    onResetCrop: () -> Unit,
    onRotate90: () -> Unit,
    onFlipHorizontal: () -> Unit,
    onToggleAspectLock: () -> Unit,
    onReplace: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .then(if (cropMode) Modifier.fillMaxWidth() else Modifier)
            .padding(horizontal = if (cropMode) 16.dp else 12.dp, vertical = 8.dp)
            .semantics {
                isTraversalGroup = true
                traversalIndex = 3f
            },
        shape = if (cropMode) MaterialTheme.shapes.extraLarge else CircleShape,
        color = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        shadowElevation = 6.dp,
    ) {
        if (cropMode) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .widthIn(min = maxWidth)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("image_crop_actions_row"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(
                        onClick = onToggleCrop,
                        shape = CircleShape,
                        colors = ButtonDefaults.textButtonColors(contentColor = scheme.onSurfaceVariant),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("image_crop_cancel"),
                    ) {
                        Icon(MaterialSymbols.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.common_cancel), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }

                    TextButton(
                        onClick = onResetCrop,
                        shape = CircleShape,
                        colors = ButtonDefaults.textButtonColors(contentColor = scheme.onSurfaceVariant),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Icon(MaterialSymbols.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.common_reset), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }

                    Button(
                        onClick = onApplyCrop,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("image_crop_apply"),
                    ) {
                        Icon(MaterialSymbols.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.editor_apply_crop), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.padding(FloatingToolbarPillPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FloatingToolbarScrollableStrip(
                    maxWidth = floatingToolbarStripMaxWidth(5),
                    modifier = Modifier.testTag("image_toolbar_scroll"),
                ) {
                    ImageBarAction(MaterialSymbols.Crop, "Crop", onClick = onToggleCrop, tag = "image_action_crop")
                    // Keep the clockwise icon unmirrored in RTL for a fixed +90° clockwise rotation.
                    val rotateCwIcon = MaterialSymbols.RotateRight
                    ImageBarAction(rotateCwIcon, "Rotate", onClick = onRotate90, tag = "image_action_rotate")
                    ImageBarAction(MaterialSymbols.Flip, "Flip", onClick = onFlipHorizontal, tag = "image_action_flip")
                    ImageBarAction(
                        icon = if (aspectLocked) MaterialSymbols.Lock else MaterialSymbols.LockOpen,
                        label = if (aspectLocked) "Aspect lock on" else "Aspect lock off",
                        selected = aspectLocked,
                        onClick = onToggleAspectLock,
                        tag = "image_action_lock",
                    )
                    ImageBarAction(MaterialSymbols.Image, "Replace", onClick = onReplace, tag = "image_action_replace")
                    ImageBarAction(MaterialSymbols.Delete, "Delete", destructive = true, onClick = onDelete, tag = "image_action_delete")
                }
            }
        }
    }
}

@Composable
private fun ImageBarAction(
    icon: ImageVector,
    label: String,
    selected: Boolean = false,
    destructive: Boolean = false,
    tag: String,
    onClick: () -> Unit,
) {
    CircularTonalToolbarButton(
        icon = icon,
        contentDescription = label,
        selected = selected,
        destructive = destructive,
        tag = tag,
        role = Role.Button,
        onClick = onClick,
    )
}

// =================================================================================================
// 5. On-Demand Style Popover (Appears only when customizing active tool)
// =================================================================================================

private val penColorPresets = MattarEditorSwatches.penPalette.map { it.argb to it.label }

private val highlighterColorPresets = MattarEditorSwatches.highlighterPalette.map { it.argb to it.label }

private val signMarkColors = MattarEditorSwatches.signaturePalette.map { it.argb to it.label }

private val dateFormatPresets = listOf(
    "MMM dd, yyyy",
    "MM/dd/yyyy",
    "yyyy-MM-dd",
    "dd MMM yyyy",
)

// =================================================================================================
// 1b. Interactive Signature Staging Overlay
// =================================================================================================

data class PendingSignatureDraft(
    val pageIndex: Int,
    val bitmap: Bitmap,
    val xPt: Float,
    val yPt: Float,
    val widthPt: Float,
    val heightPt: Float,
    val id: String = java.util.UUID.randomUUID().toString(),
)

@Composable
fun SignatureDraftOverlay(
    draft: PendingSignatureDraft,
    hostScope: PageOverlayHostScope,
    onDraftChange: (PendingSignatureDraft) -> Unit,
    onConfirm: (PendingSignatureDraft) -> Unit,
    onCancel: () -> Unit,
    pageWidthDp: Dp = hostScope.pageWidthDp,
    pageHeightDp: Dp = hostScope.pageHeightDp,
) {
    val scheme = MaterialTheme.colorScheme
    val s = hostScope.scaleFactor
    val pageW = hostScope.geometry.widthPt
    val pageH = hostScope.geometry.heightPt
    val imageBitmap = remember(draft.bitmap) { draft.bitmap.asImageBitmap() }
    val latestDraft by rememberUpdatedState(draft)
    val latestOnChange by rememberUpdatedState(onDraftChange)
    val latestOnConfirm by rememberUpdatedState(onConfirm)
    val latestOnCancel by rememberUpdatedState(onCancel)
    var focused by remember(draft.id) { mutableStateOf(false) }

    val moveUpLabel = stringResource(R.string.action_move_up)
    val moveDownLabel = stringResource(R.string.action_move_down)
    val moveLeftLabel = stringResource(R.string.action_move_left)
    val moveRightLabel = stringResource(R.string.action_move_right)
    val growLabel = stringResource(R.string.action_grow)
    val shrinkLabel = stringResource(R.string.action_shrink)
    val placeLabel = stringResource(R.string.action_place_signature)
    val cancelLabel = stringResource(R.string.action_cancel_signature)
    val stagedSignatureLabel = stringResource(R.string.staged_signature_cd)

    val aspect = (draft.widthPt / draft.heightPt.coerceAtLeast(1f)).coerceIn(0.2f, 8f)
    val leftDp = hostScope.toScreenDp(draft.xPt)
    val topDp = hostScope.toScreenDp(draft.yPt)
    val widthDp = hostScope.toScreenDp(draft.widthPt).coerceAtLeast(48.dp)
    val heightDp = hostScope.toScreenDp(draft.heightPt).coerceAtLeast(24.dp)

    fun nudgeDraft(dxPt: Float, dyPt: Float) {
        val cur = latestDraft
        val nx = (cur.xPt + dxPt).coerceIn(
            4f,
            (pageW - cur.widthPt - 4f).coerceAtLeast(4f),
        )
        val ny = (cur.yPt + dyPt).coerceIn(
            4f,
            (pageH - cur.heightPt - 4f).coerceAtLeast(4f),
        )
        latestOnChange(cur.copy(xPt = nx, yPt = ny))
    }

    fun resizeDraft(scaleFactor: Float) {
        val cur = latestDraft
        val maxW = (pageW - cur.xPt - 4f).coerceAtLeast(48f)
        val maxH = (pageH - cur.yPt - 4f).coerceAtLeast(20f)
        val targetW = (cur.widthPt * scaleFactor).coerceIn(48f, maxW)
        val nextH = (targetW / aspect).coerceIn(20f, maxH)
        val finalW = (nextH * aspect).coerceIn(48f, maxW)
        latestOnChange(cur.copy(widthPt = finalW, heightPt = nextH))
    }

    // Draggable signature box + aspect-locked corner resize handle (positioned independently at draft coordinates)
    val extendedColors = LocalMattarExtendedColors.current
    Box(
        modifier = Modifier
            .zIndex(42f)
            .offset(x = leftDp, y = topDp)
            .size(width = widthDp + 24.dp, height = heightDp + 24.dp),
    ) {
        Box(
            modifier = Modifier
                .size(width = widthDp, height = heightDp)
                .clip(MaterialTheme.shapes.extraSmall)
                .background(extendedColors.documentPaper.copy(alpha = 0.25f))
                .border(1.8.dp, scheme.primary, MaterialTheme.shapes.extraSmall)
                .onFocusChanged { focused = it.isFocused }
                .drawBehind {
                    if (focused) {
                        drawRect(
                            color = scheme.primary,
                            style = Stroke(2.dp.toPx()),
                        )
                    }
                }
                .semantics {
                    contentDescription = stagedSignatureLabel
                    customActions = listOf(
                        CustomAccessibilityAction(moveUpLabel) {
                            nudgeDraft(0f, -12f)
                            true
                        },
                        CustomAccessibilityAction(moveDownLabel) {
                            nudgeDraft(0f, 12f)
                            true
                        },
                        CustomAccessibilityAction(moveLeftLabel) {
                            nudgeDraft(-12f, 0f)
                            true
                        },
                        CustomAccessibilityAction(moveRightLabel) {
                            nudgeDraft(12f, 0f)
                            true
                        },
                        CustomAccessibilityAction(growLabel) {
                            resizeDraft(1.15f)
                            true
                        },
                        CustomAccessibilityAction(shrinkLabel) {
                            resizeDraft(0.85f)
                            true
                        },
                        CustomAccessibilityAction(placeLabel) {
                            latestOnConfirm(latestDraft)
                            true
                        },
                        CustomAccessibilityAction(cancelLabel) {
                            latestOnCancel()
                            true
                        },
                    )
                }
                .overlayKeyboardNavigation(
                    onMove = { dxPt, dyPt -> nudgeDraft(dxPt, dyPt) },
                    onResize = { scaleFactor -> resizeDraft(scaleFactor) },
                    onConfirmOrToggle = { latestOnConfirm(latestDraft) },
                    onDismiss = { latestOnCancel() },
                    onDelete = { latestOnCancel() },
                )
                .focusable()
                .pointerInput(draft.id, s) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        nudgeDraft(dragAmount.x / s, dragAmount.y / s)
                    }
                }
                .testTag("signature_draft_box"),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.foundation.Image(
                bitmap = imageBitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Bottom-right corner aspect-ratio locked resize handle (48dp touch target)
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(48.dp)
                .pointerInput(draft.id, s, aspect) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        val cur = latestDraft
                        val maxW = (pageW - cur.xPt - 4f).coerceAtLeast(48f)
                        val nextW = (cur.widthPt + dragAmount.x / s).coerceIn(48f, maxW)
                        val nextH = (nextW / aspect).coerceIn(20f, (pageH - cur.yPt - 4f).coerceAtLeast(20f))
                        val finalW = (nextH * aspect).coerceIn(48f, maxW)
                        latestOnChange(cur.copy(widthPt = finalW, heightPt = nextH))
                    }
                }
                .testTag("signature_draft_resize_handle"),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = scheme.primary,
                border = BorderStroke(2.dp, scheme.surface),
                shadowElevation = 3.dp,
                modifier = Modifier.size(18.dp),
            ) {}
        }
    }

    // Edge-aware borderless floating Confirm / Cancel action pill
    FloatingOverlayActionPill(
        anchorLeftDp = leftDp,
        anchorTopDp = topDp,
        anchorWidthDp = widthDp,
        anchorHeightDp = heightDp,
        pageWidthDp = pageWidthDp,
        pageHeightDp = pageHeightDp,
        hostScope = hostScope,
        zIndex = 44f,
        fallbackWidthDp = 112f,
        fallbackHeightDp = 56f,
        anchorEndClearanceDp = 24.dp,
        anchorBottomClearanceDp = 24.dp,
        sizeKey = draft.id,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        testTag = "signature_draft_actions",
    ) {
        IconButton(
            onClick = { latestOnConfirm(latestDraft) },
            modifier = Modifier
                .size(48.dp)
                .testTag("signature_draft_confirm"),
        ) {
            Icon(
                imageVector = MaterialSymbols.Check,
                contentDescription = placeLabel,
                tint = scheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
        IconButton(
            onClick = { latestOnCancel() },
            modifier = Modifier
                .size(48.dp)
                .testTag("signature_draft_cancel"),
        ) {
            Icon(
                imageVector = MaterialSymbols.Delete,
                contentDescription = cancelLabel,
                tint = scheme.error,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// =================================================================================================
// 1c. Interactive Fill & Sign Form Mark Staging & Tracked Overlay
// =================================================================================================

data class PendingFormMarkDraft(
    val pageIndex: Int,
    val markType: String,
    val text: String,
    val xPt: Float,
    val yPt: Float,
    val sizePt: Float = 14f,
    val colorArgb: Int = MattarEditorSwatches.Ink,
    val id: String = java.util.UUID.randomUUID().toString(),
) {
    fun boundsPt(): RectF {
        val (w, h) = PdfDocumentOperations.computeFormMarkBoundsPt(markType, text, sizePt)
        return RectF(xPt, yPt, xPt + w, yPt + h)
    }

    fun clampedToPage(pageWidthPt: Float, pageHeightPt: Float): PendingFormMarkDraft {
        val safeSize = sizePt.coerceIn(8f, 48f)
        val (w, h) = PdfDocumentOperations.computeFormMarkBoundsPt(markType, text, safeSize)
        val raw = RectF(xPt, yPt, xPt + w, yPt + h)
        val margin = 4f
        val maxLeft = (pageWidthPt - raw.width() - margin).coerceAtLeast(margin)
        val maxTop = (pageHeightPt - raw.height() - margin).coerceAtLeast(margin)
        val clampedLeft = raw.left.coerceIn(margin, maxLeft)
        val clampedTop = raw.top.coerceIn(margin, maxTop)
        return copy(
            xPt = xPt + (clampedLeft - raw.left),
            yPt = yPt + (clampedTop - raw.top),
            sizePt = safeSize,
        )
    }
}

@Composable
fun FormMarkDraftOverlay(
    draft: PendingFormMarkDraft,
    hostScope: PageOverlayHostScope,
    onDraftChange: (PendingFormMarkDraft) -> Unit,
    onConfirm: (PendingFormMarkDraft) -> Unit,
    onCancel: () -> Unit,
    pageWidthDp: Dp = hostScope.pageWidthDp,
    pageHeightDp: Dp = hostScope.pageHeightDp,
) {
    val scheme = MaterialTheme.colorScheme
    val s = hostScope.scaleFactor
    val pageW = hostScope.geometry.widthPt
    val pageH = hostScope.geometry.heightPt
    val latestDraft by rememberUpdatedState(draft)
    val latestOnChange by rememberUpdatedState(onDraftChange)
    val latestOnConfirm by rememberUpdatedState(onConfirm)
    val latestOnCancel by rememberUpdatedState(onCancel)
    var focused by remember(draft.id) { mutableStateOf(false) }

    val moveUpLabel = stringResource(R.string.action_move_up)
    val moveDownLabel = stringResource(R.string.action_move_down)
    val moveLeftLabel = stringResource(R.string.action_move_left)
    val moveRightLabel = stringResource(R.string.action_move_right)
    val growLabel = stringResource(R.string.action_grow)
    val shrinkLabel = stringResource(R.string.action_shrink)
    val placeLabel = stringResource(R.string.action_place_form_mark)
    val cancelLabel = stringResource(R.string.action_cancel_form_mark)
    val stagedLabel = stringResource(R.string.staged_form_mark_cd)
    val decreaseSizeCd = stringResource(R.string.sign_mark_decrease_size_cd)
    val increaseSizeCd = stringResource(R.string.sign_mark_increase_size_cd)

    val bounds = remember(draft.markType, draft.text, draft.xPt, draft.yPt, draft.sizePt) {
        draft.boundsPt()
    }
    val leftDp = hostScope.toScreenDp(bounds.left)
    val topDp = hostScope.toScreenDp(bounds.top)
    val widthDp = hostScope.toScreenDp(bounds.width()).coerceAtLeast(36.dp)
    val heightDp = hostScope.toScreenDp(bounds.height()).coerceAtLeast(28.dp)

    fun nudgeDraft(dxPt: Float, dyPt: Float) {
        val cur = latestDraft
        latestOnChange(cur.copy(xPt = cur.xPt + dxPt, yPt = cur.yPt + dyPt).clampedToPage(pageW, pageH))
    }

    fun resizeDraft(deltaPt: Float) {
        val cur = latestDraft
        val nextSize = (cur.sizePt + deltaPt).coerceIn(8f, 48f)
        latestOnChange(cur.copy(sizePt = nextSize).clampedToPage(pageW, pageH))
    }

    val extendedColors = LocalMattarExtendedColors.current
    val markColor = Color(draft.colorArgb or (0xFF shl 24))
    Box(
        modifier = Modifier
            .zIndex(42f)
            .offset(x = leftDp, y = topDp)
            .size(width = widthDp + 24.dp, height = heightDp + 24.dp),
    ) {
        Box(
            modifier = Modifier
                .size(width = widthDp, height = heightDp)
                .clip(MaterialTheme.shapes.extraSmall)
                .background(extendedColors.documentPaper.copy(alpha = 0.28f))
                .border(1.8.dp, scheme.primary, MaterialTheme.shapes.extraSmall)
                .onFocusChanged { focused = it.isFocused }
                .drawBehind {
                    if (focused) {
                        drawRect(color = scheme.primary, style = Stroke(2.dp.toPx()))
                    }
                }
                .semantics {
                    contentDescription = stagedLabel
                    customActions = listOf(
                        CustomAccessibilityAction(moveUpLabel) {
                            nudgeDraft(0f, -8f)
                            true
                        },
                        CustomAccessibilityAction(moveDownLabel) {
                            nudgeDraft(0f, 8f)
                            true
                        },
                        CustomAccessibilityAction(moveLeftLabel) {
                            nudgeDraft(-8f, 0f)
                            true
                        },
                        CustomAccessibilityAction(moveRightLabel) {
                            nudgeDraft(8f, 0f)
                            true
                        },
                        CustomAccessibilityAction(growLabel) {
                            resizeDraft(2f)
                            true
                        },
                        CustomAccessibilityAction(shrinkLabel) {
                            resizeDraft(-2f)
                            true
                        },
                        CustomAccessibilityAction(placeLabel) {
                            latestOnConfirm(latestDraft)
                            true
                        },
                        CustomAccessibilityAction(cancelLabel) {
                            latestOnCancel()
                            true
                        },
                    )
                }
                .overlayKeyboardNavigation(
                    onMove = { dxPt, dyPt -> nudgeDraft(dxPt, dyPt) },
                    onResize = { factor -> resizeDraft(if (factor > 1f) 2f else -2f) },
                    onConfirmOrToggle = { latestOnConfirm(latestDraft) },
                    onDismiss = { latestOnCancel() },
                    onDelete = { latestOnCancel() },
                )
                .focusable()
                .pointerInput(draft.id, s) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        nudgeDraft(dragAmount.x / s, dragAmount.y / s)
                    }
                }
                .testTag("form_mark_draft_box"),
            contentAlignment = Alignment.Center,
        ) {
            if (draft.markType.lowercase() == "date" || draft.markType.lowercase() == "text") {
                val fontSp = (hostScope.toScreenDp(draft.sizePt).value).coerceIn(10f, 44f).sp
                Text(
                    text = draft.text,
                    color = markColor,
                    fontSize = fontSp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            } else {
                ComposeCanvas(modifier = Modifier.fillMaxSize().padding(4.dp)) {
                    val strokeW = (size.minDimension * 0.14f).coerceIn(2f, 8f)
                    when (draft.markType.lowercase()) {
                        "check" -> {
                            val p = Path().apply {
                                moveTo(size.width * 0.12f, size.height * 0.55f)
                                lineTo(size.width * 0.40f, size.height * 0.85f)
                                lineTo(size.width * 0.90f, size.height * 0.18f)
                            }
                            drawPath(p, color = markColor, style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                        "cross" -> {
                            drawLine(markColor, Offset(size.width * 0.18f, size.height * 0.18f), Offset(size.width * 0.82f, size.height * 0.82f), strokeWidth = strokeW, cap = StrokeCap.Round)
                            drawLine(markColor, Offset(size.width * 0.82f, size.height * 0.18f), Offset(size.width * 0.18f, size.height * 0.82f), strokeWidth = strokeW, cap = StrokeCap.Round)
                        }
                        "dot" -> {
                            drawCircle(color = markColor, radius = size.minDimension * 0.28f)
                        }
                        "circle" -> {
                            drawOval(color = markColor, style = Stroke(width = strokeW))
                        }
                        "line" -> {
                            val midY = size.height / 2f
                            drawLine(markColor, Offset(size.width * 0.06f, midY), Offset(size.width * 0.94f, midY), strokeWidth = strokeW, cap = StrokeCap.Round)
                        }
                    }
                }
            }
        }

        // Bottom-right corner resize handle (48dp touch target)
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(48.dp)
                .pointerInput(draft.id, s) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        val deltaPt = ((dragAmount.x + dragAmount.y) * 0.35f) / s
                        resizeDraft(deltaPt)
                    }
                }
                .testTag("form_mark_draft_resize_handle"),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = scheme.primary,
                border = BorderStroke(2.dp, scheme.surface),
                shadowElevation = 3.dp,
                modifier = Modifier.size(18.dp),
            ) {}
        }
    }

    FloatingOverlayActionPill(
        anchorLeftDp = leftDp,
        anchorTopDp = topDp,
        anchorWidthDp = widthDp,
        anchorHeightDp = heightDp,
        pageWidthDp = pageWidthDp,
        pageHeightDp = pageHeightDp,
        hostScope = hostScope,
        zIndex = 44f,
        fallbackWidthDp = 204f,
        fallbackHeightDp = 56f,
        anchorEndClearanceDp = 24.dp,
        anchorBottomClearanceDp = 24.dp,
        sizeKey = draft.id,
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        testTag = "form_mark_draft_actions",
    ) {
        IconButton(
            onClick = { resizeDraft(-2f) },
            modifier = Modifier
                .size(48.dp)
                .testTag("form_mark_draft_shrink"),
        ) {
            Icon(
                imageVector = MaterialSymbols.HorizontalRule,
                contentDescription = decreaseSizeCd,
                tint = scheme.onSurface,
                modifier = Modifier.size(18.dp),
            )
        }
        IconButton(
            onClick = { resizeDraft(2f) },
            modifier = Modifier
                .size(48.dp)
                .testTag("form_mark_draft_grow"),
        ) {
            Icon(
                imageVector = MaterialSymbols.Add,
                contentDescription = increaseSizeCd,
                tint = scheme.onSurface,
                modifier = Modifier.size(18.dp),
            )
        }
        IconButton(
            onClick = { latestOnConfirm(latestDraft) },
            modifier = Modifier
                .size(48.dp)
                .testTag("form_mark_draft_confirm"),
        ) {
            Icon(
                imageVector = MaterialSymbols.Check,
                contentDescription = placeLabel,
                tint = scheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
        IconButton(
            onClick = { latestOnCancel() },
            modifier = Modifier
                .size(48.dp)
                .testTag("form_mark_draft_cancel"),
        ) {
            Icon(
                imageVector = MaterialSymbols.Delete,
                contentDescription = cancelLabel,
                tint = scheme.error,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
fun TrackedFormMarkOverlay(
    marks: List<PdfTrackedFormMark>,
    trackedMarkIds: Set<String>,
    selectedMarkId: String?,
    hostScope: PageOverlayHostScope,
    pageWidthDp: Dp,
    onSelectMark: (String?) -> Unit,
    onUpdateMark: (PdfTrackedFormMark) -> Unit,
    onDeleteMark: (PdfTrackedFormMark) -> Unit,
) {
    val s = hostScope.scaleFactor
    val a11yLabel = stringResource(R.string.tracked_form_mark_cd)
    marks.filter { it.id in trackedMarkIds }.forEach { mark ->
        val bounds = remember(mark.x, mark.y, mark.width, mark.height) {
            RectF(
                mark.x,
                mark.y,
                mark.x + max(mark.width, 16f),
                mark.y + max(mark.height, 14f),
            )
        }
        EditableRectBoxOverlay(
            id = mark.id,
            boundsPt = bounds,
            rotationDegrees = 0f,
            isSelected = selectedMarkId == mark.id,
            interactiveSelection = true,
            hostScope = hostScope,
            pageWidthDp = pageWidthDp,
            testTag = "tracked_form_mark_${mark.id}",
            deleteTestTag = "delete_tracked_form_mark_button",
            accessibilityLabel = a11yLabel,
            onSelect = onSelectMark,
            onBoundsCommitted = { oldBounds, newBounds, isMoveOnly ->
                val dx = newBounds.left - oldBounds.left
                val dy = newBounds.top - oldBounds.top
                val newSize = if (isMoveOnly) {
                    mark.fontSize
                } else {
                    val scaleRatio = (newBounds.height() / max(oldBounds.height(), 1f)).coerceIn(0.4f, 4f)
                    (mark.fontSize * scaleRatio).coerceIn(8f, 48f)
                }
                val newOriginX = mark.x + dx
                val newOriginY = mark.y + dy
                val (newW, newH) = PdfDocumentOperations.computeFormMarkBoundsPt(mark.markType, mark.text, newSize)
                onUpdateMark(
                    mark.copy(
                        x = newOriginX,
                        y = newOriginY,
                        width = newW,
                        height = newH,
                        fontSize = newSize,
                    ),
                )
            },
            onRotationCommitted = null,
            onDelete = { onDeleteMark(mark) },
        ) { activeRect, _ ->
            ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                val c = Color(mark.color or (0xFF shl 24)).copy(alpha = 0.75f)
                drawRect(
                    color = c,
                    topLeft = Offset(activeRect.left * s, activeRect.top * s),
                    size = Size(max(activeRect.width() * s, 8f), max(activeRect.height() * s, 8f)),
                    style = Stroke(width = 1.5.dp.toPx()),
                )
            }
        }
    }
}

@Composable
fun AnnotateStylePopover(
    tool: AnnotateTool,
    penColor: Int,
    penWidth: Float,
    penOpacity: Float,
    highlighterColor: Int,
    highlighterWidth: Float,
    highlighterOpacity: Float,
    underlineColor: Int,
    strikeoutColor: Int,
    shapeColor: Int,
    shapeWidth: Float,
    shapeType: ShapeType,
    onPenColor: (Int) -> Unit,
    onPenWidth: (Float) -> Unit,
    onPenOpacity: (Float) -> Unit,
    onHighlighterColor: (Int) -> Unit,
    onHighlighterWidth: (Float) -> Unit,
    onHighlighterOpacity: (Float) -> Unit,
    onUnderlineColor: (Int) -> Unit,
    onStrikeoutColor: (Int) -> Unit,
    onShapeColor: (Int) -> Unit,
    onShapeWidth: (Float) -> Unit,
    onShapeType: (ShapeType) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectHighlightMode: ((AnnotateTool) -> Unit)? = null,
    stylusOnlyMode: Boolean = false,
    onStylusOnlyModeChange: ((Boolean) -> Unit)? = null,
    shapeFillColor: Int? = null,
    shapeOpacity: Float = 1f,
    onShapeFillColor: ((Int?) -> Unit)? = null,
    onShapeOpacity: ((Float) -> Unit)? = null,
    freeTextColor: Int = MattarEditorSwatches.Ink,
    freeTextFontSize: Float = 14f,
    freeTextFontFamily: String = "Helvetica",
    freeTextAlignment: TextAlignment = TextAlignment.Left,
    freeTextFillColor: Int? = null,
    freeTextBorderColor: Int? = null,
    freeTextBorderWidth: Float = 1f,
    freeTextOpacity: Float = 1f,
    onFreeTextColor: ((Int) -> Unit)? = null,
    onFreeTextFontSize: ((Float) -> Unit)? = null,
    onFreeTextFontFamily: ((String) -> Unit)? = null,
    onFreeTextAlignment: ((TextAlignment) -> Unit)? = null,
    onFreeTextFillColor: ((Int?) -> Unit)? = null,
    onFreeTextBorderColor: ((Int?) -> Unit)? = null,
    onFreeTextBorderWidth: ((Float) -> Unit)? = null,
    onFreeTextOpacity: ((Float) -> Unit)? = null,
    maxHeight: Dp = 360.dp,
) {
    val scheme = MaterialTheme.colorScheme
    val isTextHighlight = tool == AnnotateTool.Highlight
    val isFreehandHighlighter = tool == AnnotateTool.Highlighter
    val isHighlighter = isTextHighlight || isFreehandHighlighter
    val isPen = tool == AnnotateTool.Pen
    val isEraser = tool == AnnotateTool.Eraser
    val isFreeText = tool == AnnotateTool.FreeText
    val isShape = tool in listOf(AnnotateTool.Shape, AnnotateTool.Rectangle, AnnotateTool.Circle, AnnotateTool.Arrow, AnnotateTool.Line)
    val supportsStrokeControls = isPen || isFreehandHighlighter || isShape

    val title = when {
        isTextHighlight -> "Text highlight"
        isFreehandHighlighter -> "Freehand highlight"
        isPen -> "Pen"
        isEraser -> stringResource(R.string.viewer_tool_eraser)
        tool == AnnotateTool.Underline -> "Underline color"
        tool == AnnotateTool.Strikeout -> "Strikethrough color"
        isShape -> stringResource(R.string.annotation_style_shape_title)
        isFreeText -> stringResource(R.string.viewer_freetext_style_title)
        else -> return
    }
    val activeColor = when {
        isHighlighter -> highlighterColor
        isPen -> penColor
        tool == AnnotateTool.Underline -> underlineColor
        tool == AnnotateTool.Strikeout -> strikeoutColor
        isFreeText -> freeTextColor
        else -> shapeColor
    }
    val swatches = if (isHighlighter) highlighterColorPresets else penColorPresets
    val onPickColor: (Int) -> Unit = when {
        isHighlighter -> onHighlighterColor
        isPen -> onPenColor
        tool == AnnotateTool.Underline -> onUnderlineColor
        tool == AnnotateTool.Strikeout -> onStrikeoutColor
        isFreeText -> { c -> onFreeTextColor?.invoke(c) }
        else -> onShapeColor
    }

    ResponsiveStylePopoverContainer(
        maxHeight = maxHeight,
        modifier = modifier,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = MaterialSymbols.Close,
                    contentDescription = stringResource(R.string.close_sheet_cd, title),
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        if (isHighlighter && onSelectHighlightMode != null) {
            val highlightModes = listOf(
                AnnotateTool.Highlight to "Text",
                AnnotateTool.Highlighter to "Freehand",
            )
            com.mattar.app.designsystem.components.ConnectedButtonGroup(
                options = highlightModes.map { it.second },
                selectedIndex = highlightModes.indexOfFirst { it.first == tool }.coerceAtLeast(0),
                onSelect = { idx -> onSelectHighlightMode(highlightModes[idx].first) },
                itemTestTag = { _, label -> "highlight_mode_${label.lowercase()}" },
            )
        }

        if (isShape) {
            val shapeItems = listOf(
                Triple(ShapeType.Rectangle, MaterialSymbols.CropSquare, stringResource(R.string.shape_rectangle)),
                Triple(ShapeType.Circle, MaterialSymbols.RadioButtonUnchecked, stringResource(R.string.shape_circle)),
                Triple(ShapeType.Arrow, MaterialSymbols.TrendingFlat, stringResource(R.string.shape_arrow)),
                Triple(ShapeType.Line, MaterialSymbols.HorizontalRule, stringResource(R.string.shape_line)),
            )
            com.mattar.app.designsystem.components.ConnectedButtonGroup(
                items = shapeItems,
                selectedIndex = shapeItems.indexOfFirst { it.first == shapeType }.coerceAtLeast(0),
                onSelect = { idx -> onShapeType(shapeItems[idx].first) },
                itemModifier = { _, (type, _, _) -> Modifier.testTag("shape_chip_${type.name.lowercase()}") },
                itemLabel = { _, (_, _, shapeLabel) -> shapeLabel },
            ) { _, (_, icon, _), _ ->
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp),
                )
            }
        }

        // Color swatches (hidden for Eraser which only exposes Stylus-only mode)
        if (!isEraser) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                swatches.forEach { (argb, name) ->
                    val selected = (activeColor and 0x00FFFFFF) == (argb and 0x00FFFFFF)
                    AccessibleColorSwatch(
                        color = Color(argb or (0xFF shl 24)),
                        selected = selected,
                        contentDescription = stringResource(R.string.color_swatch_cd, name),
                        onClick = { onPickColor(argb) },
                        visualSize = 30.dp,
                        unselectedVisualSize = 24.dp,
                        modifier = Modifier.testTag("annotate_color_${name.lowercase()}"),
                    )
                }
            }
        }

        if (supportsStrokeControls) {
            val curWidth = when {
                isHighlighter -> highlighterWidth
                isPen -> penWidth
                else -> shapeWidth
            }
            val widthRange = when {
                isHighlighter -> 6f..34f
                isPen -> 1f..18f
                else -> 1f..10f
            }
            val curOpacity = when {
                isHighlighter -> highlighterOpacity
                isPen -> penOpacity
                else -> shapeOpacity
            }

            // Live stroke preview strip
            val extendedColors = LocalMattarExtendedColors.current
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(32.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(extendedColors.documentPaper),
                contentAlignment = Alignment.Center,
            ) {
                ComposeCanvas(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                    val y = size.height / 2f
                    drawLine(
                        color = Color(activeColor or (0xFF shl 24)).copy(alpha = curOpacity),
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = (curWidth * 1.4f).dp.toPx().coerceAtMost(size.height * 0.78f),
                        cap = StrokeCap.Round,
                    )
                }
            }

            // Size slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.editor_size),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(min = 54.dp),
                )
                val strokeSizeCd = stringResource(R.string.viewer_overlay_stroke_size_cd)
                Slider(
                    value = curWidth,
                    onValueChange = { v ->
                        when {
                            isHighlighter -> onHighlighterWidth(v)
                            isPen -> onPenWidth(v)
                            else -> onShapeWidth(v)
                        }
                    },
                    valueRange = widthRange,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = strokeSizeCd }
                        .testTag("annotate_stroke_size_slider"),
                )
                Text(
                    stringResource(R.string.common_points_unit, curWidth.roundToInt()),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                    modifier = Modifier.widthIn(min = 42.dp),
                    textAlign = TextAlign.End,
                )
            }
        }

        if (isShape && (shapeType == ShapeType.Rectangle || shapeType == ShapeType.Circle) && onShapeFillColor != null) {
            NullableColorSwatchRow(
                label = stringResource(R.string.annotation_style_fill_color),
                selectedColor = shapeFillColor,
                noneContentDescription = stringResource(R.string.annotation_style_fill_none_cd),
                testTagPrefix = "shape_fill",
                onSelectColor = onShapeFillColor,
            )
        }

        if (isPen || isHighlighter || (isShape && onShapeOpacity != null)) {
            val curOpacity = when {
                isHighlighter -> highlighterOpacity
                isPen -> penOpacity
                else -> shapeOpacity
            }
            val opacityRange = if (isHighlighter) 0.15f..0.75f else 0.15f..1.0f
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.editor_opacity),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(min = 54.dp),
                )
                val opacityCd = stringResource(R.string.viewer_overlay_opacity_cd)
                Slider(
                    value = curOpacity,
                    onValueChange = { v ->
                        when {
                            isHighlighter -> onHighlighterOpacity(v)
                            isPen -> onPenOpacity(v)
                            else -> onShapeOpacity?.invoke(v)
                        }
                    },
                    valueRange = opacityRange,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = opacityCd }
                        .testTag("annotate_opacity_slider"),
                )
                Text(
                    "${(curOpacity * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                    modifier = Modifier.widthIn(min = 42.dp),
                    textAlign = TextAlign.End,
                )
            }
        }

        if (isFreeText) {
            val fontOptions = listOf(
                "Helvetica" to stringResource(R.string.viewer_freetext_font_helvetica),
                "Times" to stringResource(R.string.viewer_freetext_font_times),
                "Courier" to stringResource(R.string.viewer_freetext_font_courier),
            )
            com.mattar.app.designsystem.components.ConnectedButtonGroup(
                options = fontOptions.map { it.second },
                selectedIndex = fontOptions.indexOfFirst { it.first.equals(freeTextFontFamily, ignoreCase = true) }.coerceAtLeast(0),
                onSelect = { idx -> onFreeTextFontFamily?.invoke(fontOptions[idx].first) },
                itemTestTag = { idx, _ -> "freetext_font_${fontOptions[idx].first.lowercase()}" },
            )

            val alignItems = listOf(
                Triple(TextAlignment.Left, MaterialSymbols.FormatAlignLeft, stringResource(R.string.editor_align_left)),
                Triple(TextAlignment.Center, MaterialSymbols.FormatAlignCenter, stringResource(R.string.editor_align_center)),
                Triple(TextAlignment.Right, MaterialSymbols.FormatAlignRight, stringResource(R.string.editor_align_right)),
            )
            com.mattar.app.designsystem.components.ConnectedButtonGroup(
                items = alignItems,
                selectedIndex = alignItems.indexOfFirst { it.first == freeTextAlignment }.coerceAtLeast(0),
                onSelect = { idx -> onFreeTextAlignment?.invoke(alignItems[idx].first) },
                itemModifier = { idx, _ -> Modifier.testTag("freetext_align_$idx") },
                itemLabel = { _, (_, _, desc) -> desc },
            ) { _, (_, icon, _), _ ->
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.viewer_freetext_font_size),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(min = 54.dp),
                )
                Slider(
                    value = freeTextFontSize.coerceIn(8f, 36f),
                    onValueChange = { onFreeTextFontSize?.invoke(it) },
                    valueRange = 8f..36f,
                    modifier = Modifier.weight(1f).testTag("freetext_font_size_slider"),
                )
                Text(
                    stringResource(R.string.common_points_unit, freeTextFontSize.roundToInt()),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                    modifier = Modifier.widthIn(min = 42.dp),
                    textAlign = TextAlign.End,
                )
            }

            if (onFreeTextFillColor != null) {
                NullableColorSwatchRow(
                    label = stringResource(R.string.viewer_freetext_fill_color),
                    selectedColor = freeTextFillColor,
                    noneContentDescription = stringResource(R.string.annotation_style_fill_none_cd),
                    testTagPrefix = "freetext_fill",
                    onSelectColor = onFreeTextFillColor,
                )
            }

            if (onFreeTextBorderColor != null) {
                NullableColorSwatchRow(
                    label = stringResource(R.string.viewer_freetext_border_color),
                    selectedColor = freeTextBorderColor,
                    noneContentDescription = stringResource(R.string.annotation_style_border_none_cd),
                    testTagPrefix = "freetext_border",
                    onSelectColor = onFreeTextBorderColor,
                )
            }

            if (freeTextBorderColor != null && onFreeTextBorderWidth != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.viewer_freetext_border_width),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 54.dp),
                    )
                    Slider(
                        value = freeTextBorderWidth.coerceIn(0.5f, 6f),
                        onValueChange = onFreeTextBorderWidth,
                        valueRange = 0.5f..6f,
                        modifier = Modifier.weight(1f).testTag("freetext_border_width_slider"),
                    )
                    Text(
                        stringResource(R.string.common_points_unit, freeTextBorderWidth.roundToInt()),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End,
                    )
                }
            }

            if (onFreeTextOpacity != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.editor_opacity),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 54.dp),
                    )
                    Slider(
                        value = freeTextOpacity.coerceIn(0.15f, 1f),
                        onValueChange = onFreeTextOpacity,
                        valueRange = 0.15f..1f,
                        modifier = Modifier.weight(1f).testTag("freetext_opacity_slider"),
                    )
                    Text(
                        "${(freeTextOpacity * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End,
                    )
                }
            }
        }

        if ((isPen || isFreehandHighlighter || isEraser) && onStylusOnlyModeChange != null) {
            com.mattar.app.designsystem.components.MattarSwitchRow(
                title = stringResource(R.string.editor_stylus_only),
                subtitle = stringResource(R.string.editor_stylus_only_subtitle),
                checked = stylusOnlyMode,
                onCheckedChange = onStylusOnlyModeChange,
                titleStyle = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .testTag("annotate_stylus_only_switch"),
            )
        }
    }
}

@Composable
fun SignStylePopover(
    signTool: SignTool,
    signDateFormat: String,
    signMarkColor: Int,
    onSelectSignTool: (SignTool) -> Unit,
    onSelectDateFormat: (String) -> Unit,
    onSelectMarkColor: (Int) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    signMarkSize: Float = 14f,
    onSelectMarkSize: ((Float) -> Unit)? = null,
    maxHeight: Dp = 360.dp,
) {
    val scheme = MaterialTheme.colorScheme
    val isMarkTool = signTool in listOf(SignTool.Check, SignTool.Cross, SignTool.Dot, SignTool.Circle, SignTool.Line)
    val isDateTool = signTool == SignTool.Date
    if (!isMarkTool && !isDateTool) return

    val popoverTitle = if (isMarkTool) "Form mark" else "Date format"
    ResponsiveStylePopoverContainer(
        maxHeight = maxHeight,
        modifier = modifier,
        shadowElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = popoverTitle,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
            )
            IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = MaterialSymbols.Close,
                    contentDescription = stringResource(R.string.close_sheet_cd, popoverTitle),
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        if (isMarkTool) {
            val markItems = listOf(
                Triple(SignTool.Check, "✓", stringResource(R.string.sign_mark_checkmark)),
                Triple(SignTool.Cross, "✗", stringResource(R.string.sign_mark_cross)),
                Triple(SignTool.Dot, "•", stringResource(R.string.sign_mark_dot)),
                Triple(SignTool.Circle, "○", stringResource(R.string.sign_mark_circle)),
                Triple(SignTool.Line, "—", stringResource(R.string.sign_mark_line)),
            )
            com.mattar.app.designsystem.components.ConnectedButtonGroup(
                items = markItems,
                selectedIndex = markItems.indexOfFirst { it.first == signTool }.coerceAtLeast(0),
                onSelect = { idx -> onSelectSignTool(markItems[idx].first) },
                itemModifier = { _, (tool, _, desc) ->
                    Modifier
                        .testTag("sign_mark_${tool.name.lowercase()}")
                        .semantics { contentDescription = desc }
                },
                itemLabel = { _, (_, _, desc) -> desc },
            ) { _, (_, symbol, _), _ ->
                Text(
                    text = symbol,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
        } else {
            val now = remember { Instant.now() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                dateFormatPresets.forEach { fmt ->
                    val sample = remember(fmt) { formatSignDate(fmt, now) }
                    val active = signDateFormat == fmt
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(CircleShape)
                            .background(if (active) scheme.primaryContainer else scheme.surfaceContainerLow)
                            .selectable(
                                selected = active,
                                role = Role.RadioButton,
                                onClick = { onSelectDateFormat(fmt) },
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = sample,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) scheme.onPrimaryContainer else scheme.onSurface,
                        )
                    }
                }
            }
        }

        // Ink color row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.editor_ink),
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 4.dp),
            )
            signMarkColors.forEach { (argb, name) ->
                val active = (signMarkColor and 0x00FFFFFF) == (argb and 0x00FFFFFF)
                AccessibleColorSwatch(
                    color = Color(argb or (0xFF shl 24)),
                    selected = active,
                    contentDescription = stringResource(R.string.color_swatch_cd, name),
                    onClick = { onSelectMarkColor(argb) },
                    visualSize = 26.dp,
                    unselectedVisualSize = 22.dp,
                    modifier = Modifier.testTag("sign_color_${name.lowercase()}"),
                )
            }
        }

        if (onSelectMarkSize != null) {
            val sizeCd = stringResource(R.string.sign_mark_size_slider_cd)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.sign_mark_size_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(min = 48.dp),
                )
                Slider(
                    value = signMarkSize.coerceIn(10f, 36f),
                    onValueChange = onSelectMarkSize,
                    valueRange = 10f..36f,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = sizeCd }
                        .testTag("sign_mark_size_slider"),
                )
                Text(
                    stringResource(R.string.common_points_unit, signMarkSize.roundToInt()),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                    modifier = Modifier.widthIn(min = 42.dp),
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

@Composable
private fun NullableColorSwatchRow(
    label: String,
    selectedColor: Int?,
    noneContentDescription: String,
    testTagPrefix: String,
    onSelectColor: (Int?) -> Unit,
    noneLabel: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 48.dp),
        )
        val isNoneSelected = selectedColor == null
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .selectable(
                    selected = isNoneSelected,
                    role = Role.RadioButton,
                    onClick = { onSelectColor(null) },
                )
                .semantics { contentDescription = noneContentDescription }
                .testTag("${testTagPrefix}_none"),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = if (isNoneSelected) scheme.primaryContainer else scheme.surfaceContainerLow,
                border = BorderStroke(
                    width = if (isNoneSelected) 2.dp else 1.dp,
                    color = if (isNoneSelected) scheme.primary else scheme.outlineVariant,
                ),
            ) {
                Text(
                    text = noneLabel ?: stringResource(R.string.viewer_freetext_color_none),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (isNoneSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isNoneSelected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        penColorPresets.forEach { (argb, name) ->
            val selected = selectedColor != null && (selectedColor and 0x00FFFFFF) == (argb and 0x00FFFFFF)
            AccessibleColorSwatch(
                color = Color(argb or (0xFF shl 24)),
                selected = selected,
                contentDescription = stringResource(R.string.color_swatch_cd, name),
                onClick = { onSelectColor(argb) },
                visualSize = 26.dp,
                unselectedVisualSize = 22.dp,
                modifier = Modifier.testTag("${testTagPrefix}_${name.lowercase()}"),
            )
        }
    }
}

sealed interface PlacedAnnotationStyleTarget {
    data class Ink(val annotation: PdfInkAnnotation) : PlacedAnnotationStyleTarget

    data class Shape(val annotation: PdfShapeAnnotation) : PlacedAnnotationStyleTarget

    data class Stamp(val annotation: PdfStampAnnotation) : PlacedAnnotationStyleTarget

    data class FreeText(val annotation: PdfFreeTextAnnotation) : PlacedAnnotationStyleTarget
}

@Composable
fun PlacedAnnotationStylePopover(
    target: PlacedAnnotationStyleTarget,
    onUpdateInk: (PdfInkAnnotation) -> Unit,
    onUpdateShape: (PdfShapeAnnotation) -> Unit,
    onUpdateStamp: (PdfStampAnnotation) -> Unit,
    onUpdateFreeText: (PdfFreeTextAnnotation) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 360.dp,
) {
    val scheme = MaterialTheme.colorScheme
    val title = when (target) {
        is PlacedAnnotationStyleTarget.Ink -> stringResource(R.string.annotation_style_ink_title)
        is PlacedAnnotationStyleTarget.Shape -> stringResource(R.string.annotation_style_shape_title)
        is PlacedAnnotationStyleTarget.Stamp -> stringResource(R.string.annotation_style_stamp_title)
        is PlacedAnnotationStyleTarget.FreeText -> stringResource(R.string.annotation_style_freetext_title)
    }
    ResponsiveStylePopoverContainer(
        maxHeight = maxHeight,
        modifier = modifier.testTag("placed_annotation_style_popover"),
        shadowElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
            )
            IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = MaterialSymbols.Close,
                    contentDescription = stringResource(R.string.close_sheet_cd, title),
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        when (target) {
            is PlacedAnnotationStyleTarget.Ink -> {
                val ink = target.annotation
                val firstPath = ink.paths.firstOrNull()
                val currentColor = firstPath?.color ?: MattarEditorSwatches.Blue
                var localStrokeWidth by remember(ink.id, firstPath?.strokeWidth) {
                    mutableFloatStateOf(firstPath?.strokeWidth ?: 3f)
                }
                var localOpacity by remember(ink.id, firstPath?.opacity) {
                    mutableFloatStateOf(firstPath?.opacity ?: 1f)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    penColorPresets.forEach { (argb, name) ->
                        AccessibleColorSwatch(
                            color = Color(argb or (0xFF shl 24)),
                            selected = (currentColor and 0x00FFFFFF) == (argb and 0x00FFFFFF),
                            contentDescription = stringResource(R.string.color_swatch_cd, name),
                            onClick = {
                                onUpdateInk(ink.copy(paths = ink.paths.map { it.copy(color = argb) }))
                            },
                            visualSize = 28.dp,
                            unselectedVisualSize = 24.dp,
                            modifier = Modifier.testTag("placed_ink_color_${name.lowercase()}"),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.editor_size),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 54.dp),
                    )
                    Slider(
                        value = localStrokeWidth.coerceIn(1f, 24f),
                        onValueChange = { localStrokeWidth = it },
                        onValueChangeFinished = {
                            onUpdateInk(ink.copy(paths = ink.paths.map { it.copy(strokeWidth = localStrokeWidth) }))
                        },
                        valueRange = 1f..24f,
                        modifier = Modifier.weight(1f).testTag("placed_ink_width_slider"),
                    )
                    Text(
                        stringResource(R.string.common_points_unit, localStrokeWidth.roundToInt()),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.editor_opacity),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 54.dp),
                    )
                    Slider(
                        value = localOpacity.coerceIn(0.15f, 1f),
                        onValueChange = { localOpacity = it },
                        onValueChangeFinished = {
                            onUpdateInk(ink.copy(paths = ink.paths.map { it.copy(opacity = localOpacity) }))
                        },
                        valueRange = 0.15f..1f,
                        modifier = Modifier.weight(1f).testTag("placed_ink_opacity_slider"),
                    )
                    Text(
                        "${(localOpacity * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End,
                    )
                }
            }

            is PlacedAnnotationStyleTarget.Shape -> {
                val shape = target.annotation
                var localStrokeWidth by remember(shape.id, shape.strokeWidth) {
                    mutableFloatStateOf(shape.strokeWidth)
                }
                var localOpacity by remember(shape.id, shape.opacity) {
                    mutableFloatStateOf(shape.opacity)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.annotation_style_stroke_color),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 48.dp),
                    )
                    penColorPresets.forEach { (argb, name) ->
                        AccessibleColorSwatch(
                            color = Color(argb or (0xFF shl 24)),
                            selected = (shape.strokeColor and 0x00FFFFFF) == (argb and 0x00FFFFFF),
                            contentDescription = stringResource(R.string.color_swatch_cd, name),
                            onClick = { onUpdateShape(shape.copy(strokeColor = argb)) },
                            visualSize = 26.dp,
                            unselectedVisualSize = 22.dp,
                            modifier = Modifier.testTag("placed_shape_stroke_${name.lowercase()}"),
                        )
                    }
                }
                if (shape.type == ShapeType.Rectangle || shape.type == ShapeType.Circle) {
                    NullableColorSwatchRow(
                        label = stringResource(R.string.annotation_style_fill_color),
                        selectedColor = shape.fillColor,
                        noneContentDescription = stringResource(R.string.annotation_style_fill_none_cd),
                        testTagPrefix = "placed_shape_fill",
                        onSelectColor = { onUpdateShape(shape.copy(fillColor = it)) },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.editor_size),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 54.dp),
                    )
                    Slider(
                        value = localStrokeWidth.coerceIn(1f, 10f),
                        onValueChange = { localStrokeWidth = it },
                        onValueChangeFinished = {
                            onUpdateShape(shape.copy(strokeWidth = localStrokeWidth))
                        },
                        valueRange = 1f..10f,
                        modifier = Modifier.weight(1f).testTag("placed_shape_width_slider"),
                    )
                    Text(
                        stringResource(R.string.common_points_unit, localStrokeWidth.roundToInt()),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.editor_opacity),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 54.dp),
                    )
                    Slider(
                        value = localOpacity.coerceIn(0.15f, 1f),
                        onValueChange = { localOpacity = it },
                        onValueChangeFinished = {
                            onUpdateShape(shape.copy(opacity = localOpacity))
                        },
                        valueRange = 0.15f..1f,
                        modifier = Modifier.weight(1f).testTag("placed_shape_opacity_slider"),
                    )
                    Text(
                        "${(localOpacity * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End,
                    )
                }
            }

            is PlacedAnnotationStyleTarget.Stamp -> {
                val stamp = target.annotation
                var localOpacity by remember(stamp.id, stamp.opacity) {
                    mutableFloatStateOf(stamp.opacity)
                }
                NullableColorSwatchRow(
                    label = stringResource(R.string.annotation_style_stamp_color),
                    selectedColor = stamp.colorArgb,
                    noneContentDescription = stringResource(R.string.annotation_style_stamp_default_color),
                    noneLabel = stringResource(R.string.annotation_style_stamp_default_color),
                    testTagPrefix = "placed_stamp_color",
                    onSelectColor = { onUpdateStamp(stamp.copy(colorArgb = it)) },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.editor_opacity),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 54.dp),
                    )
                    Slider(
                        value = localOpacity.coerceIn(0.15f, 1f),
                        onValueChange = { localOpacity = it },
                        onValueChangeFinished = {
                            onUpdateStamp(stamp.copy(opacity = localOpacity))
                        },
                        valueRange = 0.15f..1f,
                        modifier = Modifier.weight(1f).testTag("placed_stamp_opacity_slider"),
                    )
                    Text(
                        "${(localOpacity * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End,
                    )
                }
            }

            is PlacedAnnotationStyleTarget.FreeText -> {
                val ft = target.annotation
                var localFontSize by remember(ft.id, ft.fontSize) { mutableFloatStateOf(ft.fontSize) }
                var localBorderWidth by remember(ft.id, ft.borderWidth) { mutableFloatStateOf(ft.borderWidth) }
                var localOpacity by remember(ft.id, ft.opacity) { mutableFloatStateOf(ft.opacity) }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.viewer_freetext_text_color),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 48.dp),
                    )
                    penColorPresets.forEach { (argb, name) ->
                        AccessibleColorSwatch(
                            color = Color(argb or (0xFF shl 24)),
                            selected = (ft.textColor and 0x00FFFFFF) == (argb and 0x00FFFFFF),
                            contentDescription = stringResource(R.string.color_swatch_cd, name),
                            onClick = { onUpdateFreeText(ft.copy(textColor = argb)) },
                            visualSize = 26.dp,
                            unselectedVisualSize = 22.dp,
                            modifier = Modifier.testTag("placed_freetext_color_${name.lowercase()}"),
                        )
                    }
                }
                val fontOptions = listOf(
                    "Helvetica" to stringResource(R.string.viewer_freetext_font_helvetica),
                    "Times" to stringResource(R.string.viewer_freetext_font_times),
                    "Courier" to stringResource(R.string.viewer_freetext_font_courier),
                )
                com.mattar.app.designsystem.components.ConnectedButtonGroup(
                    options = fontOptions.map { it.second },
                    selectedIndex = fontOptions.indexOfFirst { it.first.equals(ft.fontFamily, ignoreCase = true) }.coerceAtLeast(0),
                    onSelect = { idx -> onUpdateFreeText(ft.copy(fontFamily = fontOptions[idx].first)) },
                    itemTestTag = { idx, _ -> "placed_freetext_font_${fontOptions[idx].first.lowercase()}" },
                )
                val alignItems = listOf(
                    Triple(TextAlignment.Left, MaterialSymbols.FormatAlignLeft, stringResource(R.string.editor_align_left)),
                    Triple(TextAlignment.Center, MaterialSymbols.FormatAlignCenter, stringResource(R.string.editor_align_center)),
                    Triple(TextAlignment.Right, MaterialSymbols.FormatAlignRight, stringResource(R.string.editor_align_right)),
                )
                com.mattar.app.designsystem.components.ConnectedButtonGroup(
                    items = alignItems,
                    selectedIndex = alignItems.indexOfFirst { it.first == ft.alignment }.coerceAtLeast(0),
                    onSelect = { idx -> onUpdateFreeText(ft.copy(alignment = alignItems[idx].first)) },
                    itemModifier = { idx, _ -> Modifier.testTag("placed_freetext_align_$idx") },
                    itemLabel = { _, (_, _, desc) -> desc },
                ) { _, (_, icon, _), _ ->
                    Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.viewer_freetext_font_size),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 54.dp),
                    )
                    Slider(
                        value = localFontSize.coerceIn(8f, 36f),
                        onValueChange = { localFontSize = it },
                        onValueChangeFinished = {
                            onUpdateFreeText(ft.copy(fontSize = localFontSize))
                        },
                        valueRange = 8f..36f,
                        modifier = Modifier.weight(1f).testTag("placed_freetext_size_slider"),
                    )
                    Text(
                        stringResource(R.string.common_points_unit, localFontSize.roundToInt()),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End,
                    )
                }
                NullableColorSwatchRow(
                    label = stringResource(R.string.viewer_freetext_fill_color),
                    selectedColor = ft.fillColor,
                    noneContentDescription = stringResource(R.string.annotation_style_fill_none_cd),
                    testTagPrefix = "placed_freetext_fill",
                    onSelectColor = { onUpdateFreeText(ft.copy(fillColor = it)) },
                )
                NullableColorSwatchRow(
                    label = stringResource(R.string.viewer_freetext_border_color),
                    selectedColor = ft.borderColor,
                    noneContentDescription = stringResource(R.string.annotation_style_border_none_cd),
                    testTagPrefix = "placed_freetext_border",
                    onSelectColor = { onUpdateFreeText(ft.copy(borderColor = it)) },
                )
                if (ft.borderColor != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.viewer_freetext_border_width),
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.widthIn(min = 54.dp),
                        )
                        Slider(
                            value = localBorderWidth.coerceIn(0.5f, 6f),
                            onValueChange = { localBorderWidth = it },
                            onValueChangeFinished = {
                                onUpdateFreeText(ft.copy(borderWidth = localBorderWidth))
                            },
                            valueRange = 0.5f..6f,
                            modifier = Modifier.weight(1f).testTag("placed_freetext_border_width_slider"),
                        )
                        Text(
                            stringResource(R.string.common_points_unit, localBorderWidth.roundToInt()),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            modifier = Modifier.widthIn(min = 42.dp),
                            textAlign = TextAlign.End,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.editor_opacity),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(min = 54.dp),
                    )
                    Slider(
                        value = localOpacity.coerceIn(0.15f, 1f),
                        onValueChange = { localOpacity = it },
                        onValueChangeFinished = {
                            onUpdateFreeText(ft.copy(opacity = localOpacity))
                        },
                        valueRange = 0.15f..1f,
                        modifier = Modifier.weight(1f).testTag("placed_freetext_opacity_slider"),
                    )
                    Text(
                        "${(localOpacity * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        modifier = Modifier.widthIn(min = 42.dp),
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
    }
}
