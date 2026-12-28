package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfPageInfo
import com.mattar.app.model.PdfRect
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.TextAlignment
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.PdfNativeBackend
import com.mattar.app.pdf.PdfNativeDocument
import com.mattar.app.pdf.scene.NativeLayerPreviewPdfs
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.NativeRedactionResult
import com.mattar.app.pdf.scene.NativeTextNode
import com.mattar.app.pdf.scene.NativeVectorNode
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pdf.scene.SaveMode
import com.mattar.app.pdf.scene.SceneMutationResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Find-and-replace must change only the characters. Every decoration on the block has to be
 * carried into the request, otherwise the engine sees the defaults as explicit removals.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppViewModelReplaceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val decorated = PdfTextBlock(
        id = "p0_text_1",
        pageIndex = 2,
        text = "Hello World",
        x = 40f,
        y = 60f,
        width = 200f,
        height = 20f,
        fontSize = 12f,
        fontName = "Helvetica-BoldOblique",
        lineCount = 1,
        colorArgb = 0xFF112233.toInt(),
        alignment = TextAlignment.Center,
        isUnderline = true,
        isStrikethrough = true,
        highlightColorArgb = 0xFFFFFF00.toInt(),
    )

    @Test
    fun replacementRequestPreservesAllDecorations() {
        val request = replacementTextEditRequest(decorated, "Hello Mattar")

        assertEquals("Hello Mattar", request.text)
        assertEquals(decorated, request.block)
        assertEquals(1f, request.fontScale, 0.0001f)
        assertEquals(decorated.colorArgb, request.color)
        assertEquals(TextAlignment.Center, request.alignment)
        assertTrue(request.bold)
        assertTrue(request.italic)
        assertTrue(request.underline)
        assertTrue(request.strikethrough)
        assertEquals(decorated.highlightColorArgb, request.highlightColor)
        assertFalse(request.clearHighlight)
        assertNull(request.fontName)
    }

    @Test
    fun replacementRequestKeepsPlainBlockPlain() {
        val plain = decorated.copy(
            fontName = "Helvetica",
            colorArgb = 0xFF000000.toInt(),
            alignment = TextAlignment.Left,
            isUnderline = false,
            isStrikethrough = false,
            highlightColorArgb = null,
        )
        val request = replacementTextEditRequest(plain, "Changed")

        assertFalse(request.bold)
        assertFalse(request.italic)
        assertFalse(request.underline)
        assertFalse(request.strikethrough)
        assertNull(request.highlightColor)
    }

    @Test
    fun replaceTextInDocument_batchesInSingleSessionAndCountsOnlyAppliedOccurrences() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        PDFBoxResourceLoader.init(app)
        val pdfFile = tempFolder.newFile("replace_batch.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.addPage(PDPage(PDRectangle.A4))
            doc.save(pdfFile)
        }
        val validPdfBytes = pdfFile.readBytes()

        val nodes = mutableMapOf(
            "p0_b0" to NativeTextNode(
                id = "p0_b0",
                pageIndex = 0,
                text = "foo and foo",
                leftPt = 72f,
                topPt = 72f,
                rightPt = 220f,
                bottomPt = 90f,
                pageWidthPt = 595f,
                pageHeightPt = 842f,
                fontKey = "Helvetica",
                fontFamily = "Helvetica",
                fontSizePt = 12f,
                colorArgb = 0xFF000000.toInt(),
                isBold = false,
                isItalic = false,
            ),
            "p0_b1" to NativeTextNode(
                id = "p0_b1",
                pageIndex = 0,
                text = "foo colliding block",
                leftPt = 72f,
                topPt = 110f,
                rightPt = 220f,
                bottomPt = 128f,
                pageWidthPt = 595f,
                pageHeightPt = 842f,
                fontKey = "Helvetica",
                fontFamily = "Helvetica",
                fontSizePt = 12f,
                colorArgb = 0xFF000000.toInt(),
                isBold = false,
                isItalic = false,
            ),
            "p1_b0" to NativeTextNode(
                id = "p1_b0",
                pageIndex = 1,
                text = "foo on page two",
                leftPt = 72f,
                topPt = 72f,
                rightPt = 220f,
                bottomPt = 90f,
                pageWidthPt = 595f,
                pageHeightPt = 842f,
                fontKey = "Helvetica",
                fontFamily = "Helvetica",
                fontSizePt = 12f,
                colorArgb = 0xFF000000.toInt(),
                isBold = false,
                isItalic = false,
            ),
        )

        val openCount = AtomicInteger(0)
        val compileSaveCount = AtomicInteger(0)
        val undoCount = AtomicInteger(0)
        val listNodesCount = AtomicInteger(0)

        val fakeRustBackend = RustPdfEditingBackend(
            NativePdfSessionFactory {
                openCount.incrementAndGet()
                val history = ArrayDeque<Map<String, NativeTextNode>>()
                object : NativePdfSession {
                    override fun pageCount(): Int = 2

                    override fun listTextNodes(pageIndex: Int): List<NativeTextNode> {
                        listNodesCount.incrementAndGet()
                        return nodes.values.filter { it.pageIndex == pageIndex }
                    }

                    override fun promoteNode(pageIndex: Int, nodeId: String) =
                        SceneMutationResult(1L, pageIndex, 0, null, false, false, false)

                    override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(validPdfBytes, null)

                    override fun setSelection(
                        pageIndex: Int,
                        nodeId: String,
                        caretIndex: Int,
                        selectionStart: Int?,
                        selectionEnd: Int?,
                    ) = SceneMutationResult(1L, pageIndex, 0, null, false, false, false)

                    override fun replaceText(
                        pageIndex: Int,
                        nodeId: String,
                        newText: String,
                        caretIndex: Int,
                        selectionStart: Int?,
                        selectionEnd: Int?,
                        timestampMs: Long,
                    ): SceneMutationResult {
                        history.addLast(nodes.mapValues { it.value.copy() })
                        nodes[nodeId] = nodes.getValue(nodeId).copy(text = newText)
                        return SceneMutationResult(1L, pageIndex, 0, null, true, false, true)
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
                    ) = SceneMutationResult(1L, pageIndex, 0, null, true, false, false)

                    override fun checkTextCollision(pageIndex: Int, nodeId: String): String? =
                        if (nodeId == "p0_b1") "Overlaps next line" else null

                    override fun undo(): SceneMutationResult? {
                        undoCount.incrementAndGet()
                        val prev = history.removeLastOrNull() ?: return null
                        nodes.clear()
                        nodes.putAll(prev)
                        return SceneMutationResult(1L, 0, 0, null, history.isNotEmpty(), true, true)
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
                        compileSaveCount.incrementAndGet()
                        return validPdfBytes
                    }

                    override fun close() = Unit
                }
            },
        )

        val viewModel = AppViewModel(app)
        viewModel.rustBackendOverride = fakeRustBackend
        val fakeNativeBackend = object : PdfNativeBackend {
            override fun openDocument(file: File): PdfNativeDocument = object : PdfNativeDocument {
                override fun getPageCount(): Int = 2

                override fun readPageInfo(index: Int): PdfPageInfo = PdfPageInfo(index, 595f, 842f)

                override fun renderPageBitmap(
                    index: Int,
                    bitmap: Bitmap,
                    renderWidth: Int,
                    renderHeight: Int,
                    renderAnnot: Boolean,
                    backgroundColor: Int,
                ) {
                    bitmap.eraseColor(Color.WHITE)
                }

                override fun close() = Unit
            }

            override fun openMemoryDocument(pdfBytes: ByteArray): PdfNativeDocument =
                throw UnsupportedOperationException("Not used")
        }
        viewModel.editorSessionFactory = { file ->
            PdfDocumentSession(file = file, backend = fakeNativeBackend, textBackend = fakeRustBackend)
        }

        val now = System.currentTimeMillis()
        val doc = PdfDocument(
            id = "doc_replace_batch",
            name = "replace_batch.pdf",
            filePath = pdfFile.absolutePath,
            pageCount = 2,
            sizeBytes = pdfFile.length(),
            addedAt = now,
            modifiedAt = now,
        )
        viewModel.openEditor(doc)
        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline) {
            val s = viewModel.editor.value
            if (!s.isLoading && s.session != null && s.textBlocks.size == 3) break
            Thread.sleep(20)
        }
        assertEquals(3, viewModel.editor.value.textBlocks.size)

        // Reset counters before invoking Replace All
        openCount.set(0)
        compileSaveCount.set(0)
        undoCount.set(0)
        listNodesCount.set(0)
        fakeRustBackend.resetSession()

        val replaced = runBlocking {
            viewModel.replaceTextInDocument(findQuery = "foo", replaceWith = "bar", matchCase = true)
        }

        // p0_b0 had 2 matches (applied), p0_b1 had 1 match (rejected + rolled back), p1_b0 had 1 match (applied)
        assertEquals("Only applied blocks' occurrences should be counted", 3, replaced)
        assertEquals("Replace All must compileSave exactly once", 1, compileSaveCount.get())
        assertEquals("Colliding block must be rolled back once via undo()", 1, undoCount.get())
        assertEquals("bar and bar", nodes.getValue("p0_b0").text)
        assertEquals("foo colliding block", nodes.getValue("p0_b1").text)
        assertEquals("bar on page two", nodes.getValue("p1_b0").text)
        assertTrue("Replace All must be undoable as a single command", viewModel.editor.value.canUndo)
    }
}
