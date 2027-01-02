use super::*;
use crate::display_list::MAGIC;
use crate::test_pdf_builder::{
    PdfBuildOptions, build_pdf, build_pdf_with_generations, build_single_page_helvetica_pdf,
    stream_obj,
};
use crate::text::std14;

fn sample_minimal_pdf() -> Vec<u8> {
    sample_text_pdf(b"BT /F1 14 Tf 72 700 Td (Hello Mattar) Tj ET\n")
}

fn sample_text_pdf(stream: &[u8]) -> Vec<u8> {
    build_single_page_helvetica_pdf(stream, 612.0, 792.0, false, false)
}

fn sample_multiline_inherited_resources_pdf() -> Vec<u8> {
    // Blue background card + shared multi-line BT..ET block using inherited /F1 and page-local /F2
    let stream = b"q 0.92 0.96 1.0 rg 40 500 500 220 re f Q\nBT\n/F1 18 Tf 72 680 Td (Top Heading) Tj\n/F2 13 Tf 0 -30 Td (A note about fidelity) Tj\n0 -20 Td (Sibling line stays locked) Tj\nET\n";
    let content = stream_obj("", stream);
    build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        // /F1 and /MediaBox inherited from /Pages parent
        (
            2,
            b"<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> >>".to_vec(),
        ),
        // Page adds /F2 only
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /Resources << /Font << /F2 6 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content),
        (
            5,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>".to_vec(),
        ),
        (6, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
    ])
}

#[test]
fn incremental_save_round_trips_edited_text_and_builds_underlay_preview() {
    let source = Arc::new(sample_minimal_pdf());
    let mut session = PdfSession::open(source, None).expect("open minimal PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    assert_eq!(nodes.len(), 1);
    let node_id = nodes[0].id.clone();

    let frame = session
        .replace_text(0, &node_id, "Hello Rust".to_string(), 10, None, 1000)
        .expect("replace text");
    assert_eq!(&frame.display_list_bytes[0..4], &MAGIC.to_le_bytes());

    // Rich inline styling preserves adjacent runs
    let styled = session
        .apply_inline_style(
            0,
            &node_id,
            6,
            10,
            Some(true),
            None,
            Some(true),
            None,
            Some(0xFFCC_0000),
            None,
            None,
            None,
            None,
            None,
            2000,
        )
        .expect("apply inline style");
    assert!(styled.can_undo);

    // 1-page underlay PDF builds cleanly
    let previews = session
        .build_layer_preview_pdfs(0)
        .expect("build layer previews");
    assert!(previews.underlay_pdf.starts_with(b"%PDF-1.4"));

    // Incremental save appends new stream + xref /Prev and re-parses cleanly!
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("incremental save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved PDF");
    let reopened_nodes = reopened.list_text_nodes(0).expect("list saved nodes");
    let extracted: String = reopened_nodes.iter().map(|n| n.text.as_str()).collect();
    assert!(extracted.contains("Hello") && extracted.contains("Rust"));
}

#[test]
fn equal_advance_replacement_preserves_the_original_text_show_context() {
    let source = Arc::new(sample_minimal_pdf());
    let mut session = PdfSession::open(source.clone(), None).expect("open PDF");
    let nodes = session.list_text_nodes(0).expect("list text nodes");
    session
        .replace_text(0, &nodes[0].id, "Nello Mattar".into(), 1, None, 0)
        .expect("replace a glyph of the same width");

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save PDF");
    assert!(saved.starts_with(&source));
    let reader = PdfDocumentReader::parse(&saved).expect("read saved PDF");
    let page = reader.page(&saved, 0).expect("get saved page");
    let content = reader
        .read_page_content_bytes(reader.pdf_slice(&saved), page)
        .expect("decode saved stream");
    assert_eq!(
        content,
        b"BT /F1 14 Tf 72 700 Td <4E656C6C6F204D6174746172> Tj ET\n"
    );
}

#[test]
fn equal_advance_replacement_preserves_original_tj_adjustments_and_operands() {
    let source = Arc::new(sample_text_pdf(
        b"BT /F1 14 Tf 72 700 Td [(Hello) -120 (Mattar) 80 (World)] TJ ET\n",
    ));
    let mut session = PdfSession::open(source.clone(), None).expect("open PDF");
    let nodes = session.list_text_nodes(0).expect("list text nodes");
    assert_eq!(nodes.len(), 1);
    assert_eq!(nodes[0].text, "HelloMattarWorld");

    session
        .replace_text(0, &nodes[0].id, "NelloMattarWorld".into(), 1, None, 0)
        .expect("replace one same-width glyph inside a TJ array");

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save PDF");
    assert!(saved.starts_with(&source));
    let reader = PdfDocumentReader::parse(&saved).expect("read saved PDF");
    let page = reader.page(&saved, 0).expect("get saved page");
    let content = reader
        .read_page_content_bytes(reader.pdf_slice(&saved), page)
        .expect("decode saved stream");
    assert_eq!(
        content, b"BT /F1 14 Tf 72 700 Td [(Nello) -120 (Mattar) 80 (World)] TJ ET\n",
        "TJ replacement must keep array slots, numeric adjustments and untouched operands"
    );

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved PDF");
    let reopened_nodes = reopened.list_text_nodes(0).expect("list reopened nodes");
    assert_eq!(reopened_nodes.len(), 1);
    assert_eq!(reopened_nodes[0].text, "NelloMattarWorld");
}

#[test]
fn cmyk_text_keeps_source_paint_across_same_advance_and_reflow() {
    let source = sample_text_pdf(b"0.2 0.4 0.6 0.1 k BT /F1 14 Tf 72 700 Td (Hello) Tj ET\n");
    let mut session = PdfSession::open(Arc::new(source), None).expect("open PDF");
    let nodes = session.list_text_nodes(0).expect("list text nodes");
    let id = nodes[0].id.clone();
    session
        .replace_text(0, &id, "Nello".into(), 5, None, 0)
        .expect("equal-width edit");
    let preview = session
        .compile_preview_page(0)
        .expect("preserve original color space");
    let reader = PdfDocumentReader::parse(&preview.pdf_bytes).expect("open preview");
    let raw = reader
        .read_page_content_bytes(
            reader.pdf_slice(&preview.pdf_bytes),
            reader
                .page(reader.pdf_slice(&preview.pdf_bytes), preview.page_index)
                .expect("page"),
        )
        .expect("decode preview stream");
    assert_eq!(
        raw,
        b"0.2 0.4 0.6 0.1 k BT /F1 14 Tf 72 700 Td <4E656C6C6F> Tj ET\n"
    );

    session
        .replace_text(0, &id, "A longer greeting".into(), 17, None, 1000)
        .expect("draft edit");
    let reflow_preview = session
        .compile_preview_page(0)
        .expect("reflow preserves CMYK paint");
    let reflow_reader =
        PdfDocumentReader::parse(&reflow_preview.pdf_bytes).expect("open reflow preview");
    let reflow_raw = reflow_reader
        .read_page_content_bytes(
            reflow_reader.pdf_slice(&reflow_preview.pdf_bytes),
            reflow_reader
                .page(
                    reflow_reader.pdf_slice(&reflow_preview.pdf_bytes),
                    reflow_preview.page_index,
                )
                .expect("page"),
        )
        .expect("decode reflow stream");
    let reflow_str = String::from_utf8_lossy(&reflow_raw);
    assert!(
        reflow_str.contains("0.2 0.4 0.6 0.1 k\n"),
        "CMYK reflow must preserve original `k` operator:\n{reflow_str}"
    );
    assert!(
        !reflow_str.contains(" rg\n"),
        "CMYK reflow without explicit color change must not degrade to `rg`:\n{reflow_str}"
    );
}

#[test]
fn named_icc_and_default_cmyk_paint_preserved_across_formatting_and_reflow_while_explicit_color_overrides()
 {
    let stream = concat!(
        "/CS17 CS 0.949 0.5098 0.149 SCN\n",
        "/CS17 cs 1 0 0 scn\n",
        "0.25 w\n",
        "BT /F1 14 Tf 2 Tr 72 720 Td (Orange) Tj ET\n",
        "/DefaultCMYK cs 0.2 0.4 0.6 0.1 scn\n",
        "BT /F1 14 Tf 0 Tr 72 680 Td (Alpha ) Tj ",
        "/CS17 cs 0 0.1843 0.5961 scn (Beta) Tj ET\n",
    );
    let content = stream_obj("", stream.as_bytes());
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> /ColorSpace << /CS17 [/CalRGB << /WhitePoint [0.9505 1 1.089] >>] /DefaultCMYK /DeviceCMYK >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open named-cs PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let orange_id = nodes
        .iter()
        .find(|n| n.text == "Orange")
        .expect("Orange node")
        .id
        .clone();
    let mixed_id = nodes
        .iter()
        .find(|n| n.text == "Alpha Beta")
        .expect("Alpha Beta node")
        .id
        .clone();

    // 1. Add underline & highlight on `2 Tr` named fill + named stroke node without changing color
    session
        .apply_inline_style(
            0,
            &orange_id,
            0,
            6,
            None,
            None,
            Some(true),
            None,
            None,
            None,
            None,
            Some(Some(0xFF_FF_FF_00)),
            None,
            None,
            100,
        )
        .expect("underline+highlight on Orange");
    assert_eq!(session.check_text_edit_fidelity(0, &orange_id), None);

    // 2. Reflow mixed-color-space line (/DefaultCMYK + /CS17) without changing colors
    session
        .replace_text(0, &mixed_id, "Alpha extended Beta".into(), 14, None, 200)
        .expect("reflow mixed line");
    assert_eq!(session.check_text_edit_fidelity(0, &mixed_id), None);

    let preview = session.compile_preview_page(0).expect("compile preview");
    let reader = PdfDocumentReader::parse(&preview.pdf_bytes).expect("parse preview");
    let raw = reader
        .read_page_content_bytes(
            reader.pdf_slice(&preview.pdf_bytes),
            reader
                .page(reader.pdf_slice(&preview.pdf_bytes), preview.page_index)
                .expect("page"),
        )
        .expect("decode preview stream");
    let text = String::from_utf8_lossy(&raw);
    assert!(
        text.contains("/CS17 cs\n1 0 0 scn\n"),
        "Named fill color must be preserved:\n{text}"
    );
    assert!(
        text.contains("/CS17 CS\n0.949 0.5098 0.149 SCN\n"),
        "Named stroke color must be preserved:\n{text}"
    );
    assert!(
        text.contains("/DefaultCMYK cs\n0.2 0.4 0.6 0.1 scn\n"),
        "First run /DefaultCMYK paint must be preserved:\n{text}"
    );
    assert!(
        text.contains("/CS17 cs\n0 0.1843 0.5961 scn\n"),
        "Second run /CS17 paint must be preserved:\n{text}"
    );

    // 3. Explicit color change on second run ("Beta") overrides only that run's fill paint
    let beta_start = "Alpha extended ".len();
    let beta_end = "Alpha extended Beta".len();
    session
        .apply_inline_style(
            0,
            &mixed_id,
            beta_start,
            beta_end,
            None,
            None,
            None,
            None,
            Some(0xFF_10_80_20),
            None,
            None,
            None,
            None,
            None,
            300,
        )
        .expect("recolor Beta");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save after recolor");
    let saved_reader = PdfDocumentReader::parse(&saved).expect("parse saved");
    let saved_raw = saved_reader
        .read_page_content_bytes(
            saved_reader.pdf_slice(&saved),
            saved_reader
                .page(saved_reader.pdf_slice(&saved), 0)
                .expect("page 0"),
        )
        .expect("decode saved stream");
    let saved_text = String::from_utf8_lossy(&saved_raw);
    assert!(
        saved_text.contains("/DefaultCMYK cs\n0.2 0.4 0.6 0.1 scn\n"),
        "Untouched run must keep /DefaultCMYK paint:\n{saved_text}"
    );
    assert!(
        saved_text.contains("0.0627 0.5020 0.1255 rg\n"),
        "Explicitly recolored run must emit sRGB rg:\n{saved_text}"
    );
}

#[test]
fn pattern_and_clipping_text_remain_conservatively_guarded() {
    let stream = concat!(
        "/Pattern cs /P1 scn\n",
        "BT /F1 14 Tf 72 720 Td (Patterned) Tj ET\n",
        "0 0 0 rg\n",
        "BT /F1 14 Tf 4 Tr 72 680 Td (Clipped) Tj ET\n",
    );
    let content = stream_obj("", stream.as_bytes());
    let pat = b"0 0 1 rg 0 0 10 10 re f";
    let pat_obj = stream_obj(
        "/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 10 10] /XStep 10 /YStep 10",
        pat,
    );
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> /Pattern << /P1 6 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
        (6, pat_obj),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open guarded PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let pat_id = nodes
        .iter()
        .find(|n| n.text == "Patterned")
        .expect("Patterned")
        .id
        .clone();
    let clip_id = nodes
        .iter()
        .find(|n| n.text == "Clipped")
        .expect("Clipped")
        .id
        .clone();

    // Pattern text blocks formatting / reflow mutations
    session
        .apply_inline_style(
            0,
            &pat_id,
            0,
            9,
            None,
            None,
            Some(true),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            100,
        )
        .expect("style pattern text");
    assert!(matches!(
        session.compile_preview_page(0),
        Err(PdfError::Unsupported(ref msg)) if msg.contains("color space")
    ));
    session.undo().expect("undo pattern style");

    // Clipping text (4 Tr) blocks mutations
    session
        .replace_text(0, &clip_id, "Clippex".into(), 7, None, 200)
        .expect("edit clipping text");
    assert!(matches!(
        session.compile_preview_page(0),
        Err(PdfError::Unsupported(ref msg)) if msg.contains("clipping path")
    ));
}

#[test]
fn underlay_uses_3_tr_suppression_and_clones_inherited_resources() {
    let source = Arc::new(sample_multiline_inherited_resources_pdf());
    let mut session = PdfSession::open(source, None).expect("open multiline PDF");
    let nodes = session.list_text_nodes(0).expect("list text nodes");
    assert_eq!(nodes.len(), 3);
    let middle_id = nodes[1].id.clone();
    assert_eq!(nodes[1].text, "A note about fidelity");

    // Promote middle line without mutating text
    let promo = session.promote_node(0, &middle_id).expect("promote node");
    assert!(promo.needs_static_rebake);

    let previews = session
        .build_layer_preview_pdfs(0)
        .expect("build layer previews");
    let underlay_reader = PdfDocumentReader::parse(&previews.underlay_pdf).expect("parse underlay");
    let underlay_page = underlay_reader
        .page(&previews.underlay_pdf, 0)
        .expect("underlay page 0");

    // Both inherited /F1 and page-local /F2 must be cloned into the 1-page underlay /Resources
    let font_dict = underlay_page
        .resources
        .get("Font")
        .and_then(|v| underlay_reader.resolve(&previews.underlay_pdf, v))
        .and_then(|v| v.as_dict().cloned())
        .expect("underlay Font dict");
    assert!(
        font_dict.contains_key("F1"),
        "Inherited /F1 font must be cloned"
    );
    assert!(
        font_dict.contains_key("F2"),
        "Page-local /F2 font must be cloned"
    );

    // Underlay stream must preserve blue card + Top Heading + Sibling line, and wrap middle op in 3 Tr .. 0 Tr
    let underlay_stream = underlay_reader
        .read_page_content_bytes(&previews.underlay_pdf, underlay_page)
        .expect("read underlay stream");
    let text_stream = String::from_utf8_lossy(&underlay_stream);
    assert!(
        text_stream.contains("0.92 0.96 1.0 rg 40 500 500 220 re f"),
        "Background card preserved"
    );
    assert!(
        text_stream.contains("3 Tr\n(A note about fidelity) Tj\n0 Tr"),
        "Safe 3 Tr suppression"
    );
    assert!(
        text_stream.contains("(Top Heading) Tj"),
        "Heading preserved"
    );
    assert!(
        text_stream.contains("(Sibling line stays locked) Tj"),
        "Sibling preserved"
    );
}

#[test]
fn committed_splice_reanchors_sibling_lines_in_shared_bt_et() {
    let source = Arc::new(sample_multiline_inherited_resources_pdf());
    let mut session = PdfSession::open(source, None).expect("open multiline PDF");
    let nodes = session.list_text_nodes(0).expect("list text nodes");
    let orig_sibling_top = nodes[2].top_pt;
    let orig_heading_top = nodes[0].top_pt;

    session
        .replace_text(
            0,
            &nodes[1].id,
            "A note on fidelity".to_string(),
            18,
            None,
            1000,
        )
        .expect("replace middle line");

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("incremental save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved");
    let saved_nodes = reopened.list_text_nodes(0).expect("list saved nodes");

    let heading = saved_nodes
        .iter()
        .find(|n| n.text == "Top Heading")
        .expect("heading intact");
    let sibling = saved_nodes
        .iter()
        .find(|n| n.text == "Sibling line stays locked")
        .expect("sibling intact");
    assert!(
        (heading.top_pt - orig_heading_top).abs() < 0.05,
        "Heading must not drift"
    );
    assert!(
        (sibling.top_pt - orig_sibling_top).abs() < 0.05,
        "Sibling line must stay locked"
    );
}

#[test]
fn noop_edit_preserves_content_stream_byte_for_byte() {
    let orig_bytes = sample_multiline_inherited_resources_pdf();
    let orig_reader = PdfDocumentReader::parse(&orig_bytes).expect("parse orig");
    let orig_stream = orig_reader
        .read_page_content_bytes(&orig_bytes, orig_reader.page(&orig_bytes, 0).unwrap())
        .expect("orig stream");

    let mut session = PdfSession::open(Arc::new(orig_bytes), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("nodes");
    session.promote_node(0, &nodes[1].id).expect("promote");
    // No-Op edit: replace with exact same text
    session
        .replace_text(0, &nodes[1].id, nodes[1].text.clone(), 0, None, 1000)
        .expect("noop replace");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let saved_reader = PdfDocumentReader::parse(&saved).expect("parse saved");
    let saved_stream = saved_reader
        .read_page_content_bytes(&saved, saved_reader.page(&saved, 0).unwrap())
        .expect("saved stream");

    assert_eq!(
        orig_stream, saved_stream,
        "No-Op Edit must preserve content stream byte-for-byte"
    );
}

#[test]
fn selection_rects_coalesce_per_line() {
    let source = Arc::new(sample_minimal_pdf());
    let mut session = PdfSession::open(source, None).expect("open");
    let nodes = session.list_text_nodes(0).expect("nodes");
    session.promote_node(0, &nodes[0].id).expect("promote");
    let frame = session
        .set_selection(0, &nodes[0].id, 10, Some((0, 10)))
        .expect("set selection");
    // Header offset 28..30 holds sel_count (u16 LE)
    let sel_count =
        u16::from_le_bytes([frame.display_list_bytes[28], frame.display_list_bytes[29]]);
    assert_eq!(
        sel_count, 1,
        "Single-line selection must emit 1 merged band, not 10 per-glyph boxes"
    );
}

#[test]
fn true_redaction_strips_underlying_text_on_full_optimize_and_supports_undo() {
    let source = Arc::new(sample_minimal_pdf());
    let mut session = PdfSession::open(source, None).expect("open minimal PDF");
    let scene = session.ensure_page_scene(0).expect("parse page 0");
    let bounds = scene
        .root
        .children
        .iter()
        .find_map(|c| match c.as_ref() {
            SceneNode::TextFrame(tf) => Some(tf.bounds_pt),
            _ => None,
        })
        .expect("text bounds");

    let (frame, stripped) = session
        .redact_region(0, bounds, 0xFF00_0000, 1000)
        .expect("redact text region");
    assert_eq!(stripped, 1);
    assert!(frame.can_undo);

    // FullOptimize rewrites PDF cleanly with redacted text completely gone
    let optimized = session
        .compile_save(SaveMode::FullOptimize)
        .expect("full optimize");
    let mut reopened = PdfSession::open(Arc::new(optimized), None).expect("reopen redacted");
    let reopened_scene = reopened.ensure_page_scene(0).expect("parse redacted page");
    let any_text = reopened_scene
        .root
        .children
        .iter()
        .any(|c| matches!(c.as_ref(), SceneNode::TextFrame(_)));
    assert!(
        !any_text,
        "Redacted text must be physically stripped from optimized PDF"
    );

    // Undo restores original text node cleanly in RAM
    assert!(session.undo().is_some());
    let restored_scene = session.ensure_page_scene(0).expect("restored scene");
    assert!(
        restored_scene
            .root
            .children
            .iter()
            .any(|c| matches!(c.as_ref(), SceneNode::TextFrame(_)))
    );
}

#[test]
fn std14_afm_widths_and_bundled_outlines_preserve_glyph_spacing() {
    let bold_id = crate::text::std14::match_std14("Helvetica-Bold").expect("Helvetica-Bold match");
    assert_eq!(crate::text::std14::std14_width_1000(bold_id, 't'), 333.0);
    assert_eq!(crate::text::std14::std14_width_1000(bold_id, 'f'), 333.0);
    assert_eq!(crate::text::std14::std14_width_1000(bold_id, 'i'), 278.0);
    assert_eq!(crate::text::std14::std14_width_1000(bold_id, 'A'), 722.0);
    assert!(
        !crate::text::std14::bundled_outline_ttf(Some(bold_id), false, false, true, false)
            .is_empty()
    );

    let source = Arc::new(sample_multiline_inherited_resources_pdf());
    let mut session = PdfSession::open(source, None).expect("open multiline PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let target = &nodes[1]; // "A note about fidelity" in /F2 Helvetica 13pt
    assert_eq!(target.text, "A note about fidelity");

    // Enter edit mode (Untouched Passthrough) -> must stay on 1 line with vector outlines
    session.promote_node(0, &target.id).expect("promote");
    let entry_layout = session.get_layout(&target.id).expect("entry layout");
    assert!(entry_layout.glyphs.iter().all(|g| g.line_index == 0));
    assert!(
        entry_layout
            .glyphs
            .iter()
            .filter(|g| g.char_utf16 != ' ' as u16)
            .all(|g| g.outline_id != 0),
        "All non-space Standard-14 glyphs must carry bundled skrifa vector outlines"
    );

    // Edit "about" -> "on" and verify narrow 't' / 'f' advances & clean TJ emission
    session
        .replace_text(
            0,
            &target.id,
            "A note on fidelity".to_string(),
            18,
            None,
            1500,
        )
        .expect("replace text");
    let edited_layout = session.get_layout(&target.id).expect("edited layout");
    assert!(edited_layout.glyphs.iter().all(|g| g.line_index == 0));
    let t_glyph = edited_layout
        .glyphs
        .iter()
        .find(|g| g.char_utf16 == 't' as u16)
        .expect("'t' glyph");
    let f_glyph = edited_layout
        .glyphs
        .iter()
        .find(|g| g.char_utf16 == 'f' as u16)
        .expect("'f' glyph");
    assert!(
        (t_glyph.pdf_width_1000 - 278.0).abs() < 1.0,
        "Helvetica 't' AFM width is 278"
    );
    assert!(
        (f_glyph.pdf_width_1000 - 278.0).abs() < 1.0,
        "Helvetica 'f' AFM width is 278"
    );
    assert!(t_glyph.outline_id != 0 && f_glyph.outline_id != 0);

    // Incremental save must emit idiomatic TJ run rather than per-glyph Tm+Tj
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let saved_reader = PdfDocumentReader::parse(&saved).expect("parse saved");
    let saved_stream = saved_reader
        .read_page_content_bytes(&saved, saved_reader.page(&saved, 0).unwrap())
        .expect("read saved stream");
    let stream_str = String::from_utf8_lossy(&saved_stream);
    assert!(
        stream_str.contains("] TJ"),
        "Saved stream must use reconciled TJ array"
    );
}

#[test]
fn forced_splice_and_graphics_state_mirroring_faux_bold_and_clip() {
    let stream = b"q\n60 660 220 80 re W n\n0 1 1 0 k\n0 0 0 1 K\n0.5 w\nBT\n2 Tr\n/F1 14 Tf\n72 700 Td\n(Bold Clipped) Tj\nET\nQ\n";
    let pdf = build_single_page_helvetica_pdf(stream, 612.0, 792.0, false, false);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("nodes");
    assert_eq!(nodes.len(), 1);
    let frame = session.promote_node(0, &nodes[0].id).expect("promote");
    // Verify MTRD v2 version header
    let version = u16::from_le_bytes([frame.display_list_bytes[4], frame.display_list_bytes[5]]);
    assert_eq!(version, crate::display_list::VERSION);

    let layout = session.get_layout(&nodes[0].id).expect("layout");
    assert_eq!(layout.glyphs[0].render_mode, 2, "2 Tr faux bold preserved");
    assert!((layout.glyphs[0].stroke_width_pt - 0.5).abs() < 0.05);
    assert_eq!(
        layout.clip_paths.len(),
        1,
        "Active W clip path captured in layout"
    );

    // Force splice even with zero mutations -> must emit 2 Tr, RG, w, and TJ
    let forced = session
        .compile_save_force_splice(SaveMode::Incremental)
        .expect("forced splice save");
    let forced_reader = PdfDocumentReader::parse(&forced).expect("parse forced");
    let forced_stream = forced_reader
        .read_page_content_bytes(&forced, forced_reader.page(&forced, 0).unwrap())
        .expect("read forced stream");
    let s = String::from_utf8_lossy(&forced_stream);
    assert!(s.contains("2 Tr\n"), "Forced splice emits 2 Tr");
    assert!(s.contains("] TJ\n"), "Forced splice emits TJ");
}

#[test]
fn cos_writer_escapes_names_and_preserves_high_precision_reals() {
    use crate::pdf::compiler::write_cos_value;
    use crate::pdf::cos::CosValue;

    let mut out = Vec::new();
    write_cos_value(&CosValue::Name("Times New Roman".to_string()), &mut out);
    assert_eq!(String::from_utf8_lossy(&out), "/Times#20New#20Roman");

    out.clear();
    write_cos_value(&CosValue::Name("A#B(C)/D%E".to_string()), &mut out);
    assert_eq!(String::from_utf8_lossy(&out), "/A#23B#28C#29#2FD#25E");

    out.clear();
    write_cos_value(&CosValue::Real(0.00048828125), &mut out);
    assert_eq!(String::from_utf8_lossy(&out), "0.00048828125");

    out.clear();
    write_cos_value(&CosValue::Real(-0.00048828125), &mut out);
    assert_eq!(String::from_utf8_lossy(&out), "-0.00048828125");

    out.clear();
    write_cos_value(&CosValue::Real(610.0), &mut out);
    assert_eq!(String::from_utf8_lossy(&out), "610");

    // Non-finite and near-zero / negative-zero boundary reals
    for r in [
        f64::NAN,
        f64::INFINITY,
        f64::NEG_INFINITY,
        0.0,
        -0.0,
        1e-12,
        -1e-12,
        -1e-13,
    ] {
        out.clear();
        write_cos_value(&CosValue::Real(r), &mut out);
        assert_eq!(
            String::from_utf8_lossy(&out),
            "0",
            "expected 0 for real {r:?}"
        );
    }

    // Large finite reals must format without stack-buffer truncation
    for r in [f64::MAX, -f64::MAX] {
        out.clear();
        write_cos_value(&CosValue::Real(r), &mut out);
        let expected = format!("{r:.11}");
        let expected = expected.trim_end_matches('0').trim_end_matches('.');
        assert_eq!(String::from_utf8_lossy(&out), expected);
    }

    // In-place real trimming must not touch bytes already in the buffer
    out.clear();
    out.extend_from_slice(b"100 ");
    write_cos_value(&CosValue::Real(-1e-12), &mut out);
    assert_eq!(String::from_utf8_lossy(&out), "100 0");

    // CosValue::Str uppercase hex encoding
    out.clear();
    write_cos_value(&CosValue::Str(Vec::new()), &mut out);
    assert_eq!(String::from_utf8_lossy(&out), "<>");

    out.clear();
    write_cos_value(&CosValue::Str(vec![0x00, 0x0A, 0x41, 0xFE, 0xFF]), &mut out);
    assert_eq!(String::from_utf8_lossy(&out), "<000A41FEFF>");

    // CosValue::Int formatting
    for (n, expected) in [
        (0, "0"),
        (42, "42"),
        (-123456, "-123456"),
        (i64::MIN, "-9223372036854775808"),
        (i64::MAX, "9223372036854775807"),
    ] {
        out.clear();
        write_cos_value(&CosValue::Int(n), &mut out);
        assert_eq!(String::from_utf8_lossy(&out), expected);
    }

    // CosValue::Ref formatting
    out.clear();
    write_cos_value(&CosValue::Ref(12, 0), &mut out);
    assert_eq!(String::from_utf8_lossy(&out), "12 0 R");

    out.clear();
    write_cos_value(&CosValue::Ref(999, 65535), &mut out);
    assert_eq!(String::from_utf8_lossy(&out), "999 65535 R");
}

#[test]
fn underlay_preserves_annots_group_and_blocks_cross_page_leak() {
    let stream = b"BT /F1 14 Tf 72 700 Td (Hello) Tj ET\n";
    let content = stream_obj("", stream);
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R 8 0 R] /Count 2 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R /Annots [6 0 R 7 0 R] /Group << /Type /Group /S /Transparency /CS /DeviceRGB >> >>".to_vec(),
        ),
        (4, content),
        (
            5,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Times#20New#20Roman >>".to_vec(),
        ),
        // Ink annotation with /P back-reference to Page 0 (3 0 R)
        (
            6,
            b"<< /Type /Annot /Subtype /Ink /Rect [10 10 90 90] /P 3 0 R >>".to_vec(),
        ),
        // Link annotation referencing Page 1 (8 0 R) — must NOT clone Page 1 into single-page underlay
        (
            7,
            b"<< /Type /Annot /Subtype /Link /Rect [10 100 90 120] /Dest [8 0 R /Fit] >>".to_vec(),
        ),
        (
            8,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R >>".to_vec(),
        ),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("nodes");
    session.promote_node(0, &nodes[0].id).expect("promote");
    let previews = session.build_layer_preview_pdfs(0).expect("layer previews");

    let underlay_str = String::from_utf8_lossy(&previews.underlay_pdf);
    assert!(
        underlay_str.contains("/Times#20New#20Roman"),
        "Spaced BaseFont name must remain escaped"
    );
    assert!(
        underlay_str.contains("/Annots"),
        "Underlay must preserve /Annots"
    );
    assert!(
        underlay_str.contains("/Group"),
        "Underlay must preserve /Group"
    );
    assert!(
        underlay_str.contains("/Subtype /Ink"),
        "Ink annotation cloned"
    );
    assert!(
        underlay_str.contains("[null /Fit]"),
        "Cross-page /Dest ref neutralized to null"
    );

    let ur = PdfDocumentReader::parse(&previews.underlay_pdf).expect("parse underlay");
    assert_eq!(ur.page_count(), 1);
}

#[test]
fn type3_fontmatrix_scales_widths_and_type0_missing_space_emits_pure_tj() {
    // 1. Synthetic Type3 font with Chrome Skia 1/2048 FontMatrix
    let t3_stream = b"BT /F5 24 Tf 72 700 Td <31> Tj ET\n";
    let t3_cmap = b"/CIDInit /ProcSet findresource begin 12 dict begin begincmap 1 beginbfchar <31> <004D> endbfchar endcmap CMapName currentdict /CMap defineresource pop end end";
    let t3_content = stream_obj("", t3_stream);
    let t3_cmap_obj = stream_obj("", t3_cmap);
    let t3_pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F5 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, t3_content),
        (
            5,
            b"<< /Type /Font /Subtype /Type3 /FontMatrix [0.00048828125 0 0 -0.00048828125 0 0] /FirstChar 49 /LastChar 88 /Widths [1794 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 692] /Encoding << /Type /Encoding /Differences [49 /g31 88 /g58] >> /ToUnicode 6 0 R /FontDescriptor 7 0 R >>".to_vec(),
        ),
        (6, t3_cmap_obj),
        (
            7,
            b"<< /Type /FontDescriptor /FontName /Roboto-Bold /FontWeight 700 >>".to_vec(),
        ),
    ]);

    let reader = PdfDocumentReader::parse(&t3_pdf).expect("parse type3");
    let page = reader.page(&t3_pdf, 0).unwrap();
    let f5_val = reader
        .resolve(&t3_pdf, page.resources.get("Font").unwrap())
        .unwrap()
        .as_dict()
        .unwrap()
        .get("F5")
        .and_then(|v| reader.resolve(&t3_pdf, v))
        .unwrap();
    let f5 = crate::text::font::PdfFontHandle::from_pdf_font_dict_with_source(
        "F5", &f5_val, &reader, &t3_pdf, None,
    );
    assert!(f5.is_type3);
    assert!(
        f5.is_bold,
        "Type3 must inherit bold from FontDescriptor /FontWeight 700"
    );
    let m_width = f5.pdf_width_1000_for_char('M');
    assert!(
        (m_width - 875.97656).abs() < 0.2,
        "1794 * (1/2048) * 1000 = 875.98, got {m_width}"
    );
    assert!(
        f5.encode_char('X').is_none(),
        "Unmapped 'X' must NOT fall back to WinAnsi 0x58 (/g58)"
    );

    // 2. Synthetic Type0 font with /DW 777 and missing space: "D" -> "D X" must emit pure TJ spacing
    let t0_stream = b"BT /FT12 12 Tf 72 700 Td <0027> Tj ET\n";
    let t0_cmap = b"/CIDInit /ProcSet findresource begin 12 dict begin begincmap 2 beginbfchar <0027> <0044> <003B> <0058> endbfchar endcmap CMapName currentdict /CMap defineresource pop end end";
    let t0_content = stream_obj("", t0_stream);
    let t0_cmap_obj = stream_obj("", t0_cmap);
    let t0_pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /FT12 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, t0_content),
        (
            5,
            b"<< /Type /Font /Subtype /Type0 /BaseFont /ABCDEF+TimesNewRomanPS-BoldMT /Encoding /Identity-H /DescendantFonts [6 0 R] /ToUnicode 7 0 R >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /Font /Subtype /CIDFontType2 /BaseFont /ABCDEF+TimesNewRomanPS-BoldMT /DW 777 /W [39 [722] 59 [722]] /CIDToGIDMap /Identity >>".to_vec(),
        ),
        (7, t0_cmap_obj),
    ]);

    let mut session = PdfSession::open(Arc::new(t0_pdf), None).expect("open type0");
    let nodes = session.list_text_nodes(0).expect("nodes");
    assert_eq!(nodes[0].text, "D");
    session
        .replace_text(0, &nodes[0].id, "D X".to_string(), 3, None, 1000)
        .expect("replace");
    let layout = session.get_layout(&nodes[0].id).expect("layout");
    assert_eq!(layout.glyphs.len(), 3);
    assert!(
        layout.glyphs[1].encoded_bytes.is_empty(),
        "Missing Type0 space emits pure TJ gap"
    );
    assert!(
        (layout.glyphs[1].shaped_advance_1000 - 250.0).abs() < 1.0,
        "Times Bold missing space uses 250 em, not /DW 777 or 0"
    );
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let sr = PdfDocumentReader::parse(&saved).expect("parse saved");
    let ss = sr
        .read_page_content_bytes(&saved, sr.page(&saved, 0).unwrap())
        .expect("stream");
    let s = String::from_utf8_lossy(&ss);
    assert!(
        s.contains("<0027> -250.0 <003B>"),
        "Expected pure TJ space advance, got: {s}"
    );
}

fn build_custom_stream_pdf(stream: &str) -> Vec<u8> {
    build_single_page_helvetica_pdf(stream.as_bytes(), 612.0, 792.0, false, false)
}

#[test]
fn multi_span_same_baseline_grouping_absorbs_bridge_ws_and_excludes_trailing_ws() {
    // Mirrors EXP4 / Word PDFs: leading ws op, two contiguous baseline fragments with a
    // bridge space op, and a trailing ws op inside /P BDC ... EMC.
    let stream = concat!(
        "/P <</MCID 1>> BDC\n",
        "BT /F1 12 Tf 1 0 0 1 60 700 Tm ( ) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (3.1 Original ) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 144 700 Tm (Workflow) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 200 700 Tm ( ) Tj ET\n",
        "EMC\n",
        "BT /F1 12 Tf 1 0 0 1 72 660 Tm (Untouched sibling line) Tj ET\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(
        nodes.len(),
        2,
        "Leading/trailing ws ops must be excluded and contiguous baseline spans merged, got: {:?}",
        nodes.iter().map(|n| &n.text).collect::<Vec<_>>()
    );
    assert_eq!(nodes[0].text, "3.1 Original Workflow");
    assert_eq!(nodes[1].text, "Untouched sibling line");

    // Promote grouped node -> underlay must suppress ALL constituent op_spans with `3 Tr`
    session.promote_node(0, &nodes[0].id).expect("promote");
    let previews = session.build_layer_preview_pdfs(0).expect("layer previews");
    let ur = PdfDocumentReader::parse(&previews.underlay_pdf).expect("parse underlay");
    let us = ur
        .read_page_content_bytes(
            &previews.underlay_pdf,
            ur.page(&previews.underlay_pdf, 0).unwrap(),
        )
        .expect("underlay stream");
    let ustr = String::from_utf8_lossy(&us);
    assert!(
        ustr.matches("3 Tr").count() >= 2,
        "Both constituent spans of grouped line must be suppressed with 3 Tr, got:\n{ustr}"
    );

    // Edit and save -> op_spans[0] updated, op_spans[1] removed cleanly without breaking BDC..EMC
    session
        .replace_text(
            0,
            &nodes[0].id,
            "3.1 Updated Workflow".to_string(),
            20,
            None,
            1000,
        )
        .expect("replace");
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list after");
    assert!(
        after.iter().any(|n| n.text == "3.1 Updated Workflow"),
        "Edited grouped line must round-trip cleanly, got: {:?}",
        after.iter().map(|n| &n.text).collect::<Vec<_>>()
    );
    assert!(
        after.iter().any(|n| n.text == "Untouched sibling line"),
        "Sibling line must remain intact"
    );
    assert!(
        !after.iter().any(|n| n.text.contains("Original")),
        "Old second span must be removed cleanly"
    );
}

