package com.mattar.app.features.viewer.viewport

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.mattar.app.features.viewer.ViewerErrorCode
import com.mattar.app.features.viewer.ViewerErrorMapper
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.resolvedBold
import com.mattar.app.model.resolvedItalic
import com.mattar.app.model.snapUtf16ToCodePointBoundary
import com.mattar.app.model.unsupportedScriptIn
import com.mattar.app.pdf.InlineStyleOp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Selection state for on-canvas direct manipulation and in-place editing.
 *
 */
data class ContentSelectionState(
    val selectedText: PdfTextBlock? = null,
    val selectedImage: PdfImageBlock? = null,
    val isEditingInPlace: Boolean = false,
    val caretIndex: Int = 0,
    val selectionRange: IntRange? = null,
    /** Text currently visible in the on-canvas editor (updated on every keystroke). */
    val liveText: String = "",
    /** Formatting currently shown in the contextual format bar and applied on commit. */
    val formatting: TextFormattingState? = null,
    /** Formatting from the immediately preceding [updateFormatting] call, used to diff explicit on→off toggles. */
    val previousFormatting: TextFormattingState? = null,
    /** Per-range inline style operations recorded across selection and text changes. */
    val inlineStyleOps: List<InlineStyleOp> = emptyList(),
    /** Incremented when live text/selection is restored externally (in-session undo/redo). */
    val externalEditRevision: Int = 0,
) {
    fun hasUnsavedChanges(): Boolean {
        val block = selectedText ?: return false
        if (!isEditingInPlace) return false
        val textChanged = liveText != block.text
        // `formatting` is a contextual display readout for the active selection/caret;
        // only explicit alignment changes, text changes, and recorded inlineStyleOps mark dirty.
        val alignmentChanged = formatting != null && formatting.alignment != block.alignment
        return textChanged || alignmentChanged || inlineStyleOps.isNotEmpty()
    }
}

/**
 * Low-frequency projection of [ContentSelectionState] for chrome and sibling-page gating.
 *
 * Intentionally excludes [ContentSelectionState.liveText], [ContentSelectionState.caretIndex],
 * and [ContentSelectionState.selectionRange] so per-keystroke typing never recomposes
 * `ViewerScreen` or non-editing `PdfPageItem` composables.
 */
data class ContentSelectionSummary(
    val selectedText: PdfTextBlock? = null,
    val selectedImage: PdfImageBlock? = null,
    val isEditingInPlace: Boolean = false,
    val hasUnsavedChanges: Boolean = false,
    val formatting: TextFormattingState? = null,
    val canUndoInSession: Boolean = false,
    val canRedoInSession: Boolean = false,
)

/**
 * Default formatting snapshot for a block (or for [selectionRange] when non-empty).
 *
 * When per-run style spans are present on [PdfTextBlock.runs], slices the runs intersecting
 * [selectionRange] (or all non-empty runs when [selectionRange] is null/collapsed) and computes
 * synchronous per-attribute active (`all`) and mixed (`any && !all`) states.
 */
internal fun PdfTextBlock.defaultFormatting(selectionRange: IntRange? = null): TextFormattingState {
    val nonEmptyRuns = runs.filter { it.endChar > it.startChar }
    if (nonEmptyRuns.isNotEmpty()) {
        val hasRange = selectionRange != null && selectionRange.first < selectionRange.last
        val intersecting = if (hasRange) {
            nonEmptyRuns.filter { it.startChar < selectionRange.last && it.endChar > selectionRange.first }
                .ifEmpty { nonEmptyRuns }
        } else {
            nonEmptyRuns
        }
        val visibleIntersecting = intersecting.filter { run ->
            val sliceStart = if (hasRange) maxOf(run.startChar, selectionRange.first) else run.startChar
            val sliceEnd = if (hasRange) minOf(run.endChar, selectionRange.last) else run.endChar
            val safeStart = sliceStart.coerceIn(0, text.length)
            val safeEnd = sliceEnd.coerceIn(safeStart, text.length)
            if (safeEnd <= safeStart) {
                true
            } else {
                text.substring(safeStart, safeEnd).any { !it.isWhitespace() }
            }
        }.ifEmpty { intersecting }
        val firstStyle = visibleIntersecting.first().style
        val isBoldAll = visibleIntersecting.all { it.style.isBold }
        val isItalicAll = visibleIntersecting.all { it.style.isItalic }
        val isUnderlineAll = visibleIntersecting.all { it.style.isUnderline }
        val isStrikethroughAll = visibleIntersecting.all { it.style.isStrikethrough }
        val isBoldMixed = !isBoldAll && visibleIntersecting.any { it.style.isBold }
        val isItalicMixed = !isItalicAll && visibleIntersecting.any { it.style.isItalic }
        val isUnderlineMixed = !isUnderlineAll && visibleIntersecting.any { it.style.isUnderline }
        val isStrikethroughMixed = !isStrikethroughAll && visibleIntersecting.any { it.style.isStrikethrough }
        val hasMixedOther = visibleIntersecting.size > 1 && (
            visibleIntersecting.any { it.style.colorArgb != firstStyle.colorArgb } ||
                visibleIntersecting.any { kotlin.math.abs(it.style.fontSize - firstStyle.fontSize) > 0.05f } ||
                visibleIntersecting.any { it.style.fontResourceName != firstStyle.fontResourceName }
        )
        val firstFontName = firstStyle.fontResourceName.let { raw ->
            if (raw.contains("+")) {
                raw.substringAfter("+").substringBefore("-")
            } else {
                raw.substringBefore("-")
            }
        }.ifBlank { baseFontFamily.ifBlank { fontName } }
        val runFontSize = firstStyle.fontSize.takeIf { it > 0.5f } ?: fontSize
        return TextFormattingState(
            fontSize = runFontSize,
            fontName = firstFontName,
            color = firstStyle.colorArgb,
            isBold = isBoldAll,
            isItalic = isItalicAll,
            isUnderline = isUnderlineAll,
            isStrikethrough = isStrikethroughAll,
            highlightColor = firstStyle.highlightColorArgb.takeIf { it != 0xFFFFFFFF.toInt() },
            alignment = alignment,
            backgroundColor = backgroundColorArgb,
            letterSpacingPt = firstStyle.charSpacingPt,
            lineSpacingScale = if (fontSize > 0.1f && leadingPt > 0.1f) (leadingPt / fontSize).coerceIn(0.8f, 2.5f) else 1.25f,
            hasMixedStyles = isBoldMixed || isItalicMixed || isUnderlineMixed || isStrikethroughMixed || hasMixedOther,
            isBoldMixed = isBoldMixed,
            isItalicMixed = isItalicMixed,
            isUnderlineMixed = isUnderlineMixed,
            isStrikethroughMixed = isStrikethroughMixed,
        )
    }
    return TextFormattingState(
        fontSize = fontSize,
        fontName = baseFontFamily.ifBlank { fontName },
        color = colorArgb,
        isBold = resolvedBold,
        isItalic = resolvedItalic,
        isUnderline = style?.isUnderline ?: isUnderline,
        isStrikethrough = style?.isStrikethrough ?: isStrikethrough,
        highlightColor = highlightColorArgb.takeIf { it != 0xFFFFFFFF.toInt() },
        alignment = alignment,
        backgroundColor = backgroundColorArgb,
        letterSpacingPt = style?.charSpacingPt ?: 0f,
        lineSpacingScale = if (fontSize > 0.1f && leadingPt > 0.1f) (leadingPt / fontSize).coerceIn(0.8f, 2.5f) else 1.25f,
    )
}

