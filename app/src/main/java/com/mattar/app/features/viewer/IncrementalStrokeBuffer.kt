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
import androidx.compose.ui.input.pointer.PointerType
import com.mattar.app.model.DEFAULT_INK_PRESSURE

internal const val DEFAULT_MIN_STROKE_SAMPLE_DISTANCE_PX: Float = 2.5f
internal const val MIN_PRESSURE_WIDTH_MULTIPLIER: Float = 0.35f
internal const val MAX_PRESSURE_WIDTH_MULTIPLIER: Float = 1.65f
internal const val PRESSURE_VARIATION_EPSILON: Float = 0.02f

internal fun normalizeInkPressure(
    pointerType: PointerType,
    rawPressure: Float,
): Float {
    if (pointerType != PointerType.Stylus && pointerType != PointerType.Eraser) {
        return DEFAULT_INK_PRESSURE
    }
    if (!rawPressure.isFinite() || rawPressure <= 0f) {
        return DEFAULT_INK_PRESSURE
    }
    return rawPressure.coerceIn(0f, 1f)
}

internal fun sanitizeInkPressure(pressure: Float): Float {
    if (!pressure.isFinite() || pressure < 0f) return DEFAULT_INK_PRESSURE
    return pressure.coerceIn(0f, 1f)
}

internal fun pressureWidthMultiplier(pressure: Float): Float {
    val clamped = sanitizeInkPressure(pressure)
    return MIN_PRESSURE_WIDTH_MULTIPLIER +
        (MAX_PRESSURE_WIDTH_MULTIPLIER - MIN_PRESSURE_WIDTH_MULTIPLIER) * clamped
}

internal fun hasVaryingPressure(pressures: List<Float>): Boolean {
    if (pressures.size < 2) return false
    var minP = Float.POSITIVE_INFINITY
    var maxP = Float.NEGATIVE_INFINITY
    for (i in 0 until pressures.size) {
        val p = sanitizeInkPressure(pressures[i])
        if (p < minP) minP = p
        if (p > maxP) maxP = p
    }
    return (maxP - minP) >= PRESSURE_VARIATION_EPSILON
}

internal fun computeVariableStrokeSegmentWidthPx(
    baseStrokeWidthPx: Float,
    startPressure: Float,
    endPressure: Float,
): Float {
    val avgPressure = (sanitizeInkPressure(startPressure) + sanitizeInkPressure(endPressure)) * 0.5f
    return (baseStrokeWidthPx * pressureWidthMultiplier(avgPressure)).coerceAtLeast(1f)
}

internal data class CachedStroke(
    val points: List<Offset>,
    val path: Path,
    val pressures: List<Float> = List(points.size) { DEFAULT_INK_PRESSURE },
) {
    val hasVaryingPressure: Boolean
        get() = hasVaryingPressure(pressures)
}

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
    private val pressures = ArrayList<Float>(64)
    private var minPressure: Float = Float.POSITIVE_INFINITY
    private var maxPressure: Float = Float.NEGATIVE_INFINITY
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

    val hasVaryingPressure: Boolean
        get() = points.size >= 2 && (maxPressure - minPressure) >= PRESSURE_VARIATION_EPSILON

    fun pointAt(index: Int): Offset = points[index]

    fun pressureAt(index: Int): Float = pressures[index]

    fun start(
        point: Offset,
        pressure: Float = DEFAULT_INK_PRESSURE,
    ) {
        val safePressure = sanitizeInkPressure(pressure)
        points.clear()
        pressures.clear()
        points.add(point)
        pressures.add(safePressure)
        minPressure = safePressure
        maxPressure = safePressure
        _activePath.rewind()
        _activePath.moveTo(point.x, point.y)
        _hasActiveStroke = true
        _revision++
    }

    /**
     * Appends [point] if its distance from the last accepted point is at least the configured
     * minimum threshold. Returns true if the sample was accepted.
     */
    fun append(
        point: Offset,
        pressure: Float = DEFAULT_INK_PRESSURE,
    ): Boolean {
        if (points.isEmpty()) {
            start(point, pressure)
            return true
        }
        val prev = points[points.lastIndex]
        val dx = point.x - prev.x
        val dy = point.y - prev.y
        if (dx * dx + dy * dy < minSampleDistanceSquared) {
            return false
        }
        val safePressure = sanitizeInkPressure(pressure)
        points.add(point)
        pressures.add(safePressure)
        if (safePressure < minPressure) minPressure = safePressure
        if (safePressure > maxPressure) maxPressure = safePressure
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
     * raw points, normalized pressures, and the completed quadratic Bezier [Path]. Returns null for
     * single-point taps (fewer than 2 points) and always resets the buffer for the next stroke.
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
        val finalizedPressures = ArrayList(pressures)

        _activePath = pathFactory()
        points.clear()
        pressures.clear()
        minPressure = Float.POSITIVE_INFINITY
        maxPressure = Float.NEGATIVE_INFINITY
        _hasActiveStroke = false
        _revision++
        return CachedStroke(
            points = finalizedPoints,
            path = finalizedPath,
            pressures = finalizedPressures,
        )
    }

    fun cancel() {
        clear()
    }

    fun clear() {
        val hadContent = points.isNotEmpty() || _hasActiveStroke
        points.clear()
        pressures.clear()
        minPressure = Float.POSITIVE_INFINITY
        maxPressure = Float.NEGATIVE_INFINITY
        _activePath.rewind()
        _hasActiveStroke = false
        if (hadContent) {
            _revision++
        }
    }
}

internal fun DrawScope.drawVariableWidthStrokeSegments(
    points: List<Offset>,
    pressures: List<Float>,
    color: Color,
    baseStrokeWidthPx: Float,
    blendMode: BlendMode = BlendMode.SrcOver,
) {
    if (points.size < 2) return
    for (i in 0 until points.size - 1) {
        val p0 = pressures.getOrElse(i) { DEFAULT_INK_PRESSURE }
        val p1 = pressures.getOrElse(i + 1) { DEFAULT_INK_PRESSURE }
        drawLine(
            color = color,
            start = points[i],
            end = points[i + 1],
            strokeWidth = computeVariableStrokeSegmentWidthPx(baseStrokeWidthPx, p0, p1),
            cap = StrokeCap.Round,
            blendMode = blendMode,
        )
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
    if (buffer.hasVaryingPressure) {
        for (i in 0 until count - 1) {
            val segWidth = computeVariableStrokeSegmentWidthPx(
                baseStrokeWidthPx = strokeWidthPx,
                startPressure = buffer.pressureAt(i),
                endPressure = buffer.pressureAt(i + 1),
            )
            drawLine(
                color = color,
                start = buffer.pointAt(i),
                end = buffer.pointAt(i + 1),
                strokeWidth = segWidth,
                cap = StrokeCap.Round,
                blendMode = blendMode,
            )
        }
        return
    }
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
