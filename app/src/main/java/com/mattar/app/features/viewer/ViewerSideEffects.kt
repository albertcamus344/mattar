package com.mattar.app.features.viewer

import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mattar.app.R
import com.mattar.app.designsystem.components.LoadingOverlay
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.EditorUiState
import com.mattar.app.features.viewer.viewport.ContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.PdfViewportController
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.UserProfilePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Composable
internal fun ViewerSideEffects(
    vm: AppViewModel,
    editor: EditorUiState,
    profile: UserProfilePreferences,
    doc: PdfDocument?,
    uiState: ViewerUiState,
    listState: LazyListState,
    viewportController: PdfViewportController,
    contentEditingCoordinator: ContentEditingCoordinator,
    inlineSearch: DocumentSearchState,
    initialPage: Int,
    initialSearchQuery: String,
    initialDocId: String?,
) {
    val context = LocalContext.current
    val inlineHits = inlineSearch.page.hits
    LaunchedEffect(viewportController, editor.mode) {
        viewportController.currentPageState.collect {
            if (editor.mode == EditorMode.Annotate || editor.mode == EditorMode.Edit || editor.mode == EditorMode.Sign) {
                uiState.lastEditingMode = editor.mode
                uiState.showSplitMenu = false
                uiState.readChromeVisible = true
            }
        }
    }

    var lastActiveDocId by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    LaunchedEffect(doc?.id) {
        val currentDocId = doc?.id
        if (lastActiveDocId != null && lastActiveDocId != currentDocId) {
            uiState.resetDocumentScopedState()
            contentEditingCoordinator.discardEditing()
            contentEditingCoordinator.selectImage(null)
        } else {
            uiState.clearReadSelection()
        }
        if (currentDocId != null) {
            lastActiveDocId = currentDocId
        }
    }

    LaunchedEffect(editor.version) {
        uiState.clearReadSelection()
        uiState.selectedInkId = null
        uiState.selectedMarkupId = null
        contentEditingCoordinator.onDocumentVersionChanged(editor.textBlocks)
        uiState.selectedText = contentEditingCoordinator.selectionState.value.selectedText
        if (viewportController.currentPageState.value >= editor.pageCount) {
            viewportController.scrollToPage((editor.pageCount - 1).coerceAtLeast(0))
        }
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
                uiState.lastImageCounts[pendingAddedPage] = samePageCount
                uiState.selectedImage = added
                contentEditingCoordinator.selectImage(added)
                return@LaunchedEffect
            }
        }
        val curImg = uiState.selectedImage
        if (curImg != null) {
            val samePage = editor.imageBlocks.filter { it.pageIndex == curImg.pageIndex }
            val previousCount = uiState.lastImageCounts.put(curImg.pageIndex, samePage.size)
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
    LaunchedEffect(
        doc?.id,
        editor.isLoading,
        editor.pageCount,
        initialPage,
        initialDocId,
        editor.initialPage,
        editor.restoredScrollOffset,
        editor.restoredZoom,
        editor.restoredHorizontalScroll,
        viewportController,
    ) {
        val targetDoc = doc ?: return@LaunchedEffect
        val targetDocId = targetDoc.id
        if (!editor.isLoading &&
            editor.session != null &&
            editor.pageCount > 0 &&
            uiState.appliedInitialPageDocId != targetDocId
        ) {
            uiState.appliedInitialPageDocId = null
            viewportController.restoreViewportStateSuspend(
                zoom = editor.restoredZoom,
                horizontalScrollPx = editor.restoredHorizontalScroll,
            )
            val useRouteInitialPage = initialPage >= 0 &&
                !uiState.consumedInitialPageRoute &&
                (initialDocId == null || targetDocId == initialDocId)
            if (useRouteInitialPage) {
                uiState.consumedInitialPageRoute = true
            }
            val savedPage = targetDoc.lastReadPage
            val savedOffset = targetDoc.lastReadScrollOffset.coerceAtLeast(0)
            val (targetPage, targetOffset) = when {
                useRouteInitialPage -> initialPage.coerceIn(0, editor.pageCount - 1) to 0
                editor.initialPage > 0 || editor.restoredScrollOffset > 0 ->
                    editor.initialPage.coerceIn(0, editor.pageCount - 1) to editor.restoredScrollOffset.coerceAtLeast(0)
                savedPage in 0 until editor.pageCount -> savedPage to savedOffset
                else -> {
                    if (savedPage >= editor.pageCount) {
                        vm.updateReadingPosition(targetDocId, 0, 0)
                    }
                    0 to 0
                }
            }
            viewportController.scrollToPositionSuspend(targetPage, targetOffset)
            uiState.appliedInitialPageDocId = targetDocId
        }
    }

    // Track live viewport state (page, vertical scroll offset, zoom, horizontal scroll) into the
    // active tab snapshot so switching tabs restores the exact reading position and zoom level.
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    LaunchedEffect(doc?.id, editor.isLoading, editor.pageCount, listState, viewportController) {
        val activeDocId = doc?.id ?: return@LaunchedEffect
        if (editor.isLoading || editor.pageCount <= 0) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow {
            val isHorizontal = com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode).isHorizontalPager
            val pageIdx = if (isHorizontal) {
                viewportController.currentPageState.value
            } else {
                listState.firstVisibleItemIndex
            }
            val scrollOff = if (isHorizontal) 0 else listState.firstVisibleItemScrollOffset
            val z = viewportController.zoomState.value
            val hScroll = viewportController.horizontalScrollState.value
            ViewportSnapshotSample(
                currentPage = pageIdx,
                scrollOffset = scrollOff,
                zoomMilli = (z * 1000f).toInt(),
                horizontalScroll = hScroll,
            )
        }
            .distinctUntilChanged()
            .debounce(VIEWPORT_STATE_DEBOUNCE_MS)
            .collect { sample ->
                if (uiState.appliedInitialPageDocId == activeDocId) {
                    vm.updateActiveTabViewportState(
                        docId = activeDocId,
                        currentPage = sample.currentPage,
                        scrollOffset = sample.scrollOffset,
                        zoom = sample.zoom,
                        horizontalScroll = sample.horizontalScroll,
                    )
                }
            }
    }

    // Debounced reading-position persistence as user scrolls
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    LaunchedEffect(doc?.id, editor.isLoading, editor.pageCount, listState, viewportController) {
        val activeDocId = doc?.id ?: return@LaunchedEffect
        if (editor.isLoading || editor.pageCount <= 0) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow {
            val isHorizontal = com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode).isHorizontalPager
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

    // Immediate reading-position persistence when leaving viewer or switching tabs
    val latestEditorForDispose by androidx.compose.runtime.rememberUpdatedState(editor)
    val latestProfileForDispose by androidx.compose.runtime.rememberUpdatedState(profile)
    androidx.compose.runtime.DisposableEffect(doc?.id, listState, viewportController) {
        val closingDocId = doc?.id
        val outgoingListState = listState
        val outgoingViewportController = viewportController
        onDispose {
            val currentEditor = latestEditorForDispose
            if (closingDocId != null &&
                uiState.appliedInitialPageDocId == closingDocId &&
                !currentEditor.isLoading &&
                currentEditor.pageCount > 0
            ) {
                val isHorizontal = com.mattar.app.model.PdfViewLayoutMode.fromKey(latestProfileForDispose.pdfViewLayoutMode).isHorizontalPager
                val pageIdx = if (isHorizontal) {
                    outgoingViewportController.currentPageState.value
                } else {
                    outgoingListState.firstVisibleItemIndex
                }
                val scrollOff = if (isHorizontal) 0 else outgoingListState.firstVisibleItemScrollOffset
                vm.updateActiveTabViewportState(
                    docId = closingDocId,
                    currentPage = pageIdx,
                    scrollOffset = scrollOff,
                    zoom = outgoingViewportController.zoomState.value,
                    horizontalScroll = outgoingViewportController.horizontalScrollState.value,
                )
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

    val pendingGlobalSearchKey = doc?.id?.let { id ->
        val q = initialSearchQuery.trim()
        val matchesRouteDoc = initialDocId == null || id == initialDocId
        if (matchesRouteDoc && q.isNotEmpty() && initialPage >= 0) "$id|$q|$initialPage" else null
    }
    LaunchedEffect(doc?.id, initialSearchQuery, initialPage, inlineHits, inlineSearch.loading, inlineSearch.page.hasMore) {
        val key = pendingGlobalSearchKey ?: return@LaunchedEffect
        if (inlineHits.isNotEmpty() && uiState.focusedGlobalSearchKey != key) {
            val matchIndex = inlineHits.indexOfFirst { it.pageIndex == initialPage }
            if (matchIndex >= 0) {
                uiState.focusedGlobalSearchKey = key
                inlineSearch.selectMatch(matchIndex)
            } else if (!inlineSearch.loading && inlineSearch.page.hasMore) {
                inlineSearch.nextPage()
            } else if (!inlineSearch.loading) {
                uiState.focusedGlobalSearchKey = key
            }
        }
    }
    val activeMatch = inlineHits.getOrNull(inlineSearch.activeIndex)
    LaunchedEffect(activeMatch, pendingGlobalSearchKey, uiState.focusedGlobalSearchKey, profile.pdfViewLayoutMode, editor.mode) {
        if (pendingGlobalSearchKey != null && uiState.focusedGlobalSearchKey != pendingGlobalSearchKey) {
            // Wait for the target page hit from Global Search instead of yanking back to page 1.
            return@LaunchedEffect
        }
        activeMatch?.let { hit ->
            val isReflow = com.mattar.app.model.PdfViewLayoutMode.fromKey(profile.pdfViewLayoutMode) ==
                com.mattar.app.model.PdfViewLayoutMode.REFLOW &&
                editor.mode == EditorMode.Read
            if (isReflow) {
                if (shouldScrollReflowSearchToPage(hit.pageIndex, viewportController.currentPageState.value)) {
                    viewportController.scrollToPage(hit.pageIndex)
                }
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
}

internal const val VIEWPORT_STATE_DEBOUNCE_MS = 100L

internal data class ViewportSnapshotSample(
    val currentPage: Int,
    val scrollOffset: Int,
    val zoomMilli: Int,
    val horizontalScroll: Int,
) {
    val zoom: Float get() = zoomMilli / 1000f
}

internal data class ViewerBackNavigationState(
    val backInterceptorEnabled: Boolean,
    val willExitViewerOrModeOnBack: Boolean,
)

internal fun computeViewerBackNavigationState(
    uiState: ViewerUiState,
    editorMode: EditorMode,
    isEditingTextInPlace: Boolean,
    shouldGuardClose: Boolean,
): ViewerBackNavigationState {
    val hasTransientOverlayOrSelection = uiState.showInlineSearch ||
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
        isEditingTextInPlace
    val shouldInterceptExit = editorMode != EditorMode.Read || shouldGuardClose
    return ViewerBackNavigationState(
        backInterceptorEnabled = hasTransientOverlayOrSelection || shouldInterceptExit,
        willExitViewerOrModeOnBack = !hasTransientOverlayOrSelection && shouldInterceptExit,
    )
}

internal fun shouldScrollReflowSearchToPage(
    hitPageIndex: Int,
    currentPageIndex: Int,
): Boolean = hitPageIndex != currentPageIndex

@Composable
internal fun ViewerBackNavigationHandler(
    editor: EditorUiState,
    uiState: ViewerUiState,
    contentEditingCoordinator: ContentEditingCoordinator,
    isEditingTextInPlace: Boolean,
    shouldGuardClose: Boolean,
    saveMutex: Mutex,
    scope: CoroutineScope,
    viewerBackProgress: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    onFlushActiveFormField: suspend (Boolean) -> Boolean,
    onCommitNewTextDraftIfPresent: () -> Unit,
    onRequestExitEditMode: () -> Unit,
    onRequestClose: () -> Unit,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val commitNewTextDraftIfPresent = onCommitNewTextDraftIfPresent
    val requestExitEditMode = onRequestExitEditMode
    val requestClose = onRequestClose
    val backNavigationState = computeViewerBackNavigationState(
        uiState = uiState,
        editorMode = editor.mode,
        isEditingTextInPlace = isEditingTextInPlace,
        shouldGuardClose = shouldGuardClose,
    )
    val backInterceptorEnabled = backNavigationState.backInterceptorEnabled
    val willExitViewerOrModeOnBack = backNavigationState.willExitViewerOrModeOnBack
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
                        onFlushActiveFormField(true)
                    }
                }
            }
            uiState.newTextDraft != null -> {
                keyboardController?.hide()
                if (uiState.newTextDraft?.text?.isNotBlank() == true) {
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
                        uiState.viewerBackEdge = backEvent.swipeEdge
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
}

@Composable
internal fun ViewerStatusOverlay(
    vm: AppViewModel,
    editor: EditorUiState,
    doc: PdfDocument?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val handleOverlayBack: () -> Unit = {
        if (!vm.cancelPendingOpenAndRestoreTab()) {
            onBack()
        }
    }
    BackHandler(enabled = !editor.isLoading) {
        handleOverlayBack()
    }
    when {
        editor.isLoading -> {
            Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                LoadingOverlay(
                    status = stringResource(R.string.nav_opening_document),
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        editor.requiresPassword && doc != null -> {
            PasswordUnlockScreen(
                docName = doc.name,
                sizeBytes = doc.sizeBytes,
                errorMessage = editor.passwordError,
                isUnlocking = editor.isUnlocking,
                onUnlock = { password -> vm.unlockEditorDocument(password) },
                onBack = handleOverlayBack,
                modifier = modifier,
            )
        }

        editor.error != null || doc == null || editor.session == null -> {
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
                            onClick = handleOverlayBack,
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
        }
    }
}
