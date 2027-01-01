use std::sync::Arc;

use mattar_core::pdf::cos::PdfDocumentReader;
use mattar_core::text::std14::encode_macroman;
use mattar_core::{PdfError, PdfSession, SaveMode};
use rustybuzz::ttf_parser::Face;

#[path = "support/font_pdf_fixtures.rs"]
mod fixtures;

use fixtures::{
    build_pdf, build_post_v2_table, flate_stream_obj, rewrite_sfnt_tables, stream_obj,
    subset_bundled_sans,
};

/// Builds a minimal SFNT `cmap` table containing ONLY a `(1, 0)` Format 0 MacRoman subtable.
fn build_macroman_only_cmap(mappings: &[(u8, u16)]) -> Vec<u8> {
    let mut subtable = vec![0u8; 262];
    subtable[0..2].copy_from_slice(&0u16.to_be_bytes()); // format 0
    subtable[2..4].copy_from_slice(&262u16.to_be_bytes()); // length
    subtable[4..6].copy_from_slice(&0u16.to_be_bytes()); // language
    for &(mac_byte, gid) in mappings {
        subtable[6 + mac_byte as usize] = u8::try_from(gid).expect("gid fits u8");
    }

    let mut cmap = Vec::with_capacity(4 + 8 + subtable.len());
    cmap.extend_from_slice(&0u16.to_be_bytes()); // version
    cmap.extend_from_slice(&1u16.to_be_bytes()); // numTables = 1
    cmap.extend_from_slice(&1u16.to_be_bytes()); // platformID = 1 (Macintosh)
    cmap.extend_from_slice(&0u16.to_be_bytes()); // encodingID = 0 (Roman)
    cmap.extend_from_slice(&12u32.to_be_bytes()); // offset
    cmap.extend_from_slice(&subtable);
    cmap
}

