package com.mattar.app.features.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.SearchPage
import kotlinx.coroutines.delay

/** Keep one window of matches in memory, including when stepping through inline results. */
internal class DocumentSearchState {
    var page by mutableStateOf(SearchPage())
        private set
    var offset by mutableIntStateOf(0)
        private set
    var activeIndex by mutableIntStateOf(0)
        private set
    var loading by mutableStateOf(false)
        private set

    private var selectLast = false

    suspend fun load(search: suspend (Int) -> SearchPage) {
        loading = true
        try {
            if (page.hits.isEmpty() && offset == 0) delay(220)
            val result = search(offset)
            page = result
            activeIndex = if (selectLast) result.hits.lastIndex.coerceAtLeast(0) else 0
        } finally {
            loading = false
        }
    }

    private fun goTo(start: Int, last: Boolean = false) {
        selectLast = last
        offset = start
        // Clear the old matches before the new offset is displayed.
        page = SearchPage()
        activeIndex = 0
    }

    fun nextPage() {
        if (page.hasMore) goTo(offset + page.hits.size)
    }

    fun previousPage(selectLast: Boolean = false) {
        if (offset > 0) goTo((offset - AppViewModel.DEFAULT_MAX_SEARCH_HITS).coerceAtLeast(0), selectLast)
    }

    fun selectMatch(index: Int) {
        if (page.hits.isEmpty()) return
        activeIndex = index.coerceIn(0, page.hits.lastIndex)
    }

    fun nextMatch() {
        when {
            activeIndex < page.hits.lastIndex -> activeIndex++
            page.hasMore -> nextPage()
            offset > 0 && page.hits.isNotEmpty() -> goTo(0)
            else -> activeIndex = 0
        }
    }

    fun previousMatch() {
        when {
            activeIndex > 0 -> activeIndex--
            offset > 0 -> previousPage(selectLast = true)
            !page.hasMore && page.hits.isNotEmpty() -> activeIndex = page.hits.lastIndex
        }
    }
}

@Composable
internal fun rememberDocumentSearch(
    query: String,
    matchCase: Boolean,
    version: Int,
    isReady: Boolean = true,
    hydrationRevision: Int = 0,
    search: suspend (String, Boolean, Int) -> SearchPage,
): DocumentSearchState {
    val normalized = query.trim()
    val state = remember(normalized, matchCase, version, isReady) { DocumentSearchState() }
    LaunchedEffect(state, state.offset, isReady, hydrationRevision) {
        if (isReady && normalized.isNotBlank()) state.load { offset -> search(normalized, matchCase, offset) }
    }
    return state
}
