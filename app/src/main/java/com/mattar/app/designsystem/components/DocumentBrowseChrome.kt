package com.mattar.app.designsystem.components

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mattar.app.data.runSuspendCatching
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.model.DocumentBrowseTabKey
import com.mattar.app.model.PdfDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Shared multi-select state holder for document browsing screens (Home, Files).
 * Derives [isSelectMode] directly from `selectedIds.isNotEmpty()` so selection mode
 * can never drift out of sync with the selected document set.
 */
@Stable
class DocumentSelectionState {
    var selectedIds by mutableStateOf(emptySet<String>())
        private set

    val isSelectMode: Boolean
        get() = selectedIds.isNotEmpty()

    val selectedCount: Int
        get() = selectedIds.size

    fun isSelected(id: String): Boolean = id in selectedIds

    fun select(id: String) {
        selectedIds = selectedIds + id
    }

    fun toggle(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    fun toggleAll(visibleIds: Collection<String>) {
        selectedIds = if (selectedIds.size == visibleIds.size && visibleIds.all { it in selectedIds }) {
            emptySet()
        } else {
            visibleIds.toSet()
        }
    }

    fun clear() {
        selectedIds = emptySet()
    }

    fun retainOnly(liveIds: Set<String>) {
        if (selectedIds.isEmpty()) return
        val filtered = selectedIds.intersect(liveIds)
        if (filtered.size != selectedIds.size) {
            selectedIds = filtered
        }
    }

    fun selectedDocuments(documents: List<PdfDocument>): List<PdfDocument> =
        documents.filter { it.id in selectedIds }
}

@Composable
fun rememberDocumentSelectionState(): DocumentSelectionState = remember {
    DocumentSelectionState()
}

/**
 * Shared callback contract for document rows and cards across Home, Files, and Search.
 */
@Immutable
data class DocumentRowActions(
    val onOpen: (PdfDocument) -> Unit,
    val onToggleFavorite: (PdfDocument) -> Unit,
    val onDuplicate: (PdfDocument) -> Unit,
    val onDelete: (PdfDocument) -> Unit,
    val onShare: (PdfDocument) -> Unit,
    val onRename: ((PdfDocument) -> Unit)? = null,
    val onMoveToFolder: ((PdfDocument) -> Unit)? = null,
    val onExportAs: ((PdfDocument) -> Unit)? = null,
    val onCompress: ((PdfDocument) -> Unit)? = null,
    val onProtect: ((PdfDocument) -> Unit)? = null,
)

@Stable
class DocumentPagerScrollElevationState(
    private val pagerState: PagerState,
) {
    private val pageScrolledMap = mutableStateMapOf<Int, Boolean>()

    val isCurrentPageScrolled: Boolean by derivedStateOf {
        pageScrolledMap[pagerState.currentPage] == true
    }

    fun setPageScrolled(pageIndex: Int, isScrolled: Boolean) {
        pageScrolledMap[pageIndex] = isScrolled
    }

    fun prunePages(pageCount: Int) {
        val staleKeys = pageScrolledMap.keys.filter { it < 0 || it >= pageCount }
        staleKeys.forEach { pageScrolledMap.remove(it) }
    }
}

@Composable
fun rememberDocumentPagerScrollElevationState(
    pagerState: PagerState,
): DocumentPagerScrollElevationState = remember(pagerState) {
    DocumentPagerScrollElevationState(pagerState)
}

@Composable
fun TrackDocumentGridScrollElevation(
    pageIndex: Int,
    gridState: LazyGridState,
    scrollElevationState: DocumentPagerScrollElevationState,
) {
    val scrolled by remember(gridState) {
        derivedStateOf {
            gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 8
        }
    }
    LaunchedEffect(pageIndex, scrolled, scrollElevationState) {
        scrollElevationState.setPageScrolled(pageIndex, scrolled)
    }
}

@Composable
fun TrackDocumentListScrollElevation(
    pageIndex: Int,
    listState: LazyListState,
    scrollElevationState: DocumentPagerScrollElevationState,
) {
    val scrolled by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8
        }
    }
    LaunchedEffect(pageIndex, scrolled, scrollElevationState) {
        scrollElevationState.setPageScrolled(pageIndex, scrolled)
    }
}

