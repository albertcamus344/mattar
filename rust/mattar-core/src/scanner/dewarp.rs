use crate::scanner::warp::BicubicSrc;
use crate::scanner::{DewarpStats, RgbaInput};

pub const GRID_N: usize = 32;
const FLAT_CURVATURE_THRESHOLD: f32 = 0.012; // 1.2% of page height
const SPINE_SHADOW_LIFT_THRESHOLD: f32 = 0.35; // ~13.3 luma asymmetry across outer 10% margins
pub(crate) const NEURAL_FLAT_BYPASS_THRESHOLD: f32 = 0.010; // 1.0% of page dimensions

/// Smooth `(GRID_N + 1) x (GRID_N + 1)` 2D displacement grid in normalized page coordinates.
#[derive(Debug, Clone)]
pub struct DewarpGrid {
    pub dx: Vec<f32>,
    pub dy: Vec<f32>,
}

/// Row-hoisted bilinear lookup state for a single output scanline `v in [0, 1]` on a `DewarpGrid`.
/// Pre-interpolates the 33-entry vertical row once per scanline so inner pixel loops only perform
/// 1D horizontal interpolation.
#[derive(Clone, Copy)]
pub(crate) struct DewarpGridRow {
    pub(crate) dx: [f32; GRID_N + 1],
    pub(crate) dy: [f32; GRID_N + 1],
}

impl DewarpGrid {
    /// Pre-interpolates the vertical grid row for normalized row `v in [0, 1]`.
    #[inline]
    pub(crate) fn row_for_v(&self, v: f32) -> DewarpGridRow {
        let grid_stride = GRID_N + 1;
        let gy = v * GRID_N as f32;
        let j0 = (gy as usize).min(GRID_N - 1);
        let j1 = j0 + 1;
        let wy = gy - j0 as f32;
        let row0 = j0 * grid_stride;
        let row1 = j1 * grid_stride;
        let dx_row0 = &self.dx[row0..row0 + grid_stride];
        let dx_row1 = &self.dx[row1..row1 + grid_stride];
        let dy_row0 = &self.dy[row0..row0 + grid_stride];
        let dy_row1 = &self.dy[row1..row1 + grid_stride];

        let mut dx = [0.0f32; GRID_N + 1];
        let mut dy = [0.0f32; GRID_N + 1];
        for i in 0..grid_stride {
            dx[i] = dx_row0[i] + (dx_row1[i] - dx_row0[i]) * wy;
            dy[i] = dy_row0[i] + (dy_row1[i] - dy_row0[i]) * wy;
        }
        DewarpGridRow { dx, dy }
    }
}

impl DewarpGridRow {
    /// Linearly interpolates normalized `(dx, dy)` displacement at normalized column `u in [0, 1]`.
    #[inline(always)]
    pub(crate) fn sample_u(&self, u: f32) -> (f32, f32) {
        let gx = u * GRID_N as f32;
        let i0 = (gx as usize).min(GRID_N - 1);
        let i1 = i0 + 1;
        let wx = gx - i0 as f32;

        let dx_norm = self.dx[i0] + (self.dx[i1] - self.dx[i0]) * wx;
        let dy_norm = self.dy[i0] + (self.dy[i1] - self.dy[i0]) * wx;

        (dx_norm, dy_norm)
    }
}

/// Active curvature axis for dewarping and spine-gutter illumination lift.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum CurvatureAxis {
    /// Horizontal text baselines / top-bottom borders curve vertically (`dy`);
    /// book spine runs along the left or right edge.
    Horizontal,
    /// Vertical text baselines / left-right borders curve horizontally (`dx`);
    /// book spine runs along the top or bottom edge.
    Vertical,
}

/// Output of preview-resolution curvature and spine-shading analysis.
#[derive(Debug, Clone)]
pub struct DewarpPlan {
    pub grid: Option<DewarpGrid>,
    pub spine_bias: f32,
    pub stats: DewarpStats,
    pub(crate) curvature_axis: CurvatureAxis,
}

/// Returns the downsampled preview dimensions used for baseline and boundary curvature estimation.
#[inline]
pub fn preview_dimensions(w: usize, h: usize) -> (usize, usize) {
    let scale = (w.max(h) as f32 / 360.0).max(1.0);
    let ww = ((w as f32 / scale).round() as usize).clamp(80, 360);
    let wh = ((h as f32 / scale).round() as usize).clamp(80, 480);
    (ww, wh)
}

/// Estimates page curvature from a downsampled luminance preview and spine bias,
/// returning `grid: None` when the page qualifies for automatic flat-page bypass.
pub fn estimate_dewarp_plan(
    luma: &[f32],
    ww: usize,
    wh: usize,
    spine_bias: f32,
    strength: f32,
) -> DewarpPlan {
    estimate_dewarp_plan_with(luma, ww, wh, || spine_bias, strength)
}

struct AxisCurvatureEvaluation {
    curves: Vec<TracedBaseline>,
    combined_curvature: f32,
    qualified: bool,
}

fn transpose_luma(luma: &[f32], ww: usize, wh: usize) -> Vec<f32> {
    let mut out = vec![0.0f32; ww * wh];
    for y in 0..wh {
        let srow = y * ww;
        for x in 0..ww {
            out[x * wh + y] = luma[srow + x];
        }
    }
    out
}

/// Estimates top-vs-bottom margin shading asymmetry on a preview luminance grid
/// (`+1` = top margin darker, `-1` = bottom margin darker).
fn estimate_vertical_spine_bias_from_luma(luma: &[f32], ww: usize, wh: usize) -> f32 {
    let band = (wh / 10).max(4).min(wh / 2);
    let x0 = ww / 8;
    let x1 = (ww * 7 / 8).max(x0 + 1).min(ww);
    let mut top_sum = 0.0f64;
    let mut bot_sum = 0.0f64;
    let mut count = 0u64;

    for dy in 0..band {
        let top_row = dy * ww;
        let bot_row = (wh - 1 - dy) * ww;
        for x in x0..x1 {
            top_sum += luma[top_row + x] as f64;
            bot_sum += luma[bot_row + x] as f64;
            count += 1;
        }
    }

    if count > 0 {
        let diff = (bot_sum - top_sum) as f32 / count as f32;
        (diff / 38.0).clamp(-1.0, 1.0)
    } else {
        0.0
    }
}

/// Evaluates curvature along the horizontal axis of `(luma, ww, wh)`, applying both
/// straight-border veto and page-wide multi-band corroboration when border curvature is absent.
fn evaluate_axis_curvature(luma: &[f32], ww: usize, wh: usize) -> AxisCurvatureEvaluation {
    let text_baselines = extract_text_baselines(luma, ww, wh);
    let boundary = extract_page_boundaries(luma, ww, wh);

    let mut all_curves = Vec::with_capacity(text_baselines.len() + boundary.curved.len());
    all_curves.extend_from_slice(&text_baselines);
    all_curves.extend_from_slice(&boundary.curved);

    let text_curv = median_sagitta(&text_baselines);
    let boundary_curv = median_sagitta(&boundary.curved);
    let combined_curvature = if text_baselines.len() >= 3 {
        text_curv.max(boundary_curv * 0.85)
    } else if !all_curves.is_empty() {
        median_sagitta(&all_curves).max(boundary_curv)
    } else {
        0.0f32
    };

    if combined_curvature < FLAT_CURVATURE_THRESHOLD || all_curves.is_empty() {
        return AxisCurvatureEvaluation {
            curves: all_curves,
            combined_curvature,
            qualified: false,
        };
    }

    // Straight physical page borders directly contradict curved interior strokes (e.g., charts or
    // logos drawn on a flat sheet). Veto dewarping along this axis when straight borders are
    // detected without any curved border corroboration.
    if boundary.straight_count > 0 && boundary.curved.is_empty() {
        return AxisCurvatureEvaluation {
            curves: all_curves,
            combined_curvature: 0.0,
            qualified: false,
        };
    }

    // If curved physical borders corroborate page curvature, qualify immediately.
    let border_corroborated = !boundary.curved.is_empty() && boundary_curv >= 0.009;
    let qualified = if border_corroborated {
        true
    } else {
        // Without border cues (e.g. tightly cropped page filling the frame), require page-wide
        // multi-band curvature consistency across interior text baselines.
        let curved_lines: Vec<&TracedBaseline> = text_baselines
            .iter()
            .filter(|b| b.sagitta >= FLAT_CURVATURE_THRESHOLD as f64)
            .collect();
        if curved_lines.len() < 3 {
            false
        } else {
            let mut v_min = 1.0f64;
            let mut v_max = 0.0f64;
            let mut bands = [false; 3];
            let mut pos_sign = 0usize;
            let mut neg_sign = 0usize;
            for b in &curved_lines {
                v_min = v_min.min(b.ref_v);
                v_max = v_max.max(b.ref_v);
                let band_idx = ((b.ref_v * 3.0) as usize).min(2);
                bands[band_idx] = true;
                if b.signed_sagitta >= 0.0 {
                    pos_sign += 1;
                } else {
                    neg_sign += 1;
                }
            }
            let active_bands = bands.iter().filter(|&&b| b).count();
            let curved_ratio = text_baselines.iter().filter(|b| b.sagitta >= 0.008).count() as f64
                / text_baselines.len().max(1) as f64;
            let dominant_sign_ratio =
                pos_sign.max(neg_sign) as f64 / curved_lines.len().max(1) as f64;

            (v_max - v_min) >= 0.35
                && active_bands >= 2
                && curved_ratio >= 0.65
                && dominant_sign_ratio >= 0.65
        }
    };

    AxisCurvatureEvaluation {
        curves: all_curves,
        combined_curvature,
        qualified,
    }
}

