use std::sync::Arc;

use mattar_core::pdf::cos::PdfDocumentReader;
use mattar_core::scene::{PdfRect, TextAlignment};
use mattar_core::session::{AddTextRequest, ByteSource, PdfSession};
use mattar_core::SaveMode;

fn make_minimal_pdf(gen_zero_flag: &str) -> Vec<u8> {
    let mut out = Vec::new();
    out.extend_from_slice(b"%PDF-1.4\n");

    let o1 = out.len();
    out.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

    let o2 = out.len();
    out.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");

    let o3 = out.len();
    out.extend_from_slice(
        b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>\nendobj\n",
    );

    let stream = b"BT /F1 14 Tf 72 720 Td (Hello) Tj ET\n";
    let o4 = out.len();
    out.extend_from_slice(format!("4 0 obj\n<< /Length {} >>\nstream\n", stream.len()).as_bytes());
    out.extend_from_slice(stream);
    out.extend_from_slice(b"endstream\nendobj\n");

    let o5 = out.len();
    out.extend_from_slice(
        b"5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n",
    );

    let xref = out.len();
    out.extend_from_slice(
        format!(
            "xref\n0 6\n0000000000 {gen_zero_flag} f \n{o1:010} 00000 n \n{o2:010} 00000 n \n{o3:010} 00000 n \n{o4:010} 00000 n \n{o5:010} 00000 n \ntrailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n"
        )
        .as_bytes(),
    );
    out
}

fn add_marker_and_save_incremental(pdf: Vec<u8>) -> (Vec<u8>, String) {
    let source: Arc<dyn ByteSource> = Arc::new(pdf);
    let mut session = PdfSession::open(source, None).expect("open pdf");
    session
        .add_text_node(AddTextRequest {
            page_index: 0,
            text: "ROUNDTRIP_OK".to_string(),
            x_pt: 72.0,
            y_pt: 400.0,
            width_pt: 220.0,
            font_family: "Inter".to_string(),
            font_size_pt: 12.0,
            color_argb: 0xFF00_0000,
            alignment: TextAlignment::Left,
            bold: false,
            italic: false,
            underline: false,
            strikethrough: false,
            highlight_color_argb: None,
            letter_spacing_pt: 0.0,
            line_spacing_scale: 1.2,
            timestamp_ms: 1,
        })
        .expect("add text");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save incremental");
    let reopened_src: Arc<dyn ByteSource> = Arc::new(saved.clone());
    let mut reopened = PdfSession::open(reopened_src, None).expect("reopen saved pdf");
    let text = reopened
        .extract_page_text(0)
        .expect("extract reopened text");
    (saved, text)
}

#[test]
fn free_entry_generation_65536_survives_incremental_save_reopen() {
    let pdf = make_minimal_pdf("65536");
    let (_, text) = add_marker_and_save_incremental(pdf);
    assert!(text.contains("ROUNDTRIP_OK"), "got text: {text:?}");
}

#[test]
fn malformed_classic_xref_entry_does_not_shift_subsequent_objects() {
    let mut pdf = make_minimal_pdf("65535");
    // Corrupt object 2's offset token while preserving line alignment.
    let needle = b"xref\n0 6\n0000000000 65535 f \n";
    let start = pdf
        .windows(needle.len())
        .position(|w| w == needle)
        .expect("xref header")
        + needle.len();
    // Skip obj 1 line to reach obj 2 line.
    let obj2_start = start
        + pdf[start..]
            .iter()
            .position(|&b| b == b'\n')
            .expect("newline")
        + 1;
    pdf[obj2_start + 3] = b'x';
    let (_, text) = add_marker_and_save_incremental(pdf);
    assert!(text.contains("Hello"), "missing original text: {text:?}");
    assert!(text.contains("ROUNDTRIP_OK"), "got text: {text:?}");
}

