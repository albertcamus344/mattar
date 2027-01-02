use std::sync::Arc;
use std::time::Instant;

use mattar_core::PdfSession;

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

fn build_single_page_pdf(stream: &[u8], page_w: f32, page_h: f32) -> Vec<u8> {
    pdf_builder::build_single_page_helvetica_pdf(stream, page_w, page_h, false, false)
}

/// Builds a dense multi-column PDF with `rows * cols` text lines arranged in `cols` columns.
fn build_multi_column_grid_pdf(rows: usize, cols: usize) -> Vec<u8> {
    let page_w = 612.0f32;
    let row_step = 11.0f32;
    let page_h = (rows as f32 * row_step + 120.0).max(792.0);
    let margin = 36.0f32;
    let gutter = 24.0f32;
    let col_w = (page_w - 2.0 * margin - (cols - 1) as f32 * gutter) / cols as f32;

    let mut stream = String::with_capacity(rows * cols * 48);
    stream.push_str("BT /F1 8 Tf\n");
    for r in 0..rows {
        let y_pdf = page_h - 48.0 - (r as f32) * row_step;
        for c in 0..cols {
            let x = margin + c as f32 * (col_w + gutter);
            stream.push_str(&format!(
                "1 0 0 1 {x:.2} {y_pdf:.2} Tm (Row {r} Col {c} sample text) Tj\n"
            ));
        }
    }
    stream.push_str("ET\n");
    build_single_page_pdf(stream.as_bytes(), page_w, page_h)
}

/// Builds a dense two-column PDF with `rows * 2` text lines and `num_cards` shaded-card obstacles.
fn build_two_column_shaded_cards_pdf(rows: usize, num_cards: usize) -> Vec<u8> {
    let page_w = 612.0f32;
    let row_step = 11.0f32;
    let page_h = (rows as f32 * row_step + 120.0).max(792.0);

    let mut stream = String::with_capacity(rows * 96 + num_cards * 64);
    // ShadedCard obstacles in the right column (filled light-gray rectangles) beside free left-column text.
    let card_span = ((rows as f32 * row_step) / num_cards.max(1) as f32).max(16.0);
    stream.push_str("0.92 0.94 0.96 rg\n");
    for i in 0..num_cards {
        let y_top_pdf = page_h - 40.0 - (i as f32) * card_span;
        let h = (card_span - 4.0).max(12.0);
        let y_bot_pdf = y_top_pdf - h;
        // Card sitting beside left column (x = 320..560)
        stream.push_str(&format!("320.00 {y_bot_pdf:.2} 240.00 {h:.2} re f\n"));
    }
    stream.push_str("0 0 0 rg\nBT /F1 8 Tf\n");
    for r in 0..rows {
        let y_pdf = page_h - 48.0 - (r as f32) * row_step;
        stream.push_str(&format!(
            "1 0 0 1 36.00 {y_pdf:.2} Tm (Left column row {r} body text) Tj\n"
        ));
        stream.push_str(&format!(
            "1 0 0 1 332.00 {y_pdf:.2} Tm (Right card row {r} body text) Tj\n"
        ));
    }
    stream.push_str("ET\n");
    build_single_page_pdf(stream.as_bytes(), page_w, page_h)
}

fn median_ms(mut samples: Vec<f64>) -> f64 {
    samples.sort_by(|a, b| a.total_cmp(b));
    samples[samples.len() / 2]
}

fn measure_parse_ms(pdf_bytes: Arc<Vec<u8>>, runs: usize) -> (f64, usize) {
    let mut times = Vec::with_capacity(runs);
    let mut cols = 0usize;
    for _ in 0..runs {
        let source: Arc<Vec<u8>> = Arc::clone(&pdf_bytes);
        let mut session = PdfSession::open(source, None).expect("open pdf");
        let t0 = Instant::now();
        let _ = session.list_text_nodes(0).expect("list_text_nodes");
        times.push(t0.elapsed().as_secs_f64() * 1000.0);
        let scene = session.ensure_page_scene(0).expect("ensure_page_scene");
        cols = scene.columns.len();
    }
    (median_ms(times), cols)
}

