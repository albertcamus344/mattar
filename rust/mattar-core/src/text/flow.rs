use crate::scene::{
    ClipPath, ColumnRegion, DirtyMask, GroupNode, ObstacleKind, OriginalGlyphToken,
    OriginalLineMetrics, OutlineOp, PageObstacle, PageScene, PdfMatrix, PdfRect, SceneNode,
    StyledTextRun, TextAlignment, TextFrameNode, TextOpSpan,
};
use crate::text::font::FontAtlas;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

/// Styling and paint parameters for [`collect_path_obstacles`].
#[derive(Debug, Clone, Copy)]
pub struct PathObstacleStyle {
    pub is_stroke: bool,
    pub is_fill: bool,
    pub fill_argb: u32,
    pub stroke_argb: u32,
    pub stroke_width_x_pt: f32,
    pub stroke_width_y_pt: f32,
}

const MAX_RULE_STROKE_WIDTH_PT: f32 = 8.0;
const FILLED_RULE_MAX_THICKNESS_PT: f32 = 4.0;
const MAX_PATH_OBSTACLES_PER_PAGE: usize = 8_192;
const MAX_TABLE_GRID_AXIS: usize = 512;
const MAX_TABLE_GRID_CELLS: usize = 65_536;
const MAX_TABLE_CELL_OBSTACLES: usize = 16_384;
const CONTAINER_CONTAINMENT_SLACK_PT: f32 = 3.0;
const SHADED_STRIP_EDGE_ALIGN_TOL_PT: f32 = 3.0;
const SHADED_STRIP_VERTICAL_TOUCH_TOL_PT: f32 = 2.0;
const OFF_CANVAS_OVERSHOOT_PT: f32 = 10.0;
const STRADDLE_OVERLAP_MIN_X_PT: f32 = 6.0;
const STRADDLE_OUTSIDE_MIN_PT: f32 = 6.0;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum LineJoinDecision {
    SoftWrap,
    HardBreak,
}

/// Extracts visual obstacles (shaded cards, stroke boxes, horizontal/vertical rules, table cells,
/// and non-background images) from parsed path operations in visual page coordinates.
pub fn collect_path_obstacles(
    ops: &[OutlineOp],
    style: PathObstacleStyle,
    page_size: (f32, f32),
    out: &mut Vec<PageObstacle>,
) {
    if out.len() >= MAX_PATH_OBSTACLES_PER_PAGE {
        return;
    }
    let PathObstacleStyle {
        is_stroke,
        is_fill,
        fill_argb,
        stroke_argb,
        stroke_width_x_pt,
        stroke_width_y_pt,
    } = style;
    let (page_w, page_h) = page_size;
    if (!is_stroke && !is_fill) || ops.is_empty() {
        return;
    }

    let fill_alpha = (fill_argb >> 24) & 0xFF;
    let stroke_alpha = (stroke_argb >> 24) & 0xFF;
    let eff_fill = is_fill && fill_alpha > 0;
    let eff_stroke = is_stroke && stroke_alpha > 0;
    if !eff_fill && !eff_stroke {
        return;
    }

    let mut min_x = f32::INFINITY;
    let mut min_y = f32::INFINITY;
    let mut max_x = f32::NEG_INFINITY;
    let mut max_y = f32::NEG_INFINITY;
    let mut move_count = 0usize;
    let mut line_count = 0usize;
    let mut curve_count = 0usize;
    let mut diag_line_count = 0usize;
    let mut cur_pt: Option<(f32, f32)> = None;
    let mut subpath_start: Option<(f32, f32)> = None;
    let mut straight_segs: Vec<((f32, f32), (f32, f32))> = Vec::new();

    for op in ops {
        match *op {
            OutlineOp::MoveTo(x, y) => {
                move_count += 1;
                min_x = min_x.min(x);
                min_y = min_y.min(y);
                max_x = max_x.max(x);
                max_y = max_y.max(y);
                cur_pt = Some((x, y));
                subpath_start = Some((x, y));
            }
            OutlineOp::LineTo(x, y) => {
                line_count += 1;
                min_x = min_x.min(x);
                min_y = min_y.min(y);
                max_x = max_x.max(x);
                max_y = max_y.max(y);
                if let Some((px, py)) = cur_pt {
                    let dx = (x - px).abs();
                    let dy = (y - py).abs();
                    if dx > 0.5 || dy > 0.5 {
                        if dx > 1.0 && dy > 1.0 {
                            diag_line_count += 1;
                        } else {
                            straight_segs.push(((px, py), (x, y)));
                        }
                    }
                }
                cur_pt = Some((x, y));
            }
            OutlineOp::QuadTo(x1, y1, x2, y2) => {
                curve_count += 1;
                min_x = min_x.min(x1).min(x2);
                min_y = min_y.min(y1).min(y2);
                max_x = max_x.max(x1).max(x2);
                max_y = max_y.max(y1).max(y2);
                cur_pt = Some((x2, y2));
            }
            OutlineOp::CubicTo(x1, y1, x2, y2, x3, y3) => {
                curve_count += 1;
                min_x = min_x.min(x1).min(x2).min(x3);
                min_y = min_y.min(y1).min(y2).min(y3);
                max_x = max_x.max(x1).max(x2).max(x3);
                max_y = max_y.max(y1).max(y2).max(y3);
                cur_pt = Some((x3, y3));
            }
            OutlineOp::Close => {
                if let (Some((px, py)), Some((sx, sy))) = (cur_pt, subpath_start) {
                    let dx = (sx - px).abs();
                    let dy = (sy - py).abs();
                    if dx > 0.5 || dy > 0.5 {
                        if dx > 1.0 && dy > 1.0 {
                            diag_line_count += 1;
                        } else {
                            straight_segs.push(((px, py), (sx, sy)));
                        }
                    }
                }
                cur_pt = subpath_start;
            }
        }
    }

    if !min_x.is_finite() || !min_y.is_finite() || !max_x.is_finite() || !max_y.is_finite() {
        return;
    }

    let bounds = PdfRect {
        left: min_x,
        top: min_y,
        right: max_x,
        bottom: max_y,
    };
    let w = bounds.width();
    let h = bounds.height();

    // Ignore near-full-page background fills (white/canvas wipe fills).
    if w >= page_w * 0.90 && h >= page_h * 0.90 && !eff_stroke {
        return;
    }

    // Horizontal rule (`re` thin bar or horizontal stroked line segment).
    // Filled-only thin bars keep exact painted bounds without stroke half-width expansion;
    // stroked rules must have bounded visual stroke thickness and expand by half that thickness.
    let lw_y = if eff_stroke {
        stroke_width_y_pt.max(0.0)
    } else {
        0.0
    };
    let is_horiz_rule = if eff_stroke {
        lw_y <= MAX_RULE_STROKE_WIDTH_PT && h <= (lw_y.max(1.0) + 3.0) && w >= 18.0
    } else {
        h <= FILLED_RULE_MAX_THICKNESS_PT && w >= 18.0
    };
    if is_horiz_rule {
        let expand_y = if eff_stroke {
            (lw_y * 0.5).max(0.5)
        } else {
            0.0
        };
        out.push(PageObstacle::new(
            ObstacleKind::HorizontalRule,
            PdfRect {
                left: bounds.left,
                top: bounds.top - expand_y,
                right: bounds.right,
                bottom: bounds.bottom + expand_y,
            },
            false,
        ));
        return;
    }

    // Vertical rule (`re` thin bar or vertical stroked line segment).
    let lw_x = if eff_stroke {
        stroke_width_x_pt.max(0.0)
    } else {
        0.0
    };
    let is_vert_rule = if eff_stroke {
        lw_x <= MAX_RULE_STROKE_WIDTH_PT && w <= (lw_x.max(1.0) + 3.0) && h >= 12.0
    } else {
        w <= FILLED_RULE_MAX_THICKNESS_PT && h >= 12.0
    };
    if is_vert_rule {
        let expand_x = if eff_stroke {
            (lw_x * 0.5).max(0.5)
        } else {
            0.0
        };
        out.push(PageObstacle::new(
            ObstacleKind::VerticalRule,
            PdfRect {
                left: bounds.left - expand_x,
                top: bounds.top,
                right: bounds.right + expand_x,
                bottom: bounds.bottom,
            },
            false,
        ));
        return;
    }

    if w < 12.0 || h < 8.0 {
        return;
    }

    // Detect filled shaded card vs stroked box/table cell.
    let fill_is_white_bg = (fill_argb & 0x00FF_FFFF) == 0x00FF_FFFF;
    let looks_like_rect = move_count >= 1 && line_count >= 3;

    // Distinguish axis-aligned / rounded-corner rectangles from curved decorative fills
    // (circles, ellipses, quarter-circles, pills, blobs).
    let is_curved_non_rect = if curve_count == 0 {
        false
    } else {
        let edge_tol = 1.5;
        let mut has_top_edge = false;
        let mut has_bot_edge = false;
        let mut has_left_edge = false;
        let mut has_right_edge = false;
        let mut horiz_len = 0.0f32;
        let mut vert_len = 0.0f32;
        for &((x0, y0), (x1, y1)) in &straight_segs {
            let dx = (x1 - x0).abs();
            let dy = (y1 - y0).abs();
            if dy <= 1.0 && dx > 0.5 {
                let ym = (y0 + y1) * 0.5;
                if (ym - min_y).abs() <= edge_tol {
                    has_top_edge = true;
                }
                if (ym - max_y).abs() <= edge_tol {
                    has_bot_edge = true;
                }
                horiz_len += dx;
            } else if dx <= 1.0 && dy > 0.5 {
                let xm = (x0 + x1) * 0.5;
                if (xm - min_x).abs() <= edge_tol {
                    has_left_edge = true;
                }
                if (xm - max_x).abs() <= edge_tol {
                    has_right_edge = true;
                }
                vert_len += dy;
            }
        }
        let is_rounded_rect = diag_line_count == 0
            && has_top_edge
            && has_bot_edge
            && has_left_edge
            && has_right_edge
            && horiz_len >= w * 0.45
            && vert_len >= h * 0.45;
        !is_rounded_rect
    };

    if is_fill && fill_alpha > 12 && !fill_is_white_bg {
        out.push(PageObstacle {
            kind: ObstacleKind::ShadedCard,
            bounds_pt: bounds,
            is_container: true,
            fill_argb: Some(fill_argb),
            is_curved: is_curved_non_rect,
        });
    } else if is_stroke && stroke_alpha > 12 && (looks_like_rect || (w >= 20.0 && h >= 10.0)) {
        out.push(PageObstacle::new(ObstacleKind::StrokeBox, bounds, true));
    }
}

/// Owned intermediate child passed from `PageSceneParser` clustering/reattachment into
/// obstacle finalization and paragraph reconstruction without premature `Arc` wrapping.
pub(crate) enum ParsedChild {
    Text(Box<TextFrameNode>),
    Other(Arc<SceneNode>),
}

/// Detects table grid cells formed by intersecting horizontal and vertical rules, plus non-background
/// images and footer regions.
pub(crate) fn finalize_page_obstacles_owned(
    nodes: &[ParsedChild],
    raw_obstacles: Vec<PageObstacle>,
    page_w: f32,
    page_h: f32,
) -> (Vec<PageObstacle>, HashSet<String>) {
    let images = nodes.iter().filter_map(|n| match n {
        ParsedChild::Other(other) => match other.as_ref() {
            SceneNode::Image(img) => Some(img),
            _ => None,
        },
        ParsedChild::Text(_) => None,
    });
    let text_frames: Vec<&TextFrameNode> = nodes
        .iter()
        .filter_map(|n| match n {
            ParsedChild::Text(tf) => Some(tf.as_ref()),
            ParsedChild::Other(_) => None,
        })
        .collect();
    finalize_page_obstacles_impl(images, text_frames, raw_obstacles, page_w, page_h)
}

fn finalize_page_obstacles_impl<'a>(
    images: impl Iterator<Item = &'a crate::scene::ImageNode>,
    text_frames: Vec<&'a TextFrameNode>,
    raw_obstacles: Vec<PageObstacle>,
    page_w: f32,
    page_h: f32,
) -> (Vec<PageObstacle>, HashSet<String>) {
    let mut obstacles = raw_obstacles;

    // 1. Add non-background ImageNodes as visual obstacles.
    for img in images {
        let w = img.bounds_pt.width();
        let h = img.bounds_pt.height();
        if w >= 12.0 && h >= 12.0 && !(w >= page_w * 0.85 && h >= page_h * 0.85) {
            obstacles.push(PageObstacle::new(ObstacleKind::Image, img.bounds_pt, false));
        }
    }

    // 2. Synthesize TableCell containers when multiple horizontal rules span similar X-ranges
    //    crossed by multiple vertical rules (classic table borders).
    let h_rules: Vec<PdfRect> = obstacles
        .iter()
        .filter(|o| o.kind == ObstacleKind::HorizontalRule)
        .map(|o| o.bounds_pt)
        .collect();
    let v_rules: Vec<PdfRect> = obstacles
        .iter()
        .filter(|o| o.kind == ObstacleKind::VerticalRule)
        .map(|o| o.bounds_pt)
        .collect();
    if h_rules.len() >= 2 && v_rules.len() >= 2 {
        let mut ys: Vec<f32> = h_rules.iter().map(|r| (r.top + r.bottom) * 0.5).collect();
        let mut xs: Vec<f32> = v_rules.iter().map(|r| (r.left + r.right) * 0.5).collect();
        ys.sort_by(|a, b| a.total_cmp(b));
        xs.sort_by(|a, b| a.total_cmp(b));
        ys.dedup_by(|a, b| (*a - *b).abs() < 3.0);
        xs.dedup_by(|a, b| (*a - *b).abs() < 3.0);
        if ys.len() >= 2 && xs.len() >= 2 {
            let num_y = ys.len();
            let num_x = xs.len();
            let num_rows = num_y - 1;
            let num_cols = num_x - 1;

            // 1D difference-array coverage grids matching the exact 4.0pt alignment and 6.0pt
            // span tolerances in O((H + V) log(H + V) + H * V) time.
            let h_stride = num_cols + 1;
            let v_stride = num_rows + 1;
            let grid_lens = if num_y <= MAX_TABLE_GRID_AXIS && num_x <= MAX_TABLE_GRID_AXIS {
                num_y
                    .checked_mul(h_stride)
                    .filter(|&len| len <= MAX_TABLE_GRID_CELLS)
                    .zip(
                        num_x
                            .checked_mul(v_stride)
                            .filter(|&len| len <= MAX_TABLE_GRID_CELLS),
                    )
            } else {
                None
            };
            if let Some((h_cov_len, v_cov_len)) = grid_lens {
                let mut h_cov = vec![0i32; h_cov_len];
                let mut v_cov = vec![0i32; v_cov_len];

                accumulate_rule_coverage(&h_rules, &ys, &xs, num_cols, h_stride, &mut h_cov, |r| {
                    (r.center_y(), r.left, r.right)
                });
                accumulate_rule_coverage(&v_rules, &xs, &ys, num_rows, v_stride, &mut v_cov, |r| {
                    (r.center_x(), r.top, r.bottom)
                });

                // Extract closed rectangular faces (1x1, colspan, rowspan, and 2D merged cells)
                // by traversing connected components across open grid edges (`h_cov == 0` /
                // `v_cov == 0`). A component is a valid merged cell iff every outer edge has
                // positive rule coverage (including outer grid boundaries) and the visited
                // interval count equals the area of its grid bounding box.
                let mut table_cell_count = 0usize;
                let mut visited = vec![false; num_rows * num_cols];
                let mut stack: Vec<(usize, usize)> = Vec::new();
                'rows: for start_r in 0..num_rows {
                    for start_c in 0..num_cols {
                        if table_cell_count >= MAX_TABLE_CELL_OBSTACLES {
                            break 'rows;
                        }
                        let start_idx = start_r * num_cols + start_c;
                        if visited[start_idx] {
                            continue;
                        }
                        visited[start_idx] = true;
                        stack.clear();
                        stack.push((start_r, start_c));
                        let mut min_r = start_r;
                        let mut max_r = start_r;
                        let mut min_c = start_c;
                        let mut max_c = start_c;
                        let mut cell_count = 0usize;
                        let mut closed = true;

                        while let Some((r, c)) = stack.pop() {
                            cell_count += 1;
                            min_r = min_r.min(r);
                            max_r = max_r.max(r);
                            min_c = min_c.min(c);
                            max_c = max_c.max(c);

                            // Top edge
                            if h_cov[r * h_stride + c] == 0 {
                                if r == 0 {
                                    closed = false;
                                } else {
                                    let next_idx = (r - 1) * num_cols + c;
                                    if !visited[next_idx] {
                                        visited[next_idx] = true;
                                        stack.push((r - 1, c));
                                    }
                                }
                            }
                            // Bottom edge
                            if h_cov[(r + 1) * h_stride + c] == 0 {
                                if r + 1 == num_rows {
                                    closed = false;
                                } else {
                                    let next_idx = (r + 1) * num_cols + c;
                                    if !visited[next_idx] {
                                        visited[next_idx] = true;
                                        stack.push((r + 1, c));
                                    }
                                }
                            }
                            // Left edge
                            if v_cov[c * v_stride + r] == 0 {
                                if c == 0 {
                                    closed = false;
                                } else {
                                    let next_idx = r * num_cols + (c - 1);
                                    if !visited[next_idx] {
                                        visited[next_idx] = true;
                                        stack.push((r, c - 1));
                                    }
                                }
                            }
                            // Right edge
                            if v_cov[(c + 1) * v_stride + r] == 0 {
                                if c + 1 == num_cols {
                                    closed = false;
                                } else {
                                    let next_idx = r * num_cols + (c + 1);
                                    if !visited[next_idx] {
                                        visited[next_idx] = true;
                                        stack.push((r, c + 1));
                                    }
                                }
                            }
                        }

                        let expected_cells = (max_r - min_r + 1) * (max_c - min_c + 1);
                        if closed && cell_count == expected_cells {
                            let x0 = xs[min_c];
                            let x1 = xs[max_c + 1];
                            let y0 = ys[min_r];
                            let y1 = ys[max_r + 1];
                            if (x1 - x0) >= 14.0 && (y1 - y0) >= 10.0 {
                                obstacles.push(PageObstacle::new(
                                    ObstacleKind::TableCell,
                                    PdfRect {
                                        left: x0,
                                        top: y0,
                                        right: x1,
                                        bottom: y1,
                                    },
                                    true,
                                ));
                                table_cell_count += 1;
                            }
                        }
                    }
                }
            }
        }
    }

    // 2b. Coalesce touching same-color ShadedCard strips and exclude decorative curved,
    //     off-canvas, or text-straddling ShadedCard shapes while preserving TableCell/StrokeBox.
    refine_shaded_card_obstacles(&mut obstacles, &text_frames, page_w, page_h);

    // 3. Detect page footer zone and tag footer text node IDs so flowing paragraphs stay above it.
    let mut footer_ids: HashSet<String> = HashSet::new();

    if !text_frames.is_empty() {
        let mut sizes: Vec<f32> = text_frames
            .iter()
            .filter(|tf| !tf.text.trim().is_empty() && !tf.is_invisible())
            .filter_map(|tf| tf.runs.first().map(|r| r.font_size_pt))
            .collect();
        sizes.sort_by(|a, b| a.total_cmp(b));
        let median_size = sizes.get(sizes.len() / 2).copied().unwrap_or(11.0);

        let footer_zone_top = (page_h - 62.0).max(page_h * 0.88);
        let footer_rule = obstacles.iter().find(|o| {
            o.kind == ObstacleKind::HorizontalRule
                && o.bounds_pt.top >= (page_h - 84.0).max(page_h * 0.82)
                && o.bounds_pt.width() >= page_w * 0.20
        });

        let mut footer_min_top = f32::INFINITY;
        for tf in &text_frames {
            let trimmed = tf.text.trim();
            if trimmed.is_empty() || tf.is_invisible() {
                continue;
            }
            let fs = tf.runs.first().map(|r| r.font_size_pt).unwrap_or(11.0);
            let is_below_footer_rule = footer_rule
                .map(|r| tf.bounds_pt.top >= r.bounds_pt.bottom - 2.0)
                .unwrap_or(false);
            let is_in_bottom_strip =
                tf.bounds_pt.bottom >= page_h - 48.0 && tf.bounds_pt.top >= footer_zone_top;
            let looks_like_footer_text = trimmed.len() <= 80
                && fs <= median_size + 0.5
                && (looks_like_footer_content(trimmed)
                    || is_below_footer_rule
                    || tf.bounds_pt.bottom >= page_h - 38.0);

            if is_below_footer_rule || (is_in_bottom_strip && looks_like_footer_text) {
                // Verify gap above relative to non-footer body nodes so we never misclassify
                // the bottom line of an ordinary single-column paragraph reaching down the page.
                let nearest_above = text_frames
                    .iter()
                    .filter(|other| {
                        other.id != tf.id
                            && !other.text.trim().is_empty()
                            && !other.is_invisible()
                            && other.bounds_pt.bottom < tf.bounds_pt.top
                            && other.bounds_pt.right > tf.bounds_pt.left - 80.0
                            && other.bounds_pt.left < tf.bounds_pt.right + 80.0
                    })
                    .map(|other| tf.bounds_pt.top - other.bounds_pt.bottom)
                    .fold(f32::INFINITY, f32::min);
                if is_below_footer_rule
                    || nearest_above >= (fs * 1.45).max(16.0)
                    || !nearest_above.is_finite()
                {
                    footer_ids.insert(tf.id.clone());
                    footer_min_top = footer_min_top.min(tf.bounds_pt.top);
                }
            }
        }

        if let Some(rule) = footer_rule {
            footer_min_top = footer_min_top.min(rule.bounds_pt.top);
        }
        if footer_min_top.is_finite() {
            obstacles.push(PageObstacle::new(
                ObstacleKind::Footer,
                PdfRect {
                    left: 0.0,
                    top: (footer_min_top - 4.0).max(0.0),
                    right: page_w,
                    bottom: page_h,
                },
                false,
            ));
        }
    }

    (obstacles, footer_ids)
}

fn accumulate_rule_coverage(
    rules: &[PdfRect],
    axis_coords: &[f32],
    span_coords: &[f32],
    span_cells: usize,
    stride: usize,
    cov: &mut [i32],
    extract: impl Fn(&PdfRect) -> (f32, f32, f32),
) {
    let num_axis = axis_coords.len();
    for r in rules {
        let (center, span_start, span_end) = extract(r);
        let s_start = span_coords.partition_point(|&c| {
            !matches!(
                span_start.partial_cmp(&(c + 6.0)),
                Some(std::cmp::Ordering::Less | std::cmp::Ordering::Equal)
            )
        });
        let s_end = span_coords
            .partition_point(|&c| span_end >= c - 6.0)
            .saturating_sub(1)
            .min(span_cells);
        if s_start >= s_end {
            continue;
        }
        let mut a_idx = axis_coords.partition_point(|&a| a < center - 4.0 - 1e-3);
        while a_idx < num_axis && axis_coords[a_idx] <= center + 4.0 + 1e-3 {
            if (center - axis_coords[a_idx]).abs() <= 4.0 {
                let off = a_idx * stride;
                cov[off + s_start] += 1;
                cov[off + s_end] -= 1;
            }
            a_idx += 1;
        }
    }
    for a_idx in 0..num_axis {
        let off = a_idx * stride;
        let mut acc = 0i32;
        for s_idx in 0..span_cells {
            acc += cov[off + s_idx];
            cov[off + s_idx] = acc;
        }
    }
}

fn is_off_canvas_decorative(bounds: PdfRect, page_w: f32, page_h: f32) -> bool {
    bounds.left < -OFF_CANVAS_OVERSHOOT_PT
        || bounds.top < -OFF_CANVAS_OVERSHOOT_PT
        || bounds.right > page_w + OFF_CANVAS_OVERSHOOT_PT
        || bounds.bottom > page_h + OFF_CANVAS_OVERSHOOT_PT
}

#[derive(Clone, Copy)]
enum StripAxis {
    /// Stacked vertically (primary = Y, cross = X), separated by horizontal boundaries.
    Vertical,
    /// Adjacent horizontally (primary = X, cross = Y), separated by vertical boundaries.
    Horizontal,
}

impl StripAxis {
    #[inline]
    fn rect_spans(self, rect: PdfRect) -> (f32, f32, f32, f32) {
        match self {
            StripAxis::Vertical => (rect.top, rect.bottom, rect.left, rect.right),
            StripAxis::Horizontal => (rect.left, rect.right, rect.top, rect.bottom),
        }
    }

    #[inline]
    fn boundary_overlap_floor(self) -> f32 {
        match self {
            StripAxis::Vertical => 12.0,
            StripAxis::Horizontal => 8.0,
        }
    }
}

fn has_boundary_between(
    first: PdfRect,
    second: PdfRect,
    boundaries: &[(f32, f32, f32)],
    axis: StripAxis,
) -> bool {
    if boundaries.is_empty() {
        return false;
    }
    let (first_p0, first_p1, first_c0, first_c1) = axis.rect_spans(first);
    let (second_p0, second_p1, second_c0, second_c1) = axis.rect_spans(second);
    let seam_lo = first_p1.min(second_p0) - SHADED_STRIP_VERTICAL_TOUCH_TOL_PT;
    let seam_hi = first_p1.max(second_p0) + SHADED_STRIP_VERTICAL_TOUCH_TOL_PT;
    let combined_lo = first_p0.min(second_p0) + 2.0;
    let combined_hi = first_p1.max(second_p1) - 2.0;
    if combined_lo >= combined_hi {
        return false;
    }
    let shared_c0 = first_c0.max(second_c0);
    let shared_c1 = first_c1.min(second_c1);
    let shared_cross = shared_c1 - shared_c0;
    if shared_cross <= 0.0 {
        return false;
    }

    let overlap_floor = axis.boundary_overlap_floor();
    let mut idx = boundaries.partition_point(|&(p, _, _)| p < seam_lo);
    while idx < boundaries.len() && boundaries[idx].0 <= seam_hi {
        let (bp, bc0, bc1) = boundaries[idx];
        if bp > combined_lo && bp < combined_hi {
            let overlap = bc1.min(shared_c1) - bc0.max(shared_c0);
            let min_span = shared_cross.min((bc1 - bc0).max(0.0));
            if overlap >= (min_span * 0.5).max(overlap_floor).min(shared_cross) {
                return true;
            }
        }
        idx += 1;
    }
    false
}

fn coalesce_shaded_strips(
    mut shaded: Vec<PageObstacle>,
    boundaries: &[(f32, f32, f32)],
    axis: StripAxis,
) -> (Vec<PageObstacle>, bool) {
    shaded.sort_by(|a, b| {
        let (ap0, _, ac0, _) = axis.rect_spans(a.bounds_pt);
        let (bp0, _, bc0, _) = axis.rect_spans(b.bounds_pt);
        ap0.total_cmp(&bp0).then_with(|| ac0.total_cmp(&bc0))
    });

    struct ActiveStrip {
        obs: PageObstacle,
        anchor_c0: f32,
        anchor_c1: f32,
    }

    let mut active: Vec<ActiveStrip> = Vec::new();
    let mut coalesced: Vec<PageObstacle> = Vec::with_capacity(shaded.len());
    let mut merged_any = false;

    for cur in shaded {
        let (cur_p0, _, cur_c0, cur_c1) = axis.rect_spans(cur.bounds_pt);
        let mut i = 0;
        while i < active.len() {
            let (_, active_p1, _, _) = axis.rect_spans(active[i].obs.bounds_pt);
            if active_p1 + SHADED_STRIP_VERTICAL_TOUCH_TOL_PT < cur_p0 {
                coalesced.push(active.swap_remove(i).obs);
            } else {
                i += 1;
            }
        }

        if let Some(cand) = active.iter_mut().find(|cand| {
            let (_, cand_p1, _, _) = axis.rect_spans(cand.obs.bounds_pt);
            cand.obs.fill_argb == cur.fill_argb
                && (cand.anchor_c0 - cur_c0).abs() <= SHADED_STRIP_EDGE_ALIGN_TOL_PT
                && (cand.anchor_c1 - cur_c1).abs() <= SHADED_STRIP_EDGE_ALIGN_TOL_PT
                && cur_p0 <= cand_p1 + SHADED_STRIP_VERTICAL_TOUCH_TOL_PT
                && !has_boundary_between(cand.obs.bounds_pt, cur.bounds_pt, boundaries, axis)
        }) {
            cand.obs.bounds_pt.left = cand.obs.bounds_pt.left.min(cur.bounds_pt.left);
            cand.obs.bounds_pt.top = cand.obs.bounds_pt.top.min(cur.bounds_pt.top);
            cand.obs.bounds_pt.right = cand.obs.bounds_pt.right.max(cur.bounds_pt.right);
            cand.obs.bounds_pt.bottom = cand.obs.bounds_pt.bottom.max(cur.bounds_pt.bottom);
            cand.obs.is_container = true;
            merged_any = true;
        } else {
            active.push(ActiveStrip {
                obs: cur,
                anchor_c0: cur_c0,
                anchor_c1: cur_c1,
            });
        }
    }
    coalesced.extend(active.into_iter().map(|a| a.obs));
    (coalesced, merged_any)
}

fn shaded_card_straddles_text(
    card: PdfRect,
    text_rects: &[PdfRect],
    prefix_max_bot: &[f32],
) -> bool {
    if text_rects.is_empty() {
        return false;
    }
    let end = text_rects.partition_point(|r| r.top <= card.bottom);
    if end == 0 {
        return false;
    }
    let start = prefix_max_bot[..end].partition_point(|&mb| mb < card.top);
    for &tf in &text_rects[start..end] {
        if contains_with_slack(card, tf, CONTAINER_CONTAINMENT_SLACK_PT) {
            continue;
        }
        let ov_x = card.right.min(tf.right) - card.left.max(tf.left);
        let ov_y = card.bottom.min(tf.bottom) - card.top.max(tf.top);
        if ov_x <= STRADDLE_OVERLAP_MIN_X_PT || ov_y <= 2.0 || ov_y < tf.height() * 0.35 {
            continue;
        }
        let outside_margin = (card.left - tf.left)
            .max(tf.right - card.right)
            .max(card.top - tf.top)
            .max(tf.bottom - card.bottom);
        if outside_margin > STRADDLE_OUTSIDE_MIN_PT {
            return true;
        }
    }
    false
}

fn refine_shaded_card_obstacles(
    obstacles: &mut Vec<PageObstacle>,
    text_frames: &[&TextFrameNode],
    page_w: f32,
    page_h: f32,
) {
    if !obstacles.iter().any(|o| o.kind == ObstacleKind::ShadedCard) {
        return;
    }

    // Collect horizontal & vertical separation boundaries from rules and TableCell edges.
    let mut h_boundaries: Vec<(f32, f32, f32)> = Vec::new();
    let mut v_boundaries: Vec<(f32, f32, f32)> = Vec::new();
    let mut shaded: Vec<PageObstacle> = Vec::new();
    let mut non_shaded: Vec<PageObstacle> = Vec::with_capacity(obstacles.len());

    for obs in obstacles.drain(..) {
        match obs.kind {
            ObstacleKind::ShadedCard => {
                if !obs.is_curved && !is_off_canvas_decorative(obs.bounds_pt, page_w, page_h) {
                    shaded.push(obs);
                }
            }
            ObstacleKind::HorizontalRule => {
                h_boundaries.push((
                    obs.bounds_pt.center_y(),
                    obs.bounds_pt.left,
                    obs.bounds_pt.right,
                ));
                non_shaded.push(obs);
            }
            ObstacleKind::VerticalRule => {
                v_boundaries.push((
                    obs.bounds_pt.center_x(),
                    obs.bounds_pt.top,
                    obs.bounds_pt.bottom,
                ));
                non_shaded.push(obs);
            }
            ObstacleKind::TableCell => {
                h_boundaries.push((obs.bounds_pt.top, obs.bounds_pt.left, obs.bounds_pt.right));
                h_boundaries.push((
                    obs.bounds_pt.bottom,
                    obs.bounds_pt.left,
                    obs.bounds_pt.right,
                ));
                v_boundaries.push((obs.bounds_pt.left, obs.bounds_pt.top, obs.bounds_pt.bottom));
                v_boundaries.push((obs.bounds_pt.right, obs.bounds_pt.top, obs.bounds_pt.bottom));
                non_shaded.push(obs);
            }
            _ => non_shaded.push(obs),
        }
    }

    h_boundaries.sort_by(|a, b| a.0.total_cmp(&b.0));
    v_boundaries.sort_by(|a, b| a.0.total_cmp(&b.0));

    // Coalesce touching/overlapping same-color ShadedCard strips (both stacked per-line strips and
    // 9-slice callout padding tiles) in O(S log S) passes until convergence (bounded to 4 rounds).
    let mut coalesced = shaded;
    for _ in 0..4 {
        let (after_v, merged_v) =
            coalesce_shaded_strips(coalesced, &h_boundaries, StripAxis::Vertical);
        let (after_h, merged_h) =
            coalesce_shaded_strips(after_v, &v_boundaries, StripAxis::Horizontal);
        coalesced = after_h;
        if !merged_v && !merged_h {
            break;
        }
    }

    // Exclude any remaining ShadedCard that partially straddles text lines without enclosing them.
    let mut text_rects: Vec<PdfRect> = text_frames
        .iter()
        .filter(|tf| {
            !tf.text.trim().is_empty() && !tf.is_invisible() && !is_frame_fully_clipped_out(tf)
        })
        .map(|tf| tf.bounds_pt)
        .collect();
    text_rects.sort_by(|a, b| a.top.total_cmp(&b.top));
    let mut prefix_max_bot = Vec::with_capacity(text_rects.len());
    let mut max_bot = f32::NEG_INFINITY;
    for r in &text_rects {
        max_bot = max_bot.max(r.bottom);
        prefix_max_bot.push(max_bot);
    }

    coalesced
        .retain(|card| !shaded_card_straddles_text(card.bounds_pt, &text_rects, &prefix_max_bot));

    *obstacles = non_shaded;
    obstacles.extend(coalesced);
}

fn looks_like_footer_content(text: &str) -> bool {
    let lower = text.to_ascii_lowercase();
    let trimmed = lower.trim();
    if trimmed.chars().all(|c| c.is_ascii_digit()) && trimmed.len() <= 4 {
        return true;
    }
    trimmed.contains("page ")
        || trimmed.starts_with("©")
        || trimmed.contains("confidential")
        || trimmed.contains("copyright")
        || trimmed.contains("all rights reserved")
        || trimmed.contains("http://")
        || trimmed.contains("https://")
}

