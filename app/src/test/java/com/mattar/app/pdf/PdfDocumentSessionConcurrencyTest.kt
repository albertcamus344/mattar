package com.mattar.app.pdf

import android.graphics.Bitmap
import android.graphics.Color
import com.mattar.app.model.PdfPageInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class PdfDocumentSessionConcurrencyTest {
    private class FakePdfNativeDocument(
        private val pages: List<PdfPageInfo>,
        private val onReadPageInfo: ((Int) -> Unit)? = null,
        private val onRender: ((Int, Bitmap, Int, Int) -> Unit)? = null,
        private val onClose: (() -> Unit)? = null,
    ) : PdfNativeDocument {
        val closed = AtomicBoolean(false)
        val renderCalls = AtomicInteger(0)

        override fun getPageCount(): Int = pages.size

        override fun readPageInfo(index: Int): PdfPageInfo {
            onReadPageInfo?.invoke(index)
            return pages[index]
        }

        override fun renderPageBitmap(
            index: Int,
            bitmap: Bitmap,
            renderWidth: Int,
            renderHeight: Int,
            renderAnnot: Boolean,
            backgroundColor: Int,
        ) {
            renderCalls.incrementAndGet()
            onRender?.invoke(index, bitmap, renderWidth, renderHeight)
        }

        override fun close() {
            closed.set(true)
            onClose?.invoke()
        }
    }

    private class FakePdfNativeBackend(
        private val openDocHandler: (File) -> PdfNativeDocument,
        private val openMemoryHandler: (ByteArray) -> PdfNativeDocument = {
            FakePdfNativeDocument(listOf(PdfPageInfo(0, 612f, 792f)))
        },
    ) : PdfNativeBackend {
        override fun openDocument(file: File): PdfNativeDocument = openDocHandler(file)

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument = openMemoryHandler(pdfBytes)
    }

    private fun tempPdfFile(name: String): File {
        val file = File.createTempFile(name, ".pdf")
        file.deleteOnExit()
        file.writeBytes("%PDF-1.4\n%%EOF\n".toByteArray())
        return file
    }

    @Test
    fun pageInfoAndPageSizeDoNotBlockWhileRenderPageHoldsNativeLock() {
        val pages = listOf(
            PdfPageInfo(0, 612f, 792f),
            PdfPageInfo(1, 595f, 842f),
            PdfPageInfo(2, 792f, 612f),
        )
        val renderStarted = CountDownLatch(1)
        val allowRenderFinish = CountDownLatch(1)

        val backend = FakePdfNativeBackend(
            openDocHandler = {
                FakePdfNativeDocument(
                    pages = pages,
                    onRender = { _, _, _, _ ->
                        renderStarted.countDown()
                        assertTrue(
                            "Render should be released before timeout",
                            allowRenderFinish.await(5, TimeUnit.SECONDS),
                        )
                    },
                )
            },
        )

        val session = PdfDocumentSession(
            file = tempPdfFile("concurrent_page_info"),
            backend = backend,
            textBackend = null,
        )

        val executor = Executors.newSingleThreadExecutor()
        try {
            val renderFuture = executor.submit<Bitmap?> {
                session.renderPage(index = 0, targetWidthPx = 600)
            }
            assertTrue("Background render did not acquire native lock", renderStarted.await(2, TimeUnit.SECONDS))

            val startNs = System.nanoTime()
            for (i in pages.indices) {
                val info = session.pageInfo(i)
                val size = session.pageSize(i)
                assertEquals(pages[i].widthPt, info.widthPt, 0.01f)
                assertEquals(pages[i].heightPt, info.heightPt, 0.01f)
                assertEquals(pages[i].widthPt, size.width, 0.01f)
                assertEquals(pages[i].heightPt, size.height, 0.01f)
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            assertTrue(
                "pageInfo/pageSize blocked on native render lock (took ${elapsedMs}ms)",
                elapsedMs < 50.0,
            )

            allowRenderFinish.countDown()
            val rendered = renderFuture.get(5, TimeUnit.SECONDS)
            assertNotNull(rendered)
        } finally {
            allowRenderFinish.countDown()
            executor.shutdownNow()
            session.close()
        }
    }

    @Test
    fun pageInfoDoesNotBlockWhileRenderMemoryPdfPageHoldsNativeLock() {
        val pages = listOf(
            PdfPageInfo(0, 500f, 700f),
            PdfPageInfo(1, 800f, 600f),
        )
        val renderStarted = CountDownLatch(1)
        val allowRenderFinish = CountDownLatch(1)

        val backend = FakePdfNativeBackend(
            openDocHandler = { FakePdfNativeDocument(pages = pages) },
            openMemoryHandler = {
                FakePdfNativeDocument(
                    pages = listOf(PdfPageInfo(0, 500f, 700f)),
                    onRender = { _, _, _, _ ->
                        renderStarted.countDown()
                        assertTrue(allowRenderFinish.await(5, TimeUnit.SECONDS))
                    },
                )
            },
        )

        val session = PdfDocumentSession(
            file = tempPdfFile("concurrent_mem_render"),
            backend = backend,
            textBackend = null,
        )

        val executor = Executors.newSingleThreadExecutor()
        try {
            val renderFuture = executor.submit<Bitmap?> {
                session.renderMemoryPdfPage(
                    pdfBytes = "%PDF-1.4\n%%EOF\n".toByteArray(),
                    pageIndex = 0,
                    targetWidthPx = 600,
                )
            }
            assertTrue(renderStarted.await(2, TimeUnit.SECONDS))

            val startNs = System.nanoTime()
            val info1 = session.pageInfo(1)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

            assertEquals(800f, info1.widthPt, 0.01f)
            assertEquals(600f, info1.heightPt, 0.01f)
            assertTrue("pageInfo blocked on renderMemoryPdfPage (took ${elapsedMs}ms)", elapsedMs < 50.0)

            allowRenderFinish.countDown()
            assertNotNull(renderFuture.get(5, TimeUnit.SECONDS))
        } finally {
            allowRenderFinish.countDown()
            executor.shutdownNow()
            session.close()
        }
    }

    @Test
    fun benchmarkPageInfoWorstCaseLatencyUnderActiveRenderLoad() {
        val pageCount = 20
        val pages = List(pageCount) { idx -> PdfPageInfo(idx, 612f + idx, 792f) }
        val renderSleepMs = 25L
        val keepRendering = AtomicBoolean(true)
        val firstRenderEntered = CountDownLatch(1)

        val backend = FakePdfNativeBackend(
            openDocHandler = {
                FakePdfNativeDocument(
                    pages = pages,
                    onRender = { _, _, _, _ ->
                        firstRenderEntered.countDown()
                        java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(renderSleepMs))
                    },
                )
            },
        )

        val session = PdfDocumentSession(
            file = tempPdfFile("benchmark_page_info"),
            backend = backend,
            maxCacheEntries = 2,
            textBackend = null,
        )
        session.hydratePageDimensions()

        val executor = Executors.newSingleThreadExecutor()
        try {
            val renderTask = executor.submit {
                var idx = 0
                while (keepRendering.get()) {
                    session.renderPage(idx % pageCount, 400 + (idx % 3) * 40)
                    idx++
                }
            }
            assertTrue(firstRenderEntered.await(2, TimeUnit.SECONDS))

            // Measure lock-free pageInfo worst-case latency across 200 lookups under active render load.
            var lockFreeMaxNs = 0L
            for (i in 0 until 200) {
                val t0 = System.nanoTime()
                val info = session.pageInfo(i % pageCount)
                val dt = System.nanoTime() - t0
                assertEquals(612f + (i % pageCount), info.widthPt, 0.01f)
                if (dt > lockFreeMaxNs) lockFreeMaxNs = dt
            }

            // Measure simulated coarse-lock baseline (acquiring nativeLock during active render load).
            var coarseLockMaxNs = 0L
            for (i in 0 until 5) {
                val t0 = System.nanoTime()
                synchronized(session.nativeLock) {
                    session.pageInfo(i % pageCount)
                }
                val dt = System.nanoTime() - t0
                if (dt > coarseLockMaxNs) coarseLockMaxNs = dt
            }

            val lockFreeMaxMs = lockFreeMaxNs / 1_000_000.0
            val coarseLockMaxMs = coarseLockMaxNs / 1_000_000.0
            println(
                "PdfDocumentSession benchmark: lockFreeMaxMs=%.3fms vs coarseLockMaxMs=%.3fms"
                    .format(lockFreeMaxMs, coarseLockMaxMs),
            )

            assertTrue(
                "Lock-free pageInfo worst-case (${lockFreeMaxMs}ms) must be under 10ms",
                lockFreeMaxMs < 10.0,
            )
            assertTrue(
                "Lock-free pageInfo (${lockFreeMaxMs}ms) must beat coarse-lock baseline (${coarseLockMaxMs}ms)",
                lockFreeMaxMs < coarseLockMaxMs,
            )

            keepRendering.set(false)
            renderTask.get(5, TimeUnit.SECONDS)
        } finally {
            keepRendering.set(false)
            executor.shutdownNow()
            session.close()
        }
    }

    @Test
    fun bitmapCacheHitDoesNotBlockOnNativeRenderLock() {
        val pages = listOf(
            PdfPageInfo(0, 612f, 792f),
            PdfPageInfo(1, 612f, 792f),
        )
        val page1RenderStarted = CountDownLatch(1)
        val allowPage1Finish = CountDownLatch(1)

        val backend = FakePdfNativeBackend(
            openDocHandler = {
                FakePdfNativeDocument(
                    pages = pages,
                    onRender = { idx, _, _, _ ->
                        if (idx == 1) {
                            page1RenderStarted.countDown()
                            assertTrue(allowPage1Finish.await(5, TimeUnit.SECONDS))
                        }
                    },
                )
            },
        )

        val session = PdfDocumentSession(
            file = tempPdfFile("cache_hit_nonblocking"),
            backend = backend,
            textBackend = null,
        )

        val executor = Executors.newSingleThreadExecutor()
        try {
            val cachedPage0 = session.renderPage(0, 400)
            assertNotNull(cachedPage0)

            val page1Future = executor.submit<Bitmap?> {
                session.renderPage(1, 400)
            }
            assertTrue(page1RenderStarted.await(2, TimeUnit.SECONDS))

            val startNs = System.nanoTime()
            val hit = session.renderPage(0, 400)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

            assertSame(cachedPage0, hit)
            assertTrue("Cache hit blocked on native render lock (took ${elapsedMs}ms)", elapsedMs < 50.0)

            allowPage1Finish.countDown()
            assertNotNull(page1Future.get(5, TimeUnit.SECONDS))
        } finally {
            allowPage1Finish.countDown()
            executor.shutdownNow()
            session.close()
        }
    }

    @Test
    fun bitmapAllocationAndEraseHappenOutsideNativeLock() {
        val sessionRef = AtomicReference<PdfDocumentSession?>()
        val allocHeldNativeLock = AtomicBoolean(false)
        val renderHeldNativeLock = AtomicBoolean(true)
        val allocCount = AtomicInteger(0)

        val backend = FakePdfNativeBackend(
            openDocHandler = {
                FakePdfNativeDocument(
                    pages = listOf(PdfPageInfo(0, 612f, 792f)),
                    onRender = { _, _, _, _ ->
                        val s = sessionRef.get()
                        if (s != null && !Thread.holdsLock(s.nativeLock)) {
                            renderHeldNativeLock.set(false)
                        }
                    },
                )
            },
            openMemoryHandler = {
                FakePdfNativeDocument(
                    pages = listOf(PdfPageInfo(0, 612f, 792f)),
                    onRender = { _, _, _, _ ->
                        val s = sessionRef.get()
                        if (s != null && !Thread.holdsLock(s.nativeLock)) {
                            renderHeldNativeLock.set(false)
                        }
                    },
                )
            },
        )

        val session = PdfDocumentSession(
            file = tempPdfFile("alloc_outside_lock"),
            backend = backend,
            textBackend = null,
            bitmapFactory = { w, h, bg ->
                allocCount.incrementAndGet()
                val s = sessionRef.get()
                if (s != null && Thread.holdsLock(s.nativeLock)) {
                    allocHeldNativeLock.set(true)
                }
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
            },
        )
        sessionRef.set(session)

        try {
            val bmp1 = session.renderPage(0, 400, backgroundColor = Color.WHITE)
            assertNotNull(bmp1)
            val bmp2 = session.renderMemoryPdfPage(
                pdfBytes = "%PDF-1.4\n%%EOF\n".toByteArray(),
                pageIndex = 0,
                targetWidthPx = 400,
                backgroundColor = Color.WHITE,
            )
            assertNotNull(bmp2)

            assertEquals(2, allocCount.get())
            assertFalse("Bitmap allocation/erase must occur outside nativeLock", allocHeldNativeLock.get())
            assertTrue("Native PDFium render must hold nativeLock", renderHeldNativeLock.get())
        } finally {
            session.close()
        }
    }

    @Test
    fun reloadDocumentPreloadsOutsideLockSwapsAtomicallyAndClosesOldHandleOutsideLock() {
        val initialPages = listOf(
            PdfPageInfo(0, 500f, 700f),
            PdfPageInfo(1, 500f, 700f),
            PdfPageInfo(2, 500f, 700f),
        )
        val reloadedPages = listOf(
            PdfPageInfo(0, 500f, 700f),
            PdfPageInfo(1, 800f, 600f),
            PdfPageInfo(2, 500f, 700f),
        )

        val sessionRef = AtomicReference<PdfDocumentSession?>()
        val openCount = AtomicInteger(0)
        val openHeldNativeLock = AtomicBoolean(false)
        val preloadHeldNativeLock = AtomicBoolean(false)
        val oldCloseHeldNativeLock = AtomicBoolean(false)
        val oldDocClosed = AtomicBoolean(false)
        val reloadReadPageIndices = mutableListOf<Int>()

        val backend = FakePdfNativeBackend(
            openDocHandler = {
                val n = openCount.incrementAndGet()
                val s = sessionRef.get()
                if (n > 1 && s != null && Thread.holdsLock(s.nativeLock)) {
                    openHeldNativeLock.set(true)
                }
                val pages = if (n == 1) initialPages else reloadedPages
                FakePdfNativeDocument(
                    pages = pages,
                    onReadPageInfo = { pageIndex ->
                        val current = sessionRef.get()
                        if (n > 1) {
                            synchronized(reloadReadPageIndices) {
                                reloadReadPageIndices.add(pageIndex)
                            }
                            if (current != null && Thread.holdsLock(current.nativeLock)) {
                                preloadHeldNativeLock.set(true)
                            }
                        }
                    },
                    onClose = {
                        if (n == 1) {
                            oldDocClosed.set(true)
                            val current = sessionRef.get()
                            if (current != null && Thread.holdsLock(current.nativeLock)) {
                                oldCloseHeldNativeLock.set(true)
                            }
                        }
                    },
                )
            },
        )

        val file = tempPdfFile("reload_atomic")
        val session = PdfDocumentSession(
            file = file,
            backend = backend,
            textBackend = null,
        )
        sessionRef.set(session)

        val keepReading = AtomicBoolean(true)
        val sawUnexpectedFallback = AtomicBoolean(false)
        val readerExecutor = Executors.newSingleThreadExecutor()

        try {
            // Warm cache for pages 0, 1, 2
            val bmp0 = session.renderPage(0, 300)!!
            val bmp1 = session.renderPage(1, 300)!!
            val bmp2 = session.renderPage(2, 300)!!
            assertEquals(3, session.cachedEntriesCount)

            val readerTask = readerExecutor.submit {
                while (keepReading.get()) {
                    val info = session.pageInfo(1)
                    // Must always be either initial (500x700) or reloaded (800x600), never fallback 612x792
                    val isOld = info.widthPt == 500f && info.heightPt == 700f
                    val isNew = info.widthPt == 800f && info.heightPt == 600f
                    if (!isOld && !isNew) {
                        sawUnexpectedFallback.set(true)
                    }
                }
            }

            assertTrue(session.reloadDocument(file, invalidatedPages = setOf(1)))
            keepReading.set(false)
            readerTask.get(5, TimeUnit.SECONDS)

            assertFalse("reloadDocument must open new document outside nativeLock", openHeldNativeLock.get())
            assertFalse("reloadDocument must preload page dimensions outside nativeLock", preloadHeldNativeLock.get())
            assertTrue("reloadDocument must close old document handle", oldDocClosed.get())
            assertFalse("reloadDocument must close old handle outside nativeLock", oldCloseHeldNativeLock.get())
            assertFalse("Concurrent pageInfo readers must never observe an empty/fallback window", sawUnexpectedFallback.get())
            assertEquals(
                "Scoped reload must invoke readPageInfo only for invalidated page 1",
                listOf(1),
                reloadReadPageIndices,
            )

            // Updated dimensions are visible immediately
            assertEquals(800f, session.pageInfo(1).widthPt, 0.01f)
            assertEquals(600f, session.pageInfo(1).heightPt, 0.01f)

            // Untouched pages remain cached; page 1 was evicted without recycling its bitmap
            assertEquals(2, session.cachedEntriesCount)
            assertSame(bmp0, session.renderPage(0, 300))
            assertSame(bmp2, session.renderPage(2, 300))
            assertFalse("Evicted bitmap must never be recycled", bmp1.isRecycled)
        } finally {
            keepReading.set(false)
            readerExecutor.shutdownNow()
            session.close()
        }
    }

    @Test
    fun fallbackBoundsClosedBehaviorAndLruLimitsWithoutRecycle() {
        val pages = List(20) { idx -> PdfPageInfo(idx, 500f, 700f) }
        val backend = FakePdfNativeBackend(openDocHandler = { FakePdfNativeDocument(pages) })
        val session = PdfDocumentSession(
            file = tempPdfFile("lru_and_fallback"),
            backend = backend,
            maxCacheMemoryBytes = PdfDocumentSession.DEFAULT_MAX_CACHE_BYTES,
            maxCacheEntries = PdfDocumentSession.DEFAULT_MAX_CACHE_ENTRIES,
            textBackend = null,
        )

        val renderedBitmaps = mutableListOf<Bitmap>()
        try {
            // Out-of-bounds fallback
            val neg = session.pageInfo(-3)
            assertEquals(0, neg.index)
            assertEquals(612f, neg.widthPt, 0.01f)
            assertEquals(792f, neg.heightPt, 0.01f)

            val oob = session.pageInfo(99)
            assertEquals(99, oob.index)
            assertEquals(612f, oob.widthPt, 0.01f)
            assertEquals(792f, oob.heightPt, 0.01f)

            // Render 18 pages -> LRU cache stays capped at 16 entries and never calls Bitmap.recycle()
            for (i in 0 until 18) {
                val bmp = session.renderPage(i, 121)!!
                assertEquals("Stride width must be 4-px aligned", 0, bmp.width % 4)
                renderedBitmaps.add(bmp)
            }
            assertEquals(PdfDocumentSession.DEFAULT_MAX_CACHE_ENTRIES, session.cachedEntriesCount)
            assertTrue(session.currentCacheSizeBytes <= PdfDocumentSession.DEFAULT_MAX_CACHE_BYTES)
            assertTrue("Evicted bitmaps must never be recycled", renderedBitmaps.none { it.isRecycled })

            session.clearCache()
            assertEquals(0, session.cachedEntriesCount)
            assertEquals(0L, session.currentCacheSizeBytes)
            assertTrue("clearCache must never recycle bitmaps", renderedBitmaps.none { it.isRecycled })
        } finally {
            session.close()
        }

        // Closed session returns 612x792 fallback and null renders
        assertTrue(session.isSessionClosed)
        val closedInfo = session.pageInfo(0)
        assertEquals(612f, closedInfo.widthPt, 0.01f)
        assertEquals(792f, closedInfo.heightPt, 0.01f)
        assertNull(session.renderPage(0, 300))
        assertFalse(session.reloadDocument())
    }

    @Test
    fun renderPageRetriesWithNewSnapshotWhenReloadOccursBeforeNativeLock() {
        val initialPages = listOf(PdfPageInfo(0, 500f, 1000f))
        val reloadedPages = listOf(PdfPageInfo(0, 1000f, 500f))

        val recordedNewRenderSizes = mutableListOf<Pair<Int, Int>>()
        val oldDoc = FakePdfNativeDocument(pages = initialPages)
        val newDoc = FakePdfNativeDocument(
            pages = reloadedPages,
            onRender = { _, _, width, height ->
                synchronized(recordedNewRenderSizes) {
                    recordedNewRenderSizes.add(width to height)
                }
            },
        )
        val openCount = AtomicInteger(0)
        val backend = FakePdfNativeBackend(
            openDocHandler = {
                if (openCount.incrementAndGet() == 1) oldDoc else newDoc
            },
        )

        val allocCount = AtomicInteger(0)
        val firstAllocPaused = CountDownLatch(1)
        val allowFirstAllocProceed = CountDownLatch(1)
        val file = tempPdfFile("render_reload_geometry_race")
        val session = PdfDocumentSession(
            file = file,
            backend = backend,
            textBackend = null,
            bitmapFactory = { w, h, bg ->
                if (allocCount.incrementAndGet() == 1) {
                    firstAllocPaused.countDown()
                    assertTrue(
                        "First allocation should resume after reload",
                        allowFirstAllocProceed.await(5, TimeUnit.SECONDS),
                    )
                }
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
            },
        )

        val executor = Executors.newSingleThreadExecutor()
        try {
            val renderFuture = executor.submit<Bitmap?> {
                session.renderPage(index = 0, targetWidthPx = 400)
            }
            assertTrue("renderPage did not reach bitmapFactory", firstAllocPaused.await(2, TimeUnit.SECONDS))

            // Reload while renderPage holds the old snapshot's 400x800 geometry outside nativeLock.
            assertTrue(session.reloadDocument(file, invalidatedPages = setOf(0)))

            // Release renderPage; it must detect the document generation swap and retry with 400x200.
            allowFirstAllocProceed.countDown()
            val result = renderFuture.get(5, TimeUnit.SECONDS)

            assertNotNull(result)
            assertEquals(400, result!!.width)
            assertEquals(200, result.height)
            assertEquals("Old document must not be rendered after reload", 0, oldDoc.renderCalls.get())
            assertEquals("New document must be rendered exactly once", 1, newDoc.renderCalls.get())
            assertEquals(listOf(400 to 200), recordedNewRenderSizes)
            assertSame(result, session.renderPage(index = 0, targetWidthPx = 400))
        } finally {
            allowFirstAllocProceed.countDown()
            executor.shutdownNow()
            session.close()
        }
    }

    @Test
    fun reloadDocumentSwapAndCacheInvalidationNeverExposeStaleBitmapForNewSnapshot() {
        val totalGenerations = 40
        val openCount = AtomicInteger(0)
        val file = tempPdfFile("swap_invalidation_atomic")

        fun pageInfoForGen(gen: Int): PdfPageInfo =
            PdfPageInfo(index = 0, widthPt = 600f, heightPt = 300f + gen * 30f)

        val backend = FakePdfNativeBackend(
            openDocHandler = {
                val gen = openCount.getAndIncrement()
                FakePdfNativeDocument(
                    pages = listOf(
                        pageInfoForGen(gen),
                        PdfPageInfo(index = 1, widthPt = 600f, heightPt = 800f),
                    ),
                )
            },
        )

        val session = PdfDocumentSession(
            file = file,
            backend = backend,
            textBackend = null,
        )

        val keepRunning = AtomicBoolean(true)
        val readerFailure = AtomicReference<Throwable?>(null)
        val readerPool = Executors.newFixedThreadPool(2)

        try {
            // Warm cache for generation 0 (page 0 and untouched page 1)
            val initialPage0 = session.renderPage(0, 400)!!
            val untouchedPage1 = session.renderPage(1, 400)!!
            assertEquals(200, initialPage0.height)

            val readerFutures = List(2) {
                readerPool.submit {
                    try {
                        while (keepRunning.get()) {
                            val info = session.pageInfo(0)
                            val observedGen = kotlin.math.round((info.heightPt - 300f) / 30f).toInt()
                            val minExpectedHeight = PdfDocumentSession.computeSafeRenderDimensions(
                                pageInfoForGen(observedGen),
                                400,
                            ).second
                            val bmp = session.renderPage(0, 400)
                            if (bmp == null) {
                                error("renderPage returned null while session open (gen=$observedGen)")
                            }
                            if (bmp.height < minExpectedHeight) {
                                error(
                                    "Observed stale cached bitmap height=${bmp.height} after pageInfo " +
                                        "already advanced to gen=$observedGen (expected >= $minExpectedHeight)",
                                )
                            }
                        }
                    } catch (t: Throwable) {
                        readerFailure.compareAndSet(null, t)
                        keepRunning.set(false)
                    }
                }
            }

            for (gen in 1 until totalGenerations) {
                if (readerFailure.get() != null) break
                assertTrue(session.reloadDocument(file, invalidatedPages = setOf(0)))
            }
            keepRunning.set(false)
            readerFutures.forEach { it.get(10, TimeUnit.SECONDS) }

            readerFailure.get()?.let { throw AssertionError("Concurrent reader saw inconsistent cache/snapshot", it) }
            assertSame("Untouched page 1 must remain warm across single-page invalidations", untouchedPage1, session.renderPage(1, 400))

            val finalExpectedHeight = PdfDocumentSession.computeSafeRenderDimensions(
                pageInfoForGen(totalGenerations - 1),
                400,
            ).second
            assertEquals(finalExpectedHeight, session.renderPage(0, 400)!!.height)
        } finally {
            keepRunning.set(false)
            readerPool.shutdownNow()
            session.close()
        }
    }

    @Test
    fun scopedReloadReadsOnlyValidInvalidatedPagesAndPreservesUntouchedDimensions() {
        val pageCount = 12
        val initialPages = List(pageCount) { idx -> PdfPageInfo(idx, 500f + idx * 10f, 700f + idx * 5f) }
        val updatedPages = initialPages.map { info ->
            if (info.index == 4) PdfPageInfo(4, 900f, 450f) else info
        }
        val readCallsByGeneration = mutableListOf<MutableList<Int>>()
        val openCount = AtomicInteger(0)

        val backend = FakePdfNativeBackend(
            openDocHandler = {
                val gen = openCount.getAndIncrement()
                val calls = mutableListOf<Int>()
                synchronized(readCallsByGeneration) {
                    readCallsByGeneration.add(calls)
                }
                FakePdfNativeDocument(
                    pages = if (gen == 0) initialPages else updatedPages,
                    onReadPageInfo = { idx ->
                        synchronized(calls) { calls.add(idx) }
                    },
                )
            },
        )

        val file = tempPdfFile("scoped_reload_counts")
        val session = PdfDocumentSession(file = file, backend = backend, textBackend = null)
        try {
            // Lazy window preloads only the initial 3 pages during construction.
            assertEquals(listOf(0, 1, 2), readCallsByGeneration[0])
            session.hydratePageDimensions()
            assertEquals((0 until pageCount).toList(), readCallsByGeneration[0])
            val bmp0 = session.renderPage(0, 300)!!
            val bmp4 = session.renderPage(4, 300)!!

            // Include out-of-bounds indices (-1, 99) to verify only valid invalidated page 4 is read.
            assertTrue(session.reloadDocument(file, invalidatedPages = setOf(-1, 4, 99)))

            assertEquals(listOf(4), readCallsByGeneration[1])
            assertEquals(900f, session.pageInfo(4).widthPt, 0.01f)
            assertEquals(450f, session.pageInfo(4).heightPt, 0.01f)
            for (idx in 0 until pageCount) {
                if (idx != 4) {
                    assertEquals(initialPages[idx].widthPt, session.pageInfo(idx).widthPt, 0.01f)
                    assertEquals(initialPages[idx].heightPt, session.pageInfo(idx).heightPt, 0.01f)
                }
            }
            assertSame("Untouched page 0 must stay cached", bmp0, session.renderPage(0, 300))
            assertFalse("Evicted bitmap must not be recycled", bmp4.isRecycled)
            assertEquals(1, session.cachedEntriesCount)
        } finally {
            session.close()
        }
    }

    @Test
    fun fullReloadAndPageCountChangePreloadAllPagesAndClearCache() {
        val gen0Pages = List(4) { idx -> PdfPageInfo(idx, 500f, 700f) }
        val gen1Pages = List(4) { idx -> PdfPageInfo(idx, 600f + idx, 800f) }
        val gen2Pages = List(6) { idx -> PdfPageInfo(idx, 700f + idx, 900f) }
        val pagesByGen = listOf(gen0Pages, gen1Pages, gen2Pages)
        val readCallsByGeneration = mutableListOf<MutableList<Int>>()
        val openCount = AtomicInteger(0)

        val backend = FakePdfNativeBackend(
            openDocHandler = {
                val gen = openCount.getAndIncrement()
                val calls = mutableListOf<Int>()
                synchronized(readCallsByGeneration) {
                    readCallsByGeneration.add(calls)
                }
                FakePdfNativeDocument(
                    pages = pagesByGen[gen],
                    onReadPageInfo = { idx ->
                        synchronized(calls) { calls.add(idx) }
                    },
                )
            },
        )

        val file = tempPdfFile("full_reload_and_page_count_change")
        val session = PdfDocumentSession(file = file, backend = backend, textBackend = null)
        try {
            assertNotNull(session.renderPage(0, 300))
            assertNotNull(session.renderPage(1, 300))
            assertEquals(2, session.cachedEntriesCount)

            // 1. invalidatedPages = null must preload only the bounded initial window and clear cache
            assertTrue(session.reloadDocument(file, invalidatedPages = null))
            assertEquals(listOf(0, 1, 2), readCallsByGeneration[1])
            assertEquals(0, session.cachedEntriesCount)
            assertEquals(602f, session.pageInfo(2).widthPt, 0.01f)
            session.hydratePageDimensions()
            assertEquals(listOf(0, 1, 2, 3), readCallsByGeneration[1])
            assertEquals(603f, session.pageInfo(3).widthPt, 0.01f)

            // Re-warm cache before structural page-count change
            assertNotNull(session.renderPage(0, 300))
            assertEquals(1, session.cachedEntriesCount)

            // 2. Changed page count must clear cache and preload only the bounded window lazily
            assertTrue(session.reloadDocument(file, invalidatedPages = setOf(1)))
            assertEquals(6, session.pageCount)
            assertEquals(listOf(0, 1, 2), readCallsByGeneration[2])
            assertEquals(0, session.cachedEntriesCount)
            session.hydratePageDimensions()
            assertEquals(listOf(0, 1, 2, 3, 4, 5), readCallsByGeneration[2])
            assertEquals(705f, session.pageInfo(5).widthPt, 0.01f)
        } finally {
            session.close()
        }
    }

    @Test
    fun concurrentReloadRaceFallsBackToFullPreloadOutsideLockWithoutCommittingStaleDimensions() {
        val gen0Pages = listOf(
            PdfPageInfo(0, 500f, 700f),
            PdfPageInfo(1, 500f, 700f),
            PdfPageInfo(2, 500f, 700f),
        )
        // Reload A (started first, pauses after reading page 1) opens a doc where page 1 and page 2 both changed.
        val reloadAPages = listOf(
            PdfPageInfo(0, 500f, 700f),
            PdfPageInfo(1, 820f, 620f),
            PdfPageInfo(2, 910f, 640f),
        )
        // Reload B (races and commits while Reload A is paused) updates page 2.
        val reloadBPages = listOf(
            PdfPageInfo(0, 500f, 700f),
            PdfPageInfo(1, 500f, 700f),
            PdfPageInfo(2, 777f, 666f),
        )

        val sessionRef = AtomicReference<PdfDocumentSession?>()
        val openCount = AtomicInteger(0)
        val reloadAPaused = CountDownLatch(1)
        val allowReloadAProceed = CountDownLatch(1)
        val reloadAReadPages = mutableListOf<Int>()
        val reloadAReadHeldNativeLock = AtomicBoolean(false)
        val reloadBDocClosed = AtomicBoolean(false)

        val backend = FakePdfNativeBackend(
            openDocHandler = {
                when (openCount.getAndIncrement()) {
                    0 -> FakePdfNativeDocument(pages = gen0Pages)
                    1 -> FakePdfNativeDocument(
                        pages = reloadAPages,
                        onReadPageInfo = { idx ->
                            val s = sessionRef.get()
                            if (s != null && Thread.holdsLock(s.nativeLock)) {
                                reloadAReadHeldNativeLock.set(true)
                            }
                            synchronized(reloadAReadPages) { reloadAReadPages.add(idx) }
                            if (idx == 1) {
                                reloadAPaused.countDown()
                                assertTrue(
                                    "Reload A should resume after Reload B commits",
                                    allowReloadAProceed.await(5, TimeUnit.SECONDS),
                                )
                            }
                        },
                    )
                    else -> FakePdfNativeDocument(
                        pages = reloadBPages,
                        onClose = { reloadBDocClosed.set(true) },
                    )
                }
            },
        )

        val file = tempPdfFile("concurrent_reload_race")
        val session = PdfDocumentSession(file = file, backend = backend, textBackend = null)
        sessionRef.set(session)

        val executor = Executors.newSingleThreadExecutor()
        try {
            assertNotNull(session.renderPage(0, 300))
            assertEquals(1, session.cachedEntriesCount)

            val reloadAFuture = executor.submit<Boolean> {
                session.reloadDocument(file, invalidatedPages = setOf(1))
            }
            assertTrue("Reload A did not reach readPageInfo(1)", reloadAPaused.await(2, TimeUnit.SECONDS))

            // Reload B commits while Reload A still holds the stale gen0 snapshot.
            assertTrue(session.reloadDocument(file, invalidatedPages = setOf(2)))
            assertEquals(777f, session.pageInfo(2).widthPt, 0.01f)

            // Resume Reload A: it must detect the snapshot change, read pages 0 and 2 outside
            // nativeLock, commit its own fresh page 2 dimensions (910x640, never stale gen0 500x700),
            // clear the bitmap cache, and close Reload B's replaced handle.
            allowReloadAProceed.countDown()
            assertTrue(reloadAFuture.get(5, TimeUnit.SECONDS))

            assertFalse("Fallback full preload must execute outside nativeLock", reloadAReadHeldNativeLock.get())
            assertEquals(
                "Reload A should read invalidated page 1 first, then remaining pages 0 and 2 on race fallback",
                listOf(1, 0, 2),
                reloadAReadPages,
            )
            assertEquals(820f, session.pageInfo(1).widthPt, 0.01f)
            assertEquals(620f, session.pageInfo(1).heightPt, 0.01f)
            assertEquals(910f, session.pageInfo(2).widthPt, 0.01f)
            assertEquals(640f, session.pageInfo(2).heightPt, 0.01f)
            assertTrue("Replaced Reload B handle must be closed", reloadBDocClosed.get())
            assertEquals("Bitmap cache must be cleared after concurrent reload race", 0, session.cachedEntriesCount)
        } finally {
            allowReloadAProceed.countDown()
            executor.shutdownNow()
            session.close()
        }
    }

    @Test
    fun scopedReloadReadsOnlyRequestedDimensionsOnLargeDocuments() {
        val pages = List(50) { idx -> PdfPageInfo(idx, 612f, 792f) }
        val reads = mutableListOf<Int>()
        val backend = FakePdfNativeBackend(
            openDocHandler = {
                FakePdfNativeDocument(pages = pages, onReadPageInfo = { reads.add(it) })
            },
        )
        val file = tempPdfFile("scoped_reload")
        val session = PdfDocumentSession(file = file, backend = backend, textBackend = null)
        try {
            assertEquals(listOf(0, 1, 2), reads)
            reads.clear()
            assertTrue(session.reloadDocument(file, invalidatedPages = null))
            assertEquals(listOf(0, 1, 2), reads)
            reads.clear()
            assertTrue(session.reloadDocument(file, invalidatedPages = setOf(25)))
            assertEquals(listOf(25), reads)
        } finally {
            session.close()
        }
    }

    @Test
    fun singlePagePreloadReadsExactlyOnePageRegardlessOfDocumentSize() {
        val pages = List(120) { idx -> PdfPageInfo(idx, 612f, 792f) }
        val reads = mutableListOf<Int>()
        val backend = FakePdfNativeBackend(
            openDocHandler = {
                FakePdfNativeDocument(pages = pages, onReadPageInfo = { reads.add(it) })
            },
        )
        val file = tempPdfFile("single_page_preload")
        val session = PdfDocumentSession(
            file = file,
            backend = backend,
            textBackend = null,
            preloadPages = setOf(42),
        )
        try {
            assertEquals(listOf(42), reads)
            assertEquals(120, session.pageCount)
            assertNotNull(session.renderPage(42, 300))
            // Rendering an already-preloaded page must not re-read page info.
            assertEquals(listOf(42), reads)
        } finally {
            session.close()
        }
    }

    @Test
    fun renderPageHydratesMixedOrientationPageAndBumpsPageInfoVersion() {
        val pages = List(20) { idx ->
            if (idx == 14) PdfPageInfo(idx, 842f, 595f) else PdfPageInfo(idx, 595f, 842f)
        }
        val reads = mutableListOf<Int>()
        val backend = FakePdfNativeBackend(
            openDocHandler = {
                FakePdfNativeDocument(pages = pages, onReadPageInfo = { reads.add(it) })
            },
        )
        val file = tempPdfFile("mixed_orientation")
        val session = PdfDocumentSession(file = file, backend = backend, textBackend = null)
        try {
            assertEquals(listOf(0, 1, 2), reads)
            // Before hydration, unhydrated page 14 uses seeded default from page 0.
            assertEquals(595f, session.pageInfo(14).widthPt, 0.01f)
            assertEquals(842f, session.pageInfo(14).heightPt, 0.01f)
            val versionBefore = session.pageInfoVersion.value

            val rendered = session.renderPage(14, 400)
            assertNotNull(rendered)
            assertTrue("Landscape page 14 must hydrate exact width", session.pageInfo(14).widthPt == 842f)
            assertTrue("Landscape page 14 must hydrate exact height", session.pageInfo(14).heightPt == 595f)
            assertTrue(
                "pageInfoVersion must increment when hydrated dimensions differ from estimate",
                session.pageInfoVersion.value > versionBefore,
            )
            // Rendered bitmap must reflect landscape aspect ratio (width > height).
            assertTrue(rendered!!.width > rendered.height)
        } finally {
            session.close()
        }
    }

    @Test
    fun benchmarkLazyWindowOpenVsEagerAllPageOpenOn200PageDocument() {
        val pageCount = 200
        val pages = List(pageCount) { idx ->
            if (idx % 10 == 0) PdfPageInfo(idx, 792f, 612f) else PdfPageInfo(idx, 612f, 792f)
        }
        val simulatedPageOpenMs = 1L

        val eagerReads = AtomicInteger(0)
        val eagerBackend = FakePdfNativeBackend(
            openDocHandler = {
                FakePdfNativeDocument(
                    pages = pages,
                    onReadPageInfo = {
                        eagerReads.incrementAndGet()
                        java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(simulatedPageOpenMs))
                    },
                )
            },
        )
        val eagerFile = tempPdfFile("bench_eager_200p")
        val eagerStartNs = System.nanoTime()
        val eagerSession = PdfDocumentSession(
            file = eagerFile,
            backend = eagerBackend,
            textBackend = null,
            preloadPages = (0 until pageCount).toSet(),
        )
        val eagerElapsedMs = (System.nanoTime() - eagerStartNs) / 1_000_000.0
        eagerSession.close()

        val lazyReads = AtomicInteger(0)
        val lazyBackend = FakePdfNativeBackend(
            openDocHandler = {
                FakePdfNativeDocument(
                    pages = pages,
                    onReadPageInfo = {
                        lazyReads.incrementAndGet()
                        java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(simulatedPageOpenMs))
                    },
                )
            },
        )
        val lazyFile = tempPdfFile("bench_lazy_200p")
        val lazyStartNs = System.nanoTime()
        val lazySession = PdfDocumentSession(
            file = lazyFile,
            backend = lazyBackend,
            textBackend = null,
        )
        val lazyElapsedMs = (System.nanoTime() - lazyStartNs) / 1_000_000.0

        try {
            println(
                "PdfDocumentSession 200-page open benchmark: eager=%.2fms (%d reads) vs lazy=%.2fms (%d reads)"
                    .format(eagerElapsedMs, eagerReads.get(), lazyElapsedMs, lazyReads.get()),
            )
            assertEquals(pageCount, eagerReads.get())
            assertTrue(
                "Lazy open must read at most 3 pages during construction, got ${lazyReads.get()}",
                lazyReads.get() <= PdfDocumentSession.EAGER_PRELOAD_THRESHOLD,
            )
            assertTrue(
                "Lazy open (${lazyElapsedMs}ms) must be substantially faster than eager open (${eagerElapsedMs}ms)",
                lazyElapsedMs < eagerElapsedMs / 5.0,
            )

            // Cooperative background hydration fills exact dimensions for all 200 pages.
            lazySession.hydratePageDimensions(batchSize = 16)
            assertEquals(pageCount, lazyReads.get())
            for (idx in pages.indices) {
                assertEquals(pages[idx].widthPt, lazySession.pageInfo(idx).widthPt, 0.01f)
                assertEquals(pages[idx].heightPt, lazySession.pageInfo(idx).heightPt, 0.01f)
            }
        } finally {
            lazySession.close()
        }
    }

    @Test
    fun renderPageSuspend_cancellingQueuedOffScreenRequestsAllocatesZeroBitmapsAndSkipsNativeRender() = runBlocking {
        val pageCount = 15
        val pages = List(pageCount) { idx -> PdfPageInfo(idx, 612f, 792f) }
        val firstRenderStarted = CountDownLatch(1)
        val allowFirstRenderFinish = CountDownLatch(1)
        val renderedPages = mutableListOf<Int>()
        val allocCount = AtomicInteger(0)

        val backend = FakePdfNativeBackend(
            openDocHandler = {
                FakePdfNativeDocument(
                    pages = pages,
                    onRender = { idx, _, _, _ ->
                        synchronized(renderedPages) { renderedPages.add(idx) }
                        if (idx == 0) {
                            firstRenderStarted.countDown()
                            assertTrue(
                                "First render should be released before timeout",
                                allowFirstRenderFinish.await(5, TimeUnit.SECONDS),
                            )
                        }
                    },
                )
            },
        )

        val session = PdfDocumentSession(
            file = tempPdfFile("suspend_cancel_queue"),
            backend = backend,
            textBackend = null,
            bitmapFactory = { w, h, bg ->
                allocCount.incrementAndGet()
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
            },
            preloadPages = pages.indices.toSet(),
        )

        try {
            // Start slow render for page 0.
            val slowJob = async(Dispatchers.IO) {
                session.renderPageSuspend(index = 0, targetWidthPx = 600)
            }
            assertTrue("Page 0 did not enter native render", firstRenderStarted.await(2, TimeUnit.SECONDS))

            // Queue 10 intermediate off-screen pages behind page 0.
            val queuedStarted = CountDownLatch(10)
            val queuedJobs = (1..10).map { pageIdx ->
                async(Dispatchers.IO) {
                    queuedStarted.countDown()
                    session.renderPageSuspend(index = pageIdx, targetWidthPx = 600)
                }
            }
            assertTrue("Queued render coroutines did not start", queuedStarted.await(2, TimeUnit.SECONDS))
            kotlinx.coroutines.yield()

            // Cancel all 10 intermediate requests while page 0 is still rendering.
            queuedJobs.forEach { it.cancelAndJoin() }

            // Queue the final visible destination page (page 14) and release page 0.
            val visibleJob = async(Dispatchers.IO) {
                session.renderPageSuspend(index = 14, targetWidthPx = 600)
            }
            allowFirstRenderFinish.countDown()

            val bmp0 = slowJob.await()
            val bmp14 = visibleJob.await()

            assertNotNull(bmp0)
            assertNotNull(bmp14)
            assertEquals(
                "Cancelled off-screen requests must allocate zero bitmaps",
                2,
                allocCount.get(),
            )
            assertEquals(
                "Only page 0 and final visible page 14 should invoke native render",
                listOf(0, 14),
                synchronized(renderedPages) { renderedPages.toList() },
            )
        } finally {
            allowFirstRenderFinish.countDown()
            session.close()
        }
    }

    @Test
    fun renderPage_recyclesAbandonedScratchBitmapOnGenerationMismatchRetry() {
        val initialPages = listOf(PdfPageInfo(0, 400f, 800f))
        val reloadedPages = listOf(PdfPageInfo(0, 400f, 200f))
        val oldDoc = FakePdfNativeDocument(pages = initialPages)
        val newDoc = FakePdfNativeDocument(pages = reloadedPages)
        val openCount = AtomicInteger(0)
        val backend = FakePdfNativeBackend(
            openDocHandler = { if (openCount.incrementAndGet() == 1) oldDoc else newDoc },
        )

        val allocCount = AtomicInteger(0)
        val firstAllocPaused = CountDownLatch(1)
        val allowFirstAllocProceed = CountDownLatch(1)
        val firstAllocatedBitmap = AtomicReference<Bitmap?>()
        val file = tempPdfFile("recycle_abandoned_scratch")

        val session = PdfDocumentSession(
            file = file,
            backend = backend,
            textBackend = null,
            bitmapFactory = { w, h, bg ->
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
                if (allocCount.incrementAndGet() == 1) {
                    firstAllocatedBitmap.set(bmp)
                    firstAllocPaused.countDown()
                    assertTrue(allowFirstAllocProceed.await(5, TimeUnit.SECONDS))
                }
                bmp
            },
        )

        val executor = Executors.newSingleThreadExecutor()
        try {
            val future = executor.submit<Bitmap?> {
                session.renderPage(index = 0, targetWidthPx = 400)
            }
            assertTrue(firstAllocPaused.await(2, TimeUnit.SECONDS))
            assertTrue(session.reloadDocument(file, invalidatedPages = setOf(0)))
            allowFirstAllocProceed.countDown()

            val result = future.get(5, TimeUnit.SECONDS)
            assertNotNull(result)
            assertFalse("Returned bitmap must not be recycled", result!!.isRecycled)
            assertEquals(400, result.width)
            assertEquals(200, result.height)
            assertTrue(
                "Abandoned scratch bitmap from generationMismatch must be recycled immediately",
                firstAllocatedBitmap.get()?.isRecycled == true,
            )
        } finally {
            allowFirstAllocProceed.countDown()
            executor.shutdownNow()
            session.close()
        }
    }

    @Test
    fun renderPageSuspend_deduplicatesConcurrentRequestsForSameCacheKey() = runBlocking {
        val pages = listOf(PdfPageInfo(0, 612f, 792f))
        val renderStarted = CountDownLatch(1)
        val allowRenderFinish = CountDownLatch(1)
        val allocCount = AtomicInteger(0)
        val doc = FakePdfNativeDocument(
            pages = pages,
            onRender = { _, _, _, _ ->
                renderStarted.countDown()
                assertTrue(allowRenderFinish.await(5, TimeUnit.SECONDS))
            },
        )
        val session = PdfDocumentSession(
            file = tempPdfFile("dedup_suspend_render"),
            backend = FakePdfNativeBackend(openDocHandler = { doc }),
            textBackend = null,
            bitmapFactory = { w, h, bg ->
                allocCount.incrementAndGet()
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
            },
        )

        try {
            val first = async(Dispatchers.IO) {
                session.renderPageSuspend(index = 0, targetWidthPx = 600)
            }
            assertTrue("First render did not start", renderStarted.await(2, TimeUnit.SECONDS))

            val waitersStarted = CountDownLatch(2)
            val second = async(Dispatchers.IO) {
                waitersStarted.countDown()
                session.renderPageSuspend(index = 0, targetWidthPx = 600)
            }
            val third = async(Dispatchers.IO) {
                waitersStarted.countDown()
                session.renderPageSuspend(index = 0, targetWidthPx = 600)
            }
            assertTrue("Concurrent waiter coroutines did not start", waitersStarted.await(2, TimeUnit.SECONDS))
            kotlinx.coroutines.yield()
            allowRenderFinish.countDown()

            val results = awaitAll(first, second, third)
            assertNotNull(results[0])
            assertSame(results[0], results[1])
            assertSame(results[0], results[2])
            assertEquals("Concurrent identical requests must allocate once", 1, allocCount.get())
            assertEquals("Concurrent identical requests must render once", 1, doc.renderCalls.get())
        } finally {
            allowRenderFinish.countDown()
            session.close()
        }
    }
}
