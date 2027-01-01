//! Save and redaction tests.
//!
//! Covers three save-path contracts that are independent of PDFium rasterization:
//! 1. Forced-splice saves must not rewrite untouched text frames merely because the parser
//!    attached a genuine third-party underline/decoration span to them.
//! 2. `FullOptimize` must retain the document catalog, trailer metadata, navigation, forms and
//!    XMP metadata reachable from the original document.
//! 3. True redaction must be a compact full rewrite that removes intersecting annotations and
//!    their recoverable payloads, keeps unaffected annotations, and fails cleanly when an
//!    annotation's geometry cannot be verified.

use std::collections::BTreeMap;
use std::sync::Arc;

use mattar_core::pdf::cos::{CosValue, PdfDocumentReader};
use mattar_core::{PdfSession, SaveMode};

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

use pdf_builder::{build_pdf_with_trailer as build_pdf, stream_obj};

fn stream_body(extra: &str, data: &str) -> Vec<u8> {
    stream_obj(extra, data.as_bytes())
}

fn build_decoration_fixture() -> Vec<u8> {
    let content = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Alpha editable target) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 650 Tm (Bravo decorated untouched) Tj ET\n",
        "q 0 0 0 RG 1 w 72 648.0 m 220 648.0 l S Q\n"
    );
    build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", content)),
            (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
        ],
        "",
    )
}

fn build_catalog_fixture(bad_annotation_rect: bool) -> Vec<u8> {
    let content = concat!(
        "BT /F1 14 Tf 1 0 0 1 72 700 Tm (Public heading) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 650 Tm (Secret redacted text) Tj ET\n"
    );
    let inside_rect = if bad_annotation_rect {
        String::new()
    } else {
        " /Rect [70 640 300 665]".to_string()
    };
    let objects = vec![
        (
            1,
            b"<< /Type /Catalog /Pages 2 0 R /Outlines 11 0 R /PageLabels 13 0 R /Names 14 0 R /AcroForm 16 0 R /Metadata 18 0 R /Lang (en-US) /ViewerPreferences << /HideToolbar true >> >>".to_vec(),
        ),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R /Annots [6 0 R 7 0 R 8 0 R] /Thumb 20 0 R /PieceInfo << /Mattar << /Private (SECRET_CACHE_PAYLOAD) >> >> >>".to_vec(),
        ),
        (4, stream_body("", content)),
        (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
        (
            6,
            format!(
                "<< /Type /Annot /Subtype /Text /Contents (SECRET_ANNOT_PAYLOAD) /P 3 0 R{inside_rect} /Popup 9 0 R /AP << /N 10 0 R >> >>"
            )
            .into_bytes(),
        ),
        (
            7,
            b"<< /Type /Annot /Subtype /Text /Rect [320 640 560 670] /Contents (KEEP_ANNOT_PAYLOAD) /P 3 0 R >>".to_vec(),
        ),
        (
            8,
            b"<< /Type /Annot /Subtype /Widget /FT /Tx /T (secret_field) /Rect [70 640 300 665] /P 3 0 R /V (SECRET_FIELD_VALUE) /AP << /N 10 0 R >> >>".to_vec(),
        ),
        (
            9,
            b"<< /Type /Annot /Subtype /Popup /Rect [70 620 300 640] /Contents (SECRET_POPUP_PAYLOAD) /Parent 6 0 R >>".to_vec(),
        ),
        (
            10,
            stream_body(
                "/Type /XObject /Subtype /Form /BBox [0 0 100 25]",
                "q 1 0 0 rg 0 0 100 25 re f Q (SECRET_AP_PAYLOAD)",
            ),
        ),
        (
            11,
            b"<< /Type /Outlines /First 12 0 R /Last 12 0 R /Count 1 >>".to_vec(),
        ),
        (
            12,
            b"<< /Title (Chapter One) /Parent 11 0 R /Dest [3 0 R /Fit] >>".to_vec(),
        ),
        (13, b"<< /Nums [0 << /S /r >>] >>".to_vec()),
        (14, b"<< /Dests 15 0 R >>".to_vec()),
        (
            15,
            b"<< /Names [(intro) [3 0 R /XYZ 0 792 0]] >>".to_vec(),
        ),
        (
            16,
            b"<< /Fields [8 0 R 17 0 R] /DA (/Helv 0 Tf 0 g) >>".to_vec(),
        ),
        (
            17,
            b"<< /Type /Annot /Subtype /Widget /FT /Tx /T (keep_field) /Rect [320 600 500 620] /P 3 0 R /V (KEEP_FIELD_VALUE) >>".to_vec(),
        ),
        (
            18,
            stream_body(
                "/Type /Metadata /Subtype /XML",
                "<x:xmpmeta>MATTAR_XMP_MARKER</x:xmpmeta>",
            ),
        ),
        (
            19,
            b"<< /Title (Mattar Catalog Fixture) /Author (QA) >>".to_vec(),
        ),
        (20, stream_body("", "SECRET_THUMB_PAYLOAD")),
    ];
    build_pdf(objects, "/Info 19 0 R /ID [<DEADBEEF> <CAFEBABE>] ")
}

fn parse(bytes: &[u8]) -> (PdfDocumentReader, &[u8]) {
    let reader = PdfDocumentReader::parse(bytes).expect("parse saved PDF");
    let slice = reader.pdf_slice(bytes);
    (reader, slice)
}

fn catalog(reader: &PdfDocumentReader, pdf: &[u8]) -> BTreeMap<String, CosValue> {
    reader
        .trailer()
        .get("Root")
        .and_then(|root| reader.resolve(pdf, root))
        .and_then(|value| value.as_dict().cloned())
        .expect("resolved catalog")
}

fn resolved_dict(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    value: &CosValue,
) -> BTreeMap<String, CosValue> {
    reader
        .resolve(pdf, value)
        .and_then(|v| v.as_dict().cloned())
        .expect("resolved dictionary")
}

fn page_annotations(reader: &PdfDocumentReader, pdf: &[u8]) -> Vec<BTreeMap<String, CosValue>> {
    let page = reader.page(pdf, 0).expect("page 0");
    let page_obj = reader.read_object(pdf, page.obj_num).expect("page object");
    let Some(annots) = page_obj.as_dict().and_then(|d| d.get("Annots")) else {
        return Vec::new();
    };
    let array = reader
        .resolve(pdf, annots)
        .and_then(|v| v.as_array().map(|a| a.to_vec()))
        .expect("/Annots array");
    array
        .iter()
        .map(|item| resolved_dict(reader, pdf, item))
        .collect()
}

fn collect_strings(reader: &PdfDocumentReader, pdf: &[u8]) -> String {
    fn walk(value: &CosValue, out: &mut String) {
        match value {
            CosValue::Str(bytes) => {
                out.push_str(&String::from_utf8_lossy(bytes));
                out.push('\n');
            }
            CosValue::Array(items) => {
                for item in items {
                    walk(item, out);
                }
            }
            CosValue::Dict(dict) => {
                for (key, item) in dict {
                    out.push_str(key);
                    out.push('\n');
                    walk(item, out);
                }
            }
            CosValue::Stream { dict, .. } => {
                for (key, item) in dict {
                    out.push_str(key);
                    out.push('\n');
                    walk(item, out);
                }
            }
            _ => {}
        }
    }

    let size = reader.trailer()["Size"].as_int().unwrap_or(0) as u32;
    let mut out = String::new();
    for num in 1..size {
        if let Some(object) = reader.read_object(pdf, num) {
            walk(&object, &mut out);
            if matches!(object, CosValue::Stream { .. })
                && let Ok(decoded) = reader.decode_stream(pdf, &object)
            {
                out.push_str(&String::from_utf8_lossy(&decoded));
                out.push('\n');
            }
        }
    }
    out
}

#[test]
fn forced_splice_preserves_untouched_third_party_decorated_frame() {
    let pdf = build_decoration_fixture();
    let (original_reader, original_pdf) = parse(&pdf);
    let original_page = original_reader.page(original_pdf, 0).expect("page 0");
    let original_stream = original_reader
        .read_page_content_bytes(original_pdf, original_page)
        .expect("original content");
    let original_text = String::from_utf8_lossy(&original_stream);
    assert!(original_text.contains("(Bravo decorated untouched) Tj"));

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let target = nodes
        .iter()
        .find(|node| node.text.contains("Alpha editable target"))
        .expect("target node");
    let decorated = nodes
        .iter()
        .find(|node| node.text.contains("Bravo decorated untouched"))
        .expect("decorated node");
    assert!(
        decorated.is_underline,
        "fixture must attach a genuine third-party underline to the untouched frame"
    );

    session.promote_node(0, &target.id).expect("promote target");
    let saved = session
        .compile_save_force_splice(SaveMode::Incremental)
        .expect("forced splice save");

    let (reader, saved_pdf) = parse(&saved);
    let page = reader.page(saved_pdf, 0).expect("page 0");
    let saved_stream = reader
        .read_page_content_bytes(saved_pdf, page)
        .expect("saved content");
    let saved_text = String::from_utf8_lossy(&saved_stream);
    assert!(
        saved_text.contains("(Bravo decorated untouched) Tj"),
        "forced splice rewrote an untouched decorated frame:\n{saved_text}"
    );
}

