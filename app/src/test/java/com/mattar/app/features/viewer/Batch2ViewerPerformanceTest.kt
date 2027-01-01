package com.mattar.app.features.viewer

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.viewport.LiveCommitAttempt
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfRect
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.pdf.LivePdfGlyphSession
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.mattar.app.pdf.TiledPageBitmapCache
import com.mattar.app.pdf.TiledPageLayout
import com.mattar.app.pdf.scene.NativeLayerPreviewPdfs
import com.mattar.app.pdf.scene.NativePagePreview
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativeRedactionResult
import com.mattar.app.pdf.scene.NativeTextNode
import com.mattar.app.pdf.scene.NativeVectorNode
import com.mattar.app.pdf.scene.SaveMode
import com.mattar.app.pdf.scene.SceneMutationResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Batch2ViewerPerformanceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class FakeTiledSessionHarness {
        val tileRenderCount = AtomicInteger(0)
        val bitmapAllocations = AtomicInteger(0)
        private val info = PdfPageInfo(index = 0, widthPt = 612f, heightPt = 792f)

        private val nativeDoc = object : PdfNativeDocument {
            override fun getPageCount(): Int = 1

            override fun readPageInfo(index: Int): PdfPageInfo = info

            override fun renderPageBitmap(
                index: Int,
                bitmap: Bitmap,
                renderWidth: Int,
                renderHeight: Int,
                renderAnnot: Boolean,
                backgroundColor: Int,
            ) = Unit

            override fun renderPageRegion(
                index: Int,
                bitmap: Bitmap,
                startX: Int,
                startY: Int,
                fullPageWidth: Int,
                fullPageHeight: Int,
                renderAnnot: Boolean,
                backgroundColor: Int,
            ) {
                tileRenderCount.incrementAndGet()
            }

            override fun close() = Unit
        }

        val session = PdfDocumentSession(
            file = File("tile_isolation_test.pdf"),
            backend = object : PdfNativeBackend {
                override fun openDocument(file: File): PdfNativeDocument = nativeDoc

                override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument = nativeDoc
            },
            textBackend = null,
            bitmapFactory = { w, h, bg ->
                bitmapAllocations.incrementAndGet()
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(bg) }
            },
        )
    }

    @Test
    fun pdfPageTileLayer_tileCompletionAndSameBucketZoomDelta_doNotRecomposeParentHost() {
        val harness = FakeTiledSessionHarness()
        val tileCache = TiledPageBitmapCache()
        val parentCompositionCount = AtomicInteger(0)
        var liveZoom by mutableFloatStateOf(2.1f)
        val zoomBucket = TiledPageLayout.quantizeZoomBucket(2.1f) // bucket 3

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f)) {
                MattarTheme {
                    parentCompositionCount.incrementAndGet()
                    Box(Modifier.size(width = 1000.dp, height = 1400.dp)) {
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = harness.session,
                                pageIndex = 0,
                                widthDp = 996.dp,
                                version = 1,
                                mode = EditorMode.Read,
                                zoomBucket = zoomBucket,
                                zoomProvider = { liveZoom },
                                visibleNormRectProvider = { RectF(0f, 0f, 0.4f, 0.4f) },
                                tiledBitmapCache = tileCache,
                            ),
                        )
                    }
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            harness.tileRenderCount.get() > 0 && tileCache.size() > 0
        }
        composeRule.waitForIdle()
        val countAfterTiles = parentCompositionCount.get()

        // Continuous zoom deltas within the same zoomBucket (2.1f -> 2.3f -> 2.6f -> 2.9f)
        // must NOT trigger parent recomposition because zoomProvider is only read inside PdfPageTileLayer.
        liveZoom = 2.3f
        composeRule.waitForIdle()
        liveZoom = 2.6f
        composeRule.waitForIdle()
        liveZoom = 2.9f
        composeRule.waitForIdle()

        assertEquals(
            "Parent host must not recompose on same-bucket continuous zoom deltas or tile completion",
            countAfterTiles,
            parentCompositionCount.get(),
        )
        harness.session.close()
    }

    @Test
    fun compilePreviewPdf_skipsNativeCompileWhenExpectedRevisionIsStale() {
        val compileCalls = AtomicInteger(0)
        var rev = 1L
        val fakeNativeSession = object : NativePdfSession {
            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

            override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs =
                NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(
                pageIndex: Int,
                nodeId: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun replaceText(
                pageIndex: Int,
                nodeId: String,
                newText: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun applyInlineStyle(
                pageIndex: Int,
                nodeId: String,
                startChar: Int,
                endChar: Int,
                bold: Boolean?,
                italic: Boolean?,
                underline: Boolean?,
                colorArgb: Int?,
                fontSizePt: Float?,
                timestampMs: Long,
                strikethrough: Boolean?,
                fontFamily: String?,
                highlightColorArgb: Int?,
                clearHighlight: Boolean,
                charSpacingPt: Float?,
                leadingPt: Float?,
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(
                pageIndex: Int,
                nodeId: String,
                fillArgb: Int?,
                strokeArgb: Int?,
                strokeWidthPt: Float?,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun transformNode(
                pageIndex: Int,
                nodeId: String,
                dxPt: Float,
                dyPt: Float,
                scaleX: Float,
                scaleY: Float,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(
                pageIndex: Int,
                nodeId: String,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(
                pageIndex: Int,
                rectPt: PdfRect,
                fillColorArgb: Int,
                timestampMs: Long,
            ): NativeRedactionResult = NativeRedactionResult(
                SceneMutationResult(++rev, pageIndex, 0, null, true, false),
                0,
            )

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-save".toByteArray()

            override fun compilePreviewPage(pageIndex: Int): NativePagePreview {
                compileCalls.incrementAndGet()
                return NativePagePreview(
                    revision = rev,
                    pageIndex = pageIndex,
                    pdfBytes = "%PDF-preview-$rev".toByteArray(),
                )
            }

            override fun checkTextCollision(pageIndex: Int, nodeId: String): String? = null

            override fun close() = Unit
        }

        val dummyFile = File.createTempFile("preview_stale", ".pdf").apply {
            writeBytes("%PDF-1.7\n".toByteArray())
            deleteOnExit()
        }
        val block = PdfTextBlock(
            id = "b1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 120f,
            height = 16f,
            fontSize = 12f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val session = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeNativeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
            sourceFile = dummyFile,
        )
        assertTrue(session.isNativeRustActive)

        session.layoutText("Hello A")
        val rev1 = session.contentRevision.value
        session.layoutText("Hello AB")
        val rev2 = session.contentRevision.value
        assertTrue(rev2 > rev1)

        // Compiling with stale expectedRevision == rev1 must return Stale without calling native compilePreviewPage.
        val staleResult = session.compilePreviewPdf(expectedRevision = rev1)
        assertTrue(staleResult is LivePdfGlyphSession.PreviewCompileResult.Stale)
        assertEquals(rev2, (staleResult as LivePdfGlyphSession.PreviewCompileResult.Stale).contentRevision)
        assertEquals(0, compileCalls.get())

        // Compiling with matching expectedRevision == rev2 executes native compilePreviewPage once.
        val compiledResult = session.compilePreviewPdf(expectedRevision = rev2)
        assertTrue(compiledResult is LivePdfGlyphSession.PreviewCompileResult.Compiled)
        assertEquals(1, compileCalls.get())

        // Verify prepareCompiledCommitAwaitingPreview triggers onRequestImmediatePreview when behind.
        session.layoutText("Hello ABC")
        val rev3 = session.contentRevision.value
        val flushed = AtomicInteger(0)
        val flushRequested = CompletableDeferred<Unit>()
        val previewError = MutableStateFlow<String?>(null)
        runBlocking {
            val job = launch {
                flushRequested.await()
                session.markPreviewRendered(rev3)
            }
            try {
                val outcome = session.prepareCompiledCommitAwaitingPreview(
                    expectedText = "Hello ABC",
                    expectedFormatting = block.defaultFormatting(),
                    expectedInlineStyleOps = emptyList(),
                    expectedCaretIndex = 9,
                    previewErrorFlow = previewError,
                    onRequestImmediatePreview = {
                        flushed.incrementAndGet()
                        flushRequested.complete(Unit)
                    },
                )
                assertTrue(outcome is LiveCommitAttempt.Compiled)
            } finally {
                if (!flushRequested.isCompleted) {
                    job.cancel()
                }
                job.join()
            }
        }
        assertEquals(1, flushed.get())

        session.close()
    }

    @Test
    fun renderMemoryPdfPage_reusesCompatibleBitmapAndAllocatesOnDimensionMismatch() {
        val harness = FakeTiledSessionHarness()
        val info = PdfPageInfo(index = 0, widthPt = 612f, heightPt = 792f)
        val (expectedW, expectedH) = PdfDocumentSession.computeSafeRenderDimensions(info, 512)

        val matchingBuffer = Bitmap.createBitmap(expectedW, expectedH, Bitmap.Config.ARGB_8888)
        val allocsBefore = harness.bitmapAllocations.get()
        val reused = harness.session.renderMemoryPdfPage(
            pdfBytes = "%PDF-1.7\n".toByteArray(),
            pageIndex = 0,
            targetWidthPx = 512,
            reuseBitmap = matchingBuffer,
        )
        assertSame("Matching ARGB_8888 buffer must be reused in place", matchingBuffer, reused)
        assertEquals("Reusing buffer must perform 0 new bitmap allocations", allocsBefore, harness.bitmapAllocations.get())

        val mismatchedBuffer = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val allocated = harness.session.renderMemoryPdfPage(
            pdfBytes = "%PDF-1.7\n".toByteArray(),
            pageIndex = 0,
            targetWidthPx = 512,
            reuseBitmap = mismatchedBuffer,
        )
        assertNotNull(allocated)
        assertNotSame("Mismatched dimensions must allocate a fresh bitmap", mismatchedBuffer, allocated)
        assertFalse("Caller-owned mismatched buffer must not be recycled by renderMemoryPdfPage", mismatchedBuffer.isRecycled)

        matchingBuffer.recycle()
        mismatchedBuffer.recycle()
        allocated?.recycle()
        harness.session.close()
    }

    @Test
    fun previewBitmapDoubleBuffer_defersReuseUntilPromoteAndSafelyRecyclesDetached() {
        val pool = PreviewBitmapDoubleBuffer()
        val bmpA = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val bmpB = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)

        // Retiring bmpA holds it in pending until Compose commits via promotePendingToSpare().
        pool.retireDisplayedBitmap(bmpA)
        assertNull("Pending bitmap must not be handed out before promotePendingToSpare()", pool.takeSpareForRender())
        assertFalse("Pending bitmap must not be recycled before promotion", bmpA.isRecycled)

        pool.promotePendingToSpare()
        val taken = pool.takeSpareForRender()
        assertSame("Promoted bitmap should become the reusable spare", bmpA, taken)
        assertFalse(bmpA.isRecycled)

        // Returning an unused spare and clearing recycles detached buffers cleanly.
        pool.returnUnusedSpare(bmpA)
        pool.retireDisplayedBitmap(bmpB)
        pool.clearAndRecycleDetached()
        assertTrue(bmpA.isRecycled)
        assertTrue(bmpB.isRecycled)
    }
}