fn estimate_dewarp_plan_with(
    luma: &[f32],
    ww: usize,
    wh: usize,
    spine_bias_fn: impl FnOnce() -> f32,
    strength: f32,
) -> DewarpPlan {
    let s = strength.clamp(0.0, 1.0);
    if s <= 0.01 || ww < 16 || wh < 16 || luma.len() < ww * wh {
        return DewarpPlan {
            grid: None,
            spine_bias: 0.0,
            stats: DewarpStats::default(),
            curvature_axis: CurvatureAxis::Horizontal,
        };
    }

    let horiz = evaluate_axis_curvature(luma, ww, wh);

    // Evaluate vertical baselines and side boundaries when horizontal curvature is absent or weak.
    let vert = if !horiz.qualified || horiz.combined_curvature < 0.025 {
        let luma_t = transpose_luma(luma, ww, wh);
        Some(evaluate_axis_curvature(&luma_t, wh, ww))
    } else {
        None
    };

    let use_vertical = match &vert {
        Some(v) if v.qualified => {
            !horiz.qualified || v.combined_curvature > horiz.combined_curvature
        }
        _ => false,
    };

    if use_vertical {
        let v_eval = vert.expect("checked Some above");
        let spine_bias = estimate_vertical_spine_bias_from_luma(luma, ww, wh);
        let (grid_dx_t, grid_dy_t) = build_displacement_grid(&v_eval.curves, spine_bias, s as f64);

        // Map transposed 33x33 displacement grid back into page coordinates:
        // In transposed coordinates (u_t, v_t) = (v, u), dx_t displaces along page Y (dy)
        // and dy_t displaces along page X (dx).
        let dim = GRID_N + 1;
        let mut dx = vec![0.0f32; dim * dim];
        let mut dy = vec![0.0f32; dim * dim];
        for j in 0..dim {
            for i in 0..dim {
                let dst_idx = j * dim + i;
                let src_idx = i * dim + j;
                dx[dst_idx] = grid_dy_t[src_idx] as f32;
                dy[dst_idx] = grid_dx_t[src_idx] as f32;
            }
        }

        return DewarpPlan {
            grid: Some(DewarpGrid { dx, dy }),
            spine_bias,
            stats: DewarpStats {
                applied: true,
                curvature_score: v_eval.combined_curvature,
            },
            curvature_axis: CurvatureAxis::Vertical,
        };
    }

    if !horiz.qualified {
        let reported_curv = match &vert {
            Some(v) => horiz.combined_curvature.max(v.combined_curvature),
            None => horiz.combined_curvature,
        };
        return DewarpPlan {
            grid: None,
            spine_bias: 0.0,
            stats: DewarpStats {
                applied: false,
                curvature_score: reported_curv,
            },
            curvature_axis: CurvatureAxis::Horizontal,
        };
    }

    let spine_bias = spine_bias_fn();

    // Build 33x33 dual-cue displacement grid (dx, dy in normalized page coordinates).
    let (grid_dx_f64, grid_dy_f64) = build_displacement_grid(&horiz.curves, spine_bias, s as f64);
    let dx = grid_dx_f64.into_iter().map(|v| v as f32).collect();
    let dy = grid_dy_f64.into_iter().map(|v| v as f32).collect();

    DewarpPlan {
        grid: Some(DewarpGrid { dx, dy }),
        spine_bias,
        stats: DewarpStats {
            applied: true,
            curvature_score: horiz.combined_curvature,
        },
        curvature_axis: CurvatureAxis::Horizontal,
    }
}

/// Applies localized spine-gutter illumination lift in-place when a strong book-spine shadow is present.
pub fn apply_spine_gutter_lift(
    rgba: &mut [u8],
    w: usize,
    h: usize,
    spine_bias: f32,
    strength: f32,
) {
    if spine_bias.abs() <= SPINE_SHADOW_LIFT_THRESHOLD || w == 0 || h == 0 {
        return;
    }
    let Some(row_stride) = w.checked_mul(4) else {
        return;
    };
    let Some(total_bytes) = h.checked_mul(row_stride) else {
        return;
    };
    if rgba.len() < total_bytes {
        return;
    }
    let s = strength.clamp(0.0, 1.0);
    let gutter_w = ((w as f32) * 0.18).round() as usize;
    let from_left = spine_bias > 0.0;
    let lift_scale = (spine_bias.abs().min(1.0) * 0.24 * s).min(0.28);
    let max_d = gutter_w.min(w);
    if max_d == 0 {
        return;
    }
    let inv_gw = 1.0 / gutter_w.max(1) as f32;

    let mut boosts = Vec::with_capacity(max_d);
    if from_left {
        for d in 0..max_d {
            let t = 1.0 - (d as f32 * inv_gw);
            boosts.push(1.0 + t * t * lift_scale);
        }
    } else {
        for i in 0..max_d {
            let d = max_d - 1 - i;
            let t = 1.0 - (d as f32 * inv_gw);
            boosts.push(1.0 + t * t * lift_scale);
        }
    }

    let start_byte = if from_left { 0 } else { (w - max_d) * 4 };
    let end_byte = start_byte + max_d * 4;
    crate::scanner::for_each_row_chunk_mut(
        &mut rgba[..total_bytes],
        h,
        row_stride,
        64,
        |_, chunk| {
            for row_buf in chunk.chunks_exact_mut(row_stride) {
                let gutter = &mut row_buf[start_byte..end_byte];
                for (px, &boost) in gutter.as_chunks_mut::<4>().0.iter_mut().zip(boosts.iter()) {
                    px[0] = ((px[0] as f32) * boost + 0.5).clamp(0.0, 255.0) as u8;
                    px[1] = ((px[1] as f32) * boost + 0.5).clamp(0.0, 255.0) as u8;
                    px[2] = ((px[2] as f32) * boost + 0.5).clamp(0.0, 255.0) as u8;
                }
            }
        },
    );
}

/// Applies localized spine-gutter illumination lift along the active spine axis:
/// - `CurvatureAxis::Horizontal`: left/right 18% gutter (`+spine_bias` = left darker)
/// - `CurvatureAxis::Vertical`: top/bottom 18% gutter (`+spine_bias` = top darker)
pub(crate) fn apply_spine_gutter_lift_for_axis(
    rgba: &mut [u8],
    w: usize,
    h: usize,
    spine_bias: f32,
    axis: CurvatureAxis,
    strength: f32,
) {
    if axis == CurvatureAxis::Horizontal {
        apply_spine_gutter_lift(rgba, w, h, spine_bias, strength);
        return;
    }

    if spine_bias.abs() <= SPINE_SHADOW_LIFT_THRESHOLD || w == 0 || h == 0 {
        return;
    }
    let Some(row_stride) = w.checked_mul(4) else {
        return;
    };
    let Some(total_bytes) = h.checked_mul(row_stride) else {
        return;
    };
    if rgba.len() < total_bytes {
        return;
    }
    let s = strength.clamp(0.0, 1.0);
    let gutter_h = ((h as f32) * 0.18).round() as usize;
    let from_top = spine_bias > 0.0;
    let lift_scale = (spine_bias.abs().min(1.0) * 0.24 * s).min(0.28);
    let max_d = gutter_h.min(h);
    if max_d == 0 {
        return;
    }
    let inv_gh = 1.0 / gutter_h.max(1) as f32;

    let start_row = if from_top { 0 } else { h - max_d };
    let start_byte = start_row * row_stride;
    let end_byte = (start_row + max_d) * row_stride;

    crate::scanner::for_each_row_chunk_mut(
        &mut rgba[start_byte..end_byte],
        max_d,
        row_stride,
        32,
        |local_y_start, chunk| {
            for (dy, row_buf) in chunk.chunks_exact_mut(row_stride).enumerate() {
                let row_idx = local_y_start + dy;
                let d = if from_top {
                    row_idx
                } else {
                    max_d - 1 - row_idx
                };
                let t = 1.0 - (d as f32 * inv_gh);
                let boost = 1.0 + t * t * lift_scale;
                for px in row_buf.as_chunks_mut::<4>().0.iter_mut() {
                    px[0] = ((px[0] as f32) * boost + 0.5).clamp(0.0, 255.0) as u8;
                    px[1] = ((px[1] as f32) * boost + 0.5).clamp(0.0, 255.0) as u8;
                    px[2] = ((px[2] as f32) * boost + 0.5).clamp(0.0, 255.0) as u8;
                }
            }
        },
    );
}

