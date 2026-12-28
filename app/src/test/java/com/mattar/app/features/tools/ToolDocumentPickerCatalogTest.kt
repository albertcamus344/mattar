package com.mattar.app.features.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDocumentPickerCatalogTest {
    @Test
    fun documentBackedToolKeys_coverAllElevenDocumentBackedCatalogTools() {
        val expectedKeys = ToolsCatalog.items
            .map { it.key }
            .filterNot { it == "image_pdf" }
            .toSet()
        assertEquals(11, expectedKeys.size)
        assertEquals(expectedKeys, ToolDocumentPickerCatalog.documentBackedToolKeys)
    }

    @Test
    fun specFor_returnsExpectedTitleAndMultiSelectForAllElevenTools() {
        val expectedTitles = mapOf(
            "organize" to "Select file to organize",
            "crop" to "Select file to crop",
            "merge" to "Select files to merge",
            "split" to "Select file to split",
            "compress" to "Select file to compress",
            "convert" to "Select file to convert",
            "ocr" to "Select file to scan text",
            "protect" to "Select file to protect",
            "redact" to "Select file to redact",
            "watermark" to "Select file to watermark",
            "sign" to "Select file to sign",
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
    }

    @Test
    fun specFor_unknownKey_returnsFallbackTitleAndSingleSelect() {
        val spec = ToolDocumentPickerCatalog.specFor("unknown_tool")
        assertEquals(ToolDocumentPickerCatalog.FALLBACK_TITLE, spec.title)
        assertEquals("Select file", spec.title)
        assertFalse(spec.multiSelect)
    }
}
