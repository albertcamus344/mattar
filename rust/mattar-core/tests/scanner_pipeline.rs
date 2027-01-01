use mattar_core::scanner::{ScanFilterKind, ScannerOptions, ScannerQuad, process_scan_page};

/// Corpus test exercising every stage of the Rust scanner pipeline together:
/// perspective bicubic warp -> orthogonal rotation -> curved-book dewarp -> border thumb
/// Telea inpainting -> LAB cast-shadow removal -> all 6 document enhancement filters.
#[test]
fn full_pipeline_multi_artifact_document() {
    let w = 420usize;
    let h = 560usize;
    let mut rgba = vec![0u8; w * h * 4];

    // Dark desk background + slightly perspective-inset document with:
    // - hard cast shadow on left half
    // - bowed text lines
    // - right-edge skin thumb occlusion
    // - red stamp in bottom-left
    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            let in_page = (42..378).contains(&x) && (48..512).contains(&y);
            if !in_page {
                rgba[off] = 38;
                rgba[off + 1] = 40;
                rgba[off + 2] = 44;
                rgba[off + 3] = 255;
                continue;
            }

            let px = x - 42;
            let py = y - 48;
            let pw = 336usize;
            let ph = 464usize;

            // Warm paper with cast shadow on left half
            let shadow = if px < pw / 2 { 0.62f32 } else { 1.0f32 };
            let mut r = (242.0 * shadow) as u8;
            let mut g = (234.0 * shadow) as u8;
            let mut b = (212.0 * shadow) as u8;

            // Bowed horizontal text lines
            let spacing = ph / 8;
            for line_idx in 1..=7 {
                let u = (px as f32 / pw as f32) * 2.0 - 1.0;
                let line_y = (line_idx * spacing) as f32 + 16.0 * (1.0 - u * u);
                if (py as f32 - line_y).abs() <= 1.2
                    && px > 30
                    && px < pw - 30
                    && (px / 18) % 5 != 4
                {
                    r = (26.0 * shadow) as u8;
                    g = (26.0 * shadow) as u8;
                    b = (26.0 * shadow) as u8;
                }
            }

            // Red official stamp at bottom-left
            let sdx = px as f32 - 80.0;
            let sdy = py as f32 - 380.0;
            if sdx * sdx + sdy * sdy <= 18.0 * 18.0 {
                r = (208.0 * shadow) as u8;
                g = (42.0 * shadow) as u8;
                b = (44.0 * shadow) as u8;
            }

            // Right-edge thumb entering the page
            let tdx = (px as f32 - (pw as f32 - 6.0)) / 36.0;
            let tdy = (py as f32 - (ph as f32 * 0.5)) / 42.0;
            if tdx * tdx + tdy * tdy <= 1.0 {
                r = 206;
                g = 148;
                b = 114;
            }

            rgba[off] = r;
            rgba[off + 1] = g;
            rgba[off + 2] = b;
            rgba[off + 3] = 255;
        }
    }

    let quad = ScannerQuad {
        tl_x: 42.0 / w as f32,
        tl_y: 48.0 / h as f32,
        tr_x: 378.0 / w as f32,
        tr_y: 48.0 / h as f32,
        br_x: 378.0 / w as f32,
        br_y: 512.0 / h as f32,
        bl_x: 42.0 / w as f32,
        bl_y: 512.0 / h as f32,
    };

    for filter in [
        ScanFilterKind::Original,
        ScanFilterKind::EnhancedColor,
        ScanFilterKind::BwDocument,
        ScanFilterKind::Grayscale,
        ScanFilterKind::Whiteboard,
        ScanFilterKind::WarmPaper,
    ] {
        let opts = ScannerOptions {
            quad,
            rotation_deg: 0,
            filter,
            clean_page: true,
            clean_strength: 0.85,
            flatten_page: true,
            flatten_strength: 0.85,
            remove_fingers: true,
            max_output_long_edge: 1200,
        };
        let res = process_scan_page(&rgba, w as u32, h as u32, &opts, None, None)
            .expect("full pipeline must succeed");
        assert!(res.width >= 200 && res.height >= 300);
        assert_eq!(res.rgba.len(), (res.width * res.height * 4) as usize);
        assert!(
            res.finger_stats.fingers_detected,
            "Expected right-edge thumb to be detected for {:?}",
            filter
        );
        assert!(
            res.dewarp_stats.applied,
            "Expected bowed page to trigger dewarp for {:?}",
            filter
        );
    }

    // Verify 90-degree rotation swaps output dimensions cleanly
    let rot_opts = ScannerOptions {
        quad,
        rotation_deg: 90,
        filter: ScanFilterKind::EnhancedColor,
        clean_page: true,
        clean_strength: 0.72,
        flatten_page: false,
        flatten_strength: 0.0,
        remove_fingers: true,
        max_output_long_edge: 1200,
    };
    let rot_res = process_scan_page(&rgba, w as u32, h as u32, &rot_opts, None, None)
        .expect("rotated pipeline must succeed");
    assert!(
        rot_res.width > rot_res.height,
        "Expected landscape dims after 90-deg rotation"
    );
}

