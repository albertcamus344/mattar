use crate::scanner::dewarp::{DewarpGrid, GRID_N};
use crate::scanner::{
    dewarp, for_each_row_chunk_mut, for_each_row_chunk_uninit_mut, DewarpStats, NeuralDewarpGrid,
    RgbaInput, ScannerQuad,
};
use std::mem::MaybeUninit;

/// Precomputed output geometry and inverse homography (`dst -> src`) with optional
/// orthogonal rotation already folded into the destination corner mapping.
#[derive(Debug, Clone, Copy)]
pub struct PreparedWarp {
    pub dst_w: usize,
    pub dst_h: usize,
    pub h: [f32; 8],
    pub is_identity: bool,
}

/// Computes target output dimensions and inverse homography (`dst -> src`) for a perspective
/// quad and orthogonal rotation (`0 / 90 / 180 / 270` degrees).
pub fn prepare_warp(
    sw: usize,
    sh: usize,
    quad: ScannerQuad,
    max_long_edge: usize,
    rotation_deg: i32,
) -> Option<PreparedWarp> {
    if sw == 0 || sh == 0 {
        return None;
    }
    let q = if quad.is_convex() && quad.area() > 0.02 {
        quad
    } else {
        ScannerQuad::full_frame()
    };

    let steps = rotation_deg.rem_euclid(360) / 90;
    let full_frame = q.is_full_frame();
    if full_frame && sw.max(sh) <= max_long_edge && steps == 0 {
        return Some(PreparedWarp {
            dst_w: sw,
            dst_h: sh,
            h: [1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0],
            is_identity: true,
        });
    }

    let s_wf = (sw - 1).max(1) as f64;
    let s_hf = (sh - 1).max(1) as f64;
    let src_pts = [
        (q.tl_x as f64 * s_wf, q.tl_y as f64 * s_hf),
        (q.tr_x as f64 * s_wf, q.tr_y as f64 * s_hf),
        (q.br_x as f64 * s_wf, q.br_y as f64 * s_hf),
        (q.bl_x as f64 * s_wf, q.bl_y as f64 * s_hf),
    ];

    let (dst_w, dst_h) = compute_target_dimensions(src_pts, sw, sh, full_frame, max_long_edge);

    // Fold orthogonal rotation directly into the 4-corner homography mapping.
    let (out_w, out_h, rot_src_pts) = match steps {
        1 => (
            dst_h,
            dst_w,
            [src_pts[3], src_pts[0], src_pts[1], src_pts[2]],
        ),
        2 => (
            dst_w,
            dst_h,
            [src_pts[2], src_pts[3], src_pts[0], src_pts[1]],
        ),
        3 => (
            dst_h,
            dst_w,
            [src_pts[1], src_pts[2], src_pts[3], src_pts[0]],
        ),
        _ => (dst_w, dst_h, src_pts),
    };

    let dst_pts = [
        (0.0, 0.0),
        ((out_w - 1) as f64, 0.0),
        ((out_w - 1) as f64, (out_h - 1) as f64),
        (0.0, (out_h - 1) as f64),
    ];

    let h64 = solve_homography(dst_pts, rot_src_pts)?;
    let h = [
        h64[0] as f32,
        h64[1] as f32,
        h64[2] as f32,
        h64[3] as f32,
        h64[4] as f32,
        h64[5] as f32,
        h64[6] as f32,
        h64[7] as f32,
    ];

    Some(PreparedWarp {
        dst_w: out_w,
        dst_h: out_h,
        h,
        is_identity: false,
    })
}

fn compute_target_dimensions(
    src_pts: [(f64, f64); 4],
    sw: usize,
    sh: usize,
    full_frame: bool,
    max_long_edge: usize,
) -> (usize, usize) {
    let (mut dst_w, mut dst_h) = if full_frame {
        (sw.max(64), sh.max(64))
    } else {
        let dist = |a: (f64, f64), b: (f64, f64)| -> f64 {
            ((a.0 - b.0).powi(2) + (a.1 - b.1).powi(2)).sqrt()
        };
        let top_w = dist(src_pts[0], src_pts[1]);
        let bot_w = dist(src_pts[3], src_pts[2]);
        let left_h = dist(src_pts[0], src_pts[3]);
        let right_h = dist(src_pts[1], src_pts[2]);

        let base_w = top_w.max(bot_w);
        let base_h = left_h.max(right_h);

        let (raw_w, raw_h) =
            if let Some(est_ratio) = estimate_projective_aspect_ratio(src_pts, sw, sh) {
                let bounded_est = if base_w > 1e-6 && base_h > 1e-6 {
                    let obs_ratio = base_h / base_w;
                    est_ratio.clamp(obs_ratio * 0.4, obs_ratio * 2.5)
                } else {
                    est_ratio
                };
                let ratio = bounded_est.clamp(0.15, 6.5);
                if base_w * ratio >= base_h {
                    (base_w, base_w * ratio)
                } else {
                    (base_h / ratio, base_h)
                }
            } else {
                (base_w, base_h)
            };

        (
            raw_w.round().max(64.0) as usize,
            raw_h.round().max(64.0) as usize,
        )
    };

    let long_edge = dst_w.max(dst_h);
    if long_edge > max_long_edge {
        let scale = max_long_edge as f64 / long_edge as f64;
        dst_w = ((dst_w as f64 * scale).round() as usize).max(64);
        dst_h = ((dst_h as f64 * scale).round() as usize).max(64);
    }

    (dst_w, dst_h)
}

/// Samples a downsampled warped luminance preview (`ww x wh`) and margin spine-shading bias
/// directly from `src` through `warp.h` without materializing a full-resolution warped buffer.
pub fn sample_warped_preview_luma_and_spine_bias(
    src: &[u8],
    sw: usize,
    sh: usize,
    warp: &PreparedWarp,
    ww: usize,
    wh: usize,
) -> (Vec<f32>, f32) {
    let h = &warp.h;
    let dst_w = warp.dst_w;
    let dst_h = warp.dst_h;
    let Some(src_len) = sw.checked_mul(sh).and_then(|n| n.checked_mul(4)) else {
        return (Vec::new(), 0.0);
    };
    let Some(preview_len) = ww.checked_mul(wh) else {
        return (Vec::new(), 0.0);
    };
    if ww == 0 || wh == 0 || dst_w == 0 || dst_h == 0 || src.len() < src_len {
        return (Vec::new(), 0.0);
    }
    let mut luma = vec![0.0f32; preview_len];

    for y in 0..wh {
        let wy = (y * dst_h / wh).min(dst_h - 1) as f32;
        let drow = y * ww;
        for x in 0..ww {
            let wx = (x * dst_w / ww).min(dst_w - 1) as f32;
            let denom = h[6] * wx + h[7] * wy + 1.0;
            if denom.abs() < 1e-6 {
                continue;
            }
            let inv_d = 1.0 / denom;
            let sx = (h[0] * wx + h[1] * wy + h[2]) * inv_d;
            let sy = (h[3] * wx + h[4] * wy + h[5]) * inv_d;
            luma[drow + x] = sample_bilinear_luma_f32(src, sw, sh, sx, sy);
        }
    }

    let band = (dst_w / 10).max(4);
    let step_y = (dst_h / 48).max(1);
    let step_x = (band / 8).max(1);
    let mut left_sum = 0.0f64;
    let mut right_sum = 0.0f64;
    let mut count = 0u64;

    for y in (dst_h / 8..dst_h * 7 / 8).step_by(step_y) {
        let wy = y as f32;
        for dx in (0..band).step_by(step_x) {
            let lx = dx as f32;
            let ld = h[6] * lx + h[7] * wy + 1.0;
            if ld.abs() >= 1e-6 {
                let inv_ld = 1.0 / ld;
                let lsx = (h[0] * lx + h[1] * wy + h[2]) * inv_ld;
                let lsy = (h[3] * lx + h[4] * wy + h[5]) * inv_ld;
                left_sum += sample_bilinear_luma_f32(src, sw, sh, lsx, lsy) as f64;
            }

            let rx = (dst_w - 1 - dx) as f32;
            let rd = h[6] * rx + h[7] * wy + 1.0;
            if rd.abs() >= 1e-6 {
                let inv_rd = 1.0 / rd;
                let rsx = (h[0] * rx + h[1] * wy + h[2]) * inv_rd;
                let rsy = (h[3] * rx + h[4] * wy + h[5]) * inv_rd;
                right_sum += sample_bilinear_luma_f32(src, sw, sh, rsx, rsy) as f64;
            }
            count += 1;
        }
    }

    let spine_bias = if count > 0 {
        let diff = (right_sum - left_sum) as f32 / count as f32;
        (diff / 38.0).clamp(-1.0, 1.0)
    } else {
        0.0
    };

    (luma, spine_bias)
}

#[inline]
fn is_in_source_bounds(sx: f32, sy: f32, max_sx: f32, max_sy: f32) -> bool {
    sx.is_finite() && sy.is_finite() && (0.0..=max_sx).contains(&sx) && (0.0..=max_sy).contains(&sy)
}

#[inline]
fn sample_bilinear_luma_f32(src: &[u8], w: usize, h: usize, x: f32, y: f32) -> f32 {
    if w == 0 || h == 0 {
        return 0.0;
    }
    let max_x = (w - 1) as f32;
    let max_y = (h - 1) as f32;
    if !is_in_source_bounds(x, y, max_x, max_y) {
        return 255.0;
    }
    let cx = x.clamp(0.0, max_x);
    let cy = y.clamp(0.0, max_y);
    let x0 = cx as usize;
    let y0 = cy as usize;
    let x1 = (x0 + 1).min(w - 1);
    let y1 = (y0 + 1).min(h - 1);
    let fx = cx - x0 as f32;
    let fy = cy - y0 as f32;

    let luma_at = |px: usize, py: usize| -> f32 {
        let off = (py * w + px) * 4;
        0.299 * src[off] as f32 + 0.587 * src[off + 1] as f32 + 0.114 * src[off + 2] as f32
    };

    let l00 = luma_at(x0, y0);
    let l10 = luma_at(x1, y0);
    let l01 = luma_at(x0, y1);
    let l11 = luma_at(x1, y1);
    let top = l00 + (l10 - l00) * fx;
    let bot = l01 + (l11 - l01) * fx;
    top + (bot - top) * fy
}

const MIP_SCALE_THRESHOLD: f32 = 1.5;
const MIP_SCALE_THRESHOLD_SQ: f32 = MIP_SCALE_THRESHOLD * MIP_SCALE_THRESHOLD;
const MIP_MIN_DIM: usize = 4;

struct MipLevel {
    data: Vec<u8>,
    w: usize,
    h: usize,
    scale_x: f32,
    scale_y: f32,
}

impl MipLevel {
    #[inline(always)]
    fn bicubic_src(&self) -> BicubicSrc<'_> {
        BicubicSrc::from_validated(&self.data, self.w, self.h)
    }
}

struct MipPyramid {
    levels: Vec<MipLevel>,
}

impl MipPyramid {
    fn build_if_needed(src: &[u8], sw: usize, sh: usize, max_scale: f32) -> Self {
        if !max_scale.is_finite() || max_scale <= MIP_SCALE_THRESHOLD {
            return Self { levels: Vec::new() };
        }
        let needed = select_mip_level_from_scale_sq(max_scale * max_scale, usize::MAX);
        let mut levels: Vec<MipLevel> = Vec::with_capacity(needed);
        let mut cur_w = sw;
        let mut cur_h = sh;

        for _ in 0..needed {
            let next_w = cur_w / 2;
            let next_h = cur_h / 2;
            if next_w < MIP_MIN_DIM || next_h < MIP_MIN_DIM {
                break;
            }
            let prev_data: &[u8] = match levels.last() {
                Some(prev) => &prev.data,
                None => src,
            };
            let data = downsample_box_2x_rgba(prev_data, cur_w, cur_h, next_w, next_h);
            if data.len() < next_w.saturating_mul(next_h).saturating_mul(4) {
                break;
            }
            levels.push(MipLevel {
                data,
                w: next_w,
                h: next_h,
                scale_x: next_w as f32 / sw as f32,
                scale_y: next_h as f32 / sh as f32,
            });
            cur_w = next_w;
            cur_h = next_h;
        }

        Self { levels }
    }

    #[inline]
    fn uniform_level(&self, min_scale: f32, max_scale: f32) -> Option<usize> {
        if self.levels.is_empty() {
            return Some(0);
        }
        let max_len = self.levels.len();
        let lo = min_scale * 0.98;
        let hi = max_scale * 1.02;
        let min_lvl = select_mip_level_from_scale_sq(lo * lo, max_len);
        let max_lvl = select_mip_level_from_scale_sq(hi * hi, max_len);
        if min_lvl == max_lvl {
            Some(min_lvl)
        } else {
            None
        }
    }

    #[inline(always)]
    fn sample_bicubic_level(
        &self,
        src_view: BicubicSrc<'_>,
        level: usize,
        sx: f32,
        sy: f32,
    ) -> [u8; 3] {
        if level == 0 {
            return src_view.sample_clamped(sx, sy);
        }
        let lvl = &self.levels[level - 1];
        let lvl_view = lvl.bicubic_src();
        let mx = ((sx + 0.5) * lvl.scale_x - 0.5).clamp(0.0, lvl_view.max_xf);
        let my = ((sy + 0.5) * lvl.scale_y - 0.5).clamp(0.0, lvl_view.max_yf);
        lvl_view.sample_clamped(mx, my)
    }

    #[inline(always)]
    fn sample_bicubic_from_scale_sq(
        &self,
        src_view: BicubicSrc<'_>,
        sx: f32,
        sy: f32,
        scale_sq: f32,
    ) -> [u8; 3] {
        let level = select_mip_level_from_scale_sq(scale_sq, self.levels.len());
        self.sample_bicubic_level(src_view, level, sx, sy)
    }
}

