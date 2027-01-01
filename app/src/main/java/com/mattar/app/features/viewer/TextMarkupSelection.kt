package com.mattar.app.features.viewer

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.mattar.app.features.viewer.editor.wordRangeAt
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextLine
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Resolved per-line visual span in PDF page points for selective text markup annotations. */
data class SelectiveMarkupSpan(
    val pageIndex: Int,
    val rectPt: RectF,
    val baselinePt: Float,
    val fontSizePt: Float,
)

/** Resolved visual spans plus plain selected text for Read-mode text selection and markup. */
data class SelectiveTextSelectionResult(
    val spans: List<SelectiveMarkupSpan>,
    val selectedText: String,
) {
    val isEmpty: Boolean get() = spans.isEmpty() || selectedText.isBlank()
}

internal data class IndexedTextLine(
    val block: PdfTextBlock,
    val line: PdfTextLine,
)

/**
 * Snaps a single tap / long-press point [pt] to the enclosing word in [blocks].
 */
internal fun computeWordSelectionAt(
    blocks: List<PdfTextBlock>,
    pt: Offset,
): SelectiveTextSelectionResult {
    if (blocks.isEmpty()) return SelectiveTextSelectionResult(emptyList(), "")
    val allLines = flattenLines(blocks)
    if (allLines.isEmpty()) return SelectiveTextSelectionResult(emptyList(), "")
    val item = findNearestLine(allLines, pt) ?: return SelectiveTextSelectionResult(emptyList(), "")
    val line = item.line
    val b = line.bounds
    if (pt.y < b.top - 10f || pt.y > b.bottom + 10f || pt.x < b.left - 12f || pt.x > b.right + 12f) {
        return SelectiveTextSelectionResult(emptyList(), "")
    }
    val text = line.text
    if (text.isBlank()) return SelectiveTextSelectionResult(emptyList(), "")

    val charIndex = resolveCharIndexAtX(line, pt.x).coerceIn(0, text.length - 1)
    val (wordStart, wordEnd) = wordRangeAt(text, charIndex)
    val safeStart = wordStart.coerceIn(0, text.length)
    val safeEnd = wordEnd.coerceIn(safeStart, text.length)
    val word = text.substring(safeStart, safeEnd).trim()
    if (word.isEmpty()) return SelectiveTextSelectionResult(emptyList(), "")

    val (left, right) = charRangeToXBounds(line, safeStart, safeEnd)
        ?: return SelectiveTextSelectionResult(emptyList(), "")
    return SelectiveTextSelectionResult(
        spans = listOf(toSpan(item.block.pageIndex, line, left, right)),
        selectedText = word,
    )
}

/**
 * Computes exact character-snapped single- or multi-line spans AND the extracted plain text
 * from a drag gesture ([startPt] to [endPt]) over [blocks].
 */
internal fun computeSelectiveTextSelection(
    blocks: List<PdfTextBlock>,
    startPt: Offset,
    endPt: Offset,
): SelectiveTextSelectionResult {
    if (blocks.isEmpty()) return SelectiveTextSelectionResult(emptyList(), "")
    if (hypot(endPt.x - startPt.x, endPt.y - startPt.y) < 3.5f) {
        return SelectiveTextSelectionResult(emptyList(), "")
    }
    return computeSelectiveTextSelection(buildTextMarkupLineIndex(blocks), startPt, endPt)
}

/**
 * Indexed overload of [computeSelectiveTextSelection] that avoids per-drag-event flattening,
 * sorting, and reverse line lookups.
 */
internal fun computeSelectiveTextSelection(
    index: TextMarkupLineIndex,
    startPt: Offset,
    endPt: Offset,
): SelectiveTextSelectionResult {
    if (index.isEmpty) return SelectiveTextSelectionResult(emptyList(), "")
    if (hypot(endPt.x - startPt.x, endPt.y - startPt.y) < 3.5f) {
        return SelectiveTextSelectionResult(emptyList(), "")
    }
    val spans = ArrayList<SelectiveMarkupSpan>()
    val linesText = ArrayList<String>()
    forEachSelectiveMarkupSpan(index, startPt, endPt) { line, span ->
        spans += span
        val extracted = extractTextInXRange(line, span.rectPt.left, span.rectPt.right)
        if (extracted.isNotEmpty()) {
            linesText += extracted
        }
    }
    if (spans.isEmpty()) return SelectiveTextSelectionResult(emptyList(), "")
    return SelectiveTextSelectionResult(
        spans = spans,
        selectedText = linesText.joinToString("\n").trim(),
    )
}

