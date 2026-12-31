//! Shared in-memory PDF / TrueType fixtures for font-encoding integration tests.
//!
//! The helpers build the smallest possible classic-xref PDFs with one page and a single simple
//! embedded TrueType font, so tests can assert on the exact compiled content-stream operands
//! instead of raster output.

#![allow(dead_code)]

use std::collections::BTreeMap;
use std::io::Write;
use std::sync::Arc;

use flate2::{write::ZlibEncoder, Compression};
use mattar_core::pdf::cos::PdfDocumentReader;
use mattar_core::text::shaper::{ShapedGlyph, ShapedTextLayout};
use mattar_core::text::std14::bundled_outline_ttf;
use mattar_core::{PdfSession, SaveMode, TextNodeSummary};
use rustybuzz::ttf_parser::Face;

#[path = "pdf_builder.rs"]
mod pdf_builder;

pub use pdf_builder::{build_pdf, stream_obj};

/// Wraps `data` in a Flate-compressed PDF stream object body.
pub fn flate_stream_obj(dict_entries: &str, data: &[u8]) -> Vec<u8> {
    let mut enc = ZlibEncoder::new(Vec::new(), Compression::default());
    enc.write_all(data).unwrap();
    let compressed = enc.finish().unwrap();
    let mut out = format!(
        "<< {dict_entries} /Filter /FlateDecode /Length {} >>\nstream\n",
        compressed.len()
    )
    .into_bytes();
    out.extend_from_slice(&compressed);
    out.extend_from_slice(b"\nendstream");
    out
}

/// Subsets the bundled sans font to `chars`, returning the SFNT bytes and the new GID per char.
pub fn subset_bundled_sans(chars: &[char]) -> (Vec<u8>, BTreeMap<char, u16>) {
    let src_arc = bundled_outline_ttf(None, false, false, false, false);
    let src = src_arc;
    let face = Face::parse(src, 0).expect("parse bundled TTF");
    let mut remapper = subsetter::GlyphRemapper::new();
    let mut char_to_new_gid = BTreeMap::new();
    for &ch in chars {
        let orig_gid = face.glyph_index(ch).expect("glyph exists in bundled sans");
        let new_gid = remapper.remap(orig_gid.0);
        char_to_new_gid.insert(ch, new_gid);
    }
    let subset = subsetter::subset(src, 0, &remapper).expect("subsetter succeeds");
    (subset, char_to_new_gid)
}

pub fn num_glyphs(sfnt: &[u8]) -> u16 {
    Face::parse(sfnt, 0).expect("parse SFNT").number_of_glyphs()
}

fn sfnt_checksum(data: &[u8]) -> u32 {
    let mut sum = 0u32;
    let (chunks, rem) = data.as_chunks::<4>();
    for &c in chunks {
        sum = sum.wrapping_add(u32::from_be_bytes(c));
    }
    if !rem.is_empty() {
        let mut tail = [0u8; 4];
        tail[..rem.len()].copy_from_slice(rem);
        sum = sum.wrapping_add(u32::from_be_bytes(tail));
    }
    sum
}

/// Rewrites an SFNT table directory, allowing removal or replacement of specific tables.
pub fn rewrite_sfnt_tables(
    sfnt: &[u8],
    drop_tables: &[&[u8; 4]],
    replacements: &[([u8; 4], Vec<u8>)],
) -> Vec<u8> {
    let num_tables = u16::from_be_bytes([sfnt[4], sfnt[5]]) as usize;
    let mut tables: BTreeMap<[u8; 4], Vec<u8>> = BTreeMap::new();
    for i in 0..num_tables {
        let off = 12 + i * 16;
        let tag: [u8; 4] = sfnt[off..off + 4].try_into().unwrap();
        if drop_tables.contains(&&tag) {
            continue;
        }
        let t_off =
            u32::from_be_bytes([sfnt[off + 8], sfnt[off + 9], sfnt[off + 10], sfnt[off + 11]])
                as usize;
        let t_len = u32::from_be_bytes([
            sfnt[off + 12],
            sfnt[off + 13],
            sfnt[off + 14],
            sfnt[off + 15],
        ]) as usize;
        tables.insert(tag, sfnt[t_off..t_off + t_len].to_vec());
    }
    for (tag, data) in replacements {
        tables.insert(*tag, data.clone());
    }

    let sfnt_tag = &sfnt[0..4];
    let n = tables.len() as u16;
    let max_pow2 = (1u16 << (15 - n.leading_zeros())).max(1);
    let search_range = max_pow2 * 16;
    let entry_selector = max_pow2.trailing_zeros() as u16;
    let range_shift = n * 16 - search_range;

    let dir_len = 12 + tables.len() * 16;
    let mut out = Vec::new();
    out.extend_from_slice(sfnt_tag);
    out.extend_from_slice(&n.to_be_bytes());
    out.extend_from_slice(&search_range.to_be_bytes());
    out.extend_from_slice(&entry_selector.to_be_bytes());
    out.extend_from_slice(&range_shift.to_be_bytes());

    let mut cur_off = dir_len;
    for (tag, data) in &tables {
        out.extend_from_slice(tag);
        out.extend_from_slice(&sfnt_checksum(data).to_be_bytes());
        out.extend_from_slice(&(cur_off as u32).to_be_bytes());
        out.extend_from_slice(&(data.len() as u32).to_be_bytes());
        cur_off += (data.len() + 3) & !3;
    }
    for data in tables.values() {
        out.extend_from_slice(data);
        let pad = (4 - (data.len() & 3)) & 3;
        out.extend(std::iter::repeat_n(0, pad));
    }
    out
}

