use mattar_core::scanner::{
    ScanFilterKind, ScannerOptions, ScannerQuad, measure_luma_sharpness, process_scan_page,
    solve_quad_from_mask,
};

#[test]
fn huber_quad_solver_recovers_occluded_corner_from_mask() {
    let w = 160u32;
    let h = 200u32;
    let mut mask = vec![0u8; (w * h) as usize];
    for y in 20..180 {
        for x in 16..144 {
            // Simulate a thumb notch occluding the bottom-right corner
            if x > 128 && y > 164 {
                continue;
            }
            mask[(y * w + x) as usize] = 255;
        }
    }

    let res = solve_quad_from_mask(&mask, w, h);
    assert!(
        res.detected,
        "Expected mask quad detection, conf={}",
        res.confidence
    );
    assert!(
        (res.quad.tl_x - 16.0 / 159.0).abs() < 0.03,
        "tl_x={}",
        res.quad.tl_x
    );
    assert!(
        (res.quad.br_x - 143.0 / 159.0).abs() < 0.04,
        "br_x={}",
        res.quad.br_x
    );
    assert!(
        (res.quad.br_y - 179.0 / 199.0).abs() < 0.04,
        "br_y={}",
        res.quad.br_y
    );
}

#[test]
fn laplacian_sharpness_distinguishes_sharp_vs_blurred() {
    let w = 120u32;
    let h = 120u32;
    let mut sharp = vec![240u8; (w * h) as usize];
    let blurred = vec![200u8; (w * h) as usize];
    // High-contrast text-like stripes
    for y in 20..100 {
        if y % 6 == 0 {
            for x in 20..100 {
                sharp[(y * w + x) as usize] = 20;
            }
        }
    }

    let q = ScannerQuad::full_frame();
    let s_sharp = measure_luma_sharpness(&sharp, w, h, q);
    let s_blur = measure_luma_sharpness(&blurred, w, h, q);
    assert!(s_sharp > 1000.0, "Expected high sharpness, got {s_sharp}");
    assert!(
        s_blur < 1.0,
        "Expected near-zero sharpness on flat frame, got {s_blur}"
    );
}

#[test]
fn lab_cleaning_removes_shadow_and_telea_removes_edge_thumb_only() {
    let w = 240u32;
    let h = 320u32;
    let mut rgba = vec![255u8; (w * h * 4) as usize];

    for y in 0..h {
        for x in 0..w {
            let off = ((y * w + x) * 4) as usize;
            // Uneven shadow gradient across the page (135 left -> 240 right)
            let base = (135 + (x * 105) / w).min(255) as u8;
            rgba[off] = base;
            rgba[off + 1] = base;
            rgba[off + 2] = base;
            rgba[off + 3] = 255;

            // Skin-colored thumb intruding from the right border with cylindrical 3D shading
            let dx = (x as f32 - 232.0) / 26.0;
            let dy = (y as f32 - 160.0) / 32.0;
            if dx * dx + dy * dy <= 1.0 {
                let shade = 0.85 + 0.15 * (1.0 - dy * dy).max(0.0).sqrt();
                rgba[off] = (206.0 * shade).round() as u8;
                rgba[off + 1] = (148.0 * shade).round() as u8;
                rgba[off + 2] = (118.0 * shade).round() as u8;
            }

            // Interior skin-colored photo square (must NOT be removed!)
            if (90..130).contains(&x) && (100..140).contains(&y) {
                rgba[off] = 206;
                rgba[off + 1] = 148;
                rgba[off + 2] = 118;
            }
        }
    }

    let opts = ScannerOptions {
        quad: ScannerQuad::full_frame(),
        rotation_deg: 0,
        filter: ScanFilterKind::Original,
        clean_page: true,
        clean_strength: 0.9,
        flatten_page: true,
        flatten_strength: 0.7,
        remove_fingers: true,
        max_output_long_edge: 1200,
    };

    let out = process_scan_page(&rgba, w, h, &opts, None, None).expect("pipeline succeeds");
    assert!(
        out.finger_stats.fingers_detected,
        "Expected border thumb detection"
    );

    // Check thumb pixel was inpainted to bright paper
    let thumb_off = ((160 * out.width + 225) * 4) as usize;
    assert!(
        out.rgba[thumb_off] > 210 && out.rgba[thumb_off + 2] > 200,
        "Expected thumb to be cleaned, got RGB=({},{},{})",
        out.rgba[thumb_off],
        out.rgba[thumb_off + 1],
        out.rgba[thumb_off + 2]
    );

    // Check interior portrait pixel preserved its warm skin hue (R significantly > B)
    let photo_off = ((120 * out.width + 110) * 4) as usize;
    assert!(
        out.rgba[photo_off] > out.rgba[photo_off + 2] + 35,
        "Interior skin portrait should not be erased, got RGB=({},{},{})",
        out.rgba[photo_off],
        out.rgba[photo_off + 1],
        out.rgba[photo_off + 2]
    );

    // Check left shadowed paper was brightened near right paper
    let left_off = ((40 * out.width + 24) * 4) as usize;
    let right_off = ((40 * out.width + 210) * 4) as usize;
    assert!(
        out.rgba[left_off] > 205,
        "Expected left shadow to lift, got {}",
        out.rgba[left_off]
    );
    assert!(
        (out.rgba[left_off] as i32 - out.rgba[right_off] as i32).abs() < 30,
        "Expected uniform LAB cleaning across left/right"
    );
}

