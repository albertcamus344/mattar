use mattar_core::scanner::warp::{warp_perspective_bicubic, warp_rotate_and_dewarp_fused};
use mattar_core::scanner::{
    detect_page_quad, process_scan_page, refine_quad_highres, solve_quad_from_mask,
    NeuralDewarpGrid, ScanFilterKind, ScannerOptions, ScannerQuad, QUAD_COORD_MAX, QUAD_COORD_MIN,
};

fn rotate_pt(x: f32, y: f32, cx: f32, cy: f32, deg: f32) -> (f32, f32) {
    let r = deg.to_radians();
    let c = r.cos();
    let s = r.sin();
    let dx = x - cx;
    let dy = y - cy;
    (cx + dx * c - dy * s, cy + dx * s + dy * c)
}

fn rgba_to_luma(rgba: &[u8], w: usize, h: usize) -> Vec<u8> {
    let mut luma = vec![0u8; w * h];
    for (dst, px) in luma.iter_mut().zip(rgba.as_chunks::<4>().0) {
        *dst = ((px[0] as u32 * 77 + px[1] as u32 * 150 + px[2] as u32 * 29) >> 8) as u8;
    }
    luma
}

fn mean_corner_err(a: ScannerQuad, b: ScannerQuad) -> f32 {
    let pa = a.points();
    let pb = b.points();
    (0..4)
        .map(|i| ((pa[i].0 - pb[i].0).powi(2) + (pa[i].1 - pb[i].1).powi(2)).sqrt())
        .sum::<f32>()
        * 0.25
}

fn corner_angles_deg(q: ScannerQuad) -> [f32; 4] {
    let pts = q.points();
    let mut angles = [0.0f32; 4];
    for i in 0..4 {
        let (px, py) = pts[(i + 3) % 4];
        let (cx, cy) = pts[i];
        let (nx, ny) = pts[(i + 1) % 4];
        let v1x = px - cx;
        let v1y = py - cy;
        let v2x = nx - cx;
        let v2y = ny - cy;
        let n1 = (v1x * v1x + v1y * v1y).sqrt().max(1e-6);
        let n2 = (v2x * v2x + v2y * v2y).sqrt().max(1e-6);
        let cos_a = ((v1x * v2x + v1y * v2y) / (n1 * n2)).clamp(-1.0, 1.0);
        angles[i] = cos_a.acos().to_degrees();
    }
    angles
}

fn max_angle_distortion_deg(a: ScannerQuad, b: ScannerQuad) -> f32 {
    let aa = corner_angles_deg(a);
    let ab = corner_angles_deg(b);
    (0..4).map(|i| (aa[i] - ab[i]).abs()).fold(0.0f32, f32::max)
}

