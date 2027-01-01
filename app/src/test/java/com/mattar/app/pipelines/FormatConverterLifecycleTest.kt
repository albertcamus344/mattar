package com.mattar.app.pipelines

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FormatConverterLifecycleTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
    }

    private fun createSolidBitmap(width: Int, height: Int, color: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bmp ->
            Canvas(bmp).drawColor(color)
        }

    private fun writeImageFile(
        name: String,
        width: Int,
        height: Int,
        color: Int,
        format: Bitmap.CompressFormat,
        quality: Int = 85,
    ): File {
        val file = tempFolder.newFile(name)
        val bmp = createSolidBitmap(width, height, color)
        try {
            FileOutputStream(file).use { fos ->
                assertTrue(bmp.compress(format, quality, fos))
            }
        } finally {
            bmp.recycle()
        }
        return file
    }

    private fun createTextPdf(name: String, pageCount: Int): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            repeat(pageCount) { idx ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, 720f)
                    cs.showText("Page ${idx + 1}")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    @Test
    fun exportPagesToImages_recyclesEveryPageBitmapAndPreservesProgress() = runBlocking {
        val pdfFile = createTextPdf("multi_page.pdf", pageCount = 3)
        val outDir = tempFolder.newFolder("page_exports")
        val recycledBitmaps = mutableListOf<Bitmap>()
        val progressEvents = mutableListOf<Pair<Int, Int>>()

        val converter = FormatConverter(context, textBackend = null).apply {
            onBitmapRecycledForTest = { recycledBitmaps.add(it) }
        }

        val result = converter.exportPagesToImages(
            pdfFile = pdfFile,
            outputDirectory = outDir,
            format = ExportImageFormat.JPEG,
            dpi = 72f,
            onProgress = { current, total -> progressEvents.add(current to total) },
        )

        assertTrue("exportPagesToImages must succeed: ${result.exceptionOrNull()}", result.isSuccess)
        val exported = result.getOrThrow()
        assertEquals(3, exported.size)
        assertEquals(
            listOf("multi_page_page_1.jpg", "multi_page_page_2.jpg", "multi_page_page_3.jpg"),
            exported.map { it.name },
        )
        assertTrue(exported.all { it.exists() && it.length() > 0L })
        assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), progressEvents)
        assertEquals(3, recycledBitmaps.size)
        assertTrue("Every rendered page bitmap must be recycled", recycledBitmaps.all { it.isRecycled })
    }

    @Test
    fun exportPagesToImages_recyclesBitmapWhenOutputWriteFails() = runBlocking {
        val pdfFile = createTextPdf("write_failure.pdf", pageCount = 1)
        val outDir = tempFolder.newFolder("write_failure_out")
        // Create a directory colliding with the target output file so FileOutputStream throws IOException.
        assertTrue(File(outDir, "write_failure_page_1.png").mkdirs())

        val recycledBitmaps = mutableListOf<Bitmap>()
        val converter = FormatConverter(context, textBackend = null).apply {
            onBitmapRecycledForTest = { recycledBitmaps.add(it) }
        }

        val result = converter.exportPagesToImages(
            pdfFile = pdfFile,
            outputDirectory = outDir,
            format = ExportImageFormat.PNG,
            dpi = 72f,
        )

        assertTrue("Expected failure when output path is a directory", result.isFailure)
        assertEquals(1, recycledBitmaps.size)
        assertTrue("Rendered bitmap must still be recycled in finally", recycledBitmaps.single().isRecycled)
    }

    @Test
    fun sharedFormImageIsExtractedOnceRegardlessOfTraversalDepthAndPageOrder() = runBlocking {
        val converter = FormatConverter(context, textBackend = null)
        for (deepFirst in listOf(true, false)) {
            val file = tempFolder.newFile("forms_$deepFirst.pdf")
            PDDocument().use { doc ->
                fun form() = PDFormXObject(doc).apply {
                    bBox = PDRectangle(100f, 100f)
                    resources = PDResources()
                }
                val leaf = form()
                val bitmap = createSolidBitmap(24, 24, Color.RED)
                try {
                    leaf.resources.add(LosslessFactory.createFromImage(doc, bitmap))
                } finally {
                    bitmap.recycle()
                }
                val shared = form().apply { resources.add(leaf) }
                var nested = shared
                repeat(3) { nested = form().apply { resources.add(nested) } }
                val forms = if (deepFirst) listOf(nested, shared) else listOf(shared, nested)
                for (item in forms) {
                    val page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { it.drawForm(item) }
                }
                doc.save(file)
            }
            val output = converter.extractEmbeddedImages(file, tempFolder.newFolder(), ExportImageFormat.PNG).getOrThrow()
            assertEquals(listOf("forms_${deepFirst}_asset_1.png"), output.map { it.name })
        }
    }

    @Test
    fun extractEmbeddedImages_deduplicatesSharedCosStreamsAcrossPagesAndFormsAndRecyclesAllBitmaps() = runBlocking {
        val pdfFile = tempFolder.newFile("shared_xobjects.pdf")
        PDDocument().use { doc ->
            val sharedBmp = createSolidBitmap(24, 24, Color.BLUE)
            val nestedBmp = createSolidBitmap(20, 20, Color.GREEN)
            val distinctSameSizeBmp = createSolidBitmap(24, 24, Color.RED)
            val tinyBmp = createSolidBitmap(4, 4, Color.YELLOW)
            try {
                val sharedImg = LosslessFactory.createFromImage(doc, sharedBmp)
                val nestedImg = LosslessFactory.createFromImage(doc, nestedBmp)
                val distinctImg = LosslessFactory.createFromImage(doc, distinctSameSizeBmp)
                val tinyImg = LosslessFactory.createFromImage(doc, tinyBmp)

                val sharedForm = PDFormXObject(doc).apply {
                    bBox = PDRectangle(100f, 100f)
                    resources = PDResources().apply {
                        add(sharedImg)
                        add(nestedImg)
                    }
                }

                val page1 = PDPage(PDRectangle.A4)
                doc.addPage(page1)
                PDPageContentStream(doc, page1).use { cs ->
                    cs.drawImage(sharedImg, 20f, 700f, 24f, 24f)
                    cs.drawForm(sharedForm)
                }

                val page2 = PDPage(PDRectangle.A4)
                doc.addPage(page2)
                PDPageContentStream(doc, page2).use { cs ->
                    cs.drawImage(sharedImg, 20f, 700f, 24f, 24f)
                    cs.drawForm(sharedForm)
                    cs.drawImage(distinctImg, 60f, 700f, 24f, 24f)
                    cs.drawImage(tinyImg, 100f, 700f, 4f, 4f)
                }
            } finally {
                sharedBmp.recycle()
                nestedBmp.recycle()
                distinctSameSizeBmp.recycle()
                tinyBmp.recycle()
            }
            doc.save(pdfFile)
        }

        val outDir = tempFolder.newFolder("extracted_assets")
        val recycledBitmaps = mutableListOf<Bitmap>()
        val converter = FormatConverter(context, textBackend = null).apply {
            onBitmapRecycledForTest = { recycledBitmaps.add(it) }
        }

        val result = converter.extractEmbeddedImages(
            pdfFile = pdfFile,
            outputDirectory = outDir,
            format = ExportImageFormat.PNG,
        )

        assertTrue("extractEmbeddedImages must succeed: ${result.exceptionOrNull()}", result.isSuccess)
        val extracted = result.getOrThrow()
        assertEquals(
            "Shared XObject must be exported once while distinct same-dimension XObject is preserved and <8x8 is skipped",
            3,
            extracted.size,
        )
        assertTrue(extracted.all { it.exists() && it.length() > 0L })
        assertEquals(
            "Only the 3 eligible >=8x8 COSStream images should be decoded and recycled (skipping <8x8 before decode)",
            3,
            recycledBitmaps.size,
        )
        assertTrue("Every decoded embedded bitmap must be recycled", recycledBitmaps.all { it.isRecycled })
    }

    @Test
    fun extractEmbeddedImages_fallsBackToPageRenderingAndRecyclesBitmapsWhenNoRasterXObjects() = runBlocking {
        val pdfFile = createTextPdf("text_only.pdf", pageCount = 2)
        val outDir = tempFolder.newFolder("fallback_assets")
        val recycledBitmaps = mutableListOf<Bitmap>()
        val converter = FormatConverter(context, textBackend = null).apply {
            onBitmapRecycledForTest = { recycledBitmaps.add(it) }
        }

        val result = converter.extractEmbeddedImages(
            pdfFile = pdfFile,
            outputDirectory = outDir,
            format = ExportImageFormat.PNG,
        )

        assertTrue("Fallback page rendering must succeed: ${result.exceptionOrNull()}", result.isSuccess)
        val exported = result.getOrThrow()
        assertEquals(2, exported.size)
        assertEquals(listOf("text_only_page_1.png", "text_only_page_2.png"), exported.map { it.name })
        assertEquals(2, recycledBitmaps.size)
        assertTrue("Fallback rendered page bitmaps must be recycled", recycledBitmaps.all { it.isRecycled })
    }

    @Test
    fun createPdfFromImages_embedsUprightJpegDirectlyWithoutPixelDecodeOrReencode() = runBlocking {
        val jpegFile = writeImageFile(
            name = "upright_photo.jpg",
            width = 64,
            height = 48,
            color = Color.rgb(40, 120, 200),
            format = Bitmap.CompressFormat.JPEG,
            quality = 73,
        )
        val originalJpegBytes = jpegFile.readBytes()
        val outPdf = File(tempFolder.root, "upright_direct.pdf")

        val recycledBitmaps = mutableListOf<Bitmap>()
        val converter = FormatConverter(context, textBackend = null).apply {
            onBitmapRecycledForTest = { recycledBitmaps.add(it) }
        }

        val result = converter.createPdfFromImageUris(
            imageUris = listOf(Uri.fromFile(jpegFile)),
            outputFile = outPdf,
            pageSize = null,
            marginPt = 10f,
        )

        assertTrue("createPdfFromImageUris must succeed: ${result.exceptionOrNull()}", result.isSuccess)
        assertTrue("No pixel bitmaps should be allocated for upright JPEGs", recycledBitmaps.isEmpty())

        PDDocument.load(outPdf).use { doc ->
            assertEquals(1, doc.numberOfPages)
            val page = doc.getPage(0)
            assertEquals(84f, page.cropBox.width, 0.5f)
            assertEquals(68f, page.cropBox.height, 0.5f)

            val resources = page.resources
            val imageXObjects = resources.xObjectNames.mapNotNull { resources.getXObject(it) as? PDImageXObject }
            assertEquals(1, imageXObjects.size)
            val embedded = imageXObjects.single()
            assertEquals(64, embedded.width)
            assertEquals(48, embedded.height)
            val embeddedRawBytes = embedded.cosObject.createRawInputStream().use { it.readBytes() }
            assertArrayEquals(
                "Upright JPEG stream bytes must be embedded verbatim without re-encoding",
                originalJpegBytes,
                embeddedRawBytes,
            )
        }
    }

    @Test
    fun createPdfFromImages_recyclesRawAndRotatedBitmapsForExifRotatedJpegAndPng() = runBlocking {
        val rotatedJpeg = writeImageFile(
            name = "rotated_photo.jpg",
            width = 40,
            height = 20,
            color = Color.MAGENTA,
            format = Bitmap.CompressFormat.JPEG,
            quality = 85,
        )
        ExifInterface(rotatedJpeg.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val originalRotatedBytes = rotatedJpeg.readBytes()

        val pngFile = writeImageFile(
            name = "diagram.png",
            width = 32,
            height = 24,
            color = Color.CYAN,
            format = Bitmap.CompressFormat.PNG,
        )

        val outPdf = File(tempFolder.root, "fallback_images.pdf")
        val recycledBitmaps = mutableListOf<Bitmap>()
        val converter = FormatConverter(context, textBackend = null).apply {
            onBitmapRecycledForTest = { recycledBitmaps.add(it) }
        }

        val result = converter.createPdfFromImageUris(
            imageUris = listOf(Uri.fromFile(rotatedJpeg), Uri.fromFile(pngFile)),
            outputFile = outPdf,
            pageSize = null,
            marginPt = 0f,
        )

        assertTrue("createPdfFromImageUris must succeed: ${result.exceptionOrNull()}", result.isSuccess)
        // Rotated JPEG allocates rawBmp + fixedBmp (2), PNG allocates rawBmp (1) -> 3 recycled bitmaps total.
        assertEquals(3, recycledBitmaps.size)
        assertTrue("All fallback bitmaps (rawBmp and fixedBmp) must be recycled", recycledBitmaps.all { it.isRecycled })
        assertEquals("rawBmp and fixedBmp for rotated JPEG must be distinct instances", 3, recycledBitmaps.toSet().size)

        PDDocument.load(outPdf).use { doc ->
            assertEquals(2, doc.numberOfPages)

            val page0 = doc.getPage(0)
            val img0 = page0.resources.xObjectNames
                .mapNotNull { page0.resources.getXObject(it) as? PDImageXObject }
                .single()
            assertEquals("90-degree EXIF rotation must swap width and height", 20, img0.width)
            assertEquals("90-degree EXIF rotation must swap width and height", 40, img0.height)
            val embeddedRotatedBytes = img0.cosObject.createRawInputStream().use { it.readBytes() }
            assertFalse(
                "EXIF-rotated JPEG must go through orientation fallback rather than raw stream copy",
                originalRotatedBytes.contentEquals(embeddedRotatedBytes),
            )

            val page1 = doc.getPage(1)
            val img1 = page1.resources.xObjectNames
                .mapNotNull { page1.resources.getXObject(it) as? PDImageXObject }
                .single()
            assertEquals(32, img1.width)
            assertEquals(24, img1.height)
            val pngBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(pngFile.absolutePath, pngBounds)
            assertEquals("image/png", pngBounds.outMimeType)
        }
    }

    @Test
    fun createPdfFromImages_handlesMirroredExifOrientationsAndRecyclesBitmaps() = runBlocking {
        val mirroredOrientations = listOf(
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL to false,
            ExifInterface.ORIENTATION_FLIP_VERTICAL to false,
            ExifInterface.ORIENTATION_TRANSPOSE to true,
            ExifInterface.ORIENTATION_TRANSVERSE to true,
        )

        val imageFiles = mirroredOrientations.map { (orientation, _) ->
            writeImageFile(
                name = "mirrored_$orientation.jpg",
                width = 40,
                height = 20,
                color = Color.BLUE,
                format = Bitmap.CompressFormat.JPEG,
                quality = 85,
            ).also { file ->
                ExifInterface(file.absolutePath).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                    saveAttributes()
                }
            }
        }

        val outPdf = File(tempFolder.root, "mirrored_images.pdf")
        val recycledBitmaps = mutableListOf<Bitmap>()
        val converter = FormatConverter(context, textBackend = null).apply {
            onBitmapRecycledForTest = { recycledBitmaps.add(it) }
        }

        val result = converter.createPdfFromImageUris(
            imageUris = imageFiles.map { Uri.fromFile(it) },
            outputFile = outPdf,
            pageSize = null,
            marginPt = 0f,
        )

        assertTrue("createPdfFromImageUris must succeed: ${result.exceptionOrNull()}", result.isSuccess)
        // Each mirrored JPEG allocates rawBmp + fixedBmp -> 2 * 4 = 8 distinct recycled bitmaps.
        assertEquals(8, recycledBitmaps.size)
        assertTrue(recycledBitmaps.all { it.isRecycled })
        assertEquals(8, recycledBitmaps.toSet().size)

        PDDocument.load(outPdf).use { doc ->
            assertEquals(4, doc.numberOfPages)
            mirroredOrientations.forEachIndexed { idx, (orientation, swapsAxes) ->
                val page = doc.getPage(idx)
                val img = page.resources.xObjectNames
                    .mapNotNull { page.resources.getXObject(it) as? PDImageXObject }
                    .single()
                if (swapsAxes) {
                    assertEquals("EXIF $orientation must swap width/height", 20, img.width)
                    assertEquals("EXIF $orientation must swap width/height", 40, img.height)
                } else {
                    assertEquals("EXIF $orientation must preserve width/height", 40, img.width)
                    assertEquals("EXIF $orientation must preserve width/height", 20, img.height)
                }
            }
        }
    }

    @Test
    fun exportToDocx_propagatesCancellationFromRasterizerInsteadOfSwallowing() = runBlocking {
        val pdfFile = createTextPdf("cancel_word.pdf", pageCount = 1)
        val outDocx = File(context.cacheDir, "cancel_word_${System.nanoTime()}.docx")
        val converter = FormatConverter(context, textBackend = null).apply {
            rasterizerBackendOverride = object : PdfNativeBackend {
                override fun openDocument(file: File): PdfNativeDocument {
                    throw CancellationException("cancelled during docx rasterization")
                }

                override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument {
                    throw CancellationException("cancelled during docx rasterization")
                }
            }
        }

        try {
            try {
                converter.exportToDocx(pdfFile = pdfFile, outputFile = outDocx)
                fail("Expected CancellationException to propagate from exportToDocx")
            } catch (expected: CancellationException) {
                assertEquals("cancelled during docx rasterization", expected.message)
            }
            assertFalse("Cancelled exportToDocx must not produce output docx", outDocx.exists())
        } finally {
            outDocx.delete()
        }
    }

    @Test
    fun createPdfFromImageUris_propagatesCancellationFromContentStreamCopy() = runBlocking {
        val uri = Uri.parse("content://com.example.gallery/cancel_image.jpg")
        val cancellingStream = object : InputStream() {
            override fun read(): Int {
                throw CancellationException("cancelled during image URI stream copy")
            }
        }
        Shadows.shadowOf(context.contentResolver).registerInputStream(uri, cancellingStream)

        val outPdf = File(tempFolder.root, "cancelled_uri_pdf.pdf")
        val converter = FormatConverter(context, textBackend = null)

        try {
            converter.createPdfFromImageUris(
                imageUris = listOf(uri),
                outputFile = outPdf,
            )
            fail("Expected CancellationException to propagate from createPdfFromImageUris")
        } catch (expected: CancellationException) {
            assertEquals("cancelled during image URI stream copy", expected.message)
        }
        assertFalse("Cancelled createPdfFromImageUris must not leave partial PDF", outPdf.exists())
    }
}
