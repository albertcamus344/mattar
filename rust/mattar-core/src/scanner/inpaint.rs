use crate::scanner::FingerRemovalStats;
use std::cmp::Ordering;
use std::collections::{BinaryHeap, VecDeque};

#[derive(Copy, Clone, PartialEq)]
struct MarchNode {
    dist: f32,
    idx: usize,
}

impl Eq for MarchNode {}

impl Ord for MarchNode {
    fn cmp(&self, other: &Self) -> Ordering {
        other
            .dist
            .total_cmp(&self.dist)
            .then_with(|| self.idx.cmp(&other.idx))
    }
}

impl PartialOrd for MarchNode {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

const INV_D2_STENCIL: [[f32; 7]; 7] = {
    let mut table = [[0.0f32; 7]; 7];
    let mut dy = 0usize;
    while dy < 7 {
        let idy = dy as i32 - 3;
        let mut dx = 0usize;
        while dx < 7 {
            let idx = dx as i32 - 3;
            let d2 = idx * idx + idy * idy;
            let denom = if d2 < 1 { 1 } else { d2 };
            table[dy][dx] = 1.0 / (denom as f32);
            dx += 1;
        }
        dy += 1;
    }
    table
};

/// Runs distance-ordered Eikonal Telea Fast Marching inpainting in-place on a contiguous
/// `roi_w * roi_h * 3` RGB f32 buffer for all pixels where `mask[i]` is `true`.
fn run_telea_fmm_rgb(
    roi_rgb: &mut [f32],
    mask: &[bool],
    roi_w: usize,
    roi_h: usize,
    paper_rgb: [f32; 3],
    ink_luma_floor: f32,
) {
    let roi_n = roi_w * roi_h;
    let mut known = vec![true; roi_n];
    let mut dist_map = vec![0.0f32; roi_n];
    let mut roi_luma = vec![0.0f32; roi_n];
    for i in 0..roi_n {
        if mask[i] {
            known[i] = false;
            dist_map[i] = f32::INFINITY;
        } else {
            let off = i * 3;
            roi_luma[i] =
                0.299 * roi_rgb[off] + 0.587 * roi_rgb[off + 1] + 0.114 * roi_rgb[off + 2];
        }
    }

    let mut heap = BinaryHeap::new();
    let mut in_heap = vec![false; roi_n];
    for ly in 0..roi_h {
        let lrow = ly * roi_w;
        for lx in 0..roi_w {
            let lidx = lrow + lx;
            if !mask[lidx] {
                continue;
            }
            let touches_known = (lx > 0 && known[lidx - 1])
                || (lx + 1 < roi_w && known[lidx + 1])
                || (ly > 0 && known[lidx - roi_w])
                || (ly + 1 < roi_h && known[lidx + roi_w]);
            if touches_known {
                dist_map[lidx] = 1.0;
                in_heap[lidx] = true;
                heap.push(MarchNode {
                    dist: 1.0,
                    idx: lidx,
                });
            }
        }
    }

    while let Some(MarchNode {
        dist: cur_dist,
        idx: lidx,
    }) = heap.pop()
    {
        if known[lidx] {
            continue;
        }
        let lcx = lidx % roi_w;
        let lcy = lidx / roi_w;

        let mut r_sum = 0.0f32;
        let mut g_sum = 0.0f32;
        let mut b_sum = 0.0f32;
        let mut w_sum = 0.0f32;

        let mut fb_r = 0.0f32;
        let mut fb_g = 0.0f32;
        let mut fb_b = 0.0f32;
        let mut fb_w = 0.0f32;

        let ly0 = lcy.saturating_sub(3);
        let ly1 = (lcy + 3).min(roi_h - 1);
        let lx0 = lcx.saturating_sub(3);
        let lx1 = (lcx + 3).min(roi_w - 1);

        for lny in ly0..=ly1 {
            let lnrow = lny * roi_w;
            let sy_idx = (lny + 3) - lcy;
            let inv_d2_row = &INV_D2_STENCIL[sy_idx];
            for lnx in lx0..=lx1 {
                let lnidx = lnrow + lnx;
                if !known[lnidx] {
                    continue;
                }
                let sx_idx = (lnx + 3) - lcx;
                let level_w = 1.0 / (1.0 + (cur_dist - dist_map[lnidx]).abs());
                let base_w = level_w * inv_d2_row[sx_idx];

                let noff = lnidx * 3;
                let nr = roi_rgb[noff];
                let ng = roi_rgb[noff + 1];
                let nb = roi_rgb[noff + 2];
                let nlum = roi_luma[lnidx];

                fb_r += nr * base_w;
                fb_g += ng * base_w;
                fb_b += nb * base_w;
                fb_w += base_w;

                let ink_penalty = if nlum < ink_luma_floor { 0.04 } else { 1.0 };
                let wt = base_w * ink_penalty;
                r_sum += nr * wt;
                g_sum += ng * wt;
                b_sum += nb * wt;
                w_sum += wt;
            }
        }

        let (base_r, base_g, base_b) = if w_sum > 1e-4 {
            (r_sum / w_sum, g_sum / w_sum, b_sum / w_sum)
        } else if fb_w > 1e-4 {
            (fb_r / fb_w, fb_g / fb_w, fb_b / fb_w)
        } else {
            (paper_rgb[0], paper_rgb[1], paper_rgb[2])
        };

        let off = lidx * 3;
        roi_rgb[off] = base_r;
        roi_rgb[off + 1] = base_g;
        roi_rgb[off + 2] = base_b;
        roi_luma[lidx] = 0.299 * base_r + 0.587 * base_g + 0.114 * base_b;
        known[lidx] = true;

        for &(lnx, lny) in &[
            (lcx.wrapping_sub(1), lcy),
            (lcx + 1, lcy),
            (lcx, lcy.wrapping_sub(1)),
            (lcx, lcy + 1),
        ] {
            if lnx < roi_w && lny < roi_h {
                let lnidx = lny * roi_w + lnx;
                if !known[lnidx] {
                    let cand_dist = solve_eikonal_2d(&dist_map, &known, roi_w, roi_h, lnx, lny);
                    if cand_dist < dist_map[lnidx] {
                        dist_map[lnidx] = cand_dist;
                        heap.push(MarchNode {
                            dist: cand_dist,
                            idx: lnidx,
                        });
                        in_heap[lnidx] = true;
                    } else if !in_heap[lnidx] {
                        let fallback_d = cur_dist + 1.0;
                        dist_map[lnidx] = fallback_d;
                        in_heap[lnidx] = true;
                        heap.push(MarchNode {
                            dist: fallback_d,
                            idx: lnidx,
                        });
                    }
                }
            }
        }
    }
}

/// Detects border-connected finger/thumb occlusions using strict paper-relative white-balanced
/// skin segmentation + thumb protrusion geometry (eliminating false positives on warm book paper,
/// wooden desk slivers, tan book covers, banners, and interior portraits), then inpaints them
/// with distance-ordered Eikonal Telea Fast Marching and local paper-grain preservation.
pub fn remove_border_fingers(
    rgba: &mut [u8],
    w: usize,
    h: usize,
    external_mask: Option<&[u8]>,
) -> FingerRemovalStats {
    let Some(n) = w.checked_mul(h) else {
        return FingerRemovalStats::default();
    };
    let Some(rgba_bytes) = n.checked_mul(4) else {
        return FingerRemovalStats::default();
    };
    if w < 32 || h < 32 || rgba.len() < rgba_bytes {
        return FingerRemovalStats::default();
    }

    const ROI_PAD: usize = 4;
    let mw = w.div_ceil(2);
    let mh = h.div_ceil(2);

    if let Some(ext) = external_mask {
        if ext.len() != n {
            return FingerRemovalStats::default();
        }
        // Single-pass 2x2 OR-pooling into a bit-packed half-resolution mask while counting
        // active full-res pixels and tracking the active bounding box. Preserves zero-allocation
        // exit for empty masks and the 50% area safety guard.
        let mut active_count = 0usize;
        let mut half_mask: Option<BitMask> = None;
        let mut ext_bounds: Option<MaskBounds> = None;
        for my in 0..mh {
            let sy0 = my * 2;
            let has_sy1 = sy0 + 1 < h;
            let row0 = sy0 * w;
            let row1 = row0 + w;
            for mx in 0..mw {
                let sx0 = mx * 2;
                let has_sx1 = sx0 + 1 < w;
                let mut block_active = (ext[row0 + sx0] >= 128) as usize;
                if has_sx1 {
                    block_active += (ext[row0 + sx0 + 1] >= 128) as usize;
                }
                if has_sy1 {
                    block_active += (ext[row1 + sx0] >= 128) as usize;
                    if has_sx1 {
                        block_active += (ext[row1 + sx0 + 1] >= 128) as usize;
                    }
                }
                if block_active > 0 {
                    active_count += block_active;
                    if active_count * 2 >= n {
                        return FingerRemovalStats::default();
                    }
                    let mask = half_mask.get_or_insert_with(|| BitMask::new(mw, mh));
                    mask.set(mx, my);
                    MaskBounds::include(&mut ext_bounds, mx, my);
                }
            }
        }
        let Some(mut half_mask) = half_mask else {
            return FingerRemovalStats::default();
        };

        let (paper_r, paper_g, paper_b, paper_y, paper_sigma) = estimate_paper_model(rgba, w, h);
        let ink_luma_floor = (paper_y - 42.0).max(55.0);
        let grain_amp = paper_sigma.clamp(0.4, 3.5);

        // Dilate 3 half-res passes (~6px full-res) to absorb soft finger contact shadows,
        // matching the heuristic branch.
        morph_binary(&mut half_mask, &mut ext_bounds, 3, true);

        return inpaint_half_res_mask(
            InpaintImageMut { rgba, w, h },
            half_mask,
            ext_bounds,
            PaperInpaintStyle {
                roi_pad: ROI_PAD,
                paper_rgb: [paper_r, paper_g, paper_b],
                ink_luma_floor,
                grain_amp,
            },
        );
    }

    let (paper_r, paper_g, paper_b, paper_y, paper_sigma) = estimate_paper_model(rgba, w, h);

    let margin_x = ((mw as f32) * 0.22).round().max(8.0) as usize;
    let margin_y = ((mh as f32) * 0.15).round().max(8.0) as usize;

    // Clamped illuminant normalization: separate chromatic white-balance from gentle
    // exposure normalization so warm tungsten / yellowed paper does not over-boost blue
    // and push b_wb above g_wb on fair (Fitzpatrick I) or cool-dark (Fitzpatrick VI) skin.
    let luma_scale = (232.0 / paper_y.max(110.0)).clamp(0.95, 1.35);
    let wb_r = (paper_y / paper_r.max(85.0)).clamp(0.86, 1.12);
    let wb_g = (paper_y / paper_g.max(85.0)).clamp(0.86, 1.12);
    let wb_b = (paper_y / paper_b.max(85.0)).clamp(0.86, 1.12);
    let scale_r = (wb_r * luma_scale).clamp(0.80, 1.35);
    let scale_g = (wb_g * luma_scale).clamp(0.80, 1.35);
    let scale_b = (wb_b * luma_scale).clamp(0.80, 1.35);

    let paper_sum = (paper_r + paper_g + paper_b).max(1.0);
    let paper_cr = paper_r / paper_sum;
    let paper_cg = paper_g / paper_sum;
    let paper_cb = paper_b / paper_sum;
    const MIN_CHROMA_SEP_SQ: f32 = 0.018 * 0.018;

    let rgba_ref: &[u8] = rgba;
    let scan_rows = |my_start: usize, my_end: usize, hits: &mut Vec<usize>| {
        for my in my_start..my_end {
            let sy = (my * 2).min(h - 1);
            let in_tb = my < margin_y || my + margin_y >= mh;
            let row_off = sy * w;
            let mrow = my * mw;
            for mx in 0..mw {
                if !in_tb && mx >= margin_x && mx + margin_x < mw {
                    continue;
                }
                let sx = (mx * 2).min(w - 1);
                let off = (row_off + sx) * 4;
                let rf = rgba_ref[off] as f32;
                let gf = rgba_ref[off + 1] as f32;
                let bf = rgba_ref[off + 2] as f32;

                // Reject pixels nearly identical to the clean paper tone, and require a
                // meaningful red-shifted chromaticity separation from paper so neutral and
                // warm paper shadows stay excluded while fair Fitzpatrick I skin passes.
                let dr = rf - paper_r;
                let dg = gf - paper_g;
                let db = bf - paper_b;
                if dr * dr + dg * dg + db * db < 14.0 * 14.0 {
                    continue;
                }

                // Division-free chromaticity separation check (algebraically equivalent to
                // comparing `(rf/pix_sum - paper_cr)^2 + ... < MIN_CHROMA_SEP_SQ`).
                let pix_sum = (rf + gf + bf).max(1.0);
                let dcr_s = rf - paper_cr * pix_sum;
                let dcg_s = gf - paper_cg * pix_sum;
                let dcb_s = bf - paper_cb * pix_sum;
                if dcr_s <= 0.0
                    || (dcr_s * dcr_s + dcg_s * dcg_s + dcb_s * dcb_s)
                        < MIN_CHROMA_SEP_SQ * (pix_sum * pix_sum)
                {
                    continue;
                }

                let r_wb = (rf * scale_r).round().clamp(0.0, 255.0) as u8;
                let g_wb = (gf * scale_g).round().clamp(0.0, 255.0) as u8;
                let b_wb = (bf * scale_b).round().clamp(0.0, 255.0) as u8;

                if is_skin_tone_strict(r_wb, g_wb, b_wb) {
                    hits.push(mrow + mx);
                }
            }
        }
    };

    let mut chunk_hits: Vec<Vec<usize>>;
    #[cfg(not(target_arch = "wasm32"))]
    {
        let workers = crate::scanner::scanner_worker_count(mh, 64);
        if workers > 1 {
            let rows_per_chunk = mh.div_ceil(workers);
            chunk_hits = vec![Vec::new(); workers];
            let scan_ref = &scan_rows;
            let tasks: Vec<_> = chunk_hits
                .iter_mut()
                .enumerate()
                .map(|(chunk_idx, hits)| {
                    let my_start = chunk_idx * rows_per_chunk;
                    let my_end = (my_start + rows_per_chunk).min(mh);
                    move || {
                        if my_start < my_end {
                            scan_ref(my_start, my_end, hits);
                        }
                    }
                })
                .collect();
            crate::scanner::run_scanner_tasks(tasks);
        } else {
            chunk_hits = vec![Vec::new()];
            scan_rows(0, mh, &mut chunk_hits[0]);
        }
    }
    #[cfg(target_arch = "wasm32")]
    {
        chunk_hits = vec![Vec::new()];
        scan_rows(0, mh, &mut chunk_hits[0]);
    }

    let total_candidates: usize = chunk_hits.iter().map(Vec::len).sum();
    let total_m = (mw * mh) as f32;
    // Safe floor derived from `plausible_thumb` (`0.0020 * total_m`): if total candidate pixels
    // across the entire border are below half the minimum thumb area, skip morphology and BFS.
    let min_candidates = if total_m * 0.0020 >= 2.0 {
        ((total_m * 0.0010).floor() as usize).max(2)
    } else {
        1
    };
    if total_candidates < min_candidates {
        return FingerRemovalStats::default();
    }

    let mut candidate = BitMask::new(mw, mh);
    let mut candidate_bounds: Option<MaskBounds> = None;
    for hits in &chunk_hits {
        for &idx in hits {
            let mx = idx % mw;
            let my = idx / mw;
            candidate.set(mx, my);
            MaskBounds::include(&mut candidate_bounds, mx, my);
        }
    }
    drop(chunk_hits);

    // Morphological close (dilate 2 -> erode 2) to enclose fingernails inside a finger blob
    morph_binary(&mut candidate, &mut candidate_bounds, 2, true);
    morph_binary(&mut candidate, &mut candidate_bounds, 2, false);

    let Some(cbounds) = candidate_bounds else {
        return FingerRemovalStats::default();
    };

    // Extract connected components strictly seeded from the page perimeter, and validate each
    // component against thumb/finger protrusion geometry, contour tapering, and shading.
    let mut visited = BitMask::new(mw, mh);
    let mut mask = BitMask::new(mw, mh);
    let mut accepted_bounds: Option<MaskBounds> = None;
    let mut queue = VecDeque::new();
    let mut accepted_pixels = 0usize;
    let seed_band = 2usize;

    let mut process_seed = |sx: usize, sy: usize| {
        if !candidate.get(sx, sy) || visited.get(sx, sy) {
            return;
        }
        visited.set(sx, sy);
        queue.push_back(sy * mw + sx);
        let mut comp = Vec::new();
        let mut min_x = mw;
        let mut max_x = 0usize;
        let mut min_y = mh;
        let mut max_y = 0usize;
        let mut touches_left = false;
        let mut touches_right = false;
        let mut touches_top = false;
        let mut touches_bottom = false;

        while let Some(cur) = queue.pop_front() {
            let cx = cur % mw;
            let cy = cur / mw;
            if cx <= 1 {
                touches_left = true;
            }
            if cx + 2 >= mw {
                touches_right = true;
            }
            if cy <= 1 {
                touches_top = true;
            }
            if cy + 2 >= mh {
                touches_bottom = true;
            }
            min_x = min_x.min(cx);
            max_x = max_x.max(cx);
            min_y = min_y.min(cy);
            max_y = max_y.max(cy);
            comp.push(cur);

            if cx > 0 && candidate.get(cx - 1, cy) && !visited.get(cx - 1, cy) {
                visited.set(cx - 1, cy);
                queue.push_back(cur - 1);
            }
            if cx + 1 < mw && candidate.get(cx + 1, cy) && !visited.get(cx + 1, cy) {
                visited.set(cx + 1, cy);
                queue.push_back(cur + 1);
            }
            if cy > 0 && candidate.get(cx, cy - 1) && !visited.get(cx, cy - 1) {
                visited.set(cx, cy - 1);
                queue.push_back(cur - mw);
            }
            if cy + 1 < mh && candidate.get(cx, cy + 1) && !visited.get(cx, cy + 1) {
                visited.set(cx, cy + 1);
                queue.push_back(cur + mw);
            }
        }

        let bw_u = max_x - min_x + 1;
        let bh_u = max_y - min_y + 1;
        let bw = bw_u as f32;
        let bh = bh_u as f32;
        let comp_ratio = comp.len() as f32 / total_m;
        let span_x = bw / mw as f32;
        let span_y = bh / mh as f32;
        let fill_ratio = comp.len() as f32 / (bw * bh).max(1.0);

        // Determine edge contact span vs. inward protrusion depth.
        // A real thumb protrudes inward cleanly; a leftover wooden desk sliver or book edge
        // is long & skinny along the border (high edge_span / inward_depth or tiny inward_depth).
        let horizontal_edge = touches_top || touches_bottom;
        let vertical_edge = touches_left || touches_right;
        let (edge_span_px, inward_depth_px, edge_span_norm, inward_depth_norm) =
            if vertical_edge && !horizontal_edge {
                (bh, bw, span_y, span_x)
            } else if horizontal_edge && !vertical_edge {
                (bw, bh, span_x, span_y)
            } else {
                // Corner-touching component
                (
                    bw.max(bh),
                    bw.min(bh),
                    span_x.max(span_y),
                    span_x.min(span_y),
                )
            };

        let aspect = edge_span_px / inward_depth_px.max(1.0);

        // Reject flat printed border graphics (index tabs, corner badges, callout blocks):
        // they fill a sharp axis-aligned rectangle without inward tapering and have
        // near-uniform interior luminance, whereas real fingers taper and carry 3D shading.
        let comp_bounds = MaskBounds {
            min_x,
            max_x,
            min_y,
            max_y,
        };
        let taper_ratio = compute_inward_taper_ratio(
            &comp,
            mw,
            comp_bounds,
            BorderTouches {
                left: touches_left,
                right: touches_right,
                top: touches_top,
                bottom: touches_bottom,
            },
        );
        let shading =
            compute_interior_luma_std(&comp, &candidate, comp_bounds, RgbaImageRef { rgba, w, h });
        let interior_luma_std = shading.luma_std;
        let flat_rect_graphic =
            (fill_ratio >= 0.86 && taper_ratio >= 0.84 && interior_luma_std < 4.5)
                || (fill_ratio >= 0.92 && taper_ratio >= 0.90 && interior_luma_std < 8.0);
        // Separate flat solid graphics and printed linear-gradient badges from 3D dome-shaded
        // fingers (including low-contrast diffusely lit thumbs).
        let truly_flat_graphic =
            shading.count >= 16 && shading.luma_std < 0.30 && shading.mean_grad < 0.35;
        let linear_gradient_graphic = shading.count >= 16
            && shading.plane_r2 >= 0.85
            && shading.residual_std < 0.85
            && shading.core_rim_diff < 0.6;
        let flat_or_gradient_graphic = truly_flat_graphic || linear_gradient_graphic;

        let plausible_thumb = (0.0020..=0.12).contains(&comp_ratio)
            && edge_span_norm <= 0.36
            && inward_depth_norm >= 0.032
            && aspect <= 3.1
            && fill_ratio >= 0.36
            && !flat_rect_graphic
            && !flat_or_gradient_graphic;

        if plausible_thumb {
            for idx in comp {
                mask.set(idx % mw, idx / mw);
                accepted_pixels += 1;
            }
            MaskBounds::union(
                &mut accepted_bounds,
                MaskBounds {
                    min_x,
                    max_x,
                    min_y,
                    max_y,
                },
            );
        }
    };

    let tb_band = seed_band.min(mh);
    let lr_band = seed_band.min(mw);
    if cbounds.min_y < tb_band {
        for x in cbounds.min_x..=cbounds.max_x {
            for d in 0..tb_band {
                process_seed(x, d);
            }
        }
    }
    if cbounds.max_y + tb_band >= mh {
        for x in cbounds.min_x..=cbounds.max_x {
            for d in 0..tb_band {
                process_seed(x, mh - 1 - d);
            }
        }
    }
    if cbounds.min_x < lr_band {
        for y in cbounds.min_y..=cbounds.max_y {
            for d in 0..lr_band {
                process_seed(d, y);
            }
        }
    }
    if cbounds.max_x + lr_band >= mw {
        for y in cbounds.min_y..=cbounds.max_y {
            for d in 0..lr_band {
                process_seed(mw - 1 - d, y);
            }
        }
    }

    drop(candidate);
    drop(visited);
    drop(queue);

    if accepted_pixels == 0 {
        return FingerRemovalStats::default();
    }

    // Dilate 3 half-res passes (~6px full-res) to absorb soft finger contact shadow
    morph_binary(&mut mask, &mut accepted_bounds, 3, true);

    let ink_luma_floor = (paper_y - 42.0).max(55.0);
    let grain_amp = paper_sigma.clamp(0.4, 3.5);
    inpaint_half_res_mask(
        InpaintImageMut { rgba, w, h },
        mask,
        accepted_bounds,
        PaperInpaintStyle {
            roi_pad: ROI_PAD,
            paper_rgb: [paper_r, paper_g, paper_b],
            ink_luma_floor,
            grain_amp,
        },
    )
}

struct InpaintImageMut<'a> {
    rgba: &'a mut [u8],
    w: usize,
    h: usize,
}

