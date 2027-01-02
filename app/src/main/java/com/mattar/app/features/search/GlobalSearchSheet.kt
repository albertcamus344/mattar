package com.mattar.app.features.search

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.data.SearchIndexSyncState
import com.mattar.app.designsystem.components.*
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.theme.groupSurface
import com.mattar.app.designsystem.theme.segmentedGroupItemShape
import com.mattar.app.features.tools.ToolsCatalog
import com.mattar.app.model.DeepSearchHit
import com.mattar.app.model.PdfDocument
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val MAX_PAGE_THUMB_CACHE_BYTES = 4 * 1024 * 1024
private const val MAX_OPEN_THUMB_SESSIONS = 4
private const val REVISION_REFRESH_COALESCE_MS = 350L

private val deepHitThumbnailCache = object : LruCache<String, Bitmap>(MAX_PAGE_THUMB_CACHE_BYTES) {
    override fun sizeOf(key: String, value: Bitmap): Int =
        value.allocationByteCount.coerceAtLeast(1)
}

private class DeepSearchThumbnailSessionPool(
    private val context: android.content.Context,
) : java.io.Closeable {
    private val lock = Any()
    private val sessions = object : LinkedHashMap<String, PdfDocumentSession>(MAX_OPEN_THUMB_SESSIONS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PdfDocumentSession>?): Boolean {
            if (size <= MAX_OPEN_THUMB_SESSIONS) return false
            eldest?.value?.let { evicted -> runCatching { evicted.close() } }
            return true
        }
    }
    private var closed = false

    fun renderPage(doc: PdfDocument, pageIndex: Int, widthPx: Int): Bitmap? {
        val key = "${doc.id}:${doc.modifiedAt}:${doc.sizeBytes}"
        return synchronized(lock) {
            if (closed || !doc.file.isFile) return null
            val session = sessions[key] ?: run {
                val created = PdfDocumentSession(
                    context = context,
                    file = doc.file,
                    textBackend = null,
                )
                sessions[key] = created
                created
            }
            session.renderPage(pageIndex, widthPx, renderAnnot = true)
        }
    }

    override fun close() {
        val toClose = synchronized(lock) {
            closed = true
            sessions.values.toList().also { sessions.clear() }
        }
        toClose.forEach { session -> runCatching { session.close() } }
    }
}

data class SearchableToolEntry(
    val key: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
)