/// Projects a 3D rectangle of width `page_w` and height `page_h` centered at `(0, 0, z_center)`,
/// rotated by `pitch_deg` around the X-axis and `yaw_deg` around the Y-axis, using pinhole focal
/// length `focal_px` and principal point `(sw / 2, sh / 2)`.
fn project_tilted_page_quad(
    (sw, sh): (usize, usize),
    focal_px: f64,
    (page_w, page_h): (f64, f64),
    z_center: f64,
    (pitch_deg, yaw_deg): (f64, f64),
) -> ScannerQuad {
    let pitch = pitch_deg.to_radians();
    let yaw = yaw_deg.to_radians();
    let (sp, cp) = pitch.sin_cos();
    let (sy, cy) = yaw.sin_cos();

    let hw = page_w * 0.5;
    let hh = page_h * 0.5;
    // TL, TR, BR, BL in page-local coordinates (x right, y down)
    let corners = [(-hw, -hh), (hw, -hh), (hw, hh), (-hw, hh)];

    let cx = sw as f64 * 0.5;
    let cy_img = sh as f64 * 0.5;
    let s_wf = (sw - 1).max(1) as f64;
    let s_hf = (sh - 1).max(1) as f64;

    let mut norm = [(0.0f32, 0.0f32); 4];
    for (i, &(px, py)) in corners.iter().enumerate() {
        // Rotate around X (pitch): top moves farther (+z), bottom moves closer (-z)
        let y1 = py * cp;
        let z1 = -py * sp;
        // Rotate around Y (yaw)
        let x2 = px * cy + z1 * sy;
        let y2 = y1;
        let z2 = -px * sy + z1 * cy + z_center;

        let u = cx + focal_px * (x2 / z2);
        let v = cy_img + focal_px * (y2 / z2);
        norm[i] = ((u / s_wf) as f32, (v / s_hf) as f32);
    }

    ScannerQuad {
        tl_x: norm[0].0,
        tl_y: norm[0].1,
        tr_x: norm[1].0,
        tr_y: norm[1].1,
        br_x: norm[2].0,
        br_y: norm[2].1,
        bl_x: norm[3].0,
        bl_y: norm[3].1,
    }
}

#[test]
fn warp_perspective_recovers_a4_aspect_ratio_across_pitch_tilts() {
    use mattar_core::scanner::warp::warp_perspective_bicubic;

    let sw = 1000usize;
    let sh = 1400usize;
    let src = vec![240u8; sw * sh * 4];
    let focal = sw as f64;
    let true_ratio = 1.4143f64; // A4 H/W (297 / 210)
    let page_w = 210.0;
    let page_h = page_w * true_ratio;
    let z_center = 550.0;

    for pitch_deg in [0.0, 20.0, 30.0, 40.0, 50.0] {
        let quad = project_tilted_page_quad(
            (sw, sh),
            focal,
            (page_w, page_h),
            z_center,
            (pitch_deg, 0.0),
        );
        let (_out, dst_w, dst_h) = warp_perspective_bicubic(&src, sw, sh, quad, 2000);
        let got_ratio = dst_h as f64 / dst_w as f64;
        let rel_err = ((got_ratio - true_ratio) / true_ratio).abs();
        assert!(
            rel_err < 0.05,
            "pitch={pitch_deg}°: expected H/W within 5% of {true_ratio:.4}, got {got_ratio:.4} ({dst_w}x{dst_h}, err={:.2}%)",
            rel_err * 100.0
        );
    }
}

