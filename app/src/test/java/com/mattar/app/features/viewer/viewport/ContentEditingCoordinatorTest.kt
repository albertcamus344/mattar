package com.mattar.app.features.viewer.viewport

import com.mattar.app.features.viewer.editor.TextFormattingState
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextRun
import com.mattar.app.model.PdfTextStyle
import com.mattar.app.pdf.InlineStyleOp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ContentEditingCoordinatorTest {
    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private val sampleTextBlock = PdfTextBlock(
        id = "txt-1",
        pageIndex = 0,
        text = "Hello Sample Text",
        x = 50f,
        y = 100f,
        width = 200f,
        height = 20f,
        fontSize = 14f,
        fontName = "Helvetica",
        lineCount = 1,
    )

    private val sampleImageBlock = PdfImageBlock(
        id = "img-1",
        pageIndex = 0,
        resourceName = "Im1",
        x = 100f,
        y = 200f,
        width = 150f,
        height = 150f,
    )

    @Test
    fun testSelectTextStartsInPlaceEditing() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
            imageBlocksProvider = { listOf(sampleImageBlock) },
        )

        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        val selection = coordinator.selectionState.value

        assertEquals(sampleTextBlock, selection.selectedText)
        assertTrue(selection.isEditingInPlace)
        assertEquals(sampleTextBlock.text.length, selection.caretIndex)
        assertNull(selection.selectedImage)
    }

    @Test
    fun testSelectTextNullCancelsEditing() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )

        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        assertTrue(coordinator.selectionState.value.isEditingInPlace)

        coordinator.selectText(null)
        val selection = coordinator.selectionState.value
        assertNull(selection.selectedText)
        assertFalse(selection.isEditingInPlace)
    }

    @Test
    fun testSelectImageClearsTextSelection() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
            imageBlocksProvider = { listOf(sampleImageBlock) },
        )

        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.selectImage(sampleImageBlock)

        val selection = coordinator.selectionState.value
        assertEquals(sampleImageBlock, selection.selectedImage)
        assertNull(selection.selectedText)
        assertFalse(selection.isEditingInPlace)
    }

    @Test
    fun testUpdateCaretIndexClamping() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )

        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateSelection(5, 5)
        assertEquals(5, coordinator.selectionState.value.caretIndex)

        // Beyond length clamped
        coordinator.updateSelection(999, 999)
        assertEquals(sampleTextBlock.text.length, coordinator.selectionState.value.caretIndex)

        // Negative clamped
        coordinator.updateSelection(-10, -10)
        assertEquals(0, coordinator.selectionState.value.caretIndex)
    }

    @Test
    fun testCommitInPlaceTextInvokesCallbackAndCancelsEditing() = runTest(testDispatcher) {
        var committedText: String? = null
        var committedFormatting: com.mattar.app.features.viewer.editor.TextFormattingState? = null
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(sampleTextBlock) },
            onCommitText = { block, newText, formatting, _, _ ->
                committedText = newText
                committedFormatting = formatting
                true
            },
        )

        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        val formatting = sampleTextBlock.defaultFormatting().copy(isBold = true)
        val success = coordinator.commitInPlaceText(sampleTextBlock, "Modified Content", formatting)

        assertTrue(success)
        assertEquals("Modified Content", committedText)
        assertTrue(committedFormatting?.isBold == true)
        assertNull(coordinator.selectionState.value.selectedText)
        assertFalse(coordinator.selectionState.value.isEditingInPlace)
    }

    @Test
    fun testLiveTextAndFormattingAreTracked() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )

        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        assertEquals(sampleTextBlock.text, coordinator.selectionState.value.liveText)
        assertEquals(sampleTextBlock.fontSize, coordinator.selectionState.value.formatting?.fontSize)

        coordinator.updateLiveText("Hello Sample Text!")
        coordinator.updateSelection(999, 999)
        assertEquals("Hello Sample Text!", coordinator.selectionState.value.liveText)
        assertEquals("Hello Sample Text!".length, coordinator.selectionState.value.caretIndex)

        val formatting = coordinator.selectionState.value.formatting!!.copy(isItalic = true)
        coordinator.updateFormatting(formatting)
        assertTrue(coordinator.selectionState.value.formatting?.isItalic == true)
    }

    @Test
    fun finishEditingCommitsLiveTextAndSkipsUnchangedBoxes() = runTest(testDispatcher) {
        val commits = mutableListOf<String>()
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(sampleTextBlock) },
            onCommitText = { _, text, _, _, _ ->
                commits += text
                true
            },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        assertTrue(coordinator.finishEditing().await())
        assertTrue("Unchanged box: no commit", commits.isEmpty())
        assertFalse(coordinator.selectionState.value.isEditingInPlace)

        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateLiveText("Hello Sample Text!")
        assertTrue(coordinator.finishEditing().await())
        assertEquals(listOf("Hello Sample Text!"), commits)
    }

    @Test
    fun commitsRunOneAtATimeInCallOrder() = runTest(testDispatcher) {
        val other = sampleTextBlock.copy(id = "txt-2", y = 160f, text = "Second box")
        val events = mutableListOf<String>()
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(sampleTextBlock, other) },
            onCommitText = { block, _, _, _, _ ->
                events += "start ${block.id}"
                kotlinx.coroutines.delay(100)
                events += "end ${block.id}"
                true
            },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateLiveText("Edited first")
        val first = coordinator.finishEditing()
        // The user moves straight to the second box and finishes it while the first is saving.
        coordinator.selectText(other, startInPlaceEditing = true)
        coordinator.updateLiveText("Edited second")
        val second = coordinator.finishEditing()
        assertTrue(first.await() && second.await())
        assertEquals(listOf("start txt-1", "end txt-1", "start txt-2", "end txt-2"), events)
    }

    @Test
    fun selectionKeepsAnchorAndCaret() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        // A backward selection: anchor 10, caret 6.
        coordinator.updateSelection(10, 6)
        val state = coordinator.selectionState.value
        assertEquals(6..10, state.selectionRange)
        assertEquals(6, state.caretIndex)
    }

    @Test
    fun typingInTheNextBoxSurvivesTheReloadAfterACommit() = runTest(testDispatcher) {
        val other = sampleTextBlock.copy(id = "txt-2", y = 160f, text = "Second box")
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(sampleTextBlock, other) },
            onCommitText = { _, _, _, _, _ -> true },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateLiveText("Edited first")
        val pending = coordinator.finishEditing()
        coordinator.selectText(other, startInPlaceEditing = true)
        coordinator.updateLiveText("Second box, typed")
        pending.await()
        // The reload after the first commit re-extracts the page; the second box is unchanged.
        coordinator.onDocumentVersionChanged(listOf(sampleTextBlock.copy(text = "Edited first"), other))
        val state = coordinator.selectionState.value
        assertTrue(state.isEditingInPlace)
        assertEquals("Second box, typed", state.liveText)
    }

    @Test
    fun testCancelEditingResetsState() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )

        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.cancelEditing()

        val state = coordinator.selectionState.value
        assertNull(state.selectedText)
        assertNull(state.selectedImage)
        assertFalse(state.isEditingInPlace)
    }

    @Test
    fun commitPendingAndSave_awaitsInFlightEditBeforeDirtyCheckAndSave() = runTest(testDispatcher) {
        var dirty = false
        val events = mutableListOf<String>()
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(sampleTextBlock) },
            onCommitText = { _, text, _, _, _ ->
                events += "commit_start:$text"
                kotlinx.coroutines.delay(50)
                dirty = true
                events += "commit_end:$text"
                true
            },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateLiveText("Updated while active")

        val result = commitPendingAndSave(
            coordinator = coordinator,
            isDirty = { dirty },
            saveDocument = {
                events += "save:dirty=$dirty"
                dirty = false
                true
            },
        )
        assertEquals(OrderedSaveResult.Saved, result)
        assertEquals(
            listOf(
                "commit_start:Updated while active",
                "commit_end:Updated while active",
                "save:dirty=true",
            ),
            events,
        )
        assertFalse(dirty)
    }

    @Test
    fun commitPendingAndSave_handlesCommitAndSaveFailuresWithRetryPreservingEdits() = runTest(testDispatcher) {
        var failCommit = true
        var failSave = true
        var dirty = false
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(sampleTextBlock) },
            onCommitText = { _, _, _, _, _ ->
                if (failCommit) {
                    false
                } else {
                    dirty = true
                    true
                }
            },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateLiveText("Important unsaved edit")

        // 1. Commit fails: must preserve liveText & active editing, must NOT save.
        var saveCalled = false
        val r1 = commitPendingAndSave(
            coordinator = coordinator,
            isDirty = { dirty },
            saveDocument = {
                saveCalled = true
                true
            },
        )
        assertEquals(OrderedSaveResult.CommitFailed, r1)
        assertFalse(saveCalled)
        assertTrue(coordinator.selectionState.value.isEditingInPlace)
        assertEquals("Important unsaved edit", coordinator.selectionState.value.liveText)

        // 2. Retry commit succeeds, Save fails: dirty must stay true for retry.
        failCommit = false
        val r2 = commitPendingAndSave(
            coordinator = coordinator,
            isDirty = { dirty },
            saveDocument = { !failSave },
        )
        assertEquals(OrderedSaveResult.SaveFailed, r2)
        assertTrue(dirty)

        // 3. Retry Save succeeds (no duplicate commit): saves working copy cleanly.
        failSave = false
        val r3 = commitPendingAndSave(
            coordinator = coordinator,
            isDirty = { dirty },
            saveDocument = {
                dirty = false
                true
            },
        )
        assertEquals(OrderedSaveResult.Saved, r3)
        assertFalse(dirty)
    }

    @Test
    fun reselectMoved_retainsSelectionAfterWidthResizeAndLeftHandleShift() = runTest(testDispatcher) {
        val focusedLine = PdfTextBlock(
            id = "p0_text_8_L0",
            pageIndex = 0,
            text = "Right column text remains isolated during",
            x = 326f,
            y = 110f,
            width = 234f,
            height = 15f,
            fontSize = 12f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val reloaded = focusedLine.copy(
            id = "p0_text_9",
            text = "Right column text remains\nisolated during",
            x = 366f,
            width = 194f,
            height = 30f,
            lineCount = 2,
        )
        var currentBlocks = listOf(focusedLine)
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { currentBlocks },
            onMoveText = { _, _, _ -> true },
            onResizeTextWidth = { _, _ ->
                currentBlocks = listOf(reloaded)
                true
            },
        )
        coordinator.selectText(focusedLine, startInPlaceEditing = false)

        val ok = coordinator.resizeTextWidthFromLeft(focusedLine, deltaXPt = 40f, newWidthPt = 194f)
        assertTrue(ok)
        coordinator.onDocumentVersionChanged(currentBlocks)

        val selected = coordinator.selectionState.value.selectedText
        assertEquals("p0_text_9", selected?.id)
        assertFalse(coordinator.selectionState.value.isEditingInPlace)
    }

    @Test
    fun reselectMoved_survivesVersionReloadInsideResizeCallback() = runTest(testDispatcher) {
        val focusedLine = PdfTextBlock(
            id = "p0_text_8",
            pageIndex = 0,
            text = "Right column text remains isolated during",
            x = 326f,
            y = 110f,
            width = 234f,
            height = 15f,
            fontSize = 12f,
            fontName = "Helvetica",
            lineCount = 1,
        )
        val reloaded = focusedLine.copy(
            id = "p0_text_9",
            text = "Right column text remains\nisolated during",
            width = 180f,
            height = 30f,
            lineCount = 2,
        )
        var currentBlocks = listOf(focusedLine)
        lateinit var coordinator: DefaultContentEditingCoordinator
        coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { currentBlocks },
            onResizeTextWidth = { _, _ ->
                currentBlocks = listOf(reloaded)
                // Simulate StateFlow editor.version reload firing before resizeTextWidth returns.
                coordinator.onDocumentVersionChanged(currentBlocks)
                true
            },
        )
        coordinator.selectText(focusedLine, startInPlaceEditing = false)

        assertTrue(coordinator.resizeTextWidth(focusedLine, newWidthPt = 180f))
        assertEquals("p0_text_9", coordinator.selectionState.value.selectedText?.id)
        assertFalse(coordinator.selectionState.value.isEditingInPlace)
    }

    // ---------------------------------------------------------------------------------------------
    // Per-range inline style tracking across selection and text changes.
    // ---------------------------------------------------------------------------------------------

    @Test
    fun inlineStyleOpsRecordedOnSubRangeFormattingChange() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateSelection(0, 5) // "Hello"
        coordinator.updateFormatting(
            coordinator.selectionState.value.formatting!!.copy(isBold = true, isUnderline = true),
        )
        val ops = coordinator.selectionState.value.inlineStyleOps
        assertEquals(1, ops.size)
        assertEquals(0, ops[0].startChar)
        assertEquals(5, ops[0].endChar)
        assertEquals(true, ops[0].bold)
        assertEquals(true, ops[0].underline)
    }

    @Test
    fun inlineStyleOpsToggleOnThenOffResolvesToExplicitFalse() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateSelection(0, 5)
        coordinator.updateFormatting(
            coordinator.selectionState.value.formatting!!.copy(isUnderline = true),
        )
        coordinator.updateFormatting(
            coordinator.selectionState.value.formatting!!.copy(isUnderline = false),
        )
        // Toggling on then off emits an explicit false op; chronological resolution yields false.
        val ops = coordinator.selectionState.value.inlineStyleOps
        assertEquals(2, ops.size)
        assertEquals(true, ops[0].underline)
        assertEquals(false, ops[1].underline)
    }

    @Test
    fun multipleNonOverlappingInlineStyleOpsAreRecorded() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateSelection(0, 5)
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = true))
        coordinator.updateSelection(6, 17)
        coordinator.updateFormatting(
            coordinator.selectionState.value.formatting!!.copy(isItalic = true, isStrikethrough = true),
        )
        val ops = coordinator.selectionState.value.inlineStyleOps
        assertEquals(2, ops.size)
        assertEquals(0, ops[0].startChar)
        assertEquals(5, ops[0].endChar)
        assertEquals(true, ops[0].bold)
        assertEquals(6, ops[1].startChar)
        assertEquals(17, ops[1].endChar)
        assertEquals(true, ops[1].italic)
        assertEquals(true, ops[1].strikethrough)
    }

    @Test
    fun finishEditingCommitsInlineStyleOpsToCallback() = runTest(testDispatcher) {
        var committedOps: List<InlineStyleOp>? = null
        var committedRange: IntRange? = null
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(sampleTextBlock) },
            onCommitText = { _, _, _, range, ops ->
                committedOps = ops
                committedRange = range
                true
            },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateSelection(0, 5)
        coordinator.updateFormatting(
            coordinator.selectionState.value.formatting!!.copy(isBold = true, highlightColor = 0xFFFFFF00.toInt()),
        )
        assertTrue(coordinator.finishEditing().await())
        assertNotNull(committedOps)
        assertEquals(1, committedOps!!.size)
        assertEquals(true, committedOps[0].bold)
        assertEquals(0xFFFFFF00.toInt(), committedOps[0].highlightColor)
        assertEquals(0..5, committedRange)
    }

    @Test
    fun hasUnsavedChangesDetectsAllFormattingFields() {
        val block = sampleTextBlock.copy(
            isUnderline = true,
            isStrikethrough = true,
            highlightColorArgb = 0xFFFFFF00.toInt(),
            charSpacingPt = 1.5f,
            leadingPt = 21f,
        )
        val def = block.defaultFormatting()

        // Display-only `formatting` changes without recorded inlineStyleOps never mark dirty.
        assertFalse(
            ContentSelectionState(
                selectedText = block,
                isEditingInPlace = true,
                liveText = block.text,
                formatting = def,
            ).hasUnsavedChanges(),
        )
        assertFalse(
            ContentSelectionState(
                selectedText = block,
                isEditingInPlace = true,
                liveText = block.text,
                formatting = def.copy(isStrikethrough = false),
            ).hasUnsavedChanges(),
        )

        // Explicit user-initiated format bar edits record inlineStyleOps and mark dirty.
        fun assertExplicitFormattingMarksDirty(transform: (TextFormattingState) -> TextFormattingState) {
            val coordinator = DefaultContentEditingCoordinator(
                scope = testScope,
                textBlocksProvider = { listOf(block) },
            )
            coordinator.selectText(block, startInPlaceEditing = true)
            assertFalse(coordinator.selectionState.value.hasUnsavedChanges())
            coordinator.updateFormatting(transform(coordinator.selectionState.value.formatting!!))
            assertTrue(coordinator.selectionState.value.hasUnsavedChanges())
        }

        assertExplicitFormattingMarksDirty { it.copy(isStrikethrough = false) }
        assertExplicitFormattingMarksDirty { it.copy(highlightColor = null) }
        assertExplicitFormattingMarksDirty { it.copy(letterSpacingPt = 2.0f) }
        assertExplicitFormattingMarksDirty { it.copy(lineSpacingScale = 1.8f) }
        assertExplicitFormattingMarksDirty { it.copy(isUnderline = false) }
        assertExplicitFormattingMarksDirty { it.copy(alignment = com.mattar.app.model.TextAlignment.Center) }
    }

    // ---------------------------------------------------------------------------------------------
    // Range-aware format bar state
    // ---------------------------------------------------------------------------------------------

    @Test
    fun selectingAnotherRangeRefreshesFormattingFromThatRange() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateSelection(0, 5) // "Hello"
        coordinator.updateFormatting(
            coordinator.selectionState.value.formatting!!.copy(isBold = true),
        )
        assertTrue(coordinator.selectionState.value.formatting!!.isBold)

        coordinator.updateSelection(6, 17) // "Sample Text", never bolded
        val formatting = coordinator.selectionState.value.formatting!!
        assertFalse("Format bar must not keep the previous range's bold state", formatting.isBold)
        assertEquals(sampleTextBlock.defaultFormatting().fontSize, formatting.fontSize, 0.001f)
    }

    @Test
    fun selectingUnstyledRangeAfterStyledRangeRecordsOnlyTheNewChange() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateSelection(0, 5)
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = true))

        coordinator.updateSelection(6, 17)
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isItalic = true))

        val ops = coordinator.selectionState.value.inlineStyleOps
        assertEquals(2, ops.size)
        assertEquals(true, ops[0].bold)
        assertNull("Re-selecting plain text must not emit a spurious bold op", ops[1].bold)
        assertEquals(true, ops[1].italic)
    }

    @Test
    fun reselectingStyledRangeRestoresItsRecordedFormatting() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateSelection(0, 5)
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = true))
        coordinator.updateSelection(6, 17)
        assertFalse(coordinator.selectionState.value.formatting!!.isBold)

        coordinator.updateSelection(0, 5)
        assertTrue("Re-selecting a styled range must show its recorded bold", coordinator.selectionState.value.formatting!!.isBold)

        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isItalic = true))
        val last = coordinator.selectionState.value.inlineStyleOps.last()
        assertNull("Toggling italic on an already-bold range must not re-emit bold", last.bold)
        assertEquals(true, last.italic)
    }

    @Test
    fun collapsedCaretKeepsTypingStyleAfterRangeFormatting() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateSelection(0, 5)
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = true))

        coordinator.updateSelection(8, 8)
        assertTrue(
            "Collapsing the caret must keep the current typing style instead of rewriting it",
            coordinator.selectionState.value.formatting!!.isBold,
        )
    }

    @Test
    fun collapsedCaretStyleAfterRangeOpEmitsWholeBlockOpWithoutLeakingRangeStyles() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateSelection(0, 5) // "Hello"
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = true))

        // Collapse the caret, then change a different attribute for the whole block.
        coordinator.updateSelection(8, 8)
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isItalic = true))

        val ops = coordinator.selectionState.value.inlineStyleOps
        assertEquals(2, ops.size)
        val wholeBlock = ops.last()
        assertEquals(0, wholeBlock.startChar)
        assertEquals(Int.MAX_VALUE, wholeBlock.endChar)
        assertEquals("Collapsed-caret styling must not re-emit the earlier range's bold", null, wholeBlock.bold)
        assertEquals(true, wholeBlock.italic)
    }

    @Test
    fun formattingForRangeReplaysOverlappingInlineOpsInOrder() {
        val ops = listOf(
            InlineStyleOp(startChar = 0, endChar = 6, bold = true, colorArgb = 0xFF0000FF.toInt()),
            InlineStyleOp(startChar = 3, endChar = 10, bold = false, italic = true),
            InlineStyleOp(startChar = 8, endChar = 12, bold = true),
        )
        // Range 4..9 overlaps all three; the last op wins for bold.
        val fmt = sampleTextBlock.formattingForRange(4..9, ops)
        assertTrue(fmt.isBold)
        assertTrue(fmt.isItalic)
        assertEquals(0xFF0000FF.toInt(), fmt.color)

        // Range 0..3 only overlaps the first op.
        val first = sampleTextBlock.formattingForRange(0..3, ops)
        assertTrue(first.isBold)
        assertFalse(first.isItalic)
    }

    @Test
    fun hasUnsavedChangesIgnoresMixedStyleIndicator() {
        val def = sampleTextBlock.defaultFormatting()
        assertFalse(
            ContentSelectionState(
                selectedText = sampleTextBlock,
                isEditingInPlace = true,
                liveText = sampleTextBlock.text,
                formatting = def.copy(hasMixedStyles = true),
            ).hasUnsavedChanges(),
        )
    }

    @Test
    fun defaultFormattingPopulatesDecorationFieldsFromBlock() {
        val block = sampleTextBlock.copy(
            isUnderline = true,
            isStrikethrough = true,
            highlightColorArgb = 0xFFFFFF00.toInt(),
            charSpacingPt = 1.5f,
            leadingPt = 21f,
        )
        val fmt = block.defaultFormatting()
        assertTrue(fmt.isUnderline)
        assertTrue(fmt.isStrikethrough)
        assertEquals(0xFFFFFF00.toInt(), fmt.highlightColor)
        assertEquals(0f, fmt.letterSpacingPt, 0.001f)
        assertEquals(21f / 14f, fmt.lineSpacingScale, 0.01f)
    }

    // ---------------------------------------------------------------------------------------------
    // Inline style offset rebasing on live text edits
    // ---------------------------------------------------------------------------------------------

    @Test
    fun rebaseInlineStyleOps_shiftsResizesClipsPrunesAndPreservesWholeBlockOps() {
        val wholeBlock = InlineStyleOp(startChar = 0, endChar = Int.MAX_VALUE, italic = true)
        val firstWord = InlineStyleOp(startChar = 0, endChar = 5, bold = true) // "Hello"
        val secondWord = InlineStyleOp(startChar = 6, endChar = 11, underline = true) // "World"
        val ops = listOf(wholeBlock, firstWord, secondWord)

        // Insert before both spans: "Hello World" -> "Big Hello World"
        val afterPrefixInsert = rebaseInlineStyleOps("Hello World", "Big Hello World", ops)
        assertEquals(
            listOf(
                wholeBlock,
                firstWord.copy(startChar = 4, endChar = 9),
                secondWord.copy(startChar = 10, endChar = 15),
            ),
            afterPrefixInsert,
        )

        // Insert after firstWord and before secondWord: "Hello World" -> "Hello, World"
        val afterMiddleInsert = rebaseInlineStyleOps("Hello World", "Hello, World", ops)
        assertEquals(
            listOf(
                wholeBlock,
                firstWord, // before edit: stays fixed
                secondWord.copy(startChar = 7, endChar = 12), // after edit: shifts by +1
            ),
            afterMiddleInsert,
        )

        // Insert inside secondWord: "Hello World" -> "Hello WoXYZrd" (replace "l" or insert "XYZ")
        val afterInsideInsert = rebaseInlineStyleOps("Hello World", "Hello WoXYZrld", ops)
        assertEquals(
            listOf(
                wholeBlock,
                firstWord,
                secondWord.copy(startChar = 6, endChar = 14), // enclosing edit: expands by +3
            ),
            afterInsideInsert,
        )

        // Delete inside secondWord: "Hello World" -> "Hello Wld"
        val afterInsideDelete = rebaseInlineStyleOps("Hello World", "Hello Wld", ops)
        assertEquals(
            listOf(
                wholeBlock,
                firstWord,
                secondWord.copy(startChar = 6, endChar = 9), // enclosing edit: contracts by -2
            ),
            afterInsideDelete,
        )

        // Delete across right boundary of firstWord and left boundary of secondWord:
        // "Hello World" -> "Helrld" (deleted "lo Wo", 3..8)
        val afterCrossDelete = rebaseInlineStyleOps("Hello World", "Helrld", ops)
        assertEquals(
            listOf(
                wholeBlock,
                firstWord.copy(startChar = 0, endChar = 3), // "Hel"
                secondWord.copy(startChar = 3, endChar = 6), // "rld"
            ),
            afterCrossDelete,
        )

        // Delete entire secondWord: "Hello World" -> "Hello "
        val afterFullDelete = rebaseInlineStyleOps("Hello World", "Hello ", ops)
        assertEquals(
            listOf(wholeBlock, firstWord),
            afterFullDelete,
        )

        // Clear all text: range ops are dropped, whole-block sentinel op is preserved.
        val afterClear = rebaseInlineStyleOps("Hello World", "", ops)
        assertEquals(listOf(wholeBlock), afterClear)
    }

    @Test
    fun updateLiveText_beforeStyledWord_refreshesFormattingAndTogglesOffAtShiftedRange() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        // "Hello Sample Text": "Sample" is 6..12.
        coordinator.updateSelection(6, 12)
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = true))

        // Collapse caret to start and insert "Big " before "Hello".
        coordinator.updateSelection(0, 0)
        coordinator.updateLiveText("Big Hello Sample Text")

        val shiftedOps = coordinator.selectionState.value.inlineStyleOps
        assertEquals(1, shiftedOps.size)
        assertEquals(10, shiftedOps[0].startChar)
        assertEquals(16, shiftedOps[0].endChar)
        assertEquals("Sample", coordinator.selectionState.value.liveText.substring(10, 16))

        // Selecting the moved word reports active bold in formatting & previousFormatting.
        coordinator.updateSelection(10, 16)
        val selectedState = coordinator.selectionState.value
        assertTrue(selectedState.formatting!!.isBold)
        assertTrue(selectedState.previousFormatting!!.isBold)

        // Tapping bold off records an explicit false op at the shifted range 10..16.
        coordinator.updateFormatting(selectedState.formatting!!.copy(isBold = false))
        val toggledOps = coordinator.selectionState.value.inlineStyleOps
        assertEquals(2, toggledOps.size)
        assertEquals(10, toggledOps[1].startChar)
        assertEquals(16, toggledOps[1].endChar)
        assertEquals(false, toggledOps[1].bold)

        // Deleting "Big " shifts both ops back to 6..12.
        coordinator.updateSelection(0, 0)
        coordinator.updateLiveText("Hello Sample Text")
        val restoredOps = coordinator.selectionState.value.inlineStyleOps
        assertEquals(2, restoredOps.size)
        assertEquals(6, restoredOps[0].startChar)
        assertEquals(12, restoredOps[0].endChar)
        assertEquals(6, restoredOps[1].startChar)
        assertEquals(12, restoredOps[1].endChar)
    }

    @Test
    fun updateLiveText_refreshesActiveNonCollapsedSelectionFormatting() {
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(sampleTextBlock) },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        // Bold "Sample" (6..12) and keep 6..12 selected.
        coordinator.updateSelection(6, 12)
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = true))
        assertTrue(coordinator.selectionState.value.formatting!!.isBold)
        assertTrue(coordinator.selectionState.value.previousFormatting!!.isBold)

        // Insert "Prefix " at index 0 while selection stays at 6..12 (now unstyled " Hello").
        coordinator.updateLiveText("Prefix Hello Sample Text")
        val state = coordinator.selectionState.value
        assertEquals(6..12, state.selectionRange)
        assertFalse(state.formatting!!.isBold)
        assertFalse(state.previousFormatting!!.isBold)
        assertEquals(13, state.inlineStyleOps.single().startChar)
        assertEquals(19, state.inlineStyleOps.single().endChar)
    }

    @Test
    fun rebaseInlineStyleOps_surrogatePairsInsertedBeforeStyledSpanShiftCleanly() {
        val oldText = "Hello World"
        val styledWorld = InlineStyleOp(startChar = 6, endChar = 11, bold = true)

        // Insert a 2-code-unit emoji + space (3 UTF-16 code units) before "Hello".
        val newText = "\uD83D\uDE00 Hello World"
        val rebased = rebaseInlineStyleOps(oldText, newText, listOf(styledWorld))
        assertEquals(1, rebased.size)
        assertEquals(9, rebased[0].startChar)
        assertEquals(14, rebased[0].endChar)
        assertEquals("World", newText.substring(rebased[0].startChar, rebased[0].endChar))

        // Verify scalar conversion is valid (1 emoji scalar + " Hello " (7) = 8 .. 13).
        val scalars = com.mattar.app.model.utf16StyleRangeToScalars(newText, rebased[0].startChar, rebased[0].endChar)
        assertEquals(8..13, scalars)

        // Replacing emoji sharing a high surrogate ("\uD83D\uDE00" -> "\uD83D\uDE01") must not split surrogate pairs.
        val swappedEmoji = "\uD83D\uDE01 Hello World"
        val emojiOp = InlineStyleOp(startChar = 0, endChar = 2, italic = true)
        val afterSwap = rebaseInlineStyleOps(newText, swappedEmoji, listOf(emojiOp, rebased[0]))
        assertEquals(2, afterSwap.size)
        assertEquals(0, afterSwap[0].startChar)
        assertEquals(2, afterSwap[0].endChar)
        assertEquals(9, afterSwap[1].startChar)
        assertEquals(14, afterSwap[1].endChar)
    }

    @Test
    fun finishEditing_commitsRebasedInlineStyleOpsToFallbackCallback() = runTest(testDispatcher) {
        var committedText: String? = null
        var committedOps: List<InlineStyleOp>? = null
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(sampleTextBlock) },
            onCommitText = { _, text, _, _, ops ->
                committedText = text
                committedOps = ops
                true
            },
        )
        coordinator.selectText(sampleTextBlock, startInPlaceEditing = true)
        coordinator.updateSelection(6, 12) // "Sample"
        coordinator.updateFormatting(coordinator.selectionState.value.formatting!!.copy(isBold = true))
        coordinator.updateSelection(0, 0)
        coordinator.updateLiveText("New Hello Sample Text")

        assertTrue(coordinator.finishEditing().await())
        assertEquals("New Hello Sample Text", committedText)
        assertEquals(1, committedOps?.size)
        assertEquals(10, committedOps!![0].startChar)
        assertEquals(16, committedOps!![0].endChar)
        assertEquals("Sample", committedText!!.substring(committedOps!![0].startChar, committedOps!![0].endChar))
    }

    @Test
    fun mixedStyleBlock_defaultFormattingComputesPerAttributeActiveAndMixedStates() {
        val plainStyle = PdfTextStyle(fontResourceName = "Helvetica", fontSize = 14f, isBold = false)
        val boldStyle = plainStyle.copy(isBold = true)
        val mixedBlock = sampleTextBlock.copy(
            text = "Plain Bold Plain",
            style = plainStyle,
            runs = listOf(
                PdfTextRun(startChar = 0, endChar = 6, style = plainStyle),
                PdfTextRun(startChar = 6, endChar = 10, style = boldStyle),
                PdfTextRun(startChar = 10, endChar = 16, style = plainStyle),
            ),
        )

        // Whole-block default: bold is mixed (not active), other attributes are off and not mixed.
        val whole = mixedBlock.defaultFormatting()
        assertFalse(whole.isBold)
        assertTrue(whole.isBoldMixed)
        assertFalse(whole.isItalic)
        assertFalse(whole.isItalicMixed)
        assertFalse(whole.isUnderline)
        assertFalse(whole.isUnderlineMixed)
        assertFalse(whole.isStrikethrough)
        assertFalse(whole.isStrikethroughMixed)
        assertTrue(whole.hasMixedStyles)

        // Plain word selection: neither bold nor mixed.
        val plainWord = mixedBlock.defaultFormatting(0..5)
        assertFalse(plainWord.isBold)
        assertFalse(plainWord.isBoldMixed)
        assertFalse(plainWord.hasMixedStyles)

        // Bold word selection: active bold, not mixed.
        val boldWord = mixedBlock.defaultFormatting(6..10)
        assertTrue(boldWord.isBold)
        assertFalse(boldWord.isBoldMixed)
        assertFalse(boldWord.hasMixedStyles)

        // Spanning selection across plain + bold: bold mixed, italic/underline/strike not mixed.
        val span = mixedBlock.defaultFormatting(0..10)
        assertFalse(span.isBold)
        assertTrue(span.isBoldMixed)
        assertFalse(span.isItalicMixed)
        assertFalse(span.isUnderlineMixed)
        assertFalse(span.isStrikethroughMixed)
        assertTrue(span.hasMixedStyles)
    }

    @Test
    fun mixedStyleBlock_tappingBoldOnPlainWordOrWholeBlockEmitsBoldTrueOp() {
        val plainStyle = PdfTextStyle(fontResourceName = "Helvetica", fontSize = 14f, isBold = false)
        val boldStyle = plainStyle.copy(isBold = true)
        val mixedBlock = sampleTextBlock.copy(
            text = "Plain Bold Plain",
            style = plainStyle,
            runs = listOf(
                PdfTextRun(startChar = 0, endChar = 6, style = plainStyle),
                PdfTextRun(startChar = 6, endChar = 10, style = boldStyle),
                PdfTextRun(startChar = 10, endChar = 16, style = plainStyle),
            ),
        )

        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(mixedBlock) },
        )
        coordinator.selectText(mixedBlock, startInPlaceEditing = true)
        // Opening a mixed block shows isBoldMixed = true without marking unsaved changes.
        val initialState = coordinator.selectionState.value
        assertTrue(initialState.formatting!!.isBoldMixed)
        assertFalse(initialState.formatting.isBold)
        assertFalse(initialState.hasUnsavedChanges())

        // Tapping Bold on whole block (no subrange selection) emits whole-block bold=true op.
        coordinator.updateFormatting(initialState.formatting.copy(isBold = true, isBoldMixed = false))
        val afterWholeBold = coordinator.selectionState.value
        assertEquals(1, afterWholeBold.inlineStyleOps.size)
        assertEquals(0, afterWholeBold.inlineStyleOps[0].startChar)
        assertEquals(Int.MAX_VALUE, afterWholeBold.inlineStyleOps[0].endChar)
        assertEquals(true, afterWholeBold.inlineStyleOps[0].bold)
        assertTrue(afterWholeBold.hasUnsavedChanges())

        // Fresh session: selecting plain word "Plain" (0..5) and tapping Bold emits subrange bold=true op.
        val coordinator2 = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(mixedBlock) },
        )
        coordinator2.selectText(mixedBlock, startInPlaceEditing = true)
        coordinator2.updateSelection(0, 5)
        val plainSelFmt = coordinator2.selectionState.value.formatting!!
        assertFalse(plainSelFmt.isBold)
        assertFalse(plainSelFmt.isBoldMixed)
        coordinator2.updateFormatting(plainSelFmt.copy(isBold = true))
        val ops = coordinator2.selectionState.value.inlineStyleOps
        assertEquals(1, ops.size)
        assertEquals(0, ops[0].startChar)
        assertEquals(5, ops[0].endChar)
        assertEquals(true, ops[0].bold)
    }

    @Test
    fun mixedStyleBlock_readOnlySelectionAndCaretCollapseKeepDirtyFalseAndDismissAsNoOp() = runTest(testDispatcher) {
        val plainStyle = PdfTextStyle(fontResourceName = "Helvetica", fontSize = 14f, isBold = false)
        val boldRedStyle = plainStyle.copy(isBold = true, colorArgb = 0xFFCC0000.toInt())
        val mixedBlock = sampleTextBlock.copy(
            text = "Plain Bold Plain",
            style = plainStyle,
            runs = listOf(
                PdfTextRun(startChar = 0, endChar = 6, style = plainStyle),
                PdfTextRun(startChar = 6, endChar = 10, style = boldRedStyle),
                PdfTextRun(startChar = 10, endChar = 16, style = plainStyle),
            ),
        )

        var commitInvocations = 0
        val coordinator = DefaultContentEditingCoordinator(
            scope = this,
            textBlocksProvider = { listOf(mixedBlock) },
            onCommitText = { _, _, _, _, _ ->
                commitInvocations++
                true
            },
        )
        coordinator.selectText(mixedBlock, startInPlaceEditing = true)
        assertFalse(coordinator.selectionState.value.hasUnsavedChanges())

        // Selecting the bold red word updates the format bar readout but must NOT mark dirty.
        coordinator.updateSelection(6, 10)
        val selectedState = coordinator.selectionState.value
        assertTrue(selectedState.formatting!!.isBold)
        assertEquals(0xFFCC0000.toInt(), selectedState.formatting.color)
        assertFalse(selectedState.hasUnsavedChanges())

        // Collapsing the caret elsewhere keeps the readout without marking dirty.
        coordinator.updateSelection(2, 2)
        val collapsedState = coordinator.selectionState.value
        assertFalse(collapsedState.hasUnsavedChanges())

        // Dismissing after read-only selection exits as a no-op with zero commits.
        assertTrue(coordinator.finishEditing().await())
        assertEquals(0, commitInvocations)
        assertFalse(coordinator.selectionState.value.isEditingInPlace)

        // Direct commitInPlaceText with subrange formatting and empty inlineStyleOps is also a no-op.
        assertTrue(
            coordinator.commitInPlaceText(
                block = mixedBlock,
                newText = mixedBlock.text,
                formatting = selectedState.formatting,
                selectionRange = 2..2,
                inlineStyleOps = emptyList(),
            ),
        )
        assertEquals(0, commitInvocations)
    }

    @Test
    fun mixedStyleBlock_explicitSubrangeAndCollapsedEditsMarkDirtyAndRecordInlineOps() {
        val plainStyle = PdfTextStyle(fontResourceName = "Helvetica", fontSize = 14f, isBold = false)
        val boldStyle = plainStyle.copy(isBold = true)
        val mixedBlock = sampleTextBlock.copy(
            text = "Plain Bold Plain",
            style = plainStyle,
            runs = listOf(
                PdfTextRun(startChar = 0, endChar = 6, style = plainStyle),
                PdfTextRun(startChar = 6, endChar = 10, style = boldStyle),
                PdfTextRun(startChar = 10, endChar = 16, style = plainStyle),
            ),
        )
        val coordinator = DefaultContentEditingCoordinator(
            scope = testScope,
            textBlocksProvider = { listOf(mixedBlock) },
        )
        coordinator.selectText(mixedBlock, startInPlaceEditing = true)
        coordinator.updateSelection(6, 10)
        assertFalse(coordinator.selectionState.value.hasUnsavedChanges())

        // Explicitly toggling italic on the selected range records an InlineStyleOp and marks dirty.
        val selFmt = coordinator.selectionState.value.formatting!!
        coordinator.updateFormatting(selFmt.copy(isItalic = true))
        val afterItalic = coordinator.selectionState.value
        assertTrue(afterItalic.hasUnsavedChanges())
        assertEquals(1, afterItalic.inlineStyleOps.size)
        assertEquals(6, afterItalic.inlineStyleOps[0].startChar)
        assertEquals(10, afterItalic.inlineStyleOps[0].endChar)
        assertEquals(true, afterItalic.inlineStyleOps[0].italic)

        // Collapsing caret and changing color records a whole-block op without leaking prior bold.
        coordinator.updateSelection(1, 1)
        val curFmt = coordinator.selectionState.value.formatting!!
        coordinator.updateFormatting(curFmt.copy(color = 0xFF0066CC.toInt()))
        val ops = coordinator.selectionState.value.inlineStyleOps
        assertEquals(2, ops.size)
        assertEquals(0, ops[1].startChar)
        assertEquals(Int.MAX_VALUE, ops[1].endChar)
        assertEquals(0xFF0066CC.toInt(), ops[1].colorArgb)
        assertNull(ops[1].bold)
    }
}
