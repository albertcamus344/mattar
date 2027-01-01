use std::borrow::Cow;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::{Arc, LazyLock, OnceLock, RwLock};

use skrifa::outline::{DrawSettings, OutlinePen};
use skrifa::prelude::{GlyphId, LocationRef, Size};
use skrifa::raw::TableProvider;
use skrifa::setting::VariationSetting;
use skrifa::{FontRef, MetadataProvider, Tag};

use crate::pdf::cos::{
    CosValue, Lexer, PdfDocumentReader, decode_ascii_hex, is_pdf_delim, is_pdf_ws,
};
use crate::scene::{GlyphText, OutlineOp, PdfMatrix, pdf_point_to_visual};
use crate::text::shaper::GlyphOutline;
use crate::text::std14::{
    BundledFont, Std14Font, bundled_font_face, bundled_font_style_flags, bundled_font_ttf_bytes,
    bundled_from_fallback_resource_key, bundled_outline_ttf, bundled_width_1000,
    bundled_with_style, char_to_agl_glyph_name, decode_macroman_opt, decode_standard_encoding,
    decode_symbol_encoding, decode_winansi_opt, decode_zapf_dingbats_encoding, encode_macroman,
    encode_winansi, fallback_std14_for_style, glyph_name_to_char, glyph_name_to_unicode,
    is_pua_char, is_valid_pdf_unicode_char, macroman_glyph_name, match_bundled_font, match_std14,
    ms_symbol_pua_byte, standard_encoding_glyph_name, std14_width_1000, strip_subset_prefix,
    symbol_encoding_glyph_name, winansi_glyph_name, zapf_dingbats_glyph_name,
};
use crate::{ByteSource, SystemFontProvider};

use super::cmap::CompositeEncoding;
use super::encoding::mac_expert_glyph_name;
use super::sfnt_cache::CachedSfntFace;
use super::type1::{parse_type1_program, type1_outline};

/// Returns true for Unicode combining marks (`Mn`/`Mc`/`Me`) that attach to a preceding base
/// character with zero advance width.
pub fn is_combining_mark(ch: char) -> bool {
    matches!(
        ch as u32,
        0x0300..=0x036F
            | 0x1AB0..=0x1AFF
            | 0x1DC0..=0x1DFF
            | 0x20D0..=0x20FF
            | 0xFE20..=0xFE2F
    )
}

/// Returns true if `font` has a non-`.notdef` glyph for `ch` and can be safely embedded in a BMP
/// Type0 `/ToUnicode` subset font (`subset_font.rs`).
pub fn bundled_font_supports_char(font: BundledFont, ch: char) -> bool {
    if ch == char::REPLACEMENT_CHARACTER || (ch.is_control() && !ch.is_whitespace()) {
        return false;
    }
    if ch.is_whitespace() {
        return true;
    }
    if u16::try_from(ch as u32).is_err() {
        return false;
    }
    bundled_font_face(font)
        .and_then(|face| face.glyph_index(ch))
        .map(|g| g.0 != 0)
        .unwrap_or(false)
}

/// Resolves the first bundled font supporting `ch` in the deterministic fallback cascade:
/// style-matched `primary` -> style-matched `Inter` -> style-matched `NotoSans`.
///
/// Enforces the same BMP (`u16`) and control-character rules as `bundled_font_supports_char`
/// so shaping (`shaper.rs`) and outline generation (`FontAtlas::build_outline_trm`) stay
/// strictly identical.
pub fn resolve_bundled_fallback(primary: BundledFont, ch: char) -> Option<BundledFont> {
    if ch == char::REPLACEMENT_CHARACTER || (ch.is_control() && !ch.is_whitespace()) {
        return None;
    }
    if ch.is_whitespace() {
        return Some(primary);
    }
    if u16::try_from(ch as u32).is_err() {
        return None;
    }
    if bundled_font_supports_char(primary, ch) {
        return Some(primary);
    }
    let (_, _, is_bold, is_italic) = bundled_font_style_flags(primary);
    let inter = bundled_with_style(BundledFont::InterRegular, is_bold, is_italic);
    if inter != primary && bundled_font_supports_char(inter, ch) {
        return Some(inter);
    }
    let noto = bundled_with_style(BundledFont::NotoSansRegular, is_bold, is_italic);
    if noto != primary && bundled_font_supports_char(noto, ch) {
        return Some(noto);
    }
    None
}

/// PDF `/CIDToGIDMap` mapping for Type0 / CIDFontType2 composite fonts.
#[derive(Debug, Clone)]
pub enum CidToGidMap {
    Identity,
    Table(Vec<u16>),
}

/// Safe, printable, IME-friendly BMP placeholder emitted ONLY for unmapped glyphs whose PDF
/// font program / Type3 CharProcs actually draw a visible shape (`WHITE SQUARE`).
pub const UNMAPPED_VISIBLE_PLACEHOLDER: char = '\u{25A1}';

/// Base single-byte encoding selected for a Simple PDF font.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum SimpleEncodingBase {
    WinAnsi,
    MacRoman,
    MacExpert,
    Standard,
    Symbol,
    ZapfDingbats,
    CustomOnly,
}

impl SimpleEncodingBase {
    fn glyph_name(self, byte: u8) -> Option<&'static str> {
        match self {
            Self::WinAnsi => winansi_glyph_name(byte),
            Self::MacRoman => macroman_glyph_name(byte),
            Self::MacExpert => mac_expert_glyph_name(byte),
            Self::Standard => standard_encoding_glyph_name(byte),
            Self::Symbol => symbol_encoding_glyph_name(byte),
            Self::ZapfDingbats => zapf_dingbats_glyph_name(byte),
            Self::CustomOnly => None,
        }
    }
}

/// Borrowed/inline view of a single decoded character-code unit streamed directly into
/// the content-stream parser without allocating temporary `Vec<u8>` or `String` buffers.
pub(crate) struct StreamDecodedUnit<'a> {
    pub raw_bytes: &'a [u8],
    pub raw_code: u32,
    pub unicode: GlyphText,
    pub pdf_width_1000: f32,
    pub visual_width_1000: f32,
    pub is_placeholder: bool,
}

struct LazyType3CharProcs {
    reader: Arc<PdfDocumentReader>,
    source: Arc<dyn ByteSource>,
    entries: BTreeMap<String, CosValue>,
}

#[derive(Clone)]
struct Type3CharProcStore {
    lazy: Option<Arc<LazyType3CharProcs>>,
    cache: Arc<RwLock<HashMap<String, ParsedType3Proc>>>,
}

impl std::fmt::Debug for Type3CharProcStore {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let entry_count = self.lazy.as_ref().map(|l| l.entries.len());
        let cached_count = self.cache.read().map(|c| c.len()).unwrap_or(0);
        f.debug_struct("Type3CharProcStore")
            .field("lazy_entries", &entry_count)
            .field("cached_glyphs", &cached_count)
            .finish()
    }
}

impl Type3CharProcStore {
    fn lazy(
        reader: Arc<PdfDocumentReader>,
        source: Arc<dyn ByteSource>,
        entries: BTreeMap<String, CosValue>,
    ) -> Self {
        Self {
            lazy: Some(Arc::new(LazyType3CharProcs {
                reader,
                source,
                entries,
            })),
            cache: Arc::new(RwLock::new(HashMap::new())),
        }
    }

    fn eager(parsed: HashMap<String, ParsedType3Proc>) -> Self {
        Self {
            lazy: None,
            cache: Arc::new(RwLock::new(parsed)),
        }
    }

    fn is_empty(&self) -> bool {
        if let Some(lazy) = &self.lazy {
            lazy.entries.is_empty()
        } else {
            self.cache.read().map(|c| c.is_empty()).unwrap_or(true)
        }
    }

    fn contains_entry(&self, glyph_name: &str) -> bool {
        if let Some(lazy) = &self.lazy {
            lazy.entries.contains_key(glyph_name)
        } else {
            self.cache
                .read()
                .map(|c| c.contains_key(glyph_name))
                .unwrap_or(false)
        }
    }

    fn get_or_decode(&self, glyph_name: &str) -> Option<ParsedType3Proc> {
        if let Ok(cache) = self.cache.read()
            && let Some(cached) = cache.get(glyph_name)
        {
            return Some(cached.clone());
        }
        let lazy = self.lazy.as_ref()?;
        let proc_ref = lazy.entries.get(glyph_name)?;
        // Decode outside the RwLock write guard so concurrent reads never block on Flate decompression.
        let pdf = lazy.reader.pdf_slice(lazy.source.as_slice());
        let parsed = lazy
            .reader
            .resolve_cow(pdf, proc_ref)
            .and_then(|proc_obj| {
                lazy.reader
                    .decode_stream_with_budget(pdf, &proc_obj, MAX_TYPE3_CHARPROC_BYTES)
                    .ok()
            })
            .map(|proc_bytes| parse_type3_char_proc(&proc_bytes))
            .unwrap_or(ParsedType3Proc::Empty);
        if let Ok(mut cache) = self.cache.write() {
            let entry = cache
                .entry(glyph_name.to_string())
                .or_insert_with(|| parsed.clone());
            return Some(entry.clone());
        }
        Some(parsed)
    }

    #[cfg(test)]
    fn entry_count(&self) -> usize {
        if let Some(lazy) = &self.lazy {
            lazy.entries.len()
        } else {
            self.cache.read().map(|c| c.len()).unwrap_or(0)
        }
    }

    #[cfg(test)]
    fn decoded_count(&self) -> usize {
        self.cache.read().map(|c| c.len()).unwrap_or(0)
    }

    #[cfg(test)]
    fn is_cached(&self, glyph_name: &str) -> bool {
        self.cache
            .read()
            .map(|c| c.contains_key(glyph_name))
            .unwrap_or(false)
    }
}

fn lazy_embedded_sentinel() -> Arc<[u8]> {
    static SENTINEL: LazyLock<Arc<[u8]>> = LazyLock::new(|| Arc::from(&[][..]));
    Arc::clone(&SENTINEL)
}

struct HydratedEmbeddedFont {
    embedded_ttf: Option<Arc<[u8]>>,
    sfnt_cache: Option<Arc<CachedSfntFace>>,
    embedded_type1: Option<Arc<pdfrum_type1::Type1Font>>,
    cff_cid_to_gid: HashMap<u32, u16>,
    cff_char_to_gid: HashMap<char, u16>,
    post_glyph_name_to_gid: HashMap<String, u16>,
    gid_to_glyph_name: HashMap<u16, String>,
    sfnt_gid_to_unicode: HashMap<u16, char>,
    sfnt_gid_to_symbol_pua: HashMap<u16, u8>,
    sfnt_gid_to_other_pua: HashMap<u16, char>,
}

struct LazyEmbeddedFontSource {
    reader: Arc<PdfDocumentReader>,
    source: Arc<dyn ByteSource>,
    descriptor: BTreeMap<String, CosValue>,
    widths_1000: HashMap<u32, f32>,
    cid_width_ranges: Vec<(u32, u32, f32)>,
    fallback_width: f32,
    encoding_code_to_glyph_name: HashMap<u8, String>,
    encoding_char_to_code: HashMap<char, u8>,
    hydrated: OnceLock<HydratedEmbeddedFont>,
}

#[derive(Clone)]
struct LazyEmbeddedFontStore {
    inner: Arc<LazyEmbeddedFontSource>,
}

impl std::fmt::Debug for LazyEmbeddedFontStore {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("LazyEmbeddedFontStore")
            .field("hydrated", &self.inner.hydrated.get().is_some())
            .finish()
    }
}

impl LazyEmbeddedFontStore {
    #[allow(clippy::too_many_arguments)]
    fn new(
        reader: Arc<PdfDocumentReader>,
        source: Arc<dyn ByteSource>,
        descriptor: BTreeMap<String, CosValue>,
        widths_1000: HashMap<u32, f32>,
        cid_width_ranges: Vec<(u32, u32, f32)>,
        fallback_width: f32,
        encoding_code_to_glyph_name: HashMap<u8, String>,
        encoding_char_to_code: HashMap<char, u8>,
    ) -> Self {
        Self {
            inner: Arc::new(LazyEmbeddedFontSource {
                reader,
                source,
                descriptor,
                widths_1000,
                cid_width_ranges,
                fallback_width,
                encoding_code_to_glyph_name,
                encoding_char_to_code,
                hydrated: OnceLock::new(),
            }),
        }
    }

    fn get_or_load(&self) -> &HydratedEmbeddedFont {
        self.inner.hydrated.get_or_init(|| {
            let pdf = self.inner.reader.pdf_slice(self.inner.source.as_slice());
            hydrate_embedded_font_program(
                &self.inner.descriptor,
                &self.inner.reader,
                pdf,
                &self.inner.widths_1000,
                &self.inner.cid_width_ranges,
                self.inner.fallback_width,
                &self.inner.encoding_code_to_glyph_name,
                &self.inner.encoding_char_to_code,
            )
        })
    }

    #[cfg(test)]
    fn is_hydrated(&self) -> bool {
        self.inner.hydrated.get().is_some()
    }
}

struct ExtractedSfntTables {
    cff_cid_to_gid: HashMap<u32, u16>,
    cff_char_to_gid: HashMap<char, u16>,
    gid_to_glyph_name: HashMap<u16, String>,
    sfnt_gid_to_unicode: HashMap<u16, char>,
    sfnt_gid_to_symbol_pua: HashMap<u16, u8>,
    sfnt_gid_to_other_pua: HashMap<u16, char>,
    post_glyph_name_to_gid: HashMap<String, u16>,
}

#[allow(clippy::too_many_arguments)]
fn wrap_bare_cff_and_extract_tables(
    embedded_ttf: &mut Option<Arc<[u8]>>,
    sfnt_cache: &mut Option<Arc<CachedSfntFace>>,
    is_bare_cff: bool,
    widths_1000: &HashMap<u32, f32>,
    cid_width_ranges: &[(u32, u32, f32)],
    fallback_width: f32,
    encoding_code_to_glyph_name: &HashMap<u8, String>,
    encoding_char_to_code: &HashMap<char, u8>,
) -> ExtractedSfntTables {
    let mut cff_cid_to_gid = HashMap::new();
    let mut cff_char_to_gid = HashMap::new();
    if is_bare_cff {
        let wrapped_opt = embedded_ttf.as_deref().and_then(|raw_program| {
            wrap_bare_cff_as_sfnt(
                raw_program,
                widths_1000,
                cid_width_ranges,
                fallback_width,
                encoding_code_to_glyph_name,
                encoding_char_to_code,
            )
        });
        if let Some(wrapped) = wrapped_opt {
            let wrapped_arc: Arc<[u8]> = Arc::from(wrapped.sfnt_bytes);
            if let Some(cache) = CachedSfntFace::from_bytes(Arc::clone(&wrapped_arc)) {
                cff_cid_to_gid = wrapped.cid_to_gid;
                cff_char_to_gid = wrapped.char_to_gid;
                *embedded_ttf = Some(wrapped_arc);
                *sfnt_cache = Some(Arc::new(cache));
            }
        }
    }
    let mut gid_to_glyph_name = HashMap::new();
    let mut sfnt_gid_to_unicode = HashMap::new();
    let mut sfnt_gid_to_symbol_pua = HashMap::new();
    let mut sfnt_gid_to_other_pua = HashMap::new();
    let post_glyph_name_to_gid = sfnt_cache
        .as_deref()
        .and_then(CachedSfntFace::ttf_face)
        .map(|face| {
            extract_sfnt_glyph_tables(
                face,
                &mut cff_cid_to_gid,
                &mut cff_char_to_gid,
                &mut gid_to_glyph_name,
                &mut sfnt_gid_to_unicode,
                &mut sfnt_gid_to_symbol_pua,
                &mut sfnt_gid_to_other_pua,
            )
        })
        .unwrap_or_default();
    ExtractedSfntTables {
        cff_cid_to_gid,
        cff_char_to_gid,
        gid_to_glyph_name,
        sfnt_gid_to_unicode,
        sfnt_gid_to_symbol_pua,
        sfnt_gid_to_other_pua,
        post_glyph_name_to_gid,
    }
}

#[allow(clippy::too_many_arguments)]
fn hydrate_embedded_font_program(
    descriptor: &BTreeMap<String, CosValue>,
    reader: &PdfDocumentReader,
    pdf: &[u8],
    widths_1000: &HashMap<u32, f32>,
    cid_width_ranges: &[(u32, u32, f32)],
    fallback_width: f32,
    encoding_code_to_glyph_name: &HashMap<u8, String>,
    encoding_char_to_code: &HashMap<char, u8>,
) -> HydratedEmbeddedFont {
    let has_font_file1 = descriptor.contains_key("FontFile");
    let has_font_file2 = descriptor.contains_key("FontFile2");
    let has_font_file3 = descriptor.contains_key("FontFile3");
    let mut embedded_ttf = extract_embedded_font_program(descriptor, reader, pdf);
    let embedded_type1 = (has_font_file1 && !has_font_file2 && !has_font_file3)
        .then_some(embedded_ttf.as_deref())
        .flatten()
        .and_then(parse_type1_program)
        .map(Arc::new);
    let mut sfnt_cache = embedded_ttf
        .as_ref()
        .and_then(|b| CachedSfntFace::from_bytes(Arc::clone(b)))
        .map(Arc::new);
    let is_bare_cff = sfnt_cache.is_none()
        && embedded_ttf
            .as_deref()
            .is_some_and(|raw| rustybuzz::ttf_parser::cff::Table::parse(raw).is_some());
    let extracted = wrap_bare_cff_and_extract_tables(
        &mut embedded_ttf,
        &mut sfnt_cache,
        is_bare_cff,
        widths_1000,
        cid_width_ranges,
        fallback_width,
        encoding_code_to_glyph_name,
        encoding_char_to_code,
    );
    HydratedEmbeddedFont {
        embedded_ttf,
        sfnt_cache,
        embedded_type1,
        cff_cid_to_gid: extracted.cff_cid_to_gid,
        cff_char_to_gid: extracted.cff_char_to_gid,
        post_glyph_name_to_gid: extracted.post_glyph_name_to_gid,
        gid_to_glyph_name: extracted.gid_to_glyph_name,
        sfnt_gid_to_unicode: extracted.sfnt_gid_to_unicode,
        sfnt_gid_to_symbol_pua: extracted.sfnt_gid_to_symbol_pua,
        sfnt_gid_to_other_pua: extracted.sfnt_gid_to_other_pua,
    }
}

#[derive(Default, Clone, Copy)]
struct FastHasher(u64);

impl std::hash::Hasher for FastHasher {
    #[inline]
    fn finish(&self) -> u64 {
        self.0
    }

    #[inline]
    fn write(&mut self, bytes: &[u8]) {
        const K: u64 = 0x517c_c1b7_2722_0a95;
        let mut hash = self.0;
        let (chunks, remainder) = bytes.as_chunks::<8>();
        for &chunk in chunks {
            let word = u64::from_ne_bytes(chunk);
            hash = (hash.rotate_left(5) ^ word).wrapping_mul(K);
        }
        for &b in remainder {
            hash = (hash.rotate_left(5) ^ u64::from(b)).wrapping_mul(K);
        }
        self.0 = hash;
    }

    #[inline]
    fn write_u8(&mut self, i: u8) {
        const K: u64 = 0x517c_c1b7_2722_0a95;
        self.0 = (self.0.rotate_left(5) ^ u64::from(i)).wrapping_mul(K);
    }

    #[inline]
    fn write_u32(&mut self, i: u32) {
        const K: u64 = 0x517c_c1b7_2722_0a95;
        self.0 = (self.0.rotate_left(5) ^ u64::from(i)).wrapping_mul(K);
    }

    #[inline]
    fn write_i32(&mut self, i: i32) {
        self.write_u32(i as u32);
    }

    #[inline]
    fn write_u64(&mut self, i: u64) {
        const K: u64 = 0x517c_c1b7_2722_0a95;
        self.0 = (self.0.rotate_left(5) ^ i).wrapping_mul(K);
    }

    #[inline]
    fn write_usize(&mut self, i: usize) {
        self.write_u64(i as u64);
    }
}

type FastBuildHasher = std::hash::BuildHasherDefault<FastHasher>;
type FastHashMap<K, V> = HashMap<K, V, FastBuildHasher>;

type UnicodeCmapMatchMap = FastHashMap<(Option<u32>, char), bool>;
type UnicodeCmapMatchCache = Arc<RwLock<UnicodeCmapMatchMap>>;

/// Run-scoped read guard over `PdfFontHandle::unicode_cmap_match_cache`, acquiring a write lock
/// only on cache misses.
pub(crate) struct UnicodeCmapMatchLookup<'a> {
    handle: &'a PdfFontHandle,
    sfnt_cache: &'a CachedSfntFace,
    read_guard: Option<std::sync::RwLockReadGuard<'a, UnicodeCmapMatchMap>>,
}

impl<'a> UnicodeCmapMatchLookup<'a> {
    #[inline]
    pub(crate) fn matches(&mut self, raw_code: Option<u32>, ch: char) -> bool {
        let key = (raw_code, ch);
        if let Some(guard) = self.read_guard.as_ref()
            && let Some(&matched) = guard.get(&key)
        {
            return matched;
        }
        self.read_guard = None;
        let matched = self
            .handle
            .compute_unicode_cmap_match(self.sfnt_cache, raw_code, ch);
        if let Ok(mut guard) = self.handle.unicode_cmap_match_cache.write() {
            guard.insert(key, matched);
        }
        self.read_guard = self.handle.unicode_cmap_match_cache.read().ok();
        matched
    }
}

#[derive(Debug, Clone)]
struct ResolvedStreamGlyph {
    unicode: GlyphText,
    pdf_width_1000: f32,
    visual_width_1000: f32,
    is_placeholder: bool,
}

#[derive(Debug, Default)]
struct SimpleGlyphCache {
    slots: OnceLock<Box<[OnceLock<Option<ResolvedStreamGlyph>>; 256]>>,
}

impl Clone for SimpleGlyphCache {
    fn clone(&self) -> Self {
        Self::default()
    }
}

impl SimpleGlyphCache {
    fn new() -> Self {
        Self::default()
    }

    #[inline]
    fn slots(&self) -> &[OnceLock<Option<ResolvedStreamGlyph>>; 256] {
        self.slots.get_or_init(|| {
            let slots: Vec<OnceLock<Option<ResolvedStreamGlyph>>> =
                (0..256).map(|_| OnceLock::new()).collect();
            slots
                .into_boxed_slice()
                .try_into()
                .unwrap_or_else(|_| unreachable!("exact length 256"))
        })
    }
}

const TYPE0_GLYPH_CACHE_CAP: usize = 16_384;

#[derive(Default)]
struct FastIntHasher {
    state: u64,
}

impl std::hash::Hasher for FastIntHasher {
    #[inline]
    fn finish(&self) -> u64 {
        self.state
    }

    #[inline]
    fn write(&mut self, bytes: &[u8]) {
        for &b in bytes {
            self.state = self
                .state
                .wrapping_mul(0x517cc1b727220a95)
                .wrapping_add(u64::from(b));
        }
    }

    #[inline]
    fn write_u64(&mut self, i: u64) {
        let mut x = i.wrapping_mul(0x9E37_79B9_7F4A_7C15);
        x ^= x >> 30;
        x = x.wrapping_mul(0xBF58_476D_1CE4_E5B9);
        x ^= x >> 27;
        self.state = x;
    }
}

type FastIntBuildHasher = std::hash::BuildHasherDefault<FastIntHasher>;

#[derive(Debug, Default)]
struct Type0GlyphCache {
    entries: OnceLock<RwLock<HashMap<u64, Option<ResolvedStreamGlyph>, FastIntBuildHasher>>>,
}

impl Clone for Type0GlyphCache {
    fn clone(&self) -> Self {
        Self::default()
    }
}

impl Type0GlyphCache {
    fn new() -> Self {
        Self::default()
    }

    #[inline]
    fn map(&self) -> &RwLock<HashMap<u64, Option<ResolvedStreamGlyph>, FastIntBuildHasher>> {
        self.entries
            .get_or_init(|| RwLock::new(HashMap::with_hasher(FastIntBuildHasher::default())))
    }

    #[inline]
    fn make_key(slice: &[u8], code: u32) -> Option<u64> {
        let len = slice.len();
        if (1..=4).contains(&len) {
            Some(((len as u64) << 32) | u64::from(code))
        } else {
            None
        }
    }
}

/// Per-font codec combining:
/// - Tier 1: Type0 `/W` + `/DW` + `/CIDToGIDMap`
/// - Tier 2: Simple `/Widths` + `/MissingWidth` + `/Encoding` + `/Differences`
/// - Tier 3: Embedded `/FontFile2` / `/FontFile3` / `/FontFile` `skrifa` `hmtx` metrics & outlines
/// - Tier 4: Exact Adobe Standard-14 AFM tables + bundled metric-compatible Liberation outlines
#[derive(Debug, Clone)]
pub struct PdfFontHandle {
    pub resource_name: String,
    pub base_font: String,
    pub std14: Option<Std14Font>,
    /// Cached `match_bundled_font(&base_font)` result (font identity never changes after parsing).
    pub bundled_font: Option<BundledFont>,
    pub is_subset: bool,
    pub is_type0: bool,
    pub is_type3: bool,
    pub is_symbolic: bool,
    pub is_two_byte: bool,
    pub is_bold: bool,
    pub is_italic: bool,
    pub is_serif: bool,
    pub is_mono: bool,
    pub font_weight: f32,
    pub first_char: u32,
    pub last_char: u32,
    pub missing_width_1000: Option<f32>,
    pub default_cid_width_1000: f32,
    pub widths_1000: HashMap<u32, f32>,
    pub cid_width_ranges: Vec<(u32, u32, f32)>,
    pub cid_to_gid: Option<CidToGidMap>,
    composite_encoding: Option<CompositeEncoding>,
    /// CID -> GID table parsed from a bare CFF `/FontFile3` (`/CIDFontType0C`) charset.
    pub cff_cid_to_gid: HashMap<u32, u16>,
    /// Unicode char -> GID table parsed from a bare CFF `/FontFile3` (`/Type1C`) charset.
    pub cff_char_to_gid: HashMap<char, u16>,
    /// Type 3 `/FontMatrix` mapping glyph-space coordinates to text space (ISO 32000-1 §9.6.5).
    pub type3_font_matrix: PdfMatrix,
    /// Lazy per-glyph Type 3 `/CharProcs` store and shared decoded outline/bitmap cache.
    type3_char_procs: Option<Type3CharProcStore>,
    pub encoding_code_to_char: HashMap<u8, char>,
    pub encoding_code_to_unicode: HashMap<u8, String>,
    pub encoding_char_to_code: HashMap<char, u8>,
    pub encoding_code_to_glyph_name: HashMap<u8, String>,
    pub encoding_code_to_pua: HashMap<u8, char>,
    pub(crate) encoding_base: SimpleEncodingBase,
    pub post_glyph_name_to_gid: HashMap<String, u16>,
    pub gid_to_glyph_name: HashMap<u16, String>,
    pub sfnt_gid_to_unicode: HashMap<u16, char>,
    pub sfnt_gid_to_symbol_pua: HashMap<u16, u8>,
    pub sfnt_gid_to_other_pua: HashMap<u16, char>,
    pub to_unicode: HashMap<Vec<u8>, String>,
    pub tounicode_symbol_pua: HashMap<Vec<u8>, u8>,
    pub tounicode_other_pua: HashMap<Vec<u8>, String>,
    /// Flat source-order list of `(code_len, code_u32)` recorded during `/ToUnicode` parsing
    /// so lazy `reverse_to_unicode` preserves exact CMap first-appearance order deterministically.
    tounicode_code_order: Vec<(u8, u32)>,
    /// Lazily computed canonical Unicode -> PDF character-code reverse table.
    /// Populated on first edit or outline-fallback lookup with `allow_hydrate = true`.
    reverse_to_unicode: Arc<OnceLock<HashMap<String, Vec<u8>>>>,
    /// Embedded PDF font bytes (`/FontFile2`, `/FontFile3`, or `/FontFile`) when present.
    pub embedded_ttf: Option<Arc<[u8]>>,
    embedded_sfnt_cache: Option<Arc<CachedSfntFace>>,
    embedded_type1: Option<Arc<pdfrum_type1::Type1Font>>,
    lazy_embedded: Option<LazyEmbeddedFontStore>,
    has_embedded_type1: bool,
    use_builtin_encoding: bool,
    /// True if `embedded_ttf` parses cleanly with `skrifa` (`TrueType` or `CFF/OpenType`).
    pub embedded_is_sfnt: bool,
    /// Metric-compatible bundled Liberation TTF outlines used when the font is unembedded.
    pub outline_fallback_ttf: &'static [u8],
    /// Memoized `(raw_code, ch) -> bool` results for `unicode_cmap_match_lookup`.
    unicode_cmap_match_cache: UnicodeCmapMatchCache,
    /// Cached non-hydrating 1000-em space width used by layout/clustering hot paths.
    space_width_1000: OnceLock<f32>,
    /// Lazy per-byte direct-indexed glyph cache for single-byte simple fonts (`!is_type0`).
    simple_glyph_cache: SimpleGlyphCache,
    /// Lazy bounded glyph cache for Type0 composite fonts (`is_type0`).
    type0_glyph_cache: Type0GlyphCache,
}