#[test]
fn full_optimize_preserves_catalog_trailer_navigation_forms_and_metadata() {
    let pdf = build_catalog_fixture(false);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let public = nodes
        .iter()
        .find(|node| node.text.contains("Public heading"))
        .expect("public node");
    session
        .replace_text(
            0,
            &public.id,
            "Public heading updated".to_string(),
            "Public heading updated".len(),
            None,
            1000,
        )
        .expect("edit public heading");

    let saved = session
        .compile_save(SaveMode::FullOptimize)
        .expect("full optimize");
    let (reader, saved_pdf) = parse(&saved);
    let catalog = catalog(&reader, saved_pdf);

    for key in [
        "Outlines",
        "PageLabels",
        "Names",
        "AcroForm",
        "Metadata",
        "Lang",
        "ViewerPreferences",
    ] {
        assert!(catalog.contains_key(key), "catalog lost /{key}");
    }

    let outlines = resolved_dict(&reader, saved_pdf, &catalog["Outlines"]);
    let first = resolved_dict(&reader, saved_pdf, &outlines["First"]);
    assert_eq!(
        first["Title"].as_bytes().map(String::from_utf8_lossy),
        Some("Chapter One".into())
    );
    let dest = reader
        .resolve(saved_pdf, &first["Dest"])
        .and_then(|v| v.as_array().map(|a| a.to_vec()))
        .expect("outline destination");
    let dest_page = reader.page(saved_pdf, 0).expect("page 0").obj_num;
    assert_eq!(dest[0], CosValue::Ref(dest_page, 0));

    let labels = resolved_dict(&reader, saved_pdf, &catalog["PageLabels"]);
    assert!(labels.contains_key("Nums"));
    let names = resolved_dict(&reader, saved_pdf, &catalog["Names"]);
    let dests = resolved_dict(&reader, saved_pdf, &names["Dests"]);
    assert!(dests.contains_key("Names"));

    let acroform = resolved_dict(&reader, saved_pdf, &catalog["AcroForm"]);
    assert_eq!(
        reader
            .resolve(saved_pdf, &acroform["Fields"])
            .and_then(|v| v.as_array().map(|a| a.len())),
        Some(2),
        "non-redacted full optimize must keep every AcroForm field"
    );

    let metadata = reader
        .resolve(saved_pdf, &catalog["Metadata"])
        .expect("metadata stream");
    let xmp = reader
        .decode_stream(saved_pdf, &metadata)
        .expect("decode XMP");
    assert!(String::from_utf8_lossy(&xmp).contains("MATTAR_XMP_MARKER"));

    let info = reader
        .trailer()
        .get("Info")
        .and_then(|value| reader.resolve(saved_pdf, value))
        .and_then(|value| value.as_dict().cloned())
        .expect("trailer /Info");
    assert_eq!(
        info["Title"].as_bytes().map(String::from_utf8_lossy),
        Some("Mattar Catalog Fixture".into())
    );
    assert!(reader.trailer().contains_key("ID"));

    let annots = page_annotations(&reader, saved_pdf);
    assert_eq!(annots.len(), 3, "full optimize dropped page annotations");
    let page = reader.page(saved_pdf, 0).expect("page 0");
    let page_obj = reader.read_object(saved_pdf, page.obj_num).expect("page");
    assert!(
        page_obj.as_dict().is_some_and(|d| d.contains_key("Thumb")),
        "non-redacted full optimize must retain the page thumbnail"
    );

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let reopened_nodes = reopened.list_text_nodes(0).expect("reopened nodes");
    assert!(
        reopened_nodes
            .iter()
            .any(|node| node.text.contains("Public heading updated"))
    );
    assert!(
        reopened_nodes
            .iter()
            .any(|node| node.text.contains("Secret redacted text"))
    );
}

#[test]
fn redaction_forces_full_rewrite_strips_intersecting_annotations_and_reopens_cleanly() {
    let pdf = build_catalog_fixture(false);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list nodes");
    let secret = nodes
        .iter()
        .find(|node| node.text.contains("Secret redacted text"))
        .expect("secret node");
    let rect = mattar_core::scene::PdfRect {
        left: secret.left_pt - 2.0,
        top: secret.top_pt - 2.0,
        right: secret.right_pt + 2.0,
        bottom: secret.bottom_pt + 2.0,
    };
    let (_, stripped) = session
        .redact_region(0, rect, 0xFF00_0000, 1000)
        .expect("redact");
    assert_eq!(stripped, 1);

    // Deliberately request Incremental: redaction must still produce a compact full rewrite.
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("redaction save");
    assert_eq!(
        String::from_utf8_lossy(&saved).matches("%%EOF").count(),
        1,
        "redaction left an incremental revision chain in the saved PDF"
    );

    let (reader, saved_pdf) = parse(&saved);
    let all_strings = collect_strings(&reader, saved_pdf);
    for payload in [
        "SECRET_ANNOT_PAYLOAD",
        "SECRET_FIELD_VALUE",
        "SECRET_POPUP_PAYLOAD",
        "SECRET_AP_PAYLOAD",
        "SECRET_THUMB_PAYLOAD",
        "SECRET_CACHE_PAYLOAD",
        "Secret redacted text",
    ] {
        assert!(
            !all_strings.contains(payload),
            "redaction left recoverable payload {payload:?} in the saved object graph"
        );
    }

    let catalog = catalog(&reader, saved_pdf);
    for key in ["AcroForm", "Lang"] {
        assert!(catalog.contains_key(key), "redaction lost catalog /{key}");
    }
    for key in ["Outlines", "PageLabels", "Names", "Metadata"] {
        assert!(
            !catalog.contains_key(key),
            "redaction must strip sensitive catalog /{key}"
        );
    }
    assert!(
        !String::from_utf8_lossy(&saved).contains("MATTAR_XMP_MARKER"),
        "redaction must strip XMP metadata stream"
    );
    assert!(reader.trailer().contains_key("ID"));
    assert!(
        !reader.trailer().contains_key("Info"),
        "redaction must strip trailer /Info"
    );
    assert!(
        !all_strings.contains("Mattar Catalog Fixture"),
        "redaction must strip trailer /Info /Title"
    );

    let annots = page_annotations(&reader, saved_pdf);
    assert_eq!(annots.len(), 1, "only the unaffected annotation may remain");
    assert_eq!(
        annots[0]["Contents"]
            .as_bytes()
            .map(String::from_utf8_lossy),
        Some("KEEP_ANNOT_PAYLOAD".into())
    );

    let acroform = resolved_dict(&reader, saved_pdf, &catalog["AcroForm"]);
    let fields = reader
        .resolve(saved_pdf, &acroform["Fields"])
        .and_then(|v| v.as_array().map(|a| a.to_vec()))
        .expect("AcroForm fields");
    assert_eq!(fields.len(), 1, "redacted widget/field must be removed");
    let kept_field = resolved_dict(&reader, saved_pdf, &fields[0]);
    assert_eq!(
        kept_field["T"].as_bytes().map(String::from_utf8_lossy),
        Some("keep_field".into())
    );
    assert_eq!(
        kept_field["V"].as_bytes().map(String::from_utf8_lossy),
        Some("KEEP_FIELD_VALUE".into())
    );

    let page = reader.page(saved_pdf, 0).expect("page 0");
    let page_obj = reader.read_object(saved_pdf, page.obj_num).expect("page");
    let page_dict = page_obj.as_dict().expect("page dict");
    assert!(
        !page_dict.contains_key("Thumb"),
        "redacted page must not retain a thumbnail of removed pixels"
    );
    assert!(
        !page_dict.contains_key("PieceInfo"),
        "redacted page must not retain a private application cache"
    );

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("independently reopen");
    let reopened_nodes = reopened.list_text_nodes(0).expect("reopened nodes");
    assert!(
        reopened_nodes
            .iter()
            .any(|node| node.text.contains("Public heading"))
    );
    assert!(
        !reopened_nodes
            .iter()
            .any(|node| node.text.contains("Secret redacted text")),
        "redacted text reappeared after independent reopen"
    );
}

#[test]
fn redaction_fails_cleanly_when_annotation_geometry_is_unverifiable() {
    let pdf = build_catalog_fixture(true);
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let secret = session
        .list_text_nodes(0)
        .expect("list nodes")
        .into_iter()
        .find(|node| node.text.contains("Secret redacted text"))
        .expect("secret node");
    let rect = mattar_core::scene::PdfRect {
        left: secret.left_pt - 2.0,
        top: secret.top_pt - 2.0,
        right: secret.right_pt + 2.0,
        bottom: secret.bottom_pt + 2.0,
    };
    session
        .redact_region(0, rect, 0xFF00_0000, 1000)
        .expect("redact");

    let error = session
        .compile_save(SaveMode::Incremental)
        .expect_err("unverifiable annotation geometry must abort the redaction save");
    let message = error.to_string();
    assert!(
        message.contains("Redaction cannot verify") && message.contains("/Rect"),
        "unexpected redaction error: {message}"
    );
}