/**
 * Formatting to show for a specific selection range.
 *
 * Starts from the block's selection-aware style ([defaultFormatting]) and replays the inline style
 * operations the user already recorded for ranges overlapping [range] (later ops win). This keeps
 * the format bar in sync with the selected text: after styling one word, selecting another shows
 * that word's real state instead of the stale toggle from the previous selection. Because the
 * resulting state mirrors what the live preview already has for the range, applying it back is a
 * no-op until the user changes a control.
 */
internal fun PdfTextBlock.formattingForRange(
    range: IntRange?,
    inlineStyleOps: List<InlineStyleOp> = emptyList(),
): TextFormattingState {
    val base = defaultFormatting(range)
    if (range == null || range.first >= range.last || inlineStyleOps.isEmpty()) return base
    val relevant = inlineStyleOps.filter { it.startChar < range.last && it.endChar > range.first }
    if (relevant.isEmpty()) return base

    var bold = base.isBold
    var italic = base.isItalic
    var underline = base.isUnderline
    var strikethrough = base.isStrikethrough
    var boldMixed = base.isBoldMixed
    var italicMixed = base.isItalicMixed
    var underlineMixed = base.isUnderlineMixed
    var strikethroughMixed = base.isStrikethroughMixed
    var color = base.color
    var highlight = base.highlightColor
    var fontSize = base.fontSize
    var fontName = base.fontName
    var letterSpacing = base.letterSpacingPt
    var lineSpacing = base.lineSpacingScale
    for (op in relevant) {
        op.bold?.let {
            bold = it
            boldMixed = false
        }
        op.italic?.let {
            italic = it
            italicMixed = false
        }
        op.underline?.let {
            underline = it
            underlineMixed = false
        }
        op.strikethrough?.let {
            strikethrough = it
            strikethroughMixed = false
        }
        op.colorArgb?.let { color = it }
        if (op.clearHighlight) highlight = null
        op.highlightColor?.let { highlight = it }
        op.fontSizePt?.let { fontSize = it }
        op.fontName?.let { fontName = it }
        op.letterSpacingPt?.let { letterSpacing = it }
        op.lineSpacingScale?.let { lineSpacing = it }
    }
    return base.copy(
        isBold = bold,
        isItalic = italic,
        isUnderline = underline,
        isStrikethrough = strikethrough,
        color = color,
        highlightColor = highlight,
        fontSize = fontSize,
        fontName = fontName,
        letterSpacingPt = letterSpacing,
        lineSpacingScale = lineSpacing,
        hasMixedStyles = boldMixed || italicMixed || underlineMixed || strikethroughMixed,
        isBoldMixed = boldMixed,
        isItalicMixed = italicMixed,
        isUnderlineMixed = underlineMixed,
        isStrikethroughMixed = strikethroughMixed,
    )
}

/**
 * Rebases recorded [InlineStyleOp] UTF-16 character ranges across a live text edit from [oldText]
 * to [newText], mirroring Rust `update_runs_for_text_edit`'s common-prefix / common-suffix diff.
 *
 * Whole-block sentinel ops (`0..Int.MAX_VALUE`) are preserved unchanged. Range ops before the edit
 * stay fixed, ops after the edit shift by the UTF-16 length delta, ops enclosing the edit expand or
 * contract by the delta, partially deleted ops clip to valid UTF-16 code-point boundaries, and ops
 * whose range becomes empty are dropped.
 */
internal fun rebaseInlineStyleOps(
    oldText: String,
    newText: String,
    ops: List<InlineStyleOp>,
): List<InlineStyleOp> {
    if (ops.isEmpty() || oldText == newText) return ops

    var prefix = 0
    val minLen = minOf(oldText.length, newText.length)
    while (prefix < minLen && oldText[prefix] == newText[prefix]) {
        prefix++
    }
    if (prefix > 0 && (
            (prefix < oldText.length && oldText[prefix].isLowSurrogate() && oldText[prefix - 1].isHighSurrogate()) ||
                (prefix < newText.length && newText[prefix].isLowSurrogate() && newText[prefix - 1].isHighSurrogate())
        )
    ) {
        prefix--
    }

    var suffix = 0
    val maxSuffix = minOf(oldText.length - prefix, newText.length - prefix)
    while (suffix < maxSuffix &&
        oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]
    ) {
        suffix++
    }
    if (suffix > 0) {
        val candOldEnd = oldText.length - suffix
        val candNewEnd = newText.length - suffix
        if ((
                candOldEnd > prefix && candOldEnd < oldText.length &&
                    oldText[candOldEnd].isLowSurrogate() && oldText[candOldEnd - 1].isHighSurrogate()
            ) ||
            (
                candNewEnd > prefix && candNewEnd < newText.length &&
                    newText[candNewEnd].isLowSurrogate() && newText[candNewEnd - 1].isHighSurrogate()
            )
        ) {
            suffix--
        }
    }

    val oldEnd = oldText.length - suffix
    val newEnd = newText.length - suffix
    val delta = newEnd - oldEnd

    return ops.mapNotNull { op ->
        if (op.startChar == 0 && op.endChar == Int.MAX_VALUE) {
            return@mapNotNull op
        }
        val s = op.startChar
        val e = op.endChar
        if (s >= e) return@mapNotNull null

        val rawStart: Int
        val rawEnd: Int
        when {
            // Strictly before the edited span.
            e <= prefix -> {
                rawStart = s
                rawEnd = e
            }
            // Strictly after the edited span.
            s >= oldEnd -> {
                rawStart = s + delta
                rawEnd = e + delta
            }
            // Encloses the entire edited span (including exact match).
            s <= prefix && e >= oldEnd -> {
                rawStart = s
                rawEnd = e + delta
            }
            // Strictly inside the deleted/replaced span.
            s >= prefix && e <= oldEnd -> {
                return@mapNotNull null
            }
            // Left part survives, right tail was inside the edited span.
            s < prefix -> {
                rawStart = s
                rawEnd = prefix
            }
            // Left head was inside the edited span, right part survives.
            else -> {
                rawStart = newEnd
                rawEnd = e + delta
            }
        }

        if (rawStart >= rawEnd) return@mapNotNull null
        val snappedStart = snapUtf16ToCodePointBoundary(newText, rawStart, roundUp = false)
        val snappedEnd = snapUtf16ToCodePointBoundary(newText, rawEnd, roundUp = true)
        if (snappedStart >= snappedEnd) return@mapNotNull null

        if (snappedStart == op.startChar && snappedEnd == op.endChar) {
            op
        } else {
            op.copy(startChar = snappedStart, endChar = snappedEnd)
        }
    }
}

