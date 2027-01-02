use std::borrow::Cow;
use std::cell::RefCell;
use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
#[cfg(test)]
use std::sync::atomic::AtomicUsize;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, OnceLock, RwLock};

use flate2::{Decompress, FlushDecompress, Status};

use crate::{PdfError, PdfResult};

/// PDF Cross-Reference entry locating an indirect object inside a `ByteSource`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum XRefEntry {
    /// Uncompressed indirect object at exact byte offset in the PDF file.
    InUse { offset: usize, generation: u16 },
    /// Compressed object stored inside an Object Stream (`/Type /ObjStm`).
    Compressed {
        stream_obj_num: u32,
        index_in_stream: usize,
    },
    /// Freed object tombstone preventing older `/Prev` revisions from resurrecting deleted objects.
    Free,
}

/// Core ISO 32000-2 COS value representation.
#[derive(Debug, Clone, PartialEq)]
pub enum CosValue {
    Null,
    Bool(bool),
    Int(i64),
    Real(f64),
    Name(String),
    Str(Vec<u8>),
    Array(Vec<CosValue>),
    Dict(BTreeMap<String, CosValue>),
    Ref(u32, u16),
    Stream {
        dict: BTreeMap<String, CosValue>,
        /// Exact byte range `[start..end)` of raw stream payload inside the source PDF slice.
        data_range: (usize, usize),
    },
}

impl CosValue {
    pub fn as_dict(&self) -> Option<&BTreeMap<String, CosValue>> {
        match self {
            CosValue::Dict(d) => Some(d),
            CosValue::Stream { dict, .. } => Some(dict),
            _ => None,
        }
    }

    pub fn into_dict(self) -> Option<BTreeMap<String, CosValue>> {
        match self {
            CosValue::Dict(d) => Some(d),
            CosValue::Stream { dict, .. } => Some(dict),
            _ => None,
        }
    }

    pub fn as_array(&self) -> Option<&[CosValue]> {
        match self {
            CosValue::Array(a) => Some(a),
            _ => None,
        }
    }

    pub fn into_array(self) -> Option<Vec<CosValue>> {
        match self {
            CosValue::Array(a) => Some(a),
            _ => None,
        }
    }

    pub fn as_name(&self) -> Option<&str> {
        match self {
            CosValue::Name(n) => Some(n.as_str()),
            _ => None,
        }
    }

    pub fn as_int(&self) -> Option<i64> {
        match self {
            CosValue::Int(i) => Some(*i),
            _ => None,
        }
    }

    pub fn as_f32(&self) -> Option<f32> {
        match self {
            CosValue::Int(i) => Some(*i as f32),
            CosValue::Real(r) => Some(*r as f32),
            _ => None,
        }
    }

    pub fn as_ref(&self) -> Option<(u32, u16)> {
        match self {
            CosValue::Ref(num, gen_num) => Some((*num, *gen_num)),
            _ => None,
        }
    }

    pub fn as_bytes(&self) -> Option<&[u8]> {
        match self {
            CosValue::Str(b) => Some(b.as_slice()),
            _ => None,
        }
    }
}

/// Borrowed or arena-backed UTF-8 string slice for PDF content-stream names.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ContentStr<'a> {
    Borrowed(&'a str),
    Arena(usize, usize),
}

/// Borrowed or arena-backed byte slice for PDF content-stream strings.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ContentBytes<'a> {
    Borrowed(&'a [u8]),
    Arena(usize, usize),
}

/// Lightweight borrowed COS operand representation for PDF content streams.
///
/// Unescaped names and literal strings borrow directly from the content stream
/// slice, while escaped names/strings, hex strings, arrays, and dictionaries
/// reference reusable flat buffers inside a [`ContentOperandArena`].
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum ContentOperand<'a> {
    Null,
    Bool(bool),
    Int(i64),
    Real(f64),
    Name(ContentStr<'a>),
    Str(ContentBytes<'a>),
    Array { start: usize, len: usize },
    Dict { start: usize, len: usize },
}

impl<'a> ContentOperand<'a> {
    pub fn as_int(&self) -> Option<i64> {
        match self {
            ContentOperand::Int(i) => Some(*i),
            _ => None,
        }
    }

    pub fn as_f32(&self) -> Option<f32> {
        match self {
            ContentOperand::Int(i) => Some(*i as f32),
            ContentOperand::Real(r) => Some(*r as f32),
            _ => None,
        }
    }
}

/// Reusable arena holding flat backing buffers for PDF content-stream operands.
///
/// Clearing the arena after each operator dispatch resets all lengths while
/// retaining allocated capacities across tokens.
#[derive(Debug, Default)]
pub struct ContentOperandArena<'a> {
    operands: Vec<ContentOperand<'a>>,
    array_items: Vec<ContentOperand<'a>>,
    dict_entries: Vec<(ContentStr<'a>, ContentOperand<'a>)>,
    staging_items: Vec<ContentOperand<'a>>,
    staging_dict_entries: Vec<(ContentStr<'a>, ContentOperand<'a>)>,
    bytes: Vec<u8>,
    strings: String,
}

impl<'a> ContentOperandArena<'a> {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn clear(&mut self) {
        self.operands.clear();
        self.array_items.clear();
        self.dict_entries.clear();
        self.staging_items.clear();
        self.staging_dict_entries.clear();
        self.bytes.clear();
        self.strings.clear();
    }

    pub fn len(&self) -> usize {
        self.operands.len()
    }

    pub fn is_empty(&self) -> bool {
        self.operands.is_empty()
    }

    pub fn last(&self) -> Option<ContentOperand<'a>> {
        self.operands.last().copied()
    }

    pub fn as_slice(&self) -> &[ContentOperand<'a>] {
        &self.operands
    }

    pub fn resolve_str<'b>(&'b self, s: ContentStr<'a>) -> &'b str
    where
        'a: 'b,
    {
        match s {
            ContentStr::Borrowed(borrowed) => borrowed,
            ContentStr::Arena(start, end) => &self.strings[start..end],
        }
    }

    pub fn resolve_bytes<'b>(&'b self, b: ContentBytes<'a>) -> &'b [u8]
    where
        'a: 'b,
    {
        match b {
            ContentBytes::Borrowed(borrowed) => borrowed,
            ContentBytes::Arena(start, end) => &self.bytes[start..end],
        }
    }

    pub fn as_name<'b>(&'b self, op: ContentOperand<'a>) -> Option<&'b str>
    where
        'a: 'b,
    {
        match op {
            ContentOperand::Name(s) => Some(self.resolve_str(s)),
            _ => None,
        }
    }

    pub fn as_bytes<'b>(&'b self, op: ContentOperand<'a>) -> Option<&'b [u8]>
    where
        'a: 'b,
    {
        match op {
            ContentOperand::Str(b) => Some(self.resolve_bytes(b)),
            _ => None,
        }
    }

    pub fn as_array(&self, op: ContentOperand<'a>) -> Option<&[ContentOperand<'a>]> {
        match op {
            ContentOperand::Array { start, len } => Some(&self.array_items[start..start + len]),
            _ => None,
        }
    }

    pub fn dict_get(&self, start: usize, len: usize, key: &str) -> Option<ContentOperand<'a>> {
        self.dict_entries[start..start + len]
            .iter()
            .rev()
            .find(|(k, _)| self.resolve_str(*k) == key)
            .map(|(_, v)| *v)
    }

    pub fn to_cos_value(&self, op: ContentOperand<'a>) -> CosValue {
        match op {
            ContentOperand::Null => CosValue::Null,
            ContentOperand::Bool(b) => CosValue::Bool(b),
            ContentOperand::Int(i) => CosValue::Int(i),
            ContentOperand::Real(r) => CosValue::Real(r),
            ContentOperand::Name(s) => CosValue::Name(self.resolve_str(s).to_owned()),
            ContentOperand::Str(b) => CosValue::Str(self.resolve_bytes(b).to_vec()),
            ContentOperand::Array { start, len } => CosValue::Array(
                self.array_items[start..start + len]
                    .iter()
                    .map(|&item| self.to_cos_value(item))
                    .collect(),
            ),
            ContentOperand::Dict { start, len } => {
                let mut map = BTreeMap::new();
                for &(k, v) in &self.dict_entries[start..start + len] {
                    map.insert(self.resolve_str(k).to_owned(), self.to_cos_value(v));
                }
                CosValue::Dict(map)
            }
        }
    }
}

impl<'a> std::ops::Index<usize> for ContentOperandArena<'a> {
    type Output = ContentOperand<'a>;

    fn index(&self, index: usize) -> &Self::Output {
        &self.operands[index]
    }
}

enum ParsedNumber {
    Int(i64),
    Real(f64),
}

const POW10_F64: [f64; 16] = [
    1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9, 1e10, 1e11, 1e12, 1e13, 1e14, 1e15,
];

#[cold]
fn parse_pdf_number_fallback(token: &[u8]) -> Option<ParsedNumber> {
    let s = std::str::from_utf8(token).ok()?;
    if token.iter().any(|&b| matches!(b, b'.' | b'e' | b'E')) {
        s.parse::<f64>().ok().map(ParsedNumber::Real)
    } else {
        match s.parse::<i64>() {
            Ok(num) => Some(ParsedNumber::Int(num)),
            Err(err)
                if matches!(
                    err.kind(),
                    std::num::IntErrorKind::PosOverflow | std::num::IntErrorKind::NegOverflow
                ) =>
            {
                s.parse::<f64>().ok().map(ParsedNumber::Real)
            }
            Err(_) => None,
        }
    }
}

fn parse_pdf_number(token: &[u8]) -> Option<ParsedNumber> {
    if token.is_empty() {
        return None;
    }
    let mut i = 0usize;
    let neg = match token[0] {
        b'-' => {
            i = 1;
            true
        }
        b'+' => {
            i = 1;
            false
        }
        _ => false,
    };
    if i >= token.len() {
        return None;
    }

    let mut mantissa: u64 = 0;
    let mut has_digit = false;
    let mut has_dot = false;
    let mut sig_digits: u32 = 0;
    let mut frac_digits: usize = 0;

    while i < token.len() {
        let b = token[i];
        if b.is_ascii_digit() {
            has_digit = true;
            let d = u64::from(b - b'0');
            if has_dot {
                frac_digits += 1;
            }
            if mantissa != 0 || d != 0 {
                sig_digits += 1;
                if sig_digits > 18 || (has_dot && sig_digits > 15) {
                    return parse_pdf_number_fallback(token);
                }
                mantissa = mantissa * 10 + d;
            }
        } else if b == b'.' && !has_dot {
            has_dot = true;
            if sig_digits > 15 {
                return parse_pdf_number_fallback(token);
            }
        } else if matches!(b, b'e' | b'E') {
            return parse_pdf_number_fallback(token);
        } else {
            return None;
        }
        i += 1;
    }

    if !has_digit {
        return None;
    }

    if !has_dot {
        let val = mantissa as i64;
        return Some(ParsedNumber::Int(if neg { -val } else { val }));
    }

    if frac_digits >= POW10_F64.len() {
        return parse_pdf_number_fallback(token);
    }

    let mut val = (mantissa as f64) / POW10_F64[frac_digits];
    if neg {
        val = -val;
    }
    Some(ParsedNumber::Real(val))
}

fn decode_name_escapes_into(raw: &[u8], out: &mut Vec<u8>) {
    let mut i = 0;
    while i < raw.len() {
        if raw[i] == b'#'
            && i + 2 < raw.len()
            && let (Some(h1), Some(h2)) = (hex_val(raw[i + 1]), hex_val(raw[i + 2]))
        {
            out.push((h1 << 4) | h2);
            i += 3;
            continue;
        }
        out.push(raw[i]);
        i += 1;
    }
}

fn push_utf8_lossy(bytes: &[u8], out: &mut String) {
    for chunk in bytes.utf8_chunks() {
        out.push_str(chunk.valid());
        if !chunk.invalid().is_empty() {
            out.push('\u{FFFD}');
        }
    }
}

/// Resolved metadata and inherited properties for a single PDF page.
#[derive(Debug, Clone)]
pub struct ResolvedPage {
    pub page_index: usize,
    pub obj_num: u32,
    pub parent_obj_num: u32,
    pub inline_kid_index: Option<usize>,
    pub media_box: [f32; 4],
    pub crop_box: [f32; 4],
    pub rotate_deg: i32,
    pub resources: BTreeMap<String, CosValue>,
    pub content_streams: Vec<CosValue>,
    pub struct_parents: Option<i64>,
}

const MAX_PARENT_TREE_CACHE_NODES: usize = 16_384;
const MAX_PARENT_TREE_CACHE_PATHS: usize = 16_384;
const MAX_PARENT_TREE_CACHE_CHILD_MAPS: usize = 4_096;

/// Memoized metadata for visited StructElem objects during upward `/P` walks.
struct StructElemNode {
    parent_obj: Option<u32>, // None means parent is /StructTreeRoot
    raw_tag: Option<String>,
    kids: Option<CosValue>,
}

/// Bounded document-scoped cache shared across pages for `/ParentTree` resolution.
#[derive(Default)]
struct ParentTreeCache {
    nodes: HashMap<u32, Arc<StructElemNode>>,
    paths: HashMap<u32, Arc<[u32]>>,
    child_pos: HashMap<Option<u32>, Arc<HashMap<u32, usize>>>,
}

/// Shared `/StructTreeRoot` metadata cached once per `PdfDocumentReader`.
struct StructTreeMeta {
    struct_root_obj: Option<u32>,
    role_map: HashMap<String, String>,
    parent_tree_ref: Option<CosValue>,
    root_kids: Option<CosValue>,
    parent_tree_cache: RwLock<ParentTreeCache>,
}

/// Per-page structure-map slot cached in a `OnceLock` cell (blocking on first initialization).
enum PageStructMapSlot {
    Resolved(Option<HashMap<i32, McidStructHint>>),
    Fallback,
}

struct DecodedObjStm {
    data: Vec<u8>,
    offsets: Vec<usize>,
}

impl DecodedObjStm {
    fn resident_bytes(&self) -> usize {
        self.data.capacity().saturating_add(
            self.offsets
                .capacity()
                .saturating_mul(std::mem::size_of::<usize>()),
        )
    }
}

struct CachedObjStm {
    stream: Arc<DecodedObjStm>,
    bytes: usize,
    last_used: AtomicU64,
}

struct ObjStmCache {
    entries: HashMap<u32, CachedObjStm>,
    total_bytes: usize,
    max_bytes: usize,
    max_entries: usize,
    access_clock: AtomicU64,
}

impl ObjStmCache {
    fn new() -> Self {
        Self::with_limits(MAX_OBJ_STM_CACHE_BYTES, MAX_OBJ_STM_CACHE_ENTRIES)
    }

    fn with_limits(max_bytes: usize, max_entries: usize) -> Self {
        Self {
            entries: HashMap::new(),
            total_bytes: 0,
            max_bytes,
            max_entries,
            access_clock: AtomicU64::new(0),
        }
    }

    fn next_tick(&self) -> u64 {
        self.access_clock.fetch_add(1, Ordering::Relaxed) + 1
    }

    fn get(&self, stream_obj_num: u32) -> Option<Arc<DecodedObjStm>> {
        let entry = self.entries.get(&stream_obj_num)?;
        entry.last_used.store(self.next_tick(), Ordering::Relaxed);
        Some(Arc::clone(&entry.stream))
    }

    fn insert(
        &mut self,
        stream_obj_num: u32,
        decoded_stm: Arc<DecodedObjStm>,
    ) -> Arc<DecodedObjStm> {
        let tick = self.next_tick();
        if let Some(existing) = self.entries.get(&stream_obj_num) {
            existing.last_used.store(tick, Ordering::Relaxed);
            return Arc::clone(&existing.stream);
        }

        let entry_bytes = decoded_stm.resident_bytes();
        if entry_bytes > self.max_bytes || self.max_entries == 0 {
            return decoded_stm;
        }

        while self.entries.len() >= self.max_entries
            || self.total_bytes.saturating_add(entry_bytes) > self.max_bytes
        {
            let Some(&victim_key) = self
                .entries
                .iter()
                .min_by_key(|(_, entry)| entry.last_used.load(Ordering::Relaxed))
                .map(|(k, _)| k)
            else {
                break;
            };
            if let Some(removed) = self.entries.remove(&victim_key) {
                self.total_bytes = self.total_bytes.saturating_sub(removed.bytes);
            }
        }

        self.total_bytes = self.total_bytes.saturating_add(entry_bytes);
        self.entries.insert(
            stream_obj_num,
            CachedObjStm {
                stream: Arc::clone(&decoded_stm),
                bytes: entry_bytes,
                last_used: AtomicU64::new(tick),
            },
        );
        decoded_stm
    }
}

/// Cached internal `/Pages` tree node avoiding repeated dict parsing and `/Resources` merges
/// across lazy per-page lookups.
struct CachedPagesNode {
    media_box: [f32; 4],
    crop_box: Option<[f32; 4]>,
    rotate: i32,
    resources: Arc<BTreeMap<String, CosValue>>,
    kids: Vec<CosValue>,
    count: Option<usize>,
    kid_prefix_sums: RwLock<Vec<usize>>,
}

/// Page tree storage: either lazily resolved per-page slots backed by `/Pages /Count` metadata
/// (with transparent fallback to a bounded full walk on malformed `/Count` or cycles) or an
/// eagerly materialized list when root `/Pages` lacks valid `/Count` metadata.
enum PageTreeState {
    Lazy {
        root_ref: CosValue,
        declared_count: usize,
        slots: Vec<OnceLock<ResolvedPage>>,
        fallback_pages: OnceLock<Vec<ResolvedPage>>,
    },
    Eager(Vec<ResolvedPage>),
}

/// Zero-copy PDF COS object reader supporting:
/// - Classic `xref` tables with `/Prev` incremental update chains
/// - PDF 1.5+ Cross-Reference Streams (`/Type /XRef`) and `/ObjStm` compressed objects
/// - Heuristic `N G obj` recovery scanner for damaged PDFs (deferred lazily for non-bootstrap objects)
/// - `FlateDecode` and `ASCIIHexDecode` stream decompression
pub struct PdfDocumentReader {
    header_offset: usize,
    uses_xref_stream: bool,
    xref: RwLock<HashMap<u32, XRefEntry>>,
    xref_repaired: AtomicBool,
    trailer: BTreeMap<String, CosValue>,
    page_tree: PageTreeState,
    pages_node_cache: RwLock<HashMap<u32, Arc<CachedPagesNode>>>,
    struct_tree_meta: OnceLock<Option<StructTreeMeta>>,
    page_struct_maps: Vec<OnceLock<PageStructMapSlot>>,
    struct_tree_index: OnceLock<HashMap<u32, HashMap<i32, McidStructHint>>>,
    obj_stm_cache: RwLock<ObjStmCache>,
    decryptor: Option<super::decrypt::PdfDecryptor>,
    stream_owners: RwLock<HashMap<(usize, usize), (u32, u16)>>,
    #[cfg(test)]
    struct_tree_walk_count: AtomicUsize,
    #[cfg(test)]
    full_struct_tree_walk_count: AtomicUsize,
    #[cfg(test)]
    parent_tree_resolve_count: AtomicUsize,
    #[cfg(test)]
    parent_tree_node_reads: AtomicUsize,
    #[cfg(test)]
    parent_tree_k_index_count: AtomicUsize,
    #[cfg(test)]
    obj_stm_decode_count: AtomicUsize,
    #[cfg(test)]
    xref_header_check_count: AtomicUsize,
    #[cfg(test)]
    page_resolve_count: AtomicUsize,
    #[cfg(test)]
    select_kid_resolve_count: AtomicUsize,
    #[cfg(test)]
    lazy_xref_repair_count: AtomicUsize,
}

fn xref_bootstrap_entry_valid(
    pdf: &[u8],
    xref: &HashMap<u32, XRefEntry>,
    obj_num: u32,
    #[cfg(test)] header_checks: &AtomicUsize,
) -> bool {
    match xref.get(&obj_num) {
        Some(XRefEntry::InUse { offset, generation }) => {
            #[cfg(test)]
            header_checks.fetch_add(1, Ordering::Relaxed);
            xref_inuse_points_to_obj(pdf, obj_num, *offset, *generation)
        }
        Some(XRefEntry::Compressed { .. }) => true,
        Some(XRefEntry::Free) | None => false,
    }
}

fn extract_raw_content_streams(dict: &BTreeMap<String, CosValue>) -> Vec<CosValue> {
    match dict.get("Contents") {
        Some(CosValue::Array(arr)) => arr.clone(),
        Some(CosValue::Null) | None => Vec::new(),
        Some(other) => vec![other.clone()],
    }
}

impl PdfDocumentReader {
    pub fn parse(bytes: &[u8]) -> PdfResult<Self> {
        let header_pos = find_subslice(bytes, b"%PDF-")
            .ok_or_else(|| PdfError::InvalidPdf("Missing %PDF- header".to_string()))?;
        let pdf = &bytes[header_pos..];

        let mut xref = HashMap::new();
        let mut trailer = BTreeMap::new();
        let mut uses_xref_stream = false;

        let xref_broken = if let Some(startxref_offset) = find_startxref(pdf) {
            parse_xref_chain(
                pdf,
                startxref_offset,
                &mut xref,
                &mut trailer,
                &mut uses_xref_stream,
            )?
        } else {
            true
        };

        #[cfg(test)]
        let bootstrap_header_checks = AtomicUsize::new(0);

        // Validate only bootstrap objects (/Root, /Encrypt, /Pages) at open time so opening a
        // multi-hundred-page PDF is O(1) instead of validating every InUse xref entry upfront.
        // Non-bootstrap objects are verified on demand in `read_object`, triggering a one-shot
        // heuristic repair if a corrupt offset is encountered.
        let has_live_entries = xref.values().any(|entry| !matches!(entry, XRefEntry::Free));
        let root_valid = match trailer.get("Root") {
            Some(CosValue::Ref(obj_num, _)) => xref_bootstrap_entry_valid(
                pdf,
                &xref,
                *obj_num,
                #[cfg(test)]
                &bootstrap_header_checks,
            ),
            Some(CosValue::Dict(_)) => true,
            _ => false,
        };
        let encrypt_valid = match trailer.get("Encrypt") {
            Some(CosValue::Ref(obj_num, _)) => xref_bootstrap_entry_valid(
                pdf,
                &xref,
                *obj_num,
                #[cfg(test)]
                &bootstrap_header_checks,
            ),
            _ => true,
        };

        let mut xref_repaired = false;
        if !has_live_entries {
            scan_indirect_objects_heuristic(pdf, &mut xref, &mut trailer, false)?;
            xref_repaired = true;
        } else if xref_broken || !root_valid || !encrypt_valid {
            scan_indirect_objects_heuristic(pdf, &mut xref, &mut trailer, true)?;
            xref_repaired = true;
        }

        let mut reader = Self {
            header_offset: header_pos,
            uses_xref_stream,
            xref: RwLock::new(xref),
            xref_repaired: AtomicBool::new(xref_repaired),
            trailer,
            page_tree: PageTreeState::Eager(Vec::new()),
            pages_node_cache: RwLock::new(HashMap::new()),
            struct_tree_meta: OnceLock::new(),
            page_struct_maps: Vec::new(),
            struct_tree_index: OnceLock::new(),
            obj_stm_cache: RwLock::new(ObjStmCache::new()),
            decryptor: None,
            stream_owners: RwLock::new(HashMap::new()),
            #[cfg(test)]
            struct_tree_walk_count: AtomicUsize::new(0),
            #[cfg(test)]
            full_struct_tree_walk_count: AtomicUsize::new(0),
            #[cfg(test)]
            parent_tree_resolve_count: AtomicUsize::new(0),
            #[cfg(test)]
            parent_tree_node_reads: AtomicUsize::new(0),
            #[cfg(test)]
            parent_tree_k_index_count: AtomicUsize::new(0),
            #[cfg(test)]
            obj_stm_decode_count: AtomicUsize::new(0),
            #[cfg(test)]
            xref_header_check_count: bootstrap_header_checks,
            #[cfg(test)]
            page_resolve_count: AtomicUsize::new(0),
            #[cfg(test)]
            select_kid_resolve_count: AtomicUsize::new(0),
            #[cfg(test)]
            lazy_xref_repair_count: AtomicUsize::new(0),
        };
        if let Some(encrypt_val) = reader.trailer.get("Encrypt").cloned()
            && !matches!(encrypt_val, CosValue::Null)
        {
            let enc_obj_num = encrypt_val.as_ref().map(|(n, _)| n);
            let encrypt_dict = reader
                .resolve(pdf, &encrypt_val)
                .and_then(|v| v.into_dict());
            let file_id = reader
                .trailer
                .get("ID")
                .cloned()
                .and_then(|id_val| reader.resolve(pdf, &id_val))
                .and_then(|v| v.into_array().and_then(|mut arr| arr.drain(..).next()))
                .and_then(|first| first.as_bytes().map(|b| b.to_vec()));
            let decryptor = encrypt_dict
                .as_ref()
                .map(|dict| {
                    super::decrypt::PdfDecryptor::try_empty_password(
                        dict,
                        file_id.as_deref(),
                        enc_obj_num,
                    )
                })
                .transpose()?
                .flatten();
            if let Some(dec) = decryptor {
                reader.decryptor = Some(dec);
            } else {
                return Err(PdfError::Unsupported(
                    "Encrypted PDFs are read-only in the editor".into(),
                ));
            }
        }
        reader.page_tree = reader.init_page_tree(pdf)?;
        // Validate page 0 lazily at open time (O(1) for flat trees, O(log N) for balanced trees)
        // so malformed depth limits, unreadable page 0 /ObjStm streams, or empty trees fail fast
        // without touching pages 1..N-1.
        if reader.page_count() == 0 || reader.page(pdf, 0).is_err() {
            let _ = reader.page(pdf, 0)?;
            return Err(PdfError::InvalidPdf(
                "Document contains zero pages".to_string(),
            ));
        }
        reader.page_struct_maps = (0..reader.page_count()).map(|_| OnceLock::new()).collect();
        Ok(reader)
    }

    pub fn header_offset(&self) -> usize {
        self.header_offset
    }

    pub fn is_encrypted(&self) -> bool {
        self.decryptor.is_some()
    }

