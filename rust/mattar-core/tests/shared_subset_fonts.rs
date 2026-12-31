use std::collections::BTreeMap;
use std::io::Write;
use std::sync::Arc;

use mattar_core::pdf::cos::PdfDocumentReader;
use mattar_core::session::PdfSession;
use mattar_core::SaveMode;

fn build_pdf(objects: Vec<(u32, Vec<u8>)>) -> Vec<u8> {
    let mut out = b"%PDF-1.4\n".to_vec();
    let max_id = objects.iter().map(|(id, _)| *id).max().unwrap_or(0);
    let mut offsets: BTreeMap<u32, usize> = BTreeMap::new();
    for (id, body) in objects {
        offsets.insert(id, out.len());
        let _ = writeln!(out, "{id} 0 obj");
        out.extend_from_slice(&body);
        out.extend_from_slice(b"\nendobj\n");
    }
    let xref_off = out.len();
    let _ = write!(out, "xref\n0 {}\n0000000000 65535 f \n", max_id + 1);
    for id in 1..=max_id {
        if let Some(&off) = offsets.get(&id) {
            let _ = writeln!(out, "{off:010} 00000 n ");
        } else {
            out.extend_from_slice(b"0000000000 65535 f \n");
        }
    }
    let _ = write!(
        out,
        "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref_off}\n%%EOF\n",
        max_id + 1
    );
    out
}

fn stream_obj(extra_dict: &str, data: &[u8]) -> Vec<u8> {
    let mut v = Vec::new();
    let _ = write!(v, "<< {extra_dict} /Length {} >>\nstream\n", data.len());
    v.extend_from_slice(data);
    v.extend_from_slice(b"\nendstream");
    v
}

/// Counts emitted Type0 subset font objects (and verifies each has its 5 descendant objects:
/// CIDFontType2, FontDescriptor, FontFile2, CIDToGIDMap, ToUnicode).
fn collect_subset_font_graph(reader: &PdfDocumentReader, slice: &[u8]) -> Vec<(u32, [u32; 6])> {
    let max_obj = reader
        .trailer()
        .get("Size")
        .and_then(|v| v.as_int())
        .and_then(|n| u32::try_from(n).ok())
        .unwrap_or(0);
    let mut graphs = Vec::new();
    for obj_num in 1..max_obj {
        let Some(obj) = reader.read_object(slice, obj_num) else {
            continue;
        };
        let Some(dict) = obj.as_dict() else {
            continue;
        };
        if dict.get("Type").and_then(|v| v.as_name()) != Some("Font")
            || dict.get("Subtype").and_then(|v| v.as_name()) != Some("Type0")
        {
            continue;
        }
        let desc_arr = dict
            .get("DescendantFonts")
            .and_then(|v| reader.resolve(slice, v))
            .and_then(|v| v.as_array().map(|a| a.to_vec()))
            .expect("Type0 DescendantFonts");
        let cid_obj = desc_arr[0].as_ref().expect("CIDFontType2 ref").0;
        let to_unicode_obj = dict
            .get("ToUnicode")
            .and_then(|v| v.as_ref())
            .expect("ToUnicode ref")
            .0;

        let cid_dict = reader
            .read_object(slice, cid_obj)
            .and_then(|v| v.as_dict().cloned())
            .expect("CIDFontType2 dict");
        assert_eq!(
            cid_dict.get("Subtype").and_then(|v| v.as_name()),
            Some("CIDFontType2")
        );
        let fd_obj = cid_dict
            .get("FontDescriptor")
            .and_then(|v| v.as_ref())
            .expect("FontDescriptor ref")
            .0;
        let cid_to_gid_obj = cid_dict
            .get("CIDToGIDMap")
            .and_then(|v| v.as_ref())
            .expect("CIDToGIDMap ref")
            .0;

        let fd_dict = reader
            .read_object(slice, fd_obj)
            .and_then(|v| v.as_dict().cloned())
            .expect("FontDescriptor dict");
        let ff2_obj = fd_dict
            .get("FontFile2")
            .and_then(|v| v.as_ref())
            .expect("FontFile2 ref")
            .0;

        graphs.push((
            obj_num,
            [
                obj_num,
                cid_obj,
                fd_obj,
                ff2_obj,
                cid_to_gid_obj,
                to_unicode_obj,
            ],
        ));
    }
    graphs
}

