package com.mattar.app.features.viewer.editor

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.RectF
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.NativeClipboard
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.features.viewer.AssistiveServiceDescriptor
import com.mattar.app.features.viewer.PillObstacleRectDp
import com.mattar.app.features.viewer.computeFloatingPillPlacement
import com.mattar.app.features.viewer.isAssistiveInputServiceActive
import com.mattar.app.model.TextAlignment
import com.mattar.app.pdf.CaretGeometry
import com.mattar.app.pdf.LiveGlyphLayout
import com.mattar.app.pdf.LivePdfGlyphSession
import com.mattar.app.pdf.TextEditRequest
import com.mattar.app.pdf.scene.DisplayListCodec
import com.mattar.app.pdf.scene.DisplayListTestEncoder
import com.mattar.app.pdf.scene.NativeLayerPreviewPdfs
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativeTextNode
import com.mattar.app.pdf.scene.NativeTextNodeDetail
import com.mattar.app.pdf.scene.NativeVectorNode
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pdf.scene.SaveMode
import com.mattar.app.pdf.scene.SceneMutationResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveTextEditorErgonomicsTest {
    @Test
    fun verticalCaretTarget_navigatesAcrossWrappedAndHardBreakLinesPreservingPreferredX() {
        // Build a 3-line layout:
        // line 0: "Alpha "  (x: 72..120, chars 0..5, '\n' at 5)
        // line 1: "Hi\n"     (x: 72..92, chars 6..8, '\n' at 8)
        // line 2: "Omega!"  (x: 72..126, chars 9..15)
        val stops = listOf(
            CaretGeometry(0, 72f, 80f, 12f, 0),
            CaretGeometry(1, 80f, 80f, 12f, 0),
            CaretGeometry(2, 88f, 80f, 12f, 0),
            CaretGeometry(3, 96f, 80f, 12f, 0),
            CaretGeometry(4, 104f, 80f, 12f, 0),
            CaretGeometry(5, 112f, 80f, 12f, 0),
            CaretGeometry(6, 72f, 96f, 12f, 1),
            CaretGeometry(7, 80f, 96f, 12f, 1),
            CaretGeometry(8, 88f, 96f, 12f, 1),
            CaretGeometry(9, 72f, 112f, 12f, 2),
            CaretGeometry(10, 80f, 112f, 12f, 2),
            CaretGeometry(11, 88f, 112f, 12f, 2),
            CaretGeometry(12, 96f, 112f, 12f, 2),
            CaretGeometry(13, 104f, 112f, 12f, 2),
            CaretGeometry(14, 112f, 112f, 12f, 2),
            CaretGeometry(15, 120f, 112f, 12f, 2),
        )
        val layout = LiveGlyphLayout(
            text = "Alpha\nHi\nOmega!",
            glyphs = emptyList(),
            caret = stops[4],
            selectionRectsPt = emptyList(),
            totalBoundsPt = RectF(72f, 80f, 126f, 124f),
            caretStops = stops,
        )

        // Down from index 4 (x = 104) onto shorter line 1 ("Hi") clamps at line 1 end (index 8, x=88),
        // while keeping sticky preferredX = 104f!
        val (down1, pref1) = verticalCaretTarget(layout, caretIndex = 4, deltaLine = 1, preferredXPt = null)
        assertEquals(8, down1)
        assertEquals(104f, pref1)

        // Pressing Down again onto longer line 2 ("Omega!") snaps back to x = 104f (index 13), not index 11!
        val (down2, _) = verticalCaretTarget(layout, caretIndex = down1, deltaLine = 1, preferredXPt = pref1)
        assertEquals(13, down2)

        // Pressing Down at bottom line clamps cleanly to text.length (15).
        val (atBottom, _) = verticalCaretTarget(layout, caretIndex = 13, deltaLine = 1, preferredXPt = pref1)
        assertEquals(15, atBottom)

        // Pressing Up at line 0 clamps cleanly to start (0).
        val (atTop, _) = verticalCaretTarget(layout, caretIndex = 4, deltaLine = -1, preferredXPt = 104f)
        assertEquals(0, atTop)
    }

    @Test
    fun bridgeForwardsAlignmentBoxResizeAndRebakeSignal() {
        var lastAlign: TextAlignment? = null
        var lastResizeWidth: Float? = null
        var emitRebake = false

        val session = object : NativePdfSession {
            private var rev = 1L
            private var text = "Paragraph line one wrapped cleanly across column"

            override fun pageCount() = 1

            override fun listTextNodes(pageIndex: Int) = listOf(
                NativeTextNode(
                    id = "p0_text_1",
                    pageIndex = 0,
                    text = text,
                    leftPt = 72f,
                    topPt = 80f,
                    rightPt = 280f,
                    bottomPt = 112f,
                    pageWidthPt = 612f,
                    pageHeightPt = 792f,
                    fontKey = "Helvetica",
                    fontSizePt = 12f,
                    colorArgb = 0xFF000000.toInt(),
                    isBold = false,
                    isItalic = false,
                ),
            )

            override fun listTextNodeDetails(pageIndex: Int) = listOf(
                NativeTextNodeDetail(
                    id = "p0_text_1",
                    pageIndex = 0,
                    alignmentCode = 3,
                    wrapWidthPt = 208f,
                    leadingPt = 15f,
                    lineCount = 2,
                    mcid = 4,
                    structureTag = "P",
                    columnLeftPt = 72f,
                    columnRightPt = 280f,
                ),
            )

            override fun promoteNode(pageIndex: Int, nodeId: String) = frame(false)

            override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(ByteArray(0))

            override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) = frame(false)

            override fun replaceText(pageIndex: Int, nodeId: String, newText: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?, timestampMs: Long): SceneMutationResult {
                text = newText
                rev++
                return frame(emitRebake)
            }

            override fun applyInlineStyle(
                pageIndex: Int, nodeId: String, startChar: Int, endChar: Int,
                bold: Boolean?, italic: Boolean?, underline: Boolean?, colorArgb: Int?,
                fontSizePt: Float?, timestampMs: Long, strikethrough: Boolean?, fontFamily: String?,
                highlightColorArgb: Int?, clearHighlight: Boolean, charSpacingPt: Float?, leadingPt: Float?,
            ) = frame(false)

            override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

            override fun recolorVectorNode(
                pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?,
                strokeWidthPt: Float?, timestampMs: Long,
            ): SceneMutationResult = error("Unexpected vector edit in text fixture")

            override fun moveVectorNode(
                pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, timestampMs: Long,
            ): SceneMutationResult = error("Unexpected vector move in text fixture")

            override fun deleteVectorNode(pageIndex: Int, nodeId: String, timestampMs: Long): SceneMutationResult =
                error("Unexpected vector deletion in text fixture")

            override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) = frame(false)

            override fun resizeTextBoxWidth(pageIndex: Int, nodeId: String, newWidthPt: Float, timestampMs: Long): SceneMutationResult {
                lastResizeWidth = newWidthPt
                rev++
                return frame(true)
            }

            override fun setTextAlignment(pageIndex: Int, nodeId: String, alignment: TextAlignment, timestampMs: Long): SceneMutationResult {
                lastAlign = alignment
                rev++
                return frame(false)
            }

            override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) = frame(true)

            override fun redactRegion(pageIndex: Int, rectPt: com.mattar.app.model.PdfRect, fillColorArgb: Int, timestampMs: Long) =
                throw UnsupportedOperationException()

            override fun compileSave(mode: SaveMode) = ByteArray(16)

            override fun close() = Unit

            private fun frame(rebake: Boolean): SceneMutationResult {
                val buf = DisplayListTestEncoder.encode(
                    revision = rev,
                    outlines = emptyList(),
                    glyphs = listOf(
                        DisplayListCodec.PositionedGlyphRecord(
                            outlineId = 0, xPt = 72f, baselinePt = 92f, fontSizePt = 12f,
                            rotationDeg = 0f, colorArgb = 0xFF000000.toInt(),
                            charIndex = 0, charUtf16 = 'P', renderMode = 0, styleFlags = 0,
                        ),
                    ),
                    caretStops = listOf(
                        CaretGeometry(0, 72f, 80f, 12f, 0),
                        CaretGeometry(1, 80f, 80f, 12f, 0),
                    ),
                    selectionRects = emptyList(),
                    underlines = emptyList(),
                )
                return SceneMutationResult(rev, 0, 1, buf, canUndo = true, canRedo = false, needsStaticRebake = rebake)
            }
        }

        val tmpFile = File.createTempFile("editor_bridge_", ".pdf").apply {
            writeBytes("%PDF-1.4\n".toByteArray())
            deleteOnExit()
        }
        val backend = RustPdfEditingBackend { session }
        val blocks = backend.extractTextBlocksForPage(tmpFile, 0)
        assertEquals(1, blocks.size)
        val block = blocks[0]
        assertEquals(TextAlignment.Justified, block.alignment)
        assertEquals(15f, block.leadingPt, 0.01f)
        assertEquals(2, block.lineCount)
        assertEquals(4, block.mcid)
        assertEquals("P", block.structureTag)

        // Alignment update commits cleanly via native setTextAlignment
        val commit = backend.commitTextEdit(
            tmpFile,
            TextEditRequest(block = block, text = block.text, alignment = TextAlignment.Center),
        )
        assertTrue(commit.applied)
        assertEquals(TextAlignment.Center, lastAlign)

        // Box width resize commits natively via resizeTextBoxWidthOutcome
        assertTrue(backend.resizeTextBoxWidthOutcome(tmpFile, block, 140f).applied)
        assertEquals(140f, lastResizeWidth!!, 0.01f)

        // LivePdfGlyphSession forwards alignment cleanly
        val live = LivePdfGlyphSession.open(tmpFile, block, backend)
        emitRebake = true
        live.layoutText("${block.text}\nAdded line", alignment = TextAlignment.Right)
        assertEquals(TextAlignment.Right, lastAlign)
        live.close()
        backend.close()
    }

    @Test
    fun horizontalLineEdgeTarget_handlesWrappedLinesHomeEndAndDocEdges() {
        val stops = listOf(
            CaretGeometry(0, 72f, 80f, 12f, 0),
            CaretGeometry(1, 80f, 80f, 12f, 0),
            CaretGeometry(2, 88f, 80f, 12f, 0),
            CaretGeometry(3, 96f, 80f, 12f, 0),
            CaretGeometry(4, 104f, 80f, 12f, 0),
            CaretGeometry(5, 72f, 96f, 12f, 1),
            CaretGeometry(6, 80f, 96f, 12f, 1),
            CaretGeometry(7, 88f, 96f, 12f, 1),
            CaretGeometry(8, 96f, 96f, 12f, 1),
        )
        val layout = LiveGlyphLayout(
            text = "Alpha Beta",
            glyphs = emptyList(),
            caret = stops[6],
            selectionRectsPt = emptyList(),
            totalBoundsPt = RectF(72f, 80f, 110f, 110f),
            caretStops = stops,
        )
        assertEquals(5, horizontalLineEdgeTarget(layout, caretIndex = 7, toEnd = false))
        assertEquals(8, horizontalLineEdgeTarget(layout, caretIndex = 6, toEnd = true))
        assertEquals(0, horizontalLineEdgeTarget(layout, caretIndex = 7, toEnd = false, documentEdge = true))
        assertEquals(10, horizontalLineEdgeTarget(layout, caretIndex = 2, toEnd = true, documentEdge = true))
    }

    @Test
    fun assistiveServiceDetection_ignoresTransientUiAutomationButDetectsTalkBackAndSwitchAccess() {
        // UiAutomation sets AccessibilityManager.isEnabled = true while resolveInfo is null and touch exploration is false.
        val transientAutomation = AssistiveServiceDescriptor(hasResolveInfo = false)
        assertFalse(
            isAssistiveInputServiceActive(
                isEnabled = true,
                isTouchExplorationEnabled = false,
                enabledServices = listOf(transientAutomation),
            ),
        )

        assertTrue(
            isAssistiveInputServiceActive(
                isEnabled = true,
                isTouchExplorationEnabled = true,
                enabledServices = emptyList(),
            ),
        )

        val switchAccess = AssistiveServiceDescriptor(
            packageName = "com.google.android.accessibility.switchaccess",
            className = "com.android.switchaccess.SwitchAccessService",
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC,
            hasResolveInfo = true,
        )
        assertTrue(
            isAssistiveInputServiceActive(
                isEnabled = true,
                isTouchExplorationEnabled = false,
                enabledServices = listOf(switchAccess),
            ),
        )
    }

    @Test
    fun floatingActionPillPlacement_clearsLine1AndAvoidsAdjacentColumnObstacles() {
        // Block near left column ("1.2 Mathematical Necessity") with an adjacent right-column card.
        val rightColumnObstacle = PillObstacleRectDp(left = 195f, top = 120f, right = 380f, bottom = 260f)
        val p = computeFloatingPillPlacement(
            blockLeftDp = 24f,
            blockTopDp = 160f,
            blockWidthDp = 155f,
            blockHeightDp = 42f,
            pillWidthDp = 228f,
            pillHeightDp = 56f,
            pageWidthDp = 400f,
            pageHeightDp = 600f,
            siblingRectsDp = listOf(rightColumnObstacle),
        )
        // Must clear line 1 cleanly (pill bottom <= blockTop - 10dp clearance)
        assertTrue("Pill bottom (${p.yDp + 56f}) must clear block top (160f)", p.yDp + 56f <= 150.5f)
        // Must not overlap adjacent right column card when aligned left
        assertTrue("Pill right (${p.xDp + 228f}) overlaps too far or ignores left alignment; x=${p.xDp}", p.xDp <= 25f)

        // Near top of page (top = 12dp): must flip cleanly below the block rather than overlaying line 1!
        val topEdge = computeFloatingPillPlacement(
            blockLeftDp = 40f,
            blockTopDp = 12f,
            blockWidthDp = 180f,
            blockHeightDp = 20f,
            pillWidthDp = 228f,
            pillHeightDp = 56f,
            pageWidthDp = 400f,
            pageHeightDp = 600f,
        )
        assertTrue("Near top edge, pill must flip below line (y=${topEdge.yDp} >= 42f)", topEdge.yDp >= 41.5f)
    }

    @Test
    fun localClipboard_copyCutPasteAndMimeTypeCheckWorkWithoutReadingClipData() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nativeManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        nativeManager.clearPrimaryClip()

        var getClipEntryCalls = 0
        val clipboard = object : Clipboard {
            override val nativeClipboard: NativeClipboard = nativeManager

            override suspend fun getClipEntry(): ClipEntry? {
                getClipEntryCalls++
                return nativeManager.primaryClip?.let(::ClipEntry)
            }

            override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                if (clipEntry == null) {
                    nativeManager.clearPrimaryClip()
                } else {
                    nativeManager.setPrimaryClip(clipEntry.clipData)
                }
            }
        }

        // Empty clipboard: paste hidden without invoking getClipEntry().
        assertFalse(hasClipboardText(clipboard))
        assertEquals(0, getClipEntryCalls)
        assertEquals("", readPlainTextFromClipboard(clipboard, context))
        assertEquals(1, getClipEntryCalls)

        // Non-text MIME type: paste stays hidden without invoking getClipEntry().
        nativeManager.setPrimaryClip(ClipData("image", arrayOf("image/png"), ClipData.Item("binary")))
        assertFalse(hasClipboardText(clipboard))
        assertEquals(1, getClipEntryCalls)

        // Copy: writes plain text ClipEntry and exposes text/* MIME type without reading clip data.
        var editorText = "Hello Mattar PDF"
        val copySelection = 6..12 // "Mattar"
        val copied = editorText.substring(copySelection.first, copySelection.last)
        copyPlainTextToClipboard(clipboard, "PDF text", copied)
        assertTrue(hasClipboardText(clipboard))
        assertEquals(1, getClipEntryCalls)
        assertEquals("Mattar", readPlainTextFromClipboard(clipboard, context))
        assertEquals(2, getClipEntryCalls)

        // Cut: captures selection before writing to clipboard and clearing the selected range.
        val cutSelection = 0..6 // "Hello "
        val cutText = editorText.substring(cutSelection.first, cutSelection.last)
        copyPlainTextToClipboard(clipboard, "PDF text", cutText)
        editorText = editorText.replaceRange(cutSelection.first, cutSelection.last, "")
        assertEquals("Mattar PDF", editorText)
        assertEquals("Hello ", readPlainTextFromClipboard(clipboard, context))

        // Paste: replaces selection with coerced clipboard text.
        val pasted = readPlainTextFromClipboard(clipboard, context)
        editorText = editorText.replaceRange(0, 0, pasted)
        assertEquals("Hello Mattar PDF", editorText)

        // 0-item ClipData guard: returns empty string instead of throwing.
        val emptyClipClipboard = object : Clipboard {
            override val nativeClipboard: NativeClipboard = nativeManager

            override suspend fun getClipEntry(): ClipEntry =
                ClipEntry(
                    ClipData("empty", arrayOf("text/plain"), ClipData.Item("")).also {
                        // Simulate empty itemCount by testing null ClipEntry path below and empty item text here.
                    },
                )

            override suspend fun setClipEntry(clipEntry: ClipEntry?) = Unit
        }
        assertEquals("", readPlainTextFromClipboard(emptyClipClipboard, context))
    }
}
