package com.mattar.app.designsystem.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.mattar.app.model.AccentPalette
import com.mattar.app.model.ThemeMode
import kotlin.math.max
import kotlin.math.min

/**
 * Modern Material Design 3 shape geometry with softer, approachable rounded corners.
 */
val MattarM3Shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * Indicates whether reduced motion is active via Android's Remove animations setting
 * (`Settings.Global.ANIMATOR_DURATION_SCALE == 0f`) or Mattar's in-app Reduce motion preference.
 */
val LocalReducedMotion = staticCompositionLocalOf { false }

private const val WCAG_NON_TEXT_CONTRAST_FLOOR = 3.05f

internal fun wcagContrastRatio(foreground: Color, background: Color): Float {
    val bgOpaque = if (background.alpha < 1f) background.copy(alpha = 1f) else background
    val fgOpaque = if (foreground.alpha < 1f) foreground.compositeOver(bgOpaque) else foreground
    val l1 = fgOpaque.luminance()
    val l2 = bgOpaque.luminance()
    return (max(l1, l2) + 0.05f) / (min(l1, l2) + 0.05f)
}

/**
 * Ensures [outline] is opaque and achieves at least WCAG 2.2 SC 1.4.11 (>= 3.0:1) relative
 * luminance contrast against all tonal container surfaces, preserving [outline] unchanged when
 * already compliant.
 */
internal fun ensureOutlineContrastFloor(
    outline: Color,
    surfaceLow: Color,
    surfaceContainer: Color,
    surfaceHigh: Color,
    surfaceHighest: Color,
    isDark: Boolean,
): Color {
    val base = if (outline.alpha < 1f) {
        outline.compositeOver(surfaceContainer)
    } else {
        outline
    }

    fun minContrast(candidate: Color): Float {
        val c1 = wcagContrastRatio(candidate, surfaceLow)
        val c2 = wcagContrastRatio(candidate, surfaceContainer)
        val c3 = wcagContrastRatio(candidate, surfaceHigh)
        val c4 = wcagContrastRatio(candidate, surfaceHighest)
        return min(min(c1, c2), min(c3, c4))
    }
    if (minContrast(base) >= WCAG_NON_TEXT_CONTRAST_FLOOR) {
        return base
    }
    val target = if (isDark) Color(0xFFF8FAFC) else Color(0xFF0F172A)
    var lo = 0f
    var hi = 1f
    repeat(12) {
        val mid = (lo + hi) * 0.5f
        val candidate = lerp(base, target, mid).copy(alpha = 1f)
        if (minContrast(candidate) >= WCAG_NON_TEXT_CONTRAST_FLOOR) {
            hi = mid
        } else {
            lo = mid
        }
    }
    return lerp(base, target, hi).copy(alpha = 1f)
}

/**
 * Applies Mattar's tonal surface hierarchy and WCAG 2.2 SC 1.4.11 outline contrast floor to any
 * base Material 3 [ColorScheme] (seed palette or Android 12+ Dynamic Color).
 *
 * - Standard dark mode preserves the base scheme's monotonic Material 3 dark neutral ladder
 *   without overwriting wallpaper-derived neutrals.
 * - AMOLED dark mode sets pure `#000000` canvas and `surfaceContainerLowest` while stepping
 *   elevated containers upward and retaining dynamic/seed hues.
 * - Light mode preserves a bright Tone 89–97 neutral ramp (no pure `#FFFFFF`) so all text and
 *   semantic accents pass WCAG 2.2 AA (>= 4.5:1).
 */
