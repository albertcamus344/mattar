use crate::display_list::{STYLE_BOLD, STYLE_ITALIC, STYLE_LIGATURE_CONT, STYLE_MONO, STYLE_SERIF};
pub use crate::scene::OutlineOp;
use crate::scene::{
    BlendMode, ClipPath, GlyphBytes, GlyphText, OriginalGlyphToken, PdfMatrix, PdfPaint, PdfRect,
    ShowOpKind, StyledTextRun, TextAlignment, TextFrameNode, TextRunGraphics, pdf_point_to_visual,
};
use crate::text::font::{FontAtlas, is_combining_mark, resolve_bundled_fallback};
use std::collections::{BTreeMap, HashMap};
use std::sync::Arc;
use unicode_linebreak::linebreaks;

#[derive(Debug, Clone)]
pub struct GlyphOutline {
    pub outline_id: u32,
    pub ops: Vec<OutlineOp>,
}

#[derive(Debug, Clone)]
pub struct ShapedGlyph {
    pub outline_id: u32,
    pub char_index: usize,
    pub char_utf16: u16,
    pub font_key: Arc<str>,
    pub encoded_bytes: GlyphBytes,
    pub x_pt: f32,
    pub baseline_pt: f32,
    pub advance_pt: f32,
    /// Native PDF font advance width (1000-em) that PDFium will apply to `encoded_bytes`.
    pub pdf_width_1000: f32,
    /// Exact shaped advance (1000-em) rendered in live preview.
    /// Compiler emits `TJ` kerning `T_j = pdf_width_1000 - shaped_advance_1000`.
    pub shaped_advance_1000: f32,
    pub font_size_pt: f32,
    pub char_spacing_pt: f32,
    pub horiz_scale_pct: f32,
    pub rotation_deg: f32,
    pub color_argb: u32,
    pub stroke_color_argb: u32,
    pub(crate) fill_paint: Option<PdfPaint>,
    pub(crate) stroke_paint: Option<PdfPaint>,
    pub stroke_width_pt: f32,
    pub render_mode: u8,
    pub blend_mode: BlendMode,
    pub style_flags: u8,
    pub line_index: usize,
    /// True when the user typed a character absent from an embedded font subset.
    pub subset_missing: bool,
    pub(crate) embedded_subset_program: Option<Arc<[u8]>>,
    pub(crate) embedded_subset_metadata: Option<Arc<crate::text::subset_font::SubsetFontMetadata>>,
    pub bounds_pt: PdfRect,
    /// Per-glyph highlight color; `None` means this glyph is not highlighted.
    pub highlight_color_argb: Option<u32>,
}

#[derive(Debug, Clone, Copy)]
pub struct CaretStop {
    pub char_index: usize,
    pub x_pt: f32,
    pub y_pt: f32,
    pub height_pt: f32,
    pub line_index: usize,
}

#[derive(Debug, Clone, Copy)]
pub struct UnderlineSegment {
    pub x0: f32,
    pub y0: f32,
    pub x1: f32,
    pub y1: f32,
    pub stroke_width_pt: f32,
    pub color_argb: u32,
    pub is_strikethrough: bool,
}

#[derive(Debug, Clone, Copy)]
pub struct HighlightRect {
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
    pub color_argb: u32,
}

#[derive(Debug, Clone)]
pub(crate) struct SourceTextShow {
    pub span: (usize, usize),
    pub op_kind: ShowOpKind,
    /// Replacement glyph bytes in show order. For `Tj` this is the whole string operand; for `TJ`
    /// it is the concatenation of every string operand's bytes, which the compiler redistributes
    /// across the original array slots while leaving all numeric adjustments untouched.
    pub encoded_bytes: Vec<u8>,
}

#[derive(Debug, Clone)]
pub struct ShapedTextLayout {
    pub text: String,
    pub outlines: Arc<Vec<Arc<GlyphOutline>>>,
    pub glyphs: Arc<Vec<ShapedGlyph>>,
    pub caret_stops: Arc<Vec<CaretStop>>,
    pub selection_rects: Vec<PdfRect>,
    pub underlines: Arc<Vec<UnderlineSegment>>,
    pub highlight_rects: Arc<Vec<HighlightRect>>,
    /// Active PDF clipping paths (`W` / `W*`) in visual page points.
    pub clip_paths: Arc<Vec<ClipPath>>,
    /// Linear 2x2 part (`a, b, c, d`) of the combined PDF text+CTM matrix (preserves rotation/skew).
    pub pdf_text_linear: PdfMatrix,
    /// Horizontal scaling (`Tz`, default 100.0) and text rise (`Ts`, default 0.0).
    pub horiz_scale_pct: f32,
    pub text_rise: f32,
    pub char_spacing: f32,
    pub word_spacing: f32,
    pub leading_pt: f32,
    pub page_rotate_deg: i32,
    pub(crate) source_text_shows: Arc<Vec<SourceTextShow>>,
}

fn compute_selection_rects(
    glyphs: &[ShapedGlyph],
    selection_range: Option<(usize, usize)>,
) -> Vec<PdfRect> {
    match selection_range {
        Some((start, end)) if start < end => {
            let mut merged: Vec<(f32, f32, PdfRect)> = Vec::new();
            for g in glyphs
                .iter()
                .filter(|g| g.char_index >= start && g.char_index < end)
            {
                let is_rot = g.rotation_deg.abs() >= 1.5;
                let tol = (g.font_size_pt * 0.45).max(2.0);
                if let Some((_, _, rect)) = merged.iter_mut().find(|(key_val, line_tol, _)| {
                    if is_rot {
                        (g.line_index as f32 - *key_val).abs() < 0.5
                    } else {
                        (g.baseline_pt - *key_val).abs() <= (*line_tol).max(tol)
                    }
                }) {
                    rect.left = rect.left.min(g.bounds_pt.left);
                    rect.top = rect.top.min(g.bounds_pt.top);
                    rect.right = rect.right.max(g.bounds_pt.right);
                    rect.bottom = rect.bottom.max(g.bounds_pt.bottom);
                } else {
                    let key_val = if is_rot {
                        g.line_index as f32
                    } else {
                        g.baseline_pt
                    };
                    merged.push((key_val, tol, g.bounds_pt));
                }
            }
            merged.into_iter().map(|(_, _, r)| r).collect()
        }
        _ => Vec::new(),
    }
}

impl ShapedTextLayout {
    /// O(1) caret & selection update without re-running line wrapping or glyph shaping.
    /// Coalesces selected glyphs sharing a baseline into one merged highlight band per line.
    pub fn with_selection(&self, selection_range: Option<(usize, usize)>) -> Self {
        let selection_rects = compute_selection_rects(&self.glyphs, selection_range);
        Self {
            text: self.text.clone(),
            outlines: Arc::clone(&self.outlines),
            glyphs: Arc::clone(&self.glyphs),
            caret_stops: Arc::clone(&self.caret_stops),
            selection_rects,
            underlines: Arc::clone(&self.underlines),
            highlight_rects: Arc::clone(&self.highlight_rects),
            clip_paths: Arc::clone(&self.clip_paths),
            pdf_text_linear: self.pdf_text_linear,
            horiz_scale_pct: self.horiz_scale_pct,
            text_rise: self.text_rise,
            char_spacing: self.char_spacing,
            word_spacing: self.word_spacing,
            leading_pt: self.leading_pt,
            page_rotate_deg: self.page_rotate_deg,
            source_text_shows: Arc::clone(&self.source_text_shows),
        }
    }
}

/// Pure-memory single-source-of-truth paragraph shaper driving both MTRD v2 vector DisplayList
/// rendering and `SceneToPdfCompiler` reconciled `TJ` operator emission.
///
/// Shaping invariants:
/// 1. **Untouched Passthrough on Edit Entry**: When `!node.has_effective_mutation()` and
///    `original_tokens` is populated, emits exact parsed PDF `Tj`/`TJ` positions & `T_rm` outlines
///    with zero re-shaping and zero premature wrapping.
/// 2. **Whole-Run `rustybuzz` Shaping + 4-Tier PDF Width Reconciliation**: On edited text, shapes
///    contiguous runs with `rustybuzz` (or exact Adobe Standard-14 AFM metrics for unembedded
///    Standard-14 fonts) and computes `pdf_width_1000` vs `shaped_advance_1000` so the saved PDF's
///    `TJ` kerning reproduces live preview positions to sub-pixel precision.
/// 3. **Full Graphics-State Mirroring**: Preserves `T_rm` (rotation/skew/Tz/Ts/CTM), `2 Tr` faux
///    bold stroke width & color, fill/stroke alpha, `ExtGState` blend mode, and `W`/`W*` clip paths.
pub struct PdfTextShaper;

impl PdfTextShaper {
    pub fn shape_frame(
        node: &TextFrameNode,
        atlas: &mut FontAtlas,
        selection_range: Option<(usize, usize)>,
    ) -> ShapedTextLayout {
        if !node.has_reshaping_mutation() && !node.original_tokens.is_empty() {
            return Self::shape_original_positions(
                node,
                &node.original_tokens,
                atlas,
                selection_range,
            );
        }
        if let Some((tokens, shows)) = same_advance_replacements(node, atlas) {
            let mut layout = Self::shape_original_positions(node, &tokens, atlas, selection_range);
            layout.source_text_shows = Arc::new(shows);
            return layout;
        }
        Self::shape_edited_runs(node, atlas, selection_range)
    }

