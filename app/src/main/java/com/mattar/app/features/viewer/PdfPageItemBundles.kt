package com.mattar.app.features.viewer

import android.graphics.RectF
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import com.mattar.app.designsystem.theme.MattarEditorSwatches
import com.mattar.app.features.viewer.viewport.ContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.PageOverlayComposable
import com.mattar.app.features.viewer.viewport.PageOverlayHostScope
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfFreeTextAnnotation
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfLinkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.PdfTrackedFormMark
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.ShapeType
import com.mattar.app.model.SignTool
import com.mattar.app.pdf.PdfDocumentSession
import com.mattar.app.pdf.TiledPageBitmapCache
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import java.io.File

/**
 * Core rendering configuration for a single [PdfPageItem].
 */
@Stable
data class PdfPageRenderConfig(
    val session: PdfDocumentSession,
    val pageIndex: Int,
    val widthDp: Dp,
    val version: Int,
    val mode: EditorMode,
    val pageColorTheme: PdfPageColorTheme = PdfPageColorTheme.DAY,
    val zoomBucket: Int = 1,
    val zoomProvider: () -> Float = { 1f },
    val visibleNormRectProvider: () -> RectF? = { null },
    val tiledBitmapCache: TiledPageBitmapCache? = null,
    val workingFile: File? = null,
    val rustBackend: RustPdfEditingBackend? = null,
    val accessibleInputEnabled: Boolean = false,
)

/**
 * Page-scoped content, annotations, form fields, and highlights rendered on a [PdfPageItem].
 */
@Immutable
data class PdfPageContentData(
    val textBlocks: List<PdfTextBlock> = emptyList(),
    val imageBlocks: List<PdfImageBlock> = emptyList(),
    val inkAnnotations: List<PdfInkAnnotation> = emptyList(),
    val shapeAnnotations: List<PdfShapeAnnotation> = emptyList(),
    val stampAnnotations: List<PdfStampAnnotation> = emptyList(),
    val noteAnnotations: List<PdfNoteAnnotation> = emptyList(),
    val markupAnnotations: List<PdfTextMarkupAnnotation> = emptyList(),
    val freeTextAnnotations: List<PdfFreeTextAnnotation> = emptyList(),
    val trackedFormMarks: List<PdfTrackedFormMark> = emptyList(),
    val vectorBlocks: List<PdfVectorBlock> = emptyList(),
    val formFields: List<AcroFormFieldInfo> = emptyList(),
    val trackedSignatureImageIds: Set<String> = emptySet(),
    val trackedFormMarkIds: Set<String> = emptySet(),
    val searchHighlightRects: List<RectF> = emptyList(),
    val activeSearchHighlightRects: List<RectF> = emptyList(),
    val customOverlays: List<PageOverlayComposable> = emptyList(),
)

/**
 * Active selection, draft, crop, and form-focus state for a [PdfPageItem].
 */
@Stable
data class PdfPageSelectionState(
    val selectedImageId: String? = null,
    val selectedInkId: String? = null,
    val selectedShapeId: String? = null,
    val selectedStampId: String? = null,
    val selectedMarkupId: String? = null,
    val selectedFreeTextId: String? = null,
    val selectedFormMarkId: String? = null,
    val selectedVectorId: String? = null,
    val readSelectionClearNonce: Int = 0,
    val readSelectionResult: SelectiveTextSelectionResult? = null,
    val readSelectionAnchorPdf: Offset? = null,
    val pendingNotePosition: Pair<Float, Float>? = null,
    val pendingSignatureDraft: PendingSignatureDraft? = null,
    val pendingFormMarkDraft: PendingFormMarkDraft? = null,
    val newTextDraft: NewTextDraft? = null,
    val activeFormFieldName: String? = null,
    val activeFormDraftTextProvider: () -> String = { "" },
    val imageCropMode: Boolean = false,
    val imageAspectLocked: Boolean = true,
    val imageCropRectPt: RectF? = null,
)

/**
 * Active edit, annotate, shape, and sign tool settings for a [PdfPageItem].
 */
@Immutable
data class PdfPageToolConfig(
    val editTool: EditTool = EditTool.Select,
    val annotateTool: AnnotateTool = AnnotateTool.Highlighter,
    val shapeType: ShapeType = ShapeType.Rectangle,
    val signTool: SignTool = SignTool.Signature,
    val penColor: Int = MattarEditorSwatches.Blue,
    val penWidth: Float = 3.0f,
    val penOpacity: Float = 1.0f,
    val stylusOnlyMode: Boolean = false,
    val highlighterColor: Int = MattarEditorSwatches.highlighterPalette.first().argb,
    val highlighterWidth: Float = 14.0f,
    val highlighterOpacity: Float = 0.38f,
    val underlineColor: Int = MattarEditorSwatches.Blue,
    val strikeoutColor: Int = MattarEditorSwatches.Red,
    val shapeColor: Int = MattarEditorSwatches.Blue,
    val shapeFillColor: Int? = null,
    val shapeStrokeWidth: Float = 2.5f,
    val shapeOpacity: Float = 1.0f,
)

/**
 * Inline editing coordinator, host scope, and keyboard/format-panel bindings for a [PdfPageItem].
 */
@Stable
data class PdfPageEditingBindings(
    val hostScope: PageOverlayHostScope? = null,
    val coordinator: ContentEditingCoordinator? = null,
    val keyboardRequestNonce: Int = 0,
    val formatPanelExpanded: Boolean = false,
    val formatPanelRequestNonce: Int = 0,
    val inlineBannerPulseNonce: Int = 0,
    val onOpenEditInSheet: () -> Unit = {},
    val onActiveInlineIssueChange: (String?) -> Unit = {},
)