private fun resolveCharIndexAtX(line: PdfTextLine, x: Float): Int {
    val len = line.text.length.coerceAtLeast(1)
    val bLeft = line.bounds.left
    val bRight = line.bounds.right
    val charW = (bRight - bLeft).coerceAtLeast(1f) / len
    return ((x - bLeft) / charW).toInt().coerceIn(0, len - 1)
}

private fun charRangeToXBounds(line: PdfTextLine, startIdx: Int, endIdx: Int): Pair<Float, Float>? {
    if (endIdx <= startIdx) return null
    val len = line.text.length.coerceAtLeast(1)
    val bLeft = line.bounds.left
    val bRight = line.bounds.right
    val charW = (bRight - bLeft).coerceAtLeast(1f) / len
    val l = bLeft + startIdx * charW
    val r = bLeft + endIdx * charW
    return if (r - l >= 1.5f) l to r else null
}

private fun extractTextInXRange(line: PdfTextLine, minX: Float, maxX: Float): String {
    val text = line.text
    val len = text.length
    if (len == 0) return ""
    val bLeft = line.bounds.left
    val bRight = line.bounds.right
    val charW = (bRight - bLeft).coerceAtLeast(1f) / len
    val startIdx = floor(((minX.coerceIn(bLeft, bRight) - bLeft) / charW) + 0.25f).toInt().coerceIn(0, len - 1)
    val endIdx = ceil(((maxX.coerceIn(bLeft, bRight) - bLeft) / charW) - 0.25f).toInt().coerceIn(startIdx + 1, len)
    return text.substring(startIdx, endIdx).trim()
}

/**
 * Pre-flattened and pre-sorted line index for fast selective text markup queries during drags.
 * Lines are sorted once by `(baselinePt, bounds.left)`.
 */
internal class TextMarkupLineIndex internal constructor(
    internal val sortedLines: List<IndexedTextLine>,
) {
    val isEmpty: Boolean get() = sortedLines.isEmpty()
}

internal fun buildTextMarkupLineIndex(blocks: List<PdfTextBlock>): TextMarkupLineIndex {
    if (blocks.isEmpty()) return TextMarkupLineIndex(emptyList())
    val flattened = flattenLines(blocks)
    if (flattened.size > 1) {
        flattened.sortWith(compareBy<IndexedTextLine> { it.line.baselinePt }.thenBy { it.line.bounds.left })
    }
    return TextMarkupLineIndex(flattened)
}

/**
 * Computes exact character-snapped single- or multi-line markup rectangles in visual PDF points
 * from a user drag gesture ([startPt] to [endPt]) over [blocks].
 *
 * Returns an empty list for stationary taps (so clicking an annotation tool never accidentally
 * marks up an entire line) or drags that do not intersect any characters.
 */
internal fun computeSelectiveTextMarkupRects(
    blocks: List<PdfTextBlock>,
    startPt: Offset,
    endPt: Offset,
): List<SelectiveMarkupSpan> {
    if (blocks.isEmpty()) return emptyList()
    if (hypot(endPt.x - startPt.x, endPt.y - startPt.y) < 3.5f) return emptyList()
    return computeSelectiveTextMarkupRects(buildTextMarkupLineIndex(blocks), startPt, endPt)
}

internal fun computeSelectiveTextMarkupRects(
    index: TextMarkupLineIndex,
    startPt: Offset,
    endPt: Offset,
): List<SelectiveMarkupSpan> {
    if (index.isEmpty) return emptyList()
    if (hypot(endPt.x - startPt.x, endPt.y - startPt.y) < 3.5f) return emptyList()
    val spans = ArrayList<SelectiveMarkupSpan>()
    forEachSelectiveMarkupSpan(index, startPt, endPt) { _, span ->
        spans += span
    }
    return spans
}

