package com.mattar.app.pdf

import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.TextAlignment
import com.mattar.app.model.resolvedBold
import com.mattar.app.model.resolvedItalic
import com.mattar.app.model.snapUtf16ToCodePointBoundary

/** Visual caret placement in CropBox page points for live and static text editing. */
data class CaretGeometry(
    val charIndex: Int,
    val xPt: Float,
    val yPt: Float,
    val heightPt: Float,
    val lineIndex: Int,
)

/** Parameters for inserting a standalone text box via native Rust `mattar-core`. */
data class AddTextRequest(
    val pageIndex: Int,
    val text: String,
    val xPt: Float,
    val yPt: Float,
    val widthPt: Float,
    val fontSizePt: Float,
    val colorArgb: Int,
    val fontFamily: String = "Helvetica",
    val alignment: TextAlignment = TextAlignment.Left,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val highlightColorArgb: Int? = null,
    val letterSpacingPt: Float = 0f,
    val lineSpacingScale: Float = 1.25f,
)

/** Computes visual caret geometry at [charIndex] within this text block using extracted glyph/line metrics. */
fun PdfTextBlock.caretGeometryAt(charIndex: Int): CaretGeometry {
    val safeCharIdx = snapUtf16ToCodePointBoundary(text, charIndex)
    if (lines.isEmpty()) {
        val len = text.length.coerceAtLeast(1)
        val charW = width / len
        return CaretGeometry(
            charIndex = safeCharIdx,
            xPt = x + (safeCharIdx * charW).coerceAtMost(width),
            yPt = y,
            heightPt = fontSize.coerceAtLeast(10f),
            lineIndex = 0,
        )
    }
    var remaining = safeCharIdx
    for (line in lines) {
        if (remaining <= line.text.length || line == lines.last()) {
            val col = remaining.coerceIn(0, line.text.length)
            val len = line.text.length.coerceAtLeast(1)
            val xPt = line.bounds.left + (col.toFloat() / len) * line.bounds.width()
            return CaretGeometry(
                charIndex = safeCharIdx,
                xPt = xPt,
                yPt = line.bounds.top,
                heightPt = line.fontSizePt.coerceAtLeast(10f),
                lineIndex = line.lineIndex,
            )
        }
        remaining -= (line.text.length + 1)
    }
    val lastLine = lines.last()
    return CaretGeometry(
        charIndex = safeCharIdx,
        xPt = lastLine.bounds.right,
        yPt = lastLine.bounds.top,
        heightPt = lastLine.fontSizePt.coerceAtLeast(10f),
        lineIndex = lastLine.lineIndex,
    )
}

/** All attributes for a single text edit request routed to native Rust `mattar-core`. */
data class TextEditRequest(
    val block: PdfTextBlock,
    val text: String,
    val fontScale: Float = 1f,
    val color: Int? = null,
    val alignment: TextAlignment = block.alignment,
    val bold: Boolean = block.resolvedBold,
    val italic: Boolean = block.resolvedItalic,
    val underline: Boolean = block.isUnderline,
    val fontName: String? = null,
    val strikethrough: Boolean = block.isStrikethrough,
    val highlightColor: Int? = null,
    /** Explicitly clear an existing highlight when true, overriding [highlightColor] = null. */
    val clearHighlight: Boolean = false,
    /** Character spacing in PDF points applied to the edited range. */
    val letterSpacingPt: Float? = null,
    /** Line spacing multiplier (leading / fontSize) applied to the edited range. */
    val lineSpacingScale: Float? = null,
    /** Selection range this formatting applies to, when editing a sub-range of the block. */
    val selectionRange: IntRange? = null,
    /** Per-range inline style operations recorded across the editing session. */
    val inlineStyleOps: List<InlineStyleOp> = emptyList(),
)

/**
 * Result of a text edit. [Unsupported] means the edit was understood and refused for a known
 * reason, before the file was touched; [Failed] means something unexpected went wrong. Both carry
 * a message the UI can show as is (no document text in it).
 */
sealed class TextEditOutcome {
    /** True when the file now holds what the user asked for (including "nothing to change"). */
    abstract val applied: Boolean

    data class Applied(
        /** Substitute fonts used for characters the document's font couldn't draw. */
        val substituteFonts: Set<String> = emptySet(),
        /** Tagged document whose structure no longer covers the new text. */
        override val needsRetagging: Boolean = false,
    ) : TextEditOutcome() {
        override val applied get() = true
    }

    /** The edit matched the current text and formatting; the file was not rewritten. */
    data object NoChange : TextEditOutcome() {
        override val applied get() = true
    }

    data class Unsupported(val reason: String) : TextEditOutcome() {
        override val applied get() = false
    }

    data class Failed(val reason: String, val cause: Throwable? = null) : TextEditOutcome() {
        override val applied get() = false
    }

    /** Whether a tagged document's structure no longer covers the edited text. */
    open val needsRetagging: Boolean get() = false

    /** Message for the snackbar after this outcome. */
    val userMessage: String
        get() = when (this) {
            is Applied -> buildString {
                append("Text updated")
                if (substituteFonts.isNotEmpty()) {
                    append(". Some characters use ${substituteFonts.joinToString()} because the original font doesn't include them")
                }
                if (needsRetagging) append(". The document's tags no longer cover this text; it may need re-tagging for screen readers")
                if (substituteFonts.isNotEmpty() || needsRetagging) append('.')
                Unit
            }
            NoChange -> "No changes to save"
            is Unsupported -> reason
            is Failed -> reason
        }
}

/**
 * A single range-based inline style operation recorded during an editing session. Multiple ops may
 * overlap; they resolve in chronological order (later ops win) when committed to the native engine.
 */
data class InlineStyleOp(
    val startChar: Int,
    val endChar: Int,
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val underline: Boolean? = null,
    val strikethrough: Boolean? = null,
    val colorArgb: Int? = null,
    val highlightColor: Int? = null,
    val fontName: String? = null,
    val letterSpacingPt: Float? = null,
    val lineSpacingScale: Float? = null,
    val clearHighlight: Boolean = false,
    val fontSizePt: Float? = null,
)