impl PdfFontHandle {
    /// Parses a `/Font` dictionary, optionally retaining shared `reader` and `source` handles
    /// so Type 3 `/CharProcs` streams can be resolved and decoded lazily per glyph.
    pub(crate) fn from_pdf_font_dict_with_source(
        resource_name: &str,
        font_val: &CosValue,
        reader: &PdfDocumentReader,
        pdf: &[u8],
        lazy_source: Option<(&Arc<PdfDocumentReader>, &Arc<dyn ByteSource>)>,
    ) -> Self {
        let dict = font_val.as_dict();
        let subtype = dict
            .and_then(|d| d.get("Subtype"))
            .and_then(|v| v.as_name())
            .unwrap_or("Type1");
        let is_type0 = subtype == "Type0";
        let is_type3 = subtype == "Type3";

        let mut widths_1000 = HashMap::new();
        let mut cid_width_ranges = Vec::new();
        let mut default_cid_width_1000 = 1000.0f32;
        let mut cid_to_gid: Option<CidToGidMap> = None;
        let mut is_two_byte = false;

        // Tier 1: Type0 composite font `/DescendantFonts` -> `/W`, `/DW`, `/CIDToGIDMap`
        let descendant_dict = if is_type0 {
            let enc_name = dict
                .and_then(|d| d.get("Encoding"))
                .and_then(|v| v.as_name());
            is_two_byte = matches!(enc_name, Some("Identity-H" | "Identity-V") | None)
                || enc_name
                    .map(|n| n.contains("UCS2") || n.contains("UTF16") || n.contains("-H"))
                    .unwrap_or(true);
            dict.and_then(|d| d.get("DescendantFonts"))
                .and_then(|v| reader.resolve_cow(pdf, v))
                .and_then(|arr| {
                    let first = arr.as_array()?.first()?;
                    match reader.resolve_cow(pdf, first)? {
                        Cow::Owned(v) => v.into_dict(),
                        Cow::Borrowed(v) => v.as_dict().cloned(),
                    }
                })
        } else {
            None
        };
        let encoding = dict.and_then(|d| d.get("Encoding"));
        let composite_encoding = is_type0
            .then(|| CompositeEncoding::from_font(encoding, descendant_dict.as_ref(), reader, pdf));

        // Extract `/FontDescriptor` early so Type3 fonts (which omit `/BaseFont`) inherit
        // `/FontName`, `/FontFamily`, `/FontWeight`, `/Flags`, and `/ItalicAngle`.
        let descriptor = extract_font_descriptor(dict, descendant_dict.as_ref(), reader, pdf);

        let base_font = dict
            .and_then(|d| d.get("BaseFont"))
            .and_then(|v| v.as_name())
            .map(str::to_string)
            .or_else(|| {
                descriptor
                    .as_ref()
                    .and_then(|d| d.get("FontName"))
                    .and_then(|v| v.as_name())
                    .map(str::to_string)
            })
            .or_else(|| {
                descriptor
                    .as_ref()
                    .and_then(|d| d.get("FontFamily"))
                    .and_then(|v| v.as_bytes())
                    .and_then(|b| std::str::from_utf8(b).ok())
                    .map(str::to_string)
            })
            .unwrap_or_else(|| "Helvetica".to_string());

        let is_subset = base_font.len() > 7
            && base_font.as_bytes()[6] == b'+'
            && base_font.as_bytes()[0..6]
                .iter()
                .all(|b| b.is_ascii_uppercase());

        let std14 = match_std14(&base_font);
        let bundled_font = match_bundled_font(&base_font);
        let clean_name = strip_subset_prefix(&base_font);
        let lower = clean_name.to_ascii_lowercase();
        let desc_flags = descriptor
            .as_ref()
            .and_then(|d| d.get("Flags"))
            .and_then(|v| v.as_int())
            .unwrap_or(0);
        let desc_weight = descriptor
            .as_ref()
            .and_then(|d| d.get("FontWeight"))
            .and_then(|v| v.as_f32())
            .unwrap_or(400.0);
        let desc_italic_angle = descriptor
            .as_ref()
            .and_then(|d| d.get("ItalicAngle"))
            .and_then(|v| v.as_f32())
            .unwrap_or(0.0);

        let is_bold = matches!(
            std14,
            Some(
                Std14Font::HelveticaBold
                    | Std14Font::HelveticaBoldOblique
                    | Std14Font::TimesBold
                    | Std14Font::TimesBoldItalic
                    | Std14Font::CourierBold
                    | Std14Font::CourierBoldOblique
            )
        ) || lower.contains("bold")
            || lower.contains("black")
            || lower.contains("heavy")
            || lower.contains("semibold")
            || lower.contains("demi")
            || desc_weight >= 600.0
            || (desc_flags & (1 << 18)) != 0;
        let is_italic = matches!(
            std14,
            Some(
                Std14Font::HelveticaOblique
                    | Std14Font::HelveticaBoldOblique
                    | Std14Font::TimesItalic
                    | Std14Font::TimesBoldItalic
                    | Std14Font::CourierOblique
                    | Std14Font::CourierBoldOblique
            )
        ) || is_italic_postscript_name(&base_font)
            || desc_italic_angle.abs() >= 2.0
            || (desc_flags & (1 << 6)) != 0;
        let is_mono = matches!(
            std14,
            Some(
                Std14Font::Courier
                    | Std14Font::CourierBold
                    | Std14Font::CourierOblique
                    | Std14Font::CourierBoldOblique
            )
        ) || crate::text::std14::is_monospace_font_name(&base_font)
            || (desc_flags & 1) != 0;
        let is_serif = matches!(
            std14,
            Some(
                Std14Font::TimesRoman
                    | Std14Font::TimesBold
                    | Std14Font::TimesItalic
                    | Std14Font::TimesBoldItalic
            )
        ) || (!is_mono
            && !lower.contains("sans")
            && (lower.contains("serif")
                || lower.contains("times")
                || lower.contains("georgia")
                || lower.contains("cambria")
                || lower.contains("garamond")
                || lower.contains("palatino")
                || lower.contains("minion")
                || (desc_flags & 2) != 0));

        let first_char = dict
            .and_then(|d| d.get("FirstChar"))
            .and_then(|v| v.as_int())
            .unwrap_or(0)
            .max(0) as u32;
        let last_char = dict
            .and_then(|d| d.get("LastChar"))
            .and_then(|v| v.as_int())
            .unwrap_or(255)
            .max(0) as u32;

        if let Some(ref desc) = descendant_dict {
            if let Some(dw) = desc.get("DW").and_then(|v| v.as_f32()) {
                default_cid_width_1000 = dw;
            }
            if let Some(w_val) = desc.get("W").and_then(|v| reader.resolve_cow(pdf, v))
                && let Some(arr) = w_val.as_array()
            {
                parse_type0_w_array(arr, reader, pdf, &mut widths_1000, &mut cid_width_ranges);
            }
            if let Some(c2g_val) = desc.get("CIDToGIDMap") {
                if let Some(name) = c2g_val.as_name() {
                    if name == "Identity" {
                        cid_to_gid = Some(CidToGidMap::Identity);
                    }
                } else if let Some(stream_obj) = reader.resolve_cow(pdf, c2g_val)
                    && let Ok(raw) = reader.decode_stream(pdf, &stream_obj)
                {
                    let table: Vec<u16> = raw
                        .as_chunks::<2>()
                        .0
                        .iter()
                        .map(|&c| u16::from_be_bytes(c))
                        .collect();
                    cid_to_gid = Some(CidToGidMap::Table(table));
                }
            } else {
                // Default for Identity-H CIDFontType2 when omitted
                cid_to_gid = Some(CidToGidMap::Identity);
            }
        }

        let font_weight = if desc_weight > 0.0 && (desc_weight - 400.0).abs() > 1.0 {
            desc_weight
        } else if is_bold {
            700.0
        } else {
            400.0
        };

        // Type3 `/FontMatrix` (defaulting to standard 0.001-em scale) and `/CharProcs` vector outlines.
        // Type3 `/Widths` are expressed in glyph space defined by `/FontMatrix` (e.g. `1/2048` for
        // Chrome/Skia PDFs), whereas ISO 32000-1 `TJ` and our shaper work in 1000-em text space.
        let type3_font_matrix = if is_type3 {
            dict.and_then(|d| d.get("FontMatrix"))
                .and_then(|v| reader.resolve_cow(pdf, v))
                .and_then(|v| {
                    let a = v.as_array()?;
                    if a.len() < 6 {
                        return None;
                    }
                    Some(PdfMatrix {
                        a: a[0].as_f32().unwrap_or(0.001),
                        b: a[1].as_f32().unwrap_or(0.0),
                        c: a[2].as_f32().unwrap_or(0.0),
                        d: a[3].as_f32().unwrap_or(0.001),
                        e: a[4].as_f32().unwrap_or(0.0),
                        f: a[5].as_f32().unwrap_or(0.0),
                    })
                })
                .unwrap_or(PdfMatrix {
                    a: 0.001,
                    b: 0.0,
                    c: 0.0,
                    d: 0.001,
                    e: 0.0,
                    f: 0.0,
                })
        } else {
            PdfMatrix {
                a: 0.001,
                b: 0.0,
                c: 0.0,
                d: 0.001,
                e: 0.0,
                f: 0.0,
            }
        };
        let type3_width_scale = if is_type3 {
            let ax = type3_font_matrix.a.abs();
            if ax > 1e-7 { ax * 1000.0 } else { 1.0 }
        } else {
            1.0
        };
        let type3_char_procs = if is_type3 {
            dict.and_then(|d| d.get("CharProcs"))
                .and_then(|v| reader.resolve_cow(pdf, v))
                .and_then(|cp_val| {
                    if cp_val.as_dict().is_none_or(BTreeMap::is_empty) {
                        return None;
                    }
                    if let Some((shared_reader, shared_source)) = lazy_source {
                        let cp_dict = match cp_val {
                            Cow::Owned(v) => v.into_dict()?,
                            Cow::Borrowed(v) => v.as_dict()?.clone(),
                        };
                        Some(Type3CharProcStore::lazy(
                            Arc::clone(shared_reader),
                            Arc::clone(shared_source),
                            cp_dict,
                        ))
                    } else {
                        let cp_dict = cp_val.as_dict()?;
                        let mut parsed = HashMap::new();
                        for (gname, proc_ref) in cp_dict {
                            if let Some(proc_obj) = reader.resolve_cow(pdf, proc_ref)
                                && let Ok(proc_bytes) = reader.decode_stream_with_budget(
                                    pdf,
                                    &proc_obj,
                                    MAX_TYPE3_CHARPROC_BYTES,
                                )
                            {
                                let proc = parse_type3_char_proc(&proc_bytes);
                                if !matches!(proc, ParsedType3Proc::Empty) {
                                    parsed.insert(gname.clone(), proc);
                                }
                            }
                        }
                        Some(Type3CharProcStore::eager(parsed))
                    }
                })
        } else {
            None
        };

        // Tier 2: Simple / Type3 font `/Widths`
        if !is_type0
            && let Some(w_val) = dict
                .and_then(|d| d.get("Widths"))
                .and_then(|v| reader.resolve_cow(pdf, v))
            && let Some(arr) = w_val.as_array()
        {
            for (i, item) in arr.iter().enumerate() {
                if let Some(w) = item.as_f32() {
                    widths_1000.insert(first_char + i as u32, w * type3_width_scale);
                }
            }
        }

        let missing_width_1000 = descriptor
            .as_ref()
            .and_then(|d| d.get("MissingWidth"))
            .and_then(|v| v.as_f32())
            .filter(|&w| w > 0.0);
        // Parse `/ToUnicode` CMap (keeping valid mappings & PUA/symbol buckets separated from invalid controls)
        let mut to_unicode = HashMap::new();
        let mut tounicode_symbol_pua = HashMap::new();
        let mut tounicode_other_pua = HashMap::new();
        let mut tounicode_code_order = Vec::new();
        if let Some(cmap_ref) = dict.and_then(|d| d.get("ToUnicode"))
            && let Some(cmap_obj) = reader.resolve_cow(pdf, cmap_ref)
            && let Ok(cmap_bytes) = reader.decode_stream(pdf, &cmap_obj)
        {
            parse_tounicode_cmap(
                &cmap_bytes,
                &mut to_unicode,
                &mut tounicode_symbol_pua,
                &mut tounicode_other_pua,
                &mut tounicode_code_order,
            );
        }

        let has_font_file2 = descriptor
            .as_ref()
            .is_some_and(|d| d.contains_key("FontFile2"));
        let has_font_file3 = descriptor
            .as_ref()
            .is_some_and(|d| d.contains_key("FontFile3"));
        let has_font_file1 = descriptor
            .as_ref()
            .is_some_and(|d| d.contains_key("FontFile"));
        let has_embedded_program = has_font_file2 || has_font_file3 || has_font_file1;
        let resolved_encoding = encoding.and_then(|value| reader.resolve_cow(pdf, value));
        let encoding_omits_base = resolved_encoding.as_deref().is_none_or(|value| {
            value
                .as_dict()
                .is_some_and(|dict| !dict.contains_key("BaseEncoding"))
        });
        let needs_eager_builtin_encoding = !is_type0
            && !is_type3
            && (has_font_file1 || has_font_file3)
            && encoding_omits_base
            && to_unicode.is_empty();
        let can_defer_embedded =
            lazy_source.is_some() && has_embedded_program && !needs_eager_builtin_encoding;

        let mut cff_cid_to_gid = HashMap::new();
        let mut cff_char_to_gid = HashMap::new();
        let mut embedded_ttf: Option<Arc<[u8]>> = None;
        let mut embedded_sfnt_cache: Option<Arc<CachedSfntFace>> = None;
        let mut embedded_type1: Option<Arc<pdfrum_type1::Type1Font>> = None;
        let mut lazy_embedded: Option<LazyEmbeddedFontStore> = None;
        let mut is_bare_cff = false;
        let use_builtin_encoding;
        let has_embedded_type1;

        if can_defer_embedded {
            use_builtin_encoding =
                !is_type0 && !is_type3 && (has_font_file1 || has_font_file3) && encoding_omits_base;
            has_embedded_type1 = has_font_file1 && !has_font_file2 && !has_font_file3;
        } else {
            embedded_ttf = descriptor
                .as_ref()
                .and_then(|d| extract_embedded_font_program(d, reader, pdf));
            embedded_type1 = (has_font_file1 && !has_font_file2 && !has_font_file3)
                .then_some(embedded_ttf.as_deref())
                .flatten()
                .and_then(parse_type1_program)
                .map(Arc::new);
            has_embedded_type1 = embedded_type1.is_some();
            embedded_sfnt_cache = embedded_ttf
                .as_ref()
                .and_then(|b| CachedSfntFace::from_bytes(Arc::clone(b)))
                .map(Arc::new);
            is_bare_cff = embedded_sfnt_cache.is_none()
                && embedded_ttf
                    .as_deref()
                    .is_some_and(|raw| rustybuzz::ttf_parser::cff::Table::parse(raw).is_some());
            let has_cff_encoding = is_bare_cff
                || embedded_sfnt_cache
                    .as_deref()
                    .and_then(CachedSfntFace::ttf_face)
                    .is_some_and(|face| face.tables().cff.is_some());
            use_builtin_encoding = !is_type0
                && !is_type3
                && (embedded_type1.is_some() || has_cff_encoding)
                && encoding_omits_base;
        }

        // Parse `/Encoding` + `/Differences` for Simple/Type3 fonts BEFORE wrapping bare CFF so
        // non-CID CFF fonts can populate `hmtx` directly from PDF `/Widths` + `/Encoding`.
        let is_symbolic = (desc_flags & 4) != 0;
        let (
            encoding_code_to_char,
            encoding_code_to_unicode,
            encoding_char_to_code,
            encoding_code_to_glyph_name,
            encoding_code_to_pua,
            encoding_base,
        ) = if !is_type0 {
            parse_simple_encoding(
                resolved_encoding.as_deref(),
                std14,
                is_type3,
                is_symbolic,
                use_builtin_encoding,
                &to_unicode,
                reader,
                pdf,
            )
        } else {
            (
                HashMap::new(),
                HashMap::new(),
                HashMap::new(),
                HashMap::new(),
                HashMap::new(),
                SimpleEncodingBase::CustomOnly,
            )
        };

        let mut gid_to_glyph_name = HashMap::new();
        let mut sfnt_gid_to_unicode = HashMap::new();
        let mut sfnt_gid_to_symbol_pua = HashMap::new();
        let mut sfnt_gid_to_other_pua = HashMap::new();
        let (embedded_is_sfnt, post_glyph_name_to_gid) = if can_defer_embedded {
            if let (Some((shared_reader, shared_source)), Some(desc_dict)) =
                (lazy_source, descriptor)
            {
                let fallback_width = if is_type0 {
                    default_cid_width_1000
                } else {
                    missing_width_1000.unwrap_or(default_cid_width_1000)
                };
                lazy_embedded = Some(LazyEmbeddedFontStore::new(
                    Arc::clone(shared_reader),
                    Arc::clone(shared_source),
                    desc_dict,
                    widths_1000.clone(),
                    cid_width_ranges.clone(),
                    fallback_width,
                    encoding_code_to_glyph_name.clone(),
                    encoding_char_to_code.clone(),
                ));
                embedded_ttf = Some(lazy_embedded_sentinel());
            }
            (has_font_file2 || has_font_file3, HashMap::new())
        } else {
            // Bare CFF streams (`/FontFile3` `/Subtype /CIDFontType0C` or `/Type1C`) must be wrapped
            // inside a minimal `OTTO` OpenType SFNT container so `skrifa` can draw exact vector outlines.
            let fallback_width = if is_type0 {
                default_cid_width_1000
            } else {
                missing_width_1000.unwrap_or(default_cid_width_1000)
            };
            let extracted = wrap_bare_cff_and_extract_tables(
                &mut embedded_ttf,
                &mut embedded_sfnt_cache,
                is_bare_cff,
                &widths_1000,
                &cid_width_ranges,
                fallback_width,
                &encoding_code_to_glyph_name,
                &encoding_char_to_code,
            );
            cff_cid_to_gid = extracted.cff_cid_to_gid;
            cff_char_to_gid = extracted.cff_char_to_gid;
            gid_to_glyph_name = extracted.gid_to_glyph_name;
            sfnt_gid_to_unicode = extracted.sfnt_gid_to_unicode;
            sfnt_gid_to_symbol_pua = extracted.sfnt_gid_to_symbol_pua;
            sfnt_gid_to_other_pua = extracted.sfnt_gid_to_other_pua;
            (
                embedded_sfnt_cache.is_some(),
                extracted.post_glyph_name_to_gid,
            )
        };
        let outline_fallback_ttf = match bundled_font {
            Some(
                bf @ (BundledFont::InterRegular
                | BundledFont::InterBold
                | BundledFont::InterItalic
                | BundledFont::InterBoldItalic
                | BundledFont::NotoSansRegular
                | BundledFont::NotoSansBold),
            ) => bundled_font_ttf_bytes(bundled_with_style(bf, is_bold, is_italic)),
            _ => bundled_outline_ttf(std14, is_serif, is_mono, is_bold, is_italic),
        };

        Self {
            resource_name: resource_name.to_string(),
            base_font,
            std14,
            bundled_font,
            is_subset,
            is_type0,
            is_type3,
            is_symbolic,
            is_two_byte,
            is_bold,
            is_italic,
            is_serif,
            is_mono,
            font_weight,
            first_char,
            last_char,
            missing_width_1000,
            default_cid_width_1000,
            widths_1000,
            cid_width_ranges,
            cid_to_gid,
            composite_encoding,
            cff_cid_to_gid,
            cff_char_to_gid,
            type3_font_matrix,
            type3_char_procs,
            encoding_code_to_char,
            encoding_code_to_unicode,
            encoding_char_to_code,
            encoding_code_to_glyph_name,
            encoding_code_to_pua,
            encoding_base,
            post_glyph_name_to_gid,
            gid_to_glyph_name,
            sfnt_gid_to_unicode,
            sfnt_gid_to_symbol_pua,
            sfnt_gid_to_other_pua,
            to_unicode,
            tounicode_symbol_pua,
            tounicode_other_pua,
            tounicode_code_order,
            reverse_to_unicode: Arc::new(OnceLock::new()),
            embedded_ttf,
            embedded_sfnt_cache,
            embedded_type1,
            lazy_embedded,
            has_embedded_type1,
            use_builtin_encoding,
            embedded_is_sfnt,
            outline_fallback_ttf,
            unicode_cmap_match_cache: Arc::new(RwLock::new(FastHashMap::default())),
            space_width_1000: OnceLock::new(),
            simple_glyph_cache: SimpleGlyphCache::new(),
            type0_glyph_cache: Type0GlyphCache::new(),
        }
    }

    fn width_key(&self, code: u32) -> u32 {
        self.composite_encoding
            .as_ref()
            .map_or(code, |encoding| encoding.cid(code))
    }

    fn is_lazy_unmodified(&self) -> bool {
        self.lazy_embedded.is_some()
            && self
                .embedded_ttf
                .as_ref()
                .is_some_and(|arc| Arc::ptr_eq(arc, &lazy_embedded_sentinel()))
    }

    fn hydrated_embedded(&self) -> Option<&HydratedEmbeddedFont> {
        if !self.is_lazy_unmodified() {
            return None;
        }
        self.lazy_embedded
            .as_ref()
            .map(LazyEmbeddedFontStore::get_or_load)
    }

    #[cfg(test)]
    pub(crate) fn is_embedded_font_hydrated(&self) -> bool {
        if let Some(store) = self.lazy_embedded.as_ref() {
            store.is_hydrated()
        } else {
            self.embedded_ttf.is_some()
        }
    }

    /// Returns the embedded font program bytes, hydrating lazily on demand when deferred.
    pub fn embedded_font_bytes(&self) -> Option<Arc<[u8]>> {
        if let Some(hydrated) = self.hydrated_embedded() {
            return hydrated.embedded_ttf.clone();
        }
        self.embedded_ttf.clone()
    }

    pub(crate) fn cff_cid_to_gid_map(&self) -> &HashMap<u32, u16> {
        if let Some(h) = self.hydrated_embedded() {
            &h.cff_cid_to_gid
        } else {
            &self.cff_cid_to_gid
        }
    }

    pub(crate) fn cff_char_to_gid_map(&self) -> &HashMap<char, u16> {
        if let Some(h) = self.hydrated_embedded() {
            &h.cff_char_to_gid
        } else {
            &self.cff_char_to_gid
        }
    }

    fn post_glyph_name_to_gid_map(&self) -> &HashMap<String, u16> {
        if let Some(h) = self.hydrated_embedded() {
            &h.post_glyph_name_to_gid
        } else {
            &self.post_glyph_name_to_gid
        }
    }

    fn gid_to_glyph_name_map(&self) -> &HashMap<u16, String> {
        if let Some(h) = self.hydrated_embedded() {
            &h.gid_to_glyph_name
        } else {
            &self.gid_to_glyph_name
        }
    }

    fn sfnt_gid_to_unicode_map(&self) -> &HashMap<u16, char> {
        if let Some(h) = self.hydrated_embedded() {
            &h.sfnt_gid_to_unicode
        } else {
            &self.sfnt_gid_to_unicode
        }
    }

    fn sfnt_gid_to_symbol_pua_map(&self) -> &HashMap<u16, u8> {
        if let Some(h) = self.hydrated_embedded() {
            &h.sfnt_gid_to_symbol_pua
        } else {
            &self.sfnt_gid_to_symbol_pua
        }
    }

    fn sfnt_gid_to_other_pua_map(&self) -> &HashMap<u16, char> {
        if let Some(h) = self.hydrated_embedded() {
            &h.sfnt_gid_to_other_pua
        } else {
            &self.sfnt_gid_to_other_pua
        }
    }

    fn embedded_type1_ref(&self) -> Option<&pdfrum_type1::Type1Font> {
        if !self.has_embedded_type1 {
            return None;
        }
        if let Some(ref t1) = self.embedded_type1 {
            return Some(t1.as_ref());
        }
        self.hydrated_embedded()
            .and_then(|h| h.embedded_type1.as_deref())
    }

    fn embedded_type1_if_loaded(&self) -> Option<&pdfrum_type1::Type1Font> {
        if !self.has_embedded_type1 {
            return None;
        }
        if let Some(ref t1) = self.embedded_type1 {
            return Some(t1.as_ref());
        }
        self.lazy_embedded
            .as_ref()
            .and_then(|store| store.inner.hydrated.get())
            .and_then(|h| h.embedded_type1.as_deref())
    }

    fn embedded_type1_gid_in_font(
        &self,
        font: &pdfrum_type1::Type1Font,
        code: u32,
    ) -> Option<pdfrum_type1::Gid> {
        let byte = u8::try_from(code).ok()?;
        if let Some(name) = self.encoding_code_to_glyph_name.get(&byte) {
            return font.name_to_gid(name);
        }
        if self.use_builtin_encoding {
            return font.code_to_gid(byte);
        }
        let name = self.encoding_base.glyph_name(byte)?;
        font.name_to_gid(name)
    }

    fn embedded_type1_gid(&self, code: u32) -> Option<pdfrum_type1::Gid> {
        let font = self.embedded_type1_ref()?;
        self.embedded_type1_gid_in_font(font, code)
    }

    fn embedded_type1_name(&self, code: u32) -> Option<&str> {
        self.embedded_type1_ref()?
            .glyph_name(self.embedded_type1_gid(code)?)
    }

    fn embedded_type1_has_outline(&self, code: u32) -> bool {
        self.embedded_type1_ref()
            .zip(self.embedded_type1_gid(code))
            .and_then(|(font, gid)| font.glyph_bounds(gid))
            .is_some_and(|bounds| bounds.width() > 0.0 && bounds.height() > 0.0)
    }

    fn embedded_type1_width(&self, code: u32) -> Option<f32> {
        let font = self.embedded_type1_ref()?;
        let (_, advance) = font.outline(self.embedded_type1_gid_in_font(font, code)?)?;
        let width = advance * font.font_matrix().as_coeffs()[0] as f32 * 1000.0;
        width.is_finite().then_some(width)
    }

    fn embedded_type1_width_if_loaded(&self, code: u32) -> Option<f32> {
        let font = self.embedded_type1_if_loaded()?;
        let (_, advance) = font.outline(self.embedded_type1_gid_in_font(font, code)?)?;
        let width = advance * font.font_matrix().as_coeffs()[0] as f32 * 1000.0;
        width.is_finite().then_some(width)
    }

    fn cached_sfnt(&self) -> Option<&CachedSfntFace> {
        if !self.embedded_is_sfnt {
            return None;
        }
        if let Some(hydrated) = self.hydrated_embedded() {
            return hydrated.sfnt_cache.as_deref();
        }
        let cache = self.embedded_sfnt_cache.as_deref()?;
        let embedded = self.embedded_ttf.as_ref()?;
        // `embedded_ttf` is public: callers may replace it after construction. Only use the
        // parsed cache while it is still backed by the exact same allocation.
        if !cache.shares_bytes(embedded) {
            return None;
        }
        Some(cache)
    }

    fn cached_sfnt_if_loaded(&self) -> Option<&CachedSfntFace> {
        if !self.embedded_is_sfnt {
            return None;
        }
        if self.is_lazy_unmodified() {
            return self
                .lazy_embedded
                .as_ref()
                .and_then(|store| store.inner.hydrated.get())
                .and_then(|h| h.sfnt_cache.as_deref());
        }
        let cache = self.embedded_sfnt_cache.as_deref()?;
        let embedded = self.embedded_ttf.as_ref()?;
        if !cache.shares_bytes(embedded) {
            return None;
        }
        Some(cache)
    }

    /// Returns the parsed cache only when it describes the caller-supplied `FontRef`.
    ///
    /// Public helpers such as `resolve_gid` accept a caller-provided font; their cached
    /// outlines/`ttf_parser` views must never be mixed with a different font's data.
    fn cached_sfnt_for_font(&self, font: &FontRef<'_>) -> Option<&CachedSfntFace> {
        self.cached_sfnt().filter(|cache| cache.matches_font(font))
    }