#[test]
fn vertical_rule_and_shaded_card_gutter_geometry_preserved() {
    // Two columns separated by an uncrossed VerticalRule at x=300, plus a ShadedCard on the right
    // separated by a 12pt gap (>= 10pt threshold) from a free line, and a crossed VerticalRule
    // below that must NOT split the full-width line.
    let stream = concat!(
        // Uncrossed vertical rule at x=300, y=620..740
        "1 w 300 620 m 300 740 l S\n",
        "BT /F1 10 Tf\n",
        "1 0 0 1 72 720 Tm (Left column line one) Tj\n",
        "1 0 0 1 72 704 Tm (Left column line two) Tj\n",
        "1 0 0 1 320 720 Tm (Right column line one) Tj\n",
        "1 0 0 1 320 704 Tm (Right column line two) Tj\n",
        // Full-width horizontal rule separating upper 2-col band from lower 1-col band
        "ET\n",
        "0.5 w 36 600 m 576 600 l S\n",
        // Crossed vertical rule at x=250 in lower band: must NOT split the wide line crossing it
        "1 w 250 540 m 250 585 l S\n",
        "BT /F1 10 Tf\n",
        "1 0 0 1 72 560 Tm (This single wide line intentionally crosses the vertical rule at x=250 cleanly.) Tj\n",
        "ET\n",
    );
    let pdf = Arc::new(build_single_page_pdf(stream.as_bytes(), 612.0, 792.0));
    let mut session = PdfSession::open(pdf, None).expect("open pdf");
    let nodes = session.list_text_nodes(0).expect("list_text_nodes");
    let scene = session.ensure_page_scene(0).expect("ensure_page_scene");

    // Upper band: 2 columns split by uncrossed VerticalRule at x=300;
    // lower band: 1 column NOT split by crossed VerticalRule at x=250.
    assert_eq!(
        scene.columns.len(),
        3,
        "Expected 2 upper columns + 1 lower single column, got {:?}",
        scene.columns
    );
    let upper_cols: Vec<_> = scene
        .columns
        .iter()
        .filter(|c| c.bounds_pt.top < 190.0)
        .collect();
    assert_eq!(
        upper_cols.len(),
        2,
        "Expected 2 upper columns: {:?}",
        scene.columns
    );
    assert!(
        upper_cols[0].bounds_pt.right <= 300.0 && upper_cols[1].bounds_pt.left >= 300.0,
        "Uncrossed VerticalRule at x=300 must separate upper columns: {:?}",
        upper_cols
    );
    let lower_cols: Vec<_> = scene
        .columns
        .iter()
        .filter(|c| c.bounds_pt.top >= 190.0)
        .collect();
    assert_eq!(
        lower_cols.len(),
        1,
        "Expected 1 lower column: {:?}",
        scene.columns
    );
    assert!(
        lower_cols[0].bounds_pt.left < 250.0 && lower_cols[0].bounds_pt.right > 250.0,
        "Crossed VerticalRule at x=250 must NOT split lower column: {:?}",
        lower_cols
    );
    assert!(
        nodes
            .iter()
            .all(|n| !(n.text.contains("Left column") && n.text.contains("Right column"))),
        "Upper left and right columns must never merge across the vertical rule"
    );
}

#[test]
fn scaling_multi_column_grid() {
    let pdf_480 = Arc::new(build_multi_column_grid_pdf(160, 3));
    let pdf_960 = Arc::new(build_multi_column_grid_pdf(320, 3));
    let (t_480, cols_480) = measure_parse_ms(pdf_480, 3);
    let (t_960, cols_960) = measure_parse_ms(pdf_960, 3);
    assert_eq!(cols_480, 3, "Expected 3 ColumnRegions for 3-column grid");
    assert_eq!(cols_960, 3, "Expected 3 ColumnRegions for 3-column grid");
    let ratio_mc = t_960 / t_480.max(0.1);
    assert!(
        ratio_mc < 4.5,
        "Multi-column doubling ratio regressed: 480 lines={t_480:.2}ms, 960 lines={t_960:.2}ms, ratio={ratio_mc:.2}x"
    );
}

#[test]
fn scaling_two_column_shaded_cards() {
    let pdf_sc_small = Arc::new(build_two_column_shaded_cards_pdf(200, 40));
    let pdf_sc_large = Arc::new(build_two_column_shaded_cards_pdf(400, 80));
    let (t_sc_small, cols_sc_small) = measure_parse_ms(pdf_sc_small, 3);
    let (t_sc_large, cols_sc_large) = measure_parse_ms(pdf_sc_large, 3);
    assert!(
        cols_sc_small >= 1,
        "Expected at least 1 free ColumnRegion beside shaded cards"
    );
    assert!(
        cols_sc_large >= 1,
        "Expected at least 1 free ColumnRegion beside shaded cards"
    );
    let ratio_sc = t_sc_large / t_sc_small.max(0.1);
    assert!(
        ratio_sc < 4.5,
        "Shaded-card doubling ratio regressed: small={t_sc_small:.2}ms, large={t_sc_large:.2}ms, ratio={ratio_sc:.2}x"
    );
}