/**
 * Shared state holder coordinating a dynamic [DocumentBrowseTabKey] tab strip and its [PagerState].
 *
 * Separates programmatic tab taps from user swipes so intermediate pages during multi-tab jumps
 * never flicker tab indicators or secondary chrome, and reconciles [tabItems] additions, reorders,
 * and removals cleanly.
 */
@Stable
class DocumentBrowsePagerState internal constructor(
    val pagerState: PagerState,
    private val selectedStorageKeyState: MutableState<String>,
    private val coroutineScope: CoroutineScope,
    initialTabItems: List<Pair<DocumentBrowseTabKey, String>>,
    initialReducedMotion: Boolean,
    initialPagerScrollSpec: AnimationSpec<Float>,
    initialOnSelectionClearedOnTabChange: () -> Unit,
) {
    internal var tabItems: List<Pair<DocumentBrowseTabKey, String>> = initialTabItems
    internal var reducedMotion: Boolean = initialReducedMotion
    internal var pagerScrollSpec: AnimationSpec<Float> = initialPagerScrollSpec
    internal var onSelectionClearedOnTabChange: () -> Unit = initialOnSelectionClearedOnTabChange

    private var programmaticTargetPage: Int? = null
    private var programmaticScrollJob: Job? = null

    val selectedTabKey: DocumentBrowseTabKey
        get() = DocumentBrowseTabKey.fromStorageKey(selectedStorageKeyState.value)

    fun selectTab(
        tabKey: DocumentBrowseTabKey,
        clearSelection: Boolean = true,
    ) {
        if (tabKey == selectedTabKey) return
        selectedStorageKeyState.value = tabKey.toStorageKey()
        if (clearSelection) {
            onSelectionClearedOnTabChange()
        }
        val targetIndex = tabItems.indexOfFirst { it.first == tabKey }
        if (targetIndex < 0) {
            programmaticScrollJob?.cancel()
            programmaticScrollJob = null
            programmaticTargetPage = null
            return
        }
        programmaticTargetPage = targetIndex
        programmaticScrollJob?.cancel()
        programmaticScrollJob = coroutineScope.launch {
            try {
                if (reducedMotion) {
                    pagerState.scrollToPage(targetIndex)
                } else {
                    pagerState.animateScrollToPage(
                        page = targetIndex,
                        animationSpec = pagerScrollSpec,
                    )
                    if (pagerState.currentPageOffsetFraction != 0f) {
                        pagerState.scrollToPage(targetIndex)
                    }
                }
            } finally {
                if (programmaticTargetPage == targetIndex) {
                    programmaticTargetPage = null
                }
            }
        }
    }

    internal suspend fun reconcileTabItems(updatedTabItems: List<Pair<DocumentBrowseTabKey, String>>) {
        tabItems = updatedTabItems
        val currentKey = selectedTabKey
        val newIndex = updatedTabItems.indexOfFirst { it.first == currentKey }
        if (newIndex >= 0) {
            if (programmaticTargetPage == null && pagerState.currentPage != newIndex) {
                programmaticTargetPage = newIndex
                try {
                    pagerState.scrollToPage(newIndex)
                } finally {
                    if (programmaticTargetPage == newIndex) {
                        programmaticTargetPage = null
                    }
                }
            }
        } else {
            programmaticScrollJob?.cancel()
            programmaticScrollJob = null
            programmaticTargetPage = 0
            selectedStorageKeyState.value = DocumentBrowseTabKey.All.toStorageKey()
            onSelectionClearedOnTabChange()
            try {
                if (pagerState.currentPage != 0 && updatedTabItems.isNotEmpty()) {
                    pagerState.scrollToPage(0)
                }
            } finally {
                if (programmaticTargetPage == 0) {
                    programmaticTargetPage = null
                }
            }
        }
    }

    internal suspend fun applyInitialTabKey(
        initialTabKey: DocumentBrowseTabKey,
        updatedTabItems: List<Pair<DocumentBrowseTabKey, String>>,
    ) {
        tabItems = updatedTabItems
        val targetIndex = updatedTabItems.indexOfFirst { it.first == initialTabKey }.coerceAtLeast(0)
        val resolvedKey = updatedTabItems.getOrNull(targetIndex)?.first ?: DocumentBrowseTabKey.All
        selectedStorageKeyState.value = resolvedKey.toStorageKey()
        programmaticScrollJob?.cancel()
        programmaticScrollJob = null
        programmaticTargetPage = targetIndex
        try {
            if (pagerState.currentPage != targetIndex && updatedTabItems.isNotEmpty()) {
                pagerState.scrollToPage(targetIndex)
            }
        } finally {
            if (programmaticTargetPage == targetIndex) {
                programmaticTargetPage = null
            }
        }
    }

    internal fun onSettledPageChanged(settledPage: Int) {
        val target = programmaticTargetPage
        if (target != null) {
            if (settledPage == target) {
                programmaticTargetPage = null
            }
            return
        }
        val settledKey = tabItems.getOrNull(settledPage)?.first ?: DocumentBrowseTabKey.All
        if (selectedTabKey != settledKey) {
            selectedStorageKeyState.value = settledKey.toStorageKey()
            onSelectionClearedOnTabChange()
        }
    }
}