#[derive(Debug, Clone)]
struct TracedBaseline {
    /// Reference straight Y coordinate in normalized [0..1] page height (median of middle samples).
    ref_v: f64,
    /// Measured vertical deviation `(y(u) - ref_y) / h` evaluated at `GRID_N + 1` horizontal nodes.
    dy_nodes: [f64; GRID_N + 1],
    /// Normalized sagitta (max vertical bow from chord / page height).
    sagitta: f64,
    /// Signed peak deviation from chord (preserving arch direction for consistency checks).
    signed_sagitta: f64,
    /// Relative weight in vertical grid interpolation (`1.0` for text lines, `1.35` for physical page borders).
    weight: f64,
}

/// Backwards-compatible re-export of [`crate::scanner::RgbaInput`].
pub use crate::scanner::RgbaInput as FlattenInput;

/// Dual-cue content-driven book & page flattening:
/// 1. Extracts interior horizontal text-line baselines via adaptive local ink thresholding +
///    horizontal smearing + quadratic fitting.
/// 2. Extracts curved top & bottom physical page boundaries (even on sparse pages like title
///    pages, diagrams, or tables with few full-width text lines).
/// 3. Automatically bypasses geometric warping when measured curvature is `< 1.2%` of page height
///    or no baselines/boundaries are detected (flat pages incur zero distortion, blur, or bleaching).
/// 4. Builds a smooth 33x33 dual-cue 2D displacement grid straightening both curved borders and
///    bowed text lines, plus cylindrical horizontal foreshortening compensation, sampled with
///    Catmull-Rom bicubic interpolation.
/// 5. Gently lifts spine-gutter shading only when confirmed geometric curvature and a strong
///    book-spine shadow asymmetry are both present.
pub fn flatten_page(
    src: impl FlattenInput,
    w: usize,
    h: usize,
    strength: f32,
) -> (Vec<u8>, DewarpStats) {
    let src_slice = src.as_slice();
    let Some(n) = w.checked_mul(h) else {
        return (src.into_vec(), DewarpStats::default());
    };
    let Some(rgba_bytes) = n.checked_mul(4) else {
        return (src.into_vec(), DewarpStats::default());
    };
    if w < 64 || h < 64 || src_slice.len() < rgba_bytes {
        return (src.into_vec(), DewarpStats::default());
    }
    let s = crate::scanner::filters::sanitize_unit(strength);
    if s <= 0.01 {
        return (src.into_vec(), DewarpStats::default());
    }

    // Downsample luminance once for both interior text baselines and curved top/bottom borders.
    let (ww, wh) = preview_dimensions(w, h);
    let luma = downsample_rgba_luma(src_slice, w, h, ww, wh);

    let plan = estimate_dewarp_plan_with(&luma, ww, wh, || estimate_spine_bias(src_slice, w, h), s);
    let Some(grid) = plan.grid else {
        // Automatic flat-page bypass: return owned Vec directly with zero allocation/copy.
        return (src.into_vec(), plan.stats);
    };

    // Apply single-precision bicubic unwarp in parallel row chunks using bilinearly interpolated
    // grid displacements.
    let Some(src_view) = BicubicSrc::new(src_slice, w, h) else {
        return (src.into_vec(), DewarpStats::default());
    };
    let mut out = vec![0u8; rgba_bytes];
    let inv_w = 1.0f32 / (w - 1).max(1) as f32;
    let inv_h = 1.0f32 / (h - 1).max(1) as f32;
    let wf = w as f32;
    let hf = h as f32;
    let max_x = (w - 1) as f32;
    let max_y = (h - 1) as f32;
    let row_stride = w * 4;

    crate::scanner::for_each_row_chunk_mut(&mut out, h, row_stride, 64, |y_start, chunk| {
        for (local_y, row_buf) in chunk.chunks_exact_mut(row_stride).enumerate() {
            let y = y_start + local_y;
            let v = y as f32 * inv_h;
            let grid_row = grid.row_for_v(v);
            let yf = y as f32;

            for x in 0..w {
                let u = x as f32 * inv_w;
                let (dx_norm, dy_norm) = grid_row.sample_u(u);

                let sx = (x as f32 + dx_norm * wf).clamp(0.0, max_x);
                let sy = (yf + dy_norm * hf).clamp(0.0, max_y);
                let px = src_view.sample_clamped(sx, sy);

                let off = x * 4;
                row_buf[off] = px[0];
                row_buf[off + 1] = px[1];
                row_buf[off + 2] = px[2];
                row_buf[off + 3] = 255;
            }
        }
    });

    // Localized spine-gutter illumination lift strictly behind confirmed curvature and strong shadow.
    apply_spine_gutter_lift_for_axis(&mut out, w, h, plan.spine_bias, plan.curvature_axis, s);

    (out, plan.stats)
}

fn median_sagitta(curves: &[TracedBaseline]) -> f32 {
    if curves.is_empty() {
        return 0.0;
    }
    let mut sags: Vec<f64> = curves.iter().map(|b| b.sagitta).collect();
    sags.sort_by(|a, b| a.total_cmp(b));
    sags[sags.len() / 2] as f32
}

fn downsample_rgba_luma(src: &[u8], w: usize, h: usize, ww: usize, wh: usize) -> Vec<f32> {
    let mut luma = vec![0.0f32; ww * wh];
    for y in 0..wh {
        let sy = (y * h / wh).min(h - 1);
        let srow = sy * w * 4;
        let drow = y * ww;
        for x in 0..ww {
            let sx = (x * w / ww).min(w - 1);
            let off = srow + sx * 4;
            luma[drow + x] =
                0.299 * src[off] as f32 + 0.587 * src[off + 1] as f32 + 0.114 * src[off + 2] as f32;
        }
    }
    luma
}

struct BoundaryAnalysis {
    curved: Vec<TracedBaseline>,
    straight_count: usize,
}