#[test]
fn full_optimize_copies_untouched_page_contents_verbatim() {
    let page0_content = "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Page zero editable) Tj ET\n";
    let page1_raw =
        "% UNTOUCHED_SINGLE_VERBATIM\nBT /F1 12 Tf 1 0 0 1 72 700 Tm (Page one untouched) Tj ET\n";
    let page2_part_a = "% UNTOUCHED_ARRAY_PART_A\nBT /F1 12 Tf 1 0 0 1 72 700 Tm (Part A) Tj ET\n";
    let page2_part_b = "% UNTOUCHED_ARRAY_PART_B\nBT /F1 12 Tf 1 0 0 1 72 660 Tm (Part B) Tj ET\n";

    let pdf = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (
                2,
                b"<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R 6 0 R] /Count 4 >>".to_vec(),
            ),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 10 0 R >> >> /Contents 7 0 R >>".to_vec(),
            ),
            (
                4,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 10 0 R >> >> /Contents 8 0 R >>".to_vec(),
            ),
            (
                5,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 10 0 R >> >> /Contents [9 0 R 11 0 R] >>".to_vec(),
            ),
            (
                6,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 10 0 R >> >> >>".to_vec(),
            ),
            (7, stream_body("", page0_content)),
            (8, stream_body("", page1_raw)),
            (9, stream_body("", page2_part_a)),
            (
                10,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
            ),
            (11, stream_body("", page2_part_b)),
        ],
        "",
    );

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let target = session
        .list_text_nodes(0)
        .expect("list page 0 nodes")
        .into_iter()
        .find(|n| n.text.contains("Page zero editable"))
        .expect("page 0 node");
    session
        .replace_text(
            0,
            &target.id,
            "Page zero updated".to_string(),
            "Page zero updated".len(),
            None,
            1000,
        )
        .expect("edit page 0");

    let saved = session
        .compile_save(SaveMode::FullOptimize)
        .expect("full optimize save");
    let (reader, saved_pdf) = parse(&saved);
    assert_eq!(reader.page_count(), 4);

    // Page 1: single indirect stream ref must be copied verbatim (no /Filter added by flate_compress).
    let page1_obj = reader
        .read_object(
            saved_pdf,
            reader.page(saved_pdf, 1).expect("page 1").obj_num,
        )
        .expect("page 1 obj");
    let page1_contents = page1_obj
        .as_dict()
        .and_then(|d| d.get("Contents"))
        .expect("page 1 /Contents");
    let CosValue::Ref(p1_stream_num, _) = *page1_contents else {
        panic!("expected single indirect stream ref on page 1, got {page1_contents:?}");
    };
    let Some(CosValue::Stream { dict, data_range }) = reader.read_object(saved_pdf, p1_stream_num)
    else {
        panic!("expected stream object for page 1");
    };
    assert!(
        !dict.contains_key("Filter"),
        "untouched page 1 stream must not be recompressed with FlateDecode"
    );
    assert_eq!(
        &saved_pdf[data_range.0..data_range.1],
        page1_raw.as_bytes(),
        "untouched page 1 raw stream bytes must be copied verbatim"
    );

    // Page 2: multi-stream /Contents array must preserve array structure and copy each stream verbatim.
    let page2_obj = reader
        .read_object(
            saved_pdf,
            reader.page(saved_pdf, 2).expect("page 2").obj_num,
        )
        .expect("page 2 obj");
    let page2_contents = page2_obj
        .as_dict()
        .and_then(|d| d.get("Contents"))
        .expect("page 2 /Contents");
    let CosValue::Array(items) = page2_contents else {
        panic!("expected /Contents array on page 2, got {page2_contents:?}");
    };
    assert_eq!(
        items.len(),
        2,
        "multi-stream /Contents array must keep both streams"
    );
    for (item, expected_raw) in items.iter().zip([page2_part_a, page2_part_b]) {
        let CosValue::Ref(stream_num, _) = *item else {
            panic!("expected stream ref in /Contents array, got {item:?}");
        };
        let Some(CosValue::Stream { dict, data_range }) = reader.read_object(saved_pdf, stream_num)
        else {
            panic!("expected stream object for page 2 array item");
        };
        assert!(
            !dict.contains_key("Filter"),
            "untouched page 2 array stream must not be recompressed"
        );
        assert_eq!(
            &saved_pdf[data_range.0..data_range.1],
            expected_raw.as_bytes(),
            "untouched page 2 array stream bytes must be copied verbatim"
        );
    }

    // Page 3: absent /Contents must remain cleanly omitted.
    let page3_obj = reader
        .read_object(
            saved_pdf,
            reader.page(saved_pdf, 3).expect("page 3").obj_num,
        )
        .expect("page 3 obj");
    assert!(
        !page3_obj
            .as_dict()
            .expect("page 3 dict")
            .contains_key("Contents"),
        "untouched page without /Contents must not gain a synthetic /Contents entry"
    );

    // Reopen independently to confirm all 4 pages parse and expose expected text.
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    assert!(
        reopened
            .list_text_nodes(0)
            .expect("p0")
            .iter()
            .any(|n| n.text.contains("Page zero updated"))
    );
    assert!(
        reopened
            .list_text_nodes(1)
            .expect("p1")
            .iter()
            .any(|n| n.text.contains("Page one untouched"))
    );
    let p2_nodes = reopened.list_text_nodes(2).expect("p2");
    assert!(p2_nodes.iter().any(|n| n.text.contains("Part A")));
    assert!(p2_nodes.iter().any(|n| n.text.contains("Part B")));
    assert!(reopened.list_text_nodes(3).expect("p3").is_empty());
}

#[test]
fn full_optimize_rewrites_and_redacts_form_xobjects_in_single_pass() {
    let page0_content = "q /FmOwn Do Q\nq /FmInherit Do Q\n";
    let own_form_content = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (OwnForm public) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 660 Tm (OWN_FORM_SECRET_PAYLOAD) Tj ET\n",
    );
    let inherit_form_content = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 600 Tm (InheritForm public) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 560 Tm (INHERIT_FORM_SECRET_PAYLOAD) Tj ET\n",
    );
    let page1_raw =
        "% PAGE1_UNTOUCHED_FORM_DOC\nBT /F1 12 Tf 1 0 0 1 72 700 Tm (Untouched page two) Tj ET\n";

    let build_form_fixture = || {
        build_pdf(
            vec![
                (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
                (2, b"<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>".to_vec()),
                (
                    3,
                    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 6 0 R >> /XObject << /FmOwn 7 0 R /FmInherit 8 0 R >> >> /Contents 5 0 R >>".to_vec(),
                ),
                (
                    4,
                    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 6 0 R >> >> /Contents 9 0 R >>".to_vec(),
                ),
                (5, stream_body("", page0_content)),
                (
                    6,
                    b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
                ),
                (
                    7,
                    stream_body(
                        "/Type /XObject /Subtype /Form /BBox [0 0 612 792] /Resources << /Font << /F1 6 0 R >> >>",
                        own_form_content,
                    ),
                ),
                (
                    8,
                    stream_body(
                        "/Type /XObject /Subtype /Form /BBox [0 0 612 792]",
                        inherit_form_content,
                    ),
                ),
                (9, stream_body("", page1_raw)),
            ],
            "",
        )
    };

    // 1. Edit text inside a Form XObject and save with SaveMode::FullOptimize.
    {
        let mut session = PdfSession::open(Arc::new(build_form_fixture()), None).expect("open");
        let target = session
            .list_text_nodes(0)
            .expect("list page 0")
            .into_iter()
            .find(|n| n.text.contains("OwnForm public"))
            .expect("OwnForm public node");
        session
            .replace_text(
                0,
                &target.id,
                "OwnForm edited".to_string(),
                "OwnForm edited".len(),
                None,
                1000,
            )
            .expect("edit form text");

        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("full optimize form edit");
        assert_eq!(
            String::from_utf8_lossy(&saved).matches("%%EOF").count(),
            1,
            "FullOptimize must emit a single compacted revision"
        );
        let (reader, saved_pdf) = parse(&saved);
        // Untouched page 1 must still be copied verbatim without recompression.
        let p1_obj = reader
            .read_object(
                saved_pdf,
                reader.page(saved_pdf, 1).expect("page 1").obj_num,
            )
            .expect("page 1 obj");
        let CosValue::Ref(p1_stream_num, _) = *p1_obj
            .as_dict()
            .and_then(|d| d.get("Contents"))
            .expect("p1 contents")
        else {
            panic!("expected ref for page 1 /Contents");
        };
        let Some(CosValue::Stream { dict, data_range }) =
            reader.read_object(saved_pdf, p1_stream_num)
        else {
            panic!("expected stream for page 1");
        };
        assert!(!dict.contains_key("Filter"));
        assert_eq!(&saved_pdf[data_range.0..data_range.1], page1_raw.as_bytes());

        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen edited form pdf");
        let nodes = reopened.list_text_nodes(0).expect("reopened p0");
        assert!(nodes.iter().any(|n| n.text.contains("OwnForm edited")));
        assert!(nodes.iter().any(|n| n.text.contains("InheritForm public")));
    }

    // 2. Redact text inside both own-resource and inherited-resource Form XObjects.
    {
        let mut session = PdfSession::open(Arc::new(build_form_fixture()), None).expect("open");
        let nodes = session.list_text_nodes(0).expect("list page 0");
        for needle in ["OWN_FORM_SECRET_PAYLOAD", "INHERIT_FORM_SECRET_PAYLOAD"] {
            let secret = nodes
                .iter()
                .find(|n| n.text.contains(needle))
                .unwrap_or_else(|| panic!("missing secret node {needle}"));
            let rect = mattar_core::scene::PdfRect {
                left: secret.left_pt - 2.0,
                top: secret.top_pt - 2.0,
                right: secret.right_pt + 2.0,
                bottom: secret.bottom_pt + 2.0,
            };
            session
                .redact_region(0, rect, 0xFF00_0000, 1000)
                .expect("redact form text");
        }

        // Request Incremental; redaction must automatically upgrade to single-pass FullOptimize.
        let saved = session
            .compile_save(SaveMode::Incremental)
            .expect("redaction save");
        let saved_lossy = String::from_utf8_lossy(&saved);
        assert_eq!(
            saved_lossy.matches("%%EOF").count(),
            1,
            "redaction must produce a single compacted PDF revision"
        );

        let (reader, saved_pdf) = parse(&saved);
        let all_strings = collect_strings(&reader, saved_pdf);
        for forbidden in ["OWN_FORM_SECRET_PAYLOAD", "INHERIT_FORM_SECRET_PAYLOAD"] {
            assert!(
                !saved_lossy.contains(forbidden) && !all_strings.contains(forbidden),
                "redacted Form XObject secret {forbidden} survived in saved PDF"
            );
        }

        // Verify the rewritten inherited-resource Form XObject has no back-reference to parent forms.
        let page0 = reader.page(saved_pdf, 0).expect("page 0");
        let xobjects = page0
            .resources
            .get("XObject")
            .and_then(|v| reader.resolve(saved_pdf, v))
            .and_then(|v| v.as_dict().cloned())
            .expect("page 0 /XObject");
        let inherit_form = reader
            .resolve(saved_pdf, xobjects.get("FmInherit").expect("FmInherit"))
            .expect("resolved FmInherit");
        if let Some(form_res) = inherit_form
            .as_dict()
            .and_then(|d| d.get("Resources"))
            .and_then(|v| reader.resolve(saved_pdf, v))
            .and_then(|v| v.as_dict().cloned())
            && let Some(inner_xobjs) = form_res
                .get("XObject")
                .and_then(|v| reader.resolve(saved_pdf, v))
                .and_then(|v| v.as_dict().cloned())
        {
            assert!(
                !inner_xobjs.contains_key("FmInherit") && !inner_xobjs.contains_key("FmOwn"),
                "rewritten Form XObject must not retain back-references to parent Form XObjects: {inner_xobjs:?}"
            );
        }

        // Reopen independently and verify public text survived while secrets are gone.
        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen redacted pdf");
        let reopened_nodes = reopened.list_text_nodes(0).expect("reopened p0");
        assert!(
            reopened_nodes
                .iter()
                .any(|n| n.text.contains("OwnForm public"))
        );
        assert!(
            reopened_nodes
                .iter()
                .any(|n| n.text.contains("InheritForm public"))
        );
        assert!(
            !reopened_nodes
                .iter()
                .any(|n| n.text.contains("OWN_FORM_SECRET_PAYLOAD")
                    || n.text.contains("INHERIT_FORM_SECRET_PAYLOAD"))
        );
    }
}

