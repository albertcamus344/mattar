use mattar_core::scanner::clean::rgb_to_lab_lut;
use mattar_core::scanner::detect::detect_page_quad;
use mattar_core::scanner::dewarp::flatten_page;
use mattar_core::scanner::{apply_tone_and_filter, ScanFilterKind};

#[test]
fn sauvola_bw_reaches_true_black_0_and_enhanced_color_lifts_warm_tungsten_paper() {
    let w = 160usize;
    let h = 160usize;
    let mut bw_buf = vec![240u8; w * h * 4];
    for px in bw_buf.as_chunks_mut::<4>().0 {
        px[3] = 255;
    }
    for y in 60..100 {
        for x in 40..120 {
            let off = (y * w + x) * 4;
            bw_buf[off] = 15;
            bw_buf[off + 1] = 15;
            bw_buf[off + 2] = 15;
        }
    }
    let bw_buf = apply_tone_and_filter(
        bw_buf,
        w as u32,
        h as u32,
        false,
        0.0,
        ScanFilterKind::BwDocument,
    )
    .expect("apply_tone_and_filter BwDocument");
    let dark_off = (80 * w + 80) * 4;
    assert_eq!(
        bw_buf[dark_off], 0,
        "Expected BwDocument ink core to reach true black 0u8"
    );

    // Warm tungsten paper (R=218, G=202, B=176 -> chroma 42) with dark ink
    let mut warm_buf = vec![0u8; w * h * 4];
    for px in warm_buf.as_chunks_mut::<4>().0 {
        px[0] = 218;
        px[1] = 202;
        px[2] = 176;
        px[3] = 255;
    }
    for y in 20..40 {
        for x in 20..80 {
            let off = (y * w + x) * 4;
            warm_buf[off] = 24;
            warm_buf[off + 1] = 22;
            warm_buf[off + 2] = 20;
        }
    }
    let warm_buf = apply_tone_and_filter(
        warm_buf,
        w as u32,
        h as u32,
        false,
        0.0,
        ScanFilterKind::EnhancedColor,
    )
    .expect("apply_tone_and_filter EnhancedColor");
    let paper_off = (120 * w + 120) * 4;
    assert!(
        warm_buf[paper_off] > 230,
        "Expected EnhancedColor to brighten warm tungsten paper when clean_page=false, got R={}",
        warm_buf[paper_off]
    );
}

#[test]
fn clean_page_lab_lifts_cool_cast_shadow_on_warm_indoor_paper() {
    let w = 240usize;
    let h = 240usize;
    let mut rgba = vec![0u8; w * h * 4];
    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            if x < w / 2 {
                // Cool skylight cast shadow on warm paper
                rgba[off] = 132;
                rgba[off + 1] = 136;
                rgba[off + 2] = 152;
            } else {
                // Warm indoor lit paper
                rgba[off] = 236;
                rgba[off + 1] = 220;
                rgba[off + 2] = 185;
            }
            rgba[off + 3] = 255;
        }
    }
    // Add crisp dark ink lines on both halves
    for y in (40..200).step_by(20) {
        for x in 30..(w - 30) {
            let off = (y * w + x) * 4;
            rgba[off] = 25;
            rgba[off + 1] = 25;
            rgba[off + 2] = 25;
        }
    }

    let rgba = apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        1.0,
        ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter clean_page");

    let shadow_off = (110 * w + 50) * 4;
    let lit_off = (110 * w + 190) * 4;
    let (sl, _, sb) = rgb_to_lab_lut(rgba[shadow_off], rgba[shadow_off + 1], rgba[shadow_off + 2]);
    let (ll, _, _) = rgb_to_lab_lut(rgba[lit_off], rgba[lit_off + 1], rgba[lit_off + 2]);
    assert!(
        sl > 86.0 && (ll - sl).abs() < 10.0,
        "Expected cool shadow on warm paper to lift cleanly: shadow_L={sl:.1}, lit_L={ll:.1}"
    );
    assert!(
        sb > -10.0,
        "Expected cool shadow not to suffer boosted blue cast: b*={sb:.1}"
    );
}

