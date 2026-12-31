use std::sync::Arc;

use mattar_core::pdf::cos::PdfDocumentReader;
use mattar_core::{ByteSource, PdfError, PdfSession, SaveMode};

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

fn build_pdf_with_objects(
    pages: &[(&[u8], &str)],
    extra_objs: &[(u32, Vec<u8>)],
    catalog_extra: &str,
) -> Vec<u8> {
    let page_count = pages.len();
    let mut next_obj = 3u32;
    let mut page_objs = Vec::with_capacity(page_count);
    let mut content_objs = Vec::with_capacity(page_count);
    for _ in 0..page_count {
        page_objs.push(next_obj);
        next_obj += 1;
        content_objs.push(next_obj);
        next_obj += 1;
    }

    let mut objs: Vec<(u32, Vec<u8>)> = Vec::new();
    objs.push((
        1,
        format!("<< /Type /Catalog /Pages 2 0 R {catalog_extra} >>").into_bytes(),
    ));
    let kids = page_objs
        .iter()
        .map(|n| format!("{n} 0 R"))
        .collect::<Vec<_>>()
        .join(" ");
    objs.push((
        2,
        format!("<< /Type /Pages /Kids [{kids}] /Count {page_count} >>").into_bytes(),
    ));

    for (idx, (stream, page_extra)) in pages.iter().enumerate() {
        let p_obj = page_objs[idx];
        let c_obj = content_objs[idx];
        objs.push((
            p_obj,
            format!(
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents {c_obj} 0 R {page_extra} >>"
            )
            .into_bytes(),
        ));
        objs.push((c_obj, pdf_builder::stream_obj("", stream)));
    }

    for (num, body) in extra_objs {
        objs.push((*num, body.clone()));
    }

    pdf_builder::build_pdf(objs)
}

fn helvetica_font_obj(num: u32) -> (u32, Vec<u8>) {
    (
        num,
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
    )
}