/// Core Line -> Column -> Paragraph reconstruction pass.
///
/// Preserves single-line test/label/cell nodes unless vertical lines prove wrapped paragraph
/// continuation (via column/card bounds or Tagged PDF `<P>` structure blocks) so existing
/// line invariants remain untouched while multi-line columns & paragraphs edit as cohesive boxes.
pub(crate) fn reconstruct_columns_and_paragraphs_owned(
    raw_lines: Vec<ParsedChild>,
    obstacles: &[PageObstacle],
    footer_ids: &HashSet<String>,
    page_w: f32,
    page_h: f32,
    font_atlas: &FontAtlas,
) -> (Vec<Arc<SceneNode>>, Vec<ColumnRegion>) {
    let mut non_text: Vec<(usize, Arc<SceneNode>)> = Vec::new();
    let mut text_lines: Vec<(usize, TextFrameNode)> = Vec::new();

    for (orig_idx, node) in raw_lines.into_iter().enumerate() {
        match node {
            ParsedChild::Text(tf_box) => {
                let mut owned = *tf_box;
                owned.original_bounds_pt = owned.bounds_pt;
                owned.original_lines = Arc::new(vec![OriginalLineMetrics {
                    start_char: 0,
                    end_char: owned.text.chars().count(),
                    bounds_pt: owned.bounds_pt,
                    baseline_y_pt: owned.bounds_pt.bottom,
                    left_pt: owned.bounds_pt.left,
                    right_pt: owned.bounds_pt.right,
                    soft_wrapped_after: false,
                }]);
                text_lines.push((orig_idx, owned));
            }
            ParsedChild::Other(other) => non_text.push((orig_idx, other)),
        }
    }

    if text_lines.is_empty() {
        let out: Vec<Arc<SceneNode>> = non_text.into_iter().map(|(_, n)| n).collect();
        let cols = Vec::new();
        return (out, cols);
    }

    // 1. Identify full enclosing container sets and tightest enclosing container (`ShadedCard`,
    //    `StrokeBox`, `TableCell`, `ClipPath`) for each line, preferring `TableCell` on equal area.
    let container_index = YIntervalIndex::from_items(
        obstacles
            .iter()
            .enumerate()
            .filter_map(|(idx, obs)| {
                is_enclosing_container_candidate(obs, page_w, page_h)
                    .then_some((idx, obs.bounds_pt))
            })
            .collect(),
    );
    let mut enclosing_arena: Vec<usize> = Vec::new();
    let mut enclosing_ranges: Vec<std::ops::Range<usize>> = Vec::with_capacity(text_lines.len());
    let mut enc_scratch: Vec<usize> = Vec::new();
    let mut containers: Vec<Option<usize>> = Vec::with_capacity(text_lines.len());
    for (_, tf) in &text_lines {
        container_index.collect_enclosing_containers(
            tf.bounds_pt,
            CONTAINER_CONTAINMENT_SLACK_PT,
            &mut enc_scratch,
        );
        let mut best_idx: Option<(usize, f32)> = None;
        for &o_idx in &enc_scratch {
            let obs = &obstacles[o_idx];
            let area = obs.bounds_pt.width() * obs.bounds_pt.height();
            let is_better = match best_idx {
                None => true,
                Some((prev_i, prev_area)) => {
                    area < prev_area - 1e-2
                        || ((area - prev_area).abs() <= 1e-2
                            && obs.kind == ObstacleKind::TableCell
                            && obstacles[prev_i].kind != ObstacleKind::TableCell)
                }
            };
            if is_better {
                best_idx = Some((o_idx, area));
            }
        }
        containers.push(best_idx.map(|(i, _)| i));
        let start = enclosing_arena.len();
        enclosing_arena.extend_from_slice(&enc_scratch);
        enclosing_ranges.push(start..enclosing_arena.len());
    }

    // 2. Partition page into vertical Y-bands & detect side-by-side columns in each band.
    let mut col_regions: Vec<ColumnRegion> = Vec::new();
    let mut line_col_bounds: Vec<PdfRect> = vec![
        PdfRect {
            left: 0.0,
            top: 0.0,
            right: page_w,
            bottom: page_h,
        };
        text_lines.len()
    ];

    assign_column_bounds(
        ColumnAssignmentInput {
            text_lines: &text_lines,
            containers: &containers,
            obstacles,
            footer_ids,
            page_w,
            page_h,
        },
        &mut line_col_bounds,
        &mut col_regions,
    );

    // 3. Assign column/wrap bounds per line BEFORE clustering, then cluster lines inside each
    //    shared column box into logical paragraphs.
    for (idx, (_, tf)) in text_lines.iter_mut().enumerate() {
        let col = line_col_bounds[idx];
        tf.column_bounds_pt = Some(col);
        if tf.leading_pt <= 0.0 {
            let fs = tf.runs.first().map(|r| r.font_size_pt).unwrap_or(12.0);
            let comb = tf.text_matrix_before.concat(tf.ctm_before);
            let scale_y = comb.c.hypot(comb.d).max(0.1);
            let tl = (tf.text_state_after.leading * scale_y).abs();
            tf.leading_pt = if tl >= fs * 0.85 && tl <= fs * 3.5 {
                tl
            } else {
                fs * 1.25
            };
            tf.original_leading_pt = tf.leading_pt;
        }
        if visual_angle_abs(tf) < 1.5 {
            tf.wrap_width_pt = default_line_wrap_width(tf, col, page_w);
        }
    }

    // Build vertical zones per column so lines cluster strictly within matching column boxes.
    // Group indices by column region key (full enclosing container set + quantized horizontal bin).
    let mut col_buckets: Vec<ColumnBucket> = Vec::new();
    {
        let mut bucket_index: HashMap<(&[usize], i32), Vec<usize>> = HashMap::new();
        for idx in 0..text_lines.len() {
            let tf = &text_lines[idx].1;
            if footer_ids.contains(&tf.id)
                || tf.text.trim().is_empty()
                || tf.is_invisible()
                || is_frame_fully_clipped_out(tf)
            {
                continue;
            }
            let enc_range = enclosing_ranges[idx].clone();
            let enc_set = &enclosing_arena[enc_range.clone()];
            let c_idx = containers[idx];
            let col_rect = line_col_bounds[idx];
            assign_line_to_column_bucket(
                idx,
                enc_range,
                enc_set,
                c_idx,
                col_rect,
                &mut col_buckets,
                &mut bucket_index,
            );
        }
    }

    // Also keep footer lines untouched in `footer_indices`.
    // Record group plans during the read-only pass, then move owned `TextFrameNode`s out
    // without cloning constituent line payloads.
    struct ParagraphGroupPlan {
        min_orig_idx: usize,
        group_indices: Vec<usize>,
        join_decisions: Vec<LineJoinDecision>,
        col_rect: PdfRect,
        edit_wrap_right: f32,
        container_idx: Option<usize>,
    }
    let mut group_plans: Vec<ParagraphGroupPlan> = Vec::new();
    let mut consumed = vec![false; text_lines.len()];

    let obstacle_y_index = YIntervalIndex::from_items(
        obstacles
            .iter()
            .enumerate()
            .map(|(o_idx, obs)| (o_idx, obs.bounds_pt))
            .collect(),
    );
    let non_empty_text_y_index = YIntervalIndex::from_items(
        text_lines
            .iter()
            .enumerate()
            .filter_map(|(idx, (_, tf))| {
                if tf.text.trim().is_empty() {
                    None
                } else {
                    Some((idx, tf.bounds_pt))
                }
            })
            .collect(),
    );
    let mut in_chain_marks = vec![0u32; text_lines.len()];
    let mut in_chain_stamp: u32 = 0;
    let mut cached_core_checks: Vec<(usize, CoreMergeInfo)> = Vec::new();
    let mut chain_leading = RunningMedianLeading::default();
    let mut group_leading = RunningMedianLeading::default();

    for ColumnBucket {
        enc_range,
        container_idx: c_idx,
        col_rect,
        mut indices,
    } in col_buckets
    {
        let enc_set = &enclosing_arena[enc_range];
        indices.sort_by(|&a, &b| {
            let ta = &text_lines[a].1;
            let tb = &text_lines[b].1;
            ta.bounds_pt
                .top
                .total_cmp(&tb.bounds_pt.top)
                .then_with(|| ta.bounds_pt.left.total_cmp(&tb.bounds_pt.left))
        });

        // Estimate the effective right wrap edge for lines in this column bucket.
        let inferred_wrap_right = infer_column_right_edge(
            &indices
                .iter()
                .map(|&i| &text_lines[i].1)
                .collect::<Vec<_>>(),
            c_idx.map(|ci| obstacles[ci].bounds_pt),
            col_rect,
            page_w,
        );

        let mut i = 0usize;
        let mut open_margin_free_until = 0usize;
        while i < indices.len() {
            let head_idx = indices[i];
            if consumed[head_idx] {
                i += 1;
                continue;
            }
            let known_open_margin_free_len = open_margin_free_until.saturating_sub(i);
            cached_core_checks.clear();
            let detect_merge_ctx = ParagraphMergeContext {
                enclosing_containers: enc_set,
                container_idx: c_idx,
                col_rect,
                wrap_right: inferred_wrap_right,
                obstacles,
                obstacle_y_index: &obstacle_y_index,
            };
            let wrap_bounds = detect_local_narrow_wrap_right(
                NarrowWrapLines {
                    remaining_indices: &indices[i..],
                    consumed: &consumed,
                    text_lines: &text_lines,
                    known_open_margin_free_len,
                    non_empty_text_y_index: &non_empty_text_y_index,
                },
                &detect_merge_ctx,
                NarrowWrapScratch {
                    in_chain_marks: &mut in_chain_marks,
                    in_chain_stamp: &mut in_chain_stamp,
                    chain_leading: &mut chain_leading,
                    cached_core_checks: &mut cached_core_checks,
                },
                font_atlas,
            );
            if wrap_bounds.open_margin_free_len > 1 {
                open_margin_free_until =
                    open_margin_free_until.max(i + wrap_bounds.open_margin_free_len);
            }
            let join_wrap_right = wrap_bounds.join_wrap_right;
            let edit_wrap_right = wrap_bounds.edit_wrap_right;
            let reuse_core_checks = join_wrap_right.to_bits() == inferred_wrap_right.to_bits();
            let join_merge_ctx = ParagraphMergeContext {
                wrap_right: join_wrap_right,
                ..detect_merge_ctx
            };
            let mut cached_step_cursor = 0usize;
            let mut group_indices = vec![head_idx];
            let mut join_decisions: Vec<LineJoinDecision> = Vec::new();
            consumed[head_idx] = true;
            group_leading.clear();

            while i + 1 < indices.len() {
                let next_idx = indices[i + 1];
                if consumed[next_idx] {
                    break;
                }
                let Some(&prev_idx) = group_indices.last() else {
                    break;
                };
                let prev_node = &text_lines[prev_idx].1;
                let first_node = &text_lines[group_indices[0]].1;
                let next_node = &text_lines[next_idx].1;
                let precomputed_core = if reuse_core_checks {
                    cached_core_checks
                        .get(cached_step_cursor)
                        .and_then(|&(step_idx, info)| {
                            if step_idx == next_idx {
                                cached_step_cursor += 1;
                                Some(info)
                            } else {
                                None
                            }
                        })
                } else {
                    None
                };

                if let Some(decision) = can_merge_paragraph_line(
                    ParagraphLineCandidate {
                        first: first_node,
                        prev: prev_node,
                        next: next_node,
                        cur_group_len: group_indices.len(),
                        measured_leading: group_leading.median(),
                    },
                    precomputed_core,
                    &join_merge_ctx,
                    font_atlas,
                ) {
                    consumed[next_idx] = true;
                    group_leading.push(next_node.bounds_pt.bottom - prev_node.bounds_pt.bottom);
                    group_indices.push(next_idx);
                    join_decisions.push(decision);
                    i += 1;
                } else {
                    break;
                }
            }

            let min_orig_idx = group_indices
                .iter()
                .map(|&gi| text_lines[gi].0)
                .min()
                .unwrap_or(0);
            group_plans.push(ParagraphGroupPlan {
                min_orig_idx,
                group_indices,
                join_decisions,
                col_rect,
                edit_wrap_right,
                container_idx: c_idx,
            });
            i += 1;
        }
    }

    let sibling_y_index = YIntervalIndex::from_items(
        text_lines
            .iter()
            .enumerate()
            .filter_map(|(idx, (_, tf))| {
                if tf.text.trim().is_empty() || tf.is_invisible() || is_frame_fully_clipped_out(tf)
                {
                    None
                } else {
                    Some((idx, tf.bounds_pt))
                }
            })
            .collect(),
    );

    let mut text_slots: Vec<(usize, Option<TextFrameNode>)> = text_lines
        .into_iter()
        .map(|(orig_idx, tf)| (orig_idx, Some(tf)))
        .collect();
    let mut merged_entries: Vec<(usize, TextFrameNode)> =
        Vec::with_capacity(group_plans.len() + text_slots.len());

    for plan in group_plans {
        if plan.group_indices.len() == 1 {
            let line_idx = plan.group_indices[0];
            if let Some(mut single) = text_slots[line_idx].1.take() {
                finalize_single_line_box_metadata(
                    &mut single,
                    SingleLineBoxContext {
                        col_rect: plan.col_rect,
                        inferred_wrap_right: plan.edit_wrap_right,
                        has_container: plan.container_idx.is_some(),
                        line_idx,
                        enclosing_containers: &enclosing_arena[enclosing_ranges[line_idx].clone()],
                        obstacles,
                        obstacle_y_index: &obstacle_y_index,
                        sibling_y_index: &sibling_y_index,
                        page_w,
                    },
                );
                populate_text_frame_baselines(&mut single);
                merged_entries.push((plan.min_orig_idx, single));
            }
        } else {
            let owned_lines: Vec<(usize, TextFrameNode)> = plan
                .group_indices
                .iter()
                .filter_map(|&gi| text_slots[gi].1.take().map(|tf| (gi, tf)))
                .collect();
            if owned_lines.len() == 1 {
                if let Some((line_idx, mut single)) = owned_lines.into_iter().next() {
                    finalize_single_line_box_metadata(
                        &mut single,
                        SingleLineBoxContext {
                            col_rect: plan.col_rect,
                            inferred_wrap_right: plan.edit_wrap_right,
                            has_container: plan.container_idx.is_some(),
                            line_idx,
                            enclosing_containers: &enclosing_arena
                                [enclosing_ranges[line_idx].clone()],
                            obstacles,
                            obstacle_y_index: &obstacle_y_index,
                            sibling_y_index: &sibling_y_index,
                            page_w,
                        },
                    );
                    populate_text_frame_baselines(&mut single);
                    merged_entries.push((plan.min_orig_idx, single));
                }
            } else if owned_lines.len() > 1 {
                let owned_nodes: Vec<TextFrameNode> =
                    owned_lines.into_iter().map(|(_, tf)| tf).collect();
                let para = build_merged_paragraph_node(
                    owned_nodes,
                    &plan.join_decisions,
                    plan.col_rect,
                    plan.edit_wrap_right,
                    obstacles,
                    plan.container_idx,
                );
                merged_entries.push((plan.min_orig_idx, para));
            }
        }
    }

    // Re-add any unconsumed lines (such as footer lines).
    for (idx, (orig_idx, slot)) in text_slots.into_iter().enumerate() {
        if let Some(mut tf) = slot {
            let col_rect = line_col_bounds[idx];
            finalize_single_line_box_metadata(
                &mut tf,
                SingleLineBoxContext {
                    col_rect,
                    inferred_wrap_right: col_rect.right,
                    has_container: containers[idx].is_some(),
                    line_idx: idx,
                    enclosing_containers: &enclosing_arena[enclosing_ranges[idx].clone()],
                    obstacles,
                    obstacle_y_index: &obstacle_y_index,
                    sibling_y_index: &sibling_y_index,
                    page_w,
                },
            );
            populate_text_frame_baselines(&mut tf);
            merged_entries.push((orig_idx, tf));
        }
    }

    let mut combined: Vec<(usize, Arc<SceneNode>)> = non_text;
    for (orig_idx, tf) in merged_entries {
        combined.push((orig_idx, Arc::new(SceneNode::TextFrame(Box::new(tf)))));
    }
    combined.sort_by_key(|(orig_idx, _)| *orig_idx);

    (combined.into_iter().map(|(_, n)| n).collect(), col_regions)
}

fn contains_with_slack(outer: PdfRect, inner: PdfRect, slack: f32) -> bool {
    inner.left >= outer.left - slack
        && inner.right <= outer.right + slack
        && inner.top >= outer.top - slack
        && inner.bottom <= outer.bottom + slack
}

fn is_frame_fully_clipped_out(tf: &TextFrameNode) -> bool {
    let Some(clip_rect) = crate::scene::clip_paths_bbox(&tf.clip_paths) else {
        return false;
    };
    if clip_rect.left >= clip_rect.right || clip_rect.top >= clip_rect.bottom {
        return true;
    }
    !rects_intersect(tf.bounds_pt, clip_rect)
}

fn clip_path_right_limit(clips: &[ClipPath]) -> f32 {
    let mut limit = f32::INFINITY;
    for cp in clips {
        let mut max_x = f32::NEG_INFINITY;
        for op in &cp.ops {
            match *op {
                OutlineOp::MoveTo(x, _) | OutlineOp::LineTo(x, _) => max_x = max_x.max(x),
                OutlineOp::QuadTo(x1, _, x2, _) => max_x = max_x.max(x1).max(x2),
                OutlineOp::CubicTo(x1, _, x2, _, x3, _) => max_x = max_x.max(x1).max(x2).max(x3),
                OutlineOp::Close => {}
            }
        }
        if max_x.is_finite() {
            limit = limit.min(max_x);
        }
    }
    limit
}

fn default_line_wrap_width(tf: &TextFrameNode, col: PdfRect, page_w: f32) -> f32 {
    let fs = tf.runs.first().map(|r| r.font_size_pt).unwrap_or(12.0);
    let clip_right = clip_path_right_limit(&tf.clip_paths);
    let hard_right = col.right.min(clip_right).min(page_w - 12.0);
    let to_right = (hard_right - tf.bounds_pt.left).max(tf.bounds_pt.width() + 2.0);
    to_right.max(fs * 6.0)
}

const TIGHT_SINGLE_LINE_SLACK_PT: f32 = 10.0;
const HORIZONTAL_RUNWAY_CLEARANCE_PT: f32 = 2.0;

struct ColumnBucket {
    enc_range: std::ops::Range<usize>,
    container_idx: Option<usize>,
    col_rect: PdfRect,
    indices: Vec<usize>,
}

const COLUMN_BUCKET_X_TOL_PT: f32 = 6.0;

#[inline]
fn column_bucket_x_bin(left_pt: f32) -> i32 {
    (f64::from(left_pt) / f64::from(COLUMN_BUCKET_X_TOL_PT)).floor() as i32
}

fn assign_line_to_column_bucket<'a>(
    line_idx: usize,
    enc_range: std::ops::Range<usize>,
    enc_set: &'a [usize],
    container_idx: Option<usize>,
    col_rect: PdfRect,
    col_buckets: &mut Vec<ColumnBucket>,
    bucket_index: &mut HashMap<(&'a [usize], i32), Vec<usize>>,
) {
    let x_bin = column_bucket_x_bin(col_rect.left);
    let mut matched_bucket: Option<usize> = None;
    for probe_bin in x_bin.saturating_sub(1)..=x_bin.saturating_add(1) {
        if let Some(candidates) = bucket_index.get(&(enc_set, probe_bin)) {
            for &b_idx in candidates {
                if matched_bucket.is_some_and(|best| b_idx >= best) {
                    break;
                }
                let br = col_buckets[b_idx].col_rect;
                if (br.left - col_rect.left).abs() <= COLUMN_BUCKET_X_TOL_PT
                    && (br.right - col_rect.right).abs() <= COLUMN_BUCKET_X_TOL_PT
                    && br.top <= col_rect.bottom
                    && col_rect.top <= br.bottom
                {
                    matched_bucket = Some(b_idx);
                    break;
                }
            }
        }
    }
    if let Some(b_idx) = matched_bucket {
        let bucket = &mut col_buckets[b_idx];
        bucket.col_rect.top = bucket.col_rect.top.min(col_rect.top);
        bucket.col_rect.bottom = bucket.col_rect.bottom.max(col_rect.bottom);
        bucket.indices.push(line_idx);
    } else {
        let new_b_idx = col_buckets.len();
        col_buckets.push(ColumnBucket {
            enc_range,
            container_idx,
            col_rect,
            indices: vec![line_idx],
        });
        bucket_index
            .entry((enc_set, x_bin))
            .or_default()
            .push(new_b_idx);
    }
}

/// Scans the frame's vertical band (`bounds_pt.top..bounds_pt.bottom`) to find the maximum
/// collision-free right boundary bounded by enclosing container interior right edges
/// (`TableCell`, `ShadedCard`, `StrokeBox`), non-enclosing obstacles, same-band sibling text
/// frames, and the page right margin.
fn compute_single_line_horizontal_runway(
    tf: &TextFrameNode,
    line_idx: usize,
    enclosing_containers: &[usize],
    obstacles: &[PageObstacle],
    obstacle_y_index: &YIntervalIndex,
    sibling_y_index: &YIntervalIndex,
    page_w: f32,
) -> f32 {
    let mut safe_right = page_w - 12.0;
    let band_top = tf.bounds_pt.top;
    let band_bottom = tf.bounds_pt.bottom;

    // 1. Never expand past any enclosing container's interior right boundary.
    for &enc_idx in enclosing_containers {
        if let Some(obs) = obstacles.get(enc_idx)
            && matches!(
                obs.kind,
                ObstacleKind::TableCell | ObstacleKind::ShadedCard | ObstacleKind::StrokeBox
            )
        {
            safe_right = safe_right.min(obs.bounds_pt.right - HORIZONTAL_RUNWAY_CLEARANCE_PT);
        }
    }

    let band_lo = band_top - 2.0;
    let band_hi = band_bottom + 2.0;

    // 2. Stop before any non-enclosing obstacle to the right intersecting the vertical band (with 2pt vertical buffer).
    obstacle_y_index.for_each_overlapping_y(band_lo, band_hi, |o_idx, r| {
        if enclosing_containers.contains(&o_idx) {
            return;
        }
        let obs = &obstacles[o_idx];
        if is_perimeter_rule_of_enclosing_table_cell(obs, enclosing_containers, obstacles) {
            return;
        }
        if r.top - 2.0 < band_bottom
            && r.bottom + 2.0 > band_top
            && r.left >= tf.bounds_pt.right - 2.0
        {
            safe_right = safe_right.min(r.left - HORIZONTAL_RUNWAY_CLEARANCE_PT);
        }
    });

    // 3. Stop before any same-band sibling text frame to the right (with 2pt vertical buffer).
    sibling_y_index.for_each_overlapping_y(band_lo, band_hi, |other_idx, other_rect| {
        if other_idx == line_idx {
            return;
        }
        if other_rect.top - 2.0 < band_bottom
            && other_rect.bottom + 2.0 > band_top
            && other_rect.left >= tf.bounds_pt.right - 2.0
        {
            safe_right = safe_right.min(other_rect.left - HORIZONTAL_RUNWAY_CLEARANCE_PT);
        }
    });

    safe_right
}

struct SingleLineBoxContext<'a> {
    col_rect: PdfRect,
    inferred_wrap_right: f32,
    has_container: bool,
    line_idx: usize,
    enclosing_containers: &'a [usize],
    obstacles: &'a [PageObstacle],
    obstacle_y_index: &'a YIntervalIndex,
    sibling_y_index: &'a YIntervalIndex,
    page_w: f32,
}

fn finalize_single_line_box_metadata(tf: &mut TextFrameNode, ctx: SingleLineBoxContext<'_>) {
    let SingleLineBoxContext {
        col_rect,
        inferred_wrap_right,
        has_container,
        line_idx,
        enclosing_containers,
        obstacles,
        obstacle_y_index,
        sibling_y_index,
        page_w,
    } = ctx;
    if visual_angle_abs(tf) >= 1.5 {
        tf.alignment = TextAlignment::Left;
        tf.original_alignment = TextAlignment::Left;
        tf.original_bounds_pt = tf.bounds_pt;
        tf.column_bounds_pt = Some(tf.bounds_pt);
        return;
    }
    let fs = tf.runs.first().map(|r| r.font_size_pt).unwrap_or(12.0);
    let effective_col = PdfRect {
        left: col_rect.left,
        top: col_rect.top,
        right: col_rect.right.max(tf.bounds_pt.right),
        bottom: col_rect.bottom.max(tf.bounds_pt.bottom),
    };
    tf.column_bounds_pt = Some(effective_col);

    // Center-aligned standalone line detection (when inside container or wide symmetric margins).
    let line_center = tf.bounds_pt.center_x();
    let box_center = effective_col.center_x();
    let left_margin = tf.bounds_pt.left - effective_col.left;
    let right_margin = effective_col.right - tf.bounds_pt.right;
    if (line_center - box_center).abs() <= 8.0
        && left_margin >= 24.0
        && right_margin >= 24.0
        && tf.bounds_pt.width() < effective_col.width() * 0.72
    {
        tf.alignment = TextAlignment::Center;
        tf.wrap_width_pt = effective_col.width().max(tf.bounds_pt.width() + 2.0);
    } else if right_margin <= 6.0
        && left_margin >= effective_col.width() * 0.35
        && tf.bounds_pt.width() < effective_col.width() * 0.60
    {
        tf.alignment = TextAlignment::Right;
        tf.wrap_width_pt =
            (effective_col.right - effective_col.left).max(tf.bounds_pt.width() + 2.0);
    } else {
        let clip_right = clip_path_right_limit(&tf.clip_paths);
        let limit_right = if has_container {
            inferred_wrap_right.min(clip_right)
        } else {
            effective_col.right.min(clip_right)
        };
        let mut wrap_width = (limit_right - tf.bounds_pt.left)
            .max(tf.bounds_pt.width() + 2.0)
            .max(fs * 6.0);
        if !is_frame_fully_clipped_out(tf)
            && !tf.is_invisible()
            && !tf.text.trim().is_empty()
            && wrap_width - tf.bounds_pt.width() <= TIGHT_SINGLE_LINE_SLACK_PT
        {
            let safe_right = compute_single_line_horizontal_runway(
                tf,
                line_idx,
                enclosing_containers,
                obstacles,
                obstacle_y_index,
                sibling_y_index,
                page_w,
            );
            wrap_width = wrap_width.max(safe_right - tf.bounds_pt.left);
        }
        tf.wrap_width_pt = wrap_width;
    }
    tf.original_alignment = tf.alignment;
    tf.original_bounds_pt = tf.bounds_pt;
}

struct FreeIntervalIndex {
    /// `(left, right)` sorted by `left` ascending.
    by_left: Vec<(f32, f32)>,
    /// `prefix_max_right[i] = max_{j <= i} by_left[j].1`.
    prefix_max_right: Vec<f32>,
    /// `(left, right)` sorted by `right` ascending.
    by_right: Vec<(f32, f32)>,
    /// `suffix_min_left[i] = min_{j >= i} by_right[j].0`.
    suffix_min_left: Vec<f32>,
}

impl FreeIntervalIndex {
    fn from_indices(indices: &[usize], text_lines: &[(usize, TextFrameNode)]) -> Self {
        let mut by_left: Vec<(f32, f32)> = indices
            .iter()
            .map(|&idx| {
                let b = text_lines[idx].1.bounds_pt;
                (b.left, b.right)
            })
            .collect();
        by_left.sort_by(|a, b| a.0.total_cmp(&b.0).then_with(|| a.1.total_cmp(&b.1)));
        let mut prefix_max_right = Vec::with_capacity(by_left.len());
        let mut cur_max = f32::NEG_INFINITY;
        for &(_, r) in &by_left {
            cur_max = cur_max.max(r);
            prefix_max_right.push(cur_max);
        }

        let mut by_right = by_left.clone();
        by_right.sort_by(|a, b| a.1.total_cmp(&b.1).then_with(|| a.0.total_cmp(&b.0)));
        let mut suffix_min_left = vec![f32::INFINITY; by_right.len()];
        let mut cur_min = f32::INFINITY;
        for i in (0..by_right.len()).rev() {
            cur_min = cur_min.min(by_right[i].0);
            suffix_min_left[i] = cur_min;
        }

        Self {
            by_left,
            prefix_max_right,
            by_right,
            suffix_min_left,
        }
    }

    /// Returns true iff some interval satisfies `left < x_left_limit && right > x_right_limit`.
    #[inline]
    fn has_crossing(&self, x_left_limit: f32, x_right_limit: f32) -> bool {
        let count = self.by_left.partition_point(|&(l, _)| l < x_left_limit);
        count > 0 && self.prefix_max_right[count - 1] > x_right_limit
    }

    /// Minimum `left` among all intervals with `right > x_right_limit` (or `+inf` if none).
    #[inline]
    fn min_left_crossing_right_of(&self, x_right_limit: f32) -> f32 {
        let idx = self.by_right.partition_point(|&(_, r)| r <= x_right_limit);
        if idx < self.by_right.len() {
            self.suffix_min_left[idx]
        } else {
            f32::INFINITY
        }
    }

    /// Maximum `right` among all intervals with `left < x_left_limit` (or `-inf` if none).
    #[inline]
    fn max_right_crossing_left_of(&self, x_left_limit: f32) -> f32 {
        let count = self.by_left.partition_point(|&(l, _)| l < x_left_limit);
        if count > 0 {
            self.prefix_max_right[count - 1]
        } else {
            f32::NEG_INFINITY
        }
    }
}

struct YIntervalIndex {
    /// `(line_idx, bounds)` sorted by `bounds.top` ascending.
    items: Vec<(usize, PdfRect)>,
    /// `prefix_max_bottom[i] = max_{j <= i} items[j].1.bottom`.
    prefix_max_bottom: Vec<f32>,
}

impl YIntervalIndex {
    fn from_items(mut items: Vec<(usize, PdfRect)>) -> Self {
        items.sort_by(|a, b| a.1.top.total_cmp(&b.1.top));
        let mut prefix_max_bottom = Vec::with_capacity(items.len());
        let mut cur_max = f32::NEG_INFINITY;
        for &(_, b) in &items {
            cur_max = cur_max.max(b.bottom);
            prefix_max_bottom.push(cur_max);
        }
        Self {
            items,
            prefix_max_bottom,
        }
    }

    fn from_indices(indices: &[usize], text_lines: &[(usize, TextFrameNode)]) -> Self {
        let items: Vec<(usize, PdfRect)> = indices
            .iter()
            .map(|&idx| (idx, text_lines[idx].1.bounds_pt))
            .collect();
        Self::from_items(items)
    }

    /// Collects all item indices whose bounds enclose `rect` within `slack`, sorted in ascending
    /// original index order so container-set equality and tie-breaking match linear scans exactly.
    fn collect_enclosing_containers(&self, rect: PdfRect, slack: f32, out: &mut Vec<usize>) {
        out.clear();
        if rect.left.is_nan() || rect.right.is_nan() || rect.top.is_nan() || rect.bottom.is_nan() {
            return;
        }
        let top_limit = rect.top.max(rect.bottom) + slack + 1e-3;
        let bottom_limit = rect.top.min(rect.bottom) - slack - 1e-3;
        let mut i = self.items.partition_point(|&(_, b)| b.top <= top_limit);
        while i > 0 {
            i -= 1;
            if self.prefix_max_bottom[i] < bottom_limit {
                break;
            }
            let (o_idx, b) = self.items[i];
            if contains_with_slack(b, rect, slack) {
                out.push(o_idx);
            }
        }
        out.sort_unstable();
    }

    /// Invokes `f(idx, bounds)` for every item overlapping `[y_lo, y_hi]` (with 1e-3 slack for
    /// floating-point boundary safety).
    #[inline]
    fn for_each_overlapping_y(&self, y_lo: f32, y_hi: f32, mut f: impl FnMut(usize, PdfRect)) {
        if y_lo.is_nan() || y_hi.is_nan() {
            return;
        }
        let top_limit = y_hi + 1e-3;
        let bottom_limit = y_lo - 1e-3;
        let mut i = self.items.partition_point(|&(_, b)| b.top <= top_limit);
        while i > 0 {
            i -= 1;
            if self.prefix_max_bottom[i] < bottom_limit {
                break;
            }
            let (idx, b) = self.items[i];
            if b.bottom >= bottom_limit {
                f(idx, b);
            }
        }
    }

    /// Returns `true` as soon as `pred(idx, bounds)` returns `true` for any item overlapping
    /// `[y_lo, y_hi]` (with 1e-3 slack for floating-point boundary safety).
    #[inline]
    fn any_overlapping_y(
        &self,
        y_lo: f32,
        y_hi: f32,
        mut pred: impl FnMut(usize, PdfRect) -> bool,
    ) -> bool {
        if y_lo.is_nan() || y_hi.is_nan() {
            return false;
        }
        let top_limit = y_hi + 1e-3;
        let bottom_limit = y_lo - 1e-3;
        let mut i = self.items.partition_point(|&(_, b)| b.top <= top_limit);
        while i > 0 {
            i -= 1;
            if self.prefix_max_bottom[i] < bottom_limit {
                break;
            }
            let (idx, b) = self.items[i];
            if b.bottom >= bottom_limit && pred(idx, b) {
                return true;
            }
        }
        false
    }

    /// Returns true iff some item satisfies
    /// `b.bottom >= y_lo && b.top <= y_hi && b.left < x_left_limit && b.right > x_right_limit`.
    #[inline]
    fn has_y_crossing(&self, y_lo: f32, y_hi: f32, x_left_limit: f32, x_right_limit: f32) -> bool {
        let mut i = self.items.partition_point(|&(_, b)| b.top <= y_hi);
        while i > 0 {
            i -= 1;
            if self.prefix_max_bottom[i] < y_lo {
                break;
            }
            let b = self.items[i].1;
            if b.bottom >= y_lo && b.left < x_left_limit && b.right > x_right_limit {
                return true;
            }
        }
        false
    }

    /// Computes `(min_right_blocker, max_left_blocker)` over all items overlapping `[y_lo, y_hi]`:
    /// - `min_right_blocker = min { b.left | b.right > right_edge + 1.5 }`
    /// - `max_left_blocker  = max { b.right | b.left < left_edge - 1.5 }`
    #[inline]
    fn row_blockers(&self, y_lo: f32, y_hi: f32, left_edge: f32, right_edge: f32) -> (f32, f32) {
        let mut min_right_blocker = f32::INFINITY;
        let mut max_left_blocker = f32::NEG_INFINITY;
        let mut i = self.items.partition_point(|&(_, b)| b.top <= y_hi);
        while i > 0 {
            i -= 1;
            if self.prefix_max_bottom[i] < y_lo {
                break;
            }
            let b = self.items[i].1;
            if b.bottom >= y_lo {
                if b.right > right_edge + COLUMN_BLOCKER_MARGIN {
                    min_right_blocker = min_right_blocker.min(b.left);
                }
                if b.left < left_edge - COLUMN_BLOCKER_MARGIN {
                    max_left_blocker = max_left_blocker.max(b.right);
                }
            }
        }
        (min_right_blocker, max_left_blocker)
    }
}

const COLUMN_LINE_GAP_MIN: f32 = 14.0;
const COLUMN_OBSTACLE_GAP_MIN: f32 = 10.0;
const COLUMN_OVERLAP_RATIO_MIN: f32 = 0.35;
const COLUMN_OVERLAP_HEIGHT_MIN: f32 = 6.0;
const COLUMN_BLOCKER_MARGIN: f32 = 1.5;
const COLUMN_Y_CROSSING_INSET: f32 = 1.0;

struct ActiveXSet {
    by_left: Vec<(usize, PdfRect)>,
    by_right: Vec<(usize, PdfRect)>,
}

impl ActiveXSet {
    fn new() -> Self {
        Self {
            by_left: Vec::new(),
            by_right: Vec::new(),
        }
    }