    /// Untouched Passthrough Mode (Rest -> Live Edit Entry):
    /// Initializes every glyph directly from the parsed `Tj`/`TJ` token stream and exact ISO 32000-1
    /// `T_rm`, guaranteeing zero baseline jump, zero kerning shift, and zero premature wrapping.
    fn shape_original_positions(
        node: &TextFrameNode,
        original_tokens: &[OriginalGlyphToken],
        atlas: &mut FontAtlas,
        selection_range: Option<(usize, usize)>,
    ) -> ShapedTextLayout {
        let ts = &node.text_state_after;
        let combined_origin = node.text_matrix_before.concat(node.ctm_before);
        let linear_pdf = normalize_linear_matrix(combined_origin);
        let scale_x = combined_origin.a.hypot(combined_origin.b).max(1e-4);
        let scale_y = combined_origin.c.hypot(combined_origin.d).max(1e-4);
        let emitted_horiz_scale_pct = ts.horiz_scale_pct * (scale_x / scale_y);
        let base_rotation_deg = crate::scene::pdf_visual_baseline_angle_deg(
            combined_origin,
            node.page_crop_box,
            node.page_rotate_deg,
        );

        let default_run = default_styled_run(node);
        let first_run = node.runs.first().unwrap_or(&default_run);

        let mut outlines: Vec<Arc<GlyphOutline>> = Vec::with_capacity(node.original_tokens.len());
        let mut glyphs: Vec<ShapedGlyph> = Vec::with_capacity(node.text.chars().count());
        let mut caret_stops: Vec<CaretStop> = Vec::with_capacity(node.text.chars().count() + 1);
        let mut underlines: Vec<UnderlineSegment> = Vec::new();
        let mut ul_active: Option<(f32, f32, f32, f32, f32, u32)> = None;
        let mut st_active: Option<(f32, f32, f32, f32, f32, u32)> = None;
        let mut prev_li: Option<usize> = None;

        let crop = node.page_crop_box;
        let rot = node.page_rotate_deg;
        let dx = node.transform.e;
        let dy = node.transform.f + node.flow_dy_pt;

        let line_idx_for_char = |ch_idx: usize| -> usize {
            if node.original_lines.is_empty() {
                return 0;
            }
            for (li, lm) in node.original_lines.iter().enumerate() {
                if ch_idx >= lm.start_char && ch_idx <= lm.end_char {
                    return li;
                }
            }
            node.original_lines
                .iter()
                .rposition(|lm| ch_idx >= lm.start_char)
                .unwrap_or(0)
        };

        for tok in original_tokens {
            let token_trm = OriginalTokenTrm::for_token(node, tok, first_run.font_size_pt);
            let op_span = token_trm.op_span;
            let tok_ts = op_span.map(|s| s.text_state_after.as_ref()).unwrap_or(ts);
            let tok_tm_before = op_span
                .map(|s| s.text_matrix_before)
                .unwrap_or(node.text_matrix_before);
            let tok_ctm_before = op_span.map(|s| s.ctm_before).unwrap_or(node.ctm_before);
            let tok_eff_size = token_trm.eff_font_size_pt;
            let tok_color = op_span
                .map(|s| s.color_argb)
                .unwrap_or(first_run.color_argb);
            let tok_stroke_color = op_span
                .map(|s| s.stroke_color_argb)
                .unwrap_or(node.stroke_color_argb);
            let tok_stroke_width = op_span
                .map(|s| s.stroke_width_pt)
                .unwrap_or(node.stroke_width_pt);
            let tok_blend_mode = op_span.map(|s| s.blend_mode).unwrap_or(node.blend_mode);
            let tok_is_bold = op_span.map(|s| s.is_bold).unwrap_or(first_run.is_bold);
            let tok_is_italic = op_span.map(|s| s.is_italic).unwrap_or(first_run.is_italic);
            let tok_comb = tok_tm_before.concat(tok_ctm_before);
            let tok_rotation_deg = crate::scene::pdf_visual_baseline_angle_deg(tok_comb, crop, rot);

            let font_handle = atlas.get(&tok_ts.font_key);
            let mut style_flags_base = 0u8;
            if tok_is_bold {
                style_flags_base |= STYLE_BOLD;
            }
            if tok_is_italic {
                style_flags_base |= STYLE_ITALIC;
            }
            if font_handle.as_ref().map(|f| f.is_serif).unwrap_or(false) {
                style_flags_base |= STYLE_SERIF;
            }
            if font_handle.as_ref().map(|f| f.is_mono).unwrap_or(false) {
                style_flags_base |= STYLE_MONO;
            }

            let trm = token_trm.trm;
            let (vx, vy) = pdf_point_to_visual(trm.e, trm.f, crop, rot);

            let trm_end = token_trm.trm_end;
            let (end_vx, end_vy) = pdf_point_to_visual(trm_end.e, trm_end.f, crop, rot);
            let vis_adv = (end_vx - vx).hypot(end_vy - vy);

            let tok_chars: Vec<char> = tok.text.chars().collect();
            let char_count = tok_chars.len().max(1);
            let first_ch = tok_chars.first().copied().unwrap_or(' ');

            let mut outline_id = 0u32;
            let flags = style_flags_base;
            if !tok.raw_bytes.is_empty()
                && !tok_chars.is_empty()
                && tok_ts.text_render_mode != 3
                && let Some(outline) = atlas.build_outline_trm(
                    &tok_ts.font_key,
                    Some(tok.raw_code),
                    first_ch,
                    trm,
                    crop,
                    rot,
                    None,
                    None,
                )
            {
                outline_id = outline.outline_id;
                outlines.push(outline);
            }

            // Reconciled shaped advance in 1000-em units so forced-splice reproduces exact TJ
            let shaped_adv_1000 = tok.pdf_width_1000 - tok.tj_adjust_1000;

            for (part, &ch) in tok_chars.iter().enumerate() {
                let ci = tok.char_index + part;
                let li = line_idx_for_char(ci);
                if prev_li.is_some() && prev_li != Some(li) {
                    flush_active_decorations(&mut ul_active, &mut st_active, &mut underlines);
                }
                prev_li = Some(li);

                let f0 = part as f32 / char_count as f32;
                let gx = vx + (end_vx - vx) * f0 + dx;
                let gy = vy + (end_vy - vy) * f0 + dy;
                let part_adv = vis_adv / char_count as f32;
                let (part_trm_start, part_trm_end, glyph_bounds) =
                    token_trm.part_trm_and_bounds(part, char_count, crop, rot);

                let run = run_for_char(&node.runs, ci, first_run);
                let (ul_x0_pdf, ul_y0_pdf) = part_trm_start.transform_point(0.0, -0.12);
                let (ul_x1_pdf, ul_y1_pdf) = part_trm_end.transform_point(0.0, -0.12);
                let (ul_sx, ul_sy) = pdf_point_to_visual(ul_x0_pdf, ul_y0_pdf, crop, rot);
                let (ul_ex, ul_ey) = pdf_point_to_visual(ul_x1_pdf, ul_y1_pdf, crop, rot);
                advance_decoration_run(
                    &mut ul_active,
                    run.is_underline,
                    DecorationSpan {
                        sx: ul_sx + dx,
                        sy: ul_sy + dy,
                        ex: ul_ex + dx,
                        ey: ul_ey + dy,
                        stroke_width_pt: (tok_eff_size * 0.06).max(0.5),
                        color_argb: run.color_argb,
                        is_strikethrough: false,
                    },
                    &mut underlines,
                );

                let (st_x0_pdf, st_y0_pdf) = part_trm_start.transform_point(0.0, 0.30);
                let (st_x1_pdf, st_y1_pdf) = part_trm_end.transform_point(0.0, 0.30);
                let (st_sx, st_sy) = pdf_point_to_visual(st_x0_pdf, st_y0_pdf, crop, rot);
                let (st_ex, st_ey) = pdf_point_to_visual(st_x1_pdf, st_y1_pdf, crop, rot);
                advance_decoration_run(
                    &mut st_active,
                    run.is_strikethrough,
                    DecorationSpan {
                        sx: st_sx + dx,
                        sy: st_sy + dy,
                        ex: st_ex + dx,
                        ey: st_ey + dy,
                        stroke_width_pt: (tok_eff_size * 0.06).max(0.5),
                        color_argb: run.color_argb,
                        is_strikethrough: true,
                    },
                    &mut underlines,
                );

                caret_stops.push(CaretStop {
                    char_index: ci,
                    x_pt: gx,
                    y_pt: gy - tok_eff_size * 0.82,
                    height_pt: tok_eff_size,
                    line_index: li,
                });

                let part_flags = if part > 0 {
                    flags | STYLE_LIGATURE_CONT
                } else {
                    flags
                };

                glyphs.push(ShapedGlyph {
                    outline_id: if part == 0 { outline_id } else { 0 },
                    char_index: ci,
                    char_utf16: u16::try_from(ch as u32).unwrap_or(0),
                    font_key: Arc::clone(&tok_ts.font_key),
                    encoded_bytes: if part == 0 {
                        tok.raw_bytes.clone()
                    } else {
                        GlyphBytes::empty()
                    },
                    x_pt: gx,
                    baseline_pt: gy,
                    advance_pt: part_adv,
                    pdf_width_1000: if part == 0 { tok.pdf_width_1000 } else { 0.0 },
                    shaped_advance_1000: if part == 0 { shaped_adv_1000 } else { 0.0 },
                    font_size_pt: tok_eff_size,
                    char_spacing_pt: run.char_spacing_pt,
                    horiz_scale_pct: tok_ts.horiz_scale_pct
                        * tok_comb.a.hypot(tok_comb.b).max(1e-4)
                        / tok_comb.c.hypot(tok_comb.d).max(1e-4),
                    rotation_deg: if tok_rotation_deg.is_finite() {
                        tok_rotation_deg
                    } else {
                        base_rotation_deg
                    },
                    color_argb: tok_color,
                    stroke_color_argb: tok_stroke_color,
                    fill_paint: run.graphics.as_ref().and_then(|g| g.fill_paint.clone()),
                    stroke_paint: run.graphics.as_ref().and_then(|g| g.stroke_paint.clone()),
                    stroke_width_pt: tok_stroke_width,
                    render_mode: tok_ts.text_render_mode,
                    blend_mode: tok_blend_mode,
                    style_flags: part_flags,
                    line_index: li,
                    subset_missing: false,
                    embedded_subset_program: None,
                    embedded_subset_metadata: None,
                    highlight_color_argb: run.highlight_color_argb,
                    bounds_pt: PdfRect {
                        left: glyph_bounds.left + dx,
                        top: glyph_bounds.top + dy,
                        right: glyph_bounds.right + dx,
                        bottom: glyph_bounds.bottom + dy,
                    },
                });
            }
        }

        // Fill any virtual line-join spaces/newlines absent from `original_tokens` so multi-line
        // untouched paragraphs expose a complete contiguous `caret_stops[0..=len]`.
        let text_chars_len = node.text.chars().count();
        caret_stops.sort_by_key(|c| c.char_index);
        caret_stops.dedup_by_key(|c| c.char_index);
        let mut by_idx: HashMap<usize, CaretStop> =
            caret_stops.into_iter().map(|c| (c.char_index, c)).collect();
        let mut dense_stops: Vec<CaretStop> = Vec::with_capacity(text_chars_len + 1);
        for ci in 0..text_chars_len {
            if let Some(cs) = by_idx.remove(&ci) {
                dense_stops.push(cs);
            } else {
                let li = line_idx_for_char(ci);
                let prev = dense_stops.last().cloned();
                let (x_pt, y_pt, height_pt) = if let Some(lm) = node.original_lines.get(li) {
                    (
                        lm.right_pt + dx,
                        lm.baseline_y_pt + dy - first_run.font_size_pt * 0.82,
                        first_run.font_size_pt.max(1.0),
                    )
                } else if let Some(p) = prev {
                    (p.x_pt, p.y_pt, p.height_pt)
                } else {
                    (
                        node.original_bounds_pt.left + dx,
                        node.original_bounds_pt.top + dy,
                        first_run.font_size_pt.max(1.0),
                    )
                };
                dense_stops.push(CaretStop {
                    char_index: ci,
                    x_pt,
                    y_pt,
                    height_pt,
                    line_index: li,
                });
            }
        }

        // Final trailing caret stop at the exact end of the last constituent PDF op
        let (tail_x, tail_y, tail_h) = if let Some(last_op) = node.op_spans.last() {
            let lts = &last_op.text_state_after;
            let lhs = (lts.horiz_scale_pct / 100.0).max(0.05);
            let lfm = PdfMatrix {
                a: lts.font_size_pt * lhs,
                b: 0.0,
                c: 0.0,
                d: lts.font_size_pt,
                e: 0.0,
                f: lts.text_rise,
            };
            let trm_tail = lfm.concat(last_op.text_matrix_after.concat(last_op.ctm_before));
            let (tx, ty) = pdf_point_to_visual(trm_tail.e, trm_tail.f, crop, rot);
            (tx + dx, ty + dy, last_op.eff_font_size_pt.max(1.0))
        } else {
            let horiz_scale = (ts.horiz_scale_pct / 100.0).max(0.05);
            let font_mat = PdfMatrix {
                a: ts.font_size_pt * horiz_scale,
                b: 0.0,
                c: 0.0,
                d: ts.font_size_pt,
                e: 0.0,
                f: ts.text_rise,
            };
            let trm_tail = font_mat.concat(node.text_matrix_after.concat(node.ctm_before));
            let (tx, ty) = pdf_point_to_visual(trm_tail.e, trm_tail.f, crop, rot);
            (tx + dx, ty + dy, first_run.font_size_pt.max(1.0))
        };
        let tail_li = line_idx_for_char(text_chars_len);
        dense_stops.push(CaretStop {
            char_index: text_chars_len,
            x_pt: tail_x,
            y_pt: tail_y - tail_h * 0.82,
            height_pt: tail_h,
            line_index: tail_li,
        });
        let caret_stops = dense_stops;

        flush_active_decorations(&mut ul_active, &mut st_active, &mut underlines);
        assemble_shaped_text_layout(
            node,
            ShapedLayoutParts {
                outlines,
                glyphs,
                caret_stops,
                underlines,
                selection_range,
                clip_paths: Arc::clone(&node.clip_paths),
                pdf_text_linear: linear_pdf,
                horiz_scale_pct: emitted_horiz_scale_pct,
                leading_pt: node.leading_pt,
            },
        )
    }