/**
 * Interaction and mutation callbacks for a [PdfPageItem].
 */
@Stable
data class PdfPageCallbacks(
    val onPendingSignatureDraftChange: (PendingSignatureDraft) -> Unit = {},
    val onConfirmSignatureDraft: (PendingSignatureDraft) -> Unit = {},
    val onCancelSignatureDraft: () -> Unit = {},
    val onPendingFormMarkDraftChange: (PendingFormMarkDraft) -> Unit = {},
    val onConfirmFormMarkDraft: (PendingFormMarkDraft) -> Unit = {},
    val onCancelFormMarkDraft: () -> Unit = {},
    val onSelectFormMark: (String?) -> Unit = {},
    val onUpdateFormMark: (PdfTrackedFormMark) -> Unit = {},
    val onDeleteFormMark: (PdfTrackedFormMark) -> Unit = {},
    val onReadPageTap: () -> Unit = {},
    val onReadSelectionChange: ((SelectiveTextSelectionResult?, Offset?) -> Unit)? = null,
    val onReadTextCopied: (String) -> Unit = {},
    val onReadTextShare: (String) -> Unit = {},
    val onReadTextDefine: (String) -> Unit = {},
    val onReadTextSearch: (String) -> Unit = {},
    val onSelectiveHighlightWithNote: (List<SelectiveMarkupSpan>) -> Unit = {},
    val onLoadPageLinks: (suspend (Int) -> List<PdfLinkAnnotation>)? = null,
    val onLinkClicked: (PdfLinkAnnotation) -> Unit = {},
    val onNoteTap: (PdfNoteAnnotation) -> Unit = {},
    val onNoteMove: (PdfNoteAnnotation) -> Unit = {},
    val onSelectMarkup: (String?) -> Unit = {},
    val onUpdateMarkupColor: (PdfTextMarkupAnnotation, Int) -> Unit = { _, _ -> },
    val onEditMarkupNote: (PdfTextMarkupAnnotation) -> Unit = {},
    val onDeleteMarkup: (PdfTextMarkupAnnotation) -> Unit = {},
    val onSelectVector: (PdfVectorBlock?) -> Unit = {},
    val onVectorMoved: (PdfVectorBlock, Float, Float) -> Unit = { _, _, _ -> },
    val onOpenVectorStyle: (PdfVectorBlock) -> Unit = {},
    val onDeleteVector: (PdfVectorBlock) -> Unit = {},
    val onNewTextDraftChange: (NewTextDraft) -> Unit = {},
    val onTextTap: (PdfTextBlock) -> Unit = {},
    val onImageTap: (PdfImageBlock) -> Unit = {},
    val onImageMoved: (PdfImageBlock, Float, Float) -> Unit = { _, _, _ -> },
    val onImageResized: (PdfImageBlock, Float, Float, Float, Float) -> Unit = { _, _, _, _, _ -> },
    val onImageRotated: (PdfImageBlock, Float) -> Unit = { _, _ -> },
    val onImageCropRectChanged: (RectF) -> Unit = {},
    val onSelectInk: (String?) -> Unit = {},
    val onUpdateInk: (PdfInkAnnotation) -> Unit = {},
    val onDeleteInk: (PdfInkAnnotation) -> Unit = {},
    val onEraseInkAnnotations: (Set<String>) -> Unit = {},
    val onSelectShape: (String?) -> Unit = {},
    val onUpdateShape: (PdfShapeAnnotation) -> Unit = {},
    val onDeleteShape: (PdfShapeAnnotation) -> Unit = {},
    val onSelectStamp: (String?) -> Unit = {},
    val onUpdateStamp: (PdfStampAnnotation) -> Unit = {},
    val onDeleteStamp: (PdfStampAnnotation) -> Unit = {},
    val onSelectFreeText: (String?) -> Unit = {},
    val onUpdateFreeText: (PdfFreeTextAnnotation) -> Unit = {},
    val onDeleteFreeText: (PdfFreeTextAnnotation) -> Unit = {},
    val onOpenAnnotationStyle: () -> Unit = {},
    val onPageTap: () -> Unit = {},
    val onInkCompleted: (PdfInkAnnotation) -> Unit = {},
    val onTextMarkup: (PdfTextBlock, AnnotateTool) -> Unit = { _, _ -> },
    val onSelectiveTextMarkup: (List<SelectiveMarkupSpan>, AnnotateTool) -> Unit = { _, _ -> },
    val onDropNoteAt: (Float, Float) -> Unit = { _, _ -> },
    val onDropStampAt: (Float, Float) -> Unit = { _, _ -> },
    val onDropFreeTextAt: (Float, Float) -> Unit = { _, _ -> },
    val onDropShapeAt: (ShapeType, Float, Float, Float, Float) -> Unit = { _, _, _, _, _ -> },
    val onSignTapAt: (Float, Float) -> Unit = { _, _ -> },
    val onFormFieldTap: (AcroFormFieldInfo) -> Unit = {},
    val onFormFieldDraftChange: (String) -> Unit = {},
    val onFormFieldActivate: (AcroFormFieldInfo) -> Unit = {},
    val onFormFieldCommit: (AcroFormFieldInfo, String) -> Unit = { _, _ -> },
    val onFormFieldAdvanceNext: () -> Unit = {},
    val onFormFieldDismiss: () -> Unit = {},
    val onAddTextTapAt: (Float, Float) -> Unit = { _, _ -> },
    val onRedactArea: (RectF) -> Unit = {},
    val onRedactTextBlock: (PdfTextBlock) -> Unit = {},
    val onDeleteText: (PdfTextBlock) -> Unit = {},
    val onLoadPageTextBlocks: (suspend (Int) -> List<PdfTextBlock>)? = null,
)
