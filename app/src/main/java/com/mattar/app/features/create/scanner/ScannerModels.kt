package com.mattar.app.features.create.scanner

import android.graphics.Bitmap
import androidx.annotation.StringRes
import com.mattar.app.R
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

/**
 * ISO/IEC 7810 ID-1 standard card aspect ratio (85.60 mm / 53.98 mm ≈ 1.586:1).
 */
const val ID_CARD_ASPECT_RATIO: Float = 1.586f

enum class ScanCaptureMode {
    DOCUMENT,
    BOOK,
    ID_CARD,
}

enum class IdCardCaptureStep {
    CAPTURE_FRONT,
    CAPTURE_BACK,
}

data class IdCardCaptureState(
    val step: IdCardCaptureStep = IdCardCaptureStep.CAPTURE_FRONT,
    val frontBitmap: Bitmap? = null,
    val frontThumbnail: Bitmap? = null,
) {
    val isCapturingBack: Boolean
        get() = step == IdCardCaptureStep.CAPTURE_BACK && frontBitmap != null

    fun withFrontCaptured(
        front: Bitmap,
        thumbnail: Bitmap = front,
    ): IdCardCaptureState = IdCardCaptureState(
        step = IdCardCaptureStep.CAPTURE_BACK,
        frontBitmap = front,
        frontThumbnail = thumbnail,
    )

    fun reset(recycleBitmaps: Boolean = false): IdCardCaptureState {
        if (recycleBitmaps) {
            val front = frontBitmap
            val thumb = frontThumbnail
            if (thumb != null && thumb !== front && !thumb.isRecycled) {
                thumb.recycle()
            }
            if (front != null && !front.isRecycled) {
                front.recycle()
            }
        }
        return IdCardCaptureState()
    }
}

/**
 * Shared bounded normalized coordinate range allowing slightly off-frame line intersections
 * without breaking edge collinearity or permitting runaway intersections.
 */
const val QUAD_COORD_MIN: Float = -0.15f
const val QUAD_COORD_MAX: Float = 1.15f

/**
 * Normalized 2D coordinate in image space (in-frame `[0f, 1f]`, or bounded off-frame
 * `[QUAD_COORD_MIN, QUAD_COORD_MAX]` for tilted/edge-clipped document quads).
 */
data class NormalizedPoint(
    val x: Float,
    val y: Float,
) {
    fun coercedBounded(
        minCoord: Float = QUAD_COORD_MIN,
        maxCoord: Float = QUAD_COORD_MAX,
    ): NormalizedPoint = NormalizedPoint(
        x = if (x.isFinite()) x.coerceIn(minCoord, maxCoord) else 0f,
        y = if (y.isFinite()) y.coerceIn(minCoord, maxCoord) else 0f,
    )

    fun isWithinBounds(
        minCoord: Float = QUAD_COORD_MIN,
        maxCoord: Float = QUAD_COORD_MAX,
    ): Boolean = x.isFinite() && y.isFinite() && x in minCoord..maxCoord && y in minCoord..maxCoord

    fun distanceTo(other: NormalizedPoint): Float = hypot(x - other.x, y - other.y)

    fun lerp(target: NormalizedPoint, alpha: Float): NormalizedPoint {
        val t = alpha.coerceIn(0f, 1f)
        return NormalizedPoint(
            x = x + (target.x - x) * t,
            y = y + (target.y - y) * t,
        )
    }
}

/**
 * Four-corner quadrilateral representing detected or manually adjusted document boundaries
 * in normalized image coordinates, ordered clockwise: topLeft -> topRight -> bottomRight -> bottomLeft.
 */