    pub fn pdf_slice<'a>(&self, bytes: &'a [u8]) -> &'a [u8] {
        if self.header_offset < bytes.len() {
            &bytes[self.header_offset..]
        } else {
            bytes
        }
    }

    pub fn uses_xref_stream(&self) -> bool {
        self.uses_xref_stream
    }

    pub fn page_count(&self) -> usize {
        match &self.page_tree {
            PageTreeState::Lazy {
                declared_count,
                fallback_pages,
                ..
            } => fallback_pages
                .get()
                .map_or(*declared_count, std::vec::Vec::len),
            PageTreeState::Eager(pages) => pages.len(),
        }
    }

    pub fn page(&self, pdf: &[u8], page_index: usize) -> PdfResult<&ResolvedPage> {
        match &self.page_tree {
            PageTreeState::Eager(pages) => pages
                .get(page_index)
                .ok_or(PdfError::PageOutOfBounds(page_index)),
            PageTreeState::Lazy {
                root_ref,
                declared_count,
                slots,
                fallback_pages,
            } => {
                if let Some(fallback) = fallback_pages.get() {
                    return fallback
                        .get(page_index)
                        .ok_or(PdfError::PageOutOfBounds(page_index));
                }
                if page_index >= *declared_count {
                    return Err(PdfError::PageOutOfBounds(page_index));
                }
                if let Some(cached) = slots[page_index].get() {
                    return Ok(cached);
                }
                if let Some(resolved) = self.resolve_page_lazy(pdf, root_ref, page_index) {
                    return Ok(slots[page_index].get_or_init(|| resolved));
                }
                // `/Count` was inaccurate or a cycle/malformed subtree was encountered:
                // fall back once to the bounded, cycle-safe full walk.
                let all_pages = self.resolve_page_tree(pdf)?;
                fallback_pages
                    .get_or_init(|| all_pages)
                    .get(page_index)
                    .ok_or(PdfError::PageOutOfBounds(page_index))
            }
        }
    }

    pub fn trailer(&self) -> &BTreeMap<String, CosValue> {
        &self.trailer
    }

    pub(crate) fn max_xref_obj_num(&self) -> Option<u32> {
        self.xref
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .keys()
            .copied()
            .max()
    }

    fn try_lazy_xref_repair(&self, pdf: &[u8]) {
        if self.xref_repaired.swap(true, Ordering::AcqRel) {
            return;
        }
        #[cfg(test)]
        self.lazy_xref_repair_count.fetch_add(1, Ordering::Relaxed);
        let mut xref_guard = self.xref.write().unwrap_or_else(|e| e.into_inner());
        let mut dummy_trailer = BTreeMap::new();
        if let Err(_err) =
            scan_indirect_objects_heuristic(pdf, &mut xref_guard, &mut dummy_trailer, true)
        {
            // Heuristic repair is best-effort for malformed PDFs; keep any entries already present.
        }
    }

    /// Resolves an indirect reference (`N G R`) or returns a direct `CosValue` clone.
    pub fn resolve(&self, pdf: &[u8], val: &CosValue) -> Option<CosValue> {
        match val {
            CosValue::Ref(obj_num, _) => self.read_object(pdf, *obj_num),
            other => Some(other.clone()),
        }
    }

    /// Resolves an indirect reference (`N G R`) into an owned `CosValue` or borrows a direct `CosValue`.
    pub fn resolve_cow<'a>(&self, pdf: &[u8], val: &'a CosValue) -> Option<Cow<'a, CosValue>> {
        match val {
            CosValue::Ref(obj_num, _) => self.read_object(pdf, *obj_num).map(Cow::Owned),
            other => Some(Cow::Borrowed(other)),
        }
    }

    /// Reads and parses indirect object `obj_num` from the PDF byte slice into an owned `CosValue`.
    pub fn read_object(&self, pdf: &[u8], obj_num: u32) -> Option<CosValue> {
        let mut entry = self
            .xref
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .get(&obj_num)
            .copied();

        // Explicit Free tombstones must never be resurrected by heuristic repair.
        if matches!(entry, Some(XRefEntry::Free)) {
            return None;
        }

        let needs_repair = match entry {
            Some(XRefEntry::InUse { offset, generation }) => {
                #[cfg(test)]
                self.xref_header_check_count.fetch_add(1, Ordering::Relaxed);
                !xref_inuse_points_to_obj(pdf, obj_num, offset, generation)
            }
            None => true,
            Some(XRefEntry::Compressed { .. } | XRefEntry::Free) => false,
        };

        if needs_repair && !self.xref_repaired.load(Ordering::Acquire) {
            self.try_lazy_xref_repair(pdf);
            entry = self
                .xref
                .read()
                .unwrap_or_else(|e| e.into_inner())
                .get(&obj_num)
                .copied();
        }

        match entry? {
            XRefEntry::InUse { offset, generation } => {
                if offset >= pdf.len() {
                    return None;
                }
                let mut val = {
                    let xref_guard = self.xref.read().unwrap_or_else(|e| e.into_inner());
                    let mut cursor = Lexer::with_xref(pdf, offset, &xref_guard);
                    let num = cursor.read_object()?.as_int()?;
                    let gen_num = cursor.read_object()?.as_int()?;
                    if num != i64::from(obj_num) || gen_num != i64::from(generation) {
                        return None;
                    }
                    if cursor.read_keyword_bytes() != Some(b"obj") {
                        return None;
                    }
                    cursor.read_object()?
                };
                if let Some(ref dec) = self.decryptor
                    && Some(obj_num) != dec.encrypt_obj_num()
                {
                    let is_xref_stream = val
                        .as_dict()
                        .and_then(|d| d.get("Type"))
                        .and_then(|v| v.as_name())
                        == Some("XRef");
                    if !is_xref_stream {
                        match &mut val {
                            CosValue::Str(bytes) => {
                                dec.decrypt_string_in_place(bytes, obj_num, generation);
                            }
                            CosValue::Array(_) | CosValue::Dict(_) | CosValue::Stream { .. } => {
                                let mut stack: Vec<&mut CosValue> = vec![&mut val];
                                while let Some(cur) = stack.pop() {
                                    match cur {
                                        CosValue::Str(bytes) => {
                                            dec.decrypt_string_in_place(bytes, obj_num, generation);
                                        }
                                        CosValue::Array(items) => {
                                            stack.extend(items.iter_mut());
                                        }
                                        CosValue::Dict(dict) => {
                                            stack.extend(dict.values_mut());
                                        }
                                        CosValue::Stream { dict, data_range } => {
                                            let already_recorded = self
                                                .stream_owners
                                                .read()
                                                .unwrap_or_else(|e| e.into_inner())
                                                .get(data_range)
                                                .copied()
                                                == Some((obj_num, generation));
                                            if !already_recorded {
                                                self.stream_owners
                                                    .write()
                                                    .unwrap_or_else(|e| e.into_inner())
                                                    .insert(*data_range, (obj_num, generation));
                                            }
                                            stack.extend(dict.values_mut());
                                        }
                                        _ => {}
                                    }
                                }
                            }
                            _ => {}
                        }
                    }
                }
                Some(val)
            }
            XRefEntry::Compressed {
                stream_obj_num,
                index_in_stream,
            } => self.read_compressed_object(pdf, stream_obj_num, index_in_stream),
            XRefEntry::Free => None,
        }
    }

    fn read_compressed_object(
        &self,
        pdf: &[u8],
        stream_obj_num: u32,
        target_index: usize,
    ) -> Option<CosValue> {
        let entry = {
            let cache = self.obj_stm_cache.read().unwrap_or_else(|e| e.into_inner());
            cache.get(stream_obj_num)
        };

        let entry = match entry {
            Some(cached) => cached,
            None => {
                // Reject compressed /ObjStm containers to prevent recursion deadlocks
                // on malformed PDFs. Release read lock before calling `read_object`.
                let is_inuse = matches!(
                    self.xref
                        .read()
                        .unwrap_or_else(|e| e.into_inner())
                        .get(&stream_obj_num),
                    Some(XRefEntry::InUse { .. })
                );
                if !is_inuse {
                    return None;
                }
                let obj_stm = self.read_object(pdf, stream_obj_num)?;
                let dict = obj_stm.as_dict()?;
                let n = usize::try_from(dict.get("N")?.as_int()?).ok()?;
                let first = usize::try_from(dict.get("First")?.as_int()?).ok()?;
                #[cfg(test)]
                self.obj_stm_decode_count.fetch_add(1, Ordering::Relaxed);
                let mut decoded = self
                    .decode_stream_with_budget(pdf, &obj_stm, MAX_OBJ_STM_DECODED_BYTES)
                    .ok()?;

                let max_entries = n.min(MAX_OBJ_STM_ENTRIES);
                let initial_cap = max_entries
                    .min(decoded.len() / 4)
                    .min(MAX_OBJ_STM_INITIAL_OFFSETS_CAP);
                let mut offsets = Vec::with_capacity(initial_cap);
                let mut header_lex = Lexer::new(&decoded, 0);
                for _ in 0..max_entries {
                    let Some(_obj_id) = header_lex.read_object().and_then(|v| v.as_int()) else {
                        break;
                    };
                    let Some(rel_off) = header_lex
                        .read_object()
                        .and_then(|v| v.as_int())
                        .and_then(|v| usize::try_from(v).ok())
                    else {
                        break;
                    };
                    let Some(abs_off) = first.checked_add(rel_off) else {
                        break;
                    };
                    offsets.push(abs_off);
                }
                decoded.shrink_to_fit();
                offsets.shrink_to_fit();

                let decoded_stm = Arc::new(DecodedObjStm {
                    data: decoded,
                    offsets,
                });
                let mut cache = self
                    .obj_stm_cache
                    .write()
                    .unwrap_or_else(|e| e.into_inner());
                cache.insert(stream_obj_num, decoded_stm)
            }
        };

        let &abs_off = entry.offsets.get(target_index)?;
        if abs_off >= entry.data.len() {
            return None;
        }
        Lexer::new(&entry.data, abs_off).read_object()
    }

    /// Decodes a `CosValue::Stream` applying its `/Filter` pipeline (FlateDecode, ASCII85Decode, ASCIIHexDecode).
    pub fn decode_stream(&self, pdf: &[u8], val: &CosValue) -> PdfResult<Vec<u8>> {
        self.decode_stream_impl(pdf, val, false, MAX_FLATE_OUTPUT_BYTES)
    }

    /// Decodes a `CosValue::Stream` applying its `/Filter` pipeline with an explicit output byte budget.
    pub(crate) fn decode_stream_with_budget(
        &self,
        pdf: &[u8],
        val: &CosValue,
        max_output_bytes: usize,
    ) -> PdfResult<Vec<u8>> {
        self.decode_stream_impl(pdf, val, false, max_output_bytes)
    }

    pub(crate) fn decode_content_stream(&self, pdf: &[u8], val: &CosValue) -> PdfResult<Vec<u8>> {
        self.decode_stream_impl(pdf, val, true, MAX_PAGE_CONTENT_BYTES)
    }

    fn decode_content_stream_with_budget(
        &self,
        pdf: &[u8],
        val: &CosValue,
        max_output_bytes: usize,
    ) -> PdfResult<Vec<u8>> {
        self.decode_stream_impl(pdf, val, true, max_output_bytes)
    }

    fn decode_stream_impl(
        &self,
        pdf: &[u8],
        val: &CosValue,
        require_decoded: bool,
        max_output_bytes: usize,
    ) -> PdfResult<Vec<u8>> {
        decode_stream_with_reader(Some(self), pdf, val, require_decoded, max_output_bytes)
    }

    /// Concatenates all decoded `/Contents` stream bytes for a resolved page.
    pub fn read_page_content_bytes(&self, pdf: &[u8], page: &ResolvedPage) -> PdfResult<Vec<u8>> {
        self.read_page_content_bytes_with_budget(pdf, page, MAX_PAGE_CONTENT_BYTES)
    }

    /// Concatenates all decoded `/Contents` stream bytes for a resolved page, enforcing
    /// a cumulative decoded output byte budget of `max_bytes`.
    pub fn read_page_content_bytes_with_budget(
        &self,
        pdf: &[u8],
        page: &ResolvedPage,
        max_bytes: usize,
    ) -> PdfResult<Vec<u8>> {
        if page.content_streams.len() > MAX_PAGE_CONTENT_STREAMS {
            return Err(PdfError::InvalidPdf(format!(
                "Page content stream count {} exceeds limit {}",
                page.content_streams.len(),
                MAX_PAGE_CONTENT_STREAMS
            )));
        }
        let mut combined = Vec::new();
        let mut stream_count: usize = 0;
        let mut queue: VecDeque<CosValue> = page.content_streams.iter().cloned().collect();
        let mut expanded_indirect_array = false;

        while let Some(stream_ref) = queue.pop_front() {
            let resolved = self
                .resolve(pdf, &stream_ref)
                .ok_or_else(|| PdfError::InvalidPdf("Unresolvable page content stream".into()))?;
            match resolved {
                CosValue::Null => continue,
                CosValue::Array(arr) if !expanded_indirect_array => {
                    expanded_indirect_array = true;
                    if arr.len().saturating_add(queue.len()) > MAX_PAGE_CONTENT_STREAMS {
                        return Err(PdfError::InvalidPdf(format!(
                            "Page content stream count {} exceeds limit {}",
                            arr.len().saturating_add(queue.len()),
                            MAX_PAGE_CONTENT_STREAMS
                        )));
                    }
                    for item in arr.into_iter().rev() {
                        queue.push_front(item);
                    }
                    continue;
                }
                other => {
                    stream_count += 1;
                    if stream_count > MAX_PAGE_CONTENT_STREAMS {
                        return Err(PdfError::InvalidPdf(format!(
                            "Page content stream count {stream_count} exceeds limit {MAX_PAGE_CONTENT_STREAMS}"
                        )));
                    }
                    let sep_len = usize::from(!combined.is_empty());
                    let Some(remaining) = combined
                        .len()
                        .checked_add(sep_len)
                        .and_then(|used| max_bytes.checked_sub(used))
                    else {
                        return Err(PdfError::InvalidPdf(format!(
                            "Page content stream exceeds {max_bytes} byte limit"
                        )));
                    };
                    let chunk = self.decode_content_stream_with_budget(pdf, &other, remaining)?;
                    if chunk.len() > remaining {
                        return Err(PdfError::InvalidPdf(format!(
                            "Page content stream exceeds {max_bytes} byte limit"
                        )));
                    }
                    if !combined.is_empty() {
                        combined.push(b'\n');
                    }
                    combined.extend_from_slice(&chunk);
                }
            }
        }
        Ok(combined)
    }

    fn init_page_tree(&self, pdf: &[u8]) -> PdfResult<PageTreeState> {
        let root_ref = self
            .trailer
            .get("Root")
            .ok_or_else(|| PdfError::InvalidPdf("Trailer missing /Root catalog".to_string()))?;
        let catalog = self
            .resolve(pdf, root_ref)
            .ok_or_else(|| PdfError::InvalidPdf("Cannot resolve /Root catalog".to_string()))?;
        let pages_ref = catalog
            .as_dict()
            .and_then(|d| d.get("Pages"))
            .ok_or_else(|| PdfError::InvalidPdf("Catalog missing /Pages".to_string()))?;

        // Attempt O(1) lazy page-tree initialization from root `/Pages` `/Count` metadata.
        if let Some(root_dict) = self.resolve(pdf, pages_ref).and_then(|v| v.into_dict()) {
            let node_type = root_dict
                .get("Type")
                .and_then(|v| v.as_name())
                .unwrap_or("");
            if node_type == "Pages" || root_dict.contains_key("Kids") {
                let declared_count = root_dict
                    .get("Count")
                    .and_then(|v| self.resolve(pdf, v))
                    .and_then(|v| v.as_int())
                    .and_then(|c| usize::try_from(c).ok());
                let kids = root_dict
                    .get("Kids")
                    .and_then(|v| self.resolve(pdf, v))
                    .and_then(|v| v.into_array());
                if let (Some(count), Some(kids_arr)) = (declared_count, kids) {
                    if 1usize.saturating_add(kids_arr.len()) > MAX_PAGE_TREE_NODES {
                        return Err(PdfError::InvalidPdf(format!(
                            "Page tree exceeds maximum node limit of {MAX_PAGE_TREE_NODES}"
                        )));
                    }
                    if count > 0 && count <= MAX_PAGE_TREE_NODES && !kids_arr.is_empty() {
                        let default_box = [0.0, 0.0, 612.0, 792.0];
                        let media_box = root_dict
                            .get("MediaBox")
                            .and_then(|v| self.resolve_box(pdf, v))
                            .unwrap_or(default_box);
                        let crop_box = root_dict
                            .get("CropBox")
                            .and_then(|v| self.resolve_box(pdf, v));
                        let rotate = root_dict
                            .get("Rotate")
                            .and_then(|v| self.resolve(pdf, v))
                            .and_then(|v| v.as_int())
                            .map(|r| r.rem_euclid(360) as i32)
                            .unwrap_or(0);
                        let empty_res = Arc::new(BTreeMap::new());
                        let root_resources = self
                            .merge_inherited_resources(pdf, &root_dict, &empty_res)
                            .map(Arc::new)
                            .unwrap_or(empty_res);
                        if let Some((root_obj_num, _)) = pages_ref.as_ref()
                            && root_obj_num != 0
                        {
                            self.pages_node_cache
                                .write()
                                .unwrap_or_else(|e| e.into_inner())
                                .insert(
                                    root_obj_num,
                                    Arc::new(CachedPagesNode {
                                        media_box,
                                        crop_box,
                                        rotate,
                                        resources: root_resources,
                                        kids: kids_arr,
                                        count: Some(count),
                                        kid_prefix_sums: RwLock::new(Vec::new()),
                                    }),
                                );
                        }
                        let slots = (0..count).map(|_| OnceLock::new()).collect();
                        return Ok(PageTreeState::Lazy {
                            root_ref: pages_ref.clone(),
                            declared_count: count,
                            slots,
                            fallback_pages: OnceLock::new(),
                        });
                    }
                }
            }
        }

        // Fall back to bounded eager walk when root `/Pages` lacks valid `/Count` or `/Kids`.
        let mut out = Vec::new();
        self.walk_page_node(pdf, pages_ref, &mut out)?;
        Ok(PageTreeState::Eager(out))
    }

    fn merge_inherited_resources(
        &self,
        pdf: &[u8],
        dict: &BTreeMap<String, CosValue>,
        inherited_resources: &Arc<BTreeMap<String, CosValue>>,
    ) -> Option<BTreeMap<String, CosValue>> {
        dict.get("Resources")
            .and_then(|v| self.resolve(pdf, v))
            .and_then(|res_val| res_val.into_dict())
            .map(|res_dict| {
                let mut resources = (**inherited_resources).clone();
                for (k, v) in &res_dict {
                    // Deep-merge resource sub-dictionaries (/Font, /XObject, /ExtGState, /ColorSpace,
                    // /Pattern, /Shading, /Properties) so inherited parent resources survive child overrides.
                    let merged = if let Some(parent_val) = resources.get(k) {
                        let parent_resolved = self.resolve(pdf, parent_val);
                        let child_resolved = self.resolve(pdf, v);
                        match (
                            parent_resolved.as_ref().and_then(|p| p.as_dict()),
                            child_resolved.as_ref().and_then(|c| c.as_dict()),
                        ) {
                            (Some(p_dict), Some(c_dict)) => {
                                let mut combined = p_dict.clone();
                                for (ck, cv) in c_dict {
                                    combined.insert(ck.clone(), cv.clone());
                                }
                                Some(CosValue::Dict(combined))
                            }
                            _ => None,
                        }
                    } else {
                        None
                    };
                    resources.insert(k.clone(), merged.unwrap_or_else(|| v.clone()));
                }
                resources
            })
    }

    fn select_kid_for_index(
        &self,
        pdf: &[u8],
        kids: &[CosValue],
        kid_prefix_sums: Option<&RwLock<Vec<usize>>>,
        rem: usize,
        visited: &HashSet<u32>,
    ) -> Option<(CosValue, usize, usize, Option<CosValue>)> {
        let (probed_len, mut running_total) = if let Some(sums_lock) = kid_prefix_sums {
            let (fast_hit, len, total) = {
                let sums = sums_lock.read().unwrap_or_else(|e| e.into_inner());
                if let Some(&last_sum) = sums.last()
                    && rem < last_sum
                {
                    let kid_idx = sums.partition_point(|&sum| sum <= rem);
                    let prev_sum = if kid_idx == 0 { 0 } else { sums[kid_idx - 1] };
                    (Some((kid_idx, rem - prev_sum)), sums.len(), last_sum)
                } else {
                    (None, sums.len(), sums.last().copied().unwrap_or(0))
                }
            };
            if let Some((kid_idx, local_rem)) = fast_hit {
                let kid = kids.get(kid_idx)?;
                let kid_obj = kid.as_ref().map(|(n, _)| n).unwrap_or(0);
                if kid_obj != 0 && visited.contains(&kid_obj) {
                    return None; // Cycle -> trigger safe full-walk fallback
                }
                return Some((kid.clone(), kid_idx, local_rem, None));
            }
            (len, total)
        } else {
            (0, 0)
        };

        if probed_len >= kids.len() {
            return None;
        }

        let mut newly_probed: Vec<usize> = Vec::new();
        for (offset, kid) in kids[probed_len..].iter().enumerate() {
            let kid_idx = probed_len + offset;
            let kid_obj = kid.as_ref().map(|(n, _)| n).unwrap_or(0);
            if kid_obj != 0 && visited.contains(&kid_obj) {
                return None; // Cycle -> trigger safe full-walk fallback
            }

            let (kid_count, resolved_node) = if kid_obj != 0
                && let Some(cached) = self
                    .pages_node_cache
                    .read()
                    .unwrap_or_else(|e| e.into_inner())
                    .get(&kid_obj)
                    .cloned()
            {
                (cached.count?, None)
            } else {
                #[cfg(test)]
                self.select_kid_resolve_count
                    .fetch_add(1, Ordering::Relaxed);
                let node = self.resolve(pdf, kid)?;
                let dict = node.as_dict()?;
                let node_type = dict.get("Type").and_then(|v| v.as_name()).unwrap_or("");
                let count = if node_type == "Pages" || dict.contains_key("Kids") {
                    dict.get("Count")
                        .and_then(|v| self.resolve(pdf, v))
                        .and_then(|v| v.as_int())
                        .and_then(|c| usize::try_from(c).ok())?
                } else {
                    1
                };
                (count, Some(node))
            };

            let prev_total = running_total;
            let new_total = running_total.checked_add(kid_count)?;
            newly_probed.push(new_total);
            running_total = new_total;

            if rem < new_total {
                if let Some(sums_lock) = kid_prefix_sums
                    && !newly_probed.is_empty()
                {
                    let mut sums = sums_lock.write().unwrap_or_else(|e| e.into_inner());
                    let skip = sums.len().saturating_sub(probed_len);
                    if skip < newly_probed.len() {
                        sums.extend_from_slice(&newly_probed[skip..]);
                    }
                }
                return Some((kid.clone(), kid_idx, rem - prev_total, resolved_node));
            }
        }
        None
    }

    fn resolve_page_lazy(
        &self,
        pdf: &[u8],
        root_ref: &CosValue,
        target_index: usize,
    ) -> Option<ResolvedPage> {
        let default_box = [0.0, 0.0, 612.0, 792.0];
        let mut cur_ref = root_ref.clone();
        let mut pre_resolved_node: Option<CosValue> = None;
        let mut parent_obj_num: u32 = 0;
        let mut inline_kid_index: Option<usize> = None;
        let mut inherited_media = default_box;
        let mut inherited_crop: Option<[f32; 4]> = None;
        let mut inherited_rotate: i32 = 0;
        let mut inherited_resources = Arc::new(BTreeMap::new());
        let mut rem = target_index;
        let mut visited: HashSet<u32> = HashSet::new();
        let mut depth: usize = 0;

        loop {
            if depth > MAX_PAGE_TREE_DEPTH {
                return None;
            }
            let obj_num = cur_ref.as_ref().map(|(n, _)| n).unwrap_or(0);
            if obj_num != 0 && !visited.insert(obj_num) {
                return None; // Cycle -> trigger safe full-walk fallback
            }

            if obj_num != 0
                && let Some(cached_node) = self
                    .pages_node_cache
                    .read()
                    .unwrap_or_else(|e| e.into_inner())
                    .get(&obj_num)
                    .cloned()
            {
                let (next_ref, next_kid_idx, next_rem, next_resolved) = self.select_kid_for_index(
                    pdf,
                    &cached_node.kids,
                    Some(&cached_node.kid_prefix_sums),
                    rem,
                    &visited,
                )?;
                cur_ref = next_ref;
                pre_resolved_node = next_resolved;
                parent_obj_num = obj_num;
                inline_kid_index = Some(next_kid_idx);
                inherited_media = cached_node.media_box;
                inherited_crop = cached_node.crop_box;
                inherited_rotate = cached_node.rotate;
                inherited_resources = Arc::clone(&cached_node.resources);
                rem = next_rem;
                depth += 1;
                continue;
            }

            let node = match pre_resolved_node.take() {
                Some(resolved) => resolved,
                None => self.resolve(pdf, &cur_ref)?,
            };
            let dict = node.as_dict()?;

            let media_box = dict
                .get("MediaBox")
                .and_then(|v| self.resolve_box(pdf, v))
                .unwrap_or(inherited_media);
            let crop_box = dict
                .get("CropBox")
                .and_then(|v| self.resolve_box(pdf, v))
                .or(inherited_crop);
            let rotate = dict
                .get("Rotate")
                .and_then(|v| self.resolve(pdf, v))
                .and_then(|v| v.as_int())
                .map(|r| r.rem_euclid(360) as i32)
                .unwrap_or(inherited_rotate);
            let merged_resources = self.merge_inherited_resources(pdf, dict, &inherited_resources);

            let node_type = dict.get("Type").and_then(|v| v.as_name()).unwrap_or("");
            if node_type == "Pages" || dict.contains_key("Kids") {
                let kids = match dict.get("Kids").and_then(|v| self.resolve(pdf, v)) {
                    Some(CosValue::Array(arr)) => arr,
                    _ => return None,
                };
                let child_resources = match merged_resources {
                    Some(res) => Arc::new(res),
                    None => Arc::clone(&inherited_resources),
                };
                let count = dict
                    .get("Count")
                    .and_then(|v| self.resolve(pdf, v))
                    .and_then(|v| v.as_int())
                    .and_then(|c| usize::try_from(c).ok());
                let (next_ref, next_kid_idx, next_rem, next_resolved) = if obj_num != 0 {
                    let cached = Arc::new(CachedPagesNode {
                        media_box,
                        crop_box,
                        rotate,
                        resources: Arc::clone(&child_resources),
                        kids: kids.clone(),
                        count,
                        kid_prefix_sums: RwLock::new(Vec::new()),
                    });
                    self.pages_node_cache
                        .write()
                        .unwrap_or_else(|e| e.into_inner())
                        .insert(obj_num, Arc::clone(&cached));
                    self.select_kid_for_index(
                        pdf,
                        &cached.kids,
                        Some(&cached.kid_prefix_sums),
                        rem,
                        &visited,
                    )?
                } else {
                    self.select_kid_for_index(pdf, &kids, None, rem, &visited)?
                };
                cur_ref = next_ref;
                pre_resolved_node = next_resolved;
                parent_obj_num = obj_num;
                inline_kid_index = Some(next_kid_idx);
                inherited_media = media_box;
                inherited_crop = crop_box;
                inherited_rotate = rotate;
                inherited_resources = child_resources;
                rem = next_rem;
                depth += 1;
            } else {
                if rem != 0 {
                    return None;
                }
                #[cfg(test)]
                self.page_resolve_count.fetch_add(1, Ordering::Relaxed);
                let resources = merged_resources.unwrap_or_else(|| (*inherited_resources).clone());
                let content_streams = extract_raw_content_streams(dict);
                let struct_parents = dict
                    .get("StructParents")
                    .and_then(|v| self.resolve(pdf, v))
                    .and_then(|v| v.as_int());
                return Some(ResolvedPage {
                    page_index: target_index,
                    obj_num,
                    parent_obj_num,
                    inline_kid_index: if obj_num == 0 { inline_kid_index } else { None },
                    media_box,
                    crop_box: crop_box.unwrap_or(media_box),
                    rotate_deg: rotate,
                    resources,
                    content_streams,
                    struct_parents,
                });
            }
        }
    }

    fn resolve_page_tree(&self, pdf: &[u8]) -> PdfResult<Vec<ResolvedPage>> {
        let root_ref = self
            .trailer
            .get("Root")
            .ok_or_else(|| PdfError::InvalidPdf("Trailer missing /Root catalog".to_string()))?;
        let catalog = self
            .resolve(pdf, root_ref)
            .ok_or_else(|| PdfError::InvalidPdf("Cannot resolve /Root catalog".to_string()))?;
        let pages_ref = catalog
            .as_dict()
            .and_then(|d| d.get("Pages"))
            .ok_or_else(|| PdfError::InvalidPdf("Catalog missing /Pages".to_string()))?;

        let mut out = Vec::new();
        self.walk_page_node(pdf, pages_ref, &mut out)?;
        Ok(out)
    }

    pub fn read_page_dict(
        &self,
        pdf: &[u8],
        page: &ResolvedPage,
    ) -> Option<BTreeMap<String, CosValue>> {
        if page.obj_num > 0 {
            return self
                .read_object(pdf, page.obj_num)
                .and_then(|v| v.into_dict());
        }
        let kid_index = page.inline_kid_index?;
        let parent_dict = self
            .read_object(pdf, page.parent_obj_num)
            .and_then(|v| v.into_dict())?;
        let kids = parent_dict
            .get("Kids")
            .and_then(|v| self.resolve(pdf, v))
            .and_then(|v| v.into_array())?;
        let kid = kids.get(kid_index)?;
        self.resolve(pdf, kid).and_then(|v| v.into_dict())
    }

    fn walk_page_node(
        &self,
        pdf: &[u8],
        root_ref: &CosValue,
        out: &mut Vec<ResolvedPage>,
    ) -> PdfResult<()> {
        struct PageTreeFrame {
            node_ref: CosValue,
            parent_obj_num: u32,
            inline_kid_index: Option<usize>,
            inherited_media: [f32; 4],
            inherited_crop: Option<[f32; 4]>,
            inherited_rotate: i32,
            inherited_resources: Arc<BTreeMap<String, CosValue>>,
            depth: usize,
        }

        let default_box = [0.0, 0.0, 612.0, 792.0];
        let mut visited: HashSet<u32> = HashSet::new();
        let mut visited_nodes: usize = 0;
        let mut stack = vec![PageTreeFrame {
            node_ref: root_ref.clone(),
            parent_obj_num: 0,
            inline_kid_index: None,
            inherited_media: default_box,
            inherited_crop: None,
            inherited_rotate: 0,
            inherited_resources: Arc::new(BTreeMap::new()),
            depth: 0,
        }];

        while let Some(frame) = stack.pop() {
            visited_nodes += 1;
            if visited_nodes > MAX_PAGE_TREE_NODES {
                return Err(PdfError::InvalidPdf(format!(
                    "Page tree exceeds maximum node limit of {MAX_PAGE_TREE_NODES}"
                )));
            }
            if frame.depth > MAX_PAGE_TREE_DEPTH {
                return Err(PdfError::InvalidPdf(format!(
                    "Page tree exceeds maximum nesting depth of {MAX_PAGE_TREE_DEPTH}"
                )));
            }

            let obj_num = frame.node_ref.as_ref().map(|(n, _)| n).unwrap_or(0);
            if obj_num != 0 && !visited.insert(obj_num) {
                continue; // Guard against cyclic page trees
            }
            let Some(node) = self.resolve(pdf, &frame.node_ref) else {
                continue;
            };
            let Some(dict) = node.as_dict() else {
                continue;
            };

            let media_box = dict
                .get("MediaBox")
                .and_then(|v| self.resolve_box(pdf, v))
                .unwrap_or(frame.inherited_media);
            let crop_box = dict
                .get("CropBox")
                .and_then(|v| self.resolve_box(pdf, v))
                .or(frame.inherited_crop);
            let rotate = dict
                .get("Rotate")
                .and_then(|v| self.resolve(pdf, v))
                .and_then(|v| v.as_int())
                .map(|r| r.rem_euclid(360) as i32)
                .unwrap_or(frame.inherited_rotate);

            let merged_resources =
                self.merge_inherited_resources(pdf, dict, &frame.inherited_resources);

            let node_type = dict.get("Type").and_then(|v| v.as_name()).unwrap_or("");
            if node_type == "Pages" || dict.contains_key("Kids") {
                if let Some(CosValue::Array(kids)) =
                    dict.get("Kids").and_then(|v| self.resolve(pdf, v))
                {
                    if visited_nodes
                        .saturating_add(stack.len())
                        .saturating_add(kids.len())
                        > MAX_PAGE_TREE_NODES
                    {
                        return Err(PdfError::InvalidPdf(format!(
                            "Page tree exceeds maximum node limit of {MAX_PAGE_TREE_NODES}"
                        )));
                    }
                    let child_resources = match merged_resources {
                        Some(res) => Arc::new(res),
                        None => Arc::clone(&frame.inherited_resources),
                    };
                    let child_depth = frame.depth + 1;
                    // Push children in reverse order to preserve left-to-right pre-order traversal.
                    for (kid_idx, kid) in kids.into_iter().enumerate().rev() {
                        stack.push(PageTreeFrame {
                            node_ref: kid,
                            parent_obj_num: obj_num,
                            inline_kid_index: Some(kid_idx),
                            inherited_media: media_box,
                            inherited_crop: crop_box,
                            inherited_rotate: rotate,
                            inherited_resources: Arc::clone(&child_resources),
                            depth: child_depth,
                        });
                    }
                }
            } else {
                let resources =
                    merged_resources.unwrap_or_else(|| (*frame.inherited_resources).clone());
                let content_streams = extract_raw_content_streams(dict);
                let struct_parents = dict
                    .get("StructParents")
                    .and_then(|v| self.resolve(pdf, v))
                    .and_then(|v| v.as_int());
                let idx = out.len();
                out.push(ResolvedPage {
                    page_index: idx,
                    obj_num,
                    parent_obj_num: frame.parent_obj_num,
                    inline_kid_index: if obj_num == 0 {
                        frame.inline_kid_index
                    } else {
                        None
                    },
                    media_box,
                    crop_box: crop_box.unwrap_or(media_box),
                    rotate_deg: rotate,
                    resources,
                    content_streams,
                    struct_parents,
                });
            }
        }

        Ok(())
    }

    fn resolve_box(&self, pdf: &[u8], val: &CosValue) -> Option<[f32; 4]> {
        let arr = self.resolve(pdf, val)?;
        let items = arr.as_array()?;
        if items.len() < 4 {
            return None;
        }
        Some([
            items[0].as_f32()?,
            items[1].as_f32()?,
            items[2].as_f32()?,
            items[3].as_f32()?,
        ])
    }

    /// Borrowed lookup for cached Tagged PDF structure hints on `page_index`.
    /// Resolves only the requested page via `/StructParents` + `/ParentTree` when available,
    /// caching per-page results in `OnceLock` slots (blocking on first initialization) and falling back to the cached
    /// full `/StructTreeRoot /K` walk only when `/StructParents`, `/ParentTree`, or `/P` links
    /// are missing or malformed.
    pub fn page_mcid_structure_map_ref(
        &self,
        bytes: &[u8],
        page_index: usize,
    ) -> Option<&HashMap<i32, McidStructHint>> {
        let pdf = self.pdf_slice(bytes);
        let resolved_page = self.page(pdf, page_index).ok()?;
        let meta = self.get_or_init_struct_tree_meta(bytes)?;

        if let (Some(struct_parents_key), Some(_)) =
            (resolved_page.struct_parents, meta.parent_tree_ref.as_ref())
            && let Some(slot) = self.page_struct_maps.get(page_index)
        {
            let entry = slot.get_or_init(|| {
                let pdf = self.pdf_slice(bytes);
                match self.resolve_page_via_parent_tree(pdf, meta, struct_parents_key) {
                    Some(map) => {
                        if map.is_empty() {
                            PageStructMapSlot::Resolved(None)
                        } else {
                            PageStructMapSlot::Resolved(Some(map))
                        }
                    }
                    None => PageStructMapSlot::Fallback,
                }
            });
            match entry {
                PageStructMapSlot::Resolved(opt) => return opt.as_ref(),
                PageStructMapSlot::Fallback => {}
            }
        }

        let index = self
            .struct_tree_index
            .get_or_init(|| self.build_struct_tree_index(bytes));
        index.get(&resolved_page.obj_num)
    }

    fn extract_role_map(
        &self,
        pdf: &[u8],
        struct_dict: &BTreeMap<String, CosValue>,
    ) -> HashMap<String, String> {
        let mut role_map: HashMap<String, String> = HashMap::new();
        if let Some(rm_val) = struct_dict
            .get("RoleMap")
            .and_then(|v| self.resolve(pdf, v))
            && let Some(rm_dict) = rm_val.as_dict()
        {
            for (k, v) in rm_dict {
                if let Some(mapped) = v.as_name() {
                    role_map.insert(k.clone(), mapped.to_string());
                }
            }
        }
        role_map
    }

    fn get_or_init_struct_tree_meta(&self, bytes: &[u8]) -> Option<&StructTreeMeta> {
        self.struct_tree_meta
            .get_or_init(|| {
                let pdf = self.pdf_slice(bytes);
                let struct_root_val = self
                    .trailer
                    .get("Root")
                    .and_then(|r| self.resolve(pdf, r))
                    .and_then(|cat| cat.as_dict().and_then(|d| d.get("StructTreeRoot").cloned()));
                let Some(struct_root_val) = struct_root_val else {
                    #[cfg(test)]
                    self.struct_tree_walk_count.fetch_add(1, Ordering::Relaxed);
                    return None;
                };
                let struct_root_obj = struct_root_val.as_ref().map(|(n, _)| n);
                let Some(struct_root) = self.resolve(pdf, &struct_root_val) else {
                    #[cfg(test)]
                    self.struct_tree_walk_count.fetch_add(1, Ordering::Relaxed);
                    return None;
                };
                let Some(struct_dict) = struct_root.as_dict() else {
                    #[cfg(test)]
                    self.struct_tree_walk_count.fetch_add(1, Ordering::Relaxed);
                    return None;
                };

                let role_map = self.extract_role_map(pdf, struct_dict);

                let parent_tree_ref = struct_dict.get("ParentTree").cloned();
                let root_kids = struct_dict.get("K").cloned();
                Some(StructTreeMeta {
                    struct_root_obj,
                    role_map,
                    parent_tree_ref,
                    root_kids,
                    parent_tree_cache: RwLock::new(ParentTreeCache::default()),
                })
            })
            .as_ref()
    }

    fn is_struct_block_tag(tag: &str) -> bool {
        matches!(
            tag,
            "P" | "H"
                | "H1"
                | "H2"
                | "H3"
                | "H4"
                | "H5"
                | "H6"
                | "LI"
                | "Lbl"
                | "LBody"
                | "Caption"
                | "BlockQuote"
                | "TD"
                | "TH"
                | "Title"
        )
    }

    /// PDF Number Tree lookup (`ISO 32000-1 §7.9.7`) for `target_key` inside `/ParentTree`.
    /// Guarded by depth limit, cycle detection, and step budget.
    fn lookup_number_tree(&self, pdf: &[u8], root: &CosValue, target_key: i64) -> Option<CosValue> {
        const MAX_DEPTH: usize = 64;
        const MAX_STEPS: usize = 4_096;

        let mut visited: HashSet<u32> = HashSet::new();
        let mut stack: Vec<(CosValue, usize)> = vec![(root.clone(), 0)];
        let mut steps = 0usize;

        while let Some((node_val, depth)) = stack.pop() {
            if depth > MAX_DEPTH || steps >= MAX_STEPS {
                return None;
            }
            steps += 1;

            if let CosValue::Ref(obj_num, _) = &node_val
                && !visited.insert(*obj_num)
            {
                continue;
            }
            let resolved = self.resolve(pdf, &node_val)?;
            let dict = resolved.as_dict()?;

            if depth > 0
                && let Some(limits) = dict.get("Limits").and_then(|v| self.resolve(pdf, v))
                && let Some(limits) = limits.as_array()
                && limits.len() >= 2
            {
                let min_k = limits[0].as_int();
                let max_k = limits[1].as_int();
                if let (Some(lo), Some(hi)) = (min_k, max_k)
                    && (target_key < lo || target_key > hi)
                {
                    continue;
                }
            }

            if let Some(nums_val) = dict.get("Nums").and_then(|v| self.resolve(pdf, v))
                && let Some(nums) = nums_val.as_array()
            {
                let pair_count = nums.len() / 2;
                let (mut lo, mut hi) = (0usize, pair_count);
                let mut sorted = true;
                let mut prev_k: Option<i64> = None;
                for pair_idx in 0..pair_count {
                    if let Some(k) = nums[pair_idx * 2].as_int() {
                        if prev_k.is_some_and(|p| k < p) {
                            sorted = false;
                            break;
                        }
                        prev_k = Some(k);
                    } else {
                        sorted = false;
                        break;
                    }
                }
                if sorted {
                    while lo < hi {
                        let mid = lo + (hi - lo) / 2;
                        let k = nums[mid * 2].as_int().unwrap_or(i64::MIN);
                        match k.cmp(&target_key) {
                            std::cmp::Ordering::Less => lo = mid + 1,
                            std::cmp::Ordering::Greater => hi = mid,
                            std::cmp::Ordering::Equal => return Some(nums[mid * 2 + 1].clone()),
                        }
                    }
                } else {
                    let mut i = 0usize;
                    while i + 1 < nums.len() {
                        if let Some(k) = nums[i].as_int()
                            && k == target_key
                        {
                            return Some(nums[i + 1].clone());
                        }
                        i += 2;
                    }
                }
            }

            if let Some(kids_val) = dict.get("Kids").and_then(|v| self.resolve(pdf, v))
                && let Some(kids) = kids_val.as_array()
            {
                for kid in kids.iter().rev() {
                    stack.push((kid.clone(), depth + 1));
                }
            }
        }
        None
    }

    /// Resolves a single page's MCID structure hints via `/ParentTree`, upward `/P` walks,
    /// and shared-ancestor `/K` pre-order comparison. Returns `None` to trigger fallback
    /// if `/ParentTree` or `/P`/`/K` links are missing or malformed.
    fn resolve_page_via_parent_tree(
        &self,
        pdf: &[u8],
        meta: &StructTreeMeta,
        struct_parents_key: i64,
    ) -> Option<HashMap<i32, McidStructHint>> {
        const MAX_UPWARD_DEPTH: usize = 64;

        let parent_tree_ref = meta.parent_tree_ref.as_ref()?;
        let entry_val = self.lookup_number_tree(pdf, parent_tree_ref, struct_parents_key)?;
        let resolved_entry = self.resolve(pdf, &entry_val)?;
        let mcid_array = resolved_entry.as_array()?;

        #[cfg(test)]
        self.parent_tree_resolve_count
            .fetch_add(1, Ordering::Relaxed);

        if mcid_array.is_empty() {
            return Some(HashMap::new());
        }

        // Page-local overflow caches used only if the bounded document-scoped cache is full.
        let mut local_nodes: HashMap<u32, Arc<StructElemNode>> = HashMap::new();
        let mut local_paths: HashMap<u32, Arc<[u32]>> = HashMap::new();
        let mut local_child_pos: HashMap<Option<u32>, Arc<HashMap<u32, usize>>> = HashMap::new();

        // (mcid, block_obj_num, block_tag)
        let mut mcid_blocks: Vec<(i32, u32, String)> = Vec::new();
        let mut unique_block_objs: HashSet<u32> = HashSet::new();
        let mut chain_bottom_up: Vec<u32> = Vec::new();

        for (idx, item) in mcid_array.iter().enumerate() {
            if matches!(item, CosValue::Null) {
                continue;
            }
            let Ok(mcid) = i32::try_from(idx) else {
                break;
            };
            let Some((elem_obj_num, _)) = item.as_ref() else {
                // Direct (non-indirect) entry in ParentTree array — fall back safely.
                return None;
            };

            let full_path: Arc<[u32]> = if let Some(cached_path) =
                local_paths.get(&elem_obj_num).cloned().or_else(|| {
                    meta.parent_tree_cache
                        .read()
                        .unwrap_or_else(|e| e.into_inner())
                        .paths
                        .get(&elem_obj_num)
                        .cloned()
                }) {
                cached_path
            } else {
                // Walk upward via `/P` until we hit a cached path or `/StructTreeRoot`.
                chain_bottom_up.clear();
                let mut cur_obj = elem_obj_num;
                let mut base_path: Option<Arc<[u32]>> = None;

                loop {
                    if cur_obj != elem_obj_num
                        && let Some(existing_path) =
                            local_paths.get(&cur_obj).cloned().or_else(|| {
                                meta.parent_tree_cache
                                    .read()
                                    .unwrap_or_else(|e| e.into_inner())
                                    .paths
                                    .get(&cur_obj)
                                    .cloned()
                            })
                    {
                        base_path = Some(existing_path);
                        break;
                    }
                    if chain_bottom_up.len() >= MAX_UPWARD_DEPTH
                        || chain_bottom_up.contains(&cur_obj)
                    {
                        return None;
                    }

                    let cached_node = local_nodes.get(&cur_obj).cloned().or_else(|| {
                        meta.parent_tree_cache
                            .read()
                            .unwrap_or_else(|e| e.into_inner())
                            .nodes
                            .get(&cur_obj)
                            .cloned()
                    });

                    let parent_obj = if let Some(cached) = cached_node {
                        cached.parent_obj
                    } else {
                        #[cfg(test)]
                        self.parent_tree_node_reads.fetch_add(1, Ordering::Relaxed);
                        let obj = self.read_object(pdf, cur_obj)?;
                        let dict = obj.as_dict()?;
                        if dict.get("Type").and_then(|v| v.as_name()) == Some("StructTreeRoot") {
                            // Reached StructTreeRoot without knowing its obj_num beforehand.
                            break;
                        }
                        let raw_tag = dict.get("S").and_then(|v| v.as_name()).map(str::to_string);
                        let kids = dict.get("K").cloned();
                        let p_ref = dict.get("P").and_then(|v| v.as_ref()).map(|(n, _)| n)?;
                        let parent_is_root = meta.struct_root_obj == Some(p_ref);
                        let parent_obj = if parent_is_root { None } else { Some(p_ref) };
                        let node = Arc::new(StructElemNode {
                            parent_obj,
                            raw_tag,
                            kids,
                        });
                        let inserted_shared = {
                            let mut cache = meta
                                .parent_tree_cache
                                .write()
                                .unwrap_or_else(|e| e.into_inner());
                            if cache.nodes.len() < MAX_PARENT_TREE_CACHE_NODES
                                || cache.nodes.contains_key(&cur_obj)
                            {
                                cache
                                    .nodes
                                    .entry(cur_obj)
                                    .or_insert_with(|| Arc::clone(&node));
                                true
                            } else {
                                false
                            }
                        };
                        if !inserted_shared {
                            local_nodes.insert(cur_obj, node);
                        }
                        parent_obj
                    };

                    chain_bottom_up.push(cur_obj);
                    match parent_obj {
                        None => break,
                        Some(next_parent) => cur_obj = next_parent,
                    }
                }

                let mut path_buf: Vec<u32> = Vec::with_capacity(
                    base_path.as_deref().map_or(0, |p| p.len()) + chain_bottom_up.len(),
                );
                if let Some(bp) = base_path.as_deref() {
                    path_buf.extend_from_slice(bp);
                }
                let mut resolved_path: Option<Arc<[u32]>> = None;
                {
                    let mut cache = meta
                        .parent_tree_cache
                        .write()
                        .unwrap_or_else(|e| e.into_inner());
                    for &obj_num in chain_bottom_up.iter().rev() {
                        path_buf.push(obj_num);
                        let arc_path: Arc<[u32]> = if let Some(existing) = cache.paths.get(&obj_num)
                        {
                            Arc::clone(existing)
                        } else {
                            let p: Arc<[u32]> = Arc::from(path_buf.as_slice());
                            if cache.paths.len() < MAX_PARENT_TREE_CACHE_PATHS {
                                cache.paths.insert(obj_num, Arc::clone(&p));
                            } else {
                                local_paths.insert(obj_num, Arc::clone(&p));
                            }
                            p
                        };
                        resolved_path = Some(arc_path);
                    }
                }
                resolved_path?
            };

            if full_path.is_empty() {
                return None;
            }

            // Walk down `full_path` from root-child to `elem_obj_num` to find the nearest
            // enclosing block element, matching `build_struct_tree_index` semantics exactly.
            let (block_obj, block_tag) = {
                let mut cur_block_obj: Option<u32> = None;
                let mut cur_tag: &str = "Document";
                let cache_guard = meta
                    .parent_tree_cache
                    .read()
                    .unwrap_or_else(|e| e.into_inner());
                for &node_obj in full_path.iter() {
                    let node = cache_guard
                        .nodes
                        .get(&node_obj)
                        .or_else(|| local_nodes.get(&node_obj))?;
                    let raw = node.raw_tag.as_deref().unwrap_or(cur_tag);
                    let mapped = meta.role_map.get(raw).map(String::as_str).unwrap_or(raw);
                    if Self::is_struct_block_tag(mapped) || cur_block_obj.is_none() {
                        cur_block_obj = Some(node_obj);
                        cur_tag = mapped;
                    }
                }
                (cur_block_obj?, cur_tag.to_string())
            };

            unique_block_objs.insert(block_obj);
            mcid_blocks.push((mcid, block_obj, block_tag));
        }

        if unique_block_objs.is_empty() {
            return Some(HashMap::new());
        }

        fn index_k_children(
            cos: &PdfDocumentReader,
            pdf: &[u8],
            k_val: &CosValue,
            out: &mut HashMap<u32, usize>,
            next_pos: &mut usize,
            depth: usize,
        ) {
            if depth > 16 {
                return;
            }
            match k_val {
                CosValue::Ref(obj_num, _) => {
                    // Record direct Ref child; if it's an indirect array of children, expand it.
                    if let Some(CosValue::Array(items)) = cos.read_object(pdf, *obj_num) {
                        for item in &items {
                            index_k_children(cos, pdf, item, out, next_pos, depth + 1);
                        }
                    } else {
                        out.entry(*obj_num).or_insert_with(|| {
                            let pos = *next_pos;
                            *next_pos += 1;
                            pos
                        });
                    }
                }
                CosValue::Array(items) => {
                    for item in items {
                        match item {
                            CosValue::Ref(obj_num, _) => {
                                out.entry(*obj_num).or_insert_with(|| {
                                    let pos = *next_pos;
                                    *next_pos += 1;
                                    pos
                                });
                            }
                            CosValue::Array(_) => {
                                index_k_children(cos, pdf, item, out, next_pos, depth + 1);
                            }
                            _ => {}
                        }
                    }
                }
                _ => {}
            }
        }

        // Gather paths for unique page blocks in a single read-lock acquisition.
        let mut block_paths: Vec<(u32, Arc<[u32]>)> = Vec::with_capacity(unique_block_objs.len());
        {
            let cache_guard = meta
                .parent_tree_cache
                .read()
                .unwrap_or_else(|e| e.into_inner());
            for b_obj in unique_block_objs {
                let path = cache_guard
                    .paths
                    .get(&b_obj)
                    .or_else(|| local_paths.get(&b_obj))
                    .cloned()?;
                block_paths.push((b_obj, path));
            }
        }

        // Collect all parents that have >1 distinct child among this page's block paths.
        let mut children_per_parent: HashMap<Option<u32>, HashSet<u32>> = HashMap::new();
        for (_, path) in &block_paths {
            for (d, &child_obj) in path.iter().enumerate() {
                let parent = if d == 0 { None } else { Some(path[d - 1]) };
                children_per_parent
                    .entry(parent)
                    .or_default()
                    .insert(child_obj);
            }
        }

        // Populate/fetch `/K` child position maps for every diverging parent and verify all
        // children exist in their parent's `/K` array (otherwise fall back to full tree walk).
        let mut active_child_pos: HashMap<Option<u32>, Arc<HashMap<u32, usize>>> = HashMap::new();
        for (parent, children) in &children_per_parent {
            if children.len() <= 1 {
                continue;
            }
            let pos_map = if let Some(cached) = local_child_pos.get(parent).cloned().or_else(|| {
                meta.parent_tree_cache
                    .read()
                    .unwrap_or_else(|e| e.into_inner())
                    .child_pos
                    .get(parent)
                    .cloned()
            }) {
                cached
            } else {
                let node_for_kids = match parent {
                    None => None,
                    Some(p_obj) => local_nodes.get(p_obj).cloned().or_else(|| {
                        meta.parent_tree_cache
                            .read()
                            .unwrap_or_else(|e| e.into_inner())
                            .nodes
                            .get(p_obj)
                            .cloned()
                    }),
                };
                let kids_opt = match parent {
                    None => meta.root_kids.as_ref(),
                    Some(_) => node_for_kids.as_ref().and_then(|n| n.kids.as_ref()),
                };
                let mut m = HashMap::new();
                let mut next_pos = 0usize;
                if let Some(k_val) = kids_opt {
                    #[cfg(test)]
                    self.parent_tree_k_index_count
                        .fetch_add(1, Ordering::Relaxed);
                    index_k_children(self, pdf, k_val, &mut m, &mut next_pos, 0);
                }
                let arc_m = Arc::new(m);
                let inserted_shared = {
                    let mut cache = meta
                        .parent_tree_cache
                        .write()
                        .unwrap_or_else(|e| e.into_inner());
                    if cache.child_pos.len() < MAX_PARENT_TREE_CACHE_CHILD_MAPS
                        || cache.child_pos.contains_key(parent)
                    {
                        cache
                            .child_pos
                            .entry(*parent)
                            .or_insert_with(|| Arc::clone(&arc_m));
                        true
                    } else {
                        false
                    }
                };
                if !inserted_shared {
                    local_child_pos.insert(*parent, Arc::clone(&arc_m));
                }
                arc_m
            };

            for &c in children {
                if !pos_map.contains_key(&c) {
                    return None;
                }
            }
            active_child_pos.insert(*parent, pos_map);
        }

        // Precompute each unique block's pre-order sort key as a compact `Vec<(usize, u32)>`
        // rank path so sorting performs zero `HashMap` lookups inside the comparator.
        let mut keyed_blocks: Vec<(u32, Vec<(usize, u32)>)> = Vec::with_capacity(block_paths.len());
        for (b_obj, path) in block_paths {
            let mut key: Vec<(usize, u32)> = Vec::with_capacity(path.len());
            for (d, &child_obj) in path.iter().enumerate() {
                let parent = if d == 0 { None } else { Some(path[d - 1]) };
                let pos = active_child_pos
                    .get(&parent)
                    .and_then(|m| m.get(&child_obj))
                    .copied()
                    .unwrap_or(0);
                key.push((pos, child_obj));
            }
            keyed_blocks.push((b_obj, key));
        }

        keyed_blocks.sort_unstable_by(|a, b| a.1.cmp(&b.1));

        let block_id_by_obj: HashMap<u32, usize> = keyed_blocks
            .into_iter()
            .enumerate()
            .map(|(i, (obj_num, _))| (obj_num, i + 1))
            .collect();

        let mut result: HashMap<i32, McidStructHint> = HashMap::with_capacity(mcid_blocks.len());
        for (mcid, block_obj, tag) in mcid_blocks {
            if let Some(&block_elem_id) = block_id_by_obj.get(&block_obj) {
                result
                    .entry(mcid)
                    .or_insert(McidStructHint { block_elem_id, tag });
            }
        }

        Some(result)
    }

    #[cfg(test)]
    pub(crate) fn struct_tree_walk_count(&self) -> usize {
        self.struct_tree_walk_count.load(Ordering::Relaxed)
    }

    #[cfg(test)]
    pub(crate) fn full_struct_tree_walk_count(&self) -> usize {
        self.full_struct_tree_walk_count.load(Ordering::Relaxed)
    }

    #[cfg(test)]
    pub(crate) fn parent_tree_resolve_count(&self) -> usize {
        self.parent_tree_resolve_count.load(Ordering::Relaxed)
    }

    #[cfg(test)]
    pub(crate) fn obj_stm_decode_count(&self) -> usize {
        self.obj_stm_decode_count.load(Ordering::Relaxed)
    }

    #[cfg(test)]
    pub(crate) fn obj_stm_cache_len(&self) -> usize {
        let cache = self.obj_stm_cache.read().unwrap_or_else(|e| e.into_inner());
        cache.entries.len()
    }

    #[cfg(test)]
    pub(crate) fn obj_stm_cache_bytes(&self) -> usize {
        let cache = self.obj_stm_cache.read().unwrap_or_else(|e| e.into_inner());
        cache.total_bytes
    }

    #[cfg(test)]
    pub(crate) fn obj_stm_cached_offsets_capacity(&self, stream_obj_num: u32) -> Option<usize> {
        let cache = self.obj_stm_cache.read().unwrap_or_else(|e| e.into_inner());
        cache
            .entries
            .get(&stream_obj_num)
            .map(|entry| entry.stream.offsets.capacity())
    }

    #[cfg(test)]
    pub(crate) fn set_obj_stm_cache_limits(&self, max_bytes: usize, max_entries: usize) {
        let mut cache = self
            .obj_stm_cache
            .write()
            .unwrap_or_else(|e| e.into_inner());
        *cache = ObjStmCache::with_limits(max_bytes, max_entries);
    }

    fn build_struct_tree_index(&self, bytes: &[u8]) -> HashMap<u32, HashMap<i32, McidStructHint>> {
        #[cfg(test)]
        {
            self.struct_tree_walk_count.fetch_add(1, Ordering::Relaxed);
            self.full_struct_tree_walk_count
                .fetch_add(1, Ordering::Relaxed);
        }

        let mut by_page_obj: HashMap<u32, HashMap<i32, McidStructHint>> = HashMap::new();
        let pdf = self.pdf_slice(bytes);
        let Some(root_ref) = self.trailer.get("Root") else {
            return by_page_obj;
        };
        let Some(catalog) = self.resolve(pdf, root_ref) else {
            return by_page_obj;
        };
        let Some(catalog_dict) = catalog.as_dict() else {
            return by_page_obj;
        };
        let Some(struct_root_val) = catalog_dict.get("StructTreeRoot") else {
            return by_page_obj;
        };
        let Some(struct_root) = self.resolve(pdf, struct_root_val) else {
            return by_page_obj;
        };
        let Some(struct_dict) = struct_root.as_dict() else {
            return by_page_obj;
        };

        let role_map = self.extract_role_map(pdf, struct_dict);

        let Some(kids_val) = struct_dict.get("K") else {
            return by_page_obj;
        };

        struct WalkState<'a> {
            cos: &'a PdfDocumentReader,
            pdf: &'a [u8],
            role_map: &'a HashMap<String, String>,
            visited_objs: HashSet<u32>,
            next_block_id: usize,
            steps_remaining: usize,
            by_page_obj: &'a mut HashMap<u32, HashMap<i32, McidStructHint>>,
        }

        fn is_block_tag(tag: &str) -> bool {
            PdfDocumentReader::is_struct_block_tag(tag)
        }

        fn walk_k(
            state: &mut WalkState<'_>,
            val: &CosValue,
            inherited_page_obj: Option<u32>,
            current_block_id: usize,
            current_tag: &str,
            depth: usize,
        ) {
            if depth > 64 || state.steps_remaining == 0 {
                return;
            }
            state.steps_remaining -= 1;

            if let CosValue::Ref(obj_num, _) = val
                && !state.visited_objs.insert(*obj_num)
            {
                return;
            }

            let resolved = match val {
                CosValue::Ref(obj_num, _) => match state.cos.read_object(state.pdf, *obj_num) {
                    Some(v) => v,
                    None => return,
                },
                other => other.clone(),
            };

            match resolved {
                CosValue::Int(mcid_i64) => {
                    if let Some(page_obj) = inherited_page_obj
                        && mcid_i64 >= 0
                        && let Ok(mcid) = i32::try_from(mcid_i64)
                    {
                        state
                            .by_page_obj
                            .entry(page_obj)
                            .or_default()
                            .entry(mcid)
                            .or_insert_with(|| McidStructHint {
                                block_elem_id: current_block_id,
                                tag: current_tag.to_string(),
                            });
                    }
                }
                CosValue::Array(items) => {
                    for item in &items {
                        if state.steps_remaining == 0 {
                            break;
                        }
                        walk_k(
                            state,
                            item,
                            inherited_page_obj,
                            current_block_id,
                            current_tag,
                            depth + 1,
                        );
                    }
                }
                CosValue::Dict(dict) => {
                    let elem_page = dict
                        .get("Pg")
                        .and_then(|v| v.as_ref())
                        .map(|(n, _)| n)
                        .or(inherited_page_obj);

                    if dict.get("Type").and_then(|v| v.as_name()) == Some("MCR") {
                        if let Some(page_obj) = elem_page
                            && let Some(mcid_i64) = dict.get("MCID").and_then(|v| v.as_int())
                            && let Ok(mcid) = i32::try_from(mcid_i64)
                        {
                            state
                                .by_page_obj
                                .entry(page_obj)
                                .or_default()
                                .entry(mcid)
                                .or_insert_with(|| McidStructHint {
                                    block_elem_id: current_block_id,
                                    tag: current_tag.to_string(),
                                });
                        }
                        return;
                    }

                    let raw_tag = dict
                        .get("S")
                        .and_then(|v| v.as_name())
                        .unwrap_or(current_tag);
                    let mapped_tag = state
                        .role_map
                        .get(raw_tag)
                        .map(String::as_str)
                        .unwrap_or(raw_tag);

                    let (next_block, next_tag) =
                        if is_block_tag(mapped_tag) || current_block_id == 0 {
                            state.next_block_id += 1;
                            (state.next_block_id, mapped_tag)
                        } else {
                            (current_block_id, current_tag)
                        };

                    if let Some(kids) = dict.get("K") {
                        walk_k(state, kids, elem_page, next_block, next_tag, depth + 1);
                    }
                }
                _ => {}
            }
        }

        let mut state = WalkState {
            cos: self,
            pdf,
            role_map: &role_map,
            visited_objs: HashSet::new(),
            next_block_id: 0,
            steps_remaining: 20_000,
            by_page_obj: &mut by_page_obj,
        };
        walk_k(&mut state, kids_val, None, 0, "Document", 0);
        by_page_obj
    }
}

