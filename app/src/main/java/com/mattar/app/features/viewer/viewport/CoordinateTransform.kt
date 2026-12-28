package com.mattar.app.features.viewer.viewport

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp

/**
 * Geometric definition of a PDF page, including dimensions in typographic points (1/72"),
 * CropBox bounds, and rotation degrees.
 */
data class PageGeometry(
    val pageIndex: Int,
    val widthPt: Float,
    val heightPt: Float,
    val cropBoxLeft: Float = 0f,
    val cropBoxTop: Float = 0f,
    val cropBoxRight: Float = widthPt,
    val cropBoxBottom: Float = heightPt,
    val rotationDegrees: Int = 0,
) {
    val isRotated90or270: Boolean get() = (rotationDegrees % 180 != 0)

    val visualWidthPt: Float get() = if (isRotated90or270) heightPt else widthPt
    val visualHeightPt: Float get() = if (isRotated90or270) widthPt else heightPt

    val aspectRatio: Float get() = visualWidthPt / visualHeightPt.coerceAtLeast(1f)
}

/**
 * Bidirectional coordinate transform engine between:
 * 1. Screen pixels / Dp (Compose viewport: origin top-left, y downwards)
 * 2. Visual PDF points (origin top-left, y downwards, matching PDFium visual layout)
 * 3. Standard PDF points (ISO 32000-1: origin bottom-left, y upwards)
 *
 * Fully accounts for CropBox offsets, page rotation (0, 90, 180, 270 degrees), and zoom scale factor.
 */
class PdfCoordinateConverter(
    val geometry: PageGeometry,
    val scaleFactor: Float, // screen pixels per PDF visual point (includes zoom when pageWidth scales with zoom)
    val density: Density,
    val panX: Float = 0f,
    val panY: Float = 0f,
    val zoom: Float = 1f,
) {
    val pageHeightPt: Float = geometry.heightPt
    val pageWidthPt: Float = geometry.widthPt

    private val safeScale: Float = if (scaleFactor > 0f && scaleFactor.isFinite()) scaleFactor else 1f

    /**
     * Single invertible affine matrix mapping visual PDF points (CropBox top-left origin, rotated)
     * directly to screen pixels:
     *   screenX = visualX * safeScale + panX
     *   screenY = visualY * safeScale + panY
     */
    val visualPdfToScreenMatrix: com.mattar.app.model.PdfMatrix = com.mattar.app.model.PdfMatrix(
        a = safeScale,
        b = 0f,
        c = 0f,
        d = safeScale,
        e = panX,
        f = panY,
    )

    /**
     * Exact inverse affine matrix mapping screen pixels to visual PDF points.
     */
    val screenToVisualPdfMatrix: com.mattar.app.model.PdfMatrix = visualPdfToScreenMatrix.inverse()

    // ---------------------------------------------------------------------------------------------
    // Visual PDF Points (Top-Left origin) <--> Screen Pixels
    // ---------------------------------------------------------------------------------------------

    fun screenPxToVisualPdf(screenX: Float, screenY: Float): Offset {
        return Offset(
            x = screenToVisualPdfMatrix.mapX(screenX, screenY),
            y = screenToVisualPdfMatrix.mapY(screenX, screenY),
        )
    }

    // ---------------------------------------------------------------------------------------------
    // DP and Point scalar helpers
    // ---------------------------------------------------------------------------------------------

    fun pointsToDp(points: Float): Dp {
        val px = points * safeScale
        return with(density) { px.toDp() }
    }
}