/// Selects mip level `k` (`0` = full-resolution `src`, `1` = 2x, `2` = 4x, ...) from squared
/// local source-to-destination scale. Levels switch at `1.5, 3.0, 6.0, ...` (`scale_sq` at
/// `2.25, 9.0, 36.0, ...`) so the effective sampling ratio on the chosen mip stays `<= 1.5x`.
#[inline]
fn select_mip_level_from_scale_sq(scale_sq: f32, max_level: usize) -> usize {
    if !scale_sq.is_finite() || scale_sq <= MIP_SCALE_THRESHOLD_SQ || max_level == 0 {
        return 0;
    }
    let mut level = 1usize;
    let mut thresh_sq = MIP_SCALE_THRESHOLD_SQ * 4.0;
    while level < max_level && scale_sq > thresh_sq {
        level += 1;
        thresh_sq *= 4.0;
    }
    level
}

/// Computes squared local source-to-destination scale `max(||d(sx,sy)/dx||^2, ||d(sx,sy)/dy||^2)`
/// from the inverse homography Jacobian at `(sx, sy)` with `inv_d = 1 / (h[6]*wx + h[7]*wy + 1)`.
#[inline]
fn local_homography_scale_sq_f32(h: &[f32; 8], sx: f32, sy: f32, inv_d: f32) -> f32 {
    let dsx_dx = (h[0] - sx * h[6]) * inv_d;
    let dsy_dx = (h[3] - sy * h[6]) * inv_d;
    let dsx_dy = (h[1] - sx * h[7]) * inv_d;
    let dsy_dy = (h[4] - sy * h[7]) * inv_d;
    let sq_x = dsx_dx * dsx_dx + dsy_dx * dsy_dx;
    let sq_y = dsx_dy * dsx_dy + dsy_dy * dsy_dy;
    sq_x.max(sq_y)
}

/// Estimates the `(min_scale, max_scale)` local source-to-destination scale range over the
/// destination rectangle by evaluating the inverse homography Jacobian at a 3x3 sample grid
/// (corners, midpoints, center).
fn estimate_homography_scale_range_f32(h: &[f32; 8], dst_w: usize, dst_h: usize) -> (f32, f32) {
    let max_x = dst_w.saturating_sub(1) as f32;
    let max_y = dst_h.saturating_sub(1) as f32;
    let xs = [0.0f32, max_x * 0.5, max_x];
    let ys = [0.0f32, max_y * 0.5, max_y];
    let mut min_sq = f32::INFINITY;
    let mut max_sq = 0.0f32;
    for &wy in &ys {
        for &wx in &xs {
            let denom = h[6] * wx + h[7] * wy + 1.0;
            if denom.abs() < 1e-6 {
                continue;
            }
            let inv_d = 1.0 / denom;
            let sx = (h[0] * wx + h[1] * wy + h[2]) * inv_d;
            let sy = (h[3] * wx + h[4] * wy + h[5]) * inv_d;
            let sq = local_homography_scale_sq_f32(h, sx, sy, inv_d);
            if sq.is_finite() {
                if sq < min_sq {
                    min_sq = sq;
                }
                if sq > max_sq {
                    max_sq = sq;
                }
            }
        }
    }
    let min_scale = if min_sq.is_finite() {
        min_sq.sqrt()
    } else {
        0.0
    };
    (min_scale, max_sq.sqrt())
}

/// Downsamples an RGBA buffer by ~2x (`nw = sw / 2`, `nh = sh / 2`) using an exact box filter.
/// Uses a parallel 2x2 integer average when both dimensions are even, and a parallel separable
/// polyphase pass (`[nw - ox, nw, ox + 1] / sw`) using precomputed fixed-point reciprocals on
/// odd dimensions so the last row/column never drops and zero integer divisions execute per pixel.
/// Downsamples an RGBA buffer by ~2x (`nw = sw / 2`, `nh = sh / 2`) using an exact box filter.
/// Uses a parallel 2x2 integer average when both dimensions are even, and a parallel separable
/// polyphase pass (`[nw - ox, nw, ox + 1] / sw`) using precomputed fixed-point reciprocals on
/// odd dimensions so the last row/column never drops and zero integer divisions execute per pixel.
///
/// The odd-dimension path fuses the horizontal polyphase pass into per-strip scratch rows instead
/// of materializing a full `sh x nw x 3` intermediate, keeping peak memory independent of `sh`.
/// Returns an empty buffer for zero dimensions or a truncated `src`.
pub fn downsample_box_2x_rgba(src: &[u8], sw: usize, sh: usize, nw: usize, nh: usize) -> Vec<u8> {
    if sw == 0 || sh == 0 || nw == 0 || nh == 0 {
        return Vec::new();
    }
    let Some(src_len) = sw.checked_mul(sh).and_then(|n| n.checked_mul(4)) else {
        return Vec::new();
    };
    if src.len() < src_len {
        return Vec::new();
    }
    let src_stride = sw * 4;
    let dst_row_stride = nw * 4;
    let Some(dst_len) = nh.checked_mul(dst_row_stride) else {
        return Vec::new();
    };
    let mut dst = vec![255u8; dst_len];

    if sw.is_multiple_of(2) && sh.is_multiple_of(2) {
        for_each_row_chunk_mut(&mut dst, nh, dst_row_stride, 64, |y_start, chunk| {
            for (local_y, row_buf) in chunk.chunks_exact_mut(dst_row_stride).enumerate() {
                let oy = y_start + local_y;
                let row0 = (oy * 2) * src_stride;
                let row1 = row0 + src_stride;
                let r0 = &src[row0..row0 + src_stride];
                let r1 = &src[row1..row1 + src_stride];
                for ox in 0..nw {
                    let s = ox * 8;
                    let d = ox * 4;
                    row_buf[d] =
                        ((r0[s] as u32 + r0[s + 4] as u32 + r1[s] as u32 + r1[s + 4] as u32 + 2)
                            >> 2) as u8;
                    row_buf[d + 1] = ((r0[s + 1] as u32
                        + r0[s + 5] as u32
                        + r1[s + 1] as u32
                        + r1[s + 5] as u32
                        + 2)
                        >> 2) as u8;
                    row_buf[d + 2] = ((r0[s + 2] as u32
                        + r0[s + 6] as u32
                        + r1[s + 2] as u32
                        + r1[s + 6] as u32
                        + 2)
                        >> 2) as u8;
                }
            }
        });
        return dst;
    }

    let odd_x = !sw.is_multiple_of(2);
    let odd_y = !sh.is_multiple_of(2);
    let mul_x = ((1u64 << 32) + (sw as u64 / 2)) / sw as u64;
    let mul_y = ((1u64 << 32) + (sh as u64 / 2)) / sh as u64;

    // Process output rows in bounded strips so the horizontal scratch rows stay small
    // (peak = (2 * STRIP_ROWS + 1) * nw * 3 bytes per worker instead of sh * nw * 3).
    const STRIP_ROWS: usize = 32;
    let hrgb_stride = nw * 3;
    let hrows = STRIP_ROWS * 2 + 1;
    let strips = nh.div_ceil(STRIP_ROWS);
    let Some(strip_bytes) = STRIP_ROWS.checked_mul(dst_row_stride) else {
        return dst;
    };
    let Some(padded_len) = strips.checked_mul(strip_bytes) else {
        return dst;
    };
    // Pad to whole strips so `for_each_row_chunk_mut` can slice disjoint whole-strip chunks,
    // then truncate back to `nh` rows after the parallel pass.
    dst.resize(padded_len, 255);

    for_each_row_chunk_mut(&mut dst, strips, strip_bytes, 4, |strip_start, chunk| {
        let mut scratch = vec![0u8; hrows * hrgb_stride];
        for (local_strip, strip_buf) in chunk.chunks_exact_mut(strip_bytes).enumerate() {
            let strip_idx = strip_start + local_strip;
            let y0 = strip_idx * STRIP_ROWS;
            if y0 >= nh {
                continue;
            }
            let rows_in_strip = (nh - y0).min(STRIP_ROWS);
            let src_row_lo = 2 * y0;
            let last_out_row = y0 + rows_in_strip - 1;
            let src_row_hi = (2 * last_out_row + if odd_y { 2 } else { 1 }).min(sh - 1);

            // Pass 1 for this strip: horizontal polyphase downsample (sw -> nw, RGB, no alpha).
            for sy in src_row_lo..=src_row_hi {
                let in_row = &src[sy * src_stride..(sy + 1) * src_stride];
                let hoff = (sy - src_row_lo) * hrgb_stride;
                let out_row = &mut scratch[hoff..hoff + hrgb_stride];
                if odd_x {
                    for ox in 0..nw {
                        let w0 = (nw - ox) as u32;
                        let w1 = nw as u32;
                        let w2 = (ox + 1) as u32;
                        let s0 = ox * 8;
                        let d = ox * 3;
                        let r = in_row[s0] as u32 * w0
                            + in_row[s0 + 4] as u32 * w1
                            + in_row[s0 + 8] as u32 * w2;
                        let g = in_row[s0 + 1] as u32 * w0
                            + in_row[s0 + 5] as u32 * w1
                            + in_row[s0 + 9] as u32 * w2;
                        let b = in_row[s0 + 2] as u32 * w0
                            + in_row[s0 + 6] as u32 * w1
                            + in_row[s0 + 10] as u32 * w2;
                        out_row[d] = ((r as u64 * mul_x + (1u64 << 31)) >> 32) as u8;
                        out_row[d + 1] = ((g as u64 * mul_x + (1u64 << 31)) >> 32) as u8;
                        out_row[d + 2] = ((b as u64 * mul_x + (1u64 << 31)) >> 32) as u8;
                    }
                } else {
                    for ox in 0..nw {
                        let s0 = ox * 8;
                        let d = ox * 3;
                        out_row[d] = ((in_row[s0] as u32 + in_row[s0 + 4] as u32 + 1) >> 1) as u8;
                        out_row[d + 1] =
                            ((in_row[s0 + 1] as u32 + in_row[s0 + 5] as u32 + 1) >> 1) as u8;
                        out_row[d + 2] =
                            ((in_row[s0 + 2] as u32 + in_row[s0 + 6] as u32 + 1) >> 1) as u8;
                    }
                }
            }

            // Pass 2 for this strip: vertical polyphase downsample (sh -> nh) with alpha = 255.
            for ly in 0..rows_in_strip {
                let oy = y0 + ly;
                let dstart = ly * dst_row_stride;
                let out_row = &mut strip_buf[dstart..dstart + dst_row_stride];
                let b0 = (2 * oy - src_row_lo) * hrgb_stride;
                let b1 = b0 + hrgb_stride;
                if odd_y {
                    let b2 = b1 + hrgb_stride;
                    let r0 = &scratch[b0..b0 + hrgb_stride];
                    let r1 = &scratch[b1..b1 + hrgb_stride];
                    let r2 = &scratch[b2..b2 + hrgb_stride];
                    let w0 = (nh - oy) as u32;
                    let w1 = nh as u32;
                    let w2 = (oy + 1) as u32;
                    for ox in 0..nw {
                        let s = ox * 3;
                        let d = ox * 4;
                        let r = r0[s] as u32 * w0 + r1[s] as u32 * w1 + r2[s] as u32 * w2;
                        let g =
                            r0[s + 1] as u32 * w0 + r1[s + 1] as u32 * w1 + r2[s + 1] as u32 * w2;
                        let b =
                            r0[s + 2] as u32 * w0 + r1[s + 2] as u32 * w1 + r2[s + 2] as u32 * w2;
                        out_row[d] = ((r as u64 * mul_y + (1u64 << 31)) >> 32) as u8;
                        out_row[d + 1] = ((g as u64 * mul_y + (1u64 << 31)) >> 32) as u8;
                        out_row[d + 2] = ((b as u64 * mul_y + (1u64 << 31)) >> 32) as u8;
                    }
                } else {
                    let r0 = &scratch[b0..b0 + hrgb_stride];
                    let r1 = &scratch[b1..b1 + hrgb_stride];
                    for ox in 0..nw {
                        let s = ox * 3;
                        let d = ox * 4;
                        out_row[d] = ((r0[s] as u32 + r1[s] as u32 + 1) >> 1) as u8;
                        out_row[d + 1] = ((r0[s + 1] as u32 + r1[s + 1] as u32 + 1) >> 1) as u8;
                        out_row[d + 2] = ((r0[s + 2] as u32 + r1[s + 2] as u32 + 1) >> 1) as u8;
                    }
                }
            }
        }
    });

    dst.truncate(nh * dst_row_stride);
    dst
}

/// Allocates a `Vec<u8>` of `len` bytes without zero-filling it, invokes `fill` to initialize
/// every byte of `spare_capacity_mut()[..len]`, and sets length to `len`.
///
/// # Safety
/// `fill` must initialize every byte in the provided `&mut [MaybeUninit<u8>]` slice.
#[inline]
unsafe fn build_uninit_rgba_vec(len: usize, fill: impl FnOnce(&mut [MaybeUninit<u8>])) -> Vec<u8> {
    let mut out = Vec::<u8>::with_capacity(len);
    fill(&mut out.spare_capacity_mut()[..len]);
    // SAFETY: Caller guarantees `fill` initialized all `len` bytes before returning.
    unsafe {
        out.set_len(len);
    }
    out
}

#[inline(always)]
fn write_rgba_uninit(row_buf: &mut [MaybeUninit<u8>], off: usize, px: [u8; 3]) {
    row_buf[off].write(px[0]);
    row_buf[off + 1].write(px[1]);
    row_buf[off + 2].write(px[2]);
    row_buf[off + 3].write(255);
}

