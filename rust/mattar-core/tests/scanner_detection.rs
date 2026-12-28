use mattar_core::scanner::{detect_page_quad, ScannerQuad};

fn point_in_quad(x: f32, y: f32, q: ScannerQuad) -> bool {
    let pts = q.points();
    for i in 0..4 {
        let (ax, ay) = pts[i];
        let (bx, by) = pts[(i + 1) % 4];
        let cross = (bx - ax) * (y - ay) - (by - ay) * (x - ax);
        if cross < 0.0 {
            return false;
        }
    }
    true
}

fn rotate_pt(x: f32, y: f32, cx: f32, cy: f32, deg: f32) -> (f32, f32) {
    let r = deg.to_radians();
    let c = r.cos();
    let s = r.sin();
    let dx = x - cx;
    let dy = y - cy;
    (cx + dx * c - dy * s, cy + dx * s + dy * c)
}

fn make_rotated_rect_quad(x0: f32, y0: f32, x1: f32, y1: f32, deg: f32) -> ScannerQuad {
    let cx = 0.5 * (x0 + x1);
    let cy = 0.5 * (y0 + y1);
    let (tl_x, tl_y) = rotate_pt(x0, y0, cx, cy, deg);
    let (tr_x, tr_y) = rotate_pt(x1, y0, cx, cy, deg);
    let (br_x, br_y) = rotate_pt(x1, y1, cx, cy, deg);
    let (bl_x, bl_y) = rotate_pt(x0, y1, cx, cy, deg);
    ScannerQuad {
        tl_x,
        tl_y,
        tr_x,
        tr_y,
        br_x,
        br_y,
        bl_x,
        bl_y,
    }
}

