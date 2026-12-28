package com.mattar.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextLine
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * PDFBox non-text content utility tests (image direct manipulation) and
 * [PdfTextBlock.caretGeometryAt] / hit-testing checks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PdfBoxContentEngineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var engine: PdfBoxContentEngine
    private lateinit var testPdf: File

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        engine = PdfBoxContentEngine(context)
        testPdf = tempFolder.newFile("test_content.pdf")
    }

    @Test
    fun testCaretHitTesting() {
        val line = PdfTextLine(
            lineIndex = 0,
            text = "Hello",
            bounds = RectF(50f, 100f, 100f, 114f),
            baselinePt = 112f,
            fontSizePt = 14f,
        )

        val block = PdfTextBlock(
            id = "t0_0",
            pageIndex = 0,
            text = "Hello",
            x = 50f,
            y = 100f,
            width = 50f,
            height = 14f,
            fontSize = 14f,
            fontName = "Helvetica",
            lineCount = 1,
            baseline = 112f,
            lines = listOf(line),
        )

        // Hit before first character -> caret index 0
        val idxStart = block.hitTestCharacterIndex(45f, 105f)
        val caretStart = block.caretGeometryAt(idxStart)
        assertEquals(0, caretStart.charIndex)
        assertEquals(50f, caretStart.xPt, 0.1f)

        // Hit inside first character 'H' (left half: x=53) -> index 0
        val idxHLeft = block.hitTestCharacterIndex(53f, 105f)
        assertEquals(0, block.caretGeometryAt(idxHLeft).charIndex)

        // Hit near boundary between 'H' and 'e' (x=60) -> index 1
        val idxHRight = block.hitTestCharacterIndex(60f, 105f)
        val caretHRight = block.caretGeometryAt(idxHRight)
        assertEquals(1, caretHRight.charIndex)
        assertEquals(60f, caretHRight.xPt, 0.1f)

        // Hit past end of line -> caret index 5 (after 'o')
        val idxEnd = block.hitTestCharacterIndex(105f, 105f)
        val caretEnd = block.caretGeometryAt(idxEnd)
        assertEquals(5, caretEnd.charIndex)
        assertEquals(100f, caretEnd.xPt, 0.1f)
    }

    @Test
    fun testImageDirectManipulation() {
        // Create PDF with an embedded image
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)

            val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
            val image = LosslessFactory.createFromImage(doc, bitmap)

            PDPageContentStream(doc, page).use { cs ->
                // Draw at x=100, y=500, w=80, h=80
                cs.drawImage(image, 100f, 500f, 80f, 80f)
            }
            doc.save(testPdf)
        }

        // 1. Extract image block
        val images = engine.extractImageBlocks(testPdf)
        assertEquals(1, images.size)
        val imgBlock = images.first()
        assertEquals(100f, imgBlock.x, 1f)
        assertEquals(80f, imgBlock.width, 1f)
        assertEquals(80f, imgBlock.height, 1f)

        // 2. Move image (+30 pt X, +20 pt Y)
        val moved = engine.moveImage(testPdf, imgBlock, 30f, 20f)
        assertTrue("moveImage must succeed", moved)

        val imagesMoved = engine.extractImageBlocks(testPdf)
        assertEquals(1, imagesMoved.size)
        assertEquals(130f, imagesMoved.first().x, 1f)

        // 3. Resize image to 120 x 120
        val resized = engine.resizeImage(testPdf, imagesMoved.first(), imagesMoved.first().x, imagesMoved.first().y, 120f, 120f)
        assertTrue("resizeImage must succeed", resized)

        val imagesResized = engine.extractImageBlocks(testPdf)
        assertEquals(1, imagesResized.size)
        assertEquals(120f, imagesResized.first().width, 1f)
        assertEquals(120f, imagesResized.first().height, 1f)

        // 4. Flip image horizontally
        val flipped = engine.flipImage(testPdf, imagesResized.first(), horizontal = true, vertical = false)
        assertTrue("flipImage must succeed", flipped)

        // 5. Delete image
        val deleted = engine.deleteImage(testPdf, imagesResized.first())
        assertTrue("deleteImage must succeed", deleted)

        val imagesFinal = engine.extractImageBlocks(testPdf)
        assertTrue("Images must be empty after deletion", imagesFinal.isEmpty())
    }

    @Test
    fun testPageOperationsValidationAndNegativeRotation() {
        val contentPdf = tempFolder.newFile("content_page_ops.pdf")
        val advancedPdf = tempFolder.newFile("advanced_page_ops.pdf")

        fun writeThreePagePdf(dest: File) {
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle(200f, 300f)))
                doc.addPage(PDPage(PDRectangle(300f, 400f)))
                doc.addPage(PDPage(PDRectangle(400f, 500f)))
                doc.save(dest)
            }
        }
        writeThreePagePdf(contentPdf)
        writeThreePagePdf(advancedPdf)
        val advancedEngine = PdfDocumentOperations(RuntimeEnvironment.getApplication())

        // Valid rotations including negative angles below -360 produce identical results
        assertEquals(
            advancedEngine.rotatePage(advancedPdf, pageIndex = 0, degrees = -450),
            engine.rotatePage(contentPdf, pageIndex = 0, deltaDegrees = -450),
        )
        assertEquals(
            advancedEngine.rotatePage(advancedPdf, pageIndex = 1, degrees = -720),
            engine.rotatePage(contentPdf, pageIndex = 1, deltaDegrees = -720),
        )
        assertEquals(
            advancedEngine.rotatePage(advancedPdf, pageIndex = 2, degrees = 90),
            engine.rotatePage(contentPdf, pageIndex = 2, deltaDegrees = 90),
        )
        PDDocument.load(contentPdf).use { cDoc ->
            PDDocument.load(advancedPdf).use { aDoc ->
                assertEquals(270, cDoc.getPage(0).rotation)
                assertEquals(0, cDoc.getPage(1).rotation)
                assertEquals(90, cDoc.getPage(2).rotation)
                for (i in 0 until 3) {
                    assertEquals(aDoc.getPage(i).rotation, cDoc.getPage(i).rotation)
                }
            }
        }

        // Out-of-bounds rotatePage returns false on both engines
        assertFalse(engine.rotatePage(contentPdf, pageIndex = -1, deltaDegrees = 90))
        assertFalse(engine.rotatePage(contentPdf, pageIndex = 3, deltaDegrees = 90))
        assertFalse(advancedEngine.rotatePage(advancedPdf, pageIndex = -1, degrees = 90))
        assertFalse(advancedEngine.rotatePage(advancedPdf, pageIndex = 3, degrees = 90))

        // Invalid permutations return false on both engines and preserve order
        val invalidOrders = listOf(
            listOf(0, 1),
            listOf(0, 0, 1),
            listOf(0, 1, 3),
            listOf(-1, 0, 1),
        )
        invalidOrders.forEach { order ->
            assertFalse("Content engine must reject $order", engine.reorderPages(contentPdf, order))
            assertFalse("Advanced engine must reject $order", advancedEngine.reorderPages(advancedPdf, order))
        }

        // Valid reorder produces identical page order
        assertTrue(engine.reorderPages(contentPdf, listOf(2, 0, 1)))
        assertTrue(advancedEngine.reorderPages(advancedPdf, listOf(2, 0, 1)))
        PDDocument.load(contentPdf).use { cDoc ->
            PDDocument.load(advancedPdf).use { aDoc ->
                val expectedWidths = listOf(400f, 200f, 300f)
                assertEquals(expectedWidths, (0 until cDoc.numberOfPages).map { cDoc.getPage(it).mediaBox.width })
                assertEquals(expectedWidths, (0 until aDoc.numberOfPages).map { aDoc.getPage(it).mediaBox.width })
            }
        }

        // Out-of-bounds deletePage and last-page protection match across both engines
        assertFalse(engine.deletePage(contentPdf, pageIndex = -1))
        assertFalse(engine.deletePage(contentPdf, pageIndex = 3))
        assertFalse(advancedEngine.deletePage(advancedPdf, pageIndex = -1))
        assertFalse(advancedEngine.deletePage(advancedPdf, pageIndex = 3))

        assertTrue(engine.deletePage(contentPdf, pageIndex = 2))
        assertTrue(engine.deletePage(contentPdf, pageIndex = 1))
        assertFalse(engine.deletePage(contentPdf, pageIndex = 0))

        assertTrue(advancedEngine.deletePage(advancedPdf, pageIndex = 2))
        assertTrue(advancedEngine.deletePage(advancedPdf, pageIndex = 1))
        assertFalse(advancedEngine.deletePage(advancedPdf, pageIndex = 0))

        PDDocument.load(contentPdf).use { cDoc ->
            PDDocument.load(advancedPdf).use { aDoc ->
                assertEquals(1, cDoc.numberOfPages)
                assertEquals(aDoc.numberOfPages, cDoc.numberOfPages)
                assertEquals(aDoc.getPage(0).mediaBox.width, cDoc.getPage(0).mediaBox.width, 0.01f)
            }
        }
    }

    @Test
    fun testFailedSaveCleansUpTempFiles() {
        val dir = tempFolder.newFolder("failed_save_content")
        val targetDir = File(dir, "unreplaceable_target.pdf").apply {
            mkdirs()
            File(this, "blocker.txt").writeText("prevent directory replacement")
        }

        val moveFailed = runCatching {
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                PdfBoxMemory.saveInPlace(doc, targetDir)
            }
        }
        assertTrue("saveInPlace should fail when target is a non-empty directory", moveFailed.isFailure)
        val leftoverAfterMove = dir.listFiles()?.filter { it.name.endsWith(".editing") }.orEmpty()
        assertTrue("No .editing temp files should remain after move failure", leftoverAfterMove.isEmpty())

        assertFalse(engine.rotatePage(targetDir, pageIndex = 0, deltaDegrees = 90))
        val leftoverAfterEngine = dir.listFiles()?.filter { it.name.endsWith(".editing") }.orEmpty()
        assertTrue("No .editing temp files should remain after engine failure", leftoverAfterEngine.isEmpty())
    }
}