#[test]
fn incremental_save_on_pdf_with_broken_prev_array_reopens() {
    let mut pdf = make_minimal_pdf("65535");
    // Append a valid second revision whose /Prev is malformed (an array).
    let prev_startxref = {
        let s = std::str::from_utf8(&pdf).expect("utf8");
        s.lines().rev().nth(1).expect("startxref").to_string()
    };
    let new_xref = pdf.len();
    pdf.extend_from_slice(
        format!(
            "xref\n5 1\n{:010} 00000 n \ntrailer\n<< /Size 6 /Root 1 0 R /Prev [{prev_startxref}] >>\nstartxref\n{new_xref}\n%%EOF\n",
            std::str::from_utf8(&pdf)
                .expect("utf8")
                .find("5 0 obj")
                .expect("obj 5"),
        )
        .as_bytes(),
    );
    let (_, text) = add_marker_and_save_incremental(pdf);
    assert!(text.contains("ROUNDTRIP_OK"), "got text: {text:?}");
}

#[test]
fn shifted_inuse_xref_offset_is_repaired_without_touching_free_tombstone() {
    let mut pdf = Vec::new();
    pdf.extend_from_slice(b"%PDF-1.4\n");
    let o1 = pdf.len();
    pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
    let o2 = pdf.len();
    pdf.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
    let o3 = pdf.len();
    pdf.extend_from_slice(
        b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>\nendobj\n",
    );
    let stream = b"BT /F1 14 Tf 72 720 Td (Shifted) Tj ET\n";
    let o4 = pdf.len();
    pdf.extend_from_slice(format!("4 0 obj\n<< /Length {} >>\nstream\n", stream.len()).as_bytes());
    pdf.extend_from_slice(stream);
    pdf.extend_from_slice(b"endstream\nendobj\n");
    let o5 = pdf.len();
    pdf.extend_from_slice(
        b"5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n",
    );
    let o6 = pdf.len();
    pdf.extend_from_slice(b"6 0 obj\n<< /Marker (Deleted) >>\nendobj\n");
    let xref = pdf.len();
    // Shift object 4 offset backward by 4 bytes (pointing at "obj\n" instead of "4 0 obj").
    let bad_o4 = o4.saturating_sub(4);
    pdf.extend_from_slice(
        format!(
            "xref\n0 7\n0000000000 65535 f \n{o1:010} 00000 n \n{o2:010} 00000 n \n{o3:010} 00000 n \n{bad_o4:010} 00000 n \n{o5:010} 00000 n \n{o6:010} 00000 n \ntrailer\n<< /Size 7 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n"
        )
        .as_bytes(),
    );
    // Append a second revision marking object 6 as Free tombstone.
    let xref2 = pdf.len();
    pdf.extend_from_slice(
        format!(
            "xref\n6 1\n0000000000 00001 f \ntrailer\n<< /Size 7 /Root 1 0 R /Prev {xref} >>\nstartxref\n{xref2}\n%%EOF\n"
        )
        .as_bytes(),
    );
    let reader = PdfDocumentReader::parse(&pdf).expect("parse pdf");
    assert!(reader.read_object(&pdf, 4).is_some(), "obj 4 repaired");
    assert!(
        reader.read_object(&pdf, 6).is_none(),
        "free tombstone for obj 6 must not be resurrected"
    );
}

