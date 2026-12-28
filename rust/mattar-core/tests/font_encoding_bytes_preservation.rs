//! Regression tests for exact PDF character-code / font preservation across preview and
//! incremental save when extraction has to resolve an unusual or anonymous glyph.
//!
//! Every test builds a self-contained in-memory PDF (one page, one simple font) and asserts on
//! the compiled content-stream operands, so no external corpus is required. The cases covered
//! are:
//!
//! 1. A control/unassigned byte resolved through `/Encoding /Differences` names, with no
//!    `/ToUnicode`.
//! 2. The same, resolved through the embedded font's `post` glyph name via the AGL.
//! 3. An explicit `/ToUnicode` target that is a control code: extraction sanitizes it, while
//!    preview and incremental save still emit the original byte.
//! 4. A legacy `Symbol`/PUA mapping: it resolves to a visible BMP character and its original byte
//!    survives a neighbour edit.
//! 5. An anonymous visible outline: extraction yields one printable character, a two-sided
//!    neighbour edit preserves the original font + byte, and newly typed placeholder occurrences
//!    never reverse-map onto the anonymous code.
//! 6. Deleting a node removes the original byte, and deleting/retyping at the same offset never
//!    resurrects a deleted anonymous source code.

#[path = "support/font_pdf_fixtures.rs"]
mod fixtures;

use fixtures::{
    assert_single_text, build_pdf, decorated_sans, glyph_for_char, is_printable_bmp_placeholder,
    open_session, operand_contains, operand_occurrences, preview_and_incremental, promoted_layout,
    reopened_texts, simple_truetype_pdf, stream_obj, widths_array,
};
use mattar_core::PdfError;

#[test]
fn differences_names_resolve_control_bytes_without_tounicode() {
    let (ttf, _) = decorated_sans(
        &['A', 'B', 'C', 'D', 'E'],
        &[('A', "A"), ('B', "B"), ('C', "C"), ('D', "D"), ('E', "E")],
        None,
        &[],
    );
    let pdf = simple_truetype_pdf(
        "ABCDEF+Inter-Regular",
        32,
        "/Encoding << /Type /Encoding /Differences [1 /A /B /C /D /E] >>",
        None,
        &ttf,
        1,
        5,
        &widths_array(1, 5, 650, &[]),
        b"BT /F1 12 Tf 1 0 0 1 72 700 Tm <010203> Tj ET\n",
    );

    let mut session = open_session(pdf);
    let node_id = assert_single_text(&mut session, 0, "ABC");

    let layout = promoted_layout(&mut session, 0, &node_id);
    for (char_index, byte) in [1u8, 2, 3].into_iter().enumerate() {
        let glyph = glyph_for_char(&layout, char_index);
        assert_eq!(glyph.encoded_bytes, vec![byte]);
        assert_eq!(glyph.font_key.as_ref(), "F1");
        assert_ne!(glyph.outline_id, 0);
    }

    // Two-sided neighbour edit: the middle source byte must survive unchanged.
    session
        .replace_text(0, &node_id, "DBE".into(), 3, None, 100)
        .unwrap();
    let layout = session.get_layout(&node_id).unwrap();
    assert_eq!(glyph_for_char(&layout, 1).encoded_bytes, vec![2]);
    assert_eq!(glyph_for_char(&layout, 1).font_key.as_ref(), "F1");

    let compared = preview_and_incremental(&mut session, 0);
    assert!(operand_contains(&compared.saved_stream, &[2]));
    assert_eq!(
        reopened_texts(compared.saved_pdf, 0),
        vec!["DBE".to_string()]
    );
}