    /// Edited Run Shaping Mode (Live Typing & Commit):
    /// Shapes whole contiguous style runs via `rustybuzz` (embedded SFNT) or exact Adobe Standard-14
    /// AFM widths (unembedded Standard-14), preserving exact `T_rm`, baseline anchor, graphics state,
    /// and emitting `pdf_width_1000` vs `shaped_advance_1000` for zero-drift `TJ` commit reconciliation.
    fn shape_edited_runs(
        node: &TextFrameNode,
        atlas: &mut FontAtlas,
        selection_range: Option<(usize, usize)>,
    ) -> ShapedTextLayout {
        let ts = &node.text_state_after;
        let combined_origin = node.text_matrix_before.concat(node.ctm_before);
        let linear_pdf = normalize_linear_matrix(combined_origin);
        let scale_x = combined_origin.a.hypot(combined_origin.b).max(1e-4);
        let scale_y = combined_origin.c.hypot(combined_origin.d).max(1e-4);
        let rotation_deg = crate::scene::pdf_visual_baseline_angle_deg(
            combined_origin,
            node.page_crop_box,
            node.page_rotate_deg,
        );
        let emitted_horiz_scale_pct = ts.horiz_scale_pct * (scale_x / scale_y);
        let base_graphics = TextRunGraphics {
            horiz_scale_pct: emitted_horiz_scale_pct,
            rise_pt: ts.text_rise * scale_y,
            render_mode: ts.text_render_mode,
            stroke_color_argb: node.stroke_color_argb,
            stroke_width_pt: node.stroke_width_pt,
            blend_mode: node.blend_mode,
            fill_requires_source_paint: false,
            stroke_requires_source_paint: false,
            fill_paint: None,
            stroke_paint: None,
        };

        let default_run = StyledTextRun {
            start_char: 0,
            end_char: node.text.chars().count(),
            font_key: ts.font_key.clone(),
            font_size_pt: (ts.font_size_pt * scale_y).max(1.0),
            color_argb: 0xFF00_0000,
            is_bold: false,
            is_italic: false,
            is_underline: false,
            is_strikethrough: false,
            char_spacing_pt: 0.0,
            graphics: None,
            highlight_color_argb: None,
        };
        let fallback_run = node.runs.first().unwrap_or(&default_run);
        let base_font_size = fallback_run.font_size_pt.max(1.0);
        let orig_font_size = node
            .original_runs
            .first()
            .map(|r| r.font_size_pt)
            .unwrap_or(base_font_size)
            .max(1.0);

        // True box / column width: reconstructed paragraph & column bounds override blind page margin,
        // while single-line unboxed labels still extend cleanly without premature wrapping.
        let max_width = if node.wrap_width_pt > 1.0 {
            node.wrap_width_pt.max(base_font_size * 2.0)
        } else if !node.original_text.contains('\n') {
            let to_margin =
                (node.page_width_pt - node.bounds_pt.left - 18.0).max(node.bounds_pt.width());
            to_margin.max(base_font_size * 6.0)
        } else {
            node.bounds_pt.width().max(base_font_size * 2.0)
        };

        let line_height_visual = if node.leading_dirty && node.leading_pt > 1.0 {
            node.leading_pt
                .clamp(base_font_size * 0.8, base_font_size * 3.0)
        } else if node.leading_pt > 1.0 {
            (node.leading_pt * (base_font_size / orig_font_size))
                .clamp(base_font_size * 0.9, base_font_size * 3.0)
        } else if ts.leading.abs() > 1.0 {
            (ts.leading.abs() * scale_y).clamp(base_font_size * 1.0, base_font_size * 2.5)
        } else {
            base_font_size * 1.25
        };
        let line_height_text_space = line_height_visual / scale_y;

        let crop = node.page_crop_box;
        let rot = node.page_rotate_deg;
        let dx = node.transform.e;
        let dy = node.transform.f + node.flow_dy_pt;
        let orig_line0_left = node
            .original_lines
            .first()
            .map(|l| l.left_pt)
            .unwrap_or(node.original_bounds_pt.left);
        let col_left_vis = node
            .column_bounds_pt
            .map(|c| c.left.min(orig_line0_left))
            .unwrap_or(orig_line0_left);
        let from_centered_or_right = node.alignment_dirty
            && matches!(
                node.original_alignment,
                TextAlignment::Center | TextAlignment::Right
            );
        let natural_box_left_vis = if from_centered_or_right {
            if !node.width_dirty {
                node.column_bounds_pt
                    .map(|c| c.left)
                    .unwrap_or(node.original_bounds_pt.left)
            } else {
                (node.original_bounds_pt.center_x() - max_width * 0.5).max(col_left_vis)
            }
        } else if matches!(node.alignment, TextAlignment::Center | TextAlignment::Right)
            && (node.width_dirty || node.left_offset_pt.abs() >= 1e-3)
        {
            node.original_bounds_pt.left
        } else if !node.alignment_dirty
            || node.width_dirty
            || orig_line0_left + max_width <= node.page_width_pt - 10.0
        {
            orig_line0_left
        } else {
            col_left_vis
        };
        let shifted_box_left_vis = natural_box_left_vis + node.left_offset_pt;
        let (box_center_vis, box_right_vis) =
            if !node.alignment_dirty && !node.width_dirty && node.left_offset_pt.abs() < 1e-3 {
                (
                    node.original_bounds_pt.center_x(),
                    node.original_bounds_pt.right,
                )
            } else {
                (
                    shifted_box_left_vis + max_width * 0.5,
                    shifted_box_left_vis + max_width,
                )
            };
        let left_anchor_shift_vis =
            if matches!(node.alignment, TextAlignment::Left | TextAlignment::Justify)
                && (from_centered_or_right || node.left_offset_pt.abs() > 1e-3)
            {
                shifted_box_left_vis - orig_line0_left
            } else {
                node.left_offset_pt
            };

        let mut outlines: Vec<Arc<GlyphOutline>> = Vec::new();
        let mut glyphs: Vec<ShapedGlyph> = Vec::with_capacity(node.text.len());
        let mut caret_stops: Vec<CaretStop> = Vec::with_capacity(node.text.len() + 1);
        let mut underlines: Vec<UnderlineSegment> = Vec::new();

        let mut line_index = 0usize;
        let mut char_offset = 0usize;
        let mut line_end = (orig_line0_left + dx, node.original_bounds_pt.top + dy);
        let original_encodings = unchanged_glyph_encodings(node);

        for (para_idx, para) in node.text.split('\n').enumerate() {
            if para_idx > 0 {
                caret_stops.push(CaretStop {
                    char_index: char_offset,
                    x_pt: line_end.0,
                    y_pt: line_end.1,
                    height_pt: base_font_size,
                    line_index,
                });
                char_offset += 1;
                line_index += 1;
            }

            // Use a single set of shaped advances for both line breaking and glyph placement.
            let para_chars: Vec<(usize, char)> = para
                .chars()
                .enumerate()
                .map(|(offset, ch)| (char_offset + offset, ch))
                .collect();
            let mut shaped_items = shape_line_runs(
                &para_chars,
                &LineRunShapingCtx {
                    runs: &node.runs,
                    fallback_run,
                    original_encodings: &original_encodings,
                    base_graphics: &base_graphics,
                    scale_x,
                    scale_y,
                },
                atlas,
            );

            let mut wrapped_lines = Vec::new();
            let mut line_start = 0;
            let mut current_line_width = 0.0;
            let mut segment_start = 0;
            let mut segment_start_byte = 0;
            let mut break_offsets: Vec<_> = linebreaks(para).map(|(byte, _)| byte).collect();
            if break_offsets.last().copied() != Some(para.len()) {
                break_offsets.push(para.len());
            }
            for break_byte in break_offsets {
                let segment_end =
                    segment_start + para[segment_start_byte..break_byte].chars().count();
                if shaped_items
                    .get(segment_end)
                    .is_some_and(|item| item.ligature_continuation)
                {
                    continue;
                }
                let segment = &shaped_items[segment_start..segment_end];
                let segment_width: f32 = segment.iter().map(|item| item.vis_advance_pt).sum();
                let trailing_space_width: f32 = segment
                    .iter()
                    .rev()
                    .take_while(|item| item.ch == ' ')
                    .map(|item| item.vis_advance_pt)
                    .sum();
                let indent = if wrapped_lines.is_empty() {
                    node.first_line_indent_pt
                } else {
                    node.hanging_indent_pt
                };
                let line_avail = (max_width - indent).max(base_font_size * 2.0);

                if segment_start > line_start
                    && current_line_width + segment_width - trailing_space_width > line_avail + 0.5
                {
                    wrapped_lines.push(line_start..segment_start);
                    line_start = segment_start;
                    current_line_width = 0.0;
                }
                current_line_width += segment_width;
                segment_start = segment_end;
                segment_start_byte = break_byte;
            }
            wrapped_lines.push(line_start..shaped_items.len());

            let total_wrapped = wrapped_lines.len();
            for (wrap_idx, line) in wrapped_lines.into_iter().enumerate() {
                if wrap_idx > 0 {
                    line_index += 1;
                }

                let shaped_items = &mut shaped_items[line];
                if shaped_items.is_empty() {
                    let line_ty_ts = -(line_index as f32) * line_height_text_space;
                    let empty_shift_vis = match node.alignment {
                        TextAlignment::Center => box_center_vis - orig_line0_left,
                        TextAlignment::Right => box_right_vis - orig_line0_left,
                        _ => {
                            left_anchor_shift_vis
                                + if wrap_idx > 0 {
                                    node.hanging_indent_pt - node.first_line_indent_pt
                                } else {
                                    0.0
                                }
                        }
                    };
                    let tm_empty = PdfMatrix {
                        a: 1.0,
                        b: 0.0,
                        c: 0.0,
                        d: 1.0,
                        e: empty_shift_vis / scale_x,
                        f: line_ty_ts,
                    }
                    .concat(node.text_matrix_before);
                    let font_mat = PdfMatrix {
                        a: ts.font_size_pt * (ts.horiz_scale_pct / 100.0).max(0.05),
                        b: 0.0,
                        c: 0.0,
                        d: ts.font_size_pt,
                        e: 0.0,
                        f: ts.text_rise,
                    };
                    let trm_empty = font_mat.concat(tm_empty.concat(node.ctm_before));
                    let (evx, evy) = pdf_point_to_visual(trm_empty.e, trm_empty.f, crop, rot);
                    line_end = (evx + dx, evy + dy - base_font_size * 0.82);
                    continue;
                }

                // Measure trimmed visible width (excluding trailing wrap space so Center/Right/Justify align cleanly).
                let visible_len = shaped_items
                    .iter()
                    .rposition(|it| it.ch != ' ')
                    .map(|p| p + 1)
                    .unwrap_or(0);
                let total_line_w: f32 = shaped_items[..visible_len]
                    .iter()
                    .map(|it| it.vis_advance_pt)
                    .sum();
                let interior_space_count = shaped_items[..visible_len]
                    .iter()
                    .filter(|it| it.ch == ' ')
                    .count();
                let line_avail_w = if wrap_idx == 0 {
                    (max_width - node.first_line_indent_pt).max(base_font_size * 2.0)
                } else {
                    (max_width - node.hanging_indent_pt).max(base_font_size * 2.0)
                };
                let is_last_line_of_para = wrap_idx + 1 == total_wrapped;
                let extra_space_per_gap = if node.alignment == TextAlignment::Justify
                    && !is_last_line_of_para
                    && interior_space_count > 0
                    && total_line_w < line_avail_w
                {
                    (line_avail_w - total_line_w) / interior_space_count as f32
                } else {
                    0.0
                };

                let indent_shift_vis = if wrap_idx == 0 {
                    0.0
                } else if node.first_line_indent_pt > 0.0 {
                    -node.first_line_indent_pt
                } else if node.hanging_indent_pt > 0.0 {
                    node.hanging_indent_pt
                } else {
                    0.0
                };

                let x_shift_vis = match node.alignment {
                    TextAlignment::Center => {
                        (box_center_vis - total_line_w * 0.5) - orig_line0_left
                    }
                    TextAlignment::Right => (box_right_vis - total_line_w) - orig_line0_left,
                    _ => left_anchor_shift_vis + indent_shift_vis,
                };

                let line_ty_text_space = -(line_index as f32) * line_height_text_space;
                let mut tx_cursor = x_shift_vis / scale_x;
                let mut ul_active: Option<(f32, f32, f32, f32, f32, u32)> = None;
                let mut st_active: Option<(f32, f32, f32, f32, f32, u32)> = None;

                struct ActiveGlyphStyle {
                    item_font_key: String,
                    outline_font_key: String,
                    is_bold: bool,
                    is_italic: bool,
                    src_render_mode: u8,
                    font_size_bits: u32,
                    linear_q: [i32; 4],
                    style_flags_base: u8,
                    use_synth_bold: bool,
                    synth_stroke_width: f32,
                    outline_scope: crate::text::font::OutlineStyleScope,
                }
                let mut active_style: Option<ActiveGlyphStyle> = None;

                for (item_idx, item) in shaped_items.iter_mut().enumerate() {
                    // Collapse only spaces consumed by a soft wrap. Spaces before a hard
                    // break or at the end of the draft still need distinct caret positions.
                    let is_trailing_wrap_space =
                        !is_last_line_of_para && item.ch == ' ' && item_idx >= visible_len;
                    let is_interior_space = item.ch == ' ' && item_idx < visible_len;
                    let extra_vis = if is_interior_space {
                        extra_space_per_gap
                    } else {
                        0.0
                    };
                    let adv_text_space = if is_trailing_wrap_space {
                        0.0
                    } else {
                        item.tx_advance + extra_vis / scale_x
                    };
                    let horiz_scale =
                        (item.graphics.horiz_scale_pct / 100.0).max(0.05) * scale_y / scale_x;
                    let extra_1000 = if item.font_size_text_space > 0.0 {
                        (extra_vis / scale_x / horiz_scale) * 1000.0 / item.font_size_text_space
                    } else {
                        0.0
                    };
                    let shaped_adv_1000 = item.shaped_advance_1000 + extra_1000;

                    let tm_glyph = PdfMatrix {
                        a: 1.0,
                        b: 0.0,
                        c: 0.0,
                        d: 1.0,
                        e: tx_cursor + item.x_offset_tx,
                        f: line_ty_text_space + item.y_offset_tx,
                    }
                    .concat(node.text_matrix_before);

                    let font_mat = PdfMatrix {
                        a: item.font_size_text_space * horiz_scale,
                        b: 0.0,
                        c: 0.0,
                        d: item.font_size_text_space,
                        e: 0.0,
                        f: item.graphics.rise_pt / scale_y,
                    };
                    let trm = font_mat.concat(tm_glyph.concat(node.ctm_before));
                    let (vx, vy) = pdf_point_to_visual(trm.e, trm.f, crop, rot);
                    let gx = vx + dx;
                    let gy = vy + dy;

                    let tm_next = PdfMatrix {
                        a: 1.0,
                        b: 0.0,
                        c: 0.0,
                        d: 1.0,
                        e: tx_cursor + adv_text_space,
                        f: line_ty_text_space,
                    }
                    .concat(node.text_matrix_before);
                    let trm_next = font_mat.concat(tm_next.concat(node.ctm_before));
                    let (next_vx, next_vy) = pdf_point_to_visual(trm_next.e, trm_next.f, crop, rot);
                    if !is_combining_mark(item.ch) || adv_text_space.abs() > 1e-4 {
                        line_end = (next_vx + dx, next_vy + dy - item.font_size_pt * 0.82);
                    }

                    let glyph_bounds = if let Some(prev_glyph) = glyphs.last().filter(|g| {
                        is_combining_mark(item.ch)
                            && adv_text_space.abs() < 1e-4
                            && g.line_index == line_index
                    }) {
                        prev_glyph.bounds_pt
                    } else {
                        let raw_bounds =
                            rotated_glyph_bounds(trm, trm_next, crop, rot, item.font_size_pt);
                        PdfRect {
                            left: raw_bounds.left + dx,
                            top: raw_bounds.top + dy,
                            right: raw_bounds.right + dx,
                            bottom: raw_bounds.bottom + dy,
                        }
                    };

                    caret_stops.push(CaretStop {
                        char_index: item.char_index,
                        x_pt: gx,
                        y_pt: gy - item.font_size_pt * 0.82,
                        height_pt: item.font_size_pt,
                        line_index,
                    });

                    let outline_font_key = item
                        .embedded_subset
                        .as_ref()
                        .map(|subset| subset.font_key.as_str())
                        .unwrap_or(&item.font_key);
                    let linear_q = [
                        crate::text::font::quantize_pt(trm.a),
                        crate::text::font::quantize_pt(trm.b),
                        crate::text::font::quantize_pt(trm.c),
                        crate::text::font::quantize_pt(trm.d),
                    ];
                    let font_size_bits = item.font_size_pt.to_bits();
                    let style_matches = active_style.as_ref().is_some_and(|cached| {
                        cached.item_font_key == item.font_key.as_ref()
                            && cached.outline_font_key == outline_font_key
                            && cached.is_bold == item.is_bold
                            && cached.is_italic == item.is_italic
                            && cached.src_render_mode == item.graphics.render_mode
                            && cached.font_size_bits == font_size_bits
                            && cached.linear_q == linear_q
                    });
                    if !style_matches {
                        active_style = None;
                    }
                    let active = active_style.get_or_insert_with(|| {
                        let font_handle = atlas.get_arc(outline_font_key);
                        let fallback_bundled =
                            crate::text::std14::bundled_from_fallback_resource_key(&item.font_key);
                        let mut style_flags_base = 0u8;
                        if item.is_bold {
                            style_flags_base |= STYLE_BOLD;
                        }
                        if item.is_italic {
                            style_flags_base |= STYLE_ITALIC;
                        }
                        let (fb_serif, fb_mono) = fallback_bundled
                            .map(|bf| {
                                let (s, m, _, _) = crate::text::std14::bundled_font_style_flags(bf);
                                (s, m)
                            })
                            .unwrap_or((false, false));
                        let is_serif = font_handle
                            .as_deref()
                            .map(|f| f.is_serif)
                            .unwrap_or(fb_serif);
                        let is_mono = font_handle.as_deref().map(|f| f.is_mono).unwrap_or(fb_mono);
                        if is_serif {
                            style_flags_base |= STYLE_SERIF;
                        }
                        if is_mono {
                            style_flags_base |= STYLE_MONO;
                        }
                        let base_font_is_bold =
                            font_handle.as_deref().map(|f| f.is_bold).unwrap_or(false);
                        let use_synth_bold = item.graphics.render_mode == 0
                            && item.is_bold
                            && !base_font_is_bold
                            && font_handle
                                .as_deref()
                                .map(|f| f.embedded_is_sfnt)
                                .unwrap_or(false);
                        let synth_stroke_width = (item.font_size_pt * 0.028).max(0.25);
                        let outline_override_bold =
                            if item.graphics.render_mode == 2 && item.is_bold && !base_font_is_bold
                            {
                                Some(base_font_is_bold)
                            } else {
                                Some(item.is_bold)
                            };
                        let outline_scope = atlas.outline_style_scope(
                            outline_font_key,
                            font_handle,
                            trm,
                            rot,
                            outline_override_bold,
                            Some(item.is_italic),
                        );
                        ActiveGlyphStyle {
                            item_font_key: item.font_key.as_ref().to_owned(),
                            outline_font_key: outline_font_key.to_owned(),
                            is_bold: item.is_bold,
                            is_italic: item.is_italic,
                            src_render_mode: item.graphics.render_mode,
                            font_size_bits,
                            linear_q,
                            style_flags_base,
                            use_synth_bold,
                            synth_stroke_width,
                            outline_scope,
                        }
                    });
                    let mut style_flags = active.style_flags_base;

                    // Determine effective render mode (keep original `2 Tr` faux bold or synthesize
                    // `2 Tr` when user toggles bold on a non-bold embedded font)
                    let (render_mode, stroke_color, stroke_paint, stroke_width) =
                        if active.use_synth_bold {
                            (
                                2u8,
                                item.color_argb,
                                item.graphics.fill_paint.as_ref().map(PdfPaint::to_stroke),
                                active.synth_stroke_width,
                            )
                        } else {
                            (
                                item.graphics.render_mode,
                                item.graphics.stroke_color_argb,
                                item.graphics.stroke_paint.clone(),
                                item.graphics.stroke_width_pt,
                            )
                        };

                    if item.ligature_continuation {
                        style_flags |= STYLE_LIGATURE_CONT;
                    }
                    let outline_id = if !item.unsupported_glyph
                        && !item.ligature_continuation
                        && (item.raw_code.is_some() || !item.ch.is_whitespace())
                        && render_mode != 3
                    {
                        if let Some(outline) = atlas.build_outline_in_scope(
                            &mut active.outline_scope,
                            if item.embedded_subset.is_some() {
                                None
                            } else {
                                item.raw_code
                            },
                            item.ch,
                        ) {
                            let id = outline.outline_id;
                            outlines.push(outline);
                            id
                        } else {
                            0
                        }
                    } else {
                        0
                    };

                    let (ul_x0_pdf, ul_y0_pdf) = trm.transform_point(0.0, -0.12);
                    let (ul_x1_pdf, ul_y1_pdf) = trm_next.transform_point(0.0, -0.12);
                    let (ul_sx, ul_sy) = pdf_point_to_visual(ul_x0_pdf, ul_y0_pdf, crop, rot);
                    let (ul_ex, ul_ey) = pdf_point_to_visual(ul_x1_pdf, ul_y1_pdf, crop, rot);
                    advance_decoration_run(
                        &mut ul_active,
                        item.is_underline,
                        DecorationSpan {
                            sx: ul_sx + dx,
                            sy: ul_sy + dy,
                            ex: ul_ex + dx,
                            ey: ul_ey + dy,
                            stroke_width_pt: (item.font_size_pt * 0.06).max(0.5),
                            color_argb: item.color_argb,
                            is_strikethrough: false,
                        },
                        &mut underlines,
                    );

                    let (st_x0_pdf, st_y0_pdf) = trm.transform_point(0.0, 0.30);
                    let (st_x1_pdf, st_y1_pdf) = trm_next.transform_point(0.0, 0.30);
                    let (st_sx, st_sy) = pdf_point_to_visual(st_x0_pdf, st_y0_pdf, crop, rot);
                    let (st_ex, st_ey) = pdf_point_to_visual(st_x1_pdf, st_y1_pdf, crop, rot);
                    advance_decoration_run(
                        &mut st_active,
                        item.is_strikethrough,
                        DecorationSpan {
                            sx: st_sx + dx,
                            sy: st_sy + dy,
                            ex: st_ex + dx,
                            ey: st_ey + dy,
                            stroke_width_pt: (item.font_size_pt * 0.06).max(0.5),
                            color_argb: item.color_argb,
                            is_strikethrough: true,
                        },
                        &mut underlines,
                    );

                    let adv_vis = if is_trailing_wrap_space {
                        0.0
                    } else {
                        (next_vx - vx).hypot(next_vy - vy)
                    };

                    glyphs.push(ShapedGlyph {
                        outline_id,
                        char_index: item.char_index,
                        char_utf16: u16::try_from(item.ch as u32).unwrap_or(0),
                        font_key: Arc::clone(&item.font_key),
                        encoded_bytes: std::mem::take(&mut item.encoded_bytes),
                        x_pt: gx,
                        baseline_pt: gy,
                        advance_pt: adv_vis,
                        pdf_width_1000: item.pdf_width_1000,
                        shaped_advance_1000: shaped_adv_1000,
                        font_size_pt: item.font_size_pt,
                        char_spacing_pt: item.char_spacing_pt,
                        horiz_scale_pct: item.graphics.horiz_scale_pct,
                        rotation_deg,
                        color_argb: item.color_argb,
                        stroke_color_argb: stroke_color,
                        fill_paint: item.graphics.fill_paint.clone(),
                        stroke_paint,
                        stroke_width_pt: stroke_width,
                        render_mode,
                        blend_mode: item.graphics.blend_mode,
                        style_flags,
                        line_index,
                        subset_missing: item.subset_missing,
                        embedded_subset_program: item
                            .embedded_subset
                            .as_ref()
                            .map(|subset| Arc::clone(&subset.program)),
                        embedded_subset_metadata: item
                            .embedded_subset
                            .as_ref()
                            .map(|subset| Arc::clone(&subset.metadata)),
                        highlight_color_argb: item.highlight_color_argb,
                        bounds_pt: glyph_bounds,
                    });

                    tx_cursor += adv_text_space;
                }

                flush_active_decorations(&mut ul_active, &mut st_active, &mut underlines);
            }

            char_offset += para_chars.len();
        }

        caret_stops.push(CaretStop {
            char_index: node.text.chars().count(),
            x_pt: line_end.0,
            y_pt: line_end.1,
            height_pt: base_font_size,
            line_index,
        });

        let clip_paths = relax_single_line_clip_paths(node, &glyphs);

        assemble_shaped_text_layout(
            node,
            ShapedLayoutParts {
                outlines,
                glyphs,
                caret_stops,
                underlines,
                selection_range,
                clip_paths,
                pdf_text_linear: linear_pdf,
                horiz_scale_pct: emitted_horiz_scale_pct,
                leading_pt: line_height_visual,
            },
        )
    }
}

