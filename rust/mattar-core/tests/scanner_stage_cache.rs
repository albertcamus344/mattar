use mattar_core::scanner::{
    ScanFilterKind, ScannerOptions, ScannerQuad, apply_tone_and_filter, process_scan_page,
};

fn build_synthetic_document_rgba(w: u32, h: u32) -> Vec<u8> {
    let mut rgba = vec![0u8; (w * h * 4) as usize];
    for y in 0..h {
        for x in 0..w {
            let off = ((y * w + x) * 4) as usize;
            let in_paper = x >= w / 10 && x <= (w * 9) / 10 && y >= h / 12 && y <= (h * 11) / 12;
            let (mut r, mut g, mut b) = if in_paper {
                // Warm paper with a left-to-right shadow gradient
                let shade = ((x as f32 / w as f32) * 55.0) as u8;
                (
                    190u8.saturating_add(shade),
                    185u8.saturating_add(shade),
                    172u8.saturating_add(shade),
                )
            } else {
                (36u8, 40u8, 46u8)
            };

            // Add text lines and a colored stamp inside the paper
            if in_paper
                && y >= h / 4
                && y <= (h * 3) / 4
                && y % 18 < 3
                && x >= w / 6
                && x <= (w * 5) / 6
            {
                r = 28;
                g = 32;
                b = 38;
            }
            if in_paper && x >= w / 5 && x <= (w * 2) / 5 && y >= (h * 3) / 4 && y <= (h * 5) / 6 {
                r = 32;
                g = 132;
                b = 88;
            }

            rgba[off] = r;
            rgba[off + 1] = g;
            rgba[off + 2] = b;
            rgba[off + 3] = 255;
        }
    }
    rgba
}

#[test]
fn two_stage_tone_and_filter_matches_full_pipeline_byte_for_byte() {
    let w = 240u32;
    let h = 320u32;
    let raw = build_synthetic_document_rgba(w, h);
    let quad = ScannerQuad {
        tl_x: 0.09,
        tl_y: 0.08,
        tr_x: 0.91,
        tr_y: 0.10,
        br_x: 0.89,
        br_y: 0.92,
        bl_x: 0.11,
        bl_y: 0.90,
    };

    // Stage 1-4 only (geometry + finger removal, clean=false, filter=Original)
    let geom_opts = ScannerOptions {
        quad,
        rotation_deg: 90,
        filter: ScanFilterKind::Original,
        clean_page: false,
        clean_strength: 0.0,
        flatten_page: true,
        flatten_strength: 0.72,
        remove_fingers: true,
        max_output_long_edge: 320,
    };
    let geom_res = process_scan_page(&raw, w, h, &geom_opts, None, None)
        .expect("geometry stage should succeed");

    let filters = [
        ScanFilterKind::Original,
        ScanFilterKind::EnhancedColor,
        ScanFilterKind::BwDocument,
        ScanFilterKind::Grayscale,
        ScanFilterKind::Whiteboard,
        ScanFilterKind::WarmPaper,
    ];
    let clean_configs = [
        (false, 0.0f32),
        (true, 0.01f32),
        (true, 0.55f32),
        (true, 0.92f32),
    ];

    for filter in filters {
        for (clean_page, clean_strength) in clean_configs {
            let full_opts = ScannerOptions {
                filter,
                clean_page,
                clean_strength,
                ..geom_opts.clone()
            };
            let full_res = process_scan_page(&raw, w, h, &full_opts, None, None)
                .expect("full pipeline should succeed");

            let staged_rgba = apply_tone_and_filter(
                geom_res.rgba.clone(),
                geom_res.width,
                geom_res.height,
                clean_page,
                clean_strength,
                filter,
            )
            .expect("tone-and-filter stage should succeed");

            assert_eq!(full_res.width, geom_res.width);
            assert_eq!(full_res.height, geom_res.height);
            assert_eq!(
                staged_rgba, full_res.rgba,
                "two-stage output diverged from full pipeline for filter={filter:?}, clean_page={clean_page}, clean_strength={clean_strength}"
            );
        }
    }
}

#[test]
fn apply_tone_and_filter_rejects_invalid_dimensions() {
    let err_small = apply_tone_and_filter(
        vec![0u8; 8 * 8 * 4],
        8,
        8,
        true,
        0.7,
        ScanFilterKind::EnhancedColor,
    );
    assert!(err_small.is_err());

    let err_len = apply_tone_and_filter(
        vec![0u8; 100],
        32,
        32,
        true,
        0.7,
        ScanFilterKind::EnhancedColor,
    );
    assert!(err_len.is_err());
}
