package com.mattar.app.pdf.scene

import android.graphics.RectF
import com.mattar.app.pdf.CaretGeometry
import com.mattar.app.pdf.LiveGlyphLayout
import com.mattar.app.pdf.LivePositionedGlyph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DisplayListCodecTest {
    @Test
    fun rejectsUnsupportedDisplayListVersions() {
        val buffer = DisplayListTestEncoder.encode(
            revision = 1, outlines = emptyList(), glyphs = emptyList(), caretStops = emptyList(),
            selectionRects = emptyList(), underlines = emptyList(),
        )
        for (version in listOf(1, DisplayListCodec.VERSION + 1)) {
            buffer.putShort(4, version.toShort())
            assertThrows(IllegalArgumentException::class.java) {
                DisplayListCodec.decode(buffer, DisplayListCodec.GlyphOutlineCache())
            }
        }
    }

    @Test
    fun highlightSectionIsPresentOnlyWhenFlagged() {
        val rect = DisplayListCodec.HighlightRectRecord(1f, 2f, 10f, 12f, 0xffffff00.toInt())

        fun encode(rects: List<DisplayListCodec.HighlightRectRecord>) = DisplayListTestEncoder.encode(
            revision = 1, outlines = emptyList(), glyphs = emptyList(), caretStops = emptyList(),
            selectionRects = emptyList(), underlines = emptyList(), highlightRects = rects,
        )
        val plain = encode(emptyList())
        val highlighted = encode(listOf(rect))
        assertEquals(plain.remaining() + 2 + 20, highlighted.remaining())
        val cache = DisplayListCodec.GlyphOutlineCache()
        assertEquals(listOf(rect), DisplayListCodec.decode(highlighted, cache).highlightRects)
        highlighted.putShort(6, plain.getShort(6))
        assertTrue(DisplayListCodec.decode(highlighted, cache).highlightRects.isEmpty())
    }

    @Test
    fun encodeAndDecode_roundTripsHeaderDeltaOutlinesGlyphsCaretsSelectionAndUnderlines() {
        val outlineCache = DisplayListCodec.GlyphOutlineCache()
        val outlines = listOf(
            DisplayListTestEncoder.OutlineRecord(
                outlineId = 42,
                ops = listOf(
                    DisplayListCodec.PathOp.MoveTo(10f, 20f),
                    DisplayListCodec.PathOp.LineTo(30f, 20f),
                    DisplayListCodec.PathOp.QuadTo(35f, 25f, 30f, 30f),
                    DisplayListCodec.PathOp.CubicTo(25f, 35f, 15f, 35f, 10f, 30f),
                    DisplayListCodec.PathOp.Close,
                ),
            ),
        )
        val glyphs = listOf(
            DisplayListCodec.PositionedGlyphRecord(
                outlineId = 42,
                xPt = 72f,
                baselinePt = 100f,
                fontSizePt = 14f,
                rotationDeg = 0f,
                colorArgb = 0xFF1A1A1E.toInt(),
                charIndex = 0,
                charUtf16 = 'F',
                renderMode = 0,
                styleFlags = DisplayListCodec.STYLE_BOLD or DisplayListCodec.STYLE_PATH_IN_PAGE_SPACE,
            ),
        )
        val caretStops = listOf(
            CaretGeometry(charIndex = 0, xPt = 72f, yPt = 88f, heightPt = 14f, lineIndex = 0),
            CaretGeometry(charIndex = 1, xPt = 81f, yPt = 88f, heightPt = 14f, lineIndex = 0),
        )
        val selectionRects = listOf(RectF(72f, 88f, 81f, 103f))
        val underlines = listOf(
            DisplayListCodec.UnderlineRecord(
                x0 = 72f,
                y0 = 102f,
                x1 = 81f,
                y1 = 102f,
                strokeWidthPt = 0.8f,
                colorArgb = 0xFF1A1A1E.toInt(),
            ),
        )

        val buffer = DisplayListTestEncoder.encode(
            revision = 9L,
            outlines = outlines,
            glyphs = glyphs,
            caretStops = caretStops,
            selectionRects = selectionRects,
            underlines = underlines,
        )

        val decoded = DisplayListCodec.decode(buffer, outlineCache)
        assertEquals(DisplayListCodec.VERSION, decoded.header.version)
        assertEquals(9L, decoded.header.revision)
        assertEquals(1, decoded.header.outlineCount)
        assertEquals(1, decoded.header.glyphCount)
        assertEquals(2, decoded.header.caretStopCount)
        assertEquals(1, decoded.header.selectionCount)
        assertEquals(1, decoded.header.underlineCount)

        // Delta-synced native Path should now be cached by outlineId
        assertTrue(outlineCache.contains(42))
        assertNotNull(outlineCache.get(42))

        assertEquals('F', decoded.glyphs[0].charUtf16)
        assertEquals(72f, decoded.glyphs[0].xPt, 0.001f)
        assertEquals(81f, decoded.caretStops[1].xPt, 0.001f)
        assertEquals(103f, decoded.selectionRects[0].bottom, 0.001f)
        assertEquals(0.8f, decoded.underlines[0].strokeWidthPt, 0.001f)
    }

    @Test
    fun liveGlyphLayout_withSelection_updatesCaretAndSelectionWithoutRelayout() {
        val g0 = LivePositionedGlyph(
            charIndex = 0,
            char = 'A',
            xPt = 10f,
            baselinePt = 20f,
            advancePt = 8f,
            fontSizePt = 12f,
            horizScale = 1f,
            rotationDegrees = 0f,
            colorArgb = 0xFF000000.toInt(),
            renderMode = 0,
            boundsPt = RectF(10f, 10f, 18f, 22f),
            normalizedPath = null,
            isSerif = false,
            isMono = false,
            isBold = false,
            isItalic = false,
        )
        val g1 = g0.copy(charIndex = 1, char = 'B', xPt = 18f, boundsPt = RectF(18f, 10f, 26f, 22f))
        val stops = listOf(
            CaretGeometry(0, 10f, 10f, 12f, 0),
            CaretGeometry(1, 18f, 10f, 12f, 0),
            CaretGeometry(2, 26f, 10f, 12f, 0),
        )
        val layout = LiveGlyphLayout(
            text = "AB",
            glyphs = listOf(g0, g1),
            caret = stops[2],
            selectionRectsPt = emptyList(),
            totalBoundsPt = RectF(10f, 10f, 26f, 22f),
            caretStops = stops,
        )

        val updated = layout.withSelection(caretIndex = 1, selectionRange = 0..1)
        assertEquals(1, updated.caret.charIndex)
        assertEquals(18f, updated.caret.xPt, 0.001f)
        assertEquals(1, updated.selectionRectsPt.size)
        assertEquals(10f, updated.selectionRectsPt[0].left, 0.001f)

        // Multi-character selection on the same baseline merges into one contiguous band
        val merged = layout.withSelection(caretIndex = 2, selectionRange = 0..2)
        assertEquals(1, merged.selectionRectsPt.size)
        assertEquals(10f, merged.selectionRectsPt[0].left, 0.001f)
        assertEquals(26f, merged.selectionRectsPt[0].right, 0.001f)
    }

    @Test
    fun displayListCodec_v2_roundTripsGraphicsStateFauxBoldAdvanceAndClipPaths() {
        val cache = DisplayListCodec.GlyphOutlineCache()
        val clip = DisplayListCodec.ClipPathRecord(
            evenOdd = true,
            ops = listOf(
                DisplayListCodec.PathOp.MoveTo(50f, 50f),
                DisplayListCodec.PathOp.LineTo(250f, 50f),
                DisplayListCodec.PathOp.LineTo(250f, 150f),
                DisplayListCodec.PathOp.LineTo(50f, 150f),
                DisplayListCodec.PathOp.Close,
            ),
        )
        val glyph = DisplayListCodec.PositionedGlyphRecord(
            outlineId = 99,
            xPt = 72f,
            baselinePt = 100f,
            fontSizePt = 13f,
            rotationDeg = -15f,
            colorArgb = 0xCC112233.toInt(),
            charIndex = 0,
            charUtf16 = 't',
            renderMode = 2,
            styleFlags = DisplayListCodec.STYLE_BOLD or DisplayListCodec.STYLE_PATH_IN_PAGE_SPACE,
            strokeColorArgb = 0xFF445566.toInt(),
            strokeWidthPt = 0.65f,
            advancePt = 4.329f,
            blendMode = DisplayListTestEncoder.BLEND_MULTIPLY,
        )
        val outline = DisplayListTestEncoder.OutlineRecord(
            outlineId = 99,
            ops = listOf(
                DisplayListCodec.PathOp.MoveTo(72f, 90f),
                DisplayListCodec.PathOp.LineTo(76f, 90f),
                DisplayListCodec.PathOp.LineTo(76f, 100f),
                DisplayListCodec.PathOp.Close,
            ),
        )

        val buf = DisplayListTestEncoder.encode(
            revision = 12L,
            outlines = listOf(outline),
            glyphs = listOf(glyph),
            caretStops = listOf(CaretGeometry(0, 72f, 89f, 13f, 0), CaretGeometry(1, 76.329f, 89f, 13f, 0)),
            selectionRects = listOf(RectF(72f, 89f, 76.329f, 103f)),
            underlines = emptyList(),
            clipPaths = listOf(clip),
        )

        val decoded = DisplayListCodec.decode(buf, cache)
        assertEquals(DisplayListCodec.VERSION, decoded.header.version)
        assertTrue((decoded.header.flags and DisplayListTestEncoder.FLAG_HAS_GRAPHICS_STATE) != 0)
        assertEquals(1, decoded.glyphs.size)
        val dg = decoded.glyphs[0]
        assertEquals(2, dg.renderMode)
        assertEquals(DisplayListTestEncoder.BLEND_MULTIPLY, dg.blendMode)
        assertEquals(0xFF445566.toInt(), dg.strokeColorArgb)
        assertEquals(0.65f, dg.strokeWidthPt, 0.001f)
        assertEquals(4.329f, dg.advancePt, 0.001f)
        assertEquals(1, decoded.clipPaths.size)
        assertTrue(decoded.clipPaths[0].evenOdd)
        assertEquals(5, decoded.clipPaths[0].ops.size)

        // Verify toLiveGlyphLayout preserves exact advancePt and clipPaths
        val live = DisplayListCodec.toLiveGlyphLayout("t", buf, cache, 1, RectF(72f, 88f, 80f, 103f))
        assertNotNull(live)
        assertEquals(4.329f, live!!.glyphs[0].advancePt, 0.001f)
        assertEquals(DisplayListTestEncoder.BLEND_MULTIPLY, live.glyphs[0].blendMode)
        assertEquals(1, live.clipPaths.size)
        assertTrue(cache.contains(99))
    }

    @Test
    fun streamDeltaJournal_roundTripsPageContentWithoutWholeFileSnapshot() = kotlinx.coroutines.runBlocking {
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
        )
        val tempDir = java.nio.file.Files.createTempDirectory("mattar_stream_delta_test").toFile()
        try {
            val pdfFile = java.io.File(tempDir, "working.pdf")
            com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
                val page = com.tom_roush.pdfbox.pdmodel.PDPage()
                doc.addPage(page)
                com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Original")
                    cs.endText()
                }
                doc.save(pdfFile)
            }

            val journalDir = java.io.File(tempDir, "snapshots").apply { mkdirs() }
            val journal = com.mattar.app.document.session.CommandUndoRedoJournal(journalDir)

            val beforeBytes = com.mattar.app.document.session.PdfPageStreamDelta.readPageContentBytes(pdfFile, 0)
            // Mutate page 0 content stream via PdfBoxMemory.load
            com.mattar.app.pdf.PdfBoxMemory.load(pdfFile).use { doc ->
                val page = doc.getPage(0)
                com.tom_roush.pdfbox.pdmodel.PDPageContentStream(
                    doc,
                    page,
                    com.tom_roush.pdfbox.pdmodel.PDPageContentStream.AppendMode.OVERWRITE,
                    true,
                ).use { cs ->
                    cs.beginText()
                    cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Edited")
                    cs.endText()
                }
                doc.save(pdfFile)
            }
            val afterBytes = com.mattar.app.document.session.PdfPageStreamDelta.readPageContentBytes(pdfFile, 0)
            assertTrue(!beforeBytes.contentEquals(afterBytes))

            journal.pushCommand(
                com.mattar.app.document.session.StreamDeltaTextEditCommand(
                    pageIndex = 0,
                    label = "Text edited",
                    blockId = "page_0",
                    isFormatChange = true,
                    sessionDir = journalDir,
                    initialDelta = com.mattar.app.document.session.PdfPageStreamDelta.CapturedDelta(
                        pageIndex = 0,
                        beforeStreams = mapOf("" to beforeBytes),
                        afterStreams = mapOf("" to afterBytes),
                    ),
                ),
            )
            // Zero full-PDF snapshot files should exist on disk
            val snapshotPdfs = journalDir.listFiles()?.filter { it.extension == "pdf" }.orEmpty()
            assertEquals(0, snapshotPdfs.size)

            val undone = journal.undo(pdfFile)
            assertNotNull(undone)
            val restoredBytes = com.mattar.app.document.session.PdfPageStreamDelta.readPageContentBytes(pdfFile, 0)
            assertTrue(String(restoredBytes).contains("Original"))

            val redone = journal.redo(pdfFile)
            assertNotNull(redone)
            val reappliedBytes = com.mattar.app.document.session.PdfPageStreamDelta.readPageContentBytes(pdfFile, 0)
            assertTrue(String(reappliedBytes).contains("Edited"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun displayListCodec_originRelativeOutlineCacheSizeStaysConstantWhenGlyphsShift() {
        val cache = DisplayListCodec.GlyphOutlineCache()
        val localOps = listOf(
            DisplayListCodec.PathOp.MoveTo(0f, -10f),
            DisplayListCodec.PathOp.LineTo(8f, -10f),
            DisplayListCodec.PathOp.LineTo(8f, 0f),
            DisplayListCodec.PathOp.Close,
        )

        val frame1 = DisplayListTestEncoder.encode(
            revision = 1L,
            outlines = listOf(DisplayListTestEncoder.OutlineRecord(10, localOps)),
            glyphs = listOf(
                DisplayListCodec.PositionedGlyphRecord(
                    outlineId = 10, xPt = 50f, baselinePt = 100f, fontSizePt = 12f,
                    rotationDeg = 0f, colorArgb = 0xFF000000.toInt(), charIndex = 0,
                    charUtf16 = 'a', renderMode = 0, styleFlags = 0,
                ),
                DisplayListCodec.PositionedGlyphRecord(
                    outlineId = 10, xPt = 58f, baselinePt = 100f, fontSizePt = 12f,
                    rotationDeg = 0f, colorArgb = 0xFF000000.toInt(), charIndex = 1,
                    charUtf16 = 'a', renderMode = 0, styleFlags = 0,
                ),
            ),
            caretStops = emptyList(),
            selectionRects = emptyList(),
            underlines = emptyList(),
        )
        DisplayListCodec.decode(frame1, cache)
        assertEquals(1, cache.size())

        // Frame 2 shifts both glyphs right without sending any new outlines
        val frame2 = DisplayListTestEncoder.encode(
            revision = 2L,
            outlines = emptyList(),
            glyphs = listOf(
                DisplayListCodec.PositionedGlyphRecord(
                    outlineId = 10, xPt = 64f, baselinePt = 100f, fontSizePt = 12f,
                    rotationDeg = 0f, colorArgb = 0xFF000000.toInt(), charIndex = 0,
                    charUtf16 = 'a', renderMode = 0, styleFlags = 0,
                ),
                DisplayListCodec.PositionedGlyphRecord(
                    outlineId = 10, xPt = 72f, baselinePt = 100f, fontSizePt = 12f,
                    rotationDeg = 0f, colorArgb = 0xFF000000.toInt(), charIndex = 1,
                    charUtf16 = 'a', renderMode = 0, styleFlags = 0,
                ),
            ),
            caretStops = emptyList(),
            selectionRects = emptyList(),
            underlines = emptyList(),
        )
        val decoded2 = DisplayListCodec.decode(frame2, cache)
        assertEquals(0, decoded2.header.outlineCount)
        assertEquals(1, cache.size())
        assertEquals(64f, decoded2.glyphs[0].xPt, 0.001f)
        assertEquals(72f, decoded2.glyphs[1].xPt, 0.001f)
    }
}