/// Traces top and bottom physical paper borders across 16 horizontal strips with polarity-aware
/// contrast detection (supporting both light-paper and dark-mode pages).
/// Returns both curved border constraints (`sagitta >= 0.009`) and the count of detected straight
/// borders (`sagitta < 0.009`) so straight physical borders can veto spurious interior graphic arcs.
fn extract_page_boundaries(luma: &[f32], ww: usize, wh: usize) -> BoundaryAnalysis {
    let mut result = BoundaryAnalysis {
        curved: Vec::new(),
        straight_count: 0,
    };

    // Estimate interior paper brightness from the central 50%×50% patch using polarity-aware
    // percentiles: p75 on light paper (ignores dark ink) and p25 on dark paper (ignores light ink).
    let mut center_vals = Vec::with_capacity((ww * wh) / 4);
    for y in (wh / 4)..(wh * 3 / 4) {
        let row = y * ww;
        for x in (ww / 4)..(ww * 3 / 4) {
            center_vals.push(luma[row + x]);
        }
    }
    if center_vals.len() < 32 {
        return result;
    }
    center_vals.sort_by(|a, b| a.total_cmp(b));
    let paper_p25 = center_vals[center_vals.len() / 4];
    let paper_p50 = center_vals[center_vals.len() / 2];
    let paper_p75 = center_vals[(center_vals.len() * 3) / 4];
    let paper_luma = if paper_p50 < 110.0 {
        paper_p25
    } else {
        paper_p75
    };

    const NUM_STRIPS: usize = 16;
    let margin_x = ww / 16;
    let usable_w = ww.saturating_sub(2 * margin_x).max(NUM_STRIPS);
    let max_scan_h = (wh * 22 / 100).max(12).min(wh / 3);

    // Scan top border (is_top = true) and bottom border (is_top = false)
    for is_top in [true, false] {
        let mut pts: Vec<(f64, f64)> = Vec::with_capacity(NUM_STRIPS);

        for s_idx in 0..NUM_STRIPS {
            let x0 = margin_x + (s_idx * usable_w) / NUM_STRIPS;
            let x1 = (margin_x + ((s_idx + 1) * usable_w) / NUM_STRIPS).min(ww);
            if x1 <= x0 {
                continue;
            }
            let u = ((x0 + x1) as f64 * 0.5) / (ww - 1).max(1) as f64;

            // Average strip luma across x0..x1 for each row in the scan band
            let mut prof = vec![0.0f32; max_scan_h];
            let sw = (x1 - x0) as f32;
            for (d, slot) in prof.iter_mut().enumerate() {
                let y = if is_top { d } else { wh - 1 - d };
                let row = y * ww;
                let mut sum = 0.0f32;
                for x in x0..x1 {
                    sum += luma[row + x];
                }
                *slot = sum / sw;
            }

            // Polarity-aware contrast check between exterior margin (d=0..2) and interior paper.
            let outer_luma = (prof[0] + prof[1.min(max_scan_h - 1)]) * 0.5;
            let contrast = paper_luma - outer_luma;
            let paper_dist = contrast.abs();
            if paper_dist < 24.0 {
                continue;
            }
            let sign = contrast.signum();
            let thresh_dist = 0.52 * paper_dist;

            let mut edge_d: Option<f64> = None;
            let mut max_outer_seen = 0.0f32;
            for d in 2..(max_scan_h - 2) {
                let prev_dist = (prof[d - 1] - outer_luma) * sign;
                max_outer_seen = max_outer_seen.max(prev_dist);
                // If we already reached interior paper luma before hitting a transition,
                // this jump is an interior header/footer rule rather than the outer border.
                if max_outer_seen >= paper_dist - 16.0 {
                    break;
                }
                let cur_dist = (prof[d] - outer_luma) * sign;
                let step_jump = (prof[d + 2] - prof[d - 2]) * sign;
                if cur_dist >= thresh_dist && step_jump >= 18.0 {
                    // Sub-pixel linear interpolation of threshold crossing
                    let frac = if (cur_dist - prev_dist).abs() > 1e-3 {
                        ((thresh_dist - prev_dist) / (cur_dist - prev_dist)).clamp(0.0, 1.0)
                    } else {
                        0.0
                    };
                    edge_d = Some((d - 1) as f64 + frac as f64);
                    break;
                }
            }

            if let Some(ed) = edge_d {
                let y_px = if is_top { ed } else { (wh - 1) as f64 - ed };
                pts.push((u, y_px / (wh - 1).max(1) as f64));
            }
        }

        if pts.len() < 10 {
            continue;
        }
        let u_span = pts[pts.len() - 1].0 - pts[0].0;
        if u_span < 0.55 {
            continue;
        }

        let Some((c0, c1, c2)) = fit_quadratic(&pts) else {
            continue;
        };

        let mut err_sum = 0.0;
        for &(u, v) in &pts {
            let pred = c0 + c1 * u + c2 * u * u;
            err_sum += (v - pred).abs();
        }
        let mean_err = err_sum / pts.len() as f64;
        if mean_err > 0.014 {
            continue;
        }

        let u0 = pts[0].0;
        let u1 = pts[pts.len() - 1].0;
        let v0 = c0 + c1 * u0 + c2 * u0 * u0;
        let v1 = c0 + c1 * u1 + c2 * u1 * u1;
        let u_mid = 0.5 * (u0 + u1);
        let v_mid = c0 + c1 * u_mid + c2 * u_mid * u_mid;
        let signed_sagitta = v_mid - 0.5 * (v0 + v1);
        let sagitta = signed_sagitta.abs();

        // Track straight physical borders separately so they can veto flat pages with curved art.
        if sagitta < 0.009 {
            result.straight_count += 1;
            continue;
        }

        let ref_border = (c0 + c1 * 0.5 + c2 * 0.25).clamp(0.0, 1.0);
        let mut dy_nodes = [0.0f64; GRID_N + 1];
        for (i, slot) in dy_nodes.iter_mut().enumerate() {
            let u = i as f64 / GRID_N as f64;
            let y_curve = c0 + c1 * u + c2 * u * u;
            *slot = (y_curve - ref_border).clamp(-0.09, 0.09);
        }

        result.curved.push(TracedBaseline {
            ref_v: if is_top { 0.04 } else { 0.96 },
            dy_nodes,
            sagitta,
            signed_sagitta,
            weight: 1.35,
        });
    }

    result
}

/// Extracts horizontal text-line baselines on a downsampled luminance grid using local adaptive
/// ink thresholding + horizontal smearing + multi-strip centroid tracing + quadratic fitting.
fn extract_text_baselines(luma: &[f32], ww: usize, wh: usize) -> Vec<TracedBaseline> {
    // Detect dark-background polarity on the downsampled preview grid so light-on-dark pages
    // threshold bright ink (`luma > mean + 16.0`) instead of dark ink.
    let dark_bg = if luma.len() >= 16 {
        let step = (luma.len() / 2048).max(1);
        let mut samples: Vec<f32> = luma.iter().step_by(step).copied().collect();
        samples.sort_by(|u, v| u.total_cmp(v));
        let p50 = samples[samples.len() / 2];
        let p70 = samples[(samples.len() * 7) / 10];
        p50 < 105.0 && p70 < 122.0
    } else {
        false
    };

    // 1. Adaptive ink binary mask using integral image (immune to spine shadows)
    let stride = ww + 1;
    let mut int_sum = vec![0.0f64; stride * (wh + 1)];
    for y in 0..wh {
        let mut rs = 0.0f64;
        let srow = y * ww;
        let drow = (y + 1) * stride;
        let prow = y * stride;
        for x in 0..ww {
            rs += luma[srow + x] as f64;
            int_sum[drow + x + 1] = int_sum[prow + x + 1] + rs;
        }
    }

    let win_r = (ww.min(wh) / 24).clamp(6, 16);
    let mut ink = vec![0u8; ww * wh];
    for y in 0..wh {
        let y0 = y.saturating_sub(win_r);
        let y1 = (y + win_r).min(wh - 1);
        let top = y0 * stride;
        let bot = (y1 + 1) * stride;
        let row = y * ww;
        for x in 0..ww {
            let x0 = x.saturating_sub(win_r);
            let x1 = (x + win_r).min(ww - 1);
            let area = ((x1 - x0 + 1) * (y1 - y0 + 1)) as f64;
            let mean = (int_sum[bot + x1 + 1] - int_sum[top + x1 + 1] - int_sum[bot + x0]
                + int_sum[top + x0])
                / area;
            let is_ink = if dark_bg {
                (luma[row + x] as f64) > mean + 16.0
            } else {
                (luma[row + x] as f64) < mean - 16.0
            };
            if is_ink {
                ink[row + x] = 1;
            }
        }
    }

    // 2. Horizontal morphological smearing to bridge character gaps into continuous text lines
    let smear_r = (ww / 45).clamp(3, 8);
    let mut smeared = vec![0u8; ww * wh];
    for y in 0..wh {
        let row = y * ww;
        let mut run_sum = 0u32;
        for x in 0..ww {
            if x == 0 {
                for k in 0..=smear_r.min(ww - 1) {
                    run_sum += ink[row + k] as u32;
                }
            } else {
                if x + smear_r < ww {
                    run_sum += ink[row + x + smear_r] as u32;
                }
                if x > smear_r {
                    run_sum -= ink[row + x - smear_r - 1] as u32;
                }
            }
            if run_sum > 0 {
                smeared[row + x] = 1;
            }
        }
    }

    // 3. Divide page into 16 vertical strips and find text-line centroids per strip
    const NUM_STRIPS: usize = 16;
    let margin_x = ww / 16;
    let usable_w = ww.saturating_sub(2 * margin_x).max(NUM_STRIPS);
    let mut strip_bands: Vec<Vec<f64>> = vec![Vec::new(); NUM_STRIPS];
    let mut strip_u = [0.0f64; NUM_STRIPS];

    for s_idx in 0..NUM_STRIPS {
        let x0 = margin_x + (s_idx * usable_w) / NUM_STRIPS;
        let x1 = (margin_x + ((s_idx + 1) * usable_w) / NUM_STRIPS).min(ww);
        let sw = (x1 - x0).max(1);
        strip_u[s_idx] = ((x0 + x1) as f64 * 0.5) / (ww - 1).max(1) as f64;

        let mut row_active = vec![false; wh];
        for (y, active) in row_active
            .iter_mut()
            .enumerate()
            .take(wh * 19 / 20)
            .skip(wh / 20)
        {
            let row = y * ww;
            let mut cnt = 0usize;
            for x in x0..x1 {
                cnt += smeared[row + x] as usize;
            }
            if cnt * 100 >= sw * 30 {
                *active = true;
            }
        }

        let mut y = wh / 20;
        while y < wh * 19 / 20 {
            if !row_active[y] {
                y += 1;
                continue;
            }
            let y_start = y;
            while y < wh * 19 / 20 && row_active[y] {
                y += 1;
            }
            let y_end = y - 1;
            let height = y_end - y_start + 1;
            if height <= (wh / 12).max(10) {
                let cy = (y_start + y_end) as f64 * 0.5;
                strip_bands[s_idx].push(cy);
            }
        }
    }

    // 4. Seed baselines from center strip (8) plus left/right column strips (4, 12) and trace outward
    let seed_strips = [NUM_STRIPS / 2, NUM_STRIPS / 4, (NUM_STRIPS * 3) / 4];
    let max_step_dy = (wh as f64 * 0.035).max(5.0);
    let inv_wh = 1.0 / (wh - 1).max(1) as f64;
    let mut visited: Vec<Vec<bool>> = strip_bands.iter().map(|b| vec![false; b.len()]).collect();
    let mut baselines = Vec::new();
    let mut left_segments: Vec<Vec<(f64, f64)>> = Vec::new();
    let mut right_segments: Vec<Vec<(f64, f64)>> = Vec::new();

    for &seed_strip in &seed_strips {
        for band_idx in 0..strip_bands[seed_strip].len() {
            if visited[seed_strip][band_idx] {
                continue;
            }
            let seed_y = strip_bands[seed_strip][band_idx];
            let mut pts: Vec<(f64, f64)> = Vec::with_capacity(NUM_STRIPS);
            let mut trace_indices: Vec<(usize, usize)> = Vec::with_capacity(NUM_STRIPS);
            pts.push((strip_u[seed_strip], seed_y * inv_wh));
            trace_indices.push((seed_strip, band_idx));

            let mut cur_y = seed_y;
            let mut consecutive_misses = 0usize;
            for s_idx in (seed_strip + 1)..NUM_STRIPS {
                if let Some((b_idx, next_y)) =
                    closest_unvisited_band(&strip_bands[s_idx], &visited[s_idx], cur_y, max_step_dy)
                {
                    cur_y = next_y;
                    consecutive_misses = 0;
                    pts.push((strip_u[s_idx], cur_y * inv_wh));
                    trace_indices.push((s_idx, b_idx));
                } else {
                    consecutive_misses += 1;
                    if consecutive_misses >= 2 {
                        break;
                    }
                }
            }

            let mut cur_y = seed_y;
            let mut consecutive_misses = 0usize;
            for s_idx in (0..seed_strip).rev() {
                if let Some((b_idx, next_y)) =
                    closest_unvisited_band(&strip_bands[s_idx], &visited[s_idx], cur_y, max_step_dy)
                {
                    cur_y = next_y;
                    consecutive_misses = 0;
                    pts.push((strip_u[s_idx], cur_y * inv_wh));
                    trace_indices.push((s_idx, b_idx));
                } else {
                    consecutive_misses += 1;
                    if consecutive_misses >= 2 {
                        break;
                    }
                }
            }

            pts.sort_by(|a, b| a.0.total_cmp(&b.0));
            let u_min = pts[0].0;
            let u_max = pts[pts.len() - 1].0;
            let u_span = u_max - u_min;

            if pts.len() >= 9 && u_span >= 0.50 {
                if let Some((baseline, _)) = fit_traced_baseline(&pts) {
                    for &(s_idx, b_idx) in &trace_indices {
                        visited[s_idx][b_idx] = true;
                    }
                    baselines.push(baseline);
                }
            } else if pts.len() >= 5 && u_span >= 0.25 {
                for &(s_idx, b_idx) in &trace_indices {
                    visited[s_idx][b_idx] = true;
                }
                let u_mid = 0.5 * (u_min + u_max);
                if u_mid < 0.48 {
                    left_segments.push(pts);
                } else if u_mid > 0.52 {
                    right_segments.push(pts);
                }
            }
        }
    }

    // 5. When full-width traces are scarce (e.g., two-column pages with a blank center gutter),
    //    pair aligned left-column and right-column segments to fit page-wide quadratic curves.
    if baselines.len() < 3 && !left_segments.is_empty() && !right_segments.is_empty() {
        let mut right_used = vec![false; right_segments.len()];
        for left in &left_segments {
            let Some(&(u_l_end, v_l_end)) = left.last() else {
                continue;
            };
            let u_l_start = left[0].0;
            let mut best_match: Option<(usize, TracedBaseline, f64)> = None;

            for (r_idx, right) in right_segments.iter().enumerate() {
                if right_used[r_idx] {
                    continue;
                }
                let (u_r_start, v_r_start) = right[0];
                let Some(&(u_r_end, _)) = right.last() else {
                    continue;
                };
                if u_r_start <= u_l_end {
                    continue;
                }
                if u_r_end - u_l_start < 0.50 || left.len() + right.len() < 9 {
                    continue;
                }
                if (v_l_end - v_r_start).abs() > 0.04 {
                    continue;
                }

                let mut combined = Vec::with_capacity(left.len() + right.len());
                combined.extend_from_slice(left);
                combined.extend_from_slice(right);
                if let Some((baseline, mean_err)) = fit_traced_baseline(&combined) {
                    if best_match
                        .as_ref()
                        .is_none_or(|&(_, _, best_err)| mean_err < best_err)
                    {
                        best_match = Some((r_idx, baseline, mean_err));
                    }
                }
            }

            if let Some((r_idx, baseline, _)) = best_match {
                right_used[r_idx] = true;
                baselines.push(baseline);
            }
        }
    }

    baselines
}

