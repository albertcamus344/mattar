package com.mattar.app.pdf

import java.io.File

/**
 * Shared package-internal PDFBox page-tree operations used by both
 * [PdfDocumentOperations] and [PdfBoxContentEngine] so bounds validation,
 * permutation checks, rotation normalization, and atomic saves stay identical.
 */
internal object PdfBoxPageOps {
    fun rotatePage(file: File, pageIndex: Int, deltaDegrees: Int): Boolean =
        rotatePages(file, listOf(pageIndex), deltaDegrees)

    fun rotatePages(file: File, pageIndices: Collection<Int>, deltaDegrees: Int): Boolean {
        val uniqueIndices = pageIndices.distinct().sorted()
        if (uniqueIndices.isEmpty()) return false
        return PdfBoxMemory.editDocument(file) { doc ->
            val count = doc.numberOfPages
            if (uniqueIndices.any { it !in 0 until count }) return@editDocument false
            uniqueIndices.forEach { pageIndex ->
                val page = doc.getPage(pageIndex)
                page.rotation = ((page.rotation + deltaDegrees) % 360 + 360) % 360
            }
            true
        }
    }

    fun deletePage(file: File, pageIndex: Int): Boolean =
        deletePages(file, listOf(pageIndex))

    fun deletePages(file: File, pageIndices: Collection<Int>): Boolean {
        val uniqueDescending = pageIndices.distinct().sortedDescending()
        if (uniqueDescending.isEmpty()) return false
        return PdfBoxMemory.editDocument(file) { doc ->
            val count = doc.numberOfPages
            if (uniqueDescending.any { it !in 0 until count }) return@editDocument false
            if (count - uniqueDescending.size < 1) return@editDocument false
            uniqueDescending.forEach { pageIndex ->
                doc.removePage(pageIndex)
            }
            true
        }
    }

    fun duplicatePage(file: File, pageIndex: Int): Boolean =
        duplicatePages(file, listOf(pageIndex))

    fun duplicatePages(file: File, pageIndices: Collection<Int>): Boolean {
        val uniqueDescending = pageIndices.distinct().sortedDescending()
        if (uniqueDescending.isEmpty()) return false
        return PdfBoxMemory.editDocument(file) { doc ->
            val count = doc.numberOfPages
            if (uniqueDescending.any { it !in 0 until count }) return@editDocument false
            uniqueDescending.forEach { pageIndex ->
                val target = doc.getPage(pageIndex)
                doc.importPage(target)
                val lastIdx = doc.numberOfPages - 1
                if (lastIdx > pageIndex + 1) {
                    val copied = doc.getPage(lastIdx)
                    doc.pages.remove(lastIdx)
                    doc.pages.insertAfter(copied, target)
                }
            }
            true
        }
    }

    fun reorderPages(file: File, newOrder: List<Int>): Boolean {
        return PdfBoxMemory.editDocument(file) { doc ->
            val count = doc.numberOfPages
            if (newOrder.size != count || newOrder.sorted() != (0 until count).toList()) {
                return@editDocument false
            }
            val extracted = newOrder.map { doc.getPage(it) }
            repeat(count) { doc.pages.remove(0) }
            extracted.forEach { doc.addPage(it) }
            true
        }
    }
}
