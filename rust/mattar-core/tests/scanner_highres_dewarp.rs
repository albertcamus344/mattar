use mattar_core::scanner::{
    ScanFilterKind, ScannerOptions, ScannerQuad, process_scan_page, refine_quad_highres,
};

fn rotate_pt(x: f32, y: f32, cx: f32, cy: f32, deg: f32) -> (f32, f32) {
    let r = deg.to_radians();
    let c = r.cos();
    let s = r.sin();
    let dx = x - cx;
    let dy = y - cy;
    (cx + dx * c - dy * s, cy + dx * s + dy * c)
}

fn point_in_quad(x: f32, y: f32, q: ScannerQuad) -> bool {
    let pts = q.points();
    for i in 0..4 {
        let (ax, ay) = pts[i];
        let (bx, by) = pts[(i + 1) % 4];
        if (bx - ax) * (y - ay) - (by - ay) * (x - ax) < 0.0 {
            return false;
        }
    }
    true
}

fn mean_corner_err(a: ScannerQuad, b: ScannerQuad) -> f32 {
    let pa = a.points();
    let pb = b.points();
    (0..4)
        .map(|i| ((pa[i].0 - pb[i].0).powi(2) + (pa[i].1 - pb[i].1).powi(2)).sqrt())
        .sum::<f32>()
        * 0.25
}

#[test]
fn highres_edge_snap_reduces_coarse_preview_error_below_half_percent() {
    let w = 480usize;
    let h = 640usize;
    let cx = 0.5f32;
    let cy = 0.5f32;
    let deg = 7.0f32;

    let (tl_x, tl_y) = rotate_pt(0.14, 0.12, cx, cy, deg);
    let (tr_x, tr_y) = rotate_pt(0.86, 0.12, cx, cy, deg);
    let (br_x, br_y) = rotate_pt(0.86, 0.88, cx, cy, deg);
    let (bl_x, bl_y) = rotate_pt(0.14, 0.88, cx, cy, deg);
    let gt = ScannerQuad {
        tl_x,
        tl_y,
        tr_x,
        tr_y,
        br_x,
        br_y,
        bl_x,
        bl_y,
    };

    let mut luma = vec![44u8; w * h];
    for y in 0..h {
        let ny = y as f32 / (h - 1) as f32;
        for x in 0..w {
            let nx = x as f32 / (w - 1) as f32;
            if point_in_quad(nx, ny, gt) {
                luma[y * w + x] = 236;
            }
        }
    }

    // Perturb initial preview quad by ~1.8-2.2% (simulating 128x128 preview quantization)
    let coarse = ScannerQuad {
        tl_x: gt.tl_x - 0.018,
        tl_y: gt.tl_y + 0.016,
        tr_x: gt.tr_x + 0.019,
        tr_y: gt.tr_y - 0.015,
        br_x: gt.br_x - 0.017,
        br_y: gt.br_y + 0.018,
        bl_x: gt.bl_x + 0.016,
        bl_y: gt.bl_y - 0.017,
    };
    let before_err = mean_corner_err(coarse, gt);
    assert!(before_err > 0.020);

    let refined = refine_quad_highres(&luma, w as u32, h as u32, coarse);
    let after_err = mean_corner_err(refined, gt);
    assert!(
        after_err < 0.006,
        "High-res edge snap should reduce corner error from {before_err:.4} to < 0.006, got {after_err:.4}"
    );
}

#[test]
fn highres_edge_snap_locks_book_spine_valley_precisely() {
    let w = 480usize;
    let h = 640usize;
    let mut luma = vec![46u8; w * h];
    let spine_x = 0.24f32;

    for y in 0..h {
        let ny = y as f32 / (h - 1) as f32;
        for x in 0..w {
            let nx = x as f32 / (w - 1) as f32;
            if (0.04..=0.90).contains(&nx) && (0.10..=0.90).contains(&ny) {
                let d_spine = (nx - spine_x).abs();
                let dip = 115.0 * (-((d_spine / 0.018).powi(2))).exp();
                luma[y * w + x] = (232.0 - dip).clamp(30.0, 245.0) as u8;
            }
        }
    }

    let gt = ScannerQuad {
        tl_x: spine_x,
        tl_y: 0.10,
        tr_x: 0.90,
        tr_y: 0.10,
        br_x: 0.90,
        br_y: 0.90,
        bl_x: spine_x,
        bl_y: 0.90,
    };
    let coarse = ScannerQuad {
        tl_x: spine_x + 0.019,
        tl_y: 0.116,
        tr_x: 0.884,
        tr_y: 0.086,
        br_x: 0.915,
        br_y: 0.916,
        bl_x: spine_x - 0.017,
        bl_y: 0.884,
    };

    let refined = refine_quad_highres(&luma, w as u32, h as u32, coarse);
    let after_err = mean_corner_err(refined, gt);
    assert!(
        after_err < 0.008,
        "High-res book spine snap should tighten error to < 0.008, got {after_err:.4}, quad={refined:?}"
    );
}

