use mattar_core::scanner::inpaint::remove_border_fingers;
use mattar_core::scanner::quad::{measure_luma_sharpness, solve_quad_from_mask};
use mattar_core::scanner::warp::{
    downsample_box_2x_rgba, prepare_warp, rotate_rgba_90, sample_bicubic_rgba_f32,
    warp_perspective_bicubic, warp_rotate_and_dewarp_fused,
};
use mattar_core::scanner::{
    process_scan_page, NeuralDewarpGrid, ScanFilterKind, ScannerOptions, ScannerQuad,
};

#[test]
fn external_finger_mask_aligns_across_crop_rotation_and_downscale() {
    let w = 240usize;
    let h = 320usize;
    let mut rgba = vec![240u8; w * h * 4];
    for px in rgba.as_chunks_mut::<4>().0 {
        px[3] = 255;
    }

    // Place a vivid dark-red finger block inside the cropped quad's top-left border region
    // (normalized source box [0.10..0.90, 0.10..0.90]), which maps to a rotated position
    // after 90-degree clockwise rotation + max_output_long_edge downscale.
    let mut mask = vec![0u8; w * h];
    for y in 36..68 {
        for x in 30..64 {
            let off = (y * w + x) * 4;
            rgba[off] = 190;
            rgba[off + 1] = 60;
            rgba[off + 2] = 60;
            mask[y * w + x] = 255;
        }
    }

    let opts = ScannerOptions {
        quad: ScannerQuad {
            tl_x: 0.10,
            tl_y: 0.10,
            tr_x: 0.90,
            tr_y: 0.10,
            br_x: 0.90,
            br_y: 0.90,
            bl_x: 0.10,
            bl_y: 0.90,
        },
        rotation_deg: 90,
        filter: ScanFilterKind::Original,
        clean_page: false,
        clean_strength: 0.0,
        flatten_page: false,
        flatten_strength: 0.0,
        remove_fingers: true,
        max_output_long_edge: 160,
    };

    let res = process_scan_page(&rgba, w as u32, h as u32, &opts, Some(&mask), None)
        .expect("process_scan_page should warp external_finger_mask to output dimensions");
    assert!(
        res.finger_stats.fingers_detected,
        "Expected external finger mask to remain active after crop + rotation + downscale"
    );
    assert!(
        res.finger_stats.removed_area_pct > 0.2,
        "Expected non-trivial removed area, got {}",
        res.finger_stats.removed_area_pct
    );

    // Every pixel in the output should now be close to bright neutral paper (no remaining red finger)
    let mut max_red_excess = 0i32;
    for px in res.rgba.as_chunks::<4>().0 {
        max_red_excess = max_red_excess.max(px[0] as i32 - px[1] as i32);
    }
    assert!(
        max_red_excess < 35,
        "Expected warped external finger mask to inpaint red block cleanly, max R-G was {max_red_excess}"
    );

    // Mismatched mask length returns an explicit error instead of silently dropping
    let bad_mask = vec![0u8; 10];
    let err = process_scan_page(&rgba, w as u32, h as u32, &opts, Some(&bad_mask), None)
        .expect_err("Mismatched external_finger_mask length should fail loudly");
    assert!(err.contains("mask"));
}

#[test]
fn public_scanner_apis_handle_zero_truncated_and_nan_inputs_safely() {
    let nan_quad = ScannerQuad {
        tl_x: f32::NAN,
        tl_y: 0.0,
        tr_x: 1.0,
        tr_y: 0.0,
        br_x: 1.0,
        br_y: 1.0,
        bl_x: 0.0,
        bl_y: 1.0,
    };
    assert!(!nan_quad.is_finite());
    assert!(!nan_quad.is_convex());
    assert_eq!(nan_quad.area(), 0.0);

    assert!(prepare_warp(0, 100, ScannerQuad::full_frame(), 1024, 0).is_none());
    assert!(prepare_warp(100, 0, ScannerQuad::full_frame(), 1024, 90).is_none());

    let (empty_warp, ew, eh) = warp_perspective_bicubic(&[], 0, 0, nan_quad, 1024);
    assert!(empty_warp.is_empty() && ew == 0 && eh == 0);

    let (trunc_rot, rw, rh) = rotate_rgba_90(&[1, 2, 3], 4, 4, 90);
    assert!(trunc_rot.is_empty() && rw == 0 && rh == 0);

    assert_eq!(
        sample_bicubic_rgba_f32(&[0; 16], 2, 2, f32::NAN, f32::INFINITY),
        [0, 0, 0]
    );
    assert_eq!(sample_bicubic_rgba_f32(&[0; 4], 2, 2, 0.5, 0.5), [0, 0, 0]);
    assert!(downsample_box_2x_rgba(&[0; 4], 0, 2, 1, 1).is_empty());

    let invalid_grid = NeuralDewarpGrid {
        grid_w: 2,
        grid_h: 2,
        coords: vec![f32::NAN; 8],
    };
    let (fused_out, fw, fh, fused_stats) = warp_rotate_and_dewarp_fused(
        &[255u8; 32 * 32 * 4],
        32,
        32,
        ScannerQuad::full_frame(),
        0,
        512,
        &invalid_grid,
        1.0,
    );
    assert!(!fused_stats.applied);
    assert_eq!((fw, fh), (32, 32));
    assert_eq!(fused_out.len(), 32 * 32 * 4);

    let bad_mask_solve = solve_quad_from_mask(&[255u8; 10], 4, 4);
    assert!(!bad_mask_solve.detected);
    assert_eq!(measure_luma_sharpness(&[0u8; 10], 0, 0, nan_quad), 0.0);

    let mut tiny_buf = vec![200u8; 16];
    let fstats = remove_border_fingers(&mut tiny_buf, 2, 2, None);
    assert!(!fstats.fingers_detected);
}

#[test]
fn inpaint_opposite_corner_external_masks_stay_bounded_and_clean() {
    let w = 240usize;
    let h = 240usize;
    let mut rgba = vec![242u8; w * h * 4];
    for px in rgba.as_chunks_mut::<4>().0 {
        px[3] = 255;
    }
    let mut mask = vec![0u8; w * h];
    // Top-left corner finger
    for y in 0..24 {
        for x in 0..24 {
            let off = (y * w + x) * 4;
            rgba[off] = 180;
            rgba[off + 1] = 80;
            rgba[off + 2] = 70;
            mask[y * w + x] = 255;
        }
    }
    // Opposite bottom-right corner finger
    for y in (h - 24)..h {
        for x in (w - 24)..w {
            let off = (y * w + x) * 4;
            rgba[off] = 180;
            rgba[off + 1] = 80;
            rgba[off + 2] = 70;
            mask[y * w + x] = 255;
        }
    }

    let stats = remove_border_fingers(&mut rgba, w, h, Some(&mask));
    assert!(stats.fingers_detected);
    let tl_r_g = rgba[0] as i32 - rgba[1] as i32;
    let br_off = ((h - 2) * w + (w - 2)) * 4;
    let br_r_g = rgba[br_off] as i32 - rgba[br_off + 1] as i32;
    assert!(
        tl_r_g.abs() < 20,
        "Top-left finger not inpainted cleanly: {tl_r_g}"
    );
    assert!(
        br_r_g.abs() < 20,
        "Bottom-right finger not inpainted cleanly: {br_r_g}"
    );
}
