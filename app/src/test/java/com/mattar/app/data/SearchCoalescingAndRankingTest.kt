package com.mattar.app.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.search.GlobalSearchSheet
import com.mattar.app.model.DeepSearchHit
import com.mattar.app.model.PdfDocument
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchCoalescingAndRankingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var docsDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        docsDir = File(context.filesDir, "documents").apply {
            deleteRecursively()
            mkdirs()
        }
        File(context.filesDir, "documents.json").delete()
        File(context.filesDir, "documents.json.bak").delete()
        context.deleteDatabase(DocumentSearchIndex.DEFAULT_DB_NAME)
    }

    @Test
    fun syncing20UnindexedPdfsBatchesRevisionsAndCoalescesGlobalSearchRefreshes() = runBlocking {
        val pagesByKey = linkedMapOf<String, List<String>>()
        val entries = JSONArray()
        for (i in 0 until 20) {
            val id = "sync_doc_$i"
            pagesByKey[id] = listOf("Document $i page 0 contains CoalesceTargetNeedle token.")
            val file = File(docsDir, "$id.pdf").apply {
                writeText("fixture:$id")
                setLastModified(1_700_000_000_000L - i * 1000L)
            }
            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("name", "Sync $i.pdf")
                    .put("filePath", file.absolutePath)
                    .put("sizeBytes", file.length())
                    .put("pageCount", 1)
                    .put("modifiedAt", file.lastModified()),
            )
        }
        File(context.filesDir, "documents.json").writeText(entries.toString())

        val factory = NativePdfSessionFactory { bytes ->
            val key = String(bytes).removePrefix("fixture:")
            val pages = pagesByKey[key] ?: emptyList()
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
            val initialRev = store.searchIndexRevision.value
            val job = store.scheduleLibraryIndexSync()
            job.join()

            val finalRev = store.searchIndexRevision.value
            val revBumps = finalRev - initialRev
            assertTrue("Expected at least 1 batched revision bump, got $revBumps", revBumps >= 1L)
            assertTrue(
                "Expected batched revision bumps << 20 for 20 PDFs, got $revBumps",
                revBumps <= 5L,
            )
            assertEquals(20, store.searchIndex.getIndexedDocumentIds().size)
        } finally {
            store.searchIndex.close()
        }

        // Verify GlobalSearchSheet coalesces rapid revision ticks into a single trailing refresh
        val sampleDoc = PdfDocument(
            id = "doc-1",
            name = "Report.pdf",
            filePath = "/tmp/Report.pdf",
            sizeBytes = 2048L,
            pageCount = 1,
            addedAt = 1_700_000_000_000L,
            modifiedAt = 1_700_000_000_000L,
        )
        var revision by mutableLongStateOf(0L)
        val deepSearchCalls = AtomicInteger(0)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MattarTheme {
                GlobalSearchSheet(
                    documents = listOf(sampleDoc),
                    searchIndexRevision = revision,
                    onSearchDeepContent = { query ->
                        deepSearchCalls.incrementAndGet()
                        if (query == "needle" && revision >= 20L) {
                            listOf(DeepSearchHit(sampleDoc, pageIndex = 0, snippet = "Coalesced needle hit"))
                        } else {
                            emptyList()
                        }
                    },
                    onOpenDocumentAtPage = { _, _ -> },
                    onLaunchTool = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(100)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("global_search_input").performTextInput("needle")
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.waitForIdle()
        assertEquals("Initial debounced search should run once", 1, deepSearchCalls.get())

        // Fire 20 rapid revision updates spaced 15ms apart (total 300ms < 350ms coalesce window)
        for (tick in 1L..20L) {
            Snapshot.withMutableSnapshot {
                revision = tick
            }
            composeRule.mainClock.advanceTimeBy(15)
        }
        // Advance past the 350ms coalesce delay
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText("Coalesced needle hit").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        assertTrue(
            "Expected far fewer than 20 deep search invocations for 20 rapid revisions, got ${deepSearchCalls.get()}",
            deepSearchCalls.get() <= 3,
        )
    }

    @Test
    fun concurrentWalReadsCompleteDuringActiveUpsertDocumentWrites() {
        val dbName = "test_wal_concurrency_${System.nanoTime()}.db"
        val index = DocumentSearchIndex(context, dbName)
        try {
            val seedFile = File(docsDir, "seed.pdf").apply { writeText("seed") }
            val seedDoc = PdfDocument(
                id = "seed",
                name = "Seed.pdf",
                filePath = seedFile.absolutePath,
                sizeBytes = seedFile.length(),
                pageCount = 2,
                addedAt = 1_700_000_000_000L,
                modifiedAt = 1_700_000_000_000L,
            )
            index.upsertDocument(
                DocumentFingerprint(seedDoc.id, seedFile.lastModified(), seedFile.length()),
                listOf("Seed page with ConcurrentWalNeedle token", "Second page body"),
            )

            val writerStarted = CountDownLatch(1)
            val writerDone = CountDownLatch(1)
            val errorRef = AtomicReference<Throwable?>(null)
            val successfulReads = AtomicInteger(0)

            val writer = Thread {
                try {
                    writerStarted.countDown()
                    for (i in 0 until 25) {
                        val pages = (0 until 5).map { p ->
                            "Bulk write doc $i page $p containing ConcurrentWalNeedle content."
                        }
                        index.upsertDocument(
                            DocumentFingerprint("bulk_$i", 1000L + i, 512L),
                            pages,
                            notifyMutated = false,
                        )
                    }
                } catch (t: Throwable) {
                    errorRef.compareAndSet(null, t)
                } finally {
                    writerDone.countDown()
                }
            }

            val reader = Thread {
                try {
                    assertTrue(writerStarted.await(5, TimeUnit.SECONDS))
                    repeat(20) {
                        val hits = index.search(
                            query = "ConcurrentWalNeedle",
                            orderedActiveDocs = listOf(seedDoc),
                            allowSubstringFallback = false,
                        )
                        assertEquals(1, hits.size)
                        assertEquals("seed", hits.single().document.id)
                        successfulReads.incrementAndGet()
                    }
                } catch (t: Throwable) {
                    errorRef.compareAndSet(null, t)
                }
            }

            writer.start()
            reader.start()
            assertTrue("Writer should finish within timeout", writerDone.await(15, TimeUnit.SECONDS))
            reader.join(15_000L)
            writer.join(5_000L)

            assertEquals("No exceptions expected during concurrent WAL read/write", null, errorRef.get())
            assertEquals(20, successfulReads.get())
        } finally {
            index.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun ftsAndFallbackRankingMatchOn250DocumentSyntheticIndex() {
        val dbName = "test_250_doc_ranking_${System.nanoTime()}.db"
        val index = DocumentSearchIndex(context, dbName)
        try {
            val totalDocs = 250
            val orderedDocs = ArrayList<PdfDocument>(totalDocs)
            val pagesByDocId = HashMap<String, List<String>>(totalDocs)

            for (i in 0 until totalDocs) {
                val id = "doc_$i"
                val file = File(docsDir, "$id.pdf").apply { writeText("stub_$i") }
                val doc = PdfDocument(
                    id = id,
                    name = "Doc $i.pdf",
                    filePath = file.absolutePath,
                    sizeBytes = file.length(),
                    pageCount = 4,
                    addedAt = 1_700_000_000_000L - i * 1000L,
                    modifiedAt = 1_700_000_000_000L - i * 1000L,
                )
                orderedDocs.add(doc)

                val pages = listOf(
                    // Page 0: single-token hits in docs >= 205 (crosses old 200-doc chunk boundary)
                    if (i >= 205) {
                        "Late rank document $i page 0 with BoundaryTokenMatch here."
                    } else {
                        "Early document $i page 0 routine financial notes."
                    },
                    // Page 1: multi-token distractor (both words separate) vs contiguous phrase in even docs >= 10
                    if (i >= 10 && i % 2 == 0) {
                        "Quarterly revenue summary for document $i."
                    } else {
                        "Quarterly notes discussing projected revenue separately for $i."
                    },
                    // Page 2: mid-word substring fallback target in docs 5..45
                    if (i in 5..45) {
                        "Document $i contains PrefixMidwordSuffix token on page three."
                    } else {
                        "Document $i general appendix content."
                    },
                    // Page 3: common single-token hit across all docs to verify top-K rank ordering
                    "AllDocsCommonToken appears on page four of document $i.",
                )
                pagesByDocId[id] = pages
                index.upsertDocument(
                    DocumentFingerprint(id, file.lastModified(), file.length()),
                    pages,
                    notifyMutated = false,
                )
            }

            fun referenceScan(query: String, maxHits: Int = DocumentSearchIndex.DEFAULT_MAX_HITS): List<DeepSearchHit> {
                val hits = ArrayList<DeepSearchHit>()
                for (doc in orderedDocs) {
                    val pages = pagesByDocId[doc.id].orEmpty()
                    for (pageIndex in pages.indices) {
                        val hit = DocumentSearchIndex.buildHitOrNull(doc, pageIndex, pages[pageIndex], query)
                            ?: continue
                        hits.add(hit)
                        if (hits.size >= maxHits) return hits
                    }
                }
                return hits
            }

            // 1. Single-token query crossing >200-doc boundary
            lateinit var boundaryHits: List<DeepSearchHit>
            val boundaryNs = measureNanoTime {
                boundaryHits = index.search("BoundaryTokenMatch", orderedDocs, allowSubstringFallback = false)
            }
            assertEquals(referenceScan("BoundaryTokenMatch"), boundaryHits)
            assertEquals(30, boundaryHits.size)
            assertEquals("doc_205", boundaryHits.first().document.id)

            // 2. Single-token common query verifying exact top-30 rank order
            lateinit var commonHits: List<DeepSearchHit>
            val commonNs = measureNanoTime {
                commonHits = index.search("AllDocsCommonToken", orderedDocs, allowSubstringFallback = false)
            }
            assertEquals(referenceScan("AllDocsCommonToken"), commonHits)
            assertEquals((0 until 30).map { "doc_$it" }, commonHits.map { it.document.id })

            // 3. Multi-token phrase query past distractors
            lateinit var phraseHits: List<DeepSearchHit>
            val phraseNs = measureNanoTime {
                phraseHits = index.search("quarterly revenue", orderedDocs, allowSubstringFallback = false)
            }
            assertEquals(referenceScan("quarterly revenue"), phraseHits)
            assertEquals(30, phraseHits.size)

            // 4. Mid-word substring fallback query stopping early at maxHits = 30
            lateinit var fallbackHits: List<DeepSearchHit>
            val fallbackNs = measureNanoTime {
                fallbackHits = index.search("MidwordSuffix", orderedDocs, allowSubstringFallback = true)
            }
            assertEquals(referenceScan("MidwordSuffix"), fallbackHits)
            assertEquals(30, fallbackHits.size)
            assertEquals("doc_5", fallbackHits.first().document.id)
            assertEquals("doc_34", fallbackHits.last().document.id)

            println(
                String.format(
                    "BENCHMARK_250_DOC boundary_ms=%.2f common_ms=%.2f phrase_ms=%.2f fallback_ms=%.2f",
                    boundaryNs / 1_000_000.0,
                    commonNs / 1_000_000.0,
                    phraseNs / 1_000_000.0,
                    fallbackNs / 1_000_000.0,
                ),
            )
        } finally {
            index.close()
            context.deleteDatabase(dbName)
        }
    }
}