data class DocumentQuad(
    val topLeft: NormalizedPoint,
    val topRight: NormalizedPoint,
    val bottomRight: NormalizedPoint,
    val bottomLeft: NormalizedPoint,
) {
    fun points(): List<NormalizedPoint> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    /**
     * Shoelace polygon area in normalized [0..1] units.
     */
    fun area(): Float {
        val pts = points()
        var sum = 0f
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            sum += (a.x * b.y - b.x * a.y)
        }
        return abs(sum) * 0.5f
    }

    /**
     * Returns true if the quad is strictly convex and non-self-intersecting.
     */
    fun isConvex(): Boolean {
        val pts = points()
        var sign = 0f
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (abs(cross) < 1e-5f) return false
            if (sign == 0f) {
                sign = cross
            } else if (sign * cross < 0f) {
                return false
            }
        }
        return true
    }

    /**
     * Returns true when all four corners are finite and within the shared bounded off-frame range.
     */
    fun isWithinBounds(
        minCoord: Float = QUAD_COORD_MIN,
        maxCoord: Float = QUAD_COORD_MAX,
    ): Boolean = points().all { it.isWithinBounds(minCoord, maxCoord) }

    /**
     * Clips this quadrilateral against the visible unit frame `[0f, 1f]^2` using
     * Sutherland-Hodgman polygon clipping so edges stay collinear at viewport boundaries.
     */
    fun clippedToUnitSquare(): List<NormalizedPoint> = clipPolygonToUnitSquare(points())

    /**
     * Visible intersection area of this quadrilateral inside `[0f, 1f]^2`.
     */
    fun visibleIntersectionArea(): Float {
        val clipped = clippedToUnitSquare()
        if (clipped.size < 3) return 0f
        var sum = 0f
        for (i in clipped.indices) {
            val a = clipped[i]
            val b = clipped[(i + 1) % clipped.size]
            sum += (a.x * b.y - b.x * a.y)
        }
        return abs(sum) * 0.5f
    }

    /**
     * Checks that interior angles, visible intersection area, and side lengths are plausible
     * for a photographed page (including bounded off-frame corners).
     */
    fun isPlausiblePage(minArea: Float = 0.08f, maxArea: Float = 0.985f): Boolean {
        if (!isWithinBounds()) return false
        val a = area()
        if (a < minArea || a > 1.35f) return false
        val visibleArea = visibleIntersectionArea()
        if (visibleArea < minArea || visibleArea > maxArea) return false
        if (!isConvex()) return false
        val pts = points()
        for (i in 0 until 4) {
            val prev = pts[(i + 3) % 4]
            val curr = pts[i]
            val next = pts[(i + 1) % 4]
            val e1 = curr.distanceTo(prev)
            val e2 = curr.distanceTo(next)
            if (e1 < 0.08f || e2 < 0.08f) return false
            val v1x = prev.x - curr.x
            val v1y = prev.y - curr.y
            val v2x = next.x - curr.x
            val v2y = next.y - curr.y
            val dot = (v1x * v2x + v1y * v2y) / (e1 * e2).coerceAtLeast(1e-5f)
            // cos(42 deg) ~ 0.743, cos(138 deg) ~ -0.743
            if (abs(dot) > 0.76f) return false
        }
        return true
    }

    fun lerp(target: DocumentQuad, alpha: Float): DocumentQuad = DocumentQuad(
        topLeft = topLeft.lerp(target.topLeft, alpha),
        topRight = topRight.lerp(target.topRight, alpha),
        bottomRight = bottomRight.lerp(target.bottomRight, alpha),
        bottomLeft = bottomLeft.lerp(target.bottomLeft, alpha),
    )

    fun maxCornerDelta(other: DocumentQuad): Float = max(
        max(topLeft.distanceTo(other.topLeft), topRight.distanceTo(other.topRight)),
        max(bottomRight.distanceTo(other.bottomRight), bottomLeft.distanceTo(other.bottomLeft)),
    )

    fun withCorner(index: Int, point: NormalizedPoint): DocumentQuad {
        val p = point.coercedBounded()
        return when (index) {
            0 -> copy(topLeft = p)
            1 -> copy(topRight = p)
            2 -> copy(bottomRight = p)
            3 -> copy(bottomLeft = p)
            else -> this
        }
    }

    companion object {
        val FULL_FRAME = DocumentQuad(
            topLeft = NormalizedPoint(0f, 0f),
            topRight = NormalizedPoint(1f, 0f),
            bottomRight = NormalizedPoint(1f, 1f),
            bottomLeft = NormalizedPoint(0f, 1f),
        )

        val DEFAULT_INSET = DocumentQuad(
            topLeft = NormalizedPoint(0.05f, 0.05f),
            topRight = NormalizedPoint(0.95f, 0.05f),
            bottomRight = NormalizedPoint(0.95f, 0.95f),
            bottomLeft = NormalizedPoint(0.05f, 0.95f),
        )

        fun fromRectPct(left: Float, top: Float, right: Float, bottom: Float): DocumentQuad {
            val l = left.coerceIn(0f, 0.48f)
            val t = top.coerceIn(0f, 0.48f)
            val r = right.coerceIn(0.52f, 1f)
            val b = bottom.coerceIn(0.52f, 1f)
            return DocumentQuad(
                topLeft = NormalizedPoint(l, t),
                topRight = NormalizedPoint(r, t),
                bottomRight = NormalizedPoint(r, b),
                bottomLeft = NormalizedPoint(l, b),
            )
        }

        /**
         * Splits a two-page book spread quadrilateral along the detected vertical spine
         * coordinate [spineX] (in [0.30, 0.70]) into Left Page and Right Page quads.
         */
        fun splitAlongSpine(spread: DocumentQuad, spineX: Float): Pair<DocumentQuad, DocumentQuad> {
            val sx = spineX.coerceIn(0.30f, 0.70f)
            val topSpan = (spread.topRight.x - spread.topLeft.x).coerceAtLeast(1e-4f)
            val botSpan = (spread.bottomRight.x - spread.bottomLeft.x).coerceAtLeast(1e-4f)
            val tTop = ((sx - spread.topLeft.x) / topSpan).coerceIn(0.25f, 0.75f)
            val tBot = ((sx - spread.bottomLeft.x) / botSpan).coerceIn(0.25f, 0.75f)
            val topMid = spread.topLeft.lerp(spread.topRight, tTop)
            val botMid = spread.bottomLeft.lerp(spread.bottomRight, tBot)
            val leftQuad = DocumentQuad(
                topLeft = spread.topLeft,
                topRight = topMid,
                bottomRight = botMid,
                bottomLeft = spread.bottomLeft,
            )
            val rightQuad = DocumentQuad(
                topLeft = topMid,
                topRight = spread.topRight,
                bottomRight = spread.bottomRight,
                bottomLeft = botMid,
            )
            return leftQuad to rightQuad
        }

        fun orderCorners(points: List<NormalizedPoint>): DocumentQuad {
            require(points.size == 4) { "Expected 4 corners, got ${points.size}" }
            val cx = points.sumOf { it.x.toDouble() }.toFloat() / 4f
            val cy = points.sumOf { it.y.toDouble() }.toFloat() / 4f
            // Sort clockwise in image coordinates (y downwards)
            val sorted = points.sortedBy { p -> atan2((p.y - cy).toDouble(), (p.x - cx).toDouble()) }
            // Find top-left (smallest x + y)
            val tlIdx = sorted.indices.minByOrNull { i -> sorted[i].x + sorted[i].y } ?: 0
            return DocumentQuad(
                topLeft = sorted[tlIdx].coercedBounded(),
                topRight = sorted[(tlIdx + 1) % 4].coercedBounded(),
                bottomRight = sorted[(tlIdx + 2) % 4].coercedBounded(),
                bottomLeft = sorted[(tlIdx + 3) % 4].coercedBounded(),
            )
        }
    }
}

