use std::sync::Arc;

use mattar_core::{PdfSession, SaveMode};

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

fn build_single_page_pdf(stream: &[u8]) -> Vec<u8> {
    pdf_builder::build_single_page_helvetica_pdf(stream, 612.0, 792.0, true, false)
}

#[test]
fn justified_prose_line_merges_and_roundtrips_cleanly() {
    // 10pt Helvetica: space_w ~ 2.78pt, old max_gap = 7.2pt.
    // Emit a justified line with ~9.5pt inter-word gaps (well within max(space_w*4.5, fs*1.8)=18pt).
    let stream = concat!(
        "BT /F1 10 Tf 1 0 0 1 72 700 Tm (Stratified) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 124 700 Tm (K-Fold:) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 167 700 Tm (Preserves) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 222 700 Tm (the) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 246 700 Tm (class) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 279 700 Tm (percentage) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open justified PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    assert_eq!(
        nodes.len(),
        1,
        "Justified line must merge into 1 TextFrameNode, got: {:?}",
        nodes.iter().map(|n| &n.text).collect::<Vec<_>>()
    );
    assert_eq!(
        nodes[0].text,
        "Stratified K-Fold: Preserves the class percentage"
    );

    // Edit and save incrementally, then verify clean reopen.
    let edited = "Stratified K-Fold: Preserves balanced class ratios".to_string();
    session
        .replace_text(0, &nodes[0].id, edited.clone(), edited.len(), None, 1000)
        .expect("replace_text");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("compile_save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list after");
    assert_eq!(after.len(), 1);
    assert_eq!(after[0].text, edited);
}

#[test]
fn bullet_and_numbered_list_prefixes_merge_without_breaking_table_barriers() {
    let stream = concat!(
        // Bullet list with 12pt hang gap (no clip wall or vertical divider)
        "BT /F1 12 Tf 1 0 0 1 72 720 Tm (-) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 88 720 Tm (First bulleted item body) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 702 Tm (-) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 88 702 Tm (Second bulleted item body) Tj ET\n",
        // Numbered list with 11pt hang gap and split "2" + "." prefix
        "BT /F1 11 Tf 1 0 0 1 72 670 Tm (1.) Tj ET\n",
        "BT /F1 11 Tf 1 0 0 1 92 670 Tm (First numbered step) Tj ET\n",
        "BT /F1 11 Tf 1 0 0 1 72 652 Tm (2) Tj ET\n",
        "BT /F1 11 Tf 1 0 0 1 78.1 652 Tm (.) Tj ET\n",
        "BT /F1 11 Tf 1 0 0 1 92 652 Tm (Second numbered step) Tj ET\n",
        // Clipped table cells: must NOT merge
        "q 37.8 590 34 24 re W* n BT /F1 12 Tf 1 0 0 1 42 600 Tm (1.) Tj ET Q\n",
        "q 72.3 590 400 24 re W* n BT /F1 12 Tf 1 0 0 1 76 600 Tm (Clipped cell text) Tj ET Q\n",
        // Vertical divider table cells: must NOT merge
        "q 100 550 m 100 580 l S Q\n",
        "BT /F1 12 Tf 1 0 0 1 72 560 Tm (1.) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 106 560 Tm (Divided cell text) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open list PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let texts: Vec<&str> = nodes.iter().map(|n| n.text.as_str()).collect();

    assert!(
        texts
            .iter()
            .any(|t| t.contains("- First bulleted item body")),
        "Bullet item 1 must merge: {texts:?}"
    );
    assert!(
        texts
            .iter()
            .any(|t| t.contains("- Second bulleted item body")),
        "Bullet item 2 must merge: {texts:?}"
    );
    assert!(
        texts.iter().any(|t| t.contains("1. First numbered step")),
        "Numbered item 1 must merge: {texts:?}"
    );
    assert!(
        texts.iter().any(|t| t.contains("2. Second numbered step")),
        "Split-marker numbered item 2 must merge: {texts:?}"
    );
    assert!(
        texts.contains(&"Clipped cell text"),
        "Clipped table cell must stay separate: {texts:?}"
    );
    assert!(
        texts.contains(&"Divided cell text"),
        "Divided table cell must stay separate: {texts:?}"
    );
}

#[test]
fn out_of_order_stream_spans_merge_in_visual_reading_order_and_edit_cleanly() {
    // Emit visual line "Alpha Beta Gamma" in out-of-order stream sequence: Gamma, Alpha, Beta.
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 140 700 Tm (Gamma) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Alpha) Tj ET\n",
        "BT /F2 12 Tf 1 0 0 1 108 700 Tm (Beta) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open out-of-order PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    assert_eq!(
        nodes.len(),
        1,
        "Out-of-order spans on same baseline must merge into 1 node, got: {:?}",
        nodes.iter().map(|n| &n.text).collect::<Vec<_>>()
    );
    assert_eq!(nodes[0].text, "Alpha Beta Gamma");

    // Edit and save incrementally, ensuring surgical op_spans replacement leaves no ghost text.
    let edited = "Alpha Updated Gamma".to_string();
    session
        .replace_text(0, &nodes[0].id, edited.clone(), edited.len(), None, 1000)
        .expect("replace_text");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("compile_save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list after");
    assert_eq!(
        after.len(),
        1,
        "Saved PDF must have 1 node with no duplicate ghost text, got: {:?}",
        after.iter().map(|n| &n.text).collect::<Vec<_>>()
    );
    assert_eq!(after[0].text, edited);
}

