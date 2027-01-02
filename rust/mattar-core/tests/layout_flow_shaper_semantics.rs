use std::sync::Arc;

use mattar_core::pdf::cos::PdfDocumentReader;
use mattar_core::scene::{GroupNode, SceneNode, TextAlignment, TextFrameNode};
use mattar_core::text::shaper::PdfTextShaper;
use mattar_core::{PdfSession, SaveMode};

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

fn build_single_page_pdf(stream: &[u8]) -> Vec<u8> {
    pdf_builder::build_single_page_helvetica_pdf(stream, 612.0, 792.0, true, false)
}

fn build_rotated_page_pdf(stream: &[u8], page_w: f32, page_h: f32, rotate_deg: i32) -> Vec<u8> {
    let objects = vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            format!(
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 {page_w:.1} {page_h:.1}] /Rotate {rotate_deg} /Resources << /Font << /F1 5 0 R /F2 6 0 R >> >> /Contents 4 0 R >>"
            )
            .into_bytes(),
        ),
        (4, pdf_builder::stream_obj("", stream)),
        (
            5,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>".to_vec(),
        ),
    ];
    pdf_builder::build_pdf(objects)
}

fn build_tagged_p_block_pdf(stream: &[u8]) -> Vec<u8> {
    let objects = vec![
        (
            1,
            b"<< /Type /Catalog /Pages 2 0 R /StructTreeRoot 7 0 R >>".to_vec(),
        ),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R /F2 6 0 R >> >> /Contents 4 0 R /StructParents 0 >>".to_vec(),
        ),
        (4, pdf_builder::stream_obj("", stream)),
        (
            5,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>".to_vec(),
        ),
        (
            7,
            b"<< /Type /StructTreeRoot /K [8 0 R] >>".to_vec(),
        ),
        (
            8,
            b"<< /Type /StructElem /S /P /P 7 0 R /Pg 3 0 R /K [0 1] >>".to_vec(),
        ),
    ];
    pdf_builder::build_pdf(objects)
}

fn collect_all_scene_text_frames<'a>(group: &'a GroupNode, out: &mut Vec<&'a TextFrameNode>) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) => out.push(tf),
            SceneNode::Group(sub) => collect_all_scene_text_frames(sub, out),
            _ => {}
        }
    }
}

// =============================================================================
// 1. Rotated pages (/Rotate 90, 180, 270) visual orientation unification
// =============================================================================

