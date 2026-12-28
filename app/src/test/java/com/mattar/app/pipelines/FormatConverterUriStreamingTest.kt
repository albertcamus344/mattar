package com.mattar.app.pipelines

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FormatConverterUriStreamingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
    }

    private fun writeImageFile(
        file: File,
        width: Int,
        height: Int,
        format: Bitmap.CompressFormat,
        draw: (Canvas) -> Unit = { it.drawColor(Color.BLUE) },
    ): File {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(bmp))
            FileOutputStream(file).use { fos ->
                assertTrue(bmp.compress(format, 90, fos))
            }
        } finally {
            bmp.recycle()
        }
        return file
    }

    @Test
    fun createPdfFromImageUris_passesUprightJpegThroughWithoutRecompressionAndCleansScratch() = runBlocking {
        val jpegFile = writeImageFile(
            file = tempFolder.newFile("upright_photo.jpg"),
            width = 160,
            height = 120,
            format = Bitmap.CompressFormat.JPEG,
        )
        val originalJpegBytes = jpegFile.readBytes()
        val outputPdf = tempFolder.newFile("from_uris_passthrough.pdf")
        val recycledBitmaps = mutableListOf<Bitmap>()

        val converter = FormatConverter(context, textBackend = null).apply {
            onBitmapRecycledForTest = { recycledBitmaps.add(it) }
        }

        val result = converter.createPdfFromImageUris(
            imageUris = listOf(Uri.fromFile(jpegFile)),
            outputFile = outputPdf,
            pageSize = PDRectangle.A4,
        )

        assertTrue("createPdfFromImageUris must succeed: ${result.exceptionOrNull()}", result.isSuccess)
        val created = result.getOrThrow()
        assertEquals(1, created.pageCount)
        assertTrue("Zero bitmaps should be decoded for upright JPEG passthrough", recycledBitmaps.isEmpty())

        PDDocument.load(outputPdf).use { doc ->
            assertEquals(1, doc.numberOfPages)
            val resources = doc.getPage(0).resources
            val xObjName = resources.xObjectNames.single()
            val imageXObj = resources.getXObject(xObjName) as PDImageXObject
            val embeddedBytes = imageXObj.cosObject.createRawInputStream().use { it.readBytes() }
            assertArrayEquals(
                "Upright JPEG must be embedded verbatim via JPEGFactory.createFromStream",
                originalJpegBytes,
                embeddedBytes,
            )
        }

        val leftoverScratch = context.cacheDir.listFiles()?.filter { it.name.startsWith(".tmp_image_uris_to_pdf_scratch_") }.orEmpty()
        assertTrue("Scratch directories must be deleted after completion", leftoverScratch.isEmpty())
    }

    @Test
    fun createPdfFromImageUris_handlesExifRotationAndFlipAndRejectsDisallowedPrivateUris() = runBlocking {
        // 1. Rotated 90 degrees JPEG (120x60 raw -> 60x120 upright).
        val rotatedFile = writeImageFile(
            file = tempFolder.newFile("rotated_90.jpg"),
            width = 120,
            height = 60,
            format = Bitmap.CompressFormat.JPEG,
        )
        ExifInterface(rotatedFile.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }

        // 2. Horizontally flipped JPEG (100x50).
        val flippedFile = writeImageFile(
            file = tempFolder.newFile("flipped_h.jpg"),
            width = 100,
            height = 50,
            format = Bitmap.CompressFormat.JPEG,
        ) { canvas ->
            canvas.drawColor(Color.RED)
            val paint = android.graphics.Paint().apply { color = Color.GREEN }
            canvas.drawRect(0f, 0f, 50f, 50f, paint)
        }
        ExifInterface(flippedFile.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_FLIP_HORIZONTAL.toString())
            saveAttributes()
        }

        // 3. Disallowed app-private file URI inside context.filesDir (must be skipped by ImportUriValidator).
        val privateFile = writeImageFile(
            file = File(context.filesDir, "private_blocked_image.jpg"),
            width = 80,
            height = 80,
            format = Bitmap.CompressFormat.JPEG,
        )

        try {
            val outputPdf = tempFolder.newFile("mixed_uris.pdf")
            val converter = FormatConverter(context, textBackend = null)
            val result = converter.createPdfFromImageUris(
                imageUris = listOf(
                    Uri.fromFile(rotatedFile),
                    Uri.fromFile(privateFile),
                    Uri.fromFile(flippedFile),
                ),
                outputFile = outputPdf,
                pageSize = null, // FIT_IMAGE so page dimensions reflect transformed image aspect ratio
                marginPt = 0f,
            )

            assertTrue("createPdfFromImageUris must succeed: ${result.exceptionOrNull()}", result.isSuccess)
            val created = result.getOrThrow()
            assertEquals("Disallowed private URI must be skipped, reporting actual embedded page count", 2, created.pageCount)

            PDDocument.load(outputPdf).use { doc ->
                assertEquals(2, doc.numberOfPages)
                val p0Box = doc.getPage(0).cropBox
                // 120x60 rotated 90 degrees becomes 60x120 (portrait).
                assertTrue("Rotated page 0 should be portrait (w=${p0Box.width}, h=${p0Box.height})", p0Box.height > p0Box.width)
                val p1Box = doc.getPage(1).cropBox
                assertTrue("Flipped page 1 should remain landscape (w=${p1Box.width}, h=${p1Box.height})", p1Box.width > p1Box.height)
            }
        } finally {
            privateFile.delete()
        }
    }
}