/// Repeatable release-mode benchmark covering the dense-page workloads:
///   cargo test --release --manifest-path rust/Cargo.toml -p mattar-core --test flow_scaling bench_flow_scaling_workloads -- --ignored --nocapture
#[test]
#[ignore]
fn bench_flow_scaling_workloads() {
    println!("=== Workload 1: Multi-column grid (3 cols: 480 / 960 / 1920 lines) ===");
    let mut prev = None;
    for rows in [160usize, 320, 640] {
        let pdf = Arc::new(build_multi_column_grid_pdf(rows, 3));
        let (ms, cols) = measure_parse_ms(pdf, 3);
        let ratio = prev.map(|p: f64| ms / p.max(0.001)).unwrap_or(1.0);
        println!(
            "  lines={:4} cols={} median={:8.3} ms  ratio={:.2}x",
            rows * 3,
            cols,
            ms,
            ratio
        );
        prev = Some(ms);
    }

    println!("=== Workload 2: Two-column + ShadedCards (400+40 / 800+80 / 1600+160) ===");
    let mut prev = None;
    for (rows, cards) in [(200usize, 40usize), (400, 80), (800, 160)] {
        let pdf = Arc::new(build_two_column_shaded_cards_pdf(rows, cards));
        let (ms, cols) = measure_parse_ms(pdf, 3);
        let ratio = prev.map(|p: f64| ms / p.max(0.001)).unwrap_or(1.0);
        println!(
            "  lines={:4} cards={:3} cols={} median={:8.3} ms  ratio={:.2}x",
            rows * 2,
            cards,
            cols,
            ms,
            ratio
        );
        prev = Some(ms);
    }
}

/// Builds a dense single-page PDF with `rows * cols` stroked table-cell boxes (`>= 400` obstacles)
/// and one tight single-line text label inside each cell (`>= 400` text lines), exercising
/// enclosing-container lookup, column-bucket matching, and single-line horizontal runway scans.
fn build_dense_table_and_labels_pdf(rows: usize, cols: usize) -> Vec<u8> {
    let margin = 24.0f32;
    let cell_w = 56.0f32;
    let cell_h = 14.0f32;
    let gap_x = 4.0f32;
    let gap_y = 4.0f32;
    let page_w = (margin * 2.0 + cols as f32 * (cell_w + gap_x)).max(612.0);
    let page_h = (margin * 2.0 + rows as f32 * (cell_h + gap_y) + 24.0).max(792.0);

    let mut stream = String::with_capacity(rows * cols * 96);
    stream.push_str("0.5 w 0 0 0 RG\n");
    for r in 0..rows {
        let y_top_pdf = page_h - margin - (r as f32) * (cell_h + gap_y);
        let y_bot_pdf = y_top_pdf - cell_h;
        for c in 0..cols {
            let x = margin + (c as f32) * (cell_w + gap_x);
            stream.push_str(&format!(
                "{x:.2} {y_bot_pdf:.2} {cell_w:.2} {cell_h:.2} re S\n"
            ));
        }
    }
    stream.push_str("0 0 0 rg\nBT /F1 7 Tf\n");
    for r in 0..rows {
        let y_top_pdf = page_h - margin - (r as f32) * (cell_h + gap_y);
        let y_text_pdf = y_top_pdf - 10.0;
        for c in 0..cols {
            let x = margin + (c as f32) * (cell_w + gap_x) + 3.0;
            stream.push_str(&format!(
                "1 0 0 1 {x:.2} {y_text_pdf:.2} Tm (R{r}C{c} Label) Tj\n"
            ));
        }
    }
    stream.push_str("ET\n");
    build_single_page_pdf(stream.as_bytes(), page_w, page_h)
}

#[test]
fn scaling_dense_table_obstacles_and_buckets() {
    // 40 rows x 10 cols = 400 lines & 400 obstacles vs 80 rows x 10 cols = 800 lines & 800 obstacles.
    let pdf_400: Arc<Vec<u8>> = Arc::new(build_dense_table_and_labels_pdf(40, 10));
    let pdf_800: Arc<Vec<u8>> = Arc::new(build_dense_table_and_labels_pdf(80, 10));

    let (t_400, _) = measure_parse_ms(Arc::clone(&pdf_400), 3);
    let (t_800, _) = measure_parse_ms(Arc::clone(&pdf_800), 3);

    let mut session = PdfSession::open(pdf_400, None).expect("open dense grid pdf");
    let nodes = session.list_text_nodes(0).expect("list_text_nodes");
    let scene = session.ensure_page_scene(0).expect("ensure_page_scene");

    assert!(
        nodes.len() >= 400,
        "Expected at least 400 extracted text nodes in dense grid, got {}",
        nodes.len()
    );
    assert!(
        scene.obstacles.len() >= 400,
        "Expected at least 400 obstacles in dense grid, got {}",
        scene.obstacles.len()
    );
    assert!(
        t_400 < 2500.0 && t_800 < 5000.0,
        "Dense grid scene extraction exceeded bounded time budget: 400={t_400:.2}ms, 800={t_800:.2}ms"
    );
    let ratio = t_800 / t_400.max(0.1);
    assert!(
        ratio < 4.5,
        "Dense table/bucket doubling ratio regressed toward quadratic: 400={t_400:.2}ms, 800={t_800:.2}ms, ratio={ratio:.2}x"
    );
}