/// When a mutated single-line frame extends past its original PDF `clip_paths` right edge,
/// relaxes the right edge of any tightening display-list clip path so live preview renders all
/// edited glyphs unclipped while preserving left, top, and bottom clip boundaries.
fn relax_single_line_clip_paths(
    node: &TextFrameNode,
    glyphs: &[ShapedGlyph],
) -> Arc<Vec<ClipPath>> {
    if node.clip_paths.is_empty()
        || !node.has_effective_mutation()
        || node.original_text.is_empty()
        || node.original_lines.len() > 1
    {
        return Arc::clone(&node.clip_paths);
    }
    let Some(clip_bbox) = crate::scene::clip_paths_bbox(&node.clip_paths) else {
        return Arc::clone(&node.clip_paths);
    };
    if clip_bbox.left >= clip_bbox.right
        || clip_bbox.top >= clip_bbox.bottom
        || !(node.original_bounds_pt.left < clip_bbox.right
            && node.original_bounds_pt.right > clip_bbox.left
            && node.original_bounds_pt.top < clip_bbox.bottom
            && node.original_bounds_pt.bottom > clip_bbox.top)
    {
        return Arc::clone(&node.clip_paths);
    }
    let max_glyph_right = glyphs
        .iter()
        .map(|g| g.bounds_pt.right)
        .fold(f32::NEG_INFINITY, f32::max);
    if !max_glyph_right.is_finite() || max_glyph_right <= clip_bbox.right + 0.5 {
        return Arc::clone(&node.clip_paths);
    }

    let target_right = max_glyph_right + 2.0;
    Arc::new(
        node.clip_paths
            .iter()
            .map(|cp| {
                let Some(r) = crate::scene::outline_ops_bbox(&cp.ops) else {
                    return cp.clone();
                };
                if r.right >= target_right {
                    return cp.clone();
                }
                let is_polygonal = cp.ops.iter().all(|op| {
                    matches!(
                        op,
                        OutlineOp::MoveTo(..) | OutlineOp::LineTo(..) | OutlineOp::Close
                    )
                });
                let ops = if is_polygonal {
                    cp.ops
                        .iter()
                        .map(|&op| match op {
                            OutlineOp::MoveTo(x, y) if x >= r.right - 1.0 => {
                                OutlineOp::MoveTo(target_right, y)
                            }
                            OutlineOp::LineTo(x, y) if x >= r.right - 1.0 => {
                                OutlineOp::LineTo(target_right, y)
                            }
                            other => other,
                        })
                        .collect()
                } else {
                    vec![
                        OutlineOp::MoveTo(r.left, r.top),
                        OutlineOp::LineTo(target_right, r.top),
                        OutlineOp::LineTo(target_right, r.bottom),
                        OutlineOp::LineTo(r.left, r.bottom),
                        OutlineOp::Close,
                    ]
                };
                ClipPath {
                    ops,
                    even_odd: cp.even_odd,
                }
            })
            .collect(),
    )
}

impl ShapedTextLayout {
    /// Returns true if the shaped layout contains unsupported scripts or characters that lacked a
    /// usable font glyph / encoding and could not be rendered or saved faithfully.
    pub fn has_unsupported_glyphs(&self) -> bool {
        if crate::scene::unsupported_script_in(&self.text).is_some() {
            return true;
        }
        self.glyphs.iter().any(|g| {
            let ch = char::from_u32(g.char_utf16 as u32);
            let is_ws = ch.map(|c| c.is_whitespace()).unwrap_or(false);
            let is_ctrl = ch.map(|c| c.is_control()).unwrap_or(false);
            let is_lig_cont = (g.style_flags & STYLE_LIGATURE_CONT) != 0;
            g.char_utf16 == 0xFFFD
                || (!is_ws
                    && !is_ctrl
                    && !is_lig_cont
                    && g.render_mode != 3
                    && g.encoded_bytes.is_empty())
        })
    }

    /// Returns the tight visual bounding box over all shaped glyphs & empty lines in visual page points.
    pub fn visual_bounds_pt(&self, fallback: PdfRect) -> PdfRect {
        if self.glyphs.is_empty() && self.caret_stops.is_empty() {
            return fallback;
        }
        let mut l = f32::INFINITY;
        let mut t = f32::INFINITY;
        let mut r = f32::NEG_INFINITY;
        let mut b = f32::NEG_INFINITY;
        for g in self.glyphs.iter() {
            l = l.min(g.bounds_pt.left);
            t = t.min(g.bounds_pt.top);
            r = r.max(g.bounds_pt.right);
            b = b.max(g.bounds_pt.bottom);
        }
        let include_caret_stops = self.glyphs.is_empty()
            || (self.page_rotate_deg.rem_euclid(360) == 0
                && self.glyphs.iter().all(|g| g.rotation_deg.abs() < 1.5));
        if include_caret_stops {
            for cs in self.caret_stops.iter() {
                l = l.min(cs.x_pt);
                t = t.min(cs.y_pt);
                r = r.max(cs.x_pt + 1.0);
                b = b.max(cs.y_pt + cs.height_pt);
            }
        }

        if !l.is_finite() || !t.is_finite() || !r.is_finite() || !b.is_finite() {
            fallback
        } else {
            PdfRect {
                left: l,
                top: t,
                right: r,
                bottom: b,
            }
        }
    }
}

struct ShapedRunItem<'a> {
    char_index: usize,
    ch: char,
    font_key: Arc<str>,
    font_size_pt: f32,
    font_size_text_space: f32,
    char_spacing_pt: f32,
    highlight_color_argb: Option<u32>,
    color_argb: u32,
    is_bold: bool,
    is_italic: bool,
    is_underline: bool,
    is_strikethrough: bool,
    encoded_bytes: GlyphBytes,
    raw_code: Option<u32>,
    subset_missing: bool,
    ligature_continuation: bool,
    unsupported_glyph: bool,
    pdf_width_1000: f32,
    shaped_advance_1000: f32,
    tx_advance: f32,
    vis_advance_pt: f32,
    x_offset_tx: f32,
    y_offset_tx: f32,
    graphics: &'a TextRunGraphics,
    embedded_subset: Option<EmbeddedSubsetGlyph>,
}

struct EmbeddedSubsetGlyph {
    font_key: String,
    program: Arc<[u8]>,
    metadata: Arc<crate::text::subset_font::SubsetFontMetadata>,
    width_1000: f32,
}

fn embedded_subset_glyph(
    handle: &crate::text::font::PdfFontHandle,
    ch: char,
) -> Option<EmbeddedSubsetGlyph> {
    use rustybuzz::ttf_parser::Permissions;

    if ch.is_whitespace() {
        return None;
    }
    let program = handle.embedded_font_bytes()?;
    let face = handle.cached_ttf_face()?;
    if face.tables().glyf.is_none() || face.is_variable() {
        return None;
    }
    if let Some(os2) = face.tables().os2
        && (!os2.is_subsetting_allowed()
            || !os2.is_outline_embedding_allowed()
            || matches!(os2.permissions(), Some(Permissions::Restricted)))
    {
        return None;
    }
    let glyph = crate::text::font::resolve_embedded_ttf_gid(face, ch)?;
    face.glyph_bounding_box(glyph)?;
    let width_1000 =
        f32::from(face.glyph_hor_advance(glyph)?) * 1000.0 / f32::from(face.units_per_em());
    Some(EmbeddedSubsetGlyph {
        font_key: handle.resource_name.clone(),
        program,
        metadata: Arc::new(
            crate::text::subset_font::SubsetFontMetadata::from_pdf_font_handle(handle),
        ),
        width_1000,
    })
}

/// When glyph advances match, the original show can keep all surrounding graphics operations,
/// decorations, text matrices and resources. Reuse its original positions for the editor as well.
fn same_advance_replacements(
    node: &TextFrameNode,
    atlas: &FontAtlas,
) -> Option<(Vec<OriginalGlyphToken>, Vec<SourceTextShow>)> {
    if node.has_format_or_box_mutation()
        || node.has_replaced_display_glyph()
        || node.flow_dy_pt.abs() > 1e-3
        || node
            .original_tokens
            .iter()
            .enumerate()
            .any(|(index, token)| {
                node.preserved_glyph_position(index)
                    .is_some_and(|position| position != token.char_index)
            })
    {
        return None;
    }

    let old_chars: Vec<_> = node.original_text.chars().collect();
    let new_chars: Vec<_> = node.text.chars().collect();
    if old_chars.len() != new_chars.len() {
        return None;
    }

    let mut tokens = (*node.original_tokens).clone();
    let mut token_index = 0;
    let mut affected_ops: BTreeMap<usize, ((usize, usize), ShowOpKind)> = BTreeMap::new();
    for (char_index, (&old, &new)) in old_chars.iter().zip(&new_chars).enumerate() {
        if old == new {
            continue;
        }
        if !old.is_ascii_graphic() || !new.is_ascii_graphic() {
            return None;
        }
        while tokens.get(token_index)?.char_index < char_index {
            token_index += 1;
        }
        let token = tokens.get_mut(token_index)?;
        if token.char_index != char_index || token.text.chars().count() != 1 {
            return None;
        }
        let op = node.op_spans.get(token.op_span_index)?;
        if !matches!(op.show_op_kind, ShowOpKind::Tj | ShowOpKind::TJ)
            || op.text_state_after.text_render_mode > 3
        {
            return None;
        }
        let font = atlas.get(&op.text_state_after.font_key)?;
        let bytes = font.encode_char(new)?;
        let code = bytes_to_u32(&bytes);
        let expected_width = font.emitted_pdf_width_1000_for_code(token.raw_code, old);
        let replacement_width = font.emitted_pdf_width_1000_for_code(code, new);
        if bytes.len() != token.raw_bytes.len()
            || token.raw_bytes.is_empty()
            || (expected_width - replacement_width).abs() > 1e-4
            || (font.pdf_width_1000_for_code(token.raw_code, old)
                - font.pdf_width_1000_for_code(code, new))
            .abs()
                > 1e-4
        {
            return None;
        }
        token.text = GlyphText::from_char(new);
        token.raw_code = code;
        token.raw_bytes = GlyphBytes::from(bytes);
        affected_ops.insert(token.op_span_index, (op.span, op.show_op_kind));
    }
    if affected_ops.is_empty() {
        return None;
    }

    let mut shows_by_op: HashMap<usize, Vec<u8>> = HashMap::with_capacity(affected_ops.len());
    for token in &tokens {
        if affected_ops.contains_key(&token.op_span_index) {
            shows_by_op
                .entry(token.op_span_index)
                .or_default()
                .extend_from_slice(&token.raw_bytes);
        }
    }
    let shows = affected_ops
        .into_iter()
        .map(|(index, (span, op_kind))| SourceTextShow {
            span,
            op_kind,
            encoded_bytes: shows_by_op.remove(&index).unwrap_or_default(),
        })
        .collect();
    Some((tokens, shows))
}

