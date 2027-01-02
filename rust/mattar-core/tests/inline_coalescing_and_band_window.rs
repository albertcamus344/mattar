//! Regression tests for inline text-operator coalescing fidelity and perp-bounded baseline-band
//! clustering.

use std::sync::Arc;

use mattar_core::scene::{GroupNode, PageScene, SceneNode, ShowOpKind, TextFrameNode};
use mattar_core::{PdfSession, SaveMode};

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

fn build_single_page_pdf(stream: &[u8]) -> Vec<u8> {
    pdf_builder::build_single_page_helvetica_pdf(stream, 612.0, 792.0, true, true)
}

fn collect_text_frames<'a>(group: &'a GroupNode, out: &mut Vec<&'a TextFrameNode>) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) => out.push(tf),
            SceneNode::Group(sub) => collect_text_frames(sub, out),
            _ => {}
        }
    }
}

fn all_text_frames(scene: &PageScene) -> Vec<&TextFrameNode> {
    let mut frames = Vec::new();
    collect_text_frames(&scene.root, &mut frames);
    frames
}

#[test]
fn coalesced_inline_ops_preserve_spans_bt_span_tokens_direct_show_and_splice() {
    // Per-character direct `Tj`/`TJ` operators inside one `BT..ET`, followed by a `Td`-positioned
    // continuation on the same baseline, plus a second line in the same `BT..ET` to verify
    // `has_following_direct_show` and `bt_span` patching at `ET`.
    let stream = concat!(
        "BT\n",
        "/F1 12 Tf\n",
        "72 700 Td\n",
        "(H) Tj\n",
        "(e) Tj\n",
        "[(l) -10 (l)] TJ\n",
        "(o) Tj\n",
        "0 -20 Td\n",
        "(W) Tj\n",
        "(o) Tj\n",
        "(r) Tj\n",
        "(l) Tj\n",
        "(d) Tj\n",
        "ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open pdf");
    let _ = session.list_text_nodes(0).expect("list page 0");
    let scene = session.ensure_page_scene(0).expect("scene 0");
    let frames = all_text_frames(&scene);

    let hello_frame = frames
        .iter()
        .find(|tf| tf.text.contains("Hello"))
        .expect("Hello frame");

    // Verify exact `op_spans` byte ranges and `bt_span` patching.
    let expected_bt_span = (0, stream.trim_end().len());
    assert!(
        hello_frame.op_spans.len() >= 4,
        "expected all 4 Hello op_spans preserved, got {}",
        hello_frame.op_spans.len()
    );
    for (idx, sp) in hello_frame.op_spans.iter().enumerate() {
        assert_eq!(
            sp.bt_span,
            Some(expected_bt_span),
            "op_span {idx} must have exact bt_span patched at ET"
        );
        let slice = &stream[sp.span.0..sp.span.1];
        assert!(
            slice.ends_with("Tj") || slice.ends_with("TJ"),
            "op_span {idx} slice should end with show op, got {slice:?}"
        );
    }

    // First 3 ops of "Hello" are directly followed by another show op without Td/Tm;
    // the 4th op ("o") is followed by `0 -20 Td`, so its `has_following_direct_show` must be false.
    assert!(hello_frame.op_spans[0].has_following_direct_show);
    assert!(hello_frame.op_spans[1].has_following_direct_show);
    assert!(hello_frame.op_spans[2].has_following_direct_show);
    assert!(!hello_frame.op_spans[3].has_following_direct_show);
    assert_eq!(hello_frame.op_spans[2].show_op_kind, ShowOpKind::TJ);

    // Verify `original_tokens` char_index and op_span_index continuity for "Hello".
    let hello_tokens: Vec<_> = hello_frame.original_tokens.iter().take(5).collect();
    assert_eq!(hello_tokens[0].text, "H");
    assert_eq!(hello_tokens[0].char_index, 0);
    assert_eq!(hello_tokens[0].op_span_index, 0);
    assert_eq!(hello_tokens[1].text, "e");
    assert_eq!(hello_tokens[1].char_index, 1);
    assert_eq!(hello_tokens[1].op_span_index, 1);
    assert_eq!(hello_tokens[2].text, "l");
    assert_eq!(hello_tokens[2].char_index, 2);
    assert_eq!(hello_tokens[2].op_span_index, 2);
    assert_eq!(hello_tokens[3].text, "l");
    assert_eq!(hello_tokens[3].char_index, 3);
    assert_eq!(hello_tokens[3].op_span_index, 2);
    assert_eq!(hello_tokens[4].text, "o");
    assert_eq!(hello_tokens[4].char_index, 4);
    assert_eq!(hello_tokens[4].op_span_index, 3);

    // Edit and save to verify lossless splicing of coalesced op_spans.
    let target_id = hello_frame.id.clone();
    let new_text = hello_frame.text.replacen("Hello", "Hi", 1);
    session.promote_node(0, &target_id).expect("promote frame");
    session
        .replace_text(0, &target_id, new_text.clone(), new_text.len(), None, 1000)
        .expect("edit coalesced frame");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save edited pdf");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved pdf");
    let _ = reopened.list_text_nodes(0).expect("list reopened page 0");
    let reopened_scene = reopened.ensure_page_scene(0).expect("reopened scene 0");
    let reopened_text: String = all_text_frames(&reopened_scene)
        .iter()
        .map(|tf| tf.text.as_str())
        .collect::<Vec<_>>()
        .join("\n");
    assert!(
        reopened_text.contains("Hi") && reopened_text.contains("World"),
        "expected edited text preserved on reopen, got:\n{reopened_text}"
    );
}