/// Builds a minimal bare CFF 1.0 CID-keyed (`CIDFontType0C`) stream for `.notdef` + `cids`.
fn build_bare_cid_cff(cids: &[u16]) -> Vec<u8> {
    fn encode_cff_int(v: i32) -> Vec<u8> {
        if (-107..=107).contains(&v) {
            vec![(v + 139) as u8]
        } else if (108..=1131).contains(&v) {
            let n = v - 108;
            vec![((n >> 8) + 247) as u8, (n & 0xFF) as u8]
        } else if (-1131..=-108).contains(&v) {
            let n = -v - 108;
            vec![((n >> 8) + 251) as u8, (n & 0xFF) as u8]
        } else {
            let mut b = vec![29u8];
            b.extend_from_slice(&v.to_be_bytes());
            b
        }
    }
    fn build_index(items: &[&[u8]]) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(&(items.len() as u16).to_be_bytes());
        if items.is_empty() {
            return out;
        }
        out.push(2); // offSize = 2
        let mut off = 1u16;
        out.extend_from_slice(&off.to_be_bytes());
        for item in items {
            off += item.len() as u16;
            out.extend_from_slice(&off.to_be_bytes());
        }
        for item in items {
            out.extend_from_slice(item);
        }
        out
    }
    fn encode_i32_5(value: i32) -> Vec<u8> {
        let mut bytes = vec![29];
        bytes.extend_from_slice(&value.to_be_bytes());
        bytes
    }

    let header = [1u8, 0, 4, 2];
    let name_idx = build_index(&[b"TestCIDCFF"]);
    // Strings: SID 391 = "Adobe", SID 392 = "Identity"
    let string_idx = build_index(&[b"Adobe", b"Identity"]);
    let gsubr_idx = build_index(&[]);

    // Minimal valid Type 2 charstrings: draw a 500x700 box + endchar (14)
    // rmoveto(21): 0 0 21, hlineto(6): 500 6, vlineto(7): 700 7, hlineto(6): -500 6, endchar(14)
    let mut box_cs = Vec::new();
    box_cs.extend_from_slice(&encode_cff_int(50));
    box_cs.extend_from_slice(&encode_cff_int(0));
    box_cs.push(21); // rmoveto
    box_cs.extend_from_slice(&encode_cff_int(450));
    box_cs.push(6); // hlineto
    box_cs.extend_from_slice(&encode_cff_int(700));
    box_cs.push(7); // vlineto
    box_cs.extend_from_slice(&encode_cff_int(-450));
    box_cs.push(6); // hlineto
    box_cs.push(14); // endchar

    let notdef_cs = box_cs.clone();
    let mut cs_items: Vec<&[u8]> = vec![&notdef_cs];
    for _ in cids {
        cs_items.push(&box_cs);
    }
    let charstrings_idx = build_index(&cs_items);

    // Format 0 CID charset: 1 byte format (0) + 2 bytes per CID
    let mut charset = vec![0u8];
    for &cid in cids {
        charset.extend_from_slice(&cid.to_be_bytes());
    }

    // FDArray with 1 FontDict containing Private offset (dummy 2-byte Private dict)
    let private_dict = [0x8Bu8, 20]; // defaultWidthX = 0? Actually 139->0; let's use empty or 500 defaultWidthX
    let fd_array_placeholder = {
        let mut fd = Vec::new();
        fd.extend_from_slice(&encode_cff_int(private_dict.len() as i32));
        fd.extend_from_slice(&encode_i32_5(0));
        fd.push(18); // Private
        build_index(&[&fd])
    };
    // FDSelect Format 3: 1 range [0 .. 1+cids.len()) -> fd 0
    let mut fd_select = vec![3u8];
    fd_select.extend_from_slice(&1u16.to_be_bytes()); // nRanges
    fd_select.extend_from_slice(&0u16.to_be_bytes()); // first glyph
    fd_select.push(0); // fd index
    fd_select.extend_from_slice(&((1 + cids.len()) as u16).to_be_bytes()); // sentinel

    // Compute exact Top DICT size by doing 2-pass offset stabilization
    let build_top_dict =
        |charset_off: usize, charstrings_off: usize, fdarray_off: usize, fdselect_off: usize| {
            let mut td = Vec::new();
            // ROS: 391 392 0 (12 30)
            td.extend_from_slice(&encode_cff_int(391));
            td.extend_from_slice(&encode_cff_int(392));
            td.extend_from_slice(&encode_cff_int(0));
            td.extend_from_slice(&[12, 30]);
            // charset (15)
            td.extend_from_slice(&encode_cff_int(charset_off as i32));
            td.push(15);
            // CharStrings (17)
            td.extend_from_slice(&encode_cff_int(charstrings_off as i32));
            td.push(17);
            // FDArray (12 36)
            td.extend_from_slice(&encode_cff_int(fdarray_off as i32));
            td.extend_from_slice(&[12, 36]);
            // FDSelect (12 37)
            td.extend_from_slice(&encode_cff_int(fdselect_off as i32));
            td.extend_from_slice(&[12, 37]);
            td
        };

    // Pass 1: use large 5-byte int placeholders so size stays fixed!
    let td_dummy = build_top_dict(100_000, 100_000, 100_000, 100_000);
    let top_idx_dummy = build_index(&[&td_dummy]);
    let base =
        header.len() + name_idx.len() + top_idx_dummy.len() + string_idx.len() + gsubr_idx.len();
    let charset_off = base;
    let fdselect_off = charset_off + charset.len();
    let charstrings_off = fdselect_off + fd_select.len();
    let fdarray_off = charstrings_off + charstrings_idx.len();
    let private_off = fdarray_off + fd_array_placeholder.len();

    // Update FDArray with exact private_off
    let mut fd = Vec::new();
    fd.extend_from_slice(&encode_cff_int(private_dict.len() as i32));
    fd.extend_from_slice(&encode_i32_5(private_off as i32));
    fd.push(18);
    let fd_array = build_index(&[&fd]);

    // Encode Top DICT with 5-byte integers (tag 29) so length == td_dummy.len()
    let mut td = Vec::new();
    td.extend_from_slice(&encode_cff_int(391));
    td.extend_from_slice(&encode_cff_int(392));
    td.extend_from_slice(&encode_cff_int(0));
    td.extend_from_slice(&[12, 30]);
    td.extend_from_slice(&encode_i32_5(charset_off as i32));
    td.push(15);
    td.extend_from_slice(&encode_i32_5(charstrings_off as i32));
    td.push(17);
    td.extend_from_slice(&encode_i32_5(fdarray_off as i32));
    td.extend_from_slice(&[12, 36]);
    td.extend_from_slice(&encode_i32_5(fdselect_off as i32));
    td.extend_from_slice(&[12, 37]);
    let top_idx = build_index(&[&td]);
    assert_eq!(top_idx.len(), top_idx_dummy.len());

    let mut out = Vec::new();
    out.extend_from_slice(&header);
    out.extend_from_slice(&name_idx);
    out.extend_from_slice(&top_idx);
    out.extend_from_slice(&string_idx);
    out.extend_from_slice(&gsubr_idx);
    out.extend_from_slice(&charset);
    out.extend_from_slice(&fd_select);
    out.extend_from_slice(&charstrings_idx);
    out.extend_from_slice(&fd_array);
    out.extend_from_slice(&private_dict);
    out
}