/// Builds a minimal `post` v2.0 table mapping GID -> custom/AGL glyph names.
///
/// Glyphs omitted from `gid_names` keep index 0, whose standard name is `.notdef`. That makes the
/// glyph effectively anonymous for text extraction while still retaining its outline.
pub fn build_post_v2_table(num_glyphs: u16, gid_names: &[(u16, &str)]) -> Vec<u8> {
    let mut table = vec![0u8; 32];
    table[0..4].copy_from_slice(&0x0002_0000u32.to_be_bytes()); // format 2.0
    table.extend_from_slice(&num_glyphs.to_be_bytes());

    let mut indices = vec![0u16; num_glyphs as usize];
    let mut pascal_strings = Vec::new();
    let mut extra_idx = 258u16;
    for &(gid, name) in gid_names {
        if (gid as usize) < indices.len() {
            indices[gid as usize] = extra_idx;
            extra_idx += 1;
            let bytes = name.as_bytes();
            pascal_strings.push(bytes.len() as u8);
            pascal_strings.extend_from_slice(bytes);
        }
    }
    for idx in indices {
        table.extend_from_slice(&idx.to_be_bytes());
    }
    table.extend_from_slice(&pascal_strings);
    table
}

/// Minimal Windows format 4 `cmap` subtable for `(code_point, glyph_id)` pairs.
pub fn build_cmap_format4(pairs: &[(u32, u16)]) -> Vec<u8> {
    let mut sorted = pairs.to_vec();
    sorted.sort_by_key(|(cp, _)| *cp);
    sorted.dedup_by_key(|(cp, _)| *cp);

    let mut end_codes = Vec::with_capacity(sorted.len() + 1);
    let mut start_codes = Vec::with_capacity(sorted.len() + 1);
    let mut deltas = Vec::with_capacity(sorted.len() + 1);
    let mut range_offsets = Vec::with_capacity(sorted.len() + 1);
    for &(cp, gid) in &sorted {
        assert!(cp <= 0xFFFF, "format 4 only supports BMP code points");
        let cp = cp as u16;
        start_codes.push(cp);
        end_codes.push(cp);
        deltas.push((gid as i32 - cp as i32) as u16);
        range_offsets.push(0u16);
    }
    // Sentinel segment; idDelta 1 wraps 0xFFFF back to GID 0.
    start_codes.push(0xFFFF);
    end_codes.push(0xFFFF);
    deltas.push(1);
    range_offsets.push(0);

    let seg_count = end_codes.len() as u16;
    let search_range = 2 * (1u16 << (15 - seg_count.leading_zeros())).max(1);
    let entry_selector = (search_range / 2).trailing_zeros() as u16;
    let range_shift = 2 * seg_count - search_range;
    let length = 16 + 8 * seg_count;

    let mut out = Vec::with_capacity(length as usize);
    out.extend_from_slice(&4u16.to_be_bytes());
    out.extend_from_slice(&length.to_be_bytes());
    out.extend_from_slice(&0u16.to_be_bytes()); // language
    out.extend_from_slice(&(2 * seg_count).to_be_bytes());
    out.extend_from_slice(&search_range.to_be_bytes());
    out.extend_from_slice(&entry_selector.to_be_bytes());
    out.extend_from_slice(&range_shift.to_be_bytes());
    for cp in end_codes {
        out.extend_from_slice(&cp.to_be_bytes());
    }
    out.extend_from_slice(&0u16.to_be_bytes()); // reservedPad
    for cp in start_codes {
        out.extend_from_slice(&cp.to_be_bytes());
    }
    for d in deltas {
        out.extend_from_slice(&d.to_be_bytes());
    }
    for off in range_offsets {
        out.extend_from_slice(&off.to_be_bytes());
    }
    out
}

