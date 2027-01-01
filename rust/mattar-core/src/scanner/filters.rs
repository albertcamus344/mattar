use crate::scanner::{ScanFilterKind, for_each_row_chunk_mut};

/// Validates RGBA buffer geometry, rejecting zero dimensions, `w * h * 4` overflow, and
/// truncated buffers. Returns the pixel count on success.
#[inline]
pub(crate) fn checked_rgba_len(w: usize, h: usize, len: usize) -> Option<usize> {
    if w == 0 || h == 0 {
        return None;
    }
    let n = w.checked_mul(h)?;
    let bytes = n.checked_mul(4)?;
    (len >= bytes).then_some(n)
}

/// Clamps a caller-supplied strength to `[0, 1]`, treating non-finite (`NaN`/`Inf`) input as `0`.
#[inline]
pub(crate) fn sanitize_unit(v: f32) -> f32 {
    if v.is_finite() {
        v.clamp(0.0, 1.0)
    } else {
        0.0
    }
}

/// Applies the selected document enhancement filter in-place on an RGBA8888 buffer,
/// optionally reusing a precomputed 256-bin luma histogram to avoid a separate full-buffer scan.
/// Set `neutralize_cast` to `false` when the input buffer has already been LAB-cleaned.
pub(crate) fn apply_filter_with_hist(
    rgba: &mut [u8],
    w: usize,
    h: usize,
    filter: ScanFilterKind,
    precomputed_hist: Option<&[u64; 256]>,
    neutralize_cast: bool,
) {
    if checked_rgba_len(w, h, rgba.len()).is_none() {
        return;
    }
    match filter {
        ScanFilterKind::Original => {}
        ScanFilterKind::BwDocument => apply_sauvola_bw(rgba, w, h, precomputed_hist),
        ScanFilterKind::EnhancedColor => apply_color_pipeline(
            rgba,
            w,
            h,
            precomputed_hist,
            neutralize_cast,
            ENHANCED_COLOR_PARAMS,
        ),
        ScanFilterKind::Grayscale => apply_grayscale(rgba, w, h, precomputed_hist),
        ScanFilterKind::Whiteboard => apply_color_pipeline(
            rgba,
            w,
            h,
            precomputed_hist,
            neutralize_cast,
            WHITEBOARD_PARAMS,
        ),
        ScanFilterKind::WarmPaper => apply_warm_paper(rgba, w, h, precomputed_hist),
    }
}

#[derive(Clone, Copy)]
struct SauvolaParams {
    k_sauvola: f32,
    inv_r_dyn: f32,
    allow_dark_guard: bool,
    global_mid: f32,
}

impl SauvolaParams {
    #[inline(always)]
    fn eval(self, sum: f32, sq: f32, inv_area: f32, lum: f32) -> u8 {
        let mean = sum * inv_area;
        let var = (sq * inv_area - mean * mean).max(0.0);
        let std_dev = var.sqrt();

        // Blank-paper guard: in very low-variance bright regions, snap cleanly to white
        // so subtle paper texture never turns into dark speckles.
        if std_dev < 4.5 && mean > 150.0 && lum > mean - 12.0 {
            255u8
        } else {
            let sauvola_thresh = (mean * (1.0 + self.k_sauvola * (std_dev * self.inv_r_dyn - 1.0)))
                .clamp(28.0, 236.0);
            // Dark-solid guard: smoothly blend the local threshold toward the global
            // ink-background midpoint when local variance is low and the neighborhood
            // is genuinely dark, preventing hollowing and halo seams in wide dark fills
            // without darkening shadowed gray paper margins.
            let thresh = if self.allow_dark_guard && mean < 88.0 && std_dev < 68.0 {
                let std_w = 1.0 - smoothstep(24.0, 68.0, std_dev);
                let mean_w = 1.0 - smoothstep(55.0, 88.0, mean);
                let dark_blend = std_w * mean_w;
                if self.global_mid > sauvola_thresh {
                    sauvola_thresh + (self.global_mid - sauvola_thresh) * dark_blend
                } else {
                    sauvola_thresh
                }
            } else {
                sauvola_thresh
            };
            let diff = lum - thresh;
            if diff >= 8.0 {
                255u8
            } else if diff <= -14.0 {
                0u8
            } else {
                (((diff + 14.0) * (255.0 / 22.0)).round()).clamp(0.0, 255.0) as u8
            }
        }
    }
}

/// Extracts rounded BT.601 luma into a dense `u8` buffer across up to 4 workers on native targets,
/// optionally fusing 256-bin histogram accumulation (matching `compute_luma_histogram`) so callers
/// never scan the full RGBA buffer twice.
fn extract_luma_and_optional_hist(
    rgba: &[u8],
    n: usize,
    need_hist: bool,
) -> (Vec<u8>, Option<[u64; 256]>) {
    let pixels = rgba[..n * 4].as_chunks::<4>().0;
    let mut luma = vec![0u8; n];

    #[cfg(not(target_arch = "wasm32"))]
    {
        let workers = crate::scanner::scanner_worker_count(n, 65_536);
        if workers > 1 {
            let chunk_px = n.div_ceil(workers);
            if need_hist {
                let mut partials = vec![[0u64; 256]; workers];
                let tasks: Vec<_> = partials
                    .iter_mut()
                    .zip(luma.chunks_mut(chunk_px))
                    .zip(pixels.chunks(chunk_px))
                    .map(|((hist_slot, luma_chunk), px_chunk)| {
                        move || {
                            let mut local = [0u64; 256];
                            for (dst, px) in luma_chunk.iter_mut().zip(px_chunk) {
                                let acc =
                                    px[0] as u32 * 77 + px[1] as u32 * 150 + px[2] as u32 * 29;
                                let y = ((acc + 128) >> 8).min(255) as u8;
                                *dst = y;
                                local[usize::from(y)] += 1;
                            }
                            *hist_slot = local;
                        }
                    })
                    .collect();
                crate::scanner::run_scanner_tasks(tasks);
                let mut hist = [0u64; 256];
                for p in &partials {
                    for i in 0..256 {
                        hist[i] += p[i];
                    }
                }
                return (luma, Some(hist));
            } else {
                let tasks: Vec<_> = luma
                    .chunks_mut(chunk_px)
                    .zip(pixels.chunks(chunk_px))
                    .map(|(luma_chunk, px_chunk)| {
                        move || {
                            for (dst, px) in luma_chunk.iter_mut().zip(px_chunk) {
                                let acc =
                                    px[0] as u32 * 77 + px[1] as u32 * 150 + px[2] as u32 * 29;
                                *dst = ((acc + 128) >> 8).min(255) as u8;
                            }
                        }
                    })
                    .collect();
                crate::scanner::run_scanner_tasks(tasks);
                return (luma, None);
            }
        }
    }

    if need_hist {
        let mut hist = [0u64; 256];
        for (dst, px) in luma.iter_mut().zip(pixels) {
            let acc = px[0] as u32 * 77 + px[1] as u32 * 150 + px[2] as u32 * 29;
            let y = ((acc + 128) >> 8).min(255) as u8;
            *dst = y;
            hist[usize::from(y)] += 1;
        }
        (luma, Some(hist))
    } else {
        for (dst, px) in luma.iter_mut().zip(pixels) {
            let acc = px[0] as u32 * 77 + px[1] as u32 * 150 + px[2] as u32 * 29;
            *dst = ((acc + 128) >> 8).min(255) as u8;
        }
        (luma, None)
    }
}