fn fit_traced_baseline(pts: &[(f64, f64)]) -> Option<(TracedBaseline, f64)> {
    if pts.len() < 3 {
        return None;
    }
    let (q0, q1, q2) = fit_quadratic(pts)?;
    let mut err_sum = 0.0;
    for &(u, v) in pts {
        let pred = q0 + q1 * u + q2 * u * u;
        err_sum += (v - pred).abs();
    }
    let mut mean_err = err_sum / pts.len() as f64;
    let mut c3 = 0.0;
    let (mut c0, mut c1, mut c2) = (q0, q1, q2);

    // Try cubic fit for S-curves / asymmetric spine-only curl whenever it significantly
    // improves residual fit over quadratic (or when quadratic exceeds the error threshold).
    if pts.len() >= 6 {
        if let Some((k0, k1, k2, k3)) = fit_cubic(pts) {
            let mut c_err = 0.0;
            for &(u, v) in pts {
                let pred = k0 + k1 * u + k2 * u * u + k3 * u * u * u;
                c_err += (v - pred).abs();
            }
            let cubic_mean_err = c_err / pts.len() as f64;
            if (mean_err > 0.015 && cubic_mean_err < mean_err) || cubic_mean_err < mean_err * 0.75 {
                c0 = k0;
                c1 = k1;
                c2 = k2;
                c3 = k3;
                mean_err = cubic_mean_err;
            }
        }
    }

    if mean_err > 0.015 {
        return None;
    }

    let eval_curve = |u: f64| c0 + c1 * u + c2 * u * u + c3 * u * u * u;
    let u0 = pts[0].0;
    let u1 = pts[pts.len() - 1].0;
    let v0 = eval_curve(u0);
    let v1 = eval_curve(u1);
    let du_span = (u1 - u0).abs().max(1e-4);

    // Measure peak deviation (sagitta) relative to the straight chord connecting `(u0, v0)..(u1, v1)`.
    let mut max_dev = 0.0f64;
    let mut signed_sagitta = 0.0f64;
    for i in 0..=GRID_N {
        let u = u0 + (u1 - u0) * (i as f64 / GRID_N as f64);
        let t = (u - u0) / (u1 - u0).clamp(1e-4, 1.0);
        let chord = v0 + (v1 - v0) * t;
        let dev = eval_curve(u) - chord;
        if dev.abs() > max_dev {
            max_dev = dev.abs();
            signed_sagitta = dev;
        }
    }
    let sagitta = max_dev;

    // Anchor `ref_v` at the chord midpoint and subtract the linear chord so tilted+curved pages
    // do not leak linear tilt into `dy_nodes` or drive spurious horizontal `dx` foreshortening.
    let ref_v = (0.5 * (v0 + v1)).clamp(0.0, 1.0);
    let chord_slope = (v1 - v0) / du_span;
    let mut dy_nodes = [0.0f64; GRID_N + 1];
    for (i, slot) in dy_nodes.iter_mut().enumerate() {
        let u = i as f64 / GRID_N as f64;
        let chord_u = v0 + chord_slope * (u - u0);
        *slot = (eval_curve(u) - chord_u).clamp(-0.08, 0.08);
    }

    Some((
        TracedBaseline {
            ref_v,
            dy_nodes,
            sagitta,
            signed_sagitta,
            weight: 1.0,
        },
        mean_err,
    ))
}

/// Ordinary least squares cubic fit `y = c0 + c1*x + c2*x^2 + c3*x^3` via 4x4 Gaussian elimination.
fn fit_cubic(pts: &[(f64, f64)]) -> Option<(f64, f64, f64, f64)> {
    let mut s = [0.0f64; 7];
    let mut rhs = [0.0f64; 4];
    for &(x, y) in pts {
        let mut xp = 1.0;
        for slot in &mut s {
            *slot += xp;
            xp *= x;
        }
        let mut yp = y;
        for r in &mut rhs {
            *r += yp;
            yp *= x;
        }
    }
    let mut m = [[0.0f64; 5]; 4];
    for row in 0..4 {
        m[row][..4].copy_from_slice(&s[row..(4 + row)]);
        m[row][4] = rhs[row];
    }
    for col in 0..4 {
        let mut pivot = col;
        for row in (col + 1)..4 {
            if m[row][col].abs() > m[pivot][col].abs() {
                pivot = row;
            }
        }
        if !m[pivot][col].is_finite() || m[pivot][col].abs() < 1e-12 {
            return None;
        }
        m.swap(col, pivot);
        let div = m[col][col];
        for v in &mut m[col][col..5] {
            *v /= div;
        }
        for row in 0..4 {
            if row != col {
                let factor = m[row][col];
                for k in col..5 {
                    m[row][k] -= factor * m[col][k];
                }
            }
        }
    }
    Some((m[0][4], m[1][4], m[2][4], m[3][4]))
}

