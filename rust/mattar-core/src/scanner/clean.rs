use std::sync::OnceLock;

use crate::scanner::ScanFilterKind;

/// Cleans uneven illumination, hard cast shadows, and paper color cast by operating in CIE LAB:
/// 1. Estimates text stroke width to choose an adaptive morphological closing radius.
/// 2. Extracts the paper illumination envelope on `L*` via O(1)-per-pixel separable Van Herk /
///    deque morphological closing (dilation -> erosion) so shadow edges do not overshoot.
/// 3. Refines the `L*` background surface with an edge-preserving Guided Filter (He et al.)
///    so hard cast shadows are flattened without dark/bright halos.
/// 4. Neutralizes global paper yellow/warm cast on low-chroma background pixels while keeping
///    colored stamps, ink, and highlights vivid.
///
/// Accepts filter intent and accumulates/returns a 256-bin luma histogram during the parallel
/// output pixel pass so downstream filters avoid a separate full-buffer scan.
pub(crate) fn clean_page_lab_with_luma_hist(
    rgba: &mut [u8],
    w: usize,
    h: usize,
    strength: f32,
    filter: ScanFilterKind,
) -> Option<[u64; 256]> {
    if w < 16 || h < 16 || crate::scanner::filters::checked_rgba_len(w, h, rgba.len()).is_none() {
        return None;
    }
    let s = crate::scanner::filters::sanitize_unit(strength);
    if s <= 0.01 {
        return None;
    }
    let srgb_lut = srgb_to_linear_lut();

    // Estimate global paper chromaticity, ambient lighting cast, and reference paper L*
    // from bright paper pixels before building the illumination grid.
    let paper_ref = estimate_paper_reference(rgba, w, h, srgb_lut, filter);
    if paper_ref.is_dark_bg {
        if matches!(filter, ScanFilterKind::Original) {
            return None;
        }
        return Some(crate::scanner::filters::compute_luma_histogram(
            &rgba[..w * h * 4],
        ));
    }
    let paper_l = paper_ref.paper_l;
    // Estimate dominant stroke width (in full-res pixels) so morphological closing removes ink
    // without bridging across narrow shadow boundaries.
    let stroke_px = estimate_stroke_width(rgba, w, h, srgb_lut);

    // Work on a 1/2-scale or 1/4-scale grid for high-resolution shadow tracking with fast performance.
    // Stream directly over `rgba` to compute block-max linear luminance `Y`, converting to `L*`
    // once per block (since `L*(Y)` is strictly monotonic in `Y`), avoiding any full-res `l_chan`.
    let scale = if w.max(h) > 960 { 4 } else { 2 };
    let bw = (w / scale).clamp(24, 480);
    let bh = (h / scale).clamp(24, 640);
    let grid_n = bw * bh;
    let mut bg_down = vec![0.0f32; grid_n];
    let mut bg_min = vec![0.0f32; grid_n];
    let mut is_chroma_cell = vec![false; grid_n];
    let mut bx_bounds = [(0usize, 0usize); 480];
    for (bx, slot) in bx_bounds[..bw].iter_mut().enumerate() {
        let x0 = bx * w / bw;
        let x1 = ((bx + 1) * w / bw).min(w).max(x0 + 1);
        *slot = (x0, x1);
    }

    let rgba_ref: &[u8] = rgba;
    let paper_a = paper_ref.paper_a;
    let paper_b = paper_ref.paper_b;
    let fill_bg_rows = |by_start: usize,
                        bg_chunk: &mut [f32],
                        min_chunk: &mut [f32],
                        chroma_chunk: &mut [bool]| {
        let mut row_max_y = [-1.0f32; 480];
        let mut row_min_y = [2.0f32; 480];
        let mut row_max_off = [0usize; 480];
        for (local_by, ((bg_row, min_row), chroma_row)) in bg_chunk
            .chunks_exact_mut(bw)
            .zip(min_chunk.chunks_exact_mut(bw))
            .zip(chroma_chunk.chunks_exact_mut(bw))
            .enumerate()
        {
            let by = by_start + local_by;
            let y0 = by * h / bh;
            let y1 = ((by + 1) * h / bh).min(h).max(y0 + 1);
            row_max_y[..bw].fill(-1.0);
            row_min_y[..bw].fill(2.0);
            for y in y0..y1 {
                let row = y * w * 4;
                for bx in 0..bw {
                    let (x0, x1) = bx_bounds[bx];
                    let mut max_y = row_max_y[bx];
                    let mut min_y = row_min_y[bx];
                    let mut max_off = row_max_off[bx];
                    for x in x0..x1 {
                        let off = row + x * 4;
                        let y_lin = srgb_lut[rgba_ref[off] as usize] * 0.2126729
                            + srgb_lut[rgba_ref[off + 1] as usize] * 0.7151522
                            + srgb_lut[rgba_ref[off + 2] as usize] * 0.0721750;
                        if y_lin > max_y {
                            max_y = y_lin;
                            max_off = off;
                        }
                        if y_lin < min_y {
                            min_y = y_lin;
                        }
                    }
                    row_max_y[bx] = max_y;
                    row_min_y[bx] = min_y;
                    row_max_off[bx] = max_off;
                }
            }
            for bx in 0..bw {
                let max_l = (116.0 * lab_f_fast(row_max_y[bx].max(0.0)) - 16.0).max(0.0);
                let min_l = (116.0 * lab_f_fast(row_min_y[bx].clamp(0.0, 1.0)) - 16.0).max(0.0);
                bg_row[bx] = max_l;
                min_row[bx] = min_l;

                // Detect cells dominated by chromatic ink (stamps, colored logos, colored banners)
                // relative to the page's paper chromaticity so they do not pull down the paper
                // illumination envelope.
                let off = row_max_off[bx];
                let fy = (max_l + 16.0) * (1.0 / 116.0);
                let (ca, cb) = rgb_to_ab_fast(
                    rgba_ref[off],
                    rgba_ref[off + 1],
                    rgba_ref[off + 2],
                    fy,
                    srgb_lut,
                );
                let ra = ca - paper_a;
                let rb = cb - paper_b;
                let paper_c2 = paper_a * paper_a + paper_b * paper_b;
                let cell_c2 = ca * ca + cb * cb;
                // Under warm indoor lighting (`paper_b > 7`), a cool skylight shadow shifts `(a*, b*)`
                // toward neutral/cool (`cell_c2 < 16^2` and not exceeding warm lit chroma). Do not
                // treat shadowed cool paper as colored ink/stamps.
                let cool_shadow_on_warm = paper_c2 > 49.0
                    && cell_c2 < 16.0 * 16.0
                    && (ca * paper_a + cb * paper_b) <= paper_c2;
                chroma_row[bx] = !cool_shadow_on_warm && (ra * ra + rb * rb > 14.0 * 14.0);
            }
        }
    };

    #[cfg(not(target_arch = "wasm32"))]
    {
        let workers = crate::scanner::scanner_worker_count(bh, 32);
        if workers > 1 {
            let rows_per_chunk = bh.div_ceil(workers);
            let elems_per_chunk = rows_per_chunk * bw;
            let fill_ref = &fill_bg_rows;
            let tasks: Vec<_> = bg_down
                .chunks_mut(elems_per_chunk)
                .zip(bg_min.chunks_mut(elems_per_chunk))
                .zip(is_chroma_cell.chunks_mut(elems_per_chunk))
                .enumerate()
                .map(|(chunk_idx, ((bg_chunk, min_chunk), chroma_chunk))| {
                    let by_start = chunk_idx * rows_per_chunk;
                    move || fill_ref(by_start, bg_chunk, min_chunk, chroma_chunk)
                })
                .collect();
            crate::scanner::run_scanner_tasks(tasks);
        } else {
            fill_bg_rows(0, &mut bg_down, &mut bg_min, &mut is_chroma_cell);
        }
    }
    #[cfg(target_arch = "wasm32")]
    {
        fill_bg_rows(0, &mut bg_down, &mut bg_min, &mut is_chroma_cell);
    }

    // Propagate surrounding non-chromatic paper illumination across chromatic cells so colored
    // stamps inside cast shadows receive the surrounding shadowed paper's illumination gain
    // while unshadowed colored stamps/banners receive the surrounding lit paper's luminance.
    let has_neutral_bg = fill_chromatic_bg_cells(&mut bg_down, &is_chroma_cell, bw, bh);
    drop(is_chroma_cell);

    // Adaptive closing radius relative to effective grid scale (accounts for `bw` capped at 480).
    let eff_scale = (w as f32 / bw.max(1) as f32).max(1.0);
    let stroke_grid = ((stroke_px as f32 * 1.4) / eff_scale).ceil() as usize;
    let base_r = (bw / 55).clamp(2, 7);
    let close_r = stroke_grid.max(base_r).clamp(2, 10);

    // Reusable 4-buffer scratch pool shared across morphological closing, guided filtering,
    // and neutral-protection grid passes (eliminating 30+ transient Vec<f32> allocations).
    let mut grid_pool = GridScratchPool::new(grid_n);

    // Separable symmetric morphological closing: dilate (removes dark ink) then erode by the
    // same radius (restores cast-shadow step edges without bright overshoot halos).
    let mut bg_closed = vec![0.0f32; grid_n];
    separable_extrema_filter_into(
        &bg_down,
        &mut grid_pool.b0,
        &mut grid_pool.b1,
        bw,
        bh,
        close_r,
        true,
    );
    separable_extrema_filter_into(
        &grid_pool.b0,
        &mut bg_closed,
        &mut grid_pool.b1,
        bw,
        bh,
        close_r,
        false,
    );

    // Edge-preserving Guided Filter on the closed illumination surface:
    // smooths residual ink ripples while preserving sharp cast-shadow step edges.
    let guide_r = (bw / 32).clamp(3, 12);
    let bg_smooth = guided_filter_self(&bg_closed, bw, bh, guide_r, 24.0, &mut grid_pool);

    // Compute neutral dark-region, full-bleed header/sidebar, and monochrome photo protection
    // weights on the bw x bh grid.
    let neutral_protect = compute_neutral_protection(
        &bg_closed,
        &bg_down,
        &bg_min,
        rgba_ref,
        w,
        h,
        bw,
        bh,
        scale,
        paper_l,
        srgb_lut,
        &mut grid_pool,
    );
    drop(grid_pool);
    drop(bg_down);
    drop(bg_min);
    drop(bg_closed);

    let colored_paper_w = paper_ref.colored_paper_w;
    let target_l = 97.5f32 * (1.0 - colored_paper_w) + paper_l.clamp(55.0, 96.0) * colored_paper_w;
    let inv_w = (bw - 1) as f32 / (w - 1).max(1) as f32;
    let inv_h = (bh - 1) as f32 / (h - 1).max(1) as f32;
    let row_stride = w * 4;

    // Precompute per-column horizontal grid interpolation indices and weights once per page.
    let mut col_interp = Vec::with_capacity(w);
    for x in 0..w {
        let fx = x as f32 * inv_w;
        let bx0 = (fx as usize).min(bw - 1);
        let bx1 = (bx0 + 1).min(bw - 1);
        col_interp.push(ColInterp {
            bx0: bx0 as u16,
            bx1: bx1 as u16,
            wx: fx - bx0 as f32,
        });
    }

    let ctx = CleanPixelCtx {
        w,
        #[cfg(not(target_arch = "wasm32"))]
        h,
        bw,
        bh,
        inv_h,
        s,
        paper_l,
        target_l,
        paper_a: paper_ref.paper_a,
        paper_b: paper_ref.paper_b,
        paper_c2: paper_ref.paper_a * paper_ref.paper_a + paper_ref.paper_b * paper_ref.paper_b,
        cast_a: paper_ref.cast_a,
        cast_b: paper_ref.cast_b,
        colored_paper_w,
        has_neutral_bg,
        bg_smooth: &bg_smooth,
        neutral_protect: &neutral_protect,
        col_interp: &col_interp,
        srgb_lut,
    };

    let total_bytes = h * row_stride;
    let slice = &mut rgba[..total_bytes];

    // Skip luma histogram accumulation entirely when the downstream filter is Original.
    if matches!(filter, ScanFilterKind::Original) {
        run_clean_pixel_pass::<false>(slice, &ctx);
        None
    } else {
        run_clean_pixel_pass::<true>(slice, &ctx)
    }
}

struct GridScratchPool {
    b0: Vec<f32>,
    b1: Vec<f32>,
    b2: Vec<f32>,
    b3: Vec<f32>,
}

impl GridScratchPool {
    fn new(len: usize) -> Self {
        Self {
            b0: vec![0.0f32; len],
            b1: vec![0.0f32; len],
            b2: vec![0.0f32; len],
            b3: vec![0.0f32; len],
        }
    }
}

struct CleanPixelCtx<'a> {
    w: usize,
    #[cfg(not(target_arch = "wasm32"))]
    h: usize,
    bw: usize,
    bh: usize,
    inv_h: f32,
    s: f32,
    paper_l: f32,
    target_l: f32,
    paper_a: f32,
    paper_b: f32,
    paper_c2: f32,
    cast_a: f32,
    cast_b: f32,
    colored_paper_w: f32,
    has_neutral_bg: bool,
    bg_smooth: &'a [f32],
    neutral_protect: &'a [f32],
    col_interp: &'a [ColInterp],
    srgb_lut: &'a [f32; 256],
}

/// Branchless degree-4 polynomial ramp approximating `1.0 - (sqrt(rel_c2) - 8.0) / 14.0`
/// on `[64.0, 484.0]`, exact at both endpoints (`1.0` for `<= 64`, `0.0` for `>= 484`),
/// with max error `< 0.0026` and zero `sqrt` calls.
#[inline(always)]
fn chroma_protect_fast(rel_c2: f32) -> f32 {
    let u = ((rel_c2 - 64.0) * (1.0 / 420.0)).clamp(0.0, 1.0);
    let p = (((0.41477076f32 * u - 1.2293726) * u + 1.5580631) * u - 1.7403802) * u + 0.99749806;
    let clamped = p.clamp(0.0, 1.0);
    let hi = if rel_c2 >= 484.0 { 0.0 } else { clamped };
    if rel_c2 <= 64.0 {
        1.0
    } else {
        hi
    }
}

/// Branchless degree-4 polynomial ramp approximating `1.0 - (sqrt(post_c2) - 4.0) / 6.0`
/// on `[16.0, 100.0]`, exact at both endpoints (`1.0` for `<= 16`, `0.0` for `>= 100`),
/// with max error `< 0.0017` and zero `sqrt` calls.
#[inline(always)]
fn near_neutral_fast(post_c2: f32) -> f32 {
    let u = ((post_c2 - 16.0) * (1.0 / 84.0)).clamp(0.0, 1.0);
    let p =
        (((0.33223067f32 * u - 1.007_040_7) * u + 1.3371844) * u - 1.660_240_4) * u + 0.998_310_9;
    let clamped = p.clamp(0.0, 1.0);
    let hi = if post_c2 >= 100.0 { 0.0 } else { clamped };
    if post_c2 <= 16.0 {
        1.0
    } else {
        hi
    }
}

#[inline(always)]
fn finish_lab_pixel_branchless(
    orig_l: f32,
    orig_a: f32,
    orig_b: f32,
    norm_l: f32,
    chroma_protect: f32,
    cool_shadow_on_warm: bool,
    ctx: &CleanPixelCtx<'_>,
) -> (u8, u8, u8) {
    // Softly snap near-white background grain to crisp paper white (only on low-chroma
    // white paper, never on intentional colored/pastel paper).
    let white_snap_w = chroma_protect * (1.0 - ctx.colored_paper_w);
    let snap_push = ((norm_l - 88.5) * (1.0 / 11.5)).clamp(0.0, 1.0) * white_snap_w;
    let snap_mask = f32::from(u8::from(white_snap_w > 0.2));
    let norm_l = norm_l + (99.5 - norm_l) * snap_push * 0.85 * snap_mask;

    let final_l = orig_l + (norm_l - orig_l) * ctx.s;

    // Background neutralization weight: 1.0 on white paper background with subtle ambient
    // cast, 0.0 on saturated ink/stamps and on intentional colored/pastel paper (cast=0).
    let luma_bg_w = ((final_l - 76.0) * (1.0 / 18.0)).clamp(0.0, 1.0);
    let wb_weight = luma_bg_w * chroma_protect * ctx.s;
    let pull = 1.0 - 0.65 * luma_bg_w * ctx.s;
    let cool_mask = f32::from(u8::from(cool_shadow_on_warm & (ctx.colored_paper_w < 0.5)));
    let inv_cool = 1.0 - cool_mask;
    let mut final_a = (orig_a * pull) * cool_mask + (orig_a - ctx.cast_a * wb_weight) * inv_cool;
    let mut final_b = (orig_b * pull) * cool_mask + (orig_b - ctx.cast_b * wb_weight) * inv_cool;

    // Under a multiplicative shadow `k`, CIE LAB `(L* + 16, a*, b*)` all scale by `k^(1/3)`.
    // Scale `(a*, b*)` proportionally with luminance lift on shadowed chromatic ink/paper.
    let chroma_lift_w = (1.0 - chroma_protect).max(ctx.colored_paper_w);
    let lab_gain = ((final_l + 16.0) / (orig_l.max(0.0) + 16.0)).clamp(1.0, 1.75);
    let ab_mask = f32::from(u8::from(
        (orig_l > 4.0) & (final_l > orig_l + 0.5) & (chroma_lift_w > 0.01),
    ));
    let ab_scale = 1.0 + (lab_gain - 1.0) * chroma_lift_w * ab_mask;
    final_a *= ab_scale;
    final_b *= ab_scale;

    // Gentle desaturation for very bright near-white paper grain only when genuinely
    // near-neutral and not colored/pastel paper.
    let post_c2 = final_a * final_a + final_b * final_b;
    let near_neutral_w = near_neutral_fast(post_c2) * (1.0 - ctx.colored_paper_w);
    let desat_mask = f32::from(u8::from(
        (chroma_protect > 0.25) & (ctx.colored_paper_w < 0.99) & (near_neutral_w > 0.01),
    ));
    let desat = 1.0
        - ((final_l - 92.0) * (1.0 / 8.0)).clamp(0.0, 1.0)
            * 0.65
            * chroma_protect
            * near_neutral_w
            * ctx.s
            * desat_mask;
    final_a *= desat;
    final_b *= desat;

    lab_to_rgb_fast(final_l, final_a, final_b)
}