#[test]
fn tilted_open_textbook_preserves_off_frame_corner_below_015_pct_error() {
    let w = 320usize;
    let h = 400usize;
    let tilt_deg = 15.0f32;
    let spine_x_rel = 0.28f32;
    let cx = 0.5f32;
    let cy = 0.5f32;
    let r = (-tilt_deg).to_radians();
    let c = r.cos();
    let s = r.sin();

    let mut rgba = vec![255u8; w * h * 4];
    for py in 0..h {
        let ny = py as f32 / (h - 1) as f32;
        for px in 0..w {
            let nx = px as f32 / (w - 1) as f32;
            let dx = nx - cx;
            let dy = ny - cy;
            let lx = cx + dx * c - dy * s;
            let ly = cy + dx * s + dy * c;

            let off = (py * w + px) * 4;
            if (0.04..=0.94).contains(&lx) && (0.08..=0.92).contains(&ly) {
                let d_spine = (lx - spine_x_rel).abs();
                let spine_dip = 115.0 * (-((d_spine / 0.022).powi(2))).exp();
                let shadow = if nx + ny > 1.15 { 42.0 } else { 0.0 };
                let mut val = 232.0 - spine_dip - shadow;
                if d_spine > 0.07 && lx < 0.88 && ly > 0.16 && ly < 0.84 {
                    let phase = ((ly - 0.08) * 26.0) % 1.0;
                    if phase < 0.20 && ((lx * 44.0) as i32 % 6) != 0 {
                        val -= 90.0;
                    }
                }
                let v = val.clamp(20.0, 250.0) as u8;
                rgba[off] = v;
                rgba[off + 1] = v.saturating_sub(4);
                rgba[off + 2] = v.saturating_sub(14);
                rgba[off + 3] = 255;
            } else {
                rgba[off] = 52;
                rgba[off + 1] = 46;
                rgba[off + 2] = 40;
                rgba[off + 3] = 255;
            }
        }
    }

    let luma = rgba_to_luma(&rgba, w, h);
    let det = detect_page_quad(&luma, w as u32, h as u32, None, 0.0);
    assert!(det.detected && det.spine_detected, "det={det:?}");

    let refined = refine_quad_highres(&luma, w as u32, h as u32, det.quad);
    let (tl_x, tl_y) = rotate_pt(spine_x_rel, 0.08, cx, cy, tilt_deg);
    let (tr_x, tr_y) = rotate_pt(0.94, 0.08, cx, cy, tilt_deg);
    let (br_x, br_y) = rotate_pt(0.94, 0.92, cx, cy, tilt_deg);
    let (bl_x, bl_y) = rotate_pt(spine_x_rel, 0.92, cx, cy, tilt_deg);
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

    assert!(
        gt.tr_x > 1.02,
        "Sanity check: GT top-right corner must be off-frame, got {}",
        gt.tr_x
    );
    assert!(
        refined.tr_x > 1.02 && refined.is_within_bounds(),
        "Expected off-frame TR corner preserved within bounds, got {refined:?}"
    );

    let err = mean_corner_err(refined, gt);
    let max_ang = max_angle_distortion_deg(refined, gt);
    assert!(
        err < 0.0015,
        "Expected mean corner error < 0.15% (0.0015), got {err:.5} (refined={refined:?}, gt={gt:?})"
    );
    assert!(
        max_ang < 1.0,
        "Expected max angle distortion < 1.0 deg, got {max_ang:.3} deg"
    );
}

#[test]
fn edge_clipped_tilted_loose_page_preserves_collinearity_and_low_angle_distortion() {
    let w = 360usize;
    let h = 480usize;
    let tilt_deg = 16.0f32;
    let cx = 0.5f32;
    let cy = 0.5f32;
    let r = (-tilt_deg).to_radians();
    let c = r.cos();
    let s = r.sin();

    // Tilted sheet whose TR (~1.04) and BL (~-0.04) extend slightly past the left/right edges
    let x0 = 0.06f32;
    let x1 = 0.94f32;
    let y0 = 0.09f32;
    let y1 = 0.91f32;

    let mut luma = vec![42u8; w * h];
    for py in 0..h {
        let ny = py as f32 / (h - 1) as f32;
        for px in 0..w {
            let nx = px as f32 / (w - 1) as f32;
            let dx = nx - cx;
            let dy = ny - cy;
            let lx = cx + dx * c - dy * s;
            let ly = cy + dx * s + dy * c;
            if (x0..=x1).contains(&lx) && (y0..=y1).contains(&ly) {
                luma[py * w + px] = 236;
            }
        }
    }

    let (tl_x, tl_y) = rotate_pt(x0, y0, cx, cy, tilt_deg);
    let (tr_x, tr_y) = rotate_pt(x1, y0, cx, cy, tilt_deg);
    let (br_x, br_y) = rotate_pt(x1, y1, cx, cy, tilt_deg);
    let (bl_x, bl_y) = rotate_pt(x0, y1, cx, cy, tilt_deg);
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
    assert!(gt.tr_x > 1.02 && gt.bl_x < -0.02);

    let det = detect_page_quad(&luma, w as u32, h as u32, None, 0.0);
    assert!(det.detected, "Expected detection on clipped tilted page");
    let refined = refine_quad_highres(&luma, w as u32, h as u32, det.quad);

    assert!(
        refined.tr_x > 1.01 && refined.bl_x < -0.01 && refined.is_within_bounds(),
        "Expected both off-frame corners preserved, got {refined:?}"
    );
    let max_ang = max_angle_distortion_deg(refined, gt);
    assert!(
        max_ang < 1.0,
        "Expected max angle distortion < 1.0 deg on edge-clipped tilted page, got {max_ang:.3} deg"
    );
}

