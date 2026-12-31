use mattar_core::scanner::{
    apply_tone_and_filter, dewarp, inpaint, process_scan_page, warp, ScanFilterKind,
    ScannerOptions, ScannerQuad,
};

fn build_synthetic_page(
    w: usize,
    h: usize,
    bow_amplitude_px: f32,
    left_spine_shadow: bool,
) -> Vec<u8> {
    let mut rgba = vec![245u8; w * h * 4];
    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            let mut paper = 244.0f32;
            if left_spine_shadow && x < w / 6 {
                let t = 1.0 - (x as f32 / (w as f32 / 6.0));
                paper -= t * t * 65.0;
            }
            let p = paper.round().clamp(40.0, 255.0) as u8;
            rgba[off] = p;
            rgba[off + 1] = p.saturating_sub(2);
            rgba[off + 2] = p.saturating_sub(6);
            rgba[off + 3] = 255;
        }
    }

    let line_spacing = h / 8;
    for line_idx in 1..=7 {
        let base_y = (line_idx * line_spacing) as f32;
        for x in (w / 10)..(w * 9 / 10) {
            if (x / 18) % 5 == 4 {
                continue;
            }
            let u = (x as f32 / w as f32) * 2.0 - 1.0;
            let dy = bow_amplitude_px * (1.0 - u * u);
            let cy = (base_y + dy).round() as isize;
            for t in -1..=1 {
                let yy = cy + t;
                if yy >= 0 && (yy as usize) < h {
                    let off = (yy as usize * w + x) * 4;
                    rgba[off] = 28;
                    rgba[off + 1] = 28;
                    rgba[off + 2] = 28;
                }
            }
        }
    }
    rgba
}

#[test]
fn inpaint_zero_skin_early_exit_leaves_buffer_untouched() {
    let w = 240usize;
    let h = 320usize;
    let orig = build_synthetic_page(w, h, 0.0, false);

    // 1. Margin skin scan path with zero skin pixels
    let mut buf = orig.clone();
    let stats = inpaint::remove_border_fingers(&mut buf, w, h, None);
    assert!(!stats.fingers_detected);
    assert_eq!(stats.removed_area_pct, 0.0);
    assert_eq!(buf, orig);

    // 2. External all-zero mask path
    let zero_mask = vec![0u8; w * h];
    let mut buf2 = orig.clone();
    let stats2 = inpaint::remove_border_fingers(&mut buf2, w, h, Some(&zero_mask));
    assert!(!stats2.fingers_detected);
    assert_eq!(stats2.removed_area_pct, 0.0);
    assert_eq!(buf2, orig);
}

#[test]
fn dewarp_flat_page_bypass_avoids_rgba_clone() {
    let w = 320usize;
    let h = 420usize;
    let buf = build_synthetic_page(w, h, 0.0, false);
    let orig_ptr = buf.as_ptr();
    let orig_snapshot = buf.clone();

    let (out, stats) = dewarp::flatten_page(buf, w, h, 0.85);
    assert!(
        !stats.applied,
        "Expected flat page to bypass dewarp, got {:?}",
        stats
    );
    assert!(
        stats.curvature_score < 0.012,
        "Expected flat curvature < 1.2%, got {}",
        stats.curvature_score
    );
    assert_eq!(
        out.as_ptr(),
        orig_ptr,
        "Expected flat-page bypass to return the original Vec without cloning"
    );
    assert_eq!(out, orig_snapshot);
}

#[test]
fn composed_warp_rotation_and_dewarp_matches_two_pass_reference() {
    let w = 320usize;
    let h = 420usize;
    let quad = ScannerQuad {
        tl_x: 0.04,
        tl_y: 0.03,
        tr_x: 0.96,
        tr_y: 0.04,
        br_x: 0.97,
        br_y: 0.97,
        bl_x: 0.03,
        bl_y: 0.96,
    };

    // Flat page across all four orthogonal rotations (0 / 90 / 180 / 270)
    let flat_src = build_synthetic_page(w, h, 0.0, false);
    for rot in [0, 90, 180, 270] {
        let opts = ScannerOptions {
            quad,
            rotation_deg: rot,
            filter: ScanFilterKind::Original,
            clean_page: false,
            clean_strength: 0.0,
            flatten_page: true,
            flatten_strength: 0.85,
            remove_fingers: false,
            max_output_long_edge: 1024,
        };
        let composed = process_scan_page(&flat_src, w as u32, h as u32, &opts, None, None).unwrap();

        let (warped, ww, wh) = warp::warp_perspective_bicubic(&flat_src, w, h, quad, 1024);
        let (rotated, rw, rh) = if rot != 0 {
            warp::rotate_rgba_90(&warped, ww, wh, rot)
        } else {
            (warped, ww, wh)
        };
        let (ref_rgba, ref_stats) = dewarp::flatten_page(rotated, rw, rh, 0.85);

        assert_eq!(composed.width as usize, rw);
        assert_eq!(composed.height as usize, rh);
        assert_eq!(composed.dewarp_stats.applied, ref_stats.applied);
        assert!(!composed.dewarp_stats.applied);

        let mut abs_diff_sum = 0u64;
        for i in 0..(rw * rh) {
            let o = i * 4;
            for c in 0..3 {
                abs_diff_sum +=
                    (composed.rgba[o + c] as i32 - ref_rgba[o + c] as i32).unsigned_abs() as u64;
            }
        }
        let mean_diff = abs_diff_sum as f64 / (rw * rh * 3) as f64;
        assert!(
            mean_diff < 0.5,
            "Flat composed warp+rot({rot}) mean RGB diff too large: {mean_diff:.4}"
        );
    }

    // Curved + spine-shadowed page with perspective quad
    let curved_src = build_synthetic_page(w, h, 18.0, true);
    let opts = ScannerOptions {
        quad,
        rotation_deg: 0,
        filter: ScanFilterKind::Original,
        clean_page: false,
        clean_strength: 0.0,
        flatten_page: true,
        flatten_strength: 1.0,
        remove_fingers: false,
        max_output_long_edge: 1024,
    };
    let composed = process_scan_page(&curved_src, w as u32, h as u32, &opts, None, None).unwrap();

    let (warped, ww, wh) = warp::warp_perspective_bicubic(&curved_src, w, h, quad, 1024);
    let (ref_rgba, ref_stats) = dewarp::flatten_page(warped, ww, wh, 1.0);

    assert_eq!(composed.width as usize, ww);
    assert_eq!(composed.height as usize, wh);
    assert!(composed.dewarp_stats.applied);
    assert!(ref_stats.applied);

    let mut abs_diff_sum = 0u64;
    for i in 0..(ww * wh) {
        let o = i * 4;
        for c in 0..3 {
            abs_diff_sum +=
                (composed.rgba[o + c] as i32 - ref_rgba[o + c] as i32).unsigned_abs() as u64;
        }
    }
    let mean_diff = abs_diff_sum as f64 / (ww * wh * 3) as f64;
    assert!(
        mean_diff < 3.0,
        "Curved composed warp+dewarp mean RGB diff too large: {mean_diff:.4}"
    );
}

