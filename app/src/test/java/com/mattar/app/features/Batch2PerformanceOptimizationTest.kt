package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfRect
import com.mattar.app.pdf.EditorMetadataLoader
import com.mattar.app.pdf.PdfBoxContentEngine
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.mattar.app.pdf.scene.NativeLayerPreviewPdfs
import com.mattar.app.pdf.scene.NativePagePreview
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.NativeRedactionResult
import com.mattar.app.pdf.scene.NativeTextNode
import com.mattar.app.pdf.scene.NativeVectorNode
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pdf.scene.SaveMode
import com.mattar.app.pdf.scene.SceneMutationResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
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
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Batch2PerformanceOptimizationTest {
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

        override fun openDocument(file: File): PdfNativeDocument {
            openCalls.incrementAndGet()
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

    private fun buildMultiPageAcroFormPdf(name: String): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            val pages = (0 until 4).map { idx ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(60f, 700f)
                    cs.showText("Form page ${idx + 1}")
                    cs.endText()
                }
                page
            }

            val acroForm = PDAcroForm(doc)
            val dr = PDResources()
            dr.put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA)
            acroForm.defaultResources = dr
            acroForm.defaultAppearance = "/Helv 12 Tf 0 g"
            doc.documentCatalog.acroForm = acroForm

            // Single-page field on page 0
            val singleField = PDTextField(acroForm).apply {
                partialName = "single_field"
                defaultAppearance = "/Helv 12 Tf 0 g"
            }
            val singleWidget = singleField.widgets[0]
            singleWidget.rectangle = PDRectangle(60f, 600f, 180f, 24f)
            singleWidget.page = pages[0]
            pages[0].annotations.add(singleWidget)

            // Multi-page shared field with widgets on both page 1 and page 2
            val sharedField = PDTextField(acroForm).apply {
                partialName = "shared_field"
                defaultAppearance = "/Helv 12 Tf 0 g"
            }
            val sharedWidgetP1 = PDAnnotationWidget().apply {
                rectangle = PDRectangle(60f, 560f, 180f, 24f)
                page = pages[1]
            }
            val sharedWidgetP2 = PDAnnotationWidget().apply {
                rectangle = PDRectangle(60f, 560f, 180f, 24f)
                page = pages[2]
            }
            sharedField.widgets = listOf(sharedWidgetP1, sharedWidgetP2)
            pages[1].annotations.add(sharedWidgetP1)
            pages[2].annotations.add(sharedWidgetP2)

            acroForm.fields = listOf(singleField, sharedField)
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
    fun acroFormFill_scopesReloadsAndUndoRedoToAffectedPages_singleMultiAndUnindexedFallback() = runBlocking {
        val pdfFile = buildMultiPageAcroFormPdf("acroform_scoped_4pages.pdf")
        val viewModel = AppViewModel(app)
        val fakeBackend = CountingFakePdfBackend()
        val sessionCreations = AtomicInteger(0)

        viewModel.editorSessionFactory = { file ->
            sessionCreations.incrementAndGet()
            PdfDocumentSession(file = file, backend = fakeBackend, textBackend = null)
        }

        val scopedFormPages = CopyOnWriteArrayList<Set<Int>>()
        val scopedImagePages = CopyOnWriteArrayList<Set<Int>>()
        val scopedInkPages = CopyOnWriteArrayList<Set<Int>>()
        val contentEngine = PdfBoxContentEngine(app)
        val pdfOps = PdfDocumentOperations(app, viewModel.rustBackend)
        viewModel.metadataLoader = EditorMetadataLoader(
            documentLoader = { file -> PdfBoxMemory.load(file) },
            extractImages = { doc -> contentEngine.extractImageBlocks(doc) },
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
            extractShapesForPages = { doc, pages -> pdfOps.extractShapeAnnotations(doc, pages) },
            extractStampsForPages = { doc, pages -> pdfOps.extractStampAnnotations(doc, pages) },
            extractFormFieldsForPages = { doc, pages ->
                scopedFormPages.add(pages)
                pdfOps.getAcroFormFields(doc, pages)
            },
        )

        val now = System.currentTimeMillis()
        val docItem = PdfDocument(
            id = "acro_scoped_1",
            name = "acroform_scoped_4pages.pdf",
            filePath = pdfFile.absolutePath,
            pageCount = 4,
            sizeBytes = pdfFile.length(),
            addedAt = now,
            modifiedAt = now,
        )

        viewModel.openEditor(docItem)
        awaitCondition {
            val st = viewModel.editor.value
            !st.isLoading && st.session != null && st.formFields.size >= 3
        }
        assertEquals(1, sessionCreations.get())

        scopedFormPages.clear()
        scopedImagePages.clear()
        scopedInkPages.clear()

        // 1. Single-page AcroForm edit -> reloads ONLY forms on page {0}, keeps session alive.
        val okSingle = viewModel.fillAcroFormFieldAwait("single_field", "Alice")
        assertTrue(okSingle)
        assertEquals(1, sessionCreations.get())
        assertEquals(listOf(setOf(0)), scopedFormPages.toList())
        assertTrue("Non-form domains should not reload on AcroForm fill", scopedImagePages.isEmpty())
        assertTrue("Non-form domains should not reload on AcroForm fill", scopedInkPages.isEmpty())
        assertEquals("Alice", viewModel.editor.value.formFields.first { it.fullyQualifiedName == "single_field" }.value)

        // Undo / redo single-page AcroForm edit -> still scoped to {0} and FORMS domain only.
        scopedFormPages.clear()
        viewModel.undo()
        awaitCondition {
            !viewModel.editor.value.isLoading &&
                viewModel.editor.value.formFields.first { it.fullyQualifiedName == "single_field" }.value.isEmpty()
        }
        assertEquals(listOf(setOf(0)), scopedFormPages.toList())
        assertTrue(scopedImagePages.isEmpty())

        scopedFormPages.clear()
        viewModel.redo()
        awaitCondition {
            !viewModel.editor.value.isLoading &&
                viewModel.editor.value.formFields.first { it.fullyQualifiedName == "single_field" }.value == "Alice"
        }
        assertEquals(listOf(setOf(0)), scopedFormPages.toList())
        assertTrue(scopedImagePages.isEmpty())

        // 2. Multi-page shared field -> reloads ONLY forms on pages {1, 2}.
        scopedFormPages.clear()
        val okShared = viewModel.fillAcroFormFieldAwait("shared_field", "SharedValue")
        assertTrue(okShared)
        assertEquals(listOf(setOf(1, 2)), scopedFormPages.toList())
        assertTrue(scopedImagePages.isEmpty())
        val sharedValues = viewModel.editor.value.formFields
            .filter { it.fullyQualifiedName == "shared_field" }
            .map { it.value }
        assertEquals(listOf("SharedValue", "SharedValue"), sharedValues)

        // Undo multi-page shared field -> scoped to {1, 2}.
        scopedFormPages.clear()
        viewModel.undo()
        awaitCondition {
            !viewModel.editor.value.isLoading &&
                viewModel.editor.value.formFields
                    .filter { it.fullyQualifiedName == "shared_field" }
                    .all { it.value.isEmpty() }
        }
        assertEquals(listOf(setOf(1, 2)), scopedFormPages.toList())

        // 3. Unindexed field name -> safely falls back to full reload (no crash).
        scopedFormPages.clear()
        viewModel.fillAcroFormFieldAwait("nonexistent_unindexed_field", "FallbackVal")
        assertEquals(1, sessionCreations.get())

        // 4. Bulk reset clears all mutable fields in a single undo step and scopes reload to FORMS pages.
        assertTrue(viewModel.fillAcroFormFieldAwait("single_field", "Alice"))
        assertTrue(viewModel.fillAcroFormFieldAwait("shared_field", "SharedValue"))
        scopedFormPages.clear()
        scopedImagePages.clear()
        scopedInkPages.clear()

        val resetOk = viewModel.resetAllFormFieldsAwait()
        assertTrue("Expected resetAllFormFieldsAwait to succeed", resetOk)
        assertTrue("Non-form domains should not reload on bulk form reset", scopedImagePages.isEmpty())
        assertTrue("Non-form domains should not reload on bulk form reset", scopedInkPages.isEmpty())
        assertEquals(listOf(setOf(0, 1, 2)), scopedFormPages.toList())
        assertTrue(viewModel.editor.value.formFields.all { it.value.isEmpty() })

        // Single undo restores BOTH single_field and shared_field simultaneously.
        viewModel.undo()
        awaitCondition {
            !viewModel.editor.value.isLoading &&
                viewModel.editor.value.formFields.first { it.fullyQualifiedName == "single_field" }.value == "Alice" &&
                viewModel.editor.value.formFields
                    .filter { it.fullyQualifiedName == "shared_field" }
                    .all { it.value == "SharedValue" }
        }

        // Calling resetAllFormFieldsAwait on an already-clean form returns false without pushing a no-op undo.
        assertTrue(viewModel.resetAllFormFieldsAwait())
        val undoBeforeNoOp = viewModel.editor.value.canUndo
        assertFalse(viewModel.resetAllFormFieldsAwait())
        assertEquals(undoBeforeNoOp, viewModel.editor.value.canUndo)

        viewModel.closeEditor()
    }

    @Test
    fun rustEditingBackend_fairSessionLock_preemptsBackgroundLoopForInteractiveCaller() {
        val file = tempFolder.newFile("fair_lock.pdf").apply { writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46)) }
        val page0Started = CountDownLatch(1)
        val pagesExtractedBeforeInteractive = AtomicInteger(0)
        val interactiveCompleted = CountDownLatch(1)
        val interactivePageOrder = AtomicInteger(-1)
        val bgCounter = AtomicInteger(0)

        val fakeNativeSession = object : NativePdfSession {
            override fun pageCount(): Int = 10

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> {
                if (pageIndex == 0) {
                    page0Started.countDown()
                }
                if (pageIndex == 99) {
                    interactivePageOrder.set(bgCounter.get())
                    interactiveCompleted.countDown()
                    return emptyList()
                }
                Thread.sleep(30)
                bgCounter.incrementAndGet()
                return emptyList()
            }

            override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult =
                SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs =
                NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(
                pageIndex: Int,
                nodeId: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun replaceText(
                pageIndex: Int,
                nodeId: String,
                newText: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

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
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(
                pageIndex: Int,
                nodeId: String,
                fillArgb: Int?,
                strokeArgb: Int?,
                strokeWidthPt: Float?,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun transformNode(
                pageIndex: Int,
                nodeId: String,
                dxPt: Float,
                dyPt: Float,
                scaleX: Float,
                scaleY: Float,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun deleteNode(
                pageIndex: Int,
                nodeId: String,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun redactRegion(
                pageIndex: Int,
                rectPt: PdfRect,
                fillColorArgb: Int,
                timestampMs: Long,
            ): NativeRedactionResult = NativeRedactionResult(
                SceneMutationResult(1L, pageIndex, 0, null, false, false),
                0,
            )

            override fun compileSave(mode: SaveMode): ByteArray = ByteArray(0)

            override fun compilePreviewPage(pageIndex: Int): NativePagePreview =
                NativePagePreview(revision = 1L, pageIndex = pageIndex, pdfBytes = ByteArray(0))

            override fun checkTextCollision(pageIndex: Int, nodeId: String): String? = null

            override fun close() = Unit
        }

        val backend = RustPdfEditingBackend(
            sessionFactory = NativePdfSessionFactory { fakeNativeSession },
        )

        val bgThread = Thread {
            for (p in 0 until 10) {
                backend.extractTextBlocksForPage(file, p)
            }
        }
        bgThread.start()
        assertTrue(page0Started.await(5, TimeUnit.SECONDS))

        // Wait slightly so bgThread is inside page 0, then enqueue interactive caller on fair lock.
        Thread.sleep(5)
        val interactiveThread = Thread {
            backend.extractTextBlocksForPage(file, 99)
        }
        interactiveThread.start()

        assertTrue(interactiveCompleted.await(5, TimeUnit.SECONDS))
        pagesExtractedBeforeInteractive.set(interactivePageOrder.get())
        bgThread.join(5_000)
        interactiveThread.join(5_000)

        assertTrue(
            "Fair ReentrantLock(true) must let interactive caller preempt background loop promptly, " +
                "but ${pagesExtractedBeforeInteractive.get()} pages ran first",
            pagesExtractedBeforeInteractive.get() <= 3,
        )
        backend.close()
    }

    @Test
    fun backgroundHydration_skipsInitialPageAndCancelsCleanlyBetweenPages() {
        val pdfFile = buildMultiPageAcroFormPdf("hydration_cancel_4pages.pdf")
        val extractedPages = CopyOnWriteArrayList<Int>()
        val page1Started = CountDownLatch(1)
        val allowPage1Finish = CountDownLatch(1)

        val fakeNativeSession = object : NativePdfSession {
            override fun pageCount(): Int = 4

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> {
                extractedPages.add(pageIndex)
                if (pageIndex == 1) {
                    page1Started.countDown()
                    allowPage1Finish.await(3, TimeUnit.SECONDS)
                }
                return emptyList()
            }

            override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult =
                SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs =
                NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(
                pageIndex: Int,
                nodeId: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun replaceText(
                pageIndex: Int,
                nodeId: String,
                newText: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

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
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(
                pageIndex: Int,
                nodeId: String,
                fillArgb: Int?,
                strokeArgb: Int?,
                strokeWidthPt: Float?,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun transformNode(
                pageIndex: Int,
                nodeId: String,
                dxPt: Float,
                dyPt: Float,
                scaleX: Float,
                scaleY: Float,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun deleteNode(
                pageIndex: Int,
                nodeId: String,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(1L, pageIndex, 0, null, false, false)

            override fun redactRegion(
                pageIndex: Int,
                rectPt: PdfRect,
                fillColorArgb: Int,
                timestampMs: Long,
            ): NativeRedactionResult = NativeRedactionResult(
                SceneMutationResult(1L, pageIndex, 0, null, false, false),
                0,
            )

            override fun compileSave(mode: SaveMode): ByteArray = ByteArray(0)

            override fun compilePreviewPage(pageIndex: Int): NativePagePreview =
                NativePagePreview(revision = 1L, pageIndex = pageIndex, pdfBytes = ByteArray(0))

            override fun checkTextCollision(pageIndex: Int, nodeId: String): String? = null

            override fun close() = Unit
        }

        val viewModel = AppViewModel(app)
        val fakeBackend = CountingFakePdfBackend()
        viewModel.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = fakeBackend, textBackend = null)
        }
        viewModel.rustBackendOverride = RustPdfEditingBackend(
            sessionFactory = NativePdfSessionFactory { fakeNativeSession },
        )

        val now = System.currentTimeMillis()
        val docItem = PdfDocument(
            id = "hydration_cancel_1",
            name = "hydration_cancel_4pages.pdf",
            filePath = pdfFile.absolutePath,
            pageCount = 4,
            sizeBytes = pdfFile.length(),
            addedAt = now,
            modifiedAt = now,
        )

        viewModel.openEditor(docItem)
        assertTrue("Background hydration should reach page 1", page1Started.await(10, TimeUnit.SECONDS))

        // Page 0 was extracted during initial progressive open and must NOT be re-extracted by hydration.
        assertEquals(1, extractedPages.count { it == 0 })

        // Close editor while page 1 is in flight -> cancels hydration job cleanly before pages 2 & 3.
        viewModel.closeEditor()
        awaitCondition {
            val job = viewModel.hydrationJob
            job == null || !job.isActive
        }
        allowPage1Finish.countDown()
        awaitCondition { viewModel.editor.value.doc == null }
        Thread.sleep(50)

        assertFalse("Page 2 must not be extracted after hydration cancellation", extractedPages.contains(2))
        assertFalse("Page 3 must not be extracted after hydration cancellation", extractedPages.contains(3))
    }
}