#[test]
fn incompatible_inline_ops_preserve_distinct_styles_render_modes_and_mcids() {
    let stream = concat!(
        "BT\n",
        "/P << /MCID 1 >> BDC\n",
        "1 0 0 rg\n",
        "/F1 12 Tf\n",
        "72 700 Td\n",
        "(R) Tj (e) Tj (d) Tj\n",
        "0 0 1 rg\n",
        "(B) Tj (l) Tj (u) Tj (e) Tj\n",
        "2 Tr\n",
        "(F) Tj (a) Tj (u) Tj (x) Tj\n",
        "0 Tr\n",
        "/F2 12 Tf\n",
        "(B) Tj (o) Tj (l) Tj (d) Tj\n",
        "EMC\n",
        "/Span << /MCID 2 >> BDC\n",
        "/F1 12 Tf\n",
        "(M) Tj (2) Tj\n",
        "EMC\n",
        "ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open pdf");
    let _ = session.list_text_nodes(0).expect("list page 0");
    let scene = session.ensure_page_scene(0).expect("scene 0");
    let frames = all_text_frames(&scene);

    let line = frames
        .iter()
        .find(|tf| tf.text.contains("RedBlueFauxBoldM2"))
        .expect("combined line");
    assert_eq!(line.op_spans.len(), 17, "all 17 op_spans must be preserved");

    // Verify red, blue, faux-bold (render_mode 2), bold font, and normal font runs are distinct.
    assert!(
        line.runs.len() >= 4,
        "expected distinct styled runs for color/render-mode/font changes, got {:?}",
        line.runs
    );
    assert_eq!(line.runs[0].color_argb, 0xFFFF0000);
    assert_eq!(line.runs[1].color_argb, 0xFF0000FF);
    assert_eq!(
        line.runs[2].graphics.as_ref().map(|g| g.render_mode),
        Some(2)
    );
    assert!(line.runs[3].is_bold);
}

#[test]
fn bounded_band_clustering_handles_many_bands_superscripts_dividers_and_clip_walls() {
    let mut stream = String::new();

    // Draw a vertical divider at x = 300 spanning the full page height.
    stream.push_str("q 0.5 w 300 50 m 300 760 l S Q\n");

    // Emit 50 vertically stacked baseline bands across two columns separated by the divider,
    // plus a superscript on band 25 and a whitespace bridge on band 10.
    for row in 0..50 {
        let y = 740.0 - (row as f32) * 13.0;
        stream.push_str(&format!(
            "BT /F1 10 Tf 1 0 0 1 72 {y:.1} Tm (Row{row:02}) Tj 1 0 0 1 110 {y:.1} Tm (Left) Tj ET\n"
        ));
        if row == 10 {
            // Explicit whitespace-only bridge fragment between Left and Bridged.
            stream.push_str(&format!(
                "BT /F1 10 Tf 1 0 0 1 129 {y:.1} Tm ( ) Tj 1 0 0 1 133 {y:.1} Tm (Bridged) Tj ET\n"
            ));
        }
        if row == 25 {
            // Superscript "2" slightly above the baseline of band 25, immediately after "Left".
            let sup_y = y + 3.5;
            stream.push_str(&format!(
                "BT /F1 6 Tf 1 0 0 1 128 {sup_y:.1} Tm (2) Tj ET\n"
            ));
        }
        // Right column text on the exact same baseline, separated by the vertical divider at x=300.
        stream.push_str(&format!(
            "BT /F1 10 Tf 1 0 0 1 312 {y:.1} Tm (Right{row:02}) Tj ET\n"
        ));
    }

    // Add two clipped table cells on the same baseline (y = 75.0) that must NOT merge across
    // their narrow clip walls.
    stream.push_str(concat!(
        "q 70 65 80 20 re W n BT /F1 10 Tf 1 0 0 1 72 72 Tm (CellA) Tj ET Q\n",
        "q 152 65 80 20 re W n BT /F1 10 Tf 1 0 0 1 154 72 Tm (CellB) Tj ET Q\n",
    ));

    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open multi-band pdf");
    let _ = session.list_text_nodes(0).expect("list page 0");
    let scene = session.ensure_page_scene(0).expect("scene 0");
    let frames = all_text_frames(&scene);

    let all_texts: Vec<&str> = frames.iter().map(|tf| tf.text.as_str()).collect();

    // 1. Superscript "2" must be absorbed into Row25's Left line, not orphaned or absorbed into Row24/26.
    assert!(
        all_texts
            .iter()
            .any(|t| t.contains("Row25") && t.contains("Left") && t.contains('2')),
        "expected superscript '2' absorbed into Row25 line; texts={all_texts:?}"
    );

    // 2. Whitespace bridge on Row10 must join "Left" and "Bridged".
    assert!(
        all_texts
            .iter()
            .any(|t| t.contains("Row10") && t.contains("Left") && t.contains("Bridged")),
        "expected Row10 whitespace bridge to join Left and Bridged; texts={all_texts:?}"
    );

    // 3. Vertical divider at x=300 must block every Left column line from merging with Right column.
    assert!(
        !all_texts
            .iter()
            .any(|t| t.contains("Left") && t.contains("Right")),
        "vertical divider must prevent Left and Right columns from merging; texts={all_texts:?}"
    );

    // 4. Clip walls must block CellA and CellB from merging.
    assert!(
        !all_texts
            .iter()
            .any(|t| t.contains("CellA") && t.contains("CellB")),
        "clip-path walls must prevent CellA and CellB from merging; texts={all_texts:?}"
    );
}