#[test]
fn sauvola_bw_ring_buffer_matches_f64_reference() {
    let w = 240usize;
    let h = 320usize;
    let src = build_synthetic_page(w, h, 0.0, true);

    let actual = apply_tone_and_filter(
        src.clone(),
        w as u32,
        h as u32,
        false,
        0.0,
        ScanFilterKind::BwDocument,
    )
    .expect("apply_tone_and_filter BwDocument");

    // Reference f64 integral Sauvola
    let n = w * h;
    let mut luma = vec![0.0f64; n];
    for (dst, px) in luma.iter_mut().zip(src.as_chunks::<4>().0) {
        *dst = 0.299 * px[0] as f64 + 0.587 * px[1] as f64 + 0.114 * px[2] as f64;
    }
    let stride = w + 1;
    let mut int_sum = vec![0.0f64; stride * (h + 1)];
    let mut int_sq = vec![0.0f64; stride * (h + 1)];
    for y in 0..h {
        let mut rs = 0.0f64;
        let mut rsq = 0.0f64;
        for x in 0..w {
            let v = luma[y * w + x];
            rs += v;
            rsq += v * v;
            int_sum[(y + 1) * stride + x + 1] = int_sum[y * stride + x + 1] + rs;
            int_sq[(y + 1) * stride + x + 1] = int_sq[y * stride + x + 1] + rsq;
        }
    }
    let radius = (w.min(h) / 36).clamp(9, 26);
    let mut expected = src.clone();
    for y in 0..h {
        let y0 = y.saturating_sub(radius);
        let y1 = (y + radius).min(h - 1);
        for x in 0..w {
            let x0 = x.saturating_sub(radius);
            let x1 = (x + radius).min(w - 1);
            let area = ((x1 - x0 + 1) * (y1 - y0 + 1)) as f64;
            let sum = int_sum[(y1 + 1) * stride + x1 + 1]
                - int_sum[y0 * stride + x1 + 1]
                - int_sum[(y1 + 1) * stride + x0]
                + int_sum[y0 * stride + x0];
            let sq = int_sq[(y1 + 1) * stride + x1 + 1]
                - int_sq[y0 * stride + x1 + 1]
                - int_sq[(y1 + 1) * stride + x0]
                + int_sq[y0 * stride + x0];
            let mean = sum / area;
            let std_dev = (sq / area - mean * mean).max(0.0).sqrt();
            let lum = luma[y * w + x];
            let out_v = if std_dev < 4.5 && mean > 150.0 && lum > mean - 12.0 {
                255u8
            } else {
                let thresh = (mean * (1.0 + 0.20 * (std_dev / 128.0 - 1.0))).clamp(28.0, 236.0);
                let diff = lum - thresh;
                if diff >= 8.0 {
                    255u8
                } else if diff <= -14.0 {
                    10u8
                } else {
                    (((diff + 14.0) / 22.0) * 245.0 + 10.0)
                        .round()
                        .clamp(10.0, 255.0) as u8
                }
            };
            let o = (y * w + x) * 4;
            expected[o] = out_v;
            expected[o + 1] = out_v;
            expected[o + 2] = out_v;
        }
    }

    let mut diff_sum = 0u64;
    for i in 0..n {
        diff_sum += actual[i * 4].abs_diff(expected[i * 4]) as u64;
    }
    let mean_diff = diff_sum as f64 / n as f64;
    assert!(
        mean_diff < 1.0,
        "Sauvola ring-buffer mean diff vs f64 reference too large: {mean_diff:.4}"
    );
}