    pub(crate) fn cached_skrifa_font(&self) -> Option<&FontRef<'_>> {
        self.cached_sfnt().map(CachedSfntFace::skrifa_font)
    }

    pub(crate) fn cached_ttf_face(&self) -> Option<&rustybuzz::ttf_parser::Face<'_>> {
        self.cached_sfnt().and_then(CachedSfntFace::ttf_face)
    }

    pub(crate) fn cached_rustybuzz_face(&self) -> Option<&rustybuzz::Face<'_>> {
        self.cached_sfnt().and_then(CachedSfntFace::rustybuzz_face)
    }

    fn has_type3_char_procs(&self) -> bool {
        self.type3_char_procs
            .as_ref()
            .is_some_and(|store| !store.is_empty())
    }

    fn has_type3_char_proc_entry(&self, glyph_name: &str) -> bool {
        self.type3_char_procs
            .as_ref()
            .is_some_and(|store| store.contains_entry(glyph_name))
    }

    fn type3_char_proc(&self, glyph_name: &str) -> Option<ParsedType3Proc> {
        self.type3_char_procs.as_ref()?.get_or_decode(glyph_name)
    }

    #[cfg(test)]
    pub(crate) fn type3_entry_count(&self) -> usize {
        self.type3_char_procs
            .as_ref()
            .map_or(0, Type3CharProcStore::entry_count)
    }

    #[cfg(test)]
    pub(crate) fn type3_decoded_glyph_count(&self) -> usize {
        self.type3_char_procs
            .as_ref()
            .map_or(0, Type3CharProcStore::decoded_count)
    }

    #[cfg(test)]
    pub(crate) fn is_type3_glyph_cached(&self, glyph_name: &str) -> bool {
        self.type3_char_procs
            .as_ref()
            .is_some_and(|store| store.is_cached(glyph_name))
    }

    fn builtin_code_for_char(&self, ch: char) -> Option<u8> {
        if !self.use_builtin_encoding {
            return None;
        }
        if self.has_embedded_type1 {
            return (0..=u8::MAX).find(|&code| {
                self.embedded_type1_name(u32::from(code))
                    .and_then(glyph_name_to_char)
                    == Some(ch)
            });
        }
        let face = self.cached_ttf_face()?;
        let table = face.tables().cff?;
        (0..=u8::MAX).find(|code| {
            !self.encoding_code_to_glyph_name.contains_key(code)
                && table
                    .glyph_index(*code)
                    .and_then(|gid| table.glyph_name(gid))
                    .and_then(glyph_name_to_char)
                    == Some(ch)
        })
    }

    fn builtin_code_for_char_if_loaded(&self, ch: char) -> Option<u8> {
        if !self.use_builtin_encoding {
            return None;
        }
        if self.has_embedded_type1 {
            let font = self.embedded_type1_if_loaded()?;
            return (0..=u8::MAX).find(|&code| {
                self.embedded_type1_gid_in_font(font, u32::from(code))
                    .and_then(|gid| font.glyph_name(gid))
                    .and_then(glyph_name_to_char)
                    == Some(ch)
            });
        }
        let face = self.cached_sfnt_if_loaded()?.ttf_face()?;
        let table = face.tables().cff?;
        (0..=u8::MAX).find(|code| {
            !self.encoding_code_to_glyph_name.contains_key(code)
                && table
                    .glyph_index(*code)
                    .and_then(|gid| table.glyph_name(gid))
                    .and_then(glyph_name_to_char)
                    == Some(ch)
        })
    }

    /// Returns the active SFNT font bytes (`skrifa` / `rustybuzz` compatible):
    /// embedded `/FontFile2`/`/FontFile3` when present and valid, else bundled Liberation outlines.
    pub fn active_sfnt_bytes(&self) -> &[u8] {
        if self.embedded_is_sfnt {
            if let Some(hydrated) = self.hydrated_embedded() {
                if let Some(ref b) = hydrated.embedded_ttf {
                    return b.as_ref();
                }
                return self.outline_fallback_ttf;
            }
            if let Some(ref b) = self.embedded_ttf {
                return b.as_ref();
            }
        }
        self.outline_fallback_ttf
    }

    /// Streams decoded character-code units from raw PDF `Tj`/`TJ` string bytes directly
    /// to `f` without allocating temporary vectors or per-glyph heap buffers.
    pub(crate) fn for_each_decoded_stream_unit<'a, F>(&self, raw: &'a [u8], mut f: F)
    where
        F: FnMut(StreamDecodedUnit<'a>),
    {
        if !self.is_type0 {
            let slots = self.simple_glyph_cache.slots();
            for (i, &b) in raw.iter().enumerate() {
                let slice = &raw[i..i + 1];
                let code = u32::from(b);
                let resolved =
                    slots[usize::from(b)].get_or_init(|| self.resolve_stream_glyph(slice, code));
                if let Some(glyph) = resolved {
                    f(StreamDecodedUnit {
                        raw_bytes: slice,
                        raw_code: code,
                        unicode: glyph.unicode.clone(),
                        pdf_width_1000: glyph.pdf_width_1000,
                        visual_width_1000: glyph.visual_width_1000,
                        is_placeholder: glyph.is_placeholder,
                    });
                }
            }
            return;
        }

        let cache_lock = self.type0_glyph_cache.map();
        let mut read_guard = Some(cache_lock.read().unwrap_or_else(|e| e.into_inner()));
        let mut i = 0;
        while i < raw.len() {
            let mut end = i;
            if let Some(composite) = self.composite_encoding.as_ref() {
                composite.advance(raw, &mut end);
            }
            if end <= i {
                end = if self.is_two_byte && i + 2 <= raw.len() {
                    i + 2
                } else {
                    (i + 1).min(raw.len())
                };
            }
            let slice = &raw[i..end];
            i += slice.len();
            let code = bytes_to_u32(slice);
            let glyph_opt = if let Some(key) = Type0GlyphCache::make_key(slice, code) {
                let guard = read_guard
                    .get_or_insert_with(|| cache_lock.read().unwrap_or_else(|e| e.into_inner()));
                if let Some(cached) = guard.get(&key) {
                    cached.clone()
                } else {
                    read_guard = None;
                    let resolved = self.resolve_stream_glyph(slice, code);
                    let mut write_guard = cache_lock.write().unwrap_or_else(|e| e.into_inner());
                    if write_guard.len() < TYPE0_GLYPH_CACHE_CAP {
                        write_guard.entry(key).or_insert_with(|| resolved.clone());
                    }
                    drop(write_guard);
                    resolved
                }
            } else {
                read_guard = None;
                self.resolve_stream_glyph(slice, code)
            };
            let Some(glyph) = glyph_opt else {
                continue;
            };
            f(StreamDecodedUnit {
                raw_bytes: slice,
                raw_code: code,
                unicode: glyph.unicode,
                pdf_width_1000: glyph.pdf_width_1000,
                visual_width_1000: glyph.visual_width_1000,
                is_placeholder: glyph.is_placeholder,
            });
        }
    }

    fn resolve_stream_glyph(&self, slice: &[u8], code: u32) -> Option<ResolvedStreamGlyph> {
        let (unicode, is_placeholder) = self.resolve_unit_unicode(slice, code)?;
        let first_ch = unicode.chars().next().unwrap_or(' ');
        let (pdf_width_1000, visual_width_1000) = self.resolve_widths_1000_for_code(code, first_ch);
        Some(ResolvedStreamGlyph {
            unicode,
            pdf_width_1000,
            visual_width_1000,
            is_placeholder,
        })
    }

    fn resolve_unit_unicode(&self, slice: &[u8], code: u32) -> Option<(GlyphText, bool)> {
        // 1. Valid PDF `/ToUnicode` CMap
        if let Some(uni) = self.to_unicode.get(slice) {
            return Some((GlyphText::from(uni.as_str()), false));
        }

        let mut candidate_sym_pua: Option<u8> = self.tounicode_symbol_pua.get(slice).copied();
        let mut candidate_other_pua: Option<GlyphText> = self
            .tounicode_other_pua
            .get(slice)
            .map(|s| GlyphText::from(s.as_str()));

        let classify_name = |name: &str,
                             sym_slot: &mut Option<u8>,
                             pua_slot: &mut Option<GlyphText>|
         -> Option<GlyphText> {
            let uni = glyph_name_to_unicode(name)?;
            match classify_unicode_mapping(&uni) {
                UnicodeMappingClass::ValidNonPua => Some(GlyphText::from(uni)),
                UnicodeMappingClass::SymbolPua(sym_b) => {
                    if sym_slot.is_none() {
                        *sym_slot = Some(sym_b);
                    }
                    None
                }
                UnicodeMappingClass::OtherPua => {
                    if pua_slot.is_none() {
                        *pua_slot = Some(GlyphText::from(uni));
                    }
                    None
                }
                UnicodeMappingClass::Invalid => None,
            }
        };

        if !self.is_type0 {
            let b = slice[0];
            // 2. PDF `/Encoding` (`/Differences` + `/BaseEncoding` via AGL / standard table)
            if let Some(uni) = self.encoding_code_to_unicode.get(&b) {
                return Some((GlyphText::from(uni.as_str()), false));
            }
            if candidate_sym_pua.is_none() {
                candidate_sym_pua = self
                    .encoding_code_to_pua
                    .get(&b)
                    .and_then(|&c| ms_symbol_pua_byte(c));
            }
            if candidate_other_pua.is_none() {
                candidate_other_pua = self
                    .encoding_code_to_pua
                    .get(&b)
                    .copied()
                    .filter(|c| ms_symbol_pua_byte(*c).is_none())
                    .map(GlyphText::from_char);
            }

            // 3a. Embedded Type1 glyph name -> AGL
            if let Some(name) = self.embedded_type1_name(code)
                && let Some(uni) =
                    classify_name(name, &mut candidate_sym_pua, &mut candidate_other_pua)
            {
                return Some((uni, false));
            }
        }

        // 3b. Embedded SFNT `post` / `CFF ` glyph name via AGL, then SFNT reverse cmaps
        let sfnt_ref = self.cached_skrifa_font();
        let sfnt_face = self.cached_ttf_face();
        let resolved_sfnt_gid =
            sfnt_ref.and_then(|font| self.resolve_gid_for_raw_code(font, sfnt_face, code));
        if let Some(gid) = resolved_sfnt_gid
            && let Ok(gid_u16) = u16::try_from(gid.to_u32())
        {
            if let Some(name) = self.gid_to_glyph_name_map().get(&gid_u16)
                && let Some(uni) =
                    classify_name(name, &mut candidate_sym_pua, &mut candidate_other_pua)
            {
                return Some((uni, false));
            }
            if let Some(&ch) = self.sfnt_gid_to_unicode_map().get(&gid_u16) {
                return Some((GlyphText::from_char(ch), false));
            }
            if candidate_sym_pua.is_none()
                && (matches!(
                    self.std14,
                    Some(Std14Font::Symbol | Std14Font::ZapfDingbats)
                ) || matches!(
                    self.encoding_base,
                    SimpleEncodingBase::Symbol | SimpleEncodingBase::ZapfDingbats
                ))
            {
                candidate_sym_pua = self.sfnt_gid_to_symbol_pua_map().get(&gid_u16).copied();
            }
            if candidate_other_pua.is_none() {
                candidate_other_pua = self
                    .sfnt_gid_to_other_pua_map()
                    .get(&gid_u16)
                    .copied()
                    .map(GlyphText::from_char);
            }
        }

        // 3c. Type0 CompositeEncoding fallback (`pdfrum-cmap` / UCS2 / UTF16)
        if self.is_type0
            && let Some(ch) = self
                .composite_encoding
                .as_ref()
                .and_then(|c| c.unicode(code))
        {
            let s = GlyphText::from_char(ch);
            match classify_unicode_mapping(s.as_str()) {
                UnicodeMappingClass::ValidNonPua => return Some((s, false)),
                UnicodeMappingClass::SymbolPua(sym_b) => {
                    if candidate_sym_pua.is_none() {
                        candidate_sym_pua = Some(sym_b);
                    }
                }
                UnicodeMappingClass::OtherPua => {
                    if candidate_other_pua.is_none() {
                        candidate_other_pua = Some(s);
                    }
                }
                UnicodeMappingClass::Invalid => {}
            }
        }

        // 4. Standard Symbol / ZapfDingbats & Microsoft Symbol PUA (`0xF000..=0xF0FF`) offset mapping
        if let Some(sym_b) = candidate_sym_pua
            && let Some(ch) = self.decode_symbol_or_zapf_pua_byte(sym_b)
        {
            return Some((GlyphText::from_char(ch), false));
        }

        // 5 & 6. Probe actual drawing outline before keeping deferred non-symbol PUA or emitting placeholder
        let outline_state = self.probe_code_outline_state(sfnt_ref, resolved_sfnt_gid, code);
        let allow_unembedded_pua =
            !self.embedded_is_sfnt && !self.has_embedded_type1 && !self.is_type3;
        if (outline_state != GlyphOutlineState::NonVisible || allow_unembedded_pua)
            && let Some(pua_str) = candidate_other_pua
        {
            return Some((pua_str, false));
        }

        if !self.is_type0 && outline_state == GlyphOutlineState::NonVisible {
            match code {
                0x09 => return Some((GlyphText::from_char('\t'), false)),
                0x0A => return Some((GlyphText::from_char('\n'), false)),
                _ => {}
            }
        }

        match outline_state {
            GlyphOutlineState::VisibleOutline | GlyphOutlineState::Bitmap => {
                Some((GlyphText::from(UNMAPPED_VISIBLE_PLACEHOLDER), true))
            }
            GlyphOutlineState::NonVisible => {
                if self
                    .explicit_blank_advance_1000(sfnt_ref, resolved_sfnt_gid, code)
                    .is_some_and(|w| w > 0.0)
                {
                    Some((GlyphText::from_char(' '), false))
                } else {
                    None
                }
            }
        }
    }

    fn decode_symbol_or_zapf_pua_byte(&self, sym_b: u8) -> Option<char> {
        let ch = if self.std14 == Some(Std14Font::ZapfDingbats)
            || self.encoding_base == SimpleEncodingBase::ZapfDingbats
        {
            decode_zapf_dingbats_encoding(sym_b)
        } else if self.std14 == Some(Std14Font::Symbol)
            || self.encoding_base == SimpleEncodingBase::Symbol
        {
            decode_symbol_encoding(sym_b)
        } else {
            None
        }?;
        is_valid_pdf_unicode_char(ch).then_some(ch)
    }

    fn probe_code_outline_state(
        &self,
        sfnt_ref: Option<&FontRef<'_>>,
        resolved_sfnt_gid: Option<GlyphId>,
        raw_code: u32,
    ) -> GlyphOutlineState {
        if self.is_type3 {
            if let Some(gname) = u8::try_from(raw_code)
                .ok()
                .and_then(|b| self.encoding_code_to_glyph_name.get(&b))
            {
                match self.type3_char_proc(gname) {
                    Some(ParsedType3Proc::Outline(ops)) if !ops.is_empty() => {
                        return GlyphOutlineState::VisibleOutline;
                    }
                    Some(ParsedType3Proc::Bitmap) => {
                        return GlyphOutlineState::Bitmap;
                    }
                    _ => {}
                }
            }
            if !self.has_embedded_type1 && sfnt_ref.is_none() {
                return GlyphOutlineState::NonVisible;
            }
        }
        if self.has_embedded_type1 {
            return if self.embedded_type1_has_outline(raw_code) {
                GlyphOutlineState::VisibleOutline
            } else {
                GlyphOutlineState::NonVisible
            };
        }
        if let (Some(font), Some(gid)) = (sfnt_ref, resolved_sfnt_gid) {
            return if is_sfnt_gid_outline_visible(font, gid) {
                GlyphOutlineState::VisibleOutline
            } else {
                GlyphOutlineState::NonVisible
            };
        }
        GlyphOutlineState::NonVisible
    }

    fn explicit_pdf_width_1000(&self, code: u32) -> Option<f32> {
        let width_key = self.width_key(code);
        if let Some(&w) = self.widths_1000.get(&width_key) {
            return Some(w);
        }
        if self.is_type0 {
            if let Some(w) = lookup_cid_width_range(&self.cid_width_ranges, width_key) {
                return Some(w);
            }
            if self.default_cid_width_1000 > 0.0 {
                return Some(self.default_cid_width_1000);
            }
        } else if !self.widths_1000.is_empty() && (code < self.first_char || code > self.last_char)
        {
            return self.missing_width_1000;
        }
        None
    }

    fn explicit_blank_advance_1000(
        &self,
        sfnt_ref: Option<&FontRef<'_>>,
        resolved_sfnt_gid: Option<GlyphId>,
        code: u32,
    ) -> Option<f32> {
        if let Some(w) = self.explicit_pdf_width_1000(code) {
            return Some(w);
        }
        if let (Some(font), Some(gid)) = (sfnt_ref, resolved_sfnt_gid) {
            let gm = font.glyph_metrics(Size::new(1000.0), LocationRef::default());
            return gm.advance_width(gid);
        }
        self.embedded_type1_width(code)
    }

    pub(crate) fn is_noncanonical_code_parts(
        &self,
        raw_bytes: &[u8],
        unicode: &str,
        is_placeholder: bool,
    ) -> bool {
        if is_placeholder {
            return true;
        }
        let mut chars = unicode.chars();
        let Some(ch) = chars.next().filter(|ch| !ch.is_whitespace()) else {
            return false;
        };
        if chars.next().is_some() {
            return false;
        }
        if let Some(bytes) = self.reverse_to_unicode_map().get(unicode) {
            return bytes.as_slice() != raw_bytes;
        }
        self.encoding_char_to_code
            .get(&ch)
            .is_none_or(|code| raw_bytes != [*code])
    }

    /// Returns the lazily computed canonical Unicode -> PDF code table, hydrating embedded fonts
    /// on first call so `.notdef` / unrenderable `/ToUnicode` aliases are rejected deterministically.
    pub(crate) fn reverse_to_unicode_map(&self) -> &HashMap<String, Vec<u8>> {
        self.reverse_to_unicode
            .get_or_init(|| self.build_reverse_to_unicode())
    }

    /// Derives one canonical renderable code per single Unicode character from `to_unicode` and
    /// `tounicode_other_pua`, preserving CMap source order (with deterministic `(len, bytes)`
    /// tie-breaking) and validating renderability with `allow_hydrate = true`.
    fn build_reverse_to_unicode(&self) -> HashMap<String, Vec<u8>> {
        if self.to_unicode.is_empty() && self.tounicode_other_pua.is_empty() {
            return HashMap::new();
        }
        let mut order_rank: Option<FastHashMap<(u8, u32), usize>> = None;
        let mut reverse = HashMap::new();
        for source in [&self.to_unicode, &self.tounicode_other_pua] {
            if source.is_empty() {
                continue;
            }
            let mut grouped: HashMap<&str, Vec<&[u8]>> = HashMap::new();
            for (src, dst) in source {
                let mut chars = dst.chars();
                let Some(ch) = chars.next() else {
                    continue;
                };
                if chars.next().is_some()
                    || reverse.contains_key(dst)
                    || !is_valid_pdf_unicode_char(ch)
                    || ms_symbol_pua_byte(ch).is_some()
                {
                    continue;
                }
                grouped
                    .entry(dst.as_str())
                    .or_default()
                    .push(src.as_slice());
            }
            for (dst, mut codes) in grouped {
                let Some(ch) = dst.chars().next() else {
                    continue;
                };
                if codes.len() > 1 {
                    let rank_map = order_rank.get_or_insert_with(|| {
                        let mut map = FastHashMap::with_capacity_and_hasher(
                            self.tounicode_code_order.len(),
                            FastBuildHasher::default(),
                        );
                        for (idx, &entry) in self.tounicode_code_order.iter().enumerate() {
                            map.entry(entry).or_insert(idx);
                        }
                        map
                    });
                    codes.sort_unstable_by(|a, b| {
                        let rank_a = u8::try_from(a.len())
                            .ok()
                            .filter(|&len| len <= 4)
                            .and_then(|len| rank_map.get(&(len, bytes_to_u32(a))).copied())
                            .unwrap_or(usize::MAX);
                        let rank_b = u8::try_from(b.len())
                            .ok()
                            .filter(|&len| len <= 4)
                            .and_then(|len| rank_map.get(&(len, bytes_to_u32(b))).copied())
                            .unwrap_or(usize::MAX);
                        rank_a
                            .cmp(&rank_b)
                            .then_with(|| a.len().cmp(&b.len()))
                            .then_with(|| a.cmp(b))
                    });
                }
                if let Some(valid) = codes
                    .into_iter()
                    .find(|code| self.is_mapped_code_renderable(code, ch, true))
                {
                    reverse.insert(dst.to_owned(), valid.to_vec());
                }
            }
        }
        reverse
    }

    /// Validates that a mapped PDF character code actually resolves to a usable glyph/width
    /// rather than a `.notdef` / zero-width stub inside a partial font map.
    fn is_mapped_code_renderable(&self, mapped: &[u8], ch: char, allow_hydrate: bool) -> bool {
        let code = bytes_to_u32(mapped);
        let is_ws = ch.is_whitespace();
        if self.is_type0 {
            let mut end = 0;
            if let Some(encoding) = &self.composite_encoding {
                encoding.advance(mapped, &mut end);
            }
            if end != mapped.len() {
                return false;
            }
            let cid = self.width_key(code);
            let cff_cid_to_gid = if allow_hydrate {
                Some(self.cff_cid_to_gid_map())
            } else if self.is_lazy_unmodified() {
                self.lazy_embedded
                    .as_ref()
                    .and_then(|s| s.inner.hydrated.get())
                    .map(|h| &h.cff_cid_to_gid)
            } else {
                Some(&self.cff_cid_to_gid)
            };
            if let Some(CidToGidMap::Table(tbl)) = self.cid_to_gid.as_ref() {
                if tbl.get(cid as usize).copied().unwrap_or(0) == 0 {
                    return false;
                }
            } else if let Some(map) = cff_cid_to_gid.filter(|m| !m.is_empty()) {
                if map.get(&cid).copied().unwrap_or(0) == 0 {
                    return false;
                }
            } else if cid == 0 {
                return false;
            }
            let sfnt_font = if allow_hydrate {
                self.cached_skrifa_font()
            } else {
                self.cached_sfnt_if_loaded()
                    .map(CachedSfntFace::skrifa_font)
            };
            if let Some(font) = sfnt_font {
                let valid_gid = self
                    .resolve_gid(font, Some(code), ch)
                    .map(|g| g.to_u32() != 0)
                    .unwrap_or(false);
                if !valid_gid {
                    return false;
                }
            }
            if !is_ws && !is_combining_mark(ch) {
                if let Some(&w) = self.widths_1000.get(&cid) {
                    if w <= 0.0 {
                        return false;
                    }
                } else if !allow_hydrate {
                    let explicit_w =
                        lookup_cid_width_range(&self.cid_width_ranges, cid).or_else(|| {
                            (self.default_cid_width_1000 > 0.0)
                                .then_some(self.default_cid_width_1000)
                        });
                    if explicit_w.is_some_and(|w| w <= 0.0) {
                        return false;
                    }
                } else if self.pdf_width_1000_for_code(code, ch) <= 0.0 {
                    return false;
                }
            }
            return true;
        }
        if self.is_type3 {
            let has_width = self.widths_1000.get(&code).copied().unwrap_or(0.0) > 0.0;
            if has_width {
                return true;
            }
            if !self.has_type3_char_procs() {
                return false;
            }
            let code_u8 = u8::try_from(code).ok();
            return code_u8
                .and_then(|b| self.encoding_code_to_glyph_name.get(&b))
                .filter(|n| self.has_type3_char_proc_entry(n))
                .and_then(|n| self.type3_char_proc(n))
                .is_some_and(|proc| {
                    matches!(proc, ParsedType3Proc::Outline(_) | ParsedType3Proc::Bitmap)
                });
        }
        if u8::try_from(code).is_err() {
            return false;
        }
        if self.has_embedded_type1 {
            if allow_hydrate || !self.is_lazy_unmodified() {
                return self
                    .embedded_type1_name(code)
                    .is_some_and(|name| name != ".notdef");
            }
            return true;
        }
        if self.is_subset || self.embedded_is_sfnt || self.embedded_ttf.is_some() {
            if !self.widths_1000.is_empty() {
                if (code < self.first_char || code > self.last_char) && (self.is_subset || is_ws) {
                    return false;
                }
                if let Some(&w) = self.widths_1000.get(&code) {
                    if w <= 0.0 && !is_combining_mark(ch) {
                        return false;
                    }
                } else if self.is_subset || is_ws {
                    return false;
                }
            }
            let sfnt_font = if allow_hydrate {
                self.cached_skrifa_font()
            } else {
                self.cached_sfnt_if_loaded()
                    .map(CachedSfntFace::skrifa_font)
            };
            if let Some(font) = sfnt_font {
                return self
                    .resolve_gid(font, Some(code), ch)
                    .map(|g| g.to_u32() != 0)
                    .unwrap_or(false);
            }
        }
        true
    }

    /// Returns true if this PDF font can natively encode AND render `ch` without falling back.
    pub fn has_glyph_for_char(&self, ch: char) -> bool {
        if ch == char::REPLACEMENT_CHARACTER || (ch.is_control() && !ch.is_whitespace()) {
            return false;
        }
        if ch.is_whitespace() {
            return true;
        }
        let Some(bytes) = self.encode_char(ch) else {
            return false;
        };
        let code = bytes_to_u32(&bytes);
        if self.has_embedded_type1 {
            return self
                .embedded_type1_name(code)
                .is_some_and(|name| name != ".notdef");
        }
        if self.is_type3 && self.has_type3_char_procs() {
            let code_u8 = u8::try_from(code).ok();
            let has_proc = code_u8
                .and_then(|b| self.encoding_code_to_glyph_name.get(&b))
                .filter(|n| self.has_type3_char_proc_entry(n))
                .and_then(|n| self.type3_char_proc(n))
                .is_some_and(|proc| matches!(proc, ParsedType3Proc::Outline(_)))
                || char_to_agl_glyph_name(ch)
                    .filter(|n| self.has_type3_char_proc_entry(n))
                    .and_then(|n| self.type3_char_proc(n))
                    .is_some_and(|proc| matches!(proc, ParsedType3Proc::Outline(_)));
            if has_proc {
                return true;
            }
        }
        if let Some(font) = self.cached_skrifa_font() {
            return self
                .resolve_gid(font, Some(code), ch)
                .map(|g| g.to_u32() != 0)
                .unwrap_or(false);
        }
        if let Ok(font) = FontRef::new(self.outline_fallback_ttf) {
            return font
                .charmap()
                .map(ch)
                .map(|g| g.to_u32() != 0)
                .unwrap_or(false);
        }
        false
    }

    /// Encodes a single character verifying subset glyph availability and rejecting Microsoft Word's
    /// zero-width unused `/Widths` entries.
    pub fn encode_char(&self, ch: char) -> Option<Vec<u8>> {
        if ch == char::REPLACEMENT_CHARACTER
            || u16::try_from(ch as u32).is_err()
            || (ch.is_control() && !ch.is_whitespace())
        {
            return None;
        }
        let mut buf = [0u8; 4];
        let s = ch.encode_utf8(&mut buf);
        let reverse_to_unicode = self.reverse_to_unicode_map();
        if let Some(mapped) = reverse_to_unicode.get(s)
            && self.is_mapped_code_renderable(mapped, ch, true)
        {
            return Some(mapped.clone());
        }
        if self.is_type0 {
            // A font program can contain more characters than the PDF maps.
            // Use the Unicode-mapped fallback for characters missing from that map.
            if !self.to_unicode.is_empty() {
                return None;
            }
            // Without a ToUnicode map, look up GID in embedded SFNT and convert
            // back to a valid CID via `/CIDToGIDMap`.
            if let Some(cache) = self.cached_sfnt()
                && let Some(face) = cache.ttf_face()
                && let Some(gid) = lookup_unicode_cmap_gid(face, ch)
            {
                let g = gid.0 as u32;
                if g > 0 && cache.skrifa_outlines().get(GlyphId::new(g)).is_some() {
                    let cff_cid_to_gid = self.cff_cid_to_gid_map();
                    let cid_opt = if cff_cid_to_gid.is_empty() {
                        match self.cid_to_gid.as_ref() {
                            Some(CidToGidMap::Identity) | None => Some(g),
                            Some(CidToGidMap::Table(tbl)) => tbl
                                .iter()
                                .position(|&mapped| mapped as u32 == g)
                                .and_then(|idx| u32::try_from(idx).ok()),
                        }
                    } else {
                        cff_cid_to_gid
                            .iter()
                            .filter_map(|(&cid, &mapped)| (u32::from(mapped) == g).then_some(cid))
                            .min()
                    };
                    if let Some(bytes) = cid_opt
                        .and_then(|cid| u16::try_from(cid).ok())
                        .and_then(|cid| self.composite_encoding.as_ref()?.encode_cid(cid))
                        && self.is_mapped_code_renderable(&bytes, ch, true)
                    {
                        return Some(bytes);
                    }
                }
            }
            return None;
        }

        if self.is_type3 && !reverse_to_unicode.is_empty() {
            // Type3 subset fonts (e.g. Chrome Skia `/gXX` encodings) map codes exclusively via
            // `/ToUnicode` or explicit PostScript glyph names in `/Differences`; never fall back
            // to WinAnsi bytes which map to unrelated glyphs.
            if let Some(&code_u8) = self.encoding_char_to_code.get(&ch) {
                let bytes = vec![code_u8];
                if self.is_mapped_code_renderable(&bytes, ch, true) {
                    return Some(bytes);
                }
            }
            return None;
        }

        // Simple font: resolve through `/Encoding` + `/Differences` reverse map (never fall back
        // to WinAnsi when `/Differences` or a non-WinAnsi encoding omits or overrides `ch`).
        let code_u8 = self
            .encoding_char_to_code
            .get(&ch)
            .copied()
            .or_else(|| self.builtin_code_for_char(ch))?;
        let bytes = vec![code_u8];
        if !self.is_mapped_code_renderable(&bytes, ch, true) {
            return None;
        }
        Some(bytes)
    }

    /// Resolves both `(emitted_pdf_width_1000, visual_width_1000)` in a single pass with one
    /// `width_key` computation and one `widths_1000` / `cid_width_ranges` lookup.
    pub(crate) fn resolve_widths_1000_for_code(&self, code: u32, ch: char) -> (f32, f32) {
        let is_word_space = matches!(ch, ' ' | '\u{00A0}' | '\t');
        let allow_zero_visual = (ch.is_whitespace() && !is_word_space) || is_combining_mark(ch);
        let width_key = self.width_key(code);

        if let Some(&w) = self.widths_1000.get(&width_key) {
            if w > 0.0 || allow_zero_visual {
                return (w, w);
            }
            if self.is_type0
                && let Some(rw) = lookup_cid_width_range(&self.cid_width_ranges, width_key)
                && (rw > 0.0 || allow_zero_visual)
            {
                return (w, rw);
            }
            return (
                w,
                self.resolve_visual_width_fallback_1000(code, ch, allow_zero_visual),
            );
        }

        if self.is_type0 {
            if let Some(w) = lookup_cid_width_range(&self.cid_width_ranges, width_key) {
                if w > 0.0 || allow_zero_visual {
                    return (w, w);
                }
                return (
                    w,
                    self.resolve_visual_width_fallback_1000(code, ch, allow_zero_visual),
                );
            }
            let visual = self.resolve_visual_width_fallback_1000(code, ch, allow_zero_visual);
            let emitted = if self.default_cid_width_1000 > 0.0 {
                self.default_cid_width_1000
            } else {
                visual
            };
            return (emitted, visual);
        }

        if !self.widths_1000.is_empty() && (code < self.first_char || code > self.last_char) {
            let emitted = self.missing_width_1000.unwrap_or(0.0);
            let visual = self.resolve_visual_width_fallback_1000(code, ch, allow_zero_visual);
            return (emitted, visual);
        }

        let w = self.resolve_visual_width_fallback_1000(code, ch, allow_zero_visual);
        (w, w)
    }

    /// Returns the EXACT advance width (in 1000-em glyph space units) that PDFium / Acrobat will
    /// apply after executing character `code` in this PDF font — INCLUDING literal `0.0` entries
    /// written by Microsoft Word in `/Widths` arrays for previously unused glyphs, and
    /// `/MissingWidth` (default `0.0`) for codes outside `[FirstChar..LastChar]`.
    pub fn emitted_pdf_width_1000_for_code(&self, code: u32, ch: char) -> f32 {
        let width_key = self.width_key(code);
        if let Some(&w) = self.widths_1000.get(&width_key) {
            return w;
        }
        if self.is_type0 {
            if let Some(w) = lookup_cid_width_range(&self.cid_width_ranges, width_key) {
                return w;
            }
            if self.default_cid_width_1000 > 0.0 {
                return self.default_cid_width_1000;
            }
        } else if !self.widths_1000.is_empty() && (code < self.first_char || code > self.last_char)
        {
            return self.missing_width_1000.unwrap_or(0.0);
        }
        let is_word_space = matches!(ch, ' ' | '\u{00A0}' | '\t');
        let allow_zero_visual = (ch.is_whitespace() && !is_word_space) || is_combining_mark(ch);
        self.resolve_visual_width_fallback_1000(code, ch, allow_zero_visual)
    }

    /// Returns a run-scoped lookup guard over `unicode_cmap_match_cache` so callers can probe
    /// multiple characters in a styled run under a single read lock.
    pub(crate) fn unicode_cmap_match_lookup(&self) -> Option<UnicodeCmapMatchLookup<'_>> {
        let sfnt_cache = self.cached_sfnt()?;
        let read_guard = self.unicode_cmap_match_cache.read().ok();
        Some(UnicodeCmapMatchLookup {
            handle: self,
            sfnt_cache,
            read_guard,
        })
    }

    fn compute_unicode_cmap_match(
        &self,
        cache: &CachedSfntFace,
        raw_code: Option<u32>,
        ch: char,
    ) -> bool {
        let Some(cmap_gid) = cache.skrifa_charmap().map(ch) else {
            return false;
        };
        if cmap_gid.to_u32() == 0 {
            return false;
        }
        match self.resolve_gid(cache.skrifa_font(), raw_code, ch) {
            Some(resolved) => resolved == cmap_gid,
            None => false,
        }
    }

    /// 4-Tier PDF advance width resolver (in 1000-em glyph space units):
    /// 1. Type0 `/W` (exact CID or range) or `/DW`
    /// 2. Simple `/Widths` or `/MissingWidth`
    /// 3. Embedded font program (`hmtx`) via `skrifa`
    /// 4. Standard-14 AFM metrics table
    pub fn pdf_width_1000_for_code(&self, code: u32, ch: char) -> f32 {
        let is_word_space = matches!(ch, ' ' | '\u{00A0}' | '\t');
        let allow_zero_visual = (ch.is_whitespace() && !is_word_space) || is_combining_mark(ch);
        let width_key = self.width_key(code);
        // Tier 1 & Tier 2: explicit PDF `/Widths` or Type0 `/W` entry
        if let Some(&w) = self.widths_1000.get(&width_key)
            && (w > 0.0 || allow_zero_visual)
        {
            return w;
        }
        if self.is_type0
            && let Some(w) = lookup_cid_width_range(&self.cid_width_ranges, width_key)
            && (w > 0.0 || allow_zero_visual)
        {
            return w;
        }
        self.resolve_visual_width_fallback_1000(code, ch, allow_zero_visual)
    }

    fn combining_mark_fallback_width_1000(&self, ch: char) -> f32 {
        if let Ok(font) = FontRef::new(self.outline_fallback_ttf)
            && let Some(gid) = font.charmap().map(ch)
        {
            let gm = font.glyph_metrics(Size::new(1000.0), LocationRef::default());
            if let Some(adv) = gm.advance_width(gid) {
                return adv;
            }
        }
        0.0
    }

    fn tier4_width_1000(&self, ch: char) -> f32 {
        if let Some(bf) = self.bundled_font
            && !matches!(bf, BundledFont::Std14(_))
        {
            return bundled_width_1000(bundled_with_style(bf, self.is_bold, self.is_italic), ch);
        }
        let s14 = self.std14.unwrap_or_else(|| {
            fallback_std14_for_style(self.is_serif, self.is_mono, self.is_bold, self.is_italic)
        });
        std14_width_1000(s14, ch)
    }

    fn resolve_visual_width_fallback_1000(
        &self,
        code: u32,
        ch: char,
        allow_zero_visual: bool,
    ) -> f32 {
        // Tier 1b / 2b: Type0 `/DW` or Simple `/MissingWidth` (skip for unembedded simple
        // Standard-14 fonts, and for whitespace/combining marks, since `/DW` is typically
        // 777-1000 em and never represents a word space). Checked before embedded font programs
        // so fallback widths are deterministic regardless of lazy font hydration state.
        let is_unembedded_simple_std14 = self.std14.is_some()
            && !self.is_type0
            && !self.is_type3
            && self.embedded_ttf.is_none()
            && self.lazy_embedded.is_none()
            && !self.embedded_is_sfnt
            && !self.has_embedded_type1;
        if !is_unembedded_simple_std14 && !ch.is_whitespace() && !is_combining_mark(ch) {
            if self.is_type0 && self.default_cid_width_1000 > 0.0 {
                return self.default_cid_width_1000;
            }
            if let Some(mw) = self.missing_width_1000 {
                return mw;
            }
        }

        // Resolve combining marks and whitespace before Tier 3 so cold page parsing does not
        // hydrate lazy embedded SFNT streams while preserving strict hydration invariance.
        if is_combining_mark(ch) {
            return self.combining_mark_fallback_width_1000(ch);
        }
        if ch.is_whitespace() {
            return if allow_zero_visual {
                0.0
            } else {
                self.space_width_1000()
            };
        }

        // Tier 3a: Already-loaded embedded font program widths (no lazy hydration).
        let type1_loaded = self.embedded_type1_if_loaded().is_some();
        if type1_loaded && let Some(width) = self.embedded_type1_width_if_loaded(code) {
            return width;
        }
        let sfnt_loaded = self.cached_sfnt_if_loaded();
        if let Some(cache) = sfnt_loaded
            && let Some(gid) = self.resolve_gid(cache.skrifa_font(), Some(code), ch)
            && let Some(adv) = cache.skrifa_metrics_1000().advance_width(gid)
            && (adv > 0.0 || allow_zero_visual)
        {
            return adv;
        }

        // Tier 3b: Lazy embedded font hydration fallback for unmapped printable non-whitespace
        // glyphs in non-Standard-14 fonts without `/DW` or `/MissingWidth`. Standard-14 fonts
        // skip lazy hydration and fall directly to Tier 4.
        if self.std14.is_none() {
            if !type1_loaded && let Some(width) = self.embedded_type1_width(code) {
                return width;
            }
            if sfnt_loaded.is_none()
                && let Some(cache) = self.cached_sfnt()
                && let Some(gid) = self.resolve_gid(cache.skrifa_font(), Some(code), ch)
                && let Some(adv) = cache.skrifa_metrics_1000().advance_width(gid)
                && (adv > 0.0 || allow_zero_visual)
            {
                return adv;
            }
        }

        // Tier 4: Exact bundled Inter/NotoSans hmtx or Adobe Standard-14 AFM table
        self.tier4_width_1000(ch)
    }

    /// Computes PDF advance width in 1000-em units for a Unicode char (encoding it into PDF code space first).
    pub fn pdf_width_1000_for_char(&self, ch: char) -> f32 {
        if let Some(bytes) = self.encode_char(ch) {
            let code = bytes_to_u32(&bytes);
            return self.pdf_width_1000_for_code(code, ch);
        }
        // When `ch` cannot be encoded in the font's PDF encoding, `ch as u32` is a Unicode code
        // point rather than a valid PDF character code or CID in `/W`/`/Widths`, so resolve via
        // the Unicode fallback chain for all font types (Type0, Type3, and simple fonts).
        if let Some(cache) = self.cached_sfnt()
            && let Some(gid) = cache.skrifa_charmap().map(ch)
            && let Some(adv) = cache.skrifa_metrics_1000().advance_width(gid)
            && (adv > 0.0 || is_combining_mark(ch))
        {
            return adv;
        }
        if is_combining_mark(ch) {
            return self.combining_mark_fallback_width_1000(ch);
        }
        self.tier4_width_1000(ch)
    }

    /// Computes advance width in page points at `font_size_pt`.
    pub fn advance_pt(&self, ch: char, font_size_pt: f32) -> f32 {
        (self.pdf_width_1000_for_char(ch) / 1000.0) * font_size_pt
    }

    /// Returns the cached 1000-em space width for this font without hydrating lazy embedded
    /// font streams. Intended for read-only extraction/clustering hot paths.
    pub fn space_width_1000(&self) -> f32 {
        *self
            .space_width_1000
            .get_or_init(|| self.compute_space_width_1000())
    }

    fn non_hydrating_space_code(&self) -> Option<u32> {
        if let Some(reverse) = self.reverse_to_unicode.get() {
            if let Some(mapped) = reverse.get(" ")
                && self.is_mapped_code_renderable(mapped, ' ', false)
            {
                return Some(bytes_to_u32(mapped));
            }
        } else if !self.to_unicode.is_empty() {
            let mut best_space: Option<&[u8]> = None;
            for (code, unicode) in &self.to_unicode {
                if unicode == " " && self.is_mapped_code_renderable(code, ' ', false) {
                    let is_better = best_space
                        .is_none_or(|prev| (code.len(), code.as_slice()) < (prev.len(), prev));
                    if is_better {
                        best_space = Some(code.as_slice());
                    }
                }
            }
            if let Some(mapped) = best_space {
                return Some(bytes_to_u32(mapped));
            }
        }
        if self.is_type0 {
            if !self.to_unicode.is_empty() {
                return None;
            }
            if let Some(cache) = self.cached_sfnt_if_loaded()
                && let Some(face) = cache.ttf_face()
                && let Some(gid) = lookup_unicode_cmap_gid(face, ' ')
            {
                let g = gid.0 as u32;
                if g > 0 && cache.skrifa_outlines().get(GlyphId::new(g)).is_some() {
                    let cff_cid_to_gid = if self.is_lazy_unmodified() {
                        self.lazy_embedded
                            .as_ref()
                            .and_then(|s| s.inner.hydrated.get())
                            .map(|h| &h.cff_cid_to_gid)
                    } else {
                        Some(&self.cff_cid_to_gid)
                    };
                    let cid_opt = if let Some(map) = cff_cid_to_gid.filter(|m| !m.is_empty()) {
                        map.iter()
                            .filter_map(|(&cid, &mapped)| (u32::from(mapped) == g).then_some(cid))
                            .min()
                    } else {
                        match self.cid_to_gid.as_ref() {
                            Some(CidToGidMap::Identity) | None => Some(g),
                            Some(CidToGidMap::Table(tbl)) => tbl
                                .iter()
                                .position(|&mapped| mapped as u32 == g)
                                .and_then(|idx| u32::try_from(idx).ok()),
                        }
                    };
                    if let Some(bytes) = cid_opt
                        .and_then(|cid| u16::try_from(cid).ok())
                        .and_then(|cid| self.composite_encoding.as_ref()?.encode_cid(cid))
                        && self.is_mapped_code_renderable(&bytes, ' ', false)
                    {
                        return Some(bytes_to_u32(&bytes));
                    }
                }
            }
            return None;
        }
        let has_type3_tounicode = self.reverse_to_unicode.get().map_or(
            !self.to_unicode.is_empty() || !self.tounicode_other_pua.is_empty(),
            |m| !m.is_empty(),
        );
        if self.is_type3 && has_type3_tounicode {
            if let Some(&code_u8) = self.encoding_char_to_code.get(&' ')
                && self.is_mapped_code_renderable(&[code_u8], ' ', false)
            {
                return Some(u32::from(code_u8));
            }
            return None;
        }
        let code_u8 = self
            .encoding_char_to_code
            .get(&' ')
            .copied()
            .or_else(|| self.builtin_code_for_char_if_loaded(' '))?;
        if !self.is_mapped_code_renderable(&[code_u8], ' ', false) {
            return None;
        }
        Some(u32::from(code_u8))
    }

    fn compute_space_width_1000(&self) -> f32 {
        if let Some(code) = self.non_hydrating_space_code() {
            let width_key = self.width_key(code);
            if let Some(&w) = self.widths_1000.get(&width_key)
                && w > 0.0
            {
                return w;
            }
            if self.is_type0
                && let Some(w) = lookup_cid_width_range(&self.cid_width_ranges, width_key)
                && w > 0.0
            {
                return w;
            }
        }

        self.tier4_width_1000(' ')
    }

    fn resolve_gid_for_raw_code(
        &self,
        font: &FontRef<'_>,
        face: Option<&rustybuzz::ttf_parser::Face<'_>>,
        raw_code: u32,
    ) -> Option<GlyphId> {
        if !self.embedded_is_sfnt {
            return None;
        }
        let cache = self.cached_sfnt_for_font(font);
        let (outlines_holder, num_glyphs) = sfnt_outlines_and_num_glyphs(cache, font);
        let outlines = outlines_holder.as_ref();
        if self.is_type0 {
            let cid = self.width_key(raw_code);
            if cid == 0
                || matches!(&self.cid_to_gid, Some(CidToGidMap::Table(table)) if table.get(cid as usize) == Some(&0))
            {
                let notdef = GlyphId::new(0);
                return outlines.get(notdef).map(|_| notdef);
            }
            let cff_cid_to_gid = self.cff_cid_to_gid_map();
            if !cff_cid_to_gid.is_empty() {
                return cff_cid_to_gid
                    .get(&cid)
                    .and_then(|&mapped| validated_sfnt_gid(outlines, num_glyphs, mapped as u32));
            }
            return match self.cid_to_gid.as_ref() {
                Some(CidToGidMap::Table(tbl)) => tbl
                    .get(cid as usize)
                    .copied()
                    .and_then(|mapped| validated_sfnt_gid(outlines, num_glyphs, mapped as u32)),
                Some(CidToGidMap::Identity) | None => validated_sfnt_gid(outlines, num_glyphs, cid),
            };
        }

        let b = u8::try_from(raw_code).ok()?;
        let post_glyph_name_to_gid = self.post_glyph_name_to_gid_map();
        // 1. Explicit `/Differences` glyph name -> `post` / `CFF` glyph name table
        if let Some(gname) = self.encoding_code_to_glyph_name.get(&b) {
            if gname == ".notdef" {
                let notdef = GlyphId::new(0);
                return outlines.get(notdef).map(|_| notdef);
            }
            if let Some(&mapped) = post_glyph_name_to_gid.get(gname)
                && let Some(gid) = validated_sfnt_gid(outlines, num_glyphs, mapped as u32)
            {
                return Some(gid);
            }
        }
        // 2. Base PDF encoding glyph name -> `post` / `CFF` glyph name table
        if !self.encoding_code_to_glyph_name.contains_key(&b) {
            if let Some(gname) = self.encoding_base.glyph_name(b)
                && let Some(&mapped) = post_glyph_name_to_gid.get(gname)
                && let Some(gid) = validated_sfnt_gid(outlines, num_glyphs, mapped as u32)
            {
                return Some(gid);
            }
            if self.use_builtin_encoding
                && let Some(gid) = face
                    .and_then(|face| face.tables().cff)
                    .and_then(|table| table.glyph_index(b))
                    .and_then(|gid| validated_sfnt_gid(outlines, num_glyphs, u32::from(gid.0)))
            {
                return Some(gid);
            }
        }
        // 3. Single-byte `(1,0)` MacRoman or `(3,0)` Symbol `cmap` by raw code
        let use_symbol_cmap = self.is_symbolic
            || matches!(
                self.encoding_base,
                SimpleEncodingBase::Symbol
                    | SimpleEncodingBase::ZapfDingbats
                    | SimpleEncodingBase::CustomOnly
            );
        if let Some(face) = face {
            if self.encoding_base == SimpleEncodingBase::MacRoman
                && let Some(gid) = lookup_macroman_cmap_gid(face, b)
                && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, gid.0 as u32)
            {
                return Some(valid);
            }
            if use_symbol_cmap {
                if let Some(gid) = lookup_symbol_cmap_gid(face, b)
                    && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, gid.0 as u32)
                {
                    return Some(valid);
                }
                if self.encoding_base == SimpleEncodingBase::CustomOnly
                    && let Some(gid) = lookup_macroman_cmap_gid(face, b)
                    && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, gid.0 as u32)
                {
                    return Some(valid);
                }
            }
            // A font program can assign an outline to a code left unused by the PDF encoding.
            // Use that cmap entry to identify the glyph and recover text from its metadata.
            if !self.encoding_code_to_glyph_name.contains_key(&b)
                && self.encoding_base.glyph_name(b).is_none()
                && let Some(gid) = face
                    .tables()
                    .cmap
                    .into_iter()
                    .flat_map(|cmap| cmap.subtables)
                    .filter(|subtable| subtable.is_unicode())
                    .find_map(|subtable| {
                        subtable.glyph_index(u32::from(b)).filter(|gid| gid.0 != 0)
                    })
                    .and_then(|gid| validated_sfnt_gid(outlines, num_glyphs, u32::from(gid.0)))
            {
                return Some(gid);
            }
        } else if use_symbol_cmap {
            let mapped = cache
                .map(|c| c.skrifa_charmap().map(0xF000u32 | (b as u32)))
                .unwrap_or_else(|| font.charmap().map(0xF000u32 | (b as u32)));
            if let Some(gid) = mapped
                && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, gid.to_u32())
            {
                return Some(valid);
            }
        }
        None
    }

    fn code_legitimately_maps_to_char(&self, raw_code: Option<u32>, ch: char) -> bool {
        let Some(code) = raw_code else {
            return true;
        };
        if self.is_type0 {
            let mut slice_buf = [0u8; 2];
            let slice: &[u8] = if code <= 0xFF && !self.is_two_byte {
                slice_buf[0] = code as u8;
                &slice_buf[..1]
            } else {
                slice_buf = (code as u16).to_be_bytes();
                &slice_buf[..]
            };
            return self
                .to_unicode
                .get(slice)
                .is_some_and(|s| s.starts_with(ch))
                || self
                    .composite_encoding
                    .as_ref()
                    .and_then(|c| c.unicode(code))
                    == Some(ch);
        }
        let Some(b) = u8::try_from(code).ok() else {
            return false;
        };
        self.to_unicode
            .get(&[b][..])
            .is_some_and(|s| s.starts_with(ch))
            || self.encoding_code_to_char.get(&b) == Some(&ch)
            || self
                .embedded_type1_name(code)
                .and_then(glyph_name_to_unicode)
                .is_some_and(|s| s.starts_with(ch))
            || (self.encoding_base == SimpleEncodingBase::Symbol
                && decode_symbol_encoding(b) == Some(ch))
            || (self.encoding_base == SimpleEncodingBase::ZapfDingbats
                && decode_zapf_dingbats_encoding(b) == Some(ch))
    }

    /// Maps a PDF character code / Unicode char to a `skrifa::GlyphId` using PDF-native tables:
    /// - Type0: `/ToUnicode` -> PDF CID -> `/CIDToGIDMap` (or CFF CID charset) — never falls back
    ///   to `cmap` when a mapped CID resolves to `.notdef` (GID 0)
    /// - Simple embedded SFNT: incoming `raw_code` (`/Encoding` + `/Differences` -> `post`/`CFF`,
    ///   `(1,0)` MacRoman `cmap`, `(3,0)` Symbol `cmap`) BEFORE Unicode `cmap` or AGL fallback;
    ///   unmapped placeholder `U+25A1` never hijacks the `cmap` when `raw_code` is provided.
    /// - Unembedded Standard-14: bundled/system `cmap`
    pub fn resolve_gid(
        &self,
        font: &FontRef<'_>,
        raw_code: Option<u32>,
        ch: char,
    ) -> Option<GlyphId> {
        if self.embedded_is_sfnt {
            let cache = self.cached_sfnt_for_font(font);
            let face = cache.and_then(CachedSfntFace::ttf_face);

            if let Some(code) = raw_code
                && let Some(gid) = self.resolve_gid_for_raw_code(font, face, code)
            {
                return Some(gid);
            }

            let (outlines_holder, num_glyphs) = sfnt_outlines_and_num_glyphs(cache, font);
            let outlines = outlines_holder.as_ref();

            let allow_char_lookup = ch != UNMAPPED_VISIBLE_PLACEHOLDER
                || self.code_legitimately_maps_to_char(raw_code, ch);
            if !allow_char_lookup {
                if let (Some(face_ref), Some(b)) =
                    (face, raw_code.and_then(|c| u8::try_from(c).ok()))
                    && let Some(gid) = lookup_symbol_cmap_gid(face_ref, b)
                    && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, gid.0 as u32)
                {
                    return Some(valid);
                }
                return None;
            }

            let effective_code = raw_code.or_else(|| {
                let mut buf = [0u8; 4];
                let s = ch.encode_utf8(&mut buf);
                self.reverse_to_unicode_map()
                    .get(s)
                    .map(|b| bytes_to_u32(b))
            });

            if self.is_type0 {
                if let Some(code) = effective_code {
                    if let Some(gid) = self.resolve_gid_for_raw_code(font, face, code) {
                        return Some(gid);
                    }
                    return None;
                }
                if let Some(face_ref) = face
                    && let Some(gid) = lookup_unicode_cmap_gid(face_ref, ch)
                {
                    return validated_sfnt_gid(outlines, num_glyphs, gid.0 as u32);
                }
                let mapped = cache
                    .map(|c| c.skrifa_charmap().map(ch))
                    .unwrap_or_else(|| font.charmap().map(ch));
                if let Some(gid) = mapped {
                    return validated_sfnt_gid(outlines, num_glyphs, gid.to_u32());
                }
                return None;
            }

            // Simple embedded SFNT (`TrueType`, `/Type1C`, `OpenType`):
            let simple_code: Option<u8> = effective_code
                .and_then(|c| u8::try_from(c).ok())
                .or_else(|| self.encoding_char_to_code.get(&ch).copied());

            if let Some(b) = simple_code
                && let Some(gid) = self.resolve_gid_for_raw_code(font, face, b as u32)
            {
                return Some(gid);
            }

            // 3. `(1,0)` MacRoman `cmap`, Unicode `cmap` (all formats), and `(3,0)` Symbol `cmap`
            if let Some(face_ref) = face {
                let mac_byte = if self.encoding_base == SimpleEncodingBase::MacRoman {
                    simple_code.filter(|b| decode_macroman_opt(*b) == Some(ch))
                } else {
                    encode_macroman(ch)
                };
                if let Some(mb) = mac_byte
                    && let Some(gid) = lookup_macroman_cmap_gid(face_ref, mb)
                    && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, gid.0 as u32)
                {
                    return Some(valid);
                }

                if let Some(gid) = lookup_unicode_cmap_gid(face_ref, ch)
                    && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, gid.0 as u32)
                {
                    return Some(valid);
                }

                if let Some(b) = simple_code
                    && let Some(gid) = lookup_symbol_cmap_gid(face_ref, b)
                    && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, gid.0 as u32)
                {
                    return Some(valid);
                }
            } else {
                let mapped = cache
                    .map(|c| c.skrifa_charmap().map(ch))
                    .unwrap_or_else(|| font.charmap().map(ch));
                if let Some(gid) = mapped
                    && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, gid.to_u32())
                {
                    return Some(valid);
                }
                if let Some(b) = simple_code {
                    let sym_mapped = cache
                        .map(|c| c.skrifa_charmap().map(0xF000u32 | (b as u32)))
                        .unwrap_or_else(|| font.charmap().map(0xF000u32 | (b as u32)));
                    if let Some(gid) = sym_mapped
                        && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, gid.to_u32())
                    {
                        return Some(valid);
                    }
                }
            }

            // 4. Adobe Glyph List name in `post` / `CFF` table, or bare CFF SID char map
            let post_glyph_name_to_gid = self.post_glyph_name_to_gid_map();
            if !post_glyph_name_to_gid.is_empty()
                && let Some(std_name) = char_to_agl_glyph_name(ch)
                && let Some(&mapped) = post_glyph_name_to_gid.get(std_name)
                && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, mapped as u32)
            {
                return Some(valid);
            }
            if let Some(&mapped) = self.cff_char_to_gid_map().get(&ch)
                && let Some(valid) = validated_sfnt_gid(outlines, num_glyphs, mapped as u32)
            {
                return Some(valid);
            }

            return None;
        }
        font.charmap().map(ch)
    }

    /// Extracts a vector glyph outline transformed by the exact ISO 32000-1 Text Rendering Matrix
    /// `T_rm = [T_fs * T_h, 0, 0; 0, T_fs, 0; 0, T_rise, 1] * T_m * CTM`, `/CropBox`, and `/Rotate`.
    #[allow(clippy::too_many_arguments)]
    pub fn extract_outline_ops_trm(
        &self,
        raw_code: Option<u32>,
        ch: char,
        trm: PdfMatrix,
        crop_box: [f32; 4],
        rotate_deg: i32,
        override_bold: Option<bool>,
        override_italic: Option<bool>,
    ) -> Option<Vec<OutlineOp>> {
        // When a run explicitly overrides bold/italic relative to this font handle's native style
        // (and the run's font_key was not switched to a matching sibling), pick the matching
        // bundled outline so editor preview reflects the requested weight/slant.
        let use_override_bundle = override_bold.map(|b| b != self.is_bold).unwrap_or(false)
            || override_italic
                .map(|it| it != self.is_italic)
                .unwrap_or(false);

        if !use_override_bundle
            && let Some(font) = self.embedded_type1_ref()
            && let Some(gid) = raw_code
                .or_else(|| self.encode_char(ch).map(|bytes| bytes_to_u32(&bytes)))
                .and_then(|code| self.embedded_type1_gid(code))
        {
            return type1_outline(font, gid, trm, crop_box, rotate_deg);
        }

        // Type 3 fonts (ISO 32000-1 §9.6.5): render exact vector `/CharProcs` outlines transformed by
        // `FontMatrix * T_rm` when present and not overridden by a user bold/italic toggle.
        if !use_override_bundle && self.is_type3 && self.has_type3_char_procs() {
            let code_u8: Option<u8> = raw_code
                .and_then(|c| u8::try_from(c).ok())
                .or_else(|| {
                    let mut buf = [0u8; 4];
                    let s = ch.encode_utf8(&mut buf);
                    self.reverse_to_unicode_map()
                        .get(s)
                        .and_then(|bytes| bytes.first().copied())
                })
                .or_else(|| self.encoding_char_to_code.get(&ch).copied());
            let glyph_ops = code_u8
                .and_then(|b| self.encoding_code_to_glyph_name.get(&b))
                .and_then(|name| match self.type3_char_proc(name) {
                    Some(ParsedType3Proc::Outline(ops)) => Some(ops),
                    _ => None,
                })
                .or_else(|| {
                    let allow_char_lookup = ch != UNMAPPED_VISIBLE_PLACEHOLDER
                        || self.code_legitimately_maps_to_char(raw_code, ch);
                    allow_char_lookup
                        .then(|| char_to_agl_glyph_name(ch))
                        .flatten()
                        .and_then(|name| match self.type3_char_proc(name) {
                            Some(ParsedType3Proc::Outline(ops)) => Some(ops),
                            _ => None,
                        })
                });
            if let Some(raw_ops) = glyph_ops
                && !raw_ops.is_empty()
            {
                let glyph_to_pdf = self.type3_font_matrix.concat(trm);
                let mut transformed = Vec::with_capacity(raw_ops.len());
                for op in raw_ops.iter() {
                    let map_pt = |gx: f32, gy: f32| -> (f32, f32) {
                        let (px, py) = glyph_to_pdf.transform_point(gx, gy);
                        pdf_point_to_visual(px, py, crop_box, rotate_deg)
                    };
                    match *op {
                        OutlineOp::MoveTo(x, y) => {
                            let (vx, vy) = map_pt(x, y);
                            transformed.push(OutlineOp::MoveTo(vx, vy));
                        }
                        OutlineOp::LineTo(x, y) => {
                            let (vx, vy) = map_pt(x, y);
                            transformed.push(OutlineOp::LineTo(vx, vy));
                        }
                        OutlineOp::QuadTo(cx, cy, x, y) => {
                            let (vcx, vcy) = map_pt(cx, cy);
                            let (vx, vy) = map_pt(x, y);
                            transformed.push(OutlineOp::QuadTo(vcx, vcy, vx, vy));
                        }
                        OutlineOp::CubicTo(cx1, cy1, cx2, cy2, x, y) => {
                            let (vc1x, vc1y) = map_pt(cx1, cy1);
                            let (vc2x, vc2y) = map_pt(cx2, cy2);
                            let (vx, vy) = map_pt(x, y);
                            transformed.push(OutlineOp::CubicTo(vc1x, vc1y, vc2x, vc2y, vx, vy));
                        }
                        OutlineOp::Close => transformed.push(OutlineOp::Close),
                    }
                }
                return Some(transformed);
            }
        }

        let target_bold = override_bold.unwrap_or(self.is_bold);
        let target_italic = override_italic.unwrap_or(self.is_italic);
        let target_weight = if override_bold.is_some() {
            if target_bold { 700.0 } else { 400.0 }
        } else {
            self.font_weight
        };

        if !use_override_bundle && let Some(cache) = self.cached_sfnt() {
            let font = cache.skrifa_font();
            let gid = self.resolve_gid(font, raw_code, ch)?;
            return draw_glyph_with_trm_outlines(
                font,
                cache.skrifa_outlines(),
                gid,
                trm,
                crop_box,
                rotate_deg,
                Some(target_weight),
                Some(target_italic),
            );
        }

        let sfnt_bytes: &[u8] = if use_override_bundle {
            if let Some(bf) = self
                .bundled_font
                .filter(|b| !matches!(b, BundledFont::Std14(_)))
            {
                bundled_font_ttf_bytes(bundled_with_style(bf, target_bold, target_italic))
            } else {
                bundled_outline_ttf(
                    None,
                    self.is_serif,
                    self.is_mono,
                    target_bold,
                    target_italic,
                )
            }
        } else {
            self.active_sfnt_bytes()
        };

        let font = FontRef::new(sfnt_bytes).ok()?;
        let gid = if use_override_bundle {
            font.charmap().map(ch).filter(|g| g.to_u32() != 0)?
        } else {
            self.resolve_gid(&font, raw_code, ch)?
        };
        draw_glyph_with_trm(
            &font,
            gid,
            trm,
            crop_box,
            rotate_deg,
            Some(target_weight),
            Some(target_italic),
        )
    }
}