#[test]
fn multi_span_table_barriers_prevent_cross_cell_merging() {
    // 1. Disjoint narrow clip rects separated by 0.48 pt (narrow clip geometry)
    // 2. Vertical stroked divider line between two same-baseline fragments
    // 3. Wide horizontal column gap (> 1.85 * space_w)
    let stream = concat!(
        "q 37.8 680 33.984 24 re W* n BT /F1 12 Tf 1 0 0 1 42 690 Tm (1.) Tj ET Q\n",
        "q 72.264 680 405.31 24 re W* n BT /F1 12 Tf 1 0 0 1 76 690 Tm (What is Docker?) Tj ET Q\n",
        "q 120 630 m 120 660 l S Q\n",
        "BT /F1 12 Tf 1 0 0 1 72 640 Tm (LeftCell) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 124 640 Tm (RightCell) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 600 Tm (ColA) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 260 600 Tm (ColB) Tj ET\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let texts: Vec<&str> = nodes.iter().map(|n| n.text.as_str()).collect();
    assert!(
        texts.contains(&"1."),
        "Col 1 '1.' must remain separate: {texts:?}"
    );
    assert!(
        texts.contains(&"What is Docker?"),
        "Col 2 'What is Docker?' must remain separate: {texts:?}"
    );
    assert!(
        texts.contains(&"LeftCell") && texts.contains(&"RightCell"),
        "Vertical divider must block merging LeftCell and RightCell: {texts:?}"
    );
    assert!(
        texts.contains(&"ColA") && texts.contains(&"ColB"),
        "Wide horizontal gap must block merging ColA and ColB: {texts:?}"
    );
}

#[test]
fn mixed_style_runs_preserved_on_edit_and_noop_revert() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Strengthen ) Tj ET\n",
        "BT /F2 12 Tf 1 0 0 1 134 700 Tm (Java skills) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 194.05 700 Tm (.) Tj ET\n",
    );
    let content = stream_obj("", stream.as_bytes());
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R /F2 6 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
        (
            6,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>".to_vec(),
        ),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf.clone()), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    assert_eq!(nodes[0].text, "Strengthen Java skills.");
    let nid = nodes[0].id.clone();

    // Text-only edit inside the bold run must preserve all 3 runs (regular, bold, regular)
    session
        .replace_text(
            0,
            &nid,
            "Strengthen Rust skills.".to_string(),
            23,
            None,
            1000,
        )
        .expect("replace");
    {
        let scene = session.get_page_scene(0).expect("scene");
        let tf = scene.find_text_node(&nid).expect("node");
        assert_eq!(
            tf.runs.len(),
            3,
            "Mixed regular+bold+regular runs must be preserved"
        );
        assert!(!tf.runs[0].is_bold);
        assert!(tf.runs[1].is_bold);
        assert!(!tf.runs[2].is_bold);
    }

    // Reverting back to original text must restore runs == original_runs -> byte-identical No-Op save
    session
        .replace_text(
            0,
            &nid,
            "Strengthen Java skills.".to_string(),
            23,
            None,
            2000,
        )
        .expect("revert");
    let saved_noop = session
        .compile_save(SaveMode::Incremental)
        .expect("noop save");
    assert_eq!(
        saved_noop, pdf,
        "Reverting a mixed-style grouped line to original text must produce byte-identical PDF"
    );
}

#[test]
fn multi_span_transform_move_relocates_all_constituent_spans() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Hello ) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 108 700 Tm (World) Tj ET\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    assert_eq!(nodes[0].text, "Hello World");
    let orig_left = nodes[0].left_pt;
    let orig_top = nodes[0].top_pt;

    session
        .transform_node(0, &nodes[0].id, 24.0, 18.0, 1.0, 1.0, 1000)
        .expect("transform");
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list after");
    assert_eq!(after.len(), 1);
    assert_eq!(after[0].text, "Hello World");
    assert!((after[0].left_pt - (orig_left + 24.0)).abs() < 1.5);
    assert!((after[0].top_pt - (orig_top + 18.0)).abs() < 1.5);
}

#[test]
fn direct_show_followed_by_td_preserves_tlm_and_tm_independently() {
    // Example fragmented TJ/Td sequence: (CONT)Tj -> 1.753 0 Td -> (ACT)Tj -> direct ( )Tj -> 4.22 -1.626 Td -> (BUSINESS)Tj.
    // Removing secondary span (ACT)Tj must NOT overwrite T_lm with text_matrix_after, or
    // the subsequent 4.22 -1.626 Td shifts (BUSINESS)Tj right by +width("ACT").
    let stream = concat!(
        "BT\n",
        "/F1 1 Tf 0.091 Tc -0.091 Tw 44.3069 0 0 44.3069 297.4937 547.5817 Tm\n",
        "(CONT)Tj\n",
        "0 Tw 3.197 0 Td\n",
        "(ACT)Tj\n",
        "( )Tj\n",
        "4.22 -1.626 Td\n",
        "(BUSINESS)Tj\n",
        "ET\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let before = session.list_text_nodes(0).expect("list before");
    let contact = before
        .iter()
        .find(|n| n.text == "CONTACT")
        .expect("grouped CONTACT node");
    let biz_before = before
        .iter()
        .find(|n| n.text == "BUSINESS")
        .expect("BUSINESS sibling node");

    session
        .replace_text(0, &contact.id, "CONTACT!".to_string(), 8, None, 1000)
        .expect("replace CONTACT");
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list after");
    assert!(after.iter().any(|n| n.text == "CONTACT!"));
    let biz_after = after
        .iter()
        .find(|n| n.text == "BUSINESS")
        .expect("BUSINESS sibling after save");
    assert!(
        (biz_after.left_pt - biz_before.left_pt).abs() < 0.05
            && (biz_after.top_pt - biz_before.top_pt).abs() < 0.05,
        "BUSINESS sibling shifted from ({:.3}, {:.3}) to ({:.3}, {:.3})!",
        biz_before.left_pt,
        biz_before.top_pt,
        biz_after.left_pt,
        biz_after.top_pt
    );
}

fn decode_mtrd_v2_caret_and_verify_outlines(
    bytes: &[u8],
    host_outline_cache: &mut std::collections::HashSet<u32>,
) -> (u32, Vec<(u32, f32)>) {
    assert!(
        bytes.len() >= 32,
        "MTRD v2 buffer too short: {}",
        bytes.len()
    );
    let magic = u32::from_le_bytes(bytes[0..4].try_into().unwrap());
    let version = u16::from_le_bytes(bytes[4..6].try_into().unwrap());
    assert_eq!(magic, MAGIC, "Expected MTRD magic");
    assert_eq!(version, 2, "Expected MTRD v2");
    let outline_count = u32::from_le_bytes(bytes[16..20].try_into().unwrap()) as usize;
    let glyph_count = u32::from_le_bytes(bytes[20..24].try_into().unwrap()) as usize;
    let caret_count = u32::from_le_bytes(bytes[24..28].try_into().unwrap()) as usize;

    let mut pos = 32usize;
    for _ in 0..outline_count {
        let outline_id = u32::from_le_bytes(bytes[pos..pos + 4].try_into().unwrap());
        pos += 4;
        let op_count = u32::from_le_bytes(bytes[pos..pos + 4].try_into().unwrap()) as usize;
        pos += 4;
        assert!(
            op_count > 0,
            "Outline {outline_id} must contain vector path ops"
        );
        for _ in 0..op_count {
            let tag = bytes[pos];
            pos += 1;
            pos += match tag {
                0 | 1 => 8, // MoveTo / LineTo (2 x f32)
                2 => 16,    // QuadTo (4 x f32)
                3 => 24,    // CubicTo (6 x f32)
                4 => 0,     // Close
                other => panic!("Unexpected MTRD outline op tag {other}"),
            };
        }
        host_outline_cache.insert(outline_id);
    }

    let mut visible_glyphs = 0u32;
    for _ in 0..glyph_count {
        let outline_id = u32::from_le_bytes(bytes[pos..pos + 4].try_into().unwrap());
        let char_utf16 = u16::from_le_bytes(bytes[pos + 28..pos + 30].try_into().unwrap());
        if char_utf16 != b' ' as u16 && char_utf16 != b'\t' as u16 {
            assert!(
                outline_id != 0 && host_outline_cache.contains(&outline_id),
                "Visible glyph '{}' (U+{char_utf16:04X}) must reference a synced outline_id, got {outline_id}",
                char::from_u32(char_utf16 as u32).unwrap_or('?')
            );
            visible_glyphs += 1;
        }
        pos += 44; // MTRD v2 glyph stride
    }

    let mut carets = Vec::with_capacity(caret_count);
    for _ in 0..caret_count {
        let char_idx = u32::from_le_bytes(bytes[pos..pos + 4].try_into().unwrap());
        let x_pt = f32::from_le_bytes(bytes[pos + 4..pos + 8].try_into().unwrap());
        carets.push((char_idx, x_pt));
        pos += 20;
    }
    (visible_glyphs, carets)
}

#[test]
fn sequential_multi_edit_round_trip_reloads_and_emits_moving_caret_and_fresh_underlay() {
    // Edit #1: Open PDF -> edit Line 1 ("Top Heading") -> incremental save
    let source = Arc::new(sample_multiline_inherited_resources_pdf());
    let mut session1 = PdfSession::open(source, None).expect("open session1");
    let nodes1 = session1.list_text_nodes(0).expect("list session1");
    let line1 = nodes1
        .iter()
        .find(|n| n.text == "Top Heading")
        .expect("line 1");
    session1.promote_node(0, &line1.id).expect("promote line 1");
    session1
        .replace_text(0, &line1.id, "Edited Heading".to_string(), 14, None, 1000)
        .expect("edit line 1");
    let saved_after_edit1 = session1
        .compile_save(SaveMode::Incremental)
        .expect("commit edit 1");

    // Edit #2: Reopen cleanly from committed revision -> locate Line 2 -> promote -> fresh 3 Tr underlay -> backspace & type
    let mut session2 = PdfSession::open(Arc::new(saved_after_edit1), None).expect("open session2");
    let nodes2 = session2.list_text_nodes(0).expect("list session2");
    assert!(
        nodes2.iter().any(|n| n.text == "Edited Heading"),
        "Edit #1 must be present after session reload"
    );
    let line2 = nodes2
        .iter()
        .find(|n| n.text == "A note about fidelity")
        .expect("line 2 in session2");
    let line2_id = line2.id.clone();

    let mut host_outlines = std::collections::HashSet::new();
    let promo2 = session2.promote_node(0, &line2_id).expect("promote line 2");
    let (vis0, carets0) =
        decode_mtrd_v2_caret_and_verify_outlines(&promo2.display_list_bytes, &mut host_outlines);
    assert!(vis0 >= 15, "Promote frame must emit non-empty glyph paths");
    let end_x0 = carets0.last().expect("caret0").1;

    // Fresh 3 Tr underlay must suppress ONLY Line 2 and leave Line 1 visible
    let previews2 = session2
        .build_layer_preview_pdfs(0)
        .expect("layer_preview2");
    let ur = PdfDocumentReader::parse(&previews2.underlay_pdf).expect("parse underlay2");
    let us = ur
        .read_page_content_bytes(
            &previews2.underlay_pdf,
            ur.page(&previews2.underlay_pdf, 0).unwrap(),
        )
        .expect("underlay2 stream");
    let ustr = String::from_utf8_lossy(&us);
    assert!(
        ustr.contains("3 Tr\n(A note about fidelity) Tj\n0 Tr"),
        "Edit #2 underlay must suppress Line 2 with 3 Tr, got:\n{ustr}"
    );

    // Backspace 1: "A note about fidelit"
    let bs1 = session2
        .replace_text(
            0,
            &line2_id,
            "A note about fidelit".to_string(),
            20,
            None,
            2000,
        )
        .expect("backspace 1");
    let (vis_bs1, carets_bs1) =
        decode_mtrd_v2_caret_and_verify_outlines(&bs1.display_list_bytes, &mut host_outlines);
    assert_eq!(vis_bs1, vis0 - 1, "Backspace must drop 1 visible glyph");
    let end_x_bs1 = carets_bs1.last().expect("caret_bs1").1;
    assert!(
        end_x_bs1 < end_x0 - 1.0,
        "Backspace #1 must move caret X left: {end_x_bs1} vs {end_x0}"
    );

    // Backspace 2: "A note about fideli"
    let bs2 = session2
        .replace_text(
            0,
            &line2_id,
            "A note about fideli".to_string(),
            19,
            None,
            2100,
        )
        .expect("backspace 2");
    let (_, carets_bs2) =
        decode_mtrd_v2_caret_and_verify_outlines(&bs2.display_list_bytes, &mut host_outlines);
    let end_x_bs2 = carets_bs2.last().expect("caret_bs2").1;
    assert!(
        end_x_bs2 < end_x_bs1 - 1.0,
        "Backspace #2 must continue moving caret X left: {end_x_bs2} vs {end_x_bs1}"
    );

    // Type new characters: "A note about fideliZ!"
    let typed = session2
        .replace_text(
            0,
            &line2_id,
            "A note about fideliZ!".to_string(),
            21,
            None,
            2200,
        )
        .expect("type chars");
    let (vis_typed, carets_typed) =
        decode_mtrd_v2_caret_and_verify_outlines(&typed.display_list_bytes, &mut host_outlines);
    assert!(
        vis_typed > vis_bs1 - 1,
        "Typed characters must emit synced vector paths"
    );
    let end_x_typed = carets_typed.last().expect("caret_typed").1;
    assert!(
        end_x_typed > end_x_bs2 + 2.0,
        "Typing must advance caret X right: {end_x_typed} vs {end_x_bs2}"
    );

    // Commit #2 and reopen: BOTH Edit #1 and Edit #2 must persist cleanly
    let saved_after_edit2 = session2
        .compile_save(SaveMode::Incremental)
        .expect("commit edit 2");
    let mut session3 = PdfSession::open(Arc::new(saved_after_edit2), None).expect("open session3");
    let nodes3 = session3.list_text_nodes(0).expect("list session3");
    assert!(nodes3.iter().any(|n| n.text == "Edited Heading"));
    assert!(nodes3.iter().any(|n| n.text == "A note about fideliZ!"));
    assert!(nodes3.iter().any(|n| n.text == "Sibling line stays locked"));
}

#[test]
fn zero_width_word_placeholder_emits_compensating_tj_adjustment() {
    // Mirrors an unembedded TimesNewRomanPS-BoldMT `/Widths` array
    // where unused letters (e.g. 'F' = 70) have an explicit literal `0` width entry.
    let mut widths = Vec::new();
    for code in 32u32..=122u32 {
        let w = if code == b'F' as u32 {
            0
        } else if code == b' ' as u32 {
            250
        } else {
            556
        };
        widths.push(w.to_string());
    }
    let widths_str = widths.join(" ");
    let stream = b"BT /F3 24 Tf 1 0 0 1 72 600 Tm (Year - Plan) Tj ET\n";
    let content = stream_obj("", stream);
    let font_obj = format!(
        "<< /Type /Font /Subtype /TrueType /BaseFont /TimesNewRomanPS-BoldMT /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 122 /Widths [ {widths_str} ] >>"
    );
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F3 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content),
        (5, font_obj.into_bytes()),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open Word zero-width PDF");
    let nodes = session.list_text_nodes(0).expect("list");
    let nid = nodes[0].id.clone();
    session
        .replace_text(0, &nid, "Year Flat Plan".to_string(), 14, None, 1000)
        .expect("replace with F");

    let layout = session.get_layout(&nid).expect("layout");
    let f_glyph = layout
        .glyphs
        .iter()
        .find(|g| g.char_utf16 == b'F' as u16)
        .expect("'F' glyph");
    assert_eq!(
        f_glyph.font_key.as_ref(),
        "F3",
        "Unembedded Word font must keep /F3"
    );
    assert_eq!(
        f_glyph.pdf_width_1000, 0.0,
        "Emitted PDF width must match Word's literal 0.0 /Widths[70] entry"
    );
    assert!(
        (f_glyph.shaped_advance_1000 - 611.0).abs() < 1.0,
        "Visual shaped advance must use Times-Bold AFM width (611.0), got {}",
        f_glyph.shaped_advance_1000
    );

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let reader = PdfDocumentReader::parse(&saved).expect("parse saved");
    let saved_stream = reader
        .read_page_content_bytes(&saved, reader.page(&saved, 0).unwrap())
        .expect("saved stream");
    let stream_str = String::from_utf8_lossy(&saved_stream);
    assert!(
        stream_str.contains("46> -611.0 <6C6174"),
        "Compiler must emit compensating -611.0 TJ shift right after zero-width 'F' (<46>), got:\n{stream_str}"
    );
}

#[test]
fn type0_partial_encoding_extends_the_original_truetype_program() {
    // Mirrors a subsetted Type0 `Identity-H` TimesNewRomanPS-BoldMT font
    // that contains 'D' (CID 39) and 'E' (CID 40) but omits '!' from the subset.
    let tounicode = concat!(
        "/CIDInit /ProcSet findresource begin\n",
        "12 dict begin begincmap\n",
        "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n",
        "3 beginbfchar\n",
        "<0003> <0020>\n",
        "<0027> <0044>\n",
        "<0028> <0045>\n",
        "endbfchar\n",
        "endcmap end end\n",
    );
    let stream = b"BT /FT12 14 Tf 1 0 0 1 72 700 Tm <00270028> Tj ET\n";

    let content = stream_obj("", stream);
    let cmap_obj = stream_obj("", tounicode.as_bytes());
    // The embedded program includes ! and Ł even though the PDF mapping omits them.
    let program = crate::text::std14::bundled_ttf_bytes(None, true, false, true, false);
    let font_file = stream_obj("", program);
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /FT12 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content),
        (
            5,
            b"<< /Type /Font /Subtype /Type0 /BaseFont /ESHXQI+TimesNewRomanPS-BoldMT /Encoding /Identity-H /DescendantFonts [6 0 R] /ToUnicode 7 0 R >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /Font /Subtype /CIDFontType2 /BaseFont /ESHXQI+TimesNewRomanPS-BoldMT /FontDescriptor 8 0 R /DW 777 /W [3 [250] 39 [722 667]] /CIDToGIDMap /Identity >>".to_vec(),
        ),
        (7, cmap_obj),
        (8, b"<< /Type /FontDescriptor /FontFile2 9 0 R >>".to_vec()),
        (9, font_file),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open Type0 subset PDF");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes[0].text, "DE");
    let nid = nodes[0].id.clone();

    session
        .replace_text(0, &nid, "DE!Ł".to_string(), 4, None, 1000)
        .expect("append '!'");

    let layout = session.get_layout(&nid).expect("layout");
    let bang = layout
        .glyphs
        .iter()
        .find(|g| g.char_utf16 == b'!' as u16)
        .expect("'!' glyph");
    let exact_resource = bang.font_key.clone();
    assert!(exact_resource.starts_with("MattarExact_"));
    assert!(bang.embedded_subset_program.is_some());
    assert_eq!(bang.encoded_bytes, vec![0, 0x21]);
    assert!(bang.subset_missing);
    assert_ne!(
        bang.outline_id, 0,
        "Existing embedded '!' must produce a vector outline"
    );

    assert!(session.check_text_edit_fidelity(0, &nid).is_none());
    assert!(session.compile_preview_page(0).is_ok());

    for mode in [SaveMode::Incremental, SaveMode::FullOptimize] {
        let saved = session.compile_save(mode).expect("compile save");
        let reader = PdfDocumentReader::parse(&saved).expect("parse saved");
        let page = reader.page(&saved, 0).expect("page 0");
        let font_dict = page
            .resources
            .get("Font")
            .and_then(|v| reader.resolve(&saved, v))
            .and_then(|v| v.as_dict().cloned())
            .expect("Font dict");
        let fb_font = font_dict
            .get(exact_resource.as_ref())
            .and_then(|v| reader.resolve(&saved, v))
            .and_then(|v| v.as_dict().cloned())
            .expect("Injected original-font resource");
        assert_eq!(
            fb_font.get("Subtype").and_then(|v| v.as_name()),
            Some("Type0")
        );
        assert_eq!(
            fb_font.get("Encoding").and_then(|v| v.as_name()),
            Some("Identity-H")
        );

        let descendant = reader
            .resolve(&saved, &fb_font["DescendantFonts"].as_array().unwrap()[0])
            .unwrap();
        let descriptor = reader
            .resolve(&saved, &descendant.as_dict().unwrap()["FontDescriptor"])
            .unwrap();
        let program = reader
            .resolve(&saved, &descriptor.as_dict().unwrap()["FontFile2"])
            .unwrap();
        let bytes = reader.decode_stream(&saved, &program).unwrap();
        let face = rustybuzz::ttf_parser::Face::parse(&bytes, 0).unwrap();
        // Two injected glyphs, .notdef, and any components of those glyphs.
        assert!((3..=12).contains(&face.number_of_glyphs()));
        let saved_stream = reader
            .read_page_content_bytes(&saved, page)
            .expect("stream");
        let stream_str = String::from_utf8_lossy(&saved_stream);
        assert!(
            stream_str.contains(&format!("/{exact_resource}")) && stream_str.contains("0021"),
            "Saved stream must use an original-font glyph rather than .notdef, got:\n{stream_str}"
        );
        assert!(
            !stream_str.contains("<0000>"),
            "Must never emit .notdef <0000> for WinAnsi fallback glyph"
        );

        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved");
        let after = reopened.list_text_nodes(0).expect("list after");
        assert!(
            after.iter().any(|n| n.text == "DE!Ł"),
            "Reopened PDF must extract 'DE!' cleanly, got: {:?}",
            after.iter().map(|n| &n.text).collect::<Vec<_>>()
        );
        reopened
            .replace_text(0, &after[0].id, "DE!ŁČ".into(), 5, None, 2000)
            .unwrap();
        let saved_again = reopened.compile_save(mode).unwrap();
        let mut final_doc = PdfSession::open(Arc::new(saved_again), None).unwrap();
        assert!(
            final_doc
                .list_text_nodes(0)
                .unwrap()
                .iter()
                .any(|n| n.text == "DE!ŁČ")
        );
    }
}

#[test]
fn small_scale_tm_ctm_preserves_exact_live_and_committed_font_size() {
    // Scaled Y-flip example: CTM scale 0.94061756 + Y-flip + Tm 0.05 0 0 -0.05 + 439 Tf.
    // Combined scale is 0.047030878 (< 0.05); clamping scale_x/scale_y to 0.05 shrank live
    // preview glyphs by 6.3% compared to the committed PDF's `20.6466 Tf`.
    let stream = concat!(
        "q 0.94061756 0 0 0.94061756 0 0 cm\n",
        "q 1 0 0 -1 0 842.5 cm\n",
        "BT /F1 439 Tf 0.05 0 0 -0.05 202.559 191.209 Tm (AB) Tj ET\n",
        "Q Q\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open small-scale PDF");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    let nid = nodes[0].id.clone();

    session
        .replace_text(0, &nid, "AB!".to_string(), 3, None, 1000)
        .expect("edit");
    let layout = session.get_layout(&nid).expect("layout");
    let expected_size = 439.0f32 * 0.05 * 0.94061756; // 20.646555 pt
    assert!(
        (layout.glyphs[0].font_size_pt - expected_size).abs() < 0.05,
        "Expected font_size_pt ~ {expected_size:.4}, got {:.4}",
        layout.glyphs[0].font_size_pt
    );
    // Helvetica 'A' AFM width = 667 -> visual advance must equal (667/1000) * expected_size
    // AND the distance between glyph[0].x_pt and glyph[1].x_pt must match it without 6.3% clamp error!
    let expected_adv = (667.0 / 1000.0) * expected_size;
    let actual_step = layout.glyphs[1].x_pt - layout.glyphs[0].x_pt;
    assert!(
        (actual_step - expected_adv).abs() < 0.05,
        "Live glyph step ({actual_step:.4} pt) diverged from committed advance ({expected_adv:.4} pt) due to scale clamp!"
    );
}

#[test]
fn multi_run_color_preserved_across_keystroke_delete_and_retype() {
    // Two differently colored runs on the same baseline: BLACK "CONF " + BLUE "2026".
    let stream = concat!(
        "BT\n",
        "/F1 18 Tf\n",
        "1 0 0 1 72 700 Tm\n",
        "0 0 0 rg\n",
        "(CONF ) Tj\n",
        "0.0 0.1843 0.5961 rg\n",
        "(2026) Tj\n",
        "ET\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open multi-color PDF");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    assert_eq!(nodes[0].text, "CONF 2026");
    let nid = nodes[0].id.clone();

    session.promote_node(0, &nid).expect("promote");
    let blue_orig = session.get_layout(&nid).expect("init layout").glyphs[5].color_argb;
    assert_ne!(blue_orig, 0xFF00_0000, "Second run must start BLUE");

    // Simulate keystroke-by-keystroke backspacing ALL of "2026" -> "CONF ", then typing "2027"
    for (step, text) in [
        "CONF 202",
        "CONF 20",
        "CONF 2",
        "CONF ",
        "CONF 2",
        "CONF 20",
        "CONF 202",
        "CONF 2027",
    ]
    .iter()
    .enumerate()
    {
        session
            .replace_text(
                0,
                &nid,
                (*text).to_string(),
                text.len(),
                None,
                1000 + step as u64 * 50,
            )
            .expect("keystroke replace");
    }

    let live = session.get_layout(&nid).expect("live layout after retype");
    assert_eq!(live.glyphs.len(), 9);
    assert_eq!(
        live.glyphs[0].color_argb, 0xFF00_0000,
        "'C' must stay BLACK"
    );
    for (offset, glyph) in live.glyphs[5..9].iter().enumerate() {
        let i = offset + 5;
        assert_eq!(
            glyph.color_argb, blue_orig,
            "Retyped glyph[{i}] must retain BLUE color in live edit, not flip to BLACK"
        );
    }

    // Also test replacing with a completely different digit after emptying the blue run ("CONF " -> "CONF 3")
    session
        .replace_text(0, &nid, "CONF ".to_string(), 5, None, 2000)
        .expect("clear blue");
    session
        .replace_text(0, &nid, "CONF 3".to_string(), 6, None, 2050)
        .expect("type 3");
    let after_diff_digit = session.get_layout(&nid).expect("layout after 3");
    assert_eq!(
        after_diff_digit.glyphs[5].color_argb, blue_orig,
        "New digit '3' must inherit BLUE run"
    );

    // Also test a two-region edit (modify BLACK prefix, then delete+retype BLUE suffix)
    session
        .replace_text(0, &nid, "CONF 2027".to_string(), 9, None, 2100)
        .expect("restore");
    session
        .replace_text(0, &nid, "XONF 2027".to_string(), 1, None, 2200)
        .expect("edit prefix");
    session
        .replace_text(0, &nid, "XONF ".to_string(), 5, None, 2250)
        .expect("clear blue 2");
    session
        .replace_text(0, &nid, "XONF 2028".to_string(), 9, None, 2300)
        .expect("retype 2028");
    let two_region = session.get_layout(&nid).expect("two-region layout");
    assert_eq!(
        two_region.glyphs[0].color_argb, 0xFF00_0000,
        "Edited prefix must stay BLACK"
    );
    for (offset, glyph) in two_region.glyphs[5..9].iter().enumerate() {
        let i = offset + 5;
        assert_eq!(
            glyph.color_argb, blue_orig,
            "Edited suffix[{i}] must stay BLUE"
        );
    }

    // Commit & verify round-trip matches live edit
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let nodes2 = reopened.list_text_nodes(0).expect("list reopened");
    assert_eq!(nodes2[0].text, "XONF 2028");
    reopened
        .promote_node(0, &nodes2[0].id)
        .expect("promote reopened");
    let committed_layout = reopened
        .get_layout(&nodes2[0].id)
        .expect("committed layout");
    assert_eq!(committed_layout.glyphs[0].color_argb, 0xFF00_0000);
    assert_eq!(committed_layout.glyphs[8].color_argb, blue_orig);
}

#[test]
fn type3_char_procs_extract_native_vector_outlines_with_font_matrix() {
    // Minimal Chrome/Skia-style Type 3 font with negative Y FontMatrix (1/2048, -1/2048)
    // and vector CharProcs (`d1`, `m`, `l`, `h`, `f`) for 'A' (code 1 -> /gA) and 'B' (code 2 -> /gB).
    let glyph_a = b"1200 0 100 -1500 1100 0 d1\n100 0 m 1100 0 l 600 -1500 l h f\n";
    let glyph_b = b"1200 0 100 -1500 1100 0 d1\n100 -1500 1000 1500 re f\n";
    let cmap = concat!(
        "/CIDInit /ProcSet findresource begin\n",
        "12 dict begin begincmap\n",
        "1 begincodespacerange <00> <FF> endcodespacerange\n",
        "2 beginbfchar\n",
        "<01> <0041>\n",
        "<02> <0042>\n",
        "endbfchar\n",
        "endcmap end end\n",
    );
    let page_stream = b"BT /F9 20 Tf 1 0 0 1 72 700 Tm <0102> Tj ET\n";

    let s4 = stream_obj("", page_stream);
    let s7 = stream_obj("", glyph_a);
    let s8 = stream_obj("", glyph_b);
    let s9 = stream_obj("", cmap.as_bytes());
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F9 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, s4),
        (
            5,
            b"<< /Type /Font /Subtype /Type3 /FontMatrix [0.00048828125 0 0 -0.00048828125 0 0] /FirstChar 1 /LastChar 2 /Widths [1200 1200] /FontDescriptor 6 0 R /Encoding << /Type /Encoding /Differences [1 /gA /gB] >> /CharProcs << /gA 7 0 R /gB 8 0 R >> /ToUnicode 9 0 R >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /FontDescriptor /FontName /AAAAAA+Roboto-Bold /FontWeight 700 /Flags 32 >>".to_vec(),
        ),
        (7, s7),
        (8, s8),
        (9, s9),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open Type3 PDF");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    assert_eq!(nodes[0].text, "AB");
    assert!(
        nodes[0].is_bold,
        "Type3 FontDescriptor FontWeight 700 must be bold"
    );
    let nid = nodes[0].id.clone();

    session.promote_node(0, &nid).expect("promote");
    session
        .replace_text(0, &nid, "BAZ".to_string(), 3, None, 1000)
        .expect("edit Type3");
    let layout = session.get_layout(&nid).expect("Type3 live layout");
    assert_eq!(layout.glyphs.len(), 3);

    // Glyph 1 is 'A' from native Type3 /CharProcs /gA: exactly 1 MoveTo, 2 LineTo, 1 Close (triangle)
    let a_oid = layout.glyphs[1].outline_id;
    assert_ne!(a_oid, 0);
    let a_outline = layout
        .outlines
        .iter()
        .find(|o| o.outline_id == a_oid)
        .expect("Type3 /gA outline present");
    assert_eq!(
        a_outline.ops.len(),
        4,
        "Type3 /gA must emit its exact 4-op native CharProcs vector path (MoveTo, LineTo, LineTo, Close), got {:?}",
        a_outline.ops
    );
    // Verify FontMatrix Y-flip mapped y=-1500 above baseline (origin-relative visual y < 0;
    // adding glyph.baseline_pt reproduces exact visual page Y = 77.352)
    if let crate::scene::OutlineOp::LineTo(_, peak_local_vy) = a_outline.ops[2] {
        assert_eq!(
            layout.glyphs[1].style_flags & crate::display_list::STYLE_PATH_IN_PAGE_SPACE,
            0,
            "Type3 outline must be emitted in origin-relative visual space"
        );
        let peak_vy = layout.glyphs[1].baseline_pt + peak_local_vy;
        let expected_peak_vy = 792.0 - (700.0 + (1500.0 / 2048.0) * 20.0);
        assert!(
            (peak_vy - expected_peak_vy).abs() < 0.1,
            "Type3 apex visual Y ({peak_vy:.3}) must match FontMatrix*T_rm ({expected_peak_vy:.3})"
        );
    } else {
        panic!("Expected LineTo at ops[2]");
    }

    // Glyph 2 is 'Z' (absent from Type3 subset) -> must fall back cleanly to MattarStd_HelvB with outline
    assert_eq!(layout.glyphs[2].font_key.as_ref(), "MattarStd_HelvB");
    assert_ne!(layout.glyphs[2].outline_id, 0);
}

#[test]
fn std14_bold_and_serif_bundled_outlines_are_static_and_distinct() {
    use crate::text::std14::{Std14Font, bundled_outline_ttf};
    use skrifa::{FontRef, MetadataProvider};

    let helv_reg = bundled_outline_ttf(Some(Std14Font::Helvetica), false, false, false, false);
    let helv_bold = bundled_outline_ttf(Some(Std14Font::HelveticaBold), false, false, true, false);
    let times_reg = bundled_outline_ttf(Some(Std14Font::TimesRoman), true, false, false, false);

    assert_ne!(helv_reg, helv_bold, "Helvetica Bold must not alias Regular");
    assert_ne!(helv_reg, times_reg, "Times Roman must not alias Helvetica");

    let f_reg = FontRef::new(helv_reg).expect("valid LiberationSans-Regular");
    let f_bold = FontRef::new(helv_bold).expect("valid LiberationSans-Bold");
    let f_serif = FontRef::new(times_reg).expect("valid LiberationSerif-Regular");
    assert!(
        f_reg.axes().is_empty(),
        "Bundled Standard-14 outlines must be static non-variable fonts"
    );
    assert!(
        f_bold.axes().is_empty(),
        "Bundled Standard-14 Bold must be a static bold font"
    );
    assert!(
        f_serif.axes().is_empty(),
        "Bundled Standard-14 Serif must be a static serif font"
    );
}

#[test]
fn bundled_outline_ttf_and_font_handle_borrow_static_slices_without_heap_copy() {
    use crate::text::font::PdfFontHandle;
    use crate::text::std14::{
        BundledFont, Std14Font, bundled_font_ttf_bytes, bundled_outline_ttf, bundled_ttf_bytes,
    };

    for (std14, is_serif, is_mono, is_bold, is_italic) in [
        (Some(Std14Font::Helvetica), false, false, false, false),
        (Some(Std14Font::HelveticaBold), false, false, true, false),
        (Some(Std14Font::TimesRoman), true, false, false, false),
        (Some(Std14Font::CourierBoldOblique), false, true, true, true),
        (None, true, false, true, true),
        (None, false, true, false, false),
    ] {
        let outline = bundled_outline_ttf(std14, is_serif, is_mono, is_bold, is_italic);
        let expected = bundled_ttf_bytes(std14, is_serif, is_mono, is_bold, is_italic);
        assert!(
            std::ptr::eq(outline, expected),
            "bundled_outline_ttf must borrow static slice without heap copy"
        );
    }

    // Parse a minimal PDF containing both a Standard-14 font (/Helvetica-Bold) and a bundled
    // Inter font (/Inter-Bold) and verify PdfFontHandle::outline_fallback_ttf points directly to
    // the static include_bytes! slices.
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R /F2 5 0 R >> >> >>".to_vec(),
        ),
        (
            4,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>".to_vec(),
        ),
        (
            5,
            b"<< /Type /Font /Subtype /TrueType /BaseFont /Inter-Bold >>".to_vec(),
        ),
    ]);

    let reader = PdfDocumentReader::parse(&pdf).expect("parse minimal font PDF");
    let page = reader.page(&pdf, 0).expect("page 0");
    let fonts_dict = reader
        .resolve(&pdf, page.resources.get("Font").expect("Font resources"))
        .expect("resolve Font dict")
        .as_dict()
        .expect("Font dict")
        .clone();

    let f1_val = reader.resolve(&pdf, fonts_dict.get("F1").unwrap()).unwrap();
    let f1 = PdfFontHandle::from_pdf_font_dict_with_source("F1", &f1_val, &reader, &pdf, None);
    let expected_helv_bold =
        bundled_ttf_bytes(Some(Std14Font::HelveticaBold), false, false, true, false);
    assert!(
        std::ptr::eq(f1.outline_fallback_ttf, expected_helv_bold),
        "Standard-14 PdfFontHandle::outline_fallback_ttf must borrow static slice"
    );
    assert!(std::ptr::eq(f1.active_sfnt_bytes(), expected_helv_bold));

    let f2_val = reader.resolve(&pdf, fonts_dict.get("F2").unwrap()).unwrap();
    let f2 = PdfFontHandle::from_pdf_font_dict_with_source("F2", &f2_val, &reader, &pdf, None);
    let expected_inter_bold = bundled_font_ttf_bytes(BundledFont::InterBold);
    assert!(
        std::ptr::eq(f2.outline_fallback_ttf, expected_inter_bold),
        "Bundled Inter PdfFontHandle::outline_fallback_ttf must borrow static slice"
    );
    assert!(std::ptr::eq(f2.active_sfnt_bytes(), expected_inter_bold));
}

