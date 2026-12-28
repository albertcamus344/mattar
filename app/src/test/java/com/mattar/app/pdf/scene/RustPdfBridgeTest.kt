package com.mattar.app.pdf.scene

import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.model.PdfRect
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextRun
import com.mattar.app.model.PdfTextStyle
import com.mattar.app.model.TextAlignment
import com.mattar.app.pdf.AddTextRequest
import com.mattar.app.pdf.CaretGeometry
import com.mattar.app.pdf.InlineStyleOp
import com.mattar.app.pdf.LivePdfGlyphSession
import com.mattar.app.pdf.TextEditOutcome
import com.mattar.app.pdf.TextEditRequest
import com.mattar.app.pdf.scene.NativeVectorNode
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uniffi.mattar_ffi.FfiAddTextRequest
import uniffi.mattar_ffi.FfiAddedTextResult
import uniffi.mattar_ffi.FfiLayerPreviewPdfs
import uniffi.mattar_ffi.FfiMutationFrame
import uniffi.mattar_ffi.FfiPagePreview
import uniffi.mattar_ffi.FfiRect
import uniffi.mattar_ffi.FfiRedactionResult
import uniffi.mattar_ffi.FfiSaveMode
import uniffi.mattar_ffi.FfiTextLineSummary
import uniffi.mattar_ffi.FfiTextNode
import uniffi.mattar_ffi.FfiTextNodeDetail
import uniffi.mattar_ffi.FfiTextRunSummary
import uniffi.mattar_ffi.FfiVectorNode
import uniffi.mattar_ffi.MattarDocumentHandle
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RustPdfBridgeTest {
    /**
     * In-memory test double mimicking `mattar-ffi-uniffi` `MattarDocumentHandle` behavior
     * (MTRD binary display list emission, transform, delete, true redaction, layer preview PDFs,
     * O(1) undo/redo, and incremental vs. full-optimize save).
     */
    private class FakeNativePdfSession(
        initialPdf: ByteArray,
    ) : NativePdfSession {
        private var currentPdf: ByteArray = initialPdf
        private var revision: Long = 1L
        private var text: String = "Original Mattar"
        private var nodeDeleted: Boolean = false
        private var redactedCount: Int = 0
        private val undoHistory = ArrayDeque<String>()
        private val redoHistory = ArrayDeque<String>()
        private var lastSaveMode: SaveMode? = null
        val promotedNodeIds = mutableSetOf<String>()
        var replaceTextCalls = 0
        var setSelectionCalls = 0
        val styleCalls = mutableListOf<StyleCall>()
        var initialBold: Boolean = false
        var initialColorArgb: Int = 0xFF000000.toInt()

        data class StyleCall(
            val bold: Boolean?,
            val italic: Boolean?,
            val underline: Boolean?,
            val colorArgb: Int?,
            val fontSizePt: Float?,
            val leadingPt: Float? = null,
            val charSpacingPt: Float? = null,
            val startChar: Int = -1,
            val endChar: Int = -1,
            val strikethrough: Boolean? = null,
            val fontNameOverride: String? = null,
            val highlightColorArgb: Int? = null,
            val clearHighlight: Boolean = false,
        )

        override fun pageCount(): Int = 1

        override fun listTextNodes(pageIndex: Int): List<NativeTextNode> {
            if (pageIndex != 0 || nodeDeleted) return emptyList()
            return listOf(
                NativeTextNode(
                    id = "p0_text_1",
                    pageIndex = 0,
                    text = text,
                    leftPt = 72f,
                    topPt = 80f,
                    rightPt = 172f,
                    bottomPt = 100f,
                    pageWidthPt = 612f,
                    pageHeightPt = 792f,
                    fontKey = "Helvetica",
                    fontSizePt = 12f,
                    colorArgb = initialColorArgb,
                    isBold = initialBold,
                    isItalic = false,
                ),
            )
        }

        override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult {
            promotedNodeIds.add(nodeId)
            revision++
            return makeFrame(pageIndex, 0, emitMtrd = true, needsRebake = true)
        }

        override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs {
            val suppressed = promotedNodeIds.joinToString(",")
            return NativeLayerPreviewPdfs(
                underlayPdf = "%PDF-1.4\n%underlay-$pageIndex;suppressed=$suppressed\n%%EOF\n".toByteArray(),
                overlayPdf = null,
            )
        }

        override fun setSelection(
            pageIndex: Int,
            nodeId: String,
            caretIndex: Int,
            selectionStart: Int?,
            selectionEnd: Int?,
        ): SceneMutationResult {
            setSelectionCalls++
            revision++
            return makeFrame(pageIndex, 0, emitMtrd = true, needsRebake = false)
        }

        override fun replaceText(
            pageIndex: Int,
            nodeId: String,
            newText: String,
            caretIndex: Int,
            selectionStart: Int?,
            selectionEnd: Int?,
            timestampMs: Long,
        ): SceneMutationResult {
            replaceTextCalls++
            undoHistory.addLast(text)
            redoHistory.clear()
            text = newText
            revision++
            return makeFrame(pageIndex, 0, emitMtrd = true, needsRebake = true)
        }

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
        ): SceneMutationResult {
            styleCalls.add(
                StyleCall(
                    bold = bold,
                    italic = italic,
                    underline = underline,
                    colorArgb = colorArgb,
                    fontSizePt = fontSizePt,
                    leadingPt = leadingPt,
                    charSpacingPt = charSpacingPt,
                    startChar = startChar,
                    endChar = endChar,
                    strikethrough = strikethrough,
                    fontNameOverride = fontFamily,
                    highlightColorArgb = highlightColorArgb,
                    clearHighlight = clearHighlight,
                ),
            )
            undoHistory.addLast(text)
            redoHistory.clear()
            revision++
            return makeFrame(pageIndex, 0, emitMtrd = true, needsRebake = false)
        }

        override fun moveVectorNode(
            pageIndex: Int,
            nodeId: String,
            dxPt: Float,
            dyPt: Float,
            timestampMs: Long,
        ): SceneMutationResult = makeFrame(pageIndex, 0, emitMtrd = false, needsRebake = false)

        override fun deleteVectorNode(
            pageIndex: Int,
            nodeId: String,
            timestampMs: Long,
        ): SceneMutationResult = makeFrame(pageIndex, 0, emitMtrd = false, needsRebake = false)

        override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

        override fun recolorVectorNode(
            pageIndex: Int,
            nodeId: String,
            fillArgb: Int?,
            strokeArgb: Int?,
            strokeWidthPt: Float?,
            timestampMs: Long,
        ): SceneMutationResult = makeFrame(pageIndex, 0, emitMtrd = false, needsRebake = false)

        override fun transformNode(
            pageIndex: Int,
            nodeId: String,
            dxPt: Float,
            dyPt: Float,
            scaleX: Float,
            scaleY: Float,
            timestampMs: Long,
        ): SceneMutationResult {
            undoHistory.addLast(text)
            redoHistory.clear()
            revision++
            return makeFrame(pageIndex, 0, emitMtrd = false, needsRebake = false)
        }

        override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long): SceneMutationResult {
            undoHistory.addLast(text)
            redoHistory.clear()
            nodeDeleted = true
            revision++
            return makeFrame(pageIndex, 0, emitMtrd = false, needsRebake = true)
        }

        override fun redactRegion(
            pageIndex: Int,
            rectPt: PdfRect,
            fillColorArgb: Int,
            timestampMs: Long,
        ): NativeRedactionResult {
            undoHistory.addLast(text)
            redoHistory.clear()
            val stripped = if (!nodeDeleted && rectPt.contains(100f, 92f)) {
                nodeDeleted = true
                text = ""
                1
            } else {
                0
            }
            redactedCount += stripped
            revision++
            return NativeRedactionResult(
                mutation = makeFrame(pageIndex, 0, emitMtrd = false, needsRebake = true),
                strippedNodeCount = stripped,
            )
        }

        override fun compileSave(mode: SaveMode): ByteArray {
            lastSaveMode = mode
            val marker = "\n%mattar-mode=${mode.name};text=$text;deleted=$nodeDeleted\n"
            return currentPdf + marker.toByteArray()
        }

        override fun close() = Unit

        private fun makeFrame(pageIndex: Int, dirtyMask: Int, emitMtrd: Boolean, needsRebake: Boolean): SceneMutationResult {
            val buf: ByteBuffer? = if (emitMtrd) {
                DisplayListTestEncoder.encode(
                    revision = revision,
                    outlines = emptyList(),
                    glyphs = text.mapIndexed { idx, ch ->
                        DisplayListCodec.PositionedGlyphRecord(
                            outlineId = 0,
                            xPt = 72f + idx * 7f,
                            baselinePt = 92f,
                            fontSizePt = 12f,
                            rotationDeg = 0f,
                            colorArgb = 0xFF000000.toInt(),
                            charIndex = idx,
                            charUtf16 = ch,
                            renderMode = 0,
                            styleFlags = 0,
                        )
                    },
                    caretStops = listOf(CaretGeometry(0, 72f, 80f, 12f, 0)),
                    selectionRects = emptyList(),
                    underlines = emptyList(),
                )
            } else {
                null
            }
            return SceneMutationResult(
                revision = revision,
                pageIndex = pageIndex,
                dirtyMask = dirtyMask,
                displayList = buf,
                canUndo = undoHistory.isNotEmpty(),
                canRedo = redoHistory.isNotEmpty(),
                needsStaticRebake = needsRebake,
            )
        }
    }

    private fun createSamplePdf(dir: File): File {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
        val pdfFile = File(dir, "save_sample.pdf")
        PDDocument().use { doc ->
            val page = PDPage()
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("Original Mattar")
                cs.endText()
            }
            doc.save(pdfFile)
        }
        return pdfFile
    }

    @Test
    fun tryCreate_returnsNullWhenNativeUnavailable_andSelectsRustWhenFactoryPresent() {
        val detected = RustPdfEditingBackend.tryCreate()
        val hasUniFfiOnClasspath = runCatching { Class.forName("uniffi.mattar_ffi.MattarDocumentHandle") }.isSuccess
        if (!UniFfiPdfBridgeLoader.isRustCoreAvailable() || !hasUniFfiOnClasspath) {
            assertNull(detected)
        } else {
            assertNotNull(detected)
            detected!!.close()
        }

        val rustBackend = RustPdfEditingBackend.tryCreate(
            nativeFactoryOverride = NativePdfSessionFactory { bytes -> FakeNativePdfSession(bytes) },
        )
        assertNotNull(rustBackend)
        rustBackend!!.close()
    }

    @Test
    fun rustBackend_commitTextEdit_andComplexScriptGuards_applyAndReopen() {
        val tempDir = Files.createTempDirectory("mattar_bridge_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            val backend = RustPdfEditingBackend(
                sessionFactory = NativePdfSessionFactory { bytes -> FakeNativePdfSession(bytes) },
            )

            // 1. Live text commit writes incremental save atomically
            val block = PdfTextBlock(
                id = "p0_text_1",
                pageIndex = 0,
                text = "Original Mattar",
                x = 72f,
                y = 80f,
                width = 100f,
                height = 20f,
                fontSize = 12f,
                fontName = "Helvetica",
                lineCount = 1,
            )
            val outcome = backend.commitTextEdit(pdfFile, TextEditRequest(block = block, text = "Updated Rust"))
            assertTrue(outcome.applied)
            val savedText = String(pdfFile.readBytes())
            assertTrue(savedText.contains("mattar-mode=INCREMENTAL"))
            assertTrue(savedText.contains("text=Updated Rust"))

            // Complex scripts (RTL/CJK) are explicitly read-only
            val rtlOutcome = backend.commitTextEdit(pdfFile, TextEditRequest(block = block, text = "مرحبا"))
            assertTrue(rtlOutcome is TextEditOutcome.Unsupported)
            val cjkOutcome = backend.commitTextEdit(pdfFile, TextEditRequest(block = block, text = "日本語"))
            assertTrue(cjkOutcome is TextEditOutcome.Unsupported)

            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun liveGlyphSession_usesNativeRustMtrdLayout_underlayBake_and_blockHelpers() {
        val tempDir = Files.createTempDirectory("mattar_live_rust_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            lateinit var fakeSession: FakeNativePdfSession
            val backend = RustPdfEditingBackend(
                sessionFactory = NativePdfSessionFactory { bytes ->
                    FakeNativePdfSession(bytes).also { fakeSession = it }
                },
            )
            // Single source of truth: blocks extracted directly from Rust preserve exact node IDs
            val extracted = backend.extractTextBlocks(pdfFile)
            assertEquals(1, extracted.size)
            val block = extracted.first()
            assertEquals("p0_text_1", block.id)

            val session = LivePdfGlyphSession.open(pdfFile, block, backend)
            assertNotNull(session)
            assertTrue(session!!.isNativeRustActive)
            // Opening a live session immediately promotes the node for `3 Tr` underlay suppression
            assertTrue(fakeSession.promotedNodeIds.contains("p0_text_1"))

            val underlayText = String(fakeSession.buildLayerPreviewPdfs(0).underlayPdf)
            assertTrue(underlayText.contains("%underlay-0"))
            assertTrue(underlayText.contains("suppressed=p0_text_1"))

            // Initial unchanged layout uses setSelection (no spurious replaceText mutation)
            val initialLayout = session.layoutText("Original Mattar", caretIndex = 4)
            assertEquals(0, fakeSession.replaceTextCalls)
            assertEquals(1, fakeSession.setSelectionCalls)
            val selected = initialLayout.withSelection(caretIndex = 8, selectionRange = 0..8)
            assertEquals(1, selected.selectionRectsPt.size)

            val layout = session.layoutText("Hello Rust", caretIndex = 5)
            assertEquals(1, fakeSession.replaceTextCalls)
            assertEquals("Hello Rust", layout.text)
            assertEquals("Hello Rust".length, layout.glyphs.size)
            assertNotNull(layout.caretStops.firstOrNull())
            session.close()

            assertTrue(backend.moveTextBlock(pdfFile, block, dxPt = 10f, dyPt = -5f))
            assertTrue(backend.redactAreaTrue(pdfFile, 0, PdfRect(60f, 70f, 200f, 120f)))
            assertTrue(String(pdfFile.readBytes()).contains("mattar-mode=FULL_OPTIMIZE"))

            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun resolveNodeId_requiresExactIdMatch_andNeverFuzzyJumpsViaHitTest() {
        val tempDir = Files.createTempDirectory("mattar_resolve_exact_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            lateinit var fakeSession: FakeNativePdfSession
            val backend = RustPdfEditingBackend(
                sessionFactory = NativePdfSessionFactory { bytes ->
                    FakeNativePdfSession(bytes).also { fakeSession = it }
                },
            )
            // Initialize active session via extractTextBlocks
            val extracted = backend.extractTextBlocks(pdfFile)
            assertEquals(1, extracted.size)

            // Coordinates overlap p0_text_1 (so hitTest would match), but ID does not exist.
            val staleBlock = extracted.first().copy(id = "p0_text_stale_missing")
            assertNull(backend.resolveNodeId(fakeSession, staleBlock))
            val outcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = staleBlock, text = "Should Not Mutate Neighbor"),
            )
            assertTrue(outcome is TextEditOutcome.Unsupported)
            assertEquals(0, fakeSession.replaceTextCalls)
            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun textOnlyEdits_neverCallApplyInlineStyle_andBoldToggleRevertsCleanly() {
        val tempDir = Files.createTempDirectory("mattar_style_preserve_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            val createdSessions = mutableListOf<FakeNativePdfSession>()
            val backend = RustPdfEditingBackend(
                sessionFactory = NativePdfSessionFactory { bytes ->
                    FakeNativePdfSession(bytes).apply {
                        initialBold = true
                        initialColorArgb = 0xFF1A2B3C.toInt()
                    }.also { createdSessions.add(it) }
                },
            )
            val block = backend.extractTextBlocks(pdfFile).first()
            val commitSession = createdSessions.first()
            assertTrue(block.style?.isBold == true)

            // 1. Live session: typing with colorOverride == block.colorArgb & matching bold must NOT call applyInlineStyle
            val live = LivePdfGlyphSession.open(pdfFile, block, backend)
            val liveSession = createdSessions.last()
            assertTrue(live.isNativeRustActive)
            assertTrue(liveSession !== commitSession)

            live.layoutText(
                liveText = "Original Mattar!",
                colorOverride = block.colorArgb,
                bold = true,
                italic = false,
                underline = false,
            )
            assertTrue(
                "Text-only live edit with matching color/bold must not invoke applyInlineStyle",
                liveSession.styleCalls.isEmpty(),
            )

            // 2. Sequential backspacing must decrement cleanly with zero prefix duplication
            val backspaceSteps = listOf("Original Mattar", "Original Flu", "Original Fl", "Original F")
            for (step in backspaceSteps) {
                val res = live.layoutText(
                    liveText = step,
                    colorOverride = block.colorArgb,
                    bold = true,
                )
                assertEquals(step, res.text)
            }
            assertTrue(liveSession.styleCalls.isEmpty())

            // 3. Toggling bold OFF -> ON via explicit InlineStyleOps emits bold=false then bold=true without flattening other attributes
            val boldOffOp = InlineStyleOp(startChar = 0, endChar = Int.MAX_VALUE, bold = false)
            live.layoutText(liveText = "Original F", colorOverride = block.colorArgb, bold = false, inlineStyleOps = listOf(boldOffOp))
            assertEquals(1, liveSession.styleCalls.size)
            assertEquals(false, liveSession.styleCalls.last().bold)
            assertNull(liveSession.styleCalls.last().colorArgb)

            val boldOnOp = InlineStyleOp(startChar = 0, endChar = Int.MAX_VALUE, bold = true)
            live.layoutText(liveText = "Original F", colorOverride = block.colorArgb, bold = true, inlineStyleOps = listOf(boldOffOp, boldOnOp))
            assertEquals(2, liveSession.styleCalls.size)
            assertEquals(true, liveSession.styleCalls.last().bold)
            assertNull(liveSession.styleCalls.last().colorArgb)
            live.close()

            // 4. Commit text-only edit on a bold/colored block with matching formatting must NOT invoke applyInlineStyle
            commitSession.styleCalls.clear()
            val commitOutcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(
                    block = block,
                    text = "Updated Bold Text",
                    color = block.colorArgb,
                    bold = true,
                    italic = false,
                    underline = false,
                    fontScale = 1f,
                ),
            )
            assertTrue(commitOutcome.applied)
            assertTrue(
                "Text-only commit on bold/colored block must not invoke applyInlineStyle",
                commitSession.styleCalls.isEmpty(),
            )

            // 5. Commit with an actual color change passes ONLY colorArgb (bold/italic/underline/fontSize remain null)
            // After Commit #1, backend resets and reloads from disk, so check the freshly opened session.
            val sessionsBeforeColor = createdSessions.size
            val colorOutcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(
                    block = block,
                    text = "Updated Bold Text",
                    color = 0xFFCC0000.toInt(),
                    bold = true,
                    italic = false,
                    underline = false,
                    fontScale = 1f,
                ),
            )
            assertTrue(colorOutcome.applied)
            assertEquals(sessionsBeforeColor + 1, createdSessions.size)
            val reloadedCommitSession = createdSessions.last()
            assertEquals(1, reloadedCommitSession.styleCalls.size)
            val call = reloadedCommitSession.styleCalls.single()
            assertEquals(0xFFCC0000.toInt(), call.colorArgb)
            assertNull(call.bold)
            assertNull(call.italic)
            assertNull(call.underline)
            assertNull(call.fontSizePt)

            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun livePreview_replaysAccumulatedInlineStyleOpsAndSelectionMovesStayCheap() {
        val tempDir = Files.createTempDirectory("mattar_live_ops_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            val sessions = mutableListOf<FakeNativePdfSession>()
            val backend = RustPdfEditingBackend(
                sessionFactory = NativePdfSessionFactory { bytes ->
                    FakeNativePdfSession(bytes).also { sessions.add(it) }
                },
            )
            val block = backend.extractTextBlocks(pdfFile).first()
            val live = LivePdfGlyphSession.open(pdfFile, block, backend)
            val liveSession = sessions.last()
            val ops = listOf(
                InlineStyleOp(startChar = 0, endChar = 8, bold = true),
                InlineStyleOp(startChar = 9, endChar = 15, colorArgb = 0xFFCC0000.toInt()),
            )

            live.layoutText(liveText = "Original Mattar", inlineStyleOps = ops)
            assertEquals(2, liveSession.styleCalls.size)
            assertEquals(0, liveSession.styleCalls[0].startChar)
            assertEquals(8, liveSession.styleCalls[0].endChar)
            assertEquals(true, liveSession.styleCalls[0].bold)
            assertEquals(9, liveSession.styleCalls[1].startChar)
            assertEquals(15, liveSession.styleCalls[1].endChar)
            assertEquals(0xFFCC0000.toInt(), liveSession.styleCalls[1].colorArgb)

            // Moving the caret/selection with the same op list must not re-shape styles.
            live.layoutText(liveText = "Original Mattar", caretIndex = 2, inlineStyleOps = ops)
            assertEquals(2, liveSession.styleCalls.size)

            // A newly appended op applies only itself; already-live ops are not replayed.
            val withUnderline = ops + InlineStyleOp(startChar = 0, endChar = 8, underline = true)
            live.layoutText(liveText = "Original Mattar", inlineStyleOps = withUnderline)
            assertEquals(3, liveSession.styleCalls.size)
            assertEquals(true, liveSession.styleCalls.last().underline)
            assertEquals(0, liveSession.styleCalls.last().startChar)
            assertEquals(8, liveSession.styleCalls.last().endChar)

            // Typing keeps styled spans in Rust; no absolute-index op may be replayed.
            live.layoutText(liveText = "Original Mattar!", inlineStyleOps = withUnderline)
            assertEquals(1, liveSession.replaceTextCalls)
            assertEquals(3, liveSession.styleCalls.size)

            // Appending after typing still applies only the new suffix op.
            val withItalic = withUnderline + InlineStyleOp(startChar = 0, endChar = 8, italic = true)
            live.layoutText(liveText = "Original Mattar!", inlineStyleOps = withItalic)
            assertEquals(4, liveSession.styleCalls.size)
            assertEquals(true, liveSession.styleCalls.last().italic)

            // A non-prefix replacement (draft reset/undo) falls back to chronological replay.
            val replaced = listOf(InlineStyleOp(startChar = 0, endChar = 8, bold = false))
            live.layoutText(liveText = "Original Mattar!", inlineStyleOps = replaced)
            assertEquals(5, liveSession.styleCalls.size)
            assertEquals(false, liveSession.styleCalls.last().bold)

            // Appended leading resolves against the effective font size of earlier live ops.
            val withFontSize = replaced + InlineStyleOp(startChar = 0, endChar = 8, fontSizePt = 20f)
            live.layoutText(liveText = "Original Mattar!", inlineStyleOps = withFontSize)
            assertEquals(6, liveSession.styleCalls.size)
            val withLeading = withFontSize + InlineStyleOp(startChar = 0, endChar = 8, lineSpacingScale = 1.5f)
            live.layoutText(liveText = "Original Mattar!", inlineStyleOps = withLeading)
            assertEquals(7, liveSession.styleCalls.size)
            assertEquals(30f, liveSession.styleCalls.last().leadingPt!!, 0.001f)

            live.close()
            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun defaultStarterPdf_tapsLine2AndPreviewsMultiRangeFormattingOnNativeRust() {
        val nativeFactory = UniFfiPdfBridgeLoader.tryCreateFactory()
        if (nativeFactory == null) {
            if (System.getenv("MATTAR_REQUIRE_NATIVE_E2E") == "1") {
                fail("MATTAR_REQUIRE_NATIVE_E2E=1 set, but UniFfiPdfBridgeLoader.tryCreateFactory() returned null")
            }
            org.junit.Assume.assumeTrue("Native Rust bridge unavailable; skipping starter PDF test", false)
        }
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
        val tempDir = Files.createTempDirectory("mattar_starter_pdf_test").toFile()
        val backend = RustPdfEditingBackend(checkNotNull(nativeFactory))
        var store: DocumentStore? = null
        var document: com.mattar.app.model.PdfDocument? = null
        try {
            val documentStore = DocumentStore(ApplicationProvider.getApplicationContext(), backend)
            store = documentStore
            val starterDoc = documentStore.listDocuments().firstOrNull { it.name.contains("Welcome to Mattar") }
                ?: documentStore.ensureSampleDocument()
                ?: error("Could not create the default Welcome to Mattar.pdf document")
            document = starterDoc

            // Test on a working copy so the seeded Starter PDF stays reusable across assertions
            val workCopy = File(tempDir, "starter_work.pdf")
            starterDoc.file.copyTo(workCopy, overwrite = true)

            val page0Blocks = backend.extractTextBlocksForPage(workCopy, 0)
            val block = page0Blocks
                .firstOrNull { it.text.contains("Open a PDF from your device, scan paper pages") }
                ?: error("Starter PDF paragraph 1 missing. Found: ${page0Blocks.map { it.text }}")
            assertTrue("Starter PDF paragraph 1 must span multiple lines", block.lines.size >= 2)
            val line2 = block.lines[1]
            val line2Start = block.text.indexOf(line2.text).coerceAtLeast(0)
            assertTrue(
                "Line 2 text '${line2.text}' must be part of '${block.text}' (lines=${block.lines.map { it.text }})",
                line2.text.isNotEmpty() && line2Start > 0,
            )

            // Tap the visual centre of line 2 and use the block-level glyph hit test (no synthetic
            // per-line node): the caret must land inside line 2's paragraph range.
            val tapX = line2.bounds.left + line2.bounds.width() * 0.5f
            val tapY = line2.bounds.centerY()
            val caret = block.hitTestCharacterIndex(tapX, tapY)
            assertTrue(
                "Caret $caret must fall inside line 2 [$line2Start, ${line2Start + line2.text.length}]",
                caret in line2Start..(line2Start + line2.text.length),
            )

            // Disjoint ranges: bold phrase on line 1, italic phrase on line 2.
            val line1 = block.lines.first()
            val boldPhrase = line1.text.trim().split(Regex("\\s+")).drop(1).take(2).joinToString(" ")
            val italicPhrase = line2.text.trim().split(Regex("\\s+")).drop(1).take(2).joinToString(" ")
            val boldStart = block.text.indexOf(boldPhrase)
            val boldEnd = boldStart + boldPhrase.length
            val italicStart = block.text.indexOf(italicPhrase, startIndex = line2Start)
            val italicEnd = italicStart + italicPhrase.length
            assertTrue(
                "Disjoint ranges invalid: bold='$boldPhrase' [$boldStart,$boldEnd) italic='$italicPhrase' [$italicStart,$italicEnd) in '${block.text}'",
                boldPhrase.isNotEmpty() && italicPhrase.isNotEmpty() &&
                    boldStart in 0 until boldEnd && boldEnd < italicStart && italicStart < italicEnd,
            )
            val ops = listOf(
                InlineStyleOp(startChar = boldStart, endChar = boldEnd, bold = true),
                InlineStyleOp(startChar = italicStart, endChar = italicEnd, italic = true),
            )

            val live = LivePdfGlyphSession.open(workCopy, block, backend)
            try {
                assertTrue("Live editing must run on native Rust", live.isNativeRustActive)
                val entry = live.layoutText(block.text, caretIndex = caret)
                assertTrue(entry.glyphs.isNotEmpty())

                val preview = live.layoutText(block.text, caretIndex = caret, inlineStyleOps = ops)
                assertTrue(preview.glyphs.isNotEmpty())

                val compiledPreview = live.compilePreviewPdf() as LivePdfGlyphSession.PreviewCompileResult.Compiled
                assertTrue("Compiled preview PDF must be non-empty", compiledPreview.pdfBytes.size > 100)
            } finally {
                live.close()
            }

            val editedText = "${block.text} X"
            val outcome = backend.commitTextEdit(
                workCopy,
                TextEditRequest(block = block, text = editedText, inlineStyleOps = ops),
            )
            assertTrue("Multi-range formatting + append commit must apply: $outcome", outcome.applied)

            val afterCommitBlocks = backend.extractTextBlocksForPage(workCopy, 0)
            val reloaded = afterCommitBlocks
                .firstOrNull { it.text.contains("Open a PDF from your device, scan paper pages") }
                ?: error("Edited paragraph disappeared after commit. Blocks=${afterCommitBlocks.map { "${it.id}:'${it.text}'" }}")
            assertTrue("Line 1 phrase must be preserved: ${reloaded.text}", reloaded.text.contains(boldPhrase))
            assertTrue("Line 2 phrase must be preserved: ${reloaded.text}", reloaded.text.contains(italicPhrase))
            val expectedTail = "${block.lines.last().text.trimEnd().takeLast(8)} X"
            assertTrue("Paragraph tail and appended char '$expectedTail' must be preserved: ${reloaded.text}", reloaded.text.contains(expectedTail))

            // Whole-block Bold toggle, pure rotation, and multi-page Starter PDF checks on fresh copy
            val workCopy2 = File(tempDir, "starter_work_rot.pdf")
            starterDoc.file.copyTo(workCopy2, overwrite = true)
            val boldOutcome = backend.commitTextEdit(
                workCopy2,
                TextEditRequest(
                    block = block,
                    text = block.text,
                    bold = true,
                    inlineStyleOps = listOf(InlineStyleOp(0, block.text.length, bold = true)),
                ),
            )
            assertTrue("Bold toggle on Starter PDF paragraph 1 must apply: $boldOutcome", boldOutcome.applied)
            val titleBlock = page0Blocks.first { it.text.contains("Welcome to Mattar") }
            assertTrue("Rotate title on Starter PDF must succeed", backend.rotateTextBlockOutcome(workCopy2, titleBlock, 15f).applied)
            val vectors = backend.listVectorNodes(workCopy2, 0)
            assertTrue("Starter PDF page 0 must expose vector nodes", vectors.isNotEmpty())

            val page1Blocks = backend.extractTextBlocksForPage(starterDoc.file, 1)
            val page1Para = page1Blocks.first { it.lines.size >= 2 }
            assertTrue("Rotate page 2 Starter PDF paragraph must succeed", backend.rotateTextBlockOutcome(workCopy2, page1Para, 10f).applied)
        } finally {
            store?.let { document?.let { doc -> runCatching { it.deleteDocument(doc) } } }
            backend.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun liveGlyphSession_isolatesCancelledEdits_andNeverLeaksPromotionsToBackendSession() {
        val tempDir = Files.createTempDirectory("mattar_live_isolation_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            val sessions = mutableListOf<FakeNativePdfSession>()
            val backend = RustPdfEditingBackend(
                sessionFactory = NativePdfSessionFactory { bytes ->
                    FakeNativePdfSession(bytes).also { sessions.add(it) }
                },
            )
            val block = backend.extractTextBlocks(pdfFile).first()
            val backendSession = sessions.single()

            val live = LivePdfGlyphSession.open(pdfFile, block, backend)
            assertEquals(2, sessions.size)
            val isolatedLiveSession = sessions[1]
            live.layoutText("Discarded Draft Text", caretIndex = 10)
            assertEquals(1, isolatedLiveSession.replaceTextCalls)
            assertTrue(isolatedLiveSession.promotedNodeIds.contains(block.id))
            live.close()

            // Cancelling/closing live edit must never mutate or promote nodes in backendSession
            assertEquals(0, backendSession.replaceTextCalls)
            assertTrue(backendSession.promotedNodeIds.isEmpty())
            assertEquals("Original Mattar", backendSession.listTextNodes(0).single().text)

            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Direct UniFFI mapper and MattarDocumentHandle tests
    // ---------------------------------------------------------------------------------------------

    @Test
    fun typedUniFfiMappers_decodeAllFfiRecordsAccurately() {
        val ffiTextNode = FfiTextNode(
            id = "p0_text_42",
            pageIndex = 0,
            text = "Bold Italic Node",
            leftPt = 72f,
            topPt = 80f,
            rightPt = 210f,
            bottomPt = 96f,
            pageWidthPt = 612f,
            pageHeightPt = 792f,
            fontKey = "Helvetica-BoldOblique",
            fontFamily = "Helvetica",
            fontSizePt = 12f,
            colorArgb = 0xFF112233.toInt(),
            isBold = true,
            isItalic = true,
            isUnderline = true,
            isStrikethrough = false,
            highlightColorArgb = 0xFFFFFF00.toInt(),
            charSpacingPt = 0.5f,
            leadingPt = 15f,
        )
        val decodedNode = UniFfiPdfBridgeLoader.decodeTextNode(ffiTextNode)
        assertEquals("p0_text_42", decodedNode.id)
        assertEquals(0, decodedNode.pageIndex)
        assertEquals("Bold Italic Node", decodedNode.text)
        assertEquals(72f, decodedNode.leftPt, 0.001f)
        assertEquals(80f, decodedNode.topPt, 0.001f)
        assertEquals(210f, decodedNode.rightPt, 0.001f)
        assertEquals(96f, decodedNode.bottomPt, 0.001f)
        assertEquals(612f, decodedNode.pageWidthPt, 0.001f)
        assertEquals(792f, decodedNode.pageHeightPt, 0.001f)
        assertEquals("Helvetica-BoldOblique", decodedNode.fontKey)
        assertEquals("Helvetica", decodedNode.fontFamily)
        assertEquals(12f, decodedNode.fontSizePt, 0.001f)
        assertEquals(0xFF112233.toInt(), decodedNode.colorArgb)
        assertTrue(decodedNode.isBold)
        assertTrue(decodedNode.isItalic)
        assertTrue(decodedNode.isUnderline)
        assertFalse(decodedNode.isStrikethrough)
        assertEquals(0xFFFFFF00.toInt(), decodedNode.highlightColorArgb)
        assertEquals(0.5f, decodedNode.charSpacingPt, 0.001f)
        assertEquals(15f, decodedNode.leadingPt, 0.001f)

        val rawBytes = byteArrayOf(1, 2, 3, 4)
        val nonEmptyFrame = UniFfiPdfBridgeLoader.decodeMutationFrame(
            FfiMutationFrame(
                revision = 7L,
                pageIndex = 1,
                dirtyMask = DirtyMask.COLLISION,
                displayListBytes = rawBytes,
                canUndo = true,
                canRedo = false,
                needsStaticRebake = true,
            ),
        )
        assertEquals(7L, nonEmptyFrame.revision)
        assertEquals(1, nonEmptyFrame.pageIndex)
        assertEquals(DirtyMask.COLLISION, nonEmptyFrame.dirtyMask)
        assertTrue(nonEmptyFrame.canUndo)
        assertFalse(nonEmptyFrame.canRedo)
        assertTrue(nonEmptyFrame.needsStaticRebake)
        assertNotNull(nonEmptyFrame.displayList)
        assertEquals(ByteOrder.LITTLE_ENDIAN, nonEmptyFrame.displayList!!.order())
        assertEquals(4, nonEmptyFrame.displayList!!.remaining())

        val emptyFrame = UniFfiPdfBridgeLoader.decodeMutationFrame(
            FfiMutationFrame(
                revision = 8L,
                pageIndex = 0,
                dirtyMask = 0,
                displayListBytes = ByteArray(0),
                canUndo = false,
                canRedo = true,
                needsStaticRebake = false,
            ),
        )
        assertNull(emptyFrame.displayList)
        assertFalse(emptyFrame.canUndo)
        assertTrue(emptyFrame.canRedo)

        val ffiLine = FfiTextLineSummary(
            lineIndex = 0,
            text = "Line 1",
            leftPt = 72f,
            topPt = 80f,
            rightPt = 200f,
            bottomPt = 94f,
            baselinePt = 91f,
            charBounds = listOf(
                FfiRect(leftPt = 72f, topPt = 80f, rightPt = 80f, bottomPt = 94f),
            ),
        )
        val decodedLine = UniFfiPdfBridgeLoader.decodeTextLineSummary(ffiLine)
        assertEquals(0, decodedLine.lineIndex)
        assertEquals("Line 1", decodedLine.text)
        assertEquals(91f, decodedLine.baselinePt, 0.001f)
        assertEquals(1, decodedLine.charBounds.size)
        assertEquals(72f, decodedLine.charBounds[0].left, 0.001f)
        assertEquals(80f, decodedLine.charBounds[0].right, 0.001f)

        val ffiDetail = FfiTextNodeDetail(
            id = "p0_real_1",
            pageIndex = 0,
            alignment = 2,
            wrapWidthPt = 180f,
            leadingPt = 15f,
            lineCount = 3,
            mcid = 7,
            structureTag = "P",
            columnLeftPt = 72f,
            columnRightPt = 252f,
            rotationDeg = 15f,
            isReadOnly = true,
            readOnlyReason = "Arabic-script",
            lines = listOf(ffiLine),
            runs = listOf(
                FfiTextRunSummary(
                    startChar = 0,
                    endChar = 4,
                    fontKey = "F1",
                    fontFamily = "Helvetica",
                    fontSizePt = 12f,
                    colorArgb = 0xFF000000.toInt(),
                    isBold = true,
                    isItalic = false,
                    isUnderline = true,
                    isStrikethrough = false,
                    highlightColorArgb = 0xFF00FF00.toInt(),
                    charSpacingPt = 0.5f,
                ),
            ),
            highlightColorArgb = 0xFF00FF00.toInt(),
            isUnderline = true,
            isStrikethrough = false,
            charSpacingPt = 0.5f,
        )
        val decodedDetail = UniFfiPdfBridgeLoader.decodeTextNodeDetail(ffiDetail)
        assertEquals("p0_real_1", decodedDetail.id)
        assertEquals(2, decodedDetail.alignmentCode)
        assertEquals(180f, decodedDetail.wrapWidthPt, 0.001f)
        assertEquals(15f, decodedDetail.leadingPt, 0.001f)
        assertEquals(3, decodedDetail.lineCount)
        assertEquals(7, decodedDetail.mcid)
        assertEquals("P", decodedDetail.structureTag)
        assertEquals(72f, decodedDetail.columnLeftPt, 0.001f)
        assertEquals(252f, decodedDetail.columnRightPt, 0.001f)
        assertEquals(15f, decodedDetail.rotationDeg, 0.001f)
        assertTrue(decodedDetail.isReadOnly)
        assertEquals("Arabic-script", decodedDetail.readOnlyReason)
        assertEquals(0xFF00FF00.toInt(), decodedDetail.highlightColorArgb)
        assertTrue(decodedDetail.isUnderline)
        assertFalse(decodedDetail.isStrikethrough)
        assertEquals(0.5f, decodedDetail.charSpacingPt, 0.001f)
        assertEquals(1, decodedDetail.lines.size)
        assertEquals(1, decodedDetail.runs.size)
        assertEquals(0, decodedDetail.runs.first().startChar)
        assertEquals(4, decodedDetail.runs.first().endChar)
        assertTrue(decodedDetail.runs.first().isBold)
        assertTrue(decodedDetail.runs.first().isUnderline)
        assertEquals("Line 1", decodedDetail.lines.single().text)

        val ffiVector = FfiVectorNode(
            id = "p0_vec_1",
            pageIndex = 0,
            leftPt = 10f,
            topPt = 20f,
            rightPt = 110f,
            bottomPt = 120f,
            fillColorArgb = 0xFF336699.toInt(),
            strokeColorArgb = null,
            strokeWidthPt = 1.5f,
        )
        val decodedVector = UniFfiPdfBridgeLoader.decodeNativeVectorNode(ffiVector)
        assertEquals("p0_vec_1", decodedVector.id)
        assertEquals(0, decodedVector.pageIndex)
        assertEquals(10f, decodedVector.leftPt, 0.001f)
        assertEquals(20f, decodedVector.topPt, 0.001f)
        assertEquals(110f, decodedVector.rightPt, 0.001f)
        assertEquals(120f, decodedVector.bottomPt, 0.001f)
        assertEquals(0xFF336699.toInt(), decodedVector.fillColorArgb)
        assertNull(decodedVector.strokeColorArgb)
        assertEquals(1.5f, decodedVector.strokeWidthPt, 0.001f)
    }

    @Test
    fun generatedUniFfiBindings_roundTripThroughBridge() {
        // Verify generated MattarDocumentHandle and FfiSaveMode bindings
        assertEquals(listOf(FfiSaveMode.INCREMENTAL, FfiSaveMode.FULL_OPTIMIZE), FfiSaveMode.values().toList())
        val openBytesRef: (ByteArray) -> MattarDocumentHandle = MattarDocumentHandle.Companion::openBytes
        val openFileRef: (String) -> MattarDocumentHandle = MattarDocumentHandle.Companion::openFile
        val pageCountRef: (MattarDocumentHandle) -> Int = MattarDocumentHandle::pageCount
        val listTextNodesRef: (MattarDocumentHandle, Int) -> List<FfiTextNode> = MattarDocumentHandle::listTextNodes
        val promoteNodeRef: (MattarDocumentHandle, Int, String) -> FfiMutationFrame = MattarDocumentHandle::promoteNode
        val buildLayerPreviewRef: (MattarDocumentHandle, Int) -> FfiLayerPreviewPdfs = MattarDocumentHandle::buildLayerPreviewPdfs
        val setSelectionRef: (MattarDocumentHandle, Int, String, Int, Int?, Int?) -> FfiMutationFrame =
            MattarDocumentHandle::setSelection
        val replaceTextRef: (MattarDocumentHandle, Int, String, String, Int, Int?, Int?, Long) -> FfiMutationFrame =
            MattarDocumentHandle::replaceText
        val transformNodeRef: (MattarDocumentHandle, Int, String, Float, Float, Float, Float, Long) -> FfiMutationFrame =
            MattarDocumentHandle::transformNode
        val deleteNodeRef: (MattarDocumentHandle, Int, String, Long) -> FfiMutationFrame = MattarDocumentHandle::deleteNode
        val redactRegionRef: (MattarDocumentHandle, Int, Float, Float, Float, Float, Int, Long) -> FfiRedactionResult =
            MattarDocumentHandle::redactRegion
        val undoRef: (MattarDocumentHandle) -> FfiMutationFrame? = MattarDocumentHandle::undo
        val compileSaveRef: (MattarDocumentHandle, FfiSaveMode) -> ByteArray = MattarDocumentHandle::compileSave
        val compilePreviewRef: (MattarDocumentHandle, Int) -> FfiPagePreview = MattarDocumentHandle::compilePreviewPage
        val listDetailsRef: (MattarDocumentHandle, Int) -> List<FfiTextNodeDetail> =
            MattarDocumentHandle::listTextNodeDetails
        val resizeWidthRef: (MattarDocumentHandle, Int, String, Float, Long) -> FfiMutationFrame =
            MattarDocumentHandle::resizeTextBoxWidth
        val resizeFromLeftRef: (MattarDocumentHandle, Int, String, Float, Float, Long) -> FfiMutationFrame =
            MattarDocumentHandle::resizeTextBoxFromLeft
        val checkCollisionRef: (MattarDocumentHandle, Int, String) -> String? = MattarDocumentHandle::checkTextCollision
        val checkFidelityRef: (MattarDocumentHandle, Int, String) -> String? = MattarDocumentHandle::checkTextEditFidelity
        val setAlignmentRef: (MattarDocumentHandle, Int, String, Int, Long) -> FfiMutationFrame =
            MattarDocumentHandle::setTextAlignment
        val rotateNodeRef: (MattarDocumentHandle, Int, String, Float, Long) -> FfiMutationFrame =
            MattarDocumentHandle::rotateNode
        val readingOrderRef: (MattarDocumentHandle, Int) -> List<FfiTextNode> =
            MattarDocumentHandle::listTextNodesReadingOrder
        val extractPageRef: (MattarDocumentHandle, Int) -> String = MattarDocumentHandle::extractPageText
        val extractAllRef: (MattarDocumentHandle) -> List<String> = MattarDocumentHandle::extractAllText
        val addTextRef: (MattarDocumentHandle, FfiAddTextRequest) -> FfiAddedTextResult =
            MattarDocumentHandle::addTextNode
        val listVectorsRef: (MattarDocumentHandle, Int) -> List<FfiVectorNode> = MattarDocumentHandle::listVectorNodes
        val recolorVectorRef: (MattarDocumentHandle, Int, String, Int?, Int?, Float?, Long) -> FfiMutationFrame =
            MattarDocumentHandle::recolorVectorNode
        val forkRef: (MattarDocumentHandle) -> MattarDocumentHandle = MattarDocumentHandle::forkForEdit
        assertNotNull(
            listOf(
                openBytesRef, openFileRef, pageCountRef, listTextNodesRef, promoteNodeRef,
                buildLayerPreviewRef, setSelectionRef, replaceTextRef, transformNodeRef, deleteNodeRef,
                redactRegionRef, undoRef, compileSaveRef, compilePreviewRef, listDetailsRef,
                resizeWidthRef, resizeFromLeftRef, checkCollisionRef, checkFidelityRef, setAlignmentRef,
                rotateNodeRef, readingOrderRef, extractPageRef, extractAllRef, addTextRef,
                listVectorsRef, recolorVectorRef, forkRef,
            ),
        )

        // 2. If native libmattar_ffi.so is loadable on this host, exercise live Rust + UniFFI calls.
        val nativeFactory = UniFfiPdfBridgeLoader.tryCreateFactory()
        if (nativeFactory == null) {
            if (System.getenv("MATTAR_REQUIRE_NATIVE_E2E") == "1") {
                fail("MATTAR_REQUIRE_NATIVE_E2E=1 set, but UniFfiPdfBridgeLoader.tryCreateFactory() returned null")
            }
            return
        }
        val tempDir = Files.createTempDirectory("mattar_uniffi_roundtrip").toFile()
        try {
            PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
            val pdfFile = File(tempDir, "uniffi_roundtrip.pdf")
            PDDocument().use { doc ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Alpha beta gamma delta epsilon zeta eta theta")
                    cs.newLineAtOffset(0f, -24f)
                    cs.showText("Sibling paragraph below")
                    cs.endText()
                }
                doc.save(pdfFile)
            }

            val backend = RustPdfEditingBackend(nativeFactory)
            val blocks = backend.extractTextBlocks(pdfFile)
            assertEquals(2, blocks.size)
            val firstBlock = blocks[0]
            assertTrue(firstBlock.leadingPt > 10f)

            val live = LivePdfGlyphSession.open(pdfFile, firstBlock, backend)
            assertTrue(live.isNativeRustActive)
            val entryLayout = live.layoutText(firstBlock.text, caretIndex = firstBlock.text.length)
            assertTrue(entryLayout.glyphs.isNotEmpty())
            assertTrue(entryLayout.caretStops.size == firstBlock.text.length + 1)

            // Alignment + multiline Enter triggers native Rust reflow
            val rebakedLayout = live.layoutText(
                "${firstBlock.text}\nAdded line one\nAdded line two",
                alignment = com.mattar.app.model.TextAlignment.Right,
            )
            assertTrue(rebakedLayout.caretStops.maxOf { it.lineIndex } >= 2)

            val compiledPreview = live.compilePreviewPdf() as LivePdfGlyphSession.PreviewCompileResult.Compiled
            assertTrue(compiledPreview.pdfBytes.size > 100)
            live.close()

            // Native box width resize + alignment commit + reopen
            assertTrue(backend.resizeTextBoxWidthOutcome(pdfFile, firstBlock, 140f).applied)
            val reloaded = backend.extractTextBlocksForPage(pdfFile, 0)
            assertTrue(reloaded.isNotEmpty())
            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /**
     * Two-line revision-aware fake native session that simulates exact Rust post-splice behavior:
     * saving a committed edit writes updated line text and increments the stream revision, which
     * shifts `p0_text_N` IDs when re-parsed from disk — and tracks delta-synced `outlineId`s
     * strictly like `PdfSession::synced_outlines`.
     */
    private class MultiEditRevisionNativeSession(
        initialPdf: ByteArray,
    ) : NativePdfSession {
        private val initialBytes = initialPdf
        private val rawStr = String(initialPdf)
        private val streamRevision: Int = Regex("%rev=(\\d+)").findAll(rawStr).lastOrNull()
            ?.groupValues?.get(1)?.toIntOrNull() ?: 0
        private var line1Text: String = Regex("%line1=([^\\n]+)").findAll(rawStr).lastOrNull()
            ?.groupValues?.get(1) ?: "First Line Alpha"
        private var line2Text: String = Regex("%line2=([^\\n]+)").findAll(rawStr).lastOrNull()
            ?.groupValues?.get(1) ?: "Second Line Beta"

        // Post-splice ID shift: rev 0 -> p0_text_1 / p0_text_2; rev 1 -> p0_text_1 / p0_text_3; etc.
        private val line1Id = "p0_text_1"
        private val line2Id = "p0_text_${2 + streamRevision}"

        private var revision = 1L
        private val promotedIds = mutableSetOf<String>()
        private val syncedOutlines = mutableSetOf<Int>()

        override fun pageCount(): Int = 1

        override fun listTextNodes(pageIndex: Int): List<NativeTextNode> {
            if (pageIndex != 0) return emptyList()
            return listOf(
                NativeTextNode(
                    id = line1Id, pageIndex = 0, text = line1Text,
                    leftPt = 72f, topPt = 80f, rightPt = 240f, bottomPt = 98f,
                    pageWidthPt = 612f, pageHeightPt = 792f,
                    fontKey = "Helvetica", fontSizePt = 12f,
                    colorArgb = 0xFF000000.toInt(), isBold = false, isItalic = false,
                ),
                NativeTextNode(
                    id = line2Id, pageIndex = 0, text = line2Text,
                    leftPt = 72f, topPt = 110f, rightPt = 240f, bottomPt = 128f,
                    pageWidthPt = 612f, pageHeightPt = 792f,
                    fontKey = "Helvetica", fontSizePt = 12f,
                    colorArgb = 0xFF000000.toInt(), isBold = false, isItalic = false,
                ),
            )
        }

        private fun textFor(nodeId: String): String = when (nodeId) {
            line1Id -> line1Text
            line2Id -> line2Text
            else -> throw IllegalArgumentException("Node not found: $nodeId (valid: $line1Id, $line2Id)")
        }

        private fun topFor(nodeId: String): Float = if (nodeId == line1Id) 80f else 110f

        private fun emitDeltaFrame(pageIndex: Int, nodeId: String, dirtyMask: Int): SceneMutationResult {
            val txt = textFor(nodeId)
            val top = topFor(nodeId)
            val baseline = top + 12f
            val newOutlines = ArrayList<DisplayListTestEncoder.OutlineRecord>()
            val glyphs = ArrayList<DisplayListCodec.PositionedGlyphRecord>(txt.length)
            val stops = ArrayList<CaretGeometry>(txt.length + 1)

            for (i in txt.indices) {
                val ch = txt[i]
                val x = 72f + i * 7.5f
                stops.add(CaretGeometry(i, x, top, 12f, 0))
                val outlineId = if (ch.isWhitespace()) 0 else (1000 + ch.code)
                if (outlineId != 0 && syncedOutlines.add(outlineId)) {
                    newOutlines.add(
                        DisplayListTestEncoder.OutlineRecord(
                            outlineId = outlineId,
                            ops = listOf(
                                DisplayListCodec.PathOp.MoveTo(x, baseline),
                                DisplayListCodec.PathOp.LineTo(x + 6f, baseline),
                                DisplayListCodec.PathOp.LineTo(x + 6f, baseline - 10f),
                                DisplayListCodec.PathOp.Close,
                            ),
                        ),
                    )
                }
                glyphs.add(
                    DisplayListCodec.PositionedGlyphRecord(
                        outlineId = outlineId,
                        xPt = x,
                        baselinePt = baseline,
                        fontSizePt = 12f,
                        rotationDeg = 0f,
                        colorArgb = 0xFF000000.toInt(),
                        charIndex = i,
                        charUtf16 = ch,
                        renderMode = 0,
                        styleFlags = DisplayListCodec.STYLE_PATH_IN_PAGE_SPACE,
                        advancePt = 7.5f,
                    ),
                )
            }
            stops.add(CaretGeometry(txt.length, 72f + txt.length * 7.5f, top, 12f, 0))

            val buf = DisplayListTestEncoder.encode(
                revision = ++revision,
                outlines = newOutlines,
                glyphs = glyphs,
                caretStops = stops,
                selectionRects = emptyList(),
                underlines = emptyList(),
            )
            return SceneMutationResult(
                revision = revision,
                pageIndex = pageIndex,
                dirtyMask = dirtyMask,
                displayList = buf,
                canUndo = true,
                canRedo = false,
                needsStaticRebake = true,
            )
        }

        override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult {
            textFor(nodeId) // validates nodeId exists in this revision
            promotedIds.add(nodeId)
            syncedOutlines.clear()
            return emitDeltaFrame(pageIndex, nodeId, 0)
        }

        override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs {
            val suppressed = promotedIds.joinToString(",")
            return NativeLayerPreviewPdfs(
                underlayPdf = "%PDF-1.4\n%rev=$streamRevision;suppressed=$suppressed\n%%EOF\n".toByteArray(),
                overlayPdf = null,
            )
        }

        override fun setSelection(
            pageIndex: Int,
            nodeId: String,
            caretIndex: Int,
            selectionStart: Int?,
            selectionEnd: Int?,
        ): SceneMutationResult = emitDeltaFrame(pageIndex, nodeId, 0)

        override fun replaceText(
            pageIndex: Int,
            nodeId: String,
            newText: String,
            caretIndex: Int,
            selectionStart: Int?,
            selectionEnd: Int?,
            timestampMs: Long,
        ): SceneMutationResult {
            when (nodeId) {
                line1Id -> line1Text = newText
                line2Id -> line2Text = newText
                else -> throw IllegalArgumentException("Node not found: $nodeId")
            }
            return emitDeltaFrame(pageIndex, nodeId, 0)
        }

        override fun applyInlineStyle(
            pageIndex: Int, nodeId: String, startChar: Int, endChar: Int,
            bold: Boolean?, italic: Boolean?, underline: Boolean?,
            colorArgb: Int?, fontSizePt: Float?, timestampMs: Long,
            strikethrough: Boolean?,
            fontFamily: String?,
            highlightColorArgb: Int?,
            clearHighlight: Boolean,
            charSpacingPt: Float?,
            leadingPt: Float?,
        ): SceneMutationResult = emitDeltaFrame(pageIndex, nodeId, 0)

        override fun moveVectorNode(
            pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, timestampMs: Long,
        ): SceneMutationResult = emitDeltaFrame(pageIndex, nodeId, 0)

        override fun deleteVectorNode(
            pageIndex: Int, nodeId: String, timestampMs: Long,
        ): SceneMutationResult = emitDeltaFrame(pageIndex, nodeId, 0)

        override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

        override fun recolorVectorNode(
            pageIndex: Int,
            nodeId: String,
            fillArgb: Int?,
            strokeArgb: Int?,
            strokeWidthPt: Float?,
            timestampMs: Long,
        ): SceneMutationResult = emitDeltaFrame(pageIndex, nodeId, 0)

        override fun transformNode(
            pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float,
            scaleX: Float, scaleY: Float, timestampMs: Long,
        ): SceneMutationResult = emitDeltaFrame(pageIndex, nodeId, 0)

        override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long): SceneMutationResult =
            emitDeltaFrame(pageIndex, nodeId, 0)

        override fun redactRegion(
            pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long,
        ): NativeRedactionResult = NativeRedactionResult(
            mutation = emitDeltaFrame(pageIndex, line1Id, 0),
            strippedNodeCount = 0,
        )

        override fun compileSave(mode: SaveMode): ByteArray {
            val nextRev = streamRevision + 1
            return initialBytes + "\n%rev=$nextRev\n%line1=$line1Text\n%line2=$line2Text\n".toByteArray()
        }

        override fun close() = Unit
    }

    @Test
    fun sequentialMultiEdit_reloadsShiftedNodeIds_keepsOutlineCacheSynced_andUpdatesCaretAndGlyphsOnEdit2() {
        val tempDir = Files.createTempDirectory("mattar_seq_multiedit_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            var lastSession: MultiEditRevisionNativeSession? = null
            val backend = RustPdfEditingBackend(
                sessionFactory = NativePdfSessionFactory { bytes ->
                    MultiEditRevisionNativeSession(bytes).also { lastSession = it }
                },
            )

            // 1. Initial load -> Line 1 (p0_text_1) and Line 2 (p0_text_2)
            val initialBlocks = backend.extractTextBlocksForPage(pdfFile, 0)
            assertEquals(2, initialBlocks.size)
            val line1 = initialBlocks[0]
            assertEquals("p0_text_1", line1.id)
            assertEquals("p0_text_2", initialBlocks[1].id)

            // 2. Edit #1 on Line 1 -> Live edit + Commit #1
            val live1 = LivePdfGlyphSession.open(pdfFile, line1, backend)
            assertTrue("Edit #1 live session must be active", live1.isNativeRustActive)
            val layout1 = live1.layoutText("First Line Edited", caretIndex = 17)
            assertEquals("First Line Edited", layout1.text)
            live1.close()

            val commit1 = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = line1, text = "First Line Edited"),
            )
            assertTrue("Commit #1 must succeed", commit1.applied)

            // 3. Post-Commit #1 reload MUST re-parse the updated PDF from disk (shifted Line 2 ID = p0_text_3!)
            val postCommit1Blocks = backend.extractTextBlocksForPage(pdfFile, 0)
            assertEquals(2, postCommit1Blocks.size)
            assertEquals("First Line Edited", postCommit1Blocks[0].text)
            val line2Reloaded = postCommit1Blocks[1]
            assertEquals("Post-commit reload must expose shifted Line 2 node ID", "p0_text_3", line2Reloaded.id)

            // 4. Edit #2 on Line 2 without leaving document: open live session, verify 3 Tr underlay,
            //    verify backspacing & typing emit non-empty vector paths AND moving caret X on every step!
            val live2 = LivePdfGlyphSession.open(pdfFile, line2Reloaded, backend)
            assertTrue("Edit #2 live session must resolve shifted node ID and stay active", live2.isNativeRustActive)

            val underlay2Text = String(checkNotNull(lastSession).buildLayerPreviewPdfs(0).underlayPdf)
            assertTrue("Underlay #2 must suppress Line 2 (p0_text_3)", underlay2Text.contains("suppressed=p0_text_3"))
            assertFalse("Underlay #2 must NOT suppress Line 1", underlay2Text.contains("p0_text_1"))

            val entry2 = live2.layoutText(line2Reloaded.text, caretIndex = line2Reloaded.text.length)
            assertTrue(entry2.glyphs.filter { !it.char.isWhitespace() }.all { it.normalizedPath != null })

            // Verify selection copy preserves glyph paths
            val selectionCopy = entry2.withSelection(caretIndex = line2Reloaded.text.length - 1, selectionRange = null)
            assertEquals(line2Reloaded.text.length - 1, selectionCopy.caret.charIndex)

            // Backspace twice on Edit #2 -> caret X must strictly decrease and all glyphs keep vector paths!
            val bs1 = live2.layoutText("Second Line Bet", caretIndex = 15)
            assertTrue(bs1.caret.xPt < entry2.caret.xPt)
            assertTrue(
                "Delta outlines must remain cached after selection redraw + backspace",
                bs1.glyphs.filter { !it.char.isWhitespace() }.all { it.normalizedPath != null },
            )
            val bs2 = live2.layoutText("Second Line Be", caretIndex = 14)
            assertTrue(bs2.caret.xPt < bs1.caret.xPt)
            assertTrue(bs2.glyphs.filter { !it.char.isWhitespace() }.all { it.normalizedPath != null })

            // Type new characters on Edit #2 -> caret X must strictly increase and glyphs stay valid!
            val type1 = live2.layoutText("Second Line Best", caretIndex = 16)
            assertTrue(type1.caret.xPt > bs2.caret.xPt)
            assertEquals("Second Line Best", type1.text)
            assertTrue(type1.glyphs.filter { !it.char.isWhitespace() }.all { it.normalizedPath != null })
            live2.close()

            // 5. Commit #2 succeeds cleanly on the updated revision
            val commit2 = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = line2Reloaded, text = "Second Line Best"),
            )
            assertTrue("Commit #2 must succeed", commit2.applied)
            val finalBlocks = backend.extractTextBlocksForPage(pdfFile, 0)
            assertEquals("First Line Edited", finalBlocks[0].text)
            assertEquals("Second Line Best", finalBlocks[1].text)
            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Font, highlight, toggle-off, spacing, add-text, and vector recolor checks
    // ---------------------------------------------------------------------------------------------

    private fun nativeBackend(): RustPdfEditingBackend {
        val backend = RustPdfEditingBackend.tryCreate()
        if (System.getenv("MATTAR_REQUIRE_NATIVE_E2E") == "1") {
            return requireNotNull(backend) { "Required Mattar native library failed to load" }
        }
        org.junit.Assume.assumeNotNull(backend)
        return checkNotNull(backend)
    }

    @Test
    fun fontHighlightToggleOffSpacingAndAddOutcomes() {
        val tempDir = Files.createTempDirectory("mattar_style_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            val backend = nativeBackend()

            val block = backend.extractTextBlocks(pdfFile).first()

            // 1. Font change persists
            val fontOutcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = block, text = block.text, fontName = "Times-Roman"),
            )
            assertTrue(fontOutcome.applied)
            val afterFont = backend.extractTextBlocks(pdfFile).first()
            assertTrue("Expected a Times font resource, got ${afterFont.fontName}", afterFont.fontName.contains("Times", ignoreCase = true))

            // 2. Highlight set, then toggle off (clearHighlight = true)
            val hlOutcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = afterFont, text = afterFont.text, highlightColor = 0xFFFFFF00.toInt()),
            )
            assertTrue(hlOutcome.applied)
            val afterHighlight = backend.extractTextBlocks(pdfFile).first()
            assertEquals(0xFFFFFF00.toInt(), afterHighlight.highlightColorArgb)

            val clearOutcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = afterHighlight, text = afterHighlight.text, clearHighlight = true),
            )
            assertTrue(clearOutcome.applied)
            val afterClear = backend.extractTextBlocks(pdfFile).first()
            assertNull(afterClear.highlightColorArgb)

            // 3. Strikethrough toggle off
            val strikeOutcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = afterClear, text = afterClear.text, strikethrough = true),
            )
            assertTrue(strikeOutcome.applied)
            val afterStrike = backend.extractTextBlocks(pdfFile).first()
            assertTrue(afterStrike.isStrikethrough)

            val clearStrikeOutcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(block = afterStrike, text = afterStrike.text, strikethrough = false),
            )
            assertTrue(clearStrikeOutcome.applied)
            val afterClearStrike = backend.extractTextBlocks(pdfFile).first()
            assertFalse(afterClearStrike.isStrikethrough)

            // 4. Letter spacing and line spacing
            val spacingOutcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(
                    block = afterClearStrike,
                    text = afterClearStrike.text,
                    letterSpacingPt = 1.5f,
                    lineSpacingScale = 1.6f,
                ),
            )
            assertTrue(spacingOutcome.applied)
            val afterSpacing = backend.extractTextBlocks(pdfFile).first()
            assertEquals(1.5f, afterSpacing.charSpacingPt, 0.05f)
            assertEquals(1.6f, afterSpacing.leadingPt / afterSpacing.fontSize, 0.1f)

            // 5. addTextOutcome: valid insert
            val addOk = backend.addTextOutcome(
                pdfFile,
                AddTextRequest(0, "Added text", 72f, 200f, 200f, 12f, 0xFF000000.toInt()),
            )
            assertTrue("addTextOutcome valid insert must be Applied", addOk is TextEditOutcome.Applied)

            // 6. addTextOutcome: read-only script
            val addScript = backend.addTextOutcome(
                pdfFile,
                AddTextRequest(0, "مرحبا", 72f, 250f, 200f, 12f, 0xFF000000.toInt()),
            )
            assertTrue("addTextOutcome script must be Unsupported", addScript is TextEditOutcome.Unsupported)

            // 7. addTextOutcome: blank text
            val addBlank = backend.addTextOutcome(
                pdfFile,
                AddTextRequest(0, "   ", 72f, 300f, 200f, 12f, 0xFF000000.toInt()),
            )
            assertTrue("addTextOutcome blank must be Failed", addBlank is TextEditOutcome.Failed)

            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun commitTextEdit_lineSpacingOpAfterFontSizeOpUsesResolvedSize() {
        val tempDir = Files.createTempDirectory("mattar_leading_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            var captured: FakeNativePdfSession? = null
            val backend = RustPdfEditingBackend(
                sessionFactory = NativePdfSessionFactory { bytes ->
                    FakeNativePdfSession(bytes).also { captured = it }
                },
            )
            val block = PdfTextBlock(
                id = "p0_text_1",
                pageIndex = 0,
                text = "Original Mattar",
                x = 72f,
                y = 80f,
                width = 100f,
                height = 20f,
                fontSize = 12f,
                fontName = "Helvetica",
                lineCount = 1,
            )
            val outcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(
                    block = block,
                    text = block.text,
                    inlineStyleOps = listOf(
                        InlineStyleOp(startChar = 0, endChar = 5, fontSizePt = 24f),
                        InlineStyleOp(startChar = 0, endChar = 5, lineSpacingScale = 1.5f),
                    ),
                ),
            )
            assertTrue(outcome.applied)
            val leadingCalls = captured?.styleCalls?.filter { it.leadingPt != null }.orEmpty()
            assertEquals(1, leadingCalls.size)
            assertEquals(
                "Leading must be computed from the font size set by the preceding op",
                36f,
                leadingCalls.single().leadingPt!!,
                0.001f,
            )
            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun vectorRecolorRoundTrip() {
        val tempDir = Files.createTempDirectory("mattar_vector_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            val backend = nativeBackend()

            PDDocument.load(pdfFile).use { doc ->
                PDPageContentStream(doc, doc.getPage(0), PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.setNonStrokingColor(0f, 0f, 1f)
                    cs.setStrokingColor(0f, 0f, 0f)
                    cs.setLineWidth(1f)
                    cs.addRect(100f, 300f, 40f, 50f)
                    cs.fillAndStroke()
                }
                val updated = File(tempDir, "with-vector.pdf")
                doc.save(updated)
                updated.copyTo(pdfFile, overwrite = true)
            }
            val initial = backend.listVectorNodes(pdfFile, 0).single()
            assertTrue(initial.width > 0f && initial.height > 0f)
            val red = 0xffff0000.toInt()
            val green = 0xff00ff00.toInt()
            assertTrue(backend.recolorVectorNode(pdfFile, 0, initial.id, red, green, 3f))
            val recolored = backend.listVectorNodes(pdfFile, 0).single()
            assertEquals(red, recolored.fillColorArgb)
            assertEquals(green, recolored.strokeColorArgb)
            assertEquals(3f, recolored.strokeWidthPt, 0.01f)
            assertTrue(backend.moveVectorNode(pdfFile, 0, recolored.id, 25f, 15f))
            val moved = backend.listVectorNodes(pdfFile, 0).single()
            assertEquals(recolored.leftPt + 25f, moved.leftPt, 0.1f)
            assertEquals(recolored.topPt + 15f, moved.topPt, 0.1f)
            assertTrue(backend.deleteVectorNode(pdfFile, 0, moved.id))
            assertTrue(backend.listVectorNodes(pdfFile, 0).isEmpty())

            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun openFile_usedByBackendSessions_andMatchesOpenBytesOnNativeRust() {
        val tempDir = Files.createTempDirectory("mattar_open_file_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            var openFileCalls = 0
            var openBytesCalls = 0
            val trackingFactory = object : NativePdfSessionFactory {
                override fun openBytes(pdfBytes: ByteArray): NativePdfSession {
                    openBytesCalls++
                    return FakeNativePdfSession(pdfBytes)
                }

                override fun openFile(file: File): NativePdfSession {
                    openFileCalls++
                    return FakeNativePdfSession(file.readBytes())
                }
            }
            val backend = RustPdfEditingBackend(trackingFactory)
            val blocks = backend.extractTextBlocks(pdfFile)
            assertEquals(1, blocks.size)
            assertEquals("ensureSession must call openFile", 1, openFileCalls)
            assertEquals("ensureSession must not call openBytes", 0, openBytesCalls)

            val isolated = backend.openIsolatedSession(pdfFile)
            isolated.close()
            assertEquals("openIsolatedSession must call openFile", 2, openFileCalls)
            assertEquals("openIsolatedSession must not call openBytes", 0, openBytesCalls)
            backend.close()

            val nativeFactory = UniFfiPdfBridgeLoader.tryCreateFactory()
            if (nativeFactory != null) {
                nativeFactory.openFile(pdfFile).use { fromFile ->
                    nativeFactory.openBytes(pdfFile.readBytes()).use { fromBytes ->
                        assertEquals(fromBytes.pageCount(), fromFile.pageCount())
                        assertEquals(
                            fromBytes.listTextNodes(0).map { it.text },
                            fromFile.listTextNodes(0).map { it.text },
                        )
                    }
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /**
     * Multi-page counting test double with real snapshot-based `undo()` support for verifying
     * `commitTextEditsBatch` session reuse, per-page node caching, and per-block rollback.
     */
    private class BatchCountingNativePdfSession(
        initialNodesByPage: Map<Int, List<NativeTextNode>>,
        private val fidelityFailures: Map<String, String> = emptyMap(),
        private val collisionFailures: Map<String, String> = emptyMap(),
        private val dirtyMaskCollisionNodeIds: Set<String> = emptySet(),
        private val throwOnCompileSave: Throwable? = null,
        private val undoLimit: Int = Int.MAX_VALUE,
        private val throwOnUndo: Boolean = false,
    ) : NativePdfSession {
        private val nodesByPage = initialNodesByPage.mapValues { (_, list) ->
            list.map { it.copy() }.toMutableList()
        }.toMutableMap()
        private val history = ArrayDeque<Map<Int, List<NativeTextNode>>>()

        var listTextNodesCalls = 0
        var replaceTextCalls = 0
        var setAlignmentCalls = 0
        var applyInlineStyleCalls = 0
        var undoCalls = 0
        var compileSaveCalls = 0
        val compileSaveModes = mutableListOf<SaveMode>()
        var closed = false
        var savedSnapshot: Map<Int, List<NativeTextNode>>? = null

        private fun snapshot(): Map<Int, List<NativeTextNode>> =
            nodesByPage.mapValues { (_, list) -> list.map { it.copy() } }

        private fun restore(snap: Map<Int, List<NativeTextNode>>) {
            nodesByPage.clear()
            for ((page, list) in snap) {
                nodesByPage[page] = list.map { it.copy() }.toMutableList()
            }
        }

        override fun pageCount(): Int = nodesByPage.size

        override fun listTextNodes(pageIndex: Int): List<NativeTextNode> {
            listTextNodesCalls++
            return nodesByPage[pageIndex]?.map { it.copy() } ?: emptyList()
        }

        override fun promoteNode(pageIndex: Int, nodeId: String) =
            SceneMutationResult(1L, pageIndex, 0, null, history.isNotEmpty(), false, false)

        override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0), null)

        override fun setSelection(
            pageIndex: Int,
            nodeId: String,
            caretIndex: Int,
            selectionStart: Int?,
            selectionEnd: Int?,
        ) = SceneMutationResult(1L, pageIndex, 0, null, history.isNotEmpty(), false, false)

        override fun replaceText(
            pageIndex: Int,
            nodeId: String,
            newText: String,
            caretIndex: Int,
            selectionStart: Int?,
            selectionEnd: Int?,
            timestampMs: Long,
        ): SceneMutationResult {
            replaceTextCalls++
            history.addLast(snapshot())
            val pageList = nodesByPage[pageIndex] ?: error("Missing page $pageIndex")
            val idx = pageList.indexOfFirst { it.id == nodeId }
            require(idx >= 0) { "Missing node $nodeId" }
            pageList[idx] = pageList[idx].copy(text = newText)
            val mask = if (nodeId in dirtyMaskCollisionNodeIds) DirtyMask.COLLISION else 0
            return SceneMutationResult(replaceTextCalls.toLong(), pageIndex, mask, null, true, false, true)
        }

        override fun setTextAlignment(
            pageIndex: Int,
            nodeId: String,
            alignment: com.mattar.app.model.TextAlignment,
            timestampMs: Long,
        ): SceneMutationResult {
            setAlignmentCalls++
            history.addLast(snapshot())
            return SceneMutationResult(setAlignmentCalls.toLong(), pageIndex, 0, null, true, false, false)
        }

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
        ): SceneMutationResult {
            applyInlineStyleCalls++
            history.addLast(snapshot())
            return SceneMutationResult(applyInlineStyleCalls.toLong(), pageIndex, 0, null, true, false, false)
        }

        override fun checkTextEditFidelity(pageIndex: Int, nodeId: String): String? = fidelityFailures[nodeId]

        override fun checkTextCollision(pageIndex: Int, nodeId: String): String? = collisionFailures[nodeId]

        override fun undo(): SceneMutationResult? {
            if (++undoCalls > undoLimit) {
                if (throwOnUndo) error("Undo failed")
                return null
            }
            val prev = history.removeLastOrNull() ?: return null
            restore(prev)
            return SceneMutationResult(undoCalls.toLong(), 0, 0, null, history.isNotEmpty(), true, true)
        }

        override fun transformNode(
            pageIndex: Int,
            nodeId: String,
            dxPt: Float,
            dyPt: Float,
            scaleX: Float,
            scaleY: Float,
            timestampMs: Long,
        ) = SceneMutationResult(1L, pageIndex, 0, null, false, false, false)

        override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
            SceneMutationResult(1L, pageIndex, 0, null, false, false, false)

        override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

        override fun recolorVectorNode(
            pageIndex: Int,
            nodeId: String,
            fillArgb: Int?,
            strokeArgb: Int?,
            strokeWidthPt: Float?,
            timestampMs: Long,
        ) = SceneMutationResult(1L, pageIndex, 0, null, false, false, false)

        override fun redactRegion(
            pageIndex: Int,
            rectPt: PdfRect,
            fillColorArgb: Int,
            timestampMs: Long,
        ) = NativeRedactionResult(SceneMutationResult(1L, pageIndex, 0, null, false, false, false), 0)

        override fun compileSave(mode: SaveMode): ByteArray {
            compileSaveCalls++
            compileSaveModes.add(mode)
            throwOnCompileSave?.let { throw it }
            savedSnapshot = snapshot()
            return "%PDF-1.4\n%batch-saved-${savedSnapshot!!.values.flatten().size}\n%%EOF\n".toByteArray()
        }

        override fun close() {
            closed = true
        }
    }

    private fun makeMultiPageNodes(pageCount: Int, blocksPerPage: Int): Map<Int, List<NativeTextNode>> =
        (0 until pageCount).associateWith { page ->
            (0 until blocksPerPage).map { idx ->
                val top = 72f + idx * 48f
                NativeTextNode(
                    id = "p${page}_text_$idx",
                    pageIndex = page,
                    text = "Mattar item $page-$idx",
                    leftPt = 72f,
                    topPt = top,
                    rightPt = 280f,
                    bottomPt = top + 16f,
                    pageWidthPt = 612f,
                    pageHeightPt = 792f,
                    fontKey = "Helvetica",
                    fontFamily = "Helvetica",
                    fontSizePt = 12f,
                    colorArgb = 0xFF000000.toInt(),
                    isBold = false,
                    isItalic = false,
                )
            }
        }

    private fun nodeToBlock(node: NativeTextNode): PdfTextBlock = PdfTextBlock(
        id = node.id,
        pageIndex = node.pageIndex,
        text = node.text,
        x = node.leftPt,
        y = node.topPt,
        width = node.rightPt - node.leftPt,
        height = node.bottomPt - node.topPt,
        fontSize = node.fontSizePt,
        fontName = node.fontFamily.ifBlank { node.fontKey },
        lineCount = 1,
        colorArgb = node.colorArgb,
    )

    @Test
    fun commitTextEditsBatch_fiftyBlocksAcrossFivePages_usesSingleSessionSingleSaveAndPerPageNodeCache() {
        val tempDir = Files.createTempDirectory("mattar_batch_50_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            val nodesByPage = makeMultiPageNodes(pageCount = 5, blocksPerPage = 10)
            var openBytesCalls = 0
            var lastSession: BatchCountingNativePdfSession? = null
            val factory = NativePdfSessionFactory {
                openBytesCalls++
                BatchCountingNativePdfSession(nodesByPage).also { lastSession = it }
            }
            val backend = RustPdfEditingBackend(factory)
            val requests = nodesByPage.values.flatten().map { node ->
                val block = nodeToBlock(node)
                TextEditRequest(
                    block = block,
                    text = block.text.replace("Mattar", "Flux"),
                    color = block.colorArgb,
                    alignment = block.alignment,
                )
            }
            assertEquals(50, requests.size)

            val result = backend.commitTextEditsBatch(pdfFile, requests)

            val session = requireNotNull(lastSession)
            assertTrue("Batch must persist changes", result.saved)
            assertEquals(50, result.outcomes.size)
            assertEquals(50, result.appliedCount)
            assertTrue(result.outcomes.all { it is TextEditOutcome.Applied })
            assertEquals("openBytes must run exactly once for 50 blocks", 1, openBytesCalls)
            assertEquals("compileSave must run exactly once", 1, session.compileSaveCalls)
            assertEquals(listOf(SaveMode.INCREMENTAL), session.compileSaveModes)
            assertEquals("listTextNodes must run once per distinct page", 5, session.listTextNodesCalls)
            assertEquals("replaceText must run once per block", 50, session.replaceTextCalls)
            assertEquals("No rollbacks expected when all blocks succeed", 0, session.undoCalls)
            assertTrue("Session must be reset/closed after batch save", session.closed)
            val savedTexts = session.savedSnapshot!!.values.flatten().map { it.text }
            assertTrue(savedTexts.all { it.startsWith("Flux item ") })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun commitTextEditsBatch_partialRejection_rollsBackOnlyFailingBlocksViaUndoAndPersistsValidBlocks() {
        val tempDir = Files.createTempDirectory("mattar_batch_partial_rollback_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            val nodesByPage = makeMultiPageNodes(pageCount = 2, blocksPerPage = 3)
            val allNodes = nodesByPage.values.flatten()
            // 0: valid
            // 1: unsupported script in replacement text (rejected before session mutation)
            // 2: fidelity failure after 3 mutations (text + alignment + bold) -> 3 undos
            // 3: checkTextCollision failure after 1 mutation -> 1 undo
            // 4: DirtyMask.COLLISION failure after 1 mutation -> 1 undo
            // 5: valid
            val fidelityFailNode = allNodes[2]
            val collisionCheckNode = allNodes[3]
            val dirtyMaskNode = allNodes[4]

            var lastSession: BatchCountingNativePdfSession? = null
            var openCalls = 0
            val backend = RustPdfEditingBackend(
                NativePdfSessionFactory {
                    openCalls++
                    BatchCountingNativePdfSession(
                        initialNodesByPage = nodesByPage,
                        fidelityFailures = mapOf(fidelityFailNode.id to "Subset font missing glyph"),
                        collisionFailures = mapOf(collisionCheckNode.id to "Overlaps next paragraph"),
                        dirtyMaskCollisionNodeIds = setOf(dirtyMaskNode.id),
                    ).also { lastSession = it }
                },
            )

            val requests = listOf(
                TextEditRequest(
                    block = nodeToBlock(allNodes[0]),
                    text = "Updated 0",
                    color = allNodes[0].colorArgb,
                ),
                TextEditRequest(
                    block = nodeToBlock(allNodes[1]),
                    text = "مرحبا بالعالم",
                    color = allNodes[1].colorArgb,
                ),
                TextEditRequest(
                    block = nodeToBlock(fidelityFailNode),
                    text = "Updated 2",
                    alignment = com.mattar.app.model.TextAlignment.Center,
                    bold = true,
                    color = fidelityFailNode.colorArgb,
                ),
                TextEditRequest(
                    block = nodeToBlock(collisionCheckNode),
                    text = "Updated 3",
                    color = collisionCheckNode.colorArgb,
                ),
                TextEditRequest(
                    block = nodeToBlock(dirtyMaskNode),
                    text = "Updated 4",
                    color = dirtyMaskNode.colorArgb,
                ),
                TextEditRequest(
                    block = nodeToBlock(allNodes[5]),
                    text = "Updated 5",
                    color = allNodes[5].colorArgb,
                ),
            )

            val result = backend.commitTextEditsBatch(pdfFile, requests)

            val session = requireNotNull(lastSession)
            assertTrue("Valid blocks must still be persisted", result.saved)
            assertEquals(1, openCalls)
            assertEquals(1, session.compileSaveCalls)
            assertEquals(2, session.listTextNodesCalls)
            assertEquals(2, result.appliedCount)
            assertTrue(result.outcomes[0] is TextEditOutcome.Applied)
            assertTrue(result.outcomes[1] is TextEditOutcome.Unsupported)
            assertTrue(result.outcomes[2] is TextEditOutcome.Unsupported)
            assertTrue(result.outcomes[3] is TextEditOutcome.Failed)
            assertTrue(result.outcomes[4] is TextEditOutcome.Failed)
            assertTrue(result.outcomes[5] is TextEditOutcome.Applied)
            // 3 undos for fidelityFailNode (replaceText + setTextAlignment + applyInlineStyle)
            // + 1 undo for collisionCheckNode + 1 undo for dirtyMaskNode = 5 undos total.
            assertEquals("Must undo exact mutation count of failing blocks", 5, session.undoCalls)
            assertTrue(session.closed)

            val savedById = session.savedSnapshot!!.values.flatten().associateBy { it.id }
            assertEquals("Updated 0", savedById[allNodes[0].id]?.text)
            assertEquals(allNodes[1].text, savedById[allNodes[1].id]?.text)
            assertEquals(fidelityFailNode.text, savedById[fidelityFailNode.id]?.text)
            assertEquals(collisionCheckNode.text, savedById[collisionCheckNode.id]?.text)
            assertEquals(dirtyMaskNode.text, savedById[dirtyMaskNode.id]?.text)
            assertEquals("Updated 5", savedById[allNodes[5].id]?.text)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun commitTextEditsBatch_incompleteRollbackDiscardsSessionAndLeavesFileUntouched() {
        val tempDir = Files.createTempDirectory("batch_undo_failure").toFile()
        try {
            val file = createSamplePdf(tempDir)
            val original = file.readBytes()
            val pages = makeMultiPageNodes(pageCount = 1, blocksPerPage = 2)
            val nodes = pages.getValue(0)
            val requests = nodes.mapIndexed { index, node ->
                TextEditRequest(
                    block = nodeToBlock(node),
                    text = "Changed $index",
                    color = node.colorArgb,
                    alignment = if (index == 1) com.mattar.app.model.TextAlignment.Center else com.mattar.app.model.TextAlignment.Left,
                )
            }
            for (throws in listOf(false, true)) {
                val session = BatchCountingNativePdfSession(
                    initialNodesByPage = pages,
                    fidelityFailures = mapOf(nodes.last().id to "Rejected"),
                    undoLimit = 1,
                    throwOnUndo = throws,
                )
                val backend = RustPdfEditingBackend(NativePdfSessionFactory { session })
                val result = backend.commitTextEditsBatch(file, requests)
                assertFalse(result.saved)
                assertEquals(0, result.appliedCount)
                assertEquals(2, session.undoCalls)
                assertEquals(0, session.compileSaveCalls)
                assertTrue(session.closed)
                assertTrue(original.contentEquals(file.readBytes()))
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun commitTextEditsBatch_zeroAppliedOrCompileSaveError_skipsPersistAndResetsSession() {
        val tempDir = Files.createTempDirectory("mattar_batch_edge_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            val originalBytes = pdfFile.readBytes()
            val nodesByPage = makeMultiPageNodes(pageCount = 1, blocksPerPage = 2)
            val allNodes = nodesByPage.values.flatten()

            // Case 1: All requests fail collision -> no compileSave, file untouched, session closed.
            var session1: BatchCountingNativePdfSession? = null
            val backend1 = RustPdfEditingBackend(
                NativePdfSessionFactory {
                    BatchCountingNativePdfSession(
                        initialNodesByPage = nodesByPage,
                        collisionFailures = allNodes.associate { it.id to "Overflow" },
                    ).also { session1 = it }
                },
            )
            val res1 = backend1.commitTextEditsBatch(
                pdfFile,
                allNodes.map { TextEditRequest(block = nodeToBlock(it), text = "Longer", color = it.colorArgb) },
            )
            assertFalse(res1.saved)
            assertEquals(0, res1.appliedCount)
            assertEquals(0, session1!!.compileSaveCalls)
            assertEquals(2, session1!!.undoCalls)
            assertTrue(session1!!.closed)
            assertTrue(originalBytes.contentEquals(pdfFile.readBytes()))

            // Case 2: compileSave throws -> session reset, saved=false, no Applied outcomes leaked.
            var session2: BatchCountingNativePdfSession? = null
            val backend2 = RustPdfEditingBackend(
                NativePdfSessionFactory {
                    BatchCountingNativePdfSession(
                        initialNodesByPage = nodesByPage,
                        throwOnCompileSave = IllegalStateException("Disk full"),
                    ).also { session2 = it }
                },
            )
            val res2 = backend2.commitTextEditsBatch(
                pdfFile,
                allNodes.map { TextEditRequest(block = nodeToBlock(it), text = "Updated", color = it.colorArgb) },
            )
            assertFalse(res2.saved)
            assertEquals(0, res2.appliedCount)
            assertEquals(2, res2.outcomes.size)
            assertTrue(res2.outcomes.all { it is TextEditOutcome.Failed })
            assertTrue(session2!!.closed)
            assertTrue(originalBytes.contentEquals(pdfFile.readBytes()))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun commitTextEditsBatch_nativeBenchmark_fiftyBlocksAcrossFivePages_avoidsStackedRevisionBloat() {
        val backend = nativeBackend()
        val tempDir = Files.createTempDirectory("mattar_batch_bench_test").toFile()
        try {
            val basePdf = File(tempDir, "fifty_blocks.pdf")
            PDDocument().use { doc ->
                for (pageIdx in 0 until 5) {
                    val page = PDPage()
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { cs ->
                        for (row in 0 until 10) {
                            cs.beginText()
                            cs.setFont(PDType1Font.HELVETICA, 12f)
                            cs.newLineAtOffset(72f, 720f - row * 60f)
                            cs.showText("Mattar block p$pageIdx r$row")
                            cs.endText()
                        }
                    }
                }
                doc.save(basePdf)
            }

            val seqPdf = File(tempDir, "sequential.pdf").also { basePdf.copyTo(it, overwrite = true) }
            val batchPdf = File(tempDir, "batched.pdf").also { basePdf.copyTo(it, overwrite = true) }

            val seqBlocks = backend.extractTextBlocks(seqPdf)
            assertEquals("Expected 50 blocks across 5 pages", 50, seqBlocks.size)
            backend.resetSession()

            val seqStartNs = System.nanoTime()
            for (block in seqBlocks) {
                val outcome = backend.commitTextEdit(
                    seqPdf,
                    TextEditRequest(
                        block = block,
                        text = block.text.replace("Mattar", "Flux"),
                        color = block.colorArgb,
                        alignment = block.alignment,
                    ),
                )
                assertTrue("Sequential edit failed for ${block.id}: $outcome", outcome.applied)
            }
            val seqElapsedMs = (System.nanoTime() - seqStartNs) / 1_000_000.0

            val batchBlocks = backend.extractTextBlocks(batchPdf)
            assertEquals(50, batchBlocks.size)
            backend.resetSession()

            val batchRequests = batchBlocks.map { block ->
                TextEditRequest(
                    block = block,
                    text = block.text.replace("Mattar", "Flux"),
                    color = block.colorArgb,
                    alignment = block.alignment,
                )
            }
            val batchStartNs = System.nanoTime()
            val batchResult = backend.commitTextEditsBatch(batchPdf, batchRequests)
            val batchElapsedMs = (System.nanoTime() - batchStartNs) / 1_000_000.0

            assertTrue("Batch save must succeed", batchResult.saved)
            assertEquals(50, batchResult.appliedCount)

            val seqSize = seqPdf.length()
            val batchSize = batchPdf.length()
            println(
                "ReplaceAll 50-block benchmark: sequential=${"%.1f".format(seqElapsedMs)}ms ($seqSize bytes) " +
                    "vs batched=${"%.1f".format(batchElapsedMs)}ms ($batchSize bytes)",
            )
            assertTrue(
                "Batched single incremental save ($batchSize bytes) must be smaller than 50 stacked revisions ($seqSize bytes)",
                batchSize < seqSize,
            )

            // Verify every single block in the batched output persisted with updated text.
            val reloadedBlocks = backend.extractTextBlocks(batchPdf)
            assertEquals(50, reloadedBlocks.size)
            assertTrue(
                "All 50 blocks should contain 'Flux block' after batch replace",
                reloadedBlocks.all { it.text.startsWith("Flux block ") },
            )
            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun commitTextEdit_mixedBoldBlock_wholeBlockBoldAppliesAndFindReplacePreservesMixedRuns() {
        val tempPdf = File.createTempFile("mixed_bold_", ".pdf").apply {
            writeBytes("%PDF-1.4\n".toByteArray())
            deleteOnExit()
        }
        val styleBoldArgs = mutableListOf<Boolean?>()
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = if (pageIndex == 0) {
                listOf(
                    NativeTextNode(
                        id = "p0_t1",
                        pageIndex = 0,
                        text = "Plain Bold",
                        leftPt = 72f,
                        topPt = 100f,
                        rightPt = 192f,
                        bottomPt = 114f,
                        pageWidthPt = 612f,
                        pageHeightPt = 792f,
                        fontKey = "Helvetica",
                        fontSizePt = 12f,
                        colorArgb = 0xFF000000.toInt(),
                        isBold = false,
                        isItalic = false,
                    ),
                )
            } else {
                emptyList()
            }

            override fun promoteNode(pageIndex: Int, nodeId: String) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun replaceText(
                pageIndex: Int,
                nodeId: String,
                newText: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
                timestampMs: Long,
            ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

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
            ): SceneMutationResult {
                styleBoldArgs += bold
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(
                pageIndex: Int,
                nodeId: String,
                fillArgb: Int?,
                strokeArgb: Int?,
                strokeWidthPt: Float?,
                timestampMs: Long,
            ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun transformNode(
                pageIndex: Int,
                nodeId: String,
                dxPt: Float,
                dyPt: Float,
                scaleX: Float,
                scaleY: Float,
                timestampMs: Long,
            ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-1.4\n%%rev=$rev\n".toByteArray()

            override fun close() = Unit
        }
        val backend = RustPdfEditingBackend(
            sessionFactory = NativePdfSessionFactory { _ -> fakeSession },
        )
        val plainStyle = PdfTextStyle(fontResourceName = "Helvetica", fontSize = 12f, isBold = false)
        val boldStyle = plainStyle.copy(isBold = true)
        val mixedBlock = PdfTextBlock(
            id = "p0_t1",
            pageIndex = 0,
            text = "Plain Bold",
            x = 72f,
            y = 100f,
            width = 120f,
            height = 14f,
            fontSize = 12f,
            fontName = "Helvetica",
            lineCount = 1,
            style = plainStyle,
            runs = listOf(
                PdfTextRun(startChar = 0, endChar = 6, style = plainStyle),
                PdfTextRun(startChar = 6, endChar = 10, style = boldStyle),
            ),
        )
        try {
            // 1. Whole-block bold=true on mixed paragraph must apply (not return NoChange).
            val boldOutcome = backend.commitTextEdit(
                tempPdf,
                TextEditRequest(
                    block = mixedBlock,
                    text = mixedBlock.text,
                    bold = true,
                ),
            )
            assertTrue("Whole-block bold on mixed block must apply, got $boldOutcome", boldOutcome.applied)
            assertEquals(listOf<Boolean?>(true), styleBoldArgs)

            // 2. Find-and-replace passing bold = false (block summary bold) must NOT wipe bold runs.
            styleBoldArgs.clear()
            val replaceOutcome = backend.commitTextEdit(
                tempPdf,
                TextEditRequest(
                    block = mixedBlock,
                    text = "Plain Bold!",
                    bold = false,
                ),
            )
            assertTrue("Find-and-replace must succeed", replaceOutcome.applied)
            assertTrue("Find-and-replace must not emit bold=false on mixed runs", styleBoldArgs.isEmpty())
        } finally {
            backend.close()
        }
    }

    @Test
    fun failedMutations_resetActiveSessionSoSubsequentEditDoesNotPersistFailedMutation() {
        val tempPdf = File.createTempFile("reset_on_fail_", ".pdf").apply {
            writeBytes("%PDF-1.4\n".toByteArray())
            deleteOnExit()
        }
        val openCount = AtomicInteger(0)
        var failNextSave = true
        val persistedMutations = mutableListOf<String>()

        val backend = RustPdfEditingBackend(
            sessionFactory = NativePdfSessionFactory { _ ->
                val sessionIdx = openCount.incrementAndGet()
                val sessionMutations = mutableListOf<String>()
                object : NativePdfSession {
                    private var rev = 1L

                    override fun pageCount(): Int = 1

                    override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = if (pageIndex == 0) {
                        listOf(
                            NativeTextNode(
                                id = "p0_t1",
                                pageIndex = 0,
                                text = "Hello",
                                leftPt = 72f,
                                topPt = 100f,
                                rightPt = 172f,
                                bottomPt = 114f,
                                pageWidthPt = 612f,
                                pageHeightPt = 792f,
                                fontKey = "Helvetica",
                                fontSizePt = 12f,
                                colorArgb = 0xFF000000.toInt(),
                                isBold = false,
                                isItalic = false,
                            ),
                        )
                    } else {
                        emptyList()
                    }

                    override fun promoteNode(pageIndex: Int, nodeId: String) =
                        SceneMutationResult(++rev, pageIndex, 0, null, false, false)

                    override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0))

                    override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) =
                        SceneMutationResult(++rev, pageIndex, 0, null, false, false)

                    override fun replaceText(
                        pageIndex: Int,
                        nodeId: String,
                        newText: String,
                        caretIndex: Int,
                        selectionStart: Int?,
                        selectionEnd: Int?,
                        timestampMs: Long,
                    ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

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
                    ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

                    override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

                    override fun recolorVectorNode(
                        pageIndex: Int,
                        nodeId: String,
                        fillArgb: Int?,
                        strokeArgb: Int?,
                        strokeWidthPt: Float?,
                        timestampMs: Long,
                    ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

                    override fun transformNode(
                        pageIndex: Int,
                        nodeId: String,
                        dxPt: Float,
                        dyPt: Float,
                        scaleX: Float,
                        scaleY: Float,
                        timestampMs: Long,
                    ): SceneMutationResult {
                        sessionMutations += "move(s$sessionIdx,$dxPt,$dyPt)"
                        return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
                    }

                    override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long): SceneMutationResult {
                        sessionMutations += "delete(s$sessionIdx,$nodeId)"
                        return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
                    }

                    override fun setTextAlignment(pageIndex: Int, nodeId: String, alignment: TextAlignment, timestampMs: Long): SceneMutationResult {
                        sessionMutations += "align(s$sessionIdx,$alignment)"
                        return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
                    }

                    override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                        NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

                    override fun compileSave(mode: SaveMode): ByteArray {
                        if (failNextSave) {
                            throw IllegalStateException("Simulated compileSave failure")
                        }
                        persistedMutations.addAll(sessionMutations)
                        return "%PDF-1.4\n%%s=$sessionIdx\n".toByteArray()
                    }

                    override fun close() = Unit
                }
            },
        )
        val block = PdfTextBlock(
            id = "p0_t1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 100f,
            height = 14f,
            fontSize = 12f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        try {
            // 1. Failed moveTextBlock must reset session.
            failNextSave = true
            assertFalse(backend.moveTextBlock(tempPdf, block, 10f, 10f))
            // 2. Failed deleteTextBlock must open a fresh session and reset on failure.
            assertFalse(backend.deleteTextBlock(tempPdf, block))
            // 3. Failed setTextAlignment must open a fresh session and reset on failure.
            assertFalse(backend.setTextAlignment(tempPdf, block, TextAlignment.Center))
            assertEquals("Each failed mutation must have opened a fresh session", 3, openCount.get())

            // 4. Subsequent succeeding moveTextBlock must open session #4 and NOT persist any prior failed mutation.
            failNextSave = false
            assertTrue(backend.moveTextBlock(tempPdf, block, 25f, 0f))
            assertEquals(4, openCount.get())
            assertEquals(listOf("move(s4,25.0,0.0)"), persistedMutations)
        } finally {
            backend.close()
        }
    }

    @Test
    fun concurrentReadsAndWrites_serializeSafelyUnderSessionLock() {
        val tempPdf = File.createTempFile("concurrent_lock_", ".pdf").apply {
            writeBytes("%PDF-1.4\n".toByteArray())
            deleteOnExit()
        }
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val firstFailure = AtomicReference<Throwable?>(null)

        fun <T> enterGuarded(block: () -> T): T {
            val active = inFlight.incrementAndGet()
            maxConcurrent.accumulateAndGet(active, ::maxOf)
            try {
                Thread.sleep(2)
                return block()
            } finally {
                inFlight.decrementAndGet()
            }
        }

        val backend = RustPdfEditingBackend(
            sessionFactory = NativePdfSessionFactory { _ ->
                object : NativePdfSession {
                    private var rev = 1L

                    override fun pageCount(): Int = enterGuarded { 1 }

                    override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = enterGuarded {
                        if (pageIndex == 0) {
                            listOf(
                                NativeTextNode(
                                    id = "p0_t1",
                                    pageIndex = 0,
                                    text = "Hello",
                                    leftPt = 72f,
                                    topPt = 100f,
                                    rightPt = 172f,
                                    bottomPt = 114f,
                                    pageWidthPt = 612f,
                                    pageHeightPt = 792f,
                                    fontKey = "Helvetica",
                                    fontSizePt = 12f,
                                    colorArgb = 0xFF000000.toInt(),
                                    isBold = false,
                                    isItalic = false,
                                ),
                            )
                        } else {
                            emptyList()
                        }
                    }

                    override fun listTextNodeDetails(pageIndex: Int): List<NativeTextNodeDetail> = enterGuarded { emptyList() }

                    override fun promoteNode(pageIndex: Int, nodeId: String) =
                        SceneMutationResult(++rev, pageIndex, 0, null, false, false)

                    override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0))

                    override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) =
                        SceneMutationResult(++rev, pageIndex, 0, null, false, false)

                    override fun replaceText(
                        pageIndex: Int,
                        nodeId: String,
                        newText: String,
                        caretIndex: Int,
                        selectionStart: Int?,
                        selectionEnd: Int?,
                        timestampMs: Long,
                    ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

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
                    ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

                    override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = enterGuarded { emptyList() }

                    override fun recolorVectorNode(
                        pageIndex: Int,
                        nodeId: String,
                        fillArgb: Int?,
                        strokeArgb: Int?,
                        strokeWidthPt: Float?,
                        timestampMs: Long,
                    ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

                    override fun transformNode(
                        pageIndex: Int,
                        nodeId: String,
                        dxPt: Float,
                        dyPt: Float,
                        scaleX: Float,
                        scaleY: Float,
                        timestampMs: Long,
                    ): SceneMutationResult = enterGuarded {
                        SceneMutationResult(++rev, pageIndex, 0, null, true, false)
                    }

                    override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                        SceneMutationResult(++rev, pageIndex, 0, null, true, false)

                    override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                        NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

                    override fun compileSave(mode: SaveMode): ByteArray = enterGuarded {
                        "%PDF-1.4\n%%rev=$rev\n".toByteArray()
                    }

                    override fun close() = Unit
                }
            },
        )
        val block = PdfTextBlock(
            id = "p0_t1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 100f,
            height = 14f,
            fontSize = 12f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val pool = Executors.newFixedThreadPool(4)
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(4)
        try {
            val tasks = listOf<() -> Unit>(
                { repeat(6) { backend.extractTextBlocksForPage(tempPdf, 0) } },
                { repeat(6) { assertEquals(1, backend.pageCount(tempPdf)) } },
                { repeat(6) { backend.listVectorNodes(tempPdf, 0) } },
                { repeat(4) { assertTrue(backend.moveTextBlock(tempPdf, block, 1f, 0f)) } },
            )
            tasks.forEach { task ->
                pool.submit {
                    try {
                        startGate.await(5, TimeUnit.SECONDS)
                        task()
                    } catch (t: Throwable) {
                        firstFailure.compareAndSet(null, t)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue("Concurrent tasks timed out", doneLatch.await(15, TimeUnit.SECONDS))
            firstFailure.get()?.let { throw it }
            assertEquals("Session lock must serialize all concurrent reads and writes", 1, maxConcurrent.get())
        } finally {
            pool.shutdownNow()
            backend.close()
        }
    }

    @Test
    fun commitTextEditAndBatch_diffAgainstIntersectingRunsForMixedClearsAndSubrangeReverts() {
        val tempDir = Files.createTempDirectory("mattar_run_diff_test").toFile()
        try {
            val pdfFile = createSamplePdf(tempDir)
            val createdSessions = mutableListOf<FakeNativePdfSession>()
            val backend = RustPdfEditingBackend(
                sessionFactory = NativePdfSessionFactory { bytes ->
                    FakeNativePdfSession(bytes).also { createdSessions.add(it) }
                },
            )
            val baseBlock = backend.extractTextBlocks(pdfFile).first()
            val styledRun = PdfTextStyle(
                fontResourceName = "Times-Roman",
                fontSize = baseBlock.fontSize,
                colorArgb = 0xFFCC0000.toInt(),
                charSpacingPt = 1.5f,
                isBold = true,
                isItalic = true,
                isUnderline = true,
                isStrikethrough = true,
                highlightColorArgb = 0xFFFFFF00.toInt(),
            )
            val plainRun = PdfTextStyle(
                fontResourceName = "Helvetica",
                fontSize = baseBlock.fontSize,
                colorArgb = 0xFF000000.toInt(),
                charSpacingPt = 0f,
                isBold = false,
                isItalic = false,
                isUnderline = false,
                isStrikethrough = false,
                highlightColorArgb = null,
            )
            val mixedBlock = baseBlock.copy(
                text = "Styled Plain",
                colorArgb = 0xFF000000.toInt(),
                fontName = "Helvetica",
                highlightColorArgb = null,
                charSpacingPt = 0f,
                style = plainRun,
                isUnderline = false,
                isStrikethrough = false,
                runs = listOf(
                    PdfTextRun(startChar = 0, endChar = 6, style = styledRun),
                    PdfTextRun(startChar = 6, endChar = 12, style = plainRun),
                ),
            )

            // 1. Single commit: clearing mixed booleans + partial highlight when block summary has false/null.
            val clearOutcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(
                    block = mixedBlock,
                    text = mixedBlock.text,
                    bold = false,
                    italic = false,
                    underline = false,
                    strikethrough = false,
                    clearHighlight = true,
                ),
            )
            assertTrue("Mixed boolean + partial highlight clear must apply: $clearOutcome", clearOutcome.applied)
            val clearCall = createdSessions.last().styleCalls.single()
            assertEquals(false, clearCall.bold)
            assertEquals(false, clearCall.italic)
            assertEquals(false, clearCall.underline)
            assertEquals(false, clearCall.strikethrough)
            assertTrue(clearCall.clearHighlight)

            // 2. Single commit: reverting subrange 0..6 color, font, and letter spacing back to block defaults.
            val revertOutcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(
                    block = mixedBlock,
                    text = mixedBlock.text,
                    selectionRange = 0..6,
                    bold = true,
                    italic = true,
                    underline = true,
                    strikethrough = true,
                    color = 0xFF000000.toInt(),
                    fontName = "Helvetica",
                    letterSpacingPt = 0f,
                ),
            )
            assertTrue("Subrange revert to block defaults must apply: $revertOutcome", revertOutcome.applied)
            val revertCall = createdSessions.last().styleCalls.single()
            assertEquals(0, revertCall.startChar)
            assertEquals(6, revertCall.endChar)
            assertEquals(0xFF000000.toInt(), revertCall.colorArgb)
            assertEquals("Helvetica", revertCall.fontNameOverride)
            assertEquals(0f, revertCall.charSpacingPt)
            assertNull(revertCall.bold)
            assertNull(revertCall.italic)

            // 3. Single commit: true no-op on already-plain subrange 6..12 returns NoChange without saving.
            val sessionsBeforeNoOp = createdSessions.size
            val noOpOutcome = backend.commitTextEdit(
                pdfFile,
                TextEditRequest(
                    block = mixedBlock,
                    text = mixedBlock.text,
                    selectionRange = 6..12,
                    bold = false,
                    italic = false,
                    underline = false,
                    strikethrough = false,
                    color = 0xFF000000.toInt(),
                    fontName = "Helvetica",
                    clearHighlight = true,
                    letterSpacingPt = 0f,
                ),
            )
            assertEquals(TextEditOutcome.NoChange, noOpOutcome)
            assertEquals(sessionsBeforeNoOp, createdSessions.size)

            // 4. Batch commit: mixes clear + subrange revert + true no-op in one pass.
            val batchResult = backend.commitTextEditsBatch(
                pdfFile,
                listOf(
                    TextEditRequest(
                        block = mixedBlock,
                        text = mixedBlock.text,
                        bold = false,
                        clearHighlight = true,
                    ),
                    TextEditRequest(
                        block = mixedBlock,
                        text = mixedBlock.text,
                        selectionRange = 0..6,
                        bold = true,
                        italic = true,
                        underline = true,
                        strikethrough = true,
                        color = 0xFF000000.toInt(),
                        fontName = "Helvetica",
                        letterSpacingPt = 0f,
                    ),
                    TextEditRequest(
                        block = mixedBlock,
                        text = mixedBlock.text,
                        selectionRange = 6..12,
                        bold = false,
                        italic = false,
                        underline = false,
                        strikethrough = false,
                        color = 0xFF000000.toInt(),
                        fontName = "Helvetica",
                        clearHighlight = true,
                        letterSpacingPt = 0f,
                    ),
                ),
            )
            assertTrue(batchResult.saved)
            assertEquals(3, batchResult.outcomes.size)
            assertTrue(batchResult.outcomes[0].applied)
            assertTrue(batchResult.outcomes[1].applied)
            assertEquals(TextEditOutcome.NoChange, batchResult.outcomes[2])

            backend.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun extractTextBlocks_usesIsolatedSessionWithoutEvictingOrBlockingActiveSessionAndIssuesSingleCombinedCall() {
        val tempDir = Files.createTempDirectory("mattar_isolated_text_blocks").toFile()
        try {
            val viewerFile = File(tempDir, "viewer.pdf").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val backgroundFile = File(tempDir, "background.pdf").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }

            val activeClosed = java.util.concurrent.atomic.AtomicBoolean(false)
            val extractionEntered = java.util.concurrent.CountDownLatch(1)
            val allowExtractionFinish = java.util.concurrent.CountDownLatch(1)
            val extractAllCalls = java.util.concurrent.atomic.AtomicInteger(0)
            val perPageCalls = java.util.concurrent.atomic.AtomicInteger(0)
            val isolatedClosed = java.util.concurrent.atomic.AtomicInteger(0)

            fun makeBlock(page: Int, id: String, text: String): NativeTextBlock = NativeTextBlock(
                node = NativeTextNode(
                    id = id,
                    pageIndex = page,
                    text = text,
                    leftPt = 72f,
                    topPt = 100f,
                    rightPt = 240f,
                    bottomPt = 118f,
                    pageWidthPt = 612f,
                    pageHeightPt = 792f,
                    fontKey = "F1",
                    fontFamily = "Helvetica",
                    fontSizePt = 12f,
                    colorArgb = 0xFF000000.toInt(),
                    isBold = false,
                    isItalic = false,
                ),
                detail = NativeTextNodeDetail(
                    id = id,
                    pageIndex = page,
                    alignmentCode = 0,
                    wrapWidthPt = 168f,
                    leadingPt = 15f,
                    lineCount = 1,
                    lines = listOf(
                        NativeTextLineSummary(
                            lineIndex = 0,
                            text = text,
                            leftPt = 72f,
                            topPt = 100f,
                            rightPt = 240f,
                            bottomPt = 118f,
                            baselinePt = 112f,
                        ),
                    ),
                ),
            )

            fun stubSession(isViewer: Boolean): NativePdfSession = object : NativePdfSession {
                override fun pageCount(): Int = 4

                override fun listTextNodes(pageIndex: Int): List<NativeTextNode> {
                    perPageCalls.incrementAndGet()
                    return emptyList()
                }

                override fun listTextNodesReadingOrder(pageIndex: Int): List<NativeTextNode> {
                    perPageCalls.incrementAndGet()
                    return emptyList()
                }

                override fun listTextNodeDetails(pageIndex: Int): List<NativeTextNodeDetail> {
                    perPageCalls.incrementAndGet()
                    return emptyList()
                }

                override fun listTextBlocks(pageIndex: Int, readingOrder: Boolean): List<NativeTextBlock> =
                    listOf(makeBlock(pageIndex, "v_$pageIndex", "Viewer Page $pageIndex"))

                override fun extractAllTextBlocks(readingOrder: Boolean): List<NativeTextBlock> {
                    extractAllCalls.incrementAndGet()
                    if (!isViewer) {
                        extractionEntered.countDown()
                        assertTrue(
                            "Background extraction timed out waiting for concurrent viewer read",
                            allowExtractionFinish.await(5, java.util.concurrent.TimeUnit.SECONDS),
                        )
                    }
                    return (0 until 4).map { p -> makeBlock(p, "bg_$p", "Background Page $p") }
                }

                override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult =
                    throw UnsupportedOperationException()

                override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs =
                    throw UnsupportedOperationException()

                override fun setSelection(
                    pageIndex: Int,
                    nodeId: String,
                    caretIndex: Int,
                    selectionStart: Int?,
                    selectionEnd: Int?,
                ): SceneMutationResult = throw UnsupportedOperationException()

                override fun replaceText(
                    pageIndex: Int,
                    nodeId: String,
                    newText: String,
                    caretIndex: Int,
                    selectionStart: Int?,
                    selectionEnd: Int?,
                    timestampMs: Long,
                ): SceneMutationResult = throw UnsupportedOperationException()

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
                ): SceneMutationResult = throw UnsupportedOperationException()

                override fun transformNode(
                    pageIndex: Int,
                    nodeId: String,
                    dxPt: Float,
                    dyPt: Float,
                    scaleX: Float,
                    scaleY: Float,
                    timestampMs: Long,
                ): SceneMutationResult = throw UnsupportedOperationException()

                override fun deleteNode(
                    pageIndex: Int,
                    nodeId: String,
                    timestampMs: Long,
                ): SceneMutationResult = throw UnsupportedOperationException()

                override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

                override fun recolorVectorNode(
                    pageIndex: Int,
                    nodeId: String,
                    fillArgb: Int?,
                    strokeArgb: Int?,
                    strokeWidthPt: Float?,
                    timestampMs: Long,
                ): SceneMutationResult = throw UnsupportedOperationException()

                override fun redactRegion(
                    pageIndex: Int,
                    rectPt: PdfRect,
                    fillColorArgb: Int,
                    timestampMs: Long,
                ): NativeRedactionResult = throw UnsupportedOperationException()

                override fun compileSave(mode: SaveMode): ByteArray = ByteArray(0)

                override fun close() {
                    if (isViewer) {
                        activeClosed.set(true)
                    } else {
                        isolatedClosed.incrementAndGet()
                    }
                }
            }

            val factory = object : NativePdfSessionFactory {
                override fun openBytes(pdfBytes: ByteArray): NativePdfSession = stubSession(isViewer = false)

                override fun openFile(file: File): NativePdfSession =
                    stubSession(isViewer = file.absolutePath == viewerFile.absolutePath)
            }

            val backend = RustPdfEditingBackend(factory)
            try {
                // Prime active viewer session.
                assertEquals(4, backend.pageCount(viewerFile))

                // Start background multi-page extraction on a different file.
                val extractedRef = java.util.concurrent.atomic.AtomicReference<List<com.mattar.app.model.PdfTextBlock>>()
                val worker = Thread {
                    extractedRef.set(backend.extractTextBlocks(backgroundFile, readingOrder = true))
                }
                worker.start()

                assertTrue(
                    "Background extraction should start",
                    extractionEntered.await(5, java.util.concurrent.TimeUnit.SECONDS),
                )

                // Concurrent viewer read must succeed immediately without blocking on background extraction.
                val viewerBlocks = backend.extractTextBlocksForPage(viewerFile, pageIndex = 0, readingOrder = true)
                assertEquals(listOf("Viewer Page 0"), viewerBlocks.map { it.text })
                assertFalse("Active viewer session must not be closed by background extraction", activeClosed.get())

                allowExtractionFinish.countDown()
                worker.join(5000)
                assertFalse("Worker thread must finish", worker.isAlive)

                val bgBlocks = extractedRef.get()
                assertEquals(4, bgBlocks.size)
                assertEquals(listOf("Background Page 0", "Background Page 1", "Background Page 2", "Background Page 3"), bgBlocks.map { it.text })
                assertEquals("Must issue exactly 1 combined extractAllTextBlocks call", 1, extractAllCalls.get())
                assertEquals("Must not invoke per-page FFI calls", 0, perPageCalls.get())
                assertEquals("Isolated session must be closed deterministically", 1, isolatedClosed.get())
                assertFalse("Active viewer session must remain open", activeClosed.get())
            } finally {
                backend.close()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun pipelines_useIsolatedDocumentExtractionWithoutEvictingActiveViewerSession() {
        val tempDir = Files.createTempDirectory("mattar_pipeline_isolation").toFile()
        try {
            val viewerFile = File(tempDir, "viewer.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val workFile = File(tempDir, "work.pdf").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            val activeClosed = java.util.concurrent.atomic.AtomicBoolean(false)
            val isolatedExtractAllCalls = java.util.concurrent.atomic.AtomicInteger(0)
            val isolatedClosed = java.util.concurrent.atomic.AtomicInteger(0)

            fun stubSession(isViewer: Boolean): NativePdfSession = object : NativePdfSession {
                override fun pageCount(): Int = 2

                override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

                override fun extractAllTextBlocks(readingOrder: Boolean): List<NativeTextBlock> {
                    if (!isViewer) isolatedExtractAllCalls.incrementAndGet()
                    return listOf(
                        NativeTextBlock(
                            node = NativeTextNode(
                                id = "p0_t0",
                                pageIndex = 0,
                                text = "Invoice Total 42.00",
                                leftPt = 72f,
                                topPt = 100f,
                                rightPt = 260f,
                                bottomPt = 116f,
                                pageWidthPt = 612f,
                                pageHeightPt = 792f,
                                fontKey = "F1",
                                fontFamily = "Helvetica",
                                fontSizePt = 12f,
                                colorArgb = 0xFF000000.toInt(),
                                isBold = false,
                                isItalic = false,
                            ),
                            detail = NativeTextNodeDetail(
                                id = "p0_t0",
                                pageIndex = 0,
                                alignmentCode = 0,
                                wrapWidthPt = 188f,
                                leadingPt = 15f,
                                lineCount = 1,
                                lines = listOf(
                                    NativeTextLineSummary(0, "Invoice Total 42.00", 72f, 100f, 260f, 116f, 112f),
                                ),
                            ),
                        ),
                    )
                }

                override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult =
                    throw UnsupportedOperationException()

                override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs =
                    throw UnsupportedOperationException()

                override fun setSelection(
                    pageIndex: Int,
                    nodeId: String,
                    caretIndex: Int,
                    selectionStart: Int?,
                    selectionEnd: Int?,
                ): SceneMutationResult = throw UnsupportedOperationException()

                override fun replaceText(
                    pageIndex: Int,
                    nodeId: String,
                    newText: String,
                    caretIndex: Int,
                    selectionStart: Int?,
                    selectionEnd: Int?,
                    timestampMs: Long,
                ): SceneMutationResult = throw UnsupportedOperationException()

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
                ): SceneMutationResult = throw UnsupportedOperationException()

                override fun transformNode(
                    pageIndex: Int,
                    nodeId: String,
                    dxPt: Float,
                    dyPt: Float,
                    scaleX: Float,
                    scaleY: Float,
                    timestampMs: Long,
                ): SceneMutationResult = throw UnsupportedOperationException()

                override fun deleteNode(
                    pageIndex: Int,
                    nodeId: String,
                    timestampMs: Long,
                ): SceneMutationResult = throw UnsupportedOperationException()

                override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

                override fun recolorVectorNode(
                    pageIndex: Int,
                    nodeId: String,
                    fillArgb: Int?,
                    strokeArgb: Int?,
                    strokeWidthPt: Float?,
                    timestampMs: Long,
                ): SceneMutationResult = throw UnsupportedOperationException()

                override fun redactRegion(
                    pageIndex: Int,
                    rectPt: PdfRect,
                    fillColorArgb: Int,
                    timestampMs: Long,
                ): NativeRedactionResult = throw UnsupportedOperationException()

                override fun compileSave(mode: SaveMode): ByteArray = ByteArray(0)

                override fun close() {
                    if (isViewer) activeClosed.set(true) else isolatedClosed.incrementAndGet()
                }
            }

            val factory = object : NativePdfSessionFactory {
                override fun openBytes(pdfBytes: ByteArray): NativePdfSession = stubSession(isViewer = false)

                override fun openFile(file: File): NativePdfSession =
                    stubSession(isViewer = file.absolutePath == viewerFile.absolutePath)
            }

            val backend = RustPdfEditingBackend(factory)
            try {
                assertEquals(2, backend.pageCount(viewerFile))

                val converter = com.mattar.app.pipelines.FormatConverter(context = null, textBackend = backend)
                val docxOut = File(tempDir, "out.docx")
                val csvOut = File(tempDir, "out.csv")
                kotlinx.coroutines.runBlocking {
                    assertTrue(converter.exportToDocx(workFile, docxOut).isSuccess)
                    assertTrue(converter.exportToCsv(workFile, csvOut).isSuccess)
                }

                val pdfOps = com.mattar.app.pdf.PdfDocumentOperations(context = null, textBackend = backend)
                val redactionBlocks = pdfOps.extractRedactionTextBlocks(workFile)
                assertEquals(1, redactionBlocks.size)

                assertFalse("Active viewer session must not be evicted by DOCX/CSV/Redaction", activeClosed.get())
                assertEquals(3, isolatedExtractAllCalls.get())
                assertEquals(3, isolatedClosed.get())
            } finally {
                backend.close()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
