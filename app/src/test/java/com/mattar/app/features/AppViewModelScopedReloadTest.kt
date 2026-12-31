package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.EditorMetadataLoader
import com.mattar.app.pdf.PdfBoxContentEngine
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppViewModelScopedReloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
    }

    private class CountingFakePdfBackend : PdfNativeBackend {
        val openCalls = AtomicInteger(0)
        val renderedPages = CopyOnWriteArrayList<Int>()
        val readPageInfoPages = CopyOnWriteArrayList<Int>()

        override fun openDocument(file: File): PdfNativeDocument {
            openCalls.incrementAndGet()
            val pageInfos = PdfBoxMemory.withDocument(file, emptyList()) { doc ->
                (0 until doc.numberOfPages).map { idx ->
                    val page = doc.getPage(idx)
                    val crop = page.cropBox ?: page.mediaBox
                    val rot = ((page.rotation % 360) + 360) % 360
                    val w = if (rot == 90 || rot == 270) crop.height else crop.width
                    val h = if (rot == 90 || rot == 270) crop.width else crop.height
                    PdfPageInfo(index = idx, widthPt = w, heightPt = h)
                }
            }
            return object : PdfNativeDocument {
                override fun getPageCount(): Int = pageInfos.size

                override fun readPageInfo(index: Int): PdfPageInfo {
                    readPageInfoPages.add(index)
                    return pageInfos[index]
                }

                override fun renderPageBitmap(
                    index: Int,
                    bitmap: Bitmap,
                    renderWidth: Int,
                    renderHeight: Int,
                    renderAnnot: Boolean,
                    backgroundColor: Int,
                ) {
                    renderedPages.add(index)
                    bitmap.eraseColor(Color.WHITE)
                }

                override fun close() {}
            }
        }

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument {
            throw UnsupportedOperationException("Not used in test")
        }
    }

    private fun buildMultiPagePdf(name: String, pageCount: Int): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            val img = LosslessFactory.createFromImage(doc, bmp)
            for (p in 0 until pageCount) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.drawImage(img, 60f, 520f, 64f, 64f)
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(60f, 700f)
                    cs.showText("Page ${p + 1} content")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun awaitCondition(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    @Test
    fun singlePageEditsBatchHighlightsUndoAndRedoReuseSessionAndKeepUntouchedPagesCached() {
        val pdfFile = buildMultiPagePdf("scoped_reload_5pages.pdf", pageCount = 5)
        val viewModel = AppViewModel(app)
        val fakeBackend = CountingFakePdfBackend()
        val sessionCreations = AtomicInteger(0)

        viewModel.editorSessionFactory = { file ->
            sessionCreations.incrementAndGet()
            PdfDocumentSession(file = file, backend = fakeBackend, textBackend = null)
        }

        val fullExtractCalls = AtomicInteger(0)
        val scopedImagePages = CopyOnWriteArrayList<Set<Int>>()
        val scopedInkPages = CopyOnWriteArrayList<Set<Int>>()
        val scopedShapePages = CopyOnWriteArrayList<Set<Int>>()
        val scopedStampPages = CopyOnWriteArrayList<Set<Int>>()
        val scopedFormPages = CopyOnWriteArrayList<Set<Int>>()
        val pdfBoxOpenCount = AtomicInteger(0)

        val contentEngine = PdfBoxContentEngine(app)
        val pdfOps = PdfDocumentOperations(app, viewModel.rustBackend)
        viewModel.metadataLoader = EditorMetadataLoader(
            documentLoader = { file ->
                pdfBoxOpenCount.incrementAndGet()
                PdfBoxMemory.load(file)
            },
            extractImages = { doc ->
                fullExtractCalls.incrementAndGet()
                contentEngine.extractImageBlocks(doc)
            },
            extractInk = { doc -> pdfOps.extractInkAnnotations(doc) },
            extractShapes = { doc -> pdfOps.extractShapeAnnotations(doc) },
            extractStamps = { doc -> pdfOps.extractStampAnnotations(doc) },
            extractFormFields = { doc -> pdfOps.getAcroFormFields(doc) },
            extractImagesForPages = { doc, pages ->
                scopedImagePages.add(pages)
                contentEngine.extractImageBlocks(doc, pages)
            },
            extractInkForPages = { doc, pages ->
                scopedInkPages.add(pages)
                pdfOps.extractInkAnnotations(doc, pages)
            },
            extractShapesForPages = { doc, pages ->
                scopedShapePages.add(pages)
                pdfOps.extractShapeAnnotations(doc, pages)
            },
            extractStampsForPages = { doc, pages ->
                scopedStampPages.add(pages)
                pdfOps.extractStampAnnotations(doc, pages)
            },
            extractFormFieldsForPages = { doc, pages ->
                scopedFormPages.add(pages)
                pdfOps.getAcroFormFields(doc, pages)
            },
        )

        val now = System.currentTimeMillis()
        val doc = PdfDocument(
            id = "doc_scoped_test",
            name = "scoped_reload_5pages.pdf",
            filePath = pdfFile.absolutePath,
            pageCount = 5,
            sizeBytes = pdfFile.length(),
            addedAt = now,
            modifiedAt = now,
        )
        viewModel.openEditor(doc)
        // Wait for open + background hydration (since pageCount = 5 > 3)
        awaitCondition {
            val s = viewModel.editor.value
            !s.isLoading && s.session != null && s.imageBlocks.size == 5
        }

        val initialSession = viewModel.editor.value.session!!
        assertEquals(1, sessionCreations.get())

        // Pre-warm LRU bitmap cache for all 5 pages
        for (p in 0 until 5) {
            assertNotNull(initialSession.renderPage(p, 400))
        }
        assertEquals(listOf(0, 1, 2, 3, 4), fakeBackend.renderedPages.toList())

        // Reset counters before edits
        assertEquals(listOf(0, 1, 2, 3, 4), fakeBackend.readPageInfoPages.toList())
        fakeBackend.renderedPages.clear()
        fakeBackend.readPageInfoPages.clear()
        fullExtractCalls.set(0)
        pdfBoxOpenCount.set(0)
        scopedImagePages.clear()
        scopedInkPages.clear()
        scopedShapePages.clear()
        scopedStampPages.clear()
        scopedFormPages.clear()

        // 1. Add ink annotation on page 2
        val vBeforeInk = viewModel.editor.value.version
        viewModel.addInkAnnotation(
            PdfInkAnnotation(
                id = "ink_page2",
                pageIndex = 2,
                paths = listOf(
                    InkPath(
                        points = listOf(InkPoint(40f, 80f), InkPoint(120f, 140f)),
                        color = 0xFF1D4ED8.toInt(),
                        strokeWidth = 3f,
                    ),
                ),
            ),
        )
        awaitCondition { viewModel.editor.value.version == vBeforeInk + 1 }

        assertSame("Session identity must stay unchanged on ink edit", initialSession, viewModel.editor.value.session)
        assertEquals("Zero new sessions should be created", 1, sessionCreations.get())
        assertEquals("No full metadata extract on ink edit", 0, fullExtractCalls.get())
        assertEquals("Only INK domain on page 2 should be extracted", listOf(setOf(2)), scopedInkPages.toList())
        assertTrue("IMAGES should not be extracted on ink edit", scopedImagePages.isEmpty())
        assertTrue("SHAPES should not be extracted on ink edit", scopedShapePages.isEmpty())
        assertTrue("STAMPS should not be extracted on ink edit", scopedStampPages.isEmpty())
        assertTrue("FORMS should not be extracted on ink edit", scopedFormPages.isEmpty())
        assertEquals(1, viewModel.editor.value.inkAnnotations.size)

        // Untouched pages 0, 1, 3, 4 must still be warm in cache; page 2 must re-render
        for (p in 0 until 5) {
            assertNotNull(initialSession.renderPage(p, 400))
        }
        assertEquals("Only edited page 2 should re-render", listOf(2), fakeBackend.renderedPages.toList())
        assertEquals("Only edited page 2 should call readPageInfo", listOf(2), fakeBackend.readPageInfoPages.toList())

        // 2. Batch highlights across pages 1 and 3 -> zero PDFBox parse, only pages 1 and 3 invalidated
        fakeBackend.renderedPages.clear()
        fakeBackend.readPageInfoPages.clear()
        pdfBoxOpenCount.set(0)
        val vBeforeHighlight = viewModel.editor.value.version
        viewModel.addHighlights(
            listOf(
                PdfHighlightAnnotation(id = "hl_1", pageIndex = 1, x = 50f, y = 100f, width = 100f, height = 16f),
                PdfHighlightAnnotation(id = "hl_3", pageIndex = 3, x = 50f, y = 120f, width = 100f, height = 16f),
            ),
        )
        awaitCondition { viewModel.editor.value.version == vBeforeHighlight + 1 }

        assertSame("Session identity must stay unchanged on batch highlight", initialSession, viewModel.editor.value.session)
        assertEquals("Batch highlight should skip PDFBox metadata parse", 0, pdfBoxOpenCount.get())
        for (p in 0 until 5) {
            assertNotNull(initialSession.renderPage(p, 400))
        }
        assertEquals("Only highlighted pages 1 and 3 should re-render", listOf(1, 3), fakeBackend.renderedPages.toList())
        assertEquals(
            "Only highlighted pages 1 and 3 should call readPageInfo",
            listOf(1, 3),
            fakeBackend.readPageInfoPages.toList(),
        )

        // 3. Undo batch highlight -> reuses session, only pages 1 and 3 invalidated, zero PDFBox parse
        fakeBackend.renderedPages.clear()
        fakeBackend.readPageInfoPages.clear()
        pdfBoxOpenCount.set(0)
        val vBeforeUndo1 = viewModel.editor.value.version
        viewModel.undo()
        awaitCondition { viewModel.editor.value.version == vBeforeUndo1 + 1 }

        assertSame("Session identity must stay unchanged on undo", initialSession, viewModel.editor.value.session)
        assertEquals("Undo of highlight should skip PDFBox parse", 0, pdfBoxOpenCount.get())
        for (p in 0 until 5) {
            assertNotNull(initialSession.renderPage(p, 400))
        }
        assertEquals("Undo should only invalidate pages 1 and 3", listOf(1, 3), fakeBackend.renderedPages.toList())
        assertEquals(
            "Undo of highlight should only call readPageInfo for pages 1 and 3",
            listOf(1, 3),
            fakeBackend.readPageInfoPages.toList(),
        )

        // 4. Undo ink annotation on page 2 -> reuses session, refreshes only INK on page 2
        fakeBackend.renderedPages.clear()
        fakeBackend.readPageInfoPages.clear()
        scopedInkPages.clear()
        val vBeforeUndo2 = viewModel.editor.value.version
        viewModel.undo()
        awaitCondition { viewModel.editor.value.version == vBeforeUndo2 + 1 }

        assertSame("Session identity must stay unchanged on ink undo", initialSession, viewModel.editor.value.session)
        assertEquals(listOf(setOf(2)), scopedInkPages.toList())
        assertTrue("Ink annotation should be removed after undo", viewModel.editor.value.inkAnnotations.isEmpty())
        for (p in 0 until 5) {
            assertNotNull(initialSession.renderPage(p, 400))
        }
        assertEquals("Undo of ink should only invalidate page 2", listOf(2), fakeBackend.renderedPages.toList())
        assertEquals(
            "Undo of ink should only call readPageInfo for page 2",
            listOf(2),
            fakeBackend.readPageInfoPages.toList(),
        )

        // 5. Redo ink annotation on page 2 -> reuses session, refreshes only INK on page 2
        fakeBackend.renderedPages.clear()
        fakeBackend.readPageInfoPages.clear()
        scopedInkPages.clear()
        val vBeforeRedo = viewModel.editor.value.version
        viewModel.redo()
        awaitCondition { viewModel.editor.value.version == vBeforeRedo + 1 }

        assertSame("Session identity must stay unchanged on ink redo", initialSession, viewModel.editor.value.session)
        assertEquals(listOf(setOf(2)), scopedInkPages.toList())
        assertEquals(1, viewModel.editor.value.inkAnnotations.size)
        for (p in 0 until 5) {
            assertNotNull(initialSession.renderPage(p, 400))
        }
        assertEquals("Redo of ink should only invalidate page 2", listOf(2), fakeBackend.renderedPages.toList())
        assertEquals(
            "Redo of ink should only call readPageInfo for page 2",
            listOf(2),
            fakeBackend.readPageInfoPages.toList(),
        )

        // 6. Structural multi-page operation (insertBlankPage) MUST still trigger full reload
        fakeBackend.readPageInfoPages.clear()
        fullExtractCalls.set(0)
        val vBeforeInsert = viewModel.editor.value.version
        viewModel.insertBlankPage(atIndex = 2)
        awaitCondition { viewModel.editor.value.version == vBeforeInsert + 1 }

        assertEquals(6, viewModel.editor.value.pageCount)
        assertNotSame("Structural edit must replace session", initialSession, viewModel.editor.value.session)
        assertEquals("Structural edit must trigger full metadata extract", 1, fullExtractCalls.get())
        // Wait for background page-dimension hydration of pages outside the initial bounded preload window
        awaitCondition { fakeBackend.readPageInfoPages.size == 6 }
        assertEquals(
            "Structural edit must hydrate all 6 pages",
            listOf(0, 1, 2, 3, 4, 5),
            fakeBackend.readPageInfoPages.toList(),
        )

        viewModel.closeEditor()
    }

    @Test
    fun singlePageCallersPassEditedPagesAndAffectedDomains() {
        val userDir = File(System.getProperty("user.dir") ?: ".")
        val repoRoot = if (File(userDir, "src/main/java").exists()) userDir.parentFile else userDir
        val vmFile = File(repoRoot, "app/src/main/java/com/mattar/app/features/AppViewModel.kt")
        assertTrue("AppViewModel.kt must exist", vmFile.exists())
        val source = vmFile.readText()

        val expectedSinglePageMethods = listOf(
            "moveImage",
            "resizeImage",
            "rotateImage",
            "flipImage",
            "cropImage",
            "deleteImage",
            "replaceImage",
            "addImage",
            "rotatePage",
            "addHighlights",
            "addUnderlines",
            "addStrikeouts",
            "addInkAnnotation",
            "updateInkAnnotation",
            "deleteInkAnnotation",
            "addShapeAnnotation",
            "updateShapeAnnotation",
            "deleteShapeAnnotation",
            "addNoteAnnotation",
            "addStampAnnotation",
            "updateStampAnnotation",
            "deleteStampAnnotation",
            "addSignaturePlacementAwait",
            "addFormMark",
            "redactArea",
        )
        assertEquals(25, expectedSinglePageMethods.size)

        val dispatchMatch = Regex("""fun\s+dispatchTextMarkups\s*\(""").find(source)
        assertNotNull("Expected helper dispatchTextMarkups in AppViewModel.kt", dispatchMatch)
        val dispatchStart = dispatchMatch!!.range.first
        val dispatchNextFun = Regex("""\n    (private |suspend )?fun """).find(source, dispatchStart + 1)
        val dispatchBody = source.substring(dispatchStart, dispatchNextFun?.range?.first ?: source.length)
        val dispatchMutateStart = dispatchBody.indexOf("mutate(")
        assertTrue("Helper dispatchTextMarkups must call mutate(...)", dispatchMutateStart >= 0)
        val dispatchMutateHeader = dispatchBody.substring(
            dispatchMutateStart,
            dispatchBody.indexOf(") {", dispatchMutateStart).coerceAtLeast(dispatchMutateStart),
        )
        assertTrue(
            "Helper dispatchTextMarkups must pass editedPages to mutate(...), got: $dispatchMutateHeader",
            dispatchMutateHeader.contains("editedPages ="),
        )
        assertTrue(
            "Helper dispatchTextMarkups must pass affectedDomains to mutate(...), got: $dispatchMutateHeader",
            dispatchMutateHeader.contains("affectedDomains ="),
        )

        for (methodName in expectedSinglePageMethods) {
            val fnRegex = Regex("""fun\s+$methodName\s*\(""")
            val match = fnRegex.find(source)
            assertNotNull("Expected method $methodName in AppViewModel.kt", match)
            val start = match!!.range.first
            // Find the mutate(...) invocation inside this method body before the next top-level fun
            val nextFun = Regex("""\n    (private |suspend )?fun """).find(source, start + 1)
            val body = source.substring(start, nextFun?.range?.first ?: source.length)
            if (body.contains("dispatchTextMarkups(")) {
                continue
            }
            val mutateStart = body.indexOf("mutate(")
            assertTrue("Method $methodName must call mutate(...)", mutateStart >= 0)
            val mutateCallHeader = body.substring(mutateStart, body.indexOf(") {", mutateStart).coerceAtLeast(mutateStart))
            assertTrue(
                "Method $methodName must pass editedPageIndex or editedPages to mutate(...), got: $mutateCallHeader",
                mutateCallHeader.contains("editedPageIndex =") || mutateCallHeader.contains("editedPages ="),
            )
            assertTrue(
                "Method $methodName must pass affectedDomains to mutate(...), got: $mutateCallHeader",
                mutateCallHeader.contains("affectedDomains ="),
            )
        }

        // Verify reloadEditorLocked no longer performs redundant sigStore.listSignatures() disk reads
        val reloadStart = source.indexOf("private fun reloadEditorLocked(")
        assertTrue("reloadEditorLocked must exist", reloadStart >= 0)
        val reloadEnd = source.indexOf("\n    // ------", reloadStart)
        val reloadBody = source.substring(reloadStart, if (reloadEnd > reloadStart) reloadEnd else source.length)
        assertTrue(
            "reloadEditorLocked must not call sigStore.listSignatures()",
            !reloadBody.contains("sigStore.listSignatures()"),
        )
    }
}
