package com.mattar.app

import com.mattar.app.model.DocumentBrowseTabKey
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
                DocumentBrowseTabKey.All to "All",
                DocumentBrowseTabKey.Folder("Taxes") to "Taxes",
                DocumentBrowseTabKey.Folder("Clients") to "Clients",
                DocumentBrowseTabKey.Folder("Work") to "Work",
                DocumentBrowseTabKey.Folder("Contracts") to "Contracts",
            ),
            tabs,
        )

        val tabsWithRecentAndStarred = buildDocumentBrowseTabs(
            documents = listOf(docs[0]),
            includeRecentAndStarred = true,
        )
        assertEquals(
            listOf(
                DocumentBrowseTabKey.All to "All",
                DocumentBrowseTabKey.Recent to "Recent",
                DocumentBrowseTabKey.Starred to "Starred",
                DocumentBrowseTabKey.Folder("Taxes") to "Taxes",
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
        val all = filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.DATE, false)
        assertEquals(listOf("1", "4", "3", "2"), all.map { it.id })

        val recent = filterAndSortDocuments(docs, DocumentBrowseTabKey.Recent, DocumentSortField.DATE, false)
        assertEquals(listOf("1", "4", "3", "2"), recent.map { it.id })

        val reopenedOldDoc = docs.map { if (it.id == "2") it.copy(lastOpenedAt = now) else it }
        val recentAfterReopen = filterAndSortDocuments(reopenedOldDoc, DocumentBrowseTabKey.Recent, DocumentSortField.DATE, false)
        assertEquals(listOf("2", "1", "4", "3"), recentAfterReopen.map { it.id })

        val starred = filterAndSortDocuments(docs, DocumentBrowseTabKey.Starred, DocumentSortField.DATE, false)
        assertEquals(listOf("1", "3"), starred.map { it.id })

        val folder = filterAndSortDocuments(docs, DocumentBrowseTabKey.Folder("taxes"), DocumentSortField.DATE, false)
        assertEquals(listOf("1"), folder.map { it.id })

        val fromUnknownStorageKey = DocumentBrowseTabKey.fromStorageKey("UnknownTab")
        assertEquals(DocumentBrowseTabKey.All, fromUnknownStorageKey)
        val fallback = filterAndSortDocuments(docs, fromUnknownStorageKey, DocumentSortField.DATE, false)
        assertEquals(4, fallback.size)
    }

    @Test
    fun filterAndSortDocuments_filtersBySearchQueryAcrossNameFolderAndCategory() {
        val byName = filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.NAME, true, "  alpha ")
        assertEquals(listOf("2"), byName.map { it.id })

        val byFolder = filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.NAME, true, "TAX")
        assertEquals(listOf("1"), byFolder.map { it.id })

        val byCategory = filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.NAME, true, "billing")
        assertEquals(listOf("3"), byCategory.map { it.id })

        val combined = filterAndSortDocuments(docs, DocumentBrowseTabKey.Starred, DocumentSortField.NAME, true, "engineering")
        assertTrue(combined.isEmpty())
    }

    @Test
    fun filterAndSortDocuments_sortsAllFieldsAscendingAndDescending() {
        assertEquals(
            listOf("2", "4", "3", "1"),
            filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.NAME, true).map { it.id },
        )
        assertEquals(
            listOf("1", "3", "4", "2"),
            filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.NAME, false).map { it.id },
        )

        assertEquals(
            listOf("2", "3", "4", "1"),
            filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.DATE, true).map { it.id },
        )
        assertEquals(
            listOf("1", "4", "3", "2"),
            filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.DATE, false).map { it.id },
        )

        assertEquals(
            listOf("3", "1", "4", "2"),
            filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.SIZE, true).map { it.id },
        )
        assertEquals(
            listOf("2", "4", "1", "3"),
            filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.SIZE, false).map { it.id },
        )

        assertEquals(
            listOf("2", "4", "1", "3"),
            filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.PAGES, true).map { it.id },
        )
        assertEquals(
            listOf("3", "1", "4", "2"),
            filterAndSortDocuments(docs, DocumentBrowseTabKey.All, DocumentSortField.PAGES, false).map { it.id },
        )
    }

    @Test
    fun filterAndSortDocuments_trashTabShortCircuitsToEmptyAndUnknownStorageKeyFallsBackToAll() {
        assertTrue(
            "Trash tab should short-circuit to emptyList() for active documents",
            filterAndSortDocuments(docs, DocumentBrowseTabKey.Trash, DocumentSortField.DATE, false).isEmpty(),
        )
        assertTrue(
            "Trash tab should short-circuit even with a matching search query",
            filterAndSortDocuments(docs, DocumentBrowseTabKey.Trash, DocumentSortField.NAME, true, "alpha").isEmpty(),
        )

        val unknownKey = DocumentBrowseTabKey.fromStorageKey("CustomUnknownTab")
        assertEquals(DocumentBrowseTabKey.All, unknownKey)
        assertEquals(
            listOf("1", "4", "3", "2"),
            filterAndSortDocuments(docs, unknownKey, DocumentSortField.DATE, false).map { it.id },
        )
    }

    @Test
    fun filterAndSortDocuments_nameSortUsesCaseInsensitiveOrderAcrossMixedCase() {
        val mixedCaseDocs = listOf(
            docs[0].copy(id = "a", name = "delta.pdf"),
            docs[0].copy(id = "b", name = "Alpha.pdf"),
            docs[0].copy(id = "c", name = "beta.pdf"),
            docs[0].copy(id = "d", name = "CHARLIE.pdf"),
        )
        assertEquals(
            listOf("b", "c", "d", "a"),
            filterAndSortDocuments(mixedCaseDocs, DocumentBrowseTabKey.All, DocumentSortField.NAME, true).map { it.id },
        )
        assertEquals(
            listOf("a", "d", "c", "b"),
            filterAndSortDocuments(mixedCaseDocs, DocumentBrowseTabKey.All, DocumentSortField.NAME, false).map { it.id },
        )
    }
}
