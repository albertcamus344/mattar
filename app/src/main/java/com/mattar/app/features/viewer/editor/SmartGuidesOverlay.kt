package com.mattar.app.features.viewer.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * Visual alignment guide for 6 dp smart snapping.
 */
data class AlignmentGuide(
    val isHorizontal: Boolean,
    val positionPt: Float,
    val label: String = "",
)

/**
 * Alignment guides overlay.
 *
 * Renders 1 px dashed primary blue guide lines when content (text or image)
 * snaps to page margins, centers, or nearby objects.
 */
@Composable
fun SmartGuidesOverlay(
    guides: List<AlignmentGuide>,
    scale: Float,
    modifier: Modifier = Modifier,
) {
    if (guides.isEmpty()) return

    val density = LocalDensity.current
    val strokeWidthPx = with(density) { 1.2.dp.toPx() }
    val dashEffect = with(density) {
        PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()), 0f)
    }
    val guideColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)

    Canvas(modifier = modifier.fillMaxSize()) {
        for (guide in guides) {
            val positionPx = guide.positionPt * scale
            if (guide.isHorizontal) {
                // Horizontal line spanning page width
                drawLine(
                    color = guideColor,
                    start = Offset(0f, positionPx),
                    end = Offset(size.width, positionPx),
                    strokeWidth = strokeWidthPx,
                    pathEffect = dashEffect,
                )
            } else {
                // Vertical line spanning page height
                drawLine(
                    color = guideColor,
                    start = Offset(positionPx, 0f),
                    end = Offset(positionPx, size.height),
                    strokeWidth = strokeWidthPx,
                    pathEffect = dashEffect,
                )
            }
        }
    }
}
