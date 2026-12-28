package com.mattar.app.features.viewer.viewport

import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.model.PdfTextBlock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InSessionTextUndoTest {
    private fun sampleBlock(id: String = "b1", text: String = "Hello"): PdfTextBlock = PdfTextBlock(
        id = id,
        pageIndex = 0,
        text = text,
        x = 40f,
        y = 80f,
        width = 240f,
        height = 24f,
        fontSize = 14f,
        fontName = "Helvetica",
        lineCount = 1,
    )

    @Test
    fun inSessionHistory_coalescesRapidTypingAndBreaksOnWordBoundaryOrPause() {
        var now = 1_000L
        val history = InSessionTextHistory(
            maxEntries = 50,
            coalesceWindowMs = 800L,
            nowMs = { now },
        )
        val fmt = TextFormattingState(fontSize = 14f)

        // Rapidly type "Hi" -> coalesced into a single undo entry back to ""
        history.recordBeforeTextChange(TextEditSnapshot("", 0, null, fmt), "H")
        now += 120L
        history.recordBeforeTextChange(TextEditSnapshot("H", 1, null, fmt), "Hi")
        assertTrue(history.canUndo)

        // Space crosses word boundary -> starts a new undo step
        now += 100L
        history.recordBeforeTextChange(TextEditSnapshot("Hi", 2, null, fmt), "Hi ")

        // Pause > 800ms -> starts another undo step
        now += 1_000L
        history.recordBeforeTextChange(TextEditSnapshot("Hi ", 3, null, fmt), "Hi t")

        // Undo walks back cleanly (3 steps: "Hi " -> "Hi" -> "") and populates redo stack
        val u1 = history.undo(TextEditSnapshot("Hi t", 4, null, fmt))
        assertEquals("Hi ", u1?.text)
        assertTrue(history.canRedo)

        val r1 = history.redo(u1!!)
        assertEquals("Hi t", r1?.text)

        val step1 = history.undo(r1!!)
        assertEquals("Hi ", step1?.text)
        val step2 = history.undo(step1!!)
        assertEquals("Hi", step2?.text)
        val step3 = history.undo(step2!!)
        assertEquals("", step3?.text)
        assertFalse(history.canUndo)
    }

    @Test
    fun inSessionHistory_formattingChangeIsDistinctAndEnforcesMaxEntries() {
        var now = 100L
        val history = InSessionTextHistory(
            maxEntries = 50,
            coalesceWindowMs = 800L,
            nowMs = { now },
        )
        val fmt = TextFormattingState(fontSize = 14f, isBold = false)
        val boldFmt = fmt.copy(isBold = true)

        repeat(60) { i ->
            now += 1_000L
            history.recordBeforeTextChange(
                before = TextEditSnapshot("t$i", i, null, fmt),
                afterText = "t${i + 1}",
            )
        }

        history.recordBeforeFormattingChange(TextEditSnapshot("t60", 3, null, fmt))

        val undone = history.undo(TextEditSnapshot("t60", 3, null, boldFmt))
        assertNotNull(undone)
        assertEquals(false, undone?.formatting?.isBold)

        // Remaining undo steps should be capped at maxEntries - 1 = 49
        var remaining = 0
        var cursor = undone!!
        while (history.canUndo) {
            cursor = history.undo(cursor)!!
            remaining++
        }
        assertEquals(49, remaining)
    }

    @Test
    fun coordinator_undoRedoInSessionRestoresTextFormattingAndClearsOnCommitOrDiscard() = runTest {
        var committedText: String? = null
        val block = sampleBlock(text = "Alpha")
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(block) },
            onCommitText = { _, text, _, _, _ ->
                committedText = text
                true
            },
        )

        coordinator.selectText(block, startInPlaceEditing = true)
        assertFalse(coordinator.selectionSummary.value.canUndoInSession)
        assertFalse(coordinator.selectionSummary.value.canRedoInSession)

        // Edit text and toggle bold
        coordinator.updateLiveText("Alpha Beta")
        assertTrue(coordinator.selectionSummary.value.canUndoInSession)
        val summaryAfterFirstEdit = coordinator.selectionSummary.value

        // Subsequent keystroke keeps selectionSummary identical (no root/sibling recomposition)
        coordinator.updateLiveText("Alpha Beta!")
        assertEquals(summaryAfterFirstEdit, coordinator.selectionSummary.value)

        val boldFmt = (coordinator.selectionState.value.formatting ?: block.defaultFormatting()).copy(isBold = true)
        coordinator.updateFormatting(boldFmt)
        assertTrue(coordinator.selectionState.value.formatting?.isBold == true)

        val revBeforeUndo = coordinator.selectionState.value.externalEditRevision
        assertTrue(coordinator.undoInSession())
        assertEquals(false, coordinator.selectionState.value.formatting?.isBold)
        assertTrue(coordinator.selectionState.value.externalEditRevision > revBeforeUndo)
        assertTrue(coordinator.selectionSummary.value.canRedoInSession)

        // Redo restores bold formatting
        assertTrue(coordinator.redoInSession())
        assertEquals(true, coordinator.selectionState.value.formatting?.isBold)

        // Commit clears local history
        assertTrue(coordinator.finishEditing().await())
        assertEquals("Alpha Beta!", committedText)
        assertFalse(coordinator.selectionSummary.value.canUndoInSession)
        assertFalse(coordinator.selectionSummary.value.canRedoInSession)

        // Discard also clears local history
        coordinator.selectText(block, startInPlaceEditing = true)
        coordinator.updateLiveText("Temp edit")
        assertTrue(coordinator.selectionSummary.value.canUndoInSession)
        coordinator.discardEditing()
        assertFalse(coordinator.selectionSummary.value.canUndoInSession)
        assertNull(coordinator.selectionSummary.value.selectedText)
    }
}
