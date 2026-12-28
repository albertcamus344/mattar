package com.mattar.app.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.mattar.app.model.AccentPalette

/**
 * Non-Material 3 semantic color tokens exposed read-only via [LocalMattarExtendedColors].
 *
 * All standard surface, container, primary, secondary, tertiary, error, and text roles resolve
 * directly through [androidx.compose.material3.MaterialTheme.colorScheme].
 */
@Immutable
data class MattarExtendedColors(
    val success: Color,
    val documentPaper: Color,
    val onDocumentPaper: Color = Color(0xFF1C1B1F),
    val onDocumentPaperVariant: Color = Color(0xFF525866),
    val selectionOutline: Color = Color(0xFF1A4FA3),
    val signatureInkPalette: List<Color> = listOf(
        Color(0xFF121214),
        Color(0xFF1E3A8A),
        Color(0xFFDC2626),
        Color(0xFF15803D),
    ),
    /** Decorative hairline divider stroke; not used for interactive control boundaries. */
    val border: Color,
    /** High-contrast (>= 3:1) interactive boundary stroke for swatches and outlined controls. */
    val borderStrong: Color,
    /** Translucent dark scrim behind floating camera/preview HUD controls. */
    val mediaOverlayScrim: Color = Color(0x99000000),
    /** Stronger translucent dark scrim for compact badges and crop rotate buttons over photos. */
    val mediaOverlayScrimStrong: Color = Color(0xAD000000),
    /** High-contrast foreground text and icon color rendered over media overlay scrims. */
    val onMediaOverlay: Color = Color(0xFFFFFFFF),
) {
    companion object {
        val DefaultDark = MattarExtendedColors(
            success = Color(0xFF34D399),
            documentPaper = Color(0xFFF7F7F5),
            selectionOutline = Color(0xFF67B7F7),
            border = Color(0x2EFFFFFF),
            borderStrong = Color(0xFF828C9C),
        )

        val DefaultLight = MattarExtendedColors(
            success = Color(0xFF046C4E),
            documentPaper = Color(0xFFF7F7F5),
            selectionOutline = Color(0xFF1A4FA3),
            border = Color(0x3D000000),
            borderStrong = Color(0xFF5D6776),
        )

        fun fromColorScheme(
            scheme: ColorScheme,
            isDark: Boolean,
        ): MattarExtendedColors {
            val borderAlpha = if (isDark) 0.24f else 0.36f
            val fallbackBorder = if (isDark) Color.White.copy(alpha = borderAlpha) else Color.Black.copy(alpha = borderAlpha)
            val fallbackBorderStrong = if (isDark) DefaultDark.borderStrong else DefaultLight.borderStrong
            val fallbackSelectionOutline = if (isDark) DefaultDark.selectionOutline else DefaultLight.selectionOutline
            val rawSelectionOutline = scheme.primary.copy(alpha = 1f)
                .takeIf { scheme.primary.alpha > 0.05f }
                ?: fallbackSelectionOutline
            val calibratedSelectionOutline = ensureOutlineContrastFloor(
                outline = rawSelectionOutline,
                surfaceLow = scheme.surfaceContainerLow,
                surfaceContainer = scheme.surfaceContainer,
                surfaceHigh = scheme.surfaceContainerHigh,
                surfaceHighest = scheme.surfaceContainerHighest,
                isDark = isDark,
            )
            return MattarExtendedColors(
                success = if (isDark) Color(0xFF34D399) else Color(0xFF046C4E),
                documentPaper = Color(0xFFF7F7F5),
                selectionOutline = calibratedSelectionOutline,
                border = scheme.outlineVariant.copy(alpha = borderAlpha)
                    .takeIf { it.alpha > 0.05f }
                    ?: fallbackBorder,
                borderStrong = scheme.outline.copy(alpha = 1f)
                    .takeIf { scheme.outline.alpha > 0.05f }
                    ?: fallbackBorderStrong,
            )
        }
    }
}

