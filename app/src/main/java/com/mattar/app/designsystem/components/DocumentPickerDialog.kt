package com.mattar.app.designsystem.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.model.DocumentBrowseTabKey
import com.mattar.app.model.DocumentSortField
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.buildDocumentBrowseTabs
import com.mattar.app.model.filterAndSortDocuments
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Full-screen file picker dialog:
 * - Full-screen edge-to-edge layout with status/navigation bar insets and predictive back handling.
 * - Selection is indicated and confirmed directly in the Top App Bar (no redundant bottom bar).
 * - Features instant search, category/folder filter chips, sort cycling (Recent, Name, Size, Pages),
 *   List vs Visual Page Grid toggle, and direct Android SAF file import.
 */
@Composable
fun DocumentPickerDialog(
    documents: List<PdfDocument>,
    title: String,
    multiSelect: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (List<PdfDocument>) -> Unit,
    onImportExternalUris: ((List<android.net.Uri>, (List<PdfDocument>) -> Unit) -> Unit)? = null,
    emptyMessage: String? = null,
) {
    val selected = remember { mutableStateOf(setOf<String>()) }
    var activeCategory by remember { mutableStateOf<DocumentBrowseTabKey>(DocumentBrowseTabKey.All) }
    var sortField by remember { mutableStateOf(DocumentSortField.DATE) }
    var sortAscending by remember { mutableStateOf(false) }
    var isGridView by remember { mutableStateOf(false) }
    var isSearchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val searchFocusRequester = remember { FocusRequester() }

    val reducedMotion = LocalReducedMotion.current
    val visibilityState = remember {
        MutableTransitionState(reducedMotion).apply {
            targetState = true
        }
    }
    var dismissRequested by remember { mutableStateOf(false) }

    LaunchedEffect(dismissRequested) {
        if (dismissRequested && !reducedMotion) {
            androidx.compose.runtime.snapshotFlow {
                visibilityState.isIdle && !visibilityState.currentState
            }.first { it }
            onDismiss()
        }
    }

    fun dismissWithAnimation() {
        if (dismissRequested) return
        if (reducedMotion) {
            dismissRequested = true
            onDismiss()
            return
        }
        dismissRequested = true
        visibilityState.targetState = false
    }

    LaunchedEffect(isSearchActive) {
        if (isSearchActive) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    val pickerContext = androidx.compose.ui.platform.LocalContext.current
    val externalLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty() && onImportExternalUris != null) {
            uris.forEach { uri ->
                com.mattar.app.MainActivity.takePersistableUriPermissionAndCheckWritable(pickerContext, uri)
            }
            onImportExternalUris(uris) { importedDocs ->
                if (importedDocs.isNotEmpty()) {
                    if (multiSelect) {
                        selected.value = selected.value + importedDocs.map { it.id }
                    } else {
                        onConfirm(listOf(importedDocs.first()))
                    }
                }
            }
        }
    }

    val tabItems = remember(documents) {
        buildDocumentBrowseTabs(documents)
    }

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { tabItems.size })
    val scrollElevationState = rememberDocumentPagerScrollElevationState(pagerState)
    val pickerPagerScrollSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()

    LaunchedEffect(pagerState.currentPage, tabItems) {
        val currentKey = tabItems.getOrNull(pagerState.currentPage)?.first ?: DocumentBrowseTabKey.All
        if (activeCategory != currentKey) {
            activeCategory = currentKey
        }
    }
    LaunchedEffect(activeCategory, tabItems, reducedMotion) {
        val targetIndex = tabItems.indexOfFirst { it.first == activeCategory }
        if (targetIndex >= 0 && targetIndex != pagerState.currentPage && !pagerState.isScrollInProgress) {
            if (reducedMotion) {
                pagerState.scrollToPage(targetIndex)
            } else {
                pagerState.animateScrollToPage(
                    page = targetIndex,
                    animationSpec = pickerPagerScrollSpec,
                )
                if (pagerState.currentPageOffsetFraction != 0f) {
                    pagerState.scrollToPage(targetIndex)
                }
            }
        }
    }

    val trimmedQuery = searchQuery.trim()
    val currentTabDocs = remember(documents, activeCategory, sortField, sortAscending, trimmedQuery) {
        filterAndSortDocuments(
            documents = documents,
            tabKey = activeCategory,
            sortField = sortField,
            sortAscending = sortAscending,
            searchQuery = trimmedQuery,
        )
    }

    val currentTabIds = remember(currentTabDocs) {
        currentTabDocs.map { it.id }.toSet()
    }
    val allCurrentTabSelected = currentTabIds.isNotEmpty() && currentTabIds.all { it in selected.value }

    val selectedDocs = remember(documents, selected.value) {
        documents.filter { it.id in selected.value }
    }
    val hasSelection = selectedDocs.isNotEmpty()

    MattarFullScreenDialog(
        onDismissRequest = ::dismissWithAnimation,
        predictiveBackEnabled = !hasSelection && !isSearchActive,
        resetOnCommit = false,
        paneTitle = title,
        onBack = onDismiss,
    ) {
        val pickerMotion = MaterialTheme.motionScheme
        val pickerFadeSpec = pickerMotion.fastEffectsSpec<Float>()

        BackHandler(enabled = hasSelection || isSearchActive) {
            when {
                hasSelection -> selected.value = emptySet()
                isSearchActive -> {
                    isSearchActive = false
                    searchQuery = ""
                }
            }
        }

        AnimatedVisibility(
            visibleState = visibilityState,
            enter = MattarMotion.PredictiveBack.enterTransition(reducedMotion),
            exit = MattarMotion.PredictiveBack.popExitTransition(reducedMotion),
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding()
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // 1. Top App Bar (matches FilesScreen, with Search + Close buttons and inline animated search bar)
                        if (hasSelection) {
                            ContextualTopBar(
                                selectedCount = selectedDocs.size,
                                onClearSelection = { selected.value = emptySet() },
                                interceptBack = false,
                            ) {
                                if (multiSelect && currentTabIds.isNotEmpty()) {
                                    IconButton(
                                        onClick = {
                                            selected.value = if (allCurrentTabSelected) {
                                                selected.value - currentTabIds
                                            } else {
                                                selected.value + currentTabIds
                                            }
                                        },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("picker_select_all_button"),
                                    ) {
                                        Icon(
                                            imageVector = MaterialSymbols.SelectAll,
                                            contentDescription = stringResource(
                                                if (allCurrentTabSelected) R.string.picker_deselect_all_cd else R.string.picker_select_all_cd,
                                            ),
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        if (selectedDocs.isNotEmpty()) {
                                            onConfirm(if (multiSelect) selectedDocs else selectedDocs.take(1))
                                        }
                                    },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("picker_confirm_selection_button"),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Check,
                                        contentDescription = stringResource(R.string.picker_confirm_selection_cd),
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }
                        } else {
                            AnimatedContent(
                                targetState = isSearchActive,
                                transitionSpec = {
                                    fadeIn(animationSpec = pickerFadeSpec) togetherWith
                                        fadeOut(animationSpec = pickerFadeSpec)
                                },
                                label = "picker_topbar_search",
                            ) { searching ->
                                if (searching) {
                                    MattarSearchBar(
                                        query = searchQuery,
                                        onQueryChange = { searchQuery = it },
                                        onBackClick = {
                                            isSearchActive = false
                                            searchQuery = ""
                                        },
                                        placeholder = stringResource(R.string.picker_search_placeholder),
                                        focusRequester = searchFocusRequester,
                                        backContentDescription = "Exit search",
                                        clearContentDescription = "Clear search",
                                        backButtonTestTag = "picker_search_back_button",
                                        inputTestTag = "picker_search_input",
                                    )
                                } else {
                                    MattarTopAppBar(
                                        title = title,
                                        isScrolled = scrollElevationState.isCurrentPageScrolled,
                                        trailing = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                IconButton(
                                                    onClick = { isSearchActive = true },
                                                    modifier = Modifier
                                                        .size(48.dp)
                                                        .testTag("picker_search_button"),
                                                ) {
                                                    Icon(
                                                        imageVector = MaterialSymbols.Search,
                                                        contentDescription = stringResource(R.string.picker_search_files_cd),
                                                        tint = MaterialTheme.colorScheme.onSurface,
                                                        modifier = Modifier.size(24.dp),
                                                    )
                                                }
                                                IconButton(
                                                    onClick = ::dismissWithAnimation,
                                                    modifier = Modifier
                                                        .size(48.dp)
                                                        .testTag("picker_close_button"),
                                                ) {
                                                    Icon(
                                                        imageVector = MaterialSymbols.Close,
                                                        contentDescription = stringResource(R.string.picker_close_cd),
                                                        tint = MaterialTheme.colorScheme.onSurface,
                                                    )
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        // 2. Files-style elevated DocumentPanel housing Tabs, Sort/View bar, and Document Pager
                        DocumentPanel {
                            Spacer(Modifier.height(4.dp))
                            DocumentBrowseTabBar(
                                tabItems = tabItems,
                                selectedTabKey = activeCategory,
                                pagerState = pagerState,
                                tabTestTagPrefix = "picker_tab",
                                onSelectTab = { activeCategory = it },
                            )

                            // 3. Sort (Left) & M3 Grouped View Toggle (Right) matching FilesScreen
                            Spacer(Modifier.height(8.dp))
                            DocumentSortViewBar(
                                sortField = sortField,
                                sortAscending = sortAscending,
                                isGridView = isGridView,
                                onSortOrderChange = { field, ascending ->
                                    sortField = field
                                    sortAscending = ascending
                                },
                                onToggleGridView = { isGridView = it },
                                listButtonTestTag = "picker_view_list_button",
                                gridButtonTestTag = "picker_view_grid_button",
                                arrowRotationLabel = "picker_sort_arrow_rotation",
                            )
                            Spacer(Modifier.height(8.dp))

                            // 4. Slideable HorizontalPager matching FilesScreen
                            HorizontalPager(
                                state = pagerState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                verticalAlignment = Alignment.Top,
                                key = { page -> tabItems[page].first.toStorageKey() },
                            ) { pageIndex ->
                                val pageTabKey = tabItems[pageIndex].first
                                val pageDocs = remember(documents, pageTabKey, sortField, sortAscending, trimmedQuery) {
                                    filterAndSortDocuments(
                                        documents = documents,
                                        tabKey = pageTabKey,
                                        sortField = sortField,
                                        sortAscending = sortAscending,
                                        searchQuery = trimmedQuery,
                                    )
                                }
                                AnimatedContent(
                                    targetState = isGridView,
                                    transitionSpec = {
                                        fadeIn(animationSpec = pickerFadeSpec) togetherWith
                                            fadeOut(animationSpec = pickerFadeSpec)
                                    },
                                    label = "picker_view_mode_transition",
                                ) { gridMode ->
                                    val gridState = rememberLazyGridState()
                                    TrackDocumentGridScrollElevation(
                                        pageIndex = pageIndex,
                                        gridState = gridState,
                                        scrollElevationState = scrollElevationState,
                                    )
                                    val openExternalPdf: (() -> Unit)? = if (onImportExternalUris != null) {
                                        { externalLauncher.launch(arrayOf("application/pdf")) }
                                    } else {
                                        null
                                    }
                                    LazyVerticalGrid(
                                        state = gridState,
                                        columns = if (gridMode) DocumentGridDefaults.Columns else GridCells.Fixed(1),
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .alwaysVerticalStretchOverscroll {
                                                gridState.canScrollForward || gridState.canScrollBackward
                                            },
                                        contentPadding = if (gridMode) {
                                            DocumentGridDefaults.contentPadding(bottom = 112.dp)
                                        } else {
                                            PaddingValues(bottom = 112.dp)
                                        },
                                        horizontalArrangement = Arrangement.spacedBy(if (gridMode) DocumentGridDefaults.HorizontalSpacing else 0.dp),
                                        verticalArrangement = Arrangement.spacedBy(if (gridMode) DocumentGridDefaults.VerticalSpacing else 4.dp),
                                    ) {
                                        if (pageDocs.isEmpty()) {
                                            item(span = { GridItemSpan(maxLineSpan) }) {
                                                EmptyDocuments(
                                                    title = if (trimmedQuery.isNotEmpty()) {
                                                        stringResource(R.string.picker_empty_matching_title, trimmedQuery)
                                                    } else if (pageTabKey != DocumentBrowseTabKey.All) {
                                                        stringResource(R.string.picker_empty_folder_title)
                                                    } else {
                                                        emptyMessage ?: stringResource(R.string.files_empty_all_title)
                                                    },
                                                    onOpenPdf = if (trimmedQuery.isEmpty()) openExternalPdf else null,
                                                )
                                            }
                                        } else if (gridMode) {
                                            items(pageDocs, key = { it.id }) { doc ->
                                                val isSel = doc.id in selected.value
                                                DocumentGridCard(
                                                    doc = doc,
                                                    isSelectMode = hasSelection || multiSelect,
                                                    isSelected = isSel,
                                                    onOpen = {
                                                        if (multiSelect) {
                                                            selected.value = if (isSel) selected.value - doc.id else selected.value + doc.id
                                                        } else if (hasSelection) {
                                                            selected.value = if (isSel) emptySet() else setOf(doc.id)
                                                        } else {
                                                            onConfirm(listOf(doc))
                                                        }
                                                    },
                                                    onToggleSelect = {
                                                        if (multiSelect) {
                                                            selected.value = if (isSel) selected.value - doc.id else selected.value + doc.id
                                                        } else if (hasSelection) {
                                                            selected.value = if (isSel) emptySet() else setOf(doc.id)
                                                        } else {
                                                            onConfirm(listOf(doc))
                                                        }
                                                    },
                                                    onLongPress = {
                                                        selected.value = if (multiSelect) {
                                                            selected.value + doc.id
                                                        } else {
                                                            setOf(doc.id)
                                                        }
                                                    },
                                                )
                                            }
                                        } else {
                                            items(pageDocs, key = { it.id }) { doc ->
                                                val isSel = doc.id in selected.value
                                                DocumentRow(
                                                    showDivider = true,
                                                    doc = doc,
                                                    onOpen = {
                                                        if (multiSelect) {
                                                            selected.value = if (isSel) selected.value - doc.id else selected.value + doc.id
                                                        } else if (hasSelection) {
                                                            selected.value = if (isSel) emptySet() else setOf(doc.id)
                                                        } else {
                                                            onConfirm(listOf(doc))
                                                        }
                                                    },
                                                    isSelectMode = hasSelection || multiSelect,
                                                    isSelected = isSel,
                                                    onToggleSelect = {
                                                        if (multiSelect) {
                                                            selected.value = if (isSel) selected.value - doc.id else selected.value + doc.id
                                                        } else if (hasSelection) {
                                                            selected.value = if (isSel) emptySet() else setOf(doc.id)
                                                        } else {
                                                            onConfirm(listOf(doc))
                                                        }
                                                    },
                                                    onLongPressSelect = {
                                                        selected.value = if (multiSelect) {
                                                            selected.value + doc.id
                                                        } else {
                                                            setOf(doc.id)
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 5. Open Floating Action Button matching FilesScreen to directly open Android device file picker
                    if (onImportExternalUris != null && !isSearchActive) {
                        DocumentOpenFab(
                            onClick = { externalLauncher.launch(arrayOf("application/pdf")) },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 16.dp, bottom = 16.dp),
                        )
                    }
                }
            }
        }
    }
}
