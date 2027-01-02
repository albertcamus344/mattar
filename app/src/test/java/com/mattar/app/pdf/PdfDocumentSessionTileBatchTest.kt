package com.mattar.app.pdf

import android.graphics.Bitmap
import android.graphics.Color
import com.mattar.app.model.PdfPageInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class PdfDocumentSessionTileBatchTest {
    private class TrackingTileNativeDocument(
        private val pages: List<PdfPageInfo>,
        private val onRenderRegion: ((pageIndex: Int, bitmap: Bitmap, startX: Int, startY: Int) -> Unit)? = null,
    ) : PdfNativeDocument {
        val openPageCalls = AtomicInteger(0)
        val closePageCalls = AtomicInteger(0)
        val renderRegionCalls = AtomicInteger(0)

        override fun getPageCount(): Int = pages.size

        override fun readPageInfo(index: Int): PdfPageInfo = pages[index]

        override fun renderPageBitmap(
            index: Int,
            bitmap: Bitmap,
            renderWidth: Int,
            renderHeight: Int,
            renderAnnot: Boolean,
            backgroundColor: Int,
        ) {
            bitmap.eraseColor(backgroundColor)
        }

        override fun openPageForRegionRendering(index: Int): PdfNativePage {
            openPageCalls.incrementAndGet()
            val closed = AtomicBoolean(false)
            return object : PdfNativePage {
                override fun renderRegion(
                    bitmap: Bitmap,
                    startX: Int,
                    startY: Int,
                    fullPageWidth: Int,
                    fullPageHeight: Int,
                    renderAnnot: Boolean,
                    backgroundColor: Int,
                ) {
                    check(!closed.get()) { "Rendered on a closed native page handle" }
                    renderRegionCalls.incrementAndGet()
                    // Deterministic color derived from page & tile origin for pixel-level parity checks.
                    val color = Color.argb(
                        255,
                        ((index * 41 + (-startX)) and 0xFF),
                        (((-startY) * 3 + 17) and 0xFF),
                        (((fullPageWidth + fullPageHeight) / 16) and 0xFF),
                    )
                    bitmap.eraseColor(color)
                    onRenderRegion?.invoke(index, bitmap, startX, startY)
                }

                override fun close() {
                    if (closed.compareAndSet(false, true)) {
                        closePageCalls.incrementAndGet()
                    }
                }
            }
        }

        override fun close() = Unit
    }

    private fun createSession(doc: PdfNativeDocument): PdfDocumentSession {
        val file = File.createTempFile("tile_batch_test", ".pdf").apply {
            deleteOnExit()
            writeBytes("%PDF-1.4\n%%EOF\n".toByteArray())
        }
        val backend = object : PdfNativeBackend {
            override fun openDocument(file: File): PdfNativeDocument = doc

            override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument = doc
        }
        return PdfDocumentSession(
            file = file,
            backend = backend,
            textBackend = null,
        )
    }

    private fun makeTileSpecs(pageIndex: Int, count: Int): List<TileSpec> {
        return List(count) { i ->
            val col = i % 3
            val row = i / 3
            TileSpec(
                key = TileKey(
                    pageIndex = pageIndex,
                    docVersion = 1,
                    zoomBucket = 4,
                    col = col,
                    row = row,
                    fullPageWidthPx = 2048,
                    fullPageHeightPx = 2560,
                ),
                srcX = col * 64,
                srcY = row * 64,
                widthPx = 64,
                heightPx = 64,
                fullPageWidthPx = 2048,
                fullPageHeightPx = 2560,
            )
        }
    }

    @Test
    fun renderTilesSuspendOpensNativePageOncePerBatchAndClosesCleanly() = runBlocking {
        val doc = TrackingTileNativeDocument(listOf(PdfPageInfo(0, 612f, 792f)))
        val session = createSession(doc)
        val tileCache = TiledPageBitmapCache()
        val specs = makeTileSpecs(pageIndex = 0, count = 6)

        try {
            val rendered = session.renderTilesSuspend(specs, tileCache)
            assertEquals(6, rendered.size)
            assertEquals(1, doc.openPageCalls.get())
            assertEquals(1, doc.closePageCalls.get())
            assertEquals(6, doc.renderRegionCalls.get())
            for (spec in specs) {
                val bmp = rendered[spec.key]
                assertNotNull(bmp)
                assertFalse(bmp!!.isRecycled)
                assertEquals(bmp, tileCache.get(spec.key))
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun renderTilesSuspendMatchesIndividualRenderTileSuspendBitmaps() = runBlocking {
        val singleDoc = TrackingTileNativeDocument(listOf(PdfPageInfo(0, 612f, 792f)))
        val batchDoc = TrackingTileNativeDocument(listOf(PdfPageInfo(0, 612f, 792f)))
        val singleSession = createSession(singleDoc)
        val batchSession = createSession(batchDoc)
        val singleCache = TiledPageBitmapCache()
        val batchCache = TiledPageBitmapCache()
        val specs = makeTileSpecs(pageIndex = 0, count = 4)

        try {
            val individualResults = LinkedHashMap<TileKey, Bitmap>()
            for (spec in specs) {
                val bmp = singleSession.renderTilesSuspend(listOf(spec), singleCache)[spec.key]
                assertNotNull(bmp)
                individualResults[spec.key] = bmp!!
            }

            val batchResults = batchSession.renderTilesSuspend(specs, batchCache)

            assertEquals(specs.size, singleDoc.openPageCalls.get())
            assertEquals(specs.size, singleDoc.closePageCalls.get())
            assertEquals(1, batchDoc.openPageCalls.get())
            assertEquals(1, batchDoc.closePageCalls.get())

            assertEquals(individualResults.keys, batchResults.keys)
            for (spec in specs) {
                val singleBmp = individualResults.getValue(spec.key)
                val batchBmp = batchResults.getValue(spec.key)
                assertEquals(singleBmp.width, batchBmp.width)
                assertEquals(singleBmp.height, batchBmp.height)
                assertEquals(singleBmp.getPixel(0, 0), batchBmp.getPixel(0, 0))
                assertEquals(singleBmp.getPixel(31, 31), batchBmp.getPixel(31, 31))
            }
        } finally {
            singleSession.close()
            batchSession.close()
        }
    }

    @Test
    fun renderTilesSuspendClosesNativePageOnMidBatchRenderError() = runBlocking {
        val specs = makeTileSpecs(pageIndex = 0, count = 4)
        val failingOriginX = -specs[1].srcX
        val failingOriginY = -specs[1].srcY
        val doc = TrackingTileNativeDocument(
            pages = listOf(PdfPageInfo(0, 612f, 792f)),
            onRenderRegion = { _, _, startX, startY ->
                if (startX == failingOriginX && startY == failingOriginY) {
                    throw IllegalStateException("Simulated native PDFium render error")
                }
            },
        )
        val session = createSession(doc)
        val tileCache = TiledPageBitmapCache()

        try {
            val rendered = session.renderTilesSuspend(specs, tileCache)
            assertEquals(1, doc.openPageCalls.get())
            assertEquals(1, doc.closePageCalls.get())
            assertEquals(3, rendered.size)
            assertNull(rendered[specs[1].key])
            assertNull(tileCache.get(specs[1].key))
            assertNotNull(rendered[specs[0].key])
            assertNotNull(rendered[specs[2].key])
            assertNotNull(rendered[specs[3].key])
        } finally {
            session.close()
        }
    }

    @Test
    fun renderTilesSuspendClosesNativePageAndBailsOutOnCancellation() = runBlocking {
        val tileTwoStarted = CountDownLatch(1)
        val releaseTileTwo = CountDownLatch(1)
        val renderedCount = AtomicInteger(0)
        val doc = TrackingTileNativeDocument(
            pages = listOf(PdfPageInfo(0, 612f, 792f)),
            onRenderRegion = { _, _, _, _ ->
                if (renderedCount.incrementAndGet() == 2) {
                    tileTwoStarted.countDown()
                    assertTrue(releaseTileTwo.await(5, TimeUnit.SECONDS))
                }
            },
        )
        val session = createSession(doc)
        val tileCache = TiledPageBitmapCache()
        val specs = makeTileSpecs(pageIndex = 0, count = 6)

        try {
            var caughtCancellation = false
            val job = launch(Dispatchers.Default) {
                try {
                    session.renderTilesSuspend(specs, tileCache)
                } catch (ce: CancellationException) {
                    caughtCancellation = true
                    throw ce
                }
            }
            assertTrue("Tile #2 did not start rendering", tileTwoStarted.await(5, TimeUnit.SECONDS))
            job.cancel()
            releaseTileTwo.countDown()
            job.join()

            assertTrue("Expected CancellationException to propagate", caughtCancellation)
            assertEquals(1, doc.openPageCalls.get())
            assertEquals(1, doc.closePageCalls.get())
            assertEquals(2, doc.renderRegionCalls.get())
        } finally {
            releaseTileTwo.countDown()
            session.close()
        }
    }

    @Test
    fun renderTilesSuspendPropagatesCancellationFromOpenPageForRegionRendering() = runBlocking {
        val doc = object : PdfNativeDocument {
            override fun getPageCount(): Int = 1

            override fun readPageInfo(index: Int): PdfPageInfo = PdfPageInfo(index, 612f, 792f)

            override fun renderPageBitmap(
                index: Int,
                bitmap: Bitmap,
                renderWidth: Int,
                renderHeight: Int,
                renderAnnot: Boolean,
                backgroundColor: Int,
            ) = Unit

            override fun openPageForRegionRendering(index: Int): PdfNativePage {
                throw CancellationException("Simulated cancellation during tile page open")
            }

            override fun close() = Unit
        }
        val session = createSession(doc)
        val tileCache = TiledPageBitmapCache()
        val specs = makeTileSpecs(pageIndex = 0, count = 2)

        try {
            var caughtCancellation = false
            try {
                session.renderTilesSuspend(specs, tileCache)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
            assertTrue("Expected CancellationException from openPageForRegionRendering to propagate", caughtCancellation)
        } finally {
            session.close()
        }
    }
}