#[test]
fn multi_span_escaped_paren_line_round_trips_without_duplicate_paren() {
    // Mirrors Word's split BT emission for `PART-A (7x2=14 Marks)` in unembedded Times New Roman
    // with escaped `\(` and `\)`.
    let stream = concat!(
        "BT /F1 11.04 Tf 1 0 0 1 190.25 582.58 Tm [(PA)6(R)4(T)] TJ ET\n",
        "BT 1 0 0 1 218.45 582.58 Tm [(-)] TJ ET\n",
        "BT 1 0 0 1 221.93 582.58 Tm [(A)5( \\()] TJ ET\n",
        "BT 1 0 0 1 236.33 582.58 Tm [(7x2=14 M)-3(a)9(r)-3(k)11(s)] TJ ET\n",
        "BT 1 0 0 1 301.01 582.58 Tm [(\\))] TJ ET\n",
    );
    let content = stream_obj("", stream.as_bytes());
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content),
        (
            5,
            b"<< /Type /Font /Subtype /TrueType /BaseFont /Times#20New#20Roman /Encoding /WinAnsiEncoding >>".to_vec(),
        ),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open split-BT paren PDF");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    assert_eq!(nodes[0].text, "PART-A (7x2=14 Marks)");
    let nid = nodes[0].id.clone();

    session.promote_node(0, &nid).expect("promote");
    let previews = session.build_layer_preview_pdfs(0).expect("layer previews");
    let u_reader = PdfDocumentReader::parse(&previews.underlay_pdf).expect("parse underlay");
    let u_stream = u_reader
        .read_page_content_bytes(
            &previews.underlay_pdf,
            u_reader.page(&previews.underlay_pdf, 0).unwrap(),
        )
        .expect("underlay stream");
    let u_str = String::from_utf8_lossy(&u_stream);
    assert_eq!(
        u_str.matches("3 Tr").count(),
        5,
        "All 5 constituent BT spans must be suppressed"
    );

    session
        .replace_text(0, &nid, "PART-A (8x2=16 Marks)".to_string(), 21, None, 1000)
        .expect("edit");
    let layout = session.get_layout(&nid).expect("live layout");
    let open_parens = layout
        .glyphs
        .iter()
        .filter(|g| g.char_utf16 == '(' as u16)
        .count();
    assert_eq!(
        open_parens, 1,
        "Live layout must have exactly one '(' glyph"
    );
    assert!(
        layout
            .glyphs
            .iter()
            .filter(|g| g.char_utf16 != ' ' as u16)
            .all(|g| g.outline_id != 0),
        "All Times New Roman glyphs must emit bundled LiberationSerif vector outlines"
    );

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list after");
    assert_eq!(after.len(), 1);
    assert_eq!(after[0].text, "PART-A (8x2=16 Marks)");
}

fn build_single_page_pdf(
    stream: &[u8],
    extra_objs: &[(u32, String)],
    catalog_extra: &str,
) -> Vec<u8> {
    build_page_with_resources(
        stream,
        extra_objs,
        catalog_extra,
        "/Font << /F1 5 0 R /F2 6 0 R >>",
    )
}

fn build_page_with_resources(
    stream: &[u8],
    extra_objs: &[(u32, String)],
    catalog_extra: &str,
    resources: &str,
) -> Vec<u8> {
    let catalog = format!("<< /Type /Catalog /Pages 2 0 R {catalog_extra} >>");
    let page = format!(
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << {resources} >> /Contents 4 0 R >>"
    );
    let content = stream_obj("", stream);
    let mut objects: Vec<(u32, Vec<u8>)> = vec![
        (1, catalog.into_bytes()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (3, page.into_bytes()),
        (4, content),
        (
            5,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>".to_vec(),
        ),
    ];
    for (obj_num, body) in extra_objs {
        objects.push((*obj_num, body.as_bytes().to_vec()));
    }
    build_pdf(objects)
}

#[test]
fn column_card_bullet_and_table_paragraph_reconstruction() {
    // Construct a 2-column layout with:
    // - Top full-width heading above a horizontal rule
    // - Left column: 3-line wrapped prose paragraph (tight 15pt leading) + separate sibling paragraph
    // - Right column: shaded card with 2-line wrapped card text + bullet list items
    let stream = concat!(
        "BT /F2 16 Tf 1 0 0 1 72 750 Tm (Multi Column Sample Architecture) Tj ET\n",
        "0.2 w 72 738 m 540 738 l S\n",
        // Left column wrapped paragraph (widths ~208pt within 72..282 gutter edge)
        "BT /F1 11 Tf 1 0 0 1 72 710 Tm (Designing resilient column reflow requires) Tj\n",
        "0 -15 Td (careful geometric measurement of gutters) Tj\n",
        "0 -15 Td (and consistent paragraph leading rules.) Tj ET\n",
        // Left column second paragraph 28pt below line 3
        "BT /F1 11 Tf 1 0 0 1 72 652 Tm (Sibling Paragraph Below) Tj ET\n",
        // Right column shaded card (310..540 x, 640..724 pdf y => visual top=68..152)
        "q 0.94 0.96 0.99 rg 310 640 230 84 re f Q\n",
        "BT /F1 11 Tf 1 0 0 1 322 706 Tm (Inside the shaded card container text wraps) Tj\n",
        "0 -15 Td (cleanly within interior boundaries.) Tj ET\n",
        // Bullet list items in right column below card (each must stay distinct!)
        "BT /F1 11 Tf 1 0 0 1 312 612 Tm (- First list item here) Tj ET\n",
        "BT /F1 11 Tf 1 0 0 1 312 597 Tm (- Second list item here) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes(), &[], "");
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open multi-column PDF");
    let nodes = session.list_text_nodes(0).expect("list");
    let details = session.list_text_node_details(0).expect("details");

    // Left 3-line paragraph merged cleanly into ONE 3-line paragraph isolated from right column!
    let left_para = nodes
        .iter()
        .find(|n| n.text.starts_with("Designing resilient"))
        .expect("left column paragraph present");
    let left_detail = details.iter().find(|d| d.id == left_para.id).unwrap();
    assert_eq!(
        left_detail.line_count, 3,
        "Wrapped 3-line left column prose must reconstruct into 1 paragraph"
    );
    assert!(
        (left_detail.leading_pt - 15.0).abs() <= 0.5,
        "Leading must measure 15.0pt, got {}",
        left_detail.leading_pt
    );
    assert!(
        left_detail.wrap_width_pt <= 235.0,
        "Column wrap width must stay inside left column gutter, got {}",
        left_detail.wrap_width_pt
    );
    assert!(
        !left_para.text.contains("shaded card"),
        "Right column text must never merge across gutter"
    );

    // Card paragraph merged cleanly within shaded card bounds.
    let card_para = nodes
        .iter()
        .find(|n| n.text.starts_with("Inside the shaded card"))
        .expect("card paragraph present");
    let card_detail = details.iter().find(|d| d.id == card_para.id).unwrap();
    assert_eq!(card_detail.line_count, 2);
    assert!(
        card_detail.wrap_width_pt <= 228.0,
        "Shaded card paragraph wrap width must stay inside card"
    );

    // Bullet items remain distinct list items.
    assert!(nodes.iter().any(|n| n.text == "- First list item here"));
    assert!(nodes.iter().any(|n| n.text == "- Second list item here"));
    assert!(nodes.iter().any(|n| n.text == "Sibling Paragraph Below"));

    // Untouched edit entry on multi-line paragraph has zero premature wrap and multi-line CaretStops!
    session.promote_node(0, &left_para.id).expect("promote");
    let entry_layout = session.get_layout(&left_para.id).expect("entry layout");
    assert!(
        entry_layout.caret_stops.iter().any(|c| c.line_index == 2),
        "Entry CaretStops must span lines 0..2"
    );
    let max_line_right = entry_layout
        .glyphs
        .iter()
        .map(|g| g.bounds_pt.right)
        .fold(0.0f32, f32::max);
    assert!(
        (max_line_right - left_para.right_pt).abs() <= 0.20,
        "Untouched entry delta must stay <= 0.20pt"
    );
}

#[test]
fn tagged_pdf_mcid_structure_guides_paragraph_clustering() {
    let stream = concat!(
        "/P << /MCID 0 >> BDC\n",
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Short tagged intro) Tj\n",
        "0 -16 Td (belongs to paragraph zero.) Tj ET\n",
        "EMC\n",
        "/P << /MCID 1 >> BDC\n",
        "BT /F1 12 Tf 1 0 0 1 72 668 Tm (Separate paragraph one starts here) Tj ET\n",
        "EMC\n",
    );
    let extra = vec![
        (7, "<< /Type /StructTreeRoot /K 8 0 R >>".to_string()),
        (
            8,
            "<< /Type /StructElem /S /Document /K [9 0 R 10 0 R] >>".to_string(),
        ),
        (
            9,
            "<< /Type /StructElem /S /P /Pg 3 0 R /K 0 >>".to_string(),
        ),
        (
            10,
            "<< /Type /StructElem /S /P /Pg 3 0 R /K 1 >>".to_string(),
        ),
    ];
    let pdf = build_single_page_pdf(stream.as_bytes(), &extra, "/StructTreeRoot 7 0 R");
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open tagged PDF");
    let nodes = session.list_text_nodes(0).expect("list");
    let details = session.list_text_node_details(0).expect("details");
    assert_eq!(
        nodes.len(),
        2,
        "MCID 0 and MCID 1 must stay 2 separate <P> nodes"
    );
    assert!(
        nodes[0].text.contains("Short tagged intro") && nodes[0].text.contains("paragraph zero.")
    );
    assert_eq!(details[0].mcid, Some(0));
    assert_eq!(details[0].structure_tag.as_deref(), Some("P"));
    assert_eq!(details[1].mcid, Some(1));
}

#[test]
fn deleting_words_leaves_distinct_caret_stops_for_trailing_spaces() {
    let pdf = build_single_page_pdf(
        b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (Alpha   beta) Tj ET",
        &[],
        "",
    );
    let mut session = PdfSession::open(Arc::new(pdf), None).unwrap();
    let id = session.list_text_nodes(0).unwrap()[0].id.clone();

    for text in ["Alpha   ", "Alpha   \nNext", "   "] {
        session
            .replace_text(0, &id, text.into(), text.len(), None, 1000)
            .unwrap();
        let layout = session.get_layout(&id).unwrap();
        let start = if text.starts_with("Alpha") { 5 } else { 0 };
        for pair in layout.caret_stops[start..=start + 3].windows(2) {
            assert_eq!(pair[0].line_index, pair[1].line_index);
            assert!(pair[1].x_pt > pair[0].x_pt, "{text:?}: {pair:?}");
        }
    }
}

#[test]
fn alignment_resize_box_and_newline_caret_round_trip() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm ",
        "(Alpha beta gamma delta epsilon zeta eta theta iota kappa lambda) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes(), &[], "");
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open box resize PDF");
    let nodes = session.list_text_nodes(0).expect("list");
    let nid = nodes[0].id.clone();

    // Resize box width narrow enough to wrap into >= 3 lines.
    let resize_frame = session
        .resize_text_box_width(0, &nid, 150.0, 1000)
        .expect("resize width");
    assert!(resize_frame.needs_static_rebake);
    let layout_narrow = session.get_layout(&nid).expect("narrow layout");
    let max_line = layout_narrow
        .caret_stops
        .iter()
        .map(|c| c.line_index)
        .max()
        .unwrap_or(0);
    assert!(
        max_line >= 2,
        "Resizing box to 150pt must wrap into >= 3 lines, got {}",
        max_line + 1
    );
    for g in layout_narrow.glyphs.iter() {
        assert!(
            g.bounds_pt.right <= 72.0 + 150.0 + 4.0,
            "Reflowed glyph at '{}' escaped resized box: right={}",
            char::from_u32(g.char_utf16 as u32).unwrap_or('?'),
            g.bounds_pt.right
        );
    }

    // Apply Right alignment and verify rightmost line aligns near 72 + 150 = 222pt.
    session
        .set_text_alignment(0, &nid, TextAlignment::Right, 1100)
        .expect("right align");
    let layout_right = session.get_layout(&nid).expect("right layout");
    let right_edge = layout_right
        .glyphs
        .iter()
        .map(|g| g.bounds_pt.right)
        .fold(0.0f32, f32::max);
    assert!(
        (right_edge - 222.0).abs() <= 2.5,
        "Right-aligned edge must track 222pt, got {right_edge}"
    );

    // Append trailing hard break `\n` -> trailing caret MUST drop onto the next blank line!
    let cur_text = layout_right.text.clone();
    let with_nl = format!("{cur_text}\n");
    let nl_len = with_nl.chars().count();
    session
        .replace_text(0, &nid, with_nl, nl_len, None, 1200)
        .expect("insert Enter newline");
    let nl_layout = session.get_layout(&nid).expect("nl layout");
    let last_stop = nl_layout.caret_stops.last().unwrap();
    let prev_glyph_y = nl_layout.glyphs.last().unwrap().baseline_pt
        - nl_layout.glyphs.last().unwrap().font_size_pt * 0.82;
    assert!(
        last_stop.y_pt > prev_glyph_y + 8.0,
        "Trailing caret after Enter '\\n' must move to new blank line (prev_y={prev_glyph_y}, last_stop_y={})",
        last_stop.y_pt
    );

    // Save after setting non-empty second line and check preview-vs-reopen delta <= 0.20pt.
    let committed_text = "Alpha beta\nGamma delta".to_string();
    session
        .replace_text(
            0,
            &nid,
            committed_text.clone(),
            committed_text.len(),
            None,
            1300,
        )
        .expect("commit text");
    let pre_save_layout = session.get_layout(&nid).expect("pre save layout");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save incremental");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let post_nodes = reopened.list_text_nodes(0).expect("post nodes");
    let gamma = post_nodes
        .iter()
        .find(|n| n.text.contains("Gamma"))
        .expect("second line present");
    let pre_gamma_top = pre_save_layout
        .glyphs
        .iter()
        .filter(|g| g.line_index == 1)
        .map(|g| g.bounds_pt.top)
        .fold(f32::INFINITY, f32::min);
    assert!(
        (gamma.top_pt - pre_gamma_top).abs() <= 2.5,
        "Saved line 2 vertical placement must match live preview closely (pre={pre_gamma_top}, saved={})",
        gamma.top_pt
    );
}

#[test]
fn collision_gated_flow_pushes_clear_siblings_and_gates_obstacles() {
    // Case A: Clear open column below P2 -> growing P1 pushes P2 cleanly downward and shifts underlay + saved PDF.
    let clear_stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 720 Tm (First Paragraph Line) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 680 Tm (Second Sibling Paragraph) Tj ET\n",
    );
    let clear_pdf = build_single_page_pdf(clear_stream.as_bytes(), &[], "");
    let mut s_clear = PdfSession::open(Arc::new(clear_pdf), None).expect("open clear flow pdf");
    let n_before = s_clear.list_text_nodes(0).expect("list");
    assert_eq!(n_before.len(), 2);
    let p1_id = n_before[0].id.clone();
    let p2_id = n_before[1].id.clone();
    let p2_orig_top = n_before[1].top_pt;

    s_clear.promote_node(0, &p1_id).expect("promote p1");
    let grow_frame = s_clear
        .replace_text(
            0,
            &p1_id,
            "First Paragraph Line\nExtra Flow Line One\nExtra Flow Line Two".to_string(),
            58,
            None,
            1000,
        )
        .expect("grow p1");
    assert!(
        grow_frame.needs_static_rebake,
        "Shifting P2 must trigger static underlay rebake"
    );

    let n_grown = s_clear.list_text_nodes(0).expect("list grown");
    let p2_grown_top = n_grown.iter().find(|n| n.id == p2_id).unwrap().top_pt;
    assert!(
        p2_grown_top >= p2_orig_top + 25.0,
        "P2 must push downward cleanly when column is clear (orig={p2_orig_top}, grown={p2_grown_top})"
    );

    // Underlay suppresses P1 (`3 Tr`) AND shifts P2 cleanly via Tm inside BT..ET!
    let previews = s_clear.build_layer_preview_pdfs(0).expect("layer previews");
    let u_reader = PdfDocumentReader::parse(&previews.underlay_pdf).expect("parse underlay");
    let u_stream = String::from_utf8_lossy(
        &u_reader
            .read_page_content_bytes(
                &previews.underlay_pdf,
                u_reader.page(&previews.underlay_pdf, 0).unwrap(),
            )
            .unwrap(),
    )
    .into_owned();
    assert!(
        u_stream.contains("3 Tr"),
        "Active P1 must still be 3 Tr suppressed"
    );
    assert!(
        u_stream.contains(" Tm\n"),
        "Pushed sibling P2 must be translated via Tm inside underlay preview"
    );
    assert!(
        !u_stream.contains(" cm\n"),
        "Pushed sibling P2 must stay inside BT..ET without cm"
    );

    // Incremental save -> reopen persists shifted P2 position!
    let saved = s_clear
        .compile_save(SaveMode::Incremental)
        .expect("save clear flow");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen clear flow");
    let n_reopened = reopened.list_text_nodes(0).expect("list reopened");
    let p2_saved_top = n_reopened
        .iter()
        .find(|n| n.text == "Second Sibling Paragraph")
        .unwrap()
        .top_pt;
    assert!(
        (p2_saved_top - p2_grown_top).abs() <= 0.20,
        "Saved P2 top ({p2_saved_top}) must match live shifted top ({p2_grown_top}) within 0.20pt"
    );

    // Undo restores P2 strictly back to original top!
    let undo_frame = s_clear.undo().expect("undo growth");
    assert!(undo_frame.needs_static_rebake);
    let n_undone = s_clear.list_text_nodes(0).expect("list undone");
    let p2_undone_top = n_undone.iter().find(|n| n.id == p2_id).unwrap().top_pt;
    assert!(
        (p2_undone_top - p2_orig_top).abs() <= 0.10,
        "Undo must restore P2 back to exact original top ({p2_orig_top} vs {p2_undone_top})"
    );

    // Case B: Shaded card / horizontal rule / footer positioned right below P2 blocks push -> ZERO collision!
    let blocked_stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 720 Tm (Top Paragraph) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 680 Tm (Sibling Above Card) Tj ET\n",
        // Shaded card directly below P2 (PDF y=600..668 -> top=124..192, P2 bottom ~115, gap ~9pt!)
        "q 0.90 0.92 0.95 rg 60 600 400 68 re f Q\n",
        // Bottom rule + Footer
        "0.5 w 72 60 m 540 60 l S\n",
        "BT /F1 9 Tf 1 0 0 1 72 44 Tm (Page 1 - Confidential) Tj ET\n",
    );
    let blocked_pdf = build_single_page_pdf(blocked_stream.as_bytes(), &[], "");
    let mut s_blocked = PdfSession::open(Arc::new(blocked_pdf), None).expect("open blocked flow");
    let b_nodes = s_blocked.list_text_nodes(0).expect("list blocked");
    let bp1_id = b_nodes[0].id.clone();
    let bp2_id = b_nodes[1].id.clone();
    let bp2_orig_bottom = b_nodes[1].bottom_pt;

    s_blocked.promote_node(0, &bp1_id).expect("promote");
    s_blocked
        .replace_text(
            0,
            &bp1_id,
            "Top Paragraph\nLine Two\nLine Three\nLine Four".to_string(),
            43,
            None,
            1000,
        )
        .expect("edit blocked top");
    let b_after = s_blocked.list_text_nodes(0).expect("list blocked after");
    let bp2_after = b_after.iter().find(|n| n.id == bp2_id).unwrap();
    assert!(
        (bp2_after.bottom_pt - bp2_orig_bottom).abs() <= 0.1,
        "Collision gate MUST block shifting P2 down into shaded card (orig_bot={bp2_orig_bottom}, after_bot={})",
        bp2_after.bottom_pt
    );
}

#[test]
fn whitespace_only_trailing_fragments_do_not_block_sibling_flow() {
    // Mirrors Word/Chrome PDFs that emit trailing `" "` show-ops on lines.
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 90 700 Tm (1. First question line) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 220 700 Tm ( ) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 90 682 Tm (2. Second question line) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 230 682 Tm ( ) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 90 664 Tm (3. Third question line) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes(), &[], "");
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 3);
    let q1_id = nodes[0].id.clone();
    let q2_orig_top = nodes[1].top_pt;
    let q3_orig_top = nodes[2].top_pt;

    session.promote_node(0, &q1_id).expect("promote");
    let frame = session
        .replace_text(
            0,
            &q1_id,
            "1. First question line\nWrapped extra line\nAnother extra line".to_string(),
            62,
            None,
            1000,
        )
        .expect("grow q1");
    assert!(
        frame.needs_static_rebake,
        "Trailing whitespace fragments must not block sibling flow"
    );
    let after = session.list_text_nodes(0).expect("list after");
    assert!(
        after[1].top_pt >= q2_orig_top + 24.0,
        "Q2 must shift down despite trailing ' ' fragment"
    );
    assert!(
        after[2].top_pt >= q3_orig_top + 24.0,
        "Q3 must shift down despite trailing ' ' fragment"
    );

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let re_nodes = reopened.list_text_nodes(0).expect("reopen list");
    let re_q2 = re_nodes
        .iter()
        .find(|n| n.text.contains("2. Second question"))
        .expect("Q2 present");
    let re_q3 = re_nodes
        .iter()
        .find(|n| n.text.contains("3. Third question"))
        .expect("Q3 present");
    assert!(
        (re_q2.top_pt - after[1].top_pt).abs() <= 0.25,
        "Q2 top mismatch: after={} reopened={}",
        after[1].top_pt,
        re_q2.top_pt
    );
    assert!(
        (re_q3.top_pt - after[2].top_pt).abs() <= 0.25,
        "Q3 top mismatch: after={} reopened={}",
        after[2].top_pt,
        re_q3.top_pt
    );
}

#[test]
fn right_and_center_box_resize_stay_anchored() {
    // Right-aligned 2-line header in right side of a wider column (right-aligned header pattern).
    let stream = concat!(
        "BT /F1 10 Tf 1 0 0 1 690 760 Tm (ACME) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 660 748 Tm (CONSULTING) Tj ET\n",
        "BT /F1 10 Tf 1 0 0 1 540 620 Tm (Left column anchor line below header) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes(), &[], "");
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let header = nodes
        .iter()
        .find(|n| n.text.contains("CONSULTING"))
        .expect("header");
    let orig_right = header.right_pt;

    session
        .resize_text_box_width(0, &header.id, 65.0, 1000)
        .expect("resize right-aligned header");
    let after = session.list_text_nodes(0).expect("after resize");
    let header_after = after.iter().find(|n| n.id == header.id).unwrap();
    assert!(
        (header_after.right_pt - orig_right).abs() <= 4.0,
        "Right-aligned box resize must stay right-anchored near {orig_right}, got {}",
        header_after.right_pt
    );
}

#[test]
fn reopen_zero_width_unembedded_font_tj_compensation_does_not_insert_phantom_space() {
    let mut widths = vec![0u32; 91];
    for &b in b"Year Plan" {
        let idx = (b - 32) as usize;
        widths[idx] = std14::std14_width_1000(std14::Std14Font::TimesBold, b as char) as u32;
    }
    // Leave 'F' (code 70 -> index 38) as 0 (Microsoft Word unused glyph slot).
    let widths_str = widths
        .iter()
        .map(|w| w.to_string())
        .collect::<Vec<_>>()
        .join(" ");

    let stream = b"BT /F3 14 Tf 1 0 0 1 72 700 Tm (Year Plan) Tj ET\n";
    let content = stream_obj("", stream);
    let font_obj = format!(
        "<< /Type /Font /Subtype /TrueType /BaseFont /TimesNewRomanPS-BoldMT /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 122 /Widths [ {widths_str} ] >>"
    );
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F3 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content),
        (5, font_obj.into_bytes()),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nid = session.list_text_nodes(0).expect("list")[0].id.clone();
    session
        .replace_text(0, &nid, "Flan F lan".to_string(), 10, None, 1000)
        .expect("replace");
    let saved = session.compile_save(SaveMode::Incremental).expect("save");

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved");
    let re_nodes = reopened.list_text_nodes(0).expect("reopen list");
    let re_node = re_nodes
        .iter()
        .find(|n| n.text.contains("Flan"))
        .expect("Flan node present");
    assert_eq!(
        re_node.text, "Flan F lan",
        "TJ compensation for zero-width 'F' must not insert phantom space ('F lan') while real word space after 'F' ('F lan') stays preserved"
    );
    reopened
        .promote_node(0, &re_node.id)
        .expect("promote reopened");
    let re_layout = reopened
        .get_layout(&re_node.id)
        .expect("layout on reopened");
    let f_glyph = &re_layout.glyphs[0];
    let l_glyph = &re_layout.glyphs[1];
    assert_eq!(f_glyph.char_utf16, b'F' as u16);
    assert_eq!(l_glyph.char_utf16, b'l' as u16);
    assert!(
        ((l_glyph.x_pt - f_glyph.x_pt) - (611.0 / 1000.0) * 14.0).abs() <= 0.15,
        "Reopened passthrough 'l' must start exactly one Times-Bold 'F' advance after 'F'"
    );
}

#[test]
fn center_to_justify_clears_residual_inset_and_left_aligns_final_line() {
    let stream = concat!(
        "BT /F1 12 Tf ",
        "1 0 0 1 180 700 Tm (Centered paragraph heading line) Tj ",
        "0 -16 Td (with a second wrapped line here) Tj ",
        "0 -16 Td (tail word) Tj ",
        "ET\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open centered pdf");
    let nid = session.list_text_nodes(0).expect("list")[0].id.clone();

    session
        .set_text_alignment(0, &nid, TextAlignment::Center, 1000)
        .expect("set center");
    let saved_center = session
        .compile_save(SaveMode::Incremental)
        .expect("save center");

    let mut reopened = PdfSession::open(Arc::new(saved_center), None).expect("reopen center");
    let nid2 = reopened.list_text_nodes(0).expect("list reopened")[0]
        .id
        .clone();
    reopened
        .set_text_alignment(0, &nid2, TextAlignment::Justify, 2000)
        .expect("center to justify");
    let details = reopened.list_text_node_details(0).expect("details");
    let det = details.iter().find(|d| d.id == nid2).expect("detail");
    let layout = reopened.get_layout(&nid2).expect("layout");
    let line0_x = layout
        .glyphs
        .iter()
        .filter(|g| g.line_index == 0 && g.char_utf16 != b' ' as u16)
        .map(|g| g.x_pt)
        .fold(f32::INFINITY, f32::min);
    let last_line_idx = layout
        .glyphs
        .iter()
        .map(|g| g.line_index)
        .max()
        .unwrap_or(0);
    let last_line_x = layout
        .glyphs
        .iter()
        .filter(|g| g.line_index == last_line_idx && g.char_utf16 != b' ' as u16)
        .map(|g| g.x_pt)
        .fold(f32::INFINITY, f32::min);
    assert!(
        (line0_x - det.column_left_pt).abs() <= 1.0,
        "Line 0 must snap flush to column_left_pt ({}), got {line0_x}",
        det.column_left_pt
    );
    assert!(
        (last_line_x - line0_x).abs() <= 0.5,
        "Final line after Center -> Justify must be flush left ({line0_x}), not centered ({last_line_x})"
    );
}

#[test]
fn narrowed_multiline_box_merges_and_left_resize_anchors_right_edge() {
    let stream = concat!(
        "BT /F1 12 Tf ",
        "1 0 0 1 72 700 Tm (Alpha bravo charlie delta echo foxtrot golf hotel india) Tj ",
        "0 -16 Td (juliet kilo lima mike november oscar papa quebec romeo) Tj ",
        "ET\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let orig = session.list_text_nodes(0).expect("list")[0].clone();
    let orig_right = orig.right_pt;

    let target_w = (orig.right_pt - orig.left_pt - 40.0).max(160.0);
    session
        .resize_text_box_from_left(0, &orig.id, 40.0, target_w, 1000)
        .expect("left resize");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save left resize");

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen left resize");
    let after_nodes = reopened.list_text_nodes(0).expect("list after");
    assert_eq!(
        after_nodes.len(),
        1,
        "Narrowed multiline paragraph must re-merge into 1 node on reload, got: {:?}",
        after_nodes.iter().map(|n| &n.text).collect::<Vec<_>>()
    );
    assert!(
        (after_nodes[0].left_pt - (orig.left_pt + 40.0)).abs() <= 3.0,
        "Left edge must shift by +40pt (was {}, got {})",
        orig.left_pt,
        after_nodes[0].left_pt
    );
    assert!(
        after_nodes[0].right_pt <= orig_right + 3.0,
        "Right edge must remain anchored near {orig_right}, got {}",
        after_nodes[0].right_pt
    );
}

#[test]
fn inline_color_continuation_merges_and_obstructed_growth_blocks_save() {
    // Enclosed card (`y_pdf = 656..724`) containing `Because affine...` with trailing dark bold
    // continuation across line break, plus `Stationary caption` above the card bottom edge.
    let stream = concat!(
        "q 0.92 0.96 1.0 rg 60 656 480 68 re f Q\n",
        "BT /F1 11 Tf 0.2 0.25 0.33 rg ",
        "1 0 0 1 72 700 Tm (Because affine transforms keep lines) Tj ",
        "1 0 0 1 255 700 Tm 0.06 0.09 0.16 rg ( universal function) Tj ",
        "1 0 0 1 72 686 Tm 0.06 0.09 0.16 rg (approximators stay readable here.) Tj ",
        "ET\n",
        "BT /F1 11 Tf 0.2 0.25 0.33 rg 1 0 0 1 72 666 Tm (Stationary caption below) Tj ET\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let para = nodes
        .iter()
        .find(|n| n.text.contains("Because affine"))
        .expect("merged paragraph");
    assert!(
        para.text.contains("approximators"),
        "Trailing dark bold phrase must merge seamlessly across line break, got: {}",
        para.text
    );

    let expanded = format!(
        "{}\nLine two added\nLine three added\nLine four added",
        para.text
    );
    let frame = session
        .replace_text(0, &para.id, expanded, 0, None, 1000)
        .expect("live edit stays intact even on obstruction");
    assert_ne!(
        frame.dirty_mask & DirtyMask::COLLISION,
        0,
        "Obstructed expansion inside bounded card must flag DirtyMask::COLLISION"
    );
    assert!(
        session.check_text_collision(0, &para.id).is_some(),
        "Collision message must be populated for live UI feedback"
    );
    assert!(
        matches!(
            session.compile_save(SaveMode::Incremental),
            Err(PdfError::LayoutCollision(_))
        ),
        "compile_save must block saving overlapping text rather than corrupting stationary line"
    );
}

#[test]
fn complex_script_is_explicitly_read_only_and_byte_preserved() {
    let tounicode = concat!(
        "/CIDInit /ProcSet findresource begin\n",
        "12 dict begin begincmap\n",
        "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n",
        "1 beginbfchar\n",
        "<0001> <0645>\n",
        "endbfchar\n",
        "endcmap end end\n",
    );
    let stream = b"BT /FT1 14 Tf 1 0 0 1 72 700 Tm <00010001> Tj ET\n";
    let content = stream_obj("", stream);
    let cmap_obj = stream_obj("", tounicode.as_bytes());
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /FT1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content),
        (
            5,
            b"<< /Type /Font /Subtype /Type0 /BaseFont /GeezaPro /Encoding /Identity-H /DescendantFonts [6 0 R] /ToUnicode 7 0 R >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /Font /Subtype /CIDFontType2 /BaseFont /GeezaPro /DW 600 /CIDToGIDMap /Identity >>".to_vec(),
        ),
        (7, cmap_obj),
    ]);

    let orig = pdf.clone();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open arabic");
    let details = session.list_text_node_details(0).expect("details");
    assert_eq!(details.len(), 1);
    assert!(details[0].is_read_only);
    assert_eq!(
        details[0].read_only_reason.as_deref(),
        Some("Arabic-script")
    );

    let nid = details[0].id.clone();
    assert!(matches!(
        session.promote_node(0, &nid),
        Err(PdfError::ReadOnlyScript(_))
    ));
    assert!(matches!(
        session.replace_text(0, &nid, "Replaced".to_string(), 0, None, 1000),
        Err(PdfError::ReadOnlyScript(_))
    ));
    assert!(matches!(
        session.delete_node(0, &nid, 1000),
        Err(PdfError::ReadOnlyScript(_))
    ));

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save untouched");
    assert_eq!(
        saved, orig,
        "Read-only complex-script PDF must save byte-identical"
    );
}

#[test]
fn compact_redaction_of_form_with_inherited_fonts_drops_original_stream() {
    let content = "BT /F1 12 Tf 1 0 0 1 10 40 Tm (Confidential) Tj ET";
    let form = format!(
        "<< /Type /XObject /Subtype /Form /BBox [0 0 120 60] /Length {} >> stream\n{content}\nendstream",
        content.len()
    );
    let bytes = build_page_with_resources(
        b"q 1 0 0 1 80 420 cm /Label Do Q\n",
        &[(7, form)],
        "",
        "/Font << /F1 5 0 R >> /XObject << /Label 7 0 R >>",
    );
    let mut session = PdfSession::open(Arc::new(bytes), None).unwrap();
    let node = session.list_text_nodes(0).unwrap().remove(0);
    let rect = session
        .ensure_page_scene(0)
        .unwrap()
        .find_text_node(&node.id)
        .unwrap()
        .bounds_pt;
    assert_eq!(
        session.redact_region(0, rect, 0xff000000, 1000).unwrap().1,
        1
    );
    let output = session.compile_save(SaveMode::FullOptimize).unwrap();
    let reader = PdfDocumentReader::parse(&output).unwrap();
    let size = reader.trailer()["Size"].as_int().unwrap() as u32;
    for num in 1..size {
        if let Some(stream @ crate::pdf::cos::CosValue::Stream { .. }) =
            reader.read_object(&output, num)
        {
            let data = reader.decode_stream(&output, &stream).unwrap();
            assert!(
                !String::from_utf8_lossy(&data).contains("Confidential"),
                "old Form retained in object {num}"
            );
        }
    }
}

#[test]
fn repeated_nested_forms_use_independent_resources_matrices_and_edits() {
    fn form(resources: &str, matrix: &str, content: &str) -> String {
        format!(
            "<< /Type /XObject /Subtype /Form /BBox [0 0 160 100] /Matrix [{matrix}] /Resources << {resources} >> /Length {} >> stream\n{content}\nendstream",
            content.len()
        )
    }
    let doc = build_page_with_resources(
        b"q 1 0 0 1 20 520 cm /Box Do Q q 1 0 0 1 270 400 cm /Box Do Q\n",
        &[
            (
                7,
                form("/XObject << /Label 8 0 R >>", "1 0 0 1 4 5", "/Label Do"),
            ),
            (
                8,
                form(
                    "/Font << /F1 6 0 R >>",
                    "1 0.2 0.1 1 0 0",
                    "BT /F1 10 Tf 1 0 0 1 10 42 Tm (Test) Tj ET",
                ),
            ),
        ],
        "",
        "/Font << /F1 5 0 R >> /XObject << /Box 7 0 R >>",
    );
    let mut session = PdfSession::open(Arc::new(doc.clone()), None).unwrap();
    let frames = session.list_text_nodes(0).unwrap();
    assert_eq!(frames.len(), 2);
    assert_ne!(frames[0].id, frames[1].id);
    assert_eq!(session.compile_save(SaveMode::Incremental).unwrap(), doc);
    session
        .replace_text(0, &frames[0].id, "Edited Ł".into(), 0, None, 1000)
        .unwrap();
    let live = session.get_layout(&frames[0].id).unwrap();
    let scratch = session.build_layer_preview_pdfs(0).unwrap();
    let r = PdfDocumentReader::parse(&scratch.underlay_pdf).unwrap();
    let mut preview = PdfSession::open(Arc::new(scratch.underlay_pdf.clone()), None).unwrap();
    assert_eq!(r.page_count(), 1);
    let underlay_nodes = preview.list_text_nodes(0).unwrap();
    assert_eq!(
        underlay_nodes.len(),
        1,
        "list_text_nodes must exclude the suppressed 3 Tr underlay node"
    );
    let underlay_scene = preview.ensure_page_scene(0).unwrap();
    let mut underlay_frames = Vec::new();
    gather_text_frames(&underlay_scene.root, &mut underlay_frames);
    let modes: Vec<_> = underlay_frames
        .iter()
        .map(|tf| tf.text_state_after.text_render_mode)
        .collect();
    assert_eq!(
        modes,
        [3, 0],
        "Only the edited invocation should be suppressed"
    );

    for mode in [SaveMode::Incremental, SaveMode::FullOptimize] {
        let saved = session.compile_save(mode).unwrap();
        let mut reopened = PdfSession::open(Arc::new(saved), None).unwrap();
        let frames = reopened.list_text_nodes(0).unwrap();
        assert_eq!(
            frames.iter().map(|f| f.text.as_str()).collect::<Vec<_>>(),
            ["Edited Ł", "Test"]
        );
        reopened.promote_node(0, &frames[0].id).unwrap();
        let actual = reopened.get_layout(&frames[0].id).unwrap();
        assert_eq!(live.glyphs.len(), actual.glyphs.len());
        for (g, r) in live.glyphs.iter().zip(actual.glyphs.iter()) {
            assert!((g.x_pt - r.x_pt).hypot(g.baseline_pt - r.baseline_pt) <= 0.15);
        }
    }
}