/// Tagged PDF structure-element hint for one page MCID.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct McidStructHint {
    pub block_elem_id: usize,
    pub tag: String,
}

// Zero-copy PDF Lexer & XRef Parsing Helpers

const MAX_COS_DEPTH: usize = 128;
const MAX_PAGE_TREE_DEPTH: usize = 128;
const MAX_PAGE_TREE_NODES: usize = 100_000;
const MAX_XREF_ENTRIES: usize = 1_000_000;
const MAX_XREF_STREAM_BYTES: usize = 16 * 1024 * 1024;
const MAX_XREF_CHAIN_DEPTH: usize = 128;

pub(crate) struct Lexer<'a> {
    data: &'a [u8],
    pub pos: usize,
    depth_exceeded: bool,
    xref: Option<&'a HashMap<u32, XRefEntry>>,
}

impl<'a> Lexer<'a> {
    pub fn new(data: &'a [u8], pos: usize) -> Self {
        Self {
            data,
            pos,
            depth_exceeded: false,
            xref: None,
        }
    }

    pub fn with_xref(data: &'a [u8], pos: usize, xref: &'a HashMap<u32, XRefEntry>) -> Self {
        Self {
            data,
            pos,
            depth_exceeded: false,
            xref: Some(xref),
        }
    }

    pub fn skip_ws_and_comments(&mut self) {
        while self.pos < self.data.len() {
            let b = self.data[self.pos];
            if is_pdf_ws(b) {
                self.pos += 1;
            } else if b == b'%' {
                while self.pos < self.data.len()
                    && self.data[self.pos] != b'\n'
                    && self.data[self.pos] != b'\r'
                {
                    self.pos += 1;
                }
            } else {
                break;
            }
        }
    }

    pub fn read_keyword_bytes(&mut self) -> Option<&'a [u8]> {
        self.skip_ws_and_comments();
        let start = self.pos;
        while self.pos < self.data.len()
            && !is_pdf_ws(self.data[self.pos])
            && !is_pdf_delim(self.data[self.pos])
        {
            self.pos += 1;
        }
        if self.pos == start {
            return None;
        }
        Some(&self.data[start..self.pos])
    }

    pub fn read_object(&mut self) -> Option<CosValue> {
        self.depth_exceeded = false;
        self.read_object_impl(true, 0)
    }

    /// Reads a COS value inside a PDF content stream (ISO 32000-1 §7.8.2), where
    /// indirect references (`N G R`) and `stream` keywords are forbidden.
    pub fn read_content_object(&mut self) -> Option<CosValue> {
        self.depth_exceeded = false;
        self.read_object_impl(false, 0)
    }

    /// Advances past a single COS value inside a PDF content stream without allocating
    /// any heap memory, enforcing [`MAX_COS_DEPTH`] matching [`Self::read_content_object`].
    pub fn skip_content_object(&mut self) -> bool {
        self.depth_exceeded = false;
        self.skip_content_object_impl(0)
    }

    fn skip_content_object_impl(&mut self, depth: usize) -> bool {
        if depth > MAX_COS_DEPTH {
            self.depth_exceeded = true;
            return false;
        }
        self.skip_ws_and_comments();
        if self.pos >= self.data.len() {
            return false;
        }
        match self.data[self.pos] {
            b'/' => {
                let _ = self.scan_name_bytes();
                true
            }
            b'(' => {
                self.skip_literal_string();
                true
            }
            b'[' => self.skip_content_array(depth + 1),
            b'<' => {
                if self.pos + 1 < self.data.len() && self.data[self.pos + 1] == b'<' {
                    self.skip_content_dict(depth + 1)
                } else {
                    self.skip_hex_string();
                    true
                }
            }
            _ => {
                let Some(token) = self.read_keyword_bytes() else {
                    return false;
                };
                matches!(token, b"null" | b"true" | b"false") || parse_pdf_number(token).is_some()
            }
        }
    }

    fn skip_literal_string(&mut self) {
        self.pos += 1; // skip '('
        let mut depth = 1usize;
        while self.pos < self.data.len() && depth > 0 {
            let b = self.data[self.pos];
            self.pos += 1;
            match b {
                b'\\' if self.pos < self.data.len() => {
                    let esc = self.data[self.pos];
                    self.pos += 1;
                    match esc {
                        b'\r' => {
                            if self.pos < self.data.len() && self.data[self.pos] == b'\n' {
                                self.pos += 1;
                            }
                        }
                        b'0'..=b'7' => {
                            for _ in 0..2 {
                                if self.pos < self.data.len()
                                    && matches!(self.data[self.pos], b'0'..=b'7')
                                {
                                    self.pos += 1;
                                } else {
                                    break;
                                }
                            }
                        }
                        _ => {}
                    }
                }
                b'(' => depth += 1,
                b')' => depth -= 1,
                _ => {}
            }
        }
    }

    fn skip_hex_string(&mut self) {
        self.pos += 1; // skip '<'
        while self.pos < self.data.len() && self.data[self.pos] != b'>' {
            self.pos += 1;
        }
        if self.pos < self.data.len() {
            self.pos += 1; // skip '>'
        }
    }

    fn skip_content_array(&mut self, depth: usize) -> bool {
        if depth > MAX_COS_DEPTH {
            self.depth_exceeded = true;
            return false;
        }
        self.pos += 1; // skip '['
        loop {
            self.skip_ws_and_comments();
            if self.pos >= self.data.len() {
                break;
            }
            if self.data[self.pos] == b']' {
                self.pos += 1;
                break;
            }
            if !self.skip_content_object_impl(depth) {
                if self.depth_exceeded {
                    return false;
                }
                break;
            }
        }
        true
    }

    fn consume_dict_end_or_eof(&mut self) -> bool {
        self.skip_ws_and_comments();
        if self.pos + 1 < self.data.len()
            && self.data[self.pos] == b'>'
            && self.data[self.pos + 1] == b'>'
        {
            self.pos += 2;
            return true;
        }
        self.pos >= self.data.len()
    }

    fn skip_content_dict(&mut self, depth: usize) -> bool {
        if depth > MAX_COS_DEPTH {
            self.depth_exceeded = true;
            return false;
        }
        self.pos += 2; // skip "<<"
        loop {
            if self.consume_dict_end_or_eof() {
                break;
            }
            if self.data[self.pos] == b'/' {
                let _ = self.scan_name_bytes();
            } else if !self.skip_content_object_impl(depth) {
                return false;
            } else {
                break;
            }
            if !self.skip_content_object_impl(depth) && self.depth_exceeded {
                return false;
            }
        }
        true
    }

    /// Reads a COS value inside a PDF content stream into a reusable [`ContentOperandArena`],
    /// borrowing unescaped names and literal strings directly from the stream slice.
    pub fn read_content_operand_into(
        &mut self,
        arena: &mut ContentOperandArena<'a>,
    ) -> Option<ContentOperand<'a>> {
        self.depth_exceeded = false;
        let op = self.read_content_operand_impl(arena, 0)?;
        arena.operands.push(op);
        Some(op)
    }

    fn read_content_operand_impl(
        &mut self,
        arena: &mut ContentOperandArena<'a>,
        depth: usize,
    ) -> Option<ContentOperand<'a>> {
        if depth > MAX_COS_DEPTH {
            self.depth_exceeded = true;
            return None;
        }
        self.skip_ws_and_comments();
        if self.pos >= self.data.len() {
            return None;
        }
        match self.data[self.pos] {
            b'/' => Some(ContentOperand::Name(self.read_name_into(arena))),
            b'(' => Some(ContentOperand::Str(self.read_literal_string_into(arena))),
            b'[' => self.read_content_array_into(arena, depth + 1),
            b'<' => {
                if self.pos + 1 < self.data.len() && self.data[self.pos + 1] == b'<' {
                    self.read_content_dict_into(arena, depth + 1)
                } else {
                    Some(ContentOperand::Str(self.read_hex_string_into(arena)))
                }
            }
            _ => {
                let token = self.read_keyword_bytes()?;
                match token {
                    b"null" => Some(ContentOperand::Null),
                    b"true" => Some(ContentOperand::Bool(true)),
                    b"false" => Some(ContentOperand::Bool(false)),
                    _ => match parse_pdf_number(token)? {
                        ParsedNumber::Int(num) => Some(ContentOperand::Int(num)),
                        ParsedNumber::Real(real) => Some(ContentOperand::Real(real)),
                    },
                }
            }
        }
    }

    fn read_object_impl(
        &mut self,
        allow_indirect_and_stream: bool,
        depth: usize,
    ) -> Option<CosValue> {
        if depth > MAX_COS_DEPTH {
            self.depth_exceeded = true;
            return None;
        }
        self.skip_ws_and_comments();
        if self.pos >= self.data.len() {
            return None;
        }
        match self.data[self.pos] {
            b'/' => Some(CosValue::Name(self.read_name())),
            b'(' => Some(CosValue::Str(self.read_literal_string())),
            b'[' => self
                .read_array_impl(allow_indirect_and_stream, depth + 1)
                .map(CosValue::Array),
            b'<' => {
                if self.pos + 1 < self.data.len() && self.data[self.pos + 1] == b'<' {
                    let dict = self.read_dict_impl(allow_indirect_and_stream, depth + 1)?;
                    if allow_indirect_and_stream {
                        let saved = self.pos;
                        if self.read_keyword_bytes() == Some(b"stream") {
                            let data_range = self.read_stream_range(&dict);
                            return Some(CosValue::Stream { dict, data_range });
                        }
                        self.pos = saved;
                    }
                    Some(CosValue::Dict(dict))
                } else {
                    Some(CosValue::Str(self.read_hex_string()))
                }
            }
            _ => {
                let token = self.read_keyword_bytes()?;
                match token {
                    b"null" => Some(CosValue::Null),
                    b"true" => Some(CosValue::Bool(true)),
                    b"false" => Some(CosValue::Bool(false)),
                    _ => match parse_pdf_number(token)? {
                        ParsedNumber::Int(num) => {
                            if allow_indirect_and_stream && num >= 0 {
                                // Look ahead for indirect reference `N G R`
                                let saved = self.pos;
                                if let Some(gen_tok) = self.read_keyword_bytes()
                                    && let Ok(gen_str) = std::str::from_utf8(gen_tok)
                                    && let Ok(gen_num) = gen_str.parse::<u16>()
                                    && self.read_keyword_bytes() == Some(b"R")
                                    && let Ok(obj_num) = u32::try_from(num)
                                {
                                    return Some(CosValue::Ref(obj_num, gen_num));
                                }
                                self.pos = saved;
                            }
                            Some(CosValue::Int(num))
                        }
                        ParsedNumber::Real(real) => Some(CosValue::Real(real)),
                    },
                }
            }
        }
    }

    fn scan_name_bytes(&mut self) -> (&'a [u8], bool) {
        self.pos += 1; // skip '/'
        let start = self.pos;
        let mut has_hash = false;
        while self.pos < self.data.len()
            && !is_pdf_ws(self.data[self.pos])
            && !is_pdf_delim(self.data[self.pos])
        {
            if self.data[self.pos] == b'#' {
                has_hash = true;
            }
            self.pos += 1;
        }
        (&self.data[start..self.pos], has_hash)
    }

    pub(crate) fn read_name(&mut self) -> String {
        let (raw, has_hash) = self.scan_name_bytes();
        if !has_hash {
            return String::from_utf8_lossy(raw).into_owned();
        }
        let mut out = Vec::with_capacity(raw.len());
        decode_name_escapes_into(raw, &mut out);
        String::from_utf8_lossy(&out).into_owned()
    }

    fn read_name_into(&mut self, arena: &mut ContentOperandArena<'a>) -> ContentStr<'a> {
        let (raw, has_hash) = self.scan_name_bytes();
        if !has_hash {
            if let Ok(s) = std::str::from_utf8(raw) {
                return ContentStr::Borrowed(s);
            }
            let str_start = arena.strings.len();
            push_utf8_lossy(raw, &mut arena.strings);
            return ContentStr::Arena(str_start, arena.strings.len());
        }
        let tmp_start = arena.bytes.len();
        decode_name_escapes_into(raw, &mut arena.bytes);
        let str_start = arena.strings.len();
        push_utf8_lossy(&arena.bytes[tmp_start..], &mut arena.strings);
        arena.bytes.truncate(tmp_start);
        ContentStr::Arena(str_start, arena.strings.len())
    }

    fn decode_literal_string_body(&mut self, mut depth: usize, out: &mut Vec<u8>) {
        while self.pos < self.data.len() && depth > 0 {
            let b = self.data[self.pos];
            self.pos += 1;
            match b {
                b'\\' if self.pos < self.data.len() => {
                    let esc = self.data[self.pos];
                    self.pos += 1;
                    match esc {
                        b'n' => out.push(b'\n'),
                        b'r' => out.push(b'\r'),
                        b't' => out.push(b'\t'),
                        b'b' => out.push(0x08),
                        b'f' => out.push(0x0C),
                        b'(' | b')' | b'\\' => out.push(esc),
                        b'\r' => {
                            if self.pos < self.data.len() && self.data[self.pos] == b'\n' {
                                self.pos += 1;
                            }
                        }
                        b'\n' => {}
                        b'0'..=b'7' => {
                            let mut val = esc - b'0';
                            for _ in 0..2 {
                                if self.pos < self.data.len()
                                    && matches!(self.data[self.pos], b'0'..=b'7')
                                {
                                    val = val
                                        .wrapping_mul(8)
                                        .wrapping_add(self.data[self.pos] - b'0');
                                    self.pos += 1;
                                } else {
                                    break;
                                }
                            }
                            out.push(val);
                        }
                        other => out.push(other),
                    }
                }
                b'(' => {
                    depth += 1;
                    out.push(b'(');
                }
                b')' => {
                    depth -= 1;
                    if depth > 0 {
                        out.push(b')');
                    }
                }
                other => out.push(other),
            }
        }
    }

    fn read_literal_string(&mut self) -> Vec<u8> {
        self.pos += 1; // skip '('
        let mut out = Vec::new();
        self.decode_literal_string_body(1, &mut out);
        out
    }

    fn read_literal_string_into(
        &mut self,
        arena: &mut ContentOperandArena<'a>,
    ) -> ContentBytes<'a> {
        self.pos += 1; // skip '('
        let start = self.pos;
        let mut depth = 1usize;
        while self.pos < self.data.len() && depth > 0 {
            match self.data[self.pos] {
                b'\\' => {
                    let out_start = arena.bytes.len();
                    arena.bytes.extend_from_slice(&self.data[start..self.pos]);
                    self.decode_literal_string_body(depth, &mut arena.bytes);
                    return ContentBytes::Arena(out_start, arena.bytes.len());
                }
                b'(' => {
                    depth += 1;
                    self.pos += 1;
                }
                b')' => {
                    depth -= 1;
                    self.pos += 1;
                }
                _ => {
                    self.pos += 1;
                }
            }
        }
        let end = if depth == 0 { self.pos - 1 } else { self.pos };
        ContentBytes::Borrowed(&self.data[start..end])
    }

    fn read_hex_string(&mut self) -> Vec<u8> {
        self.pos += 1; // skip '<'
        let start = self.pos;
        while self.pos < self.data.len() && self.data[self.pos] != b'>' {
            self.pos += 1;
        }
        let end = self.pos;
        if self.pos < self.data.len() {
            self.pos += 1; // skip '>'
        }
        decode_ascii_hex(&self.data[start..end])
    }

    fn read_hex_string_into(&mut self, arena: &mut ContentOperandArena<'a>) -> ContentBytes<'a> {
        self.pos += 1; // skip '<'
        let start = self.pos;
        while self.pos < self.data.len() && self.data[self.pos] != b'>' {
            self.pos += 1;
        }
        let end = self.pos;
        if self.pos < self.data.len() {
            self.pos += 1; // skip '>'
        }
        let out_start = arena.bytes.len();
        decode_ascii_hex_into(&self.data[start..end], &mut arena.bytes);
        ContentBytes::Arena(out_start, arena.bytes.len())
    }

    fn read_content_array_into(
        &mut self,
        arena: &mut ContentOperandArena<'a>,
        depth: usize,
    ) -> Option<ContentOperand<'a>> {
        if depth > MAX_COS_DEPTH {
            self.depth_exceeded = true;
            return None;
        }
        self.pos += 1; // skip '['
        let staging_base = arena.staging_items.len();
        loop {
            self.skip_ws_and_comments();
            if self.pos >= self.data.len() {
                break;
            }
            if self.data[self.pos] == b']' {
                self.pos += 1;
                break;
            }
            match self.read_content_operand_impl(arena, depth) {
                Some(v) => arena.staging_items.push(v),
                None if self.depth_exceeded => {
                    arena.staging_items.truncate(staging_base);
                    return None;
                }
                None => break,
            }
        }
        let start = arena.array_items.len();
        arena
            .array_items
            .extend_from_slice(&arena.staging_items[staging_base..]);
        arena.staging_items.truncate(staging_base);
        let len = arena.array_items.len() - start;
        Some(ContentOperand::Array { start, len })
    }

    fn read_content_dict_into(
        &mut self,
        arena: &mut ContentOperandArena<'a>,
        depth: usize,
    ) -> Option<ContentOperand<'a>> {
        if depth > MAX_COS_DEPTH {
            self.depth_exceeded = true;
            return None;
        }
        self.pos += 2; // skip "<<"
        let staging_base = arena.staging_dict_entries.len();
        loop {
            if self.consume_dict_end_or_eof() {
                break;
            }
            let key = match self.read_content_operand_impl(arena, depth) {
                Some(ContentOperand::Name(k)) => k,
                Some(_) => break,
                None => {
                    arena.staging_dict_entries.truncate(staging_base);
                    return None;
                }
            };
            let val = match self.read_content_operand_impl(arena, depth) {
                Some(v) => v,
                None if self.depth_exceeded => {
                    arena.staging_dict_entries.truncate(staging_base);
                    return None;
                }
                None => ContentOperand::Null,
            };
            arena.staging_dict_entries.push((key, val));
        }
        let start = arena.dict_entries.len();
        arena
            .dict_entries
            .extend_from_slice(&arena.staging_dict_entries[staging_base..]);
        arena.staging_dict_entries.truncate(staging_base);
        let len = arena.dict_entries.len() - start;
        Some(ContentOperand::Dict { start, len })
    }

    fn read_array_impl(
        &mut self,
        allow_indirect_and_stream: bool,
        depth: usize,
    ) -> Option<Vec<CosValue>> {
        if depth > MAX_COS_DEPTH {
            self.depth_exceeded = true;
            return None;
        }
        self.pos += 1; // skip '['
        let mut items = Vec::new();
        loop {
            self.skip_ws_and_comments();
            if self.pos >= self.data.len() {
                break;
            }
            if self.data[self.pos] == b']' {
                self.pos += 1;
                break;
            }
            match self.read_object_impl(allow_indirect_and_stream, depth) {
                Some(v) => items.push(v),
                None if self.depth_exceeded => return None,
                None => break,
            }
        }
        Some(items)
    }

    fn read_dict_impl(
        &mut self,
        allow_indirect_and_stream: bool,
        depth: usize,
    ) -> Option<BTreeMap<String, CosValue>> {
        if depth > MAX_COS_DEPTH {
            self.depth_exceeded = true;
            return None;
        }
        self.pos += 2; // skip "<<"
        let mut dict = BTreeMap::new();
        loop {
            if self.consume_dict_end_or_eof() {
                break;
            }
            let key = match self.read_object_impl(allow_indirect_and_stream, depth)? {
                CosValue::Name(k) => k,
                _ => break,
            };
            let val = match self.read_object_impl(allow_indirect_and_stream, depth) {
                Some(v) => v,
                None if self.depth_exceeded => return None,
                None => CosValue::Null,
            };
            dict.insert(key, val);
        }
        Some(dict)
    }

    fn resolve_indirect_stream_length(&self, obj_num: u32) -> Option<usize> {
        let xref = self.xref?;
        let XRefEntry::InUse { offset, .. } = *xref.get(&obj_num)? else {
            return None;
        };
        if offset >= self.data.len() {
            return None;
        }
        // Fresh Lexer without XRef context guarantees single-hop, non-recursive resolution.
        let mut len_lex = Lexer::new(self.data, offset);
        let _num = len_lex.read_content_object()?.as_int()?;
        let _gen = len_lex.read_content_object()?.as_int()?;
        if len_lex.read_keyword_bytes() != Some(b"obj") {
            return None;
        }
        let len_val = len_lex.read_content_object()?.as_int()?;
        if len_lex.read_keyword_bytes() != Some(b"endobj") {
            return None;
        }
        usize::try_from(len_val).ok()
    }

    fn consume_endstream_at(&mut self, candidate: usize) -> bool {
        let mut check_pos = candidate;
        while check_pos < self.data.len() && is_pdf_ws(self.data[check_pos]) {
            check_pos += 1;
        }
        if self
            .data
            .get(check_pos..)
            .is_some_and(|s| s.starts_with(b"endstream"))
        {
            self.pos = check_pos + b"endstream".len();
            true
        } else {
            false
        }
    }

    fn scan_to_endstream(&mut self, start: usize, search_from: usize) -> Option<usize> {
        let rel = find_subslice(&self.data[search_from..], b"endstream")?;
        let mut e = search_from + rel;
        if e > start && self.data[e - 1] == b'\n' {
            e -= 1;
        }
        if e > start && self.data[e - 1] == b'\r' {
            e -= 1;
        }
        self.pos = search_from + rel + b"endstream".len();
        Some(e)
    }

    fn read_stream_range(&mut self, dict: &BTreeMap<String, CosValue>) -> (usize, usize) {
        if self.pos < self.data.len() && self.data[self.pos] == b'\r' {
            self.pos += 1;
        }
        if self.pos < self.data.len() && self.data[self.pos] == b'\n' {
            self.pos += 1;
        }
        let start = self.pos;
        let explicit_len = dict
            .get("Length")
            .and_then(|v| v.as_int())
            .and_then(|n| usize::try_from(n).ok());
        if let Some(len) = explicit_len {
            let candidate = start.saturating_add(len).min(self.data.len());
            if self.consume_endstream_at(candidate) {
                return (start, candidate);
            }
            // If declared /Length was too short, recover by locating `endstream` past `candidate`.
            if let Some(e) = self.scan_to_endstream(start, candidate) {
                return (start, e);
            }
            self.pos = candidate;
            return (start, candidate);
        }
        if let Some(CosValue::Ref(obj_num, _)) = dict.get("Length")
            && let Some(len) = self.resolve_indirect_stream_length(*obj_num)
            && let Some(candidate) = start.checked_add(len)
            && candidate <= self.data.len()
            && self.consume_endstream_at(candidate)
        {
            return (start, candidate);
        }
        let end = if let Some(e) = self.scan_to_endstream(start, start) {
            e
        } else {
            self.pos = self.data.len();
            self.data.len()
        };
        (start, end)
    }
}