#[test]
fn rejects_invalid_and_degenerate_buffers_gracefully() {
    let opts = ScannerOptions {
        quad: ScannerQuad::full_frame(),
        rotation_deg: 0,
        filter: ScanFilterKind::EnhancedColor,
        clean_page: true,
        clean_strength: 0.7,
        flatten_page: true,
        flatten_strength: 0.7,
        remove_fingers: true,
        max_output_long_edge: 1024,
    };
    assert!(process_scan_page(&[], 0, 0, &opts, None, None).is_err());
    assert!(process_scan_page(&[0u8; 100], 100, 100, &opts, None, None).is_err());
}

#[test]
fn clean_page_and_whiteboard_neutralizes_cool_and_warm_lit_boards() {
    use mattar_core::scanner::apply_tone_and_filter;

    let w = 240usize;
    let h = 240usize;
    let boards: [(&str, [u8; 3]); 3] = [
        ("cool-lit whiteboard", [172, 188, 208]),
        ("warm-lit whiteboard 1", [208, 194, 168]),
        ("warm-lit whiteboard 2", [192, 180, 156]),
    ];

    for (name, bg) in boards {
        let mut base = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                let mut rgb = bg;
                if (20..36).contains(&y) && (20..120).contains(&x) {
                    rgb = [26, 28, 30];
                } else if (60..76).contains(&y) && (20..160).contains(&x) {
                    rgb = [196, 36, 40];
                } else if (100..116).contains(&y) && (20..160).contains(&x) {
                    rgb = [28, 74, 192];
                } else if (140..156).contains(&y) && (20..160).contains(&x) {
                    rgb = [32, 148, 56];
                }
                base[off] = rgb[0];
                base[off + 1] = rgb[1];
                base[off + 2] = rgb[2];
                base[off + 3] = 255;
            }
        }

        // 1. Default pipeline path (`apply_tone_and_filter` with clean_strength=0.85 + Whiteboard)
        let out_pipeline = apply_tone_and_filter(
            base.clone(),
            w as u32,
            h as u32,
            true,
            0.85,
            ScanFilterKind::Whiteboard,
        )
        .expect("apply_tone_and_filter must succeed");

        // 2. Two-call path (`clean_page` with Original followed by `Whiteboard` without cleaning)
        let out_cleaned = apply_tone_and_filter(
            base.clone(),
            w as u32,
            h as u32,
            true,
            0.85,
            ScanFilterKind::Original,
        )
        .expect("apply_tone_and_filter clean_page must succeed");
        let out_direct = apply_tone_and_filter(
            out_cleaned,
            w as u32,
            h as u32,
            false,
            0.0,
            ScanFilterKind::Whiteboard,
        )
        .expect("apply_tone_and_filter Whiteboard must succeed");

        for (path_name, out) in [
            ("apply_tone_and_filter", &out_pipeline),
            ("two-step clean + Whiteboard", &out_direct),
        ] {
            let bg_off = (200 * w + 120) * 4;
            let rgb = [out[bg_off], out[bg_off + 1], out[bg_off + 2]];
            let lum = 0.299 * rgb[0] as f32 + 0.587 * rgb[1] as f32 + 0.114 * rgb[2] as f32;
            let chroma = rgb[0].max(rgb[1]).max(rgb[2]) - rgb[0].min(rgb[1]).min(rgb[2]);
            assert!(
                lum >= 245.0 && chroma <= 8,
                "{name} ({path_name}): expected bright neutral white (L>=245, C<=8), got rgb={rgb:?} L={lum:.1} C={chroma}"
            );

            // Red, blue, and green marker strokes must remain vivid
            let red_off = (68 * w + 90) * 4;
            assert!(
                out[red_off] > out[red_off + 1].saturating_add(100),
                "{name} ({path_name}): red marker washed out: {:?}",
                &out[red_off..red_off + 3]
            );
            let blue_off = (108 * w + 90) * 4;
            assert!(
                out[blue_off + 2] > out[blue_off].saturating_add(90),
                "{name} ({path_name}): blue marker washed out: {:?}",
                &out[blue_off..blue_off + 3]
            );
            let green_off = (148 * w + 90) * 4;
            assert!(
                out[green_off + 1] > out[green_off].saturating_add(60),
                "{name} ({path_name}): green marker washed out: {:?}",
                &out[green_off..green_off + 3]
            );
        }
    }
}

