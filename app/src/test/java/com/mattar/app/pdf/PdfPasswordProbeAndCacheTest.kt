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
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PdfPasswordProbeAndCacheTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(app)
        PdfPasswordHelper.clearCacheForTests()
        PdfPasswordHelper.resetFallbackLoadCountForTests()
    }

    private fun createClassicUnencryptedPdf(name: String, pageCount: Int = 2, payloadRepeats: Int = 1): File {
        val file = tempFolder.newFile(name)
        val line = "Mattar PDF trailer probe benchmark payload line ".repeat(payloadRepeats)
        PDDocument().use { doc ->
            repeat(pageCount) { idx ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 10f)
                    cs.newLineAtOffset(36f, 750f)
                    cs.showText("Page ${idx + 1}: ${line.take(200)}")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    /**
     * Builds a minimal valid PDF 1.5+ file with a `/Type /XRef` cross-reference stream
     * (no classic `trailer` keyword).
     */
    private fun createXrefStreamPdf(name: String, extraDictEntries: String = ""): File {
        val file = tempFolder.newFile(name)
        val out = ByteArrayOutputStream()

        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))

        writeAscii("%PDF-1.5\n%\u00E2\u00E3\u00CF\u00D3\n")
        val off1 = out.size()
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        val off2 = out.size()
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
        val off3 = out.size()
        writeAscii("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n")
        val xrefOffset = out.size()

        // Cross-reference stream with /W [1 2 1] for 5 entries (obj 0..4)
        val streamData = ByteArrayOutputStream().apply {
            fun entry(type: Int, f2: Int, f3: Int) {
                write(type)
                write((f2 shr 8) and 0xFF)
                write(f2 and 0xFF)
                write(f3)
            }
            entry(0, 0, 255)
            entry(1, off1, 0)
            entry(1, off2, 0)
            entry(1, off3, 0)
            entry(1, xrefOffset, 0)
        }.toByteArray()

        writeAscii(
            "4 0 obj\n<< /Type /XRef /Size 5 /Root 1 0 R /W [1 2 1] $extraDictEntries /Length ${streamData.size} >>\nstream\n",
        )
        out.write(streamData)
        writeAscii("\nendstream\nendobj\nstartxref\n$xrefOffset\n%%EOF\n")

        file.writeBytes(out.toByteArray())
        return file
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

    @Test
    fun classicTrailerUnencryptedPdfSkipsPdfBoxLoad() {
        val plain = createClassicUnencryptedPdf("classic_plain.pdf", pageCount = 4)

        assertEquals(PdfTrailerProbeResult.UNENCRYPTED, PdfTrailerProbe.probe(plain))
        assertFalse(PdfPasswordHelper.isPasswordProtected(plain))
        assertEquals(
            "Standard unencrypted classic-trailer PDF must not invoke PDDocument.load",
            0L,
            PdfPasswordHelper.fallbackLoadCountForTests(),
        )
    }

    @Test
    fun xrefStreamUnencryptedPdfSkipsPdfBoxLoad() {
        val xrefPdf = createXrefStreamPdf("xref_stream_plain.pdf")

        // Verify PDFBox can open the synthetic PDF 1.5+ xref stream file
        assertEquals(1, PDDocument.load(xrefPdf).use { it.numberOfPages })

        PdfPasswordHelper.clearCacheForTests()
        PdfPasswordHelper.resetFallbackLoadCountForTests()

        assertEquals(PdfTrailerProbeResult.UNENCRYPTED, PdfTrailerProbe.probe(xrefPdf))
        assertFalse(PdfPasswordHelper.isPasswordProtected(xrefPdf))
        assertEquals(
            "Standard unencrypted PDF 1.5+ xref stream must not invoke PDDocument.load",
            0L,
            PdfPasswordHelper.fallbackLoadCountForTests(),
        )
    }

    @Test
    fun userPasswordAndOwnerPasswordOnlyPdfsPreserveExactBehavior() {
        val plain = createClassicUnencryptedPdf("enc_source.pdf", pageCount = 2)

        // 1. User-password-protected PDF -> true (falls back to PDFBox)
        val userLocked = tempFolder.newFile("user_locked.pdf")
        assertTrue(
            PdfPasswordHelper.encryptFile(
                source = plain,
                destination = userLocked,
                config = EncryptionConfig(userPassword = "user-secret", ownerPassword = "owner-secret"),
            ),
        )
        PdfPasswordHelper.clearCacheForTests()
        PdfPasswordHelper.resetFallbackLoadCountForTests()
        assertEquals(PdfTrailerProbeResult.FALLBACK, PdfTrailerProbe.probe(userLocked))
        assertTrue(PdfPasswordHelper.isPasswordProtected(userLocked))
        assertEquals(1L, PdfPasswordHelper.fallbackLoadCountForTests())

        // Second call hits cache without invoking PDDocument.load again
        assertTrue(PdfPasswordHelper.isPasswordProtected(userLocked))
        assertEquals(1L, PdfPasswordHelper.fallbackLoadCountForTests())

        // 2. Owner-password-only PDF (empty user password) -> false (via PDFBox fallback)
        val ownerOnly = tempFolder.newFile("owner_only.pdf")
        assertTrue(
            PdfPasswordHelper.encryptFile(
                source = plain,
                destination = ownerOnly,
                config = EncryptionConfig(
                    userPassword = "",
                    ownerPassword = "owner-only-secret",
                    canPrint = true,
                    canModify = false,
                ),
            ),
        )
        PdfPasswordHelper.clearCacheForTests()
        PdfPasswordHelper.resetFallbackLoadCountForTests()
        assertEquals(PdfTrailerProbeResult.FALLBACK, PdfTrailerProbe.probe(ownerOnly))
        assertFalse(
            "Owner-password-only PDF opens with empty user password and must return false",
            PdfPasswordHelper.isPasswordProtected(ownerOnly),
        )
        assertEquals(1L, PdfPasswordHelper.fallbackLoadCountForTests())
    }

    @Test
    fun hexEscapedEncryptKeyAndMalformedTrailersFallBack() {
        // Hex-escaped /#45ncrypt in XRef stream dictionary must trigger FALLBACK
        val hexEscaped = createXrefStreamPdf("hex_escaped_encrypt.pdf", extraDictEntries = "/#45ncrypt 99 0 R")
        assertEquals(PdfTrailerProbeResult.FALLBACK, PdfTrailerProbe.probe(hexEscaped))

        // Truncated trailer must trigger FALLBACK
        val truncated = tempFolder.newFile("truncated.pdf").apply {
            writeText("%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\nxref\n0 1\n0000000000 65535 f \ntrailer\n<< /Size 1 /Root 1 0 R")
        }
        assertEquals(PdfTrailerProbeResult.FALLBACK, PdfTrailerProbe.probe(truncated))
        assertFalse(PdfPasswordHelper.isPasswordProtected(truncated))
        assertEquals(1L, PdfPasswordHelper.fallbackLoadCountForTests())

        // Non-PDF garbage must trigger FALLBACK
        val invalid = tempFolder.newFile("garbage.pdf").apply { writeText("not a pdf at all") }
        assertEquals(PdfTrailerProbeResult.FALLBACK, PdfTrailerProbe.probe(invalid))
    }

    @Test
    fun incrementalUpdateInheritingEncryptViaPrevFallsBack() {
        val base = createClassicUnencryptedPdf("inc_base.pdf", pageCount = 1)
        val encryptedBase = tempFolder.newFile("inc_encrypted_base.pdf")
        assertTrue(
            PdfPasswordHelper.encryptFile(
                source = base,
                destination = encryptedBase,
                config = EncryptionConfig(userPassword = "secret", ownerPassword = "owner"),
            ),
        )

        // Append a synthetic incremental update whose new trailer omits /Encrypt but points /Prev
        // to the original encrypted xref section.
        val baseBytes = encryptedBase.readBytes()
        val baseText = baseBytes.toString(Charsets.ISO_8859_1)
        val origStartXrefIdx = baseText.lastIndexOf("startxref")
        assertTrue(origStartXrefIdx > 0)
        val origXrefOffset = baseText
            .substring(origStartXrefIdx + "startxref".length)
            .trim()
            .lineSequence()
            .first()
            .trim()
            .toLong()

        val incXrefOffset = baseBytes.size
        val incUpdate = buildString {
            append("\nxref\n0 1\n0000000000 65535 f \n")
            append("trailer\n<< /Size 10 /Root 1 0 R /Prev ")
            append(origXrefOffset)
            append(" >>\nstartxref\n")
            append(incXrefOffset + 1)
            append("\n%%EOF\n")
        }.toByteArray(Charsets.US_ASCII)

        val combined = tempFolder.newFile("inc_combined.pdf")
        combined.writeBytes(baseBytes + incUpdate)

        assertEquals(
            "Incremental update whose /Prev trailer has /Encrypt must fall back to PDFBox",
            PdfTrailerProbeResult.FALLBACK,
            PdfTrailerProbe.probe(combined),
        )
    }

    @Test
    fun inPlaceReplacementInvalidatesCacheImmediately() {
        val target = createClassicUnencryptedPdf("inplace_target.pdf", pageCount = 2)

        // Warm cache as unencrypted
        assertFalse(PdfPasswordHelper.isPasswordProtected(target))
        assertEquals(0L, PdfPasswordHelper.fallbackLoadCountForTests())

        // 1. Encrypt in place via PdfPasswordHelper.encryptFile
        assertTrue(
            PdfPasswordHelper.encryptFile(
                source = target,
                destination = target,
                config = EncryptionConfig(userPassword = "pw-inplace", ownerPassword = "pw-owner"),
            ),
        )
        assertTrue(
            "In-place encryptFile must refresh/invalidate cache immediately",
            PdfPasswordHelper.isPasswordProtected(target),
        )

        // 2. Decrypt in place via PdfPasswordHelper.decryptToFile
        val decResult = PdfPasswordHelper.decryptToFile(target, target, "pw-inplace")
        assertTrue(decResult is PdfDecryptResult.Success)
        assertFalse(
            "In-place decryptToFile must refresh/invalidate cache immediately",
            PdfPasswordHelper.isPasswordProtected(target),
        )

        // 3. External replacement at the same path (plain -> encrypted)
        val encryptedDonor = tempFolder.newFile("donor_encrypted.pdf")
        assertTrue(
            PdfPasswordHelper.encryptFile(
                source = target,
                destination = encryptedDonor,
                config = EncryptionConfig(userPassword = "pw-ext", ownerPassword = "pw-ext-owner"),
            ),
        )
        val originalMtime = target.lastModified()
        encryptedDonor.copyTo(target, overwrite = true)
        // Even if filesystem timestamp tick didn't advance, length changed so stat key misses
        target.setLastModified(originalMtime)
        assertTrue(
            "External replacement with encrypted PDF at same path must immediately return true",
            PdfPasswordHelper.isPasswordProtected(target),
        )
    }

    @Test
    fun documentStoreReplaceFileInvalidatesCacheForSamePath() {
        val store = DocumentStore(app)
        val plain = createClassicUnencryptedPdf("store_replace_plain.pdf", pageCount = 2)
        val doc = (store.importFromUriDetailed(Uri.fromFile(plain)) as? PdfImportResult.Success)?.document!!
        assertFalse(PdfPasswordHelper.isPasswordProtected(doc.file))

        val encryptedReplacement = tempFolder.newFile("store_replace_enc.pdf")
        assertTrue(
            PdfPasswordHelper.encryptFile(
                source = plain,
                destination = encryptedReplacement,
                config = EncryptionConfig(userPassword = "store-pw", ownerPassword = "store-owner"),
            ),
        )
        val updated = store.replaceFile(doc, encryptedReplacement, knownPageCount = 2, isEncrypted = true)
        assertNotNull(updated)
        assertTrue(PdfPasswordHelper.isPasswordProtected(updated!!.file))
    }

    @Test
    fun cacheIsThreadSafeUnderConcurrentReads() {
        val files = (1..12).map { i -> createClassicUnencryptedPdf("concurrent_$i.pdf", pageCount = 2) }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..48).map { idx ->
                Callable {
                    PdfPasswordHelper.isPasswordProtected(files[idx % files.size])
                }
            }
            val results = pool.invokeAll(tasks).map { it.get() }
            assertTrue(results.all { !it })
            assertEquals(0L, PdfPasswordHelper.fallbackLoadCountForTests())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun unencryptedFlowsRunZeroPdfBoxFallbackParsesAndScaleConstantTime() = runBlocking {
        val pdf5 = createClassicUnencryptedPdf("scale_5p.pdf", pageCount = 5, payloadRepeats = 4)
        val pdf50 = createClassicUnencryptedPdf("scale_50p.pdf", pageCount = 50, payloadRepeats = 4)
        val pdf100 = createClassicUnencryptedPdf("scale_100p.pdf", pageCount = 100, payloadRepeats = 4)

        // Warm up JVM classes before measuring cold probe latency
        assertFalse(PdfPasswordHelper.isPasswordProtected(pdf5))

        fun measureColdProbeMs(file: File): Double {
            PdfPasswordHelper.clearCacheForTests()
            PdfPasswordHelper.resetFallbackLoadCountForTests()
            val nanos = measureNanoTime {
                assertFalse(PdfPasswordHelper.isPasswordProtected(file))
            }
            assertEquals(
                "Cold probe on ${file.name} must not invoke PDDocument.load",
                0L,
                PdfPasswordHelper.fallbackLoadCountForTests(),
            )
            return nanos / 1_000_000.0
        }

        val t5Ms = measureColdProbeMs(pdf5)
        val t50Ms = measureColdProbeMs(pdf50)
        val t100Ms = measureColdProbeMs(pdf100)

        // O(1) tail probe should complete in well under 50ms even on a 100-page PDF
        assertTrue("Expected O(1) probe on 5-page PDF (<50ms), was ${t5Ms}ms", t5Ms < 50.0)
        assertTrue("Expected O(1) probe on 50-page PDF (<50ms), was ${t50Ms}ms", t50Ms < 50.0)
        assertTrue("Expected O(1) probe on 100-page PDF (<50ms), was ${t100Ms}ms", t100Ms < 50.0)

        // Verify withDecryptedTempFile passes original file through with zero fallback parses
        PdfPasswordHelper.clearCacheForTests()
        PdfPasswordHelper.resetFallbackLoadCountForTests()
        var passedFile: File? = null
        PdfPasswordHelper.withDecryptedTempFile(pdf50, password = null, tempDir = tempFolder.root) { readable ->
            passedFile = readable
        }
        assertEquals(pdf50.canonicalPath, passedFile?.canonicalPath)
        assertEquals(0L, PdfPasswordHelper.fallbackLoadCountForTests())

        // Verify openEditor runs zero fallback parses on a 50-page unencrypted PDF
        val vm = AppViewModel(app)
        vm.editorSessionFactory = { f -> PdfDocumentSession(f, fakePdfBoxBackend(), textBackend = null) }
        val imported50 = (vm.store.importFromUriDetailed(Uri.fromFile(pdf50)) as? PdfImportResult.Success)?.document!!
        PdfPasswordHelper.clearCacheForTests()
        PdfPasswordHelper.resetFallbackLoadCountForTests()
        vm.openEditor(imported50)
        waitUntil { vm.editor.value.session != null && !vm.editor.value.isLoading }
        assertFalse(vm.editor.value.requiresPassword)
        assertEquals(0L, PdfPasswordHelper.fallbackLoadCountForTests())
        vm.closeEditor()
        waitUntil { vm.editor.value.session == null }

        // Verify N=5 unencrypted merge runs zero fallback parses during password checks
        val store = DocumentStore(app)
        val mergeInputs = (1..5).map { idx ->
            val f = createClassicUnencryptedPdf("merge_unenc_$idx.pdf", pageCount = 3)
            (store.importFromUriDetailed(Uri.fromFile(f)) as? PdfImportResult.Success)?.document!!
        }
        PdfPasswordHelper.clearCacheForTests()
        PdfPasswordHelper.resetFallbackLoadCountForTests()
        val merged = store.mergeDocuments(mergeInputs, customTitle = "Merged Unencrypted.pdf")
        assertNotNull(merged)
        assertEquals(15, merged!!.pageCount)
        assertFalse(merged.isEncrypted)
        assertEquals(
            "Unencrypted N=5 merge must invoke zero PDDocument.load fallback checks",
            0L,
            PdfPasswordHelper.fallbackLoadCountForTests(),
        )
    }
}
