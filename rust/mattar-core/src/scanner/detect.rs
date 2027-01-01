use std::cell::RefCell;

use crate::scanner::geometry;
use crate::scanner::quad::{QuadSolveWorkspace, solve_quad_from_mask_with_bridge_with_workspace};
use crate::scanner::{PageDetectResult, ScannerQuad};

/// Reusable scratch workspace for [`detect_page_quad_with_workspace`].
///
/// Retains buffers for downsampling, 3x3 Gaussian blur, Sobel gradients, NMS,
/// line-segment region growing, and paper-mask BFS across frames so steady-state
/// viewfinder calls at fixed resolution perform zero per-frame heap allocations
/// for those working grids.
#[derive(Debug, Default)]
pub struct PageDetectWorkspace {
    grid: Vec<f32>,
    blur_tmp: Vec<f32>,
    smooth: Vec<f32>,
    gx: Vec<f32>,
    gy: Vec<f32>,
    mag: Vec<f32>,
    nms: Vec<f32>,
    lsd_visited: Vec<u32>,
    lsd_width: usize,
    lsd_height: usize,
    lsd_gen: u32,
    lsd_queue: Vec<(u16, u16)>,
    lsd_points: Vec<(f32, f32, f32)>,
    paper_mask: Vec<u8>,
    quad_ws: QuadSolveWorkspace,
}

impl PageDetectWorkspace {
    /// Creates an empty reusable workspace whose scratch buffers grow on first use.
    #[cfg(test)]
    pub fn new() -> Self {
        Self::default()
    }
}

thread_local! {
    static DETECT_WORKSPACE: RefCell<PageDetectWorkspace> =
        RefCell::new(PageDetectWorkspace::default());
}

#[derive(Debug, Clone, Copy)]
struct Vec2 {
    x: f32,
    y: f32,
}

#[derive(Clone, Copy)]
struct LumaGrid<'a> {
    img: &'a [f32],
    w: usize,
    h: usize,
}

#[derive(Clone, Copy)]
struct GradientGrid<'a> {
    img: &'a [f32],
    gx: &'a [f32],
    gy: &'a [f32],
    w: usize,
    h: usize,
}

impl<'a> GradientGrid<'a> {
    #[inline(always)]
    fn luma(self) -> LumaGrid<'a> {
        LumaGrid {
            img: self.img,
            w: self.w,
            h: self.h,
        }
    }
}

#[derive(Clone, Copy)]
struct QuadScoreContext {
    high_thresh: f32,
    spine: Option<SpineCandidate>,
    ml_quad: Option<ScannerQuad>,
    ml_confidence: f32,
}

#[derive(Clone, Copy)]
struct SpreadSeedQuads {
    best_quad: ScannerQuad,
    valid_ml: Option<ScannerQuad>,
    mask_quad: Option<ScannerQuad>,
    bridged_mask_quad: Option<ScannerQuad>,
}

#[derive(Clone, Copy)]
struct SideScoreStats {
    flags: QuadSideFlags,
    mean_diff: [f32; 4],
    valid_c: [f32; 4],
}

#[derive(Clone, Copy)]
struct QuadPolaritySummary {
    polarity: f32,
    neg_sides: u8,
    polarity_good: f32,
    virtual_count: u8,
    aligned_to_spine: bool,
}

#[derive(Debug, Clone, Copy)]
struct BoundaryLine {
    /// Normalized line equation: `a * x + b * y + c = 0` with `a*a + b*b == 1`.
    a: f32,
    b: f32,
    c: f32,
    /// Representative midpoint in normalized `[0, 1]` coords.
    mx: f32,
    my: f32,
    /// Unit tangent direction `(tx, ty)`.
    tx: f32,
    ty: f32,
    /// Total supporting edge strength / length score.
    strength: f32,
    is_virtual: bool,
}

#[derive(Debug, Clone, Copy)]
struct SpineCandidate {
    /// Horizontal midline intercept in normalized `[0, 1]`.
    x0: f32,
    /// Line equation `a * x + b * y + c = 0` in normalized coords.
    a: f32,
    b: f32,
    c: f32,
    score: f32,
    valley_fraction: f32,
}

/// Unified mode-free native Rust page & book-spine boundary solver.
///
/// Combines:
/// 1. Multi-scale Gaussian + Sobel/NMS gradient field
/// 2. Oriented Line Segment Detection (region growing + PCA line fitting + collinear merge)
/// 3. Angled book-spine valley detector (`±25°`)
/// 4. Adaptive paper-mask contour candidate
/// 5. Multi-cue geometric + ML corner fusion scoring + local edge-normal snapping
pub fn detect_page_quad(
    luma: &[u8],
    src_w: usize,
    src_h: usize,
    ml_quad: Option<ScannerQuad>,
    ml_confidence: f32,
) -> PageDetectResult {
    DETECT_WORKSPACE.with(|ws| {
        let mut ws = ws.borrow_mut();
        detect_page_quad_with_workspace(&mut ws, luma, src_w, src_h, ml_quad, ml_confidence)
    })
}

/// Stateful-caller entry point that reuses scratch buffers in `ws` across frames.
pub fn detect_page_quad_with_workspace(
    ws: &mut PageDetectWorkspace,
    luma: &[u8],
    src_w: usize,
    src_h: usize,
    ml_quad: Option<ScannerQuad>,
    ml_confidence: f32,
) -> PageDetectResult {
    let Some(expected_luma) = src_w.checked_mul(src_h) else {
        return PageDetectResult {
            quad: ScannerQuad::full_frame(),
            secondary_quad: None,
            confidence: 0.0,
            detected: false,
            is_book_page: false,
            spine_detected: false,
            is_double_page: false,
        };
    };
    if src_w < 32 || src_h < 32 || luma.len() < expected_luma {
        return PageDetectResult {
            quad: ScannerQuad::full_frame(),
            secondary_quad: None,
            confidence: 0.0,
            detected: false,
            is_book_page: false,
            spine_detected: false,
            is_double_page: false,
        };
    }
    let ml_confidence = if ml_confidence.is_finite() {
        ml_confidence.clamp(0.0, 1.0)
    } else {
        0.0
    };

    // 1. Downsample to max 160 px for guaranteed <3 ms runtime on mobile ARM64.
    let (w, h) = downsample_luma_into(luma, src_w, src_h, 160, &mut ws.grid);
    gaussian_blur_3x3_into(&ws.grid, w, h, &mut ws.blur_tmp, &mut ws.smooth);

    // 2. Compute gradients and non-maximum suppressed edge map.
    compute_gradients_into(&ws.smooth, w, h, &mut ws.gx, &mut ws.gy, &mut ws.mag);
    let (high_thresh, low_thresh) = adaptive_edge_thresholds(&ws.mag, w, h);
    non_max_suppress_into(&ws.gx, &ws.gy, &ws.mag, w, h, &mut ws.nms);

    // 3. Extract and merge oriented line segments.
    let raw_segments = extract_line_segments_into(
        &EdgeGradientMap {
            gx: &ws.gx,
            gy: &ws.gy,
            nms: &ws.nms,
            w,
            h,
            high_thresh,
            low_thresh,
        },
        LineSegmentScratch {
            visited: &mut ws.lsd_visited,
            vis_w: &mut ws.lsd_width,
            vis_h: &mut ws.lsd_height,
            generation: &mut ws.lsd_gen,
            queue: &mut ws.lsd_queue,
            points: &mut ws.lsd_points,
        },
    );
    let merged_lines = merge_collinear_lines(&raw_segments);

    // 4a. Gather ML and paper-mask outer boundary first so spine detection knows the
    //     book's true vertical span [y_start, y_end] (critical for landscape 2-page books
    //     framed inside a 3:4 portrait viewfinder where table occupies top & bottom).
    let valid_ml = ml_quad.filter(|q| q.is_finite() && is_plausible_quad(*q));
    let (raw_mask_quad, bridged_mask_quad) =
        detect_paper_mask_quad_into(&ws.smooth, w, h, &mut ws.paper_mask, &mut ws.quad_ws);
    let mask_quad = raw_mask_quad.filter(|q| is_plausible_quad(*q));
    let bridged_mask_quad = bridged_mask_quad.filter(|q| is_plausible_quad(*q));

    let grid = ws.grid.as_slice();
    let smooth = ws.smooth.as_slice();
    let gx = ws.gx.as_slice();
    let gy = ws.gy.as_slice();

    let span_from_quad = |q: ScannerQuad| -> (f32, f32) {
        let min_y = q.tl_y.min(q.tr_y).clamp(0.03, 0.75);
        let max_y = q.bl_y.max(q.br_y).clamp(0.25, 0.97);
        if max_y - min_y >= 0.22 {
            let pad = (max_y - min_y) * 0.08;
            (
                (min_y + pad).clamp(0.05, 0.80),
                (max_y - pad).clamp(0.20, 0.95),
            )
        } else {
            (0.12, 0.88)
        }
    };

    // 4b. Precompute horizontal valley-score map once on the UNBLURRED `grid`
    //     (preserving narrow 1-2 px paperback creases) and share it across full-frame,
    //     ROI, and wide-spread angled spine checks without rescanning duplicate spans.
    let valley_map = SpineValleyMap::build(grid, w, h);
    let mut scanned_std_spans: [(f32, f32); 4] = [(0.12, 0.88), (0.0, 0.0), (0.0, 0.0), (0.0, 0.0)];
    let mut scanned_std_len = 1usize;
    let mut scanned_wide_spans: [(f32, f32, f32, f32); 4] = [(0.0, 0.0, 0.0, 0.0); 4];
    let mut scanned_wide_len = 0usize;

    let mut spine = detect_angled_spine_in_span(&valley_map, 0.12, 0.88);
    for ref_q in [valid_ml, mask_quad, bridged_mask_quad]
        .into_iter()
        .flatten()
    {
        let (ys, ye) = span_from_quad(ref_q);
        let already_scanned_std = scanned_std_spans[..scanned_std_len]
            .iter()
            .any(|&(pys, pye)| (ys - pys).abs() <= 0.04 && (ye - pye).abs() <= 0.04);
        if !already_scanned_std {
            if scanned_std_len < scanned_std_spans.len() {
                scanned_std_spans[scanned_std_len] = (ys, ye);
                scanned_std_len += 1;
            }
            let min_x = ref_q.tl_x.min(ref_q.bl_x).clamp(0.0, 0.85);
            let max_x = ref_q.tr_x.max(ref_q.br_x).clamp(0.15, 1.0);
            let mut roi_x0 = (min_x + 0.05).clamp(0.08, 0.88);
            let mut roi_x1 = (max_x - 0.05).clamp((roi_x0 + 0.06).min(0.92), 0.92);
            if let Some(cur_sp) = spine
                && cur_sp.x0 >= roi_x0
                && cur_sp.x0 <= roi_x1
            {
                roi_x0 = (cur_sp.x0 - 0.08).max(roi_x0);
                roi_x1 = (cur_sp.x0 + 0.08).min(roi_x1);
            }
            if let Some(sp_roi) = detect_angled_spine_in_span_ext(
                &valley_map,
                (ys, ye),
                (roi_x0, roi_x1),
                7.5,
                0.45,
                0.46,
            ) && spine.is_none_or(|cur| sp_roi.score > cur.score)
            {
                spine = Some(sp_roi);
            }
        }
        // Wide-spread geometric prior: an open 2-page book in portrait/landscape has
        // physical aspect ratio W/H >= 1.10 (covering tall paperbacks and wider spreads).
        // Search the central 48% of the wide quad with a calibrated crease threshold.
        if spine.is_none() && quad_phys_aspect(ref_q, src_w, src_h) >= 1.10 {
            let (sx0, sx1) = wide_span_x_bounds(ref_q);
            if try_record_wide_span(
                &mut scanned_wide_spans,
                &mut scanned_wide_len,
                (ys, ye, sx0, sx1),
            ) && let Some(sp_wide) =
                detect_angled_spine_in_span_ext(&valley_map, (ys, ye), (sx0, sx1), 6.0, 0.45, 0.52)
            {
                spine = Some(sp_wide);
            }
        }
    }
    let spine_detected = spine.is_some();

    // 5. Assemble candidate quads from ML, LSD+Spine intersections, and paper-mask contour.
    let mut direct_candidates: Vec<ScannerQuad> = Vec::with_capacity(8);

    // 5a. ML candidate (+ spine-clipped ML candidate if a book spine cuts through it).
    if let Some(mq) = valid_ml {
        direct_candidates.push(mq);
        if let Some(sp) = spine
            && let Some(clipped) = clip_quad_to_spine(mq, sp, smooth, w, h)
            && is_plausible_quad(clipped)
        {
            direct_candidates.push(clipped);
        }
    }

    // 5b. Line-intersection quads from LSD segments + angled spine + virtual frame edges.
    let line_bundle = assemble_line_quads(&merged_lines, spine);

    // 5c. Adaptive paper-mask contour candidate (great for high-contrast loose sheets & open books).
    //     Include both raw and spine-bridged mask candidates so dark spines are bridged without
    //     regressing single sheets near bright desk clutter.
    for mq in [mask_quad, bridged_mask_quad].into_iter().flatten() {
        direct_candidates.push(mq);
        if let Some(sp) = spine
            && let Some(clipped) = clip_quad_to_spine(mq, sp, smooth, w, h)
            && is_plausible_quad(clipped)
        {
            direct_candidates.push(clipped);
        }
    }

    if direct_candidates.is_empty() && line_bundle.quads.is_empty() {
        return PageDetectResult {
            quad: ScannerQuad::full_frame(),
            secondary_quad: None,
            confidence: 0.0,
            detected: false,
            is_book_page: spine_detected,
            spine_detected,
            is_double_page: false,
        };
    }

    // 6. Score candidates with unified multi-cue geometric + ML fusion.
    //    For line-product quads, precompute 1D edge profiles once per BoundaryLine,
    //    coarse-score all line quads via LUT lookups, and run full exact scoring only
    //    on the top-K coarse line candidates plus the direct ML/paper-mask candidates.
    const COARSE_TOP_K: usize = 6;
    let mut best_quad = ScannerQuad::full_frame();
    let mut best_score = -1.0f32;
    let mut best_edge_score = 0.0f32;
    let mut best_aligned_to_spine = false;

    let grad = GradientGrid {
        img: smooth,
        gx,
        gy,
        w,
        h,
    };
    let score_ctx = QuadScoreContext {
        high_thresh,
        spine,
        ml_quad: valid_ml,
        ml_confidence,
    };

    let mut consider_exact = |cand: ScannerQuad| {
        if !is_plausible_quad(cand) {
            return;
        }
        let (score, edge_sc, aligned_spine) = score_candidate_quad(cand, grad, score_ctx);
        if score > best_score {
            best_score = score;
            best_edge_score = edge_sc;
            best_quad = cand;
            best_aligned_to_spine = aligned_spine;
        }
    };

    for &cand in &direct_candidates {
        consider_exact(cand);
    }

    let mut line_coarse_scores: Vec<(ScannerQuad, f32)> = Vec::new();
    if line_bundle.quads.len() > COARSE_TOP_K {
        let top_profiles =
            LineEdgeProfile::build_bucket(&line_bundle.tops, SideBucket::Top, grad, high_thresh);
        let bottom_profiles = LineEdgeProfile::build_bucket(
            &line_bundle.bottoms,
            SideBucket::Bottom,
            grad,
            high_thresh,
        );
        let left_profiles =
            LineEdgeProfile::build_bucket(&line_bundle.lefts, SideBucket::Left, grad, high_thresh);
        let right_profiles = LineEdgeProfile::build_bucket(
            &line_bundle.rights,
            SideBucket::Right,
            grad,
            high_thresh,
        );

        let mut top_k: [(f32, ScannerQuad); COARSE_TOP_K] =
            [(-1.0, ScannerQuad::full_frame()); COARSE_TOP_K];
        let mut top_k_len = 0usize;
        line_coarse_scores.reserve(line_bundle.quads.len());

        for &lq in &line_bundle.quads {
            let coarse_score = score_candidate_quad_coarse(
                lq,
                [
                    &top_profiles,
                    &bottom_profiles,
                    &left_profiles,
                    &right_profiles,
                ],
                grad.luma(),
                score_ctx,
            );
            line_coarse_scores.push((lq.quad, coarse_score));
            if top_k_len < COARSE_TOP_K || coarse_score > top_k[COARSE_TOP_K - 1].0 {
                let mut pos = top_k_len.min(COARSE_TOP_K - 1);
                if top_k_len < COARSE_TOP_K {
                    top_k_len += 1;
                }
                while pos > 0 && coarse_score > top_k[pos - 1].0 {
                    top_k[pos] = top_k[pos - 1];
                    pos -= 1;
                }
                top_k[pos] = (coarse_score, lq.quad);
            }
        }

        for &(_, cand) in &top_k[..top_k_len] {
            consider_exact(cand);
        }
    } else {
        line_coarse_scores.reserve(line_bundle.quads.len());
        for &lq in &line_bundle.quads {
            line_coarse_scores.push((lq.quad, 0.5));
            consider_exact(lq.quad);
        }
    }

    if best_score < 0.0 {
        return PageDetectResult {
            quad: ScannerQuad::full_frame(),
            secondary_quad: None,
            confidence: 0.0,
            detected: false,
            is_book_page: spine_detected,
            spine_detected,
            is_double_page: false,
        };
    }

    let try_double_page_result = |sp: SpineCandidate, candidate_best_quad: ScannerQuad| {
        let (left_q, right_q, spread_conf) = detect_double_page_spread(
            &direct_candidates,
            &line_coarse_scores,
            SpreadSeedQuads {
                best_quad: candidate_best_quad,
                valid_ml,
                mask_quad,
                bridged_mask_quad,
            },
            sp,
            grid,
            grad,
            high_thresh,
        )?;
        Some(PageDetectResult {
            quad: clamp_quad(left_q),
            secondary_quad: Some(clamp_quad(right_q)),
            confidence: spread_conf,
            detected: true,
            is_book_page: true,
            spine_detected: true,
            is_double_page: true,
        })
    };

    // 7a. When a book spine was already detected in Stage 4b, run spine-guided double-page
    //     spread detection before Stage 7 snapping so confirmed spreads skip redundant
    //     `snap_quad_edges` on `best_quad` (which spread detection discards).
    if let Some(sp) = spine
        && let Some(res) = try_double_page_result(sp, best_quad)
    {
        return res;
    }

    // 7. Local sub-pixel edge-normal snapping on the winning quad.
    if let Some(snapped) = snap_quad_edges(best_quad, smooth, gx, gy, w, h, spine)
        && is_plausible_quad(snapped)
    {
        let (snap_score, snap_edge, snap_spine) = score_candidate_quad(snapped, grad, score_ctx);
        if snap_score >= best_score - 0.015 && snap_edge >= best_edge_score - 0.02 {
            best_quad = snapped;
            best_score = snap_score.max(best_score);
            best_aligned_to_spine = snap_spine;
        }
    }

    let confidence = best_score.clamp(0.0, 1.0);
    let min_detect_conf = if valid_ml.is_some() && ml_confidence >= 0.45 {
        0.38
    } else {
        0.44
    };
    let detected = confidence >= min_detect_conf && best_edge_score >= 0.24;

    // 8. Automatic double-page spread detection fallback: if no global spine was found yet,
    //    check the winning `best_quad` under the wide-spread physical aspect prior.
    let mut spread_spine = spine;
    if spread_spine.is_none() && detected && quad_phys_aspect(best_quad, src_w, src_h) >= 1.10 {
        let (ys, ye) = span_from_quad(best_quad);
        let (sx0, sx1) = wide_span_x_bounds(best_quad);
        if try_record_wide_span(
            &mut scanned_wide_spans,
            &mut scanned_wide_len,
            (ys, ye, sx0, sx1),
        ) {
            spread_spine =
                detect_angled_spine_in_span_ext(&valley_map, (ys, ye), (sx0, sx1), 6.0, 0.45, 0.52);
            if let Some(sp) = spread_spine
                && let Some(res) = try_double_page_result(sp, best_quad)
            {
                return res;
            }
        }
    }

    // 8b. Sideways open book fallback: two landscape pages stacked vertically (tall aspect
    //     ratio W/H in [0.36, 0.85], covering rotated A4 ~0.707 and trade paperback ~0.773-0.82
    //     spreads) with a strong continuous horizontal dark binding crease across the middle.
    if detected && spread_spine.is_none() {
        let mut seen_keys: [[i16; 8]; 4] = [[0; 8]; 4];
        let mut seen_len = 0usize;

        for outer_q in [Some(best_quad), valid_ml, mask_quad, bridged_mask_quad]
            .into_iter()
            .flatten()
        {
            let phys_aspect = quad_phys_aspect(outer_q, src_w, src_h);
            if !(0.36..=0.85).contains(&phys_aspect) {
                continue;
            }
            let key = quad_quantized_key(outer_q);
            if seen_keys[..seen_len].contains(&key) {
                continue;
            }
            if seen_len < seen_keys.len() {
                seen_keys[seen_len] = key;
                seen_len += 1;
            }
            if let Some((top_q, bot_q, spread_conf)) =
                detect_horizontal_double_page_spread(outer_q, grid, grad, high_thresh)
                && spread_conf >= 0.50
            {
                return PageDetectResult {
                    quad: clamp_quad(top_q),
                    secondary_quad: Some(clamp_quad(bot_q)),
                    confidence: spread_conf,
                    detected: true,
                    is_book_page: true,
                    spine_detected: true,
                    is_double_page: true,
                };
            }
        }
    }

    PageDetectResult {
        quad: clamp_quad(best_quad),
        secondary_quad: None,
        confidence,
        detected,
        is_book_page: spine_detected || best_aligned_to_spine,
        spine_detected,
        is_double_page: false,
    }
}

/// Splits a wide quadrilateral spanning across `sp` into both left and right halves
/// when the left corners lie at `< -margin` and the right corners lie at `> margin`.
fn split_quad_at_spine(
    quad: ScannerQuad,
    sp: SpineCandidate,
    margin: f32,
) -> Option<(ScannerQuad, ScannerQuad)> {
    let d_tl = spine_signed_dist(sp, quad.tl_x, quad.tl_y);
    let d_tr = spine_signed_dist(sp, quad.tr_x, quad.tr_y);
    let d_br = spine_signed_dist(sp, quad.br_x, quad.br_y);
    let d_bl = spine_signed_dist(sp, quad.bl_x, quad.bl_y);
    if !(d_tl < -margin && d_bl < -margin && d_tr > margin && d_br > margin) {
        return None;
    }
    let top_hit = intersect_segment_with_line(
        Vec2 {
            x: quad.tl_x,
            y: quad.tl_y,
        },
        Vec2 {
            x: quad.tr_x,
            y: quad.tr_y,
        },
        sp.a,
        sp.b,
        sp.c,
    )?;
    let bot_hit = intersect_segment_with_line(
        Vec2 {
            x: quad.bl_x,
            y: quad.bl_y,
        },
        Vec2 {
            x: quad.br_x,
            y: quad.br_y,
        },
        sp.a,
        sp.b,
        sp.c,
    )?;
    let left_half = ScannerQuad {
        tl_x: quad.tl_x,
        tl_y: quad.tl_y,
        tr_x: top_hit.x,
        tr_y: top_hit.y,
        br_x: bot_hit.x,
        br_y: bot_hit.y,
        bl_x: quad.bl_x,
        bl_y: quad.bl_y,
    };
    let right_half = ScannerQuad {
        tl_x: top_hit.x,
        tl_y: top_hit.y,
        tr_x: quad.tr_x,
        tr_y: quad.tr_y,
        br_x: quad.br_x,
        br_y: quad.br_y,
        bl_x: bot_hit.x,
        bl_y: bot_hit.y,
    };
    Some((left_half, right_half))
}

#[inline]
fn quad_quantized_key(q: ScannerQuad) -> [i16; 8] {
    [
        (q.tl_x * 200.0).round() as i16,
        (q.tl_y * 200.0).round() as i16,
        (q.tr_x * 200.0).round() as i16,
        (q.tr_y * 200.0).round() as i16,
        (q.br_x * 200.0).round() as i16,
        (q.br_y * 200.0).round() as i16,
        (q.bl_x * 200.0).round() as i16,
        (q.bl_y * 200.0).round() as i16,
    ]
}