/// Minimal `cmap` table with a Windows Unicode BMP subtable plus an optional Windows Symbol
/// `(3,0)` subtable. The Symbol table lets a raw byte resolve to a visible glyph even when the
/// PDF provides no Unicode mapping for it.
pub fn build_cmap_table(unicode_pairs: &[(u32, u16)], symbol_pairs: &[(u32, u16)]) -> Vec<u8> {
    let unicode = build_cmap_format4(unicode_pairs);
    let symbol = (!symbol_pairs.is_empty()).then(|| build_cmap_format4(symbol_pairs));

    let num_tables = 1 + usize::from(symbol.is_some());
    let mut out = Vec::new();
    out.extend_from_slice(&0u16.to_be_bytes()); // version
    out.extend_from_slice(&(num_tables as u16).to_be_bytes());

    let mut offset = 4 + 8 * num_tables;
    out.extend_from_slice(&3u16.to_be_bytes()); // Windows
    out.extend_from_slice(&1u16.to_be_bytes()); // Unicode BMP
    out.extend_from_slice(&(offset as u32).to_be_bytes());
    offset += unicode.len();

    if symbol.is_some() {
        out.extend_from_slice(&3u16.to_be_bytes()); // Windows
        out.extend_from_slice(&0u16.to_be_bytes()); // Symbol
        out.extend_from_slice(&(offset as u32).to_be_bytes());
    }

    out.extend_from_slice(&unicode);
    if let Some(symbol) = symbol {
        out.extend_from_slice(&symbol);
    }
    out
}

/// Builds a compact `/Widths` array for the inclusive character-code range.
pub fn widths_array(first: u32, last: u32, default_width: i32, overrides: &[(u32, i32)]) -> String {
    (first..=last)
        .map(|code| {
            overrides
                .iter()
                .find_map(|(c, w)| (*c == code).then_some(*w))
                .unwrap_or(default_width)
        })
        .map(|w| w.to_string())
        .collect::<Vec<_>>()
        .join(" ")
}

/// Subsets the bundled sans font and decorates it with a `post` name table and optional `cmap`.
///
/// * `post_names` maps characters (already present in `chars`) to glyph names. Omitted characters
///   stay anonymous (`.notdef` name) while keeping their outlines.
/// * `unicode_map` entries are `(code_point, glyph_owner_char)`; when `None` and `symbol_map` is
///   empty the subset's original `cmap` is kept.
/// * `symbol_map` entries are `(0xF000 | raw_byte, glyph_owner_char)`.
pub fn decorated_sans(
    chars: &[char],
    post_names: &[(char, &str)],
    unicode_map: Option<&[(u32, char)]>,
    symbol_map: &[(u32, char)],
) -> (Vec<u8>, BTreeMap<char, u16>) {
    let (base_ttf, gids) = subset_bundled_sans(chars);
    let post = build_post_v2_table(
        num_glyphs(&base_ttf),
        &post_names
            .iter()
            .map(|(ch, name)| (gids[ch], *name))
            .collect::<Vec<_>>(),
    );
    let mut replacements = vec![(*b"post", post)];
    let mut drop_tables: Vec<&[u8; 4]> = Vec::new();
    if unicode_map.is_some() || !symbol_map.is_empty() {
        let unicode_pairs = unicode_map
            .unwrap_or(&[])
            .iter()
            .map(|(cp, ch)| (*cp, gids[ch]))
            .collect::<Vec<_>>();
        let symbol_pairs = symbol_map
            .iter()
            .map(|(cp, ch)| (*cp, gids[ch]))
            .collect::<Vec<_>>();
        replacements.push((*b"cmap", build_cmap_table(&unicode_pairs, &symbol_pairs)));
        drop_tables.push(b"cmap");
    }
    (
        rewrite_sfnt_tables(&base_ttf, &drop_tables, &replacements),
        gids,
    )
}

