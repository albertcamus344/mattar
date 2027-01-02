package com.mattar.app.features.viewer.viewport

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp

/**
 * Geometric definition of a PDF page in visual typographic points (1/72") and rotation degrees.
 */
data class PageGeometry(
    val pageIndex: Int,
    val widthPt: Float,
    val heightPt: Float,
    val rotationDegrees: Int = 0,
    val cropLeftNorm: Float = 0f,
    val cropTopNorm: Float = 0f,
    val cropRightNorm: Float = 1f,
    val cropBottomNorm: Float = 1f,
) {
    val isRotated90or270: Boolean get() = (rotationDegrees % 180 != 0)

    val visualWidthPt: Float get() = if (isRotated90or270) heightPt else widthPt
    val visualHeightPt: Float get() = if (isRotated90or270) widthPt else heightPt

    val normalizedCropLeft: Float get() = cropLeftNorm.coerceIn(0f, 0.9f)
    val normalizedCropTop: Float get() = cropTopNorm.coerceIn(0f, 0.9f)
    val normalizedCropRight: Float get() = cropRightNorm.coerceIn(normalizedCropLeft + 0.05f, 1f)
    val normalizedCropBottom: Float get() = cropBottomNorm.coerceIn(normalizedCropTop + 0.05f, 1f)

    val hasViewCrop: Boolean
        get() = normalizedCropLeft > 0.0005f ||
            normalizedCropTop > 0.0005f ||
            normalizedCropRight < 0.9995f ||
            normalizedCropBottom < 0.9995f

    val cropOffsetXPt: Float get() = visualWidthPt * normalizedCropLeft
    val cropOffsetYPt: Float get() = visualHeightPt * normalizedCropTop

    val croppedVisualWidthPt: Float
        get() = (visualWidthPt * (normalizedCropRight - normalizedCropLeft)).coerceAtLeast(1f)

    val croppedVisualHeightPt: Float
        get() = (visualHeightPt * (normalizedCropBottom - normalizedCropTop)).coerceAtLeast(1f)

    val aspectRatio: Float get() = croppedVisualWidthPt / croppedVisualHeightPt.coerceAtLeast(1f)

    val fullPageAspectRatio: Float get() = visualWidthPt / visualHeightPt.coerceAtLeast(1f)
}

/**
 * Bidirectional affine transform between screen pixels / Dp (Compose viewport: origin top-left,
 * y downwards) and visual PDF points (origin top-left, y downwards, matching PDFium layout).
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
     *   screenX = (visualX - cropOffsetXPt) * safeScale + panX
     *   screenY = (visualY - cropOffsetYPt) * safeScale + panY
     */
    val visualPdfToScreenMatrix: com.mattar.app.model.PdfMatrix = com.mattar.app.model.PdfMatrix(
        a = safeScale,
        b = 0f,
        c = 0f,
        d = safeScale,
        e = panX - geometry.cropOffsetXPt * safeScale,
        f = panY - geometry.cropOffsetYPt * safeScale,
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
