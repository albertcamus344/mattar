package com.mattar.app.features.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.viewport.PdfViewportCanvas
import com.mattar.app.features.viewer.viewport.PdfViewportControllerImpl
import com.mattar.app.model.EditorMode
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewerRenderingPerformanceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun createTestSession(pageCount: Int): PdfDocumentSession {
        val pageInfos = (0 until pageCount).map { idx ->
            PdfPageInfo(index = idx, widthPt = 612f, heightPt = 792f)
        }
        val bitmap = Bitmap.createBitmap(200, 260, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        return PdfDocumentSession.createForTesting(pageInfos = pageInfos, pageBitmap = bitmap)
    }

    @Test
    fun pageBoundaryCrossings_causeZeroHostRootRecompositionsWhileScrubberTracksPage() {
        val pageCount = 12
        val session = createTestSession(pageCount)
        val rootRecompositionCount = AtomicInteger(0)
        val listState = LazyListState()
        val horizontalScrollState = ScrollState(0)
        lateinit var uiScope: CoroutineScope
        lateinit var controller: PdfViewportControllerImpl

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            uiScope = scope
            controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { pageCount },
                    scope = scope,
                )
            }
            SideEffect {
                rootRecompositionCount.incrementAndGet()
            }
            MattarTheme {
                Box(Modifier.size(width = 400.dp, height = 700.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = pageCount,
                        version = 1,
                        controller = controller,
                        showScrubber = true,
                    ) { pageIndex, pageWidth, hostScope ->
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Read,
                            ),
                            editing = PdfPageEditingBindings(
                                hostScope = hostScope,
                            ),
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val baselineRootCount = rootRecompositionCount.get()
        assertTrue("Expected initial composition", baselineRootCount > 0)

        // Cross 10 page boundaries sequentially.
        for (targetPage in 1..10) {
            composeRule.runOnIdle {
                uiScope.launch {
                    listState.scrollToItem(targetPage)
                }
            }
            composeRule.waitForIdle()
            assertEquals(
                "Controller currentPageState should track page $targetPage",
                targetPage,
                controller.currentPageState.value,
            )
        }

        val rootRecompositionsDuringPageScroll = rootRecompositionCount.get() - baselineRootCount
        assertEquals(
            "Crossing 10 page boundaries must cause zero root recompositions",
            0,
            rootRecompositionsDuringPageScroll,
        )
        session.close()
    }

    @Test
    fun editableInkPreparedStrokes_zeroPathAllocationsAcross30DragFramesAndMatchingBounds() {
        val ink = PdfInkAnnotation(
            id = "ink_perf_1",
            pageIndex = 0,
            paths = listOf(
                InkPath(
                    points = listOf(
                        InkPoint(100f, 200f),
                        InkPoint(150f, 240f),
                        InkPoint(220f, 280f),
                    ),
                    color = 0x1E88E5,
                    strokeWidth = 4f,
                    isHighlighter = false,
                    opacity = 1f,
                ),
            ),
        )
        val bounds = ink.boundsPt()
        val pathAllocations = AtomicInteger(0)
        val prepared = buildPreparedInkStrokes(
            paths = ink.paths,
            bounds = bounds,
            pathFactory = {
                pathAllocations.incrementAndGet()
                Path()
            },
        )
        assertEquals("Expected 2 paths per stroke (normalized + reusable draw)", 2, pathAllocations.get())

        val matrix = Matrix()
        val scale = 2.0f
        val oldW = bounds.width().coerceAtLeast(1f)
        val oldH = bounds.height().coerceAtLeast(1f)

        // Simulate 30 drag + resize frames using only the prepared strokes and reused Matrix.
        val allocsBeforeDrag = pathAllocations.get()
        for (frame in 0 until 30) {
            val dx = frame * 3.5f
            val dy = frame * 2.0f
            val activeRect = RectF(
                bounds.left + dx,
                bounds.top + dy,
                bounds.right + dx + frame * 1.25f,
                bounds.bottom + dy + frame * 0.75f,
            )
            val sx = activeRect.width().coerceAtLeast(1f) / oldW
            val sy = activeRect.height().coerceAtLeast(1f) / oldH
            matrix.reset()
            matrix.setScale(sx * scale, sy * scale)
            matrix.postTranslate(activeRect.left * scale, activeRect.top * scale)

            prepared.forEach { stroke ->
                stroke.drawPath.rewind()
                stroke.normalizedPath.asAndroidPath().transform(matrix, stroke.drawPath.asAndroidPath())
                val actualBounds = RectF()
                @Suppress("DEPRECATION")
                stroke.drawPath.asAndroidPath().computeBounds(actualBounds, true)

                val expectedLeft = (activeRect.left + (100f - bounds.left) * sx) * scale
                val expectedTop = (activeRect.top + (200f - bounds.top) * sy) * scale
                val expectedRight = (activeRect.left + (220f - bounds.left) * sx) * scale
                val expectedBottom = (activeRect.top + (280f - bounds.top) * sy) * scale
                assertEquals(expectedLeft, actualBounds.left, 0.5f)
                assertEquals(expectedTop, actualBounds.top, 0.5f)
                assertEquals(expectedRight, actualBounds.right, 0.5f)
                assertEquals(expectedBottom, actualBounds.bottom, 0.5f)
            }
        }

        assertEquals(
            "Expected zero new Path allocations across 30 drag/resize frames",
            0,
            pathAllocations.get() - allocsBeforeDrag,
        )
    }

    @Test
    fun rememberPageIndexedOverlays_preservesUnchangedPageListReferences() {
        val page0Block = PdfTextBlock(
            id = "p0_1",
            pageIndex = 0,
            text = "Page 0",
            x = 10f,
            y = 10f,
            width = 100f,
            height = 20f,
            fontSize = 12f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val page1BlockV1 = PdfTextBlock(
            id = "p1_1",
            pageIndex = 1,
            text = "Page 1 v1",
            x = 10f,
            y = 10f,
            width = 100f,
            height = 20f,
            fontSize = 12f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val page1BlockV2 = page1BlockV1.copy(text = "Page 1 v2")

        var blocks by mutableStateOf(listOf(page0Block, page1BlockV1))
        var capturedOverlays: PageIndexedOverlays? = null

        composeRule.setContent {
            capturedOverlays = rememberPageIndexedOverlays(textBlocks = blocks)
        }
        composeRule.waitForIdle()
        val firstPage0List = capturedOverlays!!.textBlocksByPage[0]

        composeRule.runOnIdle {
            blocks = listOf(page0Block, page1BlockV2)
        }
        composeRule.waitForIdle()
        val secondPage0List = capturedOverlays!!.textBlocksByPage[0]

        assertSame(
            "Untouched page 0 overlay list must preserve reference identity when page 1 changes",
            firstPage0List,
            secondPage0List,
        )
    }

    @Test
    fun pinchZoomSweep_keepsPageRenderedAcrossModesWithoutCrashingOrRestartingGestures() {
        val session = createTestSession(pageCount = 1)
        var zoom by mutableFloatStateOf(1.0f)

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f)) {
                MattarTheme {
                    Box(Modifier.size(width = 1600.dp, height = 2000.dp)) {
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = 0,
                                widthDp = (600f * zoom).dp,
                                version = 1,
                                mode = EditorMode.Annotate,
                            ),
                        )
                    }
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                composeRule.onNodeWithContentDescription("Page 1").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }

        for (i in 0 until 20) {
            val targetZoom = 0.85f + (i / 19f) * (1.60f - 0.85f)
            composeRule.runOnIdle { zoom = targetZoom }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Page 1").fetchSemanticsNode()
        session.close()
    }
}