#[test]
fn redaction_clips_stroke_segments_and_keeps_outer_flanks() {
    use mattar_core::scene::{PdfRect, SceneNode, VectorPathSegment};

    // 200x200 page (visual y = 200 - pdf y):
    // - Horizontal line from x=20..180 at y=100 (stroke only, width 1.0)
    // - Closed stroked rectangle [20..180, 140..180] in visual coords (pdf y: 20..60)
    // - Horizontal cubic curve from (20, 40) to (180, 40) in visual coords (pdf y: 160)
    let content = concat!(
        "q 0 0 0 RG 1 w 20 100 m 180 100 l S Q\n",
        "q 0 0 0 RG 1 w 20 20 160 40 re S Q\n",
        "q 0 0 0 RG 1 w 20 160 m 70 160 130 160 180 160 c S Q\n",
    );
    let pdf = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", content)),
        ],
        "",
    );

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open stroke pdf");
    // Redact x in [80, 120] across the horizontal line (y=100), top edge of rect (y=140), and curve (y=40).
    for rect in [
        PdfRect {
            left: 80.0,
            top: 90.0,
            right: 120.0,
            bottom: 110.0,
        },
        PdfRect {
            left: 80.0,
            top: 135.0,
            right: 120.0,
            bottom: 145.0,
        },
        PdfRect {
            left: 80.0,
            top: 30.0,
            right: 120.0,
            bottom: 50.0,
        },
    ] {
        let (_, stripped) = session
            .redact_region(0, rect, 0xFF00_0000, 1000)
            .expect("redact stroke");
        assert_eq!(stripped, 1);
    }

    let scene = session.get_page_scene(0).expect("scene");
    let non_redact_paths: Vec<_> = scene
        .root
        .children
        .iter()
        .filter_map(|c| match c.as_ref() {
            SceneNode::VectorPath(vp) if !vp.id.starts_with("p0_redact_") => Some(vp),
            _ => None,
        })
        .collect();
    assert_eq!(
        non_redact_paths.len(),
        3,
        "all three stroke paths should survive partially clipped"
    );

    // Check line path split into two disjoint horizontal flanking segments.
    let line_vp = non_redact_paths
        .iter()
        .find(|vp| vp.bounds_pt.top >= 98.0 && vp.bounds_pt.bottom <= 102.0)
        .expect("clipped horizontal line");
    assert_eq!(
        line_vp
            .segments
            .iter()
            .filter(|s| matches!(s, VectorPathSegment::LineTo { .. }))
            .count(),
        2,
        "line crossing redaction box must keep both outer segments: {:?}",
        line_vp.segments
    );
    assert!(
        line_vp.segments.iter().all(|s| match *s {
            VectorPathSegment::MoveTo { x, .. } | VectorPathSegment::LineTo { x, .. } => {
                !(80.5..119.5).contains(&x)
            }
            _ => true,
        }),
        "no clipped line endpoint may lie inside the redaction box: {:?}",
        line_vp.segments
    );

    // Closed rectangle had its top edge split, so `Close` must not survive to bridge the gap.
    let rect_vp = non_redact_paths
        .iter()
        .find(|vp| vp.bounds_pt.bottom >= 175.0)
        .expect("clipped rect");
    assert!(
        !rect_vp
            .segments
            .iter()
            .any(|s| matches!(s, VectorPathSegment::Close)),
        "clipped closed subpath must omit Close so it does not bridge the redacted gap"
    );

    // Save with FullOptimize and independently reopen to confirm clipped segments persist in PDF bytes.
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save clipped strokes");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen clipped strokes");
    let reopened_scene = reopened.ensure_page_scene(0).expect("reopened scene");
    let reopened_line_count = reopened_scene
        .root
        .children
        .iter()
        .filter_map(|c| match c.as_ref() {
            SceneNode::VectorPath(vp)
                if !vp.id.starts_with("p0_redact_")
                    && vp.bounds_pt.top >= 98.0
                    && vp.bounds_pt.bottom <= 102.0 =>
            {
                Some(
                    vp.segments
                        .iter()
                        .filter(|s| matches!(s, VectorPathSegment::LineTo { .. }))
                        .count(),
                )
            }
            _ => None,
        })
        .sum::<usize>();
    assert_eq!(
        reopened_line_count, 2,
        "reopened PDF must preserve both flanking outer line segments"
    );
    // Curve must also leave an empty interior gap in [80, 120].
    let reopened_curve = reopened_scene
        .root
        .children
        .iter()
        .find_map(|c| match c.as_ref() {
            SceneNode::VectorPath(vp)
                if !vp.id.starts_with("p0_redact_")
                    && vp.bounds_pt.top >= 38.0
                    && vp.bounds_pt.bottom <= 42.0 =>
            {
                Some(vp)
            }
            _ => None,
        })
        .expect("reopened curve");
    assert!(
        !reopened_curve.segments.is_empty(),
        "uncovered flanking parts of cubic curve must survive"
    );
    assert!(
        reopened_curve.segments.iter().all(|s| match *s {
            VectorPathSegment::MoveTo { x, .. } | VectorPathSegment::LineTo { x, .. } => {
                !(80.5..119.5).contains(&x)
            }
            VectorPathSegment::CubicTo { x1, x2, x3, .. } => {
                !(80.5..119.5).contains(&x1)
                    && !(80.5..119.5).contains(&x2)
                    && !(80.5..119.5).contains(&x3)
            }
            VectorPathSegment::Close => true,
        }),
        "no curve point may remain inside the redaction box: {:?}",
        reopened_curve.segments
    );
}

