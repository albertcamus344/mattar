package com.mattar.app.pdf.scene

import android.graphics.Path
import android.graphics.RectF
import com.mattar.app.model.isCombiningMarkCodePoint
import com.mattar.app.model.snapUtf16ToCodePointBoundary
import com.mattar.app.pdf.CaretGeometry
import com.mattar.app.pdf.LiveGlyphLayout
import com.mattar.app.pdf.LivePositionedGlyph
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Versioned, little-endian flat binary display list protocol ("MTRD") shared byte-for-byte
 * between the portable Rust `mattar-core` engine (UniFFI / WASM) and the Android Compose/Skia host.
 *
 * Wire Layout (Little Endian):
 * -----------------------------------------------------------------------------
 * [0..32)  Header (32 bytes):
 *   0..4   magic           = 0x4452544D ("MTRD" ASCII)
 *   4..6   version         = 2u16
 *   6..8   flags           = u16 (bit 0 = deltaOutlines, bit 1 = hasUnderlines, bit 2 = hasGraphicsState)
 *   8..16  revision        = u64
 *   16..20 outlineCount    = u32
 *   20..24 glyphCount      = u32
 *   24..28 caretStopCount  = u32
 *   28..30 selectionCount  = u16
 *   30..32 underlineCount  = u16
 *
 * Section 1 — Delta-Synced Glyph Outline Dictionary (repeated `outlineCount` times):
 *   outlineId: u32
 *   opCount: u32
 *   repeated `opCount` times:
 *     opTag: u8 (0 = MoveTo(x,y), 1 = LineTo(x,y), 2 = QuadTo(cx,cy,x,y),
 *                3 = CubicTo(c1x,c1y,c2x,c2y,x,y), 4 = Close)
 *     followed by 0, 2, 4, or 6 IEEE-754 f32 coordinates in visual page points.
 *
 * Section 2 — Positioned Glyph Table:
 *   stride = 44 bytes:
 *   0..4   outlineId       = u32 (0 = no vector outline)
 *   4..8   xPt             = f32
 *   8..12  baselinePt      = f32
 *   12..16 fontSizePt      = f32
 *   16..20 rotationDeg     = f32
 *   20..24 colorArgb       = u32
 *   24..28 charIndex       = u32
 *   28..30 charUtf16       = u16
 *   30     renderAndBlend  = u8 (low 3 bits = renderMode, high 5 bits = blendMode)
 *   31     styleFlags      = u8 (bit 0 = bold, bit 1 = italic, bit 2 = serif,
 *                                bit 3 = mono, bit 4 = ligatureContinuation,
 *                                bit 5 = pathInPageSpace)
 *   32..36 strokeColorArgb = u32
 *   36..40 strokeWidthPt   = f32
 *   40..44 advancePt       = f32
 *
 * Section 3 — Caret Stops (fixed stride = 20 bytes * `caretStopCount`):
 *   charIndex: u32, xPt: f32, yPt: f32, heightPt: f32, lineIndex: u32
 *
 * Section 4 — Selection Rects (fixed stride = 16 bytes * `selectionCount`):
 *   left: f32, top: f32, right: f32, bottom: f32
 *
 * Section 5 — Underline Segments (fixed stride = 24 bytes * `underlineCount`):
 *   x0: f32, y0: f32, x1: f32, y1: f32, strokeWidthPt: f32, colorArgb: u32
 *
 * Section 6 — Active PDF Clipping Paths (`W` / `W*`) in visual page points:
 *   clipCount: u16
 *   repeated `clipCount` times:
 *     evenOdd: u8 (0 = nonzero winding, 1 = even-odd)
 *     opCount: u32 + ops (same encoding as Section 1)
 * -----------------------------------------------------------------------------
 */
object DisplayListCodec {
    const val MAGIC: Int = 0x4452544D // "MTRD" in little-endian
    const val VERSION: Int = 2
    const val HEADER_BYTES: Int = 32
    const val HIGHLIGHT_RECT_STRIDE_BYTES: Int = 20

