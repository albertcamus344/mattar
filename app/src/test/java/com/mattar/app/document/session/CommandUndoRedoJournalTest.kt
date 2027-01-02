package com.mattar.app.document.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class CommandUndoRedoJournalTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class MockCommand(
        override val label: String,
        override val pageIndex: Int? = null,
        override val id: String = java.util.UUID.randomUUID().toString(),
        override val timestamp: Long = System.currentTimeMillis(),
    ) : EditCommand {
        override suspend fun execute(workingPdfFile: File): Boolean = true

        override suspend fun undo(workingPdfFile: File): Boolean = true
    }

    @Test
    fun testPushUndoRedoCycle() = runBlocking {
        val sessionDir = tempFolder.newFolder("session1")
        val workingPdf = tempFolder.newFile("working1.pdf")
        val journal = CommandUndoRedoJournal(sessionDir, maxSteps = 10)

        assertFalse(journal.canUndo)
        assertFalse(journal.canRedo)
        assertEquals(0, journal.undoCount)

        val cmd1 = MockCommand("Edit text")
        val cmd2 = MockCommand("Rotate page")

        journal.pushCommand(cmd1)
        assertTrue(journal.canUndo)
        assertFalse(journal.canRedo)
        assertEquals(1, journal.undoCount)
        assertTrue("journal.json should be persisted for crash recovery", File(sessionDir, "journal.json").exists())

        journal.pushCommand(cmd2)
        assertEquals(2, journal.undoCount)

        // Undo cmd2
        val undone1 = journal.undo(workingPdf)
        assertNotNull(undone1)
        assertEquals(cmd2.id, undone1?.id)
        assertEquals("Rotate page", undone1?.label)
        assertEquals(1, journal.undoCount)
        assertTrue(journal.canUndo)
        assertTrue(journal.canRedo)

        // Redo cmd2
        val redone1 = journal.redo(workingPdf)
        assertNotNull(redone1)
        assertEquals(cmd2.id, redone1?.id)
        assertEquals("Rotate page", redone1?.label)
        assertEquals(2, journal.undoCount)
        assertFalse(journal.canRedo)

        // Push new command clears redo stack
        journal.undo(workingPdf) // un-does cmd2
        assertTrue(journal.canRedo)
        val cmd3 = MockCommand("Delete page")
        journal.pushCommand(cmd3)
        assertFalse(journal.canRedo)
        assertEquals(2, journal.undoCount)
        assertTrue("journal.json should be persisted for crash recovery", File(sessionDir, "journal.json").exists())
    }

    @Test
    fun testMaxStepsCapping() = runBlocking {
        val sessionDir = tempFolder.newFolder("session2")
        val workingPdf = tempFolder.newFile("working2.pdf")
        val journal = CommandUndoRedoJournal(sessionDir, maxSteps = 3)

        for (i in 1..5) {
            journal.pushCommand(MockCommand("Step $i"))
        }

        // Capped to 3 steps
        assertEquals(3, journal.undoCount)

        val u1 = journal.undo(workingPdf)
        assertEquals("Step 5", u1?.label)
        val u2 = journal.undo(workingPdf)
        assertEquals("Step 4", u2?.label)
        val u3 = journal.undo(workingPdf)
        assertEquals("Step 3", u3?.label)
        assertNull(journal.undo(workingPdf))
    }

    @Test
    fun testReadRecoveryInfoPopulatesLastEditLabel() = runBlocking {
        val sessionDir = tempFolder.newFolder("session_recovery_label")
        val workingPdf = tempFolder.newFile("working_recovery.pdf")
        val journal = CommandUndoRedoJournal(sessionDir, maxSteps = 10)
        journal.setSessionContext("doc-recovery-1", workingPdf.absolutePath)

        // Empty undo stack returns null
        assertNull(journal.readRecoveryInfo())

        journal.pushCommand(MockCommand("Highlight text"))
        journal.pushCommand(MockCommand("Crop page 2"))

        val info = journal.readRecoveryInfo()
        assertNotNull(info)
        assertEquals("doc-recovery-1", info?.documentId)
        assertEquals(workingPdf.absolutePath, info?.workingPdfPath)
        assertEquals(2, info?.editCount)
        assertEquals("Crop page 2", info?.lastEditLabel)
    }

    @Test
    fun undoPropagatesCancellationWithoutCorruptingStacks() = runBlocking {
        val sessionDir = tempFolder.newFolder("session_cancel_undo")
        val workingPdf = tempFolder.newFile("working_cancel_undo.pdf")
        val journal = CommandUndoRedoJournal(sessionDir, maxSteps = 10)
        val cancellation = CancellationException("undo cancelled")
        val cmd = object : EditCommand {
            override val id = "cancel-undo-cmd"
            override val label = "Cancel undo"
            override val pageIndex: Int? = 0
            override val timestamp = 1L

            override suspend fun execute(workingPdfFile: File): Boolean = true

            override suspend fun undo(workingPdfFile: File): Boolean = throw cancellation
        }
        journal.pushCommand(cmd)

        try {
            journal.undo(workingPdf)
            fail("Expected CancellationException to propagate from undo")
        } catch (caught: CancellationException) {
            assertSame(cancellation, caught)
        }

        assertTrue(journal.canUndo)
        assertFalse(journal.canRedo)
        assertEquals(1, journal.undoCount)
    }

    @Test
    fun redoPropagatesCancellationWithoutCorruptingStacks() = runBlocking {
        val sessionDir = tempFolder.newFolder("session_cancel_redo")
        val workingPdf = tempFolder.newFile("working_cancel_redo.pdf")
        val journal = CommandUndoRedoJournal(sessionDir, maxSteps = 10)
        val cancellation = CancellationException("redo cancelled")
        val cmd = object : EditCommand {
            override val id = "cancel-redo-cmd"
            override val label = "Cancel redo"
            override val pageIndex: Int? = 0
            override val timestamp = 1L

            override suspend fun execute(workingPdfFile: File): Boolean = throw cancellation

            override suspend fun undo(workingPdfFile: File): Boolean = true
        }
        journal.pushCommand(cmd)
        assertNotNull(journal.undo(workingPdf))
        assertFalse(journal.canUndo)
        assertTrue(journal.canRedo)

        try {
            journal.redo(workingPdf)
            fail("Expected CancellationException to propagate from redo")
        } catch (caught: CancellationException) {
            assertSame(cancellation, caught)
        }

        assertFalse(journal.canUndo)
        assertTrue(journal.canRedo)
        assertEquals(0, journal.undoCount)
    }
}
