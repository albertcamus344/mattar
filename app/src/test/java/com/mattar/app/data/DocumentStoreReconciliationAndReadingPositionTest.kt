package com.mattar.app.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.AppViewModel
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class DocumentStoreReconciliationAndReadingPositionTest {
    private lateinit var context: Context
    private lateinit var docsDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        docsDir = File(context.filesDir, "documents").apply {
            deleteRecursively()
            mkdirs()
        }
        File(context.filesDir, "documents.json").delete()
        File(context.filesDir, "documents.json.bak").delete()
        context.deleteDatabase(DocumentSearchIndex.DEFAULT_DB_NAME)
        context.deleteDatabase(ReadingPositionStore.DEFAULT_DB_NAME)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(DocumentSearchIndex.DEFAULT_DB_NAME)
        context.deleteDatabase(ReadingPositionStore.DEFAULT_DB_NAME)
    }

    private fun createValidPdf(file: File, pageCount: Int = 5) {
        PDDocument().use { pdf ->
            repeat(pageCount) { pdf.addPage(PDPage()) }
            pdf.save(file)
        }
    }

    @Test
    fun readingPositionStorePersistsDeduplicatesDeletesAndPrunes() {
        val dbName = "test_reading_pos_${System.nanoTime()}.db"
        val store1 = ReadingPositionStore(context, dbName = dbName)
        try {
            assertTrue(store1.upsert("doc-1", 3, 120))
            // Identical write returns false (deduped in memory)
            assertFalse(store1.upsert("doc-1", 3, 120))
            assertTrue(store1.upsert("doc-2", 7, 45))
            assertTrue(store1.upsert("doc-3", 1, 10))
            assertEquals(ReadingPosition(3, 120), store1.get("doc-1"))
            assertEquals(3, store1.getAll().size)

            // Reopen against same SQLite DB to verify persistence
            store1.close()
            val store2 = ReadingPositionStore(context, dbName = dbName)
            try {
                assertEquals(ReadingPosition(3, 120), store2.get("doc-1"))
                assertEquals(ReadingPosition(7, 45), store2.get("doc-2"))
                store2.delete("doc-2")
                assertNull(store2.get("doc-2"))
                store2.retainOnly(setOf("doc-1"))
                assertEquals(setOf("doc-1"), store2.getAll().keys)
            } finally {
                store2.close()
            }
        } finally {
            store1.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun readingPositionStoreUpsertReturnsFalseAndDoesNotCacheWhenSqliteFails() {
        val dbName = "test_reading_pos_fail_${System.nanoTime()}.db"
        val failingContext = object : android.content.ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun getDatabasePath(name: String?): File =
                File(File(context.cacheDir, "nonexistent_parent_${System.nanoTime()}"), name ?: dbName)
        }
        val store = ReadingPositionStore(failingContext, dbName = dbName)
        try {
            assertFalse(store.upsert("doc-fail", 2, 80))
            assertNull(store.get("doc-fail"))
        } finally {
            store.close()
        }
    }

    @Test
    fun documentStoreReadingPositionSkipsMetadataRewriteOverlaysOnLoadAndDeletes() {
        val store = DocumentStore(context, textBackend = null)
        try {
            val file1 = File(docsDir, "doc1.pdf").also { createValidPdf(it, pageCount = 6) }
            val doc1 = store.registerNewDocument("doc1", "Doc One.pdf", file1, knownPageCount = 6, isEncrypted = false)
            assertNotNull(doc1)

            val metaFile = File(context.filesDir, "documents.json")
            val metaContentBefore = metaFile.readText()
            val metaModifiedBefore = metaFile.lastModified()

            val updated = store.updateReadingPosition("doc1", pageIndex = 4, scrollOffset = 250)
            assertNotNull(updated)
            assertEquals(4, updated!!.lastReadPage)
            assertEquals(250, updated.lastReadScrollOffset)

            // documents.json must NOT be rewritten on reading position update
            assertEquals(metaContentBefore, metaFile.readText())
            assertEquals(metaModifiedBefore, metaFile.lastModified())

            // getDocument and listDocuments overlay the latest reading position
            assertEquals(4, store.getDocument("doc1")?.lastReadPage)
            assertEquals(250, store.getDocument("doc1")?.lastReadScrollOffset)
            assertEquals(4, store.listDocuments().single { it.id == "doc1" }.lastReadPage)

            // Fresh DocumentStore overlays stored reading position on load
            val reloadedStore = DocumentStore(context, textBackend = null)
            try {
                val loaded = reloadedStore.bootstrapIndex(forceReload = true).documents.single { it.id == "doc1" }
                assertEquals(4, loaded.lastReadPage)
                assertEquals(250, loaded.lastReadScrollOffset)
            } finally {
                reloadedStore.readingPositionStore.close()
                reloadedStore.searchIndex.close()
            }

            // Deleting document removes its reading position row
            store.deleteDocument("doc1")
            assertNull(store.getReadingPosition("doc1"))
        } finally {
            store.readingPositionStore.close()
            store.searchIndex.close()
        }
    }

    @Test
    fun deferredMaintenanceDoesNotBlockMetadataLockAndPreservesConcurrentMutations() {
        val store = DocumentStore(context, textBackend = null)
        try {
            val existingFile = File(docsDir, "existing.pdf").also { createValidPdf(it, pageCount = 2) }
            val existingDoc = store.registerNewDocument("existing-1", "Existing.pdf", existingFile, knownPageCount = 2, isEncrypted = false)
            assertNotNull(existingDoc)

            // Drop an unrecorded PDF on disk for reconciliation to recover
            val orphanFile = File(docsDir, "recovered_orphan.pdf").also { createValidPdf(it, pageCount = 3) }
            assertTrue(orphanFile.exists())

            // Seed an orphaned reading position to verify pruning outside metadataLock
            store.readingPositionStore.upsert("stale-orphan-pos", 3, 50)

            val enteredDiskScan = CountDownLatch(1)
            val allowDiskScanContinue = CountDownLatch(1)
            store.onReconcileDiskScan = {
                enteredDiskScan.countDown()
                allowDiskScanContinue.await(5, TimeUnit.SECONDS)
            }

            val maintenanceError = AtomicReference<Throwable?>(null)
            val maintenanceThread = Thread {
                try {
                    store.runDeferredMaintenance()
                } catch (t: Throwable) {
                    maintenanceError.set(t)
                }
            }
            maintenanceThread.start()

            assertTrue("Reconciliation should reach unlocked disk scan", enteredDiskScan.await(5, TimeUnit.SECONDS))

            // While Phase 2 disk scan is paused, foreground metadata reads AND writes must NOT block
            val concurrentSuccess = AtomicBoolean(false)
            val concurrentFile = File(docsDir, "concurrent_import.pdf").also { createValidPdf(it, pageCount = 4) }
            val concurrentThread = Thread {
                val listed = store.listDocuments()
                assertTrue(listed.any { it.id == "existing-1" })
                val renamed = store.renameDocument("existing-1", "Renamed During Reconcile.pdf")
                assertNotNull(renamed)
                val added = store.registerNewDocument("concurrent-2", "Concurrent.pdf", concurrentFile, knownPageCount = 4, isEncrypted = false)
                assertNotNull(added)
                concurrentSuccess.set(true)
            }
            concurrentThread.start()
            concurrentThread.join(3_000L)
            assertFalse("Foreground metadata read/write must not block on maintenance disk scan", concurrentThread.isAlive)
            assertTrue("Concurrent metadata mutations must succeed", concurrentSuccess.get())

            // Resume Phase 2 -> Phase 3 optimistic merge
            allowDiskScanContinue.countDown()
            maintenanceThread.join(5_000L)
            assertNull("Maintenance thread failed: ${maintenanceError.get()}", maintenanceError.get())

            val finalDocs = store.listDocuments()
            // Concurrent rename and concurrent add must be preserved AND orphan PDF must be recovered
            assertEquals("Renamed During Reconcile.pdf", finalDocs.firstOrNull { it.id == "existing-1" }?.name)
            assertNotNull("Concurrent import must not be clobbered", finalDocs.firstOrNull { it.id == "concurrent-2" })
            assertNotNull("Unrecorded disk PDF must be recovered", finalDocs.firstOrNull { it.name == "recovered_orphan.pdf" })
            assertNull("Orphaned reading position must be pruned during maintenance", store.getReadingPosition("stale-orphan-pos"))
        } finally {
            store.onReconcileDiskScan = null
            store.readingPositionStore.close()
            store.searchIndex.close()
        }
    }

    @Test
    fun appViewModelUpdateReadingPositionDoesNotEmitDocumentsListAndReopenReadsLatest() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        try {
            val file = File(docsDir, "vm_scroll.pdf").also { createValidPdf(it, pageCount = 8) }
            val doc = vm.store.registerNewDocument("vm-doc-1", "ScrollDoc.pdf", file, knownPageCount = 8, isEncrypted = false)
            assertNotNull(doc)
            vm.refresh()

            // Wait briefly for refresh() to publish _documents
            val deadline = System.currentTimeMillis() + 3_000L
            while (vm.documents.value.none { it.id == "vm-doc-1" } && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
            val listBefore = vm.documents.value
            assertTrue(listBefore.any { it.id == "vm-doc-1" })

            vm.updateReadingPosition("vm-doc-1", pageIndex = 5, scrollOffset = 310)

            val posDeadline = System.currentTimeMillis() + 3_000L
            while (vm.store.getReadingPosition("vm-doc-1") != ReadingPosition(5, 310) && System.currentTimeMillis() < posDeadline) {
                Thread.sleep(20)
            }
            assertEquals(ReadingPosition(5, 310), vm.store.getReadingPosition("vm-doc-1"))
            // _documents list reference must remain unchanged (no list clone/emission on scroll)
            assertSame(listBefore, vm.documents.value)
            // Reopening resolves latest saved reading position
            assertEquals(5, vm.resolveLastReadPage(doc!!))
            assertEquals(5, vm.store.getDocument("vm-doc-1")?.lastReadPage)
            assertEquals(310, vm.store.getDocument("vm-doc-1")?.lastReadScrollOffset)
        } finally {
            vm.store.readingPositionStore.close()
            vm.store.searchIndex.close()
        }
    }
}