@Composable
fun rememberDocumentBrowsePagerState(
    tabItems: List<Pair<DocumentBrowseTabKey, String>>,
    initialTabKey: DocumentBrowseTabKey? = null,
    onConsumedInitialTab: (() -> Unit)? = null,
    onSelectionClearedOnTabChange: () -> Unit = {},
): DocumentBrowsePagerState {
    val selectedStorageKeyState = rememberSaveable {
        mutableStateOf((initialTabKey ?: DocumentBrowseTabKey.All).toStorageKey())
    }
    val effectiveInitialKey = initialTabKey ?: DocumentBrowseTabKey.fromStorageKey(selectedStorageKeyState.value)
    val initialPage = remember(effectiveInitialKey, tabItems) {
        tabItems.indexOfFirst { it.first == effectiveInitialKey }.coerceAtLeast(0)
    }
    val latestTabItems by rememberUpdatedState(tabItems)
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { latestTabItems.size })
    val coroutineScope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current
    val pagerScrollSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()

    val state = remember(pagerState, selectedStorageKeyState, coroutineScope) {
        DocumentBrowsePagerState(
            pagerState = pagerState,
            selectedStorageKeyState = selectedStorageKeyState,
            coroutineScope = coroutineScope,
            initialTabItems = tabItems,
            initialReducedMotion = reducedMotion,
            initialPagerScrollSpec = pagerScrollSpec,
            initialOnSelectionClearedOnTabChange = onSelectionClearedOnTabChange,
        )
    }
    state.tabItems = tabItems
    state.reducedMotion = reducedMotion
    state.pagerScrollSpec = pagerScrollSpec
    state.onSelectionClearedOnTabChange = onSelectionClearedOnTabChange

    LaunchedEffect(initialTabKey, tabItems, state) {
        if (initialTabKey != null) {
            state.applyInitialTabKey(initialTabKey, tabItems)
            onConsumedInitialTab?.invoke()
        }
    }

    LaunchedEffect(tabItems, state) {
        state.reconcileTabItems(tabItems)
    }

    LaunchedEffect(pagerState, state) {
        snapshotFlow { pagerState.settledPage }
            .collect { settled ->
                state.onSettledPageChanged(settled)
            }
    }

    return state
}

@Composable
fun DocumentPagerBackHandler(
    pagerState: PagerState,
    isSelectMode: Boolean,
) {
    val coroutineScope = rememberCoroutineScope()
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
}