/// Assembles a one-page PDF with one simple embedded TrueType font and the given content stream.
#[allow(clippy::too_many_arguments)]
pub fn simple_truetype_pdf(
    base_font: &str,
    flags: i32,
    encoding_entry: &str,
    to_unicode: Option<&str>,
    ttf: &[u8],
    first_char: u32,
    last_char: u32,
    widths: &str,
    content: &[u8],
) -> Vec<u8> {
    let font_dict = format!(
        "<< /Type /Font /Subtype /TrueType /BaseFont /{base_font} {encoding_entry} \
         /FirstChar {first_char} /LastChar {last_char} /Widths [{widths}] /FontDescriptor 6 0 R \
         {to_unicode_ref} >>",
        to_unicode_ref = if to_unicode.is_some() {
            "/ToUnicode 8 0 R"
        } else {
            ""
        },
    );

    let mut objects = vec![
        (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
        (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
        (
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] \
              /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>"
                .to_vec(),
        ),
        (4, stream_obj("", content)),
        (5, font_dict.into_bytes()),
        (
            6,
            format!(
                "<< /Type /FontDescriptor /FontName /{base_font} /Flags {flags} \
                 /FontBBox [-100 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 \
                 /ItalicAngle 0 /StemV 80 /FontFile2 7 0 R >>"
            )
            .into_bytes(),
        ),
        (7, flate_stream_obj(&format!("/Length1 {}", ttf.len()), ttf)),
    ];
    if let Some(cmap) = to_unicode {
        objects.push((8, stream_obj("", cmap.as_bytes())));
    }
    build_pdf(objects)
}

/// Decodes and returns the exact content stream for a page.
pub fn page_stream_bytes(pdf: &[u8], page_idx: usize) -> Vec<u8> {
    let reader = PdfDocumentReader::parse(pdf).expect("parse PDF");
    let slice = reader.pdf_slice(pdf);
    let page = reader.page(slice, page_idx).expect("page");
    reader
        .read_page_content_bytes(slice, page)
        .expect("decoded page content")
}

/// Extracts every literal `( ... )` and hex `< ... >` string operand from a decoded content stream.
///
/// The compiler keeps printable literals in place and emits hex strings for arbitrary bytes, so
/// assertions must inspect both forms to be independent of that optimisation.
pub fn string_operands(stream: &[u8]) -> Vec<Vec<u8>> {
    let mut out = Vec::new();
    let mut i = 0usize;
    while i < stream.len() {
        match stream[i] {
            b'%' => {
                while i < stream.len() && stream[i] != b'\n' && stream[i] != b'\r' {
                    i += 1;
                }
            }
            b'<' if stream.get(i + 1) == Some(&b'<') => i += 2,
            b'<' => i = read_hex_operand(stream, i, &mut out),
            b'(' => i = read_literal_operand(stream, i, &mut out),
            _ => i += 1,
        }
    }
    out
}

fn read_hex_operand(stream: &[u8], start: usize, out: &mut Vec<Vec<u8>>) -> usize {
    let mut i = start + 1;
    let mut digits = Vec::new();
    while i < stream.len() && stream[i] != b'>' {
        if stream[i].is_ascii_hexdigit() {
            digits.push(stream[i]);
        }
        i += 1;
    }
    let mut bytes = Vec::with_capacity(digits.len() / 2);
    for pair in digits.as_chunks::<2>().0 {
        let hi = (pair[0] as char).to_digit(16).unwrap() as u8;
        let lo = (pair[1] as char).to_digit(16).unwrap() as u8;
        bytes.push((hi << 4) | lo);
    }
    out.push(bytes);
    (i + 1).min(stream.len())
}

fn read_literal_operand(stream: &[u8], start: usize, out: &mut Vec<Vec<u8>>) -> usize {
    let mut i = start + 1;
    let mut depth = 1usize;
    let mut bytes = Vec::new();
    while i < stream.len() {
        match stream[i] {
            b'\\' => {
                i += 1;
                if i >= stream.len() {
                    break;
                }
                match stream[i] {
                    b'n' => bytes.push(b'\n'),
                    b'r' => bytes.push(b'\r'),
                    b't' => bytes.push(b'\t'),
                    b'b' => bytes.push(0x08),
                    b'f' => bytes.push(0x0C),
                    b'(' | b')' | b'\\' => bytes.push(stream[i]),
                    b'\n' => {}
                    b'\r' => {
                        if stream.get(i + 1) == Some(&b'\n') {
                            i += 1;
                        }
                    }
                    b'0'..=b'7' => {
                        let mut value = 0u16;
                        let mut digits = 0;
                        while digits < 3 && i < stream.len() && (b'0'..=b'7').contains(&stream[i]) {
                            value = value * 8 + (stream[i] - b'0') as u16;
                            i += 1;
                            digits += 1;
                        }
                        i -= 1;
                        bytes.push((value & 0xFF) as u8);
                    }
                    other => bytes.push(other),
                }
            }
            b'(' => {
                depth += 1;
                bytes.push(b'(');
            }
            b')' => {
                depth -= 1;
                if depth == 0 {
                    out.push(bytes);
                    return i + 1;
                }
                bytes.push(b')');
            }
            b => bytes.push(b),
        }
        i += 1;
    }
    out.push(bytes);
    i
}

pub fn operand_contains(stream: &[u8], needle: &[u8]) -> bool {
    operand_occurrences(stream, needle) > 0
}

pub fn operand_occurrences(stream: &[u8], needle: &[u8]) -> usize {
    if needle.is_empty() {
        return 0;
    }
    string_operands(stream)
        .iter()
        .map(|operand| {
            operand
                .windows(needle.len())
                .filter(|window| *window == needle)
                .count()
        })
        .sum()
}

/// A save which has been checked to match the preview byte-for-byte.
pub struct ComparedSave {
    pub preview_stream: Vec<u8>,
    pub saved_stream: Vec<u8>,
    pub saved_pdf: Vec<u8>,
}

/// Compiles the preview page and the incremental save, asserts their page streams are identical,
/// and returns both streams plus the saved PDF for re-opening.
pub fn preview_and_incremental(session: &mut PdfSession, page_index: usize) -> ComparedSave {
    let preview = session
        .compile_preview_page(page_index)
        .expect("compile preview page");
    let saved_pdf = session
        .compile_save(SaveMode::Incremental)
        .expect("compile incremental save");
    let preview_stream = page_stream_bytes(&preview.pdf_bytes, preview.page_index);
    let saved_stream = page_stream_bytes(&saved_pdf, page_index);
    assert_eq!(
        preview_stream, saved_stream,
        "preview and incremental save must emit identical page operators"
    );
    ComparedSave {
        preview_stream,
        saved_stream,
        saved_pdf,
    }
}

pub fn open_session(pdf: Vec<u8>) -> PdfSession {
    PdfSession::open(Arc::new(pdf), None).expect("open synthetic PDF")
}

pub fn single_text_node(session: &mut PdfSession, page: usize) -> TextNodeSummary {
    let mut nodes = session.list_text_nodes(page).expect("list text nodes");
    assert_eq!(nodes.len(), 1, "expected exactly one text node");
    nodes.remove(0)
}

/// Returns the only text node's id after asserting its extracted text.
pub fn assert_single_text(session: &mut PdfSession, page: usize, expected: &str) -> String {
    let node = single_text_node(session, page);
    assert_eq!(node.text, expected);
    node.id
}

pub fn promoted_layout(
    session: &mut PdfSession,
    page: usize,
    node_id: &str,
) -> Arc<ShapedTextLayout> {
    session
        .promote_node(page, node_id)
        .expect("promote text node");
    session.get_layout(node_id).expect("shaped layout")
}

pub fn glyph_for_char(layout: &ShapedTextLayout, char_index: usize) -> &ShapedGlyph {
    layout
        .glyphs
        .iter()
        .find(|glyph| glyph.char_index == char_index)
        .unwrap_or_else(|| panic!("no glyph at char index {char_index}"))
}

pub fn is_printable_bmp_placeholder(ch: char) -> bool {
    let cp = ch as u32;
    !ch.is_control() && (0x20..=0xFFFD).contains(&cp)
}

/// Re-opens a saved PDF and returns the extracted text of every text node on `page_index`.
pub fn reopened_texts(pdf: Vec<u8>, page_index: usize) -> Vec<String> {
    let mut session = open_session(pdf);
    session
        .list_text_nodes(page_index)
        .expect("list text nodes in reopened PDF")
        .into_iter()
        .map(|node| node.text)
        .collect()
}
