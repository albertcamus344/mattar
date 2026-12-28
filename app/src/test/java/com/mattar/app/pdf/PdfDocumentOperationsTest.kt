package com.mattar.app.pdf

import android.content.Context
import android.graphics.RectF
import com.mattar.app.model.DocumentMetadata
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfStrikeoutAnnotation
import com.mattar.app.model.PdfUnderlineAnnotation
import com.mattar.app.model.ShapeType
import com.mattar.app.model.StampType
import com.mattar.app.model.WatermarkConfig
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pipelines.FormatConverter
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PdfDocumentOperationsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var engine: PdfDocumentOperations
    private lateinit var testPdf: File

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        engine = PdfDocumentOperations(context)

        // Generate synthetic test PDF with sample page and 2 pages
        testPdf = tempFolder.newFile("sample.pdf")
        PDDocument().use { doc ->
            val page1 = PDPage(PDRectangle.A4)
            doc.addPage(page1)
            PDPageContentStream(doc, page1).use { cs ->
                cs.setNonStrokingColor(0.1f, 0.1f, 0.1f)
                cs.addRect(50f, 750f, 200f, 20f)
                cs.fill()
            }

            val page2 = PDPage(PDRectangle.A4)
            doc.addPage(page2)
            PDPageContentStream(doc, page2).use { cs ->
                cs.setNonStrokingColor(0.1f, 0.1f, 0.1f)
                cs.addRect(50f, 750f, 200f, 20f)
                cs.fill()
            }

            doc.save(testPdf)
        }
    }

    @Test
    fun testAddHighlightAnnotation() {
        val highlight = PdfHighlightAnnotation(
            id = "hl1",
            pageIndex = 0,
            x = 50f,
            y = 50f,
            width = 200f,
            height = 20f,
            color = 0xFFFFEB3B.toInt(),
            opacity = 0.5f,
        )
        val success = engine.addHighlight(testPdf, highlight)
        assertTrue("Highlight addition should succeed", success)

        PDDocument.load(testPdf).use { doc ->
            val page = doc.getPage(0)
            assertTrue("Page should have annotations", page.annotations.isNotEmpty())
            val annot = page.annotations.first()
            assertEquals("Annotation subtype should be Highlight", PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT, annot.subtype)
        }
    }

    @Test
    fun testAddUnderlineAndStrikeout() {
        val underline = PdfUnderlineAnnotation(
            id = "ul1",
            pageIndex = 0,
            x = 50f,
            y = 100f,
            width = 150f,
            height = 15f,
        )
        assertTrue(engine.addUnderline(testPdf, underline))

        val strikeout = PdfStrikeoutAnnotation(
            id = "so1",
            pageIndex = 0,
            x = 50f,
            y = 120f,
            width = 150f,
            height = 15f,
        )
        assertTrue(engine.addStrikeout(testPdf, strikeout))

        PDDocument.load(testPdf).use { doc ->
            val page = doc.getPage(0)
            assertEquals("Should have 2 annotations", 2, page.annotations.size)
        }
    }

    @Test
    fun testAddFreehandInk() {
        val ink = PdfInkAnnotation(
            id = "ink1",
            pageIndex = 0,
            paths = listOf(
                InkPath(
                    points = listOf(
                        InkPoint(100f, 100f),
                        InkPoint(120f, 110f),
                        InkPoint(140f, 130f),
                    ),
                    color = 0xFF2196F3.toInt(),
                    strokeWidth = 3f,
                ),
            ),
        )
        assertTrue(engine.addInkAnnotation(testPdf, ink))

        PDDocument.load(testPdf).use { doc ->
            val page = doc.getPage(0)
            assertTrue(page.annotations.any { it.subtype == "Ink" })
        }
    }

    @Test
    fun testAddShapeAnnotations() {
        val rect = PdfShapeAnnotation(
            id = "rect1",
            pageIndex = 0,
            type = ShapeType.Rectangle,
            x = 40f,
            y = 200f,
            width = 100f,
            height = 60f,
            strokeColor = 0xFF00FF00.toInt(),
        )
        assertTrue(engine.addShapeAnnotation(testPdf, rect))

        val circle = PdfShapeAnnotation(
            id = "circ1",
            pageIndex = 0,
            type = ShapeType.Circle,
            x = 160f,
            y = 200f,
            width = 80f,
            height = 80f,
        )
        assertTrue(engine.addShapeAnnotation(testPdf, circle))

        val arrow = PdfShapeAnnotation(
            id = "arrow1",
            pageIndex = 0,
            type = ShapeType.Arrow,
            x = 50f,
            y = 300f,
            width = 120f,
            height = 40f,
        )
        assertTrue(engine.addShapeAnnotation(testPdf, arrow))
    }

    @Test
    fun testAddStickyNoteAndStamp() {
        val note = PdfNoteAnnotation(
            id = "note1",
            pageIndex = 0,
            x = 80f,
            y = 80f,
            contents = "Review this paragraph immediately",
        )
        assertTrue(engine.addNoteAnnotation(testPdf, note))

        val stamp = PdfStampAnnotation(
            id = "stamp1",
            pageIndex = 0,
            x = 200f,
            y = 400f,
            width = 160f,
            height = 50f,
            stampType = StampType.APPROVED,
        )
        val success = engine.addStampAnnotation(testPdf, stamp)
        if (!success) {
            println("FAILED addStampAnnotation")
        }
        assertTrue(success)
    }

    @Test
    fun testAcroFormInspectionAndFilling() {
        // Add a text field to testPdf with proper widget annotation
        PDDocument.load(testPdf).use { doc ->
            val form = PDAcroForm(doc)
            doc.documentCatalog.acroForm = form
            val textField = PDTextField(form)
            textField.partialName = "FullName"
            form.fields.add(textField)

            val widget = textField.widgets[0]
            widget.rectangle = PDRectangle(50f, 600f, 200f, 30f)
            widget.page = doc.getPage(0)
            doc.getPage(0).annotations.add(widget)

            doc.save(testPdf)
        }

        val fields = engine.getAcroFormFields(testPdf)
        assertTrue("Should detect FullName field, found: ${fields.map { it.partialName }}", fields.any { it.partialName == "FullName" })

        val filled = engine.fillAcroFormField(testPdf, "FullName", "John Doe")
        if (!filled) {
            println("FAILED fillAcroFormField")
        }
        assertTrue("Filling field should succeed", filled)

        val updatedFields = engine.getAcroFormFields(testPdf)
        assertEquals("John Doe", updatedFields.firstOrNull { it.partialName == "FullName" }?.value)
    }

    @Test
    fun testMetadataOperations() {
        val meta = DocumentMetadata(
            title = "Architectural Review",
            author = "Security Team",
            subject = "Confidential Audit",
            keywords = "security, audit, pades",
            creator = "Mattar",
        )
        assertTrue(engine.updateMetadata(testPdf, meta))

        val retrieved = engine.getMetadata(testPdf)
        assertEquals("Architectural Review", retrieved.title)
        assertEquals("Security Team", retrieved.author)
        assertEquals("Confidential Audit", retrieved.subject)
    }

    @Test
    fun testWatermarkGeneration() {
        val config = WatermarkConfig(text = "DRAFT COPY", fontSize = 48f, diagonal = true)
        assertTrue(engine.addWatermark(testPdf, config))
    }

    @Test
    fun testPageOperations() {
        // 1. Insert blank page
        assertTrue(engine.insertBlankPage(testPdf, atIndex = 1))
        PDDocument.load(testPdf).use { assertEquals(3, it.numberOfPages) }

        // 2. Duplicate page
        assertTrue(engine.duplicatePage(testPdf, pageIndex = 0))
        PDDocument.load(testPdf).use { assertEquals(4, it.numberOfPages) }

        // 3. Rotate page
        assertTrue(engine.rotatePage(testPdf, pageIndex = 0, degrees = 90))
        PDDocument.load(testPdf).use { assertEquals(90, it.getPage(0).rotation) }

        // 4. Delete page
        assertTrue(engine.deletePage(testPdf, pageIndex = 3))
        PDDocument.load(testPdf).use { assertEquals(3, it.numberOfPages) }

        // 5. Reorder pages
        assertTrue(engine.reorderPages(testPdf, listOf(2, 0, 1)))
        PDDocument.load(testPdf).use { assertEquals(3, it.numberOfPages) }

        // 6. Extract pages
        val dest = tempFolder.newFile("extracted.pdf")
        assertTrue(engine.extractPages(testPdf, listOf(0, 1), dest))
        PDDocument.load(dest).use { assertEquals(2, it.numberOfPages) }
    }

    @Test
    fun testFormatConverterExportText() = runBlocking {
        val session = Proxy.newProxyInstance(
            NativePdfSession::class.java.classLoader,
            arrayOf(NativePdfSession::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "extractAllText" -> listOf("Text from Rust", "More text")
                "close" -> null
                else -> error("Unexpected call to ${method.name}")
            }
        } as NativePdfSession
        val backend = RustPdfEditingBackend(NativePdfSessionFactory { session })
        val txtOut = tempFolder.newFile("output.txt")
        assertEquals(txtOut, FormatConverter(textBackend = backend).exportToPlainText(testPdf, txtOut).getOrThrow())
        val expected = "--- Page 1 of 2 ---\n\nText from Rust\n\n--- Page 2 of 2 ---\n\nMore text\n\n"
        assertEquals(expected, txtOut.readText())

        val unsupported = FormatConverter(textBackend = null).exportToPlainText(testPdf, txtOut)
        assertTrue(unsupported.isFailure)
        assertEquals(expected, txtOut.readText())
    }

    @Test
    fun testProtectDocumentAES() {
        val protectedPdf = tempFolder.newFile("protected.pdf")
        val config = EncryptionConfig(
            userPassword = "UserSecret123",
            ownerPassword = "OwnerSecret456",
            canPrint = true,
            canExtractContent = false,
            canModify = false,
        )
        val result = engine.protectDocument(testPdf, protectedPdf, config, preferAES256 = true)
        assertTrue("Document encryption should succeed", result)
        assertTrue(protectedPdf.exists() && protectedPdf.length() > 0)

        // Verifying document is protected and decrypts with password
        PDDocument.load(protectedPdf, "UserSecret123").use { doc ->
            assertTrue("Document should be encrypted", doc.isEncrypted)
            assertEquals(2, doc.numberOfPages)
        }
    }

    @Test
    fun testProtectDocumentEnforcesDistinctOwnerPasswordFormFillAndAes128Or256() {
        // 1. Same user/owner password must generate a distinct SecureRandom owner password
        val samePassPdf = tempFolder.newFile("same_pass_protected.pdf")
        val restrictedConfig = EncryptionConfig(
            userPassword = "test-pass",
            ownerPassword = "test-pass",
            canPrint = false,
            canExtractContent = false,
            canModify = false,
        )
        assertTrue(engine.protectDocument(testPdf, samePassPdf, restrictedConfig, preferAES256 = true))
        PDDocument.load(samePassPdf, "test-pass").use { doc ->
            assertTrue("Document should be encrypted", doc.isEncrypted)
            val perm = doc.currentAccessPermission
            assertFalse("User password must NOT grant owner permissions", perm.isOwnerPermission)
            assertFalse("canPrint must be enforced", perm.canPrint())
            assertFalse("canExtractContent must be enforced", perm.canExtractContent())
            assertFalse("canModify must be enforced", perm.canModify())
            assertFalse("canFillInForm must follow canModify=false", perm.canFillInForm())
        }

        // 2. Blank owner password also generates a distinct SecureRandom owner password
        val blankOwnerPdf = tempFolder.newFile("blank_owner_protected.pdf")
        val blankOwnerConfig = EncryptionConfig(
            userPassword = "test-pass",
            ownerPassword = "",
            canPrint = false,
            canExtractContent = false,
            canModify = false,
        )
        assertTrue(engine.protectDocument(testPdf, blankOwnerPdf, blankOwnerConfig, preferAES256 = true))
        PDDocument.load(blankOwnerPdf, "test-pass").use { doc ->
            val perm = doc.currentAccessPermission
            assertFalse("Blank owner password must NOT allow user password as owner", perm.isOwnerPermission)
            assertFalse("canFillInForm must be false", perm.canFillInForm())
        }

        // 3. preferAES256 = false must select AES-128 (V>=4, AESV2), never RC4
        val aes128Pdf = tempFolder.newFile("aes128_protected.pdf")
        assertTrue(engine.protectDocument(testPdf, aes128Pdf, restrictedConfig, preferAES256 = false))
        PDDocument.load(aes128Pdf, "test-pass").use { doc ->
            assertTrue("Document should be encrypted", doc.isEncrypted)
            val enc = doc.encryption
            assertTrue("Encryption version must be >= 4 (AES), got ${enc.version}", enc.version >= 4)
            val stdFilter = enc.stdCryptFilterDictionary
            assertNotNull("Standard crypt filter dictionary must be present", stdFilter)
            assertEquals("AESV2", stdFilter.cryptFilterMethod?.name)
        }
    }

    @Test
    fun testBatesNumbering() {
        val config = BatesNumberingConfig(
            prefix = "CONFIDENTIAL-",
            suffix = "-US",
            startNumber = 100,
            numberOfDigits = 4,
            fontSize = 9f,
            position = BatesPosition.BottomRight,
        )
        val success = engine.addBatesNumbering(testPdf, config)
        assertTrue("Bates numbering application should succeed", success)

        val text = PDDocument.load(testPdf).use { PDFTextStripper().getText(it) }
        assertTrue("Text should contain Bates stamp CONFIDENTIAL-0100-US", text.contains("CONFIDENTIAL-0100-US"))
    }

    @Test
    fun testDigitalSignatureScaffolding() {
        val signedPdf = tempFolder.newFile("signed.pdf")
        val config = DigitalCertConfig(
            signerName = "Chief Architect",
            reason = "Final Specification Release",
            location = "San Francisco, CA",
            pageIndex = 0,
            visualBounds = RectF(50f, 650f, 250f, 720f),
        )
        val success = engine.signDocument(testPdf, signedPdf, config)
        assertTrue("Digital signature should succeed", success)
        assertTrue(signedPdf.exists() && signedPdf.length() > 0)

        PDDocument.load(signedPdf).use { doc ->
            assertEquals(1, doc.signatureDictionaries.size)
            val sig = doc.signatureDictionaries.first()
            assertEquals("Chief Architect", sig.name)
            assertEquals("Final Specification Release", sig.reason)
        }
    }

    @Test
    fun testShapeArrowWithEndingStyles() {
        val arrow = PdfShapeAnnotation(
            id = "arrow2",
            pageIndex = 0,
            type = ShapeType.Arrow,
            x = 100f,
            y = 100f,
            width = 150f,
            height = 50f,
            strokeColor = 0xFF67B7F7.toInt(),
            strokeWidth = 2.5f,
        )
        val success = engine.addShapeAnnotation(testPdf, arrow)
        assertTrue("Arrow annotation should succeed", success)

        PDDocument.load(testPdf).use { doc ->
            val page = doc.getPage(0)
            val lineAnnot = page.annotations.filterIsInstance<com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLine>().firstOrNull()
            assertNotNull("Line/Arrow annotation should exist", lineAnnot)
            assertEquals("OpenArrow", lineAnnot?.endPointEndingStyle)
        }
    }

    @Test
    fun testCompressionPipeline() = runBlocking {
        val pipeline = com.mattar.app.pipelines.CompressionPipeline()
        val compressed = tempFolder.newFile("compressed.pdf")
        // testPdf is a tiny 2-page vector-only PDF with no images or redundant metadata;
        // the document-level size guard should detect that it is already optimized and reject bloat.
        val result = pipeline.compress(
            testPdf,
            compressed,
            com.mattar.app.pipelines.CompressionConfig(
                level = com.mattar.app.pipelines.CompressionLevel.STRONG,
                removeMetadata = true,
                compressImages = true,
            ),
        )
        assertTrue("Compression should succeed", result.isSuccess)
        val stats = result.getOrThrow()
        assertTrue("Already-optimized vector PDF should trigger size guard", stats.wasAlreadyOptimized)
        assertEquals(testPdf.length(), stats.originalSizeBytes)
        assertEquals(testPdf.length(), stats.compressedSizeBytes)
        assertEquals(0f, stats.savingsPercent, 0.001f)
        assertEquals("Size guard must not write a bloated output file", 0L, compressed.length())
    }

    @Test
    fun testCompressionPipelineDownsamplesImagesByTargetDpi() = runBlocking {
        val highResPdf = tempFolder.newFile("high_res_image.pdf")
        // Create an uncompressed lossless bitmap (2400x1600) on an A4 page (595x842 pt ≈ 8.27x11.69 in)
        val bitmap = android.graphics.Bitmap.createBitmap(2400, 1600, android.graphics.Bitmap.Config.RGB_565)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint()
        for (i in 0 until 24) {
            paint.color = android.graphics.Color.rgb((i * 11) % 255, (i * 23) % 255, (i * 37) % 255)
            canvas.drawRect(i * 100f, 0f, (i + 1) * 100f, 1600f, paint)
        }
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val xImage = com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(doc, bitmap)
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(xImage, 0f, 0f, PDRectangle.A4.width, PDRectangle.A4.height * 0.5f)
            }
            doc.save(highResPdf)
        }
        bitmap.recycle()

        val pipeline = com.mattar.app.pipelines.CompressionPipeline()
        val out150 = tempFolder.newFile("compressed_150dpi.pdf")
        val out96 = tempFolder.newFile("compressed_96dpi.pdf")

        val res150 = pipeline.compress(
            inputFile = highResPdf,
            outputFile = out150,
            config = com.mattar.app.pipelines.CompressionConfig(
                level = com.mattar.app.pipelines.CompressionLevel.BALANCED,
                targetDpi = com.mattar.app.pipelines.CompressionConfig.DPI_BALANCED,
            ),
        ).getOrThrow()

        val res96 = pipeline.compress(
            inputFile = highResPdf,
            outputFile = out96,
            config = com.mattar.app.pipelines.CompressionConfig(
                level = com.mattar.app.pipelines.CompressionLevel.BALANCED,
                targetDpi = com.mattar.app.pipelines.CompressionConfig.DPI_WEB,
            ),
        ).getOrThrow()

        assertFalse("150 DPI compression should shrink lossless image PDF", res150.wasAlreadyOptimized)
        assertFalse("96 DPI compression should shrink lossless image PDF", res96.wasAlreadyOptimized)
        assertTrue("150 DPI output must be smaller than input", res150.compressedSizeBytes < res150.originalSizeBytes)
        assertTrue("96 DPI output must be smaller than input", res96.compressedSizeBytes < res96.originalSizeBytes)
        assertTrue("96 DPI savings should be positive", res96.savingsPercent > 0f)

        val width150 = PDDocument.load(out150).use { doc ->
            val res = doc.getPage(0).resources
            val name = res.xObjectNames.first { res.isImageXObject(it) }
            (res.getXObject(name) as com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject).width
        }
        val width96 = PDDocument.load(out96).use { doc ->
            val res = doc.getPage(0).resources
            val name = res.xObjectNames.first { res.isImageXObject(it) }
            (res.getXObject(name) as com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject).width
        }

        val expectedMax150 = kotlin.math.ceil((PDRectangle.A4.width / 72f) * 150f).toInt()
        val expectedMax96 = kotlin.math.ceil((PDRectangle.A4.width / 72f) * 96f).toInt()
        assertTrue("150 DPI image width ($width150) should be <= $expectedMax150", width150 <= expectedMax150)
        assertTrue("96 DPI image width ($width96) should be <= $expectedMax96", width96 <= expectedMax96)
        assertTrue("96 DPI image width ($width96) should be strictly smaller than 150 DPI ($width150)", width96 < width150)
    }

    @Test
    fun testCompressionPipelineDoesNotBloatAlreadyCompressedJpegPdf() = runBlocking {
        val compactJpegPdf = tempFolder.newFile("compact_jpeg.pdf")
        val smallBmp = android.graphics.Bitmap.createBitmap(200, 200, android.graphics.Bitmap.Config.RGB_565)
        smallBmp.eraseColor(android.graphics.Color.DKGRAY)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            // Embed an aggressively compressed JPEG at 0.25 quality
            val xImage = com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory.createFromImage(doc, smallBmp, 0.25f)
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(xImage, 72f, 500f, 200f, 200f)
            }
            doc.save(compactJpegPdf)
        }
        smallBmp.recycle()

        val pipeline = com.mattar.app.pipelines.CompressionPipeline()
        val out = tempFolder.newFile("compact_out.pdf")
        // Compressing with LIGHT (0.85 quality) at 300 DPI would bloat the 0.25-quality JPEG if not guarded
        val result = pipeline.compress(
            inputFile = compactJpegPdf,
            outputFile = out,
            config = com.mattar.app.pipelines.CompressionConfig(
                level = com.mattar.app.pipelines.CompressionLevel.LIGHT,
                targetDpi = com.mattar.app.pipelines.CompressionConfig.DPI_PRINT,
            ),
        ).getOrThrow()

        assertTrue("Already-compact JPEG PDF must not be replaced with a larger file", result.wasAlreadyOptimized)
        assertEquals(compactJpegPdf.length(), result.compressedSizeBytes)
        assertEquals(0L, out.length())
    }

    @Test
    fun testInkAnnotationsWriteAndDeleteMattarKeys() {
        val mattarInk = PdfInkAnnotation(
            id = "mattar_stroke_1",
            pageIndex = 0,
            paths = listOf(
                InkPath(
                    points = listOf(InkPoint(40f, 50f), InkPoint(120f, 90f)),
                    color = 0xFF1D4ED8.toInt(),
                    strokeWidth = 3.5f,
                    isHighlighter = false,
                    opacity = 0.85f,
                ),
            ),
        )
        assertTrue(engine.addInkAnnotation(testPdf, mattarInk))

        PDDocument.load(testPdf).use { doc ->
            val cos = doc.getPage(0).annotations.first().cosObject
            assertEquals("mattar_stroke_1", cos.getString(com.tom_roush.pdfbox.cos.COSName.getPDFName("MattarInkId")))
        }

        val extracted = engine.extractInkAnnotations(testPdf)
        assertEquals(1, extracted.size)
        assertEquals("mattar_stroke_1", extracted.single().id)
        assertTrue(engine.deleteInkAnnotation(testPdf, 0, "mattar_stroke_1"))
        assertTrue(engine.extractInkAnnotations(testPdf).isEmpty())
    }

    @Test
    fun testPageOperationsValidationAndNegativeRotation() {
        val multiPagePdf = tempFolder.newFile("page_ops_validation.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle(200f, 300f)))
            doc.addPage(PDPage(PDRectangle(300f, 400f)))
            doc.addPage(PDPage(PDRectangle(400f, 500f)))
            doc.save(multiPagePdf)
        }

        // Negative rotations including angles below -360 normalize into [0, 360)
        assertTrue(engine.rotatePage(multiPagePdf, pageIndex = 0, degrees = -450))
        PDDocument.load(multiPagePdf).use { assertEquals(270, it.getPage(0).rotation) }

        assertTrue(engine.rotatePage(multiPagePdf, pageIndex = 0, degrees = -720))
        PDDocument.load(multiPagePdf).use { assertEquals(270, it.getPage(0).rotation) }

        assertTrue(engine.rotatePage(multiPagePdf, pageIndex = 0, degrees = -90))
        PDDocument.load(multiPagePdf).use { assertEquals(180, it.getPage(0).rotation) }

        // Out-of-bounds rotatePage returns false and preserves existing rotation
        assertFalse(engine.rotatePage(multiPagePdf, pageIndex = -1, degrees = 90))
        assertFalse(engine.rotatePage(multiPagePdf, pageIndex = 3, degrees = 90))
        PDDocument.load(multiPagePdf).use { assertEquals(180, it.getPage(0).rotation) }

        // Invalid permutations in reorderPages return false and preserve page order
        assertFalse(engine.reorderPages(multiPagePdf, listOf(0, 1)))
        assertFalse(engine.reorderPages(multiPagePdf, listOf(0, 0, 1)))
        assertFalse(engine.reorderPages(multiPagePdf, listOf(0, 1, 3)))
        assertFalse(engine.reorderPages(multiPagePdf, listOf(-1, 0, 1)))
        PDDocument.load(multiPagePdf).use { doc ->
            assertEquals(listOf(200f, 300f, 400f), (0 until doc.numberOfPages).map { doc.getPage(it).mediaBox.width })
        }

        // Valid reorderPages updates page order
        assertTrue(engine.reorderPages(multiPagePdf, listOf(2, 0, 1)))
        PDDocument.load(multiPagePdf).use { doc ->
            assertEquals(listOf(400f, 200f, 300f), (0 until doc.numberOfPages).map { doc.getPage(it).mediaBox.width })
        }

        // Out-of-bounds deletePage returns false; deleting down to 1 page succeeds, last page cannot be deleted
        assertFalse(engine.deletePage(multiPagePdf, pageIndex = -1))
        assertFalse(engine.deletePage(multiPagePdf, pageIndex = 3))
        assertTrue(engine.deletePage(multiPagePdf, pageIndex = 2))
        assertTrue(engine.deletePage(multiPagePdf, pageIndex = 1))
        assertFalse(engine.deletePage(multiPagePdf, pageIndex = 0))
        PDDocument.load(multiPagePdf).use { assertEquals(1, it.numberOfPages) }
    }

    @Test
    fun testFailedSaveCleansUpTempFiles() {
        val dir = tempFolder.newFolder("failed_save_advanced")
        val targetDir = File(dir, "unreplaceable_target.pdf").apply {
            mkdirs()
            File(this, "blocker.txt").writeText("prevent directory replacement")
        }

        // Direct saveInPlace failure during Files.move after doc.save(temp) succeeds
        val moveFailed = runCatching {
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                PdfBoxMemory.saveInPlace(doc, targetDir)
            }
        }
        assertTrue("saveInPlace should fail when target is a non-empty directory", moveFailed.isFailure)
        val leftoverAfterMoveFailure = dir.listFiles()?.filter { it.name.endsWith(".editing") }.orEmpty()
        assertTrue("No .editing temp files should remain after move failure", leftoverAfterMoveFailure.isEmpty())

        // Direct saveInPlace failure during doc.save(temp) on a closed document
        val closedTarget = File(dir, "closed_doc.pdf")
        val closedDoc = PDDocument().apply {
            addPage(PDPage(PDRectangle.A4))
            close()
        }
        val saveFailed = runCatching {
            PdfBoxMemory.saveInPlace(closedDoc, closedTarget)
        }
        assertTrue("saveInPlace should fail on a closed document", saveFailed.isFailure)
        val leftoverAfterSaveFailure = dir.listFiles()?.filter { it.name.endsWith(".editing") }.orEmpty()
        assertTrue("No .editing temp files should remain after save failure", leftoverAfterSaveFailure.isEmpty())

        // Engine mutation on a non-PDF / directory target returns false and leaves no temp files
        assertFalse(engine.rotatePage(targetDir, pageIndex = 0, degrees = 90))
        val leftoverAfterEngineFailure = dir.listFiles()?.filter { it.name.endsWith(".editing") }.orEmpty()
        assertTrue("No .editing temp files should remain after engine failure", leftoverAfterEngineFailure.isEmpty())
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun testFlattenPreservesAllMattarMarkupsAndAcroFormAndText() {
        val richPdf = tempFolder.newFile("flatten_all_types.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(50f, 760f)
                cs.showText("Contract Review Clause 4.2")
                cs.endText()
            }

            // Add an interactive AcroForm text field
            val form = PDAcroForm(doc)
            doc.documentCatalog.acroForm = form
            val textField = PDTextField(form)
            textField.partialName = "SignerName"
            form.fields.add(textField)
            val widget = textField.widgets[0]
            widget.rectangle = PDRectangle(50f, 650f, 220f, 28f)
            widget.page = page
            page.annotations.add(widget)

            doc.save(richPdf)
        }

        assertTrue(engine.fillAcroFormField(richPdf, "SignerName", "Ada Lovelace"))
        assertTrue(
            engine.addHighlight(
                richPdf,
                PdfHighlightAnnotation(
                    id = "hl_flat",
                    pageIndex = 0,
                    x = 50f,
                    y = 70f,
                    width = 180f,
                    height = 20f,
                    color = 0xFFFFEB3B.toInt(),
                    opacity = 0.45f,
                ),
            ),
        )
        assertTrue(
            engine.addUnderline(
                richPdf,
                PdfUnderlineAnnotation(id = "ul_flat", pageIndex = 0, x = 50f, y = 110f, width = 150f, height = 16f),
            ),
        )
        assertTrue(
            engine.addStrikeout(
                richPdf,
                PdfStrikeoutAnnotation(id = "so_flat", pageIndex = 0, x = 50f, y = 140f, width = 150f, height = 16f),
            ),
        )
        assertTrue(
            engine.addInkAnnotation(
                richPdf,
                PdfInkAnnotation(
                    id = "ink_flat",
                    pageIndex = 0,
                    paths = listOf(
                        InkPath(
                            points = listOf(InkPoint(60f, 220f), InkPoint(120f, 240f), InkPoint(180f, 220f)),
                            color = 0xFF1E88E5.toInt(),
                            strokeWidth = 4f,
                        ),
                    ),
                ),
            ),
        )
        assertTrue(
            engine.addShapeAnnotation(
                richPdf,
                PdfShapeAnnotation(
                    id = "shape_flat",
                    pageIndex = 0,
                    type = ShapeType.Rectangle,
                    x = 60f,
                    y = 280f,
                    width = 120f,
                    height = 60f,
                    strokeColor = 0xFF2E7D32.toInt(),
                    fillColor = 0xFF81C784.toInt(),
                    strokeWidth = 3f,
                ),
            ),
        )
        assertTrue(
            engine.addNoteAnnotation(
                richPdf,
                PdfNoteAnnotation(id = "note_flat", pageIndex = 0, x = 260f, y = 280f, contents = "Check figure 2"),
            ),
        )
        assertTrue(
            engine.addStampAnnotation(
                richPdf,
                PdfStampAnnotation(
                    id = "stamp_flat",
                    pageIndex = 0,
                    x = 260f,
                    y = 360f,
                    width = 160f,
                    height = 48f,
                    stampType = StampType.APPROVED,
                ),
            ),
        )

        val result = engine.flattenDocumentDetailed(richPdf)
        assertTrue("Flattening should succeed", result.success)
        assertEquals("Should flatten 1 AcroForm field", 1, result.flattenedAcroFormFields)
        assertEquals("Should flatten all 7 Mattar markups", 7, result.flattenedAnnotations)
        assertEquals("Should preserve 0 annotations", 0, result.preservedAnnotations)

        PDDocument.load(richPdf).use { doc ->
            val page = doc.getPage(0)
            assertTrue("All interactive markups should be removed", page.annotations.isEmpty())
            val remainingFields = doc.documentCatalog.acroForm?.fields.orEmpty()
            assertTrue("AcroForm fields should be flattened", remainingFields.isEmpty())

            // Text extraction stays intact, plus baked stamp/form text is present
            val extractedText = PDFTextStripper().getText(doc)
            assertTrue("Original selectable text must remain intact", extractedText.contains("Contract Review Clause 4.2"))
            assertTrue("Stamp text should remain baked in", extractedText.contains("APPROVED"))

            // Verify Form XObjects were composited and Multiply blend mode is preserved in highlight XObject
            val xObjects = page.resources.xObjectNames.mapNotNull { name ->
                page.resources.getXObject(name) as? com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
            }
            assertTrue("Should have composited Form XObjects for appearance streams", xObjects.size >= 6)
            val hasMultiplyBlendMode = xObjects.any { form ->
                val res = form.resources ?: return@any false
                res.extGStateNames.any { gsName ->
                    val gs = res.getExtGState(gsName)
                    gs?.cosObject?.getNameAsString(com.tom_roush.pdfbox.cos.COSName.BM) == "Multiply"
                }
            }
            assertTrue("Highlight Form XObject must preserve Multiply blend mode", hasMultiplyBlendMode)

            // Verify rendered bitmap has visible non-white pixels in baked shape region
            val bitmap = com.tom_roush.pdfbox.rendering.PDFRenderer(doc).renderImage(0, 1f)
            val shapeCenterPixel = bitmap.getPixel(120, 310)
            assertTrue(
                "Flattened shape fill should be visibly rendered at (120, 310)",
                shapeCenterPixel != android.graphics.Color.WHITE,
            )
            val highlightPixel = bitmap.getPixel(120, 80)
            assertTrue(
                "Flattened highlight should be visibly rendered at (120, 80)",
                highlightPixel != android.graphics.Color.WHITE,
            )
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun testFlattenAppearanceStreamMatrixPlacement() {
        val matrixPdf = tempFolder.newFile("flatten_matrix.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)

            // Appearance stream with non-zero BBox origin (10, 20) and 90-degree rotation Matrix
            val appStream = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream(doc)
            appStream.resources = com.tom_roush.pdfbox.pdmodel.PDResources()
            appStream.bBox = PDRectangle(10f, 20f, 100f, 50f)
            appStream.setMatrix(com.tom_roush.pdfbox.util.Matrix(0f, 1f, -1f, 0f, 50f, 10f).createAffineTransform())
            PDPageContentStream(doc, appStream).use { cs ->
                cs.setNonStrokingColor(0.9f, 0.1f, 0.1f)
                cs.addRect(10f, 20f, 100f, 50f)
                cs.fill()
            }

            val annot = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle(
                com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle.SUB_TYPE_SQUARE,
            )
            val targetRect = PDRectangle(200f, 300f, 50f, 100f)
            annot.rectangle = targetRect
            annot.isPrinted = true
            val appDict = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary()
            appDict.setNormalAppearance(appStream)
            annot.appearance = appDict
            page.annotations.add(annot)

            // Verify placement matrix math maps transformed BBox corners exactly into targetRect
            // PDFBox uses row-vector multiplication: p' = p * appMatrix * placement
            val placement = engine.computeAppearancePlacementMatrix(appStream, targetRect)
            assertNotNull("Placement matrix should be computed", placement)
            val combined = appStream.matrix.multiply(placement!!)
            val corners = listOf(
                combined.transformPoint(10f, 20f),
                combined.transformPoint(110f, 20f),
                combined.transformPoint(110f, 70f),
                combined.transformPoint(10f, 70f),
            )
            assertEquals(200f, corners.minOf { it.x }, 0.05f)
            assertEquals(250f, corners.maxOf { it.x }, 0.05f)
            assertEquals(300f, corners.minOf { it.y }, 0.05f)
            assertEquals(400f, corners.maxOf { it.y }, 0.05f)

            doc.save(matrixPdf)
        }

        val res = engine.flattenDocumentDetailed(matrixPdf)
        assertTrue(res.success)
        assertEquals(1, res.flattenedAnnotations)

        PDDocument.load(matrixPdf).use { doc ->
            val page = doc.getPage(0)
            assertTrue("Annotation should be removed after flattening", page.annotations.isEmpty())
            val bitmap = com.tom_roush.pdfbox.rendering.PDFRenderer(doc).renderImage(0, 1f)
            // PDF Y=300..400 on A4 (H=841.89) corresponds to bitmap Y ~ 442..542
            val insideX = 225
            val insideY = (page.cropBox.height - 350f).toInt()
            val insidePixel = bitmap.getPixel(insideX, insideY)
            assertTrue(
                "Rotated appearance stream should render red inside target rect",
                android.graphics.Color.red(insidePixel) > 180 && android.graphics.Color.green(insidePixel) < 80,
            )
            val outsidePixel = bitmap.getPixel(50, insideY)
            assertEquals("Area outside target rect should remain white", android.graphics.Color.WHITE, outsidePixel)
        }
    }

    @Test
    fun testFlattenPreservesLinksAndRemovesFlattenedPopups() {
        val linkPdf = tempFolder.newFile("flatten_links_popups.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)

            // 1. Clickable URI link annotation (must be preserved)
            val link = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink()
            link.rectangle = PDRectangle(50f, 700f, 150f, 20f)
            val uriAction = com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI()
            uriAction.uri = "https://example.com"
            link.action = uriAction
            page.annotations.add(link)

            // 2. Highlight with a linked popup (both highlight and popup must be removed)
            val hl = PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT)
            hl.rectangle = PDRectangle(50f, 600f, 120f, 20f)
            hl.quadPoints = floatArrayOf(50f, 620f, 170f, 620f, 50f, 600f, 170f, 600f)
            hl.color = com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor(
                floatArrayOf(1f, 0.9f, 0.2f),
                com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE,
            )
            val hlPopup = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup()
            hlPopup.rectangle = PDRectangle(200f, 580f, 120f, 80f)
            hlPopup.parent = hl
            hl.popup = hlPopup
            page.annotations.add(hl)
            page.annotations.add(hlPopup)

            doc.save(linkPdf)
        }

        val res = engine.flattenDocumentDetailed(linkPdf)
        assertTrue(res.success)
        assertEquals(1, res.flattenedAnnotations)
        assertEquals(1, res.preservedAnnotations)

        PDDocument.load(linkPdf).use { doc ->
            val annots = doc.getPage(0).annotations
            assertEquals("Only the link annotation should remain", 1, annots.size)
            assertTrue(annots.single() is com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink)
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun testFlattenMissingAppearanceFallbackAndUnsupportedRetention() {
        val extPdf = tempFolder.newFile("flatten_missing_ap.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)

            // Third-party highlight without /AP stream
            val hlNoAp = PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT)
            hlNoAp.rectangle = PDRectangle(60f, 680f, 140f, 24f)
            hlNoAp.quadPoints = floatArrayOf(60f, 704f, 200f, 704f, 60f, 680f, 200f, 680f)
            hlNoAp.color = com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor(
                floatArrayOf(1f, 0.85f, 0.1f),
                com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE,
            )
            hlNoAp.constantOpacity = 0.5f
            page.annotations.add(hlNoAp)

            // Unsupported annotation subtype without /AP stream (must be retained, never silently deleted)
            val unsupported = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationFileAttachment()
            unsupported.rectangle = PDRectangle(300f, 680f, 24f, 24f)
            unsupported.contents = "Embedded spec"
            page.annotations.add(unsupported)

            doc.save(extPdf)
        }

        val res = engine.flattenDocumentDetailed(extPdf)
        assertTrue(res.success)
        assertEquals("Third-party highlight without /AP should be flattened via fallback", 1, res.flattenedAnnotations)
        assertEquals("Unsupported unrenderable annotation without /AP must be retained", 1, res.preservedAnnotations)

        PDDocument.load(extPdf).use { doc ->
            val page = doc.getPage(0)
            assertEquals(1, page.annotations.size)
            assertEquals("FileAttachment", page.annotations.single().subtype)

            // Verify fallback highlight was actually painted into page content
            val bitmap = com.tom_roush.pdfbox.rendering.PDFRenderer(doc).renderImage(0, 1f)
            val hlY = (page.cropBox.height - 692f).toInt()
            val pixel = bitmap.getPixel(120, hlY)
            assertTrue("Fallback highlight should render non-white pixels", pixel != android.graphics.Color.WHITE)
        }
    }

    @Test
    fun testUpdateInkAnnotationReplacesMatchingAnnotationAndHandlesEdgeCases() {
        val initialInk = PdfInkAnnotation(
            id = "ink_update_1",
            pageIndex = 0,
            paths = listOf(
                InkPath(
                    points = listOf(InkPoint(10f, 20f), InkPoint(50f, 60f)),
                    color = 0xFF0000FF.toInt(),
                    strokeWidth = 2f,
                ),
            ),
        )
        assertTrue("Initial ink add should succeed", engine.addInkAnnotation(testPdf, initialInk))

        // Valid replacement updates bounds/color/stroke width and preserves annotation count
        val updatedInk = PdfInkAnnotation(
            id = "ink_update_1",
            pageIndex = 0,
            paths = listOf(
                InkPath(
                    points = listOf(InkPoint(100f, 120f), InkPoint(220f, 260f)),
                    color = 0xFFFF0000.toInt(),
                    strokeWidth = 5f,
                ),
            ),
        )
        assertTrue("Updating existing ink annotation should succeed", engine.updateInkAnnotation(testPdf, updatedInk))

        PDDocument.load(testPdf).use { doc ->
            val annots = doc.getPage(0).annotations
            assertEquals("Page should still have exactly 1 ink annotation", 1, annots.size)
            assertEquals("mattar_ink_ink_update_1", annots.single().annotationName)
            assertEquals(100f - (5f * 0.65f + 4f), annots.single().rectangle.lowerLeftX, 1f)
        }

        // Empty paths returns false early without removing the existing annotation
        val emptyPathsInk = updatedInk.copy(paths = emptyList())
        assertFalse("Empty paths should return false", engine.updateInkAnnotation(testPdf, emptyPathsInk))

        // Invalid pageIndex returns false
        val badPageInk = updatedInk.copy(pageIndex = 99)
        assertFalse("Out-of-bounds pageIndex should return false", engine.updateInkAnnotation(testPdf, badPageInk))

        // Unknown annotation ID returns false
        val unknownIdInk = updatedInk.copy(id = "ink_does_not_exist")
        assertFalse("Unknown annotation ID should return false", engine.updateInkAnnotation(testPdf, unknownIdInk))

        PDDocument.load(testPdf).use { doc ->
            assertEquals("Existing ink annotation must remain intact after failed updates", 1, doc.getPage(0).annotations.size)
        }
    }
}