#[test]
fn form_underlay_preserves_untouched_form_verbatim_and_splits_overlapping_annots() {
    let logo_stream = b"%UNTOUCHED_LOGO_RAW\nBT /F1 10 Tf 1 0 0 1 5 5 Tm (Logo) Tj ET";
    let page_stream =
        b"q 1 0 0 1 400 700 cm /Logo Do Q\nBT /F1 14 Tf 1 0 0 1 72 720 Tm (Highlighted Top Text) Tj ET\n";

    let page_content = stream_obj("", page_stream);
    let logo_obj = stream_obj(
        "/Type /XObject /Subtype /Form /BBox [0 0 120 40] /Resources << /Font << /F1 5 0 R >> >>",
        logo_stream,
    );
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /CropBox [0 0 612 792] /TrimBox [10 10 602 782] /BleedBox [5 5 607 787] /ArtBox [12 12 600 780] /UserUnit 1.5 /Group << /Type /Group /S /Transparency /CS /DeviceRGB >> /Resources << /Font << /F1 5 0 R >> /XObject << /Logo 6 0 R >> >> /Contents 4 0 R /Annots [7 0 R 8 0 R] >>".to_vec(),
        ),
        (4, page_content),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
        (6, logo_obj),
        // Overlapping highlight annotation over "Highlighted Top Text" (y ~ 720)
        (
            7,
            b"<< /Type /Annot /Subtype /Highlight /Rect [70 712 240 738] /C [1 1 0] /CA 0.45 >>".to_vec(),
        ),
        // Non-overlapping highlight annotation far below (y ~ 200)
        (
            8,
            b"<< /Type /Annot /Subtype /Highlight /Rect [70 190 240 215] /C [0 1 0] /CA 0.45 >>".to_vec(),
        ),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let top_node = nodes
        .iter()
        .find(|n| n.text.contains("Highlighted Top Text"))
        .expect("top text node")
        .clone();
    session.promote_node(0, &top_node.id).expect("promote");

    let previews = session
        .build_layer_preview_pdfs(0)
        .expect("build layer previews");
    let underlay_reader = PdfDocumentReader::parse(&previews.underlay_pdf).expect("parse underlay");
    assert_eq!(underlay_reader.page_count(), 1);
    let u_slice = underlay_reader.pdf_slice(&previews.underlay_pdf);
    let u_page = underlay_reader.page(u_slice, 0).expect("underlay page");
    let u_dict = underlay_reader
        .read_object(u_slice, u_page.obj_num)
        .and_then(|v| v.as_dict().cloned())
        .expect("underlay page dict");

    // Verify page metadata preservation
    for key in [
        "MediaBox", "CropBox", "TrimBox", "BleedBox", "ArtBox", "UserUnit", "Group",
    ] {
        assert!(
            u_dict.contains_key(key),
            "underlay page must preserve /{key}"
        );
    }

    // Verify untouched Form XObject /Logo was copied raw (no /Filter /FlateDecode rewrite)
    let xobjs = u_page
        .resources
        .get("XObject")
        .and_then(|v| underlay_reader.resolve(u_slice, v))
        .and_then(|v| v.as_dict().cloned())
        .expect("underlay XObject dict");
    let logo_obj = underlay_reader
        .resolve(u_slice, xobjs.get("Logo").expect("Logo entry"))
        .expect("resolve Logo");
    match logo_obj {
        crate::pdf::cos::CosValue::Stream { dict, data_range } => {
            assert!(
                !dict.contains_key("Filter"),
                "untouched Form XObject must not be recompressed/rewritten"
            );
            assert_eq!(
                &u_slice[data_range.0..data_range.1],
                logo_stream,
                "untouched Form XObject raw stream bytes must stay verbatim"
            );
        }
        other => panic!("expected Logo stream, got {other:?}"),
    }

    // Verify underlay/overlay annotation splitting
    let underlay_annots = u_dict
        .get("Annots")
        .and_then(|v| underlay_reader.resolve(u_slice, v))
        .and_then(|v| v.as_array().map(|a| a.to_vec()))
        .expect("underlay Annots");
    assert_eq!(
        underlay_annots.len(),
        1,
        "Only the non-overlapping annotation belongs in underlay_pdf"
    );

    let overlay = previews
        .overlay_pdf
        .expect("overlapping highlight must emit overlay_pdf");
    let overlay_reader = PdfDocumentReader::parse(&overlay).expect("parse overlay");
    let o_slice = overlay_reader.pdf_slice(&overlay);
    let o_page = overlay_reader.page(o_slice, 0).expect("overlay page");
    let o_dict = overlay_reader
        .read_object(o_slice, o_page.obj_num)
        .and_then(|v| v.as_dict().cloned())
        .expect("overlay page dict");
    let overlay_annots = o_dict
        .get("Annots")
        .and_then(|v| overlay_reader.resolve(o_slice, v))
        .and_then(|v| v.as_array().map(|a| a.to_vec()))
        .expect("overlay Annots");
    assert_eq!(
        overlay_annots.len(),
        1,
        "Only the overlapping annotation belongs in overlay_pdf"
    );
}

#[test]
fn nested_form_deletion_suppresses_only_deleted_instance_in_single_pass_underlay() {
    fn form(resources: &str, matrix: &str, content: &str) -> String {
        format!(
            "<< /Type /XObject /Subtype /Form /BBox [0 0 160 100] /Matrix [{matrix}] /Resources << {resources} >> /Length {} >> stream\n{content}\nendstream",
            content.len()
        )
    }
    let doc = build_page_with_resources(
        b"q 1 0 0 1 20 520 cm /Box Do Q q 1 0 0 1 270 400 cm /Box Do Q\n",
        &[
            (
                7,
                form("/XObject << /Label 8 0 R >>", "1 0 0 1 4 5", "/Label Do"),
            ),
            (
                8,
                form(
                    "/Font << /F1 6 0 R >>",
                    "1 0 0 1 0 0",
                    "BT /F1 10 Tf 1 0 0 1 10 42 Tm (NestedLabel) Tj ET",
                ),
            ),
        ],
        "",
        "/Font << /F1 5 0 R >> /XObject << /Box 7 0 R >>",
    );

    let mut session = PdfSession::open(Arc::new(doc), None).expect("open");
    let frames = session.list_text_nodes(0).expect("list");
    assert_eq!(frames.len(), 2);

    // Delete the text node inside the first nested Form XObject instance (creates a
    // removed_spans entry scoped to that nested form_instance).
    session
        .delete_node(0, &frames[0].id, 1000)
        .expect("delete nested node");

    let scratch = session
        .build_layer_preview_pdfs(0)
        .expect("build layer previews");
    let mut preview =
        PdfSession::open(Arc::new(scratch.underlay_pdf), None).expect("open underlay");
    let underlay_nodes = preview.list_text_nodes(0).expect("list underlay");
    assert_eq!(
        underlay_nodes.len(),
        1,
        "list_text_nodes must exclude the suppressed 3 Tr underlay node"
    );
    let underlay_scene = preview.ensure_page_scene(0).expect("scene");
    let mut underlay_frames = Vec::new();
    gather_text_frames(&underlay_scene.root, &mut underlay_frames);
    let modes: Vec<_> = underlay_frames
        .iter()
        .map(|tf| tf.text_state_after.text_render_mode)
        .collect();
    assert_eq!(
        modes,
        [3, 0],
        "Deleted nested Form XObject instance must be suppressed (3 Tr) while untouched sibling stays visible (0 Tr)"
    );
}

#[test]
fn rotated_and_skewed_text_preserves_matrix_and_subpixel_fidelity() {
    // Text 1: 45-degree rotated line; Text 2: horizontally skewed line [1 0 0.35 1]
    let stream = concat!(
        "BT /F1 14 Tf ",
        "0.707107 0.707107 -0.707107 0.707107 140 500 Tm (Rotated Banner) Tj ",
        "1 0 0.35 1 120 300 Tm (Skewed Caption) Tj ",
        "ET\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open rot/skew pdf");
    let nodes = session.list_text_nodes(0).expect("list");
    let details = session.list_text_node_details(0).expect("details");
    let rot_node = nodes
        .iter()
        .find(|n| n.text == "Rotated Banner")
        .expect("rot node")
        .clone();
    let skew_node = nodes
        .iter()
        .find(|n| n.text == "Skewed Caption")
        .expect("skew node")
        .clone();
    let rot_det = details
        .iter()
        .find(|d| d.id == rot_node.id)
        .expect("rot detail");
    assert!(
        (rot_det.rotation_deg - 45.0).abs() <= 0.25,
        "Rotated detail must expose 45 deg, got {}",
        rot_det.rotation_deg
    );

    // Edit rotated text + skewed text -> Live vs Committed glyph positions match <= 0.15 pt
    session
        .replace_text(
            0,
            &rot_node.id,
            "Rotated Update!".to_string(),
            0,
            None,
            1000,
        )
        .expect("edit rotated");
    let live_rot = session.get_layout(&rot_node.id).expect("live rot");
    assert!(
        (live_rot.glyphs[0].rotation_deg - 45.0).abs() <= 0.25,
        "Edited glyphs must retain 45 deg angle"
    );
    // Baseline of last glyph vs first glyph must follow 45 deg vector (|dx| ~ |dy|)
    let g0 = &live_rot.glyphs[0];
    let gl = live_rot.glyphs.last().unwrap();
    let dx_vis = gl.x_pt - g0.x_pt;
    let dy_vis = gl.baseline_pt - g0.baseline_pt;
    assert!(
        (dx_vis + dy_vis).abs() <= 1.5 && dx_vis > 40.0,
        "45 deg visual baseline must rise right+up (dx={dx_vis}, dy={dy_vis})"
    );

    session
        .replace_text(
            0,
            &skew_node.id,
            "Skewed Update!".to_string(),
            0,
            None,
            2000,
        )
        .expect("edit skewed");
    let live_skew = session.get_layout(&skew_node.id).expect("live skew");
    assert!(
        (live_skew.horiz_scale_pct - (100.0 / 1.0f32.hypot(0.35))).abs() <= 0.5,
        "Skewed [1 0 0.35 1] must compensate Tz by scale_x/scale_y (~94.39%), got {}",
        live_skew.horiz_scale_pct
    );

    // Interactive rotate_node(+15 deg) -> 60 deg
    session
        .rotate_node(0, &rot_node.id, 15.0, 3000)
        .expect("rotate node +15");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save rot/skew");

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let re_details = reopened.list_text_node_details(0).expect("re details");
    let re_nodes = reopened.list_text_nodes(0).expect("re nodes");
    let re_rot = re_nodes
        .iter()
        .find(|n| n.text.contains("Rotated Update!"))
        .expect("re rot");
    let re_rot_det = re_details
        .iter()
        .find(|d| d.id == re_rot.id)
        .expect("re rot det");
    assert!(
        (re_rot_det.rotation_deg - 60.0).abs() <= 0.25,
        "Interactive +15 deg rotate must persist as 60 deg after save+reopen, got {}",
        re_rot_det.rotation_deg
    );
    assert!(
        re_nodes.iter().any(|n| n.text.contains("Skewed Update!")),
        "Skewed edited node must round-trip cleanly"
    );
}

#[test]
fn session_outline_cache_reuses_outlines_across_keystrokes() {
    let pdf = sample_minimal_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let node_id = nodes[0].id.clone();
    session.promote_node(0, &node_id).expect("promote");

    session
        .replace_text(0, &node_id, "Hello World!".to_string(), 12, None, 1000)
        .expect("edit 1");
    let (hits_1, misses_1) = session.cache_stats();
    session
        .replace_text(0, &node_id, "Hello World!!".to_string(), 13, None, 1100)
        .expect("edit 2");
    let (hits_2, misses_2) = session.cache_stats();

    assert!(
        hits_2 > hits_1,
        "Session-scoped outline cache should record hits across keystrokes (hits_1={hits_1}, hits_2={hits_2})"
    );
    assert!(
        misses_2 <= misses_1 + 1,
        "Repeated characters must reuse cached local outlines without extra skrifa misses (misses_1={misses_1}, misses_2={misses_2})"
    );
}

#[test]
fn layer_overlay_splits_overlapping_highlight_annots() {
    let content = b"BT /F1 14 Tf 1 0 0 1 72 720 Tm (Highlighted Line) Tj ET";
    let content_obj = stream_obj("", content);
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R /Annots [6 0 R 7 0 R] >>".to_vec(),
        ),
        (4, content_obj),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
        // Overlapping highlight annotation on "Highlighted Line" (y ~ 720)
        (
            6,
            b"<< /Type /Annot /Subtype /Highlight /Rect [70 712 220 738] /C [1 1 0] /CA 0.45 >>".to_vec(),
        ),
        // Non-overlapping annotation far below (y ~ 200)
        (
            7,
            b"<< /Type /Annot /Subtype /Highlight /Rect [70 190 220 215] /C [0 1 0] /CA 0.45 >>".to_vec(),
        ),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let node_id = nodes[0].id.clone();
    session.promote_node(0, &node_id).expect("promote");

    let previews = session.build_layer_preview_pdfs(0).expect("layer previews");
    let overlay = previews
        .overlay_pdf
        .expect("overlapping Highlight annot must produce a transparent overlay PDF");
    let overlay_reader = PdfDocumentReader::parse(&overlay).expect("parse overlay");
    let overlay_page = overlay_reader.page(&overlay, 0).expect("overlay page");
    let overlay_dict = overlay_reader
        .read_object(&overlay, overlay_page.obj_num)
        .and_then(|v| v.as_dict().cloned())
        .expect("overlay dict");
    let overlay_annots = overlay_dict
        .get("Annots")
        .and_then(|v| overlay_reader.resolve(&overlay, v))
        .and_then(|v| v.as_array().map(|a| a.to_vec()))
        .expect("overlay Annots");
    assert_eq!(
        overlay_annots.len(),
        1,
        "Only the overlapping highlight belongs in overlay_pdf"
    );
}

#[test]
fn add_text_node_round_trips_rotated_cropped_blank_and_undo() {
    // 1. Blank PDF without /Contents + Rotate 90 + non-zero CropBox
    let blank_pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /CropBox [20 30 592 762] /Rotate 90 >>".to_vec(),
        ),
    ]);

    let mut session = PdfSession::open(Arc::new(blank_pdf), None).expect("open blank rotated");
    let added = session
        .add_text_node(AddTextRequest {
            page_index: 0,
            text: "Added Note\nSecond Line!".to_string(),
            x_pt: 72.0,
            y_pt: 110.0,
            width_pt: 220.0,
            font_family: "Times New Roman".to_string(),
            font_size_pt: 14.0,
            color_argb: 0xFF11_2233,
            alignment: TextAlignment::Center,
            bold: true,
            italic: false,
            underline: true,
            strikethrough: true,
            highlight_color_argb: Some(0xFFFF_EE58),
            letter_spacing_pt: 0.4,
            line_spacing_scale: 1.3,
            timestamp_ms: 1000,
        })
        .expect("add text node");
    assert!(added.frame.can_undo);
    assert!(!added.frame.display_list_bytes.is_empty());

    let layout = session.get_layout(&added.node_id).expect("added layout");
    assert!(
        layout.underlines.len() >= 4,
        "Underline + strikethrough across 2 lines must emit >= 4 decoration segments, got {}",
        layout.underlines.len()
    );
    assert!(
        layout
            .glyphs
            .iter()
            .all(|g| g.font_key.as_ref() == "MattarStd_TimesB"),
        "Bold Times family must select MattarStd_TimesB"
    );

    for mode in [SaveMode::Incremental, SaveMode::FullOptimize] {
        let saved = session.compile_save(mode).expect("save added text");
        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
        let extracted = reopened.extract_page_text(0).expect("extract text");
        assert!(
            extracted.contains("Added Note") && extracted.contains("Second Line!"),
            "Extracted text missing added lines: {extracted:?}"
        );
        let nodes = reopened.list_text_nodes(0).expect("list reopened");
        assert!(
            !nodes.is_empty(),
            "Added text must parse cleanly after reopen"
        );
        let details = reopened.list_text_node_details(0).expect("details");
        assert!(!details.is_empty() && !details[0].lines.is_empty());
    }

    // Undo removes newly added node cleanly in RAM
    assert!(session.undo().is_some());
    assert!(session.list_text_nodes(0).expect("after undo").is_empty());
    assert!(session.redo().is_some());
    assert!(!session.list_text_nodes(0).expect("after redo").is_empty());
}

#[test]
fn extract_page_text_honors_tagged_reading_order() {
    let stream = b"/P << /MCID 0 >> BDC BT /F1 12 Tf 40 700 Td (Top paragraph) Tj ET EMC\n/P << /MCID 1 >> BDC BT /F1 12 Tf 40 400 Td (Bottom paragraph) Tj ET EMC\n";
    let content = stream_obj("", stream);
    let pdf = build_pdf(vec![
        (
            1,
            b"<< /Type /Catalog /Pages 2 0 R /StructTreeRoot 6 0 R /Lang (en-GB) >>".to_vec(),
        ),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
        (6, b"<< /Type /StructTreeRoot /K [7 0 R 8 0 R] >>".to_vec()),
        (7, b"<< /S /P /Pg 3 0 R /K 1 >>".to_vec()),
        (8, b"<< /S /P /Pg 3 0 R /K 0 >>".to_vec()),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open tagged");
    let text = session.extract_page_text(0).expect("extract tagged text");
    let bottom_idx = text.find("Bottom paragraph").expect("bottom present");
    let top_idx = text.find("Top paragraph").expect("top present");
    assert!(
        bottom_idx < top_idx,
        "Tagged StructTreeRoot order must place Bottom paragraph before Top paragraph: {text:?}"
    );
}

#[test]
fn inline_style_font_family_switch_to_inter_and_notosans_round_trips() {
    for (family, expected_prefix) in [("Inter", "MattarInter_"), ("NotoSans", "MattarNoto_")] {
        let mut session = PdfSession::open(Arc::new(sample_minimal_pdf()), None).expect("open");
        let nodes = session.list_text_nodes(0).expect("list");
        let node_id = nodes[0].id.clone();
        let orig_bounds = (nodes[0].left_pt, nodes[0].top_pt);
        let len = nodes[0].text.chars().count();

        session
            .apply_inline_style(
                0,
                &node_id,
                0,
                len,
                Some(true),
                Some(family == "Inter"),
                None,
                None,
                None,
                None,
                Some(family),
                None,
                None,
                None,
                1000,
            )
            .expect("apply font_family");

        let layout = session.get_layout(&node_id).expect("layout");
        assert!(!layout.glyphs.is_empty());
        assert!(
            layout.glyphs.iter().all(|g| g.subset_missing
                && (char::from_u32(g.char_utf16 as u32)
                    .map(|c| c.is_whitespace())
                    .unwrap_or(false)
                    || g.outline_id != 0)),
            "{family}: non-whitespace glyphs must emit live outlines and mark subset_missing=true"
        );
        assert!(
            layout
                .glyphs
                .iter()
                .all(|g| g.font_key.starts_with(expected_prefix)),
            "{family}: font_key must start with {expected_prefix}, got {:?}",
            layout.glyphs.first().map(|g| &g.font_key)
        );

        for mode in [SaveMode::Incremental, SaveMode::FullOptimize] {
            let saved = session.compile_save(mode).expect("save");
            let reader = PdfDocumentReader::parse(&saved).expect("parse saved");
            let page = reader.page(&saved, 0).expect("page 0");
            let font_dict = page
                .resources
                .get("Font")
                .and_then(|v| reader.resolve(&saved, v))
                .and_then(|v| v.as_dict().cloned())
                .expect("Font dict");
            let mattar_keys: Vec<_> = font_dict
                .keys()
                .filter(|k| k.starts_with(expected_prefix))
                .collect();
            assert!(
                !mattar_keys.is_empty(),
                "{family} ({mode:?}): saved /Font dict must contain {expected_prefix}*, got {:?}",
                font_dict.keys().collect::<Vec<_>>()
            );
            let font_obj = reader
                .resolve(&saved, font_dict.get(mattar_keys[0]).unwrap())
                .and_then(|v| v.as_dict().cloned())
                .expect("Type0 dict");
            assert_eq!(
                font_obj.get("Subtype").and_then(|v| v.as_name()),
                Some("Type0")
            );
            let desc = font_obj
                .get("DescendantFonts")
                .and_then(|v| reader.resolve(&saved, v))
                .and_then(|v| v.as_array().map(|a| a.to_vec()))
                .expect("DescendantFonts");
            let cid_font = reader
                .resolve(&saved, &desc[0])
                .and_then(|v| v.as_dict().cloned())
                .expect("CIDFont");
            assert_eq!(
                cid_font.get("Subtype").and_then(|v| v.as_name()),
                Some("CIDFontType2")
            );

            let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
            let re_nodes = reopened.list_text_nodes(0).expect("reopen list");
            assert_eq!(re_nodes[0].text, "Hello Mattar");
            assert!(
                (re_nodes[0].left_pt - orig_bounds.0).abs() <= 0.15
                    && (re_nodes[0].top_pt - orig_bounds.1).abs() <= 0.15,
                "{family}: position drifted beyond 0.15 pt"
            );
            assert!(re_nodes[0].is_bold, "{family}: bold must survive reopen");
            if family == "Inter" {
                assert!(re_nodes[0].is_italic, "Inter italic must survive reopen");
            }
        }
    }
}

#[test]
fn highlight_color_edit_and_clear_round_trips_after_reopen() {
    let mut session = PdfSession::open(Arc::new(sample_minimal_pdf()), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let node_id = nodes[0].id.clone();

    let hl_color = 0xFFFF_EE58u32;
    let frame = session
        .apply_inline_style(
            0,
            &node_id,
            0,
            nodes[0].text.chars().count(),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(Some(hl_color)),
            None,
            None,
            1000,
        )
        .expect("apply highlight");
    let flags = u16::from_le_bytes([frame.display_list_bytes[6], frame.display_list_bytes[7]]);
    assert_ne!(
        flags & crate::display_list::FLAG_HAS_HIGHLIGHTS,
        0,
        "MTRD v2 header must set FLAG_HAS_HIGHLIGHTS"
    );
    let layout = session.get_layout(&node_id).expect("layout");
    assert!(!layout.highlight_rects.is_empty());
    assert_eq!(layout.highlight_rects[0].color_argb, hl_color);

    let sum = &session.list_text_nodes(0).expect("sum")[0];
    assert_eq!(sum.highlight_color_argb, Some(hl_color));
    let det = &session.list_text_node_details(0).expect("det")[0];
    assert_eq!(det.highlight_color_argb, Some(hl_color));

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let saved_reader = PdfDocumentReader::parse(&saved).expect("parse saved");
    let saved_page = saved_reader.page(&saved, 0).expect("page 0");
    let saved_stream = saved_reader
        .read_page_content_bytes(&saved, saved_page)
        .expect("stream");
    let saved_str = String::from_utf8_lossy(&saved_stream);
    assert!(
        saved_str.contains("/MattarHighlight"),
        "Saved stream must emit /MattarHighlight BDC: {saved_str}"
    );

    // Reopen and verify highlight is restored, excluded from VectorPathNodes, and No-Op save is byte-identical
    let mut reopened = PdfSession::open(Arc::new(saved.clone()), None).expect("reopen");
    assert!(
        reopened.list_vector_nodes(0).expect("vecs").is_empty(),
        "/MattarHighlight BDC must not leak into list_vector_nodes"
    );
    let re_nodes = reopened.list_text_nodes(0).expect("reopen list");
    assert_eq!(re_nodes[0].highlight_color_argb, Some(hl_color));
    let re_det = &reopened.list_text_node_details(0).expect("reopen det")[0];
    assert_eq!(re_det.highlight_color_argb, Some(hl_color));
    let noop_saved = reopened
        .compile_save(SaveMode::Incremental)
        .expect("noop save");
    assert_eq!(
        saved, noop_saved,
        "No-Op save of highlighted PDF must be byte-identical"
    );

    // Clear highlight on reopened session -> save -> reopen -> verify None and no /MattarHighlight left
    let re_id = re_nodes[0].id.clone();
    reopened
        .apply_inline_style(
            0,
            &re_id,
            0,
            re_nodes[0].text.chars().count(),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(None),
            None,
            None,
            2000,
        )
        .expect("clear highlight");
    let cleared_saved = reopened
        .compile_save(SaveMode::Incremental)
        .expect("save cleared");
    let cleared_reader = PdfDocumentReader::parse(&cleared_saved).expect("parse cleared");
    let cleared_page = cleared_reader.page(&cleared_saved, 0).expect("page 0");
    let cleared_stream = cleared_reader
        .read_page_content_bytes(&cleared_saved, cleared_page)
        .expect("stream");
    let cleared_str = String::from_utf8_lossy(&cleared_stream);
    assert!(
        !cleared_str.contains("/MattarHighlight"),
        "Cleared highlight must leave zero /MattarHighlight quads: {cleared_str}"
    );

    let mut reopened2 = PdfSession::open(Arc::new(cleared_saved), None).expect("reopen 2");
    assert_eq!(
        reopened2.list_text_nodes(0).unwrap()[0].highlight_color_argb,
        None
    );
}

#[test]
fn underline_and_strikethrough_toggle_off_after_reopen() {
    let mut session = PdfSession::open(Arc::new(sample_minimal_pdf()), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let node_id = nodes[0].id.clone();
    let len = nodes[0].text.chars().count();

    session
        .apply_inline_style(
            0,
            &node_id,
            0,
            len,
            None,
            None,
            Some(true),
            Some(true),
            None,
            None,
            None,
            None,
            None,
            None,
            1000,
        )
        .expect("enable both");
    let saved = session.compile_save(SaveMode::Incremental).expect("save");

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    assert!(reopened.list_vector_nodes(0).expect("vecs").is_empty());
    let re_nodes = reopened.list_text_nodes(0).expect("list");
    assert!(re_nodes[0].is_underline);
    assert!(re_nodes[0].is_strikethrough);
    let re_id = re_nodes[0].id.clone();

    // Toggle off strikethrough only
    reopened
        .apply_inline_style(
            0,
            &re_id,
            0,
            len,
            None,
            None,
            None,
            Some(false),
            None,
            None,
            None,
            None,
            None,
            None,
            2000,
        )
        .expect("toggle off strike");
    let saved2 = reopened
        .compile_save(SaveMode::Incremental)
        .expect("save 2");
    let r2 = PdfDocumentReader::parse(&saved2).expect("parse 2");
    let s2 = String::from_utf8_lossy(
        &r2.read_page_content_bytes(&saved2, r2.page(&saved2, 0).unwrap())
            .unwrap(),
    )
    .into_owned();
    assert!(
        !s2.contains("/StrikeOut"),
        "StrikeOut BDC must be removed: {s2}"
    );
    assert!(s2.contains("/Underline"), "Underline BDC must stay: {s2}");

    let mut reopened2 = PdfSession::open(Arc::new(saved2), None).expect("reopen 2");
    let n2 = reopened2.list_text_nodes(0).expect("list 2");
    assert!(n2[0].is_underline);
    assert!(!n2[0].is_strikethrough);

    // Toggle off underline too
    let id2 = n2[0].id.clone();
    reopened2
        .apply_inline_style(
            0,
            &id2,
            0,
            len,
            None,
            None,
            Some(false),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            3000,
        )
        .expect("toggle off underline");
    let saved3 = reopened2
        .compile_save(SaveMode::Incremental)
        .expect("save 3");
    let mut reopened3 = PdfSession::open(Arc::new(saved3), None).expect("reopen 3");
    let n3 = reopened3.list_text_nodes(0).expect("list 3");
    assert!(!n3[0].is_underline);
    assert!(!n3[0].is_strikethrough);

    // Third-party geometric underline & strikethrough fallback (non-BDC lines)
    // Baseline at y=700, fs=14 -> visual baseline = 792-700 = 92.
    // Underline at dy = +2.0 (y_pdf=698, visual y=94); StrikeOut at -dy = +4.2 (y_pdf=704.2, visual y=87.8).
    let third_party = b"BT /F1 14 Tf 72 700 Td (Third Party Line) Tj ET\nq 0 0 0 RG 0.8 w 72 698 m 178 698 l S 72 704.2 m 178 704.2 l S Q\n";
    let tp_pdf = build_single_page_helvetica_pdf(third_party, 612.0, 792.0, false, false);

    let mut tp_sess = PdfSession::open(Arc::new(tp_pdf), None).expect("open third party");
    let tp_nodes = tp_sess.list_text_nodes(0).expect("tp list");
    assert!(
        tp_nodes[0].is_underline,
        "Geometric underline fallback must detect underline"
    );
    assert!(
        tp_nodes[0].is_strikethrough,
        "Geometric strike fallback must detect strikethrough"
    );
    assert!(
        tp_sess.list_vector_nodes(0).expect("tp vecs").is_empty(),
        "Matched geometric lines must not be separate VectorPathNodes"
    );

    let tp_id = tp_nodes[0].id.clone();
    let tp_len = tp_nodes[0].text.chars().count();
    tp_sess
        .apply_inline_style(
            0,
            &tp_id,
            0,
            tp_len,
            None,
            None,
            Some(false),
            Some(false),
            None,
            None,
            None,
            None,
            None,
            None,
            1000,
        )
        .expect("toggle off both");
    let tp_saved = tp_sess
        .compile_save(SaveMode::Incremental)
        .expect("save tp");
    let mut tp_re = PdfSession::open(Arc::new(tp_saved), None).expect("reopen tp");
    let tp_re_nodes = tp_re.list_text_nodes(0).expect("tp re list");
    assert!(!tp_re_nodes[0].is_underline);
    assert!(!tp_re_nodes[0].is_strikethrough);
}

#[test]
fn char_spacing_and_leading_trigger_collision_gated_flow() {
    // 1. Open column: two paragraphs separated vertically, increasing leading pushes sibling down
    let open_stream = b"BT /F1 12 Tf 72 700 Td (First line wraps inside column) Tj ET\nBT /F1 12 Tf 72 645 Td (Sibling paragraph below) Tj ET\n";
    let pdf = build_single_page_helvetica_pdf(open_stream, 612.0, 792.0, false, false);

    let mut sess = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = sess.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 2);
    let top_id = nodes[0].id.clone();
    let sib_orig_top = nodes[1].top_pt;
    let len = nodes[0].text.chars().count();

    // Widen char_spacing to force wrap + raise leading to grow box height and push sibling
    sess.resize_text_box_width(0, &top_id, 130.0, 900)
        .expect("narrow box");
    sess.apply_inline_style(
        0,
        &top_id,
        0,
        len,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(1.8),
        Some(26.0),
        1000,
    )
    .expect("apply spacing");

    let sum = sess.list_text_nodes(0).expect("list after");
    assert!((sum[0].char_spacing_pt - 1.8).abs() < 1e-3);
    assert!((sum[0].leading_pt - 26.0).abs() < 1e-3);
    let det = &sess.list_text_node_details(0).expect("det")[0];
    assert!((det.char_spacing_pt - 1.8).abs() < 1e-3);
    assert!(
        sum[1].top_pt > sib_orig_top + 5.0,
        "Sibling paragraph must shift down when spacing/leading grows box: {} -> {}",
        sib_orig_top,
        sum[1].top_pt
    );

    let saved = sess.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let re_nodes = reopened.list_text_nodes(0).expect("reopen list");
    let re_sib = re_nodes
        .iter()
        .find(|n| n.text.contains("Sibling paragraph"))
        .expect("sibling present");
    assert!(re_sib.top_pt > sib_orig_top + 5.0);

    // 2. Bounded card collision: growing leading inside tight stroked card triggers COLLISION & LayoutCollision
    let card_stream = b"q 0 0 0 RG 1 w 60 640 160 70 re S Q\nBT /F1 12 Tf 70 692 Td (Inside bounded card) Tj 0 -14 Td (Second line here) Tj ET\n";
    let cpdf = build_single_page_helvetica_pdf(card_stream, 612.0, 792.0, false, false);

    let mut csess = PdfSession::open(Arc::new(cpdf), None).expect("open card");
    let cnodes = csess.list_text_nodes(0).expect("list card");
    let cid = cnodes[0].id.clone();
    let clen = cnodes[0].text.chars().count();
    let cframe = csess
        .apply_inline_style(
            0,
            &cid,
            0,
            clen,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(2.0),
            Some(36.0),
            1000,
        )
        .expect("apply style inside card");
    assert_ne!(
        cframe.dirty_mask & DirtyMask::COLLISION,
        0,
        "Growing beyond card bottom must set DirtyMask::COLLISION"
    );
    assert!(matches!(
        csess.compile_save(SaveMode::Incremental),
        Err(PdfError::LayoutCollision(_))
    ));
}

#[test]
fn subrange_inline_style_preserves_adjacent_runs_and_toggles_cleanly() {
    let stream = b"BT /F1 14 Tf 72 700 Td (Alpha Beta Gamma Delta) Tj ET\n";
    let pdf = build_single_page_helvetica_pdf(stream, 612.0, 792.0, false, false);

    let mut sess = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nid = sess.list_text_nodes(0).expect("list")[0].id.clone();

    // Style "Beta" [6..10) bold + underline + red
    sess.apply_inline_style(
        0,
        &nid,
        6,
        10,
        Some(true),
        None,
        Some(true),
        None,
        Some(0xFFCC_0000),
        None,
        None,
        None,
        None,
        None,
        1000,
    )
    .expect("style Beta");
    // Style "Gamma" [11..16) Inter + italic + strikethrough
    sess.apply_inline_style(
        0,
        &nid,
        11,
        16,
        None,
        Some(true),
        None,
        Some(true),
        None,
        None,
        Some("Inter"),
        None,
        None,
        None,
        2000,
    )
    .expect("style Gamma");

    let scene = sess.get_page_scene(0).unwrap();
    let tf = scene.find_text_node(&nid).unwrap();
    assert!(
        tf.runs.len() >= 4,
        "Surrounding runs must stay distinct: {:?}",
        tf.runs
    );
    assert!(!tf.runs[0].is_bold && !tf.runs[0].is_underline);
    let beta_run = tf
        .runs
        .iter()
        .find(|r| r.start_char == 6 && r.end_char == 10)
        .unwrap();
    assert!(beta_run.is_bold && beta_run.is_underline && beta_run.color_argb == 0xFFCC_0000);
    let gamma_run = tf
        .runs
        .iter()
        .find(|r| r.start_char == 11 && r.end_char == 16)
        .unwrap();
    assert!(
        gamma_run.is_italic
            && gamma_run.is_strikethrough
            && gamma_run.font_key.starts_with("MattarInter_")
    );

    // Toggle off underline on [6..10) -> Gamma's strikethrough stays intact
    sess.apply_inline_style(
        0,
        &nid,
        6,
        10,
        None,
        None,
        Some(false),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        3000,
    )
    .expect("toggle off Beta underline");
    let saved = sess.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let extracted = reopened.extract_page_text(0).expect("extract");
    assert!(extracted.contains("Alpha Beta Gamma Delta"));
    let re_tf = reopened.ensure_page_scene(0).expect("ensure page scene");
    let re_node = re_tf
        .root
        .children
        .iter()
        .find_map(|c| match c.as_ref() {
            SceneNode::TextFrame(t) => Some(t),
            _ => None,
        })
        .unwrap();
    assert!(re_node.runs.iter().any(|r| r.is_strikethrough));
    assert!(re_node.runs.iter().all(|r| !r.is_underline));
}

#[test]
fn add_text_node_error_fidelity_and_success_round_trip() {
    let mut sess = PdfSession::open(Arc::new(sample_minimal_pdf()), None).expect("open");
    let base_req = |text: &str, page: usize, family: &str| AddTextRequest {
        page_index: page,
        text: text.to_string(),
        x_pt: 72.0,
        y_pt: 200.0,
        width_pt: 200.0,
        font_family: family.to_string(),
        font_size_pt: 14.0,
        color_argb: 0xFF00_0000,
        alignment: TextAlignment::Left,
        bold: false,
        italic: false,
        underline: false,
        strikethrough: false,
        highlight_color_argb: None,
        letter_spacing_pt: 0.0,
        line_spacing_scale: 1.2,
        timestamp_ms: 1000,
    };

    assert!(matches!(
        sess.add_text_node(base_req("   ", 0, "Inter")),
        Err(PdfError::InvalidPdf(_))
    ));
    let mut nan_req = base_req("Hello", 0, "Inter");
    nan_req.x_pt = f32::NAN;
    assert!(matches!(
        sess.add_text_node(nan_req),
        Err(PdfError::InvalidPdf(_))
    ));
    assert!(matches!(
        sess.add_text_node(base_req("مرحبا", 0, "Inter")),
        Err(PdfError::ReadOnlyScript(_))
    ));
    assert!(matches!(
        sess.add_text_node(base_req("你好", 0, "NotoSans")),
        Err(PdfError::ReadOnlyScript(_))
    ));
    assert!(matches!(
        sess.add_text_node(base_req("Valid", 99, "Inter")),
        Err(PdfError::PageOutOfBounds(99))
    ));

    let added_inter = sess
        .add_text_node(base_req("Inter Box", 0, "Inter"))
        .expect("add Inter");
    let added_noto = sess
        .add_text_node(AddTextRequest {
            y_pt: 260.0,
            ..base_req("Noto Box", 0, "NotoSans")
        })
        .expect("add Noto");
    assert!(
        sess.get_layout(&added_inter.node_id).unwrap().glyphs[0]
            .font_key
            .starts_with("MattarInter_")
    );
    assert!(
        sess.get_layout(&added_noto.node_id).unwrap().glyphs[0]
            .font_key
            .starts_with("MattarNoto_")
    );

    let saved = sess.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let text = reopened.extract_page_text(0).expect("extract");
    assert!(text.contains("Inter Box") && text.contains("Noto Box"));
}

#[test]
fn add_text_node_rejects_overlapping_box_with_layout_collision() {
    // Page contains "Blocker Text" at visual top ~92 (PDF y=700, font 14).
    let stream = "BT /F1 14 Tf 1 0 0 1 72 700 Tm (Blocker Text) Tj ET\n";
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");

    let baseline = session.list_text_nodes(0).expect("list");
    assert_eq!(baseline.len(), 1);
    assert_eq!(baseline[0].text, "Blocker Text");

    // Overlapping insert mirrors the failing Kotlin case: visual top 84, width 180, font 12,
    // line spacing 1.25 -> box sits on top of the blocker (visual ~84..99 vs blocker ~92..106).
    let overlap_req = AddTextRequest {
        page_index: 0,
        text: "Colliding Box".to_string(),
        x_pt: 72.0,
        y_pt: 84.0,
        width_pt: 180.0,
        font_family: "Helvetica".to_string(),
        font_size_pt: 12.0,
        color_argb: 0xFF00_0000,
        alignment: TextAlignment::Left,
        bold: false,
        italic: false,
        underline: false,
        strikethrough: false,
        highlight_color_argb: None,
        letter_spacing_pt: 0.0,
        line_spacing_scale: 1.25,
        timestamp_ms: 3,
    };
    let res = session.add_text_node(overlap_req.clone());
    assert!(
        matches!(res, Err(PdfError::LayoutCollision(_))),
        "overlapping add_text_node must fail with LayoutCollision, got {res:?}"
    );

    // Scene, revision (via undo history), and save must be completely untouched: no partial
    // mutation may leak through on a rejected insert.
    let after = session.list_text_nodes(0).expect("list after");
    assert_eq!(after.len(), 1);
    assert_eq!(after[0].text, "Blocker Text");
    assert!(
        session.undo().is_none(),
        "no undo entry may be pushed for a rejected add_text_node"
    );
    assert!(
        session.compile_save(SaveMode::Incremental).is_ok(),
        "save must not be corrupted by a rejected insert"
    );

    // A non-overlapping insert in free space must still succeed (not overly aggressive).
    let free_req = AddTextRequest {
        y_pt: 400.0,
        ..overlap_req
    };
    let added = session
        .add_text_node(free_req)
        .expect("add_text_node in free space must succeed");
    let after2 = session.list_text_nodes(0).expect("list after free insert");
    assert_eq!(after2.len(), 2);
    assert!(after2.iter().any(|n| n.id == added.node_id));
}

#[test]
fn vector_path_extract_recolor_move_delete_and_excludes_decorations() {
    // Page with:
    // 1. Full-page white background wipe (must be excluded)
    // 2. Clipping rectangle `re W n` (must be excluded)
    // 3. `/MattarHighlight` BDC quad (must be excluded)
    // 4. `/MattarDecoration` BDC line (must be excluded)
    // 5. Real painted vector inside a rotated/CTM-scaled block: `2 0 0 2 50 100 cm` + `10 100 60 30 re B`
    let stream = concat!(
        "q 1 1 1 rg 0 0 612 792 re f Q\n",
        "q 0 0 612 792 re W n ",
        "/MattarHighlight << /Color 4294962776 >> BDC q 1 1 0 rg 72 695 100 18 re f Q EMC\n",
        "/MattarDecoration << /Kind /Underline >> BDC q 0 0 0 RG 1 w 72 698 m 172 698 l S Q EMC\n",
        "BT /F1 14 Tf 72 700 Td (Decorated Text) Tj ET\n",
        "q 2 0 0 2 50 100 cm 0.2 0.3 0.9 rg 0.9 0.1 0.1 RG 1.5 w 20 120 40 25 re B Q\n",
        "Q\n",
    );
    let content = stream_obj("", stream.as_bytes());
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /CropBox [10 10 602 782] /Rotate 90 /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
    ]);

    let mut sess = PdfSession::open(Arc::new(pdf.clone()), None).expect("open");
    let vecs = sess.list_vector_nodes(0).expect("list vectors");
    assert_eq!(
        vecs.len(),
        1,
        "Only the real CTM-scaled vector must be extracted, got {:?}",
        vecs
    );
    let vec_id = vecs[0].id.clone();

    // No-Op identity before edits
    assert_eq!(sess.compile_save(SaveMode::Incremental).unwrap(), pdf);

    // hit_test_vector hits inside bounds and misses outside
    let cx = (vecs[0].left_pt + vecs[0].right_pt) * 0.5;
    let cy = (vecs[0].top_pt + vecs[0].bottom_pt) * 0.5;
    assert_eq!(
        sess.hit_test_vector(0, cx, cy).unwrap().as_deref(),
        Some(vec_id.as_str())
    );
    assert_eq!(sess.hit_test_vector(0, 5.0, 5.0).unwrap(), None);

    // Recolor with semi-transparent fill + stroke width change, verify underlay omits original vector
    sess.recolor_vector_node(
        0,
        &vec_id,
        Some(0x80_11_AA_22),
        Some(0xFF_00_11_99),
        Some(4.5),
        1000,
    )
    .expect("recolor vector");
    let previews = sess.build_layer_preview_pdfs(0).expect("layer previews");
    let ul_reader = PdfDocumentReader::parse(&previews.underlay_pdf).expect("parse ul");
    let ul_stream = String::from_utf8_lossy(
        &ul_reader
            .read_page_content_bytes(
                &previews.underlay_pdf,
                ul_reader.page(&previews.underlay_pdf, 0).unwrap(),
            )
            .unwrap(),
    )
    .into_owned();
    assert!(
        !ul_stream.contains("20 120 40 25 re"),
        "Promoted vector must be omitted from underlay"
    );

    let saved_recolor = sess
        .compile_save(SaveMode::Incremental)
        .expect("save recolor");
    let mut re1 = PdfSession::open(Arc::new(saved_recolor), None).expect("reopen 1");
    let vecs1 = re1.list_vector_nodes(0).expect("list 1");
    assert_eq!(
        vecs1.len(),
        1,
        "In-place ReplaceVector must not duplicate vector"
    );
    assert_eq!(vecs1[0].fill_color_argb, Some(0x80_11_AA_22));
    assert_eq!(vecs1[0].stroke_color_argb, Some(0xFF_00_11_99));
    assert!((vecs1[0].stroke_width_pt - 4.5).abs() < 0.1);
    let cx0 = (vecs[0].left_pt + vecs[0].right_pt) * 0.5;
    let cx1 = (vecs1[0].left_pt + vecs1[0].right_pt) * 0.5;
    assert!(
        (cx1 - cx0).abs() <= 0.15,
        "Recolor must preserve vector center X: {cx0} -> {cx1}"
    );

    // Move vector and verify bounds shift cleanly across save/reopen
    let v1_id = vecs1[0].id.clone();
    re1.transform_node(0, &v1_id, 25.0, -15.0, 1.0, 1.0, 2000)
        .expect("move vector");
    let saved_moved = re1.compile_save(SaveMode::Incremental).expect("save moved");
    let mut re2 = PdfSession::open(Arc::new(saved_moved), None).expect("reopen 2");
    let vecs2 = re2.list_vector_nodes(0).expect("list 2");
    assert_eq!(vecs2.len(), 1);
    assert!((vecs2[0].left_pt - (vecs1[0].left_pt + 25.0)).abs() <= 0.5);
    assert!((vecs2[0].top_pt - (vecs1[0].top_pt - 15.0)).abs() <= 0.5);

    // Delete vector + undo/redo + save/reopen
    let v2_id = vecs2[0].id.clone();
    re2.delete_node(0, &v2_id, 3000).expect("delete vector");
    assert!(re2.list_vector_nodes(0).unwrap().is_empty());
    assert!(re2.undo().is_some());
    assert_eq!(re2.list_vector_nodes(0).unwrap().len(), 1);
    assert!(re2.redo().is_some());
    assert!(re2.list_vector_nodes(0).unwrap().is_empty());
    let saved_deleted = re2
        .compile_save(SaveMode::Incremental)
        .expect("save deleted");
    let mut re3 = PdfSession::open(Arc::new(saved_deleted), None).expect("reopen 3");
    assert!(re3.list_vector_nodes(0).unwrap().is_empty());
}

#[test]
fn non_finite_style_and_transform_inputs_return_invalid_pdf_without_hang() {
    let stream = "0.2 0.3 0.9 rg 0.9 0.1 0.1 RG 1.5 w 100 500 80 40 re B\nBT /F1 12 Tf 1 0 0 1 72 700 Tm (Hello World) Tj ET\n";
    let pdf = build_custom_stream_pdf(stream);
    let mut sess = PdfSession::open(Arc::new(pdf), None).expect("open");
    let text_id = sess.list_text_nodes(0).expect("list text")[0].id.clone();
    let vec_id = sess.list_vector_nodes(0).expect("list vec")[0].id.clone();

    for bad in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
        assert!(matches!(
            sess.apply_inline_style(
                0,
                &text_id,
                0,
                5,
                None,
                None,
                None,
                None,
                None,
                Some(bad),
                None,
                None,
                None,
                None,
                100
            ),
            Err(PdfError::InvalidPdf(_))
        ));
        assert!(matches!(
            sess.apply_inline_style(
                0,
                &text_id,
                0,
                5,
                None,
                None,
                None,
                None,
                None,
                None,
                None,
                None,
                Some(bad),
                None,
                101
            ),
            Err(PdfError::InvalidPdf(_))
        ));
        assert!(matches!(
            sess.apply_inline_style(
                0,
                &text_id,
                0,
                5,
                None,
                None,
                None,
                None,
                None,
                None,
                None,
                None,
                None,
                Some(bad),
                102
            ),
            Err(PdfError::InvalidPdf(_))
        ));
        assert!(matches!(
            sess.recolor_vector_node(
                0,
                &vec_id,
                Some(0xFF11_2233),
                Some(0xFF44_5566),
                Some(bad),
                103
            ),
            Err(PdfError::InvalidPdf(_))
        ));
        assert!(matches!(
            sess.transform_node(0, &text_id, bad, 0.0, 1.0, 1.0, 104),
            Err(PdfError::InvalidPdf(_))
        ));
        assert!(matches!(
            sess.transform_node(0, &text_id, 0.0, bad, 1.0, 1.0, 105),
            Err(PdfError::InvalidPdf(_))
        ));
        assert!(matches!(
            sess.transform_node(0, &text_id, 0.0, 0.0, bad, 1.0, 106),
            Err(PdfError::InvalidPdf(_))
        ));
        assert!(matches!(
            sess.transform_node(0, &text_id, 0.0, 0.0, 1.0, bad, 107),
            Err(PdfError::InvalidPdf(_))
        ));
        assert!(matches!(
            sess.rotate_node(0, &text_id, bad, 108),
            Err(PdfError::InvalidPdf(_))
        ));
        assert!(matches!(
            sess.resize_text_box_width(0, &text_id, bad, 109),
            Err(PdfError::InvalidPdf(_))
        ));
    }

    let saved = sess
        .compile_save(SaveMode::Incremental)
        .expect("save cleanly");
    let saved_str = String::from_utf8_lossy(&saved);
    assert!(!saved_str.contains("inf w"));
    assert!(!saved_str.contains("NaN"));

    // Defense-in-depth: directly ensure `emit_text_frame_operators` cannot hang if given a
    // synthetic NaN/Inf glyph inside `ShapedTextLayout`.
    let nan_layout = crate::text::shaper::ShapedTextLayout {
        source_text_shows: Arc::new(Vec::new()),
        text: "A".to_string(),
        outlines: Arc::new(Vec::new()),
        glyphs: Arc::new(vec![crate::text::shaper::ShapedGlyph {
            outline_id: 0,
            char_index: 0,
            char_utf16: 'A' as u16,
            font_key: Arc::from("F1"),
            encoded_bytes: crate::scene::GlyphBytes::from_byte(b'A'),
            x_pt: 72.0,
            baseline_pt: 100.0,
            advance_pt: 8.0,
            pdf_width_1000: 667.0,
            shaped_advance_1000: 667.0,
            font_size_pt: f32::NAN,
            char_spacing_pt: f32::INFINITY,
            horiz_scale_pct: 100.0,
            rotation_deg: 0.0,
            color_argb: 0xFF00_0000,
            stroke_color_argb: 0xFF00_0000,
            fill_paint: None,
            stroke_paint: None,
            stroke_width_pt: 0.0,
            render_mode: 0,
            blend_mode: crate::scene::BlendMode::Normal,
            style_flags: 0,
            bounds_pt: crate::scene::PdfRect {
                left: 72.0,
                top: 88.0,
                right: 80.0,
                bottom: 102.0,
            },
            line_index: 0,
            subset_missing: false,
            embedded_subset_program: None,
            embedded_subset_metadata: None,
            highlight_color_argb: None,
        }]),
        caret_stops: Arc::new(Vec::new()),
        selection_rects: Vec::new(),
        underlines: Arc::new(Vec::new()),
        highlight_rects: Arc::new(Vec::new()),
        clip_paths: Arc::new(Vec::new()),
        pdf_text_linear: crate::scene::PdfMatrix::default(),
        horiz_scale_pct: 100.0,
        text_rise: 0.0,
        char_spacing: 0.0,
        word_spacing: 0.0,
        leading_pt: 14.0,
        page_rotate_deg: 0,
    };
    let mut ext_gstates = crate::pdf::compiler::ExtGStateRegistry::default();
    let emitted = crate::pdf::compiler::SceneToPdfCompiler::emit_text_frame_inner_operators(
        &nan_layout,
        [0.0, 0.0, 0.0, 792.0],
        None,
        &mut ext_gstates,
    );
    assert!(!emitted.is_empty());
}