#[derive(Clone, Copy)]
struct OriginalGlyphEncoding<'a> {
    token: &'a OriginalGlyphToken,
    font_key: &'a str,
    scalar_count: usize,
    continuation: bool,
}

/// Keep each unchanged source glyph in its original font, including glyphs that are
/// represented by several Unicode scalars or cannot be reverse-encoded.
fn unchanged_glyph_encodings(node: &TextFrameNode) -> Vec<Option<OriginalGlyphEncoding<'_>>> {
    if node.original_tokens.is_empty() {
        return Vec::new();
    }
    let edited: Vec<_> = node.text.chars().collect();
    let mut encodings = vec![None; edited.len()];
    for (index, token) in node.original_tokens.iter().enumerate() {
        let Some(at) = node.preserved_glyph_position(index) else {
            continue;
        };
        if token.raw_bytes.is_empty() || token.text.contains('\n') {
            continue;
        }
        let scalar_count = token.text.chars().count();
        let Some(text) = edited.get(at..at + scalar_count) else {
            continue;
        };
        if !text.iter().copied().eq(token.text.chars()) {
            continue;
        }
        let font_key = node
            .op_spans
            .get(token.op_span_index)
            .map(|op| op.text_state_after.font_key.as_ref())
            .unwrap_or(node.text_state_after.font_key.as_ref());
        if let Some(slots) = encodings.get_mut(at..at + scalar_count) {
            for (offset, slot) in slots.iter_mut().enumerate() {
                *slot = Some(OriginalGlyphEncoding {
                    token,
                    font_key,
                    scalar_count,
                    continuation: offset != 0,
                });
            }
        }
    }
    encodings
}

#[inline]
fn runs_share_style(a: &StyledTextRun, b: &StyledTextRun) -> bool {
    (Arc::ptr_eq(&a.font_key, &b.font_key) || a.font_key == b.font_key)
        && (a.font_size_pt - b.font_size_pt).abs() < 1e-3
        && a.color_argb == b.color_argb
        && a.is_bold == b.is_bold
        && a.is_italic == b.is_italic
        && a.is_underline == b.is_underline
        && a.is_strikethrough == b.is_strikethrough
        && (a.char_spacing_pt - b.char_spacing_pt).abs() < 1e-3
        && a.graphics == b.graphics
        && a.highlight_color_argb == b.highlight_color_argb
}

struct LineRunShapingCtx<'a> {
    runs: &'a [StyledTextRun],
    fallback_run: &'a StyledTextRun,
    original_encodings: &'a [Option<OriginalGlyphEncoding<'a>>],
    base_graphics: &'a TextRunGraphics,
    scale_x: f32,
    scale_y: f32,
}

fn shape_line_runs<'a>(
    line_chars: &[(usize, char)],
    ctx: &LineRunShapingCtx<'a>,
    atlas: &FontAtlas,
) -> Vec<ShapedRunItem<'a>> {
    let LineRunShapingCtx {
        runs,
        fallback_run,
        original_encodings,
        base_graphics,
        scale_x,
        scale_y,
    } = *ctx;
    let mut out = Vec::with_capacity(line_chars.len());
    if line_chars.is_empty() {
        return out;
    }

    let runs_monotonic = runs
        .windows(2)
        .all(|w| w[0].start_char <= w[0].end_char && w[0].end_char <= w[1].start_char)
        && runs.last().is_none_or(|r| r.start_char <= r.end_char)
        && line_chars.windows(2).all(|w| w[0].0 <= w[1].0);
    let mut run_cursor = 0usize;

    // Group adjacent characters that share the exact same StyledTextRun attributes.
    let mut group_start = 0usize;
    while group_start < line_chars.len() {
        let start_ci = line_chars[group_start].0;
        let first_run = if runs_monotonic {
            while run_cursor < runs.len() && runs[run_cursor].end_char <= start_ci {
                run_cursor += 1;
            }
            if run_cursor < runs.len()
                && start_ci >= runs[run_cursor].start_char
                && start_ci < runs[run_cursor].end_char
            {
                &runs[run_cursor]
            } else {
                fallback_run
            }
        } else {
            run_for_char(runs, start_ci, fallback_run)
        };
        let mut group_end = group_start + 1;
        if runs_monotonic {
            let mut cur_run = first_run;
            let mut cur_is_fallback = std::ptr::eq(cur_run, fallback_run);
            while group_end < line_chars.len() {
                let ci = line_chars[group_end].0;
                if !cur_is_fallback && ci >= cur_run.start_char && ci < cur_run.end_char {
                    group_end += 1;
                    continue;
                }
                while run_cursor < runs.len() && runs[run_cursor].end_char <= ci {
                    run_cursor += 1;
                }
                let (next_run, next_is_fallback) = if run_cursor < runs.len()
                    && ci >= runs[run_cursor].start_char
                    && ci < runs[run_cursor].end_char
                {
                    (&runs[run_cursor], false)
                } else {
                    (fallback_run, true)
                };
                if next_is_fallback && cur_is_fallback {
                    group_end += 1;
                    continue;
                }
                if std::ptr::eq(next_run, cur_run) || runs_share_style(next_run, first_run) {
                    cur_run = next_run;
                    cur_is_fallback = next_is_fallback;
                    group_end += 1;
                } else {
                    break;
                }
            }
        } else {
            while group_end < line_chars.len() {
                let r = run_for_char(runs, line_chars[group_end].0, fallback_run);
                if runs_share_style(r, first_run) {
                    group_end += 1;
                } else {
                    break;
                }
            }
        }

        let slice = &line_chars[group_start..group_end];
        let font_size_pt = first_run.font_size_pt.max(1.0);
        let font_size_ts = (font_size_pt / scale_y).max(1e-4);
        let graphics = first_run.graphics.as_ref().unwrap_or(base_graphics);
        let horiz_scale = (graphics.horiz_scale_pct / 100.0).max(0.05) * scale_y / scale_x;

        let handle = atlas.get(&first_run.font_key);
        type RustybuzzAdvances = Vec<Option<(f32, f32, f32)>>;
        // Whole-run `rustybuzz` shaping when the PDF font carries an embedded SFNT program
        let rb_advances: Option<RustybuzzAdvances> = handle
            .and_then(|h| h.cached_rustybuzz_face())
            .and_then(|face| shape_whole_run_rustybuzz(face, slice));
        let mut cmap_lookup = if rb_advances.is_some() {
            handle.and_then(|h| h.unicode_cmap_match_lookup())
        } else {
            None
        };

        let mut fallback_rb: Option<(crate::text::std14::BundledFont, Option<RustybuzzAdvances>)> =
            None;
        let has_combining = slice.iter().any(|(_, c)| is_combining_mark(*c));
        for (local_idx, &(ci, ch)) in slice.iter().enumerate() {
            let mut item_font_key = Arc::clone(&first_run.font_key);
            let original = original_encodings
                .get(ci)
                .copied()
                .flatten()
                .filter(|encoding| encoding.font_key == first_run.font_key.as_ref());
            let ligature_continuation = original.is_some_and(|encoding| encoding.continuation);
            let mut unsupported_glyph = original.is_none()
                && (ch == char::REPLACEMENT_CHARACTER
                    || u16::try_from(ch as u32).is_err()
                    || (ch.is_control() && !ch.is_whitespace()));
            let encoded = handle
                .filter(|_| !unsupported_glyph && original.is_none())
                .and_then(|font| font.encode_char(ch));
            let embedded_subset = if !unsupported_glyph && encoded.is_none() && original.is_none() {
                handle
                    .filter(|font| {
                        font.is_bold == first_run.is_bold && font.is_italic == first_run.is_italic
                    })
                    .and_then(|font| embedded_subset_glyph(font, ch))
            } else {
                None
            };
            let (encoded_bytes, raw_code, subset_missing, fallback_bundled_used): (
                GlyphBytes,
                Option<u32>,
                bool,
                Option<crate::text::std14::BundledFont>,
            ) = if let Some(encoding) = original {
                let bytes = if encoding.continuation {
                    GlyphBytes::empty()
                } else {
                    encoding.token.raw_bytes.clone()
                };
                (bytes, Some(encoding.token.raw_code), false, None)
            } else if unsupported_glyph {
                (GlyphBytes::empty(), None, false, None)
            } else if let Some(subset) = &embedded_subset {
                use std::hash::{Hash, Hasher};
                let mut hasher = std::collections::hash_map::DefaultHasher::new();
                subset.font_key.hash(&mut hasher);
                let base = format!("MattarExact_{:016x}", hasher.finish());
                item_font_key = Arc::from(atlas.unique_resource_name(&base));
                (
                    GlyphBytes::from_slice(&(ch as u16).to_be_bytes()),
                    None,
                    true,
                    None,
                )
            } else {
                match handle {
                    Some(_h) => {
                        match encoded {
                            Some(bytes) => {
                                let code = bytes_to_u32(&bytes);
                                (GlyphBytes::from(bytes), Some(code), false, None)
                            }
                            None => {
                                if ch.is_whitespace() {
                                    // Leave encoded_bytes empty so SceneToPdfCompiler emits an exact
                                    // pure `TJ` numeric spacing advance instead of a corrupt 1-byte
                                    // `<20>` or `/DW`-wide `.notdef` inside a 2-byte Type0/Type3 font.
                                    (GlyphBytes::empty(), None, false, None)
                                } else {
                                    let primary = atlas.bundled_fallback_for(
                                        &first_run.font_key,
                                        first_run.is_bold,
                                        first_run.is_italic,
                                    );
                                    encode_bundled_fallback(
                                        atlas,
                                        primary,
                                        ch,
                                        false,
                                        &mut item_font_key,
                                        &mut unsupported_glyph,
                                    )
                                }
                            }
                        }
                    }
                    None => {
                        if let Some(primary) =
                            crate::text::std14::bundled_from_fallback_resource_key(
                                &first_run.font_key,
                            )
                        {
                            let effective_ch = if ch == '\t' { ' ' } else { ch };
                            encode_bundled_fallback(
                                atlas,
                                primary,
                                effective_ch,
                                true,
                                &mut item_font_key,
                                &mut unsupported_glyph,
                            )
                        } else if ch.is_whitespace() {
                            (GlyphBytes::from_byte(b' '), Some(b' ' as u32), false, None)
                        } else if let Some(b) = crate::text::std14::encode_winansi(ch) {
                            (GlyphBytes::from_byte(b), Some(b as u32), false, None)
                        } else {
                            let primary = crate::text::std14::BundledFont::Std14(
                                crate::text::std14::fallback_std14_for_style(
                                    false,
                                    false,
                                    first_run.is_bold,
                                    first_run.is_italic,
                                ),
                            );
                            encode_bundled_fallback(
                                atlas,
                                primary,
                                ch,
                                false,
                                &mut item_font_key,
                                &mut unsupported_glyph,
                            )
                        }
                    }
                }
            };

            let (fallback_adv_1000, pdf_width_1000) = if let Some(subset) = &embedded_subset {
                (subset.width_1000, subset.width_1000)
            } else if unsupported_glyph {
                (0.0, 0.0)
            } else if let Some(fb_bundled) = fallback_bundled_used {
                let effective_ch = if ch == '\t' { ' ' } else { ch };
                let w = crate::text::std14::bundled_font_face(fb_bundled)
                    .and_then(|face| {
                        face.glyph_index(effective_ch)
                            .filter(|gid| gid.0 != 0)
                            .and_then(|gid| face.glyph_hor_advance(gid))
                            .map(|width| {
                                f32::from(width) * 1000.0 / f32::from(face.units_per_em().max(1))
                            })
                    })
                    .unwrap_or_else(|| {
                        if is_combining_mark(effective_ch) {
                            0.0
                        } else {
                            crate::text::std14::bundled_width_1000(fb_bundled, effective_ch)
                        }
                    });
                (w, w)
            } else {
                // Probe visual and emitted advance widths in a single font table lookup
                // (preserving literal `0.0` Microsoft Word placeholder `/Widths` entries so
                // `SceneToPdfCompiler` inserts the exact compensating `TJ` shift automatically).
                match (handle, raw_code) {
                    (Some(h), Some(code)) => {
                        let (emitted_w, vis_adv) = h.resolve_widths_1000_for_code(code, ch);
                        (vis_adv, emitted_w)
                    }
                    (Some(h), None) => {
                        let vis_adv = h.pdf_width_1000_for_char(ch);
                        let emitted_w = if !encoded_bytes.is_empty() && h.is_type0 {
                            h.emitted_pdf_width_1000_for_code(0, ch)
                        } else {
                            vis_adv
                        };
                        (vis_adv, emitted_w)
                    }
                    (None, _) => {
                        let vis_adv = atlas.pdf_width_1000(&first_run.font_key, ch);
                        (vis_adv, vis_adv)
                    }
                }
            };

            let allow_rb = !unsupported_glyph
                && rb_advances.is_some()
                && original.is_none_or(|encoding| encoding.scalar_count == 1)
                && fallback_bundled_used.is_none()
                && (embedded_subset.is_some()
                    || cmap_lookup
                        .as_mut()
                        .is_some_and(|lookup| lookup.matches(raw_code, ch)));
            let (shaped_adv_1000, x_off_1000, y_off_1000) = if unsupported_glyph {
                (0.0, 0.0, 0.0)
            } else if allow_rb {
                rb_advances
                    .as_ref()
                    .and_then(|v| v.get(local_idx).and_then(|opt| *opt))
                    .filter(|(adv, _, _)| *adv > 0.0 || (!ch.is_ascii() && !ch.is_whitespace()))
                    .unwrap_or((fallback_adv_1000, 0.0, 0.0))
            } else if let Some(fb_bundled) = fallback_bundled_used {
                if has_combining || is_combining_mark(ch) {
                    let need_shape = fallback_rb
                        .as_ref()
                        .map(|(k, _)| *k != fb_bundled)
                        .unwrap_or(true);
                    if need_shape {
                        let res = rustybuzz::Face::from_slice(
                            crate::text::std14::bundled_font_ttf_bytes(fb_bundled),
                            0,
                        )
                        .and_then(|face| shape_whole_run_rustybuzz(&face, slice));
                        fallback_rb = Some((fb_bundled, res));
                    }
                    if let Some((adv, xo, yo)) = fallback_rb
                        .as_ref()
                        .and_then(|(_, v)| v.as_ref())
                        .and_then(|v| v.get(local_idx).and_then(|opt| *opt))
                    {
                        if is_combining_mark(ch) {
                            (adv, xo, yo)
                        } else {
                            (fallback_adv_1000, xo, yo)
                        }
                    } else {
                        (fallback_adv_1000, 0.0, 0.0)
                    }
                } else {
                    (fallback_adv_1000, 0.0, 0.0)
                }
            } else {
                (fallback_adv_1000, 0.0, 0.0)
            };

            let scalar_count = original.map_or(1.0, |encoding| encoding.scalar_count as f32);
            let shaped_adv_1000 = shaped_adv_1000 / scalar_count;
            let tx_advance = (shaped_adv_1000 / 1000.0) * font_size_ts * horiz_scale
                + first_run.char_spacing_pt / (scale_x * scalar_count);
            let vis_advance_pt = tx_advance * scale_x;

            out.push(ShapedRunItem {
                char_index: ci,
                ch,
                font_key: item_font_key,
                font_size_pt,
                font_size_text_space: font_size_ts,
                char_spacing_pt: first_run.char_spacing_pt,
                highlight_color_argb: first_run.highlight_color_argb,
                color_argb: first_run.color_argb,
                is_bold: first_run.is_bold,
                is_italic: first_run.is_italic,
                is_underline: first_run.is_underline,
                is_strikethrough: first_run.is_strikethrough,
                encoded_bytes,
                raw_code,
                subset_missing,
                ligature_continuation,
                unsupported_glyph,
                pdf_width_1000,
                shaped_advance_1000: shaped_adv_1000,
                tx_advance,
                vis_advance_pt,
                x_offset_tx: (x_off_1000 / 1000.0) * font_size_ts * horiz_scale,
                y_offset_tx: (y_off_1000 / 1000.0) * font_size_ts,
                graphics,
                embedded_subset,
            });
        }

        group_start = group_end;
    }

    out
}

