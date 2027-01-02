use std::sync::Arc;

use mattar_core::PdfSession;

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

fn build_single_page_pdf(stream: &[u8]) -> Vec<u8> {
    pdf_builder::build_single_page_helvetica_pdf(stream, 612.0, 792.0, true, false)
}

/// Acceptance Criteria 1 & 2:
/// A single-column page with 1.35x-1.5x leading and lines wider than 56% of page width
/// produces one contiguous Y-band per horizontal-rule section and merges multi-line paragraphs
/// completely, including a short final line below wider lines.
#[test]
fn single_column_wide_lines_and_short_final_line_merge_in_one_y_band() {
    // 612pt wide page -> 56% threshold is 342.7pt.
    // Lines 1-3 are ~455pt wide (> 56% of page_w) with 17.5pt leading (~1.46x of 12pt).
    // Line 4 is a short final line (~140pt wide, < 56% of page_w).
    // Below a full-width horizontal rule is a second 2-line single-column paragraph.
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 720 Tm ",
        "(Machine learning models generalize from training examples by optimizing parameters over) Tj\n",
        "0 -17.5 Td (structured feature representations and minimizing empirical risk with regularization terms) Tj\n",
        "0 -17.5 Td (that penalize excessive complexity while preserving strong predictive accuracy across unseen) Tj\n",
        "0 -17.5 Td (evaluation benchmarks.) Tj ET\n",
        "0.5 w 72 640 m 540 640 l S\n",
        "BT /F1 12 Tf 1 0 0 1 72 612 Tm ",
        "(Gradient descent updates each parameter iteratively in the opposite direction of the loss) Tj\n",
        "0 -17.5 Td (gradient until convergence.) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open single-column PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let details = session.list_text_node_details(0).expect("details");
    let scene = session.ensure_page_scene(0).expect("page scene");

    // Exactly 1 contiguous ColumnRegion per horizontal-rule section (2 sections total).
    assert_eq!(
        scene.columns.len(),
        2,
        "Expected 1 contiguous Y-band per horizontal-rule section, got {}: {:?}",
        scene.columns.len(),
        scene.columns
    );

    // Top 4-line paragraph (3 wide lines + 1 short final line) merged into 1 cohesive node.
    assert_eq!(
        nodes.len(),
        2,
        "Expected 2 cohesive paragraphs (one per section), got {:?}",
        nodes.iter().map(|n| &n.text).collect::<Vec<_>>()
    );
    let p1 = nodes
        .iter()
        .find(|n| n.text.starts_with("Machine learning models"))
        .expect("top paragraph");
    assert!(
        p1.text.ends_with("evaluation benchmarks."),
        "Short final line must merge into paragraph: {:?}",
        p1.text
    );
    let d1 = details.iter().find(|d| d.id == p1.id).unwrap();
    assert_eq!(d1.line_count, 4, "Top paragraph must have 4 merged lines");

    let p2 = nodes
        .iter()
        .find(|n| n.text.starts_with("Gradient descent"))
        .expect("bottom paragraph");
    assert!(p2.text.ends_with("until convergence."));
    let d2 = details.iter().find(|d| d.id == p2.id).unwrap();
    assert_eq!(
        d2.line_count, 2,
        "Bottom paragraph must have 2 merged lines"
    );
}