#[derive(Clone, Copy)]
struct RgbaImageRef<'a> {
    rgba: &'a [u8],
    w: usize,
    h: usize,
}

#[derive(Clone, Copy)]
struct PaperInpaintStyle {
    roi_pad: usize,
    paper_rgb: [f32; 3],
    ink_luma_floor: f32,
    grain_amp: f32,
}

#[derive(Clone, Copy)]
struct BorderTouches {
    left: bool,
    right: bool,
    top: bool,
    bottom: bool,
}

/// Shared half-resolution connected-component Telea FMM inpainting helper used by both
/// external-mask and heuristic finger-removal paths.
fn inpaint_half_res_mask(
    image: InpaintImageMut<'_>,
    mask: BitMask,
    active_bounds: Option<MaskBounds>,
    style: PaperInpaintStyle,
) -> FingerRemovalStats {
    let InpaintImageMut { rgba, w, h } = image;
    let PaperInpaintStyle {
        roi_pad,
        paper_rgb,
        ink_luma_floor,
        grain_amp,
    } = style;
    let n = w * h;
    let mw = mask.w;
    let mh = mask.h;
    if mw == 0 || mh == 0 {
        return FingerRemovalStats::default();
    }
    let Some(raw_bounds) = active_bounds.or_else(|| mask.compute_bounds()) else {
        return FingerRemovalStats::default();
    };
    let box_x0 = raw_bounds.min_x.min(mw - 1);
    let box_y0 = raw_bounds.min_y.min(mh - 1);
    let box_x1 = raw_bounds.max_x.min(mw - 1);
    let box_y1 = raw_bounds.max_y.min(mh - 1);
    if box_x0 > box_x1 || box_y0 > box_y1 {
        return FingerRemovalStats::default();
    }
    let box_w = box_x1 - box_x0 + 1;
    let box_h = box_y1 - box_y0 + 1;
    let Some(box_n) = box_w.checked_mul(box_h) else {
        return FingerRemovalStats::default();
    };

    let mut comp_ids = vec![0u32; box_n];
    let mut remaining = mask;
    let mut components: Vec<(u32, usize, usize, usize, usize)> = Vec::new();
    let mut cqueue = VecDeque::new();
    let mut next_cid = 1u32;
    for my in box_y0..=box_y1 {
        let local_row = (my - box_y0) * box_w;
        for mx in box_x0..=box_x1 {
            let local_idx = local_row + (mx - box_x0);
            if !remaining.get(mx, my) || comp_ids[local_idx] != 0 {
                continue;
            }
            let cid = next_cid;
            next_cid = next_cid.wrapping_add(1).max(1);
            comp_ids[local_idx] = cid;
            cqueue.push_back((mx, my));
            let mut min_mx = mw;
            let mut max_mx = 0usize;
            let mut min_my = mh;
            let mut max_my = 0usize;
            while let Some((cx, cy)) = cqueue.pop_front() {
                min_mx = min_mx.min(cx);
                max_mx = max_mx.max(cx);
                min_my = min_my.min(cy);
                max_my = max_my.max(cy);
                let lrow = (cy - box_y0) * box_w;
                let lx = cx - box_x0;
                if cx > box_x0 && remaining.get(cx - 1, cy) && comp_ids[lrow + lx - 1] == 0 {
                    comp_ids[lrow + lx - 1] = cid;
                    cqueue.push_back((cx - 1, cy));
                }
                if cx < box_x1 && remaining.get(cx + 1, cy) && comp_ids[lrow + lx + 1] == 0 {
                    comp_ids[lrow + lx + 1] = cid;
                    cqueue.push_back((cx + 1, cy));
                }
                if cy > box_y0 && remaining.get(cx, cy - 1) && comp_ids[lrow - box_w + lx] == 0 {
                    comp_ids[lrow - box_w + lx] = cid;
                    cqueue.push_back((cx, cy - 1));
                }
                if cy < box_y1 && remaining.get(cx, cy + 1) && comp_ids[lrow + box_w + lx] == 0 {
                    comp_ids[lrow + box_w + lx] = cid;
                    cqueue.push_back((cx, cy + 1));
                }
            }
            components.push((cid, min_mx, max_mx, min_my, max_my));
        }
    }

    if components.is_empty() {
        return FingerRemovalStats::default();
    }

    let mut removed_pixels = 0usize;

    // Run half-resolution Telea FMM per connected component on its own tight padded ROI so
    // fingers at opposite corners never allocate a full-page ROI buffer.
    for (cid, min_mx, max_mx, min_my, max_my) in components {
        let roi_mx0 = min_mx.saturating_sub(roi_pad);
        let roi_my0 = min_my.saturating_sub(roi_pad);
        let roi_mx1 = (max_mx + 1 + roi_pad).min(mw);
        let roi_my1 = (max_my + 1 + roi_pad).min(mh);
        let roi_mw = roi_mx1 - roi_mx0;
        let roi_mh = roi_my1 - roi_my0;
        let Some(roi_mn) = roi_mw.checked_mul(roi_mh) else {
            continue;
        };
        let Some(roi_rgb_len) = roi_mn.checked_mul(3) else {
            continue;
        };

        let mut roi_mask = vec![false; roi_mn];
        let mut roi_rgb = vec![0.0f32; roi_rgb_len];
        for lmy in 0..roi_mh {
            let my = roi_my0 + lmy;
            let lrow = lmy * roi_mw;
            let sy0 = my * 2;
            let sy1 = (sy0 + 1).min(h - 1);
            for lmx in 0..roi_mw {
                let mx = roi_mx0 + lmx;
                let lidx = lrow + lmx;
                if remaining.get(mx, my) {
                    roi_mask[lidx] = true;
                } else {
                    let sx0 = mx * 2;
                    let sx1 = (sx0 + 1).min(w - 1);
                    let o00 = (sy0 * w + sx0) * 4;
                    let o10 = (sy0 * w + sx1) * 4;
                    let o01 = (sy1 * w + sx0) * 4;
                    let o11 = (sy1 * w + sx1) * 4;
                    let doff = lidx * 3;
                    roi_rgb[doff] = 0.25
                        * (rgba[o00] as f32
                            + rgba[o10] as f32
                            + rgba[o01] as f32
                            + rgba[o11] as f32);
                    roi_rgb[doff + 1] = 0.25
                        * (rgba[o00 + 1] as f32
                            + rgba[o10 + 1] as f32
                            + rgba[o01 + 1] as f32
                            + rgba[o11 + 1] as f32);
                    roi_rgb[doff + 2] = 0.25
                        * (rgba[o00 + 2] as f32
                            + rgba[o10 + 2] as f32
                            + rgba[o01 + 2] as f32
                            + rgba[o11 + 2] as f32);
                }
            }
        }

        run_telea_fmm_rgb(
            &mut roi_rgb,
            &roi_mask,
            roi_mw,
            roi_mh,
            paper_rgb,
            ink_luma_floor,
        );

        let gx0 = min_mx * 2;
        let gy0 = min_my * 2;
        let gx1 = ((max_mx + 1) * 2).min(w);
        let gy1 = ((max_my + 1) * 2).min(h);
        let max_hx = (roi_mw - 1) as f32;
        let max_hy = (roi_mh - 1) as f32;

        for gy in gy0..gy1 {
            let my = (gy / 2).min(mh - 1);
            let local_row = (my - box_y0) * box_w;
            let grow = gy * w;
            let hy = ((gy as f32 - 0.5) * 0.5 - roi_my0 as f32).clamp(0.0, max_hy);
            let iy0 = hy.floor() as usize;
            let iy1 = (iy0 + 1).min(roi_mh - 1);
            let fy = hy - iy0 as f32;
            let r0 = iy0 * roi_mw;
            let r1 = iy1 * roi_mw;

            for gx in gx0..gx1 {
                let mx = (gx / 2).min(mw - 1);
                if comp_ids[local_row + (mx - box_x0)] != cid {
                    continue;
                }
                removed_pixels += 1;
                let hx = ((gx as f32 - 0.5) * 0.5 - roi_mx0 as f32).clamp(0.0, max_hx);
                let ix0 = hx.floor() as usize;
                let ix1 = (ix0 + 1).min(roi_mw - 1);
                let fx = hx - ix0 as f32;

                let w00 = (1.0 - fx) * (1.0 - fy);
                let w10 = fx * (1.0 - fy);
                let w01 = (1.0 - fx) * fy;
                let w11 = fx * fy;

                let c00 = (r0 + ix0) * 3;
                let c10 = (r0 + ix1) * 3;
                let c01 = (r1 + ix0) * 3;
                let c11 = (r1 + ix1) * 3;

                let base_r = roi_rgb[c00] * w00
                    + roi_rgb[c10] * w10
                    + roi_rgb[c01] * w01
                    + roi_rgb[c11] * w11;
                let base_g = roi_rgb[c00 + 1] * w00
                    + roi_rgb[c10 + 1] * w10
                    + roi_rgb[c01 + 1] * w01
                    + roi_rgb[c11 + 1] * w11;
                let base_b = roi_rgb[c00 + 2] * w00
                    + roi_rgb[c10 + 2] * w10
                    + roi_rgb[c01 + 2] * w01
                    + roi_rgb[c11 + 2] * w11;

                let grain = deterministic_grain(gx, gy) * grain_amp;
                let off = (grow + gx) * 4;
                rgba[off] = (base_r + grain + 0.5).clamp(0.0, 255.0) as u8;
                rgba[off + 1] = (base_g + grain + 0.5).clamp(0.0, 255.0) as u8;
                rgba[off + 2] = (base_b + grain + 0.5).clamp(0.0, 255.0) as u8;
            }
        }

        for my in min_my..=max_my {
            let local_row = (my - box_y0) * box_w;
            for mx in min_mx..=max_mx {
                if comp_ids[local_row + (mx - box_x0)] == cid {
                    remaining.clear(mx, my);
                }
            }
        }
    }

    FingerRemovalStats {
        fingers_detected: removed_pixels > 0,
        removed_area_pct: (removed_pixels as f32 / n as f32) * 100.0,
    }
}

