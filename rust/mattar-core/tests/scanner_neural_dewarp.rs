use mattar_core::scanner::{NeuralDewarpGrid, ScannerQuad, warp::warp_rotate_and_dewarp_fused};

fn ref_sample_bicubic_rgba_f32(src: &[u8], w: usize, h: usize, x: f32, y: f32) -> [u8; 3] {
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
    let cx = x.clamp(0.0, (w - 1) as f32);
    let cy = y.clamp(0.0, (h - 1) as f32);
    let x0 = cx.floor() as isize;
    let y0 = cy.floor() as isize;
    let wx = exact_weights(cx - x0 as f32);
    let wy = exact_weights(cy - y0 as f32);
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
}

#[test]
fn neural_grid_remapper_bypasses_flat_identity_grid() {
    let w = 128usize;
    let h = 160usize;
    let rgba = vec![235u8; w * h * 4];
    let gw = 31usize;
    let gh = 45usize;
    let mut coords = Vec::with_capacity(gw * gh * 2);
    for y in 0..gh {
        let ny = 2.0 * (y as f32 / (gh - 1) as f32) - 1.0;
        for x in 0..gw {
            let nx = 2.0 * (x as f32 / (gw - 1) as f32) - 1.0;
            coords.push(nx);
            coords.push(ny);
        }
    }
    let grid = NeuralDewarpGrid {
        grid_w: gw as u32,
        grid_h: gh as u32,
        coords,
    };
    let (out, out_w, out_h, stats) =
        warp_rotate_and_dewarp_fused(&rgba, w, h, ScannerQuad::full_frame(), 0, 2048, &grid, 0.85);
    assert_eq!((out_w, out_h), (w, h));
    assert_eq!(out.len(), rgba.len());
    assert!(
        !stats.applied,
        "Identity neural grid should trigger flat-page bypass: {stats:?}"
    );
    assert!(stats.curvature_score < 0.005);
}

#[test]
fn neural_grid_remapper_bypasses_flat_sidebar_page_unchanged() {
    let w = 160usize;
    let h = 200usize;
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

    let gw = 31usize;
    let gh = 45usize;
    let mut coords = Vec::with_capacity(gw * gh * 2);
    for y in 0..gh {
        let ny = 2.0 * (y as f32 / (gh - 1) as f32) - 1.0;
        for x in 0..gw {
            let nx = 2.0 * (x as f32 / (gw - 1) as f32) - 1.0;
            coords.push(nx);
            coords.push(ny);
        }
    }
    let grid = NeuralDewarpGrid {
        grid_w: gw as u32,
        grid_h: gh as u32,
        coords,
    };

    let (out, out_w, out_h, stats) =
        warp_rotate_and_dewarp_fused(&rgba, w, h, ScannerQuad::full_frame(), 0, 2048, &grid, 1.0);
    assert_eq!((out_w, out_h), (w, h));
    assert!(
        !stats.applied,
        "Flat luma-160 sidebar page with identity neural grid must bypass: {stats:?}"
    );
    assert!(
        stats.curvature_score < 0.005,
        "Expected near-zero curvature score, got {}",
        stats.curvature_score
    );
    assert_eq!(
        out, rgba,
        "Bypassed flat sidebar page must be returned unchanged without bleaching"
    );
}

