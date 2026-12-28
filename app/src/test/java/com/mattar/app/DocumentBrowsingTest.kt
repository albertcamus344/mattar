package com.mattar.app

import com.mattar.app.model.DocumentSortField
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.buildDocumentBrowseTabs
import com.mattar.app.model.filterAndSortDocuments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentBrowsingTest {
    private val now = 10L * 24 * 3600 * 1000L
    private val oneDayMs = 24 * 3600 * 1000L

    private val docs = listOf(
        PdfDocument(
            id = "1",
            name = "zeta-report.pdf",
            filePath = "/fake/1.pdf",
            sizeBytes = 5_000L,
            pageCount = 10,
            addedAt = now - 2 * oneDayMs,
            modifiedAt = now - 1 * oneDayMs,
            isFavorite = true,
            folderName = "Taxes",
            categoryTag = "Finance",
        ),
        PdfDocument(
            id = "2",
            name = "Alpha-Spec.pdf",
            filePath = "/fake/2.pdf",
            sizeBytes = 20_000L,
            pageCount = 3,
            addedAt = now - 9 * oneDayMs,
            modifiedAt = now - 8 * oneDayMs,
            isFavorite = false,
            folderName = "Clients",
            categoryTag = "Engineering",
        ),
        PdfDocument(
            id = "3",
            name = "middle-invoice.pdf",
            filePath = "/fake/3.pdf",
            sizeBytes = 1_000L,
            pageCount = 25,
            addedAt = now - 7 * oneDayMs,
            modifiedAt = now - 7 * oneDayMs,
            isFavorite = true,
            folderName = "Work",
            categoryTag = "Billing",
        ),
        PdfDocument(
            id = "4",
            name = "Beta-Notes.pdf",
            filePath = "/fake/4.pdf",
            sizeBytes = 12_000L,
            pageCount = 7,
            addedAt = now - 3 * oneDayMs,
            modifiedAt = now - 3 * oneDayMs,
            isFavorite = false,
            folderName = null,
            categoryTag = "General",
        ),
    )

    @Test
    fun documentSortField_metadataAndOrderMatchExpected() {
        assertEquals(
            listOf(
                DocumentSortField.NAME,
                DocumentSortField.DATE,
                DocumentSortField.SIZE,
                DocumentSortField.PAGES,
            ),
            DocumentSortField.entries,
        )

        assertEquals("Name", DocumentSortField.NAME.label)
        assertEquals("A to Z", DocumentSortField.NAME.ascendingLabel)
        assertEquals("Z to A", DocumentSortField.NAME.descendingLabel)
        assertTrue(DocumentSortField.NAME.defaultAscending)

        assertEquals("Date modified", DocumentSortField.DATE.label)
        assertEquals("Old to new", DocumentSortField.DATE.ascendingLabel)
        assertEquals("New to old", DocumentSortField.DATE.descendingLabel)
        assertFalse(DocumentSortField.DATE.defaultAscending)

        assertEquals("Size", DocumentSortField.SIZE.label)
        assertEquals("Smallest first", DocumentSortField.SIZE.ascendingLabel)
        assertEquals("Largest first", DocumentSortField.SIZE.descendingLabel)
        assertFalse(DocumentSortField.SIZE.defaultAscending)

        assertEquals("Pages", DocumentSortField.PAGES.label)
        assertEquals("Fewest pages", DocumentSortField.PAGES.ascendingLabel)
        assertEquals("Most pages", DocumentSortField.PAGES.descendingLabel)
        assertFalse(DocumentSortField.PAGES.defaultAscending)
    }

    @Test
    fun buildDocumentBrowseTabs_includesAllAndDistinctSourceFoldersFromDocuments() {
        val tabs = buildDocumentBrowseTabs(
            documents = docs + listOf(
                docs[0].copy(id = "5", folderName = "  Taxes  "),
                docs[0].copy(id = "6", folderName = "Contracts"),
                docs[0].copy(id = "7", folderName = "contracts"),
                docs[0].copy(id = "8", folderName = "   "),
            ),
        )

        assertEquals(
            listOf(
                "All" to "All",
                "Folder: Taxes" to "Taxes",
                "Folder: Clients" to "Clients",
                "Folder: Work" to "Work",
                "Folder: Contracts" to "Contracts",
            ),
            tabs,
        )

        val tabsWithRecentAndStarred = buildDocumentBrowseTabs(
            documents = listOf(docs[0]),
            includeRecentAndStarred = true,
        )
        assertEquals(
            listOf(
                "All" to "All",
                "Recent" to "Recent",
                "Starred" to "Starred",
                "Folder: Taxes" to "Taxes",
            ),
            tabsWithRecentAndStarred,
        )
    }

    @Test
    fun documentSortField_fromKey_resolvesKnownAndFallsBackToDate() {
        assertEquals(DocumentSortField.NAME, DocumentSortField.fromKey("NAME"))
        assertEquals(DocumentSortField.SIZE, DocumentSortField.fromKey("size"))
        assertEquals(DocumentSortField.PAGES, DocumentSortField.fromKey("PAGES"))
        assertEquals(DocumentSortField.DATE, DocumentSortField.fromKey("unknown"))
        assertEquals(DocumentSortField.DATE, DocumentSortField.fromKey(null))
    }

    @Test
    fun filterAndSortDocuments_filtersByTabKeys() {
        val all = filterAndSortDocuments(docs, "All", DocumentSortField.DATE, false, now)
        assertEquals(listOf("1", "4", "3", "2"), all.map { it.id })

        val recent = filterAndSortDocuments(docs, "Recent", DocumentSortField.DATE, false, now)
        assertEquals(listOf("1", "4", "3", "2"), recent.map { it.id })

        val reopenedOldDoc = docs.map { if (it.id == "2") it.copy(lastOpenedAt = now) else it }
        val recentAfterReopen = filterAndSortDocuments(reopenedOldDoc, "Recent", DocumentSortField.DATE, false, now)
        assertEquals(listOf("2", "1", "4", "3"), recentAfterReopen.map { it.id })

        val starred = filterAndSortDocuments(docs, "Starred", DocumentSortField.DATE, false, now)
        assertEquals(listOf("1", "3"), starred.map { it.id })

        val folder = filterAndSortDocuments(docs, "Folder: taxes", DocumentSortField.DATE, false, now)
        assertEquals(listOf("1"), folder.map { it.id })

        val fallback = filterAndSortDocuments(docs, "UnknownTab", DocumentSortField.DATE, false, now)
        assertEquals(4, fallback.size)
    }

    @Test
    fun filterAndSortDocuments_filtersBySearchQueryAcrossNameFolderAndCategory() {
        val byName = filterAndSortDocuments(docs, "All", DocumentSortField.NAME, true, now, "  alpha ")
        assertEquals(listOf("2"), byName.map { it.id })

        val byFolder = filterAndSortDocuments(docs, "All", DocumentSortField.NAME, true, now, "TAX")
        assertEquals(listOf("1"), byFolder.map { it.id })

        val byCategory = filterAndSortDocuments(docs, "All", DocumentSortField.NAME, true, now, "billing")
        assertEquals(listOf("3"), byCategory.map { it.id })

        val combined = filterAndSortDocuments(docs, "Starred", DocumentSortField.NAME, true, now, "engineering")
        assertTrue(combined.isEmpty())
    }

    @Test
    fun filterAndSortDocuments_sortsAllFieldsAscendingAndDescending() {
        assertEquals(
            listOf("2", "4", "3", "1"),
            filterAndSortDocuments(docs, "All", DocumentSortField.NAME, true, now).map { it.id },
        )
        assertEquals(
            listOf("1", "3", "4", "2"),
            filterAndSortDocuments(docs, "All", DocumentSortField.NAME, false, now).map { it.id },
        )

        assertEquals(
            listOf("2", "3", "4", "1"),
            filterAndSortDocuments(docs, "All", DocumentSortField.DATE, true, now).map { it.id },
        )
        assertEquals(
            listOf("1", "4", "3", "2"),
            filterAndSortDocuments(docs, "All", DocumentSortField.DATE, false, now).map { it.id },
        )

        assertEquals(
            listOf("3", "1", "4", "2"),
            filterAndSortDocuments(docs, "All", DocumentSortField.SIZE, true, now).map { it.id },
        )
        assertEquals(
            listOf("2", "4", "1", "3"),
            filterAndSortDocuments(docs, "All", DocumentSortField.SIZE, false, now).map { it.id },
        )

        assertEquals(
            listOf("2", "4", "1", "3"),
            filterAndSortDocuments(docs, "All", DocumentSortField.PAGES, true, now).map { it.id },
        )
        assertEquals(
            listOf("3", "1", "4", "2"),
            filterAndSortDocuments(docs, "All", DocumentSortField.PAGES, false, now).map { it.id },
        )
    }
}
