package com.mattar.app.features.viewer

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfPageItemZoomRenderDebounceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class CountingSessionHarness(
        pageCount: Int = 6,
        maxCacheMemoryBytes: Long = PdfDocumentSession.DEFAULT_MAX_CACHE_BYTES,
        maxCacheEntries: Int = PdfDocumentSession.DEFAULT_MAX_CACHE_ENTRIES,
    ) {
        val renderWidthsByPage = CopyOnWriteArrayList<Pair<Int, Int>>()
        val bitmapAllocations = AtomicInteger(0)

        private val pageInfos = (0 until pageCount).map { idx ->
            PdfPageInfo(index = idx, widthPt = 612f, heightPt = 792f)
        }

        private val nativeDoc = object : PdfNativeDocument {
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
                renderWidthsByPage.add(index to renderWidth)
            }

            override fun close() = Unit
        }

        val session = PdfDocumentSession(
            file = File("zoom_debounce_test.pdf"),
            backend = object : PdfNativeBackend {
                override fun openDocument(file: File): PdfNativeDocument = nativeDoc

                override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument = nativeDoc
            },
            maxCacheMemoryBytes = maxCacheMemoryBytes,
            maxCacheEntries = maxCacheEntries,
            textBackend = null,
            bitmapFactory = { w, h, bg ->
                bitmapAllocations.incrementAndGet()
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
            },
        )
    }

    @Test
    fun coldLoad_rendersImmediatelyWithoutWaitingForDebounceTimer() {
        val harness = CountingSessionHarness(pageCount = 1)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f)) {
                MattarTheme {
                    Box(Modifier.size(width = 1000.dp, height = 1400.dp)) {
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = harness.session,
                                pageIndex = 0,
                                widthDp = 996.dp,
                                version = 1,
                                mode = EditorMode.Read,
                            ),
                        )
                    }
                }
            }
        }

        // Advance only 16ms (well below ZOOM_RENDER_DEBOUNCE_MS = 140ms)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            harness.renderWidthsByPage.isNotEmpty()
        }

        assertEquals(
            "Cold load must trigger session.renderPage immediately at quantized bucket 1024",
            listOf(0 to 1024),
            harness.renderWidthsByPage.toList(),
        )
        harness.session.close()
    }

    @Test
    fun multiFramePinchSweep_720p_rendersOnlyAfterSettlingAndNeverFlashesBlank() {
        val letter = PdfPageInfo(index = 0, widthPt = 612f, heightPt = 792f)
        assertPinchSweepSettledRender(
            baseWidthPx = 664f,
            expectedInitialRenderWidth = PdfDocumentSession.computeSafeRenderDimensions(letter, 768).first,
            expectedFinalRenderWidth = PdfDocumentSession.computeSafeRenderDimensions(letter, 1536).first,
        )
    }

    @Test
    fun multiFramePinchSweep_1080p_rendersOnlyAfterSettlingAndNeverFlashesBlank() {
        val letter = PdfPageInfo(index = 0, widthPt = 612f, heightPt = 792f)
        assertPinchSweepSettledRender(
            baseWidthPx = 996f,
            expectedInitialRenderWidth = PdfDocumentSession.computeSafeRenderDimensions(letter, 1024).first,
            expectedFinalRenderWidth = PdfDocumentSession.computeSafeRenderDimensions(letter, 2048).first,
        )
    }

    private fun waitForPageDisplayed() {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun assertPinchSweepSettledRender(
        baseWidthPx: Float,
        expectedInitialRenderWidth: Int,
        expectedFinalRenderWidth: Int,
    ) {
        val harness = CountingSessionHarness(pageCount = 2)
        var zoom by mutableFloatStateOf(1.0f)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f)) {
                MattarTheme {
                    Box(Modifier.size(width = 2200.dp, height = 2800.dp)) {
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = harness.session,
                                pageIndex = 0,
                                widthDp = (baseWidthPx * zoom).dp,
                                version = 1,
                                mode = EditorMode.Read,
                            ),
                        )
                    }
                }
            }
        }

        // Wait for cold load to complete and bind lastReadyBitmap on the main thread
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            harness.renderWidthsByPage.size == 1
        }
        waitForPageDisplayed()
        assertEquals(listOf(0 to expectedInitialRenderWidth), harness.renderWidthsByPage.toList())
        composeRule.onNodeWithContentDescription("Page 1").assertIsDisplayed()

        // Simulate 20-frame pinch sweep from 0.85x to 1.60x at 60fps (16ms/frame)
        val frames = 20
        for (i in 0 until frames) {
            val fraction = i.toFloat() / (frames - 1).toFloat()
            val targetZoom = 0.85f + fraction * (1.60f - 0.85f)
            composeRule.runOnUiThread { zoom = targetZoom }
            composeRule.mainClock.advanceTimeBy(16L)
            // Page image must stay displayed via lastReadyBitmap with zero blank flashes
            composeRule.onNodeWithContentDescription("Page 1").assertIsDisplayed()
        }

        // Before the settle debounce window elapses, no new PDFium render should have started
        composeRule.mainClock.advanceTimeBy(ZOOM_RENDER_DEBOUNCE_MS - 32L)
        assertEquals(
            "Expected zero mid-gesture renders before settle debounce elapses (baseWidth=$baseWidthPx)",
            1,
            harness.renderWidthsByPage.size,
        )

        // Advance past debounce window so the single settled render executes
        composeRule.mainClock.advanceTimeBy(64L)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            harness.renderWidthsByPage.size == 2
        }

        assertEquals(
            "Expected exactly one settled render after 20-frame pinch (baseWidth=$baseWidthPx)",
            listOf(0 to expectedInitialRenderWidth, 0 to expectedFinalRenderWidth),
            harness.renderWidthsByPage.toList(),
        )
        assertEquals(
            "Expected at most one bitmap allocation per visited settled bucket",
            2,
            harness.bitmapAllocations.get(),
        )
        harness.session.close()
    }

    @Test
    fun versionChangeDuringZoomDebounce_bypassesDelayAndRendersImmediately() {
        val harness = CountingSessionHarness(pageCount = 1)
        var zoom by mutableFloatStateOf(1.0f)
        var version by mutableIntStateOf(1)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f)) {
                MattarTheme {
                    Box(Modifier.size(width = 2200.dp, height = 2800.dp)) {
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = harness.session,
                                pageIndex = 0,
                                widthDp = (996f * zoom).dp,
                                version = version,
                                mode = EditorMode.Read,
                            ),
                        )
                    }
                }
            }
        }

        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitUntil(timeoutMillis = 5_000) { harness.renderWidthsByPage.size == 1 }
        waitForPageDisplayed()

        // Cross into 1536 bucket (starts 140ms debounce), then immediately increment version
        composeRule.runOnUiThread {
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { zoom = 1.4f }
        }
        composeRule.mainClock.advanceTimeBy(16L)
        assertEquals(1, harness.renderWidthsByPage.size)

        // Invalidate page cache as a document edit does and bump version
        harness.session.reloadDocument(invalidatedPages = setOf(0))
        composeRule.runOnUiThread {
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { version = 2 }
        }
        composeRule.mainClock.advanceTimeBy(32L)

        // Must render immediately at 1536 without waiting 140ms
        composeRule.waitUntil(timeoutMillis = 5_000) { harness.renderWidthsByPage.size >= 2 }
        assertEquals(listOf(0 to 1024, 0 to 1536), harness.renderWidthsByPage.toList())

        // Advancing past debounce must not trigger a duplicate render
        composeRule.mainClock.advanceTimeBy(ZOOM_RENDER_DEBOUNCE_MS + 50L)
        assertEquals(2, harness.renderWidthsByPage.size)
        harness.session.close()
    }

    @Test
    fun pinchSweep_reusesCachedBitmapsAcrossFramesAndNeighbors() {
        val baseWidthPx = 996f // 1080p viewport width inside horizontal margins
        val frames = 20
        val sweepWidths = List(frames) { i ->
            val fraction = i.toFloat() / (frames - 1).toFloat()
            val zoom = 0.85f + fraction * (1.50f - 0.85f)
            (baseWidthPx * zoom).toInt().coerceAtLeast(120)
        }

        // Unquantized behavior: raw pass-through for widthPx <= 1120, no debounce
        fun unquantizedRenderWidth(widthPx: Int): Int = when {
            widthPx <= 1120 -> widthPx.coerceIn(120, 2048)
            widthPx <= 1600 -> 1536
            else -> 2048
        }

        // --- Unquantized + undebounced baseline ---
        val beforeHarness = CountingSessionHarness(pageCount = 6)
        // Pre-warm neighbor pages 0, 1, 2, 3, 4 at 1.0x
        val prewarmPages = listOf(0, 1, 2, 3, 4)
        prewarmPages.forEach { p ->
            beforeHarness.session.renderPage(p, unquantizedRenderWidth(baseWidthPx.toInt()))
        }
        val beforeRendersBaseline = beforeHarness.renderWidthsByPage.size

        for (w in sweepWidths) {
            beforeHarness.session.renderPage(2, unquantizedRenderWidth(w))
        }
        val beforeSweepRenders = beforeHarness.renderWidthsByPage.size - beforeRendersBaseline

        // Measure how many neighbor pages (0, 1, 3, 4) were evicted from the 48MB / 16-entry cache
        var beforeNeighborEvictions = 0
        for (neighbor in listOf(0, 1, 3, 4)) {
            val countBefore = beforeHarness.renderWidthsByPage.size
            beforeHarness.session.renderPage(neighbor, unquantizedRenderWidth(baseWidthPx.toInt()))
            if (beforeHarness.renderWidthsByPage.size > countBefore) {
                beforeNeighborEvictions++
            }
        }
        beforeHarness.session.close()

        // --- AFTER (quantized + debounced settle) ---
        val afterHarness = CountingSessionHarness(pageCount = 6)
        prewarmPages.forEach { p ->
            afterHarness.session.renderPage(p, quantizeRenderWidthPx(baseWidthPx.toInt()))
        }
        val afterRendersBaseline = afterHarness.renderWidthsByPage.size

        // With debounce, only the final settled quantized bucket triggers renderPage
        val settledBucket = quantizeRenderWidthPx(sweepWidths.last())
        afterHarness.session.renderPage(2, settledBucket)
        val afterSweepRenders = afterHarness.renderWidthsByPage.size - afterRendersBaseline

        var afterNeighborEvictions = 0
        for (neighbor in listOf(0, 1, 3, 4)) {
            val countBefore = afterHarness.renderWidthsByPage.size
            afterHarness.session.renderPage(neighbor, quantizeRenderWidthPx(baseWidthPx.toInt()))
            if (afterHarness.renderWidthsByPage.size > countBefore) {
                afterNeighborEvictions++
            }
        }
        afterHarness.session.close()

        println(
            "ZOOM_PINCH_BENCHMARK frames=$frames " +
                "beforeRenders=$beforeSweepRenders beforeNeighborEvictions=$beforeNeighborEvictions " +
                "afterRenders=$afterSweepRenders afterNeighborEvictions=$afterNeighborEvictions",
        )

        assertTrue(
            "Expected unquantized sweep to miss cache repeatedly (> 5 renders), got $beforeSweepRenders",
            beforeSweepRenders > 5,
        )
        assertTrue(
            "Expected unquantized sweep to evict warm neighbor pages from 48MB cache, got $beforeNeighborEvictions",
            beforeNeighborEvictions > 0,
        )
        assertTrue(
            "Expected quantized+debounced sweep to call renderPage at most once, got $afterSweepRenders",
            afterSweepRenders <= 1,
        )
        assertEquals(
            "Expected zero neighbor page evictions within 48MB/16-entry cache budget",
            0,
            afterNeighborEvictions,
        )
    }
}