#[test]
fn lut_filters_match_per_pixel_reference_within_one_lsb() {
    let w = 256usize;
    let h = 192usize;
    let mut base = vec![0u8; w * h * 4];
    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            // Rich mix of paper tones, dark ink, shadows, and colored stamps
            let r = ((x * 255) / (w - 1)) as u8;
            let g = ((y * 255) / (h - 1)) as u8;
            let b = (((x + y) * 127) / (w + h - 2)) as u8;
            base[off] = r;
            base[off + 1] = g;
            base[off + 2] = b;
            base[off + 3] = 255;
        }
    }

    let smoothstep = |e0: f32, e1: f32, x: f32| -> f32 {
        let t = ((x - e0) / (e1 - e0)).clamp(0.0, 1.0);
        t * t * (3.0 - 2.0 * t)
    };
    let percentiles = |rgba: &[u8], low_q: f32, high_q: f32| -> (f32, f32) {
        let mut hist = [0u64; 256];
        let total = (rgba.len() / 4) as u64;
        for px in rgba.as_chunks::<4>().0 {
            let l = ((px[0] as u32 * 77 + px[1] as u32 * 150 + px[2] as u32 * 29) >> 8).min(255)
                as usize;
            hist[l] += 1;
        }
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
    };

    for filter in [
        ScanFilterKind::EnhancedColor,
        ScanFilterKind::Whiteboard,
        ScanFilterKind::Grayscale,
        ScanFilterKind::WarmPaper,
    ] {
        let actual = apply_tone_and_filter(base.clone(), w as u32, h as u32, false, 0.0, filter)
            .expect("apply_tone_and_filter");

        let mut expected = base.clone();
        match filter {
            ScanFilterKind::EnhancedColor => {
                let (p_low, p_high) = percentiles(&expected, 0.02, 0.94);
                let black_pt = p_low.min(48.0);
                // Top-luminance pixels in `base` are bright yellow (colored_paper_w == 1.0),
                // so `apply_color_pipeline` blends `white_pt` to 255.0.
                let _ = p_high;
                let white_pt = 255.0f32.max(black_pt + 40.0);
                let span = (white_pt - black_pt).max(1.0);
                for px in expected.as_chunks_mut::<4>().0 {
                    let (r, g, b) = (px[0] as f32, px[1] as f32, px[2] as f32);
                    let lum = 0.299 * r + 0.587 * g + 0.114 * b;
                    let t = ((lum - black_pt) / span).clamp(0.0, 1.0);
                    let s_curve = t * t * (3.0 - 2.0 * t);
                    let raw_new_lum = (t * 0.55 + s_curve * 0.45) * 255.0;
                    let max_c = r.max(g).max(b);
                    let chroma = max_c - r.min(g).min(b);
                    let chroma_w = smoothstep(10.0, 28.0, chroma);
                    let low_chroma_w = 1.0 - smoothstep(24.0, 56.0, chroma);
                    let hi_w = smoothstep(230.0, 248.0, raw_new_lum) * (1.0 - chroma_w);
                    let new_lum = if raw_new_lum > lum {
                        let headroom = (255.0 - max_c).clamp(0.0, 255.0);
                        let headroom_w = smoothstep(4.0, 32.0, headroom);
                        let lift_w = low_chroma_w + (1.0 - low_chroma_w) * headroom_w;
                        let desired_lift = raw_new_lum - lum;
                        let max_soft = headroom + 0.70 * (desired_lift - headroom).max(0.0);
                        let bounded_lift = desired_lift.min(max_soft) * (1.0 - low_chroma_w)
                            + desired_lift * low_chroma_w;
                        lum + bounded_lift * lift_w
                    } else {
                        raw_new_lum
                    };
                    let chromatic_sat = 1.02 + (1.24 - 1.02) * chroma_w;
                    let sat_boost = chromatic_sat + (0.55 - chromatic_sat) * hi_w;
                    px[0] = (new_lum + (r - lum) * sat_boost).round().clamp(0.0, 255.0) as u8;
                    px[1] = (new_lum + (g - lum) * sat_boost).round().clamp(0.0, 255.0) as u8;
                    px[2] = (new_lum + (b - lum) * sat_boost).round().clamp(0.0, 255.0) as u8;
                }
            }
            ScanFilterKind::Whiteboard => {
                let (p_low, p_high) = percentiles(&expected, 0.015, 0.88);
                let black_pt = p_low.min(55.0);
                // Top-luminance pixels in `base` are bright yellow (colored_paper_w == 1.0),
                // so `apply_color_pipeline` blends `white_pt` to 255.0.
                let _ = p_high;
                let white_pt = 255.0f32.max(black_pt + 35.0);
                let span = (white_pt - black_pt).max(1.0);
                for px in expected.as_chunks_mut::<4>().0 {
                    let (r, g, b) = (px[0] as f32, px[1] as f32, px[2] as f32);
                    let lum = 0.299 * r + 0.587 * g + 0.114 * b;
                    let t = ((lum - black_pt) / span).clamp(0.0, 1.0);
                    let raw_boosted_lum = (t.powf(0.88) * 255.0).clamp(0.0, 255.0);
                    let max_c = r.max(g).max(b);
                    let chroma = max_c - r.min(g).min(b);
                    let chroma_w = smoothstep(8.0, 26.0, chroma);
                    let low_chroma_w = 1.0 - smoothstep(24.0, 56.0, chroma);
                    let hi_w = smoothstep(226.0, 246.0, raw_boosted_lum)
                        * (1.0 - smoothstep(10.0, 28.0, chroma));
                    let boosted_lum = if raw_boosted_lum > lum {
                        let headroom = (255.0 - max_c).clamp(0.0, 255.0);
                        let headroom_w = smoothstep(4.0, 32.0, headroom);
                        let lift_w = low_chroma_w + (1.0 - low_chroma_w) * headroom_w;
                        let desired_lift = raw_boosted_lum - lum;
                        let max_soft = headroom + 0.70 * (desired_lift - headroom).max(0.0);
                        let bounded_lift = desired_lift.min(max_soft) * (1.0 - low_chroma_w)
                            + desired_lift * low_chroma_w;
                        lum + bounded_lift * lift_w
                    } else {
                        raw_boosted_lum
                    };
                    let chromatic_sat = 1.0 + (1.42 - 1.0) * chroma_w;
                    let sat = chromatic_sat + (0.30 - chromatic_sat) * hi_w;
                    px[0] = (boosted_lum + (r - lum) * sat).round().clamp(0.0, 255.0) as u8;
                    px[1] = (boosted_lum + (g - lum) * sat).round().clamp(0.0, 255.0) as u8;
                    px[2] = (boosted_lum + (b - lum) * sat).round().clamp(0.0, 255.0) as u8;
                }
            }
            ScanFilterKind::Grayscale => {
                let (p_low, p_high) = percentiles(&expected, 0.02, 0.94);
                let black_pt = p_low.min(48.0);
                let white_pt = p_high.max(black_pt + 40.0).min(248.0);
                let span = (white_pt - black_pt).max(1.0);
                for px in expected.as_chunks_mut::<4>().0 {
                    let lum = 0.299 * px[0] as f32 + 0.587 * px[1] as f32 + 0.114 * px[2] as f32;
                    let t = ((lum - black_pt) / span).clamp(0.0, 1.0);
                    let s = t * t * (3.0 - 2.0 * t);
                    let v = ((t * 0.50 + s * 0.50) * 255.0).round().clamp(0.0, 255.0) as u8;
                    px[0] = v;
                    px[1] = v;
                    px[2] = v;
                }
            }
            ScanFilterKind::WarmPaper => {
                let (p_low, p_high) = percentiles(&expected, 0.02, 0.95);
                let black_pt = p_low.min(45.0);
                let white_pt = p_high.max(black_pt + 40.0).min(250.0);
                let span = (white_pt - black_pt).max(1.0);
                for px in expected.as_chunks_mut::<4>().0 {
                    let (r, g, b) = (px[0] as f32, px[1] as f32, px[2] as f32);
                    let lum = 0.299 * r + 0.587 * g + 0.114 * b;
                    let t = ((lum - black_pt) / span).clamp(0.0, 1.0);
                    let target_lum = t * 252.0;
                    let warm = t * t;
                    px[0] = (target_lum + (r - lum) * 0.85 + 4.0 * warm)
                        .round()
                        .clamp(0.0, 255.0) as u8;
                    px[1] = (target_lum + (g - lum) * 0.85 + 1.0 * warm)
                        .round()
                        .clamp(0.0, 255.0) as u8;
                    px[2] = (target_lum + (b - lum) * 0.85 - 10.0 * warm)
                        .round()
                        .clamp(0.0, 255.0) as u8;
                }
            }
            _ => unreachable!(),
        }

        let mut max_diff = 0u8;
        for (a, e) in actual.iter().zip(expected.iter()) {
            max_diff = max_diff.max(a.abs_diff(*e));
        }
        assert!(
            max_diff <= 1,
            "LUT filter {:?} exceeded 1 LSB vs per-pixel reference: max_diff={max_diff}",
            filter
        );
    }
}