fn closest_unvisited_band(
    candidates: &[f64],
    visited: &[bool],
    target: f64,
    max_dist: f64,
) -> Option<(usize, f64)> {
    let mut best: Option<(usize, f64)> = None;
    let mut best_d = max_dist;
    for (idx, &c) in candidates.iter().enumerate() {
        if visited[idx] {
            continue;
        }
        let d = (c - target).abs();
        if d <= best_d {
            best_d = d;
            best = Some((idx, c));
        }
    }
    best
}

/// Ordinary least squares quadratic fit `y = c0 + c1*x + c2*x^2` via 3x3 Gaussian elimination.
fn fit_quadratic(pts: &[(f64, f64)]) -> Option<(f64, f64, f64)> {
    let mut s0 = 0.0;
    let mut s1 = 0.0;
    let mut s2 = 0.0;
    let mut s3 = 0.0;
    let mut s4 = 0.0;
    let mut sy = 0.0;
    let mut sxy = 0.0;
    let mut sx2y = 0.0;

    for &(x, y) in pts {
        let x2 = x * x;
        s0 += 1.0;
        s1 += x;
        s2 += x2;
        s3 += x2 * x;
        s4 += x2 * x2;
        sy += y;
        sxy += x * y;
        sx2y += x2 * y;
    }

    let mut m = [[s0, s1, s2, sy], [s1, s2, s3, sxy], [s2, s3, s4, sx2y]];

    for col in 0..3 {
        let mut pivot = col;
        for row in (col + 1)..3 {
            if m[row][col].abs() > m[pivot][col].abs() {
                pivot = row;
            }
        }
        if m[pivot][col].abs() < 1e-12 {
            return None;
        }
        m.swap(col, pivot);
        let div = m[col][col];
        for v in &mut m[col][col..4] {
            *v /= div;
        }
        for row in 0..3 {
            if row != col {
                let factor = m[row][col];
                for k in col..4 {
                    m[row][k] -= factor * m[col][k];
                }
            }
        }
    }

    Some((m[0][3], m[1][3], m[2][3]))
}

/// Builds a smooth `(GRID_N + 1) x (GRID_N + 1)` 2D displacement grid `(dx, dy)` in normalized
/// page units by interpolating measured text-line and curved-border deviations across `v in [0..1]`.
fn build_displacement_grid(
    baselines: &[TracedBaseline],
    spine_bias: f32,
    strength: f64,
) -> (Vec<f64>, Vec<f64>) {
    let n = (GRID_N + 1) * (GRID_N + 1);
    let mut grid_dy = vec![0.0f64; n];
    let mut grid_dx = vec![0.0f64; n];

    if baselines.is_empty() {
        return (grid_dx, grid_dy);
    }

    let sigma = 0.28f64;
    let inv_2s2 = 1.0 / (2.0 * sigma * sigma);
    for j in 0..=GRID_N {
        let v = j as f64 / GRID_N as f64;
        for i in 0..=GRID_N {
            let mut w_sum = 0.0;
            let mut dy_sum = 0.0;
            for b in baselines {
                let dv = v - b.ref_v;
                let w = b.weight * (-dv * dv * inv_2s2).exp();
                w_sum += w;
                dy_sum += b.dy_nodes[i] * w;
            }
            let dy = if w_sum > 1e-9 { dy_sum / w_sum } else { 0.0 };
            grid_dy[j * (GRID_N + 1) + i] = dy * strength;
        }
    }

    let spine = spine_bias as f64;
    for j in 0..=GRID_N {
        let row = j * (GRID_N + 1);
        for i in 0..=GRID_N {
            let u = i as f64 / GRID_N as f64;
            let u_centered = (u - 0.5) * 2.0;
            let i_prev = i.saturating_sub(1);
            let i_next = (i + 1).min(GRID_N);
            let du = ((i_next - i_prev) as f64 / GRID_N as f64).max(1e-4);
            let slope = (grid_dy[row + i_next] - grid_dy[row + i_prev]) / du;
            let stretch_mag = (slope.abs() * 0.14 + spine.abs() * 0.012 * strength).min(0.024);
            let spine_w = if u < 0.5 {
                1.0 + spine * 0.4
            } else {
                1.0 - spine * 0.4
            };
            grid_dx[row + i] = u_centered * (1.0 - u_centered.abs()) * stretch_mag * spine_w;
        }
    }

    for _ in 0..2 {
        smooth_grid(&mut grid_dy);
        smooth_grid(&mut grid_dx);
    }

    (grid_dx, grid_dy)
}

fn smooth_grid(grid: &mut [f64]) {
    let dim = GRID_N + 1;
    let mut tmp = grid.to_vec();
    for j in 0..dim {
        let row = j * dim;
        for i in 1..(dim - 1) {
            tmp[row + i] =
                0.25 * grid[row + i - 1] + 0.5 * grid[row + i] + 0.25 * grid[row + i + 1];
        }
    }
    for i in 0..dim {
        for j in 1..(dim - 1) {
            grid[j * dim + i] = 0.25 * tmp[(j - 1) * dim + i]
                + 0.5 * tmp[j * dim + i]
                + 0.25 * tmp[(j + 1) * dim + i];
        }
    }
}

/// Estimates margin shading asymmetry (`+1` = left gutter darker, `-1` = right gutter darker).
pub(crate) fn estimate_spine_bias(src: &[u8], w: usize, h: usize) -> f32 {
    estimate_spine_bias_mapped(src, w, h, w, h, |x, y| Some((x, y)))
}

/// Estimates margin shading asymmetry on a virtual `(w, h)` upright page by mapping sample
/// coordinates through `map_to_src(x, y) -> Option<(sx, sy)>` into raw source `src` of size `(sw, sh)`.
pub(crate) fn estimate_spine_bias_mapped<F>(
    src: &[u8],
    sw: usize,
    sh: usize,
    w: usize,
    h: usize,
    map_to_src: F,
) -> f32
where
    F: Fn(f64, f64) -> Option<(f64, f64)>,
{
    let band = (w / 10).max(4);
    let step_y = (h / 48).max(1);
    let step_x = (band / 8).max(1);
    let max_sx = (sw - 1) as f64;
    let max_sy = (sh - 1) as f64;

    let mut left_sum = 0u64;
    let mut right_sum = 0u64;
    let mut count = 0u64;

    for y in (h / 8..h * 7 / 8).step_by(step_y) {
        let yf = y as f64;
        for dx in (0..band).step_by(step_x) {
            let lx = dx as f64;
            let rx = (w - 1 - dx) as f64;
            if let (Some((lsx, lsy)), Some((rsx, rsy))) = (map_to_src(lx, yf), map_to_src(rx, yf)) {
                let lxi = lsx.round().clamp(0.0, max_sx) as usize;
                let lyi = lsy.round().clamp(0.0, max_sy) as usize;
                let rxi = rsx.round().clamp(0.0, max_sx) as usize;
                let ryi = rsy.round().clamp(0.0, max_sy) as usize;
                let lo = (lyi * sw + lxi) * 4;
                let ro = (ryi * sw + rxi) * 4;
                left_sum +=
                    (src[lo] as u64 * 77 + src[lo + 1] as u64 * 150 + src[lo + 2] as u64 * 29) >> 8;
                right_sum +=
                    (src[ro] as u64 * 77 + src[ro + 1] as u64 * 150 + src[ro + 2] as u64 * 29) >> 8;
                count += 1;
            }
        }
    }

    if count > 0 {
        let diff = (right_sum as f32 - left_sum as f32) / count as f32;
        (diff / 38.0).clamp(-1.0, 1.0)
    } else {
        0.0
    }
}

/// Computes interior mean displacement of a neural sampling grid relative to identity.
/// Returns `None` if any interior coordinate is non-finite.
pub(crate) fn neural_grid_mean_displacement(
    grid_xy: &[f32],
    grid_w: usize,
    grid_h: usize,
) -> Option<f32> {
    let inv_gw = 1.0 / (grid_w - 1) as f64;
    let inv_gh = 1.0 / (grid_h - 1) as f64;
    let mut disp_sum = 0.0f64;
    let mut disp_cnt = 0usize;
    let x0 = (grid_w / 10).max(1);
    let x1 = (grid_w - x0).max(x0 + 1);
    let y0 = (grid_h / 10).max(1);
    let y1 = (grid_h - y0).max(y0 + 1);

    for gy in y0..y1 {
        let id_y = 2.0 * (gy as f64 * inv_gh) - 1.0;
        for gx in x0..x1 {
            let id_x = 2.0 * (gx as f64 * inv_gw) - 1.0;
            let off = (gy * grid_w + gx) * 2;
            let px = grid_xy[off] as f64;
            let py = grid_xy[off + 1] as f64;
            if !px.is_finite() || !py.is_finite() {
                return None;
            }
            let dx = 0.5 * (px - id_x);
            let dy = 0.5 * (py - id_y);
            disp_sum += (dx * dx + dy * dy).sqrt();
            disp_cnt += 1;
        }
    }

    Some(if disp_cnt > 0 {
        (disp_sum / disp_cnt as f64) as f32
    } else {
        0.0
    })
}

