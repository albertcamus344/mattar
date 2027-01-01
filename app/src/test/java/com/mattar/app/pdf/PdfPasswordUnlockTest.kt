package com.mattar.app.pdf

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.PdfImportResult
import com.mattar.app.features.AppViewModel
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.pipelines.CompressionConfig
import com.mattar.app.pipelines.CompressionLevel
import com.mattar.app.pipelines.CompressionPipeline
import com.mattar.app.pipelines.FormatConverter
import com.mattar.app.pipelines.OcrDocumentResult
import com.mattar.app.pipelines.OcrPageResult
import com.mattar.app.pipelines.OcrPipeline
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.delay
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PdfPasswordUnlockTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(app)
    }

    private fun createSamplePdf(name: String, pages: List<String> = listOf("Hello Mattar Page 1", "Hello Mattar Page 2")): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            pages.forEach { text ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 720f)
                    cs.showText(text)
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun createEncryptedPdf(
        name: String,
        password: String,
        pages: List<String> = listOf("Secret Page 1", "Secret Page 2"),
        canPrint: Boolean = true,
        canExtract: Boolean = false,
        canModify: Boolean = false,
    ): File {
        val plain = createSamplePdf("plain_$name", pages)
        val encrypted = tempFolder.newFile(name)
        val ok = PdfPasswordHelper.encryptFile(
            source = plain,
            destination = encrypted,
            config = EncryptionConfig(
                userPassword = password,
                ownerPassword = password,
                canPrint = canPrint,
                canExtractContent = canExtract,
                canModify = canModify,
            ),
        )
        assertTrue("Expected encryption to succeed", ok)
        return encrypted
    }

    private fun fakePdfBoxBackend(): PdfNativeBackend = object : PdfNativeBackend {
        override fun openDocument(file: File): PdfNativeDocument {
            val count = PDDocument.load(file).use { it.numberOfPages }
            return fakeNativeDoc(count)
        }

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument {
            val count = PDDocument.load(pdfBytes).use { it.numberOfPages }
            return fakeNativeDoc(count)
        }

        private fun fakeNativeDoc(count: Int): PdfNativeDocument = object : PdfNativeDocument {
            override fun getPageCount(): Int = count

            override fun readPageInfo(index: Int): PdfPageInfo = PdfPageInfo(index, 612f, 792f)

            override fun renderPageBitmap(
                index: Int,
                bitmap: Bitmap,
                renderWidth: Int,
                renderHeight: Int,
                renderAnnot: Boolean,
                backgroundColor: Int,
            ) = Unit

            override fun close() = Unit
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 8_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(25L)
            }
        }
    }

    // ── 1. PdfPasswordHelper tests ───────────────────────────────────────────

    @Test
    fun inspectVerifyDecryptAndEncryptRoundTrip() {
        val plain = createSamplePdf("inspect_plain.pdf")
        val plainInspect = PdfPasswordHelper.inspectPdf(plain)
        assertTrue(plainInspect is PdfInspectionResult.Unencrypted)
        assertEquals(2, (plainInspect as PdfInspectionResult.Unencrypted).pageCount)
        assertFalse(PdfPasswordHelper.isPasswordProtected(plain))

        val encrypted = createEncryptedPdf(
            name = "inspect_locked.pdf",
            password = "open-sesame",
            canPrint = true,
            canExtract = false,
            canModify = true,
        )
        assertTrue(PdfPasswordHelper.inspectPdf(encrypted) is PdfInspectionResult.Encrypted)
        assertTrue(PdfPasswordHelper.isPasswordProtected(encrypted))

        assertTrue(PdfPasswordHelper.verifyPassword(encrypted, "wrong-pass") is PdfDecryptResult.WrongPassword)
        assertTrue(PdfPasswordHelper.verifyPassword(encrypted, "open-sesame") is PdfDecryptResult.Success)

        val wrongOut = tempFolder.newFile("wrong_out.pdf")
        val wrongResult = PdfPasswordHelper.decryptToFile(encrypted, wrongOut, "wrong-pass")
        assertTrue(wrongResult is PdfDecryptResult.WrongPassword)

        val decryptedOut = tempFolder.newFile("decrypted_out.pdf")
        val okResult = PdfPasswordHelper.decryptToFile(encrypted, decryptedOut, "open-sesame")
        assertTrue(okResult is PdfDecryptResult.Success)
        val success = okResult as PdfDecryptResult.Success
        assertEquals(2, success.pageCount)
        assertFalse(PdfPasswordHelper.isPasswordProtected(decryptedOut))
        assertEquals("open-sesame", success.encryptionConfig.userPassword)
        assertTrue(success.encryptionConfig.canPrint)
        assertFalse(success.encryptionConfig.canExtractContent)

        val invalid = tempFolder.newFile("invalid.pdf").apply { writeText("not a pdf") }
        assertTrue(PdfPasswordHelper.inspectPdf(invalid) is PdfInspectionResult.Invalid)
    }

    @Test
    fun withDecryptedTempFileCleansUpTemporaryFile() {
        val encrypted = createEncryptedPdf("temp_cleanup.pdf", "secret123")
        var observedTempFile: File? = null
        val pageCount = PdfPasswordHelper.withDecryptedTempFile(
            source = encrypted,
            password = "secret123",
            tempDir = tempFolder.root,
        ) { unlockedFile ->
            observedTempFile = unlockedFile
            assertTrue(unlockedFile.exists())
            assertFalse(PdfPasswordHelper.isPasswordProtected(unlockedFile))
            PDDocument.load(unlockedFile).use { it.numberOfPages }
        }
        assertEquals(2, pageCount)
        assertNotNull(observedTempFile)
        assertFalse("Temp decrypted file must be deleted after block", observedTempFile!!.exists())
    }

    // ── 2. DocumentStore tests ───────────────────────────────────────────────

    @Test
    fun documentStoreImportsEncryptedPdfAndPersistsMetadata() {
        val store = DocumentStore(app)
        val encrypted = createEncryptedPdf("imported_secret.pdf", "vault99")

        val imported = (store.importFromUriDetailed(Uri.fromFile(encrypted)) as? PdfImportResult.Success)?.document
        assertNotNull("Encrypted PDF import should succeed", imported)
        assertTrue(imported!!.isEncrypted)
        assertEquals(0, imported.pageCount)
        assertFalse("Locked placeholder thumbnail should exist", imported.thumbnailPath.isNullOrBlank())
        assertTrue(File(imported.thumbnailPath!!).exists())

        // Reload store and verify isEncrypted persists in metadata JSON
        val reloaded = DocumentStore(app).listDocuments().firstOrNull { it.id == imported.id }
        assertNotNull(reloaded)
        assertTrue(reloaded!!.isEncrypted)
    }

    @Test
    fun documentStoreReplaceFilePreservesPageCountAndEncryptedFlag() {
        val store = DocumentStore(app)
        val plain = createSamplePdf("replace_plain.pdf", listOf("P1", "P2", "P3"))
        val imported = (store.importFromUriDetailed(Uri.fromFile(plain)) as? PdfImportResult.Success)?.document!!
        assertEquals(3, imported.pageCount)
        assertFalse(imported.isEncrypted)

        val encryptedReplacement = createEncryptedPdf(
            name = "replace_locked.pdf",
            password = "pw1",
            pages = listOf("P1", "P2", "P3"),
        )
        val updated = store.replaceFile(
            doc = imported,
            source = encryptedReplacement,
            knownPageCount = 3,
            isEncrypted = true,
        )
        assertNotNull(updated)
        assertEquals(3, updated!!.pageCount)
        assertTrue(updated.isEncrypted)
        assertTrue(PdfPasswordHelper.isPasswordProtected(updated.file))
    }

    // ── 3. AppViewModel tests ────────────────────────────────────────────────

    @Test
    fun protectDocumentDefaultsToInPlaceAndSupportsOptInCopy() = runBlocking {
        val vm = AppViewModel(app)
        vm.editorSessionFactory = { f -> PdfDocumentSession(f, fakePdfBoxBackend(), textBackend = null) }

        val plain = createSamplePdf("vm_protect_target.pdf", listOf("Page A", "Page B"))
        val doc = (vm.store.importFromUriDetailed(Uri.fromFile(plain)) as? PdfImportResult.Success)?.document!!
        assertFalse(doc.isEncrypted)
        assertEquals(2, doc.pageCount)

        // Opt-in saveAsCopy = true leaves original unencrypted and creates Protected - copy
        val copyConfig = EncryptionConfig(userPassword = "copy-pass", ownerPassword = "copy-pass")
        val copyDoc = vm.protectDocumentNow(doc, copyConfig, saveAsCopy = true)
        assertNotNull(copyDoc)
        assertTrue(copyDoc!!.name.startsWith("Protected - "))
        assertTrue(copyDoc.isEncrypted)
        assertEquals(2, copyDoc.pageCount)
        assertTrue(PdfPasswordHelper.isPasswordProtected(copyDoc.file))
        assertFalse("Original must remain unencrypted when saveAsCopy=true", PdfPasswordHelper.isPasswordProtected(doc.file))

        // Default saveAsCopy = false replaces original PDF in place
        val inPlaceConfig = EncryptionConfig(userPassword = "inplace-pass", ownerPassword = "inplace-pass")
        val inPlaceDoc = vm.protectDocumentNow(doc, inPlaceConfig)
        assertNotNull(inPlaceDoc)
        assertEquals(doc.id, inPlaceDoc!!.id)
        assertTrue(inPlaceDoc.isEncrypted)
        assertEquals(2, inPlaceDoc.pageCount)
        assertTrue(PdfPasswordHelper.isPasswordProtected(inPlaceDoc.file))
        assertTrue(PdfPasswordHelper.verifyPassword(inPlaceDoc.file, "inplace-pass") is PdfDecryptResult.Success)
    }

    @Test
    fun viewerUnlockSaveReEncryptCleanupAndRemovePasswordFlow() = runBlocking {
        val vm = AppViewModel(app)
        vm.editorSessionFactory = { f -> PdfDocumentSession(f, fakePdfBoxBackend(), textBackend = null) }

        // Import an encrypted PDF directly (no cached password in session)
        val encryptedSource = createEncryptedPdf("vm_unlock_flow.pdf", "correct-pw")
        val doc = (vm.store.importFromUriDetailed(Uri.fromFile(encryptedSource)) as? PdfImportResult.Success)?.document!!
        assertTrue(doc.isEncrypted)

        // 1. Opening locked PDF without cached password requests password instead of generic error
        vm.openEditor(doc)
        waitUntil { vm.editor.value.doc?.id == doc.id && !vm.editor.value.isLoading }
        assertTrue("Editor should require password", vm.editor.value.requiresPassword)
        assertNull("Editor should not show generic error", vm.editor.value.error)
        assertNull(vm.editor.value.session)

        // 2. Wrong password keeps unlock screen active with plain user-facing error
        vm.unlockEditorDocument("wrong-pw")
        waitUntil { !vm.editor.value.isUnlocking && vm.editor.value.passwordError != null }
        assertTrue(vm.editor.value.requiresPassword)
        assertNotNull(vm.editor.value.passwordError)
        assertFalse(vm.editor.value.passwordError!!.contains("Exception"))

        // 3. Correct password unlocks into an ephemeral working copy in workDir
        vm.unlockEditorDocument("correct-pw")
        waitUntil { vm.editor.value.session != null }
        assertFalse(vm.editor.value.requiresPassword)
        assertNull(vm.editor.value.passwordError)
        assertEquals(2, vm.editor.value.pageCount)
        val workingFile = vm.editor.value.session!!.file
        assertTrue("Working file must exist while open", workingFile.exists())
        assertFalse("Working copy must be decrypted for viewer/editor", PdfPasswordHelper.isPasswordProtected(workingFile))

        // 4. Saving from unlocked session re-encrypts the stored file on disk
        val savedOk = vm.saveEditorAwait()
        assertTrue("Save should succeed", savedOk)
        assertTrue("Stored PDF must remain encrypted after save", PdfPasswordHelper.isPasswordProtected(doc.file))
        assertTrue(PdfPasswordHelper.verifyPassword(doc.file, "correct-pw") is PdfDecryptResult.Success)

        // 5. Removing password writes unencrypted PDF, clears isEncrypted and session cache
        vm.removePasswordFromDocumentAsync(doc, saveAsCopy = false)
        waitUntil { vm.editor.value.doc?.isEncrypted == false }
        assertFalse("Stored PDF should now be unencrypted", PdfPasswordHelper.isPasswordProtected(doc.file))
        assertNull("Session password cache should be cleared", vm.getCachedPassword(doc.id))

        // 6. Closing editor deletes ephemeral decrypted working copy
        vm.closeEditor()
        waitUntil { vm.editor.value.session == null && !workingFile.exists() }
        assertFalse("Ephemeral working copy must be deleted on close", workingFile.exists())
    }

    @Test
    fun cancellingUnlockReleasesProtectionAndAllowsRetry() = runBlocking {
        val vm = AppViewModel(app)
        val source = createEncryptedPdf("protect-cancel.pdf", "original")
        val doc = requireNotNull((vm.store.importFromUriDetailed(Uri.fromFile(source)) as? PdfImportResult.Success)?.document)
        val config = EncryptionConfig(userPassword = "replacement")
        var cancellations = 0
        var completions = 0
        vm.protectDocumentAsync(
            doc,
            config,
            saveAsCopy = true,
            onCancelled = { cancellations++ },
            onComplete = { completions++ },
        )
        waitUntil { vm.passwordPrompt.value != null }
        vm.dismissToolPasswordPrompt()
        vm.dismissToolPasswordPrompt()
        assertEquals(1, cancellations)
        assertEquals(0, completions)
        vm.protectDocumentAsync(doc, config, saveAsCopy = true) { completions++ }
        waitUntil { vm.passwordPrompt.value != null }
        vm.dismissToolPasswordPrompt()
        assertEquals(1, completions)
        assertTrue(PdfPasswordHelper.verifyPassword(doc.file, "original") is PdfDecryptResult.Success)
    }

    @Test
    fun toolPasswordPromptUnlocksEncryptedDocForTools() = runBlocking {
        val vm = AppViewModel(app)
        val encryptedSource = createEncryptedPdf("vm_tool_prompt.pdf", "tool-pw")
        val doc = (vm.store.importFromUriDetailed(Uri.fromFile(encryptedSource)) as? PdfImportResult.Success)?.document!!

        var callbackRan = false
        vm.requireUnlockedForTool(listOf(doc), "compress") {
            callbackRan = true
        }
        waitUntil { vm.passwordPrompt.value != null }
        assertFalse(callbackRan)
        assertNotNull(vm.passwordPrompt.value)
        assertEquals(doc.id, vm.passwordPrompt.value!!.doc.id)

        // Wrong password keeps dialog open with error
        vm.submitToolPassword("nope")
        waitUntil { vm.passwordPrompt.value?.error != null }
        assertFalse(callbackRan)

        // Right password caches password, dismisses prompt, and invokes tool callback
        vm.submitToolPassword("tool-pw")
        waitUntil { callbackRan }
        assertNull(vm.passwordPrompt.value)
        assertEquals("tool-pw", vm.getCachedPassword(doc.id))
    }

    // ── 4. Pipeline tests with encrypted PDFs ────────────────────────────────

    @Test
    fun mergeCompressionFormatConverterAndOcrSupportEncryptedPdfs() = runBlocking {
        val enc1 = createEncryptedPdf("pipe_enc1.pdf", "p1", listOf("Alpha content"))
        val enc2 = createEncryptedPdf("pipe_enc2.pdf", "p2", listOf("Beta content"))

        // Merge
        val store = DocumentStore(app)
        val doc1 = (store.importFromUriDetailed(Uri.fromFile(enc1)) as? PdfImportResult.Success)?.document
        val doc2 = (store.importFromUriDetailed(Uri.fromFile(enc2)) as? PdfImportResult.Success)?.document
        assertNotNull("First encrypted PDF should import", doc1)
        assertNotNull("Second encrypted PDF should import", doc2)
        val mergedDoc = store.mergeDocuments(
            docs = listOf(doc1!!, doc2!!),
            customTitle = "Merged Encrypted.pdf",
            passwords = mapOf(doc1.id to "p1", doc2.id to "p2"),
        )
        assertNotNull("Merge should succeed with passwords", mergedDoc)
        assertEquals(2, mergedDoc!!.pageCount)
        assertTrue(
            "Merged PDF must preserve encryption",
            PdfPasswordHelper.isPasswordProtected(mergedDoc.file),
        )
        assertEquals(2, PDDocument.load(mergedDoc.file, "p1").use { it.numberOfPages })

        // Compression (use an image-bearing encrypted PDF so compression produces a smaller output)
        val plainWithImage = tempFolder.newFile("plain_compressible.pdf")
        PDDocument().use { doc ->
            val page = PDPage()
            doc.addPage(page)
            val bmp = Bitmap.createBitmap(1200, 1200, Bitmap.Config.ARGB_8888)
            for (y in 0 until 1200) {
                for (x in 0 until 1200) {
                    bmp.setPixel(x, y, android.graphics.Color.rgb((x * 3) % 256, (y * 5) % 256, ((x + y) * 7) % 256))
                }
            }
            val img = com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(doc, bmp)
            bmp.recycle()
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(img, 0f, 0f, 595f, 842f)
            }
            doc.save(plainWithImage)
        }
        val encCompressible = tempFolder.newFile("pipe_enc_compressible.pdf")
        assertTrue(
            PdfPasswordHelper.encryptFile(
                source = plainWithImage,
                destination = encCompressible,
                config = EncryptionConfig(userPassword = "p1", ownerPassword = "p1"),
            ),
        )
        val compressOut = tempFolder.newFile("compressed_out.pdf")
        val compressRes = CompressionPipeline(app).compress(
            inputFile = encCompressible,
            outputFile = compressOut,
            config = CompressionConfig(level = CompressionLevel.BALANCED),
            password = "p1",
        )
        assertTrue("Compression should succeed with password: ${compressRes.exceptionOrNull()}", compressRes.isSuccess)
        assertFalse("Compressible image PDF should not be skipped as already optimized", compressRes.getOrThrow().wasAlreadyOptimized)
        assertTrue(
            "Compressed PDF must preserve encryption",
            PdfPasswordHelper.isPasswordProtected(compressOut),
        )
        assertEquals(1, PDDocument.load(compressOut, "p1").use { it.numberOfPages })

        // FormatConverter: TXT, DOCX, CSV (confined to cacheDir/exports/)
        val converter = FormatConverter(app)
        val exportsDir = File(app.cacheDir, "exports").apply { mkdirs() }
        val txtOut = File(exportsDir, "export.txt")
        val txtRes = converter.exportToPlainText(enc1, txtOut, password = "p1")
        assertTrue("TXT export should succeed: ${txtRes.exceptionOrNull()}", txtRes.isSuccess)
        assertTrue(txtOut.readText().contains("Alpha content"))

        val docxOut = File(exportsDir, "export.docx")
        val docxRes = converter.exportToDocx(enc1, docxOut, password = "p1")
        assertTrue("DOCX export should succeed: ${docxRes.exceptionOrNull()}", docxRes.isSuccess)
        assertTrue(docxOut.length() > 0)

        val csvOut = File(exportsDir, "export.csv")
        val csvRes = converter.exportToCsv(enc1, csvOut, password = "p1")
        assertTrue("CSV export should succeed: ${csvRes.exceptionOrNull()}", csvRes.isSuccess)

        // OcrPipeline: recognize + inject searchable text layer
        val ocrPipeline = OcrPipeline(app)
        val ocrRes = ocrPipeline.recognizeDocument(enc1, password = "p1")
        assertTrue("OCR recognize should succeed: ${ocrRes.exceptionOrNull()}", ocrRes.isSuccess)
        assertTrue(ocrRes.getOrThrow().pages.joinToString("\n") { it.text }.contains("Alpha content"))

        val ocrOut = tempFolder.newFile("ocr_injected.pdf")
        val injectOk = ocrPipeline.injectSearchableTextLayer(
            pdfFile = enc1,
            outputFile = ocrOut,
            ocrResult = OcrDocumentResult(
                pages = listOf(
                    OcrPageResult(
                        pageIndex = 0,
                        text = "Alpha content",
                        lines = emptyList(),
                        wordCount = 2,
                        charCount = 13,
                        wasRasterScanned = false,
                    ),
                ),
                totalWords = 2,
                totalChars = 13,
                scannedPagesCount = 0,
            ),
            password = "p1",
        )
        assertTrue("OCR inject should succeed", injectOk)
        assertTrue(
            "OCR injected PDF must preserve encryption",
            PdfPasswordHelper.isPasswordProtected(ocrOut),
        )
        assertEquals(1, PDDocument.load(ocrOut, "p1").use { it.numberOfPages })
    }

    @Test
    fun viewerShareAndFileProviderPreserveEncryptionAndBlockWorkingDir() = runBlocking {
        val vm = AppViewModel(app)
        vm.editorSessionFactory = { f -> PdfDocumentSession(f, fakePdfBoxBackend(), textBackend = null) }
        val encFile = createEncryptedPdf("share_enc.pdf", "share-pw", listOf("Secret payload"))
        val doc = (vm.store.importFromUriDetailed(Uri.fromFile(encFile)) as? PdfImportResult.Success)?.document!!

        vm.openEditor(doc)
        waitUntil { vm.editor.value.doc?.id == doc.id && !vm.editor.value.isLoading }
        assertTrue("Editor should require password", vm.editor.value.requiresPassword)
        vm.unlockEditorDocument("share-pw")
        waitUntil { vm.editor.value.session != null && vm.editor.value.workingFile != null }

        val workingFile = vm.editor.value.workingFile!!
        assertTrue("Working file lives under cacheDir/working", workingFile.canonicalPath.contains("${File.separator}working${File.separator}"))

        // FileProvider must NOT expose cacheDir/working/
        val workingProviderFailed = runCatching {
            androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", workingFile)
        }.isFailure
        assertTrue("FileProvider must reject cacheDir/working/ files", workingProviderFailed)

        // shareFile() must return an encrypted file outside cacheDir/working/
        val shared = vm.shareFile()
        assertNotNull("shareFile must return a file", shared)
        assertFalse("Shared file must not be in working dir", shared!!.canonicalPath.contains("${File.separator}working${File.separator}"))
        assertTrue("Shared file must remain encrypted", PdfPasswordHelper.isPasswordProtected(shared))
        assertEquals(1, PDDocument.load(shared, "share-pw").use { it.numberOfPages })

        // Export via exportEditor must also write an encrypted PDF
        val exportedFile = tempFolder.newFile("exported_enc.pdf")
        val exportDone = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
        vm.exportEditor(Uri.fromFile(exportedFile)) { success -> exportDone.set(success) }
        waitUntil { exportDone.get() != null }
        assertEquals(true, exportDone.get())
        assertTrue("Exported file must remain encrypted", PdfPasswordHelper.isPasswordProtected(exportedFile))
        assertEquals(1, PDDocument.load(exportedFile, "share-pw").use { it.numberOfPages })
    }
}
