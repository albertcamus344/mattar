package com.mattar.app.features.viewer

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarModalBottomSheet
import com.mattar.app.designsystem.components.MattarSheetHeader
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.EditorUiState
import com.mattar.app.features.SaveEditorResult
import com.mattar.app.features.exportTextFileAndShare
import com.mattar.app.features.shareFile
import com.mattar.app.features.tools.ToolboxSheetHost
import com.mattar.app.features.tools.ToolboxSheetHostState
import com.mattar.app.features.tools.ViewerToolboxConfig
import com.mattar.app.features.viewer.viewport.ContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.ContentSelectionSummary
import com.mattar.app.features.viewer.viewport.PdfViewportController
import com.mattar.app.features.viewer.viewport.defaultFormatting
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.DocumentMetadata
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.UiText
import com.mattar.app.model.UserProfilePreferences
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ViewerSheetsHost(
    vm: AppViewModel,
    editor: EditorUiState,
    profile: UserProfilePreferences,
    doc: PdfDocument,
    session: PdfDocumentSession,
    libraryDocuments: List<PdfDocument>,
    uiState: ViewerUiState,
    viewerToolboxHostState: ToolboxSheetHostState,
    viewportController: PdfViewportController,
    contentEditingCoordinator: ContentEditingCoordinator,
    contentSelection: ContentSelectionSummary,
    saveMutex: Mutex,
    scope: CoroutineScope,
    actions: ViewerScreenActions,
    editingBlock: PdfTextBlock?,
    showAccessibleEditor: Boolean,
    onShowAccessibleEditorChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onOpenDocument: (PdfDocument, EditorMode, Int) -> Unit,
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val pageCount = editor.pageCount

    fun enterMode(
        targetMode: EditorMode,
        preservedSelection: ViewerAnnotationSelection? = null,
    ) = actions.enterMode(targetMode, preservedSelection)

    fun applyModeTransition(
        targetMode: EditorMode,
        preservedSelection: ViewerAnnotationSelection? = null,
    ) = actions.applyModeTransition(targetMode, preservedSelection)
    val jumpToPageWithHistory = actions.jumpToPageWithHistory

    fun performOrderedSave(exitToReadMode: Boolean, closeAfterSave: Boolean = false, forceSaveEvenIfClean: Boolean = false) = actions.performOrderedSave(exitToReadMode, closeAfterSave, forceSaveEvenIfClean)
    val commitNewTextDraftIfPresentAwait = actions.commitNewTextDraftIfPresentAwait

    suspend fun flushActiveFormFieldAwait(clearSelection: Boolean = true): Boolean = actions.flushActiveFormFieldAwait(clearSelection)
    val dirtyTabDocIds = actions.dirtyTabDocIds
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
                onDismiss = { onShowAccessibleEditorChange(false) },
                dismissOnApply = false,
                applyInProgress = applyingText,
                onEditInPlace = { onShowAccessibleEditorChange(false) },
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
                                    onShowAccessibleEditorChange(false)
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
            paneTitle = stringResource(R.string.viewer_shape_style_title),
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

    val viewerPreviewPdfFile by androidx.compose.runtime.produceState<java.io.File?>(
        initialValue = null,
        key1 = editor.workingFile,
        key2 = editor.version,
    ) {
        value = withContext(Dispatchers.IO) {
            editor.workingFile?.takeIf { it.exists() }
        }
    }
    ToolboxSheetHost(
        state = viewerToolboxHostState,
        vm = vm,
        viewerConfig = ViewerToolboxConfig(
            currentPageIndex = viewportController.currentPage,
            previewPdfFile = viewerPreviewPdfFile,
            activeSession = session?.takeIf { !editor.dirty && !it.isSessionClosed },
            showSaveDestinationToggle = false,
            showFlattenCopyToggle = true,
            onCropCompleted = { updated ->
                val targetPage = viewportController.currentPage
                if (updated.id != doc.id) {
                    onOpenDocument(updated, editor.mode, targetPage)
                } else {
                    vm.openEditor(updated, editor.mode, initialPage = targetPage)
                }
            },
            onProtectCompleted = { updated ->
                val targetPage = viewportController.currentPage
                if (updated.id != doc.id) {
                    onOpenDocument(updated, editor.mode, targetPage)
                } else {
                    vm.openEditor(updated, editor.mode, initialPage = targetPage)
                }
            },
            onFlattenCompleted = {
                val targetPage = viewportController.currentPage
                viewportController.scrollToPage(targetPage)
            },
        ),
    )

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
            onJumpToPage = jumpToPageWithHistory,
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
                    vm.notify(UiText.StringResource(R.string.viewer_external_link_no_app))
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
            twoPageCoverSeparate = profile.twoPageCoverSeparate,
            onTwoPageCoverSeparateChange = { separate ->
                vm.prefsStore.updateProfile { it.copy(twoPageCoverSeparate = separate) }
            },
            marginTrimMode = com.mattar.app.model.MarginTrimMode.fromKey(profile.marginTrimMode),
            onMarginTrimModeChange = { trimMode ->
                vm.prefsStore.updateProfile { it.copy(marginTrimMode = trimMode.key) }
            },
            customMarginTrim = uiState.customMarginTrim,
            onCustomMarginTrimChange = { updated ->
                uiState.customMarginTrim = updated
            },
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
        LaunchedEffect(doc.id, editor.version) {
            vm.ensureAnnotationsLoaded()
        }
        val exportChooserTitle = stringResource(R.string.viewer_comments_export_chooser_title, doc.name)
        CommentsSheet(
            notes = editor.noteAnnotations,
            markups = editor.markupAnnotations,
            inks = editor.inkAnnotations,
            shapes = editor.shapeAnnotations,
            stamps = editor.stampAnnotations,
            freeTexts = editor.freeTextAnnotations,
            documentName = doc.name,
            isLoading = editor.isAnnotationsLoading,
            onJumpToNote = { note ->
                jumpToPageWithHistory(note.pageIndex)
                uiState.editingNote = note
                uiState.showStickyNote = true
            },
            onJumpToMarkup = { markup ->
                jumpToPageWithHistory(markup.pageIndex)
                val selection = ViewerAnnotationSelection.Markup(markup.id)
                if (editor.mode != EditorMode.Annotate) {
                    enterMode(EditorMode.Annotate, preservedSelection = selection)
                } else {
                    uiState.selectAnnotation(selection)
                }
                vm.setAnnotateTool(AnnotateTool.Select)
            },
            onJumpToInk = { ink ->
                jumpToPageWithHistory(ink.pageIndex)
                val selection = ViewerAnnotationSelection.Ink(ink.id)
                if (editor.mode != EditorMode.Annotate) {
                    enterMode(EditorMode.Annotate, preservedSelection = selection)
                } else {
                    uiState.selectAnnotation(selection)
                }
                vm.setAnnotateTool(AnnotateTool.Select)
            },
            onJumpToShape = { shape ->
                jumpToPageWithHistory(shape.pageIndex)
                val selection = ViewerAnnotationSelection.Shape(shape.id)
                if (editor.mode != EditorMode.Annotate) {
                    enterMode(EditorMode.Annotate, preservedSelection = selection)
                } else {
                    uiState.selectAnnotation(selection)
                }
                vm.setAnnotateTool(AnnotateTool.Select)
            },
            onJumpToStamp = { stamp ->
                jumpToPageWithHistory(stamp.pageIndex)
                val selection = ViewerAnnotationSelection.Stamp(stamp.id)
                if (editor.mode != EditorMode.Annotate) {
                    enterMode(EditorMode.Annotate, preservedSelection = selection)
                } else {
                    uiState.selectAnnotation(selection)
                }
                vm.setAnnotateTool(AnnotateTool.Select)
            },
            onJumpToFreeText = { freeText ->
                jumpToPageWithHistory(freeText.pageIndex)
                val selection = ViewerAnnotationSelection.FreeText(freeText.id)
                if (editor.mode != EditorMode.Annotate) {
                    enterMode(EditorMode.Annotate, preservedSelection = selection)
                } else {
                    uiState.selectAnnotation(selection)
                }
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
            onDeleteFreeText = { freeText -> vm.deleteFreeTextAnnotation(freeText.pageIndex, freeText.id) },
            onClearAnnotations = { refs -> vm.deleteAnnotationsBatch(refs) },
            onExportAnnotations = { format, content ->
                scope.launch {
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

    fun placeSignatureBitmap(bitmap: Bitmap, closeSignaturePad: Boolean = false) {
        val targetField = uiState.pendingSignatureField
        if (targetField != null) {
            uiState.pendingSignatureField = null
            uiState.showFillSignPicker = false
            if (closeSignaturePad) {
                uiState.showSignaturePad = false
            }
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
                placeSignatureBitmap(bitmap, closeSignaturePad = true)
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
                actions.launchImagePicker()
            },
            onSelectSignature = { bitmap ->
                placeSignatureBitmap(bitmap)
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
                                        uiState.clearActiveFormDraft()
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
                                            uiState.clearActiveFormDraft()
                                            uiState.newTextDraft = null
                                            uiState.selectedText = null
                                            uiState.selectedImage = null
                                            contentEditingCoordinator.selectImage(null)
                                        }
                                        val closed = vm.closeTabAwait(
                                            action.docId,
                                            flushAutoSave = false,
                                            discardDirty = true,
                                        )
                                        if (closed && action.isLastTab) {
                                            onBack()
                                        }
                                    }
                                }
                            }
                            is PendingUnsavedAction.CloseViewer -> {
                                contentEditingCoordinator.discardEditing()
                                uiState.clearActiveFormDraft()
                                uiState.newTextDraft = null
                                uiState.selectedText = null
                                uiState.selectedImage = null
                                contentEditingCoordinator.selectImage(null)
                                vm.closeEditor(flushAutoSave = false, discardDirty = true)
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
            onResetAllFields = {
                uiState.showClearFormConfirm = true
            },
        )
    }

    if (uiState.showClearFormConfirm) {
        val clearFormTitle = stringResource(R.string.viewer_form_clear_confirm_title)
        MattarAlertDialog(
            onDismissRequest = { uiState.showClearFormConfirm = false },
            paneTitle = clearFormTitle,
            title = { Text(clearFormTitle, color = MaterialTheme.colorScheme.onSurface) },
            text = {
                Text(
                    stringResource(R.string.viewer_form_clear_confirm_message),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        uiState.showClearFormConfirm = false
                        uiState.activeFormFieldName = null
                        uiState.activeFormDraftText = ""
                        keyboardController?.hide()
                        vm.resetAllFormFields()
                    },
                    modifier = Modifier.testTag("confirm_clear_form_button"),
                ) {
                    Text(
                        stringResource(R.string.viewer_form_clear_confirm_action),
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { uiState.showClearFormConfirm = false }) {
                    Text(
                        stringResource(R.string.common_cancel),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        )
    }

    if (uiState.showShareOptions) {
        val resources = LocalResources.current

        fun launchViewerShare(flattened: Boolean) {
            uiState.showShareOptions = false
            scope.launch {
                if (!actions.flushPendingEditsAwait()) {
                    vm.notify(resources.getString(R.string.viewer_share_pending_edits_failed))
                    return@launch
                }
                val fileToShare = withContext(Dispatchers.IO) {
                    runCatching {
                        if (flattened) vm.shareFlattenedFile() else vm.shareFile()
                    }.getOrNull()
                }
                if (fileToShare == null) {
                    vm.notify(resources.getString(R.string.viewer_share_prepare_failed))
                    return@launch
                }
                runCatching {
                    shareFile(
                        context = context,
                        file = fileToShare,
                        chooserTitle = resources.getString(R.string.viewer_share_sheet_title),
                    )
                }.onFailure {
                    vm.notify(resources.getString(R.string.viewer_share_launch_failed))
                }
            }
        }
        ViewerShareOptionsSheet(
            onDismiss = { uiState.showShareOptions = false },
            onShareOriginal = { launchViewerShare(flattened = false) },
            onShareFlattened = { launchViewerShare(flattened = true) },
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ViewerShareOptionsSheet(
    onDismiss: () -> Unit,
    onShareOriginal: () -> Unit,
    onShareFlattened: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetTitle = stringResource(R.string.viewer_share_sheet_title)
    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = sheetTitle,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("viewer_share_options_sheet"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MattarSheetHeader(
                title = sheetTitle,
                onDismiss = onDismiss,
                closeContentDescription = stringResource(R.string.viewer_share_sheet_close_cd),
            )
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(scheme.surfaceContainerLow)
                    .clickable(role = Role.Button, onClick = onShareOriginal)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .testTag("viewer_share_original_option"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = MaterialSymbols.Description,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.viewer_share_original_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.viewer_share_original_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(scheme.surfaceContainerLow)
                    .clickable(role = Role.Button, onClick = onShareFlattened)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .testTag("viewer_share_flattened_option"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = MaterialSymbols.Layers,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.viewer_share_flattened_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.viewer_share_flattened_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
