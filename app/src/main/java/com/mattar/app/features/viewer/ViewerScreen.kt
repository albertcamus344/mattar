package com.mattar.app.features.viewer

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.graphics.Bitmap
import android.graphics.RectF
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarDropdownMenu
import com.mattar.app.designsystem.components.MattarMenuDivider
import com.mattar.app.designsystem.components.MattarOutlinedTextField
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.components.predictiveBackTransform
import com.mattar.app.designsystem.components.springClick
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.SaveEditorResult
import com.mattar.app.features.tools.rememberToolboxSheetHostState
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.viewport.ContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.InSessionTextHistory
import com.mattar.app.features.viewer.viewport.OrderedSaveResult
import com.mattar.app.features.viewer.viewport.PdfViewportController
import com.mattar.app.features.viewer.viewport.commitPendingAndSave
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.features.viewer.viewport.rememberContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.rememberPdfViewportController
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfFreeTextAnnotation
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.PdfTrackedFormMark
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.UiText
import com.mattar.app.model.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Hoisted ephemeral UI state for [ViewerScreen], grouped into a single remembered
 * holder so the composable keeps one local reference instead of ~45 delegated
 * `remember` locals. Keeping the local/register count low also keeps D8's
 * register allocation for ViewerScreen below the 255-register threshold, where
 * its `$defaults` parameter was previously aliased onto the Composer register and failed ART verification.
 */
@androidx.compose.runtime.Stable
internal class ViewerUiState(openOrganizerOnStart: Boolean) {
    var selectedText by mutableStateOf<PdfTextBlock?>(null)
    var selectedImage by mutableStateOf<PdfImageBlock?>(null)
    var selectedInkId by mutableStateOf<String?>(null)
    var selectedShapeId by mutableStateOf<String?>(null)
    var selectedStampId by mutableStateOf<String?>(null)
    var selectedFreeTextId by mutableStateOf<String?>(null)
    var selectedFormMarkId by mutableStateOf<String?>(null)
    var showAnnotationStylePopover by mutableStateOf(false)
    var selectedVector by mutableStateOf<PdfVectorBlock?>(null)
    var showVectorStyle by mutableStateOf(false)
    var imageCropMode by mutableStateOf(false)
    var imageAspectLocked by mutableStateOf(true)
    var imageCropRectPt by mutableStateOf<RectF?>(null)
    var newTextDraft by mutableStateOf<NewTextDraft?>(null)
    var showSplitMenu by mutableStateOf(false)
    var showModePicker by mutableStateOf(false)
    var lastEditingMode by mutableStateOf(EditorMode.Edit)
    var showStylePopover by mutableStateOf(false)
    var showPageZoomPopover by mutableStateOf(false)
    var showMore by mutableStateOf(false)
    var showOpenInNewTabPicker by mutableStateOf(false)
    var showPages by mutableStateOf(openOrganizerOnStart)
    var showInlineSearch by mutableStateOf(false)
    var inlineSearchQuery by mutableStateOf("")
    var inlineSearchMatchCase by mutableStateOf(false)
    var inlineSearchMatchWholeWord by mutableStateOf(false)
    var appliedInitialPageDocId by mutableStateOf<String?>(null)
    var consumedInitialPageRoute by mutableStateOf(false)
    var consumedInitialSearchRoute by mutableStateOf(false)
    var showUnsaved by mutableStateOf(false)
    var pendingUnsavedAction by mutableStateOf<PendingUnsavedAction>(PendingUnsavedAction.ExitReadMode)
    var pendingReplace by mutableStateOf<PdfImageBlock?>(null)
    var pendingAddImage by mutableStateOf(false)
    var pendingImportSignatureImage by mutableStateOf(false)

    // Document action sheets
    var showSignaturePad by mutableStateOf(false)
    var isDrawingInitials by mutableStateOf(false)
    var fillSignInitialIsInitials by mutableStateOf(false)
    var showFillSignPicker by mutableStateOf(false)
    var showStampPicker by mutableStateOf(false)
    var showStickyNote by mutableStateOf(false)
    var showMetadata by mutableStateOf(false)
    var pendingExternalLinkUri by mutableStateOf<String?>(null)
    var activePlacedSignature by mutableStateOf<Bitmap?>(null)
    var pendingSignatureField by mutableStateOf<AcroFormFieldInfo?>(null)
    var pendingNotePage by mutableStateOf<Int?>(null)
    var pendingNotePosition by mutableStateOf<Pair<Float, Float>?>(null)
    var pendingStampPage by mutableStateOf<Int?>(null)
    var pendingStampPosition by mutableStateOf<Pair<Float, Float>?>(null)
    var showFillAcroForm by mutableStateOf(false)
    var showClearFormConfirm by mutableStateOf(false)
    var showShareOptions by mutableStateOf(false)
    var activeFormFieldName by mutableStateOf<String?>(null)
    var activeFormDraftText by mutableStateOf("")
    var pendingRedactArea by mutableStateOf<Pair<Int, RectF>?>(null)
    var pendingRedactBlock by mutableStateOf<PdfTextBlock?>(null)
    var keyboardRequestNonce by mutableIntStateOf(0)
    var formatPanelExpanded by mutableStateOf(false)
    var formatPanelRequestNonce by mutableIntStateOf(0)
    var pendingAutoSelectImagePage by mutableStateOf<Int?>(null)
    var pendingAutoSelectImageKnownIds by mutableStateOf<Set<String>>(emptySet())
    var showViewSettings by mutableStateOf(false)
    var customMarginTrim by mutableStateOf(com.mattar.app.model.CustomMarginTrimConfig())
    var showGoToPageDialog by mutableStateOf(false)
    var appliedInitialSearchDocId by mutableStateOf<String?>(null)
    var showOutlineBookmarks by mutableStateOf(false)
    var showComments by mutableStateOf(false)
    var readChromeVisible by mutableStateOf(true)
    var readSelectionClearNonce by mutableIntStateOf(0)
    var readSelectionPageIndex by mutableStateOf<Int?>(null)
    var readSelectionResult by mutableStateOf<SelectiveTextSelectionResult?>(null)
    var readSelectionAnchorPdf by mutableStateOf<Offset?>(null)
    var editingNote by mutableStateOf<PdfNoteAnnotation?>(null)

    fun clearReadSelection() {
        readSelectionPageIndex = null
        readSelectionResult = null
        readSelectionAnchorPdf = null
    }

    fun clearActiveFormDraft() {
        activeFormFieldName = null
        activeFormDraftText = ""
    }

    fun selectAnnotation(selection: ViewerAnnotationSelection?) {
        selectedMarkupId = (selection as? ViewerAnnotationSelection.Markup)?.id
        selectedInkId = (selection as? ViewerAnnotationSelection.Ink)?.id
        selectedShapeId = (selection as? ViewerAnnotationSelection.Shape)?.id
        selectedStampId = (selection as? ViewerAnnotationSelection.Stamp)?.id
        selectedFreeTextId = (selection as? ViewerAnnotationSelection.FreeText)?.id
        showAnnotationStylePopover = false
    }

    fun resetDocumentScopedState() {
        selectedText = null
        selectedImage = null
        selectedInkId = null
        selectedShapeId = null
        selectedStampId = null
        selectedFreeTextId = null
        selectedFormMarkId = null
        showAnnotationStylePopover = false
        selectedVector = null
        showVectorStyle = false
        imageCropMode = false
        imageAspectLocked = true
        imageCropRectPt = null
        newTextDraft = null
        showSplitMenu = false
        showModePicker = false
        lastEditingMode = EditorMode.Edit
        showStylePopover = false
        showPageZoomPopover = false
        showMore = false
        showPages = false
        showInlineSearch = false
        inlineSearchQuery = ""
        inlineSearchMatchCase = false
        inlineSearchMatchWholeWord = false
        appliedInitialPageDocId = null
        pendingReplace = null
        pendingAddImage = false
        pendingImportSignatureImage = false
        showSignaturePad = false
        isDrawingInitials = false
        fillSignInitialIsInitials = false
        showFillSignPicker = false
        showStampPicker = false
        showStickyNote = false
        showMetadata = false
        pendingExternalLinkUri = null
        activePlacedSignature = null
        pendingSignatureField = null
        pendingNotePage = null
        pendingNotePosition = null
        pendingStampPage = null
        pendingStampPosition = null
        showFillAcroForm = false
        showClearFormConfirm = false
        showShareOptions = false
        clearActiveFormDraft()
        pendingRedactArea = null
        pendingRedactBlock = null
        formatPanelExpanded = false
        pendingAutoSelectImagePage = null
        pendingAutoSelectImageKnownIds = emptySet()
        showGoToPageDialog = false
        appliedInitialSearchDocId = null
        showOutlineBookmarks = false
        showComments = false
        readChromeVisible = true
        clearReadSelection()
        readSelectionClearNonce++
        editingNote = null
        editingMarkupForNote = null
        selectedMarkupId = null
        pendingSignatureDraft = null
        trackedSignatureImageIds = emptySet()
        pendingFormMarkDraft = null
        trackedFormMarkIds = emptySet()
        dismissFillFormChip = false
        dismissReadOnlyBanner = false
        pendingExportIsFallback = false
        pendingCloseAfterExport = false
        activeInlineBannerMessage = null
        lastImageCounts.clear()
        focusedGlobalSearchKey = null
    }

    var editingMarkupForNote by mutableStateOf<PdfTextMarkupAnnotation?>(null)
    var selectedMarkupId by mutableStateOf<String?>(null)
    var pendingSignatureDraft by mutableStateOf<PendingSignatureDraft?>(null)
    var trackedSignatureImageIds by mutableStateOf<Set<String>>(emptySet())
    var pendingFormMarkDraft by mutableStateOf<PendingFormMarkDraft?>(null)
    var trackedFormMarkIds by mutableStateOf<Set<String>>(emptySet())
    var isSaving by mutableStateOf(false)
    var dismissFillFormChip by mutableStateOf(false)
    var dismissReadOnlyBanner by mutableStateOf(false)
    var pendingExportIsFallback by mutableStateOf(false)
    var pendingCloseAfterExport by mutableStateOf(false)
    var activeInlineBannerMessage by mutableStateOf<String?>(null)
    var inlineBannerPulseNonce by mutableIntStateOf(0)
    var draftHistoryRevision by mutableIntStateOf(0)
    val lastImageCounts = mutableStateMapOf<Int, Int>()
    var focusedGlobalSearchKey by mutableStateOf<String?>(null)
    var viewerBackEdge by mutableIntStateOf(androidx.activity.BackEventCompat.EDGE_LEFT)
    var viewerContainerHeightDp by mutableStateOf(0.dp)
}

internal sealed interface PendingUnsavedAction {
    data object ExitReadMode : PendingUnsavedAction

    data class CloseSingleTab(val docId: String, val docName: String, val isLastTab: Boolean) : PendingUnsavedAction

    data class CloseViewer(val dirtyTabDocIds: List<String>) : PendingUnsavedAction
}

internal fun shouldPromptDestinationOnSave(
    forceSaveEvenIfClean: Boolean,
    needsSaveAsFallback: Boolean,
    sourceUri: String?,
    sourceWritable: Boolean = true,
): Boolean = needsSaveAsFallback || (forceSaveEvenIfClean && (sourceUri.isNullOrBlank() || !sourceWritable))

internal fun defaultExportFileName(docName: String): String {
    val trimmed = docName.trim().ifBlank { "Document" }
    return if (trimmed.endsWith(".pdf", ignoreCase = true)) trimmed else "$trimmed.pdf"
}

private class PageIndexCache<T> {
    var byPage: Map<Int, List<T>> = emptyMap()
}

internal fun <T> groupByPagePreservingUnchanged(
    items: List<T>,
    previousByPage: Map<Int, List<T>>,
    pageIndexOf: (T) -> Int,
): Map<Int, List<T>> {
    if (items.isEmpty()) return emptyMap()
    val grouped = items.groupBy(pageIndexOf)
    if (previousByPage.isEmpty()) return grouped
    return grouped.mapValues { (pageIndex, list) ->
        val previous = previousByPage[pageIndex]
        if (previous != null && previous == list) previous else list
    }
}

@Immutable
internal data class PageOverlaySlice(
    val textBlocks: List<PdfTextBlock> = emptyList(),
    val imageBlocks: List<PdfImageBlock> = emptyList(),
    val vectorBlocks: List<PdfVectorBlock> = emptyList(),
    val formFields: List<AcroFormFieldInfo> = emptyList(),
    val inkAnnotations: List<PdfInkAnnotation> = emptyList(),
    val shapeAnnotations: List<PdfShapeAnnotation> = emptyList(),
    val stampAnnotations: List<PdfStampAnnotation> = emptyList(),
    val noteAnnotations: List<PdfNoteAnnotation> = emptyList(),
    val markupAnnotations: List<PdfTextMarkupAnnotation> = emptyList(),
    val freeTextAnnotations: List<PdfFreeTextAnnotation> = emptyList(),
    val trackedFormMarks: List<PdfTrackedFormMark> = emptyList(),
)

@Immutable
internal data class PageIndexedOverlays(
    val textBlocksByPage: Map<Int, List<PdfTextBlock>>,
    val imageBlocksByPage: Map<Int, List<PdfImageBlock>>,
    val vectorBlocksByPage: Map<Int, List<PdfVectorBlock>>,
    val formFieldsByPage: Map<Int, List<AcroFormFieldInfo>>,
    val inkByPage: Map<Int, List<PdfInkAnnotation>>,
    val shapesByPage: Map<Int, List<PdfShapeAnnotation>>,
    val stampsByPage: Map<Int, List<PdfStampAnnotation>>,
    val notesByPage: Map<Int, List<PdfNoteAnnotation>>,
    val markupsByPage: Map<Int, List<PdfTextMarkupAnnotation>>,
    val freeTextsByPage: Map<Int, List<PdfFreeTextAnnotation>> = emptyMap(),
    val trackedFormMarksByPage: Map<Int, List<PdfTrackedFormMark>> = emptyMap(),
) {
    fun sliceForPage(pageIndex: Int): PageOverlaySlice = PageOverlaySlice(
        textBlocks = textBlocksByPage[pageIndex].orEmpty(),
        imageBlocks = imageBlocksByPage[pageIndex].orEmpty(),
        vectorBlocks = vectorBlocksByPage[pageIndex].orEmpty(),
        formFields = formFieldsByPage[pageIndex].orEmpty(),
        inkAnnotations = inkByPage[pageIndex].orEmpty(),
        shapeAnnotations = shapesByPage[pageIndex].orEmpty(),
        stampAnnotations = stampsByPage[pageIndex].orEmpty(),
        noteAnnotations = notesByPage[pageIndex].orEmpty(),
        markupAnnotations = markupsByPage[pageIndex].orEmpty(),
        freeTextAnnotations = freeTextsByPage[pageIndex].orEmpty(),
        trackedFormMarks = trackedFormMarksByPage[pageIndex].orEmpty(),
    )
}

