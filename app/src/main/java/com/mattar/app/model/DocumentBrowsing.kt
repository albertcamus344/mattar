package com.mattar.app.model

enum class DocumentSortField(
    val label: String,
    val ascendingLabel: String,
    val descendingLabel: String,
    val defaultAscending: Boolean,
) {
    NAME(
        label = "Name",
        ascendingLabel = "A to Z",
        descendingLabel = "Z to A",
        defaultAscending = true,
    ),
    DATE(
        label = "Date modified",
        ascendingLabel = "Old to new",
        descendingLabel = "New to old",
        defaultAscending = false,
    ),
    SIZE(
        label = "Size",
        ascendingLabel = "Smallest first",
        descendingLabel = "Largest first",
        defaultAscending = false,
    ),
    PAGES(
        label = "Pages",
        ascendingLabel = "Fewest pages",
        descendingLabel = "Most pages",
        defaultAscending = false,
    ),
    ;

    companion object {
        fun fromKey(key: String?): DocumentSortField =
            entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: DATE
    }
}

fun buildDocumentBrowseTabs(
    documents: List<PdfDocument>,
    includeRecentAndStarred: Boolean = false,
): List<Pair<String, String>> {
    val folders = documents
        .mapNotNull { it.folderName?.trim()?.takeIf(String::isNotEmpty) }
        .distinctBy { it.lowercase() }

    return buildList {
        add("All" to "All")
        if (includeRecentAndStarred) {
            add("Recent" to "Recent")
            add("Starred" to "Starred")
        }
        folders.forEach { folder ->
            add("Folder: $folder" to folder)
        }
    }
}

fun filterAndSortDocuments(
    documents: List<PdfDocument>,
    tabKey: String,
    sortField: DocumentSortField,
    sortAscending: Boolean,
    now: Long = System.currentTimeMillis(),
    searchQuery: String = "",
): List<PdfDocument> {
    val trimmedQuery = searchQuery.trim()
    val filtered = documents.filter { doc ->
        val tabMatch = when {
            tabKey == "All" || tabKey == "Recent" -> true
            tabKey == "Starred" -> doc.isFavorite
            tabKey.startsWith("Folder: ") -> {
                val folderName = tabKey.removePrefix("Folder: ")
                doc.folderName.equals(folderName, ignoreCase = true)
            }
            else -> true
        }
        val queryMatch = if (trimmedQuery.isEmpty()) {
            true
        } else {
            doc.name.contains(trimmedQuery, ignoreCase = true) ||
                (doc.folderName?.contains(trimmedQuery, ignoreCase = true) == true) ||
                doc.categoryTag.contains(trimmedQuery, ignoreCase = true)
        }
        tabMatch && queryMatch
    }
    return when (sortField) {
        DocumentSortField.DATE -> if (tabKey == "Recent") {
            if (sortAscending) {
                filtered.sortedBy { maxOf(it.lastOpenedAt ?: 0L, it.modifiedAt) }
            } else {
                filtered.sortedByDescending { maxOf(it.lastOpenedAt ?: 0L, it.modifiedAt) }
            }
        } else if (sortAscending) {
            filtered.sortedBy { it.modifiedAt }
        } else {
            filtered.sortedByDescending { it.modifiedAt }
        }
        DocumentSortField.NAME -> if (sortAscending) filtered.sortedBy { it.name.lowercase() } else filtered.sortedByDescending { it.name.lowercase() }
        DocumentSortField.SIZE -> if (sortAscending) filtered.sortedBy { it.sizeBytes } else filtered.sortedByDescending { it.sizeBytes }
        DocumentSortField.PAGES -> if (sortAscending) filtered.sortedBy { it.pageCount } else filtered.sortedByDescending { it.pageCount }
    }
}
