package com.mattar.app.features.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke

internal const val DEFAULT_MIN_STROKE_SAMPLE_DISTANCE_PX: Float = 2.5f

internal data class CachedStroke(
    val points: List<Offset>,
    val path: Path,
)

/**
 * Shared incremental freehand stroke buffer that appends pointer samples in O(1) time
 * without copying the backing point list or reallocating [Path] objects during drag.
 */
internal class IncrementalStrokeBuffer(
    minSampleDistancePx: Float = DEFAULT_MIN_STROKE_SAMPLE_DISTANCE_PX,
    private val pathFactory: () -> Path = ::Path,
) {
    private val minSampleDistanceSquared: Float = minSampleDistancePx.coerceAtLeast(0f).let { it * it }
    private val points = ArrayList<Offset>(64)
    private var _activePath: Path = pathFactory()

    private var _revision by mutableIntStateOf(0)
    private var _hasActiveStroke by mutableStateOf(false)

    /**
     * Draw-phase invalidation counter. Read inside a [DrawScope] lambda so drag updates
     * invalidate only drawing without recomposing parent composables.
     */
    val revision: Int
        get() = _revision

    /**
     * Composition-safe indicator of whether a stroke is currently active.
     * Transitions only on [start], [finish], and [clear]/[cancel].
     */
    val hasActiveStroke: Boolean
        get() = _hasActiveStroke

    val pointCount: Int
        get() = points.size

    val activePath: Path
        get() = _activePath

    fun pointAt(index: Int): Offset = points[index]

    fun start(point: Offset) {
        points.clear()
        points.add(point)
        _activePath.rewind()
        _activePath.moveTo(point.x, point.y)
        _hasActiveStroke = true
        _revision++
    }

    /**
     * Appends [point] if its distance from the last accepted point is at least the configured
     * minimum threshold. Returns true if the sample was accepted.
     */
    fun append(point: Offset): Boolean {
        if (points.isEmpty()) {
            start(point)
            return true
        }
        val prev = points[points.lastIndex]
        val dx = point.x - prev.x
        val dy = point.y - prev.y
        if (dx * dx + dy * dy < minSampleDistanceSquared) {
            return false
        }
        points.add(point)
        if (points.size >= 3) {
            _activePath.quadraticTo(
                prev.x,
                prev.y,
                (prev.x + point.x) / 2f,
                (prev.y + point.y) / 2f,
            )
        }
        _revision++
        return true
    }

    /**
     * Finalizes the active stroke into a [CachedStroke] containing an immutable snapshot of the
     * raw points and the completed quadratic Bezier [Path]. Returns null for single-point taps
     * (fewer than 2 points) and always resets the buffer for the next stroke.
     */
    fun finish(): CachedStroke? {
        if (points.size < 2) {
            clear()
            return null
        }
        val last = points[points.lastIndex]
        _activePath.lineTo(last.x, last.y)
        val finalizedPath = _activePath
        val finalizedPoints = ArrayList(points)

        _activePath = pathFactory()
        points.clear()
        _hasActiveStroke = false
        _revision++
        return CachedStroke(points = finalizedPoints, path = finalizedPath)
    }

    fun cancel() {
        clear()
    }

    fun clear() {
        val hadContent = points.isNotEmpty() || _hasActiveStroke
        points.clear()
        _activePath.rewind()
        _hasActiveStroke = false
        if (hadContent) {
            _revision++
        }
    }
}

internal fun DrawScope.drawIncrementalActiveStroke(
    buffer: IncrementalStrokeBuffer,
    color: Color,
    strokeWidthPx: Float,
    blendMode: BlendMode = BlendMode.SrcOver,
) {
    // Subscribe to the lightweight draw-phase revision counter so drag samples invalidate
    // only this canvas draw pass without recomposing parent composables.
    val count = buffer.revision.let { buffer.pointCount }
    if (count < 2) return
    if (count == 2) {
        drawLine(
            color = color,
            start = buffer.pointAt(0),
            end = buffer.pointAt(1),
            strokeWidth = strokeWidthPx,
            cap = StrokeCap.Round,
            blendMode = blendMode,
        )
    } else {
        drawPath(
            path = buffer.activePath,
            color = color,
            style = Stroke(
                width = strokeWidthPx,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
            blendMode = blendMode,
        )
    }
}
