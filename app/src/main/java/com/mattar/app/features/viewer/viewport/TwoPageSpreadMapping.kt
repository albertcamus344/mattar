package com.mattar.app.features.viewer.viewport

/**
 * Pure index-mapping functions between canonical 0-based PDF page indices and
 * horizontal two-page spread slots, supporting both cover-page-separate (`[0], [1,2], ...`)
 * and paired-from-start (`[0,1], [2,3], ...`) book layouts.
 */
object TwoPageSpreadMapping {
    fun spreadCountFor(pageCount: Int, coverSeparate: Boolean): Int {
        if (pageCount <= 0) return 0
        if (pageCount == 1) return 1
        return if (coverSeparate) {
            1 + (pageCount / 2)
        } else {
            (pageCount + 1) / 2
        }
    }

    fun spreadPagesFor(spreadIndex: Int, pageCount: Int, coverSeparate: Boolean): Pair<Int, Int?> {
        if (pageCount <= 0) return 0 to null
        val spreadCount = spreadCountFor(pageCount, coverSeparate)
        val clampedSpread = spreadIndex.coerceIn(0, spreadCount - 1)
        return if (coverSeparate) {
            if (clampedSpread == 0) {
                0 to null
            } else {
                val left = 2 * clampedSpread - 1
                val right = (left + 1).takeIf { it < pageCount }
                left to right
            }
        } else {
            val left = 2 * clampedSpread
            val right = (left + 1).takeIf { it < pageCount }
            left to right
        }
    }

    fun spreadIndexForPage(pageIndex: Int, pageCount: Int, coverSeparate: Boolean): Int {
        if (pageCount <= 1) return 0
        val clampedPage = pageIndex.coerceIn(0, pageCount - 1)
        return if (coverSeparate) {
            if (clampedPage == 0) 0 else (clampedPage + 1) / 2
        } else {
            clampedPage / 2
        }
    }

    fun canonicalPageForSpread(spreadIndex: Int, pageCount: Int, coverSeparate: Boolean): Int {
        if (pageCount <= 0) return 0
        return spreadPagesFor(spreadIndex, pageCount, coverSeparate).first
    }
}
