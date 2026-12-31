package com.mattar.app.pdf

import android.app.Application
import android.graphics.RectF
import android.os.Looper
import com.mattar.app.features.AppViewModel
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfRect
import com.mattar.app.pdf.scene.NativeLayerPreviewPdfs
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.NativeRedactionResult
import com.mattar.app.pdf.scene.NativeTextNode
import com.mattar.app.pdf.scene.NativeVectorNode
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pdf.scene.SaveMode
import com.mattar.app.pdf.scene.SceneMutationResult
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RedactPatternCachingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        PdfBoxRuntime.ensureInitialized(RuntimeEnvironment.getApplication())
    }

    private fun createSyntheticPdf(name: String, pageCount: Int): File {
        val file = File(tempFolder.root, name)
        PDDocument().use { doc ->
            repeat(pageCount) { pageIdx ->
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Page ${pageIdx + 1} contact user$pageIdx@example.com SSN 123-45-6789 CONFIDENTIAL")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun createSpyBackend(
        pageCount: Int,
        readingOrderCalls: AtomicInteger,
        redactRegionCalls: AtomicInteger = AtomicInteger(0),
        ignoredRoot: File? = null,
    ): RustPdfEditingBackend = RustPdfEditingBackend(
        sessionFactory = object : NativePdfSessionFactory {
            private fun buildSession(bytes: ByteArray, countReadingOrder: Boolean): NativePdfSession = object : NativePdfSession {
                override fun pageCount(): Int = pageCount

                override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = listOf(
                    NativeTextNode(
                        id = "n_$pageIndex",
                        pageIndex = pageIndex,
                        text = "Page ${pageIndex + 1} contact user$pageIndex@example.com SSN 123-45-6789 CONFIDENTIAL",
                        leftPt = 72f,
                        topPt = 80f,
                        rightPt = 492f,
                        bottomPt = 94f,
                        pageWidthPt = 612f,
                        pageHeightPt = 792f,
                        fontKey = "Helvetica",
                        fontFamily = "Helvetica",
                        fontSizePt = 12f,
                        colorArgb = 0xFF000000.toInt(),
                        isBold = false,
                        isItalic = false,
                    ),
                )

                override fun listTextNodesReadingOrder(pageIndex: Int): List<NativeTextNode> {
                    if (countReadingOrder) readingOrderCalls.incrementAndGet()
                    return listTextNodes(pageIndex)
                }

                override fun promoteNode(pageIndex: Int, nodeId: String) =
                    SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(bytes, null)

                override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) =
                    SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                override fun replaceText(pageIndex: Int, nodeId: String, newText: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?, timestampMs: Long) =
                    SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                override fun applyInlineStyle(
                    pageIndex: Int,
                    nodeId: String,
                    startChar: Int,
                    endChar: Int,
                    bold: Boolean?,
                    italic: Boolean?,
                    underline: Boolean?,
                    colorArgb: Int?,
                    fontSizePt: Float?,
                    timestampMs: Long,
                    strikethrough: Boolean?,
                    fontFamily: String?,
                    highlightColorArgb: Int?,
                    clearHighlight: Boolean,
                    charSpacingPt: Float?,
                    leadingPt: Float?,
                ) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) =
                    SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                    SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

                override fun recolorVectorNode(pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?, timestampMs: Long) =
                    SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long): NativeRedactionResult {
                    val count = redactRegionCalls.incrementAndGet()
                    return NativeRedactionResult(
                        mutation = SceneMutationResult(count.toLong(), pageIndex, 1, null, true, false, true),
                        strippedNodeCount = 1,
                    )
                }

                override fun compileSave(mode: SaveMode): ByteArray = bytes

                override fun close() = Unit
            }

            override fun openBytes(pdfBytes: ByteArray): NativePdfSession = buildSession(pdfBytes, countReadingOrder = true)

            override fun openFile(file: File): NativePdfSession {
                val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                val ignoredPrefix = ignoredRoot?.let { runCatching { it.canonicalPath }.getOrNull() + File.separator }
                val ignored = ignoredPrefix != null && canonical.startsWith(ignoredPrefix)
                return buildSession(runCatching { file.readBytes() }.getOrDefault(ByteArray(0)), countReadingOrder = !ignored)
            }
        },
    )

    private fun awaitWithMainLooper(latch: CountDownLatch, timeoutMs: Long = 15_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (latch.count > 0 && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (latch.await(25, TimeUnit.MILLISECONDS)) return true
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return latch.count == 0L
    }

    @Test
    fun inMemoryFindPatternMatchDetails_matchesFileOverloadExactly() {
        val pdfFile = createSyntheticPdf("equiv.pdf", pageCount = 4)
        val readingOrderCalls = AtomicInteger(0)
        val spyBackend = createSpyBackend(pageCount = 4, readingOrderCalls = readingOrderCalls)
        val engine = PdfDocumentOperations(textBackend = spyBackend)

        val regexes = listOf(
            Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}"""),
            Regex("""\b\d{3}-\d{2}-\d{4}\b"""),
        )
        val fileMatches = engine.findPatternMatchDetails(pdfFile, regexes, customQuery = "CONFIDENTIAL")
        val blocks = engine.extractRedactionTextBlocks(pdfFile)
        val memoryMatches = engine.findPatternMatchDetails(blocks, regexes, customQuery = "CONFIDENTIAL")

        assertEquals(fileMatches.size, memoryMatches.size)
        assertEquals(12, memoryMatches.size)
        for (i in fileMatches.indices) {
            assertEquals(fileMatches[i].pageIndex, memoryMatches[i].pageIndex)
            assertEquals(fileMatches[i].matchedText, memoryMatches[i].matchedText)
            assertEquals(fileMatches[i].boundsPt, memoryMatches[i].boundsPt)
        }
        spyBackend.close()
    }

    @Test
    fun redactSession_extractsOnceAcross10Edits2ChipTogglesAnd1Confirm() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as Application
        val pdfFile = createSyntheticPdf("session_10_edits.pdf", pageCount = 5)
        val readingOrderCalls = AtomicInteger(0)
        val redactCalls = AtomicInteger(0)
        val spyBackend = createSpyBackend(
            pageCount = 5,
            readingOrderCalls = readingOrderCalls,
            redactRegionCalls = redactCalls,
            ignoredRoot = File(app.filesDir, "documents"),
        )

        val vm = AppViewModel(app)
        vm.rustBackendOverride = spyBackend
        val doc = PdfDocument(
            id = "doc-smart-redact-1",
            name = pdfFile.name,
            filePath = pdfFile.absolutePath,
            sizeBytes = pdfFile.length(),
            pageCount = 5,
            addedAt = pdfFile.lastModified(),
            modifiedAt = pdfFile.lastModified(),
        )

        val emailRx = Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
        val ssnRx = Regex("""\b\d{3}-\d{2}-\d{4}\b""")

        // Single extraction for the Smart Redact sheet session
        val fpLastModified = doc.file.lastModified()
        val fpLength = doc.file.length()
        val extractedBlocks = vm.extractRedactionTextBlocksForDocument(doc)
        assertEquals("Extraction should read each page once", 5, readingOrderCalls.get())

        // 10 keyword edits + 2 chip toggles in memory
        val keywords = listOf("C", "CO", "CON", "CONF", "CONFI", "CONFID", "CONFIDE", "CONFIDEN", "CONFIDENT", "CONFIDENTIAL")
        var latestMatches: List<PatternMatchDetail> = emptyList()
        for (kw in keywords) {
            latestMatches = vm.pdfOps.findPatternMatchDetails(extractedBlocks, listOf(emailRx, ssnRx), kw)
        }
        // 2 chip toggles
        latestMatches = vm.pdfOps.findPatternMatchDetails(extractedBlocks, listOf(emailRx), "CONFIDENTIAL")
        latestMatches = vm.pdfOps.findPatternMatchDetails(extractedBlocks, listOf(emailRx, ssnRx), "CONFIDENTIAL")

        assertEquals("In-memory edits and chip toggles must not re-extract", 5, readingOrderCalls.get())
        assertEquals(15, latestMatches.size)

        // 1 confirm using precomputed matches
        val latch = CountDownLatch(1)
        var redactedCount = -1
        var resultDoc: PdfDocument? = null
        vm.redactDocumentByPatternsAsync(
            doc = doc,
            regexes = listOf(emailRx, ssnRx),
            customQuery = "CONFIDENTIAL",
            saveAsCopy = true,
            precomputedMatches = PrecomputedRedactionMatches(
                matches = latestMatches,
                fileLastModified = fpLastModified,
                fileLength = fpLength,
            ),
        ) { count, updated ->
            redactedCount = count
            resultDoc = updated
            latch.countDown()
        }

        assertTrue("Redaction should complete", awaitWithMainLooper(latch))
        assertEquals(15, redactedCount)
        assertNotNull(resultDoc)
        assertEquals("Confirm must reuse precomputed matches without re-extracting", 5, readingOrderCalls.get())
        assertTrue("Native redactRegion should be called", redactCalls.get() > 0)
        spyBackend.close()
    }

    @Test
    fun redactDocumentByPatternsAsync_fallsBackToReExtractionWhenFileFingerprintChanges() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as Application
        val pdfFile = createSyntheticPdf("fingerprint_change.pdf", pageCount = 3)
        val readingOrderCalls = AtomicInteger(0)
        val spyBackend = createSpyBackend(
            pageCount = 3,
            readingOrderCalls = readingOrderCalls,
            ignoredRoot = File(app.filesDir, "documents"),
        )

        val vm = AppViewModel(app)
        vm.rustBackendOverride = spyBackend
        val doc = PdfDocument(
            id = "doc-fp-change",
            name = pdfFile.name,
            filePath = pdfFile.absolutePath,
            sizeBytes = pdfFile.length(),
            pageCount = 3,
            addedAt = pdfFile.lastModified(),
            modifiedAt = pdfFile.lastModified(),
        )

        val emailRx = Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
        val stalePrecomputed = PrecomputedRedactionMatches(
            matches = listOf(PatternMatchDetail(0, "stale@example.com", RectF(10f, 10f, 50f, 20f))),
            fileLastModified = doc.file.lastModified() - 5000L, // Changed mtime
            fileLength = doc.file.length(),
        )

        val latch = CountDownLatch(1)
        var redactedCount = -1
        vm.redactDocumentByPatternsAsync(
            doc = doc,
            regexes = listOf(emailRx),
            customQuery = "",
            saveAsCopy = true,
            precomputedMatches = stalePrecomputed,
        ) { count, _ ->
            redactedCount = count
            latch.countDown()
        }

        assertTrue("Redaction with stale fingerprint should complete", awaitWithMainLooper(latch))
        assertEquals("Should re-extract all 3 pages when fingerprint is stale", 3, readingOrderCalls.get())
        assertEquals("Should redact freshly extracted matches (3 pages)", 3, redactedCount)
        spyBackend.close()
    }

    @Test
    fun fiftyPageInMemoryMatching_completesUnder50ms() {
        val pdfFile = createSyntheticPdf("bench_50p.pdf", pageCount = 50)
        val readingOrderCalls = AtomicInteger(0)
        val spyBackend = createSpyBackend(pageCount = 50, readingOrderCalls = readingOrderCalls)
        val engine = PdfDocumentOperations(textBackend = spyBackend)

        val regexes = listOf(
            Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}"""),
            Regex("""\b\d{3}-\d{2}-\d{4}\b"""),
        )
        val blocks = engine.extractRedactionTextBlocks(pdfFile)
        assertEquals(50, readingOrderCalls.get())

        // Warmup
        engine.findPatternMatchDetails(blocks, regexes, "CONFIDENTIAL")

        val startNs = System.nanoTime()
        val matches = engine.findPatternMatchDetails(blocks, regexes, "CONFIDENTIAL")
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        assertEquals(150, matches.size)
        assertEquals("In-memory benchmark must not trigger native extraction", 50, readingOrderCalls.get())
        assertTrue("Expected 50-page in-memory matching < 50ms, got ${elapsedMs}ms", elapsedMs < 50.0)
        spyBackend.close()
    }

    @Test
    fun encryptedPdfPreview_decryptsOnceAndLeavesZeroTempFiles() = runBlocking {
        val plainPdf = createSyntheticPdf("plain_for_enc.pdf", pageCount = 2)
        val encPdf = File(tempFolder.root, "encrypted_redact.pdf")
        val workDir = File(tempFolder.root, "enc_work_dir").apply { mkdirs() }
        assertTrue(
            PdfPasswordHelper.encryptFile(
                plainPdf,
                encPdf,
                EncryptionConfig(userPassword = "secret-pass", ownerPassword = "secret-pass"),
            ),
        )
        assertTrue(PdfPasswordHelper.isPasswordProtected(encPdf))

        val readingOrderCalls = AtomicInteger(0)
        val spyBackend = createSpyBackend(pageCount = 2, readingOrderCalls = readingOrderCalls)
        val engine = PdfDocumentOperations(textBackend = spyBackend)

        val blocks = PdfPasswordHelper.withDecryptedTempFile(encPdf, "secret-pass", workDir) { readable ->
            engine.extractRedactionTextBlocks(readable)
        }
        assertEquals(2, readingOrderCalls.get())

        // Multiple queries reuse extracted blocks with zero further decryptions or extractions
        val rx = listOf(Regex("""\b\d{3}-\d{2}-\d{4}\b"""))
        val m1 = engine.findPatternMatchDetails(blocks, rx, "CONFIDENTIAL")
        val m2 = engine.findPatternMatchDetails(blocks, rx, "user0@example.com")
        assertEquals(4, m1.size)
        assertEquals(3, m2.size)
        assertEquals(2, readingOrderCalls.get())

        val leftover = workDir.listFiles { _, name -> name.startsWith(".tmp_unlocked_") }.orEmpty()
        assertEquals("Zero .tmp_unlocked_*.pdf files should remain", 0, leftover.size)
        assertTrue("Encrypted source must remain encrypted", PdfPasswordHelper.isPasswordProtected(encPdf))
        spyBackend.close()
    }

    @Test
    fun extractRedactionTextBlocks_makesZeroPdfBoxOpensWhenRustSucceeds() {
        // Use a non-PDF file: if PDFBox PDDocument.load were called it would fail or throw;
        // with native charBounds from Rust, Smart Redact extracts blocks and matches cleanly with zero PDFBox opens.
        val notAPdf = File(tempFolder.root, "not_a_pdf.bin").apply {
            writeText("not-a-valid-pdf-header")
        }
        val lineText = "Prefix secret@corp.io Suffix"
        val fakeCharBoxes = lineText.indices.map { i ->
            PdfRect(
                left = 50f + i * 7f,
                top = 100f,
                right = 50f + (i + 1) * 7f,
                bottom = 112f,
            )
        }
        val spyBackend = RustPdfEditingBackend(
            sessionFactory = NativePdfSessionFactory {
                object : NativePdfSession {
                    override fun pageCount(): Int = 1

                    override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = listOf(
                        NativeTextNode(
                            id = "n_0",
                            pageIndex = 0,
                            text = lineText,
                            leftPt = 50f,
                            topPt = 100f,
                            rightPt = 50f + lineText.length * 7f,
                            bottomPt = 112f,
                            pageWidthPt = 612f,
                            pageHeightPt = 792f,
                            fontKey = "F1",
                            fontFamily = "Helvetica",
                            fontSizePt = 12f,
                            colorArgb = 0xFF000000.toInt(),
                            isBold = false,
                            isItalic = false,
                        ),
                    )

                    override fun listTextNodeDetails(pageIndex: Int): List<com.mattar.app.pdf.scene.NativeTextNodeDetail> = listOf(
                        com.mattar.app.pdf.scene.NativeTextNodeDetail(
                            id = "n_0",
                            pageIndex = 0,
                            alignmentCode = 0,
                            wrapWidthPt = 300f,
                            leadingPt = 14f,
                            lineCount = 1,
                            lines = listOf(
                                com.mattar.app.pdf.scene.NativeTextLineSummary(
                                    lineIndex = 0,
                                    text = lineText,
                                    leftPt = 50f,
                                    topPt = 100f,
                                    rightPt = 50f + lineText.length * 7f,
                                    bottomPt = 112f,
                                    baselinePt = 110f,
                                    charBounds = fakeCharBoxes,
                                ),
                            ),
                        ),
                    )

                    override fun promoteNode(pageIndex: Int, nodeId: String) =
                        SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0), null)

                    override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) =
                        SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun replaceText(pageIndex: Int, nodeId: String, newText: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?, timestampMs: Long) =
                        SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun applyInlineStyle(pageIndex: Int, nodeId: String, startChar: Int, endChar: Int, bold: Boolean?, italic: Boolean?, underline: Boolean?, colorArgb: Int?, fontSizePt: Float?, timestampMs: Long, strikethrough: Boolean?, fontFamily: String?, highlightColorArgb: Int?, clearHighlight: Boolean, charSpacingPt: Float?, leadingPt: Float?) =
                        SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) =
                        SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                        SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

                    override fun recolorVectorNode(pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?, timestampMs: Long) =
                        SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                        NativeRedactionResult(SceneMutationResult(1, pageIndex, 0, null, true, false, true), 1)

                    override fun compileSave(mode: SaveMode): ByteArray = ByteArray(0)

                    override fun close() = Unit
                }
            },
        )
        val engine = PdfDocumentOperations(textBackend = spyBackend)
        val blocks = engine.extractRedactionTextBlocks(notAPdf)
        assertEquals(1, blocks.size)
        assertEquals(lineText.length, blocks[0].lines[0].charBounds.size)

        val emailRx = listOf(Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}"""))
        val matches = engine.findPatternMatchDetails(blocks, emailRx)
        assertEquals(1, matches.size)
        val startIdx = lineText.indexOf("secret@corp.io")
        val endIdx = startIdx + "secret@corp.io".length - 1
        assertEquals(50f + startIdx * 7f, matches[0].boundsPt.left, 0.01f)
        assertEquals(50f + (endIdx + 1) * 7f, matches[0].boundsPt.right, 0.01f)
        spyBackend.close()
    }

    @Test
    fun nativeCroppedPdfRedact_producesAccurateCharBoundsAndPreservesAdjacentWords() {
        val rustBackend = RustPdfEditingBackend.tryCreate()
        assertNotNull("Host native Rust backend must be available when MATTAR_REQUIRE_NATIVE_E2E=1", rustBackend)
        val backend = rustBackend!!

        val croppedFile = File(tempFolder.root, "cropped_smart_redact.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            // Non-zero /CropBox origin (80, 60) -> (540, 740)
            page.cropBox = PDRectangle(80f, 60f, 460f, 680f)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(120f, 680f)
                cs.showText("iiiiii secret@crop.org WWWWWW")
                cs.endText()
            }
            doc.save(croppedFile)
        }

        val engine = PdfDocumentOperations(textBackend = backend)
        val blocks = engine.extractRedactionTextBlocks(croppedFile)
        assertTrue("Should extract cropped page text blocks", blocks.isNotEmpty())
        val line = blocks.flatMap { it.lines }.first { it.text.contains("secret@crop.org") }
        assertEquals(
            "Native per-character bounds must be populated for cropped PDF line",
            line.text.length,
            line.charBounds.size,
        )

        val emailRx = listOf(Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}"""))
        val matches = engine.findPatternMatchDetails(blocks, emailRx)
        assertEquals(1, matches.size)
        val matchBox = matches[0].boundsPt

        // Verify matchBox does NOT fall back to uniform interpolation (narrow 'i' prefix makes real left < uniform left)
        val startIdx = line.text.indexOf("secret@crop.org")
        val uniformLeft = line.bounds.left + (startIdx.toFloat() / line.text.length) * line.bounds.width()
        assertTrue(
            "Match box should use true proportional glyph bounds (actual left=${matchBox.left} vs uniform=$uniformLeft)",
            matchBox.left < uniformLeft - 2f,
        )
        // Verify CropBox origin (80pt) was subtracted: text starts at x=120-80=40pt, not 120pt
        assertTrue("Match box must be in CropBox-relative coordinates (left=${matchBox.left})", matchBox.left < 95f)

        val res = backend.redactAreasTrue(
            croppedFile,
            listOf(0 to PdfRect(matchBox.left, matchBox.top, matchBox.right, matchBox.bottom)),
        )
        assertTrue("Cropped PDF redaction must succeed: ${res.errorMessage}", res.applied)

        val afterText = backend.openIsolatedSession(croppedFile).use { it.extractAllText().joinToString("\n\n") }
        assertTrue("Redacted email must be removed (got: $afterText)", !afterText.contains("secret@crop.org"))
        assertTrue("Leading adjacent word must survive (got: $afterText)", afterText.contains("iiiiii"))
        assertTrue("Trailing adjacent word must survive (got: $afterText)", afterText.contains("WWWWWW"))
        backend.close()
    }
}