/** Result of preparing a compiled live-edit revision for persistence. */
sealed interface LiveCommitAttempt {
    data class Compiled(
        val sourceFile: java.io.File,
        val payload: com.mattar.app.pdf.scene.CompiledSavePayload,
        val baseRevisionStamp: com.mattar.app.pdf.scene.BaseRevisionFileStamp,
    ) : LiveCommitAttempt

    data class Blocked(val reason: String) : LiveCommitAttempt
}

typealias LiveCompiledCommitHandler = suspend (
    block: PdfTextBlock,
    liveText: String,
    formatting: TextFormattingState,
    inlineStyleOps: List<InlineStyleOp>,
) -> LiveCommitAttempt

/**
 * Public coordinator interface for on-canvas direct editing without modal popup sheets.
 *
 */
interface ContentEditingCoordinator {
    val selectionState: StateFlow<ContentSelectionState>
    val selectionSummary: StateFlow<ContentSelectionSummary>
        get() = MutableStateFlow(
            selectionState.value.let { s ->
                ContentSelectionSummary(
                    selectedText = s.selectedText,
                    selectedImage = s.selectedImage,
                    isEditingInPlace = s.isEditingInPlace,
                    hasUnsavedChanges = s.hasUnsavedChanges(),
                    formatting = s.formatting,
                )
            },
        )
    val textBlocksState: StateFlow<List<PdfTextBlock>>
    val imageBlocksState: StateFlow<List<PdfImageBlock>>

    fun hasUnsavedChanges(): Boolean

    /** Reverts the latest in-session text or formatting edit for the active block. */
    fun undoInSession(): Boolean = false

    /** Re-applies the latest undone in-session text or formatting edit for the active block. */
    fun redoInSession(): Boolean = false

    fun selectText(block: PdfTextBlock?, startInPlaceEditing: Boolean = false, charIndex: Int = block?.text?.length ?: 0)

    /** Selection from the editor: [start] is the anchor, [end] the moving end (caret). */
    fun updateSelection(start: Int, end: Int)

    /**
     * The one way to leave in-place editing: commits the live text and formatting if they
     * differ from the block, otherwise just stops editing. The state is read when this is called,
     * so a caller can select another block right after. Commits run one at a time in call order.
     */
    fun finishEditing(): Deferred<Boolean>

    /** Leaves in-place editing and drops unsaved changes. */
    fun discardEditing() = cancelEditing()

    fun updateLiveText(text: String)

    fun updateFormatting(formatting: TextFormattingState)

    fun selectImage(block: PdfImageBlock?)

    suspend fun commitInPlaceText(
        block: PdfTextBlock,
        newText: String,
        formatting: TextFormattingState,
        selectionRange: IntRange? = null,
        inlineStyleOps: List<InlineStyleOp> = emptyList(),
        bypassLivePreview: Boolean = false,
    ): Boolean

    suspend fun moveImage(block: PdfImageBlock, deltaXPt: Float, deltaYPt: Float): Boolean

    /** Moves the selected (not editing) text box by a page-point offset. */
    suspend fun moveText(block: PdfTextBlock, deltaXPt: Float, deltaYPt: Float): Boolean = false

    /** Resizes the selected text box width and reflows its text. */
    suspend fun resizeTextWidth(block: PdfTextBlock, newWidthPt: Float): Boolean = false

    /**
     * Resizes the selected text box from its left handle: shifts left edge by [deltaXPt]
     * while updating the box width to [newWidthPt], keeping the right edge anchored.
     */
    suspend fun resizeTextWidthFromLeft(
        block: PdfTextBlock,
        deltaXPt: Float,
        newWidthPt: Float,
    ): Boolean {
        if (kotlin.math.abs(deltaXPt) > 0.25f) {
            if (!moveText(block, deltaXPt, 0f)) return false
            return resizeTextWidth(block.copy(x = block.x + deltaXPt), newWidthPt)
        }
        return resizeTextWidth(block, newWidthPt)
    }

    /** Rotates the selected text box by [deltaDegrees] counter-clockwise. */
    suspend fun rotateText(block: PdfTextBlock, deltaDegrees: Float): Boolean = false

    suspend fun replaceImage(block: PdfImageBlock, imageBytes: ByteArray): Boolean

    suspend fun deleteImage(block: PdfImageBlock): Boolean

    fun onDocumentVersionChanged(newTextBlocks: List<PdfTextBlock> = emptyList())

    fun cancelEditing()

    fun refresh()

    /**
     * Registers or clears the active compiled-commit handler for [blockId].
     * While active, [commitInPlaceText] commits the previewed revision exclusively through this
     * handler and never silently re-runs `onCommitText`.
     */
    fun setLiveCompiledCommitHandler(
        blockId: String,
        handler: LiveCompiledCommitHandler?,
    ) {}
}

/** Result of running ordered commit -> dirty check -> save transitions cleanly without races. */
enum class OrderedSaveResult {
    Saved,
    NothingToSave,
    CommitFailed,
    SaveFailed,
}

/**
 * Commits any draft or in-place text edits before checking [isDirty] and invoking [saveDocument].
 * Guarantees live edits are never dropped or skipped by racing against `finishEditing()`, and
 * preserves active edits/dirty state on commit or save failure so the user can retry safely.
 */
suspend fun commitPendingAndSave(
    coordinator: ContentEditingCoordinator,
    commitDraft: suspend () -> Boolean = { true },
    isDirty: () -> Boolean,
    saveDocument: suspend () -> Boolean,
    forceSaveEvenIfClean: Boolean = false,
): OrderedSaveResult {
    if (!commitDraft()) return OrderedSaveResult.CommitFailed
    if (!coordinator.finishEditing().await()) return OrderedSaveResult.CommitFailed
    if (!isDirty() && !forceSaveEvenIfClean) return OrderedSaveResult.NothingToSave
    return if (saveDocument()) OrderedSaveResult.Saved else OrderedSaveResult.SaveFailed
}