#[test]
fn inline_superscripts_and_subscripts_join_primary_baseline_band() {
    let stream = concat!(
        // Superscript: "3rd Year Plan" (24pt body, 14pt superscript raised by 9pt)
        "BT /F1 24 Tf 1 0 0 1 72 700 Tm (3) Tj ET\n",
        "BT /F1 14 Tf 1 0 0 1 86 709 Tm (rd) Tj ET\n",
        "BT /F1 24 Tf 1 0 0 1 104 700 Tm (Year Plan) Tj ET\n",
        // Subscript: "H2O molecule" (12pt body, 7.5pt subscript lowered by 3.5pt)
        "BT /F1 12 Tf 1 0 0 1 72 640 Tm (H) Tj ET\n",
        "BT /F1 7.5 Tf 1 0 0 1 81 636.5 Tm (2) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 85.5 640 Tm (O molecule) Tj ET\n",
        // Stacked small caption directly below a heading (horizontally overlapping -> must NOT absorb)
        "BT /F2 18 Tf 1 0 0 1 72 560 Tm (Chapter Heading) Tj ET\n",
        "BT /F1 8 Tf 1 0 0 1 72 549 Tm (Small subtitle caption) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open script PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let texts: Vec<&str> = nodes.iter().map(|n| n.text.as_str()).collect();

    assert!(
        texts.contains(&"3rd Year Plan"),
        "Superscript 'rd' must merge into '3rd Year Plan': {texts:?}"
    );
    assert!(
        texts.contains(&"H2O molecule"),
        "Subscript '2' must merge into 'H2O molecule': {texts:?}"
    );
    assert!(
        texts.contains(&"Chapter Heading") && texts.contains(&"Small subtitle caption"),
        "Stacked subtitle must not be absorbed into heading: {texts:?}"
    );
}

#[test]
fn borderless_two_column_layout_preserves_vertical_gutter() {
    // Two borderless columns separated by a 16pt vertical whitespace gutter (no clips or dividers).
    let stream = concat!(
        "BT /F1 10 Tf 1 0 0 1 60 720 Tm (Left column first row) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 180 720 Tm (Right column first row) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 60 704 Tm (Left column second row) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 180 704 Tm (Right column second row) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 60 688 Tm (Left column third row) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 180 688 Tm (Right column third row) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open 2-col PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    for n in &nodes {
        assert!(
            !(n.text.contains("Left column") && n.text.contains("Right column")),
            "Borderless two-column gutter must prevent cross-column merge, got: {:?}",
            n.text
        );
    }
}

#[test]
fn rotated_text_clusters_along_projected_baseline() {
    // 90-degree rotated text (reading upward along +Y in PDF space):
    // Emit "World" before "Hello" on x=100, plus a separate parallel line on x=130.
    let stream = concat!(
        "BT /F1 12 Tf 0 1 -1 0 100 132 Tm (World) Tj ET\n",
        "BT /F1 12 Tf 0 1 -1 0 100 100 Tm (Hello) Tj ET\n",
        "BT /F1 12 Tf 0 1 -1 0 130 100 Tm (Separate) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open rotated PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let texts: Vec<&str> = nodes.iter().map(|n| n.text.as_str()).collect();
    assert!(
        texts.contains(&"Hello World"),
        "Rotated baseline fragments must merge in reading order: {texts:?}"
    );
    assert!(
        texts.contains(&"Separate"),
        "Parallel rotated baseline must remain separate: {texts:?}"
    );
}