/// Shapes a whole contiguous run string with `rustybuzz` (capturing OpenType GPOS kerning &
/// mark positioning) and maps per-cluster advances back to each input character in 1000-em units.
/// Characters that shape only to `.notdef` (`glyph_id == 0`) remain `None` so callers fall back
/// cleanly to 4-tier PDF widths rather than zero advance.
fn shape_whole_run_rustybuzz(
    face: &rustybuzz::Face<'_>,
    slice: &[(usize, char)],
) -> Option<Vec<Option<(f32, f32, f32)>>> {
    let upem = face.units_per_em().max(1) as f32;
    let scale_1000 = 1000.0 / upem;

    let mut run_str = String::with_capacity(slice.len());
    let mut byte_offsets: Vec<u32> = Vec::with_capacity(slice.len());
    for &(_, ch) in slice {
        byte_offsets.push(run_str.len() as u32);
        run_str.push(ch);
    }

    let mut buf = rustybuzz::UnicodeBuffer::new();
    buf.push_str(&run_str);
    // Keep 1-to-1 character-to-glyph correspondence for per-character PDF encoding/outlines while
    // preserving full GPOS kerning and mark-to-base / mark-to-mark positioning.
    let features = [
        rustybuzz::Feature::new(rustybuzz::ttf_parser::Tag::from_bytes(b"ccmp"), 0, ..),
        rustybuzz::Feature::new(rustybuzz::ttf_parser::Tag::from_bytes(b"liga"), 0, ..),
        rustybuzz::Feature::new(rustybuzz::ttf_parser::Tag::from_bytes(b"clig"), 0, ..),
    ];
    let shaped = rustybuzz::shape(face, &features, buf);

    let infos = shaped.glyph_infos();
    let positions = shaped.glyph_positions();
    if infos.is_empty() {
        return None;
    }

    let cluster_to_local = |cluster_byte: u32| -> usize {
        byte_offsets
            .partition_point(|&b_off| b_off <= cluster_byte)
            .saturating_sub(1)
    };

    let mut per_char: Vec<Option<(f32, f32, f32)>> = vec![None; slice.len()];
    let mut gi = 0usize;
    let mut start_local = cluster_to_local(infos[0].cluster);
    while gi < infos.len() {
        let cluster_byte = infos[gi].cluster;
        let mut gj = gi + 1;
        while gj < infos.len() && infos[gj].cluster == cluster_byte {
            gj += 1;
        }
        let next_start_local = if gj < infos.len() {
            cluster_to_local(infos[gj].cluster)
        } else {
            slice.len()
        };
        let end_local = if gj < infos.len() {
            next_start_local.max(start_local + 1)
        } else {
            slice.len()
        };
        let char_span = end_local.saturating_sub(start_local).max(1);
        let glyph_span = gj - gi;

        if glyph_span == char_span {
            for k in 0..glyph_span {
                let info = &infos[gi + k];
                let pos = &positions[gi + k];
                // Skip `.notdef` (glyph_id == 0) so missing subset glyphs fall back cleanly.
                if info.glyph_id == 0 {
                    continue;
                }
                per_char[start_local + k] = Some((
                    pos.x_advance as f32 * scale_1000,
                    pos.x_offset as f32 * scale_1000,
                    pos.y_offset as f32 * scale_1000,
                ));
            }
        } else {
            let mut any_valid = false;
            for k in 0..glyph_span {
                let info = &infos[gi + k];
                let pos = &positions[gi + k];
                if info.glyph_id == 0 {
                    continue;
                }
                any_valid = true;
                let target = start_local + k.min(char_span - 1);
                let entry = per_char[target].get_or_insert((0.0, 0.0, 0.0));
                entry.0 += pos.x_advance as f32 * scale_1000;
                entry.1 += pos.x_offset as f32 * scale_1000;
                entry.2 += pos.y_offset as f32 * scale_1000;
            }
            if any_valid && glyph_span < char_span {
                for slot in &mut per_char[(start_local + glyph_span)..end_local] {
                    slot.get_or_insert((0.0, 0.0, 0.0));
                }
            }
        }

        gi = gj;
        start_local = next_start_local;
    }

    Some(per_char)
}

pub(crate) struct OriginalTokenTrm<'a> {
    pub(crate) op_span: Option<&'a crate::scene::TextOpSpan>,
    #[cfg_attr(not(test), allow(dead_code))]
    pub(crate) tok_font_mat: PdfMatrix,
    pub(crate) trm: PdfMatrix,
    pub(crate) trm_end: PdfMatrix,
    pub(crate) eff_font_size_pt: f32,
}

impl<'a> OriginalTokenTrm<'a> {
    pub(crate) fn for_token(
        node: &'a TextFrameNode,
        tok: &OriginalGlyphToken,
        fallback_font_size: f32,
    ) -> Self {
        let op_span = node.op_spans.get(tok.op_span_index);
        let tok_ts = op_span
            .map(|s| s.text_state_after.as_ref())
            .unwrap_or(&node.text_state_after);
        let tok_tm_before = op_span
            .map(|s| s.text_matrix_before)
            .unwrap_or(node.text_matrix_before);
        let tok_ctm_before = op_span.map(|s| s.ctm_before).unwrap_or(node.ctm_before);
        let tok_horiz_scale = (tok_ts.horiz_scale_pct / 100.0).max(0.05);
        let tok_font_mat = PdfMatrix {
            a: tok_ts.font_size_pt * tok_horiz_scale,
            b: 0.0,
            c: 0.0,
            d: tok_ts.font_size_pt,
            e: 0.0,
            f: tok_ts.text_rise,
        };
        let eff_font_size_pt = op_span
            .map(|s| s.eff_font_size_pt)
            .unwrap_or(fallback_font_size)
            .max(1.0);
        let tm_tok = PdfMatrix {
            a: 1.0,
            b: 0.0,
            c: 0.0,
            d: 1.0,
            e: tok.tx_before,
            f: 0.0,
        }
        .concat(tok_tm_before);
        let trm = tok_font_mat.concat(tm_tok.concat(tok_ctm_before));
        let tm_end = PdfMatrix {
            a: 1.0,
            b: 0.0,
            c: 0.0,
            d: 1.0,
            e: tok.tx_before + tok.tx_advance,
            f: 0.0,
        }
        .concat(tok_tm_before);
        let trm_end = tok_font_mat.concat(tm_end.concat(tok_ctm_before));
        Self {
            op_span,
            tok_font_mat,
            trm,
            trm_end,
            eff_font_size_pt,
        }
    }

    pub(crate) fn part_trm_and_bounds(
        &self,
        part: usize,
        char_count: usize,
        crop: [f32; 4],
        rot: i32,
    ) -> (PdfMatrix, PdfMatrix, PdfRect) {
        let denom = char_count.max(1) as f32;
        let f0 = part as f32 / denom;
        let f1 = (part + 1) as f32 / denom;
        let part_trm_start = PdfMatrix {
            e: self.trm.e + (self.trm_end.e - self.trm.e) * f0,
            f: self.trm.f + (self.trm_end.f - self.trm.f) * f0,
            ..self.trm
        };
        let part_trm_end = PdfMatrix {
            e: self.trm.e + (self.trm_end.e - self.trm.e) * f1,
            f: self.trm.f + (self.trm_end.f - self.trm.f) * f1,
            ..self.trm
        };
        let bounds = rotated_glyph_bounds(
            part_trm_start,
            part_trm_end,
            crop,
            rot,
            self.eff_font_size_pt,
        );
        (part_trm_start, part_trm_end, bounds)
    }
}

pub(crate) fn rotated_glyph_bounds(
    trm: PdfMatrix,
    trm_next: PdfMatrix,
    crop: [f32; 4],
    rot: i32,
    font_size_pt: f32,
) -> PdfRect {
    let (p0x, p0y) = trm.transform_point(0.0, 0.85);
    let (p1x, p1y) = trm.transform_point(0.0, -0.22);
    let (p2x, p2y) = trm_next.transform_point(0.0, 0.85);
    let (p3x, p3y) = trm_next.transform_point(0.0, -0.22);
    let (v0x, v0y) = pdf_point_to_visual(p0x, p0y, crop, rot);
    let (v1x, v1y) = pdf_point_to_visual(p1x, p1y, crop, rot);
    let (v2x, v2y) = pdf_point_to_visual(p2x, p2y, crop, rot);
    let (v3x, v3y) = pdf_point_to_visual(p3x, p3y, crop, rot);
    let left = v0x.min(v1x).min(v2x).min(v3x);
    let top = v0y.min(v1y).min(v2y).min(v3y);
    let right = v0x.max(v1x).max(v2x).max(v3x).max(left + 0.5);
    let bottom = v0y
        .max(v1y)
        .max(v2y)
        .max(v3y)
        .max(top + (font_size_pt * 0.25).max(0.5));
    PdfRect {
        left,
        top,
        right,
        bottom,
    }
}

fn normalize_linear_matrix(m: PdfMatrix) -> PdfMatrix {
    let sx = m.a.hypot(m.b).max(1e-4);
    let sy = m.c.hypot(m.d).max(1e-4);
    PdfMatrix {
        a: m.a / sx,
        b: m.b / sx,
        c: m.c / sy,
        d: m.d / sy,
        e: 0.0,
        f: 0.0,
    }
}

fn default_styled_run(node: &TextFrameNode) -> StyledTextRun {
    let ts = &node.text_state_after;
    let first = node.runs.first();
    StyledTextRun {
        start_char: 0,
        end_char: node.text.chars().count(),
        font_key: ts.font_key.clone(),
        font_size_pt: first
            .map(|r| r.font_size_pt)
            .unwrap_or(ts.font_size_pt)
            .max(1.0),
        color_argb: first.map(|r| r.color_argb).unwrap_or(0xFF00_0000),
        is_bold: first.map(|r| r.is_bold).unwrap_or(false),
        is_italic: first.map(|r| r.is_italic).unwrap_or(false),
        is_underline: false,
        is_strikethrough: false,
        char_spacing_pt: 0.0,
        graphics: None,
        highlight_color_argb: None,
    }
}

fn flush_active_decorations(
    ul_active: &mut Option<(f32, f32, f32, f32, f32, u32)>,
    st_active: &mut Option<(f32, f32, f32, f32, f32, u32)>,
    underlines: &mut Vec<UnderlineSegment>,
) {
    if let Some((x0, y0, x1, y1, sw, col)) = ul_active.take() {
        underlines.push(UnderlineSegment {
            x0,
            y0,
            x1,
            y1,
            stroke_width_pt: sw,
            color_argb: col,
            is_strikethrough: false,
        });
    }
    if let Some((x0, y0, x1, y1, sw, col)) = st_active.take() {
        underlines.push(UnderlineSegment {
            x0,
            y0,
            x1,
            y1,
            stroke_width_pt: sw,
            color_argb: col,
            is_strikethrough: true,
        });
    }
}

fn encode_bundled_fallback(
    atlas: &FontAtlas,
    primary: crate::text::std14::BundledFont,
    ch: char,
    only_update_key_on_cascade: bool,
    item_font_key: &mut Arc<str>,
    unsupported_glyph: &mut bool,
) -> (
    GlyphBytes,
    Option<u32>,
    bool,
    Option<crate::text::std14::BundledFont>,
) {
    if let Some(face) = resolve_bundled_fallback(primary, ch)
        && let Ok(cid) = u16::try_from(ch as u32)
    {
        if !only_update_key_on_cascade || face != primary {
            let base = crate::text::std14::bundled_pdf_font_resource_key(face);
            *item_font_key = Arc::from(atlas.unique_resource_name(base));
        }
        return (
            GlyphBytes::from_slice(&cid.to_be_bytes()),
            Some(cid as u32),
            true,
            Some(face),
        );
    }
    *unsupported_glyph = true;
    (GlyphBytes::empty(), None, false, None)
}