private data class InFlightCommitKey(
    val blockId: String,
    val liveText: String,
    val formatting: TextFormattingState,
)

private data class PendingRelocation(
    val block: PdfTextBlock,
    val dx: Float,
    val dy: Float,
    val isWidthResize: Boolean = false,
    val isLeftAnchorResize: Boolean = false,
    val isRotation: Boolean = false,
)

private val BLOCK_LINE_SUFFIX_REGEX = Regex("_L\\d+$")
private val NORMALIZE_WHITESPACE_REGEX = Regex("\\s+")

private fun baseNodeId(blockId: String): String =
    blockId.replace(BLOCK_LINE_SUFFIX_REGEX, "")

private fun normalizeWhitespace(text: String): String =
    text.replace(NORMALIZE_WHITESPACE_REGEX, " ").trim()

/**
 * Concrete implementation of [ContentEditingCoordinator].
 * Dispatches changes directly to ViewModel and DocumentSessionCoordinator.
 */
class DefaultContentEditingCoordinator(
    private val scope: CoroutineScope,
    private val textBlocksProvider: () -> List<PdfTextBlock> = { emptyList() },
    private val imageBlocksProvider: () -> List<PdfImageBlock> = { emptyList() },
    private val onCommitText: (suspend (block: PdfTextBlock, newText: String, formatting: TextFormattingState, selectionRange: IntRange?, inlineStyleOps: List<InlineStyleOp>) -> Boolean)? = null,
    private val onCommitCompiledText: (
        suspend (
            block: PdfTextBlock,
            sourceFile: java.io.File,
            payload: com.mattar.app.pdf.scene.CompiledSavePayload,
            baseRevisionStamp: com.mattar.app.pdf.scene.BaseRevisionFileStamp,
        ) -> Boolean
    )? = null,
    private val onMoveImage: (suspend (block: PdfImageBlock, deltaXPt: Float, deltaYPt: Float) -> Boolean)? = null,
    private val onMoveText: (suspend (block: PdfTextBlock, deltaXPt: Float, deltaYPt: Float) -> Boolean)? = null,
    private val onResizeTextWidth: (suspend (block: PdfTextBlock, newWidthPt: Float) -> Boolean)? = null,
    private val onResizeTextWidthFromLeft: (suspend (block: PdfTextBlock, deltaXPt: Float, newWidthPt: Float) -> Boolean)? = null,
    private val onRotateText: (suspend (block: PdfTextBlock, deltaDegrees: Float) -> Boolean)? = null,
    private val onDeleteImage: (suspend (block: PdfImageBlock) -> Boolean)? = null,
    private val onReplaceImage: (suspend (block: PdfImageBlock, imageBytes: ByteArray) -> Boolean)? = null,
    /** Called with a user-facing message when a block can't be edited in place. */
    private val onEditBlocked: (String) -> Unit = {},
    /** Notifies the session journal when focus, selection, or formatting changes break typing coalescing. */
    private val onBreakUndoCoalescing: () -> Unit = {},
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val resolveUiText: (com.mattar.app.model.UiText) -> String = { uiText ->
        if (uiText is com.mattar.app.model.UiText.DynamicString) uiText.value else uiText.toString()
    },
) : ContentEditingCoordinator {
    private val _selectionState = MutableStateFlow(ContentSelectionState())
    override val selectionState: StateFlow<ContentSelectionState> = _selectionState.asStateFlow()

    private val inSessionHistory = InSessionTextHistory(nowMs = clockMs)

    private val _selectionSummary = MutableStateFlow(ContentSelectionSummary())
    override val selectionSummary: StateFlow<ContentSelectionSummary> = _selectionSummary.asStateFlow()

    private fun updateSelectionState(next: ContentSelectionState) {
        _selectionState.value = next
        _selectionSummary.value = ContentSelectionSummary(
            selectedText = next.selectedText,
            selectedImage = next.selectedImage,
            isEditingInPlace = next.isEditingInPlace,
            hasUnsavedChanges = next.hasUnsavedChanges(),
            formatting = next.formatting,
            canUndoInSession = next.isEditingInPlace && inSessionHistory.canUndo,
            canRedoInSession = next.isEditingInPlace && inSessionHistory.canRedo,
        )
    }

    private fun ContentSelectionState.toEditSnapshot(): TextEditSnapshot = TextEditSnapshot(
        text = liveText,
        caretIndex = caretIndex,
        selectionRange = selectionRange,
        formatting = formatting,
        inlineStyleOps = inlineStyleOps,
    )

    private val _textBlocksState = MutableStateFlow<List<PdfTextBlock>>(emptyList())
    override val textBlocksState: StateFlow<List<PdfTextBlock>> = _textBlocksState.asStateFlow()

    private val _imageBlocksState = MutableStateFlow<List<PdfImageBlock>>(emptyList())
    override val imageBlocksState: StateFlow<List<PdfImageBlock>> = _imageBlocksState.asStateFlow()

    @Volatile
    private var pendingCommittedBlockId: String? = null

    private val inFlightLock = Any()
    private var inFlightCommit: Pair<InFlightCommitKey, Deferred<Boolean>>? = null

    /** Serializes commits: a second commit waits for the first (Mutex waiters resume in order). */
    private val commitMutex = Mutex()
    private val liveCompiledCommitHandlers = java.util.concurrent.ConcurrentHashMap<String, LiveCompiledCommitHandler>()

    override fun setLiveCompiledCommitHandler(
        blockId: String,
        handler: LiveCompiledCommitHandler?,
    ) {
        if (handler == null) {
            liveCompiledCommitHandlers.remove(blockId)
        } else {
            liveCompiledCommitHandlers[blockId] = handler
        }
    }

    init {
        refreshBlocks()
    }

    override fun hasUnsavedChanges(): Boolean = _selectionState.value.hasUnsavedChanges()

    fun refreshBlocks() {
        _textBlocksState.value = textBlocksProvider()
        _imageBlocksState.value = imageBlocksProvider()
    }

    override fun selectText(block: PdfTextBlock?, startInPlaceEditing: Boolean, charIndex: Int) {
        onBreakUndoCoalescing()
        inSessionHistory.clear()
        if (block == null) {
            updateSelectionState(
                _selectionState.value.copy(
                    selectedText = null,
                    isEditingInPlace = false,
                    caretIndex = 0,
                    selectionRange = null,
                    liveText = "",
                    formatting = null,
                    inlineStyleOps = emptyList(),
                    previousFormatting = null,
                ),
            )
        } else {
            // Scripts the writer can't shape stay read-only: select the block, don't edit it.
            val isReadOnlyScript = block.isReadOnly || unsupportedScriptIn(block.text) != null
            val script = block.readOnlyReason ?: unsupportedScriptIn(block.text)
            if (startInPlaceEditing && isReadOnlyScript) {
                onEditBlocked(resolveUiText(ViewerErrorMapper.map(ViewerErrorCode.READ_ONLY_SCRIPT_EDIT, script).message))
            }
            val startInPlaceEditing = startInPlaceEditing && !isReadOnlyScript
            val safeIdx = charIndex.coerceIn(0, block.text.length)
            val formatting = block.defaultFormatting()
            updateSelectionState(
                _selectionState.value.copy(
                    selectedText = block,
                    selectedImage = null,
                    isEditingInPlace = startInPlaceEditing,
                    caretIndex = safeIdx,
                    selectionRange = safeIdx..safeIdx,
                    inlineStyleOps = emptyList(),
                    previousFormatting = null,
                    liveText = block.text,
                    formatting = formatting,
                ),
            )
        }
    }

    /**
     * Re-binds the format bar to [range]. A non-empty range shows that text's own formatting
     * (block style plus any recorded inline ops); a collapsed caret keeps the current typing style
     * so moving the caret never rewrites the style the user is about to type with.
     */
    private fun ContentSelectionState.withRangeFormatting(range: IntRange?): ContentSelectionState {
        val block = selectedText
        if (block == null || range == null || range.first >= range.last) {
            return copy(selectionRange = range)
        }
        val effective = block.formattingForRange(range, inlineStyleOps)
        return copy(selectionRange = range, formatting = effective, previousFormatting = effective)
    }

    override fun updateSelection(start: Int, end: Int) {
        val cur = _selectionState.value
        val curText = cur.liveText.ifEmpty { cur.selectedText?.text.orEmpty() }
        val s = snapUtf16ToCodePointBoundary(curText, start)
        val e = snapUtf16ToCodePointBoundary(curText, end)
        val range = minOf(s, e)..maxOf(s, e)
        if (s != e) {
            onBreakUndoCoalescing()
            inSessionHistory.breakCoalescing()
        }
        updateSelectionState(cur.withRangeFormatting(range).copy(caretIndex = e))
    }

    /**
     * Records an [InlineStyleOp] for the current selection range whenever the format bar changes an
     * attribute relative to the previously recorded formatting for that range. Ops resolve
     * chronologically on [finishEditing] (later ops win), so toggling a style on then off emits an
     * explicit `false` op that clears the earlier `true` op rather than leaving it dangling.
     */
    private fun recordInlineStyleOp(formatting: TextFormattingState) {
        val cur = _selectionState.value
        val block = cur.selectedText ?: return
        val range = cur.selectionRange
        // A collapsed or unset caret styles the block's typing style. Record it as a whole-block
        // op so every user-initiated format bar edit is captured in `inlineStyleOps` without
        // relying on any global-style fallback. Diffing against `previousFormatting` keeps
        // attributes inherited from an earlier range selection from leaking to the whole block.
        val collapsed = range == null || range.first == range.last
        val opStart = if (collapsed) 0 else range!!.first
        val opEnd = if (collapsed) Int.MAX_VALUE else range!!.last
        val previous = cur.previousFormatting ?: block.defaultFormatting(range?.takeIf { !collapsed })
        val op = InlineStyleOp(
            startChar = opStart,
            endChar = opEnd,
            bold = if (formatting.isBold != previous.isBold || (previous.isBoldMixed && !formatting.isBoldMixed)) formatting.isBold else null,
            italic = if (formatting.isItalic != previous.isItalic || (previous.isItalicMixed && !formatting.isItalicMixed)) formatting.isItalic else null,
            underline = if (formatting.isUnderline != previous.isUnderline || (previous.isUnderlineMixed && !formatting.isUnderlineMixed)) formatting.isUnderline else null,
            strikethrough = if (formatting.isStrikethrough != previous.isStrikethrough || (previous.isStrikethroughMixed && !formatting.isStrikethroughMixed)) formatting.isStrikethrough else null,
            colorArgb = if (formatting.color != previous.color) formatting.color else null,
            highlightColor = if (formatting.highlightColor != previous.highlightColor) formatting.highlightColor else null,
            clearHighlight = previous.highlightColor != null && formatting.highlightColor == null,
            fontSizePt = if (formatting.fontSize != previous.fontSize) formatting.fontSize else null,
            fontName = if (formatting.fontName != previous.fontName) formatting.fontName else null,
            letterSpacingPt = if (formatting.letterSpacingPt != previous.letterSpacingPt) formatting.letterSpacingPt else null,
            lineSpacingScale = if (formatting.lineSpacingScale != previous.lineSpacingScale) formatting.lineSpacingScale else null,
        )
        if (op.bold != null || op.italic != null || op.underline != null || op.strikethrough != null ||
            op.colorArgb != null || op.highlightColor != null || op.clearHighlight || op.fontSizePt != null ||
            op.fontName != null || op.letterSpacingPt != null || op.lineSpacingScale != null
        ) {
            updateSelectionState(
                cur.copy(
                    inlineStyleOps = cur.inlineStyleOps + op,
                    previousFormatting = formatting,
                ),
            )
        }
    }

    override fun finishEditing(): Deferred<Boolean> {
        val cur = _selectionState.value
        val block = cur.selectedText
        if (!cur.isEditingInPlace || block == null || !cur.hasUnsavedChanges()) {
            cancelEditing()
            return CompletableDeferred(true)
        }
        val text = cur.liveText
        val formatting = (cur.formatting ?: block.defaultFormatting()).copy(inlineStyleOps = cur.inlineStyleOps)
        val key = InFlightCommitKey(block.id, text, formatting)
        synchronized(inFlightLock) {
            val active = inFlightCommit
            if (active != null && active.first == key && !active.second.isCompleted) {
                return active.second
            }
            val deferred = scope.async {
                try {
                    commitInPlaceText(block, text, formatting, cur.selectionRange, cur.inlineStyleOps)
                } finally {
                    synchronized(inFlightLock) {
                        if (inFlightCommit?.first == key) {
                            inFlightCommit = null
                        }
                    }
                }
            }
            inFlightCommit = key to deferred
            return deferred
        }
    }

    override fun updateLiveText(text: String) {
        val cur = _selectionState.value
        if (cur.selectedText == null) return
        if (!cur.isEditingInPlace) {
            unsupportedScriptIn(text)?.let { script ->
                onEditBlocked(resolveUiText(ViewerErrorMapper.map(ViewerErrorCode.UNSUPPORTED_SCRIPT_INPUT, script).message))
            }
        }
        if (cur.isEditingInPlace && text != cur.liveText) {
            inSessionHistory.recordBeforeTextChange(cur.toEditSnapshot(), text)
        }
        val rebasedOps = rebaseInlineStyleOps(cur.liveText, text, cur.inlineStyleOps)
        val safeCaret = snapUtf16ToCodePointBoundary(text, cur.caretIndex)
        val clampedSelection = cur.selectionRange?.let { range ->
            val s = snapUtf16ToCodePointBoundary(text, range.first)
            val e = snapUtf16ToCodePointBoundary(text, range.last)
            minOf(s, e)..maxOf(s, e)
        }
        val updated = cur.copy(
            liveText = text,
            caretIndex = safeCaret,
            inlineStyleOps = rebasedOps,
        )
        updateSelectionState(
            if (clampedSelection != null && clampedSelection.first < clampedSelection.last) {
                updated.withRangeFormatting(clampedSelection)
            } else {
                updated.copy(selectionRange = clampedSelection)
            },
        )
    }

    override fun updateFormatting(formatting: TextFormattingState) {
        onBreakUndoCoalescing()
        val before = _selectionState.value
        if (before.isEditingInPlace && before.selectedText != null && before.formatting != formatting) {
            inSessionHistory.recordBeforeFormattingChange(before.toEditSnapshot())
        }
        // Record any range-based style op against the block default BEFORE mutating state, so the
        // op is not clobbered by the formatting copy below.
        recordInlineStyleOp(formatting)
        val cur = _selectionState.value
        updateSelectionState(cur.copy(formatting = formatting))
    }

    override fun undoInSession(): Boolean {
        val cur = _selectionState.value
        if (!cur.isEditingInPlace || cur.selectedText == null) return false
        val restored = inSessionHistory.undo(cur.toEditSnapshot()) ?: return false
        val safeCaret = snapUtf16ToCodePointBoundary(restored.text, restored.caretIndex)
        val safeRange = restored.selectionRange?.let { r ->
            val s = snapUtf16ToCodePointBoundary(restored.text, r.first)
            val e = snapUtf16ToCodePointBoundary(restored.text, r.last)
            minOf(s, e)..maxOf(s, e)
        } ?: (safeCaret..safeCaret)
        updateSelectionState(
            cur.copy(
                liveText = restored.text,
                caretIndex = safeCaret,
                selectionRange = safeRange,
                formatting = restored.formatting,
                previousFormatting = restored.formatting,
                inlineStyleOps = restored.inlineStyleOps,
                externalEditRevision = cur.externalEditRevision + 1,
            ),
        )
        return true
    }

    override fun redoInSession(): Boolean {
        val cur = _selectionState.value
        if (!cur.isEditingInPlace || cur.selectedText == null) return false
        val restored = inSessionHistory.redo(cur.toEditSnapshot()) ?: return false
        val safeCaret = snapUtf16ToCodePointBoundary(restored.text, restored.caretIndex)
        val safeRange = restored.selectionRange?.let { r ->
            val s = snapUtf16ToCodePointBoundary(restored.text, r.first)
            val e = snapUtf16ToCodePointBoundary(restored.text, r.last)
            minOf(s, e)..maxOf(s, e)
        } ?: (safeCaret..safeCaret)
        updateSelectionState(
            cur.copy(
                liveText = restored.text,
                caretIndex = safeCaret,
                selectionRange = safeRange,
                formatting = restored.formatting,
                previousFormatting = restored.formatting,
                inlineStyleOps = restored.inlineStyleOps,
                externalEditRevision = cur.externalEditRevision + 1,
            ),
        )
        return true
    }

    override fun selectImage(block: PdfImageBlock?) {
        if (block == null) {
            updateSelectionState(_selectionState.value.copy(selectedImage = null))
        } else {
            inSessionHistory.clear()
            updateSelectionState(
                _selectionState.value.copy(
                    selectedImage = block,
                    selectedText = null,
                    isEditingInPlace = false,
                ),
            )
        }
    }

    override suspend fun commitInPlaceText(
        block: PdfTextBlock,
        newText: String,
        formatting: TextFormattingState,
        selectionRange: IntRange?,
        inlineStyleOps: List<InlineStyleOp>,
        bypassLivePreview: Boolean,
    ): Boolean {
        val isNoOp = newText == block.text &&
            formatting.alignment == block.alignment &&
            inlineStyleOps.isEmpty()
        if (isNoOp) {
            if (_selectionState.value.selectedText?.id == block.id) {
                cancelEditing()
            }
            return true
        }
        val unsupported = unsupportedScriptIn(newText) ?: unsupportedScriptIn(block.text)
        if (unsupported != null) {
            onEditBlocked(resolveUiText(ViewerErrorMapper.map(ViewerErrorCode.UNSUPPORTED_SCRIPT_SAVE, unsupported).message))
            return false
        }

        val liveHandler = liveCompiledCommitHandlers[block.id]
        val success = commitMutex.withLock {
            pendingCommittedBlockId = block.id
            val ops = inlineStyleOps.takeIf { it.isNotEmpty() }
                ?: _selectionState.value.takeIf { it.selectedText?.id == block.id }?.inlineStyleOps.orEmpty()
            val editingOnPage = _selectionState.value.let {
                it.isEditingInPlace && it.selectedText?.id == block.id
            }
            if (!bypassLivePreview && onCommitCompiledText != null && (liveHandler != null || editingOnPage)) {
                val attempt = liveHandler?.invoke(block, newText, formatting, ops)
                    ?: LiveCommitAttempt.Blocked(resolveUiText(ViewerErrorMapper.map(ViewerErrorCode.LIVE_EDIT_PAGE_NOT_OPEN).message))
                when (attempt) {
                    is LiveCommitAttempt.Compiled ->
                        onCommitCompiledText.invoke(block, attempt.sourceFile, attempt.payload, attempt.baseRevisionStamp)
                    is LiveCommitAttempt.Blocked -> {
                        onEditBlocked(attempt.reason)
                        false
                    }
                }
            } else {
                onCommitText?.invoke(block, newText, formatting, selectionRange, ops)
                    ?: false
            }
        }

        if (success) {
            if (_selectionState.value.selectedText?.id == block.id) {
                cancelEditing()
            }
            refreshBlocks()
        } else {
            pendingCommittedBlockId = null
        }
        return success
    }

    override suspend fun moveImage(block: PdfImageBlock, deltaXPt: Float, deltaYPt: Float): Boolean {
        val success = onMoveImage?.invoke(block, deltaXPt, deltaYPt)
            ?: false

        if (success) {
            refreshBlocks()
        }
        return success
    }

    override suspend fun moveText(block: PdfTextBlock, deltaXPt: Float, deltaYPt: Float): Boolean {
        val script = block.readOnlyReason ?: unsupportedScriptIn(block.text)
        if (block.isReadOnly || script != null) {
            onEditBlocked(resolveUiText(ViewerErrorMapper.map(ViewerErrorCode.READ_ONLY_SCRIPT_MODIFY, script).message))
            return false
        }
        val move = onMoveText ?: return false
        val reloc = PendingRelocation(block, deltaXPt, deltaYPt)
        val success = commitMutex.withLock {
            // Arm before calling [move] so synchronous/IO-triggered editor.version reloads see it.
            pendingRelocation = reloc
            val ok = move(block, deltaXPt, deltaYPt)
            if (!ok && pendingRelocation === reloc) {
                pendingRelocation = null
            }
            ok
        }
        if (success) {
            refreshBlocks()
        }
        return success
    }

    override suspend fun resizeTextWidth(block: PdfTextBlock, newWidthPt: Float): Boolean {
        val script = block.readOnlyReason ?: unsupportedScriptIn(block.text)
        if (block.isReadOnly || script != null) {
            onEditBlocked(resolveUiText(ViewerErrorMapper.map(ViewerErrorCode.READ_ONLY_SCRIPT_MODIFY, script).message))
            return false
        }
        val resize = onResizeTextWidth ?: return false
        val reloc = PendingRelocation(block, 0f, 0f, isWidthResize = true)
        val success = commitMutex.withLock {
            pendingRelocation = reloc
            val ok = resize(block, newWidthPt)
            if (!ok && pendingRelocation === reloc) {
                pendingRelocation = null
            }
            ok
        }
        if (success) {
            refreshBlocks()
        }
        return success
    }

    override suspend fun resizeTextWidthFromLeft(
        block: PdfTextBlock,
        deltaXPt: Float,
        newWidthPt: Float,
    ): Boolean {
        val script = block.readOnlyReason ?: unsupportedScriptIn(block.text)
        if (block.isReadOnly || script != null) {
            onEditBlocked(resolveUiText(ViewerErrorMapper.map(ViewerErrorCode.READ_ONLY_SCRIPT_MODIFY, script).message))
            return false
        }
        val custom = onResizeTextWidthFromLeft
        val reloc = PendingRelocation(
            block = block,
            dx = deltaXPt,
            dy = 0f,
            isWidthResize = true,
            isLeftAnchorResize = true,
        )
        val success = if (custom != null) {
            commitMutex.withLock {
                pendingRelocation = reloc
                val ok = custom(block, deltaXPt, newWidthPt)
                if (!ok && pendingRelocation === reloc) {
                    pendingRelocation = null
                }
                ok
            }
        } else {
            val move = onMoveText
            val resize = onResizeTextWidth ?: return false
            commitMutex.withLock {
                pendingRelocation = reloc
                val ok = if (move != null && kotlin.math.abs(deltaXPt) > 0.25f) {
                    if (!move(block, deltaXPt, 0f)) {
                        false
                    } else {
                        resize(block.copy(x = block.x + deltaXPt, width = newWidthPt), newWidthPt)
                    }
                } else {
                    resize(block, newWidthPt)
                }
                if (!ok && pendingRelocation === reloc) {
                    pendingRelocation = null
                }
                ok
            }
        }
        if (success) {
            refreshBlocks()
        }
        return success
    }

    override suspend fun rotateText(block: PdfTextBlock, deltaDegrees: Float): Boolean {
        val script = block.readOnlyReason ?: unsupportedScriptIn(block.text)
        if (block.isReadOnly || script != null) {
            onEditBlocked(resolveUiText(ViewerErrorMapper.map(ViewerErrorCode.READ_ONLY_SCRIPT_MODIFY, script).message))
            return false
        }
        val rotate = onRotateText ?: return false
        val reloc = PendingRelocation(block, 0f, 0f, isRotation = true)
        val success = commitMutex.withLock {
            pendingRelocation = reloc
            val ok = rotate(block, deltaDegrees)
            if (!ok && pendingRelocation === reloc) {
                pendingRelocation = null
            }
            ok
        }
        if (success) {
            refreshBlocks()
        }
        return success
    }

    @Volatile
    private var pendingRelocation: PendingRelocation? = null

    /**
     * After a move, width resize, or rotation reload, re-selects the relocated paragraph or line
     * without entering edit mode, handling wrapped line breaks and alignment anchor shifts.
     */
    private fun reselectMoved(newTextBlocks: List<PdfTextBlock>): Boolean {
        val reloc = pendingRelocation ?: return false
        pendingRelocation = null
        val block = reloc.block
        val pageCandidates = newTextBlocks.ifEmpty { _textBlocksState.value }
            .filter { it.pageIndex == block.pageIndex }
        if (pageCandidates.isEmpty()) return false

        val blockBaseId = baseNodeId(block.id)
        val normBlockText = normalizeWhitespace(block.text)
        val tx = block.x + reloc.dx
        val ty = block.y + reloc.dy

        if (reloc.isWidthResize || reloc.isRotation) {
            // Resizing wraps words across lines, changing line breaks and sometimes right/center x.
            val target = pageCandidates
                .firstOrNull { candidate ->
                    baseNodeId(candidate.id) == blockBaseId &&
                        normalizeWhitespace(candidate.text).contains(normBlockText, ignoreCase = false)
                }
                ?: pageCandidates
                    .filter { candidate ->
                        val normCand = normalizeWhitespace(candidate.text)
                        val textMatch = normCand == normBlockText ||
                            (normBlockText.length >= 6 && normCand.contains(normBlockText))
                        val yMatch = ty in (candidate.y - 18f)..(candidate.y + candidate.height + 18f) ||
                            kotlin.math.abs(candidate.y - ty) <= 18f
                        val xOverlap = maxOf(tx, candidate.x) <= minOf(tx + block.width, candidate.x + candidate.width) + 28f ||
                            kotlin.math.abs((candidate.x + candidate.width) - (block.x + block.width)) <= 24f
                        textMatch && yMatch && xOverlap
                    }
                    .minByOrNull { candidate ->
                        kotlin.math.abs(candidate.y - ty) +
                            kotlin.math.abs(candidate.x - tx) * 0.25f
                    }
                ?: pageCandidates
                    .filter { candidate ->
                        val candPrefix = normalizeWhitespace(candidate.text).take(24)
                        val blkPrefix = normBlockText.take(24)
                        candPrefix.isNotEmpty() &&
                            candPrefix == blkPrefix &&
                            kotlin.math.abs(candidate.y - ty) <= 20f
                    }
                    .minByOrNull { kotlin.math.abs(it.x - tx) + kotlin.math.abs(it.y - ty) }
                ?: return false
            selectText(target, startInPlaceEditing = false)
            return true
        }

        val focusedCandidates = pageCandidates.map { it.focusLineAt(ty + block.height / 2f) }
        val target = (focusedCandidates + pageCandidates)
            .filter { normalizeWhitespace(it.text) == normBlockText }
            .minByOrNull { kotlin.math.abs(it.x - tx) + kotlin.math.abs(it.y - ty) }
            ?: return false
        if (kotlin.math.abs(target.x - tx) > 8f || kotlin.math.abs(target.y - ty) > 8f) return false
        selectText(target, startInPlaceEditing = false)
        return true
    }

    override suspend fun replaceImage(block: PdfImageBlock, imageBytes: ByteArray): Boolean {
        val success = onReplaceImage?.invoke(block, imageBytes) ?: false
        if (success) {
            refreshBlocks()
        }
        return success
    }

    override suspend fun deleteImage(block: PdfImageBlock): Boolean {
        val success = onDeleteImage?.invoke(block)
            ?: false

        if (success) {
            cancelEditing()
            refreshBlocks()
        }
        return success
    }

    override fun onDocumentVersionChanged(newTextBlocks: List<PdfTextBlock>) {
        refreshBlocks()
        if (reselectMoved(newTextBlocks)) return
        val committedId = pendingCommittedBlockId
        pendingCommittedBlockId = null
        val currentSel = _selectionState.value
        val activeBlock = currentSel.selectedText
        if (activeBlock != null && committedId != null && activeBlock.id != committedId) {
            // The user switched directly from edited Block A to Block B; re-bind Block B in the new version
            val blocksToSearch = newTextBlocks.ifEmpty { _textBlocksState.value }
            val updatedTarget = blocksToSearch
                .filter { it.pageIndex == activeBlock.pageIndex }
                .minByOrNull { candidate ->
                    kotlin.math.abs(candidate.x - activeBlock.x) + kotlin.math.abs(candidate.y - activeBlock.y)
                }
                ?.let { matched ->
                    if (activeBlock.lineCount == 1 && matched.lineCount > 1) {
                        matched.focusLineAt(activeBlock.y + activeBlock.height * 0.5f)
                    } else {
                        matched
                    }
                }
            if (updatedTarget != null &&
                kotlin.math.abs(updatedTarget.y - activeBlock.y) <= 18f &&
                kotlin.math.abs(updatedTarget.x - activeBlock.x) <= 24f
            ) {
                // Block B's own text didn't change in the reload (only A was committed), so what
                // the user has typed in B since then is kept rather than reset.
                val sameText = updatedTarget.text == activeBlock.text
                val live = if (sameText) currentSel.liveText else updatedTarget.text
                val safeCaret = currentSel.caretIndex.coerceIn(0, live.length)
                val keptRange = currentSel.selectionRange
                    ?.takeIf { sameText && it.last <= live.length }
                    ?: (safeCaret..safeCaret)
                updateSelectionState(
                    currentSel.copy(
                        selectedText = updatedTarget,
                        liveText = live,
                        caretIndex = safeCaret,
                        selectionRange = keptRange,
                        formatting = if (sameText) currentSel.formatting else updatedTarget.defaultFormatting(),
                    ),
                )
                return
            }
        }
        cancelEditing()
    }

    override fun cancelEditing() {
        inSessionHistory.clear()
        updateSelectionState(ContentSelectionState())
    }

    override fun refresh() {
        refreshBlocks()
    }
}

