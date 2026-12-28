use std::collections::HashSet;

use crate::scene::OutlineOp;
use crate::text::shaper::ShapedTextLayout;

/// Byte-for-byte compatible with Kotlin `com.mattar.app.pdf.scene.DisplayListCodec`.
///
/// MTRD v2 extends v1 with:
/// - 44-byte glyph stride carrying `strokeColorArgb`, `strokeWidthPt`, `advancePt`,
///   and `renderMode | (blendMode << 3)`
/// - Section 6: Active PDF clipping paths (`W` / `W*`) in visual page points
pub const MAGIC: u32 = 0x4452_544D; // "MTRD"
pub const VERSION: u16 = 2;
pub const FLAG_DELTA_OUTLINES: u16 = 1 << 0;
pub const FLAG_HAS_UNDERLINES: u16 = 1 << 1;
pub const FLAG_HAS_GRAPHICS_STATE: u16 = 1 << 2;
pub const FLAG_HAS_HIGHLIGHTS: u16 = 1 << 3;

pub const STYLE_BOLD: u8 = 1 << 0;
pub const STYLE_ITALIC: u8 = 1 << 1;
pub const STYLE_SERIF: u8 = 1 << 2;
pub const STYLE_MONO: u8 = 1 << 3;
pub const STYLE_LIGATURE_CONT: u8 = 1 << 4;
pub const STYLE_PATH_IN_PAGE_SPACE: u8 = 1 << 5;

pub fn encode_display_list(
    revision: u64,
    layout: &ShapedTextLayout,
    synced_outlines: &mut HashSet<u32>,
) -> Vec<u8> {
    // Collect only outlines not yet synchronized to the host Path cache
    let mut new_outlines = Vec::new();
    let mut outline_bytes = 0usize;
    for outline in layout.outlines.iter() {
        if synced_outlines.insert(outline.outline_id) {
            outline_bytes += 8 + outline_ops_byte_len(&outline.ops);
            new_outlines.push(outline);
        }
    }

    let mut flags: u16 = FLAG_DELTA_OUTLINES | FLAG_HAS_GRAPHICS_STATE;
    if !layout.underlines.is_empty() {
        flags |= FLAG_HAS_UNDERLINES;
    }
    if !layout.highlight_rects.is_empty() {
        flags |= FLAG_HAS_HIGHLIGHTS;
    }

    let sel_count = layout.selection_rects.len().min(u16::MAX as usize) as u16;
    let ul_count = layout.underlines.len().min(u16::MAX as usize) as u16;
    let hl_count = layout.highlight_rects.len().min(u16::MAX as usize) as u16;
    let clip_count = layout.clip_paths.len().min(u16::MAX as usize) as u16;
    let clip_bytes: usize = layout
        .clip_paths
        .iter()
        .take(clip_count as usize)
        .map(|clip| 5 + outline_ops_byte_len(&clip.ops))
        .sum();
    let hl_header_bytes = if layout.highlight_rects.is_empty() {
        0
    } else {
        2
    };

    let mut out = Vec::with_capacity(
        32 + outline_bytes
            + layout.glyphs.len() * 44
            + layout.caret_stops.len() * 20
            + (sel_count as usize) * 16
            + (ul_count as usize) * 24
            + 2
            + clip_bytes
            + hl_header_bytes
            + (hl_count as usize) * 20,
    );

    // Header (32 bytes, little-endian)
    out.extend_from_slice(&MAGIC.to_le_bytes());
    out.extend_from_slice(&VERSION.to_le_bytes());
    out.extend_from_slice(&flags.to_le_bytes());
    out.extend_from_slice(&revision.to_le_bytes());
    out.extend_from_slice(&(new_outlines.len() as u32).to_le_bytes());
    out.extend_from_slice(&(layout.glyphs.len() as u32).to_le_bytes());
    out.extend_from_slice(&(layout.caret_stops.len() as u32).to_le_bytes());
    out.extend_from_slice(&sel_count.to_le_bytes());
    out.extend_from_slice(&ul_count.to_le_bytes());

    // Section 1: Delta-synced glyph outlines
    for outline in new_outlines {
        out.extend_from_slice(&outline.outline_id.to_le_bytes());
        write_outline_ops(&outline.ops, &mut out);
    }

    // Section 2: Positioned glyphs (v2: 44-byte stride)
    for g in layout.glyphs.iter() {
        out.extend_from_slice(&g.outline_id.to_le_bytes());
        out.extend_from_slice(&g.x_pt.to_le_bytes());
        out.extend_from_slice(&g.baseline_pt.to_le_bytes());
        out.extend_from_slice(&g.font_size_pt.to_le_bytes());
        out.extend_from_slice(&g.rotation_deg.to_le_bytes());
        out.extend_from_slice(&g.color_argb.to_le_bytes());
        out.extend_from_slice(&(g.char_index as u32).to_le_bytes());
        out.extend_from_slice(&(g.char_utf16).to_le_bytes());
        let render_and_blend = (g.render_mode & 0x07) | ((g.blend_mode.to_u8() & 0x1F) << 3);
        out.push(render_and_blend);
        out.push(g.style_flags);
        out.extend_from_slice(&g.stroke_color_argb.to_le_bytes());
        out.extend_from_slice(&g.stroke_width_pt.to_le_bytes());
        out.extend_from_slice(&g.advance_pt.to_le_bytes());
    }

    // Section 3: Caret stops (20-byte stride)
    for c in layout.caret_stops.iter() {
        out.extend_from_slice(&(c.char_index as u32).to_le_bytes());
        out.extend_from_slice(&c.x_pt.to_le_bytes());
        out.extend_from_slice(&c.y_pt.to_le_bytes());
        out.extend_from_slice(&c.height_pt.to_le_bytes());
        out.extend_from_slice(&(c.line_index as u32).to_le_bytes());
    }

    // Section 4: Selection rects (16-byte stride)
    for r in layout.selection_rects.iter().take(sel_count as usize) {
        out.extend_from_slice(&r.left.to_le_bytes());
        out.extend_from_slice(&r.top.to_le_bytes());
        out.extend_from_slice(&r.right.to_le_bytes());
        out.extend_from_slice(&r.bottom.to_le_bytes());
    }

    // Section 5: Underline segments (24-byte stride)
    for u in layout.underlines.iter().take(ul_count as usize) {
        out.extend_from_slice(&u.x0.to_le_bytes());
        out.extend_from_slice(&u.y0.to_le_bytes());
        out.extend_from_slice(&u.x1.to_le_bytes());
        out.extend_from_slice(&u.y1.to_le_bytes());
        out.extend_from_slice(&u.stroke_width_pt.to_le_bytes());
        out.extend_from_slice(&u.color_argb.to_le_bytes());
    }

    // Section 6 (v2): Active PDF clipping paths (`W` / `W*`) in visual page points
    out.extend_from_slice(&clip_count.to_le_bytes());
    for clip in layout.clip_paths.iter().take(clip_count as usize) {
        out.push(if clip.even_odd { 1 } else { 0 });
        write_outline_ops(&clip.ops, &mut out);
    }

    // Section 7 (v2, optional): Text background highlight bands (`FLAG_HAS_HIGHLIGHTS`)
    if !layout.highlight_rects.is_empty() {
        out.extend_from_slice(&hl_count.to_le_bytes());
        for hl in layout.highlight_rects.iter().take(hl_count as usize) {
            out.extend_from_slice(&hl.left.to_le_bytes());
            out.extend_from_slice(&hl.top.to_le_bytes());
            out.extend_from_slice(&hl.right.to_le_bytes());
            out.extend_from_slice(&hl.bottom.to_le_bytes());
            out.extend_from_slice(&hl.color_argb.to_le_bytes());
        }
    }

    out
}

