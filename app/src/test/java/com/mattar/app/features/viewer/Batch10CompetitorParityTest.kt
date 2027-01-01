package com.mattar.app.features.viewer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.PdfImportResult
import com.mattar.app.data.UserPreferencesStore
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.DocumentTabSnapshot
import com.mattar.app.features.viewer.viewport.ReflowPageCache
import com.mattar.app.features.viewer.viewport.ReflowPageContent
import com.mattar.app.features.viewer.viewport.ReflowParagraphKind
import com.mattar.app.features.viewer.viewport.ReflowPdfPageViewport
import com.mattar.app.features.viewer.viewport.buildReflowPageContent
import com.mattar.app.features.viewer.viewport.joinAndDehyphenateLines
import com.mattar.app.features.viewer.viewport.rememberPdfViewportController
import com.mattar.app.features.viewer.viewport.resolveLayoutModeForEditorMode
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextLine
import com.mattar.app.model.PdfViewLayoutMode
import com.mattar.app.model.ReflowLineSpacing
import com.mattar.app.model.UserProfilePreferences
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class Batch10CompetitorParityTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var pdfOps: PdfDocumentOperations

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        pdfOps = PdfDocumentOperations(app)
    }

    private class CountingFakePdfBackend : PdfNativeBackend {
        val openCount = AtomicInteger(0)
        val liveSessions = AtomicInteger(0)
        val maxConcurrentSessions = AtomicInteger(0)

        override fun openDocument(file: File): PdfNativeDocument {
            val pageInfos = PdfBoxMemory.withDocument(file, emptyList()) { doc ->
                (0 until doc.numberOfPages).map { idx ->
                    val page = doc.getPage(idx)
                    val crop = page.cropBox ?: page.mediaBox
                    PdfPageInfo(index = idx, widthPt = crop.width, heightPt = crop.height)
                }
            }
            openCount.incrementAndGet()
            val current = liveSessions.incrementAndGet()
            maxConcurrentSessions.updateAndGet { prev -> maxOf(prev, current) }
            return object : PdfNativeDocument {
                private var closed = false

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

                override fun close() {
                    if (!closed) {
                        closed = true
                        liveSessions.decrementAndGet()
                    }
                }
            }
        }

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument {
            throw UnsupportedOperationException("Not used in test")
        }
    }

    private fun createTestViewModel(backend: CountingFakePdfBackend = CountingFakePdfBackend()): AppViewModel {
        val vm = AppViewModel(app)
        vm.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = backend, textBackend = null)
        }
        return vm
    }

    private fun createPdf(name: String, pages: Int = 2): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            repeat(pages) { doc.addPage(PDPage(PDRectangle.LETTER)) }
            doc.save(file)
        }
        return file
    }

    private fun importDoc(store: DocumentStore, name: String, pages: Int = 2): PdfDocument {
        val result = runBlocking { store.importFromUriDetailed(Uri.fromFile(createPdf(name, pages))) }
        return (result as PdfImportResult.Success).document
    }

    private fun waitUntil(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(20L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition did not become true within ${timeoutMs}ms", predicate())
    }

    // =========================================================================
    // Task 1: Compose-native text reflow mode
    // =========================================================================

    @Test
    fun reflowPreferences_persistFontSizeLineSpacingAndLastFixedLayout() {
        val prefs = UserPreferencesStore(app)
        prefs.updateProfile {
            it.copy(
                pdfViewLayoutMode = PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL.key,
                reflowFontSizeSp = 35f, // should clamp to 28f
                reflowLineSpacing = ReflowLineSpacing.RELAXED.key,
            )
        }
        assertEquals(PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL.key, prefs.profile.value.pdfViewLayoutMode)
        assertEquals(PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL.key, prefs.profile.value.lastFixedPdfViewLayoutMode)
        assertEquals(UserProfilePreferences.MAX_REFLOW_FONT_SIZE_SP, prefs.profile.value.reflowFontSizeSp, 0.01f)
        assertEquals(ReflowLineSpacing.RELAXED.key, prefs.profile.value.reflowLineSpacing)

        // Switching to REFLOW must preserve lastFixedPdfViewLayoutMode
        prefs.updateProfile {
            it.copy(
                pdfViewLayoutMode = PdfViewLayoutMode.REFLOW.key,
                reflowFontSizeSp = 9f, // should clamp to 14f
                reflowLineSpacing = ReflowLineSpacing.COMPACT.key,
            )
        }
        val reloaded = UserPreferencesStore(app).profile.value
        assertEquals(PdfViewLayoutMode.REFLOW.key, reloaded.pdfViewLayoutMode)
        assertEquals(PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL.key, reloaded.lastFixedPdfViewLayoutMode)
        assertEquals(UserProfilePreferences.MIN_REFLOW_FONT_SIZE_SP, reloaded.reflowFontSizeSp, 0.01f)
        assertEquals(ReflowLineSpacing.COMPACT.key, reloaded.reflowLineSpacing)
    }

    @Test
    fun reflowTextEngine_groupsMultiColumnReadingOrderAndDehyphenates() {
        val joined = joinAndDehyphenateLines(
            listOf(
                "Reflowing docu-",
                "ments cleanly",
                "handles line wraps.",
            ),
        )
        assertEquals("Reflowing documents cleanly handles line wraps.", joined)

        // Two-column page (width 612pt): right column block placed first in input list,
        // heading at top, two blocks in left column, one in right column.
        val heading = PdfTextBlock(
            id = "h1",
            pageIndex = 0,
            x = 40f,
            y = 40f,
            width = 500f,
            height = 24f,
            text = "Quarterly Summary",
            fontName = "Helvetica-Bold",
            fontSize = 18f,
            lineCount = 1,
            lines = listOf(PdfTextLine(0, "Quarterly Summary", RectF(40f, 40f, 540f, 64f), 58f, 18f)),
        )
        val rightCol = PdfTextBlock(
            id = "r1",
            pageIndex = 0,
            x = 340f,
            y = 100f,
            width = 220f,
            height = 40f,
            text = "Right column conclu-\nsion text.",
            fontName = "Helvetica",
            fontSize = 11f,
            lineCount = 2,
            lines = listOf(
                PdfTextLine(0, "Right column conclu-", RectF(340f, 100f, 560f, 114f), 111f, 11f),
                PdfTextLine(1, "sion text.", RectF(340f, 116f, 460f, 130f), 127f, 11f),
            ),
        )
        val leftColTop = PdfTextBlock(
            id = "l1",
            pageIndex = 0,
            x = 40f,
            y = 100f,
            width = 220f,
            height = 40f,
            text = "Left column intro-\nduction.",
            fontName = "Helvetica",
            fontSize = 11f,
            lineCount = 2,
            lines = listOf(
                PdfTextLine(0, "Left column intro-", RectF(40f, 100f, 260f, 114f), 111f, 11f),
                PdfTextLine(1, "duction.", RectF(40f, 116f, 160f, 130f), 127f, 11f),
            ),
        )
        val leftColBottom = PdfTextBlock(
            id = "l2",
            pageIndex = 0,
            x = 40f,
            y = 160f,
            width = 220f,
            height = 20f,
            text = "Left column second paragraph.",
            fontName = "Helvetica",
            fontSize = 11f,
            lineCount = 1,
            lines = listOf(PdfTextLine(0, "Left column second paragraph.", RectF(40f, 160f, 260f, 174f), 171f, 11f)),
        )

        val content = buildReflowPageContent(
            pageIndex = 0,
            blocks = listOf(rightCol, leftColBottom, heading, leftColTop),
            pageWidthPt = 612f,
        )
        assertFalse(content.isScannedFallback)
        assertEquals(4, content.paragraphs.size)
        assertEquals(ReflowParagraphKind.HEADING, content.paragraphs[0].kind)
        assertEquals("Quarterly Summary", content.paragraphs[0].text)
        assertEquals("Left column introduction.", content.paragraphs[1].text)
        assertEquals("Left column second paragraph.", content.paragraphs[2].text)
        assertEquals("Right column conclusion text.", content.paragraphs[3].text)

        val scanned = buildReflowPageContent(pageIndex = 1, blocks = emptyList(), pageWidthPt = 612f)
        assertTrue(scanned.isScannedFallback)
        assertTrue(scanned.paragraphs.isEmpty())
    }

    @Test
    fun reflowPageCache_evictsLeastRecentlyUsedEntries() {
        val cache = ReflowPageCache(maxPages = 2)
        cache.put(0, ReflowPageContent(pageIndex = 0, paragraphs = emptyList(), isScannedFallback = true))
        cache.put(1, ReflowPageContent(pageIndex = 1, paragraphs = emptyList(), isScannedFallback = true))
        // Touch page 0 so page 1 becomes LRU
        assertNotNull(cache.get(0))
        cache.put(2, ReflowPageContent(pageIndex = 2, paragraphs = emptyList(), isScannedFallback = true))

        assertEquals(2, cache.size())
        assertNotNull(cache.get(0))
        assertNull(cache.get(1))
        assertNotNull(cache.get(2))
    }

    @Test
    fun reflowMode_autoSwitchesToLastFixedLayoutWhenEnteringNonReadModes() {
        assertEquals(
            PdfViewLayoutMode.REFLOW,
            resolveLayoutModeForEditorMode(
                currentLayout = PdfViewLayoutMode.REFLOW,
                lastFixedLayout = PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL,
                editorMode = EditorMode.Read,
            ),
        )
        listOf(EditorMode.Edit, EditorMode.Annotate, EditorMode.Sign, EditorMode.Organize).forEach { nonRead ->
            assertEquals(
                PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL,
                resolveLayoutModeForEditorMode(
                    currentLayout = PdfViewLayoutMode.REFLOW,
                    lastFixedLayout = PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL,
                    editorMode = nonRead,
                ),
            )
        }

        val store = DocumentStore(app)
        val doc = importDoc(store, "reflow_mode_switch.pdf", pages = 1)
        val vm = createTestViewModel()
        vm.prefsStore.updateProfile {
            it.copy(pdfViewLayoutMode = PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL.key)
        }
        vm.prefsStore.updateProfile {
            it.copy(pdfViewLayoutMode = PdfViewLayoutMode.REFLOW.key)
        }
        vm.openEditor(doc, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == doc.id && !vm.editor.value.isLoading }
        assertEquals(PdfViewLayoutMode.REFLOW.key, vm.prefsStore.profile.value.pdfViewLayoutMode)

        for (targetMode in listOf(EditorMode.Edit, EditorMode.Annotate, EditorMode.Sign, EditorMode.Organize)) {
            vm.setMode(EditorMode.Read)
            vm.prefsStore.updateProfile { it.copy(pdfViewLayoutMode = PdfViewLayoutMode.REFLOW.key) }
            vm.setMode(targetMode)
            assertEquals(
                "Entering $targetMode must auto-switch out of REFLOW to lastFixedPdfViewLayoutMode",
                PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL.key,
                vm.prefsStore.profile.value.pdfViewLayoutMode,
            )
        }
    }

    @Test
    fun viewSettingsSheet_showsReflowLayoutOptionAndTypographyControls() {
        var layoutMode by mutableStateOf(PdfViewLayoutMode.CONTINUOUS_VERTICAL)
        var spacing by mutableStateOf(ReflowLineSpacing.COMFORTABLE)

        composeRule.setContent {
            MattarTheme {
                ViewSettingsSheet(
                    pageColorTheme = PdfPageColorTheme.DAY,
                    layoutMode = layoutMode,
                    fitToWidthLocked = false,
                    onPageColorThemeChange = {},
                    onLayoutModeChange = { layoutMode = it },
                    onFitToWidthLockedChange = {},
                    onDismiss = {},
                    reflowFontSizeSp = 20f,
                    reflowLineSpacing = spacing,
                    onReflowFontSizeChange = {},
                    onReflowLineSpacingChange = { spacing = it },
                )
            }
        }

        composeRule.onNodeWithTag("view_layout_reflow").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(PdfViewLayoutMode.REFLOW, layoutMode)

        composeRule.onNodeWithTag("view_reflow_font_size_value").assertIsDisplayed()
        composeRule.onNodeWithTag("view_reflow_font_size_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("view_reflow_spacing_relaxed").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(ReflowLineSpacing.RELAXED, spacing)
    }

    @Test
    fun reflowViewport_rendersParagraphsPageMarkersAndScannedFallbackAction() {
        val file = createPdf("reflow_ui.pdf", pages = 2)
        val backend = CountingFakePdfBackend()
        val session = PdfDocumentSession(file = file, backend = backend, textBackend = null)
        var viewedOriginalPage: Int? = null

        try {
            composeRule.setContent {
                MattarTheme {
                    val controller = rememberPdfViewportController(
                        sessionProvider = { session },
                        pageCountProvider = { 2 },
                    )
                    ReflowPdfPageViewport(
                        session = session,
                        pageCount = 2,
                        version = 1,
                        controller = controller,
                        pageColorTheme = PdfPageColorTheme.SEPIA,
                        reflowFontSizeSp = 18f,
                        reflowLineSpacing = ReflowLineSpacing.COMFORTABLE,
                        contentPadding = PaddingValues(12.dp),
                        onLoadReflowPageBlocks = { pageIndex ->
                            Result.success(
                                if (pageIndex == 0) {
                                    listOf(
                                        PdfTextBlock(
                                            id = "p0_b0",
                                            pageIndex = 0,
                                            x = 36f,
                                            y = 48f,
                                            width = 400f,
                                            height = 20f,
                                            text = "Reflowable body text on page one.",
                                            fontName = "Helvetica",
                                            fontSize = 12f,
                                            lineCount = 1,
                                        ),
                                    )
                                } else {
                                    emptyList()
                                },
                            )
                        },
                        onViewOriginalPage = { viewedOriginalPage = it },
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runCatching {
                    composeRule.onNodeWithTag("reflow_paragraph_0_0").assertIsDisplayed()
                    composeRule.onNodeWithTag("reflow_scanned_fallback_card_1").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }

            composeRule.onNodeWithText("Page 1").assertIsDisplayed()
            composeRule.onNodeWithText("Reflowable body text on page one.").assertIsDisplayed()
            composeRule.onNodeWithText("Page 2").assertIsDisplayed()
            composeRule.onNodeWithTag("reflow_view_original_button_1")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()
            assertEquals(1, viewedOriginalPage)
        } finally {
            session.close()
        }
    }

    // =========================================================================
    // Task 2: Multi-document tab strip with lightweight session cache
    // =========================================================================

    @Test
    fun multiDocTabs_openSwitchClose_keepsSingleSessionAndPreservesDirtyState() {
        val store = DocumentStore(app)
        val docA = importDoc(store, "tab_a.pdf", pages = 2)
        val docB = importDoc(store, "tab_b.pdf", pages = 2)
        val backend = CountingFakePdfBackend()
        val vm = createTestViewModel(backend)
        vm.setAutoSaveEnabled(false)

        vm.openEditor(docA, EditorMode.Annotate)
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading }
        assertEquals(1, vm.openTabs.value.size)
        assertEquals(1, backend.liveSessions.get())

        vm.addNoteAnnotation(
            PdfNoteAnnotation(
                id = "tab-a-note",
                pageIndex = 0,
                x = 72f,
                y = 100f,
                contents = "Unsaved edit in tab A",
            ),
        )
        waitUntil { vm.editor.value.dirty && vm.editor.value.noteAnnotations.any { it.id == "tab-a-note" } }
        // Wait for mutate()'s async old-session teardown to settle before measuring tab-switch concurrency
        waitUntil { backend.liveSessions.get() == 1 }
        backend.maxConcurrentSessions.set(1)

        // Open docB: docA should be parked with dirty=true and its native session closed
        vm.openEditor(docB, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == docB.id && !vm.editor.value.isLoading }
        assertEquals(2, vm.openTabs.value.size)
        assertEquals(1, backend.liveSessions.get())
        assertEquals(1, backend.maxConcurrentSessions.get())
        assertTrue(vm.openTabs.value.first { it.docId == docA.id }.dirty)

        // Switch back to docA: unsaved note and dirty flag must be hydrated
        vm.switchToTab(docA.id)
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading }
        assertEquals(1, backend.liveSessions.get())
        assertEquals(1, backend.maxConcurrentSessions.get())
        assertTrue(vm.editor.value.dirty)
        waitUntil { vm.editor.value.noteAnnotations.any { it.contents == "Unsaved edit in tab A" } }

        // Close active tab docA -> should automatically switch to remaining tab docB
        assertTrue(runBlocking { vm.closeTabAwait(docA.id) })
        waitUntil { vm.editor.value.doc?.id == docB.id && !vm.editor.value.isLoading }
        assertEquals(1, vm.openTabs.value.size)
        assertEquals(docB.id, vm.openTabs.value.single().docId)
        assertEquals(1, backend.liveSessions.get())

        // Close last tab -> editor clears and liveSessions drops to 0
        assertTrue(runBlocking { vm.closeTabAwait(docB.id) })
        waitUntil { vm.editor.value.doc == null && vm.openTabs.value.isEmpty() }
        assertEquals(0, backend.liveSessions.get())
    }

    @Test
    fun multiDocTabs_capsAt8TabsAndEvictsOldestCleanTabLru() {
        val store = DocumentStore(app)
        val docs = (0 until 9).map { idx -> importDoc(store, "lru_doc_$idx.pdf", pages = 1) }
        val backend = CountingFakePdfBackend()
        val vm = createTestViewModel(backend)
        vm.setAutoSaveEnabled(false)

        // Open doc 0 and make it dirty so it must NOT be evicted ahead of older clean tabs
        vm.openEditor(docs[0], EditorMode.Annotate)
        waitUntil { vm.editor.value.doc?.id == docs[0].id && !vm.editor.value.isLoading }
        vm.addNoteAnnotation(
            PdfNoteAnnotation(
                id = "dirty-zero",
                pageIndex = 0,
                x = 50f,
                y = 60f,
                contents = "Keep doc 0 dirty",
            ),
        )
        waitUntil { vm.editor.value.dirty }
        waitUntil { backend.liveSessions.get() == 1 }
        backend.maxConcurrentSessions.set(1)

        // Open docs 1..7 (all clean) -> total 8 tabs
        for (i in 1..7) {
            vm.openEditor(docs[i], EditorMode.Read)
            waitUntil { vm.editor.value.doc?.id == docs[i].id && !vm.editor.value.isLoading }
        }
        assertEquals(8, vm.openTabs.value.size)

        // Opening 9th doc must evict oldest clean tab (docs[1]), preserving dirty docs[0]
        vm.openEditor(docs[8], EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == docs[8].id && !vm.editor.value.isLoading }

        val openIds = vm.openTabs.value.map { it.docId }.toSet()
        assertEquals(8, openIds.size)
        assertTrue("Dirty doc 0 should be retained", docs[0].id in openIds)
        assertFalse("Oldest clean doc 1 should be evicted", docs[1].id in openIds)
        assertTrue("Newly opened doc 8 should be present", docs[8].id in openIds)
        assertEquals(1, backend.maxConcurrentSessions.get())
    }

    @Test
    fun multiDocTabs_isolatesPerDocumentUndoJournals() {
        val store = DocumentStore(app)
        val docA = importDoc(store, "undo_a.pdf", pages = 1)
        val docB = importDoc(store, "undo_b.pdf", pages = 1)
        val vm = createTestViewModel()
        vm.setAutoSaveEnabled(false)

        vm.openEditor(docA, EditorMode.Annotate)
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading }
        vm.addNoteAnnotation(PdfNoteAnnotation("a1", 0, 50f, 50f, "Note A1"))
        waitUntil { vm.editor.value.noteAnnotations.any { it.contents == "Note A1" } }
        vm.addNoteAnnotation(PdfNoteAnnotation("a2", 0, 80f, 80f, "Note A2"))
        waitUntil { vm.editor.value.noteAnnotations.any { it.contents == "Note A2" } }

        // Switch to docB and add its own note
        vm.openEditor(docB, EditorMode.Annotate)
        waitUntil { vm.editor.value.doc?.id == docB.id && !vm.editor.value.isLoading }
        assertFalse(vm.editor.value.canUndo)
        vm.addNoteAnnotation(PdfNoteAnnotation("b1", 0, 60f, 60f, "Note B1"))
        waitUntil { vm.editor.value.noteAnnotations.any { it.contents == "Note B1" } && vm.editor.value.canUndo }

        // Switch back to docA: undo should remove A2 while keeping A1, and redo restores A2
        vm.switchToTab(docA.id)
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading }
        assertTrue(vm.editor.value.canUndo)
        vm.undo()
        waitUntil {
            vm.editor.value.noteAnnotations.none { it.contents == "Note A2" } &&
                vm.editor.value.noteAnnotations.any { it.contents == "Note A1" }
        }
        assertTrue(vm.editor.value.canRedo)
        vm.redo()
        waitUntil { vm.editor.value.noteAnnotations.any { it.contents == "Note A2" } }

        // Switch back to docB: docB's note and undo history are unaffected
        vm.switchToTab(docB.id)
        waitUntil { vm.editor.value.doc?.id == docB.id && !vm.editor.value.isLoading }
        assertTrue(vm.editor.value.noteAnnotations.any { it.contents == "Note B1" })
        assertTrue(vm.editor.value.canUndo)
        vm.undo()
        waitUntil { vm.editor.value.noteAnnotations.none { it.contents == "Note B1" } }
    }

    @Test
    fun multiDocTabs_restoresCachedViewportZoomAndHorizontalScroll() {
        val store = DocumentStore(app)
        val docA = importDoc(store, "viewport_a.pdf", pages = 3)
        val docB = importDoc(store, "viewport_b.pdf", pages = 2)
        val vm = createTestViewModel()
        vm.setAutoSaveEnabled(false)

        vm.openEditor(docA, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading }
        vm.updateActiveTabViewportState(
            docId = docA.id,
            currentPage = 2,
            scrollOffset = 140,
            zoom = 2.25f,
            horizontalScroll = 96,
        )

        vm.openEditor(docB, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == docB.id && !vm.editor.value.isLoading }

        vm.switchToTab(docA.id)
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading }

        assertEquals(2, vm.editor.value.initialPage)
        assertEquals(140, vm.editor.value.restoredScrollOffset)
        assertEquals(2.25f, vm.editor.value.restoredZoom, 0.01f)
        assertEquals(96, vm.editor.value.restoredHorizontalScroll)

        // Also verify PdfViewportController.restoreViewportState applies clamped zoom
        var controllerRef: com.mattar.app.features.viewer.viewport.PdfViewportController? = null
        composeRule.setContent {
            controllerRef = rememberPdfViewportController(
                sessionProvider = { null },
                pageCountProvider = { 3 },
            )
        }
        composeRule.waitForIdle()
        val controller = requireNotNull(controllerRef)
        controller.restoreViewportState(zoom = 2.25f, horizontalScrollPx = 96)
        composeRule.waitForIdle()
        assertEquals(2.25f, controller.zoomState.value, 0.01f)
    }

    @Test
    fun documentTabStrip_hiddenForSingleTabAndVisibleWithControlsForTwoOrMoreTabs() {
        val now = System.currentTimeMillis()
        val fileA = tempFolder.newFile("alpha.pdf")
        val fileB = tempFolder.newFile("beta.pdf")
        val docA = PdfDocument(
            id = "doc-a",
            name = "Alpha.pdf",
            filePath = fileA.absolutePath,
            sizeBytes = 1024L,
            pageCount = 2,
            addedAt = now,
            modifiedAt = now,
        )
        val docB = PdfDocument(
            id = "doc-b",
            name = "Beta.pdf",
            filePath = fileB.absolutePath,
            sizeBytes = 2048L,
            pageCount = 3,
            addedAt = now,
            modifiedAt = now,
        )

        var tabs by mutableStateOf(listOf(DocumentTabSnapshot(docId = docA.id, doc = docA)))
        var selectedId: String? = null
        var closedId: String? = null
        var addClicks = 0

        composeRule.setContent {
            MattarTheme {
                DocumentTabStrip(
                    tabs = tabs,
                    activeDocId = docA.id,
                    activeTabDirty = true,
                    onSelectTab = { selectedId = it },
                    onCloseTab = { closedId = it },
                    onAddTab = { addClicks++ },
                )
            }
        }

        // Hidden when fewer than 2 tabs are open
        composeRule.onNodeWithTag("viewer_document_tab_strip").assertDoesNotExist()

        // Visible when >= 2 tabs are open
        tabs = listOf(
            DocumentTabSnapshot(docId = docA.id, doc = docA, dirty = true),
            DocumentTabSnapshot(docId = docB.id, doc = docB, dirty = false),
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("viewer_document_tab_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("viewer_tab_doc-a").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("viewer_tab_dirty_doc-a", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("viewer_tab_doc-b").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("viewer_tab_close_doc-b")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("viewer_tab_add_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals("doc-b", selectedId)
        assertEquals("doc-b", closedId)
        assertEquals(1, addClicks)
    }
}
