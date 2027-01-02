package com.mattar.app.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import java.util.LinkedHashMap

/**
 * Cache key for per-page non-destructive auto margin-trim detection results.
 */
data class PageMarginTrimCacheKey(
    val docId: String,
    val docVersion: Int,
    val pageIndex: Int,
    val paddingPercent: Int,
)

/**
 * Bounded, thread-safe LRU cache for detected normalized content bounds per page.
 */
class PageMarginTrimCache(
    private val maxEntries: Int = 128,
) {
    private val map = LinkedHashMap<PageMarginTrimCacheKey, RectF>(64, 0.75f, true)

    @Synchronized
    fun get(key: PageMarginTrimCacheKey): RectF? {
        return map[key]?.let { RectF(it) }
    }

    @Synchronized
    fun put(key: PageMarginTrimCacheKey, bounds: RectF) {
        map[key] = RectF(bounds)
        while (map.size > maxEntries) {
            val eldestKey = map.entries.firstOrNull()?.key ?: break
            map.remove(eldestKey)
        }
    }

    @Synchronized
    fun evictDocument(docId: String) {
        val it = map.entries.iterator()
        while (it.hasNext()) {
            if (it.next().key.docId == docId) {
                it.remove()
            }
        }
    }

    @Synchronized
    fun clear() {
        map.clear()
    }
}

/**
 * Offline low-resolution content bounding-box detector for non-destructive margin trimming.
 *
 * Inspects an un-tinted Day-mode rendered page bitmap and returns a normalized `[0..1]` [RectF]
 * tightly enclosing visible page ink/content plus a configurable safety padding.
 *
 * Falls back to the full page `RectF(0f, 0f, 1f, 1f)` when:
 * - the bitmap is empty or too small,
 * - the page has a dark background (e.g., dark-themed slides),
 * - the page is blank / near-blank,
 * - the detected content box is too tiny (e.g., isolated page number), or
 * - the trim savings are negligible (full-bleed content).
 */
object MarginTrimDetector {
    private val FULL_PAGE = RectF(0f, 0f, 1f, 1f)
    private const val MIN_BITMAP_DIM = 8
    private const val MIN_LIGHT_BACKGROUND_LUMA = 0.50f
    private const val LUMA_DELTA_THRESHOLD = 0.08f
    private const val COLOR_CHANNEL_DELTA_THRESHOLD = 24
    private const val MIN_SAVINGS_FRACTION = 0.06f
    private const val MIN_CONTENT_SPAN = 0.12f

    fun detectNormalizedContentBounds(
        bitmap: Bitmap,
        paddingFraction: Float = 0.02f,
    ): RectF {
        val width = bitmap.width
        val height = bitmap.height
        if (width < MIN_BITMAP_DIM || height < MIN_BITMAP_DIM) return RectF(FULL_PAGE)

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        // Sample border pixels (top/bottom rows and left/right columns) to estimate page background.
        var bgR = 0L
        var bgG = 0L
        var bgB = 0L
        var bgCount = 0
        for (x in 0 until width) {
            val topPx = pixels[x]
            bgR += Color.red(topPx)
            bgG += Color.green(topPx)
            bgB += Color.blue(topPx)
            bgCount++

            val botPx = pixels[(height - 1) * width + x]
            bgR += Color.red(botPx)
            bgG += Color.green(botPx)
            bgB += Color.blue(botPx)
            bgCount++
        }
        for (y in 1 until height - 1) {
            val leftPx = pixels[y * width]
            bgR += Color.red(leftPx)
            bgG += Color.green(leftPx)
            bgB += Color.blue(leftPx)
            bgCount++

            val rightPx = pixels[y * width + (width - 1)]
            bgR += Color.red(rightPx)
            bgG += Color.green(rightPx)
            bgB += Color.blue(rightPx)
            bgCount++
        }
        if (bgCount == 0) return RectF(FULL_PAGE)

        val avgBgR = (bgR / bgCount).toInt()
        val avgBgG = (bgG / bgCount).toInt()
        val avgBgB = (bgB / bgCount).toInt()
        val avgBgLuma = relativeLuma(avgBgR, avgBgG, avgBgB)

        // Dark-background pages (e.g., dark slides) should not be auto-cropped.
        if (avgBgLuma < MIN_LIGHT_BACKGROUND_LUMA) {
            return RectF(FULL_PAGE)
        }

        val lumaThreshold = (avgBgLuma - LUMA_DELTA_THRESHOLD).coerceAtLeast(0f)
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        var contentPixelCount = 0

        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val px = pixels[rowOffset + x]
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                val luma = relativeLuma(r, g, b)
                val maxDiff = maxOf(
                    kotlin.math.abs(r - avgBgR),
                    kotlin.math.abs(g - avgBgG),
                    kotlin.math.abs(b - avgBgB),
                )
                if (luma < lumaThreshold || maxDiff > COLOR_CHANNEL_DELTA_THRESHOLD) {
                    contentPixelCount++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        // Blank or near-blank page (noise guard).
        val minRequiredPixels = ((width * height) * 0.0005f).toInt().coerceAtLeast(2)
        if (contentPixelCount < minRequiredPixels || maxX < minX || maxY < minY) {
            return RectF(FULL_PAGE)
        }

        val pad = paddingFraction.coerceIn(0f, 0.10f)
        val normLeft = ((minX.toFloat() / width) - pad).coerceIn(0f, 0.9f)
        val normTop = ((minY.toFloat() / height) - pad).coerceIn(0f, 0.9f)
        val normRight = (((maxX + 1).toFloat() / width) + pad).coerceIn(normLeft + 0.05f, 1f)
        val normBottom = (((maxY + 1).toFloat() / height) + pad).coerceIn(normTop + 0.05f, 1f)

        val contentW = normRight - normLeft
        val contentH = normBottom - normTop
        if (contentW < MIN_CONTENT_SPAN && contentH < MIN_CONTENT_SPAN) {
            return RectF(FULL_PAGE)
        }

        val horizontalSavings = normLeft + (1f - normRight)
        val verticalSavings = normTop + (1f - normBottom)
        if (horizontalSavings < MIN_SAVINGS_FRACTION && verticalSavings < MIN_SAVINGS_FRACTION) {
            return RectF(FULL_PAGE)
        }

        return RectF(normLeft, normTop, normRight, normBottom)
    }

    private fun relativeLuma(r: Int, g: Int, b: Int): Float {
        return (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
    }
}