fn page_stream_text(pdf: &[u8], page_idx: usize) -> String {
    let reader = PdfDocumentReader::parse(pdf).expect("parse PDF");
    let slice = reader.pdf_slice(pdf);
    let page = reader.page(slice, page_idx).expect("page");
    let raw = reader.read_page_content_bytes(slice, page).expect("stream");
    String::from_utf8_lossy(&raw).into_owned()
}

#[test]
fn simple_truetype_winansi_with_unicode_cmap_allows_present_and_rejects_absent() {
    // Subset TTF containing A, B, C, Ł (so Ł is in the TTF program, while Z is absent).
    let (ttf, _) = subset_bundled_sans(&[' ', 'A', 'B', 'C', 'Ł']);
    let mut widths = vec![0i32; 91 - 32 + 1];
    widths[0] = 260; // ' ' (32)
    widths[65 - 32] = 650; // A
    widths[66 - 32] = 650; // B
    widths[67 - 32] = 650; // C
    // Z (90) remains 0 (absent from subset)
    let widths_str = widths
        .iter()
        .map(|w| w.to_string())
        .collect::<Vec<_>>()
        .join(" ");

    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (AB) Tj ET\n")),
        (
            5,
            format!(
                "<< /Type /Font /Subtype /TrueType /BaseFont /ABCDEF+Inter-Regular /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 90 /Widths [{widths_str}] /FontDescriptor 6 0 R >>"
            )
            .into_bytes(),
        ),
        (
            6,
            b"<< /Type /FontDescriptor /FontName /ABCDEF+Inter-Regular /Flags 32 /FontBBox [-100 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /ItalicAngle 0 /StemV 80 /FontFile2 7 0 R >>".to_vec(),
        ),
        (7, flate_stream_obj(&format!("/Length1 {}", ttf.len()), &ttf)),
    ]);

    // 1. Inserting 'C' (in WinAnsi + Widths + Unicode cmap) succeeds without companion font
    let mut session = PdfSession::open(Arc::new(pdf.clone()), None).unwrap();
    let nid = session.list_text_nodes(0).unwrap()[0].id.clone();
    session
        .replace_text(0, &nid, "ABC".into(), 3, None, 100)
        .unwrap();
    let layout = session.get_layout(&nid).unwrap();
    assert!(
        layout
            .glyphs
            .iter()
            .all(|g| !g.subset_missing && g.outline_id != 0),
        "Present characters in simple TT subset must encode natively without subset_missing"
    );
    assert_eq!(session.check_text_edit_fidelity(0, &nid), None);
    let preview = session.compile_preview_page(0).unwrap();
    let saved = session.compile_save(SaveMode::Incremental).unwrap();
    assert_eq!(
        page_stream_text(&preview.pdf_bytes, preview.page_index),
        page_stream_text(&saved, 0),
        "Preview and incremental save streams must match identically"
    );
    let mut reopened = PdfSession::open(Arc::new(saved), None).unwrap();
    assert_eq!(reopened.list_text_nodes(0).unwrap()[0].text, "ABC");

    // 2. Inserting 'Z' (absent from subset TTF and Widths) fails fidelity without emitting .notdef
    let mut session_bad = PdfSession::open(Arc::new(pdf.clone()), None).unwrap();
    let nid_bad = session_bad.list_text_nodes(0).unwrap()[0].id.clone();
    session_bad
        .replace_text(0, &nid_bad, "ABZ".into(), 3, None, 100)
        .unwrap();
    let reason = session_bad
        .check_text_edit_fidelity(0, &nid_bad)
        .expect("Z must fail fidelity");
    assert!(
        reason.contains("The original font cannot encode 'Z'"),
        "got {reason}"
    );
    assert!(matches!(
        session_bad.compile_preview_page(0),
        Err(PdfError::Unsupported(_))
    ));

    // 3. Inserting 'Ł' (not in WinAnsi, YET present in the embedded simple TrueType program)
    // extends via same-font companion subsetting (MattarExact_...)!
    let mut session_ext = PdfSession::open(Arc::new(pdf), None).unwrap();
    let nid_ext = session_ext.list_text_nodes(0).unwrap()[0].id.clone();
    session_ext
        .replace_text(0, &nid_ext, "ABŁ".into(), 3, None, 100)
        .unwrap();
    assert_eq!(session_ext.check_text_edit_fidelity(0, &nid_ext), None);
    let ext_layout = session_ext.get_layout(&nid_ext).unwrap();
    let lslash = ext_layout.glyphs.last().unwrap();
    assert!(lslash.font_key.starts_with("MattarExact_"));
    assert_ne!(lslash.outline_id, 0);
    let ext_preview = session_ext.compile_preview_page(0).unwrap();
    let ext_saved = session_ext.compile_save(SaveMode::Incremental).unwrap();
    assert_eq!(
        page_stream_text(&ext_preview.pdf_bytes, ext_preview.page_index),
        page_stream_text(&ext_saved, 0)
    );
    let mut reopened_ext = PdfSession::open(Arc::new(ext_saved), None).unwrap();
    assert_eq!(reopened_ext.list_text_nodes(0).unwrap()[0].text, "ABŁ");
}

