package com.mattar.app

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.ResourceFont
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.designsystem.theme.Inter
import com.mattar.app.designsystem.theme.LocalMattarExtendedColors
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarExtendedColors
import com.mattar.app.designsystem.theme.MattarM3Shapes
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.designsystem.theme.MattarTypography
import com.mattar.app.designsystem.theme.PlusJakartaSans
import com.mattar.app.designsystem.theme.applyMattarTonalSurfaceHierarchy
import com.mattar.app.designsystem.theme.buildMattarSeedColorScheme
import com.mattar.app.model.AccentPalette
import com.mattar.app.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThemeTokensAndContrastTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun cieTone(color: Color): Double {
        fun linear(c: Float): Double =
            if (c <= 0.04045f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        val y = 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
        return if (y <= 216.0 / 24389.0) y * (24389.0 / 27.0) else 116.0 * y.pow(1.0 / 3.0) - 16.0
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val bgOpaque = if (bg.alpha < 1f) bg.copy(alpha = 1f) else bg
        val fgOpaque = if (fg.alpha < 1f) fg.compositeOver(bgOpaque) else fg
        val l1 = fgOpaque.luminance().toDouble()
        val l2 = bgOpaque.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun cornerGeometry_matchesM3Shapes() {
        assertEquals(RoundedCornerShape(8.dp), MattarM3Shapes.extraSmall)
        assertEquals(RoundedCornerShape(12.dp), MattarM3Shapes.small)
        assertEquals(RoundedCornerShape(16.dp), MattarM3Shapes.medium)
        assertEquals(RoundedCornerShape(22.dp), MattarM3Shapes.large)
        assertEquals(RoundedCornerShape(28.dp), MattarM3Shapes.extraLarge)
    }

    @OptIn(ExperimentalTextApi::class)
    @Test
    fun variableFonts_defineWeightVariationSettings() {
        val jakartaFonts = (PlusJakartaSans as FontListFontFamily).fonts.filterIsInstance<ResourceFont>()
        val expectedJakartaWeights = listOf(
            FontWeight.Normal to 400f,
            FontWeight.Medium to 500f,
            FontWeight.SemiBold to 600f,
            FontWeight.Bold to 700f,
            FontWeight.ExtraBold to 800f,
            FontWeight.Black to 900f,
        )
        assertEquals(expectedJakartaWeights.size, jakartaFonts.size)
        expectedJakartaWeights.forEachIndexed { idx, (weight, expectedAxis) ->
            val font = jakartaFonts[idx]
            assertEquals(weight, font.weight)
            val wghtSetting = font.variationSettings.settings.firstOrNull { it.axisName == "wght" }
            assertNotNull("PlusJakartaSans weight $weight missing wght variation setting", wghtSetting)
            assertEquals(expectedAxis, wghtSetting!!.toVariationValue(null), 0.01f)
        }

        val interFonts = (Inter as FontListFontFamily).fonts.filterIsInstance<ResourceFont>()
        val expectedInterWeights = listOf(
            FontWeight.Normal to 400f,
            FontWeight.Medium to 500f,
            FontWeight.SemiBold to 600f,
            FontWeight.Bold to 700f,
        )
        assertEquals(expectedInterWeights.size, interFonts.size)
        expectedInterWeights.forEachIndexed { idx, (weight, expectedAxis) ->
            val font = interFonts[idx]
            assertEquals(weight, font.weight)
            val wghtSetting = font.variationSettings.settings.firstOrNull { it.axisName == "wght" }
            assertNotNull("Inter weight $weight missing wght variation setting", wghtSetting)
            assertEquals(expectedAxis, wghtSetting!!.toVariationValue(null), 0.01f)
        }
    }

    @Test
    fun extendedColors_lightDarkAndDynamicMeetContrast() {
        val darkScheme = buildMattarSeedColorScheme(AccentPalette.OCEAN_BLUE, isDark = true)
        val darkExtended = MattarExtendedColors.fromColorScheme(darkScheme, isDark = true)
        assertEquals(Color(0xFF34D399), darkExtended.success)
        assertEquals(Color(0xFFF7F7F5), darkExtended.documentPaper)
        assertTrue(darkExtended.border.alpha > 0.05f)
        assertTrue(darkExtended.borderStrong.alpha > darkExtended.border.alpha)

        val lightScheme = buildMattarSeedColorScheme(AccentPalette.OCEAN_BLUE, isDark = false)
        val lightExtended = MattarExtendedColors.fromColorScheme(lightScheme, isDark = false)
        assertEquals(Color(0xFF046C4E), lightExtended.success)
        assertEquals(Color(0xFFF7F7F5), lightExtended.documentPaper)
        assertTrue(lightExtended.border.alpha > 0.05f)
        assertTrue(lightExtended.borderStrong.alpha > lightExtended.border.alpha)

        val customDynamicLight = applyMattarTonalSurfaceHierarchy(
            baseScheme = lightColorScheme(primary = Color(0xFF1D4ED8)),
            isDark = false,
        )
        val dynamicExtended = MattarExtendedColors.fromColorScheme(customDynamicLight, isDark = false)
        assertEquals(Color(0xFF046C4E), dynamicExtended.success)
        assertEquals(Color(0xFFF7F7F5), dynamicExtended.documentPaper)
    }

    @Test
    fun materialYouSeedPalettes_lightDarkAmoledSwitching() {
        AccentPalette.entries.forEach { palette ->
            val lightScheme = buildMattarSeedColorScheme(
                accent = palette,
                isDark = false,
                isAmoled = false,
            )
            assertEquals(Color(palette.lightPrimaryArgb), lightScheme.primary)
            assertNotEquals(Color.White, lightScheme.surfaceContainerLowest)
            assertNotEquals(Color.White, lightScheme.surfaceContainerLow)

            val darkScheme = buildMattarSeedColorScheme(
                accent = palette,
                isDark = true,
                isAmoled = false,
            )
            assertEquals(Color(palette.darkPrimaryArgb), darkScheme.primary)
            assertNotEquals(Color.Black, darkScheme.surfaceContainerLow)
            assertNotEquals(Color.Black, darkScheme.background)

            val amoledScheme = buildMattarSeedColorScheme(
                accent = palette,
                isDark = true,
                isAmoled = true,
            )
            assertEquals(Color(0xFF000000), amoledScheme.background)
            assertEquals(Color(0xFF000000), amoledScheme.surfaceContainerLowest)
            assertEquals(Color(palette.darkPrimaryArgb), amoledScheme.primary)
        }
    }

    @Test
    fun darkMode_increasesM3ElevationMonotonically() {
        AccentPalette.entries.forEach { palette ->
            listOf(false, true).forEach { isAmoled ->
                val scheme = applyMattarTonalSurfaceHierarchy(
                    baseScheme = buildMattarSeedColorScheme(
                        accent = palette,
                        isDark = true,
                        isAmoled = isAmoled,
                    ),
                    isDark = true,
                    isAmoled = isAmoled,
                )

                val lowest = cieTone(scheme.surfaceContainerLowest)
                val bg = cieTone(scheme.background)
                val surface = cieTone(scheme.surface)
                val low = cieTone(scheme.surfaceContainerLow)
                val container = cieTone(scheme.surfaceContainer)
                val high = cieTone(scheme.surfaceContainerHigh)
                val highest = cieTone(scheme.surfaceContainerHighest)

                if (!isAmoled) {
                    assertNotEquals(Color.Black, scheme.surfaceContainerLowest)
                    assertNotEquals(Color.Black, scheme.background)
                } else {
                    assertEquals(Color(0xFF000000), scheme.background)
                    assertEquals(Color(0xFF000000), scheme.surfaceContainerLowest)
                }

                assertTrue(
                    "Expected monotonic dark elevation for ${palette.key} (amoled=$isAmoled): " +
                        "lowest=$lowest <= bg=$bg <= surface=$surface <= low=$low <= container=$container <= high=$high <= highest=$highest",
                    lowest <= bg + 1e-6 &&
                        bg <= surface + 1e-6 &&
                        surface <= low + 1e-6 &&
                        low <= container + 1e-6 &&
                        container <= high + 1e-6 &&
                        high <= highest + 1e-6,
                )
                assertTrue(
                    "Elevated cards/dialogs must rise above canvas for ${palette.key} (amoled=$isAmoled)",
                    low > bg && high > container,
                )
            }
        }
    }

    @Test
    fun dynamicDarkScheme_preservesWallpaperNeutralsAndSupportsAmoled() {
        // Synthetic warm-olive wallpaper dynamic dark color scheme
        val syntheticDynamicDark = darkColorScheme(
            primary = Color(0xFFB8D18A),
            background = Color(0xFF13140E),
            surface = Color(0xFF13140E),
            surfaceContainerLowest = Color(0xFF0E0F09),
            surfaceContainerLow = Color(0xFF1B1C16),
            surfaceContainer = Color(0xFF1F201A),
            surfaceContainerHigh = Color(0xFF2A2B24),
            surfaceContainerHighest = Color(0xFF35362E),
            outline = Color(0xFF45483D), // intentionally below 3:1 to verify contrast floor
        )

        val standardDark = applyMattarTonalSurfaceHierarchy(
            baseScheme = syntheticDynamicDark,
            isDark = true,
            isAmoled = false,
        )
        assertEquals(syntheticDynamicDark.surfaceContainerLowest, standardDark.surfaceContainerLowest)
        assertEquals(syntheticDynamicDark.background, standardDark.background)
        assertEquals(syntheticDynamicDark.surface, standardDark.surface)
        assertEquals(syntheticDynamicDark.surfaceContainerLow, standardDark.surfaceContainerLow)
        assertEquals(syntheticDynamicDark.surfaceContainer, standardDark.surfaceContainer)
        assertEquals(syntheticDynamicDark.surfaceContainerHigh, standardDark.surfaceContainerHigh)
        assertEquals(syntheticDynamicDark.surfaceContainerHighest, standardDark.surfaceContainerHighest)

        val amoledDynamic = applyMattarTonalSurfaceHierarchy(
            baseScheme = syntheticDynamicDark,
            isDark = true,
            isAmoled = true,
        )
        assertEquals(Color(0xFF000000), amoledDynamic.background)
        assertEquals(Color(0xFF000000), amoledDynamic.surfaceContainerLowest)
        assertEquals(syntheticDynamicDark.primary, amoledDynamic.primary)
        assertTrue(cieTone(amoledDynamic.surfaceContainerLow) > cieTone(amoledDynamic.background))
        assertTrue(cieTone(amoledDynamic.surfaceContainerHigh) > cieTone(amoledDynamic.surfaceContainerLow))
    }

    @Test
    fun wcagAA_all384SemanticPairsAcrossAllPalettesPass() {
        var checkedPairs = 0
        val failures = mutableListOf<String>()

        AccentPalette.entries.forEach { palette ->
            listOf(false, true).forEach { isDark ->
                val scheme = applyMattarTonalSurfaceHierarchy(
                    baseScheme = buildMattarSeedColorScheme(
                        accent = palette,
                        isDark = isDark,
                        isAmoled = false,
                    ),
                    isDark = isDark,
                    isAmoled = false,
                )
                val extended = MattarExtendedColors.fromColorScheme(scheme, isDark)
                val mode = if (isDark) "DARK" else "LIGHT"

                val surfaces = listOf(
                    "surfaceContainerLow" to scheme.surfaceContainerLow,
                    "surfaceContainer" to scheme.surfaceContainer,
                    "surfaceContainerHigh" to scheme.surfaceContainerHigh,
                    "surfaceContainerHighest" to scheme.surfaceContainerHighest,
                )
                val foregrounds = listOf(
                    "onSurface" to scheme.onSurface,
                    "onSurfaceVariant" to scheme.onSurfaceVariant,
                    "primary" to scheme.primary,
                    "secondary" to scheme.secondary,
                    "error" to scheme.error,
                    "success" to extended.success,
                )
                surfaces.forEach { (surfName, surfColor) ->
                    foregrounds.forEach { (fgName, fgColor) ->
                        checkedPairs++
                        val ratio = contrastRatio(fgColor, surfColor)
                        if (ratio < 4.5) {
                            failures += "${palette.key}/$mode $fgName on $surfName = ${"%.2f".format(ratio)}:1"
                        }
                    }
                }

                val pairedRoles = listOf(
                    "onPrimary/primary" to (scheme.onPrimary to scheme.primary),
                    "onPrimaryContainer/primaryContainer" to (scheme.onPrimaryContainer to scheme.primaryContainer),
                    "onSecondary/secondary" to (scheme.onSecondary to scheme.secondary),
                    "onSecondaryContainer/secondaryContainer" to (scheme.onSecondaryContainer to scheme.secondaryContainer),
                    "onTertiary/tertiary" to (scheme.onTertiary to scheme.tertiary),
                    "onTertiaryContainer/tertiaryContainer" to (scheme.onTertiaryContainer to scheme.tertiaryContainer),
                    "onError/error" to (scheme.onError to scheme.error),
                    "onErrorContainer/errorContainer" to (scheme.onErrorContainer to scheme.errorContainer),
                )
                pairedRoles.forEach { (label, pair) ->
                    checkedPairs++
                    val ratio = contrastRatio(pair.first, pair.second)
                    if (ratio < 4.5) {
                        failures += "${palette.key}/$mode $label = ${"%.2f".format(ratio)}:1"
                    }
                }
            }
        }

        assertEquals(384, checkedPairs)
        assertTrue("WCAG 2.2 AA contrast failures:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    @Test
    fun wcagSC1411_outlineAndBorderStrongMeet3To1AcrossAllPalettesAndDynamic() {
        val failures = mutableListOf<String>()

        fun verifyScheme(label: String, scheme: ColorScheme, isDark: Boolean) {
            val extended = MattarExtendedColors.fromColorScheme(scheme, isDark)
            val surfaces = listOf(
                "surfaceContainerLow" to scheme.surfaceContainerLow,
                "surfaceContainer" to scheme.surfaceContainer,
                "surfaceContainerHigh" to scheme.surfaceContainerHigh,
                "surfaceContainerHighest" to scheme.surfaceContainerHighest,
            )
            surfaces.forEach { (surfName, surfColor) ->
                val outlineRatio = contrastRatio(scheme.outline, surfColor)
                if (outlineRatio < 3.0) {
                    failures += "$label outline on $surfName = ${"%.2f".format(outlineRatio)}:1"
                }
                val borderStrongRatio = contrastRatio(extended.borderStrong, surfColor)
                if (borderStrongRatio < 3.0) {
                    failures += "$label borderStrong on $surfName = ${"%.2f".format(borderStrongRatio)}:1"
                }
            }
        }

        AccentPalette.entries.forEach { palette ->
            val light = applyMattarTonalSurfaceHierarchy(
                buildMattarSeedColorScheme(palette, isDark = false, isAmoled = false),
                isDark = false,
            )
            verifyScheme("${palette.key}/LIGHT", light, isDark = false)

            val dark = applyMattarTonalSurfaceHierarchy(
                buildMattarSeedColorScheme(palette, isDark = true, isAmoled = false),
                isDark = true,
            )
            verifyScheme("${palette.key}/DARK", dark, isDark = true)

            val amoled = applyMattarTonalSurfaceHierarchy(
                buildMattarSeedColorScheme(palette, isDark = true, isAmoled = true),
                isDark = true,
                isAmoled = true,
            )
            verifyScheme("${palette.key}/AMOLED", amoled, isDark = true)
        }

        // Synthetic low-contrast dynamic inputs (both dark and light)
        val lowContrastDynamicDark = applyMattarTonalSurfaceHierarchy(
            baseScheme = darkColorScheme(outline = Color(0xFF3A3F47)),
            isDark = true,
        )
        verifyScheme("DYNAMIC/DARK", lowContrastDynamicDark, isDark = true)

        val lowContrastDynamicLight = applyMattarTonalSurfaceHierarchy(
            baseScheme = lightColorScheme(outline = Color(0xFFBAC2CC)),
            isDark = false,
        )
        verifyScheme("DYNAMIC/LIGHT", lowContrastDynamicLight, isDark = false)

        assertTrue("WCAG 2.2 SC 1.4.11 non-text contrast failures:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    @Test
    fun mattarTheme_providesM3TokensInLightDarkAmoledAndDynamicModes() {
        var lightCapturedScheme: ColorScheme? = null
        var lightCapturedExtended: MattarExtendedColors? = null
        var darkCapturedScheme: ColorScheme? = null
        var darkCapturedExtended: MattarExtendedColors? = null
        var amoledCapturedScheme: ColorScheme? = null
        var amoledDynamicCapturedScheme: ColorScheme? = null
        var dynamicCapturedScheme: ColorScheme? = null
        var dynamicCapturedExtended: MattarExtendedColors? = null
        var shapesMatch = false
        var typographyMatch = false

        composeRule.setContent {
            MattarTheme(
                themeMode = ThemeMode.LIGHT.key,
                useDynamicColor = false,
                accentPalette = AccentPalette.OCEAN_BLUE.key,
            ) {
                lightCapturedScheme = MaterialTheme.colorScheme
                lightCapturedExtended = LocalMattarExtendedColors.current
                shapesMatch = MaterialTheme.shapes == MattarM3Shapes
                typographyMatch = MaterialTheme.typography == MattarTypography
            }
            MattarTheme(
                themeMode = ThemeMode.DARK.key,
                useDynamicColor = false,
                accentPalette = AccentPalette.OCEAN_BLUE.key,
            ) {
                darkCapturedScheme = MaterialTheme.colorScheme
                darkCapturedExtended = LocalMattarExtendedColors.current
            }
            MattarTheme(
                themeMode = ThemeMode.AMOLED.key,
                useDynamicColor = false,
                accentPalette = AccentPalette.OCEAN_BLUE.key,
            ) {
                amoledCapturedScheme = MaterialTheme.colorScheme
            }
            MattarTheme(
                themeMode = ThemeMode.AMOLED.key,
                useDynamicColor = true,
                accentPalette = AccentPalette.OCEAN_BLUE.key,
            ) {
                amoledDynamicCapturedScheme = MaterialTheme.colorScheme
            }
            MattarTheme(
                themeMode = ThemeMode.LIGHT.key,
                useDynamicColor = true,
                accentPalette = AccentPalette.OCEAN_BLUE.key,
            ) {
                dynamicCapturedScheme = MaterialTheme.colorScheme
                dynamicCapturedExtended = LocalMattarExtendedColors.current
            }
        }
        composeRule.waitForIdle()

        assertTrue("MaterialTheme.shapes must resolve to MattarM3Shapes", shapesMatch)
        assertTrue("MaterialTheme.typography must resolve to MattarTypography", typographyMatch)

        val lightScheme = requireNotNull(lightCapturedScheme)
        val darkScheme = requireNotNull(darkCapturedScheme)
        val amoledScheme = requireNotNull(amoledCapturedScheme)
        val amoledDynamicScheme = requireNotNull(amoledDynamicCapturedScheme)
        val dynamicScheme = requireNotNull(dynamicCapturedScheme)

        assertTrue(cieTone(lightScheme.background) > 88.0)
        assertTrue(cieTone(lightScheme.surfaceContainerLow) > cieTone(lightScheme.surfaceContainer))
        assertTrue(cieTone(lightScheme.surfaceContainer) > cieTone(lightScheme.surfaceContainerHigh))
        assertEquals(Color(0xFF046C4E), requireNotNull(lightCapturedExtended).success)

        assertTrue(cieTone(darkScheme.surfaceContainerLowest) <= cieTone(darkScheme.background))
        assertTrue(cieTone(darkScheme.background) < cieTone(darkScheme.surfaceContainerLow))
        assertTrue(cieTone(darkScheme.surfaceContainerLow) < cieTone(darkScheme.surfaceContainer))
        assertTrue(cieTone(darkScheme.surfaceContainer) < cieTone(darkScheme.surfaceContainerHigh))
        assertEquals(Color(0xFF34D399), requireNotNull(darkCapturedExtended).success)

        assertEquals(Color(0xFF000000), amoledScheme.background)
        assertEquals(Color(0xFF000000), amoledScheme.surfaceContainerLowest)
        assertEquals(Color(0xFF000000), amoledDynamicScheme.background)
        assertEquals(Color(0xFF000000), amoledDynamicScheme.surfaceContainerLowest)

        assertTrue(cieTone(dynamicScheme.background) > 75.0)
        assertEquals(Color(0xFF046C4E), requireNotNull(dynamicCapturedExtended).success)
    }

    @Test
    fun localReducedMotion_reflectsInAppPreferenceAndSystemAnimatorDurationScale() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val originalScale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        try {
            Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            var defaultReduced: Boolean? = null
            var inAppReduced: Boolean? = null

            composeRule.setContent {
                MattarTheme(reduceMotion = false) {
                    defaultReduced = LocalReducedMotion.current
                }
                MattarTheme(reduceMotion = true) {
                    inAppReduced = LocalReducedMotion.current
                }
            }
            composeRule.waitForIdle()

            assertFalse("Default reduced motion should be false", requireNotNull(defaultReduced))
            assertTrue("In-app reduceMotion=true should enable LocalReducedMotion", requireNotNull(inAppReduced))

            // Simulate Android Remove animations (ANIMATOR_DURATION_SCALE == 0f)
            Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            context.contentResolver.notifyChange(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                null,
            )
            composeRule.waitForIdle()
            assertTrue("System ANIMATOR_DURATION_SCALE=0f should enable LocalReducedMotion", requireNotNull(defaultReduced))
        } finally {
            Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, originalScale)
        }
    }
}
