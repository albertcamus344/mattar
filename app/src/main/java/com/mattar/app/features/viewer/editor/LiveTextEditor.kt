package com.mattar.app.features.viewer.editor

import android.content.ClipData
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.magnifier
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.semantics.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.snapUtf16ToClusterBoundary
import com.mattar.app.model.snapUtf16ToCodePointBoundary
import com.mattar.app.pdf.CaretGeometry
import com.mattar.app.pdf.InlineStyleOp
import com.mattar.app.pdf.LiveGlyphLayout
import com.mattar.app.pdf.LivePdfGlyphSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Word boundaries (whitespace-delimited) around [index], as `start to endExclusive`. */
internal fun wordRangeAt(text: String, index: Int): Pair<Int, Int> {
    var start = snapUtf16ToCodePointBoundary(text, index)
    var end = start
    while (start > 0 && !text[start - 1].isWhitespace()) start--
    while (end < text.length && !text[end].isWhitespace()) end++
    start = snapUtf16ToClusterBoundary(text, start, roundUp = false)
    end = snapUtf16ToClusterBoundary(text, end, roundUp = true)
    return start to end.coerceAtLeast(start)
}

/** Keyboard shortcuts the editor forwards to the format state (Ctrl/Cmd + B, I, U). */
enum class FormatShortcut { Bold, Italic, Underline }

private const val CARET_BLINK_MS = 500L
private const val MULTI_TAP_MS = 450L

/** Paint/interaction bounds for the live editor in page points. */
internal data class LiveEditPaintBounds(val widthPt: Float, val heightPt: Float)

/**
 * When the native layout reports a collision, the draft must not paint or receive touches over
 * stationary neighbors. In that state the editor surface is clamped to the block's original box,
 * while the text field keeps the typed value so the user can shorten/undo it safely.
 */
internal fun liveEditPaintBounds(
    block: PdfTextBlock,
    liveRightPt: Float,
    liveBottomPt: Float,
    collisionBlocked: Boolean,
): LiveEditPaintBounds {
    if (collisionBlocked) {
        return LiveEditPaintBounds(
            widthPt = block.width.coerceAtLeast(1f),
            heightPt = block.height.coerceAtLeast(1f),
        )
    }
    return LiveEditPaintBounds(
        widthPt = max(block.width, liveRightPt - block.x + 6f),
        heightPt = max(block.height, liveBottomPt - block.y + 4f),
    )
}

/**
 * In-place text editor drawn from the PDF's own glyph layout.
 *
 * Input goes through a hidden 1 dp [BasicTextField]: it owns the IME session (composition,
 * autocorrect, predictive text) and hardware keys (arrows, Home/End, Ctrl+arrows, Ctrl+A/C/X/V,
 * Ctrl+Z / Ctrl+Shift+Z). Everything the user sees (glyphs, caret, selection, composition
 * underline, handles, magnifier, context toolbar) comes from [LiveGlyphLayout], which is the
 * writer's own dry-run output, so it lines up with what a commit saves.
 *
 * Gestures while editing: tap places the caret (tap the caret again for the toolbar), double tap
 * selects a word, triple tap selects the line, long press selects a word and drag extends it,
 * the handles adjust a selection. Escape or Ctrl+Enter commits, like Done.
 *
 * Besides the editor box this emits the selection handles as siblings, positioned in page
 * coordinates, because they hang below the text box and must receive touches there.
 */