#[test]
fn simple_truetype_stripped_unicode_cmap_resolves_via_macroman_and_post_v2() {
    // Variant A: Simple TrueType WinAnsi subset with ONLY (1,0) MacRoman cmap (no (3,1) cmap!)
    let (base_ttf, gids) = subset_bundled_sans(&['A', 'B', 'C', 'é']);
    let mac_cmap = build_macroman_only_cmap(&[
        (encode_macroman('A').unwrap(), gids[&'A']),
        (encode_macroman('B').unwrap(), gids[&'B']),
        (encode_macroman('C').unwrap(), gids[&'C']),
        (encode_macroman('é').unwrap(), gids[&'é']),
    ]);
    let ttf_mac_only = rewrite_sfnt_tables(&base_ttf, &[], &[(*b"cmap", mac_cmap)]);

    let mut widths = vec![0i32; 234 - 65 + 1];
    widths[0] = 650; // A (65)
    widths[66 - 65] = 650; // B
    widths[67 - 65] = 650; // C
    widths[233 - 65] = 560; // é in WinAnsi (0xE9 = 233)
    let widths_str = widths
        .iter()
        .map(|w| w.to_string())
        .collect::<Vec<_>>()
        .join(" ");

    let pdf_mac = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (AB) Tj ET\n")),
        (
            5,
            format!(
                "<< /Type /Font /Subtype /TrueType /BaseFont /ABCDEF+Inter-Regular /Encoding /WinAnsiEncoding /FirstChar 65 /LastChar 233 /Widths [{widths_str}] /FontDescriptor 6 0 R >>"
            )
            .into_bytes(),
        ),
        (
            6,
            b"<< /Type /FontDescriptor /FontName /ABCDEF+Inter-Regular /Flags 32 /FontBBox [-100 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /ItalicAngle 0 /StemV 80 /FontFile2 7 0 R >>".to_vec(),
        ),
        (7, flate_stream_obj(&format!("/Length1 {}", ttf_mac_only.len()), &ttf_mac_only)),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf_mac), None).unwrap();
    let nid = session.list_text_nodes(0).unwrap()[0].id.clone();
    session
        .replace_text(0, &nid, "ABCé".into(), 4, None, 100)
        .unwrap();
    let layout = session.get_layout(&nid).unwrap();
    assert!(
        layout
            .glyphs
            .iter()
            .all(|g| !g.subset_missing && g.outline_id != 0),
        "Stripped (3,1) cmap with (1,0) MacRoman cmap must resolve 'C' and 'é' natively with live outlines"
    );
    assert_eq!(session.check_text_edit_fidelity(0, &nid), None);
    let saved = session.compile_save(SaveMode::Incremental).unwrap();
    let mut reopened = PdfSession::open(Arc::new(saved), None).unwrap();
    assert_eq!(reopened.list_text_nodes(0).unwrap()[0].text, "ABCé");

    // Variant B: Simple TrueType with NO cmap at all, only post v2.0 + custom /Differences + /ToUnicode
    let num_glyphs = Face::parse(&base_ttf, 0).unwrap().number_of_glyphs();
    let post_v2 = build_post_v2_table(
        num_glyphs,
        &[
            (gids[&'A'], "A"),
            (gids[&'B'], "B"),
            (gids[&'C'], "C"),
            (gids[&'é'], "eacute"),
        ],
    );
    let ttf_no_cmap = rewrite_sfnt_tables(&base_ttf, &[b"cmap"], &[(*b"post", post_v2)]);
    let tounicode = concat!(
        "/CIDInit /ProcSet findresource begin\n",
        "12 dict begin begincmap\n",
        "1 begincodespacerange\n<00> <FF>\nendcodespacerange\n",
        "4 beginbfchar\n",
        "<01> <0041>\n",
        "<02> <0042>\n",
        "<03> <0043>\n",
        "<04> <00E9>\n",
        "endbfchar\n",
        "endcmap end end\n",
    );
    let pdf_post = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", b"BT /F1 12 Tf 1 0 0 1 72 700 Tm <0102> Tj ET\n")),
        (
            5,
            b"<< /Type /Font /Subtype /TrueType /BaseFont /ABCDEF+Inter-Regular /Encoding << /Type /Encoding /Differences [1 /A /B /C /eacute] >> /ToUnicode 8 0 R /FirstChar 1 /LastChar 4 /Widths [650 650 650 560] /FontDescriptor 6 0 R >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /FontDescriptor /FontName /ABCDEF+Inter-Regular /Flags 4 /FontBBox [-100 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /ItalicAngle 0 /StemV 80 /FontFile2 7 0 R >>".to_vec(),
        ),
        (7, flate_stream_obj(&format!("/Length1 {}", ttf_no_cmap.len()), &ttf_no_cmap)),
        (8, stream_obj("", tounicode.as_bytes())),
    ]);

    let mut session_post = PdfSession::open(Arc::new(pdf_post), None).unwrap();
    let nid_post = session_post.list_text_nodes(0).unwrap()[0].id.clone();
    assert_eq!(session_post.list_text_nodes(0).unwrap()[0].text, "AB");
    session_post
        .replace_text(0, &nid_post, "ABCé".into(), 4, None, 100)
        .unwrap();
    let layout_post = session_post.get_layout(&nid_post).unwrap();
    assert!(
        layout_post
            .glyphs
            .iter()
            .all(|g| !g.subset_missing && g.outline_id != 0),
        "post v2.0 + /Differences + /ToUnicode must resolve natively without Unicode cmap"
    );
    assert_eq!(layout_post.glyphs[2].encoded_bytes, vec![3]);
    assert_eq!(layout_post.glyphs[3].encoded_bytes, vec![4]);
    assert_eq!(session_post.check_text_edit_fidelity(0, &nid_post), None);
    let saved_post = session_post.compile_save(SaveMode::Incremental).unwrap();
    let mut reopened_post = PdfSession::open(Arc::new(saved_post), None).unwrap();
    assert_eq!(reopened_post.list_text_nodes(0).unwrap()[0].text, "ABCé");
}