#[test]
fn neural_grid_remapper_straightens_arched_book_grid() {
    let w = 160usize;
    let h = 200usize;
    // Draw a curved horizontal ink line y = 0.50 + 0.08 * (1 - (2u-1)^2)
    let mut rgba = vec![240u8; w * h * 4];
    for x in 0..w {
        let u = x as f32 / (w - 1) as f32;
        let cy = (0.50 + 0.08 * (1.0 - (2.0 * u - 1.0).powi(2))) * (h - 1) as f32;
        let y0 = (cy.round() as usize).saturating_sub(2);
        let y1 = (y0 + 4).min(h - 1);
        for y in y0..=y1 {
            let off = (y * w + x) * 4;
            rgba[off] = 20;
            rgba[off + 1] = 20;
            rgba[off + 2] = 20;
            rgba[off + 3] = 255;
        }
    }

    // Build UVDoc-style backward coordinate grid (45x31x2) that maps straight output y -> arched source y
    let gw = 31usize;
    let gh = 45usize;
    let mut coords = Vec::with_capacity(gw * gh * 2);
    for y in 0..gh {
        let v = y as f32 / (gh - 1) as f32;
        for x in 0..gw {
            let u = x as f32 / (gw - 1) as f32;
            let src_v = (v + 0.08 * (1.0 - (2.0 * u - 1.0).powi(2))).clamp(0.0, 1.0);
            coords.push(2.0 * u - 1.0);
            coords.push(2.0 * src_v - 1.0);
        }
    }
    let grid = NeuralDewarpGrid {
        grid_w: gw as u32,
        grid_h: gh as u32,
        coords,
    };

    let (out, out_w, out_h, stats) =
        warp_rotate_and_dewarp_fused(&rgba, w, h, ScannerQuad::full_frame(), 0, 2048, &grid, 1.0);
    assert_eq!((out_w, out_h), (w, h));
    assert!(
        stats.applied,
        "Curved neural grid should apply dewarping: {stats:?}"
    );
    assert!(stats.curvature_score >= 0.04);

    // Verify ink center at u=0.5 is now straightened near y = 0.50*h (100), not 0.58*h (116)!
    let mid_x = w / 2;
    let mut darkest_y = 0usize;
    let mut darkest_val = 255u8;
    for y in 70..140 {
        let v = out[(y * w + mid_x) * 4];
        if v < darkest_val {
            darkest_val = v;
            darkest_y = y;
        }
    }
    assert!(
        (darkest_y as i32 - (h / 2) as i32).abs() <= 3,
        "Expected straightened center line near y={}, got y={}",
        h / 2,
        darkest_y
    );
}

#[test]
fn warp_perspective_bicubic_full_frame_within_max_edge_is_exact_identity() {
    let w = 137usize;
    let h = 191usize;
    let mut rgba = vec![0u8; w * h * 4];
    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            rgba[off] = ((x * 7 + y * 3) % 256) as u8;
            rgba[off + 1] = ((x * 5 + y * 11) % 256) as u8;
            rgba[off + 2] = ((x * 13 + y * 17) % 256) as u8;
            rgba[off + 3] = 255;
        }
    }

    let (out, out_w, out_h) = mattar_core::scanner::warp::warp_perspective_bicubic(
        &rgba,
        w,
        h,
        mattar_core::scanner::ScannerQuad::full_frame(),
        2048,
    );
    assert_eq!(out_w, w, "Full-frame warp must not shrink width by 1 px");
    assert_eq!(out_h, h, "Full-frame warp must not shrink height by 1 px");
    assert_eq!(
        out, rgba,
        "Full-frame warp within max_long_edge must preserve unmodified pixels"
    );
}

