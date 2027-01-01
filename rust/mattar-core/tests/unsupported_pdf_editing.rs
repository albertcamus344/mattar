use std::io::Write;
use std::sync::Arc;

use flate2::{Compression, write::ZlibEncoder};
use mattar_core::{PdfError, PdfSession, SaveMode};

fn pdf(page_entries: &str, streams: Vec<Vec<u8>>, trailer_entries: &str) -> Vec<u8> {
    let mut objects = vec![
        b"<< /Type /Catalog /Pages 2 0 R >>".to_vec(),
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec(),
        format!("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 300] {page_entries} >>")
            .into_bytes(),
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
    ];
    objects.extend(streams);
    let mut bytes = b"%PDF-1.4\n".to_vec();
    let mut offsets = Vec::new();
    for (index, object) in objects.iter().enumerate() {
        offsets.push(bytes.len());
        writeln!(bytes, "{} 0 obj", index + 1).unwrap();
        bytes.extend_from_slice(object);
        bytes.extend_from_slice(b"\nendobj\n");
    }
    let xref_offset = bytes.len();
    let count = offsets.len() + 1;
    write!(bytes, "xref\n0 {count}\n0000000000 65535 f \n").unwrap();
    for offset in offsets {
        writeln!(bytes, "{offset:010} 00000 n ").unwrap();
    }
    write!(
        bytes,
        "trailer\n<< /Size {count} /Root 1 0 R {trailer_entries} >>\nstartxref\n{xref_offset}\n%%EOF\n",
    )
    .unwrap();
    bytes
}

fn stream(entries: &str, content: &[u8]) -> Vec<u8> {
    let mut bytes = format!("<< /Length {} {entries} >>\nstream\n", content.len()).into_bytes();
    bytes.extend_from_slice(content);
    bytes.extend_from_slice(b"\nendstream");
    bytes
}

const TEXT: &[u8] = b"BT /F1 12 Tf 20 250 Td (Alpha) Tj ET";
const RESOURCES: &str = "/Resources << /Font << /F1 4 0 R >> >>";

#[test]
fn encrypted_trailer_refuses_editor_open() {
    let bytes = pdf(
        RESOURCES,
        vec![b"<< /Filter /Standard /V 2 /R 3 >>".to_vec()],
        "/Encrypt 5 0 R",
    );
    assert!(matches!(
        PdfSession::open(Arc::new(bytes), None),
        Err(PdfError::Unsupported(reason)) if reason.contains("Encrypted")
    ));
}

#[test]
fn an_unsupported_second_contents_stream_blocks_the_entire_page_edit() {
    let bytes = pdf(
        &format!("{RESOURCES} /Contents [5 0 R 6 0 R]"),
        vec![
            stream("", TEXT),
            stream("/Filter /RunLengthDecode", b"uninterpreted"),
        ],
        "",
    );
    let mut session = PdfSession::open(Arc::new(bytes.clone()), None).unwrap();
    assert!(matches!(
        session.replace_text(0, "block", "Changed".into(), 0, None, 0),
        Err(PdfError::Unsupported(reason)) if reason.contains("RunLengthDecode")
    ));
    assert_eq!(session.compile_save(SaveMode::Incremental).unwrap(), bytes);
}

#[test]
fn unknown_form_filters_are_reported_instead_of_discarding_the_form() {
    let bytes = pdf(
        "/Resources << /Font << /F1 4 0 R >> /XObject << /Fm 6 0 R >> >> /Contents 5 0 R",
        vec![
            stream("", b"/Fm Do"),
            stream(
                "/Type /XObject /Subtype /Form /BBox [0 0 300 300] /Filter /LZWDecode",
                TEXT,
            ),
        ],
        "",
    );
    let mut session = PdfSession::open(Arc::new(bytes), None).unwrap();
    assert!(matches!(
        session.list_text_nodes(0),
        Err(PdfError::Unsupported(reason)) if reason.contains("LZWDecode")
    ));
}

#[test]
fn known_filters_decode_in_order_and_keep_text_editable() {
    let mut encoder = ZlibEncoder::new(Vec::new(), Compression::default());
    encoder.write_all(TEXT).unwrap();
    let encoded = encoder.finish().unwrap();
    let mut hex: String = encoded.iter().map(|byte| format!("{byte:02x}")).collect();
    hex.push('>');
    let bytes = pdf(
        &format!("{RESOURCES} /Contents 5 0 R"),
        vec![stream(
            "/Filter [/ASCIIHexDecode /FlateDecode]",
            hex.as_bytes(),
        )],
        "",
    );
    let mut session = PdfSession::open(Arc::new(bytes), None).unwrap();
    let nodes = session.list_text_nodes(0).unwrap();
    assert_eq!(nodes[0].text, "Alpha");
    session
        .replace_text(0, &nodes[0].id, "Beta".into(), 4, None, 0)
        .unwrap();
    let saved = session.compile_save(SaveMode::Incremental).unwrap();
    let mut reopened = PdfSession::open(Arc::new(saved), None).unwrap();
    assert_eq!(reopened.list_text_nodes(0).unwrap()[0].text, "Beta");
}

#[test]
fn malformed_filter_array_is_not_partially_decoded() {
    let bytes = pdf(
        &format!("{RESOURCES} /Contents 5 0 R"),
        vec![stream("/Filter [/ASCIIHexDecode 10]", b"4254>")],
        "",
    );
    let mut session = PdfSession::open(Arc::new(bytes), None).unwrap();
    assert!(matches!(
        session.list_text_nodes(0),
        Err(PdfError::InvalidPdf(_))
    ));
}

#[test]
fn truncated_flate_contents_do_not_expose_a_partial_scene() {
    let mut encoder = ZlibEncoder::new(Vec::new(), Compression::default());
    encoder.write_all(TEXT).unwrap();
    let mut encoded = encoder.finish().unwrap();
    encoded.truncate(encoded.len() - 4);
    let bytes = pdf(
        &format!("{RESOURCES} /Contents 5 0 R"),
        vec![stream("/Filter /FlateDecode", &encoded)],
        "",
    );
    let mut session = PdfSession::open(Arc::new(bytes), None).unwrap();
    assert!(matches!(
        session.list_text_nodes(0),
        Err(PdfError::InvalidPdf(_))
    ));
}

#[test]
fn a_missing_contents_object_is_not_an_empty_editable_page() {
    let bytes = pdf(&format!("{RESOURCES} /Contents 9 0 R"), Vec::new(), "");
    let mut session = PdfSession::open(Arc::new(bytes), None).unwrap();
    assert!(matches!(
        session.list_text_nodes(0),
        Err(PdfError::InvalidPdf(_))
    ));
}

#[test]
fn unsupported_predictor_is_not_treated_as_decoded_text() {
    let mut encoder = ZlibEncoder::new(Vec::new(), Compression::default());
    encoder.write_all(TEXT).unwrap();
    let encoded = encoder.finish().unwrap();
    let bytes = pdf(
        &format!("{RESOURCES} /Contents 5 0 R"),
        vec![stream(
            "/Filter /FlateDecode /DecodeParms << /Predictor 2 >>",
            &encoded,
        )],
        "",
    );
    let mut session = PdfSession::open(Arc::new(bytes), None).unwrap();
    assert!(matches!(
        session.list_text_nodes(0),
        Err(PdfError::Unsupported(reason)) if reason.contains("predictor 2")
    ));
}