fn build_two_page_helvetica_pdf() -> Vec<u8> {
    build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 7 0 R >> >> /Contents 5 0 R >>".to_vec(),
        ),
        (
            4,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 7 0 R >> >> /Contents 6 0 R >>".to_vec(),
        ),
        (
            5,
            stream_obj("", b"BT /F1 12 Tf 72 720 Td (PageOne) Tj ET\n"),
        ),
        (
            6,
            stream_obj("", b"BT /F1 12 Tf 72 720 Td (PageTwo) Tj ET\n"),
        ),
        (
            7,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
                .to_vec(),
        ),
    ])
}

fn page_fallback_font_refs(
    reader: &PdfDocumentReader,
    slice: &[u8],
    page_index: usize,
) -> Vec<(String, u32)> {
    let page = reader.page(slice, page_index).expect("page");
    let fonts = page
        .resources
        .get("Font")
        .and_then(|v| reader.resolve(slice, v))
        .and_then(|v| v.as_dict().cloned())
        .unwrap_or_default();
    fonts
        .into_iter()
        .filter_map(|(name, val)| {
            let obj_num = val.as_ref()?.0;
            let dict = reader.read_object(slice, obj_num)?.as_dict().cloned()?;
            if dict.get("Subtype").and_then(|v| v.as_name()) == Some("Type0") {
                Some((name, obj_num))
            } else {
                None
            }
        })
        .collect()
}

#[test]
fn multi_page_full_rewrite_emits_single_shared_subset_font() {
    let pdf = build_two_page_helvetica_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open 2-page pdf");

    let p0_id = session.list_text_nodes(0).expect("p0")[0].id.clone();
    let p1_id = session.list_text_nodes(1).expect("p1")[0].id.clone();

    // Edit page 0 and page 1 with different non-WinAnsi characters (Greek Ω and π)
    // that both resolve to the same bundled fallback font.
    session
        .replace_text(0, &p0_id, "Alpha \u{03A9}".into(), 7, None, 1000)
        .expect("edit p0");
    session
        .replace_text(1, &p1_id, "Beta \u{03C0}".into(), 6, None, 1001)
        .expect("edit p1");

    let saved = session
        .compile_save(SaveMode::FullOptimize)
        .expect("full rewrite save");
    let reader = PdfDocumentReader::parse(&saved).expect("parse saved");
    let slice = reader.pdf_slice(&saved);

    let graphs = collect_subset_font_graph(&reader, slice);
    assert_eq!(
        graphs.len(),
        1,
        "expected exactly one 6-object subset font across 2 dirty pages, got {}",
        graphs.len()
    );
    let shared_type0_obj = graphs[0].0;

    let p0_refs = page_fallback_font_refs(&reader, slice, 0);
    let p1_refs = page_fallback_font_refs(&reader, slice, 1);
    assert_eq!(p0_refs.len(), 1);
    assert_eq!(p1_refs.len(), 1);
    assert_eq!(p0_refs[0].1, shared_type0_obj);
    assert_eq!(p1_refs[0].1, shared_type0_obj);

    // Verify both pages round-trip text extraction cleanly.
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved");
    let p0_text: String = reopened
        .list_text_nodes(0)
        .expect("reopen p0")
        .into_iter()
        .map(|n| n.text)
        .collect();
    let p1_text: String = reopened
        .list_text_nodes(1)
        .expect("reopen p1")
        .into_iter()
        .map(|n| n.text)
        .collect();
    assert!(p0_text.contains("Alpha \u{03A9}"), "p0_text={p0_text:?}");
    assert!(p1_text.contains("Beta \u{03C0}"), "p1_text={p1_text:?}");
}