private inline fun forEachSelectiveMarkupSpan(
    index: TextMarkupLineIndex,
    startPt: Offset,
    endPt: Offset,
    onSpan: (PdfTextLine, SelectiveMarkupSpan) -> Unit,
) {
    if (index.isEmpty) return
    if (hypot(endPt.x - startPt.x, endPt.y - startPt.y) < 3.5f) return

    val allLines = index.sortedLines
    val startItem = findNearestLine(allLines, startPt)
    val endItem = findNearestLine(allLines, endPt)
    val singleAnchor = startItem ?: endItem ?: return
    if (startItem == null || endItem == null || startItem.line === endItem.line) {
        val minX = min(startPt.x, endPt.x)
        val maxX = max(startPt.x, endPt.x)
        if (maxX - minX < 2f) return
        val snapped = snapLineRange(singleAnchor.line, minX, maxX) ?: return
        onSpan(singleAnchor.line, toSpan(singleAnchor.block.pageIndex, singleAnchor.line, snapped.first, snapped.second))
        return
    }

    val baselineDelta = abs(startItem.line.baselinePt - endItem.line.baselinePt)
    val minFontSize = min(startItem.line.fontSizePt, endItem.line.fontSizePt).coerceAtLeast(6f)
    if (baselineDelta < minFontSize * 0.5f) {
        val minX = min(startPt.x, endPt.x)
        val maxX = max(startPt.x, endPt.x)
        if (maxX - minX < 2f) return
        val bandY = (startItem.line.baselinePt + endItem.line.baselinePt) / 2f
        val bandHalf = minFontSize * 0.55f
        val lo = lowerBoundBaseline(allLines, bandY - bandHalf)
        val bandItems = ArrayList<IndexedTextLine>(4)
        var i = lo
        val maxBandY = bandY + bandHalf
        while (i < allLines.size) {
            val item = allLines[i]
            val baseline = item.line.baselinePt
            if (baseline > maxBandY) break
            if (abs(baseline - bandY) < bandHalf) {
                bandItems.add(item)
            }
            i++
        }
        if (bandItems.isEmpty()) return
        if (bandItems.size > 1) {
            bandItems.sortBy { it.line.bounds.left }
        }
        for (j in 0 until bandItems.size) {
            val item = bandItems[j]
            val snapped = snapLineRange(item.line, minX, maxX) ?: continue
            onSpan(item.line, toSpan(item.block.pageIndex, item.line, snapped.first, snapped.second))
        }
        return
    }

    val startBeforeEnd = startItem.line.baselinePt < endItem.line.baselinePt
    val topItem = if (startBeforeEnd) startItem else endItem
    val topX = if (startBeforeEnd) startPt.x else endPt.x
    val botItem = if (startBeforeEnd) endItem else startItem
    val botX = if (startBeforeEnd) endPt.x else startPt.x

    val sameBlock = topItem.block.id == botItem.block.id
    val colMinX = min(topItem.block.x, botItem.block.x) - 18f
    val colMaxX = max(topItem.block.x + topItem.block.width, botItem.block.x + botItem.block.width) + 18f
    val minY = topItem.line.baselinePt - 2f
    val maxY = botItem.line.baselinePt + 2f

    val startIdx = lowerBoundBaseline(allLines, minY)
    var i = startIdx
    while (i < allLines.size) {
        val item = allLines[i]
        val line = item.line
        if (line.baselinePt > maxY) break
        i++

        val matches = if (sameBlock) {
            item.block.id == topItem.block.id
        } else {
            line.bounds.right >= colMinX && line.bounds.left <= colMaxX
        }
        if (!matches) continue

        val fullLeft = lineStartLeft(line)
        val fullRight = lineEndRight(line)
        if (fullRight - fullLeft < 1f) continue

        val range = when {
            line === topItem.line -> snapStartX(line, topX)?.let { it to fullRight }
            line === botItem.line -> snapEndX(line, botX)?.let { fullLeft to it }
            else -> fullLeft to fullRight
        } ?: continue

        if (range.second - range.first >= 2f) {
            onSpan(line, toSpan(item.block.pageIndex, line, range.first, range.second))
        }
    }
}

private fun lowerBoundBaseline(lines: List<IndexedTextLine>, targetBaseline: Float): Int {
    var lo = 0
    var hi = lines.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (lines[mid].line.baselinePt < targetBaseline) {
            lo = mid + 1
        } else {
            hi = mid
        }
    }
    return lo
}

private fun flattenLines(blocks: List<PdfTextBlock>): MutableList<IndexedTextLine> {
    val result = ArrayList<IndexedTextLine>(blocks.size * 2)
    for (block in blocks) {
        if (block.lines.isNotEmpty()) {
            for (line in block.lines) {
                if (!line.text.isBlank() && line.bounds.width() > 0.5f && line.bounds.height() > 0.5f) {
                    result += IndexedTextLine(block = block, line = line)
                }
            }
        } else if (!block.text.isBlank() && block.width > 0.5f && block.height > 0.5f) {
            result += IndexedTextLine(
                block = block,
                line = PdfTextLine(
                    lineIndex = 0,
                    text = block.text,
                    bounds = RectF(block.x, block.y, block.x + block.width, block.y + block.height),
                    baselinePt = block.baseline,
                    fontSizePt = block.fontSize.coerceAtLeast(6f),
                ),
            )
        }
    }
    return result
}

