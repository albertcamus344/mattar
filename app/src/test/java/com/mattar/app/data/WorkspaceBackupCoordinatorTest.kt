package com.mattar.app.data

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PageTemplate
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WorkspaceBackupCoordinatorTest {
    private lateinit var context: Context
    private lateinit var prefsStore: UserPreferencesStore
    private lateinit var documentStore: DocumentStore
    private lateinit var signatureStore: SignatureStore
    private lateinit var coordinator: WorkspaceBackupCoordinator

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearWorkspaceState()
        prefsStore = UserPreferencesStore(context)
        documentStore = DocumentStore(context, textBackend = null)
        signatureStore = SignatureStore(context)
        coordinator = WorkspaceBackupCoordinator(context, documentStore, prefsStore, signatureStore)
    }

    private fun clearWorkspaceState() {
        context.getSharedPreferences("mattar_user_preferences", Context.MODE_PRIVATE).edit().clear().commit()
        File(context.filesDir, "documents").deleteRecursively()
        File(context.filesDir, "signatures").deleteRecursively()
        File(context.filesDir, "documents.json").delete()
        File(context.filesDir, "documents.json.bak").delete()
        context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    @Test
    fun exportAndMergeRestorePreservesWorkspaceWithZeroDuplicates() {
        // Seed active + trashed PDFs, custom folders, preferences, and signature
        val activeDoc = requireNotNull(
            documentStore.createTemplateDocument(
                name = "Contract.pdf",
                template = PageTemplate.BLANK,
                pageCount = 1,
                pageSize = PDRectangle.A4,
            ),
        )
        documentStore.setDocumentFolder(activeDoc.id, "Work")
        documentStore.toggleFavorite(activeDoc)
        val signedDocs = documentStore.allDocumentsForBackup().map {
            if (it.id == activeDoc.id) it.copy(isSigned = true, categoryTag = "Contracts") else it
        }
        documentStore.replaceAllDocumentsMetadata(signedDocs)

        val receiptDoc = requireNotNull(
            documentStore.createTemplateDocument(
                name = "OldReceipt.pdf",
                template = PageTemplate.BLANK,
                pageCount = 1,
                pageSize = PDRectangle.A4,
            ),
        )
        documentStore.setDocumentFolder(receiptDoc.id, "Receipts")

        prefsStore.addFolder("Work")
        prefsStore.addFolder("Receipts")
        prefsStore.updateProfile {
            it.copy(
                displayName = "Alex Morgan",
                defaultPageSize = "US Letter",
                defaultEditorMode = EditorMode.Edit,
                themeMode = "DARK",
            )
        }
        prefsStore.setHomeGridView(true)

        val sigBitmap = Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888)
        val savedSig = requireNotNull(signatureStore.saveSignature(sigBitmap, isInitials = false))

        // Export v2 archive
        val zipBytes = ByteArrayOutputStream()
        val exportResult = coordinator.exportWorkspaceBackupZip(zipBytes)
        assertTrue("Export should succeed: ${exportResult.exceptionOrNull()}", exportResult.isSuccess)
        val summary = exportResult.getOrThrow()
        assertEquals(2, summary.documentCount)
        assertEquals(2, summary.activeCount)
        assertEquals(2, summary.folderCount)
        assertEquals(1, summary.signatureCount)

        // Verify lastBackup metadata recorded
        val recordedBackup = prefsStore.lastBackup.value
        assertNotNull(recordedBackup)
        assertEquals(2, recordedBackup!!.pdfCount)
        assertEquals(2, recordedBackup.folderCount)
        assertEquals(1, recordedBackup.signatureCount)

        // Inspect zip entries
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zipBytes.toByteArray())).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                entries[e.name] = zis.readBytes()
                zis.closeEntry()
                e = zis.nextEntry
            }
        }
        assertTrue(entries.containsKey("manifest.json"))
        assertTrue(entries.containsKey("documents.json"))
        assertTrue(entries.containsKey("preferences.json"))
        assertEquals(2, JSONObject(String(entries["manifest.json"]!!)).getInt("schemaVersion"))
        assertTrue(entries.keys.any { it.startsWith("signatures/") && it.endsWith(".png") })
        assertEquals(2, entries.keys.count { it.startsWith("documents/") && it.endsWith(".pdf") })

        // Merge restore onto identical workspace produces ZERO duplicates
        val mergeSameResult = coordinator.restoreWorkspaceBackupZip(
            ByteArrayInputStream(zipBytes.toByteArray()),
            RestoreMode.MERGE,
        )
        assertTrue(mergeSameResult.isSuccess)
        val mergeSameSummary = mergeSameResult.getOrThrow()
        assertEquals(0, mergeSameSummary.restoredDocuments)
        assertEquals(2, mergeSameSummary.skippedDuplicates)
        assertEquals(2, documentStore.listDocuments().size)

        // Wipe workspace and restore in Merge mode
        clearWorkspaceState()
        val freshPrefs = UserPreferencesStore(context)
        val freshDocs = DocumentStore(context, textBackend = null)
        val freshSigs = SignatureStore(context)
        val freshCoordinator = WorkspaceBackupCoordinator(context, freshDocs, freshPrefs, freshSigs)

        val restoreResult = freshCoordinator.restoreWorkspaceBackupZip(
            ByteArrayInputStream(zipBytes.toByteArray()),
            RestoreMode.MERGE,
        )
        assertTrue("Restore should succeed: ${restoreResult.exceptionOrNull()}", restoreResult.isSuccess)
        assertEquals(2, restoreResult.getOrThrow().restoredDocuments)

        val restoredDocs = freshDocs.listDocuments().associateBy { it.id }
        assertEquals(2, restoredDocs.size)

        val rActive = requireNotNull(restoredDocs[activeDoc.id])
        assertEquals("Work", rActive.folderName)
        assertEquals("Contracts", rActive.categoryTag)
        assertTrue(rActive.isFavorite)
        assertTrue(rActive.isSigned)

        val rReceipt = requireNotNull(restoredDocs[receiptDoc.id])
        assertEquals("Receipts", rReceipt.folderName)

        assertEquals("Alex Morgan", freshPrefs.profile.value.displayName)
        assertEquals("US Letter", freshPrefs.profile.value.defaultPageSize)
        assertEquals(EditorMode.Edit, freshPrefs.profile.value.defaultEditorMode)
        assertEquals("DARK", freshPrefs.profile.value.themeMode)
        assertTrue(freshPrefs.homeGridView.value)
        assertEquals(listOf("Work", "Receipts"), freshPrefs.folders.value)
        assertEquals(1, freshSigs.listSignatures().size)
        assertEquals(savedSig.id, freshSigs.listSignatures().first().id)
    }

    @Test
    fun replaceRestoreReplacesWorkspaceAtomically() {
        // Export Workspace A
        val docA = requireNotNull(
            documentStore.createTemplateDocument(
                name = "WorkspaceA.pdf",
                template = PageTemplate.BLANK,
                pageCount = 1,
                pageSize = PDRectangle.A4,
            ),
        )
        prefsStore.addFolder("Work")
        prefsStore.updateProfile { it.copy(displayName = "Owner A") }
        val sigA = requireNotNull(signatureStore.saveSignature(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888), isInitials = false))

        val archiveA = ByteArrayOutputStream()
        assertTrue(coordinator.exportWorkspaceBackupZip(archiveA).isSuccess)

        // Mutate workspace into Workspace B
        documentStore.deleteDocument(docA.id)
        val docB = requireNotNull(
            documentStore.createTemplateDocument(
                name = "WorkspaceB.pdf",
                template = PageTemplate.BLANK,
                pageCount = 1,
                pageSize = PDRectangle.A4,
            ),
        )
        prefsStore.restoreSnapshot(prefsStore.captureSnapshot().copy(folders = listOf("TemporaryB")))
        prefsStore.updateProfile { it.copy(displayName = "Owner B") }
        signatureStore.deleteSignatureById(sigA.id)

        assertEquals(listOf(docB.id), documentStore.listDocuments().map { it.id })
        assertEquals(listOf("TemporaryB"), prefsStore.folders.value)
        assertEquals(0, signatureStore.listSignatures().size)

        // Restore Workspace A in REPLACE mode
        val replaceResult = coordinator.restoreWorkspaceBackupZip(
            ByteArrayInputStream(archiveA.toByteArray()),
            RestoreMode.REPLACE,
        )
        assertTrue("Replace should succeed: ${replaceResult.exceptionOrNull()}", replaceResult.isSuccess)

        assertEquals(listOf(docA.id), documentStore.listDocuments().map { it.id })
        assertEquals(listOf("Work"), prefsStore.folders.value)
        assertEquals("Owner A", prefsStore.profile.value.displayName)
        assertEquals(1, signatureStore.listSignatures().size)
        assertEquals(sigA.id, signatureStore.listSignatures().first().id)
    }

    @Test
    fun replaceRestoreRejectsPathTraversalAndInvalidArchiveWithoutMutatingWorkspace() {
        val originalDoc = requireNotNull(
            documentStore.createTemplateDocument(
                name = "Important.pdf",
                template = PageTemplate.BLANK,
                pageCount = 1,
                pageSize = PDRectangle.A4,
            ),
        )
        documentStore.setDocumentFolder(originalDoc.id, "Work")
        prefsStore.addFolder("Work")
        prefsStore.updateProfile { it.copy(displayName = "Keep Me") }
        val originalSig = requireNotNull(signatureStore.saveSignature(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888), isInitials = false))

        // 1. Path traversal zip
        val traversalZip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zos ->
                zos.putNextEntry(ZipEntry("../evil.pdf"))
                zos.write("%PDF-1.4 evil".toByteArray())
                zos.closeEntry()
            }
        }
        val traversalResult = coordinator.restoreWorkspaceBackupZip(
            ByteArrayInputStream(traversalZip.toByteArray()),
            RestoreMode.REPLACE,
        )
        assertTrue("Path traversal archive must fail", traversalResult.isFailure)

        // 2. Unsupported schema version manifest
        val unsupportedZip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zos ->
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write("""{"schemaVersion": 99}""".toByteArray())
                zos.closeEntry()
            }
        }
        val unsupportedResult = coordinator.restoreWorkspaceBackupZip(
            ByteArrayInputStream(unsupportedZip.toByteArray()),
            RestoreMode.REPLACE,
        )
        assertTrue("Unsupported manifest version must fail", unsupportedResult.isFailure)

        // 3. Corrupt non-zip bytes
        val corruptResult = coordinator.restoreWorkspaceBackupZip(
            ByteArrayInputStream("not a valid zip".toByteArray()),
            RestoreMode.REPLACE,
        )
        assertTrue("Corrupt archive must fail", corruptResult.isFailure)

        // Verify original workspace is 100% intact
        val docs = documentStore.listDocuments()
        assertEquals(1, docs.size)
        assertEquals(originalDoc.id, docs.first().id)
        assertEquals("Work", docs.first().folderName)
        assertEquals(listOf("Work"), prefsStore.folders.value)
        assertEquals("Keep Me", prefsStore.profile.value.displayName)
        assertEquals(listOf(originalSig.id), signatureStore.listSignatures().map { it.id })
    }

    @Test
    fun rejectsObsoleteOrIncompleteBackupsBeforeChangingWorkspace() {
        val original = requireNotNull(
            documentStore.createTemplateDocument(name = "Keep.pdf", template = PageTemplate.BLANK),
        )
        val pdfBytes = original.file.readBytes()
        for (version in listOf(null, 1, 2)) {
            val archive = ByteArrayOutputStream()
            ZipOutputStream(archive).use { zip ->
                if (version != null) {
                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write(JSONObject().put("schemaVersion", version).toString().toByteArray())
                    zip.closeEntry()
                }
                zip.putNextEntry(ZipEntry("documents/report.pdf"))
                zip.write(pdfBytes)
                zip.closeEntry()
                if (version != 2) {
                    zip.putNextEntry(ZipEntry("documents.json"))
                    zip.write("""[{"id":"report","name":"Report.pdf","archiveFileName":"report.pdf"}]""".toByteArray())
                    zip.closeEntry()
                }
            }
            for (mode in RestoreMode.entries) {
                val result = coordinator.restoreWorkspaceBackupZip(archive.toByteArray().inputStream(), mode)
                assertTrue("Unexpected restore of version $version in $mode", result.isFailure)
                assertEquals(original.id, documentStore.listDocuments().single().id)
                assertTrue(original.file.readBytes().contentEquals(pdfBytes))
            }
        }
    }

    @Test
    fun documentStorePreservesLegacyNamedFoldersAcrossRestarts() {
        val workDoc = requireNotNull(
            documentStore.createTemplateDocument(
                name = "ProjectPlan.pdf",
                template = PageTemplate.BLANK,
                pageCount = 1,
                pageSize = PDRectangle.A4,
            ),
        )
        val receiptsDoc = requireNotNull(
            documentStore.createTemplateDocument(
                name = "Expense.pdf",
                template = PageTemplate.BLANK,
                pageCount = 1,
                pageSize = PDRectangle.A4,
            ),
        )
        documentStore.setDocumentFolder(workDoc.id, "Work")
        documentStore.setDocumentFolder(receiptsDoc.id, "Receipts")

        // Simulate app restart by creating a new DocumentStore instance
        val restartedStore = DocumentStore(context, textBackend = null)
        val docsById = restartedStore.listDocuments().associateBy { it.id }

        assertEquals("Work", docsById[workDoc.id]?.folderName)
        assertEquals("Receipts", docsById[receiptsDoc.id]?.folderName)
    }

    @Test
    fun restoreRejectsCraftedDocumentsJsonArchiveFileNameAndIdTraversalInMergeAndReplace() {
        val originalDoc = requireNotNull(
            documentStore.createTemplateDocument(
                name = "Existing.pdf",
                template = PageTemplate.BLANK,
                pageCount = 1,
                pageSize = PDRectangle.A4,
            ),
        )
        val validPdfBytes = originalDoc.file.readBytes()
        val outsideCanary = File(context.filesDir, "secret_canary.pdf").apply {
            writeBytes(validPdfBytes)
        }
        val escapedWriteTarget = File(context.filesDir, "escaped_write.pdf").apply { delete() }

        // 1. Crafted archiveFileName attempting read traversal out of staging dir
        val readTraversalZip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zos ->
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write("""{"schemaVersion": 2}""".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("documents.json"))
                zos.write(
                    """
                    [
                        {
                            "id": "safe-doc-id",
                            "name": "Normal.pdf",
                            "archiveFileName": "../../files/secret_canary.pdf",
                            "pageCount": 1
                        }
                    ]
                    """.trimIndent().toByteArray(),
                )
                zos.closeEntry()
            }
        }

        val mergeReadRes = coordinator.restoreWorkspaceBackupZip(
            ByteArrayInputStream(readTraversalZip.toByteArray()),
            RestoreMode.MERGE,
        )
        assertTrue("MERGE must reject archiveFileName traversal", mergeReadRes.isFailure)

        val replaceReadRes = coordinator.restoreWorkspaceBackupZip(
            ByteArrayInputStream(readTraversalZip.toByteArray()),
            RestoreMode.REPLACE,
        )
        assertTrue("REPLACE must reject archiveFileName traversal", replaceReadRes.isFailure)

        // 2. Crafted id attempting write traversal out of filesDir/documents/
        val writeTraversalZip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zos ->
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write("""{"schemaVersion": 2}""".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("documents/legit.pdf"))
                zos.write(validPdfBytes)
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("documents.json"))
                zos.write(
                    """
                    [
                        {
                            "id": "../escaped_write",
                            "name": "../../escaped_write.pdf",
                            "archiveFileName": "documents/legit.pdf",
                            "pageCount": 1
                        }
                    ]
                    """.trimIndent().toByteArray(),
                )
                zos.closeEntry()
            }
        }

        val mergeWriteRes = coordinator.restoreWorkspaceBackupZip(
            ByteArrayInputStream(writeTraversalZip.toByteArray()),
            RestoreMode.MERGE,
        )
        assertFalse("No file may escape filesDir/documents/", escapedWriteTarget.exists())
        if (mergeWriteRes.isSuccess) {
            val docsDirCanonical = File(context.filesDir, "documents").canonicalPath + File.separator
            assertTrue(
                "All restored documents must remain confined to documentsDir",
                documentStore.allDocumentsForBackup().all { it.file.canonicalPath.startsWith(docsDirCanonical) },
            )
            assertTrue(
                "Document names must not contain path traversal segments",
                documentStore.allDocumentsForBackup().none { it.name.contains("..") || it.name.contains("/") },
            )
        }

        // Verify original workspace document is still intact after failed REPLACE
        assertTrue(
            "Original document must survive failed REPLACE rollback",
            documentStore.allDocumentsForBackup().any { it.id == originalDoc.id },
        )
        outsideCanary.delete()
    }

    @Test
    fun oversizedBackupEntriesAndExcessiveFileCountsFailBeforeRestore() {
        val bombBytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zos ->
                zos.putNextEntry(ZipEntry("documents/bomb.pdf"))
                val zeros = ByteArray(64 * 1024)
                // 50 MiB of zeros (compresses to ~50 KiB, exceeds 32 MiB per-entry cap)
                repeat(50 * 16) {
                    zos.write(zeros)
                }
                zos.closeEntry()
            }
        }.toByteArray()

        val result = coordinator.restoreWorkspaceBackupZip(bombBytes.inputStream(), RestoreMode.MERGE)
        assertTrue(result.exceptionOrNull() is SecurityException)

        val manyEntriesZip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zos ->
                for (i in 0..BoundedZipExtractor.DEFAULT_MAX_ENTRY_COUNT) {
                    zos.putNextEntry(ZipEntry("documents/f_$i.txt"))
                    zos.write(byteArrayOf(65))
                    zos.closeEntry()
                }
            }
        }.toByteArray()
        val tooMany = coordinator.restoreWorkspaceBackupZip(manyEntriesZip.inputStream(), RestoreMode.MERGE)
        assertTrue(tooMany.exceptionOrNull() is SecurityException)
        assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("backup_restore_") })
        assertTrue(documentStore.listDocuments().isEmpty())
    }

    @Test
    fun restoreWorkspaceBackupZip_rejectsOversizedAndMalformedSignaturePngsInMergeAndReplace() {
        val validBitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        val validPngBytes = ByteArrayOutputStream().use { out ->
            validBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
        validBitmap.recycle()

        val oversizedPngBytes = java.nio.ByteBuffer.allocate(33).apply {
            put(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            putInt(13)
            put("IHDR".toByteArray(Charsets.US_ASCII))
            putInt(10_000)
            putInt(10_000)
            put(8)
            put(6)
            put(0)
            put(0)
            put(0)
            putInt(0)
        }.array()

        val malformedPngBytes = "not-a-valid-png".toByteArray()

        val backupZipBytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zos ->
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write("""{"schemaVersion": 2}""".toByteArray())
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("documents.json"))
                zos.write("[]".toByteArray())
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("signatures/sig_valid.png"))
                zos.write(validPngBytes)
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("signatures/sig_bomb.png"))
                zos.write(oversizedPngBytes)
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("signatures/sig_corrupt.png"))
                zos.write(malformedPngBytes)
                zos.closeEntry()
            }
        }.toByteArray()

        val mergeResult = coordinator.restoreWorkspaceBackupZip(
            ByteArrayInputStream(backupZipBytes),
            RestoreMode.MERGE,
        )
        assertTrue("Merge restore should succeed while skipping invalid PNGs: ${mergeResult.exceptionOrNull()}", mergeResult.isSuccess)
        assertEquals(1, mergeResult.getOrThrow().restoredSignatures)
        val sigDir = signatureStore.signaturesDirectory()
        assertTrue(File(sigDir, "sig_valid.png").exists())
        assertFalse(File(sigDir, "sig_bomb.png").exists())
        assertFalse(File(sigDir, "sig_corrupt.png").exists())

        val replaceResult = coordinator.restoreWorkspaceBackupZip(
            ByteArrayInputStream(backupZipBytes),
            RestoreMode.REPLACE,
        )
        assertTrue("Replace restore should succeed while skipping invalid PNGs: ${replaceResult.exceptionOrNull()}", replaceResult.isSuccess)
        assertEquals(1, replaceResult.getOrThrow().restoredSignatures)
        assertTrue(File(sigDir, "sig_valid.png").exists())
        assertFalse(File(sigDir, "sig_bomb.png").exists())
        assertFalse(File(sigDir, "sig_corrupt.png").exists())
    }
}