#[test]
fn multiline_four_line_highlight_underline_strike_reattaches_and_clears_cleanly() {
    let base_pdf = sample_minimal_pdf();
    let mut sess = PdfSession::open(Arc::new(base_pdf), None).expect("open");
    let hl_color = 0xFFFF_F59D;

    let added = sess
        .add_text_node(AddTextRequest {
            page_index: 0,
            x_pt: 72.0,
            y_pt: 140.0,
            width_pt: 110.0,
            text: "Four wrapped lines of highlighted underlined struck text for reopen".to_string(),
            font_family: "Inter".to_string(),
            font_size_pt: 12.0,
            color_argb: 0xFF11_2233,
            bold: false,
            italic: false,
            underline: true,
            strikethrough: true,
            highlight_color_argb: Some(hl_color),
            alignment: TextAlignment::Left,
            letter_spacing_pt: 0.0,
            line_spacing_scale: 1.25,
            timestamp_ms: 1000,
        })
        .expect("add 4-line node");

    let layout_before = sess.get_layout(&added.node_id).expect("added layout");
    let layout_lines = layout_before
        .glyphs
        .iter()
        .map(|g| g.line_index)
        .max()
        .unwrap_or(0)
        + 1;
    assert!(
        layout_lines >= 4,
        "Expected >= 4 wrapped lines in layout, got {layout_lines}"
    );

    let saved = sess
        .compile_save(SaveMode::Incremental)
        .expect("save 4-line");
    let mut reopened = PdfSession::open(Arc::new(saved.clone()), None).expect("reopen 4-line");
    let nodes = reopened.list_text_nodes(0).expect("list reopened");
    let target = nodes
        .iter()
        .find(|n| n.text.contains("Four wrapped lines"))
        .expect("find reopened paragraph");
    assert_eq!(target.highlight_color_argb, Some(hl_color));
    assert!(target.is_underline);
    assert!(target.is_strikethrough);
    let reopened_detail = reopened
        .list_text_node_details(0)
        .unwrap()
        .into_iter()
        .find(|d| d.id == target.id)
        .expect("reopened detail");
    assert!(
        reopened_detail.line_count >= 4,
        "Expected >= 4 lines after reopen, got {}",
        reopened_detail.line_count
    );
    let target_id = target.id.clone();

    // Clear highlight on reopened 4-line paragraph and verify zero orphaned /MattarHighlight
    let text_len = target.text.chars().count();
    reopened
        .apply_inline_style(
            0,
            &target_id,
            0,
            text_len,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(None),
            None,
            None,
            2000,
        )
        .expect("clear highlight");
    let saved_cleared = reopened
        .compile_save(SaveMode::Incremental)
        .expect("save cleared");
    let cleared_reader = PdfDocumentReader::parse(&saved_cleared).expect("parse cleared");
    let cleared_stream = String::from_utf8_lossy(
        &cleared_reader
            .read_page_content_bytes(
                &saved_cleared,
                cleared_reader.page(&saved_cleared, 0).unwrap(),
            )
            .unwrap(),
    )
    .into_owned();
    assert!(
        !cleared_stream.contains("MattarHighlight"),
        "Cleared 4-line highlight left orphaned /MattarHighlight block:\n{cleared_stream}"
    );

    let mut reopened_cleared =
        PdfSession::open(Arc::new(saved_cleared), None).expect("reopen cleared");
    let after_clear = reopened_cleared
        .list_text_nodes(0)
        .expect("list after clear")
        .into_iter()
        .find(|n| n.text.contains("Four wrapped lines"))
        .expect("find paragraph after clear");
    assert_eq!(after_clear.highlight_color_argb, None);
    assert!(after_clear.is_underline);
    assert!(after_clear.is_strikethrough);

    // Also verify delete_node on the reopened 4-line highlighted paragraph strips /MattarHighlight
    let mut reopened_for_del = PdfSession::open(Arc::new(saved), None).expect("reopen for delete");
    let del_id = reopened_for_del
        .list_text_nodes(0)
        .unwrap()
        .into_iter()
        .find(|n| n.text.contains("Four wrapped lines"))
        .unwrap()
        .id;
    reopened_for_del
        .delete_node(0, &del_id, 3000)
        .expect("delete 4-line highlighted paragraph");
    let saved_del = reopened_for_del
        .compile_save(SaveMode::FullOptimize)
        .expect("save deleted");
    let del_reader = PdfDocumentReader::parse(&saved_del).expect("parse deleted");
    let del_stream = String::from_utf8_lossy(
        &del_reader
            .read_page_content_bytes(&saved_del, del_reader.page(&saved_del, 0).unwrap())
            .unwrap(),
    )
    .into_owned();
    assert!(
        !del_stream.contains("MattarHighlight"),
        "Deleted 4-line highlight left orphaned /MattarHighlight block"
    );
}

#[test]
fn transform_node_without_promote_preserves_highlight_and_decorations() {
    let base_pdf = sample_minimal_pdf();
    let mut sess = PdfSession::open(Arc::new(base_pdf), None).expect("open");
    let hl_color = 0xFFFF_F59D;

    sess.add_text_node(AddTextRequest {
        page_index: 0,
        x_pt: 72.0,
        y_pt: 160.0,
        width_pt: 180.0,
        text: "Move without promote test".to_string(),
        font_family: "Inter".to_string(),
        font_size_pt: 12.0,
        color_argb: 0xFF00_0000,
        bold: false,
        italic: false,
        underline: true,
        strikethrough: true,
        highlight_color_argb: Some(hl_color),
        alignment: TextAlignment::Left,
        letter_spacing_pt: 0.0,
        line_spacing_scale: 1.2,
        timestamp_ms: 1000,
    })
    .expect("add node");
    let seeded = sess.compile_save(SaveMode::Incremental).expect("save seed");

    // Test both pure move (1.0, 1.0) and move+scale (1.25, 1.25) across Incremental and FullOptimize
    for (mode, sx, sy) in [
        (SaveMode::Incremental, 1.0f32, 1.0f32),
        (SaveMode::FullOptimize, 1.25f32, 1.25f32),
    ] {
        let mut reopened = PdfSession::open(Arc::new(seeded.clone()), None).expect("reopen seed");
        let node = reopened
            .list_text_nodes(0)
            .unwrap()
            .into_iter()
            .find(|n| n.text.contains("Move without promote"))
            .expect("find target");
        assert_eq!(node.highlight_color_argb, Some(hl_color));
        assert!(node.is_underline);
        assert!(node.is_strikethrough);
        let orig_left = node.left_pt;
        let orig_top = node.top_pt;

        // Intentionally call transform_node WITHOUT promote_node
        reopened
            .transform_node(0, &node.id, 40.0, 50.0, sx, sy, 2000)
            .expect("transform_node");
        let saved = reopened.compile_save(mode).expect("compile_save");
        let mut after_open = PdfSession::open(Arc::new(saved), None).expect("reopen moved");
        let moved = after_open
            .list_text_nodes(0)
            .unwrap()
            .into_iter()
            .find(|n| n.text.contains("Move without promote"))
            .expect("find moved");
        assert_eq!(
            moved.highlight_color_argb,
            Some(hl_color),
            "Highlight lost after transform_node ({mode:?})"
        );
        assert!(
            moved.is_underline,
            "Underline lost after transform_node ({mode:?})"
        );
        assert!(
            moved.is_strikethrough,
            "Strikethrough lost after transform_node ({mode:?})"
        );
        assert!((moved.left_pt - (orig_left + 40.0)).abs() <= 2.0);
        assert!((moved.top_pt - (orig_top + 50.0)).abs() <= 2.0);
    }

    // Also verify resize_text_box_width and rotate_node independently preserve highlight, underline, and strikethrough
    let mut reopened_box =
        PdfSession::open(Arc::new(seeded.clone()), None).expect("reopen for box");
    let box_id = reopened_box
        .list_text_nodes(0)
        .unwrap()
        .into_iter()
        .find(|n| n.text.contains("Move without promote"))
        .unwrap()
        .id;
    reopened_box
        .resize_text_box_width(0, &box_id, 110.0, 3000)
        .expect("resize_text_box_width");
    let saved_box = reopened_box
        .compile_save(SaveMode::Incremental)
        .expect("save resized");
    let mut reopened_after_box =
        PdfSession::open(Arc::new(saved_box), None).expect("reopen resized");
    let box_nodes = reopened_after_box.list_text_nodes(0).unwrap();
    assert!(
        box_nodes
            .iter()
            .any(|n| n.highlight_color_argb == Some(hl_color))
    );
    assert!(
        box_nodes
            .iter()
            .any(|n| n.is_underline && n.is_strikethrough)
    );

    let mut reopened_rot = PdfSession::open(Arc::new(seeded), None).expect("reopen for rotate");
    let rot_id = reopened_rot
        .list_text_nodes(0)
        .unwrap()
        .into_iter()
        .find(|n| n.text.contains("Move without promote"))
        .unwrap()
        .id;
    reopened_rot
        .rotate_node(0, &rot_id, 15.0, 4000)
        .expect("rotate_node");
    let saved_rot = reopened_rot
        .compile_save(SaveMode::Incremental)
        .expect("save rotated");
    let mut reopened_after_rot = PdfSession::open(Arc::new(saved_rot), None).expect("reopen rot");
    let rot_node = reopened_after_rot
        .list_text_nodes(0)
        .unwrap()
        .into_iter()
        .find(|n| n.text.contains("Move without promote"))
        .expect("find rotated");
    assert_eq!(rot_node.highlight_color_argb, Some(hl_color));
    assert!(rot_node.is_underline);
    assert!(rot_node.is_strikethrough);
}

#[test]
fn shared_highlight_span_dedup_prioritizes_omit_over_flow_shift() {
    let stream = concat!(
        "/MattarHighlight << /Color 4294964637 >> BDC\n",
        "q 1 1 0 rg 72 680 120 16 re f 72 640 120 16 re f Q\n",
        "EMC\n",
        "BT /F1 12 Tf 1 0 0 1 72 684 Tm (Line One) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 644 Tm (Line Two) Tj ET\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut sess = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = sess.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 2, "Gap >= 40pt keeps two unmerged lines");
    assert_eq!(nodes[0].highlight_color_argb, Some(0xFFFF_F59D));
    assert_eq!(nodes[1].highlight_color_argb, Some(0xFFFF_F59D));

    // Mutate Line One (clears highlight -> OmitSpan on shared hl.span) and give Line Two a flow shift
    // (ShiftGraphic on same shared hl.span); OmitSpan / Omit must win cleanly without keeping old highlight.
    let id0 = nodes[0].id.clone();
    let id1 = nodes[1].id.clone();
    let len0 = nodes[0].text.chars().count();
    sess.apply_inline_style(
        0,
        &id0,
        0,
        len0,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(None),
        None,
        None,
        1000,
    )
    .expect("clear hl on line 0");

    let mut shifts = std::collections::HashMap::new();
    shifts.insert(id1, 18.0);
    let mut any_changed = false;
    let scene = sess.get_page_scene(0).unwrap();
    let shifted_scene = scene.with_flow_shifts(&shifts, &mut any_changed);
    assert!(any_changed);

    let raw_content = sess
        .reader
        .read_page_content_bytes(
            sess.reader.pdf_slice(sess.source.as_slice()),
            sess.reader
                .page(sess.reader.pdf_slice(sess.source.as_slice()), 0)
                .unwrap(),
        )
        .expect("read page 0 content");
    let previews =
        crate::pdf::compiler::SceneToPdfCompiler::build_layer_preview_pdfs_with_raw_and_cache(
            &sess.reader,
            sess.source.as_slice(),
            &shifted_scene,
            &raw_content,
            None,
        )
        .expect("layer previews");
    let ul_reader = PdfDocumentReader::parse(&previews.underlay_pdf).expect("parse ul");
    let ul_stream = String::from_utf8_lossy(
        &ul_reader
            .read_page_content_bytes(
                &previews.underlay_pdf,
                ul_reader.page(&previews.underlay_pdf, 0).unwrap(),
            )
            .unwrap(),
    )
    .into_owned();
    assert!(
        !ul_stream.contains("MattarHighlight"),
        "Omit must win over ShiftGraphic in underlay:\n{ul_stream}"
    );

    let mut scenes = std::collections::HashMap::new();
    scenes.insert(0usize, Arc::new(shifted_scene));
    let mut layouts = std::collections::HashMap::new();
    if let Some(l) = sess.get_layout(&id0) {
        layouts.insert(id0, l);
    }
    let mut page_content_cache = crate::pdf::compiler::PageContentCache::new();
    let saved = crate::pdf::compiler::SceneToPdfCompiler::compile_with_options_and_cache(
        &sess.reader,
        sess.source.as_slice(),
        &scenes,
        &layouts,
        SaveMode::Incremental,
        false,
        &mut page_content_cache,
    )
    .expect("compile");
    let saved_reader = PdfDocumentReader::parse(&saved).expect("parse saved");
    let saved_stream = String::from_utf8_lossy(
        &saved_reader
            .read_page_content_bytes(&saved, saved_reader.page(&saved, 0).unwrap())
            .unwrap(),
    )
    .into_owned();
    assert!(
        !saved_stream.contains("MattarHighlight"),
        "OmitSpan must win over ShiftGraphic in splice_stream:\n{saved_stream}"
    );
}

#[test]
fn multiline_newline_edit_reopens_as_single_text_frame() {
    let stream = b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (Line One Alpha Line Two Beta) Tj ET\n";
    let pdf = build_single_page_pdf(stream, &[], "");
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    let nid = nodes[0].id.clone();

    let new_text = "Line One\nLine Two".to_string();
    let nl = new_text.chars().count();
    session
        .replace_text(0, &nid, new_text.clone(), nl, None, 1000)
        .expect("replace with newline");
    session
        .apply_inline_style(
            0,
            &nid,
            0,
            nl,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(Some(0xFFFFFF00)),
            None,
            None,
            2000,
        )
        .expect("highlight yellow");
    let saved = session.compile_save(SaveMode::Incremental).expect("save");

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let re_nodes = reopened.list_text_nodes(0).expect("list reopened");
    assert_eq!(
        re_nodes.len(),
        1,
        "Reopened page must expose exactly 1 merged TextFrameNode, got {}: {:?}",
        re_nodes.len(),
        re_nodes.iter().map(|n| n.text.clone()).collect::<Vec<_>>()
    );
    assert_eq!(re_nodes[0].text, new_text);
    assert_eq!(re_nodes[0].highlight_color_argb, Some(0xFFFFFF00));
}

fn build_multipage_shared_font_pdf() -> Vec<u8> {
    let s0 = stream_obj("", b"BT /F1 14 Tf 72 700 Td (Alpha) Tj ET\n");
    let s1 = stream_obj("", b"BT /F1 14 Tf 72 700 Td (Alpha) Tj ET\n");
    let s2 = stream_obj("", b"BT /F2 14 Tf 72 700 Td (Alpha) Tj ET\n");
    build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 10 0 R >> >> /Contents 6 0 R >>".to_vec(),
        ),
        (
            4,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 10 0 R >> >> /Contents 7 0 R >>".to_vec(),
        ),
        (
            5,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F2 10 0 R >> >> /Contents 8 0 R >>".to_vec(),
        ),
        (6, s0),
        (7, s1),
        (8, s2),
        (10, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
    ])
}

#[test]
fn shared_indirect_font_deduplicates_handle_and_outline_cache_across_pages() {
    let pdf = build_multipage_shared_font_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open multi-page PDF");

    let p0_nodes = session.list_text_nodes(0).expect("page 0");
    let p1_nodes = session.list_text_nodes(1).expect("page 1");
    let p2_nodes = session.list_text_nodes(2).expect("page 2");

    assert_eq!(p0_nodes[0].font_key, "F1");
    assert_eq!(p1_nodes[0].font_key, "__fx10__F1");
    assert_eq!(p2_nodes[0].font_key, "__fx10__F2");

    let h0 = session.font_atlas.get_arc("F1").expect("page 0 handle");
    let h1 = session
        .font_atlas
        .get_arc("__fx10__F1")
        .expect("page 1 handle");
    let h2 = session
        .font_atlas
        .get_arc("__fx10__F2")
        .expect("page 2 handle");
    assert!(
        Arc::ptr_eq(&h0, &h1),
        "page 0 and page 1 should share one PdfFontHandle Arc"
    );
    assert!(
        Arc::ptr_eq(&h0, &h2),
        "aliased resource name F2 should share one PdfFontHandle Arc"
    );
    assert!(session.font_atlas.contains_resource_name("F1"));
    assert!(session.font_atlas.contains_resource_name("F2"));

    let crop = [0.0, 0.0, 612.0, 792.0];
    let trm = crate::scene::PdfMatrix {
        a: 14.0,
        b: 0.0,
        c: 0.0,
        d: 14.0,
        e: 72.0,
        f: 700.0,
    };
    let trm_shifted = crate::scene::PdfMatrix { e: 120.0, ..trm };

    let (hits0, misses0) = session.font_atlas.cache_stats();
    let o0 = session
        .font_atlas
        .build_outline_trm("F1", Some(b'A' as u32), 'A', trm, crop, 0, None, None)
        .expect("page 0 outline");
    let (hits1, misses1) = session.font_atlas.cache_stats();
    assert_eq!(misses1, misses0 + 1);
    assert_eq!(hits1, hits0);

    // Same transform on page 1 and page 2 keys hits translation-invariant outline cache and reuses outline_id.
    let o1 = session
        .font_atlas
        .build_outline_trm(
            "__fx10__F1",
            Some(b'A' as u32),
            'A',
            trm,
            crop,
            0,
            None,
            None,
        )
        .expect("page 1 outline");
    let o2 = session
        .font_atlas
        .build_outline_trm(
            "__fx10__F2",
            Some(b'A' as u32),
            'A',
            trm,
            crop,
            0,
            None,
            None,
        )
        .expect("page 2 outline");
    // Shifted position on page 2 key hits translation-invariant local outline cache and reuses outline_id.
    let o3 = session
        .font_atlas
        .build_outline_trm(
            "__fx10__F2",
            Some(b'A' as u32),
            'A',
            trm_shifted,
            crop,
            0,
            None,
            None,
        )
        .expect("shifted page 2 outline");
    assert_eq!(o1.outline_id, o0.outline_id);
    assert_eq!(o2.outline_id, o0.outline_id);
    assert_eq!(o3.outline_id, o0.outline_id);
    let (hits2, misses2) = session.font_atlas.cache_stats();
    assert_eq!(
        misses2, misses1,
        "shared indirect font aliases must not miss outline cache"
    );
    assert_eq!(hits2, hits1 + 3);

    // fork_for_edit preserves by_object mapping.
    let mut forked = session.fork_for_edit();
    assert!(
        forked
            .font_atlas
            .alias_by_object("__forked_obj10__".to_string(), (10, 0))
    );
    let forked_h = forked
        .font_atlas
        .get_arc("__forked_obj10__")
        .expect("forked by_object");
    assert!(Arc::ptr_eq(&h0, &forked_h));
}

#[test]
fn shared_indirect_font_out_of_order_parsing_aliases_page_zero_without_reparsing() {
    let pdf = build_multipage_shared_font_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open multi-page PDF");

    // Parse page 1 before page 0.
    let p1_nodes = session.list_text_nodes(1).expect("page 1");
    let p0_nodes = session.list_text_nodes(0).expect("page 0");
    let p2_nodes = session.list_text_nodes(2).expect("page 2");

    assert_eq!(p1_nodes[0].font_key, "__fx10__F1");
    assert_eq!(p0_nodes[0].font_key, "F1");
    assert_eq!(p2_nodes[0].font_key, "__fx10__F2");

    let h0 = session.font_atlas.get_arc("F1").expect("page 0 handle");
    let h1 = session
        .font_atlas
        .get_arc("__fx10__F1")
        .expect("page 1 handle");
    let h2 = session
        .font_atlas
        .get_arc("__fx10__F2")
        .expect("page 2 handle");
    assert!(Arc::ptr_eq(&h1, &h0));
    assert!(Arc::ptr_eq(&h1, &h2));

    let crop = [0.0, 0.0, 612.0, 792.0];
    let trm = crate::scene::PdfMatrix {
        a: 14.0,
        b: 0.0,
        c: 0.0,
        d: 14.0,
        e: 72.0,
        f: 700.0,
    };
    let (_, misses0) = session.font_atlas.cache_stats();
    assert!(
        session
            .font_atlas
            .build_outline_trm(
                "__fx10__F1",
                Some(b'A' as u32),
                'A',
                trm,
                crop,
                0,
                None,
                None
            )
            .is_some()
    );
    let (hits1, misses1) = session.font_atlas.cache_stats();
    assert_eq!(misses1, misses0 + 1);
    assert!(
        session
            .font_atlas
            .build_outline_trm("F1", Some(b'A' as u32), 'A', trm, crop, 0, None, None)
            .is_some()
    );
    let (hits2, misses2) = session.font_atlas.cache_stats();
    assert_eq!(misses2, misses1);
    assert_eq!(hits2, hits1 + 1);
}

#[test]
fn nonzero_generation_and_inline_fonts_do_not_collide() {
    let s0 = stream_obj(
        "",
        b"BT /F1 12 Tf 72 720 Td (One) Tj /F2 12 Tf 0 -20 Td (Two) Tj /F3 12 Tf 0 -20 Td (Three) Tj ET\n",
    );
    let s1 = stream_obj(
        "",
        b"BT /F1 12 Tf 72 720 Td (One) Tj /F2 12 Tf 0 -20 Td (Two) Tj /F3 12 Tf 0 -20 Td (Three) Tj ET\n",
    );
    let pdf = build_pdf_with_generations(vec![
        (1, 0, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, 0, b"<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>".to_vec()),
        (
            3,
            0,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 10 0 R /F2 11 2 R /F3 << /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >> >> >> /Contents 5 0 R >>".to_vec(),
        ),
        (
            4,
            0,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 10 0 R /F2 11 2 R /F3 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >> >> >> /Contents 6 0 R >>".to_vec(),
        ),
        (5, 0, s0),
        (6, 0, s1),
        (
            10,
            0,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
        ),
        (
            11,
            2,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>".to_vec(),
        ),
    ], PdfBuildOptions::default());

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open PDF");
    let _ = session.ensure_page_scene(0).expect("parse page 0");
    let _ = session.ensure_page_scene(1).expect("parse page 1");

    // Nonzero generation number is encoded as __fx{obj}g{gen}__{res_name} and deduplicated by (obj, gen).
    let gen_p0 = session.font_atlas.get_arc("F2").expect("page 0 F2");
    let gen_p1 = session
        .font_atlas
        .get_arc("__fx11g2__F2")
        .expect("page 1 __fx11g2__F2");
    assert!(Arc::ptr_eq(&gen_p0, &gen_p1));
    assert_eq!(
        crate::text::font::strip_form_font_prefix("__fx11g2__F2"),
        "F2"
    );
    let mut probe_atlas = session.font_atlas.fork_for_edit();
    assert!(!probe_atlas.alias_by_object("__probe_gen0__".to_string(), (11, 0)));
    assert!(probe_atlas.alias_by_object("__probe_gen2__".to_string(), (11, 2)));

    // Inline font dicts keep per-page keys and do not collide across pages.
    let inline_p0 = session.font_atlas.get_arc("F3").expect("page 0 inline F3");
    let inline_p1 = session
        .font_atlas
        .get_arc("__fxp1__F3")
        .expect("page 1 inline F3");
    assert!(!Arc::ptr_eq(&inline_p0, &inline_p1));
    assert_eq!(inline_p0.base_font, "Times-Roman");
    assert_eq!(inline_p1.base_font, "Helvetica-Bold");
}