/// Draws `gid` from `font` at 1000-em unhinted precision and applies `T_rm` + `/CropBox` + `/Rotate`.
/// For OpenType variable fonts (`fvar`), instances `wght` / `ital` / `slnt` axes to match the
/// requested weight and italic style instead of collapsing to the font's default axis position.
fn draw_glyph_with_trm(
    font: &FontRef<'_>,
    gid: GlyphId,
    trm: PdfMatrix,
    crop_box: [f32; 4],
    rotate_deg: i32,
    target_weight: Option<f32>,
    target_italic: Option<bool>,
) -> Option<Vec<OutlineOp>> {
    let outlines = font.outline_glyphs();
    draw_glyph_with_trm_outlines(
        font,
        &outlines,
        gid,
        trm,
        crop_box,
        rotate_deg,
        target_weight,
        target_italic,
    )
}

#[allow(clippy::too_many_arguments)]
fn draw_glyph_with_trm_outlines(
    font: &FontRef<'_>,
    outlines: &skrifa::outline::OutlineGlyphCollection<'_>,
    gid: GlyphId,
    trm: PdfMatrix,
    crop_box: [f32; 4],
    rotate_deg: i32,
    target_weight: Option<f32>,
    target_italic: Option<bool>,
) -> Option<Vec<OutlineOp>> {
    let glyph = outlines.get(gid)?;

    struct TrmPen {
        ops: Vec<OutlineOp>,
        trm: PdfMatrix,
        crop_box: [f32; 4],
        rotate_deg: i32,
    }
    impl TrmPen {
        #[inline]
        fn map(&self, gx: f32, gy: f32) -> (f32, f32) {
            let (x_pdf, y_pdf) = self.trm.transform_point(gx * 0.001, gy * 0.001);
            pdf_point_to_visual(x_pdf, y_pdf, self.crop_box, self.rotate_deg)
        }
    }
    impl OutlinePen for TrmPen {
        fn move_to(&mut self, x: f32, y: f32) {
            let (vx, vy) = self.map(x, y);
            self.ops.push(OutlineOp::MoveTo(vx, vy));
        }
        fn line_to(&mut self, x: f32, y: f32) {
            let (vx, vy) = self.map(x, y);
            self.ops.push(OutlineOp::LineTo(vx, vy));
        }
        fn quad_to(&mut self, cx0: f32, cy0: f32, x: f32, y: f32) {
            let (vcx, vcy) = self.map(cx0, cy0);
            let (vx, vy) = self.map(x, y);
            self.ops.push(OutlineOp::QuadTo(vcx, vcy, vx, vy));
        }
        fn curve_to(&mut self, cx0: f32, cy0: f32, cx1: f32, cy1: f32, x: f32, y: f32) {
            let (vc1x, vc1y) = self.map(cx0, cy0);
            let (vc2x, vc2y) = self.map(cx1, cy1);
            let (vx, vy) = self.map(x, y);
            self.ops
                .push(OutlineOp::CubicTo(vc1x, vc1y, vc2x, vc2y, vx, vy));
        }
        fn close(&mut self) {
            self.ops.push(OutlineOp::Close);
        }
    }

    let mut pen = TrmPen {
        ops: Vec::with_capacity(32),
        trm,
        crop_box,
        rotate_deg,
    };
    let axes = font.axes();
    if !axes.is_empty() && (target_weight.is_some() || target_italic == Some(true)) {
        let mut var_settings: Vec<VariationSetting> = Vec::with_capacity(3);
        if let Some(w) = target_weight {
            var_settings.push(VariationSetting::new(Tag::new(b"wght"), w));
        }
        if target_italic == Some(true) {
            var_settings.push(VariationSetting::new(Tag::new(b"ital"), 1.0));
            var_settings.push(VariationSetting::new(Tag::new(b"slnt"), -12.0));
        }
        let loc = axes.location(var_settings);
        let settings = DrawSettings::unhinted(Size::new(1000.0), LocationRef::new(loc.coords()));
        glyph.draw(settings, &mut pen).ok()?;
    } else {
        let settings = DrawSettings::unhinted(Size::new(1000.0), LocationRef::default());
        glyph.draw(settings, &mut pen).ok()?;
    }
    if pen.ops.is_empty() {
        None
    } else {
        Some(pen.ops)
    }
}

fn split_postscript_tokens(clean: &str) -> Vec<String> {
    let chars: Vec<char> = clean.chars().collect();
    let mut tokens: Vec<String> = Vec::new();
    let mut cur = String::new();
    for (i, &ch) in chars.iter().enumerate() {
        if !ch.is_ascii_alphanumeric() {
            if !cur.is_empty() {
                tokens.push(std::mem::take(&mut cur));
            }
            continue;
        }
        if !cur.is_empty() && ch.is_ascii_uppercase() {
            let prev = chars[i - 1];
            let next_is_lower = chars.get(i + 1).is_some_and(|n| n.is_ascii_lowercase());
            if prev.is_ascii_lowercase()
                || prev.is_ascii_digit()
                || (prev.is_ascii_uppercase() && next_is_lower)
            {
                tokens.push(std::mem::take(&mut cur));
            }
        }
        cur.push(ch.to_ascii_lowercase());
    }
    if !cur.is_empty() {
        tokens.push(cur);
    }
    tokens
}

fn is_italic_style_token(tok: &str) -> bool {
    matches!(
        tok,
        "it" | "obl"
            | "sl"
            | "boldit"
            | "semiboldit"
            | "mediumit"
            | "lightit"
            | "italic"
            | "oblique"
            | "slanted"
            | "slant"
            | "bolditalic"
            | "boldoblique"
    )
}

fn is_weight_or_regular_token(tok: &str) -> bool {
    matches!(
        tok,
        "medium"
            | "light"
            | "thin"
            | "extralight"
            | "ultralight"
            | "book"
            | "black"
            | "heavy"
            | "extrabold"
            | "ultrabold"
            | "semibold"
            | "demibold"
            | "demi"
            | "bold"
            | "regular"
            | "normal"
            | "roman"
            | "plain"
    )
}

fn is_encoding_suffix_token(tok: &str, clean: &str) -> bool {
    matches!(tok, "psmt" | "mt") || (tok == "ps" && clean.contains("PS"))
}

/// Detects italic/oblique PostScript font names using boundary-aware token splitting so
/// abbreviated suffixes (`-It`, `BoldIt`, `SemiboldIt`, `-Obl`, `-Sl`) classify as italic
/// without false positives on family names containing `it` (`Bitter`, `Titillium`, `Orbitron`).
pub(crate) fn is_italic_postscript_name(base_font: &str) -> bool {
    let clean = strip_subset_prefix(base_font);
    let lower = clean.to_ascii_lowercase();
    if lower.contains("italic") || lower.contains("oblique") || lower.contains("slant") {
        return true;
    }
    let tokens = split_postscript_tokens(clean);
    if tokens.len() <= 1 {
        return false;
    }
    let mut i = tokens.len();
    while i > 1 {
        let tok = tokens[i - 1].as_str();
        if is_italic_style_token(tok) {
            return true;
        }
        if is_weight_or_regular_token(tok) || is_encoding_suffix_token(tok, clean) {
            i -= 1;
            continue;
        }
        if i >= 3
            && matches!(
                (tokens[i - 2].as_str(), tok),
                ("extra" | "ultra", "light" | "bold") | ("semi" | "demi", "bold")
            )
        {
            i -= 2;
            continue;
        }
        break;
    }
    false
}

/// Strips subset prefixes (`ABCDEF+`) and trailing style/encoding tokens (`Bold`, `Semibold`,
/// `Medium`, `Light`, `Italic`, `It`, `Oblique`, `Obl`, `Regular`, `MT`, `PSMT`, etc.) using
/// delimiter and camelCase boundaries to produce a canonical lowercase family key for sibling
/// face matching within a page.
pub fn normalize_font_family(base_font: &str) -> String {
    let clean = strip_subset_prefix(base_font);
    let mut tokens = split_postscript_tokens(clean);
    while tokens.len() > 1 {
        let last = tokens[tokens.len() - 1].as_str();
        let is_compound = tokens.len() > 2
            && matches!(
                (tokens[tokens.len() - 2].as_str(), last),
                ("extra" | "ultra", "light" | "bold") | ("semi" | "demi", "bold")
            );
        if is_compound {
            tokens.pop();
            tokens.pop();
            continue;
        }
        if is_italic_style_token(last)
            || is_weight_or_regular_token(last)
            || is_encoding_suffix_token(last, clean)
        {
            tokens.pop();
            continue;
        }
        break;
    }
    tokens.concat()
}

/// Strips the internal Form-scoping prefix (`__fx<obj>__`) so content streams write `/<res_name>`.
pub fn strip_form_font_prefix(key: &str) -> &str {
    if let Some(rest) = key.strip_prefix("__fx")
        && let Some(idx) = rest.find("__")
    {
        return &rest[idx + 2..];
    }
    key
}

/// Session-scoped registry of parsed PDF fonts and fallback system/bundled fonts.
const MAX_LOCAL_OUTLINE_CACHE_ENTRIES: usize = 4096;

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
struct OutlineStyleKey {
    font_key: String,
    linear_q: [i32; 4],
    rotate_deg: i32,
    override_bold: Option<bool>,
    override_italic: Option<bool>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
struct OutlineGlyphKey {
    raw_code: Option<u32>,
    ch: char,
}

/// Owned style-scoped lookup handle for `FontAtlas::build_outline_in_scope`.
/// Resolves the font handle, bundled fallback metadata, and outer outline style bucket once
/// per contiguous styled run instead of hashing all style fields on every glyph.
pub(crate) struct OutlineStyleScope {
    requested_font_key: String,
    style_key: OutlineStyleKey,
    bucket_idx: usize,
    epoch: u64,
    font_handle: Option<Arc<PdfFontHandle>>,
    zero_trm: PdfMatrix,
    fallback_primary: BundledFont,
    fallback_bold: bool,
    fallback_italic: bool,
}

struct DeferredFontSource {
    resource_name: String,
    font_val: CosValue,
    reader: Arc<PdfDocumentReader>,
    source: Arc<dyn ByteSource>,
}

struct LazyFontSlot {
    handle: OnceLock<Option<Arc<PdfFontHandle>>>,
    deferred: Option<DeferredFontSource>,
}

impl LazyFontSlot {
    fn ready(handle: Arc<PdfFontHandle>) -> Self {
        let lock = OnceLock::new();
        let _ = lock.set(Some(handle));
        Self {
            handle: lock,
            deferred: None,
        }
    }

    fn deferred(
        resource_name: String,
        font_val: CosValue,
        reader: Arc<PdfDocumentReader>,
        source: Arc<dyn ByteSource>,
    ) -> Self {
        Self {
            handle: OnceLock::new(),
            deferred: Some(DeferredFontSource {
                resource_name,
                font_val,
                reader,
                source,
            }),
        }
    }

    fn get_or_init(&self) -> Option<&Arc<PdfFontHandle>> {
        self.handle
            .get_or_init(|| {
                let deferred = self.deferred.as_ref()?;
                let pdf = deferred.reader.pdf_slice(deferred.source.as_slice());
                let resolved = deferred.reader.resolve_cow(pdf, &deferred.font_val)?;
                Some(Arc::new(PdfFontHandle::from_pdf_font_dict_with_source(
                    &deferred.resource_name,
                    resolved.as_ref(),
                    &deferred.reader,
                    pdf,
                    Some((&deferred.reader, &deferred.source)),
                )))
            })
            .as_ref()
    }

    #[cfg(test)]
    fn get_if_loaded(&self) -> Option<&Arc<PdfFontHandle>> {
        self.handle.get().and_then(Option::as_ref)
    }
}

#[inline]
pub(crate) fn quantize_pt(v: f32) -> i32 {
    if v.is_finite() {
        (v * 1000.0)
            .round()
            .clamp(i32::MIN as f32 + 1.0, i32::MAX as f32 - 1.0) as i32
    } else {
        0
    }
}

pub struct FontAtlas {
    provider: Option<Arc<dyn SystemFontProvider>>,
    fonts: HashMap<String, Arc<LazyFontSlot>>,
    by_object: HashMap<(u32, u16), Arc<LazyFontSlot>>,
    resource_names: HashSet<String>,
    next_outline_id: u32,
    /// Two-level session-scoped translation-invariant origin-relative visual outline cache
    /// (outer style index -> inner per-style glyph bucket with fast non-cryptographic hasher).
    /// Reuses `outline_id` across shifted positions for MTRD v2 delta sync and negative-caches
    /// glyphs with empty outlines as `None`.
    local_outline_style_index: FastHashMap<OutlineStyleKey, usize>,
    local_outline_buckets: Vec<FastHashMap<OutlineGlyphKey, Option<Arc<GlyphOutline>>>>,
    local_outline_cache_entries: usize,
    local_outline_cache_epoch: u64,
    cache_hits: u64,
    cache_misses: u64,
}

impl FontAtlas {
    pub fn new(provider: Option<Arc<dyn SystemFontProvider>>) -> Self {
        Self {
            provider,
            fonts: HashMap::with_capacity(32),
            by_object: HashMap::with_capacity(32),
            resource_names: HashSet::new(),
            next_outline_id: 1,
            local_outline_style_index: FastHashMap::with_capacity_and_hasher(
                32,
                FastBuildHasher::default(),
            ),
            local_outline_buckets: Vec::with_capacity(32),
            local_outline_cache_entries: 0,
            local_outline_cache_epoch: 0,
            cache_hits: 0,
            cache_misses: 0,
        }
    }

    pub(crate) fn fork_for_edit(&self) -> Self {
        let mut atlas = Self::new(self.provider.clone());
        atlas.fonts = self.fonts.clone();
        atlas.by_object = self.by_object.clone();
        atlas.resource_names = self.resource_names.clone();
        atlas.next_outline_id = self.next_outline_id;
        atlas
    }

    /// Returns `(cache_hits, cache_misses)` for session-scoped outline caching telemetry.
    pub fn cache_stats(&self) -> (u64, u64) {
        (self.cache_hits, self.cache_misses)
    }

    pub fn register_font(&mut self, handle: PdfFontHandle) {
        self.resource_names
            .insert(strip_form_font_prefix(&handle.resource_name).to_owned());
        let key = handle.resource_name.clone();
        self.fonts
            .insert(key, Arc::new(LazyFontSlot::ready(Arc::new(handle))));
    }

    pub fn register_indirect_font(&mut self, obj: (u32, u16), handle: PdfFontHandle) {
        self.resource_names
            .insert(strip_form_font_prefix(&handle.resource_name).to_owned());
        let key = handle.resource_name.clone();
        let slot = Arc::new(LazyFontSlot::ready(Arc::new(handle)));
        self.fonts.insert(key, Arc::clone(&slot));
        self.by_object.insert(obj, slot);
    }

    pub(crate) fn has_font_entry(&self, font_key: &str) -> bool {
        self.fonts.contains_key(font_key)
    }

    pub(crate) fn alias_by_object(&mut self, key: String, obj: (u32, u16)) -> bool {
        let Some(slot) = self.by_object.get(&obj).cloned() else {
            return false;
        };
        self.resource_names
            .insert(strip_form_font_prefix(&key).to_owned());
        self.fonts.insert(key, slot);
        true
    }

    fn insert_deferred_slot(
        &mut self,
        key: String,
        font_val: CosValue,
        reader: Arc<PdfDocumentReader>,
        source: Arc<dyn ByteSource>,
    ) -> Arc<LazyFontSlot> {
        self.resource_names
            .insert(strip_form_font_prefix(&key).to_owned());
        let slot = Arc::new(LazyFontSlot::deferred(
            key.clone(),
            font_val,
            reader,
            source,
        ));
        self.fonts.insert(key, Arc::clone(&slot));
        slot
    }

    pub(crate) fn register_deferred_font(
        &mut self,
        key: String,
        font_val: CosValue,
        reader: Arc<PdfDocumentReader>,
        source: Arc<dyn ByteSource>,
    ) {
        self.insert_deferred_slot(key, font_val, reader, source);
    }

    pub(crate) fn register_deferred_indirect_font(
        &mut self,
        obj: (u32, u16),
        key: String,
        font_val: CosValue,
        reader: Arc<PdfDocumentReader>,
        source: Arc<dyn ByteSource>,
    ) {
        let slot = self.insert_deferred_slot(key, font_val, reader, source);
        self.by_object.insert(obj, slot);
    }

    pub fn get_arc(&self, font_key: &str) -> Option<Arc<PdfFontHandle>> {
        self.fonts
            .get(font_key)
            .and_then(|slot| slot.get_or_init())
            .cloned()
    }

    pub fn contains_resource_name(&self, key: &str) -> bool {
        self.resource_names.contains(key)
    }

    /// Returns a collision-free PDF `/Resources /Font` resource key derived from `base_key`.
    /// Any trailing numeric `.N` suffix on `base_key` is stripped before probing `root`,
    /// `root.1`, `root.2`, ... until a name absent from `resource_names` is found.
    pub fn unique_resource_name(&self, base_key: &str) -> String {
        let mut root = base_key;
        while let Some((prefix, suffix)) = root.rsplit_once('.') {
            if !prefix.is_empty()
                && !suffix.is_empty()
                && suffix.bytes().all(|b| b.is_ascii_digit())
            {
                root = prefix;
            } else {
                break;
            }
        }
        let mut candidate = root.to_string();
        let mut suffix = 1usize;
        while self.contains_resource_name(&candidate) {
            candidate = format!("{root}.{suffix}");
            suffix += 1;
        }
        candidate
    }

    pub fn get(&self, font_key: &str) -> Option<&PdfFontHandle> {
        self.fonts
            .get(font_key)
            .and_then(|slot| slot.get_or_init())
            .map(Arc::as_ref)
    }

    /// Finds a sibling font resource key within `allowed_keys` (scoped to the active page or Form
    /// XObject) that shares the same normalized family as `current_font_key` and matches the
    /// requested `(target_bold, target_italic)` style.
    pub fn find_sibling_font_in_scope<'a>(
        &self,
        current_font_key: &str,
        target_bold: bool,
        target_italic: bool,
        allowed_keys: &'a [String],
    ) -> Option<&'a str> {
        let current = self.get(current_font_key)?;
        let target_family = normalize_font_family(&current.base_font);
        if target_family.is_empty() {
            return None;
        }
        if current.is_bold == target_bold
            && current.is_italic == target_italic
            && let Some(existing) = allowed_keys.iter().find(|k| k.as_str() == current_font_key)
        {
            return Some(existing.as_str());
        }
        let mut best: Option<(&'a str, bool)> = None;
        for key in allowed_keys {
            if strip_form_font_prefix(key).starts_with("Mattar") {
                continue;
            }
            let Some(cand) = self.get(key.as_str()) else {
                continue;
            };
            if cand.is_bold != target_bold || cand.is_italic != target_italic {
                continue;
            }
            if normalize_font_family(&cand.base_font) != target_family {
                continue;
            }
            let same_symbolic = cand.is_symbolic == current.is_symbolic;
            if best.is_none() || (same_symbolic && !best.unwrap().1) {
                best = Some((key.as_str(), same_symbolic));
                if same_symbolic {
                    break;
                }
            }
        }
        best.map(|(k, _)| k)
    }

    #[cfg(test)]
    pub(crate) fn font_handles(&self) -> impl Iterator<Item = &Arc<PdfFontHandle>> {
        self.fonts.values().filter_map(|slot| slot.get_if_loaded())
    }

    #[cfg(test)]
    pub(crate) fn is_font_materialized(&self, font_key: &str) -> bool {
        self.fonts
            .get(font_key)
            .and_then(|slot| slot.get_if_loaded())
            .is_some()
    }

