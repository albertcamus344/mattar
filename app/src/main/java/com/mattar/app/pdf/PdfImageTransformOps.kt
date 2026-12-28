package com.mattar.app.pdf

import android.graphics.RectF
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal data class Affine2D(
    val a: Float = 1f,
    val b: Float = 0f,
    val c: Float = 0f,
    val d: Float = 1f,
    val e: Float = 0f,
    val f: Float = 0f,
) {
    /** Row-vector composition: applies `this` first, then `other`. */
    operator fun times(other: Affine2D): Affine2D = Affine2D(
        a = a * other.a + b * other.c,
        b = a * other.b + b * other.d,
        c = c * other.a + d * other.c,
        d = c * other.b + d * other.d,
        e = e * other.a + f * other.c + other.e,
        f = e * other.b + f * other.d + other.f,
    )

    fun mapX(x: Float, y: Float): Float = a * x + c * y + e

    fun mapY(x: Float, y: Float): Float = b * x + d * y + f

    fun inverse(): Affine2D? {
        val det = a * d - b * c
        if (abs(det) < 1e-9f) return null
        return Affine2D(
            a = d / det,
            b = -b / det,
            c = -c / det,
            d = a / det,
            e = (c * f - d * e) / det,
            f = (b * e - a * f) / det,
        )
    }

    companion object {
        fun translate(dx: Float, dy: Float): Affine2D = Affine2D(1f, 0f, 0f, 1f, dx, dy)

        fun rotate(radians: Double): Affine2D {
            val c = cos(radians).toFloat()
            val s = sin(radians).toFloat()
            return Affine2D(c, s, -s, c, 0f, 0f)
        }
    }
}

internal fun normalizePageRotation(rotationDegrees: Int): Int =
    ((rotationDegrees % 360) + 360) % 360

/**
 * Converts a point in raw unrotated PDF page space to visual top-left page points,
 * accounting for `/Rotate` (0, 90, 180, 270 CW) and matching [PdfDocumentSession.readPageInfo].
 */
internal fun pdfToVisualPoint(
    pdfX: Float,
    pdfY: Float,
    crop: PDRectangle,
    rotationDegrees: Int,
): Pair<Float, Float> {
    val llx = crop.lowerLeftX
    val lly = crop.lowerLeftY
    val urx = crop.upperRightX
    val ury = crop.upperRightY
    return when (normalizePageRotation(rotationDegrees)) {
        90 -> (pdfY - lly) to (pdfX - llx)
        180 -> (urx - pdfX) to (pdfY - lly)
        270 -> (ury - pdfY) to (urx - pdfX)
        else -> (pdfX - llx) to (ury - pdfY)
    }
}

/**
 * Converts a point in visual top-left page points to raw unrotated PDF page space,
 * accounting for `/Rotate` (0, 90, 180, 270 CW).
 */
internal fun visualToPdfPoint(
    visualX: Float,
    visualY: Float,
    crop: PDRectangle,
    rotationDegrees: Int,
): Pair<Float, Float> = visualToPdfCoords(
    visualX = visualX,
    visualY = visualY,
    cropLowerLeftX = crop.lowerLeftX,
    cropLowerLeftY = crop.lowerLeftY,
    cropWidth = crop.width,
    cropHeight = crop.height,
    rotationDegrees = rotationDegrees,
)

internal fun visualToPdfCoords(
    visualX: Float,
    visualY: Float,
    cropLowerLeftX: Float,
    cropLowerLeftY: Float,
    cropWidth: Float,
    cropHeight: Float,
    rotationDegrees: Int,
): Pair<Float, Float> {
    val urx = cropLowerLeftX + cropWidth
    val ury = cropLowerLeftY + cropHeight
    return when (normalizePageRotation(rotationDegrees)) {
        90 -> (cropLowerLeftX + visualY) to (cropLowerLeftY + visualX)
        180 -> (urx - visualX) to (cropLowerLeftY + visualY)
        270 -> (urx - visualY) to (ury - visualX)
        else -> (cropLowerLeftX + visualX) to (ury - visualY)
    }
}