fn detect_double_page_spread(
    direct_candidates: &[ScannerQuad],
    line_coarse_scores: &[(ScannerQuad, f32)],
    seeds: SpreadSeedQuads,
    sp: SpineCandidate,
    grid: &[f32],
    grad: GradientGrid<'_>,
    high_thresh: f32,
) -> Option<(ScannerQuad, ScannerQuad, f32)> {
    let SpreadSeedQuads {
        best_quad,
        valid_ml,
        mask_quad,
        bridged_mask_quad,
    } = seeds;
    let GradientGrid {
        img: smooth,
        gx,
        gy,
        w,
        h,
    } = grad;
    let spread_score_ctx = QuadScoreContext {
        high_thresh,
        spine: Some(sp),
        ml_quad: None,
        ml_confidence: 0.0,
    };
    // A true two-page spread has its center spine inside the middle 56% of the frame.
    if sp.x0 < 0.22 || sp.x0 > 0.78 {
        return None;
    }

    const SPREAD_TOP_K: usize = 3;
    const MAX_WIDE_LINE_SPLITS: usize = 12;

    let mut left_seen: Vec<[i16; 8]> = Vec::with_capacity(16);
    let mut right_seen: Vec<[i16; 8]> = Vec::with_capacity(16);
    // (quad, coarse_rank, is_priority, area)
    let mut left_pool: Vec<(ScannerQuad, f32, bool, f32)> = Vec::with_capacity(16);
    let mut right_pool: Vec<(ScannerQuad, f32, bool, f32)> = Vec::with_capacity(16);
    let mut max_left_area_all = 0.0f32;
    let mut max_right_area_all = 0.0f32;

    let mut push_classified =
        |q: ScannerQuad, rank: f32, is_priority: bool, dists: Option<(f32, f32, f32, f32)>| {
            if !is_plausible_quad(q) {
                return;
            }
            let area = q.area();
            if area < 0.055 {
                return;
            }
            let (d_tl, d_tr, d_br, d_bl) = dists.unwrap_or_else(|| {
                (
                    spine_signed_dist(sp, q.tl_x, q.tl_y),
                    spine_signed_dist(sp, q.tr_x, q.tr_y),
                    spine_signed_dist(sp, q.br_x, q.br_y),
                    spine_signed_dist(sp, q.bl_x, q.bl_y),
                )
            });
            let d_center = 0.25 * (d_tl + d_tr + d_br + d_bl);

            // Left page: centroid clearly left of spine and right edge meets spine
            if d_center < -0.05
                && d_tr.abs() <= 0.065
                && d_br.abs() <= 0.065
                && d_tl < -0.10
                && d_bl < -0.10
            {
                let key = quad_quantized_key(q);
                if !left_seen.contains(&key) {
                    left_seen.push(key);
                    max_left_area_all = max_left_area_all.max(area);
                    left_pool.push((q, rank, is_priority, area));
                }
            } else if d_center > 0.05
                && d_tl.abs() <= 0.065
                && d_bl.abs() <= 0.065
                && d_tr > 0.10
                && d_br > 0.10
            {
                let key = quad_quantized_key(q);
                if !right_seen.contains(&key) {
                    right_seen.push(key);
                    max_right_area_all = max_right_area_all.max(area);
                    right_pool.push((q, rank, is_priority, area));
                }
            }
        };

    // Priority direct/ML/mask/best candidates and their spine splits are always exact-scored.
    for extra_q in [Some(best_quad), valid_ml, mask_quad, bridged_mask_quad]
        .into_iter()
        .flatten()
    {
        push_classified(extra_q, 2.0, true, None);
        if let Some((lh, rh)) = split_quad_at_spine(extra_q, sp, 0.08) {
            push_classified(lh, 2.0, true, None);
            push_classified(rh, 2.0, true, None);
        }
    }
    for &c in direct_candidates {
        push_classified(c, 1.5, true, None);
        if let Some((lh, rh)) = split_quad_at_spine(c, sp, 0.08) {
            push_classified(lh, 1.5, true, None);
            push_classified(rh, 1.5, true, None);
        }
    }

    // Line-product candidates: reuse Stage 6 coarse scores and `spine_signed_dist`,
    // and split only the top wide quads.
    let mut wide_line_quads: Vec<(ScannerQuad, f32)> = Vec::new();
    for &(c, coarse_sc) in line_coarse_scores {
        let d_tl = spine_signed_dist(sp, c.tl_x, c.tl_y);
        let d_tr = spine_signed_dist(sp, c.tr_x, c.tr_y);
        let d_br = spine_signed_dist(sp, c.br_x, c.br_y);
        let d_bl = spine_signed_dist(sp, c.bl_x, c.bl_y);
        push_classified(c, coarse_sc, false, Some((d_tl, d_tr, d_br, d_bl)));
        if d_tl < -0.08 && d_bl < -0.08 && d_tr > 0.08 && d_br > 0.08 {
            wide_line_quads.push((c, coarse_sc));
        }
    }
    if wide_line_quads.len() > MAX_WIDE_LINE_SPLITS {
        wide_line_quads.select_nth_unstable_by(MAX_WIDE_LINE_SPLITS, |a, b| b.1.total_cmp(&a.1));
        wide_line_quads.truncate(MAX_WIDE_LINE_SPLITS);
    }
    for (c, coarse_sc) in wide_line_quads {
        if let Some((lh, rh)) = split_quad_at_spine(c, sp, 0.08) {
            push_classified(lh, coarse_sc, false, None);
            push_classified(rh, coarse_sc, false, None);
        }
    }

    if left_pool.is_empty()
        || right_pool.is_empty()
        || (max_left_area_all + max_right_area_all) < 0.16
    {
        return None;
    }

    // Sort and slice both pools to `eval_limit` before any exact scoring so we can reject
    // impossible area ratios or sums before calling `score_candidate_quad`.
    let prepare_pool = |pool: &mut Vec<(ScannerQuad, f32, bool, f32)>| -> (f32, f32) {
        pool.sort_by(|a, b| b.2.cmp(&a.2).then_with(|| b.1.total_cmp(&a.1)));
        let priority_count = pool.iter().take_while(|x| x.2).count();
        let eval_limit = (priority_count + SPREAD_TOP_K).min(pool.len());
        pool.truncate(eval_limit);
        let mut min_area = f32::MAX;
        let mut max_area = 0.0f32;
        for &(_, _, _, area) in pool.iter() {
            min_area = min_area.min(area);
            max_area = max_area.max(area);
        }
        (min_area, max_area)
    };

    let (min_left_area, max_left_area) = prepare_pool(&mut left_pool);
    let (min_right_area, max_right_area) = prepare_pool(&mut right_pool);

    if max_left_area < min_right_area * 0.38
        || max_right_area < min_left_area * 0.38
        || (max_left_area + max_right_area) < 0.16
    {
        return None;
    }

    let score_pool =
        |pool: &[(ScannerQuad, f32, bool, f32)]| -> Option<(ScannerQuad, f32, f32, f32)> {
            let mut best: Option<(ScannerQuad, f32, f32, f32)> = None;
            for &(cand, _, _, area) in pool {
                let (sc, edge_sc, _) = score_candidate_quad(cand, grad, spread_score_ctx);
                if best.is_none_or(|b| sc > b.1) {
                    best = Some((cand, sc, edge_sc, area));
                }
            }
            best
        };

    // Score the smaller side first and reject on score, edge, luma, or remaining area bounds
    // before scoring the opposite side.
    let (mut left_q, mut left_sc, mut left_edge, mut right_q, mut right_sc, mut right_edge) =
        if left_pool.len() <= right_pool.len() {
            let (lq, lsc, ledge, pre_la) = score_pool(&left_pool)?;
            if pre_la < 0.055
                || lsc < 0.25
                || ledge < 0.11
                || (pre_la + max_right_area) < 0.16
                || pre_la < min_right_area * 0.38
                || max_right_area < pre_la * 0.38
            {
                return None;
            }
            if quad_luma_stats::<5>(lq, smooth, w, h, false).0 < 70.0 {
                return None;
            }
            let (rq, rsc, redge, pre_ra) = score_pool(&right_pool)?;
            if pre_ra < 0.055 || (pre_la + pre_ra) < 0.16 {
                return None;
            }
            let pre_area_ratio = pre_la.min(pre_ra) / pre_la.max(pre_ra).max(1e-5);
            if pre_area_ratio < 0.38 || rsc < 0.25 || redge < 0.11 {
                return None;
            }
            if quad_luma_stats::<5>(rq, smooth, w, h, false).0 < 70.0 {
                return None;
            }
            (lq, lsc, ledge, rq, rsc, redge)
        } else {
            let (rq, rsc, redge, pre_ra) = score_pool(&right_pool)?;
            if pre_ra < 0.055
                || rsc < 0.25
                || redge < 0.11
                || (pre_ra + max_left_area) < 0.16
                || pre_ra < min_left_area * 0.38
                || max_left_area < pre_ra * 0.38
            {
                return None;
            }
            if quad_luma_stats::<5>(rq, smooth, w, h, false).0 < 70.0 {
                return None;
            }
            let (lq, lsc, ledge, pre_la) = score_pool(&left_pool)?;
            if pre_la < 0.055 || (pre_la + pre_ra) < 0.16 {
                return None;
            }
            let pre_area_ratio = pre_la.min(pre_ra) / pre_la.max(pre_ra).max(1e-5);
            if pre_area_ratio < 0.38 || lsc < 0.25 || ledge < 0.11 {
                return None;
            }
            if quad_luma_stats::<5>(lq, smooth, w, h, false).0 < 70.0 {
                return None;
            }
            (lq, lsc, ledge, rq, rsc, redge)
        };

    // Local sub-pixel edge snapping on both halves independently
    if let Some(snapped) = snap_quad_edges(left_q, smooth, gx, gy, w, h, Some(sp))
        && is_plausible_quad(snapped)
    {
        let (s_sc, s_edge, _) = score_candidate_quad(snapped, grad, spread_score_ctx);
        if s_sc >= left_sc - 0.015 {
            left_q = snapped;
            left_sc = s_sc.max(left_sc);
            left_edge = s_edge.max(left_edge);
        }
    }
    if let Some(snapped) = snap_quad_edges(right_q, smooth, gx, gy, w, h, Some(sp))
        && is_plausible_quad(snapped)
    {
        let (s_sc, s_edge, _) = score_candidate_quad(snapped, grad, spread_score_ctx);
        if s_sc >= right_sc - 0.015 {
            right_q = snapped;
            right_sc = s_sc.max(right_sc);
            right_edge = s_edge.max(right_edge);
        }
    }

    let la = left_q.area();
    let ra = right_q.area();
    if la < 0.075 || ra < 0.075 || (la + ra) < 0.18 {
        return None;
    }
    let area_ratio = la.min(ra) / la.max(ra).max(1e-5);
    if area_ratio < 0.45 {
        return None;
    }

    // Both pages must be genuine bright paper surfaces (not dark table/desk on one side)
    let luma_l = quad_luma_stats::<5>(left_q, smooth, w, h, false).0;
    let luma_r = quad_luma_stats::<5>(right_q, smooth, w, h, false).0;
    if luma_l < 76.0 || luma_r < 76.0 {
        return None;
    }

    // Both pages must have strong geometric + edge support
    if left_sc < 0.30 || right_sc < 0.30 || left_edge < 0.14 || right_edge < 0.14 {
        return None;
    }

    // Verify continuous dark gutter shading along the candidate spine across inter-line whitespace
    // so intermittent printed text rows on a single landscape sheet cannot trigger a false split.
    if !has_continuous_spine_gutter(sp, left_q, right_q, grid, w, h) {
        return None;
    }

    // Align vertical heights slightly? Keep exact snapped vertices, ensure non-overlapping at spine.
    let spread_conf = (0.5 * (left_sc + right_sc) + 0.04).clamp(0.0, 1.0);
    Some((left_q, right_q, spread_conf))
}

#[inline]
fn wide_span_x_bounds(q: ScannerQuad) -> (f32, f32) {
    let min_x = q.tl_x.min(q.bl_x).clamp(0.0, 0.9);
    let max_x = q.tr_x.max(q.br_x).clamp(0.1, 1.0);
    let q_w = (max_x - min_x).max(0.2);
    let sx0 = (min_x + q_w * 0.26).clamp(0.16, 0.74);
    let sx1 = (min_x + q_w * 0.74).clamp(0.26, 0.84);
    (sx0, sx1)
}

fn try_record_wide_span(
    scanned: &mut [(f32, f32, f32, f32); 4],
    scanned_len: &mut usize,
    span: (f32, f32, f32, f32),
) -> bool {
    let (ys, ye, sx0, sx1) = span;
    let already_scanned = scanned[..*scanned_len]
        .iter()
        .any(|&(pys, pye, psx0, psx1)| {
            (ys - pys).abs() <= 0.04
                && (ye - pye).abs() <= 0.04
                && (sx0 - psx0).abs() <= 0.03
                && (sx1 - psx1).abs() <= 0.03
        });
    if already_scanned {
        return false;
    }
    if *scanned_len < scanned.len() {
        scanned[*scanned_len] = span;
        *scanned_len += 1;
    }
    true
}

#[inline]
fn luma_std_dev(vals: &[f32]) -> f32 {
    let n = vals.len() as f32;
    let mean = vals.iter().sum::<f32>() / n;
    let var = vals.iter().map(|&v| (v - mean) * (v - mean)).sum::<f32>() / n;
    var.sqrt()
}

#[derive(Clone, Copy)]
enum GutterAxis {
    Vertical,
    Horizontal,
}

#[derive(Clone, Copy)]
struct SpineGutterConfig {
    axis: GutterAxis,
    pad_frac: f32,
    min_gutter_valley: f32,
    max_center_std: Option<f32>,
    min_dip_frac: f32,
    min_max_run: usize,
    min_thirds_covered: usize,
    require_margin_dips: bool,
}

fn has_continuous_gutter_along_axis(
    line: (f32, f32, f32),
    span_start: f32,
    span_end: f32,
    img: &[f32],
    w: usize,
    h: usize,
    cfg: SpineGutterConfig,
) -> bool {
    let (a, b, c) = line;
    let primary_coeff = match cfg.axis {
        GutterAxis::Vertical => a,
        GutterAxis::Horizontal => b,
    };
    if primary_coeff.abs() < 1e-4 {
        return false;
    }
    if span_end - span_start < 0.16 {
        return false;
    }
    let pad = (span_end - span_start) * cfg.pad_frac;
    let s_start = span_start + pad;
    let s_end = span_end - pad;

    let wf = w as f32;
    let hf = h as f32;
    let perp_dim = match cfg.axis {
        GutterAxis::Vertical => wf,
        GutterAxis::Horizontal => hf,
    };
    let offs = [
        (perp_dim * 0.025).max(2.0),
        (perp_dim * 0.042).max(3.5),
        (perp_dim * 0.060).max(5.0),
        (perp_dim * 0.078).max(6.5),
        (perp_dim * 0.095).max(8.0),
    ];
    let max_off = offs[4];
    const SAMPLES: usize = 32;

    let mut stations: [(usize, f32, f32, f32); SAMPLES] = [(0, 0.0, 0.0, 0.0); SAMPLES];
    let mut flank_mins: [f32; SAMPLES] = [0.0; SAMPLES];
    let mut valid_count = 0usize;

    for i in 0..SAMPLES {
        let sn = s_start + (s_end - s_start) * (i as f32 / (SAMPLES - 1) as f32);
        let (center, flank_min) = match cfg.axis {
            GutterAxis::Vertical => {
                let yn = sn;
                let xn = -(b * yn + c) / a;
                let x = xn * (wf - 1.0);
                let y = yn * (hf - 1.0);
                if x - max_off < 1.0 || x + max_off >= wf - 2.0 {
                    continue;
                }
                let c0 = sample_bilinear(img, w, h, x - 1.0, y);
                let c1 = sample_bilinear(img, w, h, x, y);
                let c2 = sample_bilinear(img, w, h, x + 1.0, y);
                let left = median_of_5([
                    sample_bilinear(img, w, h, x - offs[0], y),
                    sample_bilinear(img, w, h, x - offs[1], y),
                    sample_bilinear(img, w, h, x - offs[2], y),
                    sample_bilinear(img, w, h, x - offs[3], y),
                    sample_bilinear(img, w, h, x - offs[4], y),
                ]);
                let right = median_of_5([
                    sample_bilinear(img, w, h, x + offs[0], y),
                    sample_bilinear(img, w, h, x + offs[1], y),
                    sample_bilinear(img, w, h, x + offs[2], y),
                    sample_bilinear(img, w, h, x + offs[3], y),
                    sample_bilinear(img, w, h, x + offs[4], y),
                ]);
                (0.25 * c0 + 0.5 * c1 + 0.25 * c2, left.min(right))
            }
            GutterAxis::Horizontal => {
                let xn = sn;
                let yn = -(a * xn + c) / b;
                let x = xn * (wf - 1.0);
                let y = yn * (hf - 1.0);
                if y - max_off < 1.0 || y + max_off >= hf - 2.0 {
                    continue;
                }
                let c0 = sample_bilinear(img, w, h, x, y - 1.0);
                let c1 = sample_bilinear(img, w, h, x, y);
                let c2 = sample_bilinear(img, w, h, x, y + 1.0);
                let up = median_of_5([
                    sample_bilinear(img, w, h, x, y - offs[0]),
                    sample_bilinear(img, w, h, x, y - offs[1]),
                    sample_bilinear(img, w, h, x, y - offs[2]),
                    sample_bilinear(img, w, h, x, y - offs[3]),
                    sample_bilinear(img, w, h, x, y - offs[4]),
                ]);
                let dn = median_of_5([
                    sample_bilinear(img, w, h, x, y + offs[0]),
                    sample_bilinear(img, w, h, x, y + offs[1]),
                    sample_bilinear(img, w, h, x, y + offs[2]),
                    sample_bilinear(img, w, h, x, y + offs[3]),
                    sample_bilinear(img, w, h, x, y + offs[4]),
                ]);
                (0.25 * c0 + 0.5 * c1 + 0.25 * c2, up.min(dn))
            }
        };

        let valley = flank_min - center;
        stations[valid_count] = (i, flank_min, valley, center);
        flank_mins[valid_count] = flank_min;
        valid_count += 1;
    }

    if valid_count < 16 {
        return false;
    }

    // Reference bright-paper luma (75th percentile of flank_min across the spine span).
    flank_mins[..valid_count].sort_by(|a, b| a.total_cmp(b));
    let paper_luma = flank_mins[(valid_count * 3) / 4];
    if paper_luma < 76.0 {
        return false;
    }
    let whitespace_floor = (paper_luma - 10.0).max(76.0);
    let shadow_floor = (paper_luma * 0.72).max(76.0);

    let mut ws_count = 0usize;
    let mut ws_dip_count = 0usize;
    let mut cur_run = 0usize;
    let mut max_run = 0usize;
    let mut third_dips = [0usize; 3];
    let mut start_margin_dips = 0usize;
    let mut end_margin_dips = 0usize;
    let mut center_vals = [0.0f32; SAMPLES];

    for &(idx, flank_min, valley, center) in &stations[..valid_count] {
        // Focus on inter-line whitespace stations where both flanks are bright paper
        // (and include smoothly shadowed paper stations that still exhibit a gutter dip),
        // excluding stations where dense printed text darkens the flanks.
        let is_paper_station = flank_min >= whitespace_floor
            || (flank_min >= shadow_floor && valley >= cfg.min_gutter_valley);
        if is_paper_station {
            center_vals[ws_count] = center;
            ws_count += 1;
            if valley >= cfg.min_gutter_valley {
                ws_dip_count += 1;
                cur_run += 1;
                if cur_run > max_run {
                    max_run = cur_run;
                }
                let third = ((idx * 3) / SAMPLES).min(2);
                third_dips[third] += 1;
                if idx < 2 {
                    start_margin_dips += 1;
                }
                if idx >= SAMPLES - 2 {
                    end_margin_dips += 1;
                }
            } else {
                cur_run = 0;
            }
        }
    }

    if ws_count < 8 {
        return false;
    }
    if let Some(max_std) = cfg.max_center_std
        && luma_std_dev(&center_vals[..ws_count]) > max_std
    {
        return false;
    }

    let ws_dip_frac = ws_dip_count as f32 / ws_count as f32;
    let thirds_covered = third_dips.iter().filter(|&&c| c >= 2).count();

    ws_dip_frac >= cfg.min_dip_frac
        && max_run >= cfg.min_max_run
        && thirds_covered >= cfg.min_thirds_covered
        && (!cfg.require_margin_dips || (start_margin_dips >= 1 && end_margin_dips >= 1))
}

/// Verifies that a candidate book spine exhibits sustained dark gutter shading across
/// inter-line whitespace along the vertical overlap of `left_q` and `right_q`.
/// Rejects single landscape sheets where dark center samples only occur on intermittent text rows.
fn has_continuous_spine_gutter(
    sp: SpineCandidate,
    left_q: ScannerQuad,
    right_q: ScannerQuad,
    img: &[f32],
    w: usize,
    h: usize,
) -> bool {
    let y_top = left_q.tr_y.max(right_q.tl_y).clamp(0.02, 0.90);
    let y_bot = left_q.br_y.min(right_q.bl_y).clamp(0.10, 0.98);
    has_continuous_gutter_along_axis(
        (sp.a, sp.b, sp.c),
        y_top,
        y_bot,
        img,
        w,
        h,
        SpineGutterConfig {
            axis: GutterAxis::Vertical,
            pad_frac: 0.08,
            min_gutter_valley: 5.0,
            max_center_std: None,
            min_dip_frac: 0.58,
            min_max_run: 4,
            min_thirds_covered: 2,
            require_margin_dips: false,
        },
    )
}

fn downsample_luma(
    src: &[u8],
    src_w: usize,
    src_h: usize,
    max_dim: usize,
) -> (Vec<f32>, usize, usize) {
    let mut out = Vec::new();
    let (dst_w, dst_h) = downsample_luma_into(src, src_w, src_h, max_dim, &mut out);
    (out, dst_w, dst_h)
}

fn downsample_luma_into(
    src: &[u8],
    src_w: usize,
    src_h: usize,
    max_dim: usize,
    out: &mut Vec<f32>,
) -> (usize, usize) {
    let long_edge = src_w.max(src_h);
    if long_edge <= max_dim {
        let n = src_w * src_h;
        if out.len() != n {
            out.resize(n, 0.0);
        }
        for (dst, &v) in out.iter_mut().zip(&src[..n]) {
            *dst = v as f32;
        }
        return (src_w, src_h);
    }
    let scale = max_dim as f32 / long_edge as f32;
    let dst_w = ((src_w as f32 * scale + 0.5) as usize).max(16);
    let dst_h = ((src_h as f32 * scale + 0.5) as usize).max(16);
    let n = dst_w * dst_h;
    if out.len() != n {
        out.resize(n, 0.0);
    }

    let sx_ratio = (src_w - 1) as f32 / (dst_w - 1).max(1) as f32;
    let sy_ratio = (src_h - 1) as f32 / (dst_h - 1).max(1) as f32;

    for y in 0..dst_h {
        let fy = y as f32 * sy_ratio;
        let y0 = (fy as usize).min(src_h - 1);
        let y1 = (y0 + 1).min(src_h - 1);
        let wy = fy - y0 as f32;
        let row0 = y0 * src_w;
        let row1 = y1 * src_w;
        let out_row = y * dst_w;

        for x in 0..dst_w {
            let fx = x as f32 * sx_ratio;
            let x0 = (fx as usize).min(src_w - 1);
            let x1 = (x0 + 1).min(src_w - 1);
            let wx = fx - x0 as f32;

            let v00 = src[row0 + x0] as f32;
            let v10 = src[row0 + x1] as f32;
            let v01 = src[row1 + x0] as f32;
            let v11 = src[row1 + x1] as f32;

            let top = v00 + (v10 - v00) * wx;
            let bot = v01 + (v11 - v01) * wx;
            out[out_row + x] = top + (bot - top) * wy;
        }
    }
    (dst_w, dst_h)
}

fn gaussian_blur_3x3(src: &[f32], w: usize, h: usize) -> Vec<f32> {
    let mut tmp = Vec::new();
    let mut dst = Vec::new();
    gaussian_blur_3x3_into(src, w, h, &mut tmp, &mut dst);
    dst
}

fn gaussian_blur_3x3_into(src: &[f32], w: usize, h: usize, tmp: &mut Vec<f32>, dst: &mut Vec<f32>) {
    let n = w * h;
    if tmp.len() != n {
        tmp.resize(n, 0.0);
    }
    if dst.len() != n {
        dst.resize(n, 0.0);
    }
    for y in 0..h {
        let row = y * w;
        for x in 0..w {
            let xm = x.saturating_sub(1);
            let xp = (x + 1).min(w - 1);
            tmp[row + x] = 0.25 * src[row + xm] + 0.5 * src[row + x] + 0.25 * src[row + xp];
        }
    }
    for y in 0..h {
        let ym = y.saturating_sub(1) * w;
        let yc = y * w;
        let yp = (y + 1).min(h - 1) * w;
        for x in 0..w {
            dst[yc + x] = 0.25 * tmp[ym + x] + 0.5 * tmp[yc + x] + 0.25 * tmp[yp + x];
        }
    }
}

#[inline]
fn zero_border_1px(buf: &mut [f32], w: usize, h: usize) {
    if w == 0 || h == 0 {
        return;
    }
    buf[..w].fill(0.0);
    if h > 1 {
        buf[(h - 1) * w..h * w].fill(0.0);
    }
    for y in 1..h.saturating_sub(1) {
        let row = y * w;
        buf[row] = 0.0;
        buf[row + w - 1] = 0.0;
    }
}

#[cfg(test)]
fn compute_gradients(img: &[f32], w: usize, h: usize) -> (Vec<f32>, Vec<f32>, Vec<f32>) {
    let mut gx = Vec::new();
    let mut gy = Vec::new();
    let mut mag = Vec::new();
    compute_gradients_into(img, w, h, &mut gx, &mut gy, &mut mag);
    (gx, gy, mag)
}

fn compute_gradients_into(
    img: &[f32],
    w: usize,
    h: usize,
    gx: &mut Vec<f32>,
    gy: &mut Vec<f32>,
    mag: &mut Vec<f32>,
) {
    let n = w * h;
    if gx.len() != n {
        gx.resize(n, 0.0);
    }
    if gy.len() != n {
        gy.resize(n, 0.0);
    }
    if mag.len() != n {
        mag.resize(n, 0.0);
    }
    zero_border_1px(gx, w, h);
    zero_border_1px(gy, w, h);
    zero_border_1px(mag, w, h);

    for y in 1..(h - 1) {
        let rm = (y - 1) * w;
        let rc = y * w;
        let rp = (y + 1) * w;
        for x in 1..(w - 1) {
            let dx = (-img[rm + x - 1] + img[rm + x + 1])
                + 2.0 * (-img[rc + x - 1] + img[rc + x + 1])
                + (-img[rp + x - 1] + img[rp + x + 1]);
            let dy = (-img[rm + x - 1] - 2.0 * img[rm + x] - img[rm + x + 1])
                + (img[rp + x - 1] + 2.0 * img[rp + x] + img[rp + x + 1]);
            let sx = dx * 0.125;
            let sy = dy * 0.125;
            gx[rc + x] = sx;
            gy[rc + x] = sy;
            mag[rc + x] = (sx * sx + sy * sy).sqrt();
        }
    }
}

fn adaptive_edge_thresholds(mag: &[f32], w: usize, h: usize) -> (f32, f32) {
    let mut hist = [0u32; 256];
    let mut count = 0u32;
    for y in 2..(h - 2) {
        let row = y * w;
        for x in 2..(w - 2) {
            let bin = (mag[row + x] + 0.5).clamp(0.0, 255.0) as usize;
            hist[bin] += 1;
            count += 1;
        }
    }
    if count == 0 {
        return (10.0, 4.5);
    }
    // Dense printed interior text and its blurred halos can occupy 30-50% of all pixels,
    // inflating an 86th-percentile threshold well above weak paper-to-desk boundaries
    // (~8-12 Sobel mag on low-contrast or shadowed sheets). Estimate the background/paper
    // noise floor from the median (50th percentile) so dense ink cannot inflate high_thresh.
    let target = (count as f32 * 0.50) as u32;
    let mut acc = 0u32;
    let mut p50 = 0.0f32;
    for (bin, &c) in hist.iter().enumerate() {
        acc += c;
        if acc >= target {
            p50 = bin as f32;
            break;
        }
    }
    let high = (p50 * 2.0).clamp(7.0, 16.0);
    let low = (high * 0.45).max(3.5);
    (high, low)
}

#[cfg(test)]
fn non_max_suppress(gx: &[f32], gy: &[f32], mag: &[f32], w: usize, h: usize) -> Vec<f32> {
    let mut out = Vec::new();
    non_max_suppress_into(gx, gy, mag, w, h, &mut out);
    out
}

fn non_max_suppress_into(
    gx: &[f32],
    gy: &[f32],
    mag: &[f32],
    w: usize,
    h: usize,
    out: &mut Vec<f32>,
) {
    let n = w * h;
    if out.len() != n {
        out.resize(n, 0.0);
    }
    zero_border_1px(out, w, h);
    for y in 1..(h - 1) {
        let row = y * w;
        for x in 1..(w - 1) {
            let idx = row + x;
            let m = mag[idx];
            if m < 3.5 {
                out[idx] = 0.0;
                continue;
            }
            let ax = gx[idx].abs();
            let ay = gy[idx].abs();
            let (m1, m2) = if ax > ay * 2.414 {
                (mag[idx - 1], mag[idx + 1])
            } else if ay > ax * 2.414 {
                (mag[idx - w], mag[idx + w])
            } else if gx[idx] * gy[idx] > 0.0 {
                (mag[idx - w - 1], mag[idx + w + 1])
            } else {
                (mag[idx - w + 1], mag[idx + w - 1])
            };
            out[idx] = if m >= m1 && m >= m2 { m } else { 0.0 };
        }
    }
}

#[cfg(test)]
fn extract_line_segments(
    gx: &[f32],
    gy: &[f32],
    nms: &[f32],
    w: usize,
    h: usize,
    high_thresh: f32,
    low_thresh: f32,
) -> Vec<BoundaryLine> {
    let mut visited = Vec::new();
    let mut vis_w = 0;
    let mut vis_h = 0;
    let mut generation = 0;
    let mut queue = Vec::new();
    let mut points = Vec::new();
    extract_line_segments_into(
        &EdgeGradientMap {
            gx,
            gy,
            nms,
            w,
            h,
            high_thresh,
            low_thresh,
        },
        LineSegmentScratch {
            visited: &mut visited,
            vis_w: &mut vis_w,
            vis_h: &mut vis_h,
            generation: &mut generation,
            queue: &mut queue,
            points: &mut points,
        },
    )
}

struct EdgeGradientMap<'a> {
    gx: &'a [f32],
    gy: &'a [f32],
    nms: &'a [f32],
    w: usize,
    h: usize,
    high_thresh: f32,
    low_thresh: f32,
}

struct LineSegmentScratch<'a> {
    visited: &'a mut Vec<u32>,
    vis_w: &'a mut usize,
    vis_h: &'a mut usize,
    generation: &'a mut u32,
    queue: &'a mut Vec<(u16, u16)>,
    points: &'a mut Vec<(f32, f32, f32)>,
}