    #[inline]
    fn evict_above(&mut self, y_top: f32) {
        self.by_left.retain(|&(_, b)| b.bottom > y_top);
        self.by_right.retain(|&(_, b)| b.bottom > y_top);
    }

    fn insert_slice(&mut self, added: &[(usize, PdfRect)]) {
        if added.is_empty() {
            return;
        }
        if added.len() == 1 {
            let item = added[0];
            let pos_l = self.by_left.partition_point(|&(_, b)| b.left < item.1.left);
            self.by_left.insert(pos_l, item);
            let pos_r = self
                .by_right
                .partition_point(|&(_, b)| b.right < item.1.right);
            self.by_right.insert(pos_r, item);
        } else {
            self.by_left.extend_from_slice(added);
            self.by_left.sort_by(|a, b| a.1.left.total_cmp(&b.1.left));
            self.by_right.extend_from_slice(added);
            self.by_right
                .sort_by(|a, b| a.1.right.total_cmp(&b.1.right));
        }
    }

    fn advance_window(
        &mut self,
        sorted_by_top: &[(usize, PdfRect)],
        cursor: &mut usize,
        y_top: f32,
        y_bottom: f32,
    ) {
        self.evict_above(y_top);
        let start = *cursor;
        while *cursor < sorted_by_top.len() && sorted_by_top[*cursor].1.top < y_bottom {
            *cursor += 1;
        }
        if *cursor > start {
            // Only insert items that haven't already ended above `y_top`.
            let added: Vec<(usize, PdfRect)> = sorted_by_top[start..*cursor]
                .iter()
                .copied()
                .filter(|&(_, b)| b.bottom > y_top)
                .collect();
            self.insert_slice(&added);
        }
    }

    /// Scans rightward ascending over `by_left` and then leftward descending over `by_right`
    /// for candidates separated from `ba` by at least `min_gap` and meeting the vertical overlap
    /// threshold, applying optional `(min_right_blocker, max_left_blocker)` early exits.
    fn scan_gutter_candidates(
        &self,
        ba: PdfRect,
        min_gap: f32,
        blockers: Option<(f32, f32)>,
        skip_self: Option<usize>,
        use_min_height: bool,
        mut on_candidate: impl FnMut(usize, PdfRect, f32, f32),
    ) {
        let fixed_min_overlap =
            ba.height().max(COLUMN_OVERLAP_HEIGHT_MIN) * COLUMN_OVERLAP_RATIO_MIN;

        let right_start = self
            .by_left
            .partition_point(|&(_, bb)| bb.left < ba.right + min_gap);
        for &(b, bb) in &self.by_left[right_start..] {
            if let Some((min_right_blocker, _)) = blockers
                && min_right_blocker < bb.left - COLUMN_BLOCKER_MARGIN
            {
                break;
            }
            if skip_self == Some(b) {
                continue;
            }
            let overlap_y = ba.bottom.min(bb.bottom) - ba.top.max(bb.top);
            let min_overlap = if use_min_height {
                ba.height().min(bb.height()).max(COLUMN_OVERLAP_HEIGHT_MIN)
                    * COLUMN_OVERLAP_RATIO_MIN
            } else {
                fixed_min_overlap
            };
            if overlap_y < min_overlap {
                continue;
            }
            on_candidate(b, bb, ba.right, bb.left);
        }

        let left_end = self
            .by_right
            .partition_point(|&(_, bb)| bb.right <= ba.left - min_gap);
        for &(b, bb) in self.by_right[..left_end].iter().rev() {
            if let Some((_, max_left_blocker)) = blockers
                && max_left_blocker > bb.right + COLUMN_BLOCKER_MARGIN
            {
                break;
            }
            if skip_self == Some(b) {
                continue;
            }
            let overlap_y = ba.bottom.min(bb.bottom) - ba.top.max(bb.top);
            let min_overlap = if use_min_height {
                ba.height().min(bb.height()).max(COLUMN_OVERLAP_HEIGHT_MIN)
                    * COLUMN_OVERLAP_RATIO_MIN
            } else {
                fixed_min_overlap
            };
            if overlap_y < min_overlap {
                continue;
            }
            on_candidate(b, bb, bb.right, ba.left);
        }
    }
}

struct ColumnAssignmentInput<'a> {
    text_lines: &'a [(usize, TextFrameNode)],
    containers: &'a [Option<usize>],
    obstacles: &'a [PageObstacle],
    footer_ids: &'a HashSet<String>,
    page_w: f32,
    page_h: f32,
}

fn assign_column_bounds(
    input: ColumnAssignmentInput<'_>,
    out_col_bounds: &mut [PdfRect],
    out_col_regions: &mut Vec<ColumnRegion>,
) {
    let ColumnAssignmentInput {
        text_lines,
        containers,
        obstacles,
        footer_ids,
        page_w,
        page_h,
    } = input;
    // Partition vertical Y-zones across full-width horizontal rules and genuine multi-column
    // intervals so a single-column title above a 2-column body does not suppress column detection,
    // while pure single-column sections produce zero per-line Y-splits.
    let mut split_ys: Vec<f32> = vec![0.0, page_h];
    let mut rule_ys: Vec<f32> = Vec::new();
    let mut vert_rules: Vec<PdfRect> = Vec::new();
    let mut visual_obstacles: Vec<(usize, PdfRect)> = Vec::new();
    for (o_idx, obs) in obstacles.iter().enumerate() {
        match obs.kind {
            ObstacleKind::HorizontalRule => {
                if obs.bounds_pt.width() >= page_w * 0.45 {
                    let ry = obs.bounds_pt.center_y();
                    split_ys.push(ry);
                    rule_ys.push(ry);
                }
            }
            ObstacleKind::VerticalRule => {
                let cx = obs.bounds_pt.center_x();
                if cx > 36.0 && cx < page_w - 36.0 {
                    vert_rules.push(obs.bounds_pt);
                }
            }
            ObstacleKind::ShadedCard
            | ObstacleKind::StrokeBox
            | ObstacleKind::Image
            | ObstacleKind::TableCell => {
                visual_obstacles.push((o_idx, obs.bounds_pt));
            }
            ObstacleKind::Footer => {}
        }
    }
    rule_ys.sort_by(|a, b| a.total_cmp(b));
    visual_obstacles.sort_by(|a, b| a.1.top.total_cmp(&b.1.top));
    let mut visual_obs_prefix_max_bot = Vec::with_capacity(visual_obstacles.len());
    {
        let mut cur_max = f32::NEG_INFINITY;
        for &(_, b) in &visual_obstacles {
            cur_max = cur_max.max(b.bottom);
            visual_obs_prefix_max_bot.push(cur_max);
        }
    }

    let has_rule_strictly_between = |lo: f32, hi: f32| -> bool {
        if rule_ys.is_empty() || !matches!(lo.partial_cmp(&hi), Some(std::cmp::Ordering::Less)) {
            return false;
        }
        let idx = rule_ys.partition_point(|&ry| ry <= lo);
        idx < rule_ys.len() && rule_ys[idx] < hi
    };

    // Pre-scan horizontal non-footer lines and side-by-side obstacles to locate vertical intervals
    // containing genuine multi-column pairs (matching the gutter criteria below).
    let horiz_indices: Vec<usize> = text_lines
        .iter()
        .enumerate()
        .filter_map(|(idx, (_, tf))| {
            let rot_zero = visual_angle_abs(tf) < 1.5;
            if rot_zero
                && !tf.text.trim().is_empty()
                && !tf.is_invisible()
                && !is_frame_fully_clipped_out(tf)
                && !footer_ids.contains(&tf.id)
            {
                Some(idx)
            } else {
                None
            }
        })
        .collect();
    let free_horiz_indices: Vec<usize> = horiz_indices
        .iter()
        .copied()
        .filter(|&idx| containers[idx].is_none())
        .collect();

    let free_y_index = YIntervalIndex::from_indices(&free_horiz_indices, text_lines);

    #[derive(Clone)]
    struct MultiColSpan {
        top: f32,
        bottom: f32,
        gx0: f32,
        gx1: f32,
        min_gap: f32,
    }

    let mut raw_spans: Vec<MultiColSpan> = Vec::new();

    // 1. Uncrossed VerticalRule obstacles.
    for &vb in &vert_rules {
        if vb.height() >= 12.0 {
            let gx = vb.center_x();
            let crossed =
                free_y_index.has_y_crossing(vb.top + 6.0, vb.bottom - 6.0, gx - 2.0, gx + 2.0);
            if !crossed {
                raw_spans.push(MultiColSpan {
                    top: vb.top,
                    bottom: vb.bottom,
                    gx0: gx - 2.0,
                    gx1: gx + 2.0,
                    min_gap: 2.0,
                });
            }
        }
    }

    // 2. Vertically overlapping line pairs (gap >= 14pt) and line-beside-obstacle pairs (gap >= 10pt)
    //    via Y-sweep with active X-sorted sets and row-blocker early exit.
    let mut horiz_by_top: Vec<(usize, PdfRect)> = horiz_indices
        .iter()
        .map(|&idx| (idx, text_lines[idx].1.bounds_pt))
        .collect();
    horiz_by_top.sort_by(|a, b| a.1.top.total_cmp(&b.1.top));

    let mut active_horiz = ActiveXSet::new();
    let mut active_obs = ActiveXSet::new();
    let mut h_cursor = 0usize;
    let mut o_cursor = 0usize;

    for &(a, ba) in &free_y_index.items {
        active_horiz.advance_window(&horiz_by_top, &mut h_cursor, ba.top, ba.bottom);

        // Line-line pairs in `active_horiz`: rightward (`bb.left >= ba.right + 14.0`) and
        // leftward (`bb.right <= ba.left - 14.0`).
        active_horiz.scan_gutter_candidates(
            ba,
            COLUMN_LINE_GAP_MIN,
            None,
            Some(a),
            true,
            |_b, bb, gx0, gx1| {
                let pair_top = ba.top.min(bb.top);
                let pair_bot = ba.bottom.max(bb.bottom);
                if !free_y_index.has_y_crossing(
                    pair_top + COLUMN_Y_CROSSING_INSET,
                    pair_bot - COLUMN_Y_CROSSING_INSET,
                    gx1 - COLUMN_BLOCKER_MARGIN,
                    gx0 + COLUMN_BLOCKER_MARGIN,
                ) {
                    raw_spans.push(MultiColSpan {
                        top: pair_top,
                        bottom: pair_bot,
                        gx0,
                        gx1,
                        min_gap: COLUMN_OBSTACLE_GAP_MIN,
                    });
                }
            },
        );

        // Line-obstacle pairs in `active_obs` with row-blocker early exit.
        if !visual_obstacles.is_empty() {
            active_obs.advance_window(&visual_obstacles, &mut o_cursor, ba.top, ba.bottom);

            if !active_obs.by_left.is_empty() {
                let blockers = free_y_index.row_blockers(
                    ba.top + COLUMN_Y_CROSSING_INSET,
                    ba.bottom - COLUMN_Y_CROSSING_INSET,
                    ba.left,
                    ba.right,
                );
                active_obs.scan_gutter_candidates(
                    ba,
                    COLUMN_OBSTACLE_GAP_MIN,
                    Some(blockers),
                    None,
                    false,
                    |_o, _ob, gx0, gx1| {
                        raw_spans.push(MultiColSpan {
                            top: ba.top,
                            bottom: ba.bottom,
                            gx0,
                            gx1,
                            min_gap: COLUMN_OBSTACLE_GAP_MIN,
                        });
                    },
                );
            }
        }
    }

    if !raw_spans.is_empty() {
        raw_spans.sort_by(|a, b| {
            a.top
                .total_cmp(&b.top)
                .then_with(|| a.bottom.total_cmp(&b.bottom))
        });

        #[derive(Clone, Copy)]
        struct ActiveGutter {
            gx0: f32,
            gx1: f32,
            min_gap: f32,
        }

        struct MultiColInterval {
            top: f32,
            bottom: f32,
            gutters: Vec<ActiveGutter>,
            /// If `Some(b)`, every gutter in `gutters` has already been tightened over `[top, b]`.
            tightened_bottom: Option<f32>,
        }

        // Tightens a gutter `(gx0, gx1)` against free horizontal lines in `[y_top, y_bot]`.
        // When `prev_tightened_bot` is `Some(prev_b)`, only lines newly entering
        // `(prev_b - 1.0, y_bot - 1.0]` need to be checked because lines in `[y_top, prev_b]`
        // are already strictly outside `(gx0, gx1)`.
        let tighten_gutter = |g: ActiveGutter,
                              y_top: f32,
                              y_bot: f32,
                              prev_tightened_bot: Option<f32>|
         -> Option<ActiveGutter> {
            let mut eff_l = g.gx0;
            let mut eff_r = g.gx1;
            if eff_r - eff_l < g.min_gap {
                return None;
            }
            let y_lo = y_top + 1.0;
            let y_hi = y_bot - 1.0;
            let end = free_y_index.items.partition_point(|&(_, b)| b.top <= y_hi);
            let start = if let Some(prev_b) = prev_tightened_bot {
                if y_bot <= prev_b {
                    return Some(ActiveGutter {
                        gx0: eff_l,
                        gx1: eff_r,
                        min_gap: g.min_gap,
                    });
                }
                free_y_index.items[..end].partition_point(|&(_, b)| b.top <= prev_b - 1.0)
            } else {
                free_y_index.prefix_max_bottom[..end].partition_point(|&mb| mb < y_lo)
            };

            for &(_, bk) in &free_y_index.items[start..end] {
                if bk.bottom < y_lo {
                    continue;
                }
                if bk.right <= eff_l || bk.left >= eff_r {
                    continue;
                }
                if bk.left <= eff_l && bk.right >= eff_r {
                    return None;
                }
                if bk.left <= eff_l {
                    eff_l = eff_l.max(bk.right);
                } else if bk.right >= eff_r {
                    eff_r = eff_r.min(bk.left);
                } else {
                    return None;
                }
                if eff_r - eff_l < g.min_gap {
                    return None;
                }
            }
            if eff_r - eff_l >= g.min_gap {
                Some(ActiveGutter {
                    gx0: eff_l,
                    gx1: eff_r,
                    min_gap: g.min_gap,
                })
            } else {
                None
            }
        };

        let crosses_any_gutter = |b: PdfRect, gutters: &[ActiveGutter]| -> bool {
            gutters.iter().any(|g| {
                let mid = (g.gx0 + g.gx1) * 0.5;
                b.left < mid - 1.5 && b.right > mid + 1.5
            })
        };

        let mut intervals: Vec<MultiColInterval> = Vec::new();
        for span in raw_spans {
            let span_g = ActiveGutter {
                gx0: span.gx0,
                gx1: span.gx1,
                min_gap: span.min_gap,
            };
            let merged_gutters: Option<Vec<ActiveGutter>> = if let Some(cur) = intervals.last() {
                let new_top = cur.top.min(span.top);
                let new_bot = cur.bottom.max(span.bottom);
                let separated_by_rule =
                    has_rule_strictly_between(cur.bottom.min(span.top), cur.bottom.max(span.top));
                if separated_by_rule {
                    None
                } else {
                    // Combine overlapping gutters by intersection; keep distinct gutters separate.
                    let mut candidates = cur.gutters.clone();
                    let mut added_new_gutter = false;
                    if let Some(existing) = candidates
                        .iter_mut()
                        .find(|g| g.gx0 <= span_g.gx1 && span_g.gx0 <= g.gx1)
                    {
                        existing.gx0 = existing.gx0.max(span_g.gx0);
                        existing.gx1 = existing.gx1.min(span_g.gx1);
                        existing.min_gap = existing.min_gap.min(span_g.min_gap);
                    } else {
                        candidates.push(span_g);
                        added_new_gutter = true;
                    }
                    let existing_count = if added_new_gutter {
                        candidates.len() - 1
                    } else {
                        candidates.len()
                    };
                    let mut tightened = Vec::with_capacity(candidates.len());
                    let mut all_valid = true;
                    for (idx, g) in candidates.into_iter().enumerate() {
                        let prev_bot = if idx < existing_count {
                            cur.tightened_bottom
                        } else {
                            None
                        };
                        if let Some(tg) = tighten_gutter(g, new_top, new_bot, prev_bot) {
                            tightened.push(tg);
                        } else {
                            all_valid = false;
                            break;
                        }
                    }
                    if all_valid { Some(tightened) } else { None }
                }
            } else {
                None
            };

            if let (Some(tightened), Some(cur)) = (merged_gutters, intervals.last_mut()) {
                cur.top = cur.top.min(span.top);
                cur.bottom = cur.bottom.max(span.bottom);
                cur.gutters = tightened;
                cur.tightened_bottom = Some(cur.bottom);
            } else {
                intervals.push(MultiColInterval {
                    top: span.top,
                    bottom: span.bottom,
                    gutters: vec![span_g],
                    tightened_bottom: None,
                });
            }
        }

        // Extend each multi-column interval over immediately consecutive non-crossing lines
        // (e.g. a short final line of an uneven-length column) so column paragraphs stay intact.
        for iv in &mut intervals {
            // Extend downward using binary search on `prefix_max_bottom`.
            let down_start = free_y_index
                .prefix_max_bottom
                .partition_point(|&mb| mb <= iv.bottom);
            for &(k, bk) in &free_y_index.items[down_start..] {
                if bk.bottom <= iv.bottom {
                    continue;
                }
                let tf = &text_lines[k].1;
                let fs = tf.runs.first().map(|r| r.font_size_pt).unwrap_or(12.0);
                if bk.top - iv.bottom > fs * 1.85 {
                    break;
                }
                if bk.width() >= page_w * 0.56 || crosses_any_gutter(bk, &iv.gutters) {
                    break;
                }
                if has_rule_strictly_between(iv.bottom, bk.center_y()) {
                    break;
                }
                iv.bottom = iv.bottom.max(bk.bottom);
            }
            // Extend upward using binary search on `top`.
            let up_end = free_y_index.items.partition_point(|&(_, b)| b.top < iv.top);
            for &(k, bk) in free_y_index.items[..up_end].iter().rev() {
                let tf = &text_lines[k].1;
                let fs = tf.runs.first().map(|r| r.font_size_pt).unwrap_or(12.0);
                if iv.top - bk.bottom > fs * 1.85 {
                    break;
                }
                if bk.width() >= page_w * 0.56 || crosses_any_gutter(bk, &iv.gutters) {
                    break;
                }
                if has_rule_strictly_between(bk.center_y(), iv.top) {
                    break;
                }
                iv.top = iv.top.min(bk.top);
            }
        }

        // Emit Y-band boundaries at the top/bottom of detected multi-column intervals and around
        // any full-width line (`width >= page_w * 0.56`) crossing an active multi-column gutter.
        for iv in &intervals {
            split_ys.push((iv.top - 2.0).max(0.0));
            split_ys.push((iv.bottom + 2.0).min(page_h));
            let y_lo = iv.top - 2.0;
            let y_hi = iv.bottom + 2.0;
            let end = free_y_index.items.partition_point(|&(_, b)| b.top <= y_hi);
            let start = free_y_index.prefix_max_bottom[..end].partition_point(|&mb| mb < y_lo);
            for &(_, bk) in &free_y_index.items[start..end] {
                let cy = bk.center_y();
                if bk.width() >= page_w * 0.56
                    && cy >= y_lo
                    && cy <= y_hi
                    && crosses_any_gutter(bk, &iv.gutters)
                {
                    split_ys.push((bk.top - 2.0).max(0.0));
                    split_ys.push((bk.bottom + 2.0).min(page_h));
                }
            }
        }
    }

    split_ys.sort_by(|a, b| a.total_cmp(b));
    split_ys.dedup_by(|a, b| (*a - *b).abs() < 4.0);

    // Pre-sort horizontal non-footer lines by `center_y` for O(log N + zone_size) zone slicing.
    let mut horiz_by_cy: Vec<(f32, usize)> = horiz_indices
        .iter()
        .map(|&idx| (text_lines[idx].1.bounds_pt.center_y(), idx))
        .collect();
    horiz_by_cy.sort_by(|a, b| a.0.total_cmp(&b.0));

    let default_right_margin = 24.0;
    let mut region_counter = 0usize;

    for zone in split_ys.windows(2) {
        let z_top = zone[0];
        let z_bot = zone[1];
        if (z_bot - z_top) < 6.0 {
            continue;
        }

        // Gather horizontal non-footer text lines inside this Y-zone in O(log N + zone_size).
        let z_start = horiz_by_cy.partition_point(|&(cy, _)| cy < z_top);
        let z_end = horiz_by_cy.partition_point(|&(cy, _)| cy <= z_bot);
        if z_start >= z_end {
            continue;
        }
        let zone_indices: Vec<usize> = horiz_by_cy[z_start..z_end]
            .iter()
            .map(|&(_, idx)| idx)
            .collect();

        // Direct container-enclosed nodes share a single uniform interior column rect per container
        // so short final lines inside a shaded card or table cell stay in the same bucket.
        let mut container_rects: HashMap<usize, PdfRect> = HashMap::new();
        for &idx in &zone_indices {
            if let Some(c_idx) = containers[idx] {
                let b = text_lines[idx].1.bounds_pt;
                let box_r = obstacles[c_idx].bounds_pt;
                let entry = container_rects.entry(c_idx).or_insert(PdfRect {
                    left: b.left,
                    top: box_r.top,
                    right: b.right,
                    bottom: box_r.bottom,
                });
                entry.left = entry.left.min(b.left);
                entry.right = entry.right.max(b.right);
            }
        }
        let mut free_indices: Vec<usize> = Vec::new();
        for &idx in &zone_indices {
            if let Some(c_idx) = containers[idx] {
                let box_r = obstacles[c_idx].bounds_pt;
                let span = container_rects[&c_idx];
                let pad_x = (span.left - box_r.left).clamp(0.0, 14.0);
                let pad_r = (box_r.right - span.right).clamp(2.0, pad_x.max(6.0));
                let col_r = PdfRect {
                    left: box_r.left + pad_x.min(box_r.width() * 0.2),
                    top: box_r.top,
                    right: (box_r.right - pad_r).max(span.right + 1.0),
                    bottom: box_r.bottom,
                };
                out_col_bounds[idx] = col_r;
            } else {
                free_indices.push(idx);
            }
        }

        if free_indices.is_empty() {
            continue;
        }

        // Precompute sorted horizontal interval index with prefix max right / suffix min left
        // bounds for O(log N) gutter crossing checks.
        let free_index = FreeIntervalIndex::from_indices(&free_indices, text_lines);

        // Detect clean vertical gutters splitting side-by-side columns in `free_indices`.
        let mut gutters: Vec<f32> = Vec::new();

        // Explicit VerticalRule barriers spanning a noticeable portion of the Y-zone.
        for &vb in &vert_rules {
            if vb.bottom >= z_top + 6.0 && vb.top <= z_bot - 6.0 {
                let gx = vb.center_x();
                if !free_index.has_crossing(gx - 2.0, gx + 2.0) {
                    gutters.push(gx);
                }
            }
        }

        // Whitespace gutters between vertically overlapping lines (including boxed/card lines) OR
        // side-by-side card/image obstacles (`gap >= 14pt` / `10pt`, uncrossed by any free line
        // in Y-zone) via Y-sweep with X-sorted early exit.
        let mut free_by_top: Vec<(usize, PdfRect)> = free_indices
            .iter()
            .map(|&idx| (idx, text_lines[idx].1.bounds_pt))
            .collect();
        free_by_top.sort_by(|a, b| a.1.top.total_cmp(&b.1.top));

        let mut zone_by_top: Vec<(usize, PdfRect)> = zone_indices
            .iter()
            .map(|&idx| (idx, text_lines[idx].1.bounds_pt))
            .collect();
        zone_by_top.sort_by(|a, b| a.1.top.total_cmp(&b.1.top));

        let zone_free_min_top = free_by_top[0].1.top;
        let zone_free_max_bot = free_by_top
            .iter()
            .map(|&(_, b)| b.bottom)
            .fold(f32::NEG_INFINITY, f32::max);

        // Pre-filter visual obstacles to those overlapping this Y-zone's free-line vertical span.
        let obs_end = visual_obstacles.partition_point(|&(_, ob)| ob.top < zone_free_max_bot);
        let obs_start =
            visual_obs_prefix_max_bot[..obs_end].partition_point(|&mb| mb <= zone_free_min_top);
        let zone_obstacles: Vec<(usize, PdfRect)> = visual_obstacles[obs_start..obs_end]
            .iter()
            .copied()
            .filter(|&(_, ob)| ob.bottom > zone_free_min_top)
            .collect();

        let mut active_zone = ActiveXSet::new();
        let mut active_obs = ActiveXSet::new();
        let mut z_cursor = 0usize;
        let mut zo_cursor = 0usize;

        for &(a, ba) in &free_by_top {
            active_zone.advance_window(&zone_by_top, &mut z_cursor, ba.top, ba.bottom);

            let blockers = (
                free_index.min_left_crossing_right_of(ba.right + COLUMN_BLOCKER_MARGIN),
                free_index.max_right_crossing_left_of(ba.left - COLUMN_BLOCKER_MARGIN),
            );

            // Line candidates (`gap >= 14.0pt`): stop at first blocker.
            active_zone.scan_gutter_candidates(
                ba,
                COLUMN_LINE_GAP_MIN,
                Some(blockers),
                Some(a),
                true,
                |_b, _bb, gx0, gx1| {
                    gutters.push((gx0 + gx1) * 0.5);
                },
            );

            // Side-by-side visual obstacles (`gap >= 10.0pt`) with X-sorted early exit.
            if !zone_obstacles.is_empty() {
                active_obs.advance_window(&zone_obstacles, &mut zo_cursor, ba.top, ba.bottom);
                active_obs.scan_gutter_candidates(
                    ba,
                    COLUMN_OBSTACLE_GAP_MIN,
                    Some(blockers),
                    None,
                    false,
                    |_o, _ob, gx0, gx1| {
                        gutters.push((gx0 + gx1) * 0.5);
                    },
                );
            }
        }

        gutters.sort_by(|a, b| a.total_cmp(b));
        gutters.dedup_by(|a, b| (*a - *b).abs() < 12.0);

        // Compute horizontal column bands across gutters.
        let mut x_cuts: Vec<f32> = Vec::with_capacity(gutters.len() + 2);
        let zone_min_left = free_indices
            .iter()
            .map(|&i| text_lines[i].1.bounds_pt.left)
            .fold(f32::INFINITY, f32::min);
        let zone_max_right = free_indices
            .iter()
            .map(|&i| text_lines[i].1.bounds_pt.right)
            .fold(f32::NEG_INFINITY, f32::max);

        x_cuts.push(0.0);
        x_cuts.extend(gutters.iter().copied());
        x_cuts.push(page_w);

        for x_win in x_cuts.windows(2) {
            let bin_l = x_win[0];
            let bin_r = x_win[1];
            let col_indices: Vec<usize> = free_indices
                .iter()
                .copied()
                .filter(|&i| {
                    let cx = text_lines[i].1.bounds_pt.center_x();
                    cx >= bin_l && cx <= bin_r
                })
                .collect();
            if col_indices.is_empty() {
                continue;
            }

            let min_l = col_indices
                .iter()
                .map(|&i| text_lines[i].1.bounds_pt.left)
                .fold(f32::INFINITY, f32::min);
            let max_r = col_indices
                .iter()
                .map(|&i| text_lines[i].1.bounds_pt.right)
                .fold(f32::NEG_INFINITY, f32::max);

            let has_left_gutter = bin_l > 0.5;
            let has_right_gutter = bin_r < page_w - 0.5;

            let col_left = if has_left_gutter {
                min_l
            } else {
                zone_min_left.min(min_l)
            };
            let col_right = if has_right_gutter {
                // Bounded on the right by an explicit column gutter!
                let gutter_pad = ((bin_r - max_r) * 0.35).clamp(2.0, 12.0);
                (bin_r - gutter_pad).min(max_r + 12.0).max(max_r + 1.0)
            } else if gutters.is_empty() {
                // Single-column page region: infer margin or page margin.
                let inferred_margin = col_left.clamp(default_right_margin, 72.0);
                let symmetric_right = (page_w - inferred_margin).max(zone_max_right);
                symmetric_right.min(page_w - 18.0).max(max_r + 1.0)
            } else {
                // Rightmost column in multi-column layout: right margin symmetrical to outermost margin.
                let outer_left = zone_min_left.clamp(default_right_margin, 72.0);
                (page_w - outer_left).min(page_w - 18.0).max(max_r + 1.0)
            };

            let col_rect = PdfRect {
                left: col_left,
                top: z_top,
                right: col_right.max(col_left + 12.0),
                bottom: z_bot,
            };
            region_counter += 1;
            out_col_regions.push(ColumnRegion {
                id: format!("col_{region_counter}"),
                bounds_pt: col_rect,
            });
            for &idx in &col_indices {
                out_col_bounds[idx] = col_rect;
            }
        }
    }
}

fn infer_column_right_edge(
    col_lines: &[&TextFrameNode],
    container_box: Option<PdfRect>,
    col_rect: PdfRect,
    page_w: f32,
) -> f32 {
    if let Some(c) = container_box {
        return col_rect.right.min(c.right);
    }
    if col_rect.width() < page_w * 0.52 {
        return col_rect.right;
    }

    // For unboxed single-column areas, inspect whether >= 2 consecutive-sized lines establish
    // a narrower consistent right edge (e.g. an indented blockquote or left half block without a
    // second column next to it). Avoid treating 2 isolated short caption lines as a narrow box.
    //
    // IMPORTANT: only treat the column as narrow when it is actually INDENTED from the page's
    // primary left margin. 3+ isolated short lines that start AT the margin on an open page are
    // just short paragraphs / headings and must keep the full column wrap width; otherwise
    // bold/italic edits overflow the narrowed width and wrap mid-word, corrupting the paragraph.
    let page_left_margin = 72.0;
    let is_indented_column = col_rect.left > page_left_margin + 12.0;
    let mut rights: Vec<f32> = col_lines.iter().map(|l| l.bounds_pt.right).collect();
    rights.sort_by(|a, b| b.total_cmp(a));
    if rights.len() >= 3 && is_indented_column {
        let top_r = rights[0];
        let near_top_count = rights
            .iter()
            .filter(|&&r| (top_r - r).abs() <= 24.0)
            .count();
        if near_top_count >= 2 && (top_r - col_rect.left) >= 140.0 {
            return top_r.max(col_rect.left + 120.0);
        }
    }
    col_rect.right
}

fn starts_bold_key_prefix(node: &TextFrameNode) -> bool {
    let first_run = match node.runs.first() {
        Some(r) if r.is_bold => r,
        _ => return false,
    };
    let chars: Vec<char> = node.text.chars().collect();
    let end = first_run.end_char.min(chars.len());
    let start = first_run.start_char.min(end);
    let prefix: String = chars[start..end].iter().collect();
    let trimmed = prefix.trim();
    trimmed.ends_with(':') && trimmed.split_whitespace().count() <= 3
}

#[derive(Debug, Clone, Copy)]
struct OrdF32(f32);

impl PartialEq for OrdF32 {
    #[inline]
    fn eq(&self, other: &Self) -> bool {
        self.0.total_cmp(&other.0) == std::cmp::Ordering::Equal
    }
}

impl Eq for OrdF32 {}

impl PartialOrd for OrdF32 {
    #[inline]
    fn partial_cmp(&self, other: &Self) -> Option<std::cmp::Ordering> {
        Some(self.cmp(other))
    }
}

impl Ord for OrdF32 {
    #[inline]
    fn cmp(&self, other: &Self) -> std::cmp::Ordering {
        self.0.total_cmp(&other.0)
    }
}

/// Incremental O(log N) upper-median tracker matching `sorted[sorted.len() / 2]` exactly.
#[derive(Default)]
struct RunningMedianLeading {
    low: std::collections::BinaryHeap<OrdF32>,
    high: std::collections::BinaryHeap<std::cmp::Reverse<OrdF32>>,
}

impl RunningMedianLeading {
    #[inline]
    fn clear(&mut self) {
        self.low.clear();
        self.high.clear();
    }

    #[inline]
    fn push(&mut self, value: f32) {
        let v = OrdF32(value);
        if self.high.peek().is_none_or(|&std::cmp::Reverse(h)| v >= h) {
            self.high.push(std::cmp::Reverse(v));
        } else {
            self.low.push(v);
        }
        // Maintain invariant: `high.len() == low.len()` or `high.len() == low.len() + 1`
        // so `high.peek()` is always element `len / 2` in sorted order.
        if self.high.len() > self.low.len() + 1 {
            if let Some(std::cmp::Reverse(moved)) = self.high.pop() {
                self.low.push(moved);
            }
        } else if self.low.len() > self.high.len()
            && let Some(moved) = self.low.pop()
        {
            self.high.push(std::cmp::Reverse(moved));
        }
    }

    #[inline]
    fn median(&self) -> Option<f32> {
        self.high.peek().map(|&std::cmp::Reverse(v)| v.0)
    }
}

type CoreMergeInfo = (bool, bool, bool, bool, f32);

#[derive(Clone, Copy)]
struct ParagraphLineCandidate<'a> {
    first: &'a TextFrameNode,
    prev: &'a TextFrameNode,
    next: &'a TextFrameNode,
    cur_group_len: usize,
    measured_leading: Option<f32>,
}

#[derive(Clone, Copy)]
struct ParagraphMergeContext<'a> {
    enclosing_containers: &'a [usize],
    container_idx: Option<usize>,
    col_rect: PdfRect,
    wrap_right: f32,
    obstacles: &'a [PageObstacle],
    obstacle_y_index: &'a YIntervalIndex,
}

