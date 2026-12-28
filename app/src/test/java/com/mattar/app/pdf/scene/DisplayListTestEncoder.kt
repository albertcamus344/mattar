package com.mattar.app.pdf.scene

import android.graphics.RectF
import com.mattar.app.pdf.CaretGeometry
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Test-only MTRD v2 binary display-list encoder for constructing synthetic buffers
 * in JVM unit tests without requiring native Rust `mattar-core` binaries.
 */
object DisplayListTestEncoder {
    const val GLYPH_STRIDE_V2_BYTES: Int = 44
    const val CARET_STRIDE_BYTES: Int = 20
    const val RECT_STRIDE_BYTES: Int = 16
    const val UNDERLINE_STRIDE_BYTES: Int = 24
    const val FLAG_DELTA_OUTLINES: Int = 1 shl 0
    const val FLAG_HAS_UNDERLINES: Int = 1 shl 1
    const val FLAG_HAS_GRAPHICS_STATE: Int = 1 shl 2
    const val BLEND_MULTIPLY: Int = 1

    data class OutlineRecord(
        val outlineId: Int,
        val ops: List<DisplayListCodec.PathOp>,
    )

    fun encode(
        revision: Long,
        outlines: List<OutlineRecord>,
        glyphs: List<DisplayListCodec.PositionedGlyphRecord>,
        caretStops: List<CaretGeometry>,
        selectionRects: List<RectF>,
        underlines: List<DisplayListCodec.UnderlineRecord>,
        highlightRects: List<DisplayListCodec.HighlightRectRecord> = emptyList(),
        clipPaths: List<DisplayListCodec.ClipPathRecord> = emptyList(),
        isDeltaOutlines: Boolean = true,
        direct: Boolean = false,
    ): ByteBuffer {
        var outlineBytes = 0
        for (outline in outlines) {
            outlineBytes += 8 + encodedOpsByteSize(outline.ops)
        }
        var clipBytes = 2 // clipCount: u16
        val maxClips = clipPaths.size.coerceAtMost(0xFFFF)
        for (i in 0 until maxClips) {
            clipBytes += 1 + 4 + encodedOpsByteSize(clipPaths[i].ops)
        }
        val maxHl = highlightRects.size.coerceAtMost(0xFFFF)
        val hlBytes = if (maxHl > 0) 2 + maxHl * DisplayListCodec.HIGHLIGHT_RECT_STRIDE_BYTES else 0

        val totalBytes = DisplayListCodec.HEADER_BYTES +
            outlineBytes +
            glyphs.size * GLYPH_STRIDE_V2_BYTES +
            caretStops.size * CARET_STRIDE_BYTES +
            selectionRects.size * RECT_STRIDE_BYTES +
            underlines.size * UNDERLINE_STRIDE_BYTES +
            clipBytes +
            hlBytes

        val buf = (if (direct) ByteBuffer.allocateDirect(totalBytes) else ByteBuffer.allocate(totalBytes))
            .order(ByteOrder.LITTLE_ENDIAN)

        var flags = FLAG_HAS_GRAPHICS_STATE
        if (isDeltaOutlines) flags = flags or FLAG_DELTA_OUTLINES
        if (underlines.isNotEmpty()) flags = flags or FLAG_HAS_UNDERLINES
        if (highlightRects.isNotEmpty()) flags = flags or DisplayListCodec.FLAG_HAS_HIGHLIGHTS

        // Header (32 bytes)
        buf.putInt(DisplayListCodec.MAGIC)
        buf.putShort(DisplayListCodec.VERSION.toShort())
        buf.putShort(flags.toShort())
        buf.putLong(revision)
        buf.putInt(outlines.size)
        buf.putInt(glyphs.size)
        buf.putInt(caretStops.size)
        buf.putShort(selectionRects.size.coerceAtMost(0xFFFF).toShort())
        buf.putShort(underlines.size.coerceAtMost(0xFFFF).toShort())

        // Section 1: Outlines
        for (outline in outlines) {
            buf.putInt(outline.outlineId)
            writePathOps(buf, outline.ops)
        }

        // Section 2: Positioned glyphs (v2: 44-byte stride)
        for (g in glyphs) {
            buf.putInt(g.outlineId)
            buf.putFloat(g.xPt)
            buf.putFloat(g.baselinePt)
            buf.putFloat(g.fontSizePt)
            buf.putFloat(g.rotationDeg)
            buf.putInt(g.colorArgb)
            buf.putInt(g.charIndex)
            buf.putShort(g.charUtf16.code.toShort())
            val renderAndBlend = (g.renderMode and 0x07) or ((g.blendMode and 0x1F) shl 3)
            buf.put(renderAndBlend.toByte())
            buf.put(g.styleFlags.toByte())
            buf.putInt(g.strokeColorArgb)
            buf.putFloat(g.strokeWidthPt)
            buf.putFloat(g.advancePt)
        }

        // Section 3: Caret stops
        for (c in caretStops) {
            buf.putInt(c.charIndex)
            buf.putFloat(c.xPt)
            buf.putFloat(c.yPt)
            buf.putFloat(c.heightPt)
            buf.putInt(c.lineIndex)
        }

        // Section 4: Selection rects
        val maxSel = selectionRects.size.coerceAtMost(0xFFFF)
        for (i in 0 until maxSel) {
            val r = selectionRects[i]
            buf.putFloat(r.left)
            buf.putFloat(r.top)
            buf.putFloat(r.right)
            buf.putFloat(r.bottom)
        }

        // Section 5: Underline segments
        val maxUl = underlines.size.coerceAtMost(0xFFFF)
        for (i in 0 until maxUl) {
            val u = underlines[i]
            buf.putFloat(u.x0)
            buf.putFloat(u.y0)
            buf.putFloat(u.x1)
            buf.putFloat(u.y1)
            buf.putFloat(u.strokeWidthPt)
            buf.putInt(u.colorArgb)
        }

        // Section 6: Clipping paths
        buf.putShort(maxClips.toShort())
        for (i in 0 until maxClips) {
            val clip = clipPaths[i]
            buf.put(if (clip.evenOdd) 1.toByte() else 0.toByte())
            writePathOps(buf, clip.ops)
        }

        // Section 7 (v2, optional): Text background highlight bands
        if (maxHl > 0) buf.putShort(maxHl.toShort())
        for (i in 0 until maxHl) {
            val hl = highlightRects[i]
            buf.putFloat(hl.left)
            buf.putFloat(hl.top)
            buf.putFloat(hl.right)
            buf.putFloat(hl.bottom)
            buf.putInt(hl.colorArgb)
        }

        buf.flip()
        return buf
    }