private fun findNearestLine(lines: List<IndexedTextLine>, pt: Offset): IndexedTextLine? {
    var bestHoriz: IndexedTextLine? = null
    var bestHorizScore = Float.POSITIVE_INFINITY
    var bestVert: IndexedTextLine? = null
    var bestVertScore = Float.POSITIVE_INFINITY
    var bestFallback: IndexedTextLine? = null
    var bestFallbackDist = 42f

    for (i in 0 until lines.size) {
        val item = lines[i]
        val b = item.line.bounds
        val inVerticalBand = pt.y >= b.top - 6f && pt.y <= b.bottom + 6f
        if (inVerticalBand) {
            if (pt.x >= b.left - 14f && pt.x <= b.right + 14f) {
                val score = abs(pt.y - b.centerY())
                if (bestHoriz == null || score < bestHorizScore) {
                    bestHorizScore = score
                    bestHoriz = item
                }
            } else if (bestHoriz == null) {
                val dx = when {
                    pt.x < b.left -> b.left - pt.x
                    pt.x > b.right -> pt.x - b.right
                    else -> 0f
                }
                if (bestVert == null || dx < bestVertScore) {
                    bestVertScore = dx
                    bestVert = item
                }
            }
        } else if (bestHoriz == null && bestVert == null) {
            val dx = when {
                pt.x < b.left -> b.left - pt.x
                pt.x > b.right -> pt.x - b.right
                else -> 0f
            }
            val dy = when {
                pt.y < b.top -> b.top - pt.y
                pt.y > b.bottom -> pt.y - b.bottom
                else -> 0f
            }
            val dist = hypot(dx, dy)
            if (dist < bestFallbackDist) {
                bestFallbackDist = dist
                bestFallback = item
            }
        }
    }
    return bestHoriz ?: bestVert ?: bestFallback
}

private fun lineStartLeft(line: PdfTextLine): Float = line.bounds.left

private fun lineEndRight(line: PdfTextLine): Float = line.bounds.right

private fun snapLineRange(line: PdfTextLine, minX: Float, maxX: Float): Pair<Float, Float>? {
    val bLeft = line.bounds.left
    val bRight = line.bounds.right
    if (maxX <= bLeft || minX >= bRight) return null
    val len = line.text.length.coerceAtLeast(1)
    val charW = (bRight - bLeft).coerceAtLeast(1f) / len
    val clampedMin = minX.coerceIn(bLeft, bRight)
    val clampedMax = maxX.coerceIn(clampedMin, bRight)
    var startIdx = floor(((clampedMin - bLeft) / charW) + 0.35f).toInt().coerceIn(0, len - 1)
    var endIdx = ceil(((clampedMax - bLeft) / charW) - 0.35f).toInt().coerceIn(0, len)
    if (endIdx <= startIdx) {
        if (clampedMax - clampedMin >= charW * 0.3f) {
            startIdx = ((clampedMin - bLeft) / charW).toInt().coerceIn(0, len - 1)
            endIdx = (startIdx + 1).coerceAtMost(len)
        } else {
            return null
        }
    }
    return (bLeft + startIdx * charW) to (bLeft + endIdx * charW)
}

private fun snapStartX(line: PdfTextLine, targetX: Float): Float? {
    val bLeft = line.bounds.left
    val bRight = line.bounds.right
    if (targetX >= bRight) return null
    val len = line.text.length.coerceAtLeast(1)
    val charW = (bRight - bLeft).coerceAtLeast(1f) / len
    val idx = floor(((targetX.coerceIn(bLeft, bRight) - bLeft) / charW) + 0.35f).toInt().coerceIn(0, len - 1)
    return bLeft + idx * charW
}

private fun snapEndX(line: PdfTextLine, targetX: Float): Float? {
    val bLeft = line.bounds.left
    val bRight = line.bounds.right
    if (targetX <= bLeft) return null
    val len = line.text.length.coerceAtLeast(1)
    val charW = (bRight - bLeft).coerceAtLeast(1f) / len
    val idx = ceil(((targetX.coerceIn(bLeft, bRight) - bLeft) / charW) - 0.35f).toInt().coerceIn(1, len)
    return bLeft + idx * charW
}

private fun toSpan(pageIndex: Int, line: PdfTextLine, left: Float, right: Float): SelectiveMarkupSpan =
    SelectiveMarkupSpan(
        pageIndex = pageIndex,
        rectPt = RectF(left, line.bounds.top, right, line.bounds.bottom),
        baselinePt = line.baselinePt,
        fontSizePt = line.fontSizePt,
    )
