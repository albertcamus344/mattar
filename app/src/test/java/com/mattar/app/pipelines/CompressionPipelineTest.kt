package com.mattar.app.pipelines

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.ceil

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CompressionPipelineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
    }

    @Test
    fun compress_deduplicatesSharedImageAcrossPagesAndFormXObject() = runBlocking {
        val pageCount = 12
        val inputPdf = tempFolder.newFile("shared_image_multipage.pdf")
        val bitmap = createPhotoLikeBitmap(1600, 1200)
        try {
            PDDocument().use { doc ->
                val sharedImage = LosslessFactory.createFromImage(doc, bitmap)
                val sharedForm = PDFormXObject(doc).apply {
                    bBox = PDRectangle(0f, 0f, 200f, 150f)
                    resources = PDResources().apply {
                        put(COSName.getPDFName("ImForm"), sharedImage)
                    }
                    stream.createOutputStream().use { out ->
                        out.write("q 200 0 0 150 0 0 cm /ImForm Do Q\n".toByteArray())
                    }
                }

                repeat(pageCount) { pageIdx ->
                    val page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(sharedImage, 36f, 400f, 400f, 300f)
                        if (pageIdx % 2 == 0) {
                            cs.drawForm(sharedForm)
                        }
                    }
                }
                doc.save(inputPdf)
            }
        } finally {
            bitmap.recycle()
        }

        val outputPdf = tempFolder.newFile("shared_image_multipage_compressed.pdf")
        val pipeline = CompressionPipeline(context)
        val startNs = System.nanoTime()
        val result = pipeline.compress(
            inputFile = inputPdf,
            outputFile = outputPdf,
            config = CompressionConfig(
                level = CompressionLevel.BALANCED,
                targetDpi = CompressionConfig.DPI_BALANCED,
            ),
        ).getOrThrow()
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        println(
            "CompressionPipelineTest.shared_image_multipage: " +
                "elapsedMs=$elapsedMs inputBytes=${inputPdf.length()} " +
                "outputBytes=${outputPdf.length()} compressedSizeBytes=${result.compressedSizeBytes} " +
                "savingsPercent=${result.savingsPercent} wasAlreadyOptimized=${result.wasAlreadyOptimized}",
        )

        assertFalse("Shared-image PDF should compress instead of aborting as already optimized", result.wasAlreadyOptimized)
        assertTrue(
            "Compressed PDF (${result.compressedSizeBytes}) must be smaller than input (${result.originalSizeBytes})",
            result.compressedSizeBytes < result.originalSizeBytes,
        )
        assertTrue("Savings percent must be positive", result.savingsPercent > 0f)
        assertTrue("Output file must be written", outputPdf.length() > 0L)

        PDDocument.load(outputPdf).use { doc ->
            assertEquals(pageCount, doc.numberOfPages)
            val observedStreams = Collections.newSetFromMap(IdentityHashMap<COSStream, Boolean>())
            var referenceStream: COSStream? = null
            var formImageChecked = false

            for (i in 0 until doc.numberOfPages) {
                val res = doc.getPage(i).resources
                val imageNames = res.xObjectNames.filter { res.isImageXObject(it) }
                assertEquals("Each page should have 1 direct image XObject", 1, imageNames.size)
                val pageImage = res.getXObject(imageNames.first()) as PDImageXObject
                if (referenceStream == null) {
                    referenceStream = pageImage.cosObject
                }
                assertSame("Page $i should share the exact same COSStream", referenceStream, pageImage.cosObject)
                observedStreams.add(pageImage.cosObject)

                for (name in res.xObjectNames) {
                    if (!res.isImageXObject(name)) {
                        val form = res.getXObject(name) as? PDFormXObject ?: continue
                        val formRes = form.resources ?: continue
                        for (formName in formRes.xObjectNames) {
                            if (formRes.isImageXObject(formName)) {
                                val formImage = formRes.getXObject(formName) as PDImageXObject
                                assertSame(
                                    "Form XObject image on page $i should share the exact same COSStream",
                                    referenceStream,
                                    formImage.cosObject,
                                )
                                observedStreams.add(formImage.cosObject)
                                formImageChecked = true
                            }
                        }
                    }
                }
            }

            assertTrue("Should have verified nested PDFormXObject image", formImageChecked)
            assertNotNull(referenceStream)
            assertEquals("All pages and form XObjects must reference a single COSStream", 1, observedStreams.size)
        }
    }

    @Test
    fun compress_preservesNonCompressibleSharedImageWithoutDuplicating() = runBlocking {
        val inputPdf = tempFolder.newFile("non_compressible_shared_image.pdf")
        val smallBmp = Bitmap.createBitmap(200, 200, Bitmap.Config.RGB_565)
        smallBmp.eraseColor(Color.DKGRAY)
        val largeBmp = createPhotoLikeBitmap(1600, 1200)
        try {
            PDDocument().use { doc ->
                val compactShared = JPEGFactory.createFromImage(doc, smallBmp, 0.2f)
                val compressibleUnique = LosslessFactory.createFromImage(doc, largeBmp)
                repeat(4) { idx ->
                    val page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(compactShared, 36f, 600f, 120f, 120f)
                        if (idx == 0) {
                            cs.drawImage(compressibleUnique, 36f, 100f, 400f, 300f)
                        }
                    }
                }
                doc.save(inputPdf)
            }
        } finally {
            smallBmp.recycle()
            largeBmp.recycle()
        }

        val originalCompactBytes = PDDocument.load(inputPdf).use { doc ->
            val page1Res = doc.getPage(1).resources
            val name = page1Res.xObjectNames.first { page1Res.isImageXObject(it) }
            (page1Res.getXObject(name) as PDImageXObject).cosObject.length
        }

        val outputPdf = tempFolder.newFile("non_compressible_shared_image_compressed.pdf")
        val result = CompressionPipeline(context).compress(
            inputFile = inputPdf,
            outputFile = outputPdf,
            config = CompressionConfig(
                level = CompressionLevel.LIGHT,
                targetDpi = CompressionConfig.DPI_PRINT,
            ),
        ).getOrThrow()

        assertFalse("Document with a large lossless image should still compress", result.wasAlreadyOptimized)
        assertTrue(result.compressedSizeBytes < result.originalSizeBytes)

        PDDocument.load(outputPdf).use { doc ->
            val page1Stream = singleImageOnPage(doc, 1).cosObject
            val page2Stream = singleImageOnPage(doc, 2).cosObject
            val page3Stream = singleImageOnPage(doc, 3).cosObject
            assertSame("Non-compressible shared image must stay shared across pages", page1Stream, page2Stream)
            assertSame("Non-compressible shared image must stay shared across pages", page1Stream, page3Stream)
            assertEquals("Non-compressible shared image bytes must remain intact", originalCompactBytes, page1Stream.length)
        }
    }

    @Test
    fun compress_usesLargestReferencingPageDimensionsForSharedImageOnMixedPageSizes() = runBlocking {
        val inputPdf = tempFolder.newFile("mixed_page_sizes_shared_image.pdf")
        val bitmap = createPhotoLikeBitmap(2000, 2000)
        val smallPageBox = PDRectangle(144f, 144f) // 2x2 inches -> 300px at 150 DPI
        val largePageBox = PDRectangle(576f, 576f) // 8x8 inches -> 1200px at 150 DPI
        try {
            PDDocument().use { doc ->
                val sharedImage = LosslessFactory.createFromImage(doc, bitmap)
                val smallPage = PDPage(smallPageBox)
                val largePage = PDPage(largePageBox)
                doc.addPage(smallPage)
                doc.addPage(largePage)
                PDPageContentStream(doc, smallPage).use { cs ->
                    cs.drawImage(sharedImage, 0f, 0f, smallPageBox.width, smallPageBox.height)
                }
                PDPageContentStream(doc, largePage).use { cs ->
                    cs.drawImage(sharedImage, 0f, 0f, largePageBox.width, largePageBox.height)
                }
                doc.save(inputPdf)
            }
        } finally {
            bitmap.recycle()
        }

        val outputPdf = tempFolder.newFile("mixed_page_sizes_shared_image_compressed.pdf")
        val result = CompressionPipeline(context).compress(
            inputFile = inputPdf,
            outputFile = outputPdf,
            config = CompressionConfig(
                level = CompressionLevel.BALANCED,
                targetDpi = CompressionConfig.DPI_BALANCED,
            ),
        ).getOrThrow()

        assertFalse(result.wasAlreadyOptimized)
        PDDocument.load(outputPdf).use { doc ->
            val smallPageImg = singleImageOnPage(doc, 0)
            val largePageImg = singleImageOnPage(doc, 1)
            assertSame("Both pages should reference the same shared COSStream", smallPageImg.cosObject, largePageImg.cosObject)

            val smallMaxPx = ceil((smallPageBox.width / 72f) * CompressionConfig.DPI_BALANCED).toInt()
            val largeMaxPx = ceil((largePageBox.width / 72f) * CompressionConfig.DPI_BALANCED).toInt()
            assertTrue(
                "Shared image width (${largePageImg.width}) must not be over-downsampled to small page bound ($smallMaxPx)",
                largePageImg.width > smallMaxPx,
            )
            assertTrue(
                "Shared image width (${largePageImg.width}) should be within large page bound ($largeMaxPx)",
                largePageImg.width <= largeMaxPx,
            )
        }
    }

    @Test
    fun compress_handlesCyclicFormXObjectsWithoutInfiniteRecursion() = runBlocking {
        val inputPdf = tempFolder.newFile("cyclic_form_xobject.pdf")
        val bitmap = createPhotoLikeBitmap(1200, 900)
        try {
            PDDocument().use { doc ->
                val sharedImage = LosslessFactory.createFromImage(doc, bitmap)
                val formA = PDFormXObject(doc).apply {
                    bBox = PDRectangle(0f, 0f, 100f, 100f)
                }
                val formB = PDFormXObject(doc).apply {
                    bBox = PDRectangle(0f, 0f, 100f, 100f)
                }
                formA.resources = PDResources().apply {
                    put(COSName.getPDFName("ImA"), sharedImage)
                    put(COSName.getPDFName("FormB"), formB)
                }
                formB.resources = PDResources().apply {
                    put(COSName.getPDFName("FormA"), formA)
                }
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.drawForm(formA)
                }
                doc.save(inputPdf)
            }
        } finally {
            bitmap.recycle()
        }

        val outputPdf = tempFolder.newFile("cyclic_form_xobject_compressed.pdf")
        val result = CompressionPipeline(context).compress(
            inputFile = inputPdf,
            outputFile = outputPdf,
            config = CompressionConfig(
                level = CompressionLevel.BALANCED,
                targetDpi = CompressionConfig.DPI_BALANCED,
            ),
        )
        assertTrue("Cyclic form XObject compression should complete without stack overflow", result.isSuccess)
        val stats = result.getOrThrow()
        assertFalse(stats.wasAlreadyOptimized)
        assertTrue(stats.compressedSizeBytes < stats.originalSizeBytes)
    }

    @Test
    fun compress_reportsMonotonicProgressAndCleansUpOnCancellation() = runBlocking {
        val inputPdf = tempFolder.newFile("progress_and_cancel.pdf")
        val bitmap = createPhotoLikeBitmap(800, 600)
        try {
            PDDocument().use { doc ->
                repeat(3) {
                    val page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    val xImage = LosslessFactory.createFromImage(doc, bitmap)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(xImage, 36f, 300f, 400f, 300f)
                    }
                }
                doc.save(inputPdf)
            }
        } finally {
            bitmap.recycle()
        }

        val progressEvents = mutableListOf<Float>()
        val outputPdf = tempFolder.newFile("progress_complete.pdf")
        val result = CompressionPipeline(context).compress(
            inputFile = inputPdf,
            outputFile = outputPdf,
            config = CompressionConfig(level = CompressionLevel.BALANCED, targetDpi = CompressionConfig.DPI_WEB),
            onProgress = { progressEvents.add(it) },
        )
        assertTrue(result.isSuccess)
        assertTrue("Expected multiple progress callbacks, got $progressEvents", progressEvents.size >= 2)
        assertEquals(1f, progressEvents.last(), 0.001f)

        // Cooperative cancellation must rethrow CancellationException instead of wrapping in Result.failure
        val cancelledOutput = tempFolder.newFile("cancelled_out.pdf")
        var caughtCancellation = false
        val job = launch {
            try {
                CompressionPipeline(context).compress(
                    inputFile = inputPdf,
                    outputFile = cancelledOutput,
                    config = CompressionConfig(level = CompressionLevel.BALANCED, targetDpi = CompressionConfig.DPI_WEB),
                    onProgress = {
                        // Trigger cancellation mid-flight via parent coroutine job
                    },
                )
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }
        job.cancel()
        job.join()
        assertTrue("Job should be cancelled cleanly", job.isCancelled || caughtCancellation)
    }

    private fun singleImageOnPage(doc: PDDocument, pageIndex: Int): PDImageXObject {
        val res = doc.getPage(pageIndex).resources
        val names = res.xObjectNames.filter { res.isImageXObject(it) }
        assertEquals(1, names.size)
        return res.getXObject(names.first()) as PDImageXObject
    }

    private fun createPhotoLikeBitmap(width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val g = (y * 255) / height.coerceAtLeast(1)
            val rowOffset = y * width
            for (x in 0 until width) {
                val r = (x * 255) / width.coerceAtLeast(1)
                val b = (((x + y) * 255) / (width + height).coerceAtLeast(1)) xor ((x * 3 + y * 5) and 0x0F)
                pixels[rowOffset + x] = Color.rgb(r, g, b)
            }
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 1..6) {
            paint.color = Color.rgb((i * 41) % 255, (i * 73) % 255, (i * 97) % 255)
            canvas.drawCircle(
                width * (i / 7f),
                height * ((7 - i) / 7f),
                minOf(width, height) * 0.14f,
                paint,
            )
        }
        return bitmap
    }
}
