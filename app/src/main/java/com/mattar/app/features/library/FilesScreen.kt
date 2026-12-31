package com.mattar.app.features.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.designsystem.components.ContextualTopBar
import com.mattar.app.designsystem.components.DocumentBrowseTabBar
import com.mattar.app.designsystem.components.DocumentGridCard
import com.mattar.app.designsystem.components.DocumentGridCardSkeleton
import com.mattar.app.designsystem.components.DocumentGridDefaults
import com.mattar.app.designsystem.components.DocumentOpenFab
import com.mattar.app.designsystem.components.DocumentPanel
import com.mattar.app.designsystem.components.DocumentPickerDialog
import com.mattar.app.designsystem.components.DocumentRow
import com.mattar.app.designsystem.components.DocumentRowSkeleton
import com.mattar.app.designsystem.components.DocumentSortViewBar
import com.mattar.app.designsystem.components.EmptyDocuments
import com.mattar.app.designsystem.components.MattarTopAppBar
import com.mattar.app.designsystem.components.RemoveDocumentsDialog
import com.mattar.app.designsystem.components.RenameDocumentDialog
import com.mattar.app.designsystem.components.TrackDocumentGridScrollElevation
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.components.rememberDocumentPagerScrollElevationState
import com.mattar.app.designsystem.components.rememberDocumentSelectionState
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.shareFile
import com.mattar.app.features.shareMultiplePdfs
import com.mattar.app.features.tools.ToolboxSheetHost
import com.mattar.app.features.tools.rememberToolboxSheetHostState
import com.mattar.app.model.DocumentSortField
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.buildDocumentBrowseTabs
import com.mattar.app.model.filterAndSortDocuments

