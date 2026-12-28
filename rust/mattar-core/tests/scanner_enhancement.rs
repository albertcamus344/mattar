use mattar_core::scanner::{process_scan_page, ScanFilterKind, ScannerOptions, ScannerQuad};

#[test]
fn hard_cast_shadow_is_removed_without_halos() {
    let w = 240usize;
    let h = 320usize;
    let mut rgba = vec![0u8; w * h * 4];

    // Abrupt step-function cast shadow: left half is dark shadow (112), right half is bright (238),
    // with dark 2px text lines spanning across the shadow boundary.
    for y in 0..h {
        for x in 0..w {
            let mut v = if x < w / 2 { 112u8 } else { 238u8 };
            if y > 60 && y < 260 && y % 20 < 2 && x > 30 && x < 210 {
                v = if x < w / 2 { 20u8 } else { 32u8 };
            }
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    let opts = ScannerOptions {
        quad: ScannerQuad::full_frame(),
        rotation_deg: 0,
        filter: ScanFilterKind::Original,
        clean_page: true,
        clean_strength: 0.95,
        flatten_page: false,
        flatten_strength: 0.0,
        remove_fingers: false,
        max_output_long_edge: 1024,
    };

    let res =
        process_scan_page(&rgba, w as u32, h as u32, &opts, None, None).expect("process_scan_page");
    let ow = res.width as usize;
    // Sample paper background on shadowed left side (x=60, y=50) and lit right side (x=180, y=50)
    let left_l = res.rgba[(50 * ow + 60) * 4] as i32;
    let right_l = res.rgba[(50 * ow + 180) * 4] as i32;
    assert!(
        left_l > 215,
        "Expected shadowed paper to brighten >215, got {}",
        left_l
    );
    assert!(
        (left_l - right_l).abs() < 20,
        "Expected uniform paper across hard shadow boundary, left={} right={}",
        left_l,
        right_l
    );

    // Ensure dark text inside the shadow remained dark and legible
    let shadow_ink = res.rgba[(80 * ow + 60) * 4];
    assert!(
        shadow_ink < 110,
        "Expected text inside cast shadow to remain crisp & dark, got {}",
        shadow_ink
    );
}

#[test]
fn yellowed_paper_neutralizes_while_colored_stamp_stays_vivid() {
    let w = 220usize;
    let h = 280usize;
    let mut rgba = vec![0u8; w * h * 4];

    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            // Warm yellowed paper (R=235, G=224, B=182)
            let (mut r, mut g, mut b) = (235u8, 224u8, 182u8);
            // Red official stamp in the lower-right corner
            let dx = x as f32 - 160.0;
            let dy = y as f32 - 210.0;
            if dx * dx + dy * dy <= 22.0 * 22.0 {
                r = 210;
                g = 42;
                b = 45;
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
        clean_strength: 0.90,
        flatten_page: false,
        flatten_strength: 0.0,
        remove_fingers: false,
        max_output_long_edge: 1024,
    };

    let res =
        process_scan_page(&rgba, w as u32, h as u32, &opts, None, None).expect("process_scan_page");
    let ow = res.width as usize;

    // Background paper at (40, 40) should neutralize away from yellow
    let p_off = (40 * ow + 40) * 4;
    let (pr, pg, pb) = (
        res.rgba[p_off] as i32,
        res.rgba[p_off + 1] as i32,
        res.rgba[p_off + 2] as i32,
    );
    assert!(
        pr > 230 && pg > 230 && pb > 220,
        "Expected yellowed paper to neutralize to bright white, got ({}, {}, {})",
        pr,
        pg,
        pb
    );
    assert!(
        (pr - pb).abs() < 18,
        "Expected yellow cast to be reduced (|R-B| < 18), got ({}, {}, {})",
        pr,
        pg,
        pb
    );

    // Red stamp at (160, 210) must stay strongly red
    let s_off = (210 * ow + 160) * 4;
    let (sr, sg, sb) = (
        res.rgba[s_off] as i32,
        res.rgba[s_off + 1] as i32,
        res.rgba[s_off + 2] as i32,
    );
    assert!(
        sr - sg > 80 && sr - sb > 80,
        "Expected red stamp chroma to be preserved, got ({}, {}, {})",
        sr,
        sg,
        sb
    );
}

#[test]
fn sauvola_bw_document_preserves_fine_text_and_cleans_textured_margins() {
    let w = 240usize;
    let h = 300usize;
    let mut rgba = vec![0u8; w * h * 4];

    for y in 0..h {
        for x in 0..w {
            // Subtle paper grain in margins (+/- 3 luma)
            let grain = ((x * 7 + y * 13) % 7) as u8;
            let mut v = 232u8 + grain;
            // Fine 2px text strokes in the center
            if (100..=200).contains(&y) && y % 14 < 2 && (50..=190).contains(&x) {
                v = 48;
            }
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    let opts = ScannerOptions {
        quad: ScannerQuad::full_frame(),
        rotation_deg: 0,
        filter: ScanFilterKind::BwDocument,
        clean_page: true,
        clean_strength: 0.75,
        flatten_page: false,
        flatten_strength: 0.0,
        remove_fingers: false,
        max_output_long_edge: 1024,
    };

    let res =
        process_scan_page(&rgba, w as u32, h as u32, &opts, None, None).expect("process_scan_page");
    let ow = res.width as usize;

    // Clean margin at (20, 20) must be pure white (no salt-and-pepper noise)
    let margin_v = res.rgba[(20 * ow + 20) * 4];
    assert!(
        margin_v >= 250,
        "Expected blank textured margin to be pure white, got {}",
        margin_v
    );

    // Fine text stroke at (100, 112) must remain crisp dark ink
    let stroke_v = res.rgba[(112 * ow + 100) * 4];
    assert!(
        stroke_v < 70,
        "Expected fine 2px text stroke to remain crisp black, got {}",
        stroke_v
    );
}

#[test]
fn cast_shadow_235_to_120_has_no_dark_boundary_stripe() {
    let w = 1600usize;
    let h = 2000usize;
    let mut rgba = vec![0u8; w * h * 4];

    for y in 0..h {
        for x in 0..w {
            let v = if x < w / 2 { 120u8 } else { 235u8 };
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    rgba = mattar_core::scanner::apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        1.0,
        mattar_core::scanner::ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter");

    // Inspect a horizontal scanline across the shadow boundary at y = h / 2.
    let y = h / 2;
    let mut dark_pixels_near_edge = 0usize;
    let mut min_luma = 255u8;
    for x in (w / 2 - 40)..(w / 2 + 40) {
        let v = rgba[(y * w + x) * 4];
        if v < min_luma {
            min_luma = v;
        }
        if v < 210 {
            dark_pixels_near_edge += 1;
        }
    }

    assert!(
        min_luma >= 210,
        "Expected no dark boundary stripe below luma 210 across 235-to-120 cast shadow, got min_luma={} ({} pixels < 210)",
        min_luma,
        dark_pixels_near_edge
    );
}

#[test]
fn neutral_gray_300x300_box_stays_dark_at_center() {
    let w = 1600usize;
    let h = 2000usize;
    let mut rgba = vec![0u8; w * h * 4];

    let bx0 = 650usize;
    let bx1 = 950usize;
    let by0 = 850usize;
    let by1 = 1150usize;

    for y in 0..h {
        for x in 0..w {
            let v = if x >= bx0 && x < bx1 && y >= by0 && y < by1 {
                85u8
            } else {
                235u8
            };
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    rgba = mattar_core::scanner::apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        1.0,
        mattar_core::scanner::ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter");

    // Center of the 300x300 gray box must remain dark (not washed out to paper white ~252).
    let center_v = rgba[(1000 * w + 800) * 4];
    assert!(
        center_v < 115,
        "Expected 300x300 luma-85 gray box center to stay dark (< 115), got {}",
        center_v
    );

    // Surrounding paper must still clean to bright white.
    let paper_v = rgba[(200 * w + 200) * 4];
    assert!(
        paper_v > 235,
        "Expected surrounding paper to stay bright white (> 235), got {}",
        paper_v
    );
}

#[test]
fn border_touching_monochrome_photo_patch_is_protected() {
    let w = 800usize;
    let h = 1000usize;
    let mut rgba = vec![0u8; w * h * 4];

    // Neutral white paper with a monochrome textured photo patch touching the top-left border.
    for y in 0..h {
        for x in 0..w {
            let v = if x < 240 && y < 240 {
                // Multi-tone neutral photo pattern (checker + sinusoidal shading, 16px blocks)
                let tile = ((x / 16) + (y / 16)) % 2;
                if tile == 0 {
                    65u8
                } else {
                    155u8
                }
            } else {
                235u8
            };
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    rgba = mattar_core::scanner::apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        1.0,
        mattar_core::scanner::ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter");

    // Sample a dark tile inside the border-touching monochrome photo patch.
    let dark_tile = rgba[(104 * w + 104) * 4];
    let light_tile = rgba[(104 * w + 120) * 4];
    assert!(
        dark_tile < 115,
        "Expected dark tones in border-touching monochrome photo to stay dark (< 115), got {}",
        dark_tile
    );
    assert!(
        light_tile > dark_tile + 40,
        "Expected tonal contrast in monochrome photo to be preserved, dark={} light={}",
        dark_tile,
        light_tile
    );
}

#[test]
fn full_bleed_dark_header_with_white_title_and_gray_sidebar_are_protected() {
    let w = 600usize;
    let h = 800usize;
    let mut rgba = vec![0u8; w * h * 4];

    // White page (235) with:
    // - Full-bleed dark charcoal header (luma 65) at top y in 0..110, touching top/left/right
    //   borders, containing white title strokes (luma 245)
    // - Full-bleed medium-gray sidebar (luma 125) on left x in 0..144 (24% width), y in 110..800,
    //   touching left/bottom borders, containing dark text strokes (luma 30)
    // - Dark body text (luma 30) on white paper
    for y in 0..h {
        for x in 0..w {
            let v = if y < 110 {
                // White title letters inside the dark header
                let in_title = (40..72).contains(&y)
                    && (80..520).contains(&x)
                    && ((x % 24) < 6 || (y < 46 && (x % 24) < 16));
                if in_title {
                    245u8
                } else {
                    65u8
                }
            } else if x < 144 {
                // Dark text inside gray sidebar
                let in_sidebar_text = y > 160 && y < 700 && y % 28 < 3 && x > 20 && x < 120;
                if in_sidebar_text {
                    30u8
                } else {
                    125u8
                }
            } else {
                // Dark body text on white paper
                let in_body_text = y > 160 && y < 720 && y % 24 < 2 && x > 180 && x < 560;
                if in_body_text {
                    30u8
                } else {
                    235u8
                }
            };
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    rgba = mattar_core::scanner::apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        1.0,
        mattar_core::scanner::ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter");

    // Header background far from title text and near title text must remain dark (not bleached to ~221)
    let header_bg_left = rgba[(55 * w + 30) * 4];
    let header_bg_top = rgba[(18 * w + 300) * 4];
    let header_title = rgba[(42 * w + 82) * 4];
    assert!(
        header_bg_left < 95 && header_bg_top < 95,
        "Expected full-bleed dark header background to stay dark (< 95), got left={} top={}",
        header_bg_left,
        header_bg_top
    );
    assert!(
        header_title > 230 && (header_title as i32 - header_bg_top as i32) > 140,
        "Expected white title contrast on dark header to be preserved, title={} bg={}",
        header_title,
        header_bg_top
    );

    // Gray sidebar must stay medium-gray (not bleached to white)
    let sidebar_bg = rgba[(400 * w + 70) * 4];
    assert!(
        (100..=160).contains(&sidebar_bg),
        "Expected full-bleed gray sidebar to remain gray (100..=160), got {}",
        sidebar_bg
    );

    // Body white paper must still clean to bright white
    let body_paper = rgba[(400 * w + 400) * 4];
    assert!(
        body_paper > 235,
        "Expected white body paper to clean > 235, got {}",
        body_paper
    );
}

#[test]
fn colored_and_pastel_papers_retain_chroma_while_lifting_shadows() {
    let w = 320usize;
    let h = 400usize;

    // (name, paper RGB, expected dominant channel index, expected weakest channel index, min_retention)
    type PaperChromaCase<'a> = (&'a str, (u8, u8, u8), usize, usize, f32);
    let cases: [PaperChromaCase<'_>; 3] = [
        ("yellow legal pad", (252, 242, 155), 0, 2, 0.75),
        ("pastel pink form", (250, 215, 225), 0, 1, 0.70),
        ("pastel blue form", (212, 230, 250), 2, 0, 0.70),
    ];

    for (name, (pr, pg, pb), hi_ch, lo_ch, min_retention) in cases {
        let mut rgba = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                // Cast shadow on the left half (0.65x) and lit colored paper on the right half
                let shadow = if x < w / 2 { 0.65f32 } else { 1.0f32 };
                let is_text = y > 80 && y < 320 && y % 22 < 2 && x > 30 && x < 290;
                let (r, g, b) = if is_text {
                    (
                        (28.0 * shadow) as u8,
                        (28.0 * shadow) as u8,
                        (28.0 * shadow) as u8,
                    )
                } else {
                    (
                        (pr as f32 * shadow) as u8,
                        (pg as f32 * shadow) as u8,
                        (pb as f32 * shadow) as u8,
                    )
                };
                let off = (y * w + x) * 4;
                rgba[off] = r;
                rgba[off + 1] = g;
                rgba[off + 2] = b;
                rgba[off + 3] = 255;
            }
        }

        rgba = mattar_core::scanner::apply_tone_and_filter(
            rgba,
            w as u32,
            h as u32,
            true,
            1.0,
            mattar_core::scanner::ScanFilterKind::Original,
        )
        .expect("apply_tone_and_filter");

        let orig_rgb = [pr, pg, pb];
        let orig_spread = (orig_rgb[hi_ch] as i32 - orig_rgb[lo_ch] as i32) as f32;

        // Lit side must retain its paper chroma (not stripped to white)
        let lit_off = (40 * w + 250) * 4;
        let lit_rgb = [rgba[lit_off], rgba[lit_off + 1], rgba[lit_off + 2]];
        let lit_spread = (lit_rgb[hi_ch] as i32 - lit_rgb[lo_ch] as i32) as f32;
        assert!(
            lit_spread >= orig_spread * min_retention,
            "{name} lit paper chroma stripped: orig={orig_rgb:?} (spread={orig_spread}), got={lit_rgb:?} (spread={lit_spread})"
        );

        // Shadowed side must lift to match lit side luminance AND retain paper chroma
        let shad_off = (40 * w + 70) * 4;
        let shad_rgb = [rgba[shad_off], rgba[shad_off + 1], rgba[shad_off + 2]];
        let shad_spread = (shad_rgb[hi_ch] as i32 - shad_rgb[lo_ch] as i32) as f32;
        assert!(
            shad_spread >= orig_spread * min_retention,
            "{name} shadowed paper chroma stripped: orig={orig_rgb:?}, got={shad_rgb:?} (spread={shad_spread})"
        );
        let lit_luma = (lit_rgb[0] as i32 + lit_rgb[1] as i32 + lit_rgb[2] as i32) / 3;
        let shad_luma = (shad_rgb[0] as i32 + shad_rgb[1] as i32 + shad_rgb[2] as i32) / 3;
        assert!(
            (lit_luma - shad_luma).abs() < 22,
            "{name} cast shadow not lifted uniformly: lit={lit_rgb:?} shad={shad_rgb:?}"
        );
    }
}

#[test]
fn shadowed_red_stamp_lifts_out_of_cast_shadow_without_bleaching_lit_stamp() {
    let w = 400usize;
    let h = 400usize;
    let mut rgba = vec![0u8; w * h * 4];

    // Left half has a strong cast shadow (0.48x); right half is lit white paper (236).
    // Place identical red stamps (208, 42, 44) on both sides:
    // - Shadowed stamp at (100, 200) starts dark at ~(100, 20, 21)
    // - Lit stamp at (300, 200) starts at (208, 42, 44)
    for y in 0..h {
        for x in 0..w {
            let shadow = if x < w / 2 { 0.48f32 } else { 1.0f32 };
            let mut r = (236.0 * shadow) as u8;
            let mut g = (236.0 * shadow) as u8;
            let mut b = (236.0 * shadow) as u8;

            let d_left = ((x as f32 - 100.0).powi(2) + (y as f32 - 200.0).powi(2)).sqrt();
            let d_right = ((x as f32 - 300.0).powi(2) + (y as f32 - 200.0).powi(2)).sqrt();
            if d_left <= 24.0 || d_right <= 24.0 {
                r = (208.0 * shadow) as u8;
                g = (42.0 * shadow) as u8;
                b = (44.0 * shadow) as u8;
            }

            let off = (y * w + x) * 4;
            rgba[off] = r;
            rgba[off + 1] = g;
            rgba[off + 2] = b;
            rgba[off + 3] = 255;
        }
    }

    rgba = mattar_core::scanner::apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        1.0,
        mattar_core::scanner::ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter");

    // Adjacent shadowed paper must lift to bright white
    let shad_paper = rgba[(200 * w + 40) * 4];
    assert!(
        shad_paper > 215,
        "Expected shadowed paper adjacent to stamp to lift > 215, got {}",
        shad_paper
    );

    // Shadowed red stamp center must lift significantly out of the shadow (not stuck at ~[97, 22, 22])
    let s_off = (200 * w + 100) * 4;
    let (sr, sg, sb) = (
        rgba[s_off] as i32,
        rgba[s_off + 1] as i32,
        rgba[s_off + 2] as i32,
    );
    assert!(
        sr >= 165 && (sr - sg) >= 100 && (sr - sb) >= 100,
        "Expected shadowed red stamp to lift to vivid red, got ({}, {}, {})",
        sr,
        sg,
        sb
    );

    // Lit red stamp center must stay vivid red and not be bleached toward white paper
    let l_off = (200 * w + 300) * 4;
    let (lr, lg, lb) = (
        rgba[l_off] as i32,
        rgba[l_off + 1] as i32,
        rgba[l_off + 2] as i32,
    );
    assert!(
        lr >= 190 && lg <= 80 && lb <= 80,
        "Expected lit red stamp to stay vivid red without bleaching, got ({}, {}, {})",
        lr,
        lg,
        lb
    );
}

#[test]
fn smooth_and_diagonal_border_cast_shadows_are_still_lifted() {
    let w = 400usize;
    let h = 500usize;
    let mut rgba = vec![0u8; w * h * 4];

    // Smooth penumbra cast shadow along left 25% of page + diagonal shadow in top-right corner
    for y in 0..h {
        for x in 0..w {
            // Smooth left shadow transitioning over x in 60..140
            let left_t = ((x as f32 - 60.0) / 80.0).clamp(0.0, 1.0);
            let left_shadow = 0.55 + 0.45 * left_t;

            // Diagonal corner shadow in top-right (x + (h - y) high -> near top-right)
            let diag_d = ((w - 1 - x) + y) as f32;
            let diag_t = ((diag_d - 90.0) / 50.0).clamp(0.0, 1.0);
            let diag_shadow = 0.58 + 0.42 * diag_t;

            let v = (236.0 * left_shadow.min(diag_shadow)) as u8;
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    rgba = mattar_core::scanner::apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        1.0,
        mattar_core::scanner::ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter");

    let left_shadow_px = rgba[(250 * w + 25) * 4];
    let corner_shadow_px = rgba[(25 * w + 375) * 4];
    let lit_px = rgba[(350 * w + 300) * 4];

    assert!(
        left_shadow_px > 215,
        "Expected smooth left border cast shadow to lift > 215, got {}",
        left_shadow_px
    );
    assert!(
        corner_shadow_px > 215,
        "Expected diagonal top-right cast shadow to lift > 215, got {}",
        corner_shadow_px
    );
    assert!(
        lit_px > 235,
        "Expected lit paper to stay > 235, got {}",
        lit_px
    );
}

#[test]
fn interior_gaussian_cast_shadow_lifts_while_printed_interior_box_stays_dark() {
    let w = 600usize;
    let h = 800usize;
    let mut rgba = vec![0u8; w * h * 4];

    // Paper white (236) with an interior smooth Gaussian cast shadow centered at (300, 400)
    // that does not touch any page border (sigma_x = 70, sigma_y = 80, peak darkening ~48%).
    let cx = 300.0f32;
    let cy = 400.0f32;
    let inv_2sx2 = 1.0 / (2.0 * 70.0 * 70.0);
    let inv_2sy2 = 1.0 / (2.0 * 80.0 * 80.0);
    for y in 0..h {
        for x in 0..w {
            let dx = x as f32 - cx;
            let dy = y as f32 - cy;
            let gauss = (-(dx * dx * inv_2sx2 + dy * dy * inv_2sy2)).exp();
            let shadow = 1.0 - 0.48 * gauss;
            let v = (236.0 * shadow).round().clamp(0.0, 255.0) as u8;
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    let before_center = rgba[(400 * w + 300) * 4];
    assert!(
        before_center <= 130,
        "Expected interior Gaussian shadow center to start dark (<= 130), got {}",
        before_center
    );

    rgba = mattar_core::scanner::apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        1.0,
        mattar_core::scanner::ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter");

    let after_center = rgba[(400 * w + 300) * 4];
    let lit_corner = rgba[(40 * w + 40) * 4];
    assert!(
        after_center >= 220,
        "Expected smooth interior Gaussian cast shadow to lift cleanly (>= 220), got {} (started at {})",
        after_center,
        before_center
    );
    assert!(
        lit_corner >= 235,
        "Expected lit paper corner to remain bright (>= 235), got {}",
        lit_corner
    );
}

#[test]
fn smooth_gradient_grayscale_photo_preserves_tonal_order() {
    // 3B2 fixture: white paper (~235) with an interior smooth-gradient grayscale photo
    // (dark tones ~66, midtones ~104, lighter tones ~165) cleaned at default strength 0.85.
    let w = 800usize;
    let h = 1000usize;
    let mut rgba = vec![0u8; w * h * 4];

    let px0 = 200usize;
    let px1 = 600usize;
    let py0 = 260usize;
    let py1 = 620usize;

    for y in 0..h {
        for x in 0..w {
            let v = if x >= px0 && x < px1 && y >= py0 && y < py1 {
                let u = (x - px0) as f32 / (px1 - px0 - 1) as f32;
                let t = (y - py0) as f32 / (py1 - py0 - 1) as f32;
                // Smooth portrait-like tonal ramp from dark (~55-75) on left/top to midtones (~104-165)
                (55.0 + 95.0 * u + 25.0 * t).round().clamp(0.0, 255.0) as u8
            } else {
                235u8
            };
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    let mean_luma = |buf: &[u8], x0: usize, x1: usize, y0: usize, y1: usize| -> f32 {
        let mut sum = 0u64;
        let mut cnt = 0u64;
        for y in y0..y1 {
            for x in x0..x1 {
                sum += buf[(y * w + x) * 4] as u64;
                cnt += 1;
            }
        }
        sum as f32 / cnt.max(1) as f32
    };

    let dark_before = mean_luma(&rgba, 220, 280, 320, 420);
    let mid_before = mean_luma(&rgba, 360, 440, 380, 480);
    assert!(
        dark_before < mid_before - 25.0,
        "Sanity check: dark_before={dark_before} should be darker than mid_before={mid_before}"
    );

    rgba = mattar_core::scanner::apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        0.85,
        mattar_core::scanner::ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter");

    let dark_after = mean_luma(&rgba, 220, 280, 320, 420);
    let mid_after = mean_luma(&rgba, 360, 440, 380, 480);
    let paper_after = mean_luma(&rgba, 40, 120, 40, 120);

    assert!(
        dark_after < mid_after - 20.0,
        "Expected smooth grayscale photo to keep monotonic tonal order (dark < mid), got dark={dark_after:.1} mid={mid_after:.1}"
    );
    assert!(
        (dark_after - dark_before).abs() < 20.0,
        "Expected dark photo tones to shift by < 20 luma, before={dark_before:.1} after={dark_after:.1}"
    );
    assert!(
        (mid_after - mid_before).abs() < 20.0,
        "Expected midtone photo tones to shift by < 20 luma, before={mid_before:.1} after={mid_after:.1}"
    );
    assert!(
        paper_after > 235.0,
        "Expected surrounding paper to clean bright (> 235), got {paper_after:.1}"
    );
}

#[test]
fn sharp_dark_border_phone_shadow_lifts_to_lit_paper() {
    // 3A2 fixture: sharp border-connected phone shadow (0.35x illumination, 4px penumbra)
    // tested both with underlying dark printed text and on a blank margin at strength 0.85.
    let w = 1000usize;
    let h = 1200usize;

    for with_text in [true, false] {
        let mut rgba = vec![0u8; w * h * 4];
        let sx0 = 260usize;
        let sx1 = 740usize;
        let sy0 = 660usize;

        for y in 0..h {
            for x in 0..w {
                // Distance inside the rectangular phone shadow touching the bottom border.
                let dx_l = x as f32 - sx0 as f32;
                let dx_r = sx1 as f32 - x as f32;
                let dy_t = y as f32 - sy0 as f32;
                let signed_d = dx_l.min(dx_r).min(dy_t);
                // 4px linear penumbra transition from 0.35x inside to 1.0x outside.
                let t = ((-signed_d) / 4.0).clamp(0.0, 1.0);
                let illum = 0.35 + 0.65 * t;

                let is_text = with_text
                    && (120..1120).contains(&y)
                    && (y % 28) < 3
                    && (100..900).contains(&x)
                    && ((x / 16) % 7 != 6);
                let base = if is_text { 28.0f32 } else { 230.0f32 };
                let v = (base * illum).round().clamp(0.0, 255.0) as u8;

                let off = (y * w + x) * 4;
                rgba[off] = v;
                rgba[off + 1] = v;
                rgba[off + 2] = v;
                rgba[off + 3] = 255;
            }
        }

        let rgba_full = rgba.clone();
        rgba = mattar_core::scanner::apply_tone_and_filter(
            rgba,
            w as u32,
            h as u32,
            true,
            0.85,
            mattar_core::scanner::ScanFilterKind::Original,
        )
        .expect("apply_tone_and_filter");

        // Sample paper background inside the phone shadow (between text lines) vs lit paper.
        // At strength 0.85, an unprotected 0.35x shadow (luma 80.5, L* 34.2) blends 15% original
        // with 85% normalized white (L* 98.8), yielding a theoretical minimum gap of ~24 luma
        // (vs 163.2 luma when misclassified as a printed dark banner).
        let shadow_paper = rgba[(908 * w + 500) * 4] as f32;
        let lit_paper = rgba[(200 * w + 500) * 4] as f32;
        let gap = (lit_paper - shadow_paper).abs();
        assert!(
            gap <= 26.0,
            "with_text={with_text}: Expected sharp 0.35x border phone shadow to lift near theoretical 0.85 ceiling (<= 26 luma), got shadow={shadow_paper:.1} lit={lit_paper:.1} (gap={gap:.1})"
        );
        assert!(
            lit_paper > 235.0,
            "with_text={with_text}: Expected lit paper > 235, got {lit_paper:.1}"
        );

        if with_text {
            // Text stroke inside the lifted phone shadow must remain crisp and dark.
            let shadow_ink = rgba[(896 * w + 500) * 4];
            assert!(
                shadow_ink < 90,
                "Expected text inside lifted phone shadow to stay dark (< 90), got {shadow_ink}"
            );
        }

        // At full strength 1.0, the lifted shadow matches lit paper almost identically.
        let rgba_full = mattar_core::scanner::apply_tone_and_filter(
            rgba_full,
            w as u32,
            h as u32,
            true,
            1.0,
            mattar_core::scanner::ScanFilterKind::Original,
        )
        .expect("apply_tone_and_filter");
        let shadow_full = rgba_full[(908 * w + 500) * 4] as f32;
        let lit_full = rgba_full[(200 * w + 500) * 4] as f32;
        assert!(
            (lit_full - shadow_full).abs() <= 5.0,
            "with_text={with_text}: Expected full-strength lift within 5 luma, got shadow={shadow_full:.1} lit={lit_full:.1}"
        );
    }
}

#[test]
fn printed_table_with_dark_header_and_shaded_rows_preserves_density() {
    // 3B1 fixture: interior printed table with dark charcoal header row (luma 55) and alternating
    // shaded gray rows (luma 150) on white paper (235), cleaned at strength 0.85.
    let w = 800usize;
    let h = 1000usize;
    let mut rgba = vec![0u8; w * h * 4];

    let tx0 = 120usize;
    let tx1 = 680usize;
    let ty0 = 220usize;
    let ty1 = 620usize;

    for y in 0..h {
        for x in 0..w {
            let v = if x >= tx0 && x < tx1 && y >= ty0 && y < ty1 {
                let ry = y - ty0;
                if ry < 64 {
                    // Dark charcoal table header with inverted white text strokes
                    let in_title =
                        (22..42).contains(&ry) && (160..640).contains(&x) && (x % 20) < 5;
                    if in_title {
                        242u8
                    } else {
                        55u8
                    }
                } else if ((ry - 64) / 56) % 2 == 1 {
                    // Shaded alternating data row
                    150u8
                } else {
                    235u8
                }
            } else {
                235u8
            };
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    rgba = mattar_core::scanner::apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        0.85,
        mattar_core::scanner::ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter");

    let header_bg = rgba[((ty0 + 12) * w + 400) * 4] as f32;
    let shaded_row = rgba[((ty0 + 64 + 56 + 28) * w + 400) * 4] as f32;
    let lit_paper = rgba[(80 * w + 400) * 4] as f32;

    assert!(
        (header_bg - 55.0).abs() <= 15.0,
        "Expected printed table dark header to stay within 15 luma of 55, got {header_bg:.1}"
    );
    assert!(
        (shaded_row - 150.0).abs() <= 15.0,
        "Expected printed table shaded row to stay within 15 luma of 150, got {shaded_row:.1}"
    );
    assert!(
        lit_paper > 235.0,
        "Expected surrounding paper > 235, got {lit_paper:.1}"
    );
}

#[test]
fn interior_cast_shadow_with_penumbra_lifts_cleanly() {
    // 3A3 fixture: interior cast shadow not touching page borders with a 10px penumbra
    // (0.48x illumination) on white paper (235), cleaned at strength 0.85.
    let w = 800usize;
    let h = 1000usize;
    let mut rgba = vec![0u8; w * h * 4];

    let cx = 400.0f32;
    let cy = 500.0f32;
    let radius = 110.0f32;
    let penumbra = 10.0f32;

    for y in 0..h {
        for x in 0..w {
            let d = ((x as f32 - cx).powi(2) + (y as f32 - cy).powi(2)).sqrt();
            let t = ((d - (radius - penumbra * 0.5)) / penumbra).clamp(0.0, 1.0);
            let smooth = t * t * (3.0 - 2.0 * t);
            let illum = 0.48 + 0.52 * smooth;
            let v = (235.0 * illum).round().clamp(0.0, 255.0) as u8;
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    rgba = mattar_core::scanner::apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        0.85,
        mattar_core::scanner::ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter");

    let shadow_center = rgba[(500 * w + 400) * 4] as f32;
    let lit_paper = rgba[(80 * w + 80) * 4] as f32;
    let gap = (lit_paper - shadow_center).abs();
    assert!(
        gap <= 20.0,
        "Expected interior cast shadow with 10px penumbra to lift within 20 luma of lit paper, got center={shadow_center:.1} lit={lit_paper:.1} (gap={gap:.1})"
    );
}

#[test]
fn crisp_solid_dark_border_banner_without_text_remains_protected() {
    // A crisp solid dark printed corner/edge banner (0px step edge, no darker ink strokes)
    // should still be protected by Case B of is_printed_border_region.
    let w = 800usize;
    let h = 1000usize;
    let mut rgba = vec![0u8; w * h * 4];

    for y in 0..h {
        for x in 0..w {
            let v = if x < 280 && y < 180 { 58u8 } else { 235u8 };
            let off = (y * w + x) * 4;
            rgba[off] = v;
            rgba[off + 1] = v;
            rgba[off + 2] = v;
            rgba[off + 3] = 255;
        }
    }

    rgba = mattar_core::scanner::apply_tone_and_filter(
        rgba,
        w as u32,
        h as u32,
        true,
        0.85,
        mattar_core::scanner::ScanFilterKind::Original,
    )
    .expect("apply_tone_and_filter");

    let banner_v = rgba[(90 * w + 140) * 4] as f32;
    let paper_v = rgba[(500 * w + 500) * 4] as f32;
    assert!(
        (banner_v - 58.0).abs() <= 15.0,
        "Expected crisp solid dark border banner to preserve density (~58), got {banner_v:.1}"
    );
    assert!(
        paper_v > 235.0,
        "Expected lit paper > 235, got {paper_v:.1}"
    );
}