    const val FLAG_HAS_HIGHLIGHTS: Int = 1 shl 3

    const val STYLE_BOLD: Int = 1 shl 0
    const val STYLE_ITALIC: Int = 1 shl 1
    const val STYLE_SERIF: Int = 1 shl 2
    const val STYLE_MONO: Int = 1 shl 3
    const val STYLE_LIGATURE_CONT: Int = 1 shl 4
    const val STYLE_PATH_IN_PAGE_SPACE: Int = 1 shl 5

    const val OP_MOVE_TO: Byte = 0
    const val OP_LINE_TO: Byte = 1
    const val OP_QUAD_TO: Byte = 2
    const val OP_CUBIC_TO: Byte = 3
    const val OP_CLOSE: Byte = 4

    const val BLEND_NORMAL: Int = 0

    data class Header(
        val version: Int,
        val flags: Int,
        val revision: Long,
        val outlineCount: Int,
        val glyphCount: Int,
        val caretStopCount: Int,
        val selectionCount: Int,
        val underlineCount: Int,
    )

    data class ClipPathRecord(
        val evenOdd: Boolean,
        val ops: List<PathOp>,
    )

    sealed interface PathOp {
        data class MoveTo(val x: Float, val y: Float) : PathOp

        data class LineTo(val x: Float, val y: Float) : PathOp

        data class QuadTo(val cx: Float, val cy: Float, val x: Float, val y: Float) : PathOp

        data class CubicTo(
            val c1x: Float,
            val c1y: Float,
            val c2x: Float,
            val c2y: Float,
            val x: Float,
            val y: Float,
        ) : PathOp

        data object Close : PathOp
    }

    data class PositionedGlyphRecord(
        val outlineId: Int,
        val xPt: Float,
        val baselinePt: Float,
        val fontSizePt: Float,
        val rotationDeg: Float,
        val colorArgb: Int,
        val charIndex: Int,
        val charUtf16: Char,
        val renderMode: Int,
        val styleFlags: Int,
        val strokeColorArgb: Int = colorArgb,
        val strokeWidthPt: Float = 0f,
        val advancePt: Float = 0f,
        val blendMode: Int = BLEND_NORMAL,
    )

    data class UnderlineRecord(
        val x0: Float,
        val y0: Float,
        val x1: Float,
        val y1: Float,
        val strokeWidthPt: Float,
        val colorArgb: Int,
    )

    data class HighlightRectRecord(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val colorArgb: Int,
    )

    data class DecodedDisplayList(
        val header: Header,
        val glyphs: List<PositionedGlyphRecord>,
        val caretStops: List<CaretGeometry>,
        val selectionRects: List<RectF>,
        val underlines: List<UnderlineRecord>,
        val highlightRects: List<HighlightRectRecord> = emptyList(),
        val clipPaths: List<ClipPathRecord> = emptyList(),
    )

    /**
     * Session-scoped cache of native [Path] outlines synchronized incrementally via `outlineId`.
     * Once an outline is decoded on the first keystroke, subsequent frames only pass its 4-byte ID.
     */
    class GlyphOutlineCache {
        private val paths = HashMap<Int, Path>(128)

        fun contains(outlineId: Int): Boolean = paths.containsKey(outlineId)

        fun get(outlineId: Int): Path? = paths[outlineId]

        fun put(outlineId: Int, path: Path) {
            paths[outlineId] = path
        }

        fun size(): Int = paths.size

        fun clear() {
            paths.clear()
        }
    }