#[test]
fn type0_cid_cff_fontfile3_reuses_existing_and_filters_ligature_and_notdef() {
    // Bare CFF CIDFontType0C with CIDs 10 ('A'), 11 ('B'), 12 ('C'), 13 ("fi" ligature).
    // ToUnicode also includes a bogus <0000> <0041> (.notdef) BEFORE <000A> <0041>,
    // and <000D> <00660069> ("fi" ligature).
    let cff = build_bare_cid_cff(&[10, 11, 12, 13]);
    let tounicode = concat!(
        "/CIDInit /ProcSet findresource begin\n",
        "12 dict begin begincmap\n",
        "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n",
        "5 beginbfchar\n",
        "<0000> <0041>\n",
        "<000A> <0041>\n",
        "<000B> <0042>\n",
        "<000C> <0043>\n",
        "<000D> <00660069>\n",
        "endbfchar\n",
        "endcmap end end\n",
    );

    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", b"BT /F1 12 Tf 1 0 0 1 72 700 Tm <000D000A000B> Tj ET\n")),
        (
            5,
            b"<< /Type /Font /Subtype /Type0 /BaseFont /ABCDEF+TestCIDCFF /Encoding /Identity-H /DescendantFonts [6 0 R] /ToUnicode 7 0 R >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /Font /Subtype /CIDFontType0 /BaseFont /ABCDEF+TestCIDCFF /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> /DW 500 /W [10 [550 550 550 600]] /FontDescriptor 8 0 R >>".to_vec(),
        ),
        (7, stream_obj("", tounicode.as_bytes())),
        (
            8,
            b"<< /Type /FontDescriptor /FontName /ABCDEF+TestCIDCFF /Flags 4 /FontBBox [0 0 1000 1000] /Ascent 800 /Descent -200 /CapHeight 700 /ItalicAngle 0 /StemV 80 /FontFile3 9 0 R >>".to_vec(),
        ),
        (9, flate_stream_obj("/Subtype /CIDFontType0C", &cff)),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf.clone()), None).unwrap();
    let nodes = session.list_text_nodes(0).unwrap();
    assert_eq!(nodes[0].text, "fiAB");
    let nid = nodes[0].id.clone();

    // Reverse ToUnicode must prefer valid CID 10 (<000A>) over .notdef CID 0 (<0000>),
    // and inserting existing 'C' (<000C>) must succeed natively.
    session
        .replace_text(0, &nid, "fiABC".into(), 5, None, 100)
        .unwrap();
    let layout = session.get_layout(&nid).unwrap();
    assert_eq!(layout.glyphs[0].encoded_bytes, [0, 13]);
    assert_ne!(layout.glyphs[0].outline_id, 0);
    assert!(layout.glyphs[1].encoded_bytes.is_empty());
    let c_glyph = layout.glyphs.last().unwrap();
    assert_eq!(c_glyph.encoded_bytes, vec![0x00, 0x0C]);
    assert!(!c_glyph.subset_missing);
    assert_ne!(c_glyph.outline_id, 0);
    // Note: pre-existing 'f'/'i' from untouched "fi" ligature are untouched prefix chars,
    // so check_text_edit_fidelity must NOT block the edit to 'C'!
    assert_eq!(session.check_text_edit_fidelity(0, &nid), None);
    let preview = session.compile_preview_page(0).unwrap();
    let saved = session.compile_save(SaveMode::Incremental).unwrap();
    assert_eq!(
        page_stream_text(&preview.pdf_bytes, preview.page_index),
        page_stream_text(&saved, 0)
    );

    // Inserting genuinely absent 'Z' must fail fidelity cleanly without emitting .notdef.
    let mut session_bad = PdfSession::open(Arc::new(pdf), None).unwrap();
    let nid_bad = session_bad.list_text_nodes(0).unwrap()[0].id.clone();
    session_bad
        .replace_text(0, &nid_bad, "fiABZ".into(), 5, None, 100)
        .unwrap();
    let reason = session_bad
        .check_text_edit_fidelity(0, &nid_bad)
        .expect("Z must fail");
    assert!(
        reason.contains("The original font cannot encode 'Z'"),
        "got {reason}"
    );
    assert!(matches!(
        session_bad.compile_preview_page(0),
        Err(PdfError::Unsupported(_))
    ));
}

