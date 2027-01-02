package com.mattar.app.features.viewer

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.DocumentTabSnapshot
import com.mattar.app.features.EditorUiState
import com.mattar.app.features.tools.ToolboxSheetHostState
import com.mattar.app.features.viewer.viewport.ContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.InSessionTextHistory
import com.mattar.app.features.viewer.viewport.TextEditSnapshot
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.UiText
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
    topBarCanUndo: Boolean,
    topBarCanRedo: Boolean,
    contextualTextActions: List<ContextualMenuAction>,
    topChromeEnter: EnterTransition,
    topChromeExit: ExitTransition,
    onReadAloud: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val reducedMotion = LocalReducedMotion.current
    val resolvedTopEnter = MattarMotion.enter(reducedMotion, topChromeEnter)
    val resolvedTopExit = MattarMotion.exit(reducedMotion, topChromeExit)
    val jumpToPageWithHistory = actions.jumpToPageWithHistory
    val requestClose = actions.requestClose
    val requestCloseTab = actions.requestCloseTab
    val requestExitEditMode = actions.requestExitEditMode

    fun performOrderedSave(exitToReadMode: Boolean, closeAfterSave: Boolean = false, forceSaveEvenIfClean: Boolean = false) = actions.performOrderedSave(exitToReadMode, closeAfterSave, forceSaveEvenIfClean)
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
                enter = resolvedTopEnter,
                exit = resolvedTopExit,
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
                                    if (!revertDirtyFormDraftIfPresent(uiState, editor.formFields)) {
                                        scope.launch {
                                            saveMutex.withLock {
                                                vm.undoAwait()
                                            }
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
                        onReadAloud = onReadAloud,
                        onViewSettings = { uiState.showViewSettings = true },
                        onSearchClick = { uiState.showInlineSearch = !uiState.showInlineSearch },
                        onExport = {
                            scope.launch {
                                if (actions.flushPendingEditsAwait()) {
                                    uiState.pendingExportIsFallback = false
                                    actions.launchExport(defaultExportFileName(doc.name))
                                } else {
                                    vm.notify(UiText.StringResource(R.string.viewer_export_pending_edits_failed))
                                }
                            }
                        },
                        onConvert = {
                            scope.launch {
                                if (actions.commitAndSavePendingEditsAwait()) {
                                    viewerToolboxHostState.openConvert(doc)
                                } else {
                                    vm.notify(UiText.StringResource(R.string.viewer_convert_save_pending_edits))
                                }
                            }
                        },
                        onShare = { uiState.showShareOptions = true },
                        onPrint = {
                            scope.launch {
                                if (!actions.flushPendingEditsAwait()) {
                                    vm.notify(UiText.StringResource(R.string.viewer_print_pending_edits_failed))
                                    return@launch
                                }
                                val prepared = withContext(Dispatchers.IO) {
                                    runCatching { vm.preparePrintFile() }.getOrNull()
                                }
                                if (prepared == null) {
                                    vm.notify(UiText.StringResource(R.string.viewer_print_prepare_failed))
                                    return@launch
                                }
                                val launched = runCatching { printPdfDocument(context, prepared) }.getOrDefault(false)
                                if (!launched) {
                                    if (prepared.isTemporary && prepared.file.exists()) {
                                        runCatching { prepared.file.delete() }
                                    }
                                    vm.notify(UiText.StringResource(R.string.viewer_print_unavailable))
                                }
                            }
                        },
                        onPages = { uiState.showPages = true },
                        onCrop = {
                            scope.launch {
                                if (actions.commitAndSavePendingEditsAwait()) {
                                    viewerToolboxHostState.openCrop(doc)
                                } else {
                                    vm.notify(UiText.StringResource(R.string.viewer_crop_save_pending_edits))
                                }
                            }
                        },
                        onWatermark = { viewerToolboxHostState.openWatermark(doc) },
                        onProtect = {
                            scope.launch {
                                if (actions.commitAndSavePendingEditsAwait()) {
                                    viewerToolboxHostState.openProtect(doc)
                                } else {
                                    vm.notify(UiText.StringResource(R.string.viewer_protect_save_pending_edits))
                                }
                            }
                        },
                        onClearForm = if (editor.formFields.any { it.isMutableNonSignature }) {
                            { uiState.showClearFormConfirm = true }
                        } else {
                            null
                        },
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
                enter = resolvedTopEnter,
                exit = resolvedTopExit,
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
                    matchWholeWord = uiState.inlineSearchMatchWholeWord,
                    search = inlineSearch,
                    onQueryChange = { uiState.inlineSearchQuery = it },
                    onToggleMatchCase = { uiState.inlineSearchMatchCase = !uiState.inlineSearchMatchCase },
                    onToggleMatchWholeWord = {
                        uiState.inlineSearchMatchWholeWord = !uiState.inlineSearchMatchWholeWord
                    },
                    onReplaceAll = if (editor.mode != EditorMode.Read) {
                        { query, replacement, matchCase, matchWholeWord ->
                            if (!actions.flushPendingEditsAwait()) {
                                vm.notify(UiText.StringResource(R.string.viewer_replace_pending_edits_failed))
                                null
                            } else {
                                vm.replaceTextInDocument(query, replacement, matchCase, matchWholeWord)
                            }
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
            enter = resolvedTopEnter,
            exit = resolvedTopExit,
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
                            scope.launch {
                                if (actions.flushPendingEditsAwait()) {
                                    uiState.pendingExportIsFallback = true
                                    uiState.pendingCloseAfterExport = false
                                    actions.launchExport(defaultExportFileName(doc.name))
                                } else {
                                    vm.notify(UiText.StringResource(R.string.viewer_export_pending_edits_failed))
                                }
                            }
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
                            contentDescription = stringResource(R.string.viewer_dismiss_read_only_notice_cd),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}