#[test]
fn rotated_pages_detect_columns_merge_paragraphs_and_report_visual_rotation() {
    // Visual page size:
    // - /Rotate 90 & 270 on MediaBox [0 0 612 792] => visual 792 x 612
    // - /Rotate 180 on MediaBox [0 0 612 792]      => visual 612 x 792
    let cases: &[(i32, &str, f32)] = &[
        (
            90,
            // Upright text on /Rotate 90 has PDF matrix [0 1 -1 0].
            // pdf_point_to_visual(x, y) = (y, x).
            // Left col: visual x = 60..320 (pdf y = 60..320), visual y = 100, 116, 132 (pdf x = 100, 116, 132)
            // Right col: visual x = 420..680 (pdf y = 420..680), visual y = 100, 116, 132 (pdf x = 100, 116, 132)
            // Sideways identity-matrix label: [1 0 0 1 250 740] -> visual rotation -90 deg.
            concat!(
                "BT /F1 11 Tf ",
                "0 1 -1 0 100 60 Tm (Left column opening line with enough words to fill width) Tj ",
                "0 1 -1 0 116 60 Tm (continues smoothly onto the second wrapped prose line) Tj ",
                "0 1 -1 0 132 60 Tm (and finishes cleanly.) Tj ",
                "0 1 -1 0 100 420 Tm (Right column opening line with enough words to fill width) Tj ",
                "0 1 -1 0 116 420 Tm (continues smoothly onto the second wrapped prose line) Tj ",
                "0 1 -1 0 132 420 Tm (and finishes cleanly.) Tj ",
                "1 0 0 1 250 740 Tm (Sideways Margin Label) Tj ",
                "ET\n",
            ),
            -90.0,
        ),
        (
            180,
            // Upright text on /Rotate 180 has PDF matrix [-1 0 0 -1].
            // pdf_point_to_visual(x, y) = (612 - x, y).
            // Left col: visual x = 40..270 => pdf x = 572, visual y = 100, 116, 132 => pdf y = 100, 116, 132
            // Right col: visual x = 330..560 => pdf x = 282, visual y = 100, 116, 132 => pdf y = 100, 116, 132
            // Sideways/upside-down identity-matrix label: [1 0 0 1 100 400] -> visual rotation 180 deg.
            concat!(
                "BT /F1 11 Tf ",
                "-1 0 0 -1 572 100 Tm (Left column opening line fills its width) Tj ",
                "-1 0 0 -1 572 116 Tm (continues smoothly onto the second line) Tj ",
                "-1 0 0 -1 572 132 Tm (and finishes cleanly.) Tj ",
                "-1 0 0 -1 282 100 Tm (Right column opening line fills its width) Tj ",
                "-1 0 0 -1 282 116 Tm (continues smoothly onto the second line) Tj ",
                "-1 0 0 -1 282 132 Tm (and finishes cleanly.) Tj ",
                "1 0 0 1 100 400 Tm (Inverted Identity Label) Tj ",
                "ET\n",
            ),
            180.0,
        ),
        (
            270,
            // Upright text on /Rotate 270 has PDF matrix [0 -1 1 0].
            // pdf_point_to_visual(x, y) = (792 - y, 612 - x).
            // Left col: visual x = 60 => pdf y = 732, visual y = 100, 116, 132 => pdf x = 512, 496, 480
            // Right col: visual x = 420 => pdf y = 372, visual y = 100, 116, 132 => pdf x = 512, 496, 480
            // Sideways identity-matrix label: [1 0 0 1 250 40] -> visual rotation +90 deg.
            concat!(
                "BT /F1 11 Tf ",
                "0 -1 1 0 512 732 Tm (Left column opening line with enough words to fill width) Tj ",
                "0 -1 1 0 496 732 Tm (continues smoothly onto the second wrapped prose line) Tj ",
                "0 -1 1 0 480 732 Tm (and finishes cleanly.) Tj ",
                "0 -1 1 0 512 372 Tm (Right column opening line with enough words to fill width) Tj ",
                "0 -1 1 0 496 372 Tm (continues smoothly onto the second wrapped prose line) Tj ",
                "0 -1 1 0 480 372 Tm (and finishes cleanly.) Tj ",
                "1 0 0 1 250 40 Tm (Sideways Margin Label) Tj ",
                "ET\n",
            ),
            90.0,
        ),
    ];

    for &(rotate_deg, stream, expected_identity_rot) in cases {
        let pdf = build_rotated_page_pdf(stream.as_bytes(), 612.0, 792.0, rotate_deg);
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open rotated pdf");
        let nodes = session.list_text_nodes(0).expect("list nodes");
        let details = session.list_text_node_details(0).expect("list details");

        let left = nodes
            .iter()
            .find(|n| n.text.starts_with("Left column"))
            .unwrap_or_else(|| panic!("/Rotate {rotate_deg}: missing left column node"));
        let right = nodes
            .iter()
            .find(|n| n.text.starts_with("Right column"))
            .unwrap_or_else(|| panic!("/Rotate {rotate_deg}: missing right column node"));
        let sideways = nodes
            .iter()
            .find(|n| n.text.contains("Label"))
            .unwrap_or_else(|| panic!("/Rotate {rotate_deg}: missing sideways label node"));

        // Visually horizontal lines merge into multi-line paragraphs.
        let left_det = details.iter().find(|d| d.id == left.id).unwrap();
        let right_det = details.iter().find(|d| d.id == right.id).unwrap();
        let side_det = details.iter().find(|d| d.id == sideways.id).unwrap();

        assert!(
            left_det.line_count >= 2 && left.text.contains("finishes cleanly."),
            "/Rotate {rotate_deg}: left column lines should merge into one paragraph, got count={} text={:?}",
            left_det.line_count,
            left.text
        );
        assert!(
            right_det.line_count >= 2 && right.text.contains("finishes cleanly."),
            "/Rotate {rotate_deg}: right column lines should merge into one paragraph, got count={} text={:?}",
            right_det.line_count,
            right.text
        );
        assert_eq!(
            side_det.line_count, 1,
            "/Rotate {rotate_deg}: visually rotated identity-matrix label must stay unmerged"
        );

        // Distinct column bounds detected for left and right columns.
        assert!(
            left_det.column_right_pt < right_det.column_left_pt + 1.0,
            "/Rotate {rotate_deg}: expected distinct column bounds, got left=[{}..{}] right=[{}..{}]",
            left_det.column_left_pt,
            left_det.column_right_pt,
            right_det.column_left_pt,
            right_det.column_right_pt
        );

        // TextNodeDetail.rotation_deg reports visual orientation (~0 for upright, non-zero for sideways).
        assert!(
            left_det.rotation_deg.abs() < 1.0,
            "/Rotate {rotate_deg}: upright left paragraph rotation_deg should be ~0, got {}",
            left_det.rotation_deg
        );
        assert!(
            (side_det.rotation_deg.abs() - expected_identity_rot.abs()).abs() < 1.0,
            "/Rotate {rotate_deg}: identity-matrix label rotation_deg expected ~{expected_identity_rot}, got {}",
            side_det.rotation_deg
        );

        // ShapedGlyph.rotation_deg and compute_selection_rects use visual orientation.
        let scene = session.ensure_page_scene(0).expect("scene");
        let left_tf = scene.find_text_node(&left.id).unwrap();
        let side_tf = scene.find_text_node(&sideways.id).unwrap();
        let mut atlas = mattar_core::text::font::FontAtlas::new(None);
        let left_len = left_tf.text.chars().count();
        let left_layout = PdfTextShaper::shape_frame(left_tf, &mut atlas, 0, Some((0, left_len)));
        assert!(
            left_layout
                .glyphs
                .iter()
                .all(|g| g.rotation_deg.abs() < 1.0),
            "/Rotate {rotate_deg}: upright glyphs must have ~0 visual rotation_deg"
        );
        assert_eq!(
            left_layout.selection_rects.len(),
            left_det.line_count as usize,
            "/Rotate {rotate_deg}: visually horizontal selection should coalesce to 1 rect per line"
        );

        let side_len = side_tf.text.chars().count();
        let side_layout = PdfTextShaper::shape_frame(side_tf, &mut atlas, 0, Some((0, side_len)));
        assert!(
            side_layout
                .glyphs
                .iter()
                .all(|g| (g.rotation_deg.abs() - expected_identity_rot.abs()).abs() < 1.0),
            "/Rotate {rotate_deg}: sideways identity-matrix glyphs must have non-zero visual rotation_deg"
        );
        assert_eq!(
            side_layout.selection_rects.len(),
            1,
            "/Rotate {rotate_deg}: visually rotated selection must coalesce by line_index into 1 rect"
        );
    }
}