#[test]
fn solve_quad_from_mask_preserves_bounded_off_frame_intersections() {
    let w = 256usize;
    let h = 256usize;
    let tilt_deg = 14.0f32;
    let cx = 0.5f32;
    let cy = 0.5f32;
    let r = (-tilt_deg).to_radians();
    let c = r.cos();
    let s = r.sin();

    // Tilted rectangle extending slightly beyond x=1.0 at TR and x=0.0 at BL
    let x0 = 0.06f32;
    let x1 = 0.94f32;
    let y0 = 0.12f32;
    let y1 = 0.88f32;

    let mut mask = vec![0u8; w * h];
    for py in 0..h {
        let ny = py as f32 / (h - 1) as f32;
        for px in 0..w {
            let nx = px as f32 / (w - 1) as f32;
            let dx = nx - cx;
            let dy = ny - cy;
            let lx = cx + dx * c - dy * s;
            let ly = cy + dx * s + dy * c;
            if (x0..=x1).contains(&lx) && (y0..=y1).contains(&ly) {
                mask[py * w + px] = 255;
            }
        }
    }

    let (tl_x, tl_y) = rotate_pt(x0, y0, cx, cy, tilt_deg);
    let (tr_x, tr_y) = rotate_pt(x1, y0, cx, cy, tilt_deg);
    let (br_x, br_y) = rotate_pt(x1, y1, cx, cy, tilt_deg);
    let (bl_x, bl_y) = rotate_pt(x0, y1, cx, cy, tilt_deg);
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

    let res = solve_quad_from_mask(&mask, w as u32, h as u32);
    assert!(res.detected, "Expected mask solver detection: {res:?}");
    assert!(
        res.quad.is_within_bounds(),
        "Solved quad must stay within shared bounds: {:?}",
        res.quad
    );
    assert!(
        res.quad.tr_x > 1.01 && res.quad.bl_x < -0.01,
        "Expected off-frame intersections preserved without [0, 1] clamping, got {:?}",
        res.quad
    );
    let max_ang = max_angle_distortion_deg(res.quad, gt);
    assert!(
        max_ang < 1.0,
        "Expected mask solver max angle distortion < 1.0 deg, got {max_ang:.3} deg"
    );
}

#[test]
fn visible_intersection_area_and_bounds_guardrails() {
    let in_frame = ScannerQuad {
        tl_x: 0.1,
        tl_y: 0.1,
        tr_x: 0.9,
        tr_y: 0.1,
        br_x: 0.9,
        br_y: 0.9,
        bl_x: 0.1,
        bl_y: 0.9,
    };
    assert!(in_frame.is_within_bounds());
    assert!((in_frame.visible_intersection_area() - 0.64).abs() < 1e-4);

    // Extending 0.10 beyond right edge: total area = 0.9 * 0.8 = 0.72, visible = 0.8 * 0.8 = 0.64
    let off_right = ScannerQuad {
        tl_x: 0.2,
        tl_y: 0.1,
        tr_x: 1.1,
        tr_y: 0.1,
        br_x: 1.1,
        br_y: 0.9,
        bl_x: 0.2,
        bl_y: 0.9,
    };
    assert!(off_right.is_within_bounds());
    assert!((off_right.area() - 0.72).abs() < 1e-4);
    assert!((off_right.visible_intersection_area() - 0.64).abs() < 1e-4);

    // Out-of-bounds runaway corner (> 1.15) or NaN
    let runaway = ScannerQuad {
        tr_x: QUAD_COORD_MAX + 0.05,
        ..in_frame
    };
    assert!(!runaway.is_within_bounds());

    let negative_runaway = ScannerQuad {
        tl_x: QUAD_COORD_MIN - 0.05,
        ..in_frame
    };
    assert!(!negative_runaway.is_within_bounds());

    let nan_quad = ScannerQuad {
        tl_x: f32::NAN,
        ..in_frame
    };
    assert!(!nan_quad.is_within_bounds());
    assert_eq!(nan_quad.visible_intersection_area(), 0.0);
}

