package com.mattar.app.features.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
import com.mattar.app.data.DocumentStore
import com.mattar.app.designsystem.components.AccessibleIconAction
import com.mattar.app.designsystem.components.BrowseDocumentActionDialogs
import com.mattar.app.designsystem.components.ContextualTopBar
import com.mattar.app.designsystem.components.DocumentBrowseTabBar
import com.mattar.app.designsystem.components.DocumentGridCard
import com.mattar.app.designsystem.components.DocumentGridCardSkeleton
import com.mattar.app.designsystem.components.DocumentGridDefaults
import com.mattar.app.designsystem.components.DocumentOpenFab
import com.mattar.app.designsystem.components.DocumentPagerBackHandler
import com.mattar.app.designsystem.components.DocumentPagerScrollElevationState
import com.mattar.app.designsystem.components.DocumentPanel
import com.mattar.app.designsystem.components.DocumentPickerDialog
import com.mattar.app.designsystem.components.DocumentRow
import com.mattar.app.designsystem.components.DocumentRowActions
import com.mattar.app.designsystem.components.DocumentRowSkeleton
import com.mattar.app.designsystem.components.DocumentSortViewBar
import com.mattar.app.designsystem.components.EmptyDocuments
import com.mattar.app.designsystem.components.ManageFoldersSheet
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarDestructiveDialogButton
import com.mattar.app.designsystem.components.MattarTopAppBar
import com.mattar.app.designsystem.components.TrackDocumentGridScrollElevation
import com.mattar.app.designsystem.components.TrackDocumentListScrollElevation
import com.mattar.app.designsystem.components.alwaysVerticalStretchOverscroll
import com.mattar.app.designsystem.components.rememberDocumentBrowsePagerState
import com.mattar.app.designsystem.components.rememberDocumentPagerScrollElevationState
import com.mattar.app.designsystem.components.rememberDocumentSelectionState
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.shareFile
import com.mattar.app.features.shareMultiplePdfs
import com.mattar.app.features.tools.ToolboxSheetHost
import com.mattar.app.features.tools.ToolboxSheetHostState
import com.mattar.app.features.tools.rememberToolboxSheetHostState
import com.mattar.app.model.DocumentBrowseTabKey
import com.mattar.app.model.DocumentSortField
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.buildDocumentBrowseTabs
import com.mattar.app.model.filterAndSortDocuments
import com.mattar.app.model.formatBytes
import kotlinx.coroutines.delay
import java.util.Calendar
import kotlin.math.ceil
import androidx.compose.foundation.lazy.items as lazyColumnItems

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
    initialTabKey: DocumentBrowseTabKey? = null,
    onConsumedInitialTab: () -> Unit = {},
    onSearchClick: (() -> Unit)? = null,
    onProfileClick: (() -> Unit)? = null,
    isLoading: Boolean = false,
    onOpenPdf: (() -> Unit)? = null,
    onScanDocument: (() -> Unit)? = null,
    onRegisterFabAction: (((() -> Unit)?) -> Unit)? = null,
    toolboxHostState: ToolboxSheetHostState? = null,
) {
    val context = LocalContext.current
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

    val trashedDocuments = if (vm != null) {
        val state by vm.trashedDocuments.collectAsStateWithLifecycle()
        state
    } else {
        emptyList()
    }
    val customFolders = if (vm != null) {
        val state by vm.customFolders.collectAsStateWithLifecycle()
        state
    } else {
        emptyList()
    }

    val tabItems = remember(documents, customFolders) {
        buildDocumentBrowseTabs(
            documents = documents,
            customFolders = customFolders,
            includeTrash = true,
        )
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

    // Multi-select batch mode
    val selectionState = rememberDocumentSelectionState()
    val isSelectMode = selectionState.isSelectMode

    val browsePagerState = rememberDocumentBrowsePagerState(
        tabItems = tabItems,
        initialTabKey = initialTabKey,
        onConsumedInitialTab = onConsumedInitialTab,
        onSelectionClearedOnTabChange = selectionState::clear,
    )
    val filter = browsePagerState.selectedTabKey
    val pagerState = browsePagerState.pagerState
    val scrollElevationState = rememberDocumentPagerScrollElevationState(pagerState)
    val gridStatesByTab = remember { mutableMapOf<String, LazyGridState>() }
    val trashListState = rememberLazyListState()

    LaunchedEffect(tabItems) {
        val liveTabKeys = tabItems.mapTo(mutableSetOf()) { it.first.toStorageKey() }
        gridStatesByTab.keys.retainAll(liveTabKeys)
        scrollElevationState.prunePages(tabItems.size)
    }

    DocumentPagerBackHandler(
        pagerState = pagerState,
        isSelectMode = isSelectMode,
    )

    val reducedMotion = LocalReducedMotion.current
    val filesFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

    // Dialog / Sheet states
    var showFullFilePicker by remember { mutableStateOf(false) }
    val resolvedToolboxHostState = toolboxHostState ?: rememberToolboxSheetHostState()
    var renameTarget by remember { mutableStateOf<PdfDocument?>(null) }
    var moveToFolderTargets by remember { mutableStateOf<List<PdfDocument>?>(null) }
    var showManageFolders by remember { mutableStateOf(false) }
    var showEmptyTrashConfirm by remember { mutableStateOf(false) }
    var pendingDeleteForeverDocs by remember { mutableStateOf<List<PdfDocument>>(emptyList()) }
    val documentRowActions = remember(
        onOpenDocument,
        onToggleFavorite,
        onDuplicate,
        onDelete,
        context,
        vm,
        resolvedToolboxHostState,
    ) {
        DocumentRowActions(
            onOpen = onOpenDocument,
            onToggleFavorite = onToggleFavorite,
            onDuplicate = onDuplicate,
            onDelete = { doc ->
                if (vm != null) {
                    vm.moveToTrash(doc)
                } else {
                    onDelete(doc)
                }
            },
            onShare = { doc -> shareFile(context, doc.file, "Share ${doc.name}") },
            onRename = { doc -> renameTarget = doc },
            onMoveToFolder = if (vm != null) {
                { doc -> moveToFolderTargets = listOf(doc) }
            } else {
                null
            },
            onExportAs = if (vm != null) {
                { doc -> resolvedToolboxHostState.openConvert(doc) }
            } else {
                null
            },
            onCompress = if (vm != null) {
                { doc -> resolvedToolboxHostState.openCompress(doc) }
            } else {
                null
            },
            onProtect = if (vm != null) {
                { doc -> resolvedToolboxHostState.openProtect(doc) }
            } else {
                null
            },
        )
    }

    val isTrashTab = filter == DocumentBrowseTabKey.Trash
    val visibleSelectableDocs = remember(isTrashTab, trashedDocuments, documents, filter, sortField, sortAscending) {
        if (isTrashTab) {
            trashedDocuments
        } else {
            filterAndSortDocuments(documents, filter, sortField, sortAscending)
        }
    }
    val liveVisibleIds = remember(visibleSelectableDocs) {
        visibleSelectableDocs.mapTo(mutableSetOf()) { it.id }
    }
    LaunchedEffect(liveVisibleIds) {
        selectionState.retainOnly(liveVisibleIds)
    }
    val shouldShowFab = !isSelectMode && !isTrashTab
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
                if (isTrashTab) {
                    val selectedTrashedDocs = remember(trashedDocuments, selectionState.selectedIds) {
                        selectionState.selectedDocuments(trashedDocuments)
                    }
                    ContextualTopBar(
                        selectedCount = selectionState.selectedCount,
                        onClearSelection = selectionState::clear,
                    ) {
                        IconButton(
                            onClick = { selectionState.toggleAll(trashedDocuments.map { it.id }) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("trash_select_all_button"),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.SelectAll,
                                contentDescription = stringResource(
                                    if (selectionState.selectedCount == trashedDocuments.size && trashedDocuments.isNotEmpty()) {
                                        R.string.chrome_deselect_all_documents_cd
                                    } else {
                                        R.string.chrome_select_all_documents_cd
                                    },
                                ),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        IconButton(
                            onClick = {
                                if (selectedTrashedDocs.isNotEmpty()) {
                                    selectionState.clear()
                                    if (vm != null) {
                                        if (selectedTrashedDocs.size == 1) {
                                            vm.restoreFromTrash(selectedTrashedDocs.first())
                                        } else {
                                            vm.restoreFromTrashBatch(selectedTrashedDocs)
                                        }
                                    }
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("trash_restore_selected_button"),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Undo,
                                contentDescription = stringResource(R.string.trash_restore_selected_cd),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        IconButton(
                            onClick = {
                                if (selectedTrashedDocs.isNotEmpty()) {
                                    pendingDeleteForeverDocs = selectedTrashedDocs
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("trash_delete_forever_selected_button"),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Delete,
                                contentDescription = stringResource(R.string.trash_delete_forever_selected_cd),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                } else {
                    val visible = visibleSelectableDocs
                    val selectedDocs = remember(visible, selectionState.selectedIds) {
                        selectionState.selectedDocuments(visible)
                    }
                    ContextualTopBar(
                        selectedCount = selectionState.selectedCount,
                        totalCount = visible.size,
                        onClearSelection = selectionState::clear,
                        onSelectAll = { selectionState.toggleAll(visible.map { it.id }) },
                        onMergeSelected = {
                            if (selectedDocs.size >= 2) {
                                resolvedToolboxHostState.openMerge(selectedDocs)
                                selectionState.clear()
                            }
                        },
                        onShareSelected = {
                            if (selectedDocs.isEmpty()) return@ContextualTopBar
                            shareMultiplePdfs(context, selectedDocs)
                            selectionState.clear()
                        },
                        onMoveSelected = if (vm != null) {
                            {
                                if (selectedDocs.isNotEmpty()) {
                                    moveToFolderTargets = selectedDocs
                                }
                            }
                        } else {
                            null
                        },
                        onDeleteSelected = {
                            if (selectedDocs.isNotEmpty()) {
                                selectionState.clear()
                                if (vm != null) {
                                    if (selectedDocs.size == 1) {
                                        vm.moveToTrash(selectedDocs.first())
                                    } else {
                                        vm.moveToTrashBatch(selectedDocs)
                                    }
                                } else {
                                    selectedDocs.forEach(onDelete)
                                }
                            }
                        },
                    )
                }
            } else {
                MattarTopAppBar(
                    title = stringResource(R.string.files_screen_title),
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
                    onSelectTab = { browsePagerState.selectTab(it) },
                    scrollPagerOnTabClick = false,
                    trailingAction = if (vm != null) {
                        {
                            AccessibleIconAction(
                                icon = MaterialSymbols.FolderOpen,
                                contentDescription = stringResource(R.string.folders_manage_title),
                                onClick = { showManageFolders = true },
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(end = 4.dp)
                                    .testTag("files_manage_folders_button"),
                            )
                        }
                    } else {
                        null
                    },
                )

                if (!isTrashTab) {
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
                }

                // Slideable HorizontalPager across All, custom folders, and Trash
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalAlignment = Alignment.Top,
                    key = { page -> tabItems.getOrNull(page)?.first?.toStorageKey() ?: page },
                ) { pageIndex ->
                    val pageTabKey = tabItems.getOrNull(pageIndex)?.first ?: return@HorizontalPager
                    if (pageTabKey == DocumentBrowseTabKey.Trash) {
                        FilesTrashTabContent(
                            trashedDocuments = trashedDocuments,
                            listState = trashListState,
                            pageIndex = pageIndex,
                            scrollElevationState = scrollElevationState,
                            isSelectMode = isSelectMode && isTrashTab,
                            isSelected = selectionState::isSelected,
                            onToggleSelect = selectionState::toggle,
                            onLongPressSelect = selectionState::select,
                            onRestore = { doc -> vm?.restoreFromTrash(doc) },
                            onDeleteForever = { doc -> pendingDeleteForeverDocs = listOf(doc) },
                            onEmptyTrash = { showEmptyTrashConfirm = true },
                        )
                        return@HorizontalPager
                    }
                    val pageStorageKey = pageTabKey.toStorageKey()
                    val gridState = gridStatesByTab.getOrPut(pageStorageKey) { LazyGridState() }
                    val pageDocs = remember(documents, pageTabKey, sortField, sortAscending) {
                        filterAndSortDocuments(documents, pageTabKey, sortField, sortAscending)
                    }
                    TrackDocumentGridScrollElevation(
                        pageIndex = pageIndex,
                        gridState = gridState,
                        scrollElevationState = scrollElevationState,
                    )
                    AnimatedContent(
                        targetState = grid,
                        transitionSpec = {
                            MattarMotion.fadeContentTransform(reducedMotion, filesFadeSpec)
                        },
                        label = "files_view_mode_transition",
                    ) { isGrid ->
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
                                    if (pageTabKey == DocumentBrowseTabKey.All) {
                                        EmptyDocuments(
                                            title = stringResource(R.string.files_empty_all_title),
                                            onOpenPdf = onOpenPdf,
                                            onScanDocument = onScanDocument,
                                        )
                                    } else {
                                        val folderLabel = tabItems.getOrNull(pageIndex)?.second
                                            ?: (pageTabKey as? DocumentBrowseTabKey.Folder)?.name
                                            ?: ""
                                        EmptyDocuments(
                                            title = stringResource(R.string.files_empty_folder_title, folderLabel),
                                            subtitle = stringResource(R.string.files_empty_folder_subtitle),
                                            icon = MaterialSymbols.Folder,
                                            actionLabel = stringResource(R.string.files_empty_back_to_all),
                                            onAction = { browsePagerState.selectTab(DocumentBrowseTabKey.All) },
                                        )
                                    }
                                }
                            } else if (isGrid) {
                                items(pageDocs, key = { it.id }) { doc ->
                                    val isSel = selectionState.isSelected(doc.id)
                                    DocumentGridCard(
                                        doc = doc,
                                        actions = documentRowActions,
                                        isSelectMode = isSelectMode,
                                        isSelected = isSel,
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
                                items(pageDocs, key = { it.id }) { doc ->
                                    val isSel = selectionState.isSelected(doc.id)
                                    DocumentRow(
                                        doc = doc,
                                        actions = documentRowActions,
                                        showDivider = true,
                                        isSelectMode = isSelectMode,
                                        isSelected = isSel,
                                        onToggleSelect = { selectionState.toggle(doc.id) },
                                        onLongPressSelect = { selectionState.select(doc.id) },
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
            title = stringResource(R.string.tools_picker_select_file),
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

    BrowseDocumentActionDialogs(
        documents = documents,
        customFolders = customFolders,
        selectionState = selectionState,
        renameTarget = renameTarget,
        onDismissRename = { renameTarget = null },
        onRenameDocument = vm?.let { viewModel -> { doc, newName -> viewModel.renameDocument(doc, newName) } },
        moveToFolderTargets = moveToFolderTargets,
        onDismissMoveToFolder = { moveToFolderTargets = null },
        onMoveDocumentsToFolder = vm?.let { viewModel ->
            { targets, folderName ->
                if (targets.size == 1) {
                    viewModel.moveDocumentToFolder(targets.first(), folderName)
                } else {
                    viewModel.moveDocumentsToFolder(targets, folderName)
                }
            }
        },
        onCreateFolder = vm?.let { viewModel -> { name -> viewModel.addFolder(name) } },
    )

    if (showManageFolders && vm != null) {
        ManageFoldersSheet(
            allDocuments = documents,
            customFolders = customFolders,
            onAddFolder = { name -> vm.addFolder(name) },
            onRenameFolder = { oldName, newName ->
                val ok = vm.renameFolder(oldName, newName)
                if (ok && filter == DocumentBrowseTabKey.Folder(oldName)) {
                    browsePagerState.selectTab(
                        DocumentBrowseTabKey.Folder(newName.trim()),
                        clearSelection = false,
                    )
                }
                ok
            },
            onDeleteFolder = { name ->
                vm.deleteFolder(name, emitRootSnackbar = false)
                if (filter == DocumentBrowseTabKey.Folder(name)) {
                    browsePagerState.selectTab(DocumentBrowseTabKey.All)
                }
            },
            onUndoDeleteFolder = { vm.undoLastFolderDelete() },
            onDismiss = { showManageFolders = false },
        )
    }

    if (showEmptyTrashConfirm && vm != null) {
        MattarAlertDialog(
            onDismissRequest = { showEmptyTrashConfirm = false },
            paneTitle = stringResource(R.string.trash_empty_confirm_title),
            title = {
                Text(
                    text = stringResource(R.string.trash_empty_confirm_title),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = pluralStringResource(
                        R.plurals.trash_empty_confirm_body,
                        trashedDocuments.size,
                        trashedDocuments.size,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                MattarDestructiveDialogButton(
                    label = stringResource(R.string.trash_empty_button),
                    onClick = {
                        showEmptyTrashConfirm = false
                        vm.emptyTrash()
                    },
                    modifier = Modifier.testTag("confirm_empty_trash_button"),
                )
            },
            dismissButton = {
                TextButton(onClick = { showEmptyTrashConfirm = false }) {
                    Text(stringResource(R.string.common_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
        )
    }

    if (pendingDeleteForeverDocs.isNotEmpty()) {
        val deleteTargets = pendingDeleteForeverDocs
        MattarAlertDialog(
            onDismissRequest = { pendingDeleteForeverDocs = emptyList() },
            paneTitle = stringResource(R.string.trash_delete_forever_title),
            title = {
                Text(
                    text = stringResource(R.string.trash_delete_forever_title),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = if (deleteTargets.size == 1) {
                        stringResource(R.string.trash_delete_forever_body, deleteTargets.first().name)
                    } else {
                        pluralStringResource(
                            R.plurals.trash_delete_forever_batch_body,
                            deleteTargets.size,
                            deleteTargets.size,
                        )
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                MattarDestructiveDialogButton(
                    label = stringResource(R.string.trash_delete_forever),
                    onClick = {
                        pendingDeleteForeverDocs = emptyList()
                        selectionState.clear()
                        if (deleteTargets.size == 1) {
                            onPermanentlyDelete(deleteTargets.first())
                        } else {
                            onPermanentlyDeleteBatch(deleteTargets)
                        }
                    },
                    modifier = Modifier.testTag("confirm_delete_forever_button"),
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteForeverDocs = emptyList() }) {
                    Text(stringResource(R.string.common_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
        )
    }

    if (toolboxHostState == null) {
        ToolboxSheetHost(
            state = resolvedToolboxHostState,
            vm = vm,
            documents = documents,
            onOpenDocument = onOpenDocument,
        )
    }
}

@Composable
private fun FilesTrashTabContent(
    trashedDocuments: List<PdfDocument>,
    listState: LazyListState,
    pageIndex: Int,
    scrollElevationState: DocumentPagerScrollElevationState,
    isSelectMode: Boolean,
    isSelected: (String) -> Boolean,
    onToggleSelect: (String) -> Unit,
    onLongPressSelect: (String) -> Unit,
    onRestore: (PdfDocument) -> Unit,
    onDeleteForever: (PdfDocument) -> Unit,
    onEmptyTrash: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                nowMs = System.currentTimeMillis()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(nowMs) {
        val nextMidnightMs = Calendar.getInstance().apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        delay((nextMidnightMs - nowMs).coerceAtLeast(60_000L))
        nowMs = System.currentTimeMillis()
    }
    Column(modifier = Modifier.fillMaxSize()) {
        if (trashedDocuments.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                shape = MaterialTheme.shapes.medium,
                color = scheme.surfaceContainerLow,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.trash_banner_message),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onEmptyTrash,
                        modifier = Modifier.testTag("trash_empty_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.trash_empty_button),
                            color = scheme.error,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        if (trashedDocuments.isEmpty()) {
            LaunchedEffect(pageIndex, scrollElevationState) {
                scrollElevationState.setPageScrolled(pageIndex, false)
            }
            EmptyDocuments(
                title = stringResource(R.string.trash_empty_title),
                subtitle = stringResource(R.string.trash_empty_subtitle),
                icon = MaterialSymbols.Delete,
            )
        } else {
            TrackDocumentListScrollElevation(
                pageIndex = pageIndex,
                listState = listState,
                scrollElevationState = scrollElevationState,
            )
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .alwaysVerticalStretchOverscroll {
                        listState.canScrollForward || listState.canScrollBackward
                    }
                    .testTag("files_trash_list"),
                contentPadding = PaddingValues(bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                lazyColumnItems(trashedDocuments, key = { it.id }) { doc ->
                    val elapsedMs = (nowMs - (doc.trashedAt ?: nowMs)).coerceAtLeast(0L)
                    val remainingMs = (DocumentStore.TRASH_RETENTION_MILLIS - elapsedMs).coerceAtLeast(0L)
                    val remainingDays = ceil(remainingMs.toDouble() / (24L * 60L * 60L * 1000L)).toInt()
                    val expiryText = if (remainingDays <= 0) {
                        stringResource(R.string.trash_expiring_today)
                    } else {
                        pluralStringResource(R.plurals.trash_days_remaining, remainingDays, remainingDays)
                    }
                    DocumentRow(
                        doc = doc,
                        onOpen = null,
                        showDivider = true,
                        isSelectMode = isSelectMode,
                        isSelected = isSelected(doc.id),
                        onToggleSelect = { onToggleSelect(doc.id) },
                        onLongPressSelect = { onLongPressSelect(doc.id) },
                        subtitleOverride = "${formatBytes(doc.sizeBytes)} · $expiryText",
                        trailingActions = {
                            TextButton(
                                onClick = { onRestore(doc) },
                                modifier = Modifier.testTag("trash_restore_${doc.id}"),
                            ) {
                                Text(
                                    text = stringResource(R.string.common_restore),
                                    color = scheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            IconButton(
                                onClick = { onDeleteForever(doc) },
                                modifier = Modifier.testTag("trash_delete_forever_${doc.id}"),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Delete,
                                    contentDescription = stringResource(R.string.trash_delete_forever),
                                    tint = scheme.error,
                                )
                            }
                        },
                    )
                }
            }
        }
    }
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
