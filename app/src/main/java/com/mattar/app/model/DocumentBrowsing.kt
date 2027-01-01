package com.mattar.app.model

import androidx.annotation.StringRes
import com.mattar.app.R

enum class DocumentSortField(
    val label: String,
    val ascendingLabel: String,
    val descendingLabel: String,
    val defaultAscending: Boolean,
    @param:StringRes val labelRes: Int,
    @param:StringRes val ascendingLabelRes: Int,
    @param:StringRes val descendingLabelRes: Int,
) {
    NAME(
        label = "Name",
        ascendingLabel = "A to Z",
        descendingLabel = "Z to A",
        defaultAscending = true,
        labelRes = R.string.sort_field_name,
        ascendingLabelRes = R.string.sort_field_name_asc,
        descendingLabelRes = R.string.sort_field_name_desc,
    ),
    DATE(
        label = "Date modified",
        ascendingLabel = "Old to new",
        descendingLabel = "New to old",
        defaultAscending = false,
        labelRes = R.string.sort_field_date,
        ascendingLabelRes = R.string.sort_field_date_asc,
        descendingLabelRes = R.string.sort_field_date_desc,
    ),
    SIZE(
        label = "Size",
        ascendingLabel = "Smallest first",
        descendingLabel = "Largest first",
        defaultAscending = false,
        labelRes = R.string.sort_field_size,
        ascendingLabelRes = R.string.sort_field_size_asc,
        descendingLabelRes = R.string.sort_field_size_desc,
    ),
    PAGES(
        label = "Pages",
        ascendingLabel = "Fewest pages",
        descendingLabel = "Most pages",
        defaultAscending = false,
        labelRes = R.string.sort_field_pages,
        ascendingLabelRes = R.string.sort_field_pages_asc,
        descendingLabelRes = R.string.sort_field_pages_desc,
    ),
    ;

    companion object {
        fun fromKey(key: String?): DocumentSortField =
            entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: DATE
    }
}

const val TAB_KEY_TRASH = "Trash"

/**
 * Typed key for document browsing tabs, avoiding string-prefix parsing in UI and filtering logic.
 */
sealed class DocumentBrowseTabKey {
    data object All : DocumentBrowseTabKey()

    data object Recent : DocumentBrowseTabKey()

    data object Starred : DocumentBrowseTabKey()

    data class Folder(val name: String) : DocumentBrowseTabKey()

    data object Trash : DocumentBrowseTabKey()

    fun toStorageKey(): String = when (this) {
        All -> "All"
        Recent -> "Recent"
        Starred -> "Starred"
        is Folder -> "Folder: $name"
        Trash -> TAB_KEY_TRASH
    }

    companion object {
        fun fromStorageKey(key: String?): DocumentBrowseTabKey = when {
            key == null || key == "All" -> All
            key == "Recent" -> Recent
            key == "Starred" -> Starred
            key == TAB_KEY_TRASH -> Trash
            key.startsWith("Folder: ") -> Folder(key.removePrefix("Folder: "))
            else -> All
        }
    }
}

fun buildDocumentBrowseTabs(
    documents: List<PdfDocument>,
    includeRecentAndStarred: Boolean = false,
    customFolders: List<String> = emptyList(),
    includeTrash: Boolean = false,
): List<Pair<DocumentBrowseTabKey, String>> {
    val seenLower = LinkedHashSet<String>()
    val folders = buildList {
        customFolders.forEach { raw ->
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty() && seenLower.add(trimmed.lowercase())) {
                add(trimmed)
            }
        }
        documents.forEach { doc ->
            val trimmed = doc.folderName?.trim()?.takeIf(String::isNotEmpty) ?: return@forEach
            if (seenLower.add(trimmed.lowercase())) {
                add(trimmed)
            }
        }
    }

    return buildList {
        add(DocumentBrowseTabKey.All to "All")
        if (includeRecentAndStarred) {
            add(DocumentBrowseTabKey.Recent to "Recent")
            add(DocumentBrowseTabKey.Starred to "Starred")
        }
        folders.forEach { folder ->
            add(DocumentBrowseTabKey.Folder(folder) to folder)
        }
        if (includeTrash) {
            add(DocumentBrowseTabKey.Trash to "Trash")
        }
    }
}

fun filterAndSortDocuments(
    documents: List<PdfDocument>,
    tabKey: DocumentBrowseTabKey,
    sortField: DocumentSortField,
    sortAscending: Boolean,
    searchQuery: String = "",
): List<PdfDocument> {
    if (tabKey == DocumentBrowseTabKey.Trash) return emptyList()
    val trimmedQuery = searchQuery.trim()
    val filtered = documents.filter { doc ->
        val tabMatch = when (tabKey) {
            DocumentBrowseTabKey.All, DocumentBrowseTabKey.Recent -> true
            DocumentBrowseTabKey.Starred -> doc.isFavorite
            is DocumentBrowseTabKey.Folder -> doc.folderName.equals(tabKey.name, ignoreCase = true)
            DocumentBrowseTabKey.Trash -> false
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
        DocumentSortField.DATE -> if (tabKey == DocumentBrowseTabKey.Recent) {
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
        DocumentSortField.NAME -> if (sortAscending) {
            filtered.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        } else {
            filtered.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.name })
        }
        DocumentSortField.SIZE -> if (sortAscending) filtered.sortedBy { it.sizeBytes } else filtered.sortedByDescending { it.sizeBytes }
        DocumentSortField.PAGES -> if (sortAscending) filtered.sortedBy { it.pageCount } else filtered.sortedByDescending { it.pageCount }
    }
}