#[test]
fn embedded_post_glyph_name_resolves_control_bytes_without_tounicode() {
    // Custom-only encoding: without /Differences or /ToUnicode the byte can only be resolved via
    // the Symbol cmap -> `post` glyph name -> AGL.
    let (ttf, _) = decorated_sans(
        &['A', 'B', 'C', 'D', 'E'],
        &[('A', "A"), ('B', "B"), ('C', "C"), ('D', "D"), ('E', "E")],
        None,
        &[
            (0xF001, 'A'),
            (0xF002, 'B'),
            (0xF003, 'C'),
            (0xF004, 'D'),
            (0xF005, 'E'),
        ],
    );
    let pdf = simple_truetype_pdf(
        "ABCDEF+Inter-Regular",
        4, // symbolic -> CustomOnly when no BaseEncoding is given
        "/Encoding << /Type /Encoding >>",
        None,
        &ttf,
        1,
        5,
        &widths_array(1, 5, 650, &[]),
        b"BT /F1 12 Tf 1 0 0 1 72 700 Tm <010203> Tj ET\n",
    );

    let mut session = open_session(pdf);
    let node_id = assert_single_text(&mut session, 0, "ABC");

    let layout = promoted_layout(&mut session, 0, &node_id);
    for (char_index, byte) in [1u8, 2, 3].into_iter().enumerate() {
        let glyph = glyph_for_char(&layout, char_index);
        assert_eq!(glyph.encoded_bytes, vec![byte]);
        assert_eq!(glyph.font_key.as_ref(), "F1");
    }

    session
        .replace_text(0, &node_id, "DBE".into(), 3, None, 100)
        .unwrap();
    let layout = session.get_layout(&node_id).unwrap();
    assert_eq!(glyph_for_char(&layout, 1).encoded_bytes, vec![2]);
    assert_eq!(glyph_for_char(&layout, 1).font_key.as_ref(), "F1");

    let compared = preview_and_incremental(&mut session, 0);
    assert!(operand_contains(&compared.saved_stream, &[2]));
    assert_eq!(
        reopened_texts(compared.saved_pdf, 0),
        vec!["DBE".to_string()]
    );
}