#[test]
fn enhanced_color_and_original_separate_cool_lighting_from_pastel_blue_forms() {
    use mattar_core::scanner::apply_tone_and_filter;

    let w = 200usize;
    let h = 200usize;
    let make_sheet = |bg: [u8; 3]| {
        let mut rgba = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                let is_text = (40..150).contains(&y) && y % 20 < 2 && (24..176).contains(&x);
                let rgb = if is_text { [24, 24, 26] } else { bg };
                rgba[off] = rgb[0];
                rgba[off + 1] = rgb[1];
                rgba[off + 2] = rgb[2];
                rgba[off + 3] = 255;
            }
        }
        rgba
    };

    // Mild cool daylight cast on white paper should neutralize in EnhancedColor
    let cool_paper = make_sheet([215, 225, 238]);
    let cool_out = apply_tone_and_filter(
        cool_paper,
        w as u32,
        h as u32,
        true,
        0.85,
        ScanFilterKind::EnhancedColor,
    )
    .expect("cool paper clean + EnhancedColor");
    let bg_off = (180 * w + 100) * 4;
    let cool_rgb = [cool_out[bg_off], cool_out[bg_off + 1], cool_out[bg_off + 2]];
    let cool_lum =
        0.299 * cool_rgb[0] as f32 + 0.587 * cool_rgb[1] as f32 + 0.114 * cool_rgb[2] as f32;
    let cool_chroma = cool_rgb[0].max(cool_rgb[1]).max(cool_rgb[2])
        - cool_rgb[0].min(cool_rgb[1]).min(cool_rgb[2]);
    assert!(
        cool_lum >= 245.0 && cool_chroma <= 8,
        "Expected mild cool daylight paper to neutralize in EnhancedColor (L>=245, C<=8), got rgb={cool_rgb:?} L={cool_lum:.1} C={cool_chroma}"
    );

    // Bright and saturated pastel-blue forms must retain their blue tint in Original and EnhancedColor
    for (name, bg, min_b_minus_r) in [
        ("bright pastel-blue form", [212u8, 230u8, 250u8], 24i32),
        ("saturated pastel-blue form", [185u8, 215u8, 248u8], 40i32),
    ] {
        let sheet = make_sheet(bg);
        for filter in [ScanFilterKind::Original, ScanFilterKind::EnhancedColor] {
            let out = apply_tone_and_filter(sheet.clone(), w as u32, h as u32, true, 0.85, filter)
                .expect("pastel-blue form pipeline");
            let rgb = [out[bg_off], out[bg_off + 1], out[bg_off + 2]];
            let b_minus_r = rgb[2] as i32 - rgb[0] as i32;
            assert!(
                b_minus_r >= min_b_minus_r,
                "Expected {name} in {:?} to preserve blue tint (B-R >= {min_b_minus_r}), got rgb={rgb:?} (B-R={b_minus_r})",
                filter
            );
        }
    }
}