#[test]
fn clean_page_lab_lifts_sharp_neutral_border_cast_shadow() {
    let w = 240usize;
    let h = 240usize;
    let mut rgba = vec![240u8; w * h * 4];
    for px in rgba.as_chunks_mut::<4>().0 {
        px[3] = 255;
    }
    // Sharp angled border cast shadow covering ~24-32% of left width (L* ~ 58) with readable text inside
    for y in 0..h {
        let shadow_edge = 76usize.saturating_sub(y / 12);
        for x in 0..shadow_edge {
            let off = (y * w + x) * 4;
            rgba[off] = 135;
            rgba[off + 1] = 135;
            rgba[off + 2] = 135;
        }
    }
    for y in (40..200).step_by(24) {
        for x in 16..200 {
            let off = (y * w + x) * 4;
            rgba[off] = 24;
            rgba[off + 1] = 24;
            rgba[off + 2] = 24;
        }
    }

    let rgba = apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        1.0,
        ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter clean_page");
    let shadow_off = (110 * w + 30) * 4;
    let (sl, _, _) = rgb_to_lab_lut(rgba[shadow_off], rgba[shadow_off + 1], rgba[shadow_off + 2]);
    assert!(
        sl > 84.0,
        "Expected sharp neutral border shadow (28% width) to lift instead of being locked as a sidebar, got L*={sl:.1}"
    );
}

#[test]
fn dewarp_straightens_s_curved_and_tilted_curved_baselines() {
    let w = 240usize;
    let h = 320usize;
    let mut rgba = vec![244u8; w * h * 4];
    for px in rgba.as_chunks_mut::<4>().0 {
        px[3] = 255;
    }

    // Render S-curved + slightly tilted text lines across the page
    for line_idx in 0..10 {
        let base_y = 40.0 + line_idx as f32 * 24.0;
        for x in 24..(w - 24) {
            let u = x as f32 / (w - 1) as f32;
            let s_curve = 9.0 * (2.0 * std::f32::consts::PI * u).sin() + 6.0 * (u - 0.5);
            let yc = (base_y + s_curve).round() as isize;
            for dy in -1..=1 {
                let yy = yc + dy;
                if yy >= 0 && (yy as usize) < h {
                    let off = (yy as usize * w + x) * 4;
                    rgba[off] = 25;
                    rgba[off + 1] = 25;
                    rgba[off + 2] = 25;
                }
            }
        }
    }

    // Fit a straight line through the ink centroids of each row of text. A tilted
    // but straight baseline should have near-zero residual curvature.
    let baseline_rms = |image: &[u8]| {
        let mut squared_error = 0.0;
        let mut count = 0;
        for line in 0..10 {
            let center = 40 + line * 24;
            let mut points = Vec::new();
            for x in 28..w - 28 {
                let mut weight = 0.0;
                let mut moment = 0.0;
                for y in center - 11..=center + 11 {
                    let ink = 200u8.saturating_sub(image[(y * w + x) * 4]) as f64;
                    weight += ink;
                    moment += y as f64 * ink;
                }
                assert!(weight > 0.0, "Missing ink on line {line} at x={x}");
                points.push((x as f64 - (w - 1) as f64 / 2.0, moment / weight));
            }
            let mean = points.iter().map(|p| p.1).sum::<f64>() / points.len() as f64;
            let slope = points.iter().map(|(x, y)| x * (y - mean)).sum::<f64>()
                / points.iter().map(|(x, _)| x * x).sum::<f64>();
            for (x, y) in points {
                squared_error += (y - mean - slope * x).powi(2);
                count += 1;
            }
        }
        (squared_error / count as f64).sqrt()
    };
    let before = baseline_rms(&rgba);
    let (flattened, stats) = flatten_page(rgba, w, h, 1.0);
    assert!(
        stats.applied,
        "Expected S-curved + tilted baselines to trigger geometric dewarp, got {stats:?}"
    );
    let after = baseline_rms(&flattened);
    assert!(after < before * 0.5, "Baseline RMS: {before} -> {after}");
}

#[test]
fn detect_handles_tall_receipt_aspect_ratio_cleanly() {
    let w = 120usize;
    let h = 720usize; // 6:1 tall receipt
    let mut luma = vec![42u8; w * h];
    for y in 48..(h - 48) {
        for x in 14..(w - 14) {
            luma[y * w + x] = 236;
        }
    }
    let res = detect_page_quad(&luma, w, h, None, 0.0);
    assert!(
        res.detected,
        "Expected 6:1 tall receipt to be detected: {res:?}"
    );
    assert!(
        !res.is_double_page,
        "Tall receipt must not split as double-page spread"
    );
}
