package com.mattar.app.pdf

import com.mattar.app.model.PdfRect
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.pdf.scene.DirtyMask
import com.mattar.app.pdf.scene.NativeLayerPreviewPdfs
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativeRedactionResult
import com.mattar.app.pdf.scene.NativeTextNode
import com.mattar.app.pdf.scene.NativeVectorNode
import com.mattar.app.pdf.scene.SaveMode
import com.mattar.app.pdf.scene.SceneMutationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LivePdfGlyphSessionCollisionTest {
    @Test
    fun selectionOnlyRelayout_preservesExistingCollisionWarningUntilCleared() {
        var obstructed: String? = null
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
            ): SceneMutationResult = SceneMutationResult(
                revision = ++rev,
                pageIndex = pageIndex,
                dirtyMask = 0,
                displayList = null,
                canUndo = false,
                canRedo = false,
            )

            override fun replaceText(
                pageIndex: Int,
                nodeId: String,
                newText: String,
                caretIndex: Int,
                selectionStart: Int?,
                selectionEnd: Int?,
                timestampMs: Long,
            ): SceneMutationResult {
                val collides = newText.contains('\n')
                obstructed = if (collides) "Downward expansion overlaps stationary content below" else null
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

            override fun moveVectorNode(
                pageIndex: Int,
                nodeId: String,
                dxPt: Float,
                dyPt: Float,
                timestampMs: Long,
            ): SceneMutationResult = SceneMutationResult(++rev, pageIndex, 0, null, true, false)

            override fun deleteVectorNode(
                pageIndex: Int,
                nodeId: String,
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

            override fun compileSave(mode: SaveMode): ByteArray = ByteArray(0)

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
        val liveSession = LivePdfGlyphSession(
            block = block,
            renderCopyPageIndex = 0,
            nativeSession = fakeSession,
            nativeNodeId = block.id,
            ownsNativeSession = true,
        )
        try {
            liveSession.layoutText("Hello\nObstructed")
            assertEquals(
                "Downward expansion overlaps stationary content below",
                liveSession.flowCollisionWarning.value,
            )

            // Re-running layout with unchanged text/style hits setSelection (DirtyMask.SELECTION only)
            // and must not wipe the active collision warning.
            liveSession.layoutText("Hello\nObstructed", caretIndex = 5)
            assertEquals(
                "Downward expansion overlaps stationary content below",
                liveSession.flowCollisionWarning.value,
            )

            // Shortening the draft cleanly clears the collision warning.
            liveSession.layoutText("Hello")
            assertNull(liveSession.flowCollisionWarning.value)
        } finally {
            liveSession.close()
        }
    }
}
