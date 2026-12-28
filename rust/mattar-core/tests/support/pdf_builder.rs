//! Dependency-free classic-xref PDF builders shared across `mattar-core` unit and integration tests.

#![allow(dead_code)]

use std::collections::BTreeMap;
use std::io::Write;

/// Configuration for [`build_pdf_with_options`] and [`build_pdf_with_generations`].
#[derive(Clone, Copy, Debug)]
pub struct PdfBuildOptions<'a> {
    /// PDF header version (e.g. `"1.4"`, `"1.5"`, `"1.7"`). Defaults to `"1.4"`.
    pub version: &'a str,
    /// Object number referenced by the trailer `/Root` entry. Defaults to `1`.
    pub root_obj: u32,
    /// Optional extra trailer dictionary entries (e.g., `"/Info 9 0 R"`).
    pub trailer_extra: &'a str,
}

impl Default for PdfBuildOptions<'_> {
    fn default() -> Self {
        Self {
            version: "1.4",
            root_obj: 1,
            trailer_extra: "",
        }
    }
}

/// Builds a classic-xref PDF from `(object_number, object_body)` pairs.
pub fn build_pdf(objects: Vec<(u32, Vec<u8>)>) -> Vec<u8> {
    build_pdf_with_options(objects, PdfBuildOptions::default())
}

/// Builds a classic-xref PDF from `(object_number, object_body)` pairs with optional extra
/// trailer dictionary entries (e.g., `"/Info 9 0 R"`).
pub fn build_pdf_with_trailer(objects: Vec<(u32, Vec<u8>)>, trailer_extra: &str) -> Vec<u8> {
    build_pdf_with_options(
        objects,
        PdfBuildOptions {
            trailer_extra,
            ..PdfBuildOptions::default()
        },
    )
}

/// Builds a classic-xref PDF from generation-0 `(object_number, object_body)` pairs with
/// configurable version header, `/Root` object number, and extra trailer entries.
pub fn build_pdf_with_options(
    objects: Vec<(u32, Vec<u8>)>,
    options: PdfBuildOptions<'_>,
) -> Vec<u8> {
    build_pdf_with_generations(
        objects
            .into_iter()
            .map(|(num, body)| (num, 0, body))
            .collect(),
        options,
    )
}

/// Builds a classic-xref PDF from `(object_number, generation, object_body)` triples with
/// configurable version header, `/Root` object number, and extra trailer entries.
pub fn build_pdf_with_generations(
    mut objects: Vec<(u32, u16, Vec<u8>)>,
    options: PdfBuildOptions<'_>,
) -> Vec<u8> {
    objects.sort_by_key(|(num, generation, _)| (*num, *generation));
    let max_obj = objects.iter().map(|(num, _, _)| *num).max().unwrap_or(0);

    let mut pdf = format!("%PDF-{}\n", options.version).into_bytes();
    let mut offsets: BTreeMap<u32, (usize, u16)> = BTreeMap::new();
    for (num, generation, body) in objects {
        offsets.insert(num, (pdf.len(), generation));
        writeln!(pdf, "{num} {generation} obj").unwrap();
        pdf.extend_from_slice(&body);
        pdf.extend_from_slice(b"\nendobj\n");
    }

    let xref_offset = pdf.len();
    writeln!(pdf, "xref\n0 {}", max_obj + 1).unwrap();
    writeln!(pdf, "0000000000 65535 f ").unwrap();
    for num in 1..=max_obj {
        if let Some(&(offset, generation)) = offsets.get(&num) {
            writeln!(pdf, "{offset:010} {generation:05} n ").unwrap();
        } else {
            writeln!(pdf, "0000000000 65535 f ").unwrap();
        }
    }
    let extra = options.trailer_extra.trim();
    if extra.is_empty() {
        writeln!(
            pdf,
            "trailer\n<< /Size {} /Root {} 0 R >>\nstartxref\n{xref_offset}\n%%EOF",
            max_obj + 1,
            options.root_obj,
        )
        .unwrap();
    } else {
        writeln!(
            pdf,
            "trailer\n<< /Size {} /Root {} 0 R {extra} >>\nstartxref\n{xref_offset}\n%%EOF",
            max_obj + 1,
            options.root_obj,
        )
        .unwrap();
    }
    pdf
}

/// Wraps `data` in an uncompressed PDF stream object body.
pub fn stream_obj(dict_entries: &str, data: &[u8]) -> Vec<u8> {
    let entries = dict_entries.trim();
    let mut out = if entries.is_empty() {
        format!("<< /Length {} >>\nstream\n", data.len()).into_bytes()
    } else {
        format!("<< {entries} /Length {} >>\nstream\n", data.len()).into_bytes()
    };
    out.extend_from_slice(data);
    out.extend_from_slice(b"\nendstream");
    out
}

/// Extracts `(object_number, object_body)` pairs from a buffer of pre-serialized
/// `N 0 obj ... endobj` blocks whose start offsets are given by `offsets`.
pub fn extract_serialized_objects(
    raw_bytes: &[u8],
    offsets: &[(u32, usize)],
) -> Vec<(u32, Vec<u8>)> {
    let mut sorted: Vec<(u32, usize)> = offsets.to_vec();
    sorted.sort_by_key(|&(_, off)| off);
    let mut out = Vec::with_capacity(sorted.len());
    for (idx, &(num, start)) in sorted.iter().enumerate() {
        let end = sorted
            .get(idx + 1)
            .map(|&(_, next_off)| next_off)
            .unwrap_or(raw_bytes.len());
        let slice = &raw_bytes[start..end];
        let header = format!("{num} 0 obj");
        let after_header = slice
            .strip_prefix(header.as_bytes())
            .expect("serialized object must start with `N 0 obj`");
        let after_header = after_header
            .strip_prefix(b"\r\n")
            .or_else(|| after_header.strip_prefix(b"\n"))
            .or_else(|| after_header.strip_prefix(b" "))
            .unwrap_or(after_header);
        let trimmed_end = after_header
            .strip_suffix(b"\r\n")
            .or_else(|| after_header.strip_suffix(b"\n"))
            .unwrap_or(after_header);
        let body = trimmed_end
            .strip_suffix(b"endobj")
            .expect("serialized object must end with `endobj`");
        let body = body
            .strip_suffix(b"\r\n")
            .or_else(|| body.strip_suffix(b"\n"))
            .unwrap_or(body);
        out.push((num, body.to_vec()));
    }
    out
}

/// Builds a minimal single-page Helvetica PDF with configurable page size, optional `/F2`
/// `Helvetica-Bold` font, and optional `/Encoding /WinAnsiEncoding`.
pub fn build_single_page_helvetica_pdf(
    stream: &[u8],
    page_w: f32,
    page_h: f32,
    include_bold: bool,
    win_ansi: bool,
) -> Vec<u8> {
    let enc = if win_ansi {
        " /Encoding /WinAnsiEncoding"
    } else {
        ""
    };
    let font_res = if include_bold {
        "/F1 5 0 R /F2 6 0 R"
    } else {
        "/F1 5 0 R"
    };
    let mut objects = vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            format!(
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 {page_w:.1} {page_h:.1}] /Resources << /Font << {font_res} >> >> /Contents 4 0 R >>"
            )
            .into_bytes(),
        ),
        (4, stream_obj("", stream)),
        (
            5,
            format!("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica{enc} >>").into_bytes(),
        ),
    ];
    if include_bold {
        objects.push((
            6,
            format!("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold{enc} >>")
                .into_bytes(),
        ));
    }
    build_pdf(objects)
}
