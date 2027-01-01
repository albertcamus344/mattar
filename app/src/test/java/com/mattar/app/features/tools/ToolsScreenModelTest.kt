package com.mattar.app.features.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsScreenModelTest {
    private fun filterTools(query: String): List<ToolItem> {
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) return ToolsCatalog.items
        return ToolsCatalog.items.filter {
            it.title.lowercase().contains(trimmed) ||
                it.subtitle.lowercase().contains(trimmed) ||
                it.category.lowercase().contains(trimmed)
        }
    }

    @Test
    fun catalogSize_exactlyThirteenDocumentBackedTools() {
        assertEquals(13, ToolsCatalog.items.size)
        val keys = ToolsCatalog.items.map { it.key }
        assertFalse("image_pdf must live on Create instead of ToolsCatalog", keys.contains("image_pdf"))
        assertTrue("convert must remain in ToolsCatalog", keys.contains("convert"))
        assertTrue("merge must remain in ToolsCatalog", keys.contains("merge"))
    }

    @Test
    fun categories_matchExactFourSingleConceptSections() {
        val categories = ToolsCatalog.categories
        assertEquals(
            listOf("Pages", "Convert", "Security", "Sign"),
            categories,
        )
        val combinedWordRegex = Regex("\\band\\b", RegexOption.IGNORE_CASE)
        for (cat in categories) {
            assertFalse("Category '$cat' must not contain an ampersand", cat.contains('&'))
            assertFalse("Category '$cat' must not combine concepts with 'and'", combinedWordRegex.containsMatchIn(cat))
        }
        val compressTool = ToolsCatalog.items.first { it.key == "compress" }
        assertEquals("Pages", compressTool.category)
    }

    @Test
    fun catalog_removesRotateAndIncludesCrop() {
        val keys = ToolsCatalog.items.map { it.key }
        assertFalse("Rotate tool must be removed from Tools catalog", keys.contains("rotate"))
        assertTrue("Crop tool must be present in Tools catalog", keys.contains("crop"))
        val cropTool = ToolsCatalog.items.first { it.key == "crop" }
        assertEquals("Crop", cropTool.title)
        assertEquals("Pages", cropTool.category)
    }

    @Test
    fun aestheticPurity_zeroAmpersandsOrNonAsciiInTools() {
        val nonAsciiRegex = Regex("[^\\x00-\\x7F]")
        for (tool in ToolsCatalog.items) {
            assertFalse("Tool title '${tool.title}' must not contain '&'", tool.title.contains('&'))
            assertFalse("Tool subtitle '${tool.subtitle}' must not contain '&'", tool.subtitle.contains('&'))
            assertFalse("Tool category '${tool.category}' must not contain '&'", tool.category.contains('&'))
            assertTrue(
                "Tool '${tool.title}' contains non-ASCII characters",
                !nonAsciiRegex.containsMatchIn(tool.title),
            )
            assertTrue(
                "Tool subtitle '${tool.subtitle}' contains non-ASCII characters",
                !nonAsciiRegex.containsMatchIn(tool.subtitle),
            )
        }
    }

    @Test
    fun searchFiltering_byTitle() {
        val result = filterTools("Compress")
        assertEquals(1, result.size)
        assertEquals("compress", result.first().key)
    }

    @Test
    fun searchFiltering_byCrop() {
        val result = filterTools("Crop")
        assertEquals(1, result.size)
        assertEquals("crop", result.first().key)
    }

    @Test
    fun searchFiltering_byCategory() {
        val result = filterTools("Security")
        assertEquals(4, result.size)
        assertTrue(result.all { it.category == "Security" })
        assertTrue(result.any { it.key == "unlock" })
    }

    @Test
    fun searchFiltering_noMatch() {
        val result = filterTools("NonExistentToolXYZ")
        assertTrue(result.isEmpty())
    }
}
