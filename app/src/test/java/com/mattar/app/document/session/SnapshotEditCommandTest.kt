package com.mattar.app.document.session

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class SnapshotEditCommandTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun fileKeyOf(file: File): Any? =
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java).fileKey()

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, ".atomic_${UUID.randomUUID()}.pdf")
        temp.writeBytes(bytes)
        movePdfRevision(temp, target)
    }

    @Test
    fun executeSkipsEagerAfterSnapshotAndUndoCapturesHardlinkedAfterSnapshotLazily() = runBlocking {
        val sessionDir = tempFolder.newFolder("snapshots")
        val workDir = tempFolder.newFolder("work")
        val workingPdf = File(workDir, "working.pdf")
        val beforeBytes = "%PDF-1.4\n% before edit\n".toByteArray()
        val afterBytes = "%PDF-1.4\n% after edit with extra bytes\n".toByteArray()
        workingPdf.writeBytes(beforeBytes)

        val cmdId = UUID.randomUUID().toString()
        val command = SnapshotEditCommand(
            label = "Add ink stroke",
            pageIndex = 0,
            snapshotDir = sessionDir,
            forwardMutation = { work ->
                writeAtomically(work, afterBytes)
                true
            },
            id = cmdId,
        )

        assertTrue(command.execute(workingPdf))
        val beforeFile = File(sessionDir, "snapshot_before_$cmdId.pdf")
        val afterFile = File(sessionDir, "snapshot_after_$cmdId.pdf")
        assertTrue("before snapshot must exist after execute", beforeFile.exists())
        assertFalse("after snapshot must not be created eagerly on execute", afterFile.exists())
        assertArrayEquals(afterBytes, workingPdf.readBytes())
        assertArrayEquals(beforeBytes, beforeFile.readBytes())

        val postEditKey = fileKeyOf(workingPdf)
        val beforeKey = fileKeyOf(beforeFile)
        assertNotNull(postEditKey)
        assertNotNull(beforeKey)
        assertNotEquals("working.pdf and beforeSnapshot must point to distinct inodes after mutation", beforeKey, postEditKey)

        // Undo lazily captures afterSnapshot via hardlink and restores beforeSnapshot atomically.
        assertTrue(command.undo(workingPdf))
        assertTrue("after snapshot must be created lazily on undo", afterFile.exists())
        assertEquals("lazy afterSnapshot should share post-edit inode", postEditKey, fileKeyOf(afterFile))
        assertEquals("working.pdf should atomically link to beforeSnapshot inode on undo", beforeKey, fileKeyOf(workingPdf))
        assertArrayEquals(beforeBytes, workingPdf.readBytes())
        assertArrayEquals(afterBytes, afterFile.readBytes())

        // Redo restores afterSnapshot atomically without mutating beforeSnapshot or afterSnapshot.
        assertTrue(command.execute(workingPdf))
        assertEquals("working.pdf should atomically link to afterSnapshot inode on redo", postEditKey, fileKeyOf(workingPdf))
        assertArrayEquals(afterBytes, workingPdf.readBytes())
        assertArrayEquals(beforeBytes, beforeFile.readBytes())
        assertArrayEquals(afterBytes, afterFile.readBytes())

        // Repeated undo/redo continues to preserve both snapshots intact.
        assertTrue(command.undo(workingPdf))
        assertArrayEquals(beforeBytes, workingPdf.readBytes())
        assertArrayEquals(afterBytes, afterFile.readBytes())
    }

    @Test
    fun linkOrCopyAndAtomicRestoreFallBackToCopyWithoutMutatingExistingInodes() {
        val sessionDir = tempFolder.newFolder("snapshots_fallback")
        val workDir = tempFolder.newFolder("work_fallback")
        val workingPdf = File(workDir, "working.pdf")
        val v1Bytes = "%PDF-1.4\n% version 1\n".toByteArray()
        val v2Bytes = "%PDF-1.4\n% version 2\n".toByteArray()
        workingPdf.writeBytes(v1Bytes)

        val beforeSnapshot = File(sessionDir, "snapshot_before_fallback.pdf")
        linkOrCopyPdfSnapshot(workingPdf, beforeSnapshot) { _, _ ->
            throw UnsupportedOperationException("Hardlinks blocked")
        }
        assertTrue(beforeSnapshot.exists())
        assertArrayEquals(v1Bytes, beforeSnapshot.readBytes())
        assertNotEquals(fileKeyOf(workingPdf), fileKeyOf(beforeSnapshot))

        // Simulate an edit and a hardlinked afterSnapshot pointing to v2's inode.
        writeAtomically(workingPdf, v2Bytes)
        val afterSnapshot = File(sessionDir, "snapshot_after_fallback.pdf")
        linkOrCopyPdfSnapshot(workingPdf, afterSnapshot)
        val v2Key = fileKeyOf(workingPdf)
        assertEquals(v2Key, fileKeyOf(afterSnapshot))

        // Even when hardlinks fail during restore, atomic move replaces workingPdf with a new inode
        // instead of overwriting v2's inode in place, so afterSnapshot stays intact.
        restorePdfSnapshotAtomically(beforeSnapshot, workingPdf) { _, _ ->
            throw UnsupportedOperationException("Hardlinks blocked")
        }
        assertArrayEquals(v1Bytes, workingPdf.readBytes())
        assertNotEquals("Restore must not overwrite existing inode in place", v2Key, fileKeyOf(workingPdf))
        assertArrayEquals("Existing hardlinked afterSnapshot must remain uncorrupted", v2Bytes, afterSnapshot.readBytes())
    }

    @Test
    fun lazyAfterSnapshotsDoubleUndoCapacityUnderJournalByteBudget() = runBlocking {
        val payloadSize = 512 * 1024 // 512 KB per revision
        val budgetBytes = payloadSize * 4L + (64 * 1024L) // Fits 4 single snapshots, only 2 double snapshots

        val lazySessionDir = tempFolder.newFolder("lazy_budget_session")
        val lazyWorkDir = tempFolder.newFolder("lazy_budget_work")
        val lazyWork = File(lazyWorkDir, "working.pdf")
        val revisions = (0..4).map { idx ->
            ByteArray(payloadSize) { ((idx + 1) * 31 + it).toByte() }
        }
        lazyWork.writeBytes(revisions[0])

        val lazyJournal = CommandUndoRedoJournal(
            sessionDir = lazySessionDir,
            maxSteps = 25,
            maxSnapshotBytes = budgetBytes,
        )

        for (step in 1..4) {
            val cmdId = "lazy-$step"
            val before = File(lazySessionDir, "snapshot_before_$cmdId.pdf")
            linkOrCopyPdfSnapshot(lazyWork, before)
            writeAtomically(lazyWork, revisions[step])
            lazyJournal.pushCommand(
                SnapshotEditCommand(
                    label = "Lazy edit $step",
                    pageIndex = 0,
                    snapshotDir = lazySessionDir,
                    initialBeforeSnapshot = before,
                    initialAfterSnapshot = null,
                    id = cmdId,
                ),
            )
        }

        val lazySnapshotFiles = lazySessionDir.listFiles()?.filter { it.name.endsWith(".pdf") }.orEmpty()
        assertEquals("Only 4 before-snapshots should exist before undo", 4, lazySnapshotFiles.size)
        assertTrue(lazySnapshotFiles.none { it.name.startsWith("snapshot_after_") })
        assertEquals("All 4 lazy edits must fit within the snapshot budget", 4, lazyJournal.undoCount)
        assertTrue(
            "Lazy storage bytes should be ~1x payload per step",
            lazyJournal.totalUndoStorageBytes() <= budgetBytes,
        )

        // Compare against eager before+after snapshots under the exact same budget.
        val eagerSessionDir = tempFolder.newFolder("eager_budget_session")
        val eagerWorkDir = tempFolder.newFolder("eager_budget_work")
        val eagerWork = File(eagerWorkDir, "working.pdf")
        eagerWork.writeBytes(revisions[0])

        val eagerJournal = CommandUndoRedoJournal(
            sessionDir = eagerSessionDir,
            maxSteps = 25,
            maxSnapshotBytes = budgetBytes,
        )

        for (step in 1..4) {
            val cmdId = "eager-$step"
            val before = File(eagerSessionDir, "snapshot_before_$cmdId.pdf")
            val after = File(eagerSessionDir, "snapshot_after_$cmdId.pdf")
            eagerWork.copyTo(before, overwrite = true)
            writeAtomically(eagerWork, revisions[step])
            eagerWork.copyTo(after, overwrite = true)
            eagerJournal.pushCommand(
                SnapshotEditCommand(
                    label = "Eager edit $step",
                    pageIndex = 0,
                    snapshotDir = eagerSessionDir,
                    initialBeforeSnapshot = before,
                    initialAfterSnapshot = after,
                    id = cmdId,
                ),
            )
        }

        assertEquals("Eager before+after snapshots can only retain 2 edits under same budget", 2, eagerJournal.undoCount)
        assertEquals("Lazy snapshots must double retained undo steps", eagerJournal.undoCount * 2, lazyJournal.undoCount)

        // Verify all 4 lazy edits undo cleanly back to the original bytes.
        for (expectedRev in 3 downTo 0) {
            assertNotNull(lazyJournal.undo(lazyWork))
            assertArrayEquals(revisions[expectedRev], lazyWork.readBytes())
        }
    }
}