@Composable
fun rememberContentEditingCoordinator(
    scope: CoroutineScope = rememberCoroutineScope(),
    textBlocksProvider: () -> List<PdfTextBlock> = { emptyList() },
    imageBlocksProvider: () -> List<PdfImageBlock> = { emptyList() },
    onCommitText: (suspend (block: PdfTextBlock, newText: String, formatting: TextFormattingState, selectionRange: IntRange?, inlineStyleOps: List<InlineStyleOp>) -> Boolean)? = null,
    onCommitCompiledText: (
        suspend (
            block: PdfTextBlock,
            sourceFile: java.io.File,
            payload: com.mattar.app.pdf.scene.CompiledSavePayload,
            baseRevisionStamp: com.mattar.app.pdf.scene.BaseRevisionFileStamp,
        ) -> Boolean
    )? = null,
    onMoveImage: (suspend (block: PdfImageBlock, deltaXPt: Float, deltaYPt: Float) -> Boolean)? = null,
    onMoveText: (suspend (block: PdfTextBlock, deltaXPt: Float, deltaYPt: Float) -> Boolean)? = null,
    onResizeTextWidth: (suspend (block: PdfTextBlock, newWidthPt: Float) -> Boolean)? = null,
    onResizeTextWidthFromLeft: (suspend (block: PdfTextBlock, deltaXPt: Float, newWidthPt: Float) -> Boolean)? = null,
    onRotateText: (suspend (block: PdfTextBlock, deltaDegrees: Float) -> Boolean)? = null,
    onDeleteImage: (suspend (block: PdfImageBlock) -> Boolean)? = null,
    onReplaceImage: (suspend (block: PdfImageBlock, imageBytes: ByteArray) -> Boolean)? = null,
    onEditBlocked: (String) -> Unit = {},
    onBreakUndoCoalescing: () -> Unit = {},
): ContentEditingCoordinator {
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember(scope, context) {
        DefaultContentEditingCoordinator(
            scope = scope,
            textBlocksProvider = textBlocksProvider,
            imageBlocksProvider = imageBlocksProvider,
            onCommitText = onCommitText,
            onCommitCompiledText = onCommitCompiledText,
            onMoveImage = onMoveImage,
            onMoveText = onMoveText,
            onResizeTextWidth = onResizeTextWidth,
            onResizeTextWidthFromLeft = onResizeTextWidthFromLeft,
            onRotateText = onRotateText,
            onDeleteImage = onDeleteImage,
            onReplaceImage = onReplaceImage,
            onEditBlocked = onEditBlocked,
            onBreakUndoCoalescing = onBreakUndoCoalescing,
            resolveUiText = { it.asString(context) },
        )
    }
}