#[test]
fn preview_preserves_artwork_over_edited_text_and_clipped_translucent_graphics() {
    // Text inside a clipping rectangle and translucent ExtGState, followed by a red overlay rect.
    let stream = b"q\n70 690 120 30 re W n\n/GS1 gs\nBT /F1 12 Tf 72 700 Td (Clipped) Tj ET\nQ\nq 1 0 0 rg 72 696 80 18 re f Q\n";
    let gs_obj = (
        11u32,
        b"<< /Type /ExtGState /ca 0.45 /CA 0.45 /BM /Multiply >>".to_vec(),
    );
    let page_extra = "/Resources << /Font << /F1 10 0 R >> /ExtGState << /GS1 11 0 R >> >>";
    let pdf = build_pdf_with_objects(
        &[(stream, page_extra)],
        &[helvetica_font_obj(10), gs_obj],
        "",
    );

    let source: Arc<dyn ByteSource> = Arc::new(pdf);
    let mut session = PdfSession::open(source, None).expect("open PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    assert_eq!(nodes.len(), 1);
    let frame = session
        .replace_text(0, &nodes[0].id, "Updated".into(), 7, None, 100)
        .expect("replace text");

    let preview = session.compile_preview_page(0).expect("compile preview");
    assert_eq!(preview.revision, frame.revision);
    assert_eq!(preview.page_index, 0);

    let prev_reader = PdfDocumentReader::parse(&preview.pdf_bytes).expect("parse preview");
    assert_eq!(prev_reader.page_count(), 1);
    let prev_page = prev_reader
        .page(prev_reader.pdf_slice(&preview.pdf_bytes), 0)
        .expect("page 0");
    let prev_stream = prev_reader
        .read_page_content_bytes(prev_reader.pdf_slice(&preview.pdf_bytes), prev_page)
        .expect("read preview stream");
    let prev_text = String::from_utf8_lossy(&prev_stream);

    // Clipping, ExtGState, and trailing red artwork remain in Z-order around the spliced text.
    let clip_pos = prev_text.find("W n").expect("clipping path preserved");
    let gs_pos = prev_text.find("/GS1 gs").expect("ExtGState preserved");
    let art_pos = prev_text
        .find("1 0 0 rg 72 696 80 18 re f")
        .expect("over-painted artwork preserved");
    assert!(clip_pos < art_pos);
    assert!(gs_pos < art_pos);
    assert!(prev_page.resources.contains_key("ExtGState"));

    // Preview content stream matches full incremental save stream byte-for-byte.
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let saved_reader = PdfDocumentReader::parse(&saved).expect("parse saved");
    let saved_page = saved_reader
        .page(saved_reader.pdf_slice(&saved), 0)
        .expect("saved page 0");
    let saved_stream = saved_reader
        .read_page_content_bytes(saved_reader.pdf_slice(&saved), saved_page)
        .expect("read saved stream");
    assert_eq!(prev_stream, saved_stream);
}

#[test]
fn preview_handles_form_xobjects_and_noop_edit_entry() {
    let form_body = b"BT /F1 12 Tf 72 700 Td (FormText) Tj ET";
    let mut form_obj = format!(
        "<< /Type /XObject /Subtype /Form /BBox [0 0 612 792] /Resources << /Font << /F1 10 0 R >> >> /Length {} >>\nstream\n",
        form_body.len()
    )
    .into_bytes();
    form_obj.extend_from_slice(form_body);
    form_obj.extend_from_slice(b"\nendstream");

    let page_stream = b"q /Fm1 Do Q\n";
    let page_extra = "/Resources << /XObject << /Fm1 11 0 R >> >>";
    let pdf = build_pdf_with_objects(
        &[(page_stream, page_extra)],
        &[helvetica_font_obj(10), (11, form_obj)],
        "",
    );

    let source: Arc<dyn ByteSource> = Arc::new(pdf);
    let mut session = PdfSession::open(source, None).expect("open PDF");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    assert_eq!(nodes.len(), 1);

    // No-op edit entry (promote without effective mutation) keeps original stream intact.
    session.promote_node(0, &nodes[0].id).expect("promote");
    let noop_preview = session.compile_preview_page(0).expect("noop preview");
    let noop_reader = PdfDocumentReader::parse(&noop_preview.pdf_bytes).expect("parse noop");
    let noop_page = noop_reader
        .page(noop_reader.pdf_slice(&noop_preview.pdf_bytes), 0)
        .expect("noop page");
    let noop_stream = noop_reader
        .read_page_content_bytes(noop_reader.pdf_slice(&noop_preview.pdf_bytes), noop_page)
        .expect("noop stream");
    assert_eq!(noop_stream, page_stream);

    // Editing Form text rewrites the Form inside the compact 1-page preview cleanly.
    session
        .replace_text(0, &nodes[0].id, "EditedForm".into(), 10, None, 200)
        .expect("replace form text");
    let edited_preview = session.compile_preview_page(0).expect("edited preview");
    assert_eq!(edited_preview.page_index, 0);
    let edited_reader = PdfDocumentReader::parse(&edited_preview.pdf_bytes).expect("parse edited");
    assert_eq!(edited_reader.page_count(), 1);

    // Re-opening the preview PDF exposes the edited text inside the Form XObject.
    let prev_source: Arc<dyn ByteSource> = Arc::new(edited_preview.pdf_bytes);
    let mut reopened = PdfSession::open(prev_source, None).expect("reopen preview");
    let reopened_nodes = reopened.list_text_nodes(0).expect("reopened nodes");
    assert_eq!(reopened_nodes.len(), 1);
    assert_eq!(reopened_nodes[0].text, "EditedForm");
}

#[test]
fn preview_gates_collisions_and_clears_when_resolved() {
    let stream = b"BT /F1 12 Tf 72 700 Td (Top) Tj ET\nq 0 0 0 rg 60 660 200 20 re f Q\n";
    let page_extra = "/Resources << /Font << /F1 10 0 R >> >>";
    let pdf = build_pdf_with_objects(&[(stream, page_extra)], &[helvetica_font_obj(10)], "");

    let source: Arc<dyn ByteSource> = Arc::new(pdf);
    let mut session = PdfSession::open(source, None).expect("open");
    let nodes = session.list_text_nodes(0).expect("nodes");
    let top_id = nodes
        .iter()
        .find(|n| n.text.contains("Top"))
        .expect("top node")
        .id
        .clone();

    let collide_frame = session
        .replace_text(0, &top_id, "Top\nLine2\nLine3\nLine4".into(), 21, None, 100)
        .expect("replace triggers obstruction");
    assert!(session.check_text_collision(0, &top_id).is_some());
    assert!(matches!(
        session.compile_preview_page(0),
        Err(PdfError::LayoutCollision(_))
    ));

    let fixed_frame = session
        .replace_text(0, &top_id, "Top!".into(), 4, None, 200)
        .expect("shorten clears collision");
    assert!(fixed_frame.revision > collide_frame.revision);
    assert!(session.check_text_collision(0, &top_id).is_none());
    let preview = session.compile_preview_page(0).expect("preview succeeds");
    assert_eq!(preview.revision, fixed_frame.revision);
}

#[test]
fn preview_falls_back_to_exact_incremental_for_output_intents_and_acroform_widgets() {
    let p0 = b"BT /F1 12 Tf 72 700 Td (FormPage) Tj ET\n";
    let p0_extra = "/Resources << /Font << /F1 10 0 R >> >> /Annots [11 0 R]";
    let widget_obj = (
        11u32,
        b"<< /Type /Annot /Subtype /Widget /FT /Tx /T (Name) /Rect [72 640 220 660] >>".to_vec(),
    );
    let pdf = build_pdf_with_objects(
        &[(p0, p0_extra)],
        &[helvetica_font_obj(10), widget_obj],
        "/AcroForm << /Fields [11 0 R] >> /OutputIntents [<< /Type /OutputIntent /S /GTS_PDFA1 >>]",
    );
    let mut session = PdfSession::open(Arc::new(pdf) as Arc<dyn ByteSource>, None).expect("open");
    let nodes = session.list_text_nodes(0).expect("nodes");
    session
        .replace_text(0, &nodes[0].id, "EditedFormPage".into(), 14, None, 100)
        .expect("edit");
    let preview = session.compile_preview_page(0).expect("preview");
    assert_eq!(preview.page_index, 0);
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    assert_eq!(preview.pdf_bytes, saved);
}

#[test]
fn preview_falls_back_to_exact_incremental_for_catalog_ocg_and_preserves_page_group() {
    let p0 = b"BT /F1 12 Tf 72 700 Td (PageOne) Tj ET\n";
    let p1 = b"BT /F1 12 Tf 72 700 Td (PageTwo) Tj ET\n";
    let p1_extra = "/Resources << /Font << /F1 10 0 R >> >> /Group << /Type /Group /S /Transparency /CS /DeviceRGB >>";
    let p0_extra = "/Resources << /Font << /F1 10 0 R >> >>";

    // 1. Without Catalog OCG/OutputIntents/AcroForm -> 1-page compact PDF preserving Page /Group
    let plain_pdf = build_pdf_with_objects(
        &[(p0, p0_extra), (p1, p1_extra)],
        &[helvetica_font_obj(10)],
        "",
    );
    let mut plain_session =
        PdfSession::open(Arc::new(plain_pdf) as Arc<dyn ByteSource>, None).expect("open plain");
    let p1_nodes = plain_session.list_text_nodes(1).expect("p1 nodes");
    plain_session
        .replace_text(1, &p1_nodes[0].id, "EditedTwo".into(), 9, None, 100)
        .expect("edit p1");
    let compact_preview = plain_session
        .compile_preview_page(1)
        .expect("compact preview");
    assert_eq!(compact_preview.page_index, 0);
    let compact_reader =
        PdfDocumentReader::parse(&compact_preview.pdf_bytes).expect("parse compact");
    assert_eq!(compact_reader.page_count(), 1);
    let compact_slice = compact_reader.pdf_slice(&compact_preview.pdf_bytes);
    let compact_page_obj = compact_reader
        .read_object(
            compact_slice,
            compact_reader.page(compact_slice, 0).unwrap().obj_num,
        )
        .expect("page obj");
    assert!(compact_page_obj.as_dict().unwrap().contains_key("Group"));

    // 2. With Catalog /OCProperties (no /AcroForm or Widget) -> 1-page compact preview cloning
    // Catalog /OCProperties and preserving Page /Group
    let ocg_obj = (11u32, b"<< /Type /OCG /Name (Layer1) >>".to_vec());
    let ocg_pdf = build_pdf_with_objects(
        &[(p0, p0_extra), (p1, p1_extra)],
        &[helvetica_font_obj(10), ocg_obj],
        "/OCProperties << /OCGs [11 0 R] /D << /ON [11 0 R] >> >>",
    );
    let mut ocg_session =
        PdfSession::open(Arc::new(ocg_pdf) as Arc<dyn ByteSource>, None).expect("open ocg");
    let ocg_nodes = ocg_session.list_text_nodes(1).expect("ocg nodes");
    ocg_session
        .replace_text(1, &ocg_nodes[0].id, "EditedLayer".into(), 11, None, 100)
        .expect("edit ocg");
    let ocg_preview = ocg_session.compile_preview_page(1).expect("ocg preview");
    assert_eq!(ocg_preview.page_index, 0);
    let ocg_reader =
        PdfDocumentReader::parse(&ocg_preview.pdf_bytes).expect("parse compact ocg preview");
    assert_eq!(ocg_reader.page_count(), 1);
    let ocg_catalog_num = ocg_reader
        .trailer()
        .get("Root")
        .and_then(|v| v.as_ref())
        .expect("ocg preview catalog")
        .0;
    let ocg_catalog = ocg_reader
        .read_object(
            ocg_reader.pdf_slice(&ocg_preview.pdf_bytes),
            ocg_catalog_num,
        )
        .expect("read ocg preview catalog");
    assert!(
        ocg_catalog.as_dict().unwrap().contains_key("OCProperties"),
        "1-page preview should clone Catalog /OCProperties"
    );
    let ocg_slice = ocg_reader.pdf_slice(&ocg_preview.pdf_bytes);
    let ocg_page_obj = ocg_reader
        .read_object(ocg_slice, ocg_reader.page(ocg_slice, 0).unwrap().obj_num)
        .expect("ocg preview page obj");
    assert!(ocg_page_obj.as_dict().unwrap().contains_key("Group"));
    let mut reopened =
        PdfSession::open(Arc::new(ocg_preview.pdf_bytes) as Arc<dyn ByteSource>, None)
            .expect("reopen ocg preview");
    let reopened_nodes = reopened.list_text_nodes(0).expect("reopened nodes");
    assert_eq!(reopened_nodes[0].text, "EditedLayer");
}