@Composable
fun FilesScreen(
    documents: List<PdfDocument>,
    onOpenDocument: (PdfDocument) -> Unit,
    onToggleFavorite: (PdfDocument) -> Unit,
    onDuplicate: (PdfDocument) -> Unit,
    onDelete: (PdfDocument) -> Unit,
    modifier: Modifier = Modifier,
    vm: AppViewModel? = null,
    onPermanentlyDelete: (PdfDocument) -> Unit = { vm?.permanentlyDeleteDocument(it) ?: onDelete(it) },
    onPermanentlyDeleteBatch: (List<PdfDocument>) -> Unit = { docs ->
        if (vm != null) vm.permanentlyDeleteBatch(docs) else docs.forEach(onDelete)
    },
    initialTabKey: String? = null,
    onConsumedInitialTab: () -> Unit = {},
    onSearchClick: (() -> Unit)? = null,
    onProfileClick: (() -> Unit)? = null,
    isLoading: Boolean = false,
    onOpenPdf: (() -> Unit)? = null,
    onScanDocument: (() -> Unit)? = null,
    onRegisterFabAction: (((() -> Unit)?) -> Unit)? = null,
) {
    val context = LocalContext.current
    var filter by rememberSaveable(initialTabKey) { mutableStateOf(initialTabKey ?: "All") }
    var localGrid by remember { mutableStateOf(false) }
    val grid = if (vm != null) {
        val state by vm.prefsStore.filesGridView.collectAsStateWithLifecycle()
        state
    } else {
        localGrid
    }

    fun setGridMode(isGrid: Boolean) {
        if (vm != null) {
            vm.prefsStore.setFilesGridView(isGrid)
        } else {
            localGrid = isGrid
        }
    }
    var localSortField by remember { mutableStateOf(DocumentSortField.DATE) }
    var localSortAscending by remember { mutableStateOf(DocumentSortField.DATE.defaultAscending) }
    val sortField = if (vm != null) {
        val state by vm.prefsStore.filesSortField.collectAsStateWithLifecycle()
        state
    } else {
        localSortField
    }
    val sortAscending = if (vm != null) {
        val state by vm.prefsStore.filesSortAscending.collectAsStateWithLifecycle()
        state
    } else {
        localSortAscending
    }

    fun updateSortOrder(field: DocumentSortField, ascending: Boolean) {
        if (vm != null) {
            vm.prefsStore.setFilesSortOrder(field, ascending)
        } else {
            localSortField = field
            localSortAscending = ascending
        }
    }

    val tabItems = remember(documents) {
        buildDocumentBrowseTabs(documents)
    }

    val deviceFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty() && vm != null) {
            val writableByUri = uris.associateWith { uri ->
                com.mattar.app.MainActivity.takePersistableUriPermissionAndCheckWritable(context, uri)
            }
            vm.importExternalUris(uris = uris, writableByUri = writableByUri) { importedDocs ->
                if (importedDocs.size == 1) {
                    onOpenDocument(importedDocs.first())
                }
            }
        }
    }

    val initialPageIndex = remember(initialTabKey, tabItems) {
        if (initialTabKey != null) {
            tabItems.indexOfFirst { it.first == initialTabKey }.coerceAtLeast(0)
        } else {
            0
        }
    }
    val pagerState = rememberPagerState(initialPage = initialPageIndex, pageCount = { tabItems.size })

    LaunchedEffect(initialTabKey, tabItems) {
        if (initialTabKey != null) {
            filter = initialTabKey
            val targetIdx = tabItems.indexOfFirst { it.first == initialTabKey }
            if (targetIdx >= 0 && pagerState.currentPage != targetIdx) {
                pagerState.scrollToPage(targetIdx)
            }
            onConsumedInitialTab()
        }
    }
    val scrollElevationState = rememberDocumentPagerScrollElevationState(pagerState)

    // Multi-select batch mode
    val selectionState = rememberDocumentSelectionState()
    val isSelectMode = selectionState.isSelectMode

    // Sync filter when user swipes HorizontalPager, and clear selection on tab switch
    LaunchedEffect(pagerState.currentPage, tabItems) {
        val currentKey = tabItems.getOrNull(pagerState.currentPage)?.first ?: "All"
        if (filter != currentKey) {
            filter = currentKey
            selectionState.clear()
        }
    }

    // Sync HorizontalPager when filter changes externally
    val filesPagerScrollSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val filesFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(filter, tabItems) {
        val targetIndex = tabItems.indexOfFirst { it.first == filter }
        if (targetIndex >= 0 && targetIndex != pagerState.currentPage && !pagerState.isScrollInProgress) {
            pagerState.animateScrollToPage(
                page = targetIndex,
                animationSpec = filesPagerScrollSpec,
            )
            if (pagerState.currentPageOffsetFraction != 0f) {
                pagerState.scrollToPage(targetIndex)
            }
        }
    }

    // Dialog / Sheet states
    var showFullFilePicker by remember { mutableStateOf(false) }
    val toolboxHostState = rememberToolboxSheetHostState()
    var renameTarget by remember { mutableStateOf<PdfDocument?>(null) }
    var pendingRemoveDocs by remember { mutableStateOf<List<PdfDocument>?>(null) }

    val shouldShowFab = !isSelectMode
    val launchImport = remember(deviceFilePickerLauncher) {
        {
            runCatching {
                deviceFilePickerLauncher.launch(arrayOf("application/pdf"))
            }.onFailure {
                showFullFilePicker = true
            }
            Unit
        }
    }
    LaunchedEffect(shouldShowFab, launchImport, onRegisterFabAction) {
        onRegisterFabAction?.invoke(if (shouldShowFab) launchImport else null)
    }
    DisposableEffect(onRegisterFabAction) {
        onDispose {
            onRegisterFabAction?.invoke(null)
        }
    }
    val docsByTab = remember(documents, tabItems, sortField, sortAscending) {
        tabItems.associate { (tabKey, _) ->
            tabKey to filterAndSortDocuments(documents, tabKey, sortField, sortAscending)
        }
    }
    val visible = docsByTab[filter].orEmpty()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            if (isSelectMode) {
                val selectedDocs = remember(documents, selectionState.selectedIds) {
                    selectionState.selectedDocuments(documents)
                }
                ContextualTopBar(
                    selectedCount = selectionState.selectedCount,
                    totalCount = visible.size,
                    onClearSelection = selectionState::clear,
                    onSelectAll = { selectionState.toggleAll(visible.map { it.id }) },
                    onMergeSelected = {
                        if (selectedDocs.size >= 2) {
                            toolboxHostState.openMerge(selectedDocs)
                            selectionState.clear()
                        }
                    },
                    onShareSelected = {
                        if (selectedDocs.isEmpty()) return@ContextualTopBar
                        shareMultiplePdfs(context, selectedDocs)
                        selectionState.clear()
                    },
                    onDeleteSelected = {
                        if (selectedDocs.isNotEmpty()) {
                            pendingRemoveDocs = selectedDocs
                        }
                    },
                )
            } else {
                MattarTopAppBar(
                    title = "Files",
                    isScrolled = scrollElevationState.isCurrentPageScrolled,
                    onSearchClick = onSearchClick,
                    onProfileClick = onProfileClick,
                )
            }

            DocumentPanel {
                Spacer(Modifier.height(4.dp))
                DocumentBrowseTabBar(
                    tabItems = tabItems,
                    selectedTabKey = filter,
                    pagerState = pagerState,
                    tabTestTagPrefix = "files_tab",
                    onSelectTab = { filter = it },
                )

                // Sorting (Left) & M3 Grouped View Toggle (Right)
                Spacer(Modifier.height(8.dp))
                DocumentSortViewBar(
                    sortField = sortField,
                    sortAscending = sortAscending,
                    isGridView = grid,
                    onSortOrderChange = ::updateSortOrder,
                    onToggleGridView = { setGridMode(it) },
                    listButtonTestTag = "files_view_list_button",
                    gridButtonTestTag = "files_view_grid_button",
                    arrowRotationLabel = "sort_arrow_rotation",
                    showViewToggle = true,
                )
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                // Slideable HorizontalPager across All and detected source folders
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalAlignment = Alignment.Top,
                    key = { page -> tabItems[page].first },
                ) { pageIndex ->
                    val pageTabKey = tabItems[pageIndex].first
                    val pageDocs = docsByTab[pageTabKey].orEmpty()
                    AnimatedContent(
                        targetState = grid,
                        transitionSpec = {
                            fadeIn(animationSpec = filesFadeSpec) togetherWith
                                fadeOut(animationSpec = filesFadeSpec)
                        },
                        label = "files_view_mode_transition",
                    ) { isGrid ->
                        val gridState = rememberLazyGridState()
                        TrackDocumentGridScrollElevation(
                            pageIndex = pageIndex,
                            gridState = gridState,
                            scrollElevationState = scrollElevationState,
                        )
                        LazyVerticalGrid(
                            state = gridState,
                            columns = if (isGrid) DocumentGridDefaults.Columns else GridCells.Fixed(1),
                            modifier = Modifier
                                .fillMaxSize()
                                .alwaysVerticalStretchOverscroll {
                                    gridState.canScrollForward || gridState.canScrollBackward
                                },
                            contentPadding = if (isGrid) {
                                DocumentGridDefaults.contentPadding(bottom = 112.dp)
                            } else {
                                PaddingValues(bottom = 112.dp)
                            },
                            horizontalArrangement = Arrangement.spacedBy(if (isGrid) DocumentGridDefaults.HorizontalSpacing else 0.dp),
                            verticalArrangement = Arrangement.spacedBy(if (isGrid) DocumentGridDefaults.VerticalSpacing else 4.dp),
                        ) {
                            if (isLoading && pageDocs.isEmpty()) {
                                if (isGrid) {
                                    items(6) { idx ->
                                        DocumentGridCardSkeleton(
                                            modifier = Modifier.testTag("files_grid_skeleton_$idx"),
                                        )
                                    }
                                } else {
                                    items(6) { idx ->
                                        DocumentRowSkeleton(
                                            modifier = Modifier.testTag("files_row_skeleton_$idx"),
                                        )
                                    }
                                }
                            } else if (pageDocs.isEmpty()) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    EmptyDocuments(
                                        title = if (pageTabKey != "All") {
                                            "No matching PDFs"
                                        } else {
                                            "No PDFs in library"
                                        },
                                        onOpenPdf = if (pageTabKey == "All") onOpenPdf else null,
                                        onScanDocument = if (pageTabKey == "All") onScanDocument else null,
                                    )
                                }
                            } else if (isGrid) {
                                items(pageDocs, key = { it.id }) { doc ->
                                    val isSel = selectionState.isSelected(doc.id)
                                    DocumentGridCard(
                                        doc = doc,
                                        isSelectMode = isSelectMode,
                                        isSelected = isSel,
                                        modifier = Modifier
                                            .animateItem(
                                                fadeInSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                                placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                                fadeOutSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                            ),
                                        onOpen = {
                                            if (isSelectMode) {
                                                selectionState.toggle(doc.id)
                                            } else {
                                                onOpenDocument(doc)
                                            }
                                        },
                                        onLongPress = { selectionState.select(doc.id) },
                                        onToggleSelect = { selectionState.toggle(doc.id) },
                                        onToggleFavorite = { onToggleFavorite(doc) },
                                        onRename = { renameTarget = doc },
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
                                items(pageDocs, key = { it.id }) { doc ->
                                    val isSel = selectionState.isSelected(doc.id)
                                    DocumentRow(
                                        showDivider = true,
                                        doc = doc,
                                        onOpen = { onOpenDocument(doc) },
                                        onToggleFavorite = { onToggleFavorite(doc) },
                                        onDuplicate = { onDuplicate(doc) },
                                        onDelete = { pendingRemoveDocs = listOf(doc) },
                                        onRename = { renameTarget = doc },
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
                                        isSelectMode = isSelectMode,
                                        isSelected = isSel,
                                        onToggleSelect = { selectionState.toggle(doc.id) },
                                        onLongPressSelect = { selectionState.select(doc.id) },
                                        onShare = { shareFile(context, doc.file, "Share ${doc.name}") },
                                        modifier = Modifier
                                            .animateItem(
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

        // Material 3 standard 56dp Open PDF Floating Action Button (delegated to root Scaffold when hosted in AppNavigation)
        if (onRegisterFabAction == null && shouldShowFab) {
            FilesImportFab(
                onClick = launchImport,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp),
            )
        }
    }

    // Fallback file picker dialog if needed
    if (showFullFilePicker) {
        DocumentPickerDialog(
            documents = documents,
            title = "Select file",
            multiSelect = false,
            onDismiss = { showFullFilePicker = false },
            onImportExternalUris = if (vm != null) {
                { uris, cb -> vm.importExternalUris(uris = uris, onImported = cb) }
            } else {
                null
            },
            onConfirm = { picked ->
                showFullFilePicker = false
                picked.firstOrNull()?.let { onOpenDocument(it) }
            },
        )
    }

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
        RemoveDocumentsDialog(
            documents = removeDocs,
            onConfirm = {
                val targets = removeDocs
                pendingRemoveDocs = null
                selectionState.clear()
                if (targets.size == 1) {
                    onPermanentlyDelete(targets.first())
                } else {
                    onPermanentlyDeleteBatch(targets)
                }
            },
            onDismiss = { pendingRemoveDocs = null },
            confirmButtonTestTag = "confirm_remove_documents_button",
        )
    }

    ToolboxSheetHost(
        state = toolboxHostState,
        vm = vm,
        documents = documents,
        onOpenDocument = onOpenDocument,
    )
}

@Composable
internal fun FilesImportFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DocumentOpenFab(
        onClick = onClick,
        modifier = modifier,
        testTag = "files_add_fab",
    )
}
