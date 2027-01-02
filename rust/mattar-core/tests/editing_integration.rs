use std::collections::HashMap;
use std::sync::Arc;

use mattar_core::display_list::*;
use mattar_core::pdf::cos::PdfDocumentReader;
use mattar_core::scene::*;
use mattar_core::*;

// ============================================================================
// Local MTRD v2 binary decoder
// ============================================================================

#[derive(Debug, Clone)]
struct MtrdGlyph {
    outline_id: u32,
    x_pt: f32,
    baseline_pt: f32,
    font_size_pt: f32,
    rotation_deg: f32,
    color_argb: u32,
    char_index: u32,
    char_utf16: u16,
    render_mode: u8,
    blend_mode: u8,
    style_flags: u8,
    stroke_color_argb: u32,
    stroke_width_pt: f32,
    advance_pt: f32,
}

#[allow(dead_code)]
#[derive(Debug, Clone)]
struct MtrdCaretStop {
    char_index: u32,
    x_pt: f32,
    y_pt: f32,
    height_pt: f32,
    line_index: u32,
}

#[derive(Debug, Clone)]
struct MtrdSegment {
    x0: f32,
    y0: f32,
    x1: f32,
    y1: f32,
    stroke_width_pt: f32,
    color_argb: u32,
}

#[derive(Debug, Clone)]
struct MtrdHighlightRect {
    left: f32,
    top: f32,
    right: f32,
    bottom: f32,
    color_argb: u32,
}

#[derive(Debug, Clone)]
struct MtrdDecoded {
    version: u16,
    flags: u16,
    revision: u64,
    outlines: HashMap<u32, Vec<OutlineOp>>,
    glyphs: Vec<MtrdGlyph>,
    caret_stops: Vec<MtrdCaretStop>,
    selection_rects: Vec<PdfRect>,
    underlines: Vec<MtrdSegment>,
    clips: Vec<(bool, Vec<OutlineOp>)>,
    highlight_rects: Vec<MtrdHighlightRect>,
}

fn decode_mtrd_result(bytes: &[u8]) -> Result<MtrdDecoded, String> {
    let mut pos = 0usize;

    let read_u8 = |p: &mut usize| -> Result<u8, String> {
        if *p + 1 > bytes.len() {
            return Err("Truncated MTRD u8".to_string());
        }
        let v = bytes[*p];
        *p += 1;
        Ok(v)
    };
    let read_u16 = |p: &mut usize| -> Result<u16, String> {
        if *p + 2 > bytes.len() {
            return Err("Truncated MTRD u16".to_string());
        }
        let v = u16::from_le_bytes([bytes[*p], bytes[*p + 1]]);
        *p += 2;
        Ok(v)
    };
    let read_u32 = |p: &mut usize| -> Result<u32, String> {
        if *p + 4 > bytes.len() {
            return Err("Truncated MTRD u32".to_string());
        }
        let v = u32::from_le_bytes([bytes[*p], bytes[*p + 1], bytes[*p + 2], bytes[*p + 3]]);
        *p += 4;
        Ok(v)
    };
    let read_u64 = |p: &mut usize| -> Result<u64, String> {
        if *p + 8 > bytes.len() {
            return Err("Truncated MTRD u64".to_string());
        }
        let v = u64::from_le_bytes([
            bytes[*p],
            bytes[*p + 1],
            bytes[*p + 2],
            bytes[*p + 3],
            bytes[*p + 4],
            bytes[*p + 5],
            bytes[*p + 6],
            bytes[*p + 7],
        ]);
        *p += 8;
        Ok(v)
    };
    let read_f32 = |p: &mut usize| -> Result<f32, String> { Ok(f32::from_bits(read_u32(p)?)) };

    let read_ops = |p: &mut usize| -> Result<Vec<OutlineOp>, String> {
        let count = read_u32(p)? as usize;
        let mut ops = Vec::with_capacity(count.min(16384));
        for _ in 0..count {
            match read_u8(p)? {
                0 => ops.push(OutlineOp::MoveTo(read_f32(p)?, read_f32(p)?)),
                1 => ops.push(OutlineOp::LineTo(read_f32(p)?, read_f32(p)?)),
                2 => ops.push(OutlineOp::QuadTo(
                    read_f32(p)?,
                    read_f32(p)?,
                    read_f32(p)?,
                    read_f32(p)?,
                )),
                3 => ops.push(OutlineOp::CubicTo(
                    read_f32(p)?,
                    read_f32(p)?,
                    read_f32(p)?,
                    read_f32(p)?,
                    read_f32(p)?,
                    read_f32(p)?,
                )),
                4 => ops.push(OutlineOp::Close),
                other => return Err(format!("Unknown OutlineOp tag {other}")),
            }
        }
        Ok(ops)
    };

    if bytes.len() < 32 {
        return Err("MTRD header shorter than 32 bytes".to_string());
    }
    let magic = read_u32(&mut pos)?;
    if magic != MAGIC {
        return Err(format!("Invalid MTRD magic 0x{magic:08x}"));
    }
    let version = read_u16(&mut pos)?;
    if version != 1 && version != VERSION {
        return Err(format!("Unsupported MTRD version {version}"));
    }
    let flags = read_u16(&mut pos)?;
    let revision = read_u64(&mut pos)?;
    let outline_count = read_u32(&mut pos)? as usize;
    let glyph_count = read_u32(&mut pos)? as usize;
    let caret_count = read_u32(&mut pos)? as usize;
    let sel_count = read_u16(&mut pos)? as usize;
    let ul_count = read_u16(&mut pos)? as usize;
    let is_v2 = version >= VERSION;

    // Section 1: Outlines
    let mut outlines = HashMap::with_capacity(outline_count.min(4096));
    for _ in 0..outline_count {
        let id = read_u32(&mut pos)?;
        let ops = read_ops(&mut pos)?;
        outlines.insert(id, ops);
    }

    // Section 2: Positioned glyphs
    let mut glyphs = Vec::with_capacity(glyph_count.min(8192));
    for _ in 0..glyph_count {
        let outline_id = read_u32(&mut pos)?;
        let x_pt = read_f32(&mut pos)?;
        let baseline_pt = read_f32(&mut pos)?;
        let font_size_pt = read_f32(&mut pos)?;
        let rotation_deg = read_f32(&mut pos)?;
        let color_argb = read_u32(&mut pos)?;
        let char_index = read_u32(&mut pos)?;
        let char_utf16 = read_u16(&mut pos)?;
        let raw_render = read_u8(&mut pos)?;
        let style_flags = read_u8(&mut pos)?;
        let render_mode = if is_v2 {
            raw_render & 0x07
        } else {
            raw_render % 4
        };
        let blend_mode = if is_v2 { (raw_render >> 3) & 0x1F } else { 0 };
        let stroke_color_argb = if is_v2 {
            read_u32(&mut pos)?
        } else {
            color_argb
        };
        let stroke_width_pt = if is_v2 { read_f32(&mut pos)? } else { 0.0 };
        let advance_pt = if is_v2 { read_f32(&mut pos)? } else { 0.0 };
        glyphs.push(MtrdGlyph {
            outline_id,
            x_pt,
            baseline_pt,
            font_size_pt,
            rotation_deg,
            color_argb,
            char_index,
            char_utf16,
            render_mode,
            blend_mode,
            style_flags,
            stroke_color_argb,
            stroke_width_pt,
            advance_pt,
        });
    }

    // Section 3: Caret stops
    let mut caret_stops = Vec::with_capacity(caret_count.min(8192));
    for _ in 0..caret_count {
        caret_stops.push(MtrdCaretStop {
            char_index: read_u32(&mut pos)?,
            x_pt: read_f32(&mut pos)?,
            y_pt: read_f32(&mut pos)?,
            height_pt: read_f32(&mut pos)?,
            line_index: read_u32(&mut pos)?,
        });
    }

    // Section 4: Selection rects
    let mut selection_rects = Vec::with_capacity(sel_count);
    for _ in 0..sel_count {
        selection_rects.push(PdfRect {
            left: read_f32(&mut pos)?,
            top: read_f32(&mut pos)?,
            right: read_f32(&mut pos)?,
            bottom: read_f32(&mut pos)?,
        });
    }

    // Section 5: Underline / strikethrough segments
    let mut underlines = Vec::with_capacity(ul_count);
    for _ in 0..ul_count {
        underlines.push(MtrdSegment {
            x0: read_f32(&mut pos)?,
            y0: read_f32(&mut pos)?,
            x1: read_f32(&mut pos)?,
            y1: read_f32(&mut pos)?,
            stroke_width_pt: read_f32(&mut pos)?,
            color_argb: read_u32(&mut pos)?,
        });
    }

    // Section 6: Clip paths
    let mut clips = Vec::new();
    if is_v2 && pos < bytes.len() {
        let clip_count = read_u16(&mut pos)? as usize;
        for _ in 0..clip_count {
            let even_odd = read_u8(&mut pos)? != 0;
            let ops = read_ops(&mut pos)?;
            clips.push((even_odd, ops));
        }
    }

    // Section 7: Highlight rects gated by FLAG_HAS_HIGHLIGHTS
    let mut highlight_rects = Vec::new();
    if is_v2 && (flags & FLAG_HAS_HIGHLIGHTS) != 0 {
        let hl_count = read_u16(&mut pos)? as usize;
        highlight_rects.reserve(hl_count);
        for _ in 0..hl_count {
            highlight_rects.push(MtrdHighlightRect {
                left: read_f32(&mut pos)?,
                top: read_f32(&mut pos)?,
                right: read_f32(&mut pos)?,
                bottom: read_f32(&mut pos)?,
                color_argb: read_u32(&mut pos)?,
            });
        }
    }

    Ok(MtrdDecoded {
        version,
        flags,
        revision,
        outlines,
        glyphs,
        caret_stops,
        selection_rects,
        underlines,
        clips,
        highlight_rects,
    })
}

fn decode_mtrd(bytes: &[u8]) -> MtrdDecoded {
    decode_mtrd_result(bytes).expect("MTRD v2 decode failed")
}

// ============================================================================
// Synthetic PDF Builders & Structural Inspection Helpers
// ============================================================================

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

fn build_pdf_custom(
    media_box: [f32; 4],
    crop_box: Option<[f32; 4]>,
    rotate_deg: i32,
    extra_fonts: &[(&str, &str)],
    extra_xobjects: &[(&str, u32)],
    extra_objs: &[(u32, Vec<u8>)],
    stream: &[u8],
) -> Vec<u8> {
    let mut font_entries = String::from("/F1 5 0 R /F2 6 0 R /F3 7 0 R /F4 8 0 R");
    let mut custom_font_objs: Vec<(u32, Vec<u8>)> = Vec::new();
    for (oid, (res_key, base_font)) in (9u32..).zip(extra_fonts.iter()) {
        font_entries.push_str(&format!(" /{res_key} {oid} 0 R"));
        custom_font_objs.push((
            oid,
            format!("<< /Type /Font /Subtype /Type1 /BaseFont /{base_font} >>").into_bytes(),
        ));
    }

    let xobj_dict = if extra_xobjects.is_empty() {
        String::new()
    } else {
        let entries: Vec<String> = extra_xobjects
            .iter()
            .map(|(name, oid)| format!("/{name} {oid} 0 R"))
            .collect();
        format!(" /XObject << {} >>", entries.join(" "))
    };

    let crop_str = match crop_box {
        Some(c) => format!(" /CropBox [{} {} {} {}]", c[0], c[1], c[2], c[3]),
        None => String::new(),
    };
    let rot_str = if rotate_deg != 0 {
        format!(" /Rotate {rotate_deg}")
    } else {
        String::new()
    };

    let page_dict = format!(
        "<< /Type /Page /Parent 2 0 R /MediaBox [{} {} {} {}]{crop_str}{rot_str} /Resources << /Font << {font_entries} >>{xobj_dict} >> /Contents 4 0 R >>",
        media_box[0], media_box[1], media_box[2], media_box[3]
    );

    let mut objs: Vec<(u32, Vec<u8>)> = vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (3, page_dict.into_bytes()),
        (4, pdf_builder::stream_obj("", stream)),
        (
            5,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
        ),
        (
            6,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>".to_vec(),
        ),
        (
            7,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>".to_vec(),
        ),
        (
            8,
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>".to_vec(),
        ),
    ];
    objs.extend(custom_font_objs);
    for (oid, body) in extra_objs {
        objs.push((*oid, body.clone()));
    }

    pdf_builder::build_pdf(objs)
}

fn build_single_page_pdf(stream: &[u8]) -> Vec<u8> {
    build_pdf_custom([0.0, 0.0, 612.0, 792.0], None, 0, &[], &[], &[], stream)
}

fn build_minimal_hello_pdf() -> Vec<u8> {
    build_single_page_pdf(b"BT /F1 14 Tf 1 0 0 1 72 700 Tm (Hello Mattar World) Tj ET\n")
}

fn build_arabic_type0_pdf() -> Vec<u8> {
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
    let mut pdf = Vec::new();
    pdf.extend_from_slice(b"%PDF-1.4\n");
    let o1 = pdf.len();
    pdf.extend_from_slice(b"1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n");
    let o2 = pdf.len();
    pdf.extend_from_slice(b"2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n");
    let o3 = pdf.len();
    pdf.extend_from_slice(b"3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /FT1 5 0 R >> >> /Contents 4 0 R >> endobj\n");
    let o4 = pdf.len();
    pdf.extend_from_slice(format!("4 0 obj << /Length {} >> stream\n", stream.len()).as_bytes());
    pdf.extend_from_slice(stream);
    pdf.extend_from_slice(b"\nendstream endobj\n");
    let o5 = pdf.len();
    pdf.extend_from_slice(b"5 0 obj << /Type /Font /Subtype /Type0 /BaseFont /GeezaPro /Encoding /Identity-H /DescendantFonts [6 0 R] /ToUnicode 7 0 R >> endobj\n");
    let o6 = pdf.len();
    pdf.extend_from_slice(b"6 0 obj << /Type /Font /Subtype /CIDFontType2 /BaseFont /GeezaPro /DW 600 /CIDToGIDMap /Identity >> endobj\n");
    let o7 = pdf.len();
    pdf.extend_from_slice(format!("7 0 obj << /Length {} >> stream\n", tounicode.len()).as_bytes());
    pdf.extend_from_slice(tounicode.as_bytes());
    pdf.extend_from_slice(b"\nendstream endobj\n");
    let xref = pdf.len();
    pdf.extend_from_slice(b"xref\n0 8\n0000000000 65535 f \n");
    for off in [o1, o2, o3, o4, o5, o6, o7] {
        pdf.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
    }
    pdf.extend_from_slice(
        format!("trailer << /Size 8 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n").as_bytes(),
    );
    pdf
}

fn read_page_stream_text(bytes: &[u8], page_index: usize) -> String {
    let reader = PdfDocumentReader::parse(bytes).expect("PdfDocumentReader::parse");
    let pdf = reader.pdf_slice(bytes);
    let page = reader.page(pdf, page_index).expect("reader.page");
    let decoded = reader
        .read_page_content_bytes(pdf, page)
        .expect("read_page_content_bytes");
    String::from_utf8_lossy(&decoded).into_owned()
}

fn assert_type0_subset_font_present(bytes: &[u8], page_index: usize, key_prefix: &str) {
    let reader = PdfDocumentReader::parse(bytes).expect("PdfDocumentReader::parse");
    let pdf = reader.pdf_slice(bytes);
    let page = reader.page(pdf, page_index).expect("reader.page");
    let fonts_val = page
        .resources
        .get("Font")
        .expect("Page /Resources missing /Font");
    let fonts_resolved = reader.resolve(pdf, fonts_val).expect("resolve /Font");
    let fonts_dict = fonts_resolved.as_dict().expect("/Font not dict");

    let matching: Vec<(&String, _)> = fonts_dict
        .iter()
        .filter(|(k, _)| k.starts_with(key_prefix))
        .collect();
    assert!(
        !matching.is_empty(),
        "Expected font resource key starting with {key_prefix:?}, found keys: {:?}",
        fonts_dict.keys().collect::<Vec<_>>()
    );

    for (key, fref) in matching {
        let fobj = reader.resolve(pdf, fref).expect("resolve font object");
        let fdict = fobj.as_dict().expect("font object not dict");
        assert_eq!(
            fdict.get("Subtype").and_then(|v| v.as_name()),
            Some("Type0"),
            "Font {key} must be /Subtype /Type0"
        );
        assert_eq!(
            fdict.get("Encoding").and_then(|v| v.as_name()),
            Some("Identity-H"),
            "Font {key} must use /Encoding /Identity-H"
        );
        let tounicode = fdict
            .get("ToUnicode")
            .and_then(|v| reader.resolve(pdf, v))
            .expect("Type0 font missing /ToUnicode");
        let tounicode_bytes = reader
            .decode_stream(pdf, &tounicode)
            .expect("decode /ToUnicode");
        assert!(
            !tounicode_bytes.is_empty(),
            "Font {key} /ToUnicode must be non-empty"
        );
        let desc_arr = fdict
            .get("DescendantFonts")
            .and_then(|v| reader.resolve(pdf, v))
            .expect("Type0 missing /DescendantFonts");
        let arr = desc_arr.as_array().expect("/DescendantFonts not array");
        assert!(!arr.is_empty(), "Font {key} empty /DescendantFonts");
        let cid_obj = reader.resolve(pdf, &arr[0]).expect("resolve CIDFont");
        let cid_dict = cid_obj.as_dict().expect("CIDFont not dict");
        assert_eq!(
            cid_dict.get("Subtype").and_then(|v| v.as_name()),
            Some("CIDFontType2"),
            "Font {key} descendant must be /CIDFontType2"
        );
        let fd_obj = cid_dict
            .get("FontDescriptor")
            .and_then(|v| reader.resolve(pdf, v))
            .expect("CIDFont missing /FontDescriptor");
        let fd_dict = fd_obj.as_dict().expect("FontDescriptor not dict");
        let ff2 = fd_dict
            .get("FontFile2")
            .and_then(|v| reader.resolve(pdf, v))
            .expect("FontDescriptor missing /FontFile2");
        let ff2_bytes = reader.decode_stream(pdf, &ff2).expect("decode /FontFile2");
        assert!(
            ff2_bytes.len() > 64,
            "Font {key} embedded /FontFile2 subset unexpectedly small ({} bytes)",
            ff2_bytes.len()
        );
    }
}

