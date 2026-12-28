package com.mattar.app.testing

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme

/**
 * Reusable Compose test host for automated accessibility checks across light/dark themes
 * and standard (1.0x) vs. large (2.0x) font scales.
 */
@Composable
fun MattarA11yTestHost(
    darkTheme: Boolean = false,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    val baseDensity = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(
            density = baseDensity.density,
            fontScale = fontScale,
        ),
    ) {
        MattarTheme(darkTheme = darkTheme) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    content()
                }
            }
        }
    }
}

/**
 * Verifies that an interactive Compose semantics node satisfies the Android / WCAG 2.2 AA
 * minimum 48dp x 48dp touch target size (using touchBoundsInRoot to include Material 3
 * minimumInteractiveComponentSize padding).
 */
fun SemanticsNodeInteraction.assertMinTouchTarget48dp(): SemanticsNodeInteraction {
    val node = fetchSemanticsNode("Expected node to verify 48dp minimum touch target")
    val density = node.layoutInfo.density
    val touchBounds = node.touchBoundsInRoot
    val widthDp = with(density) { touchBounds.width.toDp() }
    val heightDp = with(density) { touchBounds.height.toDp() }
    val minDp = 47.5.dp
    check(widthDp >= minDp && heightDp >= minDp) {
        "Expected minimum 48dp touch target, but was $widthDp x $heightDp"
    }
    return this
}
