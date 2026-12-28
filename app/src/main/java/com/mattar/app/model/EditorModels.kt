package com.mattar.app.model

import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.roundToInt

enum class EditorMode(val label: String) {
    Read("Read"),
    Edit("Edit"),
    Annotate("Annotate"),
    Sign("Sign"),
    Organize("Organize"),
}

enum class EditTool(val label: String) {
    Select("Select"),
    Text("Text"),
    Redact("Redact"),
}

enum class AnnotateTool(val label: String) {
    Select("Select"),
    Highlight("Highlight"),
    Underline("Underline"),
    Strikeout("Strikethrough"),
    Pen("Pen"),
    Highlighter("Highlighter"),
    Shape("Shapes"),
    Rectangle("Rectangle"),
    Circle("Circle"),
    Arrow("Arrow"),
    Line("Line"),
    Note("Note"),
    Stamp("Stamp"),
}

enum class SignTool(val label: String) {
    Signature("Signature"),
    Initials("Initials"),
    Date("Date"),
    Text("Text"),
    Check("Checkmark"),
    Cross("Cross"),
    Dot("Dot"),
    Circle("Circle"),
    Line("Line"),
}

enum class TextAlignment(val label: String) {
    Left("Left"),
    Center("Center"),
    Right("Right"),
    Justified("Justified"),
    ;

    companion object {
        val CENTER get() = Center
    }
}

/** Per-run typography captured directly from the PDF text state. */
data class PdfTextStyle(
    /** Original PDF resource name (for example `MUFUZY+Calibri`). */
    val fontResourceName: String = "Helvetica",
    val fontSize: Float = 12f,
    val colorArgb: Int = 0xFF000000.toInt(),
    val charSpacingPt: Float = 0f,
    val wordSpacingPt: Float = 0f,
    val horizScale: Float = 1f,
    val renderMode: Int = 0,
    val leadingPt: Float = 12f,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val isStrikethrough: Boolean = false,
    /** Optional highlight color (ARGB) applied to this run, or null when no highlight. */
    val highlightColorArgb: Int? = null,
    /** Key in the `/Resources /Font` dictionary (for example `F1`). */
    val fontResourceKey: String = "",
    /** Raw `Tf` font size operand before `Tm` and `CTM` scaling. */
    val rawFontSize: Float = fontSize,
)

/** Per-run character range (UTF-16 offsets) and typography inside a text block or line. */
data class PdfTextRun(
    val startChar: Int,
    val endChar: Int,
    val style: PdfTextStyle,
)

/** Formatted text line geometry. */
data class PdfTextLine(
    val lineIndex: Int,
    val text: String,
    val bounds: RectF,
    val baselinePt: Float,
    val fontSizePt: Float,
    val style: PdfTextStyle? = null,
    val runs: List<PdfTextRun> = emptyList(),
    /** Per-UTF-16-code-unit visual bounding boxes in page points (Y-down), aligned 1:1 with [text]. */
    val charBounds: List<RectF> = emptyList(),
)

