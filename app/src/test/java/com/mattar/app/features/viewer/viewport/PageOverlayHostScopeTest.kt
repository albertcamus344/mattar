package com.mattar.app.features.viewer.viewport

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PageOverlayHostScopeTest {
    private val density = Density(density = 2.0f, fontScale = 1.0f)

    @Test
    fun testScopePropertiesAndTransforms() {
        val geometry = PageGeometry(
            pageIndex = 2,
            widthPt = 600f,
            heightPt = 900f,
        )
        val scope = PageOverlayHostScopeImpl(
            pageIndex = 2,
            pageWidthDp = 300.dp,
            pageHeightDp = 450.dp,
            scaleFactor = 1.0f,
            zoom = 1.5f,
            density = density,
            geometry = geometry,
        )

        assertEquals(2, scope.pageIndex)
        assertEquals(1.5f, scope.zoom, 0.001f)
        assertEquals(600f, scope.geometry.widthPt, 0.001f)
        assertEquals(900f, scope.geometry.heightPt, 0.001f)
        assertEquals(50.dp, scope.toScreenDp(100f))

        val backToPdf = scope.converter.screenPxToVisualPdf(100f, 150f)
        assertEquals(100f, backToPdf.x, 0.001f)
        assertEquals(150f, backToPdf.y, 0.001f)
    }

    @Test
    fun testScopeEqualityAndDeferredVisibleBoundsProvider() {
        val geometry = PageGeometry(pageIndex = 1, widthPt = 612f, heightPt = 792f)
        var currentBounds = Rect(0f, 0f, 300f, 400f)
        val sharedProvider: () -> Rect? = { currentBounds }

        val scopeA = PageOverlayHostScopeImpl(
            pageIndex = 1,
            pageWidthDp = 300.dp,
            pageHeightDp = 400.dp,
            scaleFactor = 1.0f,
            zoom = 1.0f,
            density = density,
            geometry = geometry,
            visiblePageBoundsDpProvider = sharedProvider,
        )
        val scopeSameProvider = PageOverlayHostScopeImpl(
            pageIndex = 1,
            pageWidthDp = 300.dp,
            pageHeightDp = 400.dp,
            scaleFactor = 1.0f,
            zoom = 1.0f,
            density = density,
            geometry = geometry,
            visiblePageBoundsDpProvider = sharedProvider,
        )
        val scopeB = PageOverlayHostScopeImpl(
            pageIndex = 1,
            pageWidthDp = 300.dp,
            pageHeightDp = 400.dp,
            scaleFactor = 1.0f,
            zoom = 1.0f,
            density = density,
            geometry = geometry,
            visiblePageBoundsDpProvider = { Rect(10f, 20f, 200f, 300f) },
        )
        val scopeDifferentZoom = PageOverlayHostScopeImpl(
            pageIndex = 1,
            pageWidthDp = 600.dp,
            pageHeightDp = 800.dp,
            scaleFactor = 2.0f,
            zoom = 2.0f,
            density = density,
            geometry = geometry,
            visiblePageBoundsDpProvider = sharedProvider,
        )

        assertEquals(scopeA, scopeSameProvider)
        assertEquals(scopeA.hashCode(), scopeSameProvider.hashCode())
        assertNotEquals(scopeA, scopeB)
        assertNotEquals(scopeA, scopeDifferentZoom)

        assertEquals(Rect(0f, 0f, 300f, 400f), scopeA.visiblePageBoundsDpProvider())

        currentBounds = Rect(24f, 80f, 290f, 380f)
        assertEquals(Rect(24f, 80f, 290f, 380f), scopeA.visiblePageBoundsDpProvider())
    }
}
