package com.mattar.app.pdf.scene

import android.graphics.RectF
import com.mattar.app.data.replaceFileAtomically
import com.mattar.app.model.PdfRect
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextLine
import com.mattar.app.model.PdfTextRun
import com.mattar.app.model.PdfTextStyle
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.resolvedBold
import com.mattar.app.model.resolvedItalic
import com.mattar.app.model.scalarToUtf16Index
import com.mattar.app.model.unsupportedScriptIn
import com.mattar.app.model.utf16StyleRangeToScalars
import com.mattar.app.model.utf16ToScalarIndex
import com.mattar.app.pdf.AddTextRequest
import com.mattar.app.pdf.InlineStyleOp
import com.mattar.app.pdf.TextEditOutcome
import com.mattar.app.pdf.TextEditRequest
import uniffi.mattar_ffi.FfiAddTextRequest
import uniffi.mattar_ffi.FfiCompiledSave
import uniffi.mattar_ffi.FfiMutationFrame
import uniffi.mattar_ffi.FfiPdfException
import uniffi.mattar_ffi.FfiSaveMode
import uniffi.mattar_ffi.FfiTextBlock
import uniffi.mattar_ffi.FfiTextLineSummary
import uniffi.mattar_ffi.FfiTextNode
import uniffi.mattar_ffi.FfiTextNodeDetail
import uniffi.mattar_ffi.FfiTextRunSummary
import uniffi.mattar_ffi.FfiVectorNode
import uniffi.mattar_ffi.MattarDocumentHandle
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.locks.ReentrantLock
import com.mattar.app.model.TextAlignment as ModelTextAlignment

/**
 * Extracted text node metadata mirrored from `mattar-core`'s `FfiTextNode` so the viewer
 * and the Rust engine share exact `node_id` values.
 */
data class NativeTextNode(
    val id: String,
    val pageIndex: Int,
    val text: String,
    val leftPt: Float,
    val topPt: Float,
    val rightPt: Float,
    val bottomPt: Float,
    val pageWidthPt: Float,
    val pageHeightPt: Float,
    val fontKey: String,
    /** User-facing font family with subset prefix stripped (falls back to [fontKey]). */
    val fontFamily: String = "",
    val fontSizePt: Float,
    val colorArgb: Int,
    val isBold: Boolean,
    val isItalic: Boolean,
    val isUnderline: Boolean = false,
    val isStrikethrough: Boolean = false,
    val highlightColorArgb: Int? = null,
    val charSpacingPt: Float = 0f,
    val leadingPt: Float = 0f,
)

/**
 * Lightweight file identity captured when an isolated live text editing session opens,
 * used to detect concurrent external file modifications without reading the full PDF.
 */
data class BaseRevisionFileStamp(
    val canonicalPath: String,
    val lengthBytes: Long,
    val lastModifiedMs: Long,
) {
    fun matches(file: File): Boolean {
        if (!file.exists()) return false
        val currentPath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return currentPath == canonicalPath &&
            file.length() == lengthBytes &&
            file.lastModified() == lastModifiedMs
    }

    companion object {
        fun capture(file: File): BaseRevisionFileStamp = BaseRevisionFileStamp(
            canonicalPath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath),
            lengthBytes = file.length(),
            lastModifiedMs = file.lastModified(),
        )
    }
}

/**
 * Per-line geometry mirrored from `mattar-core`'s `FfiTextLineSummary`.
 */
data class NativeTextLineSummary(
    val lineIndex: Int,
    val text: String,
    val leftPt: Float,
    val topPt: Float,
    val rightPt: Float,
    val bottomPt: Float,
    val baselinePt: Float,
    val charBounds: List<PdfRect> = emptyList(),
)

/**
 * Ordered per-run character range (Unicode scalar offsets) and style attributes mirrored from
 * `mattar-core`'s `FfiTextRunSummary`.
 */
data class NativeTextRunSummary(
    val startChar: Int,
    val endChar: Int,
    val fontKey: String,
    val fontFamily: String = "",
    val fontSizePt: Float,
    val colorArgb: Int,
    val isBold: Boolean,
    val isItalic: Boolean,
    val isUnderline: Boolean = false,
    val isStrikethrough: Boolean = false,
    val highlightColorArgb: Int? = null,
    val charSpacingPt: Float = 0f,
)

/**
 * Reconstructed paragraph and column box metadata from `mattar-core`.
 */
data class NativeTextNodeDetail(
    val id: String,
    val pageIndex: Int,
    val alignmentCode: Int,
    val wrapWidthPt: Float,
    val leadingPt: Float,
    val lineCount: Int,
    val mcid: Int? = null,
    val structureTag: String? = null,
    val columnLeftPt: Float = 0f,
    val columnRightPt: Float = 0f,
    val rotationDeg: Float = 0f,
    val isReadOnly: Boolean = false,
    val readOnlyReason: String? = null,
    val highlightColorArgb: Int? = null,
    val isUnderline: Boolean = false,
    val isStrikethrough: Boolean = false,
    val charSpacingPt: Float = 0f,
    val lines: List<NativeTextLineSummary> = emptyList(),
    val runs: List<NativeTextRunSummary> = emptyList(),
)

/**
 * Combined text node summary and detail record returned by single-pass `mattar-core` extraction.
 */
data class NativeTextBlock(
    val node: NativeTextNode,
    val detail: NativeTextNodeDetail? = null,
)

/**
 * Result of session-isolated full-document text block extraction, returning both total page count
 * and extracted blocks from one isolated session.
 */
data class ExtractedDocumentTextBlocks(
    val pageCount: Int,
    val blocks: List<PdfTextBlock>,
)

/**
 * Result of adding a standalone text node in `mattar-core`.
 */
data class NativeAddedTextResult(
    val nodeId: String,
    val mutation: SceneMutationResult,
)

/**
 * Per-vector node metadata mirrored from `mattar-core`'s `FfiVectorNode`.
 */
data class NativeVectorNode(
    val id: String,
    val pageIndex: Int,
    val leftPt: Float,
    val topPt: Float,
    val rightPt: Float,
    val bottomPt: Float,
    val fillColorArgb: Int?,
    val strokeColorArgb: Int?,
    val strokeWidthPt: Float,
)

/**
 * 1-page underlay and optional transparent overlay PDF byte arrays returned by `mattar-core`.
 */
data class NativeLayerPreviewPdfs(
    val underlayPdf: ByteArray,
    val overlayPdf: ByteArray? = null,
)

/**
 * Revision-keyed compiled PDF payload returned by `mattar-core`'s `compile_preview_page`.
 */
data class NativePagePreview(
    val revision: Long,
    val pageIndex: Int,
    val pdfBytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NativePagePreview) return false
        return revision == other.revision &&
            pageIndex == other.pageIndex &&
            pdfBytes.contentEquals(other.pdfBytes)
    }

    override fun hashCode(): Int {
        var result = revision.hashCode()
        result = 31 * result + pageIndex
        result = 31 * result + pdfBytes.contentHashCode()
        return result
    }
}

/**
 * Result of true content redaction in `mattar-core`.
 */
data class NativeRedactionResult(
    val mutation: SceneMutationResult,
    val strippedNodeCount: Int,
)

/**
 * Compiled save payload returned by `mattar-core`'s `compile_save_delta`.
 * Avoids copying the full original PDF bytes across FFI on incremental saves.
 */
sealed class CompiledSavePayload {
    data object NoChange : CompiledSavePayload()

    class IncrementalDelta(
        val deltaBytes: ByteArray,
    ) : CompiledSavePayload()

    class FullDocument(
        val pdfBytes: ByteArray,
    ) : CompiledSavePayload()
}

/**
 * Kotlin contract matching `mattar-ffi-uniffi`'s `MattarDocumentHandle` object.
 * Decouples Android code from generated UniFFI bindings so JVM-only unit tests compile cleanly
 * while native NDK builds plug directly into `libmattar_ffi.so`.
 */
interface NativePdfSession : Closeable {
    fun pageCount(): Int

    fun listTextNodes(pageIndex: Int): List<NativeTextNode>

    fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult

    fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs

    fun setSelection(
        pageIndex: Int,
        nodeId: String,
        caretIndex: Int,
        selectionStart: Int? = null,
        selectionEnd: Int? = null,
    ): SceneMutationResult

    fun replaceText(
        pageIndex: Int,
        nodeId: String,
        newText: String,
        caretIndex: Int,
        selectionStart: Int? = null,
        selectionEnd: Int? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ): SceneMutationResult

    fun applyInlineStyle(
        pageIndex: Int,
        nodeId: String,
        startChar: Int,
        endChar: Int,
        bold: Boolean? = null,
        italic: Boolean? = null,
        underline: Boolean? = null,
        colorArgb: Int? = null,
        fontSizePt: Float? = null,
        timestampMs: Long = System.currentTimeMillis(),
        strikethrough: Boolean? = null,
        fontFamily: String? = null,
        highlightColorArgb: Int? = null,
        clearHighlight: Boolean = false,
        charSpacingPt: Float? = null,
        leadingPt: Float? = null,
    ): SceneMutationResult

