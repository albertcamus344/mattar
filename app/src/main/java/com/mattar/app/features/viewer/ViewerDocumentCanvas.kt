package com.mattar.app.features.viewer

import android.content.Intent
import android.graphics.RectF
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.EditorUiState
import com.mattar.app.features.viewer.editor.ContentFormatBar
import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.features.viewer.viewport.ContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.ContentSelectionSummary
import com.mattar.app.features.viewer.viewport.InSessionTextHistory
import com.mattar.app.features.viewer.viewport.PdfViewportCanvas
import com.mattar.app.features.viewer.viewport.PdfViewportController
import com.mattar.app.features.viewer.viewport.TextEditSnapshot
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfFreeTextAnnotation
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfLinkTarget
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStrikeoutAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.PdfUnderlineAnnotation
import com.mattar.app.model.ShapeType
import com.mattar.app.model.SignTool
import com.mattar.app.model.TextMarkupType
import com.mattar.app.model.UserProfilePreferences
import com.mattar.app.model.formatSignDate
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

@Composable
internal fun BoxScope.ViewerDocumentCanvas(
    vm: AppViewModel,
    editor: EditorUiState,
    profile: UserProfilePreferences,
    session: PdfDocumentSession,
    uiState: ViewerUiState,
    listState: LazyListState,
    viewportController: PdfViewportController,
    contentEditingCoordinator: ContentEditingCoordinator,
    contentSelection: ContentSelectionSummary,
    inlineSearch: DocumentSearchState,
    draftHistory: InSessionTextHistory,
    saveMutex: Mutex,
    scope: CoroutineScope,
    actions: ViewerScreenActions,
    editingBlock: PdfTextBlock?,
    activeNewTextDraft: NewTextDraft?,
    isFormattingDocked: Boolean,
    showScrubber: Boolean,
    topBarVisible: Boolean,
    topBarClearance: Dp,
    statusBarTop: Dp,
    navBarBottomPadding: Dp,
    scrubberBottomInset: Dp,
    screenReaderOn: Boolean,
    onShowAccessibleEditor: () -> Unit,
) {
    val context = LocalContext.current
    val readSelCopiedNotice = stringResource(R.string.read_sel_copied_notice)
    val readSelShareChooserTitle = stringResource(R.string.read_sel_share_chooser_title)
    val readSelShareUnavailable = stringResource(R.string.read_sel_share_unavailable)
    val readSelDefineUnavailable = stringResource(R.string.read_sel_define_unavailable)
    val clipboard = LocalClipboard.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val inlineHits = inlineSearch.page.hits
    val activeMatch = inlineHits.getOrNull(inlineSearch.activeIndex)
    val pageCount = editor.pageCount

    suspend fun flushActiveFormFieldAwait(clearSelection: Boolean = true): Boolean = actions.flushActiveFormFieldAwait(clearSelection)

    Column(Modifier.fillMaxSize()) {
        val canvasObscured = uiState.showSplitMenu || uiState.showStylePopover || uiState.showAnnotationStylePopover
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
        val latestActiveFormField by rememberUpdatedState(activeFormField)
        val latestOrderedFormFields by rememberUpdatedState(orderedFormFields)
        val latestScreenWidthDpForForm by rememberUpdatedState(screenWidthDpForForm)
        val latestEditor by rememberUpdatedState(editor)
        val latestActions by rememberUpdatedState(actions)
        val latestScreenReaderOn by rememberUpdatedState(screenReaderOn)
        val activeFormDraftTextProvider = remember(uiState) {
            { uiState.activeFormDraftText }
        }
        val commitActiveFormFieldIfDirty = remember(vm, uiState) {
            {
                latestActiveFormField?.let { current ->
                    if (!current.isCheckbox && !current.isRadio && !current.isChoice &&
                        uiState.activeFormDraftText != current.value
                    ) {
                        vm.fillAcroFormField(current.fullyQualifiedName, uiState.activeFormDraftText)
                    }
                }
                Unit
            }
        }
        val activateInPlaceFormField = remember(vm, uiState, session, viewportController, commitActiveFormFieldIfDirty) {
            { field: AcroFormFieldInfo ->
                val currentActive = latestActiveFormField
                if (currentActive != null && currentActive.fullyQualifiedName != field.fullyQualifiedName) {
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
                        val estHeightDp = field.height * (latestScreenWidthDpForForm / pageWidthPt)
                        if (shouldAutoZoomForFormField(estHeightDp, viewportController.zoomState.value)) {
                            viewportController.animateZoom(2.2f)
                            viewportController.animateScrollToPage(field.pageIndex)
                        }
                    }
                }
            }
        }
        val commitAndAdvanceFormField = remember(vm, uiState, viewportController, activateInPlaceFormField) {
            { field: AcroFormFieldInfo, newVal: String, delta: Int ->
                if (newVal != field.value) {
                    vm.fillAcroFormField(field.fullyQualifiedName, newVal)
                }
                val ordered = latestOrderedFormFields
                val idx = ordered.indexOfFirst { it.fullyQualifiedName == field.fullyQualifiedName }
                val nextIdx = idx + delta
                if (idx >= 0 && nextIdx in ordered.indices) {
                    val next = ordered[nextIdx]
                    activateInPlaceFormField(next)
                    if (next.pageIndex != viewportController.currentPageState.value) {
                        latestActions.jumpToPage(next.pageIndex)
                    }
                } else {
                    uiState.activeFormFieldName = null
                    uiState.activeFormDraftText = ""
                }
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
            freeTextAnnotations = editor.freeTextAnnotations,
            trackedFormMarks = editor.trackedFormMarks,
        )

        val currentLayoutMode = com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode)
        val reflowPageTapHandler: ((Int) -> Unit)? = if (
            currentLayoutMode == com.mattar.app.model.PdfViewLayoutMode.REFLOW &&
            editor.mode == EditorMode.Read
        ) {
            {
                uiState.showSplitMenu = false
                uiState.readChromeVisible = !uiState.readChromeVisible
            }
        } else {
            null
        }

        key(editor.doc?.id) {
            PdfViewportCanvas(
                session = session,
                pageCount = pageCount,
                version = editor.version,
                controller = viewportController,
                layoutMode = currentLayoutMode,
                twoPageCoverSeparate = profile.twoPageCoverSeparate,
                fitToWidthLocked = profile.fitToWidthLocked,
                marginTrimMode = com.mattar.app.model.MarginTrimMode.fromKey(profile.marginTrimMode),
                marginTrimPaddingFraction = profile.marginTrimPaddingFraction,
                customMarginTrim = uiState.customMarginTrim,
                isReadMode = editor.mode == EditorMode.Read,
                pageColorTheme = com.mattar.app.model.PdfPageColorTheme.fromKey(profile.pdfPageColorTheme),
                reflowFontSizeSp = profile.reflowFontSizeSp,
                reflowLineSpacing = com.mattar.app.model.ReflowLineSpacing.fromKey(profile.reflowLineSpacing),
                onReflowFontSizeChange = { sizeSp ->
                    vm.prefsStore.updateProfile { it.copy(reflowFontSizeSp = sizeSp) }
                },
                searchQuery = if (uiState.showInlineSearch) uiState.inlineSearchQuery else "",
                searchMatchCase = uiState.inlineSearchMatchCase,
                searchMatchWholeWord = uiState.inlineSearchMatchWholeWord,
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
                onPageTap = reflowPageTapHandler,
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
                val pageCallbacks = remember(
                    index,
                    vm,
                    uiState,
                    scope,
                    saveMutex,
                    contentEditingCoordinator,
                    draftHistory,
                    context,
                    readSelCopiedNotice,
                    readSelShareChooserTitle,
                    readSelShareUnavailable,
                    readSelDefineUnavailable,
                    commitActiveFormFieldIfDirty,
                    activateInPlaceFormField,
                    commitAndAdvanceFormField,
                ) {
                    PdfPageCallbacks(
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
                        onPendingFormMarkDraftChange = { uiState.pendingFormMarkDraft = it },
                        onConfirmFormMarkDraft = { draft ->
                            scope.launch {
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
                                uiState.pendingFormMarkDraft = null
                            }
                        },
                        onCancelFormMarkDraft = { uiState.pendingFormMarkDraft = null },
                        onSelectFormMark = { id ->
                            uiState.selectedFormMarkId = id
                            if (id != null) {
                                uiState.showStylePopover = false
                                uiState.showAnnotationStylePopover = false
                                uiState.selectedImage = null
                                contentEditingCoordinator.selectImage(null)
                            }
                        },
                        onUpdateFormMark = { updated -> vm.updateTrackedFormMark(updated) },
                        onDeleteFormMark = { mark ->
                            vm.deleteTrackedFormMark(mark.pageIndex, mark.id)
                            uiState.trackedFormMarkIds = uiState.trackedFormMarkIds - mark.id
                            if (uiState.selectedFormMarkId == mark.id) {
                                uiState.selectedFormMarkId = null
                            }
                        },
                        onNoteTap = { note ->
                            uiState.editingNote = note
                            uiState.showStickyNote = true
                        },
                        onNoteMove = { movedNote ->
                            vm.updateNoteAnnotation(movedNote)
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
                        onReadPageTap = {
                            uiState.showSplitMenu = false
                            if (uiState.readSelectionResult != null) {
                                uiState.clearReadSelection()
                            } else {
                                uiState.readChromeVisible = !uiState.readChromeVisible
                            }
                        },
                        onReadSelectionChange = { sel, anchor ->
                            if (sel == null && anchor == null) {
                                if (uiState.readSelectionPageIndex == index) {
                                    uiState.clearReadSelection()
                                }
                            } else {
                                uiState.readSelectionPageIndex = index
                                uiState.readSelectionResult = sel
                                uiState.readSelectionAnchorPdf = anchor
                            }
                        },
                        onReadTextCopied = {
                            vm.notify(readSelCopiedNotice)
                        },
                        onReadTextShare = { selectedText ->
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, selectedText)
                            }
                            val chooser = Intent.createChooser(
                                shareIntent,
                                readSelShareChooserTitle,
                            )
                            val launched = runCatching { context.startActivity(chooser) }.isSuccess
                            if (!launched) {
                                vm.notify(readSelShareUnavailable)
                            }
                        },
                        onReadTextDefine = { selectedText ->
                            val defineIntent = Intent(Intent.ACTION_PROCESS_TEXT).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_PROCESS_TEXT, selectedText)
                                putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
                            }
                            val resolved = defineIntent.resolveActivity(context.packageManager)
                            if (resolved == null) {
                                vm.notify(readSelDefineUnavailable)
                            } else {
                                val launched = runCatching { context.startActivity(defineIntent) }.isSuccess
                                if (!launched) {
                                    vm.notify(readSelDefineUnavailable)
                                }
                            }
                        },
                        onReadTextSearch = { query ->
                            uiState.inlineSearchQuery = query
                            uiState.showInlineSearch = true
                            uiState.readChromeVisible = true
                        },
                        onSelectiveHighlightWithNote = { spans ->
                            uiState.showStylePopover = false
                            val curEditor = latestEditor
                            val highlights = spans.map { span ->
                                PdfHighlightAnnotation(
                                    id = UUID.randomUUID().toString(),
                                    pageIndex = span.pageIndex,
                                    x = span.rectPt.left,
                                    y = span.rectPt.top,
                                    width = span.rectPt.width(),
                                    height = span.rectPt.height(),
                                    color = curEditor.highlighterColor,
                                    opacity = curEditor.highlighterOpacity,
                                )
                            }
                            if (highlights.isNotEmpty()) {
                                vm.addHighlights(highlights)
                                val primary = highlights.first()
                                uiState.editingMarkupForNote = PdfTextMarkupAnnotation(
                                    id = primary.id,
                                    pageIndex = primary.pageIndex,
                                    type = TextMarkupType.HIGHLIGHT,
                                    x = primary.x,
                                    y = primary.y,
                                    width = primary.width,
                                    height = primary.height,
                                    color = primary.color,
                                    opacity = primary.opacity,
                                    contents = "",
                                )
                            }
                        },
                        onLoadPageLinks = vm::loadLinksForPage,
                        onLinkClicked = { link ->
                            when (val target = link.target) {
                                is PdfLinkTarget.ExternalUri -> {
                                    uiState.pendingExternalLinkUri = target.uri
                                }
                                is PdfLinkTarget.InternalPage -> {
                                    uiState.readChromeVisible = true
                                    latestActions.jumpToPageWithHistory(target.pageIndex)
                                }
                            }
                        },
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
                                uiState.draftHistoryRevision++
                            }
                            uiState.newTextDraft = updated
                        },
                        onTextTap = { block ->
                            uiState.showStylePopover = false
                            latestActions.commitNewTextDraftIfPresent()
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
                            if (latestScreenReaderOn || latestEditor.mode != EditorMode.Edit) {
                                vm.setMode(EditorMode.Edit)
                                contentEditingCoordinator.selectText(block, startInPlaceEditing = true)
                            }
                        },
                        onImageTap = { block ->
                            uiState.showStylePopover = false
                            latestActions.commitNewTextDraftIfPresent()
                            uiState.selectedImage = block
                            uiState.lastImageCounts[block.pageIndex] =
                                latestEditor.imageBlocks.count { it.pageIndex == block.pageIndex }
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
                            uiState.showAnnotationStylePopover = false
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
                                uiState.selectedFreeTextId = null
                                uiState.showVectorStyle = false
                            }
                        },
                        onUpdateInk = { updated -> vm.updateInkAnnotation(updated) },
                        onDeleteInk = { ink ->
                            vm.deleteInkAnnotation(ink.pageIndex, ink.id)
                            uiState.selectedInkId = null
                            uiState.showAnnotationStylePopover = false
                        },
                        onEraseInkAnnotations = { hitIds ->
                            vm.deleteInkAnnotations(index, hitIds)
                            if (uiState.selectedInkId in hitIds) {
                                uiState.selectedInkId = null
                                uiState.showAnnotationStylePopover = false
                            }
                        },
                        onSelectShape = { id ->
                            uiState.showStylePopover = false
                            uiState.showAnnotationStylePopover = false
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
                                uiState.selectedFreeTextId = null
                                uiState.showVectorStyle = false
                            }
                        },
                        onUpdateShape = { updated -> vm.updateShapeAnnotation(updated) },
                        onDeleteShape = { shape ->
                            vm.deleteShapeAnnotation(shape.pageIndex, shape.id)
                            uiState.selectedShapeId = null
                            uiState.showAnnotationStylePopover = false
                        },
                        onSelectStamp = { id ->
                            uiState.showStylePopover = false
                            uiState.showAnnotationStylePopover = false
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
                                uiState.selectedFreeTextId = null
                                uiState.showVectorStyle = false
                            }
                        },
                        onUpdateStamp = { updated -> vm.updateStampAnnotation(updated) },
                        onDeleteStamp = { stamp ->
                            vm.deleteStampAnnotation(stamp.pageIndex, stamp.id)
                            uiState.selectedStampId = null
                            uiState.showAnnotationStylePopover = false
                        },
                        onSelectFreeText = { id ->
                            uiState.showStylePopover = false
                            uiState.showAnnotationStylePopover = false
                            uiState.selectedFreeTextId = id
                            if (id != null) {
                                uiState.selectedText = null
                                uiState.selectedImage = null
                                contentEditingCoordinator.selectImage(null)
                                uiState.selectedVector = null
                                contentEditingCoordinator.cancelEditing()
                                uiState.selectedInkId = null
                                uiState.selectedShapeId = null
                                uiState.selectedStampId = null
                                uiState.selectedMarkupId = null
                                uiState.showVectorStyle = false
                            }
                        },
                        onUpdateFreeText = { updated -> vm.updateFreeTextAnnotation(updated) },
                        onDeleteFreeText = { freeText ->
                            vm.deleteFreeTextAnnotation(freeText.pageIndex, freeText.id)
                            uiState.selectedFreeTextId = null
                            uiState.showAnnotationStylePopover = false
                        },
                        onOpenAnnotationStyle = {
                            uiState.showStylePopover = false
                            uiState.showAnnotationStylePopover = true
                        },
                        onPageTap = {
                            if (latestActiveFormField != null) {
                                commitActiveFormFieldIfDirty()
                                uiState.activeFormFieldName = null
                                uiState.activeFormDraftText = ""
                            }
                            latestActions.commitPendingFormMarkDraftIfPresent()
                            uiState.showStylePopover = false
                            uiState.showAnnotationStylePopover = false
                            uiState.showSplitMenu = false
                            uiState.showModePicker = false
                            scope.launch {
                                saveMutex.withLock {
                                    val draftOk = latestActions.commitNewTextDraftIfPresentAwait()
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
                            uiState.selectedFreeTextId = null
                            uiState.selectedFormMarkId = null
                            uiState.selectedVector = null
                            uiState.showVectorStyle = false
                        },
                        onInkCompleted = { ink ->
                            uiState.showStylePopover = false
                            vm.addInkAnnotation(ink)
                        },
                        onTextMarkup = { block, tool ->
                            uiState.showStylePopover = false
                            val curEditor = latestEditor
                            when (tool) {
                                AnnotateTool.Highlight, AnnotateTool.Highlighter -> vm.addHighlight(
                                    PdfHighlightAnnotation(
                                        id = UUID.randomUUID().toString(),
                                        pageIndex = block.pageIndex,
                                        x = block.x,
                                        y = block.y,
                                        width = block.width,
                                        height = block.height,
                                        color = curEditor.highlighterColor,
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
                                        color = curEditor.underlineColor,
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
                                        color = curEditor.strikeoutColor,
                                    ),
                                )
                                else -> Unit
                            }
                        },
                        onSelectiveTextMarkup = { spans, tool ->
                            uiState.showStylePopover = false
                            val curEditor = latestEditor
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
                                            color = curEditor.highlighterColor,
                                            opacity = curEditor.highlighterOpacity,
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
                                            color = curEditor.underlineColor,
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
                                            color = curEditor.strikeoutColor,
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
                            uiState.showAnnotationStylePopover = false
                            uiState.pendingStampPage = index
                            uiState.pendingStampPosition = x to y
                            uiState.showStampPicker = true
                        },
                        onDropFreeTextAt = { x, y ->
                            uiState.showStylePopover = false
                            uiState.showAnnotationStylePopover = false
                            val curEditor = latestEditor
                            val boxW = 180f
                            val boxH = 48f
                            val info = curEditor.session?.pageInfo(index)
                            val clampedX = if (info != null) {
                                (x - boxW / 2f).coerceIn(8f, (info.widthPt - boxW - 8f).coerceAtLeast(8f))
                            } else {
                                (x - boxW / 2f).coerceAtLeast(8f)
                            }
                            val clampedY = if (info != null) {
                                (y - boxH / 2f).coerceIn(8f, (info.heightPt - boxH - 8f).coerceAtLeast(8f))
                            } else {
                                (y - boxH / 2f).coerceAtLeast(8f)
                            }
                            val ftId = UUID.randomUUID().toString()
                            vm.addFreeTextAnnotation(
                                PdfFreeTextAnnotation(
                                    id = ftId,
                                    pageIndex = index,
                                    contents = "",
                                    x = clampedX,
                                    y = clampedY,
                                    width = boxW,
                                    height = boxH,
                                    fontSize = curEditor.freeTextFontSize,
                                    textColor = curEditor.freeTextColor,
                                    fontFamily = curEditor.freeTextFontFamily,
                                    alignment = curEditor.freeTextAlignment,
                                    fillColor = curEditor.freeTextFillColor,
                                    borderColor = curEditor.freeTextBorderColor,
                                    borderWidth = curEditor.freeTextBorderWidth,
                                    opacity = curEditor.freeTextOpacity,
                                ),
                            )
                            uiState.selectedFreeTextId = ftId
                            uiState.selectedShapeId = null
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
                        onDropShapeAt = { type, x, y, w, h ->
                            uiState.showStylePopover = false
                            uiState.showAnnotationStylePopover = false
                            val curEditor = latestEditor
                            val shapeId = UUID.randomUUID().toString()
                            val effectiveFill = if (type == ShapeType.Rectangle || type == ShapeType.Circle) {
                                curEditor.shapeFillColor
                            } else {
                                null
                            }
                            vm.addShapeAnnotation(
                                PdfShapeAnnotation(
                                    id = shapeId,
                                    pageIndex = index,
                                    type = type,
                                    x = x,
                                    y = y,
                                    width = w,
                                    height = h,
                                    strokeColor = curEditor.shapeColor,
                                    fillColor = effectiveFill,
                                    strokeWidth = curEditor.shapeStrokeWidth,
                                    opacity = curEditor.shapeOpacity,
                                ),
                            )
                            uiState.selectedShapeId = shapeId
                            uiState.selectedInkId = null
                            uiState.selectedStampId = null
                            uiState.selectedMarkupId = null
                            uiState.selectedFreeTextId = null
                            uiState.selectedText = null
                            uiState.selectedImage = null
                            uiState.selectedVector = null
                            uiState.showVectorStyle = false
                            contentEditingCoordinator.selectImage(null)
                            contentEditingCoordinator.cancelEditing()
                        },
                        onSignTapAt = { x, y ->
                            uiState.showStylePopover = false
                            uiState.selectedFormMarkId = null
                            val curEditor = latestEditor
                            if (uiState.pendingFormMarkDraft != null) {
                                latestActions.commitPendingFormMarkDraftIfPresent()
                            }
                            val sig = uiState.activePlacedSignature
                            if (sig != null) {
                                val aspect = if (sig.height > 0) sig.width.toFloat() / sig.height.toFloat() else 2.1f
                                val placeW = if (uiState.isDrawingInitials) 76f else 150f
                                val placeH = (placeW / aspect.coerceIn(0.4f, 5f)).coerceIn(28f, 120f)
                                val info = curEditor.session?.pageInfo(index)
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
                                val info = curEditor.session?.pageInfo(index)
                                val pageW = info?.widthPt ?: 612f
                                val pageH = info?.heightPt ?: 792f

                                fun stageFormMark(markType: String, text: String, ox: Float, oy: Float) {
                                    uiState.pendingFormMarkDraft = PendingFormMarkDraft(
                                        pageIndex = index,
                                        markType = markType,
                                        text = text,
                                        xPt = ox,
                                        yPt = oy,
                                        sizePt = curEditor.signMarkSize,
                                        colorArgb = curEditor.signMarkColor,
                                    ).clampedToPage(pageW, pageH)
                                }
                                when (curEditor.signTool) {
                                    SignTool.Check -> stageFormMark("check", "✓", x - curEditor.signMarkSize * 0.6f, y - curEditor.signMarkSize * 0.6f)
                                    SignTool.Cross -> stageFormMark("cross", "✗", x - curEditor.signMarkSize * 0.6f, y - curEditor.signMarkSize * 0.6f)
                                    SignTool.Dot -> stageFormMark("dot", "•", x - curEditor.signMarkSize * 0.4f, y - curEditor.signMarkSize * 0.4f)
                                    SignTool.Circle -> stageFormMark("circle", "○", x - curEditor.signMarkSize * 0.6f, y - curEditor.signMarkSize * 0.6f)
                                    SignTool.Line -> stageFormMark("line", "—", x - curEditor.signMarkSize * 1.3f, y - curEditor.signMarkSize * 0.3f)
                                    SignTool.Date -> stageFormMark("date", formatSignDate(curEditor.signDateFormat), x, y)
                                    SignTool.Text -> {
                                        latestActions.placeNewTextDraft(
                                            pageIndex = index,
                                            xPt = x,
                                            yPt = y,
                                            maxWidth = 240f,
                                            formatting = TextFormattingState(
                                                fontSize = 13f,
                                                color = curEditor.signMarkColor,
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
                            latestActions.placeNewTextDraft(
                                pageIndex = index,
                                xPt = x,
                                yPt = y,
                                maxWidth = 260f,
                                formatting = TextFormattingState(
                                    fontSize = 14f,
                                    color = 0xFF1A1A1E.toInt(),
                                    fontName = "Helvetica",
                                    lineSpacingScale = 1.25f,
                                ),
                            )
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
                        onLoadPageTextBlocks = vm::loadTextBlocksForPageIfNeeded,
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
                            latestActiveFormField?.let { current ->
                                commitAndAdvanceFormField(current, uiState.activeFormDraftText, 1)
                            }
                        },
                        onFormFieldDismiss = {
                            latestActiveFormField?.let { current ->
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
                PdfPageItem(
                    renderConfig = PdfPageRenderConfig(
                        session = session,
                        pageIndex = index,
                        widthDp = pageWidth,
                        version = editor.version,
                        mode = editor.mode,
                        pageColorTheme = com.mattar.app.model.PdfPageColorTheme.fromKey(profile.pdfPageColorTheme),
                        workingFile = editor.workingFile,
                        rustBackend = vm.rustBackend,
                        accessibleInputEnabled = screenReaderOn,
                        zoomBucket = zoomBucket,
                        zoomProvider = zoomProvider,
                        visibleNormRectProvider = visibleNormRectProvider,
                        tiledBitmapCache = tiledBitmapCache,
                    ),
                    content = PdfPageContentData(
                        textBlocks = pageSlice.textBlocks,
                        imageBlocks = pageSlice.imageBlocks,
                        inkAnnotations = pageSlice.inkAnnotations,
                        shapeAnnotations = pageSlice.shapeAnnotations,
                        stampAnnotations = pageSlice.stampAnnotations,
                        noteAnnotations = pageSlice.noteAnnotations,
                        markupAnnotations = pageSlice.markupAnnotations,
                        freeTextAnnotations = pageSlice.freeTextAnnotations,
                        trackedFormMarks = pageSlice.trackedFormMarks,
                        searchHighlightRects = pageSearchHighlights,
                        activeSearchHighlightRects = pageActiveSearchHighlights,
                        trackedSignatureImageIds = uiState.trackedSignatureImageIds,
                        trackedFormMarkIds = uiState.trackedFormMarkIds,
                        vectorBlocks = pageSlice.vectorBlocks,
                        formFields = pageSlice.formFields,
                    ),
                    selection = PdfPageSelectionState(
                        selectedImageId = uiState.selectedImage?.id ?: contentSelection.selectedImage?.id,
                        selectedInkId = uiState.selectedInkId,
                        selectedShapeId = uiState.selectedShapeId,
                        selectedStampId = uiState.selectedStampId,
                        selectedMarkupId = uiState.selectedMarkupId,
                        selectedFreeTextId = uiState.selectedFreeTextId,
                        selectedFormMarkId = uiState.selectedFormMarkId,
                        pendingSignatureDraft = uiState.pendingSignatureDraft,
                        pendingFormMarkDraft = uiState.pendingFormMarkDraft,
                        pendingNotePosition = if (uiState.showStickyNote && uiState.editingNote == null && uiState.pendingNotePage == index) {
                            uiState.pendingNotePosition
                        } else {
                            null
                        },
                        readSelectionClearNonce = uiState.readSelectionClearNonce,
                        readSelectionResult = if (uiState.readSelectionPageIndex == index) uiState.readSelectionResult else null,
                        readSelectionAnchorPdf = if (uiState.readSelectionPageIndex == index) uiState.readSelectionAnchorPdf else null,
                        selectedVectorId = uiState.selectedVector?.id,
                        imageCropMode = uiState.imageCropMode,
                        imageAspectLocked = uiState.imageAspectLocked,
                        imageCropRectPt = uiState.imageCropRectPt,
                        newTextDraft = uiState.newTextDraft,
                        activeFormFieldName = if (index == activeFormField?.pageIndex) activeFormField.fullyQualifiedName else null,
                        activeFormDraftTextProvider = activeFormDraftTextProvider,
                    ),
                    tools = PdfPageToolConfig(
                        editTool = editor.editTool,
                        annotateTool = editor.annotateTool,
                        shapeType = editor.shapeType,
                        signTool = editor.signTool,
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
                        shapeFillColor = editor.shapeFillColor,
                        shapeStrokeWidth = editor.shapeStrokeWidth,
                        shapeOpacity = editor.shapeOpacity,
                    ),
                    editing = PdfPageEditingBindings(
                        hostScope = hostScope,
                        coordinator = contentEditingCoordinator,
                        keyboardRequestNonce = uiState.keyboardRequestNonce,
                        formatPanelExpanded = uiState.formatPanelExpanded,
                        formatPanelRequestNonce = uiState.formatPanelRequestNonce,
                        onOpenEditInSheet = { onShowAccessibleEditor() },
                        onActiveInlineIssueChange = { uiState.activeInlineBannerMessage = it },
                        inlineBannerPulseNonce = uiState.inlineBannerPulseNonce,
                    ),
                    callbacks = pageCallbacks,
                )
            }
        }

        val activeField = activeFormField
        if (activeField != null && shouldShowFormFieldAccessoryBar(mode = editor.mode, activeFormField = activeField)) {
            val activeIdx = orderedFormFields.indexOfFirst { it.fullyQualifiedName == activeField.fullyQualifiedName }
            FormFieldKeyboardAccessoryBar(
                fieldLabel = activeField.partialName.ifBlank { "Form field" },
                currentIndex = activeIdx.coerceAtLeast(0),
                totalFields = orderedFormFields.size,
                canGoPrev = activeIdx > 0,
                canGoNext = activeIdx in 0 until orderedFormFields.lastIndex,
                isDateField = activeField.fieldKind == com.mattar.app.model.AcroFormFieldKind.DATE,
                dateFormatHint = activeField.dateFormatHint,
                onDateSelected = { formatted ->
                    uiState.activeFormDraftText = formatted
                    vm.fillAcroFormField(activeField.fullyQualifiedName, formatted)
                },
                onPrev = { commitAndAdvanceFormField(activeField, uiState.activeFormDraftText, -1) },
                onNext = { commitAndAdvanceFormField(activeField, uiState.activeFormDraftText, 1) },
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
                        uiState.draftHistoryRevision++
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
}
