package com.mattar.app

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.SignatureStore
import com.mattar.app.data.UserPreferencesStore
import com.mattar.app.document.session.CommandUndoRedoJournal
import com.mattar.app.document.session.SnapshotEditCommand
import com.mattar.app.features.AppViewModel
import com.mattar.app.model.PageTemplate
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfDocumentSession
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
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
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StartupBootstrapPerformanceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PdfBoxRuntime.resetForTesting()
        clearAppStorage()
    }

    private fun clearAppStorage() {
        File(app.filesDir, "documents").deleteRecursively()
        File(app.filesDir, "signatures").deleteRecursively()
        File(app.filesDir, "documents.json").delete()
        File(app.filesDir, "documents.json.bak").delete()
        app.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        app.getSharedPreferences("mattar_user_preferences", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun writeValidPdf(target: File, pageCount: Int = 1) {
        PDFBoxResourceLoader.init(app)
        target.parentFile?.mkdirs()
        PDDocument().use { doc ->
            repeat(pageCount) { doc.addPage(PDPage()) }
            doc.save(target)
        }
    }

    private fun writeDocumentsJson(docs: List<PdfDocument>) {
        val array = JSONArray()
        docs.forEach { doc ->
            array.put(
                JSONObject().apply {
                    put("id", doc.id)
                    put("name", doc.name)
                    put("filePath", doc.filePath)
                    put("sizeBytes", doc.sizeBytes)
                    put("pageCount", doc.pageCount)
                    put("addedAt", doc.addedAt)
                    put("modifiedAt", doc.modifiedAt)
                    put("isFavorite", doc.isFavorite)
                    put("isSigned", doc.isSigned)
                    put("thumbnailPath", doc.thumbnailPath ?: "")
                    put("folderName", doc.folderName ?: "")
                    put("categoryTag", doc.categoryTag)
                    put("isEncrypted", doc.isEncrypted)
                },
            )
        }
        File(app.filesDir, "documents.json").writeText(array.toString())
    }

    private fun writeSignaturePng(target: File, lastModifiedMs: Long) {
        target.parentFile?.mkdirs()
        val bmp = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        FileOutputStream(target).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
        target.setLastModified(lastModifiedMs)
    }

    /**
     * Context wrapper that fails immediately if any storage/prefs API is touched during construction.
     */
    private class StrictNoIoContext(base: Context) : ContextWrapper(base) {
        val violations = mutableListOf<String>()

        override fun getFilesDir(): File {
            violations += "getFilesDir()"
            return super.getFilesDir()
        }

        override fun getCacheDir(): File {
            violations += "getCacheDir()"
            return super.getCacheDir()
        }

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            violations += "getSharedPreferences($name)"
            return super.getSharedPreferences(name, mode)
        }
    }

    @Test
    fun constructorsPerformZeroDiskIoAndZeroPdfBoxInit() {
        val strictContext = StrictNoIoContext(app)
        val pdLoads = AtomicInteger(0)
        PdfBoxMemory.onLoadFile = { _, _ -> pdLoads.incrementAndGet() }

        try {
            val docStore = DocumentStore(strictContext)
            val sigStore = SignatureStore(strictContext)
            val prefsStore = UserPreferencesStore(strictContext, deferInitialization = true)
            val nonExistentJournalDir = File(tempFolder.root, "lazy_journal_dir")
            val journal = CommandUndoRedoJournal(nonExistentJournalDir)

            assertTrue(
                "Store constructors must not touch filesDir/cacheDir/SharedPreferences, got: ${strictContext.violations}",
                strictContext.violations.isEmpty(),
            )
            assertFalse(
                "CommandUndoRedoJournal constructor must not eagerly create sessionDir",
                nonExistentJournalDir.exists(),
            )
            assertEquals("DocumentStore constructor must not parse documents.json", 0, docStore.metadataReadCount)
            assertEquals("Constructors must not call PDFBoxResourceLoader.init", 0, PdfBoxRuntime.initCallCount)
            assertEquals("Constructors must not load PDDocuments", 0, pdLoads.get())
            assertTrue(docStore.documentsFlow.value.isEmpty())
            assertTrue(sigStore.signaturesFlow.value.isEmpty())
            assertTrue(prefsStore.folders.value.isEmpty())
            assertFalse(journal.canUndo)
        } finally {
            PdfBoxMemory.onLoadFile = null
        }
    }

    @Test
    fun backgroundBootstrapPopulatesSortedFlowsAndPreservesDirectCallerSafety() {
        val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
        val activeOld = File(docsDir, "id_old_Old.pdf").also { writeValidPdf(it, 1) }
        val activeNew = File(docsDir, "id_new_New.pdf").also { writeValidPdf(it, 2) }

        writeDocumentsJson(
            listOf(
                PdfDocument("id_old", "Old.pdf", activeOld.absolutePath, activeOld.length(), 1, 1000L, 1000L),
                PdfDocument("id_new", "New.pdf", activeNew.absolutePath, activeNew.length(), 2, 2000L, 5000L),
            ),
        )

        val sigDir = File(app.filesDir, "signatures").apply { mkdirs() }
        val sig1 = File(sigDir, "sig_one.png").also { writeSignaturePng(it, 2_000L) }
        val sig2 = File(sigDir, "sig_two_initials.png").also { writeSignaturePng(it, 8_000L) }
        val tmpSig = File(sigDir, ".tmp_sig_orphan.png").also { writeSignaturePng(it, 9_000L) }

        PdfBoxRuntime.resetForTesting()

        val docStore = DocumentStore(app, textBackend = null)
        val sigStore = SignatureStore(app)

        // Before bootstrap: no reads, empty flows
        assertEquals(0, docStore.metadataReadCount)
        assertTrue(docStore.documentsFlow.value.isEmpty())
        assertTrue(sigStore.signaturesFlow.value.isEmpty())

        // Run background bootstrap
        val snapshot = docStore.bootstrapIndex()
        assertEquals(1, docStore.metadataReadCount)
        assertEquals(listOf("id_new", "id_old"), snapshot.documents.map { it.id })
        assertEquals(listOf("id_new", "id_old"), docStore.documentsFlow.value.map { it.id })

        val sigs = sigStore.bootstrap()
        assertEquals(listOf("sig_two_initials", "sig_one"), sigs.map { it.id })
        assertEquals(listOf("sig_two_initials", "sig_one"), sigStore.signaturesFlow.value.map { it.id })
        assertTrue(sigs.first().isInitials)
        assertFalse("Temp signature file should be swept during bootstrap", tmpSig.exists())
        assertTrue(sig1.exists() && sig2.exists())

        // Direct-caller safety without calling bootstrap first
        clearAppStorage()
        val directDocStore = DocumentStore(app, textBackend = null)
        val created = directDocStore.createTemplateDocument(name = "Direct.pdf", template = PageTemplate.BLANK)
        assertNotNull("Direct caller must succeed without prior bootstrapIndex()", created)
        assertEquals(1, directDocStore.listDocuments().size)

        val directSigStore = SignatureStore(app)
        val bmp = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
        val savedSig = directSigStore.saveSignature(bmp, isInitials = false)
        bmp.recycle()
        assertNotNull("Direct caller must succeed without prior bootstrap()", savedSig)
        assertEquals(1, directSigStore.listSignatures().size)
    }

    @Test
    fun crashRecoveryPublishesRecordedDocsFirstThenRecoversUnrecordedPdfInBackground() = runBlocking {
        val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
        val recordedFile = File(docsDir, "${UUID.randomUUID()}_Recorded.pdf").also { writeValidPdf(it, 1) }
        val unrecordedId = UUID.randomUUID().toString()
        val unrecordedFile = File(docsDir, "${unrecordedId}_RecoveredAfterCrash.pdf").also { writeValidPdf(it, 3) }

        writeDocumentsJson(
            listOf(
                PdfDocument(
                    id = "recorded-1",
                    name = "Recorded.pdf",
                    filePath = recordedFile.absolutePath,
                    sizeBytes = recordedFile.length(),
                    pageCount = 1,
                    addedAt = 10_000L,
                    modifiedAt = 10_000L,
                ),
            ),
        )
        PdfBoxRuntime.resetForTesting()

        val vm = AppViewModel(app)
        withTimeout(10_000L) {
            vm.libraryLoaded.first { it }
        }

        // Recorded document must already be published as soon as libraryLoaded flips true
        assertTrue(
            "Recorded document should be published immediately after bootstrapIndex",
            vm.documents.value.any { it.id == "recorded-1" },
        )

        // Wait for deferred maintenance to recover the unrecorded PDF
        withTimeout(10_000L) {
            vm.documents.first { docs -> docs.any { it.name == "RecoveredAfterCrash.pdf" } }
        }
        withTimeout(10_000L) {
            vm.deferredMaintenanceJob?.join()
        }

        val finalDocs = vm.documents.value
        assertEquals(2, finalDocs.size)
        val recovered = finalDocs.first { it.name == "RecoveredAfterCrash.pdf" }
        assertEquals(unrecordedId, recovered.id)
        assertEquals(unrecordedFile.absolutePath, recovered.filePath)
        assertEquals(3, recovered.pageCount)
    }

    @Test
    fun openingAnotherPdfBeforeBootstrapPreservesThePriorRecoveryFile() = runBlocking {
        val store = DocumentStore(app)
        val previous = requireNotNull(store.createTemplateDocument(name = "Previous.pdf", template = PageTemplate.BLANK))
        val current = requireNotNull(store.createTemplateDocument(name = "Current.pdf", template = PageTemplate.BLANK))
        val work = File(app.filesDir, "working/old-session/unsaved.pdf")
        writeValidPdf(work, pageCount = 2)
        val snapshots = File(app.filesDir, "snapshots").apply { mkdirs() }
        val journal = CommandUndoRedoJournal(snapshots)
        journal.setSessionContext(previous.id, work.absolutePath)
        journal.pushCommand(
            SnapshotEditCommand(
                label = "Insert page",
                pageIndex = 0,
                snapshotDir = snapshots,
                initialBeforeSnapshot = previous.file.copyTo(File(snapshots, "before.pdf")),
                initialAfterSnapshot = work.copyTo(File(snapshots, "after.pdf")),
            ),
        )
        val queued = ArrayDeque<Runnable>()
        val vm = AppViewModel(app, Executor { queued.addLast(it) }.asCoroutineDispatcher())
        vm.editorSessionFactory = { file ->
            PdfDocumentSession.createForTesting(listOf(PdfPageInfo(0, 612f, 792f)), file = file)
        }
        vm.openEditor(current)
        withTimeout(10_000) { vm.editor.first { it.session != null } }
        queued.removeFirst().run()
        withTimeout(10_000) { requireNotNull(vm.deferredMaintenanceJob).join() }

        assertEquals(previous.id, vm.pendingCrashRecovery.value?.documentId)
        assertTrue(work.exists())
        vm.restoreCrashRecovery()
        val restored = withTimeout(10_000) { vm.editor.first { it.doc?.id == previous.id && it.dirty } }
        assertEquals(2, PDDocument.load(requireNotNull(restored.workingFile)).use { it.numberOfPages })
        assertFalse(work.exists())
        val second = AppViewModel(app, Executor { queued.addLast(it) }.asCoroutineDispatcher())
        queued.removeFirst().run()
        withTimeout(10_000) { requireNotNull(second.deferredMaintenanceJob).join() }
        assertTrue(requireNotNull(restored.workingFile).exists())
        vm.closeEditor()
    }

    @Test
    fun startupBootstrapStaysOffMainThreadInViewModelAndStores() {
        PdfBoxRuntime.resetForTesting()
        val pdLoads = AtomicInteger(0)
        PdfBoxMemory.onLoadFile = { _, _ -> pdLoads.incrementAndGet() }

        try {
            // 1. Store constructors must never invoke PDFBoxResourceLoader.init or disk I/O
            val strictCtx = StrictNoIoContext(app)
            DocumentStore(strictCtx)
            SignatureStore(strictCtx)
            assertTrue("Regression: store constructor performed disk/prefs I/O: ${strictCtx.violations}", strictCtx.violations.isEmpty())
            assertEquals("Regression: store constructor called PDFBoxResourceLoader.init", 0, PdfBoxRuntime.initCallCount)

            // 2. AppViewModel constructor must not eagerly initialize PDFBox or load PDDocuments on main thread
            val queuedBootstrap = ArrayDeque<Runnable>()
            val vm = AppViewModel(app, Executor { queuedBootstrap.addLast(it) }.asCoroutineDispatcher())
            assertEquals("Regression: AppViewModel constructor eagerly called PDFBoxResourceLoader.init", 0, PdfBoxRuntime.initCallCount)
            assertEquals("Regression: AppViewModel constructor eagerly loaded PDDocument", 0, pdLoads.get())
            assertFalse("AppViewModel.libraryLoaded must start false before async bootstrap finishes", vm.libraryLoaded.value)
            assertTrue("AppViewModel must dispatch startup bootstrap asynchronously", queuedBootstrap.isNotEmpty())
        } finally {
            PdfBoxMemory.onLoadFile = null
        }
    }

    @Test
    fun coldStartBenchmark50DocumentsAnd10SignaturesEliminatesDuplicateParsesAndKeepsConstructorO1() = runBlocking {
        val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
        val sigDir = File(app.filesDir, "signatures").apply { mkdirs() }

        // Seed 50 real PDFs and 10 signatures
        val seededDocs = (1..50).map { idx ->
            val id = UUID.randomUUID().toString()
            val file = File(docsDir, "${id}_Doc_$idx.pdf").also { writeValidPdf(it, 1) }
            val ts = 100_000L + idx * 1_000L
            PdfDocument(
                id = id,
                name = "Doc_$idx.pdf",
                filePath = file.absolutePath,
                sizeBytes = file.length(),
                pageCount = 1,
                addedAt = ts,
                modifiedAt = ts,
            )
        }
        writeDocumentsJson(seededDocs)
        (1..10).forEach { idx ->
            writeSignaturePng(File(sigDir, "sig_$idx.png"), 50_000L + idx * 500L)
        }
        // Measure simulated eager baseline (synchronous store maintenance + sig scan + PDFBox init)
        val eagerStartNs = System.nanoTime()
        PdfBoxRuntime.resetForTesting()
        PdfBoxRuntime.ensureInitialized(app)
        val eagerDocStore = DocumentStore(app, textBackend = null)
        eagerDocStore.runDeferredMaintenance()
        eagerDocStore.listDocuments()
        val eagerSigStore = SignatureStore(app)
        eagerSigStore.bootstrap()
        val eagerElapsedMs = (System.nanoTime() - eagerStartNs) / 1_000_000.0
        val eagerParseCount = eagerDocStore.metadataReadCount

        // Measure new async AppViewModel main-thread construction
        PdfBoxRuntime.resetForTesting()
        val asyncStartNs = System.nanoTime()
        val vm = AppViewModel(app)
        val asyncCtorElapsedMs = (System.nanoTime() - asyncStartNs) / 1_000_000.0

        assertEquals("Main-thread AppViewModel ctor must not call PDFBoxResourceLoader.init", 0, PdfBoxRuntime.initCallCount)

        // Wait for async startup + deferred maintenance to finish
        withTimeout(15_000L) {
            vm.libraryLoaded.first { it }
        }
        withTimeout(10_000L) {
            vm.deferredMaintenanceJob?.join()
        }
        withContext(Dispatchers.IO) {
            // Ensure signatures flow is also populated
            withTimeout(5_000L) {
                vm.sigStore.signaturesFlow.first { it.size == 10 }
            }
        }

        val asyncParseCount = vm.store.metadataReadCount
        println(
            "STARTUP_BENCHMARK_50_DOCS: " +
                "eager_baseline_ms=${"%.2f".format(eagerElapsedMs)}, " +
                "async_ctor_ms=${"%.2f".format(asyncCtorElapsedMs)}, " +
                "eager_json_parses=$eagerParseCount, " +
                "async_json_parses=$asyncParseCount",
        )

        assertEquals("All 50 seeded documents should be loaded", 50, vm.documents.value.size)
        assertEquals("All 10 seeded signatures should be loaded", 10, vm.sigStore.signaturesFlow.value.size)
        assertEquals(
            "Cold start must parse documents.json exactly once (no duplicate startup parses)",
            1,
            asyncParseCount,
        )
        assertTrue(
            "Expected async startup parses ($asyncParseCount) <= eager baseline parses ($eagerParseCount)",
            asyncParseCount <= eagerParseCount,
        )
    }

    @Test
    fun freshInstallSeedsWelcomePdfUnfiledAndDoesNotReseedAfterDeletion() = runBlocking {
        val vm1 = AppViewModel(app)
        withTimeout(10_000L) { vm1.libraryLoaded.first { it } }
        withTimeout(10_000L) { vm1.deferredMaintenanceJob?.join() }

        val seeded = vm1.documents.value
        assertEquals(1, seeded.size)
        val welcome = seeded.first()
        assertEquals("Welcome.pdf", welcome.name)
        assertEquals("Welcome.pdf must be stored unfiled (folderName == null)", null, welcome.folderName)
        assertTrue("welcomeSampleSeeded must be persisted after seeding", vm1.prefsStore.welcomeSampleSeeded.value)

        // Delete Welcome.pdf permanently (move to trash & empty trash)
        assertNotNull(vm1.store.moveToTrash(welcome.id))
        vm1.store.emptyTrash()
        assertTrue(vm1.store.listDocuments().isEmpty())
        assertTrue(vm1.store.trashedDocumentsFlow.value.isEmpty())

        // Restart AppViewModel -> must NOT re-seed Welcome.pdf
        val vm2 = AppViewModel(app)
        withTimeout(10_000L) { vm2.libraryLoaded.first { it } }
        withTimeout(10_000L) { vm2.deferredMaintenanceJob?.join() }

        assertTrue("Deleted Welcome.pdf must not be re-seeded on restart", vm2.documents.value.isEmpty())
        assertTrue(vm2.prefsStore.welcomeSampleSeeded.value)
    }

    @Test
    fun upgradedInstallWithExistingDocsMarksSeededAndMigratesLegacyWelcomeDownloadsFolder() = runBlocking {
        val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
        val welcomeFile = File(docsDir, "${UUID.randomUUID()}_Welcome.pdf").also { writeValidPdf(it, 1) }
        writeDocumentsJson(
            listOf(
                PdfDocument(
                    id = "legacy-welcome",
                    name = "Welcome.pdf",
                    filePath = welcomeFile.absolutePath,
                    sizeBytes = welcomeFile.length(),
                    pageCount = 1,
                    addedAt = 10_000L,
                    modifiedAt = 10_000L,
                    folderName = "Downloads",
                ),
            ),
        )
        // Simulate upgraded install where welcome_sample_seeded flag is not yet set
        val prefs = UserPreferencesStore(app)
        assertFalse(prefs.welcomeSampleSeeded.value)
        assertFalse(prefs.folders.value.contains("Downloads"))

        val vm = AppViewModel(app)
        withTimeout(10_000L) { vm.libraryLoaded.first { it } }
        withTimeout(10_000L) { vm.deferredMaintenanceJob?.join() }

        assertTrue("Upgraded install with existing docs should mark welcomeSampleSeeded", vm.prefsStore.welcomeSampleSeeded.value)
        assertEquals(1, vm.documents.value.size)
        assertEquals(
            "Legacy Welcome.pdf in synthetic Downloads folder should be migrated to unfiled (null)",
            null,
            vm.documents.value.first().folderName,
        )
    }
}
