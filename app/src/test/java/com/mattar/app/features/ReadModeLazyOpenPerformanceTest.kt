package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.DocumentMetadata
import com.mattar.app.model.EditorMode
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfOutlineItem
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfRect
import com.mattar.app.pdf.EditorMetadataLoader
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.mattar.app.pdf.PdfPasswordHelper
import com.mattar.app.pdf.scene.NativeLayerPreviewPdfs
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.NativeRedactionResult
import com.mattar.app.pdf.scene.NativeTextNode
import com.mattar.app.pdf.scene.NativeVectorNode
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pdf.scene.SaveMode
import com.mattar.app.pdf.scene.SceneMutationResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReadModeLazyOpenPerformanceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        File(app.filesDir, "working").deleteRecursively()
        File(app.filesDir, "snapshots").deleteRecursively()
    }

    private class CountingFakePdfNativeBackend(private val pageCount: Int) : PdfNativeBackend {
        val readPageInfoCalls = CopyOnWriteArrayList<Int>()

        override fun openDocument(file: File): PdfNativeDocument = object : PdfNativeDocument {
            override fun getPageCount(): Int = pageCount

            override fun readPageInfo(index: Int): PdfPageInfo {
                readPageInfoCalls.add(index)
                return PdfPageInfo(index = index, widthPt = 595f, heightPt = 842f)
            }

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

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument =
            throw UnsupportedOperationException("Not used in test")
    }

    private class CountingNativePdfSession(
        private val totalPages: Int,
    ) : NativePdfSession {
        val listTextCalls = CopyOnWriteArrayList<Int>()
        val listVectorCalls = CopyOnWriteArrayList<Int>()

        override fun pageCount(): Int = totalPages

        override fun listTextNodes(pageIndex: Int): List<NativeTextNode> {
            listTextCalls.add(pageIndex)
            return listOf(
                NativeTextNode(
                    id = "txt_p$pageIndex",
                    pageIndex = pageIndex,
                    text = "Page ${pageIndex + 1} hello world",
                    leftPt = 72f,
                    topPt = 100f,
                    rightPt = 280f,
                    bottomPt = 120f,
                    pageWidthPt = 595f,
                    pageHeightPt = 842f,
                    fontKey = "F1",
                    fontFamily = "Helvetica",
                    fontSizePt = 12f,
                    colorArgb = 0xFF000000.toInt(),
                    isBold = false,
                    isItalic = false,
                ),
            )
        }

        override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> {
            listVectorCalls.add(pageIndex)
            return listOf(
                NativeVectorNode(
                    id = "vec_p$pageIndex",
                    pageIndex = pageIndex,
                    leftPt = 10f,
                    topPt = 20f,
                    rightPt = 100f,
                    bottomPt = 80f,
                    fillColorArgb = 0xFF0000FF.toInt(),
                    strokeColorArgb = null,
                    strokeWidthPt = 1f,
                ),
            )
        }

        override fun extractPageText(pageIndex: Int): String = "Page ${pageIndex + 1} hello world"

        override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult =
            throw UnsupportedOperationException("Not used in test")

        override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs =
            throw UnsupportedOperationException("Not used in test")

        override fun setSelection(
            pageIndex: Int,
            nodeId: String,
            caretIndex: Int,
            selectionStart: Int?,
            selectionEnd: Int?,
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

        override fun replaceText(
            pageIndex: Int,
            nodeId: String,
            newText: String,
            caretIndex: Int,
            selectionStart: Int?,
            selectionEnd: Int?,
            timestampMs: Long,
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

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
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

        override fun transformNode(
            pageIndex: Int,
            nodeId: String,
            dxPt: Float,
            dyPt: Float,
            scaleX: Float,
            scaleY: Float,
            timestampMs: Long,
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

        override fun deleteNode(
            pageIndex: Int,
            nodeId: String,
            timestampMs: Long,
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

        override fun recolorVectorNode(
            pageIndex: Int,
            nodeId: String,
            fillArgb: Int?,
            strokeArgb: Int?,
            strokeWidthPt: Float?,
            timestampMs: Long,
        ): SceneMutationResult = throw UnsupportedOperationException("Not used in test")

        override fun redactRegion(
            pageIndex: Int,
            rectPt: PdfRect,
            fillColorArgb: Int,
            timestampMs: Long,
        ): NativeRedactionResult = throw UnsupportedOperationException("Not used in test")

        override fun compileSave(mode: SaveMode): ByteArray = ByteArray(0)

        override fun close() {}
    }

    private fun buildTestPdf(name: String, pageCount: Int, padToBytes: Long = 0L): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            repeat(pageCount) { idx ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                if (idx == 0) {
                    PDPageContentStream(doc, page).use { cs ->
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA, 12f)
                        cs.newLineAtOffset(72f, 700f)
                        cs.showText("Read mode benchmark page 1")
                        cs.endText()
                    }
                }
            }
            doc.save(file)
        }
        if (padToBytes > file.length()) {
            // Append PDF comment padding bytes so the file stays valid while exercising copy I/O size.
            RandomAccessFile(file, "rw").use { raf ->
                val targetLen = padToBytes
                raf.seek(raf.length())
                val chunk = ByteArray(64 * 1024) { ' '.code.toByte() }
                chunk[0] = '\n'.code.toByte()
                chunk[1] = '%'.code.toByte()
                while (raf.length() < targetLen) {
                    val remaining = (targetLen - raf.length()).toInt().coerceAtMost(chunk.size)
                    raf.write(chunk, 0, remaining)
                }
            }
        }
        return file
    }

    private fun createDocument(id: String, file: File, pageCount: Int, isEncrypted: Boolean = false): PdfDocument {
        val now = System.currentTimeMillis()
        return PdfDocument(
            id = id,
            name = file.name,
            filePath = file.absolutePath,
            pageCount = pageCount,
            sizeBytes = file.length(),
            addedAt = now,
            modifiedAt = now,
            isEncrypted = isEncrypted,
        )
    }

    private fun workingFilesInCache(): List<File> {
        val root = File(app.filesDir, "working")
        if (!root.exists()) return emptyList()
        return root.walkTopDown().filter { it.isFile }.toList()
    }

    private fun awaitCondition(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        com.mattar.app.testing.awaitCondition(
            timeoutMs = timeoutMs,
            predicate = predicate,
        )
    }

    @Test
    fun benchmark20Mb100PageReadModeOpenSkipsCopyRustSessionAndEditorHydration() {
        val pageCount = 100
        val targetBytes = 20L * 1024L * 1024L
        val pdfFile = buildTestPdf("benchmark_20mb_100p.pdf", pageCount = pageCount, padToBytes = targetBytes)
        assertTrue("Benchmark PDF should be >= 20 MB", pdfFile.length() >= targetBytes)

        // 1. Measure Read mode open
        val readEnsureSessionCount = AtomicInteger(0)
        val readMetadataLoadCount = AtomicInteger(0)
        val readNativeSession = CountingNativePdfSession(pageCount)
        val readPdfBackend = CountingFakePdfNativeBackend(pageCount)

        val readVm = AppViewModel(app)
        readVm.rustBackendOverride = RustPdfEditingBackend(
            NativePdfSessionFactory { bytes ->
                if (bytes.size.toLong() == pdfFile.length()) {
                    readEnsureSessionCount.incrementAndGet()
                }
                readNativeSession
            },
        )
        val readsDuringSessionInit = AtomicInteger(-1)
        readVm.editorSessionWithPreloadFactory = { file, preloadPages ->
            PdfDocumentSession(
                file = file,
                backend = readPdfBackend,
                textBackend = null,
                preloadPages = preloadPages,
            ).also {
                readsDuringSessionInit.set(readPdfBackend.readPageInfoCalls.size)
            }
        }
        readVm.metadataLoader = EditorMetadataLoader(
            documentLoader = { file ->
                readMetadataLoadCount.incrementAndGet()
                PdfBoxMemory.load(file)
            },
            extractImages = { emptyList() },
            extractInk = { emptyList() },
            extractShapes = { emptyList() },
            extractStamps = { emptyList() },
            extractFormFields = { emptyList() },
        )

        val doc = createDocument("bench_20mb_100p", pdfFile, pageCount)
        awaitCondition { readVm.libraryLoaded.value && readVm.deferredMaintenanceJob != null }
        runBlocking { readVm.deferredMaintenanceJob?.join() }
        readEnsureSessionCount.set(0)
        readMetadataLoadCount.set(0)
        readNativeSession.listVectorCalls.clear()
        readPdfBackend.readPageInfoCalls.clear()

        val readStartNs = System.nanoTime()
        readVm.openEditor(doc, mode = EditorMode.Read, initialPage = 0)
        awaitCondition {
            val s = readVm.editor.value
            !s.isLoading && s.session != null
        }
        val readOpenMs = (System.nanoTime() - readStartNs) / 1_000_000.0
        val readState = readVm.editor.value
        val workFilesAfterRead = workingFilesInCache()
        val bytesCopiedInRead = workFilesAfterRead.sumOf { it.length() }

        // Read mode open assertions
        assertEquals(EditorMode.Read, readState.mode)
        assertFalse("Unencrypted Read mode must not own a working copy", readState.workingFileOwned)
        assertFalse("Unencrypted Read mode must defer editor hydration", readState.isEditorHydrated)
        assertEquals("Unencrypted Read mode must open doc.file directly", pdfFile, readState.workingFile)
        assertEquals("Read mode must write 0 files to workDir", 0, workFilesAfterRead.size)
        assertEquals("Read mode must copy 0 bytes to workDir", 0L, bytesCopiedInRead)
        assertEquals("Read mode must invoke ensureSession 0 times", 0, readEnsureSessionCount.get())
        assertEquals("Read mode must invoke listVectorNodes 0 times", 0, readNativeSession.listVectorCalls.size)
        assertEquals("Read mode must invoke EditorMetadataLoader.load 0 times", 0, readMetadataLoadCount.get())
        assertTrue(
            "Read mode must preload at most 3 pages during session open before isLoading=false, got ${readsDuringSessionInit.get()}",
            readsDuringSessionInit.get() in 1..PdfDocumentSession.EAGER_PRELOAD_THRESHOLD,
        )

        // Wait for background dimension hydration (which must NOT trigger Rust or metadata hydration)
        awaitCondition { readVm.hydrationJob != null && readVm.hydrationJob?.isCompleted == true }
        assertEquals(0, readEnsureSessionCount.get())
        assertEquals(0, readNativeSession.listVectorCalls.size)
        assertEquals(0, readMetadataLoadCount.get())
        assertEquals(0, workingFilesInCache().size)

        // Closing Read mode must NEVER delete doc.file
        readVm.closeEditor()
        awaitCondition { readVm.editor.value.doc == null && readVm.editor.value.session == null }
        assertTrue("Closing Read mode must never delete doc.file", pdfFile.exists())

        // 2. Compare against Edit mode open on the same 20 MB / 100-page PDF
        val editEnsureSessionCount = AtomicInteger(0)
        val editNativeSession = CountingNativePdfSession(pageCount)
        val editPdfBackend = CountingFakePdfNativeBackend(pageCount)
        val editVm = AppViewModel(app)
        runBlocking {
            kotlinx.coroutines.withTimeout(10_000L) { editVm.libraryLoaded.first { it } }
            kotlinx.coroutines.withTimeout(10_000L) { editVm.deferredMaintenanceJob?.join() }
        }
        editVm.rustBackendOverride = RustPdfEditingBackend(
            NativePdfSessionFactory { bytes ->
                if (bytes.size.toLong() == pdfFile.length()) {
                    editEnsureSessionCount.incrementAndGet()
                }
                editNativeSession
            },
        )
        editVm.editorSessionWithPreloadFactory = { file, preloadPages ->
            PdfDocumentSession(
                file = file,
                backend = editPdfBackend,
                textBackend = null,
                preloadPages = preloadPages,
            )
        }
        editVm.metadataLoader = EditorMetadataLoader(
            documentLoader = { file -> PdfBoxMemory.load(file) },
            extractImages = { emptyList() },
            extractInk = { emptyList() },
            extractShapes = { emptyList() },
            extractStamps = { emptyList() },
            extractFormFields = { emptyList() },
        )

        val editStartNs = System.nanoTime()
        editVm.openEditor(doc, mode = EditorMode.Edit, initialPage = 0)
        awaitCondition {
            val s = editVm.editor.value
            !s.isLoading && s.session != null
        }
        val editOpenMs = (System.nanoTime() - editStartNs) / 1_000_000.0
        val editBytesCopied = workingFilesInCache().sumOf { it.length() }

        println(
            (
                "20MB/100p open benchmark: Read=%.2fms (copied=%dB, ensureSession=%d, vectors=%d, metadata=%d) " +
                    "vs Edit=%.2fms (copied=%dB, ensureSession=%d)"
            ).format(
                readOpenMs,
                bytesCopiedInRead,
                readEnsureSessionCount.get(),
                readNativeSession.listVectorCalls.size,
                readMetadataLoadCount.get(),
                editOpenMs,
                editBytesCopied,
                editEnsureSessionCount.get(),
            ),
        )
        assertTrue("Edit mode must create an owned working copy", editVm.editor.value.workingFileOwned)
        assertTrue("Edit mode must copy the 20MB PDF into workDir", editBytesCopied >= targetBytes)
        assertEquals(1, editEnsureSessionCount.get())
        editVm.closeEditor()
    }

    @Test
    fun setModePromotesLazilyAndDiscardReturnsToZeroCopyReadModeWithoutDeletingDocFile() {
        val pageCount = 6
        val pdfFile = buildTestPdf("promote_and_discard.pdf", pageCount = pageCount)
        val ensureSessionCount = AtomicInteger(0)
        val metadataFullLoads = AtomicInteger(0)
        val nativeSession = CountingNativePdfSession(pageCount)
        val pdfBackend = CountingFakePdfNativeBackend(pageCount)

        val vm = AppViewModel(app)
        vm.rustBackendOverride = RustPdfEditingBackend(
            NativePdfSessionFactory { bytes ->
                if (bytes.size.toLong() == pdfFile.length()) {
                    ensureSessionCount.incrementAndGet()
                }
                nativeSession
            },
        )
        vm.editorSessionWithPreloadFactory = { file, preloadPages ->
            PdfDocumentSession(file = file, backend = pdfBackend, textBackend = null, preloadPages = preloadPages)
        }
        vm.metadataLoader = EditorMetadataLoader(
            documentLoader = { file ->
                metadataFullLoads.incrementAndGet()
                PdfBoxMemory.load(file)
            },
            extractImages = { emptyList() },
            extractInk = { emptyList() },
            extractShapes = { emptyList() },
            extractStamps = { emptyList() },
            extractFormFields = { emptyList() },
        )

        val doc = createDocument("doc_promote", pdfFile, pageCount)
        awaitCondition { vm.libraryLoaded.value && vm.deferredMaintenanceJob != null }
        runBlocking { vm.deferredMaintenanceJob?.join() }
        ensureSessionCount.set(0)
        metadataFullLoads.set(0)
        vm.openEditor(doc, mode = EditorMode.Read)
        awaitCondition { !vm.editor.value.isLoading && vm.editor.value.session != null }
        assertFalse(vm.editor.value.workingFileOwned)
        assertEquals(0, ensureSessionCount.get())
        assertEquals(0, workingFilesInCache().size)

        // Transitioning Read -> Edit promotes lazily, keeps dirty == false, and hydrates progressively.
        vm.setMode(EditorMode.Edit, currentPage = 2)
        awaitCondition {
            val s = vm.editor.value
            s.workingFileOwned && s.isEditorHydrated
        }
        val promotedState = vm.editor.value
        assertEquals(EditorMode.Edit, promotedState.mode)
        assertFalse("Mode switch alone must keep dirty == false", promotedState.dirty)
        assertNotEquals(pdfFile, promotedState.workingFile)
        assertEquals(1, ensureSessionCount.get())
        assertEquals(pageCount, promotedState.vectorBlocks.size)
        assertEquals(1, metadataFullLoads.get())

        // Discarding back to Read mode reopens doc.file directly with zero new copy or editor hydration.
        val ensureBeforeDiscard = ensureSessionCount.get()
        val metadataBeforeDiscard = metadataFullLoads.get()
        val discarded = runBlocking { vm.discardChangesToReadModeAwait(currentPage = 2) }
        assertTrue(discarded)
        val afterDiscard = vm.editor.value
        assertEquals(EditorMode.Read, afterDiscard.mode)
        assertFalse(afterDiscard.dirty)
        assertFalse(afterDiscard.workingFileOwned)
        assertFalse(afterDiscard.isEditorHydrated)
        assertEquals(pdfFile, afterDiscard.workingFile)
        assertEquals(ensureBeforeDiscard, ensureSessionCount.get())
        assertEquals(metadataBeforeDiscard, metadataFullLoads.get())
        assertTrue("doc.file must remain intact after discard", pdfFile.exists())

        vm.closeEditor()
        awaitCondition { vm.editor.value.doc == null && vm.editor.value.session == null }
        assertTrue("doc.file must remain intact after close", pdfFile.exists())
    }

    @Test
    fun readModeOnDemandOutlineMetadataSearchAndSinglePageTextWorkWithoutFullHydration() {
        val pageCount = 5
        val pdfFile = buildTestPdf("ondemand_read.pdf", pageCount = pageCount)
        val fullExtractCalls = AtomicInteger(0)
        val outlineCalls = AtomicInteger(0)
        val metaCalls = AtomicInteger(0)
        val nativeSession = CountingNativePdfSession(pageCount)

        val vm = AppViewModel(app)
        vm.rustBackendOverride = RustPdfEditingBackend(NativePdfSessionFactory { nativeSession })
        vm.editorSessionWithPreloadFactory = { file, preloadPages ->
            PdfDocumentSession(
                file = file,
                backend = CountingFakePdfNativeBackend(pageCount),
                textBackend = null,
                preloadPages = preloadPages,
            )
        }
        vm.metadataLoader = EditorMetadataLoader(
            documentLoader = { file -> PdfBoxMemory.load(file) },
            extractImages = {
                fullExtractCalls.incrementAndGet()
                emptyList()
            },
            extractInk = { emptyList() },
            extractShapes = { emptyList() },
            extractStamps = { emptyList() },
            extractFormFields = { emptyList() },
            extractOutline = {
                outlineCalls.incrementAndGet()
                listOf(PdfOutlineItem(title = "Chapter 1", pageIndex = 0))
            },
            extractDocumentMetadata = {
                metaCalls.incrementAndGet()
                DocumentMetadata(title = "Lazy Read Doc")
            },
        )

        val doc = createDocument("doc_ondemand", pdfFile, pageCount)
        vm.openEditor(doc, mode = EditorMode.Read)
        awaitCondition { !vm.editor.value.isLoading && vm.editor.value.session != null }
        assertEquals(0, fullExtractCalls.get())
        assertEquals(0, outlineCalls.get())
        assertEquals(0, metaCalls.get())

        // On-demand outline
        vm.ensureOutlineLoaded()
        awaitCondition { vm.editor.value.outlineItems.isNotEmpty() }
        assertEquals(1, outlineCalls.get())
        assertEquals(0, fullExtractCalls.get())

        // On-demand document metadata
        vm.ensureDocumentMetadataLoaded()
        awaitCondition { vm.editor.value.documentMetadata != null }
        assertEquals("Lazy Read Doc", vm.editor.value.documentMetadata?.title)
        assertEquals(1, metaCalls.get())
        assertEquals(0, fullExtractCalls.get())

        // On-demand single-page text blocks (e.g. Read-mode long press on page 3)
        val page3Blocks = runBlocking { vm.loadTextBlocksForPageIfNeeded(3) }
        assertEquals(1, page3Blocks.size)
        assertEquals(listOf(3), nativeSession.listTextCalls.toList())
        assertEquals(0, fullExtractCalls.get())

        // Search works in Read mode against doc.file without promoting to an owned copy
        val hits = runBlocking { vm.search("hello") }
        assertTrue("Search should return hits in Read mode", hits.isNotEmpty())
        assertFalse("Read mode tools must not copy doc.file into workDir", vm.editor.value.workingFileOwned)
        assertEquals(0, workingFilesInCache().size)

        vm.closeEditor()
    }

    @Test
    fun encryptedPdfInReadModeDecryptsToOwnedWorkingFileButStillDefersHydration() {
        val plainPdf = buildTestPdf("plain_for_enc.pdf", pageCount = 2)
        val encryptedPdf = tempFolder.newFile("encrypted_read.pdf")
        val ok = PdfPasswordHelper.encryptFile(
            source = plainPdf,
            destination = encryptedPdf,
            config = EncryptionConfig(userPassword = "secret", ownerPassword = "secret"),
        )
        assertTrue(ok)

        val ensureSessionCount = AtomicInteger(0)
        val metadataLoads = AtomicInteger(0)
        val nativeSession = CountingNativePdfSession(2)

        val vm = AppViewModel(app)
        val sampleDocSizes = mutableSetOf<Long>()
        vm.rustBackendOverride = RustPdfEditingBackend(
            NativePdfSessionFactory { bytes ->
                if (bytes.size.toLong() !in sampleDocSizes) {
                    ensureSessionCount.incrementAndGet()
                }
                nativeSession
            },
        )
        vm.editorSessionWithPreloadFactory = { file, preloadPages ->
            PdfDocumentSession(
                file = file,
                backend = CountingFakePdfNativeBackend(2),
                textBackend = null,
                preloadPages = preloadPages,
            )
        }
        vm.metadataLoader = EditorMetadataLoader(
            documentLoader = { file ->
                metadataLoads.incrementAndGet()
                PdfBoxMemory.load(file)
            },
            extractImages = { emptyList() },
            extractInk = { emptyList() },
            extractShapes = { emptyList() },
            extractStamps = { emptyList() },
            extractFormFields = { emptyList() },
        )

        val doc = createDocument("doc_enc_read", encryptedPdf, pageCount = 2, isEncrypted = true)
        awaitCondition { vm.libraryLoaded.value && vm.deferredMaintenanceJob != null }
        runBlocking { vm.deferredMaintenanceJob?.join() }
        sampleDocSizes += vm.documents.value.map { it.file.length() }
        ensureSessionCount.set(0)
        metadataLoads.set(0)
        vm.openEditor(doc, mode = EditorMode.Read)
        awaitCondition { vm.editor.value.requiresPassword }

        vm.unlockEditorDocument("secret")
        awaitCondition {
            val s = vm.editor.value
            !s.isLoading && !s.requiresPassword && s.session != null
        }

        val state = vm.editor.value
        assertEquals(EditorMode.Read, state.mode)
        assertTrue("Encrypted PDF must decrypt to owned working file", state.workingFileOwned)
        assertNotNull(state.workingFile)
        assertNotEquals(encryptedPdf, state.workingFile)
        assertFalse("Encrypted Read mode must still defer editor hydration", state.isEditorHydrated)
        assertEquals("Encrypted Read mode must defer Rust session startup", 0, ensureSessionCount.get())
        assertEquals("Encrypted Read mode must defer metadata loading", 0, metadataLoads.get())

        vm.closeEditor()
        awaitCondition { vm.editor.value.doc == null && vm.editor.value.session == null }
        assertTrue("Encrypted source doc.file must never be deleted", encryptedPdf.exists())
    }
}
