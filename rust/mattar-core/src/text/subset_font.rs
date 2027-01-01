use std::collections::{BTreeMap, HashMap};
use std::io::Write;
use std::sync::{Arc, OnceLock};

use crate::pdf::compiler::{
    StreamCompression, flate_compress, write_precompressed_stream_object, write_stream_object,
};
use crate::text::font::PdfFontHandle;
use crate::text::std14::{
    BundledFont, Std14Font, bundled_font_style_flags, bundled_pdf_base_font_name,
    strip_subset_prefix,
};
use crate::{PdfError, PdfResult};

const FLAG_FIXED_PITCH: u32 = 1;
const FLAG_SERIF: u32 = 2;
const FLAG_SYMBOLIC: u32 = 4;
const FLAG_NONSYMBOLIC: u32 = 32;
const FLAG_ITALIC: u32 = 64;
const FLAG_FORCE_BOLD: u32 = 1 << 18;

pub(crate) enum SubsetFontSource {
    Bundled(BundledFont),
    Embedded(Arc<[u8]>),
}

#[derive(Debug, Clone)]
pub(crate) struct SubsetFontMetadata {
    pub base_font: Option<String>,
    pub is_bold: bool,
    pub is_italic: bool,
    pub is_serif: bool,
    pub is_mono: bool,
    pub is_symbolic: bool,
    pub font_weight: f32,
}

impl SubsetFontMetadata {
    pub(crate) fn from_pdf_font_handle(handle: &PdfFontHandle) -> Self {
        Self {
            base_font: Some(handle.base_font.clone()),
            is_bold: handle.is_bold,
            is_italic: handle.is_italic,
            is_serif: handle.is_serif,
            is_mono: handle.is_mono,
            is_symbolic: handle.is_symbolic,
            font_weight: handle.font_weight,
        }
    }

    pub(crate) fn from_bundled(font: BundledFont, face: &rustybuzz::ttf_parser::Face<'_>) -> Self {
        let (is_serif, is_mono, is_bold, is_italic) = bundled_font_style_flags(font);
        let is_symbolic = matches!(
            font,
            BundledFont::Std14(Std14Font::Symbol | Std14Font::ZapfDingbats)
        );
        let face_weight = f32::from(face.weight().to_number());
        let font_weight = if face_weight > 0.0 && (face_weight - 400.0).abs() > 1.0 {
            face_weight
        } else if is_bold {
            700.0
        } else {
            400.0
        };
        Self {
            base_font: None,
            is_bold,
            is_italic,
            is_serif,
            is_mono,
            is_symbolic,
            font_weight,
        }
    }

    pub(crate) fn from_face(face: &rustybuzz::ttf_parser::Face<'_>) -> Self {
        let face_weight = f32::from(face.weight().to_number());
        let is_bold = face.is_bold() || face_weight >= 600.0;
        let is_italic = face.is_italic() || face.is_oblique() || face.italic_angle().abs() >= 2.0;
        let is_mono = face.is_monospaced();
        let font_weight = if face_weight > 0.0 && (face_weight - 400.0).abs() > 1.0 {
            face_weight
        } else if is_bold {
            700.0
        } else {
            400.0
        };
        Self {
            base_font: None,
            is_bold,
            is_italic,
            is_serif: false,
            is_mono,
            is_symbolic: false,
            font_weight,
        }
    }
}

pub(crate) struct SubsetFont {
    pub source: SubsetFontSource,
    pub metadata: Option<SubsetFontMetadata>,
    pub widths: BTreeMap<u16, f32>,
}

/// Default maximum number of cached subset font payloads retained per `PdfSession`.
pub(crate) const DEFAULT_SUBSET_FONT_CACHE_CAPACITY: usize = 64;

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub(crate) enum SubsetFontSourceKey {
    Bundled(BundledFont),
    Embedded {
        len: usize,
        hash_lo: u64,
        hash_hi: u64,
    },
}

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub(crate) struct SubsetFontIdentity {
    pub source: SubsetFontSourceKey,
    pub metadata_hash: u64,
}