internal fun visualDeltaToPdfDelta(
    deltaVisualX: Float,
    deltaVisualY: Float,
    rotationDegrees: Int,
): Pair<Float, Float> = when (normalizePageRotation(rotationDegrees)) {
    90 -> deltaVisualY to deltaVisualX
    180 -> (-deltaVisualX) to deltaVisualY
    270 -> (-deltaVisualY) to (-deltaVisualX)
    else -> deltaVisualX to (-deltaVisualY)
}

internal fun pdfVectorToVisualVector(
    dx: Float,
    dy: Float,
    rotationDegrees: Int,
): Pair<Float, Float> = when (normalizePageRotation(rotationDegrees)) {
    90 -> dy to dx
    180 -> (-dx) to dy
    270 -> (-dy) to (-dx)
    else -> dx to (-dy)
}

/**
 * Returns the raw PDF affine transform placing an upright image unit square `[0, 1] x [0, 1]`
 * at [visualRect] (top-left visual PDF points) accounting for page [rotationDegrees].
 */
internal fun visualRectToPdfAffine(
    visualRect: RectF,
    crop: PDRectangle,
    rotationDegrees: Int,
): Affine2D {
    val (e, f) = visualToPdfPoint(visualRect.left, visualRect.bottom, crop, rotationDegrees)
    val (rx, ry) = visualToPdfPoint(visualRect.right, visualRect.bottom, crop, rotationDegrees)
    val (tx, ty) = visualToPdfPoint(visualRect.left, visualRect.top, crop, rotationDegrees)
    return Affine2D(
        a = rx - e,
        b = ry - f,
        c = tx - e,
        d = ty - f,
        e = e,
        f = f,
    )
}

/**
 * In-situ PDF content stream utility for image XObject transforms (move, resize,
 * flip, rotate, crop, replace, delete) using PDFBox.
 */
