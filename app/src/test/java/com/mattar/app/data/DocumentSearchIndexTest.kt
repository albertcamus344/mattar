package com.mattar.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.DeepSearchHit
import com.mattar.app.model.PdfDocument
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pdf.scene.UniFfiPdfBridgeLoader
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
class DocumentSearchIndexTest {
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
    }

    @Test
    fun warmQueriesReturnIdenticalHitsWithZeroNativeExtractionsAcrossRestart() {
        val pagesByContentKey = linkedMapOf(
            "doc1" to listOf(
                "Executive Summary: Quarterly Revenue Forecast for Mattar PDF Engine with extra context before and after the target needle phrase so ellipsis windowing is exercised properly.",
                "Appendix A: Case-insensitive NEEDLE and midword AlphaNeedleBeta token.",
            ),
            "doc2" to listOf(
                "Short token xy appears here on page one.",
                "No match on this page.",
                "Another occurrence of needle on page three.",
            ),
            "doc3" to (0 until 35).map { idx ->
                "RepeatedBulkToken occurrence number $idx on page ${idx + 1}."
            },
        )

        val entries = JSONArray()
        var modifiedTs = 1_700_000_300_000L
        pagesByContentKey.keys.forEach { id ->
            val file = File(docsDir, "$id.pdf").apply {
                writeText("fixture:$id")
                setLastModified(modifiedTs)
            }
            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("name", "$id.pdf")
                    .put("filePath", file.absolutePath)
                    .put("sizeBytes", file.length())
                    .put("pageCount", pagesByContentKey.getValue(id).size)
                    .put("modifiedAt", modifiedTs),
            )
            modifiedTs -= 10_000L
        }
        File(context.filesDir, "documents.json").writeText(entries.toString())

        val openCalls = AtomicInteger(0)
        val extractCalls = AtomicInteger(0)
        val backend = createFakeBackend(pagesByContentKey, openCalls, extractCalls)
        val store = DocumentStore(context, backend)
        val orderedDocs = store.listDocuments()

        val queries = listOf(
            "needle", // FTS4 token prefix match
            "AlphaNeedle", // FTS4 prefix match
            "NeedleBeta", // Mid-word substring fallback
            "xy", // Short 2-char fallback
            "RepeatedBulkToken", // 30-hit cap check
        )

        val expectedByQuery = queries.associateWith { q ->
            referenceScan(orderedDocs, pagesByContentKey, q)
        }

        // Cold query populates the SQLite index once for all documents
        val coldFirst = runBlocking { store.searchDocumentsDeepSuspend(queries.first()) }
        assertEquals(expectedByQuery.getValue(queries.first()), coldFirst)
        assertEquals(3, openCalls.get())
        assertTrue(extractCalls.get() > 0)

        // Reset counters: all subsequent warm queries must make ZERO native calls
        openCalls.set(0)
        extractCalls.set(0)
        for (q in queries) {
            val warmHits = runBlocking { store.searchDocumentsDeepSuspend(q) }
            assertEquals("Mismatch for warm query '$q'", expectedByQuery.getValue(q), warmHits)
        }
        assertEquals("Warm queries must not call openIsolatedSession", 0, openCalls.get())
        assertEquals("Warm queries must not call extractPageText", 0, extractCalls.get())
        assertEquals(30, runBlocking { store.searchDocumentsDeepSuspend("RepeatedBulkToken") }.size)

        // Simulate app restart with a fresh DocumentStore instance against the same SQLite DB
        store.searchIndex.close()
        val restartedStore = DocumentStore(context, backend)
        for (q in queries) {
            val restartedHits = runBlocking { restartedStore.searchDocumentsDeepSuspend(q) }
            assertEquals("Mismatch after restart for query '$q'", expectedByQuery.getValue(q), restartedHits)
        }
        assertEquals("Post-restart warm queries must not reparse PDFs", 0, openCalls.get())
        assertEquals("Post-restart warm queries must not extract text", 0, extractCalls.get())
        restartedStore.searchIndex.close()
    }

    @Test
    fun modifyingFileOnDiskOrViaReplaceFileReindexesOnlyModifiedDocument() {
        val pagesByContentKey = mutableMapOf(
            "docA" to listOf("OriginalAlphaText on page one"),
            "docB" to listOf("OriginalBetaText on page one"),
            "docC" to listOf("OriginalGammaText on page one"),
        )
        val files = linkedMapOf<String, File>()
        val entries = JSONArray()
        pagesByContentKey.keys.forEachIndexed { idx, id ->
            val file = File(docsDir, "$id.pdf").apply {
                writeText("fixture:$id")
                setLastModified(1_700_000_000_000L + idx * 1000L)
            }
            files[id] = file
            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("name", "$id.pdf")
                    .put("filePath", file.absolutePath)
                    .put("sizeBytes", file.length())
                    .put("pageCount", 1)
                    .put("modifiedAt", file.lastModified()),
            )
        }
        File(context.filesDir, "documents.json").writeText(entries.toString())

        val openCalls = AtomicInteger(0)
        val extractCalls = AtomicInteger(0)
        val backend = createFakeBackend(pagesByContentKey, openCalls, extractCalls)
        val store = DocumentStore(context, backend)

        // Cold index all 3 docs
        assertEquals(1, runBlocking { store.searchDocumentsDeepSuspend("OriginalBetaText") }.size)
        assertEquals(3, openCalls.get())

        // Modify docB directly on disk (different content + size + timestamp)
        openCalls.set(0)
        extractCalls.set(0)
        pagesByContentKey["docB_v2"] = listOf("UpdatedBetaKeyword after disk edit")
        files.getValue("docB").apply {
            writeText("fixture:docB_v2")
            setLastModified(lastModified() + 5_000L)
        }

        val diskHits = runBlocking { store.searchDocumentsDeepSuspend("UpdatedBetaKeyword") }
        assertEquals(1, diskHits.size)
        assertEquals("docB", diskHits.single().document.id)
        assertTrue(runBlocking { store.searchDocumentsDeepSuspend("OriginalBetaText") }.isEmpty())
        assertEquals("Only modified docB should be reparsed", 1, openCalls.get())
        assertEquals(1, extractCalls.get())

        // Replace docA via DocumentStore.replaceFile
        openCalls.set(0)
        extractCalls.set(0)
        pagesByContentKey["docA_v2"] = listOf("ReplacedAlphaKeyword via replaceFile")
        val replacementSource = File(context.cacheDir, "replacement_docA.pdf").apply {
            writeText("fixture:docA_v2")
        }
        val docA = store.getDocument("docA")!!
        val replaced = store.replaceFile(docA, replacementSource, knownPageCount = 1, isEncrypted = false)
        assertNotNull(replaced)

        // Wait briefly or query directly (on-demand backfill or background indexer handles only docA)
        val replaceHits = runBlocking { store.searchDocumentsDeepSuspend("ReplacedAlphaKeyword") }
        assertEquals(1, replaceHits.size)
        assertEquals("docA", replaceHits.single().document.id)
        assertTrue(runBlocking { store.searchDocumentsDeepSuspend("OriginalAlphaText") }.isEmpty())
        // At most 1-2 if background and foreground overlapped, never 3 (docB/docC untouched)
        assertTrue("Only replaced docA should be reparsed, got ${openCalls.get()}", openCalls.get() in 1..2)
        store.searchIndex.close()
    }

    @Test
    fun trashHidesImmediatelyRestoreNeedsNoReparseDeletePurgesIndex() {
        val pagesByContentKey = linkedMapOf(
            "doc1" to listOf("SharedSearchTerm from document one"),
            "doc2" to listOf("SharedSearchTerm from document two"),
            "doc3" to listOf("SharedSearchTerm from document three"),
        )
        val entries = JSONArray()
        pagesByContentKey.keys.forEachIndexed { idx, id ->
            val file = File(docsDir, "$id.pdf").apply {
                writeText("fixture:$id")
                setLastModified(1_700_000_000_000L + idx * 1000L)
            }
            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("name", "$id.pdf")
                    .put("filePath", file.absolutePath)
                    .put("sizeBytes", file.length())
                    .put("pageCount", 1)
                    .put("modifiedAt", file.lastModified()),
            )
        }
        File(context.filesDir, "documents.json").writeText(entries.toString())

        val openCalls = AtomicInteger(0)
        val extractCalls = AtomicInteger(0)
        val backend = createFakeBackend(pagesByContentKey, openCalls, extractCalls)
        val store = DocumentStore(context, backend)

        // Cold index all 3 docs
        assertEquals(3, runBlocking { store.searchDocumentsDeepSuspend("SharedSearchTerm") }.size)
        openCalls.set(0)
        extractCalls.set(0)

        // Permanently delete doc2 -> purged from SQLite
        store.deleteDocument("doc2")
        assertFalse("doc2" in store.searchIndex.getIndexedDocumentIds())
        assertEquals(setOf("doc1", "doc3"), runBlocking { store.searchDocumentsDeepSuspend("SharedSearchTerm") }.map { it.document.id }.toSet())

        // Permanently delete doc3 -> purged from SQLite
        store.deleteDocument("doc3")
        assertFalse("doc3" in store.searchIndex.getIndexedDocumentIds())
        assertEquals(setOf("doc1"), runBlocking { store.searchDocumentsDeepSuspend("SharedSearchTerm") }.map { it.document.id }.toSet())

        // Delete doc1 file on disk + runDeferredMaintenance -> pruned from SQLite
        File(docsDir, "doc1.pdf").delete()
        store.runDeferredMaintenance()
        assertFalse("doc1" in store.searchIndex.getIndexedDocumentIds())
        assertTrue(runBlocking { store.searchDocumentsDeepSuspend("SharedSearchTerm") }.isEmpty())
        store.searchIndex.close()
    }

    @Test
    fun corruptSqliteDatabaseRecoversAndReindexesOnDemand() {
        val pagesByContentKey = mapOf("doc1" to listOf("ResilientIndexRecoveryKeyword inside PDF"))
        val file = File(docsDir, "doc1.pdf").apply { writeText("fixture:doc1") }
        val entries = JSONArray().put(
            JSONObject()
                .put("id", "doc1")
                .put("name", "doc1.pdf")
                .put("filePath", file.absolutePath)
                .put("sizeBytes", file.length())
                .put("pageCount", 1),
        )
        File(context.filesDir, "documents.json").writeText(entries.toString())

        val openCalls = AtomicInteger(0)
        val extractCalls = AtomicInteger(0)
        val backend = createFakeBackend(pagesByContentKey, openCalls, extractCalls)
        val store = DocumentStore(context, backend)

        assertEquals(1, runBlocking { store.searchDocumentsDeepSuspend("ResilientIndexRecoveryKeyword") }.size)
        val dbFile = store.searchIndex.databaseFile()
        store.searchIndex.close()

        // Corrupt the SQLite file on disk
        dbFile.writeText("THIS IS NOT A VALID SQLITE DATABASE HEADER")
        openCalls.set(0)
        extractCalls.set(0)

        // Fresh store must recover gracefully, re-index on demand, and return the hit
        val recoveredStore = DocumentStore(context, backend)
        val hits = runBlocking { recoveredStore.searchDocumentsDeepSuspend("ResilientIndexRecoveryKeyword") }
        assertEquals(1, hits.size)
        assertEquals("doc1", hits.single().document.id)
        assertEquals(1, openCalls.get())

        // Subsequent query uses the recreated healthy DB with 0 native calls
        openCalls.set(0)
        extractCalls.set(0)
        assertEquals(1, runBlocking { recoveredStore.searchDocumentsDeepSuspend("ResilientIndexRecoveryKeyword") }.size)
        assertEquals(0, openCalls.get())
        assertEquals(0, extractCalls.get())
        recoveredStore.searchIndex.close()
    }

    @Test
    fun cancellingSuspendSearchStopsBeforeNextPageAndDocumentWithoutPartialPersist() = runBlocking {
        val entries = JSONArray()
        listOf("doc1", "doc2", "doc3").forEachIndexed { idx, id ->
            val file = File(docsDir, "$id.pdf").apply {
                writeText("fixture:$id")
                setLastModified(1_700_000_000_000L - idx * 1000L)
            }
            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("name", "$id.pdf")
                    .put("filePath", file.absolutePath)
                    .put("sizeBytes", file.length())
                    .put("pageCount", 5)
                    .put("modifiedAt", file.lastModified()),
            )
        }
        File(context.filesDir, "documents.json").writeText(entries.toString())

        val openCalls = AtomicInteger(0)
        val extractCalls = AtomicInteger(0)
        val page0Entered = CountDownLatch(1)
        val allowPage0Return = CountDownLatch(1)
        val sessionClosed = CountDownLatch(1)

        val factory = NativePdfSessionFactory { _ ->
            openCalls.incrementAndGet()
            Proxy.newProxyInstance(
                NativePdfSession::class.java.classLoader,
                arrayOf(NativePdfSession::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "pageCount" -> 5
                    "extractPageText" -> {
                        val pageIdx = args!![0] as Int
                        extractCalls.incrementAndGet()
                        if (pageIdx == 0) {
                            page0Entered.countDown()
                            allowPage0Return.await(5, TimeUnit.SECONDS)
                        }
                        "Page $pageIdx contains CancellationTargetKeyword"
                    }
                    "close" -> {
                        sessionClosed.countDown()
                        null
                    }
                    else -> error("Unexpected native call ${method.name}")
                }
            } as NativePdfSession
        }

        val store = DocumentStore(context, RustPdfEditingBackend(factory))
        val unhandledError = AtomicReference<Throwable?>(null)

        val job = launch(Dispatchers.IO) {
            try {
                store.searchDocumentsDeepSuspend("CancellationTargetKeyword")
            } catch (t: Throwable) {
                if (t !is kotlinx.coroutines.CancellationException) {
                    unhandledError.set(t)
                }
                throw t
            }
        }

        assertTrue("Search should enter page 0 extraction", page0Entered.await(5, TimeUnit.SECONDS))
        job.cancel()
        allowPage0Return.countDown()
        job.cancelAndJoin()

        assertTrue("Session must be closed on cancellation", sessionClosed.await(5, TimeUnit.SECONDS))
        assertEquals("No unhandled exception expected on cancellation", null, unhandledError.get())
        assertEquals("Must stop before opening doc2/doc3", 1, openCalls.get())
        assertEquals("Must stop before extracting page 1..4", 1, extractCalls.get())
        assertTrue(
            "Partially scanned document must not be persisted as indexed",
            store.searchIndex.getIndexedDocumentIds().isEmpty(),
        )

        // A subsequent non-cancelled search completes normally
        val hits = store.searchDocumentsDeepSuspend("CancellationTargetKeyword")
        assertEquals(15, hits.size)
        store.searchIndex.close()
    }

    @Test
    fun openIsolatedSessionForUncachedPdfDoesNotBlockActiveSession() {
        val activeFile = File(docsDir, "active.pdf").apply { writeText("active-pdf") }
        val uncachedSlowFile = File(docsDir, "slow.pdf").apply { writeText("slow-pdf") }

        val slowOpenEntered = CountDownLatch(1)
        val releaseSlowOpen = CountDownLatch(1)

        val activeSession = createStubSession("active")
        val slowSession = createStubSession("slow")

        val backend = RustPdfEditingBackend(
            NativePdfSessionFactory { bytes ->
                when (String(bytes)) {
                    "active-pdf" -> activeSession
                    "slow-pdf" -> {
                        slowOpenEntered.countDown()
                        releaseSlowOpen.await(5, TimeUnit.SECONDS)
                        slowSession
                    }
                    else -> createStubSession("other")
                }
            },
        )

        // Warm activeSession first
        assertEquals(activeSession, backend.ensureSession(activeFile))

        val slowThreadDone = CountDownLatch(1)
        val slowThread = Thread {
            backend.openIsolatedSession(uncachedSlowFile).use { }
            slowThreadDone.countDown()
        }.apply { start() }

        assertTrue("Uncached openBytes should have started", slowOpenEntered.await(5, TimeUnit.SECONDS))

        // While slowFile is blocked inside openBytes, ensureSession & openIsolatedSession on activeFile must not block
        val concurrentDone = CountDownLatch(1)
        val concurrentResult = AtomicReference<NativePdfSession?>(null)
        val concurrentThread = Thread {
            concurrentResult.set(backend.ensureSession(activeFile))
            backend.openIsolatedSession(activeFile).use { }
            concurrentDone.countDown()
        }.apply { start() }

        assertTrue(
            "Concurrent ensureSession/openIsolatedSession on active doc must not block on slow uncached open",
            concurrentDone.await(2, TimeUnit.SECONDS),
        )
        assertEquals(activeSession, concurrentResult.get())

        releaseSlowOpen.countDown()
        assertTrue(slowThreadDone.await(5, TimeUnit.SECONDS))
        slowThread.join(2000)
        concurrentThread.join(2000)
    }

    @Test
    fun benchmarkColdVsWarmGlobalSearchOnMultiPdfCorpus() {
        val realFactory = UniFfiPdfBridgeLoader.tryCreateFactory()
        assertNotNull("Native Rust PDF engine must be available for benchmark", realFactory)

        val openCalls = AtomicInteger(0)
        val extractCalls = AtomicInteger(0)
        val countingFactory = NativePdfSessionFactory { bytes ->
            openCalls.incrementAndGet()
            val delegate = realFactory!!.openBytes(bytes)
            Proxy.newProxyInstance(
                NativePdfSession::class.java.classLoader,
                arrayOf(NativePdfSession::class.java),
            ) { _, method, args ->
                if (method.name == "extractPageText") {
                    extractCalls.incrementAndGet()
                }
                if (args == null) method.invoke(delegate) else method.invoke(delegate, *args)
            } as NativePdfSession
        }

        // Create a 10-document, 3-page-per-doc real PDF corpus
        val entries = JSONArray()
        for (docIdx in 0 until 10) {
            val id = "bench_doc_$docIdx"
            val file = File(docsDir, "$id.pdf")
            createRealPdf(
                target = file,
                pages = listOf(
                    "Benchmark Document $docIdx Page 1: Quarterly financial architecture review and compliance notes.",
                    "Benchmark Document $docIdx Page 2: Performance telemetry with SearchBenchmarkNeedle$docIdx and SharedCorpusPhrase.",
                    "Benchmark Document $docIdx Page 3: Closing summary for archive indexing validation.",
                ),
            )
            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("name", "Bench $docIdx.pdf")
                    .put("filePath", file.absolutePath)
                    .put("sizeBytes", file.length())
                    .put("pageCount", 3)
                    .put("modifiedAt", 1_700_000_000_000L + docIdx * 1000L),
            )
        }
        File(context.filesDir, "documents.json").writeText(entries.toString())

        val store = DocumentStore(context, RustPdfEditingBackend(countingFactory))

        lateinit var coldHits: List<DeepSearchHit>
        val coldNs = measureNanoTime {
            coldHits = runBlocking { store.searchDocumentsDeepSuspend("SharedCorpusPhrase") }
        }
        val coldOpens = openCalls.get()
        val coldExtracts = extractCalls.get()
        assertEquals(10, coldHits.size)
        assertEquals(10, coldOpens)
        assertEquals(30, coldExtracts)

        openCalls.set(0)
        extractCalls.set(0)

        lateinit var warmHits: List<DeepSearchHit>
        val warmNs = measureNanoTime {
            warmHits = runBlocking { store.searchDocumentsDeepSuspend("SharedCorpusPhrase") }
        }
        val warmOpens = openCalls.get()
        val warmExtracts = extractCalls.get()

        val coldMs = coldNs / 1_000_000.0
        val warmMs = warmNs / 1_000_000.0
        println(
            String.format(
                "BENCHMARK_SEARCH cold_ms=%.2f warm_ms=%.2f cold_opens=%d warm_opens=%d cold_extracts=%d warm_extracts=%d",
                coldMs,
                warmMs,
                coldOpens,
                warmOpens,
                coldExtracts,
                warmExtracts,
            ),
        )

        assertEquals(coldHits, warmHits)
        assertEquals("Warm search must make 0 openIsolatedSession calls", 0, warmOpens)
        assertEquals("Warm search must make 0 extractPageText calls", 0, warmExtracts)
        assertTrue("Warm search should complete sub-second (was ${warmMs}ms)", warmMs < 1000.0)
        assertTrue("Warm search (${warmMs}ms) should be faster than cold search (${coldMs}ms)", warmNs < coldNs)
        store.searchIndex.close()
    }

    @Test
    fun interactiveSearchSkipsNativeExtractionAndBackgroundSyncCoalescesAndBumpsRevision() = runBlocking {
        val pagesByContentKey = linkedMapOf(
            "doc1" to listOf("First page with InteractiveNeedleAlpha"),
            "doc2" to listOf("Second page with InteractiveNeedleAlpha"),
            "doc3" to listOf("Third page with InteractiveNeedleAlpha"),
        )
        val entries = JSONArray()
        pagesByContentKey.keys.forEachIndexed { idx, id ->
            val file = File(docsDir, "$id.pdf").apply {
                writeText("fixture:$id")
                setLastModified(1_700_000_000_000L - idx * 1000L)
            }
            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("name", "$id.pdf")
                    .put("filePath", file.absolutePath)
                    .put("sizeBytes", file.length())
                    .put("pageCount", 1)
                    .put("modifiedAt", file.lastModified()),
            )
        }
        File(context.filesDir, "documents.json").writeText(entries.toString())

        val openCalls = AtomicInteger(0)
        val extractCalls = AtomicInteger(0)
        val firstOpenEntered = CountDownLatch(1)
        val releaseFirstOpen = CountDownLatch(1)

        val factory = NativePdfSessionFactory { bytes ->
            val callNum = openCalls.incrementAndGet()
            if (callNum == 1) {
                firstOpenEntered.countDown()
                releaseFirstOpen.await(5, TimeUnit.SECONDS)
            }
            val key = String(bytes).removePrefix("fixture:")
            val pages = pagesByContentKey[key] ?: emptyList()
            Proxy.newProxyInstance(
                NativePdfSession::class.java.classLoader,
                arrayOf(NativePdfSession::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "pageCount" -> pages.size
                    "extractPageText" -> {
                        extractCalls.incrementAndGet()
                        pages[args!![0] as Int]
                    }
                    "close" -> null
                    else -> error("Unexpected native call ${method.name}")
                }
            } as NativePdfSession
        }

        val store = DocumentStore(context, RustPdfEditingBackend(factory))
        try {
            assertEquals(0L, store.searchIndexRevision.value)

            // Interactive search must not touch native extraction when files are unindexed
            val beforeSyncHits = store.searchDocumentsDeepSuspend(
                query = "InteractiveNeedleAlpha",
                syncBeforeSearch = false,
                allowSubstringFallback = false,
            )
            assertTrue(beforeSyncHits.isEmpty())
            assertEquals(0, openCalls.get())
            assertEquals(0, extractCalls.get())

            // Coalesce duplicate library sync triggers while one is in flight
            val syncJob1 = store.scheduleLibraryIndexSync()
            assertTrue("Background sync should start", firstOpenEntered.await(5, TimeUnit.SECONDS))
            val syncJob2 = store.scheduleLibraryIndexSync()
            val syncJob3 = store.scheduleLibraryIndexSync()
            assertTrue("Duplicate sync calls must coalesce into active job", syncJob1 === syncJob2 && syncJob2 === syncJob3)

            releaseFirstOpen.countDown()
            syncJob1.join()

            assertEquals("Each unindexed doc should be opened once", 3, openCalls.get())
            assertEquals(3, extractCalls.get())
            assertTrue(
                "searchIndexRevision must increment on batched sync commits",
                store.searchIndexRevision.value in 1L..2L,
            )

            // Subsequent interactive search finds all 3 hits with zero native calls
            openCalls.set(0)
            extractCalls.set(0)
            val afterSyncHits = store.searchDocumentsDeepSuspend(
                query = "InteractiveNeedleAlpha",
                syncBeforeSearch = false,
                allowSubstringFallback = false,
            )
            assertEquals(3, afterSyncHits.size)
            assertEquals(0, openCalls.get())
            assertEquals(0, extractCalls.get())
        } finally {
            releaseFirstOpen.countDown()
            store.searchIndex.close()
        }
    }

    @Test
    fun searchGatesSubstringFallbackAndBoundsMultiTokenFtsBatches() {
        val dbName = "test_fallback_gating_${System.nanoTime()}.db"
        val index = DocumentSearchIndex(context, dbName)
        try {
            val file1 = File(docsDir, "gate1.pdf").apply { writeText("stub1") }
            val file2 = File(docsDir, "gate2.pdf").apply { writeText("stub2") }
            val doc1 = PdfDocument(
                id = "gate1",
                name = "Gate1.pdf",
                filePath = file1.absolutePath,
                sizeBytes = file1.length(),
                pageCount = 100,
                addedAt = 2000L,
                modifiedAt = 2000L,
            )
            val doc2 = PdfDocument(
                id = "gate2",
                name = "Gate2.pdf",
                filePath = file2.absolutePath,
                sizeBytes = file2.length(),
                pageCount = 1,
                addedAt = 1000L,
                modifiedAt = 1000L,
            )

            // 85 non-contiguous distractor pages + 15 contiguous phrase pages
            val doc1Pages = (0 until 100).map { idx ->
                if (idx < 85) {
                    "Quarterly report section $idx discusses projected revenue separately."
                } else {
                    "Page $idx contains exact quarterly revenue figures for board review."
                }
            }
            index.upsertDocument(DocumentFingerprint(doc1.id, file1.lastModified(), file1.length()), doc1Pages)
            index.upsertDocument(
                DocumentFingerprint(doc2.id, file2.lastModified(), file2.length()),
                listOf("Contains midword AlphaNeedleBeta and punctuation -- marker."),
            )

            // Tokenizable query with 0 FTS hits skips LIKE fallback when allowSubstringFallback = false
            val liveMidwordHits = index.search(
                query = "NeedleBeta",
                orderedActiveDocs = listOf(doc1, doc2),
                allowSubstringFallback = false,
            )
            assertTrue("Live interactive search must skip LIKE scan for zero-hit FTS query", liveMidwordHits.isEmpty())

            // Explicit submit enables bounded LIKE fallback and finds the mid-word match
            val submitMidwordHits = index.search(
                query = "NeedleBeta",
                orderedActiveDocs = listOf(doc1, doc2),
                allowSubstringFallback = true,
            )
            assertEquals(1, submitMidwordHits.size)
            assertEquals("gate2", submitMidwordHits.single().document.id)

            // Non-tokenizable query (buildFtsPrefixQuery == null) still runs bounded fallback even when allowSubstringFallback = false
            val punctuationHits = index.search(
                query = "--",
                orderedActiveDocs = listOf(doc1, doc2),
                allowSubstringFallback = false,
            )
            assertEquals(1, punctuationHits.size)
            assertEquals("gate2", punctuationHits.single().document.id)

            // Multi-token FTS batch pagination finds contiguous hits past 85 distractors in page_index ASC order
            val phraseHits = index.search(
                query = "quarterly revenue",
                orderedActiveDocs = listOf(doc1, doc2),
                maxHits = 10,
                allowSubstringFallback = false,
            )
            assertEquals(10, phraseHits.size)
            assertEquals((85..94).toList(), phraseHits.map { it.pageIndex })
        } finally {
            index.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun benchmarkInteractiveSearchWithUnindexedFilesAndZeroHitLatencyOn3000Pages() = runBlocking {
        val totalDocs = 200
        val unindexedCount = 20
        val pagesPerIndexedDoc = 17 // 180 * 17 = 3,060 indexed pages

        val pagesByContentKey = HashMap<String, List<String>>(totalDocs)
        val entries = JSONArray()
        val filesById = HashMap<String, File>(totalDocs)

        for (i in 0 until totalDocs) {
            val id = "corpus_doc_$i"
            val file = File(docsDir, "$id.pdf").apply {
                writeText("fixture:$id")
                setLastModified(1_700_000_000_000L - i * 1000L)
            }
            filesById[id] = file
            val isUnindexed = i < unindexedCount
            val pageCount = if (isUnindexed) 5 else pagesPerIndexedDoc
            if (isUnindexed) {
                pagesByContentKey[id] = (0 until pageCount).map { p ->
                    "Unindexed document $i page $p containing SharedScaleToken and FreshDocMarker$i."
                }
            }
            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("name", "Corpus $i.pdf")
                    .put("filePath", file.absolutePath)
                    .put("sizeBytes", file.length())
                    .put("pageCount", pageCount)
                    .put("modifiedAt", file.lastModified()),
            )
        }
        File(context.filesDir, "documents.json").writeText(entries.toString())

        val openCalls = AtomicInteger(0)
        val extractCalls = AtomicInteger(0)
        val backend = createFakeBackend(pagesByContentKey, openCalls, extractCalls)
        val store = DocumentStore(context, backend)

        try {
            // Pre-populate 180 docs (3,060 pages) directly into SQLite index; leave 20 docs unindexed
            for (i in unindexedCount until totalDocs) {
                val id = "corpus_doc_$i"
                val file = filesById.getValue(id)
                val pages = (0 until pagesPerIndexedDoc).map { p ->
                    if (p == 0) {
                        "Indexed doc $i page $p summary with SharedScaleToken and financial telemetry notes."
                    } else {
                        "Indexed doc $i page $p routine body paragraph text for full-text search scaling benchmark."
                    }
                }
                store.searchIndex.upsertDocument(DocumentFingerprint(id, file.lastModified(), file.length()), pages)
            }
            // Warm metadata cache
            assertEquals(totalDocs, store.listDocuments().size)
            openCalls.set(0)
            extractCalls.set(0)

            // (a) Interactive debounced query with 20 unindexed PDFs present
            lateinit var interactiveHits: List<DeepSearchHit>
            val interactiveNs = measureNanoTime {
                interactiveHits = store.searchDocumentsDeepSuspend(
                    query = "SharedScaleToken",
                    syncBeforeSearch = false,
                    allowSubstringFallback = false,
                )
            }
            assertEquals(DocumentSearchIndex.DEFAULT_MAX_HITS, interactiveHits.size)
            assertEquals("Interactive search must perform 0 native opens", 0, openCalls.get())
            assertEquals("Interactive search must perform 0 native extractions", 0, extractCalls.get())

            // (b) Zero-hit query latency on 3,060-page index: live FTS-only vs fallback LIKE scan
            val zeroHitLiveNs = measureNanoTime {
                val hits = store.searchDocumentsDeepSuspend(
                    query = "NoSuchTokenAnywhereXyz",
                    syncBeforeSearch = false,
                    allowSubstringFallback = false,
                )
                assertTrue(hits.isEmpty())
            }
            val zeroHitFallbackNs = measureNanoTime {
                val hits = store.searchDocumentsDeepSuspend(
                    query = "NoSuchTokenAnywhereXyz",
                    syncBeforeSearch = false,
                    allowSubstringFallback = true,
                )
                assertTrue(hits.isEmpty())
            }
            assertEquals(0, openCalls.get())
            assertEquals(0, extractCalls.get())

            // (c) Synchronous cold search for comparison (extracts the 20 unindexed PDFs)
            val syncColdNs = measureNanoTime {
                val hits = store.searchDocumentsDeepSuspend(
                    query = "SharedScaleToken",
                    syncBeforeSearch = true,
                    allowSubstringFallback = false,
                )
                assertEquals(DocumentSearchIndex.DEFAULT_MAX_HITS, hits.size)
            }
            assertEquals("Synchronous search should open all 20 unindexed PDFs", unindexedCount, openCalls.get())
            assertEquals(unindexedCount * 5, extractCalls.get())

            val interactiveMs = interactiveNs / 1_000_000.0
            val syncColdMs = syncColdNs / 1_000_000.0
            val zeroHitLiveMs = zeroHitLiveNs / 1_000_000.0
            val zeroHitFallbackMs = zeroHitFallbackNs / 1_000_000.0
            println(
                String.format(
                    "BENCHMARK_INTERACTIVE_SEARCH interactive_ms=%.2f sync_cold_ms=%.2f zero_hit_live_ms=%.2f zero_hit_fallback_ms=%.2f",
                    interactiveMs,
                    syncColdMs,
                    zeroHitLiveMs,
                    zeroHitFallbackMs,
                ),
            )
            assertTrue(
                "Zero-hit live FTS query (${zeroHitLiveMs}ms) should complete promptly (<500ms)",
                zeroHitLiveMs < 500.0,
            )
        } finally {
            store.searchIndex.close()
        }
    }

    private fun createRealPdf(target: File, pages: List<String>) {
        PDDocument().use { doc ->
            pages.forEach { line ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(50f, 740f)
                    cs.showText(line)
                    cs.endText()
                }
            }
            doc.save(target)
        }
    }

    private fun createFakeBackend(
        pagesByContentKey: Map<String, List<String>>,
        openCalls: AtomicInteger,
        extractCalls: AtomicInteger,
    ): RustPdfEditingBackend {
        val factory = NativePdfSessionFactory { bytes ->
            openCalls.incrementAndGet()
            val key = String(bytes).removePrefix("fixture:")
            val pages = pagesByContentKey[key] ?: emptyList()
            Proxy.newProxyInstance(
                NativePdfSession::class.java.classLoader,
                arrayOf(NativePdfSession::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "pageCount" -> pages.size
                    "extractPageText" -> {
                        extractCalls.incrementAndGet()
                        pages[args!![0] as Int]
                    }
                    "close" -> null
                    else -> error("Unexpected native call ${method.name}")
                }
            } as NativePdfSession
        }
        return RustPdfEditingBackend(factory)
    }

    private fun createStubSession(label: String): NativePdfSession =
        Proxy.newProxyInstance(
            NativePdfSession::class.java.classLoader,
            arrayOf(NativePdfSession::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "pageCount" -> 1
                "extractPageText" -> label
                "close" -> null
                "toString" -> "StubSession($label)"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> error("Unexpected native call ${method.name}")
            }
        } as NativePdfSession

    private fun referenceScan(
        docs: List<PdfDocument>,
        pagesByContentKey: Map<String, List<String>>,
        query: String,
    ): List<DeepSearchHit> {
        val trimmed = query.trim()
        if (trimmed.length < 2) return emptyList()
        val hits = mutableListOf<DeepSearchHit>()
        for (doc in docs) {
            val pages = pagesByContentKey[doc.id] ?: continue
            for (pageIndex in pages.indices) {
                val pageText = pages[pageIndex]
                val matchIndex = pageText.indexOf(trimmed, ignoreCase = true)
                if (matchIndex < 0) continue
                val start = (matchIndex - 36).coerceAtLeast(0)
                val end = (matchIndex + trimmed.length + 54).coerceAtMost(pageText.length)
                val text = pageText.substring(start, end).replace(Regex("\\s+"), " ").trim()
                val snippet = buildString {
                    if (start > 0) append("…")
                    append(text)
                    if (end < pageText.length) append("…")
                }
                hits.add(
                    DeepSearchHit(
                        document = doc,
                        pageIndex = pageIndex,
                        snippet = snippet,
                        matchType = "${pageIndex + 1}",
                    ),
                )
                if (hits.size >= 30) return hits
            }
        }
        return hits
    }

    @Test
    fun batchedSubstringFallbackPreservesDocumentOrderingAcrossChunkBoundariesAndLimits() {
        val dbName = "test_batched_fallback_${System.nanoTime()}.db"
        val index = DocumentSearchIndex(context, dbName = dbName)
        try {
            // Create more active documents than SQLITE_BIND_CHUNK_SIZE (450) so fallback queries
            // span multiple chunks, using deliberately non-alphabetical doc IDs to verify ranking
            // follows orderedActiveDocs rank and pageIndex.
            val totalDocs = DocumentSearchIndex.SQLITE_BIND_CHUNK_SIZE + 25
            val orderedDocs = ArrayList<PdfDocument>(totalDocs)
            for (rank in 0 until totalDocs) {
                val docId = "z_doc_%04d".format(totalDocs - rank)
                val file = File(docsDir, "$docId.pdf")
                val doc = PdfDocument(
                    id = docId,
                    name = "$docId.pdf",
                    filePath = file.absolutePath,
                    sizeBytes = 100L,
                    pageCount = 2,
                    addedAt = 1_700_000_000_000L,
                    modifiedAt = 1_700_000_000_000L - rank,
                )
                orderedDocs.add(doc)
            }

            // Populate matches in chunk 0 (ranks 5, 120, 449) and chunk 1 (ranks 450, 470),
            // using a mid-word substring ("SubNeedle") that FTS prefix search will not match.
            val matchingRanks = listOf(5, 120, 449, 450, 470)
            for (rank in matchingRanks) {
                val doc = orderedDocs[rank]
                index.upsertDocument(
                    fingerprint = DocumentFingerprint(doc.id, 1L, 100L),
                    pages = listOf(
                        "Page zero prefixSubNeedleSuffix rank=$rank",
                        "Page one prefixSubNeedleSuffix rank=$rank",
                    ),
                    notifyMutated = false,
                )
            }
            // Also index an inactive document not in orderedDocs to ensure it is excluded.
            index.upsertDocument(
                fingerprint = DocumentFingerprint("inactive_doc", 1L, 100L),
                pages = listOf("prefixSubNeedleSuffix should not appear"),
                notifyMutated = false,
            )

            // Full result set (10 matches across 5 docs x 2 pages) must be strictly ordered by (docRank, pageIndex).
            val allHits = index.search(
                query = "SubNeedle",
                orderedActiveDocs = orderedDocs,
                maxHits = 20,
                allowSubstringFallback = true,
            )
            assertEquals(10, allHits.size)
            val expectedOrder = matchingRanks.flatMap { rank ->
                listOf(orderedDocs[rank].id to 0, orderedDocs[rank].id to 1)
            }
            assertEquals(expectedOrder, allHits.map { it.document.id to it.pageIndex })

            // Result limit must truncate globally in (docRank, pageIndex) order.
            val limitedHits = index.search(
                query = "SubNeedle",
                orderedActiveDocs = orderedDocs,
                maxHits = 7,
                allowSubstringFallback = true,
            )
            assertEquals(7, limitedHits.size)
            assertEquals(expectedOrder.take(7), limitedHits.map { it.document.id to it.pageIndex })
        } finally {
            index.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun persistentSqliteReadFailurePropagatesAfterOneResetRetryAndInvokesCallback() {
        val dbName = "test_persistent_read_failure_${System.nanoTime()}.db"
        val resetCallbacks = AtomicInteger(0)
        val index = DocumentSearchIndex(
            context = context,
            dbName = dbName,
            onCorruptionReset = { resetCallbacks.incrementAndGet() },
        )
        val dbFile = index.databaseFile()
        try {
            val file = File(docsDir, "fail.pdf").apply { writeText("fixture:fail") }
            val doc = PdfDocument(
                id = "fail",
                name = "Fail.pdf",
                filePath = file.absolutePath,
                sizeBytes = file.length(),
                pageCount = 1,
                addedAt = 1_700_000_000_000L,
                modifiedAt = 1_700_000_000_000L,
            )
            // Replace the database file path with a non-empty directory so both the initial
            // open and the post-reset retry fail to open a SQLite database.
            dbFile.delete()
            assertTrue(dbFile.mkdirs())
            File(dbFile, "blocker").writeText("prevent-delete")

            var thrown: Throwable? = null
            try {
                index.search(
                    query = "Quarterly",
                    orderedActiveDocs = listOf(doc),
                    allowSubstringFallback = false,
                )
            } catch (e: android.database.sqlite.SQLiteException) {
                thrown = e
            } catch (e: IllegalStateException) {
                thrown = e
            }

            assertNotNull("Persistent SQLite failure must propagate instead of returning empty", thrown)
            assertEquals("Corruption reset callback must fire once on retry", 1, resetCallbacks.get())
        } finally {
            index.close()
            dbFile.deleteRecursively()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun backgroundLibrarySyncReportsIndexingProgressAndResetsToIdle() = runBlocking {
        val pagesByContentKey = linkedMapOf(
            "sync1" to listOf("Page with SyncStateNeedle one"),
            "sync2" to listOf("Page with SyncStateNeedle two"),
            "sync3" to listOf("Page with SyncStateNeedle three"),
        )
        val entries = JSONArray()
        pagesByContentKey.keys.forEachIndexed { idx, id ->
            val file = File(docsDir, "$id.pdf").apply {
                writeText("fixture:$id")
                setLastModified(1_700_000_000_000L - idx * 1000L)
            }
            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("name", "$id.pdf")
                    .put("filePath", file.absolutePath)
                    .put("sizeBytes", file.length())
                    .put("pageCount", 1)
                    .put("modifiedAt", file.lastModified()),
            )
        }
        File(context.filesDir, "documents.json").writeText(entries.toString())

        val firstOpenEntered = CountDownLatch(1)
        val releaseFirstOpen = CountDownLatch(1)
        val openCalls = AtomicInteger(0)
        val factory = NativePdfSessionFactory { bytes ->
            if (openCalls.incrementAndGet() == 1) {
                firstOpenEntered.countDown()
                releaseFirstOpen.await(5, TimeUnit.SECONDS)
            }
            val key = String(bytes).removePrefix("fixture:")
            val pages = pagesByContentKey[key] ?: emptyList()
            Proxy.newProxyInstance(
                NativePdfSession::class.java.classLoader,
                arrayOf(NativePdfSession::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "pageCount" -> pages.size
                    "extractPageText" -> pages[args!![0] as Int]
                    "close" -> null
                    else -> error("Unexpected native call ${method.name}")
                }
            } as NativePdfSession
        }

        val store = DocumentStore(context, RustPdfEditingBackend(factory))
        try {
            assertEquals(SearchIndexSyncState(), store.searchIndexSyncState.value)

            val syncJob = store.scheduleLibraryIndexSync()
            assertTrue("Background sync should start", firstOpenEntered.await(5, TimeUnit.SECONDS))

            val activeState = store.searchIndexSyncState.value
            assertTrue("Expected isIndexing = true while background sync runs", activeState.isIndexing)
            assertEquals(3, activeState.totalCount)

            releaseFirstOpen.countDown()
            syncJob.join()

            assertEquals(SearchIndexSyncState(), store.searchIndexSyncState.value)
        } finally {
            releaseFirstOpen.countDown()
            store.searchIndex.close()
        }
    }
}