#[test]
fn composed_homography_rotation_and_neural_grid_matches_reference_all_rotations_and_landscape() {
    use mattar_core::scanner::{
        NeuralDewarpGrid, ScannerQuad,
        warp::{prepare_warp, warp_rotate_and_dewarp_fused},
    };

    // Test both portrait and landscape source dimensions with a non-trivial perspective quad.
    let cases = [
        (300usize, 420usize, 31usize, 45usize), // portrait source
        (480usize, 300usize, 45usize, 31usize), // landscape source with landscape 45x31 grid
    ];
    let quad = ScannerQuad {
        tl_x: 0.08,
        tl_y: 0.10,
        tr_x: 0.90,
        tr_y: 0.14,
        br_x: 0.94,
        br_y: 0.88,
        bl_x: 0.06,
        bl_y: 0.92,
    };

    for (sw, sh, gw, gh) in cases {
        // Radially symmetric 2D gradient so spine_bias == 0 and output pixels directly verify
        // composed homography + orthogonal rotation + neural grid sampling.
        let mut src = vec![0u8; sw * sh * 4];
        let cx = (sw - 1) as f32 * 0.5;
        let cy = (sh - 1) as f32 * 0.5;
        for y in 0..sh {
            let dy = ((y as f32 - cy) / cy).abs();
            for x in 0..sw {
                let dx = ((x as f32 - cx) / cx).abs();
                let off = (y * sw + x) * 4;
                src[off] = (140.0 + dx * 80.0) as u8;
                src[off + 1] = (140.0 + dy * 80.0) as u8;
                src[off + 2] = (150.0 + (dx + dy) * 40.0) as u8;
                src[off + 3] = 255;
            }
        }

        // Non-trivial smooth backward grid with known analytic formula.
        let mut coords = Vec::with_capacity(gw * gh * 2);
        for j in 0..gh {
            let v = j as f64 / (gh - 1) as f64;
            for i in 0..gw {
                let u = i as f64 / (gw - 1) as f64;
                let gx = (2.0 * u - 1.0) + 0.06 * (v - 0.5);
                let gy = (2.0 * v - 1.0) + 0.08 * (1.0 - (2.0 * u - 1.0).powi(2));
                coords.push(gx as f32);
                coords.push(gy as f32);
            }
        }
        let grid = NeuralDewarpGrid {
            grid_w: gw as u32,
            grid_h: gh as u32,
            coords,
        };

        let base_warp = prepare_warp(sw, sh, quad, 2048, 0).expect("valid base warp");
        let strength = 0.78f32;
        let strength_f64 = strength as f64;

        for rot in [0i32, 90, 180, 270] {
            let prepared = prepare_warp(sw, sh, quad, 2048, rot).expect("valid rotated warp");
            let steps = (rot / 90) as usize;
            let (exp_w, exp_h) = if steps % 2 == 1 {
                (base_warp.dst_h, base_warp.dst_w)
            } else {
                (base_warp.dst_w, base_warp.dst_h)
            };
            assert_eq!(prepared.dst_w, exp_w);
            assert_eq!(prepared.dst_h, exp_h);

            let (actual, out_w, out_h, stats) =
                warp_rotate_and_dewarp_fused(&src, sw, sh, quad, rot, 2048, &grid, strength);
            assert!(stats.applied);
            assert_eq!(out_w, exp_w);
            assert_eq!(out_h, exp_h);

            let h: [f64; 8] = prepared.h.map(|v| v as f64);
            // Verify analytic composition + pixel accuracy at grid vertices and interior points.
            for &(u, v) in &[
                (0.0f64, 0.0f64),
                (0.5, 0.5),
                (1.0, 0.0),
                (0.0, 1.0),
                (1.0, 1.0),
                (0.25, 0.75),
            ] {
                let gx_ref = (2.0 * u - 1.0) + 0.06 * (v - 0.5);
                let gy_ref = (2.0 * v - 1.0) + 0.08 * (1.0 - (2.0 * u - 1.0).powi(2));
                let bx = (2.0 * u - 1.0) + (gx_ref - (2.0 * u - 1.0)) * strength_f64;
                let by = (2.0 * v - 1.0) + (gy_ref - (2.0 * v - 1.0)) * strength_f64;
                let rx = ((bx + 1.0) * 0.5 * (out_w - 1) as f64).clamp(0.0, (out_w - 1) as f64);
                let ry = ((by + 1.0) * 0.5 * (out_h - 1) as f64).clamp(0.0, (out_h - 1) as f64);
                let inv_d = 1.0 / (h[6] * rx + h[7] * ry + 1.0);
                let ref_sx = ((h[0] * rx + h[1] * ry + h[2]) * inv_d).clamp(0.0, (sw - 1) as f64);
                let ref_sy = ((h[3] * rx + h[4] * ry + h[5]) * inv_d).clamp(0.0, (sh - 1) as f64);

                assert!(
                    ref_sx >= 0.0
                        && ref_sx <= (sw - 1) as f64
                        && ref_sy >= 0.0
                        && ref_sy <= (sh - 1) as f64,
                    "Out-of-bounds coord ({ref_sx}, {ref_sy}) for ({sw}x{sh}) rot={rot}"
                );

                let px = (u * (out_w - 1) as f64).round() as usize;
                let py = (v * (out_h - 1) as f64).round() as usize;
                let exp_px =
                    ref_sample_bicubic_rgba_f32(&src, sw, sh, ref_sx as f32, ref_sy as f32);
                let off = (py * out_w + px) * 4;
                for c in 0..3 {
                    let diff = actual[off + c].abs_diff(exp_px[c]);
                    assert!(
                        diff <= 1,
                        "Mismatch for ({sw}x{sh}) rot={rot} uv=({u},{v}) ch={c}: got {}, expected {} (diff={diff})",
                        actual[off + c],
                        exp_px[c]
                    );
                }
            }
        }
    }
}