fn find_startxref(pdf: &[u8]) -> Option<usize> {
    let tail_start = pdf.len().saturating_sub(2048);
    let tail = &pdf[tail_start..];
    let marker = b"startxref";
    let rel = tail.windows(marker.len()).rposition(|w| w == marker)?;
    let mut lex = Lexer::new(pdf, tail_start + rel + marker.len());
    lex.read_object()?
        .as_int()
        .and_then(|n| usize::try_from(n).ok())
}

fn insert_xref_entry_bounded(
    xref: &mut HashMap<u32, XRefEntry>,
    obj_num: u32,
    entry: XRefEntry,
) -> PdfResult<()> {
    if xref.contains_key(&obj_num) {
        return Ok(());
    }
    if xref.len() >= MAX_XREF_ENTRIES {
        return Err(PdfError::InvalidPdf(format!(
            "XRef table exceeds {MAX_XREF_ENTRIES} entry limit"
        )));
    }
    xref.insert(obj_num, entry);
    Ok(())
}

fn seek_classic_xref_trailer(pdf: &[u8], start: usize) -> Option<usize> {
    let mut i = start;
    while i < pdf.len() {
        let rest = &pdf[i..];
        if rest.starts_with(b"startxref") || rest.starts_with(b"%%EOF") {
            return None;
        }
        if rest.starts_with(b"trailer")
            && (i == 0 || is_pdf_ws(pdf[i - 1]) || is_pdf_delim(pdf[i - 1]))
            && rest
                .get(b"trailer".len())
                .is_none_or(|&b| is_pdf_ws(b) || is_pdf_delim(b))
        {
            return Some(i);
        }
        i += 1;
    }
    None
}

fn split_classic_xref_gen_flag(gen_tok: &[u8]) -> Option<(&[u8], &[u8])> {
    if gen_tok.len() > 1 {
        let last = *gen_tok.last()?;
        if last == b'n' || last == b'f' {
            let prefix = &gen_tok[..gen_tok.len() - 1];
            if prefix.iter().all(|b| b.is_ascii_digit()) {
                return Some((prefix, &gen_tok[gen_tok.len() - 1..]));
            }
        }
    }
    None
}

fn skip_to_next_line(data: &[u8], mut pos: usize) -> usize {
    while pos < data.len() && data[pos] != b'\n' && data[pos] != b'\r' {
        pos += 1;
    }
    while pos < data.len() && (data[pos] == b'\n' || data[pos] == b'\r') {
        pos += 1;
    }
    pos
}

fn parse_xref_chain(
    pdf: &[u8],
    offset: usize,
    xref: &mut HashMap<u32, XRefEntry>,
    trailer: &mut BTreeMap<String, CosValue>,
    uses_xref_stream: &mut bool,
) -> PdfResult<bool> {
    let mut current = Some(offset);
    let mut visited = std::collections::HashSet::new();
    let mut is_topmost = true;
    let mut chain_broken = false;

    while let Some(off) = current {
        if off >= pdf.len() {
            chain_broken = true;
            break;
        }
        if visited.contains(&off) {
            break;
        }
        if visited.len() >= MAX_XREF_CHAIN_DEPTH {
            return Err(PdfError::InvalidPdf(format!(
                "XRef revision chain exceeds {MAX_XREF_CHAIN_DEPTH} depth limit"
            )));
        }
        visited.insert(off);
        let mut lex = Lexer::new(pdf, off);
        lex.skip_ws_and_comments();
        if pdf[lex.pos..].starts_with(b"xref") {
            if is_topmost {
                *uses_xref_stream = false;
                is_topmost = false;
            }
            lex.pos += 4;
            // Classic xref table subsections. Buffer entries from this revision until after
            // parsing the trailer so any hybrid `/XRefStm` takes precedence over classic entries
            // within the same revision (ISO 32000-1 §7.5.8.4), while newer revisions already
            // recorded in `xref` still take precedence over both.
            let mut classic_entries: Vec<(u32, XRefEntry)> = Vec::new();
            let mut declared_classic_entries: usize = 0;
            let mut xref_stm_offset: Option<usize> = None;
            let mut saw_trailer = false;
            loop {
                let saved = lex.pos;
                let Some(tok) = lex.read_keyword_bytes() else {
                    break;
                };
                if tok == b"trailer" {
                    saw_trailer = true;
                    if let Some(CosValue::Dict(d)) = lex.read_object() {
                        current = match d.get("Prev") {
                            None | Some(CosValue::Null) => None,
                            Some(prev_val) => {
                                match prev_val.as_int().and_then(|n| usize::try_from(n).ok()) {
                                    Some(prev_off) => Some(prev_off),
                                    None => {
                                        chain_broken = true;
                                        None
                                    }
                                }
                            }
                        };
                        xref_stm_offset = match d.get("XRefStm") {
                            None | Some(CosValue::Null) => None,
                            Some(stm_val) => {
                                match stm_val.as_int().and_then(|n| usize::try_from(n).ok()) {
                                    Some(stm_off) => Some(stm_off),
                                    None => {
                                        chain_broken = true;
                                        None
                                    }
                                }
                            }
                        };
                        for (k, v) in d {
                            trailer.entry(k).or_insert(v);
                        }
                    } else {
                        chain_broken = true;
                        current = None;
                    }
                    break;
                }
                let Ok(first_obj) = std::str::from_utf8(tok).unwrap_or("").parse::<u32>() else {
                    chain_broken = true;
                    if let Some(trailer_pos) = seek_classic_xref_trailer(pdf, saved) {
                        lex.pos = trailer_pos;
                        continue;
                    }
                    current = None;
                    break;
                };
                let Some(count_u64) = lex
                    .read_keyword_bytes()
                    .and_then(|s| std::str::from_utf8(s).ok())
                    .and_then(|s| s.parse::<u64>().ok())
                else {
                    chain_broken = true;
                    if let Some(trailer_pos) = seek_classic_xref_trailer(pdf, saved) {
                        lex.pos = trailer_pos;
                        continue;
                    }
                    current = None;
                    break;
                };
                if count_u64 > MAX_XREF_ENTRIES as u64 {
                    return Err(PdfError::InvalidPdf(format!(
                        "Classic XRef table exceeds {MAX_XREF_ENTRIES} entry limit"
                    )));
                }
                declared_classic_entries = declared_classic_entries
                    .checked_add(count_u64 as usize)
                    .ok_or_else(|| {
                        PdfError::InvalidPdf("Classic XRef entry count overflow".to_string())
                    })?;
                if declared_classic_entries > MAX_XREF_ENTRIES
                    || xref
                        .len()
                        .checked_add(declared_classic_entries)
                        .is_none_or(|total| total > MAX_XREF_ENTRIES)
                {
                    return Err(PdfError::InvalidPdf(format!(
                        "Classic XRef table exceeds {MAX_XREF_ENTRIES} entry limit"
                    )));
                }
                let count = count_u64 as u32;
                for i in 0..count {
                    lex.skip_ws_and_comments();
                    let entry_saved = lex.pos;
                    let Some(off_tok) = lex.read_keyword_bytes() else {
                        chain_broken = true;
                        break;
                    };
                    if off_tok == b"trailer" {
                        lex.pos = entry_saved;
                        break;
                    }
                    let Some(gen_tok) = lex.read_keyword_bytes() else {
                        chain_broken = true;
                        break;
                    };
                    let (gen_digits, flag_tok) =
                        if let Some(split) = split_classic_xref_gen_flag(gen_tok) {
                            chain_broken = true;
                            split
                        } else if let Some(flag_tok) = lex.read_keyword_bytes() {
                            (gen_tok, flag_tok)
                        } else {
                            chain_broken = true;
                            break;
                        };
                    let Some(off_val) = std::str::from_utf8(off_tok)
                        .ok()
                        .and_then(|s| s.parse::<usize>().ok())
                    else {
                        chain_broken = true;
                        lex.pos = skip_to_next_line(pdf, entry_saved);
                        continue;
                    };
                    // Tolerate free-entry generation overflow (e.g. `0000000000 65536 f`, a common
                    // writer bug in real-world PDFs) without aborting the rest of the xref table.
                    let Some(gen_val) = std::str::from_utf8(gen_digits)
                        .ok()
                        .and_then(|s| s.parse::<u32>().ok())
                    else {
                        chain_broken = true;
                        lex.pos = skip_to_next_line(pdf, entry_saved);
                        continue;
                    };
                    if let Some(obj_num) = first_obj.checked_add(i) {
                        if flag_tok == b"n" {
                            if let Ok(gen16) = u16::try_from(gen_val) {
                                classic_entries.push((
                                    obj_num,
                                    XRefEntry::InUse {
                                        offset: off_val,
                                        generation: gen16,
                                    },
                                ));
                            } else {
                                chain_broken = true;
                            }
                        } else if flag_tok == b"f" {
                            classic_entries.push((obj_num, XRefEntry::Free));
                        } else {
                            chain_broken = true;
                            lex.pos = skip_to_next_line(pdf, entry_saved);
                        }
                    }
                }
            }
            if !saw_trailer {
                chain_broken = true;
                current = None;
            }
            if let Some(stm_off) = xref_stm_offset {
                if stm_off >= pdf.len() {
                    chain_broken = true;
                } else if !visited.contains(&stm_off) {
                    if visited.len() >= MAX_XREF_CHAIN_DEPTH {
                        return Err(PdfError::InvalidPdf(format!(
                            "XRef revision chain exceeds {MAX_XREF_CHAIN_DEPTH} depth limit"
                        )));
                    }
                    visited.insert(stm_off);
                    let mut stm_lex = Lexer::new(pdf, stm_off);
                    stm_lex.skip_ws_and_comments();
                    let _num = stm_lex.read_object();
                    let _gen = stm_lex.read_object();
                    if stm_lex.read_keyword_bytes() == Some(b"obj") {
                        if let Some(stream_obj) = stm_lex.read_object() {
                            parse_xref_stream_entries(pdf, &stream_obj, xref)?;
                        } else {
                            chain_broken = true;
                        }
                    } else {
                        chain_broken = true;
                    }
                }
            }
            for (obj_num, entry) in classic_entries {
                insert_xref_entry_bounded(xref, obj_num, entry)?;
            }
        } else {
            // PDF 1.5+ Cross-Reference Stream (`N G obj << /Type /XRef ... >> stream ...`)
            if is_topmost {
                *uses_xref_stream = true;
                is_topmost = false;
            }
            let _num = lex.read_object();
            let _gen = lex.read_object();
            if lex.read_keyword_bytes() != Some(b"obj") {
                chain_broken = true;
                break;
            }
            let Some(stream_obj) = lex.read_object() else {
                chain_broken = true;
                break;
            };
            let Some(dict) = stream_obj.as_dict() else {
                chain_broken = true;
                break;
            };
            current = match dict.get("Prev") {
                None | Some(CosValue::Null) => None,
                Some(prev_val) => match prev_val.as_int().and_then(|n| usize::try_from(n).ok()) {
                    Some(prev_off) => Some(prev_off),
                    None => {
                        chain_broken = true;
                        None
                    }
                },
            };
            for (k, v) in dict {
                trailer.entry(k.clone()).or_insert_with(|| v.clone());
            }
            parse_xref_stream_entries(pdf, &stream_obj, xref)?;
        }
    }
    Ok(chain_broken)
}

fn parse_xref_stream_entries(
    pdf: &[u8],
    stream_obj: &CosValue,
    xref: &mut HashMap<u32, XRefEntry>,
) -> PdfResult<()> {
    let Some(dict) = stream_obj.as_dict() else {
        return Ok(());
    };
    let Some(w_arr) = dict.get("W").and_then(|v| v.as_array()) else {
        return Ok(());
    };
    if w_arr.len() < 3 {
        return Ok(());
    }
    let (Some(w0), Some(w1), Some(w2)) = (
        w_arr[0].as_int().and_then(|v| usize::try_from(v).ok()),
        w_arr[1].as_int().and_then(|v| usize::try_from(v).ok()),
        w_arr[2].as_int().and_then(|v| usize::try_from(v).ok()),
    ) else {
        return Ok(());
    };
    if w0 > 8 || w1 > 8 || w2 > 8 {
        return Ok(());
    }
    let Some(stride) = w0.checked_add(w1).and_then(|s| s.checked_add(w2)) else {
        return Ok(());
    };
    if stride == 0 {
        return Ok(());
    }

    let size = match dict.get("Size").and_then(|v| v.as_int()) {
        Some(v) if v < 0 => return Ok(()),
        Some(v) => v as u64,
        None => 0,
    };
    let index_pairs: Vec<(u32, u32)> = match dict.get("Index").and_then(|v| v.as_array()) {
        Some(arr) => {
            let mut pairs = Vec::with_capacity(arr.len() / 2);
            let mut total_entries: usize = 0;
            for chunk in arr.as_chunks::<2>().0 {
                let (Some(first), Some(count_i64)) = (
                    chunk[0].as_int().and_then(|v| u32::try_from(v).ok()),
                    chunk[1].as_int(),
                ) else {
                    return Ok(());
                };
                if count_i64 < 0 {
                    return Ok(());
                }
                let count_u64 = count_i64 as u64;
                if count_u64 > MAX_XREF_ENTRIES as u64 {
                    return Err(PdfError::InvalidPdf(format!(
                        "XRef stream exceeds {MAX_XREF_ENTRIES} entry limit"
                    )));
                }
                total_entries = total_entries
                    .checked_add(count_u64 as usize)
                    .ok_or_else(|| {
                        PdfError::InvalidPdf("XRef stream /Index entry count overflow".to_string())
                    })?;
                if total_entries > MAX_XREF_ENTRIES {
                    return Err(PdfError::InvalidPdf(format!(
                        "XRef stream exceeds {MAX_XREF_ENTRIES} entry limit"
                    )));
                }
                pairs.push((first, count_u64 as u32));
            }
            pairs
        }
        None => {
            if size > MAX_XREF_ENTRIES as u64 {
                return Err(PdfError::InvalidPdf(format!(
                    "XRef stream exceeds {MAX_XREF_ENTRIES} entry limit"
                )));
            }
            vec![(0, size as u32)]
        }
    };

    let raw = decode_stream_with_reader(None, pdf, stream_obj, false, MAX_XREF_STREAM_BYTES)?;

    let mut pos = 0usize;
    for (first, count) in index_pairs {
        for i in 0..count {
            let Some(end) = pos.checked_add(stride) else {
                return Ok(());
            };
            let Some(entry_slice) = raw.get(pos..end) else {
                return Ok(());
            };
            let Some(w0_slice) = entry_slice.get(..w0) else {
                return Ok(());
            };
            let Some(w1_end) = w0.checked_add(w1) else {
                return Ok(());
            };
            let Some(w1_slice) = entry_slice.get(w0..w1_end) else {
                return Ok(());
            };
            let Some(w2_slice) = entry_slice.get(w1_end..stride) else {
                return Ok(());
            };
            let entry_type = if w0 == 0 { 1 } else { read_be_uint(w0_slice) };
            let f2 = read_be_uint(w1_slice);
            let f3 = read_be_uint(w2_slice);
            pos = end;
            match entry_type {
                0 => {
                    if let Some(obj_num) = first.checked_add(i) {
                        insert_xref_entry_bounded(xref, obj_num, XRefEntry::Free)?;
                    }
                }
                1 => {
                    if let Some(obj_num) = first.checked_add(i) {
                        insert_xref_entry_bounded(
                            xref,
                            obj_num,
                            XRefEntry::InUse {
                                offset: f2 as usize,
                                generation: f3 as u16,
                            },
                        )?;
                    }
                }
                2 => {
                    if let Some(obj_num) = first.checked_add(i) {
                        insert_xref_entry_bounded(
                            xref,
                            obj_num,
                            XRefEntry::Compressed {
                                stream_obj_num: f2 as u32,
                                index_in_stream: f3 as usize,
                            },
                        )?;
                    }
                }
                _ => {}
            }
        }
    }
    Ok(())
}

fn read_obj_header_at(pdf: &[u8], offset: usize) -> Option<(u32, u16, usize)> {
    let mut pos = offset;
    let skip_ws_comments = |pos: &mut usize| {
        while *pos < pdf.len() {
            let b = pdf[*pos];
            if is_pdf_ws(b) {
                *pos += 1;
            } else if b == b'%' {
                while *pos < pdf.len() && !matches!(pdf[*pos], b'\n' | b'\r') {
                    *pos += 1;
                }
            } else {
                break;
            }
        }
    };
    let read_digits = |pos: &mut usize| -> Option<u64> {
        let start = *pos;
        let mut val = 0u64;
        while *pos < pdf.len() && pdf[*pos].is_ascii_digit() {
            val = val
                .checked_mul(10)?
                .checked_add(u64::from(pdf[*pos] - b'0'))?;
            *pos += 1;
        }
        if *pos == start {
            return None;
        }
        if *pos < pdf.len() && !is_pdf_ws(pdf[*pos]) && !is_pdf_delim(pdf[*pos]) {
            return None;
        }
        Some(val)
    };
    skip_ws_comments(&mut pos);
    let obj_num = u32::try_from(read_digits(&mut pos)?).ok()?;
    skip_ws_comments(&mut pos);
    let generation = u16::try_from(read_digits(&mut pos)?).ok()?;
    skip_ws_comments(&mut pos);
    if !pdf.get(pos..pos + 3).is_some_and(|s| s == b"obj") {
        return None;
    }
    let after = pos + 3;
    if after < pdf.len() && !is_pdf_ws(pdf[after]) && !is_pdf_delim(pdf[after]) {
        return None;
    }
    Some((obj_num, generation, after))
}

fn xref_inuse_points_to_obj(pdf: &[u8], obj_num: u32, offset: usize, generation: u16) -> bool {
    if offset >= pdf.len() {
        return false;
    }
    matches!(
        read_obj_header_at(pdf, offset),
        Some((n, g, _)) if n == obj_num && g == generation
    )
}

fn insert_heuristic_xref(
    target: &mut HashMap<u32, XRefEntry>,
    obj_num: u32,
    entry: XRefEntry,
) -> PdfResult<()> {
    let cur_len = target.len();
    match target.entry(obj_num) {
        std::collections::hash_map::Entry::Occupied(mut slot) => {
            slot.insert(entry);
        }
        std::collections::hash_map::Entry::Vacant(slot) => {
            if cur_len >= MAX_XREF_ENTRIES {
                return Err(PdfError::InvalidPdf(format!(
                    "Heuristic object scan exceeds {MAX_XREF_ENTRIES} entry limit"
                )));
            }
            slot.insert(entry);
        }
    }
    Ok(())
}

fn scan_indirect_objects_heuristic(
    pdf: &[u8],
    xref: &mut HashMap<u32, XRefEntry>,
    trailer: &mut BTreeMap<String, CosValue>,
    fill_missing_only: bool,
) -> PdfResult<()> {
    let mut recovered_xref: HashMap<u32, XRefEntry> = if fill_missing_only {
        HashMap::with_capacity(xref.len())
    } else {
        HashMap::new()
    };
    let mut recovered_root: Option<CosValue> = None;
    let mut i = 0usize;
    while i < pdf.len() {
        if pdf[i].is_ascii_digit()
            && (i == 0 || is_pdf_ws(pdf[i - 1]))
            && let Some((obj_num, generation, after_obj)) = read_obj_header_at(pdf, i)
            && obj_num > 0
        {
            let mut lex = Lexer::new(pdf, after_obj);
            let entry = XRefEntry::InUse {
                offset: i,
                generation,
            };
            if fill_missing_only {
                insert_heuristic_xref(&mut recovered_xref, obj_num, entry)?;
            } else {
                insert_heuristic_xref(xref, obj_num, entry)?;
            }
            if let Some(CosValue::Dict(d)) = lex.read_object()
                && d.get("Type").and_then(|v| v.as_name()) == Some("Catalog")
            {
                let root_ref = CosValue::Ref(obj_num, generation);
                if fill_missing_only {
                    recovered_root = Some(root_ref);
                } else {
                    trailer.insert("Root".to_string(), root_ref);
                }
            }
            i = lex.pos;
            continue;
        }
        i += 1;
    }
    if fill_missing_only {
        for (obj_num, entry) in recovered_xref {
            let replace_corrupt = match xref.get(&obj_num) {
                None => false,
                Some(XRefEntry::InUse { offset, generation }) => {
                    !xref_inuse_points_to_obj(pdf, obj_num, *offset, *generation)
                }
                Some(XRefEntry::Free | XRefEntry::Compressed { .. }) => false,
            };
            if replace_corrupt {
                xref.insert(obj_num, entry);
            } else {
                insert_xref_entry_bounded(xref, obj_num, entry)?;
            }
        }
        let root_ok = match trailer.get("Root") {
            Some(CosValue::Ref(obj_num, _)) => matches!(
                xref.get(obj_num),
                Some(XRefEntry::InUse { .. } | XRefEntry::Compressed { .. })
            ),
            Some(CosValue::Dict(_)) => true,
            _ => false,
        };
        if !root_ok && let Some(root_ref) = recovered_root {
            trailer.insert("Root".to_string(), root_ref);
        }
    }
    Ok(())
}

fn read_be_uint(bytes: &[u8]) -> u64 {
    let mut v = 0u64;
    for &b in bytes {
        v = (v << 8) | (b as u64);
    }
    v
}

pub(crate) fn is_pdf_ws(b: u8) -> bool {
    matches!(b, 0x00 | b'\t' | b'\n' | 0x0C | b'\r' | b' ')
}

