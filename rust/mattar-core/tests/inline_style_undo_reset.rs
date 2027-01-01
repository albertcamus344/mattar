//! Regression tests for `PdfSession::reset_text_node` and inline style undo/redo replay.

use std::sync::Arc;

use mattar_core::display_list::{STYLE_BOLD, STYLE_ITALIC};
use mattar_core::scene::TextAlignment;
use mattar_core::{PdfSession, SaveMode};

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

use pdf_builder::{build_pdf, stream_obj};

fn build_single_line_pdf(content: &str) -> Vec<u8> {
    build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", content.as_bytes())),
        (
            5,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
        ),
    ])
}

fn build_multi_run_color_pdf() -> Vec<u8> {
    build_single_line_pdf(concat!(
        "BT\n",
        "/F1 12 Tf\n",
        "1 0 0 1 72 700 Tm\n",
        "0 0 0 rg\n",
        "(Black ) Tj\n",
        "0 0 1 rg\n",
        "(Blue) Tj\n",
        "ET\n",
    ))
}

#[test]
fn reset_text_node_restores_baseline_and_preserves_promoted_underlay_suppression() {
    let source = build_multi_run_color_pdf();
    let mut session = PdfSession::open(Arc::new(source.clone()), None).expect("open pdf");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    assert_eq!(nodes.len(), 1);
    let node_id = nodes[0].id.clone();

    session.promote_node(0, &node_id).expect("promote");
    session
        .replace_text(0, &node_id, "Black Edited Blue".to_string(), 17, None, 10)
        .expect("replace text");
    session
        .set_text_alignment(0, &node_id, TextAlignment::Center, 20)
        .expect("set alignment");
    session
        .apply_inline_style(
            0,
            &node_id,
            0,
            5,
            Some(true),
            None,
            Some(true),
            None,
            Some(0xFFFF_0000),
            None,
            None,
            None,
            None,
            None,
            30,
        )
        .expect("apply inline style");

    let frame = session
        .reset_text_node(0, &node_id, 40)
        .expect("reset text node");
    assert!(!frame.display_list_bytes.is_empty());

    let scene = session.get_page_scene(0).expect("scene cached");
    assert!(
        scene.promoted_node_ids.contains(&node_id),
        "reset_text_node must preserve promoted status for 3 Tr underlay suppression"
    );

    let node = scene.find_text_node(&node_id).expect("node exists");
    assert_eq!(node.text, *node.original_text);
    assert_eq!(node.runs, *node.original_runs);
    assert_eq!(*node.style_base_text, *node.original_text);
    assert_eq!(*node.style_base_runs, *node.original_runs);
    assert_eq!(node.alignment, node.original_alignment);
    assert!(!node.alignment_dirty);
    assert!(!node.leading_dirty);
    assert!(!node.has_effective_mutation());

    // Underlay scratch PDF must still suppress the promoted node with `3 Tr`.
    let previews = session
        .build_layer_preview_pdfs(0)
        .expect("build layer previews");
    let underlay_text = String::from_utf8_lossy(&previews.underlay_pdf);
    assert!(
        underlay_text.contains("3 Tr"),
        "underlay PDF must keep 3 Tr suppression after reset_text_node"
    );

    // Incremental save after resetting to baseline must contain zero phantom mutations.
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("compile save");
    assert_eq!(
        saved, source,
        "saving a reset-to-baseline node should produce byte-identical PDF"
    );
}