#[test]
fn warp_perspective_recovers_a4_aspect_ratio_with_combined_pitch_and_yaw() {
    use mattar_core::scanner::warp::warp_perspective_bicubic;

    let sw = 1000usize;
    let sh = 1400usize;
    let src = vec![240u8; sw * sh * 4];
    // Use a non-default focal length (1.35 * sw) to verify focal length is solved from convergence
    let focal = sw as f64 * 1.35;
    let true_ratio = 1.4143f64;
    let page_w = 210.0;
    let page_h = page_w * true_ratio;
    let z_center = 720.0;

    let quad = project_tilted_page_quad((sw, sh), focal, (page_w, page_h), z_center, (30.0, 22.0));
    let (_out, dst_w, dst_h) = warp_perspective_bicubic(&src, sw, sh, quad, 2000);
    let got_ratio = dst_h as f64 / dst_w as f64;
    let rel_err = ((got_ratio - true_ratio) / true_ratio).abs();
    assert!(
        rel_err < 0.05,
        "combined pitch=30°, yaw=22°: expected H/W within 5% of {true_ratio:.4}, got {got_ratio:.4} ({dst_w}x{dst_h}, err={:.2}%)",
        rel_err * 100.0
    );
}

#[test]
fn warp_perspective_clamps_extreme_quad_and_respects_max_long_edge() {
    use mattar_core::scanner::warp::warp_perspective_bicubic;

    let sw = 800usize;
    let sh = 1000usize;
    let src = vec![200u8; sw * sh * 4];
    // Extreme synthetic trapezoid that would otherwise produce an exaggerated projective ratio
    let extreme_quad = ScannerQuad {
        tl_x: 0.44,
        tl_y: 0.10,
        tr_x: 0.56,
        tr_y: 0.10,
        br_x: 0.92,
        br_y: 0.90,
        bl_x: 0.08,
        bl_y: 0.90,
    };

    let (_out, dst_w, dst_h) = warp_perspective_bicubic(&src, sw, sh, extreme_quad, 900);
    let ratio = dst_h as f64 / dst_w as f64;
    assert!(
        dst_w >= 64 && dst_h >= 64,
        "dims below 64px guard: {dst_w}x{dst_h}"
    );
    assert!(
        dst_w.max(dst_h) <= 900,
        "exceeded max_long_edge: {dst_w}x{dst_h}"
    );
    assert!(
        (0.14..=6.55).contains(&ratio),
        "expected clamped ratio in [0.15, 6.5], got {ratio:.3} ({dst_w}x{dst_h})"
    );
}

fn make_1px_horizontal_lines_rgba(w: usize, h: usize, pitch: usize) -> Vec<u8> {
    let mut src = vec![255u8; w * h * 4];
    for y in 0..h {
        if y % pitch == 0 {
            let row = y * w * 4;
            for x in 0..w {
                let off = row + x * 4;
                src[off] = 0;
                src[off + 1] = 0;
                src[off + 2] = 0;
            }
        }
    }
    src
}