pub(crate) fn is_pdf_delim(b: u8) -> bool {
    matches!(
        b,
        b'(' | b')' | b'<' | b'>' | b'[' | b']' | b'{' | b'}' | b'/' | b'%'
    )
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

#[cfg(test)]
fn decode_ascii85(input: &[u8]) -> PdfResult<Vec<u8>> {
    decode_ascii85_with_limit(input, MAX_FLATE_OUTPUT_BYTES)
}

fn decode_ascii85_with_limit(input: &[u8], max_output_bytes: usize) -> PdfResult<Vec<u8>> {
    let invalid = || PdfError::InvalidPdf("Invalid ASCII85 stream".into());
    let limit_err = || {
        PdfError::InvalidPdf(format!(
            "ASCII85 stream exceeds {max_output_bytes} byte limit"
        ))
    };
    let mut out = Vec::with_capacity(input.len().min(max_output_bytes));
    let mut digits = 0;
    let mut value = 0u64;
    let mut bytes = input
        .iter()
        .copied()
        .filter(|b| !matches!(b, 0 | 9 | 10 | 12 | 13 | 32));
    while let Some(b) = bytes.next() {
        match b {
            b'z' if digits == 0 => {
                if out.len().saturating_add(4) > max_output_bytes {
                    return Err(limit_err());
                }
                out.extend_from_slice(&[0; 4]);
            }
            b'!'..=b'u' => {
                value = value * 85 + u64::from(b - b'!');
                digits += 1;
                if digits == 5 {
                    let word = u32::try_from(value).map_err(|_| invalid())?;
                    if out.len().saturating_add(4) > max_output_bytes {
                        return Err(limit_err());
                    }
                    out.extend_from_slice(&word.to_be_bytes());
                    digits = 0;
                    value = 0;
                }
            }
            b'~' if bytes.next() == Some(b'>') => {
                if digits == 1 {
                    return Err(invalid());
                }
                if digits > 0 {
                    for _ in digits..5 {
                        value = value * 85 + 84;
                    }
                    let word = u32::try_from(value).map_err(|_| invalid())?;
                    let extra = digits - 1;
                    if out.len().saturating_add(extra) > max_output_bytes {
                        return Err(limit_err());
                    }
                    out.extend_from_slice(&word.to_be_bytes()[..extra]);
                }
                return Ok(out);
            }
            _ => return Err(invalid()),
        }
    }
    Err(invalid())
}

#[cfg(test)]
mod ascii85_tests {
    use super::decode_ascii85;

    #[test]
    fn decodes_zero_groups_whitespace_and_final_partial_groups() {
        assert_eq!(
            decode_ascii85(b"z 87cURD]j7BEbo80~>").unwrap(),
            b"\0\0\0\0Hello world!"
        );
        assert_eq!(decode_ascii85(b"87cURDZ~>").unwrap(), b"Hello");
        assert!(decode_ascii85(b"!z~>").is_err());
        assert!(decode_ascii85(b"uuuuu~>").is_err());
        assert!(decode_ascii85(b"!~>").is_err());
    }
}

fn decode_ascii_hex_into(input: &[u8], out: &mut Vec<u8>) {
    let mut pending_hi: Option<u8> = None;
    for &b in input {
        if b == b'>' {
            break;
        }
        if let Some(v) = hex_val(b) {
            if let Some(hi) = pending_hi.take() {
                out.push((hi << 4) | v);
            } else {
                pending_hi = Some(v);
            }
        }
    }
    if let Some(hi) = pending_hi {
        out.push(hi << 4);
    }
}

pub(crate) fn decode_ascii_hex(input: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(input.len().div_ceil(2));
    decode_ascii_hex_into(input, &mut out);
    out
}

fn decode_ascii_hex_with_limit(input: &[u8], max_output_bytes: usize) -> PdfResult<Vec<u8>> {
    let mut out = Vec::with_capacity((input.len().div_ceil(2)).min(max_output_bytes));
    let mut pending_hi: Option<u8> = None;
    for &b in input {
        if b == b'>' {
            break;
        }
        if let Some(v) = hex_val(b) {
            if let Some(hi) = pending_hi.take() {
                if out.len() >= max_output_bytes {
                    return Err(PdfError::InvalidPdf(format!(
                        "ASCIIHex stream exceeds {max_output_bytes} byte limit"
                    )));
                }
                out.push((hi << 4) | v);
            } else {
                pending_hi = Some(v);
            }
        }
    }
    if let Some(hi) = pending_hi {
        if out.len() >= max_output_bytes {
            return Err(PdfError::InvalidPdf(format!(
                "ASCIIHex stream exceeds {max_output_bytes} byte limit"
            )));
        }
        out.push(hi << 4);
    }
    Ok(out)
}

/// Fault-tolerant PDF `/FlateDecode` decompressor matching PDFium/MuPDF behavior:
/// - Handles standard zlib streams (`Z_FINISH` + Adler-32 trailer)
/// - Handles `Z_SYNC_FLUSH`-terminated streams ending in `00 00 FF FF` without a final
///   `BFINAL` block or Adler-32 checksum (used by incremental XRef and annotation AP streams)
/// - Handles leading stream whitespace and raw-deflate fallback when the zlib header is absent
#[cfg(test)]
pub(crate) fn inflate_flate_stream(input: &[u8]) -> PdfResult<Vec<u8>> {
    inflate_flate_stream_with_policy(input, false, MAX_FLATE_OUTPUT_BYTES)
}

fn inflate_flate_stream_with_policy(
    input: &[u8],
    require_decoded: bool,
    max_output_bytes: usize,
) -> PdfResult<Vec<u8>> {
    if input.is_empty() {
        // An empty FlateDecode content stream is treated as empty content (matching PDFium/MuPDF).
        return Ok(Vec::new());
    }
    let initial = inflate_with_header_mode(input, true, require_decoded, max_output_bytes);
    if let Ok(out) = initial {
        return Ok(out);
    }
    let trimmed_start = input
        .iter()
        .position(|&b| !matches!(b, b' ' | b'\t' | b'\r' | b'\n'))
        .unwrap_or(input.len());
    let trimmed = &input[trimmed_start..];
    if trimmed_start > 0
        && let Ok(out) = inflate_with_header_mode(trimmed, true, require_decoded, max_output_bytes)
    {
        return Ok(out);
    }
    if require_decoded
        && trimmed.get(..2).is_some_and(|header| {
            header[0] & 15 == 8
                && header[0] >> 4 <= 7
                && u16::from_be_bytes([header[0], header[1]]) % 31 == 0
        })
    {
        return Err(PdfError::InvalidPdf(
            "Incomplete or corrupt FlateDecode content stream".into(),
        ));
    }
    inflate_with_header_mode(trimmed, false, require_decoded, max_output_bytes)
        .map_err(|e| PdfError::InvalidPdf(format!("FlateDecode failed: {e}")))
}

const MAX_FLATE_OUTPUT_BYTES: usize = 128 * 1024 * 1024;
const MAX_OBJ_STM_DECODED_BYTES: usize = 16 * 1024 * 1024;
const MAX_OBJ_STM_INITIAL_OFFSETS_CAP: usize = 1024;
const MAX_OBJ_STM_ENTRIES: usize = 65_536;
const MAX_OBJ_STM_CACHE_BYTES: usize = 32 * 1024 * 1024;
const MAX_OBJ_STM_CACHE_ENTRIES: usize = 32;
pub(crate) const MAX_PAGE_CONTENT_BYTES: usize = 64 * 1024 * 1024;
const MAX_PAGE_CONTENT_STREAMS: usize = 1024;

thread_local! {
    static FLATE_DECOMPRESSOR: RefCell<Decompress> = RefCell::new(Decompress::new(true));
}

fn inflate_with_header_mode(
    input: &[u8],
    zlib_header: bool,
    require_decoded: bool,
    max_output_bytes: usize,
) -> Result<Vec<u8>, String> {
    FLATE_DECOMPRESSOR.with(|cell| {
        let mut dec = cell.borrow_mut();
        dec.reset(zlib_header);
        let cap_limit = max_output_bytes.saturating_add(1);
        let init_cap = input
            .len()
            .saturating_mul(4)
            .clamp(256, 4 * 1024 * 1024)
            .min(cap_limit);
        let mut out = Vec::with_capacity(init_cap);
        loop {
            if out.len() > max_output_bytes {
                return Err(format!(
                    "flate stream exceeds {max_output_bytes} byte limit"
                ));
            }
            if out.capacity() - out.len() < 4096 {
                let remaining_cap = cap_limit.saturating_sub(out.len());
                if remaining_cap == 0 {
                    return Err(format!(
                        "flate stream exceeds {max_output_bytes} byte limit"
                    ));
                }
                let grow = out.capacity().max(4096).min(remaining_cap);
                if out.capacity() - out.len() < grow {
                    out.reserve_exact(grow);
                }
            }
            let prev_in = dec.total_in() as usize;
            let prev_out = dec.total_out() as usize;
            let remaining = if prev_in <= input.len() {
                &input[prev_in..]
            } else {
                &[]
            };
            let flush = if remaining.is_empty() {
                FlushDecompress::Sync
            } else {
                FlushDecompress::None
            };
            match dec.decompress_vec(remaining, &mut out, flush) {
                Ok(Status::StreamEnd) => {
                    if out.len() > max_output_bytes {
                        return Err(format!(
                            "flate stream exceeds {max_output_bytes} byte limit"
                        ));
                    }
                    return Ok(out);
                }
                Ok(Status::Ok) | Ok(Status::BufError) => {
                    if out.len() > max_output_bytes {
                        return Err(format!(
                            "flate stream exceeds {max_output_bytes} byte limit"
                        ));
                    }
                    let new_in = dec.total_in() as usize;
                    let new_out = dec.total_out() as usize;
                    if new_in == prev_in && new_out == prev_out {
                        if (!require_decoded && (!out.is_empty() || new_in == input.len()))
                            || (new_in == input.len() && input.ends_with(&[0, 0, 255, 255]))
                        {
                            return Ok(out);
                        }
                        return Err("truncated flate stream".to_string());
                    }
                }
                Err(e) => {
                    if !require_decoded && !out.is_empty() && out.len() <= max_output_bytes {
                        return Ok(out);
                    }
                    return Err(e.to_string());
                }
            }
        }
    })
}

fn decode_stream_with_reader(
    reader: Option<&PdfDocumentReader>,
    pdf: &[u8],
    val: &CosValue,
    require_decoded: bool,
    max_output_bytes: usize,
) -> PdfResult<Vec<u8>> {
    let resolve_opt = |v: &CosValue| -> Option<CosValue> {
        match reader {
            Some(r) => r.resolve(pdf, v),
            None => Some(v.clone()),
        }
    };
    let (dict, (start, end)) = match val {
        CosValue::Stream { dict, data_range } => (dict, *data_range),
        _ => return Err(PdfError::InvalidPdf("Expected stream object".to_string())),
    };
    if start > end || end > pdf.len() {
        return Err(PdfError::InvalidPdf(
            "Stream range out of bounds".to_string(),
        ));
    }

    let invalid_filter = || PdfError::InvalidPdf("Invalid stream /Filter entry".into());
    let filters: Vec<String> = match dict.get("Filter") {
        None => Vec::new(),
        Some(raw) => match resolve_opt(raw) {
            Some(CosValue::Null) => Vec::new(),
            Some(CosValue::Name(name)) => vec![name],
            Some(CosValue::Array(arr)) => arr
                .iter()
                .map(|v| {
                    resolve_opt(v)
                        .and_then(|r| r.as_name().map(str::to_string))
                        .ok_or_else(invalid_filter)
                })
                .collect::<PdfResult<_>>()?,
            _ => return Err(invalid_filter()),
        },
    };

    if filters.is_empty() && (end - start) > max_output_bytes {
        return Err(PdfError::InvalidPdf(format!(
            "Stream exceeds {max_output_bytes} byte limit"
        )));
    }

    let mut data: Cow<'_, [u8]> = Cow::Borrowed(&pdf[start..end]);

    if let Some(r) = reader
        && let Some(ref dec) = r.decryptor
    {
        let stream_type = dict.get("Type").and_then(|v| v.as_name());
        let skip_decrypt = stream_type == Some("XRef")
            || (stream_type == Some("Metadata") && !dec.encrypt_metadata());
        if !skip_decrypt {
            let owner = r
                .stream_owners
                .read()
                .unwrap_or_else(|e| e.into_inner())
                .get(&(start, end))
                .copied();
            if let Some((obj_num, generation)) = owner
                && Some(obj_num) != dec.encrypt_obj_num()
            {
                let crypt_override: Option<String> =
                    if filters.first().map(String::as_str) == Some("Crypt") {
                        let parms = dict.get("DecodeParms").and_then(|raw| {
                            let resolved = r.resolve(pdf, raw)?;
                            match resolved {
                                CosValue::Array(arr) => arr
                                    .first()
                                    .and_then(|v| r.resolve(pdf, v))
                                    .and_then(|v| v.into_dict()),
                                CosValue::Dict(d) => Some(d),
                                _ => None,
                            }
                        });
                        Some(
                            parms
                                .as_ref()
                                .and_then(|d| d.get("Name"))
                                .and_then(|v| v.as_name())
                                .unwrap_or("Identity")
                                .to_string(),
                        )
                    } else {
                        None
                    };
                data = dec.decrypt_stream(
                    &pdf[start..end],
                    obj_num,
                    generation,
                    crypt_override.as_deref(),
                )?;
            }
        }
    }

    for (index, filter) in filters.iter().enumerate() {
        match filter.as_str() {
            "Crypt" => {
                // Already applied before decompression above (ISO 32000-1 §7.4.10).
            }
            "FlateDecode" | "Fl" => {
                let out =
                    inflate_flate_stream_with_policy(&data, require_decoded, max_output_bytes)?;
                data = Cow::Owned(apply_decode_parms(
                    pdf,
                    reader,
                    dict,
                    index,
                    out,
                    require_decoded,
                )?);
            }
            "ASCII85Decode" | "A85" => {
                data = Cow::Owned(decode_ascii85_with_limit(&data, max_output_bytes)?);
            }
            "ASCIIHexDecode" | "AHx" => {
                data = Cow::Owned(decode_ascii_hex_with_limit(&data, max_output_bytes)?);
            }
            _ if require_decoded => {
                return Err(PdfError::Unsupported(format!(
                    "PDF content stream filter {filter} is unsupported for editing"
                )));
            }
            _ => {
                // Preserve raw payload for unsupported codecs (e.g., DCTDecode image bytes)
            }
        }
        if data.len() > max_output_bytes {
            return Err(PdfError::InvalidPdf(format!(
                "Decoded stream exceeds {max_output_bytes} byte limit"
            )));
        }
    }
    Ok(data.into_owned())
}

fn apply_decode_parms(
    pdf: &[u8],
    reader: Option<&PdfDocumentReader>,
    dict: &BTreeMap<String, CosValue>,
    filter_index: usize,
    data: Vec<u8>,
    require_decoded: bool,
) -> PdfResult<Vec<u8>> {
    let Some(raw_parms) = dict.get("DecodeParms") else {
        return Ok(data);
    };
    let resolve_opt = |v: &CosValue| -> Option<CosValue> {
        match reader {
            Some(r) => r.resolve(pdf, v),
            None => Some(v.clone()),
        }
    };
    let parms = match resolve_opt(raw_parms) {
        Some(CosValue::Array(arr)) => match arr.get(filter_index) {
            Some(entry) => resolve_opt(entry),
            None => return Ok(data),
        },
        other => other,
    };
    let parms_val = match parms {
        Some(CosValue::Dict(d)) => d,
        Some(CosValue::Null) => return Ok(data),
        _ if require_decoded => {
            return Err(PdfError::InvalidPdf(
                "Invalid stream /DecodeParms entry".into(),
            ));
        }
        _ => return Ok(data),
    };
    let predictor = parms_val
        .get("Predictor")
        .and_then(|v| v.as_int())
        .unwrap_or(1);
    if predictor == 1 {
        return Ok(data);
    }
    if !(10..=15).contains(&predictor) {
        return if require_decoded {
            Err(PdfError::Unsupported(format!(
                "PDF content stream predictor {predictor} is unsupported for editing"
            )))
        } else {
            Ok(data)
        };
    }
    let columns = parms_val
        .get("Columns")
        .and_then(|v| v.as_int())
        .unwrap_or(1)
        .max(1) as usize;
    let colors = parms_val
        .get("Colors")
        .and_then(|v| v.as_int())
        .unwrap_or(1)
        .max(1) as usize;
    let bpc = parms_val
        .get("BitsPerComponent")
        .and_then(|v| v.as_int())
        .unwrap_or(8)
        .max(1) as usize;
    let Some(pixel_bits) = colors.checked_mul(bpc) else {
        return Err(PdfError::InvalidPdf(
            "Invalid FlateDecode pixel size".into(),
        ));
    };
    let Some(row_bits) = columns.checked_mul(pixel_bits) else {
        return Err(PdfError::InvalidPdf("Invalid FlateDecode row size".into()));
    };
    let bpp = pixel_bits.div_ceil(8);
    let row_bytes = row_bits.div_ceil(8);
    let stride = row_bytes + 1;
    if require_decoded
        && (!data.len().is_multiple_of(stride) || data.chunks(stride).any(|row| row[0] > 4))
    {
        return Err(PdfError::InvalidPdf(
            "Invalid PNG predictor row in content stream".into(),
        ));
    }
    if data.len() < stride {
        return Ok(data);
    }

    let mut out = Vec::with_capacity((data.len() / stride) * row_bytes);
    let mut prev_row = vec![0u8; row_bytes];
    let mut cur_row = vec![0u8; row_bytes];

    for chunk in data.chunks_exact(stride) {
        let filter_type = chunk[0];
        let src = &chunk[1..];
        for i in 0..row_bytes {
            let left = if i >= bpp { cur_row[i - bpp] } else { 0 };
            let up = prev_row[i];
            let up_left = if i >= bpp { prev_row[i - bpp] } else { 0 };
            cur_row[i] = match filter_type {
                0 => src[i],
                1 => src[i].wrapping_add(left),
                2 => src[i].wrapping_add(up),
                3 => src[i].wrapping_add(((left as u16 + up as u16) / 2) as u8),
                4 => src[i].wrapping_add(paeth_predictor(left, up, up_left)),
                _ => src[i],
            };
        }
        out.extend_from_slice(&cur_row);
        prev_row.copy_from_slice(&cur_row);
    }
    Ok(out)
}

fn paeth_predictor(a: u8, b: u8, c: u8) -> u8 {
    let a = a as i32;
    let b = b as i32;
    let c = c as i32;
    let p = a + b - c;
    let pa = (p - a).abs();
    let pb = (p - b).abs();
    let pc = (p - c).abs();
    if pa <= pb && pa <= pc {
        a as u8
    } else if pb <= pc {
        b as u8
    } else {
        c as u8
    }
}

fn find_subslice(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    haystack.windows(needle.len()).position(|w| w == needle)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    use crate::{ByteSource, PdfSession};

    struct VecByteSource(Vec<u8>);

    impl ByteSource for VecByteSource {
        fn as_slice(&self) -> &[u8] {
            &self.0
        }

        fn len(&self) -> usize {
            self.0.len()
        }
    }

    /// Builds a multi-page tagged PDF exercising `/RoleMap`, nested block tags,
    /// inline wrapper tags, `/MCR` dictionaries, and duplicate MCID precedence.
    fn build_tagged_multipage_pdf(num_pages: usize) -> Vec<u8> {
        let mut objects: Vec<(u32, String)> = Vec::new();
        let catalog_obj = 1u32;
        let pages_obj = 2u32;
        let font_obj = 3u32;
        let struct_root_obj = 4u32;
        let role_map_obj = 5u32;
        let doc_elem_obj = 6u32;

        let mut next_obj = 7u32;
        let mut page_objs = Vec::with_capacity(num_pages);
        let mut doc_kids = Vec::with_capacity(num_pages);

        for p in 0..num_pages {
            let page_obj = next_obj;
            next_obj += 1;
            let content_obj = next_obj;
            next_obj += 1;
            page_objs.push(page_obj);

            let stream = format!(
                "/CustomHeading << /MCID 0 >> BDC BT /F1 14 Tf 72 720 Td (Heading Page {p}) Tj ET EMC\n\
                 /BodyText << /MCID 1 >> BDC BT /F1 12 Tf 72 690 Td (Body Page {p}) Tj ET EMC\n\
                 /LBody << /MCID 2 >> BDC BT /F1 12 Tf 72 660 Td (List Item {p}) Tj ET EMC\n"
            );
            objects.push((
                content_obj,
                format!(
                    "<< /Length {} >>\nstream\n{}endstream",
                    stream.len(),
                    stream
                ),
            ));
            objects.push((
                page_obj,
                format!(
                    "<< /Type /Page /Parent {pages_obj} 0 R /MediaBox [0 0 612 792] \
                     /Resources << /Font << /F1 {font_obj} 0 R >> >> /Contents {content_obj} 0 R >>"
                ),
            ));

            // Structure subtree for page `p`:
            // /Sect (wrapper) -> [
            //   /CustomHeading (RoleMap -> H1, /Pg page_obj, /K 0),
            //   /BodyText (RoleMap -> P, /K [ /CustomInline (RoleMap -> Span, /K << /Type /MCR /Pg page_obj /MCID 1 >>),
            //                                 << /Type /MCR /Pg page_obj /MCID 0 >> (duplicate MCID 0, must NOT overwrite H1) ]),
            //   /LI (nested block) -> /LBody (/Pg page_obj, /K 2)
            // ]
            let sect_obj = next_obj;
            next_obj += 1;
            let heading_obj = next_obj;
            next_obj += 1;
            let body_obj = next_obj;
            next_obj += 1;
            let inline_obj = next_obj;
            next_obj += 1;
            let li_obj = next_obj;
            next_obj += 1;
            let lbody_obj = next_obj;
            next_obj += 1;

            objects.push((
                heading_obj,
                format!(
                    "<< /Type /StructElem /S /CustomHeading /P {sect_obj} 0 R /Pg {page_obj} 0 R /K 0 >>"
                ),
            ));
            objects.push((
                inline_obj,
                format!(
                    "<< /Type /StructElem /S /CustomInline /P {body_obj} 0 R \
                     /K << /Type /MCR /Pg {page_obj} 0 R /MCID 1 >> >>"
                ),
            ));
            objects.push((
                body_obj,
                format!(
                    "<< /Type /StructElem /S /BodyText /P {sect_obj} 0 R \
                     /K [ {inline_obj} 0 R << /Type /MCR /Pg {page_obj} 0 R /MCID 0 >> ] >>"
                ),
            ));
            objects.push((
                lbody_obj,
                format!(
                    "<< /Type /StructElem /S /LBody /P {li_obj} 0 R /Pg {page_obj} 0 R /K 2 >>"
                ),
            ));
            objects.push((
                li_obj,
                format!("<< /Type /StructElem /S /LI /P {sect_obj} 0 R /K {lbody_obj} 0 R >>"),
            ));
            objects.push((
                sect_obj,
                format!(
                    "<< /Type /StructElem /S /Sect /P {doc_elem_obj} 0 R \
                     /K [ {heading_obj} 0 R {body_obj} 0 R {li_obj} 0 R ] >>"
                ),
            ));

            doc_kids.push(format!("{sect_obj} 0 R"));
        }

        let kids_str = page_objs
            .iter()
            .map(|n| format!("{n} 0 R"))
            .collect::<Vec<_>>()
            .join(" ");
        objects.push((
            catalog_obj,
            format!(
                "<< /Type /Catalog /Pages {pages_obj} 0 R /StructTreeRoot {struct_root_obj} 0 R >>"
            ),
        ));
        objects.push((
            pages_obj,
            format!("<< /Type /Pages /Kids [ {kids_str} ] /Count {num_pages} >>"),
        ));
        objects.push((
            font_obj,
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_string(),
        ));
        objects.push((
            role_map_obj,
            "<< /CustomHeading /H1 /BodyText /P /CustomInline /Span >>".to_string(),
        ));
        objects.push((
            doc_elem_obj,
            format!(
                "<< /Type /StructElem /S /Document /P {struct_root_obj} 0 R /K [ {} ] >>",
                doc_kids.join(" ")
            ),
        ));
        objects.push((
            struct_root_obj,
            format!(
                "<< /Type /StructTreeRoot /RoleMap {role_map_obj} 0 R /K {doc_elem_obj} 0 R >>"
            ),
        ));

        crate::test_pdf_builder::build_pdf_with_options(
            objects
                .into_iter()
                .map(|(n, b)| (n, b.into_bytes()))
                .collect(),
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                root_obj: catalog_obj,
                ..Default::default()
            },
        )
    }

    fn build_untagged_multipage_pdf(num_pages: usize) -> Vec<u8> {
        let mut objects: Vec<(u32, String)> = Vec::new();
        let catalog_obj = 1u32;
        let pages_obj = 2u32;
        let font_obj = 3u32;
        let mut next_obj = 4u32;
        let mut page_objs = Vec::with_capacity(num_pages);

        for p in 0..num_pages {
            let page_obj = next_obj;
            next_obj += 1;
            let content_obj = next_obj;
            next_obj += 1;
            page_objs.push(page_obj);

            let stream = format!("BT /F1 12 Tf 72 720 Td (Untagged Page {p}) Tj ET\n");
            objects.push((
                content_obj,
                format!(
                    "<< /Length {} >>\nstream\n{}endstream",
                    stream.len(),
                    stream
                ),
            ));
            objects.push((
                page_obj,
                format!(
                    "<< /Type /Page /Parent {pages_obj} 0 R /MediaBox [0 0 612 792] \
                     /Resources << /Font << /F1 {font_obj} 0 R >> >> /Contents {content_obj} 0 R >>"
                ),
            ));
        }

        let kids_str = page_objs
            .iter()
            .map(|n| format!("{n} 0 R"))
            .collect::<Vec<_>>()
            .join(" ");
        objects.push((
            catalog_obj,
            format!("<< /Type /Catalog /Pages {pages_obj} 0 R >>"),
        ));
        objects.push((
            pages_obj,
            format!("<< /Type /Pages /Kids [ {kids_str} ] /Count {num_pages} >>"),
        ));
        objects.push((
            font_obj,
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_string(),
        ));
        crate::test_pdf_builder::build_pdf_with_options(
            objects
                .into_iter()
                .map(|(n, b)| (n, b.into_bytes()))
                .collect(),
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                root_obj: catalog_obj,
                ..Default::default()
            },
        )
    }

    #[test]
    fn reader_remains_send_and_sync() {
        fn assert_send_sync<T: Send + Sync>() {}
        assert_send_sync::<PdfDocumentReader>();
    }

    #[test]
    fn cached_struct_tree_preserves_role_map_nested_blocks_mcr_and_precedence() {
        let num_pages = 4;
        let bytes = build_tagged_multipage_pdf(num_pages);
        let reader = PdfDocumentReader::parse(&bytes).expect("parse tagged PDF");

        // Block numbering pre-order:
        // Document (current_block_id == 0 -> id 1, tag "Document")
        // For each page p (0..4):
        //   Sect (non-block, inherits id/tag)
        //   CustomHeading -> H1 (block -> id = 2 + 4*p)
        //   BodyText -> P (block -> id = 3 + 4*p)
        //     CustomInline -> Span (non-block, inherits P & id 3 + 4*p) -> MCR MCID 1
        //     MCR MCID 0 (duplicate of MCID 0 -> ignored by or_insert_with)
        //   LI (block -> id = 4 + 4*p)
        //     LBody (block -> id = 5 + 4*p) -> MCID 2
        for p in 0..num_pages {
            let borrowed = reader
                .page_mcid_structure_map_ref(&bytes, p)
                .expect("page should have structure hints");
            assert_eq!(borrowed.len(), 3);

            assert_eq!(
                borrowed.get(&0),
                Some(&McidStructHint {
                    block_elem_id: 2 + 4 * p,
                    tag: "H1".to_string(),
                }),
                "page {p} MCID 0 should keep first H1 hint via or_insert_with"
            );
            assert_eq!(
                borrowed.get(&1),
                Some(&McidStructHint {
                    block_elem_id: 3 + 4 * p,
                    tag: "P".to_string(),
                }),
                "page {p} MCID 1 should inherit BodyText->P through CustomInline->Span /MCR"
            );
            assert_eq!(
                borrowed.get(&2),
                Some(&McidStructHint {
                    block_elem_id: 5 + 4 * p,
                    tag: "LBody".to_string(),
                }),
                "page {p} MCID 2 should resolve nested LI -> LBody block id"
            );
        }

        // Out-of-bounds page index returns None.
        assert!(
            reader
                .page_mcid_structure_map_ref(&bytes, num_pages)
                .is_none()
        );
    }

    #[test]
    fn multipage_tagged_pdf_walks_struct_tree_only_once_across_pages_and_forks() {
        let num_pages = 6;
        let bytes = build_tagged_multipage_pdf(num_pages);

        // 1. Direct reader lookups walk /StructTreeRoot at most once.
        let reader = PdfDocumentReader::parse(&bytes).expect("parse tagged PDF");
        assert_eq!(
            reader.struct_tree_walk_count(),
            0,
            "PdfDocumentReader::parse must not walk /StructTreeRoot eagerly"
        );
        // Out-of-bounds lookup before first valid lookup should not walk either.
        assert!(
            reader
                .page_mcid_structure_map_ref(&bytes, num_pages + 5)
                .is_none()
        );
        assert_eq!(reader.struct_tree_walk_count(), 0);

        for p in 0..num_pages {
            let map = reader
                .page_mcid_structure_map_ref(&bytes, p)
                .expect("page should have structure hints");
            assert_eq!(map.len(), 3);
        }
        assert_eq!(
            reader.struct_tree_walk_count(),
            1,
            "lookup across all pages must traverse /StructTreeRoot exactly once"
        );

        // 2. Full PdfSession parsing and forked edit sessions share the cached index.
        let source: Arc<dyn ByteSource> = Arc::new(VecByteSource(bytes));
        let mut session = PdfSession::open(source, None).expect("open session");
        assert_eq!(session.reader().struct_tree_walk_count(), 0);

        // Parse page 0 in the original session, then fork and parse all remaining pages in the fork.
        let page0_text = session.extract_page_text(0).expect("extract page 0");
        assert!(page0_text.contains("Heading Page 0"));
        assert_eq!(session.reader().struct_tree_walk_count(), 1);

        let mut forked = session.fork_for_edit();
        assert!(Arc::ptr_eq(session.reader(), forked.reader()));

        let all_pages = forked.extract_all_text().expect("extract all pages");
        assert_eq!(all_pages.len(), num_pages);
        for (p, text) in all_pages.iter().enumerate() {
            assert!(text.contains(&format!("Heading Page {p}")));
            assert!(text.contains(&format!("Body Page {p}")));
            assert!(text.contains(&format!("List Item {p}")));
        }
        assert_eq!(
            forked.reader().struct_tree_walk_count(),
            1,
            "parsing all pages across session and fork must trigger only one structure-tree walk"
        );
    }

    #[test]
    fn untagged_pdf_caches_empty_struct_index_after_single_check() {
        let num_pages = 4;
        let bytes = build_untagged_multipage_pdf(num_pages);
        let reader = PdfDocumentReader::parse(&bytes).expect("parse untagged PDF");
        assert_eq!(reader.struct_tree_walk_count(), 0);

        for p in 0..num_pages {
            assert!(reader.page_mcid_structure_map_ref(&bytes, p).is_none());
        }
        assert_eq!(
            reader.struct_tree_walk_count(),
            1,
            "untagged PDF should check /StructTreeRoot once and cache empty index"
        );
    }

    fn build_parent_tree_tagged_multipage_pdf(
        num_pages: usize,
        break_p_link_on_page: Option<usize>,
        omit_parent_tree: bool,
        omit_page0_mcids_in_stream: bool,
    ) -> Vec<u8> {
        let mut objects: Vec<(u32, String)> = Vec::new();
        let catalog_obj = 1u32;
        let pages_obj = 2u32;
        let font_obj = 3u32;
        let struct_root_obj = 4u32;
        let role_map_obj = 5u32;
        let doc_elem_obj = 6u32;
        let parent_tree_obj = 7u32;
        let mut next_obj = 8u32;

        let mut page_objs = Vec::with_capacity(num_pages);
        let mut doc_kids = Vec::with_capacity(num_pages);
        let mut parent_tree_kids = Vec::with_capacity(num_pages);

        for p in 0..num_pages {
            let page_obj = next_obj;
            next_obj += 1;
            let content_obj = next_obj;
            next_obj += 1;
            let sect_obj = next_obj;
            next_obj += 1;
            let heading_obj = next_obj;
            next_obj += 1;
            let body_obj = next_obj;
            next_obj += 1;
            let inline_obj = next_obj;
            next_obj += 1;
            let li_obj = next_obj;
            next_obj += 1;
            let lbody_obj = next_obj;
            next_obj += 1;
            let mcid_arr_obj = next_obj;
            next_obj += 1;
            let pt_leaf_obj = next_obj;
            next_obj += 1;

            page_objs.push(page_obj);

            let stream = if p == 0 && omit_page0_mcids_in_stream {
                "BT /F1 12 Tf 72 720 Td (Untagged Stream Page 0) Tj ET\n".to_string()
            } else {
                format!(
                    "/CustomHeading << /MCID 0 >> BDC BT /F1 14 Tf 72 740 Td (Heading Page {p}) Tj ET EMC\n\
                     /CustomInline << /MCID 1 >> BDC BT /F1 11 Tf 72 700 Td (Body Page {p}) Tj ET EMC\n\
                     /LBody << /MCID 2 >> BDC BT /F1 11 Tf 72 660 Td (List Item {p}) Tj ET EMC\n"
                )
            };
            objects.push((
                content_obj,
                format!(
                    "<< /Length {} >>\nstream\n{}endstream",
                    stream.len(),
                    stream
                ),
            ));
            objects.push((
                page_obj,
                format!(
                    "<< /Type /Page /Parent {pages_obj} 0 R /MediaBox [0 0 612 792] \
                     /StructParents {p} \
                     /Resources << /Font << /F1 {font_obj} 0 R >> >> /Contents {content_obj} 0 R >>"
                ),
            ));

            let p_entry = if break_p_link_on_page == Some(p) {
                String::new()
            } else {
                format!("/P {sect_obj} 0 R")
            };
            objects.push((
                heading_obj,
                format!(
                    "<< /Type /StructElem /S /CustomHeading {p_entry} /Pg {page_obj} 0 R /K 0 >>"
                ),
            ));
            objects.push((
                inline_obj,
                format!(
                    "<< /Type /StructElem /S /CustomInline /P {body_obj} 0 R \
                     /K << /Type /MCR /Pg {page_obj} 0 R /MCID 1 >> >>"
                ),
            ));
            objects.push((
                body_obj,
                format!(
                    "<< /Type /StructElem /S /BodyText /P {sect_obj} 0 R /K [ {inline_obj} 0 R ] >>"
                ),
            ));
            objects.push((
                lbody_obj,
                format!(
                    "<< /Type /StructElem /S /LBody /P {li_obj} 0 R /Pg {page_obj} 0 R /K 2 >>"
                ),
            ));
            objects.push((
                li_obj,
                format!("<< /Type /StructElem /S /LI /P {sect_obj} 0 R /K {lbody_obj} 0 R >>"),
            ));
            objects.push((
                sect_obj,
                format!(
                    "<< /Type /StructElem /S /Sect /P {doc_elem_obj} 0 R \
                     /K [ {heading_obj} 0 R {body_obj} 0 R {li_obj} 0 R ] >>"
                ),
            ));
            // Order MCIDs intentionally: 0 -> heading, 1 -> inline (under body), 2 -> lbody (under li)
            objects.push((
                mcid_arr_obj,
                format!("[ {heading_obj} 0 R {inline_obj} 0 R {lbody_obj} 0 R ]"),
            ));
            objects.push((
                pt_leaf_obj,
                format!("<< /Limits [{p} {p}] /Nums [{p} {mcid_arr_obj} 0 R] >>"),
            ));

            doc_kids.push(format!("{sect_obj} 0 R"));
            parent_tree_kids.push(format!("{pt_leaf_obj} 0 R"));
        }

        let kids_str = page_objs
            .iter()
            .map(|n| format!("{n} 0 R"))
            .collect::<Vec<_>>()
            .join(" ");
        objects.push((
            catalog_obj,
            format!(
                "<< /Type /Catalog /Pages {pages_obj} 0 R /StructTreeRoot {struct_root_obj} 0 R >>"
            ),
        ));
        objects.push((
            pages_obj,
            format!("<< /Type /Pages /Kids [ {kids_str} ] /Count {num_pages} >>"),
        ));
        objects.push((
            font_obj,
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_string(),
        ));
        objects.push((
            role_map_obj,
            "<< /CustomHeading /H1 /BodyText /P /CustomInline /Span >>".to_string(),
        ));
        objects.push((
            doc_elem_obj,
            format!(
                "<< /Type /StructElem /S /Document /P {struct_root_obj} 0 R /K [ {} ] >>",
                doc_kids.join(" ")
            ),
        ));
        if !omit_parent_tree {
            objects.push((
                parent_tree_obj,
                format!("<< /Kids [ {} ] >>", parent_tree_kids.join(" ")),
            ));
            objects.push((
                struct_root_obj,
                format!(
                    "<< /Type /StructTreeRoot /RoleMap {role_map_obj} 0 R \
                     /ParentTree {parent_tree_obj} 0 R /K {doc_elem_obj} 0 R >>"
                ),
            ));
        } else {
            objects.push((
                struct_root_obj,
                format!(
                    "<< /Type /StructTreeRoot /RoleMap {role_map_obj} 0 R /K {doc_elem_obj} 0 R >>"
                ),
            ));
        }

        crate::test_pdf_builder::build_pdf_with_options(
            objects
                .into_iter()
                .map(|(n, b)| (n, b.into_bytes()))
                .collect(),
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                root_obj: catalog_obj,
                ..Default::default()
            },
        )
    }

    #[test]
    fn parent_tree_resolves_single_page_without_full_walk_and_preserves_order() {
        let bytes = build_parent_tree_tagged_multipage_pdf(5, None, false, false);
        let reader = PdfDocumentReader::parse(&bytes).expect("parse tagged PDF");
        assert_eq!(reader.page(&bytes, 0).unwrap().struct_parents, Some(0));
        assert_eq!(reader.page(&bytes, 4).unwrap().struct_parents, Some(4));

        // Resolve only page 0 via ParentTree.
        let p0 = reader
            .page_mcid_structure_map_ref(&bytes, 0)
            .expect("page 0 hints");
        assert_eq!(reader.full_struct_tree_walk_count(), 0);
        assert_eq!(reader.parent_tree_resolve_count(), 1);
        assert_eq!(p0.len(), 3);
        assert_eq!(p0[&0].tag, "H1");
        assert_eq!(p0[&1].tag, "P");
        assert_eq!(p0[&2].tag, "LBody");
        assert!(p0[&0].block_elem_id < p0[&1].block_elem_id);
        assert!(p0[&1].block_elem_id < p0[&2].block_elem_id);

        // Second lookup on page 0 hits the per-page OnceLock cache without re-resolving.
        let p0_again = reader
            .page_mcid_structure_map_ref(&bytes, 0)
            .expect("cached page 0 hints");
        assert_eq!(p0, p0_again);
        assert_eq!(reader.parent_tree_resolve_count(), 1);
        assert_eq!(reader.full_struct_tree_walk_count(), 0);

        // Jump directly to page 4.
        let p4 = reader
            .page_mcid_structure_map_ref(&bytes, 4)
            .expect("page 4 hints");
        assert_eq!(reader.parent_tree_resolve_count(), 2);
        assert_eq!(reader.full_struct_tree_walk_count(), 0);
        assert_eq!(p4[&0].tag, "H1");
        assert_eq!(p4[&1].tag, "P");
        assert_eq!(p4[&2].tag, "LBody");
        assert!(p4[&0].block_elem_id < p4[&1].block_elem_id);
        assert!(p4[&1].block_elem_id < p4[&2].block_elem_id);
    }

    #[test]
    fn parent_tree_handles_more_than_20000_struct_elements_without_truncation() {
        // Create 20,050 filler StructElem objects on page 0 + 3 tagged MCIDs on page 1.
        // The previous 20,000-step full walk would truncate before reaching page 1.
        let mut objects: Vec<(u32, String)> = Vec::new();
        let catalog_obj = 1u32;
        let pages_obj = 2u32;
        let font_obj = 3u32;
        let struct_root_obj = 4u32;
        let doc_elem_obj = 5u32;
        let parent_tree_obj = 6u32;
        let page0_obj = 7u32;
        let content0_obj = 8u32;
        let page1_obj = 9u32;
        let content1_obj = 10u32;
        let mut next_obj = 11u32;

        let filler_count = 20_050usize;
        let mut doc_kids = Vec::with_capacity(filler_count + 3);
        for _ in 0..filler_count {
            let elem_obj = next_obj;
            next_obj += 1;
            objects.push((
                elem_obj,
                format!(
                    "<< /Type /StructElem /S /P /P {doc_elem_obj} 0 R /Pg {page0_obj} 0 R /K 0 >>"
                ),
            ));
            doc_kids.push(format!("{elem_obj} 0 R"));
        }

        let p1_h1 = next_obj;
        next_obj += 1;
        let p1_p = next_obj;
        next_obj += 1;
        let p1_span = next_obj;
        next_obj += 1;
        let p1_mcid_arr = next_obj;
        next_obj += 1;
        let _ = next_obj;

        objects.push((
            p1_h1,
            format!(
                "<< /Type /StructElem /S /H1 /P {doc_elem_obj} 0 R /Pg {page1_obj} 0 R /K 0 >>"
            ),
        ));
        objects.push((
            p1_span,
            format!("<< /Type /StructElem /S /Span /P {p1_p} 0 R /Pg {page1_obj} 0 R /K 1 >>"),
        ));
        objects.push((
            p1_p,
            format!("<< /Type /StructElem /S /P /P {doc_elem_obj} 0 R /K {p1_span} 0 R >>"),
        ));
        doc_kids.push(format!("{p1_h1} 0 R"));
        doc_kids.push(format!("{p1_p} 0 R"));

        objects.push((p1_mcid_arr, format!("[ {p1_h1} 0 R {p1_span} 0 R ]")));
        objects.push((
            parent_tree_obj,
            format!("<< /Nums [ 1 {p1_mcid_arr} 0 R ] >>"),
        ));
        objects.push((
            doc_elem_obj,
            format!(
                "<< /Type /StructElem /S /Document /P {struct_root_obj} 0 R /K [ {} ] >>",
                doc_kids.join(" ")
            ),
        ));
        objects.push((
            struct_root_obj,
            format!(
                "<< /Type /StructTreeRoot /ParentTree {parent_tree_obj} 0 R /K {doc_elem_obj} 0 R >>"
            ),
        ));
        let s0 = "BT /F1 12 Tf 72 720 Td (Page 0) Tj ET\n";
        objects.push((
            content0_obj,
            format!("<< /Length {} >>\nstream\n{}endstream", s0.len(), s0),
        ));
        let s1 = "/H1 << /MCID 0 >> BDC BT /F1 14 Tf 72 720 Td (Title) Tj ET EMC\n\
                  /Span << /MCID 1 >> BDC BT /F1 11 Tf 72 690 Td (Body) Tj ET EMC\n";
        objects.push((
            content1_obj,
            format!("<< /Length {} >>\nstream\n{}endstream", s1.len(), s1),
        ));
        objects.push((
            page0_obj,
            format!(
                "<< /Type /Page /Parent {pages_obj} 0 R /MediaBox [0 0 612 792] /StructParents 0 \
                 /Resources << /Font << /F1 {font_obj} 0 R >> >> /Contents {content0_obj} 0 R >>"
            ),
        ));
        objects.push((
            page1_obj,
            format!(
                "<< /Type /Page /Parent {pages_obj} 0 R /MediaBox [0 0 612 792] /StructParents 1 \
                 /Resources << /Font << /F1 {font_obj} 0 R >> >> /Contents {content1_obj} 0 R >>"
            ),
        ));
        objects.push((
            catalog_obj,
            format!(
                "<< /Type /Catalog /Pages {pages_obj} 0 R /StructTreeRoot {struct_root_obj} 0 R >>"
            ),
        ));
        objects.push((
            pages_obj,
            format!("<< /Type /Pages /Kids [ {page0_obj} 0 R {page1_obj} 0 R ] /Count 2 >>"),
        ));
        objects.push((
            font_obj,
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_string(),
        ));
        let bytes = crate::test_pdf_builder::build_pdf_with_options(
            objects
                .into_iter()
                .map(|(n, b)| (n, b.into_bytes()))
                .collect(),
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                root_obj: catalog_obj,
                ..Default::default()
            },
        );

        let reader = PdfDocumentReader::parse(&bytes).expect("parse large tagged PDF");
        let p1_map = reader
            .page_mcid_structure_map_ref(&bytes, 1)
            .expect("page 1 beyond 20,000 elements must not be truncated");
        assert_eq!(reader.full_struct_tree_walk_count(), 0);
        assert_eq!(p1_map.len(), 2);
        assert_eq!(p1_map[&0].tag, "H1");
        assert_eq!(p1_map[&1].tag, "P");
        assert!(p1_map[&0].block_elem_id < p1_map[&1].block_elem_id);
    }

    #[test]
    fn parent_tree_falls_back_when_p_links_or_parent_tree_missing() {
        // 1. Missing /P link on page 0 -> automatic fallback to cached /StructTreeRoot /K walk.
        let bytes_broken_p = build_parent_tree_tagged_multipage_pdf(2, Some(0), false, false);
        let reader_broken_p = PdfDocumentReader::parse(&bytes_broken_p).expect("parse broken /P");
        let p0 = reader_broken_p
            .page_mcid_structure_map_ref(&bytes_broken_p, 0)
            .expect("fallback should still return page 0 hints");
        assert_eq!(reader_broken_p.full_struct_tree_walk_count(), 1);
        assert_eq!(p0[&0].tag, "H1");
        assert_eq!(p0[&1].tag, "P");
        assert_eq!(p0[&2].tag, "LBody");
        assert!(p0[&0].block_elem_id < p0[&1].block_elem_id);
        assert!(p0[&1].block_elem_id < p0[&2].block_elem_id);

        // 2. Missing /ParentTree -> automatic fallback to cached /StructTreeRoot /K walk.
        let bytes_no_pt = build_parent_tree_tagged_multipage_pdf(2, None, true, false);
        let reader_no_pt = PdfDocumentReader::parse(&bytes_no_pt).expect("parse no /ParentTree");
        let p0_no_pt = reader_no_pt
            .page_mcid_structure_map_ref(&bytes_no_pt, 0)
            .expect("fallback without /ParentTree should return hints");
        assert_eq!(reader_no_pt.full_struct_tree_walk_count(), 1);
        assert_eq!(reader_no_pt.parent_tree_resolve_count(), 0);
        assert_eq!(p0_no_pt[&0].tag, "H1");
        assert_eq!(p0_no_pt[&1].tag, "P");
        assert_eq!(p0_no_pt[&2].tag, "LBody");
    }

    #[test]
    fn parser_defers_struct_tree_lookup_until_bdc_with_mcid() {
        let bytes = build_parent_tree_tagged_multipage_pdf(2, None, false, true);
        let source: Arc<dyn ByteSource> = Arc::new(VecByteSource(bytes));
        let mut session = PdfSession::open(source, None).expect("open session");

        // Page 0 has no BDC/MCID operators in its content stream -> zero struct tree work.
        let text0 = session.extract_page_text(0).expect("extract page 0");
        assert!(text0.contains("Untagged Stream Page 0"));
        assert_eq!(session.reader().parent_tree_resolve_count(), 0);
        assert_eq!(session.reader().full_struct_tree_walk_count(), 0);

        // Page 1 has BDC with /MCID -> triggers ParentTree resolution (still no full walk).
        let text1 = session.extract_page_text(1).expect("extract page 1");
        assert!(text1.contains("Heading Page 1"));
        assert_eq!(session.reader().parent_tree_resolve_count(), 1);
        assert_eq!(session.reader().full_struct_tree_walk_count(), 0);
    }

    #[test]
    fn parent_tree_shares_ancestor_cache_across_pages_and_indexes_k_once() {
        // Build a 4-page tagged PDF where all pages' blocks share a single `/Document` -> `/Sect`
        // ancestor chain. Page 0 reads `/Document` and `/Sect` and indexes `/Sect`'s `/K` array
        // once; pages 1..4 must reuse both cached ancestors and the indexed `/K` map.
        let mut objects: Vec<(u32, String)> = Vec::new();
        let catalog_obj = 1u32;
        let pages_obj = 2u32;
        let font_obj = 3u32;
        let struct_root_obj = 4u32;
        let doc_elem_obj = 5u32;
        let sect_elem_obj = 6u32;
        let parent_tree_obj = 7u32;
        let mut next_obj = 8u32;

        let num_pages = 4usize;
        let mut page_objs = Vec::with_capacity(num_pages);
        let mut sect_kids = Vec::with_capacity(num_pages * 2);
        let mut pt_nums = Vec::with_capacity(num_pages);

        for p in 0..num_pages {
            let page_obj = next_obj;
            let content_obj = next_obj + 1;
            let h1_obj = next_obj + 2;
            let p_obj = next_obj + 3;
            let mcid_arr_obj = next_obj + 4;
            next_obj += 5;

            page_objs.push(page_obj);
            let stream = format!(
                "/H1 << /MCID 0 >> BDC BT /F1 14 Tf 72 720 Td (Heading {p}) Tj ET EMC\n\
                 /P << /MCID 1 >> BDC BT /F1 11 Tf 72 690 Td (Paragraph {p}) Tj ET EMC\n"
            );
            objects.push((
                content_obj,
                format!(
                    "<< /Length {} >>\nstream\n{}endstream",
                    stream.len(),
                    stream
                ),
            ));
            objects.push((
                page_obj,
                format!(
                    "<< /Type /Page /Parent {pages_obj} 0 R /MediaBox [0 0 612 792] \
                     /StructParents {p} \
                     /Resources << /Font << /F1 {font_obj} 0 R >> >> /Contents {content_obj} 0 R >>"
                ),
            ));
            objects.push((
                h1_obj,
                format!(
                    "<< /Type /StructElem /S /H1 /P {sect_elem_obj} 0 R /Pg {page_obj} 0 R /K 0 >>"
                ),
            ));
            objects.push((
                p_obj,
                format!(
                    "<< /Type /StructElem /S /P /P {sect_elem_obj} 0 R /Pg {page_obj} 0 R /K 1 >>"
                ),
            ));
            objects.push((mcid_arr_obj, format!("[ {h1_obj} 0 R {p_obj} 0 R ]")));
            sect_kids.push(format!("{h1_obj} 0 R"));
            sect_kids.push(format!("{p_obj} 0 R"));
            pt_nums.push(format!("{p} {mcid_arr_obj} 0 R"));
        }

        let kids_str = page_objs
            .iter()
            .map(|n| format!("{n} 0 R"))
            .collect::<Vec<_>>()
            .join(" ");
        objects.push((
            catalog_obj,
            format!(
                "<< /Type /Catalog /Pages {pages_obj} 0 R /StructTreeRoot {struct_root_obj} 0 R >>"
            ),
        ));
        objects.push((
            pages_obj,
            format!("<< /Type /Pages /Kids [ {kids_str} ] /Count {num_pages} >>"),
        ));
        objects.push((
            font_obj,
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_string(),
        ));
        objects.push((
            sect_elem_obj,
            format!(
                "<< /Type /StructElem /S /Sect /P {doc_elem_obj} 0 R /K [ {} ] >>",
                sect_kids.join(" ")
            ),
        ));
        objects.push((
            doc_elem_obj,
            format!(
                "<< /Type /StructElem /S /Document /P {struct_root_obj} 0 R /K {sect_elem_obj} 0 R >>"
            ),
        ));
        objects.push((
            parent_tree_obj,
            format!("<< /Nums [ {} ] >>", pt_nums.join(" ")),
        ));
        objects.push((
            struct_root_obj,
            format!(
                "<< /Type /StructTreeRoot /ParentTree {parent_tree_obj} 0 R /K {doc_elem_obj} 0 R >>"
            ),
        ));
        let bytes = crate::test_pdf_builder::build_pdf_with_options(
            objects
                .into_iter()
                .map(|(n, b)| (n, b.into_bytes()))
                .collect(),
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                root_obj: catalog_obj,
                ..Default::default()
            },
        );

        let reader = PdfDocumentReader::parse(&bytes).expect("parse tagged PDF");

        // Page 0 reads its 2 blocks + 2 shared ancestors (`/Sect`, `/Document`) = 4 reads,
        // and indexes `/Sect`'s `/K` array once.
        let p0 = reader
            .page_mcid_structure_map_ref(&bytes, 0)
            .expect("page 0 hints");
        assert_eq!(p0[&0].tag, "H1");
        assert_eq!(p0[&1].tag, "P");
        assert!(p0[&0].block_elem_id < p0[&1].block_elem_id);
        let reads_after_p0 = reader.parent_tree_node_reads.load(Ordering::Relaxed);
        let k_index_after_p0 = reader.parent_tree_k_index_count.load(Ordering::Relaxed);
        assert_eq!(reads_after_p0, 4);
        assert_eq!(
            k_index_after_p0, 1,
            "expected shared /Sect /K array to be indexed once on page 0"
        );

        // Resolving pages 1..4 must read only each page's 2 new blocks (never `/Sect` or `/Document`)
        // and must never re-index `/Sect`'s `/K` array.
        let mut prev_reads = reads_after_p0;
        for page_idx in 1..num_pages {
            let hints = reader
                .page_mcid_structure_map_ref(&bytes, page_idx)
                .expect("page hints");
            assert_eq!(hints[&0].tag, "H1");
            assert_eq!(hints[&1].tag, "P");
            assert!(hints[&0].block_elem_id < hints[&1].block_elem_id);
            let cur_reads = reader.parent_tree_node_reads.load(Ordering::Relaxed);
            assert_eq!(
                cur_reads - prev_reads,
                2,
                "page {page_idx} should only read its 2 new leaf blocks because shared ancestors are cached"
            );
            prev_reads = cur_reads;
        }
        assert_eq!(
            reader.parent_tree_k_index_count.load(Ordering::Relaxed),
            1,
            "shared /Sect /K array must be indexed only once across all pages"
        );
        assert_eq!(reader.full_struct_tree_walk_count(), 0);
    }

    #[test]
    fn parent_tree_concurrent_multi_page_resolution_matches_serial() {
        let bytes = Arc::new(build_parent_tree_tagged_multipage_pdf(
            8, None, false, false,
        ));
        let serial_reader = PdfDocumentReader::parse(&bytes).expect("serial parse");
        let expected: Vec<_> = (0..8)
            .map(|p| {
                serial_reader
                    .page_mcid_structure_map_ref(&bytes, p)
                    .expect("serial page hints")
                    .clone()
            })
            .collect();

        let shared_reader = Arc::new(PdfDocumentReader::parse(&bytes).expect("shared parse"));
        let mut handles = Vec::new();
        for thread_id in 0..4usize {
            let r = Arc::clone(&shared_reader);
            let b = Arc::clone(&bytes);
            handles.push(std::thread::spawn(move || {
                let mut results = Vec::new();
                for offset in 0..8usize {
                    let page_idx = (thread_id * 3 + offset) % 8;
                    let map = r
                        .page_mcid_structure_map_ref(&b, page_idx)
                        .expect("concurrent page hints")
                        .clone();
                    results.push((page_idx, map));
                }
                results
            }));
        }

        for h in handles {
            let results = h.join().expect("worker thread must not panic");
            for (page_idx, map) in results {
                assert_eq!(
                    map, expected[page_idx],
                    "concurrent ParentTree hints must match serial for page {page_idx}"
                );
            }
        }
        assert_eq!(shared_reader.full_struct_tree_walk_count(), 0);
    }

    fn zlib_compress(data: &[u8]) -> Vec<u8> {
        use flate2::{Compression, write::ZlibEncoder};
        use std::io::Write;
        let mut encoder = ZlibEncoder::new(Vec::new(), Compression::default());
        encoder.write_all(data).expect("zlib write");
        encoder.finish().expect("zlib finish")
    }

    /// Builds a PDF 1.5+ with a FlateDecode `/ObjStm` stream and a `/Type /XRef` stream.
    /// Objects 1 (Catalog), 2 (Pages), 3 (Page) are uncompressed (`InUse`);
    /// object `obj_stm_num` (4) is the `/ObjStm` stream;
    /// objects in `compressed_entries` are stored inside `obj_stm_num` and mapped as `Compressed`.
    fn build_pdf_with_raw_obj_stm(
        obj_stm_n: i64,
        obj_stm_first: i64,
        obj_stm_payload: &[u8],
        compressed_objs: &[(u32, usize)],
        extra_compressed: &[(u32, u32, usize)],
    ) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(b"%PDF-1.5\n");

        let mut in_use: BTreeMap<u32, usize> = BTreeMap::new();
        let plain_objs: &[(u32, &str)] = &[
            (1, "<< /Type /Catalog /Pages 2 0 R >>"),
            (2, "<< /Type /Pages /Kids [ 3 0 R ] /Count 1 >>"),
            (3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>"),
        ];
        for (num, body) in plain_objs {
            in_use.insert(*num, out.len());
            out.extend_from_slice(format!("{num} 0 obj\n{body}\nendobj\n").as_bytes());
        }

        let obj_stm_num = 4u32;
        let compressed_stm = zlib_compress(obj_stm_payload);
        in_use.insert(obj_stm_num, out.len());
        out.extend_from_slice(
            format!(
                "{obj_stm_num} 0 obj\n<< /Type /ObjStm /N {obj_stm_n} /First {obj_stm_first} /Filter /FlateDecode /Length {} >>\nstream\n",
                compressed_stm.len()
            )
            .as_bytes(),
        );
        out.extend_from_slice(&compressed_stm);
        out.extend_from_slice(b"\nendstream\nendobj\n");

        let max_obj = compressed_objs
            .iter()
            .map(|(n, _)| *n)
            .chain(extra_compressed.iter().map(|(n, _, _)| *n))
            .chain(std::iter::once(obj_stm_num))
            .max()
            .unwrap_or(obj_stm_num);
        let xref_obj_num = max_obj + 1;
        let size = xref_obj_num + 1;

        let xref_offset = out.len();
        in_use.insert(xref_obj_num, xref_offset);

        // Build /Type /XRef stream with /W [1 4 2]
        let mut xref_raw = Vec::with_capacity((size as usize) * 7);
        let comp_map: HashMap<u32, (u32, usize)> = compressed_objs
            .iter()
            .map(|&(obj_num, idx)| (obj_num, (obj_stm_num, idx)))
            .chain(
                extra_compressed
                    .iter()
                    .map(|&(obj_num, stm_num, idx)| (obj_num, (stm_num, idx))),
            )
            .collect();

        for num in 0..size {
            if let Some(&off) = in_use.get(&num) {
                xref_raw.push(1u8);
                xref_raw.extend_from_slice(&(off as u32).to_be_bytes());
                xref_raw.extend_from_slice(&0u16.to_be_bytes());
            } else if let Some(&(stm_num, idx)) = comp_map.get(&num) {
                xref_raw.push(2u8);
                xref_raw.extend_from_slice(&stm_num.to_be_bytes());
                xref_raw.extend_from_slice(&(idx as u16).to_be_bytes());
            } else {
                xref_raw.push(0u8);
                xref_raw.extend_from_slice(&0u32.to_be_bytes());
                xref_raw.extend_from_slice(&65535u16.to_be_bytes());
            }
        }

        let xref_compressed = zlib_compress(&xref_raw);
        out.extend_from_slice(
            format!(
                "{xref_obj_num} 0 obj\n<< /Type /XRef /Size {size} /W [1 4 2] /Root 1 0 R /Filter /FlateDecode /Length {} >>\nstream\n",
                xref_compressed.len()
            )
            .as_bytes(),
        );
        out.extend_from_slice(&xref_compressed);
        out.extend_from_slice(b"\nendstream\nendobj\n");
        out.extend_from_slice(format!("startxref\n{xref_offset}\n%%EOF\n").as_bytes());
        out
    }

    fn build_valid_obj_stm_payload(entries: &[(u32, &str)]) -> (usize, Vec<u8>) {
        let mut body = Vec::new();
        let mut rel_offsets = Vec::with_capacity(entries.len());
        for (_, obj_src) in entries {
            rel_offsets.push(body.len());
            body.extend_from_slice(obj_src.as_bytes());
            body.push(b'\n');
        }
        let mut header = String::new();
        for ((obj_num, _), rel_off) in entries.iter().zip(rel_offsets.iter()) {
            header.push_str(&format!("{obj_num} {rel_off} "));
        }
        let first = header.len();
        let mut payload = header.into_bytes();
        payload.extend_from_slice(&body);
        (first, payload)
    }

    #[test]
    fn obj_stm_cache_decodes_once_and_returns_exact_values() {
        let entries: &[(u32, &str)] = &[
            (10, "<< /Type /Font /BaseFont /Helvetica >>"),
            (11, "[ 1 2 3 /Alpha (hello) ]"),
            (12, "42"),
            (13, "<< /Nested << /Flag true /Ref 10 0 R >> >>"),
        ];
        let (first, payload) = build_valid_obj_stm_payload(entries);
        let comp_objs: Vec<(u32, usize)> = entries
            .iter()
            .enumerate()
            .map(|(idx, (num, _))| (*num, idx))
            .collect();
        let pdf = build_pdf_with_raw_obj_stm(
            entries.len() as i64,
            first as i64,
            &payload,
            &comp_objs,
            &[],
        );

        let reader = PdfDocumentReader::parse(&pdf).expect("parse PDF with ObjStm");
        assert_eq!(
            reader.obj_stm_decode_count(),
            0,
            "ObjStm must be decoded lazily, not during PdfDocumentReader::parse"
        );

        // Read all compressed objects multiple times in reverse and forward order.
        for _ in 0..3 {
            let v13 = reader.read_object(&pdf, 13).expect("read obj 13");
            let nested = v13
                .as_dict()
                .and_then(|d| d.get("Nested"))
                .and_then(|v| v.as_dict())
                .expect("nested dict");
            assert_eq!(nested.get("Flag"), Some(&CosValue::Bool(true)));
            assert_eq!(nested.get("Ref"), Some(&CosValue::Ref(10, 0)));

            let v12 = reader.read_object(&pdf, 12).expect("read obj 12");
            assert_eq!(v12, CosValue::Int(42));

            let v11 = reader.read_object(&pdf, 11).expect("read obj 11");
            assert_eq!(
                v11,
                CosValue::Array(vec![
                    CosValue::Int(1),
                    CosValue::Int(2),
                    CosValue::Int(3),
                    CosValue::Name("Alpha".to_string()),
                    CosValue::Str(b"hello".to_vec()),
                ])
            );

            let v10 = reader.read_object(&pdf, 10).expect("read obj 10");
            assert_eq!(
                v10.as_dict()
                    .and_then(|d| d.get("BaseFont"))
                    .and_then(|v| v.as_name()),
                Some("Helvetica")
            );
        }

        assert_eq!(
            reader.obj_stm_decode_count(),
            1,
            "reading multiple compressed objects repeatedly must decode the ObjStm exactly once"
        );
    }

    #[test]
    fn obj_stm_cache_supports_concurrent_arc_reader_reads() {
        let entries: Vec<(u32, String)> = (0..16u32)
            .map(|i| (20 + i, format!("<< /Index {i} /Label (Item{i}) >>")))
            .collect();
        let entry_refs: Vec<(u32, &str)> = entries.iter().map(|(n, s)| (*n, s.as_str())).collect();
        let (first, payload) = build_valid_obj_stm_payload(&entry_refs);
        let comp_objs: Vec<(u32, usize)> = entries
            .iter()
            .enumerate()
            .map(|(idx, (num, _))| (*num, idx))
            .collect();
        let pdf = Arc::new(build_pdf_with_raw_obj_stm(
            entries.len() as i64,
            first as i64,
            &payload,
            &comp_objs,
            &[],
        ));
        let reader = Arc::new(PdfDocumentReader::parse(&pdf).expect("parse PDF"));

        let mut handles = Vec::new();
        for thread_id in 0..8usize {
            let reader = Arc::clone(&reader);
            let pdf = Arc::clone(&pdf);
            handles.push(std::thread::spawn(move || {
                for round in 0..5 {
                    for i in 0..16u32 {
                        let idx = ((i as usize) + thread_id + round) % 16;
                        let obj_num = 20 + idx as u32;
                        let val = reader.read_object(&pdf, obj_num).expect("concurrent read");
                        let dict = val.as_dict().expect("dict");
                        assert_eq!(dict.get("Index"), Some(&CosValue::Int(idx as i64)));
                        assert_eq!(
                            dict.get("Label"),
                            Some(&CosValue::Str(format!("Item{idx}").into_bytes()))
                        );
                    }
                }
            }));
        }

        for h in handles {
            h.join().expect("thread panicked");
        }
    }

    #[test]
    fn obj_stm_cache_handles_truncated_and_malformed_headers() {
        // 1. Truncated/malformed header after 2 valid pairs: earlier valid pairs remain readable.
        let body = b"111 222 333";
        let header = "10 0 11 4 /BadToken 8 ";
        let first = header.len();
        let mut payload = header.as_bytes().to_vec();
        payload.extend_from_slice(body);

        let pdf = build_pdf_with_raw_obj_stm(
            4,
            first as i64,
            &payload,
            &[(10, 0), (11, 1), (12, 2), (13, 3)],
            &[],
        );
        let reader = PdfDocumentReader::parse(&pdf).expect("parse truncated ObjStm PDF");
        assert_eq!(reader.read_object(&pdf, 10), Some(CosValue::Int(111)));
        assert_eq!(reader.read_object(&pdf, 11), Some(CosValue::Int(222)));
        assert_eq!(reader.read_object(&pdf, 12), None);
        assert_eq!(reader.read_object(&pdf, 13), None);
        assert_eq!(reader.obj_stm_decode_count(), 1);

        // 2. Negative /N or negative /First returns None safely.
        let pdf_neg_n = build_pdf_with_raw_obj_stm(-2, 0, b"10 0 123", &[(10, 0)], &[]);
        let reader_neg_n = PdfDocumentReader::parse(&pdf_neg_n).expect("parse neg N");
        assert_eq!(reader_neg_n.read_object(&pdf_neg_n, 10), None);

        let pdf_neg_first = build_pdf_with_raw_obj_stm(1, -5, b"10 0 123", &[(10, 0)], &[]);
        let reader_neg_first = PdfDocumentReader::parse(&pdf_neg_first).expect("parse neg First");
        assert_eq!(reader_neg_first.read_object(&pdf_neg_first, 10), None);

        // 3. Negative relative offset or overflowing First + rel_off stops header parsing safely.
        let header_neg_rel = "10 0 11 -4 ";
        let mut payload_neg_rel = header_neg_rel.as_bytes().to_vec();
        payload_neg_rel.extend_from_slice(b"77 88");
        let pdf_neg_rel = build_pdf_with_raw_obj_stm(
            2,
            header_neg_rel.len() as i64,
            &payload_neg_rel,
            &[(10, 0), (11, 1)],
            &[],
        );
        let reader_neg_rel = PdfDocumentReader::parse(&pdf_neg_rel).expect("parse neg rel");
        assert_eq!(
            reader_neg_rel.read_object(&pdf_neg_rel, 10),
            Some(CosValue::Int(77))
        );
        assert_eq!(reader_neg_rel.read_object(&pdf_neg_rel, 11), None);

        // 4. Compressed object whose parent stream_obj_num is itself XRefEntry::Compressed
        //    must return None without recursing or deadlocking.
        let pdf_recursive = build_pdf_with_raw_obj_stm(
            1,
            first as i64,
            &payload,
            &[(10, 0)],
            // Obj 20 claims to live in ObjStm 10, which is itself Compressed in ObjStm 4.
            // Obj 21 claims to live in itself (ObjStm 21).
            &[(20, 10, 0), (21, 21, 0)],
        );
        let reader_rec = PdfDocumentReader::parse(&pdf_recursive).expect("parse recursive xref");
        assert_eq!(reader_rec.read_object(&pdf_recursive, 20), None);
        assert_eq!(reader_rec.read_object(&pdf_recursive, 21), None);
        assert_eq!(
            reader_rec.read_object(&pdf_recursive, 10),
            Some(CosValue::Int(111))
        );
    }

    fn build_pdf_with_compressed_obj_stms(
        compressed_streams: &[(u32, i64, i64, Vec<u8>)],
        compressed_objs: &[(u32, u32, usize)],
        page_obj_nums: &[u32],
    ) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(b"%PDF-1.5\n%\xE2\xE3\xCF\xD3\n");

        let mut in_use: HashMap<u32, usize> = HashMap::new();
        let kids = if page_obj_nums.is_empty() {
            "3 0 R".to_string()
        } else {
            page_obj_nums
                .iter()
                .map(|n| format!("{n} 0 R"))
                .collect::<Vec<_>>()
                .join(" ")
        };
        let page_count = if page_obj_nums.is_empty() {
            1
        } else {
            page_obj_nums.len()
        };

        let mut plain_objs = vec![
            (1u32, "<< /Type /Catalog /Pages 2 0 R >>".to_string()),
            (
                2u32,
                format!("<< /Type /Pages /Kids [ {kids} ] /Count {page_count} >>"),
            ),
        ];
        if page_obj_nums.is_empty() {
            plain_objs.push((
                3u32,
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>".to_string(),
            ));
        }

        for (num, body) in &plain_objs {
            in_use.insert(*num, out.len());
            out.extend_from_slice(format!("{num} 0 obj\n{body}\nendobj\n").as_bytes());
        }

        for (stm_num, n, first, compressed_stm) in compressed_streams {
            in_use.insert(*stm_num, out.len());
            out.extend_from_slice(
                format!(
                    "{stm_num} 0 obj\n<< /Type /ObjStm /N {n} /First {first} /Filter /FlateDecode /Length {} >>\nstream\n",
                    compressed_stm.len()
                )
                .as_bytes(),
            );
            out.extend_from_slice(compressed_stm);
            out.extend_from_slice(b"\nendstream\nendobj\n");
        }

        let max_obj = compressed_streams
            .iter()
            .map(|(n, _, _, _)| *n)
            .chain(compressed_objs.iter().map(|(n, _, _)| *n))
            .chain(in_use.keys().copied())
            .max()
            .unwrap_or(3);
        let xref_obj_num = max_obj + 1;
        let size = xref_obj_num + 1;

        let xref_offset = out.len();
        in_use.insert(xref_obj_num, xref_offset);

        let comp_map: HashMap<u32, (u32, usize)> = compressed_objs
            .iter()
            .map(|&(obj_num, stm_num, idx)| (obj_num, (stm_num, idx)))
            .collect();

        let mut xref_raw = Vec::with_capacity((size as usize) * 7);
        for num in 0..size {
            if let Some(&off) = in_use.get(&num) {
                xref_raw.push(1u8);
                xref_raw.extend_from_slice(&(off as u32).to_be_bytes());
                xref_raw.extend_from_slice(&0u16.to_be_bytes());
            } else if let Some(&(stm_num, idx)) = comp_map.get(&num) {
                xref_raw.push(2u8);
                xref_raw.extend_from_slice(&stm_num.to_be_bytes());
                xref_raw.extend_from_slice(&(idx as u16).to_be_bytes());
            } else {
                xref_raw.push(0u8);
                xref_raw.extend_from_slice(&0u32.to_be_bytes());
                xref_raw.extend_from_slice(&65535u16.to_be_bytes());
            }
        }

        let xref_compressed = zlib_compress(&xref_raw);
        out.extend_from_slice(
            format!(
                "{xref_obj_num} 0 obj\n<< /Type /XRef /Size {size} /W [1 4 2] /Root 1 0 R /Filter /FlateDecode /Length {} >>\nstream\n",
                xref_compressed.len()
            )
            .as_bytes(),
        );
        out.extend_from_slice(&xref_compressed);
        out.extend_from_slice(b"\nendstream\nendobj\n");
        out.extend_from_slice(format!("startxref\n{xref_offset}\n%%EOF\n").as_bytes());
        out
    }

    #[test]
    fn obj_stm_cache_evicts_lru_by_entries_and_bytes_and_skips_oversized() {
        let make_stm = |data_len: usize| {
            let mut data = vec![b' '; data_len];
            data.shrink_to_fit();
            let mut offsets = vec![0usize];
            offsets.shrink_to_fit();
            Arc::new(DecodedObjStm { data, offsets })
        };

        // 1. Entry-count LRU eviction with recency refresh on get.
        let mut cache = ObjStmCache::with_limits(1024 * 1024, 2);
        let s1 = make_stm(64);
        let s2 = make_stm(64);
        let s3 = make_stm(64);

        cache.insert(1, Arc::clone(&s1));
        cache.insert(2, Arc::clone(&s2));
        assert_eq!(cache.entries.len(), 2);

        // Touch stream 1 so stream 2 becomes least-recently-used.
        assert!(cache.get(1).is_some());

        cache.insert(3, Arc::clone(&s3));
        assert_eq!(cache.entries.len(), 2);
        assert!(cache.get(1).is_some(), "recently used stream 1 must remain");
        assert!(cache.get(2).is_none(), "LRU stream 2 must be evicted");
        assert!(
            cache.get(3).is_some(),
            "newly inserted stream 3 must remain"
        );

        // 2. Byte-budget eviction and skipping single entries exceeding max_bytes.
        let entry_size = s1.resident_bytes();
        let mut byte_cache = ObjStmCache::with_limits(entry_size * 2, 16);
        byte_cache.insert(10, make_stm(64));
        byte_cache.insert(11, make_stm(64));
        assert_eq!(byte_cache.entries.len(), 2);
        assert!(byte_cache.total_bytes <= entry_size * 2);

        // Inserting a third entry of the same size must evict stream 10 to stay within budget.
        byte_cache.insert(12, make_stm(64));
        assert_eq!(byte_cache.entries.len(), 2);
        assert!(byte_cache.total_bytes <= entry_size * 2);
        assert!(byte_cache.get(10).is_none());
        assert!(byte_cache.get(11).is_some());
        assert!(byte_cache.get(12).is_some());

        // Single entry larger than total budget is returned directly without caching or evicting.
        let oversized = make_stm(entry_size * 4);
        let returned = byte_cache.insert(99, Arc::clone(&oversized));
        assert!(Arc::ptr_eq(&returned, &oversized));
        assert!(byte_cache.get(99).is_none());
        assert_eq!(byte_cache.entries.len(), 2);
        assert!(byte_cache.get(11).is_some());
        assert!(byte_cache.get(12).is_some());
    }

    #[test]
    fn obj_stm_cache_bounds_offsets_allocation_with_inflated_n() {
        // Construct a ~256 KiB payload with only 2 actual header pairs, but advertise /N 50_000_000.
        let header = "10 0 11 4 ";
        let first = header.len();
        let mut payload = header.as_bytes().to_vec();
        payload.extend_from_slice(b"111 222 ");
        payload.resize(256 * 1024, b' ');

        let pdf = build_pdf_with_raw_obj_stm(
            50_000_000,
            first as i64,
            &payload,
            &[(10, 0), (11, 1)],
            &[],
        );

        let reader = PdfDocumentReader::parse(&pdf).expect("parse PDF with inflated /N");
        assert_eq!(reader.read_object(&pdf, 10), Some(CosValue::Int(111)));
        assert_eq!(reader.read_object(&pdf, 11), Some(CosValue::Int(222)));

        let cap = reader
            .obj_stm_cached_offsets_capacity(4)
            .expect("ObjStm 4 should be cached");
        assert!(
            cap <= 16,
            "offsets capacity must be shrunk after parsing; got {cap}"
        );
    }

    #[test]
    fn obj_stm_decode_rejects_stream_exceeding_per_stream_budget() {
        let header = "10 0 ";
        let first = header.len();
        let mut payload = header.as_bytes().to_vec();
        payload.extend_from_slice(b"42 ");
        payload.resize(MAX_OBJ_STM_DECODED_BYTES + 1024, b' ');

        let pdf = build_pdf_with_raw_obj_stm(1, first as i64, &payload, &[(10, 0)], &[]);
        let reader = PdfDocumentReader::parse(&pdf).expect("parse PDF with oversized ObjStm");
        assert_eq!(
            reader.read_object(&pdf, 10),
            None,
            "ObjStm exceeding MAX_OBJ_STM_DECODED_BYTES must be rejected"
        );
        assert_eq!(reader.obj_stm_cache_len(), 0);
        assert_eq!(reader.obj_stm_cache_bytes(), 0);
    }

    #[test]
    fn obj_stm_cache_evicts_and_redecodes_across_many_streams_concurrently() {
        let stream_count = 12u32;
        let mut streams = Vec::new();
        let mut compressed_objs = Vec::new();

        for i in 0..stream_count {
            let stm_num = 10 + i;
            let obj_num = 100 + i;
            let obj_body = format!("<< /StreamIndex {i} >>");
            let (first, mut payload) = build_valid_obj_stm_payload(&[(obj_num, &obj_body)]);
            // Pad each stream to 8 KiB so byte budget eviction is exercised deterministically.
            payload.resize(8 * 1024, b' ');
            streams.push((stm_num, 1i64, first as i64, zlib_compress(&payload)));
            compressed_objs.push((obj_num, stm_num, 0usize));
        }

        let pdf = Arc::new(build_pdf_with_compressed_obj_stms(
            &streams,
            &compressed_objs,
            &[],
        ));
        let reader = Arc::new(PdfDocumentReader::parse(&pdf).expect("parse multi-ObjStm PDF"));
        // Limit cache to ~24 KiB and 4 entries so 12 x 8 KiB streams must evict and re-decode.
        let byte_limit = 24 * 1024;
        let entry_limit = 4;
        reader.set_obj_stm_cache_limits(byte_limit, entry_limit);

        let mut handles = Vec::new();
        for thread_id in 0..6usize {
            let reader = Arc::clone(&reader);
            let pdf = Arc::clone(&pdf);
            handles.push(std::thread::spawn(move || {
                for round in 0..4usize {
                    for i in 0..stream_count {
                        let idx = ((i as usize) + thread_id + round) % (stream_count as usize);
                        let obj_num = 100 + idx as u32;
                        let val = reader.read_object(&pdf, obj_num).expect("read compressed");
                        assert_eq!(
                            val.as_dict().and_then(|d| d.get("StreamIndex")),
                            Some(&CosValue::Int(idx as i64))
                        );
                        assert!(reader.obj_stm_cache_len() <= entry_limit);
                        assert!(reader.obj_stm_cache_bytes() <= byte_limit);
                    }
                }
            }));
        }

        for h in handles {
            h.join().expect("thread panicked");
        }

        assert!(reader.obj_stm_cache_len() <= entry_limit);
        assert!(reader.obj_stm_cache_bytes() <= byte_limit);
        assert!(
            reader.obj_stm_decode_count() > stream_count as usize,
            "evicted streams should have been re-decoded on later accesses"
        );
    }

    #[cfg(target_os = "linux")]
    fn read_vm_rss_kib() -> Option<usize> {
        let status = std::fs::read_to_string("/proc/self/status").ok()?;
        for line in status.lines() {
            if let Some(rest) = line.strip_prefix("VmRSS:") {
                return rest.split_whitespace().next()?.parse::<usize>().ok();
            }
        }
        None
    }

    #[test]
    fn pdf_session_open_bounds_memory_on_multi_obj_stm_pdfs() {
        // 1. 12 Flate-compressed /ObjStm streams of 32 MiB each (memory amplification test):
        //    must reject via per-stream decode budget and never retain >= 192 MiB RSS.
        {
            let mut streams = Vec::new();
            let mut compressed_objs = Vec::new();
            let mut page_obj_nums = Vec::new();
            let page_dict = b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>";
            let mut payload = Vec::with_capacity(32 * 1024 * 1024 + 128);

            for i in 0..12u32 {
                let stm_num = 10 + i;
                let page_num = 100 + i;
                let header = format!("{page_num} 0 ");
                let first = header.len();
                payload.clear();
                payload.extend_from_slice(header.as_bytes());
                payload.extend_from_slice(page_dict);
                payload.push(b'\n');
                payload.resize(payload.len() + 32 * 1024 * 1024, b' ');

                streams.push((stm_num, 1i64, first as i64, zlib_compress(&payload)));
                compressed_objs.push((page_num, stm_num, 0usize));
                page_obj_nums.push(page_num);
            }
            drop(payload);

            let pdf_bytes =
                build_pdf_with_compressed_obj_stms(&streams, &compressed_objs, &page_obj_nums);
            drop(streams);

            #[cfg(target_os = "linux")]
            let rss_before = read_vm_rss_kib().unwrap();

            let session = crate::PdfSession::open(Arc::new(pdf_bytes), None);
            assert!(
                session.is_err(),
                "32 MiB /ObjStm streams must be rejected by MAX_OBJ_STM_DECODED_BYTES"
            );

            #[cfg(target_os = "linux")]
            {
                let retained_kib = read_vm_rss_kib().unwrap().saturating_sub(rss_before);
                assert!(
                    retained_kib < 192 * 1024,
                    "retained RSS {retained_kib} KiB exceeded 192 MiB budget"
                );
            }
        }

        // 2. 12 valid Flate-compressed /ObjStm streams of 4 MiB each (48 MiB total > 32 MiB cache):
        //    PdfSession::open must succeed while LRU eviction bounds cached bytes <= MAX_OBJ_STM_CACHE_BYTES.
        {
            let mut streams = Vec::new();
            let mut compressed_objs = Vec::new();
            let mut page_obj_nums = Vec::new();
            let page_dict = b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>";
            let mut payload = Vec::with_capacity(4 * 1024 * 1024 + 128);

            for i in 0..12u32 {
                let stm_num = 10 + i;
                let page_num = 100 + i;
                let header = format!("{page_num} 0 ");
                let first = header.len();
                payload.clear();
                payload.extend_from_slice(header.as_bytes());
                payload.extend_from_slice(page_dict);
                payload.push(b'\n');
                payload.resize(payload.len() + 4 * 1024 * 1024, b' ');

                streams.push((stm_num, 1i64, first as i64, zlib_compress(&payload)));
                compressed_objs.push((page_num, stm_num, 0usize));
                page_obj_nums.push(page_num);
            }
            drop(payload);

            let pdf_bytes =
                build_pdf_with_compressed_obj_stms(&streams, &compressed_objs, &page_obj_nums);
            drop(streams);

            #[cfg(target_os = "linux")]
            let rss_before = read_vm_rss_kib().unwrap();

            let session = crate::PdfSession::open(Arc::new(pdf_bytes), None)
                .expect("open valid multi-ObjStm");
            assert_eq!(session.page_count(), 12);

            #[cfg(target_os = "linux")]
            {
                let retained_kib = read_vm_rss_kib().unwrap().saturating_sub(rss_before);
                assert!(
                    retained_kib < 192 * 1024,
                    "retained RSS {retained_kib} KiB exceeded 192 MiB budget"
                );
            }
        }
    }

    fn build_hybrid_pdf_with_compressed_page_and_font(
        extra_compressed_entries: &[(u32, &str)],
    ) -> (Vec<u8>, usize, usize) {
        let mut out = Vec::new();
        out.extend_from_slice(b"%PDF-1.5\n");

        let mut classic_in_use: BTreeMap<u32, usize> = BTreeMap::new();

        // 1: Catalog
        classic_in_use.insert(1, out.len());
        out.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

        // 2: Pages
        classic_in_use.insert(2, out.len());
        out.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");

        // 4: Content stream
        let content = b"BT /F1 12 Tf 72 720 Td (HybridOK) Tj ET";
        classic_in_use.insert(4, out.len());
        out.extend_from_slice(
            format!("4 0 obj\n<< /Length {} >>\nstream\n", content.len()).as_bytes(),
        );
        out.extend_from_slice(content);
        out.extend_from_slice(b"\nendstream\nendobj\n");

        // 6: ObjStm containing compressed Page (3), compressed Font (5), and any extra objects.
        let mut obj_stm_entries: Vec<(u32, &str)> = vec![
            (
                3,
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>",
            ),
            (5, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"),
        ];
        obj_stm_entries.extend_from_slice(extra_compressed_entries);

        let (first, payload) = build_valid_obj_stm_payload(&obj_stm_entries);
        let compressed_obj_stm = zlib_compress(&payload);
        classic_in_use.insert(6, out.len());
        out.extend_from_slice(
            format!(
                "6 0 obj\n<< /Type /ObjStm /N {} /First {} /Filter /FlateDecode /Length {} >>\nstream\n",
                obj_stm_entries.len(),
                first,
                compressed_obj_stm.len()
            )
            .as_bytes(),
        );
        out.extend_from_slice(&compressed_obj_stm);
        out.extend_from_slice(b"\nendstream\nendobj\n");

        // 7: Hybrid /XRefStm stream indexing compressed objects 3, 5, plus any extra compressed objects.
        let xref_stm_offset = out.len();
        let mut index_arr_parts = Vec::new();
        let mut xref_stm_raw = Vec::new();
        for (idx, &(obj_num, _)) in obj_stm_entries.iter().enumerate() {
            index_arr_parts.push(format!("{obj_num} 1"));
            xref_stm_raw.push(2u8); // Type 2: compressed in ObjStm 6
            xref_stm_raw.extend_from_slice(&6u32.to_be_bytes());
            xref_stm_raw.extend_from_slice(&(idx as u16).to_be_bytes());
        }
        // Also index the XRefStm object itself (7) as Type 1.
        index_arr_parts.push("7 1".to_string());
        xref_stm_raw.push(1u8);
        xref_stm_raw.extend_from_slice(&(xref_stm_offset as u32).to_be_bytes());
        xref_stm_raw.extend_from_slice(&0u16.to_be_bytes());

        let xref_stm_max_obj = obj_stm_entries
            .iter()
            .map(|(n, _)| *n)
            .max()
            .unwrap_or(7)
            .max(7);
        let xref_stm_compressed = zlib_compress(&xref_stm_raw);
        out.extend_from_slice(
            format!(
                "7 0 obj\n<< /Type /XRef /Size {} /W [1 4 2] /Index [{}] /Filter /FlateDecode /Length {} >>\nstream\n",
                xref_stm_max_obj + 1,
                index_arr_parts.join(" "),
                xref_stm_compressed.len()
            )
            .as_bytes(),
        );
        out.extend_from_slice(&xref_stm_compressed);
        out.extend_from_slice(b"\nendstream\nendobj\n");

        // Classic xref table with `f` compatibility stubs for compressed objects 3 and 5.
        let classic_xref_offset = out.len();
        out.extend_from_slice(b"xref\n0 7\n");
        out.extend_from_slice(b"0000000000 65535 f \n");
        for num in 1..7u32 {
            if let Some(&off) = classic_in_use.get(&num) {
                out.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
            } else {
                out.extend_from_slice(b"0000000000 65535 f \n");
            }
        }
        out.extend_from_slice(
            format!(
                "trailer\n<< /Size 8 /Root 1 0 R /XRefStm {xref_stm_offset} >>\nstartxref\n{classic_xref_offset}\n%%EOF\n"
            )
            .as_bytes(),
        );

        (out, classic_xref_offset, xref_stm_offset)
    }

    #[test]
    fn hybrid_xref_stm_resolves_compressed_objects_over_classic_free_stubs() {
        let (pdf, _, _) =
            build_hybrid_pdf_with_compressed_page_and_font(&[(12, "<< /Tag (Extra) >>")]);

        let reader = PdfDocumentReader::parse(&pdf).expect("parse hybrid PDF with /XRefStm");
        assert!(
            !reader.uses_xref_stream(),
            "topmost classic hybrid trailer must keep uses_xref_stream == false"
        );
        for stream_key in ["Type", "W", "Index", "Length", "Filter", "DecodeParms"] {
            assert!(
                !reader.trailer().contains_key(stream_key),
                "/XRefStm stream key /{stream_key} must not leak into classic trailer"
            );
        }
        assert_eq!(reader.page_count(), 1);
        assert_eq!(reader.max_xref_obj_num(), Some(12));

        let page = reader.page(&pdf, 0).expect("page 0");
        assert_eq!(page.obj_num, 3);
        let content_bytes = reader
            .read_page_content_bytes(&pdf, page)
            .expect("read page content");
        assert!(
            std::str::from_utf8(&content_bytes)
                .unwrap_or_default()
                .contains("HybridOK")
        );

        let font = reader
            .read_object(&pdf, 5)
            .expect("resolve compressed font 5");
        assert_eq!(
            font.as_dict()
                .and_then(|d| d.get("BaseFont"))
                .and_then(|v| v.as_name()),
            Some("Helvetica")
        );

        let extra = reader
            .read_object(&pdf, 12)
            .expect("resolve compressed obj 12");
        assert_eq!(
            extra
                .as_dict()
                .and_then(|d| d.get("Tag"))
                .and_then(|v| v.as_bytes()),
            Some(b"Extra".as_slice())
        );
    }

    #[test]
    fn free_tombstones_prevent_prev_resurrection_in_classic_and_stream_xrefs() {
        // Base classic revision 1 with objects 1..4 plus object 10 (to be freed) and 11 (untouched).
        let mut base = Vec::new();
        base.extend_from_slice(b"%PDF-1.5\n");
        let mut offs: BTreeMap<u32, usize> = BTreeMap::new();
        let mut push_obj = |num: u32, body: &[u8]| {
            offs.insert(num, base.len());
            base.extend_from_slice(format!("{num} 0 obj\n").as_bytes());
            base.extend_from_slice(body);
            base.extend_from_slice(b"\nendobj\n");
        };
        push_obj(1, b"<< /Type /Catalog /Pages 2 0 R >>");
        push_obj(2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        push_obj(
            3,
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R >>",
        );
        push_obj(4, b"<< /Length 0 >>\nstream\n\nendstream");
        push_obj(10, b"<< /Obsolete (Rev1) >>");
        push_obj(11, b"<< /Keep (Rev1) >>");

        let rev1_xref = base.len();
        base.extend_from_slice(b"xref\n0 5\n0000000000 65535 f \n");
        for num in 1..=4u32 {
            base.extend_from_slice(format!("{:010} 00000 n \n", offs[&num]).as_bytes());
        }
        base.extend_from_slice(
            format!(
                "10 2\n{:010} 00000 n \n{:010} 00000 n \n",
                offs[&10], offs[&11]
            )
            .as_bytes(),
        );
        base.extend_from_slice(
            format!("trailer\n<< /Size 12 /Root 1 0 R >>\nstartxref\n{rev1_xref}\n%%EOF\n")
                .as_bytes(),
        );

        // Case A: Classic rev 2 marks obj 10 as free (`f`).
        let mut classic_rev2 = base.clone();
        let rev2_xref = classic_rev2.len();
        classic_rev2.extend_from_slice(
            format!(
                "xref\n10 1\n0000000000 00001 f \ntrailer\n<< /Size 12 /Root 1 0 R /Prev {rev1_xref} >>\nstartxref\n{rev2_xref}\n%%EOF\n"
            )
            .as_bytes(),
        );
        let reader_classic = PdfDocumentReader::parse(&classic_rev2).expect("parse classic rev2");
        assert_eq!(
            reader_classic.read_object(&classic_rev2, 10),
            None,
            "classic rev 2 free tombstone must block rev 1 resurrection"
        );
        assert!(
            reader_classic.read_object(&classic_rev2, 11).is_some(),
            "untouched rev 1 object must still resolve"
        );

        // Case B: XRef stream rev 2 marks obj 10 as Type 0 free.
        let mut stream_rev2 = base.clone();
        let rev2_stm_off = stream_rev2.len();
        let mut stm_raw = Vec::new();
        // Obj 10: Type 0 (free)
        stm_raw.push(0u8);
        stm_raw.extend_from_slice(&0u32.to_be_bytes());
        stm_raw.extend_from_slice(&1u16.to_be_bytes());
        // Obj 12: Type 1 (this XRef stream itself)
        stm_raw.push(1u8);
        stm_raw.extend_from_slice(&(rev2_stm_off as u32).to_be_bytes());
        stm_raw.extend_from_slice(&0u16.to_be_bytes());
        let stm_compressed = zlib_compress(&stm_raw);
        stream_rev2.extend_from_slice(
            format!(
                "12 0 obj\n<< /Type /XRef /Size 13 /Root 1 0 R /Prev {rev1_xref} /W [1 4 2] /Index [10 1 12 1] /Filter /FlateDecode /Length {} >>\nstream\n",
                stm_compressed.len()
            )
            .as_bytes(),
        );
        stream_rev2.extend_from_slice(&stm_compressed);
        stream_rev2.extend_from_slice(
            format!("\nendstream\nendobj\nstartxref\n{rev2_stm_off}\n%%EOF\n").as_bytes(),
        );
        let reader_stream = PdfDocumentReader::parse(&stream_rev2).expect("parse stream rev2");
        assert_eq!(
            reader_stream.read_object(&stream_rev2, 10),
            None,
            "xref stream Type 0 free tombstone must block rev 1 resurrection"
        );
        assert!(reader_stream.read_object(&stream_rev2, 11).is_some());

        // Case C: Classic rev 2 marks obj 12 as free when rev 1 had obj 12 compressed in /XRefStm.
        let (mut hybrid_rev2, hybrid_rev1_xref, _) =
            build_hybrid_pdf_with_compressed_page_and_font(&[(12, "<< /Tag (ToDelete) >>")]);
        let rev2_off = hybrid_rev2.len();
        hybrid_rev2.extend_from_slice(
            format!(
                "xref\n12 1\n0000000000 00001 f \ntrailer\n<< /Size 13 /Root 1 0 R /Prev {hybrid_rev1_xref} >>\nstartxref\n{rev2_off}\n%%EOF\n"
            )
            .as_bytes(),
        );
        let reader_hybrid_del =
            PdfDocumentReader::parse(&hybrid_rev2).expect("parse hybrid rev2 with deletion");
        assert_eq!(
            reader_hybrid_del.read_object(&hybrid_rev2, 12),
            None,
            "newer revision free tombstone must block older revision /XRefStm object"
        );
        assert!(
            reader_hybrid_del.read_object(&hybrid_rev2, 5).is_some(),
            "untouched older revision /XRefStm font must still resolve"
        );
    }

    #[test]
    fn hybrid_xref_stm_cyclic_offset_terminates_safely() {
        let mut pdf = Vec::new();
        pdf.extend_from_slice(b"%PDF-1.5\n");
        let off1 = pdf.len();
        pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        let off2 = pdf.len();
        pdf.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        let off3 = pdf.len();
        pdf.extend_from_slice(
            b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R >>\nendobj\n",
        );
        let off4 = pdf.len();
        pdf.extend_from_slice(b"4 0 obj\n<< /Length 0 >>\nstream\n\nendstream\nendobj\n");
        let xref_off = pdf.len();
        pdf.extend_from_slice(
            format!(
                "xref\n0 5\n0000000000 65535 f \n{off1:010} 00000 n \n{off2:010} 00000 n \n{off3:010} 00000 n \n{off4:010} 00000 n \ntrailer\n<< /Size 5 /Root 1 0 R /XRefStm {xref_off} /Prev {xref_off} >>\nstartxref\n{xref_off}\n%%EOF\n"
            )
            .as_bytes(),
        );

        let reader =
            PdfDocumentReader::parse(&pdf).expect("cyclic /XRefStm and /Prev must terminate");
        assert_eq!(reader.page_count(), 1);
    }

    #[test]
    fn damaged_xref_with_only_free_object_zero_triggers_heuristic_recovery() {
        let mut pdf = Vec::new();
        pdf.extend_from_slice(b"%PDF-1.4\n");
        pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        pdf.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        pdf.extend_from_slice(
            b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R >>\nendobj\n",
        );
        pdf.extend_from_slice(b"4 0 obj\n<< /Length 0 >>\nstream\n\nendstream\nendobj\n");
        let xref_off = pdf.len();
        pdf.extend_from_slice(
            format!(
                "xref\n0 1\n0000000000 65535 f \ntrailer\n<< /Size 1 >>\nstartxref\n{xref_off}\n%%EOF\n"
            )
            .as_bytes(),
        );

        let reader = PdfDocumentReader::parse(&pdf)
            .expect("damaged xref with only free object 0 must fall back to heuristic scan");
        assert_eq!(reader.page_count(), 1);
        assert_eq!(reader.page(&pdf, 0).expect("page 0").obj_num, 3);
    }

    #[test]
    fn xref_negative_and_oversized_w_and_eof_hang_return_err_fast() {
        // Case 1: /W [-1 2 0] XRef stream -> must not panic
        let xref_neg_w = b"%PDF-1.5\n1 0 obj\n<< /Type /XRef /Size 2 /W [-1 2 0] /Length 4 >>\nstream\n\x01\x00\x00\x00\nendstream\nendobj\nstartxref\n9\n%%EOF\n";
        assert!(PdfSession::open(Arc::new(VecByteSource(xref_neg_w.to_vec())), None).is_err());

        // Case 2: /W [9 2 0] oversized field width -> must not panic
        let xref_big_w = b"%PDF-1.5\n1 0 obj\n<< /Type /XRef /Size 2 /W [9 2 0] /Length 12 >>\nstream\n\x00\x00\x00\x00\x00\x00\x00\x00\x01\x00\x00\x00\nendstream\nendobj\nstartxref\n9\n%%EOF\n";
        assert!(PdfSession::open(Arc::new(VecByteSource(xref_big_w.to_vec())), None).is_err());

        // Case 3: Classic xref count=4294967295 truncated at EOF -> must terminate immediately
        let xref_hang =
            b"%PDF-1.4\nxref\n0 4294967295\ntrailer\n<< /Size 1 >>\nstartxref\n9\n%%EOF\n";
        assert!(PdfSession::open(Arc::new(VecByteSource(xref_hang.to_vec())), None).is_err());

        // Case 4: ObjStm with negative /First or negative rel_off -> must return None safely
        let mut neg_objstm = Vec::new();
        neg_objstm.extend_from_slice(b"%PDF-1.5\n");
        let off1 = neg_objstm.len();
        neg_objstm.extend_from_slice(
            b"1 0 obj\n<< /Type /ObjStm /N 1 /First -5 /Length 8 >>\nstream\n2 -10 ()\nendstream\nendobj\n",
        );
        let xref_off = neg_objstm.len();
        let mut raw_xref = Vec::new();
        // obj 0 free, obj 1 in-use, obj 2 compressed in obj 1 index 0
        raw_xref.extend_from_slice(&[0, 0, 0, 0, 0, 0, 0]);
        raw_xref.push(1);
        raw_xref.extend_from_slice(&(off1 as u32).to_be_bytes());
        raw_xref.extend_from_slice(&0u16.to_be_bytes());
        raw_xref.push(2);
        raw_xref.extend_from_slice(&1u32.to_be_bytes());
        raw_xref.extend_from_slice(&0u16.to_be_bytes());
        neg_objstm.extend_from_slice(
            format!(
                "3 0 obj\n<< /Type /XRef /Size 4 /W [1 4 2] /Root 2 0 R /Length {} >>\nstream\n",
                raw_xref.len()
            )
            .as_bytes(),
        );
        neg_objstm.extend_from_slice(&raw_xref);
        neg_objstm.extend_from_slice(
            format!("\nendstream\nendobj\nstartxref\n{xref_off}\n%%EOF\n").as_bytes(),
        );
        assert!(PdfDocumentReader::parse(&neg_objstm).is_err());
    }

    #[test]
    fn cumulative_page_content_stream_budget_rejects_repeated_flate_bomb() {
        use flate2::{Compression, write::ZlibEncoder};
        use std::io::Write;

        // One 16 MiB FlateDecode stream of spaces referenced 16 times in /Contents (256 MiB total).
        let mut enc = ZlibEncoder::new(Vec::new(), Compression::fast());
        let chunk_1m = vec![b' '; 1024 * 1024];
        for _ in 0..16 {
            enc.write_all(&chunk_1m).expect("compress spaces");
        }
        let compressed = enc.finish().expect("finish zlib");

        let refs = std::iter::repeat_n("4 0 R", 16)
            .collect::<Vec<_>>()
            .join(" ");
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                format!(
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents [{refs}] >>"
                )
                .into_bytes(),
            ),
            (
                4,
                crate::test_pdf_builder::stream_obj("/Filter /FlateDecode", &compressed),
            ),
        ]);

        let reader = PdfDocumentReader::parse(&pdf).expect("parse bomb PDF structure");
        let page = reader.page(&pdf, 0).expect("page 0");
        let res = reader.read_page_content_bytes(&pdf, page);
        assert!(
            matches!(res, Err(PdfError::InvalidPdf(_))),
            "expected InvalidPdf on 256 MiB cumulative content stream, got {res:?}"
        );

        let mut session =
            PdfSession::open(Arc::new(VecByteSource(pdf)), None).expect("open bomb session");
        let list_res = session.list_text_nodes(0);
        assert!(
            matches!(list_res, Err(PdfError::InvalidPdf(_))),
            "expected InvalidPdf from list_text_nodes(0), got {list_res:?}"
        );
    }

    #[test]
    fn deep_cos_nesting_and_self_referential_objstm_do_not_stack_overflow() {
        // Case 1: 20,000-level nested array
        let mut nested_array_pdf = b"%PDF-1.4\n1 0 obj\n".to_vec();
        nested_array_pdf.resize(nested_array_pdf.len() + 20_000, b'[');
        nested_array_pdf.resize(nested_array_pdf.len() + 20_000, b']');
        nested_array_pdf.extend_from_slice(b"\nendobj\n%%EOF\n");
        let mut lex = Lexer::new(&nested_array_pdf, b"%PDF-1.4\n1 0 obj\n".len());
        assert!(lex.read_object().is_none());
        assert!(PdfSession::open(Arc::new(VecByteSource(nested_array_pdf)), None).is_err());

        // Case 2: Deeply nested dictionaries
        let mut nested_dict = Vec::new();
        for _ in 0..300 {
            nested_dict.extend_from_slice(b"<< /A ");
        }
        nested_dict.extend_from_slice(b"1");
        for _ in 0..300 {
            nested_dict.extend_from_slice(b" >>");
        }
        let mut dict_lex = Lexer::new(&nested_dict, 0);
        assert!(dict_lex.read_object().is_none());

        // Case 3: self-referential compressed ObjStm (Type-2 entry [2, 1, 0] for obj 1)
        let mut cyclic_xref_pdf = Vec::new();
        cyclic_xref_pdf.extend_from_slice(b"%PDF-1.5\n");
        let xref_off = cyclic_xref_pdf.len();
        let raw_xref: [u8; 6] = [0, 0, 0, 2, 1, 0]; // obj 0 free, obj 1 compressed in obj 1 idx 0
        cyclic_xref_pdf.extend_from_slice(
            format!(
                "2 0 obj\n<< /Type /XRef /Size 2 /W [1 1 1] /Root 1 0 R /Length {} >>\nstream\n",
                raw_xref.len()
            )
            .as_bytes(),
        );
        cyclic_xref_pdf.extend_from_slice(&raw_xref);
        cyclic_xref_pdf.extend_from_slice(
            format!("\nendstream\nendobj\nstartxref\n{xref_off}\n%%EOF\n").as_bytes(),
        );
        assert!(PdfSession::open(Arc::new(VecByteSource(cyclic_xref_pdf)), None).is_err());
    }

    #[test]
    fn lexer_content_stream_mode_skips_indirect_ref_and_stream_lookahead() {
        // General COS mode parses `0 0 R` as CosValue::Ref(0, 0)
        let mut cos_lex = Lexer::new(b"0 0 R", 0);
        assert_eq!(cos_lex.read_object(), Some(CosValue::Ref(0, 0)));

        // Content-stream mode parses `0 0 R` as separate integers without consuming `R`
        let mut cs_lex = Lexer::new(b"0 0 R", 0);
        assert_eq!(cs_lex.read_content_object(), Some(CosValue::Int(0)));
        assert_eq!(cs_lex.read_content_object(), Some(CosValue::Int(0)));
        assert_eq!(cs_lex.read_keyword_bytes(), Some(b"R".as_slice()));

        // Nested arrays and dicts in content-stream mode also disable `N G R` lookahead
        let mut arr_lex = Lexer::new(b"[10 0 R << /K 1 0 R >>]", 0);
        let arr = arr_lex.read_content_object().expect("array");
        assert!(matches!(arr, CosValue::Array(ref items) if items.len() == 2));

        // Content-stream mode does not consume a following `stream` token after a dictionary
        let mut dict_lex = Lexer::new(b"<< /MCID 0 >> stream", 0);
        assert!(matches!(
            dict_lex.read_content_object(),
            Some(CosValue::Dict(_))
        ));
        assert_eq!(dict_lex.read_keyword_bytes(), Some(b"stream".as_slice()));
    }

    #[test]
    fn thread_local_flate_decompressor_handles_mixed_modes_corrupt_and_multithreaded() {
        use flate2::{
            Compress, Compression, FlushCompress,
            write::{DeflateEncoder, ZlibEncoder},
        };
        use std::io::Write;

        let payload_a = b"Hello zlib stream payload!".repeat(64);
        let mut zenc = ZlibEncoder::new(Vec::new(), Compression::default());
        zenc.write_all(&payload_a).unwrap();
        let zlib_bytes = zenc.finish().unwrap();

        let payload_b = b"Hello raw deflate payload!".repeat(64);
        let mut denc = DeflateEncoder::new(Vec::new(), Compression::default());
        denc.write_all(&payload_b).unwrap();
        let raw_bytes = denc.finish().unwrap();

        // Z_SYNC_FLUSH stream ending in 00 00 FF FF without BFINAL/Adler32
        let payload_c = b"Sync flush payload";
        let mut comp = Compress::new(Compression::default(), true);
        let mut sync_bytes = Vec::with_capacity(64);
        comp.compress_vec(payload_c, &mut sync_bytes, FlushCompress::Sync)
            .unwrap();
        assert!(sync_bytes.ends_with(&[0, 0, 255, 255]));

        // Alternating zlib, raw deflate, Z_SYNC_FLUSH, corrupt, then valid again
        assert_eq!(inflate_flate_stream(&zlib_bytes).unwrap(), payload_a);
        assert_eq!(inflate_flate_stream(&raw_bytes).unwrap(), payload_b);
        assert_eq!(inflate_flate_stream(&sync_bytes).unwrap(), payload_c);
        assert!(inflate_flate_stream_with_policy(b"\x78\x9c\xff\xff\xff", true, 1024).is_err());
        assert_eq!(inflate_flate_stream(&zlib_bytes).unwrap(), payload_a);

        // Multi-threaded concurrent inflation
        let handles: Vec<_> = (0..4)
            .map(|_| {
                let z = zlib_bytes.clone();
                let r = raw_bytes.clone();
                let pa = payload_a.clone();
                let pb = payload_b.clone();
                std::thread::spawn(move || {
                    for _ in 0..16 {
                        assert_eq!(inflate_flate_stream(&z).unwrap(), pa);
                        assert_eq!(inflate_flate_stream(&r).unwrap(), pb);
                    }
                })
            })
            .collect();
        for h in handles {
            h.join().expect("thread join");
        }
    }

    #[test]
    fn content_operand_arena_matches_read_content_object_equivalence() {
        let cases: &[&[u8]] = &[
            // Integers, floats, signs, exponents, and i64 overflow fallback to f64
            b"0 -42 +17 3.14159 -0.5 .25 5. 1e-4 -2.5E+3 99999999999999999999999 -99999999999999999999999",
            // Booleans and null
            b"true false null",
            // Plain and #XX-escaped names (including invalid hex after #)
            b"/F1 /DeviceRGB /Times#20New#20Roman /A#2FB#23C /Trailing# /Bad#ZZName",
            // Invalid UTF-8 bytes in plain and escaped names
            b"/Bad\xFF\xFEName /Esc#FF#FEName",
            // Unescaped, nested-paren, and escaped literal strings (octal, line continuation, specials)
            b"() (Hello world) (Nested (parens (deep)) ok) (Esc\\n\\r\\t\\b\\f\\(\\)\\\\\\101\\7\\0123\\\ncont\\\r\ncont2)",
            // Hex strings: even, odd-length, whitespace-separated, empty
            b"<> <48656C6C6F> <48 65 6C 6> <A>",
            // TJ arrays with mixed strings and numeric kerning adjustments
            b"[(Hel) -120 (lo (world)) 45.5 <576F726C64> -0.25]",
            // Inline BDC dictionaries, nested arrays/dicts, and duplicate keys
            b"<< /MCID 7 /Color 4294967040 /Kind /StrikeOut /Nested [1 [2 3] << /A (x) /A (y) >>] >>",
            // Content-stream mode skips indirect ref and stream lookahead
            b"0 0 << /MCID 0 >>",
        ];

        let mut arena = ContentOperandArena::new();
        for &input in cases {
            let mut lex_owned = Lexer::new(input, 0);
            let mut lex_arena = Lexer::new(input, 0);
            arena.clear();

            loop {
                let expected = lex_owned.read_content_object();
                let actual = lex_arena
                    .read_content_operand_into(&mut arena)
                    .map(|op| arena.to_cos_value(op));
                assert_eq!(
                    actual,
                    expected,
                    "mismatch for input {:?}",
                    String::from_utf8_lossy(input)
                );
                assert_eq!(
                    lex_arena.pos,
                    lex_owned.pos,
                    "lexer pos mismatch for input {:?}",
                    String::from_utf8_lossy(input)
                );
                if expected.is_none() {
                    break;
                }
            }
        }

        // Verify unescaped names and literal strings borrow directly from input slice
        let borrowed_input = b"/PlainName (Plain (nested) string)";
        let mut lex = Lexer::new(borrowed_input, 0);
        arena.clear();
        let name_op = lex.read_content_operand_into(&mut arena).expect("name");
        assert!(matches!(
            name_op,
            ContentOperand::Name(ContentStr::Borrowed("PlainName"))
        ));
        let str_op = lex.read_content_operand_into(&mut arena).expect("str");
        assert!(matches!(
            str_op,
            ContentOperand::Str(ContentBytes::Borrowed(b"Plain (nested) string"))
        ));

        // Verify duplicate-key dict_get returns the last value (matching BTreeMap)
        let dup_dict = b"<< /MCID 1 /MCID 99 /Kind /Underline /Kind /StrikeOut >>";
        let mut lex = Lexer::new(dup_dict, 0);
        arena.clear();
        let dict_op = lex.read_content_operand_into(&mut arena).expect("dict");
        let ContentOperand::Dict { start, len } = dict_op else {
            panic!("expected dict");
        };
        assert_eq!(
            arena.dict_get(start, len, "MCID").and_then(|v| v.as_int()),
            Some(99)
        );
        assert_eq!(
            arena
                .dict_get(start, len, "Kind")
                .and_then(|v| arena.as_name(v)),
            Some("StrikeOut")
        );
    }

    #[test]
    fn content_operand_arena_enforces_max_cos_depth() {
        let mut deep_arr = vec![b'['; MAX_COS_DEPTH + 4];
        deep_arr.push(b'1');
        deep_arr.extend(std::iter::repeat_n(b']', MAX_COS_DEPTH + 4));

        let mut lex_owned = Lexer::new(&deep_arr, 0);
        let mut lex_arena = Lexer::new(&deep_arr, 0);
        let mut arena = ContentOperandArena::new();
        assert_eq!(lex_owned.read_content_object(), None);
        assert_eq!(lex_arena.read_content_operand_into(&mut arena), None);
        assert!(arena.is_empty());

        let mut deep_dict = Vec::new();
        for _ in 0..=MAX_COS_DEPTH + 2 {
            deep_dict.extend_from_slice(b"<< /K ");
        }
        deep_dict.push(b'1');
        for _ in 0..=MAX_COS_DEPTH + 2 {
            deep_dict.extend_from_slice(b" >>");
        }
        let mut lex_owned = Lexer::new(&deep_dict, 0);
        let mut lex_arena = Lexer::new(&deep_dict, 0);
        arena.clear();
        assert_eq!(lex_owned.read_content_object(), None);
        assert_eq!(lex_arena.read_content_operand_into(&mut arena), None);
        assert!(arena.is_empty());

        // Exactly at MAX_COS_DEPTH should succeed in both
        let mut ok_arr = vec![b'['; MAX_COS_DEPTH];
        ok_arr.push(b'7');
        ok_arr.extend(std::iter::repeat_n(b']', MAX_COS_DEPTH));
        let mut lex_owned = Lexer::new(&ok_arr, 0);
        let mut lex_arena = Lexer::new(&ok_arr, 0);
        arena.clear();
        let expected = lex_owned.read_content_object();
        let actual = lex_arena
            .read_content_operand_into(&mut arena)
            .map(|op| arena.to_cos_value(op));
        assert!(expected.is_some());
        assert_eq!(actual, expected);
    }

    #[test]
    fn page_tree_multi_level_preserves_order_and_inherited_attributes() {
        // Tree layout:
        //   2 (/Pages, MediaBox [0 0 600 800], Rotate 90, Resources /Font << /F1 10 0 R >>)
        //     ├── 3 (/Pages, CropBox [10 10 590 790], Resources /Font << /F2 11 0 R >>)
        //     │     ├── 4 (/Page, Resources /Font << /F3 12 0 R >>)
        //     │     └── 5 (/Page, Rotate 180)
        //     └── 6 (/Page, MediaBox [0 0 400 500])
        let objects = vec![
            (1, "<< /Type /Catalog /Pages 2 0 R >>".to_string()),
            (
                2,
                "<< /Type /Pages /Kids [3 0 R 6 0 R] /Count 3 /MediaBox [0 0 600 800] /Rotate 90 /Resources << /Font << /F1 10 0 R >> >> >>".to_string(),
            ),
            (
                3,
                "<< /Type /Pages /Kids [4 0 R 5 0 R] /Count 2 /CropBox [10 10 590 790] /Resources << /Font << /F2 11 0 R >> >> >>".to_string(),
            ),
            (
                4,
                "<< /Type /Page /Parent 3 0 R /Resources << /Font << /F3 12 0 R >> >> >>".to_string(),
            ),
            (5, "<< /Type /Page /Parent 3 0 R /Rotate 180 >>".to_string()),
            (
                6,
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 500] >>".to_string(),
            ),
            (
                10,
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_string(),
            ),
            (
                11,
                "<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>".to_string(),
            ),
            (
                12,
                "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman >>".to_string(),
            ),
        ];
        let pdf = crate::test_pdf_builder::build_pdf_with_options(
            objects
                .into_iter()
                .map(|(n, b)| (n, b.into_bytes()))
                .collect(),
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                ..Default::default()
            },
        );
        let reader = PdfDocumentReader::parse(&pdf).expect("valid multi-level page tree");
        assert_eq!(reader.page_count(), 3);

        // Verify left-to-right pre-order traversal: obj 4, obj 5, obj 6
        let p0 = reader.page(&pdf, 0).expect("page 0");
        assert_eq!(p0.obj_num, 4);
        assert_eq!(p0.page_index, 0);
        assert_eq!(p0.media_box, [0.0, 0.0, 600.0, 800.0]);
        assert_eq!(p0.crop_box, [10.0, 10.0, 590.0, 790.0]);
        assert_eq!(p0.rotate_deg, 90);
        let p0_fonts = p0
            .resources
            .get("Font")
            .and_then(|v| v.as_dict())
            .expect("merged Font dict on page 0");
        assert_eq!(p0_fonts.get("F1"), Some(&CosValue::Ref(10, 0)));
        assert_eq!(p0_fonts.get("F2"), Some(&CosValue::Ref(11, 0)));
        assert_eq!(p0_fonts.get("F3"), Some(&CosValue::Ref(12, 0)));

        let p1 = reader.page(&pdf, 1).expect("page 1");
        assert_eq!(p1.obj_num, 5);
        assert_eq!(p1.page_index, 1);
        assert_eq!(p1.media_box, [0.0, 0.0, 600.0, 800.0]);
        assert_eq!(p1.crop_box, [10.0, 10.0, 590.0, 790.0]);
        assert_eq!(p1.rotate_deg, 180);
        let p1_fonts = p1
            .resources
            .get("Font")
            .and_then(|v| v.as_dict())
            .expect("merged Font dict on page 1");
        assert_eq!(p1_fonts.get("F1"), Some(&CosValue::Ref(10, 0)));
        assert_eq!(p1_fonts.get("F2"), Some(&CosValue::Ref(11, 0)));
        assert!(!p1_fonts.contains_key("F3"));

        let p2 = reader.page(&pdf, 2).expect("page 2");
        assert_eq!(p2.obj_num, 6);
        assert_eq!(p2.page_index, 2);
        assert_eq!(p2.media_box, [0.0, 0.0, 400.0, 500.0]);
        assert_eq!(p2.crop_box, [0.0, 0.0, 400.0, 500.0]);
        assert_eq!(p2.rotate_deg, 90);
        let p2_fonts = p2
            .resources
            .get("Font")
            .and_then(|v| v.as_dict())
            .expect("inherited Font dict on page 2");
        assert_eq!(p2_fonts.get("F1"), Some(&CosValue::Ref(10, 0)));
        assert!(!p2_fonts.contains_key("F2"));
    }

    #[test]
    fn page_tree_cyclic_nodes_terminate_cleanly() {
        // 2 -> 3 -> [2 (cycle back to root), 4 (valid leaf page)]
        let objects = vec![
            (1, "<< /Type /Catalog /Pages 2 0 R >>".to_string()),
            (2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_string()),
            (
                3,
                "<< /Type /Pages /Kids [2 0 R 4 0 R] /Count 1 >>".to_string(),
            ),
            (
                4,
                "<< /Type /Page /Parent 3 0 R /MediaBox [0 0 612 792] >>".to_string(),
            ),
        ];
        let pdf = crate::test_pdf_builder::build_pdf_with_options(
            objects
                .into_iter()
                .map(|(n, b)| (n, b.into_bytes()))
                .collect(),
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                ..Default::default()
            },
        );
        let reader = PdfDocumentReader::parse(&pdf).expect("cyclic page tree should terminate");
        assert_eq!(reader.page_count(), 1);
        assert_eq!(reader.page(&pdf, 0).expect("page 0").obj_num, 4);
    }

    #[test]
    fn page_tree_depth_boundary_and_deep_linear_chain_rejected_without_stack_overflow() {
        fn build_linear_pages_chain(pages_depth: u32) -> Vec<u8> {
            let total_objs = pages_depth + 2; // 1: Catalog, 2..=(pages_depth+1): /Pages, (pages_depth+2): /Page
            let mut objects = Vec::with_capacity(total_objs as usize);
            objects.push((1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()));
            for obj_num in 2..=(pages_depth + 1) {
                let next = obj_num + 1;
                objects.push((
                    obj_num,
                    format!("<< /Type /Pages /Kids [{next} 0 R] /Count 1 >>").into_bytes(),
                ));
            }
            objects.push((
                pages_depth + 2,
                b"<< /Type /Page /MediaBox [0 0 612 792] >>".to_vec(),
            ));
            crate::test_pdf_builder::build_pdf_with_options(
                objects,
                crate::test_pdf_builder::PdfBuildOptions {
                    version: "1.7",
                    ..Default::default()
                },
            )
        }

        // Exactly MAX_PAGE_TREE_DEPTH /Pages nodes -> leaf /Page sits at depth == MAX_PAGE_TREE_DEPTH (allowed).
        let ok_pdf = build_linear_pages_chain(MAX_PAGE_TREE_DEPTH as u32);
        let reader =
            PdfDocumentReader::parse(&ok_pdf).expect("chain at MAX_PAGE_TREE_DEPTH should parse");
        assert_eq!(reader.page_count(), 1);

        // One deeper -> leaf /Page sits at depth == MAX_PAGE_TREE_DEPTH + 1 (rejected).
        let over_limit_pdf = build_linear_pages_chain((MAX_PAGE_TREE_DEPTH + 1) as u32);
        assert!(matches!(
            PdfDocumentReader::parse(&over_limit_pdf),
            Err(PdfError::InvalidPdf(_))
        ));

        // 15,000-deep linear /Pages chain must return Err(PdfError::InvalidPdf(_)) without stack overflow.
        let deep_pdf = build_linear_pages_chain(15_000);
        assert!(matches!(
            PdfDocumentReader::parse(&deep_pdf),
            Err(PdfError::InvalidPdf(_))
        ));
        let source: Arc<dyn ByteSource> = Arc::new(VecByteSource(deep_pdf));
        assert!(matches!(
            PdfSession::open(source, None),
            Err(PdfError::InvalidPdf(_))
        ));
    }

    #[test]
    fn page_tree_enforces_max_node_limit() {
        // Single /Pages node with MAX_PAGE_TREE_NODES references in /Kids exceeds total visited node cap (1 root + MAX_PAGE_TREE_NODES kids).
        let mut kids = String::with_capacity(MAX_PAGE_TREE_NODES * 6);
        for _ in 0..MAX_PAGE_TREE_NODES {
            kids.push_str("3 0 R ");
        }
        let objects = vec![
            (1, "<< /Type /Catalog /Pages 2 0 R >>".to_string()),
            (
                2,
                format!("<< /Type /Pages /Kids [{kids}] /Count {MAX_PAGE_TREE_NODES} >>"),
            ),
            (
                3,
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>".to_string(),
            ),
        ];
        let pdf = crate::test_pdf_builder::build_pdf_with_options(
            objects
                .into_iter()
                .map(|(n, b)| (n, b.into_bytes()))
                .collect(),
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                ..Default::default()
            },
        );
        assert!(matches!(
            PdfDocumentReader::parse(&pdf),
            Err(PdfError::InvalidPdf(_))
        ));
    }

    #[test]
    fn stream_length_overflow_and_negative_values_advance_monotonically() {
        let extreme_lengths: [i64; 4] = [u32::MAX as i64, i64::MAX, -1, i64::MIN];

        for length in extreme_lengths {
            // 1. Direct Lexer::read_object check (and inside an array to exercise read_array_impl)
            let stream_src = format!("<< /Length {length} >>\nstream\nBT ET\nendstream\n");
            let stream_bytes = stream_src.as_bytes();
            let mut lex = Lexer::new(stream_bytes, 0);
            let start_pos = lex.pos;
            let obj = lex.read_object().expect("stream object");
            assert!(
                lex.pos > start_pos && lex.pos <= stream_bytes.len(),
                "Lexer::pos must advance monotonically for /Length {length}: pos={}, len={}",
                lex.pos,
                stream_bytes.len()
            );
            match obj {
                CosValue::Stream {
                    data_range: (s, e), ..
                } => {
                    assert!(s <= e && e <= stream_bytes.len());
                    assert!(lex.pos >= e);
                    if usize::try_from(length).is_err() {
                        assert_eq!(&stream_bytes[s..e], b"BT ET");
                    } else {
                        assert_eq!(e, stream_bytes.len());
                        assert_eq!(lex.pos, stream_bytes.len());
                    }
                }
                other => panic!("expected CosValue::Stream for /Length {length}, got {other:?}"),
            }

            let arr_src = format!("[<< /Length {length} >>\nstream\nBT ET\nendstream]");
            let arr_bytes = arr_src.as_bytes();
            let mut arr_lex = Lexer::new(arr_bytes, 0);
            let arr_obj = arr_lex.read_object().expect("array with stream");
            assert!(arr_lex.pos > 0 && arr_lex.pos <= arr_bytes.len());
            assert!(matches!(arr_obj, CosValue::Array(ref items) if items.len() == 1));

            // 2. scan_indirect_objects_heuristic check on an xref-less PDF
            let pdf_no_xref = format!(
                "%PDF-1.4\n\
                 1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n\
                 2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n\
                 3 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 4 0 R /MediaBox [0 0 612 792] >>\nendobj\n\
                 4 0 obj\n<< /Length {length} >>\nstream\nBT ET\nendstream\nendobj\n\
                 %%EOF\n"
            );
            let pdf_bytes = pdf_no_xref.as_bytes();
            let mut xref = HashMap::new();
            let mut trailer = BTreeMap::new();
            scan_indirect_objects_heuristic(pdf_bytes, &mut xref, &mut trailer, false)
                .expect("heuristic scan should succeed for small PDF");
            assert!(xref.contains_key(&1));
            assert!(xref.contains_key(&4));
            assert_eq!(trailer.get("Root"), Some(&CosValue::Ref(1, 0)));

            // 3. PdfDocumentReader::parse + get_object check
            let reader = PdfDocumentReader::parse(pdf_bytes).unwrap_or_else(|e| {
                panic!("PdfDocumentReader::parse failed for /Length {length}: {e:?}")
            });
            let stream_val = reader
                .read_object(pdf_bytes, 4)
                .unwrap_or_else(|| panic!("read_object(4) returned None for /Length {length}"));
            match stream_val {
                CosValue::Stream {
                    data_range: (s, e), ..
                } => {
                    assert!(s <= e && e <= pdf_bytes.len());
                    if usize::try_from(length).is_err() {
                        assert_eq!(&pdf_bytes[s..e], b"BT ET");
                    } else {
                        assert_eq!(e, pdf_bytes.len());
                    }
                }
                other => panic!(
                    "expected CosValue::Stream from PdfDocumentReader for /Length {length}, got {other:?}"
                ),
            }
        }

        // Negative /Length without an endstream marker should also clamp cleanly to EOF
        let truncated = b"<< /Length -5 >>\nstream\nBT ET";
        let mut lex = Lexer::new(truncated, 0);
        let obj = lex.read_object().expect("truncated stream");
        assert_eq!(lex.pos, truncated.len());
        assert!(matches!(
            obj,
            CosValue::Stream { data_range: (s, e), .. } if s <= e && e == truncated.len()
        ));
    }

    #[test]
    fn xref_stream_excessive_entries_rejected_without_heuristic_fallback() {
        use flate2::{Compression, write::ZlibEncoder};
        use std::io::Write as _;

        let mut pdf = Vec::new();
        pdf.extend_from_slice(b"%PDF-1.5\n");
        let off1 = pdf.len();
        pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        let off2 = pdf.len();
        pdf.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        let off3 = pdf.len();
        pdf.extend_from_slice(
            b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n",
        );

        let mut raw_xref = Vec::with_capacity(3 + 4_000_000);
        raw_xref.extend_from_slice(&[off1 as u8, off2 as u8, off3 as u8]);
        raw_xref.resize(3 + 4_000_000, 0u8);

        let mut enc = ZlibEncoder::new(Vec::new(), Compression::best());
        enc.write_all(&raw_xref).expect("zlib write");
        let compressed = enc.finish().expect("zlib finish");

        let xref_off = pdf.len();
        pdf.extend_from_slice(
            format!(
                "4 0 obj\n<< /Type /XRef /Root 1 0 R /Size 4000100 /W [0 1 0] /Index [1 3 100 4000000] /Filter /FlateDecode /Length {} >>\nstream\n",
                compressed.len()
            )
            .as_bytes(),
        );
        pdf.extend_from_slice(&compressed);
        pdf.extend_from_slice(
            format!("\nendstream\nendobj\nstartxref\n{xref_off}\n%%EOF\n").as_bytes(),
        );

        assert!(matches!(
            PdfDocumentReader::parse(&pdf),
            Err(PdfError::InvalidPdf(_))
        ));
        let source: Arc<dyn ByteSource> = Arc::new(VecByteSource(pdf));
        assert!(matches!(
            PdfSession::open(source, None),
            Err(PdfError::InvalidPdf(_))
        ));
    }

    #[test]
    fn xref_stream_exceeding_decompressed_byte_budget_rejected() {
        use flate2::{Compression, write::ZlibEncoder};
        use std::io::Write as _;

        let mut pdf = Vec::new();
        pdf.extend_from_slice(b"%PDF-1.5\n");
        let off1 = pdf.len();
        pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        let off2 = pdf.len();
        pdf.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        let off3 = pdf.len();
        pdf.extend_from_slice(
            b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n",
        );

        // Small /Index count passes entry check, but inflated payload exceeds MAX_XREF_STREAM_BYTES.
        let mut enc = ZlibEncoder::new(Vec::new(), Compression::fast());
        enc.write_all(&[off1 as u8, off2 as u8, off3 as u8])
            .expect("zlib header write");
        let zeros = vec![0u8; 64 * 1024];
        let mut written = 3usize;
        while written <= MAX_XREF_STREAM_BYTES {
            enc.write_all(&zeros).expect("zlib chunk write");
            written += zeros.len();
        }
        let compressed = enc.finish().expect("zlib finish");

        let xref_off = pdf.len();
        pdf.extend_from_slice(
            format!(
                "4 0 obj\n<< /Type /XRef /Root 1 0 R /Size 4 /W [0 1 0] /Index [1 3] /Filter /FlateDecode /Length {} >>\nstream\n",
                compressed.len()
            )
            .as_bytes(),
        );
        pdf.extend_from_slice(&compressed);
        pdf.extend_from_slice(
            format!("\nendstream\nendobj\nstartxref\n{xref_off}\n%%EOF\n").as_bytes(),
        );

        assert!(matches!(
            PdfDocumentReader::parse(&pdf),
            Err(PdfError::InvalidPdf(_))
        ));
    }

    #[test]
    fn classic_xref_excessive_entries_rejected_without_heuristic_fallback() {
        let mut pdf = Vec::new();
        pdf.extend_from_slice(b"%PDF-1.4\n");
        let off1 = pdf.len();
        pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        let off2 = pdf.len();
        pdf.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        let off3 = pdf.len();
        pdf.extend_from_slice(
            b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n",
        );
        let xref_off = pdf.len();
        let over_limit = MAX_XREF_ENTRIES + 1;
        pdf.extend_from_slice(
            format!(
                "xref\n0 4\n0000000000 65535 f \n{off1:010} 00000 n \n{off2:010} 00000 n \n{off3:010} 00000 n \n100 {over_limit}\ntrailer\n<< /Size {over_limit} /Root 1 0 R >>\nstartxref\n{xref_off}\n%%EOF\n"
            )
            .as_bytes(),
        );

        assert!(matches!(
            PdfDocumentReader::parse(&pdf),
            Err(PdfError::InvalidPdf(_))
        ));
        let source: Arc<dyn ByteSource> = Arc::new(VecByteSource(pdf));
        assert!(matches!(
            PdfSession::open(source, None),
            Err(PdfError::InvalidPdf(_))
        ));
    }

    #[test]
    fn xref_prev_chain_depth_boundary_enforced() {
        fn build_prev_chain_pdf(revisions: usize) -> Vec<u8> {
            use std::fmt::Write as _;

            let mut pdf = Vec::new();
            pdf.extend_from_slice(b"%PDF-1.4\n");
            let off1 = pdf.len();
            pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
            let off2 = pdf.len();
            pdf.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
            let off3 = pdf.len();
            pdf.extend_from_slice(
                b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n",
            );

            let mut prev_xref = pdf.len();
            let mut buf = String::new();
            let _ = write!(
                buf,
                "xref\n0 4\n0000000000 65535 f \n{off1:010} 00000 n \n{off2:010} 00000 n \n{off3:010} 00000 n \ntrailer\n<< /Size 4 /Root 1 0 R >>\n"
            );
            pdf.extend_from_slice(buf.as_bytes());

            for _ in 1..revisions {
                let this_xref = pdf.len();
                buf.clear();
                let _ = write!(
                    buf,
                    "xref\n3 1\n{off3:010} 00000 n \ntrailer\n<< /Size 4 /Root 1 0 R /Prev {prev_xref} >>\n"
                );
                pdf.extend_from_slice(buf.as_bytes());
                prev_xref = this_xref;
            }

            buf.clear();
            let _ = write!(buf, "startxref\n{prev_xref}\n%%EOF\n");
            pdf.extend_from_slice(buf.as_bytes());
            pdf
        }

        // Exactly MAX_XREF_CHAIN_DEPTH revisions should succeed.
        let ok_pdf = build_prev_chain_pdf(MAX_XREF_CHAIN_DEPTH);
        let reader =
            PdfDocumentReader::parse(&ok_pdf).expect("chain at MAX_XREF_CHAIN_DEPTH should parse");
        assert_eq!(reader.page_count(), 1);

        // One deeper than MAX_XREF_CHAIN_DEPTH must fail closed.
        let over_limit_pdf = build_prev_chain_pdf(MAX_XREF_CHAIN_DEPTH + 1);
        assert!(matches!(
            PdfDocumentReader::parse(&over_limit_pdf),
            Err(PdfError::InvalidPdf(_))
        ));
        let source: Arc<dyn ByteSource> = Arc::new(VecByteSource(over_limit_pdf));
        assert!(matches!(
            PdfSession::open(source, None),
            Err(PdfError::InvalidPdf(_))
        ));
    }

    #[test]
    fn indirect_stream_length_resolves_valid_and_falls_back_on_edge_cases() {
        // 1. Valid indirect /Length: stream payload contains literal `endstream` bytes so
        //    only the indirect /Length fast path can return the full payload.
        let tricky_payload = b"prefix endstream suffix";
        let pdf_valid = crate::test_pdf_builder::build_pdf_with_options(
            vec![
                (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
                (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
                (
                    3,
                    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R >>"
                        .to_vec(),
                ),
                (
                    4,
                    format!(
                        "<< /Length 5 0 R >>\nstream\n{}\nendstream",
                        std::str::from_utf8(tricky_payload).unwrap()
                    )
                    .into_bytes(),
                ),
                (5, tricky_payload.len().to_string().into_bytes()),
            ],
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                ..Default::default()
            },
        );
        let reader_valid = PdfDocumentReader::parse(&pdf_valid).expect("parse valid indirect len");
        match reader_valid.read_object(&pdf_valid, 4) {
            Some(CosValue::Stream {
                data_range: (s, e), ..
            }) => {
                assert_eq!(
                    &pdf_valid[s..e],
                    tricky_payload,
                    "indirect /Length must slice exact payload even when `endstream` appears inside"
                );
            }
            other => panic!("expected Stream, got {other:?}"),
        }

        // 2. Fallback cases: negative, non-integer, missing/free xref, out-of-bounds,
        //    cyclic indirect ref, and mismatched `endstream` offset must all fall back cleanly.
        let fallback_payload = b"BT ET";
        let fallback_cases: &[(&str, Vec<(u32, String)>)] = &[
            (
                "negative_length",
                vec![
                    (1, "<< /Type /Catalog /Pages 2 0 R >>".to_string()),
                    (2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_string()),
                    (
                        3,
                        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>".to_string(),
                    ),
                    (
                        4,
                        format!(
                            "<< /Length 5 0 R >>\nstream\n{}endstream",
                            std::str::from_utf8(fallback_payload).unwrap()
                        ),
                    ),
                    (5, "-10".to_string()),
                ],
            ),
            (
                "non_integer_length",
                vec![
                    (1, "<< /Type /Catalog /Pages 2 0 R >>".to_string()),
                    (2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_string()),
                    (
                        3,
                        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>".to_string(),
                    ),
                    (
                        4,
                        format!(
                            "<< /Length 5 0 R >>\nstream\n{}endstream",
                            std::str::from_utf8(fallback_payload).unwrap()
                        ),
                    ),
                    (5, "/NotAnInt".to_string()),
                ],
            ),
            (
                "missing_xref_length",
                vec![
                    (1, "<< /Type /Catalog /Pages 2 0 R >>".to_string()),
                    (2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_string()),
                    (
                        3,
                        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>".to_string(),
                    ),
                    (
                        4,
                        format!(
                            "<< /Length 99 0 R >>\nstream\n{}endstream",
                            std::str::from_utf8(fallback_payload).unwrap()
                        ),
                    ),
                ],
            ),
            (
                "out_of_bounds_length",
                vec![
                    (1, "<< /Type /Catalog /Pages 2 0 R >>".to_string()),
                    (2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_string()),
                    (
                        3,
                        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>".to_string(),
                    ),
                    (
                        4,
                        format!(
                            "<< /Length 5 0 R >>\nstream\n{}endstream",
                            std::str::from_utf8(fallback_payload).unwrap()
                        ),
                    ),
                    (5, "9999999".to_string()),
                ],
            ),
            (
                "cyclic_indirect_length",
                vec![
                    (1, "<< /Type /Catalog /Pages 2 0 R >>".to_string()),
                    (2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_string()),
                    (
                        3,
                        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>".to_string(),
                    ),
                    (
                        4,
                        format!(
                            "<< /Length 5 0 R >>\nstream\n{}endstream",
                            std::str::from_utf8(fallback_payload).unwrap()
                        ),
                    ),
                    (5, "5 0 R".to_string()),
                ],
            ),
            (
                "mismatched_endstream_length",
                vec![
                    (1, "<< /Type /Catalog /Pages 2 0 R >>".to_string()),
                    (2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_string()),
                    (
                        3,
                        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>".to_string(),
                    ),
                    (
                        4,
                        format!(
                            "<< /Length 5 0 R >>\nstream\n{}endstream",
                            std::str::from_utf8(fallback_payload).unwrap()
                        ),
                    ),
                    (5, "2".to_string()),
                ],
            ),
        ];

        for (label, objs) in fallback_cases {
            let pdf = crate::test_pdf_builder::build_pdf_with_options(
                objs.iter()
                    .map(|(n, b)| (*n, b.as_bytes().to_vec()))
                    .collect(),
                crate::test_pdf_builder::PdfBuildOptions {
                    version: "1.7",
                    ..Default::default()
                },
            );
            let reader = PdfDocumentReader::parse(&pdf)
                .unwrap_or_else(|e| panic!("{label}: parse failed: {e}"));
            match reader.read_object(&pdf, 4) {
                Some(CosValue::Stream {
                    data_range: (s, e), ..
                }) => {
                    assert_eq!(
                        &pdf[s..e],
                        fallback_payload,
                        "{label}: fallback scan should recover stream bytes"
                    );
                }
                other => panic!("{label}: expected Stream, got {other:?}"),
            }
        }

        // 3. Compressed XRef entry for /Length (stored inside an /ObjStm) falls back safely.
        let (first, payload) = build_valid_obj_stm_payload(&[(10, "5")]);
        let pdf_comp = build_pdf_with_raw_obj_stm(1, first as i64, &payload, &[(10, 0)], &[]);
        let reader_comp = PdfDocumentReader::parse(&pdf_comp).expect("parse compressed xref");
        let stream_src = b"<< /Length 10 0 R >>\nstream\nBT ETendstream";
        let xref_guard = reader_comp.xref.read().unwrap();
        let mut lex = Lexer::with_xref(stream_src, 0, &xref_guard);
        match lex.read_object() {
            Some(CosValue::Stream {
                data_range: (s, e), ..
            }) => {
                assert_eq!(&stream_src[s..e], fallback_payload);
            }
            other => panic!("compressed /Length fallback expected Stream, got {other:?}"),
        }
    }

    #[test]
    fn parse_pdf_number_fast_path_matches_stdlib_across_edge_cases() {
        let cases: &[&[u8]] = &[
            b"",
            b"0",
            b"-0",
            b"+0",
            b"42",
            b"-42",
            b"+42",
            b"000123",
            b"999999999999999999",
            b"-999999999999999999",
            b"1000000000000000000",
            b"9223372036854775807",
            b"-9223372036854775808",
            b"9223372036854775808",
            b"0.0",
            b"-0.0",
            b"+0.0",
            b".5",
            b"-.5",
            b"+.5",
            b"5.",
            b"-5.",
            b"+5.",
            b"12.345",
            b"-12.345",
            b"0.000000000000001",
            b"0.0000000000000001",
            b"123456789012345.0",
            b"1234567890123456.0",
            b"12345.6789012345",
            b"1e5",
            b"1.5e-3",
            b"-2.5E+10",
            b".",
            b"+",
            b"-",
            b"+.",
            b"-.",
            b"1.2.3",
            b"12a",
            b"NaN",
            b"inf",
            b"\xFF123",
        ];

        for &tok in cases {
            let fast = parse_pdf_number(tok);
            let slow = parse_pdf_number_fallback(tok);
            match (fast, slow) {
                (None, None) => {}
                (Some(ParsedNumber::Int(a)), Some(ParsedNumber::Int(b))) => {
                    assert_eq!(a, b, "int mismatch for {:?}", String::from_utf8_lossy(tok));
                }
                (Some(ParsedNumber::Real(a)), Some(ParsedNumber::Real(b))) => {
                    assert_eq!(
                        a.to_bits(),
                        b.to_bits(),
                        "real bit mismatch for {:?}: fast={a:?}, slow={b:?}",
                        String::from_utf8_lossy(tok)
                    );
                }
                _ => panic!("variant mismatch for {:?}", String::from_utf8_lossy(tok)),
            }
        }
    }

    #[test]
    fn skip_content_object_matches_read_content_object() {
        let mut deeply_nested_array = vec![b'['; MAX_COS_DEPTH + 5];
        deeply_nested_array.extend_from_slice(b"1");
        deeply_nested_array.extend(std::iter::repeat_n(b']', MAX_COS_DEPTH + 5));

        let mut deeply_nested_dict = Vec::new();
        for _ in 0..(MAX_COS_DEPTH + 5) {
            deeply_nested_dict.extend_from_slice(b"<< /K ");
        }
        deeply_nested_dict.extend_from_slice(b"1");
        for _ in 0..(MAX_COS_DEPTH + 5) {
            deeply_nested_dict.extend_from_slice(b" >>");
        }

        let cases: Vec<&[u8]> = vec![
            b"/F1 12 Tf",
            b"/Name#20With#2FEscape /Next",
            b"(simple literal) Tj",
            b"(nested (parens (deep)) and \\(escaped\\) \\\\ \\053 \\\r\ncont) Tj",
            b"(unterminated literal with \\\\ and (nested",
            b"<48656c6c6f> Tj",
            b"<48656c6c6f",
            b"[ (a) -120 (b\\)c) <0102> [ 1 2 << /K [ 3 4 ] >> ] ] TJ",
            b"<< /Type /ExtGState /CA 0.5 /Nested << /Arr [true false null -42.5] >> >>",
            b"<< 123 /NotAName >>",
            b"<< /TruncatedKey",
            b"% comment line\n  -123.456  % trailing\n",
            b"true false null 0 +12 -3.14 .5",
            b"Tj",
            b"",
            b"   % only comment",
            deeply_nested_array.as_slice(),
            deeply_nested_dict.as_slice(),
        ];

        for case in cases {
            let mut lex_read = Lexer::new(case, 0);
            let mut lex_skip = Lexer::new(case, 0);
            let read_ok = lex_read.read_content_object().is_some();
            let skip_ok = lex_skip.skip_content_object();
            assert_eq!(
                skip_ok,
                read_ok,
                "bool mismatch for {:?}",
                String::from_utf8_lossy(case)
            );
            assert_eq!(
                lex_skip.pos,
                lex_read.pos,
                "pos mismatch for {:?}",
                String::from_utf8_lossy(case)
            );
            assert_eq!(
                lex_skip.depth_exceeded,
                lex_read.depth_exceeded,
                "depth_exceeded mismatch for {:?}",
                String::from_utf8_lossy(case)
            );
        }
    }

    #[test]
    fn resolve_cow_borrows_direct_values_and_owns_indirect_refs() {
        let mut pdf = b"%PDF-1.4\n".to_vec();
        let mut offsets = Vec::new();
        let objects = [
            "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n",
            "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n",
            "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n",
            "4 0 obj\n<< /K 42 >>\nendobj\n",
        ];
        for obj in &objects {
            offsets.push(pdf.len());
            pdf.extend_from_slice(obj.as_bytes());
        }
        let xref_pos = pdf.len();
        pdf.extend_from_slice(b"xref\n0 5\n0000000000 65535 f \n");
        for off in &offsets {
            pdf.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
        }
        pdf.extend_from_slice(
            format!("trailer\n<< /Size 5 /Root 1 0 R >>\nstartxref\n{xref_pos}\n%%EOF\n")
                .as_bytes(),
        );

        let reader = PdfDocumentReader::parse(&pdf).expect("parse minimal PDF");

        let direct_dict = CosValue::Dict(BTreeMap::from([("A".to_string(), CosValue::Int(7))]));
        let resolved_dict = reader
            .resolve_cow(&pdf, &direct_dict)
            .expect("resolve direct dict");
        assert!(matches!(resolved_dict, Cow::Borrowed(_)));
        assert_eq!(resolved_dict.as_ref(), &direct_dict);

        let direct_array = CosValue::Array(vec![CosValue::Int(1), CosValue::Int(2)]);
        let resolved_array = reader
            .resolve_cow(&pdf, &direct_array)
            .expect("resolve direct array");
        assert!(matches!(resolved_array, Cow::Borrowed(_)));
        assert_eq!(resolved_array.as_ref(), &direct_array);

        let indirect_ref = CosValue::Ref(4, 0);
        let resolved_indirect = reader
            .resolve_cow(&pdf, &indirect_ref)
            .expect("resolve indirect ref");
        assert!(matches!(resolved_indirect, Cow::Owned(_)));
        let owned_dict = match resolved_indirect {
            Cow::Owned(v) => v.into_dict().expect("into_dict"),
            Cow::Borrowed(_) => panic!("expected Cow::Owned for indirect ref"),
        };
        assert_eq!(owned_dict.get("K"), Some(&CosValue::Int(42)));

        // Missing and free refs return None.
        assert!(reader.resolve_cow(&pdf, &CosValue::Ref(0, 65535)).is_none());
        assert!(reader.resolve_cow(&pdf, &CosValue::Ref(999, 0)).is_none());

        // Stream values also support into_dict.
        let stream_val = CosValue::Stream {
            dict: BTreeMap::from([("Length".to_string(), CosValue::Int(0))]),
            data_range: (0, 0),
        };
        let stream_dict = stream_val.into_dict().expect("stream into_dict");
        assert_eq!(stream_dict.get("Length"), Some(&CosValue::Int(0)));
        assert!(CosValue::Int(5).into_dict().is_none());
    }

    #[test]
    fn lazy_open_validates_bootstrap_only_and_skips_untouched_pages() {
        // Build a balanced 2-level 40-page PDF (4 intermediate /Pages x 10 /Page leaves),
        // with page 25 using an indirect /Contents array [streamA, streamB].
        let mut objects: Vec<(u32, Vec<u8>)> = Vec::new();
        objects.push((1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()));

        let mut group_nums = Vec::new();
        let mut next_obj: u32 = 3;
        let mut page_obj_nums = Vec::new();
        let mut indirect_contents_arr_obj: u32 = 0;

        // Reserve 4 intermediate /Pages objects
        for _ in 0..4 {
            group_nums.push(next_obj);
            next_obj += 1;
        }
        let root_kids: String = group_nums
            .iter()
            .map(|n| format!("{n} 0 R"))
            .collect::<Vec<_>>()
            .join(" ");
        objects.push((
            2,
            format!("<< /Type /Pages /Kids [{root_kids}] /Count 40 /MediaBox [0 0 612 792] >>")
                .into_bytes(),
        ));

        for (g_idx, &group_obj) in group_nums.iter().enumerate() {
            let mut kid_refs = Vec::new();
            for leaf in 0..10 {
                let page_idx = g_idx * 10 + leaf;
                let page_obj = next_obj;
                next_obj += 1;
                kid_refs.push(format!("{page_obj} 0 R"));
                page_obj_nums.push(page_obj);

                if page_idx == 25 {
                    let s1_obj = next_obj;
                    let s2_obj = next_obj + 1;
                    let arr_obj = next_obj + 2;
                    next_obj += 3;
                    indirect_contents_arr_obj = arr_obj;
                    let b1 = b"BT (PartA) Tj ET";
                    let b2 = b"BT (PartB) Tj ET";
                    objects.push((
                        s1_obj,
                        format!(
                            "<< /Length {} >>\nstream\n{}\nendstream",
                            b1.len(),
                            std::str::from_utf8(b1).unwrap()
                        )
                        .into_bytes(),
                    ));
                    objects.push((
                        s2_obj,
                        format!(
                            "<< /Length {} >>\nstream\n{}\nendstream",
                            b2.len(),
                            std::str::from_utf8(b2).unwrap()
                        )
                        .into_bytes(),
                    ));
                    objects.push((arr_obj, format!("[{s1_obj} 0 R {s2_obj} 0 R]").into_bytes()));
                    objects.push((
                        page_obj,
                        format!(
                            "<< /Type /Page /Parent {group_obj} 0 R /Contents {arr_obj} 0 R >>"
                        )
                        .into_bytes(),
                    ));
                } else {
                    let stream_obj = next_obj;
                    next_obj += 1;
                    let body = format!("BT (Page {page_idx}) Tj ET");
                    objects.push((
                        stream_obj,
                        format!("<< /Length {} >>\nstream\n{body}\nendstream", body.len())
                            .into_bytes(),
                    ));
                    objects.push((
                        page_obj,
                        format!(
                            "<< /Type /Page /Parent {group_obj} 0 R /Contents {stream_obj} 0 R >>"
                        )
                        .into_bytes(),
                    ));
                }
            }
            objects.push((
                group_obj,
                format!(
                    "<< /Type /Pages /Parent 2 0 R /Kids [{}] /Count 10 >>",
                    kid_refs.join(" ")
                )
                .into_bytes(),
            ));
        }

        let pdf = crate::test_pdf_builder::build_pdf_with_options(
            objects,
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                ..Default::default()
            },
        );

        let reader = PdfDocumentReader::parse(&pdf).expect("parse 40-page PDF");
        assert_eq!(reader.page_count(), 40);
        // Only page 0 should have been resolved at open time; pages 1..39 remain untouched.
        assert_eq!(reader.page_resolve_count.load(Ordering::Relaxed), 1);
        assert_eq!(reader.lazy_xref_repair_count.load(Ordering::Relaxed), 0);
        // Bootstrap + page 0 path checks a tiny constant number of objects, far fewer than the 86+ total objects.
        let checks_after_open = reader.xref_header_check_count.load(Ordering::Relaxed);
        assert!(
            checks_after_open <= 12,
            "expected <= 12 xref header checks on 40-page open, got {checks_after_open}"
        );

        // Resolving page 25 lazily resolves only page 25 and caches it in OnceLock.
        let p25 = reader.page(&pdf, 25).expect("page 25");
        assert_eq!(p25.page_index, 25);
        assert_eq!(p25.obj_num, page_obj_nums[25]);
        assert_eq!(
            p25.content_streams,
            vec![CosValue::Ref(indirect_contents_arr_obj, 0)]
        );
        assert_eq!(reader.page_resolve_count.load(Ordering::Relaxed), 2);

        // Repeat lookup hits OnceLock with zero additional page resolves.
        let p25_again = reader.page(&pdf, 25).expect("page 25 cached");
        assert_eq!(p25_again.obj_num, p25.obj_num);
        assert_eq!(reader.page_resolve_count.load(Ordering::Relaxed), 2);

        // Indirect /Contents array is expanded lazily when reading page content bytes.
        let content = reader
            .read_page_content_bytes(&pdf, p25)
            .expect("read indirect /Contents array");
        assert_eq!(content, b"BT (PartA) Tj ET\nBT (PartB) Tj ET");
    }

    #[test]
    fn lazy_xref_repair_recovers_corrupt_non_bootstrap_object_without_resurrecting_free() {
        // Build a 2-page PDF where bootstrap objects (/Root=1, /Pages=2, page0=3) have valid xref
        // offsets, page1=4 has a corrupted xref offset, and obj 5 is an explicit Free tombstone
        // even though a stale `5 0 obj` appears in the file body.
        let mut pdf = b"%PDF-1.7\n".to_vec();
        let off1 = pdf.len();
        pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        let off2 = pdf.len();
        pdf.extend_from_slice(
            b"2 0 obj\n<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 612 792] >>\nendobj\n",
        );
        let off3 = pdf.len();
        pdf.extend_from_slice(b"3 0 obj\n<< /Type /Page /Parent 2 0 R >>\nendobj\n");
        let _real_off4 = pdf.len();
        pdf.extend_from_slice(b"4 0 obj\n<< /Type /Page /Parent 2 0 R /Rotate 90 >>\nendobj\n");
        // Stale deleted object 5 in the byte stream (must stay deleted because xref marks it `f`).
        pdf.extend_from_slice(b"5 0 obj\n<< /Stale true >>\nendobj\n");

        let xref_pos = pdf.len();
        pdf.extend_from_slice(b"xref\n0 6\n");
        pdf.extend_from_slice(b"0000000000 65535 f \n");
        pdf.extend_from_slice(format!("{off1:010} 00000 n \n").as_bytes());
        pdf.extend_from_slice(format!("{off2:010} 00000 n \n").as_bytes());
        pdf.extend_from_slice(format!("{off3:010} 00000 n \n").as_bytes());
        // Corrupt offset for obj 4 (points into middle of obj 1).
        pdf.extend_from_slice(format!("{:010} 00000 n \n", off1 + 5).as_bytes());
        // Explicit Free tombstone for obj 5.
        pdf.extend_from_slice(b"0000000000 65535 f \n");
        pdf.extend_from_slice(
            format!("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n{xref_pos}\n%%EOF\n")
                .as_bytes(),
        );

        let reader = PdfDocumentReader::parse(&pdf).expect("parse with corrupt non-bootstrap xref");
        assert_eq!(reader.page_count(), 2);
        // Open did NOT run heuristic repair because bootstrap + page 0 were valid.
        assert_eq!(reader.lazy_xref_repair_count.load(Ordering::Relaxed), 0);

        // Reading explicit Free object 5 returns None and does NOT trigger repair.
        assert!(reader.read_object(&pdf, 5).is_none());
        assert_eq!(reader.lazy_xref_repair_count.load(Ordering::Relaxed), 0);

        // Resolving page 1 hits the corrupt offset and triggers one-shot lazy xref repair.
        let p1 = reader.page(&pdf, 1).expect("page 1 recovered lazily");
        assert_eq!(p1.obj_num, 4);
        assert_eq!(p1.rotate_deg, 90);
        assert_eq!(reader.lazy_xref_repair_count.load(Ordering::Relaxed), 1);

        // Explicit Free object 5 is STILL None after lazy xref repair (never resurrected).
        assert!(reader.read_object(&pdf, 5).is_none());
    }

    #[test]
    fn lazy_page_tree_falls_back_safely_on_wrong_count() {
        // Root /Pages claims /Count 5, intermediate /Pages claims /Count 5, but only 2 real pages exist.
        let objects = vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 5 >>".to_vec()),
            (
                3,
                b"<< /Type /Pages /Parent 2 0 R /Kids [4 0 R 5 0 R] /Count 5 >>".to_vec(),
            ),
            (
                4,
                b"<< /Type /Page /Parent 3 0 R /MediaBox [0 0 612 792] >>".to_vec(),
            ),
            (
                5,
                b"<< /Type /Page /Parent 3 0 R /MediaBox [0 0 500 700] >>".to_vec(),
            ),
        ];
        let pdf = crate::test_pdf_builder::build_pdf_with_options(
            objects,
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                ..Default::default()
            },
        );

        let reader = PdfDocumentReader::parse(&pdf).expect("parse with wrong /Count");
        assert_eq!(reader.page(&pdf, 0).expect("page 0").obj_num, 4);
        assert_eq!(reader.page(&pdf, 1).expect("page 1").obj_num, 5);
        // Requesting page 2 detects the count mismatch, falls back to full walk, and reports out-of-bounds.
        assert!(matches!(
            reader.page(&pdf, 2),
            Err(PdfError::PageOutOfBounds(2))
        ));
        assert_eq!(reader.page_count(), 2);
    }

    #[test]
    fn flat_pages_tree_200_pages_sequential_scan_is_linear_and_open_is_o1() {
        let page_count: usize = 200;
        let mut kids_refs = String::new();
        let mut objects: Vec<(u32, Vec<u8>)> = Vec::with_capacity(page_count + 2);
        objects.push((1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()));
        for i in 0..page_count {
            let obj_num = (i + 3) as u32;
            if !kids_refs.is_empty() {
                kids_refs.push(' ');
            }
            kids_refs.push_str(&format!("{obj_num} 0 R"));
        }
        objects.push((
            2,
            format!("<< /Type /Pages /Kids [{kids_refs}] /Count {page_count} >>").into_bytes(),
        ));
        for i in 0..page_count {
            let obj_num = (i + 3) as u32;
            objects.push((
                obj_num,
                format!(
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 {} 792] >>",
                    400 + i
                )
                .into_bytes(),
            ));
        }
        let pdf = crate::test_pdf_builder::build_pdf_with_options(
            objects,
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                ..Default::default()
            },
        );

        let reader = PdfDocumentReader::parse(&pdf).expect("parse 200-page flat PDF");
        assert_eq!(reader.page_count(), page_count);
        assert_eq!(
            reader.page_resolve_count.load(Ordering::Relaxed),
            1,
            "open must stay O(1) and only resolve page 0"
        );
        assert_eq!(
            reader.select_kid_resolve_count.load(Ordering::Relaxed),
            1,
            "open must probe only kids[0]"
        );

        for i in 0..page_count {
            let page = reader.page(&pdf, i).expect("resolve page");
            assert_eq!(page.obj_num, (i + 3) as u32);
            assert_eq!(page.media_box[2], (400 + i) as f32);
        }

        let resolves = reader.select_kid_resolve_count.load(Ordering::Relaxed);
        assert!(
            resolves <= page_count,
            "200-page sequential flat-tree scan must resolve <= 200 kids (not O(N^2)), got {resolves}"
        );
    }

    #[test]
    fn kid_prefix_sums_handle_mixed_pages_zero_count_subtrees_and_reverse_random_access() {
        // Tree layout:
        // Root (2): /Count 5, /Kids [
        //   3 (/Pages, /Count 0, /Kids []),
        //   4 (/Page -> index 0),
        //   5 (/Pages, /Count 2, /Kids [6 (/Page -> index 1), 7 (/Page -> index 2)]),
        //   8 (/Pages, /Count 0, /Kids []),
        //   9 (/Page -> index 3),
        //   10 (/Pages, /Count 1, /Kids [11 (/Page -> index 4)])
        // ]
        let objects = vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (
                2,
                b"<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R 8 0 R 9 0 R 10 0 R] /Count 5 >>"
                    .to_vec(),
            ),
            (
                3,
                b"<< /Type /Pages /Parent 2 0 R /Kids [] /Count 0 >>".to_vec(),
            ),
            (
                4,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 600] >>".to_vec(),
            ),
            (
                5,
                b"<< /Type /Pages /Parent 2 0 R /Kids [6 0 R 7 0 R] /Count 2 >>".to_vec(),
            ),
            (
                6,
                b"<< /Type /Page /Parent 5 0 R /MediaBox [0 0 401 600] >>".to_vec(),
            ),
            (
                7,
                b"<< /Type /Page /Parent 5 0 R /MediaBox [0 0 402 600] >>".to_vec(),
            ),
            (
                8,
                b"<< /Type /Pages /Parent 2 0 R /Kids [] /Count 0 >>".to_vec(),
            ),
            (
                9,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 403 600] >>".to_vec(),
            ),
            (
                10,
                b"<< /Type /Pages /Parent 2 0 R /Kids [11 0 R] /Count 1 >>".to_vec(),
            ),
            (
                11,
                b"<< /Type /Page /Parent 10 0 R /MediaBox [0 0 404 600] >>".to_vec(),
            ),
        ];
        let pdf = crate::test_pdf_builder::build_pdf_with_options(
            objects,
            crate::test_pdf_builder::PdfBuildOptions {
                version: "1.7",
                ..Default::default()
            },
        );

        let reader = PdfDocumentReader::parse(&pdf).expect("parse mixed /Pages tree");
        assert_eq!(reader.page_count(), 5);
        assert_eq!(reader.page(&pdf, 0).expect("p0").obj_num, 4);

        // Reverse and random access: jump straight to last page (4), then probe backwards.
        assert_eq!(reader.page(&pdf, 4).expect("p4").obj_num, 11);
        let resolves_after_last = reader.select_kid_resolve_count.load(Ordering::Relaxed);

        // Subsequent lookups in reverse/random order must hit root prefix sums (only child subtree
        // kids of node 5 may be probed on first visit to node 5).
        assert_eq!(reader.page(&pdf, 3).expect("p3").obj_num, 9);
        assert_eq!(
            reader.select_kid_resolve_count.load(Ordering::Relaxed),
            resolves_after_last,
            "page 3 must hit cached root kid_prefix_sums with 0 resolves"
        );
        assert_eq!(reader.page(&pdf, 2).expect("p2").obj_num, 7);
        assert_eq!(reader.page(&pdf, 1).expect("p1").obj_num, 6);
        let resolves_after_all = reader.select_kid_resolve_count.load(Ordering::Relaxed);
        assert!(
            resolves_after_all <= 9,
            "total kid resolves across entire mixed tree must stay bounded, got {resolves_after_all}"
        );
    }
}