// =============================================================================
// 2. List-marker classification and contextual paragraph gating
// =============================================================================

#[test]
fn wrapped_prose_lines_starting_with_numbers_or_leading_period_stay_merged() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 720 Tm ",
        "(Global renewable energy deployment accelerated rapidly throughout the fiscal year) Tj\n",
        "0 -16 Td (2024 was a record period for utility installations across regions while more than) Tj\n",
        "0 -16 Td (100 million households gained clean grid access and the efficiency constant reached) Tj\n",
        "0 -16 Td (3.14 is the approximate ratio measured across laboratory samples in the report) Tj\n",
        "0 -16 Td (. Describe the lifecycle of a typical deployment in the appendix below.) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open prose pdf");
    let nodes = session.list_text_nodes(0).expect("list nodes");

    assert_eq!(
        nodes.len(),
        1,
        "Wrapped prose lines starting with year/quantity/decimal/leading-period must merge into 1 paragraph, got {:?}",
        nodes.iter().map(|n| &n.text).collect::<Vec<_>>()
    );
    let text = &nodes[0].text;
    assert!(text.contains("2024 was"));
    assert!(text.contains("100 million"));
    assert!(text.contains("3.14 is"));
    assert!(text.contains(". Describe the lifecycle"));
}

#[test]
fn tagged_pdf_same_struct_block_merges_even_when_wrapped_line_starts_with_marker() {
    let stream = concat!(
        "/P << /MCID 0 >> BDC\n",
        "BT /F1 12 Tf 1 0 0 1 72 720 Tm (This tagged paragraph discusses numbered milestones including) Tj ET\n",
        "EMC\n",
        "/P << /MCID 1 >> BDC\n",
        "BT /F1 12 Tf 1 0 0 1 72 704 Tm (1. first milestone and continues inside the same P block.) Tj ET\n",
        "EMC\n",
    );
    let pdf = build_tagged_p_block_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open tagged pdf");
    let nodes = session.list_text_nodes(0).expect("list nodes");

    assert_eq!(
        nodes.len(),
        1,
        "Lines in the same Tagged PDF <P> block must merge even if a line starts with '1. ', got {:?}",
        nodes.iter().map(|n| &n.text).collect::<Vec<_>>()
    );
    assert!(nodes[0].text.contains("1. first milestone"));
}