#[test]
fn fused_neural_warp_f32_matches_f64_reference_all_rotations() {
    use mattar_core::scanner::NeuralDewarpGrid;

    let sw = 240usize;
    let sh = 320usize;
    // Radially symmetric 2D color gradient so spine_bias == 0 (no spine-gutter lift) and
    // sub-pixel f32 vs f64 coordinate precision is measured directly across all 4 rotations.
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
    let quad = ScannerQuad {
        tl_x: 0.06,
        tl_y: 0.05,
        tr_x: 0.94,
        tr_y: 0.07,
        br_x: 0.95,
        br_y: 0.94,
        bl_x: 0.05,
        bl_y: 0.95,
    };

    let gw = 31usize;
    let gh = 45usize;
    let mut coords = Vec::with_capacity(gw * gh * 2);
    for j in 0..gh {
        let v = j as f32 / (gh - 1) as f32;
        for i in 0..gw {
            let u = i as f32 / (gw - 1) as f32;
            let gx = (2.0 * u - 1.0) + 0.04 * (v - 0.5);
            let gy = (2.0 * v - 1.0) + 0.06 * (1.0 - (2.0 * u - 1.0).powi(2));
            coords.push(gx);
            coords.push(gy);
        }
    }
    let grid = NeuralDewarpGrid {
        grid_w: gw as u32,
        grid_h: gh as u32,
        coords,
    };
    let strength = 0.85f32;
    let strength_f64 = strength as f64;
    let sample_grid_ref_f64 = |u: f64, v: f64, max_x: f64, max_y: f64| -> (f64, f64) {
        let fx = u.clamp(0.0, 1.0) * (gw - 1) as f64;
        let fy = v.clamp(0.0, 1.0) * (gh - 1) as f64;
        let i0 = (fx.floor() as usize).min(gw - 2);
        let j0 = (fy.floor() as usize).min(gh - 2);
        let wx = fx - i0 as f64;
        let wy = fy - j0 as f64;
        let o00 = (j0 * gw + i0) * 2;
        let o10 = (j0 * gw + i0 + 1) * 2;
        let o01 = ((j0 + 1) * gw + i0) * 2;
        let o11 = ((j0 + 1) * gw + i0 + 1) * 2;
        let gx_top =
            grid.coords[o00] as f64 + (grid.coords[o10] as f64 - grid.coords[o00] as f64) * wx;
        let gx_bot =
            grid.coords[o01] as f64 + (grid.coords[o11] as f64 - grid.coords[o01] as f64) * wx;
        let gy_top = grid.coords[o00 + 1] as f64
            + (grid.coords[o10 + 1] as f64 - grid.coords[o00 + 1] as f64) * wx;
        let gy_bot = grid.coords[o01 + 1] as f64
            + (grid.coords[o11 + 1] as f64 - grid.coords[o01 + 1] as f64) * wx;
        let id_x = 2.0 * u - 1.0;
        let id_y = 2.0 * v - 1.0;
        let bx = id_x + (gx_top + (gx_bot - gx_top) * wy - id_x) * strength_f64;
        let by = id_y + (gy_top + (gy_bot - gy_top) * wy - id_y) * strength_f64;
        (
            ((bx + 1.0) * 0.5 * max_x).clamp(0.0, max_x),
            ((by + 1.0) * 0.5 * max_y).clamp(0.0, max_y),
        )
    };

    for rot in [0i32, 90, 180, 270] {
        let prepared = warp::prepare_warp(sw, sh, quad, 1024, rot).expect("valid prepared warp");
        let (actual, out_w, out_h, stats) =
            warp::warp_rotate_and_dewarp_fused(&src, sw, sh, quad, rot, 1024, &grid, strength);
        assert!(stats.applied);

        let (exp_w, exp_h) = (prepared.dst_w, prepared.dst_h);
        assert_eq!(out_w, exp_w);
        assert_eq!(out_h, exp_h);

        let h: [f64; 8] = prepared.h.map(|v| v as f64);
        let max_rx = (exp_w - 1) as f64;
        let max_ry = (exp_h - 1) as f64;
        let inv_w = 1.0 / (exp_w - 1).max(1) as f64;
        let inv_h = 1.0 / (exp_h - 1).max(1) as f64;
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
        let ref_sample = |x: f32, y: f32| -> [u8; 3] {
            let cx = x.clamp(0.0, (sw - 1) as f32);
            let cy = y.clamp(0.0, (sh - 1) as f32);
            let x0 = cx.floor() as isize;
            let y0 = cy.floor() as isize;
            let wx = exact_weights(cx - x0 as f32);
            let wy = exact_weights(cy - y0 as f32);
            let mut acc = [0.0f32; 3];
            for j in 0..4isize {
                let sy = (y0 + j - 1).clamp(0, (sh - 1) as isize) as usize;
                for i in 0..4isize {
                    let sx = (x0 + i - 1).clamp(0, (sw - 1) as isize) as usize;
                    let off = (sy * sw + sx) * 4;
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
        let mut max_diff = 0u8;
        for y in 0..exp_h {
            let v = y as f64 * inv_h;
            for x in 0..exp_w {
                let u = x as f64 * inv_w;
                let (rx, ry) = sample_grid_ref_f64(u, v, max_rx, max_ry);
                let inv_d = 1.0 / (h[6] * rx + h[7] * ry + 1.0);
                let sx = ((h[0] * rx + h[1] * ry + h[2]) * inv_d).clamp(0.0, (sw - 1) as f64);
                let sy = ((h[3] * rx + h[4] * ry + h[5]) * inv_d).clamp(0.0, (sh - 1) as f64);
                let exp_px = ref_sample(sx as f32, sy as f32);
                let off = (y * exp_w + x) * 4;
                for c in 0..3 {
                    max_diff = max_diff.max(actual[off + c].abs_diff(exp_px[c]));
                }
            }
        }
        assert!(
            max_diff <= 1,
            "Fused f32 neural warp rot={rot} exceeded 1 LSB vs f64 reference: max_diff={max_diff}"
        );
    }
}

fn fill_solid_paper(w: usize, h: usize, paper_rgb: [u8; 3]) -> Vec<u8> {
    let mut rgba = vec![255u8; w * h * 4];
    for i in 0..(w * h) {
        let o = i * 4;
        rgba[o] = paper_rgb[0];
        rgba[o + 1] = paper_rgb[1];
        rgba[o + 2] = paper_rgb[2];
        rgba[o + 3] = 255;
    }
    rgba
}

fn paint_border_thumb(
    rgba: &mut [u8],
    (w, h): (usize, usize),
    (cx, cy): (f32, f32),
    (rx, ry): (f32, f32),
    rgb: [u8; 3],
) {
    for y in 0..h {
        let dy = (y as f32 - cy) / ry;
        for x in 0..w {
            let dx = (x as f32 - cx) / rx;
            if dx * dx + dy * dy <= 1.0 {
                // Realistic cylindrical 3D finger shading matching inpaint.rs unit tests.
                let shade = 0.85 + 0.15 * (1.0 - dy * dy).max(0.0).sqrt();
                let o = (y * w + x) * 4;
                rgba[o] = (rgb[0] as f32 * shade).round().clamp(0.0, 255.0) as u8;
                rgba[o + 1] = (rgb[1] as f32 * shade).round().clamp(0.0, 255.0) as u8;
                rgba[o + 2] = (rgb[2] as f32 * shade).round().clamp(0.0, 255.0) as u8;
            }
        }
    }
}

#[test]
fn inpaint_detects_fitzpatrick_i_through_vi_on_neutral_and_warm_tungsten_paper() {
    let w = 260usize;
    let h = 340usize;

    // Neutral white paper vs. warm tungsten paper [246, 224, 186]
    let neutral_paper = [245u8, 244, 240];
    let tungsten_paper = [246u8, 224, 186];

    // Fitzpatrick I through VI tones on neutral paper (including cool-dark VI)
    let neutral_tones: &[(&str, [u8; 3])] = &[
        ("fitz_I_fair", [246, 220, 206]),
        ("fitz_II_light", [235, 195, 172]),
        ("fitz_III_medium", [208, 156, 124]),
        ("fitz_IV_olive", [172, 118, 88]),
        ("fitz_V_brown", [122, 78, 56]),
        ("fitz_VI_deep", [76, 52, 42]),
        ("fitz_VI_cool_dark", [54, 40, 36]),
    ];

    for &(label, skin_rgb) in neutral_tones {
        let mut buf = fill_solid_paper(w, h, neutral_paper);
        paint_border_thumb(&mut buf, (w, h), (252.0, 170.0), (34.0, 38.0), skin_rgb);

        let stats = inpaint::remove_border_fingers(&mut buf, w, h, None);
        assert!(
            stats.fingers_detected,
            "Expected {label} ({skin_rgb:?}) on neutral paper to be detected"
        );
        assert!(
            stats.removed_area_pct > 0.8,
            "Expected removed_area_pct > 0.8 for {label} on neutral paper, got {}",
            stats.removed_area_pct
        );

        let o = (170 * w + 244) * 4;
        let dr = (buf[o] as i32 - neutral_paper[0] as i32).abs();
        let dg = (buf[o + 1] as i32 - neutral_paper[1] as i32).abs();
        let db = (buf[o + 2] as i32 - neutral_paper[2] as i32).abs();
        assert!(
            dr < 25 && dg < 25 && db < 25,
            "Expected {label} on neutral paper to inpaint toward paper, got ({},{},{})",
            buf[o],
            buf[o + 1],
            buf[o + 2]
        );
    }

    // Fitzpatrick I through VI tones lit under warm tungsten [246, 224, 186]
    let tungsten_tones: &[(&str, [u8; 3])] = &[
        ("fitz_I_tungsten", [248, 208, 170]),
        ("fitz_II_tungsten", [236, 184, 144]),
        ("fitz_III_tungsten", [210, 148, 108]),
        ("fitz_IV_tungsten", [174, 114, 78]),
        ("fitz_V_tungsten", [124, 76, 50]),
        ("fitz_VI_deep_tungsten", [74, 50, 38]),
        ("fitz_VI_cool_dark_tungsten", [52, 40, 34]),
    ];

    for &(label, skin_rgb) in tungsten_tones {
        let mut buf = fill_solid_paper(w, h, tungsten_paper);
        paint_border_thumb(&mut buf, (w, h), (8.0, 170.0), (34.0, 38.0), skin_rgb);

        let stats = inpaint::remove_border_fingers(&mut buf, w, h, None);
        assert!(
            stats.fingers_detected,
            "Expected {label} ({skin_rgb:?}) on warm tungsten paper to be detected"
        );
        assert!(
            stats.removed_area_pct > 0.8,
            "Expected removed_area_pct > 0.8 for {label} on warm tungsten paper, got {}",
            stats.removed_area_pct
        );

        let o = (170 * w + 16) * 4;
        let dr = (buf[o] as i32 - tungsten_paper[0] as i32).abs();
        let dg = (buf[o + 1] as i32 - tungsten_paper[1] as i32).abs();
        let db = (buf[o + 2] as i32 - tungsten_paper[2] as i32).abs();
        assert!(
            dr < 25 && dg < 25 && db < 25,
            "Expected {label} on warm tungsten paper to inpaint toward paper, got ({},{},{})",
            buf[o],
            buf[o + 1],
            buf[o + 2]
        );
    }

    // Warm paper shadow on warm tungsten paper must remain rejected
    let mut shadow_buf = fill_solid_paper(w, h, tungsten_paper);
    paint_border_thumb(
        &mut shadow_buf,
        (w, h),
        (252.0, 170.0),
        (34.0, 38.0),
        [196, 178, 148],
    );
    let shadow_stats = inpaint::remove_border_fingers(&mut shadow_buf, w, h, None);
    assert!(
        !shadow_stats.fingers_detected,
        "Expected warm paper shadow on tungsten paper not to trigger finger removal"
    );
}

#[test]
fn inpaint_preserves_five_warm_printed_border_graphics() {
    let w = 260usize;
    let h = 340usize;
    let paper = [245u8, 244, 240];

    // Five distinct axis-aligned flat warm border graphics that share skin-like hues:
    // (name, x0..x1, y0..y1, rgb)
    type BorderGraphicSpec<'a> = (&'a str, usize, usize, usize, usize, [u8; 3]);
    let graphics: &[BorderGraphicSpec<'_>] = &[
        ("left_index_tab", 0, 34, 120, 184, [216, 152, 118]),
        ("right_sidebar_callout", 224, 260, 140, 210, [194, 128, 96]),
        ("top_header_accent_bar", 90, 170, 0, 32, [224, 168, 130]),
        ("bottom_left_corner_badge", 0, 44, 296, 340, [168, 108, 78]),
        ("bottom_footer_tag", 100, 164, 308, 340, [210, 146, 114]),
    ];

    for &(label, x0, x1, y0, y1, rgb) in graphics {
        let mut buf = fill_solid_paper(w, h, paper);
        for y in y0..y1 {
            for x in x0..x1 {
                let o = (y * w + x) * 4;
                buf[o] = rgb[0];
                buf[o + 1] = rgb[1];
                buf[o + 2] = rgb[2];
            }
        }
        let orig = buf.clone();

        let stats = inpaint::remove_border_fingers(&mut buf, w, h, None);
        assert!(
            !stats.fingers_detected,
            "Expected warm border graphic '{label}' to be preserved, got {stats:?}"
        );
        assert_eq!(stats.removed_area_pct, 0.0);
        assert_eq!(
            buf, orig,
            "Buffer should remain untouched for graphic '{label}'"
        );
    }
}

#[test]
fn inpaint_external_mask_bypasses_heuristic_gates_and_handles_edge_cases() {
    let w = 240usize;
    let h = 320usize;
    let paper = [244u8, 242, 238];

    // Case 1: Inset non-border ML mask (14px away from border -> fails seed_band = 2)
    {
        let mut buf = fill_solid_paper(w, h, paper);
        let mut mask = vec![0u8; w * h];
        for y in 120..160 {
            for x in 14..50 {
                let o = (y * w + x) * 4;
                buf[o] = 60;
                buf[o + 1] = 80;
                buf[o + 2] = 110;
                mask[y * w + x] = 255;
            }
        }
        let stats = inpaint::remove_border_fingers(&mut buf, w, h, Some(&mask));
        assert!(
            stats.fingers_detected,
            "Expected inset external_mask to be inpainted"
        );
        assert!(stats.removed_area_pct > 1.0);
        let o = (140 * w + 32) * 4;
        assert!(
            buf[o] > 215 && buf[o + 1] > 215 && buf[o + 2] > 210,
            "Expected inset masked region to inpaint to paper, got ({},{},{})",
            buf[o],
            buf[o + 1],
            buf[o + 2]
        );
    }

    // Case 2: Multi-finger wide-span ML mask (> 50% of right edge -> fails edge_span_norm <= 0.36)
    {
        let mut buf = fill_solid_paper(w, h, paper);
        let mut mask = vec![0u8; w * h];
        for y in 60..240 {
            for x in 204..w {
                let o = (y * w + x) * 4;
                buf[o] = 180;
                buf[o + 1] = 132;
                buf[o + 2] = 104;
                mask[y * w + x] = 255;
            }
        }
        let stats = inpaint::remove_border_fingers(&mut buf, w, h, Some(&mask));
        assert!(
            stats.fingers_detected,
            "Expected wide multi-finger external_mask to bypass edge_span_norm gate"
        );
        let o = (150 * w + 225) * 4;
        assert!(
            buf[o] > 215 && buf[o + 1] > 215 && buf[o + 2] > 210,
            "Expected multi-finger masked region to inpaint to paper, got ({},{},{})",
            buf[o],
            buf[o + 1],
            buf[o + 2]
        );
    }

    // Case 3: Narrow / gloved non-skin ML mask (fails aspect <= 3.1 and inward_depth_norm >= 0.032)
    {
        let mut buf = fill_solid_paper(w, h, paper);
        let mut mask = vec![0u8; w * h];
        for y in 90..190 {
            for x in 0..6 {
                let o = (y * w + x) * 4;
                buf[o] = 32;
                buf[o + 1] = 36;
                buf[o + 2] = 44;
                mask[y * w + x] = 255;
            }
        }
        let stats = inpaint::remove_border_fingers(&mut buf, w, h, Some(&mask));
        assert!(
            stats.fingers_detected,
            "Expected narrow non-skin external_mask to bypass geometry gates"
        );
        let o = (140 * w + 3) * 4;
        assert!(
            buf[o] > 215 && buf[o + 1] > 215 && buf[o + 2] > 210,
            "Expected narrow masked region to inpaint to paper, got ({},{},{})",
            buf[o],
            buf[o + 1],
            buf[o + 2]
        );
    }

    // Edge case 4: Mismatched mask length leaves buffer untouched
    {
        let orig = fill_solid_paper(w, h, paper);
        let mut buf = orig.clone();
        let bad_mask = vec![255u8; 10];
        let stats = inpaint::remove_border_fingers(&mut buf, w, h, Some(&bad_mask));
        assert!(!stats.fingers_detected);
        assert_eq!(stats.removed_area_pct, 0.0);
        assert_eq!(buf, orig);
    }

    // Edge case 5: Full-page mask safely falls back without modifying buffer
    {
        let orig = fill_solid_paper(w, h, paper);
        let mut buf = orig.clone();
        let full_mask = vec![255u8; w * h];
        let stats = inpaint::remove_border_fingers(&mut buf, w, h, Some(&full_mask));
        assert!(!stats.fingers_detected);
        assert_eq!(stats.removed_area_pct, 0.0);
        assert_eq!(buf, orig);
    }
}

#[test]
fn clean_page_lab_worker_pool_reuses_threads_and_is_deterministic_under_concurrency() {
    let w = 640usize;
    let h = 800usize;
    let src = build_synthetic_page(w, h, 0.0, true);

    // Warm up the persistent worker pool and capture reference output.
    let reference = apply_tone_and_filter(
        src.clone(),
        w as u32,
        h as u32,
        true,
        0.85,
        ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter reference");

    #[cfg(target_os = "linux")]
    let worker_tids = || -> Vec<String> {
        let mut tids = Vec::new();
        if let Ok(entries) = std::fs::read_dir("/proc/self/task") {
            for entry in entries.flatten() {
                let comm_path = entry.path().join("comm");
                if let Ok(comm) = std::fs::read_to_string(comm_path) {
                    if comm.trim().starts_with("mattar-scan-") {
                        tids.push(entry.file_name().to_string_lossy().into_owned());
                    }
                }
            }
        }
        tids.sort();
        tids
    };

    #[cfg(target_os = "linux")]
    let tids_before = worker_tids();
    #[cfg(target_os = "linux")]
    assert!(
        tids_before.len() <= 3,
        "Expected at most 3 background worker threads (4 total with caller), got {:?}",
        tids_before
    );

    // Sequential run after warmup must reuse the exact same worker threads and match byte-for-byte.
    let seq = apply_tone_and_filter(
        src.clone(),
        w as u32,
        h as u32,
        true,
        0.85,
        ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter sequential");
    assert_eq!(seq, reference);

    #[cfg(target_os = "linux")]
    {
        let tids_after = worker_tids();
        assert_eq!(
            tids_after, tids_before,
            "Expected persistent worker pool to reuse threads without spawning new OS threads"
        );
    }

    // Concurrent calls from 4 threads must all complete without deadlock and match byte-for-byte.
    let handles: Vec<_> = (0..4)
        .map(|_| {
            let buf = src.clone();
            std::thread::spawn(move || {
                apply_tone_and_filter(
                    buf,
                    w as u32,
                    h as u32,
                    true,
                    0.85,
                    ScanFilterKind::Original,
                )
                .expect("concurrent apply_tone_and_filter")
            })
        })
        .collect();

    for handle in handles {
        let out = handle
            .join()
            .expect("concurrent apply_tone_and_filter panicked");
        assert_eq!(out, reference);
    }
}

#[test]
fn sauvola_bw_handles_narrow_widths_and_both_histogram_paths() {
    // Narrow widths where w <= 2 * radius (radius >= 9 => 2 * radius >= 18) must not
    // underflow or panic, and must preserve alpha while producing grayscale RGB output.
    // Sub-16px widths (1, 7) are covered in `scanner::filters` unit tests.
    for (w, h) in [(17usize, 260usize), (18, 260), (19, 260)] {
        let buf = build_synthetic_page(w, h, 0.0, true);
        let buf = apply_tone_and_filter(
            buf,
            w as u32,
            h as u32,
            false,
            0.0,
            ScanFilterKind::BwDocument,
        )
        .expect("apply_tone_and_filter narrow BwDocument");
        assert_eq!(buf.len(), w * h * 4);
        for px in buf.as_chunks::<4>().0 {
            assert_eq!(px[0], px[1]);
            assert_eq!(px[1], px[2]);
            assert_eq!(px[3], 255);
        }
    }

    // Exercise both precomputed_hist = None (clean_page = false) and Some(...) (clean_page = true)
    // on a multi-worker page size (h >= 256, n >= 131_072).
    let w = 400usize;
    let h = 360usize;
    let src = build_synthetic_page(w, h, 0.0, true);
    for clean_page in [false, true] {
        let out = apply_tone_and_filter(
            src.clone(),
            w as u32,
            h as u32,
            clean_page,
            if clean_page { 0.7 } else { 0.0 },
            ScanFilterKind::BwDocument,
        )
        .unwrap();
        assert_eq!(out.len(), w * h * 4);
        // Clean paper margin stays white, text strokes stay dark
        assert_eq!(out[(10 * w + w - 10) * 4], 255);
        let dark_pixels = out
            .as_chunks::<4>()
            .0
            .iter()
            .filter(|px| px[0] <= 40)
            .count();
        assert!(
            dark_pixels > 500,
            "Expected legible dark text strokes for clean_page={clean_page}, got {dark_pixels}"
        );
    }
}

fn build_identity_neural_grid(grid_w: u32, grid_h: u32) -> mattar_core::scanner::NeuralDewarpGrid {
    let gw = grid_w as usize;
    let gh = grid_h as usize;
    let mut coords = Vec::with_capacity(gw * gh * 2);
    for j in 0..gh {
        let ny = (j as f32 / (gh - 1) as f32) * 2.0 - 1.0;
        for i in 0..gw {
            let nx = (i as f32 / (gw - 1) as f32) * 2.0 - 1.0;
            coords.push(nx);
            coords.push(ny);
        }
    }
    mattar_core::scanner::NeuralDewarpGrid {
        grid_w,
        grid_h,
        coords,
    }
}

#[test]
fn process_scan_page_identity_warp_avoids_rgba_clone_and_supports_slices() {
    let w = 240usize;
    let h = 320usize;
    let buf = build_synthetic_page(w, h, 0.0, false);
    let orig_ptr = buf.as_ptr();
    let orig_snapshot = buf.clone();

    let opts = ScannerOptions {
        quad: ScannerQuad::full_frame(),
        rotation_deg: 0,
        filter: ScanFilterKind::Original,
        clean_page: false,
        clean_strength: 0.0,
        flatten_page: false,
        flatten_strength: 0.0,
        remove_fingers: false,
        max_output_long_edge: 1024,
    };

    let owned_res = process_scan_page(buf, w as u32, h as u32, &opts, None, None)
        .expect("owned process_scan_page");
    assert_eq!(owned_res.width as usize, w);
    assert_eq!(owned_res.height as usize, h);
    assert_eq!(
        owned_res.rgba.as_ptr(),
        orig_ptr,
        "Expected owned identity process_scan_page to reuse input Vec without cloning"
    );
    assert_eq!(owned_res.rgba, orig_snapshot);

    // Slice caller remains backwards-compatible and produces identical pixels.
    let slice_res = process_scan_page(
        orig_snapshot.as_slice(),
        w as u32,
        h as u32,
        &opts,
        None,
        None,
    )
    .expect("slice process_scan_page");
    assert_eq!(slice_res.rgba, orig_snapshot);
}

#[test]
fn warp_identity_bypass_truncates_oversized_owned_buffer_without_reallocation() {
    let w = 128usize;
    let h = 160usize;
    let src_len = w * h * 4;
    let mut buf = build_synthetic_page(w, h, 0.0, false);
    buf.extend_from_slice(&[99u8; 64]);
    let orig_ptr = buf.as_ptr();
    let expected = buf[..src_len].to_vec();

    let prepared = warp::prepare_warp(w, h, ScannerQuad::full_frame(), 1024, 0)
        .expect("identity prepared warp");
    assert!(prepared.is_identity);

    let out = warp::warp_with_optional_dewarp_bicubic(buf, w, h, &prepared, None);
    assert_eq!(out.len(), src_len);
    assert_eq!(
        out.as_ptr(),
        orig_ptr,
        "Expected identity warp bypass to truncate owned Vec in-place without reallocating"
    );
    assert_eq!(out, expected);
}

#[test]
fn neural_dewarp_flat_bypass_avoids_rgba_clone_direct_and_fused() {
    let w = 240usize;
    let h = 320usize;
    let id_grid = build_identity_neural_grid(15, 11);

    // 1. Direct warp_rotate_and_dewarp_fused owned Vec passthrough + slice compatibility
    let snap1 = build_synthetic_page(w, h, 0.0, false);
    let (slice_out, slice_w, slice_h, slice_stats) = warp::warp_rotate_and_dewarp_fused(
        snap1.as_slice(),
        w,
        h,
        ScannerQuad::full_frame(),
        0,
        1024,
        &id_grid,
        0.85,
    );
    assert!(!slice_stats.applied);
    assert_eq!((slice_w, slice_h), (w, h));
    assert_eq!(slice_out, snap1);

    // 2. Direct warp_rotate_and_dewarp_fused owned Vec passthrough
    let buf2 = snap1.clone();
    let ptr2 = buf2.as_ptr();
    let (out2, rw, rh, stats2) = warp::warp_rotate_and_dewarp_fused(
        buf2,
        w,
        h,
        ScannerQuad::full_frame(),
        0,
        1024,
        &id_grid,
        0.85,
    );
    assert!(!stats2.applied);
    assert_eq!((rw, rh), (w, h));
    assert_eq!(
        out2.as_ptr(),
        ptr2,
        "Expected fused flat neural grid bypass to reuse owned Vec without cloning"
    );
    assert_eq!(out2, snap1);

    // 3. Full process_scan_page with owned Vec and flat neural grid
    let buf3 = snap1.clone();
    let ptr3 = buf3.as_ptr();
    let opts = ScannerOptions {
        quad: ScannerQuad::full_frame(),
        rotation_deg: 0,
        filter: ScanFilterKind::Original,
        clean_page: false,
        clean_strength: 0.0,
        flatten_page: true,
        flatten_strength: 0.85,
        remove_fingers: false,
        max_output_long_edge: 1024,
    };
    let res3 = process_scan_page(buf3, w as u32, h as u32, &opts, None, Some(&id_grid))
        .expect("process_scan_page flat neural bypass");
    assert!(!res3.dewarp_stats.applied);
    assert_eq!(
        res3.rgba.as_ptr(),
        ptr3,
        "Expected process_scan_page flat neural bypass to reuse owned Vec without cloning"
    );
    assert_eq!(res3.rgba, snap1);
}

#[test]
fn parallel_spine_gutter_lift_matches_scalar_reference() {
    let w = 640usize;
    let h = 480usize;
    let src = build_synthetic_page(w, h, 0.0, true);

    let scalar_ref = |rgba: &mut [u8], w: usize, h: usize, spine_bias: f32, strength: f32| {
        if spine_bias.abs() <= 0.35 || w == 0 || h == 0 || rgba.len() < w * h * 4 {
            return;
        }
        let s = strength.clamp(0.0, 1.0);
        let gutter_w = ((w as f32) * 0.18).round() as usize;
        let from_left = spine_bias > 0.0;
        let lift_scale = (spine_bias.abs().min(1.0) * 0.24 * s).min(0.28);
        let max_d = gutter_w.min(w);
        let inv_gw = 1.0 / gutter_w.max(1) as f32;
        for y in 0..h {
            let row_off = y * w * 4;
            for d in 0..max_d {
                let t = 1.0 - (d as f32 * inv_gw);
                let boost = 1.0 + t * t * lift_scale;
                let x = if from_left { d } else { w - 1 - d };
                let off = row_off + x * 4;
                rgba[off] = ((rgba[off] as f32) * boost + 0.5).clamp(0.0, 255.0) as u8;
                rgba[off + 1] = ((rgba[off + 1] as f32) * boost + 0.5).clamp(0.0, 255.0) as u8;
                rgba[off + 2] = ((rgba[off + 2] as f32) * boost + 0.5).clamp(0.0, 255.0) as u8;
            }
        }
    };

    for &(bias, strength) in &[(0.82f32, 0.9f32), (-0.76, 1.0), (0.20, 0.85)] {
        let mut got = src.clone();
        let mut expected = src.clone();
        dewarp::apply_spine_gutter_lift(&mut got, w, h, bias, strength);
        scalar_ref(&mut expected, w, h, bias, strength);
        assert_eq!(
            got, expected,
            "parallel apply_spine_gutter_lift diverged for bias={bias}, strength={strength}"
        );
    }
}

#[test]
fn inpaint_preserves_flat_rounded_warm_and_skin_toned_border_logos() {
    let w = 260usize;
    let h = 340usize;
    let paper = [245u8, 244, 240];

    // Flat circular/oval/badge border logos in orange, coral, terracotta, and skin-toned hues,
    // including antialiased curved edges.
    type RoundedLogoSpec<'a> = (&'a str, (f32, f32), (f32, f32), [u8; 3]);
    let logos: &[RoundedLogoSpec<'_>] = &[
        (
            "flat_orange_circle",
            (252.0, 170.0),
            (34.0, 38.0),
            [215, 125, 78],
        ),
        (
            "flat_coral_oval",
            (8.0, 170.0),
            (32.0, 40.0),
            [235, 128, 102],
        ),
        (
            "flat_terracotta_badge",
            (252.0, 160.0),
            (34.0, 36.0),
            [204, 112, 74],
        ),
        (
            "flat_skin_toned_oval",
            (252.0, 170.0),
            (34.0, 38.0),
            [208, 156, 124],
        ),
        (
            "flat_light_peach_logo",
            (8.0, 170.0),
            (34.0, 38.0),
            [235, 195, 172],
        ),
    ];

    for &(label, (cx, cy), (rx, ry), rgb) in logos {
        let mut buf = fill_solid_paper(w, h, paper);
        for y in 0..h {
            let dy = (y as f32 - cy) / ry;
            for x in 0..w {
                let dx = (x as f32 - cx) / rx;
                let dist = (dx * dx + dy * dy).sqrt();
                if dist <= 1.02 {
                    // Simulate 1px antialiased curved edge blending into paper
                    let alpha = ((1.02 - dist) / 0.06).clamp(0.0, 1.0);
                    let o = (y * w + x) * 4;
                    for c in 0..3 {
                        buf[o + c] =
                            (rgb[c] as f32 * alpha + paper[c] as f32 * (1.0 - alpha)).round() as u8;
                    }
                }
            }
        }
        let orig = buf.clone();
        let stats = inpaint::remove_border_fingers(&mut buf, w, h, None);
        assert!(
            !stats.fingers_detected,
            "Expected flat rounded border logo '{label}' ({rgb:?}) to stay untouched, got {stats:?}"
        );
        assert_eq!(stats.removed_area_pct, 0.0);
        assert_eq!(buf, orig, "Buffer should remain untouched for '{label}'");
    }
}

#[test]
fn dewarp_flattens_curved_dark_mode_page() {
    let w = 1200usize;
    let h = 1600usize;
    let bg = [28u8, 32, 40];
    let fg = [240u8, 240, 240];
    let mut buf = vec![0u8; w * h * 4];
    for px in buf.as_chunks_mut::<4>().0 {
        px[0] = bg[0];
        px[1] = bg[1];
        px[2] = bg[2];
        px[3] = 255;
    }

    // Paint 28 curved white text lines with ~3.5% parabolic sagitta across the dark page.
    let num_lines = 28usize;
    let top_y = 140.0f32;
    let bot_y = 1460.0f32;
    let amp = 0.035 * h as f32;
    for line_idx in 0..num_lines {
        let base_y = top_y + (bot_y - top_y) * (line_idx as f32 / (num_lines - 1) as f32);
        for x in 100..(w - 100) {
            // Simulate word gaps along the line
            if (x / 14) % 7 == 0 {
                continue;
            }
            let u = x as f32 / (w - 1) as f32;
            let curve = 4.0 * u * (1.0 - u) * amp;
            let cy = (base_y + curve).round() as isize;
            for dy in -3..=3 {
                let y = cy + dy;
                if y >= 0 && (y as usize) < h {
                    let o = (y as usize * w + x) * 4;
                    buf[o] = fg[0];
                    buf[o + 1] = fg[1];
                    buf[o + 2] = fg[2];
                }
            }
        }
    }

    let (_out, stats) = dewarp::flatten_page(buf, w, h, 0.85);
    assert!(
        stats.applied,
        "Expected curved dark-mode page to trigger dewarping, got {stats:?}"
    );
    assert!(
        stats.curvature_score > 0.012,
        "Expected curvature_score > 0.012 on curved dark-mode page, got {}",
        stats.curvature_score
    );
}
