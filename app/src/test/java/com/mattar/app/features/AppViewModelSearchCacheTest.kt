package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppViewModelSearchCacheTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        viewModelStore = ViewModelStore()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
    }

    private class FakePdfBackend : PdfNativeBackend {
        override fun openDocument(file: File): PdfNativeDocument {
            val pageInfos = PdfBoxMemory.withDocument(file, emptyList()) { doc ->
                (0 until doc.numberOfPages).map { idx ->
                    val page = doc.getPage(idx)
                    val crop = page.cropBox ?: page.mediaBox
                    PdfPageInfo(index = idx, widthPt = crop.width, heightPt = crop.height)
                }
            }
            return object : PdfNativeDocument {
                override fun getPageCount(): Int = pageInfos.size

                override fun readPageInfo(index: Int): PdfPageInfo = pageInfos[index]

                override fun renderPageBitmap(
                    index: Int,
                    bitmap: Bitmap,
                    renderWidth: Int,
                    renderHeight: Int,
                    renderAnnot: Boolean,
                    backgroundColor: Int,
                ) {
                    bitmap.eraseColor(Color.WHITE)
                }

                override fun close() {}
            }
        }

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument {
            throw UnsupportedOperationException("Not used in test")
        }
    }

    private fun buildMultiPagePdf(name: String, pageCount: Int): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            for (p in 0 until pageCount) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(60f, 700f)
                    cs.showText("Page ${p + 1} content")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun awaitCondition(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private fun openDocumentInViewModel(name: String, pageCount: Int): AppViewModel {
        val pdfFile = buildMultiPagePdf(name, pageCount)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(app) as T
        }
        val viewModel = ViewModelProvider(viewModelStore, factory)[name, AppViewModel::class.java]
        viewModel.autoSaveDebounceMs = 60_000L
        awaitCondition { viewModel.libraryLoaded.value }
        val fakeBackend = FakePdfBackend()
        viewModel.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = fakeBackend, textBackend = null)
        }
        val now = System.currentTimeMillis()
        val doc = PdfDocument(
            id = "doc_${name.substringBefore('.')}",
            name = name,
            filePath = pdfFile.absolutePath,
            pageCount = pageCount,
            sizeBytes = pdfFile.length(),
            addedAt = now,
            modifiedAt = now,
        )
        viewModel.openEditor(doc)
        awaitCondition {
            val s = viewModel.editor.value
            !s.isLoading && s.session != null && s.pageCount == pageCount
        }
        return viewModel
    }

    @Test
    fun searchReusesCachedPageTextAcrossRepeatedQueriesAndMatchCaseToggle() = runBlocking(Dispatchers.IO) {
        val viewModel = openDocumentInViewModel("search_cache_reuse.pdf", pageCount = 4)
        val pageTexts = listOf(
            "Alpha intro paragraph\nwith Alpha again",
            "Beta section has alpha lowercase",
            "Gamma section without matches",
            "Delta mentions Beta and ALPHA",
        )
        val extractedPages = CopyOnWriteArrayList<Int>()
        viewModel.searchPageTextExtractor = { _, _, pageIndex ->
            extractedPages.add(pageIndex)
            pageTexts[pageIndex]
        }

        // First query populates cache for all 4 pages.
        val firstHits = viewModel.search("alpha", matchCase = false)
        assertEquals(listOf(0, 1, 2, 3), extractedPages.toList())
        assertEquals(4, viewModel.cachedPageTextCountForTesting())
        assertEquals(listOf(0, 0, 1, 3), firstHits.map { it.pageIndex })
        assertEquals(0, firstHits[0].matchStart)
        assertTrue(firstHits[0].snippet.contains("Alpha intro paragraph"))
        assertFalse("Snippet must replace newlines with spaces", firstHits[0].snippet.contains('\n'))

        // Second query reuses cache with zero page extractions.
        extractedPages.clear()
        val secondHits = viewModel.search("beta", matchCase = false)
        assertTrue("Expected zero extractions on warm query, got $extractedPages", extractedPages.isEmpty())
        assertEquals(listOf(1, 3), secondHits.map { it.pageIndex })

        // Toggling Match Case reuses original cached text with zero page extractions.
        val caseSensitiveHits = viewModel.search("Alpha", matchCase = true)
        assertTrue("Expected zero extractions on Match Case toggle, got $extractedPages", extractedPages.isEmpty())
        assertEquals(listOf(0, 0), caseSensitiveHits.map { it.pageIndex })

        viewModel.closeEditor()
        awaitCondition { viewModel.editor.value.session == null }
        assertEquals("Closing editor must clear cached page text", 0, viewModel.cachedPageTextCountForTesting())
    }

    @Test
    fun scopedReloadInvalidatesOnlyEditedTextPagesAndFullReloadClearsCache() = runBlocking(Dispatchers.IO) {
        val viewModel = openDocumentInViewModel("search_cache_invalidation.pdf", pageCount = 4)
        val pageTexts = mutableListOf(
            "Page 0 alpha",
            "Page 1 alpha original",
            "Page 2 alpha",
            "Page 3 alpha",
        )
        val extractedPages = CopyOnWriteArrayList<Int>()
        viewModel.searchPageTextExtractor = { _, _, pageIndex ->
            extractedPages.add(pageIndex)
            pageTexts.getOrElse(pageIndex) { "Page $pageIndex extra" }
        }

        // Warm all 4 pages in cache.
        val initialHits = viewModel.search("alpha")
        assertEquals(4, initialHits.size)
        assertEquals(listOf(0, 1, 2, 3), extractedPages.toList())

        // 1. Non-TEXT edit (ink annotation on page 2) must keep all cached pages intact.
        extractedPages.clear()
        val vBeforeInk = viewModel.editor.value.version
        viewModel.addInkAnnotation(
            PdfInkAnnotation(
                id = "ink_p2",
                pageIndex = 2,
                paths = listOf(
                    InkPath(
                        points = listOf(InkPoint(40f, 80f), InkPoint(120f, 140f)),
                        color = 0xFF1D4ED8.toInt(),
                        strokeWidth = 3f,
                    ),
                ),
            ),
        )
        awaitCondition { viewModel.editor.value.version == vBeforeInk + 1 }
        assertEquals(4, viewModel.cachedPageTextCountForTesting())
        viewModel.search("alpha")
        assertTrue("Non-TEXT edit must not invalidate cached page text", extractedPages.isEmpty())

        // 2. Scoped TEXT edit on page 1 (addFormMark affects EditorRefreshDomain.TEXT)
        // must invalidate ONLY page 1.
        pageTexts[1] = "Page 1 updated omega"
        val vBeforeText = viewModel.editor.value.version
        viewModel.addFormMark(pageIndex = 1, markType = "text", text = "omega", x = 100f, y = 200f)
        awaitCondition { viewModel.editor.value.version == vBeforeText + 1 }

        assertTrue("Page 0 must remain cached", viewModel.hasCachedPageTextForTesting(0))
        assertFalse("Edited page 1 must be invalidated", viewModel.hasCachedPageTextForTesting(1))
        assertTrue("Page 2 must remain cached", viewModel.hasCachedPageTextForTesting(2))
        assertTrue("Page 3 must remain cached", viewModel.hasCachedPageTextForTesting(3))

        extractedPages.clear()
        val hitsAfterEdit = viewModel.search("omega")
        assertEquals("Only invalidated page 1 should be re-extracted", listOf(1), extractedPages.toList())
        assertEquals(listOf(1), hitsAfterEdit.map { it.pageIndex })

        // 3. Structural edit (full reload via insertBlankPage) must clear the entire cache.
        val vBeforeInsert = viewModel.editor.value.version
        viewModel.insertBlankPage(atIndex = 2)
        awaitCondition { viewModel.editor.value.version == vBeforeInsert + 1 }
        assertEquals("Full reload must clear page text cache", 0, viewModel.cachedPageTextCountForTesting())

        viewModel.closeEditor()
        awaitCondition { viewModel.editor.value.session == null }
    }

    @Test
    fun searchRespectsMaxHitsCapAndExitsEarly() = runBlocking(Dispatchers.IO) {
        val viewModel = openDocumentInViewModel("search_hit_cap.pdf", pageCount = 10)
        val extractedPages = CopyOnWriteArrayList<Int>()
        // 30 occurrences per page => 300 total across 10 pages.
        val repeatedPageText = List(30) { "needle" }.joinToString(" ")
        viewModel.searchPageTextExtractor = { _, _, pageIndex ->
            extractedPages.add(pageIndex)
            repeatedPageText
        }

        // Custom cap of 45 stops on page 1 (30 on page 0 + 15 on page 1), never scanning pages 2..9.
        val cappedHits = viewModel.search("needle", matchCase = false, maxHits = 45)
        assertEquals(45, cappedHits.size)
        assertEquals(listOf(0, 1), extractedPages.toList())
        assertEquals(30, cappedHits.count { it.pageIndex == 0 })
        assertEquals(15, cappedHits.count { it.pageIndex == 1 })

        // Default cap (200) stops at 200 hits (pages 0..6, 30 * 6 + 20 = 200), never scanning pages 7..9.
        extractedPages.clear()
        val defaultCapHits = viewModel.search("needle", matchCase = false)
        assertEquals(AppViewModel.DEFAULT_MAX_SEARCH_HITS, defaultCapHits.size)
        assertEquals(
            "Only uncached pages 2..6 should be extracted before hitting default 200 cap",
            listOf(2, 3, 4, 5, 6),
            extractedPages.toList(),
        )

        viewModel.closeEditor()
        awaitCondition { viewModel.editor.value.session == null }
    }

    @Test
    fun cancellingInFlightSearchStopsPageScanningImmediately() = runBlocking(Dispatchers.IO) {
        val viewModel = openDocumentInViewModel("search_cancel.pdf", pageCount = 20)
        val enteredPageOne = CountDownLatch(1)
        val releasePageOne = CountDownLatch(1)
        val extractedCount = AtomicInteger(0)

        viewModel.searchPageTextExtractor = { _, _, pageIndex ->
            extractedCount.incrementAndGet()
            if (pageIndex == 1) {
                enteredPageOne.countDown()
                releasePageOne.await(5, TimeUnit.SECONDS)
            }
            "Page $pageIndex sample text"
        }

        var caughtCancellation = false
        val job = launch(Dispatchers.Default) {
            try {
                viewModel.search("sample")
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }

        assertTrue("Search should reach page 1", enteredPageOne.await(5, TimeUnit.SECONDS))
        job.cancel()
        releasePageOne.countDown()
        job.join()

        assertTrue("Cancelled search coroutine should observe CancellationException", caughtCancellation)
        assertTrue(
            "Cancelled search should stop at next ensureActive() check instead of scanning all 20 pages, scanned=${extractedCount.get()}",
            extractedCount.get() <= 2,
        )

        viewModel.closeEditor()
        awaitCondition { viewModel.editor.value.session == null }
    }

    @Test
    fun warmSearchReusesAllFiftyPagesAcrossDifferentQueries() = runBlocking(Dispatchers.IO) {
        val viewModel = openDocumentInViewModel("search_50p.pdf", pageCount = 50)
        val extractionCount = AtomicInteger(0)
        viewModel.searchPageTextExtractor = { _, _, pageIndex ->
            extractionCount.incrementAndGet()
            if (pageIndex % 10 == 0) "Quarterly revenue" else "Appendix"
        }
        assertEquals(5, viewModel.search("quarterly").size)
        assertEquals(50, extractionCount.get())
        assertEquals(45, viewModel.search("appendix").size)
        assertEquals(5, viewModel.search("revenue").size)
        assertEquals(5, viewModel.search("QUARTERLY").size)
        assertEquals("Warm searches should perform no extractions", 50, extractionCount.get())
        viewModel.closeEditor()
    }

    @Test
    fun searchEvictsOldPagesAndSkipsOversizedEntriesWithoutLosingMatches() = runBlocking(Dispatchers.IO) {
        val viewModel = openDocumentInViewModel("cache_limit.pdf", pageCount = 4)
        viewModel.searchPageTextExtractor = { _, _, page ->
            "Needle " + "A".repeat(if (page == 3) 1_100_000 else 400_000)
        }
        assertEquals(4, viewModel.search("needle").size)
        assertFalse(viewModel.hasCachedPageTextForTesting(0))
        assertTrue(viewModel.hasCachedPageTextForTesting(1))
        assertTrue(viewModel.hasCachedPageTextForTesting(2))
        assertFalse(viewModel.hasCachedPageTextForTesting(3))
        assertEquals(4, viewModel.search("Needle", matchCase = true).size)
        viewModel.closeEditor()
    }

    @Test
    fun pagedSearchResumesInsideAPageAndDetectsAnExactLastWindow() = runBlocking(Dispatchers.IO) {
        val viewModel = openDocumentInViewModel("search_windows.pdf", pageCount = 2)
        viewModel.searchPageTextExtractor = { _, _, page -> "ab ".repeat(if (page == 0) 250 else 150) }
        val first = viewModel.searchPage("ab", true, 0)
        val second = viewModel.searchPage("ab", true, first.hits.size)
        assertTrue(first.hasMore)
        assertFalse(second.hasMore)
        assertEquals(200, first.hits.size)
        assertEquals(200, second.hits.size)
        assertEquals(600, second.hits.first().matchStart)
        val all = viewModel.search("ab", maxHits = 500)
        assertEquals(all.map { it.pageIndex to it.matchStart }, (first.hits + second.hits).map { it.pageIndex to it.matchStart })
        viewModel.closeEditor()
    }

    @Test
    fun nativeRustBackendPopulatesCacheAndPreservesMatchBoundsOnWarmQueries() = runBlocking(Dispatchers.IO) {
        val viewModel = openDocumentInViewModel("search_native_test.pdf", pageCount = 3)
        assumeNotNull("Requires native libmattar_ffi.so", viewModel.rustBackend)

        // First search populates the cache through real RustPdfEditingBackend.extractPageText.
        val coldHits = viewModel.search("Page 2", matchCase = false)
        assertEquals(listOf(1), coldHits.map { it.pageIndex })
        assertTrue("Match bounds should be computed for matching page", coldHits[0].matchBounds.isNotEmpty())
        assertEquals(3, viewModel.cachedPageTextCountForTesting())

        // Subsequent query and case-sensitive toggle return consistent results from cache.
        val warmCaseHits = viewModel.search("Page 2", matchCase = true)
        assertEquals(coldHits.map { it.pageIndex }, warmCaseHits.map { it.pageIndex })
        assertEquals(coldHits.map { it.matchStart }, warmCaseHits.map { it.matchStart })
        assertEquals(coldHits.map { it.snippet }, warmCaseHits.map { it.snippet })

        val warmNoMatch = viewModel.search("page 2", matchCase = true)
        assertTrue(warmNoMatch.isEmpty())

        viewModel.closeEditor()
        awaitCondition { viewModel.editor.value.session == null }
        assertEquals(0, viewModel.cachedPageTextCountForTesting())
    }

    @Test
    fun wholeWordSearch_excludesPartialSubstringsAndCombinesWithMatchCaseAndUnicode() = runBlocking(Dispatchers.IO) {
        val viewModel = openDocumentInViewModel("whole_word_search.pdf", pageCount = 2)
        viewModel.searchPageTextExtractor = { _, _, page ->
            when (page) {
                0 -> "A cat sat on the catalog while Cat. watched scatter and _cat_."
                else -> "Un café! Mais pas des cafés ni décaféiné."
            }
        }

        // Substring search matches all occurrences of "cat" regardless of boundaries.
        val substringHits = viewModel.search("cat", matchCase = false, matchWholeWord = false)
        assertEquals(5, substringHits.size)

        // Whole-word case-insensitive search matches "cat" and "Cat." only (excludes "catalog", "scatter", "_cat_").
        val wholeWordHits = viewModel.search("cat", matchCase = false, matchWholeWord = true)
        assertEquals(listOf(2, 31), wholeWordHits.map { it.matchStart })

        // Combined whole-word + case-sensitive search matches only lowercase "cat" (not "Cat.").
        val wholeWordCaseHits = viewModel.search("cat", matchCase = true, matchWholeWord = true)
        assertEquals(listOf(2), wholeWordCaseHits.map { it.matchStart })

        val upperWholeWordHits = viewModel.searchPage("Cat", matchCase = true, matchWholeWord = true, offset = 0)
        assertEquals(listOf(31), upperWholeWordHits.hits.map { it.matchStart })

        // Unicode-aware word boundaries: "café" matches "café!" but not "cafés" or "décaféiné".
        val unicodeWholeWordHits = viewModel.search("café", matchCase = false, matchWholeWord = true)
        assertEquals(listOf(1 to 3), unicodeWholeWordHits.map { it.pageIndex to it.matchStart })

        viewModel.closeEditor()
    }
}
