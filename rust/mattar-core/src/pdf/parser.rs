use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::{Arc, OnceLock};

use crate::pdf::color::{
    classify_color_space, cmyk_to_srgb, color_components_to_srgb, ColorSpaceKind,
};
use crate::pdf::cos::{
    is_pdf_delim, is_pdf_ws, ContentOperand, ContentOperandArena, CosValue, Lexer,
    PdfDocumentReader, ResolvedPage, MAX_PAGE_CONTENT_BYTES,
};
use crate::scene::{
    empty_arc_graphic_span_ctms, empty_arc_original_lines, empty_arc_runs, empty_arc_spans,
    empty_arc_string, outline_ops_bbox, pdf_point_to_visual, push_coalesced_run,
    update_runs_in_range, BlendMode, ClipPath, DirtyMask, FormXObjectMeta, GlyphBytes, GlyphText,
    GroupNode, ImageNode, NamedPaintComponents, OriginalGlyphToken, OutlineOp, PageObstacle,
    PageScene, PaintComponents, PaintNumber, PdfMatrix, PdfPaint, PdfRect, SceneNode, ShowOpKind,
    StyledTextRun, TextAlignment, TextFrameNode, TextOpSpan, TextRunGraphics, TextStateSnapshot,
    VectorPathNode, VectorPathSegment,
};
use crate::text::flow::{
    collect_path_obstacles, finalize_page_obstacles_owned,
    reconstruct_columns_and_paragraphs_owned, ParsedChild, PathObstacleStyle,
};
use crate::text::font::{FontAtlas, PdfFontHandle};
use crate::text::std14::decode_winansi_opt;
use crate::{ByteSource, PdfError, PdfResult};

fn unit_square_visual_bounds(m: PdfMatrix, crop: [f32; 4], rotate_deg: i32) -> PdfRect {
    let mut min_x = f32::INFINITY;
    let mut min_y = f32::INFINITY;
    let mut max_x = f32::NEG_INFINITY;
    let mut max_y = f32::NEG_INFINITY;
    for (ux, uy) in [(0.0, 0.0), (1.0, 0.0), (0.0, 1.0), (1.0, 1.0)] {
        let (px, py) = m.transform_point(ux, uy);
        let (vx, vy) = pdf_point_to_visual(px, py, crop, rotate_deg);
        min_x = min_x.min(vx);
        min_y = min_y.min(vy);
        max_x = max_x.max(vx);
        max_y = max_y.max(vy);
    }
    PdfRect {
        left: min_x,
        top: min_y,
        right: max_x.max(min_x + 1.0),
        bottom: max_y.max(min_y + 1.0),
    }
}

#[derive(Debug, Clone)]
struct ParsedHighlightBlock {
    color_argb: u32,
    sub_rects: Vec<PdfRect>,
    ctm_before: PdfMatrix,
    span: (usize, usize),
}

/// Inline-first staging storage for `RawTextFragment::op_spans` so uncoalesced single-operator
/// fragments avoid allocating a 1-element heap `Vec<TextOpSpan>`.
enum StagedOpSpans {
    One(TextOpSpan),
    Many(Vec<TextOpSpan>),
}

impl StagedOpSpans {
    #[inline]
    fn len(&self) -> usize {
        match self {
            Self::One(_) => 1,
            Self::Many(v) => v.len(),
        }
    }

    #[inline]
    fn last(&self) -> Option<&TextOpSpan> {
        match self {
            Self::One(span) => Some(span),
            Self::Many(v) => v.last(),
        }
    }

    #[inline]
    fn last_mut(&mut self) -> Option<&mut TextOpSpan> {
        match self {
            Self::One(span) => Some(span),
            Self::Many(v) => v.last_mut(),
        }
    }

    #[inline]
    fn iter_mut(&mut self) -> std::slice::IterMut<'_, TextOpSpan> {
        match self {
            Self::One(span) => std::slice::from_mut(span).iter_mut(),
            Self::Many(v) => v.iter_mut(),
        }
    }

    #[inline]
    fn push(&mut self, span: TextOpSpan) {
        match self {
            Self::Many(v) => v.push(span),
            Self::One(_) => {
                let prev = std::mem::replace(self, Self::Many(Vec::new()));
                if let Self::One(first) = prev {
                    *self = Self::Many(vec![first, span]);
                }
            }
        }
    }

    #[inline]
    fn into_vec(self) -> Vec<TextOpSpan> {
        match self {
            Self::One(span) => vec![span],
            Self::Many(v) => v,
        }
    }

    #[inline]
    fn into_vec_with_capacity(self, total_cap: usize) -> Vec<TextOpSpan> {
        match self {
            Self::One(span) => {
                let mut v = Vec::with_capacity(total_cap.max(1));
                v.push(span);
                v
            }
            Self::Many(mut v) => {
                if total_cap > v.len() {
                    v.reserve(total_cap - v.len());
                }
                v
            }
        }
    }

    #[inline]
    fn extend_into(self, dst: &mut Vec<TextOpSpan>) {
        match self {
            Self::One(span) => dst.push(span),
            Self::Many(v) => dst.extend(v),
        }
    }
}

/// Lightweight staged raw text operator payload kept un-`Arc`ed and without baseline clones
/// until line clustering and paragraph reconstruction finalize each `TextFrameNode`.
struct RawTextFragment {
    form_instance: Option<u32>,
    node_seq: usize,
    page_index: usize,
    bounds_pt: PdfRect,
    text: String,
    runs: Vec<StyledTextRun>,
    original_tokens: Vec<OriginalGlyphToken>,
    op_spans: StagedOpSpans,
    show_op_span: Option<(usize, usize)>,
    show_op_kind: ShowOpKind,
    prior_text_render_mode: u8,
    text_matrix_before: PdfMatrix,
    text_matrix_after: PdfMatrix,
    line_matrix_after: PdfMatrix,
    text_state_after: Arc<TextStateSnapshot>,
    ctm_before: PdfMatrix,
    stroke_color_argb: u32,
    stroke_width_pt: f32,
    blend_mode: BlendMode,
    clip_paths: Arc<Vec<ClipPath>>,
    clip_bbox: Option<PdfRect>,
    font_key: Arc<str>,
    combined_linear: [f32; 4],
    dir_x: f32,
    dir_y: f32,
    perp: f32,
    end_vx: f32,
    end_vy: f32,
    page_crop_box: [f32; 4],
    page_rotate_deg: i32,
    page_width_pt: f32,
    page_height_pt: f32,
    has_following_direct_show: bool,
    wrap_width_pt: f32,
    mcid: Option<i32>,
    structure_tag: Option<String>,
    struct_block_id: Option<usize>,
}

impl RawTextFragment {
    fn into_staged_text_frame(self, prefix: &str) -> TextFrameNode {
        let bounds = self.bounds_pt;
        TextFrameNode {
            form_instance: self.form_instance,
            id: format!("{prefix}_text_{}", self.node_seq),
            page_index: self.page_index,
            bounds_pt: bounds,
            transform: PdfMatrix::default(),
            original_text: empty_arc_string(),
            style_base_text: empty_arc_string(),
            text: self.text,
            alignment: TextAlignment::Left,
            original_alignment: TextAlignment::Left,
            original_runs: empty_arc_runs(),
            style_base_runs: empty_arc_runs(),
            runs: self.runs,
            original_tokens: Arc::new(self.original_tokens),
            preserved_glyph_positions: None,
            op_spans: Arc::new(self.op_spans.into_vec()),
            show_op_span: self.show_op_span,
            show_op_kind: self.show_op_kind,
            prior_text_render_mode: self.prior_text_render_mode,
            text_matrix_before: self.text_matrix_before,
            text_matrix_after: self.text_matrix_after,
            line_matrix_after: self.line_matrix_after,
            text_state_after: Arc::unwrap_or_clone(self.text_state_after),
            ctm_before: self.ctm_before,
            stroke_color_argb: self.stroke_color_argb,
            stroke_width_pt: self.stroke_width_pt,
            blend_mode: self.blend_mode,
            clip_paths: self.clip_paths,
            page_crop_box: self.page_crop_box,
            page_rotate_deg: self.page_rotate_deg,
            page_width_pt: self.page_width_pt,
            page_height_pt: self.page_height_pt,
            has_following_direct_show: self.has_following_direct_show,
            dirty_mask: DirtyMask::CLEAN,
            original_bounds_pt: bounds,
            wrap_width_pt: self.wrap_width_pt,
            column_bounds_pt: None,
            leading_pt: 0.0,
            original_leading_pt: 0.0,
            leading_dirty: false,
            first_line_indent_pt: 0.0,
            hanging_indent_pt: 0.0,
            alignment_dirty: false,
            width_dirty: false,
            left_offset_pt: 0.0,
            flow_dy_pt: 0.0,
            obstructed_reason: None,
            mcid: self.mcid,
            structure_tag: self.structure_tag,
            struct_block_id: self.struct_block_id,
            highlight_color_argb: None,
            original_highlight_color_argb: None,
            highlight_spans: empty_arc_spans(),
            decoration_spans: empty_arc_spans(),
            graphic_span_ctms: empty_arc_graphic_span_ctms(),
            original_lines: empty_arc_original_lines(),
        }
    }
}

enum ParsedRawChild {
    Text(usize),
    Other(Arc<SceneNode>),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum DecorKind {
    Underline,
    StrikeOut,
}

#[derive(Debug, Clone)]
struct ParsedDecorationBlock {
    kind: DecorKind,
    bounds_pt: PdfRect,
    ctm_before: PdfMatrix,
    span: (usize, usize),
}

#[derive(Debug, Clone)]
struct ThinHorizontalPath {
    bounds_pt: PdfRect,
    stroke_width_pt: f32,
    ctm_before: PdfMatrix,
    span: (usize, usize),
    vector_node_id: Option<String>,
}

#[derive(Debug, Clone)]
enum ActiveMattarBdc {
    Highlight {
        stack_depth: usize,
        color_argb: u32,
        start_offset: usize,
        ctm_before: PdfMatrix,
        bounds: Option<PdfRect>,
        sub_rects: Vec<PdfRect>,
    },
    Decoration {
        stack_depth: usize,
        kind: DecorKind,
        start_offset: usize,
        ctm_before: PdfMatrix,
        bounds: Option<PdfRect>,
    },
}

#[derive(Debug, Clone, Copy)]
struct VerticalDivider {
    x_vis: f32,
    top_vis: f32,
    bottom_vis: f32,
}

#[derive(Debug, Clone)]
struct ExtGStateEntry {
    fill_alpha: Option<f32>,
    stroke_alpha: Option<f32>,
    blend_mode: Option<BlendMode>,
    line_width: Option<f32>,
}

#[derive(Debug, Clone)]
struct GraphicsState {
    ctm: PdfMatrix,
    fill_rgb: [f32; 3],
    fill_alpha: f32,
    fill_color_argb: u32,
    fill_cs: ColorSpaceKind,
    fill_cs_name: Arc<str>,
    fill_paint: Option<Arc<PdfPaint>>,
    fill_requires_source_paint: bool,
    stroke_rgb: [f32; 3],
    stroke_alpha: f32,
    stroke_color_argb: u32,
    stroke_cs: ColorSpaceKind,
    stroke_cs_name: Arc<str>,
    stroke_paint: Option<Arc<PdfPaint>>,
    stroke_requires_source_paint: bool,
    line_width: f32,
    blend_mode: BlendMode,
    clip_paths: Arc<Vec<ClipPath>>,
    clip_bbox: Option<PdfRect>,
    font_key: Arc<str>,
    font_handle: Option<Arc<PdfFontHandle>>,
    font_size_pt: f32,
    char_spacing: f32,
    word_spacing: f32,
    horiz_scale_pct: f32,
    leading: f32,
    text_render_mode: u8,
    text_rise: f32,
    text_state_snapshot: Option<Arc<TextStateSnapshot>>,
}

impl Default for GraphicsState {
    fn default() -> Self {
        let default_argb = rgba_to_argb(0.0, 0.0, 0.0, 1.0);
        Self {
            ctm: PdfMatrix::default(),
            fill_rgb: [0.0, 0.0, 0.0],
            fill_alpha: 1.0,
            fill_color_argb: default_argb,
            fill_cs: ColorSpaceKind::DeviceGray,
            fill_cs_name: device_gray_cs_name(),
            fill_paint: Some(Arc::new(PdfPaint::DeviceGray {
                is_stroke: false,
                gray: PaintNumber::Int(0),
            })),
            fill_requires_source_paint: false,
            stroke_rgb: [0.0, 0.0, 0.0],
            stroke_alpha: 1.0,
            stroke_color_argb: default_argb,
            stroke_cs: ColorSpaceKind::DeviceGray,
            stroke_cs_name: device_gray_cs_name(),
            stroke_paint: Some(Arc::new(PdfPaint::DeviceGray {
                is_stroke: true,
                gray: PaintNumber::Int(0),
            })),
            stroke_requires_source_paint: false,
            line_width: 1.0,
            blend_mode: BlendMode::Normal,
            clip_paths: Arc::new(Vec::new()),
            clip_bbox: None,
            font_key: Arc::from("F1"),
            font_handle: None,
            font_size_pt: 12.0,
            char_spacing: 0.0,
            word_spacing: 0.0,
            horiz_scale_pct: 100.0,
            leading: 14.0,
            text_render_mode: 0,
            text_rise: 0.0,
            text_state_snapshot: None,
        }
    }
}

impl GraphicsState {
    fn push_clip_path(&mut self, ops: Vec<OutlineOp>, even_odd: bool) {
        if let Some(r) = outline_ops_bbox(&ops) {
            self.clip_bbox = Some(match self.clip_bbox {
                None => r,
                Some(prev) => PdfRect {
                    left: prev.left.max(r.left),
                    top: prev.top.max(r.top),
                    right: prev.right.min(r.right),
                    bottom: prev.bottom.min(r.bottom),
                },
            });
        }
        Arc::make_mut(&mut self.clip_paths).push(ClipPath { ops, even_odd });
    }

    #[inline]
    fn fill_color_argb(&self) -> u32 {
        self.fill_color_argb
    }

    #[inline]
    fn stroke_color_argb(&self) -> u32 {
        self.stroke_color_argb
    }

    #[inline]
    fn refresh_fill_color_argb(&mut self) {
        self.fill_color_argb = rgba_to_argb(
            self.fill_rgb[0],
            self.fill_rgb[1],
            self.fill_rgb[2],
            self.fill_alpha,
        );
    }

    #[inline]
    fn refresh_stroke_color_argb(&mut self) {
        self.stroke_color_argb = rgba_to_argb(
            self.stroke_rgb[0],
            self.stroke_rgb[1],
            self.stroke_rgb[2],
            self.stroke_alpha,
        );
    }

    #[inline]
    fn invalidate_text_state(&mut self) {
        self.text_state_snapshot = None;
    }