@Composable
internal fun rememberPageIndexedOverlays(
    textBlocks: List<PdfTextBlock> = emptyList(),
    imageBlocks: List<PdfImageBlock> = emptyList(),
    vectorBlocks: List<PdfVectorBlock> = emptyList(),
    formFields: List<AcroFormFieldInfo> = emptyList(),
    inkAnnotations: List<PdfInkAnnotation> = emptyList(),
    shapeAnnotations: List<PdfShapeAnnotation> = emptyList(),
    stampAnnotations: List<PdfStampAnnotation> = emptyList(),
    noteAnnotations: List<PdfNoteAnnotation> = emptyList(),
    markupAnnotations: List<PdfTextMarkupAnnotation> = emptyList(),
    freeTextAnnotations: List<PdfFreeTextAnnotation> = emptyList(),
    trackedFormMarks: List<PdfTrackedFormMark> = emptyList(),
): PageIndexedOverlays {
    val textCache = remember { PageIndexCache<PdfTextBlock>() }
    val textBlocksByPage = remember(textBlocks) {
        groupByPagePreservingUnchanged(textBlocks, textCache.byPage) { it.pageIndex }
            .also { textCache.byPage = it }
    }
    val imageCache = remember { PageIndexCache<PdfImageBlock>() }
    val imageBlocksByPage = remember(imageBlocks) {
        groupByPagePreservingUnchanged(imageBlocks, imageCache.byPage) { it.pageIndex }
            .also { imageCache.byPage = it }
    }
    val vectorCache = remember { PageIndexCache<PdfVectorBlock>() }
    val vectorBlocksByPage = remember(vectorBlocks) {
        groupByPagePreservingUnchanged(vectorBlocks, vectorCache.byPage) { it.pageIndex }
            .also { vectorCache.byPage = it }
    }
    val formCache = remember { PageIndexCache<AcroFormFieldInfo>() }
    val formFieldsByPage = remember(formFields) {
        groupByPagePreservingUnchanged(formFields, formCache.byPage) { it.pageIndex }
            .also { formCache.byPage = it }
    }
    val inkCache = remember { PageIndexCache<PdfInkAnnotation>() }
    val inkByPage = remember(inkAnnotations) {
        groupByPagePreservingUnchanged(inkAnnotations, inkCache.byPage) { it.pageIndex }
            .also { inkCache.byPage = it }
    }
    val shapesCache = remember { PageIndexCache<PdfShapeAnnotation>() }
    val shapesByPage = remember(shapeAnnotations) {
        groupByPagePreservingUnchanged(shapeAnnotations, shapesCache.byPage) { it.pageIndex }
            .also { shapesCache.byPage = it }
    }
    val stampsCache = remember { PageIndexCache<PdfStampAnnotation>() }
    val stampsByPage = remember(stampAnnotations) {
        groupByPagePreservingUnchanged(stampAnnotations, stampsCache.byPage) { it.pageIndex }
            .also { stampsCache.byPage = it }
    }
    val notesCache = remember { PageIndexCache<PdfNoteAnnotation>() }
    val notesByPage = remember(noteAnnotations) {
        groupByPagePreservingUnchanged(noteAnnotations, notesCache.byPage) { it.pageIndex }
            .also { notesCache.byPage = it }
    }
    val markupsCache = remember { PageIndexCache<PdfTextMarkupAnnotation>() }
    val markupsByPage = remember(markupAnnotations) {
        groupByPagePreservingUnchanged(markupAnnotations, markupsCache.byPage) { it.pageIndex }
            .also { markupsCache.byPage = it }
    }
    val freeTextsCache = remember { PageIndexCache<PdfFreeTextAnnotation>() }
    val freeTextsByPage = remember(freeTextAnnotations) {
        groupByPagePreservingUnchanged(freeTextAnnotations, freeTextsCache.byPage) { it.pageIndex }
            .also { freeTextsCache.byPage = it }
    }
    val trackedMarksCache = remember { PageIndexCache<PdfTrackedFormMark>() }
    val trackedFormMarksByPage = remember(trackedFormMarks) {
        groupByPagePreservingUnchanged(trackedFormMarks, trackedMarksCache.byPage) { it.pageIndex }
            .also { trackedMarksCache.byPage = it }
    }
    return remember(
        textBlocksByPage,
        imageBlocksByPage,
        vectorBlocksByPage,
        formFieldsByPage,
        inkByPage,
        shapesByPage,
        stampsByPage,
        notesByPage,
        markupsByPage,
        freeTextsByPage,
        trackedFormMarksByPage,
    ) {
        PageIndexedOverlays(
            textBlocksByPage = textBlocksByPage,
            imageBlocksByPage = imageBlocksByPage,
            vectorBlocksByPage = vectorBlocksByPage,
            formFieldsByPage = formFieldsByPage,
            inkByPage = inkByPage,
            shapesByPage = shapesByPage,
            stampsByPage = stampsByPage,
            notesByPage = notesByPage,
            markupsByPage = markupsByPage,
            freeTextsByPage = freeTextsByPage,
            trackedFormMarksByPage = trackedFormMarksByPage,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(
    vm: AppViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    openOrganizerOnStart: Boolean = false,
    initialPage: Int = -1,
    initialSearchQuery: String = "",
    initialDocId: String? = null,
    onOpenDocument: (com.mattar.app.model.PdfDocument, EditorMode, Int) -> Unit = { _, _, _ -> },
) {
    val editor by vm.editor.collectAsStateWithLifecycle()
    val profile by vm.userProfile.collectAsStateWithLifecycle()
    val openTabs by vm.openTabs.collectAsStateWithLifecycle()
    val libraryDocuments by vm.documents.collectAsStateWithLifecycle()
    val doc = editor.doc
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (listState, viewportController) = key(doc?.id) {
        val tabListState = rememberLazyListState()
        val tabHorizontalScrollState = rememberScrollState()
        val tabController = rememberPdfViewportController(
            sessionProvider = { editor.session },
            pageCountProvider = { editor.pageCount },
            listState = tabListState,
            horizontalScrollState = tabHorizontalScrollState,
        )
        tabListState to tabController
    }

    val uiState = remember { ViewerUiState(openOrganizerOnStart) }
    val contentEditingCoordinator = rememberContentEditingCoordinator(
        scope = scope,
        textBlocksProvider = { editor.textBlocks },
        imageBlocksProvider = { editor.imageBlocks },
        onCommitText = { block, text, formatting, selectionRange, inlineStyleOps ->
            vm.applyTextEditAwait(
                block = block,
                newText = text,
                fontScale = formatting.fontSize / block.fontSize.coerceAtLeast(1f),
                color = formatting.color,
                alignment = formatting.alignment,
                bold = formatting.isBold,
                italic = formatting.isItalic,
                underline = formatting.isUnderline,
                fontNameOverride = formatting.fontName.takeIf {
                    it.isNotBlank() && it != block.defaultFormatting().fontName
                },
                strikethrough = formatting.isStrikethrough,
                highlightColor = formatting.highlightColor,
                letterSpacingPt = formatting.letterSpacingPt,
                lineSpacingScale = formatting.lineSpacingScale,
                selectionRange = selectionRange,
                inlineStyleOps = inlineStyleOps,
            )
        },
        onCommitCompiledText = { block, sourceFile, payload, baseRevisionStamp ->
            vm.applyCompiledTextEditAwait(block, sourceFile, payload, baseRevisionStamp)
        },
        onMoveImage = { block, dx, dy ->
            vm.moveImage(block, dx, dy)
            true
        },
        onMoveText = { block, dx, dy -> vm.moveTextBlockAwait(block, dx, dy) },
        onResizeTextWidth = { block, newW -> vm.resizeTextBlockWidthAwait(block, newW) },
        onResizeTextWidthFromLeft = { block, dx, newW ->
            vm.resizeTextBlockWidthAwait(block, newW, deltaXPt = dx)
        },
        onRotateText = { block, deltaDeg -> vm.rotateTextBlockAwait(block, deltaDeg) },
        onDeleteImage = { block ->
            vm.deleteImage(block)
            true
        },
        onEditBlocked = { message ->
            val cleanMessage = ViewerErrorMapper.sanitizeForDisplay(message).asString(context)
            val bannerMessage = uiState.activeInlineBannerMessage
            if (bannerMessage != null && bannerMessage == cleanMessage) {
                uiState.inlineBannerPulseNonce++
            } else {
                vm.notify(cleanMessage)
            }
        },
    )
    val contentSelection by contentEditingCoordinator.selectionSummary.collectAsStateWithLifecycle()

    val viewerToolboxHostState = rememberToolboxSheetHostState()
    val draftHistory = remember(uiState.newTextDraft?.id) { InSessionTextHistory() }
    val saveMutex = remember { Mutex() }
    val noReadableTextMsg = stringResource(R.string.viewer_read_aloud_no_text)
    val ttsUnavailableMsg = stringResource(R.string.viewer_read_aloud_tts_unavailable)
    val latestViewportController by androidx.compose.runtime.rememberUpdatedState(viewportController)
    val readAloudController = remember(context) {
        ReadAloudController(
            scope = scope,
            speechEngine = AndroidTextToSpeechEngine(context),
            loadPageBlocks = { pageIdx -> vm.loadReflowTextBlocksForPage(pageIdx) },
            extractPageText = { pageIdx ->
                vm.editor.value.session?.extractText(pageIdx).orEmpty()
            },
            getPageWidthPt = { pageIdx ->
                runCatching { vm.editor.value.session?.pageInfo(pageIdx)?.widthPt }.getOrNull() ?: 612f
            },
            onNavigateToPage = { pageIdx ->
                latestViewportController.scrollToPage(pageIdx)
            },
            onNotify = { message -> vm.notify(message) },
            noReadableTextMessage = noReadableTextMsg,
            ttsUnavailableMessage = ttsUnavailableMsg,
        )
    }
    val readAloudState by readAloudController.state.collectAsStateWithLifecycle()
    LaunchedEffect(doc?.id, editor.mode) {
        if (editor.mode != EditorMode.Read) {
            readAloudController.stop()
        }
    }
    LaunchedEffect(doc?.id) {
        readAloudController.stop()
    }

    suspend fun commitNewTextDraftIfPresentAwait(): Boolean {
        val draft = uiState.newTextDraft ?: return true
        val trimmed = draft.text.trimEnd()
        if (trimmed.isBlank()) {
            if (uiState.newTextDraft?.id == draft.id) {
                uiState.newTextDraft = null
            }
            return true
        }
        val ok = vm.addTextAwait(
            pageIndex = draft.pageIndex,
            text = trimmed,
            x = draft.xPt,
            y = draft.yPt,
            width = draft.widthPt,
            fontSize = draft.formatting.fontSize,
            color = draft.formatting.color,
            fontName = draft.formatting.fontName,
            alignment = draft.formatting.alignment,
            bold = draft.formatting.isBold,
            italic = draft.formatting.isItalic,
            underline = draft.formatting.isUnderline,
            strikethrough = draft.formatting.isStrikethrough,
            highlightColor = draft.formatting.highlightColor,
            letterSpacingPt = draft.formatting.letterSpacingPt,
            lineSpacingScale = draft.formatting.lineSpacingScale,
        )
        if (ok) {
            if (uiState.newTextDraft?.id == draft.id) {
                uiState.newTextDraft = null
            }
        } else {
            vm.notify(UiText.StringResource(R.string.viewer_pending_text_draft_failed))
        }
        return ok
    }

    fun commitNewTextDraftIfPresent() {
        scope.launch {
            saveMutex.withLock {
                commitNewTextDraftIfPresentAwait()
            }
        }
    }

    fun placeNewTextDraft(
        pageIndex: Int,
        xPt: Float,
        yPt: Float,
        maxWidth: Float = 260f,
        formatting: TextFormattingState = TextFormattingState(
            fontSize = 14f,
            color = 0xFF1A1A1E.toInt(),
            fontName = "Helvetica",
            lineSpacingScale = 1.25f,
        ),
    ) {
        val info = editor.session?.pageInfo(pageIndex) ?: return
        val clampedX = xPt.coerceIn(16f, (info.widthPt - 110f).coerceAtLeast(16f))
        val clampedY = yPt.coerceIn(16f, (info.heightPt - 32f).coerceAtLeast(16f))
        val boxWidth = (info.widthPt - clampedX - 24f).coerceIn(110f, maxWidth)
        val existing = uiState.newTextDraft
        if (existing != null && existing.text.isBlank()) {
            uiState.newTextDraft = existing.copy(
                id = java.util.UUID.randomUUID().toString(),
                pageIndex = pageIndex,
                xPt = clampedX,
                yPt = clampedY,
                widthPt = boxWidth,
                formatting = formatting,
            )
            return
        }
        if (existing != null) {
            scope.launch {
                val ok = saveMutex.withLock { commitNewTextDraftIfPresentAwait() }
                if (ok && editor.mode == EditorMode.Edit && editor.editTool == EditTool.Text) {
                    vm.setEditTool(EditTool.Select)
                }
            }
            return
        }
        uiState.newTextDraft = NewTextDraft(
            pageIndex = pageIndex,
            xPt = clampedX,
            yPt = clampedY,
            widthPt = boxWidth,
            formatting = formatting,
        )
    }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) {
            uiState.pendingReplace = null
            uiState.pendingAddImage = false
            if (uiState.pendingImportSignatureImage) {
                uiState.pendingSignatureField = null
            }
            uiState.pendingImportSignatureImage = false
            return@rememberLauncherForActivityResult
        }
        val replace = uiState.pendingReplace
        if (uiState.pendingImportSignatureImage) {
            uiState.pendingImportSignatureImage = false
            vm.importSignatureFromUri(uri, uiState.isDrawingInitials) { bmp ->
                if (bmp != null) {
                    val targetField = uiState.pendingSignatureField
                    if (targetField != null) {
                        uiState.pendingSignatureField = null
                        uiState.showFillSignPicker = false
                        val rect = computeSignatureFieldPlacementRect(targetField, bmp.width, bmp.height)
                        scope.launch {
                            val newId = vm.addSignaturePlacementAwait(
                                pageIndex = targetField.pageIndex,
                                bitmap = bmp,
                                x = rect.left,
                                y = rect.top,
                                width = rect.width(),
                                height = rect.height(),
                            )
                            if (newId != null) {
                                uiState.trackedSignatureImageIds = uiState.trackedSignatureImageIds + newId
                            }
                        }
                    } else {
                        uiState.activePlacedSignature = bmp
                    }
                } else {
                    uiState.pendingSignatureField = null
                }
            }
        } else if (replace != null) {
            vm.replaceImage(replace, uri)
            uiState.pendingReplace = null
        } else if (uiState.pendingAddImage) {
            val activePage = viewportController.currentPageState.value
            val info = editor.session?.pageInfo(activePage)
            if (info != null) {
                uiState.pendingAutoSelectImagePage = activePage
                uiState.pendingAutoSelectImageKnownIds = editor.imageBlocks
                    .asSequence()
                    .filter { it.pageIndex == activePage }
                    .map { it.id }
                    .toSet()
                vm.addImage(
                    pageIndex = activePage,
                    uri = uri,
                    centerX = info.widthPt / 2f,
                    centerY = info.heightPt * 0.36f,
                    maxWidth = info.widthPt * 0.62f,
                    onFailed = {
                        uiState.pendingAutoSelectImagePage = null
                        uiState.pendingAutoSelectImageKnownIds = emptySet()
                    },
                )
            }
            uiState.pendingAddImage = false
        }
    }

    val keyboardController = LocalSoftwareKeyboardController.current

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri ->
        val wasFallback = uiState.pendingExportIsFallback
        val shouldCloseAfter = uiState.pendingCloseAfterExport
        uiState.pendingExportIsFallback = false
        uiState.pendingCloseAfterExport = false
        val targetDoc = vm.editor.value.doc ?: doc
        if (uri != null) {
            vm.exportEditor(uri) { ok ->
                if (ok && targetDoc != null) {
                    if (wasFallback && (targetDoc.sourceUri.isNullOrBlank() || !targetDoc.sourceWritable)) {
                        val writable = com.mattar.app.MainActivity.takePersistableUriPermissionAndCheckWritable(context, uri)
                        vm.linkDocumentSourceUri(targetDoc.id, uri, writable = writable)
                    }
                }
                if (shouldCloseAfter) {
                    keyboardController?.hide()
                    vm.closeEditor()
                    onBack()
                }
            }
        } else {
            if (wasFallback && targetDoc != null) {
                vm.notify(UiText.StringResource(R.string.viewer_saved_in_library_tap_save, targetDoc.name))
            }
            if (shouldCloseAfter) {
                keyboardController?.hide()
                vm.closeEditor()
                onBack()
            }
        }
    }

    val inlineSearch = rememberDocumentSearch(
        query = if (uiState.showInlineSearch) uiState.inlineSearchQuery else "",
        matchCase = uiState.inlineSearchMatchCase,
        version = editor.version,
        matchWholeWord = uiState.inlineSearchMatchWholeWord,
        search = vm::searchPage,
        isReady = !editor.isLoading && editor.pageCount > 0,
        hydrationRevision = if (editor.isEditorHydrated) 1 else 0,
    )
    val inlineHits = inlineSearch.page.hits
    ViewerSideEffects(
        vm = vm,
        editor = editor,
        profile = profile,
        doc = doc,
        uiState = uiState,
        listState = listState,
        viewportController = viewportController,
        contentEditingCoordinator = contentEditingCoordinator,
        inlineSearch = inlineSearch,
        initialPage = initialPage,
        initialSearchQuery = initialSearchQuery,
        initialDocId = initialDocId,
    )

    fun jumpToPage(page: Int) {
        viewportController.animateScrollToPage(page)
    }

    fun jumpToPageWithHistory(page: Int) {
        val activePage = viewportController.currentPageState.value
        if (page != activePage) {
            viewportController.recordJumpOrigin(activePage)
        }
        viewportController.animateScrollToPage(page)
    }

    fun applyModeTransition(
        targetMode: EditorMode,
        preservedSelection: ViewerAnnotationSelection? = null,
        preserveActiveFormDraft: Boolean = false,
    ) {
        applyViewerModeTransitionState(
            uiState = uiState,
            targetMode = targetMode,
            preservedSelection = preservedSelection,
            coordinator = contentEditingCoordinator,
            preserveActiveFormDraft = preserveActiveFormDraft,
        )
        vm.setMode(targetMode, currentPage = viewportController.currentPageState.value)
    }

    fun hasDirtyActiveFormDraft(): Boolean {
        val activeName = uiState.activeFormFieldName ?: return false
        val field = vm.editor.value.formFields.firstOrNull { it.fullyQualifiedName == activeName } ?: return false
        return !field.isCheckbox &&
            !field.isRadio &&
            !field.isChoice &&
            uiState.activeFormDraftText != field.value
    }

    suspend fun flushActiveFormFieldAwait(clearSelection: Boolean = true): Boolean {
        val activeName = uiState.activeFormFieldName ?: return true
        val field = vm.editor.value.formFields.firstOrNull { it.fullyQualifiedName == activeName }
        val ok = if (field != null &&
            !field.isCheckbox &&
            !field.isRadio &&
            !field.isChoice &&
            uiState.activeFormDraftText != field.value
        ) {
            vm.fillAcroFormFieldAwait(field.fullyQualifiedName, uiState.activeFormDraftText)
        } else {
            true
        }
        if (ok && clearSelection) {
            uiState.clearActiveFormDraft()
        }
        return ok
    }

    suspend fun commitPendingFormMarkDraftIfPresentAwait(): Boolean {
        val draft = uiState.pendingFormMarkDraft ?: return true
        uiState.pendingFormMarkDraft = null
        val newId = vm.addFormMarkAwait(
            pageIndex = draft.pageIndex,
            markType = draft.markType,
            text = draft.text,
            x = draft.xPt,
            y = draft.yPt,
            fontSize = draft.sizePt,
            color = draft.colorArgb,
        )
        if (newId != null) {
            uiState.trackedFormMarkIds = uiState.trackedFormMarkIds + newId
        }
        return true
    }

    fun commitPendingFormMarkDraftIfPresent() {
        if (uiState.pendingFormMarkDraft != null) {
            scope.launch {
                saveMutex.withLock {
                    commitPendingFormMarkDraftIfPresentAwait()
                }
            }
        }
    }

    suspend fun flushPendingEditsAwait(): Boolean = saveMutex.withLock {
        val formOk = flushActiveFormFieldAwait(clearSelection = true)
        val markOk = commitPendingFormMarkDraftIfPresentAwait()
        val draftOk = commitNewTextDraftIfPresentAwait()
        val editOk = contentEditingCoordinator.finishEditing().await()
        formOk && markOk && draftOk && editOk
    }

    suspend fun commitAndSavePendingEditsAwait(): Boolean = saveMutex.withLock {
        val saved = commitPendingAndSave(
            coordinator = contentEditingCoordinator,
            commitDraft = {
                flushActiveFormFieldAwait(clearSelection = true) &&
                    commitPendingFormMarkDraftIfPresentAwait() &&
                    commitNewTextDraftIfPresentAwait()
            },
            isDirty = { vm.editor.value.dirty },
            saveDocument = {
                vm.saveEditorDetailedAwait(silent = true).savedLocally
            },
            forceSaveEvenIfClean = false,
        )
        saved == OrderedSaveResult.Saved || saved == OrderedSaveResult.NothingToSave
    }

    val latestAutoSaveEnabled by rememberUpdatedState(profile.autoSaveEnabled)

    DisposableEffect(vm) {
        val draftHook: suspend () -> Boolean = {
            withContext(Dispatchers.Main.immediate) {
                saveMutex.withLock {
                    val formOk = flushActiveFormFieldAwait(clearSelection = true)
                    val draftOk = commitNewTextDraftIfPresentAwait()
                    val editOk = contentEditingCoordinator.finishEditing().await()
                    formOk && draftOk && editOk
                }
            }
        }
        vm.registerDraftCommitHook(draftHook)
        onDispose {
            vm.unregisterDraftCommitHook(draftHook)
        }
    }

    fun dirtyTabDocIds(): List<String> {
        val activeId = vm.editor.value.doc?.id
        val hasUnsavedDraft = uiState.newTextDraft?.text?.isNotBlank() == true || hasDirtyActiveFormDraft()
        val activeDirty = shouldGuardViewerClose(
            dirty = vm.editor.value.dirty,
            hasUnsavedCoordinatorChanges = contentEditingCoordinator.hasUnsavedChanges(),
            hasUnsavedDraft = hasUnsavedDraft,
        )
        val tabs = vm.openTabs.value
        if (tabs.isEmpty()) {
            return if (activeDirty && activeId != null) listOf(activeId) else emptyList()
        }
        return tabs.mapNotNull { tab ->
            val isTabDirty = if (tab.docId == activeId) activeDirty else tab.dirty
            tab.docId.takeIf { isTabDirty }
        }
    }

    fun requestCloseTab(tabDocId: String) {
        val tabs = vm.openTabs.value
        val tab = tabs.firstOrNull { it.docId == tabDocId }
        val isLastTab = tabs.size <= 1
        val isActive = tabDocId == vm.editor.value.doc?.id
        val hasUnsavedDraft = isActive && (uiState.newTextDraft?.text?.isNotBlank() == true || hasDirtyActiveFormDraft())
        val tabDirty = if (isActive) {
            shouldGuardViewerClose(
                dirty = vm.editor.value.dirty,
                hasUnsavedCoordinatorChanges = contentEditingCoordinator.hasUnsavedChanges(),
                hasUnsavedDraft = hasUnsavedDraft,
            )
        } else {
            tab?.dirty == true
        }
        if (!tabDirty) {
            scope.launch {
                saveMutex.withLock {
                    val closed = vm.closeTabAwait(tabDocId, flushAutoSave = false)
                    if (closed && isLastTab) {
                        keyboardController?.hide()
                        onBack()
                    }
                }
            }
            return
        }
        val tabName = tab?.doc?.name ?: vm.editor.value.doc?.name.orEmpty()
        if (latestAutoSaveEnabled) {
            scope.launch {
                saveMutex.withLock {
                    uiState.isSaving = true
                    try {
                        val preOk = if (isActive) {
                            val formOk = flushActiveFormFieldAwait(clearSelection = true)
                            val draftOk = commitNewTextDraftIfPresentAwait()
                            val editOk = contentEditingCoordinator.finishEditing().await()
                            formOk && draftOk && editOk
                        } else {
                            true
                        }
                        val saveOk = preOk && vm.saveTabAwait(tabDocId).savedLocally
                        if (saveOk) {
                            val closed = vm.closeTabAwait(tabDocId, flushAutoSave = false)
                            if (closed && isLastTab) {
                                keyboardController?.hide()
                                onBack()
                            }
                        } else {
                            uiState.pendingUnsavedAction = PendingUnsavedAction.CloseSingleTab(
                                docId = tabDocId,
                                docName = tabName,
                                isLastTab = isLastTab,
                            )
                            uiState.showUnsaved = true
                        }
                    } finally {
                        uiState.isSaving = false
                    }
                }
            }
        } else {
            uiState.pendingUnsavedAction = PendingUnsavedAction.CloseSingleTab(
                docId = tabDocId,
                docName = tabName,
                isLastTab = isLastTab,
            )
            uiState.showUnsaved = true
        }
    }

    fun computeShouldGuardViewerClose(): Boolean {
        val currentEditor = vm.editor.value
        val activeId = currentEditor.doc?.id
        val hasUnsavedDraft = uiState.newTextDraft?.text?.isNotBlank() == true || hasDirtyActiveFormDraft()
        val hasDirtyParkedTabs = vm.openTabs.value.any { it.docId != activeId && it.dirty }
        return shouldGuardViewerClose(
            dirty = currentEditor.dirty,
            hasUnsavedCoordinatorChanges = contentEditingCoordinator.hasUnsavedChanges(),
            hasUnsavedDraft = hasUnsavedDraft,
            hasDirtyParkedTabs = hasDirtyParkedTabs,
        )
    }

    fun requestClose() {
        val activeId = vm.editor.value.doc?.id
        if (computeShouldGuardViewerClose()) {
            val dirtyIds = dirtyTabDocIds()
            if (latestAutoSaveEnabled) {
                scope.launch {
                    saveMutex.withLock {
                        uiState.isSaving = true
                        try {
                            val formOk = flushActiveFormFieldAwait(clearSelection = true)
                            val draftOk = commitNewTextDraftIfPresentAwait()
                            val editOk = contentEditingCoordinator.finishEditing().await()
                            val batchResult = if (formOk && draftOk && editOk) {
                                vm.saveAllDirtyTabsAwait()
                            } else {
                                com.mattar.app.features.BatchSaveTabsResult(
                                    failedDocErrors = mapOf((activeId ?: "") to "Couldn't apply pending edits"),
                                )
                            }
                            if (batchResult.allSaved) {
                                keyboardController?.hide()
                                vm.closeEditor(flushAutoSave = false)
                                onBack()
                            } else {
                                val remainingDirty = dirtyTabDocIds().ifEmpty {
                                    batchResult.failedDocErrors.keys.filter { it.isNotEmpty() }
                                }
                                uiState.pendingUnsavedAction = PendingUnsavedAction.CloseViewer(remainingDirty)
                                uiState.showUnsaved = true
                            }
                        } finally {
                            uiState.isSaving = false
                        }
                    }
                }
            } else {
                uiState.pendingUnsavedAction = PendingUnsavedAction.CloseViewer(dirtyIds)
                uiState.showUnsaved = true
            }
        } else {
            vm.closeEditor()
            onBack()
        }
    }

    val clipboard = LocalClipboard.current
    val screenReaderOn = rememberAccessibleInputEnabled()
    val activeBlock = contentSelection.selectedText ?: uiState.selectedText
    var showAccessibleEditor by remember(activeBlock?.id) { mutableStateOf(screenReaderOn && contentSelection.isEditingInPlace) }
    LaunchedEffect(screenReaderOn, contentSelection.isEditingInPlace, activeBlock?.id) {
        if (screenReaderOn && contentSelection.isEditingInPlace && activeBlock != null) {
            showAccessibleEditor = true
        }
    }

    fun enterMode(
        targetMode: EditorMode,
        preservedSelection: ViewerAnnotationSelection? = null,
    ) {
        scope.launch {
            saveMutex.withLock {
                val formOk = flushActiveFormFieldAwait(clearSelection = true)
                val markOk = commitPendingFormMarkDraftIfPresentAwait()
                val draftOk = commitNewTextDraftIfPresentAwait()
                val editOk = contentEditingCoordinator.finishEditing().await()
                if (formOk && markOk && draftOk && editOk) {
                    applyModeTransition(
                        targetMode = targetMode,
                        preservedSelection = preservedSelection,
                    )
                }
            }
        }
    }

    fun requestExitEditMode() {
        val hasUnsavedDraft = uiState.newTextDraft?.text?.isNotBlank() == true ||
            uiState.pendingFormMarkDraft != null ||
            hasDirtyActiveFormDraft()
        if (vm.editor.value.dirty || contentEditingCoordinator.hasUnsavedChanges() || hasUnsavedDraft) {
            if (latestAutoSaveEnabled) {
                scope.launch {
                    saveMutex.withLock {
                        uiState.isSaving = true
                        try {
                            val formOk = flushActiveFormFieldAwait(clearSelection = true)
                            val markOk = commitPendingFormMarkDraftIfPresentAwait()
                            val draftOk = commitNewTextDraftIfPresentAwait()
                            val editOk = contentEditingCoordinator.finishEditing().await()
                            val saveOk = if (formOk && markOk && draftOk && editOk) {
                                if (vm.editor.value.dirty) vm.saveEditorAwait(silent = true) else true
                            } else {
                                false
                            }
                            if (saveOk) {
                                keyboardController?.hide()
                                applyModeTransition(EditorMode.Read)
                            } else {
                                uiState.pendingUnsavedAction = PendingUnsavedAction.ExitReadMode
                                uiState.showUnsaved = true
                            }
                        } finally {
                            uiState.isSaving = false
                        }
                    }
                }
            } else {
                uiState.pendingUnsavedAction = PendingUnsavedAction.ExitReadMode
                uiState.showUnsaved = true
            }
        } else {
            enterMode(EditorMode.Read)
        }
    }

    fun performOrderedSave(
        exitToReadMode: Boolean,
        closeAfterSave: Boolean = false,
        forceSaveEvenIfClean: Boolean = false,
    ) {
        scope.launch {
            saveMutex.withLock {
                uiState.isSaving = true
                var saveDetail: SaveEditorResult? = null
                val preSaveDoc = vm.editor.value.doc ?: doc
                val isUnlinkedManualSave = forceSaveEvenIfClean && preSaveDoc?.sourceUri.isNullOrBlank()
                try {
                    when (
                        commitPendingAndSave(
                            coordinator = contentEditingCoordinator,
                            commitDraft = {
                                flushActiveFormFieldAwait(clearSelection = true) &&
                                    commitPendingFormMarkDraftIfPresentAwait() &&
                                    commitNewTextDraftIfPresentAwait()
                            },
                            isDirty = { vm.editor.value.dirty },
                            saveDocument = {
                                val detail = vm.saveEditorDetailedAwait(
                                    silent = isUnlinkedManualSave && !closeAfterSave,
                                )
                                saveDetail = detail
                                detail.savedLocally
                            },
                            forceSaveEvenIfClean = forceSaveEvenIfClean,
                        )
                    ) {
                        OrderedSaveResult.Saved,
                        OrderedSaveResult.NothingToSave,
                        -> {
                            uiState.selectedText = null
                            val postSaveDoc = vm.editor.value.doc ?: doc
                            val needsDestinationPicker = shouldPromptDestinationOnSave(
                                forceSaveEvenIfClean = forceSaveEvenIfClean,
                                needsSaveAsFallback = saveDetail?.needsSaveAsFallback == true,
                                sourceUri = postSaveDoc?.sourceUri,
                                sourceWritable = postSaveDoc?.sourceWritable == true,
                            )
                            if (needsDestinationPicker) {
                                uiState.pendingExportIsFallback = true
                                uiState.pendingCloseAfterExport = closeAfterSave
                                exportLauncher.launch(defaultExportFileName(postSaveDoc?.name ?: "Document.pdf"))
                                if (!closeAfterSave && exitToReadMode) {
                                    keyboardController?.hide()
                                    applyModeTransition(EditorMode.Read)
                                }
                            } else if (closeAfterSave) {
                                keyboardController?.hide()
                                vm.closeEditor()
                                onBack()
                            } else if (exitToReadMode) {
                                keyboardController?.hide()
                                applyModeTransition(EditorMode.Read)
                            }
                        }
                        OrderedSaveResult.CommitFailed,
                        OrderedSaveResult.SaveFailed,
                        -> {
                            // Keep active edits and dirty flag intact so the user can fix or retry Save.
                        }
                    }
                } finally {
                    uiState.isSaving = false
                }
            }
        }
    }

    val isEditingTextInPlace = contentSelection.isEditingInPlace && activeBlock != null
    val hasDirtyFormDraft = rememberHasDirtyFormDraft(
        uiState = uiState,
        formFields = editor.formFields,
    )
    val shouldGuardClose = shouldGuardViewerClose(
        dirty = editor.dirty,
        hasUnsavedCoordinatorChanges = contentSelection.hasUnsavedChanges || contentEditingCoordinator.hasUnsavedChanges(),
        hasUnsavedDraft = uiState.newTextDraft?.text?.isNotBlank() == true || hasDirtyFormDraft,
        hasDirtyParkedTabs = openTabs.any { it.docId != doc?.id && it.dirty },
    )
    val viewerBackProgress = remember { androidx.compose.animation.core.Animatable(0f) }
    ViewerBackNavigationHandler(
        editor = editor,
        uiState = uiState,
        contentEditingCoordinator = contentEditingCoordinator,
        isEditingTextInPlace = isEditingTextInPlace,
        shouldGuardClose = shouldGuardClose,
        saveMutex = saveMutex,
        scope = scope,
        viewerBackProgress = viewerBackProgress,
        onFlushActiveFormField = { clearSelection -> flushActiveFormFieldAwait(clearSelection) },
        onCommitNewTextDraftIfPresent = ::commitNewTextDraftIfPresent,
        onRequestExitEditMode = ::requestExitEditMode,
        onRequestClose = ::requestClose,
    )
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            readAloudController.shutdown()
            vm.closeEditor()
        }
    }

    val session = editor.session
    if (editor.isLoading || (editor.requiresPassword && doc != null) || editor.error != null || doc == null || session == null) {
        ViewerStatusOverlay(
            vm = vm,
            editor = editor,
            doc = doc,
            onBack = onBack,
            modifier = modifier,
        )
        return
    }
    val pageCount = editor.pageCount

    val hasAnyUnsavedChanges = editor.dirty ||
        contentSelection.hasUnsavedChanges ||
        uiState.newTextDraft?.text?.isNotBlank() == true ||
        hasDirtyFormDraft

    val editingBlock = if (editor.mode == EditorMode.Edit && contentSelection.isEditingInPlace) activeBlock else null
    val activeNewTextDraft = uiState.newTextDraft
    val draftCanUndo = remember(activeNewTextDraft?.id, uiState.draftHistoryRevision) { draftHistory.canUndo }
    val draftCanRedo = remember(activeNewTextDraft?.id, uiState.draftHistoryRevision) { draftHistory.canRedo }
    val topBarCanUndo = editor.canUndo ||
        hasDirtyFormDraft ||
        (editingBlock != null && contentSelection.canUndoInSession) ||
        (activeNewTextDraft != null && draftCanUndo)
    val topBarCanRedo = (editingBlock != null && contentSelection.canRedoInSession) ||
        (activeNewTextDraft != null && draftCanRedo) ||
        (editingBlock == null && activeNewTextDraft == null && editor.canRedo)
    val isFormattingDocked = editingBlock != null || activeNewTextDraft != null
    val showScrubber = shouldShowViewportScrubber(isFormattingDocked = isFormattingDocked)
    val navBarBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val scrubberBottomInset = when {
        isFormattingDocked -> 12.dp
        editor.mode != EditorMode.Read -> 112.dp + navBarBottomPadding
        else -> 92.dp + navBarBottomPadding
    }
    val contextualTextActions: List<ContextualMenuAction> = when {
        editingBlock != null -> listOf(
            ContextualMenuAction(
                label = stringResource(R.string.viewer_text_action_done_editing),
                onClick = {
                    keyboardController?.hide()
                    scope.launch {
                        if (contentEditingCoordinator.finishEditing().await()) {
                            uiState.selectedText = null
                        }
                    }
                },
            ),
            ContextualMenuAction(
                label = stringResource(R.string.tools_ocr_copy_text_cd),
                onClick = {
                    val live = contentEditingCoordinator.selectionState.value.liveText
                    val textToCopy = if (live.isNotEmpty()) live else editingBlock.text
                    scope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("PDF text", textToCopy)))
                        vm.notify(UiText.StringResource(R.string.viewer_copied_text))
                    }
                },
            ),
            ContextualMenuAction(
                label = stringResource(R.string.viewer_text_action_text_editor),
                onClick = { showAccessibleEditor = true },
            ),
            ContextualMenuAction(
                label = stringResource(R.string.viewer_text_action_delete_block),
                destructive = true,
                onClick = {
                    keyboardController?.hide()
                    vm.deleteTextBlock(editingBlock)
                    contentEditingCoordinator.cancelEditing()
                    uiState.selectedText = null
                },
            ),
            ContextualMenuAction(
                label = stringResource(R.string.viewer_text_action_discard_changes),
                destructive = true,
                onClick = {
                    keyboardController?.hide()
                    contentEditingCoordinator.discardEditing()
                    uiState.selectedText = null
                },
            ),
        )
        activeNewTextDraft != null -> listOf(
            ContextualMenuAction(
                label = stringResource(R.string.viewer_text_action_place_text),
                onClick = {
                    keyboardController?.hide()
                    scope.launch {
                        val ok = saveMutex.withLock { commitNewTextDraftIfPresentAwait() }
                        if (ok && editor.mode == EditorMode.Edit && editor.editTool == EditTool.Text) {
                            vm.setEditTool(EditTool.Select)
                        }
                    }
                },
            ),
            ContextualMenuAction(
                label = stringResource(R.string.viewer_text_action_discard_text),
                destructive = true,
                onClick = {
                    keyboardController?.hide()
                    uiState.newTextDraft = null
                },
            ),
        )
        else -> emptyList()
    }

    val reducedMotion = LocalReducedMotion.current
    val motion = MaterialTheme.motionScheme
    val topBarVisible = editor.mode != EditorMode.Read || uiState.readChromeVisible
    val showDocumentTabStrip = openTabs.size >= 2
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topBarClearance = statusBarTop + if (showDocumentTabStrip) 112.dp else 64.dp
    val topChromeEnter = if (reducedMotion) {
        fadeIn(animationSpec = motion.fastEffectsSpec())
    } else {
        slideInVertically(
            initialOffsetY = { -it },
            animationSpec = motion.fastSpatialSpec(),
        ) + fadeIn(animationSpec = motion.fastEffectsSpec())
    }
    val topChromeExit = if (reducedMotion) {
        fadeOut(animationSpec = motion.fastEffectsSpec())
    } else {
        slideOutVertically(
            targetOffsetY = { -it },
            animationSpec = motion.fastSpatialSpec(),
        ) + fadeOut(animationSpec = motion.fastEffectsSpec())
    }
    val bottomChromeEnter = if (reducedMotion) {
        fadeIn(animationSpec = motion.fastEffectsSpec())
    } else {
        slideInVertically(
            initialOffsetY = { it },
            animationSpec = motion.fastSpatialSpec(),
        ) + fadeIn(animationSpec = motion.fastEffectsSpec())
    }
    val bottomChromeExit = if (reducedMotion) {
        fadeOut(animationSpec = motion.fastEffectsSpec())
    } else {
        slideOutVertically(
            targetOffsetY = { it },
            animationSpec = motion.fastSpatialSpec(),
        ) + fadeOut(animationSpec = motion.fastEffectsSpec())
    }

    val viewerDensity = LocalDensity.current
    val availablePopoverMaxHeight = if (uiState.viewerContainerHeightDp > 0.dp) {
        (uiState.viewerContainerHeightDp - topBarClearance - 116.dp).coerceAtLeast(160.dp)
    } else {
        360.dp
    }

    val viewerActions = remember(vm, editor, uiState, doc, session) {
        ViewerScreenActions(
            jumpToPage = ::jumpToPage,
            jumpToPageWithHistory = ::jumpToPageWithHistory,
            enterModeImpl = ::enterMode,
            applyModeTransitionImpl = ::applyModeTransition,
            requestClose = ::requestClose,
            requestCloseTab = ::requestCloseTab,
            requestExitEditMode = ::requestExitEditMode,
            performOrderedSaveImpl = { exitToRead, closeAfter, forceClean ->
                performOrderedSave(
                    exitToReadMode = exitToRead,
                    closeAfterSave = closeAfter,
                    forceSaveEvenIfClean = forceClean,
                )
            },
            commitNewTextDraftIfPresent = ::commitNewTextDraftIfPresent,
            commitNewTextDraftIfPresentAwait = ::commitNewTextDraftIfPresentAwait,
            commitPendingFormMarkDraftIfPresent = ::commitPendingFormMarkDraftIfPresent,
            commitPendingFormMarkDraftIfPresentAwait = ::commitPendingFormMarkDraftIfPresentAwait,
            flushActiveFormFieldAwaitImpl = ::flushActiveFormFieldAwait,
            flushPendingEditsAwait = ::flushPendingEditsAwait,
            commitAndSavePendingEditsAwait = ::commitAndSavePendingEditsAwait,
            placeNewTextDraftImpl = ::placeNewTextDraft,
            dirtyTabDocIds = ::dirtyTabDocIds,
            launchImagePicker = {
                imagePicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            },
            launchExport = { fileName -> exportLauncher.launch(fileName) },
        )
    }

    val isTextInputActive = editingBlock != null ||
        activeNewTextDraft != null ||
        uiState.activeFormFieldName != null ||
        uiState.showInlineSearch
    val hasBlockingModalOpen = showAccessibleEditor ||
        (uiState.showVectorStyle && uiState.selectedVector != null) ||
        viewerToolboxHostState.activeSheet != null ||
        uiState.showPages ||
        uiState.showOutlineBookmarks ||
        (uiState.showGoToPageDialog && editor.pageCount > 0) ||
        uiState.showOpenInNewTabPicker ||
        uiState.showViewSettings ||
        uiState.showComments ||
        uiState.showSignaturePad ||
        uiState.showFillSignPicker ||
        uiState.showStampPicker ||
        uiState.showStickyNote ||
        uiState.showMetadata ||
        uiState.showUnsaved ||
        uiState.showFillAcroForm ||
        uiState.showClearFormConfirm ||
        uiState.showShareOptions ||
        uiState.pendingExternalLinkUri != null ||
        uiState.editingMarkupForNote != null ||
        uiState.pendingRedactArea != null ||
        uiState.pendingRedactBlock != null
    val isReflowMode = com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode) ==
        com.mattar.app.model.PdfViewLayoutMode.REFLOW

    Box(
        modifier = modifier
            .fillMaxSize()
            .viewerKeyboardShortcuts(
                contextProvider = {
                    ViewerKeyboardShortcutContext(
                        isTextInputActive = isTextInputActive,
                        hasBlockingModalOpen = hasBlockingModalOpen,
                        isReflowMode = isReflowMode,
                        isInlineSearchOpen = uiState.showInlineSearch,
                        hasAnyUnsavedChanges = hasAnyUnsavedChanges,
                        canUndo = topBarCanUndo,
                        canRedo = topBarCanRedo,
                        pageCount = editor.pageCount,
                        openTabCount = openTabs.size,
                    )
                },
                onAction = { action ->
                    when (action) {
                        ViewerKeyboardAction.OpenSearch -> {
                            uiState.showInlineSearch = true
                            if (editor.mode == EditorMode.Read) {
                                uiState.readChromeVisible = true
                            }
                        }
                        ViewerKeyboardAction.CloseSearch -> {
                            uiState.showInlineSearch = false
                            uiState.inlineSearchQuery = ""
                        }
                        ViewerKeyboardAction.Save -> {
                            performOrderedSave(
                                exitToReadMode = false,
                                closeAfterSave = false,
                                forceSaveEvenIfClean = false,
                            )
                        }
                        ViewerKeyboardAction.Undo -> {
                            scope.launch {
                                saveMutex.withLock {
                                    vm.undoAwait()
                                }
                            }
                        }
                        ViewerKeyboardAction.Redo -> {
                            scope.launch {
                                saveMutex.withLock {
                                    vm.redoAwait()
                                }
                            }
                        }
                        ViewerKeyboardAction.ZoomIn -> {
                            viewportController.animateZoom(
                                (viewportController.zoomState.value + 0.25f)
                                    .coerceAtMost(com.mattar.app.pdf.TiledPageLayout.MAX_ZOOM_RESTING),
                            )
                        }
                        ViewerKeyboardAction.ZoomOut -> {
                            viewportController.animateZoom(
                                (viewportController.zoomState.value - 0.25f).coerceAtLeast(1.0f),
                            )
                        }
                        ViewerKeyboardAction.ResetZoom -> {
                            viewportController.resetZoom()
                        }
                        ViewerKeyboardAction.PreviousPage -> {
                            resolveShortcutTargetPage(
                                currentPage = viewportController.currentPageState.value,
                                pageCount = editor.pageCount,
                                delta = -1,
                            )?.let(::jumpToPage)
                        }
                        ViewerKeyboardAction.NextPage -> {
                            resolveShortcutTargetPage(
                                currentPage = viewportController.currentPageState.value,
                                pageCount = editor.pageCount,
                                delta = 1,
                            )?.let(::jumpToPage)
                        }
                        ViewerKeyboardAction.FirstPage -> {
                            if (editor.pageCount > 0) {
                                jumpToPage(0)
                            }
                        }
                        ViewerKeyboardAction.LastPage -> {
                            if (editor.pageCount > 0) {
                                jumpToPage(editor.pageCount - 1)
                            }
                        }
                        ViewerKeyboardAction.NextTab -> {
                            resolveAdjacentTabDocId(
                                tabDocIds = openTabs.map { it.docId },
                                activeDocId = doc.id,
                                delta = 1,
                            )?.let { vm.switchToTab(it) }
                        }
                        ViewerKeyboardAction.PreviousTab -> {
                            resolveAdjacentTabDocId(
                                tabDocIds = openTabs.map { it.docId },
                                activeDocId = doc.id,
                                delta = -1,
                            )?.let { vm.switchToTab(it) }
                        }
                        ViewerKeyboardAction.CloseTab -> {
                            requestCloseTab(doc.id)
                        }
                    }
                },
            )
            .onSizeChanged { size ->
                uiState.viewerContainerHeightDp = with(viewerDensity) { size.height.toDp() }
            }
            .predictiveBackTransform(
                progressProvider = { viewerBackProgress.value },
                swipeEdgeProvider = { uiState.viewerBackEdge },
            )
            .background(MaterialTheme.colorScheme.surfaceContainer),
    ) {
        ViewerDocumentCanvas(
            vm = vm,
            editor = editor,
            profile = profile,
            session = session,
            uiState = uiState,
            listState = listState,
            viewportController = viewportController,
            contentEditingCoordinator = contentEditingCoordinator,
            contentSelection = contentSelection,
            inlineSearch = inlineSearch,
            draftHistory = draftHistory,
            saveMutex = saveMutex,
            scope = scope,
            actions = viewerActions,
            editingBlock = editingBlock,
            activeNewTextDraft = activeNewTextDraft,
            isFormattingDocked = isFormattingDocked,
            showScrubber = showScrubber,
            topBarVisible = topBarVisible,
            topBarClearance = topBarClearance,
            statusBarTop = statusBarTop,
            navBarBottomPadding = navBarBottomPadding,
            scrubberBottomInset = scrubberBottomInset,
            screenReaderOn = screenReaderOn,
            onShowAccessibleEditor = { showAccessibleEditor = true },
        )

        ViewerTopChrome(
            vm = vm,
            editor = editor,
            profile = profile,
            doc = doc,
            openTabs = openTabs,
            uiState = uiState,
            viewerToolboxHostState = viewerToolboxHostState,
            contentEditingCoordinator = contentEditingCoordinator,
            inlineSearch = inlineSearch,
            draftHistory = draftHistory,
            saveMutex = saveMutex,
            scope = scope,
            actions = viewerActions,
            editingBlock = editingBlock,
            activeNewTextDraft = activeNewTextDraft,
            hasAnyUnsavedChanges = hasAnyUnsavedChanges,
            topBarVisible = topBarVisible,
            showDocumentTabStrip = showDocumentTabStrip,
            topBarCanUndo = topBarCanUndo,
            topBarCanRedo = topBarCanRedo,
            contextualTextActions = contextualTextActions,
            topChromeEnter = topChromeEnter,
            topChromeExit = topChromeExit,
            onReadAloud = if (editor.mode == EditorMode.Read) {
                {
                    uiState.clearReadSelection()
                    readAloudController.start(
                        startPageIndex = viewportController.currentPageState.value,
                        pageCount = pageCount,
                    )
                }
            } else {
                null
            },
        )

        ViewerModeChrome(
            vm = vm,
            editor = editor,
            uiState = uiState,
            viewportController = viewportController,
            contentEditingCoordinator = contentEditingCoordinator,
            contentSelection = contentSelection,
            actions = viewerActions,
            isFormattingDocked = isFormattingDocked,
            readAloudState = readAloudState,
            readAloudController = readAloudController,
            availablePopoverMaxHeight = availablePopoverMaxHeight,
            bottomChromeEnter = bottomChromeEnter,
            bottomChromeExit = bottomChromeExit,
        )
    }

    ViewerSheetsHost(
        vm = vm,
        editor = editor,
        profile = profile,
        doc = doc,
        session = session,
        libraryDocuments = libraryDocuments,
        uiState = uiState,
        viewerToolboxHostState = viewerToolboxHostState,
        viewportController = viewportController,
        contentEditingCoordinator = contentEditingCoordinator,
        contentSelection = contentSelection,
        saveMutex = saveMutex,
        scope = scope,
        actions = viewerActions,
        editingBlock = editingBlock,
        showAccessibleEditor = showAccessibleEditor,
        onShowAccessibleEditorChange = { showAccessibleEditor = it },
        onBack = onBack,
        onOpenDocument = onOpenDocument,
    )
}