    private fun encodedOpsByteSize(ops: List<DisplayListCodec.PathOp>): Int {
        var bytes = 0
        for (op in ops) {
            bytes += 1 + when (op) {
                is DisplayListCodec.PathOp.MoveTo -> 8
                is DisplayListCodec.PathOp.LineTo -> 8
                is DisplayListCodec.PathOp.QuadTo -> 16
                is DisplayListCodec.PathOp.CubicTo -> 24
                DisplayListCodec.PathOp.Close -> 0
            }
        }
        return bytes
    }

    private fun writePathOps(buf: ByteBuffer, ops: List<DisplayListCodec.PathOp>) {
        buf.putInt(ops.size)
        for (op in ops) {
            when (op) {
                is DisplayListCodec.PathOp.MoveTo -> {
                    buf.put(DisplayListCodec.OP_MOVE_TO)
                    buf.putFloat(op.x)
                    buf.putFloat(op.y)
                }
                is DisplayListCodec.PathOp.LineTo -> {
                    buf.put(DisplayListCodec.OP_LINE_TO)
                    buf.putFloat(op.x)
                    buf.putFloat(op.y)
                }
                is DisplayListCodec.PathOp.QuadTo -> {
                    buf.put(DisplayListCodec.OP_QUAD_TO)
                    buf.putFloat(op.cx)
                    buf.putFloat(op.cy)
                    buf.putFloat(op.x)
                    buf.putFloat(op.y)
                }
                is DisplayListCodec.PathOp.CubicTo -> {
                    buf.put(DisplayListCodec.OP_CUBIC_TO)
                    buf.putFloat(op.c1x)
                    buf.putFloat(op.c1y)
                    buf.putFloat(op.c2x)
                    buf.putFloat(op.c2y)
                    buf.putFloat(op.x)
                    buf.putFloat(op.y)
                }
                DisplayListCodec.PathOp.Close -> buf.put(DisplayListCodec.OP_CLOSE)
            }
        }
    }
}