#[inline]
fn solve_eikonal_2d(dist: &[f32], known: &[bool], w: usize, h: usize, x: usize, y: usize) -> f32 {
    let mut tx = f32::INFINITY;
    if x > 0 && known[y * w + (x - 1)] {
        tx = tx.min(dist[y * w + (x - 1)]);
    }
    if x + 1 < w && known[y * w + (x + 1)] {
        tx = tx.min(dist[y * w + (x + 1)]);
    }
    let mut ty = f32::INFINITY;
    if y > 0 && known[(y - 1) * w + x] {
        ty = ty.min(dist[(y - 1) * w + x]);
    }
    if y + 1 < h && known[(y + 1) * w + x] {
        ty = ty.min(dist[(y + 1) * w + x]);
    }

    if tx.is_finite() && ty.is_finite() {
        let diff = (tx - ty).abs();
        if diff >= 1.0 {
            tx.min(ty) + 1.0
        } else {
            0.5 * (tx + ty + (2.0 - diff * diff).max(0.0).sqrt())
        }
    } else if tx.is_finite() {
        tx + 1.0
    } else if ty.is_finite() {
        ty + 1.0
    } else {
        f32::INFINITY
    }
}

fn estimate_paper_model(rgba: &[u8], w: usize, h: usize) -> (f32, f32, f32, f32, f32) {
    let x0 = w / 6;
    let x1 = (w * 5) / 6;
    let y0 = h / 6;
    let y1 = (h * 5) / 6;
    let step_x = ((x1 - x0) / 36).max(1);
    let step_y = ((y1 - y0) / 36).max(1);

    let mut samples = Vec::with_capacity(1400);
    let mut y = y0;
    while y < y1 {
        let row = y * w * 4;
        let mut x = x0;
        while x < x1 {
            let off = row + x * 4;
            let r = rgba[off] as f32;
            let g = rgba[off + 1] as f32;
            let b = rgba[off + 2] as f32;
            let l = 0.299 * r + 0.587 * g + 0.114 * b;
            samples.push((l, r, g, b));
            x += step_x;
        }
        y += step_y;
    }

    if samples.len() < 16 {
        return (240.0, 240.0, 240.0, 240.0, 1.0);
    }
    samples.sort_by(|a, b| a.0.total_cmp(&b.0));
    let start = (samples.len() * 65) / 100;
    let end = (samples.len() * 92) / 100;
    let slice = &samples[start..end.max(start + 1)];

    let mut sr = 0.0f32;
    let mut sg = 0.0f32;
    let mut sb = 0.0f32;
    let mut sl = 0.0f32;
    for &(l, r, g, b) in slice {
        sl += l;
        sr += r;
        sg += g;
        sb += b;
    }
    let cnt = slice.len() as f32;
    let mr = sr / cnt;
    let mg = sg / cnt;
    let mb = sb / cnt;
    let ml = sl / cnt;

    let mut var = 0.0f32;
    for &(l, _, _, _) in slice {
        let d = l - ml;
        var += d * d;
    }
    let sigma = (var / cnt).sqrt();
    (mr, mg, mb, ml, sigma)
}

