package com.mattar.app.features.viewer

import kotlin.math.abs

/**
 * Pure-Kotlin rectangular bounds in PDF page-point space (top-left origin).
 */
data class OverlayRectPt(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

/**
 * Pure-Kotlin geometry helpers for clamping overlay moves, resizes, and aspect-locked handle drags
 * within PDF page bounds (`0..pageWidthPt`, `0..pageHeightPt`).
 */
object OverlayBoundsGeometry {
    fun clampMove(
        rect: OverlayRectPt,
        dxPt: Float,
        dyPt: Float,
        pageWidthPt: Float,
        pageHeightPt: Float,
        marginPt: Float = 0f,
    ): OverlayRectPt {
        val safePageW = pageWidthPt.coerceAtLeast(0f)
        val safePageH = pageHeightPt.coerceAtLeast(0f)
        val w = rect.width.coerceAtMost((safePageW - marginPt * 2f).coerceAtLeast(0f))
        val h = rect.height.coerceAtMost((safePageH - marginPt * 2f).coerceAtLeast(0f))
        val minX = marginPt.coerceAtMost(safePageW)
        val minY = marginPt.coerceAtMost(safePageH)
        val maxX = (safePageW - w - marginPt).coerceAtLeast(minX)
        val maxY = (safePageH - h - marginPt).coerceAtLeast(minY)
        val nextLeft = (rect.left + dxPt).coerceIn(minX, maxX)
        val nextTop = (rect.top + dyPt).coerceIn(minY, maxY)
        return OverlayRectPt(
            left = nextLeft,
            top = nextTop,
            right = (nextLeft + rect.width).coerceAtMost(safePageW),
            bottom = (nextTop + rect.height).coerceAtMost(safePageH),
        )
    }

    fun clampMoveDelta(
        rect: OverlayRectPt,
        dxPt: Float,
        dyPt: Float,
        pageWidthPt: Float,
        pageHeightPt: Float,
        marginPt: Float = 0f,
    ): Pair<Float, Float> {
        val clamped = clampMove(rect, dxPt, dyPt, pageWidthPt, pageHeightPt, marginPt)
        return (clamped.left - rect.left) to (clamped.top - rect.top)
    }

    fun clampResize(
        rect: OverlayRectPt,
        pageWidthPt: Float,
        pageHeightPt: Float,
        minSpanPt: Float = 16f,
    ): OverlayRectPt {
        val safePageW = pageWidthPt.coerceAtLeast(1f)
        val safePageH = pageHeightPt.coerceAtLeast(1f)
        val effMinW = minSpanPt.coerceAtMost(safePageW)
        val effMinH = minSpanPt.coerceAtMost(safePageH)
        var left = rect.left.coerceIn(0f, (safePageW - effMinW).coerceAtLeast(0f))
        var top = rect.top.coerceIn(0f, (safePageH - effMinH).coerceAtLeast(0f))
        var right = rect.right.coerceIn(left + effMinW, safePageW)
        var bottom = rect.bottom.coerceIn(top + effMinH, safePageH)
        if (right - left < effMinW) {
            left = (right - effMinW).coerceAtLeast(0f)
            right = (left + effMinW).coerceAtMost(safePageW)
        }
        if (bottom - top < effMinH) {
            top = (bottom - effMinH).coerceAtLeast(0f)
            bottom = (top + effMinH).coerceAtMost(safePageH)
        }
        return OverlayRectPt(left, top, right, bottom)
    }

    fun scaleFromTopLeft(
        rect: OverlayRectPt,
        scaleFactor: Float,
        pageWidthPt: Float,
        pageHeightPt: Float,
        aspectLocked: Boolean,
        aspect: Float = (rect.width / rect.height.coerceAtLeast(1f)).coerceIn(0.1f, 10f),
        minSpanPt: Float = 16f,
    ): OverlayRectPt {
        val safePageW = pageWidthPt.coerceAtLeast(1f)
        val safePageH = pageHeightPt.coerceAtLeast(1f)
        val clampedLeft = rect.left.coerceIn(0f, safePageW)
        val clampedTop = rect.top.coerceIn(0f, safePageH)
        val maxW = (safePageW - clampedLeft).coerceAtLeast(1f)
        val maxH = (safePageH - clampedTop).coerceAtLeast(1f)
        val minW = minSpanPt.coerceAtMost(maxW)
        val minH = minSpanPt.coerceAtMost(maxH)
        if (aspectLocked) {
            val safeAspect = aspect.coerceIn(0.1f, 10f)
            val maxAspectW = minOf(maxW, maxH * safeAspect)
            val minAspectW = minOf(maxAspectW, maxOf(minW, minH * safeAspect))
            val targetW = (rect.width * scaleFactor).coerceIn(minAspectW, maxAspectW)
            val targetH = (targetW / safeAspect).coerceIn(minH.coerceAtMost(maxH), maxH)
            val finalW = (targetH * safeAspect).coerceIn(minAspectW, maxAspectW)
            return OverlayRectPt(
                left = clampedLeft,
                top = clampedTop,
                right = (clampedLeft + finalW).coerceAtMost(safePageW),
                bottom = (clampedTop + targetH).coerceAtMost(safePageH),
            )
        }
        val nextW = (rect.width * scaleFactor).coerceIn(minW, maxW)
        val nextH = (rect.height * scaleFactor).coerceIn(minH, maxH)
        return OverlayRectPt(
            left = clampedLeft,
            top = clampedTop,
            right = (clampedLeft + nextW).coerceAtMost(safePageW),
            bottom = (clampedTop + nextH).coerceAtMost(safePageH),
        )
    }

    /**
     * Resizes [rect] by dragging [handle] by ([dxPt], [dyPt]) in page-point coordinates,
     * clamping strictly to `0..pageWidthPt` and `0..pageHeightPt` and honoring [aspectLocked]
     * for both corner handles and edge handles (`TopCenter`, `BottomCenter`, `MidLeft`, `MidRight`).
     */
    internal fun resizeHandle(
        rect: OverlayRectPt,
        handle: ImageDragHandle,
        dxPt: Float,
        dyPt: Float,
        pageWidthPt: Float,
        pageHeightPt: Float,
        aspectLocked: Boolean,
        aspect: Float,
        minSpanPt: Float = 16f,
    ): OverlayRectPt {
        val safePageW = pageWidthPt.coerceAtLeast(1f)
        val safePageH = pageHeightPt.coerceAtLeast(1f)
        val safeAspect = aspect.coerceIn(0.1f, 10f)
        val minSpan = minSpanPt.coerceAtLeast(2f)

        return when (handle) {
            ImageDragHandle.TopLeft -> {
                if (aspectLocked) {
                    val drivenDx = if (abs(dxPt) >= abs(dyPt) * safeAspect) dxPt else dyPt * safeAspect
                    val maxW = rect.right.coerceAtLeast(0f)
                    val maxH = rect.bottom.coerceAtLeast(0f)
                    val maxAspectW = minOf(maxW, maxH * safeAspect)
                    val minAspectW = minOf(maxAspectW, maxOf(minSpan, minSpan * safeAspect))
                    val nextLeft = (rect.left + drivenDx).coerceIn(rect.right - maxAspectW, rect.right - minAspectW)
                    val w = (rect.right - nextLeft).coerceIn(minAspectW, maxAspectW)
                    val h = (w / safeAspect).coerceIn(0f, maxH)
                    OverlayRectPt(
                        left = (rect.right - w).coerceIn(0f, rect.right),
                        top = (rect.bottom - h).coerceIn(0f, rect.bottom),
                        right = rect.right,
                        bottom = rect.bottom,
                    )
                } else {
                    OverlayRectPt(
                        left = (rect.left + dxPt).coerceIn(0f, (rect.right - minSpan).coerceAtLeast(0f)),
                        top = (rect.top + dyPt).coerceIn(0f, (rect.bottom - minSpan).coerceAtLeast(0f)),
                        right = rect.right,
                        bottom = rect.bottom,
                    )
                }
            }

            ImageDragHandle.TopRight -> {
                if (aspectLocked) {
                    val drivenDx = if (abs(dxPt) >= abs(dyPt) * safeAspect) dxPt else -dyPt * safeAspect
                    val maxW = (safePageW - rect.left).coerceAtLeast(0f)
                    val maxH = rect.bottom.coerceAtLeast(0f)
                    val maxAspectW = minOf(maxW, maxH * safeAspect)
                    val minAspectW = minOf(maxAspectW, maxOf(minSpan, minSpan * safeAspect))
                    val w = (rect.right + drivenDx - rect.left).coerceIn(minAspectW, maxAspectW)
                    val h = (w / safeAspect).coerceIn(0f, maxH)
                    OverlayRectPt(
                        left = rect.left,
                        top = (rect.bottom - h).coerceIn(0f, rect.bottom),
                        right = (rect.left + w).coerceIn(rect.left, safePageW),
                        bottom = rect.bottom,
                    )
                } else {
                    OverlayRectPt(
                        left = rect.left,
                        top = (rect.top + dyPt).coerceIn(0f, (rect.bottom - minSpan).coerceAtLeast(0f)),
                        right = (rect.right + dxPt).coerceIn((rect.left + minSpan).coerceAtMost(safePageW), safePageW),
                        bottom = rect.bottom,
                    )
                }
            }

            ImageDragHandle.BottomLeft -> {
                if (aspectLocked) {
                    val drivenDx = if (abs(dxPt) >= abs(dyPt) * safeAspect) dxPt else -dyPt * safeAspect
                    val maxW = rect.right.coerceAtLeast(0f)
                    val maxH = (safePageH - rect.top).coerceAtLeast(0f)
                    val maxAspectW = minOf(maxW, maxH * safeAspect)
                    val minAspectW = minOf(maxAspectW, maxOf(minSpan, minSpan * safeAspect))
                    val w = (rect.right - (rect.left + drivenDx)).coerceIn(minAspectW, maxAspectW)
                    val h = (w / safeAspect).coerceIn(0f, maxH)
                    OverlayRectPt(
                        left = (rect.right - w).coerceIn(0f, rect.right),
                        top = rect.top,
                        right = rect.right,
                        bottom = (rect.top + h).coerceIn(rect.top, safePageH),
                    )
                } else {
                    OverlayRectPt(
                        left = (rect.left + dxPt).coerceIn(0f, (rect.right - minSpan).coerceAtLeast(0f)),
                        top = rect.top,
                        right = rect.right,
                        bottom = (rect.bottom + dyPt).coerceIn((rect.top + minSpan).coerceAtMost(safePageH), safePageH),
                    )
                }
            }

            ImageDragHandle.BottomRight -> {
                if (aspectLocked) {
                    val drivenDx = if (abs(dxPt) >= abs(dyPt) * safeAspect) dxPt else dyPt * safeAspect
                    val maxW = (safePageW - rect.left).coerceAtLeast(0f)
                    val maxH = (safePageH - rect.top).coerceAtLeast(0f)
                    val maxAspectW = minOf(maxW, maxH * safeAspect)
                    val minAspectW = minOf(maxAspectW, maxOf(minSpan, minSpan * safeAspect))
                    val w = (rect.right + drivenDx - rect.left).coerceIn(minAspectW, maxAspectW)
                    val h = (w / safeAspect).coerceIn(0f, maxH)
                    OverlayRectPt(
                        left = rect.left,
                        top = rect.top,
                        right = (rect.left + w).coerceIn(rect.left, safePageW),
                        bottom = (rect.top + h).coerceIn(rect.top, safePageH),
                    )
                } else {
                    OverlayRectPt(
                        left = rect.left,
                        top = rect.top,
                        right = (rect.right + dxPt).coerceIn((rect.left + minSpan).coerceAtMost(safePageW), safePageW),
                        bottom = (rect.bottom + dyPt).coerceIn((rect.top + minSpan).coerceAtMost(safePageH), safePageH),
                    )
                }
            }

            ImageDragHandle.TopCenter -> {
                if (aspectLocked) {
                    val centerX = (rect.left + rect.right) / 2f
                    val maxHalfW = minOf(centerX, safePageW - centerX).coerceAtLeast(0f)
                    val maxW = (maxHalfW * 2f).coerceAtMost(safePageW)
                    val maxH = minOf(rect.bottom.coerceAtLeast(0f), maxW / safeAspect)
                    val minH = minOf(maxH, maxOf(minSpan, minSpan / safeAspect))
                    val nextTop = (rect.top + dyPt).coerceIn(rect.bottom - maxH, rect.bottom - minH)
                    val h = (rect.bottom - nextTop).coerceIn(minH, maxH)
                    val w = (h * safeAspect).coerceIn(0f, maxW)
                    OverlayRectPt(
                        left = (centerX - w / 2f).coerceIn(0f, safePageW),
                        top = (rect.bottom - h).coerceIn(0f, rect.bottom),
                        right = (centerX + w / 2f).coerceIn(0f, safePageW),
                        bottom = rect.bottom,
                    )
                } else {
                    rect.copy(top = (rect.top + dyPt).coerceIn(0f, (rect.bottom - minSpan).coerceAtLeast(0f)))
                }
            }

            ImageDragHandle.BottomCenter -> {
                if (aspectLocked) {
                    val centerX = (rect.left + rect.right) / 2f
                    val maxHalfW = minOf(centerX, safePageW - centerX).coerceAtLeast(0f)
                    val maxW = (maxHalfW * 2f).coerceAtMost(safePageW)
                    val maxH = minOf((safePageH - rect.top).coerceAtLeast(0f), maxW / safeAspect)
                    val minH = minOf(maxH, maxOf(minSpan, minSpan / safeAspect))
                    val nextBottom = (rect.bottom + dyPt).coerceIn(rect.top + minH, rect.top + maxH)
                    val h = (nextBottom - rect.top).coerceIn(minH, maxH)
                    val w = (h * safeAspect).coerceIn(0f, maxW)
                    OverlayRectPt(
                        left = (centerX - w / 2f).coerceIn(0f, safePageW),
                        top = rect.top,
                        right = (centerX + w / 2f).coerceIn(0f, safePageW),
                        bottom = (rect.top + h).coerceIn(rect.top, safePageH),
                    )
                } else {
                    rect.copy(bottom = (rect.bottom + dyPt).coerceIn((rect.top + minSpan).coerceAtMost(safePageH), safePageH))
                }
            }

            ImageDragHandle.MidLeft -> {
                if (aspectLocked) {
                    val centerY = (rect.top + rect.bottom) / 2f
                    val maxHalfH = minOf(centerY, safePageH - centerY).coerceAtLeast(0f)
                    val maxH = (maxHalfH * 2f).coerceAtMost(safePageH)
                    val maxW = minOf(rect.right.coerceAtLeast(0f), maxH * safeAspect)
                    val minW = minOf(maxW, maxOf(minSpan, minSpan * safeAspect))
                    val nextLeft = (rect.left + dxPt).coerceIn(rect.right - maxW, rect.right - minW)
                    val w = (rect.right - nextLeft).coerceIn(minW, maxW)
                    val h = (w / safeAspect).coerceIn(0f, maxH)
                    OverlayRectPt(
                        left = (rect.right - w).coerceIn(0f, rect.right),
                        top = (centerY - h / 2f).coerceIn(0f, safePageH),
                        right = rect.right,
                        bottom = (centerY + h / 2f).coerceIn(0f, safePageH),
                    )
                } else {
                    rect.copy(left = (rect.left + dxPt).coerceIn(0f, (rect.right - minSpan).coerceAtLeast(0f)))
                }
            }

            ImageDragHandle.MidRight -> {
                if (aspectLocked) {
                    val centerY = (rect.top + rect.bottom) / 2f
                    val maxHalfH = minOf(centerY, safePageH - centerY).coerceAtLeast(0f)
                    val maxH = (maxHalfH * 2f).coerceAtMost(safePageH)
                    val maxW = minOf((safePageW - rect.left).coerceAtLeast(0f), maxH * safeAspect)
                    val minW = minOf(maxW, maxOf(minSpan, minSpan * safeAspect))
                    val nextRight = (rect.right + dxPt).coerceIn(rect.left + minW, rect.left + maxW)
                    val w = (nextRight - rect.left).coerceIn(minW, maxW)
                    val h = (w / safeAspect).coerceIn(0f, maxH)
                    OverlayRectPt(
                        left = rect.left,
                        top = (centerY - h / 2f).coerceIn(0f, safePageH),
                        right = (rect.left + w).coerceIn(rect.left, safePageW),
                        bottom = (centerY + h / 2f).coerceIn(0f, safePageH),
                    )
                } else {
                    rect.copy(right = (rect.right + dxPt).coerceIn((rect.left + minSpan).coerceAtMost(safePageW), safePageW))
                }
            }

            ImageDragHandle.Move -> clampMove(rect, dxPt, dyPt, safePageW, safePageH)
            ImageDragHandle.Rotate -> rect
        }
    }
}
