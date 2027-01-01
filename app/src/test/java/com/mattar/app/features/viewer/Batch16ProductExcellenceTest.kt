package com.mattar.app.features.viewer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.PdfImportResult
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.DocumentTabSnapshot
import com.mattar.app.features.viewer.viewport.PdfViewportControllerImpl
import com.mattar.app.features.viewer.viewport.ReflowPdfPageViewport
import com.mattar.app.features.viewer.viewport.rememberPdfViewportController
import com.mattar.app.model.EditorMode
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.ReflowLineSpacing
import com.mattar.app.model.ShapeType
import com.mattar.app.model.StampType
import com.mattar.app.model.TextMarkupType
import com.mattar.app.pdf.EditorMetadataLoader
import com.mattar.app.pdf.PdfBoxContentEngine
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDecryptResult
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.mattar.app.pdf.PdfPasswordHelper
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class Batch16ProductExcellenceTest {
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

    private class FakePdfBackend : PdfNativeBackend {
        override fun openDocument(file: File): PdfNativeDocument {
            if (!file.exists()) {
                throw java.io.FileNotFoundException("Missing test PDF: ${file.absolutePath}")
            }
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

                override fun close() = Unit
            }
        }

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument {
            throw UnsupportedOperationException("Not used in test")
        }
    }

    private fun createTestViewModel(backend: FakePdfBackend = FakePdfBackend()): AppViewModel {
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

    private fun importDoc(store: DocumentStore, file: File): PdfDocument {
        val result = runBlocking { store.importFromUriDetailed(Uri.fromFile(file)) }
        return (result as PdfImportResult.Success).document
    }

    private fun importNewDoc(store: DocumentStore, name: String, pages: Int = 2): PdfDocument =
        importDoc(store, createPdf(name, pages))

    private fun waitUntil(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    // -------------------------------------------------------------------------
    // Task 1: Auto-save does not block editing with modal busy overlay
    // -------------------------------------------------------------------------

    @Test
    fun autoSave_silentDoesNotSetGlobalBusyOverlay_andPersistsChanges() {
        val store = DocumentStore(app)
        val doc = importNewDoc(store, "autosave_nonblocking.pdf", pages = 1)
        val vm = createTestViewModel()
        vm.setAutoSaveEnabled(false)

        vm.openEditor(doc, EditorMode.Annotate)
        waitUntil { vm.editor.value.doc?.id == doc.id && !vm.editor.value.isLoading }

        vm.addNoteAnnotation(
            PdfNoteAnnotation(
                id = "note-autosave-1",
                pageIndex = 0,
                x = 64f,
                y = 96f,
                contents = "Silent auto-save note",
            ),
        )
        waitUntil { vm.editor.value.dirty }

        val observedBusyValues = CopyOnWriteArrayList<Boolean>()
        val collectorJob = Job()
        val collectorScope = CoroutineScope(Dispatchers.Unconfined + collectorJob)
        vm.busy.onEach { observedBusyValues.add(it) }.launchIn(collectorScope)

        try {
            val saved = runBlocking { vm.saveEditorAwait(silent = true) }
            assertTrue("Silent save should succeed", saved)
            waitUntil { !vm.editor.value.dirty && !vm.editor.value.isAutoSaving }
        } finally {
            collectorJob.cancel()
        }

        assertTrue(
            "Silent auto-save must never emit busy=true, saw=$observedBusyValues",
            observedBusyValues.none { it },
        )
        assertFalse(vm.busy.value)
        assertFalse(vm.editor.value.isAutoSaving)

        val persistedNotes = PdfBoxMemory.withDocument(File(doc.filePath), emptyList()) { pd ->
            pdfOps.extractNoteAnnotations(pd)
        }
        assertTrue(persistedNotes.any { it.contents == "Silent auto-save note" })
    }

    @Test
    fun autoSave_encryptedDocument_reencryptsAndCleansTempFiles() {
        val store = DocumentStore(app)
        val raw = createPdf("encrypted_source.pdf", pages = 1)
        val encrypted = tempFolder.newFile("encrypted_doc.pdf")
        assertTrue(
            pdfOps.protectDocument(
                file = raw,
                outputFile = encrypted,
                config = EncryptionConfig(userPassword = "secret", ownerPassword = "secret"),
            ),
        )
        val doc = importDoc(store, encrypted)
        val vm = createTestViewModel()
        vm.setAutoSaveEnabled(false)

        vm.openEditor(doc, EditorMode.Annotate)
        waitUntil { vm.editor.value.requiresPassword && vm.editor.value.doc?.id == doc.id }

        vm.unlockEditorDocument("secret")
        waitUntil { !vm.editor.value.requiresPassword && !vm.editor.value.isLoading && vm.editor.value.session != null }

        vm.addNoteAnnotation(
            PdfNoteAnnotation(
                id = "enc-note-1",
                pageIndex = 0,
                x = 72f,
                y = 72f,
                contents = "Encrypted auto-save note",
            ),
        )
        waitUntil { vm.editor.value.dirty }

        val saved = runBlocking { vm.saveEditorAwait(silent = true) }
        assertTrue("Encrypted silent save should succeed", saved)
        waitUntil { !vm.editor.value.dirty && !vm.editor.value.isAutoSaving }

        val targetDir = File(doc.filePath).parentFile
        val leftoverReencInTarget = targetDir?.listFiles { f -> f.name.startsWith("reenc_") }.orEmpty()
        val leftoverReencInCache = app.cacheDir.listFiles { f -> f.name.startsWith("reenc_") }.orEmpty()
        assertTrue("No leftover reenc_ temp files in target dir", leftoverReencInTarget.isEmpty())
        assertTrue("No leftover reenc_ temp files in cache dir", leftoverReencInCache.isEmpty())

        // Verify persisted file is still encrypted and readable with the password
        val unlockedCheck = tempFolder.newFile("unlocked_verify.pdf")
        assertTrue(PdfPasswordHelper.decryptToFile(File(doc.filePath), unlockedCheck, "secret") is PdfDecryptResult.Success)
        val savedNotes = PdfBoxMemory.withDocument(unlockedCheck, emptyList()) { pd ->
            pdfOps.extractNoteAnnotations(pd)
        }
        assertTrue(savedNotes.any { it.contents == "Encrypted auto-save note" })
    }

    // -------------------------------------------------------------------------
    // Task 2: Tab switch preserves page 1 (page 0, offset 0) reading position
    // -------------------------------------------------------------------------

    @Test
    fun viewportController_suspendRestoreAndScroll_appliesPageZeroAndHorizontalPagerJump() = runBlocking {
        val job = Job()
        val scope = CoroutineScope(Dispatchers.Unconfined + job)
        val listState = LazyListState(firstVisibleItemIndex = 3, firstVisibleItemScrollOffset = 250)
        val hScroll = ScrollState(0)
        val controller = PdfViewportControllerImpl(
            listState = listState,
            horizontalScrollState = hScroll,
            sessionProvider = { null },
            pageCountProvider = { 5 },
            scope = scope,
        )
        var jumpedHorizontalPage: Int? = null
        controller.horizontalPagerActive = true
        controller.pagerJumpSuspendHandler = { page, _ -> jumpedHorizontalPage = page }

        try {
            controller.restoreViewportStateSuspend(zoom = 1.0f, horizontalScrollPx = 0)
            controller.scrollToPositionSuspend(pageIndex = 0, scrollOffsetPx = 0)

            assertEquals(1.0f, controller.zoomState.value, 0.001f)
            assertEquals(0, jumpedHorizontalPage)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun multiDocTabs_switchingFromScrolledTabToPageOneTab_preservesPageOnePosition() {
        val store = DocumentStore(app)
        val docA = importNewDoc(store, "tab_scrolled_a.pdf", pages = 5)
        val docB = importNewDoc(store, "tab_page_one_b.pdf", pages = 5)
        val vm = createTestViewModel()
        vm.setAutoSaveEnabled(false)

        // Open Tab A and scroll to page 3, offset 180
        vm.openEditor(docA, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading }
        vm.updateActiveTabViewportState(
            docId = docA.id,
            currentPage = 3,
            scrollOffset = 180,
            zoom = 1.5f,
            horizontalScroll = 40,
        )

        // Open Tab B parked on page 1 (index 0, offset 0)
        vm.openEditor(docB, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == docB.id && !vm.editor.value.isLoading }
        assertEquals(0, vm.editor.value.initialPage)
        assertEquals(0, vm.editor.value.restoredScrollOffset)

        // Switch back to Tab A -> restores page 3, offset 180
        vm.switchToTab(docA.id)
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading }
        assertEquals(3, vm.editor.value.initialPage)
        assertEquals(180, vm.editor.value.restoredScrollOffset)
        assertEquals(1.5f, vm.editor.value.restoredZoom, 0.01f)

        // Switch back to Tab B -> must still be page 0, offset 0, zoom 1f
        vm.switchToTab(docB.id)
        waitUntil { vm.editor.value.doc?.id == docB.id && !vm.editor.value.isLoading }
        assertEquals(0, vm.editor.value.initialPage)
        assertEquals(0, vm.editor.value.restoredScrollOffset)
        assertEquals(1f, vm.editor.value.restoredZoom, 0.01f)
    }

    // -------------------------------------------------------------------------
    // Task 3: Comments sheet hydrates on-demand in Read mode & filtered export
    // -------------------------------------------------------------------------

    @Test
    fun editorMetadataLoader_loadAnnotations_extractsAllFiveDomainsInSinglePass() {
        val file = createPdf("annotations_all_domains.pdf", pages = 2)
        assertTrue(
            pdfOps.addNoteAnnotation(
                file,
                PdfNoteAnnotation(id = "n1", pageIndex = 0, x = 50f, y = 50f, contents = "Review note"),
            ),
        )
        assertTrue(
            pdfOps.addHighlight(
                file,
                PdfHighlightAnnotation(
                    id = "m1",
                    pageIndex = 0,
                    x = 40f,
                    y = 100f,
                    width = 120f,
                    height = 20f,
                    color = 0xFFFFEB3B.toInt(),
                ),
            ),
        )
        assertTrue(
            pdfOps.addInkAnnotation(
                file,
                PdfInkAnnotation(
                    id = "i1",
                    pageIndex = 0,
                    paths = listOf(
                        InkPath(
                            points = listOf(InkPoint(30f, 200f), InkPoint(90f, 220f)),
                            color = 0xFF1D4ED8.toInt(),
                            strokeWidth = 3f,
                            isHighlighter = false,
                            opacity = 1f,
                        ),
                    ),
                ),
            ),
        )
        assertTrue(
            pdfOps.addShapeAnnotation(
                file,
                PdfShapeAnnotation(
                    id = "s1",
                    pageIndex = 1,
                    type = ShapeType.Rectangle,
                    x = 60f,
                    y = 140f,
                    width = 100f,
                    height = 50f,
                    strokeColor = 0xFFDC2626.toInt(),
                    fillColor = null,
                    strokeWidth = 2f,
                ),
            ),
        )
        assertTrue(
            pdfOps.addStampAnnotation(
                file,
                PdfStampAnnotation(
                    id = "st1",
                    pageIndex = 1,
                    x = 200f,
                    y = 100f,
                    width = 120f,
                    height = 40f,
                    stampType = StampType.APPROVED,
                    customText = null,
                ),
            ),
        )

        val loader = EditorMetadataLoader(PdfBoxContentEngine(app), pdfOps)
        val snapshot = loader.loadAnnotations(file)

        assertTrue(snapshot.noteAnnotations.any { it.contents == "Review note" })
        assertTrue(snapshot.markupAnnotations.isNotEmpty())
        assertTrue(snapshot.inkAnnotations.isNotEmpty())
        assertTrue(snapshot.shapeAnnotations.isNotEmpty())
        assertTrue(snapshot.stampAnnotations.isNotEmpty())
    }

    @Test
    fun readMode_ensureAnnotationsLoaded_hydratesCommentsOnDemandForLargePdf() {
        val store = DocumentStore(app)
        val file = createPdf("read_mode_comments_large.pdf", pages = 5)
        assertTrue(
            pdfOps.addNoteAnnotation(
                file,
                PdfNoteAnnotation(id = "lazy-note-1", pageIndex = 2, x = 80f, y = 120f, contents = "Read-mode note"),
            ),
        )
        val doc = importDoc(store, file)
        val vm = createTestViewModel()
        vm.setAutoSaveEnabled(false)

        vm.openEditor(doc, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == doc.id && !vm.editor.value.isLoading }

        // Large PDF (> 3 pages) in Read mode defers full editor hydration
        assertFalse(vm.editor.value.isEditorHydrated)
        assertFalse(vm.editor.value.areAnnotationsHydrated)

        vm.ensureAnnotationsLoaded()
        waitUntil { vm.editor.value.areAnnotationsHydrated && !vm.editor.value.isAnnotationsLoading }

        assertTrue(
            "Expected lazy-loaded note in Read mode",
            vm.editor.value.noteAnnotations.any { it.contents == "Read-mode note" },
        )
    }

    @Test
    fun commentsSheet_showsLoadingIndicator_andExportsOnlyFilteredEntries() {
        val note = PdfNoteAnnotation(id = "n1", pageIndex = 0, x = 40f, y = 40f, contents = "Alpha note")
        val markup = PdfTextMarkupAnnotation(
            id = "m1",
            pageIndex = 1,
            type = TextMarkupType.HIGHLIGHT,
            x = 10f,
            y = 10f,
            width = 90f,
            height = 20f,
            color = 0xFFFFEB3B.toInt(),
            contents = "Beta highlight",
        )
        var isLoading by mutableStateOf(true)
        var notes by mutableStateOf<List<PdfNoteAnnotation>>(emptyList())
        var markups by mutableStateOf<List<PdfTextMarkupAnnotation>>(emptyList())
        var exportedText: String? = null

        composeRule.setContent {
            MattarTheme {
                CommentsSheet(
                    notes = notes,
                    markups = markups,
                    onJumpToNote = {},
                    onJumpToMarkup = {},
                    onDeleteNote = {},
                    onDeleteMarkup = {},
                    onDismiss = {},
                    documentName = "Contract.pdf",
                    isLoading = isLoading,
                    onExportAnnotations = { _, content -> exportedText = content },
                )
            }
        }

        // Loading state displayed, empty state & export button hidden
        composeRule.onNodeWithTag("comments_loading_state").assertIsDisplayed()
        composeRule.onNodeWithTag("comments_export_button").assertDoesNotExist()

        // Hydrated state with note + markup
        isLoading = false
        notes = listOf(note)
        markups = listOf(markup)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("comments_loading_state").assertDoesNotExist()
        composeRule.onNodeWithTag("comments_export_button").assertIsDisplayed()

        // Filter search to a query with zero matches -> export button must hide
        composeRule.onNodeWithTag("comments_search_field").performTextInput("NoMatchAtAll")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("comments_export_button").assertDoesNotExist()

        // Clear search and filter to "Alpha" (matches only the note) -> export includes only note
        composeRule.onNodeWithTag("comments_search_clear").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("comments_search_field").performTextInput("Alpha")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("comments_export_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("comments_export_markdown").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val result = requireNotNull(exportedText)
        assertTrue("Filtered export should include Alpha note", result.contains("Alpha note"))
        assertFalse("Filtered export must exclude non-matching Beta highlight", result.contains("Beta highlight"))
    }

    // -------------------------------------------------------------------------
    // Task 4: Multi-tab durability, cancel-pending-open, trash/rename sync, tab auto-scroll
    // -------------------------------------------------------------------------

    @Test
    fun multiDocTabs_passwordPromptAndOpenError_preserveTabsAndCancelRestoresPreviousTab() {
        val store = DocumentStore(app)
        val docA = importNewDoc(store, "tab_keep_a.pdf", pages = 2)
        val rawEnc = createPdf("tab_enc_raw.pdf", pages = 1)
        val encFile = tempFolder.newFile("tab_enc.pdf")
        assertTrue(
            pdfOps.protectDocument(
                file = rawEnc,
                outputFile = encFile,
                config = EncryptionConfig(userPassword = "pw", ownerPassword = "pw"),
            ),
        )
        val encDoc = importDoc(store, encFile)
        val vm = createTestViewModel()
        vm.setAutoSaveEnabled(false)

        // Open Tab A
        vm.openEditor(docA, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading }

        // Open encrypted doc -> password prompt appears, openTabs must still include Tab A
        vm.openEditor(encDoc, EditorMode.Read)
        waitUntil { vm.editor.value.requiresPassword && vm.editor.value.doc?.id == encDoc.id }
        assertTrue("Existing tab A must be preserved during password prompt", vm.openTabs.value.any { it.docId == docA.id })

        // Cancel password prompt -> restores Tab A
        assertTrue(vm.cancelPendingOpenAndRestoreTab())
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading && !vm.editor.value.requiresPassword }

        // Open a missing file -> error appears, openTabs still contains Tab A
        val missingDoc = docA.copy(
            id = "missing-doc-id",
            name = "Missing.pdf",
            filePath = File(tempFolder.root, "does_not_exist.pdf").absolutePath,
        )
        vm.openEditor(missingDoc, EditorMode.Read)
        waitUntil { vm.editor.value.error != null }
        assertTrue("Existing tab A must be preserved on open error", vm.openTabs.value.any { it.docId == docA.id })

        // Cancel open error -> restores Tab A
        assertTrue(vm.cancelPendingOpenAndRestoreTab())
        waitUntil { vm.editor.value.doc?.id == docA.id && vm.editor.value.error == null }

        // Close Tab A -> when no parked tabs remain, cancelPendingOpenAndRestoreTab returns false
        assertTrue(runBlocking { vm.closeTabAwait(docA.id) })
        waitUntil { vm.openTabs.value.isEmpty() && vm.editor.value.doc == null }
        assertFalse(vm.cancelPendingOpenAndRestoreTab())
    }

    @Test
    fun multiDocTabs_trashDeleteAndRename_syncOpenTabsAndActiveEditor() {
        val store = DocumentStore(app)
        val docA = importNewDoc(store, "sync_a.pdf", pages = 1)
        val docB = importNewDoc(store, "sync_b.pdf", pages = 1)
        val docC = importNewDoc(store, "sync_c.pdf", pages = 1)
        val vm = createTestViewModel()
        vm.setAutoSaveEnabled(false)

        vm.openEditor(docA, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading }
        vm.openEditor(docB, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == docB.id && !vm.editor.value.isLoading }

        // Rename parked Tab A -> tab snapshot name updates
        vm.renameDocument(docA, "Renamed Alpha.pdf")
        waitUntil { vm.openTabs.value.any { it.docId == docA.id && it.doc.name == "Renamed Alpha.pdf" } }

        // Trash parked Tab A -> removed from openTabs while active Tab B remains open
        vm.moveToTrash(docA)
        waitUntil { vm.openTabs.value.none { it.docId == docA.id } }
        assertEquals(docB.id, vm.editor.value.doc?.id)

        // Open Tab C as active, then trash active Tab C -> switches cleanly to Tab B
        vm.openEditor(docC, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == docC.id && !vm.editor.value.isLoading }
        vm.moveToTrash(docC)
        waitUntil { vm.openTabs.value.none { it.docId == docC.id } && vm.editor.value.doc?.id == docB.id }

        // Permanently delete last remaining Tab B -> openTabs becomes empty and editor closes
        vm.permanentlyDeleteDocument(docB)
        waitUntil { vm.openTabs.value.isEmpty() && vm.editor.value.doc == null }
    }

    @Test
    fun documentTabStrip_autoScrollsActiveTabIntoView() {
        val now = System.currentTimeMillis()
        val tabs = (0 until 8).map { idx ->
            val file = tempFolder.newFile("strip_doc_$idx.pdf")
            val doc = PdfDocument(
                id = "doc-$idx",
                name = "Document Number $idx.pdf",
                filePath = file.absolutePath,
                sizeBytes = 1024L,
                pageCount = 1,
                addedAt = now,
                modifiedAt = now,
            )
            DocumentTabSnapshot(docId = doc.id, doc = doc)
        }

        var activeId by mutableStateOf("doc-0")
        composeRule.setContent {
            CompositionLocalProvider(LocalReducedMotion provides true) {
                MattarTheme {
                    DocumentTabStrip(
                        tabs = tabs,
                        activeDocId = activeId,
                        activeTabDirty = false,
                        onSelectTab = { activeId = it },
                        onCloseTab = {},
                        onAddTab = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("viewer_tab_doc-0").assertIsDisplayed()

        // Activate the 8th tab -> tab strip must auto-scroll it into view
        activeId = "doc-7"
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("viewer_tab_doc-7").assertIsDisplayed()
    }

    // -------------------------------------------------------------------------
    // Task 5: Reflow chrome tap toggle & distinct error state with Retry
    // -------------------------------------------------------------------------

    @Test
    fun reflowMode_loadReflowTextBlocksForPage_returnsFailureOnInvalidPageOrMissingBackend() = runBlocking {
        val store = DocumentStore(app)
        val doc = importNewDoc(store, "reflow_fail_test.pdf", pages = 1)
        val vm = createTestViewModel()
        vm.openEditor(doc, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == doc.id && !vm.editor.value.isLoading }

        // Out-of-bounds page index returns Result.failure
        val oobResult = vm.loadReflowTextBlocksForPage(99)
        assertTrue("Out-of-bounds page should fail", oobResult.isFailure)

        // Valid page index with null rustBackend returns Result.failure (not empty success),
        // even when host libmattar_ffi.so is available in CI.
        vm.disableRustBackendForTest = true
        val noBackendResult = vm.loadReflowTextBlocksForPage(0)
        assertTrue("Missing rustBackend should fail rather than mislabeling as image-only", noBackendResult.isFailure)
    }

    @Test
    fun reflowViewport_failedExtraction_showsErrorCard_doesNotCacheFailure_andRecoversOnRetry() {
        val pdfFile = createPdf("reflow_retry.pdf", pages = 1)
        val session = PdfDocumentSession(file = pdfFile, backend = FakePdfBackend(), textBackend = null)
        val attempts = AtomicInteger(0)
        var viewOriginalPage: Int? = null
        var tappedPage: Int? = null

        try {
            composeRule.setContent {
                MattarTheme {
                    val controller = rememberPdfViewportController(
                        sessionProvider = { session },
                        pageCountProvider = { 1 },
                    )
                    ReflowPdfPageViewport(
                        session = session,
                        pageCount = 1,
                        version = 1,
                        controller = controller,
                        pageColorTheme = PdfPageColorTheme.SEPIA,
                        reflowFontSizeSp = 17f,
                        reflowLineSpacing = ReflowLineSpacing.COMFORTABLE,
                        contentPadding = PaddingValues(),
                        onLoadReflowPageBlocks = { pageIndex ->
                            val attempt = attempts.incrementAndGet()
                            if (attempt == 1) {
                                Result.failure(IllegalStateException("Simulated extraction error"))
                            } else {
                                Result.success(
                                    listOf(
                                        PdfTextBlock(
                                            id = "b0",
                                            pageIndex = pageIndex,
                                            x = 72f,
                                            y = 100f,
                                            width = 428f,
                                            height = 20f,
                                            text = "Recovered reflow paragraph.",
                                            fontName = "Helvetica",
                                            fontSize = 12f,
                                            lineCount = 1,
                                        ),
                                    ),
                                )
                            }
                        },
                        onViewOriginalPage = { viewOriginalPage = it },
                        onPageTap = { tappedPage = it },
                    )
                }
            }

            composeRule.waitForIdle()
            // First attempt fails -> error card shown, NOT image-only fallback
            composeRule.onNodeWithTag("reflow_error_card_0").assertIsDisplayed()
            composeRule.onNodeWithTag("reflow_image_only_0").assertDoesNotExist()
            assertEquals(1, attempts.get())

            // View original page button on error card works
            composeRule.onNodeWithTag("reflow_error_view_original_button_0").performClick()
            composeRule.waitForIdle()
            assertEquals(0, viewOriginalPage)

            // Retry button re-triggers extraction (proving failure was not cached) and recovers to Ready state
            composeRule.onNodeWithTag("reflow_retry_button_0").performClick()
            composeRule.waitForIdle()
            assertEquals(2, attempts.get())
            composeRule.onNodeWithTag("reflow_error_card_0").assertDoesNotExist()
            composeRule.onNodeWithText("Recovered reflow paragraph.", substring = true).assertIsDisplayed()

            // Tapping the reflow page invokes onPageTap (for Read-mode chrome toggle)
            composeRule.onNodeWithTag("reflow_page_0").performClick()
            composeRule.waitForIdle()
            assertEquals(0, tappedPage)
        } finally {
            session.close()
        }
    }
}
