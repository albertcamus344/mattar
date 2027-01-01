use mattar_core::scanner::{ScanFilterKind, ScannerOptions, ScannerQuad, process_scan_page};

fn default_finger_opts() -> ScannerOptions {
    ScannerOptions {
        quad: ScannerQuad::full_frame(),
        rotation_deg: 0,
        filter: ScanFilterKind::Original,
        clean_page: false,
        clean_strength: 0.0,
        flatten_page: false,
        flatten_strength: 0.0,
        remove_fingers: true,
        max_output_long_edge: 1024,
    }
}

#[test]
fn detects_and_removes_dark_skin_and_warm_lit_thumbs_without_ink_bleeding() {
    let w = 260usize;
    let h = 340usize;
    let mut rgba = vec![0u8; w * h * 4];

    // Warm tungsten-tinted paper (246, 236, 212) with dark text lines near the right border
    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            let mut r = 246u8;
            let mut g = 236u8;
            let mut b = 212u8;

            // Dark text line running close to the right thumb
            if (150..=153).contains(&y) && (120..=230).contains(&x) {
                r = 25;
                g = 25;
                b = 25;
            }

            // Deep/dark-skin thumb entering from left border (Fitzpatrick V–VI) with cylindrical shading
            let dx_l = (x as f32 - 8.0) / 34.0;
            let dy_l = (y as f32 - 170.0) / 38.0;
            if dx_l * dx_l + dy_l * dy_l <= 1.0 {
                let shade = 0.85 + 0.15 * (1.0 - dy_l * dy_l).max(0.0).sqrt();
                r = (96.0 * shade).round() as u8;
                g = (62.0 * shade).round() as u8;
                b = (46.0 * shade).round() as u8;
            }

            // Light/medium thumb entering from right border under warm lighting with cylindrical shading
            let dx_r = (x as f32 - 252.0) / 34.0;
            let dy_r = (y as f32 - 170.0) / 38.0;
            if dx_r * dx_r + dy_r * dy_r <= 1.0 {
                let shade = 0.85 + 0.15 * (1.0 - dy_r * dy_r).max(0.0).sqrt();
                r = (214.0 * shade).round() as u8;
                g = (152.0 * shade).round() as u8;
                b = (114.0 * shade).round() as u8;
            }

            rgba[off] = r;
            rgba[off + 1] = g;
            rgba[off + 2] = b;
            rgba[off + 3] = 255;
        }
    }

    let res = process_scan_page(
        &rgba,
        w as u32,
        h as u32,
        &default_finger_opts(),
        None,
        None,
    )
    .expect("process_scan_page");
    let ow = res.width as usize;

    assert!(
        res.finger_stats.fingers_detected,
        "Expected both border thumbs to be detected"
    );
    assert!(
        res.finger_stats.removed_area_pct > 1.5,
        "Expected removed area > 1.5%, got {}",
        res.finger_stats.removed_area_pct
    );

    // Left dark-skin thumb center at (14, 170) should be inpainted cleanly to warm paper
    let lo = (170 * ow + 14) * 4;
    let l_lum =
        (res.rgba[lo] as u32 * 77 + res.rgba[lo + 1] as u32 * 150 + res.rgba[lo + 2] as u32 * 29)
            >> 8;
    assert!(
        l_lum > 205,
        "Expected left dark-skin thumb to inpaint to paper, got lum={}",
        l_lum
    );

    // Right warm-lit thumb center at (246, 170) should be inpainted cleanly without dark ink streaks
    let ro = (170 * ow + 246) * 4;
    let r_lum =
        (res.rgba[ro] as u32 * 77 + res.rgba[ro + 1] as u32 * 150 + res.rgba[ro + 2] as u32 * 29)
            >> 8;
    assert!(
        r_lum > 205,
        "Expected right thumb to inpaint cleanly without ink bleed, got lum={}",
        r_lum
    );
}

#[test]
fn protects_interior_portrait_and_full_width_colored_header_banner() {
    let w = 260usize;
    let h = 340usize;
    let mut rgba = vec![0u8; w * h * 4];

    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            let (mut r, mut g, mut b) = (245u8, 244u8, 240u8);

            // Full-width peach/terracotta flyer header banner across top edge (should NOT be removed!)
            if y < 28 {
                r = 212;
                g = 148;
                b = 116;
            }

            // Interior passport/ID portrait face in center of page (should NOT be removed!)
            let dx = (x as f32 - 130.0) / 36.0;
            let dy = (y as f32 - 170.0) / 46.0;
            if dx * dx + dy * dy <= 1.0 {
                r = 204;
                g = 146;
                b = 114;
            }

            rgba[off] = r;
            rgba[off + 1] = g;
            rgba[off + 2] = b;
            rgba[off + 3] = 255;
        }
    }

    let res = process_scan_page(
        &rgba,
        w as u32,
        h as u32,
        &default_finger_opts(),
        None,
        None,
    )
    .expect("process_scan_page");
    let ow = res.width as usize;

    assert!(
        !res.finger_stats.fingers_detected,
        "Expected banner and interior portrait to be protected, got {:?}",
        res.finger_stats
    );

    // Verify interior portrait pixel is completely untouched
    let po = (170 * ow + 130) * 4;
    assert_eq!(res.rgba[po], 204);
    assert_eq!(res.rgba[po + 1], 146);
    assert_eq!(res.rgba[po + 2], 114);
}

#[test]
fn ignores_wooden_desk_sliver_and_warm_book_margin() {
    let w = 260usize;
    let h = 340usize;
    let mut rgba = vec![0u8; w * h * 4];

    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            // Warm cream book page with subtle edge shadow
            let mut r = 238u8;
            let mut g = 224u8;
            let mut b = 192u8;

            // Left 6px thin wooden desk sliver (from slightly loose crop) — MUST NOT trigger finger removal!
            if x < 6 {
                r = 165;
                g = 112;
                b = 76;
            }
            // Right warm shadow along book gutter — MUST NOT trigger finger removal!
            if x > w - 22 {
                r = 192;
                g = 176;
                b = 148;
            }

            rgba[off] = r;
            rgba[off + 1] = g;
            rgba[off + 2] = b;
            rgba[off + 3] = 255;
        }
    }

    let res = process_scan_page(
        &rgba,
        w as u32,
        h as u32,
        &default_finger_opts(),
        None,
        None,
    )
    .expect("process_scan_page");
    assert!(
        !res.finger_stats.fingers_detected,
        "Expected wooden desk sliver and warm book margin NOT to trigger finger removal, got {:?}",
        res.finger_stats
    );
}