#[inline(always)]
fn write_white_uninit(row_buf: &mut [MaybeUninit<u8>], off: usize) {
    row_buf[off].write(255);
    row_buf[off + 1].write(255);
    row_buf[off + 2].write(255);
    row_buf[off + 3].write(255);
}

/// Monomorphized parallel projective scanline loop preserving `for_each_row_chunk_uninit_mut`
/// while hoisting mipmap dispatch outside inner pixel loops.
///
/// Specializes affine homographies (`h[6].abs() < 1e-9 && h[7].abs() < 1e-9`) to step
/// `(sx, sy)` linearly per pixel without per-pixel `1.0 / denom` divisions.
/// Writes every byte in `out[..dst_h * row_stride]` (when `row_stride == dst_w * 4`).
#[inline]
#[allow(clippy::too_many_arguments)]
fn warp_projective_scanlines<F>(
    out: &mut [MaybeUninit<u8>],
    dst_w: usize,
    dst_h: usize,
    row_stride: usize,
    src_bounds: (f32, f32),
    h: &[f32; 8],
    sample_px: F,
) where
    F: Fn(f32, f32, f32) -> [u8; 3] + Sync,
{
    let (max_sx, max_sy) = src_bounds;
    let is_affine = h[6].abs() < 1e-9 && h[7].abs() < 1e-9;
    if is_affine {
        let step_x = h[0];
        let step_y = h[3];
        for_each_row_chunk_uninit_mut(out, dst_h, row_stride, 64, |y_start, chunk| {
            for (local_y, row_buf) in chunk.chunks_exact_mut(row_stride).enumerate() {
                let yf = (y_start + local_y) as f32;
                let mut sx = h[1] * yf + h[2];
                let mut sy = h[4] * yf + h[5];
                for x in 0..dst_w {
                    let off = x * 4;
                    if is_in_source_bounds(sx, sy, max_sx, max_sy) {
                        let px = sample_px(sx, sy, 1.0);
                        write_rgba_uninit(row_buf, off, px);
                    } else {
                        write_white_uninit(row_buf, off);
                    }
                    sx += step_x;
                    sy += step_y;
                }
            }
        });
        return;
    }

    for_each_row_chunk_uninit_mut(out, dst_h, row_stride, 64, |y_start, chunk| {
        for (local_y, row_buf) in chunk.chunks_exact_mut(row_stride).enumerate() {
            let y = y_start + local_y;
            let yf = y as f32;
            let mut num_x = h[1] * yf + h[2];
            let mut num_y = h[4] * yf + h[5];
            let mut denom = h[7] * yf + 1.0;
            for x in 0..dst_w {
                let off = x * 4;
                if denom.abs() >= 1e-6 {
                    let inv_d = 1.0 / denom;
                    let sx = num_x * inv_d;
                    let sy = num_y * inv_d;
                    if is_in_source_bounds(sx, sy, max_sx, max_sy) {
                        let px = sample_px(sx, sy, inv_d);
                        write_rgba_uninit(row_buf, off, px);
                    } else {
                        write_white_uninit(row_buf, off);
                    }
                } else {
                    write_white_uninit(row_buf, off);
                }
                num_x += h[0];
                num_y += h[3];
                denom += h[6];
            }
        }
    });
}

/// Precomputes exclusive ending column indices for each of the `GRID_N` horizontal dewarp cells
/// so `0..dst_w` is partitioned into exact contiguous cell spans without per-pixel `sample_u`.
#[inline]
fn compute_dewarp_cell_ends(dst_w: usize) -> [usize; GRID_N] {
    if dst_w <= 1 {
        return [dst_w; GRID_N];
    }
    let max_x = dst_w - 1;
    let mut ends = [dst_w; GRID_N];
    for (cell, slot) in ends.iter_mut().enumerate().take(GRID_N - 1) {
        *slot = ((cell + 1) * max_x).div_ceil(GRID_N).min(dst_w);
    }
    ends
}

/// Monomorphized parallel dewarp scanline loop stepping linearly across the 32 horizontal cells
/// of `DewarpGridRow` without per-pixel `sample_u` calls, with an affine fast path when
/// `h[6].abs() < 1e-9 && h[7].abs() < 1e-9`.
/// Writes every byte in `out[..dst_h * row_stride]` (when `row_stride == dst_w * 4`).
#[inline]
#[allow(clippy::too_many_arguments)]
fn warp_dewarp_scanlines<F>(
    out: &mut [MaybeUninit<u8>],
    dst_w: usize,
    dst_h: usize,
    row_stride: usize,
    src_bounds: (f32, f32),
    h: &[f32; 8],
    grid: &DewarpGrid,
    sample_px: F,
) where
    F: Fn(f32, f32, f32) -> [u8; 3] + Sync,
{
    let (max_sx, max_sy) = src_bounds;
    let inv_w = 1.0f32 / (dst_w - 1).max(1) as f32;
    let inv_h = 1.0f32 / (dst_h - 1).max(1) as f32;
    let wf = dst_w as f32;
    let hf = dst_h as f32;
    let max_wx = (dst_w - 1) as f32;
    let max_wy = (dst_h - 1) as f32;
    let step_gx = inv_w * GRID_N as f32;
    let cell_ends = compute_dewarp_cell_ends(dst_w);
    let is_affine = h[6].abs() < 1e-9 && h[7].abs() < 1e-9;

    if is_affine {
        for_each_row_chunk_uninit_mut(out, dst_h, row_stride, 64, |y_start, chunk| {
            for (local_y, row_buf) in chunk.chunks_exact_mut(row_stride).enumerate() {
                let y = y_start + local_y;
                let v = y as f32 * inv_h;
                let grid_row = grid.row_for_v(v);
                let yf = y as f32;

                let mut x_start = 0usize;
                for (cell, &x_end) in cell_ends.iter().enumerate() {
                    if x_start >= x_end {
                        continue;
                    }
                    let gx0 = x_start as f32 * step_gx - cell as f32;
                    let dx0 = grid_row.dx[cell];
                    let ddx = grid_row.dx[cell + 1] - dx0;
                    let dy0 = grid_row.dy[cell];
                    let ddy = grid_row.dy[cell + 1] - dy0;

                    let wx_start = x_start as f32 + (dx0 + ddx * gx0) * wf;
                    let step_wx = 1.0 + ddx * step_gx * wf;
                    let wy_start = yf + (dy0 + ddy * gx0) * hf;
                    let step_wy = ddy * step_gx * hf;
                    let span_last = (x_end - x_start - 1) as f32;
                    let wx_end = wx_start + step_wx * span_last;
                    let wy_end = wy_start + step_wy * span_last;

                    let span_in_bounds = wx_start >= 0.0
                        && wx_start <= max_wx
                        && wx_end >= 0.0
                        && wx_end <= max_wx
                        && wy_start >= 0.0
                        && wy_start <= max_wy
                        && wy_end >= 0.0
                        && wy_end <= max_wy;

                    if span_in_bounds {
                        let mut sx = h[0] * wx_start + h[1] * wy_start + h[2];
                        let mut sy = h[3] * wx_start + h[4] * wy_start + h[5];
                        let step_sx = h[0] * step_wx + h[1] * step_wy;
                        let step_sy = h[3] * step_wx + h[4] * step_wy;
                        for x in x_start..x_end {
                            let off = x * 4;
                            if is_in_source_bounds(sx, sy, max_sx, max_sy) {
                                let px = sample_px(sx, sy, 1.0);
                                write_rgba_uninit(row_buf, off, px);
                            } else {
                                write_white_uninit(row_buf, off);
                            }
                            sx += step_sx;
                            sy += step_sy;
                        }
                    } else {
                        let mut wx_u = wx_start;
                        let mut wy_u = wy_start;
                        for x in x_start..x_end {
                            let off = x * 4;
                            let wx = wx_u.clamp(0.0, max_wx);
                            let wy = wy_u.clamp(0.0, max_wy);
                            let sx = h[0] * wx + h[1] * wy + h[2];
                            let sy = h[3] * wx + h[4] * wy + h[5];
                            if is_in_source_bounds(sx, sy, max_sx, max_sy) {
                                let px = sample_px(sx, sy, 1.0);
                                write_rgba_uninit(row_buf, off, px);
                            } else {
                                write_white_uninit(row_buf, off);
                            }
                            wx_u += step_wx;
                            wy_u += step_wy;
                        }
                    }

                    x_start = x_end;
                }
            }
        });
        return;
    }

    for_each_row_chunk_uninit_mut(out, dst_h, row_stride, 64, |y_start, chunk| {
        for (local_y, row_buf) in chunk.chunks_exact_mut(row_stride).enumerate() {
            let y = y_start + local_y;
            let v = y as f32 * inv_h;
            let grid_row = grid.row_for_v(v);
            let yf = y as f32;

            let mut x_start = 0usize;
            for (cell, &x_end) in cell_ends.iter().enumerate() {
                if x_start >= x_end {
                    continue;
                }
                let gx0 = x_start as f32 * step_gx - cell as f32;
                let dx0 = grid_row.dx[cell];
                let ddx = grid_row.dx[cell + 1] - dx0;
                let dy0 = grid_row.dy[cell];
                let ddy = grid_row.dy[cell + 1] - dy0;

                let wx_start = x_start as f32 + (dx0 + ddx * gx0) * wf;
                let step_wx = 1.0 + ddx * step_gx * wf;
                let wy_start = yf + (dy0 + ddy * gx0) * hf;
                let step_wy = ddy * step_gx * hf;
                let span_last = (x_end - x_start - 1) as f32;
                let wx_end = wx_start + step_wx * span_last;
                let wy_end = wy_start + step_wy * span_last;

                let span_in_bounds = wx_start >= 0.0
                    && wx_start <= max_wx
                    && wx_end >= 0.0
                    && wx_end <= max_wx
                    && wy_start >= 0.0
                    && wy_start <= max_wy
                    && wy_end >= 0.0
                    && wy_end <= max_wy;

                if span_in_bounds {
                    let mut num_x = h[0] * wx_start + h[1] * wy_start + h[2];
                    let mut num_y = h[3] * wx_start + h[4] * wy_start + h[5];
                    let mut denom = h[6] * wx_start + h[7] * wy_start + 1.0;
                    let step_nx = h[0] * step_wx + h[1] * step_wy;
                    let step_ny = h[3] * step_wx + h[4] * step_wy;
                    let step_d = h[6] * step_wx + h[7] * step_wy;
                    for x in x_start..x_end {
                        let off = x * 4;
                        if denom.abs() >= 1e-6 {
                            let inv_d = 1.0 / denom;
                            let sx = num_x * inv_d;
                            let sy = num_y * inv_d;
                            if is_in_source_bounds(sx, sy, max_sx, max_sy) {
                                let px = sample_px(sx, sy, inv_d);
                                write_rgba_uninit(row_buf, off, px);
                            } else {
                                write_white_uninit(row_buf, off);
                            }
                        } else {
                            write_white_uninit(row_buf, off);
                        }
                        num_x += step_nx;
                        num_y += step_ny;
                        denom += step_d;
                    }
                } else {
                    let mut wx_u = wx_start;
                    let mut wy_u = wy_start;
                    for x in x_start..x_end {
                        let off = x * 4;
                        let wx = wx_u.clamp(0.0, max_wx);
                        let wy = wy_u.clamp(0.0, max_wy);
                        let denom = h[6] * wx + h[7] * wy + 1.0;
                        if denom.abs() >= 1e-6 {
                            let inv_d = 1.0 / denom;
                            let sx = (h[0] * wx + h[1] * wy + h[2]) * inv_d;
                            let sy = (h[3] * wx + h[4] * wy + h[5]) * inv_d;
                            if is_in_source_bounds(sx, sy, max_sx, max_sy) {
                                let px = sample_px(sx, sy, inv_d);
                                write_rgba_uninit(row_buf, off, px);
                            } else {
                                write_white_uninit(row_buf, off);
                            }
                        } else {
                            write_white_uninit(row_buf, off);
                        }
                        wx_u += step_wx;
                        wy_u += step_wy;
                    }
                }

                x_start = x_end;
            }
        }
    });
}

