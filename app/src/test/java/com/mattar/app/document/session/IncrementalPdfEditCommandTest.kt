package com.mattar.app.document.session

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IncrementalPdfEditCommandTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun undoAndRedoRestoreEveryByteAcrossConsecutiveEdits() = runBlocking {
        val base = "%PDF-1.7\noriginal content and resources\n%%EOF\n".encodeToByteArray()
        val first = "first incremental update\n%%EOF\n".encodeToByteArray()
        val second = "second incremental update\n%%EOF\n".encodeToByteArray()
        val work = folder.newFile("working.pdf").apply { writeBytes(base + first + second) }
        val journal = CommandUndoRedoJournal(folder.root)
        val firstDelta = folder.newFile("first.delta").apply { writeBytes(first) }
        val secondDelta = folder.newFile("second.delta").apply { writeBytes(second) }

        journal.pushCommand(IncrementalPdfEditCommand("First", 0, "1", base.size.toLong(), firstDelta))
        journal.pushCommand(IncrementalPdfEditCommand("Second", 0, "2", (base.size + first.size).toLong(), secondDelta))

        assertNotNull(journal.undo(work))
        assertArrayEquals(base + first, work.readBytes())
        assertNotNull(journal.undo(work))
        assertArrayEquals(base, work.readBytes())

        assertNotNull(journal.redo(work))
        assertArrayEquals(base + first, work.readBytes())
        assertNotNull(journal.redo(work))
        assertArrayEquals(base + first + second, work.readBytes())
    }

    @Test
    fun undoLeavesFileIntactWhenTheRevisionDiffers() = runBlocking {
        val work = folder.newFile("working.pdf").apply { writeText("base changed") }
        val delta = folder.newFile("revision.delta").apply { writeText(" correct") }
        val command = IncrementalPdfEditCommand("Edit", 0, "1", 4, delta)

        assertFalse(command.undo(work))
        assertEquals("base changed", work.readText())
    }
}