/**
 * Clips a polygon in normalized coordinates against the unit viewport `[0f, 1f] x [0f, 1f]`
 * using Sutherland-Hodgman half-plane clipping.
 */
fun clipPolygonToUnitSquare(points: List<NormalizedPoint>): List<NormalizedPoint> {
    if (points.size < 3 || points.any { !it.x.isFinite() || !it.y.isFinite() }) return emptyList()

    fun clipHalfPlane(
        input: List<NormalizedPoint>,
        inside: (NormalizedPoint) -> Boolean,
        intersect: (NormalizedPoint, NormalizedPoint) -> NormalizedPoint,
    ): List<NormalizedPoint> {
        if (input.isEmpty()) return emptyList()
        val output = ArrayList<NormalizedPoint>(input.size + 1)
        var prev = input.last()
        var prevIn = inside(prev)
        for (curr in input) {
            val currIn = inside(curr)
            if (currIn) {
                if (!prevIn) {
                    output.add(intersect(prev, curr))
                }
                output.add(curr)
            } else if (prevIn) {
                output.add(intersect(prev, curr))
            }
            prev = curr
            prevIn = currIn
        }
        return output
    }

    var poly = clipHalfPlane(
        input = points,
        inside = { it.x >= 0f },
        intersect = { a, b ->
            val dx = b.x - a.x
            val t = if (abs(dx) > 1e-9f) -a.x / dx else 0f
            NormalizedPoint(0f, a.y + (b.y - a.y) * t)
        },
    )
    poly = clipHalfPlane(
        input = poly,
        inside = { it.x <= 1f },
        intersect = { a, b ->
            val dx = b.x - a.x
            val t = if (abs(dx) > 1e-9f) (1f - a.x) / dx else 0f
            NormalizedPoint(1f, a.y + (b.y - a.y) * t)
        },
    )
    poly = clipHalfPlane(
        input = poly,
        inside = { it.y >= 0f },
        intersect = { a, b ->
            val dy = b.y - a.y
            val t = if (abs(dy) > 1e-9f) -a.y / dy else 0f
            NormalizedPoint(a.x + (b.x - a.x) * t, 0f)
        },
    )
    return clipHalfPlane(
        input = poly,
        inside = { it.y <= 1f },
        intersect = { a, b ->
            val dy = b.y - a.y
            val t = if (abs(dy) > 1e-9f) (1f - a.y) / dy else 0f
            NormalizedPoint(a.x + (b.x - a.x) * t, 1f)
        },
    )
}