#[test]
fn warp_bicubic_4x_downscale_preserves_1px_lines_without_moire() {
    use mattar_core::scanner::dewarp::{DewarpGrid, GRID_N};
    use mattar_core::scanner::warp::{
        prepare_warp, warp_perspective_bicubic, warp_with_optional_dewarp_bicubic,
    };

    let sw = 1600usize;
    let sh = 2000usize;
    let src = make_1px_horizontal_lines_rgba(sw, sh, 4);

    // 4x full-frame downscale: 1600x2000 -> 400x500
    let (out, dst_w, dst_h) =
        warp_perspective_bicubic(&src, sw, sh, ScannerQuad::full_frame(), 500);
    assert_eq!((dst_w, dst_h), (400, 500));

    let mut min_luma = 255u8;
    let mut max_luma = 0u8;
    let mut vanishing_rows = 0usize;
    let mid_x = dst_w / 2;
    for y in 20..(dst_h - 20) {
        let off = (y * dst_w + mid_x) * 4;
        let luma = out[off];
        min_luma = min_luma.min(luma);
        max_luma = max_luma.max(luma);
        if luma > 220 {
            vanishing_rows += 1;
        }
    }
    assert_eq!(
        vanishing_rows, 0,
        "Expected zero vanishing rows in 4x downscale, got {vanishing_rows} (range {min_luma}..={max_luma})"
    );
    assert!(
        min_luma >= 175 && max_luma <= 208,
        "Expected uniform ~191 luma for 1px/4px lines at 4x downscale, got {min_luma}..={max_luma}"
    );

    // Also verify the dewarp-grid branch of warp_with_optional_dewarp_bicubic
    let prepared = prepare_warp(sw, sh, ScannerQuad::full_frame(), 500, 0).expect("prepared");
    let grid_len = (GRID_N + 1) * (GRID_N + 1);
    let mut dx = vec![0.0f32; grid_len];
    let mut dy = vec![0.0f32; grid_len];
    for j in 0..=GRID_N {
        let v = j as f32 / GRID_N as f32;
        for i in 0..=GRID_N {
            let u = i as f32 / GRID_N as f32;
            let idx = j * (GRID_N + 1) + i;
            dx[idx] = 0.004 * (std::f32::consts::PI * u).sin();
            dy[idx] = 0.004 * (std::f32::consts::PI * v).sin();
        }
    }
    let grid = DewarpGrid { dx, dy };
    let out_dewarp = warp_with_optional_dewarp_bicubic(&src, sw, sh, &prepared, Some(&grid));
    let mut d_min = 255u8;
    let mut d_max = 0u8;
    for y in 20..(dst_h - 20) {
        let off = (y * dst_w + mid_x) * 4;
        let luma = out_dewarp[off];
        d_min = d_min.min(luma);
        d_max = d_max.max(luma);
    }
    assert!(
        d_min >= 175 && d_max <= 208,
        "Expected uniform ~191 luma in dewarp-grid 4x downscale, got {d_min}..={d_max}"
    );
}

#[test]
fn warp_rotate_and_dewarp_fused_4x_downscale_preserves_1px_lines() {
    use mattar_core::scanner::NeuralDewarpGrid;
    use mattar_core::scanner::warp::warp_rotate_and_dewarp_fused;

    let sw = 1600usize;
    let sh = 2000usize;
    let src = make_1px_horizontal_lines_rgba(sw, sh, 4);

    // Build a smooth curved neural dewarp grid exceeding the 0.010 flat-page bypass threshold
    let gw = 17usize;
    let gh = 17usize;
    let mut coords = Vec::with_capacity(gw * gh * 2);
    for j in 0..gh {
        let v = j as f32 / (gh - 1) as f32;
        let id_y = 2.0 * v - 1.0;
        for i in 0..gw {
            let u = i as f32 / (gw - 1) as f32;
            let id_x = 2.0 * u - 1.0;
            let disp_x = 0.025 * (std::f32::consts::PI * v).sin();
            let disp_y = 0.020 * (std::f32::consts::PI * u).sin();
            coords.push((id_x + disp_x).clamp(-1.0, 1.0));
            coords.push((id_y + disp_y).clamp(-1.0, 1.0));
        }
    }
    let neural_grid = NeuralDewarpGrid {
        grid_w: gw as u32,
        grid_h: gh as u32,
        coords,
    };

    let (out, dst_w, dst_h, stats) = warp_rotate_and_dewarp_fused(
        &src,
        sw,
        sh,
        ScannerQuad::full_frame(),
        0,
        500,
        &neural_grid,
        0.8,
    );
    assert!(stats.applied, "Expected neural dewarp to be applied");
    assert_eq!((dst_w, dst_h), (400, 500));

    let mut min_luma = 255u8;
    let mut max_luma = 0u8;
    let mut vanishing_rows = 0usize;
    let mid_x = dst_w / 2;
    for y in 20..(dst_h - 20) {
        let off = (y * dst_w + mid_x) * 4;
        let luma = out[off];
        min_luma = min_luma.min(luma);
        max_luma = max_luma.max(luma);
        if luma > 220 {
            vanishing_rows += 1;
        }
    }
    assert_eq!(
        vanishing_rows, 0,
        "Expected zero vanishing rows in fused 4x downscale, got {vanishing_rows} (range {min_luma}..={max_luma})"
    );
    assert!(
        min_luma >= 170 && max_luma <= 215,
        "Expected uniform ~191 luma in fused 4x downscale, got {min_luma}..={max_luma}"
    );
}

