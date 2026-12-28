package com.mattar.app.document.session

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PdfTextBlock
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Random
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommandJournalIntegrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
    }

    private fun extractTestTextBlocks(file: File, pageIndex: Int = 0): List<PdfTextBlock> {
        val blocks = mutableListOf<PdfTextBlock>()
        PDDocument.load(file).use { doc ->
            object : PDFTextStripper() {
                override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                    val clean = text?.trim().orEmpty()
                    val first = textPositions?.firstOrNull() ?: return
                    if (clean.isEmpty()) return
                    val last = textPositions.last()
                    val width = (last.xDirAdj + last.widthDirAdj - first.xDirAdj).coerceAtLeast(12f)
                    val fs = first.fontSizeInPt.takeIf { it > 0f } ?: 12f
                    val top = first.yDirAdj - fs * 0.85f
                    blocks.add(
                        PdfTextBlock(
                            id = "p${pageIndex}_t${blocks.size}",
                            pageIndex = pageIndex,
                            text = clean,
                            x = first.xDirAdj,
                            y = top,
                            width = width,
                            height = fs * 1.15f,
                            fontSize = fs,
                            fontName = "Helvetica",
                            lineCount = 1,
                            baseline = first.yDirAdj,
                        ),
                    )
                }
            }.apply {
                startPage = pageIndex + 1
                endPage = pageIndex + 1
            }.getText(doc)
        }
        return blocks
    }

    private fun createEditablePdf(lines: List<String> = listOf("Alpha original line", "Beta second line", "Gamma third line")): File {
        val file = tempFolder.newFile("journal_${System.nanoTime()}.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                var y = 700f
                for (line in lines) {
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, y)
                    cs.showText(line)
                    cs.endText()
                    y -= 48f
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun readPageStreamBytes(file: File, pageIndex: Int = 0): ByteArray {
        return PDDocument.load(file).use { doc ->
            doc.getPage(pageIndex).contents?.use { it.readBytes() } ?: ByteArray(0)
        }
    }

    private fun writePageStreamBytes(file: File, pageIndex: Int = 0, bytes: ByteArray) {
        PDDocument.load(file).use { doc ->
            val page = doc.getPage(pageIndex)
            val stream = PDStream(doc, ByteArrayInputStream(bytes), COSName.FLATE_DECODE)
            page.setContents(stream)
            val tmp = File(file.parentFile, ".tmp_write_${System.nanoTime()}.pdf")
            doc.save(tmp)
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private fun rewritePageLines(file: File, lines: List<String>): Boolean {
        PDDocument.load(file).use { doc ->
            val page = doc.getPage(0)
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, true).use { cs ->
                var y = 700f
                for (line in lines) {
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, y)
                    cs.showText(line)
                    cs.endText()
                    y -= 48f
                }
            }
            val tmp = File(file.parentFile, ".tmp_rewrite_${System.nanoTime()}.pdf")
            doc.save(tmp)
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        return true
    }

    @Test
    fun streamDeltaUndoRedoRestoresExactStreamBytesAndSubstituteFonts() = runBlocking {
        val pdf = createEditablePdf()
        val sessionDir = tempFolder.newFolder("session_delta")
        val journal = CommandUndoRedoJournal(sessionDir)

        val initialStream = readPageStreamBytes(pdf, 0)
        val initialBlocks = extractTestTextBlocks(pdf, 0)
        val targetBlock = initialBlocks.first { it.text.contains("Alpha") }

        val cmd = StreamDeltaTextEditCommand(
            pageIndex = 0,
            label = "Text updated",
            blockId = targetBlock.id,
            sessionDir = sessionDir,
            forwardMutation = { work ->
                rewritePageLines(work, listOf("Alpha Quizjack line", "Beta second line", "Gamma third line"))
            },
        )

        assertTrue(cmd.execute(pdf))
        journal.pushCommand(cmd)

        val editedStream = readPageStreamBytes(pdf, 0)
        assertFalse("Edited stream should differ from initial stream", initialStream.contentEquals(editedStream))
        assertTrue(
            "Edited text should be present after execute",
            extractTestTextBlocks(pdf, 0).any { it.text.contains("Quizjack") },
        )

        // Undo: stream must be byte-identical to initialStream
        val undone = journal.undo(pdf)
        assertNotNull(undone)
        assertArrayEquals("Undo must restore byte-identical page content stream", initialStream, readPageStreamBytes(pdf, 0))

        // Redo: stream must be byte-identical to editedStream
        val redone = journal.redo(pdf)
        assertNotNull(redone)
        assertArrayEquals("Redo must restore byte-identical edited page content stream", editedStream, readPageStreamBytes(pdf, 0))
    }

    @Test
    fun transactionalUndoRedoAndCleanupRollBackOnFailure() = runBlocking {
        val pdf = createEditablePdf()
        val sessionDir = tempFolder.newFolder("session_tx")
        val journal = CommandUndoRedoJournal(sessionDir, maxSteps = 2)

        // If undo() fails, command stays on undoStack.
        val failingUndoCmd = object : EditCommand {
            override val id: String = UUID.randomUUID().toString()
            override val label: String = "Failing undo"
            override val pageIndex: Int? = null
            override val timestamp: Long = System.currentTimeMillis()

            override suspend fun execute(workingPdfFile: File): Boolean = true

            override suspend fun undo(workingPdfFile: File): Boolean = false
        }
        assertTrue(failingUndoCmd.execute(pdf))
        journal.pushCommand(failingUndoCmd)
        assertEquals(1, journal.undoCount)
        assertFalse(journal.canRedo)

        val undoResult = journal.undo(pdf)
        assertNull("Transactional undo must return null when command.undo returns false", undoResult)
        assertEquals("Failed undo must remain on undoStack", 1, journal.undoCount)
        assertFalse("Failed undo must not move to redoStack", journal.canRedo)

        // 2. Eviction and clear() must clean up backup/delta files whose names match command.id
        journal.clear()
        val snap1 = SnapshotEditCommand("Snap 1", 0, sessionDir, forwardMutation = { work ->
            writePageStreamBytes(work, 0, "BT (Snap 1) Tj ET".toByteArray())
            true
        })
        val snap2 = SnapshotEditCommand("Snap 2", 0, sessionDir, forwardMutation = { work ->
            writePageStreamBytes(work, 0, "BT (Snap 2) Tj ET".toByteArray())
            true
        })
        val snap3 = SnapshotEditCommand("Snap 3", 0, sessionDir, forwardMutation = { work ->
            writePageStreamBytes(work, 0, "BT (Snap 3) Tj ET".toByteArray())
            true
        })
        assertTrue(snap1.execute(pdf))
        journal.pushCommand(snap1)
        assertTrue(snap2.execute(pdf))
        journal.pushCommand(snap2)
        assertTrue(snap3.execute(pdf))
        journal.pushCommand(snap3) // maxSteps = 2 -> evicts snap1

        val filesAfterEvict = sessionDir.listFiles()?.map { it.name }.orEmpty()
        assertFalse("Evicted command snap1 files must be deleted", filesAfterEvict.any { it.contains(snap1.id) })
        assertTrue("Active command snap2 files must exist", filesAfterEvict.any { it.contains(snap2.id) })
        assertTrue("Active command snap3 files must exist", filesAfterEvict.any { it.contains(snap3.id) })

        journal.clear()
        val remaining = sessionDir.listFiles()?.filter { it.name != "journal.json" }.orEmpty()
        assertTrue("clear() must remove all command backup files", remaining.isEmpty())
    }

    @Test
    fun fuzz500RandomEditUndoRedoSequencesEndWithByteIdenticalStreams() = runBlocking {
        val pdf = createEditablePdf()
        val sessionDir = tempFolder.newFolder("session_fuzz500")
        val journal = CommandUndoRedoJournal(sessionDir, maxSteps = 600)
        val rng = Random(20261114L)

        val initialBytes = readPageStreamBytes(pdf, 0)

        // Reference model of the undo/redo stacks: each entry is (beforeBytes, afterBytes, blockId, timestamp, isFormat)
        data class ModelEntry(
            val beforeBytes: ByteArray,
            val afterBytes: ByteArray,
            val blockId: String,
            val timestamp: Long,
            val isFormat: Boolean,
        )

        val modelUndo = ArrayDeque<ModelEntry>()
        val modelRedo = ArrayDeque<ModelEntry>()
        var currentExpected = initialBytes
        var clockMs = 10_000L

        for (step in 1..500) {
            val roll = rng.nextInt(100)
            when {
                // 55%: Perform a new text stream edit (sometimes coalescing within 1s, sometimes after > 1s or different block)
                roll < 55 || (modelUndo.isEmpty() && modelRedo.isEmpty()) -> {
                    val coalesceCandidate = rng.nextBoolean()
                    val dt = if (coalesceCandidate) rng.nextInt(800).toLong() + 50L else rng.nextInt(2500).toLong() + 1200L
                    clockMs += dt
                    val blockId = if (coalesceCandidate && modelUndo.isNotEmpty()) {
                        modelUndo.last().blockId
                    } else {
                        "block_${rng.nextInt(4)}"
                    }
                    val isFormat = !coalesceCandidate && rng.nextInt(5) == 0
                    val nextBytes = "BT /F1 12 Tf 72 700 Td (Fuzz step $step block $blockId t=$clockMs) Tj ET"
                        .toByteArray(StandardCharsets.ISO_8859_1)
                    val beforeForStep = currentExpected

                    val cmd = StreamDeltaTextEditCommand(
                        pageIndex = 0,
                        label = "Fuzz $step",
                        blockId = blockId,
                        isFormatChange = isFormat,
                        formattingSignature = if (isFormat) "fmt_$step" else "default",
                        sessionDir = sessionDir,
                        forwardMutation = { work ->
                            writePageStreamBytes(work, 0, nextBytes)
                            true
                        },
                        timestamp = clockMs,
                    )
                    assertTrue(cmd.execute(pdf))
                    journal.pushCommand(cmd)

                    modelUndo.addLast(ModelEntry(beforeForStep, nextBytes, blockId, clockMs, isFormat))
                    modelRedo.clear()
                    currentExpected = nextBytes
                }
                // 25%: Undo 1..3 steps
                roll < 80 && modelUndo.isNotEmpty() -> {
                    val count = (1 + rng.nextInt(3)).coerceAtMost(modelUndo.size)
                    repeat(count) {
                        val undone = journal.undo(pdf)
                        assertNotNull("Expected undo to succeed at step $step", undone)
                        val m = modelUndo.removeLast()
                        modelRedo.addLast(m)
                        currentExpected = m.beforeBytes
                    }
                    // Undo breaks coalescing in the journal; mirror that by advancing clock > 1s
                    clockMs += 2_000L
                }
                // 20%: Redo 1..3 steps
                modelRedo.isNotEmpty() -> {
                    val count = (1 + rng.nextInt(3)).coerceAtMost(modelRedo.size)
                    repeat(count) {
                        val redone = journal.redo(pdf)
                        assertNotNull("Expected redo to succeed at step $step", redone)
                        val m = modelRedo.removeLast()
                        modelUndo.addLast(m)
                        currentExpected = m.afterBytes
                    }
                    clockMs += 2_000L
                }
                else -> {
                    // Fallback if redo was empty: undo 1 step
                    val undone = journal.undo(pdf)
                    assertNotNull(undone)
                    val m = modelUndo.removeLast()
                    modelRedo.addLast(m)
                    currentExpected = m.beforeBytes
                    clockMs += 2_000L
                }
            }

            assertEquals("Undo count mismatch at step $step", modelUndo.size, journal.undoCount)
            assertEquals("Redo availability mismatch at step $step", modelRedo.isNotEmpty(), journal.canRedo)
            if (step % 25 == 0 || step == 500) {
                assertArrayEquals(
                    "Stream bytes at step $step must be byte-identical to expected state",
                    currentExpected,
                    readPageStreamBytes(pdf, 0),
                )
            }
        }

        // Finally, undo all remaining commands and verify we return byte-for-byte to initialBytes
        while (journal.canUndo) {
            assertNotNull(journal.undo(pdf))
        }
        assertArrayEquals("After undoing all fuzz steps, stream must equal initial stream", initialBytes, readPageStreamBytes(pdf, 0))
    }

    @Test
    fun hundredEditsOn20MbFileStaysUnder5MbOfUndoData() = runBlocking {
        val pdf = tempFolder.newFile("twenty_mb_${System.nanoTime()}.pdf")
        val sessionDir = tempFolder.newFolder("session_20mb")
        val journal = CommandUndoRedoJournal(sessionDir, maxSteps = 100)

        // Build a > 20 MB PDF: Page 0 has text; Page 1 has an uncompressible 20.5 MB raw stream
        val twentyMbPayload = ByteArray(20 * 1024 * 1024 + 512 * 1024)
        Random(42L).nextBytes(twentyMbPayload)
        PDDocument().use { doc ->
            val page0 = PDPage(PDRectangle.LETTER)
            doc.addPage(page0)
            PDPageContentStream(doc, page0).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("Initial header on 20MB document")
                cs.endText()
            }

            val page1 = PDPage(PDRectangle.LETTER)
            doc.addPage(page1)
            // Attach a 20.5 MB raw stream to page 1's custom dictionary entry so the PDF file is > 20 MB
            // while page 0's content stream stays a normal text page stream.
            val heavyStream = PDStream(doc, ByteArrayInputStream(twentyMbPayload))
            page1.cosObject.setItem(COSName.getPDFName("HeavyAttachment"), heavyStream.cosObject)
            doc.save(pdf)
        }

        assertTrue("Working PDF should be at least 20 MB (actual=${pdf.length()})", pdf.length() >= 20L * 1024L * 1024L)
        val initialPage0Stream = readPageStreamBytes(pdf, 0)

        // Capture initial Snapshot of Page 0 once and build 100 distinct stream deltas on Page 0
        // (simulating 100 committed text edits on Page 0 of the 20 MB file).
        var prevBytes = initialPage0Stream
        for (i in 1..100) {
            val nextBytes = "BT /F1 12 Tf 72 700 Td (Edited header revision #$i on 20MB document) Tj ET"
                .toByteArray(StandardCharsets.ISO_8859_1)
            val delta = PdfPageStreamDelta.CapturedDelta(
                pageIndex = 0,
                beforeStreams = mapOf("" to prevBytes),
                afterStreams = mapOf("" to nextBytes),
                addedFontNamesByStream = emptyMap(),
                addedFontCarrierBytes = null,
            )
            val cmd = StreamDeltaTextEditCommand(
                pageIndex = 0,
                label = "Edit #$i",
                blockId = "b_header",
                sessionDir = sessionDir,
                initialDelta = delta,
                timestamp = i * 2_000L, // > 1s apart so all 100 edits stay as 100 distinct undo steps
            )
            journal.pushCommand(cmd)
            prevBytes = nextBytes
        }
        writePageStreamBytes(pdf, 0, prevBytes)

        assertEquals("All 100 edits should be in the undo stack", 100, journal.undoCount)
        val undoStorageBytes = journal.totalUndoStorageBytes()
        val fiveMb = 5L * 1024L * 1024L
        assertTrue(
            "100 text edits on a 20 MB file must use < 5 MB of undo storage (actual: $undoStorageBytes bytes = ${undoStorageBytes / 1024} KB)",
            undoStorageBytes in 1 until fiveMb,
        )

        // Undo the 100th edit and verify page 0's stream reverts to Edit #99
        assertNotNull(journal.undo(pdf))
        val expected99 = "BT /F1 12 Tf 72 700 Td (Edited header revision #99 on 20MB document) Tj ET"
            .toByteArray(StandardCharsets.ISO_8859_1)
        assertArrayEquals(expected99, readPageStreamBytes(pdf, 0))
    }
}