#[allow(clippy::too_many_arguments)]
fn apply_style_full(
    session: &mut PdfSession,
    page_index: usize,
    node_id: &str,
    start_char: usize,
    end_char: usize,
    bold: Option<bool>,
    italic: Option<bool>,
    underline: Option<bool>,
    strikethrough: Option<bool>,
    color_argb: Option<u32>,
    font_size_pt: Option<f32>,
    font_family: Option<&str>,
    highlight_color_argb: Option<Option<u32>>,
    char_spacing_pt: Option<f32>,
    leading_pt: Option<f32>,
    timestamp_ms: u64,
) -> PdfResult<MutationFrame> {
    session.apply_inline_style(
        page_index,
        node_id,
        start_char,
        end_char,
        bold,
        italic,
        underline,
        strikethrough,
        color_argb,
        font_size_pt,
        font_family,
        highlight_color_argb,
        char_spacing_pt,
        leading_pt,
        timestamp_ms,
    )
}

fn make_add_text_req(page_index: usize, text: &str, x_pt: f32, y_pt: f32) -> AddTextRequest {
    AddTextRequest {
        page_index,
        text: text.to_string(),
        x_pt,
        y_pt,
        width_pt: 220.0,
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
        timestamp_ms: 1000,
    }
}

fn outline_signature(decoded: &MtrdDecoded) -> Vec<(u16, usize, f32, f32)> {
    decoded
        .glyphs
        .iter()
        .map(|g| {
            let op_count = decoded
                .outlines
                .get(&g.outline_id)
                .map(|ops| ops.len())
                .unwrap_or(0);
            // Static (non-variable) bundled faces such as Inter ship bold/italic as separate
            // files with identical contour op-counts and (for italic) identical advance widths.
            // Use advance plus a rounded coordinate digest of the outline ops so slanted/skewed
            // styles (italic) are still distinguished from their upright counterparts.
            let mut coord_digest: f32 = 0.0;
            if let Some(ops) = decoded.outlines.get(&g.outline_id) {
                for op in ops {
                    match op {
                        OutlineOp::MoveTo(x, y) | OutlineOp::LineTo(x, y) => {
                            coord_digest += (x * 100.0).round() + (y * 100.0).round() * 1000.0;
                        }
                        OutlineOp::QuadTo(cx, cy, x, y)
                        | OutlineOp::CubicTo(cx, cy, x, y, _, _) => {
                            coord_digest += (cx * 100.0).round()
                                + (cy * 100.0).round() * 1000.0
                                + (x * 100.0).round() * 1e6
                                + (y * 100.0).round() * 1e9;
                        }
                        OutlineOp::Close => {}
                    }
                }
            }
            let advance = (g.advance_pt * 100.0).round() / 100.0;
            (g.char_utf16, op_count, advance, coord_digest)
        })
        .collect()
}

fn count_operator_occurrences(stream: &str, needle: &str) -> usize {
    stream.match_indices(needle).count()
}

// ============================================================================
// Feature coverage
// ============================================================================

/// Switch existing Helvetica node to "Inter" -> reopen verifies
/// `MattarInter_*` resource key, `/Subtype /Type0`, `/FontFile2`, `/ToUnicode`, non-empty text.
#[test]
fn switch_helvetica_to_inter_embeds_type0_subset() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    let nid = nodes[0].id.clone();
    let len = nodes[0].text.chars().count();

    let frame = apply_style_full(
        &mut session,
        0,
        &nid,
        0,
        len,
        None,
        None,
        None,
        None,
        None,
        None,
        Some("Inter"),
        None,
        None,
        None,
        1000,
    )
    .expect("apply Inter");
    let decoded = decode_mtrd(&frame.display_list_bytes);
    assert!(!decoded.glyphs.is_empty());

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("compile_save");
    assert_type0_subset_font_present(&saved, 0, "MattarInter_");

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list reopened");
    assert_eq!(after.len(), 1);
    assert_eq!(after[0].text, "Hello Mattar World");
    assert!(
        after[0].font_key.starts_with("MattarInter_"),
        "Expected MattarInter_* font_key after reopen, got {:?}",
        after[0].font_key
    );
}

/// Switch existing Helvetica node to "NotoSans" and "Noto Sans" alias ->
/// reopen verifies `MattarNoto_*` Type0 subset embedding.
#[test]
fn switch_helvetica_to_notosans_and_alias_embeds_type0_subset() {
    for family in ["NotoSans", "Noto Sans"] {
        let pdf = build_minimal_hello_pdf();
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
        let node = &session.list_text_nodes(0).expect("list")[0];
        let nid = node.id.clone();
        let len = node.text.chars().count();

        apply_style_full(
            &mut session,
            0,
            &nid,
            0,
            len,
            None,
            None,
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
        .expect("apply NotoSans");

        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("compile_save");
        assert_type0_subset_font_present(&saved, 0, "MattarNoto_");

        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
        let after = reopened.list_text_nodes(0).expect("list reopened");
        assert_eq!(after[0].text, "Hello Mattar World");
        assert!(
            after[0].font_key.starts_with("MattarNoto_"),
            "Family {family:?} produced unexpected font_key {:?}",
            after[0].font_key
        );
    }
}

/// "Inter" with bold/italic/bold-italic variants -> MTRD Section 1/2 produces
/// distinct glyph outlines & advances vs Regular and vs LiberationSans (Helvetica fallback).
#[test]
fn inter_bold_italic_distinct_outlines_and_advances() {
    let shape_variant = |family: &str, bold: bool, italic: bool| -> MtrdDecoded {
        let pdf = build_single_page_pdf(
            b"BT /F1 16 Tf 1 0 0 1 72 700 Tm (Inter Typography Test 123) Tj ET\n",
        );
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
        let node = session.list_text_nodes(0).expect("list").remove(0);
        let frame = apply_style_full(
            &mut session,
            0,
            &node.id,
            0,
            node.text.chars().count(),
            Some(bold),
            Some(italic),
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
        .expect("apply style");
        decode_mtrd(&frame.display_list_bytes)
    };

    let helv_reg = shape_variant("Helvetica", false, false);
    let inter_reg = shape_variant("Inter", false, false);
    let inter_bold = shape_variant("Inter", true, false);
    let inter_ital = shape_variant("Inter", false, true);
    let inter_bi = shape_variant("Inter", true, true);

    assert!(!inter_reg.outlines.is_empty());
    assert!(!inter_bold.outlines.is_empty());
    assert!(!inter_ital.outlines.is_empty());
    assert!(!inter_bi.outlines.is_empty());

    assert_ne!(
        outline_signature(&inter_reg),
        outline_signature(&helv_reg),
        "Inter Regular outlines must be distinct from Helvetica/LiberationSans"
    );
    assert_ne!(
        outline_signature(&inter_reg),
        outline_signature(&inter_bold),
        "Inter Bold outlines must differ from Inter Regular"
    );
    assert_ne!(
        outline_signature(&inter_reg),
        outline_signature(&inter_ital),
        "Inter Italic outlines must differ from Inter Regular"
    );
    assert_ne!(
        outline_signature(&inter_bold),
        outline_signature(&inter_bi),
        "Inter BoldItalic outlines must differ from Inter Bold"
    );

    let total_adv = |d: &MtrdDecoded| -> f32 { d.glyphs.iter().map(|g| g.advance_pt).sum() };
    assert!(total_adv(&inter_reg) > 50.0);
    assert!(
        (total_adv(&inter_bold) - total_adv(&inter_reg)).abs() > 0.5,
        "Expected distinct total advance between Inter Regular and Bold"
    );
}

/// "NotoSans" with bold variant + `add_text_node` using "Inter" and "NotoSans" ->
/// reopen preserves text and Type0 subsets.
#[test]
fn notosans_bold_and_add_text_node_inter_notosans_roundtrip() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let orig = session.list_text_nodes(0).expect("list").remove(0);

    apply_style_full(
        &mut session,
        0,
        &orig.id,
        0,
        orig.text.chars().count(),
        Some(true),
        Some(false),
        None,
        None,
        None,
        None,
        Some("NotoSans"),
        None,
        None,
        None,
        1000,
    )
    .expect("NotoSans Bold");

    let mut req_inter = make_add_text_req(0, "Added Inter Box", 72.0, 220.0);
    req_inter.font_family = "Inter".to_string();
    session.add_text_node(req_inter).expect("add Inter");

    let mut req_noto = make_add_text_req(0, "Added Noto Box", 72.0, 300.0);
    req_noto.font_family = "NotoSans".to_string();
    req_noto.bold = true;
    session.add_text_node(req_noto).expect("add NotoSans");

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("compile_save");
    assert_type0_subset_font_present(&saved, 0, "MattarInter_");
    assert_type0_subset_font_present(&saved, 0, "MattarNoto_");

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let texts: Vec<String> = reopened
        .list_text_nodes(0)
        .expect("list")
        .into_iter()
        .map(|n| n.text)
        .collect();
    assert!(texts.iter().any(|t| t == "Hello Mattar World"));
    assert!(texts.iter().any(|t| t == "Added Inter Box"));
    assert!(texts.iter().any(|t| t == "Added Noto Box"));
}

/// `apply_inline_style` with `font_family = Some("Times-Roman")` updates `font_key`
/// and outlines, persisting after save/reopen.
#[test]
fn apply_inline_style_font_family_times_roman_persists() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let node = session.list_text_nodes(0).expect("list").remove(0);

    let promo = session.promote_node(0, &node.id).expect("promote");
    let helv_decoded = decode_mtrd(&promo.display_list_bytes);

    let frame = apply_style_full(
        &mut session,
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
        Some("Times-Roman"),
        None,
        None,
        None,
        1000,
    )
    .expect("switch to Times-Roman");
    let times_decoded = decode_mtrd(&frame.display_list_bytes);
    assert!(
        times_decoded
            .glyphs
            .iter()
            .any(|g| (g.style_flags & STYLE_SERIF) != 0),
        "Expected STYLE_SERIF flag after switching to Times-Roman"
    );
    assert_ne!(
        outline_signature(&helv_decoded),
        outline_signature(&times_decoded),
        "Times-Roman outlines must differ from Helvetica"
    );

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list reopened");
    assert_eq!(after[0].text, "Hello Mattar World");
    assert_ne!(after[0].font_key, node.font_key);
}

/// `apply_inline_style` with `char_spacing_pt = Some(2.5)` widens Section 2 glyph
/// x-positions and persists after reopen.
#[test]
fn apply_inline_style_char_spacing_widens_glyphs_and_persists() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let node = session.list_text_nodes(0).expect("list").remove(0);
    let promo = session.promote_node(0, &node.id).expect("promote");
    let base_dec = decode_mtrd(&promo.display_list_bytes);
    let base_span = base_dec.glyphs.last().unwrap().x_pt - base_dec.glyphs.first().unwrap().x_pt;

    let spaced_frame = apply_style_full(
        &mut session,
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
        None,
        Some(2.5),
        None,
        1000,
    )
    .expect("apply char_spacing_pt");
    let spaced_dec = decode_mtrd(&spaced_frame.display_list_bytes);
    let spaced_span =
        spaced_dec.glyphs.last().unwrap().x_pt - spaced_dec.glyphs.first().unwrap().x_pt;
    assert!(
        spaced_span > base_span + 15.0,
        "char_spacing_pt=2.5 must widen glyph span significantly (base={base_span}, spaced={spaced_span})"
    );

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list");
    assert!((after[0].char_spacing_pt - 2.5).abs() <= 0.1);
}

/// `apply_inline_style` with `leading_pt = Some(24.0)` on multi-line node increases
/// baseline-to-baseline delta and persists after reopen.
#[test]
fn apply_inline_style_leading_increases_line_delta_and_persists() {
    let stream = "BT /F1 12 Tf 1 0 0 1 72 700 Tm (First line of paragraph\nSecond line of paragraph) Tj ET\n";
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let node = session.list_text_nodes(0).expect("list").remove(0);

    let frame = apply_style_full(
        &mut session,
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
        None,
        None,
        Some(24.0),
        1000,
    )
    .expect("apply leading_pt");

    let dec = decode_mtrd(&frame.display_list_bytes);
    let mut baselines: Vec<f32> = dec.glyphs.iter().map(|g| g.baseline_pt).collect();
    baselines.sort_by(|a, b| a.partial_cmp(b).unwrap());
    baselines.dedup_by(|a, b| (*a - *b).abs() < 0.5);
    assert!(baselines.len() >= 2, "Expected >= 2 baselines");
    let delta = baselines[1] - baselines[0];
    assert!(
        (delta - 24.0).abs() <= 1.0,
        "Expected baseline delta ~24.0pt, got {delta}"
    );

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let summary = &reopened.list_text_nodes(0).expect("list")[0];
    let detail = &reopened.list_text_node_details(0).expect("details")[0];
    assert!((summary.leading_pt - 24.0).abs() <= 0.25);
    assert!((detail.leading_pt - 24.0).abs() <= 0.25);
}

/// `apply_inline_style` with `highlight_color_argb = Some(Some(0xFFFFF59D))` sets
/// highlight color and persists after reopen, while `Some(None)` clears it.
#[test]
fn apply_inline_style_highlight_set_and_clear_persists() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let node = session.list_text_nodes(0).expect("list").remove(0);

    apply_style_full(
        &mut session,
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
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("set highlight");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let n1 = reopened.list_text_nodes(0).expect("list").remove(0);
    assert_eq!(n1.highlight_color_argb, Some(0xFFFF_F59D));

    apply_style_full(
        &mut reopened,
        0,
        &n1.id,
        0,
        n1.text.chars().count(),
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

    let saved2 = reopened.compile_save(SaveMode::Incremental).expect("save2");
    let mut reopened2 = PdfSession::open(Arc::new(saved2), None).expect("reopen2");
    let n2 = reopened2.list_text_nodes(0).expect("list").remove(0);
    assert_eq!(n2.highlight_color_argb, None);
}

/// Increasing `font_size_pt` / `leading_pt` in a clear multi-paragraph column triggers
/// `apply_collision_gated_paragraph_flow_checked` and shifts sibling `top_pt` downward cleanly.
#[test]
fn font_size_and_leading_growth_triggers_collision_gated_flow() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Top Paragraph Line One) Tj\n",
        "0 -14 Td (Top Paragraph Line Two) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 650 Tm (Lower Sibling Paragraph) Tj ET\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let before = session.list_text_nodes(0).expect("list");
    assert_eq!(before.len(), 2);
    let top_id = before[0].id.clone();
    let sib_id = before[1].id.clone();
    let sib_orig_top = before[1].top_pt;

    let frame = apply_style_full(
        &mut session,
        0,
        &top_id,
        0,
        before[0].text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        Some(22.0),
        None,
        None,
        None,
        Some(28.0),
        1000,
    )
    .expect("grow font_size and leading");
    assert_eq!(frame.dirty_mask & DirtyMask::COLLISION, 0);
    assert!(
        frame.needs_static_rebake,
        "Sibling flow must trigger needs_static_rebake"
    );

    let after = session.list_text_nodes(0).expect("list after");
    let sib_new_top = after.iter().find(|n| n.id == sib_id).unwrap().top_pt;
    assert!(
        sib_new_top > sib_orig_top + 10.0,
        "Expected sibling top_pt to shift downward (orig={sib_orig_top}, new={sib_new_top})"
    );

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let re_sib = reopened
        .list_text_nodes(0)
        .expect("reopen list")
        .into_iter()
        .find(|n| n.text == "Lower Sibling Paragraph")
        .unwrap();
    assert!((re_sib.top_pt - sib_new_top).abs() <= 0.25);
}

/// `TextNodeSummary` exposes `is_underline` & `is_strikethrough` accurately
/// before and after save/reopen.
#[test]
fn summary_exposes_underline_and_strikethrough_roundtrip() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);
    assert!(!n.is_underline);
    assert!(!n.is_strikethrough);

    apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        n.text.chars().count(),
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
    .expect("style");

    let live = session.list_text_nodes(0).expect("list live").remove(0);
    assert!(live.is_underline);
    assert!(live.is_strikethrough);

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let re = reopened.list_text_nodes(0).expect("list re").remove(0);
    assert!(re.is_underline);
    assert!(re.is_strikethrough);
}

/// `TextNodeSummary` exposes `highlight_color_argb`, `char_spacing_pt`, and
/// `leading_pt` accurately after reopen.
#[test]
fn summary_exposes_highlight_char_spacing_and_leading_roundtrip() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (First line) Tj\n",
        "0 -14 Td (Second line) Tj ET\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);

    apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFF80_CBC4)),
        Some(1.75),
        Some(20.0),
        1000,
    )
    .expect("style");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let re = reopened.list_text_nodes(0).expect("list re").remove(0);
    assert_eq!(re.highlight_color_argb, Some(0xFF80_CBC4));
    assert!((re.char_spacing_pt - 1.75).abs() <= 0.1);
    assert!((re.leading_pt - 20.0).abs() <= 0.25);
}

/// `TextNodeDetail` exposes matching `highlight_color_argb`, `is_underline`,
/// `is_strikethrough`, `char_spacing_pt`, `leading_pt`.
#[test]
fn detail_exposes_matching_style_fields_roundtrip() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);

    apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        Some(true),
        Some(true),
        None,
        None,
        None,
        Some(Some(0xFFFF_E082)),
        Some(1.25),
        Some(19.0),
        1000,
    )
    .expect("style");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let summary = reopened.list_text_nodes(0).expect("list").remove(0);
    let detail = reopened
        .list_text_node_details(0)
        .expect("details")
        .remove(0);

    assert_eq!(detail.highlight_color_argb, summary.highlight_color_argb);
    assert_eq!(detail.highlight_color_argb, Some(0xFFFF_E082));
    assert!(detail.is_underline);
    assert!(detail.is_strikethrough);
    assert!((detail.char_spacing_pt - summary.char_spacing_pt).abs() <= 0.05);
    assert!((detail.char_spacing_pt - 1.25).abs() <= 0.1);
    assert!((detail.leading_pt - summary.leading_pt).abs() <= 0.05);
}