#[test]
fn composite_encoding_keeps_raw_codes_separate_from_cids() {
    let cff = build_bare_cid_cff(&[10, 11, 12]);
    let encoding = b"2 begincodespacerange <00> <7F> <8000> <80FF> endcodespacerange
                     3 begincidchar <807F> 10 <41> 11 <42> 12 endcidchar";
    let unicode = b"3 beginbfchar <807F> <007F> <41> <0041> <42> <0042> endbfchar";
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (3, b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec()),
        (4, stream_obj("", b"BT /F1 12 Tf 1 0 0 1 72 700 Tm <41807F42> Tj ET")),
        (5, b"<< /Type /Font /Subtype /Type0 /BaseFont /Fixture /Encoding 10 0 R /DescendantFonts [6 0 R] /ToUnicode 7 0 R >>".to_vec()),
        (6, b"<< /Type /Font /Subtype /CIDFontType0 /BaseFont /Fixture /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> /W [10 [710 550 550]] /FontDescriptor 8 0 R >>".to_vec()),
        (7, stream_obj("", unicode)),
        (8, b"<< /Type /FontDescriptor /FontName /Fixture /Flags 4 /FontBBox [0 0 1000 1000] /Ascent 800 /Descent -200 /FontFile3 9 0 R >>".to_vec()),
        (9, flate_stream_obj("/Subtype /CIDFontType0C", &cff)),
        (10, stream_obj("/Type /CMap", encoding)),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).unwrap();
    let node = session.list_text_nodes(0).unwrap().remove(0);
    let display: Vec<_> = node.text.chars().collect();
    assert_eq!(display.len(), 3);
    assert_eq!((display[0], display[2]), ('A', 'B'));
    let placeholder = display[1];
    let scene = session.ensure_page_scene(0).unwrap();
    let token = &scene.find_text_node(&node.id).unwrap().original_tokens[1];
    assert_eq!(token.raw_bytes, [0x80, 0x7F]);
    assert_eq!(token.raw_code, 0x807F);
    assert_eq!(token.pdf_width_1000, 710.0);
    assert!(
        !placeholder.is_whitespace() && !placeholder.is_control(),
        "display={display:?}, token={token:?}"
    );

    session
        .replace_text(0, &node.id, format!("BB{placeholder}A"), 4, None, 10)
        .unwrap();
    let layout = session.get_layout(&node.id).unwrap();
    let preserved = &layout.glyphs[2];
    assert_eq!(preserved.font_key.as_ref(), "F1");
    assert_eq!(preserved.encoded_bytes, [0x80, 0x7F]);
    assert_ne!(preserved.outline_id, 0);

    let preview = session.compile_preview_page(0).unwrap();
    let saved = session.compile_save(SaveMode::Incremental).unwrap();
    let saved_stream = page_stream_text(&saved, 0);
    assert_eq!(
        page_stream_text(&preview.pdf_bytes, preview.page_index),
        saved_stream
    );
    assert!(saved_stream.contains("807F"));
}

