use std::sync::Arc;

use mattar_core::scene::{unsupported_script_in, SceneNode, TextAlignment};
use mattar_core::text::font::FontAtlas;
use mattar_core::text::shaper::PdfTextShaper;
use mattar_core::{AddTextRequest, PdfError, PdfSession, SaveMode};

fn blank_pdf_bytes() -> Vec<u8> {
    let mut out = b"%PDF-1.4\n".to_vec();
    let mut offsets = Vec::new();
    let objects = [
        "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n",
        "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n",
        "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << >> >>\nendobj\n",
    ];
    for obj in objects {
        offsets.push(out.len());
        out.extend_from_slice(obj.as_bytes());
    }
    let xref_offset = out.len();
    out.extend_from_slice(b"xref\n0 4\n0000000000 65535 f \n");
    for off in &offsets {
        out.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
    }
    out.extend_from_slice(
        format!("trailer\n<< /Size 4 /Root 1 0 R >>\nstartxref\n{xref_offset}\n%%EOF\n").as_bytes(),
    );
    out
}

fn pdf_with_simple_text() -> Vec<u8> {
    let content = b"BT /F1 14 Tf 72 700 Td (Hello) Tj ET";
    let mut out = b"%PDF-1.4\n".to_vec();
    let mut offsets = Vec::new();
    let objs = [
        "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n".to_string(),
        "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n".to_string(),
        "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>\nendobj\n".to_string(),
        format!(
            "4 0 obj\n<< /Length {} >>\nstream\n{}\nendstream\nendobj\n",
            content.len(),
            std::str::from_utf8(content).unwrap()
        ),
        "5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n".to_string(),
    ];
    for obj in &objs {
        offsets.push(out.len());
        out.extend_from_slice(obj.as_bytes());
    }
    let xref_offset = out.len();
    out.extend_from_slice(format!("xref\n0 {}\n0000000000 65535 f \n", objs.len() + 1).as_bytes());
    for off in &offsets {
        out.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
    }
    out.extend_from_slice(
        format!(
            "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref_offset}\n%%EOF\n",
            objs.len() + 1
        )
        .as_bytes(),
    );
    out
}

fn pdf_with_partial_type0_and_simple_fonts() -> Vec<u8> {
    let content = b"BT /F1 12 Tf 72 720 Td <000100020003> Tj ET\nBT /F2 12 Tf 72 690 Td (Hi) Tj ET";
    let tounicode = concat!(
        "/CIDInit /ProcSet findresource begin\n",
        "12 dict begin\n",
        "begincmap\n",
        "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n",
        "/CMapName /PartialMap def\n",
        "/CMapType 2 def\n",
        "1 begincodespacerange\n",
        "<0000> <FFFF>\n",
        "endcodespacerange\n",
        "3 beginbfchar\n",
        "<0001> <0041>\n",
        "<0002> <FFFD>\n",
        "<0003> <0000>\n",
        "endbfchar\n",
        "1 beginbfrange\n",
        "<0010> <0010> <D83DDE00>\n",
        "endbfrange\n",
        "endcmap\n",
        "CMapName currentdict /CMap defineresource pop\n",
        "end\nend\n"
    );

    let mut out = b"%PDF-1.4\n".to_vec();
    let mut offsets = Vec::new();
    let objs = [
        "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n".to_string(),
        "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n".to_string(),
        "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R /F2 8 0 R >> >> /Contents 4 0 R >>\nendobj\n".to_string(),
        format!(
            "4 0 obj\n<< /Length {} >>\nstream\n{}\nendstream\nendobj\n",
            content.len(),
            std::str::from_utf8(content).unwrap()
        ),
        "5 0 obj\n<< /Type /Font /Subtype /Type0 /BaseFont /ABCDEF+PartialSans /Encoding /Identity-H /DescendantFonts [6 0 R] /ToUnicode 7 0 R >>\nendobj\n".to_string(),
        "6 0 obj\n<< /Type /Font /Subtype /CIDFontType2 /BaseFont /ABCDEF+PartialSans /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> /DW 500 /W [1 [600] 16 [750]] /FontDescriptor 9 0 R >>\nendobj\n".to_string(),
        format!("7 0 obj\n<< /Length {} >>\nstream\n{}\nendstream\nendobj\n", tounicode.len(), tounicode),
        "8 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /ABCDEF+PartialSimple /FirstChar 72 /LastChar 105 /Widths [600 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 300] /Encoding << /Type /Encoding /Differences [72 /H 105 /i] >> >>\nendobj\n".to_string(),
        "9 0 obj\n<< /Type /FontDescriptor /FontName /ABCDEF+PartialSans /Flags 4 /FontBBox [0 -200 1000 900] /Ascent 900 /Descent -200 /CapHeight 700 /ItalicAngle 0 /StemV 80 >>\nendobj\n".to_string(),
    ];
    for obj in &objs {
        offsets.push(out.len());
        out.extend_from_slice(obj.as_bytes());
    }
    let xref_offset = out.len();
    out.extend_from_slice(format!("xref\n0 {}\n0000000000 65535 f \n", objs.len() + 1).as_bytes());
    for off in &offsets {
        out.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
    }
    out.extend_from_slice(
        format!(
            "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref_offset}\n%%EOF\n",
            objs.len() + 1
        )
        .as_bytes(),
    );
    out
}

