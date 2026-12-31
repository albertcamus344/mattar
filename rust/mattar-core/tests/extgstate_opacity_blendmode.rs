use std::sync::Arc;

use mattar_core::pdf::cos::{CosValue, PdfDocumentReader};
use mattar_core::scene::{
    BlendMode, GroupNode, PageScene, SceneNode, TextAlignment, TextFrameNode,
};
use mattar_core::{AddTextRequest, ByteSource, PdfSession, SaveMode};

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

use pdf_builder::{build_pdf, stream_obj};

fn collect_text_frames<'a>(group: &'a GroupNode, out: &mut Vec<&'a TextFrameNode>) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) => out.push(tf),
            SceneNode::Group(sub) => collect_text_frames(sub, out),
            _ => {}
        }
    }
}

fn find_frame<'a>(scene: &'a PageScene, needle: &str) -> &'a TextFrameNode {
    let mut frames = Vec::new();
    collect_text_frames(&scene.root, &mut frames);
    frames
        .into_iter()
        .find(|tf| tf.text.contains(needle))
        .unwrap_or_else(|| panic!("expected text frame containing '{needle}'"))
}

/// Extracts every `/MattarGS_...` name referenced by a `gs` operator in `stream` and verifies
/// that each one resolves to a valid `/Type /ExtGState` dictionary in `resources`.
fn assert_all_mattar_gs_resolve(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    resources: &std::collections::BTreeMap<String, CosValue>,
    stream: &[u8],
) -> Vec<String> {
    let text = String::from_utf8_lossy(stream);
    let tokens: Vec<&str> = text.split_whitespace().collect();
    let mut names = Vec::new();
    for pair in tokens.windows(2) {
        if pair[1] == "gs" && pair[0].starts_with("/MattarGS_") {
            names.push(pair[0].trim_start_matches('/').to_string());
        }
    }
    if names.is_empty() {
        return names;
    }
    let ext_gs_val = resources
        .get("ExtGState")
        .and_then(|v| reader.resolve(pdf, v))
        .expect("ExtGState dictionary must exist when /MattarGS_... gs is emitted");
    let ext_gs_dict = ext_gs_val
        .as_dict()
        .expect("ExtGState resource must be a dictionary");
    for name in &names {
        let entry = ext_gs_dict
            .get(name)
            .unwrap_or_else(|| panic!("Missing /ExtGState entry for /{name}"));
        let resolved = reader
            .resolve(pdf, entry)
            .unwrap_or_else(|| panic!("Unresolvable /ExtGState ref for /{name}"));
        let d = resolved
            .as_dict()
            .unwrap_or_else(|| panic!("/ExtGState entry /{name} must resolve to a dictionary"));
        assert_eq!(
            d.get("Type").and_then(|v| v.as_name()),
            Some("ExtGState"),
            "/ExtGState entry /{name} missing /Type /ExtGState"
        );
    }
    names
}

#[test]
fn blend_mode_pdf_name_roundtrip_all_12_variants() {
    let all = [
        (BlendMode::Normal, "Normal"),
        (BlendMode::Multiply, "Multiply"),
        (BlendMode::Screen, "Screen"),
        (BlendMode::Overlay, "Overlay"),
        (BlendMode::Darken, "Darken"),
        (BlendMode::Lighten, "Lighten"),
        (BlendMode::ColorDodge, "ColorDodge"),
        (BlendMode::ColorBurn, "ColorBurn"),
        (BlendMode::HardLight, "HardLight"),
        (BlendMode::SoftLight, "SoftLight"),
        (BlendMode::Difference, "Difference"),
        (BlendMode::Exclusion, "Exclusion"),
    ];
    for (mode, expected_name) in all {
        assert_eq!(mode.to_pdf_name(), expected_name);
        assert_eq!(BlendMode::from_pdf_name(expected_name), mode);
    }
}