internal class PdfImageTransformEditor(
    private val doc: PDDocument,
    private val page: PDPage,
    private val resourceName: String,
    private val occurrence: Int,
) {
    fun rewrite(
        newResourceName: String? = null,
        deltaX: Float = 0f,
        deltaY: Float = 0f,
        newBounds: RectF? = null,
        resetToUprightBounds: Boolean = false,
        clipBounds: RectF? = null,
        flipHorizontal: Boolean = false,
        flipVertical: Boolean = false,
        rotateDegrees: Float = 0f,
    ): Boolean {
        val parser = PDFStreamParser(page)
        parser.parse()
        val tokens = parser.tokens ?: return false
        val crop = page.cropBox ?: page.mediaBox ?: return false
        val rot = normalizePageRotation(page.rotation)

        val isDelete = newResourceName == null &&
            abs(deltaX) < 1e-5f &&
            abs(deltaY) < 1e-5f &&
            newBounds == null &&
            clipBounds == null &&
            !flipHorizontal &&
            !flipVertical &&
            abs(rotateDegrees) < 1e-5f

        val output = ArrayList<Any>(tokens.size + 32)
        val operands = mutableListOf<COSBase>()
        val ctmStack = ArrayDeque<Affine2D>()
        var ctm = Affine2D()
        var seen = 0
        var rewritten = false

        for (token in tokens) {
            if (token is COSBase) {
                operands += token
                continue
            }
            if (token !is Operator) continue

            when (token.name) {
                "q" -> {
                    ctmStack.addLast(ctm)
                    output.addAll(operands)
                    output.add(token)
                }
                "Q" -> {
                    if (ctmStack.isNotEmpty()) ctm = ctmStack.removeLast()
                    output.addAll(operands)
                    output.add(token)
                }
                "cm" -> {
                    if (operands.size >= 6) {
                        val nums = operands.takeLast(6).mapNotNull { (it as? COSNumber)?.floatValue() }
                        if (nums.size == 6) {
                            val cm = Affine2D(nums[0], nums[1], nums[2], nums[3], nums[4], nums[5])
                            ctm = cm * ctm
                        }
                    }
                    output.addAll(operands)
                    output.add(token)
                }
                "Do" -> {
                    val name = (operands.lastOrNull() as? COSName)?.name
                    if (!rewritten && name == resourceName && seen == occurrence) {
                        rewritten = true
                        if (!isDelete) {
                            val targetRes = newResourceName ?: resourceName
                            val invCtm = ctm.inverse()
                            var cmToEmit: Affine2D? = null

                            if (newBounds != null && invCtm != null) {
                                val desired = if (resetToUprightBounds) {
                                    visualRectToPdfAffine(newBounds, crop, rot)
                                } else {
                                    computeLocalAxisResizedAffine(ctm, newBounds, crop, rot)
                                }
                                cmToEmit = desired * invCtm
                            } else if ((abs(deltaX) >= 1e-5f || abs(deltaY) >= 1e-5f) && invCtm != null) {
                                val (pdfDx, pdfDy) = visualDeltaToPdfDelta(deltaX, deltaY, rot)
                                val desired = ctm * Affine2D.translate(pdfDx, pdfDy)
                                cmToEmit = desired * invCtm
                            } else if ((flipHorizontal || flipVertical) && invCtm != null) {
                                // Reflect across the visual horizontal/vertical axis through the image center.
                                val isQuarterTurn = rot == 90 || rot == 270
                                val pdfFlipX = if (isQuarterTurn) flipVertical else flipHorizontal
                                val pdfFlipY = if (isQuarterTurn) flipHorizontal else flipVertical
                                val sx = if (pdfFlipX) -1f else 1f
                                val sy = if (pdfFlipY) -1f else 1f
                                val cx = ctm.mapX(0.5f, 0.5f)
                                val cy = ctm.mapY(0.5f, 0.5f)
                                val desired = ctm *
                                    Affine2D.translate(-cx, -cy) *
                                    Affine2D(a = sx, b = 0f, c = 0f, d = sy, e = 0f, f = 0f) *
                                    Affine2D.translate(cx, cy)
                                cmToEmit = desired * invCtm
                            } else if (abs(rotateDegrees) >= 1e-5f && invCtm != null) {
                                val cx = ctm.mapX(0.5f, 0.5f)
                                val cy = ctm.mapY(0.5f, 0.5f)
                                val rad = -Math.toRadians(rotateDegrees.toDouble())
                                val desired = ctm *
                                    Affine2D.translate(-cx, -cy) *
                                    Affine2D.rotate(rad) *
                                    Affine2D.translate(cx, cy)
                                cmToEmit = desired * invCtm
                            }

                            val needsWrapper = cmToEmit != null || clipBounds != null
                            if (needsWrapper) output.add(Operator.getOperator("q"))

                            if (clipBounds != null && invCtm != null) {
                                val corners = listOf(
                                    visualToPdfPoint(clipBounds.left, clipBounds.bottom, crop, rot),
                                    visualToPdfPoint(clipBounds.right, clipBounds.bottom, crop, rot),
                                    visualToPdfPoint(clipBounds.right, clipBounds.top, crop, rot),
                                    visualToPdfPoint(clipBounds.left, clipBounds.top, crop, rot),
                                )
                                corners.forEachIndexed { idx, (px, py) ->
                                    output.add(COSFloat(invCtm.mapX(px, py)))
                                    output.add(COSFloat(invCtm.mapY(px, py)))
                                    output.add(Operator.getOperator(if (idx == 0) "m" else "l"))
                                }
                                output.add(Operator.getOperator("h"))
                                output.add(Operator.getOperator("W"))
                                output.add(Operator.getOperator("n"))
                            }

                            if (cmToEmit != null) {
                                output.add(COSFloat(cmToEmit.a))
                                output.add(COSFloat(cmToEmit.b))
                                output.add(COSFloat(cmToEmit.c))
                                output.add(COSFloat(cmToEmit.d))
                                output.add(COSFloat(cmToEmit.e))
                                output.add(COSFloat(cmToEmit.f))
                                output.add(Operator.getOperator("cm"))
                            }

                            output.add(COSName.getPDFName(targetRes))
                            output.add(Operator.getOperator("Do"))

                            if (needsWrapper) output.add(Operator.getOperator("Q"))
                        }
                    } else {
                        if (name == resourceName) seen++
                        output.addAll(operands)
                        output.add(token)
                    }
                }
                else -> {
                    output.addAll(operands)
                    output.add(token)
                }
            }
            operands.clear()
        }

        if (!rewritten) return false
        val stream = PDStream(doc)
        stream.createOutputStream(COSName.FLATE_DECODE).use { out ->
            ContentStreamWriter(out).writeTokens(output)
        }
        page.setContents(stream)
        return true
    }

    /**
     * Scales along the image's own local basis vectors so rotated or flipped images keep their
     * angle, flip signs, and orthogonality instead of shearing into parallelograms.
     */
    private fun computeLocalAxisResizedAffine(
        ctm: Affine2D,
        targetVisualBounds: RectF,
        crop: PDRectangle,
        rotationDegrees: Int,
    ): Affine2D {
        val lenU = hypot(ctm.a, ctm.b)
        val lenV = hypot(ctm.c, ctm.d)
        if (lenU < 1e-4f || lenV < 1e-4f) {
            return visualRectToPdfAffine(targetVisualBounds, crop, rotationDegrees)
        }

        val visualCorners = arrayOf(
            pdfToVisualPoint(ctm.mapX(0f, 0f), ctm.mapY(0f, 0f), crop, rotationDegrees),
            pdfToVisualPoint(ctm.mapX(1f, 0f), ctm.mapY(1f, 0f), crop, rotationDegrees),
            pdfToVisualPoint(ctm.mapX(0f, 1f), ctm.mapY(0f, 1f), crop, rotationDegrees),
            pdfToVisualPoint(ctm.mapX(1f, 1f), ctm.mapY(1f, 1f), crop, rotationDegrees),
        )
        val curMinX = visualCorners.minOf { it.first }
        val curMaxX = visualCorners.maxOf { it.first }
        val curMinY = visualCorners.minOf { it.second }
        val curMaxY = visualCorners.maxOf { it.second }
        val curVisW = (curMaxX - curMinX).coerceAtLeast(1e-3f)
        val curVisH = (curMaxY - curMinY).coerceAtLeast(1e-3f)
        val targetVisW = targetVisualBounds.width().coerceAtLeast(1f)
        val targetVisH = targetVisualBounds.height().coerceAtLeast(1f)
        val scaleVisX = targetVisW / curVisW
        val scaleVisY = targetVisH / curVisH

        val uHatX = ctm.a / lenU
        val uHatY = ctm.b / lenU
        val vHatX = ctm.c / lenV
        val vHatY = ctm.d / lenV

        val (uVisX, uVisY) = pdfVectorToVisualVector(uHatX, uHatY, rotationDegrees)
        val (vVisX, vVisY) = pdfVectorToVisualVector(vHatX, vHatY, rotationDegrees)

        // Blend visual X/Y scale factors by squared alignment with each unit local axis:
        // exact axis-aligned scaling at 0/90/180/270 deg, shear-free uniform blend at 45 deg.
        val scaleU = scaleVisX * (uVisX * uVisX) + scaleVisY * (uVisY * uVisY)
        val scaleV = scaleVisX * (vVisX * vVisX) + scaleVisY * (vVisY * vVisY)
        val newLenU = (lenU * scaleU).coerceAtLeast(1e-3f)
        val newLenV = (lenV * scaleV).coerceAtLeast(1e-3f)

        val newA = uHatX * newLenU
        val newB = uHatY * newLenU
        val newC = vHatX * newLenV
        val newD = vHatY * newLenV

        val (targetPdfCx, targetPdfCy) = visualToPdfPoint(
            targetVisualBounds.centerX(),
            targetVisualBounds.centerY(),
            crop,
            rotationDegrees,
        )
        return Affine2D(
            a = newA,
            b = newB,
            c = newC,
            d = newD,
            e = targetPdfCx - 0.5f * (newA + newC),
            f = targetPdfCy - 0.5f * (newB + newD),
        )
    }
}
