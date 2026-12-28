package com.mattar.app.features.viewer.viewport

import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.pdf.InlineStyleOp
import kotlin.math.abs

/**
 * Snapshot of an active text editing session (either an in-place PDF text block or a new text
 * draft) used for step-by-step in-session Undo and Redo without touching the document journal.
 */
data class TextEditSnapshot(
    val text: String,
    val caretIndex: Int,
    val selectionRange: IntRange?,
    val formatting: TextFormattingState?,
    val inlineStyleOps: List<InlineStyleOp> = emptyList(),
)

/**
 * Bounded, coalescing in-session undo/redo stack for live text editing.
 *
 * Rapid single-character typing or deletion bursts within [coalesceWindowMs] are coalesced into a
 * single undo step until a pause, word boundary (whitespace/newline), edit-direction switch,
 * bulk paste/deletion, or formatting change occurs.
 */
class InSessionTextHistory(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val coalesceWindowMs: Long = DEFAULT_COALESCE_WINDOW_MS,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private enum class BurstKind { Insert, Delete }

    private val undoStack = ArrayDeque<TextEditSnapshot>()
    private val redoStack = ArrayDeque<TextEditSnapshot>()

    private var lastTextChangeMs: Long = Long.MIN_VALUE
    private var lastBurstKind: BurstKind? = null

    val canUndo: Boolean
        get() = undoStack.isNotEmpty()

    val canRedo: Boolean
        get() = redoStack.isNotEmpty()

    /**
     * Records [before] prior to a text mutation from `before.text` to [afterText].
     * Coalesces continuous single-character typing/deletion bursts within word and pause bounds.
     */
    fun recordBeforeTextChange(
        before: TextEditSnapshot,
        afterText: String,
    ) {
        if (before.text == afterText) return
        val now = nowMs()
        val delta = afterText.length - before.text.length
        val kind = when {
            delta == 1 -> BurstKind.Insert
            delta == -1 -> BurstKind.Delete
            else -> null
        }
        val boundaryCrossed = when (kind) {
            BurstKind.Insert -> insertedCharIsBoundary(before.text, afterText)
            BurstKind.Delete -> deletedCharIsBoundary(before.text, afterText)
            null -> true
        }
        val withinPause = lastTextChangeMs != Long.MIN_VALUE && (now - lastTextChangeMs) in 0L until coalesceWindowMs
        val canCoalesce = undoStack.isNotEmpty() &&
            kind != null &&
            kind == lastBurstKind &&
            withinPause &&
            !boundaryCrossed

        if (!canCoalesce) {
            pushUndo(before)
        }
        redoStack.clear()
        lastTextChangeMs = now
        lastBurstKind = if (boundaryCrossed) null else kind
    }

    /**
     * Records [before] prior to a formatting or non-coalescable edit. Always creates a distinct
     * undo step and breaks any active typing burst.
     */
    fun recordBeforeFormattingChange(before: TextEditSnapshot) {
        pushUndo(before)
        redoStack.clear()
        breakCoalescing()
    }

    /** Breaks typing burst coalescing (e.g., on caret jump or selection change). */
    fun breakCoalescing() {
        lastTextChangeMs = Long.MIN_VALUE
        lastBurstKind = null
    }

    /** Pops the most recent snapshot and pushes [current] onto the redo stack. */
    fun undo(current: TextEditSnapshot): TextEditSnapshot? {
        val target = undoStack.removeLastOrNull() ?: return null
        pushRedo(current)
        breakCoalescing()
        return target
    }

    /** Pops the most recent redo snapshot and pushes [current] back onto the undo stack. */
    fun redo(current: TextEditSnapshot): TextEditSnapshot? {
        val target = redoStack.removeLastOrNull() ?: return null
        pushUndo(current)
        breakCoalescing()
        return target
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
        breakCoalescing()
    }

    private fun pushUndo(snapshot: TextEditSnapshot) {
        if (undoStack.lastOrNull() == snapshot) return
        undoStack.addLast(snapshot)
        while (undoStack.size > maxEntries) {
            undoStack.removeFirst()
        }
    }

    private fun pushRedo(snapshot: TextEditSnapshot) {
        redoStack.addLast(snapshot)
        while (redoStack.size > maxEntries) {
            redoStack.removeFirst()
        }
    }

    private fun insertedCharIsBoundary(oldText: String, newText: String): Boolean {
        if (abs(newText.length - oldText.length) != 1) return true
        var i = 0
        while (i < oldText.length && oldText[i] == newText[i]) i++
        val inserted = newText.getOrNull(i) ?: return true
        return inserted.isWhitespace()
    }

    private fun deletedCharIsBoundary(oldText: String, newText: String): Boolean {
        if (abs(newText.length - oldText.length) != 1) return true
        var i = 0
        while (i < newText.length && oldText[i] == newText[i]) i++
        val deleted = oldText.getOrNull(i) ?: return true
        return deleted.isWhitespace()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 50
        const val DEFAULT_COALESCE_WINDOW_MS = 800L
    }
}