struct ShapedLayoutParts {
    outlines: Vec<Arc<GlyphOutline>>,
    glyphs: Vec<ShapedGlyph>,
    caret_stops: Vec<CaretStop>,
    underlines: Vec<UnderlineSegment>,
    selection_range: Option<(usize, usize)>,
    clip_paths: Arc<Vec<ClipPath>>,
    pdf_text_linear: PdfMatrix,
    horiz_scale_pct: f32,
    leading_pt: f32,
}

fn assemble_shaped_text_layout(node: &TextFrameNode, parts: ShapedLayoutParts) -> ShapedTextLayout {
    let ShapedLayoutParts {
        outlines,
        glyphs,
        caret_stops,
        underlines,
        selection_range,
        clip_paths,
        pdf_text_linear,
        horiz_scale_pct,
        leading_pt,
    } = parts;
    let ts = &node.text_state_after;
    let highlight_rects = compute_highlight_rects(&glyphs, node.highlight_color_argb);
    let selection_rects = compute_selection_rects(&glyphs, selection_range);

    ShapedTextLayout {
        text: node.text.clone(),
        outlines: Arc::new(outlines),
        glyphs: Arc::new(glyphs),
        caret_stops: Arc::new(caret_stops),
        selection_rects,
        underlines: Arc::new(underlines),
        highlight_rects: Arc::new(highlight_rects),
        clip_paths,
        pdf_text_linear,
        horiz_scale_pct,
        text_rise: ts.text_rise,
        char_spacing: ts.char_spacing,
        word_spacing: ts.word_spacing,
        leading_pt,
        page_rotate_deg: node.page_rotate_deg,
        source_text_shows: Arc::new(Vec::new()),
    }
}

fn run_for_char<'a>(
    runs: &'a [StyledTextRun],
    char_index: usize,
    fallback: &'a StyledTextRun,
) -> &'a StyledTextRun {
    runs.iter()
        .find(|r| char_index >= r.start_char && char_index < r.end_char)
        .unwrap_or(fallback)
}

#[derive(Clone, Copy)]
struct DecorationSpan {
    sx: f32,
    sy: f32,
    ex: f32,
    ey: f32,
    stroke_width_pt: f32,
    color_argb: u32,
    is_strikethrough: bool,
}

fn advance_decoration_run(
    active: &mut Option<(f32, f32, f32, f32, f32, u32)>,
    enabled: bool,
    span: DecorationSpan,
    out: &mut Vec<UnderlineSegment>,
) {
    let DecorationSpan {
        sx,
        sy,
        ex,
        ey,
        stroke_width_pt,
        color_argb,
        is_strikethrough,
    } = span;
    if enabled {
        match *active {
            Some((_, _, _, _, _, col)) if col == color_argb => {
                if let Some(ref mut seg) = *active {
                    seg.2 = ex;
                    seg.3 = ey;
                }
            }
            Some((x0, y0, x1, y1, sw, col)) => {
                out.push(UnderlineSegment {
                    x0,
                    y0,
                    x1,
                    y1,
                    stroke_width_pt: sw,
                    color_argb: col,
                    is_strikethrough,
                });
                *active = Some((sx, sy, ex, ey, stroke_width_pt, color_argb));
            }
            None => {
                *active = Some((sx, sy, ex, ey, stroke_width_pt, color_argb));
            }
        }
    } else if let Some((x0, y0, x1, y1, sw, col)) = active.take() {
        out.push(UnderlineSegment {
            x0,
            y0,
            x1,
            y1,
            stroke_width_pt: sw,
            color_argb: col,
            is_strikethrough,
        });
    }
}

/// Builds Section 7 highlight rects. When individual glyphs carry a per-run highlight color
/// (sub-range inline styling), emits one tight rect per contiguous same-color highlighted run so
/// sub-range highlights stay exact. Otherwise falls back to full-line bands for node-level
/// highlight (re-attached `/MattarHighlight` on reopen or full-node styling).
fn compute_highlight_rects(
    glyphs: &[ShapedGlyph],
    node_highlight_color_argb: Option<u32>,
) -> Vec<HighlightRect> {
    if glyphs.is_empty() {
        return Vec::new();
    }
    let has_run_highlight = glyphs.iter().any(|g| g.highlight_color_argb.is_some());
    if has_run_highlight {
        let mut rects: Vec<HighlightRect> = Vec::new();
        let mut cur: Option<HighlightRect> = None;
        let mut cur_line: Option<usize> = None;
        let flush = |cur: &mut Option<HighlightRect>,
                     cur_line: &mut Option<usize>,
                     rects: &mut Vec<HighlightRect>| {
            if let Some(c) = cur.take() {
                rects.push(HighlightRect {
                    left: c.left - 1.5,
                    top: c.top - 0.5,
                    right: c.right + 1.5,
                    bottom: c.bottom + 1.0,
                    color_argb: c.color_argb,
                });
            }
            *cur_line = None;
        };
        for g in glyphs {
            let Some(color) = g.highlight_color_argb else {
                flush(&mut cur, &mut cur_line, &mut rects);
                continue;
            };
            let same_group = cur
                .as_ref()
                .is_some_and(|c| cur_line == Some(g.line_index) && c.color_argb == color);
            if same_group {
                if let Some(c) = cur.as_mut() {
                    c.left = c.left.min(g.bounds_pt.left);
                    c.top = c.top.min(g.bounds_pt.top);
                    c.right = c.right.max(g.bounds_pt.right);
                    c.bottom = c.bottom.max(g.bounds_pt.bottom);
                }
            } else {
                flush(&mut cur, &mut cur_line, &mut rects);
                cur = Some(HighlightRect {
                    left: g.bounds_pt.left,
                    top: g.bounds_pt.top,
                    right: g.bounds_pt.right,
                    bottom: g.bounds_pt.bottom,
                    color_argb: color,
                });
                cur_line = Some(g.line_index);
            }
        }
        flush(&mut cur, &mut cur_line, &mut rects);
        return rects;
    }
    // Node-level highlight (re-attached third-party `/MattarHighlight` or full-node styling):
    // one band per text line.
    let Some(color_argb) = node_highlight_color_argb else {
        return Vec::new();
    };
    let mut line_bands: std::collections::BTreeMap<usize, PdfRect> =
        std::collections::BTreeMap::new();
    for g in glyphs {
        line_bands
            .entry(g.line_index)
            .and_modify(|r| {
                r.left = r.left.min(g.bounds_pt.left);
                r.top = r.top.min(g.bounds_pt.top);
                r.right = r.right.max(g.bounds_pt.right);
                r.bottom = r.bottom.max(g.bounds_pt.bottom);
            })
            .or_insert(g.bounds_pt);
    }
    line_bands
        .into_values()
        .map(|band| HighlightRect {
            left: band.left - 1.5,
            top: band.top - 0.5,
            right: band.right + 1.5,
            bottom: band.bottom + 1.0,
            color_argb,
        })
        .collect()
}

fn bytes_to_u32(b: &[u8]) -> u32 {
    let mut v = 0u32;
    for &byte in b {
        v = (v << 8) | (byte as u32);
    }
    v
}

#[cfg(test)]
mod tests {
    use std::sync::Arc;

    use super::*;
    use crate::SaveMode;
    use crate::pdf::cos::PdfDocumentReader;
    use crate::pdf::parser::PageSceneParser;
    use crate::scene::{DirtyMask, SceneNode};
    use crate::session::PdfSession;
    use crate::text::std14::{bundled_font_face, bundled_from_fallback_resource_key};