#[test]
fn redaction_partially_masks_raw_and_flate_images_and_removes_undecodable_or_full() {
    use mattar_core::scene::PdfRect;

    // 1. 4x4 RGB raw image drawn at PDF [10, 100, 50, 140] -> visual [10, 60, 50, 100].
    //    Each pixel is 10x10 pt; row 0 is top (visual y 60..70).
    let mut rgb_pixels = Vec::with_capacity(4 * 4 * 3);
    for r in 0..4u8 {
        for c in 0..4u8 {
            if r < 2 && c < 2 {
                // Sensitive top-left 2x2 quadrant canary.
                rgb_pixels.extend_from_slice(&[201, 202, 203]);
            } else {
                // Unique preserved pixel values.
                rgb_pixels.extend_from_slice(&[10 + r * 20, 20 + c * 20, 30 + (r + c) * 10]);
            }
        }
    }
    let pdf_rgb = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 40 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceRGB /BitsPerComponent 8",
                    &rgb_pixels,
                ),
            ),
        ],
        "",
    );
    let mut session = PdfSession::open(Arc::new(pdf_rgb), None).expect("open rgb pdf");
    let (_, stripped) = session
        .redact_region(
            0,
            PdfRect {
                left: 10.0,
                top: 60.0,
                right: 30.0,
                bottom: 80.0,
            },
            0xFFFF_0000,
            1000,
        )
        .expect("partial redact rgb");
    assert_eq!(stripped, 1);

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save partial rgb");
    let (reader, saved_pdf) = parse(&saved);
    let page = reader.page(saved_pdf, 0).expect("page 0");
    let xobjs = reader
        .resolve(saved_pdf, page.resources.get("XObject").expect("XObject"))
        .and_then(|v| v.as_dict().cloned())
        .expect("xobjects dict");
    assert_eq!(
        xobjs.len(),
        1,
        "only the masked image XObject must remain (unredacted /Im1 pruned): {xobjs:?}"
    );
    let (_name, masked_ref) = xobjs.iter().next().expect("masked entry");
    let masked_obj = reader
        .resolve(saved_pdf, masked_ref)
        .expect("masked image stream");
    let decoded = reader
        .decode_stream(saved_pdf, &masked_obj)
        .expect("decode masked rgb");
    assert_eq!(decoded.len(), 4 * 4 * 3);
    assert!(
        !decoded.windows(3).any(|w| w == [201, 202, 203]),
        "sensitive RGB canary pixels must be overwritten"
    );
    for r in 0..4usize {
        for c in 0..4usize {
            let off = (r * 4 + c) * 3;
            if r < 2 && c < 2 {
                assert_eq!(&decoded[off..off + 3], &[0xFF, 0x00, 0x00]);
            } else {
                assert_eq!(
                    &decoded[off..off + 3],
                    &rgb_pixels[off..off + 3],
                    "uncovered pixel ({r},{c}) must be preserved untouched"
                );
            }
        }
    }

    // 2. 4x4 Grayscale FlateDecode partial redaction.
    let mut gray_pixels = Vec::with_capacity(16);
    for r in 0..4u8 {
        for c in 0..4u8 {
            gray_pixels.push(if r >= 2 && c >= 2 {
                233
            } else {
                10 + r * 16 + c
            });
        }
    }
    let mut encoder = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::default());
    std::io::Write::write_all(&mut encoder, &gray_pixels).expect("flate write");
    let gray_compressed = encoder.finish().expect("flate finish");
    let pdf_gray = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 40 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /FlateDecode",
                    &gray_compressed,
                ),
            ),
        ],
        "",
    );
    let mut gray_session = PdfSession::open(Arc::new(pdf_gray), None).expect("open gray pdf");
    gray_session
        .redact_region(
            0,
            PdfRect {
                left: 30.0,
                top: 80.0,
                right: 50.0,
                bottom: 100.0,
            },
            0xFF00_0000,
            1000,
        )
        .expect("partial redact gray");
    let saved_gray = gray_session
        .compile_save(SaveMode::FullOptimize)
        .expect("save partial gray");
    let (g_reader, g_pdf) = parse(&saved_gray);
    let g_xobjs = g_reader
        .resolve(
            g_pdf,
            g_reader
                .page(g_pdf, 0)
                .expect("p0")
                .resources
                .get("XObject")
                .expect("XObject"),
        )
        .and_then(|v| v.as_dict().cloned())
        .expect("gray xobjs");
    let (_gname, g_ref) = g_xobjs.iter().next().expect("gray masked entry");
    let g_decoded = g_reader
        .decode_stream(g_pdf, &g_reader.resolve(g_pdf, g_ref).expect("gray obj"))
        .expect("decode masked gray");
    for r in 0..4usize {
        for c in 0..4usize {
            let idx = r * 4 + c;
            if r >= 2 && c >= 2 {
                assert_eq!(g_decoded[idx], 0);
            } else {
                assert_eq!(g_decoded[idx], gray_pixels[idx]);
            }
        }
    }

    // 3. Undecodable image (DCTDecode) with only 25% overlap must fall back to full removal.
    let jpeg_canary = b"UNDECODABLE_JPEG_CANARY_BYTES";
    let pdf_jpeg = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 40 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode",
                    jpeg_canary,
                ),
            ),
        ],
        "",
    );
    let mut jpeg_session = PdfSession::open(Arc::new(pdf_jpeg), None).expect("open jpeg pdf");
    let (_, jpeg_stripped) = jpeg_session
        .redact_region(
            0,
            PdfRect {
                left: 10.0,
                top: 60.0,
                right: 30.0,
                bottom: 80.0,
            },
            0xFF00_0000,
            1000,
        )
        .expect("redact jpeg");
    assert_eq!(jpeg_stripped, 1);
    let saved_jpeg = jpeg_session
        .compile_save(SaveMode::FullOptimize)
        .expect("save jpeg");
    assert!(
        !saved_jpeg
            .windows(jpeg_canary.len())
            .any(|w| w == jpeg_canary),
        "undecodable compressed image must be completely removed on partial overlap"
    );

    // 4. >= 90% coverage on a decodable image removes the entire image XObject.
    let mut full_session = PdfSession::open(Arc::new(build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 40 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceRGB /BitsPerComponent 8",
                    &rgb_pixels,
                ),
            ),
        ],
        "",
    )), None).expect("open full cover rgb");
    full_session
        .redact_region(
            0,
            PdfRect {
                left: 10.0,
                top: 60.0,
                right: 50.0,
                bottom: 98.0,
            },
            0xFF00_0000,
            1000,
        )
        .expect("full cover redact");
    let saved_full = full_session
        .compile_save(SaveMode::FullOptimize)
        .expect("save full cover");
    let (f_reader, f_pdf) = parse(&saved_full);
    assert!(
        !f_reader
            .page(f_pdf, 0)
            .expect("p0")
            .resources
            .contains_key("XObject"),
        ">= 90% covered image must be removed completely"
    );
}

#[test]
fn redaction_preserves_hairline_grazing_annotations_and_fields_and_strips_real_overlaps() {
    use mattar_core::scene::PdfRect;

    // 200x200 page; redaction visual rect [50, 50, 100, 100] == PDF rect [50, 100, 100, 150].
    let pdf = build_pdf(
        vec![
            (
                1,
                b"<< /Type /Catalog /Pages 2 0 R /AcroForm 10 0 R >>".to_vec(),
            ),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << >> /Contents 4 0 R /Annots [5 0 R 6 0 R 7 0 R 8 0 R 9 0 R] >>".to_vec(),
            ),
            (4, stream_body("", "")),
            // 5: hairline graze (0.3pt horizontal overlap) -> KEEP
            (
                5,
                b"<< /Type /Annot /Subtype /Text /Rect [99.7 100 140 150] /Contents (GRAZE_ANNOT_KEEP) /P 3 0 R >>".to_vec(),
            ),
            // 6: exact edge touch (0.0pt overlap) -> KEEP
            (
                6,
                b"<< /Type /Annot /Subtype /Text /Rect [100 100 140 150] /Contents (TOUCH_ANNOT_KEEP) /P 3 0 R >>".to_vec(),
            ),
            // 7: meaningful overlap (2.0pt on both axes) -> STRIP
            (
                7,
                b"<< /Type /Annot /Subtype /Text /Rect [98 148 140 170] /Contents (OVERLAP_ANNOT_STRIP) /P 3 0 R >>".to_vec(),
            ),
            // 8: widget field grazing by 0.3pt -> KEEP
            (
                8,
                b"<< /Type /Annot /Subtype /Widget /FT /Tx /T (graze_field) /Rect [10 100 50.3 150] /P 3 0 R /V (GRAZE_FIELD_KEEP) >>".to_vec(),
            ),
            // 9: widget field overlapping by 2.0pt -> STRIP
            (
                9,
                b"<< /Type /Annot /Subtype /Widget /FT /Tx /T (overlap_field) /Rect [10 100 52 150] /P 3 0 R /V (OVERLAP_FIELD_STRIP) >>".to_vec(),
            ),
            (10, b"<< /Fields [8 0 R 9 0 R] >>".to_vec()),
        ],
        "",
    );

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open annot pdf");
    session
        .redact_region(
            0,
            PdfRect {
                left: 50.0,
                top: 50.0,
                right: 100.0,
                bottom: 100.0,
            },
            0xFF00_0000,
            1000,
        )
        .expect("redact");
    let saved = session
        .compile_save(SaveMode::FullOptimize)
        .expect("save annot redaction");
    let (reader, saved_pdf) = parse(&saved);
    let strings = collect_strings(&reader, saved_pdf);

    for keep in ["GRAZE_ANNOT_KEEP", "TOUCH_ANNOT_KEEP", "GRAZE_FIELD_KEEP"] {
        assert!(strings.contains(keep), "expected {keep} to survive");
    }
    for strip in ["OVERLAP_ANNOT_STRIP", "OVERLAP_FIELD_STRIP"] {
        assert!(!strings.contains(strip), "expected {strip} to be removed");
    }
    assert_eq!(page_annotations(&reader, saved_pdf).len(), 3);
    let cat = catalog(&reader, saved_pdf);
    let acroform = resolved_dict(&reader, saved_pdf, &cat["AcroForm"]);
    let fields = reader
        .resolve(saved_pdf, &acroform["Fields"])
        .and_then(|v| v.as_array().map(|a| a.to_vec()))
        .expect("fields");
    assert_eq!(fields.len(), 1);
}