fn extract_line_segments_into(
    edges: &EdgeGradientMap<'_>,
    scratch: LineSegmentScratch<'_>,
) -> Vec<BoundaryLine> {
    let EdgeGradientMap {
        gx,
        gy,
        nms,
        w,
        h,
        high_thresh,
        low_thresh,
    } = *edges;
    let LineSegmentScratch {
        visited,
        vis_w,
        vis_h,
        generation,
        queue,
        points,
    } = scratch;
    let n = w * h;
    if w > u16::MAX as usize || h > u16::MAX as usize {
        return Vec::new();
    }
    if *vis_w != w || *vis_h != h || visited.len() != n {
        visited.clear();
        visited.resize(n, 0);
        *vis_w = w;
        *vis_h = h;
        *generation = 1;
    } else if *generation == u32::MAX || *generation == 0 {
        visited.fill(0);
        *generation = 1;
    } else {
        *generation += 1;
    }
    let cur_gen = *generation;
    if queue.capacity() < 256 {
        queue.reserve(256 - queue.capacity());
    }
    if points.capacity() < 256 {
        points.reserve(256 - points.capacity());
    }
    let mut segments = Vec::new();

    let min_pixels = ((w.min(h) as f32 * 0.075) as usize).max(7);
    let cos_tol = (22.0f32).to_radians().cos();
    let inv_w = 1.0 / (w - 1).max(1) as f32;
    let inv_h = 1.0 / (h - 1).max(1) as f32;

    for y in 2..(h - 2) {
        let row = y * w;
        for x in 2..(w - 2) {
            let seed = row + x;
            if visited[seed] == cur_gen || nms[seed] < high_thresh {
                continue;
            }

            let sm = nms[seed].max(1e-5);
            let mut sum_gx = gx[seed] / sm;
            let mut sum_gy = gy[seed] / sm;
            let mut mag_sum = sm;

            queue.clear();
            points.clear();
            queue.push((x as u16, y as u16));
            visited[seed] = cur_gen;

            let mut head = 0usize;
            while head < queue.len() {
                let (cx_u16, cy_u16) = queue[head];
                head += 1;
                let cx = cx_u16 as usize;
                let cy = cy_u16 as usize;
                let cur = cy * w + cx;
                points.push((cx as f32, cy as f32, nms[cur]));

                let norm = (sum_gx * sum_gx + sum_gy * sum_gy).sqrt().max(1e-5);
                let ref_gx = sum_gx / norm;
                let ref_gy = sum_gy / norm;

                let y0 = cy.saturating_sub(1).max(1);
                let y1 = (cy + 1).min(h - 2);
                let x0 = cx.saturating_sub(1).max(1);
                let x1 = (cx + 1).min(w - 2);

                for ny in y0..=y1 {
                    let nrow = ny * w;
                    for nx in x0..=x1 {
                        let nidx = nrow + nx;
                        if visited[nidx] == cur_gen || nms[nidx] < low_thresh {
                            continue;
                        }
                        let nm = nms[nidx].max(1e-5);
                        let dot = (gx[nidx] * ref_gx + gy[nidx] * ref_gy) / nm;
                        if dot >= cos_tol {
                            visited[nidx] = cur_gen;
                            queue.push((nx as u16, ny as u16));
                            sum_gx += gx[nidx] / nm;
                            sum_gy += gy[nidx] / nm;
                            mag_sum += nm;
                        }
                    }
                }
            }

            if points.len() < min_pixels {
                continue;
            }

            // Weighted PCA line fit in pixel space.
            let mut w_sum = 0.0f32;
            let mut mx = 0.0f32;
            let mut my = 0.0f32;
            for &(px, py, pm) in points.iter() {
                w_sum += pm;
                mx += px * pm;
                my += py * pm;
            }
            if w_sum <= 1e-5 {
                continue;
            }
            mx /= w_sum;
            my /= w_sum;

            let mut cxx = 0.0f32;
            let mut cxy = 0.0f32;
            let mut cyy = 0.0f32;
            for &(px, py, pm) in points.iter() {
                let dx = px - mx;
                let dy = py - my;
                cxx += pm * dx * dx;
                cxy += pm * dx * dy;
                cyy += pm * dy * dy;
            }
            cxx /= w_sum;
            cxy /= w_sum;
            cyy /= w_sum;

            let trace = cxx + cyy;
            let diff = cxx - cyy;
            let disc = (diff * diff + 4.0 * cxy * cxy).sqrt();
            let lambda1 = 0.5 * (trace + disc);
            let lambda2 = 0.5 * (trace - disc).max(0.0);

            // Reject non-linear blobs / textured clusters, allowing gently bowed long page borders.
            let rms_perp = lambda2.sqrt();
            if rms_perp > 2.9 || lambda1 < 6.0 {
                continue;
            }

            let (tx_px, ty_px) = if cxy.abs() > 1e-6 {
                let vx = lambda1 - cyy;
                let vy = cxy;
                let vn = (vx * vx + vy * vy).sqrt().max(1e-6);
                (vx / vn, vy / vn)
            } else if cxx >= cyy {
                (1.0, 0.0)
            } else {
                (0.0, 1.0)
            };

            let mut t_min = f32::MAX;
            let mut t_max = f32::MIN;
            for &(px, py, _) in points.iter() {
                let t = (px - mx) * tx_px + (py - my) * ty_px;
                if t < t_min {
                    t_min = t;
                }
                if t > t_max {
                    t_max = t;
                }
            }
            let span_px = t_max - t_min;
            if span_px < (w.min(h) as f32 * 0.085) {
                continue;
            }

            // Convert endpoints & line equation to normalized [0, 1] space.
            let p0x = (mx + t_min * tx_px) * inv_w;
            let p0y = (my + t_min * ty_px) * inv_h;
            let p1x = (mx + t_max * tx_px) * inv_w;
            let p1y = (my + t_max * ty_px) * inv_h;
            let dnx = p1x - p0x;
            let dny = p1y - p0y;
            let len_norm = (dnx * dnx + dny * dny).sqrt();
            if len_norm < 0.07 {
                continue;
            }
            let tx = dnx / len_norm;
            let ty = dny / len_norm;
            let (a, b) = (-ty, tx);
            let nmx = mx * inv_w;
            let nmy = my * inv_h;
            let c = -(a * nmx + b * nmy);

            let mean_mag = mag_sum / points.len() as f32;
            let strength = len_norm * (mean_mag / high_thresh.max(1.0)).clamp(0.5, 1.8);

            segments.push(BoundaryLine {
                a,
                b,
                c,
                mx: nmx,
                my: nmy,
                tx,
                ty,
                strength,
                is_virtual: false,
            });
        }
    }

    segments
}

fn merge_collinear_lines(segments: &[BoundaryLine]) -> Vec<BoundaryLine> {
    if segments.is_empty() {
        return Vec::new();
    }
    let mut sorted = segments.to_vec();
    sorted.sort_by(|a, b| b.strength.total_cmp(&a.strength));
    sorted.truncate(220);

    let mut used = vec![false; sorted.len()];
    let mut merged = Vec::new();
    let cos_merge = (7.5f32).to_radians().cos();

    for i in 0..sorted.len() {
        if used[i] {
            continue;
        }
        used[i] = true;
        let base = sorted[i];
        let mut total_w = base.strength;
        let mut mx = base.mx * base.strength;
        let mut my = base.my * base.strength;
        let mut tx = base.tx * base.strength;
        let mut ty = base.ty * base.strength;

        for j in (i + 1)..sorted.len() {
            if used[j] {
                continue;
            }
            let cand = sorted[j];
            let dot = base.tx * cand.tx + base.ty * cand.ty;
            if dot.abs() < cos_merge {
                continue;
            }
            let dist = (base.a * cand.mx + base.b * cand.my + base.c).abs();
            if dist > 0.024 {
                continue;
            }
            used[j] = true;
            let sign = if dot >= 0.0 { 1.0 } else { -1.0 };
            total_w += cand.strength;
            mx += cand.mx * cand.strength;
            my += cand.my * cand.strength;
            tx += sign * cand.tx * cand.strength;
            ty += sign * cand.ty * cand.strength;
        }

        let t_norm = (tx * tx + ty * ty).sqrt().max(1e-6);
        let ftx = tx / t_norm;
        let fty = ty / t_norm;
        let fmx = mx / total_w;
        let fmy = my / total_w;
        let a = -fty;
        let b = ftx;
        let c = -(a * fmx + b * fmy);

        merged.push(BoundaryLine {
            a,
            b,
            c,
            mx: fmx,
            my: fmy,
            tx: ftx,
            ty: fty,
            strength: total_w,
            is_virtual: false,
        });
    }

    merged.sort_by(|a, b| b.strength.total_cmp(&a.strength));
    merged
}

/// Computes the physical pixel-space width-to-height aspect ratio of a normalized quad.
fn quad_phys_aspect(q: ScannerQuad, w: usize, h: usize) -> f32 {
    let wf = w.max(1) as f32;
    let hf = h.max(1) as f32;
    let top_w = ((q.tr_x - q.tl_x) * wf).hypot((q.tr_y - q.tl_y) * hf);
    let bot_w = ((q.br_x - q.bl_x) * wf).hypot((q.br_y - q.bl_y) * hf);
    let left_h = ((q.bl_x - q.tl_x) * wf).hypot((q.bl_y - q.tl_y) * hf);
    let right_h = ((q.br_x - q.tr_x) * wf).hypot((q.br_y - q.tr_y) * hf);
    let pw = 0.5 * (top_w + bot_w);
    let ph = (0.5 * (left_h + right_h)).max(1.0);
    pw / ph
}

/// Precomputed per-pixel horizontal valley metrics on the unblurred working grid.
#[derive(Clone, Copy, Default)]
struct SpineCell {
    flank_min: f32,
    flank_max: f32,
    /// Smoothed 3-pixel horizontal center `0.25 * row[x-1] + 0.5 * row[x] + 0.25 * row[x+1]`.
    center: f32,
    /// `flank_min - center`.
    valley: f32,
}

/// Precomputed per-pixel horizontal valley-score map on the unblurred working grid.
///
/// Replaces repeated per-line bilinear sampling and flank sorting during coarse/fine
/// angled spine searches with O(1) lookups shared across all spans in the frame.
struct SpineValleyMap {
    w: usize,
    h: usize,
    min_x: usize,
    max_x: usize,
    cells: Vec<SpineCell>,
}

impl SpineValleyMap {
    fn build(img: &[f32], w: usize, h: usize) -> Self {
        let wf = w as f32;
        let offs = [
            (wf * 0.025).max(2.0),
            (wf * 0.042).max(3.5),
            (wf * 0.060).max(5.0),
            (wf * 0.078).max(6.5),
            (wf * 0.095).max(8.0),
        ];
        let off_parts: [(usize, f32); 5] = offs.map(|o| {
            let oi = o.floor() as usize;
            (oi, o - oi as f32)
        });
        let max_off_i = off_parts[4].0;
        let min_x = (max_off_i + 1).max(1);
        let max_x = w.saturating_sub(max_off_i + 2);

        let n = w * h;
        let mut cells = vec![SpineCell::default(); n];

        if min_x <= max_x {
            let (o0, f0) = off_parts[0];
            let (o1, f1) = off_parts[1];
            let (o2, f2) = off_parts[2];
            let (o3, f3) = off_parts[3];
            let (o4, f4) = off_parts[4];

            for y in 0..h {
                let row_off = y * w;
                let row = &img[row_off..row_off + w];
                let cell_row = &mut cells[row_off..row_off + w];

                for x in min_x..=max_x {
                    let c = 0.25 * row[x - 1] + 0.5 * row[x] + 0.25 * row[x + 1];

                    let l0 = row[x - o0] + (row[x - o0 - 1] - row[x - o0]) * f0;
                    let l1 = row[x - o1] + (row[x - o1 - 1] - row[x - o1]) * f1;
                    let l2 = row[x - o2] + (row[x - o2 - 1] - row[x - o2]) * f2;
                    let l3 = row[x - o3] + (row[x - o3 - 1] - row[x - o3]) * f3;
                    let l4 = row[x - o4] + (row[x - o4 - 1] - row[x - o4]) * f4;
                    let left = median_of_5([l0, l1, l2, l3, l4]);

                    let r0 = row[x + o0] + (row[x + o0 + 1] - row[x + o0]) * f0;
                    let r1 = row[x + o1] + (row[x + o1 + 1] - row[x + o1]) * f1;
                    let r2 = row[x + o2] + (row[x + o2 + 1] - row[x + o2]) * f2;
                    let r3 = row[x + o3] + (row[x + o3 + 1] - row[x + o3]) * f3;
                    let r4 = row[x + o4] + (row[x + o4 + 1] - row[x + o4]) * f4;
                    let right = median_of_5([r0, r1, r2, r3, r4]);

                    let flank_min = left.min(right);
                    let flank_max = left.max(right);
                    cell_row[x] = SpineCell {
                        flank_min,
                        flank_max,
                        center: c,
                        valley: flank_min - c,
                    };
                }
            }
        }

        Self {
            w,
            h,
            min_x,
            max_x,
            cells,
        }
    }
}

const HORIZ_SPINE_SAMPLES: usize = 24;

/// Precomputed vertical valley-score map for sideways horizontal book-spine creases,
/// scoped to the `24` sampled columns and central vertical band (including `±15 deg` tilt margin)
/// of an eligible tall quad (`0.36 <= W/H <= 0.85`).
struct HorizontalSpineValleyMap {
    w: usize,
    h: usize,
    y_band_min: usize,
    y_band_max: usize,
    band_h: usize,
    cells: Vec<SpineCell>,
}

impl HorizontalSpineValleyMap {
    fn build_for_quad(
        grid: LumaGrid<'_>,
        x_span: (f32, f32),
        yi_span: (i32, i32),
        min_valley: f32,
    ) -> Option<Self> {
        let LumaGrid { img, w, h } = grid;
        let (xs, xe) = x_span;
        let (yi_start, yi_end) = yi_span;
        if w < 2 || h < 2 {
            return None;
        }
        let wf_m1 = (w - 1) as f32;
        let hf = h as f32;
        let hf_m1 = (h - 1) as f32;
        let offs = [
            (hf * 0.025).max(2.0),
            (hf * 0.042).max(3.5),
            (hf * 0.060).max(5.0),
            (hf * 0.078).max(6.5),
            (hf * 0.095).max(8.0),
        ];
        let off_parts: [(usize, f32); 5] = offs.map(|o| {
            let oi = o.floor() as usize;
            (oi, o - oi as f32)
        });
        let max_off_i = off_parts[4].0;
        let min_y = (max_off_i + 1).max(1);
        let max_y = h.saturating_sub(max_off_i + 2);
        if min_y > max_y {
            return None;
        }

        let xspan = (xe - xs).max(0.18);
        let dx = (xspan / (HORIZ_SPINE_SAMPLES - 1) as f32) * wf_m1;
        let mut col_xs = [0usize; HORIZ_SPINE_SAMPLES];
        let mut x = xs * wf_m1;
        let mut max_abs_dx = 0.0f32;
        for ix_slot in &mut col_xs {
            max_abs_dx = max_abs_dx.max((x - 0.5 * wf_m1).abs());
            *ix_slot = ((x + 0.5) as usize).min(w - 1);
            x += dx;
        }

        let max_tan = (15.0f32).to_radians().tan();
        let y_margin = max_abs_dx * max_tan + 2.0;
        let y_lo_px = (yi_start as f32 / 65.0) * hf_m1 - y_margin;
        let y_hi_px = (yi_end as f32 / 65.0) * hf_m1 + y_margin;
        let y_band_min = (y_lo_px.floor() as isize).max(min_y as isize) as usize;
        let y_band_max = (y_hi_px.ceil() as isize).min(max_y as isize) as usize;
        if y_band_min > y_band_max {
            return None;
        }

        let band_h = y_band_max - y_band_min + 1;
        let (o0, f0) = off_parts[0];
        let (o1, f1) = off_parts[1];
        let (o2, f2) = off_parts[2];
        let (o3, f3) = off_parts[3];
        let (o4, f4) = off_parts[4];

        let mut cells = vec![SpineCell::default(); HORIZ_SPINE_SAMPLES * band_h];
        let mut qualifying_cols = 0usize;

        for (col_idx, &ix) in col_xs.iter().enumerate() {
            let col_base = col_idx * band_h;
            let mut col_has_dip = false;
            for y in y_band_min..=y_band_max {
                let c = 0.25 * img[(y - 1) * w + ix]
                    + 0.5 * img[y * w + ix]
                    + 0.25 * img[(y + 1) * w + ix];
                let up = median_of_5([
                    {
                        let a = img[(y - o0) * w + ix];
                        a + (img[(y - o0 - 1) * w + ix] - a) * f0
                    },
                    {
                        let a = img[(y - o1) * w + ix];
                        a + (img[(y - o1 - 1) * w + ix] - a) * f1
                    },
                    {
                        let a = img[(y - o2) * w + ix];
                        a + (img[(y - o2 - 1) * w + ix] - a) * f2
                    },
                    {
                        let a = img[(y - o3) * w + ix];
                        a + (img[(y - o3 - 1) * w + ix] - a) * f3
                    },
                    {
                        let a = img[(y - o4) * w + ix];
                        a + (img[(y - o4 - 1) * w + ix] - a) * f4
                    },
                ]);
                let dn = median_of_5([
                    {
                        let a = img[(y + o0) * w + ix];
                        a + (img[(y + o0 + 1) * w + ix] - a) * f0
                    },
                    {
                        let a = img[(y + o1) * w + ix];
                        a + (img[(y + o1 + 1) * w + ix] - a) * f1
                    },
                    {
                        let a = img[(y + o2) * w + ix];
                        a + (img[(y + o2 + 1) * w + ix] - a) * f2
                    },
                    {
                        let a = img[(y + o3) * w + ix];
                        a + (img[(y + o3 + 1) * w + ix] - a) * f3
                    },
                    {
                        let a = img[(y + o4) * w + ix];
                        a + (img[(y + o4 + 1) * w + ix] - a) * f4
                    },
                ]);
                let flank_min = up.min(dn);
                let flank_max = up.max(dn);
                let valley = flank_min - c;
                if flank_min >= 76.0 && flank_max >= 88.0 && valley >= min_valley {
                    col_has_dip = true;
                }
                cells[col_base + (y - y_band_min)] = SpineCell {
                    flank_min,
                    flank_max,
                    center: c,
                    valley,
                };
            }
            if col_has_dip {
                qualifying_cols += 1;
            }
            if qualifying_cols + (HORIZ_SPINE_SAMPLES - 1 - col_idx) < 8 {
                return None;
            }
        }

        Some(Self {
            w,
            h,
            y_band_min,
            y_band_max,
            band_h,
            cells,
        })
    }
}

/// Scans angled near-vertical lines (`±25°`) for a continuous book-spine shadow valley
/// flanked by bright paper on both sides.
fn detect_angled_spine_in_span(
    map: &SpineValleyMap,
    y_start: f32,
    y_end: f32,
) -> Option<SpineCandidate> {
    detect_angled_spine_in_span_ext(map, (y_start, y_end), (0.08, 0.92), 7.5, 0.45, 0.46)
}

fn detect_angled_spine_in_span_ext(
    map: &SpineValleyMap,
    y_span: (f32, f32),
    x_span: (f32, f32),
    min_valley: f32,
    min_score: f32,
    min_vfrac: f32,
) -> Option<SpineCandidate> {
    let (y_start, y_end) = y_span;
    let (x_min, x_max) = x_span;
    let w = map.w;
    let h = map.h;

    // Stage 1 (Coarse): 11 angles (-25°..+25°, step 5°), ~28 lateral positions (step 2/65),
    // evaluated with 13 vertical samples. Keep top 3 distinct peaks for local refinement.
    const MAX_PEAKS: usize = 3;
    let mut peaks: [(f32, f32, f32); MAX_PEAKS] = [(0.0, 0.0, 0.0); MAX_PEAKS]; // (score, x0, deg)
    let mut peak_count = 0usize;

    let xi_start = ((x_min * 65.0).floor() as i32).clamp(4, 60);
    let xi_end = ((x_max * 65.0).ceil() as i32).clamp(xi_start, 61);
    for deg_i in -5..=5 {
        let deg = deg_i as f32 * 5.0;
        let tan_theta = deg.to_radians().tan();
        let mut xi = xi_start;
        while xi <= xi_end {
            let x0 = xi as f32 / 65.0;
            let (score, _) =
                eval_spine_line_n::<13>(map, x0, tan_theta, y_start, y_end, min_valley);
            if score > 0.18 {
                // Merge into an existing nearby peak if close in (x0, deg), else insert top-K.
                let mut merged = false;
                for p in &mut peaks[..peak_count] {
                    if (p.1 - x0).abs() <= 0.045 && (p.2 - deg).abs() <= 6.0 {
                        if score > p.0 {
                            *p = (score, x0, deg);
                        }
                        merged = true;
                        break;
                    }
                }
                if !merged {
                    if peak_count < MAX_PEAKS {
                        peaks[peak_count] = (score, x0, deg);
                        peak_count += 1;
                    } else {
                        let mut min_idx = 0usize;
                        for k in 1..MAX_PEAKS {
                            if peaks[k].0 < peaks[min_idx].0 {
                                min_idx = k;
                            }
                        }
                        if score > peaks[min_idx].0 {
                            peaks[min_idx] = (score, x0, deg);
                        }
                    }
                }
            }
            xi += 2;
        }
    }

    if peak_count == 0 {
        return None;
    }

    // Stage 2 (Medium refinement around top-K coarse peaks with full 26 samples).
    let mut best_med: Option<(SpineCandidate, f32)> = None;
    let x_lo = x_min.max(0.06);
    let x_hi = x_max.min(0.94);

    for &(_, px0, pdeg) in &peaks[..peak_count] {
        for d_deg in -2..=2 {
            let deg = (pdeg + d_deg as f32 * 1.5).clamp(-26.0, 26.0);
            let tan_theta = deg.to_radians().tan();
            for d_x in -3..=3 {
                let x0 = (px0 + d_x as f32 * 0.008).clamp(x_lo, x_hi);
                let (score, vfrac) =
                    eval_spine_line(map, x0, tan_theta, y_start, y_end, min_valley);
                if score > best_med.map_or(0.0, |b| b.0.score) {
                    best_med = Some((make_spine_candidate(x0, tan_theta, w, h, score, vfrac), deg));
                }
            }
        }
    }

    let (mut refined, med_deg) = best_med?;
    if refined.score < (min_score - 0.08).max(0.24) {
        return None;
    }

    // Stage 3 (Fine local refinement: ±1.5° in 0.5° steps, ±0.012 in 0.004 steps).
    let base_x0 = refined.x0;
    for d_deg in -3..=3 {
        let deg = (med_deg + d_deg as f32 * 0.5).clamp(-26.0, 26.0);
        let tan_theta = deg.to_radians().tan();
        for d_x in -3..=3 {
            let x0 = (base_x0 + d_x as f32 * 0.004).clamp(x_lo, x_hi);
            let (score, vfrac) = eval_spine_line(map, x0, tan_theta, y_start, y_end, min_valley);
            if score > refined.score {
                refined = make_spine_candidate(x0, tan_theta, w, h, score, vfrac);
            }
        }
    }

    if refined.score >= min_score && refined.valley_fraction >= min_vfrac {
        Some(refined)
    } else {
        None
    }
}

/// Returns the 2nd-highest value among 5 samples (80th-percentile paper brightness) using
/// a branchless 5-element selection network.
#[cfg(test)]
#[inline(always)]
fn p80_of_5(a: [f32; 5]) -> f32 {
    let m1 = a[0].max(a[1]);
    let m2 = a[0].min(a[1]);
    let t = m1.min(a[2]);
    let m1 = m1.max(a[2]);
    let m2 = m2.max(t);
    let t = m1.min(a[3]);
    let m1 = m1.max(a[3]);
    let m2 = m2.max(t);
    let t = m1.min(a[4]);
    m2.max(t)
}

/// Returns the median value among 5 samples (50th-percentile paper brightness) using
/// a branchless 10-op selection network, preventing pixel noise and isolated character
/// strokes from inflating flank brightness.
#[inline(always)]
fn median_of_5(a: [f32; 5]) -> f32 {
    let lo0 = a[0].min(a[1]);
    let hi0 = a[0].max(a[1]);
    let lo1 = a[2].min(a[3]);
    let hi1 = a[2].max(a[3]);
    // min(lo0, lo1) is the minimum of 4 (cannot be median); max(hi0, hi1) is the maximum of 4 (cannot be median).
    let u = lo0.max(lo1);
    let v = hi0.min(hi1);
    let lo = u.min(v);
    let hi = u.max(v);
    hi.min(lo.max(a[4]))
}

#[inline]
fn eval_spine_line(
    map: &SpineValleyMap,
    x0_norm: f32,
    tan_theta: f32,
    y_start: f32,
    y_end: f32,
    min_valley: f32,
) -> (f32, f32) {
    eval_spine_line_n::<26>(map, x0_norm, tan_theta, y_start, y_end, min_valley)
}

fn score_spine_cells<const SAMPLES: usize>(
    cells: &[SpineCell],
    flank_mins: &mut [f32],
    min_valley: f32,
    paper_min_luma: f32,
    min_valid: usize,
    min_paper: usize,
    min_dips: usize,
) -> (f32, f32) {
    let valid_count = cells.len();
    if valid_count < min_valid {
        return (0.0, 0.0);
    }

    // Estimate reference paper luma (75th percentile of flank_min) so dense printed text rows
    // on the flanks do not dilute the spine valley fraction across inter-line paper rows.
    flank_mins[..valid_count].sort_by(|a, b| a.total_cmp(b));
    let paper_luma = flank_mins[(valid_count * 3) / 4];
    if paper_luma < paper_min_luma {
        return (0.0, 0.0);
    }
    let paper_floor = (paper_luma * 0.72).max(paper_min_luma);

    let mut paper_count = 0usize;
    let mut dip_count = 0usize;
    let mut valley_sum = 0.0f32;
    let mut center_vals = [0.0f32; SAMPLES];
    let mut center_count = 0usize;

    for &cell in cells {
        // True book spine: bright paper on BOTH flanks and a consistent crease between them.
        // Only accumulate center_vals on on-paper dip samples (never off-paper dark desk samples)
        // so dark background margins do not inflate std_c.
        if cell.flank_min >= paper_floor && cell.flank_max >= 88.0 {
            paper_count += 1;
            if cell.valley >= min_valley {
                dip_count += 1;
                valley_sum += cell.valley.min(75.0);
                if center_count < center_vals.len() {
                    center_vals[center_count] = cell.center;
                    center_count += 1;
                }
            }
        }
    }

    if paper_count < min_paper || dip_count < min_dips || center_count == 0 {
        return (0.0, 0.0);
    }

    let vfrac = dip_count as f32 / paper_count as f32;
    let mean_valley = valley_sum / dip_count as f32;

    let std_c = luma_std_dev(&center_vals[..center_count]);
    // Reject alternating dark-text / white-paper lines whose character/word gaps cause
    // high luma variance along the candidate line.
    if std_c > 42.0 {
        return (0.0, 0.0);
    }

    let continuity = (1.0 - (std_c / 48.0)).clamp(0.35, 1.0);
    let depth_score = ((mean_valley - (min_valley * 0.7)) / 36.0).clamp(0.0, 1.0);
    let score = (vfrac * 0.58 + depth_score * 0.30 + continuity * 0.12).clamp(0.0, 1.0);
    (score, vfrac)
}

fn eval_spine_line_n<const SAMPLES: usize>(
    map: &SpineValleyMap,
    x0_norm: f32,
    tan_theta: f32,
    y_start: f32,
    y_end: f32,
    min_valley: f32,
) -> (f32, f32) {
    let w = map.w;
    let h = map.h;
    let wf_m1 = (w - 1) as f32;
    let hf_m1 = (h - 1) as f32;
    let min_x_f = map.min_x as f32 - 0.5;
    let max_x_f = map.max_x as f32 + 0.499;
    let min_valid = (SAMPLES * 14).div_ceil(26);
    let min_paper = (SAMPLES * 8).div_ceil(26);
    let min_dips = (SAMPLES * 6).div_ceil(26);
    let span = (y_end - y_start).max(0.18);
    let dy = (span / (SAMPLES - 1) as f32) * hf_m1;
    let dx = dy * tan_theta;
    let mut y = y_start * hf_m1;
    let mut x = x0_norm * wf_m1 + (y - 0.5 * hf_m1) * tan_theta;

    let mut valid_rows = 0usize;
    let mut raw_dip_rows = 0usize;
    let mut row_data = [SpineCell::default(); SAMPLES];
    let mut flank_mins = [0.0f32; SAMPLES];

    for i in 0..SAMPLES {
        if x >= min_x_f && x <= max_x_f {
            let ix = (x + 0.5) as usize;
            let iy = ((y + 0.5) as usize).min(h - 1);
            let cell = map.cells[iy * w + ix];
            row_data[valid_rows] = cell;
            flank_mins[valid_rows] = cell.flank_min;
            valid_rows += 1;
            if cell.flank_min >= 72.0 && cell.flank_max >= 88.0 && cell.valley >= min_valley {
                raw_dip_rows += 1;
            }
        }
        // Early out if remaining samples cannot reach the minimum required dip count.
        if raw_dip_rows + (SAMPLES - 1 - i) < min_dips {
            return (0.0, 0.0);
        }
        y += dy;
        x += dx;
    }

    if raw_dip_rows < min_dips {
        return (0.0, 0.0);
    }
    score_spine_cells::<SAMPLES>(
        &row_data[..valid_rows],
        &mut flank_mins[..valid_rows],
        min_valley,
        72.0,
        min_valid,
        min_paper,
        min_dips,
    )
}

