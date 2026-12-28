package com.mattar.app.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Coordinate rectangle in PDF points (72 points = 1 inch).
 * Typically x increases to the right; y increases upwards in native PDF or downwards in visual coordinates.
 */
data class PdfRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = max(0f, right - left)
    val height: Float get() = max(0f, bottom - top)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun contains(x: Float, y: Float): Boolean {
        val minX = min(left, right)
        val maxX = max(left, right)
        val minY = min(top, bottom)
        val maxY = max(top, bottom)
        return x in minX..maxX && y in minY..maxY
    }

    fun intersects(other: PdfRect): Boolean {
        val minX1 = min(left, right)
        val maxX1 = max(left, right)
        val minY1 = min(top, bottom)
        val maxY1 = max(top, bottom)

        val minX2 = min(other.left, other.right)
        val maxX2 = max(other.left, other.right)
        val minY2 = min(other.top, other.bottom)
        val maxY2 = max(other.top, other.bottom)

        return minX1 < maxX2 && maxX1 > minX2 && minY1 < maxY2 && maxY1 > minY2
    }

    fun intersect(other: PdfRect): PdfRect {
        val minX = max(min(left, right), min(other.left, other.right))
        val maxX = min(max(left, right), max(other.left, other.right))
        val minY = max(min(top, bottom), min(other.top, other.bottom))
        val maxY = min(max(top, bottom), max(other.top, other.bottom))
        return if (minX < maxX && minY < maxY) {
            PdfRect(minX, minY, maxX, maxY)
        } else {
            ZERO
        }
    }

    fun union(other: PdfRect): PdfRect {
        val minX = min(min(left, right), min(other.left, other.right))
        val maxX = max(max(left, right), max(other.left, other.right))
        val minY = min(min(top, bottom), min(other.top, other.bottom))
        val maxY = max(max(top, bottom), max(other.top, other.bottom))
        return PdfRect(minX, minY, maxX, maxY)
    }

    fun offset(dx: Float, dy: Float): PdfRect =
        PdfRect(left + dx, top + dy, right + dx, bottom + dy)

    fun scale(scaleX: Float, scaleY: Float = scaleX, originX: Float = left, originY: Float = top): PdfRect {
        val newL = originX + (left - originX) * scaleX
        val newR = originX + (right - originX) * scaleX
        val newT = originY + (top - originY) * scaleY
        val newB = originY + (bottom - originY) * scaleY
        return PdfRect(newL, newT, newR, newB)
    }

    companion object {
        val ZERO = PdfRect(0f, 0f, 0f, 0f)
    }
}

/**
 * Standard 2D affine transformation matrix for PDF coordinate transformation.
 * [ x' ]   [ a  c  e ] [ x ]
 * [ y' ] = [ b  d  f ] [ y ]
 * [ 1  ]   [ 0  0  1 ] [ 1 ]
 */
data class PdfMatrix(
    val a: Float = 1f,
    val b: Float = 0f,
    val c: Float = 0f,
    val d: Float = 1f,
    val e: Float = 0f,
    val f: Float = 0f,
) {
    fun transformPoint(x: Float, y: Float): Pair<Float, Float> {
        val xPrime = a * x + c * y + e
        val yPrime = b * x + d * y + f
        return xPrime to yPrime
    }

    fun mapX(x: Float, y: Float): Float = a * x + c * y + e

    fun mapY(x: Float, y: Float): Float = b * x + d * y + f

    /** Returns the inverse transform, or the identity when the matrix is singular. */
    fun inverse(): PdfMatrix {
        val det = a * d - b * c
        if (abs(det) < 1e-6f) return IDENTITY
        val invA = d / det
        val invB = -b / det
        val invC = -c / det
        val invD = a / det
        val invE = (c * f - d * e) / det
        val invF = (b * e - a * f) / det
        return PdfMatrix(invA, invB, invC, invD, invE, invF)
    }

    companion object {
        val IDENTITY = PdfMatrix()

        fun scale(sx: Float, sy: Float): PdfMatrix =
            PdfMatrix(sx, 0f, 0f, sy, 0f, 0f)

        fun rotation(degrees: Float): PdfMatrix {
            val rad = Math.toRadians(degrees.toDouble())
            val cos = cos(rad).toFloat()
            val sin = sin(rad).toFloat()
            return PdfMatrix(cos, sin, -sin, cos, 0f, 0f)
        }
    }
}