/// Integral-image Sauvola / Wolf-Jolion hybrid adaptive binarization:
/// - Adaptive window radius preserves fine 8pt text strokes next to bold headers.
/// - Low-variance blank-paper guard eliminates salt-and-pepper noise in clean margins.
/// - Soft anti-aliased stroke ramp keeps small glyphs smooth and readable.
///
/// The window sums are accumulated with a separable two-stage sliding-sum formulation
/// (row windows first, then column windows), which allows the output rows to be processed
/// in parallel across worker threads while keeping every per-pixel sum exact and
/// deterministic regardless of the worker count.
fn apply_sauvola_bw(rgba: &mut [u8], w: usize, h: usize, precomputed_hist: Option<&[u64; 256]>) {
    let Some(n) = checked_rgba_len(w, h, rgba.len()) else {
        return;
    };
    let (luma, fused_hist) = extract_luma_and_optional_hist(rgba, n, precomputed_hist.is_none());

    // Global luminance anchors prevent Sauvola from hollowing out uniform dark solids
    // wider than the local window (2 * radius + 1) while leaving blank or shadowed gray
    // paper margins untouched.
    let effective_hist = precomputed_hist.or(fused_hist.as_ref());
    let (p_low, p_high) = luma_percentiles(&rgba[..n * 4], 0.02, 0.94, effective_hist);
    let params = SauvolaParams {
        k_sauvola: 0.20f32,
        inv_r_dyn: 1.0f32 / 128.0f32,
        allow_dark_guard: !(p_low >= 75.0 && (p_high - p_low) < 25.0),
        global_mid: (0.5 * (p_low + p_high)).clamp(96.0, 165.0),
    };

    // Window sized to preserve fine 8pt text while still spanning typical headers
    let radius = (w.min(h) / 36).clamp(9, 26);
    let stride = w + 1;
    let ring_h = 2 * radius + 2;
    let row_stride = w * 4;
    let luma_slice: &[u8] = &luma;

    for_each_row_chunk_mut(rgba, h, row_stride, 64, |y_start, chunk| {
        let chunk_rows = chunk.len() / row_stride;
        if chunk_rows == 0 {
            return;
        }
        let y_end = y_start + chunk_rows;

        let mut ring_sum = vec![0u32; ring_h * stride];
        let mut ring_sq = vec![0u64; ring_h * stride];
        let mut filled_rows = y_start.saturating_sub(radius);

        for y in y_start..y_end {
            let y0 = y.saturating_sub(radius);
            let y1 = (y + radius).min(h - 1);

            while filled_rows <= y1 {
                let prev_slot = (filled_rows % ring_h) * stride;
                let next_row = filled_rows + 1;
                let next_slot = (next_row % ring_h) * stride;
                let src_row = &luma_slice[filled_rows * w..(filled_rows + 1) * w];

                ring_sum[next_slot] = 0;
                ring_sq[next_slot] = 0;
                let mut row_s = 0u32;
                let mut row_sq = 0u64;
                for (x, &lv) in src_row.iter().enumerate() {
                    let v = lv as u32;
                    row_s = row_s.wrapping_add(v);
                    row_sq = row_sq.wrapping_add((v * v) as u64);
                    ring_sum[next_slot + x + 1] = ring_sum[prev_slot + x + 1].wrapping_add(row_s);
                    ring_sq[next_slot + x + 1] = ring_sq[prev_slot + x + 1].wrapping_add(row_sq);
                }
                filled_rows = next_row;
            }

            let top = (y0 % ring_h) * stride;
            let bot = ((y1 + 1) % ring_h) * stride;
            let top_sum = &ring_sum[top..top + stride];
            let bot_sum = &ring_sum[bot..bot + stride];
            let top_sq = &ring_sq[top..top + stride];
            let bot_sq = &ring_sq[bot..bot + stride];

            let win_h = (y1 - y0 + 1) as f32;
            let luma_row = &luma_slice[y * w..(y + 1) * w];
            let dy = y - y_start;
            let out_pixels = chunk[dy * row_stride..(dy + 1) * row_stride]
                .as_chunks_mut::<4>()
                .0;

            if w > 2 * radius {
                // Left border: 0..radius
                for x in 0..radius {
                    let x1 = x + radius;
                    let inv_area = 1.0f32 / ((x1 + 1) as f32 * win_h);
                    let sum = bot_sum[x1 + 1]
                        .wrapping_sub(top_sum[x1 + 1])
                        .wrapping_sub(bot_sum[0])
                        .wrapping_add(top_sum[0]) as f32;
                    let sq = bot_sq[x1 + 1]
                        .wrapping_sub(top_sq[x1 + 1])
                        .wrapping_sub(bot_sq[0])
                        .wrapping_add(top_sq[0]) as f32;
                    let out_v = params.eval(sum, sq, inv_area, luma_row[x] as f32);
                    let px = &mut out_pixels[x];
                    px[0] = out_v;
                    px[1] = out_v;
                    px[2] = out_v;
                }

                // Interior: radius..(w - radius) with constant window width and hoisted inv_area
                let win_w = 2 * radius + 1;
                let interior_len = w - 2 * radius;
                let interior_inv_area = 1.0f32 / (win_w as f32 * win_h);
                let top_sum_l = &top_sum[..interior_len];
                let top_sum_r = &top_sum[win_w..win_w + interior_len];
                let bot_sum_l = &bot_sum[..interior_len];
                let bot_sum_r = &bot_sum[win_w..win_w + interior_len];
                let top_sq_l = &top_sq[..interior_len];
                let top_sq_r = &top_sq[win_w..win_w + interior_len];
                let bot_sq_l = &bot_sq[..interior_len];
                let bot_sq_r = &bot_sq[win_w..win_w + interior_len];
                let luma_int = &luma_row[radius..radius + interior_len];
                let out_int = &mut out_pixels[radius..radius + interior_len];

                for i in 0..interior_len {
                    let sum = bot_sum_r[i]
                        .wrapping_sub(top_sum_r[i])
                        .wrapping_sub(bot_sum_l[i])
                        .wrapping_add(top_sum_l[i]) as f32;
                    let sq = bot_sq_r[i]
                        .wrapping_sub(top_sq_r[i])
                        .wrapping_sub(bot_sq_l[i])
                        .wrapping_add(top_sq_l[i]) as f32;
                    let out_v = params.eval(sum, sq, interior_inv_area, luma_int[i] as f32);
                    let px = &mut out_int[i];
                    px[0] = out_v;
                    px[1] = out_v;
                    px[2] = out_v;
                }

                // Right border: (w - radius)..w
                for x in (w - radius)..w {
                    let x0 = x - radius;
                    let x1 = w - 1;
                    let inv_area = 1.0f32 / ((x1 - x0 + 1) as f32 * win_h);
                    let sum = bot_sum[x1 + 1]
                        .wrapping_sub(top_sum[x1 + 1])
                        .wrapping_sub(bot_sum[x0])
                        .wrapping_add(top_sum[x0]) as f32;
                    let sq = bot_sq[x1 + 1]
                        .wrapping_sub(top_sq[x1 + 1])
                        .wrapping_sub(bot_sq[x0])
                        .wrapping_add(top_sq[x0]) as f32;
                    let out_v = params.eval(sum, sq, inv_area, luma_row[x] as f32);
                    let px = &mut out_pixels[x];
                    px[0] = out_v;
                    px[1] = out_v;
                    px[2] = out_v;
                }
            } else {
                // Narrow image (w <= 2 * radius): safe general horizontal loop
                for x in 0..w {
                    let x0 = x.saturating_sub(radius);
                    let x1 = (x + radius).min(w - 1);
                    let inv_area = 1.0f32 / ((x1 - x0 + 1) as f32 * win_h);
                    let sum = bot_sum[x1 + 1]
                        .wrapping_sub(top_sum[x1 + 1])
                        .wrapping_sub(bot_sum[x0])
                        .wrapping_add(top_sum[x0]) as f32;
                    let sq = bot_sq[x1 + 1]
                        .wrapping_sub(top_sq[x1 + 1])
                        .wrapping_sub(bot_sq[x0])
                        .wrapping_add(top_sq[x0]) as f32;
                    let out_v = params.eval(sum, sq, inv_area, luma_row[x] as f32);
                    let px = &mut out_pixels[x];
                    px[0] = out_v;
                    px[1] = out_v;
                    px[2] = out_v;
                }
            }
        }
    });
}

#[inline(always)]
fn clamp_round_u8(v: f32) -> u8 {
    let x = v + 0.5;
    let x = if x < 0.0 { 0.0 } else { x };
    let x = if x > 255.0 { 255.0 } else { x };
    x as u8
}

#[derive(Clone, Copy)]
struct BgChromaAnchor {
    bg_dr: f32,
    bg_dg: f32,
    bg_db: f32,
    cast_dr: f32,
    cast_dg: f32,
    cast_db: f32,
    damp_scale: f32,
    colored_paper_w: f32,
}

/// Estimates a lightweight page background chromaticity anchor `(r - lum, g - lum, b - lum)`
/// from a ~48x48 subsampled grid of top-luminance pixels. Uses a single scalar LAB lookup
/// to determine whether the anchor lies inside the natural lighting envelope for `filter`:
/// - `damp_scale` prevents saturation boost from amplifying ambient cast on background pixels.
/// - When `neutralize_cast` is true (direct filter call without prior LAB cleaning), computes
///   gentle cast neutralization offsets `(cast_dr, cast_dg, cast_db)`.
fn estimate_bg_chroma_anchor(
    rgba: &[u8],
    w: usize,
    h: usize,
    filter: ScanFilterKind,
    neutralize_cast: bool,
) -> BgChromaAnchor {
    let zero = BgChromaAnchor {
        bg_dr: 0.0,
        bg_dg: 0.0,
        bg_db: 0.0,
        cast_dr: 0.0,
        cast_dg: 0.0,
        cast_db: 0.0,
        damp_scale: 0.0,
        colored_paper_w: 0.0,
    };
    let step_x = (w / 48).max(1);
    let step_y = (h / 48).max(1);
    let mut samples = Vec::with_capacity(2500);
    let mut lum_vals = Vec::with_capacity(2500);
    let mut y = 0usize;
    while y < h {
        let row = y * w * 4;
        let mut x = 0usize;
        while x < w {
            let off = row + x * 4;
            let r = rgba[off];
            let g = rgba[off + 1];
            let b = rgba[off + 2];
            let lum = 0.299 * r as f32 + 0.587 * g as f32 + 0.114 * b as f32;
            samples.push((lum, r, g, b));
            lum_vals.push(lum);
            x += step_x;
        }
        y += step_y;
    }
    if lum_vals.len() < 16 {
        return zero;
    }
    lum_vals.sort_by(|u, v| u.total_cmp(v));
    let lum_p50 = lum_vals[lum_vals.len() / 2];
    let lum_p70 = lum_vals[(lum_vals.len() * 7) / 10];
    if lum_p50 < 105.0 && lum_p70 < 122.0 {
        return zero;
    }

    let mut r_vals = Vec::with_capacity(1024);
    let mut g_vals = Vec::with_capacity(1024);
    let mut b_vals = Vec::with_capacity(1024);
    for &(lum, r, g, b) in &samples {
        if lum >= lum_p70 {
            r_vals.push(r);
            g_vals.push(g);
            b_vals.push(b);
        }
    }
    if r_vals.len() < 8 {
        return zero;
    }
    r_vals.sort_unstable();
    g_vals.sort_unstable();
    b_vals.sort_unstable();
    let mid = r_vals.len() / 2;
    let med_r = r_vals[mid];
    let med_g = g_vals[mid];
    let med_b = b_vals[mid];

    let med_lum = 0.299 * med_r as f32 + 0.587 * med_g as f32 + 0.114 * med_b as f32;
    let bg_dr = med_r as f32 - med_lum;
    let bg_dg = med_g as f32 - med_lum;
    let bg_db = med_b as f32 - med_lum;

    // Single scalar LAB conversion for the page anchor (zero per-pixel LAB overhead).
    let (l_lab, a_lab, b_lab) = crate::scanner::clean::rgb_to_lab_lut(med_r, med_g, med_b);
    let colored_paper_w =
        crate::scanner::clean::classify_colored_paper_weight(l_lab, a_lab, b_lab, filter);
    let cast_scale = 1.0 - colored_paper_w;

    let (cast_dr, cast_dg, cast_db) = if neutralize_cast {
        let strength = match filter {
            ScanFilterKind::Whiteboard => 0.92,
            _ => 0.85,
        } * cast_scale;
        (bg_dr * strength, bg_dg * strength, bg_db * strength)
    } else {
        (0.0, 0.0, 0.0)
    };

    BgChromaAnchor {
        bg_dr,
        bg_dg,
        bg_db,
        cast_dr,
        cast_dg,
        cast_db,
        damp_scale: cast_scale,
        colored_paper_w,
    }
}

#[derive(Clone, Copy)]
enum ToneCurve {
    SoftSCurve { linear_weight: f32, s_weight: f32 },
    Gamma088,
}

#[cfg(test)]
impl ToneCurve {
    #[inline(always)]
    fn eval(self, t: f32) -> f32 {
        match self {
            ToneCurve::SoftSCurve {
                linear_weight,
                s_weight,
            } => {
                let s_curve = t * t * (3.0 - 2.0 * t);
                (t * linear_weight + s_curve * s_weight) * 255.0
            }
            ToneCurve::Gamma088 => (t.powf(0.88) * 255.0).clamp(0.0, 255.0),
        }
    }
}

#[derive(Clone, Copy)]
struct ColorFilterParams {
    filter_kind: ScanFilterKind,
    p_low_frac: f32,
    p_high_frac: f32,
    black_cap: f32,
    min_span: f32,
    white_cap: f32,
    tone_curve: ToneCurve,
    hi_w_lo: f32,
    hi_w_hi: f32,
    chroma_sat_lo: f32,
    chroma_sat_hi: f32,
    sat_min: f32,
    sat_max: f32,
    hi_sat_floor: f32,
}

const ENHANCED_COLOR_PARAMS: ColorFilterParams = ColorFilterParams {
    filter_kind: ScanFilterKind::EnhancedColor,
    p_low_frac: 0.02,
    p_high_frac: 0.94,
    black_cap: 48.0,
    min_span: 40.0,
    white_cap: 248.0,
    tone_curve: ToneCurve::SoftSCurve {
        linear_weight: 0.55,
        s_weight: 0.45,
    },
    hi_w_lo: 230.0,
    hi_w_hi: 248.0,
    chroma_sat_lo: 10.0,
    chroma_sat_hi: 28.0,
    sat_min: 1.02,
    sat_max: 1.24,
    hi_sat_floor: 0.55,
};