@Composable
fun InPlaceTextEditor(
    block: PdfTextBlock,
    scale: Float,
    selected: Boolean,
    isEditing: Boolean,
    formatState: TextFormattingState,
    modifier: Modifier = Modifier,
    liveText: String = block.text,
    externalEditRevision: Int = 0,
    selectionRange: IntRange? = null,
    /** Accumulated per-range style edits for this session, replayed into the native preview. */
    inlineStyleOps: List<InlineStyleOp> = emptyList(),
    isSuppressedBitmapReady: Boolean = true,
    previewError: String? = null,
    liveGlyphSession: LivePdfGlyphSession? = null,
    caretGeometry: CaretGeometry? = null,
    pageWidthDp: Dp = Dp.Unspecified,
    onTap: () -> Unit = {},
    onTapAt: (touchXPt: Float, touchYPt: Float) -> Unit = { _, _ -> },
    onDoubleTap: () -> Unit = {},
    onDoubleTapAt: (touchXPt: Float, touchYPt: Float) -> Unit = { _, _ -> },
    onTripleTap: () -> Unit = {},
    onTextChange: (String) -> Unit = {},
    onCaretChange: (Int) -> Unit = {},
    /** Selection as anchor ([start]) and caret ([end]); defaults to [onCaretChange]. */
    onSelectionChange: (start: Int, end: Int) -> Unit = { _, end -> onCaretChange(end) },
    onCommit: (String) -> Unit = {},
    onToggleFormat: (FormatShortcut) -> Unit = {},
    /** Each new live layout (null when not editing); the page uses it to verify the overlay. */
    onLayout: (LiveGlyphLayout?) -> Unit = {},
    /** Optional timing observer, called after the matching glyphs are submitted for drawing. */
    onPreviewDrawn: (String) -> Unit = {},
    keyboardRequestNonce: Int = 0,
    formatPanelExpanded: Boolean = false,
    formatPanelRequestNonce: Int = 0,
) {
    val density = LocalDensity.current
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val clipboard = LocalClipboard.current
    val clipboardScope = rememberCoroutineScope()
    val textToolbar = LocalTextToolbar.current
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    // Android's "High contrast text" setting; the edit frame becomes a solid 2 dp outline.
    val highContrast = remember {
        runCatching { Settings.Secure.getInt(context.contentResolver, "high_text_contrast_enabled", 0) == 1 }
            .getOrDefault(false)
    }

    var value by remember(block.id, block.text, isEditing) {
        val len = block.text.length
        val sel = selectionRange?.let { TextRange(it.first.coerceIn(0, len), it.last.coerceIn(0, len)) } ?: TextRange(len)
        mutableStateOf(TextFieldValue(text = block.text, selection = sel))
    }
    var toolbarRequested by remember(block.id, block.text, isEditing) { mutableStateOf(false) }
    var lastEmittedSelection by remember(block.id, block.text, isEditing) { mutableStateOf<IntRange?>(null) }

    /** Single place where the editor changes its value; tells the coordinator text first. */
    fun update(next: TextFieldValue) {
        val textChanged = next.text != value.text
        val safeStart = snapUtf16ToCodePointBoundary(next.text, next.selection.start)
        val safeEnd = snapUtf16ToCodePointBoundary(next.text, next.selection.end)
        val clampedNext = if (safeStart != next.selection.start || safeEnd != next.selection.end) {
            next.copy(selection = TextRange(safeStart, safeEnd))
        } else {
            next
        }
        value = clampedNext
        lastEmittedSelection = if (clampedNext.selection.collapsed) null else clampedNext.selection.min..clampedNext.selection.max
        if (textChanged) {
            onTextChange(clampedNext.text)
            toolbarRequested = false
        }
        onSelectionChange(clampedNext.selection.start, clampedNext.selection.end)
    }

    // Synchronize external text/selection edits (such as in-session Undo/Redo) without
    // clobbering active IME composition during normal typing.
    LaunchedEffect(externalEditRevision) {
        if (externalEditRevision > 0 && isEditing) {
            val len = liveText.length
            val sel = selectionRange?.let {
                TextRange(it.first.coerceIn(0, len), it.last.coerceIn(0, len))
            } ?: TextRange(len)
            value = TextFieldValue(text = liveText, selection = sel)
            lastEmittedSelection = if (sel.collapsed) null else sel.min..sel.max
            toolbarRequested = false
        }
    }

    // A range set from outside (for example a double tap on the page before editing started).
    // Compared as min/max so a backward selection made here isn't flipped by its own echo.
    // Never clobber an active IME composing region or echo back a range we just emitted.
    LaunchedEffect(selectionRange) {
        if (selectionRange != null && isEditing && selectionRange.first != selectionRange.last) {
            if (value.composition != null) return@LaunchedEffect
            val s = selectionRange.first.coerceIn(0, value.text.length)
            val e = selectionRange.last.coerceIn(0, value.text.length)
            val normalized = min(s, e)..max(s, e)
            if (normalized == lastEmittedSelection) return@LaunchedEffect
            if (value.selection.min != normalized.first || value.selection.max != normalized.last) {
                value = value.copy(selection = TextRange(s, e))
            }
        }
    }

    // Live layout: re-runs only when text or formatting changes (DIRTY_LAYOUT / DIRTY_GLYPHS).
    // Caret and selection moves (DIRTY_SELECTION) update in O(1) below without re-shaping.
    var preferredCaretXPt by remember(block.id, isEditing) { mutableStateOf<Float?>(null) }
    var layout by remember(liveGlyphSession, block.id, block.text) { mutableStateOf<LiveGlyphLayout?>(null) }
    val fallbackWarningFlow = remember { kotlinx.coroutines.flow.MutableStateFlow<String?>(null) }
    val collisionFlow = liveGlyphSession?.flowCollisionWarning ?: fallbackWarningFlow
    val collisionWarning by collisionFlow.collectAsStateWithLifecycle()
    val collisionReason = if (isEditing) collisionWarning else null
    val unsupportedFlow = liveGlyphSession?.unsupportedInputWarning ?: fallbackWarningFlow
    val unsupportedWarning by unsupportedFlow.collectAsStateWithLifecycle()
    val unsupportedReason = if (isEditing) unsupportedWarning else null
    val activePreviewError = if (isEditing) previewError else null
    LaunchedEffect(liveGlyphSession, block.id, block.text, value.text, formatState, inlineStyleOps, isEditing) {
        val session = liveGlyphSession
        if (!isEditing || session == null) {
            layout = null
            onLayout(null)
            return@LaunchedEffect
        }
        val text = value.text
        val selection = value.selection
        val fmt = formatState
        val result = withContext(session.dispatcher) {
            session.layoutText(
                liveText = text,
                caretIndex = selection.end,
                selectionRange = if (selection.collapsed) null else selection.min..selection.max,
                fontScale = (fmt.fontSize / block.fontSize.coerceAtLeast(1f)).coerceIn(0.25f, 4f),
                colorOverride = fmt.color,
                alignment = fmt.alignment,
                bold = fmt.isBold,
                italic = fmt.isItalic,
                underline = fmt.isUnderline,
                fontNameOverride = fmt.fontName.takeIf { it.isNotBlank() && it != block.defaultFormatting().fontName },
                strikethrough = fmt.isStrikethrough,
                highlightColor = fmt.highlightColor,
                letterSpacingPt = fmt.letterSpacingPt,
                lineSpacingScale = fmt.lineSpacingScale,
                inlineStyleOps = inlineStyleOps,
            )
        }
        layout = result
        onLayout(result)
    }
    LaunchedEffect(value.selection, isEditing) {
        val current = layout ?: return@LaunchedEffect
        if (!isEditing || current.text != value.text) return@LaunchedEffect
        val sel = value.selection
        val updated = current.withSelection(
            caretIndex = sel.end,
            selectionRange = if (sel.collapsed) null else sel.min..sel.max,
        )
        layout = updated
        onLayout(updated)
    }
    val currentLayout by rememberUpdatedState(layout)
    val currentValue by rememberUpdatedState(value)

    fun hitTest(xPt: Float, yPt: Float): Int =
        (currentLayout?.hitTestCharIndex(xPt, yPt) ?: block.hitTestCharacterIndex(xPt, yPt))
            .coerceIn(0, currentValue.text.length)

    fun caretAt(index: Int): CaretGeometry? = currentLayout?.caretAt(index) ?: caretGeometry

    // Caret blinks 500 ms on, 500 ms off, and is solid again right after any change.
    var caretOn by remember { mutableStateOf(true) }
    LaunchedEffect(isEditing, value.text, value.selection) {
        caretOn = true
        if (!isEditing) return@LaunchedEffect
        while (true) {
            delay(CARET_BLINK_MS)
            caretOn = !caretOn
        }
    }

    // Magnifier while dragging a selection or a handle, in editor-local pixels.
    var magnifierAt by remember { mutableStateOf<Offset?>(null) }
    var editorCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val imeBottomPx = WindowInsets.ime.getBottom(density)

    LaunchedEffect(block.id, isEditing, keyboardRequestNonce) {
        if (isEditing) {
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    // ---- Context toolbar (cut, copy, paste, select all) ------------------------------------------
    fun selectedText(): String = currentValue.text.substring(currentValue.selection.min, currentValue.selection.max)

    fun replaceSelection(insert: String) {
        val v = currentValue
        val text = v.text.replaceRange(v.selection.min, v.selection.max, insert)
        update(TextFieldValue(text, TextRange(v.selection.min + insert.length)))
    }
    LaunchedEffect(toolbarRequested, value.selection, layout, isEditing) {
        if (!toolbarRequested || !isEditing) {
            if (textToolbar.status == TextToolbarStatus.Shown) textToolbar.hide()
            return@LaunchedEffect
        }
        val coords = editorCoords ?: return@LaunchedEffect
        if (!coords.isAttached) return@LaunchedEffect
        val v = value
        val rectsPt = if (v.selection.collapsed) {
            listOfNotNull(caretAt(v.selection.start)?.let { android.graphics.RectF(it.xPt, it.yPt, it.xPt + 1f, it.yPt + it.heightPt) })
        } else {
            layout?.rangeRects(v.selection.min, v.selection.max).orEmpty()
        }
        if (rectsPt.isEmpty()) return@LaunchedEffect
        val l = rectsPt.minOf { it.left }
        val t = rectsPt.minOf { it.top }
        val r = rectsPt.maxOf { it.right }
        val b = rectsPt.maxOf { it.bottom }
        val topLeft = coords.localToRoot(Offset((l - block.x) * scale, (t - block.y) * scale))
        val bottomRight = coords.localToRoot(Offset((r - block.x) * scale, (b - block.y) * scale))
        val hasSelection = !v.selection.collapsed
        val allSelected = v.selection.min == 0 && v.selection.max == v.text.length
        textToolbar.showMenu(
            rect = Rect(topLeft, bottomRight),
            onCopyRequested = if (hasSelection) {
                {
                    val text = selectedText()
                    clipboardScope.launch {
                        copyPlainTextToClipboard(clipboard, "PDF text", text)
                        toolbarRequested = false
                    }
                }
            } else {
                null
            },
            onPasteRequested = if (hasClipboardText(clipboard)) {
                {
                    clipboardScope.launch {
                        val pasted = readPlainTextFromClipboard(clipboard, context)
                        replaceSelection(pasted)
                        toolbarRequested = false
                    }
                }
            } else {
                null
            },
            onCutRequested = if (hasSelection) {
                {
                    val text = selectedText()
                    clipboardScope.launch {
                        copyPlainTextToClipboard(clipboard, "PDF text", text)
                        replaceSelection("")
                        toolbarRequested = false
                    }
                }
            } else {
                null
            },
            onSelectAllRequested = if (!allSelected) {
                { update(currentValue.copy(selection = TextRange(0, currentValue.text.length))) }
            } else {
                null
            },
        )
    }
    DisposableEffect(block.id) {
        onDispose { if (textToolbar.status == TextToolbarStatus.Shown) textToolbar.hide() }
    }

    // ---- Box geometry ----------------------------------------------------------------------------
    val xDp = with(density) { (block.x * scale).toDp() }
    val yDp = with(density) { (block.y * scale).toDp() }
    val (liveRightPt, liveBottomPt) = remember(layout, block.x, block.y, block.width, block.height) {
        val defaultRight = block.x + block.width
        val defaultBottom = block.y + block.height
        var maxRight = defaultRight
        var maxBottom = defaultBottom
        val curLayout = layout
        if (curLayout != null) {
            for (g in curLayout.glyphs) {
                val r = g.visualBoundsPt.right
                val b = g.visualBoundsPt.bottom
                if (r > maxRight) maxRight = r
                if (b > maxBottom) maxBottom = b
            }
            for (c in curLayout.caretStops) {
                val r = c.xPt + 2f
                val b = c.yPt + c.heightPt
                if (r > maxRight) maxRight = r
                if (b > maxBottom) maxBottom = b
            }
        }
        maxRight to maxBottom
    }
    val blocked = collisionReason != null
    val bounds = liveEditPaintBounds(block, liveRightPt, liveBottomPt, blocked)
    val reducedMotion = LocalReducedMotion.current
    val widthDp = with(density) { (bounds.widthPt * scale).toDp() }
    val heightDp = with(density) { (bounds.heightPt * scale).toDp() }
    LaunchedEffect(
        block.id,
        isEditing,
        imeBottomPx,
        value.selection.end,
        keyboardRequestNonce,
        formatPanelExpanded,
        formatPanelRequestNonce,
        reducedMotion,
    ) {
        if (!isEditing) return@LaunchedEffect
        // Let ContentFormatBar's imePadding or FormatExpandedPanel shrink the scrollable PDF viewport before scrolling.
        delay(60)
        val extraMarginPx = with(density) { 44.dp.toPx() }
        val caret = caretAt(value.selection.end)
        val boxW = with(density) { widthDp.toPx() }.coerceAtLeast(24f)
        val localRect = if (caret != null) {
            val top = ((caret.yPt - block.y) * scale).coerceAtLeast(0f)
            val h = (caret.heightPt * scale).coerceAtLeast(24f)
            Rect(
                left = 0f,
                top = (top - extraMarginPx).coerceAtLeast(0f),
                right = boxW,
                bottom = top + h + extraMarginPx,
            )
        } else {
            val boxH = with(density) { heightDp.toPx() }.coerceAtLeast(32f)
            Rect(left = 0f, top = 0f, right = boxW, bottom = boxH + extraMarginPx)
        }
        runCatching { bringIntoViewRequester.bringIntoView(localRect) }
        if (formatPanelExpanded) {
            if (!reducedMotion) {
                // Re-issue after AnimatedVisibility finishes expanding FormatExpandedPanel.
                delay(220)
            }
            runCatching { bringIntoViewRequester.bringIntoView(localRect) }
        }
    }
    val surface = if (blocked) {
        Modifier.size(widthDp, heightDp).clipToBounds()
    } else {
        val minWidth = widthDp.coerceAtLeast(24.dp)
        val maxWidth = if (pageWidthDp != Dp.Unspecified) (pageWidthDp - xDp - 12.dp).coerceAtLeast(minWidth) else minWidth + 48.dp
        Modifier.widthIn(min = minWidth, max = maxWidth).defaultMinSize(minHeight = heightDp.coerceAtLeast(16.dp))
    }

    var lastDoubleTap by remember { mutableStateOf(0L to Offset.Zero) }
    var suppressNextTap by remember { mutableStateOf(false) }
    val primaryColor = MaterialTheme.colorScheme.primary
    val errorColor = MaterialTheme.colorScheme.error
    val extendedColors = com.mattar.app.designsystem.theme.LocalMattarExtendedColors.current
    val selectionOutlineColor = extendedColors.selectionOutline
    val compositionUnderlineColor = extendedColors.onDocumentPaperVariant

    Box(
        modifier = modifier
            .offset(xDp, yDp)
            .then(surface)
            .bringIntoViewRequester(bringIntoViewRequester)
            .semantics(mergeDescendants = true) {
                if (isEditing) {
                    (collisionReason ?: unsupportedReason ?: activePreviewError)?.let { error(it) }
                    editableText = AnnotatedString(value.text)
                    requestFocus {
                        focusRequester.requestFocus()
                        true
                    }
                    onClick("Edit text") {
                        focusRequester.requestFocus()
                        true
                    }
                    textSelectionRange = value.selection
                    setText {
                        update(TextFieldValue(it.text, TextRange(it.length)))
                        true
                    }
                    setSelection { start, end, _ ->
                        if (start in 0..value.text.length && end in 0..value.text.length) {
                            update(value.copy(selection = TextRange(start, end), composition = null))
                            true
                        } else {
                            false
                        }
                    }
                    insertTextAtCursor { inserted ->
                        val start = value.selection.min
                        val newText = value.text.replaceRange(start, value.selection.max, inserted.text)
                        update(TextFieldValue(newText, TextRange(start + inserted.length)))
                        true
                    }
                    onImeAction(ImeAction.Done) {
                        onCommit(value.text)
                        true
                    }
                }
            }
            .onGloballyPositioned { editorCoords = it }
            .magnifier(
                sourceCenter = { magnifierAt ?: Offset.Unspecified },
                magnifierCenter = { magnifierAt?.let { it.copy(y = it.y - 56.dp.toPx()) } ?: Offset.Unspecified },
            )
            .drawWithContent {
                drawContent()
                val l = layout
                if (isEditing && l != null) {
                    // Selection: smooth translucent line-merged highlight band.
                    val corner = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                    for (r in l.selectionRects) {
                        val topLeft = Offset((r.left - block.x) * scale, (r.top - block.y) * scale)
                        val size = Size((r.width() * scale).coerceAtLeast(2f), (r.height() * scale).coerceAtLeast(8f))
                        drawRoundRect(primaryColor.copy(alpha = 0.28f), topLeft, size, corner)
                        if (highContrast) {
                            drawRoundRect(selectionOutlineColor, topLeft, size, corner, style = Stroke(1.5.dp.toPx()))
                        }
                    }
                    if (isSuppressedBitmapReady) {
                        onPreviewDrawn(l.text)
                    }
                    // IME composition (the word being typed or corrected): underlined, like a text field.
                    value.composition?.let { comp ->
                        for (r in l.rangeRects(comp.min, comp.max)) {
                            val y = (r.bottom - block.y) * scale - 1.dp.toPx()
                            drawLine(
                                color = compositionUnderlineColor,
                                start = Offset((r.left - block.x) * scale, y),
                                end = Offset((r.right - block.x) * scale, y),
                                strokeWidth = 1.5.dp.toPx(),
                            )
                        }
                    }
                }
                if (isEditing || selected) {
                    val hasIssue = isEditing && (collisionReason != null || unsupportedReason != null || activePreviewError != null)
                    val frameColor = when {
                        hasIssue -> errorColor
                        isEditing -> primaryColor.copy(alpha = 0.75f)
                        else -> primaryColor.copy(alpha = 0.9f)
                    }
                    if (highContrast) {
                        drawRect(if (hasIssue) errorColor else selectionOutlineColor, Offset.Zero, size, style = Stroke(2.dp.toPx()))
                    } else {
                        drawRect(
                            frameColor, Offset.Zero, size,
                            style = Stroke(
                                if (hasIssue) 1.75.dp.toPx() else 1.dp.toPx(),
                                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
                            ),
                        )
                    }
                }
            }
            .pointerInput(block.id, isEditing, scale) {
                detectTapGestures(
                    onTap = { offset ->
                        if (suppressNextTap) {
                            suppressNextTap = false
                            return@detectTapGestures
                        }
                        val xPt = block.x + offset.x / scale
                        val yPt = block.y + offset.y / scale
                        if (!isEditing) {
                            onTapAt(xPt, yPt)
                            onTap()
                            return@detectTapGestures
                        }
                        val (doubleAt, doublePos) = lastDoubleTap
                        if (SystemClock.uptimeMillis() - doubleAt < MULTI_TAP_MS && (offset - doublePos).getDistance() < 24.dp.toPx()) {
                            // Third tap: the whole line (the editor holds one line of the paragraph).
                            lastDoubleTap = 0L to Offset.Zero
                            update(currentValue.copy(selection = TextRange(0, currentValue.text.length)))
                            toolbarRequested = true
                            onTripleTap()
                        } else {
                            val idx = hitTest(xPt, yPt)
                            val v = currentValue
                            if (v.selection.collapsed && v.selection.start == idx) {
                                toolbarRequested = !toolbarRequested
                            } else {
                                toolbarRequested = false
                                update(v.copy(selection = TextRange(idx)))
                            }
                        }
                        focusRequester.requestFocus()
                        keyboardController?.show()
                    },
                    onDoubleTap = { offset ->
                        val xPt = block.x + offset.x / scale
                        val yPt = block.y + offset.y / scale
                        if (!isEditing) {
                            onDoubleTapAt(xPt, yPt)
                            onDoubleTap()
                            return@detectTapGestures
                        }
                        val (s, e) = wordRangeAt(currentValue.text, hitTest(xPt, yPt))
                        update(currentValue.copy(selection = TextRange(s, e)))
                        lastDoubleTap = SystemClock.uptimeMillis() to offset
                        toolbarRequested = true
                        focusRequester.requestFocus()
                    },
                )
            }
            .pointerInput(block.id, isEditing, scale) {
                if (!isEditing) return@pointerInput
                var anchor = 0 to 0
                var pos = Offset.Zero
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset ->
                        // The finger is still down; the tap detector will see the release.
                        suppressNextTap = true
                        pos = offset
                        anchor = wordRangeAt(currentValue.text, hitTest(block.x + offset.x / scale, block.y + offset.y / scale))
                        update(currentValue.copy(selection = TextRange(anchor.first, anchor.second)))
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        toolbarRequested = false
                        magnifierAt = offset
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        pos += amount
                        magnifierAt = pos
                        val idx = hitTest(block.x + pos.x / scale, block.y + pos.y / scale)
                        val sel = if (idx < anchor.first) TextRange(anchor.second, idx) else TextRange(anchor.first, max(idx, anchor.second))
                        if (sel != currentValue.selection) update(currentValue.copy(selection = sel))
                    },
                    onDragEnd = {
                        magnifierAt = null
                        toolbarRequested = true
                    },
                    onDragCancel = { magnifierAt = null },
                )
            },
    ) {
        // Caret in its own node: the 500 ms blink redraws only this layer, not the glyphs.
        if (isEditing) {
            val caretHaloColor = LocalMattarExtendedColors.current.documentPaper
            Box(
                Modifier
                    .matchParentSize()
                    .drawBehind {
                        if (!caretOn || !value.selection.collapsed) return@drawBehind
                        val c = layout?.caretAt(value.selection.start) ?: caretGeometry ?: return@drawBehind
                        val x = ((c.xPt - block.x) * scale).coerceAtLeast(0f)
                        val y = ((c.yPt - block.y) * scale).coerceAtLeast(0f)
                        drawLine(
                            color = caretHaloColor,
                            start = Offset(x, y),
                            end = Offset(x, y + (c.heightPt * scale).coerceAtLeast(10f)),
                            strokeWidth = 3.5.dp.toPx(),
                        )
                        drawLine(
                            color = selectionOutlineColor,
                            start = Offset(x, y),
                            end = Offset(x, y + (c.heightPt * scale).coerceAtLeast(10f)),
                            strokeWidth = 1.5.dp.toPx(),
                        )
                    },
            )
            // IME and hardware-keyboard sink. Its own layout (system font) is never shown; taps
            // are handled above against the PDF layout.
            Box(Modifier.size(1.dp)) {
                BasicTextField(
                    value = value,
                    onValueChange = { next ->
                        if (isEditing && next != value) {
                            update(next)
                        }
                    },
                    modifier = Modifier
                        .size(1.dp)
                        .focusRequester(focusRequester)
                        .clearAndSetSemantics { }
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            val ctrl = e.isCtrlPressed || e.isMetaPressed
                            val shift = e.isShiftPressed
                            when {
                                ctrl && e.key == Key.B -> {
                                    onToggleFormat(FormatShortcut.Bold)
                                    true
                                }
                                ctrl && e.key == Key.I -> {
                                    onToggleFormat(FormatShortcut.Italic)
                                    true
                                }
                                ctrl && e.key == Key.U -> {
                                    onToggleFormat(FormatShortcut.Underline)
                                    true
                                }
                                ctrl && e.key == Key.Enter -> {
                                    onCommit(value.text)
                                    true
                                }
                                e.key == Key.Escape -> {
                                    onCommit(value.text)
                                    true
                                }
                                e.key == Key.DirectionUp || e.key == Key.DirectionDown -> {
                                    val curLayout = layout ?: return@onPreviewKeyEvent false
                                    val delta = if (e.key == Key.DirectionUp) -1 else 1
                                    val (targetIdx, nextPrefX) = verticalCaretTarget(
                                        layout = curLayout,
                                        caretIndex = value.selection.end,
                                        deltaLine = delta,
                                        preferredXPt = preferredCaretXPt,
                                    )
                                    preferredCaretXPt = nextPrefX
                                    val nextSel = if (shift) {
                                        TextRange(value.selection.start, targetIdx)
                                    } else {
                                        TextRange(targetIdx)
                                    }
                                    update(value.copy(selection = nextSel, composition = null))
                                    true
                                }
                                e.key == Key.MoveHome || e.key == Key.MoveEnd -> {
                                    val curLayout = layout ?: return@onPreviewKeyEvent false
                                    val targetIdx = horizontalLineEdgeTarget(
                                        layout = curLayout,
                                        caretIndex = value.selection.end,
                                        toEnd = e.key == Key.MoveEnd,
                                        documentEdge = ctrl,
                                    )
                                    preferredCaretXPt = null
                                    val nextSel = if (shift) {
                                        TextRange(value.selection.start, targetIdx)
                                    } else {
                                        TextRange(targetIdx)
                                    }
                                    update(value.copy(selection = nextSel, composition = null))
                                    true
                                }
                                else -> {
                                    preferredCaretXPt = null
                                    false
                                }
                            }
                        },
                    singleLine = false,
                    textStyle = TextStyle(color = Color.Transparent),
                    cursorBrush = SolidColor(Color.Transparent),
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Default,
                    ),
                    keyboardActions = KeyboardActions(onDone = { onCommit(value.text) }),
                )
            }
        }
    }

    // ---- Selection handles (siblings in page coordinates) ----------------------------------------
    if (isEditing && !blocked && !value.selection.collapsed) {
        val start = caretAt(value.selection.min)
        val end = caretAt(value.selection.max)
        if (start != null && end != null) {
            SelectionHandle(
                caret = start,
                isStart = true,
                scale = scale,
                description = "Selection start",
                onDrag = { xPt, yPt, dragging ->
                    magnifierAt = if (dragging) Offset((xPt - block.x) * scale, (yPt - block.y) * scale) else null
                    val v = currentValue
                    val idx = hitTest(xPt, yPt).coerceAtMost(max(0, v.selection.max - 1))
                    if (idx != v.selection.min) update(v.copy(selection = TextRange(idx, v.selection.max)))
                    if (!dragging) toolbarRequested = true
                },
            )
            SelectionHandle(
                caret = end,
                isStart = false,
                scale = scale,
                description = "Selection end",
                onDrag = { xPt, yPt, dragging ->
                    magnifierAt = if (dragging) Offset((xPt - block.x) * scale, (yPt - block.y) * scale) else null
                    val v = currentValue
                    val idx = hitTest(xPt, yPt).coerceAtLeast(min(v.text.length, v.selection.min + 1))
                    if (idx != v.selection.max) update(v.copy(selection = TextRange(v.selection.min, idx)))
                    if (!dragging) toolbarRequested = true
                },
            )
        }
    }
}

