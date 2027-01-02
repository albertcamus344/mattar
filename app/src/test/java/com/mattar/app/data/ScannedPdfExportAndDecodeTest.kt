package com.mattar.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.create.ScanFilterPreset
import com.mattar.app.pdf.PdfBoxMemory
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScannedPdfExportAndDecodeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exportScannedPages_streams32PagesWithSingleLiveBitmapAndDelaysCacheCleanup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)
        val sessionDir = File(context.cacheDir, "test_scan_session_${System.nanoTime()}").apply { mkdirs() }
        val sentinelFile = File(sessionDir, "raw_0.jpg").apply { writeText("raw-capture") }

        val yieldedBitmaps = mutableListOf<Bitmap>()
        var maxConcurrentLiveBitmaps = 0
        var closeCount = 0

        val source = object : ScannedPageSource {
            override val pageCount: Int = 32

            override fun renderPage(index: Int): ScannedPagePayload {
                assertTrue(
                    "Session cache must not be deleted before export completes (page $index)",
                    sentinelFile.exists(),
                )
                val liveBefore = yieldedBitmaps.count { !it.isRecycled }
                assertEquals(
                    "Previous export bitmaps must be recycled before rendering page $index",
                    0,
                    liveBefore,
                )
                val bmp = createBitmap(320, 440)
                val canvas = Canvas(bmp)
                canvas.drawColor(Color.WHITE)
                val paint = Paint().apply { color = Color.rgb(30 + index * 5, 60, 140) }
                canvas.drawRect(24f, 24f, 296f, 120f, paint)
                yieldedBitmaps.add(bmp)
                val liveNow = yieldedBitmaps.count { !it.isRecycled }
                if (liveNow > maxConcurrentLiveBitmaps) {
                    maxConcurrentLiveBitmaps = liveNow
                }
                val encoding = if (index % 3 == 0) {
                    ScannedPageEncoding.MONOCHROME_CCITT
                } else {
                    ScannedPageEncoding.COLOR_JPEG
                }
                return ScannedPagePayload(
                    bitmap = bmp,
                    encoding = encoding,
                    recycleAfterEmbed = true,
                )
            }

            override fun close() {
                closeCount += 1
                sessionDir.deleteRecursively()
            }
        }

        val doc = store.exportScannedPages(source, "32 Page Streaming Scan.pdf", ScanExportOptions())?.document
        assertNotNull("32-page scanned PDF should be created", doc)
        assertEquals(32, doc!!.pageCount)
        assertEquals("At most one export bitmap should be live at a time", 1, maxConcurrentLiveBitmaps)
        assertTrue("All yielded bitmaps must be recycled after export", yieldedBitmaps.all { it.isRecycled })
        assertEquals("source.close() must be invoked once", 1, closeCount)
        assertFalse("Session cache should be deleted after export finishes", sessionDir.exists())
    }

    @Test
    fun exportScannedPages_embedsHighDpiJpegAndCcittGroup4StreamsCompactly(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)

        fun makeColorPage(): Bitmap = createBitmap(1800, 2400).also { bmp ->
            val pixels = IntArray(1800 * 2400)
            var seed = 0x1234567
            for (y in 0 until 2400) {
                val row = y * 1800
                val grad = (y * 28) / 2400
                for (x in 0 until 1800) {
                    seed = seed * 1664525 + 1013904223
                    val grain = ((seed ushr 24) and 0x0F) - 8
                    val r = (232 - grad + (x * 14) / 1800 + grain).coerceIn(0, 255)
                    val g = (228 - grad + grain).coerceIn(0, 255)
                    val b = (218 - grad / 2 + grain).coerceIn(0, 255)
                    pixels[row + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            bmp.setPixels(pixels, 0, 1800, 0, 0, 1800, 2400)
            val canvas = Canvas(bmp)
            val paint = Paint()
            paint.color = Color.rgb(26, 72, 130)
            canvas.drawRect(120f, 140f, 1680f, 360f, paint)
            paint.color = Color.rgb(40, 44, 52)
            for (row in 0 until 18) {
                val y = 460f + row * 95f
                canvas.drawRect(140f, y, 1620f, y + 26f, paint)
            }
        }

        fun makeGrayscalePage(): Bitmap = createBitmap(1800, 2400).also { bmp ->
            val pixels = IntArray(1800 * 2400)
            var seed = 0x7654321
            for (y in 0 until 2400) {
                val row = y * 1800
                val grad = (y * 32) / 2400
                for (x in 0 until 1800) {
                    seed = seed * 1664525 + 1013904223
                    val grain = ((seed ushr 24) and 0x0F) - 8
                    val v = (230 - grad + grain).coerceIn(0, 255)
                    pixels[row + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                }
            }
            bmp.setPixels(pixels, 0, 1800, 0, 0, 1800, 2400)
            val canvas = Canvas(bmp)
            val paint = Paint().apply { color = Color.rgb(60, 60, 60) }
            for (row in 0 until 16) {
                val y = 260f + row * 110f
                canvas.drawRect(160f, y, 1640f, y + 32f, paint)
            }
        }

        fun makeBwPage(): Bitmap = createBitmap(1800, 2400).also { bmp ->
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            val paint = Paint().apply { color = Color.BLACK }
            // Solid black top half, white bottom half to verify CCITT polarity on decode
            canvas.drawRect(0f, 0f, 1800f, 1200f, paint)
        }

        // Build a LosslessFactory baseline PDF for file-size comparison
        val losslessFile = File(context.cacheDir, "lossless_baseline_${System.nanoTime()}.pdf")
        PDDocument().use { baselineDoc ->
            listOf(makeColorPage(), makeGrayscalePage(), makeBwPage()).forEach { bmp ->
                val page = PDPage(PDRectangle.A4)
                baselineDoc.addPage(page)
                val img = LosslessFactory.createFromImage(baselineDoc, bmp)
                PDPageContentStream(baselineDoc, page).use { cs ->
                    cs.drawImage(img, 24f, 24f, 540f, 720f)
                }
                bmp.recycle()
            }
            baselineDoc.save(losslessFile)
        }

        val source = object : ScannedPageSource {
            override val pageCount: Int = 3

            override fun renderPage(index: Int): ScannedPagePayload = when (index) {
                0 -> ScannedPagePayload(makeColorPage(), ScannedPageEncoding.COLOR_JPEG, recycleAfterEmbed = true)
                1 -> ScannedPagePayload(makeGrayscalePage(), ScannedPageEncoding.GRAYSCALE_JPEG, recycleAfterEmbed = true)
                else -> ScannedPagePayload(makeBwPage(), ScannedPageEncoding.MONOCHROME_CCITT, recycleAfterEmbed = true)
            }
        }

        val exported = store.exportScannedPages(source, "High DPI Mixed Scan.pdf", ScanExportOptions())?.document
        assertNotNull("Exported PDF must not be null", exported)
        assertEquals(3, exported!!.pageCount)

        val exportedFile = File(exported.filePath)
        assertTrue("Exported PDF must exist", exportedFile.exists())

        PDDocument.load(exportedFile).use { pdf ->
            assertEquals(3, pdf.numberOfPages)

            fun firstImage(pageIndex: Int): PDImageXObject {
                val resources = pdf.getPage(pageIndex).resources
                val name = resources.xObjectNames.first { resources.isImageXObject(it) }
                return resources.getXObject(name) as PDImageXObject
            }

            val colorImg = firstImage(0)
            assertEquals("Color page must use DCTDecode", COSName.DCT_DECODE, colorImg.cosObject.getItem(COSName.FILTER))
            assertEquals("Color page long edge must be 2400 px", 2400, max(colorImg.width, colorImg.height))

            val grayImg = firstImage(1)
            assertEquals("Grayscale page must use DCTDecode", COSName.DCT_DECODE, grayImg.cosObject.getItem(COSName.FILTER))
            assertEquals("Grayscale page long edge must be 2400 px", 2400, max(grayImg.width, grayImg.height))

            val bwImg = firstImage(2)
            assertEquals("B&W page must use CCITTFaxDecode", COSName.CCITTFAX_DECODE, bwImg.cosObject.getItem(COSName.FILTER))
            assertEquals("B&W page must be 1-bit per component", 1, bwImg.bitsPerComponent)
            assertEquals("B&W page long edge must be 2400 px", 2400, max(bwImg.width, bwImg.height))

            val decodedBw = bwImg.image
            try {
                val topPixel = decodedBw.getPixel(900, 300)
                val bottomPixel = decodedBw.getPixel(900, 1800)
                val topLuma = (Color.red(topPixel) * 77 + Color.green(topPixel) * 150 + Color.blue(topPixel) * 29) shr 8
                val bottomLuma = (Color.red(bottomPixel) * 77 + Color.green(bottomPixel) * 150 + Color.blue(bottomPixel) * 29) shr 8
                assertTrue("CCITT top half should decode as black (luma=$topLuma)", topLuma < 32)
                assertTrue("CCITT bottom half should decode as white (luma=$bottomLuma)", bottomLuma > 224)
            } finally {
                decodedBw.recycle()
            }
        }

        // Verify substantial size reduction vs LosslessFactory Flate RGB
        assertTrue(
            "Expected JPEG+CCITT PDF (${exportedFile.length()} B) to be much smaller than LosslessFactory (${losslessFile.length()} B)",
            exportedFile.length() < losslessFile.length() / 2,
        )
        losslessFile.delete()
    }

    @Test
    fun exportScannedPages_cleansUpTempFileAndClosesSourceOnFailure() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)
        var closed = false
        val failingSource = object : ScannedPageSource {
            override val pageCount: Int = 2

            override fun renderPage(index: Int): ScannedPagePayload? {
                if (index == 1) throw IllegalStateException("Simulated export failure")
                return ScannedPagePayload(createBitmap(200, 200), ScannedPageEncoding.COLOR_JPEG)
            }

            override fun close() {
                closed = true
            }
        }

        val result = store.exportScannedPages(failingSource, "Should Fail.pdf", ScanExportOptions())?.document
        assertNull("Failed export should return null", result)
        assertTrue("source.close() must still be called on failure", closed)
    }

    @Test
    fun decodeBitmapFromUri_downsamplesLargeImagesWithInSampleSize() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)

        assertEquals(1, store.calculateInSampleSize(1200, 800, 2400))
        assertEquals(1, store.calculateInSampleSize(4000, 3000, 2400))
        assertEquals(2, store.calculateInSampleSize(4800, 3600, 2400))
        assertEquals(4, store.calculateInSampleSize(9600, 7200, 2400))

        val largeFile = tempFolder.newFile("large_gallery_${System.nanoTime()}.jpg")
        val largeBmp = createBitmap(4800, 3600)
        Canvas(largeBmp).drawColor(Color.rgb(220, 220, 220))
        FileOutputStream(largeFile).use { out ->
            largeBmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
        }
        largeBmp.recycle()

        val decoded = store.decodeBitmapFromUri(Uri.fromFile(largeFile), maxLongEdge = 2400)
        largeFile.delete()

        assertNotNull("Decoded bitmap must not be null", decoded)
        assertEquals(2400, max(decoded!!.width, decoded.height))
        assertEquals(2400, decoded.width)
        assertEquals(1800, decoded.height)
        decoded.recycle()
    }

    @Test
    fun decodeBitmapFromUri_rotatesExif90_180_270Upright() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)

        fun createExifTaggedJpeg(orientation: Int): File {
            val file = tempFolder.newFile("exif_${orientation}_${System.nanoTime()}.jpg")
            // 400x200 landscape bitmap with a solid RED marker in the top-left corner (0..80, 0..80)
            val bmp = createBitmap(400, 200)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            val redPaint = Paint().apply { color = Color.RED }
            canvas.drawRect(0f, 0f, 80f, 80f, redPaint)
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            bmp.recycle()
            ExifInterface(file.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
            return file
        }

        fun assertRed(bitmap: Bitmap, x: Int, y: Int, label: String) {
            val px = bitmap.getPixel(x, y)
            assertTrue(
                "$label expected RED at ($x, $y), got R=${Color.red(px)} G=${Color.green(px)} B=${Color.blue(px)}",
                Color.red(px) > 180 && Color.green(px) < 80 && Color.blue(px) < 80,
            )
        }

        // EXIF 90° CW: 400x200 -> 200x400, top-left red moves to top-right
        val f90 = createExifTaggedJpeg(ExifInterface.ORIENTATION_ROTATE_90)
        val b90 = store.decodeBitmapFromUri(Uri.fromFile(f90))!!
        f90.delete()
        assertEquals(200, b90.width)
        assertEquals(400, b90.height)
        assertRed(b90, b90.width - 25, 25, "EXIF 90")
        b90.recycle()

        // EXIF 180°: 400x200 -> 400x200, top-left red moves to bottom-right
        val f180 = createExifTaggedJpeg(ExifInterface.ORIENTATION_ROTATE_180)
        val b180 = store.decodeBitmapFromUri(Uri.fromFile(f180))!!
        f180.delete()
        assertEquals(400, b180.width)
        assertEquals(200, b180.height)
        assertRed(b180, b180.width - 25, b180.height - 25, "EXIF 180")
        b180.recycle()

        // EXIF 270° CW: 400x200 -> 200x400, top-left red moves to bottom-left
        val f270 = createExifTaggedJpeg(ExifInterface.ORIENTATION_ROTATE_270)
        val b270 = store.decodeBitmapFromUri(Uri.fromFile(f270))!!
        f270.delete()
        assertEquals(200, b270.width)
        assertEquals(400, b270.height)
        assertRed(b270, 25, b270.height - 25, "EXIF 270")
        b270.recycle()
    }

    @Test
    fun exportScannedPages_matchesLandscapePortraitAndNonStandardPageBoxesWithSymmetricMargins() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)

        val source = object : ScannedPageSource {
            override val pageCount: Int = 3

            override fun renderPage(index: Int): ScannedPagePayload {
                val (w, h) = when (index) {
                    0 -> 2400 to 1700 // landscape A4-like scan
                    1 -> 1800 to 2400 // portrait standard scan
                    else -> 600 to 2400 // narrow receipt (non-standard aspect ratio)
                }
                val bmp = createBitmap(w, h)
                Canvas(bmp).drawColor(Color.WHITE)
                return ScannedPagePayload(bmp, ScannedPageEncoding.COLOR_JPEG, recycleAfterEmbed = true)
            }
        }

        val exported = store.exportScannedPages(source, "Mixed Orientation Scan.pdf", ScanExportOptions())?.document
        assertNotNull("Mixed orientation scan should export", exported)
        assertEquals(3, exported!!.pageCount)

        val cmRegex = Regex("""(-?\d+(?:\.\d+)?)\s+0\s+0\s+(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)\s+cm""")

        PDDocument.load(File(exported.filePath)).use { pdf ->
            // Page 0: 2400x1700 landscape -> landscape A4 with symmetric margins
            val landscapePage = pdf.getPage(0)
            val landBox = landscapePage.mediaBox
            assertTrue(
                "Landscape scan must produce landscape mediaBox (w=${landBox.width}, h=${landBox.height})",
                landBox.width > landBox.height,
            )
            assertEquals(PDRectangle.A4.height, landBox.width, 0.5f)
            assertEquals(PDRectangle.A4.width, landBox.height, 0.5f)

            val content = landscapePage.contents.readBytes().toString(Charsets.ISO_8859_1)
            val match = cmRegex.find(content)
            assertNotNull("Expected image draw transform in landscape content stream: $content", match)
            val drawW = match!!.groupValues[1].toFloat()
            val drawH = match.groupValues[2].toFloat()
            val x = match.groupValues[3].toFloat()
            val y = match.groupValues[4].toFloat()
            val rightMargin = landBox.width - (x + drawW)
            val topMargin = landBox.height - (y + drawH)
            assertTrue("Horizontal margins must be symmetric (left=$x, right=$rightMargin)", abs(x - rightMargin) < 0.25f)
            assertTrue("Vertical margins must be symmetric (bottom=$y, top=$topMargin)", abs(y - topMargin) < 0.25f)
            assertTrue("Landscape image should fill landscape width (drawW=$drawW)", drawW > 700f)
            assertTrue("Landscape image should fill landscape height (drawH=$drawH)", drawH > 500f)

            // Page 1: 1800x2400 portrait -> standard portrait A4
            val portraitBox = pdf.getPage(1).mediaBox
            assertTrue("Portrait scan must remain portrait", portraitBox.height > portraitBox.width)
            assertEquals(PDRectangle.A4.width, portraitBox.width, 0.5f)
            assertEquals(PDRectangle.A4.height, portraitBox.height, 0.5f)

            // A receipt still prints on the selected paper. Only Fit to scan changes the box.
            val receiptBox = pdf.getPage(2).mediaBox
            assertEquals(PDRectangle.A4.width, receiptBox.width, 0.5f)
            assertEquals(PDRectangle.A4.height, receiptBox.height, 0.5f)
        }
    }

    @Test
    fun exportScannedPages_encodesGrayscalePresetAs1ChannelDeviceGraySmallerThanColorJpeg() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)

        fun buildGrayscaleDocumentBitmap(): Bitmap = createBitmap(1600, 2200).also { bmp ->
            val pixels = IntArray(1600 * 2200)
            var seed = 0x55AA3311
            for (y in 0 until 2200) {
                val row = y * 1600
                val grad = (y * 30) / 2200
                for (x in 0 until 1600) {
                    seed = seed * 1664525 + 1013904223
                    val grain = ((seed ushr 24) and 0x0F) - 8
                    val v = (232 - grad + grain).coerceIn(0, 255)
                    pixels[row + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                }
            }
            bmp.setPixels(pixels, 0, 1600, 0, 0, 1600, 2200)
            val canvas = Canvas(bmp)
            val darkPaint = Paint().apply { color = Color.rgb(36, 36, 36) }
            canvas.drawRect(140f, 180f, 1460f, 420f, darkPaint)
            for (line in 0 until 14) {
                val y = 520f + line * 105f
                canvas.drawRect(140f, y, 1420f, y + 28f, darkPaint)
            }
        }

        val grayEncoding = ScanFilterPreset.GRAYSCALE.toPdfEncoding()
        assertEquals(ScannedPageEncoding.GRAYSCALE_JPEG, grayEncoding)

        val grayDoc = store.exportScannedPages(
            source = object : ScannedPageSource {
                override val pageCount: Int = 1

                override fun renderPage(index: Int): ScannedPagePayload =
                    ScannedPagePayload(buildGrayscaleDocumentBitmap(), grayEncoding, recycleAfterEmbed = true)
            },
            title = "Grayscale DeviceGray Test.pdf",
            exportOptions = ScanExportOptions(),
        )?.document
        val colorDoc = store.exportScannedPages(
            source = object : ScannedPageSource {
                override val pageCount: Int = 1

                override fun renderPage(index: Int): ScannedPagePayload =
                    ScannedPagePayload(buildGrayscaleDocumentBitmap(), ScannedPageEncoding.COLOR_JPEG, recycleAfterEmbed = true)
            },
            title = "Grayscale As Color Comparison.pdf",
            exportOptions = ScanExportOptions(),
        )?.document

        assertNotNull("Grayscale PDF should be created", grayDoc)
        assertNotNull("Color comparison PDF should be created", colorDoc)

        val grayFile = File(grayDoc!!.filePath)
        val colorFile = File(colorDoc!!.filePath)

        PDDocument.load(grayFile).use { pdf ->
            val resources = pdf.getPage(0).resources
            val imgName = resources.xObjectNames.first { resources.isImageXObject(it) }
            val grayImg = resources.getXObject(imgName) as PDImageXObject

            assertEquals("Grayscale scan must use DCTDecode", COSName.DCT_DECODE, grayImg.cosObject.getItem(COSName.FILTER))
            assertEquals("Grayscale scan must use DeviceGray color space", PDDeviceGray.INSTANCE, grayImg.colorSpace)
            assertEquals("Grayscale scan must declare COSName.DEVICEGRAY", COSName.DEVICEGRAY, grayImg.cosObject.getItem(COSName.COLORSPACE))
            assertEquals("Grayscale scan must be 8 bits per component", 8, grayImg.bitsPerComponent)

            val decoded = grayImg.image
            try {
                val headerPixel = decoded.getPixel(800, 300)
                val paperPixel = decoded.getPixel(800, 470)
                val headerLuma = (Color.red(headerPixel) * 77 + Color.green(headerPixel) * 150 + Color.blue(headerPixel) * 29) shr 8
                val paperLuma = (Color.red(paperPixel) * 77 + Color.green(paperPixel) * 150 + Color.blue(paperPixel) * 29) shr 8
                assertTrue("Decoded DeviceGray header bar should be dark (luma=$headerLuma)", headerLuma < 80)
                assertTrue("Decoded DeviceGray paper area should be bright (luma=$paperLuma)", paperLuma > 180)
            } finally {
                decoded.recycle()
            }
        }

        assertTrue(
            "1-channel DeviceGray PDF (${grayFile.length()} B) must be smaller than equivalent COLOR_JPEG PDF (${colorFile.length()} B)",
            grayFile.length() < colorFile.length(),
        )
    }

    @Test
    fun exportScannedPages_usesSetupMixedScratchMemoryAndCleansUpTempAndScratchFiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)
        val capturedSettings = mutableListOf<MemoryUsageSetting>()
        val previousHook = PdfBoxMemory.onCreateDocument
        PdfBoxMemory.onCreateDocument = { setting -> capturedSettings.add(setting) }

        try {
            val okDoc = store.exportScannedPages(
                source = object : ScannedPageSource {
                    override val pageCount: Int = 2

                    override fun renderPage(index: Int): ScannedPagePayload =
                        ScannedPagePayload(createBitmap(300, 400), ScannedPageEncoding.GRAYSCALE_JPEG, recycleAfterEmbed = true)
                },
                title = "SetupMixed Success.pdf",
                exportOptions = ScanExportOptions(),
            )?.document
            assertNotNull("Export should succeed", okDoc)
            assertEquals("Expected one mixed-memory PDDocument creation", 1, capturedSettings.size)
            val setting = capturedSettings.first()
            assertTrue("Main memory must be restricted", setting.isMainMemoryRestricted)
            assertTrue("Mixed mode must enable temp file spillover", setting.useTempFile())
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, setting.maxMainMemoryBytes)

            val docsDir = File(context.filesDir, "documents")
            val storeTempDir = File(context.cacheDir, "store_temp")
            val leftoverTempAfterSuccess = docsDir.listFiles { f -> f.name.startsWith(".tmp_scan_") }.orEmpty()
            val leftoverScratchAfterSuccess = storeTempDir.listFiles { f -> f.name.startsWith(".tmp_scan_scratch_") }.orEmpty()
            assertTrue("No .tmp_scan_ files should remain after success", leftoverTempAfterSuccess.isEmpty())
            assertTrue("No scratch dirs should remain after success", leftoverScratchAfterSuccess.isEmpty())

            val failedDoc = store.exportScannedPages(
                source = object : ScannedPageSource {
                    override val pageCount: Int = 2

                    override fun renderPage(index: Int): ScannedPagePayload {
                        if (index == 1) throw IllegalStateException("Simulated scratch cleanup failure")
                        return ScannedPagePayload(createBitmap(300, 400), ScannedPageEncoding.GRAYSCALE_JPEG, recycleAfterEmbed = true)
                    }
                },
                title = "SetupMixed Failure.pdf",
                exportOptions = ScanExportOptions(),
            )?.document
            assertNull("Failing export must return null", failedDoc)
            val leftoverTempAfterFailure = docsDir.listFiles { f -> f.name.startsWith(".tmp_scan_") }.orEmpty()
            val leftoverScratchAfterFailure = storeTempDir.listFiles { f -> f.name.startsWith(".tmp_scan_scratch_") }.orEmpty()
            assertTrue("No .tmp_scan_ files should remain after failure", leftoverTempAfterFailure.isEmpty())
            assertTrue("No scratch dirs should remain after failure", leftoverScratchAfterFailure.isEmpty())
        } finally {
            PdfBoxMemory.onCreateDocument = previousHook
        }
    }

    @Test
    fun exportScannedPages_allowsConcurrentListDocumentsWhileRenderPageIsBlocked() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)
        val enteredRender = CountDownLatch(1)
        val releaseRender = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        try {
            val exportFuture = executor.submit<com.mattar.app.model.PdfDocument?> {
                runBlocking {
                    store.exportScannedPages(
                        source = object : ScannedPageSource {
                            override val pageCount: Int = 1

                            override fun renderPage(index: Int): ScannedPagePayload {
                                enteredRender.countDown()
                                assertTrue("renderPage release latch timed out", releaseRender.await(10, TimeUnit.SECONDS))
                                val bmp = createBitmap(400, 300)
                                Canvas(bmp).drawColor(Color.WHITE)
                                return ScannedPagePayload(bmp, ScannedPageEncoding.GRAYSCALE_JPEG, recycleAfterEmbed = true)
                            }
                        },
                        title = "Concurrent Scan Export.pdf",
                        exportOptions = ScanExportOptions(),
                    )?.document
                }
            }

            assertTrue("Export thread did not enter renderPage in time", enteredRender.await(5, TimeUnit.SECONDS))

            val listFuture = executor.submit<List<com.mattar.app.model.PdfDocument>> {
                store.listDocuments()
            }
            val listedDuringExport = listFuture.get(2, TimeUnit.SECONDS)
            assertNotNull("listDocuments() must return while renderPage is blocked", listedDuringExport)

            releaseRender.countDown()
            val exported = exportFuture.get(15, TimeUnit.SECONDS)
            assertNotNull("Export should complete after releasing renderPage", exported)
            assertTrue(
                "Committed scanned document must appear in listDocuments()",
                store.listDocuments().any { it.id == exported!!.id },
            )
        } finally {
            releaseRender.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun exportScannedPages_respectsExportOptions_andWritesValidCcittDecodeParms() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)

        val letterDoc = store.exportScannedPages(
            source = object : ScannedPageSource {
                override val pageCount: Int = 1

                override fun renderPage(index: Int): ScannedPagePayload {
                    val bmp = createBitmap(120, 720)
                    val canvas = Canvas(bmp)
                    canvas.drawColor(Color.WHITE)
                    // The darker histogram bin is exactly the Otsu threshold.
                    val paint = Paint().apply { color = Color.rgb(80, 80, 80) }
                    canvas.drawRect(0f, 0f, 120f, 360f, paint)
                    return ScannedPagePayload(bmp, ScannedPageEncoding.MONOCHROME_CCITT, recycleAfterEmbed = true)
                }
            },
            title = "Letter CCITT Scan.pdf",
            exportOptions = ScanExportOptions(
                pageSize = ScanPdfPageSize.LETTER,
                quality = ScanPdfQuality.COMPACT,
                embedOcrText = false,
            ),
        )?.document
        assertNotNull("Letter CCITT export must succeed", letterDoc)

        PDDocument.load(File(letterDoc!!.filePath), MemoryUsageSetting.setupTempFileOnly()).use { pdDoc ->
            assertEquals(1, pdDoc.numberOfPages)
            val mediaBox = pdDoc.getPage(0).mediaBox
            assertEquals(PDRectangle.LETTER.width, mediaBox.width, 0.5f)
            assertEquals(PDRectangle.LETTER.height, mediaBox.height, 0.5f)

            val resources = pdDoc.getPage(0).resources
            val xObjectName = resources.xObjectNames.first()
            val imageXObj = resources.getXObject(xObjectName) as PDImageXObject
            assertEquals(COSName.CCITTFAX_DECODE, imageXObj.cosObject.getCOSName(COSName.FILTER))
            val decodeParms = imageXObj.cosObject.getCOSDictionary(COSName.DECODE_PARMS)
            assertNotNull("CCITT image must carry /DecodeParms", decodeParms)
            assertEquals(-1, decodeParms!!.getInt(COSName.K))
            val decoded = imageXObj.image
            try {
                assertEquals(0, Color.red(decoded.getPixel(60, 120)))
                assertEquals(255, Color.red(decoded.getPixel(60, 600)))
            } finally {
                decoded.recycle()
            }
        }

        val fitDoc = store.exportScannedPages(
            source = object : ScannedPageSource {
                override val pageCount: Int = 1

                override fun renderPage(index: Int): ScannedPagePayload {
                    val bmp = createBitmap(400, 200)
                    Canvas(bmp).drawColor(Color.LTGRAY)
                    return ScannedPagePayload(bmp, ScannedPageEncoding.COLOR_JPEG, recycleAfterEmbed = true)
                }
            },
            title = "Fit Landscape Scan.pdf",
            exportOptions = ScanExportOptions(
                pageSize = ScanPdfPageSize.FIT_SCAN,
                quality = ScanPdfQuality.HIGH,
                embedOcrText = false,
            ),
        )?.document
        assertNotNull("Fit-scan landscape export must succeed", fitDoc)

        PDDocument.load(File(fitDoc!!.filePath), MemoryUsageSetting.setupTempFileOnly()).use { pdDoc ->
            val mediaBox = pdDoc.getPage(0).mediaBox
            assertEquals(PDRectangle.A4.height, mediaBox.width, 0.5f)
            assertEquals(mediaBox.width / 2f, mediaBox.height, 0.5f)
        }
    }

    @Test
    fun searchableExportCountsOnlyPagesWithEmbeddedTextAndReportsImageOnlyFallback() = runBlocking {
        val store = DocumentStore(ApplicationProvider.getApplicationContext<Context>())
        val source = object : ScannedPageSource {
            override val pageCount = 3

            override fun renderPage(index: Int): ScannedPagePayload =
                ScannedPagePayload(createBitmap(120, 160), ScannedPageEncoding.COLOR_JPEG, recycleAfterEmbed = true)
        }
        val options = ScanExportOptions(embedOcrText = true)
        var call = 0
        val partial = requireNotNull(
            store.exportScannedPages(source, "Partial OCR", options) {
                ScanOcr {
                    val text = when (call++) {
                        0 -> "Receipt"
                        1 -> "文"
                        else -> ""
                    }
                    listOf(ScannedOcrLine(text, 10f, 10f, 110f, 25f))
                }
            },
        )
        assertEquals(2, partial.imageOnlyPages)
        PDDocument.load(File(partial.document.filePath)).use { pdf ->
            assertEquals(3, pdf.numberOfPages)
            val first = pdf.getPage(0).contents.readBytes().toString(Charsets.ISO_8859_1)
            assertTrue(first.contains("3 Tr"))
            val page0Text = com.tom_roush.pdfbox.text.PDFTextStripper().apply {
                startPage = 1
                endPage = 1
            }.getText(pdf)
            assertTrue("Expected embedded OCR text 'Receipt' on page 1, got: '$page0Text'", page0Text.contains("Receipt"))
            assertFalse(pdf.getPage(1).contents.readBytes().toString(Charsets.ISO_8859_1).contains("3 Tr"))
        }

        val fallback = requireNotNull(
            store.exportScannedPages(source, "No OCR", options) { ScanOcr { emptyList() } },
        )
        assertEquals(3, fallback.imageOnlyPages)
        assertEquals(3, fallback.document.pageCount)
    }

    @Test
    fun missingPageFailsExportInsteadOfSavingAnIncompleteScan() = runBlocking {
        val store = DocumentStore(ApplicationProvider.getApplicationContext<Context>())
        val source = object : ScannedPageSource {
            override val pageCount = 2

            override fun renderPage(index: Int): ScannedPagePayload? {
                if (index == 1) return null
                return ScannedPagePayload(createBitmap(120, 160), ScannedPageEncoding.COLOR_JPEG, recycleAfterEmbed = true)
            }
        }
        assertNull(store.exportScannedPages(source, "Incomplete scan", ScanExportOptions())?.document)
    }

    @Test
    fun exportScannedPages_emitsPerPageRenderOcrAndFinalizingProgress() = runBlocking {
        val store = DocumentStore(ApplicationProvider.getApplicationContext<Context>())

        fun makeSource() = object : ScannedPageSource {
            override val pageCount = 2

            override fun renderPage(index: Int): ScannedPagePayload =
                ScannedPagePayload(createBitmap(120, 160), ScannedPageEncoding.COLOR_JPEG, recycleAfterEmbed = true)
        }

        val ocrEvents = mutableListOf<ScanExportProgress>()
        val ocrResult = store.exportScannedPages(
            source = makeSource(),
            title = "OCR Progress Scan",
            exportOptions = ScanExportOptions(embedOcrText = true),
            onProgress = { ocrEvents.add(it) },
            ocrFactory = { ScanOcr { listOf(ScannedOcrLine("Hello", 10f, 10f, 80f, 24f)) } },
        )
        assertNotNull(ocrResult)
        assertEquals(
            listOf(
                ScanExportProgress(completedPages = 0, totalPages = 2, currentPage = 1, stage = ScanExportStage.RENDERING),
                ScanExportProgress(completedPages = 0, totalPages = 2, currentPage = 1, stage = ScanExportStage.OCR),
                ScanExportProgress(completedPages = 1, totalPages = 2, currentPage = 2, stage = ScanExportStage.RENDERING),
                ScanExportProgress(completedPages = 1, totalPages = 2, currentPage = 2, stage = ScanExportStage.OCR),
                ScanExportProgress(completedPages = 2, totalPages = 2, currentPage = 2, stage = ScanExportStage.FINALIZING),
            ),
            ocrEvents,
        )

        val imageOnlyEvents = mutableListOf<ScanExportProgress>()
        val imageOnlyResult = store.exportScannedPages(
            source = makeSource(),
            title = "Image Only Progress Scan",
            exportOptions = ScanExportOptions(embedOcrText = false),
            onProgress = { imageOnlyEvents.add(it) },
        )
        assertNotNull(imageOnlyResult)
        assertEquals(
            listOf(
                ScanExportProgress(completedPages = 0, totalPages = 2, currentPage = 1, stage = ScanExportStage.RENDERING),
                ScanExportProgress(completedPages = 1, totalPages = 2, currentPage = 2, stage = ScanExportStage.RENDERING),
                ScanExportProgress(completedPages = 2, totalPages = 2, currentPage = 2, stage = ScanExportStage.FINALIZING),
            ),
            imageOnlyEvents,
        )
    }

    @Test
    fun scanPdfQualityPresetsDefineOrderedDecodeAndOutputLongEdgeBounds() {
        assertEquals(1800, ScanPdfQuality.COMPACT.decodeMaxLongEdge)
        assertEquals(1600, ScanPdfQuality.COMPACT.outputMaxLongEdge)
        assertEquals(2400, ScanPdfQuality.STANDARD.decodeMaxLongEdge)
        assertEquals(2000, ScanPdfQuality.STANDARD.outputMaxLongEdge)
        assertEquals(2800, ScanPdfQuality.HIGH.decodeMaxLongEdge)
        assertEquals(2400, ScanPdfQuality.HIGH.outputMaxLongEdge)
        assertTrue(ScanPdfQuality.COMPACT.outputMaxLongEdge < ScanPdfQuality.STANDARD.outputMaxLongEdge)
        assertTrue(ScanPdfQuality.STANDARD.outputMaxLongEdge < ScanPdfQuality.HIGH.outputMaxLongEdge)
    }

    @Test
    fun exportScannedPages_cooperativeCancellationAbortsBetweenPagesAndCleansUpTempFiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)
        val renderedPages = mutableListOf<Int>()
        var sourceClosed = false
        var shouldCancel = false

        val source = object : ScannedPageSource {
            override val pageCount: Int = 5

            override fun renderPage(index: Int): ScannedPagePayload {
                renderedPages.add(index)
                if (index == 0) {
                    shouldCancel = true
                }
                return ScannedPagePayload(
                    bitmap = createBitmap(160, 220),
                    encoding = ScannedPageEncoding.MONOCHROME_CCITT,
                    recycleAfterEmbed = true,
                )
            }

            override fun close() {
                sourceClosed = true
            }
        }

        val initialCount = store.listDocuments().size
        var threwCancellation = false
        try {
            store.exportScannedPages(
                source = source,
                title = "Cancelled Multi Page Scan.pdf",
                exportOptions = ScanExportOptions(),
                checkCancelled = {
                    if (shouldCancel) throw kotlinx.coroutines.CancellationException("User cancelled")
                },
            )
        } catch (_: kotlinx.coroutines.CancellationException) {
            threwCancellation = true
        }

        assertTrue("Cancellation must propagate CancellationException", threwCancellation)
        assertEquals("Export must stop before rendering page 2", listOf(0), renderedPages)
        assertTrue("ScannedPageSource lease must be closed on cancellation", sourceClosed)
        assertEquals("No broken document should be added to DocumentStore", initialCount, store.listDocuments().size)

        val docsDir = File(context.filesDir, "documents")
        val tmpScanFiles = docsDir.listFiles { _, name -> name.startsWith(".tmp_scan_") }.orEmpty()
        assertTrue("All .tmp_scan_* files must be cleaned up on cancellation", tmpScanFiles.isEmpty())
        val tmpScratchDirs = context.cacheDir.listFiles { _, name -> name.startsWith(".tmp_scan_scratch_") }.orEmpty()
        assertTrue("All .tmp_scan_scratch_* dirs must be cleaned up on cancellation", tmpScratchDirs.isEmpty())
    }

    @Test
    fun exportScannedPages_boundedPipelineWithOcrPreservesOrderCapsLiveBitmapsAndPreservesCachedBitmaps() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)
        val cachedBitmaps = mutableListOf<Bitmap>()
        val ownedBitmaps = mutableListOf<Bitmap>()
        val peakLiveOwned = java.util.concurrent.atomic.AtomicInteger(0)
        val ocrOrder = mutableListOf<String>()

        val source = object : ScannedPageSource {
            override val pageCount: Int = 6

            override fun renderPage(index: Int): ScannedPagePayload {
                val bmp = createBitmap(160, 220)
                val canvas = Canvas(bmp)
                canvas.drawColor(Color.rgb(240 - index * 10, 240, 240))
                val isCached = index % 2 == 0
                if (isCached) {
                    synchronized(cachedBitmaps) { cachedBitmaps.add(bmp) }
                } else {
                    synchronized(ownedBitmaps) {
                        ownedBitmaps.add(bmp)
                        val live = ownedBitmaps.count { !it.isRecycled }
                        peakLiveOwned.updateAndGet { prev -> maxOf(prev, live) }
                    }
                }
                return ScannedPagePayload(
                    bitmap = bmp,
                    encoding = if (index % 3 == 0) ScannedPageEncoding.MONOCHROME_CCITT else ScannedPageEncoding.COLOR_JPEG,
                    recycleAfterEmbed = !isCached,
                )
            }
        }

        try {
            val result = store.exportScannedPages(
                source = source,
                title = "Bounded Pipeline OCR.pdf",
                exportOptions = ScanExportOptions(embedOcrText = true, quality = ScanPdfQuality.COMPACT),
                ocrFactory = {
                    var pageSeq = 0
                    ScanOcr { bmp ->
                        assertFalse("OCR bitmap must not be recycled before recognize()", bmp.isRecycled)
                        val label = "Page-${++pageSeq}"
                        ocrOrder.add(label)
                        listOf(ScannedOcrLine(label, 10f, 10f, 80f, 24f))
                    }
                },
            )
            assertNotNull("Expected bounded pipeline OCR export to succeed", result)
            assertEquals(6, result!!.document.pageCount)
            assertEquals(0, result.imageOnlyPages)
            assertEquals(listOf("Page-1", "Page-2", "Page-3", "Page-4", "Page-5", "Page-6"), ocrOrder)
            assertTrue(
                "Peak live owned bitmaps must be bounded to <= 2, observed ${peakLiveOwned.get()}",
                peakLiveOwned.get() <= 2,
            )
            assertTrue("All owned bitmaps must be recycled after export", ownedBitmaps.all { it.isRecycled })
            assertTrue("Cached bitmaps (recycleAfterEmbed=false) must never be recycled", cachedBitmaps.none { it.isRecycled })
        } finally {
            cachedBitmaps.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    @Test
    fun exportScannedPages_cancellationMidOcrRecyclesBufferedOwnedBitmapsCleanly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DocumentStore(context)
        val ownedBitmaps = mutableListOf<Bitmap>()
        val sourceClosed = java.util.concurrent.atomic.AtomicBoolean(false)
        val cancelFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val page1Buffered = java.util.concurrent.CountDownLatch(1)

        val source = object : ScannedPageSource {
            override val pageCount: Int = 5

            override fun renderPage(index: Int): ScannedPagePayload {
                val bmp = createBitmap(160, 220)
                synchronized(ownedBitmaps) { ownedBitmaps.add(bmp) }
                if (index == 1) {
                    page1Buffered.countDown()
                }
                return ScannedPagePayload(
                    bitmap = bmp,
                    encoding = ScannedPageEncoding.COLOR_JPEG,
                    recycleAfterEmbed = true,
                )
            }

            override fun close() {
                sourceClosed.set(true)
            }
        }

        var threwCancellation = false
        try {
            store.exportScannedPages(
                source = source,
                title = "Cancelled Mid OCR.pdf",
                exportOptions = ScanExportOptions(embedOcrText = true),
                checkCancelled = {
                    if (cancelFlag.get()) throw kotlinx.coroutines.CancellationException("Cancelled mid-OCR")
                },
                ocrFactory = {
                    ScanOcr {
                        // Wait until producer buffers page 1 before cancelling consumer on page 0.
                        page1Buffered.await(2, java.util.concurrent.TimeUnit.SECONDS)
                        cancelFlag.set(true)
                        listOf(ScannedOcrLine("Page 1", 10f, 10f, 60f, 22f))
                    }
                },
            )
        } catch (_: kotlinx.coroutines.CancellationException) {
            threwCancellation = true
        }

        assertTrue("CancellationException must propagate", threwCancellation)
        assertTrue("source.close() must run on cancellation", sourceClosed.get())
        assertTrue(
            "All yielded and buffered owned bitmaps must be recycled on cancellation",
            ownedBitmaps.all { it.isRecycled },
        )
    }
}
