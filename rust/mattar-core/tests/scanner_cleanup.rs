use mattar_core::scanner::{ScanFilterKind, ScannerOptions, ScannerQuad, process_scan_page};

fn build_text_page(w: usize, h: usize, bow_amplitude_px: f32, left_spine_shadow: bool) -> Vec<u8> {
    let mut rgba = vec![245u8; w * h * 4];
    for y in 0..h {
        for x in 0..w {
            let off = (y * w + x) * 4;
            let mut paper = 246.0f32;
            if left_spine_shadow && x < w / 6 {
                let t = 1.0 - (x as f32 / (w as f32 / 6.0));
                paper -= t * t * 65.0;
            }
            let p = paper.round().clamp(40.0, 255.0) as u8;
            rgba[off] = p;
            rgba[off + 1] = p;
            rgba[off + 2] = p;
            rgba[off + 3] = 255;
        }
    }

    // Draw 10 horizontal text lines (either flat or bowed parabolically)
    let line_spacing = h / 8;
    for line_idx in 1..=7 {
        let base_y = (line_idx * line_spacing) as f32;
        for x in (w / 10)..(w * 9 / 10) {
            // Simulate word spacing
            if (x / 18) % 5 == 4 {
                continue;
            }
            let u = (x as f32 / w as f32) * 2.0 - 1.0; // -1..1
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

fn measure_line_bow_px(rgba: &[u8], w: usize, h: usize, target_y: usize) -> f32 {
    // Compare dark ink vertical centroid near left (x=w/5), center (x=w/2), and right (x=4w/5)
    let band = 22usize;
    let y0 = target_y.saturating_sub(band);
    let y1 = (target_y + band).min(h - 1);

    let centroid_at = |x_center: usize| -> f32 {
        let mut y_sum = 0.0f32;
        let mut w_sum = 0.0f32;
        for y in y0..=y1 {
            for x in x_center.saturating_sub(14)..=(x_center + 14).min(w - 1) {
                let lum = rgba[(y * w + x) * 4] as f32;
                if lum < 120.0 {
                    let wt = 120.0 - lum;
                    y_sum += y as f32 * wt;
                    w_sum += wt;
                }
            }
        }
        if w_sum > 0.0 {
            y_sum / w_sum
        } else {
            target_y as f32
        }
    };

    let y_left = centroid_at(w / 5);
    let y_center = centroid_at(w / 2);
    let y_right = centroid_at(w * 4 / 5);
    (y_center - 0.5 * (y_left + y_right)).abs()
}

#[test]
fn flat_page_automatically_bypasses_dewarping() {
    let w = 320usize;
    let h = 420usize;
    let rgba = build_text_page(w, h, 0.0, false);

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

    let res =
        process_scan_page(&rgba, w as u32, h as u32, &opts, None, None).expect("process_scan_page");
    assert!(
        !res.dewarp_stats.applied,
        "Expected flat page to bypass dewarp, got {:?}",
        res.dewarp_stats
    );
    assert!(
        res.dewarp_stats.curvature_score < 0.012,
        "Expected flat curvature < 1.2%, got {}",
        res.dewarp_stats.curvature_score
    );
}

#[test]
fn curved_book_page_is_detected_and_straightened() {
    let w = 320usize;
    let h = 420usize;
    // Strong 18px parabolic bow (~4.3% of page height) + left book-spine shadow
    let rgba = build_text_page(w, h, 18.0, true);
    let mid_y = 4 * (h / 8) + 12;
    let bow_before = measure_line_bow_px(&rgba, w, h, mid_y);

    let opts = ScannerOptions {
        quad: ScannerQuad::full_frame(),
        rotation_deg: 0,
        filter: ScanFilterKind::Original,
        clean_page: false,
        clean_strength: 0.0,
        flatten_page: true,
        flatten_strength: 1.0,
        remove_fingers: false,
        max_output_long_edge: 1024,
    };

    let res =
        process_scan_page(&rgba, w as u32, h as u32, &opts, None, None).expect("process_scan_page");
    assert!(
        res.dewarp_stats.applied,
        "Expected curved page to trigger dewarp, got {:?}",
        res.dewarp_stats
    );
    assert!(
        res.dewarp_stats.curvature_score >= 0.02,
        "Expected curvature_score >= 0.02, got {}",
        res.dewarp_stats.curvature_score
    );

    let ow = res.width as usize;
    let oh = res.height as usize;
    let bow_after = measure_line_bow_px(&res.rgba, ow, oh, mid_y);
    assert!(
        bow_after < bow_before * 0.40,
        "Expected baseline bow to drop by >60%: before={:.2}px, after={:.2}px",
        bow_before,
        bow_after
    );

    // Confirm left spine gutter brightened
    let before_gutter = rgba[(200 * w + 4) * 4];
    let after_gutter = res.rgba[(200 * ow + 4) * 4];
    assert!(
        after_gutter > before_gutter + 12,
        "Expected spine gutter lift: before={}, after={}",
        before_gutter,
        after_gutter
    );
}