@Composable
internal fun AnnotateToolStrip(
    activeTool: AnnotateTool,
    highlighterColor: Int,
    penColor: Int,
    underlineColor: Int,
    strikeoutColor: Int,
    shapeColor: Int,
    onSelectTool: (tool: AnnotateTool, toggleStyleIfSame: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    freeTextColor: Int = com.mattar.app.designsystem.theme.MattarEditorSwatches.Ink,
    hasCompanionTuneButton: Boolean = true,
) {
    val isHighlightGroup = activeTool == AnnotateTool.Highlight || activeTool == AnnotateTool.Highlighter
    val isShape = activeTool in listOf(
        AnnotateTool.Shape,
        AnnotateTool.Rectangle,
        AnnotateTool.Circle,
        AnnotateTool.Arrow,
        AnnotateTool.Line,
    )
    // 4 visible 48.dp tools (202.dp) when Tune button is shown; 5 visible tools (252.dp) when Tune is hidden so Stamp's CircleShape never clips.
    val scrollState = rememberScrollState()
    val reducedMotion = LocalReducedMotion.current
    val targetStripWidth = floatingToolbarStripMaxWidth(if (hasCompanionTuneButton) 4 else 5)
    val maxStripWidth by animateDpAsState(
        targetValue = targetStripWidth,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "annotate_strip_width",
    )
    LaunchedEffect(activeTool, hasCompanionTuneButton, maxStripWidth) {
        if ((activeTool == AnnotateTool.Stamp || activeTool == AnnotateTool.Note) &&
            maxStripWidth == targetStripWidth
        ) {
            if (reducedMotion) {
                scrollState.scrollTo(scrollState.maxValue)
            } else {
                scrollState.animateScrollTo(scrollState.maxValue)
            }
        }
    }
    FloatingToolbarScrollableStrip(
        maxWidth = maxStripWidth,
        scrollState = scrollState,
        modifier = modifier.testTag("annotate_toolbar_scroll"),
    ) {
        FloatingToolbarIconButton(
            icon = MaterialSymbols.TouchApp,
            contentDescription = stringResource(R.string.viewer_tool_select_or_move_cd),
            selected = activeTool == AnnotateTool.Select,
            tag = "tool_annotate_select",
            onClick = { onSelectTool(AnnotateTool.Select, false) },
        )
        FloatingToolbarIconButton(
            icon = if (activeTool == AnnotateTool.Highlighter) MaterialSymbols.Highlight else MaterialSymbols.TextHighlight,
            contentDescription = stringResource(R.string.viewer_tool_highlight_cd),
            selected = isHighlightGroup,
            colorDotArgb = highlighterColor,
            tag = "tool_annotate_text_highlight",
            onClick = { onSelectTool(AnnotateTool.Highlight, true) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.Draw,
            contentDescription = stringResource(R.string.viewer_tool_pen_cd),
            selected = activeTool == AnnotateTool.Pen,
            colorDotArgb = penColor,
            tag = "tool_annotate_pen",
            onClick = { onSelectTool(AnnotateTool.Pen, true) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.FormatUnderlined,
            contentDescription = stringResource(R.string.viewer_format_underline_cd),
            selected = activeTool == AnnotateTool.Underline,
            colorDotArgb = underlineColor,
            tag = "tool_annotate_underline",
            onClick = { onSelectTool(AnnotateTool.Underline, true) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.FormatStrikethrough,
            contentDescription = stringResource(R.string.viewer_format_strikethrough_cd),
            selected = activeTool == AnnotateTool.Strikeout,
            colorDotArgb = strikeoutColor,
            tag = "tool_annotate_strike",
            onClick = { onSelectTool(AnnotateTool.Strikeout, true) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.InkEraser,
            contentDescription = stringResource(R.string.viewer_tool_eraser),
            selected = activeTool == AnnotateTool.Eraser,
            tag = "tool_annotate_eraser",
            onClick = { onSelectTool(AnnotateTool.Eraser, true) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.Category,
            contentDescription = stringResource(R.string.viewer_tool_shapes_cd),
            selected = isShape,
            colorDotArgb = shapeColor,
            tag = "tool_annotate_shapes",
            onClick = { onSelectTool(AnnotateTool.Shape, true) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.TextFields,
            contentDescription = stringResource(R.string.viewer_tool_freetext_cd),
            selected = activeTool == AnnotateTool.FreeText,
            colorDotArgb = freeTextColor,
            tag = "tool_annotate_freetext",
            onClick = { onSelectTool(AnnotateTool.FreeText, true) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.StickyNote2,
            contentDescription = stringResource(R.string.viewer_tool_sticky_note_cd),
            selected = activeTool == AnnotateTool.Note,
            tag = "tool_annotate_note",
            onClick = { onSelectTool(AnnotateTool.Note, false) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.Approval,
            contentDescription = stringResource(R.string.viewer_tool_stamp_cd),
            selected = activeTool == AnnotateTool.Stamp,
            tag = "tool_annotate_stamp",
            onClick = { onSelectTool(AnnotateTool.Stamp, false) },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SaveSplitButton(
    isSaving: Boolean,
    emphasized: Boolean,
    isSourceLinked: Boolean,
    isSourceWritable: Boolean,
    onSave: () -> Unit,
    onSaveCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    var menuExpanded by remember { mutableStateOf(false) }
    val containerColor = if (emphasized) scheme.primary else scheme.surfaceContainerHigh
    val contentColor = if (emphasized) scheme.onPrimary else scheme.onSurface
    val buttonColors = ButtonDefaults.buttonColors(
        containerColor = containerColor,
        contentColor = contentColor,
        disabledContainerColor = containerColor,
        disabledContentColor = contentColor,
    )
    val animatedChevronRotation by animateFloatAsState(
        targetValue = if (menuExpanded) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "save_split_chevron_rot",
    )
    val chevronRotation = if (reducedMotion) {
        if (menuExpanded) 180f else 0f
    } else {
        animatedChevronRotation
    }

    Box(
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        SplitButtonLayout(
            leadingButton = {
                SplitButtonDefaults.LeadingButton(
                    onClick = onSave,
                    enabled = !isSaving,
                    colors = buttonColors,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("viewer_save_button"),
                ) {
                    if (isSaving) {
                        MiniLoader(
                            size = 16.dp,
                            primaryColor = contentColor,
                            containerColor = Color.Transparent,
                            modifier = Modifier.testTag("viewer_save_spinner"),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = stringResource(if (isSaving) R.string.viewer_saving else R.string.common_save),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            },
            trailingButton = {
                SplitButtonDefaults.TrailingButton(
                    checked = menuExpanded,
                    onCheckedChange = { menuExpanded = it },
                    enabled = !isSaving,
                    colors = buttonColors,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("viewer_save_split_menu"),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.viewer_more_save_options_cd),
                        modifier = Modifier
                            .size(20.dp)
                            .rotate(chevronRotation),
                    )
                }
            },
        )

        MattarDropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier = Modifier.widthIn(min = 180.dp),
        ) {
            if (isSourceLinked) {
                Text(
                    text = stringResource(
                        if (isSourceWritable) {
                            R.string.viewer_saves_to_original
                        } else {
                            R.string.viewer_saves_as_new_copy
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            DropdownMenuItem(
                modifier = Modifier.testTag("viewer_save_menu_save_copy"),
                enabled = !isSaving,
                text = {
                    Text(
                        text = stringResource(R.string.viewer_save_copy),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface,
                    )
                },
                onClick = {
                    menuExpanded = false
                    onSaveCopy()
                },
            )
        }
    }
}

@Composable
internal fun DocumentTabStrip(
    tabs: List<com.mattar.app.features.DocumentTabSnapshot>,
    activeDocId: String?,
    activeTabDirty: Boolean,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onAddTab: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (tabs.size < 2) return
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    val tabRowState = rememberLazyListState()
    LaunchedEffect(activeDocId, tabs.size) {
        val activeIndex = tabs.indexOfFirst { it.docId == activeDocId }
        if (activeIndex >= 0) {
            if (reducedMotion) {
                tabRowState.scrollToItem(activeIndex)
            } else {
                tabRowState.animateScrollToItem(activeIndex)
            }
        }
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("viewer_document_tab_strip"),
        color = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        tonalElevation = 1.dp,
        shadowElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.foundation.lazy.LazyRow(
                state = tabRowState,
                modifier = Modifier
                    .weight(1f)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(
                    count = tabs.size,
                    key = { tabs[it].docId },
                ) { idx ->
                    val tab = tabs[idx]
                    val isSelected = tab.docId == activeDocId
                    val isDirty = if (isSelected) activeTabDirty else tab.dirty
                    val closeCd = stringResource(R.string.viewer_tab_close_cd, tab.doc.name)
                    val dirtyCd = stringResource(R.string.viewer_tab_dirty_cd, tab.doc.name)
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (isSelected) scheme.primaryContainer else scheme.surfaceContainerLow,
                        contentColor = if (isSelected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.small),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .widthIn(min = 48.dp)
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.Tab,
                                        onClick = { onSelectTab(tab.docId) },
                                    )
                                    .padding(start = 12.dp, end = 6.dp)
                                    .testTag("viewer_tab_${tab.docId}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (isDirty) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (isSelected) scheme.primary else scheme.tertiary)
                                            .semantics { contentDescription = dirtyCd }
                                            .testTag("viewer_tab_dirty_${tab.docId}"),
                                    )
                                }
                                Text(
                                    text = tab.doc.name,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 152.dp),
                                )
                            }
                            IconButton(
                                onClick = { onCloseTab(tab.docId) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("viewer_tab_close_${tab.docId}"),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Close,
                                    contentDescription = closeCd,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
            IconButton(
                onClick = onAddTab,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("viewer_tab_add_button"),
            ) {
                Icon(
                    imageVector = MaterialSymbols.Add,
                    contentDescription = stringResource(R.string.viewer_tab_add_cd),
                    tint = scheme.onSurface,
                )
            }
        }
    }
}

internal data class ContextualMenuAction(
    val label: String,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
internal fun EditorTopBar(
    title: String,
    mode: EditorMode,
    dirty: Boolean,
    isSaving: Boolean,
    isSourceLinked: Boolean,
    isSourceWritable: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    moreExpanded: Boolean,
    contextualActions: List<ContextualMenuAction> = emptyList(),
    autoSaveEnabled: Boolean = false,
    isAutoSaving: Boolean = false,
    hasAutoSavedInSession: Boolean = false,
    onToggleAutoSave: ((Boolean) -> Unit)? = null,
    onOpenInNewTab: (() -> Unit)? = null,
    onBack: () -> Unit,
    onTitleClick: () -> Unit,
    onExitMode: () -> Unit,
    onSaveOnly: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onMoreClick: () -> Unit,
    onMoreDismiss: () -> Unit,
    onOutlineBookmarks: () -> Unit,
    onGoToPage: () -> Unit = {},
    onComments: () -> Unit,
    onReadAloud: (() -> Unit)? = null,
    onViewSettings: () -> Unit,
    onSearchClick: () -> Unit,
    onExport: () -> Unit,
    onConvert: () -> Unit,
    onShare: () -> Unit,
    onPrint: () -> Unit = {},
    onPages: () -> Unit,
    onCrop: () -> Unit = {},
    onWatermark: () -> Unit,
    onProtect: () -> Unit,
    onClearForm: (() -> Unit)? = null,
    onMetadata: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val showCleanReadBar = mode == EditorMode.Read && !dirty && !isSaving

    @Composable
    fun MenuActionItem(
        label: String,
        enabled: Boolean = true,
        destructive: Boolean = false,
        onClick: () -> Unit,
    ) {
        val textColor = when {
            !enabled -> scheme.onSurface.copy(alpha = 0.38f)
            destructive -> scheme.error
            else -> scheme.onSurface
        }
        DropdownMenuItem(
            enabled = enabled,
            text = {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            onClick = {
                onMoreDismiss()
                onClick()
            },
        )
    }

    @Composable
    fun MoreOverflowMenu() {
        Box {
            IconButton(
                onClick = onMoreClick,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("viewer_more_button"),
            ) {
                Icon(
                    imageVector = MaterialSymbols.MoreVert,
                    contentDescription = stringResource(R.string.viewer_more_document_actions_cd),
                    tint = scheme.onSurfaceVariant,
                )
            }
            MattarDropdownMenu(
                expanded = moreExpanded,
                onDismissRequest = onMoreDismiss,
            ) {
                if (contextualActions.isNotEmpty()) {
                    contextualActions.forEach { menuAction ->
                        MenuActionItem(
                            label = menuAction.label,
                            destructive = menuAction.destructive,
                            onClick = menuAction.onClick,
                        )
                    }
                    MattarMenuDivider()
                }
                if (dirty || (mode != EditorMode.Read && autoSaveEnabled)) {
                    MenuActionItem(
                        label = stringResource(R.string.common_save),
                        enabled = !isSaving && !isAutoSaving,
                        onClick = onSaveOnly,
                    )
                    MenuActionItem(
                        label = stringResource(R.string.viewer_menu_save_as_copy),
                        enabled = !isSaving && !isAutoSaving,
                        onClick = onExport,
                    )
                    MattarMenuDivider()
                }
                if (!showCleanReadBar) {
                    MenuActionItem("Find", onClick = onSearchClick)
                }
                MenuActionItem("Go to page", onClick = onGoToPage)
                MenuActionItem("Bookmarks", onClick = onOutlineBookmarks)
                MenuActionItem("Comments", onClick = onComments)
                if (onReadAloud != null && mode == EditorMode.Read) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.viewer_menu_read_aloud),
                                style = MaterialTheme.typography.bodyLarge,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        onClick = {
                            onMoreDismiss()
                            onReadAloud()
                        },
                        modifier = Modifier.testTag("viewer_menu_read_aloud"),
                    )
                }
                MenuActionItem("View", onClick = onViewSettings)
                if (onOpenInNewTab != null) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.viewer_menu_open_in_new_tab),
                                style = MaterialTheme.typography.bodyLarge,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        onClick = {
                            onMoreDismiss()
                            onOpenInNewTab()
                        },
                        modifier = Modifier.testTag("viewer_menu_open_in_new_tab"),
                    )
                }
                if (onToggleAutoSave != null) {
                    com.mattar.app.designsystem.components.MattarSwitchMenuItem(
                        text = stringResource(R.string.viewer_menu_autosave_edits),
                        checked = autoSaveEnabled,
                        onCheckedChange = { nextChecked ->
                            onMoreDismiss()
                            onToggleAutoSave(nextChecked)
                        },
                        modifier = Modifier.testTag("viewer_menu_autosave_toggle"),
                    )
                }
                MattarMenuDivider()
                MenuActionItem("Pages", onClick = onPages)
                MenuActionItem("Crop pages", onClick = onCrop)
                MenuActionItem("Watermark", onClick = onWatermark)
                MenuActionItem("Protect", onClick = onProtect)
                if (onClearForm != null) {
                    MenuActionItem(
                        label = stringResource(R.string.viewer_menu_clear_form),
                        destructive = true,
                        onClick = onClearForm,
                    )
                }
                MattarMenuDivider()
                MenuActionItem("Convert", onClick = onConvert)
                if (!showCleanReadBar) {
                    MenuActionItem("Share", onClick = onShare)
                }
                MenuActionItem("Print", onClick = onPrint)
                MenuActionItem("Properties", onClick = onMetadata)
            }
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                isTraversalGroup = true
                traversalIndex = 0f
            },
        color = scheme.surfaceContainer,
        contentColor = scheme.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = 2.dp,
    ) {
        val topBarFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        AnimatedContent(
            targetState = showCleanReadBar,
            transitionSpec = {
                fadeIn(animationSpec = topBarFadeSpec) togetherWith
                    fadeOut(animationSpec = topBarFadeSpec)
            },
            label = "editor_top_bar_transition",
        ) { isCleanReadBar ->
            if (isCleanReadBar) {
                // Default View Mode Top Bar: Back + Title + Share + Search + More
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("viewer_back_button"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.ArrowBack,
                            contentDescription = stringResource(R.string.viewer_navigate_back_cd),
                            tint = scheme.onSurface,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .clickable(role = Role.Button, onClick = onTitleClick)
                            .padding(horizontal = 6.dp)
                            .testTag("viewer_page_indicator"),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = scheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    IconButton(
                        onClick = onShare,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Share,
                            contentDescription = stringResource(R.string.viewer_share_pdf_cd),
                            tint = scheme.onSurfaceVariant,
                        )
                    }

                    IconButton(
                        onClick = onSearchClick,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("viewer_search_button"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Search,
                            contentDescription = stringResource(R.string.viewer_find_in_document_cd),
                            tint = scheme.onSurfaceVariant,
                        )
                    }

                    MoreOverflowMenu()
                }
            } else {
                // Active Mode Top Bar: persistent Exit mode + dynamic Save split button (left) + Undo/Redo + More (right)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    IconButton(
                        onClick = if (mode == EditorMode.Read) onBack else onExitMode,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("viewer_back_button"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.ArrowBack,
                            contentDescription = stringResource(
                                if (mode == EditorMode.Read) {
                                    R.string.viewer_navigate_back_cd
                                } else {
                                    R.string.viewer_exit_mode_cd
                                },
                            ),
                            tint = scheme.onSurface,
                        )
                    }

                    if (autoSaveEnabled) {
                        val showSavingStatus = isSaving || isAutoSaving
                        val showSavedStatus = !showSavingStatus && !dirty && hasAutoSavedInSession
                        if (showSavingStatus || showSavedStatus) {
                            Row(
                                modifier = Modifier
                                    .padding(start = 6.dp)
                                    .testTag("viewer_autosave_status"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (showSavedStatus) {
                                    Icon(
                                        imageVector = MaterialSymbols.Check,
                                        contentDescription = null,
                                        tint = scheme.primary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                                Text(
                                    text = stringResource(
                                        if (showSavingStatus) {
                                            R.string.viewer_autosave_saving
                                        } else {
                                            R.string.viewer_autosave_saved
                                        },
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (showSavingStatus) scheme.onSurfaceVariant else scheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    } else {
                        val showDynamicSave = dirty || isSaving
                        val topBarSaveFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                        AnimatedVisibility(
                            visible = showDynamicSave,
                            enter = fadeIn(animationSpec = topBarSaveFadeSpec) +
                                androidx.compose.animation.expandHorizontally(expandFrom = Alignment.Start),
                            exit = fadeOut(animationSpec = topBarSaveFadeSpec) +
                                androidx.compose.animation.shrinkHorizontally(shrinkTowards = Alignment.Start),
                        ) {
                            SaveSplitButton(
                                isSaving = isSaving,
                                emphasized = true,
                                isSourceLinked = isSourceLinked,
                                isSourceWritable = isSourceWritable,
                                onSave = onSaveOnly,
                                onSaveCopy = onExport,
                                modifier = Modifier.padding(start = 2.dp),
                            )
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    // Right: Undo & Redo always visible together + 3-dot floating menu
                    IconButton(
                        onClick = onUndo,
                        enabled = canUndo && !isSaving,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("viewer_undo_button"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Undo,
                            contentDescription = stringResource(R.string.viewer_undo_last_change_cd),
                            tint = if (canUndo && !isSaving) scheme.onSurface else scheme.onSurface.copy(alpha = 0.34f),
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    IconButton(
                        onClick = onRedo,
                        enabled = canRedo && !isSaving,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("viewer_redo_button"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Redo,
                            contentDescription = stringResource(R.string.viewer_redo_change_cd),
                            tint = if (canRedo && !isSaving) scheme.onSurface else scheme.onSurface.copy(alpha = 0.34f),
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    MoreOverflowMenu()
                }
            }
        }
    }
}

private fun editorModeIcon(mode: EditorMode): ImageVector = when (mode) {
    EditorMode.Annotate -> MaterialSymbols.Draw
    EditorMode.Edit -> MaterialSymbols.Edit
    EditorMode.Sign -> MaterialSymbols.Gesture
    else -> MaterialSymbols.Edit
}

private fun editorModeMenuLabel(mode: EditorMode): String = when (mode) {
    EditorMode.Annotate -> "Annotate"
    EditorMode.Edit -> "Edit"
    EditorMode.Sign -> "Sign"
    else -> "Edit"
}

private fun editorModeSplitLabel(mode: EditorMode): String = when (mode) {
    EditorMode.Annotate -> "Annotate"
    EditorMode.Edit -> "Edit"
    EditorMode.Sign -> "Sign"
    else -> "Edit"
}

/**
 * Split button for default View Mode.
 * Leading half launches directly into the primary/last-used editing mode;
 * trailing chevron segment morphs into a circle, rotates 180°, and opens the mode list.
 */
@Composable
internal fun EditorViewSplitButton(
    primaryMode: EditorMode,
    expanded: Boolean,
    onPrimaryClick: () -> Unit,
    onToggleMenu: () -> Unit,
    onDismiss: () -> Unit,
    onSelectMode: (EditorMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    val trailingInnerRadius by animateDpAsState(
        targetValue = if (expanded) 28.dp else 6.dp,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "split_btn_inner_radius",
    )
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "split_btn_chevron_rot",
    )

    Box(
        modifier = modifier.semantics {
            isTraversalGroup = true
            traversalIndex = 3f
        },
        contentAlignment = Alignment.BottomEnd,
    ) {
        // Split Button Pair
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // Leading Primary Segment
            Surface(
                modifier = Modifier
                    .height(56.dp)
                    .testTag("viewer_edit_split_primary"),
                shape = MaterialTheme.shapes.extraLarge.copy(
                    topEnd = MaterialTheme.shapes.extraSmall.topEnd,
                    bottomEnd = MaterialTheme.shapes.extraSmall.bottomEnd,
                ),
                color = scheme.primary,
                contentColor = scheme.onPrimary,
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .springClick(onClick = onPrimaryClick)
                        .padding(start = 20.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = editorModeIcon(primaryMode),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = editorModeSplitLabel(primaryMode),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Trailing Chevron Segment (morphs into full circle & rotates 180° when expanded)
            Surface(
                modifier = Modifier
                    .height(56.dp)
                    .width(50.dp)
                    .testTag("viewer_edit_split_menu"),
                shape = MaterialTheme.shapes.extraLarge.copy(
                    topStart = CornerSize(trailingInnerRadius),
                    bottomStart = CornerSize(trailingInnerRadius),
                ),
                color = scheme.primary,
                contentColor = scheme.onPrimary,
                shadowElevation = 6.dp,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .springClick(onClick = onToggleMenu),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MaterialSymbols.KeyboardArrowDown,
                        contentDescription = stringResource(if (expanded) R.string.viewer_close_mode_menu_cd else R.string.viewer_choose_editing_mode_cd),
                        modifier = Modifier
                            .size(22.dp)
                            .rotate(chevronRotation),
                    )
                }
            }
        }

        MattarDropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
            modifier = Modifier.widthIn(min = 180.dp),
        ) {
            listOf(
                EditorMode.Annotate to "split_menu_annotate",
                EditorMode.Edit to "split_menu_edit",
                EditorMode.Sign to "split_menu_sign",
            ).forEach { (itemMode, tag) ->
                val isPrimary = itemMode == primaryMode
                DropdownMenuItem(
                    modifier = Modifier
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(
                            if (isPrimary) {
                                scheme.secondaryContainer.copy(alpha = 0.78f)
                            } else {
                                Color.Transparent
                            },
                        )
                        .testTag(tag),
                    leadingIcon = {
                        Icon(
                            imageVector = editorModeIcon(itemMode),
                            contentDescription = null,
                            tint = if (isPrimary) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    text = {
                        Text(
                            text = editorModeMenuLabel(itemMode),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isPrimary) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isPrimary) scheme.onSecondaryContainer else scheme.onSurface,
                            maxLines = 1,
                        )
                    },
                    trailingIcon = if (isPrimary) {
                        {
                            Icon(
                                imageVector = MaterialSymbols.Check,
                                contentDescription = null,
                                tint = scheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
                    onClick = { onSelectMode(itemMode) },
                )
            }
        }
    }
}

/**
 * Compact side Mode Selector beside the active Floating Toolbar.
 * Displays ONLY the selected mode's icon + an upward chevron (^).
 * Tapping opens the mode list directly above it and updates the icon to the chosen mode.
 */
@Composable
internal fun EditorModeMenuButton(
    currentMode: EditorMode,
    expanded: Boolean,
    onToggle: () -> Unit,
    onDismiss: () -> Unit,
    onSelectMode: (EditorMode) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    val cornerRadius by animateDpAsState(
        targetValue = if (expanded) 18.dp else 28.dp,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "mode_picker_radius",
    )
    val bgColor by animateColorAsState(
        targetValue = if (expanded) scheme.primaryContainer else scheme.surfaceContainerHigh,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "mode_picker_bg",
    )
    val fgColor by animateColorAsState(
        targetValue = if (expanded) scheme.onPrimaryContainer else scheme.onSurface,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "mode_picker_fg",
    )
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "mode_picker_chevron_rot",
    )

    Box {
        Surface(
            modifier = Modifier
                .height(56.dp)
                .widthIn(min = 60.dp)
                .testTag("viewer_mode_switcher"),
            shape = RoundedCornerShape(cornerRadius),
            color = bgColor,
            contentColor = fgColor,
            shadowElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .springClick(role = Role.DropdownList, onClick = onToggle)
                    .padding(start = 14.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val modeIconFade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                val modeIconScale = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
                AnimatedContent(
                    targetState = currentMode,
                    transitionSpec = {
                        (
                            fadeIn(animationSpec = modeIconFade) +
                                scaleIn(initialScale = 0.82f, animationSpec = modeIconScale)
                        ) togetherWith
                            fadeOut(animationSpec = modeIconFade)
                    },
                    label = "mode_picker_icon",
                ) { mode ->
                    Icon(
                        imageVector = editorModeIcon(mode),
                        contentDescription = stringResource(R.string.viewer_mode_menu_item_cd, editorModeMenuLabel(mode)),
                        tint = fgColor,
                        modifier = Modifier.size(21.dp),
                    )
                }
                Icon(
                    imageVector = MaterialSymbols.KeyboardArrowUp,
                    contentDescription = null,
                    tint = if (expanded) fgColor else scheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(chevronRotation),
                )
            }
        }

        MattarDropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
            modifier = Modifier.widthIn(min = 180.dp),
        ) {
            listOf(
                EditorMode.Annotate to "mode_menu_annotate",
                EditorMode.Edit to "mode_menu_edit",
                EditorMode.Sign to "mode_menu_sign",
            ).forEach { (itemMode, tag) ->
                val selected = itemMode == currentMode
                DropdownMenuItem(
                    modifier = Modifier
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(
                            if (selected) {
                                scheme.secondaryContainer.copy(alpha = 0.78f)
                            } else {
                                Color.Transparent
                            },
                        )
                        .testTag(tag),
                    leadingIcon = {
                        Icon(
                            imageVector = editorModeIcon(itemMode),
                            contentDescription = null,
                            tint = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    text = {
                        Text(
                            text = editorModeMenuLabel(itemMode),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) scheme.onSecondaryContainer else scheme.onSurface,
                            maxLines = 1,
                        )
                    },
                    trailingIcon = if (selected) {
                        {
                            Icon(
                                imageVector = MaterialSymbols.Check,
                                contentDescription = null,
                                tint = scheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
                    onClick = { onSelectMode(itemMode) },
                )
            }
        }
    }
}

/**
 * Icon-first Floating Toolbar Button with round (`CircleShape`)
 * tonal selection indicator and optional active color indicator dot.
 */
@Composable
internal fun FloatingToolbarIconButton(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    tag: String,
    colorDotArgb: Int? = null,
    onClick: () -> Unit,
) {
    CircularTonalToolbarButton(
        icon = icon,
        contentDescription = contentDescription,
        selected = selected,
        tag = tag,
        colorDotArgb = colorDotArgb,
        role = Role.Tab,
        onClick = onClick,
    )
}

internal fun resolveAutoSelectedAddedImage(
    pageIndex: Int,
    imageBlocks: List<PdfImageBlock>,
    knownIds: Set<String>,
): PdfImageBlock? = imageBlocks
    .asSequence()
    .filter { it.pageIndex == pageIndex && it.id !in knownIds }
    .lastOrNull()

internal data class AssistiveServiceDescriptor(
    val id: String = "",
    val packageName: String = "",
    val className: String = "",
    val feedbackType: Int = 0,
    val hasResolveInfo: Boolean = false,
)

internal fun isAssistiveInputServiceActive(
    isEnabled: Boolean,
    isTouchExplorationEnabled: Boolean,
    enabledServices: List<AssistiveServiceDescriptor>,
): Boolean {
    if (!isEnabled) return false
    if (isTouchExplorationEnabled) return true
    return enabledServices.any { info ->
        if (!info.hasResolveInfo) return@any false
        val spokenOrBraille = (
            info.feedbackType and (
                AccessibilityServiceInfo.FEEDBACK_SPOKEN or
                    AccessibilityServiceInfo.FEEDBACK_BRAILLE
            )
        ) != 0
        val assistiveService = info.className.contains("SwitchAccess", ignoreCase = true) ||
            info.id.contains("SwitchAccess", ignoreCase = true) ||
            info.packageName.contains("talkback", ignoreCase = true)
        spokenOrBraille || assistiveService
    }
}

private fun queryAssistiveInputEnabled(manager: AccessibilityManager?): Boolean {
    if (manager == null) return false
    val services = runCatching {
        manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .map { info ->
                val svcInfo = info.resolveInfo?.serviceInfo
                AssistiveServiceDescriptor(
                    id = info.id.orEmpty(),
                    packageName = svcInfo?.packageName.orEmpty(),
                    className = svcInfo?.name.orEmpty(),
                    feedbackType = info.feedbackType,
                    hasResolveInfo = svcInfo != null,
                )
            }
    }.getOrDefault(emptyList())
    return isAssistiveInputServiceActive(
        isEnabled = manager.isEnabled,
        isTouchExplorationEnabled = manager.isTouchExplorationEnabled,
        enabledServices = services,
    )
}

/** Standard editing for assistive services (TalkBack / Switch Access), ignoring transient UiAutomation. */
@Composable
private fun rememberAccessibleInputEnabled(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) {
        context.getSystemService(AccessibilityManager::class.java)
    }
    var enabled by remember(manager) { mutableStateOf(queryAssistiveInputEnabled(manager)) }
    androidx.compose.runtime.DisposableEffect(manager) {
        val stateListener = AccessibilityManager.AccessibilityStateChangeListener {
            enabled = queryAssistiveInputEnabled(manager)
        }
        val touchListener = AccessibilityManager.TouchExplorationStateChangeListener {
            enabled = queryAssistiveInputEnabled(manager)
        }
        manager?.addAccessibilityStateChangeListener(stateListener)
        manager?.addTouchExplorationStateChangeListener(touchListener)
        onDispose {
            manager?.removeAccessibilityStateChangeListener(stateListener)
            manager?.removeTouchExplorationStateChangeListener(touchListener)
        }
    }
    return enabled
}

@Composable
internal fun PasswordUnlockScreen(
    docName: String,
    sizeBytes: Long,
    errorMessage: String?,
    isUnlocking: Boolean,
    onUnlock: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var password by remember(docName) { mutableStateOf("") }
    var showPassword by remember(docName) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding(),
    ) {
        // Top App Bar matching Stitch design
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(64.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = MaterialSymbols.ArrowBack,
                        contentDescription = stringResource(R.string.viewer_go_back_cd),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    text = docName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 16.dp),
                )
            }
        }

        // Centered Unlock Card + Footer Caption
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Circular lock icon badge
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(28.dp),
                        )
                    }

                    Spacer(Modifier.height(16.dp))

                    Text(
                        text = stringResource(R.string.viewer_password_protected_title),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )

                    Spacer(Modifier.height(8.dp))

                    Text(
                        text = stringResource(R.string.viewer_password_protected_body, docName, formatBytes(sizeBytes)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )

                    Spacer(Modifier.height(24.dp))

                    MattarOutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(stringResource(R.string.viewer_open_password_label)) },
                        singleLine = true,
                        enabled = !isUnlocking,
                        errorText = errorMessage,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (password.isNotEmpty() && !isUnlocking) {
                                    onUnlock(password)
                                }
                            },
                        ),
                        trailingIcon = {
                            IconButton(
                                onClick = { showPassword = !showPassword },
                                enabled = !isUnlocking,
                            ) {
                                Icon(
                                    imageVector = if (showPassword) MaterialSymbols.VisibilityOff else MaterialSymbols.Visibility,
                                    contentDescription = stringResource(if (showPassword) R.string.common_hide_password_cd else R.string.common_show_password_cd),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Spacer(Modifier.height(20.dp))

                    Button(
                        onClick = { onUnlock(password) },
                        enabled = password.isNotEmpty() && !isUnlocking,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        if (isUnlocking) {
                            MiniLoader(
                                size = 18.dp,
                                containerColor = Color.Transparent,
                                primaryColor = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.common_unlocking), fontWeight = FontWeight.SemiBold)
                        } else {
                            Icon(
                                imageVector = MaterialSymbols.LockOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.viewer_unlock_document), fontWeight = FontWeight.SemiBold)
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    TextButton(
                        onClick = onBack,
                        enabled = !isUnlocking,
                    ) {
                        Text(
                            text = stringResource(R.string.common_go_back),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun InlineViewerSearchBar(
    query: String,
    matchCase: Boolean,
    search: DocumentSearchState,
    onQueryChange: (String) -> Unit,
    onToggleMatchCase: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    matchWholeWord: Boolean = false,
    onToggleMatchWholeWord: () -> Unit = {},
    onOpenReplace: (() -> Unit)? = null,
    applyStatusBarPadding: Boolean = false,
    onReplaceAll: (suspend (query: String, replacement: String, matchCase: Boolean, matchWholeWord: Boolean) -> Int?)? = null,
    onJumpToPage: ((Int) -> Unit)? = null,
    renderThumbnail: (suspend (Int) -> Bitmap?)? = null,
    documentVersion: Int = 0,
) {
    val hasHits = search.page.hits.isNotEmpty()
    val canGoBack = hasHits && (search.offset > 0 || search.activeIndex > 0 || !search.page.hasMore)
    val count = search.offset + search.page.hits.size
    val suffix = if (search.page.hasMore) "+" else ""
    val scheme = MaterialTheme.colorScheme
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val resultsListState = rememberLazyListState()
    val thumbCache = remember(renderThumbnail, documentVersion) { mutableStateMapOf<Int, Bitmap?>() }
    val thumbOrder = remember(renderThumbnail, documentVersion) { ArrayDeque<Int>() }
    var showReplaceRow by remember { mutableStateOf(false) }
    var replaceText by remember { mutableStateOf("") }
    var replacing by remember { mutableStateOf(false) }
    var replaceStatus by remember { mutableStateOf<String?>(null) }
    var showResultsList by remember { mutableStateOf(false) }

    LaunchedEffect(query, matchCase, matchWholeWord) {
        replaceStatus = null
        if (query.isBlank()) showResultsList = false
    }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("viewer_inline_search_bar"),
        color = scheme.surfaceContainer,
        contentColor = scheme.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (applyStatusBarPadding) Modifier.statusBarsPadding() else Modifier)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Docked search pill field replacing the top toolbar
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = CircleShape,
                color = scheme.surfaceContainerLowest,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("viewer_inline_search_close"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.ArrowBack,
                            contentDescription = stringResource(R.string.viewer_close_search_cd),
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = scheme.onSurface,
                        ),
                        cursorBrush = SolidColor(scheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search.nextMatch() }),
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                            .padding(horizontal = 4.dp, vertical = 10.dp)
                            .testTag("viewer_inline_search_input"),
                        decorationBox = { innerTextField ->
                            if (query.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.viewer_find_in_document_placeholder),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = scheme.onSurfaceVariant.copy(alpha = 0.72f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            innerTextField()
                        },
                    )

                    if (query.isNotBlank()) {
                        val counterColors = resolveInlineSearchCounterColors(
                            loading = search.loading,
                            hasHits = hasHits,
                            showResultsList = showResultsList,
                            scheme = scheme,
                        )
                        val counterInteractive = hasHits && !search.loading
                        Surface(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(CircleShape)
                                .then(
                                    if (counterInteractive) {
                                        Modifier.clickable(
                                            role = Role.Button,
                                            onClick = { showResultsList = !showResultsList },
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .testTag("viewer_inline_search_counter"),
                            shape = CircleShape,
                            color = counterColors.containerColor,
                        ) {
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
                            ) {
                                Text(
                                    text = when {
                                        search.loading -> "…"
                                        hasHits -> "${search.offset + search.activeIndex + 1}/$count$suffix"
                                        else -> "0/0"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = counterColors.contentColor,
                                )
                                if (counterInteractive) {
                                    Icon(
                                        imageVector = if (showResultsList) {
                                            MaterialSymbols.KeyboardArrowUp
                                        } else {
                                            MaterialSymbols.KeyboardArrowDown
                                        },
                                        contentDescription = stringResource(if (showResultsList) R.string.viewer_hide_results_cd else R.string.viewer_show_results_cd),
                                        tint = counterColors.contentColor,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }

                    if (query.isNotEmpty()) {
                        IconButton(
                            onClick = { onQueryChange("") },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("viewer_inline_search_clear"),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Close,
                                contentDescription = stringResource(R.string.viewer_clear_search_text_cd),
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }

            // Secondary row: Match case + Whole word + inline Replace toggle on the left, connected prev/next capsule on the right
            val matchCaseCd = stringResource(R.string.viewer_match_case_cd)
            val matchWholeWordCd = stringResource(R.string.viewer_match_whole_word_cd)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onToggleMatchCase)
                            .semantics {
                                contentDescription = matchCaseCd
                                selected = matchCase
                            }
                            .testTag("viewer_inline_search_match_case"),
                        shape = CircleShape,
                        color = if (matchCase) scheme.secondaryContainer else scheme.surfaceContainerLowest,
                        contentColor = if (matchCase) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                    ) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.viewer_match_case_short),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onToggleMatchWholeWord)
                            .semantics {
                                contentDescription = matchWholeWordCd
                                selected = matchWholeWord
                            }
                            .testTag("viewer_inline_search_whole_word"),
                        shape = CircleShape,
                        color = if (matchWholeWord) scheme.secondaryContainer else scheme.surfaceContainerLowest,
                        contentColor = if (matchWholeWord) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                    ) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.viewer_match_whole_word_short),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                                maxLines = 1,
                            )
                        }
                    }

                    if (onReplaceAll != null || onOpenReplace != null) {
                        val findAndReplaceCd = stringResource(R.string.viewer_find_and_replace_cd)
                        Surface(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) {
                                    if (onReplaceAll != null) {
                                        showReplaceRow = !showReplaceRow
                                    } else {
                                        onOpenReplace?.invoke()
                                    }
                                }
                                .semantics {
                                    contentDescription = findAndReplaceCd
                                    selected = showReplaceRow
                                }
                                .testTag("viewer_inline_search_replace"),
                            shape = CircleShape,
                            color = if (showReplaceRow) scheme.secondaryContainer else scheme.surfaceContainerLowest,
                            contentColor = if (showReplaceRow) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                        ) {
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.FindReplace,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(R.string.viewer_replace),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                // Connected Previous / Next match capsule
                Surface(
                    shape = CircleShape,
                    color = scheme.surfaceContainerLowest,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = search::previousMatch,
                            enabled = canGoBack,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("viewer_inline_search_prev"),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.KeyboardArrowUp,
                                contentDescription = stringResource(R.string.viewer_previous_match_cd),
                                tint = if (canGoBack) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.38f),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(18.dp)
                                .background(scheme.outlineVariant.copy(alpha = 0.5f)),
                        )
                        IconButton(
                            onClick = search::nextMatch,
                            enabled = hasHits,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("viewer_inline_search_next"),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.viewer_next_match_cd),
                                tint = if (hasHits) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.38f),
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }

            // Unified inline Replace row (no separate duplicated modal sheet)
            AnimatedVisibility(
                visible = showReplaceRow && onReplaceAll != null,
                enter = androidx.compose.animation.expandVertically(
                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                    expandFrom = Alignment.Top,
                ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                exit = androidx.compose.animation.shrinkVertically(
                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                            shape = CircleShape,
                            color = scheme.surfaceContainerLowest,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.FindReplace,
                                    contentDescription = null,
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                BasicTextField(
                                    value = replaceText,
                                    onValueChange = { replaceText = it },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = scheme.onSurface,
                                    ),
                                    cursorBrush = SolidColor(scheme.primary),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("viewer_inline_replace_input"),
                                    decorationBox = { innerTextField ->
                                        if (replaceText.isEmpty()) {
                                            Text(
                                                text = stringResource(R.string.viewer_replace_with_placeholder),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = scheme.onSurfaceVariant.copy(alpha = 0.72f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        innerTextField()
                                    },
                                )
                            }
                        }

                        Button(
                            onClick = {
                                if (query.isNotBlank() && !replacing && onReplaceAll != null) {
                                    scope.launch {
                                        replacing = true
                                        val replacedCount = onReplaceAll(query, replaceText, matchCase, matchWholeWord)
                                        replaceStatus = when {
                                            replacedCount == null -> null
                                            replacedCount > 0 -> resources.getQuantityString(
                                                R.plurals.viewer_replaced_occurrences,
                                                replacedCount,
                                                replacedCount,
                                            )
                                            else -> resources.getString(R.string.viewer_replace_no_match)
                                        }
                                        replacing = false
                                    }
                                }
                            },
                            enabled = query.isNotBlank() && !replacing && !search.loading && hasHits,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("replace_all_button"),
                        ) {
                            Text(
                                text = stringResource(
                                    if (replacing) R.string.viewer_replacing else R.string.viewer_replace_all,
                                ),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    replaceStatus?.let { status ->
                        Text(
                            text = status,
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.primary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .padding(horizontal = 6.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }

            // Collapsible inline search results with page thumbnails
            AnimatedVisibility(
                visible = showResultsList && hasHits,
                enter = androidx.compose.animation.expandVertically(
                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                    expandFrom = Alignment.Top,
                ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                exit = androidx.compose.animation.shrinkVertically(
                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("viewer_inline_search_results"),
                    shape = MaterialTheme.shapes.large,
                    color = scheme.surfaceContainerLowest,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        androidx.compose.foundation.lazy.LazyColumn(
                            state = resultsListState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .alwaysVerticalStretchOverscroll {
                                    resultsListState.canScrollForward || resultsListState.canScrollBackward
                                },
                            contentPadding = PaddingValues(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(
                                count = search.page.hits.size,
                                key = { index ->
                                    val h = search.page.hits[index]
                                    "${h.pageIndex}_${h.matchStart}_$index"
                                },
                            ) { index ->
                                val hit = search.page.hits[index]
                                val isActive = index == search.activeIndex
                                if (renderThumbnail != null) {
                                    LaunchedEffect(hit.pageIndex, renderThumbnail, documentVersion) {
                                        if (!thumbCache.containsKey(hit.pageIndex)) {
                                            val bmp = withContext(Dispatchers.IO) { renderThumbnail(hit.pageIndex) }
                                            if (thumbOrder.size >= 24) {
                                                val evicted = thumbOrder.removeFirstOrNull()
                                                if (evicted != null) thumbCache.remove(evicted)
                                            }
                                            thumbOrder.addLast(hit.pageIndex)
                                            thumbCache[hit.pageIndex] = bmp
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(MaterialTheme.shapes.medium)
                                        .background(
                                            if (isActive) scheme.secondaryContainer else scheme.surfaceContainerLow,
                                        )
                                        .clickable {
                                            search.selectMatch(index)
                                            onJumpToPage?.invoke(hit.pageIndex)
                                            showResultsList = false
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    SearchPageThumbnailPreview(
                                        bitmap = thumbCache[hit.pageIndex],
                                        pageNumber = hit.pageIndex + 1,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${hit.pageIndex + 1}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isActive) scheme.onSecondaryContainer else scheme.primary,
                                        )
                                        Text(
                                            text = hit.snippet,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isActive) scheme.onSecondaryContainer else scheme.onSurface,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        if (search.offset > 0 || search.page.hasMore) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    onClick = { search.previousPage() },
                                    enabled = search.offset > 0,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.common_previous))
                                }
                                TextButton(
                                    onClick = search::nextPage,
                                    enabled = search.page.hasMore,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.common_next))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun OutlineAndBookmarksSheetHost(
    viewportController: PdfViewportController,
    outlineItems: List<com.mattar.app.model.PdfOutlineItem>,
    bookmarks: List<com.mattar.app.model.PdfBookmark>,
    isOutlineLoading: Boolean,
    onJumpToPage: (Int) -> Unit,
    onAddBookmark: (Int, String) -> Unit,
    onRenameBookmark: (String, String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onDismiss: () -> Unit,
    renderThumbnail: (suspend (Int, Int) -> Bitmap?)?,
) {
    val currentPage by viewportController.currentPageState.collectAsStateWithLifecycle()
    OutlineAndBookmarksSheet(
        outlineItems = outlineItems,
        bookmarks = bookmarks,
        currentPage = currentPage,
        onJumpToPage = onJumpToPage,
        onAddBookmark = onAddBookmark,
        onRenameBookmark = onRenameBookmark,
        onDeleteBookmark = onDeleteBookmark,
        onDismiss = onDismiss,
        renderThumbnail = renderThumbnail,
        isOutlineLoading = isOutlineLoading,
    )
}

@Composable
internal fun GoToPageDialog(
    currentPage: Int,
    pageCount: Int,
    onGoToPage: (Int) -> Unit,
    onDismiss: () -> Unit,
    autoFocus: Boolean = true,
) {
    val safePageCount = pageCount.coerceAtLeast(1)
    var input by remember(currentPage, safePageCount) {
        mutableStateOf((currentPage + 1).coerceIn(1, safePageCount).toString())
    }
    val parsedPage = input.trim().toIntOrNull()
    val isValid = parsedPage != null && parsedPage in 1..safePageCount
    val showRangeError = input.isNotBlank() && !isValid
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    fun submit() {
        val pageOneBased = input.trim().toIntOrNull() ?: return
        if (pageOneBased in 1..safePageCount) {
            onGoToPage(pageOneBased - 1)
        }
    }

    MattarAlertDialog(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.viewer_go_to_page_title),
        scrollable = false,
        title = {
            Text(
                text = stringResource(R.string.viewer_go_to_page_title),
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MattarOutlinedTextField(
                    value = input,
                    onValueChange = { next ->
                        if (next.all { it.isDigit() } && next.length <= 6) {
                            input = next
                        }
                    },
                    label = { Text(stringResource(R.string.viewer_go_to_page_label, safePageCount)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (autoFocus) Modifier.focusRequester(focusRequester) else Modifier)
                        .testTag("go_to_page_input"),
                )
                if (showRangeError) {
                    Text(
                        text = stringResource(R.string.viewer_go_to_page_range_error, safePageCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = ::submit,
                enabled = isValid,
                modifier = Modifier.testTag("go_to_page_confirm"),
            ) {
                Text(stringResource(R.string.common_go), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

internal fun applyViewerModeTransitionState(
    uiState: ViewerUiState,
    targetMode: EditorMode,
    preservedSelection: ViewerAnnotationSelection? = null,
    coordinator: ContentEditingCoordinator? = null,
    preserveActiveFormDraft: Boolean = false,
) {
    uiState.showSplitMenu = false
    uiState.showModePicker = false
    uiState.showStylePopover = false
    uiState.showAnnotationStylePopover = false
    uiState.selectedText = null
    uiState.selectedImage = null
    coordinator?.selectImage(null)
    uiState.imageCropMode = false
    uiState.imageCropRectPt = null
    uiState.selectAnnotation(preservedSelection)
    uiState.selectedFormMarkId = null
    uiState.activePlacedSignature = null
    uiState.pendingSignatureDraft = null
    uiState.pendingFormMarkDraft = null
    if (!preserveActiveFormDraft) {
        uiState.activeFormFieldName = null
        uiState.activeFormDraftText = ""
    }
    uiState.readChromeVisible = true
    uiState.clearReadSelection()
    uiState.readSelectionClearNonce++
    if (targetMode == EditorMode.Annotate || targetMode == EditorMode.Edit || targetMode == EditorMode.Sign) {
        uiState.lastEditingMode = targetMode
    }
}

internal fun shouldShowFormFieldAccessoryBar(
    mode: EditorMode,
    activeFormField: AcroFormFieldInfo?,
): Boolean = (mode == EditorMode.Read || mode == EditorMode.Sign) &&
    activeFormField != null &&
    !activeFormField.isCheckbox &&
    !activeFormField.isRadio &&
    !activeFormField.isChoice

internal fun revertDirtyFormDraftIfPresent(
    uiState: ViewerUiState,
    formFields: List<AcroFormFieldInfo>,
): Boolean {
    val activeName = uiState.activeFormFieldName ?: return false
    val field = formFields.firstOrNull { it.fullyQualifiedName == activeName } ?: return false
    if (field.isCheckbox || field.isRadio || field.isChoice) return false
    if (uiState.activeFormDraftText == field.value) return false
    uiState.activeFormDraftText = field.value
    return true
}

internal data class InlineSearchCounterColors(
    val containerColor: Color,
    val contentColor: Color,
)

internal fun resolveInlineSearchCounterColors(
    loading: Boolean,
    hasHits: Boolean,
    showResultsList: Boolean,
    scheme: androidx.compose.material3.ColorScheme,
): InlineSearchCounterColors = when {
    loading -> InlineSearchCounterColors(
        containerColor = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurfaceVariant,
    )
    !hasHits -> InlineSearchCounterColors(
        containerColor = scheme.errorContainer,
        contentColor = scheme.onErrorContainer,
    )
    showResultsList -> InlineSearchCounterColors(
        containerColor = scheme.secondaryContainer,
        contentColor = scheme.onSecondaryContainer,
    )
    else -> InlineSearchCounterColors(
        containerColor = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurfaceVariant,
    )
}

internal fun shouldShowViewportScrubber(isFormattingDocked: Boolean): Boolean = !isFormattingDocked

internal fun shouldShowFillFormChip(
    mode: EditorMode,
    readChromeVisible: Boolean,
    hasFormFields: Boolean,
    dismissed: Boolean,
    showSplitMenu: Boolean,
    showInlineSearch: Boolean,
): Boolean = mode == EditorMode.Read &&
    readChromeVisible &&
    hasFormFields &&
    !dismissed &&
    !showSplitMenu &&
    !showInlineSearch

internal fun shouldGuardViewerClose(
    dirty: Boolean,
    hasUnsavedCoordinatorChanges: Boolean,
    hasUnsavedDraft: Boolean,
    hasDirtyParkedTabs: Boolean = false,
): Boolean = dirty || hasUnsavedCoordinatorChanges || hasUnsavedDraft || hasDirtyParkedTabs

@Composable
internal fun rememberHasDirtyFormDraft(
    uiState: ViewerUiState,
    formFields: List<AcroFormFieldInfo>,
): Boolean {
    val activeFieldBaseline = remember(uiState.activeFormFieldName, formFields) {
        val activeName = uiState.activeFormFieldName ?: return@remember null
        val field = formFields.firstOrNull { it.fullyQualifiedName == activeName }
        if (field != null && !field.isCheckbox && !field.isRadio && !field.isChoice) {
            field.value
        } else {
            null
        }
    }
    val hasDirty by remember(uiState, activeFieldBaseline) {
        derivedStateOf {
            activeFieldBaseline != null && uiState.activeFormDraftText != activeFieldBaseline
        }
    }
    return hasDirty
}

/**
 * Normalizes and validates an external PDF link URI before opening it in an external browser/app.
 * Blocks unsafe local or script schemes (`javascript:`, `file:`, `content:`, `data:`).
 */
internal fun normalizeExternalLinkUri(rawUri: String): String? {
    val trimmed = rawUri.trim()
    if (trimmed.isEmpty()) return null
    val lower = trimmed.lowercase()
    if (lower.startsWith("javascript:") || lower.startsWith("file:") ||
        lower.startsWith("content:") || lower.startsWith("data:")
    ) {
        return null
    }
    return when {
        lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("mailto:") || lower.startsWith("tel:") -> trimmed
        trimmed.startsWith("www.", ignoreCase = true) -> "https://$trimmed"
        else -> null
    }
}

@Composable
internal fun ExternalLinkConfirmDialog(
    uri: String,
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val safeUri = remember(uri) { normalizeExternalLinkUri(uri) }
    val scheme = MaterialTheme.colorScheme
    MattarAlertDialog(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.viewer_external_link_pane_title),
        scrollable = false,
        modifier = Modifier.testTag("external_link_confirm_dialog"),
        title = {
            Text(
                text = stringResource(R.string.viewer_external_link_title),
                color = scheme.onSurface,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(
                        if (safeUri != null) {
                            R.string.viewer_external_link_body_valid
                        } else {
                            R.string.viewer_external_link_body_unsupported
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = scheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = safeUri ?: uri,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurface,
                        modifier = Modifier
                            .padding(12.dp)
                            .testTag("external_link_url_text"),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { safeUri?.let(onOpen) },
                enabled = safeUri != null,
                modifier = Modifier.testTag("external_link_open_button"),
            ) {
                Text(stringResource(R.string.viewer_external_link_open))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("external_link_cancel_button"),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
