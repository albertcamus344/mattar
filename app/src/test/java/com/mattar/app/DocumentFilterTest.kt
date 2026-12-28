package com.mattar.app

import com.mattar.app.model.PdfDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentFilterTest {
    private val sampleDocs = listOf(
        PdfDocument(
            id = "1",
            name = "Q3 Financial Review & Forecast.pdf",
            filePath = "/fake/path/1.pdf",
            sizeBytes = 14_200_000L,
            pageCount = 12,
            addedAt = 1000L,
            modifiedAt = 5000L,
            isFavorite = true,
            isSigned = false,
        ),
        PdfDocument(
            id = "2",
            name = "Vendor Agreement - CloudScale Ltd.pdf",
            filePath = "/fake/path/2.pdf",
            sizeBytes = 2_800_000L,
            pageCount = 4,
            addedAt = 2000L,
            modifiedAt = 4000L,
            isFavorite = false,
            isSigned = true,
        ),
        PdfDocument(
            id = "3",
            name = "Architecture System Blueprint v2.pdf",
            filePath = "/fake/path/3.pdf",
            sizeBytes = 38_600_000L,
            pageCount = 24,
            addedAt = 3000L,
            modifiedAt = 3000L,
            isFavorite = true,
            isSigned = true,
        ),
        PdfDocument(
            id = "4",
            name = "Medical History Intake Form.pdf",
            filePath = "/fake/path/4.pdf",
            sizeBytes = 1_400_000L,
            pageCount = 3,
            addedAt = 4000L,
            modifiedAt = 2000L,
            isFavorite = false,
            isSigned = false,
        ),
    )

    private fun filterDocuments(
        documents: List<PdfDocument>,
        query: String,
        category: String,
    ): List<PdfDocument> {
        return documents.filter { doc ->
            val matchesQuery = query.isBlank() || doc.name.contains(query, ignoreCase = true)
            val matchesCategory = when (category) {
                "Starred" -> doc.isFavorite
                "Signed" -> doc.isSigned
                "Shared" -> false
                else -> true
            }
            matchesQuery && matchesCategory
        }
    }

    @Test
    fun filter_emptyQueryAndAllCategory_returnsAllDocuments() {
        val result = filterDocuments(sampleDocs, "", "All")
        assertEquals(4, result.size)
    }

    @Test
    fun filter_queryMatchesCaseInsensitive() {
        val result1 = filterDocuments(sampleDocs, "q3", "All")
        assertEquals(1, result1.size)
        assertEquals("1", result1.first().id)

        val result2 = filterDocuments(sampleDocs, "BLUEPRINT", "All")
        assertEquals(1, result2.size)
        assertEquals("3", result2.first().id)
    }

    @Test
    fun filter_queryWithNoMatch_returnsEmpty() {
        val result = filterDocuments(sampleDocs, "NonExistentTermXYZ", "All")
        assertTrue(result.isEmpty())
    }

    @Test
    fun filter_starredCategory_returnsOnlyFavoriteDocuments() {
        val result = filterDocuments(sampleDocs, "", "Starred")
        assertEquals(2, result.size)
        assertTrue(result.all { it.isFavorite })
    }

    @Test
    fun filter_signedCategory_returnsOnlySignedDocuments() {
        val result = filterDocuments(sampleDocs, "", "Signed")
        assertEquals(2, result.size)
        assertTrue(result.all { it.isSigned })
    }

    @Test
    fun filter_sharedCategory_returnsEmpty() {
        val result = filterDocuments(sampleDocs, "", "Shared")
        assertTrue(result.isEmpty())
    }

    @Test
    fun filter_combinedQueryAndCategory() {
        // Search "Agreement" in Starred (doc 2 is an agreement but not starred)
        val result1 = filterDocuments(sampleDocs, "Agreement", "Starred")
        assertTrue(result1.isEmpty())

        // Search "Agreement" in Signed (doc 2 is signed)
        val result2 = filterDocuments(sampleDocs, "Agreement", "Signed")
        assertEquals(1, result2.size)
        assertEquals("2", result2.first().id)
    }

    @Test
    fun sorting_byDateDescending() {
        val sorted = sampleDocs.sortedByDescending { it.modifiedAt }
        assertEquals("1", sorted[0].id) // 5000L
        assertEquals("2", sorted[1].id) // 4000L
        assertEquals("3", sorted[2].id) // 3000L
        assertEquals("4", sorted[3].id) // 2000L
    }

    @Test
    fun sorting_byNameAscending() {
        val sorted = sampleDocs.sortedBy { it.name.lowercase() }
        assertEquals("3", sorted[0].id) // "Architecture..."
        assertEquals("4", sorted[1].id) // "Medical..."
        assertEquals("1", sorted[2].id) // "Q3..."
        assertEquals("2", sorted[3].id) // "Vendor..."
    }
}
