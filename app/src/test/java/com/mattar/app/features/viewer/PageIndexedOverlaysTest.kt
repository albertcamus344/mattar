package com.mattar.app.features.viewer

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.viewer.viewport.PageOverlayComposable
import com.mattar.app.features.viewer.viewport.PdfViewportCanvas
import com.mattar.app.features.viewer.viewport.PdfViewportControllerImpl
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.TextMarkupType
import com.mattar.app.pdf.PdfDocumentSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PageIndexedOverlaysTest {
    @get:Rule
    val composeRule = createComposeRule()

    /**
     * Stable-reference [List] wrapper passed as `customOverlays` to [PdfPageItem].
     * Because `PdfPageItem` calls `customOverlays.forEach` exactly once per body execution,
     * counting `iterator()` calls measures actual [PdfPageItem] compositions/recompositions
     * without altering Compose skippability.
     */
    private class RecompositionCountingList<T>(
        private val delegate: List<T> = emptyList(),
        private val onBodyExecuted: () -> Unit,
    ) : List<T> by delegate {
        override fun iterator(): Iterator<T> {
            onBodyExecuted()
            return delegate.iterator()
        }
    }

    private fun createTestSession(pageCount: Int = 3): PdfDocumentSession {
        // Short aspect ratio so all 3 pages mount and stay visible simultaneously in Robolectric.
        val pageInfos = (0 until pageCount).map { idx ->
            PdfPageInfo(index = idx, widthPt = 612f, heightPt = 180f)
        }
        val bitmap = Bitmap.createBitmap(200, 60, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        return PdfDocumentSession.createForTesting(pageInfos = pageInfos, pageBitmap = bitmap)
    }

    private fun sampleNote(
        id: String,
        pageIndex: Int,
        contents: String = "Note $id",
        y: Float = 40f,
    ) = PdfNoteAnnotation(
        id = id,
        pageIndex = pageIndex,
        x = 80f,
        y = y,
        contents = contents,
    )

    private fun sampleMarkup(
        id: String,
        pageIndex: Int,
        type: TextMarkupType = TextMarkupType.HIGHLIGHT,
        color: Int = 0xFFFFEB3B.toInt(),
    ) = PdfTextMarkupAnnotation(
        id = id,
        pageIndex = pageIndex,
        type = type,
        x = 72f,
        y = 60f,
        width = 240f,
        height = 20f,
        color = color,
    )

    @Test
    fun rememberPageIndexedOverlays_groupsNotesAndMarkupsByPageAndPreservesUnchangedPages() {
        val noteP0 = sampleNote(id = "n0", pageIndex = 0)
        val noteP1 = sampleNote(id = "n1", pageIndex = 1)
        val markupP0 = sampleMarkup(id = "m0", pageIndex = 0)
        val markupP1 = sampleMarkup(id = "m1", pageIndex = 1, type = TextMarkupType.UNDERLINE)

        var notes by mutableStateOf(listOf(noteP0, noteP1))
        var markups by mutableStateOf(listOf(markupP0, markupP1))
        var latestOverlays: PageIndexedOverlays? = null

        composeRule.setContent {
            latestOverlays = rememberPageIndexedOverlays(
                noteAnnotations = notes,
                markupAnnotations = markups,
            )
        }

        val initial = requireNotNull(latestOverlays)
        assertEquals(listOf(noteP0), initial.notesByPage[0].orEmpty())
        assertEquals(listOf(noteP1), initial.notesByPage[1].orEmpty())
        assertSame(emptyList<PdfNoteAnnotation>(), initial.notesByPage[2].orEmpty())

        assertEquals(listOf(markupP0), initial.markupsByPage[0].orEmpty())
        assertEquals(listOf(markupP1), initial.markupsByPage[1].orEmpty())
        assertSame(emptyList<PdfTextMarkupAnnotation>(), initial.markupsByPage[2].orEmpty())

        val initialPage1Notes = initial.notesByPage[1]
        val initialPage1Markups = initial.markupsByPage[1]

        // Mutate page 0 note only; page 1 notes list must preserve its exact reference.
        val updatedNoteP0 = noteP0.copy(contents = "Updated note")
        composeRule.runOnIdle {
            notes = listOf(updatedNoteP0, noteP1)
        }
        composeRule.waitForIdle()

        val afterNoteEdit = requireNotNull(latestOverlays)
        assertEquals(listOf(updatedNoteP0), afterNoteEdit.notesByPage[0].orEmpty())
        assertSame(initialPage1Notes, afterNoteEdit.notesByPage[1])
        assertSame(emptyList<PdfNoteAnnotation>(), afterNoteEdit.notesByPage[2].orEmpty())
        assertNotSame(initial.notesByPage[0], afterNoteEdit.notesByPage[0])

        // Mutate page 0 markup only; page 1 markups list must preserve its exact reference.
        val updatedMarkupP0 = markupP0.copy(color = 0xFF81C784.toInt())
        composeRule.runOnIdle {
            markups = listOf(updatedMarkupP0, markupP1)
        }
        composeRule.waitForIdle()

        val afterMarkupEdit = requireNotNull(latestOverlays)
        assertEquals(listOf(updatedMarkupP0), afterMarkupEdit.markupsByPage[0].orEmpty())
        assertSame(initialPage1Markups, afterMarkupEdit.markupsByPage[1])
        assertSame(emptyList<PdfTextMarkupAnnotation>(), afterMarkupEdit.markupsByPage[2].orEmpty())
        assertNotSame(initial.markupsByPage[0], afterMarkupEdit.markupsByPage[0])
    }

    @Test
    fun mutatingNoteOnOnePage_doesNotRecomposeUnmodifiedMountedPages() {
        val session = createTestSession(pageCount = 3)
        val noteP0 = sampleNote(id = "n0", pageIndex = 0)
        val noteP1 = sampleNote(id = "n1", pageIndex = 1)
        var notes by mutableStateOf(listOf(noteP0, noteP1))

        val pageRecompositionCounts = ConcurrentHashMap<Int, AtomicInteger>()
        val listState = LazyListState()
        val horizontalScrollState = ScrollState(0)

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            val controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 3 },
                    scope = scope,
                )
            }
            val pageOverlays = rememberPageIndexedOverlays(noteAnnotations = notes)

            MattarTheme {
                Box(Modifier.size(width = 300.dp, height = 420.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 3,
                        version = 1,
                        controller = controller,
                    ) { pageIndex, pageWidth, hostScope ->
                        val countingOverlays = remember(pageIndex) {
                            RecompositionCountingList<PageOverlayComposable> {
                                pageRecompositionCounts.computeIfAbsent(pageIndex) { AtomicInteger(0) }.incrementAndGet()
                            }
                        }
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Annotate,
                            ),
                            content = PdfPageContentData(
                                noteAnnotations = pageOverlays.notesByPage[pageIndex].orEmpty(),
                                markupAnnotations = pageOverlays.markupsByPage[pageIndex].orEmpty(),
                                customOverlays = countingOverlays,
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
        // Wait for async Dispatchers.IO page bitmap renders so initial BitmapState.Ready updates
        // cannot land after initialCounts is snapshotted.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            (0 until 3).all { p ->
                composeRule.onAllNodesWithContentDescription("Page ${p + 1}").fetchSemanticsNodes().isNotEmpty()
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sticky_note_pin_n0").assertIsDisplayed()
        composeRule.onNodeWithTag("sticky_note_pin_n1").assertIsDisplayed()

        val initialCounts = (0 until 3).associateWith { pageRecompositionCounts[it]?.get() ?: 0 }
        for (page in 0 until 3) {
            assertTrue("Expected page $page to mount initially", initialCounts.getValue(page) > 0)
        }

        val addedNoteP0 = sampleNote(id = "n0_added", pageIndex = 0, y = 110f)
        composeRule.runOnIdle {
            notes = listOf(noteP0, addedNoteP0, noteP1)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sticky_note_pin_n0_added").assertIsDisplayed()

        val page0Delta = (pageRecompositionCounts[0]?.get() ?: 0) - initialCounts.getValue(0)
        val page1Delta = (pageRecompositionCounts[1]?.get() ?: 0) - initialCounts.getValue(1)
        val page2Delta = (pageRecompositionCounts[2]?.get() ?: 0) - initialCounts.getValue(2)

        assertTrue("Expected modified page 0 to recompose", page0Delta > 0)
        assertEquals("Unmodified page 1 (with existing note) must not recompose", 0, page1Delta)
        assertEquals("Unmodified page 2 (with no notes) must not recompose", 0, page2Delta)
    }

    @Test
    fun mutatingMarkupOnOnePage_doesNotRecomposeUnmodifiedMountedPages() {
        val session = createTestSession(pageCount = 3)
        val markupP0 = sampleMarkup(id = "m0", pageIndex = 0)
        val markupP1 = sampleMarkup(id = "m1", pageIndex = 1, type = TextMarkupType.UNDERLINE)
        var markups by mutableStateOf(listOf(markupP0, markupP1))

        val pageRecompositionCounts = ConcurrentHashMap<Int, AtomicInteger>()
        val listState = LazyListState()
        val horizontalScrollState = ScrollState(0)

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            val controller = remember(session) {
                PdfViewportControllerImpl(
                    listState = listState,
                    horizontalScrollState = horizontalScrollState,
                    sessionProvider = { session },
                    pageCountProvider = { 3 },
                    scope = scope,
                )
            }
            val pageOverlays = rememberPageIndexedOverlays(markupAnnotations = markups)

            MattarTheme {
                Box(Modifier.size(width = 300.dp, height = 420.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 3,
                        version = 1,
                        controller = controller,
                    ) { pageIndex, pageWidth, hostScope ->
                        val countingOverlays = remember(pageIndex) {
                            RecompositionCountingList<PageOverlayComposable> {
                                pageRecompositionCounts.computeIfAbsent(pageIndex) { AtomicInteger(0) }.incrementAndGet()
                            }
                        }
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Annotate,
                            ),
                            content = PdfPageContentData(
                                noteAnnotations = pageOverlays.notesByPage[pageIndex].orEmpty(),
                                markupAnnotations = pageOverlays.markupsByPage[pageIndex].orEmpty(),
                                customOverlays = countingOverlays,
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
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            (0 until 3).all { p ->
                composeRule.onAllNodesWithContentDescription("Page ${p + 1}").fetchSemanticsNodes().isNotEmpty()
            }
        }
        composeRule.waitForIdle()
        val initialCounts = (0 until 3).associateWith { pageRecompositionCounts[it]?.get() ?: 0 }
        for (page in 0 until 3) {
            assertTrue("Expected page $page to mount initially", initialCounts.getValue(page) > 0)
        }

        val addedMarkupP0 = sampleMarkup(id = "m0_added", pageIndex = 0, type = TextMarkupType.STRIKEOUT)
        composeRule.runOnIdle {
            markups = listOf(markupP0, addedMarkupP0, markupP1)
        }
        composeRule.waitForIdle()

        val page0Delta = (pageRecompositionCounts[0]?.get() ?: 0) - initialCounts.getValue(0)
        val page1Delta = (pageRecompositionCounts[1]?.get() ?: 0) - initialCounts.getValue(1)
        val page2Delta = (pageRecompositionCounts[2]?.get() ?: 0) - initialCounts.getValue(2)

        assertTrue("Expected modified page 0 to recompose", page0Delta > 0)
        assertEquals("Unmodified page 1 (with existing markup) must not recompose", 0, page1Delta)
        assertEquals("Unmodified page 2 (with no markups) must not recompose", 0, page2Delta)
    }

    @Test
    fun pageIndexedSlices_reduceMountedPageRecompositionsComparedToDocumentWideLists() {
        val session = createTestSession(pageCount = 3)
        var notes by mutableStateOf(listOf(sampleNote(id = "n0", pageIndex = 0), sampleNote(id = "n1", pageIndex = 1)))
        var markups by mutableStateOf(listOf(sampleMarkup(id = "m0", pageIndex = 0), sampleMarkup(id = "m1", pageIndex = 1)))

        val indexedCounts = ConcurrentHashMap<Int, AtomicInteger>()
        val unindexedCounts = ConcurrentHashMap<Int, AtomicInteger>()
        val indexedListState = LazyListState()
        val indexedHScroll = ScrollState(0)
        val unindexedListState = LazyListState()
        val unindexedHScroll = ScrollState(0)

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            val indexedController = remember(session) {
                PdfViewportControllerImpl(
                    listState = indexedListState,
                    horizontalScrollState = indexedHScroll,
                    sessionProvider = { session },
                    pageCountProvider = { 3 },
                    scope = scope,
                )
            }
            val unindexedController = remember(session) {
                PdfViewportControllerImpl(
                    listState = unindexedListState,
                    horizontalScrollState = unindexedHScroll,
                    sessionProvider = { session },
                    pageCountProvider = { 3 },
                    scope = scope,
                )
            }
            val pageOverlays = rememberPageIndexedOverlays(
                noteAnnotations = notes,
                markupAnnotations = markups,
            )

            MattarTheme {
                Row(Modifier.size(width = 320.dp, height = 420.dp)) {
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 3,
                        version = 1,
                        controller = indexedController,
                        modifier = Modifier.size(width = 160.dp, height = 420.dp),
                    ) { pageIndex, pageWidth, hostScope ->
                        val countingOverlays = remember(pageIndex) {
                            RecompositionCountingList<PageOverlayComposable> {
                                indexedCounts.computeIfAbsent(pageIndex) { AtomicInteger(0) }.incrementAndGet()
                            }
                        }
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Annotate,
                            ),
                            content = PdfPageContentData(
                                noteAnnotations = pageOverlays.notesByPage[pageIndex].orEmpty(),
                                markupAnnotations = pageOverlays.markupsByPage[pageIndex].orEmpty(),
                                customOverlays = countingOverlays,
                            ),
                            editing = PdfPageEditingBindings(
                                hostScope = hostScope,
                            ),
                        )
                    }
                    PdfViewportCanvas(
                        session = session,
                        pageCount = 3,
                        version = 1,
                        controller = unindexedController,
                        modifier = Modifier.size(width = 160.dp, height = 420.dp),
                    ) { pageIndex, pageWidth, hostScope ->
                        val countingOverlays = remember(pageIndex) {
                            RecompositionCountingList<PageOverlayComposable> {
                                unindexedCounts.computeIfAbsent(pageIndex) { AtomicInteger(0) }.incrementAndGet()
                            }
                        }
                        PdfPageItem(
                            renderConfig = PdfPageRenderConfig(
                                session = session,
                                pageIndex = pageIndex,
                                widthDp = pageWidth,
                                version = 1,
                                mode = EditorMode.Annotate,
                            ),
                            content = PdfPageContentData(
                                noteAnnotations = notes,
                                markupAnnotations = markups,
                                customOverlays = countingOverlays,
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
        // Wait for async Dispatchers.IO page bitmap renders in both viewports so initial
        // BitmapState.Ready updates cannot land after baseline counts are snapshotted.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            (0 until 3).all { p ->
                composeRule.onAllNodesWithContentDescription("Page ${p + 1}").fetchSemanticsNodes().size == 2
            }
        }
        composeRule.waitForIdle()
        val startIndexed = (0 until 3).associateWith { indexedCounts[it]?.get() ?: 0 }
        val startUnindexed = (0 until 3).associateWith { unindexedCounts[it]?.get() ?: 0 }
        for (page in 0 until 3) {
            assertTrue("Expected indexed page $page to mount initially", startIndexed.getValue(page) > 0)
            assertTrue("Expected unindexed page $page to mount initially", startUnindexed.getValue(page) > 0)
        }

        repeat(5) { step ->
            composeRule.runOnIdle {
                notes = notes + sampleNote(id = "n0_step_$step", pageIndex = 0, y = 45f + step * 10f)
            }
            composeRule.waitForIdle()
            composeRule.runOnIdle {
                markups = markups + sampleMarkup(id = "m0_step_$step", pageIndex = 0)
            }
            composeRule.waitForIdle()
        }

        val indexedDeltas = (0 until 3).associateWith { (indexedCounts[it]?.get() ?: 0) - startIndexed.getValue(it) }
        val unindexedDeltas = (0 until 3).associateWith { (unindexedCounts[it]?.get() ?: 0) - startUnindexed.getValue(it) }

        val indexedUnmodified = indexedDeltas.getValue(1) + indexedDeltas.getValue(2)
        val unindexedUnmodified = unindexedDeltas.getValue(1) + unindexedDeltas.getValue(2)
        val indexedTotal = indexedDeltas.values.sum()
        val unindexedTotal = unindexedDeltas.values.sum()

        println(
            "PAGE_INDEXED_OVERLAYS_BENCHMARK edits=10 mountedPages=3 " +
                "beforeTotalRecompositions=$unindexedTotal afterTotalRecompositions=$indexedTotal " +
                "beforeUnmodifiedPages=$unindexedUnmodified afterUnmodifiedPages=$indexedUnmodified",
        )

        assertEquals("Indexed overlays must cause 0 recompositions on unmodified pages", 0, indexedUnmodified)
        assertEquals("Indexed overlays must only recompose the modified page (1 per edit)", 10, indexedTotal)
        assertEquals("Document-wide lists recompose every unmodified mounted page on each edit", 20, unindexedUnmodified)
        assertEquals("Document-wide lists recompose all 3 mounted pages on each edit", 30, unindexedTotal)
    }
}