#[test]
fn explicit_control_tounicode_is_sanitized_but_byte_survives_neighbor_edit() {
    let (ttf, _) = decorated_sans(
        &['A', 'B', 'C', 'D', 'X', 'Y'],
        &[
            ('A', "A"),
            ('B', "B"),
            ('C', "C"),
            ('D', "D"),
            ('X', "X"),
            ('Y', "Y"),
        ],
        Some(&[
            (0x0001, 'A'),
            (0x0041, 'A'),
            (0x0042, 'B'),
            (0x0043, 'C'),
            (0x0044, 'D'),
            (0x0058, 'X'),
            (0x0059, 'Y'),
        ]),
        &[],
    );
    let to_unicode = concat!(
        "/CIDInit /ProcSet findresource begin\n",
        "12 dict begin begincmap\n",
        "1 begincodespacerange\n<00> <FF>\nendcodespacerange\n",
        "1 beginbfchar\n<01> <0001>\nendbfchar\n",
        "endcmap end end\n",
    );
    let mut content = b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (X".to_vec();
    content.push(0x01);
    content.extend_from_slice(b"Y) Tj ET\n");

    let pdf = simple_truetype_pdf(
        "ABCDEF+Inter-Regular",
        32,
        "/Encoding /WinAnsiEncoding",
        Some(to_unicode),
        &ttf,
        1,
        89,
        &widths_array(1, 89, 650, &[]),
        &content,
    );

    let mut session = open_session(pdf);
    let nodes = session.list_text_nodes(0).unwrap();
    assert_eq!(nodes.len(), 1);
    let text = nodes[0].text.clone();
    assert_eq!(text, "XAY");
    let node_id = nodes[0].id.clone();

    let layout = promoted_layout(&mut session, 0, &node_id);
    assert_eq!(glyph_for_char(&layout, 1).encoded_bytes, vec![1]);
    assert_eq!(glyph_for_char(&layout, 1).font_key.as_ref(), "F1");

    // Two-sided neighbour edit: sanitizing for display must not re-encode the source byte.
    let edited = "AAB".to_string();
    session
        .replace_text(
            0,
            &node_id,
            edited.clone(),
            edited.chars().count(),
            None,
            100,
        )
        .unwrap();
    let layout = session.get_layout(&node_id).unwrap();
    assert_eq!(glyph_for_char(&layout, 1).encoded_bytes, vec![1]);
    assert_eq!(glyph_for_char(&layout, 1).font_key.as_ref(), "F1");

    let compared = preview_and_incremental(&mut session, 0);
    assert!(
        operand_contains(&compared.saved_stream, &[1]),
        "original /ToUnicode byte must still be emitted exactly"
    );
    assert_eq!(reopened_texts(compared.saved_pdf, 0), vec![edited]);
}

#[test]
fn legacy_symbol_pua_mapping_resolves_and_preserves_original_byte() {
    // Unembedded /Symbol with an explicit legacy PUA /ToUnicode target (U+F061, alpha).
    let to_unicode = concat!(
        "/CIDInit /ProcSet findresource begin\n",
        "12 dict begin begincmap\n",
        "1 begincodespacerange\n<00> <FF>\nendcodespacerange\n",
        "1 beginbfchar\n<61> <F061>\nendbfchar\n",
        "endcmap end end\n",
    );
    let content = b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (1a2) Tj ET\n";

    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] \
              /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>"
                .to_vec(),
        ),
        (4, stream_obj("", content)),
        (
            5,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Symbol /ToUnicode 6 0 R >>".to_vec(),
        ),
        (6, stream_obj("", to_unicode.as_bytes())),
    ]);

    let mut session = open_session(pdf);
    let nodes = session.list_text_nodes(0).unwrap();
    assert_eq!(nodes.len(), 1);
    let text = nodes[0].text.clone();
    assert_eq!(text, "1α2");
    let node_id = nodes[0].id.clone();

    let layout = promoted_layout(&mut session, 0, &node_id);
    assert_eq!(glyph_for_char(&layout, 1).encoded_bytes, vec![0x61]);
    assert_eq!(glyph_for_char(&layout, 1).font_key.as_ref(), "F1");

    let edited = "3α4".to_string();
    session
        .replace_text(
            0,
            &node_id,
            edited.clone(),
            edited.chars().count(),
            None,
            100,
        )
        .unwrap();
    let layout = session.get_layout(&node_id).unwrap();
    assert_eq!(glyph_for_char(&layout, 1).encoded_bytes, vec![0x61]);
    assert_eq!(glyph_for_char(&layout, 1).font_key.as_ref(), "F1");

    let compared = preview_and_incremental(&mut session, 0);
    assert!(operand_contains(&compared.saved_stream, &[0x61]));
    assert_eq!(reopened_texts(compared.saved_pdf, 0), vec![edited]);
}