enum class AutoScanPhase {
    SEARCHING,
    ALIGNING,
    HOLD_STEADY,
    CAPTURING,
    ALREADY_SCANNED,
}

enum class ScannerStatusHint(
    @param:StringRes val labelRes: Int,
    val fallbackText: String,
) {
    POSITION_PAGE(R.string.scanner_hint_position_page, "Position page in frame"),
    CENTER_OPEN_BOOK(R.string.scanner_hint_center_open_book, "Center open book in frame"),
    FRAME_BOOK_PAGE(R.string.scanner_hint_frame_book_page, "Frame book page clearly"),
    TWO_PAGE_SPREAD_ALIGNED(R.string.scanner_hint_two_page_spread_aligned, "2-page spread aligned · Hold steady"),
    ALIGN_BOOK_SPINE(R.string.scanner_hint_align_book_spine, "Align book spine with center line"),
    BOOK_PAGE_ALIGNED(R.string.scanner_hint_book_page_aligned, "Book page aligned · Hold steady"),
    FRAME_SINGLE_BOOK_PAGE(R.string.scanner_hint_frame_single_book_page, "Frame single book page"),
    MOVE_CLOSER_DOCUMENT(R.string.scanner_hint_move_closer_document, "Move closer to the document"),
    MOVE_CLOSER_PAGE(R.string.scanner_hint_move_closer_page, "Move closer to the page"),
    MOVE_CLOSER(R.string.scanner_hint_move_closer, "Move closer"),
    ALIGN_FOUR_CORNERS(R.string.scanner_hint_align_four_corners, "Align all four page corners"),
    PAGE_DETECTED_HOLD_STEADY(R.string.scanner_hint_page_detected_hold_steady, "Page detected · Hold steady"),
    PAGE_DETECTED(R.string.scanner_hint_page_detected, "Page detected"),
    SCANNING(R.string.scanner_hint_scanning, "Scanning…"),
    SCANNING_TWO_PAGES(R.string.scanner_hint_scanning_two_pages, "Scanning 2 pages…"),
    PAGE_ALREADY_SCANNED(R.string.scanner_hint_page_already_scanned, "Page already scanned"),
    CAPTURING(R.string.scanner_hint_capturing, "Capturing…"),
    PAGE_LOCKED(R.string.scanner_hint_page_locked, "Page locked · Tap capture"),
    TWO_PAGES_LOCKED(R.string.scanner_hint_two_pages_locked, "2 pages locked · Tap capture"),
    FOCUSING(R.string.scanner_hint_focusing, "Focusing…"),
    HOLD_PHONE_STEADY(R.string.scanner_hint_hold_phone_steady, "Hold phone steady"),
    IMAGE_BLURRY(R.string.scanner_hint_image_blurry, "Image blurry · Hold steady"),
}

data class PageDetectionResult(
    val quad: DocumentQuad,
    val confidence: Float,
    val detected: Boolean,
    val edgeStrength: Float = 0f,
    val statusHint: String = ScannerStatusHint.POSITION_PAGE.fallbackText,
    val sharpness: Float = 100f,
    val uprightWidth: Int = 0,
    val uprightHeight: Int = 0,
    val spineX: Float? = null,
    val secondaryQuad: DocumentQuad? = null,
    val isDoublePage: Boolean = false,
    val isBookPage: Boolean = false,
    val lumaFingerprint: FloatArray? = null,
    val interiorContrast: Float = Float.NaN,
    val statusHintKind: ScannerStatusHint = ScannerStatusHint.POSITION_PAGE,
)

data class FingerRemovalReport(
    val fingersDetected: Boolean = false,
    val removedAreaPct: Float = 0f,
)

enum class ScanEditorTool(val label: String) {
    FILTERS("Filters"),
    CROP("Crop"),
    CLEAN("Clean"),
    FLATTEN("Flatten"),
    FINGERS("Fingers"),
}
