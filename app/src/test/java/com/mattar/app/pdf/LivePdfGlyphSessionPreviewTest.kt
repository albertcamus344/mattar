package com.mattar.app.pdf

import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.viewport.DefaultContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.LiveCommitAttempt
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.model.PdfRect
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.TextAlignment
import com.mattar.app.pdf.scene.BaseRevisionFileStamp
import com.mattar.app.pdf.scene.CompiledSavePayload
import com.mattar.app.pdf.scene.DirtyMask
import com.mattar.app.pdf.scene.NativeLayerPreviewPdfs
import com.mattar.app.pdf.scene.NativePagePreview
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.NativeRedactionResult
import com.mattar.app.pdf.scene.NativeTextNode
import com.mattar.app.pdf.scene.NativeVectorNode
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pdf.scene.SaveMode
import com.mattar.app.pdf.scene.SceneMutationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LivePdfGlyphSessionPreviewTest {
    @Test
    fun compilePreviewPdf_isRevisionKeyedAndGatesCollisionsAndUnsupportedInput() {
        var obstructed: String? = null
        var lastText = "Hello"
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

            override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs =
                NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(
                pageIndex: Int,
                nodeId: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun replaceText(
                pageIndex: Int,
                nodeId: String,
                newText: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
                timestampMs: Long,
            ): SceneMutationResult {
                lastText = newText
                val collides = newText.contains('\n')
                obstructed = if (collides) "Downward expansion overlaps content below" else null
                val mask = if (collides) DirtyMask.COLLISION else 0
                return SceneMutationResult(++rev, pageIndex, mask, null, true, false)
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
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(
                pageIndex: Int,
                nodeId: String,
                fillArgb: Int?,
                strokeArgb: Int?,
                strokeWidthPt: Float?,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun transformNode(
                pageIndex: Int,
                nodeId: String,
                dxPt: Float,
                dyPt: Float,
                scaleX: Float,
                scaleY: Float,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(
                pageIndex: Int,
                nodeId: String,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(
                pageIndex: Int,
                rectPt: PdfRect,
                fillColorArgb: Int,
                timestampMs: Long,
            ): NativeRedactionResult = NativeRedactionResult(
                SceneMutationResult(++rev, pageIndex, 0, null, true, false),
                0,
            )

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-$rev-$lastText".toByteArray()

            override fun compilePreviewPage(pageIndex: Int): NativePagePreview =
                NativePagePreview(
                    revision = rev,
                    pageIndex = 0,
                    pdfBytes = "%PDF-preview-$rev-$lastText".toByteArray(),
                )

            override fun checkTextCollision(pageIndex: Int, nodeId: String): String? = obstructed

            override fun close() = Unit
        }

        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
        )
        try {
            assertEquals(0L, live.contentRevision.value)

            // Selection-only move must not bump contentRevision.
            live.layoutText("Hello", caretIndex = 2)
            assertEquals(0L, live.contentRevision.value)

            // Valid text edit bumps contentRevision and compiles matching revision bytes.
            live.layoutText("Hello!")
            val rev1 = live.contentRevision.value
            assertTrue(rev1 > 0L)
            val compiled1 = live.compilePreviewPdf() as LivePdfGlyphSession.PreviewCompileResult.Compiled
            assertEquals(rev1, compiled1.contentRevision)
            assertEquals(rev1, compiled1.pdfRevision)
            assertEquals(0, compiled1.pageIndex)
            assertArrayEquals("%PDF-preview-$rev1-Hello!".toByteArray(), compiled1.pdfBytes)

            // Caret move after edit bumps pdfRevision on selection, not contentRevision.
            live.layoutText("Hello!", caretIndex = 3)
            assertEquals(rev1, live.contentRevision.value)

            // Unsupported script surfaces warning without advancing contentRevision.
            live.layoutText("Hello! 你好")
            assertEquals(rev1, live.contentRevision.value)
            assertTrue(live.unsupportedInputWarning.value != null)
            assertTrue(live.compilePreviewPdf() is LivePdfGlyphSession.PreviewCompileResult.Failed)

            // Recovering clears unsupported warning and advances revision.
            live.layoutText("Hello! World")
            val rev2 = live.contentRevision.value
            assertTrue(rev2 > rev1)
            assertNull(live.unsupportedInputWarning.value)

            // Collision returns Collision and retains explicit reason until resolved.
            live.layoutText("Hello!\nCollision")
            val rev3 = live.contentRevision.value
            assertTrue(rev3 > rev2)
            val collision = live.compilePreviewPdf() as LivePdfGlyphSession.PreviewCompileResult.Collision
            assertEquals(rev3, collision.contentRevision)
            assertEquals("Downward expansion overlaps content below", collision.message)

            // Resolving collision clears warning and compiles the new revision.
            live.layoutText("Hello! OK", alignment = TextAlignment.Left)
            val rev4 = live.contentRevision.value
            assertTrue(rev4 > rev3)
            val compiled4 = live.compilePreviewPdf() as LivePdfGlyphSession.PreviewCompileResult.Compiled
            assertEquals(rev4, compiled4.contentRevision)
            assertArrayEquals("%PDF-preview-$rev4-Hello! OK".toByteArray(), compiled4.pdfBytes)
        } finally {
            live.close()
        }
    }

    @Test
    fun compilePreviewPdf_returnsFailedWithoutNativeSessionOrAfterClose() {
        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val fallbackOnly = LivePdfGlyphSession(block = block)
        assertTrue(fallbackOnly.compilePreviewPdf() is LivePdfGlyphSession.PreviewCompileResult.Failed)
        fallbackOnly.close()
        assertTrue(fallbackOnly.compilePreviewPdf() is LivePdfGlyphSession.PreviewCompileResult.Failed)
    }

    @Test
    fun coordinator_usesCompiledCommitHandlerAndKeepsInvalidDraftsActiveWithoutFallback() = runBlocking {
        var obstructed: String? = null
        var lastText = "Hello"
        var lastCaret = -1
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

            override fun promoteNode(pageIndex: Int, nodeId: String) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun replaceText(
                pageIndex: Int, nodeId: String, newText: String, caretIndex: Int,
                selectionStart: Int?, selectionEnd: Int?, timestampMs: Long,
            ): SceneMutationResult {
                lastText = newText
                lastCaret = caretIndex
                val collides = newText.contains('\n')
                obstructed = if (collides) "Collision below" else null
                return SceneMutationResult(++rev, pageIndex, if (collides) DirtyMask.COLLISION else 0, null, true, false)
            }

            override fun applyInlineStyle(
                pageIndex: Int, nodeId: String, startChar: Int, endChar: Int,
                bold: Boolean?, italic: Boolean?, underline: Boolean?, colorArgb: Int?,
                fontSizePt: Float?, timestampMs: Long, strikethrough: Boolean?, fontFamily: String?,
                highlightColorArgb: Int?, clearHighlight: Boolean, charSpacingPt: Float?, leadingPt: Float?,
            ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-compiled-$rev-$lastText".toByteArray()

            override fun checkTextCollision(pageIndex: Int, nodeId: String): String? = obstructed

            override fun close() = Unit
        }

        val sourceFile = File.createTempFile("live_commit_", ".pdf").apply {
            writeBytes("%PDF-1.4\n".toByteArray())
            deleteOnExit()
        }
        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
            sourceFile = sourceFile,
        )

        var fallbackCalled = false
        var compiledSource: File? = null
        var compiledPayload: CompiledSavePayload? = null
        var blockedMessage: String? = null

        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitText = { _, _, _, _, _ ->
                fallbackCalled = true
                true
            },
            onCommitCompiledText = { _, src, payload, _ ->
                compiledSource = src
                compiledPayload = payload
                true
            },
            onEditBlocked = { blockedMessage = it },
        )

        coordinator.setLiveCompiledCommitHandler(block.id) { _, liveText, fmt, ops ->
            live.prepareCompiledCommitAwaitingPreview(
                expectedText = liveText,
                expectedFormatting = fmt,
                expectedInlineStyleOps = ops,
                expectedCaretIndex = coordinator.selectionState.value.caretIndex,
                timeoutMs = 50L,
            )
        }

        try {
            coordinator.selectText(block, startInPlaceEditing = true)
            coordinator.updateLiveText("Hello\nTooTall")
            live.layoutText("Hello\nTooTall")

            // Collision draft must be blocked, must NOT invoke fallback onCommitText, and must stay active.
            assertFalse(coordinator.finishEditing().await())
            assertFalse(fallbackCalled)
            assertNull(compiledPayload)
            assertEquals("Collision below", blockedMessage)
            assertTrue(coordinator.selectionState.value.isEditingInPlace)
            assertEquals("Hello\nTooTall", coordinator.selectionState.value.liveText)

            coordinator.updateLiveText("Hello OK")
            coordinator.updateSelection(3, 3)
            assertFalse(coordinator.finishEditing().await())
            assertEquals(3, lastCaret)
            assertEquals("The live preview is still updating", blockedMessage)
            assertTrue(coordinator.selectionState.value.isEditingInPlace)

            live.markPreviewRendered(live.contentRevision.value)
            assertTrue(coordinator.finishEditing().await())
            assertFalse(fallbackCalled)
            assertEquals(sourceFile, compiledSource)
            val payloadBytes = (compiledPayload as CompiledSavePayload.FullDocument).pdfBytes
            assertTrue(String(payloadBytes).contains("Hello OK"))
            assertFalse(coordinator.selectionState.value.isEditingInPlace)
        } finally {
            live.close()
        }
    }

    @Test
    fun layoutText_typingAfterInlineStyle_callsReplaceTextWithoutReplayingAppliedOps() {
        val replaceCalls = mutableListOf<String>()
        val styleCalls = mutableListOf<Triple<Int, Int, String>>()
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

            override fun promoteNode(pageIndex: Int, nodeId: String) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun replaceText(
                pageIndex: Int, nodeId: String, newText: String, caretIndex: Int,
                selectionStart: Int?, selectionEnd: Int?, timestampMs: Long,
            ): SceneMutationResult {
                replaceCalls += newText
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun applyInlineStyle(
                pageIndex: Int, nodeId: String, startChar: Int, endChar: Int,
                bold: Boolean?, italic: Boolean?, underline: Boolean?, colorArgb: Int?,
                fontSizePt: Float?, timestampMs: Long, strikethrough: Boolean?, fontFamily: String?,
                highlightColorArgb: Int?, clearHighlight: Boolean, charSpacingPt: Float?, leadingPt: Float?,
            ): SceneMutationResult {
                val tag = when {
                    bold != null -> "bold=$bold"
                    italic != null -> "italic=$italic"
                    else -> "other"
                }
                styleCalls += Triple(startChar, endChar, tag)
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-$rev".toByteArray()

            override fun close() = Unit
        }

        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello World",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
        )
        try {
            // 1. Style "World" (6..11) bold.
            val op1 = InlineStyleOp(startChar = 6, endChar = 11, bold = true)
            live.layoutText("Hello World", caretIndex = 11, inlineStyleOps = listOf(op1))
            assertEquals(emptyList<String>(), replaceCalls)
            assertEquals(listOf(Triple(6, 11, "bold=true")), styleCalls)

            // 2. Type "Big " before "Hello"; coordinator rebases op1 to 10..15.
            // Rust replaceText already shifts its runs, so applyInlineStyle must NOT replay op1.
            val op1Shifted = op1.copy(startChar = 10, endChar = 15)
            live.layoutText("Big Hello World", caretIndex = 4, inlineStyleOps = listOf(op1Shifted))
            assertEquals(listOf("Big Hello World"), replaceCalls)
            assertEquals(listOf(Triple(6, 11, "bold=true")), styleCalls)

            // 3. Apply a new italic style on "Big" (0..3); only the newly appended op should apply.
            val op2 = InlineStyleOp(startChar = 0, endChar = 3, italic = true)
            live.layoutText("Big Hello World", caretIndex = 3, inlineStyleOps = listOf(op1Shifted, op2))
            assertEquals(
                listOf(Triple(6, 11, "bold=true"), Triple(0, 3, "italic=true")),
                styleCalls,
            )
        } finally {
            live.close()
        }
    }

    @Test
    fun prepareCompiledCommit_catchupAppliesRebasedInlineStyleOpsToEditedCharacters() = runBlocking {
        val appliedStyles = mutableListOf<Triple<Int, Int, Boolean?>>()
        var lastText = "Hello World"
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

            override fun promoteNode(pageIndex: Int, nodeId: String) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun replaceText(
                pageIndex: Int, nodeId: String, newText: String, caretIndex: Int,
                selectionStart: Int?, selectionEnd: Int?, timestampMs: Long,
            ): SceneMutationResult {
                lastText = newText
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun applyInlineStyle(
                pageIndex: Int, nodeId: String, startChar: Int, endChar: Int,
                bold: Boolean?, italic: Boolean?, underline: Boolean?, colorArgb: Int?,
                fontSizePt: Float?, timestampMs: Long, strikethrough: Boolean?, fontFamily: String?,
                highlightColorArgb: Int?, clearHighlight: Boolean, charSpacingPt: Float?, leadingPt: Float?,
            ): SceneMutationResult {
                appliedStyles += Triple(startChar, endChar, bold)
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-$rev-$lastText".toByteArray()

            override fun close() = Unit
        }

        val sourceFile = File.createTempFile("live_rebase_", ".pdf").apply {
            writeBytes("%PDF-1.4\n".toByteArray())
            deleteOnExit()
        }
        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello World",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
            sourceFile = sourceFile,
        )
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitCompiledText = { _, _, _, _ -> true },
        )
        try {
            coordinator.selectText(block, startInPlaceEditing = true)
            coordinator.updateSelection(6, 11) // "World"
            coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = true))
            coordinator.updateSelection(0, 0)
            coordinator.updateLiveText("Big Hello World")

            val state = coordinator.selectionState.value
            // Trigger fresh catch-up inside prepareCompiledCommitAwaitingPreview (never called layoutText first).
            live.prepareCompiledCommitAwaitingPreview(
                expectedText = state.liveText,
                expectedFormatting = state.formatting!!,
                expectedInlineStyleOps = state.inlineStyleOps,
                expectedCaretIndex = state.caretIndex,
                timeoutMs = 50L,
            )
            assertEquals("Big Hello World", lastText)
            assertEquals(listOf(Triple(10, 15, true)), appliedStyles)
            assertEquals("World", lastText.substring(10, 15))
        } finally {
            live.close()
        }
    }

    @Test
    fun layoutText_partialInlineStyleUndoAndRedo_resetsAndReplaysOnlySurvivingOps() {
        val events = mutableListOf<String>()
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

            override fun promoteNode(pageIndex: Int, nodeId: String) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun resetTextNode(pageIndex: Int, nodeId: String, timestampMs: Long): SceneMutationResult {
                events += "reset"
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun replaceText(
                pageIndex: Int, nodeId: String, newText: String, caretIndex: Int,
                selectionStart: Int?, selectionEnd: Int?, timestampMs: Long,
            ): SceneMutationResult {
                events += "replace:$newText"
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun setTextAlignment(
                pageIndex: Int,
                nodeId: String,
                alignment: TextAlignment,
                timestampMs: Long,
            ): SceneMutationResult {
                events += "align:$alignment"
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun applyInlineStyle(
                pageIndex: Int, nodeId: String, startChar: Int, endChar: Int,
                bold: Boolean?, italic: Boolean?, underline: Boolean?, colorArgb: Int?,
                fontSizePt: Float?, timestampMs: Long, strikethrough: Boolean?, fontFamily: String?,
                highlightColorArgb: Int?, clearHighlight: Boolean, charSpacingPt: Float?, leadingPt: Float?,
            ): SceneMutationResult {
                val tag = when {
                    bold != null -> "bold=$bold"
                    italic != null -> "italic=$italic"
                    else -> "other"
                }
                events += "style:$startChar..$endChar:$tag"
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-$rev".toByteArray()

            override fun close() = Unit
        }

        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello World",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
        )
        try {
            val boldOp = InlineStyleOp(startChar = 0, endChar = 5, bold = true)
            val italicOp = InlineStyleOp(startChar = 6, endChar = 9, italic = true)

            // Edit text, center align, apply bold then italic.
            live.layoutText(
                liveText = "Hello Big World",
                alignment = TextAlignment.Center,
                inlineStyleOps = listOf(boldOp, italicOp),
            )
            events.clear()

            // Undo italic: must reset node, reapply edited text & alignment, and replay only boldOp.
            live.layoutText(
                liveText = "Hello Big World",
                alignment = TextAlignment.Center,
                inlineStyleOps = listOf(boldOp),
            )
            assertEquals(
                listOf(
                    "reset",
                    "replace:Hello Big World",
                    "align:Center",
                    "style:0..5:bold=true",
                ),
                events,
            )
            events.clear()

            // Redo italic: prefix-append path must apply only italicOp without resetting.
            live.layoutText(
                liveText = "Hello Big World",
                alignment = TextAlignment.Center,
                inlineStyleOps = listOf(boldOp, italicOp),
            )
            assertEquals(listOf("style:6..9:italic=true"), events)
        } finally {
            live.close()
        }
    }

    @Test
    fun layoutText_undoFinalInlineStyle_resetsWithoutBlockStyleOverwriteUnlessStyleDiffersFromOriginal() {
        val events = mutableListOf<String>()
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

            override fun promoteNode(pageIndex: Int, nodeId: String) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun resetTextNode(pageIndex: Int, nodeId: String, timestampMs: Long): SceneMutationResult {
                events += "reset"
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun replaceText(
                pageIndex: Int, nodeId: String, newText: String, caretIndex: Int,
                selectionStart: Int?, selectionEnd: Int?, timestampMs: Long,
            ): SceneMutationResult {
                events += "replace:$newText"
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun applyInlineStyle(
                pageIndex: Int, nodeId: String, startChar: Int, endChar: Int,
                bold: Boolean?, italic: Boolean?, underline: Boolean?, colorArgb: Int?,
                fontSizePt: Float?, timestampMs: Long, strikethrough: Boolean?, fontFamily: String?,
                highlightColorArgb: Int?, clearHighlight: Boolean, charSpacingPt: Float?, leadingPt: Float?,
            ): SceneMutationResult {
                events += "style:$startChar..$endChar:color=$colorArgb:bold=$bold"
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-$rev".toByteArray()

            override fun close() = Unit
        }

        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Black Blue",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            colorArgb = 0xFF000000.toInt(),
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
        )
        try {
            val redOp = InlineStyleOp(startChar = 6, endChar = 10, colorArgb = 0xFFFF0000.toInt())
            live.layoutText("Black Blue", inlineStyleOps = listOf(redOp))
            events.clear()

            // Undo the final inline style back to baseline: must reset and NOT overwrite block style.
            live.layoutText("Black Blue", inlineStyleOps = emptyList())
            assertEquals(listOf("reset"), events)
            events.clear()

            // Re-apply redOp, then replace with an explicit whole-block bold op.
            live.layoutText("Black Blue", inlineStyleOps = listOf(redOp))
            events.clear()
            val wholeBoldOp = InlineStyleOp(startChar = 0, endChar = Int.MAX_VALUE, bold = true)
            live.layoutText("Black Blue", bold = true, inlineStyleOps = listOf(wholeBoldOp))
            assertEquals(listOf("reset", "style:0..10:color=null:bold=true"), events)
        } finally {
            live.close()
        }
    }

    @Test
    fun prepareCompiledCommit_afterUndoInSession_resetsNodeAndCompilesWithoutUndoneStyle() = runBlocking {
        var resetCount = 0
        val activeStyles = mutableListOf<String>()
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

            override fun promoteNode(pageIndex: Int, nodeId: String) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun resetTextNode(pageIndex: Int, nodeId: String, timestampMs: Long): SceneMutationResult {
                resetCount++
                activeStyles.clear()
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun replaceText(
                pageIndex: Int, nodeId: String, newText: String, caretIndex: Int,
                selectionStart: Int?, selectionEnd: Int?, timestampMs: Long,
            ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun applyInlineStyle(
                pageIndex: Int, nodeId: String, startChar: Int, endChar: Int,
                bold: Boolean?, italic: Boolean?, underline: Boolean?, colorArgb: Int?,
                fontSizePt: Float?, timestampMs: Long, strikethrough: Boolean?, fontFamily: String?,
                highlightColorArgb: Int?, clearHighlight: Boolean, charSpacingPt: Float?, leadingPt: Float?,
            ): SceneMutationResult {
                activeStyles += "$startChar..$endChar:bold=$bold"
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

            override fun compileSave(mode: SaveMode): ByteArray =
                "%PDF-$rev-styles=${activeStyles.joinToString(",")}".toByteArray()

            override fun close() = Unit
        }

        val sourceFile = File.createTempFile("live_undo_commit_", ".pdf").apply {
            writeBytes("%PDF-1.4\n".toByteArray())
            deleteOnExit()
        }
        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello World",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
            sourceFile = sourceFile,
        )
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitCompiledText = { _, _, _, _ -> true },
        )
        try {
            coordinator.selectText(block, startInPlaceEditing = true)
            coordinator.updateSelection(6, 11)
            coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = true))
            val styledState = coordinator.selectionState.value
            live.layoutText(
                liveText = styledState.liveText,
                caretIndex = styledState.caretIndex,
                inlineStyleOps = styledState.inlineStyleOps,
            )
            assertEquals(listOf("6..11:bold=true"), activeStyles)

            // Undo in coordinator without calling layoutText first; prepareCompiledCommitAwaitingPreview must
            // run catchup reset so the compiled PDF contains zero undone inline styles.
            assertTrue(coordinator.undoInSession())
            val undoneState = coordinator.selectionState.value
            assertTrue(undoneState.inlineStyleOps.isEmpty())

            val firstAttempt = live.prepareCompiledCommitAwaitingPreview(
                expectedText = undoneState.liveText,
                expectedFormatting = undoneState.formatting!!,
                expectedInlineStyleOps = undoneState.inlineStyleOps,
                expectedCaretIndex = undoneState.caretIndex,
                timeoutMs = 50L,
            )
            assertTrue(firstAttempt is LiveCommitAttempt.Blocked)
            assertEquals(1, resetCount)
            assertTrue(activeStyles.isEmpty())

            live.markPreviewRendered(live.contentRevision.value)
            val compiled = live.prepareCompiledCommitAwaitingPreview(
                expectedText = undoneState.liveText,
                expectedFormatting = undoneState.formatting!!,
                expectedInlineStyleOps = undoneState.inlineStyleOps,
                expectedCaretIndex = undoneState.caretIndex,
            ) as LiveCommitAttempt.Compiled
            val payloadBytes = (compiled.payload as CompiledSavePayload.FullDocument).pdfBytes
            assertTrue(String(payloadBytes).endsWith("styles="))
        } finally {
            live.close()
        }
    }

    @Test
    fun prepareCompiledCommitAwaitingPreview_catchupLayoutSucceedsOncePreviewRenders() = runBlocking {
        var lastText = "Hello"
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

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
            ): SceneMutationResult {
                lastText = newText
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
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
            ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-compiled-$rev-$lastText".toByteArray()

            override fun close() = Unit
        }

        val sourceFile = File.createTempFile("live_await_", ".pdf").apply {
            writeBytes("%PDF-1.4\n".toByteArray())
            deleteOnExit()
        }
        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
            sourceFile = sourceFile,
        )
        var fallbackCalled = false
        var compiledPayload: CompiledSavePayload? = null
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitText = { _, _, _, _, _ ->
                fallbackCalled = true
                true
            },
            onCommitCompiledText = { _, _, payload, _ ->
                compiledPayload = payload
                true
            },
        )
        coordinator.setLiveCompiledCommitHandler(block.id) { _, liveText, fmt, ops ->
            live.prepareCompiledCommitAwaitingPreview(
                expectedText = liveText,
                expectedFormatting = fmt,
                expectedInlineStyleOps = ops,
                expectedCaretIndex = coordinator.selectionState.value.caretIndex,
            )
        }

        try {
            coordinator.selectText(block, startInPlaceEditing = true)
            // Update text in coordinator WITHOUT calling layoutText first (triggers catchup layout).
            val initialRev = live.contentRevision.value
            coordinator.updateLiveText("Hello Instant Done")

            // Simulate the Compose LaunchedEffect rendering the new contentRevision asynchronously.
            val rendererJob = launch(Dispatchers.Default) {
                val targetRev = live.contentRevision.first { it > initialRev }
                live.markPreviewRendered(targetRev)
            }

            assertTrue("First Done tap must succeed once catchup preview renders", coordinator.finishEditing().await())
            rendererJob.join()
            assertFalse("Fallback onCommitText must never run", fallbackCalled)
            val payloadBytes = (compiledPayload as CompiledSavePayload.FullDocument).pdfBytes
            assertTrue(String(payloadBytes).contains("Hello Instant Done"))
        } finally {
            live.close()
        }
    }

    @Test
    fun syncDraftForCommit_clampedFontSizeDoesNotTriggerSpuriousCatchupLayout() {
        var styleCalls = 0
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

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
                styleCalls++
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

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-$rev".toByteArray()

            override fun close() = Unit
        }

        // Block with fontSize < 1pt exercises the coerceAtLeast(1f) clamp boundary.
        val block = PdfTextBlock(
            id = "p0_tiny",
            pageIndex = 0,
            text = "Tiny",
            x = 72f,
            y = 100f,
            width = 100f,
            height = 10f,
            fontSize = 0.5f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
            sourceFile = File.createTempFile("tiny_", ".pdf").apply { deleteOnExit() },
        )
        try {
            val fmt = block.defaultFormatting()
            live.layoutText(liveText = "Tiny!", fontScale = 1.0f)
            val revAfterLayout = live.contentRevision.value
            val callsAfterLayout = styleCalls

            val sync = live.syncDraftForCommit(
                expectedText = "Tiny!",
                expectedFormatting = fmt,
                expectedInlineStyleOps = emptyList(),
                expectedCaretIndex = 5,
            )
            assertTrue(sync is LivePdfGlyphSession.DraftSyncResult.Synced)
            assertEquals(revAfterLayout, (sync as LivePdfGlyphSession.DraftSyncResult.Synced).targetRevision)
            assertEquals("Clamped font size must not trigger redundant catchup layout", callsAfterLayout, styleCalls)
        } finally {
            live.close()
        }
    }

    @Test
    fun prepareCompiledCommitAwaitingPreview_abortsOnPreviewErrorCloseAndTimeout() = runBlocking {
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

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
            ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-$rev".toByteArray()

            override fun close() = Unit
        }
        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
            sourceFile = File.createTempFile("abort_", ".pdf").apply { deleteOnExit() },
        )
        val fmt = block.defaultFormatting()
        try {
            // 1. Timeout when preview never renders
            val timedOut = live.prepareCompiledCommitAwaitingPreview(
                expectedText = "Hello 1",
                expectedFormatting = fmt,
                expectedInlineStyleOps = emptyList(),
                expectedCaretIndex = 7,
                timeoutMs = 50L,
            )
            assertTrue(timedOut is LiveCommitAttempt.Blocked)
            assertEquals("The live preview is still updating", (timedOut as LiveCommitAttempt.Blocked).reason)

            // 2. Preview error aborts immediately
            val previewErrorFlow = MutableStateFlow<String?>(null)
            val errJob = launch(Dispatchers.Default) {
                delay(15L)
                previewErrorFlow.value = "Render pipeline failed"
            }
            val errored = live.prepareCompiledCommitAwaitingPreview(
                expectedText = "Hello 2",
                expectedFormatting = fmt,
                expectedInlineStyleOps = emptyList(),
                expectedCaretIndex = 7,
                previewErrorFlow = previewErrorFlow,
                timeoutMs = 2_000L,
            )
            errJob.join()
            assertTrue(errored is LiveCommitAttempt.Blocked)
            assertEquals("Render pipeline failed", (errored as LiveCommitAttempt.Blocked).reason)

            // 3. Closing session while awaiting aborts cleanly
            val closeJob = launch(Dispatchers.Default) {
                delay(15L)
                live.close()
            }
            val closed = live.prepareCompiledCommitAwaitingPreview(
                expectedText = "Hello 3",
                expectedFormatting = fmt,
                expectedInlineStyleOps = emptyList(),
                expectedCaretIndex = 7,
                timeoutMs = 2_000L,
            )
            closeJob.join()
            assertTrue(closed is LiveCommitAttempt.Blocked)
        } finally {
            live.close()
        }
    }

    @Test
    fun mixedStyleSelectionAndSyncDraftForCommit_neverMutateWithoutExplicitOps() = runBlocking {
        var setSelectionCalls = 0
        var applyInlineStyleCalls = 0
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

            override fun promoteNode(pageIndex: Int, nodeId: String) =
                SceneMutationResult(++rev, pageIndex, 0, null, false, false)

            override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?): SceneMutationResult {
                setSelectionCalls++
                return SceneMutationResult(++rev, pageIndex, 0, null, false, false)
            }

            override fun replaceText(
                pageIndex: Int, nodeId: String, newText: String, caretIndex: Int,
                selectionStart: Int?, selectionEnd: Int?, timestampMs: Long,
            ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun applyInlineStyle(
                pageIndex: Int, nodeId: String, startChar: Int, endChar: Int,
                bold: Boolean?, italic: Boolean?, underline: Boolean?, colorArgb: Int?,
                fontSizePt: Float?, timestampMs: Long, strikethrough: Boolean?, fontFamily: String?,
                highlightColorArgb: Int?, clearHighlight: Boolean, charSpacingPt: Float?, leadingPt: Float?,
            ): SceneMutationResult {
                applyInlineStyleCalls++
                return SceneMutationResult(++rev, pageIndex, 0, null, true, false)
            }

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

            override fun compileSave(mode: SaveMode): ByteArray = "%PDF-$rev".toByteArray()

            override fun close() = Unit
        }

        val sourceFile = File.createTempFile("live_readonly_sel_", ".pdf").apply {
            writeBytes("%PDF-1.4\n".toByteArray())
            deleteOnExit()
        }
        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Plain Bold Plain",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
            sourceFile = sourceFile,
        )
        try {
            // 1. Selecting a bold red word changes the displayed format readout, not native styles.
            live.layoutText(
                liveText = block.text,
                caretIndex = 10,
                selectionRange = 6..10,
                bold = true,
                colorOverride = 0xFFCC0000.toInt(),
                inlineStyleOps = emptyList(),
            )
            // 2. Collapsing the caret while readout retains the bold red style stays on setSelection.
            live.layoutText(
                liveText = block.text,
                caretIndex = 2,
                selectionRange = 2..2,
                bold = true,
                colorOverride = 0xFFCC0000.toInt(),
                inlineStyleOps = emptyList(),
            )
            assertEquals(2, setSelectionCalls)
            assertEquals(0, applyInlineStyleCalls)

            // 3. syncDraftForCommit via prepareCompiledCommitAwaitingPreview must not overwrite whole-block style.
            val subrangeReadout = TextFormattingState(
                fontSize = 11f,
                fontName = "Helvetica",
                color = 0xFFCC0000.toInt(),
                isBold = true,
                alignment = block.alignment,
            )
            runBlocking {
                live.prepareCompiledCommitAwaitingPreview(
                    expectedText = block.text,
                    expectedFormatting = subrangeReadout,
                    expectedInlineStyleOps = emptyList(),
                    expectedCaretIndex = 2,
                    timeoutMs = 50L,
                )
            }
            assertEquals(0, applyInlineStyleCalls)
        } finally {
            live.close()
        }
    }

    @Test
    fun compilePreparedCommit_usesCompileSaveDeltaAndCommitValidatesBaseStamp() {
        var compileSaveCalls = 0
        val compileDeltaModes = mutableListOf<SaveMode>()
        val deltaBytes = "\n%delta-update\n".toByteArray()
        val fakeSession = object : NativePdfSession {
            private var rev = 1L

            override fun pageCount(): Int = 1

            override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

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
            ) = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) =
                SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long) =
                NativeRedactionResult(SceneMutationResult(++rev, pageIndex, 0, null, true, false), 0)

            override fun compileSave(mode: SaveMode): ByteArray {
                compileSaveCalls++
                throw AssertionError("compilePreparedCommit must use compileSaveDelta, not compileSave")
            }

            override fun compileSaveDelta(mode: SaveMode): CompiledSavePayload {
                compileDeltaModes.add(mode)
                return CompiledSavePayload.IncrementalDelta(deltaBytes)
            }

            override fun close() = Unit
        }

        val baseBytes = "%PDF-1.4\n%base-content\n".toByteArray()
        val sourceFile = File.createTempFile("live_delta_commit_", ".pdf").apply {
            writeBytes(baseBytes)
            deleteOnExit()
        }
        val block = PdfTextBlock(
            id = "p0_text_1",
            pageIndex = 0,
            text = "Hello",
            x = 72f,
            y = 100f,
            width = 200f,
            height = 14f,
            fontSize = 11f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val live = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
            sourceFile = sourceFile,
        )
        val backend = RustPdfEditingBackend(
            sessionFactory = NativePdfSessionFactory { fakeSession },
        )
        try {
            live.layoutText("Hello Delta")
            live.markPreviewRendered(live.contentRevision.value)
            val attempt = live.compilePreparedCommit() as LiveCommitAttempt.Compiled
            assertEquals(0, compileSaveCalls)
            assertEquals(listOf(SaveMode.INCREMENTAL), compileDeltaModes)
            assertTrue(attempt.payload is CompiledSavePayload.IncrementalDelta)
            assertEquals(BaseRevisionFileStamp.capture(sourceFile), attempt.baseRevisionStamp)

            // NoChange payload returns TextEditOutcome.NoChange without modifying the file.
            val noChange = backend.commitCompiledTextRevision(
                sourceFile,
                CompiledSavePayload.NoChange,
                attempt.baseRevisionStamp,
            )
            assertTrue(noChange is TextEditOutcome.NoChange)
            assertArrayEquals(baseBytes, sourceFile.readBytes())

            // Valid incremental delta appends cleanly to the base file.
            val applied = backend.commitCompiledTextRevision(
                sourceFile,
                attempt.payload,
                attempt.baseRevisionStamp,
            )
            assertTrue(applied is TextEditOutcome.Applied)
            assertArrayEquals(baseBytes + deltaBytes, sourceFile.readBytes())

            // Re-committing with the stale stamp after the file changed must be rejected.
            val stale = backend.commitCompiledTextRevision(
                sourceFile,
                attempt.payload,
                attempt.baseRevisionStamp,
            )
            assertTrue("Stale stamp must fail closed", stale is TextEditOutcome.Failed)
            assertArrayEquals(baseBytes + deltaBytes, sourceFile.readBytes())
        } finally {
            live.close()
            backend.close()
        }
    }
}