/// Checks if `[prev]` and `[next]` belong to the same paragraph structurally/typographically
/// before testing horizontal wrap-fill against a right edge.
fn can_merge_paragraph_line_core(
    candidate: ParagraphLineCandidate<'_>,
    ctx: &ParagraphMergeContext<'_>,
) -> Option<CoreMergeInfo> {
    let ParagraphLineCandidate {
        first,
        prev,
        next,
        cur_group_len,
        measured_leading,
    } = candidate;
    let ParagraphMergeContext {
        enclosing_containers,
        container_idx,
        col_rect,
        wrap_right: inferred_wrap_right,
        obstacles,
        obstacle_y_index,
    } = *ctx;
    if visual_angle_abs(prev) >= 1.5 || visual_angle_abs(next) >= 1.5 {
        return None;
    }

    let prev_text = prev.text.trim();
    let next_text = next.text.trim();
    if prev_text.is_empty() || next_text.is_empty() {
        return None;
    }

    // Never merge across differing Tagged PDF block structure elements.
    let same_mcid_block = prev.struct_block_id.is_some()
        && prev.struct_block_id == next.struct_block_id
        && is_paragraph_struct_tag(prev.structure_tag.as_deref());
    if prev.struct_block_id.is_some()
        && next.struct_block_id.is_some()
        && prev.struct_block_id != next.struct_block_id
    {
        return None;
    }

    // Clip paths must match closely so clipped widgets never merge with unclipped flow.
    if prev.clip_paths.len() != next.clip_paths.len() {
        return None;
    }

    // Never merge if any non-enclosing obstacle lies between `prev` and `next`.
    let band_top = prev.bounds_pt.bottom.min(next.bounds_pt.top);
    let band_bot = prev.bounds_pt.bottom.max(next.bounds_pt.top);
    let mut band_left = prev.bounds_pt.left.min(next.bounds_pt.left);
    let mut band_right = prev.bounds_pt.right.max(next.bounds_pt.right);
    if let Some(cell) = container_idx
        .and_then(|ci| obstacles.get(ci))
        .filter(|o| o.kind == ObstacleKind::TableCell)
    {
        band_left = band_left.max(cell.bounds_pt.left);
        band_right = band_right.min(cell.bounds_pt.right);
    }
    if band_left < band_right
        && obstacle_y_index.any_overlapping_y(band_top - 1.0, band_bot + 1.0, |o_idx, r| {
            if !(r.left < band_right
                && r.right > band_left
                && r.top <= band_bot + 1.0
                && r.bottom >= band_top - 1.0)
            {
                return false;
            }
            if enclosing_containers.contains(&o_idx) {
                return false;
            }
            let obs = &obstacles[o_idx];
            if is_perimeter_rule_of_enclosing_table_cell(obs, enclosing_containers, obstacles) {
                return false;
            }
            if obs.kind == ObstacleKind::TableCell
                && enclosing_containers.iter().any(|&enc_idx| {
                    obstacles.get(enc_idx).is_some_and(|cell| {
                        cell.kind == ObstacleKind::TableCell
                            && (obs.bounds_pt.right
                                <= cell.bounds_pt.left + TABLE_CELL_PERIMETER_ALIGN_TOL_PT
                                || obs.bounds_pt.left
                                    >= cell.bounds_pt.right - TABLE_CELL_PERIMETER_ALIGN_TOL_PT)
                    })
                })
            {
                return false;
            }
            true
        })
    {
        return None;
    }

    let fs_prev_first = prev.runs.first().map(|r| r.font_size_pt).unwrap_or(12.0);
    let fs_prev_last = prev
        .runs
        .last()
        .map(|r| r.font_size_pt)
        .unwrap_or(fs_prev_first);
    let fs_next = next.runs.first().map(|r| r.font_size_pt).unwrap_or(12.0);
    if (fs_prev_first - fs_next).abs() > 1.25 && (fs_prev_last - fs_next).abs() > 1.25 {
        return None;
    }
    let fs_prev = fs_prev_first;

    let dy_baseline = next.bounds_pt.bottom - prev.bounds_pt.bottom;
    if dy_baseline < fs_prev * 0.85 || dy_baseline > fs_prev * 1.85 {
        return None;
    }

    // If paragraph already has >= 2 lines, enforce tight leading stability so paragraph spacing splits cleanly.
    if cur_group_len >= 2
        && let Some(measured_leading) = measured_leading
        && (dy_baseline - measured_leading).abs() > (measured_leading * 0.24).max(3.2)
    {
        return None;
    }

    // Distinguish bold subheadings above regular body paragraphs.
    // A standalone bold subheading does NOT continue in bold on the next line: only split when
    // the NEXT line STARTS with regular text (genuine subheading -> body break). When a bold
    // line wraps mid-paragraph, its continuation line starts with bold and must STAY merged;
    // splitting here would tear a wrapped word away from its own line and destroy the paragraph.
    let prev_all_bold = !prev.runs.is_empty() && prev.runs.iter().all(|r| r.is_bold);
    let next_starts_regular = next.runs.first().is_some_and(|r| !r.is_bold);
    if cur_group_len == 1 && prev_all_bold && next_starts_regular && !same_mcid_block {
        return None;
    }

    // Separate structured key/value label lines (e.g. "Formula: ..." / "Derivative: ...") unless same MCID.
    if !same_mcid_block && starts_bold_key_prefix(next) {
        return None;
    }

    let color_prev_first = prev
        .runs
        .first()
        .map(|r| r.color_argb)
        .unwrap_or(0xFF000000);
    let color_prev_last = prev
        .runs
        .last()
        .map(|r| r.color_argb)
        .unwrap_or(color_prev_first);
    let color_next = next
        .runs
        .first()
        .map(|r| r.color_argb)
        .unwrap_or(0xFF000000);
    if color_prev_first != color_next && color_prev_last != color_next && !same_mcid_block {
        return None;
    }

    // Bullet / numbered list item boundaries split into separate list item paragraphs unless
    // both lines belong to the same Tagged PDF paragraph/list-body structure block.
    if !same_mcid_block {
        match crate::text::list_marker::classify_line_list_marker(next_text) {
            Some(
                crate::text::list_marker::ListMarkerKind::ExplicitBullet
                | crate::text::list_marker::ListMarkerKind::DelimitedMarker,
            ) => return None,
            Some(crate::text::list_marker::ListMarkerKind::AmbiguousDottedNumber) => {
                let wrap_right = inferred_wrap_right.max(prev.bounds_pt.right);
                let prev_unfilled = wrap_right - prev.bounds_pt.right > (fs_prev * 4.0).max(36.0);
                let prev_ends_sentence = prev_text.ends_with(['.', '?', '!', ':']);
                let next_all_bold = !next.runs.is_empty() && next.runs.iter().all(|r| r.is_bold);
                let distinct_heading_style =
                    (next_all_bold && !prev_all_bold) || (fs_next - fs_prev).abs() > 0.35;
                let sibling_dotted_marker = matches!(
                    crate::text::list_marker::classify_line_list_marker(first.text.trim()),
                    Some(crate::text::list_marker::ListMarkerKind::AmbiguousDottedNumber)
                ) || matches!(
                    crate::text::list_marker::classify_line_list_marker(prev_text),
                    Some(crate::text::list_marker::ListMarkerKind::AmbiguousDottedNumber)
                );
                if prev_unfilled
                    || prev_ends_sentence
                    || distinct_heading_style
                    || sibling_dotted_marker
                {
                    return None;
                }
            }
            None => {}
        }
    }

    // Horizontal alignment compatibility (same left, first-line indent, list hanging indent, center, right).
    let left_tol = (fs_prev * 0.42).max(4.5);
    let same_left = (next.bounds_pt.left - prev.bounds_pt.left).abs() <= left_tol;
    let first_line_indent = cur_group_len == 1
        && (prev.bounds_pt.left - next.bounds_pt.left) > 4.0
        && (prev.bounds_pt.left - next.bounds_pt.left) <= 42.0
        && (next.bounds_pt.left - col_rect.left).abs() <= 12.0;
    let first_is_explicit_list_marker = matches!(
        crate::text::list_marker::classify_line_list_marker(first.text.trim()),
        Some(
            crate::text::list_marker::ListMarkerKind::ExplicitBullet
                | crate::text::list_marker::ListMarkerKind::DelimitedMarker
        )
    );
    let hanging_indent = cur_group_len == 1
        && first_is_explicit_list_marker
        && (next.bounds_pt.left - prev.bounds_pt.left) > 4.0
        && (next.bounds_pt.left - prev.bounds_pt.left) <= 42.0;
    let same_hanging = cur_group_len >= 2
        && first_is_explicit_list_marker
        && (next.bounds_pt.left - prev.bounds_pt.left).abs() <= left_tol;
    let truly_centered = !same_left
        && (next.bounds_pt.center_x() - prev.bounds_pt.center_x()).abs()
            <= (fs_prev * 0.5).max(6.0)
        && prev.bounds_pt.width() >= 32.0
        && next.bounds_pt.width() >= 20.0;
    let truly_right = !same_left
        && (next.bounds_pt.right - prev.bounds_pt.right).abs() <= left_tol
        && (inferred_wrap_right - prev.bounds_pt.right).abs() <= 10.0;

    if !(same_left
        || first_line_indent
        || hanging_indent
        || same_hanging
        || truly_centered
        || truly_right)
    {
        return None;
    }

    Some((
        same_mcid_block,
        same_left,
        truly_centered,
        truly_right,
        fs_prev,
    ))
}

#[derive(Debug, Clone, Copy)]
struct LocalWrapBounds {
    join_wrap_right: f32,
    edit_wrap_right: f32,
    open_margin_free_len: usize,
}

struct NarrowWrapLines<'a> {
    remaining_indices: &'a [usize],
    consumed: &'a [bool],
    text_lines: &'a [(usize, TextFrameNode)],
    known_open_margin_free_len: usize,
    non_empty_text_y_index: &'a YIntervalIndex,
}

struct NarrowWrapScratch<'a> {
    in_chain_marks: &'a mut [u32],
    in_chain_stamp: &'a mut u32,
    chain_leading: &'a mut RunningMedianLeading,
    cached_core_checks: &'a mut Vec<(usize, CoreMergeInfo)>,
}

fn detect_local_narrow_wrap_right(
    lines: NarrowWrapLines<'_>,
    ctx: &ParagraphMergeContext<'_>,
    scratch: NarrowWrapScratch<'_>,
    font_atlas: &FontAtlas,
) -> LocalWrapBounds {
    let NarrowWrapLines {
        remaining_indices,
        consumed,
        text_lines,
        known_open_margin_free_len,
        non_empty_text_y_index,
    } = lines;
    let ParagraphMergeContext {
        container_idx,
        wrap_right: inferred_wrap_right,
        obstacle_y_index,
        ..
    } = *ctx;
    let NarrowWrapScratch {
        in_chain_marks,
        in_chain_stamp,
        chain_leading,
        cached_core_checks,
    } = scratch;
    let fallback = LocalWrapBounds {
        join_wrap_right: inferred_wrap_right,
        edit_wrap_right: inferred_wrap_right,
        open_margin_free_len: 0,
    };
    if remaining_indices.len() < 2 {
        return fallback;
    }
    let head = &text_lines[remaining_indices[0]].1;
    let head_fs = head.runs.first().map(|r| r.font_size_pt).unwrap_or(12.0);
    let mut chain: Vec<&TextFrameNode> = vec![head];
    let mut chain_indices: Vec<usize> = vec![remaining_indices[0]];
    chain_leading.clear();
    for &idx in &remaining_indices[1..] {
        if consumed[idx] {
            break;
        }
        let Some(&prev) = chain.last() else {
            break;
        };
        let next = &text_lines[idx].1;
        let next_fs = next.runs.first().map(|r| r.font_size_pt).unwrap_or(head_fs);
        if (next_fs - head_fs).abs() > 0.35 {
            break;
        }
        let Some(core_info) = can_merge_paragraph_line_core(
            ParagraphLineCandidate {
                first: head,
                prev,
                next,
                cur_group_len: chain.len(),
                measured_leading: chain_leading.median(),
            },
            ctx,
        ) else {
            break;
        };
        // Only treat same-left body runs ending without colon as candidates for narrowed box detection.
        if prev.text.trim().ends_with(':')
            || (next.bounds_pt.left - prev.bounds_pt.left).abs() > 6.0
        {
            break;
        }
        cached_core_checks.push((idx, core_info));
        chain_leading.push(next.bounds_pt.bottom - prev.bounds_pt.bottom);
        chain.push(next);
        chain_indices.push(idx);
    }
    if chain.len() < 2 {
        return fallback;
    }
    let local_max_r = chain
        .iter()
        .map(|n| n.bounds_pt.right)
        .fold(0.0f32, f32::max);
    if local_max_r >= inferred_wrap_right - 12.0 {
        return fallback;
    }
    let fs = head_fs;
    let box_left = chain
        .iter()
        .map(|n| n.bounds_pt.left)
        .fold(f32::INFINITY, f32::min);
    if (local_max_r - box_left) < (fs * 5.0).max(52.0) {
        return fallback;
    }
    let first_all_bold = !head.runs.is_empty() && head.runs.iter().all(|r| r.is_bold);
    let space_w = (fs * 0.28).max(2.0);
    if chain.len() == 2 {
        let second_first_w = measure_first_word_visual_pt(chain[1], font_atlas);
        let head_would_overflow =
            head.bounds_pt.right + space_w + second_first_w > local_max_r - 2.0;
        if first_all_bold
            || head.bounds_pt.width() < fs * 10.0
            || head.text.trim_end().ends_with('.')
            || !head_would_overflow
        {
            return fallback;
        }
    }
    if chain.len() >= 3 {
        let mut total_pairs = 0usize;
        let mut passing_pairs = 0usize;
        for w in chain.windows(2) {
            let p = w[0];
            let n = w[1];
            let pt = p.text.trim();
            total_pairs += 1;
            let prev_ends_hyphen = pt.ends_with('-') && !pt.ends_with(" -");
            if prev_ends_hyphen {
                passing_pairs += 1;
                continue;
            }
            let first_word_w = measure_first_word_visual_pt(n, font_atlas);
            if (local_max_r - p.bounds_pt.right) <= space_w + first_word_w + 8.0 {
                passing_pairs += 1;
            } else if pt.ends_with('.') || pt.ends_with('!') || pt.ends_with('?') {
                // A short line ending with terminal sentence punctuation indicates an intentional
                // break rather than an isolated ragged soft-wrap line.
                return fallback;
            }
        }
        if passing_pairs * 2 <= total_pairs {
            return fallback;
        }
    } else {
        for w in chain.windows(2) {
            let p = w[0];
            let n = w[1];
            let pt = p.text.trim();
            let prev_ends_hyphen = pt.ends_with('-') && !pt.ends_with(" -");
            if prev_ends_hyphen {
                continue;
            }
            let first_word_w = measure_first_word_visual_pt(n, font_atlas);
            if (local_max_r - p.bounds_pt.right) > space_w + first_word_w + 8.0 {
                return fallback;
            }
        }
    }

    // A multi-line body paragraph in an OPEN column (no enclosing card/cell/box constraint) that
    // ends short of `inferred_wrap_right` must NOT clamp its editable `wrap_width_pt` down to
    // `local_max_r` when the open right margin across the entire chain vertical span is
    // unobstructed by obstacles or adjacent text columns. For >= 3-line chains (where multiple
    // wrapped lines corroborate a consistent narrow right edge) or 2-line prose blocks filling
    // >= 75% of the open column width, line-join soft-wrap classification still uses `local_max_r`
    // so narrow-margin prose does not emit false hard breaks or strand wide-leading orphan
    // trailing lines. Short 2-line open-margin pairs (< 75% of column width) keep
    // `inferred_wrap_right` so Enter-separated or independent 2-line blocks do not collapse.
    if chain.len() >= 2 && container_idx.is_none() {
        let open_col_w = (inferred_wrap_right - box_left).max(1.0);
        let two_line_fills_prose_column =
            chain.len() == 2 && (local_max_r - box_left) >= open_col_w * 0.75;
        let open_join_wrap_right = if chain.len() >= 3 || two_line_fills_prose_column {
            local_max_r
        } else {
            inferred_wrap_right
        };
        if chain.len() <= known_open_margin_free_len {
            return LocalWrapBounds {
                join_wrap_right: open_join_wrap_right,
                edit_wrap_right: inferred_wrap_right,
                open_margin_free_len: 0,
            };
        }
        let chain_top = chain
            .iter()
            .map(|n| n.bounds_pt.top)
            .fold(f32::INFINITY, f32::min);
        let chain_bottom = chain
            .iter()
            .map(|n| n.bounds_pt.bottom)
            .fold(f32::NEG_INFINITY, f32::max);
        let local_min_r = chain
            .iter()
            .map(|n| n.bounds_pt.right)
            .fold(f32::INFINITY, f32::min);
        let mut right_side_free = true;
        let mut right_side_free_from_min = true;
        if obstacle_y_index.any_overlapping_y(chain_top - 2.0, chain_bottom + 2.0, |_, r| {
            if r.left < inferred_wrap_right
                && r.top <= chain_bottom + 2.0
                && r.bottom >= chain_top - 2.0
            {
                if r.right > local_max_r + 2.0 {
                    right_side_free_from_min = false;
                    return true;
                } else if r.right > local_min_r + 2.0 {
                    right_side_free_from_min = false;
                }
            }
            false
        }) {
            right_side_free = false;
        }
        if right_side_free {
            *in_chain_stamp = in_chain_stamp.wrapping_add(1);
            if *in_chain_stamp == 0 {
                in_chain_marks.fill(0);
                *in_chain_stamp = 1;
            }
            let stamp = *in_chain_stamp;
            for &ci in &chain_indices {
                in_chain_marks[ci] = stamp;
            }
            if non_empty_text_y_index.any_overlapping_y(
                chain_top - 2.0,
                chain_bottom + 2.0,
                |t_idx, r| {
                    if in_chain_marks[t_idx] == stamp {
                        return false;
                    }
                    if r.right <= local_min_r + 2.0
                        || r.left >= inferred_wrap_right
                        || r.top > chain_bottom + 2.0
                        || r.bottom < chain_top - 2.0
                    {
                        return false;
                    }
                    if r.right > local_max_r + 2.0 {
                        right_side_free_from_min = false;
                        return true;
                    } else {
                        right_side_free_from_min = false;
                    }
                    false
                },
            ) {
                right_side_free = false;
            }
        }
        if right_side_free {
            let free_len = if right_side_free_from_min {
                chain.len()
            } else {
                0
            };
            return LocalWrapBounds {
                join_wrap_right: open_join_wrap_right,
                edit_wrap_right: inferred_wrap_right,
                open_margin_free_len: free_len,
            };
        }
    }

    LocalWrapBounds {
        join_wrap_right: local_max_r,
        edit_wrap_right: local_max_r,
        open_margin_free_len: 0,
    }
}

fn can_merge_paragraph_line(
    candidate: ParagraphLineCandidate<'_>,
    precomputed_core: Option<CoreMergeInfo>,
    ctx: &ParagraphMergeContext<'_>,
    font_atlas: &FontAtlas,
) -> Option<LineJoinDecision> {
    let (same_mcid_block, same_left, same_center, same_right, fs_prev) = match precomputed_core {
        Some(info) => info,
        None => can_merge_paragraph_line_core(candidate, ctx)?,
    };
    let first = candidate.first;
    let prev = candidate.prev;
    let next = candidate.next;
    let col_rect = ctx.col_rect;
    let join_wrap_right = ctx.wrap_right;

    let prev_text = prev.text.trim();
    let space_w = (fs_prev * 0.28).max(2.0);
    let first_word_w = measure_first_word_visual_pt(next, font_atlas);
    let prev_ends_hyphen = prev_text.ends_with('-') && !prev_text.ends_with(" -");

    let is_soft_wrap = if prev_ends_hyphen {
        true
    } else if !same_left && (same_center || same_right) {
        let avail = (col_rect.width() - prev.bounds_pt.width()).max(0.0);
        space_w + first_word_w > avail - 4.0
    } else {
        let wrap_right = join_wrap_right.max(prev.bounds_pt.right);
        let remaining_right_space = wrap_right - prev.bounds_pt.right;
        remaining_right_space <= space_w + first_word_w + 6.0
    };

    // If explicitly tagged within the SAME `<P>` / `<LBody>` structure element, trust structure
    // tree for merging, while using the word-width test to distinguish soft wraps from hard breaks.
    if same_mcid_block {
        return Some(if is_soft_wrap {
            LineJoinDecision::SoftWrap
        } else {
            LineJoinDecision::HardBreak
        });
    }

    // Lines ending with ':' typically introduce a list or next block rather than wrapping prose.
    if prev_text.ends_with(':') {
        return None;
    }

    if !same_left && (same_center || same_right) {
        return if is_soft_wrap {
            Some(LineJoinDecision::SoftWrap)
        } else {
            None
        };
    }

    if is_soft_wrap {
        return Some(LineJoinDecision::SoftWrap);
    }

    // Manual line break within a paragraph: consecutive, typographically-consistent, same-left
    // lines that do NOT fill the wrap width (e.g. an Enter-edited newline) still form a single
    // paragraph joined with a hard break (`\n`). Require the baseline step to match the
    // paragraph's declared leading so deliberately spaced sibling lines are not over-merged.
    let dy_baseline = next.bounds_pt.bottom - prev.bounds_pt.bottom;
    let leading = prev.leading_pt.max(fs_prev * 1.0);
    if same_left && (dy_baseline - leading).abs() <= (fs_prev * 0.18).max(1.5) {
        let prev_ends_terminal = prev_text.ends_with('.')
            || prev_text.ends_with('!')
            || prev_text.ends_with('?')
            || prev_text.ends_with(';');
        let next_starts_lowercase = next
            .text
            .trim_start()
            .chars()
            .next()
            .is_some_and(|c| c.is_lowercase());
        let local_wrap_w = (join_wrap_right - first.bounds_pt.left).max(1.0);
        let prev_fill_ratio = (prev.bounds_pt.right - first.bounds_pt.left) / local_wrap_w;
        if !prev_ends_terminal && next_starts_lowercase && prev_fill_ratio >= 0.72 {
            Some(LineJoinDecision::SoftWrap)
        } else {
            Some(LineJoinDecision::HardBreak)
        }
    } else {
        None
    }
}

fn is_paragraph_struct_tag(tag: Option<&str>) -> bool {
    matches!(
        tag,
        Some("P" | "LBody" | "BlockQuote" | "Caption" | "H" | "H1" | "H2" | "H3")
    )
}

fn measure_first_word_visual_pt(node: &TextFrameNode, atlas: &FontAtlas) -> f32 {
    let first_word: String = node
        .text
        .trim_start()
        .chars()
        .take_while(|c| !c.is_whitespace())
        .collect();
    if first_word.is_empty() {
        return 0.0;
    }
    // Try using original glyph token advances first for exact native PDF widths.
    let leading_ws = node.text.chars().take_while(|c| c.is_whitespace()).count();
    let word_end = leading_ws + first_word.chars().count();
    let mut tok_width = 0.0f32;
    let mut tok_chars = 0usize;
    let scale_x = (node.text_matrix_before.a.hypot(node.text_matrix_before.b)
        * node.ctm_before.a.hypot(node.ctm_before.b))
    .max(0.05);
    for tok in node.original_tokens.iter() {
        if tok.char_index >= leading_ws && tok.char_index < word_end {
            tok_width += tok.tx_advance * scale_x;
            tok_chars += tok.text.chars().count().max(1);
        }
    }
    if tok_chars >= first_word.chars().count() && tok_width > 0.0 {
        return tok_width;
    }

    let run = node.runs.first();
    let font_key = run.map(|r| r.font_key.as_ref()).unwrap_or("F1");
    let fs = run.map(|r| r.font_size_pt).unwrap_or(12.0);
    if let Some(fh) = atlas.get(font_key) {
        let units: f32 = first_word
            .chars()
            .map(|ch| fh.pdf_width_1000_for_char(ch))
            .sum();
        return (units / 1000.0) * fs;
    }
    first_word.chars().count() as f32 * fs * 0.52
}

fn populate_text_frame_baselines(tf: &mut TextFrameNode) {
    let original_text = if tf.text.is_empty() {
        crate::scene::empty_arc_string()
    } else {
        Arc::new(tf.text.clone())
    };
    let original_runs = if tf.runs.is_empty() {
        crate::scene::empty_arc_runs()
    } else {
        Arc::new(tf.runs.clone())
    };
    tf.style_base_text = Arc::clone(&original_text);
    tf.original_text = original_text;
    tf.style_base_runs = Arc::clone(&original_runs);
    tf.original_runs = original_runs;
}

fn build_merged_paragraph_node(
    lines: Vec<TextFrameNode>,
    join_decisions: &[LineJoinDecision],
    col_rect: PdfRect,
    inferred_wrap_right: f32,
    obstacles: &[PageObstacle],
    container_idx: Option<usize>,
) -> TextFrameNode {
    // Compute geometric metrics and alignment before moving owned line payloads.
    let mut union_bounds = lines[0].bounds_pt;
    let mut total_text_bytes = lines.len();
    let mut total_runs = 0usize;
    let mut total_tokens = 0usize;
    let mut total_op_spans = 0usize;
    let mut max_line_width = 0.0f32;
    for line in &lines {
        union_bounds.left = union_bounds.left.min(line.bounds_pt.left);
        union_bounds.top = union_bounds.top.min(line.bounds_pt.top);
        union_bounds.right = union_bounds.right.max(line.bounds_pt.right);
        union_bounds.bottom = union_bounds.bottom.max(line.bounds_pt.bottom);
        total_text_bytes += line.text.len();
        total_runs += line.runs.len();
        total_tokens += line.original_tokens.len();
        total_op_spans += line.op_spans.len();
        max_line_width = max_line_width.max(line.bounds_pt.width());
    }

    // Leading measurement (median baseline step).
    let mut leadings: Vec<f32> = lines
        .windows(2)
        .map(|w| (w[1].bounds_pt.bottom - w[0].bounds_pt.bottom).max(1.0))
        .collect();
    leadings.sort_by(|a, b| a.total_cmp(b));
    let leading_pt = leadings[leadings.len() / 2];

    // Alignment analysis over multi-line paragraph MUST run before indent classification so
    // centered and right-aligned lines never inherit spurious hanging/first-line indents.
    let alignment = detect_paragraph_alignment(&lines, union_bounds);
    let justified_right = (alignment == TextAlignment::Justify).then(|| {
        let non_final = if lines.len() >= 3 {
            &lines[..lines.len() - 1]
        } else {
            &lines[..]
        };
        non_final
            .iter()
            .map(|l| l.bounds_pt.right)
            .fold(f32::NEG_INFINITY, f32::max)
    });

    // Indentation analysis (meaningful only for Left / Justify paragraphs).
    let body_left = lines[1..]
        .iter()
        .map(|l| l.bounds_pt.left)
        .fold(f32::INFINITY, f32::min);
    let first_left = lines[0].bounds_pt.left;
    let first_font_size = lines[0]
        .runs
        .first()
        .map(|r| r.font_size_pt)
        .unwrap_or(12.0);
    let (first_line_indent_pt, hanging_indent_pt) =
        if matches!(alignment, TextAlignment::Left | TextAlignment::Justify) {
            let fl = if (first_left - body_left) > 4.0 && (first_left - body_left) <= 42.0 {
                first_left - body_left
            } else {
                0.0
            };
            let hi = if (body_left - first_left) > 4.0 && (body_left - first_left) <= 42.0 {
                body_left - first_left
            } else {
                0.0
            };
            (fl, hi)
        } else {
            (0.0, 0.0)
        };

    let line_count = lines.len();
    let mut lines_iter = lines.into_iter();
    let mut merged = lines_iter
        .next()
        .expect("build_merged_paragraph_node requires at least one line");
    let mut merged_text = std::mem::take(&mut merged.text);
    merged_text.reserve(total_text_bytes.saturating_sub(merged_text.len()));
    let first_char_len = merged_text.chars().count();
    let mut merged_char_len = first_char_len;

    let first_line_runs = std::mem::take(&mut merged.runs);
    let mut merged_runs: Vec<StyledTextRun> = if first_line_runs.len() <= 1 {
        let mut r = first_line_runs;
        r.reserve(total_runs.saturating_sub(r.len()));
        r
    } else {
        let mut r: Vec<StyledTextRun> = Vec::with_capacity(total_runs);
        for shifted in first_line_runs {
            if let Some(prev_r) = r.last_mut()
                && prev_r.end_char == shifted.start_char
                && same_style(prev_r, &shifted)
            {
                prev_r.end_char = shifted.end_char;
                continue;
            }
            r.push(shifted);
        }
        r
    };

    let mut merged_tokens = if merged.original_tokens.is_empty() {
        Vec::new()
    } else {
        Arc::unwrap_or_clone(std::mem::replace(
            &mut merged.original_tokens,
            crate::scene::empty_arc_tokens(),
        ))
    };
    merged_tokens.reserve(total_tokens.saturating_sub(merged_tokens.len()));

    let mut merged_op_spans = if merged.op_spans.is_empty() {
        Vec::new()
    } else {
        Arc::unwrap_or_clone(std::mem::replace(
            &mut merged.op_spans,
            crate::scene::empty_arc_op_spans(),
        ))
    };
    merged_op_spans.reserve(total_op_spans.saturating_sub(merged_op_spans.len()));

    let mut orig_lines: Vec<OriginalLineMetrics> = Vec::with_capacity(line_count);
    orig_lines.push(OriginalLineMetrics {
        start_char: 0,
        end_char: first_char_len,
        bounds_pt: merged.bounds_pt,
        baseline_y_pt: merged.bounds_pt.bottom,
        left_pt: merged.bounds_pt.left,
        right_pt: merged.bounds_pt.right,
        soft_wrapped_after: false,
    });

    let mut merged_highlight_spans: Vec<(usize, usize)> = Vec::new();
    let mut merged_decoration_spans: Vec<(usize, usize)> = Vec::new();
    let mut merged_graphic_span_ctms: Vec<((usize, usize), PdfMatrix)> = Vec::new();
    let mut merged_highlight_color: Option<u32> = merged.highlight_color_argb;
    let mut merged_orig_highlight_color: Option<u32> = merged.original_highlight_color_argb;

    if !merged.highlight_spans.is_empty() {
        for sp in Arc::unwrap_or_clone(std::mem::replace(
            &mut merged.highlight_spans,
            crate::scene::empty_arc_spans(),
        )) {
            if !merged_highlight_spans.contains(&sp) {
                merged_highlight_spans.push(sp);
            }
        }
    }
    if !merged.decoration_spans.is_empty() {
        for sp in Arc::unwrap_or_clone(std::mem::replace(
            &mut merged.decoration_spans,
            crate::scene::empty_arc_spans(),
        )) {
            if !merged_decoration_spans.contains(&sp) {
                merged_decoration_spans.push(sp);
            }
        }
    }
    if !merged.graphic_span_ctms.is_empty() {
        for (sp, ctm) in Arc::unwrap_or_clone(std::mem::replace(
            &mut merged.graphic_span_ctms,
            crate::scene::empty_arc_graphic_span_ctms(),
        )) {
            if !merged_graphic_span_ctms.iter().any(|(s, _)| *s == sp) {
                merged_graphic_span_ctms.push((sp, ctm));
            }
        }
    }

    let first_trimmed = merged_text.trim_end();
    let mut prev_ended_with_hyphen = first_trimmed.ends_with('-') && !first_trimmed.ends_with(" -");

    let mut process_line = |line_idx: usize,
                            bounds_pt: PdfRect,
                            hl_color: Option<u32>,
                            orig_hl_color: Option<u32>,
                            hl_spans: Vec<(usize, usize)>,
                            dec_spans: Vec<(usize, usize)>,
                            ctms: Vec<((usize, usize), PdfMatrix)>,
                            text: String,
                            runs: Vec<StyledTextRun>,
                            tokens: Vec<OriginalGlyphToken>,
                            op_spans: Vec<TextOpSpan>| {
        if merged_highlight_color.is_none() {
            merged_highlight_color = hl_color;
        }
        if merged_orig_highlight_color.is_none() {
            merged_orig_highlight_color = orig_hl_color;
        }
        for sp in hl_spans {
            if !merged_highlight_spans.contains(&sp) {
                merged_highlight_spans.push(sp);
            }
        }
        for sp in dec_spans {
            if !merged_decoration_spans.contains(&sp) {
                merged_decoration_spans.push(sp);
            }
        }
        for (sp, ctm) in ctms {
            if !merged_graphic_span_ctms.iter().any(|(s, _)| *s == sp) {
                merged_graphic_span_ctms.push((sp, ctm));
            }
        }

        let mut sep = "";
        let mut prev_soft_after = false;
        if line_idx > 0 {
            match join_decisions
                .get(line_idx - 1)
                .copied()
                .unwrap_or(LineJoinDecision::SoftWrap)
            {
                LineJoinDecision::HardBreak => {
                    sep = "\n";
                }
                LineJoinDecision::SoftWrap => {
                    if !merged_text.ends_with(' ') && !prev_ended_with_hyphen {
                        sep = " ";
                    }
                    prev_soft_after = true;
                }
            }
            if let Some(last_metric) = orig_lines.last_mut() {
                last_metric.soft_wrapped_after = prev_soft_after;
            }
            if !sep.is_empty() {
                merged_text.push_str(sep);
                merged_char_len += 1;
            }
        }

        let char_offset = merged_char_len;
        let line_char_len = text.chars().count();
        let span_offset = merged_op_spans.len();

        // Extend previous run cleanly across join whitespace so styling never splits unnecessarily.
        if !sep.is_empty()
            && let Some(last_r) = merged_runs.last_mut()
        {
            last_r.end_char = char_offset;
        }

        let trimmed = text.trim_end();
        prev_ended_with_hyphen = trimmed.ends_with('-') && !trimmed.ends_with(" -");
        merged_text.push_str(&text);
        merged_char_len += line_char_len;
        merged_op_spans.extend(op_spans);

        for mut shifted in runs {
            shifted.start_char += char_offset;
            shifted.end_char += char_offset;
            if let Some(prev_r) = merged_runs.last_mut()
                && prev_r.end_char == shifted.start_char
                && same_style(prev_r, &shifted)
            {
                prev_r.end_char = shifted.end_char;
                continue;
            }
            merged_runs.push(shifted);
        }

        for mut shifted_tok in tokens {
            shifted_tok.char_index += char_offset;
            shifted_tok.op_span_index += span_offset;
            merged_tokens.push(shifted_tok);
        }

        orig_lines.push(OriginalLineMetrics {
            start_char: char_offset,
            end_char: char_offset + line_char_len,
            bounds_pt,
            baseline_y_pt: bounds_pt.bottom,
            left_pt: bounds_pt.left,
            right_pt: bounds_pt.right,
            soft_wrapped_after: false,
        });
    };

    for (idx_minus_one, line) in lines_iter.enumerate() {
        let hl_spans = if line.highlight_spans.is_empty() {
            Vec::new()
        } else {
            Arc::unwrap_or_clone(line.highlight_spans)
        };
        let dec_spans = if line.decoration_spans.is_empty() {
            Vec::new()
        } else {
            Arc::unwrap_or_clone(line.decoration_spans)
        };
        let ctms = if line.graphic_span_ctms.is_empty() {
            Vec::new()
        } else {
            Arc::unwrap_or_clone(line.graphic_span_ctms)
        };
        let tokens = if line.original_tokens.is_empty() {
            Vec::new()
        } else {
            Arc::unwrap_or_clone(line.original_tokens)
        };
        let op_spans = if line.op_spans.is_empty() {
            Vec::new()
        } else {
            Arc::unwrap_or_clone(line.op_spans)
        };
        process_line(
            idx_minus_one + 1,
            line.bounds_pt,
            line.highlight_color_argb,
            line.original_highlight_color_argb,
            hl_spans,
            dec_spans,
            ctms,
            line.text,
            line.runs,
            tokens,
            op_spans,
        );
    }

    let container_rect = container_idx.map(|ci| obstacles[ci].bounds_pt);
    let para_left = if matches!(alignment, TextAlignment::Center | TextAlignment::Right) {
        col_rect.left.min(union_bounds.left)
    } else {
        union_bounds.left
    };
    let mut wrap_right_limit = container_rect
        .map(|cr| cr.right.min(inferred_wrap_right))
        .unwrap_or(inferred_wrap_right);
    if let Some(jr) = justified_right
        && jr.is_finite()
    {
        wrap_right_limit = wrap_right_limit.min(jr);
    }
    let wrap_width_pt = (wrap_right_limit - para_left)
        .max(max_line_width + 2.0)
        .max(first_font_size * 4.0);

    let effective_col = PdfRect {
        left: col_rect.left.min(union_bounds.left),
        top: union_bounds.top,
        right: col_rect
            .right
            .max(para_left + wrap_width_pt)
            .max(union_bounds.right),
        bottom: col_rect.bottom.max(union_bounds.bottom),
    };

    merged.bounds_pt = union_bounds;
    merged.original_bounds_pt = union_bounds;
    merged.text = merged_text;
    merged.runs = merged_runs;
    populate_text_frame_baselines(&mut merged);
    merged.original_tokens = if merged_tokens.is_empty() {
        crate::scene::empty_arc_tokens()
    } else {
        Arc::new(merged_tokens)
    };
    merged.preserved_glyph_positions = None;
    merged.op_spans = if merged_op_spans.is_empty() {
        crate::scene::empty_arc_op_spans()
    } else {
        Arc::new(merged_op_spans)
    };
    merged.show_op_span = merged.op_spans.first().map(|s| s.span);
    merged.alignment = alignment;
    merged.original_alignment = alignment;
    merged.leading_pt = leading_pt;
    merged.original_leading_pt = leading_pt;
    merged.leading_dirty = false;
    merged.highlight_color_argb = merged_highlight_color;
    merged.original_highlight_color_argb = merged_orig_highlight_color;
    merged.highlight_spans = if merged_highlight_spans.is_empty() {
        crate::scene::empty_arc_spans()
    } else {
        Arc::new(merged_highlight_spans)
    };
    merged.decoration_spans = if merged_decoration_spans.is_empty() {
        crate::scene::empty_arc_spans()
    } else {
        Arc::new(merged_decoration_spans)
    };
    merged.graphic_span_ctms = if merged_graphic_span_ctms.is_empty() {
        crate::scene::empty_arc_graphic_span_ctms()
    } else {
        Arc::new(merged_graphic_span_ctms)
    };
    merged.first_line_indent_pt = first_line_indent_pt;
    merged.hanging_indent_pt = hanging_indent_pt;
    merged.wrap_width_pt = wrap_width_pt;
    merged.column_bounds_pt = Some(effective_col);
    merged.original_lines = Arc::new(orig_lines);
    merged.dirty_mask = DirtyMask::CLEAN;
    merged
}

