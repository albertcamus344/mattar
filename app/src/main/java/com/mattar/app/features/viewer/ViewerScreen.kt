package com.mattar.app.features.viewer

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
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
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
import com.mattar.app.designsystem.components.LoadingOverlay
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarDropdownMenu
import com.mattar.app.designsystem.components.MattarMenuDivider
import com.mattar.app.designsystem.components.MattarModalBottomSheet
import com.mattar.app.designsystem.components.MattarOutlinedTextField
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.components.predictiveBackTransform
import com.mattar.app.designsystem.components.springClick
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.SaveEditorResult
import com.mattar.app.features.exportTextFileAndShare
import com.mattar.app.features.rememberConvertedFilesSaver
import com.mattar.app.features.shareFile
import com.mattar.app.features.tools.ConvertToolboxSheet
import com.mattar.app.features.tools.WatermarkBatesToolboxSheet
import com.mattar.app.features.viewer.editor.ContentFormatBar
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.viewport.ContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.InSessionTextHistory
import com.mattar.app.features.viewer.viewport.OrderedSaveResult
import com.mattar.app.features.viewer.viewport.PdfViewportCanvas
import com.mattar.app.features.viewer.viewport.PdfViewportController
import com.mattar.app.features.viewer.viewport.TextEditSnapshot
import com.mattar.app.features.viewer.viewport.commitPendingAndSave
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.features.viewer.viewport.rememberContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.rememberPdfViewportController
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.DocumentMetadata
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfLinkTarget
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfStrikeoutAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.PdfUnderlineAnnotation
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.SignTool
import com.mattar.app.model.UiText
import com.mattar.app.model.formatBytes
import com.mattar.app.model.formatSignDate
import com.mattar.app.pdf.printPdfDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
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
internal class ViewerUiState(openOrganizerOnStart: Boolean) {
    var selectedText by mutableStateOf<PdfTextBlock?>(null)
    var selectedImage by mutableStateOf<PdfImageBlock?>(null)
    var selectedInkId by mutableStateOf<String?>(null)
    var selectedShapeId by mutableStateOf<String?>(null)
    var selectedStampId by mutableStateOf<String?>(null)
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
    var showCrop by mutableStateOf(false)
    var showInlineSearch by mutableStateOf(false)
    var inlineSearchQuery by mutableStateOf("")
    var inlineSearchMatchCase by mutableStateOf(false)
    var appliedInitialPageDocId by mutableStateOf<String?>(null)
    var consumedInitialPageRoute by mutableStateOf(false)
    var consumedInitialSearchRoute by mutableStateOf(false)
    var showUnsaved by mutableStateOf(false)
    var pendingUnsavedAction by mutableStateOf<PendingUnsavedAction>(PendingUnsavedAction.ExitReadMode)
    var showConvertSheet by mutableStateOf(false)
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
    var showWatermark by mutableStateOf(false)
    var showProtect by mutableStateOf(false)
    var showMetadata by mutableStateOf(false)
    var pendingExternalLinkUri by mutableStateOf<String?>(null)
    var activePlacedSignature by mutableStateOf<Bitmap?>(null)
    var pendingSignatureField by mutableStateOf<AcroFormFieldInfo?>(null)
    var pendingNotePage by mutableStateOf<Int?>(null)
    var pendingNotePosition by mutableStateOf<Pair<Float, Float>?>(null)
    var pendingStampPage by mutableStateOf<Int?>(null)
    var pendingStampPosition by mutableStateOf<Pair<Float, Float>?>(null)
    var showFillAcroForm by mutableStateOf(false)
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
    var showGoToPageDialog by mutableStateOf(false)
    var appliedInitialSearchDocId by mutableStateOf<String?>(null)
    var showOutlineBookmarks by mutableStateOf(false)
    var showComments by mutableStateOf(false)
    var readChromeVisible by mutableStateOf(true)
    var readSelectionClearNonce by mutableIntStateOf(0)
    var editingNote by mutableStateOf<PdfNoteAnnotation?>(null)
    var editingMarkupForNote by mutableStateOf<PdfTextMarkupAnnotation?>(null)
    var selectedMarkupId by mutableStateOf<String?>(null)
    var pendingSignatureDraft by mutableStateOf<PendingSignatureDraft?>(null)
    var trackedSignatureImageIds by mutableStateOf<Set<String>>(emptySet())
    var isSaving by mutableStateOf(false)
    var dismissFillFormChip by mutableStateOf(false)
    var dismissReadOnlyBanner by mutableStateOf(false)
    var pendingExportIsFallback by mutableStateOf(false)
    var pendingCloseAfterExport by mutableStateOf(false)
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
    val listState = rememberLazyListState()