/** A visual text block in PDF points, with y measured from the top of the page. */
data class PdfTextBlock(
    val id: String,
    val pageIndex: Int,
    val text: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val fontSize: Float,
    val fontName: String,
    val lineCount: Int,
    /** Baseline of the first line, measured from the top of the page. */
    val baseline: Float = y + fontSize,
    // --- Commercial Typography & Geometry Attributes ---
    val lines: List<PdfTextLine> = emptyList(),
    val colorArgb: Int = 0xFF000000.toInt(),
    val charSpacingPt: Float = 0f,
    val wordSpacingPt: Float = 0f,
    val horizScale: Float = 1.0f,
    val leadingPt: Float = fontSize * 1.2f,
    val alignment: TextAlignment = TextAlignment.Left,
    val rotationDegrees: Float = 0f,
    /** Whether the block text is underlined, parsed from PDF decoration metadata. */
    val isUnderline: Boolean = false,
    /** Whether the block text is struck through, parsed from PDF decoration metadata. */
    val isStrikethrough: Boolean = false,
    /** Highlight background color for the block text, or null when no highlight is applied. */
    val highlightColorArgb: Int? = null,
    val baseFontFamily: String = if (fontName.contains("+")) {
        fontName.substringAfter("+").substringBefore("-")
    } else {
        fontName.substringBefore("-")
    },
    /** Full style of the first run in this block. */
    val style: PdfTextStyle? = null,
    val backgroundColorArgb: Int = 0xFFFFFFFF.toInt(),
    /** Tagged PDF Marked Content Identifier (`MCID`) when present, or -1 if untagged. */
    val mcid: Int = -1,
    /** Structure tag name from `BDC`/`BMC` (for example `P`, `H1`, `H2`), or null if untagged. */
    val structureTag: String? = null,
    /** True when the block uses complex/RTL/CJK scripts that stay read-only to preserve shaping. */
    val isReadOnly: Boolean = false,
    val readOnlyReason: String? = null,
    /** Ordered per-run style spans with UTF-16 character offsets relative to [text]. */
    val runs: List<PdfTextRun> = emptyList(),
) {
    val bounds: RectF get() = RectF(x, y, x + width, y + height)

    /**
     * Hit-tests the nearest character caret index using uniform division across the target line.
     */
    fun hitTestCharacterIndex(touchX: Float, touchY: Float): Int {
        if (lines.isEmpty()) {
            val len = text.length.coerceAtLeast(1)
            val approxW = width / len
            if (approxW <= 0f) return 0
            return ((touchX - x) / approxW).roundToInt().coerceIn(0, text.length)
        }

        // 1. Locate target line
        val targetLine = lines.minByOrNull { line ->
            if (touchY in line.bounds.top..line.bounds.bottom) {
                0f
            } else {
                abs(touchY - line.bounds.centerY())
            }
        } ?: lines.first()

        val len = targetLine.text.length.coerceAtLeast(1)
        val approxW = targetLine.bounds.width() / len
        val bestLineIndex = if (approxW <= 0f) {
            0
        } else {
            ((touchX - targetLine.bounds.left) / approxW).roundToInt().coerceIn(0, targetLine.text.length)
        }

        // 2. Accumulate character offset to convert line-relative index to block-relative index
        val snappedLineIdx = snapUtf16ToClusterBoundary(targetLine.text, bestLineIndex)
        var charOffset = 0
        for (line in lines) {
            if (line.lineIndex == targetLine.lineIndex) {
                charOffset += snappedLineIdx
                break
            }
            charOffset += line.text.length
            if (charOffset < text.length && (text[charOffset] == '\n' || text[charOffset] == ' ')) {
                charOffset++
            }
        }
        return snapUtf16ToCodePointBoundary(text, charOffset)
    }

    /**
     * Extracts a single-line [PdfTextBlock] for the visual line closest to [touchY].
     * Preserves the tapped line's font, size, color, and baseline so editing the line never
     * disturbs other lines in a multi-line paragraph.
     */
    fun focusLineAt(touchY: Float): PdfTextBlock {
        if (lines.size <= 1) return this
        val targetLine = lines.minByOrNull { line ->
            if (touchY in line.bounds.top..line.bounds.bottom) {
                0f
            } else {
                abs(touchY - line.bounds.centerY())
            }
        } ?: return this
        val lineStyle = targetLine.style ?: style
        val lineFont = lineStyle?.fontResourceName?.ifBlank { fontName } ?: fontName
        val baseFam = if (lineFont.contains("+")) {
            lineFont.substringAfter("+").substringBefore("-")
        } else {
            lineFont.substringBefore("-")
        }
        return copy(
            id = "${id}_L${targetLine.lineIndex}",
            text = targetLine.text,
            x = targetLine.bounds.left,
            y = targetLine.bounds.top,
            width = maxOf(width, targetLine.bounds.width()).coerceAtLeast(8f),
            height = targetLine.bounds.height().coerceAtLeast(6f),
            fontSize = targetLine.fontSizePt.takeIf { it > 0.5f } ?: fontSize,
            fontName = lineFont,
            lineCount = 1,
            baseline = targetLine.baselinePt,
            lines = listOf(targetLine.copy(lineIndex = 0)),
            colorArgb = lineStyle?.colorArgb ?: colorArgb,
            charSpacingPt = lineStyle?.charSpacingPt ?: charSpacingPt,
            wordSpacingPt = lineStyle?.wordSpacingPt ?: wordSpacingPt,
            horizScale = lineStyle?.horizScale ?: horizScale,
            rotationDegrees = rotationDegrees,
            baseFontFamily = baseFam,
            style = lineStyle,
            runs = targetLine.runs,
        )
    }
}

/**
 * Name-based weight check shared by extraction, the edit engine, the live preview and the format
 * bar. All layers must agree: if one says "bold" and another says "regular", an untouched block
 * looks changed on commit and its font gets swapped.
 */
fun fontNameLooksBold(name: String): Boolean {
    val n = name.lowercase(java.util.Locale.US)
    return n.contains("bold") || n.contains("black") || n.contains("heavy") || n.contains("demi")
}

