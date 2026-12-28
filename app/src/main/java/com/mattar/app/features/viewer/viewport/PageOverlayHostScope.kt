package com.mattar.app.features.viewer.viewport

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp

/**
 * Scope provided to Compose overlay layers (text editing, annotations, and form fields)
 * rendered over a single PDF page item.
 *
 */
@Stable
interface PageOverlayHostScope {
    val pageIndex: Int
    val pageWidthDp: Dp
    val pageHeightDp: Dp
    val scaleFactor: Float // screen pixels per PDF visual point
    val zoom: Float
    val density: Density
    val geometry: PageGeometry
    val converter: PdfCoordinateConverter
    val visiblePageBoundsDpProvider: () -> Rect? get() = { null }

    /**
     * Converts a scalar PDF point distance (1/72 inch) to screen Dp at the current page scale.
     */
    fun toScreenDp(pdfPoints: Float): Dp
}

typealias PageOverlayComposable = @Composable PageOverlayHostScope.() -> Unit

private val EmptyVisiblePageBoundsProvider: () -> Rect? = { null }

/**
 * Concrete implementation of [PageOverlayHostScope].
 */
@Stable
class PageOverlayHostScopeImpl(
    override val pageIndex: Int,
    override val pageWidthDp: Dp,
    override val pageHeightDp: Dp,
    override val scaleFactor: Float,
    override val zoom: Float,
    override val density: Density,
    override val geometry: PageGeometry,
    override val visiblePageBoundsDpProvider: () -> Rect? = EmptyVisiblePageBoundsProvider,
) : PageOverlayHostScope {
    override val converter: PdfCoordinateConverter = PdfCoordinateConverter(
        geometry = geometry,
        scaleFactor = scaleFactor,
        density = density,
    )

    override fun toScreenDp(pdfPoints: Float): Dp {
        return converter.pointsToDp(pdfPoints)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PageOverlayHostScopeImpl) return false
        return pageIndex == other.pageIndex &&
            pageWidthDp == other.pageWidthDp &&
            pageHeightDp == other.pageHeightDp &&
            scaleFactor == other.scaleFactor &&
            zoom == other.zoom &&
            density == other.density &&
            geometry == other.geometry &&
            visiblePageBoundsDpProvider == other.visiblePageBoundsDpProvider
    }

    override fun hashCode(): Int {
        var result = pageIndex
        result = 31 * result + pageWidthDp.hashCode()
        result = 31 * result + pageHeightDp.hashCode()
        result = 31 * result + scaleFactor.hashCode()
        result = 31 * result + zoom.hashCode()
        result = 31 * result + density.hashCode()
        result = 31 * result + geometry.hashCode()
        result = 31 * result + visiblePageBoundsDpProvider.hashCode()
        return result
    }
}
