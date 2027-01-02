package com.mattar.app.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.mattar.app.model.PdfPageColorTheme

/**
 * Semantic color tokens for a rendered PDF page surface and its page-space overlays,
 * keyed by [PdfPageColorTheme].
 *
 * Centralizes page container background, render-error text, search highlight fills/strokes,
 * and View Settings swatch preview colors so viewer rendering and settings previews never drift.
 */
@Immutable
data class PdfPageThemeTokens(
    val pageContainer: Color,
    val renderErrorText: Color,
    val searchHighlightFill: Color,
    val activeSearchHighlightFill: Color,
    val activeSearchHighlightStroke: Color,
    val reflowMatchBackground: Color,
    val reflowMatchForeground: Color,
    val reflowActiveMatchBackground: Color,
    val reflowActiveMatchForeground: Color,
    val swatchPreview: Color = pageContainer,
) {
    companion object {
        val Day = PdfPageThemeTokens(
            pageContainer = Color(0xFFFFFFFF),
            renderErrorText = Color(0xFF475569),
            searchHighlightFill = Color(0x66FFEB3B),
            activeSearchHighlightFill = Color(0x80FFB300),
            activeSearchHighlightStroke = Color(0xFFC64600),
            reflowMatchBackground = Color(0xFFFFF176),
            reflowMatchForeground = Color(0xFF1A1A1A),
            reflowActiveMatchBackground = Color(0xFFFF9800),
            reflowActiveMatchForeground = Color(0xFF1A1A1A),
        )

        val Sepia = PdfPageThemeTokens(
            pageContainer = Color(0xFFF5EFE0),
            renderErrorText = Color(0xFF4A4336),
            searchHighlightFill = Color(0x66F5D33B),
            activeSearchHighlightFill = Color(0x80F59E0B),
            activeSearchHighlightStroke = Color(0xFFB45309),
            reflowMatchBackground = Color(0xFFFFE082),
            reflowMatchForeground = Color(0xFF2B2118),
            reflowActiveMatchBackground = Color(0xFFFB8C00),
            reflowActiveMatchForeground = Color(0xFF1B1208),
        )

        val NightInvert = PdfPageThemeTokens(
            pageContainer = Color(0xFF1A1A1E),
            renderErrorText = Color(0xFFCBD5E1),
            searchHighlightFill = Color(0x552563EB),
            activeSearchHighlightFill = Color(0x7A0284C7),
            activeSearchHighlightStroke = Color(0xFF7DD3FC),
            reflowMatchBackground = Color(0xFF6B5B1A),
            reflowMatchForeground = Color(0xFFFFF8E1),
            reflowActiveMatchBackground = Color(0xFFFFB300),
            reflowActiveMatchForeground = Color(0xFF1A1400),
        )

        fun forTheme(theme: PdfPageColorTheme): PdfPageThemeTokens = when (theme) {
            PdfPageColorTheme.DAY -> Day
            PdfPageColorTheme.SEPIA -> Sepia
            PdfPageColorTheme.NIGHT_INVERT -> NightInvert
        }
    }
}

/**
 * Selects whichever of [darkInk] or [lightInk] achieves higher WCAG 2.2 relative luminance
 * contrast against [background]. With the default inks, the returned color guarantees >= 4.5:1
 * contrast across the entire sRGB color space.
 */
fun contrastInkFor(
    background: Color,
    darkInk: Color = Color(0xFF050507),
    lightInk: Color = Color.White,
): Color {
    val opaqueBg = if (background.alpha < 1f) background.copy(alpha = 1f) else background
    val darkContrast = wcagContrastRatio(darkInk, opaqueBg)
    val lightContrast = wcagContrastRatio(lightInk, opaqueBg)
    return if (darkContrast >= lightContrast) darkInk else lightInk
}