    fun addTextNode(
        request: AddTextRequest,
        timestampMs: Long = System.currentTimeMillis(),
    ): NativeAddedTextResult = throw UnsupportedOperationException("addTextNode requires native Rust session")

    fun listTextNodesReadingOrder(pageIndex: Int): List<NativeTextNode> = listTextNodes(pageIndex)

    fun extractPageText(pageIndex: Int): String =
        listTextNodesReadingOrder(pageIndex).mapNotNull { it.text.trim().takeIf(String::isNotEmpty) }.joinToString("\n")

    fun extractAllText(): List<String> = (0 until pageCount()).map { extractPageText(it) }

    fun transformNode(
        pageIndex: Int,
        nodeId: String,
        dxPt: Float,
        dyPt: Float,
        scaleX: Float = 1f,
        scaleY: Float = 1f,
        timestampMs: Long = System.currentTimeMillis(),
    ): SceneMutationResult

    fun deleteNode(
        pageIndex: Int,
        nodeId: String,
        timestampMs: Long = System.currentTimeMillis(),
    ): SceneMutationResult

    fun listVectorNodes(pageIndex: Int): List<NativeVectorNode>

    fun recolorVectorNode(
        pageIndex: Int,
        nodeId: String,
        fillArgb: Int? = null,
        strokeArgb: Int? = null,
        strokeWidthPt: Float? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ): SceneMutationResult

    fun moveVectorNode(
        pageIndex: Int,
        nodeId: String,
        dxPt: Float,
        dyPt: Float,
        timestampMs: Long = System.currentTimeMillis(),
    ): SceneMutationResult = transformNode(pageIndex, nodeId, dxPt, dyPt, 1f, 1f, timestampMs)

    fun deleteVectorNode(
        pageIndex: Int,
        nodeId: String,
        timestampMs: Long = System.currentTimeMillis(),
    ): SceneMutationResult = deleteNode(pageIndex, nodeId, timestampMs)

    fun redactRegion(
        pageIndex: Int,
        rectPt: PdfRect,
        fillColorArgb: Int = 0xFF000000.toInt(),
        timestampMs: Long = System.currentTimeMillis(),
    ): NativeRedactionResult

    fun compileSave(mode: SaveMode): ByteArray

    fun compileSaveDelta(mode: SaveMode): CompiledSavePayload =
        CompiledSavePayload.FullDocument(compileSave(mode))

    fun compilePreviewPage(pageIndex: Int): NativePagePreview? = null

    fun listTextNodeDetails(pageIndex: Int): List<NativeTextNodeDetail> = emptyList()

    fun listTextBlocks(pageIndex: Int, readingOrder: Boolean = false): List<NativeTextBlock> {
        val details = runCatching { listTextNodeDetails(pageIndex).associateBy { it.id } }
            .getOrDefault(emptyMap())
        val nodes = if (readingOrder) listTextNodesReadingOrder(pageIndex) else listTextNodes(pageIndex)
        return nodes.map { node -> NativeTextBlock(node = node, detail = details[node.id]) }
    }

    fun extractAllTextBlocks(readingOrder: Boolean = false): List<NativeTextBlock> {
        val totalPages = pageCount()
        val out = ArrayList<NativeTextBlock>()
        for (p in 0 until totalPages) {
            out.addAll(listTextBlocks(p, readingOrder))
        }
        return out
    }

    fun resizeTextBoxWidth(
        pageIndex: Int,
        nodeId: String,
        newWidthPt: Float,
        timestampMs: Long = System.currentTimeMillis(),
    ): SceneMutationResult {
        val node = listTextNodes(pageIndex).firstOrNull { it.id == nodeId }
        val curW = node?.let { (it.rightPt - it.leftPt).coerceAtLeast(1f) } ?: newWidthPt.coerceAtLeast(1f)
        val scaleX = (newWidthPt / curW).coerceIn(0.1f, 10f)
        return transformNode(pageIndex, nodeId, 0f, 0f, scaleX, 1f, timestampMs)
    }

    fun resizeTextBoxFromLeft(
        pageIndex: Int,
        nodeId: String,
        deltaXPt: Float,
        newWidthPt: Float,
        timestampMs: Long = System.currentTimeMillis(),
    ): SceneMutationResult {
        if (kotlin.math.abs(deltaXPt) > 0.25f) {
            transformNode(pageIndex, nodeId, deltaXPt, 0f, 1f, 1f, timestampMs)
        }
        return resizeTextBoxWidth(pageIndex, nodeId, newWidthPt, timestampMs)
    }

    fun checkTextCollision(pageIndex: Int, nodeId: String): String? = null

    fun checkTextEditFidelity(pageIndex: Int, nodeId: String): String? = null

    fun rotateNode(
        pageIndex: Int,
        nodeId: String,
        deltaDegrees: Float,
        timestampMs: Long = System.currentTimeMillis(),
    ): SceneMutationResult = promoteNode(pageIndex, nodeId)

    fun setTextAlignment(
        pageIndex: Int,
        nodeId: String,
        alignment: ModelTextAlignment,
        timestampMs: Long = System.currentTimeMillis(),
    ): SceneMutationResult = promoteNode(pageIndex, nodeId)

    fun resetTextNode(
        pageIndex: Int,
        nodeId: String,
        timestampMs: Long = System.currentTimeMillis(),
    ): SceneMutationResult = promoteNode(pageIndex, nodeId)

    fun undo(): SceneMutationResult? = null
}

fun interface NativePdfSessionFactory {
    fun openBytes(pdfBytes: ByteArray): NativePdfSession

    fun openFile(file: File): NativePdfSession = openBytes(file.readBytes())
}

/**
 * Runtime loader that binds to UniFFI-generated `uniffi.mattar_ffi.MattarDocumentHandle`
 * when `libmattar_ffi.so` is available on the library path.
 * Returns `null` cleanly when the native library is absent (e.g., host-only Robolectric tests).
 */
object UniFfiPdfBridgeLoader {
    private const val LOG_TAG = "MattarPdfBridge"

    @Volatile
    private var nativeChecked = false

    @Volatile
    private var nativeAvailable = false

    private fun logError(message: String, throwable: Throwable? = null) {
        runCatching {
            if (throwable != null) {
                android.util.Log.e(LOG_TAG, message, throwable)
            } else {
                android.util.Log.e(LOG_TAG, message)
            }
        }
    }

    fun isRustCoreAvailable(): Boolean {
        if (!nativeChecked) {
            nativeAvailable = runCatching {
                // Probe through the same loader used by the generated UniFFI bindings.
                com.sun.jna.NativeLibrary.getInstance("mattar_ffi")
                true
            }.onFailure { err ->
                logError("Native library libmattar_ffi.so unavailable: ${err.message}")
            }.getOrDefault(false)
            nativeChecked = true
        }
        return nativeAvailable
    }

    fun tryCreateFactory(): NativePdfSessionFactory? {
        if (!isRustCoreAvailable()) return null
        return object : NativePdfSessionFactory {
            override fun openBytes(pdfBytes: ByteArray): NativePdfSession =
                UniFfiPdfSession(MattarDocumentHandle.openBytes(pdfBytes))

            override fun openFile(file: File): NativePdfSession =
                UniFfiPdfSession(MattarDocumentHandle.openFile(file.absolutePath))
        }
    }

    internal fun decodeTextNode(node: FfiTextNode): NativeTextNode = NativeTextNode(
        id = node.id,
        pageIndex = node.pageIndex,
        text = node.text,
        leftPt = node.leftPt,
        topPt = node.topPt,
        rightPt = node.rightPt,
        bottomPt = node.bottomPt,
        pageWidthPt = node.pageWidthPt,
        pageHeightPt = node.pageHeightPt,
        fontKey = node.fontKey,
        fontFamily = node.fontFamily,
        fontSizePt = node.fontSizePt,
        colorArgb = node.colorArgb,
        isBold = node.isBold,
        isItalic = node.isItalic,
        isUnderline = node.isUnderline,
        isStrikethrough = node.isStrikethrough,
        highlightColorArgb = node.highlightColorArgb,
        charSpacingPt = node.charSpacingPt,
        leadingPt = node.leadingPt,
    )

    internal fun decodeMutationFrame(frame: FfiMutationFrame): SceneMutationResult {
        val bytes = frame.displayListBytes
        val buf = if (bytes.isNotEmpty()) {
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        } else {
            null
        }
        return SceneMutationResult(
            revision = frame.revision,
            pageIndex = frame.pageIndex,
            dirtyMask = frame.dirtyMask,
            displayList = buf,
            canUndo = frame.canUndo,
            canRedo = frame.canRedo,
            needsStaticRebake = frame.needsStaticRebake,
        )
    }

    internal fun decodeTextLineSummary(line: FfiTextLineSummary): NativeTextLineSummary = NativeTextLineSummary(
        lineIndex = line.lineIndex,
        text = line.text,
        leftPt = line.leftPt,
        topPt = line.topPt,
        rightPt = line.rightPt,
        bottomPt = line.bottomPt,
        baselinePt = line.baselinePt,
        charBounds = line.charBounds.map { r ->
            PdfRect(
                left = r.leftPt,
                top = r.topPt,
                right = r.rightPt,
                bottom = r.bottomPt,
            )
        },
    )