/// Executes a single Catmull-Rom bicubic resampling pass composing perspective homography,
/// orthogonal rotation (baked into `warp`), and an optional 33x33 dewarp displacement grid.
pub fn warp_with_optional_dewarp_bicubic(
    src: impl RgbaInput,
    sw: usize,
    sh: usize,
    warp: &PreparedWarp,
    dewarp_grid: Option<&DewarpGrid>,
) -> Vec<u8> {
    let Some(src_len) = sw.checked_mul(sh).and_then(|n| n.checked_mul(4)) else {
        return Vec::new();
    };
    let dst_w = warp.dst_w;
    let dst_h = warp.dst_h;
    let src_slice = src.as_slice();
    if sw == 0 || sh == 0 || dst_w == 0 || dst_h == 0 || src_slice.len() < src_len {
        return Vec::new();
    }
    if warp.is_identity && dewarp_grid.is_none() && dst_w == sw && dst_h == sh {
        let mut out = src.into_vec();
        out.truncate(src_len);
        return out;
    }
    let Some(src_view) = BicubicSrc::new(src_slice, sw, sh) else {
        return Vec::new();
    };
    let h = &warp.h;
    let Some(row_stride) = dst_w.checked_mul(4) else {
        return Vec::new();
    };
    let Some(out_len) = dst_h.checked_mul(row_stride) else {
        return Vec::new();
    };
    let max_sx = src_view.max_xf;
    let max_sy = src_view.max_yf;
    let (min_scale, max_scale) = estimate_homography_scale_range_f32(h, dst_w, dst_h);
    let mip = MipPyramid::build_if_needed(src_slice, sw, sh, max_scale);
    let uniform_lvl = mip.uniform_level(min_scale, max_scale);

    // SAFETY: Every branch below writes all `dst_h * row_stride == out_len` bytes via
    // `warp_dewarp_scanlines` or `warp_projective_scanlines` (4 bytes per pixel for every `(x, y)`).
    unsafe {
        build_uninit_rgba_vec(out_len, |out| {
            if let Some(grid) = dewarp_grid {
                if let Some(level) = uniform_lvl {
                    if level == 0 {
                        warp_dewarp_scanlines(
                            out,
                            dst_w,
                            dst_h,
                            row_stride,
                            (max_sx, max_sy),
                            h,
                            grid,
                            |sx, sy, _inv_d| src_view.sample_clamped(sx, sy),
                        );
                    } else {
                        let lvl = &mip.levels[level - 1];
                        let lvl_view = lvl.bicubic_src();
                        warp_dewarp_scanlines(
                            out,
                            dst_w,
                            dst_h,
                            row_stride,
                            (max_sx, max_sy),
                            h,
                            grid,
                            |sx, sy, _inv_d| {
                                let mx =
                                    ((sx + 0.5) * lvl.scale_x - 0.5).clamp(0.0, lvl_view.max_xf);
                                let my =
                                    ((sy + 0.5) * lvl.scale_y - 0.5).clamp(0.0, lvl_view.max_yf);
                                lvl_view.sample_clamped(mx, my)
                            },
                        );
                    }
                } else {
                    warp_dewarp_scanlines(
                        out,
                        dst_w,
                        dst_h,
                        row_stride,
                        (max_sx, max_sy),
                        h,
                        grid,
                        |sx, sy, inv_d| {
                            let scale_sq = local_homography_scale_sq_f32(h, sx, sy, inv_d);
                            mip.sample_bicubic_from_scale_sq(src_view, sx, sy, scale_sq)
                        },
                    );
                }
            } else if let Some(level) = uniform_lvl {
                if level == 0 {
                    warp_projective_scanlines(
                        out,
                        dst_w,
                        dst_h,
                        row_stride,
                        (max_sx, max_sy),
                        h,
                        |sx, sy, _inv_d| src_view.sample_clamped(sx, sy),
                    );
                } else {
                    let lvl = &mip.levels[level - 1];
                    let lvl_view = lvl.bicubic_src();
                    warp_projective_scanlines(
                        out,
                        dst_w,
                        dst_h,
                        row_stride,
                        (max_sx, max_sy),
                        h,
                        |sx, sy, _inv_d| {
                            let mx = ((sx + 0.5) * lvl.scale_x - 0.5).clamp(0.0, lvl_view.max_xf);
                            let my = ((sy + 0.5) * lvl.scale_y - 0.5).clamp(0.0, lvl_view.max_yf);
                            lvl_view.sample_clamped(mx, my)
                        },
                    );
                }
            } else {
                warp_projective_scanlines(
                    out,
                    dst_w,
                    dst_h,
                    row_stride,
                    (max_sx, max_sy),
                    h,
                    |sx, sy, inv_d| {
                        let scale_sq = local_homography_scale_sq_f32(h, sx, sy, inv_d);
                        mip.sample_bicubic_from_scale_sq(src_view, sx, sy, scale_sq)
                    },
                );
            }
        })
    }
}

/// Performs 4-point perspective unwarping using a double-precision 3x3 homography
/// and single-precision Catmull-Rom bicubic resampling.
pub fn warp_perspective_bicubic(
    src: &[u8],
    sw: usize,
    sh: usize,
    quad: ScannerQuad,
    max_long_edge: usize,
) -> (Vec<u8>, usize, usize) {
    let Some(src_len) = sw.checked_mul(sh).and_then(|n| n.checked_mul(4)) else {
        return (Vec::new(), 0, 0);
    };
    if sw == 0 || sh == 0 || src.len() < src_len {
        return (Vec::new(), 0, 0);
    }
    let Some(prepared) = prepare_warp(sw, sh, quad, max_long_edge, 0) else {
        return (src[..src_len].to_vec(), sw, sh);
    };
    let out = warp_with_optional_dewarp_bicubic(src, sw, sh, &prepared, None);
    (out, prepared.dst_w, prepared.dst_h)
}

#[allow(clippy::too_many_arguments)]
fn fallback_warp_and_rotate(
    src: impl RgbaInput,
    sw: usize,
    sh: usize,
    quad: ScannerQuad,
    rot: i32,
    max_long_edge: usize,
    prepared: Option<PreparedWarp>,
    stats: DewarpStats,
) -> (Vec<u8>, usize, usize, DewarpStats) {
    if let Some(prep) = prepared {
        let buf = warp_with_optional_dewarp_bicubic(src, sw, sh, &prep, None);
        (buf, prep.dst_w, prep.dst_h, stats)
    } else {
        let (mut buf, mut cur_w, mut cur_h) =
            warp_perspective_bicubic(src.as_slice(), sw, sh, quad, max_long_edge);
        if rot != 0 {
            let (rotated, rw, rh) = rotate_rgba_90(&buf, cur_w, cur_h, rot);
            buf = rotated;
            cur_w = rw;
            cur_h = rh;
        }
        (buf, cur_w, cur_h, stats)
    }
}

#[inline]
#[allow(clippy::too_many_arguments)]
fn warp_neural_fused_scanlines<F>(
    out: &mut [MaybeUninit<u8>],
    rot_w: usize,
    rot_h: usize,
    row_stride: usize,
    src_bounds: (f32, f32),
    h_mat: &[f32; 8],
    grid_xy: &[f32],
    grid_w: usize,
    grid_h: usize,
    strength: f32,
    sample_px: F,
) where
    F: Fn(f32, f32, f32) -> [u8; 3] + Sync,
{
    let (max_sx, max_sy) = src_bounds;
    let inv_w = 1.0f32 / (rot_w - 1).max(1) as f32;
    let inv_h = 1.0f32 / (rot_h - 1).max(1) as f32;
    let max_gx = (grid_w - 1) as f32;
    let step_gx = inv_w * max_gx;
    let rot_wf = (rot_w - 1) as f32;
    let rot_hf = (rot_h - 1) as f32;
    let half_rot_wf = 0.5 * rot_wf;
    let half_rot_hf = 0.5 * rot_hf;

    for_each_row_chunk_uninit_mut(out, rot_h, row_stride, 64, |y_start, chunk| {
        let mut row_sampler = dewarp::NeuralGridRowSamplerF32::new(grid_w, grid_h, strength);
        for (local_y, row_buf) in chunk.chunks_exact_mut(row_stride).enumerate() {
            let y = y_start + local_y;
            let v = y as f32 * inv_h;
            row_sampler.prepare_row(grid_xy, v);

            for x in 0..rot_w {
                let off = x * 4;
                let xf = x as f32;
                let (rx, ry) = row_sampler.sample_col(
                    xf * step_gx,
                    xf * inv_w,
                    half_rot_wf,
                    half_rot_hf,
                    rot_wf,
                    rot_hf,
                );

                let denom = h_mat[6] * rx + h_mat[7] * ry + 1.0;
                if denom.abs() < 1e-6 {
                    write_white_uninit(row_buf, off);
                    continue;
                }
                let inv_d = 1.0 / denom;
                let sx = (h_mat[0] * rx + h_mat[1] * ry + h_mat[2]) * inv_d;
                let sy = (h_mat[3] * rx + h_mat[4] * ry + h_mat[5]) * inv_d;
                if !is_in_source_bounds(sx, sy, max_sx, max_sy) {
                    write_white_uninit(row_buf, off);
                    continue;
                }

                let px = sample_px(sx, sy, inv_d);
                write_rgba_uninit(row_buf, off, px);
            }
        }
    });
}

/// Executes perspective unwarping, orthogonal rotation (0/90/180/270), and neural grid
/// dewarping in a single fused Catmull-Rom bicubic resampling pass.
///
/// Preserves the exact flat-page bypass threshold (`mean_disp < 0.010`):
/// when bypassed, neural dewarping is skipped and only warp (+ fast-path identity) + rotation run.
#[allow(clippy::too_many_arguments)]
pub fn warp_rotate_and_dewarp_fused(
    src: impl RgbaInput,
    sw: usize,
    sh: usize,
    quad: ScannerQuad,
    rotation_deg: i32,
    max_long_edge: usize,
    grid: &NeuralDewarpGrid,
    strength: f32,
) -> (Vec<u8>, usize, usize, DewarpStats) {
    let Some(src_len) = sw.checked_mul(sh).and_then(|n| n.checked_mul(4)) else {
        return (Vec::new(), 0, 0, DewarpStats::default());
    };
    if sw == 0 || sh == 0 || src.as_slice().len() < src_len {
        return (Vec::new(), 0, 0, DewarpStats::default());
    }
    let rot = rotation_deg.rem_euclid(360);
    let prepared = prepare_warp(sw, sh, quad, max_long_edge, rot);

    let Some(prep) = prepared else {
        return fallback_warp_and_rotate(
            src,
            sw,
            sh,
            quad,
            rot,
            max_long_edge,
            prepared,
            DewarpStats::default(),
        );
    };

    let rot_w = prep.dst_w;
    let rot_h = prep.dst_h;
    let grid_w = grid.grid_w as usize;
    let grid_h = grid.grid_h as usize;

    let mean_disp = match dewarp::validate_and_score_neural_grid(
        rot_w,
        rot_h,
        &grid.coords,
        grid_w,
        grid_h,
        strength,
    ) {
        Ok(d) => d,
        Err(stats) => {
            return fallback_warp_and_rotate(
                src,
                sw,
                sh,
                quad,
                rot,
                max_long_edge,
                prepared,
                stats,
            );
        }
    };
    let row_stride = rot_w * 4;
    let Some(out_len) = rot_h.checked_mul(row_stride) else {
        return fallback_warp_and_rotate(
            src,
            sw,
            sh,
            quad,
            rot,
            max_long_edge,
            prepared,
            DewarpStats::default(),
        );
    };
    let src_slice = src.as_slice();
    let Some(src_view) = BicubicSrc::new(src_slice, sw, sh) else {
        return (Vec::new(), 0, 0, DewarpStats::default());
    };
    let s = strength.clamp(0.0, 1.0);

    let h_mat = prep.h;
    let max_sx = src_view.max_xf;
    let max_sy = src_view.max_yf;
    let spine_bias =
        dewarp::estimate_spine_bias_mapped(src_slice, sw, sh, rot_w, rot_h, |rx, ry| {
            let rxf = rx as f32;
            let ryf = ry as f32;
            let denom = h_mat[6] * rxf + h_mat[7] * ryf + 1.0;
            if denom.abs() < 1e-6 {
                return None;
            }
            let inv_d = 1.0 / denom;
            let sx = ((h_mat[0] * rxf + h_mat[1] * ryf + h_mat[2]) * inv_d).clamp(0.0, max_sx);
            let sy = ((h_mat[3] * rxf + h_mat[4] * ryf + h_mat[5]) * inv_d).clamp(0.0, max_sy);
            Some((sx as f64, sy as f64))
        });

    let (min_scale, max_scale) = estimate_homography_scale_range_f32(&h_mat, rot_w, rot_h);
    let mip = MipPyramid::build_if_needed(src_slice, sw, sh, max_scale);
    let uniform_lvl = mip.uniform_level(min_scale, max_scale);

    let grid_xy = grid.coords.as_slice();

    // SAFETY: Every branch below writes all `rot_h * row_stride == out_len` bytes via
    // `warp_neural_fused_scanlines` (4 bytes per pixel for every `(x, y)`).
    let mut out = unsafe {
        build_uninit_rgba_vec(out_len, |out| {
            if let Some(level) = uniform_lvl {
                if level == 0 {
                    warp_neural_fused_scanlines(
                        out,
                        rot_w,
                        rot_h,
                        row_stride,
                        (max_sx, max_sy),
                        &h_mat,
                        grid_xy,
                        grid_w,
                        grid_h,
                        s,
                        |sx, sy, _inv_d| src_view.sample_clamped(sx, sy),
                    );
                } else {
                    let lvl = &mip.levels[level - 1];
                    let lvl_view = lvl.bicubic_src();
                    warp_neural_fused_scanlines(
                        out,
                        rot_w,
                        rot_h,
                        row_stride,
                        (max_sx, max_sy),
                        &h_mat,
                        grid_xy,
                        grid_w,
                        grid_h,
                        s,
                        |sx, sy, _inv_d| {
                            let mx = ((sx + 0.5) * lvl.scale_x - 0.5).clamp(0.0, lvl_view.max_xf);
                            let my = ((sy + 0.5) * lvl.scale_y - 0.5).clamp(0.0, lvl_view.max_yf);
                            lvl_view.sample_clamped(mx, my)
                        },
                    );
                }
            } else {
                warp_neural_fused_scanlines(
                    out,
                    rot_w,
                    rot_h,
                    row_stride,
                    (max_sx, max_sy),
                    &h_mat,
                    grid_xy,
                    grid_w,
                    grid_h,
                    s,
                    |sx, sy, inv_d| {
                        let scale_sq = local_homography_scale_sq_f32(&h_mat, sx, sy, inv_d);
                        mip.sample_bicubic_from_scale_sq(src_view, sx, sy, scale_sq)
                    },
                );
            }
        })
    };

    dewarp::apply_spine_gutter_lift(&mut out, rot_w, rot_h, spine_bias, strength);

    (
        out,
        rot_w,
        rot_h,
        DewarpStats {
            applied: true,
            curvature_score: mean_disp,
        },
    )
}