/// Emitted highlight wraps in `/MattarHighlight << /Color ... >> BDC ... EMC` in
/// saved PDF stream and re-attaches on reopen.
#[test]
fn emitted_highlight_uses_mattar_highlight_bdc_and_reattaches() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);

    apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("highlight");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let stream_text = read_page_stream_text(&saved, 0);
    assert!(
        stream_text.contains("/MattarHighlight"),
        "Saved PDF stream missing /MattarHighlight BDC tag:\n{stream_text}"
    );
    assert!(stream_text.contains("BDC"));
    assert!(stream_text.contains("EMC"));

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list");
    assert_eq!(after[0].highlight_color_argb, Some(0xFFFF_F59D));
}

/// Emitted underline & strikethrough wrap in `/MattarDecoration << /Kind /Underline >>`
/// and `/StrikeOut` `BDC ... EMC` and re-attach on reopen.
#[test]
fn emitted_underline_and_strikeout_use_mattar_decoration_bdc_and_reattach() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);

    apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        n.text.chars().count(),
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
    .expect("underline + strike");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let stream_text = read_page_stream_text(&saved, 0);
    assert!(
        stream_text.contains("/MattarDecoration"),
        "Missing /MattarDecoration in stream:\n{stream_text}"
    );
    assert!(
        stream_text.contains("/Underline"),
        "Missing /Underline kind in stream:\n{stream_text}"
    );
    assert!(
        stream_text.contains("/StrikeOut"),
        "Missing /StrikeOut kind in stream:\n{stream_text}"
    );

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list").remove(0);
    assert!(after.is_underline);
    assert!(after.is_strikethrough);
}

/// Third-party PDF with unmarked thin horizontal rule below baseline
/// (`y ~ baseline + 0.05..0.22 * font_size`) is detected as `is_underline = true`.
#[test]
fn third_party_geometric_underline_detected() {
    // Baseline at PDF y = 700 -> visual y = 92; font size = 12pt.
    // Rule at PDF y = 698.0 -> visual y = 94.0 (baseline + 2.0pt = 0.167 * 12pt).
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Underlined Third Party) Tj ET\n",
        "q 0 0 0 RG 1 w 72 698.0 m 205 698.0 l S Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    assert!(
        nodes[0].is_underline,
        "Expected geometric underline detection on third-party rule"
    );
    assert!(!nodes[0].is_strikethrough);
}

/// Third-party PDF with unmarked thin horizontal rule at strikethrough height
/// (`y ~ baseline - 0.18..0.42 * font_size`) is detected as `is_strikethrough = true`.
#[test]
fn third_party_geometric_strikethrough_detected() {
    // Baseline at PDF y = 700 -> visual y = 92; font size = 12pt.
    // Rule at PDF y = 703.6 -> visual y = 88.4 (baseline - 3.6pt = 0.30 * 12pt).
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Struck Third Party) Tj ET\n",
        "q 0.8 0 0 RG 1 w 72 703.6 m 185 703.6 l S Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    assert!(
        nodes[0].is_strikethrough,
        "Expected geometric strikethrough detection on third-party rule"
    );
    assert!(!nodes[0].is_underline);
}

/// `promote_node` + `build_layer_preview_pdfs` suppresses parsed highlight/decoration
/// spans during `3 Tr` underlay generation; `delete_node` leaves zero `/MattarHighlight` or
/// `/MattarDecoration` operators in saved stream.
#[test]
fn underlay_suppresses_highlight_decoration_and_delete_leaves_no_orphans() {
    let pdf = build_minimal_hello_pdf();
    let mut s1 = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = s1.list_text_nodes(0).expect("list").remove(0);
    apply_style_full(
        &mut s1,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        Some(true),
        Some(true),
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("style");
    let decorated_pdf = s1
        .compile_save(SaveMode::Incremental)
        .expect("save decorated");

    let mut s2 = PdfSession::open(Arc::new(decorated_pdf), None).expect("reopen decorated");
    let dn = s2.list_text_nodes(0).expect("list").remove(0);
    s2.promote_node(0, &dn.id).expect("promote");
    let previews = s2.build_layer_preview_pdfs(0).expect("layer_preview");
    let underlay_text = read_page_stream_text(&previews.underlay_pdf, 0);
    assert!(underlay_text.contains("3 Tr"), "Underlay missing 3 Tr");
    assert!(
        !underlay_text.contains("/MattarHighlight"),
        "Underlay 3 Tr must suppress /MattarHighlight:\n{underlay_text}"
    );
    assert!(
        !underlay_text.contains("/MattarDecoration"),
        "Underlay 3 Tr must suppress /MattarDecoration:\n{underlay_text}"
    );

    s2.delete_node(0, &dn.id, 2000).expect("delete_node");
    let deleted_pdf = s2.compile_save(SaveMode::Incremental).expect("save delete");
    let del_stream = read_page_stream_text(&deleted_pdf, 0);
    assert!(
        !del_stream.contains("/MattarHighlight"),
        "Deleted node left orphaned /MattarHighlight:\n{del_stream}"
    );
    assert!(
        !del_stream.contains("/MattarDecoration"),
        "Deleted node left orphaned /MattarDecoration:\n{del_stream}"
    );
    let mut s3 = PdfSession::open(Arc::new(deleted_pdf), None).expect("reopen deleted");
    assert!(s3.list_text_nodes(0).expect("list").is_empty());
}

/// `MutationFrame.display_list_bytes` sets `FLAG_HAS_HIGHLIGHTS = 1 << 3` and
/// emits Section 7 `highlight_rects` when highlight is applied.
#[test]
fn mtrd_section7_flag_and_highlight_rects_emitted() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);

    let frame = apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("highlight");

    let dec = decode_mtrd(&frame.display_list_bytes);
    assert_eq!(dec.revision, frame.revision);
    assert!(!dec.caret_stops.is_empty());
    assert!(dec.clips.is_empty());
    assert!(
        dec.selection_rects
            .iter()
            .all(|r| r.right >= r.left && r.bottom >= r.top)
    );
    assert_ne!(
        dec.flags & FLAG_HAS_HIGHLIGHTS,
        0,
        "Expected FLAG_HAS_HIGHLIGHTS (8) in MTRD flags, got 0x{:x}",
        dec.flags
    );
    assert!(
        !dec.highlight_rects.is_empty(),
        "Expected Section 7 highlight_rects"
    );
    assert_eq!(dec.highlight_rects[0].color_argb, 0xFFFF_F59D);
}

/// Section 7 rects match multi-line text bounds and exact `u32` ARGB color.
#[test]
fn mtrd_section7_rects_match_multiline_bounds_and_argb() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Line one longer phrase) Tj\n",
        "0 -16 Td (Line two phrase) Tj ET\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);

    let argb = 0xAA12_3456;
    let frame = apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(argb)),
        None,
        None,
        1000,
    )
    .expect("multiline highlight");

    let dec = decode_mtrd(&frame.display_list_bytes);
    assert!(
        dec.highlight_rects.len() >= 2,
        "Expected >= 2 Section 7 rects for 2 lines, got {}",
        dec.highlight_rects.len()
    );
    for r in &dec.highlight_rects {
        assert_eq!(r.color_argb, argb);
        assert!(r.right > r.left);
        assert!(r.bottom > r.top);
    }
    assert!(
        dec.highlight_rects[1].top > dec.highlight_rects[0].top,
        "Second line highlight rect must be below first line"
    );
}

/// Untouched passthrough shaping on a reopened PDF containing `/MattarHighlight`
/// also emits Section 7 `highlight_rects` in `MutationFrame`.
#[test]
fn mtrd_section7_emitted_on_untouched_passthrough_reopened_highlight() {
    let pdf = build_minimal_hello_pdf();
    let mut s1 = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = s1.list_text_nodes(0).expect("list").remove(0);
    apply_style_full(
        &mut s1,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFFCC_FF90)),
        None,
        None,
        1000,
    )
    .expect("highlight");
    let saved = s1.compile_save(SaveMode::Incremental).expect("save");

    let mut s2 = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let re = s2.list_text_nodes(0).expect("list").remove(0);
    let promo = s2.promote_node(0, &re.id).expect("promote untouched");
    let dec = decode_mtrd(&promo.display_list_bytes);
    assert_ne!(dec.flags & FLAG_HAS_HIGHLIGHTS, 0);
    assert!(!dec.highlight_rects.is_empty());
    assert_eq!(dec.highlight_rects[0].color_argb, 0xFFCC_FF90);
}

/// Clearing highlight resets `FLAG_HAS_HIGHLIGHTS` / `highlight_count == 0` in
/// subsequent `MutationFrame`.
#[test]
fn clearing_highlight_resets_flag_has_highlights_and_section7() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);
    let len = n.text.chars().count();

    let f_set = apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        len,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("set highlight");
    assert!(
        !decode_mtrd(&f_set.display_list_bytes)
            .highlight_rects
            .is_empty()
    );

    let f_clr = apply_style_full(
        &mut session,
        0,
        &n.id,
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
        2000,
    )
    .expect("clear highlight");
    let dec_clr = decode_mtrd(&f_clr.display_list_bytes);
    assert!(
        (dec_clr.flags & FLAG_HAS_HIGHLIGHTS) == 0 || dec_clr.highlight_rects.is_empty(),
        "Expected cleared highlight in MTRD Section 7"
    );
    assert!(dec_clr.highlight_rects.is_empty());
}

/// `list_vector_nodes` extracts painted filled/stroked `re`, `m/l/h`, and `m/c` paths
/// with accurate `bounds_pt`, `fill_color_argb`, `stroke_color_argb`, `stroke_width_pt`.
#[test]
fn list_vector_nodes_extracts_re_polyline_and_bezier_with_styles() {
    let stream = concat!(
        "q 0.2 0.4 0.8 rg 0.9 0.1 0.1 RG 2.5 w 100 500 120 60 re B Q\n",
        "q 0.1 0.6 0.2 RG 3 w 300 500 m 380 500 l 340 570 l h S Q\n",
        "q 0.4 0.2 0.7 RG 1.5 w 100 400 m 130 440 170 440 200 400 c S Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let vecs: Vec<VectorNodeSummary> = session.list_vector_nodes(0).expect("list_vector_nodes");
    assert_eq!(
        vecs.len(),
        3,
        "Expected 3 VectorPathNodes (re, m/l/h, m/c), got {vecs:?}"
    );

    // 1. Filled + stroked rectangle at x=[100..220], y_pdf=[500..560] => visual top=232, bottom=292
    let rect_node = vecs
        .iter()
        .find(|v| (v.left_pt - 100.0).abs() <= 1.5 && (v.right_pt - 220.0).abs() <= 1.5)
        .expect("missing re VectorNodeSummary");
    assert!((rect_node.top_pt - 232.0).abs() <= 1.5);
    assert!((rect_node.bottom_pt - 292.0).abs() <= 1.5);
    assert!(rect_node.fill_color_argb.is_some());
    assert!(rect_node.stroke_color_argb.is_some());
    assert!((rect_node.stroke_width_pt - 2.5).abs() <= 0.1);

    // 2. Stroked triangle
    let tri_node = vecs
        .iter()
        .find(|v| (v.left_pt - 300.0).abs() <= 1.5 && (v.right_pt - 380.0).abs() <= 1.5)
        .expect("missing triangle VectorNodeSummary");
    assert_eq!(tri_node.fill_color_argb, None);
    assert!(tri_node.stroke_color_argb.is_some());
    assert!((tri_node.stroke_width_pt - 3.0).abs() <= 0.1);

    // 3. Stroked cubic bezier
    let curve_node = vecs
        .iter()
        .find(|v| (v.left_pt - 100.0).abs() <= 1.5 && (v.right_pt - 200.0).abs() <= 1.5)
        .expect("missing bezier VectorNodeSummary");
    assert_eq!(curve_node.fill_color_argb, None);
    assert!(curve_node.stroke_color_argb.is_some());
    assert!((curve_node.stroke_width_pt - 1.5).abs() <= 0.1);
}

/// `hit_test_vector` returns the top matching vector node ID inside path bounds
/// and `None` outside.
#[test]
fn hit_test_vector_returns_top_node_inside_and_none_outside() {
    let stream = concat!(
        "q 0.2 0.4 0.8 rg 100 500 120 80 re f Q\n",
        "q 0.9 0.2 0.2 rg 130 520 60 40 re f Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let vecs = session.list_vector_nodes(0).expect("list_vector_nodes");
    assert_eq!(vecs.len(), 2);
    let bottom_id = vecs[0].id.clone();
    let top_id = vecs[1].id.clone();

    // Overlapping center (160, visual ~252) must return the top-most Z-order node
    let hit_overlap = session
        .hit_test_vector(0, 160.0, 252.0)
        .expect("hit_test_vector");
    assert_eq!(hit_overlap.as_deref(), Some(top_id.as_str()));

    // Non-overlapping corner of first rect (105, visual ~220)
    let hit_bottom = session
        .hit_test_vector(0, 105.0, 220.0)
        .expect("hit_test_vector");
    assert_eq!(hit_bottom.as_deref(), Some(bottom_id.as_str()));

    // Empty space
    let miss = session
        .hit_test_vector(0, 20.0, 20.0)
        .expect("hit_test_vector");
    assert_eq!(miss, None);
}

/// `recolor_vector_node` updates fill color, stroke color, and stroke width;
/// save + reopen persists new values without duplicating original vector operators.
#[test]
fn recolor_vector_node_persists_without_duplicate_operators() {
    let stream = "q 0.2 0.4 0.8 rg 0 0 0 RG 1 w 100 500 120 60 re B Q\n";
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let vecs = session.list_vector_nodes(0).expect("list");
    assert_eq!(vecs.len(), 1);
    let vid = vecs[0].id.clone();

    let new_fill = 0xFF11_AA33;
    let new_stroke = 0xFFEE_2244;
    let frame = session
        .recolor_vector_node(0, &vid, Some(new_fill), Some(new_stroke), Some(4.5), 1000)
        .expect("recolor_vector_node");
    assert_ne!(frame.dirty_mask, DirtyMask::CLEAN);

    for mode in [SaveMode::Incremental, SaveMode::FullOptimize] {
        let saved = session.compile_save(mode).expect("compile_save");
        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
        let after = reopened.list_vector_nodes(0).expect("list reopened");
        assert_eq!(
            after.len(),
            1,
            "Expected exactly 1 vector node (no duplicates) in {mode:?}"
        );
        assert_eq!(after[0].fill_color_argb, Some(new_fill));
        assert_eq!(after[0].stroke_color_argb, Some(new_stroke));
        assert!((after[0].stroke_width_pt - 4.5).abs() <= 0.1);
    }
}

/// `transform_node` translates a `VectorPathNode`, suppresses original `raw_slice`
/// in `3 Tr` underlay, and persists new coordinates on reopen.
#[test]
fn transform_node_moves_vector_suppresses_underlay_and_persists() {
    let stream = "q 0.2 0.4 0.8 rg 100 500 120 60 re f Q\n";
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let orig = session.list_vector_nodes(0).expect("list").remove(0);

    session
        .transform_node(0, &orig.id, 40.0, 50.0, 1.0, 1.0, 1000)
        .expect("transform vector");

    let previews = session.build_layer_preview_pdfs(0).expect("layer_preview");
    let mut underlay_sess =
        PdfSession::open(Arc::new(previews.underlay_pdf), None).expect("open underlay");
    assert!(
        underlay_sess
            .list_vector_nodes(0)
            .expect("underlay vecs")
            .is_empty(),
        "Edited/moved VectorPathNode must be suppressed from underlay preview"
    );

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_vector_nodes(0).expect("list reopened");
    assert_eq!(after.len(), 1);
    assert!((after[0].left_pt - (orig.left_pt + 40.0)).abs() <= 1.0);
    assert!((after[0].top_pt - (orig.top_pt + 50.0)).abs() <= 1.0);
}

/// `delete_node` removes a `VectorPathNode` from `list_vector_nodes` after
/// save/reopen and supports `undo`/`redo`.
#[test]
fn delete_vector_node_persists_and_supports_undo_redo() {
    let stream = "q 0.2 0.4 0.8 rg 100 500 120 60 re f Q\n";
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let vecs = session.list_vector_nodes(0).expect("list");
    assert_eq!(vecs.len(), 1);
    let vid = vecs[0].id.clone();

    let del_frame = session.delete_node(0, &vid, 1000).expect("delete_node");
    assert!(del_frame.can_undo);
    assert!(session.list_vector_nodes(0).expect("list").is_empty());

    let undo_frame = session.undo().expect("undo");
    assert!(undo_frame.can_redo);
    assert_eq!(session.list_vector_nodes(0).expect("list").len(), 1);

    session.redo().expect("redo");
    assert!(session.list_vector_nodes(0).expect("list").is_empty());

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    assert!(reopened.list_vector_nodes(0).expect("list").is_empty());
}

/// Valid ASCII `add_text_node` in clear space returns `Ok(AddedTextResult)` and
/// persists across reopen.
#[test]
fn add_text_node_valid_ascii_returns_ok_and_persists() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let res = session
        .add_text_node(make_add_text_req(0, "Inserted Clear Text", 72.0, 240.0))
        .expect("add_text_node");
    assert!(!res.node_id.is_empty());
    assert!(!decode_mtrd(&res.frame.display_list_bytes).glyphs.is_empty());

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let texts: Vec<String> = reopened
        .list_text_nodes(0)
        .expect("list")
        .into_iter()
        .map(|n| n.text)
        .collect();
    assert!(texts.iter().any(|t| t == "Inserted Clear Text"));
}

/// Complex-script `add_text_node` (`"مرحبا"`, `"שלום"`, `"नमस्ते"`) returns
/// `Err(PdfError::ReadOnlyScript(_))`.
#[test]
fn add_text_node_complex_scripts_return_read_only_script() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    for sample in ["مرحبا", "שלום", "नमस्ते"] {
        let err = session
            .add_text_node(make_add_text_req(0, sample, 72.0, 240.0))
            .expect_err("complex script must fail");
        assert!(
            matches!(err, PdfError::ReadOnlyScript(_)),
            "Expected PdfError::ReadOnlyScript for {sample:?}, got {err:?}"
        );
    }
}

