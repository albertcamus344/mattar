package com.mattar.app.features.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
import com.mattar.app.designsystem.components.ContextualTopBar
import com.mattar.app.designsystem.components.DocumentBrowseTabBar
import com.mattar.app.designsystem.components.DocumentGridCard
import com.mattar.app.designsystem.components.DocumentGridCardSkeleton
import com.mattar.app.designsystem.components.DocumentGridDefaults
import com.mattar.app.designsystem.components.DocumentPagerBackHandler
import com.mattar.app.designsystem.components.DocumentPanel
import com.mattar.app.designsystem.components.DocumentRow
import com.mattar.app.designsystem.components.DocumentRowSkeleton
import com.mattar.app.designsystem.components.EmptyDocuments
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarTopAppBar
import com.mattar.app.designsystem.components.ViewModeButtonGroup
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.components.rememberDocumentSelectionState
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.BrowseDocumentActionDialogHost
import com.mattar.app.features.rememberBrowseDocumentActionController
import com.mattar.app.features.tools.ToolboxSheetHost
import com.mattar.app.features.tools.ToolboxSheetHostState
import com.mattar.app.features.tools.rememberToolboxSheetHostState
import com.mattar.app.model.DocumentBrowseTabKey
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import kotlinx.coroutines.launch

internal interface HomeRecompositionObserver {
    fun onRootCompose() {}

    fun onTopBarCompose(isScrolled: Boolean) {}

    fun onDocumentListCompose() {}
}

internal val LocalHomeRecompositionObserver = staticCompositionLocalOf<HomeRecompositionObserver?> { null }