#[test]
fn text_and_highlight_opacity_blendmode_preserved() {
    let content = concat!(
        "BT /F1 12 Tf 0 0 0 rg 72 720 Td (HighlightMe) Tj ET\n",
        "q /GS1 gs BT /F1 12 Tf 1 0 0 rg 72 680 Td (Watermark) Tj ET Q\n",
    );
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> /ExtGState << /GS1 6 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", content.as_bytes())),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
        (6, b"<< /Type /ExtGState /ca 0.4 /CA 0.4 /BM /Multiply >>".to_vec()),
    ]);

    for mode in [SaveMode::Incremental, SaveMode::FullOptimize] {
        let source: Arc<dyn ByteSource> = Arc::new(pdf.clone());
        let mut session = PdfSession::open(source, None).expect("open");
        let nodes = session.list_text_nodes(0).expect("list");
        let hl_node = nodes
            .iter()
            .find(|n| n.text.contains("HighlightMe"))
            .expect("HighlightMe node");
        let wm_node = nodes
            .iter()
            .find(|n| n.text.contains("Watermark"))
            .expect("Watermark node");

        // 1. Apply 40% yellow highlight (0x66FFFF00)
        session
            .apply_inline_style(
                0,
                &hl_node.id,
                0,
                hl_node.text.chars().count(),
                None,
                None,
                None,
                None,
                None,
                None,
                None,
                Some(Some(0x66FF_FF00)),
                None,
                None,
                100,
            )
            .expect("apply 40% yellow highlight");

        // 2. Edit translucent Multiply watermark text to 50% red (0x80FF0000)
        session
            .apply_inline_style(
                0,
                &wm_node.id,
                0,
                wm_node.text.chars().count(),
                None,
                None,
                None,
                None,
                Some(0x80FF_0000),
                None,
                None,
                None,
                None,
                None,
                200,
            )
            .expect("edit watermark color to 50% red");

        // 3. Add brand-new 50% red text (0x80FF0000)
        session
            .add_text_node(AddTextRequest {
                page_index: 0,
                text: "AddedHalfRed".into(),
                x_pt: 72.0,
                y_pt: 200.0,
                width_pt: 200.0,
                font_family: "Helvetica".into(),
                font_size_pt: 12.0,
                color_argb: 0x80FF_0000,
                alignment: TextAlignment::Left,
                bold: false,
                italic: false,
                underline: false,
                strikethrough: false,
                highlight_color_argb: None,
                letter_spacing_pt: 0.0,
                line_spacing_scale: 1.2,
                timestamp_ms: 300,
            })
            .expect("add 50% red text");

        let saved = session.compile_save(mode).expect("save");
        let reader = PdfDocumentReader::parse(&saved).expect("parse saved");
        let slice = reader.pdf_slice(&saved);
        let page = reader.page(slice, 0).expect("page 0");
        assert!(
            page.resources.contains_key("ExtGState"),
            "saved PDF ({mode:?}) must contain /ExtGState resource"
        );
        let stream = reader
            .read_page_content_bytes(slice, page)
            .expect("read content");
        let stream_str = String::from_utf8_lossy(&stream);
        let gs_names = assert_all_mattar_gs_resolve(&reader, slice, &page.resources, &stream);
        assert!(
            gs_names.iter().any(|n| n.starts_with("MattarGS_66_FF")),
            "40% yellow highlight must emit gs operator ({mode:?}):\n{stream_str}"
        );
        assert!(
            gs_names
                .iter()
                .any(|n| n == "MattarGS_80_66_Multiply" || n == "MattarGS_80_FF_Multiply"),
            "Multiply watermark must emit /BM /Multiply gs ({mode:?}): {gs_names:?}\n{stream_str}"
        );

        // Verify /BM /Multiply is written in the materialized /ExtGState dictionary
        let ext_gs_dict = reader
            .resolve(slice, page.resources.get("ExtGState").expect("ExtGState"))
            .and_then(|v| v.as_dict().cloned())
            .expect("ExtGState dict");
        assert!(
            ext_gs_dict.contains_key("GS1"),
            "existing /GS1 resource must be preserved ({mode:?})"
        );
        let has_multiply_bm = ext_gs_dict.iter().any(|(k, v)| {
            k.starts_with("MattarGS_")
                && reader
                    .resolve(slice, v)
                    .and_then(|obj| obj.as_dict().cloned())
                    .and_then(|d| d.get("BM").and_then(|b| b.as_name()).map(str::to_string))
                    .as_deref()
                    == Some("Multiply")
        });
        assert!(
            has_multiply_bm,
            "materialized /ExtGState must contain /BM /Multiply ({mode:?})"
        );

        // Reopen and verify exact opacity and blend modes survive round-trip
        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
        let scene = reopened.ensure_page_scene(0).expect("reopened scene");

        let re_hl = find_frame(&scene, "HighlightMe");
        assert_eq!(
            re_hl.highlight_color_argb,
            Some(0x66FF_FF00),
            "40% yellow highlight must reopen with exact alpha ({mode:?})"
        );

        let re_wm = find_frame(&scene, "Watermark");
        assert_eq!(
            re_wm.runs[0].color_argb, 0x80FF_0000,
            "edited translucent text must reopen as 0x80FF0000 ({mode:?})"
        );
        assert_eq!(
            re_wm.blend_mode,
            BlendMode::Multiply,
            "edited Multiply text must reopen with BlendMode::Multiply ({mode:?})"
        );

        let re_added = find_frame(&scene, "AddedHalfRed");
        assert_eq!(
            re_added.runs[0].color_argb, 0x80FF_0000,
            "newly added translucent text must reopen as 0x80FF0000 ({mode:?})"
        );
        assert_eq!(re_added.blend_mode, BlendMode::Normal);
    }
}