pub fn rotate_rgba_90(src: &[u8], w: usize, h: usize, deg: i32) -> (Vec<u8>, usize, usize) {
    let Some(len) = w.checked_mul(h).and_then(|n| n.checked_mul(4)) else {
        return (Vec::new(), 0, 0);
    };
    if w == 0 || h == 0 || src.len() < len {
        return (Vec::new(), 0, 0);
    }
    let steps = deg.rem_euclid(360) / 90;
    let src = &src[..len];
    match steps {
        1 => {
            let mut out = vec![0u8; len];
            let nw = h;
            let nh = w;
            for y in 0..h {
                for x in 0..w {
                    let nx = h - 1 - y;
                    let ny = x;
                    let s = (y * w + x) * 4;
                    let d = (ny * nw + nx) * 4;
                    out[d..d + 4].copy_from_slice(&src[s..s + 4]);
                }
            }
            (out, nw, nh)
        }
        2 => {
            let mut out = vec![0u8; len];
            for y in 0..h {
                for x in 0..w {
                    let s = (y * w + x) * 4;
                    let d = ((h - 1 - y) * w + (w - 1 - x)) * 4;
                    out[d..d + 4].copy_from_slice(&src[s..s + 4]);
                }
            }
            (out, w, h)
        }
        3 => {
            let mut out = vec![0u8; len];
            let nw = h;
            let nh = w;
            for y in 0..h {
                for x in 0..w {
                    let nx = y;
                    let ny = w - 1 - x;
                    let s = (y * w + x) * 4;
                    let d = (ny * nw + nx) * 4;
                    out[d..d + 4].copy_from_slice(&src[s..s + 4]);
                }
            }
            (out, nw, nh)
        }
        _ => (src.to_vec(), w, h),
    }
}

/// Bilinearly rescales an RGBA8888 `src` (`sw x sh`) to `(dw, dh)`.
///
/// Returns `None` when any dimension is zero, the output size overflows `usize`, or `src` is
/// shorter than `sw * sh * 4` bytes.
pub fn resize_rgba_bilinear(
    src: &[u8],
    sw: usize,
    sh: usize,
    dw: usize,
    dh: usize,
) -> Option<Vec<u8>> {
    if sw == 0 || sh == 0 || dw == 0 || dh == 0 {
        return None;
    }
    let src_len = sw.checked_mul(sh)?.checked_mul(4)?;
    if src.len() < src_len {
        return None;
    }
    let dst_len = dw.checked_mul(dh)?.checked_mul(4)?;
    let mut out = vec![255u8; dst_len];
    let scale_x = sw as f64 / dw as f64;
    let scale_y = sh as f64 / dh as f64;
    let max_sx = (sw - 1) as f64;
    let max_sy = (sh - 1) as f64;

    for oy in 0..dh {
        let syf = ((oy as f64 + 0.5) * scale_y - 0.5).clamp(0.0, max_sy);
        let y0 = syf.floor() as usize;
        let y1 = (y0 + 1).min(sh - 1);
        let fy = (syf - y0 as f64) as f32;
        let r0 = y0 * sw * 4;
        let r1 = y1 * sw * 4;
        let drow = oy * dw * 4;
        for ox in 0..dw {
            let sxf = ((ox as f64 + 0.5) * scale_x - 0.5).clamp(0.0, max_sx);
            let x0 = sxf.floor() as usize;
            let x1 = (x0 + 1).min(sw - 1);
            let fx = (sxf - x0 as f64) as f32;
            let o00 = r0 + x0 * 4;
            let o10 = r0 + x1 * 4;
            let o01 = r1 + x0 * 4;
            let o11 = r1 + x1 * 4;
            let d = drow + ox * 4;
            for c in 0..3 {
                let top = src[o00 + c] as f32 + (src[o10 + c] as f32 - src[o00 + c] as f32) * fx;
                let bot = src[o01 + c] as f32 + (src[o11 + c] as f32 - src[o01 + c] as f32) * fx;
                out[d + c] = (top + (bot - top) * fy + 0.5).clamp(0.0, 255.0) as u8;
            }
            out[d + 3] = 255;
        }
    }
    Some(out)
}

/// Nearest-neighbor rescales a single-channel `src` mask (`sw x sh`) to `(dw, dh)`.
///
/// Returns `None` under the same conditions as [`resize_rgba_bilinear`].
pub fn resize_mask_nearest(
    src: &[u8],
    sw: usize,
    sh: usize,
    dw: usize,
    dh: usize,
) -> Option<Vec<u8>> {
    if sw == 0 || sh == 0 || dw == 0 || dh == 0 {
        return None;
    }
    let src_len = sw.checked_mul(sh)?;
    if src.len() < src_len {
        return None;
    }
    let dst_len = dw.checked_mul(dh)?;
    let mut out = vec![0u8; dst_len];
    for oy in 0..dh {
        let sy = (((oy as f64 + 0.5) * sh as f64 / dh as f64) as usize).min(sh - 1);
        let srow = sy * sw;
        let drow = oy * dw;
        for ox in 0..dw {
            let sx = (((ox as f64 + 0.5) * sw as f64 / dw as f64) as usize).min(sw - 1);
            out[drow + ox] = src[srow + sx];
        }
    }
    Some(out)
}

/// Nearest-neighbor rotates a single-channel `src` mask by `deg` degrees (`0 / 90 / 180 / 270`).
///
/// Returns `(Vec::new(), 0, 0)` for zero dimensions or a truncated `src`.
pub fn rotate_mask_90(src: &[u8], w: usize, h: usize, deg: i32) -> (Vec<u8>, usize, usize) {
    let Some(len) = w.checked_mul(h) else {
        return (Vec::new(), 0, 0);
    };
    if w == 0 || h == 0 || src.len() < len {
        return (Vec::new(), 0, 0);
    }
    let src = &src[..len];
    match deg.rem_euclid(360) / 90 {
        1 => {
            let (nw, nh) = (h, w);
            let mut out = vec![0u8; len];
            for y in 0..h {
                for x in 0..w {
                    out[x * nw + (h - 1 - y)] = src[y * w + x];
                }
            }
            (out, nw, nh)
        }
        2 => {
            let mut out = vec![0u8; len];
            for y in 0..h {
                for x in 0..w {
                    out[(h - 1 - y) * w + (w - 1 - x)] = src[y * w + x];
                }
            }
            (out, w, h)
        }
        3 => {
            let (nw, nh) = (h, w);
            let mut out = vec![0u8; len];
            for y in 0..h {
                for x in 0..w {
                    out[(w - 1 - x) * nw + y] = src[y * w + x];
                }
            }
            (out, nw, nh)
        }
        _ => (src.to_vec(), w, h),
    }
}

#[inline]
fn sample_mask_bilinear_threshold(mask: &[u8], sw: usize, sh: usize, sx: f32, sy: f32) -> u8 {
    let x0 = ((sx - 0.75).floor().max(0.0) as usize).min(sw - 1);
    let x1 = ((sx + 0.75).ceil().max(0.0) as usize).min(sw - 1);
    let y0 = ((sy - 0.75).floor().max(0.0) as usize).min(sh - 1);
    let y1 = ((sy + 0.75).ceil().max(0.0) as usize).min(sh - 1);
    for yy in y0..=y1 {
        let row = yy * sw;
        for xx in x0..=x1 {
            if mask[row + xx] >= 128 {
                return 255;
            }
        }
    }
    0
}

/// Samples a single-channel mask (`sw x sh`) through a [`PreparedWarp`] and optional geometric
/// [`DewarpGrid`] using bilinear thresholding so warped/downscaled mask edges cover resampling fringes.
pub(crate) fn warp_mask_with_optional_dewarp(
    mask: &[u8],
    sw: usize,
    sh: usize,
    warp: &PreparedWarp,
    dewarp_grid: Option<&DewarpGrid>,
) -> Vec<u8> {
    let Some(src_len) = sw.checked_mul(sh) else {
        return Vec::new();
    };
    let dst_w = warp.dst_w;
    let dst_h = warp.dst_h;
    if sw == 0 || sh == 0 || dst_w == 0 || dst_h == 0 || mask.len() < src_len {
        return Vec::new();
    }
    if warp.is_identity && dewarp_grid.is_none() && dst_w == sw && dst_h == sh {
        return mask[..src_len].to_vec();
    }
    let Some(dst_len) = dst_w.checked_mul(dst_h) else {
        return Vec::new();
    };
    let mut out = vec![0u8; dst_len];
    let h = &warp.h;
    let max_sx = (sw - 1) as f32;
    let max_sy = (sh - 1) as f32;
    let inv_w = 1.0f32 / (dst_w - 1).max(1) as f32;
    let inv_h = 1.0f32 / (dst_h - 1).max(1) as f32;

    for y in 0..dst_h {
        let yf = y as f32;
        let v = yf * inv_h;
        let grid_row = dewarp_grid.map(|g| g.row_for_v(v));
        let drow = y * dst_w;
        for x in 0..dst_w {
            let xf = x as f32;
            let (wx, wy) = if let Some(ref gr) = grid_row {
                let (dx_norm, dy_norm) = gr.sample_u(xf * inv_w);
                (xf + dx_norm * dst_w as f32, yf + dy_norm * dst_h as f32)
            } else {
                (xf, yf)
            };
            let denom = h[6] * wx + h[7] * wy + 1.0;
            if !denom.is_finite() || denom.abs() < 1e-6 {
                continue;
            }
            let inv_d = 1.0 / denom;
            let sx = ((h[0] * wx + h[1] * wy + h[2]) * inv_d).clamp(0.0, max_sx);
            let sy = ((h[3] * wx + h[4] * wy + h[5]) * inv_d).clamp(0.0, max_sy);
            if sx.is_finite() && sy.is_finite() {
                out[drow + x] = sample_mask_bilinear_threshold(mask, sw, sh, sx, sy);
            }
        }
    }
    out
}

/// Samples a single-channel mask (`sw x sh`) through the same fused warp + rotation + neural
/// dewarp grid transform used by [`warp_rotate_and_dewarp_fused`].
#[allow(clippy::too_many_arguments)]
pub(crate) fn warp_mask_rotate_and_dewarp_fused(
    mask: &[u8],
    sw: usize,
    sh: usize,
    quad: ScannerQuad,
    rotation_deg: i32,
    max_long_edge: usize,
    grid: &NeuralDewarpGrid,
    strength: f32,
    dewarp_applied: bool,
) -> Vec<u8> {
    let Some(src_len) = sw.checked_mul(sh) else {
        return Vec::new();
    };
    if sw == 0 || sh == 0 || mask.len() < src_len {
        return Vec::new();
    }
    let rot = rotation_deg.rem_euclid(360);
    let Some(prep) = prepare_warp(sw, sh, quad, max_long_edge, rot) else {
        let mut out = if sw.max(sh) > max_long_edge && max_long_edge > 0 {
            let scale = max_long_edge as f64 / sw.max(sh) as f64;
            let nw = (sw as f64 * scale).round().max(1.0) as usize;
            let nh = (sh as f64 * scale).round().max(1.0) as usize;
            resize_mask_nearest(mask, sw, sh, nw, nh).unwrap_or_else(|| mask[..src_len].to_vec())
        } else {
            mask[..src_len].to_vec()
        };
        if rot != 0 {
            let (mw, mh) = if sw.max(sh) > max_long_edge && max_long_edge > 0 {
                let scale = max_long_edge as f64 / sw.max(sh) as f64;
                (
                    (sw as f64 * scale).round().max(1.0) as usize,
                    (sh as f64 * scale).round().max(1.0) as usize,
                )
            } else {
                (sw, sh)
            };
            out = rotate_mask_90(&out, mw, mh, rot).0;
        }
        return out;
    };

    if !dewarp_applied {
        return warp_mask_with_optional_dewarp(mask, sw, sh, &prep, None);
    }

    let rot_w = prep.dst_w;
    let rot_h = prep.dst_h;
    let grid_w = grid.grid_w as usize;
    let grid_h = grid.grid_h as usize;
    if rot_w == 0 || rot_h == 0 || grid_w < 2 || grid_h < 2 {
        return warp_mask_with_optional_dewarp(mask, sw, sh, &prep, None);
    }
    let Some(dst_len) = rot_w.checked_mul(rot_h) else {
        return Vec::new();
    };
    let s = strength.clamp(0.0, 1.0);
    let h_mat = prep.h;
    let max_sx = (sw - 1) as f32;
    let max_sy = (sh - 1) as f32;
    let inv_w = 1.0f32 / (rot_w - 1).max(1) as f32;
    let inv_h = 1.0f32 / (rot_h - 1).max(1) as f32;
    let max_gx = (grid_w - 1) as f32;
    let step_gx = inv_w * max_gx;
    let rot_wf = (rot_w - 1) as f32;
    let rot_hf = (rot_h - 1) as f32;
    let half_rot_wf = 0.5 * rot_wf;
    let half_rot_hf = 0.5 * rot_hf;
    let grid_xy = grid.coords.as_slice();

    let mut out = vec![0u8; dst_len];
    let mut row_sampler = dewarp::NeuralGridRowSamplerF32::new(grid_w, grid_h, s);
    for y in 0..rot_h {
        let v = y as f32 * inv_h;
        row_sampler.prepare_row(grid_xy, v);
        let drow = y * rot_w;
        for x in 0..rot_w {
            let xf = x as f32;
            let (rx, ry) = row_sampler.sample_col(
                xf * step_gx,
                xf * inv_w,
                half_rot_wf,
                half_rot_hf,
                rot_wf,
                rot_hf,
            );
            let denom = h_mat[6] * rx + h_mat[7] * ry + 1.0;
            if !denom.is_finite() || denom.abs() < 1e-6 {
                continue;
            }
            let inv_d = 1.0 / denom;
            let sx = ((h_mat[0] * rx + h_mat[1] * ry + h_mat[2]) * inv_d).clamp(0.0, max_sx);
            let sy = ((h_mat[3] * rx + h_mat[4] * ry + h_mat[5]) * inv_d).clamp(0.0, max_sy);
            if sx.is_finite() && sy.is_finite() {
                out[drow + x] = sample_mask_bilinear_threshold(mask, sw, sh, sx, sy);
            }
        }
    }
    out
}