/// Minimal pure-Rust baseline JPEG encoder for 8x8-block-aligned test fixtures.
/// Encodes constant-per-8x8-block images (1-comp Gray, 3-comp YCbCr/RGB, or 4-comp CMYK)
/// with standard DC Huffman tables (all AC coefficients zero) and optional Adobe APP14 marker.
fn encode_block_jpeg(
    blocks_x: usize,
    blocks_y: usize,
    comps: usize,
    adobe_transform: Option<u8>,
    block_values: impl Fn(usize, usize, usize) -> u8,
) -> Vec<u8> {
    let width = (blocks_x * 8) as u16;
    let height = (blocks_y * 8) as u16;
    let mut out = Vec::new();
    // SOI
    out.extend_from_slice(&[0xFF, 0xD8]);
    // Optional Adobe APP14 marker
    if let Some(transform) = adobe_transform {
        out.extend_from_slice(&[0xFF, 0xEE, 0x00, 0x0E]);
        out.extend_from_slice(b"Adobe");
        out.extend_from_slice(&[0x00, 0x64, 0x00, 0x00, 0x00, 0x00, transform]);
    }
    // DQT: table 0, all 1s (lossless DC for constant 8x8 blocks)
    out.extend_from_slice(&[0xFF, 0xDB, 0x00, 0x43, 0x00]);
    out.extend_from_slice(&[1u8; 64]);
    // SOF0: baseline DCT, 8-bit
    let sof_len = (8 + comps * 3) as u16;
    out.extend_from_slice(&[0xFF, 0xC0]);
    out.extend_from_slice(&sof_len.to_be_bytes());
    out.push(8); // precision
    out.extend_from_slice(&height.to_be_bytes());
    out.extend_from_slice(&width.to_be_bytes());
    out.push(comps as u8);
    for c in 0..comps {
        out.push((c + 1) as u8); // component ID
        out.push(0x11); // 1x1 sampling
        out.push(0x00); // quant table 0
    }
    // DHT: DC table 0 (standard JPEG Annex K luminance DC table)
    let dc_bits: [u8; 16] = [0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0];
    let dc_vals: [u8; 12] = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11];
    let dht_dc_len = (2 + 1 + 16 + dc_vals.len()) as u16;
    out.extend_from_slice(&[0xFF, 0xC4]);
    out.extend_from_slice(&dht_dc_len.to_be_bytes());
    out.push(0x00); // DC table 0
    out.extend_from_slice(&dc_bits);
    out.extend_from_slice(&dc_vals);
    // DHT: AC table 0 (single symbol 0x00 = EOB with 1-bit code `0`)
    let mut ac_bits = [0u8; 16];
    ac_bits[0] = 1;
    let ac_vals = [0x00u8];
    let dht_ac_len = (2 + 1 + 16 + ac_vals.len()) as u16;
    out.extend_from_slice(&[0xFF, 0xC4]);
    out.extend_from_slice(&dht_ac_len.to_be_bytes());
    out.push(0x10); // AC table 0
    out.extend_from_slice(&ac_bits);
    out.extend_from_slice(&ac_vals);
    // SOS
    let sos_len = (6 + comps * 2) as u16;
    out.extend_from_slice(&[0xFF, 0xDA]);
    out.extend_from_slice(&sos_len.to_be_bytes());
    out.push(comps as u8);
    for c in 0..comps {
        out.push((c + 1) as u8);
        out.push(0x00); // DC table 0, AC table 0
    }
    out.extend_from_slice(&[0x00, 0x3F, 0x00]); // Ss=0, Se=63, Ah/Al=0

    // Standard DC Huffman codes matching dc_bits/dc_vals above:
    // cat 0: 00 (2)
    // cat 1: 010 (3), cat 2: 011 (3), cat 3: 100 (3), cat 4: 101 (3), cat 5: 110 (3)
    // cat 6: 1110 (4), cat 7: 11110 (5), cat 8: 111110 (6), cat 9: 1111110 (7),
    // cat 10: 11111110 (8), cat 11: 111111110 (9)
    let dc_codes: [(u16, u8); 12] = [
        (0b00, 2),
        (0b010, 3),
        (0b011, 3),
        (0b100, 3),
        (0b101, 3),
        (0b110, 3),
        (0b1110, 4),
        (0b11110, 5),
        (0b111110, 6),
        (0b1111110, 7),
        (0b11111110, 8),
        (0b111111110, 9),
    ];

    let mut bit_buf: u32 = 0;
    let mut bit_count: u8 = 0;
    let write_bits =
        |bit_buf: &mut u32, bit_count: &mut u8, val: u16, nbits: u8, dst: &mut Vec<u8>| {
            *bit_buf = (*bit_buf << nbits) | u32::from(val);
            *bit_count += nbits;
            while *bit_count >= 8 {
                *bit_count -= 8;
                let byte = ((*bit_buf >> *bit_count) & 0xFF) as u8;
                dst.push(byte);
                if byte == 0xFF {
                    dst.push(0x00); // byte stuffing
                }
            }
        };

    let mut prev_dc = vec![0i32; comps];
    for by in 0..blocks_y {
        for bx in 0..blocks_x {
            for (c, prev) in prev_dc.iter_mut().enumerate().take(comps) {
                let sample = i32::from(block_values(bx, by, c));
                // For a constant 8x8 block with quant=1, DCT DC coefficient = (sample - 128) * 8.
                let dc = (sample - 128) * 8;
                let diff = dc - *prev;
                *prev = dc;
                let abs_diff = diff.unsigned_abs();
                let cat = if abs_diff == 0 {
                    0u8
                } else {
                    (32 - abs_diff.leading_zeros()) as u8
                };
                let (code, len) = dc_codes[usize::from(cat)];
                write_bits(&mut bit_buf, &mut bit_count, code, len, &mut out);
                if cat > 0 {
                    let bits = if diff > 0 {
                        diff as u16
                    } else {
                        ((1i32 << cat) - 1 + diff) as u16
                    };
                    write_bits(&mut bit_buf, &mut bit_count, bits, cat, &mut out);
                }
                // AC EOB (code 0, 1 bit)
                write_bits(&mut bit_buf, &mut bit_count, 0, 1, &mut out);
            }
        }
    }
    if bit_count > 0 {
        let pad = 8 - bit_count;
        write_bits(
            &mut bit_buf,
            &mut bit_count,
            (1u16 << pad) - 1,
            pad,
            &mut out,
        );
    }
    // EOI
    out.extend_from_slice(&[0xFF, 0xD9]);
    out
}

#[test]
fn preview_page_redacts_top_level_image_and_handles_multi_image_object_collisions() {
    use mattar_core::scene::PdfRect;
    // Case 1: Original image is at obj 9 0 R, while obj 5 0 R in the original PDF is a
    // non-image dictionary. Preview template pre-remaps /Im1 to preview obj 5 0 R.
    let mut rgb_a = Vec::with_capacity(4 * 4 * 3);
    for r in 0..4u8 {
        for c in 0..4u8 {
            rgb_a.extend_from_slice(&[10 + r * 15, 180 + c * 10, 40]);
        }
    }
    let pdf_mismatch = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 9 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 40 0 0 40 10 100 cm /Im1 Do Q\n")),
            (5, b"<< /Producer (NonImageObjectAt5) >>".to_vec()),
            (
                9,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceRGB /BitsPerComponent 8",
                    &rgb_a,
                ),
            ),
        ],
        "",
    );
    let mut session = PdfSession::open(Arc::new(pdf_mismatch), None).expect("open mismatch pdf");
    // Prime preview template cache before redaction.
    let _ = session.compile_preview_page(0).expect("initial preview");
    session
        .redact_region(
            0,
            PdfRect {
                left: 10.0,
                top: 60.0,
                right: 30.0,
                bottom: 80.0,
            },
            0xFF00_0000,
            1000,
        )
        .expect("partial redact");
    let preview_bytes = session
        .compile_preview_page(0)
        .expect("preview with redacted top-level image must succeed");
    let full_bytes = session
        .compile_save(SaveMode::FullOptimize)
        .expect("full save");

    let (prev_reader, prev_slice) = parse(&preview_bytes.pdf_bytes);
    let prev_page = prev_reader.page(prev_slice, 0).expect("prev page 0");
    let prev_xobjs = prev_reader
        .resolve(
            prev_slice,
            prev_page.resources.get("XObject").expect("XObject"),
        )
        .and_then(|v| v.as_dict().cloned())
        .expect("prev xobjs");
    let prev_masked_ref = prev_xobjs
        .iter()
        .find(|(k, _)| k.starts_with("MattarImg"))
        .map(|(_, v)| v.clone())
        .expect("preview must bind MattarImg alias");
    let prev_masked_obj = prev_reader
        .resolve(prev_slice, &prev_masked_ref)
        .expect("prev masked stream");
    let prev_pixels = prev_reader
        .decode_stream(prev_slice, &prev_masked_obj)
        .expect("decode prev pixels");

    let (full_reader, full_slice) = parse(&full_bytes);
    let full_page = full_reader.page(full_slice, 0).expect("full page 0");
    let full_xobjs = full_reader
        .resolve(
            full_slice,
            full_page.resources.get("XObject").expect("XObject"),
        )
        .and_then(|v| v.as_dict().cloned())
        .expect("full xobjs");
    let full_masked_ref = full_xobjs
        .iter()
        .find(|(k, _)| k.starts_with("MattarImg"))
        .map(|(_, v)| v.clone())
        .expect("full save must bind MattarImg alias");
    let full_masked_obj = full_reader
        .resolve(full_slice, &full_masked_ref)
        .expect("full masked stream");
    let full_pixels = full_reader
        .decode_stream(full_slice, &full_masked_obj)
        .expect("decode full pixels");
    assert_eq!(
        prev_pixels, full_pixels,
        "preview redacted image pixels must match full save exactly"
    );

    // Case 2: Multi-image object-number collision.
    // Preview template remaps /ImA -> obj 5, /ImB -> obj 6.
    // Original PDF has /ImA at obj 6 (green) and /ImB at obj 7 (blue).
    // Redacting /ImB must decode original obj 7 (blue), NOT colliding obj 6 (green).
    let green_pixels: Vec<u8> = [0u8, 210, 0].repeat(16);
    let blue_pixels: Vec<u8> = [0u8, 0, 220].repeat(16);
    let pdf_collision = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /ImA 6 0 R /ImB 7 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (
                4,
                stream_body(
                    "",
                    "q 40 0 0 40 10 100 cm /ImA Do Q\nq 40 0 0 40 100 100 cm /ImB Do Q\n",
                ),
            ),
            (
                6,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceRGB /BitsPerComponent 8",
                    &green_pixels,
                ),
            ),
            (
                7,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceRGB /BitsPerComponent 8",
                    &blue_pixels,
                ),
            ),
        ],
        "",
    );
    let mut session2 = PdfSession::open(Arc::new(pdf_collision), None).expect("open collision pdf");
    let _ = session2
        .compile_preview_page(0)
        .expect("initial collision preview");
    // Redact only the top-left quadrant of /ImB (visual x: 100..120, y: 60..80).
    session2
        .redact_region(
            0,
            PdfRect {
                left: 100.0,
                top: 60.0,
                right: 120.0,
                bottom: 80.0,
            },
            0xFFFF_0000,
            1000,
        )
        .expect("partial redact ImB");
    let preview2 = session2
        .compile_preview_page(0)
        .expect("preview with colliding image object numbers");
    let full2 = session2
        .compile_save(SaveMode::FullOptimize)
        .expect("full save collision");

    let (r2, s2) = parse(&preview2.pdf_bytes);
    let p2 = r2.page(s2, 0).expect("page 0");
    let xobjs2 = r2
        .resolve(s2, p2.resources.get("XObject").expect("XObject"))
        .and_then(|v| v.as_dict().cloned())
        .expect("xobjs2");
    let masked_ref2 = xobjs2
        .iter()
        .find(|(k, _)| k.starts_with("MattarImg"))
        .map(|(_, v)| v.clone())
        .expect("MattarImg alias");
    let masked_pixels2 = r2
        .decode_stream(s2, &r2.resolve(s2, &masked_ref2).expect("stream"))
        .expect("decode masked ImB");
    // Top-left (0,0) must be redacted red, bottom-right (3,3) must be untouched blue from ImB (NOT green from ImA!).
    assert_eq!(&masked_pixels2[0..3], &[0xFF, 0x00, 0x00]);
    let br_off = (3 * 4 + 3) * 3;
    assert_eq!(
        &masked_pixels2[br_off..br_off + 3],
        &[0, 0, 220],
        "untouched pixel of ImB must come from ImB (blue), not colliding ImA (green)"
    );

    let (rf2, sf2) = parse(&full2);
    let pf2 = rf2.page(sf2, 0).expect("full page 0");
    let xobjs_f2 = rf2
        .resolve(sf2, pf2.resources.get("XObject").expect("XObject"))
        .and_then(|v| v.as_dict().cloned())
        .expect("xobjs_f2");
    let full_masked_ref2 = xobjs_f2
        .iter()
        .find(|(k, _)| k.starts_with("MattarImg"))
        .map(|(_, v)| v.clone())
        .expect("full MattarImg alias");
    let full_masked_pixels2 = rf2
        .decode_stream(sf2, &rf2.resolve(sf2, &full_masked_ref2).expect("stream"))
        .expect("decode full masked ImB");
    assert_eq!(masked_pixels2, full_masked_pixels2);
}

