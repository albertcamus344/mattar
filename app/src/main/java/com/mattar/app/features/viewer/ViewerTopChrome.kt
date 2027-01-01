package com.mattar.app.features.viewer

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.DocumentTabSnapshot
import com.mattar.app.features.EditorUiState
import com.mattar.app.features.shareFile
import com.mattar.app.features.tools.ToolboxSheetHostState
import com.mattar.app.features.viewer.viewport.ContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.InSessionTextHistory
import com.mattar.app.features.viewer.viewport.OrderedSaveResult
import com.mattar.app.features.viewer.viewport.PdfViewportController
import com.mattar.app.features.viewer.viewport.TextEditSnapshot
import com.mattar.app.features.viewer.viewport.commitPendingAndSave
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.UserProfilePreferences
import com.mattar.app.pdf.printPdfDocument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Composable
internal fun BoxScope.ViewerTopChrome(
    vm: AppViewModel,
    editor: EditorUiState,
    profile: UserProfilePreferences,
    doc: PdfDocument,
    openTabs: List<DocumentTabSnapshot>,
    uiState: ViewerUiState,
    viewerToolboxHostState: ToolboxSheetHostState,
    viewportController: PdfViewportController,
    contentEditingCoordinator: ContentEditingCoordinator,
    inlineSearch: DocumentSearchState,
    draftHistory: InSessionTextHistory,
    saveMutex: Mutex,
    scope: CoroutineScope,
    actions: ViewerScreenActions,
    editingBlock: PdfTextBlock?,
    activeNewTextDraft: NewTextDraft?,
    hasAnyUnsavedChanges: Boolean,
    topBarVisible: Boolean,
    showDocumentTabStrip: Boolean,
    isFormattingDocked: Boolean,
    topBarCanUndo: Boolean,
    topBarCanRedo: Boolean,
    contextualTextActions: List<Pair<String, () -> Unit>>,
    topChromeEnter: EnterTransition,
    topChromeExit: ExitTransition,
    bottomChromeEnter: EnterTransition,
    bottomChromeExit: ExitTransition,
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val jumpToPage = actions.jumpToPage
    val jumpToPageWithHistory = actions.jumpToPageWithHistory
    val requestClose = actions.requestClose
    val requestCloseTab = actions.requestCloseTab
    val requestExitEditMode = actions.requestExitEditMode

    fun performOrderedSave(exitToReadMode: Boolean, closeAfterSave: Boolean = false, forceSaveEvenIfClean: Boolean = false) = actions.performOrderedSave(exitToReadMode, closeAfterSave, forceSaveEvenIfClean)
    val commitNewTextDraftIfPresentAwait = actions.commitNewTextDraftIfPresentAwait

    suspend fun flushActiveFormFieldAwait(clearSelection: Boolean = true): Boolean = actions.flushActiveFormFieldAwait(clearSelection)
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
                        onBack = requestClose,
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
                                        uiState.draftHistoryRevision++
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
                                        uiState.draftHistoryRevision++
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
                                        actions.launchExport(defaultExportFileName(doc.name))
                                    } else {
                                        vm.notify("Couldn't apply pending edits before exporting")
                                    }
                                }
                            }
                        },
                        onConvert = { viewerToolboxHostState.openConvert(doc) },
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
                                viewerToolboxHostState.openCrop(doc)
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
                                            viewerToolboxHostState.openCrop(doc)
                                        } else {
                                            vm.notify("Save your pending edits before cropping")
                                        }
                                    }
                                }
                            }
                        },
                        onWatermark = { viewerToolboxHostState.openWatermark(doc) },
                        onProtect = { viewerToolboxHostState.openProtect(doc) },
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
                            actions.launchExport(defaultExportFileName(doc.name))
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
}