fn outline_ops_byte_len(ops: &[OutlineOp]) -> usize {
    ops.iter()
        .map(|op| match op {
            OutlineOp::MoveTo(..) | OutlineOp::LineTo(..) => 9,
            OutlineOp::QuadTo(..) => 17,
            OutlineOp::CubicTo(..) => 25,
            OutlineOp::Close => 1,
        })
        .sum()
}

fn write_outline_ops(ops: &[OutlineOp], out: &mut Vec<u8>) {
    out.extend_from_slice(&(ops.len() as u32).to_le_bytes());
    for op in ops {
        match *op {
            OutlineOp::MoveTo(x, y) => {
                out.push(0);
                out.extend_from_slice(&x.to_le_bytes());
                out.extend_from_slice(&y.to_le_bytes());
            }
            OutlineOp::LineTo(x, y) => {
                out.push(1);
                out.extend_from_slice(&x.to_le_bytes());
                out.extend_from_slice(&y.to_le_bytes());
            }
            OutlineOp::QuadTo(cx, cy, x, y) => {
                out.push(2);
                out.extend_from_slice(&cx.to_le_bytes());
                out.extend_from_slice(&cy.to_le_bytes());
                out.extend_from_slice(&x.to_le_bytes());
                out.extend_from_slice(&y.to_le_bytes());
            }
            OutlineOp::CubicTo(c1x, c1y, c2x, c2y, x, y) => {
                out.push(3);
                out.extend_from_slice(&c1x.to_le_bytes());
                out.extend_from_slice(&c1y.to_le_bytes());
                out.extend_from_slice(&c2x.to_le_bytes());
                out.extend_from_slice(&c2y.to_le_bytes());
                out.extend_from_slice(&x.to_le_bytes());
                out.extend_from_slice(&y.to_le_bytes());
            }
            OutlineOp::Close => out.push(4),
        }
    }
}