/// Empty/whitespace-only `add_text_node` returns `Err(PdfError::InvalidPdf(_))`.
#[test]
fn add_text_node_empty_or_whitespace_returns_invalid_pdf() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    for sample in ["", "   ", "\n\t "] {
        let err = session
            .add_text_node(make_add_text_req(0, sample, 72.0, 240.0))
            .expect_err("empty text must fail");
        assert!(
            matches!(err, PdfError::InvalidPdf(_)),
            "Expected PdfError::InvalidPdf for {sample:?}, got {err:?}"
        );
    }
}

/// Out-of-bounds `page_index` returns `Err(PdfError::PageOutOfBounds(_))`.
#[test]
fn add_text_node_oob_page_returns_page_out_of_bounds() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let err = session
        .add_text_node(make_add_text_req(7, "Out of bounds", 72.0, 200.0))
        .expect_err("OOB page must fail");
    assert!(
        matches!(err, PdfError::PageOutOfBounds(7)),
        "Expected PageOutOfBounds(7), got {err:?}"
    );
}

/// Overlapping/obstructed placement triggers `PdfError::LayoutCollision` (or collision
/// threshold) cleanly without corrupting session state.
#[test]
fn add_text_node_obstructed_triggers_layout_collision_cleanly() {
    let stream = concat!(
        "BT /F1 14 Tf 1 0 0 1 72 700 Tm (Existing Blocking Text) Tj ET\n",
        "q 0.9 0.9 0.9 rg 60 560 280 50 re f Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let baseline_nodes = session.list_text_nodes(0).expect("list");

    // Place directly on top of existing text block (visual y ~ 78)
    let res = session.add_text_node(make_add_text_req(0, "Colliding Insert", 72.0, 78.0));
    match res {
        Err(PdfError::LayoutCollision(_)) => {
            assert_eq!(
                session.list_text_nodes(0).expect("list").len(),
                baseline_nodes.len()
            );
            assert!(session.compile_save(SaveMode::Incremental).is_ok());
        }
        Ok(added) => {
            assert_ne!(
                added.frame.dirty_mask & DirtyMask::COLLISION,
                0,
                "Overlapping add_text_node must either return Err(LayoutCollision) or set DirtyMask::COLLISION"
            );
            assert!(session.check_text_collision(0, &added.node_id).is_some());
            let save_err = session
                .compile_save(SaveMode::Incremental)
                .expect_err("Colliding node must fail compile_save with LayoutCollision");
            assert!(matches!(save_err, PdfError::LayoutCollision(_)));
            session.undo().expect("undo colliding insert");
            assert_eq!(
                session.list_text_nodes(0).expect("list").len(),
                baseline_nodes.len()
            );
            assert!(session.compile_save(SaveMode::Incremental).is_ok());
        }
        Err(other) => panic!("Expected LayoutCollision, got {other:?}"),
    }
}

// ============================================================================
// Boundary and corner cases
// ============================================================================

/// Unknown/empty `font_family` (`""`, `"ComicPapyrusXyz"`) gracefully falls back without panic.
#[test]
fn unknown_and_empty_font_family_falls_back_without_panic() {
    for fam in ["", "ComicPapyrusXyz", "   "] {
        let pdf = build_minimal_hello_pdf();
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
        let n = session.list_text_nodes(0).expect("list").remove(0);
        let frame = apply_style_full(
            &mut session,
            0,
            &n.id,
            0,
            n.text.chars().count(),
            None,
            None,
            None,
            None,
            None,
            None,
            Some(fam),
            None,
            None,
            None,
            1000,
        )
        .expect("fallback font_family must not error");
        let dec = decode_mtrd(&frame.display_list_bytes);
        assert!(!dec.glyphs.is_empty());
        let saved = session.compile_save(SaveMode::Incremental).expect("save");
        let mut re = PdfSession::open(Arc::new(saved), None).expect("reopen");
        assert_eq!(
            re.list_text_nodes(0).expect("list")[0].text,
            "Hello Mattar World"
        );
    }
}

/// Case/whitespace aliases (`"noto sans"`, `"INTER"`, `"NotoSans"`).
#[test]
fn font_family_case_and_whitespace_aliases() {
    let cases = [
        ("noto sans", "MattarNoto_"),
        ("INTER", "MattarInter_"),
        ("  Inter ", "MattarInter_"),
        ("NotoSans", "MattarNoto_"),
    ];
    for (fam, expected_prefix) in cases {
        let pdf = build_minimal_hello_pdf();
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
        let n = session.list_text_nodes(0).expect("list").remove(0);
        apply_style_full(
            &mut session,
            0,
            &n.id,
            0,
            n.text.chars().count(),
            None,
            None,
            None,
            None,
            None,
            None,
            Some(fam),
            None,
            None,
            None,
            1000,
        )
        .expect("apply alias");
        let saved = session.compile_save(SaveMode::Incremental).expect("save");
        assert_type0_subset_font_present(&saved, 0, expected_prefix);
    }
}

/// Switching to `"Inter"` on a PDF with existing `/MattarInter_R` resource key
/// avoids duplicate font key collisions.
#[test]
fn existing_mattar_inter_resource_key_avoids_collision() {
    let pdf = build_pdf_custom(
        [0.0, 0.0, 612.0, 792.0],
        None,
        0,
        &[("MattarInter_R", "Helvetica")],
        &[],
        &[],
        b"BT /MattarInter_R 12 Tf 1 0 0 1 72 720 Tm (Existing Key) Tj\n/F1 14 Tf 0 -30 Td (Switch Me) Tj ET\n",
    );
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let target = nodes
        .iter()
        .find(|n| n.text == "Switch Me")
        .unwrap()
        .clone();

    apply_style_full(
        &mut session,
        0,
        &target.id,
        0,
        target.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        Some("Inter"),
        None,
        None,
        None,
        1000,
    )
    .expect("switch to Inter");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved.clone()), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list");
    assert!(after.iter().any(|n| n.text == "Existing Key"));
    let switched = after.iter().find(|n| n.text == "Switch Me").unwrap();
    assert!(switched.font_key.starts_with("MattarInter_"));
    assert_ne!(
        switched.font_key, "MattarInter_R",
        "Must allocate non-colliding key instead of clobbering existing /MattarInter_R"
    );
    assert_type0_subset_font_present(&saved, 0, &switched.font_key);
}

/// Non-ASCII Latin-extended glyphs (`é, ñ, ü, —`) in `"Inter"` / `"NotoSans"` subset
/// `/ToUnicode` round-trip.
#[test]
fn latin_extended_glyphs_in_inter_and_notosans_roundtrip() {
    for fam in ["Inter", "NotoSans"] {
        let pdf = build_minimal_hello_pdf();
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
        let n = session.list_text_nodes(0).expect("list").remove(0);
        let text = "Caf\u{00E9} \u{00F1} \u{00FC} \u{2014} Dash".to_string();
        session
            .replace_text(0, &n.id, text.clone(), text.chars().count(), None, 1000)
            .expect("replace latin-ext");
        apply_style_full(
            &mut session,
            0,
            &n.id,
            0,
            text.chars().count(),
            None,
            None,
            None,
            None,
            None,
            None,
            Some(fam),
            None,
            None,
            None,
            2000,
        )
        .expect("apply family");

        let saved = session.compile_save(SaveMode::Incremental).expect("save");
        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
        let after = reopened.list_text_nodes(0).expect("list");
        assert_eq!(
            after[0].text, text,
            "Latin-extended text lost in {fam} Type0 subset round-trip"
        );
    }
}

/// Multi-line switching back and forth (`Helvetica -> Inter -> NotoSans -> Times-Roman`)
/// leaves clean active font & valid PDF.
#[test]
fn repeated_family_switching_chain_leaves_clean_active_font() {
    let stream = "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Line alpha one Line beta two) Tj ET\n";
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);
    let len = n.text.chars().count();

    for (ts, fam) in [(1000, "Inter"), (2000, "NotoSans"), (3000, "Times-Roman")] {
        apply_style_full(
            &mut session,
            0,
            &n.id,
            0,
            len,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(fam),
            None,
            None,
            None,
            ts,
        )
        .expect("switch chain");
    }

    let saved = session
        .compile_save(SaveMode::FullOptimize)
        .expect("FullOptimize save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list");
    assert_eq!(after.len(), 1);
    assert!(after[0].text.contains("Line alpha one"));
    assert!(after[0].text.contains("Line beta two"));
}

/// `start_char == end_char` (empty range) is a safe no-op or cleanly bounded.
#[test]
fn empty_char_range_inline_style_is_safe() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);
    let res = apply_style_full(
        &mut session,
        0,
        &n.id,
        3,
        3,
        Some(true),
        None,
        Some(true),
        None,
        Some(0xFFFF_0000),
        None,
        None,
        None,
        None,
        None,
        1000,
    );
    assert!(res.is_ok(), "Empty range must not error/panic: {res:?}");
    let after = session.list_text_nodes(0).expect("list");
    assert!(!after[0].is_bold);
    assert!(!after[0].is_underline);
}

/// `end_char > text.len()` clamps safely without out-of-bounds panic.
#[test]
fn out_of_bounds_end_char_clamps_safely() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);
    let frame = apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        999_999,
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
    .expect("clamped OOB range");
    assert!(!decode_mtrd(&frame.display_list_bytes).glyphs.is_empty());
    assert!(session.list_text_nodes(0).expect("list")[0].is_bold);
}

/// Negative/zero/extreme `char_spacing_pt` (`-2.0`, `0.0`, `20.0`) and `leading_pt`
/// (`0.0`, `2.0`, `120.0`) clamp safely without NaN/Inf.
#[test]
fn extreme_char_spacing_and_leading_clamp_without_nan() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);
    let len = n.text.chars().count();

    for (idx, (cs, ld)) in [(-2.0, 0.0), (0.0, 2.0), (20.0, 120.0)]
        .into_iter()
        .enumerate()
    {
        let frame = apply_style_full(
            &mut session,
            0,
            &n.id,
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
            Some(cs),
            Some(ld),
            1000 + idx as u64,
        )
        .expect("extreme spacing/leading");
        let dec = decode_mtrd(&frame.display_list_bytes);
        for g in &dec.glyphs {
            assert!(g.x_pt.is_finite() && g.baseline_pt.is_finite() && g.advance_pt.is_finite());
        }
        let s = &session.list_text_nodes(0).expect("list")[0];
        assert!(s.char_spacing_pt.is_finite() && s.leading_pt.is_finite());
        assert!(s.leading_pt > 0.0);
    }
}

/// `highlight_color_argb = None` preserves existing highlight while `Some(None)` clears it.
#[test]
fn highlight_none_preserves_existing_while_some_none_clears() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);
    let len = n.text.chars().count();

    apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        len,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("set highlight");

    // Bold update with highlight_color_argb = None must preserve highlight
    apply_style_full(
        &mut session,
        0,
        &n.id,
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
        2000,
    )
    .expect("bold with highlight None");
    assert_eq!(
        session.list_text_nodes(0).expect("list")[0].highlight_color_argb,
        Some(0xFFFF_F59D)
    );

    // Some(None) clears highlight
    apply_style_full(
        &mut session,
        0,
        &n.id,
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
        3000,
    )
    .expect("clear highlight");
    assert_eq!(
        session.list_text_nodes(0).expect("list")[0].highlight_color_argb,
        None
    );
}

/// Untouched PDF containing parsed highlight reports zero dirty mutation until
/// actually edited (`original_highlight_color_argb`).
#[test]
fn untouched_reopened_highlight_preserves_bytes_until_edited() {
    let pdf = build_minimal_hello_pdf();
    let mut s1 = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = s1.list_text_nodes(0).expect("list").remove(0);
    apply_style_full(
        &mut s1,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("set highlight");
    let baseline = s1
        .compile_save(SaveMode::Incremental)
        .expect("save baseline");

    let mut s2 = PdfSession::open(Arc::new(baseline.clone()), None).expect("reopen");
    let re = s2.list_text_nodes(0).expect("list").remove(0);
    assert_eq!(re.highlight_color_argb, Some(0xFFFF_F59D));
    s2.promote_node(0, &re.id).expect("promote");
    let noop_saved = s2.compile_save(SaveMode::Incremental).expect("noop save");
    assert_eq!(
        noop_saved, baseline,
        "Untouched reopened highlight node must save byte-identically"
    );

    apply_style_full(
        &mut s2,
        0,
        &re.id,
        0,
        re.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFF80_DEEA)),
        None,
        None,
        2000,
    )
    .expect("edit highlight");
    let edited_saved = s2.compile_save(SaveMode::Incremental).expect("edited save");
    assert_ne!(edited_saved, baseline);
}

/// Mixed-style runs (half underlined, half plain) report accurate per-node
/// summary/detail flags without crashing.
#[test]
fn mixed_style_runs_summary_and_detail_safe() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);

    let frame = apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        5,
        Some(true),
        None,
        Some(true),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        1000,
    )
    .expect("subrange style");
    let dec = decode_mtrd(&frame.display_list_bytes);
    assert!(!dec.underlines.is_empty());
    let summary = session.list_text_nodes(0).expect("list").remove(0);
    let detail = session
        .list_text_node_details(0)
        .expect("details")
        .remove(0);
    assert_eq!(summary.is_underline, detail.is_underline);
    assert!(
        !summary.is_underline,
        "Mixed underline runs should report false on whole-node summary"
    );
    assert!(
        detail.runs.iter().any(|r| r.is_underline) && detail.runs.iter().any(|r| !r.is_underline),
        "Detail runs should expose both underlined and plain spans: {:?}",
        detail.runs
    );
    assert!(!summary.is_strikethrough);
}

/// Semi-transparent / zero-alpha ARGB (`0x80FF0000`, `0x00000000`) round-trips cleanly.
#[test]
fn semi_transparent_and_zero_alpha_argb_roundtrip() {
    for argb in [0x80FF_0000u32, 0x0000_0000u32] {
        let pdf = build_minimal_hello_pdf();
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
        let n = session.list_text_nodes(0).expect("list").remove(0);
        apply_style_full(
            &mut session,
            0,
            &n.id,
            0,
            n.text.chars().count(),
            None,
            None,
            None,
            None,
            Some(0x8011_2233),
            None,
            None,
            Some(Some(argb)),
            None,
            None,
            1000,
        )
        .expect("apply semi-transparent/zero alpha");

        let saved = session.compile_save(SaveMode::Incremental).expect("save");
        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
        let s = reopened.list_text_nodes(0).expect("list").remove(0);
        let d = reopened
            .list_text_node_details(0)
            .expect("details")
            .remove(0);
        assert_eq!(s.highlight_color_argb, Some(argb));
        assert_eq!(d.highlight_color_argb, Some(argb));
    }
}

/// Page rotation `90`/`180`/`270` + non-zero `/CropBox` preserves `TextNodeSummary`/`Detail` coords.
#[test]
fn rotated_cropbox_preserves_summary_and_detail_coords() {
    for rot in [90, 180, 270] {
        let pdf = build_pdf_custom(
            [0.0, 0.0, 612.0, 792.0],
            Some([20.0, 30.0, 592.0, 762.0]),
            rot,
            &[],
            &[],
            &[],
            b"BT /F1 14 Tf 1 0 0 1 200 400 Tm (Rotated CropBox) Tj ET\n",
        );
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
        let n = session.list_text_nodes(0).expect("list").remove(0);
        apply_style_full(
            &mut session,
            0,
            &n.id,
            0,
            n.text.chars().count(),
            None,
            None,
            Some(true),
            None,
            None,
            None,
            None,
            Some(Some(0xFFFF_F59D)),
            None,
            None,
            1000,
        )
        .expect("style rotated");
        let before_s = session.list_text_nodes(0).expect("list").remove(0);
        let saved = session.compile_save(SaveMode::Incremental).expect("save");
        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
        let after_s = reopened.list_text_nodes(0).expect("list").remove(0);
        let after_d = reopened
            .list_text_node_details(0)
            .expect("details")
            .remove(0);

        assert!(
            (after_s.left_pt - before_s.left_pt).abs() <= 1.0,
            "rot={rot}"
        );
        assert!((after_s.top_pt - before_s.top_pt).abs() <= 1.0, "rot={rot}");
        assert_eq!(after_s.highlight_color_argb, Some(0xFFFF_F59D));
        assert!(after_d.is_underline);
    }
}

/// `char_spacing_pt == 0.0` & default `leading_pt` when never customized.
#[test]
fn default_char_spacing_zero_and_default_leading_when_uncustomized() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let s = session.list_text_nodes(0).expect("list").remove(0);
    let d = session
        .list_text_node_details(0)
        .expect("details")
        .remove(0);

    assert!((s.char_spacing_pt - 0.0).abs() <= 1e-4);
    assert!((d.char_spacing_pt - 0.0).abs() <= 1e-4);
    assert!(s.leading_pt > 0.0);
    assert!((s.leading_pt - d.leading_pt).abs() <= 1e-3);
}