#[test]
fn untagged_list_items_split_and_support_hanging_indents_while_prose_numbers_do_not() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 720 Tm (1. First numbered list item wraps cleanly onto the next line because it fills the entire column width here) Tj\n",
        "14 -16 Td (indented continuation line of item one.) Tj\n",
        "-14 -16 Td (12\\) Second delimited list item with paren marker.) Tj\n",
        "0 -16 Td (\\(1\\) Parenthesized marker starts a new item.) Tj\n",
        "0 -16 Td (- Hyphen bullet starts a new item.) Tj ET\n",
        // Separate prose block starting with a year followed by an indented line -> must NOT trigger hanging indent
        "BT /F1 12 Tf 1 0 0 1 72 600 Tm (2024 was a strong year for engineering teams across all regions because demand filled the entire width here) Tj\n",
        "18 -16 Td (indented unrelated caption below prose.) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open list pdf");
    let nodes = session.list_text_nodes(0).expect("list nodes");

    let item1 = nodes
        .iter()
        .find(|n| n.text.starts_with("1. First"))
        .expect("item 1");
    assert!(
        item1.text.contains("indented continuation line"),
        "Delimited list item must merge its hanging-indent continuation line: {:?}",
        item1.text
    );
    assert!(nodes.iter().any(|n| n.text.starts_with("12) Second")));
    assert!(
        nodes
            .iter()
            .any(|n| n.text.starts_with("(1) Parenthesized"))
    );
    assert!(nodes.iter().any(|n| n.text.starts_with("- Hyphen")));

    // Prose starting with "2024 was" must NOT merge with an indented line via hanging_indent.
    let year_prose = nodes
        .iter()
        .find(|n| n.text.starts_with("2024 was"))
        .expect("year prose");
    assert!(
        !year_prose.text.contains("indented unrelated caption"),
        "Prose starting with a year must not trigger hanging_indent: {:?}",
        year_prose.text
    );
}

#[test]
fn dotted_section_heading_splits_when_corroborated_by_short_prev_line_or_bold_style() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 720 Tm (Short intro sentence.) Tj\n",
        "0 -16 Td /F2 12 Tf (3.1 Original GAE Launcher) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open heading pdf");
    let nodes = session.list_text_nodes(0).expect("list nodes");

    assert_eq!(
        nodes.len(),
        2,
        "Dotted heading preceded by short line + bold shift must remain separate, got {:?}",
        nodes.iter().map(|n| &n.text).collect::<Vec<_>>()
    );
    assert!(
        nodes
            .iter()
            .any(|n| n.text.trim() == "3.1 Original GAE Launcher")
    );
}

// =============================================================================
// 3. Remove Tw word spacing from editable text runs
// =============================================================================