    val viewportController = rememberPdfViewportController(
        sessionProvider = { editor.session },
        pageCountProvider = { editor.pageCount },
        listState = listState,
    )
    var activeInlineBannerMessage by remember { mutableStateOf<String?>(null) }
    var inlineBannerPulseNonce by remember { mutableIntStateOf(0) }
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
            val bannerMessage = activeInlineBannerMessage
            if (bannerMessage != null && bannerMessage == cleanMessage) {
                inlineBannerPulseNonce++
            } else {
                vm.notify(cleanMessage)
            }
        },
    )
    val contentSelection by contentEditingCoordinator.selectionSummary.collectAsStateWithLifecycle()

    val uiState = remember { ViewerUiState(openOrganizerOnStart) }
    val draftHistory = remember(uiState.newTextDraft?.id) { InSessionTextHistory() }
    var draftHistoryRevision by remember(uiState.newTextDraft?.id) { mutableIntStateOf(0) }
    // Page image counts from the last selection/edit pass. Used to distinguish an in-place
    // transform (ids may be renumbered while the count stays stable) from a deletion, so the
    // selection never jumps to a neighbouring image that merely happens to be nearby.
    val lastImageCounts = remember { mutableStateMapOf<Int, Int>() }

    val saveMutex = remember { Mutex() }

    LaunchedEffect(editor.version) {
        val pendingAddedPage = uiState.pendingAutoSelectImagePage
        if (pendingAddedPage != null) {
            val added = resolveAutoSelectedAddedImage(
                pageIndex = pendingAddedPage,
                imageBlocks = editor.imageBlocks,
                knownIds = uiState.pendingAutoSelectImageKnownIds,
            )
            if (added != null) {
                val samePageCount = editor.imageBlocks.count { it.pageIndex == pendingAddedPage }
                uiState.pendingAutoSelectImagePage = null
                uiState.pendingAutoSelectImageKnownIds = emptySet()
                uiState.selectedText = null
                uiState.selectedVector = null
                uiState.imageCropMode = false
                uiState.imageCropRectPt = null
                lastImageCounts[pendingAddedPage] = samePageCount
                uiState.selectedImage = added
                contentEditingCoordinator.selectImage(added)
                return@LaunchedEffect
            }
        }
        val curImg = uiState.selectedImage
        if (curImg != null) {
            val samePage = editor.imageBlocks.filter { it.pageIndex == curImg.pageIndex }
            val previousCount = lastImageCounts.put(curImg.pageIndex, samePage.size)
            val updated = samePage.firstOrNull { it.id == curImg.id }
                ?: samePage.firstOrNull {
                    it.resourceName == curImg.resourceName && it.occurrence == curImg.occurrence
                }
                ?: samePage
                    .takeIf { previousCount == null || samePage.size >= previousCount }
                    ?.minByOrNull { candidate ->
                        val dx = (candidate.x + candidate.width / 2f) - (curImg.x + curImg.width / 2f)
                        val dy = (candidate.y + candidate.height / 2f) - (curImg.y + curImg.height / 2f)
                        dx * dx + dy * dy
                    }
            uiState.selectedImage = updated
            contentEditingCoordinator.selectImage(updated)
            if (updated == null) {
                uiState.imageCropMode = false
                uiState.imageCropRectPt = null
            } else if (uiState.imageCropMode) {
                uiState.imageCropRectPt = RectF(
                    updated.x,
                    updated.y,
                    updated.x + updated.width,
                    updated.y + updated.height,
                )
            }
        }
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
            vm.notify("Couldn't apply the pending text draft — edits preserved")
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
                vm.notify("Saved ${targetDoc.name} in library — tap Save again to choose a file location")
            }
            if (shouldCloseAfter) {
                keyboardController?.hide()
                vm.closeEditor()
                onBack()
            }
        }
    }

    LaunchedEffect(viewportController, editor.mode) {
        viewportController.currentPageState.collect {
            uiState.readSelectionClearNonce++
            if (editor.mode == EditorMode.Annotate || editor.mode == EditorMode.Edit || editor.mode == EditorMode.Sign) {
                uiState.lastEditingMode = editor.mode
                uiState.showSplitMenu = false
                uiState.readChromeVisible = true
            }
        }
    }

    LaunchedEffect(editor.version) {
        uiState.selectedInkId = null
        uiState.selectedMarkupId = null
        contentEditingCoordinator.onDocumentVersionChanged(editor.textBlocks)
        uiState.selectedText = contentEditingCoordinator.selectionState.value.selectedText
        if (viewportController.currentPageState.value >= editor.pageCount) {
            viewportController.scrollToPage((editor.pageCount - 1).coerceAtLeast(0))
        }
    }

    // Keep screen on while reading (foreground lifecycle-aware)
    // Preload embedded outline asynchronously once document session is open
    LaunchedEffect(editor.doc?.id, editor.session != null, editor.isLoading) {
        if (editor.doc != null && editor.session != null && !editor.isLoading) {
            vm.ensureOutlineLoaded()
        }
    }

    val hostView = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(hostView, lifecycleOwner, profile.keepScreenOnWhileReading) {
        var isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

        fun syncKeepScreenOn() {
            hostView.keepScreenOn = profile.keepScreenOnWhileReading && isResumed
        }
        syncKeepScreenOn()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isResumed = true
                    syncKeepScreenOn()
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> {
                    isResumed = false
                    syncKeepScreenOn()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            hostView.keepScreenOn = false
        }
    }

    // Automatically exit Reflow back to the last fixed layout mode when entering Edit,
    // Annotate, Sign, or Organize mode.
    val reflowExitedNotice = stringResource(R.string.viewer_reflow_exited_notice)
    LaunchedEffect(editor.mode, uiState.showPages, profile.pdfViewLayoutMode) {
        val currentLayout = com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode)
        val effectiveMode = if (uiState.showPages) EditorMode.Organize else editor.mode
        val lastFixed = com.mattar.app.model.PdfViewLayoutMode.fixedFromKey(profile.lastFixedPdfViewLayoutMode)
        val resolved = com.mattar.app.features.viewer.viewport.resolveLayoutModeForEditorMode(
            currentLayout = currentLayout,
            lastFixedLayout = lastFixed,
            editorMode = effectiveMode,
        )
        if (resolved != currentLayout) {
            vm.prefsStore.updateProfile { it.copy(pdfViewLayoutMode = resolved.key) }
            vm.notify(reflowExitedNotice)
        }
    }

    // Restore explicit initialPage, parked tab viewport state (page/offset/zoom/scroll),
    // or saved last-read page and vertical scroll offset.
    LaunchedEffect(doc?.id, editor.isLoading, editor.pageCount, initialPage, initialDocId, editor.initialPage, editor.restoredZoom, editor.restoredHorizontalScroll) {
        val targetDoc = doc ?: return@LaunchedEffect
        val targetDocId = targetDoc.id
        if (!editor.isLoading &&
            editor.session != null &&
            editor.pageCount > 0 &&
            uiState.appliedInitialPageDocId != targetDocId
        ) {
            uiState.appliedInitialPageDocId = targetDocId
            viewportController.restoreViewportState(
                zoom = editor.restoredZoom,
                horizontalScrollPx = editor.restoredHorizontalScroll,
            )
            val useRouteInitialPage = initialPage >= 0 &&
                !uiState.consumedInitialPageRoute &&
                (initialDocId == null || targetDocId == initialDocId)
            if (useRouteInitialPage) {
                uiState.consumedInitialPageRoute = true
            }
            val targetPage = when {
                useRouteInitialPage -> initialPage.coerceIn(0, editor.pageCount - 1)
                editor.initialPage > 0 || editor.restoredScrollOffset > 0 ->
                    editor.initialPage.coerceIn(0, editor.pageCount - 1)
                else -> -1
            }
            if (targetPage >= 0) {
                val offset = if (useRouteInitialPage) 0 else editor.restoredScrollOffset.coerceAtLeast(0)
                if (offset > 0) {
                    listState.scrollToItem(targetPage, offset)
                } else {
                    viewportController.scrollToPage(targetPage)
                }
            } else {
                val savedPage = targetDoc.lastReadPage
                val savedOffset = targetDoc.lastReadScrollOffset.coerceAtLeast(0)
                if (savedPage in 0 until editor.pageCount && (savedPage > 0 || savedOffset > 0)) {
                    listState.scrollToItem(savedPage, savedOffset)
                    if (com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode) ==
                        com.mattar.app.model.PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL
                    ) {
                        viewportController.scrollToPage(savedPage)
                    }
                } else if (savedPage >= editor.pageCount) {
                    // Gracefully fall back to page 1 (index 0) if page count shrunk
                    listState.scrollToItem(0, 0)
                    vm.updateReadingPosition(targetDocId, 0, 0)
                }
            }
        }
    }

    // Track live viewport state (page, vertical scroll offset, zoom, horizontal scroll) into the
    // active tab snapshot so switching tabs restores the exact reading position and zoom level.
    LaunchedEffect(doc?.id, editor.isLoading, editor.pageCount) {
        val activeDocId = doc?.id ?: return@LaunchedEffect
        if (editor.isLoading || editor.pageCount <= 0) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow {
            val isHorizontal = com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode) ==
                com.mattar.app.model.PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL
            val pageIdx = if (isHorizontal) {
                viewportController.currentPageState.value
            } else {
                listState.firstVisibleItemIndex
            }
            val scrollOff = if (isHorizontal) 0 else listState.firstVisibleItemScrollOffset
            val z = viewportController.zoomState.value
            val hScroll = viewportController.horizontalScrollState.value
            listOf(pageIdx, scrollOff, (z * 1000f).toInt(), hScroll)
        }
            .distinctUntilChanged()
            .collect { (pageIdx, scrollOff, zoomMilli, hScroll) ->
                if (uiState.appliedInitialPageDocId == activeDocId) {
                    vm.updateActiveTabViewportState(
                        docId = activeDocId,
                        currentPage = pageIdx,
                        scrollOffset = scrollOff,
                        zoom = zoomMilli / 1000f,
                        horizontalScroll = hScroll,
                    )
                }
            }
    }

    // Debounced reading-position persistence as user scrolls
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    LaunchedEffect(doc?.id, editor.isLoading, editor.pageCount) {
        val activeDocId = doc?.id ?: return@LaunchedEffect
        if (editor.isLoading || editor.pageCount <= 0) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow {
            val isHorizontal = com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode) ==
                com.mattar.app.model.PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL
            if (isHorizontal) {
                viewportController.currentPageState.value to 0
            } else {
                listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
            }
        }
            .distinctUntilChanged()
            .debounce(450L)
            .collect { (pageIdx, scrollOff) ->
                if (uiState.appliedInitialPageDocId == activeDocId) {
                    vm.updateReadingPosition(activeDocId, pageIdx, scrollOff)
                }
            }
    }

    // Immediate reading-position persistence when leaving viewer
    val latestEditorForDispose by androidx.compose.runtime.rememberUpdatedState(editor)
    val latestProfileForDispose by androidx.compose.runtime.rememberUpdatedState(profile)
    androidx.compose.runtime.DisposableEffect(doc?.id) {
        val closingDocId = doc?.id
        onDispose {
            val currentEditor = latestEditorForDispose
            if (closingDocId != null && !currentEditor.isLoading && currentEditor.pageCount > 0) {
                val isHorizontal = com.mattar.app.model.PdfViewLayoutMode.fromKey(latestProfileForDispose.pdfViewLayoutMode) ==
                    com.mattar.app.model.PdfViewLayoutMode.SINGLE_PAGE_HORIZONTAL
                val pageIdx = if (isHorizontal) {
                    viewportController.currentPageState.value
                } else {
                    listState.firstVisibleItemIndex
                }
                val scrollOff = if (isHorizontal) 0 else listState.firstVisibleItemScrollOffset
                vm.updateReadingPosition(closingDocId, pageIdx, scrollOff)
            }
        }
    }

    // Pre-fill inline Find bar when launched from global search (only for the initial route document)
    LaunchedEffect(doc?.id, initialSearchQuery, initialDocId) {
        val targetDocId = doc?.id ?: return@LaunchedEffect
        val trimmedQuery = initialSearchQuery.trim()
        val matchesRouteDoc = initialDocId == null || targetDocId == initialDocId
        if (trimmedQuery.isNotEmpty() &&
            matchesRouteDoc &&
            !uiState.consumedInitialSearchRoute &&
            uiState.appliedInitialSearchDocId != "$targetDocId|$trimmedQuery"
        ) {
            uiState.consumedInitialSearchRoute = true
            uiState.appliedInitialSearchDocId = "$targetDocId|$trimmedQuery"
            uiState.inlineSearchQuery = trimmedQuery
            uiState.showInlineSearch = true
        }
    }

    val inlineSearch = rememberDocumentSearch(
        query = if (uiState.showInlineSearch) uiState.inlineSearchQuery else "",
        matchCase = uiState.inlineSearchMatchCase,
        version = editor.version,
        search = vm::searchPage,
        isReady = !editor.isLoading && editor.pageCount > 0,
        hydrationRevision = if (editor.isEditorHydrated) 1 else 0,
    )
    val inlineHits = inlineSearch.page.hits
    var focusedGlobalSearchKey by remember { mutableStateOf<String?>(null) }
    val pendingGlobalSearchKey = doc?.id?.let { id ->
        val q = initialSearchQuery.trim()
        val matchesRouteDoc = initialDocId == null || id == initialDocId
        if (matchesRouteDoc && q.isNotEmpty() && initialPage >= 0) "$id|$q|$initialPage" else null
    }
    LaunchedEffect(doc?.id, initialSearchQuery, initialPage, inlineHits, inlineSearch.loading, inlineSearch.page.hasMore) {
        val key = pendingGlobalSearchKey ?: return@LaunchedEffect
        if (inlineHits.isNotEmpty() && focusedGlobalSearchKey != key) {
            val matchIndex = inlineHits.indexOfFirst { it.pageIndex == initialPage }
            if (matchIndex >= 0) {
                focusedGlobalSearchKey = key
                inlineSearch.selectMatch(matchIndex)
            } else if (!inlineSearch.loading && inlineSearch.page.hasMore) {
                inlineSearch.nextPage()
            } else if (!inlineSearch.loading) {
                focusedGlobalSearchKey = key
            }
        }
    }
    val activeMatch = inlineHits.getOrNull(inlineSearch.activeIndex)
    LaunchedEffect(activeMatch, pendingGlobalSearchKey, focusedGlobalSearchKey, profile.pdfViewLayoutMode, editor.mode) {
        if (pendingGlobalSearchKey != null && focusedGlobalSearchKey != pendingGlobalSearchKey) {
            // Wait for the target page hit from Global Search instead of yanking back to page 1.
            return@LaunchedEffect
        }
        activeMatch?.let { hit ->
            val isReflow = com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode) ==
                com.mattar.app.model.PdfViewLayoutMode.REFLOW &&
                editor.mode == EditorMode.Read
            if (isReflow) {
                viewportController.scrollToPage(hit.pageIndex)
                return@let
            }
            val firstRect = hit.matchBounds.firstOrNull()
            val pageInfo = editor.session?.pageInfo(hit.pageIndex)
            if (firstRect != null && pageInfo != null && pageInfo.heightPt > 0f) {
                val layoutInfo = listState.layoutInfo
                val targetItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == hit.pageIndex }
                if (targetItem != null && targetItem.size > 0) {
                    val vpH = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).coerceAtLeast(1)
                    val matchYFrac = (firstRect.centerY() / pageInfo.heightPt).coerceIn(0f, 1f)
                    val desiredOffset = (matchYFrac * targetItem.size - vpH * 0.4f).toInt().coerceAtLeast(0)
                    listState.scrollToItem(hit.pageIndex, desiredOffset)
                } else {
                    viewportController.scrollToPage(hit.pageIndex)
                }
            } else {
                viewportController.scrollToPage(hit.pageIndex)
            }
        }
    }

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
        preservedMarkupId: String? = null,
    ) {
        applyViewerModeTransitionState(
            uiState = uiState,
            targetMode = targetMode,
            preservedMarkupId = preservedMarkupId,
            coordinator = contentEditingCoordinator,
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
            uiState.activeFormFieldName = null
            uiState.activeFormDraftText = ""
        }
        return ok
    }

    val latestAutoSaveEnabled by rememberUpdatedState(profile.autoSaveEnabled)

    DisposableEffect(vm) {
        val draftHook: suspend () -> Boolean = {
            withContext(Dispatchers.Main.immediate) {
                saveMutex.withLock {
                    val formOk = flushActiveFormFieldAwait(clearSelection = false)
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

    fun requestClose() {
        val activeId = vm.editor.value.doc?.id
        val hasUnsavedDraft = uiState.newTextDraft?.text?.isNotBlank() == true || hasDirtyActiveFormDraft()
        val hasDirtyParkedTabs = vm.openTabs.value.any { it.docId != activeId && it.dirty }
        if (
            shouldGuardViewerClose(
                dirty = vm.editor.value.dirty,
                hasUnsavedCoordinatorChanges = contentEditingCoordinator.hasUnsavedChanges(),
                hasUnsavedDraft = hasUnsavedDraft,
                hasDirtyParkedTabs = hasDirtyParkedTabs,
            )
        ) {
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
                                if (vm.editor.value.mode == EditorMode.Read && activeId in remainingDirty) {
                                    applyModeTransition(EditorMode.Edit)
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
                if (vm.editor.value.mode == EditorMode.Read && activeId in dirtyIds) {
                    applyModeTransition(EditorMode.Edit)
                }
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
        preservedMarkupId: String? = null,
    ) {
        scope.launch {
            saveMutex.withLock {
                val formOk = flushActiveFormFieldAwait(clearSelection = true)
                val draftOk = commitNewTextDraftIfPresentAwait()
                val editOk = contentEditingCoordinator.finishEditing().await()
                if (formOk && draftOk && editOk) {
                    applyModeTransition(
                        targetMode = targetMode,
                        preservedMarkupId = preservedMarkupId,
                    )
                }
            }
        }
    }

    fun requestExitEditMode() {
        val hasUnsavedDraft = uiState.newTextDraft?.text?.isNotBlank() == true || hasDirtyActiveFormDraft()
        if (vm.editor.value.dirty || contentEditingCoordinator.hasUnsavedChanges() || hasUnsavedDraft) {
            if (latestAutoSaveEnabled) {
                scope.launch {
                    saveMutex.withLock {
                        uiState.isSaving = true
                        try {
                            val formOk = flushActiveFormFieldAwait(clearSelection = true)
                            val draftOk = commitNewTextDraftIfPresentAwait()
                            val editOk = contentEditingCoordinator.finishEditing().await()
                            val saveOk = if (formOk && draftOk && editOk) {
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
    val backInterceptorEnabled = uiState.showInlineSearch ||
        uiState.showSplitMenu ||
        uiState.showModePicker ||
        uiState.showStylePopover ||
        uiState.showPageZoomPopover ||
        uiState.pendingSignatureDraft != null ||
        uiState.newTextDraft != null ||
        uiState.activeFormFieldName != null ||
        uiState.imageCropMode ||
        uiState.selectedImage != null ||
        uiState.selectedVector != null ||
        uiState.selectedInkId != null ||
        uiState.selectedShapeId != null ||
        uiState.selectedStampId != null ||
        uiState.selectedMarkupId != null ||
        isEditingTextInPlace ||
        editor.mode != EditorMode.Read ||
        editor.dirty
    val handleViewerBack: () -> Unit = {
        when {
            uiState.showInlineSearch -> {
                uiState.showInlineSearch = false
                uiState.inlineSearchQuery = ""
            }
            uiState.showSplitMenu -> uiState.showSplitMenu = false
            uiState.showModePicker -> uiState.showModePicker = false
            uiState.showStylePopover -> uiState.showStylePopover = false
            uiState.showPageZoomPopover -> uiState.showPageZoomPopover = false
            uiState.pendingSignatureDraft != null -> uiState.pendingSignatureDraft = null
            uiState.activeFormFieldName != null -> {
                keyboardController?.hide()
                scope.launch {
                    saveMutex.withLock {
                        flushActiveFormFieldAwait(clearSelection = true)
                    }
                }
            }
            uiState.newTextDraft != null -> {
                keyboardController?.hide()
                if (uiState.newTextDraft!!.text.isNotBlank()) {
                    commitNewTextDraftIfPresent()
                } else {
                    uiState.newTextDraft = null
                }
            }
            uiState.imageCropMode -> {
                uiState.imageCropMode = false
                uiState.selectedImage?.let { b -> uiState.imageCropRectPt = RectF(b.x, b.y, b.x + b.width, b.y + b.height) }
            }
            uiState.selectedImage != null -> {
                uiState.selectedImage = null
                contentEditingCoordinator.selectImage(null)
                uiState.imageCropRectPt = null
            }
            uiState.selectedVector != null -> {
                uiState.selectedVector = null
                uiState.showVectorStyle = false
            }
            uiState.selectedInkId != null -> uiState.selectedInkId = null
            uiState.selectedShapeId != null -> uiState.selectedShapeId = null
            uiState.selectedStampId != null -> uiState.selectedStampId = null
            uiState.selectedMarkupId != null -> uiState.selectedMarkupId = null
            isEditingTextInPlace -> {
                keyboardController?.hide()
                scope.launch {
                    saveMutex.withLock {
                        if (contentEditingCoordinator.hasUnsavedChanges()) {
                            if (contentEditingCoordinator.finishEditing().await()) {
                                uiState.selectedText = null
                            }
                        } else {
                            contentEditingCoordinator.discardEditing()
                            uiState.selectedText = null
                        }
                    }
                }
            }
            editor.mode != EditorMode.Read -> requestExitEditMode()
            else -> requestClose()
        }
    }
    val willExitViewerOrModeOnBack = !uiState.showInlineSearch &&
        !uiState.showSplitMenu &&
        !uiState.showModePicker &&
        !uiState.showStylePopover &&
        !uiState.showPageZoomPopover &&
        uiState.pendingSignatureDraft == null &&
        uiState.newTextDraft == null &&
        uiState.activeFormFieldName == null &&
        !uiState.imageCropMode &&
        uiState.selectedImage == null &&
        uiState.selectedVector == null &&
        uiState.selectedInkId == null &&
        uiState.selectedShapeId == null &&
        uiState.selectedStampId == null &&
        uiState.selectedMarkupId == null &&
        !isEditingTextInPlace &&
        (editor.mode != EditorMode.Read || editor.dirty)
    val viewerBackProgress = remember { androidx.compose.animation.core.Animatable(0f) }
    var viewerBackEdge by remember { mutableIntStateOf(androidx.activity.BackEventCompat.EDGE_LEFT) }
    val viewerCancelSpec = com.mattar.app.designsystem.theme.MattarMotion.PredictiveBack.cancelSpec()
    LaunchedEffect(backInterceptorEnabled, willExitViewerOrModeOnBack) {
        if ((!backInterceptorEnabled || !willExitViewerOrModeOnBack) && viewerBackProgress.value > 0f) {
            viewerBackProgress.snapTo(0f)
        }
    }
    if (LocalReducedMotion.current) {
        BackHandler(enabled = backInterceptorEnabled, onBack = handleViewerBack)
    } else {
        PredictiveBackHandler(enabled = backInterceptorEnabled) { progressFlow ->
            try {
                progressFlow.collect { backEvent ->
                    if (willExitViewerOrModeOnBack) {
                        viewerBackEdge = backEvent.swipeEdge
                        viewerBackProgress.snapTo(backEvent.progress.coerceIn(0f, 1f))
                    }
                }
                handleViewerBack()
                if (viewerBackProgress.value > 0f) {
                    scope.launch {
                        viewerBackProgress.animateTo(
                            targetValue = 0f,
                            animationSpec = viewerCancelSpec,
                        )
                    }
                }
            } catch (_: CancellationException) {
                if (viewerBackProgress.value > 0f) {
                    scope.launch {
                        viewerBackProgress.animateTo(
                            targetValue = 0f,
                            animationSpec = viewerCancelSpec,
                        )
                    }
                }
            }
        }
    }

    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            vm.closeEditor()
        }
    }

    if (editor.isLoading) {
        Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            LoadingOverlay(
                status = "Opening document…",
                subtitle = "Opening PDF",
                modifier = Modifier.fillMaxSize(),
            )
        }
        return
    }

    if (editor.requiresPassword && doc != null) {
        PasswordUnlockScreen(
            docName = doc.name,
            sizeBytes = doc.sizeBytes,
            errorMessage = editor.passwordError,
            isUnlocking = editor.isUnlocking,
            onUnlock = { password -> vm.unlockEditorDocument(password) },
            onBack = {
                vm.closeEditor()
                onBack()
            },
            modifier = modifier,
        )
        return
    }

    if (editor.error != null || doc == null || editor.session == null) {
        Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .semantics { liveRegion = LiveRegionMode.Assertive },
            ) {
                Text(stringResource(R.string.viewer_error_couldnt_open_title), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    editor.error ?: ViewerErrorMapper.map(ViewerErrorCode.DOCUMENT_UNAVAILABLE).message.asString(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledTonalButton(
                        onClick = {
                            vm.closeEditor()
                            onBack()
                        },
                        shape = CircleShape,
                    ) {
                        Text(stringResource(R.string.common_go_back))
                    }
                    if (doc != null) {
                        Button(
                            onClick = { vm.openEditor(doc, editor.mode) },
                            shape = CircleShape,
                        ) {
                            Text(stringResource(R.string.common_try_again))
                        }
                    }
                }
            }
        }
        return
    }

    val session = editor.session!!
    val pageCount = editor.pageCount

    val hasDirtyFormDraft = uiState.activeFormFieldName?.let { activeName ->
        val field = editor.formFields.firstOrNull { it.fullyQualifiedName == activeName }
        field != null && !field.isCheckbox && !field.isRadio && !field.isChoice &&
            uiState.activeFormDraftText != field.value
    } == true
    val hasAnyUnsavedChanges = editor.dirty ||
        contentSelection.hasUnsavedChanges ||
        uiState.newTextDraft?.text?.isNotBlank() == true ||
        hasDirtyFormDraft

    val editingBlock = if (editor.mode == EditorMode.Edit && contentSelection.isEditingInPlace) activeBlock else null
    val activeNewTextDraft = uiState.newTextDraft
    val draftCanUndo = remember(activeNewTextDraft?.id, draftHistoryRevision) { draftHistory.canUndo }
    val draftCanRedo = remember(activeNewTextDraft?.id, draftHistoryRevision) { draftHistory.canRedo }
    val topBarCanUndo = editor.canUndo ||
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
    val contextualTextActions: List<Pair<String, () -> Unit>> = when {
        editingBlock != null -> listOf(
            "Done editing block" to {
                keyboardController?.hide()
                scope.launch {
                    if (contentEditingCoordinator.finishEditing().await()) {
                        uiState.selectedText = null
                    }
                }
            },
            "Copy text" to {
                val live = contentEditingCoordinator.selectionState.value.liveText
                val textToCopy = if (live.isNotEmpty()) live else editingBlock.text
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("PDF text", textToCopy)))
                    vm.notify("Copied text")
                }
            },
            "Text editor" to { showAccessibleEditor = true },
            "Delete text block" to {
                keyboardController?.hide()
                vm.deleteTextBlock(editingBlock)
                contentEditingCoordinator.cancelEditing()
                uiState.selectedText = null
            },
            "Discard text changes" to {
                keyboardController?.hide()
                contentEditingCoordinator.discardEditing()
                uiState.selectedText = null
            },
        )
        activeNewTextDraft != null -> listOf(
            "Place text" to {
                keyboardController?.hide()
                scope.launch {
                    val ok = saveMutex.withLock { commitNewTextDraftIfPresentAwait() }
                    if (ok && editor.mode == EditorMode.Edit && editor.editTool == EditTool.Text) {
                        vm.setEditTool(EditTool.Select)
                    }
                }
            },
            "Discard text" to {
                keyboardController?.hide()
                uiState.newTextDraft = null
            },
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
    var viewerContainerHeightDp by remember { mutableStateOf(0.dp) }
    val availablePopoverMaxHeight = if (viewerContainerHeightDp > 0.dp) {
        (viewerContainerHeightDp - topBarClearance - 116.dp).coerceAtLeast(160.dp)
    } else {
        360.dp
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                viewerContainerHeightDp = with(viewerDensity) { size.height.toDp() }
            }
            .predictiveBackTransform(
                progressProvider = { viewerBackProgress.value },
                swipeEdgeProvider = { viewerBackEdge },
            )
            .background(MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.fillMaxSize()) {
            val canvasObscured = uiState.showSplitMenu || uiState.showStylePopover
            val tiledBitmapCache = remember(session) {
                com.mattar.app.pdf.TiledPageBitmapCache()
            }
            androidx.compose.runtime.DisposableEffect(tiledBitmapCache) {
                onDispose { tiledBitmapCache.clear() }
            }
            val orderedFormFields = remember(editor.formFields) {
                orderedAcroFormFields(editor.formFields)
            }
            val activeFormField = remember(orderedFormFields, uiState.activeFormFieldName) {
                val targetName = uiState.activeFormFieldName ?: return@remember null
                orderedFormFields.firstOrNull { it.fullyQualifiedName == targetName }
            }
            val formContainerWidthPx = LocalWindowInfo.current.containerSize.width
            val formDensity = LocalDensity.current
            val screenWidthDpForForm = with(formDensity) { formContainerWidthPx.toDp().value }
                .coerceAtLeast(240f)
            val commitActiveFormFieldIfDirty: () -> Unit = {
                activeFormField?.let { current ->
                    if (!current.isCheckbox && !current.isRadio && !current.isChoice &&
                        uiState.activeFormDraftText != current.value
                    ) {
                        vm.fillAcroFormField(current.fullyQualifiedName, uiState.activeFormDraftText)
                    }
                }
            }
            val activateInPlaceFormField: (AcroFormFieldInfo) -> Unit = { field ->
                if (activeFormField != null && activeFormField.fullyQualifiedName != field.fullyQualifiedName) {
                    commitActiveFormFieldIfDirty()
                }
                if (field.isSignature) {
                    uiState.activeFormFieldName = null
                    uiState.activeFormDraftText = ""
                    uiState.pendingSignatureField = field
                    uiState.fillSignInitialIsInitials = false
                    uiState.showFillSignPicker = true
                } else {
                    uiState.activeFormFieldName = field.fullyQualifiedName
                    uiState.activeFormDraftText = field.value
                    if (!field.isCheckbox && !field.isRadio && !field.isChoice) {
                        val pageWidthPt = session.pageInfo(field.pageIndex)?.widthPt?.coerceAtLeast(1f) ?: 612f
                        val estHeightDp = field.height * (screenWidthDpForForm / pageWidthPt)
                        if (shouldAutoZoomForFormField(estHeightDp, viewportController.zoomState.value)) {
                            viewportController.animateZoom(2.2f)
                            viewportController.animateScrollToPage(field.pageIndex)
                        }
                    }
                }
            }
            val commitAndAdvanceFormField: (AcroFormFieldInfo, String, Int) -> Unit = { field, newVal, delta ->
                if (newVal != field.value) {
                    vm.fillAcroFormField(field.fullyQualifiedName, newVal)
                }
                val idx = orderedFormFields.indexOfFirst { it.fullyQualifiedName == field.fullyQualifiedName }
                val nextIdx = idx + delta
                if (idx >= 0 && nextIdx in orderedFormFields.indices) {
                    val next = orderedFormFields[nextIdx]
                    activateInPlaceFormField(next)
                    if (next.pageIndex != viewportController.currentPageState.value) {
                        jumpToPage(next.pageIndex)
                    }
                } else {
                    uiState.activeFormFieldName = null
                    uiState.activeFormDraftText = ""
                }
            }
            val pageOverlays = rememberPageIndexedOverlays(
                textBlocks = editor.textBlocks,
                imageBlocks = editor.imageBlocks,
                vectorBlocks = editor.vectorBlocks,
                formFields = editor.formFields,
                inkAnnotations = editor.inkAnnotations,
                shapeAnnotations = editor.shapeAnnotations,
                stampAnnotations = editor.stampAnnotations,
                noteAnnotations = editor.noteAnnotations,
                markupAnnotations = editor.markupAnnotations,
            )

            PdfViewportCanvas(
                session = session,
                pageCount = pageCount,
                version = editor.version,
                controller = viewportController,
                layoutMode = com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode),
                fitToWidthLocked = profile.fitToWidthLocked,
                isReadMode = editor.mode == EditorMode.Read,
                pageColorTheme = com.mattar.app.model.PdfPageColorTheme.fromKey(profile.pdfPageColorTheme),
                reflowFontSizeSp = profile.reflowFontSizeSp,
                reflowLineSpacing = com.mattar.app.model.ReflowLineSpacing.fromKey(profile.reflowLineSpacing),
                onReflowFontSizeChange = { sizeSp ->
                    vm.prefsStore.updateProfile { it.copy(reflowFontSizeSp = sizeSp) }
                },
                searchQuery = if (uiState.showInlineSearch) uiState.inlineSearchQuery else "",
                searchMatchCase = uiState.inlineSearchMatchCase,
                activeSearchPageIndex = activeMatch?.pageIndex ?: -1,
                activeSearchOrdinalOnPage = if (activeMatch != null) {
                    inlineHits.take(inlineSearch.activeIndex).count { it.pageIndex == activeMatch.pageIndex }
                } else {
                    -1
                },
                onLoadReflowPageBlocks = vm::loadReflowTextBlocksForPage,
                onViewOriginalPage = { targetPage ->
                    val fixedMode = com.mattar.app.model.PdfViewLayoutMode.fixedFromKey(
                        profile.lastFixedPdfViewLayoutMode,
                    )
                    vm.prefsStore.updateProfile { it.copy(pdfViewLayoutMode = fixedMode.key) }
                    viewportController.scrollToPage(targetPage)
                },
                showScrubber = showScrubber,
                scrubberBottomInset = scrubberBottomInset,
                zoomResetTopInset = if (topBarVisible) topBarClearance else statusBarTop + 12.dp,
                showPageZoomPopover = uiState.showPageZoomPopover,
                onShowPageZoomPopoverChange = { uiState.showPageZoomPopover = it },
                onPageIndicatorClick = { uiState.showGoToPageDialog = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .semantics {
                        isTraversalGroup = true
                        traversalIndex = 1f
                        if (canvasObscured) {
                            hideFromAccessibility()
                        }
                    },
                contentPadding = PaddingValues(
                    top = topBarClearance,
                    bottom = if (isFormattingDocked) {
                        56.dp
                    } else if (editor.mode != EditorMode.Read) {
                        112.dp + navBarBottomPadding
                    } else {
                        96.dp + navBarBottomPadding
                    },
                ),
            ) { index, pageWidth, hostScope ->
                val activeHit = activeMatch
                val pageSearchHighlights = remember(inlineHits, inlineSearch.activeIndex, index) {
                    if (inlineHits.isEmpty()) {
                        emptyList()
                    } else {
                        inlineHits.flatMapIndexed { hitIdx, hit ->
                            if (hit.pageIndex == index && hitIdx != inlineSearch.activeIndex) {
                                hit.matchBounds
                            } else {
                                emptyList()
                            }
                        }
                    }
                }
                val pageActiveSearchHighlights = remember(activeHit, index) {
                    if (activeHit != null && activeHit.pageIndex == index) {
                        activeHit.matchBounds
                    } else {
                        emptyList()
                    }
                }
                val pageSlice = remember(pageOverlays, index) { pageOverlays.sliceForPage(index) }
                val zoomBucketFlow = remember(viewportController) {
                    viewportController.zoomState
                        .map { com.mattar.app.pdf.TiledPageLayout.quantizeZoomBucket(it) }
                        .distinctUntilChanged()
                }
                val zoomBucket by zoomBucketFlow.collectAsStateWithLifecycle(
                    initialValue = com.mattar.app.pdf.TiledPageLayout.quantizeZoomBucket(1f),
                )
                val latestHostScope by androidx.compose.runtime.rememberUpdatedState(hostScope)
                val zoomProvider = remember(viewportController) {
                    { viewportController.zoomState.value }
                }
                val visibleNormRectProvider = remember(index, listState, viewportController) {
                    {
                        val z = viewportController.zoomState.value
                        if (z < com.mattar.app.pdf.TiledPageLayout.TILED_RENDER_MIN_ZOOM) {
                            null
                        } else {
                            val hs = latestHostScope
                            val vpBounds = hs.visiblePageBoundsDpProvider()
                            if (vpBounds == null) {
                                null
                            } else {
                                val safePageW = hs.pageWidthDp.value.coerceAtLeast(1f)
                                val safePageH = hs.pageHeightDp.value.coerceAtLeast(1f)
                                val leftFrac = (vpBounds.left / safePageW).coerceIn(0f, 1f)
                                val rightFrac = (vpBounds.right / safePageW).coerceIn(leftFrac, 1f)
                                val topFrac = (vpBounds.top / safePageH).coerceIn(0f, 1f)
                                val bottomFrac = (vpBounds.bottom / safePageH).coerceIn(topFrac, 1f)
                                val steps = 32f
                                val qLeft = kotlin.math.floor((leftFrac - 0.04f).coerceIn(0f, 1f) * steps) / steps
                                val qTop = kotlin.math.floor((topFrac - 0.04f).coerceIn(0f, 1f) * steps) / steps
                                val qRight = kotlin.math.ceil((rightFrac + 0.04f).coerceIn(0f, 1f) * steps) / steps
                                val qBottom = kotlin.math.ceil((bottomFrac + 0.04f).coerceIn(0f, 1f) * steps) / steps
                                RectF(qLeft, qTop, qRight, qBottom)
                            }
                        }
                    }
                }
                PdfPageItem(
                    session = session,
                    pageIndex = index,
                    widthDp = pageWidth,
                    version = editor.version,
                    mode = editor.mode,
                    pageColorTheme = com.mattar.app.model.PdfPageColorTheme.fromKey(profile.pdfPageColorTheme),
                    textBlocks = pageSlice.textBlocks,
                    imageBlocks = pageSlice.imageBlocks,
                    inkAnnotations = pageSlice.inkAnnotations,
                    shapeAnnotations = pageSlice.shapeAnnotations,
                    stampAnnotations = pageSlice.stampAnnotations,
                    noteAnnotations = pageSlice.noteAnnotations,
                    markupAnnotations = pageSlice.markupAnnotations,
                    searchHighlightRects = pageSearchHighlights,
                    activeSearchHighlightRects = pageActiveSearchHighlights,
                    selectedImageId = uiState.selectedImage?.id ?: contentSelection.selectedImage?.id,
                    selectedInkId = uiState.selectedInkId,
                    selectedShapeId = uiState.selectedShapeId,
                    selectedStampId = uiState.selectedStampId,
                    selectedMarkupId = uiState.selectedMarkupId,
                    trackedSignatureImageIds = uiState.trackedSignatureImageIds,
                    pendingSignatureDraft = uiState.pendingSignatureDraft,
                    onPendingSignatureDraftChange = { uiState.pendingSignatureDraft = it },
                    onConfirmSignatureDraft = { draft ->
                        scope.launch {
                            val newId = vm.addSignaturePlacementAwait(
                                pageIndex = draft.pageIndex,
                                bitmap = draft.bitmap,
                                x = draft.xPt,
                                y = draft.yPt,
                                width = draft.widthPt,
                                height = draft.heightPt,
                            )
                            if (newId != null) {
                                uiState.trackedSignatureImageIds = uiState.trackedSignatureImageIds + newId
                            }
                            uiState.pendingSignatureDraft = null
                        }
                    },
                    onCancelSignatureDraft = { uiState.pendingSignatureDraft = null },
                    onNoteTap = { note ->
                        uiState.editingNote = note
                        uiState.showStickyNote = true
                    },
                    onNoteMove = { movedNote ->
                        vm.updateNoteAnnotation(movedNote)
                    },
                    pendingNotePosition = if (uiState.showStickyNote && uiState.editingNote == null && uiState.pendingNotePage == index) {
                        uiState.pendingNotePosition
                    } else {
                        null
                    },
                    onSelectMarkup = { id ->
                        uiState.showStylePopover = false
                        uiState.selectedMarkupId = id
                        if (id != null) {
                            uiState.selectedText = null
                            uiState.selectedImage = null
                            contentEditingCoordinator.selectImage(null)
                            uiState.selectedVector = null
                            contentEditingCoordinator.cancelEditing()
                            uiState.selectedInkId = null
                            uiState.selectedShapeId = null
                            uiState.selectedStampId = null
                            uiState.showVectorStyle = false
                        }
                    },
                    onUpdateMarkupColor = { markup, color ->
                        vm.updateTextMarkupColor(markup.pageIndex, markup.id, color)
                    },
                    onEditMarkupNote = { markup ->
                        uiState.editingMarkupForNote = markup
                    },
                    onDeleteMarkup = { markup ->
                        vm.deleteTextMarkupAnnotation(markup.pageIndex, markup.id)
                        uiState.selectedMarkupId = null
                    },
                    readSelectionClearNonce = uiState.readSelectionClearNonce,
                    onReadPageTap = {
                        uiState.showSplitMenu = false
                        uiState.readChromeVisible = !uiState.readChromeVisible
                    },
                    onReadTextCopied = { vm.notify("Copied to clipboard") },
                    onReadTextSearch = { query ->
                        uiState.inlineSearchQuery = query
                        uiState.showInlineSearch = true
                        uiState.readChromeVisible = true
                    },
                    onLoadPageLinks = vm::loadLinksForPage,
                    onLinkClicked = { link ->
                        when (val target = link.target) {
                            is PdfLinkTarget.ExternalUri -> {
                                uiState.pendingExternalLinkUri = target.uri
                            }
                            is PdfLinkTarget.InternalPage -> {
                                uiState.readChromeVisible = true
                                jumpToPageWithHistory(target.pageIndex)
                            }
                        }
                    },
                    vectorBlocks = pageSlice.vectorBlocks,
                    selectedVectorId = uiState.selectedVector?.id,
                    onSelectVector = { vector ->
                        uiState.showStylePopover = false
                        uiState.selectedVector = vector
                        if (vector != null) {
                            uiState.selectedText = null
                            uiState.selectedImage = null
                            contentEditingCoordinator.selectImage(null)
                            uiState.selectedInkId = null
                            uiState.selectedShapeId = null
                            uiState.selectedStampId = null
                            uiState.selectedMarkupId = null
                            scope.launch { contentEditingCoordinator.finishEditing().await() }
                        }
                    },
                    onVectorMoved = { vector, dx, dy -> vm.moveVector(vector, dx, dy) },
                    onOpenVectorStyle = { vector ->
                        uiState.selectedVector = vector
                        uiState.showVectorStyle = true
                    },
                    onDeleteVector = { vector ->
                        vm.deleteVector(vector)
                        if (uiState.selectedVector?.id == vector.id) {
                            uiState.selectedVector = null
                            uiState.showVectorStyle = false
                        }
                    },
                    editTool = editor.editTool,
                    annotateTool = editor.annotateTool,
                    shapeType = editor.shapeType,
                    signTool = editor.signTool,
                    formFields = pageSlice.formFields,
                    penColor = editor.penColor,
                    penWidth = editor.penStrokeWidth,
                    penOpacity = editor.penOpacity,
                    stylusOnlyMode = editor.stylusOnlyMode,
                    highlighterColor = editor.highlighterColor,
                    highlighterWidth = editor.highlighterStrokeWidth,
                    highlighterOpacity = editor.highlighterOpacity,
                    underlineColor = editor.underlineColor,
                    strikeoutColor = editor.strikeoutColor,
                    shapeColor = editor.shapeColor,
                    shapeStrokeWidth = editor.shapeStrokeWidth,
                    imageCropMode = uiState.imageCropMode,
                    imageAspectLocked = uiState.imageAspectLocked,
                    imageCropRectPt = uiState.imageCropRectPt,
                    newTextDraft = uiState.newTextDraft,
                    onNewTextDraftChange = { updated ->
                        val previous = uiState.newTextDraft
                        if (previous != null && previous.id == updated.id && previous.text != updated.text) {
                            draftHistory.recordBeforeTextChange(
                                before = TextEditSnapshot(
                                    text = previous.text,
                                    caretIndex = previous.text.length,
                                    selectionRange = null,
                                    formatting = previous.formatting,
                                ),
                                afterText = updated.text,
                            )
                            draftHistoryRevision++
                        }
                        uiState.newTextDraft = updated
                    },
                    hostScope = hostScope,
                    coordinator = contentEditingCoordinator,
                    onTextTap = { block ->
                        uiState.showStylePopover = false
                        commitNewTextDraftIfPresent()
                        uiState.selectedText = block
                        uiState.selectedImage = null
                        contentEditingCoordinator.selectImage(null)
                        uiState.imageCropMode = false
                        uiState.imageCropRectPt = null
                        uiState.selectedInkId = null
                        uiState.selectedShapeId = null
                        uiState.selectedStampId = null
                        uiState.selectedMarkupId = null
                        uiState.selectedVector = null
                        uiState.showVectorStyle = false
                        if (screenReaderOn || editor.mode != EditorMode.Edit) {
                            vm.setMode(EditorMode.Edit)
                            contentEditingCoordinator.selectText(block, startInPlaceEditing = true)
                        }
                    },
                    onImageTap = { block ->
                        uiState.showStylePopover = false
                        commitNewTextDraftIfPresent()
                        uiState.selectedImage = block
                        lastImageCounts[block.pageIndex] =
                            editor.imageBlocks.count { it.pageIndex == block.pageIndex }
                        uiState.selectedText = null
                        uiState.selectedInkId = null
                        uiState.selectedShapeId = null
                        uiState.selectedStampId = null
                        uiState.selectedMarkupId = null
                        uiState.selectedVector = null
                        uiState.showVectorStyle = false
                        uiState.imageCropMode = false
                        uiState.imageCropRectPt = RectF(block.x, block.y, block.x + block.width, block.y + block.height)
                        contentEditingCoordinator.selectImage(block)
                    },
                    onImageMoved = { block, dx, dy -> vm.moveImage(block, dx, dy) },
                    onImageResized = { block, nx, ny, nw, nh -> vm.resizeImage(block, nx, ny, nw, nh) },
                    onImageRotated = { block, deltaDeg -> vm.rotateImage(block, deltaDeg) },
                    onImageCropRectChanged = { uiState.imageCropRectPt = it },
                    onSelectInk = { id ->
                        uiState.showStylePopover = false
                        uiState.selectedInkId = id
                        if (id != null) {
                            uiState.selectedText = null
                            uiState.selectedImage = null
                            contentEditingCoordinator.selectImage(null)
                            uiState.selectedVector = null
                            contentEditingCoordinator.cancelEditing()
                            uiState.selectedShapeId = null
                            uiState.selectedStampId = null
                            uiState.selectedMarkupId = null
                            uiState.showVectorStyle = false
                        }
                    },
                    onUpdateInk = { updated -> vm.updateInkAnnotation(updated) },
                    onDeleteInk = { ink ->
                        vm.deleteInkAnnotation(ink.pageIndex, ink.id)
                        uiState.selectedInkId = null
                    },
                    onEraseInkAnnotations = { hitIds ->
                        vm.deleteInkAnnotations(index, hitIds)
                        if (uiState.selectedInkId in hitIds) {
                            uiState.selectedInkId = null
                        }
                    },
                    onSelectShape = { id ->
                        uiState.showStylePopover = false
                        uiState.selectedShapeId = id
                        if (id != null) {
                            uiState.selectedText = null
                            uiState.selectedImage = null
                            contentEditingCoordinator.selectImage(null)
                            uiState.selectedVector = null
                            contentEditingCoordinator.cancelEditing()
                            uiState.selectedInkId = null
                            uiState.selectedStampId = null
                            uiState.selectedMarkupId = null
                            uiState.showVectorStyle = false
                        }
                    },
                    onUpdateShape = { updated -> vm.updateShapeAnnotation(updated) },
                    onDeleteShape = { shape ->
                        vm.deleteShapeAnnotation(shape.pageIndex, shape.id)
                        uiState.selectedShapeId = null
                    },
                    onSelectStamp = { id ->
                        uiState.showStylePopover = false
                        uiState.selectedStampId = id
                        if (id != null) {
                            uiState.selectedText = null
                            uiState.selectedImage = null
                            contentEditingCoordinator.selectImage(null)
                            uiState.selectedVector = null
                            contentEditingCoordinator.cancelEditing()
                            uiState.selectedInkId = null
                            uiState.selectedShapeId = null
                            uiState.selectedMarkupId = null
                            uiState.showVectorStyle = false
                        }
                    },
                    onUpdateStamp = { updated -> vm.updateStampAnnotation(updated) },
                    onDeleteStamp = { stamp ->
                        vm.deleteStampAnnotation(stamp.pageIndex, stamp.id)
                        uiState.selectedStampId = null
                    },
                    onPageTap = {
                        if (activeFormField != null) {
                            commitActiveFormFieldIfDirty()
                            uiState.activeFormFieldName = null
                            uiState.activeFormDraftText = ""
                        }
                        uiState.showStylePopover = false
                        uiState.showSplitMenu = false
                        uiState.showModePicker = false
                        scope.launch {
                            saveMutex.withLock {
                                val draftOk = commitNewTextDraftIfPresentAwait()
                                val editOk = contentEditingCoordinator.finishEditing().await()
                                if (draftOk && editOk) {
                                    uiState.selectedText = null
                                }
                            }
                        }
                        uiState.selectedImage = null
                        contentEditingCoordinator.selectImage(null)
                        uiState.imageCropMode = false
                        uiState.imageCropRectPt = null
                        uiState.selectedInkId = null
                        uiState.selectedShapeId = null
                        uiState.selectedStampId = null
                        uiState.selectedMarkupId = null
                        uiState.selectedVector = null
                        uiState.showVectorStyle = false
                    },
                    onInkCompleted = { ink ->
                        uiState.showStylePopover = false
                        vm.addInkAnnotation(ink)
                    },
                    onTextMarkup = { block, tool ->
                        uiState.showStylePopover = false
                        when (tool) {
                            AnnotateTool.Highlight, AnnotateTool.Highlighter -> vm.addHighlight(
                                PdfHighlightAnnotation(
                                    id = UUID.randomUUID().toString(),
                                    pageIndex = block.pageIndex,
                                    x = block.x,
                                    y = block.y,
                                    width = block.width,
                                    height = block.height,
                                    color = editor.highlighterColor,
                                ),
                            )
                            AnnotateTool.Underline -> vm.addUnderline(
                                PdfUnderlineAnnotation(
                                    id = UUID.randomUUID().toString(),
                                    pageIndex = block.pageIndex,
                                    x = block.x,
                                    y = block.y,
                                    width = block.width,
                                    height = block.height,
                                    color = editor.underlineColor,
                                ),
                            )
                            AnnotateTool.Strikeout -> vm.addStrikeout(
                                PdfStrikeoutAnnotation(
                                    id = UUID.randomUUID().toString(),
                                    pageIndex = block.pageIndex,
                                    x = block.x,
                                    y = block.y,
                                    width = block.width,
                                    height = block.height,
                                    color = editor.strikeoutColor,
                                ),
                            )
                            else -> Unit
                        }
                    },
                    onSelectiveTextMarkup = { spans, tool ->
                        uiState.showStylePopover = false
                        when (tool) {
                            AnnotateTool.Highlight -> vm.addHighlights(
                                spans.map { span ->
                                    PdfHighlightAnnotation(
                                        id = UUID.randomUUID().toString(),
                                        pageIndex = span.pageIndex,
                                        x = span.rectPt.left,
                                        y = span.rectPt.top,
                                        width = span.rectPt.width(),
                                        height = span.rectPt.height(),
                                        color = editor.highlighterColor,
                                        opacity = editor.highlighterOpacity,
                                    )
                                },
                            )
                            AnnotateTool.Underline -> vm.addUnderlines(
                                spans.map { span ->
                                    val underlineHeight = (span.baselinePt + span.fontSizePt * 0.16f - span.rectPt.top)
                                        .coerceIn(4f, span.rectPt.height() + 2f)
                                    PdfUnderlineAnnotation(
                                        id = UUID.randomUUID().toString(),
                                        pageIndex = span.pageIndex,
                                        x = span.rectPt.left,
                                        y = span.rectPt.top,
                                        width = span.rectPt.width(),
                                        height = underlineHeight,
                                        color = editor.underlineColor,
                                    )
                                },
                            )
                            AnnotateTool.Strikeout -> vm.addStrikeouts(
                                spans.map { span ->
                                    PdfStrikeoutAnnotation(
                                        id = UUID.randomUUID().toString(),
                                        pageIndex = span.pageIndex,
                                        x = span.rectPt.left,
                                        y = span.rectPt.top,
                                        width = span.rectPt.width(),
                                        height = span.rectPt.height(),
                                        color = editor.strikeoutColor,
                                    )
                                },
                            )
                            else -> Unit
                        }
                    },
                    onDropNoteAt = { x, y ->
                        uiState.showStylePopover = false
                        uiState.pendingNotePage = index
                        uiState.pendingNotePosition = x to y
                        uiState.showStickyNote = true
                    },
                    onDropStampAt = { x, y ->
                        uiState.showStylePopover = false
                        uiState.pendingStampPage = index
                        uiState.pendingStampPosition = x to y
                        uiState.showStampPicker = true
                    },
                    onDropShapeAt = { type, x, y, w, h ->
                        uiState.showStylePopover = false
                        val shapeId = UUID.randomUUID().toString()
                        vm.addShapeAnnotation(
                            PdfShapeAnnotation(
                                id = shapeId,
                                pageIndex = index,
                                type = type,
                                x = x,
                                y = y,
                                width = w,
                                height = h,
                                strokeColor = editor.shapeColor,
                                strokeWidth = editor.shapeStrokeWidth,
                            ),
                        )
                        uiState.selectedShapeId = shapeId
                        uiState.selectedInkId = null
                        uiState.selectedStampId = null
                        uiState.selectedMarkupId = null
                        uiState.selectedText = null
                        uiState.selectedImage = null
                        uiState.selectedVector = null
                        uiState.showVectorStyle = false
                        contentEditingCoordinator.selectImage(null)
                        contentEditingCoordinator.cancelEditing()
                    },
                    onSignTapAt = { x, y ->
                        uiState.showStylePopover = false
                        val sig = uiState.activePlacedSignature
                        if (sig != null) {
                            val aspect = if (sig.height > 0) sig.width.toFloat() / sig.height.toFloat() else 2.1f
                            val placeW = if (uiState.isDrawingInitials) 76f else 150f
                            val placeH = (placeW / aspect.coerceIn(0.4f, 5f)).coerceIn(28f, 120f)
                            val info = editor.session?.pageInfo(index)
                            val clampedX = if (info != null) (x - placeW / 2f).coerceIn(0f, (info.widthPt - placeW).coerceAtLeast(0f)) else (x - placeW / 2f)
                            val clampedY = if (info != null) (y - placeH / 2f).coerceIn(0f, (info.heightPt - placeH).coerceAtLeast(0f)) else (y - placeH / 2f)
                            uiState.pendingSignatureDraft = PendingSignatureDraft(
                                pageIndex = index,
                                bitmap = sig,
                                xPt = clampedX,
                                yPt = clampedY,
                                widthPt = placeW,
                                heightPt = placeH,
                            )
                            uiState.activePlacedSignature = null
                        } else {
                            when (editor.signTool) {
                                SignTool.Check -> vm.addFormMark(index, "check", "✓", x - 9f, y - 9f, color = editor.signMarkColor)
                                SignTool.Cross -> vm.addFormMark(index, "cross", "✗", x - 9f, y - 9f, color = editor.signMarkColor)
                                SignTool.Dot -> vm.addFormMark(index, "dot", "•", x - 6f, y - 6f, color = editor.signMarkColor)
                                SignTool.Circle -> vm.addFormMark(index, "circle", "○", x - 9f, y - 9f, color = editor.signMarkColor)
                                SignTool.Line -> vm.addFormMark(index, "line", "—", x - 18f, y - 4f, color = editor.signMarkColor)
                                SignTool.Date -> {
                                    vm.addFormMark(index, "date", formatSignDate(editor.signDateFormat), x, y, color = editor.signMarkColor)
                                }
                                SignTool.Text -> {
                                    placeNewTextDraft(
                                        pageIndex = index,
                                        xPt = x,
                                        yPt = y,
                                        maxWidth = 240f,
                                        formatting = TextFormattingState(
                                            fontSize = 13f,
                                            color = editor.signMarkColor,
                                            fontName = "Helvetica",
                                            lineSpacingScale = 1.25f,
                                        ),
                                    )
                                }
                                SignTool.Signature -> {
                                    uiState.fillSignInitialIsInitials = false
                                    uiState.showFillSignPicker = true
                                }
                                SignTool.Initials -> {
                                    uiState.fillSignInitialIsInitials = true
                                    uiState.showFillSignPicker = true
                                }
                            }
                        }
                    },
                    onFormFieldTap = { field ->
                        if (field.isCheckbox) {
                            val isChecked = isAcroFormCheckboxChecked(field.value)
                            vm.fillAcroFormField(field.fullyQualifiedName, if (isChecked) "Off" else "Yes")
                        } else if (field.isRadio) {
                            vm.fillAcroFormField(field.fullyQualifiedName, resolveRadioToggleValue(field))
                        } else {
                            activateInPlaceFormField(field)
                        }
                    },
                    onAddTextTapAt = { x, y ->
                        uiState.showStylePopover = false
                        placeNewTextDraft(pageIndex = index, xPt = x, yPt = y)
                    },
                    onRedactArea = { bounds ->
                        uiState.pendingRedactArea = index to bounds
                    },
                    onRedactTextBlock = { block ->
                        uiState.pendingRedactBlock = block
                    },
                    onDeleteText = { block ->
                        vm.deleteTextBlock(block)
                        uiState.selectedText = null
                    },
                    workingFile = editor.workingFile,
                    rustBackend = vm.rustBackend,
                    keyboardRequestNonce = uiState.keyboardRequestNonce,
                    formatPanelExpanded = uiState.formatPanelExpanded,
                    formatPanelRequestNonce = uiState.formatPanelRequestNonce,
                    onOpenEditInSheet = { showAccessibleEditor = true },
                    onActiveInlineIssueChange = { activeInlineBannerMessage = it },
                    inlineBannerPulseNonce = inlineBannerPulseNonce,
                    accessibleInputEnabled = screenReaderOn,
                    onLoadPageTextBlocks = vm::loadTextBlocksForPageIfNeeded,
                    zoomBucket = zoomBucket,
                    zoomProvider = zoomProvider,
                    visibleNormRectProvider = visibleNormRectProvider,
                    tiledBitmapCache = tiledBitmapCache,
                    activeFormFieldName = uiState.activeFormFieldName,
                    activeFormDraftText = uiState.activeFormDraftText,
                    onFormFieldDraftChange = { uiState.activeFormDraftText = it },
                    onFormFieldActivate = activateInPlaceFormField,
                    onFormFieldCommit = { field, newVal ->
                        vm.fillAcroFormField(field.fullyQualifiedName, newVal)
                        if (field.isChoice) {
                            uiState.activeFormFieldName = null
                            uiState.activeFormDraftText = ""
                        }
                    },
                    onFormFieldAdvanceNext = {
                        activeFormField?.let { current ->
                            commitAndAdvanceFormField(current, uiState.activeFormDraftText, 1)
                        }
                    },
                    onFormFieldDismiss = {
                        activeFormField?.let { current ->
                            if (!current.isCheckbox && !current.isRadio && !current.isChoice &&
                                uiState.activeFormDraftText != current.value
                            ) {
                                vm.fillAcroFormField(current.fullyQualifiedName, uiState.activeFormDraftText)
                            }
                        }
                        uiState.activeFormFieldName = null
                        uiState.activeFormDraftText = ""
                    },
                )
            }

            if (activeFormField != null && !activeFormField.isCheckbox && !activeFormField.isRadio && !activeFormField.isChoice) {
                val activeIdx = orderedFormFields.indexOfFirst { it.fullyQualifiedName == activeFormField.fullyQualifiedName }
                FormFieldKeyboardAccessoryBar(
                    fieldLabel = activeFormField.partialName.ifBlank { "Form field" },
                    currentIndex = activeIdx.coerceAtLeast(0),
                    totalFields = orderedFormFields.size,
                    canGoPrev = activeIdx > 0,
                    canGoNext = activeIdx in 0 until orderedFormFields.lastIndex,
                    isDateField = activeFormField.fieldKind == com.mattar.app.model.AcroFormFieldKind.DATE,
                    dateFormatHint = activeFormField.dateFormatHint,
                    onDateSelected = { formatted ->
                        uiState.activeFormDraftText = formatted
                        vm.fillAcroFormField(activeFormField.fullyQualifiedName, formatted)
                    },
                    onPrev = { commitAndAdvanceFormField(activeFormField, uiState.activeFormDraftText, -1) },
                    onNext = { commitAndAdvanceFormField(activeFormField, uiState.activeFormDraftText, 1) },
                    onDone = {
                        keyboardController?.hide()
                        scope.launch {
                            saveMutex.withLock {
                                flushActiveFormFieldAwait(clearSelection = true)
                            }
                        }
                    },
                )
            }

            // Docked decluttered text formatting bar / sheet (replaces keyboard cleanly)
            LaunchedEffect(editingBlock == null && activeNewTextDraft == null) {
                if (editingBlock == null && activeNewTextDraft == null) {
                    uiState.formatPanelExpanded = false
                }
            }
            if (editingBlock != null) {
                var formatState by remember(editingBlock.id) {
                    mutableStateOf(contentSelection.formatting ?: editingBlock.defaultFormatting())
                }
                LaunchedEffect(editingBlock.id, contentSelection.formatting) {
                    contentSelection.formatting?.let { formatState = it }
                }
                ContentFormatBar(
                    formatState = formatState,
                    fontLabel = com.mattar.app.model.formatDisplayFontName(editingBlock.fontName),
                    onFormatChange = {
                        formatState = it
                        contentEditingCoordinator.updateFormatting(it)
                    },
                    onRequestKeyboard = { uiState.keyboardRequestNonce++ },
                    onFormatPanelExpandedChange = { expanded ->
                        uiState.formatPanelExpanded = expanded
                        if (expanded) uiState.formatPanelRequestNonce++
                    },
                )
            } else if (activeNewTextDraft != null) {
                ContentFormatBar(
                    formatState = activeNewTextDraft.formatting,
                    fontLabel = activeNewTextDraft.formatting.fontName,
                    onFormatChange = { updatedFmt ->
                        if (activeNewTextDraft.formatting != updatedFmt) {
                            draftHistory.recordBeforeFormattingChange(
                                before = TextEditSnapshot(
                                    text = activeNewTextDraft.text,
                                    caretIndex = activeNewTextDraft.text.length,
                                    selectionRange = null,
                                    formatting = activeNewTextDraft.formatting,
                                ),
                            )
                            draftHistoryRevision++
                        }
                        uiState.newTextDraft = activeNewTextDraft.copy(formatting = updatedFmt)
                    },
                    onRequestKeyboard = { uiState.keyboardRequestNonce++ },
                    onFormatPanelExpandedChange = { expanded ->
                        uiState.formatPanelExpanded = expanded
                        if (expanded) uiState.formatPanelRequestNonce++
                    },
                )
            }
        }

        // Top Overlay Chrome: EditorTopBar or unified InlineViewerSearchBar (zero viewport jump on toggle)
        LaunchedEffect(doc.id) {
            uiState.dismissReadOnlyBanner = false
        }
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = topBarVisible && !uiState.showInlineSearch,
                    enter = topChromeEnter,
                    exit = topChromeExit,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        EditorTopBar(
                            title = doc.name,
                            mode = editor.mode,
                            dirty = hasAnyUnsavedChanges,
                            isSaving = uiState.isSaving,
                            autoSaveEnabled = profile.autoSaveEnabled,
                            isAutoSaving = editor.isAutoSaving,
                            hasAutoSavedInSession = editor.hasAutoSavedInSession,
                            onToggleAutoSave = { enabled -> vm.setAutoSaveEnabled(enabled) },
                            onOpenInNewTab = { uiState.showOpenInNewTabPicker = true },
                            isSourceLinked = !doc.sourceUri.isNullOrBlank(),
                            isSourceWritable = doc.sourceWritable,
                            canUndo = topBarCanUndo,
                            canRedo = topBarCanRedo,
                            moreExpanded = uiState.showMore,
                            contextualActions = contextualTextActions,
                            onBack = ::requestClose,
                            onTitleClick = { uiState.showPages = true },
                            onExitMode = {
                                keyboardController?.hide()
                                requestExitEditMode()
                            },
                            onSaveOnly = {
                                performOrderedSave(
                                    exitToReadMode = false,
                                    forceSaveEvenIfClean = true,
                                )
                            },
                            onUndo = {
                                when {
                                    editingBlock != null -> {
                                        if (!contentEditingCoordinator.undoInSession() &&
                                            !contentEditingCoordinator.hasUnsavedChanges()
                                        ) {
                                            keyboardController?.hide()
                                            scope.launch {
                                                saveMutex.withLock {
                                                    contentEditingCoordinator.cancelEditing()
                                                    uiState.selectedText = null
                                                    vm.undoAwait()
                                                }
                                            }
                                        }
                                    }
                                    activeNewTextDraft != null -> {
                                        val currentSnapshot = TextEditSnapshot(
                                            text = activeNewTextDraft.text,
                                            caretIndex = activeNewTextDraft.text.length,
                                            selectionRange = null,
                                            formatting = activeNewTextDraft.formatting,
                                        )
                                        val restored = draftHistory.undo(currentSnapshot)
                                        if (restored != null) {
                                            draftHistoryRevision++
                                            uiState.newTextDraft = activeNewTextDraft.copy(
                                                text = restored.text,
                                                formatting = restored.formatting ?: activeNewTextDraft.formatting,
                                            )
                                        } else if (activeNewTextDraft.text.isBlank()) {
                                            keyboardController?.hide()
                                            scope.launch {
                                                saveMutex.withLock {
                                                    uiState.newTextDraft = null
                                                    vm.undoAwait()
                                                }
                                            }
                                        }
                                    }
                                    else -> {
                                        scope.launch {
                                            saveMutex.withLock {
                                                vm.undoAwait()
                                            }
                                        }
                                    }
                                }
                            },
                            onRedo = {
                                when {
                                    editingBlock != null -> {
                                        contentEditingCoordinator.redoInSession()
                                    }
                                    activeNewTextDraft != null -> {
                                        val currentSnapshot = TextEditSnapshot(
                                            text = activeNewTextDraft.text,
                                            caretIndex = activeNewTextDraft.text.length,
                                            selectionRange = null,
                                            formatting = activeNewTextDraft.formatting,
                                        )
                                        val restored = draftHistory.redo(currentSnapshot)
                                        if (restored != null) {
                                            draftHistoryRevision++
                                            uiState.newTextDraft = activeNewTextDraft.copy(
                                                text = restored.text,
                                                formatting = restored.formatting ?: activeNewTextDraft.formatting,
                                            )
                                        }
                                    }
                                    else -> {
                                        scope.launch {
                                            saveMutex.withLock {
                                                vm.redoAwait()
                                            }
                                        }
                                    }
                                }
                            },
                            onMoreClick = {
                                uiState.showSplitMenu = false
                                uiState.showModePicker = false
                                uiState.showStylePopover = false
                                uiState.showPageZoomPopover = false
                                uiState.showMore = true
                            },
                            onMoreDismiss = { uiState.showMore = false },
                            onOutlineBookmarks = { uiState.showOutlineBookmarks = true },
                            onGoToPage = { uiState.showGoToPageDialog = true },
                            onComments = { uiState.showComments = true },
                            onViewSettings = { uiState.showViewSettings = true },
                            onSearchClick = { uiState.showInlineSearch = !uiState.showInlineSearch },
                            onExport = {
                                scope.launch {
                                    saveMutex.withLock {
                                        val formOk = flushActiveFormFieldAwait(clearSelection = true)
                                        val draftOk = commitNewTextDraftIfPresentAwait()
                                        val editOk = contentEditingCoordinator.finishEditing().await()
                                        if (formOk && draftOk && editOk) {
                                            uiState.pendingExportIsFallback = false
                                            exportLauncher.launch(defaultExportFileName(doc.name))
                                        } else {
                                            vm.notify("Couldn't apply pending edits before exporting")
                                        }
                                    }
                                }
                            },
                            onConvert = { uiState.showConvertSheet = true },
                            onShare = {
                                scope.launch {
                                    saveMutex.withLock {
                                        val formOk = flushActiveFormFieldAwait(clearSelection = true)
                                        val draftOk = commitNewTextDraftIfPresentAwait()
                                        val editOk = contentEditingCoordinator.finishEditing().await()
                                        if (!formOk || !draftOk || !editOk) {
                                            vm.notify("Couldn't apply pending edits before sharing")
                                            return@withLock
                                        }
                                        val fileToShare = withContext(Dispatchers.IO) {
                                            runCatching { vm.shareFile() }.getOrNull()
                                        }
                                        if (fileToShare == null) {
                                            vm.notify("Couldn't prepare this PDF for sharing")
                                            return@withLock
                                        }
                                        runCatching { shareFile(context, fileToShare, "Share PDF") }
                                            .onFailure { vm.notify("Couldn't share this document") }
                                    }
                                }
                            },
                            onPrint = {
                                scope.launch {
                                    saveMutex.withLock {
                                        val formOk = flushActiveFormFieldAwait(clearSelection = true)
                                        val draftOk = commitNewTextDraftIfPresentAwait()
                                        val editOk = contentEditingCoordinator.finishEditing().await()
                                        if (!formOk || !draftOk || !editOk) {
                                            vm.notify("Couldn't apply pending edits before printing")
                                            return@withLock
                                        }
                                        val prepared = withContext(Dispatchers.IO) {
                                            runCatching { vm.preparePrintFile() }.getOrNull()
                                        }
                                        if (prepared == null) {
                                            vm.notify("Couldn't prepare this PDF for printing")
                                            return@withLock
                                        }
                                        val launched = runCatching { printPdfDocument(context, prepared) }.getOrDefault(false)
                                        if (!launched) {
                                            if (prepared.isTemporary && prepared.file.exists()) {
                                                runCatching { prepared.file.delete() }
                                            }
                                            vm.notify("Printing is unavailable on this device")
                                        }
                                    }
                                }
                            },
                            onPages = { uiState.showPages = true },
                            onCrop = {
                                if (!hasAnyUnsavedChanges) {
                                    uiState.showCrop = true
                                } else {
                                    scope.launch {
                                        saveMutex.withLock {
                                            val saved = commitPendingAndSave(
                                                coordinator = contentEditingCoordinator,
                                                commitDraft = {
                                                    flushActiveFormFieldAwait(clearSelection = true) &&
                                                        commitNewTextDraftIfPresentAwait()
                                                },
                                                isDirty = { vm.editor.value.dirty },
                                                saveDocument = {
                                                    vm.saveEditorDetailedAwait(silent = true).savedLocally
                                                },
                                                forceSaveEvenIfClean = false,
                                            )
                                            if (saved == OrderedSaveResult.Saved || saved == OrderedSaveResult.NothingToSave) {
                                                uiState.showCrop = true
                                            } else {
                                                vm.notify("Save your pending edits before cropping")
                                            }
                                        }
                                    }
                                }
                            },
                            onWatermark = { uiState.showWatermark = true },
                            onProtect = { uiState.showProtect = true },
                            onMetadata = { uiState.showMetadata = true },
                        )
                        if (showDocumentTabStrip) {
                            DocumentTabStrip(
                                tabs = openTabs,
                                activeDocId = doc.id,
                                activeTabDirty = hasAnyUnsavedChanges,
                                onSelectTab = { tabDocId ->
                                    if (tabDocId != doc.id) {
                                        vm.switchToTab(tabDocId)
                                    }
                                },
                                onCloseTab = { tabDocId ->
                                    requestCloseTab(tabDocId)
                                },
                                onAddTab = { uiState.showOpenInNewTabPicker = true },
                            )
                        }
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = uiState.showInlineSearch,
                    enter = topChromeEnter,
                    exit = topChromeExit,
                ) {
                    val searchThumbRenderer = remember(editor.session) {
                        val activeSession = editor.session
                        if (activeSession != null) {
                            val fn: suspend (Int) -> Bitmap? = { pageIndex ->
                                activeSession.renderPageSuspend(pageIndex, 160)
                            }
                            fn
                        } else {
                            null
                        }
                    }
                    InlineViewerSearchBar(
                        query = uiState.inlineSearchQuery,
                        matchCase = uiState.inlineSearchMatchCase,
                        search = inlineSearch,
                        onQueryChange = { uiState.inlineSearchQuery = it },
                        onToggleMatchCase = { uiState.inlineSearchMatchCase = !uiState.inlineSearchMatchCase },
                        onReplaceAll = if (editor.mode != EditorMode.Read) {
                            { query, replacement, matchCase ->
                                vm.replaceTextInDocument(query, replacement, matchCase)
                            }
                        } else {
                            null
                        },
                        onJumpToPage = { page ->
                            jumpToPageWithHistory(page)
                        },
                        renderThumbnail = searchThumbRenderer,
                        documentVersion = editor.version,
                        onClose = {
                            uiState.showInlineSearch = false
                            uiState.inlineSearchQuery = ""
                        },
                        applyStatusBarPadding = true,
                    )
                }
            }
            val showReadOnlyNotice = topBarVisible &&
                !uiState.showInlineSearch &&
                editor.mode != EditorMode.Read &&
                !doc.sourceUri.isNullOrBlank() &&
                !doc.sourceWritable &&
                !uiState.dismissReadOnlyBanner
            AnimatedVisibility(
                visible = showReadOnlyNotice,
                enter = topChromeEnter,
                exit = topChromeExit,
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("viewer_readonly_banner"),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    tonalElevation = 2.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Info,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.viewer_readonly_banner),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                uiState.pendingExportIsFallback = true
                                uiState.pendingCloseAfterExport = false
                                exportLauncher.launch(defaultExportFileName(doc.name))
                            },
                            modifier = Modifier.testTag("viewer_readonly_save_copy"),
                        ) {
                            Text(stringResource(R.string.viewer_save_copy))
                        }
                        IconButton(
                            onClick = { uiState.dismissReadOnlyBanner = true },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("viewer_readonly_dismiss"),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Close,
                                contentDescription = "Dismiss read-only notice",
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        // Jump-back floating chip (after Outline / Bookmarks / Search / Comments navigation)
        val jumpBackPage by viewportController.previousPageBeforeJump.collectAsStateWithLifecycle()
        AnimatedVisibility(
            visible = jumpBackPage != null && !isFormattingDocked && (editor.mode != EditorMode.Read || uiState.readChromeVisible),
            enter = bottomChromeEnter,
            exit = bottomChromeExit,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = 16.dp, bottom = if (editor.mode == EditorMode.Read) 84.dp else 96.dp),
        ) {
            val targetJumpBack = jumpBackPage
            if (targetJumpBack != null) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shadowElevation = 4.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable {
                                viewportController.clearJumpBack()
                                jumpToPage(targetJumpBack)
                            }
                            .padding(start = 12.dp, end = 0.dp)
                            .testTag("viewer_jump_back_chip"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(MaterialSymbols.ArrowBack, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(
                            text = stringResource(R.string.viewer_jump_back_to_page, targetJumpBack + 1),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        IconButton(
                            onClick = { viewportController.clearJumpBack() },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("viewer_jump_back_dismiss"),
                        ) {
                            Icon(MaterialSymbols.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        // -----------------------------------------------------------------------------------------
        // View Mode: Shared bottom row for optional Fill Form chip and Edit split button
        // -----------------------------------------------------------------------------------------
        val showFillFormChip = shouldShowFillFormChip(
            mode = editor.mode,
            readChromeVisible = uiState.readChromeVisible,
            hasFormFields = editor.formFields.isNotEmpty(),
            dismissed = uiState.dismissFillFormChip,
            showSplitMenu = uiState.showSplitMenu,
            showInlineSearch = uiState.showInlineSearch,
        )
        val showReadSplitButton = editor.mode == EditorMode.Read && uiState.readChromeVisible && !uiState.showInlineSearch
        if (showFillFormChip || showReadSplitButton) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 20.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showFillFormChip,
                        enter = bottomChromeEnter,
                        exit = bottomChromeExit,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            shadowElevation = 4.dp,
                        ) {
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable { enterMode(EditorMode.Sign) }
                                    .padding(start = 14.dp, end = 0.dp)
                                    .testTag("viewer_fill_form_chip"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(MaterialSymbols.ListAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    text = stringResource(R.string.viewer_fill_form),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                IconButton(
                                    onClick = { uiState.dismissFillFormChip = true },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("viewer_fill_form_dismiss"),
                                ) {
                                    Icon(MaterialSymbols.Close, contentDescription = "Dismiss fill form hint", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.width(8.dp))

                AnimatedVisibility(
                    visible = showReadSplitButton,
                    enter = bottomChromeEnter,
                    exit = bottomChromeExit,
                ) {
                    EditorViewSplitButton(
                        primaryMode = uiState.lastEditingMode,
                        expanded = uiState.showSplitMenu,
                        onPrimaryClick = { enterMode(uiState.lastEditingMode) },
                        onToggleMenu = { uiState.showSplitMenu = !uiState.showSplitMenu },
                        onDismiss = { uiState.showSplitMenu = false },
                        onSelectMode = { selectedMode -> enterMode(selectedMode) },
                    )
                }
            }
        }

        // -----------------------------------------------------------------------------------------
        // Active Editing Modes: Single Floating Toolbar + On-Demand Style Popover
        // -----------------------------------------------------------------------------------------
        if (editor.mode != EditorMode.Read && !contentSelection.isEditingInPlace && uiState.newTextDraft == null && !uiState.showInlineSearch) {
            val activeImage = uiState.selectedImage
            val scheme = MaterialTheme.colorScheme

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (activeImage != null && (editor.mode == EditorMode.Edit || (editor.mode == EditorMode.Sign && activeImage.id in uiState.trackedSignatureImageIds))) {
                    ImageSelectionActionBar(
                        cropMode = uiState.imageCropMode,
                        aspectLocked = uiState.imageAspectLocked,
                        onToggleCrop = {
                            if (uiState.imageCropMode) {
                                uiState.imageCropMode = false
                                uiState.imageCropRectPt = RectF(
                                    activeImage.x,
                                    activeImage.y,
                                    activeImage.x + activeImage.width,
                                    activeImage.y + activeImage.height,
                                )
                            } else {
                                uiState.imageCropRectPt = RectF(
                                    activeImage.x,
                                    activeImage.y,
                                    activeImage.x + activeImage.width,
                                    activeImage.y + activeImage.height,
                                )
                                uiState.imageCropMode = true
                            }
                        },
                        onApplyCrop = {
                            val rect = uiState.imageCropRectPt
                            if (rect != null && rect.width() >= 12f && rect.height() >= 12f) {
                                vm.cropImage(activeImage, rect.left, rect.top, rect.width(), rect.height())
                            }
                            uiState.imageCropMode = false
                            uiState.imageCropRectPt = null
                        },
                        onResetCrop = {
                            uiState.imageCropRectPt = RectF(
                                activeImage.x,
                                activeImage.y,
                                activeImage.x + activeImage.width,
                                activeImage.y + activeImage.height,
                            )
                        },
                        onRotate90 = { vm.rotateImage(activeImage, 90f) },
                        onFlipHorizontal = { vm.flipImage(activeImage, horizontal = true, vertical = false) },
                        onToggleAspectLock = { uiState.imageAspectLocked = !uiState.imageAspectLocked },
                        onReplace = {
                            uiState.pendingReplace = activeImage
                            uiState.pendingAddImage = false
                            uiState.pendingImportSignatureImage = false
                            imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        onDelete = {
                            vm.deleteImage(activeImage)
                            uiState.selectedImage = null
                            contentEditingCoordinator.selectImage(null)
                            uiState.imageCropMode = false
                            uiState.imageCropRectPt = null
                        },
                    )
                } else {
                    // On-demand Style Popover (ONLY visible when user explicitly taps Tune or re-taps active tool)
                    AnimatedVisibility(
                        visible = uiState.showStylePopover && editor.mode == EditorMode.Annotate,
                        enter = expandVertically(
                            expandFrom = Alignment.Bottom,
                            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                        ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                        exit = shrinkVertically(
                            shrinkTowards = Alignment.Bottom,
                            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                        ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                    ) {
                        AnnotateStylePopover(
                            tool = editor.annotateTool,
                            penColor = editor.penColor,
                            penWidth = editor.penStrokeWidth,
                            penOpacity = editor.penOpacity,
                            highlighterColor = editor.highlighterColor,
                            highlighterWidth = editor.highlighterStrokeWidth,
                            highlighterOpacity = editor.highlighterOpacity,
                            underlineColor = editor.underlineColor,
                            strikeoutColor = editor.strikeoutColor,
                            shapeColor = editor.shapeColor,
                            shapeWidth = editor.shapeStrokeWidth,
                            shapeType = editor.shapeType,
                            onPenColor = vm::setPenColor,
                            onPenWidth = vm::setPenStrokeWidth,
                            onPenOpacity = vm::setPenOpacity,
                            onHighlighterColor = vm::setHighlighterColor,
                            onHighlighterWidth = vm::setHighlighterStrokeWidth,
                            onHighlighterOpacity = vm::setHighlighterOpacity,
                            onUnderlineColor = vm::setUnderlineColor,
                            onStrikeoutColor = vm::setStrikeoutColor,
                            onShapeColor = vm::setShapeColor,
                            onShapeWidth = vm::setShapeStrokeWidth,
                            onShapeType = vm::setShapeType,
                            onSelectHighlightMode = { hlTool -> vm.setAnnotateTool(hlTool) },
                            stylusOnlyMode = editor.stylusOnlyMode,
                            onStylusOnlyModeChange = vm::setStylusOnlyMode,
                            onClose = { uiState.showStylePopover = false },
                            maxHeight = availablePopoverMaxHeight,
                        )
                    }

                    val showStylusOnlyPill = editor.mode == EditorMode.Annotate &&
                        editor.stylusOnlyMode &&
                        (
                            editor.annotateTool == AnnotateTool.Pen ||
                                editor.annotateTool == AnnotateTool.Highlighter ||
                                editor.annotateTool == AnnotateTool.Eraser
                        )
                    AnimatedVisibility(
                        visible = showStylusOnlyPill,
                        enter = fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                        exit = fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                    ) {
                        val stylusIndicatorCd = stringResource(R.string.viewer_stylus_only_indicator_cd)
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(CircleShape)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = stylusIndicatorCd,
                                    onClick = { uiState.showStylePopover = true },
                                )
                                .semantics { contentDescription = stylusIndicatorCd }
                                .testTag("viewer_stylus_only_indicator"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = scheme.secondaryContainer,
                                contentColor = scheme.onSecondaryContainer,
                                shadowElevation = 2.dp,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Draw,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.editor_stylus_only),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = uiState.showStylePopover && editor.mode == EditorMode.Sign,
                        enter = expandVertically(
                            expandFrom = Alignment.Bottom,
                            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                        ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                        exit = shrinkVertically(
                            shrinkTowards = Alignment.Bottom,
                            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                        ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                    ) {
                        SignStylePopover(
                            signTool = editor.signTool,
                            signDateFormat = editor.signDateFormat,
                            signMarkColor = editor.signMarkColor,
                            onSelectSignTool = { tool ->
                                uiState.activePlacedSignature = null
                                vm.setSignTool(tool)
                            },
                            onSelectDateFormat = vm::setSignDateFormat,
                            onSelectMarkColor = vm::setSignMarkColor,
                            onClose = { uiState.showStylePopover = false },
                            maxHeight = availablePopoverMaxHeight,
                        )
                    }

                    // Determine companion Style/Forms Orb state
                    val isAnnotateCustomizable = editor.mode == EditorMode.Annotate && editor.annotateTool in listOf(
                        AnnotateTool.Highlight,
                        AnnotateTool.Highlighter,
                        AnnotateTool.Pen,
                        AnnotateTool.Underline,
                        AnnotateTool.Strikeout,
                        AnnotateTool.Eraser,
                        AnnotateTool.Shape,
                        AnnotateTool.Rectangle,
                        AnnotateTool.Circle,
                        AnnotateTool.Arrow,
                        AnnotateTool.Line,
                    )
                    val isSignCustomizable = editor.mode == EditorMode.Sign && (
                        editor.signTool in listOf(SignTool.Check, SignTool.Cross, SignTool.Dot, SignTool.Circle, SignTool.Line, SignTool.Date)
                    )
                    val showFormsOrb = editor.mode == EditorMode.Sign && editor.formFields.isNotEmpty()

                    // Two floating surfaces: Floating Toolbar (with integrated style/forms trigger) + Companion Mode Selector
                    Row(
                        modifier = Modifier
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            modifier = Modifier
                                .weight(1f, fill = false),
                            shape = CircleShape,
                            color = scheme.surfaceContainerHigh,
                            contentColor = scheme.onSurface,
                            tonalElevation = 0.dp,
                            shadowElevation = 6.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(FloatingToolbarPillPadding),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val toolbarFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                                AnimatedContent(
                                    targetState = editor.mode,
                                    modifier = Modifier.weight(1f, fill = false),
                                    transitionSpec = {
                                        fadeIn(animationSpec = toolbarFadeSpec) togetherWith
                                            fadeOut(animationSpec = toolbarFadeSpec)
                                    },
                                    label = "editor_floating_toolbar",
                                ) { activeMode ->
                                    if (activeMode == EditorMode.Annotate) {
                                        AnnotateToolStrip(
                                            activeTool = editor.annotateTool,
                                            hasCompanionTuneButton = isAnnotateCustomizable,
                                            highlighterColor = editor.highlighterColor,
                                            penColor = editor.penColor,
                                            underlineColor = editor.underlineColor,
                                            strikeoutColor = editor.strikeoutColor,
                                            shapeColor = editor.shapeColor,
                                            onSelectTool = { tool, toggleStyleIfSame ->
                                                uiState.selectedInkId = null
                                                uiState.selectedShapeId = null
                                                uiState.selectedStampId = null
                                                uiState.selectedMarkupId = null
                                                val isSameGroup = when (tool) {
                                                    AnnotateTool.Highlight -> editor.annotateTool == AnnotateTool.Highlight || editor.annotateTool == AnnotateTool.Highlighter
                                                    AnnotateTool.Shape -> editor.annotateTool in listOf(
                                                        AnnotateTool.Shape,
                                                        AnnotateTool.Rectangle,
                                                        AnnotateTool.Circle,
                                                        AnnotateTool.Arrow,
                                                        AnnotateTool.Line,
                                                    )
                                                    else -> editor.annotateTool == tool
                                                }
                                                if (toggleStyleIfSame && isSameGroup) {
                                                    uiState.showStylePopover = !uiState.showStylePopover
                                                } else {
                                                    uiState.showStylePopover = false
                                                    vm.setAnnotateTool(tool)
                                                }
                                            },
                                        )
                                    } else {
                                        Row(
                                            modifier = Modifier
                                                .horizontalScroll(rememberScrollState()),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            when (activeMode) {
                                                EditorMode.Edit -> {
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.TouchApp,
                                                        contentDescription = "Select",
                                                        selected = editor.editTool == EditTool.Select,
                                                        tag = "tool_edit_select",
                                                        onClick = { vm.setEditTool(EditTool.Select) },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.TextFields,
                                                        contentDescription = "Add text",
                                                        selected = editor.editTool == EditTool.Text,
                                                        tag = "tool_edit_text",
                                                        onClick = {
                                                            uiState.showStylePopover = false
                                                            uiState.selectedText = null
                                                            uiState.selectedImage = null
                                                            contentEditingCoordinator.selectImage(null)
                                                            uiState.imageCropMode = false
                                                            uiState.imageCropRectPt = null
                                                            contentEditingCoordinator.cancelEditing()
                                                            if (editor.editTool == EditTool.Text) {
                                                                commitNewTextDraftIfPresent()
                                                                vm.setEditTool(EditTool.Select)
                                                            } else {
                                                                vm.setEditTool(EditTool.Text)
                                                            }
                                                        },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.Image,
                                                        contentDescription = "Add image",
                                                        selected = false,
                                                        tag = "tool_edit_image",
                                                        onClick = {
                                                            uiState.pendingAddImage = true
                                                            uiState.pendingReplace = null
                                                            uiState.pendingImportSignatureImage = false
                                                            imagePicker.launch(
                                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                                            )
                                                        },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.Security,
                                                        contentDescription = "Redact",
                                                        selected = editor.editTool == EditTool.Redact,
                                                        tag = "tool_edit_redact",
                                                        onClick = {
                                                            if (editor.editTool == EditTool.Redact) {
                                                                vm.setEditTool(EditTool.Select)
                                                            } else {
                                                                vm.setEditTool(EditTool.Redact)
                                                            }
                                                        },
                                                    )
                                                }

                                                EditorMode.Sign -> {
                                                    val isMarkActive = editor.signTool in listOf(
                                                        SignTool.Check,
                                                        SignTool.Cross,
                                                        SignTool.Dot,
                                                        SignTool.Circle,
                                                        SignTool.Line,
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.InkPen,
                                                        contentDescription = "Signature",
                                                        selected = uiState.activePlacedSignature != null ||
                                                            editor.signTool == SignTool.Signature ||
                                                            editor.signTool == SignTool.Initials,
                                                        tag = "tool_sign_signature",
                                                        onClick = {
                                                            uiState.showStylePopover = false
                                                            vm.setSignTool(SignTool.Signature)
                                                            uiState.fillSignInitialIsInitials = false
                                                            uiState.isDrawingInitials = false
                                                            uiState.showFillSignPicker = true
                                                        },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.TextFields,
                                                        contentDescription = "Fill text",
                                                        selected = uiState.activePlacedSignature == null && editor.signTool == SignTool.Text,
                                                        tag = "tool_sign_text",
                                                        onClick = {
                                                            uiState.showStylePopover = false
                                                            uiState.activePlacedSignature = null
                                                            vm.setSignTool(SignTool.Text)
                                                        },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.CheckBox,
                                                        contentDescription = "Form marks",
                                                        selected = uiState.activePlacedSignature == null && isMarkActive,
                                                        colorDotArgb = editor.signMarkColor,
                                                        tag = "tool_sign_marks",
                                                        onClick = {
                                                            uiState.activePlacedSignature = null
                                                            if (isMarkActive) {
                                                                uiState.showStylePopover = !uiState.showStylePopover
                                                            } else {
                                                                uiState.showStylePopover = false
                                                                vm.setSignTool(SignTool.Check)
                                                            }
                                                        },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.DateRange,
                                                        contentDescription = "Date stamp",
                                                        selected = uiState.activePlacedSignature == null && editor.signTool == SignTool.Date,
                                                        tag = "tool_sign_date",
                                                        onClick = {
                                                            uiState.activePlacedSignature = null
                                                            if (editor.signTool == SignTool.Date) {
                                                                uiState.showStylePopover = !uiState.showStylePopover
                                                            } else {
                                                                uiState.showStylePopover = false
                                                                vm.setSignTool(SignTool.Date)
                                                            }
                                                        },
                                                    )
                                                }

                                                else -> Unit
                                            }
                                        }
                                    }
                                }

                                // Pinned integrated Style trigger inside the Floating Toolbar
                                AnimatedVisibility(
                                    visible = isAnnotateCustomizable || isSignCustomizable,
                                    enter = expandHorizontally(
                                        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                    ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                                    exit = shrinkHorizontally(
                                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                    ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(start = 4.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(1.dp)
                                                .height(22.dp)
                                                .background(scheme.outlineVariant.copy(alpha = 0.45f)),
                                        )
                                        CircularTonalToolbarButton(
                                            icon = MaterialSymbols.Tune,
                                            contentDescription = "Customize tool style",
                                            selected = uiState.showStylePopover,
                                            tag = "editor_style_orb",
                                            role = Role.Button,
                                            onClick = {
                                                uiState.showModePicker = false
                                                uiState.showStylePopover = !uiState.showStylePopover
                                            },
                                        )
                                    }
                                }

                                // Pinned integrated AcroForm Fields trigger inside the Floating Toolbar (Sign mode)
                                AnimatedVisibility(
                                    visible = showFormsOrb,
                                    enter = expandHorizontally(
                                        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                    ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                                    exit = shrinkHorizontally(
                                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                    ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(start = 4.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(1.dp)
                                                .height(22.dp)
                                                .background(scheme.outlineVariant.copy(alpha = 0.45f)),
                                        )
                                        CircularTonalToolbarButton(
                                            icon = MaterialSymbols.ListAlt,
                                            contentDescription = "Fill form fields",
                                            selected = uiState.showFillAcroForm,
                                            tag = "editor_forms_orb",
                                            role = Role.Button,
                                            onClick = {
                                                uiState.showModePicker = false
                                                uiState.showFillAcroForm = true
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        // Single trailing companion button: Mode Selector (icon + ^)
                        EditorModeMenuButton(
                            currentMode = editor.mode,
                            expanded = uiState.showModePicker,
                            onToggle = {
                                uiState.showStylePopover = false
                                uiState.showModePicker = !uiState.showModePicker
                            },
                            onDismiss = { uiState.showModePicker = false },
                            onSelectMode = { selectedMode -> enterMode(selectedMode) },
                        )
                    }
                }
            }
        }
    }

    // Accessible plain-text fallback dialog when TalkBack is active or requested from menu
    if (editingBlock != null) {
        val formatState = contentSelection.formatting ?: editingBlock.defaultFormatting()
        var applyingText by remember(editingBlock.id) { mutableStateOf(false) }
        if (showAccessibleEditor) {
            val fullSelection by contentEditingCoordinator.selectionState.collectAsStateWithLifecycle()
            val editingThisBlock = fullSelection.selectedText?.id == editingBlock.id
            TextEditSheet(
                block = editingBlock,
                initialText = if (editingThisBlock) fullSelection.liveText else editingBlock.text,
                initialFormatting = formatState,
                onDismiss = { showAccessibleEditor = false },
                dismissOnApply = false,
                applyInProgress = applyingText,
                onEditInPlace = { showAccessibleEditor = false },
                onApply = { text, formatting ->
                    if (!applyingText) {
                        scope.launch {
                            applyingText = true
                            try {
                                if (contentEditingCoordinator.commitInPlaceText(
                                        block = editingBlock,
                                        newText = text,
                                        formatting = formatting,
                                        bypassLivePreview = true,
                                    )
                                ) {
                                    showAccessibleEditor = false
                                    uiState.selectedText = null
                                }
                            } finally {
                                applyingText = false
                            }
                        }
                    }
                },
                onDelete = {
                    vm.deleteTextBlock(editingBlock)
                    contentEditingCoordinator.cancelEditing()
                    uiState.selectedText = null
                },
            )
        }
    }

    val activeVector = uiState.selectedVector
    if (uiState.showVectorStyle && activeVector != null) {
        var vectorFill by remember(activeVector.id) { mutableStateOf(activeVector.fillColorArgb) }
        var vectorStroke by remember(activeVector.id) { mutableStateOf(activeVector.strokeColorArgb) }
        var vectorStrokeWidth by remember(activeVector.id) { mutableFloatStateOf(activeVector.strokeWidthPt) }

        fun applyVectorStyle() {
            vm.recolorVector(activeVector, vectorFill, vectorStroke, vectorStrokeWidth)
        }
        MattarModalBottomSheet(
            onDismissRequest = { uiState.showVectorStyle = false },
            paneTitle = "Shape style",
        ) {
            VectorStyleSheet(
                vector = activeVector,
                onFillChange = {
                    vectorFill = it
                    applyVectorStyle()
                },
                onStrokeChange = {
                    vectorStroke = it
                    applyVectorStyle()
                },
                onStrokeWidthChange = {
                    vectorStrokeWidth = it
                    applyVectorStyle()
                },
                onDelete = {
                    vm.deleteVector(activeVector)
                    uiState.selectedVector = null
                    uiState.showVectorStyle = false
                },
                onDone = { uiState.showVectorStyle = false },
            )
        }
    }

    val saveConvertedFiles = rememberConvertedFilesSaver(
        onSaved = { count ->
            vm.notify(
                com.mattar.app.model.UiText.plural(R.plurals.viewer_saved_converted_files, count, count),
            )
        },
        onError = { msg -> vm.notify(msg) },
    )

    if (uiState.showConvertSheet) {
        var convertSubmitting by remember(doc.id) { mutableStateOf(false) }
        var convertProgress by remember(doc.id) { mutableStateOf<Float?>(null) }
        var convertError by remember(doc.id) { mutableStateOf<String?>(null) }
        var convertJob by remember(doc.id) { mutableStateOf<Job?>(null) }
        DisposableEffect(doc.id) {
            onDispose {
                convertJob?.cancel()
                convertJob = null
            }
        }
        val previewPdfFile by androidx.compose.runtime.produceState<java.io.File?>(
            initialValue = null,
            key1 = editor.workingFile,
            key2 = editor.version,
        ) {
            value = withContext(Dispatchers.IO) {
                editor.workingFile?.takeIf { it.exists() }
            }
        }
        ConvertToolboxSheet(
            doc = doc,
            onDismiss = { if (!convertSubmitting) uiState.showConvertSheet = false },
            showFlattenCopyToggle = false,
            currentPageIndex = viewportController.currentPage,
            password = vm.getCachedPassword(doc.id),
            previewPdfFile = previewPdfFile,
            isSubmitting = convertSubmitting,
            progress = convertProgress,
            errorMessage = convertError,
            onCancel = {
                convertJob?.cancel()
                convertJob = null
                convertSubmitting = false
                convertProgress = null
            },
            dismissOnSubmit = false,
            onConvertPages = { formatKey, dpi, saveAsCopy, _, pageIndices ->
                if (formatKey == "flatten") {
                    uiState.showConvertSheet = false
                    vm.flattenCurrentDocument()
                } else {
                    convertSubmitting = true
                    convertProgress = 0f
                    convertError = null
                    convertJob = vm.convertDocumentAsync(
                        doc = doc,
                        formatKey = formatKey,
                        dpi = dpi,
                        saveAsCopy = saveAsCopy,
                        pageIndices = pageIndices,
                        onProgress = { convertProgress = it },
                        onCancelled = {
                            convertJob = null
                            convertSubmitting = false
                            convertProgress = null
                        },
                        onError = { err ->
                            convertJob = null
                            convertSubmitting = false
                            convertProgress = null
                            convertError = err
                        },
                    ) { files, mime ->
                        convertJob = null
                        convertSubmitting = false
                        convertProgress = null
                        uiState.showConvertSheet = false
                        saveConvertedFiles(files, mime)
                    }
                }
            },
        )
    }

    if (uiState.showPages) {
        val allLibraryDocs by vm.documents.collectAsStateWithLifecycle()
        PagesSheet(
            session = session,
            version = editor.version,
            pageCount = pageCount,
            onDismiss = { uiState.showPages = false },
            onRotate = vm::rotatePage,
            canUndo = editor.canUndo,
            onUndo = vm::undo,
            canRedo = editor.canRedo,
            onRedo = vm::redo,
            onDelete = { vm.deletePage(it) },
            onMove = { from, to -> vm.movePage(from, to) },
            onInsertBlank = { vm.insertBlankPage(it) },
            onDuplicate = { vm.duplicatePage(it) },
            onRotatePages = { pages, deg -> vm.rotatePages(pages, deg) },
            onDeletePages = { pages -> vm.deletePages(pages) },
            onDuplicatePages = { pages -> vm.duplicatePages(pages) },
            onExtractPages = { pages ->
                vm.extractWorkingPagesToNewDocument(pages) {}
                uiState.showPages = false
            },
            availableDocuments = allLibraryDocs,
            currentDocumentId = doc.id,
            onInsertFromPdf = { sourceDoc, pages, atIndex ->
                vm.insertPagesFromPdf(sourceDoc, pages, atIndex)
            },
            onInsertFromImages = { uris, atIndex ->
                vm.insertPagesFromImages(uris, atIndex)
            },
            onStageExternalPdf = vm::stageExternalPdfForInsert,
            onInsertFromPdfFile = { file, pages, atIndex, deleteAfter ->
                vm.insertPagesFromPdfFile(file, pages, atIndex, deleteSourceAfter = deleteAfter)
            },
            passwordForDocument = vm::getCachedPassword,
        )
    }

    if (uiState.showCrop) {
        var cropApplying by remember(doc.id) { mutableStateOf(false) }
        var cropError by remember(doc.id) { mutableStateOf<String?>(null) }
        val reusableCropSession = session?.takeIf { !editor.dirty && !it.isSessionClosed }
        com.mattar.app.features.tools.CropToolFullScreenDialog(
            doc = doc,
            password = vm.getCachedPassword(doc.id),
            activeSession = reusableCropSession,
            onDismiss = { if (!cropApplying) uiState.showCrop = false },
            isApplying = cropApplying,
            errorMessage = cropError,
            dismissOnSubmit = false,
            onApplyPerPage = { cropBoxesByPage, saveAsCopy ->
                cropApplying = true
                cropError = null
                vm.cropDocumentPerPage(
                    doc = doc,
                    cropBoxesByPage = cropBoxesByPage,
                    saveAsCopy = saveAsCopy,
                    onCancelled = { cropApplying = false },
                ) { updated ->
                    cropApplying = false
                    if (updated != null) {
                        uiState.showCrop = false
                        val targetPage = viewportController.currentPage
                        if (updated.id != doc.id) {
                            onOpenDocument(updated, editor.mode, targetPage)
                        } else {
                            vm.openEditor(updated, editor.mode, initialPage = targetPage)
                        }
                    } else {
                        cropError = "Could not apply crop to this document. Please try again."
                    }
                }
            },
        )
    }

    if (uiState.showOutlineBookmarks) {
        LaunchedEffect(doc.id, editor.version) {
            vm.ensureOutlineLoaded()
        }
        val outlineThumbRenderer = remember(editor.session) {
            val activeSession = editor.session
            if (activeSession != null) {
                val fn: suspend (Int, Int) -> Bitmap? = { pageIndex, maxWidth ->
                    activeSession.renderPageSuspend(pageIndex, maxWidth)
                }
                fn
            } else {
                null
            }
        }
        OutlineAndBookmarksSheetHost(
            viewportController = viewportController,
            outlineItems = editor.outlineItems,
            bookmarks = doc.bookmarks,
            isOutlineLoading = editor.isOutlineLoading,
            onJumpToPage = ::jumpToPageWithHistory,
            onAddBookmark = { pageIdx, title -> vm.addBookmark(pageIdx, title) },
            onRenameBookmark = { bmId, newTitle -> vm.renameBookmark(bmId, newTitle) },
            onDeleteBookmark = { bmId -> vm.deleteBookmark(bmId) },
            onDismiss = { uiState.showOutlineBookmarks = false },
            renderThumbnail = outlineThumbRenderer,
        )
    }

    uiState.pendingExternalLinkUri?.let { pendingUri ->
        ExternalLinkConfirmDialog(
            uri = pendingUri,
            onDismiss = { uiState.pendingExternalLinkUri = null },
            onOpen = { safeUri ->
                uiState.pendingExternalLinkUri = null
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, safeUri.toUri()).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                }.onFailure {
                    vm.notify("No app available to open this link")
                }
            },
        )
    }

    if (uiState.showGoToPageDialog && editor.pageCount > 0) {
        val currentPage by viewportController.currentPageState.collectAsStateWithLifecycle()
        GoToPageDialog(
            currentPage = currentPage,
            pageCount = editor.pageCount,
            onGoToPage = { targetZeroBased ->
                uiState.showGoToPageDialog = false
                jumpToPageWithHistory(targetZeroBased)
            },
            onDismiss = { uiState.showGoToPageDialog = false },
        )
    }

    if (uiState.showOpenInNewTabPicker) {
        com.mattar.app.designsystem.components.DocumentPickerDialog(
            documents = libraryDocuments,
            title = stringResource(R.string.viewer_open_in_new_tab_title),
            multiSelect = false,
            onDismiss = { uiState.showOpenInNewTabPicker = false },
            onConfirm = { picked ->
                uiState.showOpenInNewTabPicker = false
                val target = picked.firstOrNull() ?: return@DocumentPickerDialog
                if (target.id != doc.id) {
                    vm.openEditor(target, mode = profile.defaultEditorMode)
                }
            },
        )
    }

    if (uiState.showViewSettings) {
        ViewSettingsSheet(
            pageColorTheme = com.mattar.app.model.PdfPageColorTheme.fromKey(profile.pdfPageColorTheme),
            layoutMode = com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode),
            reflowAvailable = editor.mode == EditorMode.Read && !uiState.showPages,
            fitToWidthLocked = profile.fitToWidthLocked,
            keepScreenOnWhileReading = profile.keepScreenOnWhileReading,
            reflowFontSizeSp = profile.reflowFontSizeSp,
            reflowLineSpacing = com.mattar.app.model.ReflowLineSpacing.fromKey(profile.reflowLineSpacing),
            onPageColorThemeChange = { theme ->
                vm.prefsStore.updateProfile { it.copy(pdfPageColorTheme = theme.key) }
            },
            onLayoutModeChange = { mode ->
                vm.prefsStore.updateProfile { it.copy(pdfViewLayoutMode = mode.key) }
            },
            onReflowFontSizeChange = { sizeSp ->
                vm.prefsStore.updateProfile { it.copy(reflowFontSizeSp = sizeSp) }
            },
            onReflowLineSpacingChange = { spacing ->
                vm.prefsStore.updateProfile { it.copy(reflowLineSpacing = spacing.key) }
            },
            onFitToWidthLockedChange = { locked ->
                vm.prefsStore.updateProfile { it.copy(fitToWidthLocked = locked) }
            },
            onKeepScreenOnWhileReadingChange = { enabled ->
                vm.setKeepScreenOnWhileReading(enabled)
            },
            onDismiss = { uiState.showViewSettings = false },
        )
    }

    if (uiState.showComments) {
        val exportChooserTitle = stringResource(R.string.viewer_comments_export_chooser_title, doc.name)
        CommentsSheet(
            notes = editor.noteAnnotations,
            markups = editor.markupAnnotations,
            inks = editor.inkAnnotations,
            shapes = editor.shapeAnnotations,
            stamps = editor.stampAnnotations,
            documentName = doc.name,
            onJumpToNote = { note ->
                jumpToPageWithHistory(note.pageIndex)
                uiState.editingNote = note
                uiState.showStickyNote = true
            },
            onJumpToMarkup = { markup ->
                jumpToPageWithHistory(markup.pageIndex)
                if (editor.mode != EditorMode.Annotate) {
                    enterMode(EditorMode.Annotate, preservedMarkupId = markup.id)
                    vm.setAnnotateTool(AnnotateTool.Select)
                } else {
                    uiState.selectedMarkupId = markup.id
                    vm.setAnnotateTool(AnnotateTool.Select)
                }
            },
            onJumpToInk = { ink ->
                jumpToPageWithHistory(ink.pageIndex)
                if (editor.mode != EditorMode.Annotate) {
                    enterMode(EditorMode.Annotate)
                }
                uiState.selectedInkId = ink.id
                vm.setAnnotateTool(AnnotateTool.Select)
            },
            onJumpToShape = { shape ->
                jumpToPageWithHistory(shape.pageIndex)
                if (editor.mode != EditorMode.Annotate) {
                    enterMode(EditorMode.Annotate)
                }
                uiState.selectedShapeId = shape.id
                vm.setAnnotateTool(AnnotateTool.Select)
            },
            onJumpToStamp = { stamp ->
                jumpToPageWithHistory(stamp.pageIndex)
                if (editor.mode != EditorMode.Annotate) {
                    enterMode(EditorMode.Annotate)
                }
                uiState.selectedStampId = stamp.id
                vm.setAnnotateTool(AnnotateTool.Select)
            },
            onEditNote = { note ->
                uiState.showComments = false
                uiState.editingNote = note
                uiState.showStickyNote = true
            },
            onEditMarkupNote = { markup ->
                uiState.showComments = false
                uiState.editingMarkupForNote = markup
            },
            onDeleteNote = { note -> vm.deleteNoteAnnotation(note.pageIndex, note.id) },
            onDeleteMarkup = { markup -> vm.deleteTextMarkupAnnotation(markup.pageIndex, markup.id) },
            onDeleteInk = { ink -> vm.deleteInkAnnotation(ink.pageIndex, ink.id) },
            onDeleteShape = { shape -> vm.deleteShapeAnnotation(shape.pageIndex, shape.id) },
            onDeleteStamp = { stamp -> vm.deleteStampAnnotation(stamp.pageIndex, stamp.id) },
            onExportAnnotations = { format, content ->
                val ok = exportTextFileAndShare(
                    context = context,
                    baseName = doc.name,
                    extension = format.extension,
                    mimeType = format.mimeType,
                    content = content,
                    chooserTitle = exportChooserTitle,
                )
                if (!ok) {
                    vm.notify(UiText.StringResource(R.string.viewer_comments_export_failed))
                }
            },
            onDismiss = { uiState.showComments = false },
        )
    }

    uiState.editingMarkupForNote?.let { targetMarkup ->
        MarkupNoteDialog(
            markup = targetMarkup,
            onSave = { updatedContents ->
                vm.updateTextMarkupContents(targetMarkup.pageIndex, targetMarkup.id, updatedContents)
            },
            onDismiss = { uiState.editingMarkupForNote = null },
        )
    }

    if (uiState.showSignaturePad) {
        SignaturePadSheet(
            isInitials = uiState.isDrawingInitials,
            onDismiss = {
                uiState.showSignaturePad = false
                uiState.pendingSignatureField = null
            },
            onConfirm = { bitmap, save ->
                if (save) vm.saveSignatureToLibrary(bitmap, uiState.isDrawingInitials)
                val targetField = uiState.pendingSignatureField
                if (targetField != null) {
                    uiState.pendingSignatureField = null
                    uiState.showFillSignPicker = false
                    uiState.showSignaturePad = false
                    val rect = computeSignatureFieldPlacementRect(targetField, bitmap.width, bitmap.height)
                    scope.launch {
                        val newId = vm.addSignaturePlacementAwait(
                            pageIndex = targetField.pageIndex,
                            bitmap = bitmap,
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
                    uiState.activePlacedSignature = bitmap
                }
            },
        )
    }

    if (uiState.showFillSignPicker) {
        FillAndSignPickerSheet(
            savedSignatures = editor.savedSignatures,
            initialIsInitials = uiState.fillSignInitialIsInitials,
            getCachedBitmap = { vm.sigStore.getCachedBitmap(it) },
            loadBitmapAsync = { vm.sigStore.loadBitmapAsync(it) },
            onDismiss = {
                uiState.showFillSignPicker = false
                if (!uiState.showSignaturePad && !uiState.pendingImportSignatureImage) {
                    uiState.pendingSignatureField = null
                }
            },
            onDrawNew = { isInit ->
                uiState.isDrawingInitials = isInit
                uiState.showSignaturePad = true
            },
            onImportImage = {
                uiState.isDrawingInitials = uiState.fillSignInitialIsInitials
                uiState.pendingImportSignatureImage = true
                uiState.pendingAddImage = false
                uiState.pendingReplace = null
                imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onSelectSignature = { bitmap ->
                val targetField = uiState.pendingSignatureField
                if (targetField != null) {
                    uiState.pendingSignatureField = null
                    uiState.showFillSignPicker = false
                    val rect = computeSignatureFieldPlacementRect(targetField, bitmap.width, bitmap.height)
                    scope.launch {
                        val newId = vm.addSignaturePlacementAwait(
                            pageIndex = targetField.pageIndex,
                            bitmap = bitmap,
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
                    uiState.activePlacedSignature = bitmap
                }
            },
            onDeleteSignature = { vm.deleteSignatureFromLibrary(it) },
        )
    }

    if (uiState.showStampPicker) {
        StampPickerSheet(
            onDismiss = {
                uiState.showStampPicker = false
                uiState.pendingStampPosition = null
                uiState.pendingStampPage = null
            },
            onSelectStamp = { stampType, customText ->
                val pos = uiState.pendingStampPosition
                val targetPage = uiState.pendingStampPage ?: viewportController.currentPageState.value
                val x = pos?.first ?: 72f
                val y = pos?.second ?: 120f
                val stampId = UUID.randomUUID().toString()
                vm.addStampAnnotation(
                    PdfStampAnnotation(
                        id = stampId,
                        pageIndex = targetPage,
                        x = x,
                        y = y,
                        width = 150f,
                        height = 48f,
                        stampType = stampType,
                        customText = customText,
                    ),
                )
                uiState.selectedStampId = stampId
                uiState.selectedShapeId = null
                uiState.selectedInkId = null
                uiState.selectedMarkupId = null
                uiState.selectedText = null
                uiState.selectedImage = null
                uiState.selectedVector = null
                uiState.showVectorStyle = false
                contentEditingCoordinator.selectImage(null)
                contentEditingCoordinator.cancelEditing()
                uiState.pendingStampPosition = null
                uiState.pendingStampPage = null
            },
        )
    }

    if (uiState.showStickyNote) {
        val editing = uiState.editingNote
        val capturedPos = uiState.pendingNotePosition
        val capturedPage = uiState.pendingNotePage
        StickyNoteSheet(
            existingNote = editing,
            onDismiss = {
                uiState.showStickyNote = false
                uiState.editingNote = null
                uiState.pendingNotePosition = null
                uiState.pendingNotePage = null
            },
            onSave = { text, color ->
                if (editing != null) {
                    vm.updateNoteAnnotation(editing.copy(contents = text, color = color))
                } else {
                    val pos = capturedPos ?: uiState.pendingNotePosition
                    val targetPage = capturedPage ?: uiState.pendingNotePage ?: viewportController.currentPageState.value
                    val x = pos?.first ?: 72f
                    val y = pos?.second ?: 120f
                    vm.addNoteAnnotation(
                        PdfNoteAnnotation(
                            id = UUID.randomUUID().toString(),
                            pageIndex = targetPage,
                            x = x,
                            y = y,
                            contents = text,
                            color = color,
                        ),
                    )
                }
                uiState.editingNote = null
                uiState.pendingNotePosition = null
                uiState.pendingNotePage = null
            },
            onDelete = if (editing != null) {
                {
                    vm.deleteNoteAnnotation(editing.pageIndex, editing.id)
                    uiState.editingNote = null
                }
            } else {
                null
            },
        )
    }

    if (uiState.showWatermark) {
        WatermarkBatesToolboxSheet(
            doc = doc,
            pdfOps = vm.pdfOps,
            password = vm.getCachedPassword(doc.id),
            onDismiss = { uiState.showWatermark = false },
            showSaveDestinationToggle = false,
            onApplyWatermark = { config -> vm.addWatermark(config) },
            onApplyBates = { batesConfig -> vm.addBatesNumberingInEditor(batesConfig) },
        )
    }

    if (uiState.showProtect) {
        ProtectDocumentSheet(
            docName = doc.name,
            isAlreadyProtected = doc.isEncrypted,
            onDismiss = { uiState.showProtect = false },
            onRemovePassword = {
                vm.removePasswordFromCurrentDocument()
            },
            onProtect = { config, saveAsCopy ->
                vm.protectDocumentAsync(doc, config, saveAsCopy)
            },
        )
    }

    if (uiState.showMetadata) {
        LaunchedEffect(doc.id, editor.version) {
            vm.ensureDocumentMetadataLoaded()
        }
        DocumentMetadataSheet(
            metadata = editor.documentMetadata ?: DocumentMetadata(),
            onDismiss = { uiState.showMetadata = false },
            onSave = { vm.updateMetadata(it) },
            sizeBytes = doc.sizeBytes,
            pageCount = doc.pageCount,
            isEncrypted = doc.isEncrypted,
        )
    }

    if (uiState.showUnsaved) {
        val resources = LocalResources.current
        val pendingAction = uiState.pendingUnsavedAction
        val isMultiTabClose = pendingAction is PendingUnsavedAction.CloseViewer && pendingAction.dirtyTabDocIds.size > 1
        val dialogTitle = if (isMultiTabClose) {
            stringResource(R.string.viewer_save_all_changes_title)
        } else {
            stringResource(R.string.viewer_save_changes_title)
        }
        val dialogMessage = when (pendingAction) {
            PendingUnsavedAction.ExitReadMode -> stringResource(R.string.viewer_save_changes_before_leaving)
            is PendingUnsavedAction.CloseSingleTab -> stringResource(R.string.viewer_save_tab_changes_message, pendingAction.docName)
            is PendingUnsavedAction.CloseViewer -> {
                if (pendingAction.dirtyTabDocIds.size > 1) {
                    pluralStringResource(
                        R.plurals.viewer_save_all_changes_message,
                        pendingAction.dirtyTabDocIds.size,
                        pendingAction.dirtyTabDocIds.size,
                    )
                } else {
                    stringResource(R.string.viewer_save_changes_before_closing)
                }
            }
        }
        val confirmLabel = if (isMultiTabClose) {
            stringResource(R.string.viewer_action_save_all)
        } else {
            stringResource(R.string.common_save)
        }
        val discardLabel = if (isMultiTabClose) {
            stringResource(R.string.viewer_action_discard_all)
        } else {
            stringResource(R.string.common_discard)
        }
        MattarAlertDialog(
            onDismissRequest = {
                uiState.showUnsaved = false
                uiState.pendingUnsavedAction = PendingUnsavedAction.ExitReadMode
            },
            paneTitle = dialogTitle,
            title = { Text(dialogTitle, color = MaterialTheme.colorScheme.onSurface) },
            text = {
                Text(
                    dialogMessage,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val action = uiState.pendingUnsavedAction
                    uiState.showUnsaved = false
                    uiState.pendingUnsavedAction = PendingUnsavedAction.ExitReadMode
                    when (action) {
                        PendingUnsavedAction.ExitReadMode -> {
                            performOrderedSave(
                                exitToReadMode = true,
                                closeAfterSave = false,
                                forceSaveEvenIfClean = true,
                            )
                        }
                        is PendingUnsavedAction.CloseSingleTab -> {
                            scope.launch {
                                saveMutex.withLock {
                                    uiState.isSaving = true
                                    try {
                                        val isActive = action.docId == vm.editor.value.doc?.id
                                        val preOk = if (isActive) {
                                            val formOk = flushActiveFormFieldAwait(clearSelection = true)
                                            val draftOk = commitNewTextDraftIfPresentAwait()
                                            val editOk = contentEditingCoordinator.finishEditing().await()
                                            formOk && draftOk && editOk
                                        } else {
                                            true
                                        }
                                        val saveRes = if (preOk) vm.saveTabAwait(action.docId) else com.mattar.app.features.SaveEditorResult(savedLocally = false)
                                        if (saveRes.savedLocally) {
                                            val closed = vm.closeTabAwait(action.docId, flushAutoSave = false)
                                            if (closed && action.isLastTab) {
                                                keyboardController?.hide()
                                                onBack()
                                            }
                                        } else if (saveRes.errorMessage != null) {
                                            vm.notify(saveRes.errorMessage)
                                        }
                                    } finally {
                                        uiState.isSaving = false
                                    }
                                }
                            }
                        }
                        is PendingUnsavedAction.CloseViewer -> {
                            val activeId = vm.editor.value.doc?.id
                            val onlyActiveDirty = action.dirtyTabDocIds.size <= 1 &&
                                (action.dirtyTabDocIds.isEmpty() || action.dirtyTabDocIds.first() == activeId)
                            if (onlyActiveDirty) {
                                performOrderedSave(
                                    exitToReadMode = false,
                                    closeAfterSave = true,
                                    forceSaveEvenIfClean = true,
                                )
                            } else {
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
                                                val failedCount = batchResult.failedDocErrors.size
                                                vm.notify(
                                                    resources.getQuantityString(
                                                        R.plurals.viewer_save_tabs_failed,
                                                        failedCount,
                                                        failedCount,
                                                    ),
                                                )
                                            }
                                        } finally {
                                            uiState.isSaving = false
                                        }
                                    }
                                }
                            }
                        }
                    }
                }) {
                    Text(confirmLabel, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        val action = uiState.pendingUnsavedAction
                        uiState.showUnsaved = false
                        uiState.pendingUnsavedAction = PendingUnsavedAction.ExitReadMode
                        keyboardController?.hide()
                        when (action) {
                            PendingUnsavedAction.ExitReadMode -> {
                                scope.launch {
                                    saveMutex.withLock {
                                        contentEditingCoordinator.discardEditing()
                                        uiState.newTextDraft = null
                                        uiState.selectedText = null
                                        uiState.selectedImage = null
                                        contentEditingCoordinator.selectImage(null)
                                        applyModeTransition(EditorMode.Read)
                                        vm.discardChangesToReadModeAwait(viewportController.currentPageState.value)
                                    }
                                }
                            }
                            is PendingUnsavedAction.CloseSingleTab -> {
                                scope.launch {
                                    saveMutex.withLock {
                                        if (action.docId == vm.editor.value.doc?.id) {
                                            contentEditingCoordinator.discardEditing()
                                            uiState.newTextDraft = null
                                            uiState.selectedText = null
                                            uiState.selectedImage = null
                                            contentEditingCoordinator.selectImage(null)
                                        }
                                        val closed = vm.closeTabAwait(action.docId, flushAutoSave = false)
                                        if (closed && action.isLastTab) {
                                            onBack()
                                        }
                                    }
                                }
                            }
                            is PendingUnsavedAction.CloseViewer -> {
                                vm.closeEditor(flushAutoSave = false)
                                onBack()
                            }
                        }
                    }) {
                        Text(discardLabel, color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = {
                        uiState.showUnsaved = false
                        uiState.pendingUnsavedAction = PendingUnsavedAction.ExitReadMode
                    }) {
                        Text(stringResource(R.string.common_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
        )
    }

    if (uiState.showFillAcroForm) {
        FillAcroFormSheet(
            fields = editor.formFields,
            onDismiss = { uiState.showFillAcroForm = false },
            onUpdateField = { fieldName, value ->
                vm.fillAcroFormField(fieldName, value)
            },
        )
    }

    val redactArea = uiState.pendingRedactArea
    if (redactArea != null) {
        RedactConfirmDialog(
            pageNumber = redactArea.first + 1,
            onDismiss = { uiState.pendingRedactArea = null },
            onConfirm = {
                vm.redactArea(redactArea.first, redactArea.second)
            },
        )
    }

    val redactBlock = uiState.pendingRedactBlock
    if (redactBlock != null) {
        RedactConfirmDialog(
            pageNumber = redactBlock.pageIndex + 1,
            onDismiss = { uiState.pendingRedactBlock = null },
            onConfirm = {
                vm.redactArea(
                    redactBlock.pageIndex,
                    RectF(
                        redactBlock.x,
                        redactBlock.y,
                        redactBlock.x + redactBlock.width,
                        redactBlock.y + redactBlock.height,
                    ),
                )
            },
        )
    }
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
    val targetStripWidth = floatingToolbarStripMaxWidth(if (hasCompanionTuneButton) 4 else 5)
    val maxStripWidth by animateDpAsState(
        targetValue = targetStripWidth,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "annotate_strip_width",
    )
    LaunchedEffect(activeTool, hasCompanionTuneButton, maxStripWidth) {
        if ((activeTool == AnnotateTool.Stamp || activeTool == AnnotateTool.Note) &&
            maxStripWidth == targetStripWidth
        ) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }
    FloatingToolbarScrollableStrip(
        maxWidth = maxStripWidth,
        scrollState = scrollState,
        modifier = modifier.testTag("annotate_toolbar_scroll"),
    ) {
        FloatingToolbarIconButton(
            icon = MaterialSymbols.TouchApp,
            contentDescription = "Select or move",
            selected = activeTool == AnnotateTool.Select,
            tag = "tool_annotate_select",
            onClick = { onSelectTool(AnnotateTool.Select, false) },
        )
        FloatingToolbarIconButton(
            icon = if (activeTool == AnnotateTool.Highlighter) MaterialSymbols.Highlight else MaterialSymbols.TextHighlight,
            contentDescription = "Highlight",
            selected = isHighlightGroup,
            colorDotArgb = highlighterColor,
            tag = "tool_annotate_text_highlight",
            onClick = { onSelectTool(AnnotateTool.Highlight, true) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.Draw,
            contentDescription = "Pen",
            selected = activeTool == AnnotateTool.Pen,
            colorDotArgb = penColor,
            tag = "tool_annotate_pen",
            onClick = { onSelectTool(AnnotateTool.Pen, true) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.FormatUnderlined,
            contentDescription = "Underline",
            selected = activeTool == AnnotateTool.Underline,
            colorDotArgb = underlineColor,
            tag = "tool_annotate_underline",
            onClick = { onSelectTool(AnnotateTool.Underline, true) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.FormatStrikethrough,
            contentDescription = "Strikethrough",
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
            contentDescription = "Shapes",
            selected = isShape,
            colorDotArgb = shapeColor,
            tag = "tool_annotate_shapes",
            onClick = { onSelectTool(AnnotateTool.Shape, true) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.StickyNote2,
            contentDescription = "Sticky note",
            selected = activeTool == AnnotateTool.Note,
            tag = "tool_annotate_note",
            onClick = { onSelectTool(AnnotateTool.Note, false) },
        )
        FloatingToolbarIconButton(
            icon = MaterialSymbols.Approval,
            contentDescription = "Stamp",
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
                        contentDescription = "More save options",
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
    contextualActions: List<Pair<String, () -> Unit>> = emptyList(),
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
    onMetadata: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme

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
                    contentDescription = "More document actions",
                    tint = scheme.onSurfaceVariant,
                )
            }
            MattarDropdownMenu(
                expanded = moreExpanded,
                onDismissRequest = onMoreDismiss,
            ) {
                if (contextualActions.isNotEmpty()) {
                    contextualActions.forEach { (label, action) ->
                        MenuActionItem(
                            label = label,
                            destructive = label.startsWith("Delete") || label.startsWith("Discard"),
                            onClick = action,
                        )
                    }
                    MattarMenuDivider()
                }
                if (mode != EditorMode.Read && autoSaveEnabled) {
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
                if (mode != EditorMode.Read) {
                    MenuActionItem("Find", onClick = onSearchClick)
                }
                MenuActionItem("Go to page", onClick = onGoToPage)
                MenuActionItem("Bookmarks", onClick = onOutlineBookmarks)
                MenuActionItem("Comments", onClick = onComments)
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
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.viewer_menu_autosave_edits),
                                style = MaterialTheme.typography.bodyLarge,
                                color = scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingIcon = {
                            com.mattar.app.designsystem.components.MattarSwitch(
                                checked = autoSaveEnabled,
                                onCheckedChange = null,
                            )
                        },
                        onClick = {
                            onMoreDismiss()
                            onToggleAutoSave(!autoSaveEnabled)
                        },
                        modifier = Modifier.testTag("viewer_menu_autosave_toggle"),
                    )
                }
                MattarMenuDivider()
                MenuActionItem("Pages", onClick = onPages)
                MenuActionItem("Crop pages", onClick = onCrop)
                MenuActionItem("Watermark", onClick = onWatermark)
                MenuActionItem("Protect", onClick = onProtect)
                MattarMenuDivider()
                MenuActionItem("Convert", onClick = onConvert)
                if (mode != EditorMode.Read) {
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
            targetState = mode == EditorMode.Read,
            transitionSpec = {
                fadeIn(animationSpec = topBarFadeSpec) togetherWith
                    fadeOut(animationSpec = topBarFadeSpec)
            },
            label = "editor_top_bar_transition",
        ) { isViewMode ->
            if (isViewMode) {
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
                            contentDescription = "Navigate back",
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
                            contentDescription = "Share PDF",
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
                            contentDescription = "Find in document",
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
                        onClick = onExitMode,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("viewer_back_button"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.ArrowBack,
                            contentDescription = "Exit mode",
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
                            contentDescription = "Undo last change",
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
                            contentDescription = "Redo change",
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
private fun EditorViewSplitButton(
    primaryMode: EditorMode,
    expanded: Boolean,
    onPrimaryClick: () -> Unit,
    onToggleMenu: () -> Unit,
    onDismiss: () -> Unit,
    onSelectMode: (EditorMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val trailingInnerRadius by animateDpAsState(
        targetValue = if (expanded) 28.dp else 6.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "split_btn_inner_radius",
    )
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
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
                        contentDescription = if (expanded) "Close mode menu" else "Choose editing mode",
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
    val cornerRadius by animateDpAsState(
        targetValue = if (expanded) 18.dp else 28.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "mode_picker_radius",
    )
    val bgColor by animateColorAsState(
        targetValue = if (expanded) scheme.primaryContainer else scheme.surfaceContainerHigh,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "mode_picker_bg",
    )
    val fgColor by animateColorAsState(
        targetValue = if (expanded) scheme.onPrimaryContainer else scheme.onSurface,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "mode_picker_fg",
    )
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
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
                        contentDescription = "${editorModeMenuLabel(mode)} mode",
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
private fun FloatingToolbarIconButton(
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
private fun PasswordUnlockScreen(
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
                        contentDescription = "Go back",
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
                                    contentDescription = if (showPassword) "Hide password" else "Show password",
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
    onOpenReplace: (() -> Unit)? = null,
    applyStatusBarPadding: Boolean = false,
    onReplaceAll: (suspend (query: String, replacement: String, matchCase: Boolean) -> Int)? = null,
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

    LaunchedEffect(query, matchCase) {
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
                            contentDescription = "Close search",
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
                        Surface(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(CircleShape)
                                .then(
                                    if (hasHits) {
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
                            color = if (hasHits) {
                                if (showResultsList) scheme.secondaryContainer else scheme.surfaceContainerHigh
                            } else {
                                scheme.errorContainer
                            },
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
                                    color = when {
                                        !hasHits -> scheme.onErrorContainer
                                        showResultsList -> scheme.onSecondaryContainer
                                        else -> scheme.onSurfaceVariant
                                    },
                                )
                                if (hasHits) {
                                    Icon(
                                        imageVector = if (showResultsList) {
                                            MaterialSymbols.KeyboardArrowUp
                                        } else {
                                            MaterialSymbols.KeyboardArrowDown
                                        },
                                        contentDescription = if (showResultsList) "Hide results" else "Show results",
                                        tint = if (showResultsList) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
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
                                contentDescription = "Clear search text",
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }

            // Secondary row: Match case + inline Replace toggle on the left, connected prev/next capsule on the right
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onToggleMatchCase)
                            .semantics {
                                contentDescription = "Match case"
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
                                .padding(horizontal = 12.dp, vertical = 8.dp),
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

                    if (onReplaceAll != null || onOpenReplace != null) {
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
                                    contentDescription = "Find and replace"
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
                                contentDescription = "Previous match",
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
                                contentDescription = "Next match",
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
                                        val replacedCount = onReplaceAll(query, replaceText, matchCase)
                                        replaceStatus = if (replacedCount > 0) {
                                            resources.getQuantityString(
                                                R.plurals.viewer_replaced_occurrences,
                                                replacedCount,
                                                replacedCount,
                                            )
                                        } else {
                                            resources.getString(R.string.viewer_replace_no_match)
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

                    if (replaceStatus != null) {
                        Text(
                            text = replaceStatus!!,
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
                            items(search.page.hits.size) { index ->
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
private fun OutlineAndBookmarksSheetHost(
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
        paneTitle = "Go to page",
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
    preservedMarkupId: String? = null,
    coordinator: ContentEditingCoordinator? = null,
) {
    uiState.showSplitMenu = false
    uiState.showModePicker = false
    uiState.showStylePopover = false
    uiState.selectedText = null
    uiState.selectedImage = null
    coordinator?.selectImage(null)
    uiState.imageCropMode = false
    uiState.imageCropRectPt = null
    uiState.selectedInkId = null
    uiState.selectedShapeId = null
    uiState.selectedStampId = null
    uiState.selectedMarkupId = preservedMarkupId
    uiState.activePlacedSignature = null
    uiState.pendingSignatureDraft = null
    uiState.activeFormFieldName = null
    uiState.activeFormDraftText = ""
    uiState.readChromeVisible = true
    uiState.readSelectionClearNonce++
    if (targetMode == EditorMode.Annotate || targetMode == EditorMode.Edit || targetMode == EditorMode.Sign) {
        uiState.lastEditingMode = targetMode
    }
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
        paneTitle = "Open external link",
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