/// `getTextNodeDetails` / `apply_inline_style` on invalid node ID / OOB page returns
/// typed error rather than panic.
#[test]
fn oob_page_and_missing_node_errors() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    assert!(matches!(
        session.list_text_node_details(99),
        Err(PdfError::PageOutOfBounds(99))
    ));
    assert!(matches!(
        session.list_text_nodes(99),
        Err(PdfError::PageOutOfBounds(99))
    ));
    let err = apply_style_full(
        &mut session,
        0,
        "nonexistent_node",
        0,
        5,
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
    .expect_err("missing node must error");
    assert!(matches!(err, PdfError::NodeNotFound(_)));

    let arabic_pdf = build_arabic_type0_pdf();
    let mut arabic_sess = PdfSession::open(Arc::new(arabic_pdf), None).expect("open arabic");
    let arabic_det = arabic_sess.list_text_node_details(0).expect("details");
    assert!(arabic_det[0].is_read_only);
    let ro_err = apply_style_full(
        &mut arabic_sess,
        0,
        &arabic_det[0].id,
        0,
        2,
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
    .expect_err("read-only script node must fail");
    assert!(matches!(ro_err, PdfError::ReadOnlyScript(_)));
}

/// Geometric fallback ignores thick filled boxes (`h > max(2.5, 0.12 * font_size)`)
/// so table borders are NOT misclassified as underlines.
#[test]
fn geometric_fallback_ignores_thick_table_boxes() {
    // Text baseline at PDF y=700, 12pt; thick box below baseline h=8pt (72 691 180 8 re f)
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Table Cell Text) Tj ET\n",
        "q 0.2 0.2 0.2 rg 72 691 180 8 re f Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    assert!(
        !nodes[0].is_underline,
        "Thick box h=8pt must NOT be misclassified as underline"
    );
    assert!(!nodes[0].is_strikethrough);
}

/// Geometric fallback ignores short horizontal rules covering `<50%` of run width
/// or outside `y` bands.
#[test]
fn geometric_fallback_ignores_short_or_out_of_band_rules() {
    // Text width ~120pt; short rule 20pt wide (<20%), plus out-of-band rule 12pt below baseline
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Plain Long Text Phrase) Tj ET\n",
        "q 0 0 0 RG 1 w 72 698.2 m 92 698.2 l S Q\n",
        "q 0 0 0 RG 1 w 72 685.0 m 220 685.0 l S Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 1);
    assert!(
        !nodes[0].is_underline,
        "Short/out-of-band rules must not trigger underline"
    );
    assert!(!nodes[0].is_strikethrough);
}

/// Moving (`transform_node`) + re-editing (`replace_text`) a highlighted+underlined+
/// strikethrough node leaves exactly 1 BDC set at new bounds (no ghosts at old coords).
#[test]
fn move_and_replace_highlighted_decorated_node_leaves_single_bdc() {
    let pdf = build_minimal_hello_pdf();
    let mut s1 = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = s1.list_text_nodes(0).expect("list").remove(0);
    apply_style_full(
        &mut s1,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        Some(true),
        Some(true),
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("style");
    let step1 = s1.compile_save(SaveMode::Incremental).expect("save1");

    let mut s2 = PdfSession::open(Arc::new(step1), None).expect("reopen1");
    let re = s2.list_text_nodes(0).expect("list").remove(0);
    let orig_top = re.top_pt;
    s2.transform_node(0, &re.id, 30.0, 60.0, 1.0, 1.0, 2000)
        .expect("move");
    s2.replace_text(0, &re.id, "Moved & Edited".to_string(), 14, None, 3000)
        .expect("replace");
    let step2 = s2.compile_save(SaveMode::Incremental).expect("save2");

    let stream = read_page_stream_text(&step2, 0);
    assert_eq!(
        count_operator_occurrences(&stream, "/MattarHighlight"),
        1,
        "Expected exactly 1 /MattarHighlight BDC after move+replace:\n{stream}"
    );
    assert_eq!(
        count_operator_occurrences(&stream, "/MattarDecoration"),
        2,
        "Expected exactly 2 /MattarDecoration BDCs (Underline + StrikeOut):\n{stream}"
    );

    let mut s3 = PdfSession::open(Arc::new(step2), None).expect("reopen2");
    let after = s3.list_text_nodes(0).expect("list").remove(0);
    assert_eq!(after.text, "Moved & Edited");
    assert!((after.top_pt - (orig_top + 60.0)).abs() <= 2.0);
    assert_eq!(after.highlight_color_argb, Some(0xFFFF_F59D));
    assert!(after.is_underline);
    assert!(after.is_strikethrough);
}

/// Form XObject / nested `q ... Q` state around `/MattarHighlight` & `/MattarDecoration`
/// parses and cleans up without corrupting graphics stack.
#[test]
fn nested_q_and_form_around_mattar_bdcs_parse_and_clean_up() {
    let stream = concat!(
        "q\n",
        "q /MattarHighlight << /Color -256 >> BDC 1 1 0 rg 72 696 90 14 re f EMC Q\n",
        "q /MattarDecoration << /Kind /Underline >> BDC 0 0 0 RG 1 w 72 698 m 162 698 l S EMC Q\n",
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Nested BDC Text) Tj ET\n",
        "Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);
    assert_eq!(n.highlight_color_argb, Some(0xFFFF_FF00));
    let n_detail = session
        .list_text_node_details(0)
        .expect("details")
        .remove(0);
    assert!(
        n_detail.runs.iter().any(|r| r.is_underline),
        "Expected nested /MattarDecoration underline to attach to node runs: {:?}",
        n_detail.runs
    );

    // Clear highlight & underline, save, and verify q/Q remain balanced and BDCs removed
    apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        Some(false),
        None,
        None,
        None,
        None,
        Some(None),
        None,
        None,
        1000,
    )
    .expect("clear nested decorations");
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let after_stream = read_page_stream_text(&saved, 0);
    assert!(!after_stream.contains("/MattarHighlight"));
    assert!(!after_stream.contains("/MattarDecoration"));
    let q_open = after_stream
        .split_whitespace()
        .filter(|&t| t == "q")
        .count();
    let q_close = after_stream
        .split_whitespace()
        .filter(|&t| t == "Q")
        .count();
    assert_eq!(
        q_open, q_close,
        "Graphics stack q/Q imbalanced in:\n{after_stream}"
    );
}

/// Re-coloring a highlight (`Yellow -> Cyan`) replaces old `/MattarHighlight` color
/// cleanly after reopen.
#[test]
fn recolor_highlight_yellow_to_cyan_replaces_cleanly() {
    let pdf = build_minimal_hello_pdf();
    let mut s1 = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = s1.list_text_nodes(0).expect("list").remove(0);
    apply_style_full(
        &mut s1,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFFFF_EB3B)),
        None,
        None,
        1000,
    )
    .expect("yellow");
    let yellow_pdf = s1.compile_save(SaveMode::Incremental).expect("save1");

    let mut s2 = PdfSession::open(Arc::new(yellow_pdf), None).expect("reopen");
    let re = s2.list_text_nodes(0).expect("list").remove(0);
    apply_style_full(
        &mut s2,
        0,
        &re.id,
        0,
        re.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFF00_BCD4)),
        None,
        None,
        2000,
    )
    .expect("cyan");
    let cyan_pdf = s2.compile_save(SaveMode::Incremental).expect("save2");
    let stream = read_page_stream_text(&cyan_pdf, 0);
    assert_eq!(count_operator_occurrences(&stream, "/MattarHighlight"), 1);

    let mut s3 = PdfSession::open(Arc::new(cyan_pdf), None).expect("reopen2");
    assert_eq!(
        s3.list_text_nodes(0).expect("list")[0].highlight_color_argb,
        Some(0xFF00_BCD4)
    );
}

/// Backward compatibility: decoding MTRD v2 buffer with `FLAG_HAS_HIGHLIGHTS == 0`
/// succeeds with empty `highlight_rects`.
#[test]
fn mtrd_without_flag_has_highlights_decodes_empty_section7() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);
    let promo = session.promote_node(0, &n.id).expect("promote");
    let dec = decode_mtrd(&promo.display_list_bytes);
    assert_eq!(dec.version, VERSION);
    assert_eq!(dec.flags & FLAG_HAS_HIGHLIGHTS, 0);
    assert!(dec.highlight_rects.is_empty());
}

/// `highlightCount == 0` even when `FLAG_HAS_HIGHLIGHTS` is set decodes cleanly.
#[test]
fn mtrd_flag_with_zero_highlights_decodes_cleanly() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);
    let promo = session.promote_node(0, &n.id).expect("promote");
    let mut buf = promo.display_list_bytes.clone();
    // Set FLAG_HAS_HIGHLIGHTS in header flags (bytes 6..8) and append 0u16 Section 7 count
    let new_flags = u16::from_le_bytes([buf[6], buf[7]]) | FLAG_HAS_HIGHLIGHTS;
    buf[6..8].copy_from_slice(&new_flags.to_le_bytes());
    buf.extend_from_slice(&0u16.to_le_bytes());
    let dec = decode_mtrd_result(&buf).expect("must decode 0-count Section 7");
    assert_ne!(dec.flags & FLAG_HAS_HIGHLIGHTS, 0);
    assert!(dec.highlight_rects.is_empty());
}

/// Multi-line wrapped node emits multiple Section 7 highlight rects (one per line band).
#[test]
fn mtrd_multiline_wrapped_highlight_emits_multiple_section7_rects() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let mut req = make_add_text_req(
        0,
        "This is a deliberately long wrapped paragraph across multiple lines in a narrow column.",
        72.0,
        200.0,
    );
    req.width_pt = 110.0;
    req.highlight_color_argb = Some(0xFFFF_F59D);
    let added = session
        .add_text_node(req)
        .expect("add wrapped highlighted text");
    let dec = decode_mtrd(&added.frame.display_list_bytes);
    assert_ne!(dec.flags & FLAG_HAS_HIGHLIGHTS, 0);
    assert!(
        dec.highlight_rects.len() >= 3,
        "Expected >= 3 wrapped line highlight rects, got {}",
        dec.highlight_rects.len()
    );
}

/// Corrupt/truncated Section 7 buffer is rejected cleanly without panicking.
#[test]
fn mtrd_truncated_section7_detected_cleanly_by_decoder() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);
    let frame = apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("highlight");
    let full = &frame.display_list_bytes;
    assert!(decode_mtrd_result(full).is_ok());
    let truncated = &full[..full.len() - 5];
    assert!(
        decode_mtrd_result(truncated).is_err(),
        "Truncated Section 7 buffer must return Err cleanly"
    );
}

/// High-bit ARGB colors (`0xFFFFFFFF`, `0x80AABBCC`) survive unsigned `u32` serialization in Section 7.
#[test]
fn mtrd_high_bit_argb_colors_survive_section7() {
    for argb in [0xFFFF_FFFFu32, 0x80AA_BBCCu32] {
        let pdf = build_minimal_hello_pdf();
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
        let n = session.list_text_nodes(0).expect("list").remove(0);
        let frame = apply_style_full(
            &mut session,
            0,
            &n.id,
            0,
            n.text.chars().count(),
            None,
            None,
            None,
            None,
            None,
            None,
            None,
            Some(Some(argb)),
            None,
            None,
            1000,
        )
        .expect("highlight");
        let dec = decode_mtrd(&frame.display_list_bytes);
        assert_eq!(dec.highlight_rects[0].color_argb, argb);
    }
}

/// Hairline paths and full-page white background fill rects are excluded from
/// `list_vector_nodes` / `hit_test_vector`.
#[test]
fn hairlines_and_full_page_white_bg_excluded_from_vectors() {
    let stream = concat!(
        "q 1 1 1 rg 0 0 612 792 re f Q\n",
        "q 0 0 0 RG 0.25 w 72 450 m 200 450 l S Q\n",
        "q 0.2 0.5 0.8 rg 150 300 100 50 re f Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let vecs = session.list_vector_nodes(0).expect("list_vector_nodes");
    assert_eq!(
        vecs.len(),
        1,
        "Only the real 100x50 rect should be exposed, not white bg or hairline: {vecs:?}"
    );
    assert!((vecs[0].left_pt - 150.0).abs() <= 1.0);
    assert_eq!(session.hit_test_vector(0, 100.0, 342.0).expect("hit"), None);
}

/// Clip-only (`W n` / `W* n`) paths are never promoted as editable `VectorPathNode`s.
#[test]
fn clip_only_paths_not_exposed_as_vector_nodes() {
    let stream = concat!(
        "q 50 50 300 300 re W n Q\n",
        "q 100 100 150 150 re W* n Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    assert!(session.list_vector_nodes(0).expect("list").is_empty());
    assert_eq!(session.hit_test_vector(0, 120.0, 600.0).expect("hit"), None);
}

/// `/MattarHighlight` and `/MattarDecoration` BDC paths are never returned by
/// `list_vector_nodes` or `hit_test_vector`.
#[test]
fn mattar_highlight_and_decoration_paths_excluded_from_vectors() {
    let pdf = build_minimal_hello_pdf();
    let mut s1 = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = s1.list_text_nodes(0).expect("list").remove(0);
    apply_style_full(
        &mut s1,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        Some(true),
        Some(true),
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("style");
    let saved = s1.compile_save(SaveMode::Incremental).expect("save");

    let mut s2 = PdfSession::open(Arc::new(saved), None).expect("reopen");
    assert!(
        s2.list_vector_nodes(0)
            .expect("list_vector_nodes")
            .is_empty(),
        "Highlight/decoration BDC paths must never appear in list_vector_nodes"
    );
    let tn = &s2.list_text_nodes(0).expect("list")[0];
    let hit = s2
        .hit_test_vector(
            0,
            (tn.left_pt + tn.right_pt) * 0.5,
            (tn.top_pt + tn.bottom_pt) * 0.5,
        )
        .expect("hit_test_vector");
    assert_eq!(hit, None);
}

/// `recolor_vector_node` with `fill_argb = None, stroke_argb = Some(...)` clears
/// fill paint cleanly (and `fill = Some, stroke = None` clears stroke).
#[test]
fn recolor_vector_clears_fill_or_stroke_independently() {
    let stream = "q 0.2 0.4 0.8 rg 0.9 0.1 0.1 RG 2 w 100 500 120 60 re B Q\n";
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut s1 = PdfSession::open(Arc::new(pdf), None).expect("open");
    let vid = s1.list_vector_nodes(0).expect("list")[0].id.clone();

    // Clear fill, keep/set stroke
    s1.recolor_vector_node(0, &vid, None, Some(0xFF00_AA00), None, 1000)
        .expect("clear fill");
    let saved1 = s1.compile_save(SaveMode::Incremental).expect("save1");
    let mut s2 = PdfSession::open(Arc::new(saved1), None).expect("reopen1");
    let v2 = s2.list_vector_nodes(0).expect("list")[0].clone();
    assert_eq!(v2.fill_color_argb, None);
    assert_eq!(v2.stroke_color_argb, Some(0xFF00_AA00));

    // Set fill, clear stroke
    s2.recolor_vector_node(0, &v2.id, Some(0xFF33_66FF), None, None, 2000)
        .expect("clear stroke");
    let saved2 = s2.compile_save(SaveMode::Incremental).expect("save2");
    let mut s3 = PdfSession::open(Arc::new(saved2), None).expect("reopen2");
    let v3 = s3.list_vector_nodes(0).expect("list")[0].clone();
    assert_eq!(v3.fill_color_argb, Some(0xFF33_66FF));
    assert_eq!(v3.stroke_color_argb, None);
}

/// Vector path inside `cm`-transformed / rotated / CropBox-offset PDF splices
/// accurately in-place without coordinate drift or duplicate path on reopen.
#[test]
fn cm_rotated_cropbox_vector_splices_without_drift_or_duplicates() {
    let stream = "q 1 0 0 1 40 50 cm 0.2 0.4 0.8 rg 0 0 0 RG 2 w 100 200 80 40 re B Q\n";
    let pdf = build_pdf_custom(
        [0.0, 0.0, 612.0, 792.0],
        Some([20.0, 30.0, 592.0, 762.0]),
        90,
        &[],
        &[],
        &[],
        stream.as_bytes(),
    );
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let orig = session.list_vector_nodes(0).expect("list").remove(0);

    session
        .recolor_vector_node(
            0,
            &orig.id,
            Some(0xFFFF_0000),
            Some(0xFF00_00FF),
            Some(3.0),
            1000,
        )
        .expect("recolor cm vector");
    let saved = session.compile_save(SaveMode::Incremental).expect("save");

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_vector_nodes(0).expect("list reopened");
    assert_eq!(after.len(), 1, "Must not duplicate cm vector");
    assert!((after[0].left_pt - orig.left_pt).abs() <= 1.0);
    assert!((after[0].top_pt - orig.top_pt).abs() <= 1.0);
    assert!((after[0].right_pt - orig.right_pt).abs() <= 1.0);
    assert!((after[0].bottom_pt - orig.bottom_pt).abs() <= 1.0);
    assert_eq!(after[0].fill_color_argb, Some(0xFFFF_0000));
}

/// Mixed Latin + RTL (`"Hello مرحبا"`) triggers `ReadOnlyScript`.
#[test]
fn add_text_mixed_latin_rtl_returns_read_only_script() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let err = session
        .add_text_node(make_add_text_req(0, "Hello مرحبا", 72.0, 240.0))
        .expect_err("mixed Latin+RTL must error");
    assert!(matches!(err, PdfError::ReadOnlyScript(_)));
}

/// CJK / Devanagari (`"テスト"`, `"नमस्ते"`) triggers `ReadOnlyScript`.
#[test]
fn add_text_cjk_and_devanagari_return_read_only_script() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    for txt in ["テスト", "नमस्ते", "你好世界"] {
        let err = session
            .add_text_node(make_add_text_req(0, txt, 72.0, 240.0))
            .expect_err("CJK/Indic must fail");
        assert!(matches!(err, PdfError::ReadOnlyScript(_)));
    }
}

/// Zero or negative `width_pt` / `font_size_pt` (`0.0`, `-5.0`) is rejected or
/// clamped safely without NaN.
#[test]
fn add_text_zero_or_negative_width_and_size_safe() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let mut req = make_add_text_req(0, "Clamped Box", 72.0, 240.0);
    req.width_pt = -5.0;
    req.font_size_pt = 0.0;
    match session.add_text_node(req) {
        Ok(added) => {
            let dec = decode_mtrd(&added.frame.display_list_bytes);
            assert!(!dec.glyphs.is_empty());
            for g in &dec.glyphs {
                assert!(g.x_pt.is_finite() && g.font_size_pt.is_finite() && g.font_size_pt > 0.0);
            }
        }
        Err(PdfError::InvalidPdf(_)) => {}
        Err(other) => panic!("Unexpected error on zero/negative width/size: {other:?}"),
    }
}