#[test]
fn multi_page_incremental_delta_shares_single_subset_font() {
    let pdf = build_two_page_helvetica_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open 2-page pdf");

    let p0_id = session.list_text_nodes(0).expect("p0")[0].id.clone();
    let p1_id = session.list_text_nodes(1).expect("p1")[0].id.clone();

    session
        .replace_text(0, &p0_id, "Delta \u{03A9}".into(), 7, None, 1000)
        .expect("edit p0");
    session
        .replace_text(1, &p1_id, "Gamma \u{03C0}".into(), 7, None, 1001)
        .expect("edit p1");

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("incremental save");
    let reader = PdfDocumentReader::parse(&saved).expect("parse incremental");
    let slice = reader.pdf_slice(&saved);

    let graphs = collect_subset_font_graph(&reader, slice);
    assert_eq!(
        graphs.len(),
        1,
        "expected exactly one 6-object subset font in incremental delta, got {}",
        graphs.len()
    );
    let shared_type0_obj = graphs[0].0;

    let p0_refs = page_fallback_font_refs(&reader, slice, 0);
    let p1_refs = page_fallback_font_refs(&reader, slice, 1);
    assert_eq!(p0_refs.len(), 1);
    assert_eq!(p1_refs.len(), 1);
    assert_eq!(p0_refs[0].1, shared_type0_obj);
    assert_eq!(p1_refs[0].1, shared_type0_obj);

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen incremental");
    let p0_text: String = reopened
        .list_text_nodes(0)
        .expect("reopen p0")
        .into_iter()
        .map(|n| n.text)
        .collect();
    let p1_text: String = reopened
        .list_text_nodes(1)
        .expect("reopen p1")
        .into_iter()
        .map(|n| n.text)
        .collect();
    assert!(p0_text.contains("Delta \u{03A9}"), "p0_text={p0_text:?}");
    assert!(p1_text.contains("Gamma \u{03C0}"), "p1_text={p1_text:?}");
}