    internal fun decodeTextRunSummary(run: FfiTextRunSummary): NativeTextRunSummary = NativeTextRunSummary(
        startChar = run.startChar,
        endChar = run.endChar,
        fontKey = run.fontKey,
        fontFamily = run.fontFamily,
        fontSizePt = run.fontSizePt,
        colorArgb = run.colorArgb,
        isBold = run.isBold,
        isItalic = run.isItalic,
        isUnderline = run.isUnderline,
        isStrikethrough = run.isStrikethrough,
        highlightColorArgb = run.highlightColorArgb,
        charSpacingPt = run.charSpacingPt,
    )

    internal fun decodeTextNodeDetail(detail: FfiTextNodeDetail): NativeTextNodeDetail = NativeTextNodeDetail(
        id = detail.id,
        pageIndex = detail.pageIndex,
        alignmentCode = detail.alignment,
        wrapWidthPt = detail.wrapWidthPt,
        leadingPt = detail.leadingPt,
        lineCount = detail.lineCount,
        mcid = detail.mcid,
        structureTag = detail.structureTag,
        columnLeftPt = detail.columnLeftPt,
        columnRightPt = detail.columnRightPt,
        rotationDeg = detail.rotationDeg,
        isReadOnly = detail.isReadOnly,
        readOnlyReason = detail.readOnlyReason,
        highlightColorArgb = detail.highlightColorArgb,
        isUnderline = detail.isUnderline,
        isStrikethrough = detail.isStrikethrough,
        charSpacingPt = detail.charSpacingPt,
        lines = detail.lines.map(::decodeTextLineSummary),
        runs = detail.runs.map(::decodeTextRunSummary),
    )

    internal fun decodeTextBlock(block: FfiTextBlock): NativeTextBlock = NativeTextBlock(
        node = decodeTextNode(block.summary),
        detail = decodeTextNodeDetail(block.detail),
    )

    internal fun decodeNativeVectorNode(node: FfiVectorNode): NativeVectorNode = NativeVectorNode(
        id = node.id,
        pageIndex = node.pageIndex,
        leftPt = node.leftPt,
        topPt = node.topPt,
        rightPt = node.rightPt,
        bottomPt = node.bottomPt,
        fillColorArgb = node.fillColorArgb,
        strokeColorArgb = node.strokeColorArgb,
        strokeWidthPt = node.strokeWidthPt,
    )
}

internal class UniFfiPdfSession(
    private val handle: MattarDocumentHandle,
) : NativePdfSession {
    fun forkForEdit(): NativePdfSession = UniFfiPdfSession(handle.forkForEdit())

    override fun pageCount(): Int = handle.pageCount()

    override fun listTextNodes(pageIndex: Int): List<NativeTextNode> =
        handle.listTextNodes(pageIndex).map(UniFfiPdfBridgeLoader::decodeTextNode)

    override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult =
        UniFfiPdfBridgeLoader.decodeMutationFrame(handle.promoteNode(pageIndex, nodeId))

    override fun resetTextNode(
        pageIndex: Int,
        nodeId: String,
        timestampMs: Long,
    ): SceneMutationResult = UniFfiPdfBridgeLoader.decodeMutationFrame(
        handle.resetTextNode(pageIndex, nodeId, timestampMs),
    )

    override fun undo(): SceneMutationResult? =
        handle.undo()?.let(UniFfiPdfBridgeLoader::decodeMutationFrame)

    override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs {
        val res = handle.buildLayerPreviewPdfs(pageIndex)
        return NativeLayerPreviewPdfs(underlayPdf = res.underlayPdf, overlayPdf = res.overlayPdf)
    }

    override fun setSelection(
        pageIndex: Int,
        nodeId: String,
        caretIndex: Int,
        selectionStart: Int?,
        selectionEnd: Int?,
    ): SceneMutationResult = UniFfiPdfBridgeLoader.decodeMutationFrame(
        handle.setSelection(
            pageIndex = pageIndex,
            nodeId = nodeId,
            caretIndex = caretIndex,
            selectionStart = selectionStart,
            selectionEnd = selectionEnd,
        ),
    )

    override fun replaceText(
        pageIndex: Int,
        nodeId: String,
        newText: String,
        caretIndex: Int,
        selectionStart: Int?,
        selectionEnd: Int?,
        timestampMs: Long,
    ): SceneMutationResult = UniFfiPdfBridgeLoader.decodeMutationFrame(
        handle.replaceText(
            pageIndex = pageIndex,
            nodeId = nodeId,
            newText = newText,
            caretIndex = caretIndex,
            selectionStart = selectionStart,
            selectionEnd = selectionEnd,
            timestampMs = timestampMs,
        ),
    )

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
    ): SceneMutationResult = UniFfiPdfBridgeLoader.decodeMutationFrame(
        handle.applyInlineStyle(
            pageIndex = pageIndex,
            nodeId = nodeId,
            startChar = startChar,
            endChar = endChar,
            bold = bold,
            italic = italic,
            underline = underline,
            strikethrough = strikethrough,
            colorArgb = colorArgb,
            fontSizePt = fontSizePt,
            fontFamily = fontFamily,
            highlightColorArgb = highlightColorArgb,
            clearHighlight = clearHighlight,
            charSpacingPt = charSpacingPt,
            leadingPt = leadingPt,
            timestampMs = timestampMs,
        ),
    )

    override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> =
        handle.listVectorNodes(pageIndex).map(UniFfiPdfBridgeLoader::decodeNativeVectorNode)

    override fun recolorVectorNode(
        pageIndex: Int,
        nodeId: String,
        fillArgb: Int?,
        strokeArgb: Int?,
        strokeWidthPt: Float?,
        timestampMs: Long,
    ): SceneMutationResult = UniFfiPdfBridgeLoader.decodeMutationFrame(
        handle.recolorVectorNode(
            pageIndex = pageIndex,
            nodeId = nodeId,
            fillArgb = fillArgb,
            strokeArgb = strokeArgb,
            strokeWidthPt = strokeWidthPt,
            timestampMs = timestampMs,
        ),
    )

    override fun transformNode(
        pageIndex: Int,
        nodeId: String,
        dxPt: Float,
        dyPt: Float,
        scaleX: Float,
        scaleY: Float,
        timestampMs: Long,
    ): SceneMutationResult = UniFfiPdfBridgeLoader.decodeMutationFrame(
        handle.transformNode(
            pageIndex = pageIndex,
            nodeId = nodeId,
            dxPt = dxPt,
            dyPt = dyPt,
            scaleX = scaleX,
            scaleY = scaleY,
            timestampMs = timestampMs,
        ),
    )

    override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long): SceneMutationResult =
        UniFfiPdfBridgeLoader.decodeMutationFrame(handle.deleteNode(pageIndex, nodeId, timestampMs))

    override fun redactRegion(
        pageIndex: Int,
        rectPt: PdfRect,
        fillColorArgb: Int,
        timestampMs: Long,
    ): NativeRedactionResult {
        val res = handle.redactRegion(
            pageIndex = pageIndex,
            leftPt = rectPt.left,
            topPt = rectPt.top,
            rightPt = rectPt.right,
            bottomPt = rectPt.bottom,
            fillColorArgb = fillColorArgb,
            timestampMs = timestampMs,
        )
        return NativeRedactionResult(
            mutation = UniFfiPdfBridgeLoader.decodeMutationFrame(res.frame),
            strippedNodeCount = res.strippedNodeCount,
        )
    }

    override fun compileSave(mode: SaveMode): ByteArray {
        val ffiMode = when (mode) {
            SaveMode.INCREMENTAL -> FfiSaveMode.INCREMENTAL
            SaveMode.FULL_OPTIMIZE -> FfiSaveMode.FULL_OPTIMIZE
        }
        return handle.compileSave(ffiMode)
    }

    override fun compileSaveDelta(mode: SaveMode): CompiledSavePayload {
        val ffiMode = when (mode) {
            SaveMode.INCREMENTAL -> FfiSaveMode.INCREMENTAL
            SaveMode.FULL_OPTIMIZE -> FfiSaveMode.FULL_OPTIMIZE
        }
        return when (val result = handle.compileSaveDelta(ffiMode)) {
            is FfiCompiledSave.NoChange -> CompiledSavePayload.NoChange
            is FfiCompiledSave.IncrementalDelta -> CompiledSavePayload.IncrementalDelta(result.deltaBytes)
            is FfiCompiledSave.FullDocument -> CompiledSavePayload.FullDocument(result.pdfBytes)
        }
    }

    override fun compilePreviewPage(pageIndex: Int): NativePagePreview {
        val res = handle.compilePreviewPage(pageIndex)
        return NativePagePreview(
            revision = res.revision,
            pageIndex = res.pageIndex,
            pdfBytes = res.pdfBytes,
        )
    }

    override fun listTextNodesReadingOrder(pageIndex: Int): List<NativeTextNode> =
        handle.listTextNodesReadingOrder(pageIndex).map(UniFfiPdfBridgeLoader::decodeTextNode)

    override fun extractPageText(pageIndex: Int): String = handle.extractPageText(pageIndex)

    override fun extractAllText(): List<String> = handle.extractAllText()

    override fun addTextNode(
        request: AddTextRequest,
        timestampMs: Long,
    ): NativeAddedTextResult {
        val alignCode = when (request.alignment) {
            ModelTextAlignment.Center -> 1
            ModelTextAlignment.Right -> 2
            ModelTextAlignment.Justified -> 3
            else -> 0
        }
        val ffiReq = FfiAddTextRequest(
            pageIndex = request.pageIndex,
            text = request.text,
            xPt = request.xPt,
            yPt = request.yPt,
            widthPt = request.widthPt,
            fontFamily = request.fontFamily,
            fontSizePt = request.fontSizePt,
            colorArgb = request.colorArgb,
            alignment = alignCode,
            bold = request.bold,
            italic = request.italic,
            underline = request.underline,
            strikethrough = request.strikethrough,
            highlightColorArgb = request.highlightColorArgb,
            letterSpacingPt = request.letterSpacingPt,
            lineSpacingScale = request.lineSpacingScale,
            timestampMs = timestampMs,
        )
        val res = handle.addTextNode(ffiReq)
        return NativeAddedTextResult(
            nodeId = res.nodeId,
            mutation = UniFfiPdfBridgeLoader.decodeMutationFrame(res.frame),
        )
    }

    override fun listTextNodeDetails(pageIndex: Int): List<NativeTextNodeDetail> =
        handle.listTextNodeDetails(pageIndex).map(UniFfiPdfBridgeLoader::decodeTextNodeDetail)

    override fun listTextBlocks(pageIndex: Int, readingOrder: Boolean): List<NativeTextBlock> =
        handle.listTextBlocks(pageIndex, readingOrder).map(UniFfiPdfBridgeLoader::decodeTextBlock)

    override fun extractAllTextBlocks(readingOrder: Boolean): List<NativeTextBlock> =
        handle.extractAllTextBlocks(readingOrder).map(UniFfiPdfBridgeLoader::decodeTextBlock)

    override fun resizeTextBoxWidth(
        pageIndex: Int,
        nodeId: String,
        newWidthPt: Float,
        timestampMs: Long,
    ): SceneMutationResult = UniFfiPdfBridgeLoader.decodeMutationFrame(
        handle.resizeTextBoxWidth(pageIndex, nodeId, newWidthPt, timestampMs),
    )

    override fun resizeTextBoxFromLeft(
        pageIndex: Int,
        nodeId: String,
        deltaXPt: Float,
        newWidthPt: Float,
        timestampMs: Long,
    ): SceneMutationResult = UniFfiPdfBridgeLoader.decodeMutationFrame(
        handle.resizeTextBoxFromLeft(pageIndex, nodeId, deltaXPt, newWidthPt, timestampMs),
    )

    override fun checkTextEditFidelity(pageIndex: Int, nodeId: String): String? =
        handle.checkTextEditFidelity(pageIndex, nodeId)

    override fun checkTextCollision(pageIndex: Int, nodeId: String): String? =
        runCatching { handle.checkTextCollision(pageIndex, nodeId) }.getOrNull()

    override fun setTextAlignment(
        pageIndex: Int,
        nodeId: String,
        alignment: ModelTextAlignment,
        timestampMs: Long,
    ): SceneMutationResult {
        val code: Int = when (alignment) {
            ModelTextAlignment.Left -> 0
            ModelTextAlignment.Center -> 1
            ModelTextAlignment.Right -> 2
            ModelTextAlignment.Justified -> 3
        }
        return UniFfiPdfBridgeLoader.decodeMutationFrame(
            handle.setTextAlignment(pageIndex, nodeId, code, timestampMs),
        )
    }

    override fun rotateNode(
        pageIndex: Int,
        nodeId: String,
        deltaDegrees: Float,
        timestampMs: Long,
    ): SceneMutationResult = UniFfiPdfBridgeLoader.decodeMutationFrame(
        handle.rotateNode(pageIndex, nodeId, deltaDegrees, timestampMs),
    )

    override fun close() {
        runCatching { handle.close() }
    }
}