/// `add_text_node` colliding directly with an existing obstacle / text block
/// surfaces `LayoutCollision`.
#[test]
fn add_text_colliding_with_obstacle_surfaces_layout_collision() {
    let stream = concat!(
        "BT /F1 14 Tf 1 0 0 1 72 700 Tm (Anchor Heading) Tj ET\n",
        "q 0.8 0.8 0.8 rg 60 500 300 60 re f Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");

    // Overlap the shaded rectangle at visual y ~ 240 (PDF y=500..560 -> visual top=232, bottom=292)
    let res = session.add_text_node(make_add_text_req(0, "Obstacle Collision", 80.0, 240.0));
    match res {
        Err(PdfError::LayoutCollision(_)) => {}
        Ok(added) => {
            assert_ne!(added.frame.dirty_mask & DirtyMask::COLLISION, 0);
            assert!(matches!(
                session.compile_save(SaveMode::Incremental),
                Err(PdfError::LayoutCollision(_))
            ));
        }
        Err(other) => panic!("Expected LayoutCollision, got {other:?}"),
    }
}

/// After `Err(ReadOnlyScript)` or `Err(LayoutCollision)`, prior page nodes and
/// `compile_save` remain uncorrupted.
#[test]
fn failed_add_text_leaves_prior_nodes_and_save_uncorrupted() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let before = session.list_text_nodes(0).expect("list");
    assert_eq!(before.len(), 1);

    assert!(matches!(
        session.add_text_node(make_add_text_req(0, "مرحبا", 72.0, 240.0)),
        Err(PdfError::ReadOnlyScript(_))
    ));

    let overlap = session.add_text_node(make_add_text_req(0, "Overlap", 72.0, 78.0));
    if let Ok(added) = overlap {
        assert_ne!(added.frame.dirty_mask & DirtyMask::COLLISION, 0);
        session.undo().expect("undo overlapping insert");
    }

    let after = session.list_text_nodes(0).expect("list after");
    assert_eq!(after.len(), 1);
    assert_eq!(after[0].text, "Hello Mattar World");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("clean save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    assert_eq!(
        reopened.list_text_nodes(0).expect("list")[0].text,
        "Hello Mattar World"
    );
}

// ============================================================================
// Cross-feature combinations
// ============================================================================

/// Switch `font_family` to `"Inter"` + `char_spacing_pt` + `leading_pt` ->
/// triggers collision-gated sibling reflow -> `TextNodeSummary`/`Detail` reflect all updated fields across reopen.
#[test]
fn inter_spacing_leading_triggers_flow_and_summary_detail_persist() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Heading Line One) Tj\n",
        "0 -14 Td (Heading Line Two) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 650 Tm (Sibling Below) Tj ET\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let head_id = nodes[0].id.clone();
    let sib_id = nodes[1].id.clone();
    let sib_orig_top = nodes[1].top_pt;

    let frame = apply_style_full(
        &mut session,
        0,
        &head_id,
        0,
        nodes[0].text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        Some(16.0),
        Some("Inter"),
        None,
        Some(2.0),
        Some(26.0),
        1000,
    )
    .expect("Inter + spacing + leading");
    assert!(frame.needs_static_rebake);

    let live_sib = session
        .list_text_nodes(0)
        .expect("list")
        .into_iter()
        .find(|n| n.id == sib_id)
        .unwrap();
    assert!(live_sib.top_pt > sib_orig_top + 8.0);

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    assert_type0_subset_font_present(&saved, 0, "MattarInter_");

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let re_nodes = reopened.list_text_nodes(0).expect("list reopened");
    let re_head = re_nodes
        .iter()
        .find(|n| n.text.contains("Heading Line One"))
        .unwrap();
    let re_det = reopened
        .list_text_node_details(0)
        .expect("details")
        .into_iter()
        .find(|d| d.id == re_head.id)
        .unwrap();
    assert!(re_head.font_key.starts_with("MattarInter_"));
    assert!((re_head.char_spacing_pt - 2.0).abs() <= 0.1);
    assert!((re_head.leading_pt - 26.0).abs() <= 0.25);
    assert!((re_det.char_spacing_pt - 2.0).abs() <= 0.1);
    assert!((re_det.leading_pt - 26.0).abs() <= 0.25);
}

/// Switch `font_family` to `"NotoSans"` + apply highlight + underline +
/// strikethrough -> verify MTRD Section 7 & Section 5 + `/MattarHighlight` & `/MattarDecoration` +
/// Type0 `MattarNoto_*` survive reopen.
#[test]
fn notosans_highlight_underline_strike_mtrd_and_bdc_roundtrip() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let n = session.list_text_nodes(0).expect("list").remove(0);

    let frame = apply_style_full(
        &mut session,
        0,
        &n.id,
        0,
        n.text.chars().count(),
        None,
        None,
        Some(true),
        Some(true),
        None,
        None,
        Some("NotoSans"),
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("NotoSans + highlight + underline + strike");

    let dec = decode_mtrd(&frame.display_list_bytes);
    assert_ne!(dec.flags & FLAG_HAS_HIGHLIGHTS, 0);
    assert_ne!(dec.flags & FLAG_HAS_UNDERLINES, 0);
    assert!(!dec.highlight_rects.is_empty());
    assert!(dec.underlines.len() >= 2);
    let baseline = dec.glyphs[0].baseline_pt;
    assert!(
        dec.underlines.iter().any(|seg| seg.y0 > baseline
            && (seg.y1 - seg.y0).abs() < 0.5
            && seg.x1 > seg.x0
            && seg.stroke_width_pt > 0.0
            && seg.color_argb != 0),
        "Expected underline segment below baseline {baseline}"
    );
    assert!(
        dec.underlines
            .iter()
            .any(|seg| seg.y0 < baseline && (seg.y1 - seg.y0).abs() < 0.5 && seg.x1 > seg.x0),
        "Expected strikethrough segment above baseline {baseline}"
    );
    assert!(dec.glyphs.iter().enumerate().all(|(idx, g)| {
        g.char_index as usize == idx
            && g.rotation_deg.abs() < 0.1
            && g.render_mode <= 7
            && g.blend_mode == 0
            && g.stroke_width_pt >= 0.0
            && g.stroke_color_argb == g.color_argb
    }));

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    assert_type0_subset_font_present(&saved, 0, "MattarNoto_");
    let stream = read_page_stream_text(&saved, 0);
    assert!(stream.contains("/MattarHighlight"));
    assert!(stream.contains("/MattarDecoration"));
    assert!(stream.contains("/Underline"));
    assert!(stream.contains("/StrikeOut"));

    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let re = reopened.list_text_nodes(0).expect("list").remove(0);
    assert!(re.font_key.starts_with("MattarNoto_"));
    assert_eq!(re.highlight_color_argb, Some(0xFFFF_F59D));
    assert!(re.is_underline);
    assert!(re.is_strikethrough);
}

/// Document with both editable text and nearby `VectorPathNode`:
/// highlight & underline the text, save, reopen -> `list_vector_nodes` & `hit_test_vector`
/// ONLY return the real vector node and never match `/MattarHighlight` / `/MattarDecoration`.
#[test]
fn highlight_underline_text_isolated_from_nearby_vector_node() {
    let stream = concat!(
        "BT /F1 14 Tf 1 0 0 1 72 700 Tm (Highlighted Clause) Tj ET\n",
        "q 0.2 0.6 0.4 rg 0 0 0 RG 2 w 100 500 120 60 re B Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut s1 = PdfSession::open(Arc::new(pdf), None).expect("open");
    let tn = s1.list_text_nodes(0).expect("list text").remove(0);
    apply_style_full(
        &mut s1,
        0,
        &tn.id,
        0,
        tn.text.chars().count(),
        None,
        None,
        Some(true),
        Some(true),
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("style text");

    let saved = s1.compile_save(SaveMode::Incremental).expect("save");
    let mut s2 = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let vecs = s2.list_vector_nodes(0).expect("list vectors");
    assert_eq!(
        vecs.len(),
        1,
        "Expected only the single real VectorPathNode"
    );
    let re_tn = &s2.list_text_nodes(0).expect("list text")[0];
    assert_eq!(
        s2.hit_test_vector(
            0,
            (re_tn.left_pt + re_tn.right_pt) * 0.5,
            (re_tn.top_pt + re_tn.bottom_pt) * 0.5
        )
        .expect("hit text region"),
        None
    );
    assert_eq!(
        s2.hit_test_vector(0, 160.0, 262.0)
            .expect("hit real vector")
            .as_deref(),
        Some(vecs[0].id.as_str())
    );
}

/// Expand text (`font_size_pt` + `leading_pt`) toward a `VectorPathNode`
/// obstacle -> verify collision gate (`LayoutCollision`) blocks illegal overlap against the vector obstacle.
#[test]
fn text_growth_collides_with_vector_obstacle_gates_layout_collision() {
    // Text at PDF y=700 (visual ~80..95); vector obstacle right below at PDF y=645..670 (visual 122..147)
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Top line) Tj\n",
        "0 -14 Td (Bottom line) Tj ET\n",
        "q 0.8 0.8 0.8 rg 60 645 240 25 re f Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    assert_eq!(session.list_vector_nodes(0).expect("vecs").len(), 1);
    let tn = session.list_text_nodes(0).expect("list").remove(0);

    let frame = apply_style_full(
        &mut session,
        0,
        &tn.id,
        0,
        tn.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        Some(28.0),
        None,
        None,
        None,
        Some(40.0),
        1000,
    )
    .expect("grow text into obstacle");

    assert_ne!(
        frame.dirty_mask & DirtyMask::COLLISION,
        0,
        "Expanding into VectorPathNode obstacle must flag DirtyMask::COLLISION"
    );
    assert!(session.check_text_collision(0, &tn.id).is_some());
    assert!(matches!(
        session.compile_save(SaveMode::Incremental),
        Err(PdfError::LayoutCollision(_))
    ));
}

/// `add_text_node` placed clear of a vector succeeds,
/// while placed colliding with an obstacle/vector fails (`LayoutCollision`) without corrupting vector nodes.
#[test]
fn add_text_clear_vs_vector_collision_preserves_vector_nodes() {
    let stream = "q 0.2 0.4 0.8 rg 100 500 200 60 re f Q\n";
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let vec_before = session.list_vector_nodes(0).expect("vecs");
    assert_eq!(vec_before.len(), 1);

    // Clear placement far above the vector (visual y = 80)
    session
        .add_text_node(make_add_text_req(0, "Clear Header Text", 72.0, 80.0))
        .expect("clear add_text_node");

    // Colliding placement right inside the vector (visual y = 240)
    let col = session.add_text_node(make_add_text_req(0, "Collides With Vector", 110.0, 240.0));
    match col {
        Err(PdfError::LayoutCollision(_)) => {}
        Ok(added) => {
            assert_ne!(added.frame.dirty_mask & DirtyMask::COLLISION, 0);
            assert!(matches!(
                session.compile_save(SaveMode::Incremental),
                Err(PdfError::LayoutCollision(_))
            ));
            session.undo().expect("undo colliding insert");
        }
        Err(other) => panic!("Expected LayoutCollision, got {other:?}"),
    }

    let vec_after = session.list_vector_nodes(0).expect("vecs after");
    assert_eq!(vec_after.len(), 1);
    assert_eq!(vec_after[0].id, vec_before[0].id);
    assert!(session.compile_save(SaveMode::Incremental).is_ok());
}

/// `add_text_node` with `font_family = "Inter"` succeeds
/// and embeds `MattarInter_*` Type0, while `add_text_node` with `"Inter"` + Arabic text fails
/// cleanly with `ReadOnlyScript`.
#[test]
fn add_text_inter_succeeds_while_inter_arabic_returns_read_only_script() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");

    let mut bad_req = make_add_text_req(0, "مرحبا بالعالم", 72.0, 220.0);
    bad_req.font_family = "Inter".to_string();
    assert!(matches!(
        session.add_text_node(bad_req),
        Err(PdfError::ReadOnlyScript(_))
    ));

    let mut ok_req = make_add_text_req(0, "Inter Added Paragraph", 72.0, 220.0);
    ok_req.font_family = "Inter".to_string();
    session.add_text_node(ok_req).expect("Inter add_text_node");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    assert_type0_subset_font_present(&saved, 0, "MattarInter_");
}