fn eval_horizontal_spine_line(
    map: &HorizontalSpineValleyMap,
    y0_norm: f32,
    tan_t: f32,
    x_start: f32,
    x_end: f32,
    min_valley: f32,
) -> (f32, f32) {
    const SAMPLES: usize = HORIZ_SPINE_SAMPLES;
    let wf_m1 = (map.w - 1) as f32;
    let hf_m1 = (map.h - 1) as f32;
    let min_y_f = map.y_band_min as f32 - 0.5;
    let max_y_f = map.y_band_max as f32 + 0.499;
    let xspan = (x_end - x_start).max(0.18);
    let dx = (xspan / (SAMPLES - 1) as f32) * wf_m1;
    let dy = dx * tan_t;
    let x0 = x_start * wf_m1;
    let mut y = y0_norm * hf_m1 + (x0 - 0.5 * wf_m1) * tan_t;

    let mut valid_cols = 0usize;
    let mut raw_dip_cols = 0usize;
    let mut col_data = [SpineCell::default(); SAMPLES];
    let mut flank_mins = [0.0f32; SAMPLES];

    for i in 0..SAMPLES {
        if y >= min_y_f && y <= max_y_f {
            let iy = ((y + 0.5) as usize).clamp(map.y_band_min, map.y_band_max);
            let cell = map.cells[i * map.band_h + (iy - map.y_band_min)];
            col_data[valid_cols] = cell;
            flank_mins[valid_cols] = cell.flank_min;
            valid_cols += 1;
            if cell.flank_min >= 76.0 && cell.flank_max >= 88.0 && cell.valley >= min_valley {
                raw_dip_cols += 1;
            }
        }
        if raw_dip_cols + (SAMPLES - 1 - i) < 8 {
            return (0.0, 0.0);
        }
        y += dy;
    }

    if raw_dip_cols < 8 {
        return (0.0, 0.0);
    }
    score_spine_cells::<SAMPLES>(
        &col_data[..valid_cols],
        &mut flank_mins[..valid_cols],
        min_valley,
        76.0,
        14,
        10,
        8,
    )
}

/// Verifies that a candidate horizontal book spine exhibits sustained dark gutter shading across
/// inter-line whitespace, page margins, and left/center/right thirds of the crease span.
/// Mirrors `has_continuous_spine_gutter` to reject printed text rows on US Legal / receipts.
fn has_continuous_horizontal_spine_gutter(
    line: (f32, f32, f32),
    top_q: ScannerQuad,
    bot_q: ScannerQuad,
    grid: LumaGrid<'_>,
) -> bool {
    let x_left = top_q.bl_x.max(bot_q.tl_x).clamp(0.02, 0.90);
    let x_right = top_q.br_x.min(bot_q.tr_x).clamp(0.10, 0.98);
    // Use a narrow 3% inset so both left and right page margins are sampled: a real horizontal
    // book binding crease extends edge-to-edge across margins, whereas printed text rows stop
    // at margins and have inter-word gaps.
    has_continuous_gutter_along_axis(
        line,
        x_left,
        x_right,
        grid.img,
        grid.w,
        grid.h,
        SpineGutterConfig {
            axis: GutterAxis::Horizontal,
            pad_frac: 0.03,
            min_gutter_valley: 6.0,
            max_center_std: Some(42.0),
            min_dip_frac: 0.72,
            min_max_run: 6,
            min_thirds_covered: 3,
            require_margin_dips: true,
        },
    )
}

/// Detects a horizontal book-spine valley across a tall sideways 2-page spread
/// (`0.36 <= W/H <= 0.85`), returning `(top_page_quad, bottom_page_quad, confidence)`.
fn detect_horizontal_double_page_spread(
    outer_q: ScannerQuad,
    grid: &[f32],
    grad: GradientGrid<'_>,
    high_thresh: f32,
) -> Option<(ScannerQuad, ScannerQuad, f32)> {
    let w = grad.w;
    let h = grad.h;
    let raw_luma = LumaGrid { img: grid, w, h };
    let min_x = outer_q.tl_x.min(outer_q.bl_x).clamp(0.03, 0.80);
    let max_x = outer_q.tr_x.max(outer_q.br_x).clamp(0.20, 0.97);
    let pad_x = (max_x - min_x) * 0.08;
    let xs = (min_x + pad_x).clamp(0.05, 0.80);
    let xe = (max_x - pad_x).clamp(0.20, 0.95);
    let min_y = outer_q.tl_y.min(outer_q.tr_y).clamp(0.0, 0.9);
    let max_y = outer_q.bl_y.max(outer_q.br_y).clamp(0.1, 1.0);
    let q_h = (max_y - min_y).max(0.25);
    let y_lo = (min_y + q_h * 0.34).clamp(0.25, 0.72);
    let y_hi = (min_y + q_h * 0.66).clamp(0.28, 0.75);

    let wf = w as f32;
    let hf = h as f32;
    let min_valley = 10.0f32;

    let mut best_y0 = 0.5f32;
    let mut best_tan = 0.0f32;
    let mut best_score = 0.0f32;
    let mut best_vfrac = 0.0f32;

    let yi_start = ((y_lo * 65.0).floor() as i32).clamp(16, 48);
    let yi_end = ((y_hi * 65.0).ceil() as i32).clamp(yi_start, 49);

    let hmap = HorizontalSpineValleyMap::build_for_quad(
        raw_luma,
        (xs, xe),
        (yi_start, yi_end),
        min_valley,
    )?;

    for deg_i in -6..=6 {
        let deg = deg_i as f32 * 2.5;
        let tan_t = deg.to_radians().tan();
        for yi in yi_start..=yi_end {
            let y0 = yi as f32 / 65.0;
            let (sc, vf) = eval_horizontal_spine_line(&hmap, y0, tan_t, xs, xe, min_valley);
            if sc > best_score {
                best_score = sc;
                best_vfrac = vf;
                best_y0 = y0;
                best_tan = tan_t;
            }
        }
    }

    if best_score < 0.55 || best_vfrac < 0.58 {
        return None;
    }

    // Build normalized horizontal line: -slope * nx + 1 * ny + (0.5 * slope - y0) = 0
    let slope_norm = best_tan * (wf / hf.max(1.0));
    let norm = (1.0 + slope_norm * slope_norm).sqrt();
    let a = -slope_norm / norm;
    let b = 1.0 / norm;
    let c = (0.5 * slope_norm - best_y0) / norm;

    let left_hit = intersect_segment_with_line(
        Vec2 {
            x: outer_q.tl_x,
            y: outer_q.tl_y,
        },
        Vec2 {
            x: outer_q.bl_x,
            y: outer_q.bl_y,
        },
        a,
        b,
        c,
    )?;
    let right_hit = intersect_segment_with_line(
        Vec2 {
            x: outer_q.tr_x,
            y: outer_q.tr_y,
        },
        Vec2 {
            x: outer_q.br_x,
            y: outer_q.br_y,
        },
        a,
        b,
        c,
    )?;

    let top_q = ScannerQuad {
        tl_x: outer_q.tl_x,
        tl_y: outer_q.tl_y,
        tr_x: outer_q.tr_x,
        tr_y: outer_q.tr_y,
        br_x: right_hit.x,
        br_y: right_hit.y,
        bl_x: left_hit.x,
        bl_y: left_hit.y,
    };
    let bot_q = ScannerQuad {
        tl_x: left_hit.x,
        tl_y: left_hit.y,
        tr_x: right_hit.x,
        tr_y: right_hit.y,
        br_x: outer_q.br_x,
        br_y: outer_q.br_y,
        bl_x: outer_q.bl_x,
        bl_y: outer_q.bl_y,
    };

    if !is_plausible_quad(top_q) || !is_plausible_quad(bot_q) {
        return None;
    }
    let ta = top_q.area();
    let ba = bot_q.area();
    if ta < 0.08 || ba < 0.08 || (ta.min(ba) / ta.max(ba).max(1e-5)) < 0.45 {
        return None;
    }
    // Verify both split halves have plausible landscape/book-page physical proportions.
    let top_aspect = quad_phys_aspect(top_q, w, h);
    let bot_aspect = quad_phys_aspect(bot_q, w, h);
    if !(0.65..=2.20).contains(&top_aspect) || !(0.65..=2.20).contains(&bot_aspect) {
        return None;
    }
    // Verify sustained dark gutter shading across inter-line whitespace and all 3 horizontal thirds.
    if !has_continuous_horizontal_spine_gutter((a, b, c), top_q, bot_q, raw_luma) {
        return None;
    }
    let horiz_ctx = QuadScoreContext {
        high_thresh,
        spine: None,
        ml_quad: None,
        ml_confidence: 0.0,
    };
    let (tsc, _, _) = score_candidate_quad(top_q, grad, horiz_ctx);
    let (bsc, _, _) = score_candidate_quad(bot_q, grad, horiz_ctx);
    if tsc < 0.30 || bsc < 0.30 {
        return None;
    }
    Some((top_q, bot_q, (0.5 * (tsc + bsc) + 0.04).clamp(0.0, 1.0)))
}

fn make_spine_candidate(
    x0: f32,
    tan_theta: f32,
    w: usize,
    h: usize,
    score: f32,
    valley_fraction: f32,
) -> SpineCandidate {
    // In pixel space: x - x0*w = (y - 0.5*h)*tan_theta
    // In normalized space: nx - x0 = (ny - 0.5) * tan_theta * (h / w)
    let slope_norm = tan_theta * (h as f32 / w.max(1) as f32);
    // Line: 1*nx - slope_norm*ny + (0.5*slope_norm - x0) = 0
    let norm = (1.0 + slope_norm * slope_norm).sqrt();
    let a = 1.0 / norm;
    let b = -slope_norm / norm;
    let c = (0.5 * slope_norm - x0) / norm;
    SpineCandidate {
        x0,
        a,
        b,
        c,
        score,
        valley_fraction,
    }
}

fn spine_signed_dist(sp: SpineCandidate, x: f32, y: f32) -> f32 {
    sp.a * x + sp.b * y + sp.c
}

fn clip_quad_to_spine(
    quad: ScannerQuad,
    sp: SpineCandidate,
    img: &[f32],
    w: usize,
    h: usize,
) -> Option<ScannerQuad> {
    let (left_half, right_half) = split_quad_at_spine(quad, sp, 0.05)?;

    // Prefer whichever half contains the frame center (0.5, 0.5) and has larger area / brighter paper.
    let left_area = left_half.area();
    let right_area = right_half.area();
    let center_side = spine_signed_dist(sp, 0.5, 0.5);
    let choose_right = if center_side.abs() > 0.04 {
        center_side > 0.0
    } else if (right_area - left_area).abs() > 0.05 {
        right_area > left_area
    } else {
        quad_luma_stats::<5>(right_half, img, w, h, false).0
            >= quad_luma_stats::<5>(left_half, img, w, h, false).0
    };

    Some(if choose_right { right_half } else { left_half })
}

#[derive(Debug, Clone, Copy)]
struct IndexedLineQuad {
    quad: ScannerQuad,
    top_idx: usize,
    bottom_idx: usize,
    left_idx: usize,
    right_idx: usize,
}

struct LineQuadBundle {
    tops: Vec<BoundaryLine>,
    bottoms: Vec<BoundaryLine>,
    lefts: Vec<BoundaryLine>,
    rights: Vec<BoundaryLine>,
    quads: Vec<IndexedLineQuad>,
}

fn assemble_line_quads(lines: &[BoundaryLine], spine: Option<SpineCandidate>) -> LineQuadBundle {
    let mut tops: Vec<BoundaryLine> = Vec::new();
    let mut bottoms: Vec<BoundaryLine> = Vec::new();
    let mut lefts: Vec<BoundaryLine> = Vec::new();
    let mut rights: Vec<BoundaryLine> = Vec::new();

    for &ln in lines {
        let is_horiz = ln.ty.abs() < 0.50; // within ±30° of horizontal
        let is_vert = ln.tx.abs() < 0.50; // within ±30° of vertical

        if is_horiz {
            if ln.my < 0.52 {
                tops.push(ln);
            }
            if ln.my > 0.48 {
                bottoms.push(ln);
            }
        }
        if is_vert {
            if ln.mx < 0.52 {
                lefts.push(ln);
            }
            if ln.mx > 0.48 {
                rights.push(ln);
            }
        }
    }

    // Inject detected angled book spine as a top-priority vertical boundary candidate.
    if let Some(sp) = spine {
        let sp_line = BoundaryLine {
            a: sp.a,
            b: sp.b,
            c: sp.c,
            mx: sp.x0,
            my: 0.5,
            tx: sp.b,
            ty: -sp.a,
            strength: 10.0 + sp.score * 5.0,
            is_virtual: false,
        };
        if sp.x0 <= 0.58 {
            lefts.push(sp_line);
        }
        if sp.x0 >= 0.42 {
            rights.push(sp_line);
        }
    }

    // Sort each bucket and keep top 4 real lines (preserving the outermost line so dense
    // interior text lines cannot crowd out weaker outer paper borders) + 1 virtual frame-edge
    // fallback line (enables close-up book pages filling 80-98% of the frame to form quads).
    let sort_trim = |v: &mut Vec<BoundaryLine>, want_min: bool, use_y: bool| {
        v.sort_by(|a, b| b.strength.total_cmp(&a.strength));
        if v.len() > 4 {
            let coord = |ln: &BoundaryLine| if use_y { ln.my } else { ln.mx };
            let outer_idx = v[4..]
                .iter()
                .enumerate()
                .filter(|(_, ln)| !ln.is_virtual && ln.strength >= 0.12)
                .min_by(|(_, a), (_, b)| {
                    let va = coord(a);
                    let vb = coord(b);
                    if want_min {
                        va.total_cmp(&vb)
                    } else {
                        vb.total_cmp(&va)
                    }
                })
                .map(|(i, _)| i + 4);
            if let Some(idx) = outer_idx {
                let cand_pos = coord(&v[idx]);
                let top4_has_more_outer = v[..4].iter().any(|ln| {
                    !ln.is_virtual
                        && ln.strength >= 0.12
                        && if want_min {
                            coord(ln) <= cand_pos
                        } else {
                            coord(ln) >= cand_pos
                        }
                });
                if !top4_has_more_outer {
                    v.swap(3, idx);
                }
            }
            v.truncate(4);
        }
    };
    sort_trim(&mut tops, true, true);
    sort_trim(&mut bottoms, false, true);
    sort_trim(&mut lefts, true, false);
    sort_trim(&mut rights, false, false);

    tops.push(BoundaryLine {
        a: 0.0,
        b: 1.0,
        c: -0.015,
        mx: 0.5,
        my: 0.015,
        tx: 1.0,
        ty: 0.0,
        strength: 0.05,
        is_virtual: true,
    });
    bottoms.push(BoundaryLine {
        a: 0.0,
        b: 1.0,
        c: -0.985,
        mx: 0.5,
        my: 0.985,
        tx: 1.0,
        ty: 0.0,
        strength: 0.05,
        is_virtual: true,
    });
    lefts.push(BoundaryLine {
        a: 1.0,
        b: 0.0,
        c: -0.015,
        mx: 0.015,
        my: 0.5,
        tx: 0.0,
        ty: 1.0,
        strength: 0.05,
        is_virtual: true,
    });
    rights.push(BoundaryLine {
        a: 1.0,
        b: 0.0,
        c: -0.985,
        mx: 0.985,
        my: 0.5,
        tx: 0.0,
        ty: 1.0,
        strength: 0.05,
        is_virtual: true,
    });

    let mut out = Vec::with_capacity(96);
    for (ti, t) in tops.iter().enumerate() {
        for (bi, b) in bottoms.iter().enumerate() {
            // Opposite edges should not be wildly non-parallel (> 32° apart).
            if (t.tx * b.tx + t.ty * b.ty).abs() < 0.84 {
                continue;
            }
            for (li, l) in lefts.iter().enumerate() {
                for (ri, r) in rights.iter().enumerate() {
                    // Reject all-virtual full-frame quad (require at least 2 real edges).
                    let real_count = (!t.is_virtual as u8)
                        + (!b.is_virtual as u8)
                        + (!l.is_virtual as u8)
                        + (!r.is_virtual as u8);
                    if real_count < 2 {
                        continue;
                    }
                    if (l.tx * r.tx + l.ty * r.ty).abs() < 0.84 {
                        continue;
                    }
                    let Some(tl) = intersect_lines(*t, *l) else {
                        continue;
                    };
                    let Some(tr) = intersect_lines(*t, *r) else {
                        continue;
                    };
                    let Some(br) = intersect_lines(*b, *r) else {
                        continue;
                    };
                    let Some(bl) = intersect_lines(*b, *l) else {
                        continue;
                    };

                    let q = ScannerQuad {
                        tl_x: tl.x,
                        tl_y: tl.y,
                        tr_x: tr.x,
                        tr_y: tr.y,
                        br_x: br.x,
                        br_y: br.y,
                        bl_x: bl.x,
                        bl_y: bl.y,
                    };
                    if is_plausible_quad(q) {
                        out.push(IndexedLineQuad {
                            quad: q,
                            top_idx: ti,
                            bottom_idx: bi,
                            left_idx: li,
                            right_idx: ri,
                        });
                    }
                }
            }
        }
    }
    LineQuadBundle {
        tops,
        bottoms,
        lefts,
        rights,
        quads: out,
    }
}

fn detect_paper_mask_quad_into(
    img: &[f32],
    w: usize,
    h: usize,
    mask: &mut Vec<u8>,
    quad_ws: &mut QuadSolveWorkspace,
) -> (Option<ScannerQuad>, Option<ScannerQuad>) {
    // Compare central brightness against outer border brightness using O(N) 256-bin histograms.
    let mut center_hist = [0u32; 256];
    let mut center_count = 0u32;
    let cx0 = w * 3 / 10;
    let cx1 = w * 7 / 10;
    let cy0 = h * 3 / 10;
    let cy1 = h * 7 / 10;
    for y in cy0..cy1 {
        let row = y * w;
        for x in cx0..cx1 {
            let bin = (img[row + x] + 0.5).clamp(0.0, 255.0) as usize;
            center_hist[bin] += 1;
            center_count += 1;
        }
    }
    let mut border_hist = [0u32; 256];
    let mut border_count = 0u32;
    let bx = (w / 16).max(2);
    let by = (h / 16).max(2);
    for y in 0..h {
        let row = y * w;
        if y < by || y >= h - by {
            for x in 0..w {
                let bin = (img[row + x] + 0.5).clamp(0.0, 255.0) as usize;
                border_hist[bin] += 1;
                border_count += 1;
            }
        } else {
            for x in 0..bx {
                let bin = (img[row + x] + 0.5).clamp(0.0, 255.0) as usize;
                border_hist[bin] += 1;
                border_count += 1;
            }
            for x in (w - bx)..w {
                let bin = (img[row + x] + 0.5).clamp(0.0, 255.0) as usize;
                border_hist[bin] += 1;
                border_count += 1;
            }
        }
    }
    if center_count < 16 || border_count < 16 {
        return (None, None);
    }

    let hist_percentile = |hist: &[u32; 256], target: u32| -> f32 {
        let mut acc = 0u32;
        for (bin, &c) in hist.iter().enumerate() {
            acc += c;
            if acc > target {
                return bin as f32;
            }
        }
        255.0
    };

    let center_p70 = hist_percentile(&center_hist, (center_count * 7) / 10);
    let border_p30 = hist_percentile(&border_hist, (border_count * 3) / 10);
    if center_p70 - border_p30 < 22.0 {
        return (None, None);
    }

    let thresh = border_p30 + (center_p70 - border_p30) * 0.48;
    let n = w * h;
    if mask.len() != n {
        mask.resize(n, 0);
    }
    for (dst, &v) in mask.iter_mut().zip(&img[..n]) {
        *dst = if v >= thresh { 255 } else { 0 };
    }
    // Single-pass 4-connected component solve that also bridges split dark-spine book masks
    // (up to 8 gap pixels on the 160 px working grid) without morphological closing or a second
    // BFS pass, while keeping the raw candidate so single sheets near bright desk clutter do not
    // regress.
    let (solved, bridged_solved) =
        solve_quad_from_mask_with_bridge_with_workspace(mask, w, h, quad_ws);
    let raw_quad = if solved.detected && solved.confidence >= 0.40 {
        Some(solved.quad)
    } else {
        None
    };

    let bridged_quad = bridged_solved.and_then(|closed_solved| {
        if closed_solved.detected
            && closed_solved.confidence >= 0.40
            && raw_quad.is_none_or(|rq| {
                quad_quantized_key(rq) != quad_quantized_key(closed_solved.quad)
                    && closed_solved.quad.area() > rq.area() * 1.15
            })
        {
            Some(closed_solved.quad)
        } else {
            None
        }
    });

    (raw_quad, bridged_quad)
}

#[inline]
fn median3(a: f32, b: f32, c: f32) -> f32 {
    a.max(b.min(c)).min(b.max(c))
}

#[inline(always)]
fn sample_band_median3_scaled(
    img: &[f32],
    w: usize,
    (wf, hf): (f32, f32),
    (base_x, base_y): (f32, f32),
    (step_x, step_y): (f32, f32),
    offs: [f32; 3],
) -> Option<f32> {
    let max_x = wf - 1.0;
    let max_y = hf - 1.0;
    let mut vals = [0.0f32; 3];
    let mut n = 0usize;
    for &off in &offs {
        let sx = base_x + step_x * off;
        let sy = base_y + step_y * off;
        if sx >= 1.0 && sx < max_x && sy >= 1.0 && sy < max_y {
            vals[n] = sample_bilinear_inbounds(img, w, sx, sy);
            n += 1;
        }
    }
    match n {
        3 => Some(median3(vals[0], vals[1], vals[2])),
        2 => Some(0.5 * (vals[0] + vals[1])),
        1 => Some(vals[0]),
        _ => None,
    }
}

#[inline]
fn sample_band_median3(
    img: &[f32],
    (w, h): (usize, usize),
    (px, py): (f32, f32),
    (nx, ny): (f32, f32),
    offs: [f32; 3],
) -> Option<f32> {
    let wf = (w - 1).max(1) as f32;
    let hf = (h - 1).max(1) as f32;
    sample_band_median3_scaled(
        img,
        w,
        (wf, hf),
        (px * wf, py * hf),
        (nx * wf, ny * hf),
        offs,
    )
}

fn quad_luma_stats<const N: usize>(
    q: ScannerQuad,
    img: &[f32],
    w: usize,
    h: usize,
    need_percentiles: bool,
) -> (f32, f32, f32) {
    if N == 0 {
        return (0.0, 0.0, 0.0);
    }
    let wf = (w - 1).max(1) as f32;
    let hf = (h - 1).max(1) as f32;
    let denom = (N + 1) as f32;
    let mut vals = [[0.0f32; N]; N];
    let mut sum = 0.0f32;
    for iv in 1..=N {
        let v = iv as f32 / denom;
        let lx = q.tl_x + (q.bl_x - q.tl_x) * v;
        let ly = q.tl_y + (q.bl_y - q.tl_y) * v;
        let rx = q.tr_x + (q.br_x - q.tr_x) * v;
        let ry = q.tr_y + (q.br_y - q.tr_y) * v;
        for iu in 1..=N {
            let u = iu as f32 / denom;
            let px = (lx + (rx - lx) * u).clamp(0.0, 1.0) * wf;
            let py = (ly + (ry - ly) * u).clamp(0.0, 1.0) * hf;
            let val = sample_bilinear(img, w, h, px, py);
            if need_percentiles {
                vals[iv - 1][iu - 1] = val;
            }
            sum += val;
        }
    }
    let total = (N * N) as f32;
    let mean = sum / total;
    if !need_percentiles {
        return (mean, 0.0, 0.0);
    }
    let flat = vals.as_flattened_mut();
    flat.sort_by(|a, b| a.total_cmp(b));
    let p25_idx = (N * N) / 4;
    let p75_idx = (3 * (N * N)) / 4;
    (mean, flat[p25_idx], flat[p75_idx])
}

#[derive(Debug, Clone, Copy, Default)]
struct EdgeSample {
    pos_grad: f32,
    neg_grad: f32,
    pos_opp: f32,
    neg_opp: f32,
    band_diff: f32,
    near_diff: f32,
    valid_band: bool,
    valid_near: bool,
}

const PROFILE_STATIONS: usize = 32;
const SCORE_SAMPLES: usize = 18;
const SCORE_N_SAMP: usize = SCORE_SAMPLES - 1;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum SideBucket {
    Top,
    Right,
    Bottom,
    Left,
}

/// Precomputed 1D edge-sample prefix-sum table along a single `BoundaryLine`.
///
/// Built once per boundary line (at most 16 real + 4 virtual lines per frame) and queried
/// in O(1) via prefix sums across all line-product candidate quads during Stage 6 coarse scoring.
struct LineEdgeProfile {
    u_start: f32,
    inv_span: f32,
    is_virtual: bool,
    prefix_band_diff: [f32; PROFILE_STATIONS + 1],
    prefix_valid_band: [u16; PROFILE_STATIONS + 1],
    prefix_near_diff: [f32; PROFILE_STATIONS + 1],
    prefix_valid_near: [u16; PROFILE_STATIONS + 1],
    prefix_pos_hit: [u16; PROFILE_STATIONS + 1],
    prefix_pos_grad: [f32; PROFILE_STATIONS + 1],
    prefix_neg_hit: [u16; PROFILE_STATIONS + 1],
    prefix_neg_grad: [f32; PROFILE_STATIONS + 1],
    border_luma: [f32; PROFILE_STATIONS],
}

impl LineEdgeProfile {
    #[inline]
    fn inward_normal(line: BoundaryLine, bucket: SideBucket) -> (f32, f32) {
        let norm = (line.a * line.a + line.b * line.b).sqrt().max(1e-6);
        let na = line.a / norm;
        let nb = line.b / norm;
        match bucket {
            // Top side (tl -> tr): inward normal points downward (ny > 0).
            SideBucket::Top => {
                if nb >= 0.0 {
                    (na, nb)
                } else {
                    (-na, -nb)
                }
            }
            // Bottom side (br -> bl): inward normal points upward (ny < 0).
            SideBucket::Bottom => {
                if nb <= 0.0 {
                    (na, nb)
                } else {
                    (-na, -nb)
                }
            }
            // Left side (bl -> tl): inward normal points rightward (nx > 0).
            SideBucket::Left => {
                if na >= 0.0 {
                    (na, nb)
                } else {
                    (-na, -nb)
                }
            }
            // Right side (tr -> br): inward normal points leftward (nx < 0).
            SideBucket::Right => {
                if na <= 0.0 {
                    (na, nb)
                } else {
                    (-na, -nb)
                }
            }
        }
    }