const WHITEBOARD_PARAMS: ColorFilterParams = ColorFilterParams {
    filter_kind: ScanFilterKind::Whiteboard,
    p_low_frac: 0.015,
    p_high_frac: 0.88,
    black_cap: 55.0,
    min_span: 35.0,
    white_cap: 242.0,
    tone_curve: ToneCurve::Gamma088,
    hi_w_lo: 226.0,
    hi_w_hi: 246.0,
    chroma_sat_lo: 8.0,
    chroma_sat_hi: 26.0,
    sat_min: 1.0,
    sat_max: 1.42,
    hi_sat_floor: 0.30,
};

#[inline(always)]
fn smoothstep_fast(lo: f32, inv_span: f32, x: f32) -> f32 {
    let t = ((x - lo) * inv_span).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

/// Branchless polynomial approximation for `t.powf(0.88)` on `[0.0, 1.0]`.
/// Substitutes `u = t.sqrt()` and evaluates a degree-5 Chebyshev fit to `u^1.76`,
/// achieving `< 0.14 LSB` max error in `0..=255` without transcendentals or branches.
#[inline(always)]
fn powf_088_poly(t: f32) -> f32 {
    let u = t.sqrt();
    let p = ((((-0.14993027f32 * u + 0.51158835) * u - 0.76560384) * u + 1.351_737_7) * u
        + 0.05266682)
        * u
        - 0.00051455;
    p.clamp(0.0, 1.0)
}

#[derive(Clone, Copy)]
struct ColorKernelConfig {
    black_pt: f32,
    inv_span: f32,
    linear_weight: f32,
    s_weight: f32,
    hi_w_lo: f32,
    inv_hi_w_span: f32,
    bg_luma_lo: f32,
    inv_bg_luma_span: f32,
    chroma_sat_lo: f32,
    inv_chroma_sat_span: f32,
    sat_min: f32,
    sat_delta: f32,
    hi_sat_floor: f32,
    bg_dr: f32,
    bg_dg: f32,
    bg_db: f32,
    cast_dr: f32,
    cast_dg: f32,
    cast_db: f32,
    damp_scale: f32,
}

#[inline(always)]
fn eval_color_pixel_f32<const IS_GAMMA: bool>(
    r: f32,
    g: f32,
    b: f32,
    cfg: &ColorKernelConfig,
) -> (f32, f32, f32) {
    let lum = 0.299 * r + 0.587 * g + 0.114 * b;
    let t = ((lum - cfg.black_pt) * cfg.inv_span).clamp(0.0, 1.0);
    let raw_new_lum = if IS_GAMMA {
        powf_088_poly(t) * 255.0
    } else {
        let s_curve = t * t * (3.0 - 2.0 * t);
        (t * cfg.linear_weight + s_curve * cfg.s_weight) * 255.0
    };
    let raw_hi_w = smoothstep_fast(cfg.hi_w_lo, cfg.inv_hi_w_span, raw_new_lum);
    let bg_luma_w = smoothstep_fast(cfg.bg_luma_lo, cfg.inv_bg_luma_span, lum);

    let dr = r - lum;
    let dg = g - lum;
    let db = b - lum;

    // Distance from the page's top-luminance chromaticity anchor.
    let r0 = dr - cfg.bg_dr;
    let g0 = dg - cfg.bg_dg;
    let b0 = db - cfg.bg_db;
    let rel_chroma = r0.max(g0).max(b0) - r0.min(g0).min(b0);
    let bg_prox_w = 1.0 - smoothstep_fast(12.0, 1.0 / 28.0, rel_chroma);

    // Gentle cast neutralization on direct calls for bright background-like pixels.
    let wb_w = bg_prox_w * bg_luma_w;
    let ndr = dr - cfg.cast_dr * wb_w;
    let ndg = dg - cfg.cast_dg * wb_w;
    let ndb = db - cfg.cast_db * wb_w;

    let nd_max = ndr.max(ndg).max(ndb);
    let nd_min = ndr.min(ndg).min(ndb);
    let post_chroma = nd_max - nd_min;
    let low_chroma_w = 1.0 - smoothstep_fast(24.0, 1.0 / 32.0, post_chroma);
    // Gate highlight desaturation by tight neutral chroma and luma lift by wider paper chroma
    // so warm paper brightens cleanly while bright highlighters and yellow legal pads keep full chroma.
    let neutral_hi_w = 1.0 - smoothstep_fast(10.0, 1.0 / 18.0, post_chroma);
    let hi_w = raw_hi_w * neutral_hi_w;

    // Branchless headroom-bounded upward lift:
    // - When raw_new_lum > lum: raw_new_lum.min(lum) == lum and desired_lift == raw_new_lum - lum.
    // - When raw_new_lum <= lum: raw_new_lum.min(lum) == raw_new_lum and desired_lift == 0.0.
    let post_max = lum + nd_max;
    let headroom = (255.0 - post_max).clamp(0.0, 255.0);
    let headroom_w = smoothstep_fast(4.0, 1.0 / 28.0, headroom);
    let lift_w = low_chroma_w + (1.0 - low_chroma_w) * headroom_w;
    let desired_lift = (raw_new_lum - lum).max(0.0);
    let max_soft = headroom + 0.70 * (desired_lift - headroom).max(0.0);
    let bounded_lift =
        desired_lift.min(max_soft) * (1.0 - low_chroma_w) + desired_lift * low_chroma_w;
    let new_lum = raw_new_lum.min(lum) + bounded_lift * lift_w;

    // Prevent saturation boost from amplifying ambient cast on background pixels.
    let chroma_w = smoothstep_fast(cfg.chroma_sat_lo, cfg.inv_chroma_sat_span, post_chroma);
    let base_sat = cfg.sat_min + cfg.sat_delta * chroma_w;
    let chromatic_sat = base_sat + (1.0 - base_sat) * (wb_w * cfg.damp_scale);
    let sat_boost = chromatic_sat + (cfg.hi_sat_floor - chromatic_sat) * hi_w;

    (
        new_lum + ndr * sat_boost,
        new_lum + ndg * sat_boost,
        new_lum + ndb * sat_boost,
    )
}

#[inline(always)]
fn eval_color_pixel<const IS_GAMMA: bool>(
    r: f32,
    g: f32,
    b: f32,
    cfg: &ColorKernelConfig,
) -> (u8, u8, u8) {
    let (nr, ng, nb) = eval_color_pixel_f32::<IS_GAMMA>(r, g, b, cfg);
    (clamp_round_u8(nr), clamp_round_u8(ng), clamp_round_u8(nb))
}

/// Evaluates 8 pixels in struct-of-arrays (SoA) form so LLVM auto-vectorizes the tone curve,
/// headroom lift, saturation curve, and branchless `clamp_round_u8` conversion across 8 lanes.
#[inline(always)]
fn eval_color_pixels_8<const IS_GAMMA: bool>(
    rv: &[f32; 8],
    gv: &[f32; 8],
    bv: &[f32; 8],
    cfg: &ColorKernelConfig,
) -> ([u8; 8], [u8; 8], [u8; 8]) {
    let mut out_rf = [0.0f32; 8];
    let mut out_gf = [0.0f32; 8];
    let mut out_bf = [0.0f32; 8];
    for i in 0..8 {
        let (nr, ng, nb) = eval_color_pixel_f32::<IS_GAMMA>(rv[i], gv[i], bv[i], cfg);
        out_rf[i] = nr;
        out_gf[i] = ng;
        out_bf[i] = nb;
    }
    let mut out_r = [0u8; 8];
    let mut out_g = [0u8; 8];
    let mut out_b = [0u8; 8];
    for i in 0..8 {
        out_r[i] = clamp_round_u8(out_rf[i]);
        out_g[i] = clamp_round_u8(out_gf[i]);
        out_b[i] = clamp_round_u8(out_bf[i]);
    }
    (out_r, out_g, out_b)
}

fn run_color_pipeline_kernel<const IS_GAMMA: bool>(
    rgba: &mut [u8],
    w: usize,
    h: usize,
    cfg: ColorKernelConfig,
) {
    for_each_row_chunk_mut(rgba, h, w * 4, 64, |_y_start, chunk| {
        let (blocks, tail) = chunk.as_chunks_mut::<32>();
        for block in blocks {
            let mut rv = [0.0f32; 8];
            let mut gv = [0.0f32; 8];
            let mut bv = [0.0f32; 8];
            for i in 0..8 {
                let off = i * 4;
                rv[i] = block[off] as f32;
                gv[i] = block[off + 1] as f32;
                bv[i] = block[off + 2] as f32;
            }
            let (out_r, out_g, out_b) = eval_color_pixels_8::<IS_GAMMA>(&rv, &gv, &bv, &cfg);
            for i in 0..8 {
                let off = i * 4;
                block[off] = out_r[i];
                block[off + 1] = out_g[i];
                block[off + 2] = out_b[i];
            }
        }
        for px in tail.as_chunks_mut::<4>().0 {
            let (nr, ng, nb) =
                eval_color_pixel::<IS_GAMMA>(px[0] as f32, px[1] as f32, px[2] as f32, &cfg);
            px[0] = nr;
            px[1] = ng;
            px[2] = nb;
        }
    });
}

/// Resolves `(black_pt, white_pt)` with shared dark-background guarding and optional
/// colored-paper white-point preservation:
/// - Dark-mode pages (`p50 < 105`, `p70 < 122`, and either bright text `p99 > p50 + 35` or
///   very dark `p70 < 85`) anchor `white_pt` to `p99.clamp(180.0, 255.0)` (or `255.0` on
///   nearly uniform dark pages with no bright text) so dark backgrounds are not lifted.
/// - Non-dark pages with `colored_paper_w > 0.0` blend `white_pt` upward toward `255.0`
///   (preserving `white_pt - black_pt >= min_span`) so kraft and pastel paper stocks are not
///   clipped to white. Standard white paper (`colored_paper_w == 0.0`) is unchanged.
#[derive(Clone, Copy)]
struct LumaPercentiles {
    p_low: f32,
    p50: f32,
    p70: f32,
    p_high: f32,
    p99: f32,
}

#[derive(Clone, Copy)]
struct LumaEndpointBounds {
    black_cap: f32,
    min_span: f32,
    white_cap: f32,
    colored_paper_w: f32,
}

#[inline]
fn resolve_luma_endpoints(pct: LumaPercentiles, bounds: LumaEndpointBounds) -> (f32, f32) {
    let is_dark_bg =
        pct.p50 < 105.0 && pct.p70 < 122.0 && (pct.p99 > pct.p50 + 35.0 || pct.p70 < 85.0);
    if is_dark_bg {
        let bp = (pct.p_low * 0.25).min(8.0);
        let wp = if pct.p99 > pct.p50 + 35.0 {
            pct.p99.clamp(180.0, 255.0)
        } else {
            255.0
        };
        (bp, wp)
    } else {
        let bp = pct.p_low.min(bounds.black_cap);
        let base_wp = pct.p_high.max(bp + bounds.min_span).min(bounds.white_cap);
        let wp = if bounds.colored_paper_w > 0.0 {
            (base_wp + (255.0 - base_wp) * bounds.colored_paper_w).max(bp + bounds.min_span)
        } else {
            base_wp
        };
        (bp, wp)
    }
}

/// Shared chroma-preserving color enhancement pipeline for Enhanced Color and Whiteboard:
/// Anchors black/white points to the page's luminance percentiles, applies the preset tone curve
/// with RGB headroom-bounded upward lift and background cast neutralization, and selectively boosts
/// chroma on colored ink/stamps/markers without amplifying ambient cast on neutral paper or boards.
fn apply_color_pipeline(
    rgba: &mut [u8],
    w: usize,
    h: usize,
    precomputed_hist: Option<&[u64; 256]>,
    neutralize_cast: bool,
    params: ColorFilterParams,
) {
    let n_bytes = w * h * 4;
    let (p_low, p50, p70, p_high, p99) = luma_color_percentiles(
        &rgba[..n_bytes],
        params.p_low_frac,
        params.p_high_frac,
        precomputed_hist,
    );
    let anchor =
        estimate_bg_chroma_anchor(&rgba[..n_bytes], w, h, params.filter_kind, neutralize_cast);
    let (black_pt, white_pt) = resolve_luma_endpoints(
        LumaPercentiles {
            p_low,
            p50,
            p70,
            p_high,
            p99,
        },
        LumaEndpointBounds {
            black_cap: params.black_cap,
            min_span: params.min_span,
            white_cap: params.white_cap,
            colored_paper_w: anchor.colored_paper_w,
        },
    );
    let inv_span = 1.0 / (white_pt - black_pt).max(1.0);

    let bg_luma_lo = black_pt + 20.0;
    let bg_luma_hi = (white_pt - 30.0).max(bg_luma_lo + 16.0);

    let (is_gamma, linear_weight, s_weight) = match params.tone_curve {
        ToneCurve::SoftSCurve {
            linear_weight,
            s_weight,
        } => (false, linear_weight, s_weight),
        ToneCurve::Gamma088 => (true, 0.0, 0.0),
    };

    let cfg = ColorKernelConfig {
        black_pt,
        inv_span,
        linear_weight,
        s_weight,
        hi_w_lo: params.hi_w_lo,
        inv_hi_w_span: 1.0 / (params.hi_w_hi - params.hi_w_lo).max(1e-6),
        bg_luma_lo,
        inv_bg_luma_span: 1.0 / (bg_luma_hi - bg_luma_lo).max(1e-6),
        chroma_sat_lo: params.chroma_sat_lo,
        inv_chroma_sat_span: 1.0 / (params.chroma_sat_hi - params.chroma_sat_lo).max(1e-6),
        sat_min: params.sat_min,
        sat_delta: params.sat_max - params.sat_min,
        hi_sat_floor: params.hi_sat_floor,
        bg_dr: anchor.bg_dr,
        bg_dg: anchor.bg_dg,
        bg_db: anchor.bg_db,
        cast_dr: anchor.cast_dr,
        cast_dg: anchor.cast_dg,
        cast_db: anchor.cast_db,
        damp_scale: anchor.damp_scale,
    };

    if is_gamma {
        run_color_pipeline_kernel::<true>(rgba, w, h, cfg);
    } else {
        run_color_pipeline_kernel::<false>(rgba, w, h, cfg);
    }
}

/// Percentile-anchored crisp Grayscale for clean monochrome archival PDFs.
fn apply_grayscale(rgba: &mut [u8], w: usize, h: usize, precomputed_hist: Option<&[u64; 256]>) {
    let n_bytes = w * h * 4;
    let (p_low, p50, p70, p_high, p99) =
        luma_color_percentiles(&rgba[..n_bytes], 0.02, 0.94, precomputed_hist);
    let (black_pt, white_pt) = resolve_luma_endpoints(
        LumaPercentiles {
            p_low,
            p50,
            p70,
            p_high,
            p99,
        },
        LumaEndpointBounds {
            black_cap: 48.0,
            min_span: 40.0,
            white_cap: 248.0,
            colored_paper_w: 0.0,
        },
    );
    let inv_span = 1.0 / (white_pt - black_pt).max(1.0);

    let mut gray_lut = [0.0f32; 257];
    for (i, slot) in gray_lut[..256].iter_mut().enumerate() {
        let t = ((i as f32 - black_pt) * inv_span).clamp(0.0, 1.0);
        let s = t * t * (3.0 - 2.0 * t);
        *slot = (t * 0.50 + s * 0.50) * 255.0;
    }
    gray_lut[256] = gray_lut[255];

    for_each_row_chunk_mut(rgba, h, w * 4, 64, |_y_start, chunk| {
        for px in chunk.as_chunks_mut::<4>().0 {
            let lum = 0.299 * px[0] as f32 + 0.587 * px[1] as f32 + 0.114 * px[2] as f32;
            let idx = lum as usize;
            let frac = lum - idx as f32;
            let v = clamp_round_u8(gray_lut[idx] + (gray_lut[idx + 1] - gray_lut[idx]) * frac);
            px[0] = v;
            px[1] = v;
            px[2] = v;
        }
    });
}

/// Warm archival cream paper tone with readable dark ink contrast.
fn apply_warm_paper(rgba: &mut [u8], w: usize, h: usize, precomputed_hist: Option<&[u64; 256]>) {
    let n_bytes = w * h * 4;
    let (p_low, p50, p70, p_high, p99) =
        luma_color_percentiles(&rgba[..n_bytes], 0.02, 0.95, precomputed_hist);
    let (black_pt, white_pt) = resolve_luma_endpoints(
        LumaPercentiles {
            p_low,
            p50,
            p70,
            p_high,
            p99,
        },
        LumaEndpointBounds {
            black_cap: 45.0,
            min_span: 40.0,
            white_cap: 250.0,
            colored_paper_w: 0.0,
        },
    );
    let inv_span = 1.0 / (white_pt - black_pt).max(1.0);

    let mut warm_base_lut = [[0.0f32; 3]; 257];
    for (i, slot) in warm_base_lut[..256].iter_mut().enumerate() {
        let t = ((i as f32 - black_pt) * inv_span).clamp(0.0, 1.0);
        let target_lum = t * 252.0;
        let warm = t * t;
        *slot = [
            target_lum + 4.0 * warm,
            target_lum + 1.0 * warm,
            target_lum - 10.0 * warm,
        ];
    }
    warm_base_lut[256] = warm_base_lut[255];

    for_each_row_chunk_mut(rgba, h, w * 4, 64, |_y_start, chunk| {
        for px in chunk.as_chunks_mut::<4>().0 {
            let r = px[0] as f32;
            let g = px[1] as f32;
            let b = px[2] as f32;
            let lum = 0.299 * r + 0.587 * g + 0.114 * b;
            let idx = lum as usize;
            let frac = lum - idx as f32;
            let b0 = warm_base_lut[idx];
            let b1 = warm_base_lut[idx + 1];
            let nr = b0[0] + (b1[0] - b0[0]) * frac + (r - lum) * 0.85;
            let ng = b0[1] + (b1[1] - b0[1]) * frac + (g - lum) * 0.85;
            let nb = b0[2] + (b1[2] - b0[2]) * frac + (b - lum) * 0.85;
            px[0] = clamp_round_u8(nr);
            px[1] = clamp_round_u8(ng);
            px[2] = clamp_round_u8(nb);
        }
    });
}

pub(crate) fn compute_luma_histogram(rgba: &[u8]) -> [u64; 256] {
    let pixels = rgba.as_chunks::<4>().0;
    let n_px = pixels.len();
    if n_px == 0 {
        return [0u64; 256];
    }

    #[cfg(not(target_arch = "wasm32"))]
    {
        let workers = crate::scanner::scanner_worker_count(n_px, 65_536);
        if workers > 1 {
            let chunk_px = n_px.div_ceil(workers);
            let mut partials = vec![[0u64; 256]; workers];
            let tasks: Vec<_> = partials
                .iter_mut()
                .zip(pixels.chunks(chunk_px))
                .map(|(slot, chunk)| {
                    move || {
                        let mut local = [0u64; 256];
                        for px in chunk {
                            let l = ((px[0] as u32 * 77 + px[1] as u32 * 150 + px[2] as u32 * 29)
                                >> 8)
                                .min(255) as usize;
                            local[l] += 1;
                        }
                        *slot = local;
                    }
                })
                .collect();
            crate::scanner::run_scanner_tasks(tasks);
            let mut hist = [0u64; 256];
            for p in &partials {
                for i in 0..256 {
                    hist[i] += p[i];
                }
            }
            return hist;
        }
    }

    let mut hist = [0u64; 256];
    for px in pixels {
        let l =
            ((px[0] as u32 * 77 + px[1] as u32 * 150 + px[2] as u32 * 29) >> 8).min(255) as usize;
        hist[l] += 1;
    }
    hist
}

fn luma_percentiles(
    rgba: &[u8],
    low_q: f32,
    high_q: f32,
    precomputed_hist: Option<&[u64; 256]>,
) -> (f32, f32) {
    let total = (rgba.len() / 4) as u64;
    if total == 0 {
        return (0.0, 255.0);
    }
    let owned_hist;
    let hist = match precomputed_hist {
        Some(h) => h,
        None => {
            owned_hist = compute_luma_histogram(rgba);
            &owned_hist
        }
    };
    let low_target = (total as f32 * low_q) as u64;
    let high_target = (total as f32 * high_q) as u64;
    let mut acc = 0u64;
    let mut p_low = 0.0f32;
    let mut p_high = 255.0f32;
    let mut found_low = false;
    for (v, &c) in hist.iter().enumerate() {
        acc += c;
        if !found_low && acc >= low_target {
            p_low = v as f32;
            found_low = true;
        }
        if acc >= high_target {
            p_high = v as f32;
            break;
        }
    }
    (p_low, p_high)
}

fn luma_color_percentiles(
    rgba: &[u8],
    low_q: f32,
    high_q: f32,
    precomputed_hist: Option<&[u64; 256]>,
) -> (f32, f32, f32, f32, f32) {
    let total = (rgba.len() / 4) as u64;
    if total == 0 {
        return (0.0, 128.0, 180.0, 255.0, 255.0);
    }
    let owned_hist;
    let hist = match precomputed_hist {
        Some(h) => h,
        None => {
            owned_hist = compute_luma_histogram(rgba);
            &owned_hist
        }
    };
    let low_target = (total as f32 * low_q) as u64;
    let p50_target = total / 2;
    let p70_target = (total * 7) / 10;
    let high_target = (total as f32 * high_q) as u64;
    let p99_target = (total * 99) / 100;
    let mut acc = 0u64;
    let mut p_low = 0.0f32;
    let mut p50 = 128.0f32;
    let mut p70 = 180.0f32;
    let mut p_high = 255.0f32;
    let mut p99 = 255.0f32;
    let mut found_low = false;
    let mut found_50 = false;
    let mut found_70 = false;
    let mut found_high = false;
    for (v, &c) in hist.iter().enumerate() {
        acc += c;
        if !found_low && acc >= low_target {
            p_low = v as f32;
            found_low = true;
        }
        if !found_50 && acc >= p50_target {
            p50 = v as f32;
            found_50 = true;
        }
        if !found_70 && acc >= p70_target {
            p70 = v as f32;
            found_70 = true;
        }
        if !found_high && acc >= high_target {
            p_high = v as f32;
            found_high = true;
        }
        if acc >= p99_target {
            p99 = v as f32;
            break;
        }
    }
    (p_low, p50, p70, p_high, p99)
}

#[inline]
fn smoothstep(edge0: f32, edge1: f32, x: f32) -> f32 {
    let span = edge1 - edge0;
    if !span.is_finite() || span.abs() <= 1e-12 {
        return if x >= edge1 { 1.0 } else { 0.0 };
    }
    let t = ((x - edge0) / span).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bw_document_keeps_wide_dark_header_solid_without_hollowing_or_halos() {
        let w = 320usize;
        let h = 320usize;
        let mut rgba = vec![240u8; w * h * 4];
        for px in rgba.as_chunks_mut::<4>().0 {
            px[3] = 255;
        }

        // 200x200 solid dark header bar (luma 35) centered on white paper (luma 240)
        for y in 60..260 {
            for x in 60..260 {
                let off = (y * w + x) * 4;
                rgba[off] = 35;
                rgba[off + 1] = 35;
                rgba[off + 2] = 35;
            }
        }

        apply_filter_with_hist(&mut rgba, w, h, ScanFilterKind::BwDocument, None, true);

        // Center of the 200 px dark bar must remain dark (no hollowing)
        let center = rgba[(160 * w + 160) * 4];
        assert!(
            center <= 20,
            "Expected 200 px dark header center to remain dark (<= 20), got {}",
            center
        );

        // Every pixel across the horizontal midline of the dark bar must stay dark (no halo seam)
        for x in 62..258 {
            let v = rgba[(160 * w + x) * 4];
            assert!(
                v <= 20,
                "Expected solid dark header interior at x={} to remain dark without halo seams, got {}",
                x,
                v
            );
        }

        // White paper margins must remain 255
        for &(mx, my) in &[(10, 10), (300, 10), (10, 300), (300, 300)] {
            let mv = rgba[(my * w + mx) * 4];
            assert_eq!(
                mv, 255,
                "Expected white paper margin at ({}, {}) to stay 255, got {}",
                mx, my, mv
            );
        }
    }

    #[test]
    fn bw_document_preserves_low_contrast_shadowed_paper_margin_and_fine_text() {
        let w = 240usize;
        let h = 240usize;
        let mut rgba = vec![0u8; w * h * 4];

        for y in 0..h {
            for x in 0..w {
                // Left half is shadowed gray paper (luma 112), right half is lit paper (luma 238)
                let mut v = if x < w / 2 { 112u8 } else { 238u8 };
                // Fine 2 px dark text strokes in the right half
                if (140..=220).contains(&x) && (80..=160).contains(&y) && y % 16 < 2 {
                    v = 30;
                }
                let off = (y * w + x) * 4;
                rgba[off] = v;
                rgba[off + 1] = v;
                rgba[off + 2] = v;
                rgba[off + 3] = 255;
            }
        }

        apply_filter_with_hist(&mut rgba, w, h, ScanFilterKind::BwDocument, None, true);

        // Shadowed gray paper margin must stay pure white (never turned black by dark-solid guard)
        let shadowed_margin = rgba[(120 * w + 40) * 4];
        assert_eq!(
            shadowed_margin, 255,
            "Expected shadowed gray paper margin to remain 255, got {}",
            shadowed_margin
        );

        // Lit white margin stays 255
        let lit_margin = rgba[(20 * w + 200) * 4];
        assert_eq!(lit_margin, 255);

        // Fine dark text remains dark
        let stroke = rgba[(96 * w + 180) * 4];
        assert!(
            stroke <= 40,
            "Expected fine text stroke to remain dark, got {}",
            stroke
        );
    }

    #[test]
    fn enhanced_color_and_whiteboard_gradients_have_no_abrupt_saturation_jumps() {
        // Build a smooth 2D gradient:
        // x in 0..256 varies luminance smoothly from 180 to 255
        // y in 0..64 varies chroma (red tint) smoothly from 0 to 63
        let w = 256usize;
        let h = 64usize;
        let mut base = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let lum = 180.0 + (x as f32 / 255.0) * 75.0;
                let chroma = y as f32;
                let r = (lum + 0.7 * chroma).round().clamp(0.0, 255.0) as u8;
                let g = (lum - 0.3 * chroma).round().clamp(0.0, 255.0) as u8;
                let b = (lum - 0.3 * chroma).round().clamp(0.0, 255.0) as u8;
                let off = (y * w + x) * 4;
                base[off] = r;
                base[off + 1] = g;
                base[off + 2] = b;
                base[off + 3] = 255;
            }
        }
        // Anchor black/white percentiles with a few dark/white pixels in row 0 corners
        for i in 0..4 {
            base[i * 4] = 20;
            base[i * 4 + 1] = 20;
            base[i * 4 + 2] = 20;
        }

        for filter in [ScanFilterKind::EnhancedColor, ScanFilterKind::Whiteboard] {
            let mut buf = base.clone();
            apply_filter_with_hist(&mut buf, w, h, filter, None, true);

            // Check horizontal (luminance) and vertical (chroma) step smoothness
            // in the interior of the gradient where hard thresholds used to jump by 10-25+ units.
            let mut max_chroma_step = 0i32;
            for y in 2..h - 1 {
                for x in 2..w - 1 {
                    let off = (y * w + x) * 4;
                    let off_r = (y * w + x + 1) * 4;
                    let off_d = ((y + 1) * w + x) * 4;

                    let c0 = (buf[off] as i32 - buf[off + 1] as i32).abs();
                    let cr = (buf[off_r] as i32 - buf[off_r + 1] as i32).abs();
                    let cd = (buf[off_d] as i32 - buf[off_d + 1] as i32).abs();

                    max_chroma_step = max_chroma_step.max((cr - c0).abs()).max((cd - c0).abs());
                }
            }

            assert!(
                max_chroma_step <= 5,
                "Expected smooth saturation ramp without abrupt jumps for {:?}, max adjacent chroma delta was {}",
                filter,
                max_chroma_step
            );

            // Near-white low-chroma pixel should stay cleanly neutral
            let nw_off = (4 * w + (w - 2)) * 4;
            let nw_chroma = (buf[nw_off] as i32 - buf[nw_off + 2] as i32).abs();
            assert!(
                nw_chroma <= 6,
                "Expected near-white paper to stay neutral for {:?}, got chroma {}",
                filter,
                nw_chroma
            );
        }
    }

    #[test]
    fn whiteboard_gamma_lut_handles_collapsed_span_safely() {
        // Uniform gray image where p_low == p_high (collapsed dynamic range)
        for fill in [0u8, 128u8, 255u8] {
            let mut rgba = vec![fill; 32 * 32 * 4];
            for px in rgba.as_chunks_mut::<4>().0 {
                px[3] = 255;
            }
            apply_filter_with_hist(&mut rgba, 32, 32, ScanFilterKind::Whiteboard, None, true);
            assert_eq!(rgba.len(), 32 * 32 * 4);
        }
    }

    #[test]
    fn enhanced_color_and_whiteboard_preserve_yellow_highlighter_and_legal_pad_chroma() {
        let w = 160usize;
        let h = 160usize;
        // Neutral white paper with a dark text block, neon yellow highlighter swatch,
        // and yellow legal pad swatch.
        let mut base = vec![240u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                // Subtle warm paper tint (chroma = 5)
                base[off] = 242;
                base[off + 1] = 240;
                base[off + 2] = 237;
                base[off + 3] = 255;
            }
        }
        // Dark ink anchor (top-left)
        for y in 8..28 {
            for x in 8..60 {
                let off = (y * w + x) * 4;
                base[off] = 22;
                base[off + 1] = 22;
                base[off + 2] = 24;
            }
        }
        // Neon yellow highlighter band (high luminance ~236, high chroma = 155)
        for y in 40..72 {
            for x in 20..140 {
                let off = (y * w + x) * 4;
                base[off] = 252;
                base[off + 1] = 248;
                base[off + 2] = 97;
            }
        }
        // Yellow legal pad patch (high luminance ~241, moderate-high chroma = 62)
        for y in 90..130 {
            for x in 20..140 {
                let off = (y * w + x) * 4;
                base[off] = 250;
                base[off + 1] = 245;
                base[off + 2] = 188;
            }
        }

        for filter in [ScanFilterKind::EnhancedColor, ScanFilterKind::Whiteboard] {
            let mut buf = base.clone();
            apply_filter_with_hist(&mut buf, w, h, filter, None, true);

            let hl_off = (56 * w + 80) * 4;
            let hl_chroma = buf[hl_off].max(buf[hl_off + 1]).max(buf[hl_off + 2])
                - buf[hl_off].min(buf[hl_off + 1]).min(buf[hl_off + 2]);
            assert!(
                hl_chroma >= 140,
                "Expected {:?} to preserve neon yellow highlighter chroma (>= 140), got {} (rgb={:?})",
                filter,
                hl_chroma,
                &buf[hl_off..hl_off + 3]
            );

            let pad_off = (110 * w + 80) * 4;
            let pad_chroma = buf[pad_off].max(buf[pad_off + 1]).max(buf[pad_off + 2])
                - buf[pad_off].min(buf[pad_off + 1]).min(buf[pad_off + 2]);
            assert!(
                pad_chroma >= 55,
                "Expected {:?} to preserve yellow legal pad chroma (>= 55), got {} (rgb={:?})",
                filter,
                pad_chroma,
                &buf[pad_off..pad_off + 3]
            );

            // Neutral white paper must remain clean bright neutral white
            let paper_off = (145 * w + 80) * 4;
            let paper_chroma = buf[paper_off]
                .max(buf[paper_off + 1])
                .max(buf[paper_off + 2])
                - buf[paper_off]
                    .min(buf[paper_off + 1])
                    .min(buf[paper_off + 2]);
            assert!(
                buf[paper_off] >= 250 && paper_chroma <= 5,
                "Expected {:?} to keep neutral white paper bright and neutral, got rgb={:?}",
                filter,
                &buf[paper_off..paper_off + 3]
            );
        }
    }

    fn reference_single_thread_sauvola_bw(
        rgba: &mut [u8],
        w: usize,
        h: usize,
        precomputed_hist: Option<&[u64; 256]>,
    ) {
        let n = w * h;
        let mut luma = vec![0u8; n];
        for (slot, px) in luma.iter_mut().zip(rgba.as_chunks::<4>().0) {
            let l = (px[0] as u32 * 77 + px[1] as u32 * 150 + px[2] as u32 * 29 + 128) >> 8;
            *slot = l.min(255) as u8;
        }

        let (p_low, p_high) = luma_percentiles(&rgba[..n * 4], 0.02, 0.94, precomputed_hist);
        let global_mid = (0.5 * (p_low + p_high)).clamp(96.0, 165.0);
        let allow_dark_guard = !(p_low >= 75.0 && (p_high - p_low) < 25.0);

        let radius = (w.min(h) / 36).clamp(9, 26);
        let k_sauvola = 0.20f32;
        let inv_r_dyn = 1.0f32 / 128.0f32;

        let stride = w + 1;
        let ring_h = 2 * radius + 2;
        let mut ring_sum = vec![0u32; ring_h * stride];
        let mut ring_sq = vec![0u64; ring_h * stride];
        let mut filled_rows = 0usize;

        for y in 0..h {
            let y0 = y.saturating_sub(radius);
            let y1 = (y + radius).min(h - 1);

            while filled_rows <= y1 {
                let prev_slot = (filled_rows % ring_h) * stride;
                let next_row = filled_rows + 1;
                let next_slot = (next_row % ring_h) * stride;
                let src_off = filled_rows * w;

                ring_sum[next_slot] = 0;
                ring_sq[next_slot] = 0;
                let mut row_s = 0u32;
                let mut row_sq = 0u64;
                for x in 0..w {
                    let v = luma[src_off + x] as u32;
                    row_s = row_s.wrapping_add(v);
                    row_sq = row_sq.wrapping_add((v * v) as u64);
                    ring_sum[next_slot + x + 1] = ring_sum[prev_slot + x + 1].wrapping_add(row_s);
                    ring_sq[next_slot + x + 1] = ring_sq[prev_slot + x + 1].wrapping_add(row_sq);
                }
                filled_rows = next_row;
            }

            let top = (y0 % ring_h) * stride;
            let bot = ((y1 + 1) % ring_h) * stride;
            let win_h = (y1 - y0 + 1) as f32;
            let row_off = y * w;

            for x in 0..w {
                let x0 = x.saturating_sub(radius);
                let x1 = (x + radius).min(w - 1);
                let area = (x1 - x0 + 1) as f32 * win_h;
                let inv_area = 1.0f32 / area;

                let sum = ring_sum[bot + x1 + 1]
                    .wrapping_sub(ring_sum[top + x1 + 1])
                    .wrapping_sub(ring_sum[bot + x0])
                    .wrapping_add(ring_sum[top + x0]) as f32;
                let sq = ring_sq[bot + x1 + 1]
                    .wrapping_sub(ring_sq[top + x1 + 1])
                    .wrapping_sub(ring_sq[bot + x0])
                    .wrapping_add(ring_sq[top + x0]) as f32;

                let mean = sum * inv_area;
                let var = (sq * inv_area - mean * mean).max(0.0);
                let std_dev = var.sqrt();
                let lum = luma[row_off + x] as f32;

                let out_v = if std_dev < 4.5 && mean > 150.0 && lum > mean - 12.0 {
                    255u8
                } else {
                    let sauvola_thresh =
                        (mean * (1.0 + k_sauvola * (std_dev * inv_r_dyn - 1.0))).clamp(28.0, 236.0);
                    let thresh = if allow_dark_guard && mean < 88.0 && std_dev < 68.0 {
                        let std_w = 1.0 - smoothstep(24.0, 68.0, std_dev);
                        let mean_w = 1.0 - smoothstep(55.0, 88.0, mean);
                        let dark_blend = std_w * mean_w;
                        if global_mid > sauvola_thresh {
                            sauvola_thresh + (global_mid - sauvola_thresh) * dark_blend
                        } else {
                            sauvola_thresh
                        }
                    } else {
                        sauvola_thresh
                    };
                    let diff = lum - thresh;
                    if diff >= 8.0 {
                        255u8
                    } else if diff <= -14.0 {
                        0u8
                    } else {
                        (((diff + 14.0) * (255.0 / 22.0)).round()).clamp(0.0, 255.0) as u8
                    }
                };
                let off = (row_off + x) * 4;
                rgba[off] = out_v;
                rgba[off + 1] = out_v;
                rgba[off + 2] = out_v;
            }
        }
    }

    fn build_sauvola_test_pattern(w: usize, h: usize) -> Vec<u8> {
        let mut rgba = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                // Mix of bright paper, shadowed gradient, dark solid header, and fine strokes
                let mut r = (242usize.saturating_sub((x * 90) / w.max(1))) as u8;
                let mut g = (240usize.saturating_sub((y * 70) / h.max(1))) as u8;
                let mut b = (236usize.saturating_sub(((x + y) * 50) / (w + h).max(1))) as u8;
                if y >= h / 6 && y < h / 3 && x >= w / 5 && x < (w * 4) / 5 {
                    // Wide dark header block to trigger dark-solid guard
                    r = 32;
                    g = 34;
                    b = 36;
                } else if y > h / 2 && (y % 11 < 2) && (x % 7 != 0) {
                    // Fine text strokes
                    r = 24;
                    g = 28;
                    b = 30;
                } else if y >= (h * 4) / 5 {
                    // Clean bright margin to trigger blank-paper guard
                    r = 246;
                    g = 245;
                    b = 244;
                }
                rgba[off] = r;
                rgba[off + 1] = g;
                rgba[off + 2] = b;
                rgba[off + 3] = 200u8.wrapping_add((x ^ y) as u8);
            }
        }
        rgba
    }

    #[test]
    fn parallel_sauvola_bw_matches_single_threaded_reference_bit_exact() {
        // Covers multi-worker parallel strips (h >= 256 and n >= 131_072),
        // odd dimensions, boundary width w == 2 * radius / 2 * radius + 1,
        // and narrow widths w < 2 * radius (including w == 1).
        let cases = [
            (320usize, 320usize),
            (400, 360),
            (257, 333),
            (19, 300), // radius = 9, w = 2*radius + 1
            (18, 300), // radius = 9, w = 2*radius
            (17, 300), // radius = 9, w < 2*radius (narrow + multi-worker rows)
            (7, 200),  // narrow image
            (1, 200),  // 1-pixel wide strip
            (24, 12),  // small single-threaded image
        ];

        for (w, h) in cases {
            let src = build_sauvola_test_pattern(w, h);
            let hist = compute_luma_histogram(&src);

            for precomputed in [None, Some(&hist)] {
                let mut actual = src.clone();
                apply_filter_with_hist(
                    &mut actual,
                    w,
                    h,
                    ScanFilterKind::BwDocument,
                    precomputed,
                    precomputed.is_none(),
                );

                let mut expected = src.clone();
                reference_single_thread_sauvola_bw(&mut expected, w, h, precomputed);

                let max_diff = actual
                    .iter()
                    .zip(expected.iter())
                    .map(|(a, e)| a.abs_diff(*e))
                    .max()
                    .unwrap_or(0);
                assert_eq!(
                    max_diff,
                    0,
                    "Parallel Sauvola diverged from single-threaded reference for {w}x{h} (precomputed_hist={}): max_diff={max_diff}",
                    precomputed.is_some()
                );
            }
        }
    }

    #[test]
    fn direct_whiteboard_and_enhanced_color_lift_cool_and_warm_boards_without_raising_cast() {
        let w = 160usize;
        let h = 160usize;
        let cases: [(&str, [u8; 3]); 3] = [
            ("cool-lit board", [172, 188, 208]),
            ("warm-lit board 1", [208, 194, 168]),
            ("warm-lit board 2", [192, 180, 156]),
        ];

        for (name, bg) in cases {
            let mut base = vec![0u8; w * h * 4];
            for y in 0..h {
                for x in 0..w {
                    let off = (y * w + x) * 4;
                    let mut rgb = bg;
                    // Black marker stroke anchor
                    if (10..30).contains(&y) && (10..60).contains(&x) {
                        rgb = [24, 26, 28];
                    }
                    // Red dry-erase marker stroke
                    if (50..64).contains(&y) && (20..120).contains(&x) {
                        rgb = [195, 38, 42];
                    }
                    // Blue dry-erase marker stroke
                    if (80..94).contains(&y) && (20..120).contains(&x) {
                        rgb = [32, 72, 190];
                    }
                    base[off] = rgb[0];
                    base[off + 1] = rgb[1];
                    base[off + 2] = rgb[2];
                    base[off + 3] = 255;
                }
            }

            let in_lum = 0.299 * bg[0] as f32 + 0.587 * bg[1] as f32 + 0.114 * bg[2] as f32;
            let in_chroma = bg[0].max(bg[1]).max(bg[2]) - bg[0].min(bg[1]).min(bg[2]);

            for filter in [ScanFilterKind::Whiteboard, ScanFilterKind::EnhancedColor] {
                let mut buf = base.clone();
                apply_filter_with_hist(&mut buf, w, h, filter, None, true);

                let bg_off = (130 * w + 80) * 4;
                let out_rgb = [buf[bg_off], buf[bg_off + 1], buf[bg_off + 2]];
                let out_lum = 0.299 * out_rgb[0] as f32
                    + 0.587 * out_rgb[1] as f32
                    + 0.114 * out_rgb[2] as f32;
                let out_chroma = out_rgb[0].max(out_rgb[1]).max(out_rgb[2])
                    - out_rgb[0].min(out_rgb[1]).min(out_rgb[2]);

                assert!(
                    out_lum >= 245.0 && out_lum > in_lum + 40.0,
                    "Expected {:?} on {name} to lift board luma >= 245 (from {in_lum:.1}), got {out_lum:.1} rgb={out_rgb:?}",
                    filter
                );
                assert!(
                    out_chroma <= 8 && out_chroma < in_chroma,
                    "Expected {:?} on {name} to reduce cast <= 8 (from {in_chroma}), got {out_chroma} rgb={out_rgb:?}",
                    filter
                );

                // Marker strokes must remain vivid
                let red_off = (56 * w + 70) * 4;
                assert!(
                    buf[red_off] > buf[red_off + 1].saturating_add(100),
                    "Expected {:?} on {name} to keep red marker vivid, got {:?}",
                    filter,
                    &buf[red_off..red_off + 3]
                );
                let blue_off = (86 * w + 70) * 4;
                assert!(
                    buf[blue_off + 2] > buf[blue_off].saturating_add(90),
                    "Expected {:?} on {name} to keep blue marker vivid, got {:?}",
                    filter,
                    &buf[blue_off..blue_off + 3]
                );
            }
        }
    }

    #[test]
    fn enhanced_color_lifts_pastel_blue_box_smoothly_on_dim_neutral_paper() {
        let w = 160usize;
        let h = 160usize;
        let mut rgba = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                // Dim neutral paper: L = 195.0
                let mut rgb = [195u8, 195u8, 195u8];
                // Dark ink anchor
                if (10..30).contains(&y) && (10..60).contains(&x) {
                    rgb = [24, 24, 24];
                }
                // Pastel-blue graphic box: L = 0.299*175 + 0.587*195 + 0.114*215 = 191.3, C = 40
                if (50..110).contains(&y) && (30..130).contains(&x) {
                    rgb = [175, 195, 215];
                }
                rgba[off] = rgb[0];
                rgba[off + 1] = rgb[1];
                rgba[off + 2] = rgb[2];
                rgba[off + 3] = 255;
            }
        }

        apply_filter_with_hist(&mut rgba, w, h, ScanFilterKind::EnhancedColor, None, true);

        let paper_off = (140 * w + 80) * 4;
        let paper_rgb = [rgba[paper_off], rgba[paper_off + 1], rgba[paper_off + 2]];
        let paper_lum =
            0.299 * paper_rgb[0] as f32 + 0.587 * paper_rgb[1] as f32 + 0.114 * paper_rgb[2] as f32;

        let box_off = (80 * w + 80) * 4;
        let box_rgb = [rgba[box_off], rgba[box_off + 1], rgba[box_off + 2]];
        let box_lum =
            0.299 * box_rgb[0] as f32 + 0.587 * box_rgb[1] as f32 + 0.114 * box_rgb[2] as f32;
        let box_chroma =
            box_rgb[0].max(box_rgb[1]).max(box_rgb[2]) - box_rgb[0].min(box_rgb[1]).min(box_rgb[2]);

        let contrast_delta = (paper_lum - box_lum).abs();
        assert!(
            paper_lum >= 250.0,
            "Expected dim neutral paper to lift >= 250, got {paper_lum:.1} rgb={paper_rgb:?}"
        );
        assert!(
            contrast_delta < 15.0,
            "Expected pastel-blue box contrast delta < 15 luma units, got {contrast_delta:.2} (paper={paper_rgb:?} L={paper_lum:.1}, box={box_rgb:?} L={box_lum:.1})"
        );
        assert!(
            box_rgb[2] > box_rgb[1] && box_rgb[1] > box_rgb[0] && box_chroma >= 20,
            "Expected pastel-blue box to preserve pastel blue hue (B > G > R, C >= 20), got rgb={box_rgb:?} C={box_chroma}"
        );
    }

    fn fnv1a_64(bytes: &[u8]) -> u64 {
        let mut h = 0xcbf29ce484222325u64;
        for &b in bytes {
            h ^= b as u64;
            h = h.wrapping_mul(0x100000001b3);
        }
        h
    }

    fn build_color_filter_test_pattern(w: usize, h: usize) -> Vec<u8> {
        let mut rgba = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                let rgb = if y < 8 && x < 8 {
                    [0u8, 0, 0]
                } else if y < 8 && x < 16 {
                    [255, 255, 255]
                } else if (16..36).contains(&y) && (12..72).contains(&x) {
                    [22, 24, 28] // dark ink
                } else if (44..64).contains(&y) && (12..120).contains(&x) {
                    [248, 242, 48] // neon yellow highlighter near clipping
                } else if (70..90).contains(&y) && (12..120).contains(&x) {
                    [195, 38, 42] // vivid red marker
                } else if (96..116).contains(&y) && (12..120).contains(&x) {
                    [32, 72, 190] // vivid blue marker
                } else if (122..142).contains(&y) && (12..120).contains(&x) {
                    [175, 195, 215] // pastel blue graphic box
                } else if y >= 146 {
                    let g = ((x * 255) / (w - 1).max(1)) as u8;
                    [g, g.saturating_add(4), g.saturating_sub(6)] // full luma gradient
                } else {
                    // Warm-tinted paper/board background with subtle spatial variation
                    let r = 204u8.saturating_sub(((x + y) % 13) as u8);
                    let g = 192u8.saturating_sub(((x * 3 + y) % 11) as u8);
                    let b = 170u8.saturating_sub(((x + y * 2) % 9) as u8);
                    [r, g, b]
                };
                rgba[off] = rgb[0];
                rgba[off + 1] = rgb[1];
                rgba[off + 2] = rgb[2];
                rgba[off + 3] = 200u8.wrapping_add((x ^ y) as u8);
            }
        }
        rgba
    }

    fn apply_color_pipeline_lut_reference(
        rgba: &mut [u8],
        w: usize,
        h: usize,
        precomputed_hist: Option<&[u64; 256]>,
        neutralize_cast: bool,
        params: ColorFilterParams,
    ) {
        let n_bytes = w * h * 4;
        let (p_low, p_high) = luma_percentiles(
            &rgba[..n_bytes],
            params.p_low_frac,
            params.p_high_frac,
            precomputed_hist,
        );
        let black_pt = p_low.min(params.black_cap);
        let white_pt = p_high.max(black_pt + params.min_span).min(params.white_cap);
        let inv_span = 1.0 / (white_pt - black_pt).max(1.0);
        let anchor =
            estimate_bg_chroma_anchor(&rgba[..n_bytes], w, h, params.filter_kind, neutralize_cast);

        let bg_luma_lo = black_pt + 20.0;
        let bg_luma_hi = (white_pt - 30.0).max(bg_luma_lo + 16.0);

        let mut lum_lut = [0.0f32; 257];
        let mut hi_w_lut = [0.0f32; 257];
        let mut bg_luma_lut = [0.0f32; 257];
        let mut chroma_sat_lut = [0.0f32; 256];
        let mut low_chroma_lut = [0.0f32; 256];
        let mut bg_prox_lut = [0.0f32; 256];
        let mut headroom_lut = [0.0f32; 256];
        let mut neutral_hi_lut = [0.0f32; 256];
        for i in 0..256 {
            let t = ((i as f32 - black_pt) * inv_span).clamp(0.0, 1.0);
            let new_lum = params.tone_curve.eval(t);
            lum_lut[i] = new_lum;
            hi_w_lut[i] = smoothstep(params.hi_w_lo, params.hi_w_hi, new_lum);
            bg_luma_lut[i] = smoothstep(bg_luma_lo, bg_luma_hi, i as f32);
            let chroma_w = smoothstep(params.chroma_sat_lo, params.chroma_sat_hi, i as f32);
            chroma_sat_lut[i] = params.sat_min + (params.sat_max - params.sat_min) * chroma_w;
            neutral_hi_lut[i] = 1.0 - smoothstep(10.0, 28.0, i as f32);
            low_chroma_lut[i] = 1.0 - smoothstep(24.0, 56.0, i as f32);
            bg_prox_lut[i] = 1.0 - smoothstep(12.0, 40.0, i as f32);
            headroom_lut[i] = smoothstep(4.0, 32.0, i as f32);
        }
        lum_lut[256] = lum_lut[255];
        hi_w_lut[256] = hi_w_lut[255];
        bg_luma_lut[256] = bg_luma_lut[255];

        for px in rgba[..n_bytes].as_chunks_mut::<4>().0 {
            let r = px[0] as f32;
            let g = px[1] as f32;
            let b = px[2] as f32;
            let lum = 0.299 * r + 0.587 * g + 0.114 * b;
            let idx = lum as usize;
            let frac = lum - idx as f32;
            let raw_new_lum = lum_lut[idx] + (lum_lut[idx + 1] - lum_lut[idx]) * frac;
            let raw_hi_w = hi_w_lut[idx] + (hi_w_lut[idx + 1] - hi_w_lut[idx]) * frac;
            let bg_luma_w = bg_luma_lut[idx] + (bg_luma_lut[idx + 1] - bg_luma_lut[idx]) * frac;

            let dr = r - lum;
            let dg = g - lum;
            let db = b - lum;
            let r0 = dr - anchor.bg_dr;
            let g0 = dg - anchor.bg_dg;
            let b0 = db - anchor.bg_db;
            let rel_chroma = r0.max(g0).max(b0) - r0.min(g0).min(b0);
            let bg_prox_w = bg_prox_lut[(rel_chroma + 0.5).clamp(0.0, 255.0) as usize];

            let wb_w = bg_prox_w * bg_luma_w;
            let ndr = dr - anchor.cast_dr * wb_w;
            let ndg = dg - anchor.cast_dg * wb_w;
            let ndb = db - anchor.cast_db * wb_w;

            let post_chroma = ndr.max(ndg).max(ndb) - ndr.min(ndg).min(ndb);
            let chroma_idx = (post_chroma + 0.5).clamp(0.0, 255.0) as usize;
            let low_chroma_w = low_chroma_lut[chroma_idx];
            let hi_w = raw_hi_w * neutral_hi_lut[chroma_idx];
            let new_lum = if raw_new_lum > lum {
                let post_max = lum + ndr.max(ndg).max(ndb);
                let headroom = (255.0 - post_max).clamp(0.0, 255.0);
                let headroom_w = headroom_lut[(headroom + 0.5).clamp(0.0, 255.0) as usize];
                let lift_w = low_chroma_w + (1.0 - low_chroma_w) * headroom_w;
                let desired_lift = raw_new_lum - lum;
                let max_soft = headroom + 0.70 * (desired_lift - headroom).max(0.0);
                let bounded_lift =
                    desired_lift.min(max_soft) * (1.0 - low_chroma_w) + desired_lift * low_chroma_w;
                lum + bounded_lift * lift_w
            } else {
                raw_new_lum
            };

            let base_sat = chroma_sat_lut[chroma_idx];
            let chromatic_sat = base_sat + (1.0 - base_sat) * (wb_w * anchor.damp_scale);
            let sat_boost = chromatic_sat + (params.hi_sat_floor - chromatic_sat) * hi_w;

            px[0] = clamp_round_u8(new_lum + ndr * sat_boost);
            px[1] = clamp_round_u8(new_lum + ndg * sat_boost);
            px[2] = clamp_round_u8(new_lum + ndb * sat_boost);
        }
    }

    #[test]
    fn powf_088_poly_matches_exact_powf_within_half_lsb() {
        let mut max_lsb_err = 0.0f32;
        for i in 0..=4096 {
            let t = i as f32 / 4096.0;
            let exact = t.powf(0.88) * 255.0;
            let approx = powf_088_poly(t) * 255.0;
            max_lsb_err = max_lsb_err.max((exact - approx).abs());
        }
        assert!(
            max_lsb_err < 0.5,
            "Expected powf_088_poly max error < 0.5 LSB, got {max_lsb_err:.4}"
        );
    }

    #[test]
    fn color_pipeline_enhanced_color_and_whiteboard_within_one_lsb_of_lut_reference() {
        let w = 160usize;
        let h = 160usize;
        let src = build_color_filter_test_pattern(w, h);
        let hist = compute_luma_histogram(&src);

        let cases: [(ScanFilterKind, ColorFilterParams, bool, u64); 4] = [
            (
                ScanFilterKind::EnhancedColor,
                ENHANCED_COLOR_PARAMS,
                true,
                0xaf2d2f94486e5d81,
            ),
            (
                ScanFilterKind::EnhancedColor,
                ENHANCED_COLOR_PARAMS,
                false,
                0x1ac008622a7e023a,
            ),
            (
                ScanFilterKind::Whiteboard,
                WHITEBOARD_PARAMS,
                true,
                0xc8fc96d7c48249d1,
            ),
            (
                ScanFilterKind::Whiteboard,
                WHITEBOARD_PARAMS,
                false,
                0x00bd7af8f51aea8f,
            ),
        ];

        for (filter, params, neutralize_cast, baseline_lut_hash) in cases {
            let mut lut_ref = src.clone();
            apply_color_pipeline_lut_reference(&mut lut_ref, w, h, None, neutralize_cast, params);
            assert_eq!(
                fnv1a_64(&lut_ref),
                baseline_lut_hash,
                "LUT reference hash drifted for {filter:?} (neutralize_cast={neutralize_cast})"
            );

            let mut out_no_hist = src.clone();
            apply_filter_with_hist(&mut out_no_hist, w, h, filter, None, neutralize_cast);

            let mut out_with_hist = src.clone();
            apply_filter_with_hist(
                &mut out_with_hist,
                w,
                h,
                filter,
                Some(&hist),
                neutralize_cast,
            );

            assert_eq!(
                out_no_hist, out_with_hist,
                "{filter:?} (neutralize_cast={neutralize_cast}) diverged between None and Some(hist)"
            );
            let mut max_diff = 0i32;
            for ((in_px, out_px), ref_px) in src
                .as_chunks::<4>()
                .0
                .iter()
                .zip(out_no_hist.as_chunks::<4>().0)
                .zip(lut_ref.as_chunks::<4>().0)
            {
                assert_eq!(in_px[3], out_px[3], "{filter:?} modified alpha channel");
                for c in 0..3 {
                    let diff = (out_px[c] as i32 - ref_px[c] as i32).abs();
                    max_diff = max_diff.max(diff);
                }
            }
            assert!(
                max_diff <= 1,
                "{filter:?} (neutralize_cast={neutralize_cast}) max channel diff vs LUT reference was {max_diff} (expected <= 1 LSB)"
            );
        }
    }

    #[test]
    fn enhanced_color_preserves_dark_polarity_contrast_and_background_tone() {
        let w = 240usize;
        let h = 320usize;
        let cases: &[(&str, [u8; 3], [u8; 3])] = &[
            ("charcoal", [52, 56, 64], [240, 240, 240]),
            ("chalkboard", [24, 58, 42], [236, 236, 236]),
            ("slate", [28, 32, 40], [240, 240, 240]),
            ("navy", [18, 36, 72], [240, 240, 240]),
        ];
        for &(label, bg, fg) in cases {
            let mut rgba = vec![0u8; w * h * 4];
            for y in 0..h {
                for x in 0..w {
                    let off = (y * w + x) * 4;
                    let is_text = (30..210).contains(&x) && (40..280).contains(&y) && y % 20 < 3;
                    let c = if is_text { fg } else { bg };
                    rgba[off] = c[0];
                    rgba[off + 1] = c[1];
                    rgba[off + 2] = c[2];
                    rgba[off + 3] = 255;
                }
            }
            let hist = crate::scanner::clean::clean_page_lab_with_luma_hist(
                &mut rgba,
                w,
                h,
                0.85,
                ScanFilterKind::EnhancedColor,
            );
            apply_filter_with_hist(
                &mut rgba,
                w,
                h,
                ScanFilterKind::EnhancedColor,
                hist.as_ref(),
                false,
            );

            let bg_off = (12 * w + 12) * 4;
            let fg_off = (40 * w + 100) * 4;
            let bg_lum = 0.299 * rgba[bg_off] as f32
                + 0.587 * rgba[bg_off + 1] as f32
                + 0.114 * rgba[bg_off + 2] as f32;
            let fg_lum = 0.299 * rgba[fg_off] as f32
                + 0.587 * rgba[fg_off + 1] as f32
                + 0.114 * rgba[fg_off + 2] as f32;
            let contrast = fg_lum - bg_lum;
            assert!(
                contrast > 150.0,
                "{label}: expected contrast > 150 after clean + EnhancedColor, got {contrast:.1} (bg={bg_lum:.1}, fg={fg_lum:.1})"
            );
            assert!(
                bg_lum < 75.0,
                "{label}: expected dark background preserved (< 75), got {bg_lum:.1}"
            );
        }
    }

    #[test]
    fn sauvola_bw_handles_sub_16_narrow_widths_without_panic() {
        for (w, h) in [(1usize, 180usize), (7, 200)] {
            let mut buf = build_sauvola_test_pattern(w, h);
            for px in buf.as_chunks_mut::<4>().0 {
                px[3] = 255;
            }
            apply_filter_with_hist(&mut buf, w, h, ScanFilterKind::BwDocument, None, true);
            assert_eq!(buf.len(), w * h * 4);
            for px in buf.as_chunks::<4>().0 {
                assert_eq!(px[0], px[1]);
                assert_eq!(px[1], px[2]);
                assert_eq!(px[3], 255);
            }
        }
    }

    #[test]
    fn grayscale_and_warm_paper_preserve_dark_mode_gradient_and_dim_text() {
        let w = 200usize;
        let h = 200usize;
        // Dark-mode gradient page (top ~30 luma -> bottom ~52 luma) with ~5% bright white text
        // and dim secondary text at luma 115.
        let mut grad_src = vec![0u8; w * h * 4];
        for y in 0..h {
            let bg_v = (30.0 + (y as f32 / (h - 1) as f32) * 22.0).round() as u8;
            for x in 0..w {
                let off = (y * w + x) * 4;
                let is_bright_text = (20..120).contains(&x) && (20..120).contains(&y) && y % 10 < 2;
                let is_dim_text = (20..120).contains(&x) && (130..160).contains(&y) && y % 10 < 2;
                let c = if is_bright_text {
                    [240, 240, 240]
                } else if is_dim_text {
                    [115, 115, 115]
                } else {
                    [bg_v, bg_v, bg_v.saturating_add(4)]
                };
                grad_src[off] = c[0];
                grad_src[off + 1] = c[1];
                grad_src[off + 2] = c[2];
                grad_src[off + 3] = 255;
            }
        }

        let bottom_bg_off = ((h - 10) * w + (w - 10)) * 4;
        let dim_text_off = (130 * w + 50) * 4;
        let bright_text_off = (20 * w + 50) * 4;

        for filter in [ScanFilterKind::Grayscale, ScanFilterKind::WarmPaper] {
            let mut out = grad_src.clone();
            apply_filter_with_hist(&mut out, w, h, filter, None, true);

            let luma_at = |off: usize| -> f32 {
                0.299 * out[off] as f32 + 0.587 * out[off + 1] as f32 + 0.114 * out[off + 2] as f32
            };
            let bg_lum = luma_at(bottom_bg_off);
            let dim_lum = luma_at(dim_text_off);
            let bright_lum = luma_at(bright_text_off);

            assert!(
                bg_lum < 75.0,
                "{filter:?}: dark-mode bottom background was lifted too high: {bg_lum:.1}"
            );
            assert!(
                dim_lum > bg_lum + 35.0 && dim_lum < 180.0,
                "{filter:?}: dim secondary text should stay mid-tone without clipping, got {dim_lum:.1} (bg={bg_lum:.1})"
            );
            assert!(
                bright_lum > 210.0,
                "{filter:?}: bright text should stay bright, got {bright_lum:.1}"
            );
        }

        // Nearly uniform dark page with no bright text (p99 <= p50 + 35.0): white_pt clamps to 255.0.
        let mut uniform_dark = vec![0u8; w * h * 4];
        for y in 0..h {
            let v = 38 + ((y * 12) / h) as u8;
            for x in 0..w {
                let off = (y * w + x) * 4;
                uniform_dark[off] = v;
                uniform_dark[off + 1] = v;
                uniform_dark[off + 2] = v + 4;
                uniform_dark[off + 3] = 255;
            }
        }
        for filter in [ScanFilterKind::Grayscale, ScanFilterKind::WarmPaper] {
            let mut out = uniform_dark.clone();
            apply_filter_with_hist(&mut out, w, h, filter, None, true);
            let off = ((h - 10) * w + (w - 10)) * 4;
            let bg_lum =
                0.299 * out[off] as f32 + 0.587 * out[off + 1] as f32 + 0.114 * out[off + 2] as f32;
            assert!(
                bg_lum < 75.0,
                "{filter:?}: uniform dark page was bleached to {bg_lum:.1}"
            );
        }
    }

    #[test]
    fn enhanced_color_and_whiteboard_preserve_colored_paper_stocks_without_clipping() {
        let w = 200usize;
        let h = 200usize;
        // (label, paper_rgb, filters_to_check)
        // Note: `[175, 202, 232]` (b* ≈ -17.6) sits inside Whiteboard's cool-fluorescent board
        // lighting envelope (`|b*| <= 18`), whereas `[155, 192, 238]` (b* ≈ -25) is classified
        // as colored paper by both EnhancedColor and Whiteboard.
        let stocks: &[(&str, [u8; 3], &[ScanFilterKind])] = &[
            (
                "kraft",
                [190, 155, 115],
                &[ScanFilterKind::EnhancedColor, ScanFilterKind::Whiteboard],
            ),
            (
                "pastel_blue_magic",
                [175, 202, 232],
                &[ScanFilterKind::EnhancedColor],
            ),
            (
                "pastel_blue_strong",
                [140, 178, 218],
                &[ScanFilterKind::EnhancedColor, ScanFilterKind::Whiteboard],
            ),
            (
                "pastel_pink",
                [230, 188, 196],
                &[ScanFilterKind::EnhancedColor, ScanFilterKind::Whiteboard],
            ),
        ];

        for &(label, paper, filters) in stocks {
            let mut src = vec![0u8; w * h * 4];
            for y in 0..h {
                for x in 0..w {
                    let off = (y * w + x) * 4;
                    let is_text = (30..170).contains(&x) && (40..160).contains(&y) && y % 20 < 3;
                    let c = if is_text { [35, 30, 25] } else { paper };
                    src[off] = c[0];
                    src[off + 1] = c[1];
                    src[off + 2] = c[2];
                    src[off + 3] = 255;
                }
            }

            let bg_off = (12 * w + 12) * 4;
            for &filter in filters {
                for neutralize_cast in [true, false] {
                    let mut out = src.clone();
                    apply_filter_with_hist(&mut out, w, h, filter, None, neutralize_cast);
                    let r = out[bg_off];
                    let g = out[bg_off + 1];
                    let b = out[bg_off + 2];
                    let spread = r.max(g).max(b) - r.min(g).min(b);

                    assert!(
                        r < 252 && g < 252 && b < 252,
                        "{label} + {filter:?} (neutralize_cast={neutralize_cast}) clipped background channel to white: ({r}, {g}, {b})"
                    );
                    assert!(
                        spread >= 25,
                        "{label} + {filter:?} (neutralize_cast={neutralize_cast}) bleached paper chroma: ({r}, {g}, {b}) spread={spread}"
                    );
                    match label {
                        "kraft" => assert!(r > g && g > b, "{label} + {filter:?}: ({r},{g},{b})"),
                        "pastel_blue_magic" | "pastel_blue_strong" => {
                            assert!(b > g && g > r, "{label} + {filter:?}: ({r},{g},{b})")
                        }
                        "pastel_pink" => {
                            assert!(r > b && b > g, "{label} + {filter:?}: ({r},{g},{b})")
                        }
                        _ => unreachable!(),
                    }
                }
            }
        }
    }
}