    fn snapshot_text_state_arc(&mut self) -> Arc<TextStateSnapshot> {
        if let Some(cached) = self.text_state_snapshot.as_ref() {
            return Arc::clone(cached);
        }
        let arc = Arc::new(TextStateSnapshot {
            font_key: Arc::clone(&self.font_key),
            font_size_pt: self.font_size_pt,
            char_spacing: self.char_spacing,
            word_spacing: self.word_spacing,
            horiz_scale_pct: self.horiz_scale_pct,
            leading: self.leading,
            text_render_mode: self.text_render_mode,
            text_rise: self.text_rise,
        });
        self.text_state_snapshot = Some(Arc::clone(&arc));
        arc
    }
}

/// Operator-level content-stream interpreter converting ISO 32000-2 page operators
/// into a retained, Z-ordered `PageScene` tree while capturing exact `(operands_start..operator_end)`
/// show-operator spans, exact untouched `OriginalGlyphToken`s, and full graphics state
/// (`Tm`, `Tlm`, `Tr`, `Ts`, `TL`, `Tc`, `Tw`, `Tz`, `cm`, `rg`/`RG`/`g`/`G`/`k`/`K`/`scn`/`SCN`,
/// `w`, `ExtGState` `ca`/`CA`/`BM`, and active `W`/`W*` clipping paths).
type FormXObjectResult = (GroupNode, Vec<PageObstacle>, HashMap<u32, Vec<String>>);

const MAX_GSTACK_DEPTH: usize = 512;
const MAX_MCID_DEPTH: usize = 512;
const MAX_OPERANDS: usize = 4096;

pub struct PageSceneParser;

impl PageSceneParser {
    pub(crate) fn parse_page_with_source_and_content(
        reader: &Arc<PdfDocumentReader>,
        source: &Arc<dyn ByteSource>,
        page: &ResolvedPage,
        raw_content: &[u8],
        font_atlas: &mut FontAtlas,
    ) -> PdfResult<PageScene> {
        let mut remaining_content_bytes = MAX_PAGE_CONTENT_BYTES;
        Self::parse_stream(
            reader.as_ref(),
            source.as_slice(),
            Some((reader, source)),
            Some(raw_content),
            page,
            font_atlas,
            GraphicsState::default(),
            None,
            &format!("p{}", page.page_index),
            &mut Vec::new(),
            &mut 0,
            &mut remaining_content_bytes,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn parse_stream(
        reader: &PdfDocumentReader,
        pdf: &[u8],
        lazy_source: Option<(&Arc<PdfDocumentReader>, &Arc<dyn ByteSource>)>,
        predecoded_stream: Option<&[u8]>,
        page: &ResolvedPage,
        font_atlas: &mut FontAtlas,
        initial: GraphicsState,
        instance: Option<u32>,
        prefix: &str,
        ancestors: &mut Vec<u32>,
        count: &mut u32,
        remaining_content_bytes: &mut usize,
    ) -> PdfResult<PageScene> {
        let pdf_slice = reader.pdf_slice(pdf);
        let raw_fonts = load_page_fonts(reader, pdf_slice, lazy_source, page, font_atlas, instance);
        let mut page_font_keys: Vec<String> = raw_fonts.values().cloned().collect();
        page_font_keys.sort();
        type LazyPageFontEntry = (Arc<str>, Option<Option<Arc<PdfFontHandle>>>);
        let mut fonts: HashMap<String, LazyPageFontEntry> = raw_fonts
            .into_iter()
            .map(|(k, v)| (k, (Arc::from(v), None)))
            .collect();
        let mut form_font_keys: HashMap<u32, Vec<String>> = HashMap::new();
        let ext_gstates = load_page_ext_gstates(reader, pdf_slice, page);
        let color_spaces = load_page_color_spaces(reader, pdf_slice, page);
        let mut initial = initial;
        if initial.font_handle.is_none() {
            initial.font_handle = font_atlas.get_arc(&initial.font_key);
        }
        if instance.is_some() {
            guard_inherited_paint(
                &mut initial.fill_paint,
                &mut initial.fill_requires_source_paint,
                &color_spaces,
            );
            guard_inherited_paint(
                &mut initial.stroke_paint,
                &mut initial.stroke_requires_source_paint,
                &color_spaces,
            );
        }
        let mut mcid_struct_map: Option<Option<&HashMap<i32, crate::pdf::cos::McidStructHint>>> =
            None;
        let page_properties: HashMap<String, CosValue> = page
            .resources
            .get("Properties")
            .and_then(|v| reader.resolve(pdf_slice, v))
            .and_then(|v| v.into_dict())
            .map(|d| d.into_iter().collect())
            .unwrap_or_default();
        let owned_stream_bytes;
        let stream_bytes: &[u8] = if let Some(bytes) = predecoded_stream {
            *remaining_content_bytes =
                remaining_content_bytes
                    .checked_sub(bytes.len())
                    .ok_or_else(|| {
                        PdfError::InvalidPdf(format!(
                            "Page content stream exceeds cumulative {MAX_PAGE_CONTENT_BYTES} byte limit"
                        ))
                    })?;
            bytes
        } else {
            owned_stream_bytes = reader.read_page_content_bytes_with_budget(
                pdf_slice,
                page,
                *remaining_content_bytes,
            )?;
            *remaining_content_bytes = remaining_content_bytes
                .checked_sub(owned_stream_bytes.len())
                .ok_or_else(|| {
                    PdfError::InvalidPdf(format!(
                        "Page content stream exceeds cumulative {MAX_PAGE_CONTENT_BYTES} byte limit"
                    ))
                })?;
            &owned_stream_bytes
        };

        let crop = page.crop_box;
        let rotate_deg = page.rotate_deg.rem_euclid(360);
        let raw_w = (crop[2] - crop[0]).abs().max(1.0);
        let raw_h = (crop[3] - crop[1]).abs().max(1.0);
        let (width_pt, height_pt) = if rotate_deg == 90 || rotate_deg == 270 {
            (raw_h, raw_w)
        } else {
            (raw_w, raw_h)
        };

        let xobjects = page
            .resources
            .get("XObject")
            .and_then(|v| reader.resolve(pdf_slice, v));
        let mut gstack = vec![initial];
        let mut text_matrix = PdfMatrix::default();
        let mut line_matrix = PdfMatrix::default();
        let mut in_text = false;
        let mut cur_bt_start: Option<usize> = None;
        let mut cur_bt_child_indices: Vec<usize> = Vec::new();
        let mut prev_text_idx_in_bt: Option<usize> = None;
        let mut active_bt_text_idx: Option<usize> = None;

        // Current path construction buffer for capturing active `W` / `W*` clipping paths,
        // vertical table/column divider rules, and native `VectorPathNode`s.
        let mut cur_path_ops: Vec<OutlineOp> = Vec::new();
        let mut cur_path_start: Option<usize> = None;
        let mut cur_path_ctm_before: Option<PdfMatrix> = None;
        let mut cur_pt_pdf: (f32, f32) = (0.0, 0.0);
        let mut pending_clip: Option<bool> = None;
        let mut vertical_dividers: Vec<VerticalDivider> = Vec::new();
        let mut raw_obstacles: Vec<PageObstacle> = Vec::new();
        let mut mcid_stack: Vec<(String, Option<i32>)> = Vec::new();
        let mut active_mattar_bdcs: Vec<ActiveMattarBdc> = Vec::new();
        let mut parsed_highlights: Vec<ParsedHighlightBlock> = Vec::new();
        let mut parsed_decorations: Vec<ParsedDecorationBlock> = Vec::new();
        let mut thin_horiz_paths: Vec<ThinHorizontalPath> = Vec::new();

        let mut operands = ContentOperandArena::new();
        let mut operands_start: Option<usize> = None;
        let mut children: Vec<ParsedRawChild> = Vec::new();
        let mut raw_text_fragments: Vec<RawTextFragment> = Vec::new();
        let mut decode_text_buf = String::new();
        let mut decode_tokens_buf: Vec<OriginalGlyphToken> = Vec::new();
        let mut node_seq = 0usize;

        let mut lex = Lexer::new(stream_bytes, 0);
        while lex.pos < stream_bytes.len() {
            lex.skip_ws_and_comments();
            if lex.pos >= stream_bytes.len() {
                break;
            }
            let token_start = lex.pos;
            let b = stream_bytes[lex.pos];

            // Detect PDF operator vs operand
            if b.is_ascii_alphabetic() || matches!(b, b'\'' | b'"' | b'*') {
                let op = read_operator(stream_bytes, &mut lex.pos);
                let op_start = operands_start.take().unwrap_or(token_start);
                let op_end = lex.pos;

                // Inline image: BI <dict entries> ID <raw bytes> EI
                if op == b"BI" {
                    cur_path_ops.clear();
                    cur_path_start = None;
                    cur_path_ctm_before = None;
                    pending_clip = None;
                    skip_inline_image(stream_bytes, &mut lex.pos);
                    let inline_end = lex.pos;
                    let state = gstack.last().expect("graphics state stack non-empty");
                    let m = state.ctm;
                    let bounds_pt = unit_square_visual_bounds(m, crop, rotate_deg);
                    node_seq += 1;
                    children.push(ParsedRawChild::Other(Arc::new(SceneNode::Image(
                        ImageNode {
                            form_instance: instance,
                            id: format!("{prefix}_img_{node_seq}"),
                            page_index: page.page_index,
                            bounds_pt,
                            original_bounds_pt: bounds_pt,
                            ctm_before: m,
                            transform: PdfMatrix::default(),
                            xobject_name: String::new(),
                            raw_slice: Some((token_start, inline_end)),
                            pending_redactions: Vec::new(),
                            dirty_mask: DirtyMask::CLEAN,
                        },
                    ))));
                    operands.clear();
                    continue;
                }

                if op == b"q" {
                    cur_path_ops.clear();
                    cur_path_start = None;
                    cur_path_ctm_before = None;
                    pending_clip = None;
                    if gstack.len() >= MAX_GSTACK_DEPTH {
                        return Err(PdfError::InvalidPdf(format!(
                            "PDF graphics state stack exceeded maximum depth ({MAX_GSTACK_DEPTH})"
                        )));
                    }
                    let cloned = gstack
                        .last()
                        .expect("graphics state stack non-empty")
                        .clone();
                    gstack.push(cloned);
                    operands.clear();
                    continue;
                } else if op == b"Q" {
                    cur_path_ops.clear();
                    cur_path_start = None;
                    cur_path_ctm_before = None;
                    pending_clip = None;
                    if gstack.len() > 1 {
                        gstack.pop();
                    }
                    operands.clear();
                    continue;
                }

                let state = gstack.last_mut().expect("graphics state stack non-empty");
                let in_decor_bdc = !active_mattar_bdcs.is_empty();

                match op {
                    b"cm" if operands.len() >= 6 => {
                        cur_path_ops.clear();
                        cur_path_start = None;
                        cur_path_ctm_before = None;
                        pending_clip = None;
                        let m = PdfMatrix {
                            a: operands[operands.len() - 6].as_f32().unwrap_or(1.0),
                            b: operands[operands.len() - 5].as_f32().unwrap_or(0.0),
                            c: operands[operands.len() - 4].as_f32().unwrap_or(0.0),
                            d: operands[operands.len() - 3].as_f32().unwrap_or(1.0),
                            e: operands[operands.len() - 2].as_f32().unwrap_or(0.0),
                            f: operands[operands.len() - 1].as_f32().unwrap_or(0.0),
                        };
                        state.ctm = m.concat(state.ctm);
                    }
                    b"w" if !operands.is_empty() => {
                        state.line_width = operands[operands.len() - 1]
                            .as_f32()
                            .unwrap_or(1.0)
                            .max(0.0);
                    }
                    b"gs" if !operands.is_empty() => {
                        if let Some(gs_name) = operands.as_name(operands[operands.len() - 1]) {
                            if let Some(entry) = ext_gstates.get(gs_name) {
                                if let Some(ca) = entry.fill_alpha {
                                    state.fill_alpha = ca.clamp(0.0, 1.0);
                                    state.refresh_fill_color_argb();
                                }
                                if let Some(ca_s) = entry.stroke_alpha {
                                    state.stroke_alpha = ca_s.clamp(0.0, 1.0);
                                    state.refresh_stroke_color_argb();
                                }
                                if let Some(bm) = entry.blend_mode {
                                    state.blend_mode = bm;
                                }
                                if let Some(lw) = entry.line_width {
                                    state.line_width = lw.max(0.0);
                                }
                            }
                        }
                    }
                    b"cs" if !operands.is_empty() => {
                        set_named_cs(
                            &mut state.fill_rgb,
                            &mut state.fill_cs,
                            &mut state.fill_cs_name,
                            &mut state.fill_paint,
                            &mut state.fill_requires_source_paint,
                            &operands,
                            &color_spaces,
                        );
                        state.refresh_fill_color_argb();
                    }
                    b"CS" if !operands.is_empty() => {
                        set_named_cs(
                            &mut state.stroke_rgb,
                            &mut state.stroke_cs,
                            &mut state.stroke_cs_name,
                            &mut state.stroke_paint,
                            &mut state.stroke_requires_source_paint,
                            &operands,
                            &color_spaces,
                        );
                        state.refresh_stroke_color_argb();
                    }
                    b"rg" if operands.len() >= 3 => {
                        set_device_rgb_paint(
                            &mut state.fill_rgb,
                            &mut state.fill_cs,
                            &mut state.fill_cs_name,
                            &mut state.fill_paint,
                            &mut state.fill_requires_source_paint,
                            &operands,
                            false,
                        );
                        state.refresh_fill_color_argb();
                    }
                    b"RG" if operands.len() >= 3 => {
                        set_device_rgb_paint(
                            &mut state.stroke_rgb,
                            &mut state.stroke_cs,
                            &mut state.stroke_cs_name,
                            &mut state.stroke_paint,
                            &mut state.stroke_requires_source_paint,
                            &operands,
                            true,
                        );
                        state.refresh_stroke_color_argb();
                    }
                    b"g" if !operands.is_empty() => {
                        set_device_gray_paint(
                            &mut state.fill_rgb,
                            &mut state.fill_cs,
                            &mut state.fill_cs_name,
                            &mut state.fill_paint,
                            &mut state.fill_requires_source_paint,
                            &operands,
                            false,
                        );
                        state.refresh_fill_color_argb();
                    }
                    b"G" if !operands.is_empty() => {
                        set_device_gray_paint(
                            &mut state.stroke_rgb,
                            &mut state.stroke_cs,
                            &mut state.stroke_cs_name,
                            &mut state.stroke_paint,
                            &mut state.stroke_requires_source_paint,
                            &operands,
                            true,
                        );
                        state.refresh_stroke_color_argb();
                    }
                    b"k" if operands.len() >= 4 => {
                        set_device_cmyk_paint(
                            &mut state.fill_rgb,
                            &mut state.fill_cs,
                            &mut state.fill_cs_name,
                            &mut state.fill_paint,
                            &mut state.fill_requires_source_paint,
                            &operands,
                            false,
                        );
                        state.refresh_fill_color_argb();
                    }
                    b"K" if operands.len() >= 4 => {
                        set_device_cmyk_paint(
                            &mut state.stroke_rgb,
                            &mut state.stroke_cs,
                            &mut state.stroke_cs_name,
                            &mut state.stroke_paint,
                            &mut state.stroke_requires_source_paint,
                            &operands,
                            true,
                        );
                        state.refresh_stroke_color_argb();
                    }
                    b"sc" | b"scn" => {
                        set_sc_paint(
                            &mut state.fill_rgb,
                            &state.fill_cs,
                            &state.fill_cs_name,
                            &mut state.fill_paint,
                            &mut state.fill_requires_source_paint,
                            &operands,
                            false,
                            op == b"scn",
                        );
                        state.refresh_fill_color_argb();
                    }
                    b"SC" | b"SCN" => {
                        set_sc_paint(
                            &mut state.stroke_rgb,
                            &state.stroke_cs,
                            &state.stroke_cs_name,
                            &mut state.stroke_paint,
                            &mut state.stroke_requires_source_paint,
                            &operands,
                            true,
                            op == b"SCN",
                        );
                        state.refresh_stroke_color_argb();
                    }
                    // Path construction operators (tracked for active `W` / `W*` clipping paths & VectorPathNodes)
                    b"m" if operands.len() >= 2 => {
                        if cur_path_start.is_none() {
                            cur_path_start = Some(op_start);
                            cur_path_ctm_before = Some(state.ctm);
                        }
                        let x = operands[operands.len() - 2].as_f32().unwrap_or(0.0);
                        let y = operands[operands.len() - 1].as_f32().unwrap_or(0.0);
                        cur_pt_pdf = (x, y);
                        let (px, py) = state.ctm.transform_point(x, y);
                        let (vx, vy) = pdf_point_to_visual(px, py, crop, rotate_deg);
                        cur_path_ops.push(OutlineOp::MoveTo(vx, vy));
                    }
                    b"l" if operands.len() >= 2 => {
                        if cur_path_start.is_none() {
                            cur_path_start = Some(op_start);
                            cur_path_ctm_before = Some(state.ctm);
                        }
                        let x = operands[operands.len() - 2].as_f32().unwrap_or(0.0);
                        let y = operands[operands.len() - 1].as_f32().unwrap_or(0.0);
                        cur_pt_pdf = (x, y);
                        let (px, py) = state.ctm.transform_point(x, y);
                        let (vx, vy) = pdf_point_to_visual(px, py, crop, rotate_deg);
                        cur_path_ops.push(OutlineOp::LineTo(vx, vy));
                    }
                    b"c" if operands.len() >= 6 => {
                        if cur_path_start.is_none() {
                            cur_path_start = Some(op_start);
                            cur_path_ctm_before = Some(state.ctm);
                        }
                        let x1 = operands[operands.len() - 6].as_f32().unwrap_or(0.0);
                        let y1 = operands[operands.len() - 5].as_f32().unwrap_or(0.0);
                        let x2 = operands[operands.len() - 4].as_f32().unwrap_or(0.0);
                        let y2 = operands[operands.len() - 3].as_f32().unwrap_or(0.0);
                        let x3 = operands[operands.len() - 2].as_f32().unwrap_or(0.0);
                        let y3 = operands[operands.len() - 1].as_f32().unwrap_or(0.0);
                        cur_pt_pdf = (x3, y3);
                        let (p1x, p1y) = state.ctm.transform_point(x1, y1);
                        let (p2x, p2y) = state.ctm.transform_point(x2, y2);
                        let (p3x, p3y) = state.ctm.transform_point(x3, y3);
                        let (v1x, v1y) = pdf_point_to_visual(p1x, p1y, crop, rotate_deg);
                        let (v2x, v2y) = pdf_point_to_visual(p2x, p2y, crop, rotate_deg);
                        let (v3x, v3y) = pdf_point_to_visual(p3x, p3y, crop, rotate_deg);
                        cur_path_ops.push(OutlineOp::CubicTo(v1x, v1y, v2x, v2y, v3x, v3y));
                    }
                    b"v" if operands.len() >= 4 => {
                        if cur_path_start.is_none() {
                            cur_path_start = Some(op_start);
                            cur_path_ctm_before = Some(state.ctm);
                        }
                        let (x1, y1) = cur_pt_pdf;
                        let x2 = operands[operands.len() - 4].as_f32().unwrap_or(0.0);
                        let y2 = operands[operands.len() - 3].as_f32().unwrap_or(0.0);
                        let x3 = operands[operands.len() - 2].as_f32().unwrap_or(0.0);
                        let y3 = operands[operands.len() - 1].as_f32().unwrap_or(0.0);
                        cur_pt_pdf = (x3, y3);
                        let (p1x, p1y) = state.ctm.transform_point(x1, y1);
                        let (p2x, p2y) = state.ctm.transform_point(x2, y2);
                        let (p3x, p3y) = state.ctm.transform_point(x3, y3);
                        let (v1x, v1y) = pdf_point_to_visual(p1x, p1y, crop, rotate_deg);
                        let (v2x, v2y) = pdf_point_to_visual(p2x, p2y, crop, rotate_deg);
                        let (v3x, v3y) = pdf_point_to_visual(p3x, p3y, crop, rotate_deg);
                        cur_path_ops.push(OutlineOp::CubicTo(v1x, v1y, v2x, v2y, v3x, v3y));
                    }
                    b"y" if operands.len() >= 4 => {
                        if cur_path_start.is_none() {
                            cur_path_start = Some(op_start);
                            cur_path_ctm_before = Some(state.ctm);
                        }
                        let x1 = operands[operands.len() - 4].as_f32().unwrap_or(0.0);
                        let y1 = operands[operands.len() - 3].as_f32().unwrap_or(0.0);
                        let x3 = operands[operands.len() - 2].as_f32().unwrap_or(0.0);
                        let y3 = operands[operands.len() - 1].as_f32().unwrap_or(0.0);
                        cur_pt_pdf = (x3, y3);
                        let (p1x, p1y) = state.ctm.transform_point(x1, y1);
                        let (p3x, p3y) = state.ctm.transform_point(x3, y3);
                        let (v1x, v1y) = pdf_point_to_visual(p1x, p1y, crop, rotate_deg);
                        let (v3x, v3y) = pdf_point_to_visual(p3x, p3y, crop, rotate_deg);
                        cur_path_ops.push(OutlineOp::CubicTo(v1x, v1y, v3x, v3y, v3x, v3y));
                    }
                    b"re" if operands.len() >= 4 => {
                        if cur_path_start.is_none() {
                            cur_path_start = Some(op_start);
                            cur_path_ctm_before = Some(state.ctm);
                        }
                        let x = operands[operands.len() - 4].as_f32().unwrap_or(0.0);
                        let y = operands[operands.len() - 3].as_f32().unwrap_or(0.0);
                        let w = operands[operands.len() - 2].as_f32().unwrap_or(0.0);
                        let h = operands[operands.len() - 1].as_f32().unwrap_or(0.0);
                        cur_pt_pdf = (x, y);
                        let corners = [(x, y), (x + w, y), (x + w, y + h), (x, y + h)];
                        for (ci, &(cx, cy)) in corners.iter().enumerate() {
                            let (px, py) = state.ctm.transform_point(cx, cy);
                            let (vx, vy) = pdf_point_to_visual(px, py, crop, rotate_deg);
                            if ci == 0 {
                                cur_path_ops.push(OutlineOp::MoveTo(vx, vy));
                            } else {
                                cur_path_ops.push(OutlineOp::LineTo(vx, vy));
                            }
                        }
                        cur_path_ops.push(OutlineOp::Close);
                    }
                    b"h" => {
                        if cur_path_start.is_none() {
                            cur_path_start = Some(op_start);
                            cur_path_ctm_before = Some(state.ctm);
                        }
                        cur_path_ops.push(OutlineOp::Close);
                    }
                    b"W" => {
                        pending_clip = Some(false);
                    }
                    b"W*" => {
                        pending_clip = Some(true);
                    }
                    b"n" | b"f" | b"F" | b"f*" | b"S" | b"s" | b"B" | b"B*" | b"b" | b"b*" => {
                        let path_start = cur_path_start.take().unwrap_or(op_start);
                        let path_ctm_before = cur_path_ctm_before.take().unwrap_or(state.ctm);
                        let is_stroke = matches!(op, b"S" | b"s" | b"B" | b"B*" | b"b" | b"b*");
                        let is_fill =
                            matches!(op, b"f" | b"F" | b"f*" | b"B" | b"B*" | b"b" | b"b*");
                        let is_even_odd = matches!(op, b"f*" | b"B*" | b"b*");

                        if in_decor_bdc {
                            if (is_stroke || is_fill) && !cur_path_ops.is_empty() {
                                if let Some(rect) = outline_ops_bbox(&cur_path_ops) {
                                    let sub = outline_ops_subpath_bboxes(&cur_path_ops);
                                    if let Some(top) = active_mattar_bdcs.last_mut() {
                                        let b = match top {
                                            ActiveMattarBdc::Highlight {
                                                bounds,
                                                sub_rects,
                                                ..
                                            } => {
                                                if sub.is_empty() {
                                                    sub_rects.push(rect);
                                                } else {
                                                    sub_rects.extend(sub);
                                                }
                                                bounds
                                            }
                                            ActiveMattarBdc::Decoration { bounds, .. } => bounds,
                                        };
                                        *b = Some(match *b {
                                            None => rect,
                                            Some(prev) => PdfRect {
                                                left: prev.left.min(rect.left),
                                                top: prev.top.min(rect.top),
                                                right: prev.right.max(rect.right),
                                                bottom: prev.bottom.max(rect.bottom),
                                            },
                                        });
                                    }
                                }
                            }
                            if let Some(even_odd) = pending_clip.take() {
                                if !cur_path_ops.is_empty() {
                                    state.push_clip_path(
                                        std::mem::take(&mut cur_path_ops),
                                        even_odd,
                                    );
                                }
                            } else {
                                cur_path_ops.clear();
                            }
                        } else {
                            if (is_stroke || is_fill) && !cur_path_ops.is_empty() {
                                collect_vertical_dividers(
                                    &cur_path_ops,
                                    is_stroke,
                                    is_fill,
                                    &mut vertical_dividers,
                                );
                                let fill_argb = state.fill_color_argb();
                                let stroke_argb = state.stroke_color_argb();
                                let ctm_scale_x =
                                    hypot_fast(path_ctm_before.a, path_ctm_before.b).max(1e-4);
                                let ctm_scale_y =
                                    hypot_fast(path_ctm_before.c, path_ctm_before.d).max(1e-4);
                                let (vis_scale_x, vis_scale_y) =
                                    if rotate_deg == 90 || rotate_deg == 270 {
                                        (ctm_scale_y, ctm_scale_x)
                                    } else {
                                        (ctm_scale_x, ctm_scale_y)
                                    };
                                let stroke_width_pt = if is_stroke {
                                    (state.line_width * ctm_scale_x).max(0.0)
                                } else {
                                    0.0
                                };
                                let stroke_width_x_pt = if is_stroke {
                                    (state.line_width * vis_scale_x).max(0.0)
                                } else {
                                    0.0
                                };
                                let stroke_width_y_pt = if is_stroke {
                                    (state.line_width * vis_scale_y).max(0.0)
                                } else {
                                    0.0
                                };
                                collect_path_obstacles(
                                    &cur_path_ops,
                                    PathObstacleStyle {
                                        is_stroke,
                                        is_fill,
                                        fill_argb,
                                        stroke_argb,
                                        stroke_width_x_pt,
                                        stroke_width_y_pt,
                                    },
                                    (width_pt, height_pt),
                                    &mut raw_obstacles,
                                );

                                if pending_clip.is_none() {
                                    if let Some(raw_rect) = outline_ops_bbox(&cur_path_ops) {
                                        let w = raw_rect.width();
                                        let h = raw_rect.height();
                                        let fill_opt = if is_fill { Some(fill_argb) } else { None };
                                        let stroke_opt =
                                            if is_stroke { Some(stroke_argb) } else { None };
                                        let has_visible_alpha = fill_opt
                                            .map(|c| (c >> 24) > 0)
                                            .unwrap_or(false)
                                            || stroke_opt.map(|c| (c >> 24) > 0).unwrap_or(false);
                                        let is_point = w < 0.5 && h < 0.5;
                                        let is_zero_area_fill = !is_stroke && (w < 0.5 || h < 0.5);
                                        let is_full_bg = !is_stroke
                                            && w >= width_pt * 0.90
                                            && h >= height_pt * 0.90;
                                        let is_hairline = !is_fill && stroke_width_pt <= 0.35;
                                        if raw_rect.left.is_finite()
                                            && raw_rect.top.is_finite()
                                            && raw_rect.right.is_finite()
                                            && raw_rect.bottom.is_finite()
                                            && !is_point
                                            && !is_zero_area_fill
                                            && !is_full_bg
                                            && has_visible_alpha
                                        {
                                            if is_hairline {
                                                if w >= 4.0 && h <= 8.0 && stroke_width_pt <= 8.0 {
                                                    thin_horiz_paths.push(ThinHorizontalPath {
                                                        bounds_pt: raw_rect,
                                                        stroke_width_pt,
                                                        ctm_before: path_ctm_before,
                                                        span: (path_start, op_end),
                                                        vector_node_id: None,
                                                    });
                                                }
                                            } else {
                                                if matches!(op, b"s" | b"b" | b"b*")
                                                    && cur_path_ops.last()
                                                        != Some(&OutlineOp::Close)
                                                {
                                                    cur_path_ops.push(OutlineOp::Close);
                                                }
                                                // Expose the raw path geometry bounds (not the
                                                // stroke-expanded paint bounds) so callers get exact
                                                // selectable dimensions; hit-testing adds its own
                                                // tolerance for stroke thickness.
                                                let bounds_pt = raw_rect;
                                                let segments =
                                                    outline_ops_to_vector_segments(&cur_path_ops);
                                                node_seq += 1;
                                                let vp_id = format!("{prefix}_vec_{node_seq}");
                                                if w >= 4.0 && h <= 8.0 && stroke_width_pt <= 8.0 {
                                                    thin_horiz_paths.push(ThinHorizontalPath {
                                                        bounds_pt: raw_rect,
                                                        stroke_width_pt,
                                                        ctm_before: path_ctm_before,
                                                        span: (path_start, op_end),
                                                        vector_node_id: Some(vp_id.clone()),
                                                    });
                                                }
                                                children.push(ParsedRawChild::Other(Arc::new(
                                                    SceneNode::VectorPath(VectorPathNode {
                                                        id: vp_id,
                                                        form_instance: instance,
                                                        bounds_pt,
                                                        transform: PdfMatrix::default(),
                                                        segments,
                                                        fill_color_argb: fill_opt,
                                                        stroke_color_argb: stroke_opt,
                                                        stroke_width_pt,
                                                        ctm_before: path_ctm_before,
                                                        even_odd: is_even_odd,
                                                        raw_slice: Some((path_start, op_end)),
                                                        dirty_mask: DirtyMask::CLEAN,
                                                    }),
                                                )));
                                            }
                                        }
                                    }
                                }
                            }
                            if let Some(even_odd) = pending_clip.take() {
                                if !cur_path_ops.is_empty() {
                                    state.push_clip_path(
                                        std::mem::take(&mut cur_path_ops),
                                        even_odd,
                                    );
                                }
                            } else {
                                cur_path_ops.clear();
                            }
                        }
                    }
                    b"BT" => {
                        cur_path_ops.clear();
                        cur_path_start = None;
                        cur_path_ctm_before = None;
                        pending_clip = None;
                        in_text = true;
                        cur_bt_start = Some(op_start);
                        cur_bt_child_indices.clear();
                        text_matrix = PdfMatrix::default();
                        line_matrix = PdfMatrix::default();
                        prev_text_idx_in_bt = None;
                        active_bt_text_idx = None;
                    }
                    b"ET" => {
                        in_text = false;
                        prev_text_idx_in_bt = None;
                        active_bt_text_idx = None;
                        if let Some(bt_start) = cur_bt_start.take() {
                            let bt_span = Some((bt_start, op_end));
                            for idx in cur_bt_child_indices.drain(..) {
                                if let Some(&ParsedRawChild::Text(frag_idx)) = children.get(idx) {
                                    for op_span in raw_text_fragments[frag_idx].op_spans.iter_mut()
                                    {
                                        op_span.bt_span = bt_span;
                                    }
                                }
                            }
                        } else {
                            cur_bt_child_indices.clear();
                        }
                    }
                    b"Tf" if operands.len() >= 2 => {
                        if let Some(name) = operands.as_name(operands[operands.len() - 2]) {
                            if let Some((font_key, cached_handle)) = fonts.get_mut(name) {
                                state.font_key = Arc::clone(font_key);
                                state.font_handle = cached_handle
                                    .get_or_insert_with(|| font_atlas.get_arc(font_key))
                                    .clone();
                            } else {
                                state.font_key = Arc::from(name);
                                state.font_handle = font_atlas.get_arc(name);
                            }
                        }
                        if let Some(sz) = operands[operands.len() - 1].as_f32() {
                            state.font_size_pt = sz.abs().max(1e-4);
                        }
                        state.invalidate_text_state();
                    }
                    b"TL" if !operands.is_empty() => {
                        state.leading = operands[operands.len() - 1]
                            .as_f32()
                            .unwrap_or(state.leading);
                        state.invalidate_text_state();
                    }
                    b"Tc" if !operands.is_empty() => {
                        state.char_spacing = operands[operands.len() - 1].as_f32().unwrap_or(0.0);
                        state.invalidate_text_state();
                    }
                    b"Tw" if !operands.is_empty() => {
                        state.word_spacing = operands[operands.len() - 1].as_f32().unwrap_or(0.0);
                        state.invalidate_text_state();
                    }
                    b"Tz" if !operands.is_empty() => {
                        state.horiz_scale_pct = operands[operands.len() - 1]
                            .as_f32()
                            .unwrap_or(100.0)
                            .max(5.0);
                        state.invalidate_text_state();
                    }
                    b"Tr" if !operands.is_empty() => {
                        state.text_render_mode = operands[operands.len() - 1]
                            .as_int()
                            .unwrap_or(0)
                            .clamp(0, 7) as u8;
                        state.invalidate_text_state();
                    }
                    b"Ts" if !operands.is_empty() => {
                        state.text_rise = operands[operands.len() - 1].as_f32().unwrap_or(0.0);
                        state.invalidate_text_state();
                    }
                    b"Tm" if operands.len() >= 6 => {
                        text_matrix = PdfMatrix {
                            a: operands[operands.len() - 6].as_f32().unwrap_or(1.0),
                            b: operands[operands.len() - 5].as_f32().unwrap_or(0.0),
                            c: operands[operands.len() - 4].as_f32().unwrap_or(0.0),
                            d: operands[operands.len() - 3].as_f32().unwrap_or(1.0),
                            e: operands[operands.len() - 2].as_f32().unwrap_or(0.0),
                            f: operands[operands.len() - 1].as_f32().unwrap_or(0.0),
                        };
                        line_matrix = text_matrix;
                        prev_text_idx_in_bt = None;
                    }
                    b"Td" | b"TD" if operands.len() >= 2 => {
                        let tx = operands[operands.len() - 2].as_f32().unwrap_or(0.0);
                        let ty = operands[operands.len() - 1].as_f32().unwrap_or(0.0);
                        if op == b"TD" {
                            state.leading = -ty;
                            state.invalidate_text_state();
                        }
                        let trans = PdfMatrix {
                            a: 1.0,
                            b: 0.0,
                            c: 0.0,
                            d: 1.0,
                            e: tx,
                            f: ty,
                        };
                        line_matrix = trans.concat(line_matrix);
                        text_matrix = line_matrix;
                        prev_text_idx_in_bt = None;
                    }
                    b"T*" => {
                        let trans = PdfMatrix {
                            a: 1.0,
                            b: 0.0,
                            c: 0.0,
                            d: 1.0,
                            e: 0.0,
                            f: -state.leading,
                        };
                        line_matrix = trans.concat(line_matrix);
                        text_matrix = line_matrix;
                        prev_text_idx_in_bt = None;
                    }
                    b"Tj" | b"TJ" | b"'" | b"\"" if in_text => {
                        let show_op_kind = match op {
                            b"TJ" => ShowOpKind::TJ,
                            b"'" => ShowOpKind::Quote,
                            b"\"" => ShowOpKind::DoubleQuote,
                            _ => ShowOpKind::Tj,
                        };

                        let prior_text_render_mode = state.text_render_mode;
                        let ctm_before = state.ctm;

                        if show_op_kind == ShowOpKind::DoubleQuote && operands.len() >= 3 {
                            state.word_spacing = operands[operands.len() - 3]
                                .as_f32()
                                .unwrap_or(state.word_spacing);
                            state.char_spacing = operands[operands.len() - 2]
                                .as_f32()
                                .unwrap_or(state.char_spacing);
                            state.invalidate_text_state();
                        }

                        if matches!(show_op_kind, ShowOpKind::Quote | ShowOpKind::DoubleQuote) {
                            let trans = PdfMatrix {
                                a: 1.0,
                                b: 0.0,
                                c: 0.0,
                                d: 1.0,
                                e: 0.0,
                                f: -state.leading,
                            };
                            line_matrix = trans.concat(line_matrix);
                            text_matrix = line_matrix;
                            prev_text_idx_in_bt = None;
                        } else if let Some(prev_idx) = prev_text_idx_in_bt {
                            if let Some(&ParsedRawChild::Text(frag_idx)) = children.get(prev_idx) {
                                let prev_frag = &mut raw_text_fragments[frag_idx];
                                prev_frag.has_following_direct_show = true;
                                if let Some(op_span) = prev_frag.op_spans.last_mut() {
                                    op_span.has_following_direct_show = true;
                                }
                            }
                        }

                        let text_matrix_before = text_matrix;
                        let horiz_scale = state.horiz_scale_pct / 100.0;

                        let text_space_advance = {
                            let font_handle = state.font_handle.as_deref();
                            decode_show_operands_with_tokens(
                                op,
                                &operands,
                                font_handle,
                                font_atlas,
                                &state.font_key,
                                state.font_size_pt,
                                horiz_scale,
                                state.char_spacing,
                                state.word_spacing,
                                &mut decode_text_buf,
                                &mut decode_tokens_buf,
                            )
                        };

                        // Advance text_matrix in text space according to ISO 32000-1 §9.4.4
                        let adv_trans = PdfMatrix {
                            a: 1.0,
                            b: 0.0,
                            c: 0.0,
                            d: 1.0,
                            e: text_space_advance,
                            f: 0.0,
                        };
                        text_matrix = adv_trans.concat(text_matrix);
                        let text_matrix_after = text_matrix;
                        let line_matrix_after = line_matrix;
                        let text_state_after = state.snapshot_text_state_arc();

                        if !decode_text_buf.is_empty() {
                            let font_handle = state.font_handle.as_deref();
                            // Compute exact ISO 32000-1 T_rm at start and end of run
                            let font_mat = PdfMatrix {
                                a: state.font_size_pt * horiz_scale,
                                b: 0.0,
                                c: 0.0,
                                d: state.font_size_pt,
                                e: 0.0,
                                f: state.text_rise,
                            };
                            let combined_start = text_matrix_before.concat(ctm_before);
                            let combined_end = text_matrix_after.concat(ctm_before);
                            let trm_start = font_mat.concat(combined_start);
                            let trm_end = PdfMatrix {
                                a: font_mat.a,
                                b: font_mat.b,
                                c: font_mat.c,
                                d: font_mat.d,
                                e: 0.0,
                                f: font_mat.f,
                            }
                            .concat(combined_end);

                            let eff_size = hypot_fast(trm_start.c, trm_start.d).max(1.0);
                            let ctm_scale = hypot_fast(ctm_before.a, ctm_before.b).max(1e-4);
                            let scale_x = hypot_fast(combined_start.a, combined_start.b).max(1e-4);
                            let scale_y = hypot_fast(combined_start.c, combined_start.d).max(1e-4);

                            let (start_vx, start_vy) =
                                pdf_point_to_visual(trm_start.e, trm_start.f, crop, rotate_deg);
                            let (end_pdf_x, end_pdf_y) =
                                combined_end.transform_point(0.0, state.text_rise);
                            let (end_vx, end_vy) =
                                pdf_point_to_visual(end_pdf_x, end_pdf_y, crop, rotate_deg);
                            let (asc_pdf_x, asc_pdf_y) = trm_start.transform_point(0.0, 0.85);
                            let (desc_pdf_x, desc_pdf_y) = trm_start.transform_point(0.0, -0.22);
                            let (end_asc_pdf_x, end_asc_pdf_y) = trm_end.transform_point(0.0, 0.85);
                            let (end_desc_pdf_x, end_desc_pdf_y) =
                                trm_end.transform_point(0.0, -0.22);
                            let (asc_vx, asc_vy) =
                                pdf_point_to_visual(asc_pdf_x, asc_pdf_y, crop, rotate_deg);
                            let (desc_vx, desc_vy) =
                                pdf_point_to_visual(desc_pdf_x, desc_pdf_y, crop, rotate_deg);
                            let (e_asc_vx, e_asc_vy) =
                                pdf_point_to_visual(end_asc_pdf_x, end_asc_pdf_y, crop, rotate_deg);
                            let (e_desc_vx, e_desc_vy) = pdf_point_to_visual(
                                end_desc_pdf_x,
                                end_desc_pdf_y,
                                crop,
                                rotate_deg,
                            );

                            let min_x = start_vx
                                .min(end_vx)
                                .min(asc_vx)
                                .min(desc_vx)
                                .min(e_asc_vx)
                                .min(e_desc_vx);
                            let max_x = start_vx
                                .max(end_vx)
                                .max(asc_vx)
                                .max(desc_vx)
                                .max(e_asc_vx)
                                .max(e_desc_vx)
                                .max(min_x + eff_size * 0.35);
                            let min_y = start_vy
                                .min(end_vy)
                                .min(asc_vy)
                                .min(desc_vy)
                                .min(e_asc_vy)
                                .min(e_desc_vy);
                            let max_y = start_vy
                                .max(end_vy)
                                .max(asc_vy)
                                .max(desc_vy)
                                .max(e_asc_vy)
                                .max(e_desc_vy)
                                .max(min_y + eff_size * 0.5);

                            let text_angle_deg =
                                combined_start.b.atan2(combined_start.a).to_degrees().abs();
                            let baseline_len_pt = hypot_fast(end_vx - start_vx, end_vy - start_vy)
                                .max(eff_size * 0.35);
                            let initial_wrap_width_pt = if text_angle_deg >= 1.5 {
                                let dx = end_vx - start_vx;
                                let dy = end_vy - start_vy;
                                let dlen = hypot_fast(dx, dy).max(1e-4);
                                let ux = dx / dlen;
                                let uy = dy / dlen;
                                let mut t_max = f32::INFINITY;
                                if ux > 1e-4 {
                                    t_max = t_max.min((width_pt - 18.0 - start_vx) / ux);
                                } else if ux < -1e-4 {
                                    t_max = t_max.min((18.0 - start_vx) / ux);
                                }
                                if uy > 1e-4 {
                                    t_max = t_max.min((height_pt - 18.0 - start_vy) / uy);
                                } else if uy < -1e-4 {
                                    t_max = t_max.min((18.0 - start_vy) / uy);
                                }
                                let along_margin = if t_max.is_finite() {
                                    t_max.max(0.0)
                                } else {
                                    baseline_len_pt + 2.0
                                };
                                along_margin.max(baseline_len_pt + 2.0)
                            } else {
                                (width_pt - min_x - 18.0).max((max_x - min_x) + 2.0)
                            };

                            let bounds = PdfRect {
                                left: min_x,
                                top: min_y,
                                right: max_x,
                                bottom: max_y,
                            };
                            let fill_argb = state.fill_color_argb();
                            let stroke_argb = state.stroke_color_argb();
                            let stroke_width_pt = (state.line_width * ctm_scale).max(0.0);
                            let is_faux_bold = state.text_render_mode == 2;
                            let is_bold =
                                font_handle.map(|f| f.is_bold).unwrap_or(false) || is_faux_bold;
                            let is_italic = font_handle.map(|f| f.is_italic).unwrap_or(false);
                            let char_spacing_pt =
                                state.char_spacing * scale_x * (state.horiz_scale_pct / 100.0);
                            let run_horiz_scale_pct = state.horiz_scale_pct * scale_x / scale_y;
                            let run_rise_pt = state.text_rise * scale_y;
                            let op_span = TextOpSpan {
                                span: (op_start, op_end),
                                show_op_kind,
                                bt_span: None,
                                marked_content_depth: mcid_stack.len(),
                                prior_text_render_mode,
                                text_matrix_before,
                                text_matrix_after,
                                line_matrix_after,
                                text_state_after: Arc::clone(&text_state_after),
                                ctm_before,
                                has_following_direct_show: false,
                                color_argb: fill_argb,
                                stroke_color_argb: stroke_argb,
                                stroke_width_pt,
                                blend_mode: state.blend_mode,
                                fill_paint: state.fill_paint.clone(),
                                stroke_paint: state.stroke_paint.clone(),
                                eff_font_size_pt: eff_size,
                                is_bold,
                                is_italic,
                            };
                            let (active_mcid, active_struct_tag, active_struct_block) = {
                                let found_mcid = mcid_stack.iter().rev().find_map(|(_, m)| *m);
                                let found_tag =
                                    mcid_stack.iter().rev().map(|(t, _)| t.clone()).next();
                                if let Some(m) = found_mcid {
                                    if let Some(hint) =
                                        mcid_struct_map.flatten().and_then(|map| map.get(&m))
                                    {
                                        (Some(m), Some(hint.tag.clone()), Some(hint.block_elem_id))
                                    } else {
                                        (Some(m), found_tag, None)
                                    }
                                } else {
                                    (None, found_tag, None)
                                }
                            };

                            let is_ws_only = decode_text_buf.trim().is_empty();
                            let combined_linear = [
                                combined_start.a,
                                combined_start.b,
                                combined_start.c,
                                combined_start.d,
                            ];

                            let mut coalesce_idx: Option<usize> = None;
                            if !is_ws_only
                                && matches!(show_op_kind, ShowOpKind::Tj | ShowOpKind::TJ)
                            {
                                if let Some(active_idx) = active_bt_text_idx {
                                    if active_idx + 1 == children.len() {
                                        if let Some(&ParsedRawChild::Text(frag_idx)) =
                                            children.get(active_idx)
                                        {
                                            let active_frag = &raw_text_fragments[frag_idx];
                                            let linear_matches = (active_frag.combined_linear[0]
                                                - combined_linear[0])
                                                .abs()
                                                <= 1e-4
                                                && (active_frag.combined_linear[1]
                                                    - combined_linear[1])
                                                    .abs()
                                                    <= 1e-4
                                                && (active_frag.combined_linear[2]
                                                    - combined_linear[2])
                                                    .abs()
                                                    <= 1e-4
                                                && (active_frag.combined_linear[3]
                                                    - combined_linear[3])
                                                    .abs()
                                                    <= 1e-4;
                                            let font_matches =
                                                Arc::ptr_eq(&active_frag.font_key, &state.font_key)
                                                    || active_frag.font_key == state.font_key;
                                            let style_matches = font_matches
                                                && active_frag.runs.last().is_some_and(|last_run| {
                                                    (last_run.font_size_pt - eff_size).abs() < 1e-3
                                                        && last_run.color_argb == fill_argb
                                                        && last_run.is_bold == is_bold
                                                        && last_run.is_italic == is_italic
                                                        && !last_run.is_underline
                                                        && !last_run.is_strikethrough
                                                        && (last_run.char_spacing_pt
                                                            - char_spacing_pt)
                                                            .abs()
                                                            < 1e-3
                                                        && last_run.highlight_color_argb.is_none()
                                                        && last_run.graphics.as_ref().is_some_and(
                                                            |g| {
                                                                g.horiz_scale_pct
                                                                    == run_horiz_scale_pct
                                                                    && g.rise_pt == run_rise_pt
                                                                    && g.render_mode
                                                                        == state.text_render_mode
                                                                    && g.stroke_color_argb
                                                                        == stroke_argb
                                                                    && g.stroke_width_pt
                                                                        == stroke_width_pt
                                                                    && g.blend_mode
                                                                        == state.blend_mode
                                                                    && g.fill_requires_source_paint
                                                                        == state
                                                                            .fill_requires_source_paint
                                                                    && g.stroke_requires_source_paint
                                                                        == state
                                                                            .stroke_requires_source_paint
                                                                    && g.fill_paint.as_ref()
                                                                        == state
                                                                            .fill_paint
                                                                            .as_deref()
                                                                    && g.stroke_paint.as_ref()
                                                                        == state
                                                                            .stroke_paint
                                                                            .as_deref()
                                                            },
                                                        )
                                                });
                                            let context_matches = linear_matches
                                                && style_matches
                                                && active_frag.ctm_before == ctm_before
                                                && active_frag.mcid == active_mcid
                                                && active_frag.structure_tag == active_struct_tag
                                                && active_frag.struct_block_id
                                                    == active_struct_block
                                                && active_frag
                                                    .op_spans
                                                    .last()
                                                    .map(|s| s.marked_content_depth)
                                                    == Some(mcid_stack.len())
                                                && (Arc::ptr_eq(
                                                    &active_frag.clip_paths,
                                                    &state.clip_paths,
                                                ) || *active_frag.clip_paths
                                                    == *state.clip_paths);

                                            if context_matches {
                                                let cand_perp = -start_vx * active_frag.dir_y
                                                    + start_vy * active_frag.dir_x;
                                                let perp_ok =
                                                    (cand_perp - active_frag.perp).abs() <= 0.05;
                                                let along_gap = (start_vx - active_frag.end_vx)
                                                    * active_frag.dir_x
                                                    + (start_vy - active_frag.end_vy)
                                                        * active_frag.dir_y;
                                                let gap_ok = if !perp_ok {
                                                    false
                                                } else if (-0.05..=0.05).contains(&along_gap) {
                                                    true
                                                } else if along_gap >= -eff_size * 0.35 {
                                                    let space_w = space_width_visual_pt(
                                                        &state.font_key,
                                                        eff_size,
                                                        font_atlas,
                                                    );
                                                    along_gap < space_w * 0.45
                                                } else {
                                                    false
                                                };

                                                if gap_ok {
                                                    coalesce_idx = Some(active_idx);
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            node_seq += 1;
                            if let Some(active_idx) = coalesce_idx {
                                if let Some(&ParsedRawChild::Text(frag_idx)) =
                                    children.get(active_idx)
                                {
                                    let active_frag = &mut raw_text_fragments[frag_idx];
                                    let added_chars = decode_text_buf.chars().count();
                                    let char_base =
                                        active_frag.runs.last().map(|r| r.end_char).unwrap_or(0);
                                    let span_offset = active_frag.op_spans.len();
                                    active_frag.text.push_str(&decode_text_buf);
                                    if let Some(last_run) = active_frag.runs.last_mut() {
                                        last_run.end_char += added_chars;
                                    }
                                    active_frag.original_tokens.reserve(decode_tokens_buf.len());
                                    for mut tok in decode_tokens_buf.drain(..) {
                                        tok.char_index += char_base;
                                        tok.op_span_index += span_offset;
                                        active_frag.original_tokens.push(tok);
                                    }
                                    active_frag.op_spans.push(op_span);
                                    active_frag.bounds_pt.left =
                                        active_frag.bounds_pt.left.min(bounds.left);
                                    active_frag.bounds_pt.top =
                                        active_frag.bounds_pt.top.min(bounds.top);
                                    active_frag.bounds_pt.right =
                                        active_frag.bounds_pt.right.max(bounds.right);
                                    active_frag.bounds_pt.bottom =
                                        active_frag.bounds_pt.bottom.max(bounds.bottom);
                                    active_frag.text_matrix_after = text_matrix_after;
                                    active_frag.line_matrix_after = line_matrix_after;
                                    active_frag.text_state_after = text_state_after;
                                    active_frag.end_vx = end_vx;
                                    active_frag.end_vy = end_vy;
                                    prev_text_idx_in_bt = Some(active_idx);
                                }
                            } else {
                                let run = StyledTextRun {
                                    start_char: 0,
                                    end_char: decode_text_buf.chars().count(),
                                    font_key: Arc::clone(&state.font_key),
                                    font_size_pt: eff_size,
                                    color_argb: fill_argb,
                                    is_bold,
                                    is_italic,
                                    is_underline: false,
                                    is_strikethrough: false,
                                    char_spacing_pt,
                                    graphics: Some(TextRunGraphics {
                                        horiz_scale_pct: run_horiz_scale_pct,
                                        rise_pt: run_rise_pt,
                                        render_mode: state.text_render_mode,
                                        stroke_color_argb: stroke_argb,
                                        stroke_width_pt,
                                        blend_mode: state.blend_mode,
                                        fill_requires_source_paint: state
                                            .fill_requires_source_paint,
                                        stroke_requires_source_paint: state
                                            .stroke_requires_source_paint,
                                        fill_paint: state.fill_paint.as_deref().cloned(),
                                        stroke_paint: state.stroke_paint.as_deref().cloned(),
                                    }),
                                    highlight_color_argb: None,
                                };
                                let (unit_pdf_x, unit_pdf_y) =
                                    combined_start.transform_point(1.0, state.text_rise);
                                let (unit_vx, unit_vy) =
                                    pdf_point_to_visual(unit_pdf_x, unit_pdf_y, crop, rotate_deg);
                                let bdx = unit_vx - start_vx;
                                let bdy = unit_vy - start_vy;
                                let blen = hypot_fast(bdx, bdy).max(1e-5);
                                let dir_x = bdx / blen;
                                let dir_y = bdy / blen;
                                let perp = -start_vx * dir_y + start_vy * dir_x;
                                let runs = vec![run];
                                let mut frag_tokens = Vec::with_capacity(decode_tokens_buf.len());
                                frag_tokens.append(&mut decode_tokens_buf);
                                let frag_idx = raw_text_fragments.len();
                                raw_text_fragments.push(RawTextFragment {
                                    form_instance: instance,
                                    node_seq,
                                    page_index: page.page_index,
                                    bounds_pt: bounds,
                                    text: decode_text_buf.clone(),
                                    runs,
                                    original_tokens: frag_tokens,
                                    op_spans: StagedOpSpans::One(op_span),
                                    show_op_span: Some((op_start, op_end)),
                                    show_op_kind,
                                    prior_text_render_mode,
                                    text_matrix_before,
                                    text_matrix_after,
                                    line_matrix_after,
                                    text_state_after,
                                    ctm_before,
                                    stroke_color_argb: stroke_argb,
                                    stroke_width_pt,
                                    blend_mode: state.blend_mode,
                                    clip_paths: Arc::clone(&state.clip_paths),
                                    clip_bbox: state.clip_bbox,
                                    font_key: Arc::clone(&state.font_key),
                                    combined_linear,
                                    dir_x,
                                    dir_y,
                                    perp,
                                    end_vx,
                                    end_vy,
                                    page_crop_box: crop,
                                    page_rotate_deg: rotate_deg,
                                    page_width_pt: width_pt,
                                    page_height_pt: height_pt,
                                    has_following_direct_show: false,
                                    wrap_width_pt: initial_wrap_width_pt,
                                    mcid: active_mcid,
                                    structure_tag: active_struct_tag,
                                    struct_block_id: active_struct_block,
                                });
                                let inserted_idx = children.len();
                                children.push(ParsedRawChild::Text(frag_idx));
                                prev_text_idx_in_bt = Some(inserted_idx);
                                active_bt_text_idx = if !is_ws_only {
                                    Some(inserted_idx)
                                } else {
                                    None
                                };
                                if in_text {
                                    cur_bt_child_indices.push(inserted_idx);
                                }
                            }
                        }
                    }
                    b"Do" if !operands.is_empty() => {
                        cur_path_ops.clear();
                        cur_path_start = None;
                        cur_path_ctm_before = None;
                        pending_clip = None;
                        if let Some(xobj_name) = operands.as_name(operands[operands.len() - 1]) {
                            if let Some((form, obstacles, child_form_fonts)) = Self::parse_form(
                                reader,
                                pdf,
                                lazy_source,
                                page,
                                font_atlas,
                                state,
                                prefix,
                                ancestors,
                                count,
                                remaining_content_bytes,
                                xobjects.as_ref(),
                                xobj_name,
                                (op_start, op_end),
                            )? {
                                children
                                    .push(ParsedRawChild::Other(Arc::new(SceneNode::Group(form))));
                                raw_obstacles.extend(obstacles);
                                form_font_keys.extend(child_form_fonts);
                                operands.clear();
                                continue;
                            }
                            let m = state.ctm;
                            let bounds_pt = unit_square_visual_bounds(m, crop, rotate_deg);
                            node_seq += 1;
                            children.push(ParsedRawChild::Other(Arc::new(SceneNode::Image(
                                ImageNode {
                                    form_instance: instance,
                                    id: format!("{prefix}_img_{node_seq}"),
                                    page_index: page.page_index,
                                    bounds_pt,
                                    original_bounds_pt: bounds_pt,
                                    ctm_before: m,
                                    transform: PdfMatrix::default(),
                                    xobject_name: xobj_name.to_string(),
                                    raw_slice: Some((op_start, op_end)),
                                    pending_redactions: Vec::new(),
                                    dirty_mask: DirtyMask::CLEAN,
                                },
                            ))));
                        }
                    }
                    b"BMC" if !operands.is_empty() => {
                        cur_path_ops.clear();
                        cur_path_start = None;
                        cur_path_ctm_before = None;
                        pending_clip = None;
                        if mcid_stack.len() >= MAX_MCID_DEPTH {
                            return Err(PdfError::InvalidPdf(format!(
                                "PDF marked-content stack exceeded maximum depth ({MAX_MCID_DEPTH})"
                            )));
                        }
                        let tag = operands
                            .last()
                            .and_then(|v| operands.as_name(v))
                            .unwrap_or("Span")
                            .to_string();
                        mcid_stack.push((tag, None));
                    }
                    b"BDC" if operands.len() >= 2 => {
                        cur_path_ops.clear();
                        cur_path_start = None;
                        cur_path_ctm_before = None;
                        pending_clip = None;
                        if mcid_stack.len() >= MAX_MCID_DEPTH {
                            return Err(PdfError::InvalidPdf(format!(
                                "PDF marked-content stack exceeded maximum depth ({MAX_MCID_DEPTH})"
                            )));
                        }
                        let tag = operands
                            .as_name(operands[operands.len() - 2])
                            .unwrap_or("Span")
                            .to_string();
                        let prop_op = operands[operands.len() - 1];
                        let prop_dict = match prop_op {
                            ContentOperand::Dict { start, len } => {
                                Some(BdcProperties::Inline { start, len })
                            }
                            _ => operands
                                .as_name(prop_op)
                                .and_then(|name| page_properties.get(name))
                                .and_then(|v| v.as_dict())
                                .map(BdcProperties::Resource),
                        };
                        let mcid_val = prop_dict
                            .and_then(|d| d.get_int(&operands, "MCID"))
                            .and_then(|v| i32::try_from(v).ok());
                        if mcid_val.is_some() && instance.is_none() && mcid_struct_map.is_none() {
                            mcid_struct_map =
                                Some(reader.page_mcid_structure_map_ref(pdf, page.page_index));
                        }
                        mcid_stack.push((tag.clone(), mcid_val));
                        let stack_depth = mcid_stack.len();
                        if tag == "MattarHighlight" {
                            let color_argb = prop_dict
                                .and_then(|d| d.get_int(&operands, "Color"))
                                .map(|c| c as u32)
                                .unwrap_or(0xFF_FF_FF_00);
                            active_mattar_bdcs.push(ActiveMattarBdc::Highlight {
                                stack_depth,
                                color_argb,
                                start_offset: op_start,
                                ctm_before: state.ctm,
                                bounds: None,
                                sub_rects: Vec::new(),
                            });
                        } else if tag == "MattarDecoration" {
                            let kind = match prop_dict.and_then(|d| d.get_name(&operands, "Kind")) {
                                Some("StrikeOut") => DecorKind::StrikeOut,
                                _ => DecorKind::Underline,
                            };
                            active_mattar_bdcs.push(ActiveMattarBdc::Decoration {
                                stack_depth,
                                kind,
                                start_offset: op_start,
                                ctm_before: state.ctm,
                                bounds: None,
                            });
                        }
                    }
                    b"EMC" => {
                        cur_path_ops.clear();
                        cur_path_start = None;
                        cur_path_ctm_before = None;
                        pending_clip = None;
                        let popped_depth = mcid_stack.len();
                        mcid_stack.pop();
                        if active_mattar_bdcs.last().is_some_and(|b| match b {
                            ActiveMattarBdc::Highlight { stack_depth, .. } => {
                                *stack_depth == popped_depth
                            }
                            ActiveMattarBdc::Decoration { stack_depth, .. } => {
                                *stack_depth == popped_depth
                            }
                        }) {
                            if let Some(completed) = active_mattar_bdcs.pop() {
                                match completed {
                                    ActiveMattarBdc::Highlight {
                                        color_argb,
                                        start_offset,
                                        ctm_before,
                                        bounds: Some(bounds_pt),
                                        sub_rects,
                                        ..
                                    } => {
                                        let sub_rects = if sub_rects.is_empty() {
                                            vec![bounds_pt]
                                        } else {
                                            sub_rects
                                        };
                                        parsed_highlights.push(ParsedHighlightBlock {
                                            color_argb,
                                            sub_rects,
                                            ctm_before,
                                            span: (start_offset, op_end),
                                        });
                                    }
                                    ActiveMattarBdc::Decoration {
                                        kind,
                                        start_offset,
                                        ctm_before,
                                        bounds: Some(bounds_pt),
                                        ..
                                    } => {
                                        parsed_decorations.push(ParsedDecorationBlock {
                                            kind,
                                            bounds_pt,
                                            ctm_before,
                                            span: (start_offset, op_end),
                                        });
                                    }
                                    _ => {}
                                }
                            }
                        }
                    }
                    _ => {}
                }
                operands.clear();
            } else {
                if operands.len() >= MAX_OPERANDS {
                    return Err(PdfError::InvalidPdf(format!(
                        "PDF content stream operand stack exceeded maximum length ({MAX_OPERANDS})"
                    )));
                }
                if lex.read_content_operand_into(&mut operands).is_some() {
                    if operands_start.is_none() {
                        operands_start = Some(token_start);
                    }
                } else {
                    lex.pos += 1;
                }
            }
        }

        let mut children = cluster_text_fragments_into_lines(
            children,
            raw_text_fragments,
            prefix,
            &vertical_dividers,
            width_pt,
            font_atlas,
        );
        reattach_highlights_and_decorations(
            &mut children,
            &parsed_highlights,
            &parsed_decorations,
            &thin_horiz_paths,
            &mut raw_obstacles,
        );
        let (obstacles, footer_ids) =
            finalize_page_obstacles_owned(&children, raw_obstacles, width_pt, height_pt);
        let (children, columns) = reconstruct_columns_and_paragraphs_owned(
            children,
            &obstacles,
            &footer_ids,
            width_pt,
            height_pt,
            font_atlas,
        );

        Ok(PageScene {
            page_index: page.page_index,
            width_pt,
            height_pt,
            revision: 1,
            root: GroupNode {
                form_meta: None,
                id: format!("page_{}", page.page_index),
                bounds_pt: PdfRect {
                    left: 0.0,
                    top: 0.0,
                    right: width_pt,
                    bottom: height_pt,
                },
                transform: PdfMatrix::default(),
                mcid: None,
                children,
            },
            promoted_node_ids: HashSet::new(),
            removed_spans: Vec::new(),
            obstacles: Arc::new(obstacles),
            columns: Arc::new(columns),
            page_font_keys: Arc::new(page_font_keys),
            form_font_keys: Arc::new(form_font_keys),
        })
    }
    #[allow(clippy::too_many_arguments)]
    fn parse_form(
        reader: &PdfDocumentReader,
        pdf: &[u8],
        lazy_source: Option<(&Arc<PdfDocumentReader>, &Arc<dyn ByteSource>)>,
        page: &ResolvedPage,
        font_atlas: &mut FontAtlas,
        state: &GraphicsState,
        prefix: &str,
        ancestors: &mut Vec<u32>,
        count: &mut u32,
        remaining_content_bytes: &mut usize,
        xobjects: Option<&CosValue>,
        xobj_name: &str,
        (op_start, op_end): (usize, usize),
    ) -> PdfResult<Option<FormXObjectResult>> {
        let Some((obj, generation)) = xobjects
            .and_then(CosValue::as_dict)
            .and_then(|resources| resources.get(xobj_name))
            .and_then(CosValue::as_ref)
        else {
            return Ok(None);
        };
        let pdf_slice = reader.pdf_slice(pdf);
        let Some(CosValue::Stream { dict, .. }) = reader.read_object(pdf_slice, obj) else {
            return Ok(None);
        };
        if dict.get("Subtype").and_then(CosValue::as_name) != Some("Form")
            || ancestors.len() >= 32
            || *count >= 10000
            || ancestors.contains(&obj)
        {
            return Ok(None);
        }
        let matrix = numbers::<6>(dict.get("Matrix")).unwrap_or([1., 0., 0., 1., 0., 0.]);
        let [a, b, c, d, e, f] = matrix;
        let matrix = PdfMatrix { a, b, c, d, e, f };
        let mut inherited = state.clone();
        inherited.ctm = matrix.concat(state.ctm);
        let world_matrix = inherited.ctm;
        let bbox = numbers::<4>(dict.get("BBox")).unwrap_or(page.crop_box);
        let [l, b, r, t] = bbox;
        let mut ops = Vec::new();
        for (i, (x, y)) in [(l, b), (r, b), (r, t), (l, t)].into_iter().enumerate() {
            let (x, y) = world_matrix.transform_point(x, y);
            let (x, y) = pdf_point_to_visual(x, y, page.crop_box, page.rotate_deg);
            ops.push(if i == 0 {
                OutlineOp::MoveTo(x, y)
            } else {
                OutlineOp::LineTo(x, y)
            });
        }
        ops.push(OutlineOp::Close);
        inherited.push_clip_path(ops, false);
        let mut form_page = page.clone();
        form_page.content_streams = vec![CosValue::Ref(obj, generation)];
        if let Some(resources) = dict
            .get("Resources")
            .and_then(|v| reader.resolve(pdf_slice, v))
            .and_then(|v| v.into_dict())
        {
            form_page.resources = resources;
        }
        *count += 1;
        let child_instance = *count;
        let child_prefix = format!("{prefix}_form_{op_start}");
        ancestors.push(obj);
        let inner = Self::parse_stream(
            reader,
            pdf,
            lazy_source,
            None,
            &form_page,
            font_atlas,
            inherited,
            Some(child_instance),
            &child_prefix,
            ancestors,
            count,
            remaining_content_bytes,
        )?;
        ancestors.pop();
        let mut group = inner.root;
        group.id = child_prefix;
        group.form_meta = Some(FormXObjectMeta {
            instance: child_instance,
            form_obj_num: obj,
            xobject_name: xobj_name.into(),
            do_op_span: (op_start, op_end),
        });
        let mut child_form_fonts = Arc::unwrap_or_clone(inner.form_font_keys);
        child_form_fonts.insert(child_instance, Arc::unwrap_or_clone(inner.page_font_keys));
        Ok(Some((
            group,
            Arc::unwrap_or_clone(inner.obstacles),
            child_form_fonts,
        )))
    }
}

/// Safely skips an inline image `BI <dict> ID <raw data> EI`.
pub(crate) fn skip_inline_image(bytes: &[u8], pos: &mut usize) {
    let mut lex = Lexer::new(bytes, *pos);
    let mut arena = ContentOperandArena::new();
    while lex.pos < bytes.len() {
        lex.skip_ws_and_comments();
        if lex.pos >= bytes.len() {
            *pos = bytes.len();
            return;
        }
        let b = bytes[lex.pos];
        if b.is_ascii_alphabetic() {
            let op = read_operator(bytes, &mut lex.pos);
            if op == b"ID" {
                if lex.pos < bytes.len() && is_pdf_ws(bytes[lex.pos]) {
                    lex.pos += 1;
                }
                break;
            }
        } else if lex.read_content_operand_into(&mut arena).is_none() {
            lex.pos += 1;
        } else {
            arena.clear();
        }
    }

    let mut i = lex.pos;
    while i + 2 <= bytes.len() {
        if bytes[i] == b'E' && bytes[i + 1] == b'I' {
            let prev_ok = i == lex.pos || is_pdf_ws(bytes[i - 1]);
            let next_ok =
                i + 2 == bytes.len() || is_pdf_ws(bytes[i + 2]) || is_pdf_delim(bytes[i + 2]);
            if prev_ok && next_ok {
                *pos = i + 2;
                return;
            }
        }
        i += 1;
    }
    *pos = bytes.len();
}

fn numbers<const N: usize>(value: Option<&CosValue>) -> Option<[f32; N]> {
    value?
        .as_array()?
        .iter()
        .map(CosValue::as_f32)
        .collect::<Option<Vec<_>>>()?
        .try_into()
        .ok()
}

fn load_page_fonts(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    lazy_source: Option<(&Arc<PdfDocumentReader>, &Arc<dyn ByteSource>)>,
    page: &ResolvedPage,
    font_atlas: &mut FontAtlas,
    instance: Option<u32>,
) -> HashMap<String, String> {
    let mut map = HashMap::new();
    let Some(font_res) = page
        .resources
        .get("Font")
        .and_then(|v| reader.resolve(pdf, v))
    else {
        return map;
    };
    let Some(font_dict) = font_res.as_dict() else {
        return map;
    };
    for (res_name, font_ref) in font_dict {
        let indirect_obj = font_ref.as_ref();
        let key = match (instance, indirect_obj) {
            (None, _) if page.page_index == 0 && !res_name.starts_with("__fx") => res_name.clone(),
            (_, Some((obj, 0))) => format!("__fx{obj}__{res_name}"),
            (_, Some((obj, gen))) => format!("__fx{obj}g{gen}__{res_name}"),
            (None, None) => format!("__fxp{}__{res_name}", page.page_index),
            (Some(i), None) => format!("__fxp{}_i{i}__{res_name}", page.page_index),
        };
        if !font_atlas.has_font_entry(&key) {
            let aliased =
                indirect_obj.is_some_and(|obj| font_atlas.alias_by_object(key.clone(), obj));
            if !aliased {
                if let Some((reader_arc, source_arc)) = lazy_source {
                    if let Some(obj) = indirect_obj {
                        font_atlas.register_deferred_indirect_font(
                            obj,
                            key.clone(),
                            font_ref.clone(),
                            Arc::clone(reader_arc),
                            Arc::clone(source_arc),
                        );
                    } else {
                        font_atlas.register_deferred_font(
                            key.clone(),
                            font_ref.clone(),
                            Arc::clone(reader_arc),
                            Arc::clone(source_arc),
                        );
                    }
                } else {
                    let Some(resolved) = reader.resolve(pdf, font_ref) else {
                        continue;
                    };
                    let handle = PdfFontHandle::from_pdf_font_dict_with_source(
                        &key,
                        &resolved,
                        reader,
                        pdf,
                        lazy_source,
                    );
                    if let Some(obj) = indirect_obj {
                        font_atlas.register_indirect_font(obj, handle);
                    } else {
                        font_atlas.register_font(handle);
                    }
                }
            }
        }
        map.insert(res_name.clone(), key);
    }
    map
}

fn load_page_ext_gstates(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    page: &ResolvedPage,
) -> HashMap<String, ExtGStateEntry> {
    let mut map = HashMap::new();
    let Some(gs_res) = page
        .resources
        .get("ExtGState")
        .and_then(|v| reader.resolve(pdf, v))
    else {
        return map;
    };
    let Some(gs_dict) = gs_res.as_dict() else {
        return map;
    };
    for (name, val) in gs_dict {
        if let Some(resolved) = reader.resolve(pdf, val) {
            if let Some(d) = resolved.as_dict() {
                let fill_alpha = d.get("ca").and_then(|v| v.as_f32());
                let stroke_alpha = d.get("CA").and_then(|v| v.as_f32());
                let line_width = d.get("LW").and_then(|v| v.as_f32());
                let blend_mode = d.get("BM").and_then(|bm_val| match bm_val {
                    CosValue::Name(n) => Some(BlendMode::from_pdf_name(n)),
                    CosValue::Array(arr) => arr
                        .first()
                        .and_then(|v| v.as_name())
                        .map(BlendMode::from_pdf_name),
                    _ => None,
                });
                map.insert(
                    name.clone(),
                    ExtGStateEntry {
                        fill_alpha,
                        stroke_alpha,
                        blend_mode,
                        line_width,
                    },
                );
            }
        }
    }
    map
}

fn load_page_color_spaces(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    page: &ResolvedPage,
) -> HashMap<String, ColorSpaceKind> {
    let mut map = HashMap::new();
    let Some(cs_res) = page
        .resources
        .get("ColorSpace")
        .and_then(|v| reader.resolve(pdf, v))
    else {
        return map;
    };
    let Some(cs_dict) = cs_res.as_dict() else {
        return map;
    };
    for (name, val) in cs_dict {
        if let Some(resolved) = reader.resolve(pdf, val) {
            let kind = classify_color_space(&resolved, reader, pdf);
            map.insert(name.clone(), kind);
        }
    }
    map
}

fn resolve_cs_name(name: &str, page_cs: &HashMap<String, ColorSpaceKind>) -> ColorSpaceKind {
    if let Some(kind) = page_cs.get(name) {
        return kind.clone();
    }
    match name {
        "DeviceCMYK" => ColorSpaceKind::DeviceCmyk,
        "DeviceRGB" => ColorSpaceKind::DeviceRgb,
        "DeviceGray" => ColorSpaceKind::DeviceGray,
        "Pattern" => ColorSpaceKind::Pattern,
        _ => ColorSpaceKind::Unknown,
    }
}

fn guard_inherited_paint(
    paint: &mut Option<Arc<PdfPaint>>,
    requires_source_paint: &mut bool,
    page_cs: &HashMap<String, ColorSpaceKind>,
) {
    if let Some(PdfPaint::Named {
        color_space_name, ..
    }) = paint.as_deref()
    {
        if !matches!(
            color_space_name.as_ref(),
            "DeviceGray" | "DeviceRGB" | "DeviceCMYK"
        ) && !page_cs.contains_key(color_space_name.as_ref())
        {
            *requires_source_paint = true;
            *paint = None;
        }
    }
}

#[derive(Clone, Copy)]
enum BdcProperties<'a> {
    Inline { start: usize, len: usize },
    Resource(&'a BTreeMap<String, CosValue>),
}

impl<'a> BdcProperties<'a> {
    fn get_int(&self, arena: &ContentOperandArena<'_>, key: &str) -> Option<i64> {
        match *self {
            BdcProperties::Inline { start, len } => {
                arena.dict_get(start, len, key).and_then(|v| v.as_int())
            }
            BdcProperties::Resource(dict) => dict.get(key).and_then(|v| v.as_int()),
        }
    }

    fn get_name<'b>(self, arena: &'b ContentOperandArena<'_>, key: &str) -> Option<&'b str>
    where
        'a: 'b,
    {
        match self {
            BdcProperties::Inline { start, len } => arena
                .dict_get(start, len, key)
                .and_then(|v| arena.as_name(v)),
            BdcProperties::Resource(dict) => dict.get(key).and_then(|v| v.as_name()),
        }
    }
}

fn device_gray_cs_name() -> Arc<str> {
    static NAME: OnceLock<Arc<str>> = OnceLock::new();
    Arc::clone(NAME.get_or_init(|| Arc::from("DeviceGray")))
}

fn device_rgb_cs_name() -> Arc<str> {
    static NAME: OnceLock<Arc<str>> = OnceLock::new();
    Arc::clone(NAME.get_or_init(|| Arc::from("DeviceRGB")))
}

fn device_cmyk_cs_name() -> Arc<str> {
    static NAME: OnceLock<Arc<str>> = OnceLock::new();
    Arc::clone(NAME.get_or_init(|| Arc::from("DeviceCMYK")))
}

fn shared_cs_name(name: &str) -> Arc<str> {
    match name {
        "DeviceGray" => device_gray_cs_name(),
        "DeviceRGB" => device_rgb_cs_name(),
        "DeviceCMYK" => device_cmyk_cs_name(),
        _ => Arc::from(name),
    }
}

#[inline]
fn paint_number_from_operand(operand: ContentOperand<'_>) -> PaintNumber {
    match operand {
        ContentOperand::Int(i) => PaintNumber::Int(i),
        ContentOperand::Real(r) => PaintNumber::from_real(r),
        _ => PaintNumber::from_real(0.0),
    }
}

fn set_named_cs(
    rgb: &mut [f32; 3],
    cs: &mut ColorSpaceKind,
    cs_name_out: &mut Arc<str>,
    paint: &mut Option<Arc<PdfPaint>>,
    requires_source_paint: &mut bool,
    operands: &ContentOperandArena<'_>,
    color_spaces: &HashMap<String, ColorSpaceKind>,
) {
    if let Some(cs_name) = operands.as_name(operands[operands.len() - 1]) {
        let kind = resolve_cs_name(cs_name, color_spaces);
        let initial_rgb = kind.initial_srgb();
        let unsupported = kind.is_unsupported_or_pattern() || initial_rgb.is_none();
        *rgb = initial_rgb.unwrap_or([0.0, 0.0, 0.0]);
        *cs = kind;
        let cs_name_arc = shared_cs_name(cs_name);
        *cs_name_out = Arc::clone(&cs_name_arc);
        *requires_source_paint = unsupported;
        *paint = if unsupported {
            None
        } else {
            Some(Arc::new(PdfPaint::Named {
                color_space_name: cs_name_arc,
                components: None,
            }))
        };
    } else {
        *rgb = [0.0, 0.0, 0.0];
        *cs = ColorSpaceKind::Unknown;
        *requires_source_paint = true;
        *paint = None;
    }
}

fn set_device_rgb_paint(
    rgb: &mut [f32; 3],
    cs: &mut ColorSpaceKind,
    cs_name: &mut Arc<str>,
    paint: &mut Option<Arc<PdfPaint>>,
    requires_source_paint: &mut bool,
    operands: &ContentOperandArena<'_>,
    is_stroke: bool,
) {
    let slice = operands.as_slice();
    let tail = &slice[slice.len() - 3..];
    *cs = ColorSpaceKind::DeviceRgb;
    *cs_name = device_rgb_cs_name();
    *requires_source_paint = false;
    *paint = Some(Arc::new(PdfPaint::DeviceRgb {
        is_stroke,
        components: [
            paint_number_from_operand(tail[0]),
            paint_number_from_operand(tail[1]),
            paint_number_from_operand(tail[2]),
        ],
    }));
    *rgb = [
        tail[0].as_f32().unwrap_or(0.0).clamp(0.0, 1.0),
        tail[1].as_f32().unwrap_or(0.0).clamp(0.0, 1.0),
        tail[2].as_f32().unwrap_or(0.0).clamp(0.0, 1.0),
    ];
}

fn set_device_gray_paint(
    rgb: &mut [f32; 3],
    cs: &mut ColorSpaceKind,
    cs_name: &mut Arc<str>,
    paint: &mut Option<Arc<PdfPaint>>,
    requires_source_paint: &mut bool,
    operands: &ContentOperandArena<'_>,
    is_stroke: bool,
) {
    let slice = operands.as_slice();
    let tail = &slice[slice.len() - 1..];
    *cs = ColorSpaceKind::DeviceGray;
    *cs_name = device_gray_cs_name();
    *requires_source_paint = false;
    *paint = Some(Arc::new(PdfPaint::DeviceGray {
        is_stroke,
        gray: paint_number_from_operand(tail[0]),
    }));
    let v = tail[0].as_f32().unwrap_or(0.0).clamp(0.0, 1.0);
    *rgb = [v, v, v];
}

fn set_device_cmyk_paint(
    rgb: &mut [f32; 3],
    cs: &mut ColorSpaceKind,
    cs_name: &mut Arc<str>,
    paint: &mut Option<Arc<PdfPaint>>,
    requires_source_paint: &mut bool,
    operands: &ContentOperandArena<'_>,
    is_stroke: bool,
) {
    let slice = operands.as_slice();
    let tail = &slice[slice.len() - 4..];
    *cs = ColorSpaceKind::DeviceCmyk;
    *cs_name = device_cmyk_cs_name();
    *requires_source_paint = false;
    *paint = Some(Arc::new(PdfPaint::DeviceCmyk {
        is_stroke,
        components: [
            paint_number_from_operand(tail[0]),
            paint_number_from_operand(tail[1]),
            paint_number_from_operand(tail[2]),
            paint_number_from_operand(tail[3]),
        ],
    }));
    let c = tail[0].as_f32().unwrap_or(0.0).clamp(0.0, 1.0);
    let m = tail[1].as_f32().unwrap_or(0.0).clamp(0.0, 1.0);
    let y = tail[2].as_f32().unwrap_or(0.0).clamp(0.0, 1.0);
    let k = tail[3].as_f32().unwrap_or(0.0).clamp(0.0, 1.0);
    *rgb = cmyk_to_srgb(c, m, y, k);
}

#[allow(clippy::too_many_arguments)]
fn set_sc_paint(
    rgb: &mut [f32; 3],
    cs: &ColorSpaceKind,
    cs_name: &Arc<str>,
    paint: &mut Option<Arc<PdfPaint>>,
    requires_source_paint: &mut bool,
    operands: &ContentOperandArena<'_>,
    is_stroke: bool,
    is_extended: bool,
) {
    let slice = operands.as_slice();
    let all_numeric = !slice.is_empty()
        && slice
            .iter()
            .all(|v| matches!(v, ContentOperand::Int(_) | ContentOperand::Real(_)));
    if !all_numeric || cs.is_unsupported_or_pattern() {
        *rgb = [0.0, 0.0, 0.0];
        *requires_source_paint = true;
        *paint = None;
        return;
    }
    let mut stack_nums = [0.0_f32; 8];
    let mut heap_nums = Vec::new();
    let nums: &[f32] = if slice.len() <= stack_nums.len() {
        for (dst, src) in stack_nums.iter_mut().zip(slice.iter()) {
            *dst = src.as_f32().unwrap_or(0.0);
        }
        &stack_nums[..slice.len()]
    } else {
        heap_nums.reserve(slice.len());
        for src in slice {
            heap_nums.push(src.as_f32().unwrap_or(0.0));
        }
        &heap_nums
    };
    if let Some(converted) = color_components_to_srgb(nums, cs) {
        *rgb = converted;
        *requires_source_paint = false;
        let components = if slice.len() <= 4 {
            let mut values = [PaintNumber::Int(0); 4];
            for (dst, &src) in values.iter_mut().zip(slice.iter()) {
                *dst = paint_number_from_operand(src);
            }
            PaintComponents::Inline {
                len: slice.len() as u8,
                values,
            }
        } else {
            let values: Vec<PaintNumber> = slice
                .iter()
                .copied()
                .map(paint_number_from_operand)
                .collect();
            PaintComponents::Heap(Arc::from(values))
        };
        *paint = Some(Arc::new(PdfPaint::Named {
            color_space_name: Arc::clone(cs_name),
            components: Some(NamedPaintComponents {
                is_stroke,
                is_extended,
                components,
            }),
        }));
    } else {
        *rgb = [0.0, 0.0, 0.0];
        *requires_source_paint = true;
        *paint = None;
    }
}

/// Decodes raw `Tj`/`TJ`/`'`/`"` operands into exact `OriginalGlyphToken`s using the font's
/// 4-tier PDF width table (`Type0 /W`, `Simple /Widths`, embedded `hmtx`, Standard-14 AFM),
/// reusing caller-supplied scratch buffers across operators.
#[allow(clippy::too_many_arguments)]
fn decode_show_operands_with_tokens(
    op: &[u8],
    operands: &ContentOperandArena<'_>,
    font: Option<&PdfFontHandle>,
    font_atlas: &FontAtlas,
    font_key: &str,
    font_size_pt: f32,
    horiz_scale: f32,
    char_spacing: f32,
    word_spacing: f32,
    out: &mut String,
    tokens: &mut Vec<OriginalGlyphToken>,
) -> f32 {
    out.clear();
    tokens.clear();
    let mut cursor_tx = 0.0f32;
    let mut char_cursor = 0usize;
    let mut pending_vis_deficit_1000 = 0.0f32;

    let is_zero_width_combining = |c: char| -> bool {
        matches!(
            c,
            '\u{0300}'..='\u{036F}'
                | '\u{1AB0}'..='\u{1AFF}'
                | '\u{1DC0}'..='\u{1DFF}'
                | '\u{20D0}'..='\u{20FF}'
                | '\u{FE20}'..='\u{FE2F}'
                | '\u{200B}'..='\u{200F}'
                | '\u{FEFF}'
        )
    };

    let push_raw_bytes = |raw: &[u8],
                          out: &mut String,
                          tokens: &mut Vec<OriginalGlyphToken>,
                          cursor_tx: &mut f32,
                          char_cursor: &mut usize,
                          pending_vis_deficit_1000: &mut f32| {
        if let Some(f) = font {
            f.for_each_decoded_stream_unit(raw, |unit| {
                let extra_ws = if unit.raw_bytes == [0x20] {
                    word_spacing
                } else {
                    0.0
                };
                let adv = ((unit.pdf_width_1000 / 1000.0) * font_size_pt + char_spacing + extra_ws)
                    * horiz_scale;
                let char_len = unit.unicode.chars().count();
                let is_non_ws_spacing = !unit.unicode.is_empty()
                    && !unit
                        .unicode
                        .chars()
                        .all(|c| c.is_whitespace() || is_zero_width_combining(c));
                *pending_vis_deficit_1000 =
                    if is_non_ws_spacing && unit.visual_width_1000 > unit.pdf_width_1000 + 1.0 {
                        unit.visual_width_1000 - unit.pdf_width_1000
                    } else {
                        0.0
                    };
                out.push_str(unit.unicode.as_str());
                tokens.push(OriginalGlyphToken {
                    char_index: *char_cursor,
                    op_span_index: 0,
                    text: unit.unicode,
                    raw_bytes: GlyphBytes::from_slice(unit.raw_bytes),
                    raw_code: unit.raw_code,
                    tx_before: *cursor_tx,
                    tx_advance: adv,
                    pdf_width_1000: unit.pdf_width_1000,
                    tj_adjust_1000: 0.0,
                    display_only: unit.is_placeholder,
                });
                *cursor_tx += adv;
                *char_cursor += char_len;
            });
        } else {
            for &b in raw {
                let normalized = match b {
                    b'\t' => Some('\t'),
                    b'\n' => Some('\n'),
                    _ => decode_winansi_opt(b),
                };
                let Some(ch) = normalized else {
                    continue;
                };
                let w1000 = font_atlas.pdf_width_1000(font_key, ch);
                let extra_ws = if b == 0x20 { word_spacing } else { 0.0 };
                let adv = ((w1000 / 1000.0) * font_size_pt + char_spacing + extra_ws) * horiz_scale;
                *pending_vis_deficit_1000 = 0.0;
                tokens.push(OriginalGlyphToken {
                    char_index: *char_cursor,
                    op_span_index: 0,
                    text: GlyphText::from_char(ch),
                    raw_bytes: GlyphBytes::from_byte(b),
                    raw_code: b as u32,
                    tx_before: *cursor_tx,
                    tx_advance: adv,
                    pdf_width_1000: w1000,
                    tj_adjust_1000: 0.0,
                    display_only: false,
                });
                out.push(ch);
                *cursor_tx += adv;
                *char_cursor += 1;
            }
        }
    };

    match op {
        b"TJ" => {
            if let Some(arr) = operands.last().and_then(|v| operands.as_array(v)) {
                for &item in arr {
                    match item {
                        ContentOperand::Str(b) => {
                            push_raw_bytes(
                                operands.resolve_bytes(b),
                                out,
                                tokens,
                                &mut cursor_tx,
                                &mut char_cursor,
                                &mut pending_vis_deficit_1000,
                            );
                        }
                        ContentOperand::Int(adj) => {
                            let adj_f = adj as f32;
                            apply_tj_adjustment(
                                adj_f,
                                font_size_pt,
                                horiz_scale,
                                out,
                                tokens,
                                &mut cursor_tx,
                                &mut char_cursor,
                                &mut pending_vis_deficit_1000,
                            );
                        }
                        ContentOperand::Real(adj) => {
                            let adj_f = adj as f32;
                            apply_tj_adjustment(
                                adj_f,
                                font_size_pt,
                                horiz_scale,
                                out,
                                tokens,
                                &mut cursor_tx,
                                &mut char_cursor,
                                &mut pending_vis_deficit_1000,
                            );
                        }
                        _ => {}
                    }
                }
            }
        }
        _ => {
            if let Some(b) = operands.last().and_then(|v| operands.as_bytes(v)) {
                push_raw_bytes(
                    b,
                    out,
                    tokens,
                    &mut cursor_tx,
                    &mut char_cursor,
                    &mut pending_vis_deficit_1000,
                );
            }
        }
    }

    cursor_tx
}

#[allow(clippy::too_many_arguments)]
fn apply_tj_adjustment(
    adj_f: f32,
    font_size_pt: f32,
    horiz_scale: f32,
    out: &mut String,
    tokens: &mut Vec<OriginalGlyphToken>,
    cursor_tx: &mut f32,
    char_cursor: &mut usize,
    pending_vis_deficit_1000: &mut f32,
) {
    // First credit any negative TJ shift needed to finish crossing a zero/understated-width
    // glyph (such as Microsoft Word `/Widths[code] == 0` placeholders) before classifying the
    // remainder as kerning or a synthetic word space.
    let mut residual_adj_f = adj_f;
    if adj_f < 0.0 && *pending_vis_deficit_1000 > 0.0 {
        let absorbed = (-adj_f).min(*pending_vis_deficit_1000);
        *pending_vis_deficit_1000 = (*pending_vis_deficit_1000 - absorbed).max(0.0);
        let comp_tx = (absorbed / 1000.0) * font_size_pt * horiz_scale;
        if let Some(last) = tokens.last_mut() {
            last.tj_adjust_1000 -= absorbed;
            last.tx_advance += comp_tx;
        }
        *cursor_tx += comp_tx;
        residual_adj_f = adj_f + absorbed;
        if residual_adj_f.abs() <= 1e-4 {
            return;
        }
    }

    let delta_tx = (-residual_adj_f / 1000.0) * font_size_pt * horiz_scale;
    // Synthesize a space token only for true word-gap TJ jumps after visible text
    let needs_space = !out.is_empty() && residual_adj_f <= -220.0 && !out.ends_with(' ');
    if needs_space {
        *pending_vis_deficit_1000 = 0.0;
        tokens.push(OriginalGlyphToken {
            char_index: *char_cursor,
            op_span_index: 0,
            text: GlyphText::from_char(' '),
            raw_bytes: GlyphBytes::empty(),
            raw_code: 0,
            tx_before: *cursor_tx,
            tx_advance: delta_tx,
            pdf_width_1000: 0.0,
            tj_adjust_1000: residual_adj_f,
            display_only: false,
        });
        out.push(' ');
        *char_cursor += 1;
    } else if let Some(last) = tokens.last_mut() {
        last.tj_adjust_1000 += residual_adj_f;
        last.tx_advance += delta_tx;
    }
    *cursor_tx += delta_tx;
}

pub(crate) fn read_operator<'a>(bytes: &'a [u8], pos: &mut usize) -> &'a [u8] {
    let start = *pos;
    while *pos < bytes.len() && !is_pdf_ws(bytes[*pos]) && !is_pdf_delim(bytes[*pos]) {
        *pos += 1;
    }
    &bytes[start..*pos]
}

#[inline]
fn hypot_fast(x: f32, y: f32) -> f32 {
    if y == 0.0 {
        x.abs()
    } else if x == 0.0 {
        y.abs()
    } else {
        x.hypot(y)
    }
}

fn rgba_to_argb(r: f32, g: f32, b: f32, a: f32) -> u32 {
    let aa = (a.clamp(0.0, 1.0) * 255.0).round() as u32;
    let rr = (r.clamp(0.0, 1.0) * 255.0).round() as u32;
    let gg = (g.clamp(0.0, 1.0) * 255.0).round() as u32;
    let bb = (b.clamp(0.0, 1.0) * 255.0).round() as u32;
    (aa << 24) | (rr << 16) | (gg << 8) | bb
}

/// Captures near-vertical stroked segments and thin tall filled divider rules (table cell
/// separators and column borders) so multi-span line grouping never merges across column walls.
fn collect_vertical_dividers(
    ops: &[OutlineOp],
    is_stroke: bool,
    is_fill: bool,
    out: &mut Vec<VerticalDivider>,
) {
    if is_stroke {
        let mut sub_start: Option<(f32, f32)> = None;
        let mut cur: Option<(f32, f32)> = None;
        for &op in ops {
            match op {
                OutlineOp::MoveTo(x, y) => {
                    sub_start = Some((x, y));
                    cur = Some((x, y));
                }
                OutlineOp::LineTo(x, y) => {
                    if let Some((cx, cy)) = cur {
                        if (x - cx).abs() <= 2.0 && (y - cy).abs() >= 8.0 {
                            out.push(VerticalDivider {
                                x_vis: 0.5 * (cx + x),
                                top_vis: cy.min(y),
                                bottom_vis: cy.max(y),
                            });
                        }
                    }
                    cur = Some((x, y));
                }
                OutlineOp::QuadTo(_, _, x, y) | OutlineOp::CubicTo(_, _, _, _, x, y) => {
                    cur = Some((x, y));
                }
                OutlineOp::Close => {
                    if let (Some((cx, cy)), Some((sx, sy))) = (cur, sub_start) {
                        if (sx - cx).abs() <= 2.0 && (sy - cy).abs() >= 8.0 {
                            out.push(VerticalDivider {
                                x_vis: 0.5 * (cx + sx),
                                top_vis: cy.min(sy),
                                bottom_vis: cy.max(sy),
                            });
                        }
                    }
                    cur = sub_start;
                }
            }
        }
    }

    if is_fill {
        if let Some(r) = outline_ops_bbox(ops) {
            let w = (r.right - r.left).abs();
            let h = (r.bottom - r.top).abs();
            if w <= 3.0 && h >= 8.0 {
                out.push(VerticalDivider {
                    x_vis: 0.5 * (r.left + r.right),
                    top_vis: r.top,
                    bottom_vis: r.bottom,
                });
            }
        }
    }
}

#[derive(Debug, Clone, Copy)]
struct FragmentGeom {
    start_x: f32,
    start_y: f32,
    end_x: f32,
    end_y: f32,
    /// Unit vector along the visual baseline direction.
    dir_x: f32,
    dir_y: f32,
    angle_deg: f32,
    eff_size: f32,
    clip_bbox: Option<PdfRect>,
    is_whitespace: bool,
}

#[allow(clippy::too_many_arguments)]
fn compute_fragment_geom(
    ts: &TextStateSnapshot,
    text_matrix_before: PdfMatrix,
    text_matrix_after: PdfMatrix,
    ctm_before: PdfMatrix,
    page_crop_box: [f32; 4],
    page_rotate_deg: i32,
    runs: &[StyledTextRun],
    clip_bbox: Option<PdfRect>,
    text: &str,
) -> FragmentGeom {
    let horiz_scale = (ts.horiz_scale_pct / 100.0).max(0.05);
    let font_mat = PdfMatrix {
        a: ts.font_size_pt * horiz_scale,
        b: 0.0,
        c: 0.0,
        d: ts.font_size_pt,
        e: 0.0,
        f: ts.text_rise,
    };
    let comb_start = text_matrix_before.concat(ctm_before);
    let comb_end = text_matrix_after.concat(ctm_before);
    let trm_start = font_mat.concat(comb_start);
    let (start_x, start_y) =
        pdf_point_to_visual(trm_start.e, trm_start.f, page_crop_box, page_rotate_deg);
    let (end_pdf_x, end_pdf_y) = comb_end.transform_point(0.0, ts.text_rise);
    let (end_x, end_y) = pdf_point_to_visual(end_pdf_x, end_pdf_y, page_crop_box, page_rotate_deg);

    // Direction along the baseline in visual coordinates using unit step +1 along text X axis
    let (unit_pdf_x, unit_pdf_y) = comb_start.transform_point(1.0, ts.text_rise);
    let (unit_vx, unit_vy) =
        pdf_point_to_visual(unit_pdf_x, unit_pdf_y, page_crop_box, page_rotate_deg);
    let dx = unit_vx - start_x;
    let dy = unit_vy - start_y;
    let len = dx.hypot(dy).max(1e-5);
    let dir_x = dx / len;
    let dir_y = dy / len;
    let angle_deg = dir_y.atan2(dir_x).to_degrees();
    let eff_size = runs
        .first()
        .map(|r| r.font_size_pt)
        .unwrap_or_else(|| trm_start.c.hypot(trm_start.d))
        .max(1.0);

    FragmentGeom {
        start_x,
        start_y,
        end_x,
        end_y,
        dir_x,
        dir_y,
        angle_deg,
        eff_size,
        clip_bbox,
        is_whitespace: text.trim().is_empty(),
    }
}

fn fragment_geom_without_clip(tf: &TextFrameNode) -> FragmentGeom {
    compute_fragment_geom(
        &tf.text_state_after,
        tf.text_matrix_before,
        tf.text_matrix_after,
        tf.ctm_before,
        tf.page_crop_box,
        tf.page_rotate_deg,
        &tf.runs,
        None,
        &tf.text,
    )
}

fn raw_fragment_geom(frag: &RawTextFragment) -> FragmentGeom {
    compute_fragment_geom(
        &frag.text_state_after,
        frag.text_matrix_before,
        frag.text_matrix_after,
        frag.ctm_before,
        frag.page_crop_box,
        frag.page_rotate_deg,
        &frag.runs,
        frag.clip_bbox,
        &frag.text,
    )
}

fn angle_diff_deg(a: f32, b: f32) -> f32 {
    let mut d = (a - b) % 360.0;
    if d > 180.0 {
        d -= 360.0;
    } else if d < -180.0 {
        d += 360.0;
    }
    d.abs()
}

fn space_width_visual_pt(font_key: &str, eff_size: f32, font_atlas: &FontAtlas) -> f32 {
    let w = (font_atlas.space_width_1000(font_key) / 1000.0) * eff_size;
    w.clamp(eff_size * 0.18, eff_size * 0.55)
}

fn clips_block_merge(
    clip_a: Option<PdfRect>,
    clip_b: Option<PdfRect>,
    a_right: f32,
    b_left: f32,
    page_width_pt: f32,
) -> bool {
    let narrow_limit = page_width_pt * 0.85;
    let a_narrow = clip_a.filter(|c| c.width() > 0.5 && c.width() < narrow_limit);
    let b_narrow = clip_b.filter(|c| c.width() > 0.5 && c.width() < narrow_limit);

    if let (Some(ca), Some(cb)) = (a_narrow, b_narrow) {
        let overlap_w = ca.right.min(cb.right) - ca.left.max(cb.left);
        if overlap_w <= 0.5 {
            return true;
        }
    }
    if let Some(ca) = a_narrow {
        if b_left >= ca.right - 0.5 || a_right <= ca.left + 0.5 {
            return true;
        }
    }
    if let Some(cb) = b_narrow {
        if a_right <= cb.left + 0.5 || b_left >= cb.right - 0.5 {
            return true;
        }
    }
    false
}

fn dividers_block_merge(
    a_right: f32,
    b_left: f32,
    line_top: f32,
    line_bottom: f32,
    vertical_dividers: &[VerticalDivider],
) -> bool {
    let x_lo = a_right - 1.5;
    let x_hi = b_left + 1.5;
    vertical_dividers.iter().any(|div| {
        div.x_vis >= x_lo
            && div.x_vis <= x_hi
            && div.bottom_vis >= line_top
            && div.top_vis <= line_bottom
    })
}

fn is_list_prefix_text(text: &str) -> bool {
    matches!(
        crate::text::list_marker::classify_standalone_list_marker(text),
        Some(
            crate::text::list_marker::ListMarkerKind::ExplicitBullet
                | crate::text::list_marker::ListMarkerKind::DelimitedMarker
        )
    )
}

fn barriers_block_pair(
    prev_tf: &RawTextFragment,
    prev_g: &FragmentGeom,
    cand_tf: &RawTextFragment,
    cand_g: &FragmentGeom,
    vertical_dividers: &[VerticalDivider],
    page_width_pt: f32,
) -> bool {
    if prev_g.angle_deg.abs() > 2.5 {
        return false;
    }
    let a_right = prev_g.end_x.max(prev_tf.bounds_pt.right);
    let b_left = cand_g.start_x.min(cand_tf.bounds_pt.left);
    if clips_block_merge(
        prev_g.clip_bbox,
        cand_g.clip_bbox,
        a_right,
        b_left,
        page_width_pt,
    ) {
        return true;
    }
    let line_top = prev_tf.bounds_pt.top.min(cand_tf.bounds_pt.top);
    let line_bottom = prev_tf.bounds_pt.bottom.max(cand_tf.bounds_pt.bottom);
    dividers_block_merge(a_right, b_left, line_top, line_bottom, vertical_dividers)
}

#[derive(Debug, Clone, Copy)]
struct ProjectedFragment {
    child_idx: usize,
    geom: FragmentGeom,
    along_start: f32,
    along_end: f32,
    perp: f32,
    weight: f32,
}

struct BaselineBand {
    initial_perp: f32,
    primary_perp: f32,
    primary_fs: f32,
    primary_weight: f32,
    frags: Vec<ProjectedFragment>,
    ws_frags: Vec<ProjectedFragment>,
}

impl BaselineBand {
    fn new(first: ProjectedFragment) -> Self {
        Self {
            initial_perp: first.perp,
            primary_perp: first.perp,
            primary_fs: first.geom.eff_size,
            primary_weight: first.weight,
            frags: vec![first],
            ws_frags: Vec::new(),
        }
    }

    fn push_primary(&mut self, frag: ProjectedFragment) {
        let total_w = self.primary_weight + frag.weight;
        if total_w > 1e-4 {
            self.primary_perp =
                (self.primary_perp * self.primary_weight + frag.perp * frag.weight) / total_w;
            if frag.geom.eff_size >= self.primary_fs * 0.85 {
                self.primary_fs = (self.primary_fs * self.primary_weight
                    + frag.geom.eff_size * frag.weight)
                    / total_w;
            }
            self.primary_weight = total_w;
        }
        self.frags.push(frag);
    }
}

fn is_superscript_or_subscript(frag: &ProjectedFragment, band_primary_fs: f32) -> bool {
    let fs = frag.geom.eff_size;
    fs < band_primary_fs * 0.85 && band_primary_fs / fs.max(1.0) <= 2.4
}

fn band_prefix_is_list_marker(
    band: &BaselineBand,
    gi: usize,
    children: &[ParsedRawChild],
    raw_text_fragments: &[RawTextFragment],
) -> bool {
    // Walk backwards from `gi` while adjacent fragments have tiny/zero gap (e.g. "1" + "." or "(" + "1" + ")")
    let mut start = gi;
    let mut count = 1usize;
    while start > 0 && count < 4 {
        let gap = band.frags[start].along_start - band.frags[start - 1].along_end;
        let min_fs = band.frags[start]
            .geom
            .eff_size
            .min(band.frags[start - 1].geom.eff_size)
            .max(1.0);
        if gap > (min_fs * 0.35).max(3.0) {
            break;
        }
        start -= 1;
        count += 1;
    }
    let mut combined = String::new();
    for f in &band.frags[start..=gi] {
        if let ParsedRawChild::Text(frag_idx) = children[f.child_idx] {
            combined.push_str(raw_text_fragments[frag_idx].text.trim());
        }
    }
    is_list_prefix_text(&combined)
}

fn compute_band_gutter_flags(
    bands: &[BaselineBand],
    children: &[ParsedRawChild],
    raw_text_fragments: &[RawTextFragment],
) -> Vec<Vec<bool>> {
    let mut flags: Vec<Vec<bool>> = bands
        .iter()
        .map(|b| vec![false; b.frags.len().saturating_sub(1)])
        .collect();

    for (bi, band) in bands.iter().enumerate() {
        if band.frags.len() < 2 {
            continue;
        }
        // Precompute non-list gaps in this band to detect uniform justified spacing.
        let band_gaps: Vec<f32> = band
            .frags
            .windows(2)
            .map(|w| w[1].along_start - w[0].along_end)
            .collect();

        for (gi, pair) in band.frags.windows(2).enumerate() {
            let left_f = &pair[0];
            let right_f = &pair[1];
            let g_l = left_f.along_end;
            let g_r = right_f.along_start;
            let gap_w = g_r - g_l;
            if gap_w < 4.0 {
                continue;
            }

            let min_fs = left_f.geom.eff_size.min(right_f.geom.eff_size).max(1.0);
            let left_is_list = band_prefix_is_list_marker(band, gi, children, raw_text_fragments);
            let list_hang_limit = (min_fs * 1.8).max(16.0);
            let is_cand_list_hang = left_is_list && gap_w <= list_hang_limit;

            let max_step = (band.primary_fs * 4.5).max(56.0);
            let max_window = (band.primary_fs * 14.0).max(180.0);

            let mut ch_l = g_l;
            let mut ch_r = g_r;
            let mut supporting = 1usize;
            let mut aligned_edges = 1usize;
            let mut both_edges_aligned = 1usize;

            // Scan upward and downward from band `bi`
            for dir in [-1isize, 1isize] {
                let mut prev_perp = band.primary_perp;
                let mut skipped_single_side = 0usize;
                let mut cur = bi as isize + dir;
                while cur >= 0 && (cur as usize) < bands.len() {
                    let nb = &bands[cur as usize];
                    let step = (nb.primary_perp - prev_perp).abs();
                    let dist = (nb.primary_perp - band.primary_perp).abs();
                    if step > max_step || dist > max_window {
                        break;
                    }
                    // Check if any fragment in `nb` crosses the interior of [ch_l, ch_r].
                    let crosses = nb
                        .frags
                        .iter()
                        .any(|f| f.along_start < ch_l + 0.5 && f.along_end > ch_r - 0.5);
                    if crosses {
                        break;
                    }
                    // Check if `nb` has a matching gap spanning [ch_l, ch_r] with text on both sides.
                    let mut matched_gap: Option<(f32, f32, bool)> = None;
                    for (nb_gi, nb_pair) in nb.frags.windows(2).enumerate() {
                        let nl = nb_pair[0].along_end;
                        let nr = nb_pair[1].along_start;
                        let new_l = ch_l.max(nl);
                        let new_r = ch_r.min(nr);
                        if new_r - new_l >= 3.5 {
                            let nb_min_fs = nb_pair[0]
                                .geom
                                .eff_size
                                .min(nb_pair[1].geom.eff_size)
                                .max(1.0);
                            let nb_left_list =
                                band_prefix_is_list_marker(nb, nb_gi, children, raw_text_fragments);
                            let nb_is_list_hang =
                                nb_left_list && (nr - nl) <= (nb_min_fs * 1.8).max(16.0);
                            matched_gap = Some((nl, nr, nb_is_list_hang));
                            break;
                        }
                    }

                    if let Some((nl, nr, nb_is_list_hang)) = matched_gap {
                        if !(is_cand_list_hang && nb_is_list_hang) {
                            ch_l = ch_l.max(nl);
                            ch_r = ch_r.min(nr);
                            supporting += 1;
                            let l_align = (nl - g_l).abs() <= 3.5;
                            let r_align = (nr - g_r).abs() <= 3.5;
                            if l_align || r_align {
                                aligned_edges += 1;
                            }
                            if (nl - g_l).abs() <= 2.0 && (nr - g_r).abs() <= 2.0 {
                                both_edges_aligned += 1;
                            }
                            prev_perp = nb.primary_perp;
                            skipped_single_side = 0;
                        } else {
                            // List-prefix hang gaps aligned vertically are NOT column gutters.
                            prev_perp = nb.primary_perp;
                        }
                    } else {
                        // Single-sided line (e.g., short last line of a column); allow at most 1 skip.
                        let overlaps_channel = nb
                            .frags
                            .iter()
                            .any(|f| f.along_end > ch_l + 0.5 && f.along_start < ch_r - 0.5);
                        if overlaps_channel || skipped_single_side >= 1 {
                            break;
                        }
                        skipped_single_side += 1;
                    }
                    cur += dir;
                }
            }

            if supporting < 2 {
                continue;
            }
            let ch_w = ch_r - ch_l;

            // Check if this band has uniform justified inter-word gaps so a coincidental
            // 2-line river inside a justified paragraph is not mistaken for a column gutter.
            let mut other_similar_gaps = 0usize;
            for (oj, &og) in band_gaps.iter().enumerate() {
                if oj != gi && og >= 3.5 && og >= gap_w * 0.65 && og <= gap_w * 1.35 {
                    other_similar_gaps += 1;
                }
            }

            let is_wide_gutter = ch_w >= (min_fs * 1.35).max(11.0);
            let is_deep_gutter = supporting >= 3 && ch_w >= (min_fs * 0.75).max(4.5);
            let is_tight_aligned_gutter =
                supporting >= 2 && both_edges_aligned >= 2 && ch_w >= (min_fs * 1.1).max(6.0);
            let is_aligned_non_justified = supporting >= 2
                && aligned_edges >= 2
                && ch_w >= (min_fs * 0.85).max(5.5)
                && other_similar_gaps < 2;

            if is_wide_gutter
                || is_deep_gutter
                || is_tight_aligned_gutter
                || is_aligned_non_justified
            {
                // Do not flag a narrow list-prefix hang gap as a column gutter unless it is wide.
                if !is_cand_list_hang || is_wide_gutter {
                    flags[bi][gi] = true;
                }
            }
        }
    }

    flags
}

fn finalize_unclustered_children(
    children: Vec<ParsedRawChild>,
    raw_text_fragments: Vec<RawTextFragment>,
    prefix: &str,
) -> Vec<ParsedChild> {
    let mut frags_iter = raw_text_fragments.into_iter().enumerate();
    children
        .into_iter()
        .map(|child| match child {
            ParsedRawChild::Text(frag_idx) => {
                let (actual_idx, frag) = frags_iter
                    .next()
                    .expect("ParsedRawChild::Text index must match raw_text_fragments");
                debug_assert_eq!(actual_idx, frag_idx);
                ParsedChild::Text(Box::new(frag.into_staged_text_frame(prefix)))
            }
            ParsedRawChild::Other(other) => ParsedChild::Other(other),
        })
        .collect()
}

/// Clusters same-baseline `RawTextFragment`s into atomic multi-span visual lines
/// owning an ordered `op_spans: Vec<TextOpSpan>`, using geometric baseline-band clustering,
/// superscript/subscript tolerance, a lightweight multi-line vertical gutter map, and
/// adaptive context-aware gap limits while strictly preserving table cell clip walls,
/// vertical column dividers, rotated text, and multi-column gutters.
fn cluster_text_fragments_into_lines(
    children: Vec<ParsedRawChild>,
    raw_text_fragments: Vec<RawTextFragment>,
    prefix: &str,
    vertical_dividers: &[VerticalDivider],
    page_width_pt: f32,
    font_atlas: &FontAtlas,
) -> Vec<ParsedChild> {
    let mut non_ws_frags: Vec<(usize, FragmentGeom)> = Vec::new();
    let mut ws_frags: Vec<(usize, FragmentGeom)> = Vec::new();
    let mut cached_geoms: Vec<Option<FragmentGeom>> = vec![None; children.len()];
    for (idx, child) in children.iter().enumerate() {
        if let ParsedRawChild::Text(frag_idx) = child {
            let geom = raw_fragment_geom(&raw_text_fragments[*frag_idx]);
            cached_geoms[idx] = Some(geom);
            if geom.is_whitespace {
                ws_frags.push((idx, geom));
            } else {
                non_ws_frags.push((idx, geom));
            }
        }
    }
    if non_ws_frags.len() <= 1 && ws_frags.is_empty() {
        return finalize_unclustered_children(children, raw_text_fragments, prefix);
    }

    // 1. Partition non-whitespace fragments into orientation-matched buckets (within 2.5 deg).
    struct OrientationBucket {
        dir_x: f32,
        dir_y: f32,
        angle_deg: f32,
        frags: Vec<(usize, FragmentGeom)>,
        ws: Vec<(usize, FragmentGeom)>,
    }

    let mut buckets: Vec<OrientationBucket> = Vec::new();
    for (idx, geom) in non_ws_frags {
        if let Some(bucket) = buckets
            .iter_mut()
            .find(|b| angle_diff_deg(b.angle_deg, geom.angle_deg) <= 2.5)
        {
            bucket.frags.push((idx, geom));
        } else {
            buckets.push(OrientationBucket {
                dir_x: geom.dir_x,
                dir_y: geom.dir_y,
                angle_deg: geom.angle_deg,
                frags: vec![(idx, geom)],
                ws: Vec::new(),
            });
        }
    }
    for (idx, geom) in ws_frags {
        if let Some(bucket) = buckets
            .iter_mut()
            .find(|b| angle_diff_deg(b.angle_deg, geom.angle_deg) <= 2.5)
        {
            bucket.ws.push((idx, geom));
        }
    }

    let mut clusters: Vec<Vec<usize>> = Vec::new();

    for bucket in buckets {
        let dir_x = bucket.dir_x;
        let dir_y = bucket.dir_y;

        let project = |idx: usize, geom: FragmentGeom| -> ProjectedFragment {
            let along_start = geom.start_x * dir_x + geom.start_y * dir_y;
            let along_end = geom.end_x * dir_x + geom.end_y * dir_y;
            let perp = -geom.start_x * dir_y + geom.start_y * dir_x;
            let weight = (along_end - along_start).abs().max(geom.eff_size * 0.5);
            ProjectedFragment {
                child_idx: idx,
                geom,
                along_start: along_start.min(along_end),
                along_end: along_start.max(along_end),
                perp,
                weight,
            }
        };

        let mut projected: Vec<ProjectedFragment> = bucket
            .frags
            .into_iter()
            .map(|(idx, g)| project(idx, g))
            .collect();

        // 2. Pass 1: Group into primary baseline bands sorted by perpendicular coordinate.
        projected.sort_by(|a, b| {
            a.perp
                .total_cmp(&b.perp)
                .then_with(|| a.along_start.total_cmp(&b.along_start))
                .then_with(|| a.child_idx.cmp(&b.child_idx))
        });

        let mut bands: Vec<BaselineBand> = Vec::new();
        let mut max_drift = 0.0f32;
        for pf in projected {
            let max_tol_for_pf = (pf.geom.eff_size.max(1.0) * 0.35).max(2.0);
            let min_initial_perp = pf.perp - max_tol_for_pf - max_drift - 1e-3;
            let start_bi = bands.partition_point(|b| b.initial_perp < min_initial_perp);
            let mut best_band: Option<(usize, f32)> = None;
            for (bi, band) in bands.iter().enumerate().skip(start_bi) {
                let min_fs = band.primary_fs.min(pf.geom.eff_size).max(1.0);
                let max_fs = band.primary_fs.max(pf.geom.eff_size);
                if max_fs / min_fs > 1.85 {
                    continue;
                }
                let tol = (min_fs * 0.35).max(2.0);
                let d_perp = (pf.perp - band.primary_perp).abs();
                if d_perp <= tol && best_band.is_none_or(|(_, best_d)| d_perp < best_d) {
                    best_band = Some((bi, d_perp));
                }
            }
            if let Some((bi, _)) = best_band {
                bands[bi].push_primary(pf);
                max_drift = max_drift.max(bands[bi].primary_perp - bands[bi].initial_perp);
            } else {
                bands.push(BaselineBand::new(pf));
            }
        }

        // 3. Pass 2: Absorb smaller-font superscript/subscript bands into nearby primary bands
        //    when within relaxed vertical tolerance (<= 65% of primary font size) and tight
        //    horizontal proximity without vertical stacking overlap.
        let mut bands_by_perp: Vec<usize> = (0..bands.len()).collect();
        bands_by_perp.sort_by(|&a, &b| {
            bands[a]
                .primary_perp
                .total_cmp(&bands[b].primary_perp)
                .then_with(|| a.cmp(&b))
        });
        let max_primary_fs = bands.iter().map(|b| b.primary_fs).fold(0.0f32, f32::max);
        let mut absorbed_band = vec![false; bands.len()];
        for si in 0..bands.len() {
            if absorbed_band[si] || bands[si].frags.is_empty() {
                continue;
            }
            // Only consider small-font fragments (candidates for super/subscripts)
            let mut move_assignments: Vec<(usize, usize)> = Vec::new(); // (frag_pos, target_band)
            for (fi, cand) in bands[si].frags.iter().enumerate() {
                if cand.geom.eff_size >= max_primary_fs * 0.85 {
                    continue;
                }
                let max_d_perp = cand.geom.eff_size.max(1.0) * 1.56 + 1e-3;
                let lo = bands_by_perp
                    .partition_point(|&ti| bands[ti].primary_perp < cand.perp - max_d_perp);
                let hi = bands_by_perp
                    .partition_point(|&ti| bands[ti].primary_perp <= cand.perp + max_d_perp);
                let mut best_target: Option<(usize, f32)> = None;
                for &ti in &bands_by_perp[lo..hi] {
                    if ti == si || absorbed_band[ti] {
                        continue;
                    }
                    let target = &bands[ti];
                    if !is_superscript_or_subscript(cand, target.primary_fs) {
                        continue;
                    }
                    let d_perp = (cand.perp - target.primary_perp).abs();
                    if d_perp > target.primary_fs * 0.65 {
                        continue;
                    }
                    let min_fs = cand.geom.eff_size.min(target.primary_fs).max(1.0);
                    let tight_horiz_tol = (target.primary_fs * 0.5).max(4.0);
                    let mut closest_gap: Option<f32> = None;
                    let mut overlaps_existing = false;
                    for tf_frag in &target.frags {
                        // Reject vertical stacking (horizontal overlap beyond tiny kerning)
                        let overlap = cand.along_end.min(tf_frag.along_end)
                            - cand.along_start.max(tf_frag.along_start);
                        if overlap > min_fs * 0.35 {
                            overlaps_existing = true;
                            break;
                        }
                        let gap = if cand.along_start >= tf_frag.along_end - min_fs * 0.35 {
                            cand.along_start - tf_frag.along_end
                        } else if tf_frag.along_start >= cand.along_end - min_fs * 0.35 {
                            tf_frag.along_start - cand.along_end
                        } else {
                            continue;
                        };
                        if gap >= -min_fs * 0.35 && gap <= tight_horiz_tol {
                            let blocked =
                                match (&children[tf_frag.child_idx], &children[cand.child_idx]) {
                                    (
                                        &ParsedRawChild::Text(a_idx),
                                        &ParsedRawChild::Text(b_idx),
                                    ) => {
                                        let a_tf = &raw_text_fragments[a_idx];
                                        let b_tf = &raw_text_fragments[b_idx];
                                        if tf_frag.along_start <= cand.along_start {
                                            barriers_block_pair(
                                                a_tf,
                                                &tf_frag.geom,
                                                b_tf,
                                                &cand.geom,
                                                vertical_dividers,
                                                page_width_pt,
                                            )
                                        } else {
                                            barriers_block_pair(
                                                b_tf,
                                                &cand.geom,
                                                a_tf,
                                                &tf_frag.geom,
                                                vertical_dividers,
                                                page_width_pt,
                                            )
                                        }
                                    }
                                    _ => true,
                                };
                            if !blocked {
                                let abs_gap = gap.abs();
                                if closest_gap.is_none_or(|best| abs_gap < best) {
                                    closest_gap = Some(abs_gap);
                                }
                            }
                        }
                    }
                    if !overlaps_existing {
                        if let Some(g) = closest_gap {
                            let score = g + d_perp * 0.25;
                            if best_target.is_none_or(|(best_ti, bs)| {
                                score < bs || (score == bs && ti < best_ti)
                            }) {
                                best_target = Some((ti, score));
                            }
                        }
                    }
                }
                if let Some((ti, _)) = best_target {
                    move_assignments.push((fi, ti));
                }
            }
            if !move_assignments.is_empty() {
                // Move assigned fragments into their target bands (keep target's primary_perp/fs).
                let move_map: HashMap<usize, usize> = move_assignments.into_iter().collect();
                let mut remaining = Vec::new();
                let old_frags = std::mem::take(&mut bands[si].frags);
                for (fi, frag) in old_frags.into_iter().enumerate() {
                    if let Some(&ti) = move_map.get(&fi) {
                        bands[ti].frags.push(frag);
                    } else {
                        remaining.push(frag);
                    }
                }
                bands[si].frags = remaining;
                if bands[si].frags.is_empty() {
                    absorbed_band[si] = true;
                }
            }
        }
        bands.retain(|b| !b.frags.is_empty());

        // 4. Sort bands by perpendicular coordinate and fragments monotonically along reading axis.
        bands.sort_by(|a, b| a.primary_perp.total_cmp(&b.primary_perp));
        for band in &mut bands {
            band.frags.sort_by(|a, b| {
                a.along_start
                    .total_cmp(&b.along_start)
                    .then_with(|| a.along_end.total_cmp(&b.along_end))
                    .then_with(|| a.child_idx.cmp(&b.child_idx))
            });
        }

        // Attach whitespace-only fragments to matching bands for bridging.
        let max_ws_tol = bands
            .iter()
            .map(|b| (b.primary_fs * 0.45).max(2.5))
            .fold(2.5f32, f32::max);
        for (ws_idx, ws_geom) in bucket.ws {
            let ws_proj = project(ws_idx, ws_geom);
            let lo = bands.partition_point(|b| b.primary_perp < ws_proj.perp - max_ws_tol - 1e-3);
            let hi = bands.partition_point(|b| b.primary_perp <= ws_proj.perp + max_ws_tol + 1e-3);
            let mut best_band: Option<(usize, f32)> = None;
            for (bi, band) in bands.iter().enumerate().take(hi).skip(lo) {
                let tol = (band.primary_fs * 0.45).max(2.5);
                let d_perp = (ws_proj.perp - band.primary_perp).abs();
                if d_perp <= tol && best_band.is_none_or(|(_, bd)| d_perp < bd) {
                    best_band = Some((bi, d_perp));
                }
            }
            if let Some((bi, _)) = best_band {
                bands[bi].ws_frags.push(ws_proj);
            }
        }
        for band in &mut bands {
            band.ws_frags
                .sort_by(|a, b| a.along_start.total_cmp(&b.along_start));
        }

        // 5. Compute lightweight vertical gutter map across bands in this orientation.
        let gutter_flags = compute_band_gutter_flags(&bands, &children, &raw_text_fragments);

        // 6. Finalize horizontal merges within each band using adaptive context-aware gap limits.
        //    Reuse a single pair-gap scratch buffer across bands in this orientation bucket.
        let mut pair_hard_blocked: Vec<bool> = Vec::new();
        let mut pair_base_gap: Vec<f32> = Vec::new();
        let mut pair_justified_gap: Vec<f32> = Vec::new();
        let mut pair_along: Vec<f32> = Vec::new();
        let mut pair_is_script: Vec<bool> = Vec::new();
        let mut pair_in_justified_segment: Vec<bool> = Vec::new();
        let mut ws_used: Vec<bool> = Vec::new();

        for (bi, band) in bands.iter().enumerate() {
            if band.frags.is_empty() {
                continue;
            }
            let n = band.frags.len();
            let gap_count = n.saturating_sub(1);

            // Precompute hard-barrier & gutter-free segments to identify justified lines.
            pair_hard_blocked.clear();
            pair_hard_blocked.resize(gap_count, false);
            pair_base_gap.clear();
            pair_base_gap.resize(gap_count, 0.0f32);
            pair_justified_gap.clear();
            pair_justified_gap.resize(gap_count, 0.0f32);
            pair_along.clear();
            pair_along.resize(gap_count, 0.0f32);
            pair_is_script.clear();
            pair_is_script.resize(gap_count, false);

            for gi in 0..gap_count {
                let prev = &band.frags[gi];
                let cand = &band.frags[gi + 1];
                let (&ParsedRawChild::Text(prev_frag_idx), &ParsedRawChild::Text(cand_frag_idx)) =
                    (&children[prev.child_idx], &children[cand.child_idx])
                else {
                    pair_hard_blocked[gi] = true;
                    continue;
                };
                let prev_tf = &raw_text_fragments[prev_frag_idx];
                let cand_tf = &raw_text_fragments[cand_frag_idx];

                let min_fs = prev.geom.eff_size.min(cand.geom.eff_size).max(1.0);
                let max_fs = prev.geom.eff_size.max(cand.geom.eff_size);
                let is_script = is_superscript_or_subscript(prev, band.primary_fs)
                    || is_superscript_or_subscript(cand, band.primary_fs);
                pair_is_script[gi] = is_script;

                if angle_diff_deg(prev.geom.angle_deg, cand.geom.angle_deg) > 2.5 {
                    pair_hard_blocked[gi] = true;
                    continue;
                }
                if !is_script && max_fs / min_fs > 1.85 {
                    pair_hard_blocked[gi] = true;
                    continue;
                }
                if is_script && max_fs / min_fs > 2.4 {
                    pair_hard_blocked[gi] = true;
                    continue;
                }

                let along = cand.along_start - prev.along_end;
                pair_along[gi] = along;
                if along < -min_fs * 0.35 {
                    pair_hard_blocked[gi] = true;
                    continue;
                }

                if !is_script {
                    let perp_tol = (min_fs * 0.35).max(2.0);
                    if (cand.perp - prev.perp).abs() > perp_tol
                        && (cand.perp - band.primary_perp).abs() > perp_tol
                    {
                        pair_hard_blocked[gi] = true;
                        continue;
                    }
                } else if (cand.perp - band.primary_perp).abs() > band.primary_fs * 0.65
                    || (prev.perp - band.primary_perp).abs() > band.primary_fs * 0.65
                {
                    pair_hard_blocked[gi] = true;
                    continue;
                }

                if barriers_block_pair(
                    prev_tf,
                    &prev.geom,
                    cand_tf,
                    &cand.geom,
                    vertical_dividers,
                    page_width_pt,
                ) {
                    pair_hard_blocked[gi] = true;
                    continue;
                }

                let font_key = prev_tf
                    .runs
                    .last()
                    .map(|r| r.font_key.as_ref())
                    .unwrap_or(prev_tf.text_state_after.font_key.as_ref());
                let eff_gap_fs = if is_script { band.primary_fs } else { min_fs };
                let space_w = space_width_visual_pt(font_key, eff_gap_fs, font_atlas);
                pair_base_gap[gi] = (space_w * 1.85).max(eff_gap_fs * 0.72);
                pair_justified_gap[gi] = (space_w * 4.5).max(eff_gap_fs * 1.8);
            }

            // Identify justified segments (runs of gaps not blocked by hard barriers or gutters
            // that contain >= 2 stretched inter-word gaps within the justified limit).
            pair_in_justified_segment.clear();
            pair_in_justified_segment.resize(gap_count, false);
            let mut seg_start = 0usize;
            while seg_start < gap_count {
                while seg_start < gap_count
                    && (pair_hard_blocked[seg_start] || gutter_flags[bi][seg_start])
                {
                    seg_start += 1;
                }
                let mut seg_end = seg_start;
                while seg_end < gap_count
                    && !pair_hard_blocked[seg_end]
                    && !gutter_flags[bi][seg_end]
                    && pair_along[seg_end] <= pair_justified_gap[seg_end]
                {
                    seg_end += 1;
                }
                if seg_end > seg_start {
                    let stretched_count = (seg_start..seg_end)
                        .filter(|&k| {
                            pair_along[k] > pair_base_gap[k] * 0.85
                                && pair_along[k] <= pair_justified_gap[k]
                        })
                        .count();
                    let seg_gaps = seg_end - seg_start;
                    if stretched_count >= 2 || (seg_gaps >= 2 && stretched_count >= 1) {
                        pair_in_justified_segment[seg_start..seg_end].fill(true);
                    }
                }
                seg_start = seg_end + 1;
            }

            // Walk fragments in reading order to form final clusters.
            let mut cur_cluster: Vec<usize> = vec![band.frags[0].child_idx];
            let mut cur_cluster_len_non_ws: usize = 1;
            ws_used.clear();
            ws_used.resize(band.ws_frags.len(), false);

            for gi in 0..n.saturating_sub(1) {
                let prev = &band.frags[gi];
                let cand = &band.frags[gi + 1];

                let mut can_join = false;
                if !pair_hard_blocked[gi] {
                    let along = pair_along[gi];
                    let base_max = pair_base_gap[gi];
                    let justified_max = pair_justified_gap[gi];
                    let crosses_gutter = gutter_flags[bi][gi];

                    let prev_is_list = cur_cluster_len_non_ws <= 4
                        && band_prefix_is_list_marker(band, gi, &children, &raw_text_fragments);

                    let min_fs = prev.geom.eff_size.min(cand.geom.eff_size).max(1.0);
                    let list_max = (min_fs * 1.8).max(16.0);

                    let max_gap = if prev_is_list && !crosses_gutter {
                        list_max.max(base_max)
                    } else if pair_is_script[gi] && !crosses_gutter {
                        (band.primary_fs * 0.55).max(base_max)
                    } else if pair_in_justified_segment[gi] && !crosses_gutter {
                        justified_max
                    } else {
                        base_max
                    };

                    if along <= max_gap {
                        can_join = true;
                    }
                }

                if can_join {
                    // Include any whitespace-only bridge fragments strictly between prev and cand.
                    let gap = pair_along[gi];
                    if gap >= 0.5 {
                        for (wi, ws) in band.ws_frags.iter().enumerate() {
                            if ws_used[wi] {
                                continue;
                            }
                            let ws_mid = 0.5 * (ws.along_start + ws.along_end);
                            if ws_mid >= prev.along_end - 0.5 && ws_mid <= cand.along_start + 0.5 {
                                ws_used[wi] = true;
                                cur_cluster.push(ws.child_idx);
                            }
                        }
                    }
                    cur_cluster.push(cand.child_idx);
                    cur_cluster_len_non_ws += 1;
                } else {
                    if cur_cluster.len() > 1 {
                        clusters.push(std::mem::take(&mut cur_cluster));
                    } else {
                        cur_cluster.clear();
                    }
                    cur_cluster.push(cand.child_idx);
                    cur_cluster_len_non_ws = 1;
                }
            }
            if cur_cluster.len() > 1 {
                clusters.push(cur_cluster);
            }
        }
    }

    if clusters.is_empty() {
        return finalize_unclustered_children(children, raw_text_fragments, prefix);
    }

    let mut frag_slots: Vec<Option<RawTextFragment>> =
        raw_text_fragments.into_iter().map(Some).collect();
    let mut replacement_at: HashMap<usize, ParsedChild> = HashMap::with_capacity(clusters.len());
    let mut absorbed: HashSet<usize> = HashSet::new();

    for cluster in clusters {
        let anchor_idx = cluster[0];
        let mut frags: Vec<(RawTextFragment, FragmentGeom)> = Vec::with_capacity(cluster.len());
        for &idx in &cluster {
            if let ParsedRawChild::Text(frag_idx) = children[idx] {
                if let Some(frag) = frag_slots[frag_idx].take() {
                    let geom = cached_geoms[idx].unwrap_or_else(|| raw_fragment_geom(&frag));
                    frags.push((frag, geom));
                }
            }
        }
        if frags.len() <= 1 {
            if let Some((frag, _)) = frags.into_iter().next() {
                if let ParsedRawChild::Text(frag_idx) = children[anchor_idx] {
                    frag_slots[frag_idx] = Some(frag);
                }
            }
            continue;
        }
        let merged = merge_cluster_into_node(frags, prefix, font_atlas);
        replacement_at.insert(anchor_idx, ParsedChild::Text(Box::new(merged)));
        for &idx in &cluster[1..] {
            absorbed.insert(idx);
        }
    }

    let mut out = Vec::with_capacity(children.len());
    for (idx, child) in children.into_iter().enumerate() {
        if absorbed.contains(&idx) {
            continue;
        }
        if let Some(merged) = replacement_at.remove(&idx) {
            out.push(merged);
        } else {
            match child {
                ParsedRawChild::Text(frag_idx) => {
                    if let Some(frag) = frag_slots[frag_idx].take() {
                        out.push(ParsedChild::Text(Box::new(
                            frag.into_staged_text_frame(prefix),
                        )));
                    }
                }
                ParsedRawChild::Other(other) => out.push(ParsedChild::Other(other)),
            }
        }
    }
    out
}

fn merge_cluster_into_node(
    frags: Vec<(RawTextFragment, FragmentGeom)>,
    prefix: &str,
    font_atlas: &FontAtlas,
) -> TextFrameNode {
    let mut total_text_bytes = frags.len();
    let mut total_runs = 0usize;
    let mut total_tokens = 0usize;
    let mut total_op_spans = 0usize;
    for (frag, _) in &frags {
        total_text_bytes += frag.text.len();
        total_runs += frag.runs.len();
        total_tokens += frag.original_tokens.len();
        total_op_spans += frag.op_spans.len();
    }

    let mut frags_iter = frags.into_iter();
    let (mut first_frag, first_geom) = frags_iter
        .next()
        .expect("merge_cluster_into_node requires at least one fragment");
    let mut union_bounds = first_frag.bounds_pt;
    let first_font_key = first_frag.text_state_after.font_key.clone();

    let first_text = std::mem::take(&mut first_frag.text);
    let first_runs = std::mem::take(&mut first_frag.runs);
    let first_tokens = std::mem::take(&mut first_frag.original_tokens);
    let first_op_spans =
        std::mem::replace(&mut first_frag.op_spans, StagedOpSpans::Many(Vec::new()));
    let first_tm_before = first_frag.text_matrix_before;
    let first_ctm_before = first_frag.ctm_before;

    let mut merged_op_spans = first_op_spans.into_vec_with_capacity(total_op_spans);
    let (
        mut merged_text,
        mut merged_char_len,
        mut merged_runs,
        mut merged_tokens,
        mut last_non_ws_geom,
        mut last_non_ws_span_idx,
        mut last_non_ws_end_tx,
        mut last_non_ws_scale_x,
    ) = if !first_geom.is_whitespace {
        let mut text = first_text;
        text.reserve(total_text_bytes.saturating_sub(text.len()));
        let char_len = text.chars().count();
        let runs = if first_runs.len() <= 1 {
            let mut r = first_runs;
            r.reserve(total_runs.saturating_sub(r.len()));
            r
        } else {
            let mut r = Vec::with_capacity(total_runs);
            for nr in first_runs {
                push_coalesced_run(&mut r, nr);
            }
            r
        };
        let mut tokens = first_tokens;
        tokens.reserve(total_tokens.saturating_sub(tokens.len()));
        let end_tx = tokens
            .last()
            .map(|t| t.tx_before + t.tx_advance)
            .unwrap_or(0.0);
        let span_idx = merged_op_spans.len().saturating_sub(1);
        let comb = first_tm_before.concat(first_ctm_before);
        let scale_x = hypot_fast(comb.a, comb.b).max(1e-4);
        (
            text,
            char_len,
            runs,
            tokens,
            Some(first_geom),
            span_idx,
            end_tx,
            scale_x,
        )
    } else {
        (
            String::with_capacity(total_text_bytes),
            0usize,
            Vec::with_capacity(total_runs),
            Vec::with_capacity(total_tokens),
            None,
            0usize,
            0.0f32,
            1.0f32,
        )
    };

    let mut process_frag = |text: String,
                            runs: Vec<StyledTextRun>,
                            tokens: Vec<OriginalGlyphToken>,
                            op_spans: StagedOpSpans,
                            bounds_pt: PdfRect,
                            text_matrix_before: PdfMatrix,
                            ctm_before: PdfMatrix,
                            geom: FragmentGeom| {
        let span_offset = merged_op_spans.len();
        op_spans.extend_into(&mut merged_op_spans);

        if geom.is_whitespace {
            // Absorb bridge whitespace into visible text only once between adjacent words
            if !merged_text.is_empty() && !merged_text.ends_with(char::is_whitespace) {
                let char_base = merged_char_len;
                let frag_char_count = text.chars().count();
                let ws_str = if frag_char_count == 1 {
                    text.as_str()
                } else {
                    " "
                };
                if frag_char_count == 1 {
                    for mut t in tokens {
                        t.char_index += char_base;
                        t.op_span_index += span_offset;
                        merged_tokens.push(t);
                    }
                } else if let Some(mut first_tok) = tokens.into_iter().next() {
                    first_tok.char_index = char_base;
                    first_tok.op_span_index += span_offset;
                    first_tok.text = GlyphText::from_char(' ');
                    merged_tokens.push(first_tok);
                }
                merged_text.push_str(ws_str);
                let ws_len = 1;
                merged_char_len += ws_len;
                if let Some(last_run) = merged_runs.last_mut() {
                    last_run.end_char += ws_len;
                } else if let Some(mut nr) = runs.into_iter().next() {
                    nr.start_char = char_base;
                    nr.end_char = char_base + ws_len;
                    push_coalesced_run(&mut merged_runs, nr);
                }
            }
            return;
        }

        // Insert a synthetic space when two non-whitespace runs have a true word-space gap
        // without an explicit whitespace show-op between them.
        if let Some(prev_g) = last_non_ws_geom {
            let needs_space = !merged_text.is_empty()
                && !merged_text.ends_with(char::is_whitespace)
                && !text.starts_with(char::is_whitespace);
            if needs_space {
                let rel_x = geom.start_x - prev_g.end_x;
                let rel_y = geom.start_y - prev_g.end_y;
                let gap = rel_x * prev_g.dir_x + rel_y * prev_g.dir_y;
                let font_key = merged_runs
                    .last()
                    .map(|r| r.font_key.as_ref())
                    .unwrap_or(first_font_key.as_ref());
                let min_fs = prev_g.eff_size.min(geom.eff_size).max(1.0);
                let space_w = space_width_visual_pt(font_key, min_fs, font_atlas);
                if gap >= space_w * 0.45 {
                    let sp_idx = merged_char_len;
                    let gap_tx = gap / last_non_ws_scale_x.max(1e-4);
                    merged_tokens.push(OriginalGlyphToken {
                        char_index: sp_idx,
                        op_span_index: last_non_ws_span_idx,
                        text: GlyphText::from_char(' '),
                        raw_bytes: GlyphBytes::empty(),
                        raw_code: 0,
                        tx_before: last_non_ws_end_tx,
                        tx_advance: gap_tx,
                        pdf_width_1000: 0.0,
                        tj_adjust_1000: 0.0,
                        display_only: false,
                    });
                    merged_text.push(' ');
                    merged_char_len += 1;
                    if let Some(last_run) = merged_runs.last_mut() {
                        last_run.end_char += 1;
                    }
                }
            }
        }

        let char_base = merged_char_len;
        let frag_chars = text.chars().count();
        merged_text.push_str(&text);
        merged_char_len += frag_chars;

        let end_tx = tokens
            .last()
            .map(|t| t.tx_before + t.tx_advance)
            .unwrap_or(0.0);
        for mut t in tokens {
            t.char_index += char_base;
            t.op_span_index += span_offset;
            merged_tokens.push(t);
        }

        for mut nr in runs {
            nr.start_char += char_base;
            nr.end_char += char_base;
            push_coalesced_run(&mut merged_runs, nr);
        }

        union_bounds.left = union_bounds.left.min(bounds_pt.left);
        union_bounds.top = union_bounds.top.min(bounds_pt.top);
        union_bounds.right = union_bounds.right.max(bounds_pt.right);
        union_bounds.bottom = union_bounds.bottom.max(bounds_pt.bottom);

        last_non_ws_geom = Some(geom);
        last_non_ws_span_idx = merged_op_spans.len().saturating_sub(1);
        last_non_ws_end_tx = end_tx;
        let comb = text_matrix_before.concat(ctm_before);
        last_non_ws_scale_x = hypot_fast(comb.a, comb.b).max(1e-4);
    };

    for (frag, geom) in frags_iter {
        process_frag(
            frag.text,
            frag.runs,
            frag.original_tokens,
            frag.op_spans,
            frag.bounds_pt,
            frag.text_matrix_before,
            frag.ctm_before,
            geom,
        );
    }

    let mut merged = first_frag.into_staged_text_frame(prefix);
    merged.bounds_pt = union_bounds;
    merged.original_bounds_pt = union_bounds;
    merged.text = merged_text;
    merged.runs = merged_runs;
    merged.original_tokens = Arc::new(merged_tokens);
    merged.show_op_span = merged_op_spans.first().map(|s| s.span);
    merged.op_spans = Arc::new(merged_op_spans);
    merged
}

fn outline_ops_subpath_bboxes(ops: &[OutlineOp]) -> Vec<PdfRect> {
    let mut out = Vec::new();
    let mut start = 0usize;
    for (idx, op) in ops.iter().enumerate() {
        if idx > start && matches!(op, OutlineOp::MoveTo(_, _)) {
            if let Some(r) = outline_ops_bbox(&ops[start..idx]) {
                out.push(r);
            }
            start = idx;
        }
    }
    if start < ops.len() {
        if let Some(r) = outline_ops_bbox(&ops[start..]) {
            out.push(r);
        }
    }
    out
}

fn outline_ops_to_vector_segments(ops: &[OutlineOp]) -> Vec<VectorPathSegment> {
    let mut out = Vec::with_capacity(ops.len());
    let mut cur = (0.0f32, 0.0f32);
    for &op in ops {
        match op {
            OutlineOp::MoveTo(x, y) => {
                cur = (x, y);
                out.push(VectorPathSegment::MoveTo { x, y });
            }
            OutlineOp::LineTo(x, y) => {
                cur = (x, y);
                out.push(VectorPathSegment::LineTo { x, y });
            }
            OutlineOp::QuadTo(cx, cy, x, y) => {
                let x1 = cur.0 + (2.0 / 3.0) * (cx - cur.0);
                let y1 = cur.1 + (2.0 / 3.0) * (cy - cur.1);
                let x2 = x + (2.0 / 3.0) * (cx - x);
                let y2 = y + (2.0 / 3.0) * (cy - y);
                cur = (x, y);
                out.push(VectorPathSegment::CubicTo {
                    x1,
                    y1,
                    x2,
                    y2,
                    x3: x,
                    y3: y,
                });
            }
            OutlineOp::CubicTo(x1, y1, x2, y2, x3, y3) => {
                cur = (x3, y3);
                out.push(VectorPathSegment::CubicTo {
                    x1,
                    y1,
                    x2,
                    y2,
                    x3,
                    y3,
                });
            }
            OutlineOp::Close => out.push(VectorPathSegment::Close),
        }
    }
    out
}

fn token_visual_proj_range(
    tf: &TextFrameNode,
    tok: &OriginalGlyphToken,
    dir_x: f32,
    dir_y: f32,
) -> (f32, f32) {
    let op_span = tf.op_spans.get(tok.op_span_index);
    let tm_before = op_span
        .map(|s| s.text_matrix_before)
        .unwrap_or(tf.text_matrix_before);
    let ctm = op_span.map(|s| s.ctm_before).unwrap_or(tf.ctm_before);
    let (p0x, p0y) = PdfMatrix {
        a: 1.0,
        b: 0.0,
        c: 0.0,
        d: 1.0,
        e: tok.tx_before,
        f: 0.0,
    }
    .concat(tm_before)
    .concat(ctm)
    .transform_point(0.0, 0.0);
    let (p1x, p1y) = PdfMatrix {
        a: 1.0,
        b: 0.0,
        c: 0.0,
        d: 1.0,
        e: tok.tx_before + tok.tx_advance,
        f: 0.0,
    }
    .concat(tm_before)
    .concat(ctm)
    .transform_point(0.0, 0.0);
    let (v0x, v0y) = pdf_point_to_visual(p0x, p0y, tf.page_crop_box, tf.page_rotate_deg);
    let (v1x, v1y) = pdf_point_to_visual(p1x, p1y, tf.page_crop_box, tf.page_rotate_deg);
    let s0 = v0x * dir_x + v0y * dir_y;
    let s1 = v1x * dir_x + v1y * dir_y;
    (s0.min(s1), s0.max(s1))
}

fn rect_proj_range(r: PdfRect, dir_x: f32, dir_y: f32) -> (f32, f32) {
    let p0 = r.left * dir_x + r.top * dir_y;
    let p1 = r.right * dir_x + r.top * dir_y;
    let p2 = r.right * dir_x + r.bottom * dir_y;
    let p3 = r.left * dir_x + r.bottom * dir_y;
    (p0.min(p1).min(p2).min(p3), p0.max(p1).max(p2).max(p3))
}

fn char_range_overlapping_stroke(
    tf: &TextFrameNode,
    stroke_rect: PdfRect,
    geom: &FragmentGeom,
) -> Option<(usize, usize)> {
    let total_chars = tf.text.chars().count();
    if total_chars == 0 {
        return None;
    }
    let (stroke_min, stroke_max) = rect_proj_range(stroke_rect, geom.dir_x, geom.dir_y);
    let (tf_min, tf_max) = rect_proj_range(tf.bounds_pt, geom.dir_x, geom.dir_y);
    if stroke_min <= tf_min + 3.0 && stroke_max >= tf_max - 3.0 {
        return Some((0, total_chars));
    }
    if tf.original_tokens.is_empty() {
        return Some((0, total_chars));
    }
    let mut min_c = usize::MAX;
    let mut max_c = 0usize;
    for tok in tf.original_tokens.iter() {
        let (tl, tr) = token_visual_proj_range(tf, tok, geom.dir_x, geom.dir_y);
        let tok_w = (tr - tl).max(0.5);
        let ov = tr.min(stroke_max) - tl.max(stroke_min);
        if ov >= (tok_w * 0.35).min(2.0) {
            let tok_chars = tok.text.chars().count().max(1);
            min_c = min_c.min(tok.char_index);
            max_c = max_c.max(tok.char_index + tok_chars);
        }
    }
    if min_c < max_c {
        Some((min_c.min(total_chars), max_c.min(total_chars)))
    } else {
        None
    }
}

fn apply_decoration_to_text_frame(
    tf: &mut TextFrameNode,
    kind: DecorKind,
    start_char: usize,
    end_char: usize,
    span: (usize, usize),
    ctm_before: PdfMatrix,
) {
    let len = tf.text.chars().count();
    let s = start_char.min(len);
    let e = end_char.min(len);
    if s < e {
        tf.runs = update_runs_in_range(&tf.runs, s, e, |mid| match kind {
            DecorKind::Underline => mid.is_underline = true,
            DecorKind::StrikeOut => mid.is_strikethrough = true,
        });
    }
    if !tf.decoration_spans.contains(&span) {
        Arc::make_mut(&mut tf.decoration_spans).push(span);
    }
    if !tf.graphic_span_ctms.iter().any(|(sp, _)| *sp == span) {
        Arc::make_mut(&mut tf.graphic_span_ctms).push((span, ctm_before));
    }
}

fn apply_highlight_to_text_frame(
    tf: &mut TextFrameNode,
    color_argb: u32,
    start_char: usize,
    end_char: usize,
    span: (usize, usize),
    ctm_before: PdfMatrix,
) {
    let len = tf.text.chars().count();
    let s = start_char.min(len);
    let e = end_char.min(len);
    if s < e {
        tf.runs = update_runs_in_range(&tf.runs, s, e, |mid| {
            mid.highlight_color_argb = Some(color_argb);
        });
    }
    let uniform_color = tf
        .runs
        .first()
        .and_then(|r| r.highlight_color_argb)
        .filter(|&c| tf.runs.iter().all(|r| r.highlight_color_argb == Some(c)));
    tf.highlight_color_argb = uniform_color;
    tf.original_highlight_color_argb = uniform_color;
    if !tf.highlight_spans.contains(&span) {
        Arc::make_mut(&mut tf.highlight_spans).push(span);
    }
    if !tf.graphic_span_ctms.iter().any(|(sp, _)| *sp == span) {
        Arc::make_mut(&mut tf.graphic_span_ctms).push((span, ctm_before));
    }
}

/// Compact Y-interval spatial index over text frames in `children` so highlight,
/// decoration, and thin-path re-attachment avoid O(N^2) scans on dense pages.
struct TextFrameYIndex {
    /// `(child_idx, padded_top, padded_bottom)` sorted by `padded_top` ascending.
    items: Vec<(usize, f32, f32)>,
    /// `prefix_max_bottom[i] = max_{j <= i} items[j].2`.
    prefix_max_bottom: Vec<f32>,
}

impl TextFrameYIndex {
    fn from_children(children: &[ParsedChild]) -> Self {
        let mut items: Vec<(usize, f32, f32)> = Vec::new();
        for (idx, child) in children.iter().enumerate() {
            let ParsedChild::Text(tf) = child else {
                continue;
            };
            let b = tf.bounds_pt;
            if b.top.is_nan() || b.bottom.is_nan() {
                continue;
            }
            // Conservative vertical padding covers highlight overlaps, decoration ±5pt
            // tolerance, and underline/strikethrough baseline offsets across font sizes.
            let pad = b.height().abs().max(12.0) * 0.5 + 6.0;
            items.push((idx, b.top.min(b.bottom) - pad, b.top.max(b.bottom) + pad));
        }
        items.sort_by(|a, b| a.1.total_cmp(&b.1));
        let mut prefix_max_bottom = Vec::with_capacity(items.len());
        let mut cur_max = f32::NEG_INFINITY;
        for &(_, _, bot) in &items {
            cur_max = cur_max.max(bot);
            prefix_max_bottom.push(cur_max);
        }
        Self {
            items,
            prefix_max_bottom,
        }
    }

    #[inline]
    fn is_empty(&self) -> bool {
        self.items.is_empty()
    }

    #[inline]
    fn collect_overlapping_y(&self, y_lo: f32, y_hi: f32, out: &mut Vec<usize>) {
        out.clear();
        if y_lo.is_nan() || y_hi.is_nan() {
            return;
        }
        let top_limit = y_hi + 1e-3;
        let bottom_limit = y_lo - 1e-3;
        let mut i = self.items.partition_point(|&(_, top, _)| top <= top_limit);
        while i > 0 {
            i -= 1;
            if self.prefix_max_bottom[i] < bottom_limit {
                break;
            }
            let (idx, _, bot) = self.items[i];
            if bot >= bottom_limit {
                out.push(idx);
            }
        }
    }
}

fn reattach_highlights_and_decorations(
    children: &mut Vec<ParsedChild>,
    highlights: &[ParsedHighlightBlock],
    decorations: &[ParsedDecorationBlock],
    thin_paths: &[ThinHorizontalPath],
    raw_obstacles: &mut Vec<PageObstacle>,
) {
    if highlights.is_empty() && decorations.is_empty() && thin_paths.is_empty() {
        return;
    }
    let text_y_index = TextFrameYIndex::from_children(children);
    if text_y_index.is_empty() {
        return;
    }

    let mut geom_cache: Vec<Option<FragmentGeom>> = vec![None; children.len()];
    let mut candidate_indices: Vec<usize> = Vec::new();
    let mut decoration_spans: HashSet<(usize, usize)> = HashSet::new();
    if !thin_paths.is_empty() {
        for &(idx, _, _) in &text_y_index.items {
            if let ParsedChild::Text(tf) = &children[idx] {
                for &sp in tf.decoration_spans.iter() {
                    decoration_spans.insert(sp);
                }
            }
        }
    }

    // 1. Re-attach `/MattarHighlight` BDC..EMC blocks
    for hl in highlights {
        for sr in &hl.sub_rects {
            text_y_index.collect_overlapping_y(sr.top, sr.bottom, &mut candidate_indices);
            for &idx in &candidate_indices {
                let ParsedChild::Text(tf) = &mut children[idx] else {
                    continue;
                };
                let ox = tf.bounds_pt.right.min(sr.right) - tf.bounds_pt.left.max(sr.left);
                let oy = tf.bounds_pt.bottom.min(sr.bottom) - tf.bounds_pt.top.max(sr.top);
                if !(ox > 1.0 && oy > 1.0 && sr.height() <= tf.bounds_pt.height() * 2.5 + 4.0) {
                    continue;
                }
                let geom = *geom_cache[idx].get_or_insert_with(|| fragment_geom_without_clip(tf));
                let (sr_min, sr_max) = rect_proj_range(*sr, geom.dir_x, geom.dir_y);
                let (tf_min, tf_max) = rect_proj_range(tf.bounds_pt, geom.dir_x, geom.dir_y);
                let full_tol = (geom.eff_size * 0.35).max(3.0);
                let range = if sr_min <= tf_min + full_tol && sr_max >= tf_max - full_tol {
                    let total_chars = tf.text.chars().count();
                    (total_chars > 0).then_some((0, total_chars))
                } else {
                    let inset_sr = if sr.width() > 3.5 {
                        PdfRect {
                            left: sr.left + 1.5,
                            top: sr.top,
                            right: sr.right - 1.5,
                            bottom: sr.bottom,
                        }
                    } else {
                        *sr
                    };
                    char_range_overlapping_stroke(tf, inset_sr, &geom)
                        .or_else(|| char_range_overlapping_stroke(tf, *sr, &geom))
                };
                if let Some((s, e)) = range {
                    apply_highlight_to_text_frame(tf, hl.color_argb, s, e, hl.span, hl.ctm_before);
                }
            }
        }
    }

    // 2. Re-attach `/MattarDecoration` BDC..EMC blocks
    for dec in decorations {
        let dec_cx = dec.bounds_pt.center_x();
        let dec_cy = dec.bounds_pt.center_y();
        let mut best_idx: Option<usize> = None;
        let mut best_score = f32::INFINITY;
        text_y_index.collect_overlapping_y(dec_cy, dec_cy, &mut candidate_indices);
        for &idx in &candidate_indices {
            let ParsedChild::Text(tf) = &children[idx] else {
                continue;
            };
            if dec_cy < tf.bounds_pt.top - 5.0
                || dec_cy > tf.bounds_pt.bottom + 5.0
                || dec_cx < tf.bounds_pt.left - 5.0
                || dec_cx > tf.bounds_pt.right + 5.0
            {
                continue;
            }
            let ox = tf.bounds_pt.right.min(dec.bounds_pt.right)
                - tf.bounds_pt.left.max(dec.bounds_pt.left);
            let oy = tf.bounds_pt.bottom.min(dec.bounds_pt.bottom)
                - tf.bounds_pt.top.max(dec.bounds_pt.top);
            if ox.max(oy) <= 0.5 {
                continue;
            }
            let dist = (dec_cx - tf.bounds_pt.center_x()).hypot(dec_cy - tf.bounds_pt.center_y());
            if dist < best_score || (dist == best_score && best_idx.is_none_or(|b| idx < b)) {
                best_score = dist;
                best_idx = Some(idx);
            }
        }
        if let Some(idx) = best_idx {
            if let ParsedChild::Text(tf) = &mut children[idx] {
                let geom = *geom_cache[idx].get_or_insert_with(|| fragment_geom_without_clip(tf));
                if let Some((s, e)) = char_range_overlapping_stroke(tf, dec.bounds_pt, &geom) {
                    apply_decoration_to_text_frame(tf, dec.kind, s, e, dec.span, dec.ctm_before);
                    if !thin_paths.is_empty() {
                        decoration_spans.insert(dec.span);
                    }
                }
            }
        }
    }

    // 3. Conservative third-party geometric fallback for underline/strikethrough paths
    let mut remove_vec_ids: HashSet<String> = HashSet::new();
    let mut remove_obs_rects: Vec<PdfRect> = Vec::new();
    for thin in thin_paths {
        let w = thin.bounds_pt.width();
        let h = thin.bounds_pt.height();
        if w < 4.0 || decoration_spans.contains(&thin.span) {
            continue;
        }
        let thin_cy = thin.bounds_pt.center_y();
        text_y_index.collect_overlapping_y(thin_cy, thin_cy, &mut candidate_indices);
        let mut matches: Vec<(usize, DecorKind, usize, usize)> = Vec::new();
        for &idx in &candidate_indices {
            let ParsedChild::Text(tf) = &children[idx] else {
                continue;
            };
            let ov_w = tf.bounds_pt.right.min(thin.bounds_pt.right)
                - tf.bounds_pt.left.max(thin.bounds_pt.left);
            if ov_w < w * 0.65 || ov_w < tf.bounds_pt.width() * 0.50 || ov_w < 4.0 {
                continue;
            }
            let geom = *geom_cache[idx].get_or_insert_with(|| fragment_geom_without_clip(tf));
            if geom.angle_deg.abs() > 2.5 {
                continue;
            }
            let fs = geom.eff_size.max(1.0);
            let max_thick = (fs * 0.12).max(2.5);
            if h > max_thick || thin.stroke_width_pt > max_thick {
                continue;
            }
            if w > tf.bounds_pt.width() + fs * 2.5 {
                continue;
            }
            let dy = thin_cy - geom.start_y;
            let kind = if dy >= 0.5 && dy >= fs * 0.05 && dy <= fs * 0.22 {
                DecorKind::Underline
            } else if -dy >= fs * 0.18 && -dy <= fs * 0.42 {
                DecorKind::StrikeOut
            } else {
                continue;
            };
            if let Some((s, e)) = char_range_overlapping_stroke(tf, thin.bounds_pt, &geom) {
                matches.push((idx, kind, s, e));
                if matches.len() > 1 {
                    break;
                }
            }
        }
        if matches.len() == 1 {
            let (idx, kind, s, e) = matches[0];
            if let ParsedChild::Text(tf) = &mut children[idx] {
                apply_decoration_to_text_frame(tf, kind, s, e, thin.span, thin.ctm_before);
                decoration_spans.insert(thin.span);
                if let Some(ref vid) = thin.vector_node_id {
                    remove_vec_ids.insert(vid.clone());
                }
                remove_obs_rects.push(thin.bounds_pt);
            }
        }
    }
    if !remove_vec_ids.is_empty() {
        children.retain(|c| match c {
            ParsedChild::Other(other) => match other.as_ref() {
                SceneNode::VectorPath(vp) => !remove_vec_ids.contains(&vp.id),
                _ => true,
            },
            ParsedChild::Text(_) => true,
        });
    }
    if !remove_obs_rects.is_empty() {
        remove_obs_rects.sort_by(|a, b| a.center_y().total_cmp(&b.center_y()));
        raw_obstacles.retain(|obs| {
            let obs_cy = obs.bounds_pt.center_y();
            let start = remove_obs_rects.partition_point(|r| r.center_y() <= obs_cy - 2.0);
            for r in &remove_obs_rects[start..] {
                if r.center_y() >= obs_cy + 2.0 {
                    break;
                }
                if (obs.bounds_pt.left - r.left).abs() < 2.0
                    && (obs.bounds_pt.right - r.right).abs() < 2.0
                    && (obs_cy - r.center_y()).abs() < 2.0
                {
                    return false;
                }
            }
            true
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::PdfSession;
    use flate2::{write::ZlibEncoder, Compression};
    use std::io::Write;

    /// Builds a minimal valid single-page PDF whose content stream is FlateDecode-compressed.
    fn build_flate_single_page_pdf(raw_content: &[u8]) -> Vec<u8> {
        let mut encoder = ZlibEncoder::new(Vec::new(), Compression::fast());
        encoder
            .write_all(raw_content)
            .expect("write content to zlib encoder");
        let compressed = encoder.finish().expect("finish zlib stream");

        crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] \
                  /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>"
                    .to_vec(),
            ),
            (
                4,
                crate::test_pdf_builder::stream_obj("/Filter /FlateDecode", &compressed),
            ),
            (
                5,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
            ),
        ])
    }

    #[test]
    fn valid_nested_gstack_mcid_and_multi_operand_streams_parse_normally() {
        let mut content = Vec::new();
        // Nest up to the maximum allowed `q` depth (initial state + MAX_GSTACK_DEPTH - 1 pushes)
        let q_depth = MAX_GSTACK_DEPTH - 1;
        for _ in 0..q_depth {
            content.extend_from_slice(b"q ");
        }
        // Nest marked-content blocks up to MAX_MCID_DEPTH using both BMC and BDC
        let bmc_depth = MAX_MCID_DEPTH / 2;
        let bdc_depth = MAX_MCID_DEPTH - bmc_depth;
        for _ in 0..bmc_depth {
            content.extend_from_slice(b"/P BMC ");
        }
        for i in 0..bdc_depth {
            content.extend_from_slice(format!("/Span << /MCID {i} >> BDC ").as_bytes());
        }
        // Multi-operand operators (cm, rg, TJ with a single array operand)
        content.extend_from_slice(
            b"1 0 0 1 72 720 cm 0.1 0.2 0.3 rg BT /F1 12 Tf [(Hello ) -20 (world)] TJ ET ",
        );
        // Unwind marked-content and graphics state stacks cleanly
        for _ in 0..MAX_MCID_DEPTH {
            content.extend_from_slice(b"EMC ");
        }
        for _ in 0..q_depth {
            content.extend_from_slice(b"Q ");
        }

        let pdf_bytes = build_flate_single_page_pdf(&content);
        let mut session = PdfSession::open(Arc::new(pdf_bytes), None).expect("open valid PDF");
        let scene = session
            .ensure_page_scene(0)
            .expect("valid PDF within stack caps must parse");
        assert_eq!(scene.page_index, 0);
        assert!(
            !scene.root.children.is_empty(),
            "parsed scene should contain the rendered text node"
        );
    }

    #[test]
    fn valid_operands_at_exact_cap_succeeds_when_consumed_by_operator() {
        let mut content = Vec::with_capacity(MAX_OPERANDS * 2 + 8);
        for _ in 0..MAX_OPERANDS {
            content.extend_from_slice(b"0 ");
        }
        content.extend_from_slice(b"g\n");

        let pdf_bytes = build_flate_single_page_pdf(&content);
        let mut session = PdfSession::open(Arc::new(pdf_bytes), None).expect("open valid PDF");
        session
            .ensure_page_scene(0)
            .expect("exactly MAX_OPERANDS followed by an operator must succeed");
    }

    #[test]
    fn exceeding_gstack_depth_by_one_returns_invalid_pdf_error() {
        // Initial gstack has 1 entry; MAX_GSTACK_DEPTH `q` pushes exceeds the cap by 1.
        let content = b"q ".repeat(MAX_GSTACK_DEPTH);
        let pdf_bytes = build_flate_single_page_pdf(&content);
        let mut session = PdfSession::open(Arc::new(pdf_bytes), None).expect("open PDF");
        let err = session
            .ensure_page_scene(0)
            .expect_err("exceeding MAX_GSTACK_DEPTH must return an error");
        assert!(
            matches!(err, PdfError::InvalidPdf(ref msg) if msg.contains("graphics state stack")),
            "unexpected error: {err:?}"
        );
    }

    #[test]
    fn exceeding_mcid_depth_via_bmc_and_bdc_returns_invalid_pdf_error() {
        let bmc_content = b"/P BMC ".repeat(MAX_MCID_DEPTH + 1);
        let bmc_pdf = build_flate_single_page_pdf(&bmc_content);
        let mut session = PdfSession::open(Arc::new(bmc_pdf), None).expect("open BMC PDF");
        let err = session
            .ensure_page_scene(0)
            .expect_err("exceeding MAX_MCID_DEPTH via BMC must return an error");
        assert!(
            matches!(err, PdfError::InvalidPdf(ref msg) if msg.contains("marked-content stack")),
            "unexpected error: {err:?}"
        );

        let bdc_content = b"/P << /MCID 0 >> BDC ".repeat(MAX_MCID_DEPTH + 1);
        let bdc_pdf = build_flate_single_page_pdf(&bdc_content);
        let mut session = PdfSession::open(Arc::new(bdc_pdf), None).expect("open BDC PDF");
        let err = session
            .ensure_page_scene(0)
            .expect_err("exceeding MAX_MCID_DEPTH via BDC must return an error");
        assert!(
            matches!(err, PdfError::InvalidPdf(ref msg) if msg.contains("marked-content stack")),
            "unexpected error: {err:?}"
        );
    }

    #[test]
    fn exceeding_operand_length_by_one_returns_invalid_pdf_error() {
        let mut content = b"0 ".repeat(MAX_OPERANDS + 1);
        content.extend_from_slice(b"g\n");
        let pdf_bytes = build_flate_single_page_pdf(&content);
        let mut session = PdfSession::open(Arc::new(pdf_bytes), None).expect("open PDF");
        let err = session
            .ensure_page_scene(0)
            .expect_err("exceeding MAX_OPERANDS must return an error");
        assert!(
            matches!(err, PdfError::InvalidPdf(ref msg) if msg.contains("operand stack")),
            "unexpected error: {err:?}"
        );
    }

    #[test]
    fn adversarial_flate_q_bomb_is_rejected_without_oom() {
        let content = b"q ".repeat(500_000);
        let pdf_bytes = build_flate_single_page_pdf(&content);
        let mut session = PdfSession::open(Arc::new(pdf_bytes), None).expect("open q bomb PDF");
        let err = session
            .ensure_page_scene(0)
            .expect_err("500k nested q operators must be rejected");
        assert!(
            matches!(err, PdfError::InvalidPdf(ref msg) if msg.contains("graphics state stack")),
            "unexpected error: {err:?}"
        );
    }

    #[test]
    fn adversarial_flate_operand_bomb_is_rejected_without_oom() {
        let content = b"0 ".repeat(500_000);
        let pdf_bytes = build_flate_single_page_pdf(&content);
        let mut session =
            PdfSession::open(Arc::new(pdf_bytes), None).expect("open operand bomb PDF");
        let err = session
            .ensure_page_scene(0)
            .expect_err("500k unconsumed operands must be rejected");
        assert!(
            matches!(err, PdfError::InvalidPdf(ref msg) if msg.contains("operand stack")),
            "unexpected error: {err:?}"
        );
    }

    #[test]
    fn adversarial_flate_bmc_bomb_is_rejected_without_oom() {
        let content = b"/P BMC ".repeat(300_000);
        let pdf_bytes = build_flate_single_page_pdf(&content);
        let mut session = PdfSession::open(Arc::new(pdf_bytes), None).expect("open BMC bomb PDF");
        let err = session
            .ensure_page_scene(0)
            .expect_err("300k nested BMC operators must be rejected");
        assert!(
            matches!(err, PdfError::InvalidPdf(ref msg) if msg.contains("marked-content stack")),
            "unexpected error: {err:?}"
        );
    }

    struct TestFormXObject<'a> {
        name: &'a str,
        raw_stream: &'a [u8],
        child_refs: &'a [(&'a str, usize)],
    }

    /// Builds a minimal valid single-page PDF with Flate-compressed page content and
    /// one or more Flate-compressed Form XObjects.
    fn build_flate_form_xobjects_pdf(
        page_content: &[u8],
        forms: &[TestFormXObject<'_>],
    ) -> Vec<u8> {
        let compress = |raw: &[u8]| -> Vec<u8> {
            let mut encoder = ZlibEncoder::new(Vec::new(), Compression::fast());
            encoder
                .write_all(raw)
                .expect("write stream to zlib encoder");
            encoder.finish().expect("finish zlib stream")
        };

        let page_compressed = compress(page_content);
        let form_compressed: Vec<Vec<u8>> = forms.iter().map(|f| compress(f.raw_stream)).collect();

        let mut page_xobj_entries = String::new();
        for (idx, form) in forms.iter().enumerate() {
            let obj_num = 6 + idx;
            page_xobj_entries.push_str(&format!("/{} {obj_num} 0 R ", form.name));
        }

        let mut objects = vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                format!(
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] \
                     /Resources << /Font << /F1 5 0 R >> /XObject << {page_xobj_entries}>> >> \
                     /Contents 4 0 R >>"
                )
                .into_bytes(),
            ),
            (
                4,
                crate::test_pdf_builder::stream_obj("/Filter /FlateDecode", &page_compressed),
            ),
            (
                5,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
            ),
        ];

        for (idx, form) in forms.iter().enumerate() {
            let obj_num = (6 + idx) as u32;
            let compressed = &form_compressed[idx];
            let resources_fragment = if form.child_refs.is_empty() {
                String::new()
            } else {
                let mut entries = String::new();
                for (child_name, child_idx) in form.child_refs {
                    let child_obj_num = 6 + child_idx;
                    entries.push_str(&format!("/{child_name} {child_obj_num} 0 R "));
                }
                format!(" /Resources << /XObject << {entries}>> >>")
            };
            objects.push((
                obj_num,
                crate::test_pdf_builder::stream_obj(
                    &format!(
                        "/Type /XObject /Subtype /Form /BBox [0 0 612 792]{resources_fragment} /Filter /FlateDecode"
                    ),
                    compressed,
                ),
            ));
        }

        crate::test_pdf_builder::build_pdf(objects)
    }