    fn build(
        line: BoundaryLine,
        bucket: SideBucket,
        grad: GradientGrid<'_>,
        high_thresh: f32,
    ) -> Self {
        let GradientGrid { img, w, h, .. } = grad;
        let wf = (w - 1).max(1) as f32;
        let hf = (h - 1).max(1) as f32;
        let is_horiz = matches!(bucket, SideBucket::Top | SideBucket::Bottom);

        let (u_start, u_end) = if is_horiz {
            let mut u0 = 0.0f32;
            let mut u1 = 1.0f32;
            if line.a.abs() > 1e-6 {
                let x_y0 = -line.c / line.a;
                let x_y1 = -(line.b + line.c) / line.a;
                u0 = u0.max(x_y0.min(x_y1));
                u1 = u1.min(x_y0.max(x_y1));
            }
            if u1 - u0 < 1e-3 { (0.0, 1.0) } else { (u0, u1) }
        } else {
            let mut u0 = 0.0f32;
            let mut u1 = 1.0f32;
            if line.b.abs() > 1e-6 {
                let y_x0 = -line.c / line.b;
                let y_x1 = -(line.a + line.c) / line.b;
                u0 = u0.max(y_x0.min(y_x1));
                u1 = u1.min(y_x0.max(y_x1));
            }
            if u1 - u0 < 1e-3 { (0.0, 1.0) } else { (u0, u1) }
        };

        let span = (u_end - u_start).max(1e-5);
        let inv_span = 1.0 / span;
        let inv_steps = 1.0 / (PROFILE_STATIONS - 1) as f32;

        let point_at = |u: f32| -> (f32, f32) {
            if is_horiz {
                let py = if line.b.abs() > 1e-6 {
                    -(line.a * u + line.c) / line.b
                } else {
                    line.my
                };
                (u, py)
            } else {
                let px = if line.a.abs() > 1e-6 {
                    -(line.b * u + line.c) / line.a
                } else {
                    line.mx
                };
                (px, u)
            }
        };

        let mut prefix_band_diff = [0.0f32; PROFILE_STATIONS + 1];
        let mut prefix_valid_band = [0u16; PROFILE_STATIONS + 1];
        let mut prefix_near_diff = [0.0f32; PROFILE_STATIONS + 1];
        let mut prefix_valid_near = [0u16; PROFILE_STATIONS + 1];
        let mut prefix_pos_hit = [0u16; PROFILE_STATIONS + 1];
        let mut prefix_pos_grad = [0.0f32; PROFILE_STATIONS + 1];
        let mut prefix_neg_hit = [0u16; PROFILE_STATIONS + 1];
        let mut prefix_neg_grad = [0.0f32; PROFILE_STATIONS + 1];
        let mut border_luma = [0.0f32; PROFILE_STATIONS];

        if line.is_virtual {
            // Virtual frame-edge lines have no exterior band; store only 1D border luma samples.
            for (k, b_slot) in border_luma.iter_mut().enumerate() {
                let u = u_start + span * (k as f32 * inv_steps);
                let (px, py) = point_at(u);
                let fx = (px * wf).clamp(1.0, wf - 1.0);
                let fy = (py * hf).clamp(1.0, hf - 1.0);
                *b_slot = sample_bilinear(img, w, h, fx, fy);
            }
            return Self {
                u_start,
                inv_span,
                is_virtual: true,
                prefix_band_diff,
                prefix_valid_band,
                prefix_near_diff,
                prefix_valid_near,
                prefix_pos_hit,
                prefix_pos_grad,
                prefix_neg_hit,
                prefix_neg_grad,
                border_luma,
            };
        }

        let (p0x, p0y) = point_at(u_start);
        let (p1x, p1y) = point_at(u_end);
        let near_frame = p0x < 0.03
            || p0x > 0.97
            || p1x < 0.03
            || p1x > 0.97
            || p0y < 0.03
            || p0y > 0.97
            || p1y < 0.03
            || p1y > 0.97;

        let (in_nx, in_ny) = Self::inward_normal(line, bucket);
        let pnx = in_nx * wf;
        let pny = in_ny * hf;
        let pn_norm = (pnx * pnx + pny * pny).sqrt().max(1e-5);
        let unx = pnx / pn_norm;
        let uny = pny / pn_norm;
        let near_off_x = in_nx * 0.009 * wf;
        let near_off_y = in_ny * 0.009 * hf;
        let hit_thresh = high_thresh * 0.55;
        let inv_grad_denom = 1.0 / (high_thresh * 1.4).max(1.0);

        for k in 0..PROFILE_STATIONS {
            let u = u_start + span * (k as f32 * inv_steps);
            let (px, py) = point_at(u);
            if near_frame {
                let fx = (px * wf).clamp(1.0, wf - 1.0);
                let fy = (py * hf).clamp(1.0, hf - 1.0);
                border_luma[k] = sample_bilinear(img, w, h, fx, fy);
            }
            let samp = sample_edge_station(
                grad,
                (wf, hf),
                (px, py),
                (in_nx, in_ny),
                (unx, uny),
                (near_off_x, near_off_y),
            );

            prefix_band_diff[k + 1] =
                prefix_band_diff[k] + if samp.valid_band { samp.band_diff } else { 0.0 };
            prefix_valid_band[k + 1] = prefix_valid_band[k] + u16::from(samp.valid_band);
            prefix_near_diff[k + 1] =
                prefix_near_diff[k] + if samp.valid_near { samp.near_diff } else { 0.0 };
            prefix_valid_near[k + 1] = prefix_valid_near[k] + u16::from(samp.valid_near);

            // Positive polarity (+1.0) contribution
            let pos_band_w = if samp.valid_band {
                let eff = if samp.valid_near {
                    samp.band_diff.min(samp.near_diff)
                } else {
                    samp.band_diff
                };
                ((eff - 2.0) / 6.0).clamp(0.0, 1.0)
            } else {
                0.0
            };
            let pos_dipole_w = if samp.pos_opp > 8.0 && samp.pos_opp > samp.pos_grad * 0.45 {
                0.0
            } else {
                1.0
            };
            let pos_eff = samp.pos_grad * pos_band_w * pos_dipole_w;
            prefix_pos_hit[k + 1] = prefix_pos_hit[k] + u16::from(pos_eff >= hit_thresh);
            prefix_pos_grad[k + 1] =
                prefix_pos_grad[k] + (pos_eff * inv_grad_denom).clamp(0.0, 1.0);

            // Negative polarity (-1.0) contribution
            let neg_band_w = if samp.valid_band {
                let eff = if samp.valid_near {
                    (-samp.band_diff).min(-samp.near_diff)
                } else {
                    -samp.band_diff
                };
                ((eff - 2.0) / 6.0).clamp(0.0, 1.0)
            } else {
                0.0
            };
            let neg_dipole_w = if samp.neg_opp > 8.0 && samp.neg_opp > samp.neg_grad * 0.45 {
                0.0
            } else {
                1.0
            };
            let neg_eff = samp.neg_grad * neg_band_w * neg_dipole_w;
            prefix_neg_hit[k + 1] = prefix_neg_hit[k] + u16::from(neg_eff >= hit_thresh);
            prefix_neg_grad[k + 1] =
                prefix_neg_grad[k] + (neg_eff * inv_grad_denom).clamp(0.0, 1.0);
        }

        Self {
            u_start,
            inv_span,
            is_virtual: false,
            prefix_band_diff,
            prefix_valid_band,
            prefix_near_diff,
            prefix_valid_near,
            prefix_pos_hit,
            prefix_pos_grad,
            prefix_neg_hit,
            prefix_neg_grad,
            border_luma,
        }
    }

    fn build_bucket(
        lines: &[BoundaryLine],
        bucket: SideBucket,
        grad: GradientGrid<'_>,
        high_thresh: f32,
    ) -> Vec<Self> {
        lines
            .iter()
            .map(|&ln| Self::build(ln, bucket, grad, high_thresh))
            .collect()
    }

    #[inline(always)]
    fn station_index(&self, u: f32) -> usize {
        let t = ((u - self.u_start) * self.inv_span).clamp(0.0, 1.0);
        ((t * (PROFILE_STATIONS - 1) as f32) + 0.5) as usize
    }
}

#[inline]
fn sample_edge_station(
    grad: GradientGrid<'_>,
    dims_f: (f32, f32),
    pos: (f32, f32),
    in_n: (f32, f32),
    unit_n: (f32, f32),
    near_off: (f32, f32),
) -> EdgeSample {
    let GradientGrid { img, gx, gy, w, h } = grad;
    let (wf, hf) = dims_f;
    let (px, py) = pos;
    let (in_nx, in_ny) = in_n;
    let (unx, uny) = unit_n;
    let (near_off_x, near_off_y) = near_off;
    let max_x = wf - 1.0;
    let max_y = hf - 1.0;
    let base_x = px * wf;
    let base_y = py * hf;
    let fx = base_x.clamp(1.0, max_x);
    let fy = base_y.clamp(1.0, max_y);

    let (gxv, gyv) = sample_bilinear_pair(gx, gy, w, h, fx, fy);
    let signed_0 = gxv * unx + gyv * uny;

    // Also check ±1 px along normal for slight rounding offset.
    let fx_p = (fx + unx).clamp(1.0, max_x);
    let fy_p = (fy + uny).clamp(1.0, max_y);
    let (gxp, gyp) = sample_bilinear_pair(gx, gy, w, h, fx_p, fy_p);
    let signed_p = gxp * unx + gyp * uny;

    let fx_m = (fx - unx).clamp(1.0, max_x);
    let fy_m = (fy - uny).clamp(1.0, max_y);
    let (gxm, gym) = sample_bilinear_pair(gx, gy, w, h, fx_m, fy_m);
    let signed_m = gxm * unx + gym * uny;

    let pos_grad = signed_0.max(signed_p).max(signed_m).max(0.0);
    let neg_grad = (-signed_0).max(-signed_p).max(-signed_m).max(0.0);
    let pos_opp = neg_grad;
    let neg_opp = pos_grad;

    // Interior vs exterior luma bands: both far band (median-of-3 to resist text)
    // and near flanking band (±0.012) so an inner printed border close to the page
    // edge cannot borrow the desk brightness from across the white margin.
    let step_x = in_nx * wf;
    let step_y = in_ny * hf;
    let in_band = sample_band_median3_scaled(
        img,
        w,
        (wf, hf),
        (base_x, base_y),
        (step_x, step_y),
        [0.020, 0.036, 0.052],
    );
    let out_band = sample_band_median3_scaled(
        img,
        w,
        (wf, hf),
        (base_x, base_y),
        (-step_x, -step_y),
        [0.020, 0.036, 0.052],
    );
    let (band_diff, valid_band) = match (in_band, out_band) {
        (Some(iv), Some(ov)) => (iv - ov, true),
        _ => (0.0, false),
    };

    let near_ix = base_x + near_off_x;
    let near_iy = base_y + near_off_y;
    let near_ox = base_x - near_off_x;
    let near_oy = base_y - near_off_y;
    let (near_diff, valid_near) = if near_ix >= 1.0
        && near_ix < max_x
        && near_iy >= 1.0
        && near_iy < max_y
        && near_ox >= 1.0
        && near_ox < max_x
        && near_oy >= 1.0
        && near_oy < max_y
    {
        (
            sample_bilinear_inbounds(img, w, near_ix, near_iy)
                - sample_bilinear_inbounds(img, w, near_ox, near_oy),
            true,
        )
    } else {
        (0.0, false)
    };

    EdgeSample {
        pos_grad,
        neg_grad,
        pos_opp,
        neg_opp,
        band_diff,
        near_diff,
        valid_band,
        valid_near,
    }
}

#[derive(Clone, Copy)]
struct QuadSideFlags {
    side_on_frame: [bool; 4],
    any_on_frame: bool,
    side_on_spine: [bool; 4],
    aligned_to_spine: bool,
}

#[inline]
fn classify_quad_sides(pts: [(f32, f32); 4], spine: Option<SpineCandidate>) -> QuadSideFlags {
    let mut side_on_frame = [false; 4];
    let mut any_on_frame = false;
    let mut side_on_spine = [false; 4];
    let mut aligned_to_spine = false;
    for s in 0..4 {
        let (ax, ay) = pts[s];
        let (bx, by) = pts[(s + 1) % 4];
        let on_frame_edge = (ax < 0.025 && bx < 0.025)
            || (ax > 0.975 && bx > 0.975)
            || (ay < 0.025 && by < 0.025)
            || (ay > 0.975 && by > 0.975);
        side_on_frame[s] = on_frame_edge;
        any_on_frame |= on_frame_edge;

        let on_spine = spine.is_some_and(|sp| {
            let d1 = spine_signed_dist(sp, ax, ay).abs();
            let d2 = spine_signed_dist(sp, bx, by).abs();
            (s == 1 || s == 3) && d1 < 0.036 && d2 < 0.036
        });
        aligned_to_spine |= on_spine;
        side_on_spine[s] = on_spine;
    }
    QuadSideFlags {
        side_on_frame,
        any_on_frame,
        side_on_spine,
        aligned_to_spine,
    }
}

#[inline]
fn infer_quad_polarity(
    flags: QuadSideFlags,
    side_mean_diff: [f32; 4],
    side_valid_c: [f32; 4],
) -> (f32, u8, u8) {
    // Infer quad-wide consistent polarity: +1.0 for light-on-dark, -1.0 for dark-on-light.
    let mut pos_sides = 0u8;
    let mut neg_sides = 0u8;
    let mut total_band_diff = 0.0f32;
    for s in 0..4 {
        if !flags.side_on_spine[s] && !flags.side_on_frame[s] && side_valid_c[s] > 0.0 {
            total_band_diff += side_mean_diff[s];
            if side_mean_diff[s] >= 6.0 {
                pos_sides += 1;
            } else if side_mean_diff[s] <= -6.0 {
                neg_sides += 1;
            }
        }
    }
    let polarity = if neg_sides >= 2 && neg_sides > pos_sides && total_band_diff < -6.0 {
        -1.0f32
    } else {
        1.0f32
    };
    (polarity, neg_sides, pos_sides)
}

#[inline]
fn apply_side_score_overrides(
    side_edge_scores: &mut [f32; 4],
    stats: SideScoreStats,
    polarity: f32,
    interior_iqr: (f32, f32),
    spine: Option<SpineCandidate>,
    mut border_percentiles: impl FnMut(usize) -> (f32, f32),
    mut near_mean_diff: impl FnMut(usize) -> Option<f32>,
) -> (f32, u8) {
    let SideScoreStats {
        flags,
        mean_diff: side_mean_diff,
        valid_c: side_valid_c,
    } = stats;
    let (interior_p25, interior_p75) = interior_iqr;
    let mut polarity_good = 0.0f32;
    let mut virtual_count = 0u8;
    for s in 0..4 {
        if flags.side_on_spine[s] {
            // A confirmed book spine is a valid strong boundary even if soft-shadowed.
            let sp_s = spine.map_or(0.0, |sp| sp.score);
            side_edge_scores[s] = side_edge_scores[s].max(0.68 + 0.25 * sp_s);
            polarity_good += 1.0;
        } else if flags.side_on_frame[s] {
            virtual_count += 1;
            // Gate virtual frame-edge credit: only grant neutral credit when paper brightness
            // genuinely extends to the camera border (not desk/background).
            let (border_p25, border_p75) = border_percentiles(s);
            let paper_reaches_border = if polarity > 0.0 {
                border_p75 >= 105.0 && (interior_p75 - border_p75) <= 15.0
            } else {
                border_p25 <= 145.0 && (border_p25 - interior_p25) <= 15.0
            };
            if paper_reaches_border {
                side_edge_scores[s] = side_edge_scores[s].max(0.28);
                polarity_good += 0.45;
            }
        } else if side_valid_c[s] > 0.0 {
            let mean_far = side_mean_diff[s] * polarity;
            let mean_signed_diff = if let Some(near_mean) = near_mean_diff(s) {
                mean_far.min(near_mean * polarity)
            } else {
                mean_far
            };
            if mean_signed_diff >= 8.0 {
                polarity_good += 1.0;
            } else if mean_signed_diff >= 2.5 {
                polarity_good += 0.5;
            }
        }
    }
    (polarity_good, virtual_count)
}

#[inline]
fn aggregate_quad_score(
    quad: ScannerQuad,
    side_edge_scores: [f32; 4],
    summary: QuadPolaritySummary,
    interior_luma: f32,
    ctx: QuadScoreContext,
) -> (f32, f32, bool) {
    let QuadPolaritySummary {
        polarity,
        neg_sides,
        polarity_good,
        virtual_count,
        aligned_to_spine,
    } = summary;
    let QuadScoreContext {
        spine,
        ml_quad,
        ml_confidence,
        ..
    } = ctx;
    let mean_edge = side_edge_scores.iter().sum::<f32>() * 0.25;
    let min_edge = side_edge_scores.iter().copied().fold(f32::MAX, f32::min);
    let edge_score = (mean_edge * 0.62 + min_edge * 0.38).clamp(0.0, 1.0);

    // Interior paper brightness score (symmetric support for confirmed dark documents).
    let paper_bright_score = if polarity > 0.0 {
        ((interior_luma - 75.0) / 115.0).clamp(0.0, 1.0)
    } else if neg_sides >= 3 {
        ((180.0 - interior_luma) / 115.0).clamp(0.0, 0.85)
    } else {
        0.0
    };
    let contrast_score = (polarity_good / 4.0) * 0.65 + paper_bright_score * 0.35;

    // Geometry plausibility score.
    let area = quad.area();
    let area_score = if (0.16..=0.92).contains(&area) {
        1.0
    } else if area < 0.16 {
        ((area - 0.07) / 0.09).clamp(0.0, 1.0)
    } else {
        ((0.99 - area) / 0.07).clamp(0.2, 1.0)
    };
    let angle_score = corner_angle_score(quad);
    let geom_score = area_score * 0.45 + angle_score * 0.55;

    // Penalize quads relying on 2+ virtual frame edges so they cannot outscore a real 4-edge quad.
    let virtual_penalty = if virtual_count >= 2 {
        0.14 * (virtual_count - 1) as f32
    } else {
        0.0
    };

    // Spine integrity bonus / crossing penalty.
    let mut spine_term = 0.0f32;
    if let Some(sp) = spine {
        let d_tl = spine_signed_dist(sp, quad.tl_x, quad.tl_y);
        let d_tr = spine_signed_dist(sp, quad.tr_x, quad.tr_y);
        let d_br = spine_signed_dist(sp, quad.br_x, quad.br_y);
        let d_bl = spine_signed_dist(sp, quad.bl_x, quad.bl_y);
        let crosses_spine = d_tl < -0.07 && d_bl < -0.07 && d_tr > 0.07 && d_br > 0.07;
        if aligned_to_spine {
            spine_term = 0.16 * sp.score;
        } else if crosses_spine {
            spine_term = -0.24 * sp.score;
        }
    }

    // ML prior agreement term (strong anchor for DocAligner FastViT-T8 when not crossing spine).
    let mut ml_term = 0.0f32;
    if let Some(mq) = ml_quad
        && ml_confidence >= 0.30
    {
        let dist = mean_corner_distance(quad, mq);
        let agree = (1.0 - dist / 0.16).clamp(0.0, 1.0);
        let weight = if ml_confidence >= 0.55 && spine_term >= 0.0 {
            0.24
        } else {
            0.18
        };
        ml_term = weight * ml_confidence.clamp(0.0, 1.0) * agree;
    }

    let total =
        (edge_score * 0.42 + contrast_score * 0.28 + geom_score * 0.16 + spine_term + ml_term
            - virtual_penalty)
            .clamp(0.0, 1.0);

    (total, edge_score, aligned_to_spine)
}

#[inline]
fn finalize_quad_score(
    quad: ScannerQuad,
    side_samples: &[[EdgeSample; SCORE_N_SAMP]; 4],
    stats: SideScoreStats,
    side_border_vals: &[[f32; SCORE_N_SAMP]; 4],
    interior: (f32, f32, f32),
    ctx: QuadScoreContext,
) -> (f32, f32, bool) {
    let SideScoreStats {
        flags,
        mean_diff: side_mean_diff,
        valid_c: side_valid_c,
    } = stats;
    let high_thresh = ctx.high_thresh;
    let spine = ctx.spine;
    let (interior_luma, interior_p25, interior_p75) = interior;
    let (polarity, neg_sides, pos_sides) = infer_quad_polarity(flags, side_mean_diff, side_valid_c);

    let mut side_edge_scores = [0.0f32; 4];
    let mut opp_edge_scores = [0.0f32; 4];
    for s in 0..4 {
        let mut hit_count = 0.0f32;
        let mut grad_sum = 0.0f32;
        let mut opp_hit_count = 0.0f32;
        let mut opp_grad_sum = 0.0f32;

        for samp in &side_samples[s] {
            let (signed_proj, opp_grad, inv_proj, inv_opp) = if polarity > 0.0 {
                (samp.pos_grad, samp.pos_opp, samp.neg_grad, samp.neg_opp)
            } else {
                (samp.neg_grad, samp.neg_opp, samp.pos_grad, samp.pos_opp)
            };
            // Require interior-vs-exterior band contrast (both far and immediate flanking
            // bands) matching quad polarity, and reject opposing-sign thin-line dipoles.
            let band_weight = if samp.valid_band {
                let signed_far = samp.band_diff * polarity;
                let eff_band = if samp.valid_near {
                    signed_far.min(samp.near_diff * polarity)
                } else {
                    signed_far
                };
                ((eff_band - 2.0) / 6.0).clamp(0.0, 1.0)
            } else {
                0.0
            };
            let dipole_weight = if opp_grad > 8.0 && opp_grad > signed_proj * 0.45 {
                0.0
            } else {
                1.0
            };
            let eff_proj = signed_proj * band_weight * dipole_weight;
            if eff_proj >= high_thresh * 0.55 {
                hit_count += 1.0;
            }
            grad_sum += (eff_proj / (high_thresh * 1.4).max(1.0)).clamp(0.0, 1.0);

            // Track strong opposite-polarity edge in case a single edge crosses a dark shadow.
            if samp.valid_band {
                let opp_band = (-samp.band_diff * polarity - 2.0) / 6.0;
                let opp_w = opp_band.clamp(0.0, 1.0);
                let inv_dipole = if inv_opp > 8.0 && inv_opp > inv_proj * 0.45 {
                    0.0
                } else {
                    1.0
                };
                let eff_inv = inv_proj * opp_w * inv_dipole;
                if eff_inv >= high_thresh * 0.55 {
                    opp_hit_count += 1.0;
                }
                opp_grad_sum += (eff_inv / (high_thresh * 1.4).max(1.0)).clamp(0.0, 1.0);
            }
        }

        let n_samp = SCORE_N_SAMP as f32;
        let hit_ratio = hit_count / n_samp;
        let mean_grad = grad_sum / n_samp;
        side_edge_scores[s] = hit_ratio * 0.55 + mean_grad * 0.45;
        opp_edge_scores[s] = (opp_hit_count / n_samp) * 0.55 + (opp_grad_sum / n_samp) * 0.45;
    }

    let (mut polarity_good, virtual_count) = apply_side_score_overrides(
        &mut side_edge_scores,
        stats,
        polarity,
        (interior_p25, interior_p75),
        spine,
        |s| {
            let mut bvals = side_border_vals[s];
            bvals.sort_by(|a, b| a.total_cmp(b));
            (bvals[SCORE_N_SAMP / 4], bvals[(SCORE_N_SAMP * 3) / 4])
        },
        |s| {
            let mut near_sum = 0.0f32;
            let mut near_n = 0.0f32;
            for samp in &side_samples[s] {
                if samp.valid_near {
                    near_sum += samp.near_diff;
                    near_n += 1.0;
                }
            }
            (near_n > 0.0).then(|| near_sum / near_n)
        },
    );

    // If 3 sides already confirm the quad polarity and 1 real side crosses a shadow (inverting
    // contrast along that edge), grant partial edge support from its inverted boundary gradient.
    let confirmed_sides = if polarity > 0.0 { pos_sides } else { neg_sides };
    if confirmed_sides >= 3 {
        for s in 0..4 {
            if !flags.side_on_spine[s] && !flags.side_on_frame[s] && side_edge_scores[s] < 0.15 {
                let shadow_floor = (opp_edge_scores[s] * 0.65).min(0.45);
                if shadow_floor > side_edge_scores[s] {
                    side_edge_scores[s] = shadow_floor;
                    polarity_good += 0.35;
                }
            }
        }
    }

    aggregate_quad_score(
        quad,
        side_edge_scores,
        QuadPolaritySummary {
            polarity,
            neg_sides,
            polarity_good,
            virtual_count,
            aligned_to_spine: flags.aligned_to_spine,
        },
        interior_luma,
        ctx,
    )
}

fn score_candidate_quad_with<const LUMA_GRID: usize, F>(
    quad: ScannerQuad,
    grid: LumaGrid<'_>,
    ctx: QuadScoreContext,
    mut sample_side: F,
) -> (f32, f32, bool)
where
    F: FnMut(
        usize,
        (f32, f32),
        (f32, f32),
        bool,
        &mut [EdgeSample; SCORE_N_SAMP],
        &mut [f32; SCORE_N_SAMP],
    ) -> bool,
{
    let pts = quad.points();
    let flags = classify_quad_sides(pts, ctx.spine);
    let interior = quad_luma_stats::<LUMA_GRID>(quad, grid.img, grid.w, grid.h, flags.any_on_frame);

    let mut side_samples = [[EdgeSample::default(); SCORE_N_SAMP]; 4];
    let mut side_mean_diff = [0.0f32; 4];
    let mut side_valid_c = [0.0f32; 4];
    let mut side_border_vals = [[0.0f32; SCORE_N_SAMP]; 4];

    for s in 0..4 {
        if !sample_side(
            s,
            pts[s],
            pts[(s + 1) % 4],
            flags.side_on_frame[s],
            &mut side_samples[s],
            &mut side_border_vals[s],
        ) {
            continue;
        }

        let mut contrast_sum = 0.0f32;
        let mut valid_c = 0.0f32;
        for samp in &side_samples[s] {
            if samp.valid_band {
                contrast_sum += samp.band_diff;
                valid_c += 1.0;
            }
        }

        side_valid_c[s] = valid_c;
        side_mean_diff[s] = if valid_c > 0.0 {
            contrast_sum / valid_c
        } else {
            0.0
        };
    }

    finalize_quad_score(
        quad,
        &side_samples,
        SideScoreStats {
            flags,
            mean_diff: side_mean_diff,
            valid_c: side_valid_c,
        },
        &side_border_vals,
        interior,
        ctx,
    )
}