#[test]
fn origin_relative_outline_reuses_id_across_translations_crop_and_rotations() {
    let mut atlas = crate::text::font::FontAtlas::new(None);
    let crop_a = [0.0, 0.0, 612.0, 792.0];
    let crop_b = [36.0, 48.0, 612.0, 792.0];
    for rot in [0, 90, 180, 270] {
        let trm_a = crate::scene::PdfMatrix {
            a: 12.0,
            b: 0.0,
            c: 0.0,
            d: 12.0,
            e: 72.0,
            f: 700.0,
        };
        let trm_b = crate::scene::PdfMatrix {
            e: 185.5,
            f: 520.25,
            ..trm_a
        };
        let o_a = atlas
            .build_outline_trm("Helvetica", None, 'R', trm_a, crop_a, rot, None, None)
            .expect("outline A");
        let o_b = atlas
            .build_outline_trm("Helvetica", None, 'R', trm_b, crop_b, rot, None, None)
            .expect("outline B");
        assert_eq!(
            o_a.outline_id, o_b.outline_id,
            "rot={rot}: origin-relative outline must reuse outline_id across translation and crop_box"
        );
        assert_eq!(
            o_a.ops, o_b.ops,
            "rot={rot}: origin-relative ops must be identical"
        );
        // Verify ops are near origin (0, 0), not offset by crop_box or (trm.e, trm.f)
        for op in &o_a.ops {
            match *op {
                crate::scene::OutlineOp::MoveTo(x, y) | crate::scene::OutlineOp::LineTo(x, y) => {
                    assert!(
                        x.abs() < 30.0 && y.abs() < 30.0,
                        "rot={rot}: expected origin-relative op near (0,0), got ({x}, {y})"
                    );
                }
                _ => {}
            }
        }
    }
}

type EmbeddedTtfFontSpec<'a> = (&'a str, &'a str, bool, bool, bool, &'a [u8]);

/// Builds a valid PDF containing embedded TrueType (`/FontFile2`) Simple fonts with custom
/// non-Standard-14 `/BaseFont` names across one or more pages.
fn build_embedded_ttf_multi_page_pdf(pages: &[(&[EmbeddedTtfFontSpec<'_>], &str)]) -> Vec<u8> {
    // Each page tuple: (fonts: &[(res_name, base_font, is_serif, is_bold, is_italic, ttf_bytes)], content_stream)
    let mut next_obj = 3u32; // 1 = Catalog, 2 = Pages

    let mut page_obj_nums = Vec::new();
    let mut body_chunks: Vec<(u32, Vec<u8>)> = Vec::new();

    for (fonts, stream) in pages {
        let mut font_dict_entries = String::new();
        for &(res_name, base_font, is_serif, is_bold, is_italic, ttf_bytes) in *fonts {
            let font_obj = next_obj;
            let desc_obj = next_obj + 1;
            let file_obj = next_obj + 2;
            next_obj += 3;

            let mut flags = 32i32; // Nonsymbolic
            if is_serif {
                flags |= 1 << 1;
            }
            if is_italic {
                flags |= 1 << 6;
            }
            if is_bold {
                flags |= 1 << 18;
            }
            let weight = if is_bold { 700 } else { 400 };
            let italic_angle = if is_italic { -12 } else { 0 };

            body_chunks.push((
                file_obj,
                stream_obj(&format!("/Length1 {}", ttf_bytes.len()), ttf_bytes),
            ));

            let desc_body = format!(
                "<< /Type /FontDescriptor /FontName /{base_font} /Flags {flags} /FontWeight {weight} /ItalicAngle {italic_angle} /FontBBox [0 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 /FontFile2 {file_obj} 0 R >>"
            );
            body_chunks.push((desc_obj, desc_body.into_bytes()));

            let font_body = format!(
                "<< /Type /Font /Subtype /TrueType /BaseFont /{base_font} /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 122 /Widths [{}] /FontDescriptor {desc_obj} 0 R >>",
                vec!["556"; 91].join(" ")
            );
            body_chunks.push((font_obj, font_body.into_bytes()));
            font_dict_entries.push_str(&format!(" /{res_name} {font_obj} 0 R"));
        }

        let content_obj = next_obj;
        let page_obj = next_obj + 1;
        next_obj += 2;
        page_obj_nums.push(page_obj);

        body_chunks.push((content_obj, stream_obj("", stream.as_bytes())));

        let page_body = format!(
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font <<{font_dict_entries} >> >> /Contents {content_obj} 0 R >>"
        );
        body_chunks.push((page_obj, page_body.into_bytes()));
    }

    let kids = page_obj_nums
        .iter()
        .map(|n| format!("{n} 0 R"))
        .collect::<Vec<_>>()
        .join(" ");
    let pages_body = format!(
        "<< /Type /Pages /Kids [{kids}] /Count {} >>",
        page_obj_nums.len()
    );

    let mut objects: Vec<(u32, Vec<u8>)> = Vec::with_capacity(body_chunks.len() + 2);
    objects.push((1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()));
    objects.push((2, pages_body.into_bytes()));
    objects.extend(body_chunks);
    build_pdf(objects)
}

#[test]
fn normalize_font_family_strips_subset_and_style_suffixes() {
    use crate::text::font::normalize_font_family;

    assert_eq!(normalize_font_family("ABCDEF+Calibri"), "calibri");
    assert_eq!(normalize_font_family("BCDEEF+Calibri-Bold"), "calibri");
    assert_eq!(normalize_font_family("CDEFGH+Calibri-Italic"), "calibri");
    assert_eq!(
        normalize_font_family("DEFGHI+Calibri-BoldItalic"),
        "calibri"
    );
    assert_eq!(normalize_font_family("EFGHIJ+Calibri-Regular"), "calibri");
    assert_eq!(normalize_font_family("GHIJKL+Cambria-Bold"), "cambria");
    assert_eq!(normalize_font_family("HIJKLM+Roboto-Regular"), "roboto");
    assert_eq!(normalize_font_family("IJKLMN+Roboto-Oblique"), "roboto");
    assert_eq!(
        normalize_font_family("TimesNewRomanPSMT"),
        normalize_font_family("TimesNewRomanPS-BoldMT")
    );
    assert_eq!(
        normalize_font_family("ArialMT"),
        normalize_font_family("Arial-BoldItalicMT")
    );
    assert_eq!(normalize_font_family("Bold"), "bold");
}

#[test]
fn inline_style_switches_to_page_sibling_and_never_leaks_other_page_fonts() {
    let sans_reg = crate::text::std14::bundled_outline_ttf(None, false, false, false, false);
    let sans_bold = crate::text::std14::bundled_outline_ttf(None, false, false, true, false);
    let sans_ital = crate::text::std14::bundled_outline_ttf(None, false, false, false, true);

    // Page 0 embeds Calibri (F1) and Calibri-Bold (F2).
    // Page 1 embeds Calibri-Italic (F3) ONLY.
    let pdf = build_embedded_ttf_multi_page_pdf(&[
        (
            &[
                ("F1", "ABCDEF+Calibri", false, false, false, sans_reg),
                ("F2", "BCDEEF+Calibri-Bold", false, true, false, sans_bold),
            ],
            "BT /F1 14 Tf 72 700 Td (Hello Calibri) Tj ET",
        ),
        (
            &[("F3", "CDEFGH+Calibri-Italic", false, false, true, sans_ital)],
            "BT /F3 14 Tf 72 700 Td (Other Page Italic) Tj ET",
        ),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    // Load page 1 first so its Calibri-Italic font is registered in the shared FontAtlas.
    let _p1_nodes = session.list_text_nodes(1).expect("list page 1");
    let p0_nodes = session.list_text_nodes(0).expect("list page 0");
    let node_id = p0_nodes[0].id.clone();
    let len = p0_nodes[0].text.chars().count();
    assert!(!p0_nodes[0].is_bold);
    assert!(!p0_nodes[0].is_italic);

    // 1. Toggle bold ON on page 0 -> must select page 0's sibling F2 (Calibri-Bold), NOT MattarStd_HelvB.
    session
        .apply_inline_style(
            0,
            &node_id,
            0,
            len,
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
            1000,
        )
        .expect("toggle bold on");
    let scene_bold = session.ensure_page_scene(0).expect("scene bold");
    let tf_bold = scene_bold.find_text_node(&node_id).expect("tf bold");
    assert_eq!(
        tf_bold.runs[0].font_key.as_ref(),
        "F2",
        "toggling bold on Calibri with Calibri-Bold sibling on page must switch to F2"
    );

    let saved_bold = session
        .compile_save(SaveMode::Incremental)
        .expect("save bold");
    let mut reopened_bold = PdfSession::open(Arc::new(saved_bold), None).expect("reopen bold");
    let rb_nodes = reopened_bold
        .list_text_nodes(0)
        .expect("list reopened bold");
    assert!(
        rb_nodes[0].is_bold,
        "bold must persist after incremental save and reopen"
    );
    assert_eq!(rb_nodes[0].font_family, "Calibri-Bold");

    // 2. Toggle bold back OFF on reopened PDF -> must switch back to page 0's sibling F1 (Calibri).
    let rb_id = rb_nodes[0].id.clone();
    reopened_bold
        .apply_inline_style(
            0,
            &rb_id,
            0,
            len,
            Some(false),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            2000,
        )
        .expect("toggle bold off");
    let scene_unbold = reopened_bold.ensure_page_scene(0).expect("scene unbold");
    let tf_unbold = scene_unbold.find_text_node(&rb_id).expect("tf unbold");
    assert_eq!(
        tf_unbold.runs[0].font_key.as_ref(),
        "F1",
        "toggling bold off on Calibri-Bold with Calibri sibling on page must switch back to F1"
    );

    // 3. Toggle italic ON on page 0 -> page 0 has NO Calibri-Italic (only page 1 does!).
    // Must NOT pick page 1's F3; must switch to MattarStd_HelvI and persist on save + reopen.
    reopened_bold
        .apply_inline_style(
            0,
            &rb_id,
            0,
            len,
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
            3000,
        )
        .expect("toggle italic on");
    let scene_ital = reopened_bold.ensure_page_scene(0).expect("scene italic");
    let tf_ital = scene_ital.find_text_node(&rb_id).expect("tf italic");
    assert!(
        tf_ital.runs[0].font_key.starts_with("MattarStd_HelvI"),
        "page 0 must not leak page 1's Calibri-Italic; expected MattarStd_HelvI, got {}",
        tf_ital.runs[0].font_key
    );

    let saved_ital = reopened_bold
        .compile_save(SaveMode::Incremental)
        .expect("save italic");
    let mut reopened_ital = PdfSession::open(Arc::new(saved_ital), None).expect("reopen italic");
    let ri_nodes = reopened_ital
        .list_text_nodes(0)
        .expect("list reopened italic");
    assert!(!ri_nodes[0].is_bold);
    assert!(
        ri_nodes[0].is_italic,
        "italic must persist after incremental save and reopen"
    );
}

#[test]
fn single_face_embedded_bold_serif_unbold_and_italic_fallback_round_trip() {
    let serif_bold = crate::text::std14::bundled_outline_ttf(None, true, false, true, false);
    // Page embeds ONLY Cambria-Bold (serif, bold, non-Standard-14).
    let pdf = build_embedded_ttf_multi_page_pdf(&[(
        &[("F1", "GHIJKL+Cambria-Bold", true, true, false, serif_bold)],
        "BT /F1 14 Tf 72 700 Td (Cambria Heading) Tj ET",
    )]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let node_id = nodes[0].id.clone();
    let len = nodes[0].text.chars().count();
    assert!(nodes[0].is_bold);
    assert!(!nodes[0].is_italic);

    // Turning bold OFF switches to regular serif bundled subset (MattarStd_Times) and persists.
    session
        .apply_inline_style(
            0,
            &node_id,
            0,
            len,
            Some(false),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            1000,
        )
        .expect("unbold");
    let scene_reg = session.ensure_page_scene(0).expect("scene reg");
    let tf_reg = scene_reg.find_text_node(&node_id).expect("tf reg");
    assert!(
        tf_reg.runs[0].font_key.starts_with("MattarStd_Times"),
        "un-bolding Cambria-Bold must switch to MattarStd_Times, got {}",
        tf_reg.runs[0].font_key
    );
    assert!(
        !tf_reg.runs[0].font_key.starts_with("MattarStd_TimesB"),
        "un-bolding Cambria-Bold must not keep bold suffix: {}",
        tf_reg.runs[0].font_key
    );

    let saved_reg = session
        .compile_save(SaveMode::Incremental)
        .expect("save reg");
    let mut reopened_reg = PdfSession::open(Arc::new(saved_reg), None).expect("reopen reg");
    let reg_nodes = reopened_reg.list_text_nodes(0).expect("list reg");
    assert!(
        !reg_nodes[0].is_bold,
        "un-bolded Cambria-Bold must reopen as regular weight"
    );
    assert!(!reg_nodes[0].is_italic);

    // Turning italic ON on the reopened regular serif switches to MattarStd_TimesI and persists.
    let reg_id = reg_nodes[0].id.clone();
    reopened_reg
        .apply_inline_style(
            0,
            &reg_id,
            0,
            len,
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
            2000,
        )
        .expect("italic on");
    let saved_ital = reopened_reg
        .compile_save(SaveMode::Incremental)
        .expect("save ital");
    let mut reopened_ital = PdfSession::open(Arc::new(saved_ital), None).expect("reopen ital");
    let ital_nodes = reopened_ital.list_text_nodes(0).expect("list ital");
    assert!(!ital_nodes[0].is_bold);
    assert!(
        ital_nodes[0].is_italic,
        "italic toggle must persist after save and reopen"
    );

    // Turning italic back OFF persists as regular weight again.
    let ital_id = ital_nodes[0].id.clone();
    reopened_ital
        .apply_inline_style(
            0,
            &ital_id,
            0,
            len,
            None,
            Some(false),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            3000,
        )
        .expect("italic off");
    let saved_plain = reopened_ital
        .compile_save(SaveMode::Incremental)
        .expect("save plain");
    let mut reopened_plain = PdfSession::open(Arc::new(saved_plain), None).expect("reopen plain");
    let plain_nodes = reopened_plain.list_text_nodes(0).expect("list plain");
    assert!(!plain_nodes[0].is_bold);
    assert!(
        !plain_nodes[0].is_italic,
        "turning italic off must persist after save and reopen"
    );
}

#[test]
fn fallback_glyph_shaping_respects_unbold_and_unitalic_run_flags() {
    let serif_bold = crate::text::std14::bundled_outline_ttf(None, true, false, true, false);
    let pdf = build_embedded_ttf_multi_page_pdf(&[(
        &[("F1", "GHIJKL+Cambria-Bold", true, true, false, serif_bold)],
        "BT /F1 14 Tf 72 700 Td (Bold) Tj ET",
    )]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let node_id = nodes[0].id.clone();

    // Verify FontAtlas::bundled_fallback_for respects explicit false flags on a bold handle.
    assert_eq!(
        session.font_atlas.bundled_fallback_for("F1", false, false),
        crate::text::std14::BundledFont::Std14(crate::text::std14::Std14Font::TimesRoman),
        "bundled_fallback_for(false, false) on Cambria-Bold must return TimesRoman, not TimesBold"
    );
    assert_eq!(
        session.font_atlas.bundled_fallback_for("F1", false, true),
        crate::text::std14::BundledFont::Std14(crate::text::std14::Std14Font::TimesItalic),
        "bundled_fallback_for(false, true) on Cambria-Bold must return TimesItalic, not TimesBoldItalic"
    );

    // Simulate a run still pointing at embedded bold handle F1 whose run style has is_bold = false,
    // and insert a character ('Ω', U+03A9) missing from WinAnsi encoding so shaper takes the fallback path.
    let scene = session.ensure_page_scene(0).expect("scene");
    let mut tf = scene.find_text_node(&node_id).expect("tf").clone();
    tf.text = "BoldΩ".to_string();
    tf.runs[0].end_char = tf.text.chars().count();
    tf.runs[0].is_bold = false;
    tf.runs[0].is_italic = false;
    let layout =
        crate::text::shaper::PdfTextShaper::shape_frame(&tf, &mut session.font_atlas, 0, None);
    let omega_glyph = layout
        .glyphs
        .iter()
        .find(|g| g.char_utf16 == 'Ω' as u16)
        .expect("shaped fallback glyph for Ω");
    assert_eq!(
        omega_glyph.font_key.as_ref(),
        "MattarStd_Times",
        "fallback glyph in un-bolded Cambria-Bold run must select MattarStd_Times, not MattarStd_TimesB"
    );
}

#[test]
fn embedded_sfnt_extract_outline_uses_bundled_override_when_style_differs() {
    let serif_bold = crate::text::std14::bundled_outline_ttf(None, true, false, true, false);
    let pdf = build_embedded_ttf_multi_page_pdf(&[(
        &[("F1", "GHIJKL+Cambria-Bold", true, true, false, serif_bold)],
        "BT /F1 14 Tf 72 700 Td (A) Tj ET",
    )]);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let _ = session.list_text_nodes(0).expect("list");
    let handle = session.font_atlas.get("F1").expect("F1 handle");
    assert!(handle.embedded_is_sfnt);
    assert!(handle.is_bold);
    assert!(!handle.is_italic);

    let trm = crate::scene::PdfMatrix {
        a: 14.0,
        b: 0.0,
        c: 0.0,
        d: 14.0,
        e: 0.0,
        f: 0.0,
    };
    let crop = [0.0, 0.0, 612.0, 792.0];
    let native_ops = handle
        .extract_outline_ops_trm(Some(b'A' as u32), 'A', trm, crop, 0, None, None)
        .expect("native outline");
    let matching_ops = handle
        .extract_outline_ops_trm(
            Some(b'A' as u32),
            'A',
            trm,
            crop,
            0,
            Some(true),
            Some(false),
        )
        .expect("matching style outline");
    let unbold_ops = handle
        .extract_outline_ops_trm(
            Some(b'A' as u32),
            'A',
            trm,
            crop,
            0,
            Some(false),
            Some(false),
        )
        .expect("unbold override outline");
    let italic_ops = handle
        .extract_outline_ops_trm(Some(b'A' as u32), 'A', trm, crop, 0, Some(true), Some(true))
        .expect("italic override outline");

    assert_eq!(
        native_ops, matching_ops,
        "matching override flags must preserve original embedded SFNT outline unchanged"
    );
    assert_ne!(
        native_ops, unbold_ops,
        "un-bolding an embedded SFNT bold font must render regular bundled override outline"
    );
    assert_ne!(
        native_ops, italic_ops,
        "italicizing an embedded SFNT font must render italic bundled override outline"
    );
}

#[test]
fn compile_save_populates_and_reuses_page_content_cache_deterministically() {
    let source = Arc::new(build_single_page_pdf(
        b"BT /F1 12 Tf 72 720 Td (Hello Cache) Tj ET",
        &[],
        "",
    ));
    let mut session = PdfSession::open(source, None).expect("open session");
    let nodes = session.list_text_nodes(0).expect("list text nodes");
    let node_id = nodes[0].id.clone();

    session.promote_node(0, &node_id).expect("promote");
    session
        .replace_text(0, &node_id, "Hello Cached Save".to_string(), 17, None, 1000)
        .expect("replace text");

    // ensure_page_scene (triggered by promote_node) must eagerly populate page_content_cache.
    let cached_ptr_initial = Arc::as_ptr(
        session
            .page_content_cache
            .peek(0)
            .expect("ensure_page_scene must populate page_content_cache for page 0"),
    );

    let saved_first = session
        .compile_save(SaveMode::Incremental)
        .expect("first incremental save");

    // First compile_save must reuse the exact Arc<[u8]> populated by ensure_page_scene.
    let cached_ptr_first = Arc::as_ptr(
        session
            .page_content_cache
            .peek(0)
            .expect("page_content_cache entry must remain present after first compile_save"),
    );
    assert_eq!(
        cached_ptr_initial, cached_ptr_first,
        "first compile_save must reuse the page_content_cache Arc populated during ensure_page_scene"
    );

    // Repeated compile_save must reuse the exact same cached Arc<[u8]> and produce identical bytes.
    let saved_second = session
        .compile_save(SaveMode::Incremental)
        .expect("second incremental save");
    let cached_ptr_second = Arc::as_ptr(
        session
            .page_content_cache
            .peek(0)
            .expect("page_content_cache entry must remain present"),
    );
    assert_eq!(
        cached_ptr_first, cached_ptr_second,
        "repeated compile_save must reuse the existing page_content_cache Arc without re-decoding"
    );
    assert_eq!(
        saved_first, saved_second,
        "repeated incremental saves of the same revision must be byte-for-byte deterministic"
    );

    // FullOptimize must also reuse the cache and reopen cleanly.
    let saved_full = session
        .compile_save(SaveMode::FullOptimize)
        .expect("full optimize save");
    let cached_ptr_third = Arc::as_ptr(
        session
            .page_content_cache
            .peek(0)
            .expect("page_content_cache entry must remain present after FullOptimize"),
    );
    assert_eq!(cached_ptr_first, cached_ptr_third);

    // Both Incremental and FullOptimize outputs must reopen cleanly with the edited text.
    for (label, bytes) in [("Incremental", saved_first), ("FullOptimize", saved_full)] {
        let mut reopened = PdfSession::open(Arc::new(bytes), None)
            .unwrap_or_else(|e| panic!("reopen {label} save failed: {e}"));
        let text = reopened
            .extract_page_text(0)
            .unwrap_or_else(|e| panic!("extract_page_text for {label} failed: {e}"));
        assert!(
            text.contains("Hello Cached Save"),
            "{label} save lost edited text: {text:?}"
        );
    }
}

#[test]
fn type3_char_procs_decode_lazily_per_glyph_and_share_cache_across_fork() {
    let glyph_a = b"1200 0 100 -1500 1100 0 d1\n100 0 m 1100 0 l 600 -1500 l h f\n";
    let glyph_b = b"1200 0 100 -1500 1100 0 d1\n100 -1500 1000 1500 re f\n";
    let glyph_u = b"1200 0 100 -1500 1100 0 d1\n200 -1200 600 1200 re f\n";
    let cmap = concat!(
        "/CIDInit /ProcSet findresource begin\n",
        "12 dict begin begincmap\n",
        "1 begincodespacerange <00> <FF> endcodespacerange\n",
        "2 beginbfchar\n",
        "<01> <0041>\n",
        "<02> <0042>\n",
        "endbfchar\n",
        "endcmap end end\n",
    );
    let page_stream = b"BT /F9 20 Tf 1 0 0 1 72 700 Tm <0102> Tj ET\n";

    let s4 = stream_obj("", page_stream);
    let s7 = stream_obj("", glyph_a);
    let s8 = stream_obj("", glyph_b);
    let s9 = stream_obj("", cmap.as_bytes());
    let s10 = stream_obj("", glyph_u);
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F9 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, s4),
        (
            5,
            b"<< /Type /Font /Subtype /Type3 /FontMatrix [0.00048828125 0 0 -0.00048828125 0 0] /FirstChar 1 /LastChar 3 /Widths [1200 1200 1200] /FontDescriptor 6 0 R /Encoding << /Type /Encoding /Differences [1 /gA /gB /gU] >> /CharProcs << /gA 7 0 R /gB 8 0 R /gU 10 0 R >> /ToUnicode 9 0 R >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /FontDescriptor /FontName /AAAAAA+Roboto-Bold /FontWeight 700 /Flags 32 >>".to_vec(),
        ),
        (7, s7),
        (8, s8),
        (9, s9),
        (10, s10),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open Type3 PDF");
    let _scene = session.ensure_page_scene(0).expect("parse page 0");

    let f9 = session.font_atlas().get("F9").expect("F9 loaded");
    assert!(f9.is_type3);
    assert_eq!(
        f9.type3_entry_count(),
        3,
        "all 3 /CharProcs entries must be recorded"
    );
    assert_eq!(
        f9.type3_decoded_glyph_count(),
        0,
        "cold page parsing must not decode any /CharProcs streams for mapped glyphs"
    );

    // 1. Outline request for 'A' decodes and caches only /gA.
    let trm = crate::scene::PdfMatrix {
        a: 20.0,
        b: 0.0,
        c: 0.0,
        d: 20.0,
        e: 72.0,
        f: 700.0,
    };
    let ops_a = f9
        .extract_outline_ops_trm(Some(1), 'A', trm, [0.0, 0.0, 612.0, 792.0], 0, None, None)
        .expect("Type3 /gA outline");
    assert_eq!(ops_a.len(), 4);
    assert_eq!(f9.type3_decoded_glyph_count(), 1);
    assert!(f9.is_type3_glyph_cached("gA"));
    assert!(!f9.is_type3_glyph_cached("gB"));
    assert!(!f9.is_type3_glyph_cached("gU"));

    // 2. Unmapped code probe for code 3 (/gU) decodes only /gU, leaving /gB unparsed.
    let mut units = Vec::new();
    f9.for_each_decoded_stream_unit(&[3], |u| units.push(u.unicode.to_string()));
    assert_eq!(units.len(), 1);
    assert_eq!(
        units[0],
        crate::text::font::UNMAPPED_VISIBLE_PLACEHOLDER.to_string()
    );
    assert_eq!(f9.type3_decoded_glyph_count(), 2);
    assert!(f9.is_type3_glyph_cached("gU"));
    assert!(!f9.is_type3_glyph_cached("gB"));

    // 3. Forking for edit shares the decoded cache with the parent session.
    let forked = session.fork_for_edit();
    let fork_f9 = forked.font_atlas().get("F9").expect("forked F9");
    assert_eq!(fork_f9.type3_decoded_glyph_count(), 2);
    assert!(fork_f9.is_type3_glyph_cached("gA"));
    let ops_b = fork_f9
        .extract_outline_ops_trm(Some(2), 'B', trm, [0.0, 0.0, 612.0, 792.0], 0, None, None)
        .expect("Type3 /gB outline");
    assert!(!ops_b.is_empty());
    assert!(fork_f9.is_type3_glyph_cached("gB"));
    assert!(
        f9.is_type3_glyph_cached("gB"),
        "decoding /gB in forked session must populate the shared cache seen by the parent session"
    );
    assert_eq!(f9.type3_decoded_glyph_count(), 3);
}

#[test]
fn round_trip_repeated_bold_edits_allocate_collision_free_key_without_splitting_glyphs() {
    let pdf = sample_text_pdf(
        b"BT /F1 14 Tf 72 700 Td (Alpha paragraph) Tj ET\nBT /F1 14 Tf 72 640 Td (Zebra quantum) Tj ET\n",
    );

    // Cycle 1: bold the first node and save.
    let mut session1 = PdfSession::open(Arc::new(pdf), None).expect("open initial PDF");
    let nodes1 = session1.list_text_nodes(0).expect("page 0 nodes");
    assert_eq!(nodes1.len(), 2);
    let first_id = nodes1[0].id.clone();
    let first_len = nodes1[0].text.chars().count();
    session1
        .apply_inline_style(
            0,
            &first_id,
            0,
            first_len,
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
            1000,
        )
        .expect("bold first node");
    let saved1 = session1
        .compile_save(SaveMode::Incremental)
        .expect("save cycle 1");

    // Reopen after Cycle 1: verify saved MattarStd_HelvB retains bold, non-symbolic metadata.
    let mut session2 = PdfSession::open(Arc::new(saved1), None).expect("reopen after cycle 1");
    let nodes2 = session2
        .list_text_nodes(0)
        .expect("page 0 nodes after cycle 1");
    assert_eq!(nodes2.len(), 2);
    assert!(
        session2
            .font_atlas
            .contains_resource_name("MattarStd_HelvB"),
        "reopened PDF should contain MattarStd_HelvB from cycle 1"
    );
    let helv_b = session2
        .font_atlas
        .get("MattarStd_HelvB")
        .expect("MattarStd_HelvB handle");
    assert!(
        !helv_b.is_symbolic,
        "saved MattarStd_HelvB must reopen as non-symbolic"
    );
    assert!(helv_b.is_bold, "saved MattarStd_HelvB must reopen as bold");
    assert_eq!(helv_b.font_weight, 700.0);

    // Cycle 2: bold the second node (which contains glyphs both present in and absent from
    // the first node's partial subset, e.g. 'a'/'r' vs 'Z'/'q'/'u').
    let second_node = nodes2
        .iter()
        .find(|n| n.text.contains("Zebra"))
        .expect("second text node");
    let second_id = second_node.id.clone();
    let second_len = second_node.text.chars().count();
    session2
        .apply_inline_style(
            0,
            &second_id,
            0,
            second_len,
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
            2000,
        )
        .expect("bold second node");

    // Verify all glyphs of the newly bolded second node share a single collision-free key
    // (`MattarStd_HelvB.1`), rather than splitting across `MattarStd_HelvB` and `MattarStd_HelvB.1`.
    let layout2 = session2
        .layouts
        .get(&second_id)
        .expect("shaped layout for second node");
    let non_ws_keys: std::collections::BTreeSet<&str> = layout2
        .glyphs
        .iter()
        .filter(|g| !g.encoded_bytes.is_empty())
        .map(|g| g.font_key.as_ref())
        .collect();
    assert_eq!(
        non_ws_keys.len(),
        1,
        "newly bolded second node must not split glyphs across multiple font keys: {non_ws_keys:?}"
    );
    let allocated_key = *non_ws_keys.iter().next().unwrap();
    assert_eq!(
        allocated_key, "MattarStd_HelvB.1",
        "expected collision-free MattarStd_HelvB.1 key"
    );

    // Save Cycle 2 and reopen to verify both bold nodes and metadata survive cleanly.
    let saved2 = session2
        .compile_save(SaveMode::Incremental)
        .expect("save cycle 2");
    let mut session3 = PdfSession::open(Arc::new(saved2), None).expect("reopen after cycle 2");
    let nodes3 = session3
        .list_text_nodes(0)
        .expect("page 0 nodes after cycle 2");
    assert_eq!(nodes3.len(), 2);
    let second_reopened = nodes3
        .iter()
        .find(|n| n.text.contains("Zebra"))
        .expect("second node after cycle 2");
    assert!(second_reopened.is_bold, "second node must reopen as bold");
    let helv_b1 = session3
        .font_atlas
        .get("MattarStd_HelvB.1")
        .expect("MattarStd_HelvB.1 handle");
    assert!(
        !helv_b1.is_symbolic,
        "MattarStd_HelvB.1 must reopen as non-symbolic"
    );
    assert!(helv_b1.is_bold, "MattarStd_HelvB.1 must reopen as bold");
    assert_eq!(helv_b1.font_weight, 700.0);
}

#[test]
fn disjoint_same_color_highlights_produce_separate_rects_and_round_trip() {
    let stream = b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (Alpha middle Gamma) Tj ET\n";
    let pdf = build_single_page_pdf(stream, &[], "");
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    let node_id = nodes[0].id.clone();
    let yellow: u32 = 0xFFFF_EE58;

    // Highlight "Alpha" (0..5) and "Gamma" (13..18) with the same yellow color
    session
        .apply_inline_style(
            0,
            &node_id,
            0,
            5,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(Some(yellow)),
            None,
            None,
            1000,
        )
        .expect("highlight Alpha");
    session
        .apply_inline_style(
            0,
            &node_id,
            13,
            18,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(Some(yellow)),
            None,
            None,
            1001,
        )
        .expect("highlight Gamma");

    let layout = session.get_layout(&node_id).expect("layout");
    assert_eq!(
        layout.highlight_rects.len(),
        2,
        "Disjoint same-color highlights must produce 2 separate rects, got {:?}",
        layout.highlight_rects
    );
    assert_eq!(layout.highlight_rects[0].color_argb, yellow);
    assert_eq!(layout.highlight_rects[1].color_argb, yellow);
    assert!(
        layout.highlight_rects[0].right < layout.highlight_rects[1].left,
        "Disjoint highlight rects must leave an unhighlighted gap: {:?}",
        layout.highlight_rects
    );

    // Save and reopen
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved.clone()), None).expect("reopen");
    assert!(
        reopened.list_vector_nodes(0).expect("vecs").is_empty(),
        "/MattarHighlight must remain excluded from list_vector_nodes"
    );
    let re_nodes = reopened.list_text_nodes(0).expect("reopen list");
    assert_eq!(re_nodes.len(), 1);
    assert_eq!(
        re_nodes[0].highlight_color_argb, None,
        "Sub-range highlight must not set node-level highlight_color_argb"
    );
    let re_id = re_nodes[0].id.clone();
    let re_scene = reopened.ensure_page_scene(0).expect("scene");
    let re_tf = re_scene.find_text_node(&re_id).expect("tf");
    let run_highlights: Vec<(usize, usize, Option<u32>)> = re_tf
        .runs
        .iter()
        .map(|r| (r.start_char, r.end_char, r.highlight_color_argb))
        .collect();
    assert_eq!(
        run_highlights,
        vec![(0, 5, Some(yellow)), (5, 13, None), (13, 18, Some(yellow))],
        "Reopened runs must match exact disjoint highlight ranges"
    );

    // No-op save must remain byte-identical
    let noop = reopened
        .compile_save(SaveMode::Incremental)
        .expect("noop save");
    assert_eq!(
        saved, noop,
        "No-op save of reopened sub-range highlight must be byte-identical"
    );

    // Subsequent edit must not expand highlight across unhighlighted middle text
    reopened
        .replace_text(0, &re_id, "Alpha middle Gamma!".to_string(), 19, None, 2000)
        .expect("edit after reopen");
    let edited_layout = reopened.get_layout(&re_id).expect("edited layout");
    assert_eq!(
        edited_layout.highlight_rects.len(),
        2,
        "Editing after reopen must keep 2 disjoint highlight rects, got {:?}",
        edited_layout.highlight_rects
    );
    assert!(edited_layout.highlight_rects[0].right < edited_layout.highlight_rects[1].left);

    // Clearing highlight must strip all /MattarHighlight blocks
    let len = "Alpha middle Gamma!".chars().count();
    reopened
        .apply_inline_style(
            0,
            &re_id,
            0,
            len,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(None),
            None,
            None,
            2001,
        )
        .expect("clear highlights");
    let cleared = reopened
        .compile_save(SaveMode::Incremental)
        .expect("save cleared");
    let cleared_reader = PdfDocumentReader::parse(&cleared).expect("parse cleared");
    let cleared_stream = cleared_reader
        .read_page_content_bytes(&cleared, cleared_reader.page(&cleared, 0).unwrap())
        .expect("stream");
    assert!(
        !String::from_utf8_lossy(&cleared_stream).contains("/MattarHighlight"),
        "Cleared sub-range highlight must leave zero /MattarHighlight blocks"
    );
}

#[test]
fn multicolor_highlights_emit_distinct_blocks_and_reopen_exact_runs() {
    let stream = b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (Yellow plain Green) Tj ET\n";
    let pdf = build_single_page_pdf(stream, &[], "");
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let node_id = nodes[0].id.clone();
    let yellow: u32 = 0xFFFF_EE58;
    let green: u32 = 0xFF81_C784;

    session
        .apply_inline_style(
            0,
            &node_id,
            0,
            6,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(Some(yellow)),
            None,
            None,
            1000,
        )
        .expect("highlight Yellow");
    session
        .apply_inline_style(
            0,
            &node_id,
            13,
            18,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(Some(green)),
            None,
            None,
            1001,
        )
        .expect("highlight Green");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let saved_reader = PdfDocumentReader::parse(&saved).expect("parse saved");
    let saved_stream = saved_reader
        .read_page_content_bytes(&saved, saved_reader.page(&saved, 0).unwrap())
        .expect("stream");
    let saved_str = String::from_utf8_lossy(&saved_stream);
    assert!(
        saved_str.contains(&format!("/MattarHighlight << /Color {yellow} >> BDC")),
        "Saved stream must emit yellow /MattarHighlight block:\n{saved_str}"
    );
    assert!(
        saved_str.contains(&format!("/MattarHighlight << /Color {green} >> BDC")),
        "Saved stream must emit green /MattarHighlight block:\n{saved_str}"
    );
    assert!(
        saved_str.contains("1.0000 0.9333 0.3451 rg"),
        "Saved stream must emit yellow rg operator:\n{saved_str}"
    );
    assert!(
        saved_str.contains("0.5059 0.7804 0.5176 rg"),
        "Saved stream must emit green rg operator:\n{saved_str}"
    );

    // Reopen and verify exact run colors and spans
    let mut reopened = PdfSession::open(Arc::new(saved.clone()), None).expect("reopen");
    assert!(reopened.list_vector_nodes(0).expect("vecs").is_empty());
    let re_nodes = reopened.list_text_nodes(0).expect("reopen list");
    assert_eq!(re_nodes[0].highlight_color_argb, None);
    let re_id = re_nodes[0].id.clone();
    let re_scene = reopened.ensure_page_scene(0).expect("scene");
    let re_tf = re_scene.find_text_node(&re_id).expect("tf");
    assert_eq!(re_tf.highlight_spans.len(), 2);
    let run_highlights: Vec<(usize, usize, Option<u32>)> = re_tf
        .runs
        .iter()
        .map(|r| (r.start_char, r.end_char, r.highlight_color_argb))
        .collect();
    assert_eq!(
        run_highlights,
        vec![(0, 6, Some(yellow)), (6, 13, None), (13, 18, Some(green))],
        "Reopened multi-color runs must keep exact colors and ranges"
    );

    let noop = reopened.compile_save(SaveMode::Incremental).expect("noop");
    assert_eq!(
        saved, noop,
        "No-op save of reopened multi-color highlight must be byte-identical"
    );

    // Edit text after reopen, save, and reopen again -> both colors must persist
    reopened
        .replace_text(0, &re_id, "Yellow plain Green!".to_string(), 19, None, 2000)
        .expect("edit");
    let resaved = reopened
        .compile_save(SaveMode::Incremental)
        .expect("resave");
    let mut reopened2 = PdfSession::open(Arc::new(resaved), None).expect("reopen2");
    let re2_id = reopened2.list_text_nodes(0).expect("list2")[0].id.clone();
    let re2_scene = reopened2.ensure_page_scene(0).expect("scene2");
    let re2_tf = re2_scene.find_text_node(&re2_id).expect("tf2");
    let re2_highlights: Vec<(usize, usize, Option<u32>)> = re2_tf
        .runs
        .iter()
        .map(|r| (r.start_char, r.end_char, r.highlight_color_argb))
        .collect();
    assert_eq!(re2_highlights[0], (0, 6, Some(yellow)));
    assert_eq!(re2_highlights[1], (6, 13, None));
    assert_eq!(re2_highlights[2].2, Some(green));

    // Delete the node -> zero orphaned /MattarHighlight blocks
    reopened2.delete_node(0, &re2_id, 3000).expect("delete");
    let deleted = reopened2
        .compile_save(SaveMode::Incremental)
        .expect("save deleted");
    let del_reader = PdfDocumentReader::parse(&deleted).expect("parse deleted");
    let del_stream = del_reader
        .read_page_content_bytes(&deleted, del_reader.page(&deleted, 0).unwrap())
        .expect("del stream");
    assert!(
        !String::from_utf8_lossy(&del_stream).contains("/MattarHighlight"),
        "Deleting multi-color highlighted node must strip all /MattarHighlight blocks"
    );
}

#[test]
fn subrange_highlight_on_untouched_sibling_survives_page_resplice() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Alpha Beta) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 640 Tm (Second Line) Tj ET\n",
    );
    let pdf = build_custom_stream_pdf(stream);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 2);
    let id0 = nodes[0].id.clone();
    let yellow: u32 = 0xFFFF_EE58;

    // Highlight only "Alpha" (0..5) on line 0, then save and reopen
    session
        .apply_inline_style(
            0,
            &id0,
            0,
            5,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(Some(yellow)),
            None,
            None,
            1000,
        )
        .expect("highlight Alpha");
    let saved = session.compile_save(SaveMode::Incremental).expect("save");

    // Reopen, edit ONLY line 1 (leaving line 0 untouched), and save
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let re_nodes = reopened.list_text_nodes(0).expect("reopen list");
    assert_eq!(re_nodes.len(), 2);
    let re_id1 = re_nodes[1].id.clone();
    reopened
        .replace_text(0, &re_id1, "Second Line Edited".to_string(), 18, None, 2000)
        .expect("edit line 1");
    let resaved = reopened
        .compile_save(SaveMode::Incremental)
        .expect("resave after sibling edit");

    let mut reopened2 = PdfSession::open(Arc::new(resaved), None).expect("reopen2");
    let re2_nodes = reopened2.list_text_nodes(0).expect("list2");
    let line0_id = re2_nodes
        .iter()
        .find(|n| n.text == "Alpha Beta")
        .expect("find line 0")
        .id
        .clone();
    let scene2 = reopened2.ensure_page_scene(0).expect("scene2");
    let tf0 = scene2.find_text_node(&line0_id).expect("tf0");
    let run_highlights: Vec<(usize, usize, Option<u32>)> = tf0
        .runs
        .iter()
        .map(|r| (r.start_char, r.end_char, r.highlight_color_argb))
        .collect();
    assert_eq!(
        run_highlights,
        vec![(0, 5, Some(yellow)), (5, 10, None)],
        "Untouched sibling sub-range highlight must survive page re-splice"
    );
}