#[test]
fn inline_glyph_storage_and_shared_arc_font_keys() {
    let stream = concat!(
        "BT\n",
        "/F1 12 Tf\n",
        "72 720 Td\n",
        "(Alpha) Tj\n",
        "( ) Tj\n",
        "[(Be) -20 (ta)] TJ\n",
        "0 -20 Td\n",
        "/F2 12 Tf\n",
        "(Gamma) Tj\n",
        "0 -20 Td\n",
        "/F1 12 Tf\n",
        "(Delta) Tj\n",
        "ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open pdf");
    let _ = session.list_text_nodes(0).expect("list page 0");
    let scene = session.ensure_page_scene(0).expect("scene 0");
    let frames = all_text_frames(&scene);
    assert!(!frames.is_empty());

    let mut canonical_f1: Option<Arc<str>> = None;
    let mut canonical_f2: Option<Arc<str>> = None;
    let mut checked_tokens = 0usize;

    for tf in &frames {
        assert!(
            tf.id.starts_with("p0_text_"),
            "deferred id formatting must preserve p0_text_<seq> format, got {}",
            tf.id
        );
        for tok in tf.original_tokens.iter() {
            assert!(
                tok.raw_bytes.is_inline(),
                "1-4 byte PDF character code must stay inline for {:?}",
                tok.text
            );
            assert!(
                tok.text.is_inline(),
                "standard glyph text must stay inline for {:?}",
                tok.text
            );
            checked_tokens += 1;
        }
        fn check_shared(key: &Arc<str>, f1: &mut Option<Arc<str>>, f2: &mut Option<Arc<str>>) {
            match key.as_ref() {
                "F1" => {
                    if let Some(prev) = f1.as_ref() {
                        assert!(
                            Arc::ptr_eq(prev, key),
                            "F1 font_key must share the same Arc<str> allocation"
                        );
                    } else {
                        *f1 = Some(Arc::clone(key));
                    }
                }
                "F2" => {
                    if let Some(prev) = f2.as_ref() {
                        assert!(
                            Arc::ptr_eq(prev, key),
                            "F2 font_key must share the same Arc<str> allocation"
                        );
                    } else {
                        *f2 = Some(Arc::clone(key));
                    }
                }
                _ => {}
            }
        }

        check_shared(
            &tf.text_state_after.font_key,
            &mut canonical_f1,
            &mut canonical_f2,
        );
        for run in &tf.runs {
            check_shared(&run.font_key, &mut canonical_f1, &mut canonical_f2);
        }
        for op in tf.op_spans.iter() {
            check_shared(
                &op.text_state_after.font_key,
                &mut canonical_f1,
                &mut canonical_f2,
            );
        }
    }

    assert!(checked_tokens >= 18, "expected parsed glyph tokens");
    assert!(canonical_f1.is_some(), "expected shared F1 Arc<str>");
    assert!(canonical_f2.is_some(), "expected shared F2 Arc<str>");
}