/// Evaluates 8 non-edge pixels in struct-of-arrays (SoA) form without scalar branches so LLVM
/// auto-vectorizes the RGB -> LAB -> clean -> sRGB pipeline across 8 lanes.
#[inline(always)]
fn eval_clean_pixels_fast_8(
    rl: &[f32; 8],
    gl: &[f32; 8],
    bl: &[f32; 8],
    scale_l: &[f32; 8],
    ctx: &CleanPixelCtx<'_>,
) -> ([u8; 8], [u8; 8], [u8; 8]) {
    let mut cx = [0.0f32; 8];
    let mut cy = [0.0f32; 8];
    let mut cz = [0.0f32; 8];
    for i in 0..8 {
        cx[i] = (rl[i] * 0.4124564 + gl[i] * 0.3575761 + bl[i] * 0.1804375) * (1.0 / 0.95047);
        cy[i] = rl[i] * 0.2126729 + gl[i] * 0.7151522 + bl[i] * 0.0721750;
        cz[i] = (rl[i] * 0.0193339 + gl[i] * 0.119192 + bl[i] * 0.9503041) * (1.0 / 1.08883);
    }

    let mut fx = [0.0f32; 8];
    let mut fy = [0.0f32; 8];
    let mut fz = [0.0f32; 8];
    for i in 0..8 {
        fx[i] = lab_f_fast(cx[i]);
        fy[i] = lab_f_fast(cy[i]);
        fz[i] = lab_f_fast(cz[i]);
    }

    let mut final_l = [0.0f32; 8];
    let mut final_a = [0.0f32; 8];
    let mut final_b = [0.0f32; 8];
    let paper_a = ctx.paper_a;
    let paper_b = ctx.paper_b;
    let paper_c2 = ctx.paper_c2;
    let cast_a = ctx.cast_a;
    let cast_b = ctx.cast_b;
    let colored_paper_w = ctx.colored_paper_w;
    let inv_colored = 1.0 - colored_paper_w;
    let allow_cool = (paper_c2 > 49.0) & (colored_paper_w < 0.5);
    let allow_desat = colored_paper_w < 0.99;
    let s = ctx.s;

    for i in 0..8 {
        let orig_l = 116.0 * fy[i] - 16.0;
        let orig_a = 500.0 * (fx[i] - fy[i]);
        let orig_b = 200.0 * (fy[i] - fz[i]);

        let rel_a = orig_a - paper_a;
        let rel_b = orig_b - paper_b;
        let orig_c2 = orig_a * orig_a + orig_b * orig_b;
        let cool_shadow = (paper_c2 > 49.0)
            & (orig_c2 < 16.0 * 16.0)
            & ((orig_a * paper_a + orig_b * paper_b) <= paper_c2);
        let rel_c2 = if cool_shadow {
            0.0
        } else {
            rel_a * rel_a + rel_b * rel_b
        };
        let chroma_protect = chroma_protect_fast(rel_c2);
        let base_norm_l = (orig_l * scale_l[i]).clamp(0.0, 100.0);

        let white_snap_w = chroma_protect * inv_colored;
        let snap_push = ((base_norm_l - 88.5) * (1.0 / 11.5)).clamp(0.0, 1.0) * white_snap_w;
        let snap_mask = f32::from(u8::from(white_snap_w > 0.2));
        let norm_l = base_norm_l + (99.5 - base_norm_l) * snap_push * 0.85 * snap_mask;

        let fl = orig_l + (norm_l - orig_l) * s;

        let luma_bg_w = ((fl - 76.0) * (1.0 / 18.0)).clamp(0.0, 1.0);
        let wb_weight = luma_bg_w * chroma_protect * s;
        let pull = 1.0 - 0.65 * luma_bg_w * s;
        let cool_mask = f32::from(u8::from(cool_shadow & allow_cool));
        let inv_cool = 1.0 - cool_mask;
        let mut fa = (orig_a * pull) * cool_mask + (orig_a - cast_a * wb_weight) * inv_cool;
        let mut fb = (orig_b * pull) * cool_mask + (orig_b - cast_b * wb_weight) * inv_cool;

        let chroma_lift_w = (1.0 - chroma_protect).max(colored_paper_w);
        let lab_gain = ((fl + 16.0) / (orig_l.max(0.0) + 16.0)).clamp(1.0, 1.75);
        let ab_mask = f32::from(u8::from(
            (orig_l > 4.0) & (fl > orig_l + 0.5) & (chroma_lift_w > 0.01),
        ));
        let ab_scale = 1.0 + (lab_gain - 1.0) * chroma_lift_w * ab_mask;
        fa *= ab_scale;
        fb *= ab_scale;

        let post_c2 = fa * fa + fb * fb;
        let near_neutral_w = near_neutral_fast(post_c2) * inv_colored;
        let desat_mask = f32::from(u8::from(
            (chroma_protect > 0.25) & allow_desat & (near_neutral_w > 0.01),
        ));
        let desat = 1.0
            - ((fl - 92.0) * (1.0 / 8.0)).clamp(0.0, 1.0)
                * 0.65
                * chroma_protect
                * near_neutral_w
                * s
                * desat_mask;
        final_l[i] = fl;
        final_a[i] = fa * desat;
        final_b[i] = fb * desat;
    }

    let mut out_rl = [0.0f32; 8];
    let mut out_gl = [0.0f32; 8];
    let mut out_bl = [0.0f32; 8];
    for i in 0..8 {
        let ofy = (final_l[i] + 16.0) * (1.0 / 116.0);
        let ofx = ofy + final_a[i] * (1.0 / 500.0);
        let ofz = ofy - final_b[i] * (1.0 / 200.0);

        let ox = lab_f_inv(ofx) * 0.95047;
        let oy = lab_f_inv(ofy);
        let oz = lab_f_inv(ofz) * 1.08883;

        out_rl[i] = ox * 3.2404542 - oy * 1.5371385 - oz * 0.4985314;
        out_gl[i] = -ox * 0.969266 + oy * 1.8760108 + oz * 0.0415560;
        out_bl[i] = ox * 0.0556434 - oy * 0.2040259 + oz * 1.0572252;
    }

    let mut out_r = [0u8; 8];
    let mut out_g = [0u8; 8];
    let mut out_b = [0u8; 8];
    for i in 0..8 {
        out_r[i] = linear_to_srgb_fast(out_rl[i]);
        out_g[i] = linear_to_srgb_fast(out_gl[i]);
        out_b[i] = linear_to_srgb_fast(out_bl[i]);
    }
    (out_r, out_g, out_b)
}

#[inline(always)]
fn eval_clean_pixel_fast(
    rl: f32,
    gl: f32,
    bl: f32,
    scale_l: f32,
    ctx: &CleanPixelCtx<'_>,
) -> (u8, u8, u8) {
    let cx = (rl * 0.4124564 + gl * 0.3575761 + bl * 0.1804375) * (1.0 / 0.95047);
    let cy = rl * 0.2126729 + gl * 0.7151522 + bl * 0.0721750;
    let cz = (rl * 0.0193339 + gl * 0.119192 + bl * 0.9503041) * (1.0 / 1.08883);

    let lab_fx = lab_f_fast(cx);
    let lab_fy = lab_f_fast(cy);
    let lab_fz = lab_f_fast(cz);

    let orig_l = 116.0 * lab_fy - 16.0;
    let orig_a = 500.0 * (lab_fx - lab_fy);
    let orig_b = 200.0 * (lab_fy - lab_fz);

    let rel_a = orig_a - ctx.paper_a;
    let rel_b = orig_b - ctx.paper_b;
    let orig_c2 = orig_a * orig_a + orig_b * orig_b;
    let cool_shadow_on_warm = ctx.paper_c2 > 49.0
        && orig_c2 < 16.0 * 16.0
        && (orig_a * ctx.paper_a + orig_b * ctx.paper_b) <= ctx.paper_c2;
    let rel_c2 = if cool_shadow_on_warm {
        0.0
    } else {
        rel_a * rel_a + rel_b * rel_b
    };
    let chroma_protect = chroma_protect_fast(rel_c2);
    let norm_l = (orig_l * scale_l).clamp(0.0, 100.0);

    finish_lab_pixel_branchless(
        orig_l,
        orig_a,
        orig_b,
        norm_l,
        chroma_protect,
        cool_shadow_on_warm,
        ctx,
    )
}

#[allow(clippy::too_many_arguments)]
#[inline(always)]
fn eval_clean_pixel_general(
    rl: f32,
    gl: f32,
    bl: f32,
    bx0: usize,
    bx1: usize,
    wx: f32,
    wy: f32,
    bg_row0: usize,
    bg_row1: usize,
    row_bg: &[f32; 480],
    row_np: &[f32; 480],
    row_scale: &[f32; 480],
    row_is_edge: &[bool; 480],
    ctx: &CleanPixelCtx<'_>,
) -> (u8, u8, u8) {
    let cx = (rl * 0.4124564 + gl * 0.3575761 + bl * 0.1804375) * (1.0 / 0.95047);
    let cy = rl * 0.2126729 + gl * 0.7151522 + bl * 0.0721750;
    let cz = (rl * 0.0193339 + gl * 0.119192 + bl * 0.9503041) * (1.0 / 1.08883);

    let lab_fx = lab_f_fast(cx);
    let lab_fy = lab_f_fast(cy);
    let lab_fz = lab_f_fast(cz);

    let orig_l = 116.0 * lab_fy - 16.0;
    let orig_a = 500.0 * (lab_fx - lab_fy);
    let orig_b = 200.0 * (lab_fy - lab_fz);

    let rel_a = orig_a - ctx.paper_a;
    let rel_b = orig_b - ctx.paper_b;
    let orig_c2 = orig_a * orig_a + orig_b * orig_b;
    let cool_shadow_on_warm = ctx.paper_c2 > 49.0
        && orig_c2 < 16.0 * 16.0
        && (orig_a * ctx.paper_a + orig_b * ctx.paper_b) <= ctx.paper_c2;
    let rel_c2 = if cool_shadow_on_warm {
        0.0
    } else {
        rel_a * rel_a + rel_b * rel_b
    };
    let chroma_protect = chroma_protect_fast(rel_c2);

    let norm_l = if ctx.has_neutral_bg && !row_is_edge[bx0] {
        let scale_l = row_scale[bx0] + (row_scale[bx1] - row_scale[bx0]) * wx;
        (orig_l * scale_l).clamp(0.0, 100.0)
    } else {
        let local_bg = if row_is_edge[bx0] {
            // Edge-aware 2x2 upsampling across sharp shadow step boundaries prevents
            // sub-block bilinear blending from creating a 1-2 px dark seam.
            let b00 = ctx.bg_smooth[bg_row0 + bx0];
            let b10 = ctx.bg_smooth[bg_row0 + bx1];
            let b01 = ctx.bg_smooth[bg_row1 + bx0];
            let b11 = ctx.bg_smooth[bg_row1 + bx1];
            let inv_s2 = 1.0 / (12.0 * 12.0);
            let w00 = (1.0 - wx) * (1.0 - wy) / (1.0 + (orig_l - b00) * (orig_l - b00) * inv_s2);
            let w10 = wx * (1.0 - wy) / (1.0 + (orig_l - b10) * (orig_l - b10) * inv_s2);
            let w01 = (1.0 - wx) * wy / (1.0 + (orig_l - b01) * (orig_l - b01) * inv_s2);
            let w11 = wx * wy / (1.0 + (orig_l - b11) * (orig_l - b11) * inv_s2);
            let wsum = (w00 + w10 + w01 + w11).max(1e-6);
            ((b00 * w00 + b10 * w10 + b01 * w01 + b11 * w11) / wsum).max(18.0)
        } else {
            (row_bg[bx0] + (row_bg[bx1] - row_bg[bx0]) * wx).max(18.0)
        };

        let neutral_p = (row_np[bx0] + (row_np[bx1] - row_np[bx0]) * wx).clamp(0.0, 1.0);
        let bg_follow = if ctx.has_neutral_bg {
            1.0 - neutral_p
        } else {
            chroma_protect.min(1.0 - neutral_p)
        };
        let effective_bg = local_bg * bg_follow + local_bg.max(ctx.paper_l) * (1.0 - bg_follow);
        (orig_l / effective_bg.max(18.0) * ctx.target_l).clamp(0.0, 100.0)
    };

    finish_lab_pixel_branchless(
        orig_l,
        orig_a,
        orig_b,
        norm_l,
        chroma_protect,
        cool_shadow_on_warm,
        ctx,
    )
}

#[inline(always)]
fn luma_bin_u8(r: u8, g: u8, b: u8) -> usize {
    (((r as u32 * 77 + g as u32 * 150 + b as u32 * 29) >> 8) as usize).min(255)
}

fn process_clean_chunk<const COLLECT_HIST: bool>(
    y_start: usize,
    chunk: &mut [u8],
    ctx: &CleanPixelCtx<'_>,
    local_hist: &mut [u64; 256],
) {
    let row_stride = ctx.w * 4;
    let bw = ctx.bw;
    let bh = ctx.bh;
    let mut row_bg = [0.0f32; 480];
    let mut row_np = [0.0f32; 480];
    let mut row_scale = [0.0f32; 480];
    let mut row_is_edge = [false; 480];
    let mut row_has_edge = false;
    let mut prev_by0 = usize::MAX;

    // 4-way unrolled partial histograms break store-to-load forwarding stalls on repeated bins
    // (such as bright paper white) when `COLLECT_HIST` is enabled.
    let mut h0 = [0u64; 256];
    let mut h1 = [0u64; 256];
    let mut h2 = [0u64; 256];
    let mut h3 = [0u64; 256];

    for (local_y, row_buf) in chunk.chunks_exact_mut(row_stride).enumerate() {
        let y = y_start + local_y;
        let fy = y as f32 * ctx.inv_h;
        let by0 = (fy as usize).min(bh - 1);
        let by1 = (by0 + 1).min(bh - 1);
        let wy = fy - by0 as f32;
        let bg_row0 = by0 * bw;
        let bg_row1 = by1 * bw;

        for bx in 0..bw {
            let i0 = bg_row0 + bx;
            let i1 = bg_row1 + bx;
            let b0 = ctx.bg_smooth[i0];
            let bg_val = b0 + (ctx.bg_smooth[i1] - b0) * wy;
            row_bg[bx] = bg_val;
            let n0 = ctx.neutral_protect[i0];
            let np_val = n0 + (ctx.neutral_protect[i1] - n0) * wy;
            row_np[bx] = np_val;
            if ctx.has_neutral_bg {
                let bg_c = bg_val.max(18.0);
                let np_c = np_val.clamp(0.0, 1.0);
                let eff_bg = bg_c * (1.0 - np_c) + bg_c.max(ctx.paper_l) * np_c;
                row_scale[bx] = ctx.target_l / eff_bg.max(18.0);
            }
        }
        // Recompute `row_is_edge` only when the illumination grid row `by0` transitions.
        if by0 != prev_by0 {
            prev_by0 = by0;
            row_has_edge = false;
            for bx in 0..bw {
                let bx1 = (bx + 1).min(bw - 1);
                let b00 = ctx.bg_smooth[bg_row0 + bx];
                let b10 = ctx.bg_smooth[bg_row0 + bx1];
                let b01 = ctx.bg_smooth[bg_row1 + bx];
                let b11 = ctx.bg_smooth[bg_row1 + bx1];
                let min_b = b00.min(b10).min(b01).min(b11);
                let max_b = b00.max(b10).max(b01).max(b11);
                let is_e = max_b - min_b > 8.0;
                row_is_edge[bx] = is_e;
                row_has_edge |= is_e;
            }
        }

        let (px_blocks, px_tail) = row_buf.as_chunks_mut::<32>();
        let (ci_blocks, ci_tail) = ctx.col_interp.as_chunks::<8>();

        if ctx.has_neutral_bg && !row_has_edge {
            // Fast SIMD-friendly 8-pixel SoA block path (all cells in this row are non-edge).
            for (block, ci_blk) in px_blocks.iter_mut().zip(ci_blocks.iter()) {
                let mut rl = [0.0f32; 8];
                let mut gl = [0.0f32; 8];
                let mut bl = [0.0f32; 8];
                let mut sc = [0.0f32; 8];
                for i in 0..8 {
                    let off = i * 4;
                    rl[i] = ctx.srgb_lut[block[off] as usize];
                    gl[i] = ctx.srgb_lut[block[off + 1] as usize];
                    bl[i] = ctx.srgb_lut[block[off + 2] as usize];
                    let ci = ci_blk[i];
                    let s0 = row_scale[ci.bx0 as usize];
                    sc[i] = s0 + (row_scale[ci.bx1 as usize] - s0) * ci.wx;
                }
                let (out_r, out_g, out_b) = eval_clean_pixels_fast_8(&rl, &gl, &bl, &sc, ctx);
                for i in 0..8 {
                    let off = i * 4;
                    block[off] = out_r[i];
                    block[off + 1] = out_g[i];
                    block[off + 2] = out_b[i];
                }
                if COLLECT_HIST {
                    h0[luma_bin_u8(out_r[0], out_g[0], out_b[0])] += 1;
                    h1[luma_bin_u8(out_r[1], out_g[1], out_b[1])] += 1;
                    h2[luma_bin_u8(out_r[2], out_g[2], out_b[2])] += 1;
                    h3[luma_bin_u8(out_r[3], out_g[3], out_b[3])] += 1;
                    h0[luma_bin_u8(out_r[4], out_g[4], out_b[4])] += 1;
                    h1[luma_bin_u8(out_r[5], out_g[5], out_b[5])] += 1;
                    h2[luma_bin_u8(out_r[6], out_g[6], out_b[6])] += 1;
                    h3[luma_bin_u8(out_r[7], out_g[7], out_b[7])] += 1;
                }
            }
            for (px, ci) in px_tail
                .as_chunks_mut::<4>()
                .0
                .iter_mut()
                .zip(ci_tail.iter())
            {
                let s0 = row_scale[ci.bx0 as usize];
                let scale_l = s0 + (row_scale[ci.bx1 as usize] - s0) * ci.wx;
                let (r, g, b) = eval_clean_pixel_fast(
                    ctx.srgb_lut[px[0] as usize],
                    ctx.srgb_lut[px[1] as usize],
                    ctx.srgb_lut[px[2] as usize],
                    scale_l,
                    ctx,
                );
                px[0] = r;
                px[1] = g;
                px[2] = b;
                if COLLECT_HIST {
                    h0[luma_bin_u8(r, g, b)] += 1;
                }
            }
        } else {
            // Row has at least one shadow boundary cell (or no neutral background): use the
            // fast 8-pixel SoA block whenever all 8 pixels are non-edge, and fall back to exact
            // edge-aware 2x2 upsampling on boundary blocks.
            for (block, ci_blk) in px_blocks.iter_mut().zip(ci_blocks.iter()) {
                let blk_fast = ctx.has_neutral_bg
                    && !row_is_edge[ci_blk[0].bx0 as usize]
                    && !row_is_edge[ci_blk[1].bx0 as usize]
                    && !row_is_edge[ci_blk[2].bx0 as usize]
                    && !row_is_edge[ci_blk[3].bx0 as usize]
                    && !row_is_edge[ci_blk[4].bx0 as usize]
                    && !row_is_edge[ci_blk[5].bx0 as usize]
                    && !row_is_edge[ci_blk[6].bx0 as usize]
                    && !row_is_edge[ci_blk[7].bx0 as usize];
                let mut out_r = [0u8; 8];
                let mut out_g = [0u8; 8];
                let mut out_b = [0u8; 8];
                if blk_fast {
                    let mut rl = [0.0f32; 8];
                    let mut gl = [0.0f32; 8];
                    let mut bl = [0.0f32; 8];
                    let mut sc = [0.0f32; 8];
                    for i in 0..8 {
                        let off = i * 4;
                        rl[i] = ctx.srgb_lut[block[off] as usize];
                        gl[i] = ctx.srgb_lut[block[off + 1] as usize];
                        bl[i] = ctx.srgb_lut[block[off + 2] as usize];
                        let ci = ci_blk[i];
                        let s0 = row_scale[ci.bx0 as usize];
                        sc[i] = s0 + (row_scale[ci.bx1 as usize] - s0) * ci.wx;
                    }
                    let (er, eg, eb) = eval_clean_pixels_fast_8(&rl, &gl, &bl, &sc, ctx);
                    out_r = er;
                    out_g = eg;
                    out_b = eb;
                } else {
                    for i in 0..8 {
                        let off = i * 4;
                        let ci = ci_blk[i];
                        let (r, g, b) = eval_clean_pixel_general(
                            ctx.srgb_lut[block[off] as usize],
                            ctx.srgb_lut[block[off + 1] as usize],
                            ctx.srgb_lut[block[off + 2] as usize],
                            ci.bx0 as usize,
                            ci.bx1 as usize,
                            ci.wx,
                            wy,
                            bg_row0,
                            bg_row1,
                            &row_bg,
                            &row_np,
                            &row_scale,
                            &row_is_edge,
                            ctx,
                        );
                        out_r[i] = r;
                        out_g[i] = g;
                        out_b[i] = b;
                    }
                }
                for i in 0..8 {
                    let off = i * 4;
                    block[off] = out_r[i];
                    block[off + 1] = out_g[i];
                    block[off + 2] = out_b[i];
                }
                if COLLECT_HIST {
                    h0[luma_bin_u8(out_r[0], out_g[0], out_b[0])] += 1;
                    h1[luma_bin_u8(out_r[1], out_g[1], out_b[1])] += 1;
                    h2[luma_bin_u8(out_r[2], out_g[2], out_b[2])] += 1;
                    h3[luma_bin_u8(out_r[3], out_g[3], out_b[3])] += 1;
                    h0[luma_bin_u8(out_r[4], out_g[4], out_b[4])] += 1;
                    h1[luma_bin_u8(out_r[5], out_g[5], out_b[5])] += 1;
                    h2[luma_bin_u8(out_r[6], out_g[6], out_b[6])] += 1;
                    h3[luma_bin_u8(out_r[7], out_g[7], out_b[7])] += 1;
                }
            }
            for (px, ci) in px_tail
                .as_chunks_mut::<4>()
                .0
                .iter_mut()
                .zip(ci_tail.iter())
            {
                let (r, g, b) = eval_clean_pixel_general(
                    ctx.srgb_lut[px[0] as usize],
                    ctx.srgb_lut[px[1] as usize],
                    ctx.srgb_lut[px[2] as usize],
                    ci.bx0 as usize,
                    ci.bx1 as usize,
                    ci.wx,
                    wy,
                    bg_row0,
                    bg_row1,
                    &row_bg,
                    &row_np,
                    &row_scale,
                    &row_is_edge,
                    ctx,
                );
                px[0] = r;
                px[1] = g;
                px[2] = b;
                if COLLECT_HIST {
                    h0[luma_bin_u8(r, g, b)] += 1;
                }
            }
        }
    }

    if COLLECT_HIST {
        for i in 0..256 {
            local_hist[i] += h0[i] + h1[i] + h2[i] + h3[i];
        }
    }
}