#[test]
fn short_explicit_stream_length_and_empty_flate_stream_decode() {
    let mut pdf = Vec::new();
    pdf.extend_from_slice(b"%PDF-1.4\n");
    let o1 = pdf.len();
    pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
    let o2 = pdf.len();
    pdf.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
    let o3 = pdf.len();
    pdf.extend_from_slice(
        b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents [4 0 R 5 0 R] /Resources << /Font << /F1 6 0 R >> >> >>\nendobj\n",
    );
    let stream = b"BT /F1 14 Tf 72 720 Td (Recovered) Tj ET\n";
    let o4 = pdf.len();
    // Deliberately declare /Length shorter than actual stream bytes.
    pdf.extend_from_slice(
        format!("4 0 obj\n<< /Length {} >>\nstream\n", stream.len() - 12).as_bytes(),
    );
    pdf.extend_from_slice(stream);
    pdf.extend_from_slice(b"endstream\nendobj\n");
    let o5 = pdf.len();
    // Empty FlateDecode content stream.
    pdf.extend_from_slice(
        b"5 0 obj\n<< /Filter /FlateDecode /Length 0 >>\nstream\nendstream\nendobj\n",
    );
    let o6 = pdf.len();
    pdf.extend_from_slice(
        b"6 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n",
    );
    let xref = pdf.len();
    pdf.extend_from_slice(
        format!(
            "xref\n0 7\n0000000000 65535 f \n{o1:010} 00000 n \n{o2:010} 00000 n \n{o3:010} 00000 n \n{o4:010} 00000 n \n{o5:010} 00000 n \n{o6:010} 00000 n \ntrailer\n<< /Size 7 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n"
        )
        .as_bytes(),
    );
    let source: Arc<dyn ByteSource> = Arc::new(pdf);
    let mut session = PdfSession::open(source, None).expect("open pdf");
    let text = session.extract_page_text(0).expect("extract text");
    assert!(text.contains("Recovered"), "got text: {text:?}");
}

#[test]
fn inline_direct_pages_support_incremental_save_and_redaction() {
    let mut pdf = Vec::new();
    pdf.extend_from_slice(b"%PDF-1.3\n");
    let o1 = pdf.len();
    pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
    let o2 = pdf.len();
    pdf.extend_from_slice(
        b"2 0 obj\n<< /Type /Pages /Count 2 /Kids [\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 3 0 R /Resources << /Font << /F1 4 0 R >> >> >>\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 3 0 R /Resources << /Font << /F1 4 0 R >> >> >>\n] >>\nendobj\n",
    );
    let stream = b"BT /F1 24 Tf 72 720 Td (Shared) Tj ET\n";
    let o3 = pdf.len();
    pdf.extend_from_slice(format!("3 0 obj\n<< /Length {} >>\nstream\n", stream.len()).as_bytes());
    pdf.extend_from_slice(stream);
    pdf.extend_from_slice(b"endstream\nendobj\n");
    let o4 = pdf.len();
    pdf.extend_from_slice(
        b"4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n",
    );
    let xref = pdf.len();
    pdf.extend_from_slice(
        format!(
            "xref\n0 5\n0000000000 65535 f \n{o1:010} 00000 n \n{o2:010} 00000 n \n{o3:010} 00000 n \n{o4:010} 00000 n \ntrailer\n<< /Size 5 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n"
        )
        .as_bytes(),
    );

    // 1. Incremental add on page 0 must persist and must not leak onto sibling page 1.
    let (saved, p0_text) = add_marker_and_save_incremental(pdf.clone());
    assert!(p0_text.contains("ROUNDTRIP_OK"), "p0: {p0_text:?}");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let p1_text = reopened.extract_page_text(1).expect("p1");
    assert!(p1_text.contains("Shared"), "p1: {p1_text:?}");
    assert!(
        !p1_text.contains("ROUNDTRIP_OK"),
        "leaked to p1: {p1_text:?}"
    );

    // 2. Redaction on inline page 0 must succeed.
    let mut red = PdfSession::open(Arc::new(pdf), None).expect("open for redact");
    red.redact_region(
        0,
        PdfRect {
            left: 60.0,
            top: 40.0,
            right: 220.0,
            bottom: 100.0,
        },
        0xFFFF_FFFF,
        1,
    )
    .expect("redact inline page");
    let red_bytes = red
        .compile_save(SaveMode::FullOptimize)
        .expect("save redacted inline page");
    let mut red_reopened = PdfSession::open(Arc::new(red_bytes), None).expect("reopen redacted");
    assert_eq!(red_reopened.page_count(), 2);
    let _ = red_reopened.extract_page_text(0).expect("extract p0");
}