#[test]
fn anonymous_outline_placeholder_preserves_byte_and_never_reverse_maps() {
    // Code 0x81 has a visible outline through the Symbol cmap, but its glyph has no AGL name and
    // the PDF provides no /ToUnicode or /Differences mapping for it.
    let (ttf, _) = decorated_sans(
        &['A', 'B', 'P', 'X', 'Y'],
        &[('A', "A"), ('B', "B"), ('X', "X"), ('Y', "Y")],
        None,
        &[(0x0081, 'P'), (0xF081, 'P')],
    );
    let mut content = b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (X".to_vec();
    content.push(0x81);
    content.extend_from_slice(b"Y) Tj ET\n");

    let pdf = simple_truetype_pdf(
        "ABCDEF+Inter-Regular",
        4,
        "/Encoding << /Type /Encoding /Differences [65 /A /B 88 /X /Y] >>",
        None,
        &ttf,
        0x41,
        0x89,
        &widths_array(0x41, 0x89, 650, &[]),
        &content,
    );

    let mut session = open_session(pdf);
    let nodes = session.list_text_nodes(0).unwrap();
    assert_eq!(nodes.len(), 1);
    let text = nodes[0].text.clone();
    assert_eq!(text.chars().count(), 3, "got {text:?}");
    let placeholder = text.chars().nth(1).unwrap();
    assert_ne!(
        placeholder, '\u{81}',
        "anonymous control byte must be sanitized"
    );
    assert!(
        is_printable_bmp_placeholder(placeholder),
        "anonymous visible outline must yield one printable BMP char, got U+{:04X}",
        placeholder as u32
    );
    let node_id = nodes[0].id.clone();

    let layout = promoted_layout(&mut session, 0, &node_id);
    let middle = glyph_for_char(&layout, 1);
    assert_eq!(middle.encoded_bytes, vec![0x81]);
    assert_eq!(middle.font_key.as_ref(), "F1");
    assert_ne!(
        middle.outline_id, 0,
        "anonymous glyph must keep its outline"
    );

    // Two-sided neighbour edit around the preserved anonymous glyph.
    let edited = format!("A{placeholder}B");
    session
        .replace_text(
            0,
            &node_id,
            edited.clone(),
            edited.chars().count(),
            None,
            100,
        )
        .unwrap();
    let layout = session.get_layout(&node_id).unwrap();
    assert_eq!(glyph_for_char(&layout, 1).encoded_bytes, vec![0x81]);
    assert_eq!(glyph_for_char(&layout, 1).font_key.as_ref(), "F1");

    let compared = preview_and_incremental(&mut session, 0);
    assert_eq!(
        operand_occurrences(&compared.saved_stream, &[0x81]),
        1,
        "only the preserved middle occurrence may emit anonymous byte 0x81"
    );
    assert_eq!(reopened_texts(compared.saved_pdf, 0), vec![edited.clone()]);

    // The neighboring letters also occur in the old draft, but in the opposite order.
    let swapped = format!("B{placeholder}A");
    session
        .replace_text(0, &node_id, swapped, 3, None, 150)
        .unwrap();
    let layout = session.get_layout(&node_id).unwrap();
    assert_eq!(glyph_for_char(&layout, 1).encoded_bytes, [0x81]);

    // A newly typed placeholder must not reverse-map onto the anonymous F1/0x81 glyph. Encoding it
    // in another font is fine; explicitly rejecting the edit is also an acceptable safe outcome.
    let with_new_placeholder = format!("B{placeholder}{placeholder}A");
    match session.replace_text(
        0,
        &node_id,
        with_new_placeholder,
        3, // caret after the newly inserted placeholder
        None,
        200,
    ) {
        Ok(_) => {
            let layout = session.get_layout(&node_id).unwrap();
            assert!(
                glyph_for_char(&layout, 1).encoded_bytes == vec![0x81]
                    && glyph_for_char(&layout, 1).font_key.as_ref() == "F1",
                "the original middle occurrence must stay bound to F1/0x81"
            );
            let inserted = glyph_for_char(&layout, 2);
            assert!(
                !(inserted.font_key.as_ref() == "F1" && inserted.encoded_bytes == vec![0x81]),
                "new placeholder must never reverse-map onto the anonymous F1/0x81 glyph"
            );
            if session.check_text_edit_fidelity(0, &node_id).is_none() {
                let compared = preview_and_incremental(&mut session, 0);
                assert_eq!(operand_occurrences(&compared.saved_stream, &[0x81]), 1);
            } else {
                assert!(matches!(
                    session.compile_preview_page(0),
                    Err(PdfError::Unsupported(_))
                ));
            }
        }
        Err(PdfError::Unsupported(_))
        | Err(PdfError::ReadOnlyScript(_))
        | Err(PdfError::LayoutCollision(_)) => {}
        Err(other) => panic!("unexpected error inserting placeholder: {other:?}"),
    }
}

#[test]
fn deletion_removes_anonymous_byte_after_adjacent_edits() {
    // The neighbour stays fully editable through /ToUnicode, while code 0x81 remains unmapped and
    // resolves to an anonymous visible outline.
    let (ttf, _) = decorated_sans(
        &['A', 'P', 'Q', 'R', 'X', 'Y'],
        &[('P', "P"), ('Q', "Q"), ('R', "R"), ('X', "X"), ('Y', "Y")],
        None,
        &[
            (0x0081, 'A'),
            (0xF050, 'P'),
            (0xF051, 'Q'),
            (0xF052, 'R'),
            (0xF081, 'A'),
        ],
    );
    let to_unicode = concat!(
        "/CIDInit /ProcSet findresource begin\n",
        "12 dict begin begincmap\n",
        "1 begincodespacerange\n<00> <FF>\nendcodespacerange\n",
        "3 beginbfchar\n<50> <0050>\n<51> <0051>\n<52> <0052>\nendbfchar\n",
        "endcmap end end\n",
    );
    // Two independent text objects: an editable neighbour at y=700 and the anonymous glyph at
    // y=650.
    let mut content =
        b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (PQ) Tj ET\nBT /F1 12 Tf 1 0 0 1 72 650 Tm (X".to_vec();
    content.push(0x81);
    content.extend_from_slice(b"Y) Tj ET\n");

    let pdf = simple_truetype_pdf(
        "ABCDEF+Inter-Regular",
        4,
        "/Encoding << /Type /Encoding >>",
        Some(to_unicode),
        &ttf,
        0x40,
        0x90,
        &widths_array(0x40, 0x90, 650, &[]),
        &content,
    );

    let mut session = open_session(pdf);
    let nodes = session.list_text_nodes(0).unwrap();
    assert_eq!(nodes.len(), 2);
    let anonymous_node = nodes
        .iter()
        .find(|node| node.text.chars().count() == 3)
        .expect("anonymous node");
    let placeholder = anonymous_node.text.chars().nth(1).unwrap();
    assert!(is_printable_bmp_placeholder(placeholder));
    let anonymous_id = anonymous_node.id.clone();
    let neighbour_id = nodes
        .iter()
        .find(|node| node.text == "PQ")
        .expect("neighbour node")
        .id
        .clone();

    // Adjacent edit before deletion: append an encodable character.
    session
        .replace_text(0, &neighbour_id, "PQR".into(), 3, None, 100)
        .unwrap();

    session.delete_node(0, &anonymous_id, 200).unwrap();

    // The neighbour keeps being edited after the anonymous node is gone.
    let final_text = "P".to_string();
    session
        .replace_text(0, &neighbour_id, final_text.clone(), 1, None, 300)
        .unwrap();

    let compared = preview_and_incremental(&mut session, 0);
    assert!(
        !operand_contains(&compared.preview_stream, &[0x81]),
        "deleted anonymous byte must be absent from the preview page stream"
    );
    assert!(
        !operand_contains(&compared.saved_stream, &[0x81]),
        "deleted anonymous byte must be absent from the incremental page stream"
    );
    assert_eq!(reopened_texts(compared.saved_pdf, 0), vec![final_text]);
}

#[test]
fn deleting_and_retyping_at_same_offset_never_resurrects_anonymous_code() {
    // Two consecutive anonymous source codes share the same sanitized placeholder.
    let (ttf, _) = decorated_sans(&['A', 'B'], &[], None, &[(0x0081, 'A'), (0x0082, 'B')]);
    let mut content = b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (".to_vec();
    content.extend_from_slice(&[0x81, 0x82]);
    content.extend_from_slice(b") Tj ET\n");

    let pdf = simple_truetype_pdf(
        "ABCDEF+Inter-Regular",
        4,
        "/Encoding << /Type /Encoding >>",
        None,
        &ttf,
        0x81,
        0x82,
        &widths_array(0x81, 0x82, 600, &[]),
        &content,
    );

    let mut session = open_session(pdf);
    let nodes = session.list_text_nodes(0).unwrap();
    assert_eq!(nodes.len(), 1);
    let text = nodes[0].text.clone();
    assert_eq!(text.chars().count(), 2, "got {text:?}");
    let placeholder = text.chars().next().unwrap();
    assert_eq!(
        text.chars().nth(1).unwrap(),
        placeholder,
        "both anonymous codes must sanitize to the same placeholder"
    );
    assert!(is_printable_bmp_placeholder(placeholder));
    let node_id = nodes[0].id.clone();

    let layout = promoted_layout(&mut session, 0, &node_id);
    assert_eq!(glyph_for_char(&layout, 0).encoded_bytes, vec![0x81]);
    assert_eq!(glyph_for_char(&layout, 1).encoded_bytes, vec![0x82]);

    // Delete the first placeholder at caret 0: caret-aware provenance must keep the second token.
    session
        .replace_text(0, &node_id, placeholder.to_string(), 0, None, 100)
        .unwrap();
    let layout = session.get_layout(&node_id).unwrap();
    assert_eq!(layout.glyphs.len(), 1);
    assert_eq!(
        glyph_for_char(&layout, 0).encoded_bytes,
        vec![0x82],
        "caret-aware provenance must preserve the second anonymous token"
    );
    assert_eq!(glyph_for_char(&layout, 0).font_key.as_ref(), "F1");

    let compared = preview_and_incremental(&mut session, 0);
    assert_eq!(operand_occurrences(&compared.saved_stream, &[0x81]), 0);
    assert_eq!(operand_occurrences(&compared.saved_stream, &[0x82]), 1);
    assert_eq!(
        reopened_texts(compared.saved_pdf, 0),
        vec![placeholder.to_string()]
    );

    // Retype a placeholder at the same offset. The new occurrence must not reuse either deleted
    // anonymous code, and the preserved 0x82 token must remain the only anonymous source code.
    let retyped = format!("{placeholder}{placeholder}");
    match session.replace_text(0, &node_id, retyped, 1, None, 200) {
        Ok(_) => {
            let layout = session.get_layout(&node_id).unwrap();
            let inserted = glyph_for_char(&layout, 0);
            assert!(
                !(inserted.font_key.as_ref() == "F1"
                    && (inserted.encoded_bytes == vec![0x81]
                        || inserted.encoded_bytes == vec![0x82])),
                "retyped placeholder must not reuse an anonymous F1 source code"
            );
            let preserved = glyph_for_char(&layout, 1);
            assert_eq!(preserved.encoded_bytes, vec![0x82]);
            assert_eq!(preserved.font_key.as_ref(), "F1");

            let compared = preview_and_incremental(&mut session, 0);
            assert_eq!(
                operand_occurrences(&compared.saved_stream, &[0x81]),
                0,
                "deleted 0x81 must never come back after retype"
            );
            assert_eq!(
                operand_occurrences(&compared.saved_stream, &[0x82]),
                1,
                "the preserved second anonymous token must remain exactly once"
            );
        }
        Err(PdfError::Unsupported(_))
        | Err(PdfError::ReadOnlyScript(_))
        | Err(PdfError::LayoutCollision(_)) => {}
        Err(other) => panic!("unexpected error retyping placeholder: {other:?}"),
    }

    // Delete the retyped/inserted placeholder again at the same offset; the surviving token must
    // still be the original 0x82, never a resurrected 0x81 or a new anonymous code.
    if session.get_layout(&node_id).unwrap().glyphs.len() == 2 {
        session
            .replace_text(0, &node_id, placeholder.to_string(), 0, None, 300)
            .unwrap();
        let layout = session.get_layout(&node_id).unwrap();
        assert_eq!(layout.glyphs.len(), 1);
        assert_eq!(glyph_for_char(&layout, 0).encoded_bytes, vec![0x82]);
        assert_eq!(glyph_for_char(&layout, 0).font_key.as_ref(), "F1");

        let compared = preview_and_incremental(&mut session, 0);
        assert_eq!(operand_occurrences(&compared.saved_stream, &[0x81]), 0);
        assert_eq!(operand_occurrences(&compared.saved_stream, &[0x82]), 1);
        assert_eq!(
            reopened_texts(compared.saved_pdf, 0),
            vec![placeholder.to_string()]
        );
    }
}