/**
 * Native Rust `mattar-core` text and vector editing backend.
 *
 * Routes text extraction, live MTRD display-list layout, inline styling, transforms,
 * content redaction, and incremental/optimized text saves through [NativePdfSession]
 * without a JVM PDFBox text fallback.
 */
class RustPdfEditingBackend(
    private val sessionFactory: NativePdfSessionFactory,
) : Closeable {
    companion object {
        internal const val TEXT_BLOCK_UNAVAILABLE_MESSAGE = "This text can't be edited directly on this page."
        internal const val RESIZE_OVERLAP_MESSAGE = "Making this box narrower would overlap nearby text on the page."
        internal const val VERTICAL_SPACE_COLLISION_MESSAGE =
            "Not enough vertical space below. Shorten text, reduce font size, or widen box."

        fun tryCreate(nativeFactoryOverride: NativePdfSessionFactory? = null): RustPdfEditingBackend? {
            val factory = nativeFactoryOverride ?: UniFfiPdfBridgeLoader.tryCreateFactory() ?: return null
            return RustPdfEditingBackend(factory)
        }
    }

    private val sessionLock = ReentrantLock(true)
    private var activeSession: NativePdfSession? = null
    private var activeFileKey: String? = null

    private inline fun <T> withSessionLock(block: () -> T): T {
        sessionLock.lock()
        return try {
            block()
        } finally {
            sessionLock.unlock()
        }
    }

    fun ensureSession(file: File): NativePdfSession = withSessionLock {
        val key = sessionKey(file)
        val existing = activeSession
        if (existing != null && activeFileKey == key) {
            return@withSessionLock existing
        }
        runCatching { existing?.close() }
        val opened = sessionFactory.openFile(file)
        activeSession = opened
        activeFileKey = key
        opened
    }

    /**
     * Opens an isolated scratch [NativePdfSession] from [file] for live in-place editing so
     * uncommitted keystrokes, style previews, and `promoted_node_ids` never leak into or
     * outlive the active edit session (including when the user discards an edit).
     */
    fun openIsolatedSession(file: File): NativePdfSession {
        val key = sessionKey(file)
        val forked = withSessionLock {
            val cached = activeSession?.takeIf { activeFileKey == key } as? UniFfiPdfSession
            cached?.forkForEdit()
        }
        return forked ?: sessionFactory.openFile(file)
    }

    private fun sessionKey(file: File): String = "${file.absolutePath}:${file.lastModified()}:${file.length()}"

    private inline fun <T> withLockedSession(
        file: File,
        block: (NativePdfSession) -> T,
    ): T = withSessionLock {
        block(ensureSession(file))
    }

    private inline fun <T> withLockedMutation(
        file: File,
        block: (NativePdfSession) -> T,
    ): T = withSessionLock {
        try {
            block(ensureSession(file))
        } finally {
            resetSession()
        }
    }

    fun pageCount(file: File): Int = withLockedSession(file) { it.pageCount() }

    fun extractTextBlocksForPage(
        file: File,
        pageIndex: Int,
        readingOrder: Boolean = false,
    ): List<PdfTextBlock> = withLockedSession(file) { session ->
        session.listTextBlocks(pageIndex, readingOrder).map { block ->
            toPdfTextBlock(block.node, block.detail)
        }
    }

    fun extractTextBlocks(
        file: File,
        readingOrder: Boolean = false,
    ): List<PdfTextBlock> = openIsolatedSession(file).use { session ->
        session.extractAllTextBlocks(readingOrder).map { block ->
            toPdfTextBlock(block.node, block.detail)
        }
    }

    /**
     * Extracts all text blocks using the cached [activeSession] for [file] in a single pass.
     * Intended for active editor hydration where [file] is already the open working document
     * so scene caches are reused without opening or forking a second session.
     */
    fun extractTextBlocksForActiveSession(
        file: File,
        readingOrder: Boolean = false,
    ): List<PdfTextBlock> = withLockedSession(file) { session ->
        session.extractAllTextBlocks(readingOrder).map { block ->
            toPdfTextBlock(block.node, block.detail)
        }
    }

    /**
     * Opens one isolated session for [file] without holding [sessionLock] or evicting
     * [activeSession], returning both total page count and all extracted text blocks.
     */
    fun extractDocumentTextBlocksIsolated(
        file: File,
        readingOrder: Boolean = false,
    ): ExtractedDocumentTextBlocks = openIsolatedSession(file).use { session ->
        val totalPages = session.pageCount()
        val blocks = session.extractAllTextBlocks(readingOrder).map { block ->
            toPdfTextBlock(block.node, block.detail)
        }
        ExtractedDocumentTextBlocks(pageCount = totalPages, blocks = blocks)
    }

    fun extractPageText(file: File, pageIndex: Int): String =
        withLockedSession(file) { it.extractPageText(pageIndex) }

    internal fun resolveNodeId(session: NativePdfSession, block: PdfTextBlock): String? {
        // Blocks originate from `session.listTextNodes`,
        // so an exact ID match is required. Never fall back to fuzzy coordinate hit-testing,
        // which can silently jump onto an adjacent text fragment or sibling table cell.
        return runCatching {
            session.listTextNodes(block.pageIndex).firstOrNull { it.id == block.id }?.id
        }.getOrNull()
    }

    /**
     * Resolves the user-facing font family for a native text node.
     *
     * mattar-core assigns `fontKey` as the logical font identity (for example `"MattarStd_Times"`
     * for a `"Times-Roman"` request) while `fontFamily` reports the embedded substitute's base name
     * (for example `"LiberationSerif"`), which does not reflect the user's font choice. For
     * standard-14 fallback keys the family is derived from the key so the chosen font survives
     * display; otherwise `fontFamily` is the resolved family (e.g. `"Helvetica"`) and `fontKey`
     * is an opaque PDF resource key (e.g. `"F1"`).
     */
    private fun resolveDisplayFontName(fontKey: String, fontFamily: String): String {
        return when {
            fontKey.startsWith("MattarStd_") ->
                fontKey.removePrefix("MattarStd_").takeIf { it.isNotBlank() }
                    ?: fontFamily.takeIf { it.isNotBlank() }.orEmpty()
            fontFamily.isNotBlank() -> fontFamily
            fontKey.isNotBlank() -> fontKey
            else -> "Helvetica"
        }
    }

    private fun toPdfTextBlock(
        node: NativeTextNode,
        detail: NativeTextNodeDetail? = null,
    ): PdfTextBlock {
        val fontSize = node.fontSizePt.takeIf { it > 0.5f } ?: 12f
        val width = (node.rightPt - node.leftPt).coerceAtLeast(4f)
        val height = (node.bottomPt - node.topPt).coerceAtLeast(fontSize.coerceAtLeast(6f))
        val baseline = node.topPt + fontSize * 0.85f
        val fontName = resolveDisplayFontName(node.fontKey, node.fontFamily)
        val blockAlignment = when (detail?.alignmentCode) {
            1 -> com.mattar.app.model.TextAlignment.Center
            2 -> com.mattar.app.model.TextAlignment.Right
            3 -> com.mattar.app.model.TextAlignment.Justified
            else -> com.mattar.app.model.TextAlignment.Left
        }
        val leadingPt = detail?.leadingPt?.takeIf { it > 0.5f } ?: (fontSize * 1.25f)
        val style = PdfTextStyle(
            fontResourceName = fontName,
            fontSize = fontSize,
            colorArgb = node.colorArgb,
            isBold = node.isBold,
            isItalic = node.isItalic,
            isUnderline = node.isUnderline,
            isStrikethrough = node.isStrikethrough,
            highlightColorArgb = node.highlightColorArgb,
            charSpacingPt = node.charSpacingPt,
            leadingPt = leadingPt,
            fontResourceKey = node.fontKey,
        )
        val bounds = RectF(node.leftPt, node.topPt, node.leftPt + width, node.topPt + height)
        val parsedRuns = detail?.runs.orEmpty().mapNotNull { run ->
            val startUtf16 = scalarToUtf16Index(node.text, run.startChar).coerceIn(0, node.text.length)
            val endUtf16 = scalarToUtf16Index(node.text, run.endChar).coerceIn(startUtf16, node.text.length)
            if (startUtf16 >= endUtf16) return@mapNotNull null
            val runFontSize = run.fontSizePt.takeIf { it > 0.5f } ?: fontSize
            val runFontName = resolveDisplayFontName(run.fontKey, run.fontFamily)
            PdfTextRun(
                startChar = startUtf16,
                endChar = endUtf16,
                style = PdfTextStyle(
                    fontResourceName = runFontName,
                    fontSize = runFontSize,
                    colorArgb = run.colorArgb,
                    isBold = run.isBold,
                    isItalic = run.isItalic,
                    isUnderline = run.isUnderline,
                    isStrikethrough = run.isStrikethrough,
                    highlightColorArgb = run.highlightColorArgb,
                    charSpacingPt = run.charSpacingPt,
                    leadingPt = leadingPt,
                    fontResourceKey = run.fontKey,
                ),
            )
        }
        val parsedLines = if (detail != null && detail.lines.isNotEmpty()) {
            var lineOffset = 0
            detail.lines.map { ln ->
                val lineStart = lineOffset.coerceIn(0, node.text.length)
                val lineEnd = (lineStart + ln.text.length).coerceIn(lineStart, node.text.length)
                lineOffset = lineEnd
                if (lineOffset < node.text.length && (node.text[lineOffset] == '\n' || node.text[lineOffset] == ' ')) {
                    lineOffset++
                }
                val lineRuns = parsedRuns.mapNotNull { run ->
                    val s = maxOf(run.startChar, lineStart)
                    val e = minOf(run.endChar, lineEnd)
                    if (s >= e) null else run.copy(startChar = s - lineStart, endChar = e - lineStart)
                }
                val lw = (ln.rightPt - ln.leftPt).coerceAtLeast(2f)
                val lh = (ln.bottomPt - ln.topPt).coerceAtLeast(fontSize)
                val utf16CharBounds = alignScalarCharBoundsToUtf16(ln.text, ln.charBounds)
                PdfTextLine(
                    lineIndex = ln.lineIndex,
                    text = ln.text,
                    bounds = RectF(ln.leftPt, ln.topPt, ln.leftPt + lw, ln.topPt + lh),
                    baselinePt = ln.baselinePt,
                    fontSizePt = fontSize,
                    style = style,
                    runs = lineRuns,
                    charBounds = utf16CharBounds,
                )
            }
        } else {
            listOf(
                PdfTextLine(
                    lineIndex = 0,
                    text = node.text,
                    bounds = bounds,
                    baselinePt = baseline,
                    fontSizePt = fontSize,
                    style = style,
                    runs = parsedRuns,
                ),
            )
        }
        val lineCount = detail?.lineCount?.coerceAtLeast(1)
            ?: (node.text.count { it == '\n' } + 1)
        return PdfTextBlock(
            id = node.id,
            pageIndex = node.pageIndex,
            text = node.text,
            x = node.leftPt,
            y = node.topPt,
            width = width,
            height = height,
            fontSize = fontSize,
            fontName = fontName,
            lineCount = lineCount,
            baseline = baseline,
            lines = parsedLines,
            colorArgb = node.colorArgb,
            leadingPt = leadingPt,
            alignment = blockAlignment,
            rotationDegrees = detail?.rotationDeg ?: 0f,
            style = style,
            mcid = detail?.mcid ?: -1,
            structureTag = detail?.structureTag,
            isReadOnly = detail?.isReadOnly ?: (unsupportedScriptIn(node.text) != null),
            readOnlyReason = detail?.readOnlyReason ?: unsupportedScriptIn(node.text),
            isUnderline = node.isUnderline,
            isStrikethrough = node.isStrikethrough,
            highlightColorArgb = node.highlightColorArgb,
            charSpacingPt = node.charSpacingPt,
            runs = parsedRuns,
        )
    }

    private fun alignScalarCharBoundsToUtf16(
        text: String,
        scalarBounds: List<PdfRect>,
    ): List<RectF> {
        if (scalarBounds.isEmpty() || text.isEmpty()) return emptyList()
        val utf16Bounds = ArrayList<RectF>(text.length)
        var utf16Idx = 0
        var scalarIdx = 0
        while (utf16Idx < text.length && scalarIdx < scalarBounds.size) {
            val cp = Character.codePointAt(text, utf16Idx)
            val charCount = Character.charCount(cp)
            val r = scalarBounds[scalarIdx]
            val rect = RectF(r.left, r.top, r.right, r.bottom)
            repeat(charCount) {
                utf16Bounds.add(RectF(rect))
            }
            utf16Idx += charCount
            scalarIdx++
        }
        return if (utf16Idx == text.length && scalarIdx == scalarBounds.size && utf16Bounds.size == text.length) {
            utf16Bounds
        } else {
            emptyList()
        }
    }

    /**
     * Result of a batch text-edit pass in Rust `mattar-core`.
     */
    data class BatchTextEditResult(
        val outcomes: List<TextEditOutcome>,
        val saved: Boolean,
    ) {
        val appliedCount: Int
            get() = outcomes.count { it is TextEditOutcome.Applied }
    }

    private data class PreparedTextEdit(
        val ops: List<InlineStyleOp>,
        val textChanged: Boolean,
        val alignmentChanged: Boolean,
    ) {
        val hasChanges: Boolean
            get() = textChanged || alignmentChanged || ops.isNotEmpty()
    }

    private fun validateUnsupportedScript(request: TextEditRequest): TextEditOutcome.Unsupported? {
        if (request.text.isEmpty()) return null
        val script = unsupportedScriptIn(request.text) ?: unsupportedScriptIn(request.block.text)
        return script?.let { TextEditOutcome.Unsupported("$it text is read-only") }
    }

    private fun prepareTextEdit(request: TextEditRequest): PreparedTextEdit {
        val block = request.block
        val selectionRange = request.selectionRange?.takeIf { it.first < it.last }
        val hasSelectionRange = selectionRange != null
        val range = selectionRange ?: (0..request.text.length)
        val nonEmptyRuns = block.runs.filter { it.endChar > it.startChar }
        val targetRuns = if (hasSelectionRange) {
            nonEmptyRuns.filter { it.startChar < range.last && it.endChar > range.first }.ifEmpty { nonEmptyRuns }
        } else {
            nonEmptyRuns
        }
        val textChanged = request.text != block.text
        val resolvedRunFontName: (PdfTextRun) -> String = { run ->
            run.style.fontResourceName.let { raw ->
                if (raw.contains("+")) {
                    raw.substringAfter("+").substringBefore("-")
                } else {
                    raw.substringBefore("-")
                }
            }.ifBlank { block.baseFontFamily.ifBlank { block.fontName } }
        }
        val fontMatchesRun: (PdfTextRun, String) -> Boolean = { run, requested ->
            run.style.fontResourceName == requested || resolvedRunFontName(run) == requested
        }
        val hasTargetRuns = targetRuns.isNotEmpty()

        fun diffBoolean(requested: Boolean, blockDefault: Boolean, selector: (PdfTextStyle) -> Boolean): Boolean? {
            if (!hasTargetRuns) return requested.takeIf { it != blockDefault }
            val anyDiffers = targetRuns.any { selector(it.style) != requested }
            if (!anyDiffers) return null
            // Whole-block text-only replacements (e.g. Find & Replace) echo the block summary's
            // `false` default on mixed-style paragraphs; preserve existing mixed runs in that case.
            val isMixed = targetRuns.any { selector(it.style) } && !targetRuns.all { selector(it.style) }
            if (textChanged && !hasSelectionRange && isMixed && !requested) return null
            return requested
        }
        val changes = InlineStyleOp(
            startChar = range.first,
            endChar = range.last,
            bold = diffBoolean(request.bold, block.resolvedBold) { it.isBold },
            italic = diffBoolean(request.italic, block.resolvedItalic) { it.isItalic },
            underline = diffBoolean(request.underline, block.isUnderline) { it.isUnderline },
            strikethrough = diffBoolean(request.strikethrough, block.isStrikethrough) { it.isStrikethrough },
            colorArgb = request.color?.takeIf { requested ->
                if (hasTargetRuns) targetRuns.any { it.style.colorArgb != requested } else requested != block.colorArgb
            },
            fontName = request.fontName?.takeIf { requested ->
                if (hasTargetRuns) targetRuns.any { !fontMatchesRun(it, requested) } else requested != block.fontName
            },
            highlightColor = request.highlightColor?.takeIf { requested ->
                if (hasTargetRuns) {
                    targetRuns.any { (it.style.highlightColorArgb ?: block.highlightColorArgb) != requested }
                } else {
                    requested != block.highlightColorArgb
                }
            },
            clearHighlight = request.clearHighlight &&
                (block.highlightColorArgb != null || targetRuns.any { it.style.highlightColorArgb != null }),
            fontSizePt = (block.fontSize * request.fontScale).coerceAtLeast(1f)
                .takeIf { kotlin.math.abs(request.fontScale - 1f) > 0.01f },
            letterSpacingPt = request.letterSpacingPt?.takeIf { requested ->
                if (hasTargetRuns) {
                    targetRuns.any { kotlin.math.abs(requested - it.style.charSpacingPt) > 0.001f }
                } else {
                    kotlin.math.abs(requested - block.charSpacingPt) > 0.001f
                }
            },
            lineSpacingScale = request.lineSpacingScale?.takeIf {
                kotlin.math.abs(it * block.fontSize - block.leadingPt) > 0.001f
            },
        )
        val ops = request.inlineStyleOps.ifEmpty {
            if (changes == InlineStyleOp(range.first, range.last)) emptyList() else listOf(changes)
        }
        return PreparedTextEdit(
            ops = ops,
            textChanged = request.text != block.text,
            alignmentChanged = request.alignment != block.alignment,
        )
    }

    fun commitTextEdit(file: File, request: TextEditRequest): TextEditOutcome = withSessionLock {
        validateUnsupportedScript(request)?.let { return@withSessionLock it }
        val block = request.block
        val prepared = prepareTextEdit(request)
        if (!prepared.hasChanges) return@withSessionLock TextEditOutcome.NoChange

        runCatching {
            val session = ensureSession(file)
            val nodeId = resolveNodeId(session, block)
                ?: return@withSessionLock TextEditOutcome.Unsupported(TEXT_BLOCK_UNAVAILABLE_MESSAGE)
            var latestFrame: SceneMutationResult? = null
            val text = request.text
            if (prepared.textChanged) {
                latestFrame = session.replaceText(block.pageIndex, nodeId, text, utf16ToScalarIndex(text, text.length))
            }
            if (prepared.alignmentChanged) latestFrame = session.setTextAlignment(block.pageIndex, nodeId, request.alignment)
            // Track the size actually in force as ops resolve chronologically so a line-spacing op
            // that follows a font-size op uses the new size, not the block's original size.
            var effectiveFontSizePt = block.fontSize
            for (op in prepared.ops) {
                val scalarRange = utf16StyleRangeToScalars(text, op.startChar, op.endChar) ?: continue
                val leadingBasePt = op.fontSizePt ?: effectiveFontSizePt
                latestFrame = session.applyInlineStyle(
                    block.pageIndex, nodeId, scalarRange.first, scalarRange.last,
                    bold = op.bold, italic = op.italic, underline = op.underline,
                    strikethrough = op.strikethrough, colorArgb = op.colorArgb,
                    fontSizePt = op.fontSizePt, fontFamily = op.fontName, highlightColorArgb = op.highlightColor,
                    clearHighlight = op.clearHighlight, charSpacingPt = op.letterSpacingPt,
                    leadingPt = op.lineSpacingScale?.times(leadingBasePt),
                )
                op.fontSizePt?.let { effectiveFontSizePt = it }
            }
            session.checkTextEditFidelity(block.pageIndex, nodeId)?.let { reason ->
                resetSession()
                return@withSessionLock TextEditOutcome.Unsupported(reason)
            }
            val collisionMsg = session.checkTextCollision(request.block.pageIndex, nodeId)
                ?: if (latestFrame != null && (latestFrame.dirtyMask and DirtyMask.COLLISION) != 0) {
                    VERTICAL_SPACE_COLLISION_MESSAGE
                } else {
                    null
                }
            if (collisionMsg != null) {
                resetSession()
                return@withSessionLock TextEditOutcome.Failed(collisionMsg)
            }
            val savePayload = session.compileSaveDelta(SaveMode.INCREMENTAL)
            writeSavePayloadAtomically(file, savePayload)
            // Always discard the pre-splice in-memory session after persisting to disk so
            // reloadEditorLocked re-parses the freshly spliced stream and subsequent live
            // sessions (openIsolatedSession) share 100% identical post-commit node_ids.
            resetSession()
            TextEditOutcome.Applied()
        }.getOrElse { error ->
            resetSession()
            nativeEditFailure(error, "Native Rust edit failed")
        }
    }

    /**
     * Applies a batch of text edits inside a single native `mattar-core` session with per-page
     * node ID caching, per-block rollback via `session.undo()` on fidelity/collision rejection,
     * and a single incremental save and atomic disk write.
     */
    fun commitTextEditsBatch(file: File, requests: List<TextEditRequest>): BatchTextEditResult =
        withSessionLock {
            if (requests.isEmpty()) {
                return@withSessionLock BatchTextEditResult(outcomes = emptyList(), saved = false)
            }

            var session: NativePdfSession? = null
            var sessionAttempted = false
            val pageNodeIdsCache = HashMap<Int, Set<String>>()
            val outcomes = ArrayList<TextEditOutcome>(requests.size)
            var anyMutated = false
            // Space synthetic timestamps well beyond SceneHistory's 900ms coalesce window so every
            // native mutation pushes its own undo entry and per-block rollback is exact.
            var nextTimestampMs = System.currentTimeMillis()

            fun nextMutationTimestampMs(): Long {
                val ts = nextTimestampMs
                nextTimestampMs += 10_000L
                return ts
            }

            try {
                for (request in requests) {
                    val scriptRejection = validateUnsupportedScript(request)
                    if (scriptRejection != null) {
                        outcomes.add(scriptRejection)
                        continue
                    }
                    val prepared = prepareTextEdit(request)
                    if (!prepared.hasChanges) {
                        outcomes.add(TextEditOutcome.NoChange)
                        continue
                    }

                    val active = session ?: run {
                        sessionAttempted = true
                        ensureSession(file).also { session = it }
                    }
                    val block = request.block
                    val pageNodeIds = pageNodeIdsCache.getOrPut(block.pageIndex) {
                        runCatching {
                            active.listTextNodes(block.pageIndex).mapTo(HashSet()) { it.id }
                        }.getOrDefault(emptySet())
                    }
                    val nodeId = block.id.takeIf { it in pageNodeIds }
                    if (nodeId == null) {
                        outcomes.add(TextEditOutcome.Unsupported(TEXT_BLOCK_UNAVAILABLE_MESSAGE))
                        continue
                    }

                    var mutationsApplied = 0
                    var latestFrame: SceneMutationResult? = null
                    val text = request.text
                    if (prepared.textChanged) {
                        latestFrame = active.replaceText(
                            pageIndex = block.pageIndex,
                            nodeId = nodeId,
                            newText = text,
                            caretIndex = utf16ToScalarIndex(text, text.length),
                            timestampMs = nextMutationTimestampMs(),
                        )
                        mutationsApplied++
                    }
                    if (prepared.alignmentChanged) {
                        latestFrame = active.setTextAlignment(
                            pageIndex = block.pageIndex,
                            nodeId = nodeId,
                            alignment = request.alignment,
                            timestampMs = nextMutationTimestampMs(),
                        )
                        mutationsApplied++
                    }
                    var effectiveFontSizePt = block.fontSize
                    for (op in prepared.ops) {
                        val scalarRange = utf16StyleRangeToScalars(text, op.startChar, op.endChar) ?: continue
                        val leadingBasePt = op.fontSizePt ?: effectiveFontSizePt
                        latestFrame = active.applyInlineStyle(
                            pageIndex = block.pageIndex,
                            nodeId = nodeId,
                            startChar = scalarRange.first,
                            endChar = scalarRange.last,
                            bold = op.bold,
                            italic = op.italic,
                            underline = op.underline,
                            strikethrough = op.strikethrough,
                            colorArgb = op.colorArgb,
                            fontSizePt = op.fontSizePt,
                            fontFamily = op.fontName,
                            highlightColorArgb = op.highlightColor,
                            clearHighlight = op.clearHighlight,
                            charSpacingPt = op.letterSpacingPt,
                            leadingPt = op.lineSpacingScale?.times(leadingBasePt),
                            timestampMs = nextMutationTimestampMs(),
                        )
                        mutationsApplied++
                        op.fontSizePt?.let { effectiveFontSizePt = it }
                    }

                    val fidelityReason = active.checkTextEditFidelity(block.pageIndex, nodeId)
                    val blockOutcome = if (fidelityReason != null) {
                        TextEditOutcome.Unsupported(fidelityReason)
                    } else {
                        val collision = active.checkTextCollision(block.pageIndex, nodeId)
                            ?: if (latestFrame != null && (latestFrame.dirtyMask and DirtyMask.COLLISION) != 0) {
                                VERTICAL_SPACE_COLLISION_MESSAGE
                            } else {
                                null
                            }
                        when {
                            collision != null -> TextEditOutcome.Failed(collision)
                            mutationsApplied == 0 -> TextEditOutcome.NoChange
                            else -> TextEditOutcome.Applied()
                        }
                    }
                    if (blockOutcome is TextEditOutcome.Applied) {
                        anyMutated = true
                    } else {
                        // A missing undo or any native exception leaves the session state uncertain.
                        // Abort the entire batch before compileSave and discard the session.
                        repeat(mutationsApplied) {
                            checkNotNull(active.undo()) { "Could not roll back rejected text edit" }
                        }
                    }
                    outcomes.add(blockOutcome)
                }

                val activeSession = session
                val saved = if (anyMutated && activeSession != null) {
                    writeSavePayloadAtomically(file, activeSession.compileSaveDelta(SaveMode.INCREMENTAL))
                    true
                } else {
                    false
                }
                BatchTextEditResult(outcomes = outcomes, saved = saved)
            } catch (error: Throwable) {
                val failure = nativeEditFailure(error, "Native Rust edit failed")
                val failedOutcomes = MutableList(requests.size) { index ->
                    val existing = outcomes.getOrNull(index)
                    if (existing == null || existing is TextEditOutcome.Applied) failure else existing
                }
                BatchTextEditResult(outcomes = failedOutcomes, saved = false)
            } finally {
                if (sessionAttempted) {
                    resetSession()
                }
            }
        }

    fun commitCompiledTextRevision(
        file: File,
        payload: CompiledSavePayload,
        baseRevisionStamp: BaseRevisionFileStamp,
    ): TextEditOutcome = withSessionLock {
        runCatching {
            val baseSize = file.length()
            if (baseSize == 0L || !baseRevisionStamp.matches(file)) {
                return@withSessionLock TextEditOutcome.Failed(
                    "The document changed while editing. Reopen the text to try again.",
                )
            }
            if (payload is CompiledSavePayload.NoChange) {
                return@withSessionLock TextEditOutcome.NoChange
            }
            writeSavePayloadAtomically(file, payload)
            resetSession()
            TextEditOutcome.Applied()
        }.getOrElse { error -> nativeEditFailure(error, "Couldn't save the live text edit") }
    }

    /** Typed text insertion that surfaces read-only / collision / IO errors. */
    fun addTextOutcome(file: File, request: AddTextRequest): TextEditOutcome = withSessionLock {
        if (request.text.isBlank()) {
            return@withSessionLock TextEditOutcome.Failed("Text content cannot be empty")
        }
        runCatching {
            val session = ensureSession(file)
            session.addTextNode(request)
            writeSavePayloadAtomically(file, session.compileSaveDelta(SaveMode.INCREMENTAL))
            resetSession()
            TextEditOutcome.Applied()
        }.onFailure { err ->
            runCatching { android.util.Log.w("RustPdfBridge", "addTextOutcome failed for ${file.name}", err) }
            resetSession()
        }.getOrElse { error -> nativeEditFailure(error, "Add text failed") }
    }

    fun listVectorNodes(file: File, pageIndex: Int): List<PdfVectorBlock> = withLockedSession(file) { session ->
        runCatching {
            session.listVectorNodes(pageIndex).map { node ->
                PdfVectorBlock(
                    id = node.id,
                    pageIndex = node.pageIndex,
                    leftPt = node.leftPt,
                    topPt = node.topPt,
                    rightPt = node.rightPt,
                    bottomPt = node.bottomPt,
                    fillColorArgb = node.fillColorArgb,
                    strokeColorArgb = node.strokeColorArgb,
                    strokeWidthPt = node.strokeWidthPt,
                )
            }
        }.getOrDefault(emptyList())
    }

    fun recolorVectorNode(
        file: File,
        pageIndex: Int,
        nodeId: String,
        fillArgb: Int?,
        strokeArgb: Int?,
        strokeWidthPt: Float?,
    ): Boolean = saveVectorEdit(file) { session ->
        session.recolorVectorNode(pageIndex, nodeId, fillArgb, strokeArgb, strokeWidthPt)
    }

    fun moveVectorNode(
        file: File,
        pageIndex: Int,
        nodeId: String,
        dxPt: Float,
        dyPt: Float,
    ): Boolean = saveVectorEdit(file) { session ->
        session.moveVectorNode(pageIndex, nodeId, dxPt, dyPt)
    }

    fun deleteVectorNode(
        file: File,
        pageIndex: Int,
        nodeId: String,
    ): Boolean = saveVectorEdit(file) { session ->
        session.deleteVectorNode(pageIndex, nodeId)
    }

    private fun saveVectorEdit(file: File, edit: (NativePdfSession) -> Unit): Boolean = withLockedMutation(file) { session ->
        try {
            edit(session)
            writeSavePayloadAtomically(file, session.compileSaveDelta(SaveMode.INCREMENTAL))
            true
        } catch (error: Exception) {
            android.util.Log.w("RustPdfBridge", "Vector edit failed for ${file.name}", error)
            false
        }
    }

    fun moveTextBlock(file: File, block: PdfTextBlock, dxPt: Float, dyPt: Float): Boolean {
        if (block.isReadOnly || unsupportedScriptIn(block.text) != null) return false
        return withLockedMutation(file) { session ->
            runCatching {
                val nodeId = resolveNodeId(session, block) ?: return@runCatching false
                session.transformNode(block.pageIndex, nodeId, dxPt, dyPt, 1f, 1f)
                writeSavePayloadAtomically(file, session.compileSaveDelta(SaveMode.INCREMENTAL))
                true
            }.getOrDefault(false)
        }
    }

    fun deleteTextBlock(file: File, block: PdfTextBlock): Boolean {
        if (block.isReadOnly || unsupportedScriptIn(block.text) != null) return false
        return withLockedMutation(file) { session ->
            runCatching {
                val nodeId = resolveNodeId(session, block) ?: return@runCatching false
                session.deleteNode(block.pageIndex, nodeId)
                writeSavePayloadAtomically(file, session.compileSaveDelta(SaveMode.INCREMENTAL))
                true
            }.getOrDefault(false)
        }
    }

    /**
     * Result of a batch true-redaction pass in Rust `mattar-core`.
     */
    data class BatchRedactionResult(
        val applied: Boolean,
        val redactedRegionCount: Int = 0,
        val strippedNodeCount: Int = 0,
        val errorMessage: String? = null,
    )

    /**
     * Performs true content redaction in Rust `mattar-core`: physically strips intersecting text,
     * images, and vector paths inside [rectPt], paints an opaque redaction box, and writes a
     * compacted [SaveMode.FULL_OPTIMIZE] PDF with redacted streams completely removed.
     */
    fun redactAreaTrue(
        file: File,
        pageIndex: Int,
        rectPt: PdfRect,
        fillColorArgb: Int = 0xFF000000.toInt(),
    ): Boolean {
        return redactAreasTrue(
            file = file,
            regions = listOf(pageIndex to rectPt),
            fillColorArgb = fillColorArgb,
        ).applied
    }

    /**
     * Performs batch true content redaction in a single Rust `mattar-core` session: calls
     * `session.redactRegion` for every matched region and writes one compacted
     * [SaveMode.FULL_OPTIMIZE] PDF instead of reloading and rewriting once per match.
     */
    fun redactAreasTrue(
        file: File,
        regions: List<Pair<Int, PdfRect>>,
        fillColorArgb: Int = 0xFF000000.toInt(),
    ): BatchRedactionResult {
        if (regions.isEmpty()) {
            return BatchRedactionResult(applied = true, redactedRegionCount = 0, strippedNodeCount = 0)
        }
        return withLockedMutation(file) { session ->
            runCatching {
                val normalizedByPage = normalizeRedactionRegionsByPage(regions)
                var totalStripped = 0
                for ((pageIndex, rectPt) in normalizedByPage) {
                    val result = session.redactRegion(pageIndex, rectPt, fillColorArgb)
                    totalStripped += result.strippedNodeCount.coerceAtLeast(0)
                }
                val savedBytes = session.compileSave(SaveMode.FULL_OPTIMIZE)
                writeAtomically(file, savedBytes)
                BatchRedactionResult(
                    applied = true,
                    redactedRegionCount = regions.size,
                    strippedNodeCount = totalStripped,
                )
            }.getOrElse { error ->
                BatchRedactionResult(
                    applied = false,
                    redactedRegionCount = 0,
                    strippedNodeCount = 0,
                    errorMessage = error.message ?: "Native Rust redaction failed",
                )
            }
        }
    }

    private fun normalizeRedactionRegionsByPage(
        regions: List<Pair<Int, PdfRect>>,
    ): List<Pair<Int, PdfRect>> {
        val result = mutableListOf<Pair<Int, PdfRect>>()
        val byPage = regions.groupBy({ it.first }, { it.second })
        for ((pageIndex, pageRects) in byPage) {
            val normalized = mutableListOf<PdfRect>()
            for (raw in pageRects) {
                var current = PdfRect(
                    left = minOf(raw.left, raw.right),
                    top = minOf(raw.top, raw.bottom),
                    right = maxOf(raw.left, raw.right),
                    bottom = maxOf(raw.top, raw.bottom),
                )
                if (normalized.any { existing -> rectContains(existing, current) }) {
                    continue
                }
                var changed = true
                while (changed) {
                    changed = false
                    val iter = normalized.listIterator()
                    while (iter.hasNext()) {
                        val existing = iter.next()
                        when {
                            rectContains(current, existing) -> {
                                iter.remove()
                                changed = true
                            }
                            rectsCollinearMergeable(current, existing) -> {
                                current = PdfRect(
                                    left = minOf(current.left, existing.left),
                                    top = minOf(current.top, existing.top),
                                    right = maxOf(current.right, existing.right),
                                    bottom = maxOf(current.bottom, existing.bottom),
                                )
                                iter.remove()
                                changed = true
                            }
                        }
                    }
                }
                if (normalized.none { existing -> rectContains(existing, current) }) {
                    normalized.add(current)
                }
            }
            for (rect in normalized) {
                result.add(pageIndex to rect)
            }
        }
        return result
    }

    private fun rectContains(outer: PdfRect, inner: PdfRect): Boolean {
        val eps = 1e-3f
        return outer.left <= inner.left + eps &&
            outer.top <= inner.top + eps &&
            outer.right >= inner.right - eps &&
            outer.bottom >= inner.bottom - eps
    }

    private fun rectsCollinearMergeable(a: PdfRect, b: PdfRect): Boolean {
        val eps = 1e-3f
        val sameVerticalEdges = kotlin.math.abs(a.top - b.top) <= eps &&
            kotlin.math.abs(a.bottom - b.bottom) <= eps
        if (sameVerticalEdges && a.left <= b.right + eps && a.right >= b.left - eps) {
            return true
        }
        val sameHorizontalEdges = kotlin.math.abs(a.left - b.left) <= eps &&
            kotlin.math.abs(a.right - b.right) <= eps
        return sameHorizontalEdges && a.top <= b.bottom + eps && a.bottom >= b.top - eps
    }

    fun resizeTextBoxWidthOutcome(
        file: File,
        block: PdfTextBlock,
        newWidthPt: Float,
        deltaXPt: Float = 0f,
    ): TextEditOutcome {
        val roScript = block.readOnlyReason ?: unsupportedScriptIn(block.text)
        if (block.isReadOnly || roScript != null) {
            return TextEditOutcome.Unsupported("${roScript ?: "Complex-script"} text is read-only")
        }
        return withLockedMutation(file) { session ->
            runCatching {
                val nodeId = resolveNodeId(session, block)
                    ?: return@runCatching TextEditOutcome.Unsupported(TEXT_BLOCK_UNAVAILABLE_MESSAGE)
                val frame = if (kotlin.math.abs(deltaXPt) > 0.25f) {
                    session.resizeTextBoxFromLeft(block.pageIndex, nodeId, deltaXPt, newWidthPt)
                } else {
                    session.resizeTextBoxWidth(block.pageIndex, nodeId, newWidthPt)
                }
                val collisionMsg = session.checkTextCollision(block.pageIndex, nodeId)
                    ?: if ((frame.dirtyMask and DirtyMask.COLLISION) != 0) {
                        RESIZE_OVERLAP_MESSAGE
                    } else {
                        null
                    }
                if (collisionMsg != null) {
                    return@runCatching TextEditOutcome.Failed(collisionMsg)
                }
                writeSavePayloadAtomically(file, session.compileSaveDelta(SaveMode.INCREMENTAL))
                TextEditOutcome.Applied()
            }.getOrElse { error ->
                TextEditOutcome.Failed(error.message ?: "Couldn't resize text box", error)
            }
        }
    }

    /** Rotates a text block in native Rust, returning a typed outcome so failures reach the UI. */
    fun rotateTextBlockOutcome(
        file: File,
        block: PdfTextBlock,
        deltaDegrees: Float,
    ): TextEditOutcome {
        val roScript = block.readOnlyReason ?: unsupportedScriptIn(block.text)
        if (block.isReadOnly || roScript != null) {
            return TextEditOutcome.Unsupported("${roScript ?: "Complex-script"} text is read-only")
        }
        return withLockedMutation(file) { session ->
            runCatching {
                val nodeId = resolveNodeId(session, block)
                    ?: return@runCatching TextEditOutcome.Unsupported(TEXT_BLOCK_UNAVAILABLE_MESSAGE)
                session.rotateNode(block.pageIndex, nodeId, deltaDegrees)
                writeSavePayloadAtomically(file, session.compileSaveDelta(SaveMode.INCREMENTAL))
                TextEditOutcome.Applied()
            }.getOrElse { error ->
                TextEditOutcome.Failed(error.message ?: "Couldn't rotate text block", error)
            }
        }
    }

    fun setTextAlignment(
        file: File,
        block: PdfTextBlock,
        alignment: ModelTextAlignment,
    ): Boolean {
        if (block.isReadOnly || unsupportedScriptIn(block.text) != null) return false
        return withLockedMutation(file) { session ->
            runCatching {
                val nodeId = resolveNodeId(session, block) ?: return@runCatching false
                session.setTextAlignment(block.pageIndex, nodeId, alignment)
                writeSavePayloadAtomically(file, session.compileSaveDelta(SaveMode.INCREMENTAL))
                true
            }.getOrDefault(false)
        }
    }

    fun resetSession() {
        withSessionLock {
            runCatching { activeSession?.close() }
            activeSession = null
            activeFileKey = null
        }
    }

    private fun nativeEditFailure(error: Throwable, fallbackMessage: String): TextEditOutcome {
        val reason = error.message ?: fallbackMessage
        return when {
            error is FfiPdfException.ReadOnlyScript ||
                error is FfiPdfException.Unsupported ||
                error.javaClass.simpleName == "ReadOnlyScript" ||
                error.javaClass.simpleName == "Unsupported" -> TextEditOutcome.Unsupported(reason)
            else -> TextEditOutcome.Failed(reason, error)
        }
    }

    private fun writeSavePayloadAtomically(target: File, payload: CompiledSavePayload) {
        when (payload) {
            CompiledSavePayload.NoChange -> return
            is CompiledSavePayload.FullDocument -> writeAtomically(target, payload.pdfBytes)
            is CompiledSavePayload.IncrementalDelta -> writeIncrementalDeltaAtomically(target, payload.deltaBytes)
        }
    }

    private fun writeIncrementalDeltaAtomically(target: File, deltaBytes: ByteArray) {
        writeTempAndReplace(target) { stream ->
            target.inputStream().use { input ->
                input.copyTo(stream)
            }
            stream.write(deltaBytes)
        }
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        writeTempAndReplace(target) { stream ->
            stream.write(bytes)
        }
    }

    private fun writeTempAndReplace(target: File, writeContent: (FileOutputStream) -> Unit) {
        val destination = target.absoluteFile.toPath()
        val temp = Files.createTempFile(destination.parent, ".mattar_save_", ".pdf")
        try {
            FileOutputStream(temp.toFile()).use { stream ->
                writeContent(stream)
                stream.fd.sync()
            }
            replaceFileAtomically(temp, destination)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    override fun close() {
        resetSession()
    }
}