/** Name-based slant check. See [fontNameLooksBold]. */
fun fontNameLooksItalic(name: String): Boolean {
    val n = name.lowercase(java.util.Locale.US)
    return n.contains("italic") || n.contains("oblique")
}

/** Whether this block's original text is bold. The shared edit defaults. */
val PdfTextBlock.resolvedBold: Boolean get() = style?.isBold ?: fontNameLooksBold(fontName)

/** Whether this block's original text is italic. The shared edit defaults. */
val PdfTextBlock.resolvedItalic: Boolean get() = style?.isItalic ?: fontNameLooksItalic(fontName)

/** Returns true for Unicode combining marks (`Mn`/`Mc`/`Me`). */
fun isCombiningMarkCodePoint(cp: Int): Boolean {
    return when (Character.getType(cp)) {
        Character.NON_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        -> true
        else -> false
    }
}

/**
 * Clamps [utf16Index] to `[0, text.length]` and snaps off the middle of any UTF-16 surrogate pair.
 */
fun snapUtf16ToCodePointBoundary(text: String, utf16Index: Int, roundUp: Boolean = false): Int {
    val idx = utf16Index.coerceIn(0, text.length)
    if (idx > 0 && idx < text.length && text[idx].isLowSurrogate() && text[idx - 1].isHighSurrogate()) {
        return if (roundUp) (idx + 1).coerceAtMost(text.length) else (idx - 1).coerceAtLeast(0)
    }
    return idx
}

/**
 * Snaps [utf16Index] to a grapheme-safe UTF-16 code-unit boundary (never splitting surrogate pairs
 * or trailing combining marks).
 */
fun snapUtf16ToClusterBoundary(text: String, utf16Index: Int, roundUp: Boolean = false): Int {
    var idx = snapUtf16ToCodePointBoundary(text, utf16Index, roundUp)
    while (idx > 0 && idx < text.length && isCombiningMarkCodePoint(text.codePointAt(idx))) {
        idx = if (roundUp) {
            (idx + Character.charCount(text.codePointAt(idx))).coerceAtMost(text.length)
        } else {
            val prevCp = text.codePointBefore(idx)
            (idx - Character.charCount(prevCp)).coerceAtLeast(0)
        }
    }
    return idx
}

/** Converts an Android UTF-16 code-unit index into a Rust Unicode scalar (`char`) index. */
fun utf16ToScalarIndex(text: String, utf16Index: Int): Int {
    val safe = snapUtf16ToCodePointBoundary(text, utf16Index)
    return text.codePointCount(0, safe)
}

/** Converts a Rust Unicode scalar (`char`) index into an Android UTF-16 code-unit index. */
fun scalarToUtf16Index(text: String, scalarIndex: Int): Int {
    if (scalarIndex <= 0 || text.isEmpty()) return 0
    var utf16 = 0
    var scalars = 0
    while (utf16 < text.length && scalars < scalarIndex) {
        utf16 += Character.charCount(text.codePointAt(utf16))
        scalars++
    }
    return utf16.coerceAtMost(text.length)
}

/** Converts the half-open selection used by inline styling into Rust scalar indices. */
internal fun utf16StyleRangeToScalars(text: String, startIndex: Int, endIndex: Int): IntRange? {
    val start = startIndex.coerceIn(0, text.length)
    val end = endIndex.coerceIn(start, text.length)
    if (start == end) return null
    val scalarStart = utf16ToScalarIndex(text, snapUtf16ToClusterBoundary(text, start))
    val scalarEnd = utf16ToScalarIndex(text, snapUtf16ToClusterBoundary(text, end, roundUp = true))
    return scalarStart..scalarEnd
}

/**
 * Name of the first script or unsupported character in [text] that the editor can't edit
 * correctly yet, or null. Mirrors Rust `scene::unsupported_script_in`.
 *
 * The editor edits BMP Latin, Greek and Cyrillic only. Complex scripts (RTL, BiDi, Indic,
 * Southeast Asian, CJK, etc.), supplementary Unicode (`> U+FFFF`), surrogates, and `U+FFFD`
 * stay read-only instead of being truncated or rewritten wrongly.
 */