internal fun applyMattarTonalSurfaceHierarchy(
    baseScheme: ColorScheme,
    isDark: Boolean,
    isAmoled: Boolean = false,
): ColorScheme {
    val adjusted = if (isDark) {
        if (isAmoled) {
            val amoledLowest = Color(0xFF000000)
            val amoledSurface = lerp(Color(0xFF000000), baseScheme.surfaceContainerLow, 0.45f).copy(alpha = 1f)
            val amoledLow = lerp(Color(0xFF000000), baseScheme.surfaceContainer, 0.62f).copy(alpha = 1f)
            val amoledContainer = lerp(Color(0xFF000000), baseScheme.surfaceContainerHigh, 0.72f).copy(alpha = 1f)
            val amoledHigh = lerp(Color(0xFF000000), baseScheme.surfaceContainerHighest, 0.80f).copy(alpha = 1f)
            val amoledHighest = lerp(Color(0xFF000000), baseScheme.surfaceContainerHighest, 0.94f).copy(alpha = 1f)
            baseScheme.copy(
                background = amoledLowest,
                surface = amoledSurface,
                surfaceVariant = amoledHighest,
                surfaceContainerLowest = amoledLowest,
                surfaceContainerLow = amoledLow,
                surfaceContainer = amoledContainer,
                surfaceContainerHigh = amoledHigh,
                surfaceContainerHighest = amoledHighest,
                surfaceDim = amoledLowest,
            )
        } else {
            // Preserve standard dark monotonic Material 3 neutrals intact (including Dynamic Color
            // wallpaper-tinted neutrals).
            baseScheme
        }
    } else {
        val chromaticLightLowest = lerp(
            baseScheme.surfaceContainerLowest,
            baseScheme.surfaceContainerLow,
            0.25f,
        ).copy(alpha = 1f)
        val chromaticLightCard = baseScheme.surfaceContainerLow.copy(alpha = 1f)
        val chromaticLightCanvas = baseScheme.surfaceContainer.copy(alpha = 1f)
        val chromaticLightHigh = baseScheme.surfaceContainerHigh.copy(alpha = 1f)
        val chromaticLightHighest = baseScheme.surfaceContainerHighest.copy(alpha = 1f)
        baseScheme.copy(
            background = chromaticLightCanvas,
            surface = chromaticLightCard,
            surfaceContainerLowest = chromaticLightLowest,
            surfaceContainerLow = chromaticLightCard,
            surfaceContainer = chromaticLightCanvas,
            surfaceContainerHigh = chromaticLightHigh,
            surfaceContainerHighest = chromaticLightHighest,
        )
    }

    val calibratedOutline = ensureOutlineContrastFloor(
        outline = adjusted.outline,
        surfaceLow = adjusted.surfaceContainerLow,
        surfaceContainer = adjusted.surfaceContainer,
        surfaceHigh = adjusted.surfaceContainerHigh,
        surfaceHighest = adjusted.surfaceContainerHighest,
        isDark = isDark,
    )
    return if (calibratedOutline == adjusted.outline) {
        adjusted
    } else {
        adjusted.copy(outline = calibratedOutline)
    }
}

private fun isSystemAnimatorDisabled(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) <= 0f
}.getOrDefault(false)

@Composable
private fun rememberSystemReducedMotion(): Boolean {
    val context = LocalContext.current
    var systemReducedMotion by remember(context) {
        mutableStateOf(isSystemAnimatorDisabled(context))
    }

    DisposableEffect(context) {
        val resolver = context.contentResolver
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                systemReducedMotion = isSystemAnimatorDisabled(context)
            }
        }
        val registered = runCatching {
            if (uri != null) {
                resolver.registerContentObserver(uri, false, observer)
                true
            } else {
                false
            }
        }.getOrDefault(false)
        systemReducedMotion = isSystemAnimatorDisabled(context)
        onDispose {
            if (registered) {
                runCatching { resolver.unregisterContentObserver(observer) }
            }
        }
    }
    return systemReducedMotion
}

@Immutable
internal data class MattarThemeSpec(
    val isDark: Boolean = true,
    val isAmoled: Boolean = false,
    val useDynamicColor: Boolean = false,
    val accentPalette: String = AccentPalette.OCEAN_BLUE.key,
    val isProvided: Boolean = false,
)