#[test]
fn type0_truetype_stripped_os2_and_missing_space_allows_spaces_and_companion_subset() {
    // Embedded TrueType subset containing A, B, Ł (NO space glyph!) with OS/2 table stripped!
    let (base_ttf, gids) = subset_bundled_sans(&['A', 'B', 'Ł']);
    let ttf_no_os2 = rewrite_sfnt_tables(&base_ttf, &[b"OS/2"], &[]);
    assert!(Face::parse(&ttf_no_os2, 0).unwrap().permissions().is_none());

    let gid_a = gids[&'A'];
    let gid_b = gids[&'B'];
    let tounicode = format!(
        "/CIDInit /ProcSet findresource begin\n\
         12 dict begin begincmap\n\
         1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n\
         3 beginbfchar\n\
         <0000> <0020>\n\
         <{gid_a:04X}> <0041>\n\
         <{gid_b:04X}> <0042>\n\
         endbfchar\n\
         endcmap end end\n"
    );

    let stream = format!("BT /F1 12 Tf 1 0 0 1 72 700 Tm <{gid_a:04X}{gid_b:04X}> Tj ET\n");
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (4, stream_obj("", stream.as_bytes())),
        (
            5,
            b"<< /Type /Font /Subtype /Type0 /BaseFont /ABCDEF+Inter-Regular /Encoding /Identity-H /DescendantFonts [6 0 R] /ToUnicode 7 0 R >>".to_vec(),
        ),
        (
            6,
            format!(
                "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /ABCDEF+Inter-Regular /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> /DW 750 /W [{gid_a} [650] {gid_b} [650]] /CIDToGIDMap /Identity /FontDescriptor 8 0 R >>"
            )
            .into_bytes(),
        ),
        (7, stream_obj("", tounicode.as_bytes())),
        (
            8,
            b"<< /Type /FontDescriptor /FontName /ABCDEF+Inter-Regular /Flags 4 /FontBBox [-100 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /ItalicAngle 0 /StemV 80 /FontFile2 9 0 R >>".to_vec(),
        ),
        (9, flate_stream_obj(&format!("/Length1 {}", ttf_no_os2.len()), &ttf_no_os2)),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).unwrap();
    let nid = session.list_text_nodes(0).unwrap()[0].id.clone();
    // Insert space (not in subset; <0000> -> space must be rejected as .notdef) + 'Ł' (not in ToUnicode,
    // present in OS/2-stripped embedded TTF!)
    session
        .replace_text(0, &nid, "A BŁ".into(), 4, None, 100)
        .unwrap();

    let layout = session.get_layout(&nid).unwrap();
    assert!(!layout.glyphs[1].subset_missing);
    assert!(
        layout.glyphs[1].encoded_bytes.is_empty(),
        "Missing space glyph must emit pure TJ spacing instead of <0000> .notdef"
    );
    assert!(layout.glyphs[3].font_key.starts_with("MattarExact_"));
    assert_ne!(layout.glyphs[3].outline_id, 0);
    assert_eq!(session.check_text_edit_fidelity(0, &nid), None);

    let preview = session.compile_preview_page(0).unwrap();
    let saved = session.compile_save(SaveMode::Incremental).unwrap();
    let preview_stream = page_stream_text(&preview.pdf_bytes, preview.page_index);
    let saved_stream = page_stream_text(&saved, 0);
    assert_eq!(preview_stream, saved_stream);
    assert!(
        !saved_stream.contains("<0000>"),
        "Must never emit .notdef <0000>"
    );

    let mut reopened = PdfSession::open(Arc::new(saved), None).unwrap();
    assert_eq!(reopened.list_text_nodes(0).unwrap()[0].text, "A BŁ");
}

#[test]
fn unembedded_std14_fonts_respect_pdf_encodings_without_tripping_subset_missing() {
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R /F2 6 0 R /F3 7 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (
            4,
            stream_obj(
                "",
                b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (Win) Tj 1 0 0 1 72 670 Tm /F2 12 Tf (Mac) Tj 1 0 0 1 72 640 Tm /F3 12 Tf (Std) Tj ET\n",
            ),
        ),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>".to_vec()),
        (6, b"<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman /Encoding /MacRomanEncoding >>".to_vec()),
        (7, b"<< /Type /Font /Subtype /Type1 /BaseFont /Courier /Encoding /StandardEncoding >>".to_vec()),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).unwrap();
    let nodes = session.list_text_nodes(0).unwrap();
    assert_eq!(nodes.len(), 3);

    // WinAnsi Euro (0x80), MacRoman 'é' (0x8E), StandardEncoding '—' (0xD0)
    session
        .replace_text(0, &nodes[0].id, "Win €".into(), 5, None, 100)
        .unwrap();
    session
        .replace_text(0, &nodes[1].id, "Mac é".into(), 5, None, 200)
        .unwrap();
    session
        .replace_text(0, &nodes[2].id, "Std —".into(), 5, None, 300)
        .unwrap();

    for n in &nodes {
        assert_eq!(session.check_text_edit_fidelity(0, &n.id), None);
        let l = session.get_layout(&n.id).unwrap();
        assert!(l.glyphs.iter().all(|g| !g.subset_missing));
    }
    let l_mac = session.get_layout(&nodes[1].id).unwrap();
    assert_eq!(l_mac.glyphs.last().unwrap().encoded_bytes, vec![0x8E]);
    let l_std = session.get_layout(&nodes[2].id).unwrap();
    assert_eq!(l_std.glyphs.last().unwrap().encoded_bytes, vec![0xD0]);

    let preview = session.compile_preview_page(0).unwrap();
    let saved = session.compile_save(SaveMode::Incremental).unwrap();
    assert_eq!(
        page_stream_text(&preview.pdf_bytes, preview.page_index),
        page_stream_text(&saved, 0)
    );
    let mut reopened = PdfSession::open(Arc::new(saved), None).unwrap();
    let after = reopened.list_text_nodes(0).unwrap();
    assert_eq!(after[0].text, "Win €");
    assert_eq!(after[1].text, "Mac é");
    assert_eq!(after[2].text, "Std —");
}