#[test]
fn partial_inline_style_undo_and_redo_clears_only_undone_range_in_layout_and_save() {
    let source = build_single_line_pdf(concat!(
        "BT\n",
        "/F1 12 Tf\n",
        "1 0 0 1 72 700 Tm\n",
        "(Alpha Beta) Tj\n",
        "ET\n",
    ));
    let mut session = PdfSession::open(Arc::new(source), None).expect("open pdf");
    let node_id = session.list_text_nodes(0).expect("list")[0].id.clone();

    session.promote_node(0, &node_id).expect("promote");
    // Step 1: Bold "Alpha" (0..5), Italic "Beta" (6..10).
    session
        .apply_inline_style(
            0,
            &node_id,
            0,
            5,
            Some(true),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            10,
        )
        .expect("bold Alpha");
    session
        .apply_inline_style(
            0,
            &node_id,
            6,
            10,
            None,
            Some(true),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            20,
        )
        .expect("italic Beta");

    // Step 2: Undo italic by resetting to baseline and replaying only bold on "Alpha".
    session.reset_text_node(0, &node_id, 30).expect("reset");
    session
        .apply_inline_style(
            0,
            &node_id,
            0,
            5,
            Some(true),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            31,
        )
        .expect("replay bold Alpha");

    let layout = session.get_layout(&node_id).expect("layout exists");
    let alpha_glyphs: Vec<_> = layout.glyphs.iter().filter(|g| g.char_index < 5).collect();
    let beta_glyphs: Vec<_> = layout
        .glyphs
        .iter()
        .filter(|g| g.char_index >= 6 && g.char_index < 10)
        .collect();
    assert!(!alpha_glyphs.is_empty());
    assert!(!beta_glyphs.is_empty());
    assert!(
        alpha_glyphs
            .iter()
            .all(|g| (g.style_flags & STYLE_BOLD) != 0 && (g.style_flags & STYLE_ITALIC) == 0)
    );
    assert!(
        beta_glyphs
            .iter()
            .all(|g| (g.style_flags & STYLE_BOLD) == 0 && (g.style_flags & STYLE_ITALIC) == 0)
    );

    // Verify compile_save output reflects only bold on "Alpha" and zero italic on "Beta".
    let saved_after_undo = session
        .compile_save(SaveMode::Incremental)
        .expect("compile save after undo");
    let mut reopened = PdfSession::open(Arc::new(saved_after_undo), None).expect("reopen saved");
    let reopened_scene = reopened.ensure_page_scene(0).expect("scene");
    let reopened_id = reopened.list_text_nodes(0).expect("list")[0].id.clone();
    let reopened_node = reopened_scene
        .find_text_node(&reopened_id)
        .expect("reopened node");
    assert_eq!(reopened_node.text, "Alpha Beta");
    let alpha_run = reopened_node
        .runs
        .iter()
        .find(|r| r.start_char == 0 && r.end_char >= 5)
        .expect("Alpha run");
    let beta_run = reopened_node
        .runs
        .iter()
        .find(|r| r.start_char <= 6 && r.end_char >= 10)
        .expect("Beta run");
    assert!(alpha_run.is_bold, "Alpha should remain bold in saved PDF");
    assert!(
        !beta_run.is_italic,
        "Beta must not remain italic in saved PDF after undo"
    );

    // Step 3: Redo italic on "Beta" via normal prefix-append path (no reset).
    session
        .apply_inline_style(
            0,
            &node_id,
            6,
            10,
            None,
            Some(true),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            40,
        )
        .expect("redo italic Beta");
    let redo_layout = session.get_layout(&node_id).expect("redo layout");
    assert!(
        redo_layout
            .glyphs
            .iter()
            .filter(|g| g.char_index < 5)
            .all(|g| (g.style_flags & STYLE_BOLD) != 0 && (g.style_flags & STYLE_ITALIC) == 0)
    );
    assert!(
        redo_layout
            .glyphs
            .iter()
            .filter(|g| g.char_index >= 6 && g.char_index < 10)
            .all(|g| (g.style_flags & STYLE_BOLD) == 0 && (g.style_flags & STYLE_ITALIC) != 0)
    );
}

#[test]
fn undo_final_inline_style_on_multi_run_paragraph_restores_original_colors() {
    let source = build_multi_run_color_pdf();
    let mut session = PdfSession::open(Arc::new(source), None).expect("open pdf");
    let node_id = session.list_text_nodes(0).expect("list")[0].id.clone();

    session.promote_node(0, &node_id).expect("promote");
    session
        .apply_inline_style(
            0,
            &node_id,
            6,
            10,
            None,
            None,
            None,
            None,
            Some(0xFFFF_0000),
            None,
            None,
            None,
            None,
            None,
            10,
        )
        .expect("apply red to Blue");

    // Undo the only inline style: reset to baseline and do not send any block-level style overwrite.
    session.reset_text_node(0, &node_id, 20).expect("reset");

    let layout = session.get_layout(&node_id).expect("layout");
    let black_glyphs: Vec<_> = layout.glyphs.iter().filter(|g| g.char_index < 5).collect();
    let blue_glyphs: Vec<_> = layout
        .glyphs
        .iter()
        .filter(|g| g.char_index >= 6 && g.char_index < 10)
        .collect();
    assert!(!black_glyphs.is_empty());
    assert!(!blue_glyphs.is_empty());
    assert!(black_glyphs.iter().all(|g| g.color_argb == 0xFF00_0000));
    assert!(blue_glyphs.iter().all(|g| g.color_argb == 0xFF00_00FF));

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("compile save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let reopened_scene = reopened.ensure_page_scene(0).expect("scene");
    let reopened_id = reopened.list_text_nodes(0).expect("list")[0].id.clone();
    let reopened_node = reopened_scene
        .find_text_node(&reopened_id)
        .expect("reopened node");
    assert_eq!(reopened_node.runs.len(), 2);
    assert_eq!(reopened_node.runs[0].color_argb, 0xFF00_0000);
    assert_eq!(reopened_node.runs[1].color_argb, 0xFF00_00FF);
}