#[test]
fn warp_bicubic_1to1_and_upscaled_preserve_full_sharpness() {
    use mattar_core::scanner::warp::{
        PreparedWarp, prepare_warp, warp_perspective_bicubic, warp_with_optional_dewarp_bicubic,
    };

    let sw = 128usize;
    let sh = 128usize;
    let mut stripes = vec![255u8; sw * sh * 4];
    for y in 0..sh {
        for x in 0..sw {
            let v = if x % 2 == 0 { 0u8 } else { 255u8 };
            let off = (y * sw + x) * 4;
            stripes[off] = v;
            stripes[off + 1] = v;
            stripes[off + 2] = v;
        }
    }

    // 1:1 full-frame identity must be byte-exact
    let (id_out, id_w, id_h) =
        warp_perspective_bicubic(&stripes, sw, sh, ScannerQuad::full_frame(), 256);
    assert_eq!((id_w, id_h), (sw, sh));
    assert_eq!(id_out, stripes);

    // 1:1 non-identity (90-degree rotation) must bypass mipmap and preserve exact 0/255 stripes
    let rot_prepared =
        prepare_warp(sw, sh, ScannerQuad::full_frame(), 256, 90).expect("rot prepared");
    assert!(!rot_prepared.is_identity);
    let rot_out = warp_with_optional_dewarp_bicubic(&stripes, sw, sh, &rot_prepared, None);
    let mut saw_black = false;
    let mut saw_white = false;
    for y in 10..(sh - 10) {
        let off = (y * sw + sw / 2) * 4;
        let luma = rot_out[off];
        if luma <= 5 {
            saw_black = true;
        }
        if luma >= 250 {
            saw_white = true;
        }
    }
    assert!(
        saw_black && saw_white,
        "Expected 1:1 rotated warp to preserve full 0/255 1px stripe contrast"
    );

    // 2x upscale (scale = 0.5 <= 1.5) must bypass mipmap and keep crisp 1px edge
    let upscale = PreparedWarp {
        dst_w: sw * 2,
        dst_h: sh * 2,
        h: [0.5, 0.0, 0.0, 0.0, 0.5, 0.0, 0.0, 0.0],
        is_identity: false,
    };
    let up_out = warp_with_optional_dewarp_bicubic(&stripes, sw, sh, &upscale, None);
    let mut up_min = 255u8;
    let mut up_max = 0u8;
    for x in 20..(sw * 2 - 20) {
        let off = ((sh) * (sw * 2) + x) * 4;
        up_min = up_min.min(up_out[off]);
        up_max = up_max.max(up_out[off]);
    }
    assert!(
        up_min <= 5 && up_max >= 250,
        "Expected 2x upscaled warp to retain full contrast, got {up_min}..={up_max}"
    );
}

#[test]
fn warp_bicubic_odd_dimensions_preserve_edges_without_shift() {
    use mattar_core::scanner::warp::warp_perspective_bicubic;

    // Odd source dimensions: 801x1001 downscaled ~4x to 200x250
    let sw = 801usize;
    let sh = 1001usize;
    let mut src = vec![255u8; sw * sh * 4];

    // Paint the last 4 columns and last 4 rows black so border preservation is verifiable
    for y in 0..sh {
        for x in (sw - 4)..sw {
            let off = (y * sw + x) * 4;
            src[off] = 0;
            src[off + 1] = 0;
            src[off + 2] = 0;
        }
    }
    for y in (sh - 4)..sh {
        for x in 0..sw {
            let off = (y * sw + x) * 4;
            src[off] = 0;
            src[off + 1] = 0;
            src[off + 2] = 0;
        }
    }

    // Paint a centered 5px-wide vertical bar at x = 398..=402 (exact center x = 400)
    for y in 40..(sh - 40) {
        for x in 398..=402 {
            let off = (y * sw + x) * 4;
            src[off] = 0;
            src[off + 1] = 0;
            src[off + 2] = 0;
        }
    }

    let (out, dst_w, dst_h) =
        warp_perspective_bicubic(&src, sw, sh, ScannerQuad::full_frame(), 250);
    assert_eq!((dst_w, dst_h), (200, 250));

    // Verify last column and last row did not drop
    let last_col_luma = out[((dst_h / 2) * dst_w + (dst_w - 1)) * 4];
    let last_row_luma = out[((dst_h - 1) * dst_w + (dst_w / 4)) * 4];
    assert!(
        last_col_luma < 80,
        "Expected last column border to be preserved on odd-dim downscale, got {last_col_luma}"
    );
    assert!(
        last_row_luma < 80,
        "Expected last row border to be preserved on odd-dim downscale, got {last_row_luma}"
    );

    // Verify centered bar centroid has no half-pixel drift (expected center ~ (dst_w - 1) / 2 = 99.5)
    let mid_y = dst_h / 2;
    let mut weight_sum = 0.0f64;
    let mut pos_sum = 0.0f64;
    for x in 85..115 {
        let darkness = (255 - out[(mid_y * dst_w + x) * 4]) as f64;
        weight_sum += darkness;
        pos_sum += darkness * x as f64;
    }
    assert!(
        weight_sum > 100.0,
        "Expected centered bar to remain visible"
    );
    let centroid = pos_sum / weight_sum;
    let expected_center = (dst_w - 1) as f64 * 0.5;
    assert!(
        (centroid - expected_center).abs() < 0.35,
        "Expected centered bar at {expected_center:.2} without drift, got {centroid:.2}"
    );
}