#[test]
fn tw_justified_paragraph_coalesces_runs_reflows_realigns_and_saves_cleanly() {
    // Multi-line justified paragraph where each line has a different Tw operator, plus an
    // untouched sibling Tw line to verify passthrough & state restoration.
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 720 Tm ",
        "6.5 Tw (Alpha beta gamma delta epsilon zeta eta theta) Tj\n",
        "0 -16 Td 2.5 Tw (iota kappa lambda mu nu xi omicron pi rho) Tj\n",
        "0 -16 Td 0 Tw (sigma tau upsilon.) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 560 Tm 4.0 Tw (Untouched sibling Tw line) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open Tw pdf");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let para = nodes
        .iter()
        .find(|n| n.text.starts_with("Alpha beta"))
        .expect("justified paragraph")
        .clone();
    let sibling = nodes
        .iter()
        .find(|n| n.text.contains("Untouched sibling"))
        .expect("untouched sibling")
        .clone();

    // Coalesced into 1 StyledTextRun despite differing per-line Tw values.
    let scene = session.ensure_page_scene(0).expect("scene");
    let para_tf = scene.find_text_node(&para.id).unwrap();
    assert_eq!(
        para_tf.runs.len(),
        1,
        "Differing per-line Tw values must coalesce into 1 StyledTextRun, got {:?}",
        para_tf.runs
    );

    // Switch alignment to Center (and then Left) -> natural space widths with zero phantom Tw gaps.
    session
        .set_text_alignment(0, &para.id, TextAlignment::Center, 1000)
        .expect("set alignment Center");
    let center_layout = session.get_layout(&para.id).expect("center layout");
    let space_advances: Vec<f32> = center_layout
        .glyphs
        .iter()
        .filter(|g| g.char_utf16 == b' ' as u16)
        .map(|g| g.advance_pt)
        .collect();
    assert!(!space_advances.is_empty());
    // Helvetica 12pt space width is 278/1000 * 12 = 3.336pt; must NOT carry +6.5pt or +2.5pt Tw!
    for adv in &space_advances {
        assert!(
            (*adv - 3.336).abs() < 0.5,
            "Center-aligned space advance should be natural (~3.34pt), got {adv}"
        );
    }

    // Also test justified reflow after an edit: space advances remain uniform per line without
    // stacking stale per-line Tw.
    session
        .set_text_alignment(0, &para.id, TextAlignment::Justify, 1100)
        .expect("set alignment Justify");
    let edited_text = format!("{} extra", para.text);
    session
        .replace_text(0, &para.id, edited_text, 0, None, 1200)
        .expect("edit Tw justified paragraph");
    session
        .set_text_alignment(0, &para.id, TextAlignment::Left, 1300)
        .expect("set alignment Left");
    let left_layout = session.get_layout(&para.id).expect("left layout");
    for g in left_layout
        .glyphs
        .iter()
        .filter(|g| g.char_utf16 == b' ' as u16)
    {
        assert!(
            (g.advance_pt - 3.336).abs() < 0.5,
            "Left-aligned space advance after edit should be natural (~3.34pt), got {}",
            g.advance_pt
        );
    }

    // Save and verify 0 Tw is emitted for the edited frame while untouched sibling survives intact.
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save Tw pdf");
    let reader = PdfDocumentReader::parse(&saved).expect("parse saved");
    let page = reader.page(&saved, 0).expect("page 0");
    let content = reader
        .read_page_content_bytes(&saved, page)
        .expect("content bytes");
    let content_str = String::from_utf8_lossy(&content);
    assert!(
        content_str.contains("0 Tw"),
        "Edited Tw frame must emit 0 Tw in saved content stream"
    );

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved");
    let re_nodes = reopened.list_text_nodes(0).expect("reopen list");
    assert!(re_nodes.iter().any(|n| n.text.starts_with("Alpha beta")));
    let re_sib = re_nodes
        .iter()
        .find(|n| n.text.contains("Untouched sibling"))
        .expect("reopened sibling");
    assert!(
        (re_sib.right_pt - sibling.right_pt).abs() < 0.2,
        "Untouched sibling Tw line width must remain pixel-identical"
    );
}

