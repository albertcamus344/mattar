package com.mattar.app.pdf

import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Pure-Kotlin helper that computes bounded PDFBox [com.tom_roush.pdfbox.rendering.PDFRenderer]
 * render scales so untrusted PDFs with oversized `/MediaBox` or extreme aspect ratios cannot
 * trigger unbounded `ARGB_8888` bitmap allocations (CWE-770).
 */
object PdfBoxRenderBounds {
    const val OCR_MAX_WIDTH: Int = 4096
    const val OCR_MAX_HEIGHT: Int = 4096
    const val OCR_MAX_PIXELS: Long = 12_000_000L // ~48 MB ARGB_8888 (preserves 216 DPI on US Letter/A4)

    const val EXPORT_MAX_WIDTH: Int = 4096
    const val EXPORT_MAX_HEIGHT: Int = 4096
    const val EXPORT_MAX_PIXELS: Long = 16_000_000L // ~64 MB ARGB_8888 (preserves 150-300 DPI on standard pages)

    /**
     * Computes a safe render scale for a page of dimensions [pageWidthPt] x [pageHeightPt] (in PDF points)
     * with [rotationDegrees] clockwise rotation, clamped to [requestedScale] and bounded by
     * [maxWidthPx], [maxHeightPx], and [maxPixels].
     *
     * Returns `null` if any input dimension, scale, or limit is non-positive or non-finite.
     */
    fun computeSafeScale(
        pageWidthPt: Float,
        pageHeightPt: Float,
        rotationDegrees: Int,
        requestedScale: Float,
        maxWidthPx: Int,
        maxHeightPx: Int,
        maxPixels: Long,
    ): Float? {
        if (!pageWidthPt.isFinite() || !pageHeightPt.isFinite() || !requestedScale.isFinite()) {
            return null
        }
        if (pageWidthPt <= 0f || pageHeightPt <= 0f || requestedScale <= 0f) {
            return null
        }
        if (maxWidthPx <= 0 || maxHeightPx <= 0 || maxPixels <= 0L) {
            return null
        }

        val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
        val isQuarterTurn = normalizedRotation == 90 || normalizedRotation == 270
        val visualW = (if (isQuarterTurn) pageHeightPt else pageWidthPt).toDouble()
        val visualH = (if (isQuarterTurn) pageWidthPt else pageHeightPt).toDouble()

        val area = visualW * visualH
        if (!area.isFinite() || area <= 0.0) {
            return null
        }

        val maxScaleByWidth = maxWidthPx.toDouble() / visualW
        val maxScaleByHeight = maxHeightPx.toDouble() / visualH
        val maxScaleByPixels = sqrt(maxPixels.toDouble() / area)

        var scale = minOf(
            requestedScale.toDouble(),
            maxScaleByWidth,
            maxScaleByHeight,
            maxScaleByPixels,
        ).toFloat()

        if (!scale.isFinite() || scale <= 0f) {
            return null
        }

        // Guard against Float/rounding pushing rendered pixel dimensions slightly past the cap.
        var iterations = 0
        while (iterations < 8) {
            val wPx = max(1L, (visualW * scale.toDouble()).roundToLong())
            val hPx = max(1L, (visualH * scale.toDouble()).roundToLong())
            val withinDims = wPx <= maxWidthPx.toLong() && hPx <= maxHeightPx.toLong()
            val withinPixels = wPx <= maxPixels / hPx
            if (withinDims && withinPixels) {
                return scale
            }
            val shrinkRatio = minOf(
                if (wPx > maxWidthPx.toLong()) (maxWidthPx.toDouble() - 0.5) / (visualW * scale.toDouble()) else 1.0,
                if (hPx > maxHeightPx.toLong()) (maxHeightPx.toDouble() - 0.5) / (visualH * scale.toDouble()) else 1.0,
                if (!withinPixels) sqrt(maxPixels.toDouble() / (wPx.toDouble() * hPx.toDouble())) else 1.0,
            ).coerceAtMost(0.9999)
            val nextScale = Math.nextDown((scale.toDouble() * shrinkRatio).toFloat())
            if (!nextScale.isFinite() || nextScale <= 0f || nextScale >= scale) {
                return null
            }
            scale = nextScale
            iterations++
        }

        val finalW = max(1L, (visualW * scale.toDouble()).roundToLong())
        val finalH = max(1L, (visualH * scale.toDouble()).roundToLong())
        return if (finalW <= maxWidthPx.toLong() && finalH <= maxHeightPx.toLong() && finalW <= maxPixels / finalH) {
            scale
        } else {
            null
        }
    }
}