/// Measures inward contour tapering (innermost 20% slice span divided by border-adjacent 30%
/// base slice span). Sharp axis-aligned rectangles score ~1.0; tapered thumbs/ellipses score <0.75.
fn compute_inward_taper_ratio(
    comp: &[usize],
    mw: usize,
    bounds: MaskBounds,
    touches: BorderTouches,
) -> f32 {
    let MaskBounds {
        min_x,
        max_x,
        min_y,
        max_y,
    } = bounds;
    let BorderTouches {
        left: touches_left,
        right: touches_right,
        top: touches_top,
        bottom: touches_bottom,
    } = touches;
    let bw = max_x - min_x + 1;
    let bh = max_y - min_y + 1;

    let slice_taper = |counts: &[usize], from_start: bool| -> f32 {
        let depth = counts.len();
        if depth < 4 {
            return 1.0;
        }
        let base_len = ((depth as f32 * 0.30).round() as usize).clamp(1, depth);
        let tip_len = ((depth as f32 * 0.20).round() as usize).clamp(1, depth);
        let (base_slice, tip_slice) = if from_start {
            (&counts[..base_len], &counts[depth - tip_len..])
        } else {
            (&counts[depth - base_len..], &counts[..tip_len])
        };
        let base_mean = base_slice.iter().sum::<usize>() as f32 / base_slice.len() as f32;
        let tip_mean = tip_slice.iter().sum::<usize>() as f32 / tip_slice.len() as f32;
        tip_mean / base_mean.max(1.0)
    };

    let horiz = touches_top || touches_bottom;
    let vert = touches_left || touches_right;

    let mut taper = f32::INFINITY;
    if vert {
        let mut col_counts = vec![0usize; bw];
        for &idx in comp {
            let cx = idx % mw;
            col_counts[cx - min_x] += 1;
        }
        if touches_left && !touches_right {
            taper = taper.min(slice_taper(&col_counts, true));
        } else if touches_right && !touches_left {
            taper = taper.min(slice_taper(&col_counts, false));
        } else {
            taper = taper
                .min(slice_taper(&col_counts, true))
                .min(slice_taper(&col_counts, false));
        }
    }
    if horiz {
        let mut row_counts = vec![0usize; bh];
        for &idx in comp {
            let cy = idx / mw;
            row_counts[cy - min_y] += 1;
        }
        if touches_top && !touches_bottom {
            taper = taper.min(slice_taper(&row_counts, true));
        } else if touches_bottom && !touches_top {
            taper = taper.min(slice_taper(&row_counts, false));
        } else {
            taper = taper
                .min(slice_taper(&row_counts, true))
                .min(slice_taper(&row_counts, false));
        }
    }
    if taper.is_finite() { taper } else { 1.0 }
}

