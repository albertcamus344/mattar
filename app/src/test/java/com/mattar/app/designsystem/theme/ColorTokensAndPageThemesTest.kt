package com.mattar.app.designsystem.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.components.DocumentGridCard
import com.mattar.app.designsystem.components.DocumentRow
import com.mattar.app.features.viewer.LiveAddTextOverlay
import com.mattar.app.features.viewer.NewTextDraft
import com.mattar.app.features.viewer.ViewSettingsSheet
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.viewport.PageGeometry
import com.mattar.app.features.viewer.viewport.PageOverlayHostScopeImpl
import com.mattar.app.model.AccentPalette
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfViewLayoutMode
import com.mattar.app.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class ColorTokensAndPageThemesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val bgOpaque = if (bg.alpha < 1f) bg.copy(alpha = 1f) else bg
        val fgOpaque = if (fg.alpha < 1f) fg.compositeOver(bgOpaque) else fg
        val l1 = fgOpaque.luminance().toDouble()
        val l2 = bgOpaque.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun selectionOutline_isDarkAwareDynamicAwareAndMeets3To1AcrossAllThemes() {
        val failures = mutableListOf<String>()

        fun verifySelectionOutline(label: String, scheme: ColorScheme, isDark: Boolean): Color {
            val extended = MattarExtendedColors.fromColorScheme(scheme, isDark)
            val surfaces = listOf(
                "surfaceContainerLow" to scheme.surfaceContainerLow,
                "surfaceContainer" to scheme.surfaceContainer,
                "surfaceContainerHigh" to scheme.surfaceContainerHigh,
                "surfaceContainerHighest" to scheme.surfaceContainerHighest,
            )
            surfaces.forEach { (surfName, surfColor) ->
                val ratio = contrastRatio(extended.selectionOutline, surfColor)
                if (ratio < 3.0) {
                    failures += "$label selectionOutline on $surfName = ${"%.2f".format(ratio)}:1"
                }
            }
            return extended.selectionOutline
        }

        AccentPalette.entries.forEach { palette ->
            val lightScheme = applyMattarTonalSurfaceHierarchy(
                buildMattarSeedColorScheme(palette, isDark = false, isAmoled = false),
                isDark = false,
            )
            val darkScheme = applyMattarTonalSurfaceHierarchy(
                buildMattarSeedColorScheme(palette, isDark = true, isAmoled = false),
                isDark = true,
            )
            val amoledScheme = applyMattarTonalSurfaceHierarchy(
                buildMattarSeedColorScheme(palette, isDark = true, isAmoled = true),
                isDark = true,
                isAmoled = true,
            )

            val lightOutline = verifySelectionOutline("${palette.key}/LIGHT", lightScheme, isDark = false)
            val darkOutline = verifySelectionOutline("${palette.key}/DARK", darkScheme, isDark = true)
            val amoledOutline = verifySelectionOutline("${palette.key}/AMOLED", amoledScheme, isDark = true)

            assertNotEquals(
                "selectionOutline must adapt between Light and Dark for ${palette.key}",
                lightOutline,
                darkOutline,
            )
            assertEquals(lightScheme.primary, lightOutline)
            assertEquals(darkScheme.primary, darkOutline)
            assertEquals(amoledScheme.primary, amoledOutline)
        }

        // Dynamic color schemes with distinct custom primaries (including intentionally low-contrast primary)
        val dynamicLight = applyMattarTonalSurfaceHierarchy(
            baseScheme = lightColorScheme(primary = Color(0xFF8B5CF6)),
            isDark = false,
        )
        val dynamicDark = applyMattarTonalSurfaceHierarchy(
            baseScheme = darkColorScheme(primary = Color(0xFF2B2F3A)),
            isDark = true,
        )
        val dynLightOutline = verifySelectionOutline("DYNAMIC/LIGHT", dynamicLight, isDark = false)
        val dynDarkOutline = verifySelectionOutline("DYNAMIC/DARK", dynamicDark, isDark = true)
        assertNotEquals(dynLightOutline, dynDarkOutline)

        assertTrue(
            "selectionOutline WCAG 2.2 SC 1.4.11 failures:\n${failures.joinToString("\n")}",
            failures.isEmpty(),
        )
    }

    @Test
    fun pdfPageThemeTokens_meetWcagContrastAndMatchSwatchPreviews() {
        val failures = mutableListOf<String>()

        PdfPageColorTheme.entries.forEach { theme ->
            val tokens = PdfPageThemeTokens.forTheme(theme)

            assertEquals(
                "Swatch preview must exactly match pageContainer for $theme",
                tokens.pageContainer,
                tokens.swatchPreview,
            )
            assertNotEquals(
                "Active search highlight must differ from passive highlight for $theme",
                tokens.searchHighlightFill,
                tokens.activeSearchHighlightFill,
            )

            val errorTextRatio = contrastRatio(tokens.renderErrorText, tokens.pageContainer)
            if (errorTextRatio < 4.5) {
                failures += "$theme renderErrorText on pageContainer = ${"%.2f".format(errorTextRatio)}:1 (< 4.5)"
            }

            val expectedPdfText = if (theme == PdfPageColorTheme.NIGHT_INVERT) Color.White else Color.Black
            val passiveBg = tokens.searchHighlightFill.compositeOver(tokens.pageContainer)
            val passiveTextRatio = contrastRatio(expectedPdfText, passiveBg)
            if (passiveTextRatio < 4.5) {
                failures += "$theme PDF text under searchHighlightFill = ${"%.2f".format(passiveTextRatio)}:1 (< 4.5)"
            }

            val activeBg = tokens.activeSearchHighlightFill.compositeOver(tokens.pageContainer)
            val activeTextRatio = contrastRatio(expectedPdfText, activeBg)
            if (activeTextRatio < 4.5) {
                failures += "$theme PDF text under activeSearchHighlightFill = ${"%.2f".format(activeTextRatio)}:1 (< 4.5)"
            }

            val strokeRatio = contrastRatio(tokens.activeSearchHighlightStroke, tokens.pageContainer)
            if (strokeRatio < 3.0) {
                failures += "$theme activeSearchHighlightStroke on pageContainer = ${"%.2f".format(strokeRatio)}:1 (< 3.0)"
            }
        }

        assertTrue(
            "PdfPageThemeTokens WCAG contrast failures:\n${failures.joinToString("\n")}",
            failures.isEmpty(),
        )
    }

    @Test
    fun contrastInkFor_meetsWcagAAAcrossLightDarkSaturatedAndMidGrayColors() {
        val sampleBackgrounds = listOf(
            Color.White,
            Color.Black,
            Color(0xFFFEF08A), // light yellow note
            Color(0xFFBAE6FD), // sky blue note
            Color(0xFFA7F3D0), // emerald note
            Color(0xFFFECDD3), // rose note
            Color(0xFF0F172A), // dark navy
            Color(0xFF1E3A8A), // deep blue
            Color(0xFF7C3AED), // violet
            Color(0xFFDC2626), // red
            Color(0xFF10B981), // emerald
            Color(0xFFF59E0B), // amber
            Color(0xFF757575), // mid-gray near crossover
            Color(0xFF767676), // mid-gray at crossover
            Color(0xFF777777), // mid-gray above crossover
            Color(0xFF808080), // neutral gray
        )

        sampleBackgrounds.forEach { bg ->
            val ink = contrastInkFor(bg)
            val ratio = contrastRatio(ink, bg)
            assertTrue(
                "contrastInkFor($bg) returned $ink with contrast ${"%.2f".format(ratio)}:1 (< 4.5)",
                ratio >= 4.5,
            )
        }

        // Light backgrounds select dark ink; dark backgrounds select light ink.
        assertTrue(contrastInkFor(Color(0xFFFEF08A)).luminance() < 0.1f)
        assertTrue(contrastInkFor(Color(0xFF0F172A)).luminance() > 0.9f)
    }

    @Test
    fun onDocumentPaperVariant_meetsWcagAAOverTranslucentPaperOnAllPageThemes() {
        val backgrounds = listOf(
            "Day" to PdfPageThemeTokens.Day.pageContainer,
            "Sepia" to PdfPageThemeTokens.Sepia.pageContainer,
            "NightInvert" to PdfPageThemeTokens.NightInvert.pageContainer,
            "AMOLED" to Color.Black,
        )

        listOf(MattarExtendedColors.DefaultLight, MattarExtendedColors.DefaultDark).forEach { extended ->
            val opaqueRatio = contrastRatio(extended.onDocumentPaperVariant, extended.documentPaper)
            assertTrue(
                "onDocumentPaperVariant on opaque documentPaper = ${"%.2f".format(opaqueRatio)}:1 (< 4.5)",
                opaqueRatio >= 4.5,
            )
            backgrounds.forEach { (label, pageBg) ->
                val effectiveBg = extended.documentPaper.copy(alpha = 0.88f).compositeOver(pageBg)
                val ratio = contrastRatio(extended.onDocumentPaperVariant, effectiveBg)
                assertTrue(
                    "onDocumentPaperVariant on 88% documentPaper over $label = ${"%.2f".format(ratio)}:1 (< 4.5)",
                    ratio >= 4.5,
                )
            }
        }
    }

    @Test
    fun reflowMatchColors_meetWcagAAAcrossAllPageThemes() {
        val themes = listOf(
            "Day" to PdfPageThemeTokens.Day,
            "Sepia" to PdfPageThemeTokens.Sepia,
            "NightInvert" to PdfPageThemeTokens.NightInvert,
        )

        themes.forEach { (label, tokens) ->
            val normalRatio = contrastRatio(tokens.reflowMatchForeground, tokens.reflowMatchBackground)
            assertTrue(
                "$label reflow match foreground/background contrast = ${"%.2f".format(normalRatio)}:1 (< 4.5)",
                normalRatio >= 4.5,
            )
            val activeRatio = contrastRatio(tokens.reflowActiveMatchForeground, tokens.reflowActiveMatchBackground)
            assertTrue(
                "$label reflow active match foreground/background contrast = ${"%.2f".format(activeRatio)}:1 (< 4.5)",
                activeRatio >= 4.5,
            )
        }
    }

    @Test
    fun signaturePalette_isNonEmptyAndHasUniqueSwatches() {
        val palette = MattarEditorSwatches.signaturePalette
        assertTrue("signaturePalette must not be empty", palette.isNotEmpty())
        assertEquals(
            "signaturePalette ARGB values must be unique",
            palette.size,
            palette.map { it.argb }.distinct().size,
        )
        assertEquals(
            "signaturePalette labels must be unique",
            palette.size,
            palette.map { it.label }.distinct().size,
        )
        assertTrue(
            "signaturePalette labels must be non-blank",
            palette.all { it.label.isNotBlank() },
        )
    }

    @Test
    fun viewSettingsSheet_switchesAllPageThemesInLightAndDark() {
        var selectedTheme = PdfPageColorTheme.DAY

        composeRule.setContent {
            MattarTheme(themeMode = ThemeMode.DARK.key) {
                ViewSettingsSheet(
                    pageColorTheme = selectedTheme,
                    layoutMode = PdfViewLayoutMode.CONTINUOUS_VERTICAL,
                    fitToWidthLocked = false,
                    onPageColorThemeChange = { selectedTheme = it },
                    onLayoutModeChange = {},
                    onFitToWidthLockedChange = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("view_theme_day").assertIsDisplayed()
        composeRule.onNodeWithTag("view_theme_sepia").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(PdfPageColorTheme.SEPIA, selectedTheme)

        composeRule.onNodeWithTag("view_theme_night_invert").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(PdfPageColorTheme.NIGHT_INVERT, selectedTheme)
    }

    @Test
    fun liveAddTextOverlay_rendersPlaceholderWithAndWithoutHighlightInDarkTheme() {
        val plainDraft = NewTextDraft(
            pageIndex = 0,
            xPt = 24f,
            yPt = 60f,
            widthPt = 180f,
            text = "",
            formatting = TextFormattingState(fontSize = 14f, highlightColor = null),
        )
        val darkHighlightDraft = plainDraft.copy(
            yPt = 160f,
            formatting = TextFormattingState(fontSize = 14f, highlightColor = 0xFF0F172A.toInt()),
        )

        composeRule.setContent {
            MattarTheme(themeMode = ThemeMode.DARK.key) {
                val density = LocalDensity.current
                val hostScope = PageOverlayHostScopeImpl(
                    pageIndex = 0,
                    pageWidthDp = 320.dp,
                    pageHeightDp = 440.dp,
                    scaleFactor = 1f,
                    zoom = 1f,
                    density = density,
                    geometry = PageGeometry(pageIndex = 0, widthPt = 320f, heightPt = 440f),
                )
                Box(Modifier.size(320.dp, 440.dp)) {
                    LiveAddTextOverlay(
                        draft = plainDraft,
                        hostScope = hostScope,
                        onDraftChange = {},
                    )
                    LiveAddTextOverlay(
                        draft = darkHighlightDraft,
                        hostScope = hostScope,
                        onDraftChange = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("Type here…", useUnmergedTree = true).assertCountEquals(2)
    }

    @Test
    fun documentCards_renderSelectedAndFallbackStatesInLightAndDark() {
        val doc = PdfDocument(
            id = "doc-1",
            name = "Quarterly Report.pdf",
            filePath = "/tmp/quarterly.pdf",
            sizeBytes = 204800L,
            pageCount = 12,
            addedAt = 1_700_000_000_000L,
            modifiedAt = 1_700_000_000_000L,
            thumbnailPath = null,
        )

        composeRule.setContent {
            Column(Modifier.fillMaxSize()) {
                MattarTheme(themeMode = ThemeMode.LIGHT.key) {
                    DocumentRow(
                        doc = doc,
                        isSelectMode = true,
                        isSelected = true,
                        onOpen = {},
                        onToggleSelect = {},
                    )
                }
                MattarTheme(themeMode = ThemeMode.DARK.key) {
                    DocumentGridCard(
                        doc = doc.copy(id = "doc-2", name = "Design Spec.pdf"),
                        isSelectMode = true,
                        isSelected = true,
                        onOpen = {},
                        onToggleSelect = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Quarterly Report").assertIsDisplayed()
        composeRule.onNodeWithText("Design Spec").assertIsDisplayed()
    }
}
