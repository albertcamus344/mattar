package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PageTemplate
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppViewModelViewportAndOffLockSaveTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        File(app.filesDir, "documents").deleteRecursively()
        File(app.filesDir, "trash").deleteRecursively()
        File(app.filesDir, "documents.json").delete()
        File(app.filesDir, "documents.json.bak").delete()
        File(app.filesDir, "snapshots").deleteRecursively()
        File(app.filesDir, "working").deleteRecursively()
    }

    private suspend fun newTestViewModel(): AppViewModel {
        val vm = AppViewModel(app)
        withTimeout(10_000L) { vm.libraryLoaded.first { it } }
        vm.deferredMaintenanceJob?.cancel()
        val fakeBackend = FakePdfBackend()
        vm.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = fakeBackend, textBackend = null)
        }
        return vm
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

    private fun buildMultiPagePdf(name: String, pages: Int = 3): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            repeat(pages) { idx ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Page ${idx + 1} of $name")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private suspend fun openAndAwaitReady(
        vm: AppViewModel,
        doc: PdfDocument,
        mode: EditorMode = EditorMode.Edit,
    ) {
        vm.openEditor(doc, mode = mode)
        withTimeout(10_000L) {
            vm.editor.first { it.doc?.id == doc.id && !it.isLoading && it.session != null }
        }
    }

    @Test
    fun updateActiveTabViewportState_completesWithoutBlockingWhenGlobalLockHeld() = runBlocking {
        val vm = newTestViewModel()
        val lockAcquired = CountDownLatch(1)
        val releaseLock = CountDownLatch(1)
        val holderThread = Thread {
            synchronized(vm.lockForTest) {
                lockAcquired.countDown()
                releaseLock.await(5, TimeUnit.SECONDS)
            }
        }
        holderThread.start()
        try {
            assertTrue(lockAcquired.await(2, TimeUnit.SECONDS))
            val completed = AtomicBoolean(false)
            val writerThread = Thread {
                vm.updateActiveTabViewportState(
                    docId = "doc-lock-free",
                    currentPage = 3,
                    scrollOffset = 420,
                    zoom = 2.25f,
                    horizontalScroll = 96,
                )
                completed.set(true)
            }
            writerThread.start()
            writerThread.join(1_500L)
            assertTrue("updateActiveTabViewportState must not block on AppViewModel.lock", completed.get())
            val stored = vm.tabViewportStates["doc-lock-free"]
            assertNotNull(stored)
            assertEquals(3, stored?.currentPage)
            assertEquals(420, stored?.scrollOffset)
            assertEquals(2.25f, stored?.zoom ?: 0f, 0.001f)
            assertEquals(96, stored?.horizontalScroll)
        } finally {
            releaseLock.countDown()
            holderThread.join(2_000L)
        }
    }

    @Test
    fun viewportState_persistsAcrossTabSwitchHydrationAndCleansUpOnCloseAndDelete() = runBlocking {
        val vm = newTestViewModel()
        val doc1 = requireNotNull(vm.store.createTemplateDocument(name = "One", template = PageTemplate.BLANK, pageCount = 4))
        val doc2 = requireNotNull(vm.store.createTemplateDocument(name = "Two", template = PageTemplate.BLANK, pageCount = 4))
        val doc3 = requireNotNull(vm.store.createTemplateDocument(name = "Three", template = PageTemplate.BLANK, pageCount = 4))

        openAndAwaitReady(vm, doc1, EditorMode.Read)
        vm.updateActiveTabViewportState(
            docId = doc1.id,
            currentPage = 2,
            scrollOffset = 250,
            zoom = 1.8f,
            horizontalScroll = 44,
        )

        // Open doc2 -> parks doc1 with live viewport state
        openAndAwaitReady(vm, doc2, EditorMode.Read)
        vm.updateActiveTabViewportState(
            docId = doc2.id,
            currentPage = 1,
            scrollOffset = 120,
            zoom = 1.4f,
            horizontalScroll = 18,
        )

        // Switch back to doc1 -> hydrates exact viewport coordinates
        vm.switchToTab(doc1.id)
        withTimeout(10_000L) {
            vm.editor.first { it.doc?.id == doc1.id && !it.isLoading && it.session != null }
        }
        assertEquals(2, vm.editor.value.initialPage)
        assertEquals(250, vm.editor.value.restoredScrollOffset)
        assertEquals(1.8f, vm.editor.value.restoredZoom, 0.001f)
        assertEquals(44, vm.editor.value.restoredHorizontalScroll)

        // Closing doc2 cleans up its viewport map entry
        assertTrue(vm.closeTabAwait(doc2.id, flushAutoSave = false, discardDirty = true))
        assertNull(vm.tabViewportStates[doc2.id])

        // Open doc3 and delete it -> cleans up its viewport map entry
        openAndAwaitReady(vm, doc3, EditorMode.Read)
        vm.updateActiveTabViewportState(docId = doc3.id, currentPage = 1, scrollOffset = 50)
        assertNotNull(vm.tabViewportStates[doc3.id])
        vm.deleteDocument(doc3)
        com.mattar.app.testing.awaitCondition(timeoutMs = 10_000L) {
            !vm.tabViewportStates.containsKey(doc3.id)
        }
        assertNull(vm.tabViewportStates[doc3.id])

        // Close remaining active tab
        assertTrue(vm.closeTabAwait(doc1.id, flushAutoSave = false, discardDirty = true))
        assertNull(vm.tabViewportStates[doc1.id])
    }

    @Test
    fun offLockAutoSave_doesNotStallMutationsAndPreservesDirtyOnConcurrentEdit() = runBlocking {
        val vm = newTestViewModel()
        vm.prefsStore.updateProfile { it.copy(autoSaveEnabled = true) }
        vm.autoSaveDebounceMs = 60_000L

        val doc = requireNotNull(vm.store.createTemplateDocument(name = "Race", template = PageTemplate.BLANK, pageCount = 2))
        openAndAwaitReady(vm, doc, EditorMode.Edit)

        // Make initial edit so doc is dirty
        vm.rotatePage(0, 90)
        withTimeout(10_000L) {
            vm.editor.first { it.doc?.id == doc.id && it.dirty && it.version > 0 }
        }
        val versionBeforeSave = vm.editor.value.version

        val saveEnteredPhase2 = CompletableDeferred<Unit>()
        val allowSaveToFinish = CompletableDeferred<Unit>()
        vm.onBeforeOffLockPersistHook = { docId ->
            if (docId == doc.id && !saveEnteredPhase2.isCompleted) {
                saveEnteredPhase2.complete(Unit)
                allowSaveToFinish.await()
            }
        }

        val saveDeferred = async(Dispatchers.IO) {
            vm.saveEditorDetailedAwait(silent = true)
        }

        // Wait until off-lock Phase 2 has started
        withTimeout(5_000L) { saveEnteredPhase2.await() }
        assertTrue("Silent active save should mark isAutoSaving", vm.editor.value.isAutoSaving)

        // While Phase 2 I/O is paused, perform a concurrent editor mutation (must NOT stall on lock)
        vm.rotatePage(0, 90)
        withTimeout(5_000L) {
            vm.editor.first { it.version > versionBeforeSave }
        }
        assertTrue("Concurrent edit must advance version while save is in flight", vm.editor.value.version > versionBeforeSave)

        // Let the first off-lock save complete
        allowSaveToFinish.complete(Unit)
        val saveResult = withTimeout(10_000L) { saveDeferred.await() }
        assertTrue(saveResult.savedLocally)

        // Because a concurrent edit arrived during Phase 2, dirty MUST remain true and isAutoSaving cleared
        assertTrue("Concurrent edit must keep dirty = true", vm.editor.value.dirty)
        assertFalse("isAutoSaving should be cleared after Phase 3", vm.editor.value.isAutoSaving)

        // Clean up hook and close
        vm.onBeforeOffLockPersistHook = null
        assertTrue(vm.closeTabAwait(doc.id, flushAutoSave = false, discardDirty = true))
    }

    @Test
    fun closeTabAwait_waitsForPerDocSaveMutexBeforeDeletingWorkingFile() = runBlocking {
        val vm = newTestViewModel()
        vm.prefsStore.updateProfile { it.copy(autoSaveEnabled = false) }

        val doc = requireNotNull(vm.store.createTemplateDocument(name = "MutexClose", template = PageTemplate.BLANK, pageCount = 1))
        openAndAwaitReady(vm, doc, EditorMode.Edit)
        vm.rotatePage(0, 90)
        withTimeout(10_000L) {
            vm.editor.first { it.doc?.id == doc.id && it.dirty }
        }
        val workingFile = vm.editor.value.workingFile
        assertNotNull(workingFile)
        assertTrue(workingFile?.exists() == true)

        val saveEnteredPhase2 = CompletableDeferred<Unit>()
        val allowSaveToFinish = CompletableDeferred<Unit>()
        vm.onBeforeOffLockPersistHook = { docId ->
            if (docId == doc.id && !saveEnteredPhase2.isCompleted) {
                saveEnteredPhase2.complete(Unit)
                allowSaveToFinish.await()
            }
        }

        val saveDeferred = async(Dispatchers.IO) {
            vm.saveEditorDetailedAwait(silent = true)
        }
        withTimeout(5_000L) { saveEnteredPhase2.await() }

        // Start closing the tab while save is in Phase 2
        val closeStarted = CompletableDeferred<Unit>()
        val closeDeferred = async(Dispatchers.IO) {
            closeStarted.complete(Unit)
            vm.closeTabAwait(doc.id, flushAutoSave = false, discardDirty = true)
        }

        // Confirm closeTabAwait started and remains blocked on the per-doc save mutex
        withTimeout(5_000L) { closeStarted.await() }
        kotlinx.coroutines.yield()
        assertFalse("closeTabAwait must wait for in-flight save mutex", closeDeferred.isCompleted)
        assertTrue("workingFile must not be deleted while save holds mutex", workingFile?.exists() == true)

        // Release save -> save completes, then closeTabAwait proceeds and deletes workingFile
        allowSaveToFinish.complete(Unit)
        assertTrue(withTimeout(10_000L) { saveDeferred.await() }.savedLocally)
        assertTrue(withTimeout(10_000L) { closeDeferred.await() })
        assertFalse("workingFile should be deleted after discard close", workingFile?.exists() == true)
        vm.onBeforeOffLockPersistHook = null
    }
}