struct InteriorShading {
    luma_std: f32,
    mean_grad: f32,
    plane_r2: f32,
    residual_std: f32,
    core_rim_diff: f32,
    count: usize,
}

/// Computes interior luminance statistics, a single-pass 2D linear plane fit `L(x, y) = a*x + b*y + c`,
/// non-planar residual standard deviation, and plane-detrended core-to-rim dome shading of a
/// half-resolution component by eroding away every pixel adjacent (8-connected) to a non-component
/// pixel, so antialiased curved edges on rounded border logos cannot mimic 3D finger shading.
fn compute_interior_luma_std(
    comp: &[usize],
    candidate: &BitMask,
    bounds: MaskBounds,
    image: RgbaImageRef<'_>,
) -> InteriorShading {
    let MaskBounds {
        min_x,
        max_x,
        min_y,
        max_y,
    } = bounds;
    let RgbaImageRef { rgba, w, h } = image;
    let mw = candidate.w;
    let mh = candidate.h;
    let bw = max_x.saturating_sub(min_x) + 1;
    let bh = max_y.saturating_sub(min_y) + 1;
    let rim_dist = (bw.min(bh) / 6).clamp(2, 4);

    let mut sum_l = 0.0f64;
    let mut sum_ll = 0.0f64;
    let mut sum_x = 0.0f64;
    let mut sum_y = 0.0f64;
    let mut sum_xx = 0.0f64;
    let mut sum_yy = 0.0f64;
    let mut sum_xy = 0.0f64;
    let mut sum_xl = 0.0f64;
    let mut sum_yl = 0.0f64;
    let mut count = 0usize;

    let mut core_count = 0usize;
    let mut core_l_sum = 0.0f64;
    let mut core_x_sum = 0.0f64;
    let mut core_y_sum = 0.0f64;
    let mut rim_count = 0usize;
    let mut rim_l_sum = 0.0f64;
    let mut rim_x_sum = 0.0f64;
    let mut rim_y_sum = 0.0f64;

    let mut grad_sum = 0.0f64;
    let mut grad_count = 0usize;

    let sample_luma = |cx: usize, cy: usize| -> f64 {
        let sx = (cx * 2).min(w - 1);
        let sy = (cy * 2).min(h - 1);
        let off = (sy * w + sx) * 4;
        0.299 * rgba[off] as f64 + 0.587 * rgba[off + 1] as f64 + 0.114 * rgba[off + 2] as f64
    };

    for &idx in comp {
        let cx = idx % mw;
        let cy = idx / mw;
        let mut is_interior = true;
        let y0 = cy.saturating_sub(1);
        let y1 = (cy + 1).min(mh - 1);
        let x0 = cx.saturating_sub(1);
        let x1 = (cx + 1).min(mw - 1);
        'nbr: for ny in y0..=y1 {
            for nx in x0..=x1 {
                if !candidate.get(nx, ny) {
                    is_interior = false;
                    break 'nbr;
                }
            }
        }
        if !is_interior {
            continue;
        }
        let lum = sample_luma(cx, cy);
        let fx = (cx - min_x) as f64;
        let fy = (cy - min_y) as f64;
        sum_l += lum;
        sum_ll += lum * lum;
        sum_x += fx;
        sum_y += fy;
        sum_xx += fx * fx;
        sum_yy += fy * fy;
        sum_xy += fx * fy;
        sum_xl += fx * lum;
        sum_yl += fy * lum;
        count += 1;

        let cx_l = cx.saturating_sub(rim_dist);
        let cx_r = (cx + rim_dist).min(mw - 1);
        let cy_u = cy.saturating_sub(rim_dist);
        let cy_d = (cy + rim_dist).min(mh - 1);
        let is_core = candidate.get(cx_l, cy)
            && candidate.get(cx_r, cy)
            && candidate.get(cx, cy_u)
            && candidate.get(cx, cy_d)
            && candidate.get(cx_l, cy_u)
            && candidate.get(cx_r, cy_u)
            && candidate.get(cx_l, cy_d)
            && candidate.get(cx_r, cy_d);
        if is_core {
            core_count += 1;
            core_l_sum += lum;
            core_x_sum += fx;
            core_y_sum += fy;
        } else {
            rim_count += 1;
            rim_l_sum += lum;
            rim_x_sum += fx;
            rim_y_sum += fy;
        }

        if cx + 1 < mw && cy + 1 < mh && candidate.get(cx + 1, cy) && candidate.get(cx, cy + 1) {
            let lum_r = sample_luma(cx + 1, cy);
            let lum_d = sample_luma(cx, cy + 1);
            grad_sum += (lum_r - lum).abs() + (lum_d - lum).abs();
            grad_count += 1;
        }
    }
    if count < 4 {
        return InteriorShading {
            luma_std: 0.0,
            mean_grad: 0.0,
            plane_r2: 0.0,
            residual_std: 0.0,
            core_rim_diff: 0.0,
            count,
        };
    }
    let nf = count as f64;
    let mean_l = sum_l / nf;
    let sll = (sum_ll - nf * mean_l * mean_l).max(0.0);
    let luma_std = (sll / nf).sqrt() as f32;
    let mean_grad = if grad_count > 0 {
        (grad_sum / grad_count as f64) as f32
    } else {
        0.0
    };

    if count < 16 {
        return InteriorShading {
            luma_std,
            mean_grad,
            plane_r2: 0.0,
            residual_std: luma_std,
            core_rim_diff: 0.0,
            count,
        };
    }

    let mean_x = sum_x / nf;
    let mean_y = sum_y / nf;
    let sxx = (sum_xx - nf * mean_x * mean_x).max(0.0);
    let syy = (sum_yy - nf * mean_y * mean_y).max(0.0);
    let sxy = sum_xy - nf * mean_x * mean_y;
    let sxl = sum_xl - nf * mean_x * mean_l;
    let syl = sum_yl - nf * mean_y * mean_l;
    let det = sxx * syy - sxy * sxy;

    let (a, b, plane_r2, residual_std) = if sll <= 1e-9 {
        (0.0, 0.0, 0.0, 0.0)
    } else if det > 1e-9 {
        let a = (syy * sxl - sxy * syl) / det;
        let b = (sxx * syl - sxy * sxl) / det;
        let ssr = (a * sxl + b * syl).clamp(0.0, sll);
        let sse = (sll - ssr).max(0.0);
        ((a), (b), (ssr / sll) as f32, (sse / nf).sqrt() as f32)
    } else if sxx > 1e-9 {
        let a = sxl / sxx;
        let ssr = (a * sxl).clamp(0.0, sll);
        let sse = (sll - ssr).max(0.0);
        (a, 0.0, (ssr / sll) as f32, (sse / nf).sqrt() as f32)
    } else if syy > 1e-9 {
        let b = syl / syy;
        let ssr = (b * syl).clamp(0.0, sll);
        let sse = (sll - ssr).max(0.0);
        (0.0, b, (ssr / sll) as f32, (sse / nf).sqrt() as f32)
    } else {
        (0.0, 0.0, 0.0, luma_std)
    };

    // Plane-detrended core-to-rim luminance difference: pure linear gradients in any
    // orientation yield ~0.0, whereas 3D dome-shaded fingers yield a positive difference.
    let core_rim_diff = if core_count > 0 && rim_count > 0 {
        let core_n = core_count as f64;
        let rim_n = rim_count as f64;
        let dl = core_l_sum / core_n - rim_l_sum / rim_n;
        let dx = core_x_sum / core_n - rim_x_sum / rim_n;
        let dy = core_y_sum / core_n - rim_y_sum / rim_n;
        (dl - a * dx - b * dy) as f32
    } else {
        0.0
    };

    InteriorShading {
        luma_std,
        mean_grad,
        plane_r2,
        residual_std,
        core_rim_diff,
        count,
    }
}