    pub fn alloc_outline_id(&mut self) -> u32 {
        let id = self.next_outline_id;
        self.next_outline_id = self.next_outline_id.wrapping_add(1).max(1);
        id
    }

    fn bundled_fallback_for_handle(
        handle: Option<&PdfFontHandle>,
        font_key: &str,
        is_bold: bool,
        is_italic: bool,
    ) -> BundledFont {
        if let Some(h) = handle {
            let target_bold = is_bold;
            let target_italic = is_italic;
            return h
                .bundled_font
                .or_else(|| bundled_from_fallback_resource_key(font_key))
                .map(|bf| bundled_with_style(bf, target_bold, target_italic))
                .unwrap_or_else(|| {
                    BundledFont::Std14(fallback_std14_for_style(
                        h.is_serif,
                        h.is_mono,
                        target_bold,
                        target_italic,
                    ))
                });
        }
        bundled_from_fallback_resource_key(font_key)
            .or_else(|| match_bundled_font(font_key))
            .map(|bf| bundled_with_style(bf, is_bold, is_italic))
            .unwrap_or_else(|| {
                BundledFont::Std14(fallback_std14_for_style(false, false, is_bold, is_italic))
            })
    }

    pub fn bundled_fallback_for(
        &self,
        font_key: &str,
        is_bold: bool,
        is_italic: bool,
    ) -> BundledFont {
        Self::bundled_fallback_for_handle(self.get(font_key), font_key, is_bold, is_italic)
    }

    pub fn pdf_width_1000(&self, font_key: &str, ch: char) -> f32 {
        if let Some(handle) = self.get(font_key) {
            return handle.pdf_width_1000_for_char(ch);
        }
        if let Some(bf) =
            bundled_from_fallback_resource_key(font_key).or_else(|| match_bundled_font(font_key))
        {
            if is_combining_mark(ch) {
                if let Some(face) = bundled_font_face(bf)
                    && let Some(gid) = face.glyph_index(ch)
                    && let Some(w) = face.glyph_hor_advance(gid)
                {
                    return f32::from(w) * 1000.0 / f32::from(face.units_per_em().max(1));
                }
                return 0.0;
            }
            return bundled_width_1000(bf, ch);
        }
        if is_combining_mark(ch) {
            return 0.0;
        }
        std14_width_1000(Std14Font::Helvetica, ch)
    }

    pub fn space_width_1000(&self, font_key: &str) -> f32 {
        if let Some(handle) = self.get(font_key) {
            return handle.space_width_1000();
        }
        if let Some(bf) =
            bundled_from_fallback_resource_key(font_key).or_else(|| match_bundled_font(font_key))
        {
            return bundled_width_1000(bf, ' ');
        }
        std14_width_1000(Std14Font::Helvetica, ' ')
    }

    pub fn advance_pt(&self, font_key: &str, ch: char, font_size_pt: f32) -> f32 {
        (self.pdf_width_1000(font_key, ch) / 1000.0) * font_size_pt
    }

    fn ensure_style_bucket(&mut self, style_key: &OutlineStyleKey) -> usize {
        if let Some(&idx) = self.local_outline_style_index.get(style_key) {
            return idx;
        }
        let idx = self.local_outline_buckets.len();
        self.local_outline_buckets
            .push(FastHashMap::with_capacity_and_hasher(
                32,
                FastBuildHasher::default(),
            ));
        self.local_outline_style_index
            .insert(style_key.clone(), idx);
        idx
    }

    /// Resolves the font handle, fallback metadata, and outer outline style bucket once for a
    /// contiguous style run. Call `build_outline_in_scope` per glyph to avoid repeating outer
    /// style hashing and font-map lookups.
    pub(crate) fn outline_style_scope(
        &mut self,
        font_key: &str,
        font_handle: Option<Arc<PdfFontHandle>>,
        trm: PdfMatrix,
        rotate_deg: i32,
        override_bold: Option<bool>,
        override_italic: Option<bool>,
    ) -> OutlineStyleScope {
        let cache_font_key = font_handle
            .as_deref()
            .map(|h| h.resource_name.as_str())
            .unwrap_or(font_key);
        let norm_rotate_deg = rotate_deg.rem_euclid(360);
        let linear_q = [
            quantize_pt(trm.a),
            quantize_pt(trm.b),
            quantize_pt(trm.c),
            quantize_pt(trm.d),
        ];
        let style_key = OutlineStyleKey {
            font_key: cache_font_key.to_owned(),
            linear_q,
            rotate_deg: norm_rotate_deg,
            override_bold,
            override_italic,
        };
        let bucket_idx = self.ensure_style_bucket(&style_key);
        let direct_bundled =
            bundled_from_fallback_resource_key(font_key).or_else(|| match_bundled_font(font_key));
        let (fallback_bold, fallback_italic) = font_handle
            .as_deref()
            .map(|h| {
                (
                    override_bold.unwrap_or(h.is_bold),
                    override_italic.unwrap_or(h.is_italic),
                )
            })
            .unwrap_or_else(|| {
                let (_, _, bb, bi) = direct_bundled
                    .map(bundled_font_style_flags)
                    .unwrap_or((false, false, false, false));
                (override_bold.unwrap_or(bb), override_italic.unwrap_or(bi))
            });
        let fallback_primary = if font_handle.is_none()
            && override_bold.is_none()
            && override_italic.is_none()
        {
            match direct_bundled {
                Some(bf @ BundledFont::Std14(Std14Font::Symbol | Std14Font::ZapfDingbats)) => bf,
                _ => Self::bundled_fallback_for_handle(
                    None,
                    font_key,
                    fallback_bold,
                    fallback_italic,
                ),
            }
        } else {
            Self::bundled_fallback_for_handle(
                font_handle.as_deref(),
                font_key,
                fallback_bold,
                fallback_italic,
            )
        };
        OutlineStyleScope {
            requested_font_key: font_key.to_owned(),
            style_key,
            bucket_idx,
            epoch: self.local_outline_cache_epoch,
            font_handle,
            zero_trm: PdfMatrix {
                a: trm.a,
                b: trm.b,
                c: trm.c,
                d: trm.d,
                e: 0.0,
                f: 0.0,
            },
            fallback_primary,
            fallback_bold,
            fallback_italic,
        }
    }

    /// Looks up or builds an origin-relative visual-space `GlyphOutline` inside a pre-resolved
    /// `OutlineStyleScope`, probing only the inner per-style glyph map on cache hits.
    pub(crate) fn build_outline_in_scope(
        &mut self,
        scope: &mut OutlineStyleScope,
        raw_code: Option<u32>,
        ch: char,
    ) -> Option<Arc<GlyphOutline>> {
        if scope.epoch != self.local_outline_cache_epoch {
            scope.bucket_idx = self.ensure_style_bucket(&scope.style_key);
            scope.epoch = self.local_outline_cache_epoch;
        }
        let glyph_key = OutlineGlyphKey { raw_code, ch };
        if let Some(cached) = self.local_outline_buckets[scope.bucket_idx].get(&glyph_key) {
            self.cache_hits += 1;
            return cached.as_ref().map(Arc::clone);
        }

        self.cache_misses += 1;
        const ZERO_CROP: [f32; 4] = [0.0, 0.0, 0.0, 0.0];
        let zero_trm = scope.zero_trm;
        let norm_rotate_deg = scope.style_key.rotate_deg;
        let override_bold = scope.style_key.override_bold;
        let override_italic = scope.style_key.override_italic;
        let ops = scope
            .font_handle
            .as_deref()
            .and_then(|h| {
                h.extract_outline_ops_trm(
                    raw_code,
                    ch,
                    zero_trm,
                    ZERO_CROP,
                    norm_rotate_deg,
                    override_bold,
                    override_italic,
                )
            })
            .or_else(|| {
                let is_bold = scope.fallback_bold;
                let is_italic = scope.fallback_italic;
                let try_draw_bundled = |candidate_bytes: &'static [u8]| -> Option<Vec<OutlineOp>> {
                    let font = FontRef::new(candidate_bytes).ok()?;
                    let gid = font.charmap().map(ch).filter(|g| g.to_u32() != 0)?;
                    draw_glyph_with_trm(
                        &font,
                        gid,
                        zero_trm,
                        ZERO_CROP,
                        norm_rotate_deg,
                        Some(if is_bold { 700.0 } else { 400.0 }),
                        Some(is_italic),
                    )
                };
                if let Some(resolved) = resolve_bundled_fallback(scope.fallback_primary, ch)
                    && let Some(drawn) = try_draw_bundled(bundled_font_ttf_bytes(resolved))
                {
                    return Some(drawn);
                }
                for symbol_bytes in [
                    bundled_outline_ttf(Some(Std14Font::Symbol), false, false, false, false),
                    bundled_outline_ttf(Some(Std14Font::ZapfDingbats), false, false, false, false),
                ] {
                    if let Some(drawn) = try_draw_bundled(symbol_bytes) {
                        return Some(drawn);
                    }
                }
                None
            })
            .or_else(|| {
                let prov = self.provider.as_ref()?;
                let req_bold = override_bold.unwrap_or(false);
                let req_italic = override_italic.unwrap_or(false);
                let fallback_bytes =
                    prov.resolve_fallback_ttf(&scope.requested_font_key, req_bold, req_italic, ch)?;
                let font = FontRef::new(fallback_bytes.as_ref()).ok()?;
                let gid = font.charmap().map(ch)?;
                draw_glyph_with_trm(
                    &font,
                    gid,
                    zero_trm,
                    ZERO_CROP,
                    norm_rotate_deg,
                    Some(if req_bold { 700.0 } else { 400.0 }),
                    Some(req_italic),
                )
            });

        // Strictly monotonic `alloc_outline_id` ensures clearing `local_outline_cache`
        // at capacity never silently collides with previously synced host outline IDs.
        // Never allocate an outline ID for negative (`None`) cache entries.
        let glyph = ops.map(|ops| {
            let outline_id = self.alloc_outline_id();
            Arc::new(GlyphOutline { outline_id, ops })
        });
        if self.local_outline_cache_entries >= MAX_LOCAL_OUTLINE_CACHE_ENTRIES {
            self.local_outline_style_index.clear();
            self.local_outline_buckets.clear();
            self.local_outline_cache_entries = 0;
            self.local_outline_cache_epoch = self.local_outline_cache_epoch.wrapping_add(1);
            scope.bucket_idx = self.ensure_style_bucket(&scope.style_key);
            scope.epoch = self.local_outline_cache_epoch;
        }
        if self.local_outline_buckets[scope.bucket_idx]
            .insert(glyph_key, glyph.as_ref().map(Arc::clone))
            .is_none()
        {
            self.local_outline_cache_entries += 1;
        }
        glyph
    }

    /// Builds an origin-relative visual-space `GlyphOutline` (with `crop_box` offset and
    /// `(trm.e, trm.f)` translation removed) using embedded PDF font bytes first,
    /// falling back to bundled Liberation outlines or platform `SystemFontProvider`.
    /// Callers position the outline at draw time by translating to `(x_pt, baseline_pt)`.
    #[allow(clippy::too_many_arguments)]
    pub fn build_outline_trm(
        &mut self,
        font_key: &str,
        raw_code: Option<u32>,
        ch: char,
        trm: PdfMatrix,
        _crop_box: [f32; 4],
        rotate_deg: i32,
        override_bold: Option<bool>,
        override_italic: Option<bool>,
    ) -> Option<Arc<GlyphOutline>> {
        let font_handle = self.get_arc(font_key);
        let mut scope = self.outline_style_scope(
            font_key,
            font_handle,
            trm,
            rotate_deg,
            override_bold,
            override_italic,
        );
        self.build_outline_in_scope(&mut scope, raw_code, ch)
    }
}

/// Inserts `(s, e, w)` into `ranges`, keeping `ranges` sorted by `start` and strictly disjoint
/// while preserving first-match precedence for any overlapping `/W` range entries.
fn insert_cid_width_range(ranges: &mut Vec<(u32, u32, f32)>, s: u32, e: u32, w: f32) {
    if e < s {
        return;
    }
    if ranges.last().is_none_or(|&(_, prev_e, _)| s > prev_e) {
        ranges.push((s, e, w));
        return;
    }
    let mut cur_s = s;
    let mut idx = ranges.partition_point(|&(_, existing_e, _)| existing_e < cur_s);
    while idx < ranges.len() && cur_s <= e {
        let (ex_s, ex_e, _) = ranges[idx];
        if ex_s > e {
            break;
        }
        if cur_s < ex_s {
            ranges.insert(idx, (cur_s, ex_s - 1, w));
            idx += 1;
        }
        if ex_e >= e {
            return;
        }
        cur_s = ex_e + 1;
        idx += 1;
    }
    if cur_s <= e {
        ranges.insert(idx, (cur_s, e, w));
    }
}

/// Binary searches sorted, disjoint `(start, end, width)` CID width ranges in O(log R).
#[inline]
fn lookup_cid_width_range(ranges: &[(u32, u32, f32)], width_key: u32) -> Option<f32> {
    let idx = ranges.partition_point(|&(start, _, _)| start <= width_key);
    let &(start, end, w) = ranges.get(idx.checked_sub(1)?)?;
    (start..=end).contains(&width_key).then_some(w)
}

/// Parses ISO 32000-1 §9.7.4.3 Type0 `/W` array:
/// - `c [w1 w2 ... wn]`
/// - `c_first c_last w`
fn parse_type0_w_array(
    arr: &[CosValue],
    reader: &PdfDocumentReader,
    pdf: &[u8],
    widths: &mut HashMap<u32, f32>,
    ranges: &mut Vec<(u32, u32, f32)>,
) {
    let mut i = 0;
    while i + 1 < arr.len() {
        let Some(c_first) = arr[i].as_int() else {
            i += 1;
            continue;
        };
        let next = reader
            .resolve_cow(pdf, &arr[i + 1])
            .unwrap_or(Cow::Borrowed(&arr[i + 1]));
        if let Some(sub_arr) = next.as_array() {
            for (k, w_val) in sub_arr.iter().enumerate() {
                if let Some(w) = w_val.as_f32() {
                    widths.insert((c_first.max(0) as u32).saturating_add(k as u32), w);
                }
            }
            i += 2;
        } else if i + 2 < arr.len() {
            if let (Some(c_last), Some(w)) = (next.as_int(), arr[i + 2].as_f32()) {
                let s = c_first.max(0) as u32;
                let e = c_last.max(0) as u32;
                if e >= s {
                    if e - s <= 256 {
                        for c in s..=e {
                            widths.insert(c, w);
                        }
                    } else {
                        insert_cid_width_range(ranges, s, e, w);
                    }
                }
            }
            i += 3;
        } else {
            break;
        }
    }
}

/// Parses PDF Simple font `/Encoding` (either `/WinAnsiEncoding`, `/MacRomanEncoding`,
/// `/StandardEncoding`, or a dictionary with `/BaseEncoding` + `/Differences`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum GlyphOutlineState {
    VisibleOutline,
    Bitmap,
    NonVisible,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum UnicodeMappingClass {
    ValidNonPua,
    SymbolPua(u8),
    OtherPua,
    Invalid,
}

fn classify_unicode_mapping(dst: &str) -> UnicodeMappingClass {
    if dst.is_empty() {
        return UnicodeMappingClass::Invalid;
    }
    let mut chars = dst.chars();
    if let (Some(ch), None) = (chars.next(), chars.next()) {
        if let Some(sym_b) = ms_symbol_pua_byte(ch) {
            return UnicodeMappingClass::SymbolPua(sym_b);
        }
        if is_pua_char(ch) {
            return UnicodeMappingClass::OtherPua;
        }
        return if is_valid_pdf_unicode_char(ch) {
            UnicodeMappingClass::ValidNonPua
        } else {
            UnicodeMappingClass::Invalid
        };
    }
    let mut has_other_pua = false;
    for ch in dst.chars() {
        if !is_valid_pdf_unicode_char(ch) || ms_symbol_pua_byte(ch).is_some() {
            return UnicodeMappingClass::Invalid;
        }
        if is_pua_char(ch) {
            has_other_pua = true;
        }
    }
    if has_other_pua {
        UnicodeMappingClass::OtherPua
    } else {
        UnicodeMappingClass::ValidNonPua
    }
}

fn is_sfnt_gid_outline_visible(font: &FontRef<'_>, gid: GlyphId) -> bool {
    let Some(glyph) = font.outline_glyphs().get(gid) else {
        return false;
    };
    struct VisibilityPen {
        has_segment: bool,
        min_x: f32,
        max_x: f32,
        min_y: f32,
        max_y: f32,
    }
    impl VisibilityPen {
        fn record_pt(&mut self, x: f32, y: f32) {
            self.min_x = self.min_x.min(x);
            self.max_x = self.max_x.max(x);
            self.min_y = self.min_y.min(y);
            self.max_y = self.max_y.max(y);
        }
    }
    impl OutlinePen for VisibilityPen {
        fn move_to(&mut self, x: f32, y: f32) {
            self.record_pt(x, y);
        }
        fn line_to(&mut self, x: f32, y: f32) {
            self.has_segment = true;
            self.record_pt(x, y);
        }
        fn quad_to(&mut self, cx0: f32, cy0: f32, x: f32, y: f32) {
            self.has_segment = true;
            self.record_pt(cx0, cy0);
            self.record_pt(x, y);
        }
        fn curve_to(&mut self, cx0: f32, cy0: f32, cx1: f32, cy1: f32, x: f32, y: f32) {
            self.has_segment = true;
            self.record_pt(cx0, cy0);
            self.record_pt(cx1, cy1);
            self.record_pt(x, y);
        }
        fn close(&mut self) {}
    }
    let mut pen = VisibilityPen {
        has_segment: false,
        min_x: f32::INFINITY,
        max_x: f32::NEG_INFINITY,
        min_y: f32::INFINITY,
        max_y: f32::NEG_INFINITY,
    };
    if glyph
        .draw(
            DrawSettings::unhinted(Size::new(1000.0), LocationRef::default()),
            &mut pen,
        )
        .is_err()
    {
        return false;
    }
    pen.has_segment && (pen.max_x > pen.min_x || pen.max_y > pen.min_y)
}

type SimpleEncodingTables = (
    HashMap<u8, char>,
    HashMap<u8, String>,
    HashMap<char, u8>,
    HashMap<u8, String>,
    HashMap<u8, char>,
    SimpleEncodingBase,
);

#[allow(clippy::too_many_arguments)]
fn parse_simple_encoding(
    enc_val: Option<&CosValue>,
    std14: Option<Std14Font>,
    is_type3: bool,
    is_symbolic: bool,
    use_builtin_encoding: bool,
    to_unicode: &HashMap<Vec<u8>, String>,
    reader: &PdfDocumentReader,
    pdf: &[u8],
) -> SimpleEncodingTables {
    let mut c2u = HashMap::with_capacity(256);
    let mut c2unicode = HashMap::with_capacity(256);
    let mut u2c = HashMap::with_capacity(256);
    let mut c2name = HashMap::new();
    let mut c2pua = HashMap::new();

    let std14_base = match std14 {
        Some(Std14Font::Symbol) => Some(SimpleEncodingBase::Symbol),
        Some(Std14Font::ZapfDingbats) => Some(SimpleEncodingBase::ZapfDingbats),
        _ => None,
    };

    let encoding_base = match enc_val {
        Some(CosValue::Name(n)) => match n.as_str() {
            "MacRomanEncoding" => SimpleEncodingBase::MacRoman,
            "MacExpertEncoding" => SimpleEncodingBase::MacExpert,
            "StandardEncoding" => SimpleEncodingBase::Standard,
            "WinAnsiEncoding" => SimpleEncodingBase::WinAnsi,
            _ => SimpleEncodingBase::CustomOnly,
        },
        Some(CosValue::Dict(d)) => match d.get("BaseEncoding").and_then(|v| v.as_name()) {
            Some("MacRomanEncoding") => SimpleEncodingBase::MacRoman,
            Some("MacExpertEncoding") => SimpleEncodingBase::MacExpert,
            Some("StandardEncoding") => SimpleEncodingBase::Standard,
            Some("WinAnsiEncoding") => SimpleEncodingBase::WinAnsi,
            Some(_) => SimpleEncodingBase::CustomOnly,
            None if use_builtin_encoding => SimpleEncodingBase::CustomOnly,
            None => std14_base.unwrap_or(if is_type3 || is_symbolic {
                SimpleEncodingBase::CustomOnly
            } else {
                SimpleEncodingBase::Standard
            }),
        },
        _ if use_builtin_encoding => SimpleEncodingBase::CustomOnly,
        _ => std14_base.unwrap_or(if is_type3 || is_symbolic {
            SimpleEncodingBase::CustomOnly
        } else {
            SimpleEncodingBase::Standard
        }),
    };

    if encoding_base != SimpleEncodingBase::CustomOnly {
        for byte in 0u8..=255 {
            let ch_opt = match encoding_base {
                SimpleEncodingBase::MacRoman => decode_macroman_opt(byte),
                SimpleEncodingBase::MacExpert => {
                    mac_expert_glyph_name(byte).and_then(glyph_name_to_char)
                }
                SimpleEncodingBase::Standard => decode_standard_encoding(byte),
                SimpleEncodingBase::WinAnsi => decode_winansi_opt(byte),
                SimpleEncodingBase::Symbol => decode_symbol_encoding(byte),
                SimpleEncodingBase::ZapfDingbats => decode_zapf_dingbats_encoding(byte),
                SimpleEncodingBase::CustomOnly => None,
            };
            if let Some(ch) = ch_opt {
                if is_pua_char(ch) {
                    c2pua.insert(byte, ch);
                } else if is_valid_pdf_unicode_char(ch) {
                    c2u.insert(byte, ch);
                    c2unicode.insert(byte, ch.to_string());
                    let canonical = u2c.entry(ch).or_insert(byte);
                    if encoding_base == SimpleEncodingBase::WinAnsi
                        && encode_winansi(ch) == Some(byte)
                    {
                        *canonical = byte;
                    }
                }
            }
        }
    }

    if let Some(CosValue::Dict(enc_dict)) = enc_val
        && let Some(diffs_val) = enc_dict
            .get("Differences")
            .and_then(|v| reader.resolve_cow(pdf, v))
        && let Some(arr) = diffs_val.as_array()
    {
        let mut cur_code: i64 = 0;
        let mut glyph_name_cache: HashMap<&str, Option<String>> = HashMap::new();
        for item in arr {
            match item {
                CosValue::Int(n) => cur_code = *n,
                CosValue::Name(glyph_name) => {
                    if (0..=255).contains(&cur_code) {
                        let b = cur_code as u8;
                        c2name.insert(b, glyph_name.clone());
                        c2unicode.remove(&b);
                        c2pua.remove(&b);
                        if let Some(old_ch) = c2u.remove(&b)
                            && u2c.get(&old_ch) == Some(&b)
                        {
                            u2c.remove(&old_ch);
                        }
                        if is_type3 && to_unicode.contains_key(&[b][..]) {
                            cur_code += 1;
                            continue;
                        }
                        let resolved = glyph_name_cache
                            .entry(glyph_name.as_str())
                            .or_insert_with(|| glyph_name_to_unicode(glyph_name));
                        if let Some(uni) = resolved.as_ref() {
                            match classify_unicode_mapping(uni) {
                                UnicodeMappingClass::ValidNonPua => {
                                    c2unicode.insert(b, uni.clone());
                                    if uni.chars().count() == 1
                                        && let Some(ch) = uni.chars().next()
                                    {
                                        c2u.insert(b, ch);
                                        u2c.insert(ch, b);
                                    }
                                }
                                UnicodeMappingClass::SymbolPua(sym_b) => {
                                    c2pua.insert(
                                        b,
                                        char::from_u32(0xF000 | sym_b as u32).unwrap_or('\u{F000}'),
                                    );
                                }
                                UnicodeMappingClass::OtherPua => {
                                    if uni.chars().count() == 1
                                        && let Some(ch) = uni.chars().next()
                                    {
                                        c2pua.insert(b, ch);
                                    }
                                }
                                UnicodeMappingClass::Invalid => {}
                            }
                        }
                    }
                    cur_code += 1;
                }
                _ => {}
            }
        }
    }

    (c2u, c2unicode, u2c, c2name, c2pua, encoding_base)
}

fn extract_font_descriptor(
    dict: Option<&BTreeMap<String, CosValue>>,
    descendant_dict: Option<&BTreeMap<String, CosValue>>,
    reader: &PdfDocumentReader,
    pdf: &[u8],
) -> Option<BTreeMap<String, CosValue>> {
    let descriptor_val = descendant_dict
        .and_then(|d| d.get("FontDescriptor"))
        .or_else(|| dict.and_then(|d| d.get("FontDescriptor")))?;
    match reader.resolve_cow(pdf, descriptor_val)? {
        Cow::Owned(v) => v.into_dict(),
        Cow::Borrowed(v) => v.as_dict().cloned(),
    }
}

fn extract_embedded_font_program(
    descriptor: &BTreeMap<String, CosValue>,
    reader: &PdfDocumentReader,
    pdf: &[u8],
) -> Option<Arc<[u8]>> {
    // Support TrueType (`/FontFile2`), CFF/OpenType (`/FontFile3`), and Type 1 (`/FontFile`)
    for key in ["FontFile2", "FontFile3", "FontFile"] {
        if let Some(font_file_ref) = descriptor.get(key)
            && let Some(stream) = reader.resolve(pdf, font_file_ref)
            && let Ok(bytes) = reader.decode_stream(pdf, &stream)
            && !bytes.is_empty()
        {
            return Some(Arc::from(bytes));
        }
    }
    None
}

#[derive(Debug, Clone)]
enum ParsedType3Proc {
    Outline(Arc<[OutlineOp]>),
    Bitmap,
    Empty,
}

const MAX_TYPE3_CHARPROC_BYTES: usize = 512 * 1024;
const MAX_TYPE3_OPERANDS: usize = 256;
const MAX_TYPE3_CTM_DEPTH: usize = 64;
const MAX_TYPE3_PATH_OPS: usize = 16_384;
const MAX_TYPE3_TOKENS: usize = 65_536;

/// Parses a PDF Type 3 `/CharProcs` glyph stream (ISO 32000-1 §9.6.5) into glyph-space vector
/// `OutlineOp`s (handling `m`, `l`, `c`, `v`, `y`, `re`, `h`, `q`/`Q`/`cm`, and flagging inline
/// images `BI` or XObjects `Do` as bitmap/non-vector).
fn parse_type3_char_proc(stream: &[u8]) -> ParsedType3Proc {
    if stream.len() > MAX_TYPE3_CHARPROC_BYTES {
        return ParsedType3Proc::Empty;
    }

    let mut lex = Lexer::new(stream, 0);
    let mut operands: Vec<CosValue> = Vec::with_capacity(8);
    let mut ctm_stack: Vec<PdfMatrix> = vec![PdfMatrix::default()];
    let mut painted_ops: Vec<OutlineOp> = Vec::new();
    let mut cur_path: Vec<OutlineOp> = Vec::new();
    let mut cur_pt: (f32, f32) = (0.0, 0.0);
    let mut tokens: usize = 0;

    let path_budget_exceeded = |painted_len: usize, cur_len: usize, add: usize| {
        painted_len.saturating_add(cur_len).saturating_add(add) > MAX_TYPE3_PATH_OPS
    };

    while lex.pos < stream.len() {
        lex.skip_ws_and_comments();
        if lex.pos >= stream.len() {
            break;
        }
        tokens += 1;
        if tokens > MAX_TYPE3_TOKENS {
            return ParsedType3Proc::Empty;
        }
        let b = stream[lex.pos];
        if b.is_ascii_alphabetic() || matches!(b, b'\'' | b'"' | b'*') {
            let start = lex.pos;
            while lex.pos < stream.len()
                && !is_pdf_ws(stream[lex.pos])
                && !is_pdf_delim(stream[lex.pos])
            {
                lex.pos += 1;
            }
            let op = std::str::from_utf8(&stream[start..lex.pos]).unwrap_or("");
            let ctm = *ctm_stack.last().unwrap_or(&PdfMatrix::default());
            match op {
                "BI" | "Do" => return ParsedType3Proc::Bitmap,
                "q" => {
                    if ctm_stack.len() >= MAX_TYPE3_CTM_DEPTH {
                        return ParsedType3Proc::Empty;
                    }
                    ctm_stack.push(ctm);
                }
                "Q" => {
                    if ctm_stack.len() > 1 {
                        ctm_stack.pop();
                    }
                }
                "cm" if operands.len() >= 6 => {
                    let n = operands.len();
                    let m = PdfMatrix {
                        a: operands[n - 6].as_f32().unwrap_or(1.0),
                        b: operands[n - 5].as_f32().unwrap_or(0.0),
                        c: operands[n - 4].as_f32().unwrap_or(0.0),
                        d: operands[n - 3].as_f32().unwrap_or(1.0),
                        e: operands[n - 2].as_f32().unwrap_or(0.0),
                        f: operands[n - 1].as_f32().unwrap_or(0.0),
                    };
                    if let Some(top) = ctm_stack.last_mut() {
                        *top = m.concat(*top);
                    }
                }
                "m" if operands.len() >= 2 => {
                    if path_budget_exceeded(painted_ops.len(), cur_path.len(), 1) {
                        return ParsedType3Proc::Empty;
                    }
                    let n = operands.len();
                    let x = operands[n - 2].as_f32().unwrap_or(0.0);
                    let y = operands[n - 1].as_f32().unwrap_or(0.0);
                    cur_pt = (x, y);
                    let (gx, gy) = ctm.transform_point(x, y);
                    cur_path.push(OutlineOp::MoveTo(gx, gy));
                }
                "l" if operands.len() >= 2 => {
                    if path_budget_exceeded(painted_ops.len(), cur_path.len(), 1) {
                        return ParsedType3Proc::Empty;
                    }
                    let n = operands.len();
                    let x = operands[n - 2].as_f32().unwrap_or(0.0);
                    let y = operands[n - 1].as_f32().unwrap_or(0.0);
                    cur_pt = (x, y);
                    let (gx, gy) = ctm.transform_point(x, y);
                    cur_path.push(OutlineOp::LineTo(gx, gy));
                }
                "c" if operands.len() >= 6 => {
                    if path_budget_exceeded(painted_ops.len(), cur_path.len(), 1) {
                        return ParsedType3Proc::Empty;
                    }
                    let n = operands.len();
                    let x1 = operands[n - 6].as_f32().unwrap_or(0.0);
                    let y1 = operands[n - 5].as_f32().unwrap_or(0.0);
                    let x2 = operands[n - 4].as_f32().unwrap_or(0.0);
                    let y2 = operands[n - 3].as_f32().unwrap_or(0.0);
                    let x3 = operands[n - 2].as_f32().unwrap_or(0.0);
                    let y3 = operands[n - 1].as_f32().unwrap_or(0.0);
                    cur_pt = (x3, y3);
                    let (g1x, g1y) = ctm.transform_point(x1, y1);
                    let (g2x, g2y) = ctm.transform_point(x2, y2);
                    let (g3x, g3y) = ctm.transform_point(x3, y3);
                    cur_path.push(OutlineOp::CubicTo(g1x, g1y, g2x, g2y, g3x, g3y));
                }
                "v" if operands.len() >= 4 => {
                    if path_budget_exceeded(painted_ops.len(), cur_path.len(), 1) {
                        return ParsedType3Proc::Empty;
                    }
                    let n = operands.len();
                    let (x1, y1) = cur_pt;
                    let x2 = operands[n - 4].as_f32().unwrap_or(0.0);
                    let y2 = operands[n - 3].as_f32().unwrap_or(0.0);
                    let x3 = operands[n - 2].as_f32().unwrap_or(0.0);
                    let y3 = operands[n - 1].as_f32().unwrap_or(0.0);
                    cur_pt = (x3, y3);
                    let (g1x, g1y) = ctm.transform_point(x1, y1);
                    let (g2x, g2y) = ctm.transform_point(x2, y2);
                    let (g3x, g3y) = ctm.transform_point(x3, y3);
                    cur_path.push(OutlineOp::CubicTo(g1x, g1y, g2x, g2y, g3x, g3y));
                }
                "y" if operands.len() >= 4 => {
                    if path_budget_exceeded(painted_ops.len(), cur_path.len(), 1) {
                        return ParsedType3Proc::Empty;
                    }
                    let n = operands.len();
                    let x1 = operands[n - 4].as_f32().unwrap_or(0.0);
                    let y1 = operands[n - 3].as_f32().unwrap_or(0.0);
                    let x3 = operands[n - 2].as_f32().unwrap_or(0.0);
                    let y3 = operands[n - 1].as_f32().unwrap_or(0.0);
                    cur_pt = (x3, y3);
                    let (g1x, g1y) = ctm.transform_point(x1, y1);
                    let (g3x, g3y) = ctm.transform_point(x3, y3);
                    cur_path.push(OutlineOp::CubicTo(g1x, g1y, g3x, g3y, g3x, g3y));
                }
                "re" if operands.len() >= 4 => {
                    if path_budget_exceeded(painted_ops.len(), cur_path.len(), 5) {
                        return ParsedType3Proc::Empty;
                    }
                    let n = operands.len();
                    let x = operands[n - 4].as_f32().unwrap_or(0.0);
                    let y = operands[n - 3].as_f32().unwrap_or(0.0);
                    let w = operands[n - 2].as_f32().unwrap_or(0.0);
                    let h = operands[n - 1].as_f32().unwrap_or(0.0);
                    cur_pt = (x, y);
                    let corners = [(x, y), (x + w, y), (x + w, y + h), (x, y + h)];
                    for (ci, &(cx, cy)) in corners.iter().enumerate() {
                        let (gx, gy) = ctm.transform_point(cx, cy);
                        if ci == 0 {
                            cur_path.push(OutlineOp::MoveTo(gx, gy));
                        } else {
                            cur_path.push(OutlineOp::LineTo(gx, gy));
                        }
                    }
                    cur_path.push(OutlineOp::Close);
                }
                "h" => {
                    if path_budget_exceeded(painted_ops.len(), cur_path.len(), 1) {
                        return ParsedType3Proc::Empty;
                    }
                    cur_path.push(OutlineOp::Close);
                }
                "f" | "F" | "f*" | "B" | "B*" | "b" | "b*" | "S" | "s" => {
                    if !cur_path.is_empty() {
                        if matches!(op, "b" | "b*" | "s") {
                            if path_budget_exceeded(painted_ops.len(), cur_path.len(), 1) {
                                return ParsedType3Proc::Empty;
                            }
                            cur_path.push(OutlineOp::Close);
                        }
                        painted_ops.append(&mut cur_path);
                    }
                }
                "n" => {
                    cur_path.clear();
                }
                _ => {}
            }
            operands.clear();
        } else if let Some(val) = lex.read_content_object() {
            if operands.len() >= MAX_TYPE3_OPERANDS {
                return ParsedType3Proc::Empty;
            }
            operands.push(val);
        } else {
            lex.pos += 1;
        }
    }

    if painted_ops.is_empty() {
        ParsedType3Proc::Empty
    } else {
        ParsedType3Proc::Outline(painted_ops.into())
    }
}