    #[test]
    fn form_xobject_cumulative_byte_budget_rejects_amplification_bomb() {
        // 1-page PDF invoking a 2 MiB Flate-compressed Form XObject 65 times (130 MiB total > 64 MiB cap).
        let form_payload = vec![b' '; 2 * 1024 * 1024];
        let page_content = b"/Fm1 Do\n".repeat(65);
        let pdf_bytes = build_flate_form_xobjects_pdf(
            &page_content,
            &[TestFormXObject {
                name: "Fm1",
                raw_stream: &form_payload,
                child_refs: &[],
            }],
        );

        let mut session =
            PdfSession::open(Arc::new(pdf_bytes), None).expect("open Form XObject bomb PDF");
        let err = session
            .ensure_page_scene(0)
            .expect_err("65 x 2 MiB Form XObject invocations must exceed cumulative 64 MiB budget");
        assert!(
            matches!(err, PdfError::InvalidPdf(_)),
            "expected PdfError::InvalidPdf when cumulative page budget is exhausted, got: {err:?}"
        );
    }

    #[test]
    fn nested_form_xobject_dag_shares_cumulative_byte_budget() {
        // Page invokes /Outer 9 times; /Outer invokes /Inner 8 times; /Inner is 1 MiB (72 MiB total > 64 MiB).
        let inner_payload = vec![b' '; 1024 * 1024];
        let outer_payload = b"/Inner Do\n".repeat(8);
        let page_content = b"/Outer Do\n".repeat(9);
        let pdf_bytes = build_flate_form_xobjects_pdf(
            &page_content,
            &[
                TestFormXObject {
                    name: "Outer",
                    raw_stream: &outer_payload,
                    child_refs: &[("Inner", 1)],
                },
                TestFormXObject {
                    name: "Inner",
                    raw_stream: &inner_payload,
                    child_refs: &[],
                },
            ],
        );

        let mut session =
            PdfSession::open(Arc::new(pdf_bytes), None).expect("open nested Form XObject DAG PDF");
        let err = session
            .ensure_page_scene(0)
            .expect_err("nested Form XObject DAG must share cumulative 64 MiB page budget");
        assert!(
            matches!(err, PdfError::InvalidPdf(_)),
            "expected PdfError::InvalidPdf for nested Form XObject DAG, got: {err:?}"
        );
    }

