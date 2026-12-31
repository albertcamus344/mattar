package com.mattar.app.features.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDocumentPickerCatalogTest {
    @Test
    fun documentBackedToolKeys_coverAllThirteenDocumentBackedCatalogTools() {
        val expectedKeys = ToolsCatalog.items
            .map { it.key }
            .filterNot { it == "image_pdf" }
            .toSet()
        assertEquals(13, expectedKeys.size)
        assertEquals(expectedKeys, ToolDocumentPickerCatalog.documentBackedToolKeys)
    }

    @Test
    fun specFor_returnsExpectedTitleAndMultiSelectForAllThirteenTools() {
        val expectedTitles = mapOf(
            "organize" to "Select file to organize",
            "crop" to "Select file to crop",
            "merge" to "Select files to merge",
            "split" to "Select file to split",
            "compress" to "Select file to compress",
            "convert" to "Select file to convert",
            "ocr" to "Select file to scan text",
            "protect" to "Select file to protect",
            "unlock" to "Select file to unlock",
            "redact" to "Select file to redact",
            "watermark" to "Select file to watermark",
            "sign" to "Select file to sign",
            "digital_sign" to "Select file to certify",
        )

        expectedTitles.forEach { (key, expectedTitle) ->
            val spec = ToolDocumentPickerCatalog.specFor(key)
            assertEquals("Unexpected picker title for '$key'", expectedTitle, spec.title)
            if (key == "merge") {
                assertTrue("Expected multiSelect=true for 'merge'", spec.multiSelect)
            } else {
                assertFalse("Expected multiSelect=false for '$key'", spec.multiSelect)
            }
        }
        assertFalse("Interactive 'sign' opens in viewer without pre-unlock guard", ToolDocumentPickerCatalog.specFor("sign").requiresUnlock)
        assertTrue("'digital_sign' must require unlock before opening certificate sheet", ToolDocumentPickerCatalog.specFor("digital_sign").requiresUnlock)
    }

    @Test
    fun specFor_unknownKey_returnsFallbackTitleAndSingleSelect() {
        val spec = ToolDocumentPickerCatalog.specFor("unknown_tool")
        assertEquals(ToolDocumentPickerCatalog.FALLBACK_TITLE, spec.title)
        assertEquals("Select file", spec.title)
        assertFalse(spec.multiSelect)
    }
}