/// High-precision luminance-adaptive skin classifier covering Fitzpatrick I–VI while rejecting
/// neutral/warm paper shadows, beige margins, and desaturated wood tones.
#[inline]
fn is_skin_tone_strict(r: u8, g: u8, b: u8) -> bool {
    let rf = r as f32;
    let gf = g as f32;
    let bf = b as f32;
    let y = 0.299 * rf + 0.587 * gf + 0.114 * bf;
    if !(18.0..=244.0).contains(&y) {
        return false;
    }

    // Red must dominate green; allow slight blue tolerance on low-luminance skin where
    // ambient shadow fill or clamped warm-paper WB can lift B close to G.
    let b_tol = if y < 75.0 { 3.0 } else { 0.0 };
    if rf <= gf || bf > gf + b_tol {
        return false;
    }

    let max_c = rf.max(gf).max(bf);
    let min_c = rf.min(gf).min(bf);
    let chroma = max_c - min_c;
    let min_chroma = (y * 0.12).clamp(5.0, 15.0);
    let min_rg = (y * 0.06).clamp(3.0, 9.0);
    let min_rb = (y * 0.10).clamp(5.0, 16.0);
    if chroma < min_chroma || (rf - gf) < min_rg || (rf - bf) < min_rb {
        return false;
    }

    let rg_ratio = rf / gf.max(1.0);
    let rb_ratio = rf / bf.max(1.0);
    let min_rg_ratio = if y > 205.0 { 1.045 } else { 1.07 };
    let min_rb_ratio = if y > 205.0 { 1.09 } else { 1.14 };
    if rg_ratio < min_rg_ratio || rb_ratio < min_rb_ratio {
        return false;
    }

    let cb = 128.0 - 0.168736 * rf - 0.331264 * gf + 0.5 * bf;
    let cr = 128.0 + 0.5 * rf - 0.418688 * gf - 0.081312 * bf;

    let standard = (45.0..=244.0).contains(&y)
        && (77.0..=126.5).contains(&cb)
        && (132.5..=167.0).contains(&cr)
        && chroma <= y * 0.78;

    let deep = (18.0..=115.0).contains(&y)
        && (86.0..=129.5).contains(&cb)
        && (130.5..=168.0).contains(&cr)
        && rg_ratio >= 1.10
        && rb_ratio >= 1.16;

    standard || deep
}

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
struct MaskBounds {
    min_x: usize,
    max_x: usize,
    min_y: usize,
    max_y: usize,
}

impl MaskBounds {
    #[inline]
    fn include(slot: &mut Option<Self>, x: usize, y: usize) {
        match slot {
            Some(b) => {
                b.min_x = b.min_x.min(x);
                b.max_x = b.max_x.max(x);
                b.min_y = b.min_y.min(y);
                b.max_y = b.max_y.max(y);
            }
            None => {
                *slot = Some(Self {
                    min_x: x,
                    max_x: x,
                    min_y: y,
                    max_y: y,
                });
            }
        }
    }

    #[inline]
    fn union(slot: &mut Option<Self>, other: Self) {
        match slot {
            Some(b) => {
                b.min_x = b.min_x.min(other.min_x);
                b.max_x = b.max_x.max(other.max_x);
                b.min_y = b.min_y.min(other.min_y);
                b.max_y = b.max_y.max(other.max_y);
            }
            None => *slot = Some(other),
        }
    }
}

/// Bit-packed `u64` row-major binary mask with tail bits beyond `w` always masked to zero.
#[derive(Clone, Debug, PartialEq, Eq)]
struct BitMask {
    words: Vec<u64>,
    w: usize,
    h: usize,
    words_per_row: usize,
    tail_mask: u64,
}

impl BitMask {
    fn new(w: usize, h: usize) -> Self {
        let words_per_row = w.div_ceil(64);
        let tail_mask = if w == 0 {
            0
        } else if w.is_multiple_of(64) {
            u64::MAX
        } else {
            (1u64 << (w & 63)) - 1
        };
        Self {
            words: vec![0u64; h * words_per_row],
            w,
            h,
            words_per_row,
            tail_mask,
        }
    }

    #[inline]
    fn get(&self, x: usize, y: usize) -> bool {
        ((self.words[y * self.words_per_row + (x >> 6)] >> (x & 63)) & 1) != 0
    }

    #[inline]
    fn set(&mut self, x: usize, y: usize) {
        self.words[y * self.words_per_row + (x >> 6)] |= 1u64 << (x & 63);
    }

    #[inline]
    fn clear(&mut self, x: usize, y: usize) {
        self.words[y * self.words_per_row + (x >> 6)] &= !(1u64 << (x & 63));
    }

    fn compute_bounds(&self) -> Option<MaskBounds> {
        if self.w == 0 || self.h == 0 || self.words_per_row == 0 {
            return None;
        }
        let mut bounds: Option<MaskBounds> = None;
        let wpr = self.words_per_row;
        for y in 0..self.h {
            let row = &self.words[y * wpr..(y + 1) * wpr];
            for (wi, &word) in row.iter().enumerate() {
                if word != 0 {
                    let lo = wi * 64 + word.trailing_zeros() as usize;
                    let hi = wi * 64 + (63 - word.leading_zeros() as usize);
                    MaskBounds::union(
                        &mut bounds,
                        MaskBounds {
                            min_x: lo,
                            max_x: hi,
                            min_y: y,
                            max_y: y,
                        },
                    );
                }
            }
        }
        bounds
    }
}

/// Branchless bit-packed `u64` ROI morphology (5-neighbor dilation / border-clamped erosion).
/// Updates `mask` in-place using a compact ROI scratch buffer with zero full-mask clones.
fn morph_binary(mask: &mut BitMask, bounds: &mut Option<MaskBounds>, passes: usize, dilate: bool) {
    let w = mask.w;
    let h = mask.h;
    let wpr = mask.words_per_row;
    if passes == 0 || w == 0 || h == 0 || wpr == 0 {
        return;
    }
    let Some(b) = *bounds else {
        return;
    };

    let (x0, x1, y0, y1) = if dilate {
        let nx0 = b.min_x.saturating_sub(passes);
        let nx1 = (b.max_x + passes + 1).min(w);
        let ny0 = b.min_y.saturating_sub(passes);
        let ny1 = (b.max_y + passes + 1).min(h);
        *bounds = Some(MaskBounds {
            min_x: nx0,
            max_x: nx1 - 1,
            min_y: ny0,
            max_y: ny1 - 1,
        });
        (nx0, nx1, ny0, ny1)
    } else {
        (b.min_x, (b.max_x + 1).min(w), b.min_y, (b.max_y + 1).min(h))
    };

    if x0 >= x1 || y0 >= y1 {
        return;
    }

    let wx0 = x0 >> 6;
    let wx1 = x1.div_ceil(64).min(wpr);
    let roi_w_words = wx1 - wx0;
    let roi_h = y1 - y0;
    let tail_mask = mask.tail_mask;
    let last_word_idx = wpr - 1;
    let last_bit_mask = 1u64 << ((w - 1) & 63);

    let mut scratch = vec![0u64; roi_h * roi_w_words];

    for _ in 0..passes {
        if dilate {
            for y in y0..y1 {
                let row_off = y * wpr;
                let up_off = y.saturating_sub(1) * wpr;
                let down_off = (y + 1).min(h - 1) * wpr;
                let has_up = y > 0;
                let has_down = y + 1 < h;
                let dst_row = &mut scratch[(y - y0) * roi_w_words..(y - y0 + 1) * roi_w_words];
                for (lwi, wi) in (wx0..wx1).enumerate() {
                    let c = mask.words[row_off + wi];
                    let prev_carry = if wi > 0 {
                        mask.words[row_off + wi - 1] >> 63
                    } else {
                        0
                    };
                    let next_carry = if wi + 1 < wpr {
                        mask.words[row_off + wi + 1] << 63
                    } else {
                        0
                    };
                    let left = (c << 1) | prev_carry;
                    let right = (c >> 1) | next_carry;
                    let up = if has_up { mask.words[up_off + wi] } else { 0 };
                    let down = if has_down {
                        mask.words[down_off + wi]
                    } else {
                        0
                    };
                    let mut res = c | left | right | up | down;
                    if wi == last_word_idx {
                        res &= tail_mask;
                    }
                    dst_row[lwi] = res;
                }
            }
        } else {
            // Clamp out-of-bounds neighbors to the border pixel value during erosion so
            // morphological closing keeps border-touching fingers connected to the edge.
            for y in y0..y1 {
                let row_off = y * wpr;
                let up_off = if y > 0 { (y - 1) * wpr } else { row_off };
                let down_off = if y + 1 < h { (y + 1) * wpr } else { row_off };
                let dst_row = &mut scratch[(y - y0) * roi_w_words..(y - y0 + 1) * roi_w_words];
                for (lwi, wi) in (wx0..wx1).enumerate() {
                    let c = mask.words[row_off + wi];
                    let prev_carry = if wi > 0 {
                        mask.words[row_off + wi - 1] >> 63
                    } else {
                        1
                    };
                    let next_carry = if wi + 1 < wpr {
                        mask.words[row_off + wi + 1] << 63
                    } else {
                        last_bit_mask
                    };
                    let left = (c << 1) | prev_carry;
                    let right = (c >> 1) | next_carry;
                    let up = mask.words[up_off + wi];
                    let down = mask.words[down_off + wi];
                    dst_row[lwi] = c & left & right & up & down;
                }
            }
        }

        for y in y0..y1 {
            let dst = &mut mask.words[y * wpr + wx0..y * wpr + wx1];
            let src = &scratch[(y - y0) * roi_w_words..(y - y0 + 1) * roi_w_words];
            dst.copy_from_slice(src);
        }
    }
}