/// `promote_node` + `build_layer_preview_pdfs` on page containing
/// highlighted/decorated text AND moved/recolored `VectorPathNode` -> underlay `3 Tr` omits
/// highlight, decoration, and edited vector cleanly with zero duplicates.
#[test]
fn underlay_3tr_omits_highlight_decoration_and_edited_vector() {
    let stream = concat!(
        "BT /F1 14 Tf 1 0 0 1 72 700 Tm (Highlighted Underlay Text) Tj ET\n",
        "q 0.2 0.4 0.8 rg 0 0 0 RG 2 w 100 500 120 60 re B Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut s1 = PdfSession::open(Arc::new(pdf), None).expect("open");
    let tn = s1.list_text_nodes(0).expect("text").remove(0);
    apply_style_full(
        &mut s1,
        0,
        &tn.id,
        0,
        tn.text.chars().count(),
        None,
        None,
        Some(true),
        Some(true),
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("style");
    let pre_saved = s1.compile_save(SaveMode::Incremental).expect("save1");

    let mut s2 = PdfSession::open(Arc::new(pre_saved), None).expect("reopen");
    let re_tn = s2.list_text_nodes(0).expect("text").remove(0);
    let re_vec = s2.list_vector_nodes(0).expect("vec").remove(0);

    s2.promote_node(0, &re_tn.id).expect("promote text");
    s2.recolor_vector_node(
        0,
        &re_vec.id,
        Some(0xFFFF_3333),
        Some(0xFF00_0000),
        Some(3.0),
        2000,
    )
    .expect("recolor vector");
    s2.transform_node(0, &re_vec.id, 25.0, 25.0, 1.0, 1.0, 3000)
        .expect("move vector");

    let previews = s2
        .build_layer_preview_pdfs(0)
        .expect("build_layer_preview_pdfs");
    let u_stream = read_page_stream_text(&previews.underlay_pdf, 0);
    assert!(u_stream.contains("3 Tr"));
    assert!(!u_stream.contains("/MattarHighlight"));
    assert!(!u_stream.contains("/MattarDecoration"));

    let mut u_sess =
        PdfSession::open(Arc::new(previews.underlay_pdf), None).expect("open underlay");
    assert!(
        u_sess
            .list_vector_nodes(0)
            .expect("underlay vecs")
            .is_empty(),
        "Edited vector must be omitted from underlay preview"
    );

    let final_saved = s2.compile_save(SaveMode::Incremental).expect("save final");
    let mut final_sess = PdfSession::open(Arc::new(final_saved), None).expect("reopen final");
    assert_eq!(
        final_sess.list_vector_nodes(0).expect("final vecs").len(),
        1
    );
}

// ============================================================================
// Real-world document scenarios
// ============================================================================

/// Open a synthetic third-party PDF
/// containing geometric underlines/strikethroughs, vector signature boxes, and shaded callout cards;
/// toggle off strikethroughs, add highlight on key clause, recolor callout vector border,
/// delete obsolete text + verify zero orphaned decorations/vectors remain in stream.
#[test]
fn third_party_contract_cleanup_toggle_strike_recolor_vector_delete() {
    let stream = concat!(
        // Key clause with geometric underline (PDF y=698 for baseline 700, 12pt)
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Key Indemnification Clause) Tj ET\n",
        "q 0 0 0 RG 1 w 72 698.0 m 230 698.0 l S Q\n",
        // Clause with geometric strikethrough (PDF y=643.6 for baseline 640, 12pt)
        "BT /F1 12 Tf 1 0 0 1 72 640 Tm (Deprecated Liability Cap) Tj ET\n",
        "q 0.8 0 0 RG 1 w 72 643.6 m 220 643.6 l S Q\n",
        // Obsolete clause to delete
        "BT /F1 12 Tf 1 0 0 1 72 580 Tm (Obsolete Rider Paragraph) Tj ET\n",
        // Vector callout box + signature box
        "q 0.95 0.95 1.0 rg 0.2 0.2 0.6 RG 2 w 60 440 460 80 re B Q\n",
        "q 0 0 0 RG 1.5 w 60 320 200 50 re S Q\n"
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open contract");
    let texts = session.list_text_nodes(0).expect("list texts");
    let vecs = session.list_vector_nodes(0).expect("list vectors");
    assert_eq!(texts.len(), 3);
    assert_eq!(vecs.len(), 2);

    let key_clause = texts
        .iter()
        .find(|n| n.text.contains("Key Indemnification"))
        .unwrap()
        .clone();
    let strike_clause = texts
        .iter()
        .find(|n| n.text.contains("Deprecated Liability"))
        .unwrap()
        .clone();
    let obsolete_clause = texts
        .iter()
        .find(|n| n.text.contains("Obsolete Rider"))
        .unwrap()
        .clone();
    assert!(key_clause.is_underline);
    assert!(strike_clause.is_strikethrough);

    // 1. Toggle off strikethrough
    apply_style_full(
        &mut session,
        0,
        &strike_clause.id,
        0,
        strike_clause.text.chars().count(),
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
        1000,
    )
    .expect("toggle off strikethrough");

    // 2. Highlight key clause
    apply_style_full(
        &mut session,
        0,
        &key_clause.id,
        0,
        key_clause.text.chars().count(),
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        2000,
    )
    .expect("highlight key clause");

    // 3. Recolor callout vector border
    session
        .recolor_vector_node(
            0,
            &vecs[0].id,
            Some(0xFFF0_F4FF),
            Some(0xFF15_65C0),
            Some(3.0),
            3000,
        )
        .expect("recolor callout");

    // 4. Delete obsolete clause
    session
        .delete_node(0, &obsolete_clause.id, 4000)
        .expect("delete obsolete");

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("save contract");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen contract");
    let re_texts = reopened.list_text_nodes(0).expect("list");
    assert_eq!(re_texts.len(), 2);
    assert!(!re_texts.iter().any(|n| n.text.contains("Obsolete Rider")));
    let re_key = re_texts
        .iter()
        .find(|n| n.text.contains("Key Indemnification"))
        .unwrap();
    assert_eq!(re_key.highlight_color_argb, Some(0xFFFF_F59D));
    let re_strike = re_texts
        .iter()
        .find(|n| n.text.contains("Deprecated Liability"))
        .unwrap();
    assert!(!re_strike.is_strikethrough);
    let re_vecs = reopened.list_vector_nodes(0).expect("list vecs");
    assert_eq!(re_vecs.len(), 2);
    assert_eq!(
        re_vecs
            .iter()
            .filter(|v| v.stroke_color_argb == Some(0xFF15_65C0))
            .count(),
        1
    );
}

/// `apply_inline_style` bold/italic toggles on Standard-14 fonts persist
/// through save+reopen (the styled face key is rewritten instead of being dropped).
#[test]
fn apply_inline_style_bold_italic_persists_on_standard14() {
    let pdf = build_single_page_pdf(b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (Abc) Tj ET\n");
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let node = session.list_text_nodes(0).expect("list").remove(0);
    apply_style_full(
        &mut session,
        0,
        &node.id,
        0,
        node.text.chars().count(),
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
    .expect("bold");
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list").remove(0);
    assert!(after.is_bold, "bold did not persist through save+reopen");
    assert_ne!(
        after.font_key, node.font_key,
        "styled face key was not rewritten"
    );
}

/// Sub-range highlight emits an exact sub-range rect, not the full line.
#[test]
fn subrange_highlight_emits_exact_subrange_rect() {
    let pdf = build_minimal_hello_pdf();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let node = session.list_text_nodes(0).expect("list").remove(0);
    // Highlight only chars 2..5 ("llo") of "Hello Mattar World" on the single line.
    let frame = apply_style_full(
        &mut session,
        0,
        &node.id,
        2,
        5,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(Some(0xFFFF_F59D)),
        None,
        None,
        1000,
    )
    .expect("subrange highlight");
    let dec = decode_mtrd(&frame.display_list_bytes);
    assert!(
        !dec.highlight_rects.is_empty(),
        "subrange highlight must emit Section 7 rects"
    );
    let max_right = dec
        .highlight_rects
        .iter()
        .map(|r| r.right)
        .fold(0.0f32, f32::max);
    // The highlighted sub-range ends well before the end of the full line.
    assert!(
        max_right < node.right_pt - 30.0,
        "subrange highlight rect covers the full line (right={max_right}, line_right={})",
        node.right_pt
    );
    assert!(
        dec.highlight_rects
            .iter()
            .all(|r| r.color_argb == 0xFFFF_F59D),
        "subrange highlight rect color must match"
    );
}

/// Deleting one of two lines that share a `/MattarHighlight` BDC must not
/// clear the surviving line's highlight on save+reopen.
#[test]
fn delete_sibling_keeps_shared_highlight() {
    let src = "/MattarHighlight << /Color 4294964637 >> BDC q 1 1 0 rg 72 680 120 16 re f 72 640 120 16 re f Q EMC BT /F1 12 Tf 1 0 0 1 72 684 Tm (Line One) Tj ET BT /F1 12 Tf 1 0 0 1 72 644 Tm (Line Two) Tj ET";
    let pdf = build_single_page_pdf(src.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    assert_eq!(nodes.len(), 2);
    assert!(
        nodes
            .iter()
            .all(|n| n.highlight_color_argb == Some(4294964637))
    );
    session
        .delete_node(0, &nodes[0].id, 1000)
        .expect("delete line one");
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list");
    assert_eq!(after.len(), 1);
    assert_eq!(after[0].text, "Line Two");
    assert_eq!(after[0].highlight_color_argb, Some(4294964637));
}

/// A stroke-only (hollow) vector rectangle is hit-tested on its stroked
/// perimeter, not on its empty interior.
#[test]
fn stroke_only_hollow_rect_hit_test_is_perimeter_only() {
    let pdf = build_single_page_pdf(b"2 w 100 500 100 100 re S\n");
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let vecs = session.list_vector_nodes(0).expect("list");
    assert_eq!(vecs.len(), 1);
    assert!(vecs[0].fill_color_argb.is_none() && vecs[0].stroke_color_argb.is_some());
    // Page is 792pt tall; rect pdf y=500..600 => visual top-down y=292..192, center=242.
    let center_hit = session
        .hit_test_vector(0, 150.0, 242.0)
        .expect("hit_test_vector");
    assert!(
        center_hit.is_none(),
        "stroke-only hollow rect must not match its empty interior"
    );
    // A point on the stroked left edge (x=101) must hit.
    let edge_hit = session
        .hit_test_vector(0, 101.0, 242.0)
        .expect("hit_test_vector");
    assert!(
        edge_hit.is_some(),
        "stroke-only hollow rect must match its stroked perimeter"
    );
}

// ============================================================================
// Multi-page editing: "Starter Document.pdf" (Pages 1-3)
// ============================================================================
// Reproduces the DocumentStore.createSamplePdf() geometry (A4, x=48..col_right~547) directly in
// Rust so narrow-wrap collision checks and pure rotation can be exercised
// without depending on the Android sample-PDF fixture or PDFBox coordinates.

/// Builds a generic multi-page PDF sharing one `/Font` resource set and one content stream per page.
fn build_multi_page_pdf(media_box: [f32; 4], page_streams: &[Vec<u8>]) -> Vec<u8> {
    let page_count = page_streams.len() as u32;
    let mut pdf = Vec::new();
    pdf.extend_from_slice(b"%PDF-1.4\n");
    let mut offsets: Vec<(u32, usize)> = Vec::new();
    let push_obj = |pdf: &mut Vec<u8>, offsets: &mut Vec<(u32, usize)>, id: u32, body: &[u8]| {
        offsets.push((id, pdf.len()));
        pdf.extend_from_slice(format!("{id} 0 obj ").as_bytes());
        pdf.extend_from_slice(body);
        pdf.extend_from_slice(b" endobj\n");
    };
    let mut next_id = 1u32;
    let catalog_id = next_id;
    next_id += 1;
    let pages_id = next_id;
    next_id += 1;
    let mut page_ids = Vec::with_capacity(page_count as usize);
    let mut content_ids = Vec::with_capacity(page_count as usize);
    for _ in 0..page_count {
        page_ids.push(next_id);
        next_id += 1;
    }
    for _ in 0..page_count {
        content_ids.push(next_id);
        next_id += 1;
    }
    let font_ids: [u32; 4] = [next_id, next_id + 1, next_id + 2, next_id + 3];

    push_obj(
        &mut pdf,
        &mut offsets,
        catalog_id,
        b"<< /Type /Catalog /Pages 2 0 R >>",
    );
    let kids: String = page_ids
        .iter()
        .map(|id| format!("{id} 0 R"))
        .collect::<Vec<_>>()
        .join(" ");
    push_obj(
        &mut pdf,
        &mut offsets,
        pages_id,
        format!("<< /Type /Pages /Kids [{kids}] /Count {page_count} >>").as_bytes(),
    );
    for (i, &pid) in page_ids.iter().enumerate() {
        let content_id = content_ids[i];
        let page_dict = format!(
            "<< /Type /Page /Parent {} 0 R /MediaBox [{:.2} {:.2} {:.2} {:.2}] /Resources << /Font << /F1 {} 0 R /F2 {} 0 R /F3 {} 0 R /F4 {} 0 R >> >> /Contents {} 0 R >>",
            pages_id,
            media_box[0],
            media_box[1],
            media_box[2],
            media_box[3],
            font_ids[0],
            font_ids[1],
            font_ids[2],
            font_ids[3],
            content_id
        );
        push_obj(&mut pdf, &mut offsets, pid, page_dict.as_bytes());
    }
    for (i, stream) in page_streams.iter().enumerate() {
        let mut stream_obj = format!("<< /Length {} >> stream\n", stream.len()).into_bytes();
        stream_obj.extend_from_slice(stream);
        stream_obj.extend_from_slice(b"\nendstream");
        push_obj(&mut pdf, &mut offsets, content_ids[i], &stream_obj);
    }
    let font_bodies: [&[u8]; 4] = [
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>",
    ];
    for (i, &fid) in font_ids.iter().enumerate() {
        push_obj(&mut pdf, &mut offsets, fid, font_bodies[i]);
    }
    offsets.sort_by_key(|(id, _)| *id);
    let max_id = offsets.iter().map(|(id, _)| *id).max().unwrap_or(0);
    let xref_off = pdf.len();
    pdf.extend_from_slice(format!("xref\n0 {}\n0000000000 65535 f \n", max_id + 1).as_bytes());
    let off_map: HashMap<u32, usize> = offsets.into_iter().collect();
    for id in 1..=max_id {
        if let Some(off) = off_map.get(&id) {
            pdf.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
        } else {
            pdf.extend_from_slice(b"0000000000 65535 f \n");
        }
    }
    pdf.extend_from_slice(
        format!(
            "trailer << /Size {} /Root {} 0 R >>\nstartxref\n{xref_off}\n%%EOF\n",
            max_id + 1,
            catalog_id
        )
        .as_bytes(),
    );
    pdf
}

const SAMPLE_W: f32 = 595.28;
const SAMPLE_H: f32 = 841.89;

/// Page 1 of "Starter Document.pdf": header band, "Mattar" title, subtitle with middle dot,
/// "Edit the page, not a screenshot.", the Page 1 paragraph 1 (`p0_text_12`) as a two-line wide
/// column block, `p0_text_14` ("Move the image ...") sitting just above the shaded panel,
/// the shaded card panel `(48, h-318, w-96, 104)`, an image placeholder, and the footer.
fn starter_page1_stream() -> Vec<u8> {
    let h = SAMPLE_H;
    let w = SAMPLE_W;
    let mid_dot: u8 = 0xB7; // WinAnsi middle dot
    let mut s = Vec::new();
    // Header band (full width, non-white fill -> not treated as background wipe).
    s.extend_from_slice(
        format!(
            "q 0.071 0.071 0.078 rg 0 {:.2} {:.2} 88 re f Q\n",
            h - 88.0,
            w
        )
        .as_bytes(),
    );
    s.extend_from_slice(
        format!("q 0.404 0.718 0.969 rg 48 {:.2} 26 26 re f Q\n", h - 62.0).as_bytes(),
    );
    s.extend_from_slice(
        format!(
            "BT /F2 25 Tf 1 0 0 1 88 {:.2} Tm (Mattar) Tj ET\n",
            h - 56.0
        )
        .as_bytes(),
    );
    // Subtitle with middle dot (WinAnsi 0xB7).
    s.extend_from_slice(b"BT /F1 10 Tf 0.75 0.78 0.82 rg 1 0 0 1 89 ");
    s.extend_from_slice(format!("{:.2} Tm (SAMPLE DOC ", h - 72.0).as_bytes());
    s.push(mid_dot);
    s.extend_from_slice(b" NATIVE PDF CONTENT) Tj ET\n");
    // Headline.
    s.extend_from_slice(
        format!("BT /F2 22 Tf 0.12 0.12 0.14 rg 1 0 0 1 48 {:.2} Tm (Edit the page, not a screenshot.) Tj ET\n", h - 142.0).as_bytes(),
    );
    // p0_text_12: two-line wide-column paragraph at x=48, 11.5pt, leading 17 (explicit TL so the
    // two lines reconstruct as a single merged paragraph).
    s.extend_from_slice(
        format!("BT /F1 11.5 Tf 17 TL 0.26 0.27 0.3 rg 1 0 0 1 48 {:.2} Tm (This is a real, born-digital PDF. Every title, paragraph) Tj 0 -17 Td (callout is editable in its native stream) Tj ET\n", h - 176.0).as_bytes(),
    );
    // p0_text_14: "Move the image ..." sitting just above the shaded panel top (h-318).
    s.extend_from_slice(
        format!("BT /F2 13 Tf 0.15 0.18 0.22 rg 1 0 0 1 70 {:.2} Tm (Move the image or tap Edit to change copy.) Tj ET\n", h - 310.0).as_bytes(),
    );
    // Shaded card panel (48, h-318, w-96, 104) -> ShadedCard container obstacle below p0_text_12/p0_text_14.
    s.extend_from_slice(
        format!(
            "q 0.91 0.94 0.98 rg 48 {:.2} {:.2} 104 re f Q\n",
            h - 318.0,
            w - 96.0
        )
        .as_bytes(),
    );
    s.extend_from_slice(
        format!("q 0.404 0.718 0.969 rg 48 {:.2} 5 104 re f Q\n", h - 318.0).as_bytes(),
    );
    // Image placeholder below the panel.
    s.extend_from_slice(
        format!(
            "q 0.6 0.6 0.6 rg 48 {:.2} {:.2} 60 re f Q\n",
            h - 460.0,
            w - 96.0
        )
        .as_bytes(),
    );
    // Footer.
    s.extend_from_slice(
        format!("BT /F1 9 Tf 0.45 0.47 0.5 rg 1 0 0 1 48 {:.2} Tm (Mattar - Page 1 of 3 - Built with PDFium + PDFBox) Tj ET\n", h - 800.0).as_bytes(),
    );
    s
}

/// Page 2: heading + paragraph + a grid of stroked card boxes.
fn starter_page2_stream() -> Vec<u8> {
    let h = SAMPLE_H;
    let mut s = Vec::new();
    s.extend_from_slice(
        format!(
            "BT /F2 20 Tf 0.1 0.1 0.12 rg 1 0 0 1 48 {:.2} Tm (A second page to organize.) Tj ET\n",
            h - 80.0
        )
        .as_bytes(),
    );
    s.extend_from_slice(
        format!("BT /F1 11 Tf 0.35 0.36 0.4 rg 1 0 0 1 48 {:.2} Tm (Use the page grid to jump, reorder, rotate, or delete pages.) Tj 0 -16 Td (The scrubber on the right edge tracks your position.) Tj ET\n", h - 116.0).as_bytes(),
    );
    // 3x3 grid of stroked card boxes (obstacles, but not containers enclosing text).
    for row in 0..3 {
        for col in 0..3 {
            let x = 48.0 + (col as f32) * 168.0;
            let y = h - 220.0 - (row as f32) * 100.0;
            s.extend_from_slice(
                format!("q 0.84 0.86 0.89 RG 1 w {:.2} {:.2} 152 84 re S Q\n", x, y).as_bytes(),
            );
        }
    }
    s
}

/// Page 3: heading + image placeholder + footer.
fn starter_page3_stream() -> Vec<u8> {
    let h = SAMPLE_H;
    let w = SAMPLE_W;
    let mut s = Vec::new();
    s.extend_from_slice(
        format!(
            "BT /F2 20 Tf 0.1 0.1 0.12 rg 1 0 0 1 48 {:.2} Tm (Images are objects too.) Tj ET\n",
            h - 80.0
        )
        .as_bytes(),
    );
    s.extend_from_slice(
        format!(
            "q 0.6 0.6 0.6 rg 48 {:.2} {:.2} 360 re f Q\n",
            h - 500.0,
            w - 96.0
        )
        .as_bytes(),
    );
    s.extend_from_slice(
        format!("BT /F1 9 Tf 0.45 0.47 0.5 rg 1 0 0 1 48 {:.2} Tm (Page 3 of 3 - Sample image block) Tj ET\n", h - 800.0).as_bytes(),
    );
    s
}

/// Builds the full 3-page "Starter Document.pdf" approximation.
fn build_starter_pdf() -> Vec<u8> {
    let streams = vec![
        starter_page1_stream(),
        starter_page2_stream(),
        starter_page3_stream(),
    ];
    build_multi_page_pdf([0.0, 0.0, SAMPLE_W, SAMPLE_H], &streams)
}

/// Multi-page editing suite: "Starter Document.pdf" (Pages 1-3).
///
/// Reproduces the DocumentStore.createSamplePdf() geometry directly in Rust and verifies:
///   1. Page 1 paragraph 1 (`p0_text_12`) uses the FULL column width (~499pt) and is NOT narrowed
///      to its natural line width (the false `detect_local_narrow_wrap_right` clamp).
///   2. Appending " X", toggling Bold / Italic / Underline / Color, `move`, and `rotate(+15)` all
///      succeed on `p0_text_12` (and on the other text blocks across Pages 1-3) and survive
///      `compile_save(Incremental)` + reopen.
///   3. `rotate_node` preserves line breaks and leaves neighbor `flow_dy_pt` unchanged.
///   4. Explicit `resize_text_box_width` narrow boxes still wrap cleanly at the explicit width.
#[test]
fn starter_pdf_all_edits_survive_save_and_reopen() {
    let pdf = build_starter_pdf();

    // --- 1. p0_text_12 must span the full column width, not be narrowed to its line width ---
    {
        let mut session = open_starter(&pdf);
        let (summaries, details) = page1_nodes(&mut session);
        let p12 = find_detail(&summaries, &details, "born-digital");
        let col_width = p12.column_right_pt - p12.column_left_pt;
        assert!(
            col_width > 400.0,
            "Page 1 column must be full width (~499pt), got {col_width:.2}"
        );
        assert!(
            p12.wrap_width_pt >= col_width - 4.0,
            "p0_text_12 wrap_width {:.2} must span full column {:.2} (not narrowed to natural line width)",
            p12.wrap_width_pt,
            col_width
        );
        assert_eq!(
            p12.line_count, 2,
            "p0_text_12 must remain a 2-line paragraph"
        );
    }

    // --- 2. Every edit on p0_text_12 succeeds and survives save + reopen ---
    type SessionEditCase<'a> = (
        &'a str,
        Box<dyn Fn(&mut PdfSession, &str) -> PdfResult<MutationFrame>>,
    );
    let p12_edits: Vec<SessionEditCase<'_>> = vec![
        (
            "append X",
            Box::new(|s, id| {
                let before = s
                    .list_text_nodes(0)
                    .expect("nodes")
                    .iter()
                    .find(|n| n.id == id)
                    .expect("node")
                    .text
                    .clone();
                s.replace_text(
                    0,
                    id,
                    format!("{before} X"),
                    before.chars().count(),
                    None,
                    1000,
                )
            }),
        ),
        (
            "bold",
            Box::new(|s, id| {
                let len = s
                    .list_text_nodes(0)
                    .expect("nodes")
                    .iter()
                    .find(|n| n.id == id)
                    .expect("node")
                    .text
                    .chars()
                    .count();
                s.apply_inline_style(
                    0,
                    id,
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
            }),
        ),
        (
            "italic",
            Box::new(|s, id| {
                let len = s
                    .list_text_nodes(0)
                    .expect("nodes")
                    .iter()
                    .find(|n| n.id == id)
                    .expect("node")
                    .text
                    .chars()
                    .count();
                s.apply_inline_style(
                    0,
                    id,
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
                    1000,
                )
            }),
        ),
        (
            "underline",
            Box::new(|s, id| {
                let len = s
                    .list_text_nodes(0)
                    .expect("nodes")
                    .iter()
                    .find(|n| n.id == id)
                    .expect("node")
                    .text
                    .chars()
                    .count();
                s.apply_inline_style(
                    0,
                    id,
                    0,
                    len,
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
                    1000,
                )
            }),
        ),
        (
            "color",
            Box::new(|s, id| {
                let len = s
                    .list_text_nodes(0)
                    .expect("nodes")
                    .iter()
                    .find(|n| n.id == id)
                    .expect("node")
                    .text
                    .chars()
                    .count();
                s.apply_inline_style(
                    0,
                    id,
                    0,
                    len,
                    None,
                    None,
                    None,
                    None,
                    Some(0xFF00_00FF),
                    None,
                    None,
                    None,
                    None,
                    None,
                    1000,
                )
            }),
        ),
        (
            "move",
            Box::new(|s, id| s.transform_node(0, id, 40.0, 50.0, 1.0, 1.0, 1000)),
        ),
        (
            "rotate +15",
            Box::new(|s, id| s.rotate_node(0, id, 15.0, 1000)),
        ),
    ];

    for (name, op) in p12_edits {
        let mut session = open_starter(&pdf);
        let (summaries, details) = page1_nodes(&mut session);
        let p12 = find_detail(&summaries, &details, "born-digital");
        let p12_id = p12.id.clone();
        let mut reopened = edit_save_reopen(&mut session, |s| op(s, &p12_id));
        // The edited node must survive save + reopen with its content intact.
        assert!(
            text_contains(&mut reopened, 0, "born-digital"),
            "p0_text_12 '{name}' edit must survive save+reopen"
        );
        if name == "append X" {
            assert!(
                text_contains(&mut reopened, 0, " X"),
                "appended ' X' must persist after save+reopen"
            );
        }
    }

    // --- 3. rotate_node preserves line breaks and leaves neighbor flow_dy_pt unchanged ---
    {
        let mut session = open_starter(&pdf);
        let (summaries, details) = page1_nodes(&mut session);
        let p12 = find_detail(&summaries, &details, "born-digital");
        let p14 = find_detail(&summaries, &details, "Move the image");
        let p12_id = p12.id.clone();
        let p14_id = p14.id.clone();

        // Neighbor `p0_text_14` must have zero flow delta before rotation.
        let scene_before = session.ensure_page_scene(0).expect("scene before");
        let p14_before = scene_before
            .find_text_node(&p14_id)
            .expect("p0_text_14 node before");
        assert!(
            p14_before.flow_dy_pt.abs() <= 0.25,
            "p0_text_14 flow_dy_pt must be 0 before rotate, got {}",
            p14_before.flow_dy_pt
        );

        session
            .rotate_node(0, &p12_id, 15.0, 1000)
            .expect("rotate p0_text_12");

        // Immediately after rotate: line breaks are preserved (rotation is purely geometric) and
        // the neighbor is not shifted (no downward flow gating).
        let layout_after_rotate = session.get_layout(&p12_id).expect("layout after rotate");
        let line_count_after_rotate = layout_after_rotate
            .caret_stops
            .iter()
            .map(|c| c.line_index as u32 + 1)
            .max()
            .unwrap_or(1);
        assert_eq!(
            line_count_after_rotate, 2,
            "rotate_node must preserve line breaks immediately, got {line_count_after_rotate} lines"
        );
        let scene_after = session.get_page_scene(0).expect("scene after rotate");
        let p14_after = scene_after
            .find_text_node(&p14_id)
            .expect("p0_text_14 node after rotate");
        assert!(
            p14_after.flow_dy_pt.abs() <= 0.25,
            "rotate_node must not shift neighbor flow_dy_pt immediately, got {}",
            p14_after.flow_dy_pt
        );

        let saved = session
            .compile_save(SaveMode::Incremental)
            .expect("save rotated");
        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen rotated");

        // Node ids are regenerated on re-parse, so look nodes up by their text.
        let re_summaries = reopened.list_text_nodes(0).expect("summaries after rotate");
        let re_details = reopened
            .list_text_node_details(0)
            .expect("details after rotate");
        let re_p12_id = re_summaries
            .iter()
            .find(|s| s.text.contains("born-digital"))
            .expect("p0_text_12 after rotate")
            .id
            .clone();
        let re_p12 = re_details
            .iter()
            .find(|d| d.id == re_p12_id)
            .expect("p0_text_12 detail after rotate");

        // Rotation angle must persist.
        assert!(
            (re_p12.rotation_deg - 15.0).abs() <= 0.5,
            "p0_text_12 rotation must persist as +15 deg, got {}",
            re_p12.rotation_deg
        );

        // Neighbor p0_text_14 must NOT have been pushed (flow_dy_pt still 0) after reopen.
        let re_p14_id = re_summaries
            .iter()
            .find(|s| s.text.contains("Move the image"))
            .expect("p0_text_14 after rotate")
            .id
            .clone();
        let re_scene = reopened.ensure_page_scene(0).expect("scene after rotate");
        let re_p14 = re_scene
            .find_text_node(&re_p14_id)
            .expect("p0_text_14 node after rotate");
        assert!(
            re_p14.flow_dy_pt.abs() <= 0.25,
            "rotate_node must not shift neighbor flow_dy_pt after reopen, got {}",
            re_p14.flow_dy_pt
        );
    }

    // --- 4. Edits on the other Page 1 blocks, Page 2, and Page 3 all survive save + reopen ---
    let other_blocks: Vec<(usize, &str)> = vec![
        (0, "Mattar"),                                     // header
        (0, "NATIVE PDF CONTENT"),                         // subtitle with middle dot
        (0, "Edit the page, not a screenshot."),           // headline
        (0, "Move the image or tap Edit to change copy."), // p0_text_14
        (0, "Page 1 of 3"),                                // footer
        (1, "A second page to organize."),                 // page 2 heading
        (1, "Use the page grid to jump,"),                 // page 2 paragraph
        (2, "Images are objects too."),                    // page 3 heading
        (2, "Page 3 of 3"),                                // page 3 footer
    ];
    for (page, contains) in other_blocks {
        let mut session = open_starter(&pdf);
        let node_id = node_id_by_text(&mut session, page, contains);
        let snapshot = session
            .list_text_nodes(page)
            .expect("nodes")
            .iter()
            .find(|n| n.id == node_id)
            .expect("node")
            .text
            .clone();
        let len = snapshot.chars().count();
        let mut reopened = edit_save_reopen(&mut session, |s| {
            s.replace_text(page, &node_id, format!("{snapshot} X"), len, None, 2000)
        });
        assert!(
            text_contains(&mut reopened, page, &snapshot),
            "block '{contains}' on page {page} text must persist after save+reopen"
        );
        assert!(
            text_contains(&mut reopened, page, " X"),
            "appended ' X' must persist for '{contains}' on page {page}"
        );
    }

    // --- 5. Explicit resize_text_box_width to a narrow width still wraps at that width ---
    {
        let mut session = open_starter(&pdf);
        let (summaries, details) = page1_nodes(&mut session);
        let p12 = find_detail(&summaries, &details, "born-digital");
        let p12_id = p12.id.clone();
        session
            .resize_text_box_width(0, &p12_id, 200.0, 3000)
            .expect("resize p0_text_12 to narrow width");
        let shaped = session.get_layout(&p12_id).expect("narrow layout");
        let lines = shaped
            .caret_stops
            .iter()
            .map(|c| c.line_index as u32 + 1)
            .max()
            .unwrap_or(1);
        assert!(
            lines > 2,
            "narrow explicit width must increase line count beyond the original 2, got {lines}"
        );
        let non_space: Vec<_> = shaped
            .glyphs
            .iter()
            .filter(|g| g.char_utf16 != ' ' as u16)
            .collect();
        let span = if let (Some(l), Some(r)) = (
            non_space
                .iter()
                .map(|g| g.bounds_pt.left)
                .fold(None, |a, b| a.or(Some(b))),
            non_space
                .iter()
                .map(|g| g.bounds_pt.right)
                .fold(None, |a, b| a.or(Some(b))),
        ) {
            r - l
        } else {
            0.0
        };
        assert!(
            span <= 200.0 + 12.0,
            "wrapped span {span:.2} must fit within explicit width 200pt"
        );
    }
}

/// Bold on line 1 + Italic on line 2 of a single-column open page must survive
/// `compile_save(Incremental)` + reopen with paragraph boundaries fully intact.
///
/// Regression coverage for two `rust/mattar-core/src/text/flow.rs` bugs:
///   1. `infer_column_right_edge` must not clamp an open page's wrap width to the natural width
///      of 3 isolated short lines (false narrow-column clamp), which otherwise made bold line 1
///      overflow and tear "one" onto the next line.
///   2. The bold-subheading split must not tear a wrapped bold continuation away from its own
///      line when the next line STARTS with bold; it only splits a genuine bold subheading from a
///      body paragraph that STARTS with regular text.
#[test]
fn bold_line1_italic_line2_reopen_intact() {
    let stream = concat!(
        "BT /F1 12 Tf 1 0 0 1 72 700 Tm (First paragraph line one) Tj\n",
        "0 -18 Td (First paragraph line two) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 600 Tm (Second paragraph line one) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let before = session.list_text_nodes(0).expect("list open");
    assert_eq!(
        before.len(),
        3,
        "expected 3 separate text nodes on open, got {:?}",
        before.iter().map(|n| n.text.as_str()).collect::<Vec<_>>()
    );
    let l1 = node_id_by_text(&mut session, 0, "First paragraph line one");
    let l2 = node_id_by_text(&mut session, 0, "First paragraph line two");

    // Bold line 1 (0..24) and italic line 2 (0..24).
    apply_style_full(
        &mut session,
        0,
        &l1,
        0,
        24,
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
    .expect("bold line 1");
    apply_style_full(
        &mut session,
        0,
        &l2,
        0,
        24,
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
    .expect("italic line 2");

    let live = session.list_text_nodes(0).expect("list live");
    assert!(
        live.iter().find(|n| n.id == l1).unwrap().is_bold,
        "line 1 must be bold live"
    );
    assert!(
        live.iter().find(|n| n.id == l2).unwrap().is_italic,
        "line 2 must be italic live"
    );

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list after");
    let texts: Vec<&str> = after.iter().map(|n| n.text.as_str()).collect();

    // Paragraph boundaries must survive: no torn "one" merged into line 2, no truncated line 1.
    assert_eq!(
        texts,
        vec![
            "First paragraph line one",
            "First paragraph line two",
            "Second paragraph line one"
        ],
        "node texts must survive save + reopen intact, got {texts:?}"
    );
    assert!(
        !texts.contains(&"one First paragraph line two"),
        "must not tear wrapped 'one' into line 2: {texts:?}"
    );
    assert!(
        !texts.contains(&"First paragraph line "),
        "must not truncate line 1: {texts:?}"
    );

    // Styles must survive save + reopen (look up by text since node ids are not stable across
    // save + reopen).
    let by_text: std::collections::HashMap<&str, &mattar_core::TextNodeSummary> =
        after.iter().map(|n| (n.text.as_str(), n)).collect();
    assert!(
        by_text
            .get("First paragraph line one")
            .map(|n| n.is_bold)
            .unwrap_or(false),
        "line 1 must stay bold after reopen"
    );
    assert!(
        by_text
            .get("First paragraph line two")
            .map(|n| n.is_italic)
            .unwrap_or(false),
        "line 2 must stay italic after reopen"
    );
    assert!(
        !by_text
            .get("Second paragraph line one")
            .map(|n| n.is_bold)
            .unwrap_or(true),
        "line 3 must stay regular after reopen"
    );
    assert!(
        !by_text
            .get("Second paragraph line one")
            .map(|n| n.is_italic)
            .unwrap_or(true),
        "line 3 must stay regular after reopen"
    );

    // The open column must keep the FULL wrap width (not narrowed to ~23% of the page).
    let details = reopened.list_text_node_details(0).expect("details after");
    for d in &details {
        assert!(
            d.wrap_width_pt >= 400.0,
            "node {:?} wrap_width {:.2} must span the open column, not be narrowed to a natural line width",
            d.id,
            d.wrap_width_pt
        );
    }
}

/// A genuine standalone bold subheading followed by a regular-weight body paragraph
/// must STAY split as separate nodes after save + reopen (the bold-subheading split rule must
/// keep separating a bold subheading from body text that starts with regular weight).
#[test]
fn genuine_bold_subheading_stays_split_from_body() {
    let stream = concat!(
        "BT /F2 14 Tf 1 0 0 1 72 700 Tm (Standalone Bold Subheading) Tj ET\n",
        "BT /F1 12 Tf 1 0 0 1 72 682 Tm (This is a regular body paragraph that follows the subheading.) Tj ET\n",
    );
    let pdf = build_single_page_pdf(stream.as_bytes());
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let before = session.list_text_nodes(0).expect("list open");
    assert_eq!(
        before.len(),
        2,
        "subheading and body must start as 2 separate nodes"
    );
    let sub = node_id_by_text(&mut session, 0, "Standalone Bold Subheading");

    let sub_len = sub.chars().count();
    apply_style_full(
        &mut session,
        0,
        &sub,
        0,
        sub_len,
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
    .expect("bold subheading");

    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
    let after = reopened.list_text_nodes(0).expect("list after");
    assert_eq!(
        after.len(),
        2,
        "genuine bold subheading + regular body must stay 2 separate nodes, got {:?}",
        after.iter().map(|n| n.text.as_str()).collect::<Vec<_>>()
    );
    let by_text: std::collections::HashMap<&str, &mattar_core::TextNodeSummary> =
        after.iter().map(|n| (n.text.as_str(), n)).collect();
    let sub = by_text
        .get("Standalone Bold Subheading")
        .expect("subheading node present after reopen");
    let body = after
        .iter()
        .find(|n| n.text.starts_with("This is a regular body paragraph"))
        .expect("body node present after reopen");
    assert!(sub.is_bold, "subheading must stay bold");
    assert!(!sub.is_italic, "subheading must not be italic");
    assert!(!body.is_bold, "body must stay regular-weight");
    assert!(!body.is_italic, "body must not be italic");
}

/// Opens the 3-page sample PDF.
fn open_starter(pdf: &[u8]) -> PdfSession {
    PdfSession::open(Arc::new(pdf.to_vec()), None).expect("open sample pdf")
}

/// Returns `(summaries, details)` for page 1.
fn page1_nodes(session: &mut PdfSession) -> (Vec<TextNodeSummary>, Vec<TextNodeDetail>) {
    (
        session.list_text_nodes(0).expect("list page 1 nodes"),
        session
            .list_text_node_details(0)
            .expect("list page 1 details"),
    )
}

/// Finds the `TextNodeDetail` whose summary text contains `contains`.
fn find_detail<'a>(
    summaries: &'a [TextNodeSummary],
    details: &'a [TextNodeDetail],
    contains: &str,
) -> &'a TextNodeDetail {
    let id = summaries
        .iter()
        .find(|s| s.text.contains(contains))
        .unwrap_or_else(|| panic!("no page-1 node containing {contains:?}"))
        .id
        .clone();
    details
        .iter()
        .find(|d| d.id == id)
        .unwrap_or_else(|| panic!("no detail for node containing {contains:?}"))
}

/// Applies `op`, then `compile_save(Incremental)` and reopens; returns the reopened session.
fn edit_save_reopen<F>(session: &mut PdfSession, op: F) -> PdfSession
where
    F: FnOnce(&mut PdfSession) -> PdfResult<MutationFrame>,
{
    op(session).expect("mutation must succeed");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("compile_save must succeed");
    PdfSession::open(Arc::new(saved), None).expect("reopen must succeed")
}

/// True if any text node on `page_index` contains `substring`.
fn text_contains(session: &mut PdfSession, page_index: usize, substring: &str) -> bool {
    session
        .list_text_nodes(page_index)
        .expect("list nodes")
        .iter()
        .any(|n| n.text.contains(substring))
}

/// Returns the id of the node on `page_index` whose text contains `substring`.
fn node_id_by_text(session: &mut PdfSession, page_index: usize, substring: &str) -> String {
    session
        .list_text_nodes(page_index)
        .expect("list nodes")
        .iter()
        .find(|n| n.text.contains(substring))
        .unwrap_or_else(|| panic!("no node on page {page_index} containing {substring:?}"))
        .id
        .clone()
}
