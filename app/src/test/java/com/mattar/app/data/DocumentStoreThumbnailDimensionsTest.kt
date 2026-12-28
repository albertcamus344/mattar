package com.mattar.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentStoreThumbnailDimensionsTest {
    @Test
    fun returnsNullForZeroOrNegativePageDimensions() {
        assertNull(DocumentStore.computeThumbnailDimensions(0, 792))
        assertNull(DocumentStore.computeThumbnailDimensions(612, 0))
        assertNull(DocumentStore.computeThumbnailDimensions(0, 0))
        assertNull(DocumentStore.computeThumbnailDimensions(-1, 792))
        assertNull(DocumentStore.computeThumbnailDimensions(612, -10))
        assertNull(DocumentStore.computeThumbnailDimensions(-100, -100))
        assertNull(DocumentStore.computeThumbnailDimensions(Int.MIN_VALUE, 100))
        assertNull(DocumentStore.computeThumbnailDimensions(100, Int.MIN_VALUE))
    }

    @Test
    fun returnsNullForNonPositiveBounds() {
        assertNull(DocumentStore.computeThumbnailDimensions(612, 792, maxWidth = 0, maxHeight = 440))
        assertNull(DocumentStore.computeThumbnailDimensions(612, 792, maxWidth = 220, maxHeight = 0))
        assertNull(DocumentStore.computeThumbnailDimensions(612, 792, maxWidth = -10, maxHeight = 440))
        assertNull(DocumentStore.computeThumbnailDimensions(612, 792, maxWidth = 220, maxHeight = -10))
    }

    @Test
    fun boundsExtremeTallPagesWithinMaxHeightAndMemoryBudget() {
        val maxArgbBytes = DocumentStore.THUMBNAIL_MAX_WIDTH.toLong() * DocumentStore.THUMBNAIL_MAX_HEIGHT.toLong() * 4L

        for ((width, height) in listOf(1 to 14_400, 1 to 500, 1 to Int.MAX_VALUE)) {
            val dims = DocumentStore.computeThumbnailDimensions(width, height)
            assertNotNull("Expected valid dimensions for ${width}x$height", dims)
            val (targetW, targetH) = dims!!
            assertEquals("Expected minimum 1px width for ${width}x$height", 1, targetW)
            assertEquals("Expected capped height for ${width}x$height", DocumentStore.THUMBNAIL_MAX_HEIGHT, targetH)
            assertTrue(targetW.toLong() * targetH.toLong() * 4L <= maxArgbBytes)
        }
    }

    @Test
    fun boundsExtremeWidePagesWithinMaxWidthAndMemoryBudget() {
        val maxArgbBytes = DocumentStore.THUMBNAIL_MAX_WIDTH.toLong() * DocumentStore.THUMBNAIL_MAX_HEIGHT.toLong() * 4L

        for ((width, height) in listOf(14_400 to 1, Int.MAX_VALUE to 1)) {
            val dims = DocumentStore.computeThumbnailDimensions(width, height)
            assertNotNull("Expected valid dimensions for ${width}x$height", dims)
            val (targetW, targetH) = dims!!
            assertEquals("Expected capped width for ${width}x$height", DocumentStore.THUMBNAIL_MAX_WIDTH, targetW)
            assertEquals("Expected minimum 1px height for ${width}x$height", 1, targetH)
            assertTrue(targetW.toLong() * targetH.toLong() * 4L <= maxArgbBytes)
        }
    }

    @Test
    fun preservesStandardLetterAndA4AspectRatiosAt220pxWidth() {
        // US Letter portrait (612 x 792) and landscape (792 x 612)
        assertEquals(220 to 285, DocumentStore.computeThumbnailDimensions(612, 792))
        assertEquals(220 to 170, DocumentStore.computeThumbnailDimensions(792, 612))

        // ISO A4 portrait (595 x 842) and landscape (842 x 595)
        assertEquals(220 to 311, DocumentStore.computeThumbnailDimensions(595, 842))
        assertEquals(220 to 155, DocumentStore.computeThumbnailDimensions(842, 595))
    }

    @Test
    fun handlesLargeSquareAndIntMaxSquareWithoutOverflow() {
        assertEquals(220 to 220, DocumentStore.computeThumbnailDimensions(10_000, 10_000))
        assertEquals(220 to 220, DocumentStore.computeThumbnailDimensions(Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
