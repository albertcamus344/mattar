package com.mattar.app

import android.app.Application
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ProviderInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.ImportUriValidator
import com.mattar.app.data.PdfImportFailureReason
import com.mattar.app.data.PdfImportResult
import com.mattar.app.data.SharedPdfPreview
import com.mattar.app.features.AppViewModel
import com.mattar.app.model.PageTemplate
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.navigation.formatSharedPdfPreviewLabel
import com.mattar.app.pdf.PdfDocumentSession
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ExternalIntentPipelineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        File(app.filesDir, "documents").deleteRecursively()
        File(app.filesDir, "documents.json").delete()
        File(app.filesDir, "documents.json.bak").delete()
    }

    private fun createValidPdf(name: String, pages: Int = 2): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            repeat(pages) { idx ->
                val page = PDPage()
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

    private fun createEncryptedPdf(name: String, password: String): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            val page = PDPage()
            doc.addPage(page)
            val policy = StandardProtectionPolicy(password, password, AccessPermission()).apply {
                encryptionKeyLength = 128
            }
            doc.protect(policy)
            doc.save(file)
        }
        return file
    }

    private suspend fun awaitIdle(vm: AppViewModel, timeoutMs: Long = 5_000L) {
        withTimeout(timeoutMs) {
            while (vm.busy.value) {
                delay(20)
            }
        }
    }

    // ── 1. Manifest configuration ─────────────────────────────────────────────

    @Test
    fun manifestConfiguresSingleTopAndSendMultipleForPdf() {
        val pm = app.packageManager
        val info = pm.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        assertEquals(
            "MainActivity must use launchMode=singleTop",
            ActivityInfo.LAUNCH_SINGLE_TOP,
            info.launchMode,
        )

        val sendMultipleIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
        }
        val resolved = pm.queryIntentActivities(sendMultipleIntent, 0)
        assertTrue(
            "MainActivity must handle ACTION_SEND_MULTIPLE for application/pdf",
            resolved.any { it.activityInfo.name == MainActivity::class.java.name },
        )
    }

    // ── 2. MainActivity intent extraction ─────────────────────────────────────

    @Test
    fun extractIncomingUrisHandlesViewSendAndSendMultiple() {
        val uri1 = Uri.parse("content://docs/1.pdf")
        val uri2 = Uri.parse("content://docs/2.pdf")
        val uri3 = Uri.parse("content://docs/3.pdf")

        val viewIntent = Intent(Intent.ACTION_VIEW).apply { data = uri1 }
        assertEquals(listOf(uri1), MainActivity.extractIncomingUris(viewIntent))

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            putExtra(Intent.EXTRA_STREAM, uri2)
        }
        assertEquals(listOf(uri2), MainActivity.extractIncomingUris(sendIntent))

        val multiIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri1, uri2, uri1, uri3))
        }
        assertEquals(listOf(uri1, uri2, uri3), MainActivity.extractIncomingUris(multiIntent))

        val clipFallbackIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            clipData = ClipData.newRawUri("pdfs", uri1).apply {
                addItem(ClipData.Item(uri2))
            }
        }
        assertEquals(listOf(uri1, uri2), MainActivity.extractIncomingUris(clipFallbackIntent))

        assertTrue(MainActivity.extractIncomingUris(Intent(Intent.ACTION_MAIN)).isEmpty())
        assertTrue(MainActivity.extractIncomingUris(null).isEmpty())
    }

    // ── 3. DocumentStore detailed import diagnostics ──────────────────────────

    @Test
    fun importFromUriDetailedDistinguishesEmptyCorruptedUnreadableAndEncrypted() {
        val store = DocumentStore(app)

        val valid = createValidPdf("valid.pdf", pages = 3)
        val validResult = store.importFromUriDetailed(Uri.fromFile(valid))
        assertTrue(validResult is PdfImportResult.Success)
        assertEquals(3, (validResult as PdfImportResult.Success).document.pageCount)

        val emptyFile = tempFolder.newFile("empty.pdf")
        val emptyResult = store.importFromUriDetailed(Uri.fromFile(emptyFile))
        assertTrue(emptyResult is PdfImportResult.Failure)
        assertEquals(PdfImportFailureReason.EmptyFile, (emptyResult as PdfImportResult.Failure).reason)
        assertTrue(emptyResult.userMessage().contains("empty", ignoreCase = true))

        val corruptFile = tempFolder.newFile("corrupt.pdf").apply {
            writeText("not actually a pdf file")
        }
        val corruptResult = store.importFromUriDetailed(Uri.fromFile(corruptFile))
        assertTrue(corruptResult is PdfImportResult.Failure)
        assertEquals(
            PdfImportFailureReason.CorruptedOrInvalid,
            (corruptResult as PdfImportResult.Failure).reason,
        )
        assertTrue(corruptResult.userMessage().contains("corrupted", ignoreCase = true))

        val missingUri = Uri.fromFile(File(tempFolder.root, "does_not_exist.pdf"))
        val unreadableResult = store.importFromUriDetailed(missingUri)
        assertTrue(unreadableResult is PdfImportResult.Failure)
        assertEquals(
            PdfImportFailureReason.UnreadableUri,
            (unreadableResult as PdfImportResult.Failure).reason,
        )

        val encryptedFile = createEncryptedPdf("locked.pdf", "secret123")
        val allowedEncrypted = store.importFromUriDetailed(Uri.fromFile(encryptedFile), allowEncrypted = true)
        assertTrue(allowedEncrypted is PdfImportResult.Success)
        assertTrue((allowedEncrypted as PdfImportResult.Success).document.isEncrypted)

        val rejectedEncrypted = store.importFromUriDetailed(Uri.fromFile(encryptedFile), allowEncrypted = false)
        assertTrue(rejectedEncrypted is PdfImportResult.Failure)
        assertEquals(
            PdfImportFailureReason.PasswordProtected,
            (rejectedEncrypted as PdfImportResult.Failure).reason,
        )
        assertTrue(rejectedEncrypted.userMessage().contains("password", ignoreCase = true))
    }

    // ── 4. AppViewModel single-PDF external pipeline ──────────────────────────

    @Test
    fun singleExternalPdfEmitsBufferedOpenEventAndResetsBusy() = runBlocking {
        val vm = AppViewModel(app)
        val valid = createValidPdf("external_single.pdf", pages = 2)

        // Trigger BEFORE collecting openDocumentEvents to verify cold-start buffering
        vm.handleIncomingExternalUris(listOf(Uri.fromFile(valid)))

        val opened = withTimeout(5_000L) { vm.openDocumentEvents.first() }
        awaitIdle(vm)

        assertFalse("busy must reset to false after import", vm.busy.value)
        assertEquals(2, opened.pageCount)
        assertTrue(vm.documents.value.any { it.id == opened.id })
    }

    @Test
    fun unreadableOrEmptyExternalPdfClearsBusyAndShowsSpecificSnackbar() = runBlocking {
        val vm = AppViewModel(app)
        val emptyFile = tempFolder.newFile("zero_byte.pdf")

        val snackbarDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000L) { vm.snackbarEvents.first() }
        }
        vm.handleIncomingExternalUris(listOf(Uri.fromFile(emptyFile)))

        val event = snackbarDeferred.await()
        awaitIdle(vm)

        assertFalse("busy must reset to false on failure", vm.busy.value)
        assertTrue(
            "Expected empty-file explanation, got: ${event.message}",
            event.message.contains("empty", ignoreCase = true),
        )
    }

    // ── 5. AppViewModel multi-PDF share sheet pipeline ────────────────────────

    @Test
    fun multiExternalPdfsPopulateSheetAndSupportImportSeparately() = runBlocking {
        val vm = AppViewModel(app)
        val pdf1 = createValidPdf("Invoice_1042.pdf", pages = 2)
        val pdf2 = createValidPdf("Invoice_1043.pdf", pages = 4)
        val uris = listOf(Uri.fromFile(pdf1), Uri.fromFile(pdf2))

        vm.handleIncomingExternalUris(uris)
        val pending = vm.pendingExternalShare.value
        assertNotNull(pending)
        assertEquals(2, pending!!.uris.size)

        val snackbarDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000L) { vm.snackbarEvents.first() }
        }
        vm.confirmExternalShareImportSeparately()

        val snackbar = snackbarDeferred.await()
        awaitIdle(vm)

        assertNull("Sheet must dismiss after choosing Import separately", vm.pendingExternalShare.value)
        assertFalse(vm.busy.value)
        assertTrue(snackbar.message.contains("Imported 2 PDFs"))
    }

    @Test
    fun multiExternalPdfsMergeIntoOneAndEmitOpenEvent() = runBlocking {
        val vm = AppViewModel(app)
        val pdf1 = createValidPdf("Part1.pdf", pages = 2)
        val pdf2 = createValidPdf("Part2.pdf", pages = 3)
        val uris = listOf(Uri.fromFile(pdf1), Uri.fromFile(pdf2))

        vm.handleIncomingExternalUris(uris)
        assertNotNull(vm.pendingExternalShare.value)

        vm.confirmExternalShareMerge()

        val merged = withTimeout(5_000L) { vm.openDocumentEvents.first() }
        awaitIdle(vm)

        assertNull("Sheet must dismiss after choosing Merge", vm.pendingExternalShare.value)
        assertFalse(vm.busy.value)
        assertEquals(5, merged.pageCount)
    }

    @Test
    fun dismissPendingExternalShareClearsSheetState() {
        val vm = AppViewModel(app)
        val uris = listOf(Uri.parse("content://docs/a.pdf"), Uri.parse("content://docs/b.pdf"))
        vm.handleIncomingExternalUris(uris)
        assertNotNull(vm.pendingExternalShare.value)

        vm.dismissPendingExternalShare()
        assertNull(vm.pendingExternalShare.value)
    }

    @Test
    fun previewLabelFormatsPageCountAndEncryptedStates() {
        val uri = Uri.parse("content://docs/test.pdf")
        assertEquals(
            "Invoice_1042.pdf (2 pages)",
            formatSharedPdfPreviewLabel(app, SharedPdfPreview(uri, "Invoice_1042.pdf", pageCount = 2)),
        )
        assertEquals(
            "Single.pdf (1 page)",
            formatSharedPdfPreviewLabel(app, SharedPdfPreview(uri, "Single.pdf", pageCount = 1)),
        )
        assertEquals(
            "Secret.pdf (Locked)",
            formatSharedPdfPreviewLabel(app, SharedPdfPreview(uri, "Secret.pdf", isEncrypted = true)),
        )
        assertEquals(
            "Unknown.pdf",
            formatSharedPdfPreviewLabel(app, SharedPdfPreview(uri, "Unknown.pdf")),
        )
    }

    // ── 6. Incoming URI security validation ───────────────────────────────────

    @Test
    fun incomingUriValidatorBlocksAppPrivateFilesAndSelfFileProvider() = runBlocking {
        val privateCachePdf = File(app.cacheDir, "private_working.pdf").apply {
            createValidPdf("seed_cache.pdf", 1).copyTo(this, overwrite = true)
        }
        val privateFilesPdf = File(app.filesDir, "private_doc.pdf").apply {
            createValidPdf("seed_files.pdf", 1).copyTo(this, overwrite = true)
        }
        val selfProviderUri = Uri.parse("content://${app.packageName}.fileprovider/documents/secret.pdf")
        val unsupportedSchemeUri = Uri.parse("javascript:alert(1)")

        assertFalse(
            "file:// into cacheDir must be rejected",
            com.mattar.app.data.ImportUriValidator.isAllowedExternalUri(app, Uri.fromFile(privateCachePdf)),
        )
        assertFalse(
            "file:// into filesDir must be rejected",
            com.mattar.app.data.ImportUriValidator.isAllowedExternalUri(app, Uri.fromFile(privateFilesPdf)),
        )
        assertFalse(
            "Self FileProvider content:// URI must be rejected",
            com.mattar.app.data.ImportUriValidator.isAllowedExternalUri(app, selfProviderUri),
        )
        assertFalse(
            "Non-content/file schemes must be rejected",
            com.mattar.app.data.ImportUriValidator.isAllowedExternalUri(app, unsupportedSchemeUri),
        )

        // External file:// outside app-private dirs and external content:// remain allowed
        val externalPdf = createValidPdf("allowed_external.pdf", 1)
        assertTrue(
            "External file:// URI should be allowed",
            com.mattar.app.data.ImportUriValidator.isAllowedExternalUri(app, Uri.fromFile(externalPdf)),
        )
        val externalCacheDir = requireNotNull(app.externalCacheDir)
        val externalCachePdf = File.createTempFile("viewer-test-", ".pdf", externalCacheDir).apply {
            externalPdf.copyTo(this, overwrite = true)
        }
        try {
            assertTrue(
                "externalCacheDir file:// URI should be allowed for local test fixtures",
                com.mattar.app.data.ImportUriValidator.isAllowedExternalUri(app, Uri.fromFile(externalCachePdf)),
            )
            val externalCacheImport = DocumentStore(app).importFromUriDetailed(Uri.fromFile(externalCachePdf))
            assertTrue(
                "externalCacheDir file:// URI should import cleanly",
                externalCacheImport is PdfImportResult.Success,
            )
        } finally {
            externalCachePdf.delete()
        }
        assertTrue(
            "External content:// URI should be allowed",
            com.mattar.app.data.ImportUriValidator.isAllowedExternalUri(app, Uri.parse("content://com.other.provider/doc.pdf")),
        )

        // DocumentStore.importFromUriDetailed rejects private URIs
        val store = DocumentStore(app)
        assertTrue(store.importFromUriDetailed(Uri.fromFile(privateCachePdf)) is PdfImportResult.Failure)
        assertTrue(store.importFromUriDetailed(Uri.fromFile(privateFilesPdf)) is PdfImportResult.Failure)
        assertTrue(store.importFromUriDetailed(selfProviderUri) is PdfImportResult.Failure)

        // AppViewModel.handleIncomingExternalUris drops private URIs without importing
        val vm = AppViewModel(app)
        withTimeout(10_000) { vm.libraryLoaded.first { it } }
        val countBefore = vm.documents.value.size
        vm.handleIncomingExternalUris(listOf(Uri.fromFile(privateCachePdf), selfProviderUri))
        awaitIdle(vm)
        assertEquals(countBefore, vm.documents.value.size)
        assertNull(vm.pendingExternalShare.value)
    }

    @Test
    fun externalCacheFileUriPassesValidatorAndImports() {
        val externalCacheDir = requireNotNull(app.externalCacheDir) {
            "External cache directory should be available"
        }
        val smokePdf = File.createTempFile("mattar-viewer-test-", ".pdf", externalCacheDir)
        try {
            createValidPdf("seed_fixture.pdf", 1).copyTo(smokePdf, overwrite = true)
            val uri = Uri.fromFile(smokePdf)
            assertTrue(
                "externalCacheDir file:// URI must be allowed by ImportUriValidator",
                com.mattar.app.data.ImportUriValidator.isAllowedExternalUri(app, uri),
            )
            val result = DocumentStore(app).importFromUriDetailed(uri)
            assertTrue("Expected externalCacheDir PDF import to succeed, got $result", result is PdfImportResult.Success)
            assertEquals(1, (result as PdfImportResult.Success).document.pageCount)
        } finally {
            smokePdf.delete()
        }
    }

    @Test
    fun incomingUriValidatorBlocksUserInfoPrefixesEncodedAtAndCaseVariants() {
        val ownAuthority = "${app.packageName}.fileprovider"
        val blockedUris = listOf(
            "content://$ownAuthority/documents/sample.pdf",
            "content://0@$ownAuthority/documents/sample.pdf",
            "content://10@$ownAuthority/documents/sample.pdf",
            "content://0%40$ownAuthority/documents/sample.pdf",
            "content://${ownAuthority.uppercase()}/documents/sample.pdf",
            "content://0@${ownAuthority.uppercase()}/documents/sample.pdf",
            "content://0%40${ownAuthority.uppercase()}/documents/sample.pdf",
            "content://0@com.other.provider/doc.pdf",
            "content://0%40com.other.provider/doc.pdf",
        )

        for (raw in blockedUris) {
            assertFalse(
                "URI must be rejected by ImportUriValidator: $raw",
                ImportUriValidator.isAllowedExternalUri(app, Uri.parse(raw)),
            )
        }

        assertTrue(
            "Standard third-party content:// URI without userinfo must remain allowed",
            ImportUriValidator.isAllowedExternalUri(app, Uri.parse("content://com.other.provider/doc.pdf")),
        )
    }

    @Test
    fun deferredMaintenanceRemovesStaleFilesWithoutInterruptingImports() {
        for (encrypted in listOf(false, true)) {
            val store = DocumentStore(app)
            val stale = File(store.documentsDirectory(), ".tmp_import_abandoned.pdf").apply { writeText("stale") }
            val source = if (encrypted) createEncryptedPdf("locked.pdf", "password") else createValidPdf("ordinary.pdf")
            val uri = Uri.parse("content://com.other.provider/${source.name}")
            // Run cleanup after the last byte is copied, before the store inspects the file.
            Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) {
                object : ByteArrayInputStream(source.readBytes()) {
                    override fun close() {
                        super.close()
                        store.runDeferredMaintenance()
                    }
                }
            }

            val result = store.importFromUriDetailed(uri)
            assertFalse(stale.exists())
            check(result is PdfImportResult.Success) { "Interrupted import of ${source.name}: $result" }
            assertEquals(encrypted, result.document.isEncrypted)
            assertArrayEquals(source.readBytes(), result.document.file.readBytes())
        }
    }

    @Test
    fun saveRevalidatesPersistedSourceBeforeOpeningOutputStream() = runBlocking {
        val uri = Uri.parse("content://${app.packageName}.fileprovider/document.pdf")
        var opened = false
        Shadows.shadowOf(app.contentResolver).registerOutputStreamSupplier(uri) {
            opened = true
            ByteArrayOutputStream()
        }
        val vm = openEditorWithWritableSource(uri)
        try {
            val edited = createValidPdf("edited.pdf").readBytes()
            requireNotNull(vm.editor.value.workingFile).writeBytes(edited)
            val result = vm.saveEditorDetailedAwait(silent = true)
            assertTrue(result.savedLocally)
            assertFalse(result.savedExternally)
            assertTrue(result.needsSaveAsFallback)
            val doc = requireNotNull(vm.editor.value.doc)
            assertArrayEquals(edited, doc.file.readBytes())
            assertFalse(doc.sourceWritable)
            assertFalse(requireNotNull(vm.store.getDocument(doc.id)).sourceWritable)
            val retry = vm.saveEditorDetailedAwait(silent = true)
            assertTrue(retry.savedLocally)
            assertFalse(retry.needsSaveAsFallback)
            assertFalse(opened)
        } finally {
            vm.closeEditor()
        }
    }

    @Test
    fun saveWritesEditedBytesToAllowedPersistedSource() = runBlocking {
        val uri = Uri.parse("content://com.other.provider/document.pdf")
        val output = ByteArrayOutputStream()
        Shadows.shadowOf(app.contentResolver).registerOutputStreamSupplier(uri) { output }
        val vm = openEditorWithWritableSource(uri)
        try {
            val edited = createValidPdf("edited.pdf").readBytes()
            requireNotNull(vm.editor.value.workingFile).writeBytes(edited)
            val result = vm.saveEditorDetailedAwait(silent = true)
            assertTrue(result.savedLocally)
            assertTrue(result.savedExternally)
            assertFalse(result.needsSaveAsFallback)
            assertArrayEquals(edited, output.toByteArray())
            assertTrue(requireNotNull(vm.editor.value.doc).sourceWritable)
        } finally {
            vm.closeEditor()
        }
    }

    private suspend fun openEditorWithWritableSource(uri: Uri): AppViewModel {
        // Simulate a writable link recorded by an earlier version of the app.
        val store = DocumentStore(app)
        val original = requireNotNull(
            store.createTemplateDocument(name = "original.pdf", template = PageTemplate.BLANK, pageCount = 2),
        )
        requireNotNull(store.updateSourceLink(original.id, uri.toString(), sourceWritable = true))

        val vm = AppViewModel(app)
        withTimeout(10_000) { vm.libraryLoaded.first { it } }
        val doc = requireNotNull(vm.store.getDocument(original.id))
        assertTrue(doc.sourceWritable)
        vm.editorSessionFactory = { file ->
            PdfDocumentSession.createForTesting(
                pageInfos = List(doc.pageCount) { PdfPageInfo(index = it, widthPt = 612f, heightPt = 792f) },
                file = file,
            )
        }
        vm.openEditor(doc)
        val state = withTimeout(10_000) { vm.editor.first { !it.isLoading } }
        checkNotNull(state.session) { "Failed to open editor: ${state.error}" }
        return vm
    }

    @Test
    fun incomingUriValidatorBlocksAllOwnDeclaredProviderAuthoritiesEvenWhenUnresolved() {
        val pkgInfo = Shadows.shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName)
        val originalProviders = pkgInfo.providers
        val customProvider = ProviderInfo().apply {
            packageName = app.packageName
            name = "com.mattar.app.TestExtraProvider"
            authority = "${app.packageName}.extra1;${app.packageName}.extra2"
            applicationInfo = pkgInfo.applicationInfo
            enabled = true
        }
        pkgInfo.providers = (originalProviders?.toList().orEmpty() + customProvider).toTypedArray()
        try {
            assertNull(
                "Precondition: uppercase extra authority is not resolved by resolveContentProvider",
                app.packageManager.resolveContentProvider("${app.packageName.uppercase()}.EXTRA2", 0),
            )
            assertFalse(
                "First semicolon-delimited own authority must be rejected",
                ImportUriValidator.isAllowedExternalUri(
                    app,
                    Uri.parse("content://${app.packageName}.extra1/private.pdf"),
                ),
            )
            assertFalse(
                "Second semicolon-delimited own authority (uppercase) must be rejected",
                ImportUriValidator.isAllowedExternalUri(
                    app,
                    Uri.parse("content://${app.packageName.uppercase()}.EXTRA2/private.pdf"),
                ),
            )
            assertTrue(
                "Third-party content:// URI must still be allowed",
                ImportUriValidator.isAllowedExternalUri(
                    app,
                    Uri.parse("content://com.other.provider/doc.pdf"),
                ),
            )
        } finally {
            pkgInfo.providers = originalProviders
        }
    }
}