    fun decode(
        source: ByteBuffer,
        outlineCache: GlyphOutlineCache,
    ): DecodedDisplayList {
        val buf = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        buf.position(0)
        require(buf.remaining() >= HEADER_BYTES) { "MTRD buffer truncated: ${buf.remaining()} bytes" }

        val magic = buf.int
        require(magic == MAGIC) { "Invalid MTRD magic: 0x${magic.toString(16)}" }
        val version = buf.short.toInt() and 0xFFFF
        require(version == VERSION) { "Unsupported MTRD version: $version" }
        val flags = buf.short.toInt() and 0xFFFF
        val revision = buf.long
        val outlineCount = buf.int
        val glyphCount = buf.int
        val caretStopCount = buf.int
        val selectionCount = buf.short.toInt() and 0xFFFF
        val underlineCount = buf.short.toInt() and 0xFFFF

        val header = Header(
            version = version,
            flags = flags,
            revision = revision,
            outlineCount = outlineCount,
            glyphCount = glyphCount,
            caretStopCount = caretStopCount,
            selectionCount = selectionCount,
            underlineCount = underlineCount,
        )

        // Section 1: Delta-synced native Path cache
        for (i in 0 until outlineCount) {
            val outlineId = buf.int
            val path = readAndroidPath(buf, evenOdd = false)
            outlineCache.put(outlineId, path)
        }

        // Section 2: Positioned glyphs
        val glyphs = ArrayList<PositionedGlyphRecord>(glyphCount)
        for (i in 0 until glyphCount) {
            val outlineId = buf.int
            val xPt = buf.float
            val baselinePt = buf.float
            val fontSizePt = buf.float
            val rotationDeg = buf.float
            val colorArgb = buf.int
            val charIndex = buf.int
            val charUtf16 = (buf.short.toInt() and 0xFFFF).toChar()
            val rawRender = buf.get().toInt() and 0xFF
            val styleFlags = buf.get().toInt() and 0xFF

            val renderMode = rawRender and 0x07
            val blendMode = rawRender ushr 3
            val strokeColorArgb = buf.int
            val strokeWidthPt = buf.float
            val advancePt = buf.float

            glyphs.add(
                PositionedGlyphRecord(
                    outlineId = outlineId,
                    xPt = xPt,
                    baselinePt = baselinePt,
                    fontSizePt = fontSizePt,
                    rotationDeg = rotationDeg,
                    colorArgb = colorArgb,
                    charIndex = charIndex,
                    charUtf16 = charUtf16,
                    renderMode = renderMode,
                    styleFlags = styleFlags,
                    strokeColorArgb = strokeColorArgb,
                    strokeWidthPt = strokeWidthPt,
                    advancePt = advancePt,
                    blendMode = blendMode,
                ),
            )
        }

        // Section 3: Caret stops
        val caretStops = ArrayList<CaretGeometry>(caretStopCount)
        for (i in 0 until caretStopCount) {
            caretStops.add(
                CaretGeometry(
                    charIndex = buf.int,
                    xPt = buf.float,
                    yPt = buf.float,
                    heightPt = buf.float,
                    lineIndex = buf.int,
                ),
            )
        }

        // Section 4: Selection rects
        val selectionRects = ArrayList<RectF>(selectionCount)
        for (i in 0 until selectionCount) {
            selectionRects.add(RectF(buf.float, buf.float, buf.float, buf.float))
        }

        // Section 5: Underline segments
        val underlines = ArrayList<UnderlineRecord>(underlineCount)
        for (i in 0 until underlineCount) {
            underlines.add(
                UnderlineRecord(
                    x0 = buf.float,
                    y0 = buf.float,
                    x1 = buf.float,
                    y1 = buf.float,
                    strokeWidthPt = buf.float,
                    colorArgb = buf.int,
                ),
            )
        }

        // Section 6 (v2): Active PDF clipping paths
        val clipPaths = ArrayList<ClipPathRecord>()
        if (buf.remaining() >= 2) {
            val clipCount = buf.short.toInt() and 0xFFFF
            for (i in 0 until clipCount) {
                if (buf.remaining() < 5) break
                val evenOdd = buf.get().toInt() != 0
                val ops = readPathOps(buf)
                clipPaths.add(ClipPathRecord(evenOdd = evenOdd, ops = ops))
            }
        }

        // Section 7 (v2, optional): Text background highlight bands
        val highlightRects = ArrayList<HighlightRectRecord>()
        if (flags and FLAG_HAS_HIGHLIGHTS != 0 && buf.remaining() >= 2) {
            val hlCount = buf.short.toInt() and 0xFFFF
            for (i in 0 until hlCount) {
                if (buf.remaining() < HIGHLIGHT_RECT_STRIDE_BYTES) break
                highlightRects.add(
                    HighlightRectRecord(
                        left = buf.float,
                        top = buf.float,
                        right = buf.float,
                        bottom = buf.float,
                        colorArgb = buf.int,
                    ),
                )
            }
        }

        return DecodedDisplayList(
            header = header,
            glyphs = glyphs,
            caretStops = caretStops,
            selectionRects = selectionRects,
            underlines = underlines,
            highlightRects = highlightRects,
            clipPaths = clipPaths,
        )
    }