fn run_clean_pixel_pass<const COLLECT_HIST: bool>(
    slice: &mut [u8],
    ctx: &CleanPixelCtx<'_>,
) -> Option<[u64; 256]> {
    let mut hist = [0u64; 256];

    #[cfg(not(target_arch = "wasm32"))]
    {
        let row_stride = ctx.w * 4;
        let workers = crate::scanner::scanner_worker_count(ctx.h, 64);
        if workers > 1 {
            let rows_per_chunk = ctx.h.div_ceil(workers);
            let bytes_per_chunk = rows_per_chunk * row_stride;
            if COLLECT_HIST {
                let mut partials = vec![[0u64; 256]; workers];
                let tasks: Vec<_> = slice
                    .chunks_mut(bytes_per_chunk)
                    .zip(partials.iter_mut())
                    .enumerate()
                    .map(|(chunk_idx, (chunk, slot))| {
                        let y_start = chunk_idx * rows_per_chunk;
                        move || process_clean_chunk::<true>(y_start, chunk, ctx, slot)
                    })
                    .collect();
                crate::scanner::run_scanner_tasks(tasks);
                for p in &partials {
                    for i in 0..256 {
                        hist[i] += p[i];
                    }
                }
                return Some(hist);
            } else {
                let tasks: Vec<_> = slice
                    .chunks_mut(bytes_per_chunk)
                    .enumerate()
                    .map(|(chunk_idx, chunk)| {
                        let y_start = chunk_idx * rows_per_chunk;
                        move || {
                            let mut unused = [0u64; 256];
                            process_clean_chunk::<false>(y_start, chunk, ctx, &mut unused);
                        }
                    })
                    .collect();
                crate::scanner::run_scanner_tasks(tasks);
                return None;
            }
        }
    }

    process_clean_chunk::<COLLECT_HIST>(0, slice, ctx, &mut hist);
    if COLLECT_HIST {
        Some(hist)
    } else {
        None
    }
}

#[derive(Clone, Copy)]
struct ColInterp {
    bx0: u16,
    bx1: u16,
    wx: f32,
}

fn for_each_f32_row_chunk_mut<F>(
    buf: &mut [f32],
    rows: usize,
    row_width: usize,
    min_rows_per_worker: usize,
    f: F,
) where
    F: Fn(usize, &mut [f32]) + Sync,
{
    #[cfg(not(target_arch = "wasm32"))]
    {
        let workers = crate::scanner::scanner_worker_count(rows, min_rows_per_worker);
        if workers > 1 {
            let rows_per_chunk = rows.div_ceil(workers);
            let elems_per_chunk = rows_per_chunk * row_width;
            let f_ref = &f;
            let tasks: Vec<_> = buf
                .chunks_mut(elems_per_chunk)
                .enumerate()
                .map(|(chunk_idx, chunk)| {
                    let y_start = chunk_idx * rows_per_chunk;
                    move || f_ref(y_start, chunk)
                })
                .collect();
            crate::scanner::run_scanner_tasks(tasks);
            return;
        }
    }
    #[cfg(target_arch = "wasm32")]
    let _ = (rows, row_width, min_rows_per_worker);

    f(0, buf);
}

#[inline]
fn rgb_to_l_with_lut(r: u8, g: u8, b: u8, srgb_lut: &[f32; 256]) -> f32 {
    let y = srgb_lut[r as usize] * 0.2126729
        + srgb_lut[g as usize] * 0.7151522
        + srgb_lut[b as usize] * 0.0721750;
    116.0 * lab_f_fast(y) - 16.0
}

/// Fills chromatic grid cells (colored stamps, logos, banners) with the surrounding non-chromatic
/// paper luminance via wave-averaged multi-source BFS. Returns `false` only if every cell in the
/// grid is chromatic.
fn fill_chromatic_bg_cells(
    bg_down: &mut [f32],
    is_chroma_cell: &[bool],
    bw: usize,
    bh: usize,
) -> bool {
    let n = bw * bh;
    if n == 0 {
        return false;
    }

    let mut has_chroma = false;
    let mut has_neutral = false;
    for &c in is_chroma_cell {
        if c {
            has_chroma = true;
        } else {
            has_neutral = true;
        }
    }
    if !has_neutral {
        return false;
    }
    if !has_chroma {
        return true;
    }

    let mut filled = vec![false; n];
    let mut frontier = Vec::new();
    for i in 0..n {
        if !is_chroma_cell[i] {
            filled[i] = true;
        }
    }

    // Seed initial frontier with chromatic cells adjacent to at least one non-chromatic cell.
    let mut queued = vec![false; n];
    for by in 0..bh {
        let row = by * bw;
        for bx in 0..bw {
            let idx = row + bx;
            if filled[idx] {
                continue;
            }
            let touches_neutral = (bx > 0 && filled[idx - 1])
                || (bx + 1 < bw && filled[idx + 1])
                || (by > 0 && filled[idx - bw])
                || (by + 1 < bh && filled[idx + bw]);
            if touches_neutral {
                queued[idx] = true;
                frontier.push(idx);
            }
        }
    }

    let mut next_frontier = Vec::new();
    let mut wave_vals = Vec::new();
    while !frontier.is_empty() {
        wave_vals.clear();
        wave_vals.reserve(frontier.len());
        for &idx in &frontier {
            let bx = idx % bw;
            let by = idx / bw;
            let mut sum = 0.0f32;
            let mut cnt = 0usize;
            if bx > 0 && filled[idx - 1] {
                sum += bg_down[idx - 1];
                cnt += 1;
            }
            if bx + 1 < bw && filled[idx + 1] {
                sum += bg_down[idx + 1];
                cnt += 1;
            }
            if by > 0 && filled[idx - bw] {
                sum += bg_down[idx - bw];
                cnt += 1;
            }
            if by + 1 < bh && filled[idx + bw] {
                sum += bg_down[idx + bw];
                cnt += 1;
            }
            wave_vals.push(if cnt > 0 {
                sum / cnt as f32
            } else {
                bg_down[idx]
            });
        }

        next_frontier.clear();
        for (&idx, &val) in frontier.iter().zip(wave_vals.iter()) {
            bg_down[idx] = val;
            filled[idx] = true;
        }
        for &idx in &frontier {
            let bx = idx % bw;
            let by = idx / bw;
            if bx > 0 {
                let ni = idx - 1;
                if !filled[ni] && !queued[ni] {
                    queued[ni] = true;
                    next_frontier.push(ni);
                }
            }
            if bx + 1 < bw {
                let ni = idx + 1;
                if !filled[ni] && !queued[ni] {
                    queued[ni] = true;
                    next_frontier.push(ni);
                }
            }
            if by > 0 {
                let ni = idx - bw;
                if !filled[ni] && !queued[ni] {
                    queued[ni] = true;
                    next_frontier.push(ni);
                }
            }
            if by + 1 < bh {
                let ni = idx + bw;
                if !filled[ni] && !queued[ni] {
                    queued[ni] = true;
                    next_frontier.push(ni);
                }
            }
        }
        std::mem::swap(&mut frontier, &mut next_frontier);
    }

    true
}

/// Estimates typical dark text stroke width in pixels by sampling horizontal dark runs
/// across the central 60% of the page.
fn estimate_stroke_width(rgba: &[u8], w: usize, h: usize, srgb_lut: &[f32; 256]) -> usize {
    let y_start = h / 5;
    let y_end = (h * 4) / 5;
    let x_start = w / 8;
    let x_end = (w * 7) / 8;
    let step_y = ((y_end - y_start) / 24).max(1);

    let mut runs = Vec::with_capacity(256);
    let mut row_l = vec![0.0f32; x_end.saturating_sub(x_start)];
    let mut y = y_start;
    while y < y_end {
        let row = y * w * 4;
        // Compute L* once for the sampled row slice
        let mut row_sum = 0.0f32;
        let mut cnt = 0usize;
        for (i, x) in (x_start..x_end).enumerate() {
            let off = row + x * 4;
            let l = rgb_to_l_with_lut(rgba[off], rgba[off + 1], rgba[off + 2], srgb_lut);
            row_l[i] = l;
            if i % 2 == 0 {
                row_sum += l;
                cnt += 1;
            }
        }
        let thresh = if cnt > 0 {
            (row_sum / cnt as f32) * 0.78
        } else {
            60.0
        };

        let mut run = 0usize;
        for &l in &row_l {
            if l < thresh {
                run += 1;
            } else if run > 0 {
                if run <= (w / 20).max(12) {
                    runs.push(run);
                }
                run = 0;
            }
        }
        y += step_y;
    }

    if runs.len() < 8 {
        return (w / 140).clamp(2, 10);
    }
    runs.sort_unstable();
    // 75th percentile captures bold text strokes without being skewed by images/bars
    let p75 = runs[(runs.len() * 3) / 4];
    p75.clamp(2, (w / 30).max(4))
}

struct PaperReference {
    paper_a: f32,
    paper_b: f32,
    cast_a: f32,
    cast_b: f32,
    paper_l: f32,
    colored_paper_w: f32,
    is_dark_bg: bool,
}

/// Classifies whether a page's top-luminance chromaticity `(l_p70, med_a, med_b)` represents
/// intentional colored paper (`1.0`) or a neutral white/board surface under ambient lighting
/// (`0.0`), taking filter intent into account.
pub(crate) fn classify_colored_paper_weight(
    l_p70: f32,
    med_a: f32,
    med_b: f32,
    filter: ScanFilterKind,
) -> f32 {
    if filter == ScanFilterKind::Whiteboard {
        // Whiteboard mode expects a white board surface under indoor cool/warm lighting
        // (fluorescent, daylight, or tungsten) along the neutral lighting axis.
        let a_excess = ((med_a.abs() - 6.0) / 3.0).clamp(0.0, 1.0);
        let b_excess = if med_b >= 0.0 {
            ((med_b - 28.0) / 6.0).clamp(0.0, 1.0)
        } else {
            ((-med_b - 18.0) / 6.0).clamp(0.0, 1.0)
        };
        return a_excess.max(b_excess);
    }

    // Natural ambient lighting casts on white paper lie near the Planckian locus:
    // small `|a*|` (<= 6.5) and moderate warm (`b* <= 24.0`) or cool daylight/fluorescent casts.
    // Low-`|a*|` (`<= 4.5`) cool lighting extends down to `b* = -9.0` on bright sheets (`L* >= 88`)
    // and down to `b* = -12.0` on dimmer sheets (`L* <= 82`), cleanly separating mild cool indoor
    // lighting from bright or saturated pastel-blue paper forms, pastel pink/green (`|a*| >= 9`),
    // and yellow legal pads (`b* >= 28`).
    let a_excess = ((med_a.abs() - 6.5) / 2.5).clamp(0.0, 1.0);
    let b_excess = if med_b >= 0.0 {
        ((med_b - 24.0) / 4.0).clamp(0.0, 1.0)
    } else {
        let low_a_w = 1.0 - ((med_a.abs() - 4.5) / 2.0).clamp(0.0, 1.0);
        let dim_w = 1.0 - ((l_p70 - 82.0) / 6.0).clamp(0.0, 1.0);
        let cool_b_limit = 6.5 + low_a_w * (2.5 + 3.0 * dim_w);
        let ramp = 2.5 + 0.5 * dim_w;
        ((-med_b - cool_b_limit) / ramp).clamp(0.0, 1.0)
    };
    // Medium-value warm stock (kraft, tan, parchment: L* < 78, positive a* and b*) is intentional
    // colored paper, whereas warm indoor lighting on bright white paper (L* >= 80) remains neutral.
    let medium_stock_w = 1.0 - ((l_p70 - 75.0) / 5.0).clamp(0.0, 1.0);
    let warm_stock_a = ((med_a - 2.5) / 3.0).clamp(0.0, 1.0);
    let warm_stock_b = ((med_b - 15.0) / 5.0).clamp(0.0, 1.0);
    let kraft_w = medium_stock_w * warm_stock_a * warm_stock_b;
    a_excess.max(b_excess).max(kraft_w)
}

/// Estimates the global paper chromaticity `(paper_a, paper_b)`, subtle ambient lighting cast
/// `(cast_a, cast_b)`, and reference paper `L*` by sampling pixels in the top luminance
/// quartile. Only ambient lighting casts on white paper (or whiteboards in `Whiteboard` mode)
/// are neutralized; intentional yellow legal pads and pastel pink/blue/green forms retain chroma.
fn estimate_paper_reference(
    rgba: &[u8],
    w: usize,
    h: usize,
    srgb_lut: &[f32; 256],
    filter: ScanFilterKind,
) -> PaperReference {
    let default_ref = PaperReference {
        paper_a: 0.0,
        paper_b: 0.0,
        cast_a: 0.0,
        cast_b: 0.0,
        paper_l: 90.0,
        colored_paper_w: 0.0,
        is_dark_bg: false,
    };
    let step_x = (w / 48).max(1);
    let step_y = (h / 48).max(1);
    let mut samples = Vec::with_capacity(2500);
    let mut l_samples = Vec::with_capacity(2500);
    let mut y = 0;
    while y < h {
        let row = y * w * 4;
        let mut x = 0;
        while x < w {
            let off = row + x * 4;
            let l = rgb_to_l_with_lut(rgba[off], rgba[off + 1], rgba[off + 2], srgb_lut);
            samples.push((l, off));
            l_samples.push(l);
            x += step_x;
        }
        y += step_y;
    }
    if l_samples.len() < 16 {
        return default_ref;
    }
    l_samples.sort_by(|u, v| u.total_cmp(v));
    let n = l_samples.len();
    let l_p10 = l_samples[n / 10];
    let l_p50 = l_samples[n / 2];
    let l_p70 = l_samples[(n * 7) / 10];
    let l_p98 = l_samples[(n * 98) / 100];

    let has_bright_fg = l_p98 > l_p50 + 18.0;
    let dark_uniform = l_p70 < 38.0 && (l_p70 - l_p10) < 12.0;
    let is_dark_bg = l_p50 < 45.0 && l_p70 < 52.0 && (has_bright_fg || dark_uniform);

    let mut a_vals = Vec::with_capacity(1024);
    let mut b_vals = Vec::with_capacity(1024);
    for &(l, off) in &samples {
        if l >= l_p70 {
            let fy = (l + 16.0) * (1.0 / 116.0);
            let (a, b) = rgb_to_ab_fast(rgba[off], rgba[off + 1], rgba[off + 2], fy, srgb_lut);
            a_vals.push(a);
            b_vals.push(b);
        }
    }
    if a_vals.len() < 8 {
        return PaperReference {
            is_dark_bg,
            ..default_ref
        };
    }
    a_vals.sort_by(|u, v| u.total_cmp(v));
    b_vals.sort_by(|u, v| u.total_cmp(v));
    let med_a = a_vals[a_vals.len() / 2];
    let med_b = b_vals[b_vals.len() / 2];

    let colored_paper_w = classify_colored_paper_weight(l_p70, med_a, med_b, filter);
    let cast_scale = 1.0 - colored_paper_w;

    PaperReference {
        paper_a: med_a,
        paper_b: med_b,
        cast_a: med_a * cast_scale,
        cast_b: med_b * cast_scale,
        paper_l: l_p70.max(50.0),
        colored_paper_w,
        is_dark_bg,
    }
}