#[inline]
fn deterministic_grain(x: usize, y: usize) -> f32 {
    let mut h = (x as u32)
        .wrapping_mul(374761393)
        .wrapping_add((y as u32).wrapping_mul(668265263));
    h = (h ^ (h >> 13)).wrapping_mul(1274126177);
    h ^= h >> 16;
    ((h & 0xFFFF) as f32 / 32767.5) - 1.0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn morph_binary_dilates_into_image_borders_and_clamps_erosion() {
        let w = 10usize;
        let h = 10usize;
        let mut src = BitMask::new(w, h);
        let mut bounds = None;
        // Seeds 1 cell inside each of the 4 borders
        for &(x, y) in &[(5, 1), (5, h - 2), (1, 5), (w - 2, 5)] {
            src.set(x, y);
            MaskBounds::include(&mut bounds, x, y);
        }

        morph_binary(&mut src, &mut bounds, 1, true);
        assert!(src.get(5, 0), "Expected dilation to reach y == 0");
        assert!(src.get(5, h - 1), "Expected dilation to reach y == h - 1");
        assert!(src.get(0, 5), "Expected dilation to reach x == 0");
        assert!(src.get(w - 1, 5), "Expected dilation to reach x == w - 1");

        // Morphological closing (dilate 2 -> erode 2) on a border-touching 3x3 block
        // must keep its border pixels intact.
        let mut border_blob = BitMask::new(w, h);
        let mut blob_bounds = None;
        for y in 3..6 {
            for x in 0..3 {
                border_blob.set(x, y);
                MaskBounds::include(&mut blob_bounds, x, y);
            }
        }
        morph_binary(&mut border_blob, &mut blob_bounds, 2, true);
        morph_binary(&mut border_blob, &mut blob_bounds, 2, false);
        assert!(
            border_blob.get(0, 4),
            "Expected morphological closing to keep border pixel x == 0 connected"
        );
    }

    fn scalar_morph_reference(
        src: &[bool],
        w: usize,
        h: usize,
        passes: usize,
        dilate: bool,
    ) -> Vec<bool> {
        let mut cur = src.to_vec();
        if passes == 0 || w == 0 || h == 0 {
            return cur;
        }
        let mut next = cur.clone();
        for _ in 0..passes {
            for y in 0..h {
                let row = y * w;
                for x in 0..w {
                    let c = cur[row + x];
                    next[row + x] = if dilate {
                        c || (x > 0 && cur[row + x - 1])
                            || (x + 1 < w && cur[row + x + 1])
                            || (y > 0 && cur[row - w + x])
                            || (y + 1 < h && cur[row + w + x])
                    } else {
                        c && (x == 0 || cur[row + x - 1])
                            && (x + 1 == w || cur[row + x + 1])
                            && (y == 0 || cur[row - w + x])
                            && (y + 1 == h || cur[row + w + x])
                    };
                }
            }
            std::mem::swap(&mut cur, &mut next);
        }
        cur
    }

    #[test]
    fn bit_packed_morph_matches_scalar_reference_across_odd_widths_and_all_borders() {
        for &w in &[1usize, 7, 10, 63, 64, 65, 127, 128, 129, 131] {
            let h = 19usize;
            let mut scalar = vec![false; w * h];
            let mut packed = BitMask::new(w, h);
            let mut bounds = None;

            // Deterministic pattern hitting all 4 borders, corners, word boundaries (63/64/65),
            // and interior blobs.
            let mut seed = (w as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15) ^ 0xA5A5_5A5A;
            for y in 0..h {
                for x in 0..w {
                    seed ^= seed << 13;
                    seed ^= seed >> 7;
                    seed ^= seed << 17;
                    let on_border_cluster = (x == 0 && (4..8).contains(&y))
                        || (x + 1 == w && (10..15).contains(&y))
                        || (y == 0 && x % 17 < 3)
                        || (y + 1 == h && x % 19 < 3);
                    let on_word_edge = (x == 63 || x == 64 || x == 127 || x == 128) && y == 9;
                    if on_border_cluster || on_word_edge || (seed & 0x1F) == 0 {
                        scalar[y * w + x] = true;
                        packed.set(x, y);
                        MaskBounds::include(&mut bounds, x, y);
                    }
                }
            }

            // Test dilation (1 and 3 passes), erosion (2 passes), and closing (dilate 2 -> erode 2)
            for &(dilate, passes) in &[(true, 1usize), (true, 3), (false, 2)] {
                let expected = scalar_morph_reference(&scalar, w, h, passes, dilate);
                let mut got = packed.clone();
                let mut got_bounds = bounds;
                morph_binary(&mut got, &mut got_bounds, passes, dilate);
                for y in 0..h {
                    for x in 0..w {
                        assert_eq!(
                            got.get(x, y),
                            expected[y * w + x],
                            "Mismatch at w={w}, h={h}, dilate={dilate}, passes={passes}, ({x},{y})"
                        );
                    }
                    // Verify tail bits beyond w stay zero
                    if !w.is_multiple_of(64) {
                        let last = got.words[y * got.words_per_row + got.words_per_row - 1];
                        assert_eq!(
                            last & !got.tail_mask,
                            0,
                            "Dirty tail bits at w={w}, y={y}, dilate={dilate}"
                        );
                    }
                }
            }

            // Closing: dilate 2 -> erode 2
            let expected_closed = scalar_morph_reference(
                &scalar_morph_reference(&scalar, w, h, 2, true),
                w,
                h,
                2,
                false,
            );
            let mut got_closed = packed.clone();
            let mut closed_bounds = bounds;
            morph_binary(&mut got_closed, &mut closed_bounds, 2, true);
            morph_binary(&mut got_closed, &mut closed_bounds, 2, false);
            for y in 0..h {
                for x in 0..w {
                    assert_eq!(
                        got_closed.get(x, y),
                        expected_closed[y * w + x],
                        "Closing mismatch at w={w}, ({x},{y})"
                    );
                }
            }
        }
    }

    #[test]
    fn inpaint_half_res_mask_works_without_precomputed_bounds() {
        let w = 160usize;
        let h = 200usize;
        let mw = w.div_ceil(2);
        let mh = h.div_ceil(2);
        let mut rgba_with_bounds = vec![240u8; w * h * 4];
        for px in rgba_with_bounds.as_chunks_mut::<4>().0 {
            px[3] = 255;
        }
        let mut mask = BitMask::new(mw, mh);
        let mut bounds = None;
        for y in 60..120 {
            for x in 0..30 {
                let off = (y * w + x) * 4;
                rgba_with_bounds[off] = 190;
                rgba_with_bounds[off + 1] = 132;
                rgba_with_bounds[off + 2] = 104;
                mask.set(x / 2, y / 2);
                MaskBounds::include(&mut bounds, x / 2, y / 2);
            }
        }
        let mut rgba_no_bounds = rgba_with_bounds.clone();

        let style = PaperInpaintStyle {
            roi_pad: 4,
            paper_rgb: [240.0, 240.0, 240.0],
            ink_luma_floor: 198.0,
            grain_amp: 0.5,
        };
        let stats_with = inpaint_half_res_mask(
            InpaintImageMut {
                rgba: &mut rgba_with_bounds,
                w,
                h,
            },
            mask.clone(),
            bounds,
            style,
        );
        let stats_none = inpaint_half_res_mask(
            InpaintImageMut {
                rgba: &mut rgba_no_bounds,
                w,
                h,
            },
            mask,
            None,
            style,
        );
        assert!(stats_with.fingers_detected);
        assert_eq!(stats_with.fingers_detected, stats_none.fingers_detected);
        assert_eq!(stats_with.removed_area_pct, stats_none.removed_area_pct);
        assert_eq!(rgba_with_bounds, rgba_no_bounds);
    }

    #[test]
    fn lambertian_shaded_border_thumbs_detected_from_low_to_moderate_amplitude() {
        let w = 600usize;
        let h = 800usize;
        let paper = [244u8, 242, 238];

        for &amp in &[2.0f32, 4.0, 6.0, 8.0, 10.0] {
            let mut rgba = vec![0u8; w * h * 4];
            for px in rgba.as_chunks_mut::<4>().0 {
                px[0] = paper[0];
                px[1] = paper[1];
                px[2] = paper[2];
                px[3] = 255;
            }

            // Paint a diffusely lit Lambertian-shaded elliptical thumb on the right border.
            let cx = 592.0f32;
            let cy = 400.0f32;
            let rx = 68.0f32;
            let ry = 76.0f32;
            let base = [196.0f32, 140.0, 112.0];
            for y in 0..h {
                let dy = (y as f32 - cy) / ry;
                for x in 0..w {
                    let dx = (x as f32 - cx) / rx;
                    let r2 = dx * dx + dy * dy;
                    if r2 <= 1.0 {
                        let dome = (1.0 - r2).sqrt();
                        let delta = amp * dome;
                        let off = (y * w + x) * 4;
                        rgba[off] = (base[0] + delta).round().clamp(0.0, 255.0) as u8;
                        rgba[off + 1] = (base[1] + delta).round().clamp(0.0, 255.0) as u8;
                        rgba[off + 2] = (base[2] + delta).round().clamp(0.0, 255.0) as u8;
                    }
                }
            }

            let stats = remove_border_fingers(&mut rgba, w, h, None);
            assert!(
                stats.fingers_detected,
                "Expected Lambertian border thumb at amplitude {amp} to be detected and removed"
            );
            let center_off = (400 * w + 575) * 4;
            assert!(
                rgba[center_off] >= 220
                    && rgba[center_off + 1] >= 220
                    && rgba[center_off + 2] >= 220,
                "Expected Lambertian thumb at amplitude {amp} to inpaint toward paper, got ({},{},{})",
                rgba[center_off],
                rgba[center_off + 1],
                rgba[center_off + 2]
            );
        }
    }

    #[test]
    fn warm_circular_linear_gradient_border_badges_are_preserved() {
        let w = 600usize;
        let h = 800usize;
        let paper = [244u8, 242, 238];

        // Test vertical, horizontal, and diagonal linear gradients (220 -> 200 in red channel,
        // preserving skin-like warm ratios) on a circular border badge.
        for &(label, dir_x, dir_y) in &[
            ("vertical_linear_gradient", 0.0f32, 1.0f32),
            ("horizontal_linear_gradient", 1.0f32, 0.0f32),
            (
                "diagonal_linear_gradient",
                std::f32::consts::FRAC_1_SQRT_2,
                std::f32::consts::FRAC_1_SQRT_2,
            ),
        ] {
            let mut rgba = vec![0u8; w * h * 4];
            for px in rgba.as_chunks_mut::<4>().0 {
                px[0] = paper[0];
                px[1] = paper[1];
                px[2] = paper[2];
                px[3] = 255;
            }

            let cx = 592.0f32;
            let cy = 400.0f32;
            let r = 72.0f32;
            for y in 0..h {
                let dy = (y as f32 - cy) / r;
                for x in 0..w {
                    let dx = (x as f32 - cx) / r;
                    let dist = (dx * dx + dy * dy).sqrt();
                    if dist <= 1.02 {
                        let t = ((dx * dir_x + dy * dir_y) * 0.5 + 0.5).clamp(0.0, 1.0);
                        let rv = 220.0 - 20.0 * t;
                        let gv = rv * 0.72;
                        let bv = rv * 0.58;
                        let alpha = ((1.02 - dist) / 0.05).clamp(0.0, 1.0);
                        let off = (y * w + x) * 4;
                        rgba[off] = (rv * alpha + paper[0] as f32 * (1.0 - alpha)).round() as u8;
                        rgba[off + 1] =
                            (gv * alpha + paper[1] as f32 * (1.0 - alpha)).round() as u8;
                        rgba[off + 2] =
                            (bv * alpha + paper[2] as f32 * (1.0 - alpha)).round() as u8;
                    }
                }
            }
            let orig = rgba.clone();

            let stats = remove_border_fingers(&mut rgba, w, h, None);
            assert!(
                !stats.fingers_detected,
                "Expected warm circular {label} badge to be preserved, got {stats:?}"
            );
            assert_eq!(stats.removed_area_pct, 0.0);
            assert_eq!(
                rgba, orig,
                "Buffer should remain untouched for {label} badge"
            );
        }
    }

    #[test]
    fn compute_interior_luma_std_handles_small_and_degenerate_components_safely() {
        let w = 64usize;
        let h = 64usize;
        let mw = w.div_ceil(2);
        let mh = h.div_ceil(2);
        let mut rgba = vec![200u8; w * h * 4];
        for px in rgba.as_chunks_mut::<4>().0 {
            px[3] = 255;
        }

        // Case 1: < 16 interior pixels (a 4x4 block -> 2x2 = 4 interior pixels)
        let mut mask_small = BitMask::new(mw, mh);
        let mut comp_small = Vec::new();
        for y in 4..8 {
            for x in 4..8 {
                mask_small.set(x, y);
                comp_small.push(y * mw + x);
            }
        }
        let s_small = compute_interior_luma_std(
            &comp_small,
            &mask_small,
            MaskBounds {
                min_x: 4,
                max_x: 7,
                min_y: 4,
                max_y: 7,
            },
            RgbaImageRef { rgba: &rgba, w, h },
        );
        assert_eq!(s_small.count, 4);
        assert!(s_small.luma_std.is_finite());
        assert!(s_small.plane_r2.is_finite());
        assert!(s_small.residual_std.is_finite());
        assert!(s_small.core_rim_diff.is_finite());
        assert_eq!(s_small.plane_r2, 0.0);

        // Case 2: >= 16 interior pixels arranged in a 1-pixel-tall horizontal strip
        // (3 rows x 22 cols -> 1 row x 20 cols = 20 collinear interior pixels, syy == 0, det == 0).
        let mut mask_line = BitMask::new(mw, mh);
        let mut comp_line = Vec::new();
        for y in 10..13 {
            for x in 4..26 {
                mask_line.set(x, y);
                comp_line.push(y * mw + x);
                let sx = x * 2;
                let sy = y * 2;
                let off = (sy * w + sx) * 4;
                let val = (180 + x) as u8;
                rgba[off] = val;
                rgba[off + 1] = val;
                rgba[off + 2] = val;
            }
        }
        let s_line = compute_interior_luma_std(
            &comp_line,
            &mask_line,
            MaskBounds {
                min_x: 4,
                max_x: 25,
                min_y: 10,
                max_y: 12,
            },
            RgbaImageRef { rgba: &rgba, w, h },
        );
        assert_eq!(s_line.count, 20);
        assert!(s_line.luma_std.is_finite());
        assert!(s_line.plane_r2.is_finite());
        assert!(s_line.residual_std.is_finite());
        assert!(s_line.core_rim_diff.is_finite());
        assert!(
            s_line.plane_r2 >= 0.99,
            "Expected collinear 1D linear ramp to fit with R^2 >= 0.99, got {}",
            s_line.plane_r2
        );
    }

    #[test]
    fn border_contact_shadow_at_x0_and_x1_is_lifted_with_thumb_and_odd_dimensions() {
        let w = 401usize;
        let h = 601usize;
        let mut rgba = vec![240u8; w * h * 4];
        for px in rgba.as_chunks_mut::<4>().0 {
            px[3] = 255;
        }

        // Paint a tapered skin-toned thumb on the left edge (x in 0..56, y in 260..340)
        // with a dark contact shadow right at x=0..3 just above/below the thumb.
        let cy = 300.0f32;
        for y in 252..348 {
            for x in 0..64 {
                let dy = (y as f32 - cy) / 38.0;
                let tip_x = 56.0 * (1.0 - dy * dy).max(0.0);
                let off = (y * w + x) * 4;
                if (x as f32) < tip_x && dy.abs() <= 1.0 {
                    // Shaded warm skin tone
                    let shade = 0.85 + 0.15 * (1.0 - dy * dy).sqrt();
                    rgba[off] = (196.0 * shade) as u8;
                    rgba[off + 1] = (138.0 * shade) as u8;
                    rgba[off + 2] = (110.0 * shade) as u8;
                } else if x < 4 && (256..344).contains(&y) {
                    // Dark border contact shadow right at x == 0..3
                    rgba[off] = 107;
                    rgba[off + 1] = 107;
                    rgba[off + 2] = 107;
                }
            }
        }

        let stats = remove_border_fingers(&mut rgba, w, h, None);
        assert!(
            stats.fingers_detected,
            "Expected border thumb to be detected"
        );
        // Contact shadow at x == 0 and x == 1 next to the thumb base must be lifted
        for x in 0..=1 {
            let off = (260 * w + x) * 4;
            assert!(
                rgba[off] >= 200,
                "Expected border contact shadow at x={x} to be lifted >= 200, got {}",
                rgba[off]
            );
        }
    }

    #[test]
    fn external_mask_lifts_adjacent_contact_shadow_and_handles_empty_mask() {
        let w = 401usize;
        let h = 601usize;
        let mut rgba = vec![240u8; w * h * 4];
        for px in rgba.as_chunks_mut::<4>().0 {
            px[3] = 255;
        }

        // Empty mask must exit without modifying the buffer
        let empty_mask = vec![0u8; w * h];
        let orig = rgba.clone();
        let empty_stats = remove_border_fingers(&mut rgba, w, h, Some(&empty_mask));
        assert!(!empty_stats.fingers_detected);
        assert_eq!(empty_stats.removed_area_pct, 0.0);
        assert_eq!(rgba, orig);

        // Paint a thumb on the left edge with an unmasked 4px dark contact shadow right beside it.
        let mut mask = vec![0u8; w * h];
        for y in 260..340 {
            for x in 0..50 {
                let off = (y * w + x) * 4;
                rgba[off] = 190;
                rgba[off + 1] = 132;
                rgba[off + 2] = 104;
                mask[y * w + x] = 255;
            }
            for x in 50..54 {
                let off = (y * w + x) * 4;
                rgba[off] = 108;
                rgba[off + 1] = 108;
                rgba[off + 2] = 108;
            }
        }

        let stats = remove_border_fingers(&mut rgba, w, h, Some(&mask));
        assert!(stats.fingers_detected);
        // Both the masked thumb interior and the adjacent unmasked contact shadow must be lifted.
        for x in [25usize, 51, 52] {
            let off = (300 * w + x) * 4;
            assert!(
                rgba[off] >= 200 && rgba[off + 1] >= 200 && rgba[off + 2] >= 200,
                "Expected external-mask thumb/shadow at x={x} to be lifted >= 200, got ({},{},{})",
                rgba[off],
                rgba[off + 1],
                rgba[off + 2]
            );
        }
    }

    #[test]
    fn heuristic_single_stray_skin_pixel_exits_early_without_modifying_page() {
        let w = 400usize;
        let h = 600usize;
        let mut rgba = vec![242u8; w * h * 4];
        for px in rgba.as_chunks_mut::<4>().0 {
            px[3] = 255;
        }
        // Place a single stray warm skin-toned pixel on the left border.
        let off = (300 * w) * 4;
        rgba[off] = 196;
        rgba[off + 1] = 138;
        rgba[off + 2] = 110;
        let orig = rgba.clone();

        let stats = remove_border_fingers(&mut rgba, w, h, None);
        assert!(!stats.fingers_detected);
        assert_eq!(stats.removed_area_pct, 0.0);
        assert_eq!(rgba, orig);
    }
}