fn build_image_xobject_pdf(stream: &str, rotate: Option<i32>) -> Vec<u8> {
    let rot_entry = rotate.map(|r| format!(" /Rotate {r}")).unwrap_or_default();
    let page = format!(
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792]{rot_entry} /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>"
    );
    let content = stream_obj("", stream.as_bytes());
    let img = stream_obj(
        "/Type /XObject /Subtype /Image /Width 1 /Height 1 /ColorSpace /DeviceRGB /BitsPerComponent 8",
        b"\xff\x00\x00",
    );
    build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (3, page.into_bytes()),
        (4, content),
        (5, img),
    ])
}

fn build_form_image_xobject_pdf(
    page_stream: &str,
    form_matrix: &str,
    form_stream: &str,
    rotate: Option<i32>,
) -> Vec<u8> {
    let rot_entry = rotate.map(|r| format!(" /Rotate {r}")).unwrap_or_default();
    let page = format!(
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792]{rot_entry} /Resources << /XObject << /Fm1 5 0 R >> >> /Contents 4 0 R >>"
    );
    let content = stream_obj("", page_stream.as_bytes());
    let form = stream_obj(
        &format!(
            "/Type /XObject /Subtype /Form /BBox [0 0 400 400] /Matrix [{form_matrix}] /Resources << /XObject << /Im1 6 0 R >> >>"
        ),
        form_stream.as_bytes(),
    );
    let img = stream_obj(
        "/Type /XObject /Subtype /Image /Width 1 /Height 1 /ColorSpace /DeviceRGB /BitsPerComponent 8",
        b"\xff\x00\x00",
    );
    build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (3, page.into_bytes()),
        (4, content),
        (5, form),
        (6, img),
    ])
}

fn collect_image_nodes<'a>(
    group: &'a crate::scene::GroupNode,
    out: &mut Vec<&'a crate::scene::ImageNode>,
) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::Image(img) => out.push(img),
            SceneNode::Group(sub) => collect_image_nodes(sub, out),
            _ => {}
        }
    }
}

fn assert_rect_approx(actual: crate::scene::PdfRect, expected: crate::scene::PdfRect, label: &str) {
    let tol = 0.25;
    assert!(
        (actual.left - expected.left).abs() <= tol
            && (actual.top - expected.top).abs() <= tol
            && (actual.right - expected.right).abs() <= tol
            && (actual.bottom - expected.bottom).abs() <= tol,
        "{label}: expected {expected:?}, got {actual:?}"
    );
}

#[test]
fn image_transform_single_and_repeated_non_identity_ctm_round_trips() {
    // 200x150 image placed at PDF (50, 500).
    let pdf = build_image_xobject_pdf("q\n200 0 0 150 50 500 cm\n/Im1 Do\nQ", None);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let scene0 = session.ensure_page_scene(0).expect("scene0");
    let mut imgs0 = Vec::new();
    collect_image_nodes(&scene0.root, &mut imgs0);
    assert_eq!(imgs0.len(), 1);
    let img0 = imgs0[0];
    let img_id = img0.id.clone();
    let orig_bounds = img0.bounds_pt;
    assert_eq!(img0.original_bounds_pt, orig_bounds);
    assert_eq!(img0.transform, crate::scene::PdfMatrix::default());
    assert!((img0.ctm_before.a - 200.0).abs() < 1e-3);
    assert!((img0.ctm_before.d - 150.0).abs() < 1e-3);

    // Single move by dx=10, dy=20
    session
        .transform_node(0, &img_id, 10.0, 20.0, 1.0, 1.0, 1000)
        .expect("single move");
    let expected_after_move = crate::scene::PdfRect {
        left: orig_bounds.left + 10.0,
        top: orig_bounds.top + 20.0,
        right: orig_bounds.right + 10.0,
        bottom: orig_bounds.bottom + 20.0,
    };

    let saved1 = session
        .compile_save(SaveMode::Incremental)
        .expect("save after single move");
    let mut reopened1 = PdfSession::open(Arc::new(saved1), None).expect("reopen1");
    let scene1 = reopened1.ensure_page_scene(0).expect("scene1");
    let mut imgs1 = Vec::new();
    collect_image_nodes(&scene1.root, &mut imgs1);
    assert_eq!(imgs1.len(), 1);
    assert_rect_approx(
        imgs1[0].bounds_pt,
        expected_after_move,
        "single move bounds",
    );
    assert!((imgs1[0].ctm_before.a - 200.0).abs() < 1e-2);
    assert!((imgs1[0].ctm_before.d - 150.0).abs() < 1e-2);
    assert!((imgs1[0].ctm_before.e - 60.0).abs() < 1e-2);
    assert!((imgs1[0].ctm_before.f - 480.0).abs() < 1e-2);

    // Repeated move + resize in the same session before saving
    session
        .transform_node(0, &img_id, -15.0, 30.0, 1.5, 0.5, 2000)
        .expect("second transform");
    session
        .transform_node(0, &img_id, 5.0, -10.0, 0.8, 1.2, 3000)
        .expect("third transform");
    let expected_repeated = crate::scene::PdfRect {
        left: orig_bounds.left + 10.0 - 15.0 + 5.0,
        top: orig_bounds.top + 20.0 + 30.0 - 10.0,
        right: orig_bounds.left + 10.0 - 15.0 + 5.0 + orig_bounds.width() * 1.5 * 0.8,
        bottom: orig_bounds.top + 20.0 + 30.0 - 10.0 + orig_bounds.height() * 0.5 * 1.2,
    };
    let saved2 = session
        .compile_save(SaveMode::Incremental)
        .expect("save after repeated transforms");
    let mut reopened2 = PdfSession::open(Arc::new(saved2), None).expect("reopen2");
    let scene2 = reopened2.ensure_page_scene(0).expect("scene2");
    let mut imgs2 = Vec::new();
    collect_image_nodes(&scene2.root, &mut imgs2);
    assert_eq!(imgs2.len(), 1);
    assert_rect_approx(
        imgs2[0].bounds_pt,
        expected_repeated,
        "repeated move+resize bounds",
    );
}

#[test]
fn image_transform_rotated_pages_round_trips() {
    for rotate in [90, 180, 270] {
        let pdf = build_image_xobject_pdf("q\n120 0 0 80 100 300 cm\n/Im1 Do\nQ", Some(rotate));
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open rotated");
        let scene0 = session.ensure_page_scene(0).expect("scene0");
        let mut imgs0 = Vec::new();
        collect_image_nodes(&scene0.root, &mut imgs0);
        assert_eq!(imgs0.len(), 1);
        let img_id = imgs0[0].id.clone();
        let orig = imgs0[0].bounds_pt;

        session
            .transform_node(0, &img_id, 24.0, -18.0, 1.25, 0.75, 1000)
            .expect("transform rotated image");
        let expected = crate::scene::PdfRect {
            left: orig.left + 24.0,
            top: orig.top - 18.0,
            right: orig.left + 24.0 + orig.width() * 1.25,
            bottom: orig.top - 18.0 + orig.height() * 0.75,
        };

        let saved = session
            .compile_save(SaveMode::Incremental)
            .expect("save rotated");
        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen rotated");
        let scene1 = reopened.ensure_page_scene(0).expect("scene1");
        let mut imgs1 = Vec::new();
        collect_image_nodes(&scene1.root, &mut imgs1);
        assert_eq!(imgs1.len(), 1);
        assert_rect_approx(
            imgs1[0].bounds_pt,
            expected,
            &format!("rotated page /Rotate {rotate}"),
        );
    }
}

#[test]
fn image_transform_inside_form_xobject_round_trips() {
    // Outer CTM translates by (40, 200), Form /Matrix scales by 2x and shifts (10, 15),
    // inner CTM scales image to 60x40 at (5, 10).
    let pdf = build_form_image_xobject_pdf(
        "q\n1 0 0 1 40 200 cm\n/Fm1 Do\nQ",
        "2 0 0 2 10 15",
        "q\n60 0 0 40 5 10 cm\n/Im1 Do\nQ",
        None,
    );
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open form pdf");
    let scene0 = session.ensure_page_scene(0).expect("scene0");
    let mut imgs0 = Vec::new();
    collect_image_nodes(&scene0.root, &mut imgs0);
    assert_eq!(imgs0.len(), 1);
    let img_id = imgs0[0].id.clone();
    let orig = imgs0[0].bounds_pt;

    session
        .transform_node(0, &img_id, 30.0, 25.0, 1.5, 0.5, 1000)
        .expect("move+resize form image");
    session
        .transform_node(0, &img_id, -10.0, 15.0, 0.8, 1.5, 2000)
        .expect("second move+resize form image");
    let expected = crate::scene::PdfRect {
        left: orig.left + 20.0,
        top: orig.top + 40.0,
        right: orig.left + 20.0 + orig.width() * 1.5 * 0.8,
        bottom: orig.top + 40.0 + orig.height() * 0.5 * 1.5,
    };

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save form image");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen form image");
    let scene1 = reopened.ensure_page_scene(0).expect("scene1");
    let mut imgs1 = Vec::new();
    collect_image_nodes(&scene1.root, &mut imgs1);
    assert_eq!(imgs1.len(), 1);
    assert_rect_approx(imgs1[0].bounds_pt, expected, "form XObject image bounds");
}

#[test]
fn image_transform_singular_ctm_emits_original_op_without_nested_cm() {
    let pdf = build_image_xobject_pdf("q\n0 0 0 0 50 500 cm\n/Im1 Do\nQ", None);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open singular");
    let scene0 = session.ensure_page_scene(0).expect("scene0");
    let mut imgs0 = Vec::new();
    collect_image_nodes(&scene0.root, &mut imgs0);
    assert_eq!(imgs0.len(), 1);
    let img_id = imgs0[0].id.clone();

    session
        .transform_node(0, &img_id, 15.0, 20.0, 1.5, 1.5, 1000)
        .expect("transform singular image");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save singular");
    // Reopening succeeds and the saved stream contains only the original `cm` (no nested cm).
    let reopened = PdfSession::open(Arc::new(saved), None).expect("reopen singular");
    let raw_content = reopened
        .reader
        .read_page_content_bytes(
            reopened.reader.pdf_slice(reopened.source.as_slice()),
            reopened
                .reader
                .page(reopened.reader.pdf_slice(reopened.source.as_slice()), 0)
                .expect("page 0"),
        )
        .expect("read saved page 0 content");
    let stream_text = String::from_utf8_lossy(&raw_content);
    assert_eq!(
        stream_text.matches(" cm").count(),
        1,
        "singular CTM should emit original /Im1 Do without a nested cm, got: {stream_text}"
    );
    assert!(stream_text.contains("/Im1 Do"));
}

#[test]
fn compile_save_reuses_session_subset_font_cache_across_repeated_saves() {
    let source = Arc::new(build_single_page_pdf(
        b"BT /F1 12 Tf 72 720 Td (Check) Tj ET",
        &[],
        "",
    ));
    let mut session = PdfSession::open(source, None).expect("open session");
    let node_id = session.list_text_nodes(0).expect("list")[0].id.clone();

    session.promote_node(0, &node_id).expect("promote");
    session
        .replace_text(0, &node_id, "Check \u{2713}".to_string(), 7, None, 1000)
        .expect("insert fallback glyph");

    assert_eq!(session.subset_font_cache.len(), 0);
    assert_eq!(session.subset_font_cache.hits(), 0);
    assert_eq!(session.subset_font_cache.misses(), 0);

    let saved_first = session
        .compile_save(SaveMode::Incremental)
        .expect("first incremental save");
    let misses_after_first = session.subset_font_cache.misses();
    assert!(
        misses_after_first >= 1,
        "first save with fallback glyph must populate subset_font_cache"
    );
    assert!(session.subset_font_cache.len() >= 1);
    assert_eq!(session.subset_font_cache.hits(), 0);

    let saved_second = session
        .compile_save(SaveMode::Incremental)
        .expect("second incremental save");
    assert_eq!(
        session.subset_font_cache.misses(),
        misses_after_first,
        "second incremental save with identical fallback glyph set must not miss subset_font_cache"
    );
    assert!(
        session.subset_font_cache.hits() >= 1,
        "second incremental save must hit subset_font_cache"
    );
    assert_eq!(
        saved_first, saved_second,
        "cached subset font save must be byte-for-byte identical to first save"
    );

    let hits_before_full = session.subset_font_cache.hits();
    let saved_full = session
        .compile_save(SaveMode::FullOptimize)
        .expect("FullOptimize save");
    assert_eq!(
        session.subset_font_cache.misses(),
        misses_after_first,
        "FullOptimize save must reuse the same cached subset font payload"
    );
    assert!(session.subset_font_cache.hits() > hits_before_full);

    for (label, bytes) in [("Incremental", saved_second), ("FullOptimize", saved_full)] {
        let mut reopened = PdfSession::open(Arc::new(bytes), None)
            .unwrap_or_else(|e| panic!("reopen {label} failed: {e}"));
        let text = reopened.extract_page_text(0).expect("extract text");
        assert!(
            text.contains('\u{2713}'),
            "{label} save lost fallback glyph U+2713: {text:?}"
        );
    }
}

#[test]
fn partial_line_redaction_strips_only_covered_characters_and_preserves_enclosing_border() {
    // Build a single-page PDF with a stroked box enclosing "Public SECRET Keep".
    let stream =
        "0 0 0 RG 1 w 50 680 260 60 re S\nBT /F1 14 Tf 72 700 Td (Public SECRET Keep) Tj ET\n";
    let pdf = build_single_page_helvetica_pdf(stream.as_bytes(), 612.0, 792.0, false, false);

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open pdf");
    let scene = session.ensure_page_scene(0).expect("parse page 0");
    let tf = scene
        .root
        .children
        .iter()
        .find_map(|c| match c.as_ref() {
            SceneNode::TextFrame(tf) => Some(tf.clone()),
            _ => None,
        })
        .expect("text frame");
    assert_eq!(tf.text, "Public SECRET Keep");

    // Shape the frame to find the exact visual bounds of "SECRET" (chars 7..13).
    let layout =
        PdfTextShaper::shape_frame(&tf, &mut session.font_atlas, tf.text.chars().count(), None);
    let secret_glyphs: Vec<_> = layout
        .glyphs
        .iter()
        .filter(|g| (7..13).contains(&g.char_index))
        .collect();
    assert!(!secret_glyphs.is_empty(), "expected glyphs for SECRET");
    let redact_rect = PdfRect {
        left: secret_glyphs
            .iter()
            .map(|g| g.bounds_pt.left)
            .fold(f32::INFINITY, f32::min),
        top: secret_glyphs
            .iter()
            .map(|g| g.bounds_pt.top)
            .fold(f32::INFINITY, f32::min),
        right: secret_glyphs
            .iter()
            .map(|g| g.bounds_pt.right)
            .fold(f32::NEG_INFINITY, f32::max),
        bottom: secret_glyphs
            .iter()
            .map(|g| g.bounds_pt.bottom)
            .fold(f32::NEG_INFINITY, f32::max),
    };

    let (_frame, stripped) = session
        .redact_region(0, redact_rect, 0xFF00_0000, 1000)
        .expect("partial redact");
    assert_eq!(
        stripped, 1,
        "only the partially redacted text frame should count as stripped, not the enclosing stroked border"
    );

    // Verify enclosing stroked border is still present in scene.
    let updated_scene = session.get_page_scene(0).expect("updated scene");
    let border_still_present = updated_scene
        .root
        .children
        .iter()
        .any(|c| match c.as_ref() {
            SceneNode::VectorPath(vp) => {
                vp.stroke_color_argb.is_some() && !vp.id.starts_with("p0_redact_")
            }
            _ => false,
        });
    assert!(
        border_still_present,
        "enclosing stroked border must not be deleted by interior redaction"
    );

    // Compile with FullOptimize and verify SECRET is physically purged while Public & Keep survive.
    let optimized = session
        .compile_save(SaveMode::FullOptimize)
        .expect("compile_save");
    let raw_str = String::from_utf8_lossy(&optimized);
    assert!(
        !raw_str.contains("SECRET"),
        "redacted substring SECRET must be physically purged from compiled PDF"
    );

    let mut reopened = PdfSession::open(Arc::new(optimized), None).expect("reopen");
    let extracted = reopened.extract_page_text(0).expect("extract text");
    assert!(
        extracted.contains("Public") && extracted.contains("Keep"),
        "uncovered left/right text must survive partial redaction; got: {extracted:?}"
    );
    assert!(
        !extracted.contains("SECRET"),
        "redacted word must not appear in extracted text; got: {extracted:?}"
    );
}

#[test]
fn redaction_preserves_adjacent_filled_objects_and_shaded_row_backdrops() {
    // Draw a shaded row bar behind text + an adjacent filled square on the right + text inside.
    let content = concat!(
        "q 0.9 0.9 0.95 rg 60 685 400 26 re f Q\n",
        "q 0.2 0.4 0.8 rg 260 688 40 20 re f Q\n",
        "BT /F1 12 Tf 1 0 0 1 72 695 Tm (KeepA SECRET KeepB) Tj ET\n",
    );
    let pdf = build_page_with_resources(content.as_bytes(), &[], "", "/Font << /F1 5 0 R >>");
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let tf = session.list_text_nodes(0).expect("list").remove(0);
    let caret = tf.text.chars().count();
    let frame = session
        .ensure_page_scene(0)
        .unwrap()
        .find_text_node(&tf.id)
        .unwrap()
        .clone();
    let mut atlas = crate::text::font::FontAtlas::new(None);
    let layout = crate::text::shaper::PdfTextShaper::shape_frame(&frame, &mut atlas, caret, None);
    let secret_start = tf.text.find("SECRET").unwrap();
    let secret_end = secret_start + "SECRET".len();
    let secret_glyphs: Vec<_> = layout
        .glyphs
        .iter()
        .filter(|g| g.char_index >= secret_start && g.char_index < secret_end)
        .collect();
    let redact_rect = crate::scene::PdfRect {
        left: secret_glyphs
            .iter()
            .map(|g| g.bounds_pt.left)
            .fold(f32::INFINITY, f32::min),
        top: secret_glyphs
            .iter()
            .map(|g| g.bounds_pt.top)
            .fold(f32::INFINITY, f32::min),
        // Extend slightly right to graze the edge of the adjacent filled square at x=260 if close,
        // without covering >12% of it.
        right: secret_glyphs
            .iter()
            .map(|g| g.bounds_pt.right)
            .fold(f32::NEG_INFINITY, f32::max),
        bottom: secret_glyphs
            .iter()
            .map(|g| g.bounds_pt.bottom)
            .fold(f32::NEG_INFINITY, f32::max),
    };

    let (_frame, stripped) = session
        .redact_region(0, redact_rect, 0xFF00_0000, 1000)
        .expect("redact");
    assert_eq!(
        stripped, 1,
        "only the text frame should be redacted, not the row background bar"
    );

    let updated = session.get_page_scene(0).unwrap();
    let surviving_filled = updated
        .root
        .children
        .iter()
        .filter(|c| match c.as_ref() {
            SceneNode::VectorPath(vp) => {
                vp.fill_color_argb.is_some() && !vp.id.starts_with("p0_redact_")
            }
            _ => false,
        })
        .count();
    assert_eq!(
        surviving_filled, 2,
        "row bar and side filled shape must remain"
    );

    // Also test grazing an adjacent filled square at x=260 by 2pt (5% of width=40).
    let graze_rect = crate::scene::PdfRect {
        left: 230.0,
        top: redact_rect.top,
        right: 262.0,
        bottom: redact_rect.bottom,
    };
    let (_frame2, stripped2) = session
        .redact_region(0, graze_rect, 0xFF00_0000, 1001)
        .expect("graze redact");
    assert_eq!(
        stripped2, 0,
        "grazing <=12% of an adjacent filled square must not delete it"
    );
}

#[test]
fn dense_15000x15000_thin_rule_pdf_parses_with_bounded_memory() {
    use std::fmt::Write as _;

    let mut stream = String::with_capacity(600_000);
    for i in 0..15_000 {
        let pos = i * 4;
        let _ = writeln!(stream, "0 {pos} 20 1 re f");
        let _ = writeln!(stream, "{pos} 0 1 20 re f");
    }
    stream.push_str("BT /F1 14 Tf 72 700 Td (Still Readable) Tj ET\n");

    let pdf = sample_text_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list_text_nodes(0)");
    assert!(
        nodes.iter().any(|n| n.text.contains("Still Readable")),
        "text extraction must remain intact when oversized rule grids skip TableCell synthesis"
    );
}

fn sample_two_page_text_pdf(stream0: &[u8], stream1: &[u8]) -> Vec<u8> {
    let content0 = stream_obj("", stream0);
    let content1 = stream_obj("", stream1);
    build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R 6 0 R] /Count 2 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, content0),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
        (
            6,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 7 0 R >>".to_vec(),
        ),
        (7, content1),
    ])
}

#[test]
fn compile_save_and_preview_skip_shaping_unmodified_styled_nodes() {
    let base_pdf = sample_two_page_text_pdf(
        b"BT /F1 14 Tf 72 700 Td (Editable Line) Tj ET\nBT /F1 14 Tf 72 600 Td (Highlighted Sibling) Tj ET\n",
        b"BT /F1 14 Tf 72 700 Td (Clean Page Highlighted) Tj ET\n",
    );

    // Highlight one node on page 0 and one node on page 1, then save so reopened scenes start
    // with styled nodes and an empty `layouts` cache.
    let hl_color = 0xFFFF_EE58u32;
    let mut setup = PdfSession::open(Arc::new(base_pdf), None).expect("open setup");
    let p0_setup = setup.list_text_nodes(0).expect("list p0 setup");
    let p0_hl_setup = p0_setup
        .iter()
        .find(|n| n.text.contains("Highlighted Sibling"))
        .expect("p0 sibling");
    setup
        .apply_inline_style(
            0,
            &p0_hl_setup.id,
            0,
            p0_hl_setup.text.chars().count(),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(Some(hl_color)),
            None,
            None,
            1000,
        )
        .expect("highlight p0 sibling");
    let p1_setup = setup.list_text_nodes(1).expect("list p1 setup");
    setup
        .apply_inline_style(
            1,
            &p1_setup[0].id,
            0,
            p1_setup[0].text.chars().count(),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(Some(hl_color)),
            None,
            None,
            1001,
        )
        .expect("highlight p1 node");
    let styled_pdf = setup
        .compile_save(SaveMode::Incremental)
        .expect("save styled pdf");

    let mut session = PdfSession::open(Arc::new(styled_pdf.clone()), None).expect("reopen styled");
    let p0_nodes = session.list_text_nodes(0).expect("list p0");
    let p1_nodes = session.list_text_nodes(1).expect("list p1");
    let p0_edit_id = p0_nodes
        .iter()
        .find(|n| n.text.contains("Editable Line"))
        .expect("editable line")
        .id
        .clone();
    let p0_hl_node = p0_nodes
        .iter()
        .find(|n| n.text.contains("Highlighted Sibling"))
        .expect("highlighted sibling");
    let p0_hl_id = p0_hl_node.id.clone();
    let p1_hl_id = p1_nodes[0].id.clone();
    assert_eq!(p0_hl_node.highlight_color_argb, Some(hl_color));
    assert_eq!(p1_nodes[0].highlight_color_argb, Some(hl_color));
    assert!(
        session.layouts.is_empty(),
        "reopened session must start with empty layouts cache"
    );

    // Clean preview and clean save must not populate layouts for any styled node.
    let _ = session.compile_preview_page(0).expect("clean preview p0");
    assert!(
        session.layouts.is_empty(),
        "clean preview must not shape unmodified styled nodes"
    );
    let noop_saved = session
        .compile_save(SaveMode::Incremental)
        .expect("clean save");
    assert_eq!(noop_saved, styled_pdf);
    assert!(
        session.layouts.is_empty(),
        "clean save must not shape unmodified styled nodes"
    );

    // Edit only the plain node on page 0; page 1 stays clean and page 0's highlighted sibling
    // remains unmodified.
    session
        .replace_text(0, &p0_edit_id, "Edited Line".to_string(), 11, None, 2000)
        .expect("edit plain node");
    assert!(session.layouts.contains_key(&p0_edit_id));
    assert!(!session.layouts.contains_key(&p0_hl_id));
    assert!(!session.layouts.contains_key(&p1_hl_id));

    let _ = session.compile_preview_page(0).expect("dirty preview p0");
    assert!(
        !session.layouts.contains_key(&p0_hl_id),
        "compile_preview_page on dirty page must not shape unmodified styled sibling"
    );
    assert!(
        !session.layouts.contains_key(&p1_hl_id),
        "compile_preview_page(0) must not shape styled node on clean page 1"
    );

    let _ = session.compile_preview_page(1).expect("clean preview p1");
    assert!(
        !session.layouts.contains_key(&p1_hl_id),
        "compile_preview_page(1) on clean page must not shape its styled node"
    );

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("dirty save");
    assert!(
        !session.layouts.contains_key(&p0_hl_id),
        "compile_save must not shape unmodified styled sibling on dirty page"
    );
    assert!(
        !session.layouts.contains_key(&p1_hl_id),
        "compile_save must not shape styled node on clean page"
    );

    // Reopen saved PDF and confirm both edited text and untouched highlights are preserved.
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen final");
    let re_p0 = reopened.list_text_nodes(0).expect("reopen p0");
    let re_p1 = reopened.list_text_nodes(1).expect("reopen p1");
    assert!(re_p0.iter().any(|n| n.text.contains("Edited Line")));
    assert_eq!(
        re_p0
            .iter()
            .find(|n| n.text.contains("Highlighted Sibling"))
            .and_then(|n| n.highlight_color_argb),
        Some(hl_color)
    );
    assert_eq!(re_p1[0].highlight_color_argb, Some(hl_color));
}

#[test]
fn deleting_sibling_sharing_highlight_still_shapes_surviving_node() {
    // Two separate text lines painted under a single shared /MattarHighlight BDC span.
    let shared_stream = concat!(
        "/MattarHighlight << /Color [1.0 0.933 0.345] /Alpha 1.0 >> BDC\n",
        "q 1.0 0.933 0.345 rg 70 696 140 18 re f 70 676 140 18 re f Q\n",
        "EMC\n",
        "BT /F1 14 Tf 72 700 Td (First Shared Line) Tj ET\n",
        "BT /F1 14 Tf 72 680 Td (Second Shared Line) Tj ET\n",
    );
    let pdf = sample_text_pdf(shared_stream.as_bytes());

    // First verify compile_preview_page shapes the surviving sibling.
    {
        let mut session = PdfSession::open(Arc::new(pdf.clone()), None).expect("open for preview");
        let nodes = session.list_text_nodes(0).expect("list");
        assert_eq!(nodes.len(), 2, "expected two separate text frames");
        let first_id = nodes
            .iter()
            .find(|n| n.text.contains("First Shared Line"))
            .expect("first")
            .id
            .clone();
        let second_id = nodes
            .iter()
            .find(|n| n.text.contains("Second Shared Line"))
            .expect("second")
            .id
            .clone();
        assert!(session.layouts.is_empty());

        session
            .delete_node(0, &first_id, 1000)
            .expect("delete first");
        assert!(
            !session.layouts.contains_key(&second_id),
            "delete_node does not pre-shape surviving sibling"
        );
        let scene = session.get_page_scene(0).expect("scene");
        let surviving = scene.find_text_node(&second_id).expect("surviving");
        assert!(
            scene.loses_shared_decoration(surviving),
            "surviving node must match loses_shared_decoration after deleting shared sibling"
        );

        let _ = session.compile_preview_page(0).expect("preview");
        assert!(
            session.layouts.contains_key(&second_id),
            "compile_preview_page must shape surviving node that lost its shared highlight span"
        );
    }

    // Now verify compile_save shapes the surviving sibling and preserves its highlight on reopen.
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open for save");
    let nodes = session.list_text_nodes(0).expect("list");
    let first_id = nodes
        .iter()
        .find(|n| n.text.contains("First Shared Line"))
        .expect("first")
        .id
        .clone();
    let second_id = nodes
        .iter()
        .find(|n| n.text.contains("Second Shared Line"))
        .expect("second")
        .id
        .clone();
    let expected_hl = nodes
        .iter()
        .find(|n| n.id == second_id)
        .and_then(|n| n.highlight_color_argb)
        .expect("surviving line should inherit shared highlight");

    session
        .delete_node(0, &first_id, 1000)
        .expect("delete first");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save after delete");
    assert!(
        session.layouts.contains_key(&second_id),
        "compile_save must shape surviving node that lost its shared highlight span"
    );

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved");
    let re_nodes = reopened.list_text_nodes(0).expect("reopen list");
    assert_eq!(re_nodes.len(), 1);
    assert!(re_nodes[0].text.contains("Second Shared Line"));
    assert_eq!(
        re_nodes[0].highlight_color_argb,
        Some(expected_hl),
        "surviving node must retain its highlight after deleting a sibling sharing the BDC span"
    );
}

#[test]
fn compile_save_force_splice_shapes_promoted_styled_node() {
    let base_pdf = sample_text_pdf(
        b"BT /F1 14 Tf 72 700 Td (Promoted Highlighted) Tj ET\nBT /F1 14 Tf 72 600 Td (Unpromoted Highlighted) Tj ET\n",
    );
    let hl_color = 0xFFFF_EE58u32;
    let mut setup = PdfSession::open(Arc::new(base_pdf), None).expect("open setup");
    let setup_nodes = setup.list_text_nodes(0).expect("list setup");
    for node in &setup_nodes {
        setup
            .apply_inline_style(
                0,
                &node.id,
                0,
                node.text.chars().count(),
                None,
                None,
                None,
                None,
                None,
                None,
                None,
                Some(Some(hl_color)),
                None,
                None,
                1000,
            )
            .expect("highlight");
    }
    let styled_pdf = setup
        .compile_save(SaveMode::Incremental)
        .expect("save styled");

    let mut session = PdfSession::open(Arc::new(styled_pdf), None).expect("reopen");
    let nodes = session.list_text_nodes(0).expect("list");
    let promoted_id = nodes
        .iter()
        .find(|n| n.text.contains("Promoted Highlighted"))
        .expect("promoted")
        .id
        .clone();
    let unpromoted_id = nodes
        .iter()
        .find(|n| n.text.contains("Unpromoted Highlighted"))
        .expect("unpromoted")
        .id
        .clone();

    // Mark only `promoted_id` as promoted without editing it and clear layouts to simulate
    // force-splice on an uncached promoted styled node.
    let mut scene = (*session.ensure_page_scene(0).expect("scene")).clone();
    scene.promoted_node_ids.insert(promoted_id.clone());
    session.insert_scene(0, Arc::new(scene));
    session.layouts.clear();

    let _ = session
        .compile_save_force_splice(SaveMode::Incremental)
        .expect("force splice save");
    assert!(
        session.layouts.contains_key(&promoted_id),
        "compile_save_force_splice must shape promoted styled node"
    );
    assert!(
        !session.layouts.contains_key(&unpromoted_id),
        "compile_save_force_splice must skip unpromoted unmodified styled node"
    );
}