const CATMULL_ROM_LUT_LEN: usize = 256;
/// Fixed-point shift for Catmull-Rom LUT weights (Q11, scale = 2048).
/// Overflow proof for 2D `i32` accumulation with `[0, 255]` pixels:
/// - `max |wx_sum_pos| <= 1.125 * 2048 = 2304`, `max |wx_sum_neg| <= 0.125 * 2048 = 256`
/// - Horizontal row sum `row_val in [-65_280, 587_520]`
/// - Vertical sum `acc in [-300_810_240, 1_504_051_200]`
/// - With rounding `+(1 << 21)`, max is `1_506_148_352 < i32::MAX (2_147_483_647)`.
const CATMULL_ROM_SHIFT: u32 = 11;
const CATMULL_ROM_SCALE: i64 = 1i64 << CATMULL_ROM_SHIFT;
const CATMULL_ROM_TOTAL_SHIFT: u32 = CATMULL_ROM_SHIFT * 2;
const CATMULL_ROM_ROUND: i32 = 1i32 << (CATMULL_ROM_TOTAL_SHIFT - 1);

const fn round_div_i64(num: i64, den: i64) -> i64 {
    if num >= 0 {
        (num + den / 2) / den
    } else {
        (num - den / 2) / den
    }
}

const fn build_catmull_rom_lut() -> [[i16; 4]; CATMULL_ROM_LUT_LEN] {
    let mut lut = [[0i16; 4]; CATMULL_ROM_LUT_LEN];
    let n: i64 = (CATMULL_ROM_LUT_LEN - 1) as i64; // 255
    let n2 = n * n;
    let n3 = n2 * n;
    let den = 2 * n3;
    let mut idx = 0usize;
    while idx < CATMULL_ROM_LUT_LEN {
        let k = idx as i64;
        let k2 = k * k;
        let k3 = k2 * k;
        let num0 = (-k3 + 2 * n * k2 - n2 * k) * CATMULL_ROM_SCALE;
        let num2 = (-3 * k3 + 4 * n * k2 + n2 * k) * CATMULL_ROM_SCALE;
        let num3 = (k3 - n * k2) * CATMULL_ROM_SCALE;
        let w0 = round_div_i64(num0, den) as i16;
        let w2 = round_div_i64(num2, den) as i16;
        let w3 = round_div_i64(num3, den) as i16;
        // Adjust w1 so weights sum to exact CATMULL_ROM_SCALE (bit-exact on constant patches).
        let w1 = (CATMULL_ROM_SCALE as i16) - w0 - w2 - w3;
        lut[idx] = [w0, w1, w2, w3];
        idx += 1;
    }
    lut
}

static CATMULL_ROM_LUT: [[i16; 4]; CATMULL_ROM_LUT_LEN] = build_catmull_rom_lut();

#[cfg(test)]
#[inline(always)]
fn catmull_rom_weights_f32(t: f32) -> [f32; 4] {
    let t2 = t * t;
    let t3 = t2 * t;
    [
        -0.5 * t3 + t2 - 0.5 * t,
        1.5 * t3 - 2.5 * t2 + 1.0,
        -1.5 * t3 + 2.0 * t2 + 0.5 * t,
        0.5 * t3 - 0.5 * t2,
    ]
}

/// Pre-validated RGBA8888 source view hoisting buffer-length and dimension checks outside
/// per-pixel bicubic sampling loops.
#[derive(Clone, Copy)]
pub(crate) struct BicubicSrc<'a> {
    src: &'a [u8],
    w: usize,
    h: usize,
    row_stride: usize,
    max_x: isize,
    max_y: isize,
    pub(crate) max_xf: f32,
    pub(crate) max_yf: f32,
}

impl<'a> BicubicSrc<'a> {
    #[inline]
    pub(crate) fn new(src: &'a [u8], w: usize, h: usize) -> Option<Self> {
        if w == 0 || h == 0 {
            return None;
        }
        let row_stride = w.checked_mul(4)?;
        let needed = h.checked_mul(row_stride)?;
        if src.len() < needed {
            return None;
        }
        Some(Self {
            src: &src[..needed],
            w,
            h,
            row_stride,
            max_x: (w - 1) as isize,
            max_y: (h - 1) as isize,
            max_xf: (w - 1) as f32,
            max_yf: (h - 1) as f32,
        })
    }

    #[inline(always)]
    fn from_validated(src: &'a [u8], w: usize, h: usize) -> Self {
        let row_stride = w * 4;
        let needed = h * row_stride;
        Self {
            src: &src[..needed],
            w,
            h,
            row_stride,
            max_x: (w - 1) as isize,
            max_y: (h - 1) as isize,
            max_xf: (w - 1) as f32,
            max_yf: (h - 1) as f32,
        }
    }

    /// Samples at coordinates already guaranteed finite and within `[0, max_xf] x [0, max_yf]`.
    /// Uses the precomputed 256-entry Q11 `i16` Catmull-Rom weight LUT and 3-channel RGB `i32`
    /// multiply-accumulate math (skipping the unused alpha channel).
    #[inline(always)]
    pub(crate) fn sample_clamped(&self, x: f32, y: f32) -> [u8; 3] {
        let x0 = (x as usize).min(self.w - 1);
        let y0 = (y as usize).min(self.h - 1);
        let fx = x - x0 as f32;
        let fy = y - y0 as f32;

        let ix = ((fx * 255.0 + 0.5) as usize).min(CATMULL_ROM_LUT_LEN - 1);
        let iy = ((fy * 255.0 + 0.5) as usize).min(CATMULL_ROM_LUT_LEN - 1);
        let wx = CATMULL_ROM_LUT[ix];
        let wy = CATMULL_ROM_LUT[iy];
        let wx0 = wx[0] as i32;
        let wx1 = wx[1] as i32;
        let wx2 = wx[2] as i32;
        let wx3 = wx[3] as i32;

        let mut acc_r = 0i32;
        let mut acc_g = 0i32;
        let mut acc_b = 0i32;

        if x0 >= 1 && x0 + 2 < self.w && y0 >= 1 && y0 + 2 < self.h {
            let base_x = (x0 - 1) * 4;
            let row_stride = self.row_stride;
            let row0 = (y0 - 1) * row_stride + base_x;
            let row1 = row0 + row_stride;
            let row2 = row1 + row_stride;
            let row3 = row2 + row_stride;
            // Index the bottom row first so LLVM can hoist a single bounds check for all 4 rows.
            let r3 = &self.src[row3..row3 + 16];
            let r0 = &self.src[row0..row0 + 16];
            let r1 = &self.src[row1..row1 + 16];
            let r2 = &self.src[row2..row2 + 16];
            let rows = [r0, r1, r2, r3];

            for (s, &wj16) in rows.iter().zip(wy.iter()) {
                let wj = wj16 as i32;
                let row_r =
                    s[0] as i32 * wx0 + s[4] as i32 * wx1 + s[8] as i32 * wx2 + s[12] as i32 * wx3;
                let row_g =
                    s[1] as i32 * wx0 + s[5] as i32 * wx1 + s[9] as i32 * wx2 + s[13] as i32 * wx3;
                let row_b =
                    s[2] as i32 * wx0 + s[6] as i32 * wx1 + s[10] as i32 * wx2 + s[14] as i32 * wx3;
                acc_r += row_r * wj;
                acc_g += row_g * wj;
                acc_b += row_b * wj;
            }
        } else {
            let x0i = x0 as isize;
            let y0i = y0 as isize;
            let wx_i32 = [wx0, wx1, wx2, wx3];
            for j in 0..4isize {
                let sy = (y0i + j - 1).clamp(0, self.max_y) as usize;
                let row = sy * self.row_stride;
                let wj = wy[j as usize] as i32;
                let mut row_r = 0i32;
                let mut row_g = 0i32;
                let mut row_b = 0i32;
                for i in 0..4isize {
                    let sx = (x0i + i - 1).clamp(0, self.max_x) as usize;
                    let wxi = wx_i32[i as usize];
                    let off = row + sx * 4;
                    let p = &self.src[off..off + 3];
                    row_r += p[0] as i32 * wxi;
                    row_g += p[1] as i32 * wxi;
                    row_b += p[2] as i32 * wxi;
                }
                acc_r += row_r * wj;
                acc_g += row_g * wj;
                acc_b += row_b * wj;
            }
        }

        [
            ((acc_r + CATMULL_ROM_ROUND) >> CATMULL_ROM_TOTAL_SHIFT).clamp(0, 255) as u8,
            ((acc_g + CATMULL_ROM_ROUND) >> CATMULL_ROM_TOTAL_SHIFT).clamp(0, 255) as u8,
            ((acc_b + CATMULL_ROM_ROUND) >> CATMULL_ROM_TOTAL_SHIFT).clamp(0, 255) as u8,
        ]
    }

    #[inline(always)]
    pub(crate) fn sample(&self, x: f32, y: f32) -> [u8; 3] {
        // Clamp sampling coordinates into `[0, w-1] x [0, h-1]`; non-finite (NaN/Inf) coordinates
        // fall back to the top-left pixel instead of producing an invalid truncation.
        let cx = if x.is_finite() {
            x.clamp(0.0, self.max_xf)
        } else {
            0.0
        };
        let cy = if y.is_finite() {
            y.clamp(0.0, self.max_yf)
        } else {
            0.0
        };
        self.sample_clamped(cx, cy)
    }
}

#[inline]
pub fn sample_bicubic_rgba_f32(src: &[u8], w: usize, h: usize, x: f32, y: f32) -> [u8; 3] {
    let Some(view) = BicubicSrc::new(src, w, h) else {
        return [0, 0, 0];
    };
    view.sample(x, y)
}

/// Solves 8x8 linear system for planar projective homography mapping `from` -> `to`.
fn solve_homography(from: [(f64, f64); 4], to: [(f64, f64); 4]) -> Option<[f64; 8]> {
    let mut a = [[0.0f64; 9]; 8];
    for i in 0..4 {
        let (x, y) = from[i];
        let (u, v) = to[i];
        let r0 = i * 2;
        a[r0] = [x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u];
        let r1 = r0 + 1;
        a[r1] = [0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v];
    }

    // Gaussian elimination with partial pivoting
    for col in 0..8 {
        let mut pivot = col;
        let mut max_val = a[col][col].abs();
        for (row, a_row) in a.iter().enumerate().skip(col + 1) {
            let v = a_row[col].abs();
            if v > max_val {
                max_val = v;
                pivot = row;
            }
        }
        if max_val < 1e-12 {
            return None;
        }
        a.swap(col, pivot);
        let div = a[col][col];
        for v in &mut a[col][col..9] {
            *v /= div;
        }
        for row in 0..8 {
            if row == col {
                continue;
            }
            let factor = a[row][col];
            for k in col..9 {
                a[row][k] -= factor * a[col][k];
            }
        }
    }

    let mut out = [0.0f64; 8];
    for i in 0..8 {
        out[i] = a[i][8];
    }
    Some(out)
}

