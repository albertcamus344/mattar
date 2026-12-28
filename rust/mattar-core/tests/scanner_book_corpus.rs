use mattar_core::scanner::{
    detect_page_quad, process_scan_page, refine_quad_highres, ScanFilterKind, ScannerOptions,
    ScannerQuad,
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

#[test]
fn corpus_tilted_open_textbook_with_diagonal_shadow() {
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
                // Diagonal room lighting shadow across the lower-right corner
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
    assert!(
        det.detected && det.spine_detected,
        "Expected tilted textbook spine detection: {det:?}"
    );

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
    let err = mean_corner_err(refined, gt);
    assert!(
        err < 0.055,
        "Expected tight high-res textbook crop, got err={err:.4}"
    );

    let opts = ScannerOptions {
        quad: refined,
        rotation_deg: 0,
        filter: ScanFilterKind::EnhancedColor,
        clean_page: true,
        clean_strength: 0.78,
        flatten_page: true,
        flatten_strength: 0.78,
        remove_fingers: true,
        max_output_long_edge: 480,
    };
    let out = process_scan_page(&rgba, w as u32, h as u32, &opts, None, None).expect("e2e process");
    assert!(
        !out.finger_stats.fingers_detected,
        "Textbook with no fingers must not trigger phantom finger erasure"
    );
    assert!(out.width >= 150 && out.height >= 200);
}

#[test]
fn corpus_flat_document_with_colored_stamp_bypasses_dewarp_and_keeps_color() {
    let w = 280usize;
    let h = 360usize;
    let mut rgba = vec![255u8; w * h * 4];
    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            let mut r = 238u8;
            let mut g = 232u8;
            let mut b = 212u8;
            // Straight printed text rows
            if y > 40 && y < 220 && x > 30 && x < 250 && (y % 18) < 3 {
                r = 35;
                g = 35;
                b = 35;
            }
            // Vivid blue official stamp in bottom-right
            if x > 180 && x < 235 && y > 260 && y < 310 {
                r = 28;
                g = 75;
                b = 215;
            }
            rgba[off] = r;
            rgba[off + 1] = g;
            rgba[off + 2] = b;
            rgba[off + 3] = 255;
        }
    }

    let opts = ScannerOptions {
        quad: ScannerQuad::full_frame(),
        rotation_deg: 0,
        filter: ScanFilterKind::EnhancedColor,
        clean_page: true,
        clean_strength: 0.75,
        flatten_page: true,
        flatten_strength: 0.80,
        remove_fingers: true,
        max_output_long_edge: 360,
    };
    let out = process_scan_page(&rgba, w as u32, h as u32, &opts, None, None).expect("e2e flat");
    assert!(
        !out.dewarp_stats.applied,
        "Flat sheet must trigger <1.2% dewarp bypass"
    );
    assert!(
        !out.finger_stats.fingers_detected,
        "Flat sheet must not trigger phantom finger removal"
    );

    // Verify blue stamp remained vividly blue (B - R > 60)
    let stamp_off = (285 * out.width as usize + 205) * 4;
    let sr = out.rgba[stamp_off] as i32;
    let sb = out.rgba[stamp_off + 2] as i32;
    assert!(
        sb - sr > 60,
        "Expected blue stamp preserved, got R={sr}, B={sb}"
    );
}