#[test]
fn scoped_fidelity_gating_ignores_untouched_nodes_and_untouched_glyphs() {
    // Node 1 uses /F1 (Type0 subset with "fi" ligature <000D> and no separate 'f'/'i')
    // Node 2 uses /F2 (Helvetica)
    let cff = build_bare_cid_cff(&[10, 11, 13]);
    let tounicode = concat!(
        "/CIDInit /ProcSet findresource begin\n",
        "12 dict begin begincmap\n",
        "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n",
        "3 beginbfchar\n",
        "<000A> <0041>\n",
        "<000B> <0042>\n",
        "<000D> <00660069>\n",
        "endbfchar\n",
        "endcmap end end\n",
    );
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R /F2 9 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (
            4,
            stream_obj(
                "",
                b"BT /F1 12 Tf 1 0 0 1 72 700 Tm <000D000A> Tj 1 0 0 1 72 650 Tm /F2 12 Tf (Hello) Tj ET\n",
            ),
        ),
        (
            5,
            b"<< /Type /Font /Subtype /Type0 /BaseFont /ABCDEF+TestCIDCFF /Encoding /Identity-H /DescendantFonts [6 0 R] /ToUnicode 7 0 R >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /Font /Subtype /CIDFontType0 /BaseFont /ABCDEF+TestCIDCFF /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> /DW 500 /W [10 [550 550] 13 [600]] /FontDescriptor 8 0 R >>".to_vec(),
        ),
        (7, stream_obj("", tounicode.as_bytes())),
        (
            8,
            b"<< /Type /FontDescriptor /FontName /ABCDEF+TestCIDCFF /Flags 4 /FontBBox [0 0 1000 1000] /Ascent 800 /Descent -200 /CapHeight 700 /ItalicAngle 0 /StemV 80 /FontFile3 10 0 R >>".to_vec(),
        ),
        (9, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>".to_vec()),
        (10, flate_stream_obj("/Subtype /CIDFontType0C", &cff)),
    ]);

    let mut session = PdfSession::open(Arc::new(pdf), None).unwrap();
    let nodes = session.list_text_nodes(0).unwrap();
    assert_eq!(nodes[0].text, "fiA");
    assert_eq!(nodes[1].text, "Hello");

    // Promote Node 1 (puts it in layouts), then even if Node 1 had an unencodable state if mutated,
    // editing Node 2 must succeed cleanly.
    session.promote_node(0, &nodes[0].id).unwrap();
    session
        .replace_text(0, &nodes[1].id, "Hello!".into(), 6, None, 100)
        .unwrap();
    assert!(session.compile_preview_page(0).is_ok());

    // Even editing Node 1's 'A' -> 'AB' (leaving untouched "fi" prefix intact) must succeed!
    session
        .replace_text(0, &nodes[0].id, "fiAB".into(), 4, None, 200)
        .unwrap();
    assert_eq!(session.check_text_edit_fidelity(0, &nodes[0].id), None);
    assert!(session.compile_preview_page(0).is_ok());

    // Editing Node 2 to insert an unencodable character 'Ł' on /Helvetica is caught on Node 2.
    session
        .replace_text(0, &nodes[1].id, "HelloŁ".into(), 6, None, 300)
        .unwrap();
    let reason = session
        .check_text_edit_fidelity(0, &nodes[1].id)
        .expect("Ł must fail on Helvetica");
    assert!(
        reason.contains("The original font cannot encode 'Ł'"),
        "got {reason}"
    );
    assert!(matches!(
        session.compile_preview_page(0),
        Err(PdfError::Unsupported(_))
    ));
}