/// Renders a synthetic tilted open book on a dark wooden desk:
/// - Left facing page + Right target page separated by a dark curved spine valley.
/// - Subtle text lines on both pages.
fn render_tilted_open_book(
    w: usize,
    h: usize,
    tilt_deg: f32,
    spine_x_rel: f32, // spine position along the book's local x axis (e.g. 0.28)
) -> (Vec<u8>, ScannerQuad) {
    let mut img = vec![48u8; w * h];
    let cx = 0.5f32;
    let cy = 0.5f32;
    let r = (-tilt_deg).to_radians();
    let c = r.cos();
    let s = r.sin();

    // Book spans local x in [0.04, 0.94], y in [0.08, 0.92].
    // Target right page spans local x in [spine_x_rel, 0.94], y in [0.08, 0.92].
    let bx0 = 0.04f32;
    let bx1 = 0.94f32;
    let by0 = 0.08f32;
    let by1 = 0.92f32;

    for py in 0..h {
        let ny = py as f32 / (h - 1) as f32;
        for px in 0..w {
            let nx = px as f32 / (w - 1) as f32;
            // Inverse rotate into book-local coordinates
            let dx = nx - cx;
            let dy = ny - cy;
            let lx = cx + dx * c - dy * s;
            let ly = cy + dx * s + dy * c;

            if lx >= bx0 && lx <= bx1 && ly >= by0 && ly <= by1 {
                // Bright book paper (~228) with a smooth Gaussian shadow valley at `spine_x_rel`.
                let d_spine = (lx - spine_x_rel).abs();
                let spine_dip = 115.0 * (-((d_spine / 0.022).powi(2))).exp();
                let mut val = 228.0 - spine_dip;

                // Add faint horizontal printed text lines inside margins (away from borders/spine)
                if d_spine > 0.06 && lx < bx1 - 0.06 && ly > by0 + 0.08 && ly < by1 - 0.08 {
                    let line_phase = ((ly - by0) * 28.0) % 1.0;
                    if line_phase < 0.22 && ((lx * 40.0) as i32 % 5) != 0 {
                        val -= 55.0;
                    }
                }
                img[py * w + px] = val.clamp(20.0, 250.0) as u8;
            } else {
                // Slightly textured dark desk
                let grain = (((px * 7 + py * 13) % 11) as f32) - 5.0;
                img[py * w + px] = (52.0 + grain).clamp(20.0, 90.0) as u8;
            }
        }
    }

    // Ground truth quad for the right target page in image coordinates
    let (tl_x, tl_y) = rotate_pt(spine_x_rel, by0, cx, cy, tilt_deg);
    let (tr_x, tr_y) = rotate_pt(bx1, by0, cx, cy, tilt_deg);
    let (br_x, br_y) = rotate_pt(bx1, by1, cx, cy, tilt_deg);
    let (bl_x, bl_y) = rotate_pt(spine_x_rel, by1, cx, cy, tilt_deg);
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
    (img, gt)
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
fn detects_rotated_loose_document_sheet() {
    let w = 160;
    let h = 200;
    let gt = make_rotated_rect_quad(0.16, 0.14, 0.84, 0.86, 10.0);
    let mut img = vec![42u8; w * h];
    for y in 0..h {
        let ny = y as f32 / (h - 1) as f32;
        for x in 0..w {
            let nx = x as f32 / (w - 1) as f32;
            if point_in_quad(nx, ny, gt) {
                img[y * w + x] = 232;
            }
        }
    }

    let res = detect_page_quad(&img, w as u32, h as u32, None, 0.0);
    assert!(res.detected, "Expected loose sheet to be detected: {res:?}");
    assert!(
        !res.spine_detected,
        "Loose flat sheet should not trigger spine detection"
    );
    let err = mean_corner_err(res.quad, gt);
    assert!(
        err < 0.045,
        "Expected tight corner accuracy on rotated sheet, got err={err:.4}, quad={:?}",
        res.quad
    );
}

#[test]
fn detects_tilted_open_book_page_along_angled_spine() {
    let w = 160;
    let h = 200;
    let (img, gt_right_page) = render_tilted_open_book(w, h, 14.0, 0.28);

    let res = detect_page_quad(&img, w as u32, h as u32, None, 0.0);
    assert!(
        res.detected,
        "Expected tilted book page to be detected: {res:?}"
    );
    assert!(
        res.spine_detected,
        "Expected angled book spine to be detected: {res:?}"
    );
    assert!(res.is_book_page, "Expected is_book_page=true");

    let err = mean_corner_err(res.quad, gt_right_page);
    assert!(
        err < 0.055,
        "Expected book page quad to lock onto angled spine & outer edges, got err={err:.4}\npred={:?}\ngt  ={:?}",
        res.quad,
        gt_right_page
    );
}

#[test]
fn clips_spine_crossing_ml_quad_on_tilted_book() {
    let w = 160;
    let h = 200;
    let (img, gt_right_page) = render_tilted_open_book(w, h, -12.0, 0.30);

    // Simulate DocAligner accidentally predicting a full-spread quad that crosses the spine
    let bad_ml_quad = make_rotated_rect_quad(0.05, 0.08, 0.94, 0.92, -12.0);
    let res = detect_page_quad(&img, w as u32, h as u32, Some(bad_ml_quad), 0.72);

    assert!(res.detected, "Expected detection to succeed: {res:?}");
    assert!(
        res.spine_detected,
        "Expected angled spine detection: {res:?}"
    );
    // Left edge of winning quad should stay near the spine (~0.30), NOT at 0.05!
    let left_mid_x = 0.5 * (res.quad.tl_x + res.quad.bl_x);
    assert!(
        left_mid_x > 0.22,
        "Fusion solver should clip/reject spine-crossing ML quad; got left_mid_x={left_mid_x:.3}, quad={:?}",
        res.quad
    );
    let err = mean_corner_err(res.quad, gt_right_page);
    assert!(
        err < 0.055,
        "Expected accurate clipped quad, got err={err:.4}"
    );
}

#[test]
fn rejects_blank_uniform_desk() {
    let w = 160;
    let h = 200;
    let mut img = vec![120u8; w * h];
    for (i, px) in img.iter_mut().enumerate() {
        *px = (118 + (i % 5)) as u8;
    }
    let res = detect_page_quad(&img, w as u32, h as u32, None, 0.0);
    assert!(
        !res.detected,
        "Blank desk should not trigger page detection: {res:?}"
    );
}

#[test]
fn detects_closeup_book_page_near_frame_borders() {
    let w = 160;
    let h = 200;
    let mut img = vec![228u8; w * h];
    // Close-up right book page filling ~82% of frame:
    // Left angled spine at x0=0.16 (tilted +6 deg), top/bottom/right borders near frame edge (0.04, 0.96, 0.97).
    let tan_t = (6.0f32).to_radians().tan();
    for y in 0..h {
        let ny = y as f32 / (h - 1) as f32;
        let spine_x = 0.16 + (ny - 0.5) * tan_t * (h as f32 / w as f32);
        for x in 0..w {
            let nx = x as f32 / (w - 1) as f32;
            if ny < 0.04 || ny > 0.96 || nx > 0.97 {
                img[y * w + x] = 45;
            } else {
                let d_spine = (nx - spine_x).abs();
                let dip = 110.0 * (-((d_spine / 0.020).powi(2))).exp();
                img[y * w + x] = (228.0 - dip).clamp(30.0, 245.0) as u8;
            }
        }
    }
    let res = detect_page_quad(&img, w as u32, h as u32, None, 0.0);
    assert!(
        res.detected,
        "Expected close-up book page to be detected: {res:?}"
    );
    assert!(
        res.spine_detected,
        "Expected spine detected on close-up book page: {res:?}"
    );
    let left_mid_x = 0.5 * (res.quad.tl_x + res.quad.bl_x);
    assert!(
        (left_mid_x - 0.16).abs() < 0.05,
        "Expected left edge snapped to spine (~0.16), got {left_mid_x:.3}, quad={:?}",
        res.quad
    );
}

#[test]
fn detects_double_page_book_spread_as_two_separate_quads() {
    let w = 160;
    let h = 200;
    let mut img = vec![52u8; w * h];
    // Centered open book spread: [0.06..0.94, 0.16..0.84], spine at x0 = 0.50 (slight 2 deg tilt)
    let tan_t = (2.0f32).to_radians().tan();
    for y in 0..h {
        let ny = y as f32 / (h - 1) as f32;
        let spine_x = 0.50 + (ny - 0.5) * tan_t * (h as f32 / w as f32);
        for x in 0..w {
            let nx = x as f32 / (w - 1) as f32;
            if (0.06..=0.94).contains(&nx) && (0.16..=0.84).contains(&ny) {
                let d_spine = (nx - spine_x).abs();
                let dip = 115.0 * (-((d_spine / 0.022).powi(2))).exp();
                // Add faint printed text lines on both left and right pages
                let text_dip = if (y % 9 == 0)
                    && d_spine > 0.05
                    && nx > 0.11
                    && nx < 0.89
                    && ny > 0.22
                    && ny < 0.78
                {
                    38.0
                } else {
                    0.0
                };
                img[y * w + x] = (230.0 - dip - text_dip).clamp(25.0, 245.0) as u8;
            }
        }
    }

    let res = detect_page_quad(&img, w as u32, h as u32, None, 0.0);
    assert!(
        res.detected,
        "Expected double-page spread to be detected: {res:?}"
    );
    assert!(
        res.spine_detected,
        "Expected center spine detected: {res:?}"
    );
    assert!(
        res.is_double_page,
        "Expected is_double_page=true for centered open book: {res:?}"
    );
    let right_q = res
        .secondary_quad
        .expect("Expected secondary_quad for right page");

    let left_cx = 0.25 * (res.quad.tl_x + res.quad.tr_x + res.quad.br_x + res.quad.bl_x);
    let right_cx = 0.25 * (right_q.tl_x + right_q.tr_x + right_q.br_x + right_q.bl_x);
    assert!(
        left_cx < 0.40 && left_cx > 0.18,
        "Left page centroid should be ~0.28, got {left_cx:.3}"
    );
    assert!(
        right_cx > 0.60 && right_cx < 0.82,
        "Right page centroid should be ~0.72, got {right_cx:.3}"
    );
    assert!(
        res.quad.area() >= 0.20,
        "Left page area too small: {}",
        res.quad.area()
    );
    assert!(
        right_q.area() >= 0.20,
        "Right page area too small: {}",
        right_q.area()
    );
}

#[test]
fn detects_landscape_two_page_book_in_portrait_3x4_frame() {
    // Mirrors real phone portrait 3:4 framing (e.g., open book spanning y=[0.20..0.64],
    // wooden desk above and below, subtle center crease at x=0.49).
    let w = 150;
    let h = 200;
    let mut img = vec![84u8; w * h]; // warm wooden table background
    for y in 0..h {
        let ny = y as f32 / (h - 1) as f32;
        for x in 0..w {
            let nx = x as f32 / (w - 1) as f32;
            if (0.03..=0.97).contains(&nx) && (0.20..=0.64).contains(&ny) {
                let d_spine = (nx - 0.49).abs();
                // Realistic moderate spine shadow (~24 luma dip)
                let dip = 28.0 * (-((d_spine / 0.018).powi(2))).exp();
                let text = if (y % 7 == 0)
                    && d_spine > 0.04
                    && nx > 0.08
                    && nx < 0.92
                    && ny > 0.24
                    && ny < 0.60
                {
                    24.0
                } else {
                    0.0
                };
                img[y * w + x] = (224.0 - dip - text).clamp(40.0, 245.0) as u8;
            }
        }
    }

    // DocAligner predicts the outer boundary of the entire open book
    let outer_ml = ScannerQuad {
        tl_x: 0.03,
        tl_y: 0.20,
        tr_x: 0.97,
        tr_y: 0.20,
        br_x: 0.97,
        br_y: 0.64,
        bl_x: 0.03,
        bl_y: 0.64,
    };

    let res = detect_page_quad(&img, w as u32, h as u32, Some(outer_ml), 0.78);
    assert!(
        res.detected,
        "Expected portrait-framed 2-page book to be detected: {res:?}"
    );
    assert!(
        res.spine_detected,
        "Expected book spine detected inside book vertical span: {res:?}"
    );
    assert!(
        res.is_double_page,
        "Expected is_double_page=true for portrait-framed open book: {res:?}"
    );
    let right_q = res
        .secondary_quad
        .expect("Expected secondary_quad for right page");
    assert!(
        res.quad.tr_x < 0.55 && res.quad.tr_x > 0.43,
        "Left page right edge should sit on spine ~0.49, got {}",
        res.quad.tr_x
    );
    assert!(
        right_q.tl_x < 0.55 && right_q.tl_x > 0.43,
        "Right page left edge should sit on spine ~0.49, got {}",
        right_q.tl_x
    );
}

#[test]
fn subtle_flat_paperback_with_dense_text_splits_into_two_pages() {
    // 3:4 portrait camera frame (180x240) looking down at an open 2-page paperback (W/H ~ 1.8)
    // with flat indoor lighting (subtle 12-luma 2px crease) and dense printed text next to the spine.
    let w = 180usize;
    let h = 240usize;
    let mut luma = vec![55u8; w * h]; // wooden desk

    let bx0 = 4usize;
    let bx1 = 176usize;
    let by0 = 44usize;
    let by1 = 140usize;
    let spine_x = 90usize;

    for y in by0..by1 {
        for x in bx0..bx1 {
            let dx = (x as isize - spine_x as isize).abs();
            let mut val: i32 = 195;
            // Subtle 2-px crease (only 12 luma dip, easily wiped out by 128x128 + blur)
            if dx == 0 {
                val = 181;
            } else if dx == 1 {
                val = 187;
            } else if (y % 6 == 0 || y % 6 == 1) && (4..=76).contains(&dx) {
                // Dense printed text lines right next to the spine
                if (x + y * 3) % 5 != 0 {
                    val = 60;
                }
            }
            luma[y * w + x] = val.clamp(0, 255) as u8;
        }
    }

    let ml_outer = ScannerQuad {
        tl_x: bx0 as f32 / w as f32,
        tl_y: by0 as f32 / h as f32,
        tr_x: bx1 as f32 / w as f32,
        tr_y: by0 as f32 / h as f32,
        br_x: bx1 as f32 / w as f32,
        br_y: by1 as f32 / h as f32,
        bl_x: bx0 as f32 / w as f32,
        bl_y: by1 as f32 / h as f32,
    };

    let res = detect_page_quad(&luma, w as u32, h as u32, Some(ml_outer), 0.88);
    assert!(res.detected, "Expected detection on flat paperback spread");
    assert!(
        res.is_double_page,
        "Expected 2-page split on subtle flat paperback spread, got is_double_page=false"
    );
    let right_q = res
        .secondary_quad
        .expect("Expected secondary_quad for right page");
    assert!(
        res.quad.tr_x > 0.44 && res.quad.tr_x < 0.56,
        "Left page right edge ~0.50, got {}",
        res.quad.tr_x
    );
    assert!(
        right_q.tl_x > 0.44 && right_q.tl_x < 0.56,
        "Right page left edge ~0.50, got {}",
        right_q.tl_x
    );
}

#[test]
fn sideways_stacked_open_book_splits_horizontally() {
    // Portrait frame (180x240) with sideways open book (W/H ~ 0.48) and horizontal binding crease at y=120
    let w = 180usize;
    let h = 240usize;
    let mut luma = vec![48u8; w * h];

    let bx0 = 36usize;
    let bx1 = 144usize;
    let by0 = 10usize;
    let by1 = 230usize;
    let spine_y = 120usize;

    for y in by0..by1 {
        for x in bx0..bx1 {
            let dy = (y as isize - spine_y as isize).abs();
            let val: i32 = match dy {
                0 => 135,
                1 => 158,
                2 => 176,
                _ => 210,
            };
            luma[y * w + x] = val as u8;
        }
    }

    let ml_outer = ScannerQuad {
        tl_x: bx0 as f32 / w as f32,
        tl_y: by0 as f32 / h as f32,
        tr_x: bx1 as f32 / w as f32,
        tr_y: by0 as f32 / h as f32,
        br_x: bx1 as f32 / w as f32,
        br_y: by1 as f32 / h as f32,
        bl_x: bx0 as f32 / w as f32,
        bl_y: by1 as f32 / h as f32,
    };

    let res = detect_page_quad(&luma, w as u32, h as u32, Some(ml_outer), 0.85);
    assert!(res.detected, "Expected detection on sideways book spread");
    assert!(
        res.is_double_page,
        "Expected horizontal 2-page split on sideways open book"
    );
    let bot_q = res
        .secondary_quad
        .expect("Expected secondary_quad for bottom page");
    assert!(
        res.quad.br_y > 0.44 && res.quad.br_y < 0.56,
        "Top page bottom edge ~0.50, got {}",
        res.quad.br_y
    );
    assert!(
        bot_q.tl_y > 0.44 && bot_q.tl_y < 0.56,
        "Bottom page top edge ~0.50, got {}",
        bot_q.tl_y
    );
}

fn render_landscape_sheet_with_text(
    w: usize,
    h: usize,
    paper_luma: f32,
    desk_luma: f32,
    tilt_deg: f32,
    two_column: bool,
) -> (Vec<u8>, ScannerQuad) {
    let gt = make_rotated_rect_quad(0.10, 0.12, 0.90, 0.88, tilt_deg);
    let mut img = vec![desk_luma as u8; w * h];
    let cx = 0.5f32;
    let cy = 0.5f32;
    let r = (-tilt_deg).to_radians();
    let c = r.cos();
    let s = r.sin();

    for py in 0..h {
        let ny = py as f32 / (h - 1) as f32;
        for px in 0..w {
            let nx = px as f32 / (w - 1) as f32;
            let dx = nx - cx;
            let dy = ny - cy;
            let lx = cx + dx * c - dy * s;
            let ly = cy + dx * s + dy * c;
            // Deterministic mild sensor noise (-4..+4)
            let noise = (((px.wrapping_mul(37) ^ py.wrapping_mul(73)) % 9) as f32) - 4.0;

            if (0.10..=0.90).contains(&lx) && (0.12..=0.88).contains(&ly) {
                let mut val = paper_luma + noise;
                // Printed text lines across the sheet (intermittent rows)
                if lx > 0.15 && lx < 0.85 && ly > 0.18 && ly < 0.82 {
                    let row_phase = ((ly - 0.18) * 18.0) % 1.0;
                    let in_col = if two_column {
                        lx < 0.48 || lx > 0.52
                    } else {
                        true
                    };
                    if row_phase < 0.24 && in_col {
                        // Intermittent dark character strokes
                        let glyph = ((lx * 140.0) as i32 + (ly * 29.0) as i32) % 4;
                        if glyph != 0 {
                            val -= 120.0;
                        }
                    }
                }
                img[py * w + px] = val.clamp(10.0, 250.0) as u8;
            } else {
                img[py * w + px] = (desk_luma + noise * 0.7).clamp(10.0, 250.0) as u8;
            }
        }
    }
    (img, gt)
}

#[test]
fn rotated_high_contrast_single_landscape_sheet_does_not_split() {
    let w = 640usize;
    let h = 480usize;
    let (img, gt) = render_landscape_sheet_with_text(w, h, 234.0, 42.0, 5.0, false);

    let res = detect_page_quad(&img, w as u32, h as u32, None, 0.0);
    assert!(
        res.detected,
        "Expected high-contrast landscape sheet to be detected: {res:?}"
    );
    assert!(
        !res.is_double_page,
        "Single high-contrast landscape sheet must not falsely split into double page: {res:?}"
    );
    assert!(
        res.secondary_quad.is_none(),
        "Single landscape sheet must not return secondary_quad: {res:?}"
    );
    let err = mean_corner_err(res.quad, gt);
    assert!(
        err < 0.055,
        "Expected accurate single-sheet quad on rotated high-contrast landscape sheet, got err={err:.4}, quad={:?}",
        res.quad
    );
}

#[test]
fn low_contrast_single_landscape_sheet_with_text_does_not_split() {
    let w = 640usize;
    let h = 480usize;
    let (img, gt) = render_landscape_sheet_with_text(w, h, 232.0, 200.0, -4.0, false);

    let res = detect_page_quad(&img, w as u32, h as u32, Some(gt), 0.72);
    assert!(
        !res.is_double_page,
        "Low-contrast single landscape sheet (232 on 200) must not falsely split: {res:?}"
    );
    assert!(res.secondary_quad.is_none());
    let err = mean_corner_err(res.quad, gt);
    assert!(
        err < 0.06,
        "Expected tight corner error on low-contrast landscape sheet, got err={err:.4}, quad={:?}",
        res.quad
    );
}

#[test]
fn single_landscape_two_column_sheet_with_intermittent_marks_does_not_split() {
    let w = 640usize;
    let h = 480usize;
    let (mut img, _gt) = render_landscape_sheet_with_text(w, h, 232.0, 48.0, 0.0, true);
    // Add intermittent dark ticks along the center column boundary only on text rows
    for y in 0..h {
        let ny = y as f32 / (h - 1) as f32;
        if ny > 0.18 && ny < 0.82 && ((ny - 0.18) * 18.0) % 1.0 < 0.24 {
            for dx in -1isize..=1 {
                let x = (w as isize / 2 + dx) as usize;
                img[y * w + x] = 95;
            }
        }
    }

    let res = detect_page_quad(&img, w as u32, h as u32, None, 0.0);
    assert!(
        res.detected,
        "Expected two-column landscape sheet to be detected: {res:?}"
    );
    assert!(
        !res.is_double_page,
        "Single two-column sheet with intermittent text-row marks must not split: {res:?}"
    );
    assert!(res.secondary_quad.is_none());
}

fn render_low_contrast_printed_sheet(
    w: usize,
    h: usize,
    page_luma: f32,
    desk_luma: f32,
    ink_luma: f32,
    soft_shadow: bool,
) -> (Vec<u8>, ScannerQuad) {
    let gt = ScannerQuad {
        tl_x: 0.14,
        tl_y: 0.12,
        tr_x: 0.86,
        tr_y: 0.12,
        br_x: 0.86,
        br_y: 0.88,
        bl_x: 0.14,
        bl_y: 0.88,
    };
    let mut img = vec![0u8; w * h];
    for y in 0..h {
        let ny = y as f32 / (h - 1) as f32;
        for x in 0..w {
            let nx = x as f32 / (w - 1) as f32;
            let shadow = if soft_shadow {
                // Smooth diagonal illumination drop across the scene
                22.0 * ((nx * 0.65 + ny * 0.55 - 0.35).clamp(0.0, 1.0))
            } else {
                0.0
            };
            let in_page = nx >= gt.tl_x && nx <= gt.tr_x && ny >= gt.tl_y && ny <= gt.bl_y;
            let mut val = if in_page {
                page_luma - shadow
            } else {
                desk_luma - shadow
            };
            if in_page && (0.21..=0.79).contains(&nx) && (0.20..=0.80).contains(&ny) {
                // Dense printed text lines with staggered word spaces inside the sheet
                let row_idx = ((ny - 0.20) * 28.0) as i32;
                let line_phase = ((ny - 0.20) * 28.0) % 1.0;
                if line_phase < 0.26 && (((nx * 44.0) as i32 + row_idx * 3) % 6) != 0 {
                    val = ink_luma;
                }
            }
            img[y * w + x] = val.clamp(0.0, 255.0) as u8;
        }
    }
    (img, gt)
}

#[test]
fn detects_low_contrast_232_200_text_without_text_hijack() {
    let (img, gt) = render_low_contrast_printed_sheet(180, 240, 232.0, 200.0, 28.0, false);
    let res = detect_page_quad(&img, 180, 240, None, 0.0);
    assert!(
        res.detected,
        "Expected low_contrast_232_200_text to be detected: {res:?}"
    );
    let err = mean_corner_err(res.quad, gt);
    assert!(
        err < 0.02,
        "low_contrast_232_200_text should lock onto outer page (<2% error), got err={:.2}%, res={:?}",
        err * 100.0,
        res
    );
}

#[test]
fn detects_low_contrast_232_180_text_without_text_hijack() {
    let (img, gt) = render_low_contrast_printed_sheet(180, 240, 232.0, 180.0, 28.0, false);
    let res = detect_page_quad(&img, 180, 240, None, 0.0);
    assert!(
        res.detected,
        "Expected low_contrast_232_180_text to be detected: {res:?}"
    );
    let err = mean_corner_err(res.quad, gt);
    assert!(
        err < 0.02,
        "low_contrast_232_180_text should lock onto outer page (<2% error), got err={:.2}%, quad={:?}",
        err * 100.0,
        res.quad
    );
}

#[test]
fn detects_soft_shadow_light_desk_without_text_hijack() {
    let (img, gt) = render_low_contrast_printed_sheet(180, 240, 232.0, 196.0, 28.0, true);
    let res = detect_page_quad(&img, 180, 240, None, 0.0);
    assert!(
        res.detected,
        "Expected soft_shadow_light_desk to be detected: {res:?}"
    );
    let err = mean_corner_err(res.quad, gt);
    assert!(
        err < 0.02,
        "soft_shadow_light_desk should lock onto outer page (<2% error), got err={:.2}%, quad={:?}",
        err * 100.0,
        res.quad
    );
}

#[test]
fn detects_dark_document_on_light_desk() {
    let (img, gt) = render_low_contrast_printed_sheet(180, 240, 52.0, 212.0, 220.0, false);
    let res = detect_page_quad(&img, 180, 240, None, 0.0);
    assert!(
        res.detected,
        "Expected dark document on light desk to be detected: {res:?}"
    );
    let err = mean_corner_err(res.quad, gt);
    assert!(
        err < 0.025,
        "Dark document on light desk should lock onto outer perimeter, got err={:.2}%, quad={:?}",
        err * 100.0,
        res.quad
    );
}

#[allow(clippy::too_many_arguments)]
fn render_tall_printed_document(
    w: usize,
    h: usize,
    x0: usize,
    x1: usize,
    y0: usize,
    y1: usize,
    line_spacing: usize,
    line_thickness: usize,
) -> (Vec<u8>, ScannerQuad) {
    let mut luma = vec![48u8; w * h];
    let pad_x = ((x1 - x0) as f32 * 0.08).round() as usize;
    let pad_y = ((y1 - y0) as f32 * 0.06).round() as usize;

    for y in y0..y1 {
        for x in x0..x1 {
            let mut val = 232u8;
            if x >= x0 + pad_x && x < x1 - pad_x && y >= y0 + pad_y && y < y1 - pad_y {
                let rel_y = y - (y0 + pad_y);
                if rel_y % line_spacing < line_thickness {
                    // Simulate word-level printed text strokes with inter-word spaces.
                    let rel_x = x - (x0 + pad_x);
                    if (rel_x / 5) % 4 != 3 {
                        val = 58;
                    }
                }
            }
            luma[y * w + x] = val;
        }
    }

    let gt = ScannerQuad {
        tl_x: x0 as f32 / (w - 1) as f32,
        tl_y: y0 as f32 / (h - 1) as f32,
        tr_x: (x1 - 1) as f32 / (w - 1) as f32,
        tr_y: y0 as f32 / (h - 1) as f32,
        br_x: (x1 - 1) as f32 / (w - 1) as f32,
        br_y: (y1 - 1) as f32 / (h - 1) as f32,
        bl_x: x0 as f32 / (w - 1) as f32,
        bl_y: (y1 - 1) as f32 / (h - 1) as f32,
    };
    (luma, gt)
}

#[test]
fn printed_us_legal_sheet_does_not_false_split_horizontally() {
    // 320x400 frame with US Legal page (W/H = 216/356 = 0.607) filled with horizontal printed text rows.
    let w = 320usize;
    let h = 400usize;
    let x0 = 52usize;
    let x1 = 268usize; // width = 216
    let y0 = 22usize;
    let y1 = 378usize; // height = 356 -> aspect 0.607
    let (luma, gt) = render_tall_printed_document(w, h, x0, x1, y0, y1, 14, 3);

    let res = detect_page_quad(&luma, w as u32, h as u32, None, 0.0);
    assert!(res.detected, "Expected US Legal sheet to be detected");
    assert!(
        !res.is_double_page,
        "Printed US Legal sheet (W/H=0.607) must NOT trigger horizontal double-page split: {res:?}"
    );
    assert!(res.secondary_quad.is_none());
    let err = mean_corner_err(res.quad, gt);
    assert!(
        err < 0.015,
        "Expected <1.5% corner error on US Legal sheet, got {:.2}%, quad={:?}",
        err * 100.0,
        res.quad
    );
}

#[test]
fn narrow_printed_receipt_does_not_false_split_horizontally() {
    // 320x400 frame with narrow receipt (W/H = 96/358 = 0.268) with horizontal text and divider lines.
    let w = 320usize;
    let h = 400usize;
    let x0 = 112usize;
    let x1 = 208usize; // width = 96
    let y0 = 21usize;
    let y1 = 379usize; // height = 358 -> aspect 0.268
    let (mut luma, gt) = render_tall_printed_document(w, h, x0, x1, y0, y1, 12, 3);
    // Add a dark dashed receipt divider right across the middle
    for y in 199..=201 {
        for x in (x0 + 4)..(x1 - 4) {
            if (x / 3) % 2 == 0 {
                luma[y * w + x] = 65;
            }
        }
    }

    let res = detect_page_quad(&luma, w as u32, h as u32, None, 0.0);
    assert!(res.detected, "Expected narrow receipt to be detected");
    assert!(
        !res.is_double_page,
        "Narrow receipt (W/H=0.268) must NOT trigger horizontal double-page split: {res:?}"
    );
    assert!(res.secondary_quad.is_none());
    let err = mean_corner_err(res.quad, gt);
    assert!(
        err < 0.015,
        "Expected <1.5% corner error on narrow receipt, got {:.2}%, quad={:?}",
        err * 100.0,
        res.quad
    );
}

#[test]
fn sideways_open_book_with_text_rows_splits_horizontally() {
    // Portrait frame (180x240) with sideways open book (W/H = 108/220 = 0.49),
    // horizontal dark binding gutter at y=120, and printed text rows on both stacked pages.
    let w = 180usize;
    let h = 240usize;
    let mut luma = vec![48u8; w * h];

    let bx0 = 36usize;
    let bx1 = 144usize;
    let by0 = 10usize;
    let by1 = 230usize;
    let spine_y = 120usize;

    for y in by0..by1 {
        for x in bx0..bx1 {
            let dy = (y as isize - spine_y as isize).abs();
            let mut val: i32 = match dy {
                0 => 118,
                1 => 142,
                2 => 165,
                3 => 186,
                _ => 218,
            };
            // Add printed text rows on both top and bottom pages away from the spine gutter.
            if dy > 10
                && x > bx0 + 10
                && x < bx1 - 10
                && y > by0 + 10
                && y < by1 - 10
                && (y % 11) < 2
                && ((x / 4) % 4) != 3
            {
                val -= 75;
            }
            luma[y * w + x] = val.clamp(20, 250) as u8;
        }
    }

    let ml_outer = ScannerQuad {
        tl_x: bx0 as f32 / w as f32,
        tl_y: by0 as f32 / h as f32,
        tr_x: bx1 as f32 / w as f32,
        tr_y: by0 as f32 / h as f32,
        br_x: bx1 as f32 / w as f32,
        br_y: by1 as f32 / h as f32,
        bl_x: bx0 as f32 / w as f32,
        bl_y: by1 as f32 / h as f32,
    };

    let res = detect_page_quad(&luma, w as u32, h as u32, Some(ml_outer), 0.85);
    assert!(
        res.detected,
        "Expected detection on sideways open book with text"
    );
    assert!(
        res.is_double_page,
        "Expected horizontal 2-page split on sideways open book with text: {res:?}"
    );
    let bot_q = res
        .secondary_quad
        .expect("Expected secondary_quad for bottom page");
    assert!(
        res.quad.br_y > 0.44 && res.quad.br_y < 0.56,
        "Top page bottom edge ~0.50, got {}",
        res.quad.br_y
    );
    assert!(
        bot_q.tl_y > 0.44 && bot_q.tl_y < 0.56,
        "Bottom page top edge ~0.50, got {}",
        bot_q.tl_y
    );
}

fn render_sideways_book_480x640(phys_aspect: f32, dark_spine: bool) -> (Vec<u8>, ScannerQuad) {
    let w = 480usize;
    let h = 640usize;
    let mut luma = vec![44u8; w * h];

    let book_h = 560usize;
    let book_w = ((book_h as f32 * phys_aspect).round() as usize).clamp(160, w - 32);
    let bx0 = (w - book_w) / 2;
    let bx1 = bx0 + book_w;
    let by0 = (h - book_h) / 2;
    let by1 = by0 + book_h;
    let spine_y = (by0 + by1) / 2;

    for y in by0..by1 {
        for x in bx0..bx1 {
            let dy = (y as isize - spine_y as isize).abs();
            let mut val: i32 = if dark_spine {
                // Deep dark binding gutter (luma 40, half-width 8 px) that splits raw paper masks
                if dy <= 8 {
                    40
                } else if dy <= 11 {
                    120
                } else if dy <= 14 {
                    175
                } else {
                    220
                }
            } else {
                // Moderate binding crease
                match dy {
                    0..=2 => 115,
                    3..=5 => 148,
                    6..=8 => 182,
                    _ => 220,
                }
            };
            // Printed text rows on both stacked pages away from the spine
            if dy > 22
                && x > bx0 + 24
                && x < bx1 - 24
                && y > by0 + 24
                && y < by1 - 24
                && (y % 24) < 4
                && ((x / 10) % 5) != 4
            {
                val -= 75;
            }
            luma[y * w + x] = val.clamp(20, 250) as u8;
        }
    }

    let outer = ScannerQuad {
        tl_x: bx0 as f32 / w as f32,
        tl_y: by0 as f32 / h as f32,
        tr_x: bx1 as f32 / w as f32,
        tr_y: by0 as f32 / h as f32,
        br_x: bx1 as f32 / w as f32,
        br_y: by1 as f32 / h as f32,
        bl_x: bx0 as f32 / w as f32,
        bl_y: by1 as f32 / h as f32,
    };
    (luma, outer)
}

#[test]
fn sideways_spreads_detect_all_formats_with_and_without_ml_and_dark_spines() {
    // Narrow/US-Letter (0.600), US-Letter (0.646), ISO A4/A5 (0.707), trade paperback (0.774)
    let formats = [
        ("narrow_letter", 0.600f32),
        ("us_letter", 0.646f32),
        ("iso_a4_a5", 0.707f32),
        ("trade_paperback", 0.774f32),
    ];

    for (name, aspect) in formats {
        for dark_spine in [false, true] {
            let (luma, ml_outer) = render_sideways_book_480x640(aspect, dark_spine);
            for (mode, ml_arg, ml_conf) in [
                ("with_ml", Some(ml_outer), 0.85f32),
                ("mask_only", None, 0.0f32),
            ] {
                let res = detect_page_quad(&luma, 480, 640, ml_arg, ml_conf);
                assert!(
                    res.detected && res.is_double_page,
                    "{name} (aspect={aspect:.3}, dark_spine={dark_spine}, mode={mode}) must split horizontally: {res:?}"
                );
                let bot_q = res.secondary_quad.expect("Expected bottom page quad");
                assert!(
                    res.quad.br_y > 0.44 && res.quad.br_y < 0.56,
                    "{name} ({mode}, dark={dark_spine}) top page bottom edge ~0.50, got {}",
                    res.quad.br_y
                );
                assert!(
                    bot_q.tl_y > 0.44 && bot_q.tl_y < 0.56,
                    "{name} ({mode}, dark={dark_spine}) bottom page top edge ~0.50, got {}",
                    bot_q.tl_y
                );
            }
        }
    }
}

#[test]
fn portrait_single_a4_and_us_letter_sheets_do_not_split_horizontally() {
    let w = 480usize;
    let h = 640usize;
    for (name, aspect) in [("portrait_a4", 0.707f32), ("portrait_us_letter", 0.773f32)] {
        let mut luma = vec![44u8; w * h];
        let page_h = 540usize;
        let page_w = ((page_h as f32 * aspect).round() as usize).clamp(160, w - 32);
        let bx0 = (w - page_w) / 2;
        let bx1 = bx0 + page_w;
        let by0 = (h - page_h) / 2;
        let by1 = by0 + page_h;

        for y in by0..by1 {
            for x in bx0..bx1 {
                let mut val = 224i32;
                if x > bx0 + 30
                    && x < bx1 - 30
                    && y > by0 + 30
                    && y < by1 - 30
                    && (y % 26) < 4
                    && ((x / 12) % 5) != 4
                {
                    val -= 85;
                }
                luma[y * w + x] = val.clamp(20, 250) as u8;
            }
        }

        let res = detect_page_quad(&luma, w as u32, h as u32, None, 0.0);
        assert!(res.detected, "{name} single sheet should be detected");
        assert!(
            !res.is_double_page,
            "{name} single sheet with text lines must NOT split horizontally: {res:?}"
        );
    }
}

#[test]
fn single_pass_mask_bridging_handles_dark_spine_without_merging_desk_clutter() {
    // 1. Dark-spine vertical spread (landscape 640x480) where raw paper mask splits into 2 halves.
    let w = 640usize;
    let h = 480usize;
    let mut spread = vec![42u8; w * h];
    let bx0 = 64usize;
    let bx1 = 576usize;
    let by0 = 56usize;
    let by1 = 424usize;
    let spine_x = (bx0 + bx1) / 2;
    for y in by0..by1 {
        for x in bx0..bx1 {
            let dx = (x as isize - spine_x as isize).abs();
            let val = if dx <= 8 {
                38u8
            } else if dx <= 11 {
                118u8
            } else {
                222u8
            };
            spread[y * w + x] = val;
        }
    }
    let spread_res = detect_page_quad(&spread, w as u32, h as u32, None, 0.0);
    assert!(
        spread_res.detected && spread_res.is_double_page && spread_res.secondary_quad.is_some(),
        "Dark-spine vertical spread must be bridged and split into two pages: {spread_res:?}"
    );

    // 2. Single portrait sheet near a small bright desk-clutter object (e.g. sticky note/coaster)
    //    must stay locked on the sheet and never expand to swallow the clutter.
    let pw = 480usize;
    let ph = 640usize;
    let mut cluttered = vec![42u8; pw * ph];
    // Main sheet: x in [72..340], y in [80..540]
    for y in 80..540 {
        for x in 72..340 {
            cluttered[y * pw + x] = 224;
        }
    }
    // Small bright desk clutter 12 px to the right of the sheet (3 px on 120x160 grid):
    // area is ~8% of the sheet, so bridging/area guard must not replace the sheet quad.
    for y in 240..330 {
        for x in 352..424 {
            cluttered[y * pw + x] = 220;
        }
    }
    let clutter_res = detect_page_quad(&cluttered, pw as u32, ph as u32, None, 0.0);
    assert!(
        clutter_res.detected && !clutter_res.is_double_page,
        "Single sheet near bright desk clutter must remain a single detected page: {clutter_res:?}"
    );
    let max_right_x = clutter_res.quad.tr_x.max(clutter_res.quad.br_x);
    assert!(
        max_right_x < 0.76,
        "Single sheet quad must not swallow nearby bright desk clutter (expected right_x ~0.71, got {max_right_x:.3}): {clutter_res:?}"
    );
}