#[test]
fn translucent_underline_and_strikethrough_emit_stroke_alpha_gs() {
    let content = b"BT /F1 12 Tf 0 0 0 rg 72 720 Td (Decorated) Tj ET\n";
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", content)),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    session
        .apply_inline_style(
            0,
            &nodes[0].id,
            0,
            nodes[0].text.chars().count(),
            None,
            None,
            Some(true),
            Some(true),
            Some(0x8000_00FF),
            None,
            None,
            None,
            None,
            None,
            100,
        )
        .expect("apply translucent underline + strikethrough");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let reader = PdfDocumentReader::parse(&saved).expect("parse");
    let slice = reader.pdf_slice(&saved);
    let page = reader.page(slice, 0).expect("page");
    let stream = reader.read_page_content_bytes(slice, page).expect("stream");
    let stream_str = String::from_utf8_lossy(&stream);

    let gs_names = assert_all_mattar_gs_resolve(&reader, slice, &page.resources, &stream);
    assert!(
        gs_names.iter().any(|n| n == "MattarGS_FF_80"),
        "translucent decorations must emit stroke-alpha gs (/MattarGS_FF_80): {gs_names:?}\n{stream_str}"
    );
    let dec_pos = stream_str
        .find("/MattarDecoration")
        .expect("decoration BDC");
    let dec_slice = &stream_str[dec_pos..];
    assert!(
        dec_slice.contains("/MattarGS_FF_80 gs"),
        "decoration block must apply /MattarGS_FF_80 gs inside q..Q:\n{dec_slice}"
    );

    let ext_gs_dict = reader
        .resolve(slice, page.resources.get("ExtGState").expect("ExtGState"))
        .and_then(|v| v.as_dict().cloned())
        .expect("ExtGState dict");
    let dec_gs = reader
        .resolve(
            slice,
            ext_gs_dict.get("MattarGS_FF_80").expect("MattarGS_FF_80"),
        )
        .and_then(|v| v.as_dict().cloned())
        .expect("resolved MattarGS_FF_80");
    let ca_stroke = dec_gs.get("CA").and_then(|v| v.as_f32()).expect("/CA");
    assert!(
        (ca_stroke - (128.0 / 255.0)).abs() < 0.01,
        "expected /CA ~= 0.502, got {ca_stroke}"
    );
}

#[test]
fn multi_run_mixed_alpha_and_blend_mode_roundtrip() {
    // Two adjacent runs on one line with different blend modes & alphas:
    // "Alpha" (Multiply, 0x66) + "Beta" (Screen, 0xB3)
    let content = concat!(
        "BT /F1 12 Tf 72 700 Td ",
        "/GS1 gs 1 0 0 rg (Alpha ) Tj ",
        "/GS2 gs 0 0 1 rg (Beta) Tj ",
        "ET\n",
    );
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> /ExtGState << /GS1 6 0 R /GS2 7 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", content.as_bytes())),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
        (6, b"<< /Type /ExtGState /ca 0.4 /CA 0.4 /BM /Multiply >>".to_vec()),
        (7, b"<< /Type /ExtGState /ca 0.7 /CA 0.7 /BM /Screen >>".to_vec()),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1, "runs on same baseline group into one frame");
    // Change color/alpha of the first word "Alpha" to 50% green (0x8000FF00) while keeping "Beta"
    session
        .apply_inline_style(
            0,
            &nodes[0].id,
            0,
            5,
            None,
            None,
            None,
            None,
            Some(0x8000_FF00),
            None,
            None,
            None,
            None,
            None,
            100,
        )
        .expect("recolor first run");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let reader = PdfDocumentReader::parse(&saved).expect("parse");
    let slice = reader.pdf_slice(&saved);
    let page = reader.page(slice, 0).expect("page");
    let stream = reader.read_page_content_bytes(slice, page).expect("stream");
    let gs_names = assert_all_mattar_gs_resolve(&reader, slice, &page.resources, &stream);
    assert!(
        gs_names.iter().any(|n| n.ends_with("_Screen")),
        "second run must emit Screen blend mode gs: {gs_names:?}"
    );

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let scene = reopened.ensure_page_scene(0).expect("reopened scene");
    let frame = find_frame(&scene, "Alpha");
    assert!(
        frame.runs.len() >= 2,
        "multi-run frame must preserve distinct runs after reopen: {:?}",
        frame.runs
    );
    let alpha_run = frame
        .runs
        .iter()
        .find(|r| r.start_char == 0)
        .expect("first run");
    let beta_run = frame
        .runs
        .iter()
        .find(|r| r.end_char == frame.text.chars().count())
        .expect("last run");

    assert_eq!(alpha_run.color_argb, 0x8000_FF00);
    assert_eq!(
        alpha_run.graphics.as_ref().map(|g| g.blend_mode),
        Some(BlendMode::Multiply)
    );
    assert_eq!((beta_run.color_argb >> 24) & 0xFF, 0xB3);
    assert_eq!(
        beta_run.graphics.as_ref().map(|g| g.blend_mode),
        Some(BlendMode::Screen)
    );
}

