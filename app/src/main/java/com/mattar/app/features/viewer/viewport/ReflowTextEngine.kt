package com.mattar.app.features.viewer.viewport

import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfViewLayoutMode
import kotlin.math.abs

enum class ReflowParagraphKind {
    HEADING,
    BODY,
}

data class ReflowParagraph(
    val text: String,
    val kind: ReflowParagraphKind = ReflowParagraphKind.BODY,
)

data class ReflowPageContent(
    val pageIndex: Int,
    val paragraphs: List<ReflowParagraph>,
    val isScannedFallback: Boolean,
)

sealed interface ReflowPageLoadState {
    data object Loading : ReflowPageLoadState

    data class Ready(val content: ReflowPageContent) : ReflowPageLoadState

    data class ImageOnly(val content: ReflowPageContent) : ReflowPageLoadState

    data class Error(val message: String? = null) : ReflowPageLoadState
}

internal fun ReflowPageContent.toLoadState(): ReflowPageLoadState = if (isScannedFallback) {
    ReflowPageLoadState.ImageOnly(this)
} else {
    ReflowPageLoadState.Ready(this)
}

/**
 * Bounded LRU cache for lazily extracted reflow page content.
 */
class ReflowPageCache(
    private val maxPages: Int = DEFAULT_MAX_PAGES,
) {
    private val entries = object : LinkedHashMap<Int, ReflowPageContent>(maxPages, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ReflowPageContent>?): Boolean =
            size > maxPages
    }

    @Synchronized
    fun get(pageIndex: Int): ReflowPageContent? = entries[pageIndex]

    @Synchronized
    fun put(pageIndex: Int, content: ReflowPageContent) {
        entries[pageIndex] = content
    }

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun clear() {
        entries.clear()
    }

    companion object {
        const val DEFAULT_MAX_PAGES = 24
    }
}

/**
 * Resolves the active [PdfViewLayoutMode] when transitioning between editor modes.
 * Entering Edit, Annotate, Sign, or Organize mode automatically exits [PdfViewLayoutMode.REFLOW]
 * back to the last fixed layout mode so coordinate-based editing overlays remain accurate.
 */
fun resolveLayoutModeForEditorMode(
    currentLayout: PdfViewLayoutMode,
    lastFixedLayout: PdfViewLayoutMode,
    editorMode: EditorMode,
): PdfViewLayoutMode {
    if (editorMode != EditorMode.Read && currentLayout == PdfViewLayoutMode.REFLOW) {
        return if (lastFixedLayout.isFixedLayout) lastFixedLayout else PdfViewLayoutMode.CONTINUOUS_VERTICAL
    }
    return currentLayout
}

/**
 * Joins extracted lines within a text block, de-hyphenating soft or line-break hyphens
 * (e.g., `"docu-"` + `"ment"` -> `"document"`) while preserving normal spaces and explicit hyphens.
 */
fun joinAndDehyphenateLines(lines: List<String>): String {
    val cleaned = lines.map { it.trim() }.filter { it.isNotEmpty() }
    if (cleaned.isEmpty()) return ""
    val sb = StringBuilder(cleaned.first())
    for (i in 1 until cleaned.size) {
        val next = cleaned[i]
        val current = sb.toString()
        val shouldDehyphenate = shouldJoinHyphenatedBreak(current, next)
        if (shouldDehyphenate) {
            sb.setLength(sb.length - 1)
            sb.append(next)
        } else {
            if (sb.isNotEmpty() && !sb.last().isWhitespace()) {
                sb.append(' ')
            }
            sb.append(next)
        }
    }
    return sb.toString().replace(MULTI_SPACE_REGEX, " ").trim()
}

private fun shouldJoinHyphenatedBreak(previous: String, next: String): Boolean {
    if (previous.length < 2 || next.isEmpty()) return false
    val lastChar = previous.last()
    if (lastChar != '-' && lastChar != '\u00AD') return false
    val beforeHyphen = previous[previous.length - 2]
    val firstNext = next.first()
    return beforeHyphen.isLetter() && firstNext.isLowerCase()
}

/**
 * Orders extracted [PdfTextBlock]s in multi-column reading order (headers -> left column ->
 * right column -> footers), joins & de-hyphenates lines, and classifies headings vs body text.
 * Returns [ReflowPageContent.isScannedFallback] = true when the page has no extractable text.
 */