impl SubsetFont {
    pub(crate) fn identity(&self) -> SubsetFontIdentity {
        let source = match &self.source {
            SubsetFontSource::Bundled(style) => SubsetFontSourceKey::Bundled(*style),
            SubsetFontSource::Embedded(program) => {
                let (hash_lo, hash_hi) = hash_embedded_font_bytes(program);
                SubsetFontSourceKey::Embedded {
                    len: program.len(),
                    hash_lo,
                    hash_hi,
                }
            }
        };
        let metadata_hash = hash_subset_font_metadata(self.metadata.as_ref());
        SubsetFontIdentity {
            source,
            metadata_hash,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
struct SubsetFontCacheKey {
    source: SubsetFontSourceKey,
    cids: Vec<u16>,
    metadata_hash: u64,
}

#[derive(Debug, Clone)]
pub(crate) struct CompressedSubsetStreams {
    pub subset: Arc<[u8]>,
    pub cid_to_gid_map: Arc<[u8]>,
    pub to_unicode_cmap: Arc<[u8]>,
}

#[derive(Debug, Clone)]
pub(crate) struct CachedSubsetFont {
    pub font_name: String,
    pub subset: Arc<[u8]>,
    pub cid_to_gid_map: Arc<[u8]>,
    pub to_unicode_cmap: Arc<[u8]>,
    pub compressed_fast: OnceLock<CompressedSubsetStreams>,
    pub compressed_default: OnceLock<CompressedSubsetStreams>,
    pub bbox: [i32; 4],
    pub ascent: i32,
    pub descent: i32,
    pub cap_height: i32,
    pub italic_angle: f32,
    pub flags: u32,
    pub font_weight: i32,
    pub stem_v: i32,
}

impl CachedSubsetFont {
    pub(crate) fn compressed_streams(
        &self,
        compression: StreamCompression,
    ) -> PdfResult<Option<&CompressedSubsetStreams>> {
        let Some(level) = compression.flate_level() else {
            return Ok(None);
        };
        let slot = match compression {
            StreamCompression::None => return Ok(None),
            StreamCompression::Fast => &self.compressed_fast,
            StreamCompression::Default => &self.compressed_default,
        };
        if let Some(cached) = slot.get() {
            return Ok(Some(cached));
        }
        let built = CompressedSubsetStreams {
            subset: Arc::from(flate_compress(&self.subset, level)?),
            cid_to_gid_map: Arc::from(flate_compress(&self.cid_to_gid_map, level)?),
            to_unicode_cmap: Arc::from(flate_compress(&self.to_unicode_cmap, level)?),
        };
        let _ = slot.set(built);
        Ok(slot.get())
    }
}

/// Bounded session-scoped LRU cache for subsetted TrueType font programs,
/// `CIDToGIDMap`, `ToUnicode` CMap, and descriptor metrics.
#[derive(Debug, Clone)]
pub(crate) struct SubsetFontCache {
    max_entries: usize,
    tick: u64,
    entries: HashMap<SubsetFontCacheKey, (u64, Arc<CachedSubsetFont>)>,
    hits: u64,
    misses: u64,
}

impl Default for SubsetFontCache {
    fn default() -> Self {
        Self::new()
    }
}

impl SubsetFontCache {
    pub(crate) fn new() -> Self {
        Self::with_capacity(DEFAULT_SUBSET_FONT_CACHE_CAPACITY)
    }

    pub(crate) fn with_capacity(max_entries: usize) -> Self {
        Self {
            max_entries,
            tick: 0,
            entries: HashMap::new(),
            hits: 0,
            misses: 0,
        }
    }

    fn get(&mut self, key: &SubsetFontCacheKey) -> Option<Arc<CachedSubsetFont>> {
        if let Some((last_used, value)) = self.entries.get_mut(key) {
            self.tick = self.tick.wrapping_add(1);
            *last_used = self.tick;
            self.hits += 1;
            Some(Arc::clone(value))
        } else {
            self.misses += 1;
            None
        }
    }

    fn insert(&mut self, key: SubsetFontCacheKey, value: Arc<CachedSubsetFont>) {
        if self.max_entries == 0 {
            return;
        }
        if !self.entries.contains_key(&key)
            && self.entries.len() >= self.max_entries
            && let Some(evict_key) = self
                .entries
                .iter()
                .min_by_key(|(_, (last_used, _))| *last_used)
                .map(|(k, _)| k.clone())
        {
            self.entries.remove(&evict_key);
        }
        self.tick = self.tick.wrapping_add(1);
        self.entries.insert(key, (self.tick, value));
    }

    #[cfg(test)]
    pub(crate) fn len(&self) -> usize {
        self.entries.len()
    }

    #[cfg(test)]
    pub(crate) fn hits(&self) -> u64 {
        self.hits
    }

    #[cfg(test)]
    pub(crate) fn misses(&self) -> u64 {
        self.misses
    }
}

fn fnv1a_64_update(mut hash: u64, bytes: &[u8]) -> u64 {
    for &b in bytes {
        hash ^= u64::from(b);
        hash = hash.wrapping_mul(0x0000_0100_0000_01B3);
    }
    hash
}

fn hash_embedded_font_bytes(bytes: &[u8]) -> (u64, u64) {
    // Single-pass 8-byte-chunked dual-lane hash keeping deterministic collision resistance
    // without scanning multi-MB embedded font programs twice byte-by-byte.
    const P1: u64 = 0x517C_C1B7_2722_0A95;
    const P2: u64 = 0x9E37_79B9_7F4A_7C15;
    let mut lo = 0xCBF2_9CE4_8422_2325u64 ^ (bytes.len() as u64);
    let mut hi = 0x8422_2325_CBF2_9CE4u64 ^ (bytes.len() as u64).rotate_left(32);
    let (chunks, remainder) = bytes.as_chunks::<8>();
    for (idx, &chunk) in chunks.iter().enumerate() {
        let word = u64::from_le_bytes(chunk);
        lo = (lo.rotate_left(5) ^ word).wrapping_mul(P1);
        hi =
            (hi.rotate_left(7) ^ word.wrapping_add((idx as u64).wrapping_mul(P2))).wrapping_mul(P2);
    }
    for (idx, &b) in remainder.iter().enumerate() {
        let v = u64::from(b);
        lo = (lo.rotate_left(5) ^ v).wrapping_mul(P1);
        hi = (hi.rotate_left(7) ^ v.wrapping_add(((chunks.len() + idx) as u64).wrapping_mul(P2)))
            .wrapping_mul(P2);
    }
    (lo, hi)
}

fn hash_subset_font_metadata(meta: Option<&SubsetFontMetadata>) -> u64 {
    let mut h = 0xCBF2_9CE4_8422_2325u64;
    match meta {
        None => fnv1a_64_update(h, &[0]),
        Some(m) => {
            h = fnv1a_64_update(h, &[1]);
            match m.base_font.as_deref() {
                None => h = fnv1a_64_update(h, &[0]),
                Some(name) => {
                    h = fnv1a_64_update(h, &[1]);
                    h = fnv1a_64_update(h, &(name.len() as u64).to_le_bytes());
                    h = fnv1a_64_update(h, name.as_bytes());
                }
            }
            let flags_byte = (u8::from(m.is_bold))
                | (u8::from(m.is_italic) << 1)
                | (u8::from(m.is_serif) << 2)
                | (u8::from(m.is_mono) << 3)
                | (u8::from(m.is_symbolic) << 4);
            h = fnv1a_64_update(h, &[flags_byte]);
            let weight = compute_font_weight(m);
            fnv1a_64_update(h, &weight.to_le_bytes())
        }
    }
}

fn build_cache_key(font: &SubsetFont) -> SubsetFontCacheKey {
    let identity = font.identity();
    let cids: Vec<u16> = font.widths.keys().copied().collect();
    SubsetFontCacheKey {
        source: identity.source,
        cids,
        metadata_hash: identity.metadata_hash,
    }
}

fn is_valid_pdf_name_byte(byte: u8) -> bool {
    byte.is_ascii_graphic() && !b"#%()/<>[]{}".contains(&byte)
}

fn sanitize_pdf_base_font_name(raw: &str) -> Option<String> {
    let stripped = strip_subset_prefix(raw);
    let sanitized: String = stripped
        .bytes()
        .filter(|&byte| is_valid_pdf_name_byte(byte))
        .map(char::from)
        .collect();
    (!sanitized.is_empty()).then_some(sanitized)
}

fn resolve_base_font_name(
    face: &rustybuzz::ttf_parser::Face<'_>,
    source: &SubsetFontSource,
    meta: &SubsetFontMetadata,
) -> String {
    face.names()
        .into_iter()
        .find_map(|n| (n.name_id == 6).then(|| n.to_string()).flatten())
        .filter(|name| !name.is_empty() && name.bytes().all(is_valid_pdf_name_byte))
        .or_else(|| {
            meta.base_font
                .as_deref()
                .and_then(sanitize_pdf_base_font_name)
        })
        .or_else(|| match source {
            SubsetFontSource::Bundled(style) => {
                sanitize_pdf_base_font_name(bundled_pdf_base_font_name(*style))
            }
            SubsetFontSource::Embedded(_) => None,
        })
        .unwrap_or_else(|| "MattarEmbeddedFont".into())
}

fn compute_descriptor_flags(meta: &SubsetFontMetadata) -> u32 {
    let mut flags = if meta.is_symbolic {
        FLAG_SYMBOLIC
    } else {
        FLAG_NONSYMBOLIC
    };
    if meta.is_mono {
        flags |= FLAG_FIXED_PITCH;
    }
    if meta.is_serif {
        flags |= FLAG_SERIF;
    }
    if meta.is_italic {
        flags |= FLAG_ITALIC;
    }
    if meta.is_bold {
        flags |= FLAG_FORCE_BOLD;
    }
    flags
}

fn compute_font_weight(meta: &SubsetFontMetadata) -> i32 {
    if meta.font_weight.is_finite() && meta.font_weight > 0.0 {
        meta.font_weight.clamp(100.0, 900.0).round() as i32
    } else if meta.is_bold {
        700
    } else {
        400
    }
}

fn compute_stem_v(font_weight: i32) -> i32 {
    ((font_weight as f32 / 5.0).round() as i32).clamp(40, 200)
}

fn build_cached_subset_font(font: &SubsetFont) -> PdfResult<CachedSubsetFont> {
    let bytes = match &font.source {
        SubsetFontSource::Bundled(style) => crate::text::std14::bundled_font_ttf_bytes(*style),
        SubsetFontSource::Embedded(program) => program,
    };
    let face = rustybuzz::ttf_parser::Face::parse(bytes, 0)
        .map_err(|_| PdfError::InvalidPdf("Invalid TrueType font program".into()))?;
    let meta = match &font.metadata {
        Some(meta) => meta.clone(),
        None => match &font.source {
            SubsetFontSource::Bundled(style) => SubsetFontMetadata::from_bundled(*style, &face),
            SubsetFontSource::Embedded(_) => SubsetFontMetadata::from_face(&face),
        },
    };
    let mut glyphs = subsetter::GlyphRemapper::new();
    let max_cid = font.widths.keys().copied().max().unwrap_or(0) as usize;
    let mut map = if font.widths.is_empty() {
        Vec::new()
    } else {
        vec![0u8; (max_cid + 1) * 2]
    };
    let mut cmap = String::from(
        "/CIDInit /ProcSet findresource begin 12 dict begin begincmap /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def /CMapName /MattarUnicode def /CMapType 2 def 1 begincodespacerange <0000> <FFFF> endcodespacerange\n",
    );
    let mut cids_for_cmap: Vec<u16> = Vec::with_capacity(font.widths.len());
    let mut glyph_name_map = None;
    for &cid in font.widths.keys() {
        let ch = char::from_u32(cid.into()).ok_or_else(|| {
            PdfError::ReadOnlyScript(format!(
                "Unsupported character code U+{cid:04X} cannot be embedded in subset font"
            ))
        })?;
        if ch == char::REPLACEMENT_CHARACTER || (ch.is_control() && !ch.is_whitespace()) {
            return Err(PdfError::ReadOnlyScript(format!(
                "Unsupported character U+{cid:04X} cannot be embedded in subset font"
            )));
        }
        let lookup_ch = if ch.is_whitespace() { ' ' } else { ch };
        let gid = crate::text::font::resolve_embedded_ttf_gid_cached(
            &face,
            lookup_ch,
            &mut glyph_name_map,
        )
        .ok_or_else(|| {
            PdfError::ReadOnlyScript(format!(
                "Character '{ch}' (U+{cid:04X}) has no glyph in subset font"
            ))
        })?;
        let mapped = glyphs.remap(gid.0);
        let off = cid as usize * 2;
        map[off..off + 2].copy_from_slice(&mapped.to_be_bytes());
        cids_for_cmap.push(cid);
    }
    for group in cids_for_cmap.chunks(100) {
        use std::fmt::Write as _;
        let _ = writeln!(cmap, "{} beginbfchar", group.len());
        for &cid in group {
            let _ = writeln!(cmap, "<{cid:04X}> <{cid:04X}>");
        }
        cmap.push_str("endbfchar\n");
    }
    cmap.push_str("endcmap CMapName currentdict /CMap defineresource pop end end");
    let subset =
        subsetter::subset(bytes, 0, &glyphs).map_err(|e| PdfError::InvalidPdf(e.to_string()))?;
    let ps = resolve_base_font_name(&face, &font.source, &meta);
    let mut hash = subset
        .iter()
        .fold(2166136261u32, |h, b| (h ^ *b as u32).wrapping_mul(16777619));
    let tag: String = (0..6)
        .map(|_| {
            let c = (b'A' + (hash % 26) as u8) as char;
            hash /= 26;
            c
        })
        .collect();
    let font_name = format!("{tag}+{ps}");
    let bbox_rect = face.global_bounding_box();
    let em = 1000.0 / face.units_per_em() as f32;
    let bbox = [
        bbox_rect.x_min,
        bbox_rect.y_min,
        bbox_rect.x_max,
        bbox_rect.y_max,
    ]
    .map(|v| (v as f32 * em).round() as i32);
    let ascent = (face.ascender() as f32 * em).round() as i32;
    let descent = (face.descender() as f32 * em).round() as i32;
    let cap_height = face
        .capital_height()
        .filter(|&h| h > 0)
        .map(|h| (h as f32 * em).round() as i32)
        .unwrap_or(ascent);
    let flags = compute_descriptor_flags(&meta);
    let font_weight = compute_font_weight(&meta);
    let stem_v = compute_stem_v(font_weight);
    Ok(CachedSubsetFont {
        font_name,
        subset: Arc::from(subset),
        cid_to_gid_map: Arc::from(map),
        to_unicode_cmap: Arc::from(cmap.into_bytes()),
        compressed_fast: OnceLock::new(),
        compressed_default: OnceLock::new(),
        bbox,
        ascent,
        descent,
        cap_height,
        italic_angle: face.italic_angle(),
        flags,
        font_weight,
        stem_v,
    })
}

// CIDs use BMP Unicode values. The explicit CIDToGIDMap decouples stream encoding
// from the dense glyph IDs chosen by the subsetter, including composite glyphs.
#[cfg(test)]
pub(crate) fn write_subset_font(
    font: SubsetFont,
    compression: StreamCompression,
    next: &mut u32,
    out: &mut Vec<u8>,
    offset: impl FnMut(u32, usize),
) -> PdfResult<()> {
    write_subset_font_with_cache(font, compression, next, out, offset, None)
}

pub(crate) fn write_subset_font_with_cache(
    font: SubsetFont,
    compression: StreamCompression,
    next: &mut u32,
    out: &mut Vec<u8>,
    mut offset: impl FnMut(u32, usize),
    cache: Option<&mut SubsetFontCache>,
) -> PdfResult<()> {
    let obj = *next;
    let cached = if let Some(cache) = cache {
        let key = build_cache_key(&font);
        if let Some(hit) = cache.get(&key) {
            hit
        } else {
            let built = Arc::new(build_cached_subset_font(&font)?);
            cache.insert(key, Arc::clone(&built));
            built
        }
    } else {
        Arc::new(build_cached_subset_font(&font)?)
    };

    let mut widths = String::new();
    for (&cid, width) in &font.widths {
        widths.push_str(&format!("{cid} [{width:.3}] "));
    }
    let name = &cached.font_name;
    let file_len = cached.subset.len();
    let dicts = [
        format!(
            "/Type /Font /Subtype /Type0 /BaseFont /{name} /Encoding /Identity-H /DescendantFonts [{} 0 R] /ToUnicode {} 0 R",
            obj + 1,
            obj + 5
        ),
        format!(
            "/Type /Font /Subtype /CIDFontType2 /BaseFont /{name} /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> /W [{widths}] /FontDescriptor {} 0 R /CIDToGIDMap {} 0 R",
            obj + 2,
            obj + 4
        ),
        format!(
            "/Type /FontDescriptor /FontName /{name} /Flags {} /FontWeight {} /FontBBox [{} {} {} {}] /Ascent {} /Descent {} /CapHeight {} /ItalicAngle {} /StemV {} /FontFile2 {} 0 R",
            cached.flags,
            cached.font_weight,
            cached.bbox[0],
            cached.bbox[1],
            cached.bbox[2],
            cached.bbox[3],
            cached.ascent,
            cached.descent,
            cached.cap_height,
            cached.italic_angle,
            cached.stem_v,
            obj + 3
        ),
    ];
    for dict in dicts {
        offset(*next, out.len());
        writeln!(out, "{} 0 obj\n<< {dict} >>\nendobj", *next).expect("Vec write");
        *next += 1;
    }
    let length1_extra = format!("/Length1 {file_len}");
    if let Some(compressed) = cached.compressed_streams(compression)? {
        for (data, extra) in [
            (compressed.subset.as_ref(), length1_extra.as_str()),
            (compressed.cid_to_gid_map.as_ref(), ""),
            (compressed.to_unicode_cmap.as_ref(), ""),
        ] {
            offset(*next, out.len());
            write_precompressed_stream_object(out, *next, data, extra);
            *next += 1;
        }
    } else {
        for (data, extra) in [
            (cached.subset.as_ref(), length1_extra.as_str()),
            (cached.cid_to_gid_map.as_ref(), ""),
            (cached.to_unicode_cmap.as_ref(), ""),
        ] {
            offset(*next, out.len());
            write_stream_object(out, *next, data, extra, StreamCompression::None)?;
            *next += 1;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pdf::cos::{CosValue, PdfDocumentReader};
    use crate::text::font::PdfFontHandle;
    use crate::text::std14::{BundledFont, Std14Font, bundled_font_ttf_bytes};

    fn build_single_font_pdf(font: SubsetFont) -> (Vec<u8>, PdfDocumentReader) {
        let mut raw_font_objs = Vec::new();
        let mut raw_offsets: Vec<(u32, usize)> = Vec::new();
        let mut next = 4u32;
        write_subset_font(
            font,
            StreamCompression::Default,
            &mut next,
            &mut raw_font_objs,
            |num, off| {
                raw_offsets.push((num, off));
            },
        )
        .expect("write_subset_font should succeed");

        let mut objects = vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> >>"
                    .to_vec(),
            ),
        ];
        objects.extend(crate::test_pdf_builder::extract_serialized_objects(
            &raw_font_objs,
            &raw_offsets,
        ));
        let pdf = crate::test_pdf_builder::build_pdf(objects);

        let reader = PdfDocumentReader::parse(&pdf).expect("valid single-font PDF");
        (pdf, reader)
    }

    fn strip_ttf_name_table(sfnt: &[u8]) -> Vec<u8> {
        assert!(sfnt.len() >= 12);
        let sfnt_version = &sfnt[0..4];
        let num_tables = u16::from_be_bytes([sfnt[4], sfnt[5]]) as usize;
        let mut records: Vec<([u8; 4], u32, &[u8])> = Vec::with_capacity(num_tables);
        for i in 0..num_tables {
            let base = 12 + i * 16;
            let tag: [u8; 4] = sfnt[base..base + 4].try_into().unwrap();
            if &tag == b"name" {
                continue;
            }
            let checksum = u32::from_be_bytes(sfnt[base + 4..base + 8].try_into().unwrap());
            let offset = u32::from_be_bytes(sfnt[base + 8..base + 12].try_into().unwrap()) as usize;
            let length =
                u32::from_be_bytes(sfnt[base + 12..base + 16].try_into().unwrap()) as usize;
            records.push((tag, checksum, &sfnt[offset..offset + length]));
        }

        let new_count = records.len() as u16;
        let mut entry_selector = 0u16;
        let mut max_pow2 = 1u16;
        while max_pow2 * 2 <= new_count {
            max_pow2 *= 2;
            entry_selector += 1;
        }
        let search_range = max_pow2 * 16;
        let range_shift = new_count * 16 - search_range;

        let mut out = Vec::with_capacity(sfnt.len());
        out.extend_from_slice(sfnt_version);
        out.extend_from_slice(&new_count.to_be_bytes());
        out.extend_from_slice(&search_range.to_be_bytes());
        out.extend_from_slice(&entry_selector.to_be_bytes());
        out.extend_from_slice(&range_shift.to_be_bytes());

        let mut data_offset = 12 + records.len() * 16;
        for &(tag, checksum, data) in &records {
            out.extend_from_slice(&tag);
            out.extend_from_slice(&checksum.to_be_bytes());
            out.extend_from_slice(&(data_offset as u32).to_be_bytes());
            out.extend_from_slice(&(data.len() as u32).to_be_bytes());
            data_offset += (data.len() + 3) & !3;
        }
        for &(_, _, data) in &records {
            out.extend_from_slice(data);
            while out.len() % 4 != 0 {
                out.push(0);
            }
        }
        out
    }

    #[test]
    fn subset_font_accepts_ascii_and_combining_marks() {
        let mut widths = BTreeMap::new();
        widths.insert('c' as u16, 500.0);
        widths.insert('e' as u16, 556.0);
        widths.insert(0x0301u16, 0.0);
        let mut next = 10;
        let mut out = Vec::new();
        write_subset_font(
            SubsetFont {
                source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::Helvetica)),
                metadata: None,
                widths,
            },
            StreamCompression::Default,
            &mut next,
            &mut out,
            |_, _| {},
        )
        .expect("combining acute mark and Latin letters should subset cleanly");
        assert!(next > 10);
        assert!(!out.is_empty());
    }

    #[test]
    fn subset_font_rejects_missing_glyphs_and_replacement_codes() {
        for bad_cid in [0x2603u16, 0xFFFDu16, 0xD800u16, 0x0001u16] {
            let mut widths = BTreeMap::new();
            widths.insert(bad_cid, 500.0);
            let mut next = 10;
            let mut out = Vec::new();
            let err = write_subset_font(
                SubsetFont {
                    source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::Helvetica)),
                    metadata: None,
                    widths,
                },
                StreamCompression::Default,
                &mut next,
                &mut out,
                |_, _| {},
            )
            .expect_err(
                "missing/replacement/surrogate/control CID must error instead of emitting .notdef",
            );
            assert!(
                matches!(err, PdfError::ReadOnlyScript(_)),
                "expected ReadOnlyScript for U+{bad_cid:04X}, got {err:?}"
            );
        }
    }

    #[test]
    fn subset_font_respects_stream_compression_tiers() {
        let make_font = || {
            let mut widths = BTreeMap::new();
            widths.insert('A' as u16, 667.0);
            widths.insert('B' as u16, 667.0);
            SubsetFont {
                source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::Helvetica)),
                metadata: None,
                widths,
            }
        };

        let mut next_none = 10;
        let mut out_none = Vec::new();
        write_subset_font(
            make_font(),
            StreamCompression::None,
            &mut next_none,
            &mut out_none,
            |_, _| {},
        )
        .expect("uncompressed subset font");
        let none_text = String::from_utf8_lossy(&out_none);
        assert!(
            !none_text.contains("/Filter /FlateDecode"),
            "StreamCompression::None must omit /Filter /FlateDecode"
        );
        assert!(
            none_text.contains("/Length1 "),
            "uncompressed FontFile2 must preserve /Length1"
        );

        let mut next_fast = 10;
        let mut out_fast = Vec::new();
        write_subset_font(
            make_font(),
            StreamCompression::Fast,
            &mut next_fast,
            &mut out_fast,
            |_, _| {},
        )
        .expect("fast subset font");
        let fast_text = String::from_utf8_lossy(&out_fast);
        assert_eq!(
            fast_text.matches("/Filter /FlateDecode").count(),
            3,
            "StreamCompression::Fast must Flate-compress FontFile2, CIDToGIDMap, and ToUnicode"
        );

        let mut next_default = 10;
        let mut out_default = Vec::new();
        write_subset_font(
            make_font(),
            StreamCompression::Default,
            &mut next_default,
            &mut out_default,
            |_, _| {},
        )
        .expect("default subset font");
        let default_text = String::from_utf8_lossy(&out_default);
        assert_eq!(
            default_text.matches("/Filter /FlateDecode").count(),
            3,
            "StreamCompression::Default must Flate-compress FontFile2, CIDToGIDMap, and ToUnicode"
        );
        assert!(
            out_default.len() <= out_fast.len(),
            "default compression ({}) should be at least as compact as fast ({})",
            out_default.len(),
            out_fast.len()
        );
    }

    #[test]
    fn subset_font_emits_exact_descriptor_metadata_for_bundled_styles() {
        let cases = [
            (
                Std14Font::Helvetica,
                FLAG_NONSYMBOLIC,
                400i64,
                80i64,
                false,
                false,
                false,
                false,
                false,
            ),
            (
                Std14Font::TimesBold,
                FLAG_NONSYMBOLIC | FLAG_SERIF | FLAG_FORCE_BOLD,
                700i64,
                140i64,
                false,
                true,
                false,
                true,
                false,
            ),
            (
                Std14Font::CourierOblique,
                FLAG_NONSYMBOLIC | FLAG_FIXED_PITCH | FLAG_ITALIC,
                400i64,
                80i64,
                false,
                false,
                true,
                false,
                true,
            ),
            (
                Std14Font::Symbol,
                FLAG_SYMBOLIC,
                400i64,
                80i64,
                true,
                false,
                false,
                false,
                false,
            ),
        ];

        for (
            std14,
            expected_flags,
            expected_weight,
            expected_stem_v,
            expected_symbolic,
            expected_bold,
            expected_italic,
            expected_serif,
            expected_mono,
        ) in cases
        {
            let bundled = BundledFont::Std14(std14);
            let face = rustybuzz::ttf_parser::Face::parse(bundled_font_ttf_bytes(bundled), 0)
                .expect("valid bundled TTF");
            let em = 1000.0 / face.units_per_em() as f32;
            let ascent = (face.ascender() as f32 * em).round() as i64;
            let expected_cap_height = face
                .capital_height()
                .filter(|&h| h > 0)
                .map(|h| (h as f32 * em).round() as i64)
                .unwrap_or(ascent);

            let mut widths = BTreeMap::new();
            widths.insert('A' as u16, 667.0);
            let (pdf, reader) = build_single_font_pdf(SubsetFont {
                source: SubsetFontSource::Bundled(bundled),
                metadata: None,
                widths,
            });

            // Object 6 is the /FontDescriptor (4 = Type0, 5 = CIDFontType2, 6 = FontDescriptor).
            let descriptor = reader
                .resolve(&pdf, &CosValue::Ref(6, 0))
                .expect("FontDescriptor object");
            let desc_dict = descriptor.as_dict().expect("FontDescriptor dict");
            assert_eq!(
                desc_dict.get("Flags").and_then(|v| v.as_int()),
                Some(i64::from(expected_flags)),
                "{std14:?}: unexpected /Flags"
            );
            assert_eq!(
                desc_dict.get("FontWeight").and_then(|v| v.as_int()),
                Some(expected_weight),
                "{std14:?}: unexpected /FontWeight"
            );
            assert_eq!(
                desc_dict.get("CapHeight").and_then(|v| v.as_int()),
                Some(expected_cap_height),
                "{std14:?}: unexpected /CapHeight"
            );
            assert_eq!(
                desc_dict.get("StemV").and_then(|v| v.as_int()),
                Some(expected_stem_v),
                "{std14:?}: unexpected /StemV"
            );

            // Verify reopened PdfFontHandle reflects exact metadata.
            let font_val = reader
                .resolve(&pdf, &CosValue::Ref(4, 0))
                .expect("Type0 font object");
            let handle =
                PdfFontHandle::from_pdf_font_dict_with_source("F1", &font_val, &reader, &pdf, None);
            assert_eq!(
                handle.is_symbolic, expected_symbolic,
                "{std14:?}: is_symbolic"
            );
            assert_eq!(handle.is_bold, expected_bold, "{std14:?}: is_bold");
            assert_eq!(handle.is_italic, expected_italic, "{std14:?}: is_italic");
            assert_eq!(handle.is_serif, expected_serif, "{std14:?}: is_serif");
            assert_eq!(handle.is_mono, expected_mono, "{std14:?}: is_mono");
            assert_eq!(
                handle.font_weight, expected_weight as f32,
                "{std14:?}: font_weight"
            );
        }
    }

    #[test]
    fn subset_font_with_stripped_name_table_preserves_source_base_font_and_style_on_reopen() {
        let raw_ttf = bundled_font_ttf_bytes(BundledFont::Std14(Std14Font::HelveticaBoldOblique));
        let stripped = strip_ttf_name_table(raw_ttf);
        let parsed = rustybuzz::ttf_parser::Face::parse(&stripped, 0)
            .expect("stripped TTF should still parse");
        assert!(
            parsed.names().is_empty(),
            "test fixture must have no OpenType name table"
        );

        let mut widths = BTreeMap::new();
        widths.insert('H' as u16, 722.0);
        widths.insert('i' as u16, 278.0);
        let (pdf, reader) = build_single_font_pdf(SubsetFont {
            source: SubsetFontSource::Embedded(Arc::from(stripped)),
            metadata: Some(SubsetFontMetadata {
                base_font: Some("ABCDEF+Acme Display (Pro)".to_string()),
                is_bold: true,
                is_italic: true,
                is_serif: true,
                is_mono: false,
                is_symbolic: false,
                font_weight: 700.0,
            }),
            widths,
        });

        let font_val = reader
            .resolve(&pdf, &CosValue::Ref(4, 0))
            .expect("Type0 font object");
        let handle =
            PdfFontHandle::from_pdf_font_dict_with_source("F1", &font_val, &reader, &pdf, None);

        assert!(
            !handle.base_font.contains("MattarEmbeddedFont"),
            "must not fall back to MattarEmbeddedFont when source base_font is provided: {}",
            handle.base_font
        );
        assert!(
            handle.base_font.ends_with("+AcmeDisplayPro"),
            "expected sanitized source base_font with prefix stripped, got {}",
            handle.base_font
        );
        assert!(!handle.is_symbolic, "non-symbolic flag must round-trip");
        assert!(handle.is_bold, "bold flag must round-trip via descriptor");
        assert!(
            handle.is_italic,
            "italic flag must round-trip via descriptor"
        );
        assert!(handle.is_serif, "serif flag must round-trip via descriptor");
        assert!(!handle.is_mono, "mono flag must remain false");
        assert_eq!(handle.font_weight, 700.0);
    }

    #[test]
    fn subset_font_cache_hits_and_matches_uncached_bytes_identically() {
        let make_font = || {
            let mut widths = BTreeMap::new();
            widths.insert('\u{2713}' as u16, 760.0);
            widths.insert(' ' as u16, 278.0);
            SubsetFont {
                source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::ZapfDingbats)),
                metadata: None,
                widths,
            }
        };

        let mut uncached_out = Vec::new();
        let mut next_uncached = 10u32;
        write_subset_font(
            make_font(),
            StreamCompression::Fast,
            &mut next_uncached,
            &mut uncached_out,
            |_, _| {},
        )
        .expect("uncached write should succeed");

        let mut cache = SubsetFontCache::new();
        let mut first_out = Vec::new();
        let mut next_first = 10u32;
        write_subset_font_with_cache(
            make_font(),
            StreamCompression::Fast,
            &mut next_first,
            &mut first_out,
            |_, _| {},
            Some(&mut cache),
        )
        .expect("first cached write should succeed");
        assert_eq!(cache.misses(), 1);
        assert_eq!(cache.hits(), 0);
        assert_eq!(cache.len(), 1);
        assert_eq!(first_out, uncached_out);

        let mut second_out = Vec::new();
        let mut next_second = 10u32;
        write_subset_font_with_cache(
            make_font(),
            StreamCompression::Fast,
            &mut next_second,
            &mut second_out,
            |_, _| {},
            Some(&mut cache),
        )
        .expect("second cached write should succeed");
        assert_eq!(cache.misses(), 1);
        assert_eq!(cache.hits(), 1);
        assert_eq!(cache.len(), 1);
        assert_eq!(second_out, uncached_out);
    }

    #[test]
    fn subset_font_cache_round_trips_compressed_streams_across_tiers() {
        let make_font = || {
            let mut widths = BTreeMap::new();
            for ch in ['H', 'e', 'l', 'o', ' ', 'W', 'r', 'd'] {
                widths.insert(ch as u16, 556.0);
            }
            SubsetFont {
                source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::Helvetica)),
                metadata: None,
                widths,
            }
        };

        let mut cache = SubsetFontCache::new();
        let expected = build_cached_subset_font(&make_font()).expect("build expected");

        for compression in [
            StreamCompression::None,
            StreamCompression::Fast,
            StreamCompression::Fast,
            StreamCompression::Default,
            StreamCompression::Default,
            StreamCompression::Fast,
            StreamCompression::None,
        ] {
            let mut body = Vec::new();
            let mut offsets = BTreeMap::new();
            let mut next = 10u32;
            write_subset_font_with_cache(
                make_font(),
                compression,
                &mut next,
                &mut body,
                |num, off| {
                    offsets.insert(num, off);
                },
                Some(&mut cache),
            )
            .expect("cached subset font write should succeed");

            // Wrap emitted objects into a minimal valid PDF so PdfDocumentReader decompresses them.
            let raw_offsets: Vec<(u32, usize)> = offsets.into_iter().collect();
            let mut objects = vec![
                (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
                (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
                (
                    3,
                    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>".to_vec(),
                ),
            ];
            objects.extend(crate::test_pdf_builder::extract_serialized_objects(
                &body,
                &raw_offsets,
            ));
            let pdf = crate::test_pdf_builder::build_pdf(objects);

            let reader = PdfDocumentReader::parse(&pdf).expect("parse minimal pdf");
            // Objects 13, 14, 15 are FontFile2 (subset), CIDToGIDMap, and ToUnicode CMap.
            let font_obj = reader.read_object(&pdf, 13).expect("FontFile2 obj");
            let cid_obj = reader.read_object(&pdf, 14).expect("CIDToGIDMap obj");
            let cmap_obj = reader.read_object(&pdf, 15).expect("ToUnicode obj");
            if let CosValue::Stream { dict, .. } = &font_obj {
                assert_eq!(
                    dict.get("Length1").and_then(|v| v.as_int()),
                    Some(expected.subset.len() as i64),
                    "/Length1 must equal uncompressed subset length for {compression:?}"
                );
                let has_flate = dict.get("Filter").and_then(|v| v.as_name()) == Some("FlateDecode");
                assert_eq!(
                    has_flate,
                    compression != StreamCompression::None,
                    "/Filter /FlateDecode mismatch for {compression:?}"
                );
            } else {
                panic!("expected stream object for FontFile2");
            }
            let subset_bytes = reader
                .decode_stream(&pdf, &font_obj)
                .expect("decode subset");
            let cid_map_bytes = reader
                .decode_stream(&pdf, &cid_obj)
                .expect("decode CIDToGIDMap");
            let cmap_bytes = reader
                .decode_stream(&pdf, &cmap_obj)
                .expect("decode ToUnicode");
            assert_eq!(subset_bytes, expected.subset.as_ref());
            assert_eq!(cid_map_bytes, expected.cid_to_gid_map.as_ref());
            assert_eq!(cmap_bytes, expected.to_unicode_cmap.as_ref());
        }

        assert_eq!(cache.misses(), 1);
        assert_eq!(cache.hits(), 6);
    }

    #[test]
    fn subset_font_cache_enforces_lru_capacity_bound() {
        let mut cache = SubsetFontCache::with_capacity(2);
        let write_char = |ch: char, cache: &mut SubsetFontCache| {
            let mut widths = BTreeMap::new();
            widths.insert(ch as u16, 600.0);
            let mut out = Vec::new();
            let mut next = 1u32;
            write_subset_font_with_cache(
                SubsetFont {
                    source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::Helvetica)),
                    metadata: None,
                    widths,
                },
                StreamCompression::None,
                &mut next,
                &mut out,
                |_, _| {},
                Some(cache),
            )
            .expect("write should succeed");
        };

        write_char('A', &mut cache);
        write_char('B', &mut cache);
        assert_eq!(cache.len(), 2);
        assert_eq!(cache.misses(), 2);
        // Touch 'A' so 'B' becomes least recently used.
        write_char('A', &mut cache);
        assert_eq!(cache.hits(), 1);
        // Inserting 'C' must evict 'B' while keeping 'A' and 'C'.
        write_char('C', &mut cache);
        assert_eq!(cache.len(), 2);
        assert_eq!(cache.misses(), 3);
        write_char('A', &mut cache);
        assert_eq!(cache.hits(), 2, "'A' should still be resident in LRU cache");
        write_char('B', &mut cache);
        assert_eq!(cache.misses(), 4, "'B' should have been evicted");
        assert_eq!(cache.len(), 2);
    }
}