/// Computes a `[0.0, 1.0]` protection weight on the `bw x bh` illumination grid for neutral
/// (low-chroma) graphics that must not be washed out to paper white:
/// 1. Enclosed dark basins in `bg_closed` that lie below `paper_l` and do not connect to the
///    page border (e.g. monochrome photos, dark shaded boxes, icons).
/// 2. Border-connected printed dark headers, footers, and gray sidebars — distinguished from
///    smooth/irregular cast shadows by enclosed bright/inverted text, uniform sharp-edged
///    rectangular geometry, and full-bleed band proportions.
/// 3. High-variance 2D neutral photo patches in `bg_closed`, using morphological opening on the
///    variance response so 1D cast-shadow step edges are completely rejected.
#[allow(clippy::too_many_arguments)]
fn compute_neutral_protection(
    bg_closed: &[f32],
    bg_down: &[f32],
    bg_min: &[f32],
    rgba: &[u8],
    w: usize,
    h: usize,
    bw: usize,
    bh: usize,
    scale: usize,
    paper_l: f32,
    srgb_lut: &[f32; 256],
    pool: &mut GridScratchPool,
) -> Vec<f32> {
    let n = bw * bh;
    if n == 0 {
        return Vec::new();
    }

    // 1. Identify dark basins below `paper_l` connected to the page border.
    let dark_thresh = (paper_l - 8.0).max(20.0);
    let mut border_connected = vec![false; n];
    let mut queue = std::collections::VecDeque::new();

    for bx in 0..bw {
        let top = bx;
        if bg_closed[top] < dark_thresh && !border_connected[top] {
            border_connected[top] = true;
            queue.push_back(top);
        }
        let bot = (bh - 1) * bw + bx;
        if bg_closed[bot] < dark_thresh && !border_connected[bot] {
            border_connected[bot] = true;
            queue.push_back(bot);
        }
    }
    for by in 1..bh.saturating_sub(1) {
        let left = by * bw;
        if bg_closed[left] < dark_thresh && !border_connected[left] {
            border_connected[left] = true;
            queue.push_back(left);
        }
        let right = by * bw + (bw - 1);
        if bg_closed[right] < dark_thresh && !border_connected[right] {
            border_connected[right] = true;
            queue.push_back(right);
        }
    }

    while let Some(idx) = queue.pop_front() {
        let bx = idx % bw;
        let by = idx / bw;
        if bx > 0 {
            let ni = idx - 1;
            if !border_connected[ni] && bg_closed[ni] < dark_thresh {
                border_connected[ni] = true;
                queue.push_back(ni);
            }
        }
        if bx + 1 < bw {
            let ni = idx + 1;
            if !border_connected[ni] && bg_closed[ni] < dark_thresh {
                border_connected[ni] = true;
                queue.push_back(ni);
            }
        }
        if by > 0 {
            let ni = idx - bw;
            if !border_connected[ni] && bg_closed[ni] < dark_thresh {
                border_connected[ni] = true;
                queue.push_back(ni);
            }
        }
        if by + 1 < bh {
            let ni = idx + bw;
            if !border_connected[ni] && bg_closed[ni] < dark_thresh {
                border_connected[ni] = true;
                queue.push_back(ni);
            }
        }
    }

    // Segment border-connected dark cells into luminance-coherent sub-components so touching
    // printed regions of different tones (e.g., a dark charcoal header above a medium-gray
    // sidebar) are evaluated independently without leaking smooth shadow gradients into
    // `enclosed_w`.
    let mut sub_comp = vec![0u32; n];
    let mut next_comp_id = 1u32;
    let mut border_comps: Vec<ExtractedComponent> = Vec::new();

    for seed in 0..n {
        if !border_connected[seed] || sub_comp[seed] != 0 {
            continue;
        }
        let seed_l = bg_closed[seed];
        let comp = extract_dark_component(
            seed,
            bw,
            bh,
            &mut sub_comp,
            &mut next_comp_id,
            &mut queue,
            |cur, ni| {
                border_connected[ni]
                    && (bg_closed[ni] - bg_closed[cur]).abs() < 10.0
                    && (bg_closed[ni] - seed_l).abs() < 16.0
            },
        );
        if comp.cells.len() >= 8 {
            border_comps.push(comp);
        }
    }

    // Extract each non-border interior dark basin as a single 4-connected region so smooth
    // multi-tone monochrome photos are not shattered into thin bands, and evaluate each whole
    // basin along its outer boundary against bright paper.
    let mut interior_comps: Vec<ExtractedComponent> = Vec::new();
    for seed in 0..n {
        if border_connected[seed] || bg_closed[seed] >= dark_thresh || sub_comp[seed] != 0 {
            continue;
        }
        let comp = extract_dark_component(
            seed,
            bw,
            bh,
            &mut sub_comp,
            &mut next_comp_id,
            &mut queue,
            |_cur, ni| !border_connected[ni] && bg_closed[ni] < dark_thresh,
        );
        if comp.cells.len() >= 8 {
            interior_comps.push(comp);
        }
    }

    // Classify extracted border and interior components (every check on `sub_comp` only tests
    // `== comp.comp_id`, so all components are independent and safe to classify in parallel).
    let mut border_accepted = vec![false; border_comps.len()];
    let mut interior_accepted = vec![false; interior_comps.len()];

    #[cfg(not(target_arch = "wasm32"))]
    {
        let total_comps = border_comps.len() + interior_comps.len();
        if total_comps > 1 {
            let sub_comp_ref: &[u32] = &sub_comp;
            let border_workers =
                crate::scanner::scanner_worker_count(border_comps.len(), 1).min(border_comps.len());
            if border_workers > 1 {
                let chunk_len = border_comps.len().div_ceil(border_workers);
                let tasks: Vec<_> = border_comps
                    .chunks(chunk_len)
                    .zip(border_accepted.chunks_mut(chunk_len))
                    .map(|(comps_slice, flags_slice)| {
                        move || {
                            for (comp, accepted) in comps_slice.iter().zip(flags_slice.iter_mut()) {
                                *accepted = is_printed_border_region(
                                    bg_closed,
                                    bg_min,
                                    rgba,
                                    w,
                                    h,
                                    scale,
                                    srgb_lut,
                                    sub_comp_ref,
                                    comp,
                                    bw,
                                    bh,
                                    paper_l,
                                    dark_thresh,
                                );
                            }
                        }
                    })
                    .collect();
                crate::scanner::run_scanner_tasks(tasks);
            } else {
                for (comp, accepted) in border_comps.iter().zip(border_accepted.iter_mut()) {
                    *accepted = is_printed_border_region(
                        bg_closed,
                        bg_min,
                        rgba,
                        w,
                        h,
                        scale,
                        srgb_lut,
                        sub_comp_ref,
                        comp,
                        bw,
                        bh,
                        paper_l,
                        dark_thresh,
                    );
                }
            }

            let interior_workers = crate::scanner::scanner_worker_count(interior_comps.len(), 1)
                .min(interior_comps.len());
            if interior_workers > 1 {
                let chunk_len = interior_comps.len().div_ceil(interior_workers);
                let tasks: Vec<_> = interior_comps
                    .chunks(chunk_len)
                    .zip(interior_accepted.chunks_mut(chunk_len))
                    .map(|(comps_slice, flags_slice)| {
                        move || {
                            for (comp, accepted) in comps_slice.iter().zip(flags_slice.iter_mut()) {
                                *accepted = is_printed_interior_region(
                                    bg_closed,
                                    rgba,
                                    w,
                                    h,
                                    scale,
                                    srgb_lut,
                                    sub_comp_ref,
                                    comp,
                                    bw,
                                    bh,
                                    paper_l,
                                    dark_thresh,
                                );
                            }
                        }
                    })
                    .collect();
                crate::scanner::run_scanner_tasks(tasks);
            } else {
                for (comp, accepted) in interior_comps.iter().zip(interior_accepted.iter_mut()) {
                    *accepted = is_printed_interior_region(
                        bg_closed,
                        rgba,
                        w,
                        h,
                        scale,
                        srgb_lut,
                        sub_comp_ref,
                        comp,
                        bw,
                        bh,
                        paper_l,
                        dark_thresh,
                    );
                }
            }
        } else {
            for (comp, accepted) in border_comps.iter().zip(border_accepted.iter_mut()) {
                *accepted = is_printed_border_region(
                    bg_closed,
                    bg_min,
                    rgba,
                    w,
                    h,
                    scale,
                    srgb_lut,
                    &sub_comp,
                    comp,
                    bw,
                    bh,
                    paper_l,
                    dark_thresh,
                );
            }
            for (comp, accepted) in interior_comps.iter().zip(interior_accepted.iter_mut()) {
                *accepted = is_printed_interior_region(
                    bg_closed,
                    rgba,
                    w,
                    h,
                    scale,
                    srgb_lut,
                    &sub_comp,
                    comp,
                    bw,
                    bh,
                    paper_l,
                    dark_thresh,
                );
            }
        }
    }

    #[cfg(target_arch = "wasm32")]
    {
        for (comp, accepted) in border_comps.iter().zip(border_accepted.iter_mut()) {
            *accepted = is_printed_border_region(
                bg_closed,
                bg_min,
                rgba,
                w,
                h,
                scale,
                srgb_lut,
                &sub_comp,
                comp,
                bw,
                bh,
                paper_l,
                dark_thresh,
            );
        }
        for (comp, accepted) in interior_comps.iter().zip(interior_accepted.iter_mut()) {
            *accepted = is_printed_interior_region(
                bg_closed,
                rgba,
                w,
                h,
                scale,
                srgb_lut,
                &sub_comp,
                comp,
                bw,
                bh,
                paper_l,
                dark_thresh,
            );
        }
    }

    let mut protected_border = vec![false; n];
    for (comp, &accepted) in border_comps.iter().zip(&border_accepted) {
        if accepted {
            for &idx in &comp.cells {
                protected_border[idx] = true;
            }
        }
    }
    let mut protected_interior = vec![false; n];
    for (comp, &accepted) in interior_comps.iter().zip(&interior_accepted) {
        if accepted {
            for &idx in &comp.cells {
                protected_interior[idx] = true;
            }
        }
    }

    let mut enclosed_w = vec![0.0f32; n];
    for i in 0..n {
        if bg_closed[i] < dark_thresh && (protected_interior[i] || protected_border[i]) {
            enclosed_w[i] = ((paper_l - bg_closed[i] - 4.0) / 10.0).clamp(0.0, 1.0);
        }
    }
    drop(protected_interior);
    drop(protected_border);
    drop(border_connected);
    drop(queue);

    // 2. Detect high-variance 2D neutral photo patches on `bg_closed`, supplemented with
    // pre-closing block luminance contrast (after radius-1 closing to strip 1-cell text strokes)
    // so textured photo interiors flattened by `close_r` are not dropped by radius-3 erosion.
    // A radius-2 variance window produces a <=4-cell strip on any 1D cast-shadow step edge;
    // eroding by radius 3 (7x7 window) eliminates 1D shadow edges at any angle while preserving
    // 2D textured photo interiors.
    // All 10 grid passes reuse the 4-buffer `GridScratchPool` with zero transient allocations.
    separable_box_mean_and_sq_into(
        bg_closed,
        &mut pool.b0,
        &mut pool.b1,
        &mut pool.b2,
        &mut pool.b3,
        bw,
        bh,
        2,
    );
    for i in 0..n {
        let m = pool.b0[i];
        let var = (pool.b1[i] - m * m).max(0.0);
        pool.b0[i] = ((var - 25.0) / 50.0).clamp(0.0, 1.0);
    }

    // `pool.b0` now holds `closed_resp`; compute `pre_closed` into `pool.b3` via `pool.b1`/`pool.b2`.
    separable_extrema_filter_into(bg_down, &mut pool.b1, &mut pool.b2, bw, bh, 1, true);
    separable_extrema_filter_into(&pool.b1, &mut pool.b3, &mut pool.b2, bw, bh, 1, false);

    // Compute `pre_mean_l` into `pool.b1`, square `pool.b3` in-place, then `pre_mean_ll` into `pool.b3`.
    separable_box_mean_into(&pool.b3, &mut pool.b1, &mut pool.b2, bw, bh, 2);
    for v in &mut pool.b3 {
        *v *= *v;
    }
    separable_box_mean_in_place(&mut pool.b3, &mut pool.b2, bw, bh, 2);

    // Combine `closed_resp` (`pool.b0`) and `pre_resp` into `pool.b0` (`var_resp`).
    for i in 0..n {
        let pm = pool.b1[i];
        let pre_var = (pool.b3[i] - pm * pm).max(0.0);
        let pre_resp = ((pre_var - 36.0) / 60.0).clamp(0.0, 1.0);
        pool.b0[i] = pool.b0[i].max(pre_resp);
    }

    // Morphological opening (erode 3 -> dilate 3) on `var_resp`: `b0 -> b1 -> b3`.
    separable_extrema_filter_into(&pool.b0, &mut pool.b1, &mut pool.b2, bw, bh, 3, false);
    separable_extrema_filter_into(&pool.b1, &mut pool.b3, &mut pool.b2, bw, bh, 3, true);

    for i in 0..n {
        enclosed_w[i] = enclosed_w[i].max(pool.b3[i]);
    }

    // Slightly expand by 1 grid cell and soften so box edges transition cleanly without bright rims;
    // on surrounding bright paper (`local_bg >= paper_l`), flooring to `paper_l` is a no-op.
    separable_extrema_filter_into(&enclosed_w, &mut pool.b0, &mut pool.b2, bw, bh, 1, true);
    separable_box_mean_into(&pool.b0, &mut enclosed_w, &mut pool.b2, bw, bh, 1);
    enclosed_w
}

struct ExtractedComponent {
    comp_id: u32,
    cells: Vec<usize>,
    min_x: usize,
    max_x: usize,
    min_y: usize,
    max_y: usize,
}

/// Runs a 4-connected BFS flood-fill from `seed`, labeling visited cells in `sub_comp` with a
/// sequentially allocated `comp_id` and tracking the component's cell list and bounding box.
fn extract_dark_component(
    seed: usize,
    bw: usize,
    bh: usize,
    sub_comp: &mut [u32],
    next_comp_id: &mut u32,
    queue: &mut std::collections::VecDeque<usize>,
    mut can_visit: impl FnMut(usize, usize) -> bool,
) -> ExtractedComponent {
    let comp_id = *next_comp_id;
    *next_comp_id += 1;

    sub_comp[seed] = comp_id;
    queue.push_back(seed);
    let mut cells = Vec::new();
    let mut min_x = bw;
    let mut max_x = 0usize;
    let mut min_y = bh;
    let mut max_y = 0usize;

    while let Some(idx) = queue.pop_front() {
        cells.push(idx);
        let bx = idx % bw;
        let by = idx / bw;
        min_x = min_x.min(bx);
        max_x = max_x.max(bx);
        min_y = min_y.min(by);
        max_y = max_y.max(by);

        let mut try_push = |ni: usize| {
            if sub_comp[ni] == 0 && can_visit(idx, ni) {
                sub_comp[ni] = comp_id;
                queue.push_back(ni);
            }
        };

        if bx > 0 {
            try_push(idx - 1);
        }
        if bx + 1 < bw {
            try_push(idx + 1);
        }
        if by > 0 {
            try_push(idx - bw);
        }
        if by + 1 < bh {
            try_push(idx + bw);
        }
    }

    ExtractedComponent {
        comp_id,
        cells,
        min_x,
        max_x,
        min_y,
        max_y,
    }
}

struct DarkComponentMetrics {
    comp_area_frac: f32,
    w_frac: f32,
    h_frac: f32,
    mean_l: f32,
    std_l: f32,
    sharp_edge_ratio: f32,
    local_sharp_edge_ratio: f32,
    enclosed_bright_count: usize,
    effective_fill_ratio: f32,
}