/**
 * Computes the target character index and sticky horizontal X coordinate (in page points) when
 * navigating vertically (`deltaLine` = `-1` for Up, `+1` for Down) across soft-wrapped lines and
 * hard `\n` breaks inside [layout].
 */
fun verticalCaretTarget(
    layout: LiveGlyphLayout,
    caretIndex: Int,
    deltaLine: Int,
    preferredXPt: Float? = null,
): Pair<Int, Float?> {
    val stops = layout.caretStops
    if (stops.isEmpty()) return caretIndex.coerceIn(0, layout.text.length) to preferredXPt
    val clampedIdx = caretIndex.coerceIn(0, layout.text.length)
    val curStop = layout.caretAt(clampedIdx)
    val targetX = preferredXPt ?: curStop.xPt
    val maxLine = stops.maxOf { it.lineIndex }
    val desiredLine = curStop.lineIndex + deltaLine
    if (desiredLine < 0) return 0 to targetX
    if (desiredLine > maxLine) return layout.text.length to targetX
    val lineStops = stops.filter { it.lineIndex == desiredLine }
    if (lineStops.isEmpty()) {
        return clampedIdx to targetX
    }
    val best = lineStops.minByOrNull { abs(it.xPt - targetX) } ?: curStop
    return best.charIndex.coerceIn(0, layout.text.length) to targetX
}

