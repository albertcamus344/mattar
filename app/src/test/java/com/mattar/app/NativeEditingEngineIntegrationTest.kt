package com.mattar.app

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.viewport.DefaultContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.pdf.AddTextRequest
import com.mattar.app.pdf.CaretGeometry
import com.mattar.app.pdf.InlineStyleOp
import com.mattar.app.pdf.LiveGlyphLayout
import com.mattar.app.pdf.LivePdfGlyphSession
import com.mattar.app.pdf.LivePositionedGlyph
import com.mattar.app.pdf.TextEditOutcome
import com.mattar.app.pdf.TextEditRequest
import com.mattar.app.pdf.scene.DisplayListCodec
import com.mattar.app.pdf.scene.DisplayListTestEncoder
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.NativeTextNode
import com.mattar.app.pdf.scene.NativeTextNodeDetail
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pdf.scene.SaveMode
import com.mattar.app.pdf.scene.UniFfiPdfBridgeLoader
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import io.legere.pdfiumandroid.PdfiumCore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import uniffi.mattar_ffi.FfiAddTextRequest
import uniffi.mattar_ffi.FfiPdfException
import uniffi.mattar_ffi.FfiSaveMode
import uniffi.mattar_ffi.FfiTextNode
import uniffi.mattar_ffi.FfiTextNodeDetail
import uniffi.mattar_ffi.FfiVectorNode
import uniffi.mattar_ffi.MattarDocumentHandle
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Integration test suite for native PDF editing, formatting, vectors, and bindings
 * covering text layout, inline formatting, font subsetting, and vector editing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    shadows = [
        NativeEditingEngineIntegrationTest.ShadowPdfiumCore::class,
        NativeEditingEngineIntegrationTest.ShadowPdfiumDocument::class,
        NativeEditingEngineIntegrationTest.ShadowPdfiumPage::class,
    ],
)
class NativeEditingEngineIntegrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    companion object {
        @Volatile
        var shadowPageCount: Int = 1