#[allow(clippy::too_many_arguments)]
fn analyze_dark_component(
    bg_closed: &[f32],
    sub_comp: &[u32],
    comp_id: u32,
    cells: &[usize],
    min_x: usize,
    max_x: usize,
    min_y: usize,
    max_y: usize,
    bw: usize,
    bh: usize,
    paper_l: f32,
    dark_thresh: f32,
) -> Option<DarkComponentMetrics> {
    if cells.len() < 8 {
        return None;
    }
    let box_w = max_x - min_x + 1;
    let box_h = max_y - min_y + 1;
    let box_area = box_w * box_h;
    let total_area = (bw * bh).max(1) as f32;
    let comp_area_frac = cells.len() as f32 / total_area;
    let w_frac = box_w as f32 / bw.max(1) as f32;
    let h_frac = box_h as f32 / bh.max(1) as f32;

    // Never protect a region covering nearly half or more of the page.
    if comp_area_frac > 0.45 {
        return None;
    }

    // Compute luminance mean and standard deviation inside the component.
    let mut sum = 0.0f64;
    let mut sum_sq = 0.0f64;
    for &idx in cells {
        let v = bg_closed[idx] as f64;
        sum += v;
        sum_sq += v * v;
    }
    let cnt_f = cells.len() as f64;
    let mean_l = (sum / cnt_f) as f32;
    let var_l = (sum_sq / cnt_f - (mean_l as f64) * (mean_l as f64)).max(0.0);
    let std_l = (var_l as f32).sqrt();

    let expected_jump = (paper_l - mean_l).max(10.0);

    // Measure interior boundary sharpness: for cells of this component adjacent to bright paper
    // (`bg_closed >= dark_thresh`), compare luminance 2 cells inside vs 2 cells outside along the
    // outward normal. Printed graphics have a sharp step edge; cast shadows have a gradual penumbra.
    let mut boundary_edges = 0usize;
    let mut sharp_edges = 0usize;
    let mut local_sharp_edges = 0usize;
    let dirs: [(isize, isize); 4] = [(-1, 0), (1, 0), (0, -1), (0, 1)];
    for &idx in cells {
        let bx = (idx % bw) as isize;
        let by = (idx / bw) as isize;
        let l_edge_in = bg_closed[idx];
        for &(dx, dy) in &dirs {
            let nx = bx + dx;
            let ny = by + dy;
            if nx < 0 || ny < 0 || nx >= bw as isize || ny >= bh as isize {
                continue;
            }
            let nidx = ny as usize * bw + nx as usize;
            if sub_comp[nidx] == comp_id || bg_closed[nidx] < dark_thresh {
                continue;
            }
            boundary_edges += 1;
            let ix = (bx - dx).clamp(0, (bw - 1) as isize) as usize;
            let iy = (by - dy).clamp(0, (bh - 1) as isize) as usize;
            let ox = (nx + dx).clamp(0, (bw - 1) as isize) as usize;
            let oy = (ny + dy).clamp(0, (bh - 1) as isize) as usize;
            let l_in = bg_closed[iy * bw + ix];
            let l_edge_out = bg_closed[nidx];
            let l_out = bg_closed[oy * bw + ox];
            let jump = l_out - l_in;
            let step1 = l_edge_out - l_edge_in;
            if jump >= expected_jump * 0.60 {
                sharp_edges += 1;
                local_sharp_edges += 1;
            } else if jump >= 10.0 && l_out >= paper_l - 5.0 && step1 >= 6.0 && step1 >= jump * 0.45
            {
                local_sharp_edges += 1;
            }
        }
    }
    if boundary_edges == 0 {
        return None;
    }
    let sharp_edge_ratio = sharp_edges as f32 / boundary_edges as f32;
    let local_sharp_edge_ratio = local_sharp_edges as f32 / boundary_edges as f32;

    // Count bright cells inside the bounding box that are flanked on opposite sides by this
    // component (inverted white title text or logos inside a dark header/sidebar/box).
    let bright_thresh = mean_l + 22.0;
    let mut row_min_x = vec![usize::MAX; box_h];
    let mut row_max_x = vec![0usize; box_h];
    let mut col_min_y = vec![usize::MAX; box_w];
    let mut col_max_y = vec![0usize; box_w];
    for &idx in cells {
        let bx = idx % bw;
        let by = idx / bw;
        let ry = by - min_y;
        let rx = bx - min_x;
        row_min_x[ry] = row_min_x[ry].min(bx);
        row_max_x[ry] = row_max_x[ry].max(bx);
        col_min_y[rx] = col_min_y[rx].min(by);
        col_max_y[rx] = col_max_y[rx].max(by);
    }

    let mut enclosed_bright_count = 0usize;
    for by in min_y..=max_y {
        let ry = by - min_y;
        let row = by * bw;
        for bx in min_x..=max_x {
            let idx = row + bx;
            if sub_comp[idx] == comp_id {
                continue;
            }
            if bg_closed[idx] > bright_thresh {
                let rx = bx - min_x;
                let flanked_h = row_min_x[ry] < bx && bx < row_max_x[ry];
                let flanked_v = col_min_y[rx] < by && by < col_max_y[rx];
                if flanked_h || flanked_v {
                    enclosed_bright_count += 1;
                }
            }
        }
    }

    let effective_fill_ratio =
        (cells.len() + enclosed_bright_count) as f32 / box_area.max(1) as f32;

    Some(DarkComponentMetrics {
        comp_area_frac,
        w_frac,
        h_frac,
        mean_l,
        std_l,
        sharp_edge_ratio,
        local_sharp_edge_ratio,
        enclosed_bright_count,
        effective_fill_ratio,
    })
}

/// Detects whether a border-connected dark component contains darker underlying ink strokes
/// (e.g., printed text inside a cast phone shadow) by comparing `bg_min` against `bg_closed`
/// on interior cells of the component.
#[allow(clippy::too_many_arguments)]
fn has_underlying_dark_ink(
    bg_closed: &[f32],
    bg_min: &[f32],
    sub_comp: &[u32],
    comp_id: u32,
    cells: &[usize],
    bw: usize,
    bh: usize,
    mean_l: f32,
) -> bool {
    let mut interior_cells = 0usize;
    let mut dark_ink_cells = 0usize;
    for &idx in cells {
        let bx = idx % bw;
        let by = idx / bw;
        // Skip cells on the component's outer boundary to avoid edge-blending artifacts.
        let is_interior = (bx == 0 || sub_comp[idx - 1] == comp_id)
            && (bx + 1 == bw || sub_comp[idx + 1] == comp_id)
            && (by == 0 || sub_comp[idx - bw] == comp_id)
            && (by + 1 == bh || sub_comp[idx + bw] == comp_id);
        if !is_interior {
            continue;
        }
        interior_cells += 1;
        if bg_closed[idx] - bg_min[idx] >= 10.0 && bg_min[idx] < mean_l - 8.0 {
            dark_ink_cells += 1;
        }
    }
    dark_ink_cells >= 4 && (dark_ink_cells as f32 / interior_cells.max(1) as f32) >= 0.015
}

/// Estimates the median full-resolution 12%–88% transition width (in pixels) along the outer
/// paper-facing boundary of a dark component. Crisp printed banners/boxes/photos typically yield
/// ~0.7–1.8 px, whereas 4px+ cast-shadow penumbras yield >= 2.4 px. Returns `f32::INFINITY` if
/// no sharp paper-reaching transition is found across sampled boundary profiles.
#[allow(clippy::too_many_arguments)]
fn measure_boundary_penumbra_px(
    bg_closed: &[f32],
    rgba: &[u8],
    w: usize,
    h: usize,
    scale: usize,
    srgb_lut: &[f32; 256],
    sub_comp: &[u32],
    comp_id: u32,
    cells: &[usize],
    bw: usize,
    bh: usize,
    paper_l: f32,
    dark_thresh: f32,
) -> f32 {
    let dirs: [(isize, isize); 4] = [(-1, 0), (1, 0), (0, -1), (0, 1)];
    let mut edges: Vec<(usize, usize, isize, isize)> = Vec::new();
    for &idx in cells {
        let bx = idx % bw;
        let by = idx / bw;
        for &(dx, dy) in &dirs {
            let nx = bx as isize + dx;
            let ny = by as isize + dy;
            if nx < 0 || ny < 0 || nx >= bw as isize || ny >= bh as isize {
                continue;
            }
            let nidx = ny as usize * bw + nx as usize;
            if sub_comp[nidx] == comp_id || bg_closed[nidx] < dark_thresh {
                continue;
            }
            edges.push((bx, by, dx, dy));
        }
    }
    if edges.is_empty() {
        return f32::INFINITY;
    }

    let max_samples = 64usize;
    let step = (edges.len() / max_samples).max(1);
    let half = (2 * scale + 4).clamp(6, 16) as isize;
    let prof_len = (2 * half + 1) as usize;
    let mut prof = [0.0f32; 33];
    let mut widths: Vec<f32> = Vec::with_capacity(max_samples);

    let w_max = (w - 1) as isize;
    let h_max = (h - 1) as isize;

    for &(bx, by, dx, dy) in edges.iter().step_by(step).take(max_samples) {
        let cx = if dx > 0 {
            ((bx + 1) * w / bw) as isize
        } else if dx < 0 {
            (bx * w / bw) as isize
        } else {
            ((bx * w + (bx + 1) * w) / (2 * bw)) as isize
        };
        let cy = if dy > 0 {
            ((by + 1) * h / bh) as isize
        } else if dy < 0 {
            (by * h / bh) as isize
        } else {
            ((by * h + (by + 1) * h) / (2 * bh)) as isize
        };

        for (k, slot) in prof[..prof_len].iter_mut().enumerate() {
            let offset = k as isize - half;
            let px = (cx + dx * offset).clamp(0, w_max) as usize;
            let py = (cy + dy * offset).clamp(0, h_max) as usize;
            let off = (py * w + px) * 4;
            *slot = rgb_to_l_with_lut(rgba[off], rgba[off + 1], rgba[off + 2], srgb_lut);
        }

        // Use local max of the inner/outer endpoints so an isolated dark text stroke does not
        // corrupt the shadowed-paper or lit-paper reference level.
        let l_in = prof[0].max(prof[1]).max(prof[2]);
        let l_out = prof[prof_len - 1]
            .max(prof[prof_len - 2])
            .max(prof[prof_len - 3]);
        let jump = l_out - l_in;
        if jump < 6.0 || l_out < paper_l - 8.0 {
            continue;
        }
        let lo = l_in + jump * 0.12;
        let hi = l_out - jump * 0.12;

        let Some(i_hi) = prof[..prof_len].iter().position(|&v| v >= hi) else {
            continue;
        };
        if i_hi == 0 {
            continue;
        }
        let Some(i_lo) = (0..i_hi).rev().find(|&i| prof[i] <= lo) else {
            continue;
        };

        // Sub-pixel linear interpolation of the 12% and 88% crossing points.
        let t_lo = if i_lo + 1 < prof_len && (prof[i_lo + 1] - prof[i_lo]).abs() > 1e-4 {
            ((lo - prof[i_lo]) / (prof[i_lo + 1] - prof[i_lo])).clamp(0.0, 1.0)
        } else {
            0.0
        };
        let t_hi = if (prof[i_hi] - prof[i_hi - 1]).abs() > 1e-4 {
            ((hi - prof[i_hi - 1]) / (prof[i_hi] - prof[i_hi - 1])).clamp(0.0, 1.0)
        } else {
            1.0
        };
        let x_lo = i_lo as f32 + t_lo;
        let x_hi = (i_hi - 1) as f32 + t_hi;
        if x_hi >= x_lo {
            widths.push(x_hi - x_lo);
        }
    }

    if widths.is_empty() {
        return f32::INFINITY;
    }
    widths.sort_by(|a, b| a.total_cmp(b));
    widths[widths.len() / 2]
}

enum CommonRegionCheck {
    Reject,
    Accept,
    Inspect(DarkComponentMetrics),
}

/// Shared prologue for border and interior dark-region classifiers: computes
/// `DarkComponentMetrics` once and immediately accepts Case A inverted-text regions.
fn classify_dark_component_common(
    bg_closed: &[f32],
    sub_comp: &[u32],
    comp: &ExtractedComponent,
    bw: usize,
    bh: usize,
    paper_l: f32,
    dark_thresh: f32,
) -> CommonRegionCheck {
    let Some(m) = analyze_dark_component(
        bg_closed,
        sub_comp,
        comp.comp_id,
        &comp.cells,
        comp.min_x,
        comp.max_x,
        comp.min_y,
        comp.max_y,
        bw,
        bh,
        paper_l,
        dark_thresh,
    ) else {
        return CommonRegionCheck::Reject;
    };

    // Case A: Dark region containing bright/inverted text (cast shadows on white paper never
    // contain enclosed bright white text).
    if m.enclosed_bright_count >= 2 && m.std_l < 6.0 && m.sharp_edge_ratio >= 0.50 {
        return CommonRegionCheck::Accept;
    }

    CommonRegionCheck::Inspect(m)
}

/// Returns `true` if a border-connected dark component in `bg_closed` looks like an intentional
/// printed dark header, footer, sidebar, or banner rather than a cast shadow.
#[allow(clippy::too_many_arguments)]
fn is_printed_border_region(
    bg_closed: &[f32],
    bg_min: &[f32],
    rgba: &[u8],
    w: usize,
    h: usize,
    scale: usize,
    srgb_lut: &[f32; 256],
    border_comp: &[u32],
    comp: &ExtractedComponent,
    bw: usize,
    bh: usize,
    paper_l: f32,
    dark_thresh: f32,
) -> bool {
    let m = match classify_dark_component_common(
        bg_closed,
        border_comp,
        comp,
        bw,
        bh,
        paper_l,
        dark_thresh,
    ) {
        CommonRegionCheck::Reject => return false,
        CommonRegionCheck::Accept => return true,
        CommonRegionCheck::Inspect(m) => m,
    };

    // Case B: Very dark, uniform, sharp-edged rectangular banner/header/box (e.g., luma <= ~100).
    // Reject if the region contains darker underlying ink strokes (printed text inside a dark
    // cast shadow) or shows a multi-pixel shadow penumbra at full resolution.
    if m.mean_l < 42.0
        && m.std_l < 4.5
        && m.sharp_edge_ratio >= 0.65
        && m.effective_fill_ratio >= 0.85
        && m.comp_area_frac <= 0.42
        && !has_underlying_dark_ink(
            bg_closed,
            bg_min,
            border_comp,
            comp.comp_id,
            &comp.cells,
            bw,
            bh,
            m.mean_l,
        )
    {
        let penumbra_px = measure_boundary_penumbra_px(
            bg_closed,
            rgba,
            w,
            h,
            scale,
            srgb_lut,
            border_comp,
            comp.comp_id,
            &comp.cells,
            bw,
            bh,
            paper_l,
            dark_thresh,
        );
        if penumbra_px < 2.2 {
            return true;
        }
    }

    // Case C: Full-bleed printed header, footer, or gray sidebar band touching opposite edges
    // with uniform interior and very crisp rectangular edge (excluding cast shadows).
    let is_header_or_footer = m.w_frac >= 0.85 && m.h_frac <= 0.35;
    let is_sidebar = m.h_frac >= 0.75 && m.w_frac <= 0.38;
    (is_header_or_footer || is_sidebar)
        && m.std_l < 3.2
        && m.sharp_edge_ratio >= 0.75
        && m.effective_fill_ratio >= 0.93
}

/// Returns `true` if a non-border interior dark basin in `bg_closed` looks like an intentional
/// printed graphic (shaded box, dark table, monochrome photo, stamp, icon, or inverted-text badge)
/// rather than an interior cast shadow or crease.
#[allow(clippy::too_many_arguments)]
fn is_printed_interior_region(
    bg_closed: &[f32],
    rgba: &[u8],
    w: usize,
    h: usize,
    scale: usize,
    srgb_lut: &[f32; 256],
    sub_comp: &[u32],
    comp: &ExtractedComponent,
    bw: usize,
    bh: usize,
    paper_l: f32,
    dark_thresh: f32,
) -> bool {
    let m = match classify_dark_component_common(
        bg_closed,
        sub_comp,
        comp,
        bw,
        bh,
        paper_l,
        dark_thresh,
    ) {
        CommonRegionCheck::Reject => return false,
        CommonRegionCheck::Accept => return true,
        CommonRegionCheck::Inspect(m) => m,
    };

    // Check whether the candidate passes any grid-level printed-graphic criteria before running
    // the lightweight full-resolution boundary penumbra check.
    let uniform_box = m.std_l < 5.5
        && m.sharp_edge_ratio >= 0.60
        && m.effective_fill_ratio >= 0.65
        && m.comp_area_frac <= 0.45;
    let compact_icon = m.comp_area_frac <= 0.08 && m.std_l < 6.0 && m.sharp_edge_ratio >= 0.65;
    let sharp_multitone = m.local_sharp_edge_ratio >= 0.65
        && m.effective_fill_ratio >= 0.65
        && m.comp_area_frac <= 0.45;

    if !(uniform_box || compact_icon || sharp_multitone) {
        return false;
    }

    let penumbra_px = measure_boundary_penumbra_px(
        bg_closed,
        rgba,
        w,
        h,
        scale,
        srgb_lut,
        sub_comp,
        comp.comp_id,
        &comp.cells,
        bw,
        bh,
        paper_l,
        dark_thresh,
    );
    penumbra_px < 2.6
}

#[inline]
fn grid_min_rows_per_worker(w: usize, h: usize) -> usize {
    // Avoid worker dispatch barrier overhead on small grids (< 65k cells), while still
    // parallelizing 300x400 medium grids (120k cells) and 450x600 full-page grids across
    // up to 4 workers.
    if w.saturating_mul(h) < 65_536 {
        h.max(1)
    } else {
        h.div_ceil(4).clamp(64, 150)
    }
}

