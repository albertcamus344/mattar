package com.mattar.app.features.viewer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.PdfImportResult
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.viewer.viewport.PageGeometry
import com.mattar.app.features.viewer.viewport.PageOverlayHostScopeImpl
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.ShapeType
import com.mattar.app.model.StampType
import com.mattar.app.model.TextMarkupType
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class AutoSaveMarkupAndStylusEraserTest {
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

    private fun createTestViewModel(): AppViewModel {
        val vm = AppViewModel(app)
        val fakeBackend = FakePdfBackend()
        vm.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = fakeBackend, textBackend = null)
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

    private fun waitUntil(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        com.mattar.app.testing.awaitCondition(
            timeoutMs = timeoutMs,
            idleMainLooper = true,
            message = "Condition did not become true within ${timeoutMs}ms",
            predicate = predicate,
        )
    }

    // -------------------------------------------------------------------------
    // Auto-save switch flushing, lifecycle draft hook, and EditorTopBar UI
    // -------------------------------------------------------------------------

    @Test
    fun openEditorFlushesDirtyAutoSavedDocumentWhenSwitching() {
        val store = DocumentStore(app)
        val docA = runBlocking { (store.importFromUriDetailed(android.net.Uri.fromFile(createPdf("doc_a.pdf"))) as PdfImportResult.Success).document }
        val docB = runBlocking { (store.importFromUriDetailed(android.net.Uri.fromFile(createPdf("doc_b.pdf"))) as PdfImportResult.Success).document }

        val vm = createTestViewModel()
        vm.setAutoSaveEnabled(true)
        vm.autoSaveDebounceMs = 60_000L // Prevent debounce from saving before switch

        vm.openEditor(docA, EditorMode.Annotate)
        waitUntil { vm.editor.value.doc?.id == docA.id && !vm.editor.value.isLoading }

        vm.addNoteAnnotation(
            PdfNoteAnnotation(
                id = "switch-note-1",
                pageIndex = 0,
                x = 72f,
                y = 120f,
                contents = "Flushed on switch",
            ),
        )
        waitUntil { vm.editor.value.dirty && vm.editor.value.noteAnnotations.any { it.id == "switch-note-1" } }

        // Switching to docB must synchronously flush docA before closing it
        vm.openEditor(docB, EditorMode.Read)
        waitUntil { vm.editor.value.doc?.id == docB.id && !vm.editor.value.isLoading }

        val savedDocA = store.getDocument(docA.id)!!
        val persistedNotes = PDDocument.load(savedDocA.file).use { pdfOps.extractNoteAnnotations(it) }
        assertTrue(
            "Expected docA note to be persisted when switching to docB",
            persistedNotes.any { it.contents == "Flushed on switch" },
        )
    }

    @Test
    fun flushAutoSaveIfDirtyRunsDraftHookAndPersistsChanges() {
        val store = DocumentStore(app)
        val doc = runBlocking { (store.importFromUriDetailed(android.net.Uri.fromFile(createPdf("bg_flush.pdf"))) as PdfImportResult.Success).document }

        val vm = createTestViewModel()
        vm.setAutoSaveEnabled(true)
        vm.autoSaveDebounceMs = 60_000L

        vm.openEditor(doc, EditorMode.Annotate)
        waitUntil { vm.editor.value.doc?.id == doc.id && !vm.editor.value.isLoading }

        val hookCalled = AtomicBoolean(false)
        val hook: suspend () -> Boolean = {
            hookCalled.set(true)
            true
        }
        vm.registerDraftCommitHook(hook)
        vm.addNoteAnnotation(
            PdfNoteAnnotation(
                id = "bg-note-1",
                pageIndex = 0,
                x = 100f,
                y = 150f,
                contents = "Saved on stop",
            ),
        )
        waitUntil { vm.editor.value.dirty }

        val flushJob = vm.flushAutoSaveIfDirty()
        assertNotNull("Expected flushAutoSaveIfDirty() to launch a job when auto-save is enabled", flushJob)
        waitUntil { flushJob!!.isCompleted }

        assertTrue("Expected lifecycle draft-commit hook to be invoked", hookCalled.get())
        assertFalse("Expected dirty flag to be cleared after flush", vm.editor.value.dirty)
        assertTrue("Expected hasAutoSavedInSession to be true after flush", vm.editor.value.hasAutoSavedInSession)

        val persistedNotes = PDDocument.load(store.getDocument(doc.id)!!.file).use { pdfOps.extractNoteAnnotations(it) }
        assertTrue(persistedNotes.any { it.contents == "Saved on stop" })
        vm.unregisterDraftCommitHook(hook)
    }

    @Test
    fun editorTopBar_showsAutoSaveStatusAndOverflowToggle() {
        var autoSaveEnabled by mutableStateOf(true)
        var dirty by mutableStateOf(true)
        var isAutoSaving by mutableStateOf(true)
        var hasAutoSaved by mutableStateOf(false)
        var moreExpanded by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme {
                EditorTopBar(
                    title = "Report.pdf",
                    mode = EditorMode.Edit,
                    dirty = dirty,
                    isSaving = false,
                    isSourceLinked = false,
                    isSourceWritable = false,
                    canUndo = false,
                    canRedo = false,
                    moreExpanded = moreExpanded,
                    autoSaveEnabled = autoSaveEnabled,
                    isAutoSaving = isAutoSaving,
                    hasAutoSavedInSession = hasAutoSaved,
                    onToggleAutoSave = { autoSaveEnabled = it },
                    onBack = {},
                    onTitleClick = {},
                    onExitMode = {},
                    onSaveOnly = {},
                    onUndo = {},
                    onRedo = {},
                    onMoreClick = { moreExpanded = true },
                    onMoreDismiss = { moreExpanded = false },
                    onOutlineBookmarks = {},
                    onComments = {},
                    onViewSettings = {},
                    onSearchClick = {},
                    onExport = {},
                    onConvert = {},
                    onShare = {},
                    onPages = {},
                    onWatermark = {},
                    onProtect = {},
                    onMetadata = {},
                )
            }
        }

        // Actively auto-saving -> shows Saving…
        composeRule.onNodeWithTag("viewer_autosave_status").assertIsDisplayed()
        composeRule.onNodeWithText("Saving…").assertIsDisplayed()

        // Clean after auto-save -> shows Saved
        isAutoSaving = false
        dirty = false
        hasAutoSaved = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Saved").assertIsDisplayed()

        // Overflow menu contains Auto-save edits toggle
        composeRule.onNodeWithTag("viewer_more_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("viewer_menu_autosave_toggle").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertFalse("Toggling Auto-save edits should flip state to false", autoSaveEnabled)
    }

    // -------------------------------------------------------------------------
    // Markup notes, extended CommentsSheet search/filtering & export
    // -------------------------------------------------------------------------

    @Test
    fun updateTextMarkupContentsPreservesColorOpacityQuadPointsAndAppearance() {
        val pdf = createPdf("markup_note.pdf", pages = 1)
        val highlight = PdfHighlightAnnotation(
            id = "hl-1",
            pageIndex = 0,
            x = 72f,
            y = 100f,
            width = 160f,
            height = 18f,
            color = 0xFFFFEB3B.toInt(),
            opacity = 0.42f,
        )
        assertTrue(pdfOps.addHighlight(pdf, highlight))

        val beforeMarkups = PDDocument.load(pdf).use { pdfOps.extractTextMarkupAnnotations(it) }
        assertEquals(1, beforeMarkups.size)
        val markupId = beforeMarkups.first().id

        var beforeQuads: FloatArray? = null
        var beforeOpacity = 0f
        var hadAppearance = false
        PDDocument.load(pdf).use { doc ->
            val annot = doc.getPage(0).annotations.first() as PDAnnotationTextMarkup
            beforeQuads = annot.quadPoints?.copyOf()
            beforeOpacity = annot.constantOpacity
            hadAppearance = annot.appearance != null
        }

        assertTrue(pdfOps.updateTextMarkupContents(pdf, 0, markupId, "Key takeaway for review"))

        val afterMarkups = PDDocument.load(pdf).use { pdfOps.extractTextMarkupAnnotations(it) }
        assertEquals(1, afterMarkups.size)
        assertEquals("Key takeaway for review", afterMarkups.first().contents)
        assertEquals(beforeMarkups.first().color, afterMarkups.first().color)

        PDDocument.load(pdf).use { doc ->
            val annot = doc.getPage(0).annotations.first() as PDAnnotationTextMarkup
            assertArrayEquals(beforeQuads, annot.quadPoints, 0.001f)
            assertEquals(beforeOpacity, annot.constantOpacity, 0.001f)
            assertEquals(hadAppearance, annot.appearance != null)
        }
    }

    @Test
    fun formatAnnotationsExportGeneratesMarkdownAndPlainTextAcrossAllFiveTypes() {
        val note = PdfNoteAnnotation(id = "n1", pageIndex = 0, x = 50f, y = 50f, contents = "Check totals")
        val markup = PdfTextMarkupAnnotation(
            id = "m1",
            pageIndex = 0,
            type = TextMarkupType.HIGHLIGHT,
            x = 60f,
            y = 100f,
            width = 120f,
            height = 14f,
            color = Color.YELLOW,
            contents = "Important clause",
        )
        val ink = PdfInkAnnotation(
            id = "i1",
            pageIndex = 1,
            paths = listOf(InkPath(points = listOf(InkPoint(10f, 10f), InkPoint(40f, 40f)), color = Color.BLUE, strokeWidth = 3f)),
        )
        val shape = PdfShapeAnnotation(
            id = "s1",
            pageIndex = 1,
            type = ShapeType.Rectangle,
            x = 20f,
            y = 20f,
            width = 80f,
            height = 40f,
        )
        val stamp = PdfStampAnnotation(
            id = "st1",
            pageIndex = 1,
            x = 100f,
            y = 200f,
            width = 90f,
            height = 30f,
            stampType = StampType.APPROVED,
        )

        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        val md = formatAnnotationsExport(
            resources = resources,
            documentName = "Contract.pdf",
            notes = listOf(note),
            markups = listOf(markup),
            inks = listOf(ink),
            shapes = listOf(shape),
            stamps = listOf(stamp),
            format = AnnotationExportFormat.MARKDOWN,
        )
        assertTrue(md.contains("# Annotations: Contract.pdf"))
        assertTrue(md.contains("## Page 1"))
        assertTrue(md.contains("- **Sticky note:** Check totals"))
        assertTrue(md.contains("- **Highlight:** Important clause"))
        assertTrue(md.contains("## Page 2"))
        assertTrue(md.contains("- **Drawing:** 1 stroke"))
        assertTrue(md.contains("- **Shape:** Rectangle"))
        assertTrue(md.contains("- **Stamp:** APPROVED"))

        val txt = formatAnnotationsExport(
            resources = resources,
            documentName = "Contract.pdf",
            notes = listOf(note),
            markups = listOf(markup),
            inks = listOf(ink),
            shapes = listOf(shape),
            stamps = listOf(stamp),
            format = AnnotationExportFormat.PLAIN_TEXT,
        )
        assertTrue(txt.contains("Annotations - Contract.pdf"))
        assertTrue(txt.contains("Page 1"))
        assertTrue(txt.contains("[Sticky note] Check totals"))
        assertTrue(txt.contains("[Highlight] Important clause"))
        assertTrue(txt.contains("[Drawing] 1 stroke"))
        assertTrue(txt.contains("[Shape] Rectangle"))
        assertTrue(txt.contains("[Stamp] APPROVED"))
    }

    @Test
    fun commentsSheet_displaysAllFiveTypesFiltersBySearchEditsNoteAndExports() {
        var editedMarkup: PdfTextMarkupAnnotation? = null
        var exportedFormat: AnnotationExportFormat? = null
        var exportedContent: String? = null

        val note = PdfNoteAnnotation(id = "n1", pageIndex = 0, x = 50f, y = 50f, contents = "Budget review")
        val markup = PdfTextMarkupAnnotation(
            id = "m1",
            pageIndex = 0,
            type = TextMarkupType.HIGHLIGHT,
            x = 60f,
            y = 100f,
            width = 120f,
            height = 14f,
            color = Color.YELLOW,
            contents = "Quarterly revenue",
        )
        val ink = PdfInkAnnotation(
            id = "i1",
            pageIndex = 1,
            paths = listOf(InkPath(points = listOf(InkPoint(10f, 10f), InkPoint(40f, 40f)), color = Color.BLUE, strokeWidth = 3f)),
        )
        val shape = PdfShapeAnnotation(
            id = "s1",
            pageIndex = 1,
            type = ShapeType.Circle,
            x = 20f,
            y = 20f,
            width = 80f,
            height = 40f,
        )
        val stamp = PdfStampAnnotation(
            id = "st1",
            pageIndex = 2,
            x = 100f,
            y = 200f,
            width = 90f,
            height = 30f,
            stampType = StampType.CONFIDENTIAL,
        )

        composeRule.setContent {
            MattarTheme {
                CommentsSheet(
                    notes = listOf(note),
                    markups = listOf(markup),
                    inks = listOf(ink),
                    shapes = listOf(shape),
                    stamps = listOf(stamp),
                    documentName = "Q4.pdf",
                    onJumpToNote = {},
                    onJumpToMarkup = {},
                    onEditNote = {},
                    onEditMarkupNote = { editedMarkup = it },
                    onDeleteNote = {},
                    onDeleteMarkup = {},
                    onExportAnnotations = { fmt, text ->
                        exportedFormat = fmt
                        exportedContent = text
                    },
                    onDismiss = {},
                )
            }
        }

        // All 5 annotation types are present
        composeRule.onNodeWithText("Budget review").assertIsDisplayed()
        composeRule.onNodeWithText("Quarterly revenue").assertIsDisplayed()
        composeRule.onNodeWithText("Drawing").assertIsDisplayed()

        // Inline edit-note action on markup row
        composeRule.onNodeWithTag("comment_edit_markup_m1").performClick()
        assertEquals("m1", editedMarkup?.id)

        // Real-time search filters down to matching annotation
        composeRule.onNodeWithTag("comments_search_field").performTextInput("CONFIDENTIAL")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Stamp").assertIsDisplayed()
        composeRule.onNodeWithText("Budget review").assertDoesNotExist()

        // Export action opens format picker and emits Markdown
        composeRule.onNodeWithTag("comments_export_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("comments_export_markdown").performClick()
        composeRule.waitForIdle()
        assertEquals(AnnotationExportFormat.MARKDOWN, exportedFormat)
        assertTrue(exportedContent.orEmpty().contains("Q4.pdf"))
    }

    @Test
    fun editableTextMarkupOverlay_showsNoteActionInSelectionPill() {
        var noteTarget: PdfTextMarkupAnnotation? = null
        val markup = PdfTextMarkupAnnotation(
            id = "mk-1",
            pageIndex = 0,
            type = TextMarkupType.UNDERLINE,
            x = 40f,
            y = 120f,
            width = 140f,
            height = 16f,
            color = Color.BLUE,
        )
        val scope = PageOverlayHostScopeImpl(
            pageIndex = 0,
            pageWidthDp = 400.dp,
            pageHeightDp = 600.dp,
            scaleFactor = 1f,
            zoom = 1f,
            density = Density(1f),
            geometry = PageGeometry(pageIndex = 0, widthPt = 400f, heightPt = 600f),
        )

        composeRule.setContent {
            MattarTheme {
                Box(Modifier.fillMaxSize()) {
                    EditableTextMarkupOverlay(
                        markups = listOf(markup),
                        selectedMarkupId = "mk-1",
                        hostScope = scope,
                        pageWidthDp = 400.dp,
                        pageHeightDp = 600.dp,
                        onSelectMarkup = {},
                        onRecolorMarkup = { _, _ -> },
                        onEditMarkupNote = { noteTarget = it },
                        onDeleteMarkup = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("markup_action_note").assertIsDisplayed().performClick()
        assertEquals("mk-1", noteTarget?.id)
    }

    // -------------------------------------------------------------------------
    // Stylus palm rejection, stylus-only mode, whole-stroke ink eraser
    // -------------------------------------------------------------------------

    @Test
    fun stylusPalmRejectionAndStylusOnlyModeRules() {
        // When stylusOnlyMode is off, both Touch and Stylus can start strokes
        assertTrue(shouldStartInkStroke(PointerType.Touch, stylusOnlyMode = false))
        assertTrue(shouldStartInkStroke(PointerType.Stylus, stylusOnlyMode = false))

        // When stylusOnlyMode is on, finger Touch is ignored so viewport pans/zooms, while Stylus draws
        assertFalse(shouldStartInkStroke(PointerType.Touch, stylusOnlyMode = true))
        assertTrue(shouldStartInkStroke(PointerType.Stylus, stylusOnlyMode = true))

        // Palm rejection: secondary pointer does NOT cancel a stroke started by Stylus or Eraser
        assertFalse(shouldCancelInkStrokeOnMultiTouch(PointerType.Stylus, pressedCount = 2))
        assertFalse(shouldCancelInkStrokeOnMultiTouch(PointerType.Eraser, pressedCount = 2))

        // Two-finger pinch/pan cancellation is preserved when initial pointer is finger Touch
        assertTrue(shouldCancelInkStrokeOnMultiTouch(PointerType.Touch, pressedCount = 2))
        assertFalse(shouldCancelInkStrokeOnMultiTouch(PointerType.Touch, pressedCount = 1))
    }

    @Test
    fun wholeStrokeEraserHitTestingDetectsCrossedAndNearbyStrokes() {
        val strokeA = PdfInkAnnotation(
            id = "ink-a",
            pageIndex = 0,
            paths = listOf(
                InkPath(
                    points = listOf(InkPoint(20f, 50f), InkPoint(120f, 50f)),
                    color = Color.BLUE,
                    strokeWidth = 3f,
                ),
            ),
        )
        val strokeB = PdfInkAnnotation(
            id = "ink-b",
            pageIndex = 0,
            paths = listOf(
                InkPath(
                    points = listOf(InkPoint(20f, 90f), InkPoint(120f, 90f)),
                    color = Color.RED,
                    strokeWidth = 3f,
                ),
            ),
        )
        val strokeFar = PdfInkAnnotation(
            id = "ink-far",
            pageIndex = 0,
            paths = listOf(
                InkPath(
                    points = listOf(InkPoint(20f, 300f), InkPoint(120f, 300f)),
                    color = Color.BLACK,
                    strokeWidth = 3f,
                ),
            ),
        )

        // Vertical drag crossing both strokeA (y=50) and strokeB (y=90), missing strokeFar (y=300)
        val hit = findHitInkAnnotationIds(
            annotations = listOf(strokeA, strokeB, strokeFar),
            fromPt = Offset(60f, 30f),
            toPt = Offset(60f, 110f),
            radiusPt = 8f,
        )
        assertEquals(setOf("ink-a", "ink-b"), hit)
    }

    @Test
    fun deleteInkAnnotationsIsSingleAtomicUndoableTransaction() {
        val store = DocumentStore(app)
        val doc = runBlocking { (store.importFromUriDetailed(android.net.Uri.fromFile(createPdf("eraser_undo.pdf", pages = 1))) as PdfImportResult.Success).document }

        val vm = createTestViewModel()
        vm.openEditor(doc, EditorMode.Annotate)
        waitUntil { vm.editor.value.doc?.id == doc.id && !vm.editor.value.isLoading }

        val ink1 = PdfInkAnnotation(
            id = "e-ink-1",
            pageIndex = 0,
            paths = listOf(InkPath(listOf(InkPoint(10f, 20f), InkPoint(80f, 20f)), Color.BLUE, 3f)),
        )
        val ink2 = PdfInkAnnotation(
            id = "e-ink-2",
            pageIndex = 0,
            paths = listOf(InkPath(listOf(InkPoint(10f, 60f), InkPoint(80f, 60f)), Color.RED, 3f)),
        )
        val ink3 = PdfInkAnnotation(
            id = "e-ink-3",
            pageIndex = 0,
            paths = listOf(InkPath(listOf(InkPoint(10f, 140f), InkPoint(80f, 140f)), Color.GREEN, 3f)),
        )

        vm.addInkAnnotation(ink1)
        waitUntil { vm.editor.value.inkAnnotations.size == 1 }
        vm.addInkAnnotation(ink2)
        waitUntil { vm.editor.value.inkAnnotations.size == 2 }
        vm.addInkAnnotation(ink3)
        waitUntil { vm.editor.value.inkAnnotations.size == 3 }

        // Erase ink1 and ink2 in one atomic transaction
        vm.deleteInkAnnotations(0, setOf("e-ink-1", "e-ink-2"))
        waitUntil { vm.editor.value.inkAnnotations.size == 1 }
        assertEquals(listOf("e-ink-3"), vm.editor.value.inkAnnotations.map { it.id })

        // Single undo restores both erased strokes at once
        vm.undo()
        waitUntil { vm.editor.value.inkAnnotations.size == 3 }
        assertEquals(3, vm.editor.value.inkAnnotations.size)

        // Single redo removes both erased strokes again
        vm.redo()
        waitUntil { vm.editor.value.inkAnnotations.size == 1 }
        assertEquals(listOf("e-ink-3"), vm.editor.value.inkAnnotations.map { it.id })
    }

    @Test
    fun annotateToolStripAndStylePopover_exposeEraserAndStylusOnlyToggle() {
        var selectedTool by mutableStateOf(AnnotateTool.Pen)
        var stylusOnly by mutableStateOf(false)

        composeRule.setContent {
            MattarTheme {
                androidx.compose.foundation.layout.Column {
                    AnnotateStylePopover(
                        tool = selectedTool,
                        penColor = Color.BLUE,
                        penWidth = 3f,
                        penOpacity = 1f,
                        highlighterColor = Color.YELLOW,
                        highlighterWidth = 14f,
                        highlighterOpacity = 0.4f,
                        underlineColor = Color.BLUE,
                        strikeoutColor = Color.RED,
                        shapeColor = Color.BLUE,
                        shapeWidth = 2f,
                        shapeType = ShapeType.Rectangle,
                        onPenColor = {},
                        onPenWidth = {},
                        onPenOpacity = {},
                        onHighlighterColor = {},
                        onHighlighterWidth = {},
                        onHighlighterOpacity = {},
                        onUnderlineColor = {},
                        onStrikeoutColor = {},
                        onShapeColor = {},
                        onShapeWidth = {},
                        onShapeType = {},
                        stylusOnlyMode = stylusOnly,
                        onStylusOnlyModeChange = { stylusOnly = it },
                        onClose = {},
                    )
                    AnnotateToolStrip(
                        activeTool = selectedTool,
                        highlighterColor = Color.YELLOW,
                        penColor = Color.BLUE,
                        underlineColor = Color.BLUE,
                        strikeoutColor = Color.RED,
                        shapeColor = Color.BLUE,
                        onSelectTool = { tool, _ -> selectedTool = tool },
                    )
                }
            }
        }

        // Stylus only toggle is displayed for Pen and toggles state
        composeRule.onNodeWithTag("annotate_stylus_only_switch").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(stylusOnly)

        // Eraser tool is reachable in AnnotateToolStrip and selects AnnotateTool.Eraser
        composeRule.onNodeWithTag("tool_annotate_eraser").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(AnnotateTool.Eraser, selectedTool)
    }

    @Test
    fun deleteAnnotationsBatchRemovesMultipleTypesAcrossPagesInOnePass() {
        val pdfFile = createPdf("batch_clear.pdf", pages = 2)
        val ops = PdfDocumentOperations()

        val note0 = PdfNoteAnnotation(id = "n0", pageIndex = 0, x = 50f, y = 60f, contents = "Page 1 note")
        val noteKeep = PdfNoteAnnotation(id = "n1-keep", pageIndex = 1, x = 60f, y = 70f, contents = "Keep me")
        val highlight0 = PdfHighlightAnnotation(
            id = "m0",
            pageIndex = 0,
            x = 40f,
            y = 100f,
            width = 120f,
            height = 18f,
            color = Color.YELLOW,
        )
        val ink1 = PdfInkAnnotation(
            id = "i1",
            pageIndex = 1,
            paths = listOf(InkPath(listOf(InkPoint(10f, 20f), InkPoint(80f, 20f)), Color.BLUE, 3f)),
        )
        val shape0 = PdfShapeAnnotation(
            id = "sh0",
            pageIndex = 0,
            type = ShapeType.Rectangle,
            x = 20f,
            y = 200f,
            width = 80f,
            height = 40f,
        )
        val stamp1 = PdfStampAnnotation(
            id = "st1",
            pageIndex = 1,
            x = 100f,
            y = 180f,
            width = 90f,
            height = 30f,
            stampType = StampType.APPROVED,
        )
        val freeText1 = com.mattar.app.model.PdfFreeTextAnnotation(
            id = "ft1",
            pageIndex = 1,
            x = 40f,
            y = 260f,
            width = 140f,
            height = 32f,
            contents = "Callout",
        )

        assertTrue(ops.addNoteAnnotation(pdfFile, note0))
        assertTrue(ops.addNoteAnnotation(pdfFile, noteKeep))
        assertTrue(ops.addHighlight(pdfFile, highlight0))
        assertTrue(ops.addInkAnnotation(pdfFile, ink1))
        assertTrue(ops.addShapeAnnotation(pdfFile, shape0))
        assertTrue(ops.addStampAnnotation(pdfFile, stamp1))
        assertTrue(ops.addFreeTextAnnotation(pdfFile, freeText1))

        val refs = listOf(
            com.mattar.app.pdf.AnnotationDeleteRef(0, "n0", com.mattar.app.pdf.AnnotationDeleteType.NOTE),
            com.mattar.app.pdf.AnnotationDeleteRef(0, "m0", com.mattar.app.pdf.AnnotationDeleteType.MARKUP),
            com.mattar.app.pdf.AnnotationDeleteRef(1, "i1", com.mattar.app.pdf.AnnotationDeleteType.INK),
            com.mattar.app.pdf.AnnotationDeleteRef(0, "sh0", com.mattar.app.pdf.AnnotationDeleteType.SHAPE),
            com.mattar.app.pdf.AnnotationDeleteRef(1, "st1", com.mattar.app.pdf.AnnotationDeleteType.STAMP),
            com.mattar.app.pdf.AnnotationDeleteRef(1, "ft1", com.mattar.app.pdf.AnnotationDeleteType.FREE_TEXT),
        )
        assertEquals(6, ops.deleteAnnotationsBatch(pdfFile, refs))

        PDDocument.load(pdfFile).use { doc ->
            assertEquals(listOf("n1-keep"), ops.extractNoteAnnotations(doc).map { it.id })
            assertTrue(ops.extractTextMarkupAnnotations(doc).isEmpty())
            assertTrue(ops.extractInkAnnotations(doc).isEmpty())
            assertTrue(ops.extractShapeAnnotations(doc).isEmpty())
            assertTrue(ops.extractStampAnnotations(doc).isEmpty())
            assertTrue(ops.extractFreeTextAnnotations(doc).isEmpty())
        }

        // Non-matching IDs return 0 without error
        assertEquals(
            0,
            ops.deleteAnnotationsBatch(
                pdfFile,
                listOf(com.mattar.app.pdf.AnnotationDeleteRef(0, "missing", com.mattar.app.pdf.AnnotationDeleteType.NOTE)),
            ),
        )
    }

    @Test
    fun deleteAnnotationsBatchInViewModelIsSingleAtomicUndoableTransaction() {
        val store = DocumentStore(app)
        val doc = runBlocking {
            (store.importFromUriDetailed(android.net.Uri.fromFile(createPdf("bulk_undo.pdf", pages = 2))) as PdfImportResult.Success).document
        }

        val vm = createTestViewModel()
        vm.openEditor(doc, EditorMode.Annotate)
        waitUntil { vm.editor.value.doc?.id == doc.id && !vm.editor.value.isLoading }

        val note = PdfNoteAnnotation(id = "bulk-n1", pageIndex = 0, x = 40f, y = 50f, contents = "Review")
        val ink = PdfInkAnnotation(
            id = "bulk-i1",
            pageIndex = 1,
            paths = listOf(InkPath(listOf(InkPoint(10f, 20f), InkPoint(80f, 20f)), Color.BLUE, 3f)),
        )
        vm.addNoteAnnotation(note)
        waitUntil { vm.editor.value.noteAnnotations.size == 1 }
        vm.addInkAnnotation(ink)
        waitUntil { vm.editor.value.inkAnnotations.size == 1 }

        vm.deleteAnnotationsBatch(
            listOf(
                com.mattar.app.pdf.AnnotationDeleteRef(0, "bulk-n1", com.mattar.app.pdf.AnnotationDeleteType.NOTE),
                com.mattar.app.pdf.AnnotationDeleteRef(1, "bulk-i1", com.mattar.app.pdf.AnnotationDeleteType.INK),
            ),
        )
        waitUntil { vm.editor.value.noteAnnotations.isEmpty() && vm.editor.value.inkAnnotations.isEmpty() }

        // Single undo restores both annotations across both pages
        vm.undo()
        waitUntil { vm.editor.value.noteAnnotations.size == 1 && vm.editor.value.inkAnnotations.size == 1 }
        assertEquals(listOf("bulk-n1"), vm.editor.value.noteAnnotations.map { it.id })
        assertEquals(listOf("bulk-i1"), vm.editor.value.inkAnnotations.map { it.id })
    }

    @Test
    fun commentsSheetClearButtonRespectsFilterShowsConfirmDialogAndInvokesCallback() {
        var clearedRefs: List<com.mattar.app.pdf.AnnotationDeleteRef>? = null
        val note = PdfNoteAnnotation(id = "n1", pageIndex = 0, x = 20f, y = 30f, contents = "Budget review")
        val markup = PdfTextMarkupAnnotation(
            id = "m1",
            pageIndex = 0,
            type = TextMarkupType.HIGHLIGHT,
            x = 10f,
            y = 10f,
            width = 100f,
            height = 16f,
            color = Color.YELLOW,
            contents = "Quarterly revenue",
        )
        val stamp = PdfStampAnnotation(
            id = "st1",
            pageIndex = 1,
            x = 100f,
            y = 200f,
            width = 90f,
            height = 30f,
            stampType = StampType.CONFIDENTIAL,
        )

        composeRule.setContent {
            MattarTheme {
                CommentsSheet(
                    notes = listOf(note),
                    markups = listOf(markup),
                    stamps = listOf(stamp),
                    documentName = "Q4.pdf",
                    onJumpToNote = {},
                    onJumpToMarkup = {},
                    onDeleteNote = {},
                    onDeleteMarkup = {},
                    onExportAnnotations = { _, _ -> },
                    onClearAnnotations = { clearedRefs = it },
                    onDismiss = {},
                )
            }
        }

        // Unfiltered: shows "Clear all" and confirmation dialog with exact count (3)
        composeRule.onNodeWithTag("comments_clear_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear all annotations?").assertIsDisplayed()
        composeRule.onNodeWithText("Remove 3 annotations from this document? You can undo this action.")
            .assertIsDisplayed()

        // Canceling closes dialog without invoking callback
        composeRule.onNodeWithTag("comments_clear_cancel").performClick()
        composeRule.waitForIdle()
        assertEquals(null, clearedRefs)

        // Filter via search -> label updates to "Clear filtered" and count drops to 1
        composeRule.onNodeWithTag("comments_search_field").performTextInput("CONFIDENTIAL")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("comments_clear_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clear filtered annotations?").assertIsDisplayed()
        composeRule.onNodeWithText("Remove 1 annotation from this document? You can undo this action.")
            .assertIsDisplayed()

        // Confirming passes only the filtered annotation ref
        composeRule.onNodeWithTag("comments_clear_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf(com.mattar.app.pdf.AnnotationDeleteRef(1, "st1", com.mattar.app.pdf.AnnotationDeleteType.STAMP)),
            clearedRefs,
        )
    }
}