fn score_candidate_quad_coarse(
    lq: IndexedLineQuad,
    profiles: [&[LineEdgeProfile]; 4],
    grid: LumaGrid<'_>,
    ctx: QuadScoreContext,
) -> f32 {
    let [top_profiles, bottom_profiles, left_profiles, right_profiles] = profiles;
    let quad = lq.quad;
    let pts = quad.points();
    let flags = classify_quad_sides(pts, ctx.spine);
    let side_profiles = [
        &top_profiles[lq.top_idx],
        &right_profiles[lq.right_idx],
        &bottom_profiles[lq.bottom_idx],
        &left_profiles[lq.left_idx],
    ];

    let mut side_range = [(0usize, 1usize); 4];
    let mut side_mean_diff = [0.0f32; 4];
    let mut side_valid_c = [0.0f32; 4];

    for s in 0..4 {
        let (ax, ay) = pts[s];
        let (bx, by) = pts[(s + 1) % 4];
        let profile = side_profiles[s];
        let is_horiz = s == 0 || s == 2;
        let (u_a, u_b) = if is_horiz { (ax, bx) } else { (ay, by) };
        let (u_lo, u_hi) = if u_a <= u_b { (u_a, u_b) } else { (u_b, u_a) };
        // Trim ~1/18 at each corner endpoint to mirror `1..SCORE_SAMPLES` interior sampling.
        let trim = (u_hi - u_lo) * (1.0 / SCORE_SAMPLES as f32);
        let lo = profile.station_index(u_lo + trim);
        let hi = (profile.station_index(u_hi - trim) + 1)
            .max(lo + 1)
            .min(PROFILE_STATIONS);
        side_range[s] = (lo, hi);

        if !profile.is_virtual {
            let valid_c = (profile.prefix_valid_band[hi] - profile.prefix_valid_band[lo]) as f32;
            side_valid_c[s] = valid_c;
            if valid_c > 0.0 {
                side_mean_diff[s] =
                    (profile.prefix_band_diff[hi] - profile.prefix_band_diff[lo]) / valid_c;
            }
        }
    }

    let (interior_luma, interior_p25, interior_p75) =
        quad_luma_stats::<3>(quad, grid.img, grid.w, grid.h, flags.any_on_frame);

    let (polarity, neg_sides, _) = infer_quad_polarity(flags, side_mean_diff, side_valid_c);

    let mut side_edge_scores = [0.0f32; 4];
    for s in 0..4 {
        let profile = side_profiles[s];
        let (lo, hi) = side_range[s];
        let n_stations = (hi - lo).max(1) as f32;

        side_edge_scores[s] = if profile.is_virtual {
            0.0
        } else {
            let (hits, grad_sum) = if polarity > 0.0 {
                (
                    (profile.prefix_pos_hit[hi] - profile.prefix_pos_hit[lo]) as f32,
                    profile.prefix_pos_grad[hi] - profile.prefix_pos_grad[lo],
                )
            } else {
                (
                    (profile.prefix_neg_hit[hi] - profile.prefix_neg_hit[lo]) as f32,
                    profile.prefix_neg_grad[hi] - profile.prefix_neg_grad[lo],
                )
            };
            (hits / n_stations) * 0.55 + (grad_sum / n_stations) * 0.45
        };
    }

    let (polarity_good, virtual_count) = apply_side_score_overrides(
        &mut side_edge_scores,
        SideScoreStats {
            flags,
            mean_diff: side_mean_diff,
            valid_c: side_valid_c,
        },
        polarity,
        (interior_p25, interior_p75),
        ctx.spine,
        |s| {
            // Sample 5 evenly spaced stations from `border_luma` to estimate p75 / p25 in O(1).
            let (lo, hi) = side_range[s];
            let span_idx = (hi - 1).saturating_sub(lo);
            let mut b5 = [0.0f32; 5];
            for (k, slot) in b5.iter_mut().enumerate() {
                let idx = (lo + (span_idx * k) / 4).min(PROFILE_STATIONS - 1);
                *slot = side_profiles[s].border_luma[idx];
            }
            b5.sort_by(|a, b| a.total_cmp(b));
            (b5[1], b5[3])
        },
        |s| {
            let (lo, hi) = side_range[s];
            let profile = side_profiles[s];
            let near_n = (profile.prefix_valid_near[hi] - profile.prefix_valid_near[lo]) as f32;
            (near_n > 0.0).then(|| {
                let near_sum = profile.prefix_near_diff[hi] - profile.prefix_near_diff[lo];
                near_sum / near_n
            })
        },
    );

    aggregate_quad_score(
        quad,
        side_edge_scores,
        QuadPolaritySummary {
            polarity,
            neg_sides,
            polarity_good,
            virtual_count,
            aligned_to_spine: flags.aligned_to_spine,
        },
        interior_luma,
        ctx,
    )
    .0
}

fn score_candidate_quad(
    quad: ScannerQuad,
    grad: GradientGrid<'_>,
    ctx: QuadScoreContext,
) -> (f32, f32, bool) {
    let GradientGrid { img, w, h, .. } = grad;
    let wf = (w - 1).max(1) as f32;
    let hf = (h - 1).max(1) as f32;
    let inv_samples = 1.0 / SCORE_SAMPLES as f32;

    score_candidate_quad_with::<5, _>(
        quad,
        grad.luma(),
        ctx,
        |_s, (ax, ay), (bx, by), on_frame_edge, samples, border_vals| {
            let dx = bx - ax;
            let dy = by - ay;
            let len = (dx * dx + dy * dy).sqrt().max(1e-5);
            // For clockwise quad in image coords (y downward), inward normal is (-dy/len, dx/len).
            let in_nx = -dy / len;
            let in_ny = dx / len;

            // Hoist normal projection and step invariants out of the per-sample loop.
            let pnx = in_nx * wf;
            let pny = in_ny * hf;
            let pn_norm = (pnx * pnx + pny * pny).sqrt().max(1e-5);
            let unx = pnx / pn_norm;
            let uny = pny / pn_norm;
            let near_off_x = in_nx * 0.009 * wf;
            let near_off_y = in_ny * 0.009 * hf;

            for i in 1..SCORE_SAMPLES {
                let t = i as f32 * inv_samples;
                let px = ax + dx * t;
                let py = ay + dy * t;
                if on_frame_edge {
                    let fx = (px * wf).clamp(1.0, wf - 1.0);
                    let fy = (py * hf).clamp(1.0, hf - 1.0);
                    border_vals[i - 1] = sample_bilinear(img, w, h, fx, fy);
                }

                samples[i - 1] = sample_edge_station(
                    grad,
                    (wf, hf),
                    (px, py),
                    (in_nx, in_ny),
                    (unx, uny),
                    (near_off_x, near_off_y),
                );
            }
            true
        },
    )
}

fn snap_quad_edges(
    quad: ScannerQuad,
    img: &[f32],
    gx: &[f32],
    gy: &[f32],
    w: usize,
    h: usize,
    spine: Option<SpineCandidate>,
) -> Option<ScannerQuad> {
    let pts = quad.points();
    let wf = (w - 1).max(1) as f32;
    let hf = (h - 1).max(1) as f32;
    let mut refined_lines = [BoundaryLine {
        a: 0.0,
        b: 1.0,
        c: 0.0,
        mx: 0.5,
        my: 0.5,
        tx: 1.0,
        ty: 0.0,
        strength: 1.0,
        is_virtual: false,
    }; 4];

    for s in 0..4 {
        let (ax, ay) = pts[s];
        let (bx, by) = pts[(s + 1) % 4];
        let dx = bx - ax;
        let dy = by - ay;
        let len = (dx * dx + dy * dy).sqrt().max(1e-5);
        let tx = dx / len;
        let ty = dy / len;
        let in_nx = -ty;
        let in_ny = tx;

        // If this side is already snapped to the confirmed book spine, keep the exact spine line.
        if let Some(sp) = spine
            && (s == 1 || s == 3)
            && spine_signed_dist(sp, ax, ay).abs() < 0.036
            && spine_signed_dist(sp, bx, by).abs() < 0.036
        {
            refined_lines[s] = BoundaryLine {
                a: sp.a,
                b: sp.b,
                c: sp.c,
                mx: sp.x0,
                my: 0.5,
                tx: sp.b,
                ty: -sp.a,
                strength: 1.0,
                is_virtual: false,
            };
            continue;
        }

        // Infer side polarity from wider interior-vs-exterior bands outside search_radius
        // so snapping stays locked to the true outer boundary and ignores interior text.
        let mut pol_sum = 0.0f32;
        let mut pol_n = 0usize;
        for i in 2..15 {
            let t = i as f32 / 16.0;
            let px = ax + dx * t;
            let py = ay + dy * t;
            if let (Some(iv), Some(ov)) = (
                sample_band_median3(img, (w, h), (px, py), (in_nx, in_ny), [0.038, 0.054, 0.070]),
                sample_band_median3(
                    img,
                    (w, h),
                    (px, py),
                    (-in_nx, -in_ny),
                    [0.038, 0.054, 0.070],
                ),
            ) {
                pol_sum += iv - ov;
                pol_n += 1;
            }
        }
        let side_pol = if pol_n > 0 && (pol_sum / pol_n as f32) < -4.0 {
            -1.0f32
        } else {
            1.0f32
        };

        let pnx = in_nx * wf;
        let pny = in_ny * hf;
        let pn_norm = (pnx * pnx + pny * pny).sqrt().max(1e-5);
        let unx = pnx / pn_norm;
        let uny = pny / pn_norm;

        let mut offsets = Vec::with_capacity(14);
        let search_radius = 0.032f32;
        let steps = 11i32;

        for i in 2..15 {
            let t = i as f32 / 16.0;
            let px = ax + dx * t;
            let py = ay + dy * t;

            let mut best_off = 0.0f32;
            let mut best_val = 0.0f32;

            for k in -steps..=steps {
                let off = (k as f32 / steps as f32) * search_radius;
                let cx = px + in_nx * off;
                let cy = py + in_ny * off;
                let sx = cx * wf;
                let sy = cy * hf;
                if sx < 1.0 || sx >= wf - 1.0 || sy < 1.0 || sy >= hf - 1.0 {
                    continue;
                }
                let gxv = sample_bilinear(gx, w, h, sx, sy);
                let gyv = sample_bilinear(gy, w, h, sx, sy);
                let proj = (gxv * unx + gyv * uny) * side_pol;
                if proj <= 0.0 {
                    continue;
                }
                let band_ok = match (
                    sample_band_median3(
                        img,
                        (w, h),
                        (cx, cy),
                        (in_nx, in_ny),
                        [0.018, 0.032, 0.046],
                    ),
                    sample_band_median3(
                        img,
                        (w, h),
                        (cx, cy),
                        (-in_nx, -in_ny),
                        [0.018, 0.032, 0.046],
                    ),
                ) {
                    (Some(iv), Some(ov)) => (iv - ov) * side_pol > 4.0,
                    _ => false,
                };
                if !band_ok {
                    continue;
                }
                // Slight preference for staying close to the initial edge when gradients tie.
                let weighted = proj * (1.0 - 0.15 * (off.abs() / search_radius));
                if weighted > best_val {
                    best_val = weighted;
                    best_off = off;
                }
            }

            if best_val > 6.0 {
                offsets.push(best_off);
            }
        }

        let shift = if offsets.len() >= 5 {
            offsets.sort_by(|a, b| a.total_cmp(b));
            offsets[offsets.len() / 2]
        } else {
            0.0
        };

        let mx = 0.5 * (ax + bx) + in_nx * shift;
        let my = 0.5 * (ay + by) + in_ny * shift;
        let a = -ty;
        let b = tx;
        let c = -(a * mx + b * my);
        refined_lines[s] = BoundaryLine {
            a,
            b,
            c,
            mx,
            my,
            tx,
            ty,
            strength: 1.0,
            is_virtual: false,
        };
    }

    let tl = intersect_lines(refined_lines[0], refined_lines[3])?;
    let tr = intersect_lines(refined_lines[0], refined_lines[1])?;
    let br = intersect_lines(refined_lines[2], refined_lines[1])?;
    let bl = intersect_lines(refined_lines[2], refined_lines[3])?;

    Some(ScannerQuad {
        tl_x: tl.x,
        tl_y: tl.y,
        tr_x: tr.x,
        tr_y: tr.y,
        br_x: br.x,
        br_y: br.y,
        bl_x: bl.x,
        bl_y: bl.y,
    })
}

fn intersect_lines(l1: BoundaryLine, l2: BoundaryLine) -> Option<Vec2> {
    let (x, y) = geometry::intersect_lines(
        (l1.a as f64, l1.b as f64, l1.c as f64),
        (l2.a as f64, l2.b as f64, l2.c as f64),
        1e-4,
    )?;
    let xf = x as f32;
    let yf = y as f32;
    if !xf.is_finite() || !yf.is_finite() {
        return None;
    }
    Some(Vec2 { x: xf, y: yf })
}

fn intersect_segment_with_line(p0: Vec2, p1: Vec2, a: f32, b: f32, c: f32) -> Option<Vec2> {
    let d0 = a * p0.x + b * p0.y + c;
    let d1 = a * p1.x + b * p1.y + c;
    let denom = d0 - d1;
    if denom.abs() < 1e-6 {
        return None;
    }
    let t = d0 / denom;
    if !(0.0..=1.0).contains(&t) {
        return None;
    }
    Some(Vec2 {
        x: p0.x + (p1.x - p0.x) * t,
        y: p0.y + (p1.y - p0.y) * t,
    })
}

/// `cos(52°) == sin(38°)`: interior angles in `[52°, 128°]` satisfy `|cos(theta)| <= COS_52_DEG`.
const COS_52_DEG: f32 = 0.6156615;
/// `1.0 / (38° in radians)` for normalizing angular deviation from 90°.
const INV_MAX_DEV_RAD: f32 = 1.5077837;

fn is_plausible_quad(q: ScannerQuad) -> bool {
    if !q.is_within_bounds() {
        return false;
    }
    let pts = q.points();
    if !q.is_convex() {
        return false;
    }
    // Require clockwise winding in image coordinates (top-left -> top-right -> bottom-right -> bottom-left).
    let cross0 = (q.tr_x - q.tl_x) * (q.br_y - q.tr_y) - (q.tr_y - q.tl_y) * (q.br_x - q.tr_x);
    if cross0 <= 1e-5 {
        return false;
    }
    let area = q.area();
    if !(0.07..=1.35).contains(&area) {
        return false;
    }
    let visible_area = q.visible_intersection_area();
    if !(0.07..=0.985).contains(&visible_area) {
        return false;
    }
    // Check interior corner angles in [52°, 128°] without calling libm::acosf.
    for i in 0..4 {
        let (px, py) = pts[(i + 3) % 4];
        let (cx, cy) = pts[i];
        let (nx, ny) = pts[(i + 1) % 4];
        let v1x = px - cx;
        let v1y = py - cy;
        let v2x = nx - cx;
        let v2y = ny - cy;
        let n1 = (v1x * v1x + v1y * v1y).sqrt();
        let n2 = (v2x * v2x + v2y * v2y).sqrt();
        if n1 < 0.08 || n2 < 0.08 {
            return false;
        }
        let cos_a = ((v1x * v2x + v1y * v2y) / (n1 * n2)).clamp(-1.0, 1.0);
        if cos_a.abs() > COS_52_DEG {
            return false;
        }
    }
    true
}

fn corner_angle_score(q: ScannerQuad) -> f32 {
    let pts = q.points();
    let mut max_abs_cos = 0.0f32;
    for i in 0..4 {
        let (px, py) = pts[(i + 3) % 4];
        let (cx, cy) = pts[i];
        let (nx, ny) = pts[(i + 1) % 4];
        let v1x = px - cx;
        let v1y = py - cy;
        let v2x = nx - cx;
        let v2y = ny - cy;
        let n1 = (v1x * v1x + v1y * v1y).sqrt().max(1e-5);
        let n2 = (v2x * v2x + v2y * v2y).sqrt().max(1e-5);
        let abs_cos = ((v1x * v2x + v1y * v2y) / (n1 * n2)).clamp(-1.0, 1.0).abs();
        if abs_cos > max_abs_cos {
            max_abs_cos = abs_cos;
        }
    }
    if max_abs_cos >= COS_52_DEG {
        return 0.0;
    }
    // |acos(x) - pi/2| == asin(|x|). On [0, sin(38°)] = [0, 0.6157], the degree-9 Maclaurin
    // polynomial for asin(u) is strictly monotonic and accurate to <0.008° without libm::acosf.
    let u = max_abs_cos;
    let u2 = u * u;
    let dev_rad =
        u * (1.0 + u2 * (0.16666667 + u2 * (0.075 + u2 * (0.044_642_86 + u2 * 0.030_381_944))));
    (1.0 - dev_rad * INV_MAX_DEV_RAD).clamp(0.0, 1.0)
}

fn mean_corner_distance(a: ScannerQuad, b: ScannerQuad) -> f32 {
    let pa = a.points();
    let pb = b.points();
    let mut sum = 0.0f32;
    for i in 0..4 {
        let dx = pa[i].0 - pb[i].0;
        let dy = pa[i].1 - pb[i].1;
        sum += (dx * dx + dy * dy).sqrt();
    }
    sum * 0.25
}

#[inline(always)]
fn sample_bilinear_inbounds(img: &[f32], w: usize, fx: f32, fy: f32) -> f32 {
    let x0 = fx as usize;
    let y0 = fy as usize;
    let wx = fx - x0 as f32;
    let wy = fy - y0 as f32;
    let row0 = y0 * w + x0;
    let row1 = row0 + w;
    let v00 = img[row0];
    let v10 = img[row0 + 1];
    let v01 = img[row1];
    let v11 = img[row1 + 1];
    let top = v00 + (v10 - v00) * wx;
    let bot = v01 + (v11 - v01) * wx;
    top + (bot - top) * wy
}

#[inline(always)]
fn sample_bilinear_pair(a: &[f32], b: &[f32], w: usize, h: usize, fx: f32, fy: f32) -> (f32, f32) {
    let x = fx.clamp(0.0, (w - 1) as f32);
    let y = fy.clamp(0.0, (h - 1) as f32);
    let x0 = x as usize;
    let y0 = y as usize;
    let x1 = (x0 + 1).min(w - 1);
    let y1 = (y0 + 1).min(h - 1);
    let wx = x - x0 as f32;
    let wy = y - y0 as f32;
    let r0 = y0 * w;
    let r1 = y1 * w;

    let a00 = a[r0 + x0];
    let a10 = a[r0 + x1];
    let a01 = a[r1 + x0];
    let a11 = a[r1 + x1];
    let atop = a00 + (a10 - a00) * wx;
    let abot = a01 + (a11 - a01) * wx;

    let b00 = b[r0 + x0];
    let b10 = b[r0 + x1];
    let b01 = b[r1 + x0];
    let b11 = b[r1 + x1];
    let btop = b00 + (b10 - b00) * wx;
    let bbot = b01 + (b11 - b01) * wx;

    (atop + (abot - atop) * wy, btop + (bbot - btop) * wy)
}

#[inline(always)]
fn sample_bilinear(img: &[f32], w: usize, h: usize, fx: f32, fy: f32) -> f32 {
    let x = fx.clamp(0.0, (w - 1) as f32);
    let y = fy.clamp(0.0, (h - 1) as f32);
    let x0 = x as usize;
    let y0 = y as usize;
    let x1 = (x0 + 1).min(w - 1);
    let y1 = (y0 + 1).min(h - 1);
    let wx = x - x0 as f32;
    let wy = y - y0 as f32;
    let v00 = img[y0 * w + x0];
    let v10 = img[y0 * w + x1];
    let v01 = img[y1 * w + x0];
    let v11 = img[y1 * w + x1];
    let top = v00 + (v10 - v00) * wx;
    let bot = v01 + (v11 - v01) * wx;
    top + (bot - top) * wy
}

fn clamp_quad(q: ScannerQuad) -> ScannerQuad {
    if q.is_within_bounds() && q.is_convex() {
        q
    } else {
        ScannerQuad::full_frame()
    }
}

/// High-resolution post-capture edge refinement (`~640 px` long edge).
///
/// Takes an initial quad from live preview or ML detection and snaps each of the 4 sides
/// to the exact sub-pixel paper border or book-spine crease using Huber-IRLS line fitting.
/// Safe against thumbs, shadows, and margin text: if any refined edge is unreliable or
/// shifts corners beyond `4.5%` of the frame, falls back gracefully to `init_quad`.
pub fn refine_quad_highres(
    luma: &[u8],
    src_w: usize,
    src_h: usize,
    init_quad: ScannerQuad,
) -> ScannerQuad {
    let Some(expected_luma) = src_w.checked_mul(src_h) else {
        return init_quad;
    };
    if src_w < 64
        || src_h < 64
        || luma.len() < expected_luma
        || !init_quad.is_finite()
        || !is_plausible_quad(init_quad)
    {
        return init_quad;
    }

    // Cap working resolution at 640 px long edge for ~5-8 ms mobile runtime with ~0.15% precision.
    let (grid, w, h) = downsample_luma(luma, src_w, src_h, 640);
    let smooth = gaussian_blur_3x3(&grid, w, h);

    let pts = init_quad.points();
    let wf = (w - 1).max(1) as f32;
    let hf = (h - 1).max(1) as f32;

    let mut fitted_lines = [BoundaryLine {
        a: 0.0,
        b: 1.0,
        c: 0.0,
        mx: 0.5,
        my: 0.5,
        tx: 1.0,
        ty: 0.0,
        strength: 1.0,
        is_virtual: false,
    }; 4];

    for s in 0..4 {
        let (ax, ay) = pts[s];
        let (bx, by) = pts[(s + 1) % 4];
        let dx = bx - ax;
        let dy = by - ay;
        let len = (dx * dx + dy * dy).sqrt().max(1e-5);
        let tx = dx / len;
        let ty = dy / len;
        // Clockwise quad in image coords -> inward normal is (-ty, tx).
        let in_nx = -ty;
        let in_ny = tx;

        // Default unrefined line for this side
        let def_mx = 0.5 * (ax + bx);
        let def_my = 0.5 * (ay + by);
        let def_a = -ty;
        let def_b = tx;
        let def_c = -(def_a * def_mx + def_b * def_my);
        fitted_lines[s] = BoundaryLine {
            a: def_a,
            b: def_b,
            c: def_c,
            mx: def_mx,
            my: def_my,
            tx,
            ty,
            strength: 1.0,
            is_virtual: false,
        };

        // Skip frame-touching virtual sides
        let on_frame = (ax < 0.015 && bx < 0.015)
            || (ax > 0.985 && bx > 0.985)
            || (ay < 0.015 && by < 0.015)
            || (ay > 0.985 && by > 0.985);
        if on_frame {
            continue;
        }

        // Determine if this side is a book-spine valley (bright paper on BOTH sides)
        // vs. a standard contrast border (light-on-dark or dark-on-light).
        let is_spine_side =
            check_side_is_spine_valley(&smooth, (w, h), (ax, ay), (bx, by), (in_nx, in_ny));

        // Infer this side's expected polarity and exterior/interior reference luminance from
        // wider bands outside `search_r` so light-on-dark (+1) and dark-on-light (-1) pages
        // are scored symmetrically and interior printed borders can be distinguished from
        // the true desk-to-paper edge.
        let (side_polarity, mean_ext_luma, mean_int_luma, has_ref_luma) = if is_spine_side {
            (1.0f32, 0.0f32, 0.0f32, false)
        } else {
            let mut pol_sum = 0.0f32;
            let mut ext_sum = 0.0f32;
            let mut int_sum = 0.0f32;
            let mut pol_n = 0usize;
            for i in 1..=15 {
                let t = i as f32 / 16.0;
                let px = ax + dx * t;
                let py = ay + dy * t;
                if let (Some(iv), Some(ov)) = (
                    sample_band_median3(
                        &smooth,
                        (w, h),
                        (px, py),
                        (in_nx, in_ny),
                        [0.040, 0.055, 0.070],
                    ),
                    sample_band_median3(
                        &smooth,
                        (w, h),
                        (px, py),
                        (-in_nx, -in_ny),
                        [0.040, 0.055, 0.070],
                    ),
                ) {
                    pol_sum += iv - ov;
                    int_sum += iv;
                    ext_sum += ov;
                    pol_n += 1;
                }
            }
            if pol_n > 0 {
                let inv_n = 1.0 / pol_n as f32;
                let polarity = if (pol_sum * inv_n) < -4.0 {
                    -1.0f32
                } else {
                    1.0f32
                };
                (polarity, ext_sum * inv_n, int_sum * inv_n, true)
            } else {
                (1.0f32, 0.0f32, 0.0f32, false)
            }
        };
        let ref_midpoint = 0.5 * (mean_ext_luma + mean_int_luma);

        let stations = 32usize;
        let search_r = 0.036f32;
        let steps = 22i32; // ~0.0016 norm step (~1 px at 640 px)
        let mut edge_pts: Vec<(f64, f64)> = Vec::with_capacity(stations);

        for i in 0..stations {
            let t = 0.08 + 0.84 * (i as f32 / (stations - 1) as f32);
            let px = ax + dx * t;
            let py = ay + dy * t;

            let mut best_k = 0i32;
            let mut best_score = 0.0f32;
            let mut profile = [0.0f32; 45]; // 2*22 + 1
            let mut signed_diff_profile = [0.0f32; 45];
            let mut v_out_profile = [0.0f32; 45];
            let mut valid_sample = [false; 45];

            for k in -steps..=steps {
                let off = (k as f32 / steps as f32) * search_r;
                let sx = (px + in_nx * off) * wf;
                let sy = (py + in_ny * off) * hf;
                if sx < 3.0 || sx >= wf - 3.0 || sy < 3.0 || sy >= hf - 3.0 {
                    continue;
                }

                let p_idx = (k + steps) as usize;
                valid_sample[p_idx] = true;

                let raw = if is_spine_side {
                    // Valley darkness relative to flanking paper
                    let c_val = sample_bilinear(&smooth, w, h, sx, sy);
                    let f1 = sample_bilinear(
                        &smooth,
                        w,
                        h,
                        (px + in_nx * (off + 0.045)) * wf,
                        (py + in_ny * (off + 0.045)) * hf,
                    );
                    let f2 = sample_bilinear(
                        &smooth,
                        w,
                        h,
                        (px + in_nx * (off - 0.045)) * wf,
                        (py + in_ny * (off - 0.045)) * hf,
                    );
                    (f1.min(f2) - c_val).max(0.0)
                } else {
                    // Polarity-consistent inward gradient + wider-band paper-vs-background check.
                    // Scores light-on-dark and dark-on-light edges symmetrically and suppresses
                    // thin printed borders/headers where wider bands do not confirm a real edge.
                    let step_n = 0.0045f32;
                    let cx = px + in_nx * off;
                    let cy = py + in_ny * off;
                    let v_in = sample_bilinear(
                        &smooth,
                        w,
                        h,
                        (cx + in_nx * step_n) * wf,
                        (cy + in_ny * step_n) * hf,
                    );
                    let v_out = sample_bilinear(
                        &smooth,
                        w,
                        h,
                        (cx - in_nx * step_n) * wf,
                        (cy - in_ny * step_n) * hf,
                    );
                    let band_in = sample_band_median3(
                        &smooth,
                        (w, h),
                        (cx, cy),
                        (in_nx, in_ny),
                        [0.012, 0.032, 0.050],
                    )
                    .unwrap_or(v_in);
                    let band_out = sample_band_median3(
                        &smooth,
                        (w, h),
                        (cx, cy),
                        (-in_nx, -in_ny),
                        [0.014, 0.022, 0.030],
                    )
                    .unwrap_or(v_out);
                    let signed_diff = (v_in - v_out) * side_polarity;
                    let signed_band = (band_in - band_out) * side_polarity;
                    signed_diff_profile[p_idx] = signed_diff;
                    v_out_profile[p_idx] = v_out;
                    if signed_diff > 0.0 && signed_band > 6.0 {
                        signed_diff * 0.72 + signed_band * 0.28
                    } else {
                        0.0
                    }
                };

                // Mild proximity prior so distant interior text lines don't beat the true border
                let prior = 1.0 - 0.14 * (off.abs() / search_r);
                let sc = raw * prior;
                profile[p_idx] = sc;
                if sc > best_score {
                    best_score = sc;
                    best_k = k;
                }
            }

            let min_resp = if is_spine_side { 12.0 } else { 14.0 };
            if best_score < min_resp {
                continue;
            }

            if !is_spine_side {
                // Reject inner peaks that follow an opposite-polarity drop from paper into
                // printed ink (symmetrically, dark paper into bright ink when side_polarity < 0).
                let mut valid_end = profile.len();
                let mut saw_outer_peak = false;
                for idx in 0..profile.len() {
                    if !valid_sample[idx] {
                        continue;
                    }
                    if profile[idx] >= min_resp {
                        saw_outer_peak = true;
                    }
                    let on_paper = if has_ref_luma {
                        (v_out_profile[idx] - ref_midpoint) * side_polarity > 0.0
                    } else {
                        saw_outer_peak
                    };
                    if on_paper && signed_diff_profile[idx] < -18.0 {
                        valid_end = idx;
                        break;
                    }
                }

                let mut valid_best_score = 0.0f32;
                let mut valid_best_idx = 0usize;
                for (idx, &sc) in profile[..valid_end].iter().enumerate() {
                    if sc > valid_best_score {
                        valid_best_score = sc;
                        valid_best_idx = idx;
                    }
                }
                if valid_best_score < min_resp {
                    continue;
                }

                // Prefer the outermost local peak in [0..valid_end] that clears `min_resp`,
                // passed `signed_band > 6.0` (guaranteed by profile[idx] > 0), and reaches
                // a bounded fraction of `valid_best_score` so weak desk texture cannot win.
                let peak_floor = (valid_best_score * 0.45).max(min_resp);
                let mut chosen_idx = valid_best_idx;
                for idx in 0..valid_end {
                    let sc = profile[idx];
                    if sc < peak_floor {
                        continue;
                    }
                    let left = if idx > 0 { profile[idx - 1] } else { 0.0 };
                    let right = if idx + 1 < valid_end {
                        profile[idx + 1]
                    } else {
                        0.0
                    };
                    if sc >= left && sc >= right {
                        chosen_idx = idx;
                        break;
                    }
                }
                best_k = chosen_idx as i32 - steps;
            }

            // Sub-pixel parabolic peak interpolation around best_k
            let idx = (best_k + steps) as usize;
            let mut sub_k = best_k as f32;
            if idx > 0 && idx + 1 < profile.len() {
                let y0 = profile[idx - 1];
                let y1 = profile[idx];
                let y2 = profile[idx + 1];
                let denom = y0 - 2.0 * y1 + y2;
                if denom.abs() > 1e-4 {
                    let delta = (0.5 * (y0 - y2) / denom).clamp(-0.5, 0.5);
                    sub_k += delta;
                }
            }

            let best_off = (sub_k / steps as f32) * search_r;
            edge_pts.push((
                (px + in_nx * best_off) as f64,
                (py + in_ny * best_off) as f64,
            ));
        }

        if edge_pts.len() >= 10
            && let Some((a, b, c)) = geometry::fit_huber_line(&edge_pts, 0.0045, 5, 1e-9)
        {
            // Ensure refined line didn't rotate wildly (> 8 deg) from the initial side
            let ref_tx = b as f32;
            let ref_ty = -a as f32;
            let dot = (ref_tx * tx + ref_ty * ty).abs();
            if dot >= (8.0f32).to_radians().cos() {
                fitted_lines[s] = BoundaryLine {
                    a: a as f32,
                    b: b as f32,
                    c: c as f32,
                    mx: def_mx,
                    my: def_my,
                    tx: ref_tx,
                    ty: ref_ty,
                    strength: 1.0,
                    is_virtual: false,
                };
            }
        }
    }

    let Some(tl) = intersect_lines(fitted_lines[0], fitted_lines[3]) else {
        return init_quad;
    };
    let Some(tr) = intersect_lines(fitted_lines[0], fitted_lines[1]) else {
        return init_quad;
    };
    let Some(br) = intersect_lines(fitted_lines[2], fitted_lines[1]) else {
        return init_quad;
    };
    let Some(bl) = intersect_lines(fitted_lines[2], fitted_lines[3]) else {
        return init_quad;
    };

    let refined = ScannerQuad {
        tl_x: tl.x,
        tl_y: tl.y,
        tr_x: tr.x,
        tr_y: tr.y,
        br_x: br.x,
        br_y: br.y,
        bl_x: bl.x,
        bl_y: bl.y,
    };

    if !is_plausible_quad(refined) {
        return init_quad;
    }

    // Reject if any single corner jumped more than 4.8% of the frame (protects against runaway snaps)
    let p_old = init_quad.points();
    let p_new = refined.points();
    for i in 0..4 {
        let d = ((p_old[i].0 - p_new[i].0).powi(2) + (p_old[i].1 - p_new[i].1).powi(2)).sqrt();
        if d > 0.048 {
            return init_quad;
        }
    }

    refined
}

