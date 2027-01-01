package com.mattar.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PageTemplate
import com.mattar.app.model.PdfDocument
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DocumentStoreBatchAndSearchIndexTest {
    @Test
    fun searchIndex_supportsTwoCharFtsPrefix_activeDocFiltering_maxHits_andFailedStatus() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_search_opt_${System.nanoTime()}.db"
        val index = DocumentSearchIndex(context, dbName)
        try {
            val f1 = File(context.cacheDir, "d1.pdf").apply { writeText("stub1") }
            val f2 = File(context.cacheDir, "d2.pdf").apply { writeText("stub2") }
            val f3 = File(context.cacheDir, "d3.pdf").apply { writeText("stub3") }

            val doc1 = PdfDocument(
                id = "d1",
                name = "First.pdf",
                filePath = f1.absolutePath,
                sizeBytes = f1.length(),
                pageCount = 3,
                addedAt = 1000L,
                modifiedAt = 1000L,
            )
            val doc2 = PdfDocument(
                id = "d2",
                name = "Second.pdf",
                filePath = f2.absolutePath,
                sizeBytes = f2.length(),
                pageCount = 1,
                addedAt = 1000L,
                modifiedAt = 1000L,
            )
            val doc3 = PdfDocument(
                id = "d3",
                name = "Third.pdf",
                filePath = f3.absolutePath,
                sizeBytes = f3.length(),
                pageCount = 1,
                addedAt = 1000L,
                modifiedAt = 1000L,
            )

            val fp1 = DocumentFingerprint(doc1.id, f1.lastModified(), f1.length())
            val fp2 = DocumentFingerprint(doc2.id, f2.lastModified(), f2.length())
            val fp3 = DocumentFingerprint(doc3.id, f3.lastModified(), f3.length())

            index.upsertDocument(fp1, listOf("AI roadmap Q1", "AI strategy Q2", "AI budget Q3"))
            index.upsertDocument(fp2, listOf("AI summary for doc2"))
            index.markDocumentFailed(fp3)

            assertEquals(fp3, index.getIndexedFingerprints()["d3"])

            // 2-character query matches via FTS prefix and filters to activeDocs only
            val hitsOnlyDoc2 = index.search("AI", listOf(doc2), maxHits = 10)
            assertEquals(1, hitsOnlyDoc2.size)
            assertEquals("d2", hitsOnlyDoc2.first().document.id)

            // maxHits cap stops early
            val cappedHits = index.search("AI", listOf(doc1, doc2), maxHits = 2)
            assertEquals(2, cappedHits.size)
            assertEquals("d1", cappedHits[0].document.id)
            assertEquals(0, cappedHits[0].pageIndex)
            assertEquals("d1", cappedHits[1].document.id)
            assertEquals(1, cappedHits[1].pageIndex)
        } finally {
            index.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun documentStore_batchMutationsAndThumbnailPathBatchUpdateWorkAtomically() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context, textBackend = null)
        File(context.filesDir, "documents").deleteRecursively()
        File(context.filesDir, "trash").deleteRecursively()
        File(context.filesDir, "documents.json").delete()
        File(context.filesDir, "documents.json.bak").delete()

        val d1 = store.createTemplateDocument(name = "Batch One", template = PageTemplate.BLANK)
        val d2 = store.createTemplateDocument(name = "Batch Two", template = PageTemplate.BLANK)
        val d3 = store.createTemplateDocument(name = "Batch Three", template = PageTemplate.BLANK)
        assertNotNull(d1)
        assertNotNull(d2)
        assertNotNull(d3)

        // Batch folder assignment
        store.setDocumentsFolder(listOf(d1!!.id, d2!!.id), "Projects")
        val afterFolder = store.listDocuments().associateBy { it.id }
        assertEquals("Projects", afterFolder[d1.id]?.folderName)
        assertEquals("Projects", afterFolder[d2.id]?.folderName)
        assertEquals(null, afterFolder[d3!!.id]?.folderName)

        // Batch thumbnail path update
        val thumb1 = File(context.cacheDir, "t1.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val thumb2 = File(context.cacheDir, "t2.png").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        store.updateThumbnailPaths(mapOf(d1.id to thumb1.absolutePath, d2.id to thumb2.absolutePath))
        val afterThumbs = store.listDocuments().associateBy { it.id }
        assertEquals(thumb1.absolutePath, afterThumbs[d1.id]?.thumbnailPath)
        assertEquals(thumb2.absolutePath, afterThumbs[d2.id]?.thumbnailPath)

        // Batch delete removes documents permanently
        store.permanentlyDeleteDocuments(setOf(d1.id, d3.id))
        assertEquals(1, store.listDocuments().size)
        assertFalse(store.listDocuments().any { it.id == d1.id || it.id == d3.id })
        assertTrue(store.listDocuments().any { it.id == d2.id })
    }

    @Test
    fun documentStore_softDeleteRestoreEmptyTrashAnd30DayPurgeWorkCorrectly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "documents").deleteRecursively()
        File(context.filesDir, "trash").deleteRecursively()
        File(context.filesDir, "documents.json").delete()
        File(context.filesDir, "documents.json.bak").delete()

        val store = DocumentStore(context, textBackend = null)
        val d1 = store.createTemplateDocument(name = "Keep", template = PageTemplate.BLANK)!!
        val d2 = store.createTemplateDocument(name = "TrashMe", template = PageTemplate.BLANK)!!
        val d3 = store.createTemplateDocument(name = "OldTrash", template = PageTemplate.BLANK)!!

        // Move d2 and d3 to trash
        assertEquals(2, store.moveToTrash(setOf(d2.id, d3.id)))
        assertEquals(listOf(d1.id), store.listDocuments().map { it.id })
        assertEquals(setOf(d2.id, d3.id), store.trashedDocumentsFlow.value.map { it.id }.toSet())
        assertTrue(File(d2.filePath).exists())

        // Restore d2
        assertEquals(1, store.restoreFromTrash(setOf(d2.id)))
        assertEquals(setOf(d1.id, d2.id), store.listDocuments().map { it.id }.toSet())
        assertEquals(listOf(d3.id), store.trashedDocumentsFlow.value.map { it.id })

        // Verify persistence & startup reconciliation keeps trashed doc out of active library
        val reloaded = DocumentStore(context, textBackend = null)
        assertEquals(setOf(d1.id, d2.id), reloaded.listDocuments().map { it.id }.toSet())
        assertEquals(listOf(d3.id), reloaded.trashedDocumentsFlow.value.map { it.id })

        // 30-day expiry purge removes expired trashed docs and their files
        val futureNow = System.currentTimeMillis() + DocumentStore.TRASH_RETENTION_MILLIS + 60_000L
        assertEquals(1, reloaded.purgeExpiredTrash(nowMillis = futureNow))
        assertTrue(reloaded.trashedDocumentsFlow.value.isEmpty())
        assertFalse(File(d3.filePath).exists())

        // Empty trash permanently deletes remaining trashed docs
        assertTrue(reloaded.moveToTrash(d2.id) != null)
        assertEquals(1, reloaded.trashedDocumentsFlow.value.size)
        assertEquals(1, reloaded.emptyTrash())
        assertTrue(reloaded.trashedDocumentsFlow.value.isEmpty())
        assertFalse(File(d2.filePath).exists())
        assertEquals(listOf(d1.id), reloaded.listDocuments().map { it.id })
    }

    @Test
    fun documentStore_searchIndexSyncState_startsIdleAndResetsAfterSync() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context, textBackend = null)
        assertEquals(SearchIndexSyncState(), store.searchIndexSyncState.value)

        store.scheduleLibraryIndexSync().join()
        assertEquals(SearchIndexSyncState(), store.searchIndexSyncState.value)
        store.searchIndex.close()
    }
}