@Composable
fun HomeScreen(
    documents: List<PdfDocument>,
    onOpenDocument: (PdfDocument) -> Unit,
    onToggleFavorite: (PdfDocument) -> Unit,
    onDuplicate: (PdfDocument) -> Unit,
    onDelete: (PdfDocument) -> Unit,
    modifier: Modifier = Modifier,
    vm: AppViewModel? = null,
    onOpenDocumentWithMode: (PdfDocument, EditorMode) -> Unit = { doc, _ -> onOpenDocument(doc) },
    onTool: (String) -> Unit = {},
    onLaunchTool: ((String) -> Unit)? = null,
    toolboxHostState: ToolboxSheetHostState? = null,
    onMergeDocuments: ((List<PdfDocument>) -> Unit)? = null,
    onCompressDocument: ((PdfDocument) -> Unit)? = null,
    onSearchClick: (() -> Unit)? = null,
    onProfileClick: (() -> Unit)? = null,
    isLoading: Boolean = false,
    onOpenPdf: (() -> Unit)? = null,
    onScanDocument: (() -> Unit)? = null,
) {
    val homeTabs = remember { listOf(DocumentBrowseTabKey.Recent, DocumentBrowseTabKey.Starred) }
    val homeTabItems = remember(homeTabs) {
        listOf(
            DocumentBrowseTabKey.Recent to "Recent",
            DocumentBrowseTabKey.Starred to "Starred",
        )
    }
    val recompositionObserver = LocalHomeRecompositionObserver.current
    if (recompositionObserver != null) {
        SideEffect { recompositionObserver.onRootCompose() }
    }
    var filterStorageKey by rememberSaveable { mutableStateOf(DocumentBrowseTabKey.Recent.toStorageKey()) }
    val filter = DocumentBrowseTabKey.fromStorageKey(filterStorageKey)

    fun setFilter(tabKey: DocumentBrowseTabKey) {
        filterStorageKey = tabKey.toStorageKey()
    }
    val pagerState = rememberPagerState(
        initialPage = homeTabs.indexOf(filter).coerceAtLeast(0),
        pageCount = { homeTabs.size },
    )
    val coroutineScope = rememberCoroutineScope()
    var localGridView by remember { mutableStateOf(false) }
    val isGridView = if (vm != null) {
        val state by vm.prefsStore.homeGridView.collectAsStateWithLifecycle()
        state
    } else {
        localGridView
    }

    fun setGridView(grid: Boolean) {
        if (vm != null) {
            vm.prefsStore.setHomeGridView(grid)
        } else {
            localGridView = grid
        }
    }
    val customFolders = if (vm != null) {
        val state by vm.customFolders.collectAsStateWithLifecycle()
        state
    } else {
        emptyList()
    }
    val selectionState = rememberDocumentSelectionState()
    val isSelectMode = selectionState.isSelectMode

    val recentGridState = rememberLazyGridState()
    val starredGridState = rememberLazyGridState()
    val isTopBarScrolled = remember(pagerState, recentGridState, starredGridState) {
        derivedStateOf {
            val activeState = if (pagerState.currentPage == 1) starredGridState else recentGridState
            activeState.firstVisibleItemIndex > 0 || activeState.firstVisibleItemScrollOffset > 8
        }
    }

    // Keep filter synced when user swipes HorizontalPager and clear selection
    LaunchedEffect(pagerState.currentPage) {
        val currentTab = homeTabs.getOrElse(pagerState.currentPage) { DocumentBrowseTabKey.Recent }
        if (filter != currentTab) {
            setFilter(currentTab)
            selectionState.clear()
        }
    }

    val resolvedToolboxHostState = toolboxHostState ?: rememberToolboxSheetHostState()
    val actionController = rememberBrowseDocumentActionController(
        vm = vm,
        selectionState = selectionState,
        toolboxHostState = resolvedToolboxHostState,
        onOpenDocument = onOpenDocument,
        onToggleFavorite = onToggleFavorite,
        onDuplicate = onDuplicate,
        onDelete = onDelete,
        onMergeFallback = onMergeDocuments,
    )
    val documentRowActions = actionController.documentRowActions

    val allSorted = remember(documents) {
        documents.sortedByDescending { maxOf(it.lastOpenedAt ?: 0L, it.modifiedAt) }
    }
    val starredSorted = remember(allSorted) {
        allSorted.filter { it.isFavorite }
    }
    val visible = if (filter == DocumentBrowseTabKey.Starred) starredSorted else allSorted
    val liveVisibleIds = remember(visible) { visible.mapTo(mutableSetOf()) { it.id } }
    LaunchedEffect(liveVisibleIds) {
        selectionState.retainOnly(liveVisibleIds)
    }

    DocumentPagerBackHandler(
        pagerState = pagerState,
        isSelectMode = isSelectMode,
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .statusBarsPadding(),
    ) {
        HomeTopBar(
            isSelectMode = isSelectMode,
            selectedIds = selectionState.selectedIds,
            documents = documents,
            visible = visible,
            isScrolledProvider = { isTopBarScrolled.value },
            onClearSelection = selectionState::clear,
            onSelectAll = { actionController.toggleSelectAll(visible) },
            onMergeSelected = actionController::mergeSelected,
            onShareSelected = actionController::shareSelected,
            onMoveSelected = if (actionController.canMoveSelected) actionController::requestMoveSelected else null,
            onDeleteSelected = actionController::deleteSelected,
            onSearchClick = onSearchClick,
            onProfileClick = onProfileClick,
        )

        DocumentPanel {
            val reducedMotion = LocalReducedMotion.current
            val viewModeFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
            HomeFilterAndViewBar(
                tabItems = homeTabItems,
                selectedTab = filter,
                pagerState = pagerState,
                onSelectTab = ::setFilter,
                isGridView = isGridView,
                onToggleGridView = { setGridView(it) },
            )

            // Slideable HorizontalPager backed by a genuinely lazy LazyVerticalGrid (list or 2-column grid)
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalAlignment = Alignment.Top,
                key = { page -> homeTabs[page].toStorageKey() },
            ) { pageIndex ->
                val currentFilter = homeTabs[pageIndex]
                val tabDocs = if (currentFilter == DocumentBrowseTabKey.Starred) starredSorted else allSorted
                AnimatedContent(
                    targetState = isGridView,
                    transitionSpec = {
                        MattarMotion.fadeContentTransform(reducedMotion, viewModeFadeSpec)
                    },
                    label = "home_view_mode_transition",
                ) { gridMode ->
                    if (recompositionObserver != null) {
                        SideEffect { recompositionObserver.onDocumentListCompose() }
                    }
                    val gridState = if (currentFilter == DocumentBrowseTabKey.Starred) starredGridState else recentGridState
                    LazyVerticalGrid(
                        state = gridState,
                        columns = if (gridMode) DocumentGridDefaults.Columns else GridCells.Fixed(1),
                        modifier = Modifier
                            .fillMaxSize()
                            .alwaysVerticalStretchOverscroll {
                                gridState.canScrollForward || gridState.canScrollBackward
                            }
                            .testTag("home_document_list_${currentFilter.toStorageKey()}"),
                        contentPadding = if (gridMode) {
                            DocumentGridDefaults.contentPadding(bottom = 96.dp)
                        } else {
                            PaddingValues(bottom = 96.dp)
                        },
                        horizontalArrangement = Arrangement.spacedBy(if (gridMode) DocumentGridDefaults.HorizontalSpacing else 0.dp),
                        verticalArrangement = Arrangement.spacedBy(if (gridMode) DocumentGridDefaults.VerticalSpacing else 2.dp),
                    ) {
                        if (isLoading && tabDocs.isEmpty()) {
                            if (gridMode) {
                                items(6) {
                                    DocumentGridCardSkeleton()
                                }
                            } else {
                                items(6) {
                                    DocumentRowSkeleton()
                                }
                            }
                        } else if (tabDocs.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                if (currentFilter == DocumentBrowseTabKey.Starred) {
                                    EmptyDocuments(
                                        title = stringResource(R.string.home_empty_starred_title),
                                        subtitle = stringResource(R.string.home_empty_starred_subtitle),
                                        icon = MaterialSymbols.Star,
                                        actionLabel = stringResource(R.string.home_empty_back_to_recent),
                                        onAction = {
                                            setFilter(DocumentBrowseTabKey.Recent)
                                            coroutineScope.launch {
                                                if (reducedMotion) {
                                                    pagerState.scrollToPage(0)
                                                } else {
                                                    pagerState.animateScrollToPage(0)
                                                }
                                            }
                                        },
                                    )
                                } else {
                                    EmptyDocuments(
                                        title = stringResource(R.string.home_empty_recent_title),
                                        onOpenPdf = onOpenPdf,
                                        onScanDocument = onScanDocument,
                                    )
                                }
                            }
                        } else if (gridMode) {
                            itemsIndexed(tabDocs, key = { _, doc -> doc.id }) { _, doc ->
                                val isSelected = selectionState.isSelected(doc.id)
                                DocumentGridCard(
                                    doc = doc,
                                    actions = documentRowActions,
                                    isSelectMode = isSelectMode,
                                    isSelected = isSelected,
                                    modifier = Modifier
                                        .animateItem(
                                            fadeInSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                            placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                            fadeOutSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                        ),
                                    onLongPress = { selectionState.select(doc.id) },
                                    onToggleSelect = { selectionState.toggle(doc.id) },
                                )
                            }
                        } else {
                            items(tabDocs, key = { it.id }) { doc ->
                                val isSelected = selectionState.isSelected(doc.id)
                                DocumentRow(
                                    doc = doc,
                                    actions = documentRowActions,
                                    showDivider = true,
                                    isSelectMode = isSelectMode,
                                    isSelected = isSelected,
                                    onToggleSelect = { selectionState.toggle(doc.id) },
                                    onLongPressSelect = { selectionState.select(doc.id) },
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                        placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                        fadeOutSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (toolboxHostState == null) {
        ToolboxSheetHost(
            state = resolvedToolboxHostState,
            vm = vm,
            documents = documents,
            onOpenDocument = onOpenDocument,
            onOpenDocumentWithMode = onOpenDocumentWithMode,
        )
    }

    BrowseDocumentActionDialogHost(
        controller = actionController,
        vm = vm,
        documents = documents,
        customFolders = customFolders,
        selectionState = selectionState,
    )
}

@Composable
private fun HomeTopBar(
    isSelectMode: Boolean,
    selectedIds: Set<String>,
    documents: List<PdfDocument>,
    visible: List<PdfDocument>,
    isScrolledProvider: () -> Boolean,
    onClearSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onMergeSelected: (List<PdfDocument>) -> Unit,
    onShareSelected: (List<PdfDocument>) -> Unit,
    onMoveSelected: ((List<PdfDocument>) -> Unit)?,
    onDeleteSelected: (List<PdfDocument>) -> Unit,
    onSearchClick: (() -> Unit)?,
    onProfileClick: (() -> Unit)?,
) {
    val recompositionObserver = LocalHomeRecompositionObserver.current
    if (isSelectMode) {
        val selectedDocs = remember(documents, selectedIds) {
            documents.filter { it.id in selectedIds }
        }
        if (recompositionObserver != null) {
            SideEffect { recompositionObserver.onTopBarCompose(isScrolled = false) }
        }
        ContextualTopBar(
            selectedCount = selectedIds.size,
            totalCount = visible.size,
            onClearSelection = onClearSelection,
            onSelectAll = onSelectAll,
            onMergeSelected = { onMergeSelected(selectedDocs) },
            onShareSelected = { onShareSelected(selectedDocs) },
            onMoveSelected = onMoveSelected?.let { handler -> { handler(selectedDocs) } },
            onDeleteSelected = { onDeleteSelected(selectedDocs) },
        )
    } else {
        val isScrolled = isScrolledProvider()
        if (recompositionObserver != null) {
            SideEffect { recompositionObserver.onTopBarCompose(isScrolled = isScrolled) }
        }
        MattarTopAppBar(
            title = stringResource(R.string.app_name),
            isScrolled = isScrolled,
            onSearchClick = onSearchClick,
            onProfileClick = onProfileClick,
        )
    }
}

@Composable
private fun HomeFilterAndViewBar(
    tabItems: List<Pair<DocumentBrowseTabKey, String>>,
    selectedTab: DocumentBrowseTabKey,
    pagerState: PagerState,
    onSelectTab: (DocumentBrowseTabKey) -> Unit,
    isGridView: Boolean,
    onToggleGridView: (Boolean) -> Unit,
) {
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
    ) {
        DocumentBrowseTabBar(
            tabItems = tabItems,
            selectedTabKey = selectedTab,
            pagerState = pagerState,
            tabTestTagPrefix = "home_tab",
            onSelectTab = onSelectTab,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .defaultMinSize(minHeight = 64.dp)
                .drawBehind {
                    val stroke = 1.dp.toPx()
                    val y = size.height - stroke / 2f
                    drawLine(dividerColor, Offset(0f, y), Offset(size.width, y), stroke)
                }
                .padding(start = 8.dp, end = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            ViewModeButtonGroup(
                isGridView = isGridView,
                onToggleGridView = onToggleGridView,
                listButtonTestTag = "home_view_list_button",
                gridButtonTestTag = "home_view_grid_button",
            )
        }
    }
}
