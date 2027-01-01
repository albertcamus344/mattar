package com.mattar.app.features.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfStrikeoutAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextLine
import com.mattar.app.model.PdfUnderlineAnnotation
import com.mattar.app.model.ShapeType
import com.mattar.app.model.StampType
import com.mattar.app.pdf.PdfBoxContentEngine
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.cropBitmapForVisualRect
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewerMarkupBoundsAndImageCropTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun glyphLine(
        lineIndex: Int,
        text: String,
        left: Float,
        top: Float,
        charWidth: Float,
        height: Float,
    ): PdfTextLine = PdfTextLine(
        lineIndex = lineIndex,
        text = text,
        bounds = RectF(left, top, left + text.length * charWidth, top + height),
        baselinePt = top + height * 0.8f,
        fontSizePt = height,
    )

    @Test
    fun selectiveTextMarkup_ignoresTapAndSnapsSingleAndMultiLineColumnSelections() {
        val leftLine0 = glyphLine(0, "Hello world", left = 40f, top = 100f, charWidth = 10f, height = 14f)
        val leftLine1 = glyphLine(1, "Second line", left = 40f, top = 120f, charWidth = 10f, height = 14f)
        val leftLine2 = glyphLine(2, "Third line!", left = 40f, top = 140f, charWidth = 10f, height = 14f)
        val leftBlock = PdfTextBlock(
            id = "col_left",
            pageIndex = 0,
            text = "Hello world\nSecond line\nThird line!",
            x = 40f,
            y = 100f,
            width = 110f,
            height = 54f,
            fontSize = 14f,
            fontName = "Helvetica",
            lineCount = 3,
            baseline = 111.2f,
            lines = listOf(leftLine0, leftLine1, leftLine2),
        )
        // Adjacent right column at identical Y coordinates must NOT be included when dragging Column A.
        val rightLine1 = glyphLine(0, "Side note", left = 300f, top = 120f, charWidth = 10f, height = 14f)
        val rightBlock = PdfTextBlock(
            id = "col_right",
            pageIndex = 0,
            text = "Side note",
            x = 300f,
            y = 120f,
            width = 90f,
            height = 14f,
            fontSize = 14f,
            fontName = "Helvetica",
            lineCount = 1,
            baseline = 131.2f,
            lines = listOf(rightLine1),
        )
        val blocks = listOf(leftBlock, rightBlock)

        // 1. Stationary tap must NOT highlight or underline the whole line.
        val tapResult = computeSelectiveTextMarkupRects(blocks, Offset(90f, 107f), Offset(91f, 107f))
        assertTrue("Stationary tap must return empty spans", tapResult.isEmpty())

        // 2. Partial horizontal drag across "world" (chars 6..10 => x=100..150).
        val partialLine = computeSelectiveTextMarkupRects(blocks, Offset(101f, 107f), Offset(149f, 108f))
        assertEquals(1, partialLine.size)
        assertEquals(100f, partialLine[0].rectPt.left, 0.01f)
        assertEquals(150f, partialLine[0].rectPt.right, 0.01f)

        // 3. Multi-line drag from "world" (x=100) on line 0 down to "Third" (x=90) on line 2.
        val multiLine = computeSelectiveTextMarkupRects(blocks, Offset(101f, 107f), Offset(89f, 147f))
        assertEquals(3, multiLine.size)
        assertEquals(100f, multiLine[0].rectPt.left, 0.01f)
        assertEquals(150f, multiLine[0].rectPt.right, 0.01f)
        assertEquals(40f, multiLine[1].rectPt.left, 0.01f)
        assertEquals(150f, multiLine[1].rectPt.right, 0.01f)
        assertEquals(40f, multiLine[2].rectPt.left, 0.01f)
        assertEquals(90f, multiLine[2].rectPt.right, 0.01f)
    }

    @Test
    fun floatingActionPillPlacement_clampsStrictlyWithinZoomedVisibleViewport() {
        // Wide page at 3x zoom (1200 x 1600 dp), screen showing [320..700, 180..820].
        val visible = Rect(left = 320f, top = 180f, right = 700f, bottom = 820f)
        val placement = computeFloatingPillPlacement(
            blockLeftDp = 80f,
            blockTopDp = 175f,
            blockWidthDp = 950f,
            blockHeightDp = 44f,
            pillWidthDp = 224f,
            pillHeightDp = 56f,
            pageWidthDp = 1200f,
            pageHeightDp = 1600f,
            visibleBoundsDp = visible,
        )
        assertTrue("Pill left (${placement.xDp}) must stay >= visible left + 8dp", placement.xDp >= 328f)
        assertTrue("Pill right (${placement.xDp + 224f}) must stay <= visible right - 8dp", placement.xDp + 224f <= 692f)
        assertTrue("Pill top (${placement.yDp}) must stay >= visible top + 8dp", placement.yDp >= 188f)
        assertTrue("Pill bottom (${placement.yDp + 56f}) must stay <= visible bottom - 8dp", placement.yDp + 56f <= 812f)
    }

    @Test
    fun cropImage_handlesStandardAndFlippedCtmOrientation() {
        val ctx = RuntimeEnvironment.getApplication()
        val engine = PdfBoxContentEngine(ctx)
        val pdfFile = File(tempFolder.root, "image_crop_test.pdf")

        // Build a 1-page PDF containing a 200x100 bitmap at (100, 100) with distinct colored quadrants.
        val srcBmp = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        for (y in 0 until 20) {
            for (x in 0 until 40) {
                srcBmp.setPixel(x, y, if (x < 20) Color.RED else Color.BLUE)
            }
        }
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle(612f, 792f))
            doc.addPage(page)
            val ximg = LosslessFactory.createFromImage(doc, srcBmp)
            PDPageContentStream(doc, page).use { cs ->
                // Visual top=100..200 => PDF bottom=792-200=592, height=100, left=100, width=200
                cs.drawImage(ximg, 100f, 592f, 200f, 100f)
            }
            doc.save(pdfFile)
        }

        val initial = engine.extractImageBlocks(pdfFile)
        assertEquals(1, initial.size)
        val block = initial.first()
        assertEquals(100f, block.x, 1f)
        assertEquals(100f, block.y, 1f)

        // Flip horizontally then crop the left half (which after flipping shows original blue pixels).
        assertTrue(engine.flipImage(pdfFile, block, horizontal = true, vertical = false))
        val flipped = engine.extractImageBlocks(pdfFile).first()
        assertTrue(
            "CTM-aware crop after flip must succeed",
            engine.cropImage(pdfFile, flipped, cropX = 100f, cropY = 100f, cropWidth = 90f, cropHeight = 80f),
        )
        val croppedBlocks = engine.extractImageBlocks(pdfFile)
        assertEquals(1, croppedBlocks.size)
        assertEquals(90f, croppedBlocks[0].width, 2f)
        assertEquals(80f, croppedBlocks[0].height, 2f)
        assertTrue(
            "Expected cropImage to replace original flipped XObject resource",
            croppedBlocks[0].resourceName != flipped.resourceName,
        )

        // Directly verify CTM-inverted pixel sampling for horizontally flipped and 90°-rotated matrices.
        val flippedCtm = com.tom_roush.pdfbox.util.Matrix(-200f, 0f, 0f, 100f, 300f, 592f)
        val directFlippedCrop = cropBitmapForVisualRect(
            src = srcBmp,
            imgBounds = RectF(100f, 100f, 300f, 200f),
            targetRect = RectF(100f, 100f, 190f, 180f),
            pageCropLowerLeftX = 0f,
            pageCropLowerLeftY = 0f,
            pageCropHeight = 792f,
            ctm = flippedCtm,
        )!!
        assertEquals(18, directFlippedCrop.width)
        assertEquals(16, directFlippedCrop.height)
        assertEquals("Left visual crop of flipped bitmap must sample right (BLUE) half", Color.BLUE, directFlippedCrop.getPixel(2, 2))
    }

    @Test
    fun batchMarkupMethods_addMultipleSpansAcrossSubtypes() {
        val ctx = RuntimeEnvironment.getApplication()
        val adv = PdfDocumentOperations(ctx)
        val pdfFile = File(tempFolder.root, "markup_batch_test.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.LETTER))
            doc.save(pdfFile)
        }

        assertTrue(
            adv.addHighlights(
                pdfFile,
                listOf(
                    PdfHighlightAnnotation("h1", 0, 50f, 100f, 120f, 14f, color = Color.YELLOW, opacity = 0.01f),
                    PdfHighlightAnnotation("h2", 0, 50f, 120f, 80f, 14f, color = Color.YELLOW, opacity = 0.99f),
                ),
            ),
        )
        assertTrue(
            adv.addUnderlines(
                pdfFile,
                listOf(
                    PdfUnderlineAnnotation("u1", 0, 50f, 150f, 95f, 12f, color = Color.BLUE),
                    PdfUnderlineAnnotation("u2", 0, 50f, 170f, 65f, 12f, color = Color.BLUE),
                ),
            ),
        )
        assertTrue(
            adv.addStrikeouts(
                pdfFile,
                listOf(PdfStrikeoutAnnotation("s1", 0, 50f, 200f, 75f, 14f, color = Color.RED)),
            ),
        )

        PDDocument.load(pdfFile).use { doc ->
            val markups = doc.getPage(0).annotations.filterIsInstance<PDAnnotationTextMarkup>()
            val highlights = markups.filter { it.subtype == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT }
            val underlines = markups.filter { it.subtype == PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE }
            val strikeouts = markups.filter { it.subtype == PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT }
            assertEquals(2, highlights.size)
            assertEquals(2, underlines.size)
            assertEquals(1, strikeouts.size)

            // Highlights apply padX=1.5f, padY=1f and clamp constantOpacity to 0.08f..0.85f
            assertEquals(123f, highlights[0].rectangle.width, 0.01f)
            assertEquals(16f, highlights[0].rectangle.height, 0.01f)
            assertEquals(0.08f, highlights[0].constantOpacity, 0.001f)
            assertEquals(0.85f, highlights[1].constantOpacity, 0.001f)

            // Underlines and strikeouts use zero padding and leave constantOpacity unset (default 1f)
            assertEquals(95f, underlines[0].rectangle.width, 0.01f)
            assertEquals(12f, underlines[0].rectangle.height, 0.01f)
            assertEquals(1f, underlines[0].constantOpacity, 0.001f)
            assertEquals(75f, strikeouts[0].rectangle.width, 0.01f)
            assertEquals(14f, strikeouts[0].rectangle.height, 0.01f)
            assertEquals(1f, strikeouts[0].constantOpacity, 0.001f)
        }
    }

    @Test
    fun visiblePageBoundsDp_neverThrowsWhenScrolledPastPageBottomEdge() {
        // Reproduces exact scroll-crash boundary where < 48dp of page bottom remains visible in viewport.
        val edgeSlice = com.mattar.app.features.viewer.viewport.computeVisiblePageBoundsDp(
            pageWidthDp = 400f,
            pageHeightDp = 800f,
            viewportWidthDp = 420f,
            viewportHeightDp = 700f,
            scrollXDp = 0f,
            rowLeftPaddingDp = 14f,
            viewportStartPx = 0,
            viewportEndPx = 1400,
            itemOffsetPx = -1560, // top of item scrolled far off top; 20dp visible
            itemSizePx = 1600,
            densityScale = 2f,
        )
        assertTrue(edgeSlice.top <= edgeSlice.bottom)
        assertTrue(edgeSlice.bottom <= 800f)
    }

    @Test
    fun shapesAndStamps_extractMoveResizeAndDeleteRoundTrip() {
        val ctx = RuntimeEnvironment.getApplication()
        val adv = PdfDocumentOperations(ctx)
        val pdfFile = File(tempFolder.root, "shapes_stamps_roundtrip.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.LETTER))
            doc.save(pdfFile)
        }

        val rect = PdfShapeAnnotation(
            id = "shape_rect_1",
            pageIndex = 0,
            type = ShapeType.Rectangle,
            x = 60f,
            y = 120f,
            width = 140f,
            height = 70f,
            strokeColor = Color.BLUE,
            strokeWidth = 3f,
        )
        val arrow = PdfShapeAnnotation(
            id = "shape_arrow_1",
            pageIndex = 0,
            type = ShapeType.Arrow,
            x = 240f,
            y = 220f,
            width = -80f,
            height = -50f,
            strokeColor = Color.RED,
            strokeWidth = 2.5f,
        )
        assertTrue(adv.addShapeAnnotation(pdfFile, rect))
        assertTrue(adv.addShapeAnnotation(pdfFile, arrow))

        val extractedShapes = adv.extractShapeAnnotations(pdfFile)
        assertEquals(2, extractedShapes.size)
        val loadedRect = extractedShapes.first { it.id == "shape_rect_1" }
        assertEquals(60f, loadedRect.x, 0.5f)
        assertEquals(120f, loadedRect.y, 0.5f)
        val loadedArrow = extractedShapes.first { it.id == "shape_arrow_1" }
        assertEquals(-80f, loadedArrow.width, 0.5f)
        assertEquals(-50f, loadedArrow.height, 0.5f)

        // Move & resize shape
        assertTrue(adv.updateShapeAnnotation(pdfFile, loadedRect.copy(x = 95f, y = 160f, width = 180f, height = 90f)))
        val movedShapes = adv.extractShapeAnnotations(pdfFile)
        val movedRect = movedShapes.first { it.id == "shape_rect_1" }
        assertEquals(95f, movedRect.x, 0.5f)
        assertEquals(160f, movedRect.y, 0.5f)
        assertEquals(180f, movedRect.width, 0.5f)
        assertTrue(adv.deleteShapeAnnotation(pdfFile, 0, "shape_arrow_1"))
        assertEquals(1, adv.extractShapeAnnotations(pdfFile).size)

        val stamp = PdfStampAnnotation(
            id = "stamp_1",
            pageIndex = 0,
            x = 110f,
            y = 320f,
            width = 150f,
            height = 48f,
            stampType = StampType.APPROVED,
            customText = "OK",
        )
        assertTrue(adv.addStampAnnotation(pdfFile, stamp))
        val extractedStamps = adv.extractStampAnnotations(pdfFile)
        assertEquals(1, extractedStamps.size)
        assertEquals("OK", extractedStamps[0].customText)

        assertTrue(adv.updateStampAnnotation(pdfFile, extractedStamps[0].copy(x = 210f, y = 380f, width = 190f)))
        val movedStamp = adv.extractStampAnnotations(pdfFile).single()
        assertEquals(210f, movedStamp.x, 0.5f)
        assertEquals(380f, movedStamp.y, 0.5f)
        assertEquals(190f, movedStamp.width, 0.5f)

        assertTrue(adv.deleteStampAnnotation(pdfFile, 0, "stamp_1"))
        assertTrue(adv.extractStampAnnotations(pdfFile).isEmpty())
    }

    @Test
    fun indexedSelectiveTextMarkup_matchesUnindexedAcrossTapPartialSameBandAndMultiColumnDrags() {
        val leftLines = listOf(
            glyphLine(0, "Hello world", left = 40f, top = 100f, charWidth = 10f, height = 14f),
            glyphLine(1, "Second line", left = 40f, top = 120f, charWidth = 10f, height = 14f),
            glyphLine(2, "Third line!", left = 40f, top = 140f, charWidth = 10f, height = 14f),
        )
        val rightLines = listOf(
            glyphLine(0, "Right top", left = 260f, top = 100f, charWidth = 10f, height = 14f),
            glyphLine(1, "Side note", left = 260f, top = 120f, charWidth = 10f, height = 14f),
            glyphLine(2, "Right end", left = 260f, top = 140f, charWidth = 10f, height = 14f),
        )
        val blocks = listOf(
            PdfTextBlock(
                id = "col_right",
                pageIndex = 0,
                text = rightLines.joinToString("\n") { it.text },
                x = 260f,
                y = 100f,
                width = 90f,
                height = 54f,
                fontSize = 14f,
                fontName = "Helvetica",
                lineCount = 3,
                baseline = 111.2f,
                lines = rightLines,
            ),
            PdfTextBlock(
                id = "col_left",
                pageIndex = 0,
                text = leftLines.joinToString("\n") { it.text },
                x = 40f,
                y = 100f,
                width = 110f,
                height = 54f,
                fontSize = 14f,
                fontName = "Helvetica",
                lineCount = 3,
                baseline = 111.2f,
                lines = leftLines,
            ),
        )
        val index = buildTextMarkupLineIndex(blocks)

        val dragPairs = listOf(
            // Stationary tap (< 3.5f)
            Offset(90f, 107f) to Offset(91f, 107f),
            // Partial horizontal drag on single line
            Offset(101f, 107f) to Offset(149f, 108f),
            // Same-band horizontal drag across both columns
            Offset(80f, 107f) to Offset(310f, 108f),
            // Multi-line drag within left column
            Offset(101f, 107f) to Offset(89f, 147f),
            // Multi-column diagonal drag (left col line 0 -> right col line 2)
            Offset(60f, 107f) to Offset(320f, 147f),
            // Reverse bottom-to-top drag
            Offset(89f, 147f) to Offset(101f, 107f),
        )

        for ((start, end) in dragPairs) {
            val unindexed = computeSelectiveTextMarkupRects(blocks, start, end)
            val indexed = computeSelectiveTextMarkupRects(index, start, end)
            assertEquals("Span count mismatch for drag $start -> $end", unindexed.size, indexed.size)
            for (i in unindexed.indices) {
                assertEquals(unindexed[i].pageIndex, indexed[i].pageIndex)
                assertEquals(unindexed[i].baselinePt, indexed[i].baselinePt, 0.001f)
                assertEquals(unindexed[i].fontSizePt, indexed[i].fontSizePt, 0.001f)
                assertEquals(unindexed[i].rectPt.left, indexed[i].rectPt.left, 0.001f)
                assertEquals(unindexed[i].rectPt.top, indexed[i].rectPt.top, 0.001f)
                assertEquals(unindexed[i].rectPt.right, indexed[i].rectPt.right, 0.001f)
                assertEquals(unindexed[i].rectPt.bottom, indexed[i].rectPt.bottom, 0.001f)
            }
        }
    }

    @Test
    fun indexedSelectiveTextMarkup_densePage150Lines120DragSteps_runsFastAndMatches() {
        val lines = (0 until 150).map { i ->
            val col = i % 2
            val row = i / 2
            glyphLine(
                lineIndex = i,
                text = "Line $i sample dense paragraph text content",
                left = if (col == 0) 40f else 320f,
                top = 40f + row * 12f,
                charWidth = 5.5f,
                height = 10f,
            )
        }
        val blocks = listOf(
            PdfTextBlock(
                id = "dense_page",
                pageIndex = 0,
                text = "dense",
                x = 40f,
                y = 40f,
                width = 520f,
                height = 900f,
                fontSize = 10f,
                fontName = "Helvetica",
                lineCount = lines.size,
                baseline = 48f,
                lines = lines,
            ),
        )
        val index = buildTextMarkupLineIndex(blocks)
        val start = Offset(60f, 45f)

        // Warmup both paths so JIT compilation is settled before timing
        repeat(20) { step ->
            val end = Offset(200f, 50f + step * 5f)
            computeSelectiveTextMarkupRects(index, start, end)
            computeSelectiveTextMarkupRects(blocks, start, end)
        }

        var lastIndexed = emptyList<SelectiveMarkupSpan>()
        var lastUnindexed = emptyList<SelectiveMarkupSpan>()
        // Interleave warmup and timed runs so GC/JIT/scheduler variance affects both paths equally.
        val rounds = 9
        val indexedSamples = LongArray(rounds)
        val unindexedSamples = LongArray(rounds)
        repeat(4) {
            for (step in 1..120) {
                lastIndexed = computeSelectiveTextMarkupRects(index, start, Offset(240f, 45f + step * 6f))
                lastUnindexed = computeSelectiveTextMarkupRects(blocks, start, Offset(240f, 45f + step * 6f))
            }
        }
        for (i in 0 until rounds) {
            val t0 = System.nanoTime()
            for (step in 1..120) {
                lastIndexed = computeSelectiveTextMarkupRects(index, start, Offset(240f, 45f + step * 6f))
            }
            val t1 = System.nanoTime()
            for (step in 1..120) {
                lastUnindexed = computeSelectiveTextMarkupRects(blocks, start, Offset(240f, 45f + step * 6f))
            }
            val t2 = System.nanoTime()
            indexedSamples[i] = t1 - t0
            unindexedSamples[i] = t2 - t1
        }
        indexedSamples.sort()
        unindexedSamples.sort()
        val indexedNs = indexedSamples[rounds / 2]
        val unindexedNs = unindexedSamples[rounds / 2]

        assertEquals(lastUnindexed, lastIndexed)
        assertTrue(lastIndexed.isNotEmpty())
        assertTrue(
            "Expected indexed 120-step drag median (${indexedNs}ns) to be faster than rebuilding per step (${unindexedNs}ns)",
            indexedNs < unindexedNs,
        )
    }

    @Test
    fun computeSelectiveTextSelection_indexedOverloadMatchesBlocksOverloadAcrossAllGestureKinds() {
        val leftLine0 = glyphLine(0, "Hello world", left = 40f, top = 100f, charWidth = 10f, height = 14f)
        val leftLine1 = glyphLine(1, "Second line", left = 40f, top = 120f, charWidth = 10f, height = 14f)
        val leftLine2 = glyphLine(2, "Third line!", left = 40f, top = 140f, charWidth = 10f, height = 14f)
        val leftBlock = PdfTextBlock(
            id = "col_left",
            pageIndex = 0,
            text = "Hello world\nSecond line\nThird line!",
            x = 40f,
            y = 100f,
            width = 110f,
            height = 54f,
            fontSize = 14f,
            fontName = "Helvetica",
            lineCount = 3,
            baseline = 111.2f,
            lines = listOf(leftLine0, leftLine1, leftLine2),
        )
        val rightLine0 = glyphLine(0, "Right col", left = 220f, top = 100f, charWidth = 10f, height = 14f)
        val rightBlock = PdfTextBlock(
            id = "col_right",
            pageIndex = 0,
            text = "Right col",
            x = 220f,
            y = 100f,
            width = 90f,
            height = 14f,
            fontSize = 14f,
            fontName = "Helvetica",
            lineCount = 1,
            baseline = 111.2f,
            lines = listOf(rightLine0),
        )
        val blocks = listOf(leftBlock, rightBlock)
        val index = buildTextMarkupLineIndex(blocks)

        val gestures = listOf(
            // Stationary tap
            Offset(90f, 107f) to Offset(91f, 107f),
            // Single-line partial drag
            Offset(101f, 107f) to Offset(149f, 108f),
            // Same-baseline horizontal drag spanning two blocks
            Offset(101f, 107f) to Offset(269f, 107f),
            // Multi-line top-down drag within left column
            Offset(101f, 107f) to Offset(89f, 147f),
            // Multi-line bottom-up drag within left column
            Offset(89f, 147f) to Offset(101f, 107f),
        )

        for ((start, end) in gestures) {
            val fromBlocks = computeSelectiveTextSelection(blocks, start, end)
            val fromIndex = computeSelectiveTextSelection(index, start, end)
            assertEquals("Spans must match for $start -> $end", fromBlocks.spans, fromIndex.spans)
            assertEquals("Selected text must match for $start -> $end", fromBlocks.selectedText, fromIndex.selectedText)
        }
    }

    @Test
    fun computeSelectiveTextSelection_densePage150Lines120StepDragBenchmark() {
        val lines = (0 until 150).map { i ->
            glyphLine(
                lineIndex = i,
                text = "Line $i selective read text selection benchmark",
                left = 36f,
                top = 40f + i * 14f,
                charWidth = 6f,
                height = 11f,
            )
        }
        val blocks = lines.chunked(10).mapIndexed { blockIdx, chunk ->
            val top = chunk.first().bounds.top
            val bottom = chunk.last().bounds.bottom
            PdfTextBlock(
                id = "dense_sel_block_$blockIdx",
                pageIndex = 0,
                text = chunk.joinToString("\n") { it.text },
                x = 36f,
                y = top,
                width = 300f,
                height = bottom - top,
                fontSize = 11f,
                fontName = "Helvetica",
                lineCount = chunk.size,
                baseline = chunk.first().baselinePt,
                lines = chunk,
            )
        }
        val index = buildTextMarkupLineIndex(blocks)
        val start = Offset(48f, 45f)

        // Warmup
        repeat(15) { step ->
            val end = Offset(240f, 55f + step * 12f)
            computeSelectiveTextSelection(index, start, end)
            computeSelectiveTextSelection(blocks, start, end)
        }

        var lastIndexed = SelectiveTextSelectionResult(emptyList(), "")
        var lastUnindexed = SelectiveTextSelectionResult(emptyList(), "")
        val rounds = 7
        val indexedSamples = LongArray(rounds)
        val unindexedSamples = LongArray(rounds)
        for (r in 0 until rounds) {
            val t0 = System.nanoTime()
            for (step in 1..120) {
                lastIndexed = computeSelectiveTextSelection(index, start, Offset(240f, 50f + step * 14f))
            }
            val t1 = System.nanoTime()
            for (step in 1..120) {
                lastUnindexed = computeSelectiveTextSelection(blocks, start, Offset(240f, 50f + step * 14f))
            }
            val t2 = System.nanoTime()
            indexedSamples[r] = t1 - t0
            unindexedSamples[r] = t2 - t1
        }
        indexedSamples.sort()
        unindexedSamples.sort()
        val indexedNs = indexedSamples[rounds / 2]
        val unindexedNs = unindexedSamples[rounds / 2]

        assertEquals(lastUnindexed.spans, lastIndexed.spans)
        assertEquals(lastUnindexed.selectedText, lastIndexed.selectedText)
        assertTrue(lastIndexed.spans.size >= 100)
        assertTrue(
            "Expected indexed 150-line 120-step selection drag median (${indexedNs}ns) to beat per-step rebuild (${unindexedNs}ns)",
            indexedNs < unindexedNs,
        )
    }
}
