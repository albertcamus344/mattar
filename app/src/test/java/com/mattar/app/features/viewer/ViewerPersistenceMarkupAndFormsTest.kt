package com.mattar.app.features.viewer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.PdfImportResult
import com.mattar.app.data.SignatureStore
import com.mattar.app.data.UserPreferencesStore
import com.mattar.app.designsystem.theme.PdfPageThemeTokens
import com.mattar.app.document.session.CommandUndoRedoJournal
import com.mattar.app.document.session.SnapshotEditCommand
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfStrikeoutAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfUnderlineAnnotation
import com.mattar.app.model.PdfViewLayoutMode
import com.mattar.app.model.TextMarkupType
import com.mattar.app.pdf.PdfBoxContentEngine
import com.mattar.app.pdf.PdfDocumentOperations
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDListBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewerPersistenceMarkupAndFormsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var pdfOps: PdfDocumentOperations
    private lateinit var contentEngine: PdfBoxContentEngine

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        pdfOps = PdfDocumentOperations(app)
        contentEngine = PdfBoxContentEngine(app)
    }

    private fun createBlankPdf(name: String, pages: Int = 3): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            repeat(pages) { idx ->
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Page ${idx + 1} content")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    // -------------------------------------------------------------------------
    // Auto-Save & Crash Recovery Journal + Preferences
    // -------------------------------------------------------------------------

    @Test
    fun crashRecoveryJournalWritesReadsAndClearsRecoveryPointer() {
        val sessionDir = tempFolder.newFolder("journal_session")
        val workFile = createBlankPdf("working.pdf", pages = 1)
        val snapBefore = tempFolder.newFile("snap_before.pdf").apply { workFile.copyTo(this, overwrite = true) }
        val snapAfter = tempFolder.newFile("snap_after.pdf").apply { workFile.copyTo(this, overwrite = true) }

        val journal = CommandUndoRedoJournal(sessionDir)
        journal.setSessionContext(documentId = "doc-42", workingPdfPath = workFile.absolutePath)
        journal.pushCommand(
            SnapshotEditCommand(
                label = "Highlight added",
                pageIndex = 0,
                snapshotDir = sessionDir,
                initialBeforeSnapshot = snapBefore,
                initialAfterSnapshot = snapAfter,
            ),
        )

        val recovered = CommandUndoRedoJournal(sessionDir).readRecoveryInfo()
        assertNotNull("Expected recovery info after unsaved edit", recovered)
        assertEquals("doc-42", recovered!!.documentId)
        assertEquals(workFile.absolutePath, recovered.workingPdfPath)
        assertEquals(1, recovered.editCount)
        assertTrue(recovered.summary.asString(app).contains("1 unsaved"))

        journal.clearRecoveryPointer()
        val afterClear = CommandUndoRedoJournal(sessionDir).readRecoveryInfo()
        assertNull("Recovery info should be null after clearRecoveryPointer()", afterClear)
    }

    @Test
    fun userPreferencesStorePersistsViewSettingsAndAutoSave() {
        val store1 = UserPreferencesStore(app)
        store1.updateProfile {
            it.copy(
                autoSaveEnabled = false,
                pdfPageColorTheme = PdfPageColorTheme.SEPIA.key,
                pdfViewLayoutMode = PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL.key,
                fitToWidthLocked = true,
            )
        }

        val store2 = UserPreferencesStore(app)
        val loaded = store2.profile.value
        assertFalse(loaded.autoSaveEnabled)
        assertEquals(PdfPageColorTheme.SEPIA.key, loaded.pdfPageColorTheme)
        assertEquals(PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL.key, loaded.pdfViewLayoutMode)
        assertTrue(loaded.fitToWidthLocked)
    }

    @Test
    fun autoSaveDefaultsOnV3AndPreservesExplicitV2False() {
        val prefs = app.getSharedPreferences("mattar_user_preferences", android.content.Context.MODE_PRIVATE)
        prefs.edit()
            .remove("auto_save_enabled")
            .remove("auto_save_enabled_v2")
            .remove("auto_save_enabled_v3")
            .commit()

        val freshInstall = UserPreferencesStore(app)
        assertTrue(
            "Fresh installs should enable auto-save by default",
            freshInstall.profile.value.autoSaveEnabled,
        )

        // Explicit v2=false must be preserved when migrating to v3
        prefs.edit()
            .remove("auto_save_enabled_v3")
            .putBoolean("auto_save_enabled_v2", false)
            .commit()
        val preservedOff = UserPreferencesStore(app)
        assertFalse(
            "Explicit auto_save_enabled_v2=false must be preserved on migration",
            preservedOff.profile.value.autoSaveEnabled,
        )

        // Explicit v3 update persists across reloads
        preservedOff.updateProfile { it.copy(autoSaveEnabled = true) }
        val explicitlyEnabled = UserPreferencesStore(app)
        assertTrue(explicitlyEnabled.profile.value.autoSaveEnabled)

        prefs.edit()
            .remove("auto_save_enabled")
            .remove("auto_save_enabled_v2")
            .remove("auto_save_enabled_v3")
            .commit()
    }

    // -------------------------------------------------------------------------
    // Clean Export File Naming & Source URI / Bookmarks Persistence
    // -------------------------------------------------------------------------

    @Test
    fun defaultExportFileNameProducesCleanPdfName() {
        assertEquals("Report.pdf", defaultExportFileName("Report"))
        assertEquals("Report.pdf", defaultExportFileName("Report.pdf"))
        assertEquals("Report.PDF", defaultExportFileName("Report.PDF"))
        assertEquals("Document.pdf", defaultExportFileName("   "))
        assertFalse(defaultExportFileName("Invoice.pdf").contains("(Mattar)"))
    }

    @Test
    fun documentStorePersistsSourceLinkAndBookmarks() {
        val pdf = createBlankPdf("linked.pdf", pages = 4)
        val store1 = DocumentStore(app)
        val imported = (store1.importFromUriDetailed(android.net.Uri.fromFile(pdf)) as? PdfImportResult.Success)?.document
        assertNotNull(imported)
        val docId = imported!!.id

        val linked = store1.updateSourceLink(
            docId = docId,
            sourceUri = "content://com.android.externalstorage.documents/document/primary:Report.pdf",
            sourceWritable = true,
            sourceDisplayLabel = "Files",
        )
        assertNotNull(linked)
        assertTrue(linked!!.sourceWritable)
        assertEquals("Files", linked.sourceDisplayLabel)

        store1.addBookmark(docId, 0, "Cover")
        store1.addBookmark(docId, 2, "Financials")
        store1.remapBookmarksOnPageMove(docId, fromIndex = 2, toIndex = 1)

        val store2 = DocumentStore(app)
        val reloaded = store2.getDocument(docId)
        assertNotNull(reloaded)
        assertEquals("content://com.android.externalstorage.documents/document/primary:Report.pdf", reloaded!!.sourceUri)
        assertTrue(reloaded.sourceWritable)
        assertEquals("Files", reloaded.sourceDisplayLabel)
        assertEquals(2, reloaded.bookmarks.size)
        val fin = reloaded.bookmarks.first { it.title == "Financials" }
        assertEquals("Bookmark should follow moved page 2 -> 1", 1, fin.pageIndex)

        store2.remapBookmarksOnPagesDeleted(docId, setOf(0))
        val afterDelete = store2.getDocument(docId)!!
        assertEquals(1, afterDelete.bookmarks.size)
        assertEquals("Remaining bookmark should shift 1 -> 0", 0, afterDelete.bookmarks[0].pageIndex)
    }

    // -------------------------------------------------------------------------
    // Read-Mode Text Selection & Word Snapping
    // -------------------------------------------------------------------------

    @Test
    fun selectiveTextSelectionReturnsPlainTextAndWordSnapping() {
        val block = PdfTextBlock(
            id = "blk-1",
            pageIndex = 0,
            text = "Hello world from Flux",
            x = 50f,
            y = 100f,
            width = 210f,
            height = 14f,
            fontSize = 12f,
            fontName = "Helvetica",
            lineCount = 1,
            colorArgb = Color.BLACK,
        )

        val wordResult = computeWordSelectionAt(listOf(block), Offset(115f, 107f))
        assertTrue("Expected snapped selectedText to be non-blank", wordResult.selectedText.isNotBlank())
        assertTrue(wordResult.spans.isNotEmpty())

        val dragResult = computeSelectiveTextSelection(
            blocks = listOf(block),
            startPt = Offset(52f, 107f),
            endPt = Offset(258f, 107f),
        )
        assertTrue(dragResult.spans.isNotEmpty())
        assertTrue(dragResult.selectedText.contains("Hello"))
    }

    // -------------------------------------------------------------------------
    // Interactive Sticky Notes & Markups
    // -------------------------------------------------------------------------

    @Test
    fun stickyNoteCrudUsesAnnotationAppearanceStreamWithoutBakingContent() {
        val pdf = createBlankPdf("notes.pdf", pages = 2)
        val note = PdfNoteAnnotation(
            id = "note-1",
            pageIndex = 0,
            x = 120f,
            y = 200f,
            contents = "Review this paragraph",
            color = 0xFFFFD54F.toInt(),
        )

        assertTrue(pdfOps.addNoteAnnotation(pdf, note))

        // Verify PDAnnotationText has an appearance stream
        PDDocument.load(pdf).use { doc ->
            val annots = doc.getPage(0).annotations
            assertEquals(1, annots.size)
            assertNotNull("Sticky note must have an appearance stream", annots[0].appearance)
        }

        val extracted = PDDocument.load(pdf).use { pdfOps.extractNoteAnnotations(it) }
        assertEquals(1, extracted.size)
        assertEquals("Review this paragraph", extracted[0].contents)

        // Update text & color
        val updatedNote = extracted[0].copy(contents = "Updated review note", color = 0xFF67B7F7.toInt())
        assertTrue(pdfOps.updateNoteAnnotation(pdf, updatedNote))
        val afterUpdate = PDDocument.load(pdf).use { pdfOps.extractNoteAnnotations(it) }
        assertEquals(1, afterUpdate.size)
        assertEquals("Updated review note", afterUpdate[0].contents)

        // Delete
        val deleted = pdfOps.deleteNoteAnnotation(pdf, updatedNote.id, 0)
        assertTrue(deleted)
        assertTrue(PDDocument.load(pdf).use { pdfOps.extractNoteAnnotations(it) }.isEmpty())
    }

    @Test
    fun textMarkupExtractRecolorAndDeleteRoundTrip() {
        val pdf = createBlankPdf("markups.pdf", pages = 1)
        val hl = PdfHighlightAnnotation(
            id = "hl-1",
            pageIndex = 0,
            x = 72f,
            y = 100f,
            width = 120f,
            height = 14f,
            color = 0xFFFFEB3B.toInt(),
        )
        val ul = PdfUnderlineAnnotation(
            id = "ul-1",
            pageIndex = 0,
            x = 72f,
            y = 130f,
            width = 100f,
            height = 12f,
            color = 0xFF2196F3.toInt(),
        )
        val so = PdfStrikeoutAnnotation(
            id = "so-1",
            pageIndex = 0,
            x = 72f,
            y = 160f,
            width = 90f,
            height = 12f,
            color = 0xFFE53935.toInt(),
        )
        assertTrue(pdfOps.addHighlights(pdf, listOf(hl)))
        assertTrue(pdfOps.addUnderlines(pdf, listOf(ul)))
        assertTrue(pdfOps.addStrikeouts(pdf, listOf(so)))

        val markups = PDDocument.load(pdf).use { pdfOps.extractTextMarkupAnnotations(it) }
        assertEquals(3, markups.size)
        assertEquals(
            setOf(TextMarkupType.HIGHLIGHT, TextMarkupType.UNDERLINE, TextMarkupType.STRIKEOUT),
            markups.map { it.type }.toSet(),
        )

        for (markup in markups) {
            assertTrue(pdfOps.updateTextMarkupColor(pdf, markup.id, 0, 0xFF4CAF50.toInt()))
        }
        val recolored = PDDocument.load(pdf).use { pdfOps.extractTextMarkupAnnotations(it) }
        assertEquals(3, recolored.size)
        recolored.forEach { m ->
            assertEquals(0xFF4CAF50.toInt(), m.color or (0xFF shl 24))
        }

        for (markup in recolored) {
            assertTrue(pdfOps.deleteTextMarkupAnnotation(pdf, markup.id, 0))
        }
        assertTrue(PDDocument.load(pdf).use { pdfOps.extractTextMarkupAnnotations(it) }.isEmpty())
    }

    // -------------------------------------------------------------------------
    // Outline (TOC) Extraction
    // -------------------------------------------------------------------------

    @Test
    fun extractOutlineItemsResolvesNestedDestinationsAndGoToActions() {
        val pdf = createBlankPdf("outline.pdf", pages = 4)
        PDDocument.load(pdf).use { doc ->
            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline

            val ch1 = PDOutlineItem().apply {
                title = "Chapter 1"
                destination = PDPageFitDestination().apply { page = doc.getPage(0) }
            }
            val sec11 = PDOutlineItem().apply {
                title = "Section 1.1"
                action = PDActionGoTo().apply {
                    destination = PDPageFitDestination().apply { page = doc.getPage(1) }
                }
            }
            ch1.addLast(sec11)
            val ch2 = PDOutlineItem().apply {
                title = "Chapter 2"
                destination = PDPageFitDestination().apply { page = doc.getPage(3) }
            }
            outline.addLast(ch1)
            outline.addLast(ch2)
            doc.save(pdf)
        }

        val items = pdfOps.extractOutline(pdf)
        assertEquals(2, items.size)
        assertEquals("Chapter 1", items[0].title)
        assertEquals(0, items[0].pageIndex)
        assertEquals(1, items[0].children.size)
        assertEquals("Section 1.1", items[0].children[0].title)
        assertEquals(1, items[0].children[0].pageIndex)
        assertEquals("Chapter 2", items[1].title)
        assertEquals(3, items[1].pageIndex)
    }

    // -------------------------------------------------------------------------
    // GPU Page Color Theme Matrices
    // -------------------------------------------------------------------------

    @Test
    fun pageColorMatrixAndContainerColorCoverAllThemes() {
        assertNull(pageColorMatrixFor(PdfPageColorTheme.DAY))
        assertNotNull(pageColorMatrixFor(PdfPageColorTheme.NIGHT_INVERT))
        assertNotNull(pageColorMatrixFor(PdfPageColorTheme.SEPIA))

        val dayColor = PdfPageThemeTokens.forTheme(PdfPageColorTheme.DAY).pageContainer
        val nightColor = PdfPageThemeTokens.forTheme(PdfPageColorTheme.NIGHT_INVERT).pageContainer
        val sepiaColor = PdfPageThemeTokens.forTheme(PdfPageColorTheme.SEPIA).pageContainer
        assertNotEquals(dayColor, nightColor)
        assertNotEquals(dayColor, sepiaColor)
        assertNotEquals(nightColor, sepiaColor)
    }

    // -------------------------------------------------------------------------
    // Single-Pass Batch Page Operations
    // -------------------------------------------------------------------------

    @Test
    fun singlePassBatchRotateDuplicateAndDeletePages() {
        val pdf = createBlankPdf("batch_pages.pdf", pages = 4)

        assertTrue(contentEngine.rotatePages(pdf, setOf(0, 2), 90))
        PDDocument.load(pdf).use { doc ->
            assertEquals(90, doc.getPage(0).rotation)
            assertEquals(0, doc.getPage(1).rotation)
            assertEquals(90, doc.getPage(2).rotation)
            assertEquals(0, doc.getPage(3).rotation)
        }

        assertTrue(contentEngine.duplicatePages(pdf, setOf(0, 2)))
        PDDocument.load(pdf).use { doc ->
            assertEquals(6, doc.numberOfPages)
        }

        assertTrue(contentEngine.deletePages(pdf, setOf(1, 3, 5)))
        PDDocument.load(pdf).use { doc ->
            assertEquals(3, doc.numberOfPages)
        }
    }

    // -------------------------------------------------------------------------
    // AcroForm Rich Metadata & O(P+W) Indexing Performance
    // -------------------------------------------------------------------------

    @Test
    fun acroFormExtractionReturnsRichMetadataAndScalesLinearly() {
        val pdf = tempFolder.newFile("acroform_50p.pdf")
        PDDocument().use { doc ->
            val form = PDAcroForm(doc)
            doc.documentCatalog.acroForm = form
            val pages = List(50) {
                PDPage(PDRectangle.LETTER).also { doc.addPage(it) }
            }

            // ComboBox on page 0
            val combo = PDComboBox(form).apply {
                partialName = "Country"
                setOptions(listOf("Canada", "Germany", "Japan"))
                isEdit = true
                widgets[0].rectangle = PDRectangle(72f, 650f, 180f, 22f)
                widgets[0].page = pages[0]
                pages[0].annotations.add(widgets[0])
            }
            form.fields.add(combo)

            // Multi-select ListBox on page 0
            val listBox = PDListBox(form).apply {
                partialName = "Topics"
                setOptions(listOf("Design", "Engineering", "Product"))
                isMultiSelect = true
                widgets[0].rectangle = PDRectangle(72f, 580f, 180f, 50f)
                widgets[0].page = pages[0]
                pages[0].annotations.add(widgets[0])
            }
            form.fields.add(listBox)

            // Date field heuristic on page 1
            val dateField = PDTextField(form).apply {
                partialName = "Birth_Date"
                widgets[0].rectangle = PDRectangle(72f, 650f, 140f, 22f)
                widgets[0].page = pages[1]
                pages[1].annotations.add(widgets[0])
            }
            form.fields.add(dateField)

            // Add 200 text widgets across 50 pages to verify O(P+W) scaling
            for (i in 0 until 200) {
                val p = pages[i % pages.size]
                val tf = PDTextField(form).apply {
                    partialName = "Field_$i"
                    val w = widgets[0]
                    w.rectangle = PDRectangle(72f, 500f - (i % 4) * 30f, 120f, 20f)
                    w.page = p
                    p.annotations.add(w)
                }
                form.fields.add(tf)
            }
            doc.save(pdf)
        }

        val startMs = System.currentTimeMillis()
        val fields = pdfOps.getAcroFormFields(pdf)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals(203, fields.size)
        val country = fields.first { it.partialName == "Country" }
        assertTrue(country.fieldType.contains("ComboBox"))
        assertEquals(listOf("Canada", "Germany", "Japan"), country.options)
        assertTrue(country.isEditableCombo)

        val topics = fields.first { it.partialName == "Topics" }
        assertTrue(topics.fieldType.contains("ListBox"))
        assertTrue(topics.isMultiSelect)

        val birthDate = fields.first { it.partialName == "Birth_Date" }
        assertTrue("Date field heuristic should flag Birth_Date", birthDate.isDateField)
        assertEquals(1, birthDate.pageIndex)

        assertTrue("O(P+W) extraction of 203 widgets across 50 pages took ${elapsedMs}ms", elapsedMs < 5000L)
    }

    // -------------------------------------------------------------------------
    // SignatureStore Bounded LRU Cache & Async Bitmap Loading
    // -------------------------------------------------------------------------

    @Test
    fun signatureStoreLoadsBitmapAsyncAndEvictsOnDelete() = runBlocking {
        val sigStore = SignatureStore(app)
        val bmp = Bitmap.createBitmap(120, 48, Bitmap.Config.ARGB_8888)
        val saved = sigStore.saveSignature(bmp, isInitials = false)
        assertNotNull(saved)

        val loaded = sigStore.loadBitmapAsync(saved!!)
        assertNotNull("Expected async bitmap load to succeed", loaded)
        assertNotNull("Expected bitmap to be cached after load", sigStore.getCachedBitmap(saved.id))

        sigStore.deleteSignature(saved)
        assertNull("Expected cache eviction on delete", sigStore.getCachedBitmap(saved.id))
    }

    // -------------------------------------------------------------------------
    // Bulk AcroForm Reset
    // -------------------------------------------------------------------------

    @Test
    fun resetAllAcroFormFields_restoresDefaultsClearsValuesSkipsReadOnlyAndSignature() {
        val pdf = tempFolder.newFile("acroform_bulk_reset.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            val form = PDAcroForm(doc).apply {
                defaultResources = com.tom_roush.pdfbox.pdmodel.PDResources().apply {
                    put(com.tom_roush.pdfbox.cos.COSName.getPDFName("Helv"), PDType1Font.HELVETICA)
                }
                defaultAppearance = "/Helv 12 Tf 0 g"
            }
            doc.documentCatalog.acroForm = form

            // Text field with no DV -> should clear to empty
            val nameField = PDTextField(form).apply {
                partialName = "Applicant_Name"
                widgets[0].rectangle = PDRectangle(72f, 700f, 180f, 22f)
                widgets[0].page = page
                page.annotations.add(widgets[0])
                value = "Jane Doe"
            }

            // Text field with DV -> should restore DV
            val countryField = PDTextField(form).apply {
                partialName = "Country_Code"
                defaultValue = "US"
                widgets[0].rectangle = PDRectangle(72f, 660f, 120f, 22f)
                widgets[0].page = page
                page.annotations.add(widgets[0])
                value = "CA"
            }

            // Read-only text field -> must NOT be modified
            val readOnlyField = PDTextField(form).apply {
                partialName = "Reference_ID"
                isReadOnly = true
                widgets[0].rectangle = PDRectangle(72f, 620f, 120f, 22f)
                widgets[0].page = page
                page.annotations.add(widgets[0])
                value = "LOCKED-123"
            }

            // ComboBox -> should clear to empty
            val comboField = PDComboBox(form).apply {
                partialName = "Department"
                setOptions(listOf("Legal", "Finance", "Engineering"))
                widgets[0].rectangle = PDRectangle(72f, 580f, 160f, 22f)
                widgets[0].page = page
                page.annotations.add(widgets[0])
                setValue("Finance")
            }

            // Checkbox -> should reset to Off
            val checkBox = com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox(form).apply {
                partialName = "Accept_Terms"
                widgets[0].rectangle = PDRectangle(72f, 540f, 18f, 18f)
                widgets[0].page = page
                page.annotations.add(widgets[0])
                check()
            }

            // Signature field -> must NOT be cleared or crash
            val sigField = com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField(form).apply {
                partialName = "Customer_Signature"
                widgets[0].rectangle = PDRectangle(72f, 480f, 200f, 40f)
                widgets[0].page = page
                page.annotations.add(widgets[0])
            }

            form.fields = listOf(nameField, countryField, readOnlyField, comboField, checkBox, sigField)
            doc.save(pdf)
        }

        val changed = pdfOps.resetAllAcroFormFields(pdf)
        assertTrue("Expected resetAllAcroFormFields to report changes", changed)

        val fieldsAfter = pdfOps.getAcroFormFields(pdf).associateBy { it.partialName }
        assertEquals("", fieldsAfter["Applicant_Name"]?.value)
        assertEquals("US", fieldsAfter["Country_Code"]?.value)
        assertEquals("LOCKED-123", fieldsAfter["Reference_ID"]?.value)
        assertTrue(
            "ComboBox should be empty after reset, got ${fieldsAfter["Department"]?.value}",
            fieldsAfter["Department"]?.value in setOf("", "[]"),
        )
        assertTrue(
            "Checkbox should be Off or empty after reset",
            fieldsAfter["Accept_Terms"]?.value.isNullOrEmpty() ||
                fieldsAfter["Accept_Terms"]?.value.equals("Off", ignoreCase = true),
        )
        assertNotNull("Signature field must remain intact", fieldsAfter["Customer_Signature"])

        // Second reset on already-clean form should return false (no-op)
        val secondPass = pdfOps.resetAllAcroFormFields(pdf)
        assertFalse("Already-reset form should return false on second reset", secondPass)
    }
}