#[test]
fn nested_form_xobject_shares_subset_font_and_parent_does_not_bind_unused_form_font() {
    // Page 0 has top-level text ("TopText") and invokes Form XObject /Fm1 ("FormText")
    // which has its own /Resources dictionary.
    let pdf = build_pdf(vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 6 0 R >> /XObject << /Fm1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
        ),
        (
            4,
            stream_obj(
                "",
                b"BT /F1 12 Tf 72 720 Td (TopText) Tj ET\nq 1 0 0 1 0 0 cm /Fm1 Do Q\n",
            ),
        ),
        (
            5,
            stream_obj(
                "/Type /XObject /Subtype /Form /BBox [0 0 612 792] /Resources << /Font << /F1 6 0 R >> >>",
                b"BT /F1 12 Tf 72 600 Td (FormText) Tj ET\n",
            ),
        ),
        (
            6,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
                .to_vec(),
        ),
    ]);

    // Part A: Edit ONLY FormText to use a fallback glyph; TopText stays untouched.
    // Parent page /Resources /Font must NOT bind the unused fallback font!
    let mut session_a = PdfSession::open(Arc::new(pdf.clone()), None).expect("open form pdf A");
    let nodes_a = session_a.list_text_nodes(0).expect("nodes A");
    let form_node_id = nodes_a
        .iter()
        .find(|n| n.text.contains("FormText"))
        .expect("FormText node")
        .id
        .clone();
    session_a
        .replace_text(0, &form_node_id, "Form \u{03A9}".into(), 6, None, 1000)
        .expect("edit form text");

    let saved_a = session_a
        .compile_save(SaveMode::FullOptimize)
        .expect("save A");
    let reader_a = PdfDocumentReader::parse(&saved_a).expect("parse A");
    let slice_a = reader_a.pdf_slice(&saved_a);
    let graphs_a = collect_subset_font_graph(&reader_a, slice_a);
    assert_eq!(graphs_a.len(), 1);
    let parent_refs_a = page_fallback_font_refs(&reader_a, slice_a, 0);
    assert!(
        parent_refs_a.is_empty(),
        "parent page must NOT bind fallback font used only inside Form XObject: {parent_refs_a:?}"
    );

    // Part B: Edit BOTH TopText and FormText to use different characters in the same fallback font.
    // Both parent page and Form XObject must bind the SAME shared Type0 object reference!
    let mut session_b = PdfSession::open(Arc::new(pdf), None).expect("open form pdf B");
    let nodes_b = session_b.list_text_nodes(0).expect("nodes B");
    let top_node_id = nodes_b
        .iter()
        .find(|n| n.text.contains("TopText"))
        .expect("TopText node")
        .id
        .clone();
    let form_node_id_b = nodes_b
        .iter()
        .find(|n| n.text.contains("FormText"))
        .expect("FormText node")
        .id
        .clone();
    session_b
        .replace_text(0, &top_node_id, "Top \u{03C0}".into(), 5, None, 1000)
        .expect("edit top text");
    session_b
        .apply_inline_style(
            0,
            &top_node_id,
            0,
            5,
            None,
            None,
            None,
            None,
            None,
            None,
            Some("Times"),
            None,
            None,
            None,
            1001,
        )
        .expect("style top text");
    session_b
        .replace_text(0, &form_node_id_b, "Form \u{03A9}".into(), 6, None, 1002)
        .expect("edit form text");
    session_b
        .apply_inline_style(
            0,
            &form_node_id_b,
            0,
            6,
            None,
            None,
            None,
            None,
            None,
            None,
            Some("Times"),
            None,
            None,
            None,
            1003,
        )
        .expect("style form text");

    for (label, bytes) in [
        (
            "full_rewrite",
            session_b
                .compile_save(SaveMode::FullOptimize)
                .expect("save B full"),
        ),
        (
            "incremental",
            session_b
                .compile_save(SaveMode::Incremental)
                .expect("save B inc"),
        ),
        (
            "preview",
            session_b
                .compile_preview_page(0)
                .expect("preview B")
                .pdf_bytes,
        ),
    ] {
        let reader_b = PdfDocumentReader::parse(&bytes).expect("parse B");
        let slice_b = reader_b.pdf_slice(&bytes);
        let graphs_b = collect_subset_font_graph(&reader_b, slice_b);
        assert_eq!(
            graphs_b.len(),
            1,
            "{label}: expected exactly one 6-object subset font shared across page and Form XObject, got {}",
            graphs_b.len()
        );
        let shared_obj = graphs_b[0].0;

        let parent_refs = page_fallback_font_refs(&reader_b, slice_b, 0);
        assert_eq!(parent_refs.len(), 1, "{label}: parent fallback font count");
        assert_eq!(
            parent_refs[0].1, shared_obj,
            "{label}: parent must reference shared Type0"
        );

        let page = reader_b.page(slice_b, 0).expect("page 0");
        let xobjs = page
            .resources
            .get("XObject")
            .and_then(|v| reader_b.resolve(slice_b, v))
            .and_then(|v| v.as_dict().cloned())
            .expect("xobjs");
        let fm1_obj = reader_b
            .resolve(slice_b, xobjs.get("Fm1").expect("Fm1"))
            .expect("resolve Fm1");
        let fm1_fonts = fm1_obj
            .as_dict()
            .and_then(|d| d.get("Resources"))
            .and_then(|v| reader_b.resolve(slice_b, v))
            .and_then(|v| v.as_dict().cloned())
            .and_then(|d| {
                d.get("Font")
                    .and_then(|v| reader_b.resolve(slice_b, v))
                    .and_then(|v| v.as_dict().cloned())
            })
            .expect("Fm1 fonts");
        let fm1_type0_refs: Vec<u32> = fm1_fonts
            .values()
            .filter_map(|v| {
                let obj_num = v.as_ref()?.0;
                let dict = reader_b.read_object(slice_b, obj_num)?.as_dict().cloned()?;
                (dict.get("Subtype").and_then(|s| s.as_name()) == Some("Type0")).then_some(obj_num)
            })
            .collect();
        assert_eq!(
            fm1_type0_refs,
            vec![shared_obj],
            "{label}: Form XObject must reference the exact same shared Type0 object"
        );
    }
}