#[test]
fn redaction_partially_masks_dct_gray_rgb_cmyk_and_chained_filters() {
    use mattar_core::scene::PdfRect;
    // 1. Grayscale 16x8 DCTDecode (left 8x8 = 230, right 8x8 = 40).
    let gray_jpeg = encode_block_jpeg(2, 1, 1, None, |bx, _by, _c| if bx == 0 { 230 } else { 40 });
    let pdf_gray = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 80 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 16 /Height 8 /ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /DCTDecode",
                    &gray_jpeg,
                ),
            ),
        ],
        "",
    );
    let mut session = PdfSession::open(Arc::new(pdf_gray), None).expect("open gray dct");
    session
        .redact_region(
            0,
            PdfRect {
                left: 10.0,
                top: 60.0,
                right: 45.0,
                bottom: 100.0,
            },
            0xFF00_0000,
            1000,
        )
        .expect("redact gray dct");
    let saved = session
        .compile_save(SaveMode::FullOptimize)
        .expect("save gray dct");
    let (reader, slice) = parse(&saved);
    let page = reader.page(slice, 0).expect("page 0");
    let xobjs = reader
        .resolve(slice, page.resources.get("XObject").expect("XObject"))
        .and_then(|v| v.as_dict().cloned())
        .expect("xobjs");
    assert_eq!(
        xobjs.len(),
        1,
        "grayscale DCT image must be masked, not deleted"
    );
    let masked = reader
        .resolve(slice, xobjs.values().next().expect("ref"))
        .expect("stream");
    let dict = masked.as_dict().expect("dict");
    assert_eq!(
        dict.get("Filter").and_then(|v| v.as_name()),
        Some("FlateDecode")
    );
    assert!(!dict.contains_key("DecodeParms"));
    let pixels = reader.decode_stream(slice, &masked).expect("decode");
    assert_eq!(pixels.len(), 16 * 8);
    // Left half overwritten to black (0), right half preserved (~40).
    assert_eq!(pixels[0], 0);
    assert!(
        (i16::from(pixels[12]) - 40).abs() <= 2,
        "got {}",
        pixels[12]
    );

    // 2. RGB 16x8 DCTDecode chained after FlateDecode + ASCIIHexDecode, with ColorTransform=0 (raw RGB).
    let rgb_raw_jpeg = encode_block_jpeg(2, 1, 3, None, |bx, _by, c| {
        if bx == 0 {
            [240, 20, 20][c]
        } else {
            [30, 60, 210][c]
        }
    });
    let mut flate_enc = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::default());
    std::io::Write::write_all(&mut flate_enc, &rgb_raw_jpeg).unwrap();
    let flated_jpeg = flate_enc.finish().unwrap();
    let mut hex_payload = String::with_capacity(flated_jpeg.len() * 2 + 1);
    for b in &flated_jpeg {
        use std::fmt::Write as _;
        let _ = write!(hex_payload, "{b:02X}");
    }
    hex_payload.push('>');
    let pdf_rgb_chained = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 80 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 16 /Height 8 /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter [/ASCIIHexDecode /FlateDecode /DCTDecode] /DecodeParms [null null << /ColorTransform 0 >>]",
                    hex_payload.as_bytes(),
                ),
            ),
        ],
        "",
    );
    let mut session_rgb =
        PdfSession::open(Arc::new(pdf_rgb_chained), None).expect("open chained rgb dct");
    session_rgb
        .redact_region(
            0,
            PdfRect {
                left: 10.0,
                top: 60.0,
                right: 45.0,
                bottom: 100.0,
            },
            0xFF00_FF00,
            1000,
        )
        .expect("redact chained rgb dct");
    let saved_rgb = session_rgb
        .compile_save(SaveMode::FullOptimize)
        .expect("save chained rgb dct");
    let (r_rgb, s_rgb) = parse(&saved_rgb);
    let xobjs_rgb = r_rgb
        .resolve(
            s_rgb,
            r_rgb
                .page(s_rgb, 0)
                .unwrap()
                .resources
                .get("XObject")
                .unwrap(),
        )
        .and_then(|v| v.as_dict().cloned())
        .unwrap();
    assert_eq!(xobjs_rgb.len(), 1);
    let masked_rgb = r_rgb
        .resolve(s_rgb, xobjs_rgb.values().next().unwrap())
        .unwrap();
    assert!(!masked_rgb.as_dict().unwrap().contains_key("DecodeParms"));
    let px_rgb = r_rgb.decode_stream(s_rgb, &masked_rgb).unwrap();
    assert_eq!(&px_rgb[0..3], &[0, 255, 0]);
    let right_off = 12 * 3;
    assert!((i16::from(px_rgb[right_off]) - 30).abs() <= 2);
    assert!((i16::from(px_rgb[right_off + 1]) - 60).abs() <= 2);
    assert!((i16::from(px_rgb[right_off + 2]) - 210).abs() <= 2);

    // 3. CMYK 16x8 DCTDecode with Adobe APP14 (transform=0, inverted Adobe CMYK) + /Decode [1 0 1 0 1 0 1 0].
    // True CMYK on right block: (20, 100, 180, 10) -> stored inverted in Adobe JPEG as (235, 155, 75, 245).
    let cmyk_jpeg = encode_block_jpeg(2, 1, 4, Some(0), |bx, _by, c| {
        if bx == 0 {
            [50, 50, 50, 50][c]
        } else {
            [235, 155, 75, 245][c]
        }
    });
    let pdf_cmyk = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 80 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 16 /Height 8 /ColorSpace /DeviceCMYK /BitsPerComponent 8 /Decode [1 0 1 0 1 0 1 0] /Filter /DCTDecode",
                    &cmyk_jpeg,
                ),
            ),
        ],
        "",
    );
    let mut session_cmyk = PdfSession::open(Arc::new(pdf_cmyk), None).expect("open cmyk dct");
    session_cmyk
        .redact_region(
            0,
            PdfRect {
                left: 10.0,
                top: 60.0,
                right: 45.0,
                bottom: 100.0,
            },
            0xFF00_0000,
            1000,
        )
        .expect("redact cmyk dct");
    let saved_cmyk = session_cmyk
        .compile_save(SaveMode::FullOptimize)
        .expect("save cmyk dct");
    let (r_cmyk, s_cmyk) = parse(&saved_cmyk);
    let xobjs_cmyk = r_cmyk
        .resolve(
            s_cmyk,
            r_cmyk
                .page(s_cmyk, 0)
                .unwrap()
                .resources
                .get("XObject")
                .unwrap(),
        )
        .and_then(|v| v.as_dict().cloned())
        .unwrap();
    assert_eq!(xobjs_cmyk.len(), 1);
    let masked_cmyk = r_cmyk
        .resolve(s_cmyk, xobjs_cmyk.values().next().unwrap())
        .unwrap();
    let cmyk_dict = masked_cmyk.as_dict().unwrap();
    assert!(
        !cmyk_dict.contains_key("Decode"),
        "normalized CMYK image should drop inverted /Decode array"
    );
    let px_cmyk = r_cmyk.decode_stream(s_cmyk, &masked_cmyk).unwrap();
    // Redacted black in DeviceCMYK is (0, 0, 0, 255).
    assert_eq!(&px_cmyk[0..4], &[0, 0, 0, 255]);
    // Untouched right pixel must be uninverted true CMYK (20, 100, 180, 10).
    let right_cmyk = 12 * 4;
    assert!((i16::from(px_cmyk[right_cmyk]) - 20).abs() <= 2);
    assert!((i16::from(px_cmyk[right_cmyk + 1]) - 100).abs() <= 2);
    assert!((i16::from(px_cmyk[right_cmyk + 2]) - 180).abs() <= 2);
    assert!((i16::from(px_cmyk[right_cmyk + 3]) - 10).abs() <= 2);
}

