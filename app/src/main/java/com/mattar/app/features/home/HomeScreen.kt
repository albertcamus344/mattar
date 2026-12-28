package com.mattar.app.features.home

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.designsystem.components.ActionTile
import com.mattar.app.designsystem.components.ContextualTopBar
import com.mattar.app.designsystem.components.DocumentBrowseTabBar
import com.mattar.app.designsystem.components.DocumentGridCard
import com.mattar.app.designsystem.components.DocumentGridCardSkeleton
import com.mattar.app.designsystem.components.DocumentGridDefaults
import com.mattar.app.designsystem.components.DocumentPanel
import com.mattar.app.designsystem.components.DocumentRow
import com.mattar.app.designsystem.components.DocumentRowSkeleton
import com.mattar.app.designsystem.components.EmptyDocuments
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarDestructiveDialogButton
import com.mattar.app.designsystem.components.MattarTopAppBar
import com.mattar.app.designsystem.components.RenameDocumentDialog
import com.mattar.app.designsystem.components.SectionHeader
import com.mattar.app.designsystem.components.ViewModeButtonGroup
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.shareFile
import com.mattar.app.features.shareMultiplePdfs
import com.mattar.app.features.tools.ToolDocumentPickerHost
import com.mattar.app.features.tools.ToolboxSheetHost
import com.mattar.app.features.tools.rememberToolboxSheetHostState
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.formatBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal interface HomeRecompositionObserver {
    fun onRootCompose() {}

    fun onTopBarCompose(isScrolled: Boolean) {}

    fun onQuickToolsHeaderCompose() {}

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
    onMergeDocuments: ((List<PdfDocument>) -> Unit)? = null,
    onCompressDocument: ((PdfDocument) -> Unit)? = null,
    onSearchClick: (() -> Unit)? = null,
    onProfileClick: (() -> Unit)? = null,
    isLoading: Boolean = false,
    onOpenPdf: (() -> Unit)? = null,
    onScanDocument: (() -> Unit)? = null,
) {
    val homeTabs = remember { listOf("Recent", "Starred") }
    val homeTabItems = remember(homeTabs) { homeTabs.map { it to it } }
    val recompositionObserver = LocalHomeRecompositionObserver.current
    if (recompositionObserver != null) {
        SideEffect { recompositionObserver.onRootCompose() }
    }
    var filter by rememberSaveable { mutableStateOf("Recent") }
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
    var renameTarget by remember { mutableStateOf<PdfDocument?>(null) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    val isSelectMode = selectedIds.isNotEmpty()
    val context = LocalContext.current

    // Collapsible Quick Tools header offset driven smoothly by nested vertical scrolling in the lazy document list
    var quickToolsHeightPx by remember { mutableIntStateOf(0) }
    var quickToolsOffsetPx by remember { mutableFloatStateOf(0f) }
    val isTopBarScrolled = remember {
        derivedStateOf { quickToolsOffsetPx < -4f }
    }

    val quickToolsNestedScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val maxCollapse = quickToolsHeightPx.toFloat()
                if (maxCollapse <= 0f) return Offset.Zero
                val dy = available.y
                // Scrolling down (dy < 0): collapse Quick Tools before scrolling the lazy list
                if (dy < 0f && quickToolsOffsetPx > -maxCollapse) {
                    val newOffset = (quickToolsOffsetPx + dy).coerceIn(-maxCollapse, 0f)
                    val consumedY = newOffset - quickToolsOffsetPx
                    quickToolsOffsetPx = newOffset
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                val maxCollapse = quickToolsHeightPx.toFloat()
                if (maxCollapse <= 0f) return Offset.Zero
                val dy = available.y
                // Scrolling up past top of lazy list (dy > 0): expand Quick Tools smoothly back into view
                if (dy > 0f && quickToolsOffsetPx < 0f) {
                    val newOffset = (quickToolsOffsetPx + dy).coerceIn(-maxCollapse, 0f)
                    val consumedY = newOffset - quickToolsOffsetPx
                    quickToolsOffsetPx = newOffset
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }
        }
    }

    // Keep filter synced when user swipes HorizontalPager and clear selection, without snapping Quick Tools open when switching to Starred
    LaunchedEffect(pagerState.currentPage, documents.size) {
        val currentTab = homeTabs.getOrElse(pagerState.currentPage) { "Recent" }
        if (filter != currentTab) {
            filter = currentTab
            selectedIds = emptySet()
        }
        if (documents.isEmpty()) {
            quickToolsOffsetPx = 0f
        }
    }

    // Modal pickers encapsulated inside HomeScreen
    var activePicker by remember { mutableStateOf<String?>(null) }
    var pendingRemoveDocs by remember { mutableStateOf<List<PdfDocument>?>(null) }
    val toolboxHostState = rememberToolboxSheetHostState()

    val visible = remember(documents, filter) {
        when (filter) {
            "Starred" -> documents.filter { it.isFavorite }.sortedByDescending { maxOf(it.lastOpenedAt ?: 0L, it.modifiedAt) }
            else -> documents.sortedByDescending { maxOf(it.lastOpenedAt ?: 0L, it.modifiedAt) }
        }
    }

    val reducedMotion = LocalReducedMotion.current
    val pagerBackEnabled = pagerState.currentPage > 0 && !isSelectMode
    val pagerScrollSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    if (reducedMotion) {
        BackHandler(enabled = pagerBackEnabled) {
            coroutineScope.launch {
                pagerState.scrollToPage(0)
            }
        }
    } else {
        PredictiveBackHandler(enabled = pagerBackEnabled) { progressFlow ->
            val startPage = pagerState.currentPage
            try {
                progressFlow.collect { event ->
                    val targetOffset = -(event.progress.coerceIn(0f, 1f) * 0.5f)
                    pagerState.scrollToPage(startPage, targetOffset)
                }
                pagerState.animateScrollToPage(0, animationSpec = pagerScrollSpec)
            } catch (_: CancellationException) {
                pagerState.animateScrollToPage(startPage, animationSpec = pagerScrollSpec)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .statusBarsPadding()
            .nestedScroll(quickToolsNestedScroll),
    ) {
        HomeTopBar(
            isSelectMode = isSelectMode,
            selectedIds = selectedIds,
            documents = documents,
            visible = visible,
            isScrolledProvider = { isTopBarScrolled.value },
            onClearSelection = { selectedIds = emptySet() },
            onSelectAll = {
                selectedIds = if (selectedIds.size == visible.size) {
                    emptySet()
                } else {
                    visible.map { it.id }.toSet()
                }
            },
            onMergeSelected = { selectedDocs ->
                if (selectedDocs.size >= 2) {
                    if (vm != null) toolboxHostState.openMerge(selectedDocs) else onMergeDocuments?.invoke(selectedDocs)
                    selectedIds = emptySet()
                }
            },
            onShareSelected = { selectedDocs ->
                if (selectedDocs.isEmpty()) return@HomeTopBar
                shareMultiplePdfs(context, selectedDocs)
                selectedIds = emptySet()
            },
            onDeleteSelected = { selectedDocs ->
                if (selectedDocs.isNotEmpty()) {
                    pendingRemoveDocs = selectedDocs
                }
            },
            onSearchClick = onSearchClick,
            onProfileClick = onProfileClick,
        )

        CollapsibleQuickToolsHeader(
            offsetPxProvider = { quickToolsOffsetPx },
            onHeightMeasured = { measuredHeight ->
                if (quickToolsHeightPx != measuredHeight) {
                    quickToolsHeightPx = measuredHeight
                }
            },
            onQuickToolClick = { key ->
                if (key != "scan") {
                    vm?.prefsStore?.recordToolUsed(key)
                }
                when (key) {
                    "scan" -> onTool("scan")
                    "merge", "compress", "sign" -> {
                        activePicker = key
                    }
                    else -> onTool(key)
                }
            },
        )

        DocumentPanel {
            val viewModeFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
            HomeFilterAndViewBar(
                tabItems = homeTabItems,
                selectedTab = filter,
                pagerState = pagerState,
                onSelectTab = { targetTab -> filter = targetTab },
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
                key = { page -> homeTabs[page] },
            ) { pageIndex ->
                val currentFilter = homeTabs[pageIndex]
                val tabDocs = remember(documents, currentFilter) {
                    when (currentFilter) {
                        "Starred" -> documents.filter { it.isFavorite }.sortedByDescending { maxOf(it.lastOpenedAt ?: 0L, it.modifiedAt) }
                        else -> documents.sortedByDescending { maxOf(it.lastOpenedAt ?: 0L, it.modifiedAt) }
                    }
                }
                AnimatedContent(
                    targetState = isGridView,
                    transitionSpec = {
                        fadeIn(animationSpec = viewModeFadeSpec) togetherWith
                            fadeOut(animationSpec = viewModeFadeSpec)
                    },
                    label = "home_view_mode_transition",
                ) { gridMode ->
                    if (recompositionObserver != null) {
                        SideEffect { recompositionObserver.onDocumentListCompose() }
                    }
                    val gridState = rememberLazyGridState()
                    LazyVerticalGrid(
                        state = gridState,
                        columns = if (gridMode) DocumentGridDefaults.Columns else GridCells.Fixed(1),
                        modifier = Modifier
                            .fillMaxSize()
                            .alwaysVerticalStretchOverscroll {
                                gridState.canScrollForward || gridState.canScrollBackward || quickToolsOffsetPx < 0f
                            }
                            .testTag("home_document_list_$currentFilter"),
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
                                EmptyDocuments(
                                    title = if (currentFilter == "Starred") "No starred documents" else "No documents yet",
                                    onOpenPdf = if (currentFilter == "Starred") null else onOpenPdf,
                                    onScanDocument = if (currentFilter == "Starred") null else onScanDocument,
                                )
                            }
                        } else if (gridMode) {
                            itemsIndexed(tabDocs, key = { _, doc -> doc.id }) { _, doc ->
                                val isSelected = doc.id in selectedIds
                                DocumentGridCard(
                                    doc = doc,
                                    isSelectMode = isSelectMode,
                                    isSelected = isSelected,
                                    modifier = Modifier
                                        .animateItem(
                                            fadeInSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                            placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                            fadeOutSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                        ),
                                    onOpen = {
                                        if (isSelectMode) {
                                            selectedIds = if (isSelected) selectedIds - doc.id else selectedIds + doc.id
                                        } else {
                                            onOpenDocument(doc)
                                        }
                                    },
                                    onLongPress = {
                                        selectedIds = selectedIds + doc.id
                                    },
                                    onToggleSelect = {
                                        selectedIds = if (isSelected) selectedIds - doc.id else selectedIds + doc.id
                                    },
                                    onToggleFavorite = { onToggleFavorite(doc) },
                                    onRename = if (vm != null) {
                                        { renameTarget = doc }
                                    } else {
                                        null
                                    },
                                    onExportAs = if (vm != null) {
                                        { toolboxHostState.openConvert(doc) }
                                    } else {
                                        null
                                    },
                                    onCompress = if (vm != null) {
                                        { toolboxHostState.openCompress(doc) }
                                    } else {
                                        null
                                    },
                                    onProtect = if (vm != null) {
                                        { toolboxHostState.openProtect(doc) }
                                    } else {
                                        null
                                    },
                                    onDuplicate = { onDuplicate(doc) },
                                    onDelete = { pendingRemoveDocs = listOf(doc) },
                                    onShare = { shareFile(context, doc.file, "Share ${doc.name}") },
                                )
                            }
                        } else {
                            items(tabDocs, key = { it.id }) { doc ->
                                val isSelected = doc.id in selectedIds
                                DocumentRow(
                                    showDivider = true,
                                    doc = doc,
                                    isSelectMode = isSelectMode,
                                    isSelected = isSelected,
                                    onToggleSelect = {
                                        selectedIds = if (isSelected) selectedIds - doc.id else selectedIds + doc.id
                                    },
                                    onLongPressSelect = {
                                        selectedIds = selectedIds + doc.id
                                    },
                                    onOpen = { onOpenDocument(doc) },
                                    onToggleFavorite = { onToggleFavorite(doc) },
                                    onRename = if (vm != null) {
                                        { renameTarget = doc }
                                    } else {
                                        null
                                    },
                                    onExportAs = if (vm != null) {
                                        { toolboxHostState.openConvert(doc) }
                                    } else {
                                        null
                                    },
                                    onCompress = if (vm != null) {
                                        { toolboxHostState.openCompress(doc) }
                                    } else {
                                        null
                                    },
                                    onProtect = if (vm != null) {
                                        { toolboxHostState.openProtect(doc) }
                                    } else {
                                        null
                                    },
                                    onDuplicate = { onDuplicate(doc) },
                                    onDelete = { pendingRemoveDocs = listOf(doc) },
                                    onShare = { shareFile(context, doc.file, "Share ${doc.name}") },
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

    // Step 1: Modal pickers handled via shared ToolDocumentPickerHost
    ToolDocumentPickerHost(
        activeToolKey = activePicker,
        onDismiss = { activePicker = null },
        toolboxHostState = toolboxHostState,
        vm = vm,
        documents = documents,
        onOpenDocumentWithMode = onOpenDocumentWithMode,
        onMergeDocuments = onMergeDocuments,
        onCompressDocument = onCompressDocument,
    )

    // Step 2: Dedicated Configuration Sheets
    ToolboxSheetHost(
        state = toolboxHostState,
        vm = vm,
        documents = documents,
        onOpenDocument = onOpenDocument,
        onOpenDocumentWithMode = onOpenDocumentWithMode,
    )

    val renDoc = renameTarget
    if (renDoc != null && vm != null) {
        RenameDocumentDialog(
            document = renDoc,
            onConfirm = { newName -> vm.renameDocument(renDoc, newName) },
            onDismiss = { renameTarget = null },
        )
    }

    val removeDocs = pendingRemoveDocs
    if (!removeDocs.isNullOrEmpty()) {
        val totalBytes = removeDocs.sumOf { it.sizeBytes }
        MattarAlertDialog(
            onDismissRequest = { pendingRemoveDocs = null },
            paneTitle = if (removeDocs.size == 1) "Remove document" else "Remove ${removeDocs.size} documents",
            title = {
                Text(
                    text = if (removeDocs.size == 1) "Remove document?" else "Remove ${removeDocs.size} documents?",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = if (removeDocs.size == 1) {
                        "\"${removeDocs.first().name}\" (${formatBytes(totalBytes)}) will be removed from your library. This cannot be undone."
                    } else {
                        "${removeDocs.size} selected documents (${formatBytes(totalBytes)}) will be removed from your library. This cannot be undone."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                MattarDestructiveDialogButton(
                    label = "Remove",
                    onClick = {
                        val targets = removeDocs
                        pendingRemoveDocs = null
                        selectedIds = emptySet()
                        if (vm != null) {
                            if (targets.size == 1) vm.permanentlyDeleteDocument(targets.first()) else vm.permanentlyDeleteBatch(targets)
                        } else {
                            targets.forEach(onDelete)
                        }
                    },
                    modifier = Modifier.testTag("home_confirm_remove_documents_button"),
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveDocs = null }) {
                    Text("Cancel", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
        )
    }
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
    onDeleteSelected: (List<PdfDocument>) -> Unit,
    onSearchClick: (() -> Unit)?,
    onProfileClick: (() -> Unit)?,
) {
    val recompositionObserver = LocalHomeRecompositionObserver.current
    if (isSelectMode) {
        val selectedDocs = documents.filter { it.id in selectedIds }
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
            onDeleteSelected = { onDeleteSelected(selectedDocs) },
        )
    } else {
        val isScrolled = isScrolledProvider()
        if (recompositionObserver != null) {
            SideEffect { recompositionObserver.onTopBarCompose(isScrolled = isScrolled) }
        }
        MattarTopAppBar(
            title = "Hi there",
            isScrolled = isScrolled,
            onSearchClick = onSearchClick,
            onProfileClick = onProfileClick,
        )
    }
}

@Composable
private fun CollapsibleQuickToolsHeader(
    offsetPxProvider: () -> Float,
    onHeightMeasured: (Int) -> Unit,
    onQuickToolClick: (String) -> Unit,
) {
    val recompositionObserver = LocalHomeRecompositionObserver.current
    if (recompositionObserver != null) {
        SideEffect { recompositionObserver.onQuickToolsHeaderCompose() }
    }
    // Collapsible 2-row x 2-column Quick Tools block (4 top tools so documents appear immediately above the fold)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_quick_tools_header")
            .clipToBounds()
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val fullHeight = placeable.height
                onHeightMeasured(fullHeight)
                val clampedOffset = offsetPxProvider().roundToInt().coerceIn(-fullHeight, 0)
                val visibleHeight = (fullHeight + clampedOffset).coerceIn(0, fullHeight)
                layout(placeable.width, visibleHeight) {
                    placeable.placeRelative(0, clampedOffset)
                }
            }
            .onSizeChanged { size ->
                if (size.height > 0 && offsetPxProvider() == 0f) {
                    onHeightMeasured(size.height)
                }
            },
    ) {
        Spacer(Modifier.height(4.dp))
        SectionHeader("Quick tools")
        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val quickTools = remember {
                listOf(
                    Triple(MaterialSymbols.DocumentScanner, "Scan", "scan"),
                    Triple(MaterialSymbols.CallMerge, "Merge", "merge"),
                    Triple(MaterialSymbols.InkPen, "Sign", "sign"),
                    Triple(MaterialSymbols.Compress, "Compress", "compress"),
                )
            }

            quickTools.chunked(2).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    row.forEach { (icon, label, key) ->
                        ActionTile(
                            icon = icon,
                            label = label,
                            modifier = Modifier.weight(1f),
                            onClick = { onQuickToolClick(key) },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun HomeFilterAndViewBar(
    tabItems: List<Pair<String, String>>,
    selectedTab: String,
    pagerState: PagerState,
    onSelectTab: (String) -> Unit,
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
