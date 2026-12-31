package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.SafeFilePaths
import com.mattar.app.designsystem.components.LoadingOverlay
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.document.session.CommandUndoRedoJournal
import com.mattar.app.features.tools.CropRectState
import com.mattar.app.features.tools.CropToolFullScreenContent
import com.mattar.app.features.viewer.shouldPromptDestinationOnSave
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PageTemplate
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PagePreviewResult
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class Batch1ReliabilityRegressionTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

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

    private fun buildPdf(name: String, pageCount: Int = 2, password: String? = null): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            repeat(pageCount) { idx ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Page ${idx + 1}")
                    cs.endText()
                }
            }
            if (password != null) {
                val policy = StandardProtectionPolicy(password, password, AccessPermission())
                policy.encryptionKeyLength = 128
                doc.protect(policy)
            }
            doc.save(file)
        }
        return file
    }

    private fun awaitCondition(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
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
    // Item 1: CropToolScreen Reset All + batchFeedback clearing
    // -------------------------------------------------------------------------

    @Test
    fun cropToolScreen_exposesResetAllAndClearsBatchFeedbackOnReset() {
        val pdfFile = buildPdf("crop_ui.pdf", pageCount = 2)
        val doc = PdfDocument(
            id = "crop-ui-1",
            name = pdfFile.name,
            filePath = pdfFile.absolutePath,
            pageCount = 2,
            sizeBytes = pdfFile.length(),
            addedAt = 1L,
            modifiedAt = 1L,
        )
        val previewBitmap = Bitmap.createBitmap(200, 280, Bitmap.Config.ARGB_8888)
        val preview = PagePreviewResult(bitmap = previewBitmap, widthPt = 595f, heightPt = 842f)
        val customCrop = CropRectState(0.1f, 0.1f, 0.9f, 0.9f)
        val cleared = AtomicBoolean(false)
        try {
            composeRule.setContent {
                MattarTheme {
                    CropToolFullScreenContent(
                        doc = doc,
                        preview = preview,
                        cropRectsByPageExternal = mapOf(0 to customCrop, 1 to customCrop),
                        onCropRectsByPageChange = { updated -> if (updated.isEmpty()) cleared.set(true) },
                        onDismiss = {},
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("crop_reset_all_button").assertIsDisplayed()
            composeRule.onNodeWithTag("crop_reset_all_button").performClick()
            composeRule.waitForIdle()
            assertTrue("Reset all should clear all per-page crops", cleared.get())
        } finally {
            previewBitmap.recycle()
        }
    }

    // -------------------------------------------------------------------------
    // Item 2: Password unlock cancellation + empty-list guards + encrypted Split
    // -------------------------------------------------------------------------

    @Test
    fun passwordUnlockCancellation_invokesOnCancelledWithoutErrorComplete() {
        val vm = AppViewModel(app)
        runBlocking { vm.libraryLoaded.first { it } }
        val encryptedFile = buildPdf("locked_split.pdf", pageCount = 2, password = "secret")
        val doc = PdfDocument(
            id = "locked-split-1",
            name = encryptedFile.name,
            filePath = encryptedFile.absolutePath,
            pageCount = 2,
            sizeBytes = encryptedFile.length(),
            addedAt = 1L,
            modifiedAt = 1L,
            isEncrypted = true,
        )

        val cancelled = AtomicBoolean(false)
        val completed = AtomicBoolean(false)
        vm.splitDocumentByRanges(
            doc = doc,
            ranges = listOf(0..0),
            onCancelled = { cancelled.set(true) },
            onComplete = { completed.set(true) },
        )

        awaitCondition { vm.passwordPrompt.value != null }
        vm.dismissToolPasswordPrompt()

        assertTrue("onCancelled should be called when password prompt is dismissed", cancelled.get())
        assertFalse("onComplete should not be called when onCancelled is provided", completed.get())
        assertNull(vm.passwordPrompt.value)
    }

    @Test
    fun emptyListGuards_invokeOnCompleteNullForMergeAndImages() {
        val vm = AppViewModel(app)
        runBlocking { vm.libraryLoaded.first { it } }

        val mergeCalled = AtomicBoolean(false)
        val mergeResult = AtomicReference<PdfDocument?>(null)
        vm.mergeDocumentsConfigured(
            docs = emptyList(),
            outputTitle = "empty.pdf",
            onComplete = { doc ->
                mergeResult.set(doc)
                mergeCalled.set(true)
            },
        )
        assertTrue("mergeDocumentsConfigured(emptyList()) must invoke onComplete", mergeCalled.get())
        assertNull(mergeResult.get())

        val imagesCalled = AtomicBoolean(false)
        val imagesResult = AtomicReference<PdfDocument?>(null)
        vm.createPdfFromImagesConfigured(
            uris = emptyList(),
            title = "empty_img.pdf",
            pageSize = PDRectangle.A4,
            marginPt = 0f,
            onComplete = { doc ->
                imagesResult.set(doc)
                imagesCalled.set(true)
            },
        )
        assertTrue("createPdfFromImagesConfigured(emptyList()) must invoke onComplete", imagesCalled.get())
        assertNull(imagesResult.get())
    }

    @Test
    fun encryptedSplitDocumentByRanges_succeedsAfterPasswordUnlock() {
        val vm = AppViewModel(app)
        runBlocking { vm.libraryLoaded.first { it } }
        val encryptedFile = buildPdf("locked_split_ok.pdf", pageCount = 3, password = "open-sesame")
        val doc = PdfDocument(
            id = "locked-split-ok-1",
            name = encryptedFile.name,
            filePath = encryptedFile.absolutePath,
            pageCount = 3,
            sizeBytes = encryptedFile.length(),
            addedAt = 1L,
            modifiedAt = 1L,
            isEncrypted = true,
        )

        val splitOutputs = AtomicReference<List<PdfDocument>?>(null)
        vm.splitDocumentByRanges(
            doc = doc,
            ranges = listOf(0..0, 1..2),
            onComplete = { created -> splitOutputs.set(created) },
        )

        awaitCondition { vm.passwordPrompt.value != null }
        vm.submitToolPassword("open-sesame")

        awaitCondition(timeoutMs = 15_000L) { splitOutputs.get() != null }
        val created = splitOutputs.get().orEmpty()
        assertEquals("Encrypted PDF split should produce 2 range documents", 2, created.size)
        assertEquals(1, created[0].pageCount)
        assertEquals(2, created[1].pageCount)
    }

    // -------------------------------------------------------------------------
    // Item 3: Reference-counted busy overlay & back press blocking
    // -------------------------------------------------------------------------

    @Test
    fun withBusy_overlappingOperationsPreserveBusyAndRestoreStatusOnCompletionAndError() = runBlocking {
        val vm = AppViewModel(app)
        vm.libraryLoaded.first { it }
        assertFalse(vm.busy.value)
        assertEquals(AppViewModel.DEFAULT_BUSY_STATUS, vm.busyStatus.value)

        val firstEntered = CompletableDeferred<Unit>()
        val allowFirstFinish = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val allowSecondFinish = CompletableDeferred<Unit>()

        val job1 = async(Dispatchers.Default) {
            vm.withBusy("Job 1 running…") {
                firstEntered.complete(Unit)
                allowFirstFinish.await()
            }
        }
        withTimeout(5_000L) { firstEntered.await() }
        assertTrue(vm.busy.value)
        assertEquals("Job 1 running…", vm.busyStatus.value)

        val job2 = async(Dispatchers.Default) {
            runCatching {
                vm.withBusy("Job 2 failing…") {
                    secondEntered.complete(Unit)
                    allowSecondFinish.await()
                    error("boom")
                }
            }
        }
        withTimeout(5_000L) { secondEntered.await() }
        assertTrue(vm.busy.value)
        assertEquals("Job 2 failing…", vm.busyStatus.value)

        // Even when job2 throws, job1 is still active so busy remains true and status reverts to job1.
        allowSecondFinish.complete(Unit)
        job2.await()
        assertTrue("busy must stay true while job1 is still active", vm.busy.value)
        assertEquals("busyStatus must restore to active job1 status", "Job 1 running…", vm.busyStatus.value)

        // When job1 finishes, busy clears and status resets to DEFAULT_BUSY_STATUS.
        allowFirstFinish.complete(Unit)
        job1.await()
        assertFalse(vm.busy.value)
        assertEquals(AppViewModel.DEFAULT_BUSY_STATUS, vm.busyStatus.value)
    }

    @Test
    fun loadingOverlay_blockBackConsumesBackPressOnlyWhenEnabled() {
        val fallbackInvoked = AtomicBoolean(false)
        composeRule.activity.onBackPressedDispatcher.addCallback(
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    fallbackInvoked.set(true)
                }
            },
        )

        composeRule.setContent {
            MattarTheme {
                LoadingOverlay(
                    status = "Processing…",
                    delayMillis = 0L,
                    blockBack = true,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        assertFalse("Back press should be consumed when blockBack = true", fallbackInvoked.get())
    }

    // -------------------------------------------------------------------------
    // Item 4: Working & snapshot dirs under filesDir + teardown preserves dirty edits
    // -------------------------------------------------------------------------

    @Test
    fun onCleared_preservesDirtyWorkingFileAndJournalUnderFilesDir_andAutoSaveDefaultsTrue() {
        val vm = AppViewModel(app)
        runBlocking { vm.libraryLoaded.first { it } }
        assertTrue("autoSaveEnabled must default to true", vm.userProfile.value.autoSaveEnabled)
        vm.autoSaveDebounceMs = 60_000L

        val fakeBackend = FakePdfBackend()
        vm.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = fakeBackend, textBackend = null)
        }
        val store = DocumentStore(app)
        val doc = requireNotNull(store.createTemplateDocument(name = "DirtySurvival.pdf", template = PageTemplate.BLANK))

        vm.openEditor(doc)
        awaitCondition {
            val s = vm.editor.value
            !s.isLoading && s.session != null && s.workingFile != null
        }

        val workingFile = requireNotNull(vm.editor.value.workingFile)
        assertTrue(
            "Working file must live under filesDir/working, was ${workingFile.absolutePath}",
            workingFile.absolutePath.startsWith(File(app.filesDir, "working").absolutePath),
        )

        val versionBefore = vm.editor.value.version
        vm.addInkAnnotation(
            PdfInkAnnotation(
                id = "ink-dirty-survival",
                pageIndex = 0,
                paths = listOf(
                    InkPath(
                        points = listOf(InkPoint(30f, 30f), InkPoint(120f, 120f)),
                        color = 0xFF000000.toInt(),
                        strokeWidth = 2f,
                    ),
                ),
            ),
        )
        awaitCondition { vm.editor.value.version == versionBefore + 1 && vm.editor.value.dirty }

        // Invoke ViewModel.onCleared() via reflection to simulate process/lifecycle teardown.
        val onClearedMethod = AppViewModel::class.java.getDeclaredMethod("onCleared")
        onClearedMethod.isAccessible = true
        onClearedMethod.invoke(vm)

        assertTrue("Dirty working file must survive onCleared()", workingFile.exists())
        val docSnapshotDir = File(File(app.filesDir, "snapshots"), SafeFilePaths.sanitizeFileSegment(doc.id, "doc"))
        val recoveryInfo = CommandUndoRedoJournal(docSnapshotDir).readRecoveryInfo()
        assertNotNull("Recovery journal must survive onCleared() for dirty session", recoveryInfo)
        assertEquals(doc.id, recoveryInfo?.documentId)
        assertEquals(workingFile.absolutePath, recoveryInfo?.workingPdfPath)
    }

    // -------------------------------------------------------------------------
    // Item 5: Read-only linked PDF save-as fallback & prompt helper
    // -------------------------------------------------------------------------

    @Test
    fun shouldPromptDestinationOnSave_promptsForReadOnlyLinkedPdf() {
        assertTrue(
            "Read-only linked PDF must prompt destination on explicit save",
            shouldPromptDestinationOnSave(
                forceSaveEvenIfClean = true,
                needsSaveAsFallback = false,
                sourceUri = "content://com.android.providers.downloads/document/1",
                sourceWritable = false,
            ),
        )
        assertFalse(
            "Writable linked PDF should save in-place without prompting",
            shouldPromptDestinationOnSave(
                forceSaveEvenIfClean = true,
                needsSaveAsFallback = false,
                sourceUri = "content://com.android.externalstorage/document/1",
                sourceWritable = true,
            ),
        )
        assertTrue(
            "needsSaveAsFallback = true must always prompt destination",
            shouldPromptDestinationOnSave(
                forceSaveEvenIfClean = false,
                needsSaveAsFallback = true,
                sourceUri = "content://com.android.externalstorage/document/1",
                sourceWritable = true,
            ),
        )
    }

    @Test
    fun saveEditorDetailedAwait_onReadOnlyLinkedPdf_returnsNeedsSaveAsFallback() = runBlocking {
        val vm = AppViewModel(app)
        vm.libraryLoaded.first { it }
        val fakeBackend = FakePdfBackend()
        vm.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = fakeBackend, textBackend = null)
        }
        val pdfFile = buildPdf("readonly_linked.pdf", pageCount = 1)
        val readOnlyDoc = PdfDocument(
            id = "readonly-linked-1",
            name = pdfFile.name,
            filePath = pdfFile.absolutePath,
            pageCount = 1,
            sizeBytes = pdfFile.length(),
            addedAt = 1L,
            modifiedAt = 1L,
            sourceUri = "content://com.example.readonly/doc/1",
            sourceWritable = false,
        )

        vm.openEditor(readOnlyDoc)
        awaitCondition {
            val s = vm.editor.value
            !s.isLoading && s.session != null && s.workingFile != null
        }

        val versionBefore = vm.editor.value.version
        vm.addInkAnnotation(
            PdfInkAnnotation(
                id = "ink-readonly-save",
                pageIndex = 0,
                paths = listOf(
                    InkPath(
                        points = listOf(InkPoint(40f, 40f), InkPoint(100f, 100f)),
                        color = 0xFF1D4ED8.toInt(),
                        strokeWidth = 3f,
                    ),
                ),
            ),
        )
        awaitCondition { vm.editor.value.version == versionBefore + 1 && vm.editor.value.dirty }

        val result = vm.saveEditorDetailedAwait(silent = false)
        assertTrue("Local copy save should succeed", result.savedLocally)
        assertTrue("Read-only linked PDF must set needsSaveAsFallback = true on explicit save", result.needsSaveAsFallback)
        val err = result.errorMessage.orEmpty()
        assertTrue(
            "Error message should explain read-only source fallback: $err",
            err.contains("read-only", ignoreCase = true) ||
                err.contains("Save As", ignoreCase = true) ||
                err.contains("copy", ignoreCase = true),
        )

        vm.closeEditor()
    }
}