/// O(1)-per-pixel separable sliding-window maximum (`is_max = true`) or minimum (`is_max = false`)
/// filter writing into preallocated `dst` and `tmp` scratch buffers.
fn separable_extrema_filter_into(
    src: &[f32],
    dst: &mut [f32],
    tmp: &mut [f32],
    w: usize,
    h: usize,
    radius: usize,
    is_max: bool,
) {
    let n = w * h;
    if radius == 0 || n == 0 {
        dst[..n].copy_from_slice(&src[..n]);
        return;
    }
    let min_rows = grid_min_rows_per_worker(w, h);

    // Horizontal pass: for small radii (<= 12), use a branchless sequential slice sweep that
    // auto-vectorizes with SIMD max/min and avoids per-row deque allocations and branches.
    if radius <= 12 {
        let run_horiz_small = |y_start: usize, tmp_chunk: &mut [f32]| {
            let win_len = 2 * radius + 1;
            for (local_y, drow) in tmp_chunk.chunks_exact_mut(w).enumerate() {
                let row = (y_start + local_y) * w;
                let srow = &src[row..row + w];
                if w <= win_len {
                    if is_max {
                        for (x, slot) in drow.iter_mut().enumerate() {
                            let x0 = x.saturating_sub(radius);
                            let x1 = (x + radius).min(w - 1);
                            let mut acc = srow[x0];
                            for &v in &srow[(x0 + 1)..=x1] {
                                if v > acc {
                                    acc = v;
                                }
                            }
                            *slot = acc;
                        }
                    } else {
                        for (x, slot) in drow.iter_mut().enumerate() {
                            let x0 = x.saturating_sub(radius);
                            let x1 = (x + radius).min(w - 1);
                            let mut acc = srow[x0];
                            for &v in &srow[(x0 + 1)..=x1] {
                                if v < acc {
                                    acc = v;
                                }
                            }
                            *slot = acc;
                        }
                    }
                    continue;
                }

                let interior_len = w - 2 * radius;
                if is_max {
                    // Left boundary: window is [0 ..= x + radius]
                    let mut acc = srow[0];
                    for &v in &srow[1..=radius] {
                        if v > acc {
                            acc = v;
                        }
                    }
                    drow[0] = acc;
                    for x in 1..radius {
                        let v = srow[x + radius];
                        if v > acc {
                            acc = v;
                        }
                        drow[x] = acc;
                    }

                    // Interior: sequential slice sweep across [0 .. 2 * radius]
                    let dst_mid = &mut drow[radius..w - radius];
                    dst_mid.copy_from_slice(&srow[..interior_len]);
                    for shift in 1..win_len {
                        let shifted = &srow[shift..shift + interior_len];
                        for x in 0..interior_len {
                            if shifted[x] > dst_mid[x] {
                                dst_mid[x] = shifted[x];
                            }
                        }
                    }

                    // Right boundary: window is [x - radius ..= w - 1]
                    let mut racc = srow[w - 1];
                    for &v in &srow[(w - 1 - radius)..(w - 1)] {
                        if v > racc {
                            racc = v;
                        }
                    }
                    drow[w - 1] = racc;
                    for k in 1..radius {
                        let x = w - 1 - k;
                        let v = srow[x - radius];
                        if v > racc {
                            racc = v;
                        }
                        drow[x] = racc;
                    }
                } else {
                    // Left boundary: window is [0 ..= x + radius]
                    let mut acc = srow[0];
                    for &v in &srow[1..=radius] {
                        if v < acc {
                            acc = v;
                        }
                    }
                    drow[0] = acc;
                    for x in 1..radius {
                        let v = srow[x + radius];
                        if v < acc {
                            acc = v;
                        }
                        drow[x] = acc;
                    }

                    // Interior: sequential slice sweep across [0 .. 2 * radius]
                    let dst_mid = &mut drow[radius..w - radius];
                    dst_mid.copy_from_slice(&srow[..interior_len]);
                    for shift in 1..win_len {
                        let shifted = &srow[shift..shift + interior_len];
                        for x in 0..interior_len {
                            if shifted[x] < dst_mid[x] {
                                dst_mid[x] = shifted[x];
                            }
                        }
                    }

                    // Right boundary: window is [x - radius ..= w - 1]
                    let mut racc = srow[w - 1];
                    for &v in &srow[(w - 1 - radius)..(w - 1)] {
                        if v < racc {
                            racc = v;
                        }
                    }
                    drow[w - 1] = racc;
                    for k in 1..radius {
                        let x = w - 1 - k;
                        let v = srow[x - radius];
                        if v < racc {
                            racc = v;
                        }
                        drow[x] = racc;
                    }
                }
            }
        };

        for_each_f32_row_chunk_mut(&mut tmp[..n], h, w, min_rows, run_horiz_small);
    } else {
        let run_horiz = |y_start: usize, tmp_chunk: &mut [f32]| {
            let mut deque: Vec<usize> = Vec::with_capacity(w);
            let pre = radius.min(w - 1);
            for (local_y, drow) in tmp_chunk.chunks_exact_mut(w).enumerate() {
                let row = (y_start + local_y) * w;
                let srow = &src[row..row + w];
                deque.clear();
                let mut head = 0usize;
                for x in 0..=pre {
                    let v = srow[x];
                    while deque.len() > head {
                        let back_v = srow[deque[deque.len() - 1]];
                        if (is_max && back_v <= v) || (!is_max && back_v >= v) {
                            deque.pop();
                        } else {
                            break;
                        }
                    }
                    deque.push(x);
                }
                for (x, slot) in drow.iter_mut().enumerate() {
                    let add_x = x + radius + 1;
                    if x > 0 && add_x - 1 < w {
                        let nx = add_x - 1;
                        let v = srow[nx];
                        while deque.len() > head {
                            let back_v = srow[deque[deque.len() - 1]];
                            if (is_max && back_v <= v) || (!is_max && back_v >= v) {
                                deque.pop();
                            } else {
                                break;
                            }
                        }
                        deque.push(nx);
                    }
                    let min_valid = x.saturating_sub(radius);
                    while head < deque.len() && deque[head] < min_valid {
                        head += 1;
                    }
                    *slot = srow[deque[head]];
                }
            }
        };

        for_each_f32_row_chunk_mut(&mut tmp[..n], h, w, min_rows, run_horiz);
    }

    // Vertical pass: for small radii (<= 12), a row-major vertical sweep accesses `tmp` and `dst`
    // sequentially, auto-vectorizes with SIMD max/min, and parallelizes cleanly across row chunks.
    if radius <= 12 {
        let tmp_ref: &[f32] = &tmp[..n];
        let run_vert_small = |y_start: usize, dst_chunk: &mut [f32]| {
            for (local_y, drow) in dst_chunk.chunks_exact_mut(w).enumerate() {
                let y = y_start + local_y;
                let y0 = y.saturating_sub(radius);
                let y1 = (y + radius).min(h - 1);
                drow.copy_from_slice(&tmp_ref[y0 * w..(y0 + 1) * w]);
                if is_max {
                    for yy in (y0 + 1)..=y1 {
                        let srow = &tmp_ref[yy * w..(yy + 1) * w];
                        for x in 0..w {
                            if srow[x] > drow[x] {
                                drow[x] = srow[x];
                            }
                        }
                    }
                } else {
                    for yy in (y0 + 1)..=y1 {
                        let srow = &tmp_ref[yy * w..(yy + 1) * w];
                        for x in 0..w {
                            if srow[x] < drow[x] {
                                drow[x] = srow[x];
                            }
                        }
                    }
                }
            }
        };

        for_each_f32_row_chunk_mut(&mut dst[..n], h, w, min_rows, run_vert_small);
        return;
    }

    // Parallel row-major Van Herk / Gil-Werman vertical pass for large radii (> 12):
    // O(1) comparisons per cell, sequential row-major memory access for SIMD auto-vectorization,
    // and clean parallel dispatch across row chunks.
    let tmp_ref: &[f32] = &tmp[..n];
    let k = 2 * radius + 1;
    let k_cap = k.min(h);
    let run_vert_van_herk = |y_start: usize, dst_chunk: &mut [f32]| {
        let mut pre_buf = vec![0.0f32; k_cap * w];
        let mut suf_buf = vec![0.0f32; k_cap * w];
        let mut loaded_pre_blk = usize::MAX;
        let mut loaded_suf_blk = usize::MAX;

        let fill_prefix = |blk: usize, buf: &mut [f32]| {
            let b0 = blk * k;
            let b1 = (b0 + k).min(h);
            let len = b1 - b0;
            buf[..w].copy_from_slice(&tmp_ref[b0 * w..(b0 + 1) * w]);
            if is_max {
                for r in 1..len {
                    let srow = &tmp_ref[(b0 + r) * w..(b0 + r + 1) * w];
                    let (prev_part, cur_part) = buf.split_at_mut(r * w);
                    let prev_row = &prev_part[(r - 1) * w..r * w];
                    let cur_row = &mut cur_part[..w];
                    for x in 0..w {
                        cur_row[x] = prev_row[x].max(srow[x]);
                    }
                }
            } else {
                for r in 1..len {
                    let srow = &tmp_ref[(b0 + r) * w..(b0 + r + 1) * w];
                    let (prev_part, cur_part) = buf.split_at_mut(r * w);
                    let prev_row = &prev_part[(r - 1) * w..r * w];
                    let cur_row = &mut cur_part[..w];
                    for x in 0..w {
                        cur_row[x] = prev_row[x].min(srow[x]);
                    }
                }
            }
        };

        let fill_suffix = |blk: usize, buf: &mut [f32]| {
            let b0 = blk * k;
            let b1 = (b0 + k).min(h);
            let len = b1 - b0;
            let last = len - 1;
            buf[last * w..(last + 1) * w]
                .copy_from_slice(&tmp_ref[(b0 + last) * w..(b0 + last + 1) * w]);
            if is_max {
                for r in (0..last).rev() {
                    let srow = &tmp_ref[(b0 + r) * w..(b0 + r + 1) * w];
                    let (cur_part, next_part) = buf.split_at_mut((r + 1) * w);
                    let cur_row = &mut cur_part[r * w..(r + 1) * w];
                    let next_row = &next_part[..w];
                    for x in 0..w {
                        cur_row[x] = next_row[x].max(srow[x]);
                    }
                }
            } else {
                for r in (0..last).rev() {
                    let srow = &tmp_ref[(b0 + r) * w..(b0 + r + 1) * w];
                    let (cur_part, next_part) = buf.split_at_mut((r + 1) * w);
                    let cur_row = &mut cur_part[r * w..(r + 1) * w];
                    let next_row = &next_part[..w];
                    for x in 0..w {
                        cur_row[x] = next_row[x].min(srow[x]);
                    }
                }
            }
        };

        for (local_y, drow) in dst_chunk.chunks_exact_mut(w).enumerate() {
            let y = y_start + local_y;
            let y0 = y.saturating_sub(radius);
            let y1 = (y + radius).min(h - 1);
            let blk0 = y0 / k;
            let blk1 = y1 / k;

            if blk0 == blk1 {
                if y0 == blk0 * k {
                    if loaded_pre_blk != blk1 {
                        fill_prefix(blk1, &mut pre_buf);
                        loaded_pre_blk = blk1;
                    }
                    let r1 = y1 - blk1 * k;
                    drow.copy_from_slice(&pre_buf[r1 * w..(r1 + 1) * w]);
                } else {
                    if loaded_suf_blk != blk0 {
                        fill_suffix(blk0, &mut suf_buf);
                        loaded_suf_blk = blk0;
                    }
                    let r0 = y0 - blk0 * k;
                    drow.copy_from_slice(&suf_buf[r0 * w..(r0 + 1) * w]);
                }
            } else {
                if loaded_suf_blk != blk0 {
                    fill_suffix(blk0, &mut suf_buf);
                    loaded_suf_blk = blk0;
                }
                if loaded_pre_blk != blk1 {
                    fill_prefix(blk1, &mut pre_buf);
                    loaded_pre_blk = blk1;
                }
                let r0 = y0 - blk0 * k;
                let r1 = y1 - blk1 * k;
                let s_row = &suf_buf[r0 * w..(r0 + 1) * w];
                let p_row = &pre_buf[r1 * w..(r1 + 1) * w];
                if is_max {
                    for x in 0..w {
                        drow[x] = s_row[x].max(p_row[x]);
                    }
                } else {
                    for x in 0..w {
                        drow[x] = s_row[x].min(p_row[x]);
                    }
                }
            }
        }
    };

    for_each_f32_row_chunk_mut(&mut dst[..n], h, w, min_rows, run_vert_van_herk);
}

/// Self-guided edge-preserving filter (He et al. 2013) in O(N) using fused paired box means
/// and the reusable `GridScratchPool` (zero transient allocations, 4 barriers instead of 8).
fn guided_filter_self(
    src: &[f32],
    w: usize,
    h: usize,
    radius: usize,
    eps: f32,
    pool: &mut GridScratchPool,
) -> Vec<f32> {
    let n = w * h;
    separable_box_mean_and_sq_into(
        src,
        &mut pool.b0,
        &mut pool.b1,
        &mut pool.b2,
        &mut pool.b3,
        w,
        h,
        radius,
    );

    for i in 0..n {
        let mi = pool.b0[i];
        let var_i = (pool.b1[i] - mi * mi).max(0.0);
        let ai = var_i / (var_i + eps);
        pool.b0[i] = ai;
        pool.b1[i] = mi * (1.0 - ai);
    }

    // Fused paired box mean on `(a, b)` in-place: horizontal reads `(b0, b1) -> (b2, b3)`,
    // vertical reads `(b2, b3) -> (b0, b1)`.
    separable_box_mean_pair_in_place(
        &mut pool.b0,
        &mut pool.b1,
        &mut pool.b2,
        &mut pool.b3,
        w,
        h,
        radius,
    );

    let mut out = vec![0.0f32; n];
    for i in 0..n {
        out[i] = (pool.b0[i] * src[i] + pool.b1[i]).clamp(0.0, 100.0);
    }
    out
}

fn for_each_f32_pair_row_chunk_mut<F>(
    buf_a: &mut [f32],
    buf_b: &mut [f32],
    rows: usize,
    row_width: usize,
    min_rows_per_worker: usize,
    f: F,
) where
    F: Fn(usize, &mut [f32], &mut [f32]) + Sync,
{
    #[cfg(not(target_arch = "wasm32"))]
    {
        let workers = crate::scanner::scanner_worker_count(rows, min_rows_per_worker);
        if workers > 1 {
            let rows_per_chunk = rows.div_ceil(workers);
            let elems_per_chunk = rows_per_chunk * row_width;
            let f_ref = &f;
            let tasks: Vec<_> = buf_a
                .chunks_mut(elems_per_chunk)
                .zip(buf_b.chunks_mut(elems_per_chunk))
                .enumerate()
                .map(|(chunk_idx, (ca, cb))| {
                    let y_start = chunk_idx * rows_per_chunk;
                    move || f_ref(y_start, ca, cb)
                })
                .collect();
            crate::scanner::run_scanner_tasks(tasks);
            return;
        }
    }
    #[cfg(target_arch = "wasm32")]
    let _ = (rows, row_width, min_rows_per_worker);

    f(0, buf_a, buf_b);
}

#[inline]
fn box_mean_vert_pass(tmp_ref: &[f32], dst: &mut [f32], w: usize, h: usize, radius: usize) {
    let min_rows = grid_min_rows_per_worker(w, h);
    let run_vert = |y_start: usize, dst_chunk: &mut [f32]| {
        let chunk_rows = dst_chunk.len() / w;
        if chunk_rows == 0 {
            return;
        }
        let mut col_sum = vec![0.0f32; w];
        let y0_init = y_start.saturating_sub(radius);
        let y1_init = (y_start + radius).min(h - 1);
        for yy in y0_init..=y1_init {
            let row = &tmp_ref[yy * w..(yy + 1) * w];
            for x in 0..w {
                col_sum[x] += row[x];
            }
        }
        for (local_y, drow) in dst_chunk.chunks_exact_mut(w).enumerate() {
            let y = y_start + local_y;
            if local_y > 0 {
                let add_y = y + radius;
                if add_y < h {
                    let add_row = &tmp_ref[add_y * w..(add_y + 1) * w];
                    for x in 0..w {
                        col_sum[x] += add_row[x];
                    }
                }
                if y > radius {
                    let sub_row = &tmp_ref[(y - radius - 1) * w..(y - radius) * w];
                    for x in 0..w {
                        col_sum[x] -= sub_row[x];
                    }
                }
            }
            let y0 = y.saturating_sub(radius);
            let y1 = (y + radius).min(h - 1);
            let inv_cnt = 1.0f32 / (y1 - y0 + 1) as f32;
            for x in 0..w {
                drow[x] = col_sum[x] * inv_cnt;
            }
        }
    };
    for_each_f32_row_chunk_mut(dst, h, w, min_rows, run_vert);
}

#[inline]
fn box_mean_pair_vert_pass(
    tmp_a: &[f32],
    tmp_b: &[f32],
    dst_a: &mut [f32],
    dst_b: &mut [f32],
    w: usize,
    h: usize,
    radius: usize,
) {
    let min_rows = grid_min_rows_per_worker(w, h);
    let run_vert = |y_start: usize, da_chunk: &mut [f32], db_chunk: &mut [f32]| {
        let chunk_rows = da_chunk.len() / w;
        if chunk_rows == 0 {
            return;
        }
        let mut col_sum_a = vec![0.0f32; w];
        let mut col_sum_b = vec![0.0f32; w];
        let y0_init = y_start.saturating_sub(radius);
        let y1_init = (y_start + radius).min(h - 1);
        for yy in y0_init..=y1_init {
            let ra = &tmp_a[yy * w..(yy + 1) * w];
            let rb = &tmp_b[yy * w..(yy + 1) * w];
            for x in 0..w {
                col_sum_a[x] += ra[x];
                col_sum_b[x] += rb[x];
            }
        }
        for (local_y, (da_row, db_row)) in da_chunk
            .chunks_exact_mut(w)
            .zip(db_chunk.chunks_exact_mut(w))
            .enumerate()
        {
            let y = y_start + local_y;
            if local_y > 0 {
                let add_y = y + radius;
                if add_y < h {
                    let add_a = &tmp_a[add_y * w..(add_y + 1) * w];
                    let add_b = &tmp_b[add_y * w..(add_y + 1) * w];
                    for x in 0..w {
                        col_sum_a[x] += add_a[x];
                        col_sum_b[x] += add_b[x];
                    }
                }
                if y > radius {
                    let sub_a = &tmp_a[(y - radius - 1) * w..(y - radius) * w];
                    let sub_b = &tmp_b[(y - radius - 1) * w..(y - radius) * w];
                    for x in 0..w {
                        col_sum_a[x] -= sub_a[x];
                        col_sum_b[x] -= sub_b[x];
                    }
                }
            }
            let y0 = y.saturating_sub(radius);
            let y1 = (y + radius).min(h - 1);
            let inv_cnt = 1.0f32 / (y1 - y0 + 1) as f32;
            for x in 0..w {
                da_row[x] = col_sum_a[x] * inv_cnt;
                db_row[x] = col_sum_b[x] * inv_cnt;
            }
        }
    };
    for_each_f32_pair_row_chunk_mut(dst_a, dst_b, h, w, min_rows, run_vert);
}

/// O(N) separable sliding-sum box mean writing into preallocated `dst` and `tmp`.
fn separable_box_mean_into(
    src: &[f32],
    dst: &mut [f32],
    tmp: &mut [f32],
    w: usize,
    h: usize,
    radius: usize,
) {
    let n = w * h;
    if radius == 0 || n == 0 {
        dst[..n].copy_from_slice(&src[..n]);
        return;
    }
    let min_rows = grid_min_rows_per_worker(w, h);
    let run_horiz = |y_start: usize, tmp_chunk: &mut [f32]| {
        let init_end = radius.min(w - 1);
        for (local_y, drow) in tmp_chunk.chunks_exact_mut(w).enumerate() {
            let row = (y_start + local_y) * w;
            let srow = &src[row..row + w];
            let mut sum = 0.0f32;
            for &v in &srow[..=init_end] {
                sum += v;
            }
            for (x, slot) in drow.iter_mut().enumerate() {
                if x > 0 {
                    let add_x = x + radius;
                    if add_x < w {
                        sum += srow[add_x];
                    }
                    if x > radius {
                        sum -= srow[x - radius - 1];
                    }
                }
                let x0 = x.saturating_sub(radius);
                let x1 = (x + radius).min(w - 1);
                *slot = sum / (x1 - x0 + 1) as f32;
            }
        }
    };
    for_each_f32_row_chunk_mut(&mut tmp[..n], h, w, min_rows, run_horiz);
    box_mean_vert_pass(&tmp[..n], &mut dst[..n], w, h, radius);
}

