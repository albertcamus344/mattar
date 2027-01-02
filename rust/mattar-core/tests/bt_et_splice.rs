//! Regression tests for keeping text splices inside `BT..ET` using `Tm` and deferred graphics.
//!
//! Verifies:
//! 1. Editing and flow-shifting text inside `BT /P << /MCID 0 >> BDC ... Tj EMC ET` emits
//!    zero `ET`/`BT` inside `BDC..EMC` and zero `q`/`Q`/`cm`/path operators inside `BT..ET`.
//! 2. Moving and scaling a multi-color `TextFrameNode` applies both scale and translation in `Tm`,
//!    emits each span's preserved `PdfPaint`, and restores original paint for untouched siblings.
//! 3. Moving a `TextFrameNode` with `'` and `"` show operators produces exact visual baselines
//!    without an extra downward leading shift.
//! 4. Editing text with highlights and underlines inside a tagged `BT..ET` emits highlight paths
//!    before `BT` and underline strokes after `ET` without splitting `BDC..EMC`.

use std::sync::Arc;

use mattar_core::pdf::cos::PdfDocumentReader;
use mattar_core::scene::{GroupNode, PageScene, SceneNode, TextFrameNode};
use mattar_core::{PdfSession, SaveMode};

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

fn build_pdf(content: &str) -> Vec<u8> {
    pdf_builder::build_single_page_helvetica_pdf(content.as_bytes(), 612.0, 792.0, false, true)
}

