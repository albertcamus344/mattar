package com.mattar.app.features.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ToolDocumentPickerCatalogTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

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
            assertEquals("Unexpected picker title for '$key'", expectedTitle, context.getString(spec.titleRes))
            if (key == "merge") {
                assertTrue("Expected multiSelect=true for 'merge'", spec.multiSelect)
            } else {
                assertFalse("Expected multiSelect=false for '$key'", spec.multiSelect)
            }
        }
        assertFalse("Interactive 'sign' opens in viewer without pre-unlock guard", ToolDocumentPickerCatalog.specFor("sign").requiresUnlock)
        assertFalse("'organize' opens in viewer without pre-unlock guard", ToolDocumentPickerCatalog.specFor("organize").requiresUnlock)
        assertTrue("'digital_sign' must require unlock before opening certificate sheet", ToolDocumentPickerCatalog.specFor("digital_sign").requiresUnlock)
        listOf("merge", "compress", "protect").forEach { key ->
            val spec = ToolDocumentPickerCatalog.specFor(key)
            assertTrue("'$key' must require unlock before opening sheet", spec.requiresUnlock)
            assertTrue("'$key' must declare an unlock action label", spec.unlockActionLabelRes != 0)
        }
    }

    @Test
    fun specFor_unknownKey_returnsFallbackTitleAndSingleSelect() {
        val spec = ToolDocumentPickerCatalog.specFor("unknown_tool")
        assertEquals(ToolDocumentPickerCatalog.FALLBACK_TITLE_RES, spec.titleRes)
        assertEquals("Select file", context.getString(spec.titleRes))
        assertFalse(spec.multiSelect)
    }
}