/// Maximum total `/ToUnicode` CMap entries parsed across all `beginbfchar` and
/// `beginbfrange` sections in a single font stream.
const MAX_TOUNICODE_MAPPINGS: usize = 65_536;

fn record_tounicode_mapping(
    src: Vec<u8>,
    dst: String,
    to_unicode: &mut HashMap<Vec<u8>, String>,
    tounicode_symbol_pua: &mut HashMap<Vec<u8>, u8>,
    tounicode_other_pua: &mut HashMap<Vec<u8>, String>,
    tounicode_code_order: &mut Vec<(u8, u32)>,
) {
    if src.is_empty() || dst.is_empty() {
        return;
    }
    match classify_unicode_mapping(&dst) {
        UnicodeMappingClass::ValidNonPua => {
            if src.len() <= 4 && dst.len() <= 4 && dst.chars().count() == 1 {
                tounicode_code_order.push((src.len() as u8, bytes_to_u32(&src)));
            }
            to_unicode.insert(src, dst);
        }
        UnicodeMappingClass::SymbolPua(sym_b) => {
            tounicode_symbol_pua.insert(src, sym_b);
        }
        UnicodeMappingClass::OtherPua => {
            if src.len() <= 4 && dst.len() <= 4 && dst.chars().count() == 1 {
                tounicode_code_order.push((src.len() as u8, bytes_to_u32(&src)));
            }
            tounicode_other_pua.insert(src, dst);
        }
        UnicodeMappingClass::Invalid => {}
    }
}

/// Parses standard PDF `/ToUnicode` CMap `beginbfchar` and `beginbfrange` sections
/// (including single-line CMaps and multi-line array targets `[<XXXX> <YYYY> ...]`).
/// Routes valid non-PUA mappings into `to_unicode`, legacy Microsoft symbol PUA (`F000..F0FF`)
/// into `tounicode_symbol_pua`, non-symbol PUA into `tounicode_other_pua`, and drops invalid
/// controls (`U+0000..U+001F` except `\t`/`\n`, C1 controls, `U+FFFD`, noncharacters).
fn parse_tounicode_cmap(
    cmap_bytes: &[u8],
    to_unicode: &mut HashMap<Vec<u8>, String>,
    tounicode_symbol_pua: &mut HashMap<Vec<u8>, u8>,
    tounicode_other_pua: &mut HashMap<Vec<u8>, String>,
    tounicode_code_order: &mut Vec<(u8, u32)>,
) {
    let text = String::from_utf8_lossy(cmap_bytes);
    let mut total_mappings = 0usize;

    let mut rest = text.as_ref();
    while let Some(start_idx) = rest.find("beginbfchar") {
        let after_begin = &rest[start_idx + "beginbfchar".len()..];
        let Some(end_idx) = after_begin.find("endbfchar") else {
            break;
        };
        let body = &after_begin[..end_idx];
        let hexes = extract_angle_hexes(body);
        for pair in hexes.as_chunks::<2>().0 {
            if total_mappings >= MAX_TOUNICODE_MAPPINGS {
                return;
            }
            total_mappings += 1;
            let src = decode_ascii_hex(pair[0].as_bytes());
            let dst = decode_utf16be(&decode_ascii_hex(pair[1].as_bytes()));
            record_tounicode_mapping(
                src,
                dst,
                to_unicode,
                tounicode_symbol_pua,
                tounicode_other_pua,
                tounicode_code_order,
            );
        }
        rest = &after_begin[end_idx + "endbfchar".len()..];
    }

    let mut rest = text.as_ref();
    while let Some(start_idx) = rest.find("beginbfrange") {
        let after_begin = &rest[start_idx + "beginbfrange".len()..];
        let Some(end_idx) = after_begin.find("endbfrange") else {
            break;
        };
        let body = &after_begin[..end_idx];
        let tokens = tokenize_bfrange_body(body);
        let mut ti = 0usize;
        while ti + 2 < tokens.len() {
            let (CmapTok::Hex(start_hex), CmapTok::Hex(end_hex)) = (&tokens[ti], &tokens[ti + 1])
            else {
                ti += 1;
                continue;
            };
            let start_b = decode_ascii_hex(start_hex.as_bytes());
            let end_b = decode_ascii_hex(end_hex.as_bytes());
            ti += 2;

            if start_b.len() != end_b.len() || start_b.is_empty() || start_b.len() > 2 {
                continue;
            }
            let start_n = bytes_to_u32(&start_b);
            let end_n = bytes_to_u32(&end_b);

            match tokens.get(ti) {
                Some(CmapTok::LBracket) => {
                    ti += 1;
                    let mut offset = 0u32;
                    while ti < tokens.len() {
                        match &tokens[ti] {
                            CmapTok::RBracket => {
                                ti += 1;
                                break;
                            }
                            CmapTok::Hex(dst_hex) => {
                                let code = start_n.saturating_add(offset);
                                if code <= end_n {
                                    if total_mappings >= MAX_TOUNICODE_MAPPINGS {
                                        return;
                                    }
                                    total_mappings += 1;
                                    let src = if start_b.len() == 2 {
                                        vec![(code >> 8) as u8, (code & 0xFF) as u8]
                                    } else {
                                        vec![code as u8]
                                    };
                                    let dst = decode_utf16be(&decode_ascii_hex(dst_hex.as_bytes()));
                                    record_tounicode_mapping(
                                        src,
                                        dst,
                                        to_unicode,
                                        tounicode_symbol_pua,
                                        tounicode_other_pua,
                                        tounicode_code_order,
                                    );
                                }
                                offset = offset.saturating_add(1);
                                ti += 1;
                            }
                            CmapTok::LBracket => {
                                ti += 1;
                            }
                        }
                    }
                }
                Some(CmapTok::Hex(dst_hex)) => {
                    ti += 1;
                    let dst_b = decode_ascii_hex(dst_hex.as_bytes());
                    if !dst_b.is_empty() {
                        let base_str = decode_utf16be(&dst_b);
                        if let Some((last_idx, last_ch)) = base_str.char_indices().next_back() {
                            let prefix = &base_str[..last_idx];
                            let mut dst_cp_opt = Some(last_ch as u32);
                            for code in start_n..=end_n.min(start_n + 4096) {
                                if total_mappings >= MAX_TOUNICODE_MAPPINGS {
                                    return;
                                }
                                total_mappings += 1;
                                let src = if start_b.len() == 2 {
                                    vec![(code >> 8) as u8, (code & 0xFF) as u8]
                                } else {
                                    vec![code as u8]
                                };
                                if let Some(dst_cp) = dst_cp_opt {
                                    if let Some(ch) = char::from_u32(dst_cp) {
                                        let dst = if prefix.is_empty() {
                                            ch.to_string()
                                        } else {
                                            let mut s =
                                                String::with_capacity(prefix.len() + ch.len_utf8());
                                            s.push_str(prefix);
                                            s.push(ch);
                                            s
                                        };
                                        record_tounicode_mapping(
                                            src,
                                            dst,
                                            to_unicode,
                                            tounicode_symbol_pua,
                                            tounicode_other_pua,
                                            tounicode_code_order,
                                        );
                                    }
                                    dst_cp_opt = dst_cp.checked_add(1);
                                }
                            }
                        }
                    }
                }
                _ => {
                    ti += 1;
                }
            }
        }
        rest = &after_begin[end_idx + "endbfrange".len()..];
    }
}

enum CmapTok<'a> {
    Hex(&'a str),
    LBracket,
    RBracket,
}

fn tokenize_bfrange_body(body: &str) -> Vec<CmapTok<'_>> {
    let mut out = Vec::new();
    let bytes = body.as_bytes();
    let mut i = 0usize;
    while i < bytes.len() {
        match bytes[i] {
            b'<' => {
                let start = i + 1;
                if let Some(rel) = body[start..].find('>') {
                    out.push(CmapTok::Hex(&body[start..start + rel]));
                    i = start + rel + 1;
                } else {
                    break;
                }
            }
            b'[' => {
                out.push(CmapTok::LBracket);
                i += 1;
            }
            b']' => {
                out.push(CmapTok::RBracket);
                i += 1;
            }
            _ => i += 1,
        }
    }
    out
}

fn extract_angle_hexes(line: &str) -> Vec<&str> {
    let mut out = Vec::new();
    let mut start = None;
    for (idx, ch) in line.char_indices() {
        if ch == '<' {
            start = Some(idx + 1);
        } else if ch == '>'
            && let Some(s) = start.take()
        {
            out.push(&line[s..idx]);
        }
    }
    out
}

fn bytes_to_u32(b: &[u8]) -> u32 {
    let mut v = 0u32;
    for &byte in b {
        v = (v << 8) | (byte as u32);
    }
    v
}

fn decode_utf16be(bytes: &[u8]) -> String {
    if bytes.len() == 1 {
        return (bytes[0] as char).to_string();
    }
    let units: Vec<u16> = bytes
        .as_chunks::<2>()
        .0
        .iter()
        .map(|&c| u16::from_be_bytes(c))
        .collect();
    String::from_utf16_lossy(&units)
}

/// Result of wrapping a bare CFF 1.0 stream (`/FontFile3` `/CIDFontType0C` or `/Type1C`) inside
/// a minimal valid OpenType `OTTO` SFNT container for `skrifa`.
pub(crate) struct WrappedCffSfnt {
    pub sfnt_bytes: Vec<u8>,
    pub cid_to_gid: HashMap<u32, u16>,
    pub char_to_gid: HashMap<char, u16>,
}

/// Parses a bare CFF 1.0 stream (`/FontFile3` `/CIDFontType0C` or `/Type1C`) with
/// `rustybuzz::ttf_parser::cff::Table`, populates `hmtx` from PDF `/Widths` / `/W` /
/// `/MissingWidth`, and wraps the verbatim CFF payload in a tag-sorted, 4-byte-aligned
/// `OTTO` SFNT container (`CFF `, `head`, `hhea`, `hmtx`, `maxp`).
pub(crate) fn wrap_bare_cff_as_sfnt(
    raw_cff: &[u8],
    widths_1000: &HashMap<u32, f32>,
    cid_width_ranges: &[(u32, u32, f32)],
    default_width_1000: f32,
    encoding_code_to_glyph_name: &HashMap<u8, String>,
    encoding_char_to_code: &HashMap<char, u8>,
) -> Option<WrappedCffSfnt> {
    let cff = rustybuzz::ttf_parser::cff::Table::parse(raw_cff)?;
    let num_glyphs = cff.number_of_glyphs();
    if num_glyphs == 0 {
        return None;
    }
    let sx = cff.matrix().sx.abs();
    let units_per_em = if sx > 1e-6 && sx.is_finite() {
        (1.0 / sx).round().clamp(16.0, 16384.0) as u16
    } else {
        1000
    };

    let is_cid =
        (1..num_glyphs).any(|g| cff.glyph_cid(rustybuzz::ttf_parser::GlyphId(g)).is_some());

    let mut cid_to_gid = HashMap::new();
    let mut char_to_gid = HashMap::new();
    let mut gid_widths_1000 = vec![default_width_1000.clamp(0.0, 4000.0); num_glyphs as usize];

    if is_cid {
        for gid_raw in 1..num_glyphs {
            if let Some(cid) = cff.glyph_cid(rustybuzz::ttf_parser::GlyphId(gid_raw)) {
                let cid_u32 = u32::from(cid);
                cid_to_gid.insert(cid_u32, gid_raw);
                let width = widths_1000
                    .get(&cid_u32)
                    .copied()
                    .or_else(|| lookup_cid_width_range(cid_width_ranges, cid_u32));
                if let Some(w) = width {
                    gid_widths_1000[gid_raw as usize] = w.clamp(0.0, 4000.0);
                }
            }
        }
    } else {
        // First map CFF built-in encoding codes (0..=255) -> PDF `/Widths`
        for code in 0u8..=255 {
            if let Some(gid) = cff.glyph_index(code) {
                let gid_idx = gid.0 as usize;
                if gid_idx > 0
                    && gid_idx < gid_widths_1000.len()
                    && let Some(&w) = widths_1000.get(&u32::from(code))
                {
                    gid_widths_1000[gid_idx] = w.clamp(0.0, 4000.0);
                }
            }
        }
        // Build reverse glyph_name -> PDF byte code map from `/Encoding` + `/Differences`
        let mut glyph_name_to_code: HashMap<&str, u32> =
            HashMap::with_capacity(encoding_code_to_glyph_name.len());
        for (&code, gname) in encoding_code_to_glyph_name {
            glyph_name_to_code
                .entry(gname.as_str())
                .or_insert(u32::from(code));
        }
        for gid_raw in 1..num_glyphs {
            if let Some(name) = cff.glyph_name(rustybuzz::ttf_parser::GlyphId(gid_raw)) {
                let ch_opt = glyph_name_to_char(name);
                if let Some(ch) = ch_opt {
                    char_to_gid.entry(ch).or_insert(gid_raw);
                }
                let pdf_code = glyph_name_to_code.get(name).copied().or_else(|| {
                    ch_opt.and_then(|ch| encoding_char_to_code.get(&ch).copied().map(u32::from))
                });
                if let Some(code) = pdf_code
                    && let Some(&w) = widths_1000.get(&code)
                {
                    gid_widths_1000[gid_raw as usize] = w.clamp(0.0, 4000.0);
                }
            }
        }
    }

    let sfnt_bytes = build_otto_sfnt(raw_cff, num_glyphs, units_per_em, &gid_widths_1000);
    Some(WrappedCffSfnt {
        sfnt_bytes,
        cid_to_gid,
        char_to_gid,
    })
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

fn build_otto_sfnt(
    cff_bytes: &[u8],
    num_glyphs: u16,
    upem: u16,
    gid_widths_1000: &[f32],
) -> Vec<u8> {
    // 1. `head` table (54 bytes)
    let mut head = vec![0u8; 54];
    head[0..2].copy_from_slice(&1u16.to_be_bytes());
    head[4..8].copy_from_slice(&0x0001_0000u32.to_be_bytes());
    head[12..16].copy_from_slice(&0x5F0F_3CF5u32.to_be_bytes());
    head[18..20].copy_from_slice(&upem.to_be_bytes());
    head[36..38].copy_from_slice(&(-1000i16).to_be_bytes());
    head[38..40].copy_from_slice(&(-500i16).to_be_bytes());
    head[40..42].copy_from_slice(&2000i16.to_be_bytes());
    head[42..44].copy_from_slice(&1500i16.to_be_bytes());
    head[46..48].copy_from_slice(&8u16.to_be_bytes());
    head[48..50].copy_from_slice(&2i16.to_be_bytes());

    // 2. `hhea` table (36 bytes)
    let mut hhea = vec![0u8; 36];
    hhea[0..2].copy_from_slice(&1u16.to_be_bytes());
    hhea[4..6].copy_from_slice(&800i16.to_be_bytes());
    hhea[6..8].copy_from_slice(&(-200i16).to_be_bytes());
    hhea[10..12].copy_from_slice(&upem.to_be_bytes());
    hhea[18..20].copy_from_slice(&1i16.to_be_bytes());
    hhea[34..36].copy_from_slice(&num_glyphs.to_be_bytes());

    // 3. `hmtx` table (num_glyphs * 4 bytes)
    let mut hmtx = Vec::with_capacity(num_glyphs as usize * 4);
    let scale = upem as f32 / 1000.0;
    for gid in 0..num_glyphs as usize {
        let w = gid_widths_1000.get(gid).copied().unwrap_or(500.0);
        let adv = (w * scale).round().clamp(0.0, u16::MAX as f32) as u16;
        hmtx.extend_from_slice(&adv.to_be_bytes());
        hmtx.extend_from_slice(&0i16.to_be_bytes());
    }

    // 4. `maxp` table (6 bytes, CFF version 0.5 = 0x00005000)
    let mut maxp = Vec::with_capacity(6);
    maxp.extend_from_slice(&0x0000_5000u32.to_be_bytes());
    maxp.extend_from_slice(&num_glyphs.to_be_bytes());

    // Strictly ASCII-sorted table records: "CFF ", "head", "hhea", "hmtx", "maxp"
    let tables: [(&[u8; 4], &[u8]); 5] = [
        (b"CFF ", cff_bytes),
        (b"head", &head),
        (b"hhea", &hhea),
        (b"hmtx", &hmtx),
        (b"maxp", &maxp),
    ];

    let num_tables = tables.len() as u16;
    let header_and_dir_len = 12usize + tables.len() * 16;
    let total_payload: usize = tables.iter().map(|(_, d)| (d.len() + 3) & !3).sum();
    let mut out = Vec::with_capacity(header_and_dir_len + total_payload);

    // SFNT Offset Table
    out.extend_from_slice(b"OTTO");
    out.extend_from_slice(&num_tables.to_be_bytes());
    out.extend_from_slice(&64u16.to_be_bytes()); // searchRange = 16 * 4
    out.extend_from_slice(&2u16.to_be_bytes()); // entrySelector = floor(log2(5))
    out.extend_from_slice(&16u16.to_be_bytes()); // rangeShift = 5*16 - 64

    let mut cur_offset = header_and_dir_len;
    for &(tag, data) in &tables {
        out.extend_from_slice(tag);
        out.extend_from_slice(&sfnt_checksum(data).to_be_bytes());
        out.extend_from_slice(&(cur_offset as u32).to_be_bytes());
        out.extend_from_slice(&(data.len() as u32).to_be_bytes());
        cur_offset += (data.len() + 3) & !3;
    }

    for &(_, data) in &tables {
        out.extend_from_slice(data);
        let pad = (4 - (data.len() & 3)) & 3;
        out.resize(out.len() + pad, 0);
    }

    out
}

fn validated_sfnt_gid(
    outlines: &skrifa::outline::OutlineGlyphCollection<'_>,
    num_glyphs: u32,
    gid_u32: u32,
) -> Option<GlyphId> {
    if gid_u32 == 0 || gid_u32 >= num_glyphs {
        return None;
    }
    let gid = GlyphId::new(gid_u32);
    outlines.get(gid).map(|_| gid)
}

fn lookup_unicode_cmap_gid(
    face: &rustybuzz::ttf_parser::Face<'_>,
    ch: char,
) -> Option<rustybuzz::ttf_parser::GlyphId> {
    face.tables()
        .cmap
        .into_iter()
        .flat_map(|c| c.subtables)
        .filter(|st| st.is_unicode())
        .find_map(|st| st.glyph_index(ch as u32).filter(|g| g.0 != 0))
}

fn lookup_macroman_cmap_gid(
    face: &rustybuzz::ttf_parser::Face<'_>,
    mac_byte: u8,
) -> Option<rustybuzz::ttf_parser::GlyphId> {
    use rustybuzz::ttf_parser::PlatformId;
    face.tables()
        .cmap
        .into_iter()
        .flat_map(|c| c.subtables)
        .filter(|st| st.platform_id == PlatformId::Macintosh && st.encoding_id == 0)
        .find_map(|st| st.glyph_index(mac_byte as u32).filter(|g| g.0 != 0))
}

fn lookup_symbol_cmap_gid(
    face: &rustybuzz::ttf_parser::Face<'_>,
    code_byte: u8,
) -> Option<rustybuzz::ttf_parser::GlyphId> {
    use rustybuzz::ttf_parser::PlatformId;
    face.tables()
        .cmap
        .into_iter()
        .flat_map(|c| c.subtables)
        .filter(|st| st.platform_id == PlatformId::Windows && st.encoding_id == 0)
        .find_map(|st| {
            // ISO 32000-1 §9.6.6.4 permits these four code ranges in a Symbol cmap.
            [0xF000, 0x0000, 0xF100, 0xF200]
                .into_iter()
                .find_map(|base| {
                    st.glyph_index(base + u32::from(code_byte))
                        .filter(|gid| gid.0 != 0)
                })
        })
}

/// Resolves `ch` to a non-`.notdef` GID inside an embedded TrueType `Face`, supporting Unicode
/// `cmap`, `(1,0)` MacRoman `cmap`, and `post` glyph names when `(3,1)` Unicode `cmap` was
/// stripped by a PDF subsetter.
pub(crate) fn resolve_embedded_ttf_gid(
    face: &rustybuzz::ttf_parser::Face<'_>,
    ch: char,
) -> Option<rustybuzz::ttf_parser::GlyphId> {
    resolve_embedded_ttf_gid_cached(face, ch, &mut None)
}

pub(crate) fn resolve_embedded_ttf_gid_cached<'a>(
    face: &'a rustybuzz::ttf_parser::Face<'a>,
    ch: char,
    name_map: &mut Option<HashMap<&'a str, rustybuzz::ttf_parser::GlyphId>>,
) -> Option<rustybuzz::ttf_parser::GlyphId> {
    if let Some(gid) = lookup_unicode_cmap_gid(face, ch) {
        return Some(gid);
    }
    if let Some(mb) = encode_macroman(ch)
        && let Some(gid) = lookup_macroman_cmap_gid(face, mb)
    {
        return Some(gid);
    }
    let agl = char_to_agl_glyph_name(ch)?;
    let map = name_map.get_or_insert_with(|| {
        let count = face.number_of_glyphs();
        let mut m = HashMap::with_capacity(usize::from(count));
        for gid_raw in 1..count {
            let gid = rustybuzz::ttf_parser::GlyphId(gid_raw);
            if let Some(name) = face.glyph_name(gid) {
                m.entry(name).or_insert(gid);
            }
        }
        m
    });
    map.get(agl).copied()
}

/// Extracts `glyph_name -> GID` and `GID -> glyph_name` (from `post` v1/v2 or `CFF `), plus
/// `CFF` CID/char tables and reverse `cmap` lookups (`sfnt_gid_to_unicode`, `(3,0)` symbol PUA,
/// and deferred non-symbol PUA) when present inside an SFNT container (`TrueType` or `OTTO` CFF).
fn extract_sfnt_glyph_tables(
    face: &rustybuzz::ttf_parser::Face<'_>,
    cff_cid_to_gid: &mut HashMap<u32, u16>,
    cff_char_to_gid: &mut HashMap<char, u16>,
    gid_to_glyph_name: &mut HashMap<u16, String>,
    sfnt_gid_to_unicode: &mut HashMap<u16, char>,
    sfnt_gid_to_symbol_pua: &mut HashMap<u16, u8>,
    sfnt_gid_to_other_pua: &mut HashMap<u16, char>,
) -> HashMap<String, u16> {
    use rustybuzz::ttf_parser::PlatformId;
    let mut map = HashMap::new();
    let cff_table = face.tables().cff;
    let cff_is_cid = cff_table.as_ref().is_some_and(|cff| {
        (1..face.number_of_glyphs())
            .any(|g| cff.glyph_cid(rustybuzz::ttf_parser::GlyphId(g)).is_some())
    });

    for gid_raw in 1..face.number_of_glyphs() {
        let gid = rustybuzz::ttf_parser::GlyphId(gid_raw);
        if let Some(name) = face.glyph_name(gid)
            && !name.is_empty()
            && name != ".notdef"
        {
            map.entry(name.to_string()).or_insert(gid_raw);
            gid_to_glyph_name
                .entry(gid_raw)
                .or_insert_with(|| name.to_string());
            if cff_table.is_some()
                && !cff_is_cid
                && let Some(ch) = glyph_name_to_char(name)
            {
                cff_char_to_gid.entry(ch).or_insert(gid_raw);
            }
        }
        if let Some(cff) = cff_table.as_ref()
            && let Some(cid) = cff.glyph_cid(gid)
        {
            cff_cid_to_gid.entry(cid as u32).or_insert(gid_raw);
        }
    }

    if let Some(cmap) = face.tables().cmap {
        // Unicode subtables -> reverse GID -> lowest canonical Unicode scalar / symbol PUA / other PUA
        for st in cmap.subtables {
            if st.is_unicode() {
                st.codepoints(|cp| {
                    let Some(ch) = char::from_u32(cp) else {
                        return;
                    };
                    let Some(gid) = st.glyph_index(cp) else {
                        return;
                    };
                    if gid.0 == 0 {
                        return;
                    }
                    if let Some(sym_b) = ms_symbol_pua_byte(ch) {
                        sfnt_gid_to_symbol_pua
                            .entry(gid.0)
                            .and_modify(|prev| *prev = (*prev).min(sym_b))
                            .or_insert(sym_b);
                    } else if is_pua_char(ch) {
                        sfnt_gid_to_other_pua
                            .entry(gid.0)
                            .and_modify(|prev| {
                                if (ch as u32) < (*prev as u32) {
                                    *prev = ch;
                                }
                            })
                            .or_insert(ch);
                    } else if is_valid_pdf_unicode_char(ch) {
                        sfnt_gid_to_unicode
                            .entry(gid.0)
                            .and_modify(|prev| {
                                if (ch as u32) < (*prev as u32) {
                                    *prev = ch;
                                }
                            })
                            .or_insert(ch);
                    }
                });
            } else if st.platform_id == PlatformId::Windows && st.encoding_id == 0 {
                st.codepoints(|cp| {
                    let sym_b = if (0xF000..=0xF0FF).contains(&cp) {
                        (cp - 0xF000) as u8
                    } else if cp <= 0xFF {
                        cp as u8
                    } else {
                        return;
                    };
                    let Some(gid) = st.glyph_index(cp) else {
                        return;
                    };
                    if gid.0 != 0 {
                        sfnt_gid_to_symbol_pua
                            .entry(gid.0)
                            .and_modify(|prev| *prev = (*prev).min(sym_b))
                            .or_insert(sym_b);
                    }
                });
            } else if st.platform_id == PlatformId::Macintosh && st.encoding_id == 0 {
                for b in 0u8..=255 {
                    let Some(gid) = st.glyph_index(b as u32) else {
                        continue;
                    };
                    if gid.0 == 0 {
                        continue;
                    }
                    if let Some(ch) = decode_macroman_opt(b) {
                        if is_pua_char(ch) {
                            sfnt_gid_to_other_pua.entry(gid.0).or_insert(ch);
                        } else if is_valid_pdf_unicode_char(ch) {
                            sfnt_gid_to_unicode.entry(gid.0).or_insert(ch);
                        }
                    }
                }
            }
        }
    }

    map
}

enum SfntOutlines<'a> {
    Borrowed(&'a skrifa::outline::OutlineGlyphCollection<'a>),
    Owned(Box<skrifa::outline::OutlineGlyphCollection<'a>>),
}

impl<'a> SfntOutlines<'a> {
    #[inline]
    fn as_ref(&self) -> &skrifa::outline::OutlineGlyphCollection<'a> {
        match self {
            Self::Borrowed(outlines) => outlines,
            Self::Owned(outlines) => outlines,
        }
    }
}