#[test]
fn summarize_text_frame_uses_all_non_empty_runs_and_detail_exports_ordered_runs() {
    let source = Arc::new(sample_minimal_pdf());
    let mut session = PdfSession::open(source, None).expect("open minimal PDF");
    let nodes = session.list_text_nodes(0).expect("list initial nodes");
    assert_eq!(nodes.len(), 1);
    let node_id = nodes[0].id.clone();

    // Style only the first word "Hello" as bold + italic + underline + strikethrough, leaving " Mattar" plain.
    session
        .apply_inline_style(
            0,
            &node_id,
            0,
            5,
            Some(true),
            Some(true),
            Some(true),
            Some(true),
            None,
            None,
            None,
            None,
            None,
            None,
            1000,
        )
        .expect("apply partial inline style");

    let mixed_nodes = session.list_text_nodes(0).expect("list mixed nodes");
    let mixed_node = mixed_nodes
        .iter()
        .find(|n| n.id == node_id)
        .expect("mixed node");
    assert!(
        !mixed_node.is_bold,
        "mixed bold+plain paragraph must report block is_bold = false"
    );
    assert!(
        !mixed_node.is_italic,
        "mixed italic+plain paragraph must report block is_italic = false"
    );
    assert!(
        !mixed_node.is_underline,
        "mixed underline+plain paragraph must report block is_underline = false"
    );
    assert!(
        !mixed_node.is_strikethrough,
        "mixed strikethrough+plain paragraph must report block is_strikethrough = false"
    );

    let details = session.list_text_node_details(0).expect("list details");
    let detail = details
        .iter()
        .find(|d| d.id == node_id)
        .expect("mixed detail");
    assert!(!detail.is_underline);
    assert!(!detail.is_strikethrough);
    assert_eq!(
        detail.runs.len(),
        2,
        "must export both styled and plain runs"
    );
    assert_eq!(detail.runs[0].start_char, 0);
    assert_eq!(detail.runs[0].end_char, 5);
    assert!(detail.runs[0].is_bold);
    assert!(detail.runs[0].is_italic);
    assert!(detail.runs[0].is_underline);
    assert!(detail.runs[0].is_strikethrough);
    assert_eq!(detail.runs[1].start_char, 5);
    assert_eq!(detail.runs[1].end_char, 12);
    assert!(!detail.runs[1].is_bold);
    assert!(!detail.runs[1].is_italic);
    assert!(!detail.runs[1].is_underline);
    assert!(!detail.runs[1].is_strikethrough);

    // Styling the remaining range makes every non-empty run bold, so block-level is_bold becomes true.
    session
        .apply_inline_style(
            0,
            &node_id,
            5,
            12,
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
            2000,
        )
        .expect("apply bold to remainder");
    let uniform_nodes = session.list_text_nodes(0).expect("list uniform nodes");
    let uniform_node = uniform_nodes
        .iter()
        .find(|n| n.id == node_id)
        .expect("uniform node");
    assert!(
        uniform_node.is_bold,
        "all-bold runs must report block is_bold = true"
    );
    assert!(
        !uniform_node.is_italic,
        "partially italic runs must still report block is_italic = false"
    );
}

#[test]
fn center_and_right_aligned_resize_tracks_frame_bounds_and_anchor_math() {
    let raw = sample_text_pdf(b"BT /F1 14 Tf 200 700 Td (Hello World) Tj ET\n");
    let mut session = PdfSession::open(Arc::new(raw), None).expect("open minimal pdf");
    let node_id = session.list_text_nodes(0).expect("list")[0].id.clone();

    // Baseline: unedited node stays pinned to original PDF x=200.
    let initial_scene = session.ensure_page_scene(0).expect("scene");
    let initial_tf = initial_scene.find_text_node(&node_id).expect("tf");
    let initial_layout = PdfTextShaper::shape_frame(initial_tf, &mut session.font_atlas, 0, None);
    let initial_left = initial_layout
        .glyphs
        .iter()
        .map(|g| g.bounds_pt.left)
        .fold(f32::INFINITY, f32::min);
    assert!(
        (initial_left - 200.0).abs() < 2.0,
        "unedited frame must stay pinned at x=200, got {initial_left}"
    );

    // Explicitly align Right, then set an explicit box width of 150pt and widen to 230pt:
    // right-aligned glyphs must shift right to track the new right edge (200 + 230 = 430).
    session
        .set_text_alignment(0, &node_id, TextAlignment::Right, 100)
        .expect("align right");
    session
        .resize_text_box_width(0, &node_id, 150.0, 150)
        .expect("set initial right-aligned box width");
    let aligned_right = session
        .layouts
        .get(&node_id)
        .expect("aligned layout")
        .glyphs
        .iter()
        .map(|g| g.bounds_pt.right)
        .fold(f32::NEG_INFINITY, f32::max);
    let base_width = 150.0f32;
    session
        .resize_text_box_width(0, &node_id, base_width + 80.0, 200)
        .expect("widen right-aligned frame");
    let widened_right = session
        .layouts
        .get(&node_id)
        .expect("widened layout")
        .glyphs
        .iter()
        .map(|g| g.bounds_pt.right)
        .fold(f32::NEG_INFINITY, f32::max);
    assert!(
        widened_right > aligned_right + 70.0,
        "right-aligned resize_text_box_width must shift glyphs right (before={aligned_right}, after={widened_right})"
    );

    // Drag left handle leftward (delta_x < 0, width += |delta_x|): right edge stays anchored,
    // and left_offset_pt updates even when aligned Right.
    session
        .resize_text_box_from_left(0, &node_id, -30.0, base_width + 110.0, 300)
        .expect("left-resize right-aligned frame");
    let after_left_drag_right = session
        .layouts
        .get(&node_id)
        .expect("left-drag layout")
        .glyphs
        .iter()
        .map(|g| g.bounds_pt.right)
        .fold(f32::NEG_INFINITY, f32::max);
    assert!(
        (after_left_drag_right - widened_right).abs() < 3.0,
        "left-handle drag on right-aligned frame must keep right edge anchored (before={widened_right}, after={after_left_drag_right})"
    );
    let scene_after = session.get_page_scene(0).expect("scene");
    let tf_after = scene_after.find_text_node(&node_id).expect("tf");
    assert!(
        (tf_after.left_offset_pt - (-30.0)).abs() < 1e-3,
        "right-aligned resize_text_box_from_left must update left_offset_pt, got {}",
        tf_after.left_offset_pt
    );

    // Center-aligned multi-line frame: widening from right shifts center right; widening from left shifts center left.
    session
        .replace_text(
            0,
            &node_id,
            "First Line\nSecond Line".to_string(),
            22,
            None,
            400,
        )
        .expect("multiline");
    session
        .set_text_alignment(0, &node_id, TextAlignment::Center, 500)
        .expect("align center");
    let center_x = |layout: &ShapedTextLayout| -> f32 {
        let min_l = layout
            .glyphs
            .iter()
            .map(|g| g.bounds_pt.left)
            .fold(f32::INFINITY, f32::min);
        let max_r = layout
            .glyphs
            .iter()
            .map(|g| g.bounds_pt.right)
            .fold(f32::NEG_INFINITY, f32::max);
        0.5 * (min_l + max_r)
    };
    let c0 = center_x(session.layouts.get(&node_id).expect("c0"));
    session
        .resize_text_box_width(0, &node_id, base_width + 170.0, 600)
        .expect("widen centered right");
    let c1 = center_x(session.layouts.get(&node_id).expect("c1"));
    assert!(
        c1 > c0 + 20.0,
        "centered resize_text_box_width must shift glyph center right (c0={c0}, c1={c1})"
    );
    session
        .resize_text_box_from_left(0, &node_id, -40.0, base_width + 210.0, 700)
        .expect("widen centered left");
    let c2 = center_x(session.layouts.get(&node_id).expect("c2"));
    assert!(
        c2 < c1 - 10.0,
        "centered resize_text_box_from_left must shift glyph center left (c1={c1}, c2={c2})"
    );
}

#[test]
fn materialize_node_highlight_preserves_untouched_runs_on_subrange_edit_and_clear() {
    let raw = sample_text_pdf(b"BT /F1 12 Tf 72 700 Td (Existing) Tj ET\n");
    let mut session = PdfSession::open(Arc::new(raw), None).expect("open");
    let yellow: u32 = 0xFFFFFF00;
    let cyan: u32 = 0xFF00FFFF;

    // Case 1: Newly added highlighted text node via add_text_node.
    let added = session
        .add_text_node(AddTextRequest {
            page_index: 0,
            x_pt: 72.0,
            y_pt: 600.0,
            width_pt: 220.0,
            text: "Alpha Beta Gamma".to_string(),
            font_family: "Helvetica".to_string(),
            font_size_pt: 12.0,
            color_argb: 0xFF000000,
            bold: false,
            italic: false,
            underline: false,
            strikethrough: false,
            highlight_color_argb: Some(yellow),
            alignment: TextAlignment::Left,
            letter_spacing_pt: 0.0,
            line_spacing_scale: 1.0,
            timestamp_ms: 100,
        })
        .expect("add highlighted text node");
    let added_id = added.node_id;

    // Clear highlight on middle word "Beta" (chars 6..10).
    session
        .apply_inline_style(
            0,
            &added_id,
            6,
            10,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(None),
            None,
            None,
            200,
        )
        .expect("clear subrange highlight");

    // Untouched "Alpha " and " Gamma" must still produce yellow highlight rects.
    let layout_after_clear = session.layouts.get(&added_id).expect("layout after clear");
    let yellow_rects: Vec<_> = layout_after_clear
        .highlight_rects
        .iter()
        .filter(|r| r.color_argb == yellow)
        .collect();
    assert!(
        yellow_rects.len() >= 2,
        "clearing middle subrange must preserve base yellow highlight on both untouched sides, got {:?}",
        layout_after_clear.highlight_rects
    );

    // Save and verify /MattarHighlight operators are emitted for the remaining highlighted runs.
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save incremental");
    let reader = PdfDocumentReader::parse(&saved).expect("parse saved");
    let page = reader.page(&saved, 0).expect("page 0");
    let content = reader
        .read_page_content_bytes(reader.pdf_slice(&saved), page)
        .expect("read content");
    let content_str = String::from_utf8_lossy(&content);
    let hl_idx = content_str
        .find("/MattarHighlight")
        .expect("saved PDF must emit /MattarHighlight for untouched runs after subrange clear");
    let hl_block = &content_str[hl_idx..];
    let emc_end = hl_block.find("EMC").unwrap_or(hl_block.len());
    assert!(
        hl_block[..emc_end].matches(" h f\n").count() >= 2,
        "saved /MattarHighlight block must emit filled rects for both untouched runs, got:\n{}",
        &hl_block[..emc_end]
    );

    // Case 2: Node with only node-level highlight (runs have highlight_color_argb = None),
    // simulating a reopened PDF whose highlight was stored on TextFrameNode only.
    let scene = session.ensure_page_scene(0).expect("scene");
    let mut cloned = scene.as_ref().clone();
    for child in cloned.root.children.iter_mut() {
        if let SceneNode::TextFrame(tf) = Arc::make_mut(child)
            && tf.id == added_id
        {
            tf.highlight_color_argb = Some(yellow);
            for run in &mut tf.runs {
                run.highlight_color_argb = None;
            }
        }
    }
    let next = cloned
        .with_inline_style(
            &session.font_atlas,
            &added_id,
            6,
            10,
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(Some(cyan)),
            None,
            None,
        )
        .expect("recolor subrange on node-level-only highlight");
    let updated_tf = next.find_text_node(&added_id).expect("updated tf");
    assert_eq!(
        updated_tf.highlight_color_argb, None,
        "mixed highlight runs must clear stale uniform node-level highlight"
    );
    let yellow_runs = updated_tf
        .runs
        .iter()
        .filter(|r| r.highlight_color_argb == Some(yellow))
        .count();
    let cyan_runs = updated_tf
        .runs
        .iter()
        .filter(|r| r.highlight_color_argb == Some(cyan))
        .count();
    assert!(
        yellow_runs >= 2 && cyan_runs == 1,
        "untouched runs must materialize yellow while edited subrange gets cyan, runs={:?}",
        updated_tf.runs
    );
}

#[test]
fn redact_region_undo_and_redo_reconcile_layouts_for_preview_and_save() {
    let raw = sample_text_pdf(
        b"BT /F1 12 Tf 72 700 Td (SecretAlpha) Tj ET\nBT /F1 12 Tf 72 650 Td (KeepBeta) Tj ET\n",
    );
    let mut session = PdfSession::open(Arc::new(raw), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let secret = nodes
        .iter()
        .find(|n| n.text.contains("SecretAlpha"))
        .expect("secret node")
        .clone();

    // Case 1: Partial redaction of "SecretAlpha" (left half only).
    let partial_rect = crate::scene::PdfRect {
        left: secret.left_pt - 2.0,
        top: secret.top_pt - 2.0,
        right: 0.5 * (secret.left_pt + secret.right_pt),
        bottom: secret.bottom_pt + 2.0,
    };
    let (_frame, count) = session
        .redact_region(0, partial_rect, 0xFF000000, 100)
        .expect("partial redact");
    assert!(count >= 1, "partial redaction should affect SecretAlpha");

    // Undo partial redaction -> both preview and save must restore full "SecretAlpha".
    assert!(session.undo().is_some(), "undo partial redaction");
    let preview_after_undo = session.compile_preview_page(0).expect("preview after undo");
    let mut preview_reopen = PdfSession::open(Arc::new(preview_after_undo.pdf_bytes), None)
        .expect("open preview after undo");
    let preview_nodes = preview_reopen
        .list_text_nodes(0)
        .expect("list preview after undo");
    assert!(
        preview_nodes.iter().any(|n| n.text.contains("SecretAlpha")),
        "compile_preview_page after undo must restore SecretAlpha, got: {:?}",
        preview_nodes.iter().map(|n| &n.text).collect::<Vec<_>>()
    );
    let saved_after_undo = session
        .compile_save(SaveMode::Incremental)
        .expect("save after undo");
    let mut saved_reopen =
        PdfSession::open(Arc::new(saved_after_undo), None).expect("open save after undo");
    let saved_nodes = saved_reopen
        .list_text_nodes(0)
        .expect("list save after undo");
    assert!(
        saved_nodes.iter().any(|n| n.text.contains("SecretAlpha")),
        "compile_save after undo must restore SecretAlpha"
    );

    // Redo partial redaction -> both preview and save must omit the redacted prefix.
    assert!(session.redo().is_some(), "redo partial redaction");
    let preview_after_redo = session.compile_preview_page(0).expect("preview after redo");
    let mut preview_redo_reopen = PdfSession::open(Arc::new(preview_after_redo.pdf_bytes), None)
        .expect("open preview after redo");
    let preview_redo_nodes = preview_redo_reopen
        .list_text_nodes(0)
        .expect("list preview after redo");
    assert!(
        !preview_redo_nodes
            .iter()
            .any(|n| n.text.contains("SecretAlpha")),
        "compile_preview_page after redo must reflect partial redaction"
    );

    // Case 2: Full-node redaction removal of "KeepBeta", then undo and redo.
    let keep = session
        .list_text_nodes(0)
        .expect("list")
        .into_iter()
        .find(|n| n.text.contains("KeepBeta"))
        .expect("keep node");
    let full_rect = crate::scene::PdfRect {
        left: keep.left_pt - 5.0,
        top: keep.top_pt - 5.0,
        right: keep.right_pt + 5.0,
        bottom: keep.bottom_pt + 5.0,
    };
    let (_frame2, count2) = session
        .redact_region(0, full_rect, 0xFF000000, 200)
        .expect("full redact");
    assert!(count2 >= 1);

    assert!(session.undo().is_some(), "undo full redaction");
    let preview_full_undo = session
        .compile_preview_page(0)
        .expect("preview after full undo");
    let preview_full_undo_nodes = PdfSession::open(Arc::new(preview_full_undo.pdf_bytes), None)
        .expect("open")
        .list_text_nodes(0)
        .expect("list");
    assert!(
        preview_full_undo_nodes
            .iter()
            .any(|n| n.text.contains("KeepBeta")),
        "compile_preview_page after full-redaction undo must restore KeepBeta"
    );

    assert!(session.redo().is_some(), "redo full redaction");
    let saved_full_redo = session
        .compile_save(SaveMode::Incremental)
        .expect("save after full redo");
    let saved_full_redo_nodes = PdfSession::open(Arc::new(saved_full_redo), None)
        .expect("open")
        .list_text_nodes(0)
        .expect("list");
    assert!(
        !saved_full_redo_nodes
            .iter()
            .any(|n| n.text.contains("KeepBeta")),
        "compile_save after full-redaction redo must remove KeepBeta"
    );
}

fn sample_multipage_text_pdf(page_streams: &[&[u8]]) -> Vec<u8> {
    let n = page_streams.len();
    let mut pdf = Vec::new();
    pdf.extend_from_slice(b"%PDF-1.4\n");
    let mut offsets: Vec<usize> = Vec::new();

    // 1: Catalog
    offsets.push(pdf.len());
    pdf.extend_from_slice(b"1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n");

    // 2: Pages (font obj is 3, pages start at 4: page_obj = 4 + 2*i, content_obj = 5 + 2*i)
    let kids = (0..n)
        .map(|i| format!("{} 0 R", 4 + 2 * i))
        .collect::<Vec<_>>()
        .join(" ");
    offsets.push(pdf.len());
    pdf.extend_from_slice(
        format!(
            "2 0 obj << /Type /Pages /Kids [{kids}] /Count {n} /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R >> >> >> endobj\n"
        )
        .as_bytes(),
    );

    // 3: Font
    offsets.push(pdf.len());
    pdf.extend_from_slice(
        b"3 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj\n",
    );

    for (i, stream) in page_streams.iter().enumerate() {
        let page_id = 4 + 2 * i;
        let content_id = 5 + 2 * i;
        offsets.push(pdf.len());
        pdf.extend_from_slice(
            format!("{page_id} 0 obj << /Type /Page /Parent 2 0 R /Contents {content_id} 0 R >> endobj\n")
                .as_bytes(),
        );
        offsets.push(pdf.len());
        pdf.extend_from_slice(
            format!("{content_id} 0 obj << /Length {} >> stream\n", stream.len()).as_bytes(),
        );
        pdf.extend_from_slice(stream);
        pdf.extend_from_slice(b"endstream endobj\n");
    }

    let size = offsets.len() + 1;
    let xref_off = pdf.len();
    pdf.extend_from_slice(format!("xref\n0 {size}\n0000000000 65535 f \n").as_bytes());
    for off in offsets {
        pdf.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
    }
    pdf.extend_from_slice(
        format!("trailer << /Size {size} /Root 1 0 R >>\nstartxref\n{xref_off}\n%%EOF\n")
            .as_bytes(),
    );
    pdf
}

#[test]
fn single_pass_text_blocks_match_summaries_and_details_across_pages() {
    let p0: &[u8] = concat!(
        "BT /F1 14 Tf 72 600 Td (Lower block page 0) Tj ET\n",
        "BT /F1 16 Tf 72 720 Td (Top heading page 0) Tj ET\n",
        "BT /F1 12 Tf 3 Tr 72 500 Td (Invisible OCR text) Tj ET\n",
    )
    .as_bytes();
    let p1: &[u8] = concat!(
        "BT /F1 12 Tf 300 700 Td (Right column) Tj ET\n",
        "BT /F1 12 Tf 72 700 Td (Left column) Tj ET\n",
        "BT /F1 11 Tf 72 640 Td (Second line) Tj ET\n",
    )
    .as_bytes();
    let p2: &[u8] =
        b"BT /F1 13 Tf 72 710 Td (Final page line one) Tj 0 -18 Td (Final page line two) Tj ET\n";

    let pdf = sample_multipage_text_pdf(&[p0, p1, p2]);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open multipage pdf");
    assert_eq!(session.page_count(), 3);

    for reading_order in [false, true] {
        let mut expected: Vec<(TextNodeSummary, TextNodeDetail)> = Vec::new();
        for page in 0..session.page_count() {
            let summaries = if reading_order {
                session
                    .list_text_nodes_reading_order(page)
                    .expect("list_text_nodes_reading_order")
            } else {
                session.list_text_nodes(page).expect("list_text_nodes")
            };
            let details_map: HashMap<String, TextNodeDetail> = session
                .list_text_node_details(page)
                .expect("list_text_node_details")
                .into_iter()
                .map(|d| (d.id.clone(), d))
                .collect();

            let page_blocks = session
                .list_text_blocks(page, reading_order)
                .expect("list_text_blocks");
            assert_eq!(page_blocks.len(), summaries.len());
            for (rec, exp_summary) in page_blocks.iter().zip(summaries.iter()) {
                let exp_detail = details_map
                    .get(&exp_summary.id)
                    .expect("detail for summary id");
                assert_eq!(rec.summary.id, exp_summary.id);
                assert_eq!(rec.summary.page_index, exp_summary.page_index);
                assert_eq!(rec.summary.text, exp_summary.text);
                assert_eq!(rec.summary.left_pt, exp_summary.left_pt);
                assert_eq!(rec.summary.top_pt, exp_summary.top_pt);
                assert_eq!(rec.summary.right_pt, exp_summary.right_pt);
                assert_eq!(rec.summary.bottom_pt, exp_summary.bottom_pt);
                assert_eq!(rec.summary.font_key, exp_summary.font_key);
                assert_eq!(rec.summary.font_family, exp_summary.font_family);
                assert_eq!(rec.summary.font_size_pt, exp_summary.font_size_pt);
                assert_eq!(rec.summary.color_argb, exp_summary.color_argb);
                assert_eq!(rec.detail.id, exp_detail.id);
                assert_eq!(rec.detail.alignment, exp_detail.alignment);
                assert_eq!(rec.detail.line_count, exp_detail.line_count);
                assert_eq!(rec.detail.lines.len(), exp_detail.lines.len());
                assert_eq!(rec.detail.runs.len(), exp_detail.runs.len());
                for (a, b) in rec.detail.lines.iter().zip(exp_detail.lines.iter()) {
                    assert_eq!(a.text, b.text);
                    assert_eq!(a.left_pt, b.left_pt);
                    assert_eq!(a.top_pt, b.top_pt);
                }
                expected.push((exp_summary.clone(), exp_detail.clone()));
            }
        }

        let all_blocks = session
            .extract_all_text_blocks(reading_order)
            .expect("extract_all_text_blocks");
        assert_eq!(all_blocks.len(), expected.len());
        assert!(!all_blocks.is_empty());
        assert!(
            all_blocks
                .iter()
                .all(|b| !b.summary.text.contains("Invisible OCR text")),
            "invisible text must be excluded"
        );
        for (actual, (exp_summary, exp_detail)) in all_blocks.iter().zip(expected.iter()) {
            assert_eq!(actual.summary.id, exp_summary.id);
            assert_eq!(actual.summary.page_index, exp_summary.page_index);
            assert_eq!(actual.summary.text, exp_summary.text);
            assert_eq!(actual.detail.id, exp_detail.id);
            assert_eq!(actual.detail.lines.len(), exp_detail.lines.len());
            assert_eq!(actual.detail.runs.len(), exp_detail.runs.len());
        }
    }
}

fn sample_three_page_text_pdf() -> Vec<u8> {
    let page0_content = stream_obj(
        "",
        b"BT /F1 16 Tf 72 720 Td (Page Zero Title) Tj 0 -24 Td (First page body line) Tj ET\n",
    );
    let page1_content = stream_obj(
        "",
        b"BT /F1 14 Tf 72 700 Td (Page One Alpha) Tj 0 -22 Td (Page One Beta) Tj ET\n",
    );
    let page2_content = stream_obj("", b"BT /F1 12 Tf 72 680 Td (Page Two Final) Tj ET\n");
    build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (
            2,
            b"<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 /MediaBox [0 0 612 792] /Resources << /Font << /F1 9 0 R >> >> >>".to_vec(),
        ),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /Contents 6 0 R >>".to_vec(),
        ),
        (
            4,
            b"<< /Type /Page /Parent 2 0 R /Contents 7 0 R >>".to_vec(),
        ),
        (
            5,
            b"<< /Type /Page /Parent 2 0 R /Contents 8 0 R >>".to_vec(),
        ),
        (6, page0_content),
        (7, page1_content),
        (8, page2_content),
        (
            9,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
        ),
    ])
}

#[test]
fn extract_page_text_and_extract_all_text_do_not_retain_uncached_scenes_and_match_scene_output() {
    let pdf = Arc::new(sample_three_page_text_pdf());
    let mut session = PdfSession::open(pdf, None).expect("open 3-page PDF");
    assert_eq!(session.page_count(), 3);
    assert!(session.scenes.is_empty());
    assert!(session.page_content_cache.is_empty());

    let page0_text = session.extract_page_text(0).expect("extract page 0");
    assert!(
        session.scenes.is_empty(),
        "extract_page_text must not cache PageScene"
    );
    assert!(
        session.page_content_cache.is_empty(),
        "extract_page_text must not retain raw page content stream"
    );

    let all_text = session.extract_all_text().expect("extract all text");
    assert_eq!(all_text.len(), 3);
    assert_eq!(all_text[0], page0_text);
    assert!(
        session.scenes.is_empty(),
        "extract_all_text must not cache PageScenes"
    );
    assert!(
        session.page_content_cache.is_empty(),
        "extract_all_text must not retain raw page content streams"
    );

    assert!(matches!(
        session.extract_page_text(3),
        Err(PdfError::PageOutOfBounds(3))
    ));
    assert!(session.scenes.is_empty());
    assert!(session.page_content_cache.is_empty());

    // Compare against full PageScene extraction for exact reading-order parity.
    for (page_idx, extracted) in all_text.iter().enumerate() {
        let scene = session.ensure_page_scene(page_idx).expect("ensure scene");
        let expected = extract_scene_plain_text(&scene);
        assert_eq!(extracted, &expected, "page {page_idx} text mismatch");
    }
    assert_eq!(session.scenes.len(), 3);
    assert_eq!(session.page_content_cache.len(), 3);
}

#[test]
fn extract_page_text_and_extract_all_text_reflect_unsaved_edits_without_caching_other_pages() {
    let pdf = Arc::new(sample_three_page_text_pdf());
    let mut session = PdfSession::open(pdf, None).expect("open 3-page PDF");

    let page0_nodes = session.list_text_nodes(0).expect("list page 0 nodes");
    assert!(!page0_nodes.is_empty());
    let node_id = page0_nodes[0].id.clone();
    session
        .replace_text(
            0,
            &node_id,
            "Edited Heading Text".to_string(),
            19,
            None,
            100,
        )
        .expect("replace page 0 text");

    assert_eq!(session.scenes.len(), 1);
    assert_eq!(session.page_content_cache.len(), 1);

    let edited_page0 = session.extract_page_text(0).expect("extract edited page 0");
    assert!(
        edited_page0.contains("Edited Heading Text"),
        "expected unsaved edit in extract_page_text(0), got: {edited_page0:?}"
    );

    let all_text = session.extract_all_text().expect("extract all text");
    assert_eq!(all_text.len(), 3);
    assert_eq!(all_text[0], edited_page0);
    assert!(all_text[1].contains("Page One Alpha"));
    assert!(all_text[2].contains("Page Two Final"));

    // Pages 1 and 2 must remain uncached in both scenes and raw stream caches.
    assert_eq!(session.scenes.len(), 1);
    assert!(session.scenes.contains_key(&0));
    assert_eq!(session.page_content_cache.len(), 1);
    assert!(session.page_content_cache.contains_key(&0));
}

fn build_multi_page_text_and_vector_pdf(page_count: usize) -> Vec<u8> {
    let mut objects: Vec<(u32, Vec<u8>)> = Vec::with_capacity(page_count * 2 + 3);
    objects.push((1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()));
    let mut kids = String::new();
    for p in 0..page_count {
        let page_obj = 4 + (p as u32) * 2;
        if !kids.is_empty() {
            kids.push(' ');
        }
        kids.push_str(&format!("{page_obj} 0 R"));
    }
    objects.push((
        2,
        format!("<< /Type /Pages /Kids [{kids}] /Count {page_count} >>").into_bytes(),
    ));
    objects.push((
        3,
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
    ));
    for p in 0..page_count {
        let page_obj = 4 + (p as u32) * 2;
        let stream_obj = page_obj + 1;
        objects.push((
            page_obj,
            format!(
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R >> >> /Contents {stream_obj} 0 R >>"
            )
            .into_bytes(),
        ));
        let content = format!(
            "q 1 0 0 rg 50 650 120 20 re f Q BT /F1 12 Tf 72 720 Td (Page {p} Heading) Tj ET"
        );
        objects.push((
            stream_obj,
            format!(
                "<< /Length {} >>\nstream\n{content}\nendstream",
                content.len()
            )
            .into_bytes(),
        ));
    }
    crate::test_pdf_builder::build_pdf_with_options(
        objects,
        crate::test_pdf_builder::PdfBuildOptions {
            version: "1.7",
            ..Default::default()
        },
    )
}

#[test]
fn read_only_scans_parse_transiently_without_populating_session_caches() {
    let pdf = Arc::new(build_multi_page_text_and_vector_pdf(12));
    let mut session = PdfSession::open(pdf, None).expect("open 12-page PDF");

    let all_blocks = session
        .extract_all_text_blocks(true)
        .expect("extract_all_text_blocks");
    assert_eq!(all_blocks.len(), 12);

    for p in 0..12 {
        let vectors = session.list_vector_nodes(p).expect("list_vector_nodes");
        assert!(!vectors.is_empty());
        let nodes = session.list_text_nodes(p).expect("list_text_nodes");
        assert_eq!(nodes.len(), 1);
        let ro = session
            .list_text_nodes_reading_order(p)
            .expect("list_text_nodes_reading_order");
        assert_eq!(ro.len(), 1);
        let details = session
            .list_text_node_details(p)
            .expect("list_text_node_details");
        assert_eq!(details.len(), 1);
    }

    let stats = session.cache_entry_stats();
    assert_eq!(
        stats.scene_entries, 0,
        "read-only scans must leave scenes cache empty"
    );
    assert_eq!(
        stats.page_content_entries, 0,
        "read-only scans must leave page_content_cache empty"
    );
    assert_eq!(stats.page_content_bytes, 0);
}

#[test]
fn dirty_page_stays_pinned_across_clean_evictions_and_saves_delta() {
    let pdf = Arc::new(build_multi_page_text_and_vector_pdf(20));
    let mut session = PdfSession::open(pdf, None).expect("open 20-page PDF");

    let p0_nodes = session.list_text_nodes(0).expect("list p0");
    let p0_id = p0_nodes[0].id.clone();
    session
        .replace_text(0, &p0_id, "Pinned Dirty Page 0".to_string(), 19, None, 100)
        .expect("edit page 0");

    // Touch 16 distinct clean pages via ensure_page_scene to force clean LRU eviction.
    for p in 1..17 {
        session.ensure_page_scene(p).expect("ensure clean page");
    }

    let stats = session.cache_entry_stats();
    assert!(
        stats.scene_entries <= DEFAULT_CLEAN_SCENE_CACHE_CAPACITY + 1,
        "scenes must stay bounded to clean capacity + pinned pages, got {}",
        stats.scene_entries
    );
    assert!(
        session.scenes.contains_key(&0),
        "dirty page 0 must remain pinned despite 16 clean page accesses"
    );
    assert!(
        stats.page_content_entries <= crate::pdf::compiler::DEFAULT_PAGE_CONTENT_CACHE_CAPACITY,
        "page_content_cache must respect entry cap, got {}",
        stats.page_content_entries
    );

    // Unsaved edit must still be visible via read-only scan and persisted by compile_save_delta.
    let p0_blocks = session
        .list_text_blocks(0, true)
        .expect("list_text_blocks p0");
    assert!(p0_blocks[0].summary.text.contains("Pinned Dirty Page 0"));

    let delta = session
        .compile_save_delta(SaveMode::Incremental)
        .expect("compile_save_delta");
    let saved_bytes = match delta {
        CompiledSaveOutput::IncrementalDelta(append) => {
            let mut full = session.source.as_slice().to_vec();
            full.extend_from_slice(&append);
            full
        }
        CompiledSaveOutput::FullDocument(full) => full,
        CompiledSaveOutput::NoChange => panic!("expected dirty page 0 save delta"),
    };
    let mut reopened = PdfSession::open(Arc::new(saved_bytes), None).expect("reopen saved");
    assert!(
        reopened
            .extract_page_text(0)
            .expect("extract saved p0")
            .contains("Pinned Dirty Page 0")
    );
}

#[test]
fn preview_template_cache_respects_entry_and_byte_caps() {
    let pdf = Arc::new(build_multi_page_text_and_vector_pdf(10));
    let mut session = PdfSession::open(pdf, None).expect("open 10-page PDF");

    for p in 0..8 {
        session
            .compile_preview_page(p)
            .expect("compile_preview_page");
        session
            .build_layer_preview_pdfs(p)
            .expect("build_layer_preview_pdfs");
    }

    let stats = session.cache_entry_stats();
    assert!(
        stats.preview_template_entries
            <= crate::pdf::compiler::DEFAULT_PREVIEW_TEMPLATE_CACHE_CAPACITY,
        "preview_template_cache must cap entries at {}, got {}",
        crate::pdf::compiler::DEFAULT_PREVIEW_TEMPLATE_CACHE_CAPACITY,
        stats.preview_template_entries
    );
    assert!(
        stats.preview_template_bytes
            <= crate::pdf::compiler::DEFAULT_PREVIEW_TEMPLATE_CACHE_MAX_BYTES,
        "preview_template_cache must cap prefix_bytes at {}, got {}",
        crate::pdf::compiler::DEFAULT_PREVIEW_TEMPLATE_CACHE_MAX_BYTES,
        stats.preview_template_bytes
    );

    // Also verify tight byte-budget eviction deterministically.
    session.preview_template_cache =
        crate::pdf::compiler::PreviewTemplateCache::with_limits(8, 256);
    for p in 0..4 {
        session
            .compile_preview_page(p)
            .expect("compile_preview_page under tight byte budget");
    }
    let tight_stats = session.cache_entry_stats();
    assert!(
        tight_stats.preview_template_bytes <= 256,
        "preview_template_cache must never exceed configured byte budget, got {}",
        tight_stats.preview_template_bytes
    );
}

#[test]
fn fork_for_edit_retains_only_dirty_scenes_and_starts_transient_caches_empty() {
    let pdf = Arc::new(build_multi_page_text_and_vector_pdf(6));
    let mut session = PdfSession::open(pdf, None).expect("open 6-page PDF");

    let p0_nodes = session.list_text_nodes(0).expect("list p0");
    let p0_id = p0_nodes[0].id.clone();
    session
        .replace_text(0, &p0_id, "Forked Dirty Page 0".to_string(), 19, None, 100)
        .expect("edit page 0");

    // Populate clean scenes, page_content_cache, and preview_template_cache on other pages.
    for p in 1..5 {
        session.ensure_page_scene(p).expect("ensure clean scene");
        session
            .compile_preview_page(p)
            .expect("compile_preview_page");
    }
    let parent_stats = session.cache_entry_stats();
    assert!(parent_stats.scene_entries >= 5);
    assert!(parent_stats.page_content_entries >= 4);
    assert!(parent_stats.preview_template_entries >= 1);

    let mut forked = session.fork_for_edit();
    let fork_stats = forked.cache_entry_stats();
    assert_eq!(
        fork_stats.scene_entries, 1,
        "fork_for_edit must keep only pinned dirty/promoted scenes"
    );
    assert!(forked.scenes.contains_key(&0));
    assert_eq!(fork_stats.page_content_entries, 0);
    assert_eq!(fork_stats.preview_template_entries, 0);
    assert!(
        forked
            .extract_page_text(0)
            .expect("forked p0 text")
            .contains("Forked Dirty Page 0")
    );
}

#[test]
fn fifty_page_session_stays_within_all_cache_bounds() {
    let pdf = Arc::new(build_multi_page_text_and_vector_pdf(50));
    let mut session = PdfSession::open(pdf, None).expect("open 50-page PDF");

    // Read-only full scan first: must keep caches at 0.
    let all = session
        .extract_all_text_blocks(false)
        .expect("50-page extract_all_text_blocks");
    assert_eq!(all.len(), 50);
    assert_eq!(session.cache_entry_stats().scene_entries, 0);
    assert_eq!(session.cache_entry_stats().page_content_entries, 0);

    // Edit page 0, then walk all 50 pages with ensure_page_scene and compile_preview_page.
    let p0_id = all[0].summary.id.clone();
    session
        .replace_text(0, &p0_id, "Fifty Page Edit".to_string(), 15, None, 100)
        .expect("edit page 0");

    for p in 0..50 {
        session.ensure_page_scene(p).expect("ensure scene");
        if p % 5 == 0 {
            session.compile_preview_page(p).expect("preview");
        }
    }

    let stats = session.cache_entry_stats();
    assert!(
        stats.scene_entries <= DEFAULT_CLEAN_SCENE_CACHE_CAPACITY + 1,
        "50-page scene cache exceeded bound: {}",
        stats.scene_entries
    );
    assert!(
        stats.page_content_entries <= crate::pdf::compiler::DEFAULT_PAGE_CONTENT_CACHE_CAPACITY,
        "50-page content cache exceeded bound: {}",
        stats.page_content_entries
    );
    assert!(
        stats.page_content_bytes <= crate::pdf::compiler::DEFAULT_PAGE_CONTENT_CACHE_MAX_BYTES,
        "50-page content byte cap exceeded: {}",
        stats.page_content_bytes
    );
    assert!(
        stats.preview_template_entries
            <= crate::pdf::compiler::DEFAULT_PREVIEW_TEMPLATE_CACHE_CAPACITY,
        "50-page preview template cache exceeded bound: {}",
        stats.preview_template_entries
    );
    assert!(
        stats.preview_template_bytes
            <= crate::pdf::compiler::DEFAULT_PREVIEW_TEMPLATE_CACHE_MAX_BYTES,
        "50-page preview template byte cap exceeded: {}",
        stats.preview_template_bytes
    );
    assert!(session.scenes.contains_key(&0));
}