#[test]
fn warp_bicubic_steep_perspective_adapts_mip_level_per_pixel() {
    use mattar_core::scanner::warp::{prepare_warp, warp_with_optional_dewarp_bicubic};

    // Build a 1600x1600 image:
    // - Top half (y < 700): 1px alternating black/white vertical stripes (high-freq detail)
    // - Bottom half (y >= 900): 1px black vertical lines every 4px (aliases badly at 4x without mip)
    let sw = 1600usize;
    let sh = 1600usize;
    let mut src = vec![255u8; sw * sh * 4];
    for y in 0..700 {
        let row = y * sw * 4;
        for x in 0..sw {
            if x % 2 == 0 {
                let off = row + x * 4;
                src[off] = 0;
                src[off + 1] = 0;
                src[off + 2] = 0;
            }
        }
    }
    for y in 900..sh {
        let row = y * sw * 4;
        for x in 0..sw {
            if x % 4 == 0 {
                let off = row + x * 4;
                src[off] = 0;
                src[off + 1] = 0;
                src[off + 2] = 0;
            }
        }
    }

    // Steep trapezoid: top spans ~400px in src (~1:1 when dst_w ~ 400),
    // bottom spans ~1600px in src (~4x downscale when dst_w ~ 400).
    let quad = ScannerQuad {
        tl_x: 0.375,
        tl_y: 0.05,
        tr_x: 0.625,
        tr_y: 0.05,
        br_x: 0.99,
        br_y: 0.95,
        bl_x: 0.01,
        bl_y: 0.95,
    };
    let prepared = prepare_warp(sw, sh, quad, 1200, 0).expect("steep perspective prepared");
    let out = warp_with_optional_dewarp_bicubic(&src, sw, sh, &prepared, None);
    let dst_w = prepared.dst_w;
    let dst_h = prepared.dst_h;

    // Near top edge (scale ~ 1.0x): must stay crisp (level 0), preserving strong contrast
    let top_y = (dst_h as f32 * 0.08) as usize;
    let mut top_min = 255u8;
    let mut top_max = 0u8;
    for x in (dst_w / 4)..(dst_w * 3 / 4) {
        let luma = out[(top_y * dst_w + x) * 4];
        top_min = top_min.min(luma);
        top_max = top_max.max(luma);
    }
    assert!(
        top_max.saturating_sub(top_min) >= 160,
        "Expected near/uncompressed top edge to stay sharp, got {top_min}..={top_max}"
    );

    // Far/compressed bottom edge (scale ~ 4.0x): must be prefiltered without vanishing to 255
    let bot_y = (dst_h as f32 * 0.92) as usize;
    let mut bot_min = 255u8;
    let mut bot_max = 0u8;
    for x in (dst_w / 4)..(dst_w * 3 / 4) {
        let luma = out[(bot_y * dst_w + x) * 4];
        bot_min = bot_min.min(luma);
        bot_max = bot_max.max(luma);
    }
    assert!(
        bot_min >= 155 && bot_max <= 220,
        "Expected compressed bottom edge to be prefiltered around ~191 without moire, got {bot_min}..={bot_max}"
    );
}
