package com.mattar.app.data

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.create.ScannerPageCache
import com.mattar.app.model.PageTemplate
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
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StoragePreflightAndCacheTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        File(app.filesDir, "documents").deleteRecursively()
        File(app.filesDir, "signatures").deleteRecursively()
        File(app.filesDir, "documents.json").delete()
        File(app.filesDir, "documents.json.bak").delete()
        app.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun createPdfFile(name: String): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.LETTER))
            doc.save(file)
        }
        return file
    }

    @Test
    fun preflightChecker_evaluatesSufficientAndInsufficientSpaceWithSafetyBuffer() = runBlocking {
        val lowChecker = StoragePreflightChecker(availableBytesProvider = { 5L * 1024L * 1024L })
        val lowResult = lowChecker.checkAvailableSpace(
            context = app,
            estimatedOutputBytes = 2L * 1024L * 1024L,
            safetyBufferBytes = 10L * 1024L * 1024L,
        )
        assertFalse(lowResult.hasEnoughSpace)
        assertEquals(12L * 1024L * 1024L, lowResult.requiredBytes)
        assertEquals(5L * 1024L * 1024L, lowResult.availableBytes)
        assertTrue(lowChecker.formatLowStorageMessage(app, lowResult).contains("Not enough free storage"))

        val okChecker = StoragePreflightChecker(availableBytesProvider = { 25L * 1024L * 1024L })
        val okResult = okChecker.checkAvailableSpace(
            context = app,
            estimatedOutputBytes = 2L * 1024L * 1024L,
            safetyBufferBytes = 10L * 1024L * 1024L,
        )
        assertTrue(okResult.hasEnoughSpace)
    }

    @Test
    fun clearTemporaryCache_clearsSafeDirsAndPreservesUserDocsSignaturesAndActiveScans() = runBlocking {
        // User data that must NEVER be deleted
        val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
        val userPdf = File(docsDir, "Important.pdf").apply { writeBytes(ByteArray(4096) { 1 }) }
        val metadata = File(app.filesDir, "documents.json").apply { writeText("[]") }
        val sigDir = File(app.filesDir, "signatures").apply { mkdirs() }
        val sigFile = File(sigDir, "sig_1.png").apply { writeBytes(ByteArray(512) { 2 }) }

        // Safe cache dirs that SHOULD be cleared
        val thumbsDir = File(app.cacheDir, "thumbnails").apply { mkdirs() }
        val thumbFile = File(thumbsDir, "t1.jpg").apply { writeBytes(ByteArray(2048) { 3 }) }
        val sharedDir = File(app.cacheDir, "shared").apply { mkdirs() }
        val sharedFile = File(sharedDir, "share.pdf").apply { writeBytes(ByteArray(1024) { 4 }) }
        val staleScanDir = File(app.cacheDir, "mattar_scan_stale_1").apply { mkdirs() }
        val staleScanFile = File(staleScanDir, "page_0.jpg").apply { writeBytes(ByteArray(1536) { 5 }) }

        // Active scanner session dir that must NOT be deleted
        val activeScanCache = ScannerPageCache(app.cacheDir)
        val activeScanFile = File(activeScanCache.sessionDirForTest(), "active_page.jpg").apply {
            writeBytes(ByteArray(2048) { 6 })
        }

        try {
            val before = StoragePreflightChecker.computeStorageUsage(app)
            assertEquals(4096L, before.documentsBytes)
            assertEquals(2048L + 1024L + 1536L, before.tempCacheBytes)

            val freed = StoragePreflightChecker.clearTemporaryCache(app)
            assertEquals(2048L + 1024L + 1536L, freed)

            assertFalse("Thumbnail cache file should be cleared", thumbFile.exists())
            assertFalse("Shared cache file should be cleared", sharedFile.exists())
            assertFalse("Stale scan dir should be cleared", staleScanFile.exists())

            assertTrue("User PDF must remain untouched", userPdf.isFile)
            assertTrue("documents.json must remain untouched", metadata.isFile)
            assertTrue("Saved signature must remain untouched", sigFile.isFile)
            assertTrue("Active scanner session must remain untouched", activeScanFile.isFile)

            val after = StoragePreflightChecker.computeStorageUsage(app)
            assertEquals(4096L, after.documentsBytes)
            assertEquals(0L, after.tempCacheBytes)
        } finally {
            activeScanCache.clear(async = false)
        }
    }

    @Test
    fun documentStore_preflightBlocksImportAndMergeWhenStorageInsufficient() {
        val store = DocumentStore(app, textBackend = null)
        val doc1 = requireNotNull(store.createTemplateDocument(name = "One.pdf", template = PageTemplate.BLANK))
        val doc2 = requireNotNull(store.createTemplateDocument(name = "Two.pdf", template = PageTemplate.BLANK))

        // Inject low-storage checker
        store.storagePreflightChecker = StoragePreflightChecker(availableBytesProvider = { 128L })

        val sampleImport = createPdfFile("Import_Test.pdf")
        val importRes = store.importFromUriDetailed(Uri.fromFile(sampleImport))
        assertTrue(
            "Expected PdfImportFailureReason.InsufficientStorage, got $importRes",
            importRes is PdfImportResult.Failure && importRes.reason == PdfImportFailureReason.InsufficientStorage,
        )

        val merged = store.mergeDocuments(listOf(doc1, doc2))
        assertNull("Merge should abort when storage preflight fails", merged)
        val mergeErr = store.consumeLastStorageError()
        assertNotNull("Storage error message should be recorded for merge failure", mergeErr)
        assertTrue(mergeErr!!.contains("Not enough free storage"))
    }

    @Test
    fun openOrCreateWelcomeGuide_regeneratesWelcomePdfEvenWhenLibraryIsNonEmpty() {
        val store = DocumentStore(app, textBackend = null)
        val existing = requireNotNull(store.createTemplateDocument(name = "Existing.pdf", template = PageTemplate.BLANK))
        assertEquals(1, store.listDocuments().size)

        val welcome = store.openOrCreateWelcomeGuide()
        assertNotNull("Expected openOrCreateWelcomeGuide to create Welcome.pdf even when library is non-empty", welcome)
        assertEquals("Welcome.pdf", welcome!!.name)
        assertNull("Welcome.pdf should be stored unfiled", welcome.folderName)
        assertTrue(welcome.file.isFile)
        assertEquals(2, store.listDocuments().size)

        // Calling again returns the existing Welcome.pdf without duplicating
        val second = store.openOrCreateWelcomeGuide()
        assertNotNull(second)
        assertEquals(welcome.id, second!!.id)
        assertEquals(2, store.listDocuments().size)
        assertNotNull(store.getDocument(existing.id))
    }
}