#[test]
fn highres_refinement_preserves_gt_on_low_contrast_and_dark_bordered_pages() {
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

    let render = |page: u8, desk: u8, border_ink: u8| -> Vec<u8> {
        let mut luma = vec![desk; w * h];
        for y in 0..h {
            let ny = y as f32 / (h - 1) as f32;
            for x in 0..w {
                let nx = x as f32 / (w - 1) as f32;
                if nx >= gt.tl_x && nx <= gt.tr_x && ny >= gt.tl_y && ny <= gt.bl_y {
                    let mut v = page;
                    let bx0 = gt.tl_x + 0.025;
                    let bx1 = gt.tr_x - 0.025;
                    let by0 = gt.tl_y + 0.025;
                    let by1 = gt.bl_y - 0.025;
                    if nx >= bx0
                        && nx <= bx1
                        && ny >= by0
                        && ny <= by1
                        && ((nx - bx0).abs() < 0.005
                            || (bx1 - nx).abs() < 0.005
                            || (ny - by0).abs() < 0.005
                            || (by1 - ny).abs() < 0.005)
                    {
                        v = border_ink;
                    }
                    luma[y * w + x] = v;
                }
            }
        }
        luma
    };

    // Low-contrast page (232 vs 200) with dark inner printed border (24)
    let low_contrast = render(232, 200, 24);
    let refined_low = refine_quad_highres(&low_contrast, w as u32, h as u32, gt);
    let low_err = mean_corner_err(refined_low, gt);
    assert!(
        low_err < 0.005,
        "Low-contrast GT should stay within 0.5% error, got {:.2}%, quad={refined_low:?}",
        low_err * 100.0
    );

    // Dark document (48 vs 212) with bright inner printed border (224)
    let dark_doc = render(48, 212, 224);
    let refined_dark = refine_quad_highres(&dark_doc, w as u32, h as u32, gt);
    let dark_err = mean_corner_err(refined_dark, gt);
    assert!(
        dark_err < 0.005,
        "Dark-document GT should stay within 0.5% error, got {:.2}%, quad={refined_dark:?}",
        dark_err * 100.0
    );
}

#[test]
fn dual_cue_dewarp_flattens_sparse_curved_title_page_without_text_lines() {
    let w = 360usize;
    let h = 480usize;
    let mut rgba = vec![255u8; w * h * 4];

    // Sparse book title page: NO full-width text lines, only a small centered diagram box
    // and arched top/bottom physical paper borders (sagitta ~3.8% of page height) over dark margin.
    for y in 0..h {
        let v = y as f32 / (h - 1) as f32;
        for x in 0..w {
            let u = x as f32 / (w - 1) as f32;
            let arch = 0.042 * (1.0 - (2.0 * (u - 0.5)).powi(2)); // peaks at center u=0.5
            let top_edge = 0.055 + arch;
            let bot_edge = 0.945 - arch;
            let val = if v < top_edge || v > bot_edge {
                45u8 // dark desk/shadow outside arched book edge
            } else if u > 0.36 && u < 0.64 && v > 0.42 && v < 0.58 {
                90u8 // small centered diagram
            } else {
                235u8 // white paper
            };
            let off = (y * w + x) * 4;
            rgba[off] = val;
            rgba[off + 1] = val;
            rgba[off + 2] = val;
            rgba[off + 3] = 255;
        }
    }

    let opts = ScannerOptions {
        quad: ScannerQuad::full_frame(),
        rotation_deg: 0,
        filter: ScanFilterKind::Original,
        clean_page: false,
        clean_strength: 0.0,
        flatten_page: true,
        flatten_strength: 0.90,
        remove_fingers: false,
        max_output_long_edge: 480,
    };

    let res = process_scan_page(&rgba, w as u32, h as u32, &opts, None, None).expect("process ok");
    assert!(
        res.dewarp_stats.applied,
        "Expected dual-cue dewarp to activate on sparse curved book page: {:?}",
        res.dewarp_stats
    );
    assert!(
        res.dewarp_stats.curvature_score >= 0.025,
        "Expected measured boundary curvature >= 0.025, got {}",
        res.dewarp_stats.curvature_score
    );
}