#[test]
fn shared_bt_et_sibling_isolation_restores_gs_without_q_q_et_bt() {
    // Two separate lines inside ONE shared BT..ET block.
    let content = concat!(
        "BT /F1 12 Tf 0 0 0 rg ",
        "72 700 Td (EditedLine) Tj ",
        "0 -24 Td (SiblingLine) Tj ",
        "ET\n",
    );
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", content.as_bytes())),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let edited = nodes
        .iter()
        .find(|n| n.text.contains("EditedLine"))
        .expect("EditedLine");

    session
        .apply_inline_style(
            0,
            &edited.id,
            0,
            edited.text.chars().count(),
            None,
            None,
            None,
            None,
            Some(0x80FF_0000),
            None,
            None,
            None,
            None,
            None,
            100,
        )
        .expect("set EditedLine to 50% red");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let reader = PdfDocumentReader::parse(&saved).expect("parse");
    let slice = reader.pdf_slice(&saved);
    let page = reader.page(slice, 0).expect("page");
    let stream = reader.read_page_content_bytes(slice, page).expect("stream");
    let stream_str = String::from_utf8_lossy(&stream);

    // Must stay inside the single enclosing BT..ET without emitting q/Q/ET/BT inside BT..ET.
    assert_eq!(stream_str.matches("BT").count(), 1, "stream:\n{stream_str}");
    assert_eq!(stream_str.matches("ET").count(), 1, "stream:\n{stream_str}");
    let bt_start = stream_str.find("BT").expect("BT");
    let et_end = stream_str.find("ET").expect("ET");
    let inside_bt_et = &stream_str[bt_start..et_end];
    assert!(
        !inside_bt_et.contains("\nq\n") && !inside_bt_et.contains("\nQ\n"),
        "ReplaceText inside BT..ET must not emit q/Q:\n{inside_bt_et}"
    );
    assert!(
        inside_bt_et.contains("/MattarGS_80_FF gs") && inside_bt_et.contains("/MattarGS_FF_FF gs"),
        "ReplaceText inside BT..ET must set and restore gs:\n{inside_bt_et}"
    );
    assert_all_mattar_gs_resolve(&reader, slice, &page.resources, &stream);

    // Reopen and confirm SiblingLine kept full opacity (0xFF000000) while EditedLine is 0x80FF0000.
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let scene = reopened.ensure_page_scene(0).expect("scene");
    let re_edited = find_frame(&scene, "EditedLine");
    let re_sibling = find_frame(&scene, "SiblingLine");
    assert_eq!(re_edited.runs[0].color_argb, 0x80FF_0000);
    assert_eq!(re_sibling.runs[0].color_argb, 0xFF00_0000);
    assert_eq!(re_sibling.blend_mode, BlendMode::Normal);
}