#[test]
fn missing_startxref_upgrades_incremental_save_to_full_and_reopens() {
    let mut pdf = make_minimal_pdf("65535");
    // Truncate everything starting at `startxref`.
    let sx = pdf
        .windows(b"startxref".len())
        .rposition(|w| w == b"startxref")
        .expect("startxref");
    pdf.truncate(sx);
    pdf.extend_from_slice(b"%%EOF\n");
    let (_, text) = add_marker_and_save_incremental(pdf);
    assert!(text.contains("ROUNDTRIP_OK"), "got text: {text:?}");
}

#[test]
fn redaction_skips_null_entries_in_annots_array() {
    let mut pdf = Vec::new();
    pdf.extend_from_slice(b"%PDF-1.4\n");
    let o1 = pdf.len();
    pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
    let o2 = pdf.len();
    pdf.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
    let o3 = pdf.len();
    pdf.extend_from_slice(
        b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Annots [null] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>\nendobj\n",
    );
    let stream = b"BT /F1 14 Tf 72 720 Td (Secret) Tj ET\n";
    let o4 = pdf.len();
    pdf.extend_from_slice(format!("4 0 obj\n<< /Length {} >>\nstream\n", stream.len()).as_bytes());
    pdf.extend_from_slice(stream);
    pdf.extend_from_slice(b"endstream\nendobj\n");
    let o5 = pdf.len();
    pdf.extend_from_slice(
        b"5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n",
    );
    let xref = pdf.len();
    pdf.extend_from_slice(
        format!(
            "xref\n0 6\n0000000000 65535 f \n{o1:010} 00000 n \n{o2:010} 00000 n \n{o3:010} 00000 n \n{o4:010} 00000 n \n{o5:010} 00000 n \ntrailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n"
        )
        .as_bytes(),
    );
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    session
        .redact_region(
            0,
            PdfRect {
                left: 60.0,
                top: 50.0,
                right: 200.0,
                bottom: 90.0,
            },
            0xFFFF_FFFF,
            1,
        )
        .expect("redact");
    let saved = session
        .compile_save(SaveMode::FullOptimize)
        .expect("save redacted with null annot");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let text = reopened.extract_page_text(0).expect("extract");
    assert!(!text.contains("Secret"), "secret survived: {text:?}");
}

#[test]
fn compact_page_does_not_apply_oversized_bottom_margin() {
    let mut pdf = Vec::new();
    pdf.extend_from_slice(b"%PDF-1.4\n");
    let o1 = pdf.len();
    pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
    let o2 = pdf.len();
    pdf.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
    let o3 = pdf.len();
    // 200x40pt compact banner page; a 14pt bottom margin would reserve 35% of the page height.
    pdf.extend_from_slice(
        b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 40] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>\nendobj\n",
    );
    let stream = b"BT /F1 10 Tf 10 10 Td (Badge) Tj ET\n";
    let o4 = pdf.len();
    pdf.extend_from_slice(format!("4 0 obj\n<< /Length {} >>\nstream\n", stream.len()).as_bytes());
    pdf.extend_from_slice(stream);
    pdf.extend_from_slice(b"endstream\nendobj\n");
    let o5 = pdf.len();
    pdf.extend_from_slice(
        b"5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n",
    );
    let xref = pdf.len();
    pdf.extend_from_slice(
        format!(
            "xref\n0 6\n0000000000 65535 f \n{o1:010} 00000 n \n{o2:010} 00000 n \n{o3:010} 00000 n \n{o4:010} 00000 n \n{o5:010} 00000 n \ntrailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n"
        )
        .as_bytes(),
    );
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open compact pdf");
    session
        .add_text_node(AddTextRequest {
            page_index: 0,
            text: "OK".to_string(),
            x_pt: 120.0,
            y_pt: 18.0,
            width_pt: 50.0,
            font_family: "Inter".to_string(),
            font_size_pt: 10.0,
            color_argb: 0xFF00_0000,
            alignment: TextAlignment::Left,
            bold: false,
            italic: false,
            underline: false,
            strikethrough: false,
            highlight_color_argb: None,
            letter_spacing_pt: 0.0,
            line_spacing_scale: 1.2,
            timestamp_ms: 1,
        })
        .expect("insert text on compact page");
}