/// In-place O(N) separable sliding-sum box mean (`buf -> tmp -> buf`).
fn separable_box_mean_in_place(
    buf: &mut [f32],
    tmp: &mut [f32],
    w: usize,
    h: usize,
    radius: usize,
) {
    let n = w * h;
    if radius == 0 || n == 0 {
        return;
    }
    let min_rows = grid_min_rows_per_worker(w, h);
    let src_ref: &[f32] = &buf[..n];
    let run_horiz = |y_start: usize, tmp_chunk: &mut [f32]| {
        let init_end = radius.min(w - 1);
        for (local_y, drow) in tmp_chunk.chunks_exact_mut(w).enumerate() {
            let row = (y_start + local_y) * w;
            let srow = &src_ref[row..row + w];
            let mut sum = 0.0f32;
            for &v in &srow[..=init_end] {
                sum += v;
            }
            for (x, slot) in drow.iter_mut().enumerate() {
                if x > 0 {
                    let add_x = x + radius;
                    if add_x < w {
                        sum += srow[add_x];
                    }
                    if x > radius {
                        sum -= srow[x - radius - 1];
                    }
                }
                let x0 = x.saturating_sub(radius);
                let x1 = (x + radius).min(w - 1);
                *slot = sum / (x1 - x0 + 1) as f32;
            }
        }
    };
    for_each_f32_row_chunk_mut(&mut tmp[..n], h, w, min_rows, run_horiz);
    box_mean_vert_pass(&tmp[..n], &mut buf[..n], w, h, radius);
}

/// Fused O(N) separable box mean for `(src, src * src)` in a single horizontal + vertical pass,
/// eliminating a separate `sq` buffer and halving worker synchronization barriers.
#[allow(clippy::too_many_arguments)]
fn separable_box_mean_and_sq_into(
    src: &[f32],
    dst_mean: &mut [f32],
    dst_sq: &mut [f32],
    tmp_mean: &mut [f32],
    tmp_sq: &mut [f32],
    w: usize,
    h: usize,
    radius: usize,
) {
    let n = w * h;
    if radius == 0 || n == 0 {
        for i in 0..n {
            let v = src[i];
            dst_mean[i] = v;
            dst_sq[i] = v * v;
        }
        return;
    }
    let min_rows = grid_min_rows_per_worker(w, h);
    let run_horiz = |y_start: usize, tm_chunk: &mut [f32], ts_chunk: &mut [f32]| {
        let init_end = radius.min(w - 1);
        for (local_y, (dm_row, ds_row)) in tm_chunk
            .chunks_exact_mut(w)
            .zip(ts_chunk.chunks_exact_mut(w))
            .enumerate()
        {
            let row = (y_start + local_y) * w;
            let srow = &src[row..row + w];
            let mut sum = 0.0f32;
            let mut sum_sq = 0.0f32;
            for &v in &srow[..=init_end] {
                sum += v;
                sum_sq += v * v;
            }
            for x in 0..w {
                if x > 0 {
                    let add_x = x + radius;
                    if add_x < w {
                        let av = srow[add_x];
                        sum += av;
                        sum_sq += av * av;
                    }
                    if x > radius {
                        let sv = srow[x - radius - 1];
                        sum -= sv;
                        sum_sq -= sv * sv;
                    }
                }
                let x0 = x.saturating_sub(radius);
                let x1 = (x + radius).min(w - 1);
                let inv_cnt = 1.0f32 / (x1 - x0 + 1) as f32;
                dm_row[x] = sum * inv_cnt;
                ds_row[x] = sum_sq * inv_cnt;
            }
        }
    };
    for_each_f32_pair_row_chunk_mut(
        &mut tmp_mean[..n],
        &mut tmp_sq[..n],
        h,
        w,
        min_rows,
        run_horiz,
    );
    box_mean_pair_vert_pass(
        &tmp_mean[..n],
        &tmp_sq[..n],
        &mut dst_mean[..n],
        &mut dst_sq[..n],
        w,
        h,
        radius,
    );
}

/// Fused in-place O(N) separable box mean for two grids sharing the same radius.
fn separable_box_mean_pair_in_place(
    buf_a: &mut [f32],
    buf_b: &mut [f32],
    tmp_a: &mut [f32],
    tmp_b: &mut [f32],
    w: usize,
    h: usize,
    radius: usize,
) {
    let n = w * h;
    if radius == 0 || n == 0 {
        return;
    }
    let min_rows = grid_min_rows_per_worker(w, h);
    let src_a: &[f32] = &buf_a[..n];
    let src_b: &[f32] = &buf_b[..n];
    let run_horiz = |y_start: usize, ta_chunk: &mut [f32], tb_chunk: &mut [f32]| {
        let init_end = radius.min(w - 1);
        for (local_y, (da_row, db_row)) in ta_chunk
            .chunks_exact_mut(w)
            .zip(tb_chunk.chunks_exact_mut(w))
            .enumerate()
        {
            let row = (y_start + local_y) * w;
            let ra = &src_a[row..row + w];
            let rb = &src_b[row..row + w];
            let mut sum_a = 0.0f32;
            let mut sum_b = 0.0f32;
            for x in 0..=init_end {
                sum_a += ra[x];
                sum_b += rb[x];
            }
            for x in 0..w {
                if x > 0 {
                    let add_x = x + radius;
                    if add_x < w {
                        sum_a += ra[add_x];
                        sum_b += rb[add_x];
                    }
                    if x > radius {
                        sum_a -= ra[x - radius - 1];
                        sum_b -= rb[x - radius - 1];
                    }
                }
                let x0 = x.saturating_sub(radius);
                let x1 = (x + radius).min(w - 1);
                let inv_cnt = 1.0f32 / (x1 - x0 + 1) as f32;
                da_row[x] = sum_a * inv_cnt;
                db_row[x] = sum_b * inv_cnt;
            }
        }
    };
    for_each_f32_pair_row_chunk_mut(&mut tmp_a[..n], &mut tmp_b[..n], h, w, min_rows, run_horiz);
    box_mean_pair_vert_pass(
        &tmp_a[..n],
        &tmp_b[..n],
        &mut buf_a[..n],
        &mut buf_b[..n],
        w,
        h,
        radius,
    );
}

static SRGB_TO_LINEAR_LUT: OnceLock<[f32; 256]> = OnceLock::new();

#[inline]
fn srgb_to_linear_lut() -> &'static [f32; 256] {
    SRGB_TO_LINEAR_LUT.get_or_init(|| {
        let mut lut = [0.0f32; 256];
        for (i, slot) in lut.iter_mut().enumerate() {
            let v = i as f32 / 255.0;
            *slot = if v <= 0.04045 {
                v / 12.92
            } else {
                ((v + 0.055) / 1.055).powf(2.4)
            };
        }
        lut
    })
}

/// Branchless CIE LAB `f(t)` (`t^(1/3)` for `t > 0.008856`, linear otherwise).
/// Uses an IEEE-754 bit-manipulation cube-root seed with a multiply-shift reciprocal
/// (zero integer divisions) followed by one Halley refinement step (max error `< 4e-5` /
/// `< 0.005 L*` across `[0.0, 1.0]`).
#[inline(always)]
fn lab_f_fast(t: f32) -> f32 {
    let tc = t.clamp(0.0, 1.0);
    let lin = 7.787 * tc + (16.0 / 116.0);
    let x = tc.max(0.008856);
    let bits = x.to_bits();
    let q = ((u64::from(bits) * 0x5555_5556) >> 32) as u32;
    let y0 = f32::from_bits(q + 709_958_130);
    let y3 = y0 * y0 * y0;
    let cbrt = y0 * (y3 + 2.0 * x) / (2.0 * y3 + x);
    if tc > 0.008856 {
        cbrt
    } else {
        lin
    }
}

/// Branchless SIMD-friendly polynomial linear-to-sRGB transfer function (zero LUT gathers).
/// Substitutes `u = v^(1/4) = sqrt(sqrt(v))` on `[0.0031308, 1.0]` and evaluates a degree-4
/// Chebyshev fit to `1.055 * u^(5/3) - 0.055`, achieving `< 0.013 LSB` max error and
/// `< 0.005 LSB` average error across `[0.0, 1.0]`.
#[inline(always)]
fn linear_to_srgb_f32(v: f32) -> f32 {
    let vc = if v < 0.0 { 0.0 } else { v };
    let vc = if vc > 1.0 { 1.0 } else { vc };
    let x = if vc < 0.0031308 { 0.0031308 } else { vc };
    let u = x.sqrt().sqrt();
    let poly =
        (((0.076_492_5_f32 * u - 0.32343168) * u + 1.112_089_6) * u + 0.19995362) * u - 0.06508131;
    let s = if vc <= 0.0031308 { vc * 12.92 } else { poly };
    let scaled = s * 255.0 + 0.5;
    let scaled = if scaled < 0.0 { 0.0 } else { scaled };
    if scaled > 255.0 {
        255.0
    } else {
        scaled
    }
}

#[inline(always)]
fn linear_to_srgb_fast(v: f32) -> u8 {
    linear_to_srgb_f32(v) as u8
}

/// Branchless inverse CIE LAB transfer function.
#[inline(always)]
fn lab_f_inv(t: f32) -> f32 {
    let t3 = t * t * t;
    let lin = (t - 16.0 / 116.0) * (1.0 / 7.787);
    if t3 > 0.008856 {
        t3
    } else {
        lin
    }
}

#[inline]
fn rgb_to_ab_fast(r: u8, g: u8, b: u8, fy: f32, srgb_lut: &[f32; 256]) -> (f32, f32) {
    let rl = srgb_lut[r as usize];
    let gl = srgb_lut[g as usize];
    let bl = srgb_lut[b as usize];

    let x = (rl * 0.4124564 + gl * 0.3575761 + bl * 0.1804375) * (1.0 / 0.95047);
    let z = (rl * 0.0193339 + gl * 0.119192 + bl * 0.9503041) * (1.0 / 1.08883);

    let fx = lab_f_fast(x);
    let fz = lab_f_fast(z);

    (500.0 * (fx - fy), 200.0 * (fy - fz))
}

/// Fast RGB -> CIE LAB conversion.
#[inline]
pub fn rgb_to_lab_lut(r: u8, g: u8, b: u8) -> (f32, f32, f32) {
    let srgb_lut = srgb_to_linear_lut();
    let rl = srgb_lut[r as usize];
    let gl = srgb_lut[g as usize];
    let bl = srgb_lut[b as usize];

    let x = (rl * 0.4124564 + gl * 0.3575761 + bl * 0.1804375) * (1.0 / 0.95047);
    let y = rl * 0.2126729 + gl * 0.7151522 + bl * 0.0721750;
    let z = (rl * 0.0193339 + gl * 0.119192 + bl * 0.9503041) * (1.0 / 1.08883);

    let fx = lab_f_fast(x);
    let fy = lab_f_fast(y);
    let fz = lab_f_fast(z);

    (116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz))
}