fun unsupportedScriptIn(text: String): String? {
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
            val cp = Character.toCodePoint(ch, text[i + 1])
            i += 2
            val supName = when {
                cp in 0x10800..0x10FFF || cp in 0x1E800..0x1E95F || cp in 0x1EE00..0x1EEFF -> "Right-to-left"
                cp in 0x11000..0x11FFF -> "Indic"
                cp in 0x20000..0x3FFFF -> "Chinese, Japanese or Korean"
                else -> "Supplementary Unicode"
            }
            return supName
        }
        if (ch.isSurrogate()) {
            return "Unsupported character"
        }
        val cp = ch.code
        i += 1
        if (cp == 0xFFFD || cp in 0xFFF0..0xFFFF) return "Unsupported character"
        if (cp < 0x0530) continue
        val name = when (cp) {
            0x061C, in 0x200E..0x200F, in 0x202A..0x202E, in 0x2066..0x2069 -> "Bidirectional"
            in 0x0800..0x086F -> "Right-to-left"
            in 0x0590..0x05FF, in 0xFB1D..0xFB4F -> "Hebrew"
            in 0x0600..0x06FF, in 0x0700..0x07FF, in 0x0870..0x08FF,
            in 0xFB50..0xFDFF, in 0xFE70..0xFEFF,
            -> "Arabic-script"
            in 0x0900..0x0DFF, in 0x1CD0..0x1CFF, in 0xA800..0xA83F,
            in 0xA880..0xA8FF,
            -> "Indic"
            in 0x0E00..0x109F, in 0x1780..0x17FF, in 0x1900..0x19DF,
            in 0x19E0..0x1C8F, in 0xAA00..0xAA5F, in 0xAA80..0xAADF,
            -> "Southeast Asian"
            in 0x1100..0x11FF, in 0x2E80..0x2FDF, in 0x3040..0x31BF,
            in 0x31F0..0x4DBF, in 0x4E00..0x9FFF, in 0xA960..0xA97F,
            in 0xAC00..0xD7FF, in 0xF900..0xFAFF, in 0xFF65..0xFFEF,
            -> "Chinese, Japanese or Korean"
            in 0x0530..0x058F -> "Armenian"
            in 0x10A0..0x10FF, in 0x1C90..0x1CBF, in 0x2D00..0x2D2F -> "Georgian"
            in 0x1200..0x139F, in 0x2D80..0x2DDF, in 0xAB00..0xAB2F -> "Ethiopic"
            in 0x13A0..0x13FF, in 0xAB70..0xABBF -> "Cherokee"
            in 0x1400..0x167F, in 0x18B0..0x18FF -> "Canadian Aboriginal"
            in 0x1680..0x16FF -> "Ogham or Runic"
            in 0x1700..0x177F -> "Philippine"
            in 0x1800..0x18AF -> "Mongolian"
            in 0x2C00..0x2C5F, in 0x2C80..0x2CFF, in 0x2D30..0x2D7F -> "Unsupported script"
            in 0xA000..0xA4CF -> "Yi"
            in 0xA4D0..0xA71F, in 0xA840..0xA87F, in 0xA900..0xA95F,
            in 0xA980..0xA9FF, in 0xAA60..0xAA7F, in 0xAAE0..0xAAFF,
            in 0xABC0..0xABFF,
            -> "Unsupported script"
            else -> null
        }
        if (name != null) return name
    }
    return null
}

/** An image placement in PDF points, with y measured from the top of the page. */
data class PdfImageBlock(
    val id: String,
    val pageIndex: Int,
    val resourceName: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    /** Zero-based occurrence of this resource name in the page content stream. */
    val occurrence: Int = 0,
)

/**
 * A native Rust-extracted vector path node on a page, with visual bounds and paint state.
 * y is measured from the top of the page (visual coordinates).
 */
data class PdfVectorBlock(
    val id: String,
    val pageIndex: Int,
    /** Visual left edge in page points (y down from page top). */
    val leftPt: Float,
    /** Visual top edge in page points (y down from page top). */
    val topPt: Float,
    /** Visual right edge in page points. */
    val rightPt: Float,
    /** Visual bottom edge in page points. */
    val bottomPt: Float,
    /** Optional fill color (ARGB), or null when the path is stroke-only. */
    val fillColorArgb: Int? = null,
    /** Optional stroke color (ARGB), or null when the path is fill-only. */
    val strokeColorArgb: Int? = null,
    val strokeWidthPt: Float = 1f,
) {
    val x: Float get() = leftPt
    val y: Float get() = topPt
    val width: Float get() = rightPt - leftPt
    val height: Float get() = bottomPt - topPt
    val bounds: RectF get() = RectF(leftPt, topPt, rightPt.coerceAtLeast(leftPt), bottomPt.coerceAtLeast(topPt))
    val boundsPt: PdfRect get() = PdfRect(leftPt, topPt, rightPt, bottomPt)
}