#[test]
fn dual_cue_dewarp_still_bypasses_flat_sparse_page() {
    let w = 320usize;
    let h = 420usize;
    let mut rgba = vec![240u8; w * h * 4];
    for y in 0..h {
        let v = y as f32 / (h - 1) as f32;
        for x in 0..w {
            let off = (y * w + x) * 4;
            let val = if v < 0.05 || v > 0.95 { 45u8 } else { 238u8 };
            rgba[off] = val;
            rgba[off + 1] = val;
            rgba[off + 2] = val;
            rgba[off + 3] = 255;
        }
    }

    let opts = ScannerOptions {
        quad: ScannerQuad::full_frame(),
        rotation_deg: 0,
        filter: ScanFilterKind::Original,
        clean_page: false,
        clean_strength: 0.0,
        flatten_page: true,
        flatten_strength: 0.85,
        remove_fingers: false,
        max_output_long_edge: 420,
    };

    let res = process_scan_page(&rgba, w as u32, h as u32, &opts, None, None).expect("process ok");
    assert!(
        !res.dewarp_stats.applied,
        "Flat sparse page with straight borders should bypass dewarping: {:?}",
        res.dewarp_stats
    );
}

#[test]
fn flat_sidebar_page_bypasses_flatten_page_unchanged() {
    let w = 480usize;
    let h = 640usize;
    let sidebar_w = w * 15 / 100;
    let mut rgba = vec![245u8; w * h * 4];
    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            let val = if x < sidebar_w { 160u8 } else { 245u8 };
            rgba[off] = val;
            rgba[off + 1] = val;
            rgba[off + 2] = val;
            rgba[off + 3] = 255;
        }
    }

    let (out, stats) = mattar_core::scanner::dewarp::flatten_page(&rgba, w, h, 1.0);
    assert!(
        !stats.applied,
        "Flat luma-160 sidebar page must bypass flatten_page: {stats:?}"
    );
    assert!(
        stats.curvature_score < 0.012,
        "Expected zero/flat curvature score, got {}",
        stats.curvature_score
    );
    assert_eq!(
        out, rgba,
        "Bypassed flat sidebar page must be returned pixel-for-pixel unchanged without bleaching"
    );
}

#[test]
fn curved_two_column_page_activates_flatten_page() {
    let w = 480usize;
    let h = 640usize;
    let mut rgba = vec![245u8; w * h * 4];

    // Two-column layout with a blank center gutter (u in 0.41..0.59) and 4%-bowed text lines.
    let bow_amp = 0.04 * h as f32;
    let left_x0 = (w as f32 * 0.08) as usize;
    let left_x1 = (w as f32 * 0.41) as usize;
    let right_x0 = (w as f32 * 0.59) as usize;
    let right_x1 = (w as f32 * 0.92) as usize;

    for line_idx in 1..=9 {
        let base_y = (h as f32) * (0.10 + line_idx as f32 * 0.08);
        for &(x0, x1) in &[(left_x0, left_x1), (right_x0, right_x1)] {
            for x in x0..x1 {
                if (x / 16) % 5 == 4 {
                    continue;
                }
                let u = x as f32 / (w - 1) as f32;
                let dy = bow_amp * (1.0 - (2.0 * u - 1.0).powi(2));
                let cy = (base_y + dy).round() as isize;
                for t in -2..=2 {
                    let yy = cy + t;
                    if yy >= 0 && (yy as usize) < h {
                        let off = (yy as usize * w + x) * 4;
                        rgba[off] = 28;
                        rgba[off + 1] = 28;
                        rgba[off + 2] = 28;
                        rgba[off + 3] = 255;
                    }
                }
            }
        }
    }

    let (out, stats) = mattar_core::scanner::dewarp::flatten_page(&rgba, w, h, 1.0);
    assert!(
        stats.applied,
        "4%-bowed two-column page with blank center gutter should activate flatten_page: {stats:?}"
    );
    assert!(
        stats.curvature_score >= 0.02,
        "Expected positive curvature_score >= 0.02 for 4%-bowed two-column page, got {}",
        stats.curvature_score
    );
    assert_eq!(out.len(), rgba.len());
}