internal val LocalMattarThemeSpec = staticCompositionLocalOf { MattarThemeSpec() }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MattarTheme(
    darkTheme: Boolean = true,
    themeMode: String? = null,
    useDynamicColor: Boolean = false,
    accentPalette: String = AccentPalette.OCEAN_BLUE.key,
    reduceMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val resolvedMode = if (themeMode != null) {
        ThemeMode.fromKey(themeMode)
    } else {
        if (darkTheme) ThemeMode.DARK else ThemeMode.LIGHT
    }

    val systemDark = isSystemInDarkTheme()
    val isDark = when (resolvedMode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
    }
    val isAmoled = resolvedMode == ThemeMode.AMOLED
    val accent = AccentPalette.fromKey(accentPalette)
    val systemReducedMotion = rememberSystemReducedMotion()
    val isReducedMotion = reduceMotion || systemReducedMotion

    val baseScheme = when {
        useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        else -> {
            buildMattarSeedColorScheme(
                accent = accent,
                isDark = isDark,
                isAmoled = isAmoled,
            )
        }
    }

    val colorScheme = applyMattarTonalSurfaceHierarchy(
        baseScheme = baseScheme,
        isDark = isDark,
        isAmoled = isAmoled,
    )
    val extendedColors = MattarExtendedColors.fromColorScheme(scheme = colorScheme, isDark = isDark)

    val view = LocalView.current
    if (!view.isInEditMode) {
        DisposableEffect(view, isDark) {
            val activity = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
                .filterIsInstance<Activity>()
                .firstOrNull()
            val window = activity?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }
            onDispose {}
        }
    }

    CompositionLocalProvider(
        LocalMattarExtendedColors provides extendedColors,
        LocalReducedMotion provides isReducedMotion,
        LocalMattarThemeSpec provides MattarThemeSpec(
            isDark = isDark,
            isAmoled = isAmoled,
            useDynamicColor = useDynamicColor,
            accentPalette = accent.key,
            isProvided = true,
        ),
    ) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = MattarMotion.motionScheme(isReducedMotion),
            typography = MattarTypography,
            shapes = MattarM3Shapes,
            content = content,
        )
    }
}

/**
 * Forces a dark Material 3 [ColorScheme] and [MattarExtendedColors] for always-dark surfaces
 * such as the live camera scanner viewfinder, while preserving the user's active accent palette
 * and Android 12+ Dynamic Color preference.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MattarDarkSurfaceTheme(
    content: @Composable () -> Unit,
) {
    val spec = LocalMattarThemeSpec.current
    val currentScheme = MaterialTheme.colorScheme
    val alreadyDark = if (spec.isProvided) spec.isDark else currentScheme.background.luminance() < 0.5f
    if (alreadyDark) {
        content()
        return
    }

    val context = LocalContext.current
    val view = LocalView.current
    if (!view.isInEditMode) {
        DisposableEffect(view, spec.isDark) {
            val activity = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
                .filterIsInstance<Activity>()
                .firstOrNull()
            val window = activity?.window
            val controller = window?.let { WindowCompat.getInsetsController(it, view) }
            controller?.apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
            onDispose {
                controller?.apply {
                    isAppearanceLightStatusBars = !spec.isDark
                    isAppearanceLightNavigationBars = !spec.isDark
                }
            }
        }
    }
    val accent = AccentPalette.fromKey(spec.accentPalette)
    val baseDarkScheme = when {
        spec.useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicDarkColorScheme(context)
        else -> buildMattarSeedColorScheme(accent = accent, isDark = true, isAmoled = spec.isAmoled)
    }
    val darkScheme = applyMattarTonalSurfaceHierarchy(
        baseScheme = baseDarkScheme,
        isDark = true,
        isAmoled = spec.isAmoled,
    )
    val darkExtended = MattarExtendedColors.fromColorScheme(scheme = darkScheme, isDark = true)
    val isReducedMotion = LocalReducedMotion.current

    CompositionLocalProvider(LocalMattarExtendedColors provides darkExtended) {
        MaterialExpressiveTheme(
            colorScheme = darkScheme,
            motionScheme = MattarMotion.motionScheme(isReducedMotion),
            typography = MaterialTheme.typography,
            shapes = MaterialTheme.shapes,
            content = content,
        )
    }
}