#[test]
fn unsupported_script_gates_supplementary_replacement_and_exotic_bmp_scripts() {
    assert_eq!(
        unsupported_script_in("Hello 😀"),
        Some("Supplementary Unicode")
    );
    assert_eq!(
        unsupported_script_in("A\u{10437}B"),
        Some("Supplementary Unicode")
    );
    assert_eq!(
        unsupported_script_in("bad\u{FFFD}text"),
        Some("Unsupported character")
    );
    assert_eq!(unsupported_script_in("Ա"), Some("Armenian"));
    assert_eq!(unsupported_script_in("ა"), Some("Georgian"));
    assert_eq!(unsupported_script_in("ሀ"), Some("Ethiopic"));
    assert_eq!(unsupported_script_in("שלום"), Some("Hebrew"));
    assert_eq!(
        unsupported_script_in("Hello cafe\u{0301} ΑΒΓ Привет!"),
        None
    );
}

#[test]
fn shaper_blocks_supplementary_and_missing_glyphs_without_u16_truncation_or_replacement() {
    let pdf = pdf_with_simple_text();
    let mut session = PdfSession::open(Arc::new(pdf), None).unwrap();
    let scene = session.ensure_page_scene(0).unwrap();
    let base_node = scene
        .root
        .children
        .iter()
        .find_map(|c| match c.as_ref() {
            SceneNode::TextFrame(tf) => Some(tf),
            _ => None,
        })
        .expect("parsed text node");
    let mut atlas = FontAtlas::new(None);

    for (unsupported_text, expect_script_block) in [
        ("Hi 😀", true),
        ("Snowman ☃", false),
        ("Bad \u{FFFD}", true),
    ] {
        assert_eq!(
            unsupported_script_in(unsupported_text).is_some(),
            expect_script_block,
            "unexpected unsupported_script_in result for '{unsupported_text}'"
        );
        let err = session
            .replace_text(
                0,
                &base_node.id,
                unsupported_text.to_string(),
                unsupported_text.chars().count(),
                None,
                1_000,
            )
            .expect_err("session replace_text must reject supplementary, missing glyph, or U+FFFD");
        if expect_script_block {
            assert!(
                matches!(err, PdfError::ReadOnlyScript(_)),
                "expected ReadOnlyScript for '{unsupported_text}', got {err:?}"
            );
        } else {
            assert!(
                matches!(err, PdfError::Unsupported(_)),
                "expected Unsupported for '{unsupported_text}', got {err:?}"
            );
        }

        let mut node = base_node.clone();
        node.text = unsupported_text.to_string();
        if let Some(run) = node.runs.first_mut() {
            run.start_char = 0;
            run.end_char = unsupported_text.chars().count();
        }

        let shaped = PdfTextShaper::shape_frame(&node, &mut atlas, 0, None);
        assert!(
            shaped.has_unsupported_glyphs(),
            "shaped layout must flag unsupported glyphs for '{unsupported_text}'"
        );
        let target_char_idx = unsupported_text.chars().count() - 1;
        let bad_glyph = shaped
            .glyphs
            .iter()
            .find(|g| g.char_index == target_char_idx)
            .expect("target unsupported glyph record present in shaped layout");
        assert!(
            bad_glyph.encoded_bytes.is_empty(),
            "unsupported glyph in '{unsupported_text}' must never carry replacement/truncated encoded_bytes: {:?}",
            bad_glyph.encoded_bytes
        );
        assert!(!bad_glyph.subset_missing);
        assert_eq!(bad_glyph.outline_id, 0);
        if unsupported_text.contains('😀') {
            assert_eq!(
                bad_glyph.char_utf16, 0,
                "supplementary U+1F600 must not undergo u16 truncation to 0xF600"
            );
        }
    }
}