#[test]
fn redaction_partially_masks_iccbased_indexed_and_smask_images() {
    use mattar_core::scene::PdfRect;
    // 1. ICCBased (/N 3) image preserves /ColorSpace reference and untouched pixels.
    let icc_pixels: Vec<u8> = (0..16u8)
        .flat_map(|i| [10 + i * 10, 40 + i * 5, 200 - i * 5])
        .collect();
    let pdf_icc = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 40 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace [/ICCBased 6 0 R] /BitsPerComponent 8",
                    &icc_pixels,
                ),
            ),
            (6, stream_obj("/N 3", b"FAKE_ICC_PROFILE_BYTES")),
        ],
        "",
    );
    let mut s_icc = PdfSession::open(Arc::new(pdf_icc), None).expect("open icc pdf");
    s_icc
        .redact_region(
            0,
            PdfRect {
                left: 10.0,
                top: 60.0,
                right: 30.0,
                bottom: 80.0,
            },
            0xFF00_0000,
            1000,
        )
        .expect("redact icc");
    let saved_icc = s_icc
        .compile_save(SaveMode::FullOptimize)
        .expect("save icc");
    let (r_icc, b_icc) = parse(&saved_icc);
    let xobjs_icc = r_icc
        .resolve(
            b_icc,
            r_icc
                .page(b_icc, 0)
                .unwrap()
                .resources
                .get("XObject")
                .unwrap(),
        )
        .and_then(|v| v.as_dict().cloned())
        .unwrap();
    assert_eq!(xobjs_icc.len(), 1);
    let masked_icc = r_icc
        .resolve(b_icc, xobjs_icc.values().next().unwrap())
        .unwrap();
    let cs_icc = r_icc
        .resolve(
            b_icc,
            masked_icc.as_dict().unwrap().get("ColorSpace").unwrap(),
        )
        .unwrap();
    let cs_arr = cs_icc
        .as_array()
        .expect("ICCBased ColorSpace array preserved");
    assert_eq!(cs_arr[0].as_name(), Some("ICCBased"));
    let icc_profile = r_icc
        .resolve(b_icc, &cs_arr[1])
        .expect("ICC profile copied");
    assert_eq!(
        icc_profile
            .as_dict()
            .unwrap()
            .get("N")
            .and_then(|v| v.as_int()),
        Some(3)
    );
    let px_icc = r_icc.decode_stream(b_icc, &masked_icc).unwrap();
    assert_eq!(&px_icc[0..3], &[0, 0, 0]);
    let br = (3 * 4 + 3) * 3;
    assert_eq!(&px_icc[br..br + 3], &icc_pixels[br..br + 3]);

    // 2. Indexed 4-bit palette image (base DeviceRGB) expands to 8-bit DeviceRGB and masks only boxed pixels.
    // Palette: 0=(255,0,0), 1=(0,255,0), 2=(0,0,255), 3=(250,240,10)
    // 4x4 image, 4-bit packed (2 bytes per row): top-left 2x2 = 0 (red), rest = 2 (blue) or 3 (yellow).
    let indexed_raw = vec![
        0x00, 0x22, // row 0: 0,0,2,2
        0x00, 0x22, // row 1: 0,0,2,2
        0x33, 0x23, // row 2: 3,3,2,3
        0x33, 0x23, // row 3: 3,3,2,3
    ];
    let palette_hex = "<FF000000FF000000FFFAF00A>";
    let pdf_idx = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 40 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    &format!(
                        "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace [/Indexed /DeviceRGB 3 {palette_hex}] /BitsPerComponent 4"
                    ),
                    &indexed_raw,
                ),
            ),
        ],
        "",
    );
    let mut s_idx = PdfSession::open(Arc::new(pdf_idx), None).expect("open indexed pdf");
    s_idx
        .redact_region(
            0,
            PdfRect {
                left: 10.0,
                top: 60.0,
                right: 30.0,
                bottom: 80.0,
            },
            0xFF00_0000,
            1000,
        )
        .expect("redact indexed");
    let saved_idx = s_idx
        .compile_save(SaveMode::FullOptimize)
        .expect("save indexed");
    let (r_idx, b_idx) = parse(&saved_idx);
    let xobjs_idx = r_idx
        .resolve(
            b_idx,
            r_idx
                .page(b_idx, 0)
                .unwrap()
                .resources
                .get("XObject")
                .unwrap(),
        )
        .and_then(|v| v.as_dict().cloned())
        .unwrap();
    assert_eq!(xobjs_idx.len(), 1);
    let masked_idx = r_idx
        .resolve(b_idx, xobjs_idx.values().next().unwrap())
        .unwrap();
    let idx_dict = masked_idx.as_dict().unwrap();
    assert_eq!(
        idx_dict.get("ColorSpace").and_then(|v| v.as_name()),
        Some("DeviceRGB")
    );
    assert_eq!(
        idx_dict.get("BitsPerComponent").and_then(|v| v.as_int()),
        Some(8)
    );
    let px_idx = r_idx.decode_stream(b_idx, &masked_idx).unwrap();
    assert_eq!(px_idx.len(), 4 * 4 * 3);
    // Top-left (0,0) redacted to black.
    assert_eq!(&px_idx[0..3], &[0, 0, 0]);
    // Top-right (0,2) untouched palette[2] = (0,0,255).
    assert_eq!(&px_idx[2 * 3..2 * 3 + 3], &[0, 0, 255]);
    // Bottom-right (3,3) untouched palette[3] = (250,240,10).
    assert_eq!(
        &px_idx[(3 * 4 + 3) * 3..(3 * 4 + 3) * 3 + 3],
        &[250, 240, 10]
    );

    // 3. Soft-masked (/SMask) image masks BOTH color and SMask alpha without leaking original SMask.
    let mut base_rgb = Vec::with_capacity(4 * 4 * 3);
    let mut smask_alpha = Vec::with_capacity(16);
    for r in 0..4u8 {
        for c in 0..4u8 {
            if r < 2 && c < 2 {
                base_rgb.extend_from_slice(&[211, 212, 213]);
                smask_alpha.push(123); // canary alpha silhouette under redaction box
            } else {
                base_rgb.extend_from_slice(&[20 + r * 20, 30 + c * 20, 90]);
                smask_alpha.push(77 + r * 10 + c);
            }
        }
    }
    let pdf_smask = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 40 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceRGB /BitsPerComponent 8 /SMask 6 0 R",
                    &base_rgb,
                ),
            ),
            (
                6,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceGray /BitsPerComponent 8",
                    &smask_alpha,
                ),
            ),
        ],
        "",
    );
    let mut s_sm = PdfSession::open(Arc::new(pdf_smask), None).expect("open smask pdf");
    s_sm.redact_region(
        0,
        PdfRect {
            left: 10.0,
            top: 60.0,
            right: 30.0,
            bottom: 80.0,
        },
        0xFF00_0000,
        1000,
    )
    .expect("redact smask");
    let saved_sm = s_sm
        .compile_save(SaveMode::FullOptimize)
        .expect("save smask");
    let (r_sm, b_sm) = parse(&saved_sm);
    let xobjs_sm = r_sm
        .resolve(
            b_sm,
            r_sm.page(b_sm, 0)
                .unwrap()
                .resources
                .get("XObject")
                .unwrap(),
        )
        .and_then(|v| v.as_dict().cloned())
        .unwrap();
    assert_eq!(xobjs_sm.len(), 1);
    let masked_sm_img = r_sm
        .resolve(b_sm, xobjs_sm.values().next().unwrap())
        .unwrap();
    let px_sm = r_sm.decode_stream(b_sm, &masked_sm_img).unwrap();
    assert!(!px_sm.windows(3).any(|w| w == [211, 212, 213]));
    assert_eq!(&px_sm[0..3], &[0, 0, 0]);
    assert_eq!(&px_sm[(3 * 4 + 3) * 3..(3 * 4 + 3) * 3 + 3], &[80, 90, 90]);

    let smask_ref = masked_sm_img
        .as_dict()
        .unwrap()
        .get("SMask")
        .expect("rewritten image must keep masked /SMask");
    let smask_obj = r_sm.resolve(b_sm, smask_ref).expect("resolve new SMask");
    let px_alpha = r_sm.decode_stream(b_sm, &smask_obj).unwrap();
    assert_eq!(px_alpha.len(), 16);
    assert!(
        !px_alpha.contains(&123),
        "canary alpha silhouette must be completely erased from /SMask: {px_alpha:?}"
    );
    assert_eq!(px_alpha[0], 0xFF);
    assert_eq!(px_alpha[3 * 4 + 3], 77 + 30 + 3);
}

#[test]
fn redaction_corrupt_and_oversized_dct_fall_back_to_whole_image_removal() {
    use mattar_core::scene::PdfRect;
    // 1. Corrupt DCTDecode stream must not panic and must fall back to removing the whole image.
    let pdf_corrupt = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 40 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 16 /Height 8 /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode",
                    b"CORRUPT_JPEG_BYTES_12345",
                ),
            ),
        ],
        "",
    );
    let mut s_corrupt = PdfSession::open(Arc::new(pdf_corrupt), None).expect("open corrupt dct");
    s_corrupt
        .redact_region(
            0,
            PdfRect {
                left: 10.0,
                top: 60.0,
                right: 30.0,
                bottom: 80.0,
            },
            0xFF00_0000,
            1000,
        )
        .expect("redact corrupt dct");
    let saved_corrupt = s_corrupt
        .compile_save(SaveMode::FullOptimize)
        .expect("save corrupt dct");
    let (r_c, b_c) = parse(&saved_corrupt);
    assert!(
        r_c.page(b_c, 0)
            .unwrap()
            .resources
            .get("XObject")
            .and_then(|v| r_c.resolve(b_c, v))
            .and_then(|v| v.as_dict().cloned())
            .is_none_or(|d| d.is_empty()),
        "corrupt DCTDecode image must be removed whole (fail closed)"
    );

    // 2. Oversized image dimensions (> MAX_IMAGE_REDACT_DIM) must fall back to whole-image removal.
    let pdf_oversized = build_pdf(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /XObject << /Im1 5 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_body("", "q 40 0 0 40 10 100 cm /Im1 Do Q\n")),
            (
                5,
                stream_obj(
                    "/Type /XObject /Subtype /Image /Width 70000 /Height 8 /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode",
                    b"\xFF\xD8\xFF\xD9",
                ),
            ),
        ],
        "",
    );
    let mut s_big = PdfSession::open(Arc::new(pdf_oversized), None).expect("open oversized dct");
    s_big
        .redact_region(
            0,
            PdfRect {
                left: 10.0,
                top: 60.0,
                right: 30.0,
                bottom: 80.0,
            },
            0xFF00_0000,
            1000,
        )
        .expect("redact oversized dct");
    let saved_big = s_big
        .compile_save(SaveMode::FullOptimize)
        .expect("save oversized dct");
    let (r_b, b_b) = parse(&saved_big);
    assert!(
        r_b.page(b_b, 0)
            .unwrap()
            .resources
            .get("XObject")
            .and_then(|v| r_b.resolve(b_b, v))
            .and_then(|v| v.as_dict().cloned())
            .is_none_or(|d| d.is_empty()),
        "oversized DCTDecode image must be removed whole (fail closed)"
    );
}