#[test]
fn corpus_rotated_landscape_single_sheets_do_not_split() {
    let w = 640usize;
    let h = 480usize;
    let cx = 0.5f32;
    let cy = 0.5f32;

    for &(name, paper_luma, desk_luma, tilt_deg, use_ml) in &[
        ("high_contrast_landscape", 234.0f32, 44.0f32, 6.0f32, false),
        (
            "low_contrast_232_200_text",
            232.0f32,
            200.0f32,
            -5.0f32,
            true,
        ),
    ] {
        let r = (-tilt_deg).to_radians();
        let c = r.cos();
        let s = r.sin();
        let mut luma = vec![desk_luma as u8; w * h];

        for py in 0..h {
            let ny = py as f32 / (h - 1) as f32;
            for px in 0..w {
                let nx = px as f32 / (w - 1) as f32;
                let dx = nx - cx;
                let dy = ny - cy;
                let lx = cx + dx * c - dy * s;
                let ly = cy + dx * s + dy * c;
                let noise = (((px.wrapping_mul(29) ^ py.wrapping_mul(67)) % 9) as f32) - 4.0;

                if (0.10..=0.90).contains(&lx) && (0.12..=0.88).contains(&ly) {
                    let mut val = paper_luma + noise;
                    if lx > 0.15 && lx < 0.85 && ly > 0.18 && ly < 0.82 {
                        let phase = ((ly - 0.18) * 18.0) % 1.0;
                        if phase < 0.24 && (((lx * 130.0) as i32 + (ly * 23.0) as i32) % 4) != 0 {
                            val -= 115.0;
                        }
                    }
                    luma[py * w + px] = val.clamp(10.0, 250.0) as u8;
                } else {
                    luma[py * w + px] = (desk_luma + noise * 0.7).clamp(10.0, 250.0) as u8;
                }
            }
        }

        let (tl_x, tl_y) = rotate_pt(0.10, 0.12, cx, cy, tilt_deg);
        let (tr_x, tr_y) = rotate_pt(0.90, 0.12, cx, cy, tilt_deg);
        let (br_x, br_y) = rotate_pt(0.90, 0.88, cx, cy, tilt_deg);
        let (bl_x, bl_y) = rotate_pt(0.10, 0.88, cx, cy, tilt_deg);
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

        let det = if use_ml {
            detect_page_quad(&luma, w as u32, h as u32, Some(gt), 0.72)
        } else {
            detect_page_quad(&luma, w as u32, h as u32, None, 0.0)
        };
        assert!(
            !det.is_double_page,
            "Single landscape sheet '{name}' must not falsely split into double page: {det:?}"
        );
        assert!(
            det.secondary_quad.is_none(),
            "Single landscape sheet '{name}' must not emit secondary_quad: {det:?}"
        );
        let err = mean_corner_err(det.quad, gt);
        assert!(
            err < 0.06,
            "Single landscape sheet '{name}' corner error too high: err={err:.4}, quad={:?}",
            det.quad
        );
    }
}

#[test]
fn corpus_open_book_spread_splits_into_two_pages() {
    let w = 320usize;
    let h = 240usize;
    let mut luma = vec![48u8; w * h];
    let tan_t = (3.0f32).to_radians().tan();

    for y in 0..h {
        let ny = y as f32 / (h - 1) as f32;
        let spine_x = 0.50 + (ny - 0.5) * tan_t * (h as f32 / w as f32);
        for x in 0..w {
            let nx = x as f32 / (w - 1) as f32;
            if (0.06..=0.94).contains(&nx) && (0.10..=0.90).contains(&ny) {
                let d_spine = (nx - spine_x).abs();
                let spine_dip = 68.0 * (-((d_spine / 0.020).powi(2))).exp();
                let mut val = 228.0 - spine_dip;
                if d_spine > 0.05 && nx > 0.10 && nx < 0.90 && ny > 0.16 && ny < 0.84 {
                    let phase = ((ny - 0.16) * 20.0) % 1.0;
                    if phase < 0.22 && ((nx * 90.0) as i32 % 5) != 0 {
                        val -= 85.0;
                    }
                }
                luma[y * w + x] = val.clamp(20.0, 248.0) as u8;
            }
        }
    }

    let det = detect_page_quad(&luma, w as u32, h as u32, None, 0.0);
    assert!(det.detected, "Expected open book spread detection: {det:?}");
    assert!(
        det.spine_detected,
        "Expected spine detected on open book spread: {det:?}"
    );
    assert!(
        det.is_double_page,
        "Expected is_double_page=true on open book spread: {det:?}"
    );
    assert!(
        det.secondary_quad.is_some(),
        "Expected secondary_quad for right page: {det:?}"
    );
}
