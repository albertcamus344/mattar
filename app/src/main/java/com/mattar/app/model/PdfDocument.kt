package com.mattar.app.model

import java.io.File

data class PdfBookmark(
    val id: String,
    val pageIndex: Int,
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
)

data class PdfOutlineItem(
    val title: String,
    val pageIndex: Int,
    val children: List<PdfOutlineItem> = emptyList(),
)

data class PdfDocument(
    val id: String,
    val name: String,
    val filePath: String,
    val sizeBytes: Long,
    val pageCount: Int,
    val addedAt: Long,
    val modifiedAt: Long,
    val lastOpenedAt: Long? = null,
    val isFavorite: Boolean = false,
    val isSigned: Boolean = false,
    val thumbnailPath: String? = null,
    val folderName: String? = null,
    val categoryTag: String = "PDFs",
    val isEncrypted: Boolean = false,
    val sourceUri: String? = null,
    val sourceWritable: Boolean = false,
    val sourceDisplayLabel: String? = null,
    val bookmarks: List<PdfBookmark> = emptyList(),
    val sourceContentSha256: String? = null,
    val hasLocalEdits: Boolean = false,
    val lastReadPage: Int = 0,
    val lastReadScrollOffset: Int = 0,
    val trashedAt: Long? = null,
) {
    val file: File get() = File(filePath)
    val isTrashed: Boolean get() = trashedAt != null
}

data class DeepSearchHit(
    val document: PdfDocument,
    val pageIndex: Int,
    val snippet: String,
    val matchType: String = "Page Text",
)

enum class AppTab(val label: String) {
    Home("Home"),
    Create("Create"),
    Files("Files"),
    Tools("Tools"),
}

data class PdfPageInfo(
    val index: Int,
    val widthPt: Float,
    val heightPt: Float,
)