    #[test]
    fn valid_form_xobjects_within_cumulative_byte_budget_succeed() {
        let form_payload = b"BT /F1 12 Tf 72 720 Td (Hello Form) Tj ET\n";
        let page_content = b"/Fm1 Do\n".repeat(4);
        let pdf_bytes = build_flate_form_xobjects_pdf(
            &page_content,
            &[TestFormXObject {
                name: "Fm1",
                raw_stream: form_payload,
                child_refs: &[],
            }],
        );

        let mut session =
            PdfSession::open(Arc::new(pdf_bytes), None).expect("open valid Form XObject PDF");
        let scene = session
            .ensure_page_scene(0)
            .expect("Form XObjects within cumulative 64 MiB budget must parse");
        assert_eq!(scene.root.children.len(), 4);
    }

    #[test]
    fn read_page_content_bytes_with_budget_enforces_custom_limit() {
        let content = vec![b' '; 1024];
        let pdf_bytes = build_flate_single_page_pdf(&content);
        let reader = PdfDocumentReader::parse(&pdf_bytes).expect("parse PDF");
        let page = reader.page(&pdf_bytes, 0).expect("page 0");

        let exact = reader
            .read_page_content_bytes_with_budget(&pdf_bytes, page, 1024)
            .expect("exact budget must succeed");
        assert_eq!(exact.len(), 1024);

        let err = reader
            .read_page_content_bytes_with_budget(&pdf_bytes, page, 1023)
            .expect_err("budget smaller than decoded content must fail");
        assert!(
            matches!(err, PdfError::InvalidPdf(_)),
            "expected PdfError::InvalidPdf when custom budget is exceeded, got: {err:?}"
        );
    }

