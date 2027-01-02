package com.mattar.app.features

import android.graphics.RectF
import android.net.Uri
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.DocumentMetadata
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfFreeTextAnnotation
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfOutlineItem
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.PdfTrackedFormMark
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.SavedSignature
import com.mattar.app.model.ShapeType
import com.mattar.app.model.SignTool
import com.mattar.app.model.TextAlignment
import com.mattar.app.pdf.PdfDocumentSession
import java.io.File

data class DocumentTabSnapshot(
    val docId: String,
    val doc: PdfDocument,
    val workingFile: File? = null,
    val workingFileOwned: Boolean = false,
    val isEditorHydrated: Boolean = false,
    val currentPage: Int = 0,
    val scrollOffset: Int = 0,
    val zoom: Float = 1.0f,
    val horizontalScroll: Int = 0,
    val dirty: Boolean = false,
    val mode: EditorMode = EditorMode.Read,
    val version: Int = 0,
    val hasAutoSavedInSession: Boolean = false,
    val lastAccessedMs: Long = System.currentTimeMillis(),
)

data class EditorUiState(
    val doc: PdfDocument? = null,
    val workingFile: File? = null,
    val workingFileOwned: Boolean = false,
    val isEditorHydrated: Boolean = false,
    val session: PdfDocumentSession? = null,
    val pageCount: Int = 0,
    val textBlocks: List<PdfTextBlock> = emptyList(),
    val imageBlocks: List<PdfImageBlock> = emptyList(),
    val inkAnnotations: List<PdfInkAnnotation> = emptyList(),
    val shapeAnnotations: List<PdfShapeAnnotation> = emptyList(),
    val stampAnnotations: List<PdfStampAnnotation> = emptyList(),
    val noteAnnotations: List<PdfNoteAnnotation> = emptyList(),
    val markupAnnotations: List<PdfTextMarkupAnnotation> = emptyList(),
    val freeTextAnnotations: List<PdfFreeTextAnnotation> = emptyList(),
    val formFields: List<AcroFormFieldInfo> = emptyList(),
    val trackedFormMarks: List<PdfTrackedFormMark> = emptyList(),
    val vectorBlocks: List<PdfVectorBlock> = emptyList(),
    val outlineItems: List<PdfOutlineItem> = emptyList(),
    val isOutlineLoading: Boolean = false,
    val isAnnotationsLoading: Boolean = false,
    val areAnnotationsHydrated: Boolean = false,
    val documentMetadata: DocumentMetadata? = null,
    val savedSignatures: List<SavedSignature> = emptyList(),
    val mode: EditorMode = EditorMode.Edit,
    val editTool: EditTool = EditTool.Select,
    val annotateTool: AnnotateTool = AnnotateTool.Highlighter,
    val penColor: Int = 0xFF1D4ED8.toInt(),
    val penStrokeWidth: Float = 3.0f,
    val penOpacity: Float = 1.0f,
    val stylusOnlyMode: Boolean = false,
    val highlighterColor: Int = 0xFFFFEB3B.toInt(),
    val highlighterStrokeWidth: Float = 14.0f,
    val highlighterOpacity: Float = 0.38f,
    val underlineColor: Int = 0xFF1D4ED8.toInt(),
    val strikeoutColor: Int = 0xFFDC2626.toInt(),
    val shapeColor: Int = 0xFF1D4ED8.toInt(),
    val shapeFillColor: Int? = null,
    val shapeStrokeWidth: Float = 2.5f,
    val shapeOpacity: Float = 1.0f,
    val shapeType: ShapeType = ShapeType.Rectangle,
    val freeTextColor: Int = 0xFF1A1A1E.toInt(),
    val freeTextFontSize: Float = 14f,
    val freeTextFontFamily: String = "Helvetica",
    val freeTextAlignment: TextAlignment = TextAlignment.Left,
    val freeTextFillColor: Int? = null,
    val freeTextBorderColor: Int? = null,
    val freeTextBorderWidth: Float = 1f,
    val freeTextOpacity: Float = 1.0f,
    val signTool: SignTool = SignTool.Signature,
    val signDateFormat: String = "MMM dd, yyyy",
    val signMarkColor: Int = 0xFF1A1A1E.toInt(),
    val signMarkSize: Float = 14f,
    val dirty: Boolean = false,
    val isAutoSaving: Boolean = false,
    val hasAutoSavedInSession: Boolean = false,
    val version: Int = 0,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val isLoading: Boolean = false,
    val error: String? = null,
    val requiresPassword: Boolean = false,
    val passwordError: String? = null,
    val isUnlocking: Boolean = false,
    val initialPage: Int = 0,
    val restoredScrollOffset: Int = 0,
    val restoredZoom: Float = 1.0f,
    val restoredHorizontalScroll: Int = 0,
    val openTabs: List<DocumentTabSnapshot> = emptyList(),
)

data class PendingPasswordPrompt(
    val doc: PdfDocument,
    val actionLabel: String,
    val error: String? = null,
    val isVerifying: Boolean = false,
)

data class SearchHit(
    val pageIndex: Int,
    val snippet: String,
    val matchStart: Int,
    val matchBounds: List<RectF> = emptyList(),
)

data class SearchPage(
    val hits: List<SearchHit> = emptyList(),
    val hasMore: Boolean = false,
)

data class AppSnackbarEvent(
    val message: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

data class PendingExternalShare(
    val uris: List<Uri>,
    val items: List<com.mattar.app.data.SharedPdfPreview>,
    val isLoadingPreviews: Boolean = false,
    val writableByUri: Map<Uri, Boolean> = emptyMap(),
)

data class PendingCrashRecovery(
    val documentId: String?,
    val documentName: String,
    val workingPdfPath: String,
    val editCount: Int,
    val summary: String,
)

data class SaveEditorResult(
    val savedLocally: Boolean,
    val savedExternally: Boolean = false,
    val needsSaveAsFallback: Boolean = false,
    val errorMessage: String? = null,
)

data class BatchSaveTabsResult(
    val savedDocIds: List<String> = emptyList(),
    val failedDocErrors: Map<String, String> = emptyMap(),
) {
    val allSaved: Boolean get() = failedDocErrors.isEmpty()
}

data class PendingSystemSaveRequest(
    val documents: List<PdfDocument>,
    val openAfterSave: PdfDocument? = null,
    val modeAfterSave: EditorMode? = null,
)

data class ActiveSystemSaveState(
    val docIds: List<String>,
    val suggestedFileName: String? = null,
    val openAfterSaveDocId: String? = null,
    val modeAfterSave: EditorMode? = null,
    val launchDispatched: Boolean = false,
)

data class PendingDuplicateImport(
    val uri: Uri,
    val sourceWritable: Boolean,
    val existingDocument: PdfDocument,
    val stagedFile: java.io.File? = null,
)