/// Estimates the true `height / width` aspect ratio of a planar rectangle from its 4 projected
/// image corners `[TL, TR, BR, BL]` using Zhang & He's closed-form projective rectangle formula.
///
/// Assumes a pinhole camera with principal point at `(sw / 2, sh / 2)`. When both pairs of
/// opposite edges exhibit strong perspective convergence, the focal length `f` is solved directly
/// from 3D edge orthogonality; otherwise a default focal length `min(sw, sh)` is used. Returns
/// `None` for degenerate quads or near-frontal views with nearly parallel opposite edges so the
/// caller falls back to 2D Euclidean edge lengths.
fn estimate_projective_aspect_ratio(src_pts: [(f64, f64); 4], sw: usize, sh: usize) -> Option<f64> {
    let cx = sw as f64 * 0.5;
    let cy = sh as f64 * 0.5;

    // Shift corners to principal-point-centered image coordinates
    let p0 = (src_pts[0].0 - cx, src_pts[0].1 - cy); // TL
    let p1 = (src_pts[1].0 - cx, src_pts[1].1 - cy); // TR
    let p2 = (src_pts[2].0 - cx, src_pts[2].1 - cy); // BR
    let p3 = (src_pts[3].0 - cx, src_pts[3].1 - cy); // BL

    // Scalar triple product det([a, b, c]) for homogeneous points (x, y, 1)
    let det3 = |a: (f64, f64), b: (f64, f64), c: (f64, f64)| -> f64 {
        (b.0 - a.0) * (c.1 - a.1) - (b.1 - a.1) * (c.0 - a.0)
    };

    let denom = det3(p1, p2, p3);
    if denom.abs() < 1e-9 {
        return None;
    }

    // Relative depths lambda_1 = Z_TR / Z_TL and lambda_3 = Z_BL / Z_TL from
    // the 3D parallelogram constraint P_TL + P_BR = P_TR + P_BL.
    let lambda_1 = det3(p0, p2, p3) / denom;
    let lambda_3 = det3(p0, p1, p2) / denom;
    if !lambda_1.is_finite() || !lambda_3.is_finite() || lambda_1 <= 1e-6 || lambda_3 <= 1e-6 {
        return None;
    }

    let dl1 = lambda_1 - 1.0;
    let dl3 = lambda_3 - 1.0;

    // Near-frontal view: both pairs of opposite edges are nearly parallel -> use 2D edge ratio.
    if dl1.abs() < 1e-3 && dl3.abs() < 1e-3 {
        return None;
    }

    let ux = lambda_1 * p1.0 - p0.0;
    let uy = lambda_1 * p1.1 - p0.1;
    let vx = lambda_3 * p3.0 - p0.0;
    let vy = lambda_3 * p3.1 - p0.1;

    let min_dim = sw.min(sh).max(1) as f64;
    let max_dim = sw.max(sh).max(1) as f64;
    let default_f_sq = min_dim * min_dim;

    // Solve focal length from 3D edge orthogonality (u . v = 0) when both pairs converge strongly.
    let f_sq = if dl1.abs() >= 0.02 && dl3.abs() >= 0.02 {
        let solved = -(ux * vx + uy * vy) / (dl1 * dl3);
        let min_f_sq = (0.35 * min_dim).powi(2);
        let max_f_sq = (3.0 * max_dim).powi(2);
        if solved.is_finite() && solved >= min_f_sq && solved <= max_f_sq {
            solved
        } else {
            default_f_sq
        }
    } else {
        default_f_sq
    };

    let w_sq = ux * ux + uy * uy + dl1 * dl1 * f_sq;
    let h_sq = vx * vx + vy * vy + dl3 * dl3 * f_sq;
    if w_sq <= 1e-9 || h_sq <= 1e-9 || !w_sq.is_finite() || !h_sq.is_finite() {
        return None;
    }

    let ratio = (h_sq / w_sq).sqrt();
    if ratio.is_finite() && ratio > 0.0 {
        Some(ratio)
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn reference_polyphase_downsample(
        src: &[u8],
        sw: usize,
        sh: usize,
        nw: usize,
        nh: usize,
    ) -> Vec<u8> {
        let mut dst = vec![255u8; nw * nh * 4];
        let stride = sw * 4;
        let odd_x = !sw.is_multiple_of(2);
        let odd_y = !sh.is_multiple_of(2);
        let sum_x: u64 = if odd_x { sw as u64 } else { 2 };
        let sum_y: u64 = if odd_y { sh as u64 } else { 2 };
        let total = sum_x * sum_y;
        let half = total / 2;

        for oy in 0..nh {
            let sy0 = oy * 2;
            let (y_taps, y_weights): (usize, [u64; 3]) = if odd_y {
                (3, [(nh - oy) as u64, nh as u64, (oy + 1) as u64])
            } else {
                (2, [1, 1, 0])
            };
            let drow = oy * nw * 4;
            for ox in 0..nw {
                let sx0 = ox * 2;
                let (x_taps, x_weights): (usize, [u64; 3]) = if odd_x {
                    (3, [(nw - ox) as u64, nw as u64, (ox + 1) as u64])
                } else {
                    (2, [1, 1, 0])
                };
                let mut acc_r = 0u64;
                let mut acc_g = 0u64;
                let mut acc_b = 0u64;
                for (ky, &wy) in y_weights[..y_taps].iter().enumerate() {
                    let row = (sy0 + ky) * stride;
                    let mut row_r = 0u64;
                    let mut row_g = 0u64;
                    let mut row_b = 0u64;
                    for (kx, &wx) in x_weights[..x_taps].iter().enumerate() {
                        let off = row + (sx0 + kx) * 4;
                        row_r += src[off] as u64 * wx;
                        row_g += src[off + 1] as u64 * wx;
                        row_b += src[off + 2] as u64 * wx;
                    }
                    acc_r += row_r * wy;
                    acc_g += row_g * wy;
                    acc_b += row_b * wy;
                }
                let d = drow + ox * 4;
                dst[d] = ((acc_r + half) / total) as u8;
                dst[d + 1] = ((acc_g + half) / total) as u8;
                dst[d + 2] = ((acc_b + half) / total) as u8;
            }
        }
        dst
    }

    #[test]
    fn separable_odd_dimension_downsample_matches_polyphase_reference_within_one_lsb() {
        for &(sw, sh) in &[(65, 49), (65, 48), (64, 49), (64, 48), (131, 97)] {
            let mut src = vec![255u8; sw * sh * 4];
            for y in 0..sh {
                for x in 0..sw {
                    let off = (y * sw + x) * 4;
                    src[off] = ((x * 7 + y * 13) % 256) as u8;
                    src[off + 1] = (((x * 29) ^ (y * 17)) % 256) as u8;
                    src[off + 2] = if (x + y) % 2 == 0 { 240 } else { 20 };
                }
            }
            let nw = sw / 2;
            let nh = sh / 2;
            let fast = downsample_box_2x_rgba(&src, sw, sh, nw, nh);
            let ref_out = reference_polyphase_downsample(&src, sw, sh, nw, nh);
            let max_diff = fast
                .iter()
                .zip(ref_out.iter())
                .map(|(&a, &b)| a.abs_diff(b))
                .max()
                .unwrap_or(0);
            assert!(
                max_diff <= 1,
                "downsample mismatch for {sw}x{sh}: max_diff={max_diff}"
            );
        }
    }

    #[test]
    fn bicubic_lut_matches_exact_catmull_rom_within_one_lsb() {
        let w = 32usize;
        let h = 32usize;
        let mut src = vec![255u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                src[off] = if (x ^ y) & 1 == 0 { 255 } else { 0 };
                src[off + 1] = ((x * 9 + y * 5) % 256) as u8;
                src[off + 2] = ((x * x + y * 11) % 256) as u8;
            }
        }
        let exact_weights = |t: f32| -> [f32; 4] {
            let t2 = t * t;
            let t3 = t2 * t;
            [
                -0.5 * t3 + t2 - 0.5 * t,
                1.5 * t3 - 2.5 * t2 + 1.0,
                -1.5 * t3 + 2.0 * t2 + 0.5 * t,
                0.5 * t3 - 0.5 * t2,
            ]
        };

        let mut max_diff = 0u8;
        for iy in 0..40 {
            let y = 2.0 + iy as f32 * 0.673;
            for ix in 0..40 {
                let x = 2.0 + ix as f32 * 0.619;
                let got = sample_bicubic_rgba_f32(&src, w, h, x, y);
                let x0 = x.floor() as isize;
                let y0 = y.floor() as isize;
                let wx = exact_weights(x - x0 as f32);
                let wy = exact_weights(y - y0 as f32);
                let mut acc = [0.0f32; 3];
                for j in 0..4isize {
                    let sy = (y0 + j - 1).clamp(0, (h - 1) as isize) as usize;
                    for i in 0..4isize {
                        let sx = (x0 + i - 1).clamp(0, (w - 1) as isize) as usize;
                        let off = (sy * w + sx) * 4;
                        let weight = wx[i as usize] * wy[j as usize];
                        for c in 0..3 {
                            acc[c] += src[off + c] as f32 * weight;
                        }
                    }
                }
                for c in 0..3 {
                    let expected = (acc[c] + 0.5).clamp(0.0, 255.0) as u8;
                    max_diff = max_diff.max(got[c].abs_diff(expected));
                }
            }
        }
        assert!(
            max_diff <= 1,
            "bicubic LUT diverged from exact Catmull-Rom by {max_diff} LSB"
        );
    }

    #[test]
    fn uniform_mip_fast_path_detects_uniform_downscale_and_rejects_strong_perspective() {
        // Uniform 2x downscale: scale = 2.0 everywhere -> uniform level 1
        let h_uniform = [2.0f32, 0.0, 0.0, 0.0, 2.0, 0.0, 0.0, 0.0];
        let (min_s, max_s) = estimate_homography_scale_range_f32(&h_uniform, 100, 100);
        let src = vec![200u8; 200 * 200 * 4];
        let mip = MipPyramid::build_if_needed(&src, 200, 200, max_s);
        assert_eq!(mip.uniform_level(min_s, max_s), Some(1));

        // Strong perspective spanning scale < 1.2 to scale > 3.5 -> mixed mip levels (None)
        let h_persp = [1.0f32, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, -0.005];
        let (min_p, max_p) = estimate_homography_scale_range_f32(&h_persp, 100, 100);
        let mip_p = MipPyramid::build_if_needed(&src, 200, 200, max_p);
        assert_eq!(mip_p.uniform_level(min_p, max_p), None);
    }

    fn project_tilted_rect(
        (phys_w, phys_h): (f64, f64),
        (pitch_deg, yaw_deg): (f64, f64),
        (sw, sh): (usize, usize),
        focal: f64,
        z_dist: f64,
    ) -> [(f64, f64); 4] {
        let cx = sw as f64 * 0.5;
        let cy = sh as f64 * 0.5;
        let pitch = pitch_deg.to_radians();
        let yaw = yaw_deg.to_radians();
        let (sp, cp) = pitch.sin_cos();
        let (sy, cyw) = yaw.sin_cos();

        let hw = phys_w * 0.5;
        let hh = phys_h * 0.5;
        let corners = [(-hw, -hh), (hw, -hh), (hw, hh), (-hw, hh)];
        corners.map(|(x0, y0)| {
            // Pitch around X, then yaw around Y
            let y1 = y0 * cp;
            let z1 = y0 * sp;
            let x2 = x0 * cyw + z1 * sy;
            let y2 = y1;
            let z2 = -x0 * sy + z1 * cyw + z_dist;
            (cx + focal * x2 / z2, cy + focal * y2 / z2)
        })
    }

    #[test]
    fn compute_target_dimensions_preserves_long_and_sideways_receipt_ratios() {
        let sw = 1800usize;
        let sh = 2400usize;
        let focal = 1800.0;

        // 3.5:1 tilted vertical receipt (e.g. 80mm x 280mm)
        let pts_35 = project_tilted_rect((80.0, 280.0), (28.0, 6.0), (sw, sh), focal, 520.0);
        let (w35, h35) = compute_target_dimensions(pts_35, sw, sh, false, 2400);
        let r35 = h35 as f64 / w35 as f64;
        assert!(
            (r35 - 3.5).abs() < 0.25,
            "3.5:1 tilted receipt should preserve ~3.5 ratio, got {w35}x{h35} (ratio={r35:.2})"
        );

        // 5.0:1 tilted vertical receipt (e.g. 80mm x 400mm)
        let pts_50 = project_tilted_rect((80.0, 400.0), (30.0, 5.0), (sw, sh), focal, 680.0);
        let (w50, h50) = compute_target_dimensions(pts_50, sw, sh, false, 2400);
        let r50 = h50 as f64 / w50 as f64;
        assert!(
            (r50 - 5.0).abs() < 0.35,
            "5.0:1 tilted receipt should preserve ~5.0 ratio, got {w50}x{h50} (ratio={r50:.2})"
        );

        // 1:5 sideways horizontal receipt (e.g. 400mm x 80mm)
        let pts_sideways = project_tilted_rect((400.0, 80.0), (8.0, 28.0), (sh, sw), focal, 680.0);
        let (ws, hs) = compute_target_dimensions(pts_sideways, sh, sw, false, 2400);
        let rs = ws as f64 / hs as f64;
        assert!(
            (rs - 5.0).abs() < 0.35,
            "1:5 sideways receipt should preserve ~5.0 W/H ratio, got {ws}x{hs} (W/H={rs:.2})"
        );

        // Standard tilted A4 page (210mm x 297mm -> H/W = 1.414)
        let pts_a4 = project_tilted_rect((210.0, 297.0), (25.0, 10.0), (sw, sh), focal, 620.0);
        let (wa4, ha4) = compute_target_dimensions(pts_a4, sw, sh, false, 2400);
        let ra4 = ha4 as f64 / wa4 as f64;
        assert!(
            (ra4 - 1.414).abs() < 0.15,
            "Tilted A4 page should preserve ~1.414 ratio, got {wa4}x{ha4} (ratio={ra4:.2})"
        );
    }

    #[test]
    fn compute_target_dimensions_guards_degenerate_and_jittered_quads() {
        let sw = 1200usize;
        let sh = 1600usize;

        // Extreme narrow/tall degenerate quad: bounded by max_long_edge and 64 px floor
        let extreme_tall = [
            (590.0, 40.0),
            (610.0, 40.0),
            (630.0, 1560.0),
            (570.0, 1560.0),
        ];
        let (wt, ht) = compute_target_dimensions(extreme_tall, sw, sh, false, 1600);
        assert!(ht <= 1600, "long edge must not exceed max_long_edge: {ht}");
        assert!(wt >= 64, "short edge must respect 64 px floor: {wt}");
        assert!(
            (ht as f64 / wt as f64) <= 6.6,
            "aspect ratio should remain bounded near 6.5 ceiling: {wt}x{ht}"
        );

        // Tiny degenerate quad: must respect 64 px floor on both dimensions
        let tiny = [
            (100.0, 100.0),
            (112.0, 100.0),
            (114.0, 118.0),
            (98.0, 118.0),
        ];
        let (w_tiny, h_tiny) = compute_target_dimensions(tiny, sw, sh, false, 1600);
        assert!(
            w_tiny >= 64 && h_tiny >= 64,
            "tiny quad floor violated: {w_tiny}x{h_tiny}"
        );

        // Slightly skewed near-square quad with corner jitter: must stay within 2.5x of 2D ratio
        let jittered = [
            (200.0, 260.0),
            (980.0, 220.0),
            (1020.0, 1280.0),
            (190.0, 1300.0),
        ];
        let (wj, hj) = compute_target_dimensions(jittered, sw, sh, false, 1600);
        let obs_ratio = 1040.0 / 830.0; // ~1.25
        let got_ratio = hj as f64 / wj as f64;
        assert!(
            got_ratio >= obs_ratio * 0.39 && got_ratio <= obs_ratio * 2.55,
            "jittered quad ratio {got_ratio:.2} escaped observed-ratio guard around {obs_ratio:.2}"
        );
    }

    #[test]
    fn bicubic_src_border_and_small_images_match_exact_catmull_rom_within_one_lsb() {
        let exact_sample = |src: &[u8], w: usize, h: usize, x: f32, y: f32| -> [u8; 3] {
            let cx = x.clamp(0.0, (w - 1) as f32);
            let cy = y.clamp(0.0, (h - 1) as f32);
            let x0 = cx.floor() as isize;
            let y0 = cy.floor() as isize;
            let wx = catmull_rom_weights_f32(cx - x0 as f32);
            let wy = catmull_rom_weights_f32(cy - y0 as f32);
            let mut acc = [0.0f32; 3];
            for j in 0..4isize {
                let sy = (y0 + j - 1).clamp(0, (h - 1) as isize) as usize;
                for i in 0..4isize {
                    let sx = (x0 + i - 1).clamp(0, (w - 1) as isize) as usize;
                    let off = (sy * w + sx) * 4;
                    let weight = wx[i as usize] * wy[j as usize];
                    for c in 0..3 {
                        acc[c] += src[off + c] as f32 * weight;
                    }
                }
            }
            [
                (acc[0] + 0.5).clamp(0.0, 255.0) as u8,
                (acc[1] + 0.5).clamp(0.0, 255.0) as u8,
                (acc[2] + 0.5).clamp(0.0, 255.0) as u8,
            ]
        };

        for &(w, h) in &[(1usize, 1usize), (2, 3), (3, 3), (12, 10)] {
            let mut src = vec![255u8; w * h * 4];
            for y in 0..h {
                for x in 0..w {
                    let off = (y * w + x) * 4;
                    src[off] = ((x * 37 + y * 53) % 256) as u8;
                    src[off + 1] = ((x * 19 + y * 29 + 70) % 256) as u8;
                    src[off + 2] = if (x + y) % 2 == 0 { 240 } else { 15 };
                }
            }
            let view = BicubicSrc::new(&src, w, h).expect("valid BicubicSrc");
            let max_x = (w - 1) as f32;
            let max_y = (h - 1) as f32;
            let sample_pts = [
                0.0f32,
                0.25,
                0.75,
                1.0,
                1.5,
                max_x * 0.5,
                max_x - 0.3,
                max_x,
            ];
            for &sy in &sample_pts {
                let cy = sy.clamp(0.0, max_y);
                for &sx in &sample_pts {
                    let cx = sx.clamp(0.0, max_x);
                    let got = view.sample_clamped(cx, cy);
                    let exp = exact_sample(&src, w, h, cx, cy);
                    for c in 0..3 {
                        assert!(
                            got[c].abs_diff(exp[c]) <= 1,
                            "mismatch on {w}x{h} at ({cx},{cy}) ch={c}: got={} exp={}",
                            got[c],
                            exp[c]
                        );
                    }
                }
            }
        }
    }

    #[test]
    fn affine_scanlines_match_projective_and_fill_oob_and_degenerate_white() {
        let sw = 64usize;
        let sh = 64usize;
        let mut src = vec![255u8; sw * sh * 4];
        for y in 0..sh {
            for x in 0..sw {
                let off = (y * sw + x) * 4;
                src[off] = ((x * 3 + y * 5) % 220) as u8;
                src[off + 1] = ((x * 7 + y * 2) % 220) as u8;
                src[off + 2] = ((x * 11 + y * 13) % 220) as u8;
            }
        }
        let view = BicubicSrc::new(&src, sw, sh).unwrap();
        let dst_w = 80usize;
        let dst_h = 80usize;
        let row_stride = dst_w * 4;

        // Affine mapping with translation & mild scale so outer ring falls out of source bounds.
        let h_affine = [0.95f32, 0.02, -4.0, -0.015, 0.95, -5.0, 0.0, 0.0];
        // Tiny non-zero projective term forces the projective scanline branch while staying
        // geometrically indistinguishable from `h_affine`.
        let h_proj = [0.95f32, 0.02, -4.0, -0.015, 0.95, -5.0, 2e-9, 0.0];

        let out_affine = unsafe {
            build_uninit_rgba_vec(dst_h * row_stride, |out| {
                warp_projective_scanlines(
                    out,
                    dst_w,
                    dst_h,
                    row_stride,
                    (view.max_xf, view.max_yf),
                    &h_affine,
                    |sx, sy, _| view.sample_clamped(sx, sy),
                );
            })
        };
        let out_proj = unsafe {
            build_uninit_rgba_vec(dst_h * row_stride, |out| {
                warp_projective_scanlines(
                    out,
                    dst_w,
                    dst_h,
                    row_stride,
                    (view.max_xf, view.max_yf),
                    &h_proj,
                    |sx, sy, _| view.sample_clamped(sx, sy),
                );
            })
        };

        let mut oob_white_count = 0usize;
        for y in 0..dst_h {
            for x in 0..dst_w {
                let off = y * row_stride + x * 4;
                assert_eq!(out_affine[off + 3], 255);
                assert_eq!(out_proj[off + 3], 255);
                if x < 2 || y < 2 {
                    assert_eq!(&out_affine[off..off + 4], &[255, 255, 255, 255]);
                    assert_eq!(&out_proj[off..off + 4], &[255, 255, 255, 255]);
                    oob_white_count += 1;
                } else {
                    for c in 0..3 {
                        assert!(
                            out_affine[off + c].abs_diff(out_proj[off + c]) <= 1,
                            "affine vs projective mismatch at ({x},{y}) ch={c}: {} vs {}",
                            out_affine[off + c],
                            out_proj[off + c]
                        );
                    }
                }
            }
        }
        assert!(oob_white_count > 0);

        // Degenerate denominator at y = 1 (denom = -1.0 * 1.0 + 1.0 = 0.0) must fill white.
        let h_degen = [1.0f32, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, -1.0];
        let out_degen = unsafe {
            build_uninit_rgba_vec(4 * 4 * 4, |out| {
                warp_projective_scanlines(
                    out,
                    4,
                    4,
                    16,
                    (view.max_xf, view.max_yf),
                    &h_degen,
                    |sx, sy, _| view.sample_clamped(sx, sy),
                );
            })
        };
        for x in 0..4 {
            let off = 16 + x * 4;
            assert_eq!(&out_degen[off..off + 4], &[255, 255, 255, 255]);
        }
    }

    #[test]
    fn catmull_rom_lut_sums_exact_and_matches_f32_reference_within_one_lsb() {
        assert_eq!(CATMULL_ROM_LUT[0], [0, CATMULL_ROM_SCALE as i16, 0, 0]);
        assert_eq!(
            CATMULL_ROM_LUT[CATMULL_ROM_LUT_LEN - 1],
            [0, 0, CATMULL_ROM_SCALE as i16, 0]
        );
        for (idx, w) in CATMULL_ROM_LUT.iter().enumerate() {
            let sum: i32 = w.iter().map(|&v| v as i32).sum();
            assert_eq!(
                sum, CATMULL_ROM_SCALE as i32,
                "LUT entry {idx} weights {w:?} do not sum to {CATMULL_ROM_SCALE}"
            );
            // Worst-case 2D accumulation bound stays strictly below i32::MAX.
            let l1: i64 = w.iter().map(|&v| (v as i64).abs()).sum();
            let max_2d = 255i64 * l1 * l1 + CATMULL_ROM_ROUND as i64;
            assert!(
                max_2d < i32::MAX as i64,
                "LUT entry {idx} could overflow i32: {max_2d}"
            );
        }

        // Verify RGB matches reference f32 formula within 1 LSB even with varying alpha bytes.
        let w = 24usize;
        let h = 24usize;
        let mut src = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                src[off] = if (x + y) % 2 == 0 { 255 } else { 0 };
                src[off + 1] = ((x * 11 + y * 13) % 256) as u8;
                src[off + 2] = (((x * 29) ^ (y * 17)) % 256) as u8;
                src[off + 3] = ((x * 7 + y * 3) % 256) as u8; // arbitrary non-opaque alpha
            }
        }
        let view = BicubicSrc::new(&src, w, h).expect("valid BicubicSrc");
        let mut max_diff = 0u8;
        for iy in 0..50 {
            let y = (iy as f32 * 0.453).min(view.max_yf);
            for ix in 0..50 {
                let x = (ix as f32 * 0.461).min(view.max_xf);
                let got = view.sample_clamped(x, y);
                let x0 = x.floor() as isize;
                let y0 = y.floor() as isize;
                let wx = catmull_rom_weights_f32(x - x0 as f32);
                let wy = catmull_rom_weights_f32(y - y0 as f32);
                let mut acc = [0.0f32; 3];
                for j in 0..4isize {
                    let sy = (y0 + j - 1).clamp(0, (h - 1) as isize) as usize;
                    for i in 0..4isize {
                        let sx = (x0 + i - 1).clamp(0, (w - 1) as isize) as usize;
                        let off = (sy * w + sx) * 4;
                        let wt = wx[i as usize] * wy[j as usize];
                        for c in 0..3 {
                            acc[c] += src[off + c] as f32 * wt;
                        }
                    }
                }
                for c in 0..3 {
                    let exp = (acc[c] + 0.5).clamp(0.0, 255.0) as u8;
                    max_diff = max_diff.max(got[c].abs_diff(exp));
                }
            }
        }
        assert!(
            max_diff <= 1,
            "fixed-point Catmull-Rom LUT diverged from f32 reference by {max_diff} LSB"
        );
    }

    #[test]
    fn span_stepped_dewarp_scanlines_match_per_pixel_reference_affine_and_projective() {
        let sw = 96usize;
        let sh = 80usize;
        let mut src = vec![255u8; sw * sh * 4];
        for y in 0..sh {
            for x in 0..sw {
                let off = (y * sw + x) * 4;
                src[off] = ((x * 5 + y * 3) % 240) as u8;
                src[off + 1] = ((x * 2 + y * 7) % 240) as u8;
                src[off + 2] = ((x * 11 + y * 13) % 240) as u8;
            }
        }
        let view = BicubicSrc::new(&src, sw, sh).expect("valid BicubicSrc");

        let dim = GRID_N + 1;
        let mut dx = vec![0.0f32; dim * dim];
        let mut dy = vec![0.0f32; dim * dim];
        for j in 0..dim {
            let v = j as f32 / GRID_N as f32;
            for i in 0..dim {
                let u = i as f32 / GRID_N as f32;
                let arch = 1.0 - (2.0 * u - 1.0).powi(2);
                dx[j * dim + i] = (u - 0.5) * 0.04 * (1.0 - v * 0.3);
                dy[j * dim + i] = 0.05 * arch - 0.02 * (v - 0.5);
            }
        }
        let grid = DewarpGrid { dx, dy };

        let cases: &[(&str, usize, usize, [f32; 8])] = &[
            (
                "affine_with_oob",
                100,
                84,
                [0.94, 0.015, -3.5, -0.012, 0.93, -3.0, 0.0, 0.0],
            ),
            (
                "projective_with_oob",
                100,
                84,
                [0.94, 0.015, -3.5, -0.012, 0.93, -3.0, 4e-4, -3e-4],
            ),
            (
                "narrow_width_1",
                1,
                12,
                [1.0, 0.0, 2.0, 0.0, 1.0, 2.0, 0.0, 0.0],
            ),
            (
                "narrow_width_7",
                7,
                12,
                [1.0, 0.0, 2.0, 0.0, 1.0, 2.0, 0.0, 0.0],
            ),
        ];

        for &(name, dst_w, dst_h, h) in cases {
            let row_stride = dst_w * 4;
            let got = unsafe {
                build_uninit_rgba_vec(dst_h * row_stride, |out| {
                    warp_dewarp_scanlines(
                        out,
                        dst_w,
                        dst_h,
                        row_stride,
                        (view.max_xf, view.max_yf),
                        &h,
                        &grid,
                        |sx, sy, _| view.sample_clamped(sx, sy),
                    );
                })
            };

            let inv_w = 1.0f32 / (dst_w - 1).max(1) as f32;
            let inv_h = 1.0f32 / (dst_h - 1).max(1) as f32;
            let wf = dst_w as f32;
            let hf = dst_h as f32;
            let max_wx = (dst_w - 1) as f32;
            let max_wy = (dst_h - 1) as f32;

            let mut max_diff = 0u8;
            for y in 0..dst_h {
                let grid_row = grid.row_for_v(y as f32 * inv_h);
                let yf = y as f32;
                for x in 0..dst_w {
                    let off = y * row_stride + x * 4;
                    assert_eq!(got[off + 3], 255, "{name}: alpha must be 255");
                    let (dx_n, dy_n) = grid_row.sample_u(x as f32 * inv_w);
                    let wx = (x as f32 + dx_n * wf).clamp(0.0, max_wx);
                    let wy = (yf + dy_n * hf).clamp(0.0, max_wy);
                    let denom = h[6] * wx + h[7] * wy + 1.0;
                    let expected = if denom.abs() < 1e-6 {
                        [255u8, 255, 255]
                    } else {
                        let inv_d = 1.0 / denom;
                        let sx = (h[0] * wx + h[1] * wy + h[2]) * inv_d;
                        let sy = (h[3] * wx + h[4] * wy + h[5]) * inv_d;
                        if is_in_source_bounds(sx, sy, view.max_xf, view.max_yf) {
                            view.sample_clamped(sx, sy)
                        } else {
                            [255u8, 255, 255]
                        }
                    };
                    for c in 0..3 {
                        max_diff = max_diff.max(got[off + c].abs_diff(expected[c]));
                    }
                }
            }
            assert!(
                max_diff <= 1,
                "{name}: span-stepped warp_dewarp_scanlines diverged by {max_diff} LSB"
            );
        }
    }
}
