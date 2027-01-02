package com.mattar.app.pdf.scene

import com.mattar.app.model.PdfRect
import com.mattar.app.pdf.AddTextRequest
import com.mattar.app.model.TextAlignment as ModelTextAlignment

/**
 * Shared test double for [NativePdfSession] with sensible no-op defaults and configurable hooks.
 * Supports both constructor lambda overrides and subclassing for stateful test doubles.
 */
open class FakeNativePdfSession(
    private val pages: Int = 1,
    private val onListTextNodes: (pageIndex: Int) -> List<NativeTextNode> = { emptyList() },
    private val onListTextNodesReadingOrder: ((pageIndex: Int) -> List<NativeTextNode>)? = null,
    private val onListTextNodeDetails: (pageIndex: Int) -> List<NativeTextNodeDetail> = { emptyList() },
    private val onPromoteNode: (pageIndex: Int, nodeId: String) -> SceneMutationResult = { pageIndex, _ ->
        defaultMutationResult(pageIndex = pageIndex)
    },
    private val onBuildLayerPreviewPdfs: (pageIndex: Int) -> NativeLayerPreviewPdfs = {
        NativeLayerPreviewPdfs(ByteArray(0), null)
    },
    private val onSetSelection: (
        pageIndex: Int,
        nodeId: String,
        caretIndex: Int,
        selectionStart: Int?,
        selectionEnd: Int?,
    ) -> SceneMutationResult = { pageIndex, _, _, _, _ ->
        defaultMutationResult(pageIndex = pageIndex)
    },
    private val onReplaceText: (
        pageIndex: Int,
        nodeId: String,
        newText: String,
        caretIndex: Int,
        selectionStart: Int?,
        selectionEnd: Int?,
        timestampMs: Long,
    ) -> SceneMutationResult = { pageIndex, _, _, _, _, _, _ ->
        defaultMutationResult(pageIndex = pageIndex)
    },
    private val onApplyInlineStyle: (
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
    ) -> SceneMutationResult = { pageIndex, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _ ->
        defaultMutationResult(pageIndex = pageIndex)
    },
    private val onAddTextNode: ((request: AddTextRequest, timestampMs: Long) -> NativeAddedTextResult)? = null,
    private val onTransformNode: (
        pageIndex: Int,
        nodeId: String,
        dxPt: Float,
        dyPt: Float,
        scaleX: Float,
        scaleY: Float,
        timestampMs: Long,
    ) -> SceneMutationResult = { pageIndex, _, _, _, _, _, _ ->
        defaultMutationResult(pageIndex = pageIndex)
    },
    private val onDeleteNode: (pageIndex: Int, nodeId: String, timestampMs: Long) -> SceneMutationResult = { pageIndex, _, _ ->
        defaultMutationResult(pageIndex = pageIndex)
    },
    private val onListVectorNodes: (pageIndex: Int) -> List<NativeVectorNode> = { emptyList() },
    private val onRecolorVectorNode: (
        pageIndex: Int,
        nodeId: String,
        fillArgb: Int?,
        strokeArgb: Int?,
        strokeWidthPt: Float?,
        timestampMs: Long,
    ) -> SceneMutationResult = { pageIndex, _, _, _, _, _ ->
        defaultMutationResult(pageIndex = pageIndex)
    },
    private val onRedactRegion: (
        pageIndex: Int,
        rectPt: PdfRect,
        fillColorArgb: Int,
        timestampMs: Long,
    ) -> NativeRedactionResult = { pageIndex, _, _, _ ->
        NativeRedactionResult(defaultMutationResult(pageIndex = pageIndex), 0)
    },
    private val onCompileSave: (mode: SaveMode) -> ByteArray = { ByteArray(0) },
    private val onCompileSaveDelta: ((mode: SaveMode) -> CompiledSavePayload)? = null,
    private val onCompilePreviewPage: (pageIndex: Int) -> NativePagePreview? = { null },
    private val onCheckTextCollision: (pageIndex: Int, nodeId: String) -> String? = { _, _ -> null },
    private val onCheckTextEditFidelity: (pageIndex: Int, nodeId: String) -> String? = { _, _ -> null },
    private val onRotateNode: ((pageIndex: Int, nodeId: String, deltaDegrees: Float, timestampMs: Long) -> SceneMutationResult)? = null,
    private val onSetTextAlignment: ((pageIndex: Int, nodeId: String, alignment: ModelTextAlignment, timestampMs: Long) -> SceneMutationResult)? = null,
    private val onResetTextNode: ((pageIndex: Int, nodeId: String, timestampMs: Long) -> SceneMutationResult)? = null,
    private val onUndo: () -> SceneMutationResult? = { null },
    private val onClose: () -> Unit = {},
) : NativePdfSession {
    override fun pageCount(): Int = pages

    override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = onListTextNodes(pageIndex)

    override fun listTextNodesReadingOrder(pageIndex: Int): List<NativeTextNode> =
        onListTextNodesReadingOrder?.invoke(pageIndex) ?: super.listTextNodesReadingOrder(pageIndex)

    override fun listTextNodeDetails(pageIndex: Int): List<NativeTextNodeDetail> =
        onListTextNodeDetails(pageIndex)

    override fun promoteNode(pageIndex: Int, nodeId: String): SceneMutationResult =
        onPromoteNode(pageIndex, nodeId)

    override fun buildLayerPreviewPdfs(pageIndex: Int): NativeLayerPreviewPdfs =
        onBuildLayerPreviewPdfs(pageIndex)

    override fun setSelection(
        pageIndex: Int,
        nodeId: String,
        caretIndex: Int,
        selectionStart: Int?,
        selectionEnd: Int?,
    ): SceneMutationResult = onSetSelection(pageIndex, nodeId, caretIndex, selectionStart, selectionEnd)

    override fun replaceText(
        pageIndex: Int,
        nodeId: String,
        newText: String,
        caretIndex: Int,
        selectionStart: Int?,
        selectionEnd: Int?,
        timestampMs: Long,
    ): SceneMutationResult = onReplaceText(
        pageIndex,
        nodeId,
        newText,
        caretIndex,
        selectionStart,
        selectionEnd,
        timestampMs,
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
    ): SceneMutationResult = onApplyInlineStyle(
        pageIndex,
        nodeId,
        startChar,
        endChar,
        bold,
        italic,
        underline,
        colorArgb,
        fontSizePt,
        timestampMs,
        strikethrough,
        fontFamily,
        highlightColorArgb,
        clearHighlight,
        charSpacingPt,
        leadingPt,
    )

    override fun addTextNode(
        request: AddTextRequest,
        timestampMs: Long,
    ): NativeAddedTextResult =
        onAddTextNode?.invoke(request, timestampMs) ?: super.addTextNode(request, timestampMs)

    override fun transformNode(
        pageIndex: Int,
        nodeId: String,
        dxPt: Float,
        dyPt: Float,
        scaleX: Float,
        scaleY: Float,
        timestampMs: Long,
    ): SceneMutationResult = onTransformNode(pageIndex, nodeId, dxPt, dyPt, scaleX, scaleY, timestampMs)

    override fun deleteNode(
        pageIndex: Int,
        nodeId: String,
        timestampMs: Long,
    ): SceneMutationResult = onDeleteNode(pageIndex, nodeId, timestampMs)

    override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = onListVectorNodes(pageIndex)

    override fun recolorVectorNode(
        pageIndex: Int,
        nodeId: String,
        fillArgb: Int?,
        strokeArgb: Int?,
        strokeWidthPt: Float?,
        timestampMs: Long,
    ): SceneMutationResult = onRecolorVectorNode(pageIndex, nodeId, fillArgb, strokeArgb, strokeWidthPt, timestampMs)

    override fun redactRegion(
        pageIndex: Int,
        rectPt: PdfRect,
        fillColorArgb: Int,
        timestampMs: Long,
    ): NativeRedactionResult = onRedactRegion(pageIndex, rectPt, fillColorArgb, timestampMs)

    override fun compileSave(mode: SaveMode): ByteArray = onCompileSave(mode)

    override fun compileSaveDelta(mode: SaveMode): CompiledSavePayload =
        onCompileSaveDelta?.invoke(mode) ?: super.compileSaveDelta(mode)

    override fun compilePreviewPage(pageIndex: Int): NativePagePreview? =
        onCompilePreviewPage(pageIndex)

    override fun checkTextCollision(pageIndex: Int, nodeId: String): String? =
        onCheckTextCollision(pageIndex, nodeId)

    override fun checkTextEditFidelity(pageIndex: Int, nodeId: String): String? =
        onCheckTextEditFidelity(pageIndex, nodeId)

    override fun rotateNode(
        pageIndex: Int,
        nodeId: String,
        deltaDegrees: Float,
        timestampMs: Long,
    ): SceneMutationResult =
        onRotateNode?.invoke(pageIndex, nodeId, deltaDegrees, timestampMs)
            ?: super.rotateNode(pageIndex, nodeId, deltaDegrees, timestampMs)

    override fun setTextAlignment(
        pageIndex: Int,
        nodeId: String,
        alignment: ModelTextAlignment,
        timestampMs: Long,
    ): SceneMutationResult =
        onSetTextAlignment?.invoke(pageIndex, nodeId, alignment, timestampMs)
            ?: super.setTextAlignment(pageIndex, nodeId, alignment, timestampMs)

    override fun resetTextNode(
        pageIndex: Int,
        nodeId: String,
        timestampMs: Long,
    ): SceneMutationResult =
        onResetTextNode?.invoke(pageIndex, nodeId, timestampMs)
            ?: super.resetTextNode(pageIndex, nodeId, timestampMs)

    override fun undo(): SceneMutationResult? = onUndo()

    override fun close() {
        onClose()
    }

    companion object {
        fun defaultMutationResult(
            revision: Long = 1L,
            pageIndex: Int = 0,
            dirtyMask: Int = 0,
            canUndo: Boolean = false,
            canRedo: Boolean = false,
            needsStaticRebake: Boolean = false,
        ): SceneMutationResult = SceneMutationResult(
            revision = revision,
            pageIndex = pageIndex,
            dirtyMask = dirtyMask,
            displayList = null,
            canUndo = canUndo,
            canRedo = canRedo,
            needsStaticRebake = needsStaticRebake,
        )
    }
}