@Composable
fun DocumentBrowseTabBar(
    tabItems: List<Pair<DocumentBrowseTabKey, String>>,
    selectedTabKey: DocumentBrowseTabKey,
    pagerState: PagerState,
    tabTestTagPrefix: String,
    onSelectTab: (DocumentBrowseTabKey) -> Unit,
    modifier: Modifier = Modifier,
    animationLabelPrefix: String = tabTestTagPrefix,
    scrollPagerOnTabClick: Boolean = true,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    val density = LocalDensity.current
    val reducedMotion = LocalReducedMotion.current
    val coroutineScope = rememberCoroutineScope()
    val tabScrollState = rememberScrollState()
    val tabBounds = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val pagerScrollSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()

    val selectedTabIndex = tabItems.indexOfFirst { it.first == selectedTabKey }.coerceAtLeast(0)
    LaunchedEffect(selectedTabIndex, tabItems) {
        val bounds = tabBounds[selectedTabIndex]
        if (bounds != null) {
            val targetScroll = (bounds.first - 64f).coerceAtLeast(0f).toInt()
            runSuspendCatching {
                if (reducedMotion) {
                    tabScrollState.scrollTo(targetScroll)
                } else {
                    tabScrollState.animateScrollTo(targetScroll)
                }
            }
        }
    }

    val activeTabBounds = tabBounds[selectedTabIndex]
    val tabIndicatorOffset by animateDpAsState(
        targetValue = with(density) { ((activeTabBounds?.first ?: 0f) + 14.dp.toPx()).toDp() },
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "${animationLabelPrefix}_indicator_offset",
    )
    val tabIndicatorWidth by animateDpAsState(
        targetValue = with(density) { ((activeTabBounds?.second ?: 0f) - 28.dp.toPx()).coerceAtLeast(0f).toDp() },
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "${animationLabelPrefix}_indicator_width",
    )

    Box(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider(
            modifier = Modifier.align(Alignment.BottomCenter),
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(tabScrollState)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.BottomStart,
            ) {
                Row(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabItems.forEachIndexed { index, (key, label) ->
                        val isSelected = selectedTabKey == key
                        val textColor by animateColorAsState(
                            targetValue = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
                            label = "${animationLabelPrefix}_color_$label",
                        )
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 64.dp)
                                .onGloballyPositioned { coords ->
                                    tabBounds[index] = coords.positionInParent().x to coords.size.width.toFloat()
                                }
                                .testTag("${tabTestTagPrefix}_${label.lowercase()}")
                                .clip(MaterialTheme.shapes.small)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.Tab,
                                    onClick = {
                                        if (isSelected) return@selectable
                                        onSelectTab(key)
                                        if (scrollPagerOnTabClick) {
                                            coroutineScope.launch {
                                                if (reducedMotion) {
                                                    pagerState.scrollToPage(index)
                                                } else {
                                                    pagerState.animateScrollToPage(
                                                        page = index,
                                                        animationSpec = pagerScrollSpec,
                                                    )
                                                    if (pagerState.currentPageOffsetFraction != 0f) {
                                                        pagerState.scrollToPage(index)
                                                    }
                                                }
                                            }
                                        }
                                    },
                                )
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                color = textColor,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }

                if (activeTabBounds != null && tabIndicatorWidth > 0.dp) {
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(tabIndicatorOffset.roundToPx(), 0) }
                            .width(tabIndicatorWidth)
                            .height(3.5.dp)
                            .clip(
                                MaterialTheme.shapes.extraSmall.copy(
                                    bottomStart = CornerSize(0.dp),
                                    bottomEnd = CornerSize(0.dp),
                                ),
                            )
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
            if (trailingAction != null) {
                trailingAction()
            }
        }
    }
}

@Composable
fun BrowseDocumentActionDialogs(
    documents: List<PdfDocument>,
    customFolders: List<String>,
    selectionState: DocumentSelectionState,
    renameTarget: PdfDocument?,
    onDismissRename: () -> Unit,
    onRenameDocument: ((PdfDocument, String) -> Unit)?,
    moveToFolderTargets: List<PdfDocument>?,
    onDismissMoveToFolder: () -> Unit,
    onMoveDocumentsToFolder: ((List<PdfDocument>, String?) -> Unit)?,
    onCreateFolder: ((String) -> Boolean)?,
) {
    if (renameTarget != null && onRenameDocument != null) {
        RenameDocumentDialog(
            document = renameTarget,
            onConfirm = { newName -> onRenameDocument(renameTarget, newName) },
            onDismiss = onDismissRename,
        )
    }

    if (!moveToFolderTargets.isNullOrEmpty() && onMoveDocumentsToFolder != null && onCreateFolder != null) {
        MoveToFolderSheet(
            targetDocuments = moveToFolderTargets,
            allDocuments = documents,
            customFolders = customFolders,
            onSelectFolder = { folderName ->
                onMoveDocumentsToFolder(moveToFolderTargets, folderName)
                selectionState.clear()
                onDismissMoveToFolder()
            },
            onCreateFolder = onCreateFolder,
            onDismiss = onDismissMoveToFolder,
        )
    }
}