val LocalMattarExtendedColors = staticCompositionLocalOf { MattarExtendedColors.DefaultDark }

/**
 * Pure factory building Mattar's monotonic Material 3 [ColorScheme] for a seed [AccentPalette].
 */
fun buildMattarSeedColorScheme(
    accent: AccentPalette,
    isDark: Boolean,
    isAmoled: Boolean = false,
): ColorScheme {
    val seedPrimary = Color(if (isDark) accent.darkPrimaryArgb else accent.lightPrimaryArgb)
    return if (isDark) {
        // Monotonic Material 3 dark surface elevation ramp tinted with the seed accent:
        // surfaceContainerLowest <= background <= surface <= surfaceContainerLow <= surfaceContainer
        // <= surfaceContainerHigh <= surfaceContainerHighest.
        // Capped at Tone ~19 (Y <= 0.028) on surfaceContainerHighest so all 6 AccentPalette dark
        // accents (including Royal Violet & Rose Coral) and error/success pass >= 4.7:1.
        val neutralTone4 = lerp(Color(0xFF0A0D12), seedPrimary, 0.025f)
        val neutralTone7 = lerp(Color(0xFF0F131A), seedPrimary, 0.03f)
        val neutralTone10 = lerp(Color(0xFF141922), seedPrimary, 0.04f)
        val neutralTone13 = lerp(Color(0xFF191F2A), seedPrimary, 0.045f)
        val neutralTone16 = lerp(Color(0xFF1F2532), seedPrimary, 0.05f)
        val neutralTone18 = lerp(Color(0xFF242B38), seedPrimary, 0.055f)
        val neutralTone21 = lerp(Color(0xFF2B3342), seedPrimary, 0.06f)

        val lowest = if (isAmoled) Color(0xFF000000) else neutralTone4
        val canvas = if (isAmoled) Color(0xFF000000) else neutralTone7
        val surface = if (isAmoled) lerp(Color(0xFF080A0E), seedPrimary, 0.02f) else neutralTone7
        val surfaceLow = if (isAmoled) lerp(Color(0xFF101319), seedPrimary, 0.03f) else neutralTone10
        val surfaceContainer = if (isAmoled) lerp(Color(0xFF161A22), seedPrimary, 0.04f) else neutralTone13
        val surfaceHigh = if (isAmoled) lerp(Color(0xFF1C212B), seedPrimary, 0.045f) else neutralTone16
        val surfaceHighest = if (isAmoled) lerp(Color(0xFF222834), seedPrimary, 0.05f) else neutralTone18

        val primaryContainer = lerp(neutralTone16, seedPrimary, 0.24f)
        val onPrimaryContainer = lerp(seedPrimary, Color.White, 0.82f)
        val secondary = lerp(seedPrimary, Color(0xFFCBD5E1), 0.35f)
        val secondaryContainer = lerp(neutralTone16, seedPrimary, 0.20f)
        val onSecondaryContainer = lerp(seedPrimary, Color.White, 0.80f)
        val darkOutline = lerp(Color(0xFF848F9E), seedPrimary, 0.08f)
        val darkOutlineVariant = lerp(Color(0xFF3E4756), seedPrimary, 0.08f)

        darkColorScheme(
            primary = seedPrimary,
            onPrimary = lerp(seedPrimary, Color.Black, 0.86f),
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = secondary,
            onSecondary = lerp(seedPrimary, Color.Black, 0.86f),
            secondaryContainer = secondaryContainer,
            onSecondaryContainer = onSecondaryContainer,
            tertiary = Color(0xFFFBBF24),
            onTertiary = Color(0xFF2A1700),
            tertiaryContainer = Color(0xFF3E2E08),
            onTertiaryContainer = Color(0xFFFFE1A8),
            error = Color(0xFFFF8A9B),
            onError = Color(0xFF3D0710),
            errorContainer = Color(0xFF4C111B),
            onErrorContainer = Color(0xFFFFD9DE),
            background = canvas,
            onBackground = Color(0xFFF8FAFC),
            surface = surface,
            onSurface = Color(0xFFF8FAFC),
            surfaceVariant = surfaceHighest,
            onSurfaceVariant = Color(0xFFCBD5E1),
            surfaceContainerLowest = lowest,
            surfaceContainerLow = surfaceLow,
            surfaceContainer = surfaceContainer,
            surfaceContainerHigh = surfaceHigh,
            surfaceContainerHighest = surfaceHighest,
            surfaceDim = lowest,
            surfaceBright = neutralTone21,
            outline = darkOutline,
            outlineVariant = darkOutlineVariant,
            inverseSurface = Color(0xFFF8FAFC),
            inverseOnSurface = canvas,
            inversePrimary = Color(accent.lightPrimaryArgb),
            scrim = Color(0xCC000000),
        )
    } else {
        // Canonical M3 Light Neutral tonal ramp (Tone 89–97, no pure #FFFFFF) tinted with the seed accent:
        // Preserves card (surfaceContainerLow) > screen (surfaceContainer) > nav (surfaceContainerHigh)
        // while keeping all surfaces bright enough for >= 4.7:1 WCAG AA text contrast across all 6 palettes.
        val neutralTone97 = lerp(Color(0xFFF8F9FC), seedPrimary, 0.012f)
        val neutralTone96 = lerp(Color(0xFFF4F6FA), seedPrimary, 0.018f)
        val neutralTone94 = lerp(Color(0xFFEDF1F7), seedPrimary, 0.022f)
        val neutralTone92 = lerp(Color(0xFFE7ECF4), seedPrimary, 0.026f)
        val neutralTone90 = lerp(Color(0xFFE1E7F0), seedPrimary, 0.03f)
        val neutralTone89 = lerp(Color(0xFFDCE3EE), seedPrimary, 0.035f)
        val primaryContainer = lerp(seedPrimary, neutralTone97, 0.84f)
        val onPrimaryContainer = lerp(seedPrimary, Color(0xFF0B1120), 0.56f)
        val secondary = lerp(seedPrimary, Color(0xFF475569), 0.35f)
        val onAccentLight = Color(0xFFFCFDFF)
        lightColorScheme(
            primary = seedPrimary,
            onPrimary = onAccentLight,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = secondary,
            onSecondary = onAccentLight,
            secondaryContainer = lerp(seedPrimary, neutralTone97, 0.86f),
            onSecondaryContainer = lerp(seedPrimary, Color(0xFF0B1120), 0.58f),
            tertiary = Color(0xFF9A3412),
            onTertiary = onAccentLight,
            tertiaryContainer = Color(0xFFFEF3C7),
            onTertiaryContainer = Color(0xFF78350F),
            error = Color(0xFFB91C1C),
            onError = onAccentLight,
            errorContainer = Color(0xFFFEE2E2),
            onErrorContainer = Color(0xFF7F1D1D),
            background = neutralTone94,
            onBackground = Color(0xFF111827),
            surface = neutralTone96,
            onSurface = Color(0xFF111827),
            surfaceVariant = neutralTone90,
            onSurfaceVariant = Color(0xFF475569),
            surfaceContainerLowest = neutralTone97,
            surfaceContainerLow = neutralTone96,
            surfaceContainer = neutralTone94,
            surfaceContainerHigh = neutralTone92,
            surfaceContainerHighest = neutralTone90,
            surfaceDim = neutralTone89,
            surfaceBright = neutralTone97,
            outline = lerp(Color(0xFF5D6776), seedPrimary, 0.08f),
            outlineVariant = lerp(Color(0xFFC0C7D6), seedPrimary, 0.08f),
            inverseSurface = Color(0xFF1E293B),
            inverseOnSurface = Color(0xFFF1F5F9),
            inversePrimary = Color(accent.darkPrimaryArgb),
            scrim = Color(0x99000000),
        )
    }
}

/** A subtle step from the screen canvas toward the card surface. */
val ColorScheme.groupSurface: Color
    get() = lerp(surfaceContainer, surfaceContainerLow, 0.38f)