@Composable
fun GlobalSearchSheet(
    documents: List<PdfDocument>,
    onSearchDeepContent: suspend (String) -> List<DeepSearchHit>,
    onOpenDocumentAtPage: (PdfDocument, Int) -> Unit,
    onOpenDocument: (PdfDocument) -> Unit = { doc -> onOpenDocumentAtPage(doc, -1) },
    onOpenDocumentAtPageWithQuery: ((PdfDocument, Int, String) -> Unit)? = null,
    onLaunchTool: (String) -> Unit,
    onToggleFavorite: (PdfDocument) -> Unit = {},
    onDuplicate: (PdfDocument) -> Unit = {},
    onDelete: (PdfDocument) -> Unit = {},
    onShare: (PdfDocument) -> Unit = {},
    onRename: ((PdfDocument, String) -> Unit)? = null,
    onMoveToFolder: ((PdfDocument) -> Unit)? = null,
    onExportAs: ((PdfDocument) -> Unit)? = null,
    onCompress: ((PdfDocument) -> Unit)? = null,
    onProtect: ((PdfDocument) -> Unit)? = null,
    onDismiss: () -> Unit,
    searchIndexRevision: Long = 0L,
    onOpenSearch: () -> Unit = {},
    onSubmitDeepContentSearch: (suspend (String) -> List<DeepSearchHit>)? = null,
    searchIndexSyncState: SearchIndexSyncState = SearchIndexSyncState(),
    onRetrySearchIndex: () -> Unit = onOpenSearch,
) {
    val isIndexingLibrary = searchIndexSyncState.isIndexing
    val resources = LocalResources.current
    var query by rememberSaveable { mutableStateOf("") }
    var debouncedQuery by remember { mutableStateOf("") }
    var submittedQuery by rememberSaveable { mutableStateOf<String?>(null) }
    var submitGeneration by remember { mutableIntStateOf(0) }
    var retryGeneration by remember { mutableIntStateOf(0) }
    var lastExecutedQuery by remember { mutableStateOf<String?>(null) }
    var lastExecutedSubmitGeneration by remember { mutableIntStateOf(-1) }
    var lastExecutedRetryGeneration by remember { mutableIntStateOf(-1) }
    var deepHits by remember { mutableStateOf<List<DeepSearchHit>>(emptyList()) }
    var isPendingScan by remember { mutableStateOf(false) }
    var isScanningContent by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<PdfDocument?>(null) }
    val documentRowActions = remember(
        onDismiss,
        onOpenDocument,
        onToggleFavorite,
        onDuplicate,
        onDelete,
        onShare,
        onRename,
        onMoveToFolder,
        onExportAs,
        onCompress,
        onProtect,
    ) {
        DocumentRowActions(
            onOpen = { doc ->
                onDismiss()
                onOpenDocument(doc)
            },
            onToggleFavorite = onToggleFavorite,
            onDuplicate = onDuplicate,
            onDelete = onDelete,
            onShare = onShare,
            onRename = if (onRename != null) {
                { doc -> renameTarget = doc }
            } else {
                null
            },
            onMoveToFolder = onMoveToFolder,
            onExportAs = onExportAs,
            onCompress = onCompress,
            onProtect = onProtect,
        )
    }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val sheetContext = LocalContext.current
    val thumbnailSessionPool = remember(sheetContext) { DeepSearchThumbnailSessionPool(sheetContext) }
    androidx.compose.runtime.DisposableEffect(thumbnailSessionPool) {
        onDispose { thumbnailSessionPool.close() }
    }

    LaunchedEffect(Unit) {
        onOpenSearch()
        runCatching { focusRequester.requestFocus() }
    }

    val tools = remember(resources) {
        ToolsCatalog.items.map { item ->
            SearchableToolEntry(
                key = item.key,
                title = resources.getString(item.titleRes),
                subtitle = resources.getString(item.subtitleRes),
                icon = item.icon,
            )
        }
    }

    val trimmed = query.trim()

    fun updateQuery(newQuery: String) {
        query = newQuery
        val nextTrimmed = newQuery.trim()
        if (nextTrimmed != trimmed) {
            deepHits = emptyList()
            debouncedQuery = ""
            submittedQuery = null
            lastExecutedQuery = null
            isScanningContent = false
            searchError = null
            isPendingScan = nextTrimmed.length >= 2
        }
    }

    val liveDocsById = remember(documents) {
        documents.associateBy { it.id }
    }
    val visibleDeepHits = remember(deepHits, liveDocsById) {
        deepHits.mapNotNull { hit ->
            val liveDoc = liveDocsById[hit.document.id] ?: return@mapNotNull null
            if (liveDoc === hit.document) hit else hit.copy(document = liveDoc)
        }
    }

    val matchingDocs = remember(documents, trimmed) {
        if (trimmed.isEmpty()) {
            documents.sortedByDescending { maxOf(it.lastOpenedAt ?: 0L, it.modifiedAt) }.take(6)
        } else {
            documents.filter { doc ->
                doc.name.contains(trimmed, ignoreCase = true) ||
                    (doc.folderName?.contains(trimmed, ignoreCase = true) == true) ||
                    doc.categoryTag.contains(trimmed, ignoreCase = true)
            }
        }
    }

    val matchingTools = remember(tools, trimmed) {
        if (trimmed.isEmpty()) {
            tools.take(6)
        } else {
            tools.filter {
                it.title.contains(trimmed, ignoreCase = true) ||
                    it.subtitle.contains(trimmed, ignoreCase = true) ||
                    it.key.contains(trimmed, ignoreCase = true)
            }
        }
    }

    LaunchedEffect(trimmed) {
        if (trimmed.length >= 2) {
            deepHits = emptyList()
            debouncedQuery = ""
            isPendingScan = true
            isScanningContent = false
            delay(220)
            debouncedQuery = trimmed
        } else {
            deepHits = emptyList()
            debouncedQuery = ""
            isPendingScan = false
            isScanningContent = false
        }
    }

    LaunchedEffect(debouncedQuery, searchIndexRevision, submitGeneration, retryGeneration) {
        val activeQuery = if (submittedQuery == trimmed && trimmed.length >= 2) {
            trimmed
        } else {
            debouncedQuery
        }
        if (activeQuery.length < 2) return@LaunchedEffect
        val isRevisionOnlyRefresh =
            lastExecutedQuery == activeQuery &&
                lastExecutedSubmitGeneration == submitGeneration &&
                lastExecutedRetryGeneration == retryGeneration
        if (isRevisionOnlyRefresh) {
            delay(REVISION_REFRESH_COALESCE_MS)
        }
        val isExplicitSubmit = submittedQuery == activeQuery
        val isBackgroundRefresh = !isExplicitSubmit && (visibleDeepHits.isNotEmpty() || isRevisionOnlyRefresh)
        isPendingScan = false
        if (!isBackgroundRefresh) {
            isScanningContent = true
        }
        try {
            searchError = null
            val executor = if (isExplicitSubmit && onSubmitDeepContentSearch != null) {
                onSubmitDeepContentSearch
            } else {
                onSearchDeepContent
            }
            deepHits = withContext(Dispatchers.IO) { executor(activeQuery) }
            lastExecutedQuery = activeQuery
            lastExecutedSubmitGeneration = submitGeneration
            lastExecutedRetryGeneration = retryGeneration
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            runCatching { android.util.Log.w("GlobalSearchSheet", "Deep content search failed", e) }
            deepHits = emptyList()
            searchError = resources.getString(R.string.search_deep_content_error)
        } finally {
            isScanningContent = false
        }
    }

    val searchPaneTitle = stringResource(R.string.open_search_cd)
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .semantics { paneTitle = searchPaneTitle }
            .testTag("global_search_page"),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // Full-Screen Search Top Bar
            val scheme = MaterialTheme.colorScheme
            MattarSearchBar(
                query = query,
                onQueryChange = ::updateQuery,
                onBackClick = onDismiss,
                placeholder = stringResource(R.string.search_global_placeholder),
                focusRequester = focusRequester,
                backContentDescription = "Back",
                clearContentDescription = "Clear search query",
                backButtonTestTag = "search_back_button",
                inputTestTag = "global_search_input",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        keyboardController?.hide()
                        if (trimmed.length >= 2) {
                            submittedQuery = trimmed
                            submitGeneration += 1
                        }
                    },
                ),
                showTrailingSearchIcon = true,
            )

            Spacer(Modifier.height(4.dp))

            // Full-Screen Search Results List matching Home, Files & Tools tabs
            val resultsListState = rememberLazyListState()
            LazyColumn(
                state = resultsListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .alwaysVerticalStretchOverscroll {
                        resultsListState.canScrollForward || resultsListState.canScrollBackward
                    },
                contentPadding = PaddingValues(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // 1. Matching Documents (segmented cards, lazily virtualized)
                if (matchingDocs.isNotEmpty()) {
                    item(key = "search_docs_header") {
                        com.mattar.app.designsystem.components.SectionHeader(
                            title = if (trimmed.isEmpty()) {
                                stringResource(R.string.search_recent_documents)
                            } else {
                                stringResource(R.string.search_documents_count, matchingDocs.size)
                            },
                            grouped = true,
                            topPadding = 6.dp,
                            bottomPadding = 6.dp,
                            liveRegion = if (trimmed.isNotEmpty()) LiveRegionMode.Polite else null,
                        )
                    }
                    itemsIndexed(
                        items = matchingDocs,
                        key = { _, doc -> "search_doc_${doc.id}" },
                    ) { idx, doc ->
                        MattarSegmentedCard(
                            index = idx,
                            count = matchingDocs.size,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            DocumentRow(
                                doc = doc,
                                actions = documentRowActions,
                                showDivider = false,
                            )
                        }
                    }
                }

                // 2. Deep PDF Content Hits
                if (isScanningContent) {
                    item {
                        DelayedIndicator {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .clip(MaterialTheme.shapes.extraLarge)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                                color = scheme.groupSurface,
                                shape = MaterialTheme.shapes.extraLarge,
                                tonalElevation = 0.dp,
                            ) {
                                Row(
                                    modifier = Modifier.padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    MorphingLoader(size = 40.dp)
                                    Text(
                                        stringResource(R.string.search_scanning_pdf_pages),
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = scheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                } else if (searchError != null) {
                    item(key = "search_hits_error") {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag("global_search_error_card")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = searchError.orEmpty(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = {
                                        searchError = null
                                        onRetrySearchIndex()
                                        retryGeneration += 1
                                    },
                                    colors = ButtonDefaults.textButtonColors(
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    ),
                                    modifier = Modifier.testTag("global_search_retry_button"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.common_retry),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                } else if (trimmed.length == 1 && (matchingDocs.isNotEmpty() || matchingTools.isNotEmpty())) {
                    item(key = "search_min_chars_hint") {
                        Text(
                            text = stringResource(R.string.search_min_chars_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 8.dp)
                                .testTag("global_search_min_chars_hint"),
                        )
                    }
                } else if (trimmed.length >= 2 && isIndexingLibrary && visibleDeepHits.isEmpty()) {
                    item(key = "search_hits_indexing") {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .testTag("global_search_indexing_card")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            color = scheme.groupSurface,
                            shape = MaterialTheme.shapes.extraLarge,
                            tonalElevation = 0.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                MiniLoader(size = 24.dp)
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = if (searchIndexSyncState.totalCount > 0) {
                                            stringResource(
                                                R.string.search_indexing_library_progress,
                                                searchIndexSyncState.indexedCount,
                                                searchIndexSyncState.totalCount,
                                            )
                                        } else {
                                            stringResource(R.string.search_indexing_library)
                                        },
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = scheme.onSurface,
                                    )
                                    Text(
                                        text = stringResource(R.string.search_indexing_library_subtitle),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                } else if (visibleDeepHits.isNotEmpty()) {
                    item(key = "search_hits_header") {
                        com.mattar.app.designsystem.components.SectionHeader(
                            title = stringResource(R.string.search_page_matches_count, visibleDeepHits.size),
                            grouped = true,
                            topPadding = 14.dp,
                            bottomPadding = 6.dp,
                            liveRegion = LiveRegionMode.Polite,
                        )
                    }
                    itemsIndexed(
                        items = visibleDeepHits,
                        key = { idx, hit -> "search_hit_${hit.document.id}_${hit.pageIndex}_$idx" },
                    ) { idx, hit ->
                        val itemShape = segmentedGroupItemShape(index = idx, count = visibleDeepHits.size)
                        val pageLabel = stringResource(R.string.search_match_page_label, hit.pageIndex + 1)
                        MattarSegmentedCard(
                            index = idx,
                            count = visibleDeepHits.size,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .springContainerClick(
                                        shape = itemShape,
                                        color = Color.Transparent,
                                        pressedScale = 0.985f,
                                        role = Role.Button,
                                        onClick = {
                                            onDismiss()
                                            if (onOpenDocumentAtPageWithQuery != null) {
                                                onOpenDocumentAtPageWithQuery(hit.document, hit.pageIndex, query.trim())
                                            } else {
                                                onOpenDocumentAtPage(hit.document, hit.pageIndex)
                                            }
                                        },
                                    )
                                    .semantics(mergeDescendants = true) {}
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MatchedPageThumbnail(
                                    doc = hit.document,
                                    pageIndex = hit.pageIndex,
                                    slotWidth = 44.dp,
                                    slotHeight = 52.dp,
                                    sessionPool = thumbnailSessionPool,
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            hit.document.name.removeSuffix(".pdf"),
                                            fontWeight = FontWeight.SemiBold,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = scheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            pageLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = scheme.primary,
                                        )
                                    }
                                    Text(
                                        hit.snippet,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                } else if (trimmed.length >= 2 &&
                    !isPendingScan &&
                    onSubmitDeepContentSearch != null &&
                    submittedQuery != trimmed &&
                    lastExecutedQuery == trimmed
                ) {
                    item(key = "search_partial_word_cue") {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .testTag("global_search_partial_word_card"),
                            shape = MaterialTheme.shapes.large,
                            color = scheme.surfaceContainerHigh,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.search_partial_word_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = {
                                        keyboardController?.hide()
                                        submittedQuery = trimmed
                                        submitGeneration += 1
                                    },
                                    modifier = Modifier.testTag("global_search_partial_word_button"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.search_partial_word_action),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. Matching Tools (rendered identically to Tools tab with segmented cards)
                if (matchingTools.isNotEmpty()) {
                    item(key = "search_tools_header") {
                        com.mattar.app.designsystem.components.SectionHeader(
                            title = if (trimmed.isEmpty()) {
                                stringResource(R.string.search_pdf_tools)
                            } else {
                                stringResource(R.string.search_matching_tools_count, matchingTools.size)
                            },
                            grouped = true,
                            topPadding = 14.dp,
                            bottomPadding = 6.dp,
                            liveRegion = if (trimmed.isNotEmpty()) LiveRegionMode.Polite else null,
                        )
                    }
                    itemsIndexed(
                        items = matchingTools,
                        key = { _, tool -> "search_tool_${tool.key}" },
                    ) { idx, tool ->
                        val itemShape = segmentedGroupItemShape(index = idx, count = matchingTools.size)
                        MattarSegmentedCard(
                            index = idx,
                            count = matchingTools.size,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            ToolRow(
                                icon = tool.icon,
                                title = tool.title,
                                subtitle = tool.subtitle,
                                grouped = true,
                                showChevron = false,
                                shape = itemShape,
                                containerColor = Color.Transparent,
                                onClick = {
                                    onDismiss()
                                    onLaunchTool(tool.key)
                                },
                            )
                        }
                    }
                }

                // 4. Zero-results empty state
                if (trimmed.isNotEmpty() &&
                    !isPendingScan &&
                    !isScanningContent &&
                    searchError == null &&
                    !isIndexingLibrary &&
                    matchingDocs.isEmpty() &&
                    visibleDeepHits.isEmpty() &&
                    matchingTools.isEmpty()
                ) {
                    item(key = "search_empty_state") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 32.dp, vertical = 48.dp)
                                .testTag("global_search_empty_state"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(scheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Search,
                                    contentDescription = null,
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            Text(
                                text = stringResource(R.string.search_no_matches_for, trimmed),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            if (trimmed.length == 1) {
                                Text(
                                    text = stringResource(R.string.search_min_chars_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.testTag("global_search_min_chars_hint"),
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            FilledTonalButton(
                                onClick = { updateQuery("") },
                                shape = CircleShape,
                                modifier = Modifier.testTag("global_search_clear_button"),
                            ) {
                                Text(stringResource(R.string.search_clear), fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }

    renameTarget?.let { targetDoc ->
        RenameDocumentDialog(
            document = targetDoc,
            onConfirm = { newName -> onRename?.invoke(targetDoc, newName) },
            onDismiss = { renameTarget = null },
        )
    }
}

@Composable
private fun MatchedPageThumbnail(
    doc: PdfDocument,
    pageIndex: Int,
    slotWidth: Dp,
    slotHeight: Dp,
    sessionPool: DeepSearchThumbnailSessionPool,
) {
    if (pageIndex == 0 && !doc.thumbnailPath.isNullOrBlank()) {
        DocumentThumbnail(
            doc = doc,
            slotWidth = slotWidth,
            slotHeight = slotHeight,
        )
        return
    }

    val scheme = MaterialTheme.colorScheme
    val cacheKey = remember(doc.id, doc.modifiedAt, doc.sizeBytes, pageIndex) {
        "${doc.id}:${doc.modifiedAt}:${doc.sizeBytes}:$pageIndex"
    }
    val initialBitmap = remember(cacheKey) {
        deepHitThumbnailCache.get(cacheKey)?.takeIf { !it.isRecycled }
    }
    val pageBitmap by produceState(initialValue = initialBitmap, key1 = cacheKey, key2 = doc.isEncrypted) {
        if (doc.isEncrypted || value != null) return@produceState
        val rendered = withContext(Dispatchers.IO) {
            deepHitThumbnailCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return@withContext it }
            if (!doc.file.isFile) return@withContext null
            val bmp = try {
                sessionPool.renderPage(doc, pageIndex, 160)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                android.util.Log.w("GlobalSearchSheet", "Failed to render search hit thumbnail", e)
                null
            }
            if (bmp != null && !bmp.isRecycled) {
                deepHitThumbnailCache.put(cacheKey, bmp)
            }
            bmp
        }
        value = rendered
    }

    val bmp = pageBitmap?.takeIf { !it.isRecycled }
    if (bmp == null) {
        DocumentThumbnail(
            doc = doc,
            slotWidth = slotWidth,
            slotHeight = slotHeight,
        )
        return
    }

    val pageRatio = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.45f, 1.85f)
    val slotRatio = slotWidth.value / slotHeight.value
    val (thumbW, thumbH) = if (pageRatio >= slotRatio) {
        slotWidth to (slotWidth / pageRatio).coerceIn(26.dp, slotHeight)
    } else {
        (slotHeight * pageRatio).coerceIn(26.dp, slotWidth) to slotHeight
    }

    Box(
        modifier = Modifier.size(width = slotWidth, height = slotHeight),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = thumbW, height = thumbH)
                .clip(RectangleShape)
                .background(scheme.surfaceContainerLow)
                .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.6f), RectangleShape),
        ) {
            val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
