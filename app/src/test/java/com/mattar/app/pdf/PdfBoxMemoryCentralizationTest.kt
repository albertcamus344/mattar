package com.mattar.app.pdf

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.data.PdfImportResult
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.pipelines.CompressionConfig
import com.mattar.app.pipelines.CompressionLevel
import com.mattar.app.pipelines.CompressionPipeline
import com.mattar.app.pipelines.ExportImageFormat
import com.mattar.app.pipelines.FormatConverter
import com.mattar.app.pipelines.OcrDocumentResult
import com.mattar.app.pipelines.OcrPageResult
import com.mattar.app.pipelines.OcrPipeline
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfBoxMemoryCentralizationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PdfBoxRuntime.ensureInitialized(app)
        File(app.filesDir, "documents").deleteRecursively()
        File(app.filesDir, "trash").deleteRecursively()
        File(app.filesDir, "documents.json").delete()
        File(app.filesDir, "documents.json.bak").delete()
        File(app.cacheDir, "store_temp").deleteRecursively()
    }

    private fun createTextPdf(name: String, pages: List<String>): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            for (text in pages) {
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

    private fun createImagePdf(name: String): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.rgb(40, 120, 200))
            val img = LosslessFactory.createFromImage(doc, bmp)
            bmp.recycle()
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(img, 36f, 36f, 200f, 200f)
            }
            doc.save(file)
        }
        return file
    }

    private fun createEncryptedPdf(name: String, password: String, pages: List<String>): File {
        val plain = createTextPdf("plain_$name", pages)
        val encrypted = tempFolder.newFile(name)
        assertTrue(
            PdfPasswordHelper.encryptFile(
                source = plain,
                destination = encrypted,
                config = EncryptionConfig(userPassword = password, ownerPassword = ""),
            ),
        )
        return encrypted
    }

    private fun createPngImage(name: String): File {
        val file = tempFolder.newFile(name)
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(80, 160, 220))
        FileOutputStream(file).use { fos ->
            bmp.compress(Bitmap.CompressFormat.PNG, 90, fos)
        }
        bmp.recycle()
        return file
    }

    @Test
    fun pdfBoxMemoryFactory_configuresMixedMemoryAndTempDirAndFiresMergeHook() {
        val customTemp = tempFolder.newFolder("custom_scratch")
        val setting = PdfBoxMemory.createMemoryUsageSetting(tempDir = customTemp)
        assertTrue(setting.isMainMemoryRestricted)
        assertTrue(setting.useTempFile())
        assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, setting.maxMainMemoryBytes)
        assertEquals(customTemp, setting.tempDir)

        val captured = mutableListOf<MemoryUsageSetting>()
        val prevMergeHook = PdfBoxMemory.onMergeDocuments
        PdfBoxMemory.onMergeDocuments = { captured.add(it) }
        try {
            val mergeSetting = PdfBoxMemory.createMergeMemoryUsageSetting(tempDir = customTemp)
            assertEquals(1, captured.size)
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, mergeSetting.maxMainMemoryBytes)
            assertTrue(mergeSetting.isMainMemoryRestricted)
            assertTrue(mergeSetting.useTempFile())
            assertEquals(customTemp, mergeSetting.tempDir)
        } finally {
            PdfBoxMemory.onMergeDocuments = prevMergeHook
        }
    }

    @Test
    fun mergeDocuments_plaintextUsesBoundedMerger_readsPageCountOnce_andCleansUpScratch() {
        val store = DocumentStore(app, textBackend = null)
        val pdf1 = createTextPdf("plain_merge_1.pdf", listOf("Page 1A", "Page 1B"))
        val pdf2 = createTextPdf("plain_merge_2.pdf", listOf("Page 2A"))
        val doc1 = (store.importFromUriDetailed(Uri.fromFile(pdf1)) as? PdfImportResult.Success)?.document!!
        val doc2 = (store.importFromUriDetailed(Uri.fromFile(pdf2)) as? PdfImportResult.Success)?.document!!

        val mergeSettings = mutableListOf<MemoryUsageSetting>()
        val createSettings = mutableListOf<MemoryUsageSetting>()
        val pageCountReads = mutableListOf<File>()

        val prevMergeHook = PdfBoxMemory.onMergeDocuments
        val prevCreateHook = PdfBoxMemory.onCreateDocument
        val prevReadHook = store.onReadPageCount
        PdfBoxMemory.onMergeDocuments = { mergeSettings.add(it) }
        PdfBoxMemory.onCreateDocument = { createSettings.add(it) }
        store.onReadPageCount = { pageCountReads.add(it) }

        try {
            val merged = store.mergeDocuments(listOf(doc1, doc2), "Plain Merged.pdf")
            assertNotNull("Plain merge should succeed", merged)
            assertEquals(3, merged!!.pageCount)
            assertFalse(merged.isEncrypted)

            assertEquals("Expected one bounded merge call", 1, mergeSettings.size)
            assertTrue(mergeSettings.first().isMainMemoryRestricted)
            assertTrue(mergeSettings.first().useTempFile())
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, mergeSettings.first().maxMainMemoryBytes)
            assertTrue("Strategy 1 should not fall back to Strategy 2", createSettings.isEmpty())
            assertEquals("Strategy 1 merge must read page count exactly once", 1, pageCountReads.size)

            val docsDir = File(app.filesDir, "documents")
            val storeTempDir = File(app.cacheDir, "store_temp")
            assertTrue(docsDir.listFiles { f -> f.name.startsWith(".tmp_merge_") }.orEmpty().isEmpty())
            assertTrue(storeTempDir.listFiles { f -> f.name.startsWith(".tmp_merge_") }.orEmpty().isEmpty())
        } finally {
            PdfBoxMemory.onMergeDocuments = prevMergeHook
            PdfBoxMemory.onCreateDocument = prevCreateHook
            store.onReadPageCount = prevReadHook
        }
    }

    @Test
    fun mergeDocuments_encryptedStreamsSequentially_preservesEncryption_andCleansUpOnSuccessAndFailure() {
        val store = DocumentStore(app, textBackend = null)
        val enc1 = createEncryptedPdf("enc_merge_1.pdf", "pw-one", listOf("Secret 1A", "Secret 1B"))
        val enc2 = createEncryptedPdf("enc_merge_2.pdf", "pw-two", listOf("Secret 2A"))
        val plain3 = createTextPdf("plain_merge_3.pdf", listOf("Public 3A"))

        val doc1 = (store.importFromUriDetailed(Uri.fromFile(enc1)) as? PdfImportResult.Success)?.document!!
        val doc2 = (store.importFromUriDetailed(Uri.fromFile(enc2)) as? PdfImportResult.Success)?.document!!
        val doc3 = (store.importFromUriDetailed(Uri.fromFile(plain3)) as? PdfImportResult.Success)?.document!!

        val mergeSettings = mutableListOf<MemoryUsageSetting>()
        val createSettings = mutableListOf<MemoryUsageSetting>()
        val pageCountReads = mutableListOf<File>()

        val prevMergeHook = PdfBoxMemory.onMergeDocuments
        val prevCreateHook = PdfBoxMemory.onCreateDocument
        val prevReadHook = store.onReadPageCount
        PdfBoxMemory.onMergeDocuments = { mergeSettings.add(it) }
        PdfBoxMemory.onCreateDocument = { createSettings.add(it) }
        store.onReadPageCount = { pageCountReads.add(it) }

        try {
            val merged = store.mergeDocuments(
                docs = listOf(doc1, doc2, doc3),
                customTitle = "Encrypted Merged.pdf",
                passwords = mapOf(doc1.id to "pw-one", doc2.id to "pw-two"),
            )
            assertNotNull("Encrypted merge should succeed", merged)
            assertEquals(4, merged!!.pageCount)
            assertTrue("Merged output should remain encrypted", merged.isEncrypted)
            assertTrue(PdfPasswordHelper.isPasswordProtected(merged.file))
            assertEquals(4, PdfBoxMemory.load(merged.file, "pw-one").use { it.numberOfPages })

            assertEquals("Encrypted merge must use bounded PDFMergerUtility", 1, mergeSettings.size)
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, mergeSettings.first().maxMainMemoryBytes)
            assertTrue(mergeSettings.first().isMainMemoryRestricted)
            assertTrue(mergeSettings.first().useTempFile())
            assertTrue("Encrypted merge must not fall back to simultaneous open-sources loop", createSettings.isEmpty())
            assertEquals("Encrypted merge must read page count exactly once", 1, pageCountReads.size)

            val docsDir = File(app.filesDir, "documents")
            val storeTempDir = File(app.cacheDir, "store_temp")
            assertTrue(docsDir.listFiles { f -> f.name.startsWith(".tmp_merge_") }.orEmpty().isEmpty())
            assertTrue(storeTempDir.listFiles { f -> f.name.startsWith(".tmp_merge_") || f.name.startsWith(".tmp_dec_") }.orEmpty().isEmpty())

            // Wrong password on second input after first succeeds must fail cleanly with zero leftover files
            val failedMerge = store.mergeDocuments(
                docs = listOf(doc1, doc2),
                customTitle = "Should Fail.pdf",
                passwords = mapOf(doc1.id to "pw-one", doc2.id to "wrong-pw"),
            )
            assertNull("Merge with wrong password must return null", failedMerge)
            assertTrue(docsDir.listFiles { f -> f.name.startsWith(".tmp_merge_") }.orEmpty().isEmpty())
            assertTrue(storeTempDir.listFiles { f -> f.name.startsWith(".tmp_merge_") || f.name.startsWith(".tmp_dec_") }.orEmpty().isEmpty())
        } finally {
            PdfBoxMemory.onMergeDocuments = prevMergeHook
            PdfBoxMemory.onCreateDocument = prevCreateHook
            store.onReadPageCount = prevReadHook
        }
    }

    @Test
    fun createFromImages_usesPdfBoxMemoryCreateDocument_andCleansUpScratch() {
        val store = DocumentStore(app, textBackend = null)
        val imgFile = createPngImage("photo_1.png")

        val createSettings = mutableListOf<MemoryUsageSetting>()
        val prevCreateHook = PdfBoxMemory.onCreateDocument
        PdfBoxMemory.onCreateDocument = { createSettings.add(it) }

        try {
            val created = store.createFromImages(listOf(Uri.fromFile(imgFile)))
            assertNotNull("createFromImages should succeed", created)
            assertEquals(1, created!!.pageCount)
            assertEquals(1, createSettings.size)
            assertTrue(createSettings.first().isMainMemoryRestricted)
            assertTrue(createSettings.first().useTempFile())
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, createSettings.first().maxMainMemoryBytes)

            val docsDir = File(app.filesDir, "documents")
            val storeTempDir = File(app.cacheDir, "store_temp")
            assertTrue(docsDir.listFiles { f -> f.name.startsWith(".tmp_images_") }.orEmpty().isEmpty())
            assertTrue(storeTempDir.listFiles { f -> f.name.startsWith(".tmp_images_scratch_") }.orEmpty().isEmpty())
        } finally {
            PdfBoxMemory.onCreateDocument = prevCreateHook
        }
    }

    @Test
    fun pdfDocumentOperations_splitAndExtract_usePdfBoxMemoryHooks_andCleanUpScratch() {
        val sourcePdf = createTextPdf("multi_page.pdf", listOf("P1", "P2", "P3"))
        val splitOutDir = tempFolder.newFolder("split_out")
        val extractOut = File(tempFolder.root, "extracted.pdf")

        val loadCalls = mutableListOf<Pair<File, Long>>()
        val createSettings = mutableListOf<MemoryUsageSetting>()
        val prevLoadHook = PdfBoxMemory.onLoadFile
        val prevCreateHook = PdfBoxMemory.onCreateDocument
        PdfBoxMemory.onLoadFile = { f, cap -> loadCalls.add(f to cap) }
        PdfBoxMemory.onCreateDocument = { createSettings.add(it) }

        try {
            val engine = PdfDocumentOperations()
            val parts = engine.splitDocument(sourcePdf, listOf(0..0, 1..2), splitOutDir)
            assertEquals(2, parts.size)
            assertEquals(1, loadCalls.size)
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, loadCalls.first().second)
            assertEquals(2, createSettings.size)
            createSettings.forEach { setting ->
                assertTrue(setting.isMainMemoryRestricted)
                assertTrue(setting.useTempFile())
                assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, setting.maxMainMemoryBytes)
                assertFalse("Scratch dir must be deleted after splitDocument", setting.tempDir?.exists() == true)
            }

            loadCalls.clear()
            createSettings.clear()

            val extracted = engine.extractPages(sourcePdf, listOf(0, 2), extractOut)
            assertTrue("extractPages should succeed", extracted)
            assertEquals(1, loadCalls.size)
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, loadCalls.first().second)
            assertEquals(1, createSettings.size)
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, createSettings.first().maxMainMemoryBytes)
            assertFalse("Scratch dir must be deleted after extractPages", createSettings.first().tempDir?.exists() == true)
        } finally {
            PdfBoxMemory.onLoadFile = prevLoadHook
            PdfBoxMemory.onCreateDocument = prevCreateHook
        }
    }

    @Test
    fun compressionFormatConverterAndOcrPipelines_usePdfBoxMemoryHooks_andCleanUpScratch() = runBlocking {
        val imagePdf = createImagePdf("pipeline_img.pdf")
        val textPdf = createTextPdf("pipeline_text.pdf", listOf("Pipeline OCR Text"))
        val pngFile = createPngImage("pipeline_photo.png")

        val loadCalls = mutableListOf<Pair<File, Long>>()
        val createSettings = mutableListOf<MemoryUsageSetting>()
        val prevLoadHook = PdfBoxMemory.onLoadFile
        val prevCreateHook = PdfBoxMemory.onCreateDocument
        PdfBoxMemory.onLoadFile = { f, cap -> loadCalls.add(f to cap) }
        PdfBoxMemory.onCreateDocument = { createSettings.add(it) }

        try {
            // CompressionPipeline.compress
            val compressedOut = File(tempFolder.root, "compressed.pdf")
            val compRes = CompressionPipeline(app).compress(
                inputFile = imagePdf,
                outputFile = compressedOut,
                config = CompressionConfig(level = CompressionLevel.BALANCED),
            )
            assertTrue("Compression should succeed: ${compRes.exceptionOrNull()}", compRes.isSuccess)
            assertEquals(1, loadCalls.size)
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, loadCalls.first().second)
            assertTrue(app.cacheDir.listFiles { f -> f.name.startsWith(".tmp_compress_scratch_") }.orEmpty().isEmpty())

            // FormatConverter.exportPagesToImages
            loadCalls.clear()
            val converter = FormatConverter(app, textBackend = null)
            val exportImgDir = tempFolder.newFolder("export_imgs")
            val exportRes = converter.exportPagesToImages(textPdf, exportImgDir, ExportImageFormat.PNG, dpi = 72f)
            assertTrue("exportPagesToImages should succeed: ${exportRes.exceptionOrNull()}", exportRes.isSuccess)
            assertEquals(1, loadCalls.size)
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, loadCalls.first().second)
            assertTrue(app.cacheDir.listFiles { f -> f.name.startsWith(".tmp_export_images_scratch_") }.orEmpty().isEmpty())

            // FormatConverter.extractEmbeddedImages
            loadCalls.clear()
            val extractImgDir = tempFolder.newFolder("extract_imgs")
            val extractRes = converter.extractEmbeddedImages(imagePdf, extractImgDir, ExportImageFormat.PNG)
            assertTrue("extractEmbeddedImages should succeed: ${extractRes.exceptionOrNull()}", extractRes.isSuccess)
            assertEquals(1, loadCalls.size)
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, loadCalls.first().second)
            assertTrue(app.cacheDir.listFiles { f -> f.name.startsWith(".tmp_extract_images_scratch_") }.orEmpty().isEmpty())

            // FormatConverter.createPdfFromImages
            createSettings.clear()
            val imgPdfOut = File(tempFolder.root, "from_imgs.pdf")
            val createRes = converter.createPdfFromImages(listOf(pngFile), imgPdfOut)
            assertTrue("createPdfFromImages should succeed: ${createRes.exceptionOrNull()}", createRes.isSuccess)
            assertEquals(1, createSettings.size)
            assertTrue(createSettings.first().isMainMemoryRestricted)
            assertTrue(createSettings.first().useTempFile())
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, createSettings.first().maxMainMemoryBytes)
            assertTrue(app.cacheDir.listFiles { f -> f.name.startsWith(".tmp_images_to_pdf_scratch_") }.orEmpty().isEmpty())

            // OcrPipeline.recognizeDocument
            loadCalls.clear()
            val ocrPipeline = OcrPipeline(app, textBackend = null)
            val ocrRes = ocrPipeline.recognizeDocument(textPdf)
            assertTrue("recognizeDocument should succeed: ${ocrRes.exceptionOrNull()}", ocrRes.isSuccess)
            assertEquals(1, loadCalls.size)
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, loadCalls.first().second)
            assertTrue(app.cacheDir.listFiles { f -> f.name.startsWith(".tmp_ocr_recognize_scratch_") }.orEmpty().isEmpty())

            // OcrPipeline.injectSearchableTextLayer
            loadCalls.clear()
            val ocrOut = File(tempFolder.root, "ocr_out.pdf")
            val injected = ocrPipeline.injectSearchableTextLayer(
                pdfFile = textPdf,
                outputFile = ocrOut,
                ocrResult = OcrDocumentResult(
                    pages = listOf(
                        OcrPageResult(
                            pageIndex = 0,
                            text = "Pipeline OCR Text",
                            lines = emptyList(),
                            wordCount = 3,
                            charCount = 17,
                            wasRasterScanned = false,
                        ),
                    ),
                    totalWords = 3,
                    totalChars = 17,
                    scannedPagesCount = 0,
                ),
            )
            assertTrue("injectSearchableTextLayer should succeed", injected)
            assertEquals(1, loadCalls.size)
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, loadCalls.first().second)
            assertTrue(app.cacheDir.listFiles { f -> f.name.startsWith(".tmp_ocr_inject_scratch_") }.orEmpty().isEmpty())
        } finally {
            PdfBoxMemory.onLoadFile = prevLoadHook
            PdfBoxMemory.onCreateDocument = prevCreateHook
        }
    }
}