#[test]
fn warp_with_off_frame_corners_fills_cleanly_without_dark_border_smear() {
    let sw = 160usize;
    let sh = 200usize;
    // Dark desk frame (RGB 30, 28, 25) around bright paper interior (RGB 238, 236, 230)
    let mut src = vec![255u8; sw * sh * 4];
    for y in 0..sh {
        for x in 0..sw {
            let off = (y * sw + x) * 4;
            let on_border = x < 8 || x >= sw - 8 || y < 8 || y >= sh - 8;
            if on_border {
                src[off] = 30;
                src[off + 1] = 28;
                src[off + 2] = 25;
            } else {
                src[off] = 238;
                src[off + 1] = 236;
                src[off + 2] = 230;
            }
            src[off + 3] = 255;
        }
    }

    let off_frame_quad = ScannerQuad {
        tl_x: -0.12,
        tl_y: -0.08,
        tr_x: 1.12,
        tr_y: 0.04,
        br_x: 1.06,
        br_y: 1.10,
        bl_x: -0.05,
        bl_y: 1.05,
    };
    assert!(off_frame_quad.is_within_bounds());

    let (warped, dw, dh) = warp_perspective_bicubic(&src, sw, sh, off_frame_quad, 320);
    assert!(dw >= 64 && dh >= 64);

    // Extreme output corners map outside [0, sw-1] x [0, sh-1] and must fill cleanly with white
    // instead of smearing the dark (30, 28, 25) border pixels.
    let corner_offsets = [
        0usize,
        (dw - 1) * 4,
        ((dh - 1) * dw) * 4,
        ((dh - 1) * dw + (dw - 1)) * 4,
    ];
    for off in corner_offsets {
        assert!(
            warped[off] >= 250 && warped[off + 1] >= 250 && warped[off + 2] >= 250,
            "Expected clean white fill at out-of-frame corner, got RGB=({}, {}, {})",
            warped[off],
            warped[off + 1],
            warped[off + 2]
        );
    }

    // Also verify fused neural dewarp + rotation + warp path completes cleanly with no dark smear
    let grid_w = 5usize;
    let grid_h = 5usize;
    let mut coords = Vec::with_capacity(grid_w * grid_h * 2);
    for gy in 0..grid_h {
        let v = -1.0 + 2.0 * (gy as f32 / (grid_h - 1) as f32);
        for gx in 0..grid_w {
            let u = -1.0 + 2.0 * (gx as f32 / (grid_w - 1) as f32);
            // Slight curvature (> 0.010 mean disp) so fused dewarp loop executes
            coords.push(u);
            coords.push(v + 0.03 * (1.0 - u * u));
        }
    }
    let neural_grid = NeuralDewarpGrid {
        grid_w: grid_w as u32,
        grid_h: grid_h as u32,
        coords,
    };
    let (fused, fw, fh, _) =
        warp_rotate_and_dewarp_fused(&src, sw, sh, off_frame_quad, 90, 320, &neural_grid, 1.0);
    assert!(fw >= 64 && fh >= 64);
    assert!(
        fused[0] >= 250 && fused[1] >= 250 && fused[2] >= 250,
        "Expected clean white fill in fused warp corner, got RGB=({}, {}, {})",
        fused[0],
        fused[1],
        fused[2]
    );

    // Full end-to-end process_scan_page with off-frame quad
    let opts = ScannerOptions {
        quad: off_frame_quad,
        rotation_deg: 0,
        filter: ScanFilterKind::Original,
        clean_page: false,
        clean_strength: 0.0,
        flatten_page: true,
        flatten_strength: 0.6,
        remove_fingers: false,
        max_output_long_edge: 320,
    };
    let e2e = process_scan_page(&src, sw as u32, sh as u32, &opts, None, None)
        .expect("process_scan_page with off-frame quad");
    assert!(e2e.width >= 64 && e2e.height >= 64);
}