fn sfnt_outlines_and_num_glyphs<'a>(
    cache: Option<&'a CachedSfntFace>,
    font: &FontRef<'a>,
) -> (SfntOutlines<'a>, u32) {
    let num_glyphs = cache.map(|c| c.num_glyphs()).unwrap_or_else(|| {
        font.maxp()
            .map(|m| m.num_glyphs() as u32)
            .unwrap_or(u16::MAX as u32)
    });
    let outlines = match cache.map(CachedSfntFace::skrifa_outlines) {
        Some(o) => SfntOutlines::Borrowed(o),
        None => SfntOutlines::Owned(Box::new(font.outline_glyphs())),
    };
    (outlines, num_glyphs)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::text::std14::bundled_pdf_font_resource_key;

    fn minimal_font_pdf(base_font: &str) -> Vec<u8> {
        let stream = b"BT /F1 12 Tf 72 700 Td (A) Tj ET\n";
        crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>"
                    .to_vec(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", stream)),
            (
                5,
                format!("<< /Type /Font /Subtype /Type1 /BaseFont /{base_font} >>").into_bytes(),
            ),
        ])
    }

    fn make_font_handle(resource_name: &str, base_font: &str) -> PdfFontHandle {
        let pdf = minimal_font_pdf(base_font);
        let reader = PdfDocumentReader::parse(&pdf).expect("parse minimal PDF");
        let font_dict = reader.read_object(&pdf, 5).expect("font dict object");
        PdfFontHandle::from_pdf_font_dict_with_source(
            resource_name,
            &font_dict,
            &reader,
            &pdf,
            None,
        )
    }

    fn make_subsetted_font_handle(resource_name: &str, base_font: &str) -> PdfFontHandle {
        let mut h = make_font_handle(resource_name, base_font);
        // Simulate a subsetted font whose encoding only maps ASCII 'A'.
        h.encoding_char_to_code.clear();
        h.encoding_char_to_code.insert('A', 0x41);
        h.encoding_base = SimpleEncodingBase::CustomOnly;
        h.is_subset = true;
        h
    }

    fn test_trm(tx: f32, ty: f32) -> PdfMatrix {
        PdfMatrix {
            a: 12.0,
            b: 0.0,
            c: 0.0,
            d: 12.0,
            e: tx,
            f: ty,
        }
    }

    #[test]
    fn resolve_bundled_fallback_cascades_with_style_and_bmp_guard() {
        let symbols = ['₹', '✓', '✗', '★'];
        for ch in symbols {
            // Liberation Sans does not contain these symbols, so cascade resolves to Inter or NotoSans.
            assert!(
                !bundled_font_supports_char(BundledFont::Std14(Std14Font::Helvetica), ch),
                "expected LiberationSans to lack U+{:04X}",
                ch as u32
            );
            let reg = resolve_bundled_fallback(BundledFont::Std14(Std14Font::Helvetica), ch)
                .expect("regular cascade resolves symbol");
            assert!(matches!(
                reg,
                BundledFont::InterRegular | BundledFont::NotoSansRegular
            ));

            let bold = resolve_bundled_fallback(BundledFont::Std14(Std14Font::TimesBold), ch)
                .expect("bold cascade resolves symbol");
            assert!(matches!(
                bold,
                BundledFont::InterBold | BundledFont::NotoSansBold
            ));

            let italic = resolve_bundled_fallback(BundledFont::Std14(Std14Font::TimesItalic), ch)
                .expect("italic cascade resolves symbol");
            assert!(matches!(
                italic,
                BundledFont::InterItalic | BundledFont::NotoSansRegular
            ));

            let bold_italic =
                resolve_bundled_fallback(BundledFont::Std14(Std14Font::HelveticaBoldOblique), ch)
                    .expect("bold-italic cascade resolves symbol");
            assert!(matches!(
                bold_italic,
                BundledFont::InterBoldItalic | BundledFont::NotoSansBold
            ));
        }

        // Primary face is preferred when it already supports the character.
        assert_eq!(
            resolve_bundled_fallback(BundledFont::Std14(Std14Font::TimesRoman), 'é'),
            Some(BundledFont::Std14(Std14Font::TimesRoman))
        );

        // Non-BMP, replacement, and control characters remain rejected.
        assert_eq!(
            resolve_bundled_fallback(BundledFont::Std14(Std14Font::Helvetica), '\u{1F600}'),
            None
        );
        assert_eq!(
            resolve_bundled_fallback(BundledFont::Std14(Std14Font::Helvetica), '\u{FFFD}'),
            None
        );
        assert_eq!(
            resolve_bundled_fallback(BundledFont::Std14(Std14Font::Helvetica), '\u{0007}'),
            None
        );
    }

    #[test]
    fn resolve_bundled_fallback_and_outline_rendering_accept_fallback_symbols() {
        let mut atlas = FontAtlas::new(None);
        atlas.register_font(make_font_handle("F1", "Helvetica"));
        atlas.register_font(make_subsetted_font_handle("F2", "ABCDEF+CustomSubset"));

        let trm = test_trm(72.0, 700.0);
        let crop_box = [0.0, 0.0, 612.0, 792.0];

        for ch in ['₹', '✓', '✗', '★'] {
            assert!(
                resolve_bundled_fallback(atlas.bundled_fallback_for("F1", false, false), ch)
                    .is_some(),
                "Standard-14 Helvetica should resolve fallback for U+{:04X}",
                ch as u32
            );
            assert!(
                resolve_bundled_fallback(atlas.bundled_fallback_for("F2", true, false), ch)
                    .is_some(),
                "Subsetted PDF font should resolve fallback for U+{:04X}",
                ch as u32
            );
            assert!(
                resolve_bundled_fallback(
                    atlas.bundled_fallback_for("MattarStd_Helv", false, false),
                    ch,
                )
                .is_some(),
                "Fallback resource key should cascade for U+{:04X}",
                ch as u32
            );

            let resolved = resolve_bundled_fallback(BundledFont::Std14(Std14Font::Helvetica), ch)
                .expect("resolved fallback");
            let key = bundled_pdf_font_resource_key(resolved);
            let outline = atlas
                .build_outline_trm(key, Some(ch as u32), ch, trm, crop_box, 0, None, None)
                .expect("outline for fallback symbol");
            assert!(
                !outline.ops.is_empty(),
                "visible outline ops expected for {key} U+{:04X}",
                ch as u32
            );
        }

        // Non-BMP emoji still rejected by resolve_bundled_fallback.
        assert!(
            resolve_bundled_fallback(atlas.bundled_fallback_for("F1", false, false), '\u{1F600}')
                .is_none()
        );
    }

    #[test]
    fn build_outline_trm_for_primary_keys_and_embedded_style_overrides() {
        let mut atlas = FontAtlas::new(None);
        atlas.register_font(make_font_handle("F1", "Helvetica"));

        let mut embedded = make_subsetted_font_handle("F_EMB", "ABCDEF+CustomEmbedded");
        let sfnt_bytes: Arc<[u8]> = Arc::from(bundled_font_ttf_bytes(BundledFont::Std14(
            Std14Font::Helvetica,
        )));
        embedded.embedded_sfnt_cache =
            CachedSfntFace::from_bytes(Arc::clone(&sfnt_bytes)).map(Arc::new);
        embedded.embedded_ttf = Some(sfnt_bytes);
        embedded.embedded_is_sfnt = true;
        embedded.std14 = None;
        embedded.bundled_font = None;
        atlas.register_font(embedded);

        let trm = test_trm(72.0, 700.0);
        let crop_box = [0.0, 0.0, 612.0, 792.0];
        let glyphs = ['₹', '₺', '₸', '₼', '₾', '☆'];
        let modes = [
            (None, None, false, false, "default"),
            (Some(false), Some(false), false, false, "regular"),
            (Some(true), Some(false), true, false, "bold"),
            (Some(false), Some(true), false, true, "italic"),
            (Some(true), Some(true), true, true, "bold-italic"),
        ];

        for font_key in ["Helvetica", "F1", "F_EMB"] {
            for ch in glyphs {
                for (override_bold, override_italic, is_bold, is_italic, label) in modes {
                    assert!(
                        resolve_bundled_fallback(
                            atlas.bundled_fallback_for(font_key, is_bold, is_italic),
                            ch,
                        )
                        .is_some(),
                        "resolve_bundled_fallback expected Some for {font_key} U+{:04X} ({label})",
                        ch as u32
                    );
                    let outline = atlas
                        .build_outline_trm(
                            font_key,
                            None,
                            ch,
                            trm,
                            crop_box,
                            0,
                            override_bold,
                            override_italic,
                        )
                        .unwrap_or_else(|| {
                            panic!(
                                "build_outline_trm returned None for {font_key} U+{:04X} ({label})",
                                ch as u32
                            )
                        });
                    assert!(
                        !outline.ops.is_empty(),
                        "expected non-empty outline ops for {font_key} U+{:04X} ({label})",
                        ch as u32
                    );
                }
            }
        }
    }

    #[test]
    fn negative_cache_space_glyph_records_single_miss_then_hits() {
        let mut atlas = FontAtlas::new(None);
        let crop = [0.0, 0.0, 612.0, 792.0];

        assert_eq!(atlas.cache_stats(), (0, 0));

        let first = atlas.build_outline_trm(
            "Helvetica",
            Some(b' ' as u32),
            ' ',
            test_trm(72.0, 720.0),
            crop,
            0,
            Some(false),
            Some(false),
        );
        assert!(first.is_none());
        assert_eq!(atlas.cache_stats(), (0, 1));

        for i in 1..=5 {
            let repeated = atlas.build_outline_trm(
                "Helvetica",
                Some(b' ' as u32),
                ' ',
                test_trm(72.0 + i as f32 * 4.5, 720.0),
                crop,
                0,
                Some(false),
                Some(false),
            );
            assert!(repeated.is_none());
            assert_eq!(atlas.cache_stats(), (i, 1));
        }
    }

    #[test]
    fn negative_cache_none_does_not_increment_next_outline_id_and_enforces_capacity() {
        let mut atlas = FontAtlas::new(None);
        let crop = [0.0, 0.0, 612.0, 792.0];
        let initial_next_id = atlas.next_outline_id;

        // First empty lookup caches `None` without allocating an outline ID.
        assert!(
            atlas
                .build_outline_trm(
                    "Helvetica",
                    Some(b' ' as u32),
                    ' ',
                    test_trm(10.0, 20.0),
                    crop,
                    0,
                    None,
                    None,
                )
                .is_none()
        );
        assert_eq!(atlas.next_outline_id, initial_next_id);

        // Cached `None` hit still returns `None` and does not touch `next_outline_id`.
        assert!(
            atlas
                .build_outline_trm(
                    "Helvetica",
                    Some(b' ' as u32),
                    ' ',
                    test_trm(30.0, 20.0),
                    crop,
                    0,
                    None,
                    None,
                )
                .is_none()
        );
        assert_eq!(atlas.next_outline_id, initial_next_id);
        assert_eq!(atlas.cache_stats(), (1, 1));

        // Fill cache to `MAX_LOCAL_OUTLINE_CACHE_ENTRIES` and verify inserting a `None`
        // entry triggers capacity clearing without allocating an outline ID.
        for i in 1..MAX_LOCAL_OUTLINE_CACHE_ENTRIES {
            let style_key = OutlineStyleKey {
                font_key: format!("F{i}"),
                linear_q: [12_000, 0, 0, 12_000],
                rotate_deg: 0,
                override_bold: None,
                override_italic: None,
            };
            let bucket_idx = atlas.ensure_style_bucket(&style_key);
            atlas.local_outline_buckets[bucket_idx].insert(
                OutlineGlyphKey {
                    raw_code: Some(0x20),
                    ch: ' ',
                },
                None,
            );
            atlas.local_outline_cache_entries += 1;
        }
        assert_eq!(
            atlas.local_outline_cache_entries,
            MAX_LOCAL_OUTLINE_CACHE_ENTRIES
        );

        assert!(
            atlas
                .build_outline_trm(
                    "Helvetica",
                    Some(b'\t' as u32),
                    '\t',
                    test_trm(10.0, 20.0),
                    crop,
                    0,
                    None,
                    None,
                )
                .is_none()
        );
        assert_eq!(atlas.local_outline_cache_entries, 1);
        assert_eq!(atlas.next_outline_id, initial_next_id);
    }

    #[test]
    fn visible_glyph_mapped_to_raw_code_extracts_and_caches_some() {
        let mut font_dict = BTreeMap::new();
        font_dict.insert("Subtype".to_string(), CosValue::Name("Type3".to_string()));
        font_dict.insert(
            "BaseFont".to_string(),
            CosValue::Name("CustomT3".to_string()),
        );
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>".to_vec(),
            ),
        ]);
        let reader = PdfDocumentReader::parse(&pdf).expect("minimal 1-page PDF parses");
        let mut handle = PdfFontHandle::from_pdf_font_dict_with_source(
            "F_T3",
            &CosValue::Dict(font_dict),
            &reader,
            &pdf,
            None,
        );
        handle.is_type3 = true;
        handle.type3_font_matrix = PdfMatrix {
            a: 0.001,
            b: 0.0,
            c: 0.0,
            d: 0.001,
            e: 0.0,
            f: 0.0,
        };
        handle
            .encoding_code_to_glyph_name
            .insert(0x20, "boxglyph".to_string());
        handle.type3_char_procs = Some(Type3CharProcStore::eager(HashMap::from([(
            "boxglyph".to_string(),
            ParsedType3Proc::Outline(Arc::from(vec![
                OutlineOp::MoveTo(0.0, 0.0),
                OutlineOp::LineTo(500.0, 0.0),
                OutlineOp::LineTo(500.0, 700.0),
                OutlineOp::Close,
            ])),
        )])));

        let mut atlas = FontAtlas::new(None);
        atlas.register_font(handle);
        let crop = [0.0, 0.0, 612.0, 792.0];
        let initial_next_id = atlas.next_outline_id;

        // Even though `ch` is whitespace `' '`, raw_code 0x20 draws a visible glyph and must
        // extract and cache `Some(GlyphOutline)`.
        let first = atlas
            .build_outline_trm(
                "F_T3",
                Some(0x20),
                ' ',
                test_trm(72.0, 720.0),
                crop,
                0,
                None,
                None,
            )
            .expect("visible Type3 glyph for raw_code 0x20 must extract");
        assert!(!first.ops.is_empty());
        assert_eq!(first.outline_id, initial_next_id);
        assert_eq!(atlas.next_outline_id, initial_next_id + 1);
        assert_eq!(atlas.cache_stats(), (0, 1));

        let second = atlas
            .build_outline_trm(
                "F_T3",
                Some(0x20),
                ' ',
                test_trm(120.0, 720.0),
                crop,
                0,
                None,
                None,
            )
            .expect("cached visible glyph must return Some");
        assert_eq!(second.outline_id, first.outline_id);
        assert_eq!(second.ops.len(), first.ops.len());
        assert_eq!(atlas.next_outline_id, initial_next_id + 1);
        assert_eq!(atlas.cache_stats(), (1, 1));
    }

    #[test]
    fn std14_aliases_monospace_afm_and_symbol_dingbats_outlines() {
        use crate::text::std14::{
            Std14Font, decode_symbol_encoding, decode_zapf_dingbats_encoding,
            is_monospace_font_name, match_std14, std14_width_1000,
        };

        assert_eq!(
            match_std14("NimbusSans-Regular"),
            Some(Std14Font::Helvetica)
        );
        assert_eq!(match_std14("SymbolMT"), Some(Std14Font::Symbol));
        assert_eq!(
            match_std14("ITCZapfDingbats"),
            Some(Std14Font::ZapfDingbats)
        );

        assert!(!is_monospace_font_name("ArialUnicodeMS"));
        assert!(!is_monospace_font_name("LucidaSansUnicode"));
        assert!(!is_monospace_font_name("EncodeSans-Regular"));
        assert!(is_monospace_font_name("FiraCode-Regular"));
        assert!(is_monospace_font_name("SourceCodePro-Regular"));
        assert!(is_monospace_font_name("CourierNew"));

        // Exact Adobe Core 14 AFM widths instead of flat 556.0
        assert_eq!(std14_width_1000(Std14Font::Symbol, '\u{03B1}'), 631.0);
        assert_eq!(std14_width_1000(Std14Font::Symbol, '\u{2022}'), 460.0);
        assert_eq!(std14_width_1000(Std14Font::Symbol, '\u{2211}'), 713.0);
        assert_eq!(std14_width_1000(Std14Font::ZapfDingbats, '\u{2713}'), 755.0);
        assert_eq!(std14_width_1000(Std14Font::ZapfDingbats, '\u{2714}'), 846.0);

        // All visible ISO 32000-1 Annex D.5 Symbol and Annex D.6 ZapfDingbats glyphs must produce
        // non-empty outlines offline without a SystemFontProvider.
        let mut atlas = FontAtlas::new(None);
        let crop = [0.0, 0.0, 612.0, 792.0];
        let trm = test_trm(72.0, 720.0);
        for b in 0u8..=255 {
            if let Some(ch) = decode_symbol_encoding(b)
                && !ch.is_whitespace()
            {
                let outline = atlas.build_outline_trm("Symbol", None, ch, trm, crop, 0, None, None);
                assert!(
                    outline.as_ref().is_some_and(|o| !o.ops.is_empty()),
                    "Symbol byte 0x{b:02X} (U+{:04X}) must render visible outline",
                    ch as u32
                );
            }
            if let Some(ch) = decode_zapf_dingbats_encoding(b)
                && !ch.is_whitespace()
            {
                let outline =
                    atlas.build_outline_trm("ZapfDingbats", None, ch, trm, crop, 0, None, None);
                assert!(
                    outline.as_ref().is_some_and(|o| !o.ops.is_empty()),
                    "ZapfDingbats byte 0x{b:02X} (U+{:04X}) must render visible outline",
                    ch as u32
                );
            }
        }
    }

    #[test]
    fn boundary_aware_postscript_normalization_and_form_mattar_exclusion() {
        assert_eq!(
            normalize_font_family("SourceSerif4SmText-Semibold"),
            "sourceserif4smtext"
        );
        assert_eq!(
            normalize_font_family("SourceSerif4SmText-SemiboldIt"),
            "sourceserif4smtext"
        );
        assert_eq!(
            normalize_font_family("SourceSerif4SmText-Light"),
            "sourceserif4smtext"
        );
        assert_eq!(normalize_font_family("RobotoMono-Medium"), "robotomono");
        assert_eq!(normalize_font_family("RobotoMono-Bold"), "robotomono");
        assert_eq!(normalize_font_family("Bitter"), "bitter");
        assert_eq!(normalize_font_family("Titillium"), "titillium");
        assert_eq!(normalize_font_family("Orbitron"), "orbitron");
        assert_eq!(normalize_font_family("Bold"), "bold");

        assert!(is_italic_postscript_name("SourceSerif4SmText-SemiboldIt"));
        assert!(is_italic_postscript_name("MyFont-It"));
        assert!(is_italic_postscript_name("MyFont-BoldIt"));
        assert!(is_italic_postscript_name("MyFont-Obl"));
        assert!(!is_italic_postscript_name("Bitter"));
        assert!(!is_italic_postscript_name("Titillium"));
        assert!(!is_italic_postscript_name("Orbitron"));
        assert!(!is_italic_postscript_name("SourceSerif4SmText-Semibold"));

        // Form-scoped synthetic fallback `__fx5__MattarStd_HelvB` must be excluded as a sibling.
        let mut atlas = FontAtlas::new(None);
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>".to_vec(),
            ),
        ]);
        let reader = PdfDocumentReader::parse(&pdf).expect("1-page pdf");
        let reg_dict = CosValue::Dict(BTreeMap::from([
            ("Type".to_string(), CosValue::Name("Font".to_string())),
            ("Subtype".to_string(), CosValue::Name("Type1".to_string())),
            (
                "BaseFont".to_string(),
                CosValue::Name("Helvetica".to_string()),
            ),
        ]));
        let bold_dict = CosValue::Dict(BTreeMap::from([
            ("Type".to_string(), CosValue::Name("Font".to_string())),
            ("Subtype".to_string(), CosValue::Name("Type1".to_string())),
            (
                "BaseFont".to_string(),
                CosValue::Name("Helvetica-Bold".to_string()),
            ),
        ]));
        let reg = PdfFontHandle::from_pdf_font_dict_with_source(
            "__fx5__F1",
            &reg_dict,
            &reader,
            b"",
            None,
        );
        let mattar_bold = PdfFontHandle::from_pdf_font_dict_with_source(
            "__fx5__MattarStd_HelvB",
            &bold_dict,
            &reader,
            b"",
            None,
        );
        atlas.register_font(reg);
        atlas.register_font(mattar_bold);
        let allowed = vec![
            "__fx5__F1".to_string(),
            "__fx5__MattarStd_HelvB".to_string(),
        ];
        assert_eq!(
            atlas.find_sibling_font_in_scope("__fx5__F1", true, false, &allowed),
            None
        );
    }

    fn make_font_handle_with_dict_body(resource_name: &str, font_dict_body: &str) -> PdfFontHandle {
        let stream = b"BT /F1 12 Tf 72 700 Td (A) Tj ET\n";
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>"
                    .to_vec(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", stream)),
            (5, format!("<< {font_dict_body} >>").into_bytes()),
        ]);
        let reader = PdfDocumentReader::parse(&pdf).expect("parse minimal PDF");
        let font_dict = reader.read_object(&pdf, 5).expect("font dict object");
        PdfFontHandle::from_pdf_font_dict_with_source(
            resource_name,
            &font_dict,
            &reader,
            &pdf,
            None,
        )
    }

    #[test]
    fn omitted_encoding_defaults_non_symbolic_simple_font_to_standard_encoding() {
        let handle = make_font_handle("F1", "Helvetica");
        assert_eq!(handle.encoding_base, SimpleEncodingBase::Standard);

        // StandardEncoding punctuation & ligature bytes:
        // 0xB1 = endash (U+2013), 0xD0 = emdash (U+2014), 0xB7 = bullet (U+2022),
        // 0xAA = quotedblleft (U+201C), 0xBA = quotedblright (U+201D),
        // 0xAE = fi (U+FB01), 0xBC = ellipsis (U+2026).
        let raw = [0xB1u8, 0xD0, 0xB7, 0xAA, 0xBA, 0xAE, 0xBC];
        let mut decoded = String::new();
        handle.for_each_decoded_stream_unit(&raw, |u| decoded.push_str(u.unicode.as_str()));
        assert_eq!(
            decoded,
            "\u{2013}\u{2014}\u{2022}\u{201C}\u{201D}\u{FB01}\u{2026}"
        );

        // Encoding maps StandardEncoding characters to their StandardEncoding byte codes
        // and rejects characters absent from StandardEncoding (routing callers to fallback).
        assert_eq!(handle.encode_char('\u{2014}'), Some(vec![0xD0]));
        assert_eq!(handle.encode_char('\''), Some(vec![0xA9]));
        assert_eq!(handle.encode_char('é'), None);
        assert_eq!(handle.encode_char('©'), None);
    }

    #[test]
    fn omitted_encoding_preserves_explicit_symbol_zapf_type3_and_builtin_behavior() {
        // Explicit /Encoding names remain honored.
        let winansi = make_font_handle_with_dict_body(
            "F1",
            "/Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding",
        );
        assert_eq!(winansi.encoding_base, SimpleEncodingBase::WinAnsi);
        assert_eq!(winansi.encode_char('\u{2014}'), Some(vec![0x97]));
        assert_eq!(winansi.encode_char('é'), Some(vec![0xE9]));
        assert_eq!(winansi.encode_char('©'), Some(vec![0xA9]));

        let macroman = make_font_handle_with_dict_body(
            "F1",
            "/Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /MacRomanEncoding",
        );
        assert_eq!(macroman.encoding_base, SimpleEncodingBase::MacRoman);

        let standard = make_font_handle_with_dict_body(
            "F1",
            "/Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /StandardEncoding",
        );
        assert_eq!(standard.encoding_base, SimpleEncodingBase::Standard);

        // Symbol and ZapfDingbats without /Encoding retain their dedicated encodings.
        let symbol = make_font_handle("F1", "Symbol");
        assert_eq!(symbol.encoding_base, SimpleEncodingBase::Symbol);

        let zapf = make_font_handle("F1", "ZapfDingbats");
        assert_eq!(zapf.encoding_base, SimpleEncodingBase::ZapfDingbats);

        // Type3 fonts without /Encoding remain CustomOnly.
        let type3 = make_font_handle_with_dict_body(
            "F1",
            "/Type /Font /Subtype /Type3 /FontBBox [0 0 1000 1000] /FontMatrix [0.001 0 0 0.001 0 0] /CharProcs << >>",
        );
        assert_eq!(type3.encoding_base, SimpleEncodingBase::CustomOnly);

        // Fonts with `use_builtin_encoding = true` and omitted /Encoding remain CustomOnly.
        let pdf = minimal_font_pdf("Helvetica");
        let reader = PdfDocumentReader::parse(&pdf).expect("parse minimal PDF");
        let font_dict = reader.read_object(&pdf, 5).expect("font dict object");
        let resolved_encoding = font_dict
            .as_dict()
            .and_then(|d| d.get("Encoding"))
            .and_then(|v| reader.resolve_cow(&pdf, v));
        let (_, _, _, _, _, builtin_base) = parse_simple_encoding(
            resolved_encoding.as_deref(),
            Some(Std14Font::Helvetica),
            false,
            false,
            true,
            &HashMap::new(),
            &reader,
            &pdf,
        );
        assert_eq!(builtin_base, SimpleEncodingBase::CustomOnly);
    }

    #[test]
    fn inline_and_indirect_type3_font_entries_produce_identical_metrics_and_outlines() {
        let charproc_stream = b"500 0 0 0 500 700 d1 0 0 500 700 re f";
        let build_pdf = |indirect: bool| -> Vec<u8> {
            let mut pdf = b"%PDF-1.4\n".to_vec();
            let mut offsets = Vec::new();
            let mut push_obj = |body: String| {
                offsets.push(pdf.len());
                pdf.extend_from_slice(body.as_bytes());
            };
            push_obj("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n".to_string());
            push_obj("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n".to_string());
            push_obj(
                "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> >>\nendobj\n"
                    .to_string(),
            );
            if indirect {
                push_obj(
                    "4 0 obj\n<< /Type /Font /Subtype /Type3 /FontBBox [0 0 1000 1000] /FontMatrix 6 0 R /CharProcs 7 0 R /Encoding 8 0 R /FirstChar 65 /LastChar 66 /Widths 9 0 R >>\nendobj\n"
                        .to_string(),
                );
            } else {
                push_obj(
                    "4 0 obj\n<< /Type /Font /Subtype /Type3 /FontBBox [0 0 1000 1000] /FontMatrix [0.001 0 0 0.001 0 0] /CharProcs << /A 5 0 R >> /Encoding << /Type /Encoding /Differences [65 /A] >> /FirstChar 65 /LastChar 66 /Widths [500 600] >>\nendobj\n"
                        .to_string(),
                );
            }
            push_obj(format!(
                "5 0 obj\n<< /Length {} >>\nstream\n{}\nendstream\nendobj\n",
                charproc_stream.len(),
                std::str::from_utf8(charproc_stream).unwrap()
            ));
            if indirect {
                push_obj("6 0 obj\n[0.001 0 0 0.001 0 0]\nendobj\n".to_string());
                push_obj("7 0 obj\n<< /A 5 0 R >>\nendobj\n".to_string());
                push_obj(
                    "8 0 obj\n<< /Type /Encoding /Differences 10 0 R >>\nendobj\n".to_string(),
                );
                push_obj("9 0 obj\n[500 600]\nendobj\n".to_string());
                push_obj("10 0 obj\n[65 /A]\nendobj\n".to_string());
            }
            let xref_pos = pdf.len();
            let count = offsets.len() + 1;
            pdf.extend_from_slice(format!("xref\n0 {count}\n0000000000 65535 f \n").as_bytes());
            for off in &offsets {
                pdf.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
            }
            pdf.extend_from_slice(
                format!("trailer\n<< /Size {count} /Root 1 0 R >>\nstartxref\n{xref_pos}\n%%EOF\n")
                    .as_bytes(),
            );
            pdf
        };

        let inline_pdf: Arc<dyn ByteSource> = Arc::new(build_pdf(false));
        let indirect_pdf: Arc<dyn ByteSource> = Arc::new(build_pdf(true));
        let inline_reader = Arc::new(PdfDocumentReader::parse(inline_pdf.as_slice()).unwrap());
        let indirect_reader = Arc::new(PdfDocumentReader::parse(indirect_pdf.as_slice()).unwrap());

        let inline_obj = inline_reader.read_object(inline_pdf.as_slice(), 4).unwrap();
        let indirect_obj = indirect_reader
            .read_object(indirect_pdf.as_slice(), 4)
            .unwrap();

        let inline_lazy = PdfFontHandle::from_pdf_font_dict_with_source(
            "F1",
            &inline_obj,
            &inline_reader,
            inline_pdf.as_slice(),
            Some((&inline_reader, &inline_pdf)),
        );
        let indirect_lazy = PdfFontHandle::from_pdf_font_dict_with_source(
            "F1",
            &indirect_obj,
            &indirect_reader,
            indirect_pdf.as_slice(),
            Some((&indirect_reader, &indirect_pdf)),
        );
        let inline_eager = PdfFontHandle::from_pdf_font_dict_with_source(
            "F1",
            &inline_obj,
            &inline_reader,
            inline_pdf.as_slice(),
            None,
        );
        let indirect_eager = PdfFontHandle::from_pdf_font_dict_with_source(
            "F1",
            &indirect_obj,
            &indirect_reader,
            indirect_pdf.as_slice(),
            None,
        );

        let trm = PdfMatrix {
            a: 12.0,
            b: 0.0,
            c: 0.0,
            d: 12.0,
            e: 0.0,
            f: 0.0,
        };
        let crop_box = [0.0, 0.0, 612.0, 792.0];
        assert_eq!(inline_lazy.type3_entry_count(), 1);
        assert_eq!(inline_lazy.type3_decoded_glyph_count(), 0);
        assert_eq!(indirect_lazy.type3_entry_count(), 1);
        assert_eq!(indirect_lazy.type3_decoded_glyph_count(), 0);
        let expected_ops =
            inline_lazy.extract_outline_ops_trm(Some(65), 'A', trm, crop_box, 0, None, None);
        assert!(
            expected_ops.as_ref().is_some_and(|ops| !ops.is_empty()),
            "expected Type3 outline for glyph A"
        );

        for other in [&indirect_lazy, &inline_eager, &indirect_eager] {
            assert_eq!(inline_lazy.widths_1000, other.widths_1000);
            assert_eq!(inline_lazy.encoding_base, other.encoding_base);
            assert_eq!(
                inline_lazy.encoding_code_to_char,
                other.encoding_code_to_char
            );
            assert_eq!(
                inline_lazy.encoding_code_to_glyph_name,
                other.encoding_code_to_glyph_name
            );
            assert_eq!(inline_lazy.type3_font_matrix, other.type3_font_matrix);
            let actual_ops =
                other.extract_outline_ops_trm(Some(65), 'A', trm, crop_box, 0, None, None);
            assert_eq!(expected_ops, actual_ops);
        }
    }

    #[test]
    fn unencodable_chars_and_remapped_space_in_simple_fonts_use_unicode_fallback() {
        // 1. MacRoman simple font where byte 0xA3 is '£' (width 911), while U+00E9 ('é') is at
        //    byte 0x8E (width 555) and U+00F0 ('ð') is not encodable in MacRoman.
        //    If raw `ch as u32` were indexed into `/Widths`, 'ð' (0xF0) would read `/Widths[0xF0]`
        //    (999.0) instead of using the Unicode fallback chain.
        let mut widths = vec!["500"; 256];
        widths[0xF0] = "999";
        let widths_str = widths.join(" ");
        let mac_roman = make_font_handle_with_dict_body(
            "F_MAC",
            &format!(
                "/Type /Font /Subtype /Type1 /BaseFont /CustomMac /Encoding /MacRomanEncoding /FirstChar 0 /LastChar 255 /Widths [{widths_str}]"
            ),
        );
        assert!(mac_roman.encode_char('\u{00F0}').is_none());
        let eth_w = mac_roman.pdf_width_1000_for_char('\u{00F0}');
        assert!(
            (eth_w - 999.0).abs() > 1.0,
            "unencodable MacRoman Latin-1 char must not index /Widths[0xF0]=999, got {eth_w}"
        );
        // Higher Unicode char (Greek Alpha U+0391) must also use Unicode fallback rather than /MissingWidth.
        let mut mac_with_mw = mac_roman.clone();
        mac_with_mw.missing_width_1000 = Some(888.0);
        let alpha_w = mac_with_mw.pdf_width_1000_for_char('\u{0391}');
        assert!(
            (alpha_w - 888.0).abs() > 1.0,
            "unencodable higher Unicode char must not hit /MissingWidth=888, got {alpha_w}"
        );

        // 2. Symbol font: Latin 'A' (0x41) is mapped to Greek Alpha in Symbol encoding, not 'A';
        //    unencodable Latin 'A' must not read Symbol's /Widths[0x41] = 950.
        let symbol = make_font_handle_with_dict_body(
            "F_SYM",
            "/Type /Font /Subtype /Type1 /BaseFont /Symbol /FirstChar 65 /LastChar 65 /Widths [950]",
        );
        if symbol.encode_char('A').is_none() {
            let w = symbol.pdf_width_1000_for_char('A');
            assert!(
                (w - 950.0).abs() > 1.0,
                "unencodable char in Symbol font must not index /Widths[0x41]=950, got {w}"
            );
        }

        // 3. ZapfDingbats font: 'A' (0x41) is not encodable as Latin 'A' and must not index /Widths[65]=970.
        let dingbats = make_font_handle_with_dict_body(
            "F_DING",
            "/Type /Font /Subtype /Type1 /BaseFont /ZapfDingbats /FirstChar 65 /LastChar 65 /Widths [970]",
        );
        if dingbats.encode_char('A').is_none() {
            let w = dingbats.pdf_width_1000_for_char('A');
            assert!(
                (w - 970.0).abs() > 1.0,
                "unencodable char in ZapfDingbats must not index /Widths[0x41]=970, got {w}"
            );
        }

        // 4. Custom /Differences remapping byte 0x20 to /bullet (width 980): space is unmapped, so
        //    `space_width_1000()` must NOT fall back to raw byte 0x20 (/Widths[32] = 980).
        let remapped_space = make_font_handle_with_dict_body(
            "F_REMAPPED_SPACE",
            "/Type /Font /Subtype /Type1 /BaseFont /CustomSans /Encoding << /Type /Encoding /Differences [32 /bullet 65 /A] >> /FirstChar 32 /LastChar 65 /Widths [980 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 600]",
        );
        let sw = remapped_space.space_width_1000();
        assert!(
            (sw - 980.0).abs() > 1.0,
            "remapped byte 0x20 must not be used as space width (got {sw})"
        );
        assert!(
            sw > 150.0 && sw < 450.0,
            "expected reasonable fallback space width, got {sw}"
        );
    }

    #[test]
    fn parse_type3_char_proc_enforces_stack_path_token_and_byte_bounds() {
        // Valid vector glyph still produces an Outline.
        let valid_vec = b"1200 0 100 0 1100 1000 d1 100 0 m 1100 0 l 600 1000 l h f";
        match parse_type3_char_proc(valid_vec) {
            ParsedType3Proc::Outline(ops) => assert_eq!(ops.len(), 4),
            other => panic!("expected Outline for valid vector glyph, got {other:?}"),
        }

        // Valid bitmap Type 3 glyphs (`BI` and `Do`) still return Bitmap.
        assert!(matches!(
            parse_type3_char_proc(
                b"1000 0 0 0 1000 1000 d1 q 1000 0 0 1000 0 0 cm BI /W 1 /H 1 ID x EI Q"
            ),
            ParsedType3Proc::Bitmap
        ));
        assert!(matches!(
            parse_type3_char_proc(b"1000 0 0 0 1000 1000 d1 /Im0 Do"),
            ParsedType3Proc::Bitmap
        ));

        // Excessive operands abort cleanly.
        let mut many_operands = "0 ".repeat(MAX_TYPE3_OPERANDS + 1);
        many_operands.push_str("m f");
        assert!(matches!(
            parse_type3_char_proc(many_operands.as_bytes()),
            ParsedType3Proc::Empty
        ));

        // Nested `q` saves up to MAX_TYPE3_CTM_DEPTH - 1 succeed; one more aborts cleanly.
        let max_valid_q = format!(
            "{}0 0 10 10 re f{}",
            "q ".repeat(MAX_TYPE3_CTM_DEPTH - 1),
            " Q".repeat(MAX_TYPE3_CTM_DEPTH - 1)
        );
        assert!(matches!(
            parse_type3_char_proc(max_valid_q.as_bytes()),
            ParsedType3Proc::Outline(_)
        ));
        let too_many_q = format!("{}0 0 10 10 re f", "q ".repeat(MAX_TYPE3_CTM_DEPTH));
        assert!(matches!(
            parse_type3_char_proc(too_many_q.as_bytes()),
            ParsedType3Proc::Empty
        ));

        // Excessive path ops (`m`/`l`/`h`/`f`) abort cleanly.
        let too_many_path_ops = "0 0 m 1 0 l 0 1 l h f ".repeat((MAX_TYPE3_PATH_OPS / 4) + 1);
        assert!(matches!(
            parse_type3_char_proc(too_many_path_ops.as_bytes()),
            ParsedType3Proc::Empty
        ));

        // Excessive token count aborts cleanly even when path ops stay empty (`n`).
        let too_many_tokens = "n ".repeat(MAX_TYPE3_TOKENS + 1);
        assert!(matches!(
            parse_type3_char_proc(too_many_tokens.as_bytes()),
            ParsedType3Proc::Empty
        ));

        // Oversized raw stream slice aborts cleanly.
        let oversized = vec![b' '; MAX_TYPE3_CHARPROC_BYTES + 1];
        assert!(matches!(
            parse_type3_char_proc(&oversized),
            ParsedType3Proc::Empty
        ));
    }

    fn build_flate_type3_charproc_pdf(glyph_a_raw: &[u8], glyph_b_raw: &[u8]) -> Vec<u8> {
        use std::io::Write;

        let compress = |raw: &[u8]| {
            let mut enc = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::fast());
            enc.write_all(raw).expect("zlib write");
            enc.finish().expect("zlib finish")
        };

        let glyph_a_flate = compress(glyph_a_raw);
        let glyph_b_flate = compress(glyph_b_raw);
        let page_stream = b"BT /F1 12 Tf 72 700 Td <0102> Tj ET\n";

        crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>"
                    .to_vec(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", page_stream)),
            (
                5,
                b"<< /Type /Font /Subtype /Type3 /FontBBox [0 0 1000 1000] /FontMatrix [0.001 0 0 0.001 0 0] /FirstChar 1 /LastChar 2 /Widths [600 600] /Encoding << /Type /Encoding /Differences [1 /gA /gB] >> /CharProcs << /gA 6 0 R /gB 7 0 R >> >>"
                    .to_vec(),
            ),
            (
                6,
                crate::test_pdf_builder::stream_obj("/Filter /FlateDecode", &glyph_a_flate),
            ),
            (
                7,
                crate::test_pdf_builder::stream_obj("/Filter /FlateDecode", &glyph_b_flate),
            ),
        ])
    }

    #[test]
    fn type3_char_procs_flate_bombs_and_stack_abuse_stay_bounded_while_valid_glyphs_render() {
        let valid_triangle = b"600 0 50 0 550 700 d1\n50 0 m 550 0 l 300 700 l h f\n";
        let cases: &[(&str, Vec<u8>)] = &[
            ("millions_of_operands", b"0 ".repeat(2_000_000)),
            ("millions_of_q_saves", b"q ".repeat(2_000_000)),
            (
                "excessive_path_ops_under_byte_cap",
                b"0 0 m 10 0 l 5 10 l h f ".repeat((MAX_TYPE3_PATH_OPS / 4) + 64),
            ),
            (
                "oversized_flate_charproc_stream",
                b"0 0 10 10 re n ".repeat((MAX_TYPE3_CHARPROC_BYTES / 15) + 1024),
            ),
        ];

        for (name, malicious_glyph_a) in cases {
            let pdf = build_flate_type3_charproc_pdf(malicious_glyph_a, valid_triangle);

            // 1. Lazy PdfSession::ensure_page_scene(0) path must succeed cleanly.
            let mut session = crate::session::PdfSession::open(Arc::new(pdf.clone()), None)
                .unwrap_or_else(|e| panic!("{name}: open failed: {e}"));
            let _scene = session
                .ensure_page_scene(0)
                .unwrap_or_else(|e| panic!("{name}: ensure_page_scene(0) failed: {e}"));

            let type3_font = session
                .font_atlas()
                .font_handles()
                .find(|h| h.is_type3)
                .cloned()
                .unwrap_or_else(|| panic!("{name}: expected Type3 font in atlas"));

            assert!(
                matches!(
                    type3_font.type3_char_proc("gA"),
                    Some(ParsedType3Proc::Empty)
                ),
                "{name}: crafted /gA must decode to Empty"
            );
            assert!(
                matches!(
                    type3_font.type3_char_proc("gB"),
                    Some(ParsedType3Proc::Outline(ref ops)) if ops.len() == 4
                ),
                "{name}: valid /gB triangle must still decode to a 4-op Outline"
            );

            // 2. Eager PdfFontHandle::from_pdf_font_dict_with_source path must also stay bounded.
            let reader = PdfDocumentReader::parse(&pdf)
                .unwrap_or_else(|e| panic!("{name}: reader parse failed: {e}"));
            let font_obj = reader
                .resolve(&pdf, &CosValue::Ref(5, 0))
                .expect("resolve /F1");
            let eager_handle =
                PdfFontHandle::from_pdf_font_dict_with_source("F1", &font_obj, &reader, &pdf, None);
            assert!(
                eager_handle.type3_char_proc("gA").is_none(),
                "{name}: eager loader must reject crafted /gA"
            );
            assert!(
                matches!(
                    eager_handle.type3_char_proc("gB"),
                    Some(ParsedType3Proc::Outline(ref ops)) if ops.len() == 4
                ),
                "{name}: eager loader must preserve valid /gB outline"
            );
        }
    }

    #[test]
    fn tounicode_cmap_keeps_first_renderable_code_after_many_aliases() {
        let mut cmap = String::from("begincmap\n65 beginbfchar\n");
        for i in 1..=65 {
            cmap.push_str(&format!("<{i:04X}><0041>\n"));
        }
        cmap.push_str("endbfchar\nendcmap\n");
        let mut handle = make_font_handle_with_dict_body(
            "F_ALIASES",
            "/Type /Font /Subtype /Type0 /BaseFont /CustomSans /Encoding /Identity-H",
        );
        let mut table = vec![0; 66];
        table[65] = 5;
        handle.cid_to_gid = Some(CidToGidMap::Table(table));
        handle.widths_1000.insert(65, 500.0);
        parse_tounicode_cmap(
            cmap.as_bytes(),
            &mut handle.to_unicode,
            &mut HashMap::new(),
            &mut HashMap::new(),
            &mut handle.tounicode_code_order,
        );
        assert_eq!(handle.encode_char('A'), Some(vec![0, 65]));
    }

    #[test]
    fn tounicode_cmap_deduplicates_and_preserves_first_valid_candidate() {
        let num_entries = 20_000usize;
        let mut cmap =
            String::from("begincmap\n1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n");
        cmap.push_str(&format!("{} beginbfchar\n", num_entries * 2 + 4));
        // Duplicate entries at the start to verify deduplication preserves deterministic order:
        // <0000> is `.notdef` (unrenderable), <0001> is the first renderable code for both 'A' and U+E001.
        cmap.push_str("<0000><0041>\n<0000><0041>\n");
        cmap.push_str("<0000><E001>\n<0000><E001>\n");
        for i in 1..=num_entries {
            cmap.push_str(&format!("<{:04X}><0041>\n", i));
        }
        for i in 1..=num_entries {
            cmap.push_str(&format!("<{:04X}><E001>\n", i));
        }
        cmap.push_str("endbfchar\nendcmap\n");

        let mut handle = make_font_handle_with_dict_body(
            "F_TOU_DEDUP",
            "/Type /Font /Subtype /Type0 /BaseFont /CustomSans /Encoding /Identity-H",
        );
        handle.cid_to_gid = Some(CidToGidMap::Table(vec![0, 5, 6, 7]));
        handle.widths_1000.insert(1, 500.0);
        handle.widths_1000.insert(2, 500.0);

        parse_tounicode_cmap(
            cmap.as_bytes(),
            &mut handle.to_unicode,
            &mut handle.tounicode_symbol_pua,
            &mut handle.tounicode_other_pua,
            &mut handle.tounicode_code_order,
        );

        assert_eq!(handle.to_unicode.len(), num_entries + 1);
        assert_eq!(handle.tounicode_other_pua.len(), num_entries + 1);

        let pua_key = "\u{E001}";
        let reverse = handle.reverse_to_unicode_map();
        assert_eq!(
            reverse.get("A"),
            Some(&vec![0x00, 0x01]),
            "expected first renderable candidate <0001> for 'A'"
        );
        assert_eq!(
            reverse.get(pua_key),
            Some(&vec![0x00, 0x01]),
            "expected first renderable candidate <0001> for U+E001"
        );
    }

    #[test]
    fn tounicode_cmap_enforces_shared_mapping_cap_across_sections() {
        let mut cmap =
            String::from("begincmap\n1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n");
        // 2,000 distinct 3-byte beginbfchar entries + 16 * 4,096 distinct 2-byte beginbfrange
        // entries (> MAX_TOUNICODE_MAPPINGS), plus a trailing array beginbfrange section.
        cmap.push_str("2000 beginbfchar\n");
        for i in 0..2000u32 {
            cmap.push_str(&format!("<01{:04X}><0041>\n", i));
        }
        cmap.push_str("endbfchar\n");

        // Use U+4E00 (CJK Unified Ideographs) as the base so all 4,096 sequential code points
        // in each block are ValidNonPua Unicode scalar values.
        cmap.push_str("16 beginbfrange\n");
        for block in 0..16u32 {
            let start = block * 4096;
            let end = start + 4095;
            cmap.push_str(&format!("<{:04X}> <{:04X}> <4E00>\n", start, end));
        }
        cmap.push_str("endbfrange\n");

        cmap.push_str("1 beginbfrange\n<FFFE> <FFFF> [<0042> <0043>]\nendbfrange\nendcmap\n");

        let mut to_unicode = HashMap::new();
        let mut tounicode_symbol_pua = HashMap::new();
        let mut tounicode_other_pua = HashMap::new();

        let mut code_order = Vec::new();
        parse_tounicode_cmap(
            cmap.as_bytes(),
            &mut to_unicode,
            &mut tounicode_symbol_pua,
            &mut tounicode_other_pua,
            &mut code_order,
        );

        assert_eq!(to_unicode.len(), MAX_TOUNICODE_MAPPINGS);
        // The last 2,000 codes of the final bfrange block and the trailing array bfrange
        // must not have been recorded once the shared cap was reached.
        assert!(!to_unicode.contains_key(&vec![0xFF, 0xFE]));
        assert!(!to_unicode.contains_key(&vec![0xFF, 0xFF]));
    }

    #[test]
    fn tounicode_cmap_session_open_scales_linearly() {
        fn build_pdf_with_tounicode_entries(num_entries: usize) -> Vec<u8> {
            let mut cmap = String::from(
                "begincmap\n1 begincodespacerange\n<000000> <FFFFFF>\nendcodespacerange\n",
            );
            cmap.push_str(&format!("{num_entries} beginbfchar\n"));
            for i in 1..=num_entries {
                cmap.push_str(&format!("<{i:06X}><0041>\n"));
            }
            cmap.push_str("endbfchar\nendcmap\n");

            let content = b"BT /F1 12 Tf 72 720 Td (A) Tj ET";
            crate::test_pdf_builder::build_pdf(vec![
                (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
                (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
                (
                    3,
                    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 6 0 R >>"
                        .to_vec(),
                ),
                (
                    4,
                    b"<< /Type /Font /Subtype /TrueType /BaseFont /Helvetica /Encoding /WinAnsiEncoding /ToUnicode 5 0 R >>"
                        .to_vec(),
                ),
                (5, crate::test_pdf_builder::stream_obj("", cmap.as_bytes())),
                (6, crate::test_pdf_builder::stream_obj("", content)),
            ])
        }

        let pdf_4k = Arc::new(build_pdf_with_tounicode_entries(4_000));
        let pdf_16k = Arc::new(build_pdf_with_tounicode_entries(16_000));

        fn measure(pdf: &Arc<Vec<u8>>) -> std::time::Duration {
            let start = std::time::Instant::now();
            let mut session = crate::session::PdfSession::open(pdf.clone(), None).unwrap();
            session.ensure_page_scene(0).unwrap();
            start.elapsed()
        }
        // Interleave samples and compare medians so CPU speed and isolated
        // scheduling pauses don't dictate the result. Quadratic growth gives 16x.
        let mut small = Vec::new();
        let mut large = Vec::new();
        for _ in 0..5 {
            small.push(measure(&pdf_4k));
            large.push(measure(&pdf_16k));
        }
        small.sort_unstable();
        large.sort_unstable();
        assert!(
            large[2] < small[2] * 9,
            "excessive ToUnicode growth: 4k={small:?}, 16k={large:?}"
        );
    }

    #[test]
    fn type0_cid_width_ranges_sorted_disjoint_and_binary_searched() {
        let mut ranges = Vec::new();
        // Out-of-order and overlapping ranges: earlier entries must win (first-match semantics).
        insert_cid_width_range(&mut ranges, 500, 900, 600.0);
        insert_cid_width_range(&mut ranges, 100, 400, 500.0);
        insert_cid_width_range(&mut ranges, 350, 950, 750.0);
        insert_cid_width_range(&mut ranges, 1000, 1400, 0.0);

        assert_eq!(
            ranges,
            vec![
                (100, 400, 500.0),
                (401, 499, 750.0),
                (500, 900, 600.0),
                (901, 950, 750.0),
                (1000, 1400, 0.0),
            ]
        );
        assert_eq!(lookup_cid_width_range(&ranges, 99), None);
        assert_eq!(lookup_cid_width_range(&ranges, 100), Some(500.0));
        assert_eq!(lookup_cid_width_range(&ranges, 400), Some(500.0));
        assert_eq!(lookup_cid_width_range(&ranges, 450), Some(750.0));
        assert_eq!(lookup_cid_width_range(&ranges, 700), Some(600.0));
        assert_eq!(lookup_cid_width_range(&ranges, 925), Some(750.0));
        assert_eq!(lookup_cid_width_range(&ranges, 951), None);
        assert_eq!(lookup_cid_width_range(&ranges, 1200), Some(0.0));

        let mut type0 = make_font_handle_with_dict_body(
            "F_T0_RANGES",
            "/Type /Font /Subtype /Type0 /BaseFont /CustomSans /Encoding /Identity-H",
        );
        type0.cid_width_ranges = ranges;
        type0.default_cid_width_1000 = 800.0;
        type0.widths_1000.insert(50, 420.0);

        for (code, ch) in [
            (50u32, 'A'),
            (250, 'B'),
            (450, 'C'),
            (700, 'D'),
            (1200, 'E'),
            (2000, 'F'),
        ] {
            let (emitted, visual) = type0.resolve_widths_1000_for_code(code, ch);
            let legacy_emitted = type0.emitted_pdf_width_1000_for_code(code, ch);
            let legacy_visual = type0.pdf_width_1000_for_code(code, ch);
            assert!((emitted - legacy_emitted).abs() < 1e-4);
            assert!((visual - legacy_visual).abs() < 1e-4);
        }
        let (zero_emitted, zero_visual) = type0.resolve_widths_1000_for_code(1200, 'E');
        assert_eq!(zero_emitted, 0.0);
        assert!((zero_visual - 800.0).abs() < 1e-4);
    }

    #[test]
    fn scalar_bfrange_preserves_multichar_ligatures_combining_and_surrogates() {
        let cmap = concat!(
            "begincmap\n",
            "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n",
            "7 beginbfrange\n",
            "<0001> <0001> <00660069>\n", // 2-char single entry: "fi"
            "<0002> <0003> <00660069>\n", // 2-char range: "fi", "fj"
            "<0004> <0004> <006600660069>\n", // 3-char single entry: "ffi"
            "<0005> <0006> <00650301>\n", // combining sequence range: "e\u{0301}", "e\u{0302}"
            "<0010> <0012> <0041>\n",     // single-char range: "A", "B", "C"
            "<0020> <0021> <D83DDE00>\n", // surrogate-pair range: U+1F600, U+1F601
            "<0030> <0032> <D7FF>\n",     // crosses surrogate gap: U+D7FF valid, U+D800.. skipped
            "endbfrange\n",
            "endcmap\n",
        );

        let mut to_unicode = HashMap::new();
        let mut symbol_pua = HashMap::new();
        let mut other_pua = HashMap::new();
        let mut code_order = Vec::new();
        parse_tounicode_cmap(
            cmap.as_bytes(),
            &mut to_unicode,
            &mut symbol_pua,
            &mut other_pua,
            &mut code_order,
        );

        assert_eq!(
            to_unicode.get(&vec![0x00, 0x01]).map(String::as_str),
            Some("fi")
        );
        assert_eq!(
            to_unicode.get(&vec![0x00, 0x02]).map(String::as_str),
            Some("fi")
        );
        assert_eq!(
            to_unicode.get(&vec![0x00, 0x03]).map(String::as_str),
            Some("fj")
        );
        assert_eq!(
            to_unicode.get(&vec![0x00, 0x04]).map(String::as_str),
            Some("ffi")
        );
        assert_eq!(
            to_unicode.get(&vec![0x00, 0x05]).map(String::as_str),
            Some("e\u{0301}")
        );
        assert_eq!(
            to_unicode.get(&vec![0x00, 0x06]).map(String::as_str),
            Some("e\u{0302}")
        );
        assert_eq!(
            to_unicode.get(&vec![0x00, 0x10]).map(String::as_str),
            Some("A")
        );
        assert_eq!(
            to_unicode.get(&vec![0x00, 0x11]).map(String::as_str),
            Some("B")
        );
        assert_eq!(
            to_unicode.get(&vec![0x00, 0x12]).map(String::as_str),
            Some("C")
        );
        assert_eq!(
            to_unicode.get(&vec![0x00, 0x20]).map(String::as_str),
            Some("\u{1F600}")
        );
        assert_eq!(
            to_unicode.get(&vec![0x00, 0x21]).map(String::as_str),
            Some("\u{1F601}")
        );
        assert_eq!(
            to_unicode.get(&vec![0x00, 0x30]).map(String::as_str),
            Some("\u{D7FF}")
        );
        assert!(
            !to_unicode.contains_key(&vec![0x00, 0x31]),
            "surrogate code point 0xD800 must be skipped"
        );
        assert!(
            !to_unicode.contains_key(&vec![0x00, 0x32]),
            "surrogate code point 0xD801 must be skipped"
        );
    }

    #[test]
    fn two_level_outline_cache_scope_style_transitions_and_eviction() {
        let mut atlas = FontAtlas::new(None);
        atlas.register_font(make_font_handle("F1", "Helvetica"));
        let trm = test_trm(72.0, 720.0);
        let crop = [0.0, 0.0, 612.0, 792.0];

        // Resolve a regular style scope and cache 'A', then verify build_outline_trm hits the same ID.
        let handle = atlas.get_arc("F1");
        let mut regular_scope =
            atlas.outline_style_scope("F1", handle.clone(), trm, 0, Some(false), Some(false));
        let a_scoped = atlas
            .build_outline_in_scope(&mut regular_scope, Some(b'A' as u32), 'A')
            .expect("regular A outline");
        let a_compat = atlas
            .build_outline_trm(
                "F1",
                Some(b'A' as u32),
                'A',
                test_trm(120.0, 640.0),
                crop,
                0,
                Some(false),
                Some(false),
            )
            .expect("compat A outline");
        assert_eq!(a_scoped.outline_id, a_compat.outline_id);
        assert_eq!(atlas.cache_stats(), (1, 1));

        // Transition to bold style: must allocate a distinct bucket and outline ID.
        let mut bold_scope =
            atlas.outline_style_scope("F1", handle, trm, 0, Some(true), Some(false));
        let a_bold = atlas
            .build_outline_in_scope(&mut bold_scope, Some(b'A' as u32), 'A')
            .expect("bold A outline");
        assert_ne!(a_bold.outline_id, a_scoped.outline_id);
        assert_eq!(atlas.local_outline_buckets.len(), 2);

        // Fill across multiple style buckets up to MAX_LOCAL_OUTLINE_CACHE_ENTRIES and trigger eviction.
        let remaining = MAX_LOCAL_OUTLINE_CACHE_ENTRIES - atlas.local_outline_cache_entries;
        for i in 0..remaining {
            let style_key = OutlineStyleKey {
                font_key: format!("Style{}", i % 16),
                linear_q: [12_000, 0, 0, 12_000],
                rotate_deg: 0,
                override_bold: Some(i % 2 == 0),
                override_italic: Some(false),
            };
            let bidx = atlas.ensure_style_bucket(&style_key);
            atlas.local_outline_buckets[bidx].insert(
                OutlineGlyphKey {
                    raw_code: Some(i as u32),
                    ch: ' ',
                },
                None,
            );
            atlas.local_outline_cache_entries += 1;
        }
        assert_eq!(
            atlas.local_outline_cache_entries,
            MAX_LOCAL_OUTLINE_CACHE_ENTRIES
        );

        // A cache miss ('B') triggers eviction across all buckets, advances epoch, and allocates
        // a strictly greater outline_id; re-querying 'A' on the same scope also misses and
        // allocates a strictly greater outline_id without reusing any evicted ID.
        let max_id_before = a_bold.outline_id.max(a_scoped.outline_id);
        let b_triggers_eviction = atlas
            .build_outline_in_scope(&mut regular_scope, Some(b'B' as u32), 'B')
            .expect("eviction-triggering B outline");
        assert!(
            b_triggers_eviction.outline_id > max_id_before,
            "outline_id must remain strictly monotonic after cache eviction"
        );
        assert_eq!(atlas.local_outline_cache_entries, 1);

        let a_after_eviction = atlas
            .build_outline_in_scope(&mut regular_scope, Some(b'A' as u32), 'A')
            .expect("post-eviction A outline");
        assert!(
            a_after_eviction.outline_id > b_triggers_eviction.outline_id,
            "re-building evicted glyph must allocate a strictly newer outline_id"
        );
        assert_eq!(atlas.local_outline_cache_entries, 2);
    }

    #[test]
    fn unicode_cmap_match_lookup_hits_and_respects_replaced_embedded_ttf() {
        let mut handle = make_subsetted_font_handle("F_CMAP", "ABCDEF+InterSubset");
        let inter_bytes: Arc<[u8]> = Arc::from(bundled_font_ttf_bytes(BundledFont::InterRegular));
        handle.embedded_sfnt_cache =
            CachedSfntFace::from_bytes(Arc::clone(&inter_bytes)).map(Arc::new);
        handle.embedded_ttf = Some(inter_bytes);
        handle.embedded_is_sfnt = true;

        let (expected_a, expected_b) = {
            let mut seed = handle
                .unicode_cmap_match_lookup()
                .expect("seed cmap lookup");
            (seed.matches(None, 'A'), seed.matches(None, 'B'))
        };
        {
            let mut lookup = handle
                .unicode_cmap_match_lookup()
                .expect("run-scoped cmap lookup");
            // Hit for 'A', hit for 'B', miss-then-insert for 'C', then hit for 'C'.
            assert_eq!(lookup.matches(None, 'A'), expected_a);
            assert_eq!(lookup.matches(None, 'B'), expected_b);
            let c_first = lookup.matches(None, 'C');
            let c_second = lookup.matches(None, 'C');
            assert_eq!(c_first, c_second);
        }

        // Replacing embedded_ttf invalidates cached_sfnt and causes unicode_cmap_match_lookup to return None.
        let mut replaced = handle.clone();
        replaced.embedded_ttf = Some(Arc::from(bundled_font_ttf_bytes(BundledFont::InterBold)));
        assert!(
            replaced.unicode_cmap_match_lookup().is_none(),
            "replacing embedded_ttf must bypass stale unicode_cmap_match_cache"
        );
    }

    #[test]
    fn deferred_page_fonts_skip_unused_handles_preserve_unique_names_and_materialize_siblings() {
        // Build a minimal PDF declaring 3 page fonts:
        // /F1 (Helvetica, rendered by Tf), /F2 (Helvetica-Bold, unused sibling), /F3 (Courier, unused).
        let stream = b"BT /F1 12 Tf 72 720 Td (Hello) Tj ET\n";
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R /F2 5 0 R /F3 6 0 R >> >> /Contents 7 0 R >>"
                    .to_vec(),
            ),
            (
                4,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
                    .to_vec(),
            ),
            (
                5,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>"
                    .to_vec(),
            ),
            (
                6,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Courier /Encoding /WinAnsiEncoding >>"
                    .to_vec(),
            ),
            (7, crate::test_pdf_builder::stream_obj("", stream)),
        ]);

        let mut session =
            crate::session::PdfSession::open(Arc::new(pdf), None).expect("open minimal PDF");
        let scene = session.ensure_page_scene(0).expect("extract scene 0");

        // Only Tf-selected /F1 is materialized; unused /F2 and /F3 stay deferred.
        assert!(session.font_atlas().is_font_materialized("F1"));
        assert!(!session.font_atlas().is_font_materialized("F2"));
        assert!(!session.font_atlas().is_font_materialized("F3"));

        // Resource name collision checks still see deferred /F2 and /F3.
        assert!(session.font_atlas().contains_resource_name("F2"));
        assert!(session.font_atlas().contains_resource_name("F3"));
        assert_eq!(session.font_atlas().unique_resource_name("F2"), "F2.1");
        assert_eq!(session.font_atlas().unique_resource_name("F3"), "F3.1");

        // Inline bold toggle discovers and materializes the declared-but-unrendered sibling /F2.
        let node_id = scene
            .root
            .children
            .iter()
            .find_map(|n| match n.as_ref() {
                crate::scene::SceneNode::TextFrame(tf) => Some(tf.id.clone()),
                _ => None,
            })
            .expect("text node");
        let styled = scene
            .with_inline_style(
                session.font_atlas(),
                &node_id,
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
            )
            .expect("apply inline bold");
        let styled_tf = styled
            .root
            .children
            .iter()
            .find_map(|n| match n.as_ref() {
                crate::scene::SceneNode::TextFrame(tf) if tf.id == node_id => Some(tf),
                _ => None,
            })
            .expect("styled text node");
        assert_eq!(
            styled_tf.runs[0].font_key.as_ref(),
            "F2",
            "with_inline_style must discover declared-but-unrendered bold sibling /F2"
        );
        assert!(session.font_atlas().is_font_materialized("F2"));
    }

    #[test]
    fn lazy_type0_reverse_tounicode_skips_notdef_after_hydration() {
        // Build a minimal PDF with a lazy-hydrated Type0 SFNT font whose /ToUnicode maps 'A'
        // to CID 0x0001 (out-of-range / unmapped GID 0 in embedded SFNT) BEFORE CID 0x0002
        // (valid renderable GID for 'A' in embedded InterRegular SFNT).
        let ttf_bytes = bundled_font_ttf_bytes(BundledFont::InterRegular);
        let font_ref = FontRef::new(ttf_bytes).expect("parse InterRegular");
        let a_gid = font_ref
            .charmap()
            .map('A')
            .expect("InterRegular has 'A'")
            .to_u32();
        let invalid_cid = u32::from(font_ref.maxp().expect("maxp").num_glyphs()) + 10;
        let cmap = format!(
            "begincmap\n1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n\
             2 beginbfchar\n<{invalid_cid:04X}> <0041>\n<{a_gid:04X}> <0041>\nendbfchar\nendcmap\n"
        );
        let stream = format!("BT /F1 12 Tf 72 720 Td <{a_gid:04X}> Tj ET\n");

        let desc_font = format!(
            "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /ABCDEF+Inter-Regular /CIDToGIDMap /Identity /DW 600 /W [{invalid_cid} [600] {a_gid} [650]] /FontDescriptor 6 0 R >>"
        );
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 9 0 R >>"
                    .to_vec(),
            ),
            (
                4,
                b"<< /Type /Font /Subtype /Type0 /BaseFont /ABCDEF+Inter-Regular /Encoding /Identity-H /DescendantFonts [5 0 R] /ToUnicode 8 0 R >>"
                    .to_vec(),
            ),
            (5, desc_font.into_bytes()),
            (
                6,
                b"<< /Type /FontDescriptor /FontName /ABCDEF+Inter-Regular /Flags 32 /FontFile2 7 0 R >>"
                    .to_vec(),
            ),
            (7, crate::test_pdf_builder::stream_obj("", ttf_bytes)),
            (8, crate::test_pdf_builder::stream_obj("", cmap.as_bytes())),
            (9, crate::test_pdf_builder::stream_obj("", stream.as_bytes())),
        ]);

        let mut session =
            crate::session::PdfSession::open(Arc::new(pdf), None).expect("open Type0 PDF");
        let _scene = session.ensure_page_scene(0).expect("extract scene 0");

        let handle = session.font_atlas().get("F1").expect("F1 handle");
        assert!(
            !handle.is_embedded_font_hydrated(),
            "cold ensure_page_scene must leave lazy Type0 SFNT unhydrated"
        );
        assert!(
            handle.reverse_to_unicode.get().is_none(),
            "cold ensure_page_scene must not eagerly build reverse_to_unicode"
        );

        // Editing triggers lazy reverse_to_unicode with allow_hydrate = true, skipping invalid_cid
        // and returning the valid renderable a_gid code instead of None.
        let expected_bytes = vec![(a_gid >> 8) as u8, (a_gid & 0xFF) as u8];
        assert_eq!(handle.encode_char('A'), Some(expected_bytes));
        assert!(handle.is_embedded_font_hydrated());
    }

    fn build_minimal_bare_cid_cff_for_test(cids: &[u16]) -> Vec<u8> {
        fn encode_int(v: i32) -> Vec<u8> {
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
            out.push(2);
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
        let string_idx = build_index(&[b"Adobe", b"Identity"]);
        let gsubr_idx = build_index(&[]);

        let mut box_cs = Vec::new();
        box_cs.extend_from_slice(&encode_int(50));
        box_cs.extend_from_slice(&encode_int(0));
        box_cs.push(21);
        box_cs.extend_from_slice(&encode_int(450));
        box_cs.push(6);
        box_cs.extend_from_slice(&encode_int(700));
        box_cs.push(7);
        box_cs.extend_from_slice(&encode_int(-450));
        box_cs.push(6);
        box_cs.push(14);

        let mut cs_items: Vec<&[u8]> = vec![&box_cs];
        for _ in cids {
            cs_items.push(&box_cs);
        }
        let charstrings_idx = build_index(&cs_items);

        let mut charset = vec![0u8];
        for &cid in cids {
            charset.extend_from_slice(&cid.to_be_bytes());
        }

        let private_dict = [0x8Bu8, 20];
        let fd_array_placeholder = {
            let mut fd = Vec::new();
            fd.extend_from_slice(&encode_int(private_dict.len() as i32));
            fd.extend_from_slice(&encode_i32_5(0));
            fd.push(18);
            build_index(&[&fd])
        };
        let mut fd_select = vec![3u8];
        fd_select.extend_from_slice(&1u16.to_be_bytes());
        fd_select.extend_from_slice(&0u16.to_be_bytes());
        fd_select.push(0);
        fd_select.extend_from_slice(&((1 + cids.len()) as u16).to_be_bytes());

        let build_top_dict = |charset_off: usize,
                              charstrings_off: usize,
                              fdarray_off: usize,
                              fdselect_off: usize| {
            let mut td = Vec::new();
            td.extend_from_slice(&encode_int(391));
            td.extend_from_slice(&encode_int(392));
            td.extend_from_slice(&encode_int(0));
            td.extend_from_slice(&[12, 30]);
            td.extend_from_slice(&encode_i32_5(charset_off as i32));
            td.push(15);
            td.extend_from_slice(&encode_i32_5(charstrings_off as i32));
            td.push(17);
            td.extend_from_slice(&encode_i32_5(fdarray_off as i32));
            td.extend_from_slice(&[12, 36]);
            td.extend_from_slice(&encode_i32_5(fdselect_off as i32));
            td.extend_from_slice(&[12, 37]);
            td
        };

        let td_dummy = build_top_dict(100_000, 100_000, 100_000, 100_000);
        let top_idx_dummy = build_index(&[&td_dummy]);
        let base = header.len()
            + name_idx.len()
            + top_idx_dummy.len()
            + string_idx.len()
            + gsubr_idx.len();
        let charset_off = base;
        let fdselect_off = charset_off + charset.len();
        let charstrings_off = fdselect_off + fd_select.len();
        let fdarray_off = charstrings_off + charstrings_idx.len();
        let private_off = fdarray_off + fd_array_placeholder.len();

        let mut fd = Vec::new();
        fd.extend_from_slice(&encode_int(private_dict.len() as i32));
        fd.extend_from_slice(&encode_i32_5(private_off as i32));
        fd.push(18);
        let fd_array = build_index(&[&fd]);

        let top_dict = build_top_dict(charset_off, charstrings_off, fdarray_off, fdselect_off);
        let top_idx = build_index(&[&top_dict]);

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

    #[test]
    fn combining_mark_and_tier4_fallback_helpers_preserve_lazy_invariance() {
        let ttf_bytes = bundled_font_ttf_bytes(BundledFont::InterRegular);
        let cmap = "begincmap\n1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n\
             1 beginbfchar\n<0001> <0041>\nendbfchar\nendcmap\n";
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 8 0 R >>"
                    .to_vec(),
            ),
            (
                4,
                b"<< /Type /Font /Subtype /Type0 /BaseFont /ABCDEF+Inter-Regular /Encoding /Identity-H /DescendantFonts [5 0 R] /ToUnicode 7 0 R >>"
                    .to_vec(),
            ),
            (
                5,
                b"<< /Type /Font /Subtype /CIDFontType2 /BaseFont /ABCDEF+Inter-Regular /CIDToGIDMap /Identity /DW 600 /W [1 [650]] /FontDescriptor 6 0 R >>"
                    .to_vec(),
            ),
            (
                6,
                b"<< /Type /FontDescriptor /FontName /ABCDEF+Inter-Regular /Flags 32 /FontFile2 9 0 R >>"
                    .to_vec(),
            ),
            (7, crate::test_pdf_builder::stream_obj("", cmap.as_bytes())),
            (
                8,
                crate::test_pdf_builder::stream_obj("", b"BT /F1 12 Tf <0001> Tj ET"),
            ),
            (9, crate::test_pdf_builder::stream_obj("", ttf_bytes)),
        ]);

        let reader = Arc::new(PdfDocumentReader::parse(&pdf).expect("open PDF"));
        let source: Arc<dyn ByteSource> = Arc::new(pdf.clone());
        let font_val = reader.read_object(&pdf, 4).expect("font obj");
        let handle = PdfFontHandle::from_pdf_font_dict_with_source(
            "F1",
            &font_val,
            &reader,
            &pdf,
            Some((&reader, &source)),
        );
        assert!(!handle.is_embedded_font_hydrated());

        // Combining mark fallback must not hydrate the lazy SFNT stream.
        let comb_w = handle.resolve_visual_width_fallback_1000(0x0301, '\u{0301}', false);
        assert!(
            !handle.is_embedded_font_hydrated(),
            "combining-mark visual fallback must not hydrate lazy embedded font"
        );
        assert!(comb_w >= 0.0);

        // Space width fallback must also stay non-hydrating and match tier4_width_1000(' ').
        let space_w = handle.space_width_1000();
        assert!(
            !handle.is_embedded_font_hydrated(),
            "space_width_1000 must not hydrate lazy embedded font"
        );
        assert!(space_w > 0.0);
        assert!((space_w - handle.tier4_width_1000(' ')).abs() < 1e-4);

        // Unembedded Standard-14 font falls through to tier4_width_1000 for both char and space.
        let std14_handle = make_font_handle("F2", "Helvetica");
        assert!(
            (std14_handle.pdf_width_1000_for_char('A') - std14_handle.tier4_width_1000('A')).abs()
                < 1e-4
        );
        assert!(
            (std14_handle.space_width_1000() - std14_handle.tier4_width_1000(' ')).abs() < 1e-4
        );
    }

    #[test]
    fn sfnt_outlines_and_num_glyphs_supports_uncached_font_ref() {
        let ttf_bytes = bundled_font_ttf_bytes(BundledFont::InterRegular);
        let font = FontRef::new(ttf_bytes).expect("valid bundled SFNT");
        let (outlines, num_glyphs) = sfnt_outlines_and_num_glyphs(None, &font);
        assert!(matches!(outlines, SfntOutlines::Owned(_)));
        assert_eq!(num_glyphs, u32::from(font.maxp().unwrap().num_glyphs()));
        let gid = font.charmap().map('A').expect("A gid");
        assert!(outlines.as_ref().get(gid).is_some());

        let cached = CachedSfntFace::from_bytes(Arc::from(ttf_bytes)).expect("cached face");
        let (cached_outlines, cached_num_glyphs) =
            sfnt_outlines_and_num_glyphs(Some(&cached), &font);
        assert!(matches!(cached_outlines, SfntOutlines::Borrowed(_)));
        assert_eq!(cached_num_glyphs, num_glyphs);
        assert!(cached_outlines.as_ref().get(gid).is_some());
    }

    #[test]
    fn bare_cff_eager_and_lazy_hydration_produce_matching_cid_to_gid_and_outlines() {
        let cff_bytes = build_minimal_bare_cid_cff_for_test(&[10, 11]);
        let cmap = "begincmap\n1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n\
             2 beginbfchar\n<000A> <0041>\n<000B> <0042>\nendbfchar\nendcmap\n";
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 8 0 R >>"
                    .to_vec(),
            ),
            (
                4,
                b"<< /Type /Font /Subtype /Type0 /BaseFont /ABCDEF+TestCIDCFF /Encoding /Identity-H /DescendantFonts [5 0 R] /ToUnicode 7 0 R >>"
                    .to_vec(),
            ),
            (
                5,
                b"<< /Type /Font /Subtype /CIDFontType0 /BaseFont /ABCDEF+TestCIDCFF /DW 500 /W [10 [600] 11 [620]] /FontDescriptor 6 0 R >>"
                    .to_vec(),
            ),
            (
                6,
                b"<< /Type /FontDescriptor /FontName /ABCDEF+TestCIDCFF /Flags 4 /FontFile3 9 0 R >>"
                    .to_vec(),
            ),
            (7, crate::test_pdf_builder::stream_obj("", cmap.as_bytes())),
            (
                8,
                crate::test_pdf_builder::stream_obj("", b"BT /F1 12 Tf <000A> Tj ET"),
            ),
            (
                9,
                crate::test_pdf_builder::stream_obj("/Subtype /CIDFontType0C", &cff_bytes),
            ),
        ]);

        let reader = Arc::new(PdfDocumentReader::parse(&pdf).expect("open CFF PDF"));
        let source: Arc<dyn ByteSource> = Arc::new(pdf.clone());
        let font_val = reader.read_object(&pdf, 4).expect("font obj");

        let eager =
            PdfFontHandle::from_pdf_font_dict_with_source("F1", &font_val, &reader, &pdf, None);
        assert!(eager.is_embedded_font_hydrated());
        assert_eq!(eager.cff_cid_to_gid_map().get(&10), Some(&1));
        assert_eq!(eager.cff_cid_to_gid_map().get(&11), Some(&2));
        let eager_cache = eager.cached_sfnt().expect("eager wrapped SFNT");

        let lazy = PdfFontHandle::from_pdf_font_dict_with_source(
            "F1",
            &font_val,
            &reader,
            &pdf,
            Some((&reader, &source)),
        );
        assert!(!lazy.is_embedded_font_hydrated());
        let lazy_cache = lazy.cached_sfnt().expect("lazy hydrated wrapped SFNT");
        assert!(lazy.is_embedded_font_hydrated());
        assert_eq!(lazy.cff_cid_to_gid_map(), eager.cff_cid_to_gid_map());
        assert_eq!(lazy_cache.num_glyphs(), eager_cache.num_glyphs());
        assert_eq!(
            lazy.resolve_gid(lazy_cache.skrifa_font(), Some(10), 'A'),
            eager.resolve_gid(eager_cache.skrifa_font(), Some(10), 'A')
        );
    }

    #[test]
    fn register_deferred_indirect_font_populates_resource_name_and_object_alias() {
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>"
                    .to_vec(),
            ),
            (
                4,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
            ),
            (
                5,
                crate::test_pdf_builder::stream_obj("", b"BT /F1 12 Tf (Hi) Tj ET"),
            ),
        ]);
        let reader = Arc::new(PdfDocumentReader::parse(&pdf).expect("open PDF"));
        let source: Arc<dyn ByteSource> = Arc::new(pdf);
        let mut atlas = FontAtlas::new(None);
        atlas.register_deferred_indirect_font(
            (4, 0),
            "__fx4__F1".to_string(),
            CosValue::Ref(4, 0),
            Arc::clone(&reader),
            Arc::clone(&source),
        );
        assert!(atlas.contains_resource_name("F1"));
        assert!(atlas.alias_by_object("__fx4__F1_alias".to_string(), (4, 0)));
        let orig = atlas.get_arc("__fx4__F1").expect("original deferred font");
        let aliased = atlas
            .get_arc("__fx4__F1_alias")
            .expect("aliased deferred font");
        assert!(Arc::ptr_eq(&orig, &aliased));
        assert_eq!(orig.std14, Some(Std14Font::Helvetica));
    }
}