fn detect_paragraph_alignment(lines: &[TextFrameNode], union: PdfRect) -> TextAlignment {
    let n = lines.len();
    if n < 2 {
        return TextAlignment::Left;
    }
    let non_final = if n >= 3 { &lines[..n - 1] } else { lines };
    let min_l = non_final
        .iter()
        .map(|l| l.bounds_pt.left)
        .fold(f32::INFINITY, f32::min);
    let max_l = non_final
        .iter()
        .map(|l| l.bounds_pt.left)
        .fold(f32::NEG_INFINITY, f32::max);
    let min_r = non_final
        .iter()
        .map(|l| l.bounds_pt.right)
        .fold(f32::INFINITY, f32::min);
    let max_r = non_final
        .iter()
        .map(|l| l.bounds_pt.right)
        .fold(f32::NEG_INFINITY, f32::max);
    let all_centers: Vec<f32> = lines.iter().map(|l| l.bounds_pt.center_x()).collect();
    let min_c = all_centers.iter().copied().fold(f32::INFINITY, f32::min);
    let max_c = all_centers
        .iter()
        .copied()
        .fold(f32::NEG_INFINITY, f32::max);
    let all_min_l = lines
        .iter()
        .map(|l| l.bounds_pt.left)
        .fold(f32::INFINITY, f32::min);
    let all_max_l = lines
        .iter()
        .map(|l| l.bounds_pt.left)
        .fold(f32::NEG_INFINITY, f32::max);
    let all_min_r = lines
        .iter()
        .map(|l| l.bounds_pt.right)
        .fold(f32::INFINITY, f32::min);
    let all_max_r = lines
        .iter()
        .map(|l| l.bounds_pt.right)
        .fold(f32::NEG_INFINITY, f32::max);

    let has_just_ops = non_final.iter().any(|l| {
        l.text_state_after.word_spacing.abs() > 0.05
            || l.original_tokens
                .iter()
                .any(|t| t.tj_adjust_1000.abs() >= 40.0)
    });

    if (max_l - min_l) <= 4.5
        && (max_r - min_r) <= 4.5
        && union.width() >= 110.0
        && (n >= 3 || has_just_ops)
    {
        TextAlignment::Justify
    } else if (max_c - min_c) <= 4.5 && (all_max_l - all_min_l) > 6.0 {
        TextAlignment::Center
    } else if (all_max_r - all_min_r) <= 4.5 && (all_max_l - all_min_l) > 6.0 {
        TextAlignment::Right
    } else {
        TextAlignment::Left
    }
}

fn same_style(a: &StyledTextRun, b: &StyledTextRun) -> bool {
    a.font_key == b.font_key
        && (a.font_size_pt - b.font_size_pt).abs() < 1e-3
        && a.color_argb == b.color_argb
        && a.is_bold == b.is_bold
        && a.is_italic == b.is_italic
        && a.is_underline == b.is_underline
        && a.is_strikethrough == b.is_strikethrough
        && (a.char_spacing_pt - b.char_spacing_pt).abs() < 1e-3
        && a.graphics == b.graphics
}

fn visual_angle_abs(tf: &TextFrameNode) -> f32 {
    let m = tf.text_matrix_before.concat(tf.ctm_before);
    crate::scene::pdf_visual_baseline_angle_deg(m, tf.page_crop_box, tf.page_rotate_deg).abs()
}

const TABLE_CELL_PERIMETER_ALIGN_TOL_PT: f32 = 4.0;
const TABLE_CELL_PERIMETER_SPAN_TOL_PT: f32 = 6.0;

/// Returns true when `obs` is a `VerticalRule` or `HorizontalRule` aligned with one of the
/// four perimeter edges of a synthesized `TableCell` container (matching the `4.0pt` alignment
/// and `6.0pt` span tolerances used in `finalize_page_obstacles_owned`).
fn is_table_cell_perimeter_rule(obs: &PageObstacle, cell: &PageObstacle) -> bool {
    if cell.kind != ObstacleKind::TableCell {
        return false;
    }
    let c = cell.bounds_pt;
    let r = obs.bounds_pt;
    match obs.kind {
        ObstacleKind::VerticalRule => {
            let cx = r.center_x();
            let aligned_x = (cx - c.left).abs() <= TABLE_CELL_PERIMETER_ALIGN_TOL_PT
                || (cx - c.right).abs() <= TABLE_CELL_PERIMETER_ALIGN_TOL_PT;
            let overlaps_y = r.bottom >= c.top - TABLE_CELL_PERIMETER_SPAN_TOL_PT
                && r.top <= c.bottom + TABLE_CELL_PERIMETER_SPAN_TOL_PT;
            aligned_x && overlaps_y
        }
        ObstacleKind::HorizontalRule => {
            let cy = r.center_y();
            let aligned_y = (cy - c.top).abs() <= TABLE_CELL_PERIMETER_ALIGN_TOL_PT
                || (cy - c.bottom).abs() <= TABLE_CELL_PERIMETER_ALIGN_TOL_PT;
            let overlaps_x = r.right >= c.left - TABLE_CELL_PERIMETER_SPAN_TOL_PT
                && r.left <= c.right + TABLE_CELL_PERIMETER_SPAN_TOL_PT;
            aligned_y && overlaps_x
        }
        _ => false,
    }
}

fn is_perimeter_rule_of_enclosing_table_cell(
    obs: &PageObstacle,
    enclosing_containers: &[usize],
    obstacles: &[PageObstacle],
) -> bool {
    enclosing_containers.iter().any(|&enc_idx| {
        obstacles
            .get(enc_idx)
            .is_some_and(|cell| is_table_cell_perimeter_rule(obs, cell))
    })
}

/// Checks if `[target_rect]` is free of collisions with external obstacles (rectangles, shaded cards,
/// horizontal/vertical rules, table borders, images, and page footers) and non-flowing sibling boxes.
fn page_bottom_margin_pt(page_h: f32) -> f32 {
    // Preserve the full 14pt footer clearance on standard pages (>= 280pt tall) while
    // avoiding consuming a disproportionate share (or all) of compact banners/labels.
    (page_h * 0.05).clamp(0.0, 14.0)
}

pub fn is_rect_collision_free(
    target_rect: PdfRect,
    enclosing_containers: &[usize],
    obstacles: &[PageObstacle],
    other_blocking_rects: &[PdfRect],
    page_w: f32,
    page_h: f32,
) -> bool {
    let bottom_margin = page_bottom_margin_pt(page_h);
    if target_rect.left < 0.0
        || target_rect.top < 0.0
        || target_rect.right > page_w + 1.0
        || target_rect.bottom > page_h - bottom_margin
    {
        return false;
    }

    for (o_idx, obs) in obstacles.iter().enumerate() {
        if enclosing_containers.contains(&o_idx) {
            // Stay strictly inside enclosing card/cell rather than spilling past its bottom edge.
            if target_rect.bottom > obs.bounds_pt.bottom - 2.0 {
                return false;
            }
            if obs.kind == ObstacleKind::TableCell
                && (target_rect.left < obs.bounds_pt.left - CONTAINER_CONTAINMENT_SLACK_PT
                    || target_rect.right > obs.bounds_pt.right + CONTAINER_CONTAINMENT_SLACK_PT
                    || target_rect.top < obs.bounds_pt.top - CONTAINER_CONTAINMENT_SLACK_PT)
            {
                return false;
            }
            continue;
        }
        if is_perimeter_rule_of_enclosing_table_cell(obs, enclosing_containers, obstacles) {
            continue;
        }
        let r = obs.bounds_pt;
        // Require a minimal 2pt clearance buffer around obstacles so flowing paragraphs never kiss lines.
        let mut padded = PdfRect {
            left: r.left - 1.0,
            top: r.top - 2.0,
            right: r.right + 1.0,
            bottom: r.bottom + 2.0,
        };
        if obs.kind == ObstacleKind::TableCell {
            for &enc_idx in enclosing_containers {
                if let Some(cell) = obstacles.get(enc_idx) {
                    if cell.kind != ObstacleKind::TableCell {
                        continue;
                    }
                    // Prevent padding of adjacent TableCell obstacles from intruding across
                    // the enclosing cell's slack-expanded non-bottom edges.
                    if r.right <= cell.bounds_pt.left + TABLE_CELL_PERIMETER_ALIGN_TOL_PT {
                        padded.right = padded
                            .right
                            .min(cell.bounds_pt.left - CONTAINER_CONTAINMENT_SLACK_PT);
                    }
                    if r.left >= cell.bounds_pt.right - TABLE_CELL_PERIMETER_ALIGN_TOL_PT {
                        padded.left = padded
                            .left
                            .max(cell.bounds_pt.right + CONTAINER_CONTAINMENT_SLACK_PT);
                    }
                    if r.bottom <= cell.bounds_pt.top + TABLE_CELL_PERIMETER_ALIGN_TOL_PT {
                        padded.bottom = padded
                            .bottom
                            .min(cell.bounds_pt.top - CONTAINER_CONTAINMENT_SLACK_PT);
                    }
                }
            }
            if padded.left >= padded.right || padded.top >= padded.bottom {
                continue;
            }
        }
        if rects_intersect(target_rect, padded) {
            return false;
        }
    }

    for &other in other_blocking_rects {
        let padded = PdfRect {
            left: other.left - 1.0,
            top: other.top - 2.0,
            right: other.right + 1.0,
            bottom: other.bottom + 2.0,
        };
        if rects_intersect(target_rect, padded) {
            return false;
        }
    }

    true
}

fn rects_intersect(a: PdfRect, b: PdfRect) -> bool {
    a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
}

/// Result of evaluating collision-gated vertical paragraph flow against obstacles and stationary text.
pub struct FlowGateOutcome {
    pub scene: PageScene,
    pub flow_changed: bool,
    pub obstructed_reason: Option<String>,
}

/// Applies collision-gated vertical paragraph flow and explicitly reports whether downward growth
/// overlaps any stationary text box, unmerged next line, obstacle, container bottom, or footer.
pub fn apply_collision_gated_paragraph_flow_checked(
    scene: &PageScene,
    edited_node_id: &str,
    edited_visual_bounds: PdfRect,
) -> FlowGateOutcome {
    let Some(edited) = scene.find_text_node(edited_node_id) else {
        return FlowGateOutcome {
            scene: scene.clone(),
            flow_changed: false,
            obstructed_reason: None,
        };
    };

    // Newly inserted floating text boxes do not participate in existing column flow pushing,
    // but must still be checked for collisions against obstacles and existing text frames.
    if edited.original_text.is_empty() {
        let mut frames: Vec<&TextFrameNode> = Vec::new();
        collect_frames(&scene.root, &mut frames);
        let other_text_rects: Vec<PdfRect> = frames
            .iter()
            .filter(|f| {
                f.id != edited.id
                    && !f.text.trim().is_empty()
                    && !f.is_invisible()
                    && !is_frame_fully_clipped_out(f)
            })
            .map(|f| f.bounds_pt)
            .collect();
        let obstructed_reason = if !is_rect_collision_free(
            edited_visual_bounds,
            &[],
            &scene.obstacles,
            &other_text_rects,
            scene.width_pt,
            scene.height_pt,
        ) {
            Some(
                "Inserted text box overlaps existing content or layout obstacles. Move or resize the box."
                    .to_string(),
            )
        } else {
            None
        };
        return FlowGateOutcome {
            scene: scene.clone(),
            flow_changed: false,
            obstructed_reason,
        };
    }

    let desired_dy = edited_visual_bounds.bottom - edited.original_bounds_pt.bottom;
    let effective_dy = if desired_dy.abs() < 0.5 {
        0.0
    } else {
        desired_dy
    };
    let desired_dx = edited_visual_bounds.right - edited.original_bounds_pt.right;
    let desired_dx_left = edited.original_bounds_pt.left - edited_visual_bounds.left;
    // Allow 1.5pt tolerance so trailing caret-stop width (+1.0pt in visual_bounds_pt)
    // and sub-pixel shaping jitter on unchanged text do not trigger false collisions.
    let effective_dx = if desired_dx > 1.5 { desired_dx } else { 0.0 };
    let effective_dx_left = if desired_dx_left > 1.5 {
        desired_dx_left
    } else {
        0.0
    };

    if effective_dy == 0.0
        && effective_dx == 0.0
        && effective_dx_left == 0.0
        && !has_active_flow_shift(&scene.root)
    {
        return FlowGateOutcome {
            scene: scene.clone(),
            flow_changed: false,
            obstructed_reason: None,
        };
    }

    let mut frames: Vec<&TextFrameNode> = Vec::new();
    collect_frames(&scene.root, &mut frames);

    let edited_col = edited.column_bounds_pt.unwrap_or(edited.original_bounds_pt);
    let edited_enclosing = enclosing_obstacle_indices(
        edited.original_bounds_pt,
        &scene.obstacles,
        scene.width_pt,
        scene.height_pt,
    );

    #[derive(Clone, Copy)]
    enum HorizontalDirection {
        Right,
        Left,
    }

    // Helper to validate horizontal growth (both rightward and leftward) strictly within the
    // original vertical band (downward growth below `original_bounds_pt.bottom` is validated by
    // `edited_target`).
    let check_horiz_obstruction = |horiz_blockers: &[PdfRect]| -> Option<String> {
        if effective_dx <= 0.0 && effective_dx_left <= 0.0 {
            return None;
        }
        let horiz_top = edited_visual_bounds.top.max(edited.original_bounds_pt.top);
        let mut horiz_bottom = edited_visual_bounds
            .bottom
            .min(edited.original_bounds_pt.bottom);
        let bottom_margin = page_bottom_margin_pt(scene.height_pt);
        if edited.original_bounds_pt.bottom > scene.height_pt - bottom_margin {
            horiz_bottom = horiz_bottom
                .min(scene.height_pt - bottom_margin)
                .max(horiz_top + 0.5);
        }
        for &enc_idx in &edited_enclosing {
            if let Some(obs) = scene.obstacles.get(enc_idx)
                && edited.original_bounds_pt.bottom > obs.bounds_pt.bottom - 2.0
            {
                horiz_bottom = horiz_bottom
                    .min(obs.bounds_pt.bottom - 2.0)
                    .max(horiz_top + 0.5);
            }
        }
        let horiz_bottom_clamped = horiz_bottom.max(horiz_top + 0.5);

        let check_dir = |dir: HorizontalDirection| -> Option<String> {
            let horiz_target = match dir {
                HorizontalDirection::Right => {
                    // `edited_visual_bounds.right` includes the +1.0pt trailing caret-stop width
                    // from `ShapedTextLayout::visual_bounds_pt`, while `is_rect_collision_free`
                    // already applies a 1.0pt horizontal clearance pad to every obstacle and
                    // sibling. Trim the caret-stop overhang so non-overlapping glyphs right up to
                    // an adjacent panel edge are not falsely rejected while true horizontal
                    // overlaps remain blocked.
                    let horiz_right = (edited_visual_bounds.right - 1.1)
                        .max(edited.original_bounds_pt.right + 0.5);
                    PdfRect {
                        left: edited.original_bounds_pt.right,
                        top: horiz_top,
                        right: horiz_right,
                        bottom: horiz_bottom_clamped,
                    }
                }
                HorizontalDirection::Left => {
                    let horiz_left = edited_visual_bounds
                        .left
                        .min(edited.original_bounds_pt.left - 0.5);
                    PdfRect {
                        left: horiz_left,
                        top: horiz_top,
                        right: edited.original_bounds_pt.left,
                        bottom: horiz_bottom_clamped,
                    }
                }
            };
            let exceeds_container = edited_enclosing.iter().any(|&enc_idx| {
                scene.obstacles.get(enc_idx).is_some_and(|obs| {
                    matches!(
                        obs.kind,
                        ObstacleKind::TableCell
                            | ObstacleKind::ShadedCard
                            | ObstacleKind::StrokeBox
                    ) && match dir {
                        HorizontalDirection::Right => {
                            horiz_target.right
                                > obs.bounds_pt.right + CONTAINER_CONTAINMENT_SLACK_PT
                        }
                        HorizontalDirection::Left => {
                            horiz_target.left < obs.bounds_pt.left - CONTAINER_CONTAINMENT_SLACK_PT
                        }
                    }
                })
            });
            let is_preexisting_overlap = |r: PdfRect| -> bool {
                let padded = PdfRect {
                    left: r.left - 1.0,
                    top: r.top - 2.0,
                    right: r.right + 1.0,
                    bottom: r.bottom + 2.0,
                };
                rects_intersect(edited.original_bounds_pt, padded)
                    && match dir {
                        HorizontalDirection::Right => {
                            r.left < edited.original_bounds_pt.right - 2.0
                        }
                        HorizontalDirection::Left => r.right > edited.original_bounds_pt.left + 2.0,
                    }
            };
            let mut horiz_obstacles: Vec<PageObstacle> = Vec::with_capacity(scene.obstacles.len());
            let mut horiz_enclosing: Vec<usize> = Vec::with_capacity(edited_enclosing.len());
            for (o_idx, obs) in scene.obstacles.iter().enumerate() {
                if edited_enclosing.contains(&o_idx) {
                    horiz_enclosing.push(horiz_obstacles.len());
                    horiz_obstacles.push(obs.clone());
                } else if is_perimeter_rule_of_enclosing_table_cell(
                    obs,
                    &edited_enclosing,
                    &scene.obstacles,
                ) || is_preexisting_overlap(obs.bounds_pt)
                {
                    // Perimeter rule or pre-existing layered background/adjacent rule directly
                    // above/below the original frame already intersected its clearance box before
                    // this edit.
                    continue;
                } else {
                    horiz_obstacles.push(obs.clone());
                }
            }
            let filtered_horiz_blockers: Vec<PdfRect> = horiz_blockers
                .iter()
                .copied()
                .filter(|&r| !is_preexisting_overlap(r))
                .collect();
            if exceeds_container
                || !is_rect_collision_free(
                    horiz_target,
                    &horiz_enclosing,
                    &horiz_obstacles,
                    &filtered_horiz_blockers,
                    scene.width_pt,
                    scene.height_pt,
                )
            {
                let side = match dir {
                    HorizontalDirection::Right => "to the right",
                    HorizontalDirection::Left => "to the left",
                };
                return Some(format!(
                    "Horizontal expansion overlaps stationary content or layout bounds {side}. Shorten text or adjust font size."
                ));
            }
            None
        };

        if effective_dx > 0.0
            && let Some(reason) = check_dir(HorizontalDirection::Right)
        {
            return Some(reason);
        }
        if effective_dx_left > 0.0
            && let Some(reason) = check_dir(HorizontalDirection::Left)
        {
            return Some(reason);
        }

        None
    };

    let early_horiz_only_outcome = || -> FlowGateOutcome {
        let horiz_blockers: Vec<PdfRect> = frames
            .iter()
            .filter(|f| {
                f.id != edited.id
                    && !f.text.trim().is_empty()
                    && !f.is_invisible()
                    && !is_frame_fully_clipped_out(f)
            })
            .map(|f| f.bounds_pt)
            .collect();
        FlowGateOutcome {
            scene: scene.clone(),
            flow_changed: false,
            obstructed_reason: check_horiz_obstruction(&horiz_blockers),
        }
    };

    if effective_dy == 0.0 && !has_active_flow_shift(&scene.root) {
        return early_horiz_only_outcome();
    }

    // Collect candidate sibling paragraphs in the same column strictly below `edited` in original layout.
    let mut candidates: Vec<&TextFrameNode> = frames
        .iter()
        .copied()
        .filter(|f| {
            f.id != edited.id
                && !f.original_text.is_empty()
                && f.form_instance == edited.form_instance
                && f.read_only_reason().is_none()
                && !f.text.trim().is_empty()
                && !f.is_invisible()
                && !is_frame_fully_clipped_out(f)
                && f.original_bounds_pt.top >= edited.original_bounds_pt.bottom - 2.0
                && horizontal_column_match(
                    edited_col,
                    f.column_bounds_pt.unwrap_or(f.original_bounds_pt),
                    f.original_bounds_pt,
                )
        })
        .collect();
    candidates.sort_by(|a, b| {
        a.original_bounds_pt
            .top
            .total_cmp(&b.original_bounds_pt.top)
    });

    // Only keep contiguous chain of siblings BEFORE any horizontal rule, card edge, footer, image, or full-width cross-column block.
    let mut flow_chain: Vec<&TextFrameNode> = Vec::new();
    let mut prev_bot = edited.original_bounds_pt.bottom;
    for &cand in &candidates {
        let cand_enclosing = enclosing_obstacle_indices(
            cand.original_bounds_pt,
            &scene.obstacles,
            scene.width_pt,
            scene.height_pt,
        );
        if cand_enclosing != edited_enclosing {
            break;
        }
        let corridor = PdfRect {
            left: edited_col.left.min(cand.original_bounds_pt.left),
            top: prev_bot,
            right: edited_col.right.max(cand.original_bounds_pt.right),
            bottom: cand.original_bounds_pt.top,
        };
        let mut barrier_between = false;
        for (o_idx, obs) in scene.obstacles.iter().enumerate() {
            if edited_enclosing.contains(&o_idx) {
                continue;
            }
            if is_perimeter_rule_of_enclosing_table_cell(obs, &edited_enclosing, &scene.obstacles) {
                continue;
            }
            if rects_intersect(corridor, obs.bounds_pt) {
                barrier_between = true;
                break;
            }
        }
        if barrier_between {
            break;
        }
        // Stop chain if a wide cross-column span (wider than column) crosses the corridor.
        let wide_blocker = frames.iter().any(|other| {
            other.id != edited.id
                && other.id != cand.id
                && !other.text.trim().is_empty()
                && !other.is_invisible()
                && !is_frame_fully_clipped_out(other)
                && other.original_bounds_pt.top >= prev_bot - 1.0
                && other.original_bounds_pt.bottom <= cand.original_bounds_pt.top + 1.0
                && (other.original_bounds_pt.width() > edited_col.width() + 24.0
                    || rects_intersect(corridor, other.original_bounds_pt))
        });
        if wide_blocker {
            break;
        }
        prev_bot = cand.original_bounds_pt.bottom;
        flow_chain.push(cand);
    }

    if flow_chain.is_empty() && effective_dy == 0.0 {
        return early_horiz_only_outcome();
    }

    let chain_ids: HashSet<&str> = flow_chain.iter().map(|f| f.id.as_str()).collect();
    let non_chain_rects: Vec<PdfRect> = frames
        .iter()
        .filter(|f| {
            f.id != edited.id
                && !f.text.trim().is_empty()
                && !f.is_invisible()
                && !is_frame_fully_clipped_out(f)
                && !chain_ids.contains(f.id.as_str())
        })
        .map(|f| f.bounds_pt)
        .collect();

    let edited_target = PdfRect {
        left: edited_visual_bounds
            .left
            .min(edited.original_bounds_pt.left),
        // Existing overlaps above the growth edge are part of the source page.
        top: edited.original_bounds_pt.bottom,
        right: edited_visual_bounds
            .right
            .max(edited.original_bounds_pt.right),
        bottom: edited_visual_bounds.bottom,
    };

    // Check whether the entire flow chain safely moves by `effective_dy` without ANY collision
    // (against obstacles, footers, enclosing card bottoms, or non-chain text boxes).
    let mut edited_clear_against_non_chain = true;
    let chain_clear = if effective_dy.abs() < 0.5 {
        true
    } else if effective_dy > 0.0 {
        // Also ensure edited box itself won't collide when expanded into space between edited and flow_chain[0] (or page/obstacles).
        let mut ok = is_rect_collision_free(
            edited_target,
            &edited_enclosing,
            &scene.obstacles,
            &non_chain_rects,
            scene.width_pt,
            scene.height_pt,
        );
        edited_clear_against_non_chain = ok;
        if ok {
            for sib in &flow_chain {
                let sib_enc = enclosing_obstacle_indices(
                    sib.original_bounds_pt,
                    &scene.obstacles,
                    scene.width_pt,
                    scene.height_pt,
                );
                let swept_rect = PdfRect {
                    left: sib.original_bounds_pt.left,
                    top: sib.original_bounds_pt.top,
                    right: sib.original_bounds_pt.right,
                    bottom: sib.original_bounds_pt.bottom + effective_dy,
                };
                if !is_rect_collision_free(
                    swept_rect,
                    &sib_enc,
                    &scene.obstacles,
                    &non_chain_rects,
                    scene.width_pt,
                    scene.height_pt,
                ) {
                    ok = false;
                    break;
                }
            }
        }
        ok
    } else {
        // Shrinking upward: check each sibling's moved rect remains collision-free and strictly below edited.bottom.
        let mut ok = true;
        for sib in &flow_chain {
            let sib_enc = enclosing_obstacle_indices(
                sib.original_bounds_pt,
                &scene.obstacles,
                scene.width_pt,
                scene.height_pt,
            );
            let shifted_rect = PdfRect {
                left: sib.original_bounds_pt.left,
                top: sib.original_bounds_pt.top + effective_dy,
                right: sib.original_bounds_pt.right,
                bottom: sib.original_bounds_pt.bottom + effective_dy,
            };
            if shifted_rect.top < edited_visual_bounds.bottom - 1.0
                || !is_rect_collision_free(
                    shifted_rect,
                    &sib_enc,
                    &scene.obstacles,
                    &non_chain_rects,
                    scene.width_pt,
                    scene.height_pt,
                )
            {
                ok = false;
                break;
            }
        }
        ok
    };

    // Gate: keep siblings stationary rather than colliding with any obstacle/footer/card.
    let target_dy = if chain_clear { effective_dy } else { 0.0 };

    // Check if the expanded edited box itself now overlaps any stationary text/obstacle below
    // (including stationary siblings in `flow_chain` when `chain_clear` is false) or to the right.
    let mut stationary_blockers = non_chain_rects;
    if !chain_clear {
        stationary_blockers.extend(flow_chain.iter().map(|s| s.original_bounds_pt));
    }
    let vertical_obstructed_reason = if effective_dy > 0.5 {
        let edited_clear = if chain_clear && edited_clear_against_non_chain {
            true
        } else {
            is_rect_collision_free(
                edited_target,
                &edited_enclosing,
                &scene.obstacles,
                &stationary_blockers,
                scene.width_pt,
                scene.height_pt,
            )
        };
        if !edited_clear {
            Some(
                "Downward expansion overlaps stationary content or layout bounds below. Shorten text, adjust font size, or widen the box."
                    .to_string(),
            )
        } else {
            None
        }
    } else {
        None
    };
    let obstructed_reason =
        vertical_obstructed_reason.or_else(|| check_horiz_obstruction(&stationary_blockers));

    if !flow_chain
        .iter()
        .any(|sib| (sib.flow_dy_pt - target_dy).abs() > 0.25)
    {
        return FlowGateOutcome {
            scene: scene.clone(),
            flow_changed: false,
            obstructed_reason,
        };
    }

    let shifts: HashMap<String, f32> = flow_chain
        .iter()
        .map(|sib| (sib.id.clone(), target_dy))
        .collect();
    let mut any_sib_changed = false;
    let updated_scene = scene.with_flow_shifts(&shifts, &mut any_sib_changed);
    FlowGateOutcome {
        scene: updated_scene,
        flow_changed: any_sib_changed,
        obstructed_reason,
    }
}

fn horizontal_column_match(edited_col: PdfRect, cand_col: PdfRect, cand_bounds: PdfRect) -> bool {
    let overlap = edited_col.right.min(cand_bounds.right) - edited_col.left.max(cand_bounds.left);
    let min_w = edited_col.width().min(cand_bounds.width()).max(1.0);
    let cols_align = (edited_col.left - cand_col.left).abs() <= 42.0
        && (edited_col.right - cand_col.right).abs() <= 64.0;
    cols_align
        && (overlap >= min_w * 0.25
            || (cand_bounds.left >= edited_col.left - 18.0
                && cand_bounds.right <= edited_col.right + 18.0))
}

#[inline]
fn is_enclosing_container_candidate(obs: &PageObstacle, page_w: f32, page_h: f32) -> bool {
    obs.is_container
        && (obs.bounds_pt.width() < page_w * 0.94 || obs.bounds_pt.height() < page_h * 0.94)
}

fn enclosing_obstacle_indices(
    rect: PdfRect,
    obstacles: &[PageObstacle],
    page_w: f32,
    page_h: f32,
) -> Vec<usize> {
    obstacles
        .iter()
        .enumerate()
        .filter_map(|(idx, obs)| {
            if is_enclosing_container_candidate(obs, page_w, page_h)
                && contains_with_slack(obs.bounds_pt, rect, CONTAINER_CONTAINMENT_SLACK_PT)
            {
                Some(idx)
            } else {
                None
            }
        })
        .collect()
}

fn has_active_flow_shift(group: &GroupNode) -> bool {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) if tf.flow_dy_pt.abs() > 0.25 => return true,
            SceneNode::Group(g) if has_active_flow_shift(g) => return true,
            _ => {}
        }
    }
    false
}