fun buildReflowPageContent(
    pageIndex: Int,
    blocks: List<PdfTextBlock>,
    pageWidthPt: Float = 612f,
): ReflowPageContent {
    val nonBlank = blocks.filter { block ->
        val raw = if (block.lines.isNotEmpty()) {
            block.lines.joinToString("") { it.text }
        } else {
            block.text
        }
        raw.isNotBlank()
    }
    if (nonBlank.isEmpty()) {
        return ReflowPageContent(
            pageIndex = pageIndex,
            paragraphs = emptyList(),
            isScannedFallback = true,
        )
    }

    val ordered = orderBlocksForReading(nonBlank, pageWidthPt.coerceAtLeast(100f))
    val fontSizes = ordered.map { it.fontSize }.filter { it > 0f }.sorted()
    val medianFontSize = if (fontSizes.isEmpty()) 12f else fontSizes[fontSizes.size / 2]

    val paragraphs = mutableListOf<ReflowParagraph>()
    for (block in ordered) {
        val rawLines = if (block.lines.isNotEmpty()) {
            block.lines.map { it.text }
        } else {
            block.text.lines()
        }
        val text = joinAndDehyphenateLines(rawLines)
        if (text.isEmpty()) continue
        val isHeading = isHeadingBlock(block, text, medianFontSize)
        paragraphs.add(
            ReflowParagraph(
                text = text,
                kind = if (isHeading) ReflowParagraphKind.HEADING else ReflowParagraphKind.BODY,
            ),
        )
    }

    return ReflowPageContent(
        pageIndex = pageIndex,
        paragraphs = paragraphs,
        isScannedFallback = paragraphs.isEmpty(),
    )
}

private fun isHeadingBlock(
    block: PdfTextBlock,
    text: String,
    medianFontSize: Float,
): Boolean {
    val tag = block.structureTag?.uppercase().orEmpty()
    if (tag == "H" || (tag.startsWith("H") && tag.length == 2 && tag[1].isDigit())) {
        return true
    }
    if (text.length > 160) return false
    val significantlyLarger = block.fontSize >= medianFontSize * 1.24f
    val isBoldLarger = (block.style?.isBold == true || block.fontName.contains("Bold", ignoreCase = true)) &&
        block.fontSize >= medianFontSize * 1.1f &&
        text.length <= 90
    return significantlyLarger || isBoldLarger
}

/**
 * Groups blocks into multi-column reading order when a clear two-column gutter exists,
 * preserving full-width headers above the columns and full-width footers below them.
 */
internal fun orderBlocksForReading(
    blocks: List<PdfTextBlock>,
    pageWidthPt: Float,
): List<PdfTextBlock> {
    if (blocks.size <= 1) return blocks

    val midX = pageWidthPt * 0.5f
    val gutterHalfWidth = pageWidthPt * 0.04f
    val leftColumn = mutableListOf<PdfTextBlock>()
    val rightColumn = mutableListOf<PdfTextBlock>()
    val spanning = mutableListOf<PdfTextBlock>()

    for (b in blocks) {
        val rightEdge = b.x + b.width
        when {
            rightEdge <= midX + gutterHalfWidth && b.width < pageWidthPt * 0.55f -> leftColumn.add(b)
            b.x >= midX - gutterHalfWidth && b.width < pageWidthPt * 0.55f -> rightColumn.add(b)
            else -> spanning.add(b)
        }
    }

    // Confirm genuine multi-column layout: both sides have blocks that overlap vertically.
    val hasVerticalOverlap = leftColumn.isNotEmpty() && rightColumn.isNotEmpty() &&
        leftColumn.any { left ->
            val leftTop = left.y
            val leftBottom = left.y + left.height.coerceAtLeast(left.fontSize)
            rightColumn.any { right ->
                val rightTop = right.y
                val rightBottom = right.y + right.height.coerceAtLeast(right.fontSize)
                leftTop < rightBottom && rightTop < leftBottom
            }
        }

    val topToBottomComparator = Comparator<PdfTextBlock> { a, b ->
        val dy = a.y - b.y
        if (abs(dy) > 3f) dy.compareTo(0f) else a.x.compareTo(b.x)
    }

    if (!hasVerticalOverlap) {
        return blocks.sortedWith(topToBottomComparator)
    }

    val columnsTopY = minOf(leftColumn.minOf { it.y }, rightColumn.minOf { it.y })
    val columnsBottomY = maxOf(
        leftColumn.maxOf { it.y + it.height },
        rightColumn.maxOf { it.y + it.height },
    )
    val headers = spanning.filter { it.y + it.height <= columnsTopY + 8f }.sortedWith(topToBottomComparator)
    val footers = spanning.filter { it.y >= columnsBottomY - 8f }.sortedWith(topToBottomComparator)
    val middleSpanning = spanning.filter { it !in headers && it !in footers }.sortedWith(topToBottomComparator)

    return buildList(blocks.size) {
        addAll(headers)
        addAll(leftColumn.sortedWith(topToBottomComparator))
        addAll(rightColumn.sortedWith(topToBottomComparator))
        addAll(middleSpanning)
        addAll(footers)
    }
}

private val MULTI_SPACE_REGEX = Regex("\\s{2,}")