    /**
     * Decodes a native Rust `mattar-core` MTRD [ByteBuffer] directly into a [LiveGlyphLayout] while
     * synchronizing any newly delivered glyph outlines into [outlineCache].
     */
    private fun buildScalarToUtf16Table(text: String): IntArray {
        val offsets = IntArray(text.codePointCount(0, text.length) + 1)
        var sIdx = 0
        var uIdx = 0
        while (uIdx < text.length) {
            offsets[sIdx++] = uIdx
            uIdx += Character.charCount(text.codePointAt(uIdx))
        }
        offsets[sIdx] = text.length
        return offsets
    }

    private fun mapScalarIndex(offsets: IntArray, scalarIndex: Int): Int {
        if (offsets.isEmpty()) return 0
        return offsets[scalarIndex.coerceIn(0, offsets.lastIndex)]
    }

    fun toLiveGlyphLayout(
        text: String,
        buffer: ByteBuffer,
        outlineCache: GlyphOutlineCache,
        caretIndex: Int,
        fallbackBoundsPt: RectF,
    ): LiveGlyphLayout? {
        val decoded = decode(buffer, outlineCache)
        val scalarToUtf16 = buildScalarToUtf16Table(text)
        val glyphs = ArrayList<LivePositionedGlyph>(decoded.glyphs.size)
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        for (i in decoded.glyphs.indices) {
            val g = decoded.glyphs[i]
            val utf16CharIdx = mapScalarIndex(scalarToUtf16, g.charIndex)
            val charCodePoint = if (utf16CharIdx < text.length) text.codePointAt(utf16CharIdx) else g.charUtf16.code
            val charValue = text.getOrNull(utf16CharIdx) ?: g.charUtf16
            val isCombining = isCombiningMarkCodePoint(charCodePoint)
            val exactAdvance = if (g.advancePt > 0.01f) {
                g.advancePt
            } else if (isCombining) {
                0f
            } else {
                val next = decoded.glyphs.getOrNull(i + 1)
                if (next != null && abs(next.baselinePt - g.baselinePt) < g.fontSizePt * 0.5f && next.xPt > g.xPt) {
                    (next.xPt - g.xPt).coerceAtLeast(g.fontSizePt * 0.15f)
                } else {
                    (g.fontSizePt * if (charValue == ' ') 0.28f else 0.55f).coerceAtLeast(1f)
                }
            }
            val bounds = RectF(
                g.xPt,
                g.baselinePt - g.fontSizePt * 0.84f,
                g.xPt + exactAdvance,
                g.baselinePt + g.fontSizePt * 0.22f,
            )
            if (bounds.left < minX) minX = bounds.left
            if (bounds.top < minY) minY = bounds.top
            if (bounds.right > maxX) maxX = bounds.right
            if (bounds.bottom > maxY) maxY = bounds.bottom

            val flags = g.styleFlags
            glyphs.add(
                LivePositionedGlyph(
                    charIndex = utf16CharIdx,
                    char = charValue,
                    xPt = g.xPt,
                    baselinePt = g.baselinePt,
                    advancePt = exactAdvance,
                    fontSizePt = g.fontSizePt,
                    horizScale = 1f,
                    rotationDegrees = g.rotationDeg,
                    colorArgb = g.colorArgb,
                    renderMode = g.renderMode,
                    boundsPt = bounds,
                    normalizedPath = if (g.outlineId != 0) outlineCache.get(g.outlineId) else null,
                    isSerif = (flags and STYLE_SERIF) != 0,
                    isMono = (flags and STYLE_MONO) != 0,
                    isBold = (flags and STYLE_BOLD) != 0,
                    isItalic = (flags and STYLE_ITALIC) != 0,
                    pathInPageSpace = (flags and STYLE_PATH_IN_PAGE_SPACE) != 0,
                    strokeColorArgb = g.strokeColorArgb,
                    strokeWidthPt = g.strokeWidthPt,
                    blendMode = g.blendMode,
                ),
            )
        }

        val totalBounds = if (minX.isFinite() && maxX > minX) {
            RectF(minX, minY, maxX, maxY)
        } else {
            RectF(fallbackBoundsPt)
        }

        val mappedCaretStops = decoded.caretStops.map { c ->
            c.copy(charIndex = mapScalarIndex(scalarToUtf16, c.charIndex))
        }
        val safeCaretIdx = snapUtf16ToCodePointBoundary(text, caretIndex)
        val caret = mappedCaretStops.firstOrNull { it.charIndex == safeCaretIdx }
            ?: mappedCaretStops.lastOrNull { it.charIndex <= safeCaretIdx }
            ?: mappedCaretStops.lastOrNull()
            ?: CaretGeometry(
                charIndex = safeCaretIdx,
                xPt = fallbackBoundsPt.left,
                yPt = fallbackBoundsPt.top,
                heightPt = fallbackBoundsPt.height().coerceAtLeast(6f),
                lineIndex = 0,
            )

        val underlines = decoded.underlines.map { u -> (u.x0 to u.y0) to (u.x1 to u.y1) }

        return LiveGlyphLayout(
            text = text,
            glyphs = glyphs,
            caret = caret,
            selectionRectsPt = decoded.selectionRects,
            totalBoundsPt = totalBounds,
            underlineSegmentsPt = underlines,
            caretStops = mappedCaretStops,
            clipPaths = decoded.clipPaths,
            highlightRectsPt = decoded.highlightRects,
        )
    }