/// Validates neural grid dimensions, strength, and interior curvature against
/// `NEURAL_FLAT_BYPASS_THRESHOLD`. Returns `Ok(mean_disp)` when neural dewarping
/// should proceed, or `Err(bypass_stats)` when it should be bypassed.
pub(crate) fn validate_and_score_neural_grid(
    out_w: usize,
    out_h: usize,
    grid_xy: &[f32],
    grid_w: usize,
    grid_h: usize,
    strength: f32,
) -> Result<f32, DewarpStats> {
    let s = crate::scanner::filters::sanitize_unit(strength);
    let Some(grid_elems) = grid_w.checked_mul(grid_h).and_then(|n| n.checked_mul(2)) else {
        return Err(DewarpStats::default());
    };
    if out_w < 64
        || out_h < 64
        || grid_w < 4
        || grid_h < 4
        || s <= 0.01
        || grid_xy.len() < grid_elems
    {
        return Err(DewarpStats::default());
    }

    let Some(mean_disp) = neural_grid_mean_displacement(grid_xy, grid_w, grid_h) else {
        return Err(DewarpStats::default());
    };
    if mean_disp < NEURAL_FLAT_BYPASS_THRESHOLD || (mean_disp * s) < 0.002 {
        return Err(DewarpStats {
            applied: false,
            curvature_score: mean_disp,
        });
    }

    Ok(mean_disp)
}

/// Reusable per-worker row buffer for fast `f32` row-pre-interpolated neural grid sampling
/// and identity blending.
pub(crate) struct NeuralGridRowSamplerF32 {
    row_gx: Vec<f32>,
    row_gy: Vec<f32>,
    grid_w: usize,
    grid_h: usize,
    max_gy: f32,
    strength: f32,
    one_minus_s: f32,
    id_y_scaled: f32,
}

impl NeuralGridRowSamplerF32 {
    #[inline]
    pub(crate) fn new(grid_w: usize, grid_h: usize, strength: f32) -> Self {
        Self {
            row_gx: vec![0.0f32; grid_w],
            row_gy: vec![0.0f32; grid_w],
            grid_w,
            grid_h,
            max_gy: (grid_h - 1) as f32,
            strength,
            one_minus_s: 1.0 - strength,
            id_y_scaled: 0.0,
        }
    }

    /// Pre-interpolates the neural grid vertically for normalized row `v in [0, 1]` and folds `* strength`.
    #[inline(always)]
    pub(crate) fn prepare_row(&mut self, grid_xy: &[f32], v: f32) {
        let fy = v * self.max_gy;
        let j0 = (fy as usize).min(self.grid_h - 2);
        let j1 = j0 + 1;
        let wy = fy - j0 as f32;
        self.id_y_scaled = (2.0 * v - 1.0) * self.one_minus_s;
        let grow0 = j0 * self.grid_w;
        let grow1 = j1 * self.grid_w;
        let s = self.strength;

        for i in 0..self.grid_w {
            let o0 = (grow0 + i) * 2;
            let o1 = (grow1 + i) * 2;
            let gx0 = grid_xy[o0];
            let gy0 = grid_xy[o0 + 1];
            self.row_gx[i] = (gx0 + (grid_xy[o1] - gx0) * wy) * s;
            self.row_gy[i] = (gy0 + (grid_xy[o1 + 1] - gy0) * wy) * s;
        }
    }

    /// Samples the pre-interpolated row at grid column `fx = u * (grid_w - 1)`, blends with identity,
    /// and maps to clamped pixel coordinates in `[0, max_x] x [0, max_y]`.
    #[inline(always)]
    pub(crate) fn sample_col(
        &self,
        fx: f32,
        u: f32,
        half_max_x: f32,
        half_max_y: f32,
        max_x: f32,
        max_y: f32,
    ) -> (f32, f32) {
        let i0 = (fx as usize).min(self.grid_w - 2);
        let wx = fx - i0 as f32;

        let gx_s = self.row_gx[i0] + (self.row_gx[i0 + 1] - self.row_gx[i0]) * wx;
        let gy_s = self.row_gy[i0] + (self.row_gy[i0 + 1] - self.row_gy[i0]) * wx;

        let id_x = 2.0 * u - 1.0;
        let bx = id_x * self.one_minus_s + gx_s;
        let by = self.id_y_scaled + gy_s;

        let rx = ((bx + 1.0) * half_max_x).clamp(0.0, max_x);
        let ry = ((by + 1.0) * half_max_y).clamp(0.0, max_y);
        (rx, ry)
    }
}

