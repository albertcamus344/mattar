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
class ToolsScreenModelTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun filterTools(query: String): List<ToolItem> {
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) return ToolsCatalog.items
        return ToolsCatalog.items.filter {
            context.getString(it.titleRes).lowercase().contains(trimmed) ||
                context.getString(it.subtitleRes).lowercase().contains(trimmed) ||
                context.getString(it.categoryRes).lowercase().contains(trimmed)
        }
    }

    @Test
    fun catalogSize_exactlyFourteenToolsIncludingImageToPdf() {
        assertEquals(14, ToolsCatalog.items.size)
        val keys = ToolsCatalog.items.map { it.key }
        assertTrue("image_pdf must be present in ToolsCatalog", keys.contains("image_pdf"))
        val imagePdfTool = ToolsCatalog.items.first { it.key == "image_pdf" }
        assertEquals("Convert", context.getString(imagePdfTool.categoryRes))
        assertTrue("convert must remain in ToolsCatalog", keys.contains("convert"))
        assertTrue("merge must remain in ToolsCatalog", keys.contains("merge"))
    }

    @Test
    fun categories_matchExactFourSingleConceptSections() {
        val categories = ToolsCatalog.categories.map { context.getString(it) }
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
        assertEquals("Pages", context.getString(compressTool.categoryRes))
    }

    @Test
    fun catalog_removesRotateAndIncludesCrop() {
        val keys = ToolsCatalog.items.map { it.key }
        assertFalse("Rotate tool must be removed from Tools catalog", keys.contains("rotate"))
        assertTrue("Crop tool must be present in Tools catalog", keys.contains("crop"))
        val cropTool = ToolsCatalog.items.first { it.key == "crop" }
        assertEquals("Crop", context.getString(cropTool.titleRes))
        assertEquals("Pages", context.getString(cropTool.categoryRes))
    }

    @Test
    fun aestheticPurity_zeroAmpersandsOrNonAsciiInTools() {
        val nonAsciiRegex = Regex("[^\\x00-\\x7F]")
        for (tool in ToolsCatalog.items) {
            val title = context.getString(tool.titleRes)
            val subtitle = context.getString(tool.subtitleRes)
            val category = context.getString(tool.categoryRes)
            assertFalse("Tool title '$title' must not contain '&'", title.contains('&'))
            assertFalse("Tool subtitle '$subtitle' must not contain '&'", subtitle.contains('&'))
            assertFalse("Tool category '$category' must not contain '&'", category.contains('&'))
            assertTrue(
                "Tool '$title' contains non-ASCII characters",
                !nonAsciiRegex.containsMatchIn(title),
            )
            assertTrue(
                "Tool subtitle '$subtitle' contains non-ASCII characters",
                !nonAsciiRegex.containsMatchIn(subtitle),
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
        assertTrue(result.all { context.getString(it.categoryRes) == "Security" })
        assertTrue(result.any { it.key == "unlock" })
    }

    @Test
    fun searchFiltering_noMatch() {
        val result = filterTools("NonExistentToolXYZ")
        assertTrue(result.isEmpty())
    }
}