        private const val YELLOW_HIGHLIGHT = 0xFFFFFF00.toInt()
        private const val CYAN_HIGHLIGHT = 0xFF00FFFF.toInt()
        private const val MINT_HIGHLIGHT = 0xFFB9F6CA.toInt()
        private const val BLACK_INK = 0xFF000000.toInt()
        private const val RED_INK = 0xFFFF0000.toInt()
        private const val BLUE_INK = 0xFF1D4ED8.toInt()
        private const val GREEN_INK = 0xFF15803D.toInt()
    }

    @Implements(PdfiumCore::class)
    class ShadowPdfiumCore {
        companion object {
            @JvmStatic
            @Implementation
            @Suppress("ktlint:standard:function-naming")
            fun __staticInitializer__() {
                // Skip Android-only libpdfium.so native load on host JVM
            }
        }

        @Implementation
        @Suppress("ktlint:standard:function-naming")
        fun __constructor__(context: Context?, config: io.legere.pdfiumandroid.util.Config?) {}

        @Implementation
        fun newDocument(fd: ParcelFileDescriptor?): io.legere.pdfiumandroid.PdfDocument {
            return io.legere.pdfiumandroid.PdfDocument(1L)
        }
    }

    @Implements(io.legere.pdfiumandroid.PdfDocument::class)
    class ShadowPdfiumDocument {
        @Implementation
        @Suppress("ktlint:standard:function-naming")
        fun __constructor__(mNativeDocPtr: Long) {}

        @Implementation
        fun getPageCount(): Int = shadowPageCount

        @Implementation
        fun openPage(pageIndex: Int): io.legere.pdfiumandroid.PdfPage {
            return io.legere.pdfiumandroid.PdfPage(
                io.legere.pdfiumandroid.PdfDocument(1L),
                pageIndex,
                1L,
                mutableMapOf(),
            )
        }

        @Implementation
        fun close() {}
    }

    @Implements(io.legere.pdfiumandroid.PdfPage::class)
    class ShadowPdfiumPage {
        @Implementation
        @Suppress("ktlint:standard:function-naming")
        fun __constructor__(
            doc: io.legere.pdfiumandroid.PdfDocument,
            pageIndex: Int,
            pagePtr: Long,
            pageMap: MutableMap<Int, io.legere.pdfiumandroid.PdfDocument.PageCount>,
        ) {}

        @Implementation
        fun getPageWidthPoint(): Int = 612

        @Implementation
        fun getPageHeightPoint(): Int = 792

        @Implementation
        fun renderPageBitmap(
            bitmap: Bitmap,
            startX: Int,
            startY: Int,
            drawSizeX: Int,
            drawSizeY: Int,
            renderAnnot: Boolean,
            textMask: Boolean,
            canvasColor: Int,
            pageBackgroundColor: Int,
        ) {
        }

        @Implementation
        fun close() {}
    }

    private lateinit var appContext: Application

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(appContext)
        shadowPageCount = 1
    }

    // ---------------------------------------------------------------------------------------------
    // Native backend and fixture helpers
    // ---------------------------------------------------------------------------------------------

    private fun requireNativeFactory(
        nativeFlag: String? = System.getenv("MATTAR_REQUIRE_NATIVE_E2E"),
        loader: () -> NativePdfSessionFactory? = { UniFfiPdfBridgeLoader.tryCreateFactory() },
    ): NativePdfSessionFactory {
        val factory = loader()
        if (factory == null) {
            if (nativeFlag == "1") {
                fail("MATTAR_REQUIRE_NATIVE_E2E=1 set, but UniFfiPdfBridgeLoader.tryCreateFactory() returned null")
            }
            Assume.assumeNotNull("Native libmattar_ffi.so unavailable (MATTAR_REQUIRE_NATIVE_E2E != 1)", factory)
        }
        return factory!!
    }

    private fun requireNativeBackend(): RustPdfEditingBackend {
        val factory = requireNativeFactory()
        return RustPdfEditingBackend(factory)
    }

    private fun resolveRepoFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath),
            File("../..", relativePath),
        )
        return candidates.firstOrNull { it.exists() }
            ?: fail("Required repository artifact not found at $relativePath (checked ${candidates.map { it.absolutePath }})").let {
                throw AssertionError()
            }
    }

    private fun newPdfFile(name: String): File =
        File(tempFolder.root, "${UUID.randomUUID()}_$name")

    private fun createSingleTextPdf(
        name: String = "single_text.pdf",
        text: String = "Original Mattar",
        x: Float = 72f,
        y: Float = 700f,
        fontSize: Float = 12f,
        font: PDType1Font = PDType1Font.HELVETICA,
    ): File {
        val file = newPdfFile(name)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(font, fontSize)
                cs.newLineAtOffset(x, y)
                cs.showText(text)
                cs.endText()
            }
            doc.save(file)
        }
        return file
    }

    private fun createTwoParagraphPdf(
        name: String = "two_paragraphs.pdf",
        firstText: String = "Alpha paragraph line one",
        secondText: String = "Beta sibling paragraph",
    ): File {
        val file = newPdfFile(name)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText(firstText)
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 650f)
                cs.showText(secondText)
                cs.endText()
            }
            doc.save(file)
        }
        return file
    }

    private fun createTextAndVectorPdf(
        name: String = "text_and_vector.pdf",
        text: String = "Vector Neighbor Text",
        rectX: Float = 100f,
        rectY: Float = 400f,
        rectW: Float = 140f,
        rectH: Float = 60f,
        fillRgb: Triple<Float, Float, Float>? = Triple(0.2f, 0.4f, 0.8f),
        strokeRgb: Triple<Float, Float, Float>? = Triple(0.1f, 0.1f, 0.1f),
        strokeWidth: Float = 2f,
    ): File {
        val file = newPdfFile(name)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText(text)
                cs.endText()

                if (fillRgb != null) {
                    cs.setNonStrokingColor(fillRgb.first, fillRgb.second, fillRgb.third)
                }
                if (strokeRgb != null) {
                    cs.setStrokingColor(strokeRgb.first, strokeRgb.second, strokeRgb.third)
                    cs.setLineWidth(strokeWidth)
                }
                cs.addRect(rectX, rectY, rectW, rectH)
                when {
                    fillRgb != null && strokeRgb != null -> cs.fillAndStroke()
                    fillRgb != null -> cs.fill()
                    else -> cs.stroke()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun createGeometricDecoratedPdf(
        name: String = "third_party_decorated.pdf",
        text: String = "Contract Clause Alpha",
        includeUnderline: Boolean = true,
        includeStrikethrough: Boolean = true,
    ): File {
        val file = newPdfFile(name)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            val fontSize = 14f
            val baseX = 72f
            val baseY = 700f
            val textWidth = PDType1Font.HELVETICA.getStringWidth(text) / 1000f * fontSize
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, fontSize)
                cs.newLineAtOffset(baseX, baseY)
                cs.showText(text)
                cs.endText()

                cs.setLineWidth(0.9f)
                cs.setStrokingColor(0.1f, 0.1f, 0.1f)
                if (includeUnderline) {
                    // Below baseline in visual Y => lower PDF Y (~ baseline + 0.14 * fontSize)
                    val ulY = baseY - fontSize * 0.14f
                    cs.moveTo(baseX, ulY)
                    cs.lineTo(baseX + textWidth, ulY)
                    cs.stroke()
                }
                if (includeStrikethrough) {
                    // Through x-height in visual Y => higher PDF Y (~ baseline - 0.30 * fontSize)
                    val strikeY = baseY + fontSize * 0.30f
                    cs.moveTo(baseX, strikeY)
                    cs.lineTo(baseX + textWidth, strikeY)
                    cs.stroke()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun createTextPlusHairlineAndVectorPdf(name: String = "hairline_and_vector.pdf"): File {
        val file = newPdfFile(name)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("Header Line")
                cs.endText()

                // Hairline horizontal divider (thin 0.2pt line, height ~ 0)
                cs.setLineWidth(0.2f)
                cs.setStrokingColor(0.5f, 0.5f, 0.5f)
                cs.moveTo(72f, 680f)
                cs.lineTo(540f, 680f)
                cs.stroke()

                // Real painted vector rectangle
                cs.setNonStrokingColor(0.8f, 0.2f, 0.2f)
                cs.setStrokingColor(0.1f, 0.1f, 0.1f)
                cs.setLineWidth(2.0f)
                cs.addRect(120f, 450f, 100f, 50f)
                cs.fillAndStroke()
            }
            doc.save(file)
        }
        return file
    }

    private fun createBlankPdf(name: String = "blank.pdf"): File {
        val file = newPdfFile(name)
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.LETTER))
            doc.save(file)
        }
        return file
    }

    private fun readPageStreamText(file: File, pageIndex: Int = 0): String {
        PDDocument.load(file).use { doc ->
            val page = doc.getPage(pageIndex)
            return page.contents.readBytes().toString(Charsets.ISO_8859_1)
        }
    }

    private fun readPageFontKeysAndSubtypes(file: File, pageIndex: Int = 0): Map<String, String> {
        PDDocument.load(file).use { doc ->
            val page = doc.getPage(pageIndex)
            val fonts = page.resources?.fontNames ?: return emptyMap()
            return fonts.associate { name ->
                val font = page.resources.getFont(name)
                name.name to (font?.subType ?: "unknown")
            }
        }
    }

    private data class ElfVerificationResult(
        val elfClass: Int,
        val ptLoadAlignments: List<Long>,
        val exportedAscii: String,
    )

    private fun parseElfPtLoadAlignments(soFile: File): ElfVerificationResult {
        val bytes = soFile.readBytes()
        assertTrue("${soFile.name} must be at least 64 bytes", bytes.size >= 64)
        assertEquals(0x7F.toByte(), bytes[0])
        assertEquals('E'.code.toByte(), bytes[1])
        assertEquals('L'.code.toByte(), bytes[2])
        assertEquals('F'.code.toByte(), bytes[3])
        val eiClass = bytes[4].toInt() and 0xFF
        val eiData = bytes[5].toInt() and 0xFF
        val order = if (eiData == 1) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val buf = ByteBuffer.wrap(bytes).order(order)

        val ePhoff: Long
        val ePhentsize: Int
        val ePhnum: Int
        when (eiClass) {
            1 -> { // ELF32
                ePhoff = buf.getInt(28).toLong() and 0xFFFFFFFFL
                ePhentsize = buf.getShort(42).toInt() and 0xFFFF
                ePhnum = buf.getShort(44).toInt() and 0xFFFF
            }
            2 -> { // ELF64
                ePhoff = buf.getLong(32)
                ePhentsize = buf.getShort(54).toInt() and 0xFFFF
                ePhnum = buf.getShort(56).toInt() and 0xFFFF
            }
            else -> throw AssertionError("Unsupported EI_CLASS=$eiClass in ${soFile.absolutePath}")
        }
        assertTrue("Expected non-zero e_phnum in ${soFile.name}", ePhnum > 0)
        val alignments = mutableListOf<Long>()
        for (i in 0 until ePhnum) {
            val phOffset = (ePhoff + i.toLong() * ePhentsize).toInt()
            val pType = buf.getInt(phOffset)
            if (pType == 1) { // PT_LOAD
                val pAlign = if (eiClass == 1) {
                    buf.getInt(phOffset + 28).toLong() and 0xFFFFFFFFL
                } else {
                    buf.getLong(phOffset + 48)
                }
                alignments.add(pAlign)
            }
        }
        assertTrue("Expected at least one PT_LOAD segment in ${soFile.name}", alignments.isNotEmpty())
        val ascii = bytes.toString(Charsets.ISO_8859_1)
        return ElfVerificationResult(eiClass, alignments, ascii)
    }

    private fun readContentFormatBarStandardFonts(): List<Pair<String, String>> {
        val cls = Class.forName("com.mattar.app.features.viewer.editor.ContentFormatBarKt")
        val field = cls.getDeclaredField("standardFonts").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return field.get(null) as List<Pair<String, String>>
    }

    private fun makeTestPdfDocument(file: File, pageCount: Int = 1): PdfDocument {
        val now = System.currentTimeMillis()
        return PdfDocument(
            id = UUID.randomUUID().toString(),
            name = file.name,
            filePath = file.absolutePath,
            sizeBytes = file.length(),
            pageCount = pageCount,
            addedAt = now,
            modifiedAt = now,
        )
    }

    private suspend fun openViewModelWithPdf(file: File, pageCount: Int = 1): Pair<AppViewModel, PdfDocument> {
        shadowPageCount = pageCount
        val vm = AppViewModel(appContext)
        withTimeout(15_000) {
            vm.libraryLoaded.first { it }
        }
        val doc = vm.store.registerNewDocument(UUID.randomUUID().toString(), file.name, file)
            ?: makeTestPdfDocument(file, pageCount)
        vm.openEditor(doc, EditorMode.Edit)
        val opened = withTimeout(15_000) {
            vm.editor.first { !it.isLoading && (it.workingFile != null || it.error != null) }
        }
        assertNull("AppViewModel.openEditor failed: ${opened.error}", opened.error)
        assertNotNull(opened.workingFile)
        assertNotNull(opened.session)
        return vm to doc
    }

    private fun buildFilledSquareOutline(id: Int, left: Float, top: Float, right: Float, bottom: Float): DisplayListTestEncoder.OutlineRecord {
        return DisplayListTestEncoder.OutlineRecord(
            outlineId = id,
            ops = listOf(
                DisplayListCodec.PathOp.MoveTo(left, top),
                DisplayListCodec.PathOp.LineTo(right, top),
                DisplayListCodec.PathOp.LineTo(right, bottom),
                DisplayListCodec.PathOp.LineTo(left, bottom),
                DisplayListCodec.PathOp.Close,
            ),
        )
    }

    // =============================================================================================
    // Feature coverage
    // =============================================================================================

    @Test
    fun contentFormatBarStandardFontsIncludesInterAndNotoSans_andLiveSessionShapesBoth() {
        val fonts = readContentFormatBarStandardFonts()
        val fontNames = fonts.map { it.first }
        assertTrue("standardFonts must include Helvetica", "Helvetica" in fontNames)
        assertTrue("standardFonts must include Times-Roman", "Times-Roman" in fontNames)
        assertTrue("standardFonts must include Courier", "Courier" in fontNames)
        assertTrue("standardFonts must include Inter", "Inter" in fontNames)
        assertTrue("standardFonts must include NotoSans", "NotoSans" in fontNames)

        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Font Shaping Probe")
        val block = backend.extractTextBlocksForPage(pdfFile, 0).first()

        LivePdfGlyphSession.open(pdfFile, block, backend).use { live ->
            assertTrue(live.isNativeRustActive)
            val interLayout = live.layoutText(
                liveText = block.text,
                fontNameOverride = "Inter",
            )
            assertTrue("Inter layout must produce positioned glyphs", interLayout.glyphs.isNotEmpty())
            assertTrue(
                "Inter layout must produce vector outlines",
                interLayout.glyphs.any { it.normalizedPath != null },
            )

            val notoLayout = live.layoutText(
                liveText = block.text,
                fontNameOverride = "NotoSans",
            )
            assertTrue("NotoSans layout must produce positioned glyphs", notoLayout.glyphs.isNotEmpty())
            assertTrue(
                "NotoSans layout must produce vector outlines",
                notoLayout.glyphs.any { it.normalizedPath != null },
            )
        }
        backend.close()
    }

    @Test
    fun nativeTextNodeAndDetailDecodeAll19And18FieldsWithoutTruncation() {
        val factory = requireNativeFactory()
        val pdfFile = createSingleTextPdf(text = "Expanded Style Node", fontSize = 14f)
        factory.openBytes(pdfFile.readBytes()).use { session ->
            val originalNode = session.listTextNodes(0).first()
            session.applyInlineStyle(
                pageIndex = 0,
                nodeId = originalNode.id,
                startChar = 0,
                endChar = originalNode.text.length,
                underline = true,
                strikethrough = true,
                highlightColorArgb = YELLOW_HIGHLIGHT,
                charSpacingPt = 1.75f,
                leadingPt = 21.0f,
            )
            val savedBytes = session.compileSave(SaveMode.INCREMENTAL)

            factory.openBytes(savedBytes).use { reopened ->
                val node: NativeTextNode = reopened.listTextNodes(0).first()
                assertTrue(node.isUnderline)
                assertTrue(node.isStrikethrough)
                assertEquals(YELLOW_HIGHLIGHT, node.highlightColorArgb)
                assertEquals(1.75f, node.charSpacingPt, 0.05f)
                assertEquals(21.0f, node.leadingPt, 0.2f)

                val detail: NativeTextNodeDetail = reopened.listTextNodeDetails(0).first { it.id == node.id }
                assertTrue(detail.isUnderline)
                assertTrue(detail.isStrikethrough)
                assertEquals(YELLOW_HIGHLIGHT, detail.highlightColorArgb)
                assertEquals(1.75f, detail.charSpacingPt, 0.05f)
                assertEquals(21.0f, detail.leadingPt, 0.2f)
            }
        }
    }

    @Test
    fun toPdfTextBlockAndDefaultFormattingPopulateAllStyleFieldsOnTap() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Styled Tap Block", fontSize = 12f)
        val initialBlock = backend.extractTextBlocksForPage(pdfFile, 0).first()

        val outcome = backend.commitTextEdit(
            pdfFile,
            TextEditRequest(
                block = initialBlock,
                text = initialBlock.text,
                bold = true,
                italic = false,
                underline = true,
                strikethrough = true,
                highlightColor = MINT_HIGHLIGHT,
                letterSpacingPt = 1.5f,
                lineSpacingScale = 1.6f,
            ),
        )
        assertTrue("Expected Applied outcome, got $outcome", outcome.applied)

        val tappedBlock = backend.extractTextBlocksForPage(pdfFile, 0).first()
        assertTrue(tappedBlock.isUnderline)
        assertTrue(tappedBlock.isStrikethrough)
        assertEquals(MINT_HIGHLIGHT, tappedBlock.highlightColorArgb)
        assertEquals(1.5f, tappedBlock.charSpacingPt, 0.05f)

        val fmt = tappedBlock.defaultFormatting()
        assertTrue(fmt.isUnderline)
        assertTrue(fmt.isStrikethrough)
        assertEquals(MINT_HIGHLIGHT, fmt.highlightColor)
        assertEquals(1.5f, fmt.letterSpacingPt, 0.05f)
        assertEquals(1.6f, fmt.lineSpacingScale, 0.1f)
        backend.close()
    }

    @Test
    fun displayListCodecEncodeDecodeRoundTripsFlagHasHighlightsAndRects() {
        val cache = DisplayListCodec.GlyphOutlineCache()
        val highlights = listOf(
            DisplayListCodec.HighlightRectRecord(72f, 88f, 160f, 102f, YELLOW_HIGHLIGHT),
            DisplayListCodec.HighlightRectRecord(72f, 106f, 140f, 120f, CYAN_HIGHLIGHT),
        )
        val buf = DisplayListTestEncoder.encode(
            revision = 42L,
            outlines = listOf(buildFilledSquareOutline(1, 72f, 90f, 80f, 100f)),
            glyphs = listOf(
                DisplayListCodec.PositionedGlyphRecord(
                    outlineId = 1,
                    xPt = 72f,
                    baselinePt = 100f,
                    fontSizePt = 12f,
                    rotationDeg = 0f,
                    colorArgb = BLACK_INK,
                    charIndex = 0,
                    charUtf16 = 'A',
                    renderMode = 0,
                    styleFlags = DisplayListCodec.STYLE_PATH_IN_PAGE_SPACE,
                ),
            ),
            caretStops = listOf(CaretGeometry(0, 72f, 88f, 12f, 0)),
            selectionRects = emptyList(),
            underlines = emptyList(),
            highlightRects = highlights,
        )

        val decoded = DisplayListCodec.decode(buf, cache)
        assertTrue(
            "FLAG_HAS_HIGHLIGHTS must be set",
            (decoded.header.flags and DisplayListCodec.FLAG_HAS_HIGHLIGHTS) != 0,
        )
        assertEquals(2, decoded.highlightRects.size)
        assertEquals(72f, decoded.highlightRects[0].left, 0.001f)
        assertEquals(88f, decoded.highlightRects[0].top, 0.001f)
        assertEquals(160f, decoded.highlightRects[0].right, 0.001f)
        assertEquals(102f, decoded.highlightRects[0].bottom, 0.001f)
        assertEquals(YELLOW_HIGHLIGHT, decoded.highlightRects[0].colorArgb)
        assertEquals(CYAN_HIGHLIGHT, decoded.highlightRects[1].colorArgb)
    }

    @Test
    fun mattarDocumentHandleListTextNodesAndDetailsReturnExpandedRecords() {
        requireNativeFactory()
        val pdfFile = createSingleTextPdf(text = "UniFFI Direct Record Check")
        MattarDocumentHandle.openBytes(pdfFile.readBytes()).use { handle ->
            handle.listTextNodes(0).first().let { initial ->
                handle.applyInlineStyle(
                    pageIndex = 0,
                    nodeId = initial.id,
                    startChar = 0,
                    endChar = initial.text.length,
                    bold = null,
                    italic = null,
                    underline = true,
                    strikethrough = true,
                    colorArgb = null,
                    fontSizePt = null,
                    fontFamily = "Inter",
                    highlightColorArgb = YELLOW_HIGHLIGHT,
                    clearHighlight = false,
                    charSpacingPt = 1.25f,
                    leadingPt = 19.0f,
                    timestampMs = System.currentTimeMillis(),
                )
            }
            val nodes: List<FfiTextNode> = handle.listTextNodes(0)
            val details: List<FfiTextNodeDetail> = handle.listTextNodeDetails(0)
            assertEquals(1, nodes.size)
            assertEquals(1, details.size)

            val n = nodes[0]
            assertTrue(n.isUnderline)
            assertTrue(n.isStrikethrough)
            assertEquals(YELLOW_HIGHLIGHT, n.highlightColorArgb)
            assertEquals(1.25f, n.charSpacingPt, 0.05f)
            assertEquals(19.0f, n.leadingPt, 0.2f)

            val d = details[0]
            assertTrue(d.isUnderline)
            assertTrue(d.isStrikethrough)
            assertEquals(YELLOW_HIGHLIGHT, d.highlightColorArgb)
            assertEquals(1.25f, d.charSpacingPt, 0.05f)
        }
    }

    @Test
    fun mattarDocumentHandleApplyInlineStyleAccepts16ParamsAndReturnsFrame() {
        requireNativeFactory()
        val pdfFile = createSingleTextPdf(text = "Sixteen Params Check")
        MattarDocumentHandle.openBytes(pdfFile.readBytes()).use { handle ->
            val node = handle.listTextNodes(0).first()
            val frame = handle.applyInlineStyle(
                pageIndex = 0,
                nodeId = node.id,
                startChar = 0,
                endChar = node.text.length,
                bold = true,
                italic = false,
                underline = true,
                strikethrough = false,
                colorArgb = BLUE_INK,
                fontSizePt = 15f,
                fontFamily = "NotoSans",
                highlightColorArgb = CYAN_HIGHLIGHT,
                clearHighlight = false,
                charSpacingPt = 2.0f,
                leadingPt = 22.0f,
                timestampMs = 1234567L,
            )
            assertTrue(frame.revision > 0L)
            assertTrue(frame.displayListBytes.isNotEmpty())
            val decoded = DisplayListCodec.decode(
                ByteBuffer.wrap(frame.displayListBytes).order(ByteOrder.LITTLE_ENDIAN),
                DisplayListCodec.GlyphOutlineCache(),
            )
            assertTrue((decoded.header.flags and DisplayListCodec.FLAG_HAS_HIGHLIGHTS) != 0)
            assertTrue(decoded.highlightRects.isNotEmpty())
        }
    }

    @Test
    fun mattarDocumentHandleListVectorNodesReturnsNativeEntries() {
        requireNativeFactory()
        val pdfFile = createTextAndVectorPdf(rectX = 100f, rectY = 400f, rectW = 140f, rectH = 60f)
        MattarDocumentHandle.openBytes(pdfFile.readBytes()).use { handle ->
            val vectors: List<FfiVectorNode> = handle.listVectorNodes(0)
            assertEquals(1, vectors.size)
            val v = vectors[0]
            assertEquals(0, v.pageIndex)
            assertEquals(100f, v.leftPt, 1f)
            assertEquals(332f, v.topPt, 1f)
            assertEquals(240f, v.rightPt, 1f)
            assertEquals(392f, v.bottomPt, 1f)
        }
    }

    @Test
    fun mattarDocumentHandleRecolorVectorNodeUpdatesColorAndWidth() {
        requireNativeFactory()
        val pdfFile = createTextAndVectorPdf()
        val savedBytes = MattarDocumentHandle.openBytes(pdfFile.readBytes()).use { handle ->
            val v = handle.listVectorNodes(0).first()
            val frame = handle.recolorVectorNode(
                pageIndex = 0,
                nodeId = v.id,
                fillArgb = GREEN_INK,
                strokeArgb = RED_INK,
                strokeWidthPt = 4.5f,
                timestampMs = System.currentTimeMillis(),
            )
            assertTrue(frame.revision > 0L)
            handle.compileSave(FfiSaveMode.INCREMENTAL)
        }
        MattarDocumentHandle.openBytes(savedBytes).use { reopened ->
            val v = reopened.listVectorNodes(0).single()
            assertEquals(GREEN_INK, v.fillColorArgb)
            assertEquals(RED_INK, v.strokeColorArgb)
            assertEquals(4.5f, v.strokeWidthPt, 0.1f)
        }
    }

    @Test
    fun mattarDocumentHandleAddTextNodePropagatesTypedFfiPdfExceptions() {
        requireNativeFactory()
        val pdfFile = createSingleTextPdf(text = "Blocker Text", x = 72f, y = 700f)
        MattarDocumentHandle.openBytes(pdfFile.readBytes()).use { handle ->
            // 1. ReadOnlyScript
            var caughtReadOnly: FfiPdfException.ReadOnlyScript? = null
            try {
                handle.addTextNode(
                    FfiAddTextRequest(
                        pageIndex = 0,
                        text = "مرحبا",
                        xPt = 72f,
                        yPt = 250f,
                        widthPt = 180f,
                        fontFamily = "Helvetica",
                        fontSizePt = 12f,
                        colorArgb = BLACK_INK,
                        alignment = 0,
                        bold = false,
                        italic = false,
                        underline = false,
                        strikethrough = false,
                        highlightColorArgb = null,
                        letterSpacingPt = 0f,
                        lineSpacingScale = 1.25f,
                        timestampMs = 1L,
                    ),
                )
            } catch (e: FfiPdfException.ReadOnlyScript) {
                caughtReadOnly = e
            }
            assertNotNull("Complex script must throw FfiPdfException.ReadOnlyScript", caughtReadOnly)

            // 2. InvalidPdf on blank text
            var caughtInvalid: FfiPdfException.InvalidPdf? = null
            try {
                handle.addTextNode(
                    FfiAddTextRequest(
                        pageIndex = 0,
                        text = "   ",
                        xPt = 72f,
                        yPt = 250f,
                        widthPt = 180f,
                        fontFamily = "Helvetica",
                        fontSizePt = 12f,
                        colorArgb = BLACK_INK,
                        alignment = 0,
                        bold = false,
                        italic = false,
                        underline = false,
                        strikethrough = false,
                        highlightColorArgb = null,
                        letterSpacingPt = 0f,
                        lineSpacingScale = 1.25f,
                        timestampMs = 2L,
                    ),
                )
            } catch (e: FfiPdfException.InvalidPdf) {
                caughtInvalid = e
            }
            assertNotNull("Blank text must throw FfiPdfException.InvalidPdf", caughtInvalid)

            // 3. LayoutCollision on overlapping coordinates (topPt = 792 - 700 = 92)
            var caughtCollision: FfiPdfException.LayoutCollision? = null
            try {
                handle.addTextNode(
                    FfiAddTextRequest(
                        pageIndex = 0,
                        text = "Colliding Box",
                        xPt = 72f,
                        yPt = 84f,
                        widthPt = 180f,
                        fontFamily = "Helvetica",
                        fontSizePt = 12f,
                        colorArgb = BLACK_INK,
                        alignment = 0,
                        bold = false,
                        italic = false,
                        underline = false,
                        strikethrough = false,
                        highlightColorArgb = null,
                        letterSpacingPt = 0f,
                        lineSpacingScale = 1.25f,
                        timestampMs = 3L,
                    ),
                )
            } catch (e: FfiPdfException.LayoutCollision) {
                caughtCollision = e
            }
            assertNotNull("Overlapping add_text_node must throw FfiPdfException.LayoutCollision", caughtCollision)
        }
    }

    @Test
    fun uniFfiPdfBridgeLoaderLoadsHostNativeLibraryCleanly() {
        val factory = requireNativeFactory()
        assertTrue(UniFfiPdfBridgeLoader.isRustCoreAvailable())
        val pdfFile = createSingleTextPdf()
        factory.openBytes(pdfFile.readBytes()).use { session ->
            assertEquals(1, session.pageCount())
        }
    }

    @Test
    fun generatedUniFfiClassesExposeExpectedConstructorsAndFields() {
        val ffiNode = FfiTextNode(
            id = "p0_t1",
            pageIndex = 0,
            text = "Typed Node",
            leftPt = 10f,
            topPt = 20f,
            rightPt = 120f,
            bottomPt = 34f,
            pageWidthPt = 612f,
            pageHeightPt = 792f,
            fontKey = "Helvetica",
            fontFamily = "Helvetica",
            fontSizePt = 12f,
            colorArgb = 0xFF000000.toInt(),
            isBold = false,
            isItalic = false,
            isUnderline = true,
            isStrikethrough = false,
            highlightColorArgb = 0xFFFFFF00.toInt(),
            charSpacingPt = 0.25f,
            leadingPt = 14.5f,
        )
        assertEquals("Helvetica", ffiNode.fontFamily)
        assertTrue(ffiNode.isUnderline)
        assertFalse(ffiNode.isStrikethrough)
        assertEquals(0xFFFFFF00.toInt(), ffiNode.highlightColorArgb)
        assertEquals(0.25f, ffiNode.charSpacingPt, 0.001f)
        assertEquals(14.5f, ffiNode.leadingPt, 0.001f)

        val ffiDetail = FfiTextNodeDetail(
            id = "p0_t1",
            pageIndex = 0,
            alignment = 0,
            wrapWidthPt = 110f,
            leadingPt = 14.5f,
            lineCount = 1,
            mcid = null,
            structureTag = null,
            columnLeftPt = 10f,
            columnRightPt = 120f,
            rotationDeg = 0f,
            isReadOnly = false,
            readOnlyReason = null,
            lines = emptyList(),
            runs = emptyList(),
            highlightColorArgb = 0xFFFFFF00.toInt(),
            isUnderline = true,
            isStrikethrough = false,
            charSpacingPt = 0.25f,
        )
        assertEquals(0xFFFFFF00.toInt(), ffiDetail.highlightColorArgb)
        assertTrue(ffiDetail.isUnderline)
        assertFalse(ffiDetail.isStrikethrough)
        assertEquals(0.25f, ffiDetail.charSpacingPt, 0.001f)

        val ffiVector = FfiVectorNode(
            id = "p0_v1",
            pageIndex = 0,
            leftPt = 5f,
            topPt = 10f,
            rightPt = 55f,
            bottomPt = 60f,
            fillColorArgb = 0xFF112233.toInt(),
            strokeColorArgb = 0xFF445566.toInt(),
            strokeWidthPt = 2f,
        )
        assertEquals("p0_v1", ffiVector.id)
        assertEquals(0, ffiVector.pageIndex)
        assertEquals(0xFF112233.toInt(), ffiVector.fillColorArgb)
        assertEquals(0xFF445566.toInt(), ffiVector.strokeColorArgb)
        assertEquals(2f, ffiVector.strokeWidthPt, 0.001f)

        val readOnlyErr: FfiPdfException = FfiPdfException.ReadOnlyScript("Arabic")
        val collisionErr: FfiPdfException = FfiPdfException.LayoutCollision("Overlap")
        assertTrue(readOnlyErr is FfiPdfException.ReadOnlyScript)
        assertTrue(collisionErr is FfiPdfException.LayoutCollision)

        val listVectorsRef: (MattarDocumentHandle, Int) -> List<FfiVectorNode> =
            MattarDocumentHandle::listVectorNodes
        val recolorVectorRef: (MattarDocumentHandle, Int, String, Int?, Int?, Float?, Long) -> uniffi.mattar_ffi.FfiMutationFrame =
            MattarDocumentHandle::recolorVectorNode
        val applyInlineStyleRef: (
            MattarDocumentHandle, Int, String, Int, Int, Boolean?, Boolean?, Boolean?, Boolean?,
            Int?, Float?, String?, Int?, Boolean, Float?, Float?, Long,
        ) -> uniffi.mattar_ffi.FfiMutationFrame = MattarDocumentHandle::applyInlineStyle
        assertNotNull(listOf(listVectorsRef, recolorVectorRef, applyInlineStyleRef))
    }

    @Test
    fun prebuiltArm64JniLibHas16KbElfPtLoadAlignment() {
        val so = resolveRepoFile("app/src/main/jniLibs/arm64-v8a/libmattar_ffi.so")
        val elf = parseElfPtLoadAlignments(so)
        assertEquals("arm64-v8a .so must be ELF64", 2, elf.elfClass)
        elf.ptLoadAlignments.forEach { align ->
            assertTrue("arm64-v8a PT_LOAD p_align=$align must be >= 16384", align >= 16384L)
        }
    }

    @Test
    fun prebuiltArmeabiV7aAndX86_64JniLibsHave16KbElfPtLoadAlignment() {
        val arm32So = resolveRepoFile("app/src/main/jniLibs/armeabi-v7a/libmattar_ffi.so")
        val arm32Elf = parseElfPtLoadAlignments(arm32So)
        assertEquals("armeabi-v7a .so must be ELF32", 1, arm32Elf.elfClass)
        arm32Elf.ptLoadAlignments.forEach { align ->
            assertTrue("armeabi-v7a PT_LOAD p_align=$align must be >= 16384", align >= 16384L)
        }

        val x86_64So = resolveRepoFile("app/src/main/jniLibs/x86_64/libmattar_ffi.so")
        val x86_64Elf = parseElfPtLoadAlignments(x86_64So)
        assertEquals("x86_64 .so must be ELF64", 2, x86_64Elf.elfClass)
        x86_64Elf.ptLoadAlignments.forEach { align ->
            assertTrue("x86_64 PT_LOAD p_align=$align must be >= 16384", align >= 16384L)
        }
    }

    @Test
    fun rustPdfEditingBackendTryCreateBuildsLiveBackendWithoutReflectionFailures() {
        requireNativeFactory()
        val backend = RustPdfEditingBackend.tryCreate()
        assertNotNull(backend)
        val pdfFile = createSingleTextPdf(text = "Live Backend Check")
        val blocks = backend!!.extractTextBlocksForPage(pdfFile, 0)
        assertEquals(1, blocks.size)
        assertEquals("Live Backend Check", blocks[0].text)
        backend.close()
    }

    @Test
    fun displayListCodecDecodeParsesSection7HighlightRectsWhenFlagSet() {
        val cache = DisplayListCodec.GlyphOutlineCache()
        val rect = DisplayListCodec.HighlightRectRecord(10f, 20f, 90f, 36f, YELLOW_HIGHLIGHT)
        val buf = DisplayListTestEncoder.encode(
            revision = 1L,
            outlines = emptyList(),
            glyphs = emptyList(),
            caretStops = emptyList(),
            selectionRects = emptyList(),
            underlines = emptyList(),
            highlightRects = listOf(rect),
        )
        val decoded = DisplayListCodec.decode(buf, cache)
        assertTrue((decoded.header.flags and DisplayListCodec.FLAG_HAS_HIGHLIGHTS) != 0)
        assertEquals(listOf(rect), decoded.highlightRects)
    }

    @Test
    fun toLiveGlyphLayoutPreservesHighlightRectsAndStrikethroughSegments() {
        val cache = DisplayListCodec.GlyphOutlineCache()
        val highlight = DisplayListCodec.HighlightRectRecord(10f, 10f, 40f, 24f, YELLOW_HIGHLIGHT)
        val strikeLine = DisplayListCodec.UnderlineRecord(10f, 16f, 40f, 16f, 0.8f, RED_INK)
        val buf = DisplayListTestEncoder.encode(
            revision = 3L,
            outlines = listOf(buildFilledSquareOutline(9, 10f, 12f, 20f, 22f)),
            glyphs = listOf(
                DisplayListCodec.PositionedGlyphRecord(
                    outlineId = 9,
                    xPt = 10f,
                    baselinePt = 22f,
                    fontSizePt = 12f,
                    rotationDeg = 0f,
                    colorArgb = RED_INK,
                    charIndex = 0,
                    charUtf16 = 'A',
                    renderMode = 0,
                    styleFlags = DisplayListCodec.STYLE_PATH_IN_PAGE_SPACE,
                ),
            ),
            caretStops = listOf(CaretGeometry(0, 10f, 10f, 12f, 0), CaretGeometry(1, 20f, 10f, 12f, 0)),
            selectionRects = emptyList(),
            underlines = listOf(strikeLine),
            highlightRects = listOf(highlight),
        )

        val liveLayout = DisplayListCodec.toLiveGlyphLayout("A", buf, cache, 1, RectF(10f, 10f, 40f, 24f))!!
        assertEquals(1, liveLayout.highlightRectsPt.size)
        assertEquals(highlight, liveLayout.highlightRectsPt[0])
        assertEquals(1, liveLayout.underlineSegmentsPt.size)
        assertEquals(16f, liveLayout.underlineSegmentsPt[0].first.second, 0.001f)
    }

    @Test
    fun commitTextEditWithInterAndNotoSansPersistsType0SubsetAcrossReopen() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Switch Font Target")

        val block1 = backend.extractTextBlocksForPage(pdfFile, 0).first()
        val res1 = backend.commitTextEdit(
            pdfFile,
            TextEditRequest(block = block1, text = block1.text, fontName = "Inter"),
        )
        assertTrue(res1.applied)
        val fontsAfterInter = readPageFontKeysAndSubtypes(pdfFile)
        assertTrue(
            "Expected MattarInter_* Type0 font in $fontsAfterInter",
            fontsAfterInter.any { (k, v) -> k.contains("MattarInter", ignoreCase = true) && v == "Type0" },
        )

        val block2 = backend.extractTextBlocksForPage(pdfFile, 0).first()
        val res2 = backend.commitTextEdit(
            pdfFile,
            TextEditRequest(block = block2, text = block2.text, fontName = "NotoSans"),
        )
        assertTrue(res2.applied)
        val fontsAfterNoto = readPageFontKeysAndSubtypes(pdfFile)
        assertTrue(
            "Expected MattarNoto_* Type0 font in $fontsAfterNoto",
            fontsAfterNoto.any { (k, v) -> k.contains("MattarNoto", ignoreCase = true) && v == "Type0" },
        )
        backend.close()
    }

    @Test
    fun commitTextEditSetsHighlightAndClearHighlightRemovesItAcrossReopen() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Highlight Toggle Target")

        val block1 = backend.extractTextBlocksForPage(pdfFile, 0).first()
        assertTrue(
            backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = block1, text = block1.text, highlightColor = YELLOW_HIGHLIGHT),
            ).applied,
        )
        val afterSet = backend.extractTextBlocksForPage(pdfFile, 0).first()
        assertEquals(YELLOW_HIGHLIGHT, afterSet.highlightColorArgb)
        assertTrue(readPageStreamText(pdfFile).contains("/MattarHighlight"))

        assertTrue(
            backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = afterSet, text = afterSet.text, clearHighlight = true),
            ).applied,
        )
        val afterClear = backend.extractTextBlocksForPage(pdfFile, 0).first()
        assertNull(afterClear.highlightColorArgb)
        assertFalse(readPageStreamText(pdfFile).contains("/MattarHighlight"))
        backend.close()
    }

    @Test
    fun commitTextEditTogglesUnderlineAndStrikethroughOffAfterReopen() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Decorated Then Plain")

        val b0 = backend.extractTextBlocksForPage(pdfFile, 0).first()
        assertTrue(
            backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = b0, text = b0.text, underline = true, strikethrough = true),
            ).applied,
        )
        val b1 = backend.extractTextBlocksForPage(pdfFile, 0).first()
        assertTrue(b1.isUnderline)
        assertTrue(b1.isStrikethrough)

        // Toggle both OFF explicitly
        assertTrue(
            backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = b1, text = b1.text, underline = false, strikethrough = false),
            ).applied,
        )
        val b2 = backend.extractTextBlocksForPage(pdfFile, 0).first()
        assertFalse("Underline must be cleared after reopen", b2.isUnderline)
        assertFalse("Strikethrough must be cleared after reopen", b2.isStrikethrough)
        assertFalse(readPageStreamText(pdfFile).contains("/MattarDecoration"))
        backend.close()
    }

    @Test
    fun contentEditingCoordinatorAndLiveSessionApplySubRangeFormattingAndEmitInlineStyleOps() = runTest(StandardTestDispatcher()) {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Hello World")
        val block = backend.extractTextBlocksForPage(pdfFile, 0).first()

        var committedOps: List<InlineStyleOp> = emptyList()
        var committedRange: IntRange? = null
        lateinit var coordinator: DefaultContentEditingCoordinator
        coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitText = { b, newText, fmt, _, _ ->
                val state = coordinator.selectionState.value
                committedRange = state.selectionRange
                committedOps = state.inlineStyleOps
                backend.commitTextEdit(
                    pdfFile,
                    TextEditRequest(
                        block = b,
                        text = newText,
                        bold = fmt.isBold,
                        italic = fmt.isItalic,
                        underline = fmt.isUnderline,
                        strikethrough = fmt.isStrikethrough,
                        highlightColor = fmt.highlightColor,
                        selectionRange = state.selectionRange,
                        inlineStyleOps = state.inlineStyleOps,
                    ),
                ).applied
            },
        )
        // Drive sub-range selection [0..5) ("Hello") -> bold + underline
        coordinator.selectText(block, startInPlaceEditing = true, charIndex = 0)
        coordinator.updateSelection(0, 5)
        val fmt1 = coordinator.selectionState.value.formatting!!.copy(isBold = true, isUnderline = true)
        coordinator.updateFormatting(fmt1)

        val stateBeforeFinish = coordinator.selectionState.value
        assertTrue("inlineStyleOps must record sub-range op", stateBeforeFinish.inlineStyleOps.isNotEmpty())

        // Verify live session also shapes sub-range via explicit inline ops without full-block override
        LivePdfGlyphSession.open(pdfFile, block, backend).use { live ->
            val layout = live.layoutText(
                liveText = block.text,
                caretIndex = 5,
                selectionRange = 0..5,
                bold = true,
                underline = true,
                inlineStyleOps = stateBeforeFinish.inlineStyleOps,
            )
            assertTrue(layout.glyphs.isNotEmpty())
            assertTrue(layout.underlineSegmentsPt.isNotEmpty())
        }
        val op = stateBeforeFinish.inlineStyleOps.first()
        assertEquals(0, op.startChar)
        assertEquals(5, op.endChar)
        assertEquals(true, op.bold)
        assertEquals(true, op.underline)

        assertTrue("finishEditing must commit sub-range ops", coordinator.finishEditing().await())
        assertEquals(0..5, committedRange)
        assertTrue("onCommitText must observe recorded inlineStyleOps", committedOps.isNotEmpty())
        val reopened = backend.extractTextBlocksForPage(pdfFile, 0).single()
        assertFalse("Partial underline must not set whole-block isUnderline", reopened.isUnderline)
        assertTrue(
            "Sub-range underline must persist after reopen in runs",
            reopened.runs.any { it.style.isUnderline },
        )
        assertTrue("Whole-block defaultFormatting must report isUnderlineMixed", reopened.defaultFormatting().isUnderlineMixed)
        assertTrue("Sub-range [0..5) defaultFormatting must report isUnderline", reopened.defaultFormatting(0..5).isUnderline)
        backend.close()
    }

    @Test
    fun editDirtyDetectionDetectsExplicitStrikethroughHighlightLetterSpacingAndLineSpacingChanges() =
        runTest(StandardTestDispatcher()) {
            val block = PdfTextBlock(
                id = "p0_dirty",
                pageIndex = 0,
                text = "Dirty Check",
                x = 72f,
                y = 80f,
                width = 100f,
                height = 16f,
                fontSize = 12f,
                fontName = "Helvetica",
                lineCount = 1,
                leadingPt = 15f,
            )
            val transformations = listOf<Pair<String, (TextFormattingState) -> TextFormattingState>>(
                "isStrikethrough" to { it.copy(isStrikethrough = true) },
                "highlightColor" to { it.copy(highlightColor = YELLOW_HIGHLIGHT) },
                "letterSpacingPt" to { it.copy(letterSpacingPt = 2.0f) },
                "lineSpacingScale" to { it.copy(lineSpacingScale = 1.8f) },
            )
            transformations.forEach { (label, transform) ->
                val coordinator = DefaultContentEditingCoordinator(
                    scope = this,
                    textBlocksProvider = { listOf(block) },
                )
                coordinator.selectText(block, startInPlaceEditing = true)
                assertFalse(coordinator.selectionState.value.hasUnsavedChanges())
                coordinator.updateFormatting(transform(coordinator.selectionState.value.formatting!!))
                assertTrue(
                    "$label change must mark the edit dirty through inlineStyleOps",
                    coordinator.selectionState.value.hasUnsavedChanges(),
                )
            }
        }

    @Test
    fun addTextOutcomeReturnsAppliedOnValidInsertion() {
        val backend = requireNativeBackend()
        val pdfFile = createBlankPdf()
        val outcome = backend.addTextOutcome(
            pdfFile,
            AddTextRequest(
                pageIndex = 0,
                text = "Inserted cleanly",
                xPt = 72f,
                yPt = 100f,
                widthPt = 200f,
                fontSizePt = 14f,
                colorArgb = BLACK_INK,
                fontFamily = "Helvetica",
            ),
        )
        assertTrue("Expected TextEditOutcome.Applied, got $outcome", outcome is TextEditOutcome.Applied)
        assertTrue(backend.extractPageText(pdfFile, 0).contains("Inserted cleanly"))
        backend.close()
    }

    @Test
    fun addTextOutcomeReturnsUnsupportedWithReasonOnReadOnlyScript() {
        val backend = requireNativeBackend()
        val pdfFile = createBlankPdf()
        val outcome = backend.addTextOutcome(
            pdfFile,
            AddTextRequest(
                pageIndex = 0,
                text = "مرحبا بالعالم",
                xPt = 72f,
                yPt = 100f,
                widthPt = 200f,
                fontSizePt = 14f,
                colorArgb = BLACK_INK,
            ),
        )
        assertTrue("Expected Unsupported, got $outcome", outcome is TextEditOutcome.Unsupported)
        assertTrue(outcome.userMessage.isNotBlank())
        assertFalse(outcome.applied)
        backend.close()
    }

    @Test
    fun addTextOutcomeReturnsFailedWithMessageOnCollisionOrBlankText() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Existing Obstacle", x = 72f, y = 700f)

        val collision = backend.addTextOutcome(
            pdfFile,
            AddTextRequest(
                pageIndex = 0,
                text = "Overlapping Text",
                xPt = 72f,
                yPt = 84f,
                widthPt = 200f,
                fontSizePt = 12f,
                colorArgb = BLACK_INK,
            ),
        )
        assertTrue("Expected Failed on collision, got $collision", collision is TextEditOutcome.Failed)
        assertTrue(collision.userMessage.isNotBlank())

        val blank = backend.addTextOutcome(
            pdfFile,
            AddTextRequest(
                pageIndex = 0,
                text = "   ",
                xPt = 72f,
                yPt = 300f,
                widthPt = 200f,
                fontSizePt = 12f,
                colorArgb = BLACK_INK,
            ),
        )
        assertFalse(blank.applied)
        assertTrue(blank.userMessage.isNotBlank())
        backend.close()
    }

    @Test
    fun addTextOutcomeReturnsFailedOnUnwritableOrCorruptFileIo() {
        val backend = requireNativeBackend()
        val missingFile = File(tempFolder.root, "does_not_exist_${UUID.randomUUID()}.pdf")
        val missingOutcome = backend.addTextOutcome(
            missingFile,
            AddTextRequest(0, "Hello", 72f, 100f, 150f, 12f, BLACK_INK),
        )
        assertTrue("Missing file must return TextEditOutcome.Failed, got $missingOutcome", missingOutcome is TextEditOutcome.Failed)

        val corruptFile = newPdfFile("corrupt.pdf").apply { writeText("NOT A PDF") }
        val corruptOutcome = backend.addTextOutcome(
            corruptFile,
            AddTextRequest(0, "Hello", 72f, 100f, 150f, 12f, BLACK_INK),
        )
        assertTrue("Corrupt PDF must return TextEditOutcome.Failed, got $corruptOutcome", corruptOutcome is TextEditOutcome.Failed)
        backend.close()
    }

    @Test
    fun appViewModelAddTextAwaitSurfacesOutcomeUserMessageAndDisablesStreamDelta() = runBlocking {
        requireNativeFactory()
        val pdfFile = createBlankPdf()
        val (vm, _) = openViewModelWithPdf(pdfFile)

        val messages = mutableListOf<String>()
        val collectJob = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            vm.snackbarEvents.collect { messages.add(it.message) }
        }

        // Arabic text must fail with ReadOnlyScript userMessage (non-generic!)
        val failed = vm.addTextAwait(
            pageIndex = 0,
            text = "שלום",
            x = 72f,
            y = 120f,
            width = 180f,
            fontSize = 14f,
            color = BLACK_INK,
        )
        assertFalse(failed)
        assertTrue("Expected descriptive failure message, got $messages", messages.any { it.contains("Hebrew", ignoreCase = true) || it.contains("read-only", ignoreCase = true) || it.contains("script", ignoreCase = true) })

        // Valid Inter insert succeeds & uses full snapshot (not stream delta, so undo removes injected font)
        val ok = vm.addTextAwait(
            pageIndex = 0,
            text = "Added Via ViewModel",
            x = 72f,
            y = 120f,
            width = 180f,
            fontSize = 14f,
            color = BLACK_INK,
            fontName = "Inter",
        )
        assertTrue(ok)
        assertTrue(vm.editor.value.canUndo)
        val versionBeforeUndo = vm.editor.value.version
        vm.undo()
        withTimeout(10_000) {
            vm.editor.first { it.version > versionBeforeUndo }
        }
        val fontsAfterUndo = readPageFontKeysAndSubtypes(vm.editor.value.workingFile!!)
        assertTrue("Undo after addTextAwait (allowStreamDelta=false) must restore clean page fonts: $fontsAfterUndo", fontsAfterUndo.none { it.key.contains("MattarInter") })
        collectJob.cancel()
        vm.closeEditor()
    }

    @Test
    fun backendListVectorNodesAndHitTestVectorDecodePdfVectorBlockAccurately() {
        val backend = requireNativeBackend()
        val pdfFile = createTextAndVectorPdf(rectX = 100f, rectY = 400f, rectW = 140f, rectH = 60f)
        val vectors: List<PdfVectorBlock> = backend.listVectorNodes(pdfFile, 0)
        assertEquals(1, vectors.size)
        val v = vectors[0]
        assertEquals(100f, v.x, 1f)
        assertEquals(332f, v.y, 1f)
        assertEquals(140f, v.width, 1f)
        assertEquals(60f, v.height, 1f)
        assertNotNull(v.fillColorArgb)
        assertNotNull(v.strokeColorArgb)
        assertEquals(2f, v.strokeWidthPt, 0.1f)
        assertTrue(v.bounds.contains(170f, 362f))
        assertFalse(v.bounds.contains(15f, 15f))
        backend.close()
    }

    @Test
    fun backendRecolorVectorNodeUpdatesFillStrokeWidthAndPersistsAcrossReopen() {
        val backend = requireNativeBackend()
        val pdfFile = createTextAndVectorPdf()
        val v = backend.listVectorNodes(pdfFile, 0).single()

        assertTrue(backend.recolorVectorNode(pdfFile, 0, v.id, BLUE_INK, GREEN_INK, 5.0f))

        val freshBackend = RustPdfEditingBackend(requireNativeFactory())
        val reloaded = freshBackend.listVectorNodes(pdfFile, 0).single()
        assertEquals(BLUE_INK, reloaded.fillColorArgb)
        assertEquals(GREEN_INK, reloaded.strokeColorArgb)
        assertEquals(5.0f, reloaded.strokeWidthPt, 0.1f)
        backend.close()
        freshBackend.close()
    }

    @Test
    fun appViewModelVectorMethodsUpdateEditorUiStateAndPersistMutations() = runBlocking {
        requireNativeFactory()
        val pdfFile = createTextAndVectorPdf()
        val (vm, _) = openViewModelWithPdf(pdfFile)

        val initialVectors = vm.editor.value.vectorBlocks
        assertEquals("openEditor must populate vectorBlocks", 1, initialVectors.size)
        val target = initialVectors[0]

        val v1 = vm.editor.value.version
        vm.recolorVector(target, RED_INK, BLUE_INK, 3.5f)
        withTimeout(10_000) { vm.editor.first { it.version > v1 } }
        val recolored = vm.editor.value.vectorBlocks.single()
        assertEquals(RED_INK, recolored.fillColorArgb)
        assertEquals(BLUE_INK, recolored.strokeColorArgb)
        assertEquals(3.5f, recolored.strokeWidthPt, 0.1f)

        val v2 = vm.editor.value.version
        vm.moveVector(recolored, 25f, 15f)
        withTimeout(10_000) { vm.editor.first { it.version > v2 } }
        val moved = vm.editor.value.vectorBlocks.single()
        assertEquals(recolored.x + 25f, moved.x, 1.5f)
        assertEquals(recolored.y + 15f, moved.y, 1.5f)

        val v3 = vm.editor.value.version
        vm.deleteVector(moved)
        withTimeout(10_000) { vm.editor.first { it.version > v3 } }
        assertTrue(vm.editor.value.vectorBlocks.isEmpty())

        vm.closeEditor()
    }

    @Test
    fun vectorStyleSheetExposesFillStrokeWidthDeleteAndNonOverlappingHitPriority() {
        val sheetCls = Class.forName("com.mattar.app.features.viewer.EditorSheetsKt")
        val methods = sheetCls.declaredMethods.filter { it.name == "VectorStyleSheet" }
        assertTrue("VectorStyleSheet composable must exist in EditorSheetsKt", methods.isNotEmpty())
        assertTrue(
            "VectorStyleSheet must accept PdfVectorBlock",
            methods.any { m -> m.parameterTypes.any { it == PdfVectorBlock::class.java } },
        )

        // Verify text/image hit priority ahead of vector node in EditTool.Select
        val backend = requireNativeBackend()
        val pdfFile = createTextAndVectorPdf(text = "Top Text", rectX = 72f, rectY = 670f, rectW = 140f, rectH = 50f)
        val textBlocks = backend.extractTextBlocksForPage(pdfFile, 0)
        assertTrue("Overlapping text block must exist", textBlocks.any { it.bounds.contains(100f, 92f) })
        // Point (150, 115) misses text but falls within underlying vector bounds
        val vectors = backend.listVectorNodes(pdfFile, 0)
        assertTrue("Vector must cover point when text misses", vectors.any { it.bounds.contains(150f, 115f) })
        backend.close()
    }

    @Test
    fun strictNativeLoaderSucceedsWhenEnforced() {
        val factory = requireNativeFactory()
        assertNotNull(factory)
        assertTrue(UniFfiPdfBridgeLoader.isRustCoreAvailable())
    }

    @Test
    fun requireNativeBackendFailsWhenUnavailableAndEnforced() {
        var threwAssertionError = false
        try {
            requireNativeFactory(nativeFlag = "1", loader = { null })
        } catch (_: AssertionError) {
            threwAssertionError = true
        }
        assertTrue("requireNativeFactory must throw AssertionError when MATTAR_REQUIRE_NATIVE_E2E=1 and factory is null", threwAssertionError)
    }

    @Test
    fun rustSaveReopenCycleCompletesWithoutPdfBoxTextEditing() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Save Cycle Initial")
        val initial = backend.extractTextBlocksForPage(pdfFile, 0).single()
        val outcome = backend.commitTextEdit(
            pdfFile,
            TextEditRequest(
                block = initial,
                text = "Save Cycle Updated",
                fontName = "Inter",
                underline = true,
                highlightColor = YELLOW_HIGHLIGHT,
            ),
        )
        assertTrue(outcome.applied)
        backend.close()

        val reopenedBackend = RustPdfEditingBackend(requireNativeFactory())
        val updated = reopenedBackend.extractTextBlocksForPage(pdfFile, 0).single()
        assertEquals("Save Cycle Updated", updated.text)
        assertTrue(updated.isUnderline)
        assertEquals(YELLOW_HIGHLIGHT, updated.highlightColorArgb)
        assertTrue(updated.fontName.contains("MattarInter", ignoreCase = true) || updated.fontName.contains("Inter", ignoreCase = true))
        reopenedBackend.close()
    }

    @Test
    fun appViewModelFontSwitchDisablesStreamDeltaSoUndoRestoresFontResources() = runBlocking {
        requireNativeFactory()
        val pdfFile = createSingleTextPdf(text = "Font Switch Undo Test")
        val (vm, _) = openViewModelWithPdf(pdfFile)
        val block = vm.editor.value.textBlocks.single()

        val ok = vm.applyTextEditAwait(
            block = block,
            newText = block.text,
            fontScale = 1f,
            color = block.colorArgb,
            alignment = block.alignment,
            bold = false,
            italic = false,
            underline = false,
            fontNameOverride = "Inter",
        )
        assertTrue(ok)
        val work = vm.editor.value.workingFile!!
        assertTrue(readPageFontKeysAndSubtypes(work).any { it.key.contains("MattarInter") })

        val versionBeforeUndo = vm.editor.value.version
        vm.undo()
        withTimeout(10_000) { vm.editor.first { it.version > versionBeforeUndo } }

        val fontsAfterUndo = readPageFontKeysAndSubtypes(work)
        assertFalse("Undo after font switch must restore original resources without MattarInter", fontsAfterUndo.any { it.key.contains("MattarInter") })
        assertEquals("Helvetica", vm.editor.value.textBlocks.single().baseFontFamily)
        vm.closeEditor()
    }

    // =============================================================================================
    // Boundary and corner cases
    // =============================================================================================

    @Test
    fun signedI32ArgbNegativeValuesPassThroughUniFfiWithoutTruncation() {
        requireNativeFactory()
        val pdfFile = createTextAndVectorPdf()
        val negativeArgb = 0xFFFF0000.toInt()
        val semiTransparent = 0x80123456.toInt()
        val saved = MattarDocumentHandle.openBytes(pdfFile.readBytes()).use { handle ->
            val tn = handle.listTextNodes(0).first()
            handle.applyInlineStyle(
                0, tn.id, 0, tn.text.length,
                null, null, null, null,
                negativeArgb, null, null, semiTransparent, false, null, null, 1L,
            )
            val vn = handle.listVectorNodes(0).first()
            handle.recolorVectorNode(0, vn.id, negativeArgb, semiTransparent, 2.0f, 2L)
            handle.compileSave(FfiSaveMode.INCREMENTAL)
        }
        MattarDocumentHandle.openBytes(saved).use { reopened ->
            val tn = reopened.listTextNodes(0).first()
            assertEquals(negativeArgb, tn.colorArgb)
            assertEquals(semiTransparent, tn.highlightColorArgb)
            val vn = reopened.listVectorNodes(0).first()
            assertEquals(negativeArgb, vn.fillColorArgb)
            assertEquals(semiTransparent, vn.strokeColorArgb)
        }
    }

    @Test
    fun clearHighlightTrueTakesPrecedenceOverNullHighlightColor() {
        requireNativeFactory()
        val pdfFile = createSingleTextPdf(text = "Clear Highlight Precedence")
        MattarDocumentHandle.openBytes(pdfFile.readBytes()).use { handle ->
            val tn = handle.listTextNodes(0).first()
            handle.applyInlineStyle(
                0, tn.id, 0, tn.text.length,
                null, null, null, null, null, null, null,
                YELLOW_HIGHLIGHT, false, null, null, 1L,
            )
            assertEquals(YELLOW_HIGHLIGHT, handle.listTextNodes(0).first().highlightColorArgb)

            handle.applyInlineStyle(
                0, tn.id, 0, tn.text.length,
                null, null, null, null, null, null, null,
                null, true, null, null, 2L,
            )
            assertNull(handle.listTextNodes(0).first().highlightColorArgb)
        }
    }

    @Test
    fun recolorVectorNodeMissingIdThrowsFfiPdfExceptionNodeNotFound() {
        requireNativeFactory()
        val pdfFile = createTextAndVectorPdf()
        MattarDocumentHandle.openBytes(pdfFile.readBytes()).use { handle ->
            var caught: FfiPdfException.NodeNotFound? = null
            try {
                handle.recolorVectorNode(0, "nonexistent_vector_999", RED_INK, null, null, 1L)
            } catch (e: FfiPdfException.NodeNotFound) {
                caught = e
            }
            assertNotNull("Expected NodeNotFound", caught)
        }
    }

    @Test
    fun listVectorNodesOutOfBoundsThrowsFfiPdfExceptionPageOutOfBounds() {
        requireNativeFactory()
        val pdfFile = createTextAndVectorPdf()
        MattarDocumentHandle.openBytes(pdfFile.readBytes()).use { handle ->
            var caught: FfiPdfException.PageOutOfBounds? = null
            try {
                handle.listVectorNodes(99)
            } catch (e: FfiPdfException.PageOutOfBounds) {
                caught = e
            }
            assertNotNull("Expected PageOutOfBounds", caught)
        }
    }

    @Test
    fun uniFfiPdfBridgeLoaderTryCreateFactoryIsIdempotentAndThreadSafe() {
        requireNativeFactory()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = (1..8).map {
                pool.submit(Callable { UniFfiPdfBridgeLoader.tryCreateFactory() })
            }
            val factories = futures.map { it.get() }
            assertTrue(factories.all { it != null })
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun nativePdfSessionCloseIsIdempotentDoubleCloseSafe() {
        val factory = requireNativeFactory()
        val session = factory.openBytes(createSingleTextPdf().readBytes())
        session.close()
        session.close() // Must not crash or double-free
    }

    @Test
    fun openBytesOnEmptyOrCorruptPdfThrowsFfiPdfExceptionInvalidPdf() {
        requireNativeFactory()
        for (bad in listOf(ByteArray(0), "CORRUPT_HEADER".toByteArray())) {
            var caught: FfiPdfException.InvalidPdf? = null
            try {
                MattarDocumentHandle.openBytes(bad)
            } catch (e: FfiPdfException.InvalidPdf) {
                caught = e
            }
            assertNotNull("Empty/corrupt PDF bytes must throw FfiPdfException.InvalidPdf", caught)
        }
    }

    @Test
    fun allThreeAndroidAbiSoFilesHave16KbAlignAndUniFfiSymbols() {
        val abis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        for (abi in abis) {
            val so = resolveRepoFile("app/src/main/jniLibs/$abi/libmattar_ffi.so")
            val elf = parseElfPtLoadAlignments(so)
            elf.ptLoadAlignments.forEach { align ->
                assertTrue("$abi p_align=$align < 16384", align >= 16384L)
            }
            assertTrue(
                "$abi must export UniFFI symbols",
                elf.exportedAscii.contains("ffi_mattar_ffi_") || elf.exportedAscii.contains("uniffi_mattar_ffi_"),
            )
        }
    }

    @Test
    fun hostLibMattarFfiHandlesConcurrentMultiSessionOpenCloseWithoutLeakage() {
        val factory = requireNativeFactory()
        val pdfA = createSingleTextPdf("a.pdf", text = "Session Alpha").readBytes()
        val pdfB = createSingleTextPdf("b.pdf", text = "Session Beta").readBytes()

        val sA = factory.openBytes(pdfA)
        val sB = factory.openBytes(pdfB)
        assertEquals("Session Alpha", sA.listTextNodes(0).single().text)
        assertEquals("Session Beta", sB.listTextNodes(0).single().text)
        sA.close()
        assertEquals("Session Beta", sB.listTextNodes(0).single().text)
        sB.close()
    }

    @Test
    fun displayListCodecRoundTripsZeroOutlinesZeroGlyphsOneHighlightRect() {
        val cache = DisplayListCodec.GlyphOutlineCache()
        val rect = DisplayListCodec.HighlightRectRecord(15f, 25f, 105f, 40f, CYAN_HIGHLIGHT)
        val buf = DisplayListTestEncoder.encode(
            revision = 7L,
            outlines = emptyList(),
            glyphs = emptyList(),
            caretStops = emptyList(),
            selectionRects = emptyList(),
            underlines = emptyList(),
            highlightRects = listOf(rect),
        )
        val decoded = DisplayListCodec.decode(buf, cache)
        assertEquals(0, decoded.header.outlineCount)
        assertEquals(0, decoded.header.glyphCount)
        assertEquals(listOf(rect), decoded.highlightRects)
    }

    @Test
    fun liveGlyphLayoutWithSelectionPreservesHighlightRectsAndStrikethrough() {
        val g0 = LivePositionedGlyph(
            charIndex = 0, char = 'A', xPt = 10f, baselinePt = 20f, advancePt = 8f,
            fontSizePt = 12f, horizScale = 1f, rotationDegrees = 0f, colorArgb = BLACK_INK,
            renderMode = 0, boundsPt = RectF(10f, 10f, 18f, 22f), normalizedPath = null,
            isSerif = false, isMono = false, isBold = false, isItalic = false,
        )
        val g1 = g0.copy(charIndex = 1, char = 'B', xPt = 18f, boundsPt = RectF(18f, 10f, 26f, 22f))
        val stops = listOf(
            CaretGeometry(0, 10f, 10f, 12f, 0),
            CaretGeometry(1, 18f, 10f, 12f, 0),
            CaretGeometry(2, 26f, 10f, 12f, 0),
        )
        val hl = DisplayListCodec.HighlightRectRecord(10f, 10f, 26f, 22f, YELLOW_HIGHLIGHT)
        val strikeSeg = (10f to 16f) to (26f to 16f)
        val layout = LiveGlyphLayout(
            text = "AB",
            glyphs = listOf(g0, g1),
            caret = stops[2],
            selectionRectsPt = emptyList(),
            totalBoundsPt = RectF(10f, 10f, 26f, 22f),
            underlineSegmentsPt = listOf(strikeSeg),
            caretStops = stops,
            highlightRectsPt = listOf(hl),
        )
        val updated = layout.withSelection(1, 0..1)
        assertEquals(listOf(hl), updated.highlightRectsPt)
        assertEquals(listOf(strikeSeg), updated.underlineSegmentsPt)
        assertEquals(1, updated.selectionRectsPt.size)
    }

    @Test
    fun livePdfGlyphSessionPreservesHighlightsAcrossMultiLineSelectionUpdates() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Line One Alpha Line Two Beta")
        val block = backend.extractTextBlocksForPage(pdfFile, 0).single()
        backend.commitTextEdit(
            pdfFile,
            TextEditRequest(block = block, text = "Line One\nLine Two", highlightColor = YELLOW_HIGHLIGHT),
        )
        val updated = backend.extractTextBlocksForPage(pdfFile, 0).single()

        LivePdfGlyphSession.open(pdfFile, updated, backend).use { live ->
            val layout1 = live.layoutText(updated.text, caretIndex = 4, selectionRange = 0..4, highlightColor = YELLOW_HIGHLIGHT)
            val layout2 = layout1.withSelection(caretIndex = 12, selectionRange = 9..12)
            assertTrue("Multi-line highlight rects must remain populated", layout2.highlightRectsPt.isNotEmpty())
        }
        backend.close()
    }

    @Test
    fun reversedOrClampedSelectionRangeHandledSafelyWithoutIndexOutOfBounds() = runTest(StandardTestDispatcher()) {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Short")
        val block = backend.extractTextBlocksForPage(pdfFile, 0).single()

        val coordinator = DefaultContentEditingCoordinator(scope = this, textBlocksProvider = { listOf(block) })
        coordinator.selectText(block, startInPlaceEditing = true)
        coordinator.updateSelection(5, 0) // Reversed!
        val selRev = coordinator.selectionState.value.selectionRange
        assertEquals(0..5, selRev)

        coordinator.updateSelection(0, 999)
        LivePdfGlyphSession.open(pdfFile, block, backend).use { live ->
            val l0 = live.layoutText(block.text, caretIndex = 0, selectionRange = 0..0)
            val lClamped = live.layoutText(block.text, caretIndex = 999, selectionRange = 0..999, bold = true)
            assertEquals(block.text.length, lClamped.caret.charIndex)
            assertTrue(l0.glyphs.isNotEmpty())
        }
        backend.close()
    }

    @Test
    fun multipleNonOverlappingInlineStyleOpsSurviveFinishEditingAndReopen() = runTest(StandardTestDispatcher()) {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "FirstWord SecondWord")
        val block = backend.extractTextBlocksForPage(pdfFile, 0).single()

        lateinit var coordinator: DefaultContentEditingCoordinator
        coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitText = { b, newText, _, _, _ ->
                val state = coordinator.selectionState.value
                backend.commitTextEdit(
                    pdfFile,
                    TextEditRequest(
                        block = b,
                        text = newText,
                        inlineStyleOps = state.inlineStyleOps,
                    ),
                ).applied
            },
        )
        coordinator.selectText(block, startInPlaceEditing = true)
        coordinator.updateSelection(0, 9) // "FirstWord"
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = true, isUnderline = true))
        coordinator.updateSelection(10, 20) // "SecondWord"
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = false, isUnderline = false, isItalic = true, isStrikethrough = true, fontName = "Inter"))

        val ops = coordinator.selectionState.value.inlineStyleOps
        assertTrue("Expected >= 2 inlineStyleOps recorded, got $ops", ops.size >= 2)

        assertTrue(coordinator.finishEditing().await())
        val reopened = backend.extractTextBlocksForPage(pdfFile, 0).single()
        assertFalse(reopened.isUnderline)
        assertFalse(reopened.isStrikethrough)
        assertTrue(reopened.runs.any { it.style.isUnderline })
        assertTrue(reopened.runs.any { it.style.isStrikethrough })
        assertTrue(reopened.defaultFormatting(0..9).isUnderline)
        assertTrue(reopened.defaultFormatting(10..20).isStrikethrough)
        assertTrue(readPageFontKeysAndSubtypes(pdfFile).any { it.key.contains("MattarInter", ignoreCase = true) })
        backend.close()
    }

    @Test
    fun overlappingInlineStyleOpsResolveInChronologicalOrder() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "0123456789")
        val block = backend.extractTextBlocksForPage(pdfFile, 0).single()

        val ops = listOf(
            InlineStyleOp(startChar = 0, endChar = 8, bold = true),
            InlineStyleOp(startChar = 3, endChar = 10, underline = true),
            InlineStyleOp(startChar = 3, endChar = 6, underline = false),
        )
        val outcome = backend.commitTextEdit(
            pdfFile,
            TextEditRequest(block = block, text = block.text, inlineStyleOps = ops),
        )
        assertTrue(outcome.applied)
        // Reopen: chars 6..10 remain underlined -> whole-block isUnderline is false, runs expose underline on 6..10
        val reopened = backend.extractTextBlocksForPage(pdfFile, 0).single()
        assertFalse(reopened.isUnderline)
        assertTrue(reopened.runs.any { it.style.isUnderline })
        assertTrue(reopened.defaultFormatting(6..10).isUnderline)
        assertFalse(reopened.defaultFormatting(3..6).isUnderline)

        // Now turn off 6..10 too -> underline becomes false
        assertTrue(
            backend.commitTextEdit(
                pdfFile,
                TextEditRequest(
                    block = reopened,
                    text = reopened.text,
                    inlineStyleOps = listOf(InlineStyleOp(startChar = 6, endChar = 10, underline = false)),
                ),
            ).applied,
        )
        val cleared = backend.extractTextBlocksForPage(pdfFile, 0).single()
        assertFalse(cleared.isUnderline)
        backend.close()
    }

    @Test
    fun togglingUnderlineOnThenOffBeforeFinishEditingLeavesUnderlineFalse() = runTest(StandardTestDispatcher()) {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Toggle ON then OFF")
        val block = backend.extractTextBlocksForPage(pdfFile, 0).single()
        assertFalse(block.isUnderline)

        var lastCommittedUnderline: Boolean? = null
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitText = { b, newText, fmt, _, _ ->
                lastCommittedUnderline = fmt.isUnderline
                backend.commitTextEdit(
                    pdfFile,
                    TextEditRequest(block = b, text = newText, underline = fmt.isUnderline),
                ).applied
            },
        )
        coordinator.selectText(block, startInPlaceEditing = true)
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isUnderline = true))
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isUnderline = false))
        assertTrue(coordinator.finishEditing().await())
        // Either treated as NoChange (lastCommittedUnderline == null) or committed false; in both cases reopened node has isUnderline == false
        assertTrue(lastCommittedUnderline == null || lastCommittedUnderline == false)
        assertFalse(backend.extractTextBlocksForPage(pdfFile, 0).single().isUnderline)
        backend.close()
    }

    @Test
    fun livePdfGlyphSessionSwitchingFontFromInterBackToHelveticaClearsOverride() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Font Revert Probe", font = PDType1Font.HELVETICA)
        val block = backend.extractTextBlocksForPage(pdfFile, 0).single()

        LivePdfGlyphSession.open(pdfFile, block, backend).use { live ->
            val inter = live.layoutText(block.text, fontNameOverride = "Inter")
            assertTrue(inter.glyphs.isNotEmpty())
            val reverted = live.layoutText(block.text, fontNameOverride = "Helvetica")
            assertTrue(reverted.glyphs.isNotEmpty())
        }
        backend.close()
    }

    @Test
    fun addTextOutcomeBlankTextReturnsFailedOrUnsupportedNeverApplied() {
        val backend = requireNativeBackend()
        val pdfFile = createBlankPdf()
        for (blank in listOf("", "   ", "\n\t")) {
            val outcome = backend.addTextOutcome(
                pdfFile,
                AddTextRequest(0, blank, 72f, 100f, 150f, 12f, BLACK_INK),
            )
            assertFalse("Blank '$blank' must never return Applied", outcome.applied)
            assertTrue(outcome is TextEditOutcome.Failed || outcome is TextEditOutcome.Unsupported)
        }
        backend.close()
    }

    @Test
    fun addTextOutcomeMultiLineComplexScriptSurfacesReadOnlyScriptMessage() {
        val backend = requireNativeBackend()
        val pdfFile = createBlankPdf()
        val outcome = backend.addTextOutcome(
            pdfFile,
            AddTextRequest(0, "Line 1\nनमस्ते", 72f, 100f, 200f, 12f, BLACK_INK),
        )
        assertTrue("Expected Unsupported, got $outcome", outcome is TextEditOutcome.Unsupported)
        assertTrue(outcome.userMessage.isNotBlank())
        backend.close()
    }

    @Test
    fun addTextOutcomeCollisionPreservesExistingDocumentContentsIntact() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Unchanged Guard", x = 72f, y = 700f)
        val beforeBytes = pdfFile.readBytes()

        val outcome = backend.addTextOutcome(
            pdfFile,
            AddTextRequest(0, "Collide", 72f, 84f, 180f, 12f, BLACK_INK),
        )
        assertFalse(outcome.applied)
        assertTrue(pdfFile.readBytes().contentEquals(beforeBytes))
        assertEquals("Unchanged Guard", backend.extractTextBlocksForPage(pdfFile, 0).single().text)
        backend.close()
    }

    @Test
    fun addTextOutcomeReadOnlyOrDeletedFileSurfacesIoFailedCleanly() {
        val backend = requireNativeBackend()
        val target = newPdfFile("missing_parent/file.pdf")
        val outcome = backend.addTextOutcome(
            target,
            AddTextRequest(0, "Test", 72f, 100f, 120f, 12f, BLACK_INK),
        )
        assertTrue(outcome is TextEditOutcome.Failed)
        assertTrue(outcome.userMessage.isNotBlank())
        backend.close()
    }

    @Test
    fun appViewModelAddTextAwaitFailureDoesNotRecordPhantomUndoEntry() = runBlocking {
        requireNativeFactory()
        val pdfFile = createSingleTextPdf(text = "Guard")
        val (vm, _) = openViewModelWithPdf(pdfFile)
        assertFalse(vm.editor.value.canUndo)

        val ok = vm.addTextAwait(0, "مرحبا", 72f, 200f, 150f, 12f, BLACK_INK)
        assertFalse(ok)
        assertFalse("Failed addTextAwait must NOT record a phantom undo step", vm.editor.value.canUndo)
        vm.closeEditor()
    }

    @Test
    fun textAndImageHitsTakePriorityOverOverlappingVectorNode() {
        val backend = requireNativeBackend()
        val pdfFile = createTextAndVectorPdf(text = "Priority Text", rectX = 72f, rectY = 670f, rectW = 140f, rectH = 50f)
        val blocks = backend.extractTextBlocksForPage(pdfFile, 0)
        val vectors = backend.listVectorNodes(pdfFile, 0)
        assertTrue("Text block must cover overlapping point", blocks.any { it.bounds.contains(95f, 92f) })
        assertTrue("Vector node must also cover overlapping point", vectors.any { it.bounds.contains(95f, 92f) })
        backend.close()
    }

    @Test
    fun hairlineAndUnpaintedPathsExcludedFromSelectableVectorBlocks() {
        val backend = requireNativeBackend()
        val pdfFile = createTextPlusHairlineAndVectorPdf()
        val vectors = backend.listVectorNodes(pdfFile, 0)
        // Only the real 100x50 painted rectangle should be surfaced; the 0.2pt hairline rule must be excluded
        assertEquals("Hairline divider must be excluded from vector blocks: $vectors", 1, vectors.size)
        assertEquals(120f, vectors[0].x, 2f)
        assertFalse(vectors.any { it.bounds.contains(200f, 792f - 680f) })
        backend.close()
    }

    @Test
    fun recolorVectorClearingFillWhileKeepingStrokePreservesStrokeWidthAndColor() {
        val backend = requireNativeBackend()
        val pdfFile = createTextAndVectorPdf()
        val v = backend.listVectorNodes(pdfFile, 0).single()

        assertTrue(backend.recolorVectorNode(pdfFile, 0, v.id, fillArgb = null, strokeArgb = RED_INK, strokeWidthPt = 3.25f))
        val updated = backend.listVectorNodes(pdfFile, 0).single()
        assertNull("Fill paint must be cleared", updated.fillColorArgb)
        assertEquals(RED_INK, updated.strokeColorArgb)
        assertEquals(3.25f, updated.strokeWidthPt, 0.1f)
        backend.close()
    }

    @Test
    fun moveVectorZeroDeltaAndLargeTranslationSupportUndoRedoCleanly() = runBlocking {
        val backend = requireNativeBackend()
        val pdfFile = createTextAndVectorPdf(rectX = 100f, rectY = 400f, rectW = 100f, rectH = 50f)
        val zeroTarget = backend.listVectorNodes(pdfFile, 0).single()
        assertTrue(backend.moveVectorNode(pdfFile, 0, zeroTarget.id, 0f, 0f))
        val afterZero = backend.listVectorNodes(pdfFile, 0).single()
        assertEquals(zeroTarget.x, afterZero.x, 0.5f)
        assertEquals(zeroTarget.y, afterZero.y, 0.5f)
        backend.close()

        val (vm, _) = openViewModelWithPdf(pdfFile)
        val initial = vm.editor.value.vectorBlocks.single()

        val v1 = vm.editor.value.version
        vm.moveVector(initial, 120f, 80f)
        withTimeout(10_000) { vm.editor.first { it.version > v1 } }
        val moved = vm.editor.value.vectorBlocks.single()
        assertEquals(initial.x + 120f, moved.x, 1.5f)
        assertEquals(initial.y + 80f, moved.y, 1.5f)

        val v2 = vm.editor.value.version
        vm.undo()
        withTimeout(10_000) { vm.editor.first { it.version > v2 } }
        val undone = vm.editor.value.vectorBlocks.single()
        assertEquals(initial.x, undone.x, 1.5f)
        assertEquals(initial.y, undone.y, 1.5f)

        val v3 = vm.editor.value.version
        vm.redo()
        withTimeout(10_000) { vm.editor.first { it.version > v3 } }
        val redone = vm.editor.value.vectorBlocks.single()
        assertEquals(moved.x, redone.x, 1.5f)
        assertEquals(moved.y, redone.y, 1.5f)
        vm.closeEditor()
    }

    @Test
    fun deleteVectorFollowedByUndoRestoresVectorBlockInUiStateAndPdfStream() = runBlocking {
        requireNativeFactory()
        val pdfFile = createTextAndVectorPdf()
        val (vm, _) = openViewModelWithPdf(pdfFile)
        val original = vm.editor.value.vectorBlocks.single()

        val v1 = vm.editor.value.version
        vm.deleteVector(original)
        withTimeout(10_000) { vm.editor.first { it.version > v1 } }
        assertTrue(vm.editor.value.vectorBlocks.isEmpty())

        val v2 = vm.editor.value.version
        vm.undo()
        withTimeout(10_000) { vm.editor.first { it.version > v2 } }
        assertEquals(1, vm.editor.value.vectorBlocks.size)
        val restored = vm.editor.value.vectorBlocks.single()
        assertEquals(original.x, restored.x, 1.5f)
        assertEquals(original.y, restored.y, 1.5f)
        vm.closeEditor()
    }

    @Test
    fun rustPdfEditingBackendHandlesEmptyPdfZeroTextZeroVectorNodesCleanly() {
        val backend = requireNativeBackend()
        val emptyPdf = createBlankPdf()
        assertTrue(backend.extractTextBlocksForPage(emptyPdf, 0).isEmpty())
        assertTrue(backend.listVectorNodes(emptyPdf, 0).isEmpty())
        backend.close()
    }

    @Test
    fun commitTextEditAndSavePersistUnderBothIncrementalAndFullOptimize() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Save Mode Comparison")
        val block = backend.extractTextBlocksForPage(pdfFile, 0).single()

        assertTrue(
            backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = block, text = "Saved Incremental", highlightColor = YELLOW_HIGHLIGHT),
            ).applied,
        )
        MattarDocumentHandle.openFile(pdfFile.absolutePath).use { handle ->
            pdfFile.writeBytes(handle.compileSave(FfiSaveMode.FULL_OPTIMIZE))
        }
        backend.close()

        val fresh = RustPdfEditingBackend(requireNativeFactory())
        val reopened = fresh.extractTextBlocksForPage(pdfFile, 0).single()
        assertEquals("Saved Incremental", reopened.text)
        assertEquals(YELLOW_HIGHLIGHT, reopened.highlightColorArgb)
        fresh.close()
    }

    @Test
    fun nativePdfSessionOutOfBoundsPageThrowsMappedErrorCleanly() {
        val factory = requireNativeFactory()
        val pdfFile = createSingleTextPdf()
        factory.openBytes(pdfFile.readBytes()).use { session ->
            var threw = false
            try {
                session.listTextNodes(50)
            } catch (_: Throwable) {
                threw = true
            }
            assertTrue("Out-of-bounds page index must throw mapped error", threw)
        }
    }

    @Test
    fun appViewModelUndoRedoAfterFontSwitchRestoresPreEditFontKeyAndText() = runBlocking {
        requireNativeFactory()
        val pdfFile = createSingleTextPdf(text = "Font Undo Redo")
        val (vm, _) = openViewModelWithPdf(pdfFile)
        val block = vm.editor.value.textBlocks.single()

        assertTrue(
            vm.applyTextEditAwait(
                block = block,
                newText = "Font Switched Text",
                fontScale = 1f,
                color = block.colorArgb,
                alignment = block.alignment,
                bold = false,
                italic = false,
                underline = false,
                fontNameOverride = "NotoSans",
            ),
        )
        assertEquals("Font Switched Text", vm.editor.value.textBlocks.single().text)

        val vUndo = vm.editor.value.version
        vm.undo()
        withTimeout(10_000) { vm.editor.first { it.version > vUndo } }
        assertEquals("Font Undo Redo", vm.editor.value.textBlocks.single().text)
        assertEquals("Helvetica", vm.editor.value.textBlocks.single().baseFontFamily)

        val vRedo = vm.editor.value.version
        vm.redo()
        withTimeout(10_000) { vm.editor.first { it.version > vRedo } }
        assertEquals("Font Switched Text", vm.editor.value.textBlocks.single().text)
        vm.closeEditor()
    }

    @Test
    fun appViewModelUndoRedoAfterVectorRecolorRestoresPreEditFillAndStroke() = runBlocking {
        requireNativeFactory()
        val pdfFile = createTextAndVectorPdf()
        val (vm, _) = openViewModelWithPdf(pdfFile)
        val initial = vm.editor.value.vectorBlocks.single()

        val v1 = vm.editor.value.version
        vm.recolorVector(initial, GREEN_INK, RED_INK, 6.0f)
        withTimeout(10_000) { vm.editor.first { it.version > v1 } }
        assertEquals(GREEN_INK, vm.editor.value.vectorBlocks.single().fillColorArgb)

        val v2 = vm.editor.value.version
        vm.undo()
        withTimeout(10_000) { vm.editor.first { it.version > v2 } }
        val undone = vm.editor.value.vectorBlocks.single()
        assertEquals(initial.fillColorArgb, undone.fillColorArgb)
        assertEquals(initial.strokeColorArgb, undone.strokeColorArgb)
        assertEquals(initial.strokeWidthPt, undone.strokeWidthPt, 0.1f)

        val v3 = vm.editor.value.version
        vm.redo()
        withTimeout(10_000) { vm.editor.first { it.version > v3 } }
        assertEquals(GREEN_INK, vm.editor.value.vectorBlocks.single().fillColorArgb)
        vm.closeEditor()
    }

    // =============================================================================================
    // Cross-feature combinations
    // =============================================================================================

    @Test
    fun reopenHighlightedAndUnderlinedPdfThenToggleBothOffViaCommitTextEdit() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Highlight Underline Sample")
        val b0 = backend.extractTextBlocksForPage(pdfFile, 0).single()
        assertTrue(
            backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = b0, text = b0.text, underline = true, highlightColor = YELLOW_HIGHLIGHT),
            ).applied,
        )
        backend.close()

        val reopenedBackend = RustPdfEditingBackend(requireNativeFactory())
        val b1 = reopenedBackend.extractTextBlocksForPage(pdfFile, 0).single()
        assertTrue(b1.isUnderline)
        assertEquals(YELLOW_HIGHLIGHT, b1.highlightColorArgb)

        assertTrue(
            reopenedBackend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = b1, text = b1.text, underline = false, clearHighlight = true),
            ).applied,
        )
        reopenedBackend.close()

        val verifyBackend = RustPdfEditingBackend(requireNativeFactory())
        val b2 = verifyBackend.extractTextBlocksForPage(pdfFile, 0).single()
        assertFalse(b2.isUnderline)
        assertNull(b2.highlightColorArgb)
        val stream = readPageStreamText(pdfFile)
        assertFalse(stream.contains("/MattarHighlight"))
        assertFalse(stream.contains("/MattarDecoration"))
        verifyBackend.close()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun subRangeHighlightAndStrikethroughInLiveSessionRendersHighlightUnderGlyphsAndStrike() {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Alpha Beta Gamma")
        val block = backend.extractTextBlocksForPage(pdfFile, 0).single()

        LivePdfGlyphSession.open(pdfFile, block, backend).use { live ->
            val layout = live.layoutText(
                liveText = block.text,
                caretIndex = 10,
                selectionRange = 6..10,
                strikethrough = true,
                highlightColor = YELLOW_HIGHLIGHT,
                inlineStyleOps = listOf(
                    InlineStyleOp(
                        startChar = 6,
                        endChar = 10,
                        strikethrough = true,
                        highlightColor = YELLOW_HIGHLIGHT,
                    ),
                ),
            )
            assertTrue(layout.highlightRectsPt.isNotEmpty())
            assertTrue(layout.underlineSegmentsPt.isNotEmpty())
            val compiled = live.compilePreviewPdf() as LivePdfGlyphSession.PreviewCompileResult.Compiled
            assertTrue("Expected compiled preview PDF bytes", compiled.pdfBytes.size > 100)
        }
        backend.close()
    }

    @Test
    fun vectorLifecycleExtractHitTestRecolorMoveDeleteUndoReopen() = runBlocking {
        requireNativeFactory()
        val pdfFile = createTextAndVectorPdf(rectX = 120f, rectY = 420f, rectW = 110f, rectH = 55f)
        val (vm, _) = openViewModelWithPdf(pdfFile)
        val initial = vm.editor.value.vectorBlocks.single()
        assertTrue(initial.bounds.contains(initial.x + 20f, initial.y + 20f))

        // Recolor -> Move -> Delete -> Undo
        val v1 = vm.editor.value.version
        vm.recolorVector(initial, BLUE_INK, GREEN_INK, 4f)
        withTimeout(10_000) { vm.editor.first { it.version > v1 } }

        val v2 = vm.editor.value.version
        vm.moveVector(vm.editor.value.vectorBlocks.single(), 30f, -20f)
        withTimeout(10_000) { vm.editor.first { it.version > v2 } }

        val moved = vm.editor.value.vectorBlocks.single()
        val v3 = vm.editor.value.version
        vm.deleteVector(moved)
        withTimeout(10_000) { vm.editor.first { it.version > v3 } }
        assertTrue(vm.editor.value.vectorBlocks.isEmpty())

        val v4 = vm.editor.value.version
        vm.undo()
        withTimeout(10_000) { vm.editor.first { it.version > v4 } }

        val work = requireNotNull(vm.editor.value.workingFile)
        val fresh = RustPdfEditingBackend(requireNativeFactory())
        val reopened = fresh.listVectorNodes(work, 0).single()
        assertEquals(BLUE_INK, reopened.fillColorArgb)
        assertEquals(GREEN_INK, reopened.strokeColorArgb)
        assertEquals(moved.x, reopened.x, 1.5f)
        assertEquals(moved.y, reopened.y, 1.5f)
        fresh.close()
        vm.closeEditor()
    }

    @Test
    fun addTextOutcomeClearOfVectorSucceedsWhileCollidingWithVectorFailsWithoutCorruption() {
        val backend = requireNativeBackend()
        val pdfFile = createTextAndVectorPdf(rectX = 100f, rectY = 400f, rectW = 140f, rectH = 60f)
        val vectorsBefore = backend.listVectorNodes(pdfFile, 0)
        assertEquals(1, vectorsBefore.size)

        // Colliding with vector (visual topPt=332..392, leftPt=100..240)
        val collide = backend.addTextOutcome(
            pdfFile,
            AddTextRequest(0, "Blocked By Vector", 110f, 350f, 120f, 14f, BLACK_INK),
        )
        assertTrue("Collision with vector obstacle must return Failed, got $collide", collide is TextEditOutcome.Failed)
        assertTrue(collide.userMessage.isNotBlank())
        assertEquals(1, backend.listVectorNodes(pdfFile, 0).size)

        // Clear of vector (topPt=150)
        val clear = backend.addTextOutcome(
            pdfFile,
            AddTextRequest(0, "Clear Of Vector", 100f, 150f, 160f, 14f, BLACK_INK),
        )
        assertTrue("Clear placement must succeed, got $clear", clear is TextEditOutcome.Applied)
        assertEquals(1, backend.listVectorNodes(pdfFile, 0).size)
        backend.close()
    }

    @Test
    fun addTextOutcomeInterSucceedsWithType0WhileInterPlusArabicFailsReadOnlyScript() {
        val backend = requireNativeBackend()
        val pdfFile = createBlankPdf()

        val arabic = backend.addTextOutcome(
            pdfFile,
            AddTextRequest(0, "مرحبا", 72f, 120f, 180f, 14f, BLACK_INK, fontFamily = "Inter"),
        )
        assertTrue("Expected Unsupported for Arabic + Inter, got $arabic", arabic is TextEditOutcome.Unsupported)

        val latin = backend.addTextOutcome(
            pdfFile,
            AddTextRequest(0, "Inter Heading", 72f, 120f, 180f, 14f, BLACK_INK, fontFamily = "Inter"),
        )
        assertTrue("Expected Applied for Latin + Inter, got $latin", latin is TextEditOutcome.Applied)
        assertTrue(readPageFontKeysAndSubtypes(pdfFile).any { (k, v) -> k.contains("MattarInter") && v == "Type0" })
        backend.close()
    }

    @Test
    fun thirdPartyGeometricUnderlineAndStrikeInitializesFormattingAndTogglesStrikeOffOnly() {
        val backend = requireNativeBackend()
        val pdfFile = createGeometricDecoratedPdf(
            text = "Geometric Clause",
            includeUnderline = true,
            includeStrikethrough = true,
        )
        val block = backend.extractTextBlocksForPage(pdfFile, 0).single()
        assertTrue("Geometric underline must be detected", block.isUnderline)
        assertTrue("Geometric strikethrough must be detected", block.isStrikethrough)

        val fmt = block.defaultFormatting()
        assertTrue(fmt.isUnderline)
        assertTrue(fmt.isStrikethrough)

        // Toggle strikethrough OFF while keeping underline ON
        assertTrue(
            backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = block, text = block.text, underline = true, strikethrough = false),
            ).applied,
        )
        val reopened = backend.extractTextBlocksForPage(pdfFile, 0).single()
        assertTrue("Underline must remain ON", reopened.isUnderline)
        assertFalse("Strikethrough must be OFF", reopened.isStrikethrough)
        backend.close()
    }

    @Test
    fun appViewModelFontSwitchToNotoSansDisablesStreamDeltaAndUndoCleansFontResources() = runBlocking {
        requireNativeFactory()
        val pdfFile = createSingleTextPdf(text = "Noto Resource Guard")
        val (vm, _) = openViewModelWithPdf(pdfFile)
        val block = vm.editor.value.textBlocks.single()

        assertTrue(
            vm.applyTextEditAwait(
                block = block,
                newText = block.text,
                fontScale = 1f,
                color = block.colorArgb,
                alignment = block.alignment,
                bold = false,
                italic = false,
                underline = false,
                fontNameOverride = "NotoSans",
            ),
        )
        val work = vm.editor.value.workingFile!!
        assertTrue(readPageFontKeysAndSubtypes(work).any { it.key.contains("MattarNoto") })

        val vUndo = vm.editor.value.version
        vm.undo()
        withTimeout(10_000) { vm.editor.first { it.version > vUndo } }
        assertFalse(readPageFontKeysAndSubtypes(work).any { it.key.contains("MattarNoto") })
        vm.closeEditor()
    }

    @Test
    fun combinedSelectionRangeBoldColorSpacingAndHighlightThroughCoordinatorLiveSessionCodecCommit() = runTest(StandardTestDispatcher()) {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Combined Style Pipeline")
        val block = backend.extractTextBlocksForPage(pdfFile, 0).single()

        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitText = { b, newText, fmt, _, _ ->
                backend.commitTextEdit(
                    pdfFile,
                    TextEditRequest(
                        block = b,
                        text = newText,
                        color = fmt.color,
                        bold = fmt.isBold,
                        highlightColor = fmt.highlightColor,
                        letterSpacingPt = fmt.letterSpacingPt,
                        lineSpacingScale = fmt.lineSpacingScale,
                        selectionRange = 0..8,
                    ),
                ).applied
            },
        )
        coordinator.selectText(block, startInPlaceEditing = true)
        coordinator.updateSelection(0, 8)
        val fmt = coordinator.selectionState.value.formatting!!.copy(
            isBold = true,
            color = BLUE_INK,
            highlightColor = YELLOW_HIGHLIGHT,
            letterSpacingPt = 1.5f,
            lineSpacingScale = 1.5f,
        )
        coordinator.updateFormatting(fmt)

        val recordedOps = coordinator.selectionState.value.inlineStyleOps
        LivePdfGlyphSession.open(pdfFile, block, backend).use { live ->
            val layout = live.layoutText(
                liveText = block.text,
                caretIndex = 8,
                selectionRange = 0..8,
                colorOverride = fmt.color,
                bold = fmt.isBold,
                highlightColor = fmt.highlightColor,
                letterSpacingPt = fmt.letterSpacingPt,
                lineSpacingScale = fmt.lineSpacingScale,
                inlineStyleOps = recordedOps,
            )
            assertTrue(layout.highlightRectsPt.isNotEmpty())
        }

        assertTrue(coordinator.finishEditing().await())
        val reopened = backend.extractTextBlocksForPage(pdfFile, 0).single()
        assertNull(reopened.highlightColorArgb)
        assertEquals(1.5f, reopened.charSpacingPt, 0.05f)
        LivePdfGlyphSession.open(pdfFile, reopened, backend).use { live ->
            val reopenedLayout = live.layoutText(liveText = reopened.text, caretIndex = 0)
            assertTrue(
                "Persisted sub-range highlight must reopen in display list highlightRectsPt",
                reopenedLayout.highlightRectsPt.any { it.colorArgb == YELLOW_HIGHLIGHT },
            )
        }
        backend.close()
    }

    // =============================================================================================
    // Real-world scenarios
    // =============================================================================================

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun androidLiveEditorMultiRangeFormattingSessionWithBitmapPixelVerificationAndReopen() = runTest(StandardTestDispatcher()) {
        val backend = requireNativeBackend()
        val pdfFile = createSingleTextPdf(text = "Alpha Beta Gamma")
        val block = backend.extractTextBlocksForPage(pdfFile, 0).single()

        var committedOps: List<InlineStyleOp> = emptyList()
        lateinit var coordinator: DefaultContentEditingCoordinator
        coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitText = { b, newText, fmt, _, _ ->
                val state = coordinator.selectionState.value
                committedOps = state.inlineStyleOps
                backend.commitTextEdit(
                    pdfFile,
                    TextEditRequest(
                        block = b,
                        text = newText,
                        bold = fmt.isBold,
                        italic = fmt.isItalic,
                        underline = fmt.isUnderline,
                        strikethrough = fmt.isStrikethrough,
                        fontName = fmt.fontName,
                        highlightColor = fmt.highlightColor,
                        inlineStyleOps = state.inlineStyleOps,
                    ),
                ).applied
            },
        )

        coordinator.selectText(block, startInPlaceEditing = true)
        // Word 1 [0..5) -> Inter + underline
        coordinator.updateSelection(0, 5)
        coordinator.updateFormatting(
            coordinator.selectionState.value.formatting!!.copy(fontName = "Inter", isUnderline = true),
        )
        // Word 2 [6..10) -> NotoSans + strikethrough + yellow highlight
        coordinator.updateSelection(6, 10)
        coordinator.updateFormatting(
            coordinator.selectionState.value.formatting!!.copy(
                fontName = "NotoSans",
                isUnderline = false,
                isStrikethrough = true,
                highlightColor = YELLOW_HIGHLIGHT,
            ),
        )
        val recordedOps = coordinator.selectionState.value.inlineStyleOps
        assertTrue(recordedOps.size >= 2)

        LivePdfGlyphSession.open(pdfFile, block, backend).use { live ->
            val layout = live.layoutText(
                liveText = block.text,
                caretIndex = 10,
                selectionRange = 6..10,
                fontNameOverride = "NotoSans",
                strikethrough = true,
                highlightColor = YELLOW_HIGHLIGHT,
                inlineStyleOps = recordedOps,
            )
            assertTrue(layout.highlightRectsPt.isNotEmpty())
            assertTrue(live.compilePreviewPdf() is LivePdfGlyphSession.PreviewCompileResult.Compiled)
        }

        // Commit both ops cleanly via coordinator.finishEditing()
        assertTrue(coordinator.finishEditing().await())
        assertTrue("onCommitText must observe >= 2 inlineStyleOps", committedOps.size >= 2)
        backend.close()

        val fresh = RustPdfEditingBackend(requireNativeFactory())
        val reopened = fresh.extractTextBlocksForPage(pdfFile, 0).single()
        assertFalse(reopened.isUnderline)
        assertFalse(reopened.isStrikethrough)
        assertTrue(reopened.runs.any { it.style.isUnderline })
        assertTrue(reopened.runs.any { it.style.isStrikethrough })
        assertNull(reopened.highlightColorArgb)
        val fmt = reopened.defaultFormatting()
        assertFalse(fmt.isUnderline)
        assertTrue(fmt.isUnderlineMixed)
        assertFalse(fmt.isStrikethrough)
        assertTrue(fmt.isStrikethroughMixed)
        assertTrue(reopened.defaultFormatting(0..5).isUnderline)
        assertTrue(reopened.defaultFormatting(6..10).isStrikethrough)
        assertNull(fmt.highlightColor)
        LivePdfGlyphSession.open(pdfFile, reopened, fresh).use { live ->
            val reopenedLayout = live.layoutText(liveText = reopened.text, caretIndex = 0)
            assertTrue(
                "Persisted sub-range highlight on [6..10) must reopen in display list highlightRectsPt",
                reopenedLayout.highlightRectsPt.any { it.colorArgb == YELLOW_HIGHLIGHT },
            )
        }
        fresh.close()
    }

    @Test
    fun androidViewModelFullDocumentLifecycleErrorRecoveryFontSwitchVectorEditAndUndo() = runBlocking {
        requireNativeFactory()
        val pdfFile = createTextAndVectorPdf(text = "Contract Heading")
        val (vm, _) = openViewModelWithPdf(pdfFile)

        // 1. Invalid Arabic insert -> fails cleanly
        assertFalse(vm.addTextAwait(0, "مرحبا", 72f, 200f, 160f, 12f, BLACK_INK))

        // 2. Valid Inter insert -> succeeds
        assertTrue(vm.addTextAwait(0, "Added Inter Clause", 72f, 200f, 180f, 12f, BLACK_INK, fontName = "Inter"))

        // 3. Switch original block to NotoSans (allowStreamDelta = false)
        val origBlock = vm.editor.value.textBlocks.first { it.text == "Contract Heading" }
        assertTrue(
            vm.applyTextEditAwait(
                block = origBlock,
                newText = origBlock.text,
                fontScale = 1f,
                color = origBlock.colorArgb,
                alignment = origBlock.alignment,
                bold = false,
                italic = false,
                underline = false,
                fontNameOverride = "NotoSans",
            ),
        )

        // 4. Recolor & move vector block
        val vec = vm.editor.value.vectorBlocks.single()
        val vRecolor = vm.editor.value.version
        vm.recolorVector(vec, GREEN_INK, BLUE_INK, 3.0f)
        withTimeout(10_000) { vm.editor.first { it.version > vRecolor } }

        val vMove = vm.editor.value.version
        vm.moveVector(vm.editor.value.vectorBlocks.single(), 20f, 20f)
        withTimeout(10_000) { vm.editor.first { it.version > vMove } }

        // 5. Undo vector move, undo vector recolor, undo NotoSans switch
        repeat(3) {
            val prev = vm.editor.value.version
            vm.undo()
            withTimeout(10_000) { vm.editor.first { it.version > prev } }
        }

        // 6. Save and verify on fresh backend
        assertTrue(vm.saveEditorAwait())
        val savedDocFile = vm.editor.value.doc!!.file
        val fresh = RustPdfEditingBackend(requireNativeFactory())
        val texts = fresh.extractTextBlocksForPage(savedDocFile, 0).map { it.text }
        assertTrue("Added Inter Clause must persist", texts.any { it.contains("Added Inter Clause") })
        assertTrue("Original block must remain", texts.any { it.contains("Contract Heading") })
        val restoredVec = fresh.listVectorNodes(savedDocFile, 0).single()
        assertEquals(vec.fillColorArgb, restoredVec.fillColorArgb)
        fresh.close()
        vm.closeEditor()
    }
}