#[test]
fn fused_process_scan_page_bypasses_flat_grid_and_applies_curved_grid() {
    use mattar_core::scanner::{ScanFilterKind, ScannerOptions, ScannerQuad, process_scan_page};

    let w = 160usize;
    let h = 200usize;
    let mut rgba = vec![240u8; w * h * 4];
    for x in 0..w {
        let u = x as f32 / (w - 1) as f32;
        let cy = (0.50 + 0.08 * (1.0 - (2.0 * u - 1.0).powi(2))) * (h - 1) as f32;
        let y0 = (cy.round() as usize).saturating_sub(2);
        let y1 = (y0 + 4).min(h - 1);
        for y in y0..=y1 {
            let off = (y * w + x) * 4;
            rgba[off] = 20;
            rgba[off + 1] = 20;
            rgba[off + 2] = 20;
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
        flatten_strength: 1.0,
        remove_fingers: false,
        max_output_long_edge: 2048,
    };

    // 1. Flat identity grid -> bypasses neural warping, preserves exact dimensions and pixels
    let gw = 31usize;
    let gh = 45usize;
    let mut id_coords = Vec::with_capacity(gw * gh * 2);
    for y in 0..gh {
        let ny = 2.0 * (y as f32 / (gh - 1) as f32) - 1.0;
        for x in 0..gw {
            let nx = 2.0 * (x as f32 / (gw - 1) as f32) - 1.0;
            id_coords.push(nx);
            id_coords.push(ny);
        }
    }
    let id_grid = NeuralDewarpGrid {
        grid_w: gw as u32,
        grid_h: gh as u32,
        coords: id_coords,
    };
    let flat_res = process_scan_page(&rgba, w as u32, h as u32, &opts, None, Some(&id_grid))
        .expect("fused flat process");
    assert_eq!(flat_res.width, w as u32);
    assert_eq!(flat_res.height, h as u32);
    assert!(!flat_res.dewarp_stats.applied);
    assert_eq!(flat_res.rgba, rgba);

    // 2. Curved grid -> straightens arched line in single fused pass
    let mut curved_coords = Vec::with_capacity(gw * gh * 2);
    for y in 0..gh {
        let v = y as f32 / (gh - 1) as f32;
        for x in 0..gw {
            let u = x as f32 / (gw - 1) as f32;
            let src_v = (v + 0.08 * (1.0 - (2.0 * u - 1.0).powi(2))).clamp(0.0, 1.0);
            curved_coords.push(2.0 * u - 1.0);
            curved_coords.push(2.0 * src_v - 1.0);
        }
    }
    let curved_grid = NeuralDewarpGrid {
        grid_w: gw as u32,
        grid_h: gh as u32,
        coords: curved_coords,
    };
    let curved_res = process_scan_page(&rgba, w as u32, h as u32, &opts, None, Some(&curved_grid))
        .expect("fused curved process");
    assert_eq!(curved_res.width, w as u32);
    assert_eq!(curved_res.height, h as u32);
    assert!(curved_res.dewarp_stats.applied);
    let mid_x = w / 2;
    let mut darkest_y = 0usize;
    let mut darkest_val = 255u8;
    for y in 70..140 {
        let v = curved_res.rgba[(y * w + mid_x) * 4];
        if v < darkest_val {
            darkest_val = v;
            darkest_y = y;
        }
    }
    assert!(
        (darkest_y as i32 - (h / 2) as i32).abs() <= 3,
        "Expected fused pass to straighten center line near y={}, got y={}",
        h / 2,
        darkest_y
    );
}