/// High-resolution Catmull-Rom bicubic remapping driven by an on-device neural coordinate grid
/// (e.g., Apache-2.0 UVDoc `45×31×2` backward sampling grid in `[-1, 1]`).
///
/// Automatically bypasses warping if the predicted neural grid deviates from identity by less
/// than `1.0%` of page dimensions (preserving flat pages with zero resampling blur).
pub fn remap_neural_grid_bicubic(
    src: impl RgbaInput,
    w: usize,
    h: usize,
    grid_xy: &[f32],
    grid_w: usize,
    grid_h: usize,
    strength: f32,
) -> (Vec<u8>, DewarpStats) {
    let Some(rgba_bytes) = w.checked_mul(h).and_then(|n| n.checked_mul(4)) else {
        return (Vec::new(), DewarpStats::default());
    };
    let src_slice = src.as_slice();
    if src_slice.len() < rgba_bytes {
        return (src.into_vec(), DewarpStats::default());
    }
    let mean_disp = match validate_and_score_neural_grid(w, h, grid_xy, grid_w, grid_h, strength) {
        Ok(d) => d,
        Err(stats) => return (src.into_vec(), stats),
    };
    let Some(src_view) = BicubicSrc::new(src_slice, w, h) else {
        return (src.into_vec(), DewarpStats::default());
    };
    let s = crate::scanner::filters::sanitize_unit(strength);

    let spine_bias = estimate_spine_bias(src_slice, w, h);

    let mut out = vec![0u8; rgba_bytes];
    let inv_w = 1.0f32 / (w - 1).max(1) as f32;
    let inv_h = 1.0f32 / (h - 1).max(1) as f32;
    let wf = (w - 1) as f32;
    let hf = (h - 1) as f32;
    let half_wf = 0.5 * wf;
    let half_hf = 0.5 * hf;
    let step_gx = inv_w * (grid_w - 1) as f32;
    let row_stride = w * 4;

    crate::scanner::for_each_row_chunk_mut(&mut out, h, row_stride, 64, |y_start, chunk| {
        let mut row_sampler = NeuralGridRowSamplerF32::new(grid_w, grid_h, s);
        for (local_y, row_buf) in chunk.chunks_exact_mut(row_stride).enumerate() {
            let y = y_start + local_y;
            let v = y as f32 * inv_h;
            row_sampler.prepare_row(grid_xy, v);

            for x in 0..w {
                let xf = x as f32;
                let (sx, sy) =
                    row_sampler.sample_col(xf * step_gx, xf * inv_w, half_wf, half_hf, wf, hf);
                let px = src_view.sample_clamped(sx, sy);

                let off = x * 4;
                row_buf[off] = px[0];
                row_buf[off + 1] = px[1];
                row_buf[off + 2] = px[2];
                row_buf[off + 3] = 255;
            }
        }
    });

    apply_spine_gutter_lift(&mut out, w, h, spine_bias, s);

    (
        out,
        DewarpStats {
            applied: true,
            curvature_score: mean_disp,
        },
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::scanner::{process_scan_page, ScanFilterKind, ScannerOptions, ScannerQuad};

    fn build_sideways_curved_book_page(
        w: usize,
        h: usize,
        arch_frac_w: f32,
        top_spine_shadow: bool,
    ) -> Vec<u8> {
        let mut rgba = vec![245u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                let mut paper = 244.0f32;
                if top_spine_shadow && y < h / 6 {
                    let t = 1.0 - (y as f32 / (h as f32 / 6.0));
                    paper -= t * t * 65.0;
                }
                let p = paper.round().clamp(40.0, 255.0) as u8;
                rgba[off] = p;
                rgba[off + 1] = p;
                rgba[off + 2] = p;
                rgba[off + 3] = 255;
            }
        }

        // Draw 9 vertical text lines bowing horizontally by `arch_frac_w * w` (simulating a
        // 90-degree rotated curved book page).
        let bow_amp = arch_frac_w * w as f32;
        let line_spacing = w / 10;
        let y_min = h / 10;
        let y_max = h * 9 / 10;
        let span_y = (y_max - y_min).max(1) as f32;
        for line_idx in 1..=9 {
            let base_x = (line_idx * line_spacing) as f32;
            for y in y_min..y_max {
                if (y / 18) % 5 == 4 {
                    continue;
                }
                let v = ((y - y_min) as f32 / span_y) * 2.0 - 1.0; // -1..1 across line span
                let dx = bow_amp * (1.0 - v * v);
                let cx = (base_x + dx).round() as isize;
                for t in -1..=1 {
                    let xx = cx + t;
                    if xx >= 0 && (xx as usize) < w {
                        let off = (y * w + xx as usize) * 4;
                        rgba[off] = 26;
                        rgba[off + 1] = 26;
                        rgba[off + 2] = 26;
                    }
                }
            }
        }
        rgba
    }

    fn measure_vertical_line_bow_px(rgba: &[u8], w: usize, h: usize, target_x: usize) -> f32 {
        let band = 34usize;
        let x0 = target_x.saturating_sub(band);
        let x1 = (target_x + band).min(w - 1);

        let centroid_at = |y_center: usize| -> f32 {
            let mut x_sum = 0.0f32;
            let mut w_sum = 0.0f32;
            for y in y_center.saturating_sub(14)..=(y_center + 14).min(h - 1) {
                for x in x0..=x1 {
                    let lum = rgba[(y * w + x) * 4] as f32;
                    if lum < 120.0 {
                        let wt = 120.0 - lum;
                        x_sum += x as f32 * wt;
                        w_sum += wt;
                    }
                }
            }
            if w_sum > 0.0 {
                x_sum / w_sum
            } else {
                target_x as f32
            }
        };

        let x_top = centroid_at(h / 5);
        let x_mid = centroid_at(h / 2);
        let x_bot = centroid_at(h * 4 / 5);
        (x_mid - 0.5 * (x_top + x_bot)).abs()
    }

    #[test]
    fn sideways_curved_book_page_flattens_at_rotation_zero_and_lifts_top_spine() {
        let w = 600usize;
        let h = 800usize;
        let rgba = build_sideways_curved_book_page(w, h, 0.053, true);
        let mid_x = 5 * (w / 10) + 18;
        let bow_before = measure_vertical_line_bow_px(&rgba, w, h, mid_x);

        let opts_rot0 = ScannerOptions {
            quad: ScannerQuad::full_frame(),
            rotation_deg: 0,
            filter: ScanFilterKind::Original,
            clean_page: false,
            clean_strength: 0.0,
            flatten_page: true,
            flatten_strength: 1.0,
            remove_fingers: false,
            max_output_long_edge: 1024,
        };
        let res0 = process_scan_page(&rgba, w as u32, h as u32, &opts_rot0, None, None)
            .expect("process rot0");
        assert!(
            res0.dewarp_stats.applied,
            "Sideways 5.3% curved page at rotation_deg=0 must activate dewarp: {:?}",
            res0.dewarp_stats
        );
        assert!(
            res0.dewarp_stats.curvature_score >= 0.035,
            "Expected strong curvature_score >= 0.035 at rot=0, got {}",
            res0.dewarp_stats.curvature_score
        );

        let bow_after = measure_vertical_line_bow_px(
            &res0.rgba,
            res0.width as usize,
            res0.height as usize,
            mid_x,
        );
        assert!(
            bow_after < bow_before * 0.35 && bow_after / (w as f32) < 0.012,
            "Expected sideways bow to drop below 1.2% of width: before={bow_before:.2}px, after={bow_after:.2}px"
        );

        // Confirm top spine-gutter illumination lift brightened the darkened top margin.
        let before_top_gutter = rgba[(6 * w + w / 2) * 4];
        let after_top_gutter = res0.rgba[(6 * res0.width as usize + w / 2) * 4];
        assert!(
            after_top_gutter > before_top_gutter + 10,
            "Expected top spine gutter lift: before={before_top_gutter}, after={after_top_gutter}"
        );

        // Compare curvature score with rotation_deg=90 (where the same lines become horizontal).
        let opts_rot90 = ScannerOptions {
            rotation_deg: 90,
            ..opts_rot0
        };
        let res90 = process_scan_page(&rgba, w as u32, h as u32, &opts_rot90, None, None)
            .expect("process rot90");
        assert!(res90.dewarp_stats.applied);
        assert!(
            (res0.dewarp_stats.curvature_score - res90.dewarp_stats.curvature_score).abs() < 0.012,
            "rot=0 curvature ({:.4}) should match rot=90 curvature ({:.4})",
            res0.dewarp_stats.curvature_score,
            res90.dewarp_stats.curvature_score
        );
    }

    #[test]
    fn flat_page_with_straight_borders_and_curved_arcs_bypasses_dewarping() {
        let w = 600usize;
        let h = 800usize;
        let mut rgba = vec![240u8; w * h * 4];

        // Straight physical page borders over a dark desk on all 4 sides.
        for y in 0..h {
            let v = y as f32 / (h - 1) as f32;
            for x in 0..w {
                let u = x as f32 / (w - 1) as f32;
                let val = if v < 0.05 || v > 0.95 || u < 0.05 || u > 0.95 {
                    42u8
                } else {
                    240u8
                };
                let off = (y * w + x) * 4;
                rgba[off] = val;
                rgba[off + 1] = val;
                rgba[off + 2] = val;
                rgba[off + 3] = 255;
            }
        }

        // Draw 5 curved interior arcs (e.g. chart / diagram curves) across the flat white page.
        for arc_idx in 0..5 {
            let base_y = h as f32 * (0.20 + arc_idx as f32 * 0.14);
            let amp = 0.036 * h as f32;
            for x in (w * 12 / 100)..(w * 88 / 100) {
                let u = (x as f32 / w as f32) * 2.0 - 1.0;
                let cy = (base_y + amp * (1.0 - u * u)).round() as isize;
                for t in -2..=2 {
                    let yy = cy + t;
                    if yy >= 0 && (yy as usize) < h {
                        let off = (yy as usize * w + x) * 4;
                        rgba[off] = 24;
                        rgba[off + 1] = 24;
                        rgba[off + 2] = 24;
                    }
                }
            }
        }

        let (flattened, flat_stats) = flatten_page(&rgba, w, h, 1.0);
        assert!(
            !flat_stats.applied,
            "Flat page with straight borders and 5 curved arcs must bypass flatten_page: {flat_stats:?}"
        );
        assert_eq!(
            flattened, rgba,
            "Bypassed flat page must be returned unchanged"
        );

        let opts = ScannerOptions {
            quad: ScannerQuad::full_frame(),
            rotation_deg: 0,
            filter: ScanFilterKind::Original,
            clean_page: false,
            clean_strength: 0.0,
            flatten_page: true,
            flatten_strength: 1.0,
            remove_fingers: false,
            max_output_long_edge: 1024,
        };
        let res = process_scan_page(&rgba, w as u32, h as u32, &opts, None, None)
            .expect("process_scan_page");
        assert!(
            !res.dewarp_stats.applied,
            "Flat page with straight borders and 5 curved arcs must bypass process_scan_page: {:?}",
            res.dewarp_stats
        );
    }

    #[test]
    fn curved_dark_mode_page_below_110_luma_detects_borders_and_flattens() {
        let w = 400usize;
        let h = 520usize;

        // Case 1: Dark-mode page (interior luma=52 < 110) over bright desk (luma=225),
        // curved top & bottom borders with no text lines.
        let mut dark_on_light = vec![255u8; w * h * 4];
        for y in 0..h {
            let v = y as f32 / (h - 1) as f32;
            for x in 0..w {
                let u = x as f32 / (w - 1) as f32;
                let arch = 0.044 * (1.0 - (2.0 * (u - 0.5)).powi(2));
                let top_edge = 0.06 + arch;
                let bot_edge = 0.94 - arch;
                let val = if v < top_edge || v > bot_edge {
                    225u8
                } else {
                    52u8
                };
                let off = (y * w + x) * 4;
                dark_on_light[off] = val;
                dark_on_light[off + 1] = val;
                dark_on_light[off + 2] = val;
                dark_on_light[off + 3] = 255;
            }
        }
        let (_, stats_tb) = flatten_page(&dark_on_light, w, h, 0.9);
        assert!(
            stats_tb.applied && stats_tb.curvature_score >= 0.025,
            "Curved dark-mode page (luma 52 on bright desk 225) must detect top/bottom borders: {stats_tb:?}"
        );

        // Case 2: Sideways dark-mode page (interior luma=88 < 110) over darker desk (luma=18),
        // curved left & right side borders with no text lines.
        let mut dark_sideways = vec![255u8; w * h * 4];
        for y in 0..h {
            let v = y as f32 / (h - 1) as f32;
            let arch = 0.046 * (1.0 - (2.0 * (v - 0.5)).powi(2));
            let left_edge = 0.06 + arch;
            let right_edge = 0.94 - arch;
            for x in 0..w {
                let u = x as f32 / (w - 1) as f32;
                let val = if u < left_edge || u > right_edge {
                    18u8
                } else {
                    88u8
                };
                let off = (y * w + x) * 4;
                dark_sideways[off] = val;
                dark_sideways[off + 1] = val;
                dark_sideways[off + 2] = val;
                dark_sideways[off + 3] = 255;
            }
        }
        let (_, stats_lr) = flatten_page(&dark_sideways, w, h, 0.9);
        assert!(
            stats_lr.applied && stats_lr.curvature_score >= 0.025,
            "Sideways dark-mode page (luma 88 on black desk 18) must detect side borders: {stats_lr:?}"
        );
    }
}