// =============================================================================
// 4. Filter invisible 3 Tr OCR text frames with shared visibility predicate
// =============================================================================

#[test]
fn invisible_ocr_3_tr_frames_are_excluded_from_editing_and_collision_but_preserved_in_extraction() {
    // - Visible text at y=720 (top ~72pt)
    // - Invisible 3 Tr OCR text right next to and below it at y=720 (right) and y=704 (below)
    // - Mixed visible (0 Tr) + invisible (3 Tr) frame at y=600 -> must stay visible!
    let stream = concat!(
        "BT /F1 12 Tf 0 Tr 1 0 0 1 72 720 Tm (Visible Title) Tj ET\n",
        "BT /F1 12 Tf 3 Tr 1 0 0 1 160 720 Tm (OCR Adjacent Right) Tj ET\n",
        "BT /F1 12 Tf 3 Tr 1 0 0 1 72 704 Tm (OCR Layer Below) Tj ET\n",
        "BT /F1 12 Tf 0 Tr 1 0 0 1 72 600 Tm (VisiblePart) Tj 3 Tr (HiddenTail) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open OCR pdf");

    // Interactive listing APIs exclude purely 3 Tr frames while keeping visible and mixed frames.
    let listed = session.list_text_nodes(0).expect("list_text_nodes");
    let reading = session
        .list_text_nodes_reading_order(0)
        .expect("list_text_nodes_reading_order");
    let details = session
        .list_text_node_details(0)
        .expect("list_text_node_details");

    assert_eq!(listed.len(), 2, "got {:?}", listed);
    assert_eq!(reading.len(), 2, "got {:?}", reading);
    assert_eq!(details.len(), 2, "got {:?}", details);
    assert!(listed.iter().all(|n| !n.text.contains("OCR")));
    assert!(listed.iter().any(|n| n.text == "Visible Title"));
    assert!(listed.iter().any(|n| n.text.contains("VisiblePart")));

    // Plain-text extraction still returns invisible 3 Tr OCR text in reading order.
    let extracted_page = session.extract_page_text(0).expect("extract_page_text");
    assert!(extracted_page.contains("Visible Title"));
    assert!(extracted_page.contains("OCR Adjacent Right"));
    assert!(extracted_page.contains("OCR Layer Below"));
    let extracted_all = session.extract_all_text().expect("extract_all_text");
    assert_eq!(extracted_all.len(), 1);
    assert!(extracted_all[0].contains("OCR Layer Below"));

    // Locate the invisible OCR frames directly in PageScene.
    let scene = session.ensure_page_scene(0).expect("scene");
    let mut all_frames = Vec::new();
    collect_all_scene_text_frames(&scene.root, &mut all_frames);
    let ocr_right = all_frames
        .iter()
        .find(|tf| tf.text == "OCR Adjacent Right")
        .expect("OCR right frame");
    assert!(ocr_right.is_invisible());
    let ocr_right_id = ocr_right.id.clone();
    let ocr_cx = ocr_right.bounds_pt.center_x();
    let ocr_cy = ocr_right.bounds_pt.center_y();

    // Hit testing over the invisible 3 Tr OCR frame returns None.
    assert!(
        scene.hit_test(ocr_cx, ocr_cy).is_none(),
        "hit_test must skip invisible 3 Tr frames"
    );

    // Direct promote_node on an invisible 3 Tr node ID is rejected.
    assert!(
        session.promote_node(0, &ocr_right_id).is_err(),
        "promote_node must reject invisible 3 Tr frames"
    );

    // Editing visible text to expand horizontally & vertically across the invisible 3 Tr frames
    // must NOT trigger false collision obstruction.
    let visible_id = listed
        .iter()
        .find(|n| n.text == "Visible Title")
        .unwrap()
        .id
        .clone();
    let _frame = session
        .replace_text(
            0,
            &visible_id,
            "Visible Title Expanded Across Right\nAnd Second Line Below".to_string(),
            0,
            None,
            1000,
        )
        .expect("Invisible 3 Tr frames must not obstruct visible text edits");
}