fn read_page_stream(pdf: &[u8]) -> Vec<u8> {
    let reader = PdfDocumentReader::parse(pdf).expect("parse pdf");
    let slice = reader.pdf_slice(pdf);
    let page = reader.page(slice, 0).expect("page 0");
    reader
        .read_page_content_bytes(slice, page)
        .expect("read content bytes")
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

/// Tokenizes a PDF content stream into `(operator_name, numeric_or_raw_operands)` pairs.
fn parse_stream_ops(stream: &[u8]) -> Vec<(String, Vec<String>)> {
    let mut ops = Vec::new();
    let mut operands: Vec<String> = Vec::new();
    let mut i = 0usize;
    let n = stream.len();

    while i < n {
        while i < n && stream[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= n {
            break;
        }
        match stream[i] {
            b'%' => {
                while i < n && stream[i] != b'\n' && stream[i] != b'\r' {
                    i += 1;
                }
            }
            b'(' => {
                let start = i;
                i += 1;
                let mut depth = 1usize;
                while i < n && depth > 0 {
                    if stream[i] == b'\\' {
                        i = (i + 2).min(n);
                    } else if stream[i] == b'(' {
                        depth += 1;
                        i += 1;
                    } else if stream[i] == b')' {
                        depth -= 1;
                        i += 1;
                    } else {
                        i += 1;
                    }
                }
                operands.push(String::from_utf8_lossy(&stream[start..i]).into_owned());
            }
            b'<' if i + 1 < n && stream[i + 1] == b'<' => {
                let start = i;
                i += 2;
                let mut depth = 1usize;
                while i + 1 < n && depth > 0 {
                    if stream[i] == b'<' && stream[i + 1] == b'<' {
                        depth += 1;
                        i += 2;
                    } else if stream[i] == b'>' && stream[i + 1] == b'>' {
                        depth -= 1;
                        i += 2;
                    } else {
                        i += 1;
                    }
                }
                operands.push(String::from_utf8_lossy(&stream[start..i]).into_owned());
            }
            b'<' => {
                let start = i;
                i += 1;
                while i < n && stream[i] != b'>' {
                    i += 1;
                }
                if i < n {
                    i += 1;
                }
                operands.push(String::from_utf8_lossy(&stream[start..i]).into_owned());
            }
            b'[' => {
                let start = i;
                i += 1;
                let mut depth = 1usize;
                while i < n && depth > 0 {
                    match stream[i] {
                        b'(' => {
                            i += 1;
                            let mut pdepth = 1usize;
                            while i < n && pdepth > 0 {
                                if stream[i] == b'\\' {
                                    i = (i + 2).min(n);
                                } else if stream[i] == b'(' {
                                    pdepth += 1;
                                    i += 1;
                                } else if stream[i] == b')' {
                                    pdepth -= 1;
                                    i += 1;
                                } else {
                                    i += 1;
                                }
                            }
                        }
                        b'[' => {
                            depth += 1;
                            i += 1;
                        }
                        b']' => {
                            depth -= 1;
                            i += 1;
                        }
                        _ => i += 1,
                    }
                }
                operands.push(String::from_utf8_lossy(&stream[start..i]).into_owned());
            }
            b'/' => {
                let start = i;
                i += 1;
                while i < n
                    && !stream[i].is_ascii_whitespace()
                    && !matches!(
                        stream[i],
                        b'(' | b')' | b'<' | b'>' | b'[' | b']' | b'{' | b'}' | b'/' | b'%'
                    )
                {
                    i += 1;
                }
                operands.push(String::from_utf8_lossy(&stream[start..i]).into_owned());
            }
            b if b.is_ascii_digit() || matches!(b, b'+' | b'-' | b'.') => {
                let start = i;
                i += 1;
                while i < n
                    && !stream[i].is_ascii_whitespace()
                    && !matches!(
                        stream[i],
                        b'(' | b')' | b'<' | b'>' | b'[' | b']' | b'{' | b'}' | b'/' | b'%'
                    )
                {
                    i += 1;
                }
                operands.push(String::from_utf8_lossy(&stream[start..i]).into_owned());
            }
            b if b.is_ascii_alphabetic() || matches!(b, b'\'' | b'"' | b'*') => {
                let start = i;
                while i < n
                    && !stream[i].is_ascii_whitespace()
                    && !matches!(
                        stream[i],
                        b'(' | b')' | b'<' | b'>' | b'[' | b']' | b'{' | b'}' | b'/' | b'%'
                    )
                {
                    i += 1;
                }
                let op = String::from_utf8_lossy(&stream[start..i]).into_owned();
                if matches!(op.as_str(), "true" | "false" | "null") {
                    operands.push(op);
                } else {
                    ops.push((op, std::mem::take(&mut operands)));
                }
            }
            _ => {
                i += 1;
            }
        }
    }
    ops
}

/// Asserts ISO 32000-1 Table 9 & §14.6.1 invariants on a PDF content stream:
/// - No nested `BT` inside `BT..ET`, and every `BT` is closed by `ET`.
/// - No `q`, `Q`, `cm`, or path construction/painting operators inside `BT..ET`.
/// - Every `BDC`/`BMC` opened inside `BT..ET` closes before `ET` (no `ET`/`BT` inside `BDC..EMC`).
fn assert_valid_bt_et_and_bdc_nesting(stream: &[u8]) {
    let text = String::from_utf8_lossy(stream);
    let ops = parse_stream_ops(stream);
    let mut in_bt = false;
    let mut bdc_depth_total: usize = 0;
    let mut bdc_depth_at_bt_open: usize = 0;

    for (idx, (op, _)) in ops.iter().enumerate() {
        match op.as_str() {
            "BT" => {
                assert!(
                    !in_bt,
                    "Nested BT at op #{idx} inside already-open BT..ET:\n{text}"
                );
                in_bt = true;
                bdc_depth_at_bt_open = bdc_depth_total;
            }
            "ET" => {
                assert!(in_bt, "Unmatched ET at op #{idx}:\n{text}");
                assert_eq!(
                    bdc_depth_total, bdc_depth_at_bt_open,
                    "ET at op #{idx} emitted inside unclosed BDC/BMC block (depth {bdc_depth_total} != {bdc_depth_at_bt_open}):\n{text}"
                );
                in_bt = false;
            }
            "BDC" | "BMC" => {
                bdc_depth_total += 1;
            }
            "EMC" => {
                assert!(bdc_depth_total > 0, "Unmatched EMC at op #{idx}:\n{text}");
                if in_bt {
                    assert!(
                        bdc_depth_total > bdc_depth_at_bt_open,
                        "EMC at op #{idx} inside BT..ET closed a BDC/BMC opened before BT:\n{text}"
                    );
                }
                bdc_depth_total -= 1;
            }
            "q" | "Q" | "cm" | "m" | "l" | "c" | "v" | "y" | "h" | "re" | "S" | "s" | "f" | "F"
            | "f*" | "B" | "B*" | "b" | "b*" | "n" => {
                assert!(
                    !in_bt,
                    "Illegal operator {op:?} at op #{idx} inside BT..ET:\n{text}"
                );
            }
            _ => {}
        }
    }
    assert!(!in_bt, "Unclosed BT at end of stream:\n{text}");
    assert_eq!(
        bdc_depth_total, 0,
        "Unclosed BDC/BMC at end of stream (depth {bdc_depth_total}):\n{text}"
    );
}

#[test]
fn tagged_pdf_edit_and_flow_shift_preserve_bdc_and_bt_et_nesting() {
    // Two tagged paragraphs inside a shared BT..ET block.
    // Growing paragraph 1 triggers collision-gated downward flow shift on paragraph 2.
    let content = concat!(
        "BT\n",
        "/F1 12 Tf\n",
        "14 TL\n",
        "0 0 0 rg\n",
        "1 0 0 1 72 700 Tm\n",
        "/P << /MCID 0 >> BDC\n",
        "(First tagged line) Tj\n",
        "EMC\n",
        "1 0 0 1 72 676 Tm\n",
        "/P << /MCID 1 >> BDC\n",
        "(Second tagged sibling) Tj\n",
        "EMC\n",
        "ET\n"
    );
    let pdf = build_pdf(content);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open tagged pdf");

    // Verify parser recorded bt_span and marked_content_depth on each TextOpSpan.
    let initial_scene = session.ensure_page_scene(0).expect("scene");
    let frames = all_text_frames(&initial_scene);
    assert_eq!(frames.len(), 2, "expected 2 tagged text frames");
    for frame in &frames {
        let op = frame.op_spans.first().expect("op_span");
        assert!(
            op.bt_span.is_some(),
            "parser must record enclosing BT..ET byte boundaries on TextOpSpan"
        );
        assert_eq!(
            op.marked_content_depth, 1,
            "parser must record BDC nesting depth on TextOpSpan"
        );
    }

    let p1 = session
        .list_text_nodes(0)
        .unwrap()
        .into_iter()
        .find(|n| n.text.contains("First tagged"))
        .expect("find p1");
    let p2_orig_top = session
        .list_text_nodes(0)
        .unwrap()
        .into_iter()
        .find(|n| n.text.contains("Second tagged"))
        .expect("find p2")
        .top_pt;

    // Grow p1 across multiple lines so p2 is shifted downward via ShiftText.
    let expanded = "First tagged line\nLine two added\nLine three added";
    session.promote_node(0, &p1.id).expect("promote p1");
    session
        .replace_text(0, &p1.id, expanded.to_string(), expanded.len(), None, 1000)
        .expect("expand p1");

    let p2_live_top = session
        .list_text_nodes(0)
        .unwrap()
        .into_iter()
        .find(|n| n.text.contains("Second tagged"))
        .expect("find p2 live")
        .top_pt;
    assert!(
        p2_live_top > p2_orig_top + 10.0,
        "p2 should be pushed downward (orig={p2_orig_top}, live={p2_live_top})"
    );

    // Check underlay preview stream (uses UnderlaySuppression::ShiftText).
    let previews = session
        .build_layer_preview_pdfs(0)
        .expect("build layer previews");
    let underlay_stream = read_page_stream(&previews.underlay_pdf);
    assert_valid_bt_et_and_bdc_nesting(&underlay_stream);

    // Check compiled saved PDF (uses StreamEdit::ReplaceText + StreamEdit::ShiftText).
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("compile_save");
    let saved_stream = read_page_stream(&saved);
    assert_valid_bt_et_and_bdc_nesting(&saved_stream);

    // Verify reopened positions and text.
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let reopened_nodes = reopened.list_text_nodes(0).expect("list reopened");
    let p2_reopened = reopened_nodes
        .iter()
        .find(|n| n.text.contains("Second tagged"))
        .expect("find p2 reopened");
    assert!(
        (p2_reopened.top_pt - p2_live_top).abs() <= 0.5,
        "shifted tagged sibling top ({}) must match live top ({p2_live_top})",
        p2_reopened.top_pt
    );
}

#[test]
fn move_and_scale_multicolor_text_frame_preserves_scale_paints_and_sibling_color() {
    // One line composed of two differently colored spans (red + blue), followed by an
    // untouched black sibling inside the same BT..ET block.
    let content = concat!(
        "BT\n",
        "/F1 12 Tf\n",
        "1 0 0 1 72 700 Tm\n",
        "1 0 0 rg\n",
        "(Red ) Tj\n",
        "0 0 1 rg\n",
        "(Blue) Tj\n",
        "0 0 0 rg\n",
        "1 0 0 1 72 640 Tm\n",
        "(Sibling) Tj\n",
        "ET\n"
    );
    let pdf = build_pdf(content);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open multicolor pdf");

    let target = session
        .list_text_nodes(0)
        .unwrap()
        .into_iter()
        .find(|n| n.text.contains("Red") && n.text.contains("Blue"))
        .expect("find multicolor line");
    let orig_left = target.left_pt;
    let orig_top = target.top_pt;
    let orig_width = target.right_pt - target.left_pt;

    // Move (+30, +40) and scale (1.5x, 2.0x) without promoting/reshaping.
    session
        .transform_node(0, &target.id, 30.0, 40.0, 1.5, 2.0, 1000)
        .expect("transform_node");

    // Verify TextFrameNode persisted scale_x and scale_y into transform.a and transform.d.
    let scene_after = session.ensure_page_scene(0).expect("scene after transform");
    let tf = all_text_frames(&scene_after)
        .into_iter()
        .find(|n| n.id == target.id)
        .expect("find transformed tf");
    assert!(
        (tf.transform.a - 1.5).abs() < 1e-4,
        "transform.a={}",
        tf.transform.a
    );
    assert!(
        (tf.transform.d - 2.0).abs() < 1e-4,
        "transform.d={}",
        tf.transform.d
    );

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("compile_save");
    let saved_stream = read_page_stream(&saved);
    assert_valid_bt_et_and_bdc_nesting(&saved_stream);

    let stream_text = String::from_utf8_lossy(&saved_stream);
    assert!(
        stream_text.contains("1 0 0 rg"),
        "compiled stream must emit first span's preserved red PdfPaint:\n{stream_text}"
    );
    assert!(
        stream_text.contains("0 0 1 rg"),
        "compiled stream must emit second span's preserved blue PdfPaint:\n{stream_text}"
    );

    // Verify Tm operators in compiled stream carry the (1.5, 2.0) scale factors.
    let ops = parse_stream_ops(&saved_stream);
    let has_scaled_tm = ops.iter().any(|(op, args)| {
        if op != "Tm" || args.len() < 6 {
            return false;
        }
        let a = args[args.len() - 6].parse::<f32>().unwrap_or(0.0);
        let d = args[args.len() - 3].parse::<f32>().unwrap_or(0.0);
        (a - 1.5).abs() < 1e-3 && (d - 2.0).abs() < 1e-3
    });
    assert!(
        has_scaled_tm,
        "compiled stream must apply scale (1.5, 2.0) in Tm:\n{stream_text}"
    );

    // Reopen and verify bounds, per-span colors, and untouched sibling color.
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let reopened_scene = reopened.ensure_page_scene(0).expect("reopened scene");
    let reopened_frames = all_text_frames(&reopened_scene);

    let moved = reopened_frames
        .iter()
        .find(|n| n.text.contains("Red") && n.text.contains("Blue"))
        .expect("find moved multicolor line");
    assert!(
        (moved.bounds_pt.left - (orig_left + 30.0)).abs() <= 2.0,
        "moved left ({}) expected ~{}",
        moved.bounds_pt.left,
        orig_left + 30.0
    );
    assert!(
        (moved.bounds_pt.top - (orig_top + 40.0)).abs() <= 2.0,
        "moved top ({}) expected ~{}",
        moved.bounds_pt.top,
        orig_top + 40.0
    );
    assert!(
        (moved.bounds_pt.width() - orig_width * 1.5).abs() <= 3.0,
        "scaled width ({}) expected ~{}",
        moved.bounds_pt.width(),
        orig_width * 1.5
    );
    let has_red = moved.runs.iter().any(|r| r.color_argb == 0xFFFF_0000);
    let has_blue = moved.runs.iter().any(|r| r.color_argb == 0xFF00_00FF);
    assert!(
        has_red && has_blue,
        "both red and blue runs must survive: {:?}",
        moved.runs
    );

    let sibling = reopened_frames
        .iter()
        .find(|n| n.text.contains("Sibling"))
        .expect("find sibling");
    assert_eq!(
        sibling.runs[0].color_argb, 0xFF00_0000,
        "untouched sibling must retain original black color"
    );
}

#[test]
fn move_quote_and_double_quote_text_frames_without_extra_leading_shift() {
    let content = concat!(
        "BT\n",
        "/F1 12 Tf\n",
        "18 TL\n",
        "1 0 0 1 72 700 Tm\n",
        "(Quote line one) '\n",
        "1 0 0 1 72 600 Tm\n",
        "1 0.5 (Double quote line two) \"\n",
        "ET\n"
    );
    let pdf = build_pdf(content);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open quote pdf");

    let nodes = session.list_text_nodes(0).expect("list nodes");
    let q1 = nodes
        .iter()
        .find(|n| n.text.contains("Quote line one"))
        .expect("find quote line")
        .clone();
    let q2 = nodes
        .iter()
        .find(|n| n.text.contains("Double quote line two"))
        .expect("find double-quote line")
        .clone();
    assert_ne!(q1.id, q2.id, "quote lines should be distinct text frames");

    // Move both quote lines by (+20, +10) without reshaping.
    session
        .transform_node(0, &q1.id, 20.0, 10.0, 1.0, 1.0, 1000)
        .expect("move q1");
    session
        .transform_node(0, &q2.id, 20.0, 10.0, 1.0, 1.0, 1001)
        .expect("move q2");

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("compile_save");
    let saved_stream = read_page_stream(&saved);
    assert_valid_bt_et_and_bdc_nesting(&saved_stream);

    // Reopen and verify baselines moved by exactly (+20, +10) with NO extra +18pt leading shift!
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let reopened_nodes = reopened.list_text_nodes(0).expect("list reopened");
    let q1_after = reopened_nodes
        .iter()
        .find(|n| n.text.contains("Quote line one"))
        .expect("find q1 after");
    let q2_after = reopened_nodes
        .iter()
        .find(|n| n.text.contains("Double quote line two"))
        .expect("find q2 after");

    assert!(
        (q1_after.left_pt - (q1.left_pt + 20.0)).abs() <= 0.5,
        "q1 left drift: orig={}, after={}",
        q1.left_pt,
        q1_after.left_pt
    );
    assert!(
        (q1_after.top_pt - (q1.top_pt + 10.0)).abs() <= 0.5,
        "q1 top drift (extra leading shift?): orig={}, expected={}, after={}",
        q1.top_pt,
        q1.top_pt + 10.0,
        q1_after.top_pt
    );
    assert!(
        (q2_after.left_pt - (q2.left_pt + 20.0)).abs() <= 0.5,
        "q2 left drift: orig={}, after={}",
        q2.left_pt,
        q2_after.left_pt
    );
    assert!(
        (q2_after.top_pt - (q2.top_pt + 10.0)).abs() <= 0.5,
        "q2 top drift (extra leading shift?): orig={}, expected={}, after={}",
        q2.top_pt,
        q2.top_pt + 10.0,
        q2_after.top_pt
    );
}

#[test]
fn tagged_pdf_edit_with_highlight_and_underline_defers_graphics_outside_bt_et() {
    // Tagged text inside a scaled non-identity CTM and BT..ET with an untouched sibling after it.
    let content = concat!(
        "q\n",
        "0.5 0 0 0.5 0 0 cm\n",
        "BT\n",
        "/F1 24 Tf\n",
        "0 0 0 rg\n",
        "1 0 0 1 144 1400 Tm\n",
        "/P << /MCID 0 >> BDC\n",
        "(Tagged target) Tj\n",
        "EMC\n",
        "1 0 0 1 144 1320 Tm\n",
        "/P << /MCID 1 >> BDC\n",
        "(Untouched sibling) Tj\n",
        "EMC\n",
        "ET\n",
        "Q\n"
    );
    let pdf = build_pdf(content);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open tagged pdf");

    let target = session
        .list_text_nodes(0)
        .unwrap()
        .into_iter()
        .find(|n| n.text.contains("Tagged target"))
        .expect("find tagged target");
    let hl_color = 0xFFFF_F59D;

    session.promote_node(0, &target.id).expect("promote");
    session
        .replace_text(
            0,
            &target.id,
            "Tagged edited".to_string(),
            "Tagged edited".len(),
            None,
            1000,
        )
        .expect("replace_text");
    session
        .apply_inline_style(
            0,
            &target.id,
            0,
            "Tagged edited".len(),
            &mattar_core::InlineStylePatch {
                underline: Some(true),                      // underline
                color_argb: Some(0xFFCC_0000),              // red text
                highlight_color_argb: Some(Some(hl_color)), // highlight
                ..Default::default()
            },
            1001,
        )
        .expect("apply highlight + underline + red color");

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("compile_save");
    let saved_stream = read_page_stream(&saved);
    assert_valid_bt_et_and_bdc_nesting(&saved_stream);

    let stream_text = String::from_utf8_lossy(&saved_stream);
    let hl_idx = stream_text
        .find("/MattarHighlight")
        .expect("compiled stream must contain deferred /MattarHighlight");
    let bt_idx = stream_text
        .find("BT\n")
        .expect("compiled stream must contain BT");
    let et_idx = stream_text
        .find("ET\n")
        .expect("compiled stream must contain ET");
    let dec_idx = stream_text
        .find("/MattarDecoration")
        .expect("compiled stream must contain deferred /MattarDecoration");

    assert!(
        hl_idx < bt_idx,
        "highlight path must be emitted before BT (hl={hl_idx}, bt={bt_idx}):\n{stream_text}"
    );
    assert!(
        dec_idx > et_idx,
        "underline stroke must be emitted after ET (dec={dec_idx}, et={et_idx}):\n{stream_text}"
    );

    // Reopen and verify edited text, highlight, underline, AND untouched sibling's black color!
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let reopened_nodes = reopened.list_text_nodes(0).expect("list reopened");
    let edited = reopened_nodes
        .iter()
        .find(|n| n.text.contains("Tagged edited"))
        .expect("find edited");
    assert_eq!(edited.highlight_color_argb, Some(hl_color));
    assert!(edited.is_underline, "underline must survive round-trip");

    let reopened_scene = reopened.ensure_page_scene(0).expect("reopened scene");
    let sibling = all_text_frames(&reopened_scene)
        .into_iter()
        .find(|n| n.text.contains("Untouched sibling"))
        .expect("find untouched sibling");
    assert_eq!(
        sibling.runs[0].color_argb, 0xFF00_0000,
        "untouched sibling must inherit original black fill color after red edit"
    );
}