/// Acceptance Criterion 3:
/// A mixed-column page with a multi-line full-width title above a two-column body (with no
/// horizontal rule) preserves both the merged full-width title and two separate body columns
/// with a clean center gutter, including an uneven short final line in the left column.
#[test]
fn mixed_column_page_merges_full_width_title_and_preserves_two_body_columns() {
    let stream = concat!(
        // 2-line full-width title (each > 56% of 612pt, 1.4x leading = 22.4pt for 16pt font).
        "BT /F2 16 Tf 1 0 0 1 72 740 Tm ",
        "(Distributed Systems Architecture and Practical Consensus) Tj\n",
        "0 -22.4 Td (Protocols for High Throughput Cloud Storage Engines) Tj ET\n",
        // Left column: 3 lines (line 3 is a short final line with no right-column counterpart).
        "BT /F1 11 Tf 1 0 0 1 72 680 Tm (Designing resilient column reflow requires) Tj\n",
        "0 -15 Td (careful geometric measurement of gutters) Tj\n",
        "0 -15 Td (and clean endings.) Tj ET\n",
        // Right column: 2 lines beside left column lines 1-2.
        "BT /F1 11 Tf 1 0 0 1 320 680 Tm (Independent right column prose wraps) Tj\n",
        "0 -15 Td (cleanly inside its own right margin.) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open mixed-column PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let details = session.list_text_node_details(0).expect("details");

    // 1. Merged 2-line full-width title.
    let title = nodes
        .iter()
        .find(|n| n.text.starts_with("Distributed Systems Architecture"))
        .expect("full-width title present");
    assert!(
        title.text.contains("Cloud Storage Engines"),
        "Multi-line full-width title must merge into one node, got {:?}",
        title.text
    );
    let title_detail = details.iter().find(|d| d.id == title.id).unwrap();
    assert_eq!(title_detail.line_count, 2);

    // 2. Left column: 3-line merged paragraph bounded by center gutter.
    let left_col = nodes
        .iter()
        .find(|n| n.text.starts_with("Designing resilient"))
        .expect("left column present");
    assert!(
        left_col.text.contains("and clean endings."),
        "Uneven short final line in left column must stay merged, got {:?}",
        left_col.text
    );
    assert!(!left_col.text.contains("Independent right column"));
    let left_detail = details.iter().find(|d| d.id == left_col.id).unwrap();
    assert_eq!(left_detail.line_count, 3);
    assert!(
        left_detail.wrap_width_pt <= 240.0,
        "Left column must stay bounded by center gutter, got wrap_width={}",
        left_detail.wrap_width_pt
    );

    // 3. Right column: 2-line merged paragraph separate from left column.
    let right_col = nodes
        .iter()
        .find(|n| n.text.starts_with("Independent right column"))
        .expect("right column present");
    let right_detail = details.iter().find(|d| d.id == right_col.id).unwrap();
    assert_eq!(right_detail.line_count, 2);
}

/// Requirement 3:
/// A full-width line (`width >= page_w * 0.56`) crossing between two multi-column regions
/// is isolated in its own band so both multi-column regions preserve their gutters.
#[test]
fn full_width_line_crossing_between_two_column_regions_preserves_both_gutters() {
    let stream = concat!(
        // Upper 2-column section.
        "BT /F1 11 Tf 1 0 0 1 72 720 Tm (Upper left column line one here) Tj\n",
        "0 -15 Td (continues cleanly in left band.) Tj ET\n",
        "BT /F1 11 Tf 1 0 0 1 320 720 Tm (Upper right column line one here) Tj\n",
        "0 -15 Td (continues cleanly in right band.) Tj ET\n",
        // Full-width crossing subheading (width > 56% of 612pt, crosses center gutter).
        "BT /F2 14 Tf 1 0 0 1 72 670 Tm ",
        "(Full Width Section Divider Heading Spanning Across Both Columns) Tj ET\n",
        // Lower 2-column section.
        "BT /F1 11 Tf 1 0 0 1 72 630 Tm (Lower left column line one here) Tj\n",
        "0 -15 Td (stays isolated from lower right.) Tj ET\n",
        "BT /F1 11 Tf 1 0 0 1 320 630 Tm (Lower right column line one here) Tj\n",
        "0 -15 Td (stays isolated from lower left.) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open crossing-line PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let details = session.list_text_node_details(0).expect("details");

    assert_eq!(
        nodes.len(),
        5,
        "Expected 4 column paragraphs + 1 full-width divider"
    );
    for prefix in [
        "Upper left column",
        "Upper right column",
        "Lower left column",
        "Lower right column",
    ] {
        let node = nodes
            .iter()
            .find(|n| n.text.starts_with(prefix))
            .unwrap_or_else(|| panic!("missing {prefix}"));
        let d = details.iter().find(|d| d.id == node.id).unwrap();
        assert_eq!(d.line_count, 2, "{prefix} must merge its 2 lines");
        assert!(
            d.wrap_width_pt <= 275.0,
            "{prefix} must stay bounded within its column, got {}",
            d.wrap_width_pt
        );
    }
    let divider = nodes
        .iter()
        .find(|n| n.text.starts_with("Full Width Section Divider"))
        .expect("full-width divider present");
    let div_detail = details.iter().find(|d| d.id == divider.id).unwrap();
    assert_eq!(div_detail.line_count, 1);
}