#[inline(always)]
fn lab_to_rgb_fast(l: f32, a: f32, b: f32) -> (u8, u8, u8) {
    let fy = (l + 16.0) * (1.0 / 116.0);
    let fx = fy + a * (1.0 / 500.0);
    let fz = fy - b * (1.0 / 200.0);

    let x = lab_f_inv(fx) * 0.95047;
    let y = lab_f_inv(fy);
    let z = lab_f_inv(fz) * 1.08883;

    let rl = x * 3.2404542 - y * 1.5371385 - z * 0.4985314;
    let gl = -x * 0.969266 + y * 1.8760108 + z * 0.0415560;
    let bl = x * 0.0556434 - y * 0.2040259 + z * 1.0572252;

    (
        linear_to_srgb_fast(rl),
        linear_to_srgb_fast(gl),
        linear_to_srgb_fast(bl),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::VecDeque;

    #[test]
    fn extract_dark_component_border_coherence_splits_tone_step_and_allocates_sequential_ids() {
        // 6x2 border-connected strip: left half at L=20, right half at L=45 (step > 10 and > 16).
        let (bw, bh) = (6usize, 2usize);
        let mut bg_closed = vec![92.0f32; bw * bh];
        let mut border_connected = vec![false; bw * bh];
        for y in 0..bh {
            for x in 0..bw {
                let idx = y * bw + x;
                border_connected[idx] = true;
                bg_closed[idx] = if x < 3 { 20.0 } else { 45.0 };
            }
        }

        let mut sub_comp = vec![0u32; bw * bh];
        let mut next_comp_id = 1u32;
        let mut queue = VecDeque::new();

        let seed0 = 0usize;
        let seed0_l = bg_closed[seed0];
        let c1 = extract_dark_component(
            seed0,
            bw,
            bh,
            &mut sub_comp,
            &mut next_comp_id,
            &mut queue,
            |cur, ni| {
                border_connected[ni]
                    && (bg_closed[ni] - bg_closed[cur]).abs() < 10.0
                    && (bg_closed[ni] - seed0_l).abs() < 16.0
            },
        );
        assert_eq!(c1.comp_id, 1);
        assert_eq!(c1.cells.len(), 6);
        assert_eq!((c1.min_x, c1.max_x, c1.min_y, c1.max_y), (0, 2, 0, 1));

        let seed1 = 3usize;
        let seed1_l = bg_closed[seed1];
        let c2 = extract_dark_component(
            seed1,
            bw,
            bh,
            &mut sub_comp,
            &mut next_comp_id,
            &mut queue,
            |cur, ni| {
                border_connected[ni]
                    && (bg_closed[ni] - bg_closed[cur]).abs() < 10.0
                    && (bg_closed[ni] - seed1_l).abs() < 16.0
            },
        );
        assert_eq!(c2.comp_id, 2);
        assert_eq!(c2.cells.len(), 6);
        assert_eq!((c2.min_x, c2.max_x, c2.min_y, c2.max_y), (3, 5, 0, 1));
        assert_eq!(next_comp_id, 3);
    }

    #[test]
    fn extract_dark_component_interior_basin_tracks_bounds_and_ignores_border_cells() {
        let (bw, bh) = (8usize, 8usize);
        let dark_thresh = 80.0f32;
        let mut bg_closed = vec![94.0f32; bw * bh];
        let mut border_connected = vec![false; bw * bh];

        // Mark row 0 as border-connected dark; place an interior 3x4 multi-tone dark basin
        // at x in 2..=4, y in 2..=5.
        for x in 0..bw {
            bg_closed[x] = 30.0;
            border_connected[x] = true;
        }
        for y in 2..=5 {
            for x in 2..=4 {
                bg_closed[y * bw + x] = 25.0 + ((x + y) as f32) * 4.0;
            }
        }

        let mut sub_comp = vec![0u32; bw * bh];
        let mut next_comp_id = 5u32;
        let mut queue = VecDeque::new();
        let comp = extract_dark_component(
            2 * bw + 2,
            bw,
            bh,
            &mut sub_comp,
            &mut next_comp_id,
            &mut queue,
            |_cur, ni| !border_connected[ni] && bg_closed[ni] < dark_thresh,
        );

        assert_eq!(comp.comp_id, 5);
        assert_eq!(next_comp_id, 6);
        assert_eq!(comp.cells.len(), 12);
        assert_eq!(
            (comp.min_x, comp.max_x, comp.min_y, comp.max_y),
            (2, 4, 2, 5)
        );
        assert!(comp.cells.iter().all(|&i| sub_comp[i] == 5));
        assert_eq!(sub_comp[0], 0);
    }

    #[test]
    fn classify_dark_component_common_accepts_case_a_inverted_text_and_defers_plain_box() {
        // 20x20 bright paper grid with a sharp 6x6 uniform dark badge at (4..=9, 4..=9).
        let (bw, bh) = (20usize, 20usize);
        let paper_l = 95.0f32;
        let dark_thresh = 80.0f32;
        let mut bg_closed = vec![paper_l; bw * bh];
        for y in 4..=9 {
            for x in 4..=9 {
                bg_closed[y * bw + x] = 25.0;
            }
        }
        // Carve 3 enclosed bright cells inside the badge (simulating inverted white text).
        bg_closed[6 * bw + 6] = 92.0;
        bg_closed[6 * bw + 7] = 92.0;
        bg_closed[7 * bw + 6] = 92.0;

        let mut sub_comp = vec![0u32; bw * bh];
        let mut next_comp_id = 1u32;
        let mut queue = VecDeque::new();
        let comp = extract_dark_component(
            4 * bw + 4,
            bw,
            bh,
            &mut sub_comp,
            &mut next_comp_id,
            &mut queue,
            |_cur, ni| bg_closed[ni] < dark_thresh,
        );
        assert!(matches!(
            classify_dark_component_common(
                &bg_closed,
                &sub_comp,
                &comp,
                bw,
                bh,
                paper_l,
                dark_thresh,
            ),
            CommonRegionCheck::Accept
        ));

        // Without enclosed bright cells, Case A does not fire and metrics are returned for
        // Case B/C or interior graphic rules.
        let mut plain_bg = vec![paper_l; bw * bh];
        for y in 4..=9 {
            for x in 4..=9 {
                plain_bg[y * bw + x] = 25.0;
            }
        }
        let mut plain_sub = vec![0u32; bw * bh];
        let plain_comp = extract_dark_component(
            4 * bw + 4,
            bw,
            bh,
            &mut plain_sub,
            &mut next_comp_id,
            &mut queue,
            |_cur, ni| plain_bg[ni] < dark_thresh,
        );
        assert!(matches!(
            classify_dark_component_common(
                &plain_bg,
                &plain_sub,
                &plain_comp,
                bw,
                bh,
                paper_l,
                dark_thresh,
            ),
            CommonRegionCheck::Inspect(_)
        ));
    }

    #[test]
    fn branchless_lab_and_srgb_polynomials_match_exact_within_one_lsb() {
        let mut srgb_err_sum = 0.0f64;
        let mut srgb_err_max = 0.0f64;
        let samples = 4096usize;
        for i in 0..=samples {
            let t = i as f32 / samples as f32;
            let exact_f = if t > 0.008856 {
                t.cbrt()
            } else {
                7.787 * t + 16.0 / 116.0
            };
            let approx_f = lab_f_fast(t);
            assert!(
                (exact_f - approx_f).abs() < 1e-4,
                "lab_f_fast({t}) diverged: exact={exact_f}, approx={approx_f}"
            );

            // Verify multiply-shift reciprocal is exact for `x.to_bits() / 3`.
            let x = t.clamp(0.0, 1.0).max(0.008856);
            let bits = x.to_bits();
            assert_eq!(
                ((u64::from(bits) * 0x5555_5556) >> 32) as u32,
                bits / 3,
                "Reciprocal division mismatch for bits={bits:#x}"
            );

            let exact_s = if t <= 0.0031308 {
                t * 12.92
            } else {
                1.055 * t.powf(1.0 / 2.4) - 0.055
            };
            let exact_lsb = (exact_s * 255.0) as f64;
            let approx_lsb = (linear_to_srgb_f32(t) - 0.5).clamp(0.0, 255.0) as f64;
            let lsb_err = (exact_lsb - approx_lsb).abs();
            srgb_err_sum += lsb_err;
            srgb_err_max = srgb_err_max.max(lsb_err);

            let exact_u8 = (exact_s * 255.0).round().clamp(0.0, 255.0) as i32;
            let approx_u8 = linear_to_srgb_fast(t) as i32;
            assert!(
                (exact_u8 - approx_u8).abs() <= 1,
                "linear_to_srgb_fast({t}) diverged > 1 LSB: exact={exact_u8}, approx={approx_u8}"
            );
        }
        let srgb_err_avg = srgb_err_sum / (samples + 1) as f64;
        assert!(
            srgb_err_avg <= 0.5 && srgb_err_max <= 1.0,
            "linear_to_srgb_f32 error exceeded bounds: avg={srgb_err_avg:.4} LSB, max={srgb_err_max:.4} LSB"
        );

        // Round-trip sampled RGB cube through rgb_to_lab_lut -> lab_to_rgb_fast within <= 1 LSB.
        for r in (0..=255).step_by(17) {
            for g in (0..=255).step_by(17) {
                for b in (0..=255).step_by(17) {
                    let (l, a, bb) = rgb_to_lab_lut(r, g, b);
                    let (rr, gg, bbb) = lab_to_rgb_fast(l, a, bb);
                    assert!((rr as i32 - r as i32).abs() <= 1);
                    assert!((gg as i32 - g as i32).abs() <= 1);
                    assert!((bbb as i32 - b as i32).abs() <= 1);
                }
            }
        }
    }

    #[test]
    fn small_radius_extrema_matches_exact_reference_bit_for_bit() {
        for &(w, h) in &[(5usize, 7usize), (13, 9), (97, 64)] {
            let n = w * h;
            let mut src = vec![0.0f32; n];
            let mut state = 0xfeed_face_cafe_beefu64 ^ (w as u64);
            for slot in &mut src {
                state = state.wrapping_mul(6364136223846793005).wrapping_add(1);
                *slot = ((state >> 33) as f32) * (100.0 / (1u64 << 31) as f32);
            }

            for radius in [1usize, 2, 3, 7, 12] {
                for is_max in [true, false] {
                    let mut dst = vec![0.0f32; n];
                    let mut tmp = vec![0.0f32; n];
                    separable_extrema_filter_into(&src, &mut dst, &mut tmp, w, h, radius, is_max);

                    let mut ref_h = vec![0.0f32; n];
                    for y in 0..h {
                        let row = y * w;
                        for x in 0..w {
                            let x0 = x.saturating_sub(radius);
                            let x1 = (x + radius).min(w - 1);
                            let mut acc = src[row + x0];
                            for xx in (x0 + 1)..=x1 {
                                let v = src[row + xx];
                                if (is_max && v > acc) || (!is_max && v < acc) {
                                    acc = v;
                                }
                            }
                            ref_h[row + x] = acc;
                        }
                    }
                    for y in 0..h {
                        let y0 = y.saturating_sub(radius);
                        let y1 = (y + radius).min(h - 1);
                        for x in 0..w {
                            let mut acc = ref_h[y0 * w + x];
                            for yy in (y0 + 1)..=y1 {
                                let v = ref_h[yy * w + x];
                                if (is_max && v > acc) || (!is_max && v < acc) {
                                    acc = v;
                                }
                            }
                            assert_eq!(
                                dst[y * w + x].to_bits(),
                                acc.to_bits(),
                                "Bit-exact mismatch on {w}x{h} at ({x},{y}) for radius={radius}, is_max={is_max}"
                            );
                        }
                    }
                }
            }
        }
    }

    #[test]
    fn eval_clean_pixels_fast_8_matches_scalar_within_one_lsb() {
        let srgb_lut = srgb_to_linear_lut();
        let bg_smooth = [90.0f32; 4];
        let neutral_protect = [0.0f32; 4];
        let col_interp = [ColInterp {
            bx0: 0,
            bx1: 1,
            wx: 0.5,
        }; 8];
        let ctx = CleanPixelCtx {
            w: 8,
            #[cfg(not(target_arch = "wasm32"))]
            h: 2,
            bw: 2,
            bh: 2,
            inv_h: 1.0,
            s: 0.85,
            paper_l: 92.0,
            target_l: 97.5,
            paper_a: 1.5,
            paper_b: 8.5,
            paper_c2: 1.5 * 1.5 + 8.5 * 8.5,
            cast_a: 1.2,
            cast_b: 6.8,
            colored_paper_w: 0.0,
            has_neutral_bg: true,
            bg_smooth: &bg_smooth,
            neutral_protect: &neutral_protect,
            col_interp: &col_interp,
            srgb_lut,
        };

        let samples: [[u8; 3]; 8] = [
            [20, 20, 24],
            [180, 175, 162],
            [235, 228, 210],
            [220, 40, 45],
            [35, 150, 70],
            [40, 95, 210],
            [245, 244, 240],
            [120, 118, 115],
        ];
        let mut rl = [0.0f32; 8];
        let mut gl = [0.0f32; 8];
        let mut bl = [0.0f32; 8];
        let scale_l = [1.05, 1.15, 1.08, 1.2, 1.12, 1.25, 1.02, 1.3];
        for i in 0..8 {
            rl[i] = srgb_lut[samples[i][0] as usize];
            gl[i] = srgb_lut[samples[i][1] as usize];
            bl[i] = srgb_lut[samples[i][2] as usize];
        }

        let (vr, vg, vb) = eval_clean_pixels_fast_8(&rl, &gl, &bl, &scale_l, &ctx);
        for i in 0..8 {
            let (sr, sg, sb) = eval_clean_pixel_fast(rl[i], gl[i], bl[i], scale_l[i], &ctx);
            assert!(
                (vr[i] as i32 - sr as i32).abs() <= 1
                    && (vg[i] as i32 - sg as i32).abs() <= 1
                    && (vb[i] as i32 - sb as i32).abs() <= 1,
                "Lane {i} diverged > 1 LSB: vec=({},{},{}) scalar=({sr},{sg},{sb})",
                vr[i],
                vg[i],
                vb[i]
            );
        }
    }

    #[test]
    fn clean_page_lab_skips_histogram_for_original_and_matches_exact_hist_for_enhanced_color() {
        let w = 160usize;
        let h = 160usize;
        let mut src = vec![235u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                let shadow = if x > w / 2 { 0.65f32 } else { 1.0f32 };
                src[off] = (232.0 * shadow) as u8;
                src[off + 1] = (224.0 * shadow) as u8;
                src[off + 2] = (206.0 * shadow) as u8;
                src[off + 3] = 255;
            }
        }

        let mut orig_buf = src.clone();
        let orig_hist =
            clean_page_lab_with_luma_hist(&mut orig_buf, w, h, 0.85, ScanFilterKind::Original);
        assert!(
            orig_hist.is_none(),
            "Expected Original filter to skip histogram accumulation"
        );

        let mut mc_buf = src;
        let mc_hist =
            clean_page_lab_with_luma_hist(&mut mc_buf, w, h, 0.85, ScanFilterKind::EnhancedColor)
                .expect("Expected EnhancedColor filter to return precomputed luma histogram");

        // Verify 4-way unrolled histogram matches exact single-pass count.
        let mut exact_hist = [0u64; 256];
        for px in mc_buf.as_chunks::<4>().0 {
            exact_hist[luma_bin_u8(px[0], px[1], px[2])] += 1;
        }
        assert_eq!(mc_hist, exact_hist);
        assert_eq!(orig_buf, mc_buf);
    }

    #[test]
    fn parallel_large_radius_extrema_matches_reference_on_300x400_grid() {
        let w = 300usize;
        let h = 400usize;
        assert!(
            grid_min_rows_per_worker(w, h) < h,
            "Expected 300x400 grid to dispatch in parallel"
        );
        let n = w * h;
        let mut src = vec![0.0f32; n];
        let mut state = 0x1234_5678_9abc_def0u64;
        for slot in &mut src {
            state = state.wrapping_mul(6364136223846793005).wrapping_add(1);
            *slot = ((state >> 33) as f32) * (100.0 / (1u64 << 31) as f32);
        }

        for &(radius, is_max) in &[(13usize, true), (15, false), (22, true), (25, false)] {
            let mut dst = vec![0.0f32; n];
            let mut tmp = vec![0.0f32; n];
            separable_extrema_filter_into(&src, &mut dst, &mut tmp, w, h, radius, is_max);

            // Exact reference: horizontal sliding window then vertical sliding window.
            let mut ref_h = vec![0.0f32; n];
            for y in 0..h {
                let row = y * w;
                for x in 0..w {
                    let x0 = x.saturating_sub(radius);
                    let x1 = (x + radius).min(w - 1);
                    let mut acc = src[row + x0];
                    for xx in (x0 + 1)..=x1 {
                        let v = src[row + xx];
                        acc = if is_max { acc.max(v) } else { acc.min(v) };
                    }
                    ref_h[row + x] = acc;
                }
            }
            for y in 0..h {
                let y0 = y.saturating_sub(radius);
                let y1 = (y + radius).min(h - 1);
                for x in 0..w {
                    let mut acc = ref_h[y0 * w + x];
                    for yy in (y0 + 1)..=y1 {
                        let v = ref_h[yy * w + x];
                        acc = if is_max { acc.max(v) } else { acc.min(v) };
                    }
                    assert_eq!(
                        dst[y * w + x],
                        acc,
                        "Mismatch at ({x},{y}) for radius={radius}, is_max={is_max}"
                    );
                }
            }
        }
    }

    #[test]
    fn dark_mode_cleaning_preserves_background_and_returns_exact_histogram() {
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
            let orig = rgba.clone();

            let mut orig_buf = orig.clone();
            let orig_hist =
                clean_page_lab_with_luma_hist(&mut orig_buf, w, h, 0.85, ScanFilterKind::Original);
            assert!(
                orig_hist.is_none(),
                "{label}: Original should not compute histogram"
            );
            assert_eq!(
                orig_buf, orig,
                "{label}: dark-polarity cleaning should preserve dark pixels"
            );

            let mut mc_buf = orig.clone();
            let mc_hist = clean_page_lab_with_luma_hist(
                &mut mc_buf,
                w,
                h,
                0.85,
                ScanFilterKind::EnhancedColor,
            )
            .expect("EnhancedColor should receive luma histogram on dark-polarity page");
            let mut exact_hist = [0u64; 256];
            for px in mc_buf.as_chunks::<4>().0 {
                exact_hist[luma_bin_u8(px[0], px[1], px[2])] += 1;
            }
            assert_eq!(
                mc_hist, exact_hist,
                "{label}: returned luma histogram must match buffer"
            );
            assert_eq!(mc_buf, orig);
        }
    }

    #[test]
    fn kraft_paper_cleaning_preserves_warm_stock_within_ten_rgb_units() {
        let w = 240usize;
        let h = 320usize;
        let kraft = [198u8, 164, 122];

        // 1. Uniform kraft paper RGB(198, 164, 122) with dark text must drift < 10 RGB units.
        let mut uniform = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                let is_text = (40..200).contains(&x) && (60..260).contains(&y) && y % 24 < 3;
                let c = if is_text { [35, 28, 22] } else { kraft };
                uniform[off] = c[0];
                uniform[off + 1] = c[1];
                uniform[off + 2] = c[2];
                uniform[off + 3] = 255;
            }
        }
        let _ = clean_page_lab_with_luma_hist(&mut uniform, w, h, 0.85, ScanFilterKind::Original);
        let sample_off = (20 * w + 120) * 4;
        for (c, &expected) in kraft.iter().enumerate() {
            let got = uniform[sample_off + c];
            let drift = (got as i32 - expected as i32).abs();
            assert!(
                drift < 10,
                "Expected uniform kraft channel {c} drift < 10 from {expected}, got {got} (drift={drift})"
            );
        }

        // 2. Unevenly lit kraft paper (smooth lighting falloff from 0.78 on the left to 1.0 on
        // the right half) must flatten uneven lighting while keeping lit kraft within < 10 RGB units.
        let mut shadowed = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                let t = (x as f32 / (w as f32 * 0.55)).clamp(0.0, 1.0);
                let illum = 0.78 + 0.22 * t;
                let is_text = (40..200).contains(&x) && (60..260).contains(&y) && y % 24 < 3;
                if is_text {
                    shadowed[off] = 35;
                    shadowed[off + 1] = 28;
                    shadowed[off + 2] = 22;
                } else {
                    shadowed[off] = (kraft[0] as f32 * illum).round() as u8;
                    shadowed[off + 1] = (kraft[1] as f32 * illum).round() as u8;
                    shadowed[off + 2] = (kraft[2] as f32 * illum).round() as u8;
                }
                shadowed[off + 3] = 255;
            }
        }
        let _ = clean_page_lab_with_luma_hist(&mut shadowed, w, h, 0.85, ScanFilterKind::Original);
        let lit_off = (20 * w + (w - 20)) * 4;
        for (c, &expected) in kraft.iter().enumerate() {
            let got = shadowed[lit_off + c];
            let drift = (got as i32 - expected as i32).abs();
            assert!(
                drift < 10,
                "Expected lit kraft channel {c} drift < 10 from {expected}, got {got} (drift={drift})"
            );
        }
        let left_off = (20 * w + 20) * 4;
        let lr_diff = (shadowed[lit_off] as i32 - shadowed[left_off] as i32).abs();
        assert!(
            lr_diff < 12,
            "Expected kraft shadow to flatten, left R={} right R={}",
            shadowed[left_off],
            shadowed[lit_off]
        );
    }

    fn baseline_srgb_to_linear(c: u8) -> f32 {
        let v = c as f32 / 255.0;
        if v <= 0.04045 {
            v / 12.92
        } else {
            ((v + 0.055) / 1.055).powf(2.4)
        }
    }

    fn baseline_linear_to_srgb(v: f32) -> u8 {
        let clamped = v.clamp(0.0, 1.0);
        let s = if clamped <= 0.0031308 {
            clamped * 12.92
        } else {
            1.055 * clamped.powf(1.0 / 2.4) - 0.055
        };
        (s * 255.0).round().clamp(0.0, 255.0) as u8
    }

    fn baseline_lab_f(t: f32) -> f32 {
        if t > 0.008856 {
            t.cbrt()
        } else {
            7.787 * t + 16.0 / 116.0
        }
    }

    fn baseline_lab_f_inv(t: f32) -> f32 {
        let t3 = t * t * t;
        if t3 > 0.008856 {
            t3
        } else {
            (t - 16.0 / 116.0) / 7.787
        }
    }

    fn baseline_rgb_to_lab(r: u8, g: u8, b: u8) -> (f32, f32, f32) {
        let rl = baseline_srgb_to_linear(r);
        let gl = baseline_srgb_to_linear(g);
        let bl = baseline_srgb_to_linear(b);

        let x = (rl * 0.4124564 + gl * 0.3575761 + bl * 0.1804375) / 0.95047;
        let y = rl * 0.2126729 + gl * 0.7151522 + bl * 0.0721750;
        let z = (rl * 0.0193339 + gl * 0.119_192 + bl * 0.9503041) / 1.08883;

        let fx = baseline_lab_f(x);
        let fy = baseline_lab_f(y);
        let fz = baseline_lab_f(z);

        (116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz))
    }

    fn baseline_lab_to_rgb(l: f32, a: f32, b: f32) -> (u8, u8, u8) {
        let fy = (l + 16.0) / 116.0;
        let fx = fy + a / 500.0;
        let fz = fy - b / 200.0;

        let x = baseline_lab_f_inv(fx) * 0.95047;
        let y = baseline_lab_f_inv(fy);
        let z = baseline_lab_f_inv(fz) * 1.08883;

        let rl = x * 3.2404542 - y * 1.5371385 - z * 0.4985314;
        let gl = -x * 0.969_266 + y * 1.8760108 + z * 0.0415560;
        let bl = x * 0.0556434 - y * 0.2040259 + z * 1.0572252;

        (
            baseline_linear_to_srgb(rl),
            baseline_linear_to_srgb(gl),
            baseline_linear_to_srgb(bl),
        )
    }

    #[test]
    fn lab_lut_conversions_match_baseline_within_one_code_unit() {
        let mut max_rgb_diff = 0u8;
        let mut max_lab_l_diff = 0.0f32;
        let mut max_lab_ab_diff = 0.0f32;

        // 1. All 256 grayscale levels
        for v in 0u8..=255 {
            let (bl, ba, bb) = baseline_rgb_to_lab(v, v, v);
            let (ll, la, lb) = rgb_to_lab_lut(v, v, v);
            max_lab_l_diff = max_lab_l_diff.max((bl - ll).abs());
            max_lab_ab_diff = max_lab_ab_diff.max((ba - la).abs()).max((bb - lb).abs());

            let (br, bg, bbl) = baseline_lab_to_rgb(bl, ba, bb);
            let (lr, lg, lbl) = lab_to_rgb_fast(ll, la, lb);
            max_rgb_diff = max_rgb_diff
                .max(br.abs_diff(lr))
                .max(bg.abs_diff(lg))
                .max(bbl.abs_diff(lbl));
        }

        // 2. Dense 17x17x17 RGB color cube covering full gamut
        for ri in 0..=16 {
            let r = (ri * 255 / 16) as u8;
            for gi in 0..=16 {
                let g = (gi * 255 / 16) as u8;
                for bi in 0..=16 {
                    let b = (bi * 255 / 16) as u8;
                    let (bl, ba, bb) = baseline_rgb_to_lab(r, g, b);
                    let (ll, la, lb) = rgb_to_lab_lut(r, g, b);
                    max_lab_l_diff = max_lab_l_diff.max((bl - ll).abs());
                    max_lab_ab_diff = max_lab_ab_diff.max((ba - la).abs()).max((bb - lb).abs());

                    let (br, bg, bbl) = baseline_lab_to_rgb(bl, ba, bb);
                    let (lr, lg, lbl) = lab_to_rgb_fast(ll, la, lb);
                    max_rgb_diff = max_rgb_diff
                        .max(br.abs_diff(lr))
                        .max(bg.abs_diff(lg))
                        .max(bbl.abs_diff(lbl));
                }
            }
        }

        assert!(
            max_rgb_diff <= 1,
            "Expected LUT LAB round-trip within 1 RGB code unit, got max_diff={max_rgb_diff}"
        );
        assert!(
            max_lab_l_diff < 0.05 && max_lab_ab_diff < 0.05,
            "Expected LUT LAB accuracy < 0.05, got max_L={max_lab_l_diff:.5}, max_ab={max_lab_ab_diff:.5}"
        );
    }
}
