package com.mattar.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.mattar.app.features.tools.BoundedPageThumbnailCache
import com.mattar.app.features.tools.CropRectState
import com.mattar.app.features.tools.applyCropToAllPages
import com.mattar.app.features.tools.applyCropToParityPages
import com.mattar.app.features.tools.parsePageRangesValidated
import com.mattar.app.features.viewer.InkHandle
import com.mattar.app.features.viewer.computeContextualInsertIndex
import com.mattar.app.features.viewer.hitTestRectBoxHandle
import com.mattar.app.features.viewer.normalizeFreeRotationDegrees
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.ShapeType
import com.mattar.app.model.StampType
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.mattar.app.pipelines.ExportImageFormat
import com.mattar.app.pipelines.FormatConverter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrganizerCropRotationAndDocxTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var engine: PdfDocumentOperations

    @Before
    fun setUp() {
        val ctx = RuntimeEnvironment.getApplication()
        PdfBoxRuntime.ensureInitialized(ctx)
        engine = PdfDocumentOperations(ctx)
    }

    private fun createSimplePdf(name: String, pageCount: Int, textPrefix: String = "Page"): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            for (i in 0 until pageCount) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 750f)
                    cs.showText("$textPrefix ${i + 1}")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun fakeBackendFor(pageCount: Int): PdfNativeBackend = object : PdfNativeBackend {
        private val doc = object : PdfNativeDocument {
            override fun getPageCount(): Int = pageCount

            override fun readPageInfo(index: Int): PdfPageInfo = PdfPageInfo(index, 595f, 842f)

            override fun renderPageBitmap(
                index: Int,
                bitmap: Bitmap,
                renderWidth: Int,
                renderHeight: Int,
                renderAnnot: Boolean,
                backgroundColor: Int,
            ) {
                Canvas(bitmap).drawColor(Color.WHITE)
            }

            override fun close() = Unit
        }

        override fun openDocument(file: File): PdfNativeDocument = doc

        override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument = doc
    }

    // -------------------------------------------------------------------------
    // Bounded Thumbnail Grid Cache on Large Multi-Page PDFs
    // -------------------------------------------------------------------------

    @Test
    fun boundedPageThumbnailCache_enforcesEntryAndByteBoundsOnLargePdf() {
        val maxEntries = 32
        val maxBytes = 8 * 1024 * 1024L
        val cache = BoundedPageThumbnailCache(maxEntries = maxEntries, maxBytes = maxBytes)

        for (page in 0 until 250) {
            val bmp = Bitmap.createBitmap(180, 240, Bitmap.Config.ARGB_8888)
            cache.put(page, bmp)
            assertTrue("Entries exceeded cap at page $page", cache.size() <= maxEntries)
            assertTrue("Bytes exceeded cap at page $page", cache.totalBytes() <= maxBytes)
        }
        assertEquals(maxEntries, cache.size())
        assertNull("Oldest page 0 should have been evicted", cache.get(0))
        assertNotNull("Most recent page 249 should remain cached", cache.get(249))

        cache.clear()
        assertEquals(0, cache.size())
        assertEquals(0L, cache.totalBytes())
    }

    // -------------------------------------------------------------------------
    // Page Range Parsing & Selective PDF-to-PNG/JPG Export
    // -------------------------------------------------------------------------

    @Test
    fun parsePageRangesValidated_parsesValidAndRejectsInvalidInputs() {
        val valid = parsePageRangesValidated("1-3, 5", maxPages = 6)
        assertNull(valid.errorMessage)
        assertEquals(listOf(0..2, 4..4), valid.ranges)

        val outOfBounds = parsePageRangesValidated("1-8", maxPages = 6)
        assertNotNull(outOfBounds.errorMessage)

        val reversed = parsePageRangesValidated("5-2", maxPages = 6)
        assertNotNull(reversed.errorMessage)
    }

    @Test
    fun exportPagesToImages_exportsOnlySelectedPageIndices() = runBlocking {
        val pdf = createSimplePdf("selective_export.pdf", pageCount = 4)
        val outDir = tempFolder.newFolder("exported_pngs")
        val converter = FormatConverter(context = RuntimeEnvironment.getApplication(), textBackend = null).apply {
            rasterizerBackendOverride = fakeBackendFor(4)
        }

        val result = converter.exportPagesToImages(
            pdfFile = pdf,
            outputDirectory = outDir,
            format = ExportImageFormat.PNG,
            pageIndices = listOf(0, 2),
        )
        assertTrue(result.isSuccess)
        val files = result.getOrThrow()
        assertEquals(2, files.size)
        assertTrue(files[0].name.contains("page_1"))
        assertTrue(files[1].name.contains("page_3"))
    }

    // -------------------------------------------------------------------------
    // Organize Contextual Insertion Index & Engine Insertion
    // -------------------------------------------------------------------------

    @Test
    fun computeContextualInsertIndex_insertsAfterSelectedOrAtEnd() {
        assertEquals(5, computeContextualInsertIndex(emptySet(), pageCount = 5))
        assertEquals(2, computeContextualInsertIndex(setOf(1), pageCount = 5))
        assertEquals(4, computeContextualInsertIndex(setOf(0, 3), pageCount = 5))
        assertEquals(5, computeContextualInsertIndex(setOf(4), pageCount = 5))
    }

    @Test
    fun insertPagesFromPdfAndImages_insertAtExactContextualPosition() {
        val target = createSimplePdf("target.pdf", pageCount = 2, textPrefix = "Target")
        val source = createSimplePdf("source.pdf", pageCount = 3, textPrefix = "Source")

        val okPdf = engine.insertPagesFromPdf(
            targetFile = target,
            sourceFile = source,
            sourcePageIndices = listOf(0, 2),
            atIndex = 1,
        )
        assertTrue(okPdf)
        PdfBoxMemory.load(target).use { doc ->
            assertEquals(4, doc.numberOfPages)
        }

        val bmp = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).drawColor(Color.BLUE)
        }
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        bmp.recycle()

        val insertedCount = engine.insertImagesAsPagesCount(
            targetFile = target,
            imageBytesList = listOf(baos.toByteArray()),
            atIndex = 2,
        )
        assertEquals(1, insertedCount)
        PdfBoxMemory.load(target).use { doc ->
            assertEquals(5, doc.numberOfPages)
            // Landscape image inserted at index 2 should create a landscape page
            val insertedBox = doc.getPage(2).mediaBox
            assertTrue(insertedBox.width > insertedBox.height)
        }
    }

    // -------------------------------------------------------------------------
    // Per-Page Crop Boxes & Batch Helpers
    // -------------------------------------------------------------------------

    @Test
    fun perPageCropBatchHelpers_preserveIndependentAdjustments() {
        val oddCrop = CropRectState(left = 0.1f, top = 0.1f, right = 0.9f, bottom = 0.9f)
        val evenCrop = CropRectState(left = 0.2f, top = 0.15f, right = 0.85f, bottom = 0.95f)

        val afterOdd = applyCropToParityPages(emptyMap(), oddCrop, pageCount = 5, oddPages = true)
        assertEquals(setOf(0, 2, 4), afterOdd.keys)

        val afterEven = applyCropToParityPages(afterOdd, evenCrop, pageCount = 5, oddPages = false)
        assertEquals(oddCrop, afterEven[0])
        assertEquals(evenCrop, afterEven[1])
        assertEquals(oddCrop, afterEven[2])
        assertEquals(evenCrop, afterEven[3])
        assertEquals(oddCrop, afterEven[4])

        val afterAll = applyCropToAllPages(afterEven, oddCrop, pageCount = 5)
        for (i in 0 until 5) {
            assertEquals(oddCrop, afterAll[i])
        }
    }

    @Test
    fun cropPagesPerPage_appliesIndependentCropBoxesToEachPage() {
        val pdf = createSimplePdf("per_page_crop.pdf", pageCount = 3)
        val ok = engine.cropPagesPerPage(
            file = pdf,
            cropBoxesByPage = mapOf(
                0 to PdfDocumentOperations.CropBoxFractions(0.1f, 0.1f, 0.9f, 0.9f),
                2 to PdfDocumentOperations.CropBoxFractions(0.25f, 0.2f, 0.75f, 0.8f),
            ),
        )
        assertTrue(ok)
        PdfBoxMemory.load(pdf).use { doc ->
            val p0 = doc.getPage(0).cropBox
            val p1 = doc.getPage(1).cropBox
            val p2 = doc.getPage(2).cropBox
            val fullW = PDRectangle.A4.width
            val fullH = PDRectangle.A4.height

            assertEquals(fullW * 0.8f, p0.width, 1.5f)
            assertEquals(fullH * 0.8f, p0.height, 1.5f)
            assertEquals(fullW, p1.width, 1.0f)
            assertEquals(fullH, p1.height, 1.0f)
            assertEquals(fullW * 0.5f, p2.width, 1.5f)
            assertEquals(fullH * 0.6f, p2.height, 1.5f)
        }
    }

    // -------------------------------------------------------------------------
    // Free Rotation for Stamps, Shapes, and Drawings
    // -------------------------------------------------------------------------

    @Test
    fun hitTestRectBoxHandle_detectsTopCenteredRotationHandleAndFreeAngles() {
        val handle = hitTestRectBoxHandle(
            touchX = 24f + 50f,
            touchY = 24f,
            visualW = 100f,
            visualH = 60f,
            padPx = 24f,
            hitRadiusPx = 24f,
            rotateStemPx = 28f,
        )
        assertEquals(InkHandle.Rotate, handle)
        assertEquals(23.7f, normalizeFreeRotationDegrees(23.7f), 0.001f)
        assertEquals(-160f, normalizeFreeRotationDegrees(200f), 0.001f)
    }

    @Test
    fun annotationRotation_roundTripsForStampShapeAndInk() {
        val pdf = createSimplePdf("rotated_annots.pdf", pageCount = 1)

        val stamp = PdfStampAnnotation(
            id = "stamp_rot_1",
            pageIndex = 0,
            x = 120f,
            y = 140f,
            width = 160f,
            height = 50f,
            stampType = StampType.APPROVED,
            rotationDegrees = 23.7f,
        )
        val shape = PdfShapeAnnotation(
            id = "shape_rot_1",
            pageIndex = 0,
            type = ShapeType.Rectangle,
            x = 200f,
            y = 300f,
            width = 140f,
            height = 80f,
            rotationDegrees = -41.3f,
        )
        val ink = PdfInkAnnotation(
            id = "ink_rot_1",
            pageIndex = 0,
            paths = listOf(
                InkPath(
                    points = listOf(InkPoint(100f, 500f), InkPoint(220f, 540f)),
                    color = Color.RED,
                    strokeWidth = 4f,
                ),
            ),
            rotationDegrees = 127.8f,
        )

        assertTrue(engine.addStampAnnotation(pdf, stamp))
        assertTrue(engine.addShapeAnnotation(pdf, shape))
        assertTrue(engine.addInkAnnotation(pdf, ink))

        val extractedStamps = engine.extractStampAnnotations(pdf)
        val extractedShapes = engine.extractShapeAnnotations(pdf)
        val extractedInks = engine.extractInkAnnotations(pdf)

        assertEquals(1, extractedStamps.size)
        assertEquals(23.7f, extractedStamps.first().rotationDegrees, 0.05f)
        assertEquals(160f, extractedStamps.first().width, 0.5f)
        assertEquals(50f, extractedStamps.first().height, 0.5f)

        assertEquals(1, extractedShapes.size)
        assertEquals(-41.3f, extractedShapes.first().rotationDegrees, 0.05f)

        assertEquals(1, extractedInks.size)
        assertEquals(127.8f, extractedInks.first().rotationDegrees, 0.05f)

        // Verify rotated annotation rectangle expanded beyond unrotated height to avoid clipping
        PdfBoxMemory.load(pdf).use { doc ->
            val stampAnnot = doc.getPage(0).annotations.first { it.annotationName == "mattar_stamp_stamp_rot_1" }
            assertTrue(
                "Rotated stamp bounding box height should exceed unrotated height 50pt",
                stampAnnot.rectangle.height > 55f,
            )
            assertNotNull(stampAnnot.appearance?.normalAppearance)
        }
    }

    // -------------------------------------------------------------------------
    // Preserve Images in PDF-to-Word (.docx) Export & OpenXML Validity
    // -------------------------------------------------------------------------

    @Test
    fun computeDocxImageEmu_preservesAspectRatioAndCapsSafely() {
        val (cx, cy) = FormatConverter.computeDocxImageEmu(
            widthPt = 1200f,
            heightPt = 600f,
            pixelWidth = 4000,
            pixelHeight = 2000,
        )
        assertTrue(cx <= FormatConverter.DOCX_MAX_WIDTH_EMU)
        assertTrue(cy <= FormatConverter.DOCX_MAX_HEIGHT_EMU)
        val ratio = cx.toDouble() / cy.toDouble()
        assertTrue("Aspect ratio 2.0 should be preserved (got $ratio)", abs(ratio - 2.0) < 0.02)
    }

    @Test
    fun exportToDocx_preservesEmbeddedPdfImagesWithValidOpenXmlPackage() = runBlocking {
        val pdf = tempFolder.newFile("with_embedded_image.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val bmp = Bitmap.createBitmap(160, 100, Bitmap.Config.ARGB_8888).apply {
                Canvas(this).drawColor(Color.GREEN)
            }
            val pdImage = LosslessFactory.createFromImage(doc, bmp)
            bmp.recycle()
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 16f)
                cs.newLineAtOffset(72f, 760f)
                cs.showText("Report Heading")
                cs.endText()
                cs.drawImage(pdImage, 72f, 520f, 240f, 150f)
            }
            doc.save(pdf)
        }

        val outDocx = File(RuntimeEnvironment.getApplication().cacheDir, "output_with_image.docx").apply { delete() }
        val converter = FormatConverter(context = RuntimeEnvironment.getApplication(), textBackend = null)
        val result = converter.exportToDocx(pdf, outDocx)
        assertTrue("DOCX export failed: ${result.exceptionOrNull()}", result.isSuccess)
        verifyDocxHasValidMediaAndXml(outDocx, expectedMinMediaCount = 1)
    }

    @Test
    fun exportToDocx_embedsRenderedPageForScannedImageOnlyPdf() = runBlocking {
        // Vector-only page with NO text and NO embedded raster XObject
        val pdf = tempFolder.newFile("scanned_like_no_text.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.setNonStrokingColor(0.2f, 0.4f, 0.8f)
                cs.addRect(60f, 600f, 400f, 120f)
                cs.fill()
            }
            doc.save(pdf)
        }

        val outDocx = File(RuntimeEnvironment.getApplication().cacheDir, "output_scanned.docx").apply { delete() }
        val converter = FormatConverter(context = RuntimeEnvironment.getApplication(), textBackend = null).apply {
            rasterizerBackendOverride = fakeBackendFor(1)
        }
        val result = converter.exportToDocx(pdf, outDocx)
        assertTrue("Scanned DOCX export failed: ${result.exceptionOrNull()}", result.isSuccess)
        verifyDocxHasValidMediaAndXml(outDocx, expectedMinMediaCount = 1)
    }

    private fun verifyDocxHasValidMediaAndXml(docxFile: File, expectedMinMediaCount: Int) {
        val dbf = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        ZipFile(docxFile).use { zip ->
            val entries = zip.entries().toList().map { it.name }.toSet()
            assertTrue(entries.contains("[Content_Types].xml"))
            assertTrue(entries.contains("_rels/.rels"))
            assertTrue(entries.contains("word/_rels/document.xml.rels"))
            assertTrue(entries.contains("word/document.xml"))

            val mediaEntries = entries.filter { it.startsWith("word/media/") }
            assertTrue("Expected at least $expectedMinMediaCount media entries, got $mediaEntries", mediaEntries.size >= expectedMinMediaCount)
            mediaEntries.forEach { name ->
                val bytes = zip.getInputStream(zip.getEntry(name)).readBytes()
                assertTrue("Media entry $name should be non-empty", bytes.isNotEmpty())
            }

            // Parse all XML parts to verify well-formed OpenXML
            val contentTypesXml = zip.getInputStream(zip.getEntry("[Content_Types].xml")).use { dbf.newDocumentBuilder().parse(it) }
            assertNotNull(contentTypesXml.documentElement)

            val relsText = zip.getInputStream(zip.getEntry("word/_rels/document.xml.rels")).readBytes().toString(Charsets.UTF_8)
            val relsDoc = dbf.newDocumentBuilder().parse(relsText.byteInputStream())
            assertNotNull(relsDoc.documentElement)
            assertTrue(relsText.contains("relationships/image"))

            val docText = zip.getInputStream(zip.getEntry("word/document.xml")).readBytes().toString(Charsets.UTF_8)
            val docXml = dbf.newDocumentBuilder().parse(docText.byteInputStream())
            assertNotNull(docXml.documentElement)
            assertTrue("word/document.xml should contain <w:drawing>", docText.contains("<w:drawing>"))
            assertTrue("word/document.xml should reference image relationship", docText.contains("r:embed=\"rId2\""))
            assertTrue("rels should map rId2 to media/", relsText.contains("Id=\"rId2\"") && relsText.contains("Target=\"media/"))
        }
    }
}