/**
 * Computes the target character index when jumping to the start ([toEnd] = false) or end
 * ([toEnd] = true) of the current visual line in [layout], or document edges when [documentEdge].
 */
fun horizontalLineEdgeTarget(
    layout: LiveGlyphLayout,
    caretIndex: Int,
    toEnd: Boolean,
    documentEdge: Boolean = false,
): Int {
    if (documentEdge || layout.caretStops.isEmpty()) {
        return if (toEnd) layout.text.length else 0
    }
    val clampedIdx = caretIndex.coerceIn(0, layout.text.length)
    val curStop = layout.caretAt(clampedIdx)
    val lineStops = layout.caretStops.filter { it.lineIndex == curStop.lineIndex }
    if (lineStops.isEmpty()) {
        return if (toEnd) layout.text.length else 0
    }
    return if (toEnd) {
        lineStops.maxOf { it.charIndex }.coerceIn(0, layout.text.length)
    } else {
        lineStops.minOf { it.charIndex }.coerceIn(0, layout.text.length)
    }
}

@Composable
private fun SelectionHandle(
    caret: CaretGeometry,
    isStart: Boolean,
    scale: Float,
    description: String,
    onDrag: (xPt: Float, yPt: Float, dragging: Boolean) -> Unit,
) {
    val density = LocalDensity.current
    val touch = 48.dp
    val visual = 20.dp
    val touchPx = with(density) { touch.toPx() }
    val xPx = caret.xPt * scale
    val bottomPx = (caret.yPt + caret.heightPt) * scale
    val currentCaret by rememberUpdatedState(caret)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val handleColor = com.mattar.app.designsystem.theme.LocalMattarExtendedColors.current.selectionOutline
    Box(
        Modifier
            .zIndex(26f)
            .offset(with(density) { (xPx - touchPx / 2f).toDp() }, with(density) { bottomPx.toDp() })
            .size(touch)
            .semantics { contentDescription = description }
            .pointerInput(isStart, scale) {
                var xPt = 0f
                var yPt = 0f
                detectDragGestures(
                    onDragStart = {
                        xPt = currentCaret.xPt
                        yPt = currentCaret.yPt + currentCaret.heightPt / 2f
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        xPt += amount.x / scale
                        yPt += amount.y / scale
                        currentOnDrag(xPt, yPt, true)
                    },
                    onDragEnd = { currentOnDrag(xPt, yPt, false) },
                    onDragCancel = { currentOnDrag(xPt, yPt, false) },
                )
            }
            .drawWithCache {
                val r = visual.toPx() / 2f
                val cx = size.width / 2f
                // Circle with one square corner pointing at the selection edge (Android style).
                val path = Path().apply {
                    addOval(Rect(Offset(cx - r, 0f), Size(r * 2, r * 2)))
                    if (isStart) addRect(Rect(Offset(cx, 0f), Size(r, r))) else addRect(Rect(Offset(cx - r, 0f), Size(r, r)))
                }
                onDrawBehind {
                    drawPath(path, handleColor)
                }
            },
    )
}

internal fun hasClipboardText(clipboard: Clipboard): Boolean =
    clipboard.nativeClipboard.primaryClipDescription?.hasMimeType("text/*") == true

internal suspend fun copyPlainTextToClipboard(clipboard: Clipboard, label: String, text: String) {
    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, text)))
}

internal suspend fun readPlainTextFromClipboard(clipboard: Clipboard, context: Context): String {
    val clipData = clipboard.getClipEntry()?.clipData ?: return ""
    if (clipData.itemCount <= 0) return ""
    return clipData.getItemAt(0).coerceToText(context)?.toString().orEmpty()
}