#[test]
fn opaque_normal_text_adds_no_unnecessary_extgstate() {
    let content = b"BT /F1 12 Tf 0 0 0 rg 72 720 Td (OpaqueText) Tj ET\n";
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", content)),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    session
        .replace_text(0, &nodes[0].id, "StillOpaque".into(), 11, None, 100)
        .expect("replace text");
    session
        .add_text_node(AddTextRequest {
            page_index: 0,
            text: "NewOpaque".into(),
            x_pt: 72.0,
            y_pt: 200.0,
            width_pt: 200.0,
            font_family: "Helvetica".into(),
            font_size_pt: 12.0,
            color_argb: 0xFF11_2233,
            alignment: TextAlignment::Left,
            bold: false,
            italic: false,
            underline: true,
            strikethrough: false,
            highlight_color_argb: Some(0xFFFF_FF00),
            letter_spacing_pt: 0.0,
            line_spacing_scale: 1.2,
            timestamp_ms: 200,
        })
        .expect("add opaque text");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let reader = PdfDocumentReader::parse(&saved).expect("parse");
    let slice = reader.pdf_slice(&saved);
    let page = reader.page(slice, 0).expect("page");
    let stream = reader.read_page_content_bytes(slice, page).expect("stream");
    let stream_str = String::from_utf8_lossy(&stream);

    assert!(
        !page.resources.contains_key("ExtGState"),
        "opaque Normal-blend text must not add /ExtGState resources"
    );
    assert!(
        !stream_str.contains("/MattarGS_"),
        "opaque Normal-blend text must not emit /MattarGS_ operators:\n{stream_str}"
    );
}

#[test]
fn form_xobject_translucent_text_merges_extgstate_resources() {
    let form_body = b"q /GS1 gs BT /F1 12 Tf 0 0 0 rg 72 700 Td (FormText) Tj ET Q\n";
    let form_obj = stream_obj(
        "/Type /XObject /Subtype /Form /BBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> /ExtGState << /GS1 6 0 R >> >>",
        form_body,
    );
    let page_body = b"/Fm1 Do\n";
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /XObject << /Fm1 7 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", page_body)),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
        (6, b"<< /Type /ExtGState /ca 0.9 /CA 0.9 >>".to_vec()),
        (7, form_obj),
    ]);

    for mode in [SaveMode::Incremental, SaveMode::FullOptimize] {
        let mut session = PdfSession::open(Arc::new(pdf.clone()), None).expect("open");
        let nodes = session.list_text_nodes(0).expect("list");
        let form_node = nodes
            .iter()
            .find(|n| n.text.contains("FormText"))
            .expect("FormText");

        session
            .apply_inline_style(
                0,
                &form_node.id,
                0,
                form_node.text.chars().count(),
                None,
                None,
                None,
                None,
                Some(0x80FF_0000),
                None,
                None,
                Some(Some(0x66FF_FF00)),
                None,
                None,
                100,
            )
            .expect("style form text");

        let saved = session.compile_save(mode).expect("save");
        let reader = PdfDocumentReader::parse(&saved).expect("parse");
        let slice = reader.pdf_slice(&saved);
        let page = reader.page(slice, 0).expect("page");
        let xobjects = reader
            .resolve(slice, page.resources.get("XObject").expect("XObject"))
            .and_then(|v| v.as_dict().cloned())
            .expect("XObject dict");
        let fm1 = reader
            .resolve(slice, xobjects.get("Fm1").expect("Fm1"))
            .expect("resolved Fm1");
        let fm1_stream = reader.decode_stream(slice, &fm1).expect("decode Fm1");
        let fm1_res = fm1
            .as_dict()
            .and_then(|d| d.get("Resources"))
            .and_then(|v| reader.resolve(slice, v))
            .and_then(|v| v.as_dict().cloned())
            .expect("Fm1 Resources");

        let gs_names = assert_all_mattar_gs_resolve(&reader, slice, &fm1_res, &fm1_stream);
        assert!(
            !gs_names.is_empty(),
            "Form XObject stream must emit /MattarGS_... gs ({mode:?})"
        );
        let fm1_ext_gs = reader
            .resolve(slice, fm1_res.get("ExtGState").expect("ExtGState"))
            .and_then(|v| v.as_dict().cloned())
            .expect("Fm1 ExtGState");
        assert!(
            fm1_ext_gs.contains_key("GS1"),
            "Form XObject must preserve existing /GS1 ({mode:?})"
        );

        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
        let scene = reopened.ensure_page_scene(0).expect("scene");
        let re_form = find_frame(&scene, "FormText");
        assert_eq!(re_form.runs[0].color_argb, 0x80FF_0000);
        assert_eq!(re_form.highlight_color_argb, Some(0x66FF_FF00));
    }
}