    private fun readPathOps(buf: ByteBuffer): List<PathOp> {
        val opCount = buf.int
        val ops = ArrayList<PathOp>(opCount.coerceAtLeast(0))
        for (j in 0 until opCount) {
            when (buf.get()) {
                OP_MOVE_TO -> ops.add(PathOp.MoveTo(buf.float, buf.float))
                OP_LINE_TO -> ops.add(PathOp.LineTo(buf.float, buf.float))
                OP_QUAD_TO -> ops.add(PathOp.QuadTo(buf.float, buf.float, buf.float, buf.float))
                OP_CUBIC_TO -> ops.add(
                    PathOp.CubicTo(
                        buf.float, buf.float,
                        buf.float, buf.float,
                        buf.float, buf.float,
                    ),
                )
                OP_CLOSE -> ops.add(PathOp.Close)
            }
        }
        return ops
    }

    private fun readAndroidPath(buf: ByteBuffer, evenOdd: Boolean): Path {
        val opCount = buf.int
        val path = Path()
        path.fillType = if (evenOdd) Path.FillType.EVEN_ODD else Path.FillType.WINDING
        for (j in 0 until opCount) {
            when (buf.get()) {
                OP_MOVE_TO -> path.moveTo(buf.float, buf.float)
                OP_LINE_TO -> path.lineTo(buf.float, buf.float)
                OP_QUAD_TO -> path.quadTo(buf.float, buf.float, buf.float, buf.float)
                OP_CUBIC_TO -> path.cubicTo(
                    buf.float, buf.float,
                    buf.float, buf.float,
                    buf.float, buf.float,
                )
                OP_CLOSE -> path.close()
            }
        }
        return path
    }
}