    fn minimal_std14_pdf(base_font: &str) -> Vec<u8> {
        let stream = b"BT /F1 14 Tf 72 700 Td (Hello) Tj ET\n";
        crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>"
                    .to_vec(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", stream)),
            (
                5,
                format!("<< /Type /Font /Subtype /Type1 /BaseFont /{base_font} >>").into_bytes(),
            ),
        ])
    }

    #[test]
    fn shaper_cascades_missing_symbols_to_inter_or_noto_with_exact_widths() {
        let pdf = minimal_std14_pdf("Times-Bold");
        let reader = Arc::new(PdfDocumentReader::parse(&pdf).expect("parse minimal PDF"));
        let source: Arc<dyn crate::ByteSource> = Arc::new(pdf.clone());
        let page = reader.page(&pdf, 0).expect("resolve page 0");
        let raw_content = reader
            .read_page_content_bytes(&pdf, page)
            .expect("read page content");
        let mut atlas = FontAtlas::new(None);
        let scene = PageSceneParser::parse_page_with_source_and_content(
            &reader,
            &source,
            page,
            &raw_content,
            &mut atlas,
        )
        .expect("parse page scene");
        let mut node = scene
            .root
            .children
            .iter()
            .find_map(|child| match child.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.clone()),
                _ => None,
            })
            .expect("parsed TextFrameNode");

        let text = "Total ₹100 ✓ ✗ ★".to_string();
        node.text = text.clone();
        node.runs[0].end_char = text.chars().count();
        node.dirty_mask = DirtyMask::GLYPHS;

        assert_eq!(crate::scene::unsupported_script_in(&node.text), None);
        let layout = PdfTextShaper::shape_frame(&node, &mut atlas, None);
        assert!(
            !layout.has_unsupported_glyphs(),
            "symbols should be supported via bundled fallback"
        );

        for sym in ['₹', '✓', '✗', '★'] {
            let glyph = layout
                .glyphs
                .iter()
                .find(|g| g.char_utf16 == sym as u16)
                .unwrap_or_else(|| panic!("shaped glyph missing for U+{:04X}", sym as u32));
            assert!(
                glyph.subset_missing,
                "symbol U+{:04X} uses subset fallback",
                sym as u32
            );
            assert_eq!(glyph.encoded_bytes, (sym as u16).to_be_bytes().to_vec());
            assert!(
                glyph.font_key.starts_with("MattarInter_")
                    || glyph.font_key.starts_with("MattarNoto_"),
                "unexpected fallback key {} for U+{:04X}",
                glyph.font_key,
                sym as u32
            );
            let bf = bundled_from_fallback_resource_key(&glyph.font_key)
                .expect("valid fallback resource key");
            let face = bundled_font_face(bf).expect("cached bundled face");
            let gid = face
                .glyph_index(sym)
                .filter(|g| g.0 != 0)
                .expect("glyph mapped in resolved face");
            let expected_w = f32::from(face.glyph_hor_advance(gid).expect("hmtx advance")) * 1000.0
                / f32::from(face.units_per_em().max(1));
            assert!(
                (glyph.pdf_width_1000 - expected_w).abs() < 1e-4,
                "width mismatch for U+{:04X}: got {} expected {}",
                sym as u32,
                glyph.pdf_width_1000,
                expected_w
            );
        }
    }

    #[test]
    fn editing_and_saving_symbols_embeds_inter_or_noto_subset_font() {
        let source = Arc::new(minimal_std14_pdf("Helvetica"));
        let mut session = PdfSession::open(source, None).expect("open std14 PDF");
        let nodes = session.list_text_nodes(0).expect("list nodes");
        assert_eq!(nodes.len(), 1);
        let node_id = nodes[0].id.clone();

        let edited = "Price ₹250 ✓ ✗ ★".to_string();
        session
            .replace_text(
                0,
                &node_id,
                edited.clone(),
                edited.chars().count(),
                None,
                1000,
            )
            .expect("replace_text accepts fallback symbols without ReadOnlyScript");

        let saved = session
            .compile_save(SaveMode::Incremental)
            .expect("compile_save embeds fallback subset font");
        let saved_str = String::from_utf8_lossy(&saved);
        assert!(
            saved_str.contains("/MattarInter_") || saved_str.contains("/MattarNoto_"),
            "saved PDF should declare MattarInter_* or MattarNoto_* fallback font resource"
        );

        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved PDF");
        let reopened_nodes = reopened.list_text_nodes(0).expect("list reopened nodes");
        let joined: String = reopened_nodes
            .iter()
            .map(|n| n.text.as_str())
            .collect::<Vec<_>>()
            .join(" ");
        for sym in ['₹', '✓', '✗', '★'] {
            assert!(
                joined.contains(sym),
                "reopened PDF text {joined:?} should preserve U+{:04X}",
                sym as u32
            );
        }
    }

    #[test]
    fn shape_whole_run_rustybuzz_cluster_lookup_handles_multibyte_combining_and_long_runs() {
        let ttf = crate::text::std14::bundled_font_ttf_bytes(
            crate::text::std14::BundledFont::InterRegular,
        );
        let face = rustybuzz::Face::from_slice(ttf, 0).expect("bundled Inter face");

        let sample = format!(
            "AV To cafe\u{0301} — naïve résumé ₹250 {}",
            "Quick brown fox jumps over the lazy dog. ".repeat(12)
        );
        let slice: Vec<(usize, char)> = sample.chars().enumerate().collect();
        let shaped = shape_whole_run_rustybuzz(&face, &slice).expect("rustybuzz advances");
        assert_eq!(shaped.len(), slice.len());

        // Every printable ASCII letter should have a positive advance, and combining acute accent
        // should remain mapped to its own local index without corrupting surrounding letters.
        for (idx, &(_, ch)) in slice.iter().enumerate() {
            if ch.is_ascii_alphanumeric() {
                let (adv, _, _) = shaped[idx].expect("ASCII alphanumeric should have advance");
                assert!(
                    adv > 0.0,
                    "expected positive advance for '{ch}' at {idx}, got {adv}"
                );
            }
        }

        // Verify binary search cluster lookup matches the reference reverse linear scan for every
        // possible byte offset in a mixed ASCII + multi-byte UTF-8 string.
        let mut run_str = String::new();
        let mut byte_offsets = Vec::new();
        for &(_, ch) in &slice {
            byte_offsets.push(run_str.len() as u32);
            run_str.push(ch);
        }
        for cluster_byte in 0..=(run_str.len() as u32 + 2) {
            let binary = byte_offsets
                .partition_point(|&b_off| b_off <= cluster_byte)
                .saturating_sub(1);
            let linear = byte_offsets
                .iter()
                .enumerate()
                .rev()
                .find(|&(_, &b_off)| b_off <= cluster_byte)
                .map(|(li, _)| li)
                .unwrap_or(0);
            assert_eq!(binary, linear, "mismatch at cluster_byte={cluster_byte}");
        }
    }

    #[test]
    fn mutated_single_line_overflowing_clip_relaxes_preview_and_escapes_on_save() {
        // Build a minimal 1-page PDF where "Hello World" is wrapped in a tight clip box
        // (x=70..136, width=66pt) with wide open space to its right on a 612pt page.
        let stream = b"q\n70 690 66 30 re W n\nBT\n/F1 12 Tf\n72 700 Td\n(Hello World) Tj\nET\nQ\n";
        let pdf = crate::test_pdf_builder::build_single_page_helvetica_pdf(
            stream, 612.0, 792.0, false, false,
        );

        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open clipped pdf");
        let nodes = session.list_text_nodes(0).expect("list nodes");
        assert_eq!(nodes.len(), 1);
        let node_id = nodes[0].id.clone();

        // Untouched edit entry must preserve the original tight clip box.
        session.promote_node(0, &node_id).expect("promote");
        let untouched_layout = session.get_layout(&node_id).expect("untouched layout");
        let orig_clip_bbox =
            crate::scene::clip_paths_bbox(&untouched_layout.clip_paths).expect("orig clip");
        assert!(
            (orig_clip_bbox.right - 136.0).abs() <= 0.5,
            "untouched preview clip should stay at 136.0, got {}",
            orig_clip_bbox.right
        );

        // Appending text extends past the 136pt clip box -> stays single-line, relaxes preview clip,
        // and escapes the tight q..Q clip scope on compile_save.
        let edited = "Hello World Extended Heading".to_string();
        session
            .replace_text(0, &node_id, edited.clone(), edited.len(), None, 1000)
            .expect("replace text");
        let edited_layout = session.get_layout(&node_id).expect("edited layout");
        assert!(
            edited_layout.glyphs.iter().all(|g| g.line_index == 0),
            "heading should remain single-line after runway expansion"
        );
        let relaxed_clip_bbox =
            crate::scene::clip_paths_bbox(&edited_layout.clip_paths).expect("relaxed clip");
        let visual_right = edited_layout
            .glyphs
            .iter()
            .map(|g| g.bounds_pt.right)
            .fold(f32::NEG_INFINITY, f32::max);
        assert!(
            relaxed_clip_bbox.right >= visual_right,
            "live preview clip right ({}) must cover extended glyphs ({})",
            relaxed_clip_bbox.right,
            visual_right
        );

        let saved = session
            .compile_save(SaveMode::Incremental)
            .expect("compile_save should succeed");
        let reader = crate::pdf::cos::PdfDocumentReader::parse(&saved).expect("parse saved");
        let page = reader.page(&saved, 0).expect("page 0");
        let saved_stream = String::from_utf8_lossy(
            &reader
                .read_page_content_bytes(reader.pdf_slice(&saved), page)
                .expect("read content"),
        )
        .into_owned();
        let q_end = saved_stream
            .find("ET\nQ\n")
            .expect("original tight clip scope Q remains balanced");
        let after_clip = &saved_stream[q_end + 5..];
        assert!(
            after_clip.contains("BT\n") && after_clip.contains("TJ"),
            "escaped text must be emitted via top-level appended block after original Q:\n{saved_stream}"
        );

        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved");
        let reopened_nodes = reopened.list_text_nodes(0).expect("list reopened");
        assert!(
            reopened_nodes.iter().any(|n| n.text == edited),
            "reopened PDF should contain full unclipped text, got {:?}",
            reopened_nodes.iter().map(|n| &n.text).collect::<Vec<_>>()
        );
    }

    #[test]
    fn flush_active_decorations_emits_underline_before_strikethrough_and_clears_active() {
        let mut ul_active = Some((10.0, 20.0, 50.0, 20.0, 0.8, 0xFF11_2233));
        let mut st_active = Some((10.0, 14.0, 50.0, 14.0, 0.6, 0xFF44_5566));
        let mut underlines = Vec::new();

        flush_active_decorations(&mut ul_active, &mut st_active, &mut underlines);

        assert!(ul_active.is_none());
        assert!(st_active.is_none());
        assert_eq!(underlines.len(), 2);
        assert!(!underlines[0].is_strikethrough);
        assert_eq!(underlines[0].color_argb, 0xFF11_2233);
        assert_eq!(underlines[0].stroke_width_pt, 0.8);
        assert!(underlines[1].is_strikethrough);
        assert_eq!(underlines[1].color_argb, 0xFF44_5566);
        assert_eq!(underlines[1].stroke_width_pt, 0.6);

        // Subsequent flush with no active runs is a no-op.
        flush_active_decorations(&mut ul_active, &mut st_active, &mut underlines);
        assert_eq!(underlines.len(), 2);
    }

    #[test]
    fn encode_bundled_fallback_respects_face_not_equal_primary_guard() {
        let atlas = FontAtlas::new(None);
        let primary =
            crate::text::std14::BundledFont::Std14(crate::text::std14::Std14Font::Helvetica);
        let primary_key = crate::text::std14::bundled_pdf_font_resource_key(primary);

        // Same-face character ('A'): guarded branch preserves existing item_font_key.
        let mut key_guarded: Arc<str> = Arc::from("ExistingFallbackKey");
        let mut unsupported = false;
        let (bytes, raw_code, subset_missing, used_face) = encode_bundled_fallback(
            &atlas,
            primary,
            'A',
            true,
            &mut key_guarded,
            &mut unsupported,
        );
        assert!(!unsupported);
        assert!(subset_missing);
        assert_eq!(used_face, Some(primary));
        assert_eq!(bytes.as_ref(), (b'A' as u16).to_be_bytes());
        assert_eq!(raw_code, Some(b'A' as u32));
        assert_eq!(key_guarded.as_ref(), "ExistingFallbackKey");

        // Same-face character ('A'): unguarded branch always updates item_font_key.
        let mut key_unguarded: Arc<str> = Arc::from("F1");
        let mut unsupported_unguarded = false;
        let _ = encode_bundled_fallback(
            &atlas,
            primary,
            'A',
            false,
            &mut key_unguarded,
            &mut unsupported_unguarded,
        );
        assert!(!unsupported_unguarded);
        assert_eq!(key_unguarded.as_ref(), primary_key);

        // Cascaded character ('★' cascades out of Std14 Helvetica to Inter/Noto): guarded branch updates key.
        let mut key_cascaded: Arc<str> = Arc::from(primary_key);
        let mut unsupported_cascaded = false;
        let (sym_bytes, sym_code, sym_subset, sym_face) = encode_bundled_fallback(
            &atlas,
            primary,
            '★',
            true,
            &mut key_cascaded,
            &mut unsupported_cascaded,
        );
        assert!(!unsupported_cascaded);
        assert!(sym_subset);
        assert_eq!(sym_bytes.as_ref(), ('★' as u16).to_be_bytes());
        assert_eq!(sym_code, Some('★' as u32));
        let cascaded_face = sym_face.expect("star symbol resolves to a bundled fallback face");
        assert_ne!(cascaded_face, primary);
        assert_eq!(
            key_cascaded.as_ref(),
            crate::text::std14::bundled_pdf_font_resource_key(cascaded_face)
        );
    }

    #[test]
    fn shape_frame_second_fallback_branch_normalizes_tab_and_preserves_primary_key() {
        let pdf = minimal_std14_pdf("Helvetica");
        let reader = Arc::new(PdfDocumentReader::parse(&pdf).expect("parse minimal PDF"));
        let source: Arc<dyn crate::ByteSource> = Arc::new(pdf.clone());
        let page = reader.page(&pdf, 0).expect("resolve page 0");
        let raw_content = reader
            .read_page_content_bytes(&pdf, page)
            .expect("read page content");
        let mut atlas = FontAtlas::new(None);
        let scene = PageSceneParser::parse_page_with_source_and_content(
            &reader,
            &source,
            page,
            &raw_content,
            &mut atlas,
        )
        .expect("parse page scene");
        let mut node = scene
            .root
            .children
            .iter()
            .find_map(|child| match child.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.clone()),
                _ => None,
            })
            .expect("parsed TextFrameNode");

        // Point the run at a bundled fallback resource key absent from `atlas` so `shape_line_runs`
        // enters the second fallback branch (`handle == None`, `bundled_from_fallback_resource_key == Some`).
        let primary =
            crate::text::std14::BundledFont::Std14(crate::text::std14::Std14Font::Helvetica);
        let primary_key = crate::text::std14::bundled_pdf_font_resource_key(primary).to_string();
        assert!(atlas.get(&primary_key).is_none());
        assert_eq!(
            bundled_from_fallback_resource_key(&primary_key),
            Some(primary)
        );

        let text = "A\t★".to_string();
        node.text = text.clone();
        node.text_state_after.font_key = Arc::from(primary_key.as_str());
        node.runs[0].font_key = Arc::clone(&node.text_state_after.font_key);
        node.runs[0].end_char = text.chars().count();
        node.dirty_mask = DirtyMask::GLYPHS;

        let layout = PdfTextShaper::shape_frame(&node, &mut atlas, None);

        let a_glyph = layout
            .glyphs
            .iter()
            .find(|g| g.char_utf16 == 'A' as u16)
            .expect("glyph for 'A'");
        assert_eq!(a_glyph.font_key.as_ref(), primary_key);
        assert_eq!(a_glyph.encoded_bytes, ('A' as u16).to_be_bytes().to_vec());

        let tab_glyph = layout
            .glyphs
            .iter()
            .find(|g| g.char_utf16 == '\t' as u16)
            .expect("glyph for '\\t'");
        assert!(tab_glyph.subset_missing);
        assert_eq!(
            tab_glyph.encoded_bytes,
            (' ' as u16).to_be_bytes().to_vec(),
            "tab must normalize to space CID in second fallback branch"
        );
        assert_eq!(
            tab_glyph.font_key.as_ref(),
            primary_key,
            "same-face tab/space must preserve primary fallback key"
        );

        let star_glyph = layout
            .glyphs
            .iter()
            .find(|g| g.char_utf16 == '★' as u16)
            .expect("glyph for '★'");
        assert!(star_glyph.subset_missing);
        assert_eq!(
            star_glyph.encoded_bytes,
            ('★' as u16).to_be_bytes().to_vec()
        );
        assert_ne!(star_glyph.font_key.as_ref(), primary_key);
        assert!(
            star_glyph.font_key.starts_with("MattarInter_")
                || star_glyph.font_key.starts_with("MattarNoto_"),
            "cascaded symbol should switch to Inter/Noto fallback key, got {}",
            star_glyph.font_key
        );
    }

    #[test]
    fn original_token_trm_handles_single_multi_missing_span_scale_clamp_and_rotation() {
        use crate::scene::{GlyphBytes, GlyphText};

        let pdf = minimal_std14_pdf("Helvetica");
        let reader = Arc::new(PdfDocumentReader::parse(&pdf).expect("parse minimal PDF"));
        let source: Arc<dyn crate::ByteSource> = Arc::new(pdf.clone());
        let page = reader.page(&pdf, 0).expect("resolve page 0");
        let raw_content = reader
            .read_page_content_bytes(&pdf, page)
            .expect("read page content");
        let mut atlas = FontAtlas::new(None);
        let scene = PageSceneParser::parse_page_with_source_and_content(
            &reader,
            &source,
            page,
            &raw_content,
            &mut atlas,
        )
        .expect("parse page scene");
        let mut node = scene
            .root
            .children
            .iter()
            .find_map(|child| match child.as_ref() {
                SceneNode::TextFrame(tf) => Some((**tf).clone()),
                _ => None,
            })
            .expect("parsed TextFrameNode");

        let crop = [0.0, 0.0, 612.0, 792.0];
        let mut op_span = node.op_spans[0].clone();
        let mut span_ts = (*op_span.text_state_after).clone();
        span_ts.font_size_pt = 20.0;
        span_ts.horiz_scale_pct = 2.0; // below 5% -> clamped to 0.05
        span_ts.text_rise = 1.5;
        op_span.text_state_after = Arc::new(span_ts);
        op_span.eff_font_size_pt = 0.25; // below 1.0 -> clamped to 1.0
        node.op_spans = Arc::new(vec![op_span]);
        node.page_crop_box = crop;
        node.page_rotate_deg = 0;

        // Single-char token using op_spans[0]: verify 0.05 horiz scale clamp and 1.0 font size clamp.
        let single_tok = OriginalGlyphToken {
            char_index: 0,
            text: GlyphText::from("A"),
            raw_code: b'A' as u32,
            raw_bytes: GlyphBytes::from_slice(b"A"),
            op_span_index: 0,
            tx_before: 0.0,
            tx_advance: 10.0,
            pdf_width_1000: 500.0,
            tj_adjust_1000: 0.0,
            display_only: false,
        };
        let single = OriginalTokenTrm::for_token(&node, &single_tok, 12.0);
        assert!(single.op_span.is_some());
        assert!((single.tok_font_mat.a - 1.0).abs() < 1e-5); // 20.0 * 0.05
        assert!((single.tok_font_mat.d - 20.0).abs() < 1e-5);
        assert!((single.tok_font_mat.f - 1.5).abs() < 1e-5);
        assert!((single.eff_font_size_pt - 1.0).abs() < 1e-5);
        let (s0, e0, b0) = single.part_trm_and_bounds(0, 1, crop, 0);
        assert!((s0.e - single.trm.e).abs() < 1e-5);
        assert!((e0.e - single.trm_end.e).abs() < 1e-5);
        assert!(b0.right > b0.left && b0.bottom > b0.top);

        // Multi-char token with missing op_span index: verify fallback_font_size and linear split.
        let multi_tok = OriginalGlyphToken {
            char_index: 1,
            text: GlyphText::from("fi"),
            raw_code: 0xFB01,
            raw_bytes: GlyphBytes::from_slice(&[0x01]),
            op_span_index: 99,
            tx_before: 10.0,
            tx_advance: 20.0,
            pdf_width_1000: 1000.0,
            tj_adjust_1000: 0.0,
            display_only: false,
        };
        let multi = OriginalTokenTrm::for_token(&node, &multi_tok, 16.0);
        assert!(multi.op_span.is_none());
        assert!((multi.eff_font_size_pt - 16.0).abs() < 1e-5);
        let (ms0, me0, mb0) = multi.part_trm_and_bounds(0, 2, crop, 0);
        let (ms1, me1, mb1) = multi.part_trm_and_bounds(1, 2, crop, 0);
        assert!((me0.e - ms1.e).abs() < 1e-5);
        assert!((ms0.e - multi.trm.e).abs() < 1e-5);
        assert!((me1.e - multi.trm_end.e).abs() < 1e-5);
        assert!(mb0.right <= mb1.left + 1e-3);

        // Rotated pages (90, 180, 270): verify directional progression of part bounds.
        for rot in [90, 180, 270] {
            let (_, _, rb0) = multi.part_trm_and_bounds(0, 2, crop, rot);
            let (_, _, rb1) = multi.part_trm_and_bounds(1, 2, crop, rot);
            match rot {
                90 => assert!(rb0.top < rb1.top, "rot=90 must advance downward"),
                180 => assert!(rb0.right > rb1.right, "rot=180 must advance leftward"),
                270 => assert!(rb0.bottom > rb1.bottom, "rot=270 must advance upward"),
                _ => unreachable!(),
            }
        }
    }
}