    #[test]
    fn graphics_state_cached_argb_matches_paint_to_argb_across_color_ops() {
        let content = b"\
            0.5 g 0.25 G \
            0 0 10 10 re B \
            q \
            1 0 0 rg 0 1 0 RG \
            20 0 10 10 re B \
            0 1 1 0 k 1 0 0 0 K \
            40 0 10 10 re B \
            /DeviceRGB cs /DeviceGray CS \
            0 0 1 sc 0.5 SC \
            60 0 10 10 re B \
            0.2 0.4 0.6 scn 0.8 SCN \
            80 0 10 10 re B \
            /GS1 gs \
            100 0 10 10 re B \
            Q \
            120 0 10 10 re B \
        ";
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] \
                  /Resources << /ExtGState << /GS1 << /Type /ExtGState /ca 0.5 /CA 0.25 >> >> >> \
                  /Contents 4 0 R >>"
                    .to_vec(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", content)),
        ]);

        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open color ops PDF");
        let scene = session.ensure_page_scene(0).expect("parse color ops scene");
        let paths: Vec<_> = scene
            .root
            .children
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::VectorPath(vp) => Some(vp),
                _ => None,
            })
            .collect();
        assert_eq!(paths.len(), 7);

        let [c_r, c_g, c_b] = cmyk_to_srgb(0.0, 1.0, 1.0, 0.0);
        let [s_r, s_g, s_b] = cmyk_to_srgb(1.0, 0.0, 0.0, 0.0);
        let expected: &[(u32, u32)] = &[
            (
                rgba_to_argb(0.5, 0.5, 0.5, 1.0),
                rgba_to_argb(0.25, 0.25, 0.25, 1.0),
            ),
            (
                rgba_to_argb(1.0, 0.0, 0.0, 1.0),
                rgba_to_argb(0.0, 1.0, 0.0, 1.0),
            ),
            (
                rgba_to_argb(c_r, c_g, c_b, 1.0),
                rgba_to_argb(s_r, s_g, s_b, 1.0),
            ),
            (
                rgba_to_argb(0.0, 0.0, 1.0, 1.0),
                rgba_to_argb(0.5, 0.5, 0.5, 1.0),
            ),
            (
                rgba_to_argb(0.2, 0.4, 0.6, 1.0),
                rgba_to_argb(0.8, 0.8, 0.8, 1.0),
            ),
            (
                rgba_to_argb(0.2, 0.4, 0.6, 0.5),
                rgba_to_argb(0.8, 0.8, 0.8, 0.25),
            ),
            // After Q, restored to initial 0.5 g / 0.25 G at alpha 1.0.
            (
                rgba_to_argb(0.5, 0.5, 0.5, 1.0),
                rgba_to_argb(0.25, 0.25, 0.25, 1.0),
            ),
        ];

        for (i, (vp, &(exp_fill, exp_stroke))) in paths.iter().zip(expected.iter()).enumerate() {
            assert_eq!(vp.fill_color_argb, Some(exp_fill), "path {i} fill mismatch");
            assert_eq!(
                vp.stroke_color_argb,
                Some(exp_stroke),
                "path {i} stroke mismatch"
            );
        }
    }

    #[test]
    fn hypot_fast_matches_f32_hypot_on_normal_and_edge_inputs() {
        let pairs: &[(f32, f32)] = &[
            (0.0, 0.0),
            (1.0, 0.0),
            (0.0, -1.0),
            (-3.0, 4.0),
            (3.0, -4.0),
            (0.70710677, 0.70710677),
            (12.5, 0.0),
            (0.0, 12.5),
            (1000.0, 2000.0),
            (1e-4, 2e-4),
        ];
        for &(x, y) in pairs {
            let fast = hypot_fast(x, y);
            let std = x.hypot(y);
            assert!(
                (fast - std).abs() <= 1e-4 * std.max(1.0),
                "hypot_fast({x}, {y}) = {fast} != {std}"
            );
        }
        assert!(hypot_fast(f32::NAN, 1.0).is_nan());
        assert!(hypot_fast(f32::INFINITY, 1.0).is_infinite());
    }

    #[test]
    fn read_operator_handles_ascii_and_non_utf8_bytes() {
        let raw = b"BT \xFF\xFE Tj ET";
        let mut pos = 0usize;
        assert_eq!(read_operator(raw, &mut pos), b"BT");
        pos += 1;
        assert_eq!(read_operator(raw, &mut pos), b"\xFF\xFE");
        pos += 1;
        assert_eq!(read_operator(raw, &mut pos), b"Tj");
        pos += 1;
        assert_eq!(read_operator(raw, &mut pos), b"ET");
        assert_eq!(read_operator(raw, &mut pos), b"");
    }

    #[test]
    fn text_op_spans_and_buffer_reuse_preserve_metadata_across_coalesce_cluster_and_paragraph() {
        // Two-line paragraph where line 1 has inline-coalesced ops + a clustered fragment,
        // and line 2 merges into the same paragraph via build_merged_paragraph_node.
        let content = b"\
            BT /F1 12 Tf 1 0 0 1 72 720 Tm \
            (Hello ) Tj [(wor) -10 (ld)] TJ \
            1 0 0 1 160 720 Tm (again) Tj \
            ET \
            BT /F1 12 Tf 1 0 0 1 72 705 Tm (Second line of paragraph) Tj ET \
        ";
        let pdf = crate::test_pdf_builder::build_single_page_helvetica_pdf(
            content, 612.0, 792.0, false, false,
        );

        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open text span PDF");
        let scene = session.ensure_page_scene(0).expect("parse text span scene");
        let frames: Vec<_> = scene
            .root
            .children
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf),
                _ => None,
            })
            .collect();
        assert!(!frames.is_empty());
        let combined: String = frames
            .iter()
            .map(|f| f.text.as_str())
            .collect::<Vec<_>>()
            .join("\n");
        assert!(combined.contains("Hello world"), "got: {combined:?}");
        assert!(combined.contains("again"), "got: {combined:?}");
        assert!(
            combined.contains("Second line of paragraph"),
            "got: {combined:?}"
        );

        for tf in &frames {
            assert!(!tf.op_spans.is_empty());
            assert!(!tf.runs.is_empty());
            for tok in tf.original_tokens.iter() {
                assert!(
                    tok.op_span_index < tf.op_spans.len(),
                    "op_span_index {} out of bounds for {} spans",
                    tok.op_span_index,
                    tf.op_spans.len()
                );
            }
            // Consecutive ops in the same BT block with identical text state share the Arc snapshot.
            if tf.op_spans.len() >= 2
                && tf.op_spans[0].bt_span == tf.op_spans[1].bt_span
                && tf.op_spans[0].text_state_after == tf.op_spans[1].text_state_after
            {
                assert!(Arc::ptr_eq(
                    &tf.op_spans[0].text_state_after,
                    &tf.op_spans[1].text_state_after
                ));
            }
        }
    }

    #[test]
    fn closed_path_in_place_filtering_and_dense_thin_path_decorations() {
        use crate::session::PdfSession;

        let mut content = String::new();
        // Closed stroked triangle via `s` (close and stroke): must emit VectorPathNode with Close.
        content.push_str("q 1 w 0 0 0 RG 100 600 m 160 600 l 130 650 l s Q\n");
        // Hairline stroke (0.2 pt): must be filtered out from VectorPathNode.
        content.push_str("q 0.2 w 0 0 0 RG 100 500 m 180 500 l S Q\n");
        // Text line at y=700 (visual y = 792 - 700 = 92) and an underline path right below baseline.
        content.push_str("BT /F1 12 Tf 72 700 Td (Underlined text) Tj ET\n");
        content.push_str("q 1 w 0 0 0 RG 72 698 m 156 698 l S Q\n");
        // 25 unrelated thin horizontal paths elsewhere on the page.
        for i in 0..25 {
            let y = 100 + i * 12;
            content.push_str(&format!("q 1 w 0 0 0 RG 350 {y} m 460 {y} l S Q\n"));
        }

        let mut pdf = Vec::new();
        pdf.extend_from_slice(b"%PDF-1.4\n");
        let mut offsets = vec![0usize];
        let mut push_obj = |body: &[u8]| {
            offsets.push(pdf.len());
            let id = offsets.len() - 1;
            pdf.extend_from_slice(format!("{id} 0 obj\n").as_bytes());
            pdf.extend_from_slice(body);
            pdf.extend_from_slice(b"\nendobj\n");
        };
        push_obj(b"<< /Type /Catalog /Pages 2 0 R >>");
        push_obj(b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        push_obj(
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
        );
        push_obj(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
        let mut s5 = format!("<< /Length {} >>\nstream\n", content.len()).into_bytes();
        s5.extend_from_slice(content.as_bytes());
        s5.extend_from_slice(b"\nendstream");
        push_obj(&s5);
        let xref_pos = pdf.len();
        pdf.extend_from_slice(
            format!("xref\n0 {}\n0000000000 65535 f \n", offsets.len()).as_bytes(),
        );
        for &off in &offsets[1..] {
            pdf.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
        }
        pdf.extend_from_slice(
            format!(
                "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref_pos}\n%%EOF\n",
                offsets.len()
            )
            .as_bytes(),
        );

        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open vector/decor PDF");
        let scene = session.ensure_page_scene(0).expect("parse scene");

        // Closed triangle must be emitted with exact bounds and a Close segment.
        let triangle = scene
            .root
            .children
            .iter()
            .find_map(|n| match n.as_ref() {
                SceneNode::VectorPath(vp)
                    if (vp.bounds_pt.left - 100.0).abs() < 0.5
                        && (vp.bounds_pt.right - 160.0).abs() < 0.5 =>
                {
                    Some(vp)
                }
                _ => None,
            })
            .expect("expected closed stroked triangle vector node");
        assert!(
            triangle
                .segments
                .iter()
                .any(|s| matches!(s, VectorPathSegment::Close)),
            "closed `s` path must include a Close segment"
        );

        // Text frame must have the underline decoration attached and its vector path removed.
        let tf = scene
            .root
            .children
            .iter()
            .find_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) if tf.text.contains("Underlined text") => Some(tf),
                _ => None,
            })
            .expect("expected underlined text frame");
        assert!(
            tf.runs.iter().any(|r| r.is_underline),
            "expected underline run to be attached"
        );
        assert_eq!(tf.decoration_spans.len(), 1);

        // Remaining vector paths: 1 triangle + 25 unrelated thin paths = 26 (underline removed, hairline filtered).
        let vec_count = scene
            .root
            .children
            .iter()
            .filter(|n| matches!(n.as_ref(), SceneNode::VectorPath(_)))
            .count();
        assert_eq!(vec_count, 26);
    }

    #[test]
    fn nested_q_q_clip_bbox_matches_clip_paths_bbox() {
        let mut stack: Vec<GraphicsState> = Vec::new();
        let mut state = GraphicsState::default();
        assert_eq!(state.clip_bbox, None);
        assert_eq!(
            state.clip_bbox,
            crate::scene::clip_paths_bbox(&state.clip_paths)
        );

        let rect_ops = |l: f32, t: f32, r: f32, b: f32| {
            vec![
                OutlineOp::MoveTo(l, t),
                OutlineOp::LineTo(r, t),
                OutlineOp::LineTo(r, b),
                OutlineOp::LineTo(l, b),
                OutlineOp::Close,
            ]
        };

        // Push outer clip, save (`q`), push tighter inner clip, save (`q`), push third clip.
        state.push_clip_path(rect_ops(10.0, 20.0, 300.0, 400.0), false);
        assert_eq!(
            state.clip_bbox,
            crate::scene::clip_paths_bbox(&state.clip_paths)
        );
        stack.push(state.clone());

        state.push_clip_path(rect_ops(50.0, 10.0, 200.0, 350.0), true);
        assert_eq!(
            state.clip_bbox,
            crate::scene::clip_paths_bbox(&state.clip_paths)
        );
        assert_eq!(
            state.clip_bbox,
            Some(PdfRect {
                left: 50.0,
                top: 20.0,
                right: 200.0,
                bottom: 350.0,
            })
        );
        stack.push(state.clone());

        state.push_clip_path(rect_ops(80.0, 100.0, 150.0, 250.0), false);
        assert_eq!(
            state.clip_bbox,
            crate::scene::clip_paths_bbox(&state.clip_paths)
        );

        // Restore (`Q`) twice and verify clip_bbox reverts identically to clip_paths_bbox.
        state = stack.pop().expect("inner restore");
        assert_eq!(
            state.clip_bbox,
            crate::scene::clip_paths_bbox(&state.clip_paths)
        );
        assert_eq!(
            state.clip_bbox,
            Some(PdfRect {
                left: 50.0,
                top: 20.0,
                right: 200.0,
                bottom: 350.0,
            })
        );

        state = stack.pop().expect("outer restore");
        assert_eq!(
            state.clip_bbox,
            crate::scene::clip_paths_bbox(&state.clip_paths)
        );
        assert_eq!(
            state.clip_bbox,
            Some(PdfRect {
                left: 10.0,
                top: 20.0,
                right: 300.0,
                bottom: 400.0,
            })
        );
    }

    #[test]
    fn staged_text_frames_share_empty_arc_sentinels() {
        let make_frag = |seq: usize| RawTextFragment {
            form_instance: None,
            node_seq: seq,
            page_index: 0,
            bounds_pt: PdfRect {
                left: 72.0,
                top: 100.0,
                right: 120.0,
                bottom: 112.0,
            },
            text: "Hello".to_string(),
            runs: Vec::new(),
            original_tokens: Vec::new(),
            op_spans: StagedOpSpans::Many(Vec::new()),
            show_op_span: None,
            show_op_kind: ShowOpKind::Tj,
            prior_text_render_mode: 0,
            text_matrix_before: PdfMatrix::default(),
            text_matrix_after: PdfMatrix::default(),
            line_matrix_after: PdfMatrix::default(),
            text_state_after: Arc::new(TextStateSnapshot {
                font_key: Arc::from("F1"),
                font_size_pt: 12.0,
                char_spacing: 0.0,
                word_spacing: 0.0,
                horiz_scale_pct: 100.0,
                leading: 14.0,
                text_rise: 0.0,
                text_render_mode: 0,
            }),
            ctm_before: PdfMatrix::default(),
            stroke_color_argb: 0xFF000000,
            stroke_width_pt: 0.0,
            blend_mode: BlendMode::Normal,
            clip_paths: Arc::new(Vec::new()),
            clip_bbox: None,
            font_key: Arc::from("F1"),
            combined_linear: [1.0, 0.0, 0.0, 1.0],
            dir_x: 1.0,
            dir_y: 0.0,
            perp: 0.0,
            end_vx: 120.0,
            end_vy: 112.0,
            page_crop_box: [0.0, 0.0, 612.0, 792.0],
            page_rotate_deg: 0,
            page_width_pt: 612.0,
            page_height_pt: 792.0,
            has_following_direct_show: false,
            wrap_width_pt: 48.0,
            mcid: None,
            structure_tag: None,
            struct_block_id: None,
        };

        let f1 = make_frag(1).into_staged_text_frame("p0");
        let f2 = make_frag(2).into_staged_text_frame("p0");
        assert!(Arc::ptr_eq(&f1.original_text, &f2.original_text));
        assert!(Arc::ptr_eq(&f1.style_base_text, &f2.style_base_text));
        assert!(Arc::ptr_eq(&f1.original_text, &f1.style_base_text));
        assert!(Arc::ptr_eq(&f1.original_runs, &f2.original_runs));
        assert!(Arc::ptr_eq(&f1.style_base_runs, &f2.style_base_runs));
        assert!(Arc::ptr_eq(&f1.original_runs, &f1.style_base_runs));
        assert!(Arc::ptr_eq(&f1.highlight_spans, &f2.highlight_spans));
        assert!(Arc::ptr_eq(&f1.decoration_spans, &f2.decoration_spans));
        assert!(Arc::ptr_eq(&f1.graphic_span_ctms, &f2.graphic_span_ctms));
        assert!(Arc::ptr_eq(&f1.original_lines, &f2.original_lines));
    }

    #[test]
    fn reattach_highlights_decorations_and_thin_paths_indexed_semantics_and_scaling() {
        let mut stream = String::new();
        let line_count = 300usize;
        for i in 0..line_count {
            let y = 760.0 - (i as f32) * 2.4;
            let text_y = y;
            let underline_y = text_y - 1.4;
            // Draw text line and matching thin underline stroke underneath
            stream.push_str(&format!(
                "BT /F1 10 Tf 1 0 0 1 72 {text_y:.2} Tm (Line {i:03} sample text) Tj ET\n"
            ));
            stream.push_str(&format!(
                "0.8 w 72 {underline_y:.2} m 168 {underline_y:.2} l S\n"
            ));
        }

        let pdf_bytes = build_flate_single_page_pdf(stream.as_bytes());
        let mut session = PdfSession::open(Arc::new(pdf_bytes), None).expect("open dense pdf");
        let scene = session.ensure_page_scene(0).expect("parse dense page");

        let mut underlined_frames = 0usize;
        fn count_underlined(node: &SceneNode, count: &mut usize) {
            match node {
                SceneNode::TextFrame(tf) => {
                    if tf.runs.iter().any(|r| r.is_underline) {
                        *count += 1;
                    }
                }
                SceneNode::Group(g) => {
                    for ch in &g.children {
                        count_underlined(ch, count);
                    }
                }
                _ => {}
            }
        }
        count_underlined(
            &SceneNode::Group(scene.root.clone()),
            &mut underlined_frames,
        );
        assert!(
            underlined_frames > 0,
            "thin underline strokes must re-attach to text frames via Y-interval index"
        );

        // Verify early exit when there are no highlight/decoration/thin-path candidates
        let mut empty_children: Vec<ParsedChild> = Vec::new();
        let mut empty_obstacles: Vec<PageObstacle> = Vec::new();
        reattach_highlights_and_decorations(
            &mut empty_children,
            &[],
            &[],
            &[],
            &mut empty_obstacles,
        );
        assert!(empty_children.is_empty());
        assert!(empty_obstacles.is_empty());
    }
}