#[test]
fn combining_marks_preserve_zero_advance_shape_save_and_extract_roundtrip() {
    let mut session = PdfSession::open(Arc::new(blank_pdf_bytes()), None).unwrap();
    let added = session
        .add_text_node(AddTextRequest {
            page_index: 0,
            text: "cafe\u{0301}".to_string(),
            x_pt: 72.0,
            y_pt: 120.0,
            width_pt: 240.0,
            font_family: "Helvetica".to_string(),
            font_size_pt: 16.0,
            color_argb: 0xFF111111,
            alignment: TextAlignment::Left,
            bold: false,
            italic: false,
            underline: false,
            strikethrough: false,
            highlight_color_argb: None,
            letter_spacing_pt: 0.0,
            line_spacing_scale: 1.25,
            timestamp_ms: 1_000,
        })
        .expect("adding decomposed Latin + combining mark should succeed");

    let sel_frame = session
        .set_selection(0, &added.node_id, 5, Some((3, 5)))
        .expect("selection over combining cluster succeeds");
    assert!(!sel_frame.display_list_bytes.is_empty());

    let saved = session
        .compile_save(SaveMode::FullOptimize)
        .expect("compiling PDF with combining mark succeeds");
    let mut reloaded = PdfSession::open(Arc::new(saved), None).unwrap();
    let extracted = reloaded.extract_page_text(0).unwrap();
    assert!(
        extracted.contains("cafe\u{0301}"),
        "expected combining mark sequence to round-trip, extracted: {extracted:?}"
    );
}

#[test]
fn partial_font_map_rejects_notdef_replacement_and_unmapped_chars_without_fallback() {
    let pdf = pdf_with_partial_type0_and_simple_fonts();
    let mut session = PdfSession::open(Arc::new(pdf), None).unwrap();
    let scene = session.ensure_page_scene(0).unwrap();
    let text_nodes: Vec<_> = scene
        .root
        .children
        .iter()
        .filter_map(|c| match c.as_ref() {
            SceneNode::TextFrame(tf) => Some(tf),
            _ => None,
        })
        .collect();
    assert_eq!(text_nodes.len(), 2, "expected F1 and F2 text frames");

    // F1 decodes <0001> -> 'A' and skips/rejects U+FFFD and NUL replacement edits.
    let extracted = session.extract_page_text(0).unwrap();
    assert!(extracted.contains('A'));
    assert!(extracted.contains("Hi"));

    let f1_node = text_nodes
        .iter()
        .find(|n| n.runs.iter().any(|r| r.font_key.as_ref() == "F1"))
        .expect("F1 text node");
    let f2_node = text_nodes
        .iter()
        .find(|n| n.runs.iter().any(|r| r.font_key.as_ref() == "F2"))
        .expect("F2 text node");

    for bad in ["A\u{FFFD}", "A😀"] {
        assert!(
            matches!(
                session.replace_text(
                    0,
                    &f1_node.id,
                    bad.to_string(),
                    bad.chars().count(),
                    None,
                    1_000
                ),
                Err(PdfError::ReadOnlyScript(_))
            ),
            "expected ReadOnlyScript when editing F1 with '{bad}'"
        );
    }

    // The simple font's explicitly mapped characters remain editable.
    session
        .replace_text(0, &f2_node.id, "Hi".to_string(), 2, None, 1_001)
        .expect("F2 mapped characters remain editable");
}