fn collect_frames<'a>(group: &'a GroupNode, out: &mut Vec<&'a TextFrameNode>) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) => out.push(tf),
            SceneNode::Group(g) => collect_frames(g, out),
            _ => {}
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::scene::{BlendMode, ObstacleKind, ShowOpKind, TextStateSnapshot};

    fn to_parsed_children(nodes: Vec<Arc<SceneNode>>) -> Vec<ParsedChild> {
        nodes
            .into_iter()
            .map(|node| match Arc::try_unwrap(node) {
                Ok(SceneNode::TextFrame(tf)) => ParsedChild::Text(tf),
                Ok(other) => ParsedChild::Other(Arc::new(other)),
                Err(arc) => match arc.as_ref() {
                    SceneNode::TextFrame(tf) => ParsedChild::Text(tf.clone()),
                    _ => ParsedChild::Other(arc),
                },
            })
            .collect()
    }

    fn build_index_from_rects(rects: &[PdfRect]) -> (FreeIntervalIndex, YIntervalIndex) {
        let mut by_left: Vec<(f32, f32)> = rects.iter().map(|b| (b.left, b.right)).collect();
        by_left.sort_by(|a, b| a.0.total_cmp(&b.0).then_with(|| a.1.total_cmp(&b.1)));
        let mut prefix_max_right = Vec::with_capacity(by_left.len());
        let mut cur_max = f32::NEG_INFINITY;
        for &(_, r) in &by_left {
            cur_max = cur_max.max(r);
            prefix_max_right.push(cur_max);
        }
        let mut by_right = by_left.clone();
        by_right.sort_by(|a, b| a.1.total_cmp(&b.1).then_with(|| a.0.total_cmp(&b.0)));
        let mut suffix_min_left = vec![f32::INFINITY; by_right.len()];
        let mut cur_min = f32::INFINITY;
        for i in (0..by_right.len()).rev() {
            cur_min = cur_min.min(by_right[i].0);
            suffix_min_left[i] = cur_min;
        }
        let free_idx = FreeIntervalIndex {
            by_left,
            prefix_max_right,
            by_right,
            suffix_min_left,
        };

        let mut items: Vec<(usize, PdfRect)> = rects.iter().copied().enumerate().collect();
        items.sort_by(|a, b| a.1.top.total_cmp(&b.1.top));
        let mut prefix_max_bottom = Vec::with_capacity(items.len());
        let mut cur_bot = f32::NEG_INFINITY;
        for &(_, b) in &items {
            cur_bot = cur_bot.max(b.bottom);
            prefix_max_bottom.push(cur_bot);
        }
        let y_idx = YIntervalIndex {
            items,
            prefix_max_bottom,
        };
        (free_idx, y_idx)
    }

    #[test]
    fn interval_indexes_match_linear_crossing_predicates_on_boundaries() {
        let rects = vec![
            PdfRect {
                left: 36.0,
                top: 10.0,
                right: 180.0,
                bottom: 22.0,
            },
            PdfRect {
                left: 200.0,
                top: 10.0,
                right: 340.0,
                bottom: 22.0,
            },
            PdfRect {
                left: 360.0,
                top: 12.0,
                right: 520.0,
                bottom: 24.0,
            },
            PdfRect {
                left: 178.5,
                top: 26.0,
                right: 201.5,
                bottom: 38.0,
            },
            PdfRect {
                left: 100.0,
                top: 40.0,
                right: 400.0,
                bottom: 52.0,
            },
            PdfRect {
                left: 50.0,
                top: 8.0,
                right: 60.0,
                bottom: 60.0,
            },
        ];
        let (free_idx, y_idx) = build_index_from_rects(&rects);

        let xs = [
            30.0, 36.0, 50.0, 60.0, 178.0, 178.5, 180.0, 190.0, 200.0, 201.5, 340.0, 350.0, 360.0,
            520.0,
        ];
        for &gx0 in &xs {
            for &gx1 in &xs {
                let expected = rects
                    .iter()
                    .any(|b| b.left < gx1 - 1.5 && b.right > gx0 + 1.5);
                assert_eq!(
                    free_idx.has_crossing(gx1 - 1.5, gx0 + 1.5),
                    expected,
                    "has_crossing mismatch for ({gx0}, {gx1})"
                );
                let min_l = free_idx.min_left_crossing_right_of(gx0 + 1.5);
                assert_eq!(
                    min_l < gx1 - 1.5,
                    expected,
                    "min_left_crossing_right_of mismatch for ({gx0}, {gx1})"
                );
                let max_r = free_idx.max_right_crossing_left_of(gx1 - 1.5);
                assert_eq!(
                    max_r > gx0 + 1.5,
                    expected,
                    "max_right_crossing_left_of mismatch for ({gx0}, {gx1})"
                );
            }
        }

        let ys = [5.0, 10.0, 11.0, 21.0, 22.0, 25.0, 37.0, 41.0, 55.0];
        for &y_lo in &ys {
            for &y_hi in &ys {
                if y_lo > y_hi {
                    continue;
                }
                for &gx0 in &[36.0, 180.0, 200.0, 340.0] {
                    for &gx1 in &[180.0, 200.0, 360.0, 520.0] {
                        let expected = rects.iter().any(|b| {
                            b.bottom >= y_lo
                                && b.top <= y_hi
                                && b.left < gx1 - 1.5
                                && b.right > gx0 + 1.5
                        });
                        assert_eq!(
                            y_idx.has_y_crossing(y_lo, y_hi, gx1 - 1.5, gx0 + 1.5),
                            expected,
                            "has_y_crossing mismatch for y=[{y_lo},{y_hi}] x=({gx0},{gx1})"
                        );
                    }
                }
            }
        }
    }

    fn make_frame(
        id: &str,
        bounds: PdfRect,
        text: &str,
        original_text: &str,
        flow_dy_pt: f32,
    ) -> TextFrameNode {
        let shifted_bounds = PdfRect {
            left: bounds.left,
            top: bounds.top + flow_dy_pt,
            right: bounds.right,
            bottom: bounds.bottom + flow_dy_pt,
        };
        TextFrameNode {
            id: id.to_string(),
            page_index: 0,
            form_instance: None,
            bounds_pt: shifted_bounds,
            transform: PdfMatrix::default(),
            text: text.to_string(),
            original_text: Arc::new(original_text.to_string()),
            alignment: TextAlignment::Left,
            runs: Vec::new(),
            original_runs: crate::scene::empty_arc_runs(),
            style_base_text: Arc::new(original_text.to_string()),
            style_base_runs: crate::scene::empty_arc_runs(),
            original_tokens: Arc::new(Vec::new()),
            preserved_glyph_positions: None,
            op_spans: Arc::new(Vec::new()),
            show_op_span: None,
            show_op_kind: ShowOpKind::TJ,
            prior_text_render_mode: 0,
            text_matrix_before: PdfMatrix::default(),
            text_matrix_after: PdfMatrix::default(),
            line_matrix_after: PdfMatrix::default(),
            text_state_after: TextStateSnapshot {
                font_key: Arc::from("F1"),
                font_size_pt: 12.0,
                char_spacing: 0.0,
                word_spacing: 0.0,
                horiz_scale_pct: 100.0,
                leading: 14.0,
                text_render_mode: 0,
                text_rise: 0.0,
            },
            ctm_before: PdfMatrix::default(),
            stroke_color_argb: 0xFF000000,
            stroke_width_pt: 0.0,
            blend_mode: BlendMode::Normal,
            clip_paths: Arc::new(Vec::new()),
            page_crop_box: [0.0, 0.0, 612.0, 792.0],
            page_rotate_deg: 0,
            page_width_pt: 612.0,
            page_height_pt: 792.0,
            has_following_direct_show: false,
            dirty_mask: DirtyMask::CLEAN,
            original_bounds_pt: bounds,
            wrap_width_pt: bounds.width(),
            column_bounds_pt: Some(PdfRect {
                left: 72.0,
                top: 72.0,
                right: 540.0,
                bottom: 720.0,
            }),
            leading_pt: 14.0,
            original_leading_pt: 14.0,
            leading_dirty: false,
            first_line_indent_pt: 0.0,
            hanging_indent_pt: 0.0,
            alignment_dirty: false,
            original_alignment: TextAlignment::Left,
            width_dirty: false,
            left_offset_pt: 0.0,
            flow_dy_pt,
            obstructed_reason: None,
            mcid: None,
            structure_tag: None,
            struct_block_id: None,
            highlight_color_argb: None,
            original_highlight_color_argb: None,
            highlight_spans: Arc::new(Vec::new()),
            decoration_spans: Arc::new(Vec::new()),
            graphic_span_ctms: Arc::new(Vec::new()),
            original_lines: Arc::new(Vec::new()),
        }
    }

    fn make_scene(frames: Vec<TextFrameNode>, obstacles: Vec<PageObstacle>) -> PageScene {
        PageScene {
            page_index: 0,
            width_pt: 612.0,
            height_pt: 792.0,
            revision: 7,
            root: GroupNode {
                id: "root".to_string(),
                bounds_pt: PdfRect {
                    left: 0.0,
                    top: 0.0,
                    right: 612.0,
                    bottom: 792.0,
                },
                transform: PdfMatrix::default(),
                mcid: None,
                form_meta: None,
                children: frames
                    .into_iter()
                    .map(|f| Arc::new(SceneNode::TextFrame(Box::new(f))))
                    .collect(),
            },
            promoted_node_ids: HashSet::new(),
            removed_spans: Vec::new(),
            obstacles: Arc::new(obstacles),
            columns: Arc::new(Vec::new()),
            page_font_keys: Arc::new(Vec::new()),
            form_font_keys: Arc::new(std::collections::HashMap::new()),
        }
    }

    #[test]
    fn missing_node_returns_unchanged_scene() {
        let p1_bounds = PdfRect {
            left: 72.0,
            top: 100.0,
            right: 400.0,
            bottom: 114.0,
        };
        let scene = make_scene(
            vec![make_frame("p1", p1_bounds, "Hello", "Hello", 0.0)],
            Vec::new(),
        );
        let outcome = apply_collision_gated_paragraph_flow_checked(&scene, "missing", p1_bounds);
        assert!(!outcome.flow_changed);
        assert!(outcome.obstructed_reason.is_none());
        assert_eq!(outcome.scene.revision, scene.revision);
    }

    #[test]
    fn zero_shift_edit_with_no_prior_shifts_short_circuits_without_revision_bump() {
        let p1_bounds = PdfRect {
            left: 72.0,
            top: 100.0,
            right: 400.0,
            bottom: 114.0,
        };
        let p2_bounds = PdfRect {
            left: 72.0,
            top: 130.0,
            right: 400.0,
            bottom: 144.0,
        };
        let scene = make_scene(
            vec![
                make_frame("p1", p1_bounds, "Hello world", "Hello", 0.0),
                make_frame("p2", p2_bounds, "Second paragraph", "Second paragraph", 0.0),
            ],
            Vec::new(),
        );

        let outcome = apply_collision_gated_paragraph_flow_checked(&scene, "p1", p1_bounds);
        assert!(!outcome.flow_changed);
        assert!(outcome.obstructed_reason.is_none());
        assert_eq!(outcome.scene.revision, scene.revision);
        assert_eq!(outcome.scene.find_text_node("p2").unwrap().flow_dy_pt, 0.0);
    }

    #[test]
    fn shrink_back_to_zero_shift_resets_prior_nonzero_sibling_flow_dy() {
        let p1_bounds = PdfRect {
            left: 72.0,
            top: 100.0,
            right: 400.0,
            bottom: 114.0,
        };
        let p2_bounds = PdfRect {
            left: 72.0,
            top: 130.0,
            right: 400.0,
            bottom: 144.0,
        };
        let scene = make_scene(
            vec![
                make_frame("p1", p1_bounds, "Hello", "Hello", 0.0),
                make_frame(
                    "p2",
                    p2_bounds,
                    "Second paragraph",
                    "Second paragraph",
                    14.0,
                ),
            ],
            Vec::new(),
        );

        let outcome = apply_collision_gated_paragraph_flow_checked(&scene, "p1", p1_bounds);
        assert!(outcome.flow_changed);
        assert!(outcome.obstructed_reason.is_none());
        assert_eq!(outcome.scene.revision, scene.revision + 1);
        let p2 = outcome.scene.find_text_node("p2").unwrap();
        assert_eq!(p2.flow_dy_pt, 0.0);
        assert_eq!(p2.bounds_pt.top, p2_bounds.top);
    }

    #[test]
    fn repeated_same_expansion_skips_noop_shift_rebuild() {
        let p1_bounds = PdfRect {
            left: 72.0,
            top: 100.0,
            right: 400.0,
            bottom: 114.0,
        };
        let p2_bounds = PdfRect {
            left: 72.0,
            top: 130.0,
            right: 400.0,
            bottom: 144.0,
        };
        let scene = make_scene(
            vec![
                make_frame("p1", p1_bounds, "Line 1\nLine 2", "Line 1", 0.0),
                make_frame(
                    "p2",
                    p2_bounds,
                    "Second paragraph",
                    "Second paragraph",
                    14.0,
                ),
            ],
            Vec::new(),
        );
        let expanded_p1 = PdfRect {
            left: 72.0,
            top: 100.0,
            right: 400.0,
            bottom: 128.0,
        };

        let outcome = apply_collision_gated_paragraph_flow_checked(&scene, "p1", expanded_p1);
        assert!(!outcome.flow_changed);
        assert!(outcome.obstructed_reason.is_none());
        assert_eq!(outcome.scene.revision, scene.revision);
        assert_eq!(outcome.scene.find_text_node("p2").unwrap().flow_dy_pt, 14.0);
    }

    #[test]
    fn blocked_downward_growth_reports_obstruction_and_skips_noop_shift() {
        let p1_bounds = PdfRect {
            left: 72.0,
            top: 100.0,
            right: 400.0,
            bottom: 114.0,
        };
        let p2_bounds = PdfRect {
            left: 72.0,
            top: 130.0,
            right: 400.0,
            bottom: 144.0,
        };
        let blocker = PageObstacle::new(
            ObstacleKind::HorizontalRule,
            PdfRect {
                left: 72.0,
                top: 148.0,
                right: 400.0,
                bottom: 152.0,
            },
            false,
        );
        let scene = make_scene(
            vec![
                make_frame("p1", p1_bounds, "Expanded\nparagraph\nlines", "Hello", 0.0),
                make_frame("p2", p2_bounds, "Second paragraph", "Second paragraph", 0.0),
            ],
            vec![blocker],
        );

        let expanded_p1 = PdfRect {
            left: 72.0,
            top: 100.0,
            right: 400.0,
            bottom: 142.0,
        };
        let outcome = apply_collision_gated_paragraph_flow_checked(&scene, "p1", expanded_p1);
        assert!(!outcome.flow_changed);
        assert!(outcome.obstructed_reason.is_some());
        assert_eq!(outcome.scene.revision, scene.revision);
        assert_eq!(outcome.scene.find_text_node("p2").unwrap().flow_dy_pt, 0.0);
    }

    #[test]
    fn newly_inserted_floating_text_box_checks_collisions_even_with_zero_dy() {
        let existing_bounds = PdfRect {
            left: 72.0,
            top: 100.0,
            right: 300.0,
            bottom: 120.0,
        };
        let overlapping_new_bounds = PdfRect {
            left: 100.0,
            top: 105.0,
            right: 250.0,
            bottom: 119.0,
        };
        let clear_new_bounds = PdfRect {
            left: 72.0,
            top: 200.0,
            right: 250.0,
            bottom: 214.0,
        };

        let overlapping_scene = make_scene(
            vec![
                make_frame(
                    "existing",
                    existing_bounds,
                    "Existing text",
                    "Existing text",
                    0.0,
                ),
                make_frame("new_box", overlapping_new_bounds, "Floating", "", 0.0),
            ],
            Vec::new(),
        );
        let blocked = apply_collision_gated_paragraph_flow_checked(
            &overlapping_scene,
            "new_box",
            overlapping_new_bounds,
        );
        assert!(!blocked.flow_changed);
        assert!(blocked.obstructed_reason.is_some());
        assert_eq!(blocked.scene.revision, overlapping_scene.revision);

        let clear_scene = make_scene(
            vec![
                make_frame(
                    "existing",
                    existing_bounds,
                    "Existing text",
                    "Existing text",
                    0.0,
                ),
                make_frame("new_box", clear_new_bounds, "Floating", "", 0.0),
            ],
            Vec::new(),
        );
        let clear =
            apply_collision_gated_paragraph_flow_checked(&clear_scene, "new_box", clear_new_bounds);
        assert!(!clear.flow_changed);
        assert!(clear.obstructed_reason.is_none());
        assert_eq!(clear.scene.revision, clear_scene.revision);
    }

    fn make_bordered_cell_obstacles(
        left: f32,
        top: f32,
        right: f32,
        bottom: f32,
    ) -> Vec<PageObstacle> {
        vec![
            PageObstacle::new(
                ObstacleKind::VerticalRule,
                PdfRect {
                    left: left - 0.74,
                    top: top + 0.5,
                    right: left + 0.74,
                    bottom: bottom - 0.5,
                },
                false,
            ),
            PageObstacle::new(
                ObstacleKind::VerticalRule,
                PdfRect {
                    left: right - 0.74,
                    top: top + 0.5,
                    right: right + 0.74,
                    bottom: bottom - 0.5,
                },
                false,
            ),
            PageObstacle::new(
                ObstacleKind::HorizontalRule,
                PdfRect {
                    left,
                    top: top - 0.74,
                    right,
                    bottom: top + 0.74,
                },
                false,
            ),
            PageObstacle::new(
                ObstacleKind::HorizontalRule,
                PdfRect {
                    left,
                    top: bottom - 0.74,
                    right,
                    bottom: bottom + 0.74,
                },
                false,
            ),
            PageObstacle::new(
                ObstacleKind::TableCell,
                PdfRect {
                    left,
                    top,
                    right,
                    bottom,
                },
                true,
            ),
        ]
    }

    #[test]
    fn table_cell_lines_near_left_border_merge_and_expand_without_collision() {
        let obstacles = make_bordered_cell_obstacles(72.0, 100.0, 400.0, 180.0);
        let l1 = make_frame(
            "l1",
            PdfRect {
                left: 72.6,
                top: 108.0,
                right: 392.0,
                bottom: 120.0,
            },
            "First line of text inside a bordered table cell that wraps cleanly",
            "First line of text inside a bordered table cell that wraps cleanly",
            0.0,
        );
        let l2 = make_frame(
            "l2",
            PdfRect {
                left: 72.7,
                top: 122.0,
                right: 240.0,
                bottom: 134.0,
            },
            "onto a second line near the left rule.",
            "onto a second line near the left rule.",
            0.0,
        );

        let font_atlas = FontAtlas::new(None);
        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            to_parsed_children(vec![
                Arc::new(SceneNode::TextFrame(Box::new(l1))),
                Arc::new(SceneNode::TextFrame(Box::new(l2))),
            ]),
            &obstacles,
            &HashSet::new(),
            612.0,
            792.0,
            &font_atlas,
        );
        let frames: Vec<&TextFrameNode> = reconstructed
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.as_ref()),
                _ => None,
            })
            .collect();
        assert_eq!(
            frames.len(),
            1,
            "Expected two in-cell lines near left VerticalRule to merge"
        );
        assert!(frames[0].text.contains("onto a second line"));

        // Expanding downward inside available cell height must not collide with the left VerticalRule.
        let scene = make_scene(vec![frames[0].clone()], obstacles);
        let expanded = PdfRect {
            left: frames[0].bounds_pt.left,
            top: frames[0].bounds_pt.top,
            right: frames[0].bounds_pt.right,
            bottom: frames[0].bounds_pt.bottom + 14.0,
        };
        let outcome = apply_collision_gated_paragraph_flow_checked(&scene, &frames[0].id, expanded);
        assert!(
            outcome.obstructed_reason.is_none(),
            "Expected in-cell downward expansion within cell height to succeed, got: {:?}",
            outcome.obstructed_reason
        );
    }

    #[test]
    fn table_cell_bottom_overflow_border_breach_and_interior_rule_still_collide() {
        let mut obstacles = make_bordered_cell_obstacles(72.0, 100.0, 400.0, 160.0);
        let cell_idx = 4usize;

        // 1. Overflowing cell bottom triggers collision.
        let overflow_bottom = PdfRect {
            left: 73.0,
            top: 120.0,
            right: 300.0,
            bottom: 159.0,
        };
        assert!(!is_rect_collision_free(
            overflow_bottom,
            &[cell_idx],
            &obstacles,
            &[],
            612.0,
            792.0,
        ));

        // 2. Expanding past cell left, right, or top borders by more than the 3.0pt containment
        //    slack triggers collision.
        let overflow_left = PdfRect {
            left: 68.5,
            top: 110.0,
            right: 200.0,
            bottom: 124.0,
        };
        let overflow_right = PdfRect {
            left: 200.0,
            top: 110.0,
            right: 403.5,
            bottom: 124.0,
        };
        let overflow_top = PdfRect {
            left: 75.0,
            top: 96.5,
            right: 200.0,
            bottom: 124.0,
        };
        assert!(!is_rect_collision_free(
            overflow_left,
            &[cell_idx],
            &obstacles,
            &[],
            612.0,
            792.0
        ));
        assert!(!is_rect_collision_free(
            overflow_right,
            &[cell_idx],
            &obstacles,
            &[],
            612.0,
            792.0
        ));
        assert!(!is_rect_collision_free(
            overflow_top,
            &[cell_idx],
            &obstacles,
            &[],
            612.0,
            792.0
        ));

        // 3. Crossing an interior HorizontalRule inside the cell triggers collision.
        obstacles.push(PageObstacle::new(
            ObstacleKind::HorizontalRule,
            PdfRect {
                left: 72.0,
                top: 134.5,
                right: 400.0,
                bottom: 135.5,
            },
            false,
        ));
        let crosses_interior = PdfRect {
            left: 73.0,
            top: 120.0,
            right: 300.0,
            bottom: 145.0,
        };
        assert!(!is_rect_collision_free(
            crosses_interior,
            &[cell_idx],
            &obstacles,
            &[],
            612.0,
            792.0,
        ));

        // 4. Floating text box (no enclosing container) crossing a table border rule still collides.
        let floating_crosses_border = PdfRect {
            left: 60.0,
            top: 110.0,
            right: 90.0,
            bottom: 124.0,
        };
        assert!(!is_rect_collision_free(
            floating_crosses_border,
            &[],
            &obstacles,
            &[],
            612.0,
            792.0,
        ));
    }

    #[test]
    fn adjacent_table_cell_padding_does_not_collide_with_column_two_text_near_shared_border() {
        let mut obstacles = make_bordered_cell_obstacles(36.0, 100.0, 72.0, 180.0);
        let col2_obstacles = make_bordered_cell_obstacles(72.0, 100.0, 400.0, 180.0);
        obstacles.extend(col2_obstacles);
        // col2 TableCell is the last element (index 9).
        let col2_cell_idx = obstacles.len() - 1;
        assert_eq!(obstacles[col2_cell_idx].kind, ObstacleKind::TableCell);

        // Text in column 2 starting 0.6pt inside the shared border (x = 72.0) must not collide
        // with column 1's padded TableCell (right = 72.0 + 1.0 = 73.0 without clamping).
        let col2_target = PdfRect {
            left: 72.6,
            top: 120.0,
            right: 350.0,
            bottom: 148.0,
        };
        assert!(is_rect_collision_free(
            col2_target,
            &[col2_cell_idx],
            &obstacles,
            &[],
            612.0,
            792.0,
        ));

        // Sibling corridor flow inside column 2 must not be blocked by the cell's own VerticalRules.
        let p1_bounds = PdfRect {
            left: 72.6,
            top: 108.0,
            right: 350.0,
            bottom: 120.0,
        };
        let p2_bounds = PdfRect {
            left: 72.6,
            top: 132.0,
            right: 350.0,
            bottom: 144.0,
        };
        let mut p1 = make_frame("p1", p1_bounds, "Para 1\nExtra", "Para 1", 0.0);
        let mut p2 = make_frame("p2", p2_bounds, "Para 2", "Para 2", 0.0);
        p1.column_bounds_pt = Some(PdfRect {
            left: 72.0,
            top: 100.0,
            right: 400.0,
            bottom: 180.0,
        });
        p2.column_bounds_pt = Some(PdfRect {
            left: 72.0,
            top: 100.0,
            right: 400.0,
            bottom: 180.0,
        });
        let scene = make_scene(vec![p1, p2], obstacles);
        let expanded_p1 = PdfRect {
            left: 72.6,
            top: 108.0,
            right: 350.0,
            bottom: 134.0,
        };
        let outcome = apply_collision_gated_paragraph_flow_checked(&scene, "p1", expanded_p1);
        assert!(outcome.obstructed_reason.is_none());
        assert!(outcome.flow_changed);
        assert!((outcome.scene.find_text_node("p2").unwrap().flow_dy_pt - 14.0).abs() < 0.1);
    }

    #[test]
    fn collect_path_obstacles_gates_rule_expansion_and_anisotropic_strokes() {
        let thin_bar = vec![
            OutlineOp::MoveTo(50.0, 100.0),
            OutlineOp::LineTo(250.0, 100.0),
            OutlineOp::LineTo(250.0, 102.0),
            OutlineOp::LineTo(50.0, 102.0),
            OutlineOp::Close,
        ];
        // Filled-only thin bar with huge unused stroke width keeps exact painted bounds.
        let mut out = Vec::new();
        collect_path_obstacles(
            &thin_bar,
            PathObstacleStyle {
                is_stroke: false,
                is_fill: true,
                fill_argb: 0xFF33_3333,
                stroke_argb: 0xFF00_0000,
                stroke_width_x_pt: 500.0,
                stroke_width_y_pt: 500.0,
            },
            (612.0, 792.0),
            &mut out,
        );
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].kind, ObstacleKind::HorizontalRule);
        assert!((out[0].bounds_pt.top - 100.0).abs() < 1e-3);
        assert!((out[0].bounds_pt.bottom - 102.0).abs() < 1e-3);

        // Stroked line with anisotropic CTM scaling expands perpendicular axis by half visual width.
        let horiz_line = vec![
            OutlineOp::MoveTo(50.0, 200.0),
            OutlineOp::LineTo(250.0, 200.0),
        ];
        let mut out_aniso = Vec::new();
        collect_path_obstacles(
            &horiz_line,
            PathObstacleStyle {
                is_stroke: true,
                is_fill: false,
                fill_argb: 0,
                stroke_argb: 0xFF00_0000,
                stroke_width_x_pt: 1.0,
                stroke_width_y_pt: 4.0,
            },
            (612.0, 792.0),
            &mut out_aniso,
        );
        assert_eq!(out_aniso.len(), 1);
        assert_eq!(out_aniso[0].kind, ObstacleKind::HorizontalRule);
        assert!((out_aniso[0].bounds_pt.top - 198.0).abs() < 1e-3);
        assert!((out_aniso[0].bounds_pt.bottom - 202.0).abs() < 1e-3);

        // Transparent path produces no rule obstacle.
        let mut out_trans = Vec::new();
        collect_path_obstacles(
            &horiz_line,
            PathObstacleStyle {
                is_stroke: true,
                is_fill: true,
                fill_argb: 0x00FF_0000,
                stroke_argb: 0x0000_0000,
                stroke_width_x_pt: 2.0,
                stroke_width_y_pt: 2.0,
            },
            (612.0, 792.0),
            &mut out_trans,
        );
        assert!(out_trans.is_empty());

        // Thick stroked bar (> 8pt) is not promoted to a HorizontalRule.
        let mut out_thick = Vec::new();
        collect_path_obstacles(
            &horiz_line,
            PathObstacleStyle {
                is_stroke: true,
                is_fill: false,
                fill_argb: 0,
                stroke_argb: 0xFF00_0000,
                stroke_width_x_pt: 12.0,
                stroke_width_y_pt: 12.0,
            },
            (612.0, 792.0),
            &mut out_thick,
        );
        assert!(
            out_thick
                .iter()
                .all(|o| o.kind != ObstacleKind::HorizontalRule)
        );
    }

    #[test]
    fn table_cell_two_pt_right_overhang_merges_and_expands_downward() {
        let mut obstacles = make_bordered_cell_obstacles(72.0, 100.0, 300.0, 220.0);
        obstacles.extend(make_bordered_cell_obstacles(300.0, 100.0, 500.0, 220.0));
        // Two lines in left cell, first line overhangs right border by 2.0pt.
        let l1 = make_frame(
            "l1",
            PdfRect {
                left: 74.0,
                top: 108.0,
                right: 302.0,
                bottom: 120.0,
            },
            "First line overhanging table border slightly",
            "First line overhanging table border slightly",
            0.0,
        );
        let l2 = make_frame(
            "l2",
            PdfRect {
                left: 74.0,
                top: 122.0,
                right: 210.0,
                bottom: 134.0,
            },
            "continues cleanly below.",
            "continues cleanly below.",
            0.0,
        );
        let font_atlas = FontAtlas::new(None);
        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            to_parsed_children(vec![
                Arc::new(SceneNode::TextFrame(Box::new(l1))),
                Arc::new(SceneNode::TextFrame(Box::new(l2))),
            ]),
            &obstacles,
            &HashSet::new(),
            612.0,
            792.0,
            &font_atlas,
        );
        let frames: Vec<&TextFrameNode> = reconstructed
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.as_ref()),
                _ => None,
            })
            .collect();
        assert_eq!(frames.len(), 1, "2pt overhanging cell lines should merge");
        let scene = make_scene(vec![frames[0].clone()], obstacles);
        let expanded = PdfRect {
            left: frames[0].bounds_pt.left,
            top: frames[0].bounds_pt.top,
            right: frames[0].bounds_pt.right,
            bottom: frames[0].bounds_pt.bottom + 14.0,
        };
        let outcome = apply_collision_gated_paragraph_flow_checked(&scene, &frames[0].id, expanded);
        assert!(
            outcome.obstructed_reason.is_none(),
            "2pt right overhang should expand downward without false collision: {:?}",
            outcome.obstructed_reason
        );
    }

    #[test]
    fn dual_and_nested_containers_merge_inside_and_split_across_boundaries() {
        let mut obstacles = make_bordered_cell_obstacles(72.0, 100.0, 400.0, 200.0);
        // Add ShadedCard with identical bounds as the TableCell (dual container).
        obstacles.push(PageObstacle::new(
            ObstacleKind::ShadedCard,
            PdfRect {
                left: 72.0,
                top: 100.0,
                right: 400.0,
                bottom: 200.0,
            },
            true,
        ));
        // Add an outer StrokeBox enclosing the whole region.
        obstacles.push(PageObstacle::new(
            ObstacleKind::StrokeBox,
            PdfRect {
                left: 50.0,
                top: 80.0,
                right: 450.0,
                bottom: 260.0,
            },
            true,
        ));

        let inner1 = make_frame(
            "in1",
            PdfRect {
                left: 80.0,
                top: 110.0,
                right: 390.0,
                bottom: 122.0,
            },
            "Paragraph inside shaded table cell wrapped cleanly",
            "Paragraph inside shaded table cell wrapped cleanly",
            0.0,
        );
        let inner2 = make_frame(
            "in2",
            PdfRect {
                left: 80.0,
                top: 124.0,
                right: 260.0,
                bottom: 136.0,
            },
            "onto the next line inside the cell.",
            "onto the next line inside the cell.",
            0.0,
        );
        // Line outside the inner cell but inside the outer StrokeBox.
        let outer1 = make_frame(
            "out1",
            PdfRect {
                left: 80.0,
                top: 210.0,
                right: 300.0,
                bottom: 222.0,
            },
            "Outer frame line below the cell.",
            "Outer frame line below the cell.",
            0.0,
        );
        let font_atlas = FontAtlas::new(None);
        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            to_parsed_children(vec![
                Arc::new(SceneNode::TextFrame(Box::new(inner1))),
                Arc::new(SceneNode::TextFrame(Box::new(inner2))),
                Arc::new(SceneNode::TextFrame(Box::new(outer1))),
            ]),
            &obstacles,
            &HashSet::new(),
            612.0,
            792.0,
            &font_atlas,
        );
        let frames: Vec<&TextFrameNode> = reconstructed
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.as_ref()),
                _ => None,
            })
            .collect();
        assert_eq!(
            frames.len(),
            2,
            "Inner lines should merge; outer stays separate"
        );
        assert!(frames[0].text.contains("onto the next line"));
        assert!(!frames[0].text.contains("Outer frame line"));
    }

    #[test]
    fn unified_break_classification_and_open_margin_three_line_wrap() {
        let font_atlas = FontAtlas::new(None);
        // 3-line unboxed paragraph ending 60pt short of column right edge, with no obstacles or
        // adjacent text columns on the right -> must keep open column width (not clamped to 440).
        let l1 = make_frame(
            "l1",
            PdfRect {
                left: 72.0,
                top: 100.0,
                right: 430.0,
                bottom: 112.0,
            },
            "This open paragraph wraps naturally before a long",
            "This open paragraph wraps naturally before a long",
            0.0,
        );
        let l2 = make_frame(
            "l2",
            PdfRect {
                left: 72.0,
                top: 114.0,
                right: 598.0,
                bottom: 126.0,
            },
            "Supercalifragilisticexpialidocious word fills line two right to edge",
            "Supercalifragilisticexpialidocious word fills line two right to edge",
            0.0,
        );
        let l3 = make_frame(
            "l3",
            PdfRect {
                left: 72.0,
                top: 128.0,
                right: 260.0,
                bottom: 140.0,
            },
            "and finishes cleanly on line three.",
            "and finishes cleanly on line three.",
            0.0,
        );
        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            to_parsed_children(vec![
                Arc::new(SceneNode::TextFrame(Box::new(l1))),
                Arc::new(SceneNode::TextFrame(Box::new(l2))),
                Arc::new(SceneNode::TextFrame(Box::new(l3))),
            ]),
            &[],
            &HashSet::new(),
            612.0,
            792.0,
            &font_atlas,
        );
        let frames: Vec<&TextFrameNode> = reconstructed
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.as_ref()),
                _ => None,
            })
            .collect();
        assert_eq!(frames.len(), 1);
        assert!(
            !frames[0].text.contains('\n'),
            "Long first word should soft-wrap without false hard break: {:?}",
            frames[0].text
        );
        assert!(
            frames[0].wrap_width_pt >= 540.0 - 72.0,
            "3-line open paragraph should retain open column width, got {}",
            frames[0].wrap_width_pt
        );
    }

    #[test]
    fn narrow_margin_open_six_line_paragraph_soft_wraps_with_open_edit_width() {
        let font_atlas = FontAtlas::new(None);
        // A wide sibling line in the same open column establishes inferred_wrap_right >= 540pt.
        let header = make_frame(
            "hdr",
            PdfRect {
                left: 72.0,
                top: 60.0,
                right: 540.0,
                bottom: 72.0,
            },
            "Wide column header spanning to the full right margin of the page.",
            "Wide column header spanning to the full right margin of the page.",
            0.0,
        );
        // 6-line unboxed prose paragraph wrapping consistently around x=412pt inside the 540pt
        // open column (obstacle-free right margin).
        let lines = [
            (
                "l1",
                110.0,
                408.0,
                "Professional engineering practice requires careful",
            ),
            (
                "l2",
                124.0,
                412.0,
                "evaluation of ethical principles and responsibility",
            ),
            (
                "l3",
                138.0,
                405.0,
                "toward clients colleagues and the broader public",
            ),
            (
                "l4",
                152.0,
                410.0,
                "whenever technical decisions influence safety or",
            ),
            (
                "l5",
                166.0,
                409.0,
                "long term sustainability across modern systems",
            ),
            ("l6", 180.0, 250.0, "in daily industrial workflows."),
        ];
        let mut nodes: Vec<Arc<SceneNode>> = vec![Arc::new(SceneNode::TextFrame(Box::new(header)))];
        for (id, top, right, text) in lines {
            nodes.push(Arc::new(SceneNode::TextFrame(Box::new(make_frame(
                id,
                PdfRect {
                    left: 72.0,
                    top,
                    right,
                    bottom: top + 12.0,
                },
                text,
                text,
                0.0,
            )))));
        }

        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            to_parsed_children(nodes),
            &[],
            &HashSet::new(),
            612.0,
            792.0,
            &font_atlas,
        );
        let frames: Vec<&TextFrameNode> = reconstructed
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.as_ref()),
                _ => None,
            })
            .collect();
        assert_eq!(
            frames.len(),
            2,
            "Expected header + 1 merged 6-line paragraph, got {} frames: {:?}",
            frames.len(),
            frames.iter().map(|f| &f.text).collect::<Vec<_>>()
        );
        let para = frames[1];
        assert!(
            !para.text.contains('\n'),
            "Narrow-margin 6-line open paragraph must soft-wrap with zero false hard breaks: {:?}",
            para.text
        );
        assert!(
            para.text.contains("in daily industrial workflows."),
            "Expected all 6 lines merged into paragraph: {:?}",
            para.text
        );
        assert!(
            para.wrap_width_pt >= 540.0 - 72.0,
            "Open-margin 6-line paragraph must retain full column wrap_width_pt, got {}",
            para.wrap_width_pt
        );
    }

    #[test]
    fn wide_leading_open_paragraph_merges_orphan_trailing_word() {
        let font_atlas = FontAtlas::new(None);
        // Wide sibling line in the same open column pushes inferred_wrap_right to 540pt.
        let header = make_frame(
            "hdr",
            PdfRect {
                left: 72.0,
                top: 60.0,
                right: 540.0,
                bottom: 72.0,
            },
            "Wide column header spanning to the full right margin of the page.",
            "Wide column header spanning to the full right margin of the page.",
            0.0,
        );
        // 1.6x leading (19.2pt baseline step for 12pt font) unboxed narrow-margin paragraph
        // ending with a short trailing orphan word ("society.").
        let lines = [
            (
                "l1",
                110.0,
                406.0,
                "Value education cultivates moral clarity and civic",
            ),
            (
                "l2",
                129.2,
                410.0,
                "awareness so graduates contribute responsibly to",
            ),
            (
                "l3",
                148.4,
                403.0,
                "sustainable development and harmonious human",
            ),
            ("l4", 167.6, 118.0, "society."),
        ];
        let mut nodes: Vec<Arc<SceneNode>> = vec![Arc::new(SceneNode::TextFrame(Box::new(header)))];
        for (id, top, right, text) in lines {
            nodes.push(Arc::new(SceneNode::TextFrame(Box::new(make_frame(
                id,
                PdfRect {
                    left: 72.0,
                    top,
                    right,
                    bottom: top + 12.0,
                },
                text,
                text,
                0.0,
            )))));
        }

        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            to_parsed_children(nodes),
            &[],
            &HashSet::new(),
            612.0,
            792.0,
            &font_atlas,
        );
        let frames: Vec<&TextFrameNode> = reconstructed
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.as_ref()),
                _ => None,
            })
            .collect();
        assert_eq!(
            frames.len(),
            2,
            "Wide-leading paragraph must merge trailing word into parent paragraph, got {} frames: {:?}",
            frames.len(),
            frames.iter().map(|f| &f.text).collect::<Vec<_>>()
        );
        let para = frames[1];
        assert!(
            !para.text.contains('\n'),
            "Wide-leading soft-wrapped paragraph must have zero false hard breaks: {:?}",
            para.text
        );
        assert!(
            para.text.ends_with("society."),
            "Trailing word 'society.' must be merged into parent paragraph: {:?}",
            para.text
        );
        assert!(
            para.wrap_width_pt >= 540.0 - 72.0,
            "Wide-leading open paragraph must retain full column wrap_width_pt, got {}",
            para.wrap_width_pt
        );
    }

    #[test]
    fn open_margin_cache_reuses_edit_width_without_skipping_join_wrap_right() {
        let font_atlas = FontAtlas::new(None);
        // Wide sibling line in the same open column sets inferred_wrap_right >= 540pt.
        let header = make_frame(
            "hdr",
            PdfRect {
                left: 72.0,
                top: 60.0,
                right: 540.0,
                bottom: 72.0,
            },
            "Wide column header spanning to the full right margin of the page.",
            "Wide column header spanning to the full right margin of the page.",
            0.0,
        );
        // Paragraph 1 + Paragraph 2 form a single 5-line chain inside detect_local_narrow_wrap_right
        // (1.6x leading = 19.2pt). Line 2's gap to local_max_r (410pt) is ~7pt over space+first_word
        // (passes the +8pt chain check, populating open_margin_free_until = 6, but breaks at +6pt in
        // can_merge_paragraph_line with wide leading). The subsequent 3-line paragraph starts inside
        // open_margin_free_until and must still get join_wrap_right = local_max_r (0 '\n') plus
        // edit_wrap_right = inferred_wrap_right (>= 540 - 72).
        let next_word_w = measure_first_word_visual_pt(
            &make_frame(
                "probe",
                PdfRect {
                    left: 72.0,
                    top: 148.4,
                    right: 408.0,
                    bottom: 160.4,
                },
                "Second paragraph starts here with continuous prose",
                "Second paragraph starts here with continuous prose",
                0.0,
            ),
            &font_atlas,
        );
        let space_w = (12.0f32 * 0.28).max(2.0);
        // Set line 2 right so (410.0 - l2_right) == space_w + next_word_w + 7.0 (in (6.0, 8.0]).
        let l2_right = 410.0 - (space_w + next_word_w + 7.0);
        let lines = [
            (
                "l1",
                110.0,
                410.0,
                "First paragraph wraps cleanly along the narrow",
            ),
            ("l2", 129.2, l2_right, "margin before stopping cleanly."),
            (
                "l3",
                148.4,
                402.0,
                "Second paragraph starts here with continuous prose",
            ),
            (
                "l4",
                167.6,
                410.0,
                "that wraps cleanly across the narrow right margin",
            ),
            ("l5", 186.8, 220.0, "and finishes naturally."),
        ];
        let mut nodes: Vec<Arc<SceneNode>> = vec![Arc::new(SceneNode::TextFrame(Box::new(header)))];
        for (id, top, right, text) in lines {
            nodes.push(Arc::new(SceneNode::TextFrame(Box::new(make_frame(
                id,
                PdfRect {
                    left: 72.0,
                    top,
                    right,
                    bottom: top + 12.0,
                },
                text,
                text,
                0.0,
            )))));
        }

        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            to_parsed_children(nodes),
            &[],
            &HashSet::new(),
            612.0,
            792.0,
            &font_atlas,
        );
        let frames: Vec<&TextFrameNode> = reconstructed
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.as_ref()),
                _ => None,
            })
            .collect();
        assert_eq!(
            frames.len(),
            3,
            "Expected header + 2 merged paragraphs, got {} frames: {:?}",
            frames.len(),
            frames.iter().map(|f| &f.text).collect::<Vec<_>>()
        );
        let second_para = frames[2];
        assert!(
            !second_para.text.contains('\n'),
            "Second paragraph inside open_margin_free_until must still soft-wrap: {:?}",
            second_para.text
        );
        assert!(
            second_para.text.ends_with("and finishes naturally."),
            "Second paragraph must merge all 3 lines: {:?}",
            second_para.text
        );
        assert!(
            second_para.wrap_width_pt >= 540.0 - 72.0,
            "Second paragraph must retain open column wrap_width_pt, got {}",
            second_para.wrap_width_pt
        );
    }

    fn rect_outline_ops(left: f32, top: f32, right: f32, bottom: f32) -> Vec<OutlineOp> {
        vec![
            OutlineOp::MoveTo(left, top),
            OutlineOp::LineTo(right, top),
            OutlineOp::LineTo(right, bottom),
            OutlineOp::LineTo(left, bottom),
            OutlineOp::Close,
        ]
    }

    fn filled_card_style(fill_argb: u32) -> PathObstacleStyle {
        PathObstacleStyle {
            is_stroke: false,
            is_fill: true,
            fill_argb,
            stroke_argb: 0,
            stroke_width_x_pt: 0.0,
            stroke_width_y_pt: 0.0,
        }
    }

    #[test]
    fn stacked_shaded_strips_coalesce_and_allow_paragraph_merge_and_growth() {
        let mut raw = Vec::new();
        let fill = 0xFFE8_EEF5;
        // 5 touching single-line shaded strips (~17.3pt tall each) matching a 5-line callout.
        for i in 0..5 {
            let top = 100.0 + i as f32 * 17.3;
            let bottom = top + 17.3;
            // Slight 1.5pt horizontal jitter within the 3pt tolerance.
            let left = 72.0 + if i % 2 == 0 { 0.0 } else { 1.5 };
            let right = 500.0 - if i % 2 == 0 { 0.0 } else { 1.0 };
            collect_path_obstacles(
                &rect_outline_ops(left, top, right, bottom),
                filled_card_style(fill),
                (612.0, 792.0),
                &mut raw,
            );
        }
        assert_eq!(raw.len(), 5);
        assert!(
            raw.iter()
                .all(|o| !o.is_curved && o.fill_argb == Some(fill))
        );

        let lines: Vec<Arc<SceneNode>> = (0..5)
            .map(|i| {
                let top = 103.0 + i as f32 * 17.3;
                let text = if i < 4 {
                    format!("Callout line {i} wrapped cleanly across the shaded box width")
                } else {
                    "and concludes cleanly on line five.".to_string()
                };
                let right = if i < 4 { 486.0 } else { 280.0 };
                Arc::new(SceneNode::TextFrame(Box::new(make_frame(
                    &format!("c{i}"),
                    PdfRect {
                        left: 78.0,
                        top,
                        right,
                        bottom: top + 11.5,
                    },
                    &text,
                    &text,
                    0.0,
                ))))
            })
            .collect();

        let lines = to_parsed_children(lines);
        let (final_obs, footer_ids) = finalize_page_obstacles_owned(&lines, raw, 612.0, 792.0);
        let cards: Vec<&PageObstacle> = final_obs
            .iter()
            .filter(|o| o.kind == ObstacleKind::ShadedCard)
            .collect();
        assert_eq!(
            cards.len(),
            1,
            "5 touching same-color strips should coalesce into 1 ShadedCard, got {:?}",
            cards
        );
        assert!(cards[0].is_container);
        assert!((cards[0].bounds_pt.top - 100.0).abs() < 0.1);
        assert!((cards[0].bounds_pt.bottom - 186.5).abs() < 0.2);

        let font_atlas = FontAtlas::new(None);
        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            lines,
            &final_obs,
            &footer_ids,
            612.0,
            792.0,
            &font_atlas,
        );
        let frames: Vec<&TextFrameNode> = reconstructed
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.as_ref()),
                _ => None,
            })
            .collect();
        assert_eq!(
            frames.len(),
            1,
            "All 5 callout lines should merge into one TextFrameNode inside unified ShadedCard"
        );
        assert_eq!(frames[0].original_lines.len(), 5);

        // Growth within the unified card (e.g. first 2 lines growing downward inside the 86.5pt box)
        // must not hit a false single-strip collision.
        let inner_two_line = make_frame(
            "p_in",
            PdfRect {
                left: 78.0,
                top: 103.0,
                right: 486.0,
                bottom: 132.0,
            },
            "Line 1\nLine 2\nLine 3",
            "Line 1\nLine 2",
            0.0,
        );
        let scene = make_scene(vec![inner_two_line], final_obs);
        let expanded = PdfRect {
            left: 78.0,
            top: 103.0,
            right: 486.0,
            bottom: 150.0,
        };
        let outcome = apply_collision_gated_paragraph_flow_checked(&scene, "p_in", expanded);
        assert!(
            outcome.obstructed_reason.is_none(),
            "Growth inside unified ShadedCard should succeed without false LayoutCollision: {:?}",
            outcome.obstructed_reason
        );
    }

    #[test]
    fn alternating_color_or_separated_shaded_rows_stay_separate() {
        let mut raw = Vec::new();
        // Alternating-color shaded rows (e.g. zebra-striped table bands).
        collect_path_obstacles(
            &rect_outline_ops(72.0, 100.0, 500.0, 120.0),
            filled_card_style(0xFFF0_F4F8),
            (612.0, 792.0),
            &mut raw,
        );
        collect_path_obstacles(
            &rect_outline_ops(72.0, 120.0, 500.0, 140.0),
            filled_card_style(0xFFE0_E8F0),
            (612.0, 792.0),
            &mut raw,
        );
        collect_path_obstacles(
            &rect_outline_ops(72.0, 140.0, 500.0, 160.0),
            filled_card_style(0xFFF0_F4F8),
            (612.0, 792.0),
            &mut raw,
        );

        let (final_obs, _) = finalize_page_obstacles_owned(&[], raw, 612.0, 792.0);
        let cards: Vec<&PageObstacle> = final_obs
            .iter()
            .filter(|o| o.kind == ObstacleKind::ShadedCard)
            .collect();
        assert_eq!(
            cards.len(),
            3,
            "Alternating-color rows must remain 3 distinct ShadedCards"
        );

        // Same-color strips separated by a HorizontalRule must remain separate.
        let mut raw_ruled = Vec::new();
        let same_fill = 0xFFE8_EEF5;
        collect_path_obstacles(
            &rect_outline_ops(72.0, 200.0, 500.0, 220.0),
            filled_card_style(same_fill),
            (612.0, 792.0),
            &mut raw_ruled,
        );
        collect_path_obstacles(
            &rect_outline_ops(72.0, 220.0, 500.0, 240.0),
            filled_card_style(same_fill),
            (612.0, 792.0),
            &mut raw_ruled,
        );
        raw_ruled.push(PageObstacle::new(
            ObstacleKind::HorizontalRule,
            PdfRect {
                left: 72.0,
                top: 219.5,
                right: 500.0,
                bottom: 220.5,
            },
            false,
        ));
        let (obs_ruled, _) = finalize_page_obstacles_owned(&[], raw_ruled, 612.0, 792.0);
        assert_eq!(
            obs_ruled
                .iter()
                .filter(|o| o.kind == ObstacleKind::ShadedCard)
                .count(),
            2,
            "Same-color strips separated by a HorizontalRule must not coalesce"
        );

        // Same-color strips inside separate TableCell rows must remain separate.
        let mut raw_cells = Vec::new();
        collect_path_obstacles(
            &rect_outline_ops(72.0, 300.0, 500.0, 320.0),
            filled_card_style(same_fill),
            (612.0, 792.0),
            &mut raw_cells,
        );
        collect_path_obstacles(
            &rect_outline_ops(72.0, 320.0, 500.0, 340.0),
            filled_card_style(same_fill),
            (612.0, 792.0),
            &mut raw_cells,
        );
        raw_cells.push(PageObstacle::new(
            ObstacleKind::TableCell,
            PdfRect {
                left: 72.0,
                top: 300.0,
                right: 500.0,
                bottom: 320.0,
            },
            true,
        ));
        raw_cells.push(PageObstacle::new(
            ObstacleKind::TableCell,
            PdfRect {
                left: 72.0,
                top: 320.0,
                right: 500.0,
                bottom: 340.0,
            },
            true,
        ));
        let (obs_cells, _) = finalize_page_obstacles_owned(&[], raw_cells, 612.0, 792.0);
        assert_eq!(
            obs_cells
                .iter()
                .filter(|o| o.kind == ObstacleKind::ShadedCard)
                .count(),
            2,
            "Same-color strips inside separate TableCells must not coalesce"
        );

        // Same-color strips with different horizontal spans (> 3pt) must remain separate.
        let mut raw_spans = Vec::new();
        collect_path_obstacles(
            &rect_outline_ops(72.0, 400.0, 500.0, 420.0),
            filled_card_style(same_fill),
            (612.0, 792.0),
            &mut raw_spans,
        );
        collect_path_obstacles(
            &rect_outline_ops(72.0, 420.0, 360.0, 440.0),
            filled_card_style(same_fill),
            (612.0, 792.0),
            &mut raw_spans,
        );
        let (obs_spans, _) = finalize_page_obstacles_owned(&[], raw_spans, 612.0, 792.0);
        assert_eq!(
            obs_spans
                .iter()
                .filter(|o| o.kind == ObstacleKind::ShadedCard)
                .count(),
            2,
            "Same-color strips with different horizontal spans must not coalesce"
        );
    }

    #[test]
    fn off_canvas_circle_and_curved_fills_are_excluded_and_keep_positive_column_bounds() {
        let mut raw = Vec::new();
        // Off-canvas circle off-canvas circle: (-86.4, -115.2, 244.8, 216.0).
        let circle_ops = vec![
            OutlineOp::MoveTo(79.2, -115.2),
            OutlineOp::CubicTo(170.6, -115.2, 244.8, -41.0, 244.8, 50.4),
            OutlineOp::CubicTo(244.8, 141.8, 170.6, 216.0, 79.2, 216.0),
            OutlineOp::CubicTo(-12.2, 216.0, -86.4, 141.8, -86.4, 50.4),
            OutlineOp::CubicTo(-86.4, -41.0, -12.2, -115.2, 79.2, -115.2),
            OutlineOp::Close,
        ];
        collect_path_obstacles(
            &circle_ops,
            filled_card_style(0xFFD9_EAD3),
            (720.0, 405.0),
            &mut raw,
        );
        // Also add an on-canvas curved decorative blob.
        let blob_ops = vec![
            OutlineOp::MoveTo(100.0, 100.0),
            OutlineOp::CubicTo(180.0, 90.0, 220.0, 150.0, 200.0, 220.0),
            OutlineOp::CubicTo(150.0, 250.0, 90.0, 210.0, 100.0, 100.0),
            OutlineOp::Close,
        ];
        collect_path_obstacles(
            &blob_ops,
            filled_card_style(0xFFFF_E599),
            (720.0, 405.0),
            &mut raw,
        );
        assert_eq!(raw.len(), 2);
        assert!(raw.iter().all(|o| o.is_curved));

        let l1 = make_frame(
            "s1",
            PdfRect {
                left: 48.0,
                top: 140.0,
                right: 660.0,
                bottom: 152.0,
            },
            "Presentation slide summary line one wraps cleanly across the slide width",
            "Presentation slide summary line one wraps cleanly across the slide width",
            0.0,
        );
        let l2 = make_frame(
            "s2",
            PdfRect {
                left: 48.0,
                top: 155.0,
                right: 320.0,
                bottom: 167.0,
            },
            "onto the second line over decorative art.",
            "onto the second line over decorative art.",
            0.0,
        );
        let nodes = vec![
            Arc::new(SceneNode::TextFrame(Box::new(l1))),
            Arc::new(SceneNode::TextFrame(Box::new(l2))),
        ];
        let nodes = to_parsed_children(nodes);
        let (final_obs, footer_ids) = finalize_page_obstacles_owned(&nodes, raw, 720.0, 405.0);
        assert!(
            final_obs.iter().all(|o| o.kind != ObstacleKind::ShadedCard),
            "Off-canvas circle and curved blob should be excluded from ShadedCard obstacles"
        );

        let font_atlas = FontAtlas::new(None);
        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            nodes,
            &final_obs,
            &footer_ids,
            720.0,
            405.0,
            &font_atlas,
        );
        let frames: Vec<&TextFrameNode> = reconstructed
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.as_ref()),
                _ => None,
            })
            .collect();
        assert_eq!(
            frames.len(),
            1,
            "Slide lines over decorative circle should merge"
        );
        let col = frames[0]
            .column_bounds_pt
            .expect("merged slide paragraph should have column bounds");
        assert!(
            col.left >= 0.0 && col.top >= 0.0,
            "Column bounds must not be negative: {:?}",
            col
        );
    }

    #[test]
    fn straddling_accent_card_is_excluded_without_splitting_paragraph() {
        let mut raw = Vec::new();
        // Accent card x=378.8..656.0 straddling text x=362.2..588.4 (straddling accent card pattern).
        collect_path_obstacles(
            &rect_outline_ops(378.8, 120.0, 656.0, 260.0),
            filled_card_style(0xFFF3_F6FA),
            (720.0, 405.0),
            &mut raw,
        );
        let l1 = make_frame(
            "a1",
            PdfRect {
                left: 362.2,
                top: 140.0,
                right: 588.4,
                bottom: 152.0,
            },
            "Slide paragraph line straddling an accent card",
            "Slide paragraph line straddling an accent card",
            0.0,
        );
        let l2 = make_frame(
            "a2",
            PdfRect {
                left: 362.2,
                top: 156.0,
                right: 540.0,
                bottom: 168.0,
            },
            "continues cleanly without obs_between_card split.",
            "continues cleanly without obs_between_card split.",
            0.0,
        );
        let nodes = vec![
            Arc::new(SceneNode::TextFrame(Box::new(l1))),
            Arc::new(SceneNode::TextFrame(Box::new(l2))),
        ];

        let nodes = to_parsed_children(nodes);
        let (final_obs, footer_ids) = finalize_page_obstacles_owned(&nodes, raw, 720.0, 405.0);
        assert!(
            final_obs.iter().all(|o| o.kind != ObstacleKind::ShadedCard),
            "Straddling decorative accent card should be excluded"
        );

        let font_atlas = FontAtlas::new(None);
        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            nodes,
            &final_obs,
            &footer_ids,
            720.0,
            405.0,
            &font_atlas,
        );
        let frames: Vec<&TextFrameNode> = reconstructed
            .iter()
            .filter_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.as_ref()),
                _ => None,
            })
            .collect();
        assert_eq!(
            frames.len(),
            1,
            "Straddling accent card must not split paragraph lines"
        );
    }

    #[test]
    fn single_line_tight_clip_expands_into_open_horizontal_runway() {
        let font_atlas = FontAtlas::new(None);
        let clip_rect = |r: PdfRect| ClipPath {
            ops: vec![
                OutlineOp::MoveTo(r.left, r.top),
                OutlineOp::LineTo(r.right, r.top),
                OutlineOp::LineTo(r.right, r.bottom),
                OutlineOp::LineTo(r.left, r.bottom),
                OutlineOp::Close,
            ],
            even_odd: false,
        };

        // 1. Open page right margin: tight clip path (only +1pt slack) expands to page_w - 12.0.
        let mut heading = make_frame(
            "h1",
            PdfRect {
                left: 72.0,
                top: 100.0,
                right: 220.0,
                bottom: 118.0,
            },
            "Project Abstract",
            "Project Abstract",
            0.0,
        );
        heading.clip_paths = Arc::new(vec![clip_rect(PdfRect {
            left: 70.0,
            top: 96.0,
            right: 221.0,
            bottom: 122.0,
        })]);

        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            to_parsed_children(vec![Arc::new(SceneNode::TextFrame(Box::new(
                heading.clone(),
            )))]),
            &[],
            &HashSet::new(),
            612.0,
            792.0,
            &font_atlas,
        );
        let SceneNode::TextFrame(tf) = reconstructed[0].as_ref() else {
            panic!("expected TextFrame");
        };
        assert!(
            tf.wrap_width_pt >= (612.0 - 12.0) - 72.0 - 0.5,
            "tight-clipped single-line heading should expand into open margin, got wrap_width_pt={}",
            tf.wrap_width_pt
        );

        // 2. VerticalRule to the right stops expansion at rule.left - 2.0.
        let obstacles = vec![PageObstacle::new(
            ObstacleKind::VerticalRule,
            PdfRect {
                left: 340.0,
                top: 80.0,
                right: 342.0,
                bottom: 200.0,
            },
            false,
        )];
        let (reconstructed_rule, _) = reconstruct_columns_and_paragraphs_owned(
            to_parsed_children(vec![Arc::new(SceneNode::TextFrame(Box::new(
                heading.clone(),
            )))]),
            &obstacles,
            &HashSet::new(),
            612.0,
            792.0,
            &font_atlas,
        );
        let SceneNode::TextFrame(tf_rule) = reconstructed_rule[0].as_ref() else {
            panic!("expected TextFrame");
        };
        assert!(
            tf_rule.wrap_width_pt > heading.bounds_pt.width() + 50.0
                && tf_rule.bounds_pt.left + tf_rule.wrap_width_pt <= 338.0 + 0.1,
            "runway must stop before VerticalRule at x=340, got right={}",
            tf_rule.bounds_pt.left + tf_rule.wrap_width_pt
        );

        // 3. Same-band sibling text frame to the right stops expansion at sibling.left - 2.0.
        let right_sib = make_frame(
            "sib",
            PdfRect {
                left: 310.0,
                top: 100.0,
                right: 420.0,
                bottom: 118.0,
            },
            "Right Label",
            "Right Label",
            0.0,
        );
        let (reconstructed_sib, _) = reconstruct_columns_and_paragraphs_owned(
            to_parsed_children(vec![
                Arc::new(SceneNode::TextFrame(Box::new(heading))),
                Arc::new(SceneNode::TextFrame(Box::new(right_sib))),
            ]),
            &[],
            &HashSet::new(),
            612.0,
            792.0,
            &font_atlas,
        );
        let tf_sib = reconstructed_sib
            .iter()
            .find_map(|n| match n.as_ref() {
                SceneNode::TextFrame(f) if f.id == "h1" => Some(f),
                _ => None,
            })
            .expect("h1 frame");
        assert!(
            tf_sib.bounds_pt.left + tf_sib.wrap_width_pt <= 308.0 + 0.1
                && tf_sib.bounds_pt.left + tf_sib.wrap_width_pt >= 307.0,
            "runway must stop before same-band sibling at x=310, got right={}",
            tf_sib.bounds_pt.left + tf_sib.wrap_width_pt
        );
    }

    #[test]
    fn single_line_in_container_respects_interior_right_edge() {
        let font_atlas = FontAtlas::new(None);
        for kind in [
            ObstacleKind::TableCell,
            ObstacleKind::ShadedCard,
            ObstacleKind::StrokeBox,
        ] {
            let cell = PageObstacle::new(
                kind,
                PdfRect {
                    left: 70.0,
                    top: 90.0,
                    right: 224.0,
                    bottom: 130.0,
                },
                true,
            );
            let label = make_frame(
                "cell_lbl",
                PdfRect {
                    left: 74.0,
                    top: 100.0,
                    right: 220.0,
                    bottom: 114.0,
                },
                "Staff Signature",
                "Staff Signature",
                0.0,
            );
            let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
                to_parsed_children(vec![Arc::new(SceneNode::TextFrame(Box::new(label)))]),
                &[cell],
                &HashSet::new(),
                612.0,
                792.0,
                &font_atlas,
            );
            let SceneNode::TextFrame(tf) = reconstructed[0].as_ref() else {
                panic!("expected TextFrame");
            };
            assert!(
                tf.bounds_pt.left + tf.wrap_width_pt <= 224.0 + 0.1,
                "{kind:?} frame must never expand past container right edge 224.0, got {}",
                tf.bounds_pt.left + tf.wrap_width_pt
            );
        }
    }

    #[test]
    fn rotated_and_fully_clipped_single_lines_do_not_expand() {
        let font_atlas = FontAtlas::new(None);

        let mut rotated = make_frame(
            "rot",
            PdfRect {
                left: 72.0,
                top: 100.0,
                right: 180.0,
                bottom: 114.0,
            },
            "Rotated Heading",
            "Rotated Heading",
            0.0,
        );
        rotated.text_matrix_before = PdfMatrix {
            a: 0.0,
            b: 1.0,
            c: -1.0,
            d: 0.0,
            e: 72.0,
            f: 692.0,
        };
        rotated.wrap_width_pt = 108.0;

        let mut clipped_out = make_frame(
            "hidden",
            PdfRect {
                left: 72.0,
                top: 140.0,
                right: 220.0,
                bottom: 154.0,
            },
            "Hidden Clipped Text",
            "Hidden Clipped Text",
            0.0,
        );
        clipped_out.clip_paths = Arc::new(vec![ClipPath {
            ops: vec![
                OutlineOp::MoveTo(10.0, 400.0),
                OutlineOp::LineTo(50.0, 400.0),
                OutlineOp::LineTo(50.0, 420.0),
                OutlineOp::LineTo(10.0, 420.0),
                OutlineOp::Close,
            ],
            even_odd: false,
        }]);

        let (reconstructed, _) = reconstruct_columns_and_paragraphs_owned(
            to_parsed_children(vec![
                Arc::new(SceneNode::TextFrame(Box::new(rotated))),
                Arc::new(SceneNode::TextFrame(Box::new(clipped_out))),
            ]),
            &[],
            &HashSet::new(),
            612.0,
            792.0,
            &font_atlas,
        );
        let rot_tf = reconstructed
            .iter()
            .find_map(|n| match n.as_ref() {
                SceneNode::TextFrame(f) if f.id == "rot" => Some(f),
                _ => None,
            })
            .expect("rot");
        assert!(
            (rot_tf.wrap_width_pt - 108.0).abs() < 0.1,
            "rotated frame wrap_width_pt must remain unchanged, got {}",
            rot_tf.wrap_width_pt
        );
        let hidden_tf = reconstructed
            .iter()
            .find_map(|n| match n.as_ref() {
                SceneNode::TextFrame(f) if f.id == "hidden" => Some(f),
                _ => None,
            })
            .expect("hidden");
        assert!(
            hidden_tf.wrap_width_pt <= hidden_tf.bounds_pt.width() + 5.0,
            "fully clipped-out frame must not expand into open runway, got {}",
            hidden_tf.wrap_width_pt
        );
    }

    #[test]
    fn horizontal_growth_collision_gating_blocks_right_obstacle_and_sibling() {
        let p1_bounds = PdfRect {
            left: 72.0,
            top: 100.0,
            right: 200.0,
            bottom: 114.0,
        };
        let p1 = make_frame("p1", p1_bounds, "Heading", "Heading", 0.0);
        let right_sib = make_frame(
            "sib_right",
            PdfRect {
                left: 240.0,
                top: 100.0,
                right: 320.0,
                bottom: 114.0,
            },
            "Sibling",
            "Sibling",
            0.0,
        );
        let scene_with_sib = make_scene(vec![p1.clone(), right_sib], vec![]);

        // Expanding into open space (right = 230) before sibling at x = 240 is allowed.
        let clear_bounds = PdfRect {
            right: 230.0,
            ..p1_bounds
        };
        let ok = apply_collision_gated_paragraph_flow_checked(&scene_with_sib, "p1", clear_bounds);
        assert!(
            ok.obstructed_reason.is_none(),
            "clear horizontal expansion should succeed, got {:?}",
            ok.obstructed_reason
        );

        // Expanding into right sibling (right = 250) must be rejected.
        let overlapping_sib = PdfRect {
            right: 250.0,
            ..p1_bounds
        };
        let blocked_sib =
            apply_collision_gated_paragraph_flow_checked(&scene_with_sib, "p1", overlapping_sib);
        assert!(
            blocked_sib.obstructed_reason.is_some(),
            "horizontal expansion overlapping right sibling must be obstructed"
        );

        // Expanding into a right-hand VerticalRule obstacle must be rejected.
        let scene_with_rule = make_scene(
            vec![p1],
            vec![PageObstacle::new(
                ObstacleKind::VerticalRule,
                PdfRect {
                    left: 235.0,
                    top: 80.0,
                    right: 237.0,
                    bottom: 160.0,
                },
                false,
            )],
        );
        let overlapping_rule = PdfRect {
            right: 245.0,
            ..p1_bounds
        };
        let blocked_rule =
            apply_collision_gated_paragraph_flow_checked(&scene_with_rule, "p1", overlapping_rule);
        assert!(
            blocked_rule.obstructed_reason.is_some(),
            "horizontal expansion overlapping right VerticalRule must be obstructed"
        );
    }

    #[test]
    fn collect_path_obstacles_caps_per_page_raw_obstacles() {
        let mut out = Vec::new();
        let style = PathObstacleStyle {
            is_stroke: false,
            is_fill: true,
            fill_argb: 0xFF00_0000,
            stroke_argb: 0,
            stroke_width_x_pt: 0.0,
            stroke_width_y_pt: 0.0,
        };
        for i in 0..(MAX_PATH_OBSTACLES_PER_PAGE + 500) {
            let y = (i as f32) * 4.0;
            let ops = [
                OutlineOp::MoveTo(0.0, y),
                OutlineOp::LineTo(20.0, y),
                OutlineOp::LineTo(20.0, y + 1.0),
                OutlineOp::LineTo(0.0, y + 1.0),
                OutlineOp::Close,
            ];
            collect_path_obstacles(&ops, style, (612.0, 792.0), &mut out);
        }
        assert_eq!(out.len(), MAX_PATH_OBSTACLES_PER_PAGE);
    }

    #[test]
    fn finalize_page_obstacles_skips_oversized_table_grid_without_oom() {
        let count = 15_000usize;
        let mut raw = Vec::with_capacity(count * 2);
        for i in 0..count {
            let pos = (i * 4) as f32;
            raw.push(PageObstacle::new(
                ObstacleKind::HorizontalRule,
                PdfRect {
                    left: 0.0,
                    top: pos,
                    right: 20.0,
                    bottom: pos + 1.0,
                },
                false,
            ));
            raw.push(PageObstacle::new(
                ObstacleKind::VerticalRule,
                PdfRect {
                    left: pos,
                    top: 0.0,
                    right: pos + 1.0,
                    bottom: 20.0,
                },
                false,
            ));
        }
        let (obstacles, _) = finalize_page_obstacles_owned(&[], raw, 612.0, 792.0);
        let table_cells = obstacles
            .iter()
            .filter(|o| o.kind == ObstacleKind::TableCell)
            .count();
        assert_eq!(
            table_cells, 0,
            "oversized rule grid exceeding axis cap must skip TableCell synthesis"
        );
    }

    #[test]
    fn finalize_page_obstacles_enforces_grid_cell_and_table_cell_caps() {
        // 1. Grid within MAX_TABLE_GRID_AXIS (300 <= 512) but exceeding MAX_TABLE_GRID_CELLS
        //    (300 * 300 = 90_000 > 65_536) must skip TableCell synthesis cleanly.
        let mut over_cells_raw = Vec::with_capacity(600);
        let span = 300.0 * 20.0;
        for i in 0..300 {
            let pos = (i as f32) * 20.0;
            over_cells_raw.push(PageObstacle::new(
                ObstacleKind::HorizontalRule,
                PdfRect {
                    left: 0.0,
                    top: pos,
                    right: span,
                    bottom: pos + 1.0,
                },
                false,
            ));
            over_cells_raw.push(PageObstacle::new(
                ObstacleKind::VerticalRule,
                PdfRect {
                    left: pos,
                    top: 0.0,
                    right: pos + 1.0,
                    bottom: span,
                },
                false,
            ));
        }
        let (over_cells_obs, _) = finalize_page_obstacles_owned(&[], over_cells_raw, span, span);
        assert_eq!(
            over_cells_obs
                .iter()
                .filter(|o| o.kind == ObstacleKind::TableCell)
                .count(),
            0,
            "grid exceeding MAX_TABLE_GRID_CELLS must skip TableCell synthesis"
        );

        // 2. Grid within MAX_TABLE_GRID_CELLS (150 * 150 = 22_500 <= 65_536) with 149 * 149 =
        //    22_201 valid intersections must cap emitted TableCell obstacles at
        //    MAX_TABLE_CELL_OBSTACLES.
        let mut capped_raw = Vec::with_capacity(300);
        let capped_span = 150.0 * 20.0;
        for i in 0..150 {
            let pos = (i as f32) * 20.0;
            capped_raw.push(PageObstacle::new(
                ObstacleKind::HorizontalRule,
                PdfRect {
                    left: 0.0,
                    top: pos,
                    right: capped_span,
                    bottom: pos + 1.0,
                },
                false,
            ));
            capped_raw.push(PageObstacle::new(
                ObstacleKind::VerticalRule,
                PdfRect {
                    left: pos,
                    top: 0.0,
                    right: pos + 1.0,
                    bottom: capped_span,
                },
                false,
            ));
        }
        let (capped_obs, _) =
            finalize_page_obstacles_owned(&[], capped_raw, capped_span, capped_span);
        assert_eq!(
            capped_obs
                .iter()
                .filter(|o| o.kind == ObstacleKind::TableCell)
                .count(),
            MAX_TABLE_CELL_OBSTACLES,
            "dense in-bounds table grid must cap synthesized TableCell obstacles"
        );
    }

    #[test]
    fn container_y_index_matches_linear_enclosing_and_tie_breaks() {
        let page_w = 612.0f32;
        let page_h = 792.0f32;
        let obstacles = vec![
            // 0: Full-page background (>= 94% w AND >= 94% h) -> excluded
            PageObstacle::new(
                ObstacleKind::ShadedCard,
                PdfRect {
                    left: 0.0,
                    top: 0.0,
                    right: 600.0,
                    bottom: 780.0,
                },
                true,
            ),
            // 1: Non-container rule -> excluded
            PageObstacle::new(
                ObstacleKind::HorizontalRule,
                PdfRect {
                    left: 40.0,
                    top: 90.0,
                    right: 300.0,
                    bottom: 91.0,
                },
                false,
            ),
            // 2: Outer ShadedCard
            PageObstacle::new(
                ObstacleKind::ShadedCard,
                PdfRect {
                    left: 40.0,
                    top: 80.0,
                    right: 320.0,
                    bottom: 240.0,
                },
                true,
            ),
            // 3: Inner StrokeBox (equal area to TableCell at index 4)
            PageObstacle::new(
                ObstacleKind::StrokeBox,
                PdfRect {
                    left: 60.0,
                    top: 100.0,
                    right: 200.0,
                    bottom: 160.0,
                },
                true,
            ),
            // 4: Inner TableCell (same area as StrokeBox at index 3 -> must win tie-break)
            PageObstacle::new(
                ObstacleKind::TableCell,
                PdfRect {
                    left: 60.0,
                    top: 100.0,
                    right: 200.0,
                    bottom: 160.0,
                },
                true,
            ),
            // 5: Separate lower TableCell
            PageObstacle::new(
                ObstacleKind::TableCell,
                PdfRect {
                    left: 60.0,
                    top: 300.0,
                    right: 220.0,
                    bottom: 340.0,
                },
                true,
            ),
            // 6: Equal-area StrokeBox AFTER TableCell at index 5 -> index 5 must still win
            PageObstacle::new(
                ObstacleKind::StrokeBox,
                PdfRect {
                    left: 60.0,
                    top: 300.0,
                    right: 220.0,
                    bottom: 340.0,
                },
                true,
            ),
        ];

        let container_index = YIntervalIndex::from_items(
            obstacles
                .iter()
                .enumerate()
                .filter_map(|(idx, obs)| {
                    is_enclosing_container_candidate(obs, page_w, page_h)
                        .then_some((idx, obs.bounds_pt))
                })
                .collect(),
        );

        let queries = [
            // Strictly inside nested containers 2, 3, 4
            PdfRect {
                left: 70.0,
                top: 110.0,
                right: 180.0,
                bottom: 122.0,
            },
            // Exact 3.0pt slack boundary on all sides of 3 & 4
            PdfRect {
                left: 57.0,
                top: 97.0,
                right: 203.0,
                bottom: 163.0,
            },
            // Exceeds 3.0pt slack on top for 3 & 4, still inside outer 2
            PdfRect {
                left: 70.0,
                top: 96.5,
                right: 180.0,
                bottom: 122.0,
            },
            // Inside lower pair 5 & 6
            PdfRect {
                left: 70.0,
                top: 310.0,
                right: 200.0,
                bottom: 325.0,
            },
            // Outside all containers
            PdfRect {
                left: 400.0,
                top: 500.0,
                right: 520.0,
                bottom: 512.0,
            },
        ];

        let pick_best = |enc: &[usize]| -> Option<usize> {
            let mut best: Option<(usize, f32)> = None;
            for &o_idx in enc {
                let obs = &obstacles[o_idx];
                let area = obs.bounds_pt.width() * obs.bounds_pt.height();
                let is_better = match best {
                    None => true,
                    Some((prev_i, prev_area)) => {
                        area < prev_area - 1e-2
                            || ((area - prev_area).abs() <= 1e-2
                                && obs.kind == ObstacleKind::TableCell
                                && obstacles[prev_i].kind != ObstacleKind::TableCell)
                    }
                };
                if is_better {
                    best = Some((o_idx, area));
                }
            }
            best.map(|(i, _)| i)
        };

        let mut scratch = Vec::new();
        for (q_idx, &rect) in queries.iter().enumerate() {
            let expected = enclosing_obstacle_indices(rect, &obstacles, page_w, page_h);
            container_index.collect_enclosing_containers(
                rect,
                CONTAINER_CONTAINMENT_SLACK_PT,
                &mut scratch,
            );
            assert_eq!(
                scratch, expected,
                "Query {q_idx}: YIntervalIndex enclosing set mismatch for {rect:?}"
            );
            assert_eq!(
                pick_best(&scratch),
                pick_best(&expected),
                "Query {q_idx}: tightest container tie-break mismatch for {rect:?}"
            );
        }

        // Explicitly confirm TableCell wins equal-area tie-break in both index orders.
        container_index.collect_enclosing_containers(
            queries[0],
            CONTAINER_CONTAINMENT_SLACK_PT,
            &mut scratch,
        );
        assert_eq!(scratch, vec![2, 3, 4]);
        assert_eq!(pick_best(&scratch), Some(4));

        container_index.collect_enclosing_containers(
            queries[3],
            CONTAINER_CONTAINMENT_SLACK_PT,
            &mut scratch,
        );
        assert_eq!(scratch, vec![5, 6]);
        assert_eq!(pick_best(&scratch), Some(5));
    }

    #[test]
    fn indexed_column_buckets_match_linear_first_match_order() {
        // Test exact 6.0pt boundary tolerance across X-bin boundaries, vertical overlap,
        // enclosing container equality, and lowest-index first-match selection.
        let inputs: Vec<(Vec<usize>, Option<usize>, PdfRect)> = vec![
            // Bucket 0: left=5.9 (bin 0), right=200.0, y=10..50, enc=[1]
            (
                vec![1],
                Some(1),
                PdfRect {
                    left: 5.9,
                    top: 10.0,
                    right: 200.0,
                    bottom: 50.0,
                },
            ),
            // Bucket 1: left=12.1 (bin 2), right=200.0, y=10..50, enc=[1] (6.2pt from bucket 0 -> new bucket)
            (
                vec![1],
                Some(1),
                PdfRect {
                    left: 12.1,
                    top: 10.0,
                    right: 200.0,
                    bottom: 50.0,
                },
            ),
            // Matches BOTH bucket 0 (|5.9-9.0|=3.1 <= 6.0) and bucket 1 (|12.1-9.0|=3.1 <= 6.0)
            // -> MUST pick bucket 0 (lowest index first-match order), even though 9.0 is in bin 1.
            (
                vec![1],
                Some(1),
                PdfRect {
                    left: 9.0,
                    top: 40.0,
                    right: 205.5,
                    bottom: 80.0,
                },
            ),
            // Exact 6.0pt boundary from bucket 0 (left=11.9, |11.9-5.9|=6.0, right=206.0) -> matches bucket 0
            (
                vec![1],
                Some(1),
                PdfRect {
                    left: 11.9,
                    top: 80.0,
                    right: 206.0,
                    bottom: 100.0,
                },
            ),
            // Different enclosing set enc=[1, 2] at same coordinates -> new bucket
            (
                vec![1, 2],
                Some(2),
                PdfRect {
                    left: 5.9,
                    top: 10.0,
                    right: 200.0,
                    bottom: 50.0,
                },
            ),
            // Same enc=[1], same X, disjoint Y (top=200 > bottom=100) -> new bucket
            (
                vec![1],
                Some(1),
                PdfRect {
                    left: 5.9,
                    top: 200.0,
                    right: 200.0,
                    bottom: 240.0,
                },
            ),
            // Exceeds right tolerance by 0.1pt (|200.0 - 206.1| = 6.1 > 6.0) -> new bucket
            (
                vec![1],
                Some(1),
                PdfRect {
                    left: 6.0,
                    top: 20.0,
                    right: 206.1,
                    bottom: 40.0,
                },
            ),
            // Negative left coordinate near bin boundary
            (
                vec![],
                None,
                PdfRect {
                    left: -5.5,
                    top: 10.0,
                    right: 100.0,
                    bottom: 30.0,
                },
            ),
            (
                vec![],
                None,
                PdfRect {
                    left: 0.4,
                    top: 25.0,
                    right: 105.0,
                    bottom: 45.0,
                },
            ),
        ];

        // Linear reference implementation
        type RefBucket = (Vec<usize>, Option<usize>, PdfRect, Vec<usize>);
        let mut ref_buckets: Vec<RefBucket> = Vec::new();
        for (idx, (enc_set, c_idx, col_rect)) in inputs.iter().enumerate() {
            if let Some(bucket) = ref_buckets.iter_mut().find(|(b_enc, _, br, _)| {
                b_enc == enc_set
                    && (br.left - col_rect.left).abs() <= 6.0
                    && (br.right - col_rect.right).abs() <= 6.0
                    && br.top <= col_rect.bottom
                    && col_rect.top <= br.bottom
            }) {
                bucket.2.top = bucket.2.top.min(col_rect.top);
                bucket.2.bottom = bucket.2.bottom.max(col_rect.bottom);
                bucket.3.push(idx);
            } else {
                ref_buckets.push((enc_set.clone(), *c_idx, *col_rect, vec![idx]));
            }
        }

        // Indexed implementation using arena + X-bin HashMap
        let mut arena: Vec<usize> = Vec::new();
        let mut ranges: Vec<std::ops::Range<usize>> = Vec::with_capacity(inputs.len());
        for (enc_set, _, _) in &inputs {
            let start = arena.len();
            arena.extend_from_slice(enc_set);
            ranges.push(start..arena.len());
        }
        let mut indexed_buckets: Vec<ColumnBucket> = Vec::new();
        {
            let mut bucket_index: HashMap<(&[usize], i32), Vec<usize>> = HashMap::new();
            for (idx, (_, c_idx, col_rect)) in inputs.iter().enumerate() {
                let enc_range = ranges[idx].clone();
                let enc_set = &arena[enc_range.clone()];
                assign_line_to_column_bucket(
                    idx,
                    enc_range,
                    enc_set,
                    *c_idx,
                    *col_rect,
                    &mut indexed_buckets,
                    &mut bucket_index,
                );
            }
        }

        assert_eq!(indexed_buckets.len(), ref_buckets.len());
        for (actual, expected) in indexed_buckets.iter().zip(ref_buckets.iter()) {
            assert_eq!(&arena[actual.enc_range.clone()], expected.0.as_slice());
            assert_eq!(actual.container_idx, expected.1);
            assert_eq!(actual.col_rect, expected.2);
            assert_eq!(actual.indices, expected.3);
        }
    }

    #[test]
    fn indexed_single_line_runway_matches_linear_reference() {
        let page_w = 612.0f32;
        let cell_rect = PdfRect {
            left: 50.0,
            top: 100.0,
            right: 300.0,
            bottom: 130.0,
        };
        let obstacles = vec![
            // 0: Enclosing TableCell
            PageObstacle::new(ObstacleKind::TableCell, cell_rect, true),
            // 1: Right perimeter VerticalRule of TableCell 0 -> MUST be exempted by is_perimeter_rule_of_enclosing_table_cell
            PageObstacle::new(
                ObstacleKind::VerticalRule,
                PdfRect {
                    left: 299.5,
                    top: 100.0,
                    right: 300.5,
                    bottom: 130.0,
                },
                false,
            ),
            // 2: Obstacle strictly below band beyond 2.0pt buffer (top = 124.0, 124.0 - 2.0 = 122.0 not < 122.0)
            PageObstacle::new(
                ObstacleKind::StrokeBox,
                PdfRect {
                    left: 180.0,
                    top: 124.0,
                    right: 240.0,
                    bottom: 140.0,
                },
                true,
            ),
            // 3: Obstacle overlapping band within 2.0pt buffer (top = 123.5, 123.5 - 2.0 = 121.5 < 122.0)
            PageObstacle::new(
                ObstacleKind::StrokeBox,
                PdfRect {
                    left: 250.0,
                    top: 123.5,
                    right: 280.0,
                    bottom: 140.0,
                },
                true,
            ),
            // 4: Obstacle strictly above band beyond 2.0pt buffer (bottom = 108.0, 108.0 + 2.0 = 110.0 not > 110.0)
            PageObstacle::new(
                ObstacleKind::StrokeBox,
                PdfRect {
                    left: 160.0,
                    top: 90.0,
                    right: 200.0,
                    bottom: 108.0,
                },
                true,
            ),
        ];

        let siblings = vec![
            // 0: self (must be skipped)
            (
                0usize,
                PdfRect {
                    left: 60.0,
                    top: 110.0,
                    right: 130.0,
                    bottom: 122.0,
                },
            ),
            // 1: sibling to the right overlapping within 2.0pt buffer
            (
                1usize,
                PdfRect {
                    left: 220.0,
                    top: 112.0,
                    right: 260.0,
                    bottom: 120.0,
                },
            ),
            // 2: sibling outside 2.0pt vertical buffer
            (
                2usize,
                PdfRect {
                    left: 150.0,
                    top: 124.0,
                    right: 190.0,
                    bottom: 134.0,
                },
            ),
        ];

        let linear_ref = |tf: &TextFrameNode, line_idx: usize, enc: &[usize]| -> f32 {
            let mut safe_right = page_w - 12.0;
            let band_top = tf.bounds_pt.top;
            let band_bottom = tf.bounds_pt.bottom;
            for &enc_idx in enc {
                if let Some(obs) = obstacles.get(enc_idx)
                    && matches!(
                        obs.kind,
                        ObstacleKind::TableCell
                            | ObstacleKind::ShadedCard
                            | ObstacleKind::StrokeBox
                    )
                {
                    safe_right =
                        safe_right.min(obs.bounds_pt.right - HORIZONTAL_RUNWAY_CLEARANCE_PT);
                }
            }
            for (o_idx, obs) in obstacles.iter().enumerate() {
                if enc.contains(&o_idx)
                    || is_perimeter_rule_of_enclosing_table_cell(obs, enc, &obstacles)
                {
                    continue;
                }
                let r = obs.bounds_pt;
                if r.top - 2.0 < band_bottom
                    && r.bottom + 2.0 > band_top
                    && r.left >= tf.bounds_pt.right - 2.0
                {
                    safe_right = safe_right.min(r.left - HORIZONTAL_RUNWAY_CLEARANCE_PT);
                }
            }
            for &(other_idx, other_rect) in &siblings {
                if other_idx == line_idx {
                    continue;
                }
                if other_rect.top - 2.0 < band_bottom
                    && other_rect.bottom + 2.0 > band_top
                    && other_rect.left >= tf.bounds_pt.right - 2.0
                {
                    safe_right = safe_right.min(other_rect.left - HORIZONTAL_RUNWAY_CLEARANCE_PT);
                }
            }
            safe_right
        };

        let obstacle_y_index = YIntervalIndex::from_items(
            obstacles
                .iter()
                .enumerate()
                .map(|(i, o)| (i, o.bounds_pt))
                .collect(),
        );
        let sibling_y_index = YIntervalIndex::from_items(siblings.clone());

        let tf = make_frame("tf0", siblings[0].1, "Label", "Label", 0.0);
        // Case A: enclosed by TableCell 0, blocked by sibling 1 at x=220 -> 218.0
        let actual_a = compute_single_line_horizontal_runway(
            &tf,
            0,
            &[0],
            &obstacles,
            &obstacle_y_index,
            &sibling_y_index,
            page_w,
        );
        let expected_a = linear_ref(&tf, 0, &[0]);
        assert_eq!(actual_a.to_bits(), expected_a.to_bits());
        assert!((actual_a - 218.0).abs() < 1e-4);

        // Case B: no sibling to right (empty sibling index), blocked by obstacle 3 at x=250 -> 248.0
        let empty_sib = YIntervalIndex::from_items(Vec::new());
        let actual_b = compute_single_line_horizontal_runway(
            &tf,
            0,
            &[0],
            &obstacles,
            &obstacle_y_index,
            &empty_sib,
            page_w,
        );
        assert!((actual_b - 248.0).abs() < 1e-4);

        // Case C: only TableCell 0 + perimeter rule 1 -> perimeter rule exempted, stops at cell right - 2 = 298.0
        let perim_only_obs = vec![obstacles[0].clone(), obstacles[1].clone()];
        let perim_y_index = YIntervalIndex::from_items(
            perim_only_obs
                .iter()
                .enumerate()
                .map(|(i, o)| (i, o.bounds_pt))
                .collect(),
        );
        let actual_c = compute_single_line_horizontal_runway(
            &tf,
            0,
            &[0],
            &perim_only_obs,
            &perim_y_index,
            &empty_sib,
            page_w,
        );
        assert!((actual_c - 298.0).abs() < 1e-4);
    }

    /// Builds raw `HorizontalRule` and `VerticalRule` obstacles forming a `rules_per_axis x rules_per_axis` grid.
    fn build_ruled_table_obstacles(rules_per_axis: usize) -> (Vec<PageObstacle>, f32, f32) {
        let x_step = 20.0f32;
        let y_step = 16.0f32;
        let x0 = 24.0f32;
        let y0 = 24.0f32;
        let x1 = x0 + (rules_per_axis - 1) as f32 * x_step;
        let y1 = y0 + (rules_per_axis - 1) as f32 * y_step;
        let page_w = x1 + 48.0;
        let page_h = y1 + 48.0;

        let mut raw = Vec::with_capacity(rules_per_axis * 2);
        for i in 0..rules_per_axis {
            let y = y0 + i as f32 * y_step;
            raw.push(PageObstacle::new(
                ObstacleKind::HorizontalRule,
                PdfRect {
                    left: x0,
                    top: y - 0.5,
                    right: x1,
                    bottom: y + 0.5,
                },
                false,
            ));
        }
        for j in 0..rules_per_axis {
            let x = x0 + j as f32 * x_step;
            raw.push(PageObstacle::new(
                ObstacleKind::VerticalRule,
                PdfRect {
                    left: x - 0.5,
                    top: y0,
                    right: x + 0.5,
                    bottom: y1,
                },
                false,
            ));
        }
        (raw, page_w, page_h)
    }

    /// Brute-force reference implementation of `finalize_page_obstacles` TableCell synthesis
    /// using direct rule scanning for edge coverage plus closed rectangular face extraction.
    fn reference_table_cells(raw: &[PageObstacle]) -> Vec<PdfRect> {
        let h_rules: Vec<PdfRect> = raw
            .iter()
            .filter(|o| o.kind == ObstacleKind::HorizontalRule)
            .map(|o| o.bounds_pt)
            .collect();
        let v_rules: Vec<PdfRect> = raw
            .iter()
            .filter(|o| o.kind == ObstacleKind::VerticalRule)
            .map(|o| o.bounds_pt)
            .collect();
        if h_rules.len() < 2 || v_rules.len() < 2 {
            return Vec::new();
        }
        let mut ys: Vec<f32> = h_rules.iter().map(|r| (r.top + r.bottom) * 0.5).collect();
        let mut xs: Vec<f32> = v_rules.iter().map(|r| (r.left + r.right) * 0.5).collect();
        ys.sort_by(|a, b| a.total_cmp(b));
        xs.sort_by(|a, b| a.total_cmp(b));
        ys.dedup_by(|a, b| (*a - *b).abs() < 3.0);
        xs.dedup_by(|a, b| (*a - *b).abs() < 3.0);
        let mut out = Vec::new();
        if ys.len() >= 2 && xs.len() >= 2 {
            let num_rows = ys.len() - 1;
            let num_cols = xs.len() - 1;
            let has_h = |r: usize, c: usize| {
                let y = ys[r];
                let x0 = xs[c];
                let x1 = xs[c + 1];
                h_rules.iter().any(|rule| {
                    (rule.center_y() - y).abs() <= 4.0
                        && rule.left <= x0 + 6.0
                        && rule.right >= x1 - 6.0
                })
            };
            let has_v = |c: usize, r: usize| {
                let x = xs[c];
                let y0 = ys[r];
                let y1 = ys[r + 1];
                v_rules.iter().any(|rule| {
                    (rule.center_x() - x).abs() <= 4.0
                        && rule.top <= y0 + 6.0
                        && rule.bottom >= y1 - 6.0
                })
            };
            let mut visited = vec![false; num_rows * num_cols];
            let mut stack = Vec::new();
            for start_r in 0..num_rows {
                for start_c in 0..num_cols {
                    if visited[start_r * num_cols + start_c] {
                        continue;
                    }
                    visited[start_r * num_cols + start_c] = true;
                    stack.clear();
                    stack.push((start_r, start_c));
                    let (mut min_r, mut max_r) = (start_r, start_r);
                    let (mut min_c, mut max_c) = (start_c, start_c);
                    let mut count = 0usize;
                    let mut closed = true;
                    while let Some((r, c)) = stack.pop() {
                        count += 1;
                        min_r = min_r.min(r);
                        max_r = max_r.max(r);
                        min_c = min_c.min(c);
                        max_c = max_c.max(c);
                        if !has_h(r, c) {
                            if r == 0 {
                                closed = false;
                            } else if !visited[(r - 1) * num_cols + c] {
                                visited[(r - 1) * num_cols + c] = true;
                                stack.push((r - 1, c));
                            }
                        }
                        if !has_h(r + 1, c) {
                            if r + 1 == num_rows {
                                closed = false;
                            } else if !visited[(r + 1) * num_cols + c] {
                                visited[(r + 1) * num_cols + c] = true;
                                stack.push((r + 1, c));
                            }
                        }
                        if !has_v(c, r) {
                            if c == 0 {
                                closed = false;
                            } else if !visited[r * num_cols + (c - 1)] {
                                visited[r * num_cols + (c - 1)] = true;
                                stack.push((r, c - 1));
                            }
                        }
                        if !has_v(c + 1, r) {
                            if c + 1 == num_cols {
                                closed = false;
                            } else if !visited[r * num_cols + (c + 1)] {
                                visited[r * num_cols + (c + 1)] = true;
                                stack.push((r, c + 1));
                            }
                        }
                    }
                    if closed && count == (max_r - min_r + 1) * (max_c - min_c + 1) {
                        let x0 = xs[min_c];
                        let x1 = xs[max_c + 1];
                        let y0 = ys[min_r];
                        let y1 = ys[max_r + 1];
                        if (x1 - x0) >= 14.0 && (y1 - y0) >= 10.0 {
                            out.push(PdfRect {
                                left: x0,
                                top: y0,
                                right: x1,
                                bottom: y1,
                            });
                        }
                    }
                }
            }
        }
        out
    }

    fn measure_table_once_ms(raw: &[PageObstacle], page_w: f32, page_h: f32) -> (f64, usize) {
        let cloned = raw.to_vec();
        let t0 = std::time::Instant::now();
        let (obs, _) = finalize_page_obstacles_owned(&[], cloned, page_w, page_h);
        let elapsed_ms = t0.elapsed().as_secs_f64() * 1000.0;
        let cells = obs
            .iter()
            .filter(|o| o.kind == ObstacleKind::TableCell)
            .count();
        (elapsed_ms, cells)
    }

    #[test]
    fn finalize_page_obstacles_owned_matches_reference_on_tolerance_edge_cases() {
        let h_rule = |left: f32, right: f32, cy: f32| {
            PageObstacle::new(
                ObstacleKind::HorizontalRule,
                PdfRect {
                    left,
                    top: cy - 0.5,
                    right,
                    bottom: cy + 0.5,
                },
                false,
            )
        };
        let v_rule = |cx: f32, top: f32, bottom: f32| {
            PageObstacle::new(
                ObstacleKind::VerticalRule,
                PdfRect {
                    left: cx - 0.5,
                    top,
                    right: cx + 0.5,
                    bottom,
                },
                false,
            )
        };

        let raw = vec![
            h_rule(10.0, 200.0, 20.0),
            h_rule(10.0, 200.0, 22.5),
            h_rule(10.0, 200.0, 29.5), // height 9.5 < 10.0 -> skipped
            h_rule(16.0, 194.0, 50.0), // exact 6.0pt slack on both ends for [10..200]
            h_rule(16.2, 194.0, 80.0), // fails 6.0pt slack at x=10.0, covers [50..200]
            h_rule(50.0, 140.0, 83.8), // within 4.0pt of y=80.0
            h_rule(10.0, 200.0, 110.0),
            v_rule(10.0, 20.0, 110.0),
            v_rule(12.0, 20.0, 110.0),
            v_rule(23.5, 20.0, 110.0), // width 13.5 < 14.0 -> skipped
            v_rule(50.0, 26.0, 104.0), // exact 6.0pt vertical slack
            v_rule(140.0, 20.0, 80.0), // only covers upper rows
            v_rule(200.0, 20.0, 110.0),
        ];

        let expected = reference_table_cells(&raw);
        let (actual_obs, _) = finalize_page_obstacles_owned(&[], raw, 300.0, 200.0);
        let actual: Vec<PdfRect> = actual_obs
            .into_iter()
            .filter(|o| o.kind == ObstacleKind::TableCell)
            .map(|o| o.bounds_pt)
            .collect();

        assert_eq!(
            actual, expected,
            "TableCell synthesis must match brute-force reference exactly"
        );
        assert!(
            !actual.is_empty(),
            "Expected non-empty TableCells in edge-case grid"
        );
    }

    #[test]
    fn scaling_ruled_table() {
        let (raw_50, w_50, h_50) = build_ruled_table_obstacles(50);
        let (raw_100, w_100, h_100) = build_ruled_table_obstacles(100);

        let (_, cells_50) = measure_table_once_ms(&raw_50, w_50, h_50);
        let (_, cells_100) = measure_table_once_ms(&raw_100, w_100, h_100);
        assert_eq!(cells_50, 49 * 49);
        assert_eq!(cells_100, 99 * 99);

        const RUNS: usize = 9;
        let mut t_t50 = f64::INFINITY;
        let mut t_t100 = f64::INFINITY;
        for _ in 0..RUNS {
            let (ms_50, c_50) = measure_table_once_ms(&raw_50, w_50, h_50);
            let (ms_100, c_100) = measure_table_once_ms(&raw_100, w_100, h_100);
            assert_eq!(c_50, 49 * 49);
            assert_eq!(c_100, 99 * 99);
            t_t50 = t_t50.min(ms_50);
            t_t100 = t_t100.min(ms_100);
        }

        let ratio_tbl = t_t100 / t_t50.max(0.05);
        assert!(
            ratio_tbl < 5.5,
            "Ruled-table doubling ratio regressed to cubic: 50x50={t_t50:.2}ms, 100x100={t_t100:.2}ms, ratio={ratio_tbl:.2}x"
        );
    }

    #[test]
    fn populate_text_frame_baselines_shares_original_and_style_base_arcs() {
        let mut tf = make_frame(
            "t0",
            PdfRect {
                left: 72.0,
                top: 100.0,
                right: 200.0,
                bottom: 112.0,
            },
            "Shared baseline text",
            "",
            0.0,
        );
        tf.runs.push(StyledTextRun {
            start_char: 0,
            end_char: 20,
            font_key: Arc::from("F1"),
            font_size_pt: 12.0,
            char_spacing_pt: 0.0,
            color_argb: 0xFF000000,
            is_bold: false,
            is_italic: false,
            is_underline: false,
            is_strikethrough: false,
            highlight_color_argb: None,
            graphics: None,
        });
        populate_text_frame_baselines(&mut tf);
        assert!(Arc::ptr_eq(&tf.original_text, &tf.style_base_text));
        assert!(Arc::ptr_eq(&tf.original_runs, &tf.style_base_runs));
        assert_eq!(*tf.original_text, "Shared baseline text");
        assert_eq!(tf.original_runs.len(), 1);

        let mut empty_tf = make_frame(
            "t1",
            PdfRect {
                left: 72.0,
                top: 120.0,
                right: 80.0,
                bottom: 132.0,
            },
            "",
            "",
            0.0,
        );
        populate_text_frame_baselines(&mut empty_tf);
        assert!(Arc::ptr_eq(
            &empty_tf.original_text,
            &empty_tf.style_base_text
        ));
        assert!(Arc::ptr_eq(
            &empty_tf.original_runs,
            &empty_tf.style_base_runs
        ));
        assert!(Arc::ptr_eq(
            &empty_tf.original_text,
            &crate::scene::empty_arc_string()
        ));
        assert!(Arc::ptr_eq(
            &empty_tf.original_runs,
            &crate::scene::empty_arc_runs()
        ));
    }

    #[test]
    fn ruled_grid_extracts_merged_colspan_rowspan_2x2_and_rejects_open_or_l_shaped() {
        let h_rule = |left: f32, right: f32, cy: f32| {
            PageObstacle::new(
                ObstacleKind::HorizontalRule,
                PdfRect {
                    left,
                    top: cy - 0.5,
                    right,
                    bottom: cy + 0.5,
                },
                false,
            )
        };
        let v_rule = |cx: f32, top: f32, bottom: f32| {
            PageObstacle::new(
                ObstacleKind::VerticalRule,
                PdfRect {
                    left: cx - 0.5,
                    top,
                    right: cx + 0.5,
                    bottom,
                },
                false,
            )
        };

        // 4x3 grid: xs=[50, 150, 250, 350], ys=[50, 80, 110, 140, 170]
        // - Row 0: 2x1 colspan [50..250, 50..80] + 1x1 [250..350, 50..80]
        // - Rows 1..2: 1x2 rowspan [50..150, 80..140] + 2x2 merged block [150..350, 80..140]
        // - Row 3: three 1x1 cells
        let raw = vec![
            h_rule(50.0, 350.0, 50.0),
            h_rule(50.0, 350.0, 80.0),
            // No h_rule at y=110 -> merges rows 1 and 2 across all cols
            h_rule(50.0, 350.0, 140.0),
            h_rule(50.0, 350.0, 170.0),
            v_rule(50.0, 50.0, 170.0),
            // x=150 absent in row 0 (colspan 0..2), present in rows 1..4
            v_rule(150.0, 80.0, 170.0),
            // x=250 present in row 0 and row 3, absent in rows 1..2 (2x2 block)
            v_rule(250.0, 50.0, 80.0),
            v_rule(250.0, 140.0, 170.0),
            v_rule(350.0, 50.0, 170.0),
        ];
        let (obs, _) = finalize_page_obstacles_owned(&[], raw, 500.0, 400.0);
        let cells: Vec<PdfRect> = obs
            .into_iter()
            .filter(|o| o.kind == ObstacleKind::TableCell)
            .map(|o| o.bounds_pt)
            .collect();
        let has_cell = |l: f32, t: f32, r: f32, b: f32| {
            cells.iter().any(|c| {
                (c.left - l).abs() < 1.0
                    && (c.top - t).abs() < 1.0
                    && (c.right - r).abs() < 1.0
                    && (c.bottom - b).abs() < 1.0
            })
        };
        assert_eq!(cells.len(), 7, "expected 7 disjoint cells, got {cells:?}");
        assert!(has_cell(50.0, 50.0, 250.0, 80.0), "missing 2x1 colspan");
        assert!(has_cell(250.0, 50.0, 350.0, 80.0), "missing top-right 1x1");
        assert!(has_cell(50.0, 80.0, 150.0, 140.0), "missing 1x2 rowspan");
        assert!(
            has_cell(150.0, 80.0, 350.0, 140.0),
            "missing 2x2 merged block"
        );
        assert!(
            has_cell(50.0, 140.0, 150.0, 170.0),
            "missing bottom-left 1x1"
        );
        assert!(
            has_cell(150.0, 140.0, 250.0, 170.0),
            "missing bottom-mid 1x1"
        );
        assert!(
            has_cell(250.0, 140.0, 350.0, 170.0),
            "missing bottom-right 1x1"
        );

        // Open-sided region (missing bottom border) must be rejected.
        let open_raw = vec![
            h_rule(50.0, 250.0, 50.0),
            h_rule(50.0, 150.0, 100.0), // right half open at bottom
            v_rule(50.0, 50.0, 100.0),
            v_rule(150.0, 50.0, 100.0),
            v_rule(250.0, 50.0, 100.0),
        ];
        let (open_obs, _) = finalize_page_obstacles_owned(&[], open_raw, 400.0, 300.0);
        let open_cells: Vec<PdfRect> = open_obs
            .into_iter()
            .filter(|o| o.kind == ObstacleKind::TableCell)
            .map(|o| o.bounds_pt)
            .collect();
        assert_eq!(
            open_cells.len(),
            1,
            "open-sided half must not emit TableCell"
        );
        assert!((open_cells[0].right - 150.0).abs() < 1.0);

        // L-shaped region (3 of 4 quadrants connected, 1 closed 1x1 in bottom-right) must reject the L.
        let l_raw = vec![
            h_rule(50.0, 250.0, 50.0),
            h_rule(150.0, 250.0, 100.0), // separates top-right from bottom-right only
            h_rule(50.0, 250.0, 150.0),
            v_rule(50.0, 50.0, 150.0),
            v_rule(150.0, 100.0, 150.0), // separates bottom-left from bottom-right only
            v_rule(250.0, 50.0, 150.0),
        ];
        let (l_obs, _) = finalize_page_obstacles_owned(&[], l_raw, 400.0, 300.0);
        let l_cells: Vec<PdfRect> = l_obs
            .into_iter()
            .filter(|o| o.kind == ObstacleKind::TableCell)
            .map(|o| o.bounds_pt)
            .collect();
        assert_eq!(
            l_cells.len(),
            1,
            "L-shaped 3-cell face must be rejected; only closed 1x1 bottom-right survives, got {l_cells:?}"
        );
        assert!((l_cells[0].left - 150.0).abs() < 1.0 && (l_cells[0].top - 100.0).abs() < 1.0);
    }

    #[test]
    fn boundary_overlap_floors_preserve_12pt_horizontal_and_8pt_vertical_thresholds() {
        // Two stacked vertical strips with shared width 40pt (x: 10..50), seam at y = 50.
        let upper = PdfRect {
            left: 10.0,
            top: 20.0,
            right: 50.0,
            bottom: 50.0,
        };
        let lower = PdfRect {
            left: 10.0,
            top: 50.0,
            right: 50.0,
            bottom: 80.0,
        };
        // A 10pt horizontal boundary segment sits between 8pt and 12pt:
        // min_span = 10, (min_span * 0.5).max(12.0).min(40.0) = 12.0 > 10.0 -> must NOT block.
        assert!(!has_boundary_between(
            upper,
            lower,
            &[(50.0, 20.0, 30.0)],
            StripAxis::Vertical
        ));
        // A 12pt horizontal boundary segment meets the 12.0pt floor -> MUST block.
        assert!(has_boundary_between(
            upper,
            lower,
            &[(50.0, 20.0, 32.0)],
            StripAxis::Vertical
        ));

        // Two adjacent horizontal strips with shared height 40pt (y: 10..50), seam at x = 50.
        let left_r = PdfRect {
            left: 20.0,
            top: 10.0,
            right: 50.0,
            bottom: 50.0,
        };
        let right_r = PdfRect {
            left: 50.0,
            top: 10.0,
            right: 80.0,
            bottom: 50.0,
        };
        // A 7pt vertical boundary segment is below the 8.0pt floor -> must NOT block.
        assert!(!has_boundary_between(
            left_r,
            right_r,
            &[(50.0, 20.0, 27.0)],
            StripAxis::Horizontal
        ));
        // An 8pt (and 10pt) vertical boundary segment meets the 8.0pt floor -> MUST block.
        assert!(has_boundary_between(
            left_r,
            right_r,
            &[(50.0, 20.0, 28.0)],
            StripAxis::Horizontal
        ));
        assert!(has_boundary_between(
            left_r,
            right_r,
            &[(50.0, 20.0, 30.0)],
            StripAxis::Horizontal
        ));
    }

    #[test]
    fn directional_horizontal_obstruction_reports_side_and_preserves_right_caret_trim() {
        let edited_rect = PdfRect {
            left: 150.0,
            top: 100.0,
            right: 250.0,
            bottom: 120.0,
        };
        let left_blocker = PdfRect {
            left: 80.0,
            top: 100.0,
            right: 135.0,
            bottom: 120.0,
        };
        let right_blocker = PdfRect {
            left: 265.0,
            top: 100.0,
            right: 330.0,
            bottom: 120.0,
        };
        let scene = make_scene(
            vec![
                make_frame("left_sib", left_blocker, "Left", "Left", 0.0),
                make_frame("edited", edited_rect, "Center", "Center", 0.0),
                make_frame("right_sib", right_blocker, "Right", "Right", 0.0),
            ],
            Vec::new(),
        );

        // Rightward growth colliding with right_sib reports "to the right".
        let right_blocked = apply_collision_gated_paragraph_flow_checked(
            &scene,
            "edited",
            PdfRect {
                left: 150.0,
                top: 100.0,
                right: 270.0,
                bottom: 120.0,
            },
        );
        let right_reason = right_blocked
            .obstructed_reason
            .expect("expected rightward obstruction");
        assert!(
            right_reason.contains("to the right"),
            "unexpected rightward reason: {right_reason}"
        );

        // Rightward caret-stop overhang trim (-1.1pt): right=265.0 trims to 263.9 < 265.0 - 1.0 (264.0)
        // so non-overlapping glyphs right up to the sibling clearance edge are not falsely rejected.
        let right_trim_clear = apply_collision_gated_paragraph_flow_checked(
            &scene,
            "edited",
            PdfRect {
                left: 150.0,
                top: 100.0,
                right: 265.0,
                bottom: 120.0,
            },
        );
        assert!(
            right_trim_clear.obstructed_reason.is_none(),
            "expected -1.1pt rightward caret-stop trim to remain unobstructed, got {:?}",
            right_trim_clear.obstructed_reason
        );

        // Leftward growth colliding with left_sib reports "to the left".
        let left_blocked = apply_collision_gated_paragraph_flow_checked(
            &scene,
            "edited",
            PdfRect {
                left: 130.0,
                top: 100.0,
                right: 250.0,
                bottom: 120.0,
            },
        );
        let left_reason = left_blocked
            .obstructed_reason
            .expect("expected leftward obstruction");
        assert!(
            left_reason.contains("to the left"),
            "unexpected leftward reason: {left_reason}"
        );
    }
}
