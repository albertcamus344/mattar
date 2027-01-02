package com.mattar.app.features.viewer.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class ContentFormatBarTest {
    @Test
    fun resolveDisplayFontName_mapsStandardAndCustomFonts() {
        assertEquals("Helvetica", resolveDisplayFontName("Helvetica", "Helvetica"))
        assertEquals("Times", resolveDisplayFontName("Times-Roman", "Helvetica"))
        assertEquals("Courier", resolveDisplayFontName("Courier", "Helvetica"))
        assertEquals("Inter", resolveDisplayFontName("Inter", "Helvetica"))
        assertEquals("Noto Sans", resolveDisplayFontName("NotoSans", "Helvetica"))
        assertEquals("LiberationSans", resolveDisplayFontName("", "LiberationSans"))
    }

    @Test
    fun resolvePresetLabel_matchesTypographyScaleAndBoldState() {
        assertEquals("Title", resolvePresetLabel(TextFormattingState(fontSize = 22f, isBold = true)))
        assertEquals("Heading 1", resolvePresetLabel(TextFormattingState(fontSize = 18f, isBold = true)))
        assertEquals("Heading 2", resolvePresetLabel(TextFormattingState(fontSize = 15f, isBold = true)))
        assertEquals("Normal text", resolvePresetLabel(TextFormattingState(fontSize = 14f, isBold = false)))
        assertEquals("Caption", resolvePresetLabel(TextFormattingState(fontSize = 10f, isBold = false)))
        assertEquals("Normal text", resolvePresetLabel(TextFormattingState(fontSize = 22f, isBold = false)))
    }

    @Test
    fun textStylePresets_roundTripThroughResolvePresetLabel() {
        for (preset in textStylePresets) {
            val resolved = resolvePresetLabel(
                TextFormattingState(
                    fontSize = preset.fontSizePt,
                    isBold = preset.isBold,
                ),
            )
            assertEquals("Preset ${preset.label} must round-trip through resolvePresetLabel", preset.label, resolved)
        }
    }
}