fn check_side_is_spine_valley(
    img: &[f32],
    (w, h): (usize, usize),
    (ax, ay): (f32, f32),
    (bx, by): (f32, f32),
    (in_nx, in_ny): (f32, f32),
) -> bool {
    let wf = (w - 1).max(1) as f32;
    let hf = (h - 1).max(1) as f32;
    let mut valley_hits = 0usize;
    let mut valid = 0usize;

    for i in 1..15 {
        let t = i as f32 / 15.0;
        let px = ax + (bx - ax) * t;
        let py = ay + (by - ay) * t;
        let ix = (px + in_nx * 0.055) * wf;
        let iy = (py + in_ny * 0.055) * hf;
        let ox = (px - in_nx * 0.055) * wf;
        let oy = (py - in_ny * 0.055) * hf;
        if ix < 2.0
            || ix >= wf - 2.0
            || ox < 2.0
            || ox >= wf - 2.0
            || iy < 2.0
            || iy >= hf - 2.0
            || oy < 2.0
            || oy >= hf - 2.0
        {
            continue;
        }
        valid += 1;
        let v_in = sample_bilinear(img, w, h, ix, iy);
        let v_out = sample_bilinear(img, w, h, ox, oy);
        // Sample darkest point within ±2% of the line
        let mut c_min = 255.0f32;
        for k in -4..=4 {
            let off = k as f32 * 0.005;
            let cx = (px + in_nx * off) * wf;
            let cy = (py + in_ny * off) * hf;
            c_min = c_min.min(sample_bilinear(img, w, h, cx, cy));
        }
        if v_in.min(v_out) >= 92.0
            && (v_in - v_out).abs() <= 28.0
            && v_in.min(v_out) - c_min >= 12.0
        {
            valley_hits += 1;
        }
    }
    valid >= 8 && valley_hits * 2 >= valid
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn p80_of_5_matches_sort() {
        let cases: [[f32; 5]; 7] = [
            [1.0, 2.0, 3.0, 4.0, 5.0],
            [5.0, 4.0, 3.0, 2.0, 1.0],
            [10.0, 50.0, 30.0, 40.0, 20.0],
            [50.0, 50.0, 30.0, 40.0, 20.0],
            [7.0, 7.0, 7.0, 7.0, 7.0],
            [100.0, 10.0, 200.0, 150.0, 50.0],
            [12.5, 99.0, 99.0, 99.0, 0.0],
        ];
        for c in cases {
            let mut sorted = c;
            sorted.sort_by(|x, y| x.total_cmp(y));
            assert_eq!(p80_of_5(c), sorted[3], "failed for {c:?}");
            assert_eq!(median_of_5(c), sorted[2], "median failed for {c:?}");
        }
    }

    fn mean_err(a: ScannerQuad, b: ScannerQuad) -> f32 {
        let pa = a.points();
        let pb = b.points();
        (0..4)
            .map(|i| ((pa[i].0 - pb[i].0).powi(2) + (pa[i].1 - pb[i].1).powi(2)).sqrt())
            .sum::<f32>()
            * 0.25
    }

    fn render_printed_page(
        (w, h): (usize, usize),
        (page_luma, desk_luma, ink_luma): (u8, u8, u8),
        (x0, y0, x1, y1): (f32, f32, f32, f32),
        with_text: bool,
        with_inner_border: bool,
    ) -> Vec<u8> {
        let mut luma = vec![desk_luma; w * h];
        for y in 0..h {
            let ny = y as f32 / (h - 1) as f32;
            for x in 0..w {
                let nx = x as f32 / (w - 1) as f32;
                if nx >= x0 && nx <= x1 && ny >= y0 && ny <= y1 {
                    let mut val = page_luma;
                    if with_inner_border {
                        let bx0 = x0 + 0.024;
                        let bx1 = x1 - 0.024;
                        let by0 = y0 + 0.024;
                        let by1 = y1 - 0.024;
                        let in_box = nx >= bx0 && nx <= bx1 && ny >= by0 && ny <= by1;
                        let on_border = in_box
                            && ((nx - bx0).abs() < 0.005
                                || (bx1 - nx).abs() < 0.005
                                || (ny - by0).abs() < 0.005
                                || (by1 - ny).abs() < 0.005);
                        if on_border {
                            val = ink_luma;
                        }
                    }
                    if with_text {
                        let tx0 = x0 + 0.07;
                        let tx1 = x1 - 0.07;
                        let ty0 = y0 + 0.08;
                        let ty1 = y1 - 0.08;
                        if nx >= tx0 && nx <= tx1 && ny >= ty0 && ny <= ty1 {
                            let row_phase = ((ny - ty0) * 32.0) % 1.0;
                            if row_phase < 0.28 && ((nx * 48.0) as i32 % 7) != 0 {
                                val = ink_luma;
                            }
                        }
                    }
                    luma[y * w + x] = val;
                }
            }
        }
        luma
    }

    #[test]
    fn adaptive_thresholds_resist_dense_interior_text_inflation() {
        let w = 180usize;
        let h = 240usize;
        let luma = render_printed_page(
            (w, h),
            (232, 200, 28),
            (0.14, 0.12, 0.86, 0.88),
            true,
            false,
        );
        let (grid, gw, gh) = downsample_luma(&luma, w, h, 220);
        let smooth = gaussian_blur_3x3(&grid, gw, gh);
        let (_gx, _gy, mag) = compute_gradients(&smooth, gw, gh);
        let (high, low) = adaptive_edge_thresholds(&mag, gw, gh);

        // A 32-luma paper-to-desk step produces ~12 Sobel mag after 3x3 Gaussian blur;
        // dense interior text must not inflate high_thresh above it.
        assert!(
            high <= 11.5,
            "Dense printed text inflated high_thresh to {high:.2} (low={low:.2})"
        );
        assert!(low <= high * 0.55);
    }

    #[test]
    fn signed_polarity_scoring_prefers_outer_border_over_interior_text_quad() {
        let w = 180usize;
        let h = 240usize;
        let luma =
            render_printed_page((w, h), (232, 200, 25), (0.14, 0.12, 0.86, 0.88), true, true);
        let (grid, gw, gh) = downsample_luma(&luma, w, h, 220);
        let smooth = gaussian_blur_3x3(&grid, gw, gh);
        let (gx, gy, mag) = compute_gradients(&smooth, gw, gh);
        let (high, _low) = adaptive_edge_thresholds(&mag, gw, gh);

        let true_outer = ScannerQuad {
            tl_x: 0.14,
            tl_y: 0.12,
            tr_x: 0.86,
            tr_y: 0.12,
            br_x: 0.86,
            br_y: 0.88,
            bl_x: 0.14,
            bl_y: 0.88,
        };
        // Bogus quad formed by two interior text/border lines + two virtual frame edges on desk
        let text_plus_virtual = ScannerQuad {
            tl_x: 0.015,
            tl_y: 0.22,
            tr_x: 0.985,
            tr_y: 0.22,
            br_x: 0.985,
            br_y: 0.78,
            bl_x: 0.015,
            bl_y: 0.78,
        };
        // Bogus quad locked onto the inner printed border box (bright paper on both sides)
        let inner_border = ScannerQuad {
            tl_x: 0.164,
            tl_y: 0.144,
            tr_x: 0.836,
            tr_y: 0.144,
            br_x: 0.836,
            br_y: 0.856,
            bl_x: 0.164,
            bl_y: 0.856,
        };

        let grad = GradientGrid {
            img: &smooth,
            gx: &gx,
            gy: &gy,
            w: gw,
            h: gh,
        };
        let ctx = QuadScoreContext {
            high_thresh: high,
            spine: None,
            ml_quad: None,
            ml_confidence: 0.0,
        };
        let (outer_sc, outer_edge, _) = score_candidate_quad(true_outer, grad, ctx);
        let (virt_sc, virt_edge, _) = score_candidate_quad(text_plus_virtual, grad, ctx);
        let (inner_sc, inner_edge, _) = score_candidate_quad(inner_border, grad, ctx);

        assert!(
            outer_sc > virt_sc + 0.20,
            "Outer quad ({outer_sc:.3}, edge={outer_edge:.3}) must decisively beat text+virtual ({virt_sc:.3}, edge={virt_edge:.3})"
        );
        assert!(
            outer_sc > inner_sc + 0.20,
            "Outer quad ({outer_sc:.3}, edge={outer_edge:.3}) must decisively beat inner printed border ({inner_sc:.3}, edge={inner_edge:.3})"
        );
    }

    #[test]
    fn virtual_frame_edge_gating_credits_only_paper_to_border_and_caps_two_virtual_edges() {
        let w = 180usize;
        let h = 240usize;
        // Close-up page whose right edge genuinely extends to the camera border (x = 1.0)
        let luma_closeup =
            render_printed_page((w, h), (230, 60, 35), (0.16, 0.10, 1.00, 0.90), true, false);
        let (grid, gw, gh) = downsample_luma(&luma_closeup, w, h, 220);
        let smooth = gaussian_blur_3x3(&grid, gw, gh);
        let (gx, gy, mag) = compute_gradients(&smooth, gw, gh);
        let (high, _low) = adaptive_edge_thresholds(&mag, gw, gh);

        let one_virtual_paper = ScannerQuad {
            tl_x: 0.16,
            tl_y: 0.10,
            tr_x: 0.985,
            tr_y: 0.10,
            br_x: 0.985,
            br_y: 0.90,
            bl_x: 0.16,
            bl_y: 0.90,
        };
        let two_virtual_desk = ScannerQuad {
            tl_x: 0.015,
            tl_y: 0.10,
            tr_x: 0.985,
            tr_y: 0.10,
            br_x: 0.985,
            br_y: 0.90,
            bl_x: 0.015,
            bl_y: 0.90,
        };
        let grad = GradientGrid {
            img: &smooth,
            gx: &gx,
            gy: &gy,
            w: gw,
            h: gh,
        };
        let ctx = QuadScoreContext {
            high_thresh: high,
            spine: None,
            ml_quad: None,
            ml_confidence: 0.0,
        };
        let (one_v_sc, _, _) = score_candidate_quad(one_virtual_paper, grad, ctx);
        let (two_v_sc, _, _) = score_candidate_quad(two_virtual_desk, grad, ctx);
        assert!(
            one_v_sc > two_v_sc + 0.15,
            "1 genuine paper-border virtual edge ({one_v_sc:.3}) must outscore 2 virtual edges ({two_v_sc:.3})"
        );
        assert!(
            one_v_sc >= 0.55,
            "Close-up page with 1 genuine clipped border should remain strongly detected ({one_v_sc:.3})"
        );
    }

    #[test]
    fn refine_quad_highres_preserves_gt_on_low_contrast_and_dark_pages_with_inner_borders() {
        let w = 480usize;
        let h = 640usize;
        let gt = ScannerQuad {
            tl_x: 0.14,
            tl_y: 0.12,
            tr_x: 0.86,
            tr_y: 0.12,
            br_x: 0.86,
            br_y: 0.88,
            bl_x: 0.14,
            bl_y: 0.88,
        };

        // Low-contrast white page (232) on light desk (200) with dark inner printed border (25)
        let low_contrast =
            render_printed_page((w, h), (232, 200, 25), (0.14, 0.12, 0.86, 0.88), true, true);
        let refined_low = refine_quad_highres(&low_contrast, w, h, gt);
        let err_low = mean_err(refined_low, gt);
        assert!(
            err_low < 0.005,
            "refine_quad_highres pulled low-contrast GT onto inner border: err={err_low:.4}, quad={refined_low:?}"
        );

        // Dark document (48) on light desk (212) with bright inner printed border (225)
        let dark_doc =
            render_printed_page((w, h), (48, 212, 225), (0.14, 0.12, 0.86, 0.88), true, true);
        let refined_dark = refine_quad_highres(&dark_doc, w, h, gt);
        let err_dark = mean_err(refined_dark, gt);
        assert!(
            err_dark < 0.005,
            "refine_quad_highres pulled dark-doc GT onto inner border: err={err_dark:.4}, quad={refined_dark:?}"
        );

        // Also verify perturbed coarse quad on dark document snaps tightly to outer border
        let coarse_dark = ScannerQuad {
            tl_x: gt.tl_x - 0.015,
            tl_y: gt.tl_y + 0.014,
            tr_x: gt.tr_x + 0.014,
            tr_y: gt.tr_y - 0.013,
            br_x: gt.br_x - 0.014,
            br_y: gt.br_y + 0.015,
            bl_x: gt.bl_x + 0.013,
            bl_y: gt.bl_y - 0.014,
        };
        let snapped_dark = refine_quad_highres(&dark_doc, w, h, coarse_dark);
        let err_snapped = mean_err(snapped_dark, gt);
        assert!(
            err_snapped < 0.006,
            "refine_quad_highres should snap coarse dark-doc quad symmetrically: err={err_snapped:.4}, quad={snapped_dark:?}"
        );
    }

    fn render_bordered_page_inset(
        (w, h): (usize, usize),
        (desk_luma, page_luma, border_luma): (u8, u8, u8),
        (x0, y0, x1, y1): (f32, f32, f32, f32),
        border_inset: f32,
        border_width: f32,
    ) -> Vec<u8> {
        let mut luma = vec![desk_luma; w * h];
        for y in 0..h {
            let ny = y as f32 / (h - 1) as f32;
            for x in 0..w {
                let nx = x as f32 / (w - 1) as f32;
                if nx >= x0 && nx <= x1 && ny >= y0 && ny <= y1 {
                    let mut val = page_luma;
                    let bx0 = x0 + border_inset;
                    let bx1 = x1 - border_inset;
                    let by0 = y0 + border_inset;
                    let by1 = y1 - border_inset;
                    let in_outer = nx >= bx0 && nx <= bx1 && ny >= by0 && ny <= by1;
                    let in_inner = nx >= bx0 + border_width
                        && nx <= bx1 - border_width
                        && ny >= by0 + border_width
                        && ny <= by1 - border_width;
                    if in_outer && !in_inner {
                        val = border_luma;
                    }
                    luma[y * w + x] = val;
                }
            }
        }
        luma
    }

    #[test]
    fn refine_quad_highres_prefers_outer_page_edge_on_bordered_pages_across_desks() {
        let w = 480usize;
        let h = 640usize;
        let gt = ScannerQuad {
            tl_x: 0.14,
            tl_y: 0.12,
            tr_x: 0.86,
            tr_y: 0.12,
            br_x: 0.86,
            br_y: 0.88,
            bl_x: 0.14,
            bl_y: 0.88,
        };
        let perturbed = ScannerQuad {
            tl_x: gt.tl_x + 0.010,
            tl_y: gt.tl_y - 0.009,
            tr_x: gt.tr_x - 0.009,
            tr_y: gt.tr_y + 0.010,
            br_x: gt.br_x + 0.009,
            br_y: gt.br_y - 0.010,
            bl_x: gt.bl_x - 0.010,
            bl_y: gt.bl_y + 0.009,
        };

        // 0.8% dark printed border inset 2.2% on light wood (170->215), mid-gray (135->195),
        // and dark (60->220) desks, plus symmetric dark document on light desk (215->60).
        let cases = [
            ("light_wood", 170u8, 215u8, 25u8),
            ("mid_gray", 135u8, 195u8, 25u8),
            ("dark_desk", 60u8, 220u8, 25u8),
            ("dark_doc_on_light_desk", 215u8, 60u8, 225u8),
        ];

        for (label, desk, page, border) in cases {
            let luma = render_bordered_page_inset(
                (w, h),
                (desk, page, border),
                (gt.tl_x, gt.tl_y, gt.tr_x, gt.bl_y),
                0.022,
                0.008,
            );
            let refined = refine_quad_highres(&luma, w, h, perturbed);
            let err = mean_err(refined, gt);
            assert!(
                err < 0.008,
                "{label}: refine_quad_highres snapped to interior border instead of outer page edge: err={err:.4}, quad={refined:?}"
            );
        }
    }

    #[test]
    fn page_detect_workspace_reuses_buffers_and_matches_stateless_detection() {
        let mut ws = PageDetectWorkspace::new();
        let frame_a = render_open_book_fixture(640, 480, 5.0, 0.50);
        let res1 = detect_page_quad_with_workspace(&mut ws, &frame_a, 640, 480, None, 0.0);
        assert!(res1.detected);

        let ptrs = (
            ws.grid.as_ptr(),
            ws.smooth.as_ptr(),
            ws.gx.as_ptr(),
            ws.gy.as_ptr(),
            ws.mag.as_ptr(),
            ws.nms.as_ptr(),
            ws.lsd_visited.as_ptr(),
            ws.paper_mask.as_ptr(),
        );

        let res2 = detect_page_quad_with_workspace(&mut ws, &frame_a, 640, 480, None, 0.0);
        assert_eq!(ws.grid.as_ptr(), ptrs.0);
        assert_eq!(ws.smooth.as_ptr(), ptrs.1);
        assert_eq!(ws.gx.as_ptr(), ptrs.2);
        assert_eq!(ws.gy.as_ptr(), ptrs.3);
        assert_eq!(ws.mag.as_ptr(), ptrs.4);
        assert_eq!(ws.nms.as_ptr(), ptrs.5);
        assert_eq!(ws.lsd_visited.as_ptr(), ptrs.6);
        assert_eq!(ws.paper_mask.as_ptr(), ptrs.7);
        assert_eq!(res1.detected, res2.detected);
        assert_eq!(res1.spine_detected, res2.spine_detected);
        assert!((res1.confidence - res2.confidence).abs() < 1e-6);
        assert!(mean_err(res1.quad, res2.quad) < 1e-6);

        // Switching resolution (portrait 480x640) must resize cleanly without stale buffer data.
        let frame_b = render_printed_page(
            (480, 640),
            (232, 48, 30),
            (0.14, 0.12, 0.86, 0.88),
            true,
            false,
        );
        let res_b = detect_page_quad_with_workspace(&mut ws, &frame_b, 480, 640, None, 0.0);
        let res_b_tl = detect_page_quad(&frame_b, 480, 640, None, 0.0);
        assert!(res_b.detected);
        assert!((res_b.confidence - res_b_tl.confidence).abs() < 1e-6);
        assert!(mean_err(res_b.quad, res_b_tl.quad) < 1e-6);
    }

    #[test]
    fn corner_angle_score_matches_acos_across_plausible_range() {
        for skew in [0.0f32, 0.05, 0.12, 0.22, 0.30, 0.45] {
            let q = ScannerQuad {
                tl_x: 0.15 + skew * 0.2,
                tl_y: 0.15,
                tr_x: 0.85,
                tr_y: 0.15 + skew * 0.15,
                br_x: 0.85 - skew * 0.1,
                br_y: 0.85,
                bl_x: 0.15,
                bl_y: 0.85 - skew * 0.1,
            };
            let pts = q.points();
            let mut max_dev = 0.0f32;
            for i in 0..4 {
                let (px, py) = pts[(i + 3) % 4];
                let (cx, cy) = pts[i];
                let (nx, ny) = pts[(i + 1) % 4];
                let v1x = px - cx;
                let v1y = py - cy;
                let v2x = nx - cx;
                let v2y = ny - cy;
                let n1 = (v1x * v1x + v1y * v1y).sqrt().max(1e-5);
                let n2 = (v2x * v2x + v2y * v2y).sqrt().max(1e-5);
                let cos_a = ((v1x * v2x + v1y * v2y) / (n1 * n2)).clamp(-1.0, 1.0);
                let dev = (cos_a.acos().to_degrees() - 90.0).abs();
                max_dev = max_dev.max(dev);
            }
            let expected = (1.0 - max_dev / 38.0).clamp(0.0, 1.0);
            let actual = corner_angle_score(q);
            assert!(
                (actual - expected).abs() < 1e-3,
                "skew={skew}: expected={expected:.6}, actual={actual:.6}"
            );
        }
    }

    #[test]
    fn sample_bilinear_pair_matches_separate_sample_bilinear() {
        let w = 17usize;
        let h = 13usize;
        let a: Vec<f32> = (0..w * h).map(|i| (i % 29) as f32 * 3.25 - 12.0).collect();
        let b: Vec<f32> = (0..w * h).map(|i| (i % 19) as f32 * -2.5 + 40.0).collect();
        for &(fx, fy) in &[
            (0.0, 0.0),
            (3.25, 4.75),
            (15.9, 11.4),
            (16.0, 12.0),
            (-1.0, 20.0),
        ] {
            let (pa, pb) = sample_bilinear_pair(&a, &b, w, h, fx, fy);
            let sa = sample_bilinear(&a, w, h, fx, fy);
            let sb = sample_bilinear(&b, w, h, fx, fy);
            assert!((pa - sa).abs() < 1e-6);
            assert!((pb - sb).abs() < 1e-6);
        }
    }

    fn render_open_book_fixture(w: usize, h: usize, tilt_deg: f32, spine_x_rel: f32) -> Vec<u8> {
        let mut img = vec![48u8; w * h];
        let cx = 0.5f32;
        let cy = 0.5f32;
        let r = (-tilt_deg).to_radians();
        let c = r.cos();
        let s = r.sin();
        let bx0 = 0.05f32;
        let bx1 = 0.95f32;
        let by0 = 0.08f32;
        let by1 = 0.92f32;

        for py in 0..h {
            let ny = py as f32 / (h - 1) as f32;
            for px in 0..w {
                let nx = px as f32 / (w - 1) as f32;
                let dx = nx - cx;
                let dy = ny - cy;
                let lx = cx + dx * c - dy * s;
                let ly = cy + dx * s + dy * c;
                if lx >= bx0 && lx <= bx1 && ly >= by0 && ly <= by1 {
                    let d_spine = (lx - spine_x_rel).abs();
                    let spine_dip = 115.0 * (-((d_spine / 0.022).powi(2))).exp();
                    let mut val = 228.0 - spine_dip;
                    if d_spine > 0.06 && lx < bx1 - 0.06 && ly > by0 + 0.08 && ly < by1 - 0.08 {
                        let line_phase = ((ly - by0) * 28.0) % 1.0;
                        if line_phase < 0.22 && ((lx * 40.0) as i32 % 5) != 0 {
                            val -= 55.0;
                        }
                    }
                    img[py * w + px] = val.clamp(20.0, 250.0) as u8;
                } else {
                    let grain = (((px * 7 + py * 13) % 11) as f32) - 5.0;
                    img[py * w + px] = (52.0 + grain).clamp(20.0, 90.0) as u8;
                }
            }
        }
        img
    }

    #[test]
    fn line_edge_profile_inward_normals_match_quad_sides_for_angled_lines() {
        for deg in [-25.0f32, -12.0, 0.0, 14.0, 25.0] {
            let rad = deg.to_radians();
            let c = rad.cos();
            let s = rad.sin();
            let rot = |x: f32, y: f32| -> (f32, f32) {
                let dx = x - 0.5;
                let dy = y - 0.5;
                (0.5 + dx * c - dy * s, 0.5 + dx * s + dy * c)
            };
            let tl = rot(0.18, 0.16);
            let tr = rot(0.82, 0.16);
            let br = rot(0.82, 0.84);
            let bl = rot(0.18, 0.84);
            let pts = [tl, tr, br, bl];
            let buckets = [
                SideBucket::Top,
                SideBucket::Right,
                SideBucket::Bottom,
                SideBucket::Left,
            ];

            for side in 0..4 {
                let (ax, ay) = pts[side];
                let (bx, by) = pts[(side + 1) % 4];
                let dx = bx - ax;
                let dy = by - ay;
                let len = (dx * dx + dy * dy).sqrt();
                let exp_nx = -dy / len;
                let exp_ny = dx / len;

                // Test both signs of the normalized line equation (a, b, c) and (-a, -b, -c).
                for sign in [1.0f32, -1.0f32] {
                    let a = sign * (-dy / len);
                    let b = sign * (dx / len);
                    let cc = -(a * ax + b * ay);
                    let ln = BoundaryLine {
                        a,
                        b,
                        c: cc,
                        mx: 0.5 * (ax + bx),
                        my: 0.5 * (ay + by),
                        tx: dx / len,
                        ty: dy / len,
                        strength: 1.0,
                        is_virtual: false,
                    };
                    let (got_nx, got_ny) = LineEdgeProfile::inward_normal(ln, buckets[side]);
                    let dot = got_nx * exp_nx + got_ny * exp_ny;
                    assert!(
                        dot > 0.9999,
                        "Inward normal flipped for deg={deg}, side={side}, sign={sign}: expected=({exp_nx:.4},{exp_ny:.4}), got=({got_nx:.4},{got_ny:.4})"
                    );
                }
            }
        }
    }

    #[test]
    fn quad_luma_stats_lazy_percentiles_match_eager_mean() {
        let w = 160usize;
        let h = 200usize;
        let luma =
            render_printed_page((w, h), (232, 60, 28), (0.14, 0.12, 0.86, 0.88), true, false);
        let (grid, gw, gh) = downsample_luma(&luma, w, h, 160);
        let smooth = gaussian_blur_3x3(&grid, gw, gh);
        let q = ScannerQuad {
            tl_x: 0.14,
            tl_y: 0.12,
            tr_x: 0.86,
            tr_y: 0.12,
            br_x: 0.86,
            br_y: 0.88,
            bl_x: 0.14,
            bl_y: 0.88,
        };
        let (mean_lazy, p25_lazy, p75_lazy) = quad_luma_stats::<5>(q, &smooth, gw, gh, false);
        let (mean_eager, p25_eager, p75_eager) = quad_luma_stats::<5>(q, &smooth, gw, gh, true);
        assert!((mean_lazy - mean_eager).abs() < 1e-5);
        assert_eq!(p25_lazy, 0.0);
        assert_eq!(p75_lazy, 0.0);
        assert!(p25_eager > 0.0 && p75_eager >= p25_eager);
    }

    #[test]
    fn quad_luma_stats_3x3_and_5x5_match_on_linear_field_and_lazy_mode() {
        let w = 64usize;
        let h = 64usize;
        let mut img = vec![0.0f32; w * h];
        for y in 0..h {
            let ny = y as f32 / (h - 1) as f32;
            for x in 0..w {
                let nx = x as f32 / (w - 1) as f32;
                img[y * w + x] = 40.0 + 160.0 * nx + 40.0 * ny;
            }
        }
        let q = ScannerQuad {
            tl_x: 0.1,
            tl_y: 0.2,
            tr_x: 0.9,
            tr_y: 0.2,
            br_x: 0.9,
            br_y: 0.8,
            bl_x: 0.1,
            bl_y: 0.8,
        };
        // Midpoint of symmetric bilinear grid is (0.5, 0.5) => expected mean = 40 + 80 + 20 = 140.0
        let (m3_lazy, p25_3_lazy, p75_3_lazy) = quad_luma_stats::<3>(q, &img, w, h, false);
        let (m3_eager, p25_3_eager, p75_3_eager) = quad_luma_stats::<3>(q, &img, w, h, true);
        let (m5_lazy, p25_5_lazy, p75_5_lazy) = quad_luma_stats::<5>(q, &img, w, h, false);
        let (m5_eager, p25_5_eager, p75_5_eager) = quad_luma_stats::<5>(q, &img, w, h, true);

        assert!((m3_lazy - 140.0).abs() < 1e-3);
        assert!((m5_lazy - 140.0).abs() < 1e-3);
        assert!((m3_lazy - m3_eager).abs() < 1e-5);
        assert!((m5_lazy - m5_eager).abs() < 1e-5);
        assert_eq!((p25_3_lazy, p75_3_lazy), (0.0, 0.0));
        assert_eq!((p25_5_lazy, p75_5_lazy), (0.0, 0.0));
        assert!(p25_3_eager < m3_eager && m3_eager < p75_3_eager);
        assert!(p25_5_eager < m5_eager && m5_eager < p75_5_eager);
    }

    #[test]
    fn split_quad_at_spine_respects_008_and_005_margins() {
        // Vertical spine at x = 0.5: 1.0*x + 0.0*y - 0.5 = 0
        let sp = SpineCandidate {
            x0: 0.5,
            a: 1.0,
            b: 0.0,
            c: -0.5,
            score: 1.0,
            valley_fraction: 1.0,
        };

        // Quad with right side at signed distance +0.065 (accepted by 0.05, rejected by 0.08)
        let narrow_right = ScannerQuad {
            tl_x: 0.15,
            tl_y: 0.12,
            tr_x: 0.565,
            tr_y: 0.12,
            br_x: 0.565,
            br_y: 0.88,
            bl_x: 0.15,
            bl_y: 0.88,
        };
        assert!(split_quad_at_spine(narrow_right, sp, 0.08).is_none());
        let (left_05, right_05) =
            split_quad_at_spine(narrow_right, sp, 0.05).expect("0.05 margin splits narrow_right");
        assert!((left_05.tr_x - 0.5).abs() < 1e-5 && (left_05.br_x - 0.5).abs() < 1e-5);
        assert!((right_05.tl_x - 0.5).abs() < 1e-5 && (right_05.bl_x - 0.5).abs() < 1e-5);
        assert!((left_05.area() + right_05.area() - narrow_right.area()).abs() < 1e-5);

        // Wide quad spanning well beyond 0.08 on both sides produces identical halves for both margins
        let wide = ScannerQuad {
            tl_x: 0.10,
            tl_y: 0.12,
            tr_x: 0.90,
            tr_y: 0.12,
            br_x: 0.90,
            br_y: 0.88,
            bl_x: 0.10,
            bl_y: 0.88,
        };
        let halves_08 = split_quad_at_spine(wide, sp, 0.08).expect("0.08 margin splits wide");
        let halves_05 = split_quad_at_spine(wide, sp, 0.05).expect("0.05 margin splits wide");
        assert_eq!(halves_08, halves_05);
    }

    #[test]
    fn coarse_to_fine_scoring_matches_exhaustive_winner_on_single_sheet_and_open_book() {
        let fixtures: Vec<(&str, Vec<u8>, usize, usize)> = vec![
            (
                "single_sheet_high_contrast_text",
                render_printed_page(
                    (480, 640),
                    (232, 55, 28),
                    (0.14, 0.12, 0.86, 0.88),
                    true,
                    true,
                ),
                480,
                640,
            ),
            (
                "single_sheet_low_contrast_text",
                render_printed_page(
                    (480, 640),
                    (232, 195, 28),
                    (0.14, 0.12, 0.86, 0.88),
                    true,
                    false,
                ),
                480,
                640,
            ),
            (
                "single_sheet_closeup_border",
                render_printed_page(
                    (480, 640),
                    (230, 60, 35),
                    (0.16, 0.10, 1.00, 0.90),
                    true,
                    false,
                ),
                480,
                640,
            ),
            (
                "open_book_640x480_centered",
                render_open_book_fixture(640, 480, 0.0, 0.50),
                640,
                480,
            ),
            (
                "open_book_640x480_tilted_14deg",
                render_open_book_fixture(640, 480, 14.0, 0.30),
                640,
                480,
            ),
        ];

        for (name, luma, src_w, src_h) in fixtures {
            let (grid, w, h) = downsample_luma(&luma, src_w, src_h, 160);
            let smooth = gaussian_blur_3x3(&grid, w, h);
            let (gx, gy, mag) = compute_gradients(&smooth, w, h);
            let (high_thresh, low_thresh) = adaptive_edge_thresholds(&mag, w, h);
            let nms = non_max_suppress(&gx, &gy, &mag, w, h);
            let raw_segments = extract_line_segments(&gx, &gy, &nms, w, h, high_thresh, low_thresh);
            let merged_lines = merge_collinear_lines(&raw_segments);
            let valley_map = SpineValleyMap::build(&grid, w, h);
            let spine = detect_angled_spine_in_span(&valley_map, 0.12, 0.88);

            let line_bundle = assemble_line_quads(&merged_lines, spine);
            assert!(
                !line_bundle.quads.is_empty(),
                "fixture {name} should produce line quads"
            );

            let grad = GradientGrid {
                img: &smooth,
                gx: &gx,
                gy: &gy,
                w,
                h,
            };
            let ctx = QuadScoreContext {
                high_thresh,
                spine,
                ml_quad: None,
                ml_confidence: 0.0,
            };

            // Exhaustive exact scoring over all line quads
            let mut exh_best_q = ScannerQuad::full_frame();
            let mut exh_best_sc = -1.0f32;
            for &lq in &line_bundle.quads {
                let (sc, _, _) = score_candidate_quad(lq.quad, grad, ctx);
                if sc > exh_best_sc {
                    exh_best_sc = sc;
                    exh_best_q = lq.quad;
                }
            }

            // Coarse-to-fine scoring (LineEdgeProfile + top-6 exact re-scoring)
            let top_profiles = LineEdgeProfile::build_bucket(
                &line_bundle.tops,
                SideBucket::Top,
                grad,
                high_thresh,
            );
            let bottom_profiles = LineEdgeProfile::build_bucket(
                &line_bundle.bottoms,
                SideBucket::Bottom,
                grad,
                high_thresh,
            );
            let left_profiles = LineEdgeProfile::build_bucket(
                &line_bundle.lefts,
                SideBucket::Left,
                grad,
                high_thresh,
            );
            let right_profiles = LineEdgeProfile::build_bucket(
                &line_bundle.rights,
                SideBucket::Right,
                grad,
                high_thresh,
            );

            const TOP_K: usize = 6;
            let mut top_k: [(f32, ScannerQuad); TOP_K] = [(-1.0, ScannerQuad::full_frame()); TOP_K];
            let mut top_k_len = 0usize;
            for &lq in &line_bundle.quads {
                let csc = score_candidate_quad_coarse(
                    lq,
                    [
                        &top_profiles,
                        &bottom_profiles,
                        &left_profiles,
                        &right_profiles,
                    ],
                    grad.luma(),
                    ctx,
                );
                if top_k_len < TOP_K || csc > top_k[TOP_K - 1].0 {
                    let mut pos = top_k_len.min(TOP_K - 1);
                    if top_k_len < TOP_K {
                        top_k_len += 1;
                    }
                    while pos > 0 && csc > top_k[pos - 1].0 {
                        top_k[pos] = top_k[pos - 1];
                        pos -= 1;
                    }
                    top_k[pos] = (csc, lq.quad);
                }
            }

            let mut c2f_best_q = ScannerQuad::full_frame();
            let mut c2f_best_sc = -1.0f32;
            for &(_, cand) in &top_k[..top_k_len] {
                let (sc, _, _) = score_candidate_quad(cand, grad, ctx);
                if sc > c2f_best_sc {
                    c2f_best_sc = sc;
                    c2f_best_q = cand;
                }
            }

            let corner_diff = mean_err(exh_best_q, c2f_best_q);
            assert!(
                corner_diff < 1e-4 && (exh_best_sc - c2f_best_sc).abs() < 1e-5,
                "Coarse-to-fine diverged on {name}: corner_diff={corner_diff:.5}, exh_sc={exh_best_sc:.4}, c2f_sc={c2f_best_sc:.4}\nexh={exh_best_q:?}\nc2f={c2f_best_q:?}"
            );
        }
    }

    #[test]
    fn shared_quad_scoring_helpers_preserve_classification_polarity_lazy_overrides_and_aggregation()
    {
        let spine = SpineCandidate {
            x0: 0.50,
            a: 1.0,
            b: 0.0,
            c: -0.50,
            score: 0.80,
            valley_fraction: 1.0,
        };
        let quad = ScannerQuad {
            tl_x: 0.01,
            tl_y: 0.10,
            tr_x: 0.50,
            tr_y: 0.10,
            br_x: 0.50,
            br_y: 0.90,
            bl_x: 0.01,
            bl_y: 0.90,
        };
        let flags = classify_quad_sides(quad.points(), Some(spine));
        assert_eq!(flags.side_on_frame, [false, false, false, true]);
        assert!(flags.any_on_frame);
        assert_eq!(flags.side_on_spine, [false, true, false, false]);
        assert!(flags.aligned_to_spine);

        // Dark-on-light polarity requires >= 2 negative non-spine/non-frame sides and sum < -6.0.
        let (pol_dark, neg_dark, pos_dark) =
            infer_quad_polarity(flags, [-12.0, 20.0, -10.0, 25.0], [10.0; 4]);
        assert_eq!(pol_dark, -1.0);
        assert_eq!((neg_dark, pos_dark), (2, 0));
        let (pol_light, neg_light, pos_light) =
            infer_quad_polarity(flags, [12.0, -20.0, 10.0, -25.0], [10.0; 4]);
        assert_eq!(pol_light, 1.0);
        assert_eq!((neg_light, pos_light), (0, 2));

        // Lazy closures only execute for their matching branch (frame vs normal side).
        let mut border_calls = Vec::new();
        let mut near_calls = Vec::new();
        let mut side_scores = [0.50, 0.20, 0.50, 0.10];
        let (polarity_good, virtual_count) = apply_side_score_overrides(
            &mut side_scores,
            SideScoreStats {
                flags,
                mean_diff: [10.0, 0.0, 5.0, 0.0],
                valid_c: [10.0; 4],
            },
            1.0,
            (190.0, 210.0),
            Some(spine),
            |s| {
                border_calls.push(s);
                (195.0, 205.0)
            },
            |s| {
                near_calls.push(s);
                Some(if s == 0 { 9.0 } else { 4.0 })
            },
        );
        assert_eq!(border_calls, vec![3]);
        assert_eq!(near_calls, vec![0, 2]);
        assert_eq!(virtual_count, 1);
        assert!((side_scores[1] - (0.68 + 0.25 * 0.80)).abs() < 1e-6);
        assert!((side_scores[3] - 0.28).abs() < 1e-6);
        assert!((polarity_good - 2.95).abs() < 1e-6);

        let (total, edge_score, aligned) = aggregate_quad_score(
            quad,
            side_scores,
            QuadPolaritySummary {
                polarity: 1.0,
                neg_sides: 0,
                polarity_good,
                virtual_count,
                aligned_to_spine: flags.aligned_to_spine,
            },
            200.0,
            QuadScoreContext {
                high_thresh: 0.0,
                spine: Some(spine),
                ml_quad: Some(quad),
                ml_confidence: 0.80,
            },
        );
        assert!(aligned);
        assert!(edge_score > 0.0 && edge_score <= 1.0);
        assert!(total > 0.0 && total <= 1.0);
    }

    #[test]
    fn refine_quad_highres_centers_horizontal_book_spine_and_preserves_single_page() {
        let w = 480usize;
        let h = 640usize;
        let bx0 = (0.14 * w as f32).round() as usize;
        let bx1 = (0.86 * w as f32).round() as usize;
        let by0 = (0.08 * h as f32).round() as usize;
        let by1 = (0.92 * h as f32).round() as usize;
        let spine_y = h / 2; // y_norm = 0.50

        let mut spread = vec![44u8; w * h];
        for y in by0..by1 {
            for x in bx0..bx1 {
                let dy = (y as f32 - spine_y as f32).abs();
                let dip = 120.0 * (-((dy / 6.0).powi(2))).exp();
                spread[y * w + x] = (224.0 - dip).clamp(20.0, 245.0) as u8;
            }
        }

        // Top page: spine is side 2 (bottom edge), perturbed down by +0.008 (0.8% error)
        let top_gt = ScannerQuad {
            tl_x: 0.14,
            tl_y: 0.08,
            tr_x: 0.86,
            tr_y: 0.08,
            br_x: 0.86,
            br_y: 0.50,
            bl_x: 0.14,
            bl_y: 0.50,
        };
        let top_perturbed = ScannerQuad {
            br_y: 0.508,
            bl_y: 0.506,
            ..top_gt
        };
        let top_init_spine_err =
            0.5 * ((top_perturbed.br_y - 0.50).abs() + (top_perturbed.bl_y - 0.50).abs());
        let top_refined = refine_quad_highres(&spread, w, h, top_perturbed);
        let top_ref_spine_err =
            0.5 * ((top_refined.br_y - 0.50).abs() + (top_refined.bl_y - 0.50).abs());
        assert!(
            top_ref_spine_err < top_init_spine_err && top_ref_spine_err < 0.004,
            "Horizontal top-page spine error should improve: init={top_init_spine_err:.4}, refined={top_ref_spine_err:.4}, quad={top_refined:?}"
        );

        // Bottom page: spine is side 0 (top edge), perturbed up by -0.008 (0.8% error)
        let bot_gt = ScannerQuad {
            tl_x: 0.14,
            tl_y: 0.50,
            tr_x: 0.86,
            tr_y: 0.50,
            br_x: 0.86,
            br_y: 0.92,
            bl_x: 0.14,
            bl_y: 0.92,
        };
        let bot_perturbed = ScannerQuad {
            tl_y: 0.492,
            tr_y: 0.494,
            ..bot_gt
        };
        let bot_init_spine_err =
            0.5 * ((bot_perturbed.tl_y - 0.50).abs() + (bot_perturbed.tr_y - 0.50).abs());
        let bot_refined = refine_quad_highres(&spread, w, h, bot_perturbed);
        let bot_ref_spine_err =
            0.5 * ((bot_refined.tl_y - 0.50).abs() + (bot_refined.tr_y - 0.50).abs());
        assert!(
            bot_ref_spine_err < bot_init_spine_err && bot_ref_spine_err < 0.004,
            "Horizontal bottom-page spine error should improve: init={bot_init_spine_err:.4}, refined={bot_ref_spine_err:.4}, quad={bot_refined:?}"
        );

        // Single page with dark outer desk and inner printed borders must keep accuracy
        let single =
            render_printed_page((w, h), (226, 48, 30), (0.14, 0.10, 0.86, 0.90), true, true);
        let single_gt = ScannerQuad {
            tl_x: 0.14,
            tl_y: 0.10,
            tr_x: 0.86,
            tr_y: 0.10,
            br_x: 0.86,
            br_y: 0.90,
            bl_x: 0.14,
            bl_y: 0.90,
        };
        let single_refined = refine_quad_highres(&single, w, h, single_gt);
        let single_err = mean_err(single_refined, single_gt);
        assert!(
            single_err < 0.005,
            "Single page with dark borders regressed under 4-side spine check: err={single_err:.4}, quad={single_refined:?}"
        );
    }

    #[test]
    fn spread_early_gating_and_sampled_horizontal_valley_map_preserve_accuracy() {
        // 1. Centered open book (spine_x_rel = 0.50) -> detected as double-page spread
        let centered = render_open_book_fixture(640, 480, 0.0, 0.50);
        let res_c = detect_page_quad(&centered, 640, 480, None, 0.0);
        assert!(
            res_c.detected && res_c.is_double_page,
            "Centered open book should split as double page: {res_c:?}"
        );

        // 2. Tilted unbalanced open book (spine_x_rel = 0.28) -> rejected as double-page spread
        let tilted_unbalanced = render_open_book_fixture(640, 480, 12.0, 0.28);
        let res_tu = detect_page_quad(&tilted_unbalanced, 640, 480, None, 0.0);
        assert!(
            !res_tu.is_double_page,
            "Tilted unbalanced book (spine_x_rel=0.28) should not split: {res_tu:?}"
        );

        // 3. Portrait A4 single page (480x640, W/H ~ 0.707) -> HorizontalSpineValleyMap aborts early
        let a4_single = render_printed_page(
            (480, 640),
            (225, 48, 40),
            (0.11, 0.07, 0.89, 0.93),
            false,
            false,
        );
        let (grid, gw, gh) = downsample_luma(&a4_single, 480, 640, 160);
        assert!(
            HorizontalSpineValleyMap::build_for_quad(
                LumaGrid {
                    img: &grid,
                    w: gw,
                    h: gh,
                },
                (0.17, 0.83),
                (22, 43),
                10.0,
            )
            .is_none(),
            "Clean portrait A4 single page should abort HorizontalSpineValleyMap::build_for_quad early"
        );
        let res_a4 = detect_page_quad(&a4_single, 480, 640, None, 0.0);
        assert!(
            res_a4.detected && !res_a4.is_double_page,
            "Portrait A4 single page should not trigger horizontal spread: {res_a4:?}"
        );
    }

    #[test]
    fn sample_bilinear_matches_exact_interpolation_on_boundary_fractional_and_nan_inputs() {
        let w = 4usize;
        let h = 3usize;
        // Linear ramp f(x, y) = 10*x + 100*y so bilinear interpolation is exact everywhere.
        let mut img = vec![0.0f32; w * h];
        for y in 0..h {
            for x in 0..w {
                img[y * w + x] = (x * 10 + y * 100) as f32;
            }
        }

        // Exact corners & boundaries
        assert!((sample_bilinear(&img, w, h, 0.0, 0.0) - 0.0).abs() < 1e-6);
        assert!((sample_bilinear(&img, w, h, 3.0, 2.0) - 230.0).abs() < 1e-6);
        assert!((sample_bilinear(&img, w, h, -5.0, -2.0) - 0.0).abs() < 1e-6);
        assert!((sample_bilinear(&img, w, h, 99.0, 99.0) - 230.0).abs() < 1e-6);

        // Fractional interior samples
        assert!((sample_bilinear(&img, w, h, 1.25, 0.75) - 87.5).abs() < 1e-5);
        assert!((sample_bilinear(&img, w, h, 2.5, 1.5) - 175.0).abs() < 1e-5);

        // Non-finite NaN inputs must not panic (saturating to 0 index just like NaN.floor() as usize)
        let nan_x = sample_bilinear(&img, w, h, f32::NAN, 1.0);
        let nan_y = sample_bilinear(&img, w, h, 1.0, f32::NAN);
        assert!(nan_x.is_nan() && nan_y.is_nan());
    }

    #[test]
    fn deferred_snap_preserves_single_page_and_tilted_open_book_spread() {
        // 1. Tilted balanced open book (10 deg tilt, centered spine) -> splits as double page
        let tilted_balanced = render_open_book_fixture(640, 480, 10.0, 0.50);
        let res_tb = detect_page_quad(&tilted_balanced, 640, 480, None, 0.0);
        assert!(
            res_tb.detected && res_tb.is_double_page && res_tb.secondary_quad.is_some(),
            "Tilted balanced open book should split as double page: {res_tb:?}"
        );
        let right_q = res_tb.secondary_quad.unwrap();
        assert!(
            res_tb.quad.area() > 0.12 && right_q.area() > 0.12,
            "Both spread pages must have substantial area: left={:.3}, right={:.3}",
            res_tb.quad.area(),
            right_q.area()
        );

        // 2. Single printed page -> falls through to Stage 7 snapping and stays single-page
        let single = render_printed_page(
            (480, 640),
            (226, 46, 35),
            (0.12, 0.08, 0.88, 0.92),
            true,
            false,
        );
        let gt = ScannerQuad {
            tl_x: 0.12,
            tl_y: 0.08,
            tr_x: 0.88,
            tr_y: 0.08,
            br_x: 0.88,
            br_y: 0.92,
            bl_x: 0.12,
            bl_y: 0.92,
        };
        let res_s = detect_page_quad(&single, 480, 640, None, 0.0);
        assert!(
            res_s.detected && !res_s.is_double_page && res_s.secondary_quad.is_none(),
            "Single page must remain single-page after deferred snap: {res_s:?}"
        );
        let err = mean_err(res_s.quad, gt);
        assert!(
            err < 0.025,
            "Single page corner accuracy regressed: err={err:.4}, quad={:?}",
            res_s.quad
        );
    }

    #[test]
    fn score_spine_cells_respects_vertical_vs_horizontal_thresholds_and_std_guard() {
        // 1. Paper luma between 72.0 and 76.0 passes vertical (72.0) but fails horizontal (76.0).
        let dim_paper_cells = [SpineCell {
            valley: 20.0,
            center: 50.0,
            flank_min: 74.0,
            flank_max: 95.0,
        }; 20];
        let mut flank_mins_v = [74.0f32; 20];
        let (v_score, v_frac) =
            score_spine_cells::<20>(&dim_paper_cells, &mut flank_mins_v, 7.5, 72.0, 14, 8, 6);
        assert!(
            v_score > 0.5 && (v_frac - 1.0).abs() < 1e-6,
            "Vertical threshold (72.0) should accept flank_min=74.0: score={v_score}, vfrac={v_frac}"
        );
        let mut flank_mins_h = [74.0f32; 20];
        let (h_score, h_frac) =
            score_spine_cells::<20>(&dim_paper_cells, &mut flank_mins_h, 7.5, 76.0, 14, 10, 8);
        assert_eq!(
            (h_score, h_frac),
            (0.0, 0.0),
            "Horizontal threshold (76.0) must reject flank_min=74.0"
        );

        // 2. High center luma variance (std_c > 42.0) must be rejected.
        let mut alternating_cells = [SpineCell {
            valley: 25.0,
            center: 40.0,
            flank_min: 200.0,
            flank_max: 210.0,
        }; 20];
        for (idx, cell) in alternating_cells.iter_mut().enumerate() {
            cell.center = if idx % 2 == 0 { 30.0 } else { 150.0 };
        }
        let mut flank_mins_alt = [200.0f32; 20];
        assert!(luma_std_dev(&[30.0, 150.0]) > 42.0);
        assert_eq!(
            score_spine_cells::<20>(&alternating_cells, &mut flank_mins_alt, 7.5, 72.0, 14, 8, 6),
            (0.0, 0.0),
            "Alternating text/paper center variance (std_c > 42.0) must be rejected"
        );
    }

    #[test]
    fn continuous_gutter_checks_std_guard_and_horizontal_margin_dip_gating() {
        let w = 160usize;
        let h = 160usize;
        let top_q = ScannerQuad {
            tl_x: 0.1,
            tl_y: 0.1,
            tr_x: 0.9,
            tr_y: 0.1,
            br_x: 0.9,
            br_y: 0.5,
            bl_x: 0.1,
            bl_y: 0.5,
        };
        let bot_q = ScannerQuad {
            tl_x: 0.1,
            tl_y: 0.5,
            tr_x: 0.9,
            tr_y: 0.5,
            br_x: 0.9,
            br_y: 0.9,
            bl_x: 0.1,
            bl_y: 0.9,
        };
        // Full-width horizontal crease along y = 0.5 (0*x + 1*y - 0.5 = 0).
        let mut img_full = vec![220.0f32; w * h];
        let y_mid = h / 2;
        for y in (y_mid - 1)..=(y_mid + 1) {
            for x in 0..w {
                img_full[y * w + x] = 175.0;
            }
        }
        assert!(
            has_continuous_horizontal_spine_gutter(
                (0.0, 1.0, -0.5),
                top_q,
                bot_q,
                LumaGrid {
                    img: &img_full,
                    w,
                    h,
                },
            ),
            "Full edge-to-edge horizontal crease should pass margin dip gating"
        );

        // Missing left/right margin dips (like printed text stopping at margins) must fail.
        let mut img_no_margins = vec![220.0f32; w * h];
        let x0 = (w as f32 * 0.20) as usize;
        let x1 = (w as f32 * 0.80) as usize;
        for y in (y_mid - 1)..=(y_mid + 1) {
            for x in x0..x1 {
                img_no_margins[y * w + x] = 175.0;
            }
        }
        assert!(
            !has_continuous_horizontal_spine_gutter(
                (0.0, 1.0, -0.5),
                top_q,
                bot_q,
                LumaGrid {
                    img: &img_no_margins,
                    w,
                    h,
                },
            ),
            "Horizontal crease missing margin dips must be rejected"
        );

        // High center luma variance (std_c > 42.0) along horizontal crease must fail.
        let mut img_noisy_center = vec![220.0f32; w * h];
        for y in (y_mid - 1)..=(y_mid + 1) {
            for x in 0..w {
                img_noisy_center[y * w + x] = if (x / 4) % 2 == 0 { 40.0 } else { 190.0 };
            }
        }
        assert!(
            !has_continuous_horizontal_spine_gutter(
                (0.0, 1.0, -0.5),
                top_q,
                bot_q,
                LumaGrid {
                    img: &img_noisy_center,
                    w,
                    h,
                },
            ),
            "Horizontal crease with center std_c > 42.0 must be rejected"
        );
    }

    #[test]
    fn wide_span_deduplication_and_bounds_behave_consistently() {
        let q = ScannerQuad {
            tl_x: 0.10,
            tl_y: 0.12,
            tr_x: 0.90,
            tr_y: 0.12,
            br_x: 0.90,
            br_y: 0.88,
            bl_x: 0.10,
            bl_y: 0.88,
        };
        let (sx0, sx1) = wide_span_x_bounds(q);
        assert!((sx0 - 0.308).abs() < 1e-4 && (sx1 - 0.692).abs() < 1e-4);

        let mut scanned = [(0.0, 0.0, 0.0, 0.0); 4];
        let mut len = 0usize;
        assert!(try_record_wide_span(
            &mut scanned,
            &mut len,
            (0.12, 0.88, sx0, sx1)
        ));
        assert_eq!(len, 1);
        // Within tolerance (dy <= 0.04, dx <= 0.03) -> deduplicated.
        assert!(!try_record_wide_span(
            &mut scanned,
            &mut len,
            (0.15, 0.85, sx0 + 0.02, sx1 - 0.02)
        ));
        assert_eq!(len, 1);
        // Outside tolerance -> recorded as distinct span.
        assert!(try_record_wide_span(
            &mut scanned,
            &mut len,
            (0.20, 0.88, sx0, sx1)
        ));
        assert_eq!(len, 2);
    }
}
