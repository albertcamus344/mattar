use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::{Arc, LazyLock};

use crate::text::font::FontAtlas;
use crate::{PdfError, PdfResult};

/// Fine-grained invalidation mask matching `com.mattar.app.pdf.scene.DirtyMask`.
pub struct DirtyMask;
impl DirtyMask {
    pub const CLEAN: u32 = 0;
    pub const SELECTION: u32 = 1 << 0;
    pub const TRANSFORM: u32 = 1 << 1;
    pub const LAYOUT: u32 = 1 << 2;
    pub const GLYPHS: u32 = 1 << 3;
    pub const APPEARANCE: u32 = 1 << 4;
    pub const COLLISION: u32 = 1 << 5;
}

#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct PdfRect {
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
}

impl PdfRect {
    pub fn contains(&self, x: f32, y: f32) -> bool {
        let min_x = self.left.min(self.right);
        let max_x = self.left.max(self.right);
        let min_y = self.top.min(self.bottom);
        let max_y = self.top.max(self.bottom);
        x >= min_x && x <= max_x && y >= min_y && y <= max_y
    }

    pub fn width(&self) -> f32 {
        (self.right - self.left).abs()
    }

    pub fn height(&self) -> f32 {
        (self.bottom - self.top).abs()
    }

    pub fn center_x(&self) -> f32 {
        (self.left + self.right) * 0.5
    }

    pub fn center_y(&self) -> f32 {
        (self.top + self.bottom) * 0.5
    }

    pub fn intersects(&self, other: PdfRect) -> bool {
        let a_l = self.left.min(self.right);
        let a_r = self.left.max(self.right);
        let a_t = self.top.min(self.bottom);
        let a_b = self.top.max(self.bottom);
        let b_l = other.left.min(other.right);
        let b_r = other.left.max(other.right);
        let b_t = other.top.min(other.bottom);
        let b_b = other.top.max(other.bottom);
        a_l < b_r && a_r > b_l && a_t < b_b && a_b > b_t
    }

    /// Returns true when `self` and `other` overlap by strictly more than `min_pt` on both axes,
    /// or when a degenerate/tiny axis (`span <= min_pt`) lies strictly inside `other`.
    /// Rejects zero-area touches and hairline boundary grazes `<= min_pt`.
    pub fn intersects_with_min_overlap(&self, other: PdfRect, min_pt: f32) -> bool {
        fn axis_overlaps(a0: f32, a1: f32, b0: f32, b1: f32, min_pt: f32) -> bool {
            let al = a0.min(a1);
            let ar = a0.max(a1);
            let bl = b0.min(b1);
            let br = b0.max(b1);
            let overlap = (ar.min(br) - al.max(bl)).max(0.0);
            let span = ar - al;
            if overlap > min_pt {
                true
            } else if span <= min_pt && span >= 0.0 {
                al > bl && ar < br
            } else {
                false
            }
        }
        axis_overlaps(self.left, self.right, other.left, other.right, min_pt)
            && axis_overlaps(self.top, self.bottom, other.top, other.bottom, min_pt)
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PdfMatrix {
    pub a: f32,
    pub b: f32,
    pub c: f32,
    pub d: f32,
    pub e: f32,
    pub f: f32,
}

impl Default for PdfMatrix {
    fn default() -> Self {
        Self {
            a: 1.0,
            b: 0.0,
            c: 0.0,
            d: 1.0,
            e: 0.0,
            f: 0.0,
        }
    }
}

impl PdfMatrix {
    /// ISO 32000-1 matrix concatenation (`self * other`, row-vector convention: `p' = p * self * other`).
    pub fn concat(self, other: Self) -> Self {
        Self {
            a: self.a * other.a + self.b * other.c,
            b: self.a * other.b + self.b * other.d,
            c: self.c * other.a + self.d * other.c,
            d: self.c * other.b + self.d * other.d,
            e: self.e * other.a + self.f * other.c + other.e,
            f: self.e * other.b + self.f * other.d + other.f,
        }
    }

    pub fn transform_point(self, x: f32, y: f32) -> (f32, f32) {
        (
            x * self.a + y * self.c + self.e,
            x * self.b + y * self.d + self.f,
        )
    }
}

/// Maps a point in PDF user space (Y-up) into visual CropBox page points (Y-down),
/// accounting for `/CropBox` origin and `/Rotate` (0, 90, 180, 270 clockwise).
pub fn pdf_point_to_visual(x_pdf: f32, y_pdf: f32, crop: [f32; 4], rotate_deg: i32) -> (f32, f32) {
    let rot = rotate_deg.rem_euclid(360);
    match rot {
        90 => (y_pdf - crop[1], x_pdf - crop[0]),
        180 => (crop[2] - x_pdf, y_pdf - crop[1]),
        270 => (crop[3] - y_pdf, crop[2] - x_pdf),
        _ => (x_pdf - crop[0], crop[3] - y_pdf),
    }
}

/// Maps a point in visual CropBox page points (Y-down) back into PDF user space (Y-up).
pub fn visual_point_to_pdf(vx: f32, vy: f32, crop: [f32; 4], rotate_deg: i32) -> (f32, f32) {
    let rot = rotate_deg.rem_euclid(360);
    match rot {
        90 => (crop[0] + vy, crop[1] + vx),
        180 => (crop[2] - vx, crop[1] + vy),
        270 => (crop[2] - vy, crop[3] - vx),
        _ => (crop[0] + vx, crop[3] - vy),
    }
}

/// Computes the signed visual baseline angle in degrees (CCW-positive in visual space,
/// matching `atan2(b, a)` on `/Rotate 0` pages) for a combined PDF text+CTM matrix,
/// accounting for `/CropBox` and `/Rotate`.
pub fn pdf_visual_baseline_angle_deg(combined: PdfMatrix, crop: [f32; 4], rotate_deg: i32) -> f32 {
    let (p0x, p0y) = combined.transform_point(0.0, 0.0);
    let (p1x, p1y) = combined.transform_point(1.0, 0.0);
    let (v0x, v0y) = pdf_point_to_visual(p0x, p0y, crop, rotate_deg);
    let (v1x, v1y) = pdf_point_to_visual(p1x, p1y, crop, rotate_deg);
    let deg = (v0y - v1y).atan2(v1x - v0x).to_degrees();
    if deg == 0.0 { 0.0 } else { deg }
}

/// Vector path command in visual page points (shared by glyph outlines and `W`/`W*` clip paths).
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum OutlineOp {
    MoveTo(f32, f32),
    LineTo(f32, f32),
    QuadTo(f32, f32, f32, f32),
    CubicTo(f32, f32, f32, f32, f32, f32),
    Close,
}

/// Active PDF clipping path (`W` / `W*`) captured in visual page points.
#[derive(Debug, Clone, PartialEq)]
pub struct ClipPath {
    pub ops: Vec<OutlineOp>,
    pub even_odd: bool,
}

/// Computes the axis-aligned bounding box of a sequence of `OutlineOp` commands,
/// returning `None` if no finite points exist.
pub(crate) fn outline_ops_bbox(ops: &[OutlineOp]) -> Option<PdfRect> {
    let mut min_x = f32::INFINITY;
    let mut min_y = f32::INFINITY;
    let mut max_x = f32::NEG_INFINITY;
    let mut max_y = f32::NEG_INFINITY;
    for &op in ops {
        let mut add = |x: f32, y: f32| {
            min_x = min_x.min(x);
            min_y = min_y.min(y);
            max_x = max_x.max(x);
            max_y = max_y.max(y);
        };
        match op {
            OutlineOp::MoveTo(x, y) | OutlineOp::LineTo(x, y) => add(x, y),
            OutlineOp::QuadTo(cx, cy, x, y) => {
                add(cx, cy);
                add(x, y);
            }
            OutlineOp::CubicTo(c1x, c1y, c2x, c2y, x, y) => {
                add(c1x, c1y);
                add(c2x, c2y);
                add(x, y);
            }
            OutlineOp::Close => {}
        }
    }
    if min_x.is_finite() && min_y.is_finite() && max_x.is_finite() && max_y.is_finite() {
        Some(PdfRect {
            left: min_x,
            top: min_y,
            right: max_x,
            bottom: max_y,
        })
    } else {
        None
    }
}

/// Computes the intersected bounding box of all finite `ClipPath` entries.
pub(crate) fn clip_paths_bbox(clips: &[ClipPath]) -> Option<PdfRect> {
    let mut intersected: Option<PdfRect> = None;
    for clip in clips {
        if let Some(r) = outline_ops_bbox(&clip.ops) {
            intersected = Some(match intersected {
                None => r,
                Some(prev) => PdfRect {
                    left: prev.left.max(r.left),
                    top: prev.top.max(r.top),
                    right: prev.right.min(r.right),
                    bottom: prev.bottom.min(r.bottom),
                },
            });
        }
    }
    intersected
}

/// PDF `ExtGState` `/BM` blend modes supported across MTRD v2, Android Canvas, and `tiny-skia`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Default)]
pub enum BlendMode {
    #[default]
    Normal = 0,
    Multiply = 1,
    Screen = 2,
    Overlay = 3,
    Darken = 4,
    Lighten = 5,
    ColorDodge = 6,
    ColorBurn = 7,
    HardLight = 8,
    SoftLight = 9,
    Difference = 10,
    Exclusion = 11,
}

impl BlendMode {
    pub fn from_pdf_name(name: &str) -> Self {
        match name {
            "Multiply" => Self::Multiply,
            "Screen" => Self::Screen,
            "Overlay" => Self::Overlay,
            "Darken" => Self::Darken,
            "Lighten" => Self::Lighten,
            "ColorDodge" => Self::ColorDodge,
            "ColorBurn" => Self::ColorBurn,
            "HardLight" => Self::HardLight,
            "SoftLight" => Self::SoftLight,
            "Difference" => Self::Difference,
            "Exclusion" => Self::Exclusion,
            _ => Self::Normal,
        }
    }

    pub fn to_pdf_name(self) -> &'static str {
        match self {
            Self::Normal => "Normal",
            Self::Multiply => "Multiply",
            Self::Screen => "Screen",
            Self::Overlay => "Overlay",
            Self::Darken => "Darken",
            Self::Lighten => "Lighten",
            Self::ColorDodge => "ColorDodge",
            Self::ColorBurn => "ColorBurn",
            Self::HardLight => "HardLight",
            Self::SoftLight => "SoftLight",
            Self::Difference => "Difference",
            Self::Exclusion => "Exclusion",
        }
    }

    pub fn to_u8(self) -> u8 {
        self as u8
    }
}

/// Inline storage capacity (in bytes) for PDF character codes inside [`GlyphBytes`].
/// Covers all ISO 32000-1 1-to-4-byte codes with headroom while staying within the
/// 24-byte footprint of the `Heap(Box<[u8]>)` fallback variant.
pub const INLINE_GLYPH_BYTES_CAP: usize = 8;

/// Inline storage capacity (in UTF-8 bytes) for glyph Unicode text inside [`GlyphText`].
/// Covers all single Unicode scalars (1-4 bytes) and common ligatures/decompositions
/// (`fi`, `fl`, `ffi`, `ffl`, accented sequences) without heap allocation.
pub const INLINE_GLYPH_TEXT_CAP: usize = 15;

/// Raw PDF character-code bytes for a single [`OriginalGlyphToken`], stored inline for
/// all standard 0-to-8-byte PDF character codes and falling back to a boxed slice only
/// for unusually long byte sequences.
#[derive(Clone)]
pub enum GlyphBytes {
    Inline {
        len: u8,
        buf: [u8; INLINE_GLYPH_BYTES_CAP],
    },
    Heap(Box<[u8]>),
}

impl GlyphBytes {
    #[inline]
    pub const fn empty() -> Self {
        Self::Inline {
            len: 0,
            buf: [0; INLINE_GLYPH_BYTES_CAP],
        }
    }

    #[inline]
    pub const fn from_byte(b: u8) -> Self {
        let mut buf = [0; INLINE_GLYPH_BYTES_CAP];
        buf[0] = b;
        Self::Inline { len: 1, buf }
    }

    #[inline]
    pub fn from_slice(bytes: &[u8]) -> Self {
        if bytes.len() <= INLINE_GLYPH_BYTES_CAP {
            let mut buf = [0; INLINE_GLYPH_BYTES_CAP];
            buf[..bytes.len()].copy_from_slice(bytes);
            Self::Inline {
                len: bytes.len() as u8,
                buf,
            }
        } else {
            Self::Heap(bytes.into())
        }
    }

    #[inline]
    pub fn as_slice(&self) -> &[u8] {
        match self {
            Self::Inline { len, buf } => &buf[..usize::from(*len)],
            Self::Heap(boxed) => boxed,
        }
    }

    #[inline]
    pub fn is_inline(&self) -> bool {
        matches!(self, Self::Inline { .. })
    }
}

impl Default for GlyphBytes {
    #[inline]
    fn default() -> Self {
        Self::empty()
    }
}

impl std::ops::Deref for GlyphBytes {
    type Target = [u8];

    #[inline]
    fn deref(&self) -> &Self::Target {
        self.as_slice()
    }
}

impl AsRef<[u8]> for GlyphBytes {
    #[inline]
    fn as_ref(&self) -> &[u8] {
        self.as_slice()
    }
}

impl std::fmt::Debug for GlyphBytes {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        std::fmt::Debug::fmt(self.as_slice(), f)
    }
}

impl PartialEq for GlyphBytes {
    #[inline]
    fn eq(&self, other: &Self) -> bool {
        self.as_slice() == other.as_slice()
    }
}

impl Eq for GlyphBytes {}

impl PartialEq<[u8]> for GlyphBytes {
    #[inline]
    fn eq(&self, other: &[u8]) -> bool {
        self.as_slice() == other
    }
}

impl PartialEq<&[u8]> for GlyphBytes {
    #[inline]
    fn eq(&self, other: &&[u8]) -> bool {
        self.as_slice() == *other
    }
}

impl<const N: usize> PartialEq<[u8; N]> for GlyphBytes {
    #[inline]
    fn eq(&self, other: &[u8; N]) -> bool {
        self.as_slice() == other.as_slice()
    }
}

impl PartialEq<Vec<u8>> for GlyphBytes {
    #[inline]
    fn eq(&self, other: &Vec<u8>) -> bool {
        self.as_slice() == other.as_slice()
    }
}

impl PartialEq<GlyphBytes> for Vec<u8> {
    #[inline]
    fn eq(&self, other: &GlyphBytes) -> bool {
        self.as_slice() == other.as_slice()
    }
}

impl From<&[u8]> for GlyphBytes {
    #[inline]
    fn from(bytes: &[u8]) -> Self {
        Self::from_slice(bytes)
    }
}

impl From<Vec<u8>> for GlyphBytes {
    #[inline]
    fn from(bytes: Vec<u8>) -> Self {
        if bytes.len() <= INLINE_GLYPH_BYTES_CAP {
            Self::from_slice(&bytes)
        } else {
            Self::Heap(bytes.into_boxed_slice())
        }
    }
}

impl<const N: usize> From<[u8; N]> for GlyphBytes {
    #[inline]
    fn from(bytes: [u8; N]) -> Self {
        Self::from_slice(&bytes)
    }
}

#[derive(Clone)]
enum GlyphTextInner {
    Inline {
        len: u8,
        buf: [u8; INLINE_GLYPH_TEXT_CAP],
    },
    Heap(Box<str>),
}

/// Decoded Unicode text for a single [`OriginalGlyphToken`], stored inline for up to
/// [`INLINE_GLYPH_TEXT_CAP`] UTF-8 bytes and falling back to a boxed `str` only for rare
/// long multi-character sequences.
#[derive(Clone)]
pub struct GlyphText(GlyphTextInner);

impl GlyphText {
    #[inline]
    pub const fn empty() -> Self {
        Self(GlyphTextInner::Inline {
            len: 0,
            buf: [0; INLINE_GLYPH_TEXT_CAP],
        })
    }

    #[inline]
    pub fn from_char(ch: char) -> Self {
        let mut buf = [0; INLINE_GLYPH_TEXT_CAP];
        let len = ch.encode_utf8(&mut buf).len() as u8;
        Self(GlyphTextInner::Inline { len, buf })
    }

    #[inline]
    pub fn from_str_slice(s: &str) -> Self {
        if s.len() <= INLINE_GLYPH_TEXT_CAP {
            let mut buf = [0; INLINE_GLYPH_TEXT_CAP];
            buf[..s.len()].copy_from_slice(s.as_bytes());
            Self(GlyphTextInner::Inline {
                len: s.len() as u8,
                buf,
            })
        } else {
            Self(GlyphTextInner::Heap(s.into()))
        }
    }

    #[inline]
    pub fn as_str(&self) -> &str {
        match &self.0 {
            GlyphTextInner::Inline { len, buf } => {
                let n = usize::from(*len);
                debug_assert!(n <= INLINE_GLYPH_TEXT_CAP);
                let bytes = &buf[..n];
                debug_assert!(std::str::from_utf8(bytes).is_ok());
                // SAFETY: `GlyphTextInner` is private and every constructor only writes valid
                // UTF-8 bytes with `len as usize <= INLINE_GLYPH_TEXT_CAP`.
                unsafe { std::str::from_utf8_unchecked(bytes) }
            }
            GlyphTextInner::Heap(boxed) => boxed,
        }
    }

    #[inline]
    pub fn is_inline(&self) -> bool {
        matches!(self.0, GlyphTextInner::Inline { .. })
    }
}

impl Default for GlyphText {
    #[inline]
    fn default() -> Self {
        Self::empty()
    }
}

impl std::ops::Deref for GlyphText {
    type Target = str;

    #[inline]
    fn deref(&self) -> &Self::Target {
        self.as_str()
    }
}

impl AsRef<str> for GlyphText {
    #[inline]
    fn as_ref(&self) -> &str {
        self.as_str()
    }
}

impl std::borrow::Borrow<str> for GlyphText {
    #[inline]
    fn borrow(&self) -> &str {
        self.as_str()
    }
}

impl std::fmt::Debug for GlyphText {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        std::fmt::Debug::fmt(self.as_str(), f)
    }
}

impl std::fmt::Display for GlyphText {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        std::fmt::Display::fmt(self.as_str(), f)
    }
}

impl PartialEq for GlyphText {
    #[inline]
    fn eq(&self, other: &Self) -> bool {
        self.as_str() == other.as_str()
    }
}

impl Eq for GlyphText {}

impl PartialEq<str> for GlyphText {
    #[inline]
    fn eq(&self, other: &str) -> bool {
        self.as_str() == other
    }
}

impl PartialEq<&str> for GlyphText {
    #[inline]
    fn eq(&self, other: &&str) -> bool {
        self.as_str() == *other
    }
}

impl PartialEq<String> for GlyphText {
    #[inline]
    fn eq(&self, other: &String) -> bool {
        self.as_str() == other.as_str()
    }
}

impl PartialEq<GlyphText> for String {
    #[inline]
    fn eq(&self, other: &GlyphText) -> bool {
        self.as_str() == other.as_str()
    }
}

impl PartialEq<GlyphText> for &str {
    #[inline]
    fn eq(&self, other: &GlyphText) -> bool {
        *self == other.as_str()
    }
}

impl From<&str> for GlyphText {
    #[inline]
    fn from(s: &str) -> Self {
        Self::from_str_slice(s)
    }
}

impl From<String> for GlyphText {
    #[inline]
    fn from(s: String) -> Self {
        if s.len() <= INLINE_GLYPH_TEXT_CAP {
            Self::from_str_slice(&s)
        } else {
            Self(GlyphTextInner::Heap(s.into_boxed_str()))
        }
    }
}

impl From<char> for GlyphText {
    #[inline]
    fn from(ch: char) -> Self {
        Self::from_char(ch)
    }
}

/// Parsed original glyph token from a PDF `Tj`/`TJ`/`'`/`"` operator so untouched edit entry
/// (Rest -> Live) initializes directly from exact PDF stream advances with zero re-shaping jump.
#[derive(Debug, Clone, PartialEq)]
pub struct OriginalGlyphToken {
    pub char_index: usize,
    /// Index into `TextFrameNode::op_spans` identifying the originating PDF show-op.
    pub op_span_index: usize,
    pub text: GlyphText,
    /// The editor displays a stand-in because the source glyph has no usable Unicode mapping.
    pub display_only: bool,
    pub raw_bytes: GlyphBytes,
    pub raw_code: u32,
    /// Horizontal offset in PDF text space relative to the originating op's `text_matrix_before`.
    pub tx_before: f32,
    /// Exact ISO 32000-1 horizontal advance in PDF text space (including `TJ`, `Tc`, `Tw`, `Tz`).
    pub tx_advance: f32,
    /// PDF font advance width in 1000-em units.
    pub pdf_width_1000: f32,
    /// Trailing `TJ` numeric adjustment applied after this glyph (in 1000-em units).
    pub tj_adjust_1000: f32,
}

/// Complete stream & graphics-state ownership metadata for one constituent PDF text show-op
/// (`Tj`/`TJ`/`'`/`"`) belonging to a (potentially multi-span grouped) `TextFrameNode`.
#[derive(Debug, Clone, PartialEq)]
pub struct TextOpSpan {
    pub span: (usize, usize),
    pub show_op_kind: ShowOpKind,
    pub bt_span: Option<(usize, usize)>,
    pub marked_content_depth: usize,
    pub prior_text_render_mode: u8,
    pub text_matrix_before: PdfMatrix,
    pub text_matrix_after: PdfMatrix,
    pub line_matrix_after: PdfMatrix,
    pub text_state_after: Arc<TextStateSnapshot>,
    pub ctm_before: PdfMatrix,
    pub has_following_direct_show: bool,
    pub color_argb: u32,
    pub stroke_color_argb: u32,
    pub stroke_width_pt: f32,
    pub blend_mode: BlendMode,
    pub fill_paint: Option<Arc<PdfPaint>>,
    pub stroke_paint: Option<Arc<PdfPaint>>,
    pub eff_font_size_pt: f32,
    pub is_bold: bool,
    pub is_italic: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TextAlignment {
    Left,
    Center,
    Right,
    Justify,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ObstacleKind {
    ShadedCard,
    StrokeBox,
    HorizontalRule,
    VerticalRule,
    TableCell,
    Image,
    Footer,
}

/// Structural / visual barrier on a page used for column reconstruction and
/// collision-gated vertical paragraph flow.
#[derive(Debug, Clone)]
pub struct PageObstacle {
    pub kind: ObstacleKind,
    pub bounds_pt: PdfRect,
    /// True if lines strictly inside this box treat the box edges as their container
    /// boundaries rather than an external obstacle blocking initial placement.
    pub is_container: bool,
    /// Fill color (`0xAARRGGBB`) for filled path obstacles such as `ShadedCard`, used during
    /// obstacle finalization to coalesce touching same-color strips while keeping distinct bands
    /// separate. `None` for non-filled or synthesized obstacles.
    pub fill_argb: Option<u32>,
    /// True when a path obstacle originates from a non-rectangular curved path (e.g. circle,
    /// ellipse, or decorative blob) rather than an axis-aligned or rounded-corner rectangle.
    pub is_curved: bool,
}

impl PageObstacle {
    pub fn new(kind: ObstacleKind, bounds_pt: PdfRect, is_container: bool) -> Self {
        Self {
            kind,
            bounds_pt,
            is_container,
            fill_argb: None,
            is_curved: false,
        }
    }
}

/// Reconstructed layout column region in visual page coordinates.
#[derive(Debug, Clone)]
pub struct ColumnRegion {
    pub id: String,
    pub bounds_pt: PdfRect,
}

/// Visual metrics for one parsed line inside a multi-line `TextFrameNode`.
#[derive(Debug, Clone)]
pub struct OriginalLineMetrics {
    pub start_char: usize,
    pub end_char: usize,
    pub bounds_pt: PdfRect,
    pub baseline_y_pt: f32,
    pub left_pt: f32,
    pub right_pt: f32,
    pub soft_wrapped_after: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ShowOpKind {
    Tj,
    TJ,
    Quote,
    DoubleQuote,
}

/// Complete ISO 32000-1 text graphics state captured at a show-operator boundary so committed
/// splicing can cleanly close/reopen `BT..ET` and re-anchor sibling show operators with exact `Tm`.
#[derive(Debug, Clone, PartialEq)]
pub struct TextStateSnapshot {
    pub font_key: Arc<str>,
    pub font_size_pt: f32,
    pub char_spacing: f32,
    pub word_spacing: f32,
    pub horiz_scale_pct: f32,
    pub leading: f32,
    pub text_render_mode: u8,
    pub text_rise: f32,
}

impl Default for TextStateSnapshot {
    fn default() -> Self {
        static DEFAULT_FONT_KEY: LazyLock<Arc<str>> = LazyLock::new(|| Arc::from("F1"));
        Self {
            font_key: Arc::clone(&DEFAULT_FONT_KEY),
            font_size_pt: 12.0,
            char_spacing: 0.0,
            word_spacing: 0.0,
            horiz_scale_pct: 100.0,
            leading: 14.0,
            text_render_mode: 0,
            text_rise: 0.0,
        }
    }
}

/// Compact numeric operand preserved for PDF paint operators (`g`/`G`, `rg`/`RG`, `k`/`K`,
/// `sc`/`scn`/`SC`/`SCN`).
///
/// Real values normalize `-0.0` and non-finite floats to `+0.0` before storing `f64::to_bits()`
/// so `PartialEq` and `Eq` comparisons remain consistent.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PaintNumber {
    Int(i64),
    Real(u64),
}

impl PaintNumber {
    #[inline]
    pub fn from_real(r: f64) -> Self {
        let normalized = if !r.is_finite() || r == 0.0 {
            0.0_f64
        } else {
            r
        };
        Self::Real(normalized.to_bits())
    }
}

/// Inline storage for up to 4 numeric paint operands with heap fallback for larger color spaces.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PaintComponents {
    Inline { len: u8, values: [PaintNumber; 4] },
    Heap(Arc<[PaintNumber]>),
}

impl PaintComponents {
    pub fn from_slice(slice: &[PaintNumber]) -> Self {
        if slice.len() <= 4 {
            let mut values = [PaintNumber::Int(0); 4];
            values[..slice.len()].copy_from_slice(slice);
            Self::Inline {
                len: slice.len() as u8,
                values,
            }
        } else {
            Self::Heap(Arc::from(slice))
        }
    }

    pub fn as_slice(&self) -> &[PaintNumber] {
        match self {
            Self::Inline { len, values } => &values[..usize::from(*len)],
            Self::Heap(values) => values,
        }
    }
}

/// Preserved component operator (`sc`/`scn`/`SC`/`SCN`) for a named color space.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NamedPaintComponents {
    pub is_stroke: bool,
    pub is_extended: bool,
    pub components: PaintComponents,
}

/// Preserved PDF paint operator state for a fill or stroke color in its originating color space.
///
/// Carried per run and shaped glyph so ordinary reshaping and formatting edits emit the original
/// device or named color-space and component operators instead of degrading to sRGB.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PdfPaint {
    /// DeviceGray shorthand operator (`g` / `G`).
    DeviceGray { is_stroke: bool, gray: PaintNumber },
    /// DeviceRGB shorthand operator (`rg` / `RG`).
    DeviceRgb {
        is_stroke: bool,
        components: [PaintNumber; 3],
    },
    /// DeviceCMYK shorthand operator (`k` / `K`).
    DeviceCmyk {
        is_stroke: bool,
        components: [PaintNumber; 4],
    },
    /// Named or explicit color space (`cs`/`CS`) with optional component operands
    /// (`sc`/`scn` or `SC`/`SCN`), e.g. `color_space_name = "CS17"`.
    Named {
        color_space_name: Arc<str>,
        components: Option<NamedPaintComponents>,
    },
}

impl PdfPaint {
    /// Converts a non-pattern fill paint into its equivalent stroking paint (`g`->`G`, `rg`->`RG`,
    /// `k`->`K`, `sc`->`SC`, `scn`->`SCN`) for synthesized faux-bold strokes.
    pub fn to_stroke(&self) -> Self {
        match self {
            Self::DeviceGray { gray, .. } => Self::DeviceGray {
                is_stroke: true,
                gray: *gray,
            },
            Self::DeviceRgb { components, .. } => Self::DeviceRgb {
                is_stroke: true,
                components: *components,
            },
            Self::DeviceCmyk { components, .. } => Self::DeviceCmyk {
                is_stroke: true,
                components: *components,
            },
            Self::Named {
                color_space_name,
                components,
            } => Self::Named {
                color_space_name: Arc::clone(color_space_name),
                components: components.as_ref().map(|c| NamedPaintComponents {
                    is_stroke: true,
                    is_extended: c.is_extended,
                    components: c.components.clone(),
                }),
            },
        }
    }
}

/// Source text and paint state in the same page units as the run's font size.
#[derive(Debug, Clone, PartialEq)]
pub struct TextRunGraphics {
    pub horiz_scale_pct: f32,
    pub rise_pt: f32,
    pub render_mode: u8,
    pub stroke_color_argb: u32,
    pub stroke_width_pt: f32,
    pub blend_mode: BlendMode,
    pub fill_requires_source_paint: bool,
    pub stroke_requires_source_paint: bool,
    pub fill_paint: Option<PdfPaint>,
    pub stroke_paint: Option<PdfPaint>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct StyledTextRun {
    pub start_char: usize,
    pub end_char: usize,
    pub font_key: Arc<str>,
    pub font_size_pt: f32,
    pub color_argb: u32,
    pub is_bold: bool,
    pub is_italic: bool,
    pub is_underline: bool,
    pub is_strikethrough: bool,
    pub char_spacing_pt: f32,
    pub graphics: Option<TextRunGraphics>,
    /// Per-run highlight color; `None` means this run is not highlighted.
    pub highlight_color_argb: Option<u32>,
}

impl StyledTextRun {
    /// Compares all 10 style fields with `1e-3` float tolerances on `font_size_pt` and
    /// `char_spacing_pt`.
    pub(crate) fn has_same_style(&self, other: &Self) -> bool {
        (Arc::ptr_eq(&self.font_key, &other.font_key) || self.font_key == other.font_key)
            && (self.font_size_pt - other.font_size_pt).abs() < 1e-3
            && self.color_argb == other.color_argb
            && self.is_bold == other.is_bold
            && self.is_italic == other.is_italic
            && self.is_underline == other.is_underline
            && self.is_strikethrough == other.is_strikethrough
            && (self.char_spacing_pt - other.char_spacing_pt).abs() < 1e-3
            && self.graphics == other.graphics
            && self.highlight_color_argb == other.highlight_color_argb
    }
}

/// Appends `run` to `runs`, skipping empty runs and coalescing with the previous run when
/// contiguous and identical in style.
pub(crate) fn push_coalesced_run(runs: &mut Vec<StyledTextRun>, run: StyledTextRun) {
    if run.start_char >= run.end_char {
        return;
    }
    if let Some(last) = runs.last_mut()
        && last.end_char == run.start_char
        && last.has_same_style(&run)
    {
        last.end_char = run.end_char;
        return;
    }
    runs.push(run);
}

/// Splits `runs` at `[start, end)`, applies `mutate` to each intersecting sub-run, skips empty
/// runs, and coalesces adjacent runs with identical style.
pub(crate) fn update_runs_in_range<F>(
    runs: &[StyledTextRun],
    start: usize,
    end: usize,
    mut mutate: F,
) -> Vec<StyledTextRun>
where
    F: FnMut(&mut StyledTextRun),
{
    let mut coalesced = Vec::with_capacity(runs.len() + 2);
    for run in runs {
        if run.end_char <= start || run.start_char >= end {
            push_coalesced_run(&mut coalesced, run.clone());
        } else {
            if run.start_char < start {
                let mut left = run.clone();
                left.end_char = start;
                push_coalesced_run(&mut coalesced, left);
            }
            let mut mid = run.clone();
            mid.start_char = run.start_char.max(start);
            mid.end_char = run.end_char.min(end);
            mutate(&mut mid);
            push_coalesced_run(&mut coalesced, mid);
            if run.end_char > end {
                let mut right = run.clone();
                right.start_char = end;
                push_coalesced_run(&mut coalesced, right);
            }
        }
    }
    coalesced
}

#[derive(Debug, Clone)]
pub struct FormXObjectMeta {
    pub form_obj_num: u32,
    pub xobject_name: String,
    pub instance: u32,
    pub do_op_span: (usize, usize),
}

#[derive(Debug, Clone)]
pub struct GroupNode {
    pub id: String,
    pub bounds_pt: PdfRect,
    pub transform: PdfMatrix,
    pub mcid: Option<i32>,
    pub form_meta: Option<FormXObjectMeta>,
    pub children: Vec<Arc<SceneNode>>,
}

impl GroupNode {
    pub fn with_children(&self, children: Vec<Arc<SceneNode>>) -> Self {
        Self {
            id: self.id.clone(),
            bounds_pt: self.bounds_pt,
            transform: self.transform,
            mcid: self.mcid,
            form_meta: self.form_meta.clone(),
            children,
        }
    }
}

pub(crate) fn empty_arc_string() -> Arc<String> {
    static EMPTY: LazyLock<Arc<String>> = LazyLock::new(|| Arc::new(String::new()));
    Arc::clone(&EMPTY)
}

pub(crate) fn empty_arc_runs() -> Arc<Vec<StyledTextRun>> {
    static EMPTY: LazyLock<Arc<Vec<StyledTextRun>>> = LazyLock::new(|| Arc::new(Vec::new()));
    Arc::clone(&EMPTY)
}

pub(crate) fn empty_arc_spans() -> Arc<Vec<(usize, usize)>> {
    static EMPTY: LazyLock<Arc<Vec<(usize, usize)>>> = LazyLock::new(|| Arc::new(Vec::new()));
    Arc::clone(&EMPTY)
}

pub(crate) type GraphicSpanCtm = ((usize, usize), PdfMatrix);

pub(crate) fn empty_arc_graphic_span_ctms() -> Arc<Vec<GraphicSpanCtm>> {
    static EMPTY: LazyLock<Arc<Vec<GraphicSpanCtm>>> = LazyLock::new(|| Arc::new(Vec::new()));
    Arc::clone(&EMPTY)
}

pub(crate) fn empty_arc_original_lines() -> Arc<Vec<OriginalLineMetrics>> {
    static EMPTY: LazyLock<Arc<Vec<OriginalLineMetrics>>> = LazyLock::new(|| Arc::new(Vec::new()));
    Arc::clone(&EMPTY)
}

pub(crate) fn empty_arc_tokens() -> Arc<Vec<OriginalGlyphToken>> {
    static EMPTY: LazyLock<Arc<Vec<OriginalGlyphToken>>> = LazyLock::new(|| Arc::new(Vec::new()));
    Arc::clone(&EMPTY)
}

pub(crate) fn empty_arc_op_spans() -> Arc<Vec<TextOpSpan>> {
    static EMPTY: LazyLock<Arc<Vec<TextOpSpan>>> = LazyLock::new(|| Arc::new(Vec::new()));
    Arc::clone(&EMPTY)
}

#[derive(Debug, Clone)]
pub struct TextFrameNode {
    pub id: String,
    pub page_index: usize,
    pub form_instance: Option<u32>,
    pub bounds_pt: PdfRect,
    pub transform: PdfMatrix,
    pub text: String,
    pub original_text: Arc<String>,
    pub alignment: TextAlignment,
    pub runs: Vec<StyledTextRun>,
    pub original_runs: Arc<Vec<StyledTextRun>>,
    /// Preserved multi-run style baseline so keystroke-by-keystroke deletion and re-entry of a
    /// colored/styled span retains its original run style identically across Live Edit and Commit.
    pub style_base_text: Arc<String>,
    pub style_base_runs: Arc<Vec<StyledTextRun>>,
    /// Exact parsed tokens from all owned `Tj`/`TJ`/`'`/`"` operators for zero-jump edit entry.
    pub original_tokens: Arc<Vec<OriginalGlyphToken>>,
    /// Current scalar offsets indexed by original token. A removed token stays removed in
    /// subsequent edits even if its display character appears again.
    pub(crate) preserved_glyph_positions: Option<Vec<Option<usize>>>,
    /// Ordered list of all constituent show-op spans owned atomically by this visual line node.
    pub op_spans: Arc<Vec<TextOpSpan>>,
    /// Exact `(operands_start, operator_end)` byte span of the primary (`op_spans[0]`) show-op.
    pub show_op_span: Option<(usize, usize)>,
    pub show_op_kind: ShowOpKind,
    /// Tracked `Tr` rendering mode active right before this show-op (for safe `3 Tr` suppression).
    pub prior_text_render_mode: u8,
    pub text_matrix_before: PdfMatrix,
    pub text_matrix_after: PdfMatrix,
    pub line_matrix_after: PdfMatrix,
    pub text_state_after: TextStateSnapshot,
    pub ctm_before: PdfMatrix,
    /// Full graphics-state snapshot mirrored into live MTRD rendering and committed PDF streams.
    pub stroke_color_argb: u32,
    pub stroke_width_pt: f32,
    pub blend_mode: BlendMode,
    pub clip_paths: Arc<Vec<ClipPath>>,
    pub page_crop_box: [f32; 4],
    pub page_rotate_deg: i32,
    pub page_width_pt: f32,
    pub page_height_pt: f32,
    /// True if the next show-op in the same `BT..ET` has no intervening `Tm`/`Td`/`TD`/`T*`/`'`/`"`.
    pub has_following_direct_show: bool,
    pub dirty_mask: u32,
    /// Immutable parse-time bounds used as anchor for collision-gated vertical paragraph flow.
    pub original_bounds_pt: PdfRect,
    /// True width constraint for within-box / within-column reflow in visual points.
    pub wrap_width_pt: f32,
    /// Enclosing column or container bounds in visual points.
    pub column_bounds_pt: Option<PdfRect>,
    /// Measured visual baseline-to-baseline leading in points.
    pub leading_pt: f32,
    /// Parse-time leading baseline in points (for detecting leading mutations).
    pub original_leading_pt: f32,
    /// True if leading_pt was explicitly modified by user formatting.
    pub leading_dirty: bool,
    /// First-line indent relative to the column left edge (`>= 0`).
    pub first_line_indent_pt: f32,
    /// Hanging indent for wrapped lines relative to line 0 (`>= 0`).
    pub hanging_indent_pt: f32,
    /// True if alignment was explicitly overridden by the user.
    pub alignment_dirty: bool,
    /// Alignment detected or active before user overrides (used when un-centering Center/Right blocks).
    pub original_alignment: TextAlignment,
    /// True if box width was explicitly resized by the user.
    pub width_dirty: bool,
    /// Horizontal left-edge offset applied via left-handle resize (visual page points).
    pub left_offset_pt: f32,
    /// Vertical flow delta (in visual points, +downward) applied by collision-gated sibling flow.
    pub flow_dy_pt: f32,
    /// Non-empty when live downward expansion overlaps stationary text or layout boundaries.
    pub obstructed_reason: Option<String>,
    /// Optional Tagged PDF MCID and structure element tag.
    pub mcid: Option<i32>,
    pub structure_tag: Option<String>,
    pub struct_block_id: Option<usize>,
    /// Optional opaque/solid highlight fill behind this frame's visual text bounds.
    pub highlight_color_argb: Option<u32>,
    /// Parse-time highlight color (used to detect highlight additions/edits/clears cleanly).
    pub original_highlight_color_argb: Option<u32>,
    /// Content-stream byte spans of `/MattarHighlight` BDC..EMC blocks attached to this node.
    pub highlight_spans: Arc<Vec<(usize, usize)>>,
    /// Content-stream byte spans of `/MattarDecoration` BDC..EMC blocks (or matched underline/strike paths).
    pub decoration_spans: Arc<Vec<(usize, usize)>>,
    /// Graphics-state CTM active at the start of each highlight/decoration byte span.
    pub graphic_span_ctms: Arc<Vec<((usize, usize), PdfMatrix)>>,
    /// Per-line metrics preserved for multi-line untouched passthrough & caret navigation.
    pub original_lines: Arc<Vec<OriginalLineMetrics>>,
}

impl TextFrameNode {
    pub(crate) fn preserved_glyph_position(&self, index: usize) -> Option<usize> {
        match &self.preserved_glyph_positions {
            Some(positions) => positions.get(index).copied().flatten(),
            None => Some(self.original_tokens[index].char_index),
        }
    }

    pub(crate) fn has_replaced_display_glyph(&self) -> bool {
        self.preserved_glyph_positions.is_some()
            && self
                .original_tokens
                .iter()
                .enumerate()
                .any(|(index, token)| {
                    token.display_only
                        && self.preserved_glyph_position(index) != Some(token.char_index)
                })
    }

    /// Returns the `ctm_before` active at a captured highlight or decoration byte span.
    pub fn ctm_for_graphic_span(&self, span: (usize, usize)) -> PdfMatrix {
        self.graphic_span_ctms
            .iter()
            .find(|(sp, _)| *sp == span)
            .map(|(_, ctm)| *ctm)
            .unwrap_or(self.ctm_before)
    }

    /// Returns true when the text content, inline styles, alignment, or explicit width changed
    /// (excluding passive sibling `flow_dy_pt` translation so shifted siblings preserve exact bytes).
    pub fn has_content_or_box_mutation(&self) -> bool {
        self.text != *self.original_text
            || self.has_replaced_display_glyph()
            || self.has_format_or_box_mutation()
    }

    fn has_common_style_or_box_mutation(&self) -> bool {
        self.alignment_dirty
            || self.width_dirty
            || self.left_offset_pt.abs() > 1e-3
            || self.highlight_color_argb != self.original_highlight_color_argb
            || self.leading_dirty
            || (self.leading_pt - self.original_leading_pt).abs() > 1e-3
            || self.runs != *self.original_runs
    }

    /// Returns true when the frame requires full run re-shaping rather than translating its
    /// original glyph positions (i.e., any content, style, alignment, width, leading, or
    /// non-translation affine scale/skew mutation).
    pub(crate) fn has_reshaping_mutation(&self) -> bool {
        let has_non_translation_transform = (self.transform.a - 1.0).abs() > 1e-4
            || self.transform.b.abs() > 1e-4
            || self.transform.c.abs() > 1e-4
            || (self.transform.d - 1.0).abs() > 1e-4;
        self.text != *self.original_text
            || self.has_replaced_display_glyph()
            || has_non_translation_transform
            || self.has_common_style_or_box_mutation()
    }

    pub(crate) fn has_format_or_box_mutation(&self) -> bool {
        self.transform != PdfMatrix::default() || self.has_common_style_or_box_mutation()
    }

    /// Returns true when the node has any net mutation compared to the originally parsed PDF state
    /// (enables byte-identical No-Op Edit round-trips).
    pub fn has_effective_mutation(&self) -> bool {
        self.has_content_or_box_mutation() || self.flow_dy_pt.abs() > 1e-3
    }

    /// Returns a human-readable script category if this frame contains complex/RTL/CJK scripts
    /// that must remain strictly read-only for byte-exact preservation.
    pub fn read_only_reason(&self) -> Option<&'static str> {
        unsupported_script_in(&self.text)
    }

    /// Returns `true` when this text frame is invisible (PDF render mode `3 Tr`, e.g. an OCR
    /// text layer over a scanned image or a suppressed underlay span).
    ///
    /// A frame is classified as invisible when every non-empty run has `render_mode == 3`,
    /// or when there are no non-empty runs and `text_state_after.text_render_mode == 3`.
    /// Frames that mix visible runs (`0`, `1`, `2` Tr) with invisible runs (`3` Tr) remain visible.
    pub fn is_invisible(&self) -> bool {
        let mut saw_non_empty_run = false;
        for run in &self.runs {
            if run.start_char >= run.end_char {
                continue;
            }
            saw_non_empty_run = true;
            let mode = run
                .graphics
                .as_ref()
                .map(|g| g.render_mode)
                .unwrap_or(self.text_state_after.text_render_mode);
            if mode != 3 {
                return false;
            }
        }
        if saw_non_empty_run {
            true
        } else {
            self.text_state_after.text_render_mode == 3
        }
    }
}

/// Detects RTL/BiDi, Indic, Southeast Asian, CJK, supplementary, and other non-Latin/Greek/Cyrillic
/// Unicode blocks that Mattar treats as explicitly read-only to prevent broken glyph reordering,
/// shaping, `u16` truncation, or silent replacement-glyph corruption.
pub fn unsupported_script_in(text: &str) -> Option<&'static str> {
    for ch in text.chars() {
        let cp = ch as u32;
        if cp == 0xFFFD || (0xD800..=0xDFFF).contains(&cp) || (0xFFF0..=0xFFFF).contains(&cp) {
            return Some("Unsupported character");
        }
        if cp < 0x0530 {
            continue;
        }
        let reason = match cp {
            0x061C | 0x200E..=0x200F | 0x202A..=0x202E | 0x2066..=0x2069 => Some("Bidirectional"),
            0x0800..=0x086F | 0x10800..=0x10FFF | 0x1E800..=0x1E95F | 0x1EE00..=0x1EEFF => {
                Some("Right-to-left")
            }
            0x0590..=0x05FF | 0xFB1D..=0xFB4F => Some("Hebrew"),
            0x0600..=0x06FF
            | 0x0700..=0x07FF
            | 0x0870..=0x08FF
            | 0xFB50..=0xFDFF
            | 0xFE70..=0xFEFF => Some("Arabic-script"),
            0x0900..=0x0DFF
            | 0x11000..=0x11FFF
            | 0x1CD0..=0x1CFF
            | 0xA800..=0xA83F
            | 0xA880..=0xA8FF => Some("Indic"),
            0x0E00..=0x109F
            | 0x1780..=0x17FF
            | 0x1900..=0x19DF
            | 0x19E0..=0x1C8F
            | 0xAA00..=0xAA5F
            | 0xAA80..=0xAADF => Some("Southeast Asian"),
            0x1100..=0x11FF
            | 0x2E80..=0x2FDF
            | 0x3040..=0x31BF
            | 0x31F0..=0x4DBF
            | 0x4E00..=0x9FFF
            | 0xA960..=0xA97F
            | 0xAC00..=0xD7FF
            | 0xF900..=0xFAFF
            | 0xFF65..=0xFFEF
            | 0x20000..=0x3FFFF => Some("Chinese, Japanese or Korean"),
            0x0530..=0x058F => Some("Armenian"),
            0x10A0..=0x10FF | 0x1C90..=0x1CBF | 0x2D00..=0x2D2F => Some("Georgian"),
            0x1200..=0x139F | 0x2D80..=0x2DDF | 0xAB00..=0xAB2F => Some("Ethiopic"),
            0x13A0..=0x13FF | 0xAB70..=0xABBF => Some("Cherokee"),
            0x1400..=0x167F | 0x18B0..=0x18FF => Some("Canadian Aboriginal"),
            0x1680..=0x16FF => Some("Ogham or Runic"),
            0x1700..=0x177F => Some("Philippine"),
            0x1800..=0x18AF => Some("Mongolian"),
            0x2C00..=0x2C5F | 0x2C80..=0x2CFF | 0x2D30..=0x2D7F => Some("Unsupported script"),
            0xA000..=0xA4CF => Some("Yi"),
            0xA4D0..=0xA71F
            | 0xA840..=0xA87F
            | 0xA900..=0xA95F
            | 0xA980..=0xA9FF
            | 0xAA60..=0xAA7F
            | 0xAAE0..=0xAAFF
            | 0xABC0..=0xABFF => Some("Unsupported script"),
            _ if cp > 0xFFFF => Some("Supplementary Unicode"),
            _ => None,
        };
        if reason.is_some() {
            return reason;
        }
    }
    None
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ImageRedactionRect {
    pub rect_pt: PdfRect,
    pub fill_color_argb: u32,
}

#[derive(Debug, Clone)]
pub struct ImageNode {
    pub id: String,
    pub page_index: usize,
    pub form_instance: Option<u32>,
    pub bounds_pt: PdfRect,
    pub original_bounds_pt: PdfRect,
    pub ctm_before: PdfMatrix,
    pub transform: PdfMatrix,
    pub xobject_name: String,
    /// Exact `(operands_start, operator_end)` byte span of `/Name Do` inside `raw_content`.
    pub raw_slice: Option<(usize, usize)>,
    /// Visual-space redaction rectangles to mask directly inside this image XObject's pixel buffer
    /// during compilation (preserving uncovered pixels while destroying covered pixel data).
    pub pending_redactions: Vec<ImageRedactionRect>,
    pub dirty_mask: u32,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum VectorPathSegment {
    MoveTo {
        x: f32,
        y: f32,
    },
    LineTo {
        x: f32,
        y: f32,
    },
    CubicTo {
        x1: f32,
        y1: f32,
        x2: f32,
        y2: f32,
        x3: f32,
        y3: f32,
    },
    Close,
}

#[derive(Debug, Clone)]
pub struct VectorPathNode {
    pub id: String,
    pub form_instance: Option<u32>,
    pub bounds_pt: PdfRect,
    pub transform: PdfMatrix,
    pub segments: Vec<VectorPathSegment>,
    pub fill_color_argb: Option<u32>,
    pub stroke_color_argb: Option<u32>,
    pub stroke_width_pt: f32,
    pub ctm_before: PdfMatrix,
    pub even_odd: bool,
    pub raw_slice: Option<(usize, usize)>,
    pub dirty_mask: u32,
}

#[derive(Debug, Clone)]
pub enum SceneNode {
    Group(GroupNode),
    TextFrame(Box<TextFrameNode>),
    Image(ImageNode),
    VectorPath(VectorPathNode),
}

impl SceneNode {
    pub fn id(&self) -> &str {
        match self {
            SceneNode::Group(n) => &n.id,
            SceneNode::TextFrame(n) => &n.id,
            SceneNode::Image(n) => &n.id,
            SceneNode::VectorPath(n) => &n.id,
        }
    }

    pub fn bounds_pt(&self) -> PdfRect {
        match self {
            SceneNode::Group(n) => n.bounds_pt,
            SceneNode::TextFrame(n) => n.bounds_pt,
            SceneNode::Image(n) => n.bounds_pt,
            SceneNode::VectorPath(n) => n.bounds_pt,
        }
    }
}

/// Records an original content-stream span removed by delete or redaction so the
/// splicer strips it while re-anchoring sibling show-ops inside the same `BT..ET`.
#[derive(Debug, Clone)]
pub struct RemovedSpan {
    pub form_instance: Option<u32>,
    pub span: (usize, usize),
    pub is_text_show: bool,
    pub show_op_kind: ShowOpKind,
    pub text_state_after: TextStateSnapshot,
    pub line_matrix_after: PdfMatrix,
    pub text_matrix_after: PdfMatrix,
    pub has_following_direct_show: bool,
}

/// Immutable retained page scene graph using `Arc` structural sharing for O(1) Undo/Redo.
#[derive(Debug, Clone)]
pub struct PageScene {
    pub page_index: usize,
    pub width_pt: f32,
    pub height_pt: f32,
    pub revision: u64,
    pub root: GroupNode,
    pub promoted_node_ids: HashSet<String>,
    pub removed_spans: Vec<RemovedSpan>,
    pub obstacles: Arc<Vec<PageObstacle>>,
    pub columns: Arc<Vec<ColumnRegion>>,
    /// Atlas font keys present in this page's `/Resources /Font` dictionary.
    pub page_font_keys: Arc<Vec<String>>,
    /// Per-Form-XObject atlas font keys present in each Form XObject's effective `/Resources /Font`.
    pub form_font_keys: Arc<HashMap<u32, Vec<String>>>,
}

enum NodeVisit {
    Keep,
    Replace(Arc<SceneNode>),
    Remove,
    Descend,
}

impl PageScene {
    pub fn hit_test(&self, x_pt: f32, y_pt: f32) -> Option<&SceneNode> {
        Self::hit_test_group(&self.root, x_pt, y_pt)
    }

    pub fn hit_test_vector(&self, x_pt: f32, y_pt: f32) -> Option<&VectorPathNode> {
        Self::hit_test_vector_in_group(&self.root, x_pt, y_pt)
    }

    fn hit_test_vector_in_group(
        group: &GroupNode,
        x_pt: f32,
        y_pt: f32,
    ) -> Option<&VectorPathNode> {
        for child in group.children.iter().rev() {
            match child.as_ref() {
                SceneNode::Group(g) => {
                    if let Some(hit) = Self::hit_test_vector_in_group(g, x_pt, y_pt) {
                        return Some(hit);
                    }
                }
                SceneNode::VectorPath(vp) => {
                    let tol = (vp.stroke_width_pt * 0.5).max(1.0);
                    let hit = if vp.fill_color_argb.is_none() && vp.stroke_color_argb.is_some() {
                        // Stroke-only (hollow) path: only the stroked perimeter is hittable,
                        // not the empty interior.
                        Self::point_on_stroke(vp, x_pt, y_pt, tol)
                    } else {
                        x_pt >= vp.bounds_pt.left - tol
                            && x_pt <= vp.bounds_pt.right + tol
                            && y_pt >= vp.bounds_pt.top - tol
                            && y_pt <= vp.bounds_pt.bottom + tol
                    };
                    if hit {
                        return Some(vp);
                    }
                }
                _ => {}
            }
        }
        None
    }

    /// Minimum distance from `(x_pt, y_pt)` to the stroked path described by `vp.segments`.
    /// Returns `true` when the point lies within `tol` of any segment (treating `Close` as
    /// joining the subpath back to its most recent `MoveTo`).
    fn point_on_stroke(vp: &VectorPathNode, x_pt: f32, y_pt: f32, tol: f32) -> bool {
        let mut min_dist = f32::INFINITY;
        let _ = visit_path_edges(&vp.segments, |x0, y0, x1, y1| {
            min_dist = min_dist.min(Self::pt_to_segment_dist(x_pt, y_pt, x0, y0, x1, y1));
            std::ops::ControlFlow::Continue(())
        });
        min_dist <= tol
    }

    /// Euclidean distance from `(px, py)` to the line segment `(x1, y1)-(x2, y2)`.
    fn pt_to_segment_dist(px: f32, py: f32, x1: f32, y1: f32, x2: f32, y2: f32) -> f32 {
        let dx = x2 - x1;
        let dy = y2 - y1;
        if dx.abs() < 1e-6 && dy.abs() < 1e-6 {
            return (px - x1).hypot(py - y1);
        }
        let t = ((px - x1) * dx + (py - y1) * dy) / (dx * dx + dy * dy);
        let t = t.clamp(0.0, 1.0);
        let cx = x1 + t * dx;
        let cy = y1 + t * dy;
        (px - cx).hypot(py - cy)
    }

    fn hit_test_group(group: &GroupNode, x_pt: f32, y_pt: f32) -> Option<&SceneNode> {
        for child in group.children.iter().rev() {
            match child.as_ref() {
                SceneNode::Group(g) => {
                    if let Some(hit) = Self::hit_test_group(g, x_pt, y_pt) {
                        return Some(hit);
                    }
                }
                SceneNode::TextFrame(tf) if tf.text.trim().is_empty() || tf.is_invisible() => {}
                other if other.bounds_pt().contains(x_pt, y_pt) => return Some(other),
                _ => {}
            }
        }
        None
    }

    pub fn find_node(&self, node_id: &str) -> Option<&SceneNode> {
        Self::find_in_group(&self.root, node_id)
    }

    pub fn find_text_node(&self, node_id: &str) -> Option<&TextFrameNode> {
        match self.find_node(node_id) {
            Some(SceneNode::TextFrame(tf)) => Some(tf),
            _ => None,
        }
    }

    /// Returns true if any node on this page has an effective mutation, deletion, or addition.
    pub fn has_effective_mutations(&self) -> bool {
        if !self.removed_spans.is_empty() {
            return true;
        }
        Self::group_has_effective_mutations(&self.root)
    }

    pub(crate) fn loses_shared_decoration(&self, frame: &TextFrameNode) -> bool {
        if frame.highlight_spans.is_empty() && frame.decoration_spans.is_empty() {
            return false;
        }
        // Deleting a line can remove the marked-content span that painted two lines.
        // Rebuild the surviving line's decoration when its original paint is removed.
        self.removed_spans.iter().any(|removed| {
            !removed.is_text_show
                && removed.form_instance == frame.form_instance
                && (frame.highlight_spans.contains(&removed.span)
                    || frame.decoration_spans.contains(&removed.span))
        })
    }

    fn group_has_effective_mutations(group: &GroupNode) -> bool {
        for child in &group.children {
            match child.as_ref() {
                SceneNode::TextFrame(tf) if tf.has_effective_mutation() => return true,
                SceneNode::Image(img) if img.dirty_mask != DirtyMask::CLEAN => return true,
                SceneNode::VectorPath(vp)
                    if vp.dirty_mask != DirtyMask::CLEAN || vp.raw_slice.is_none() =>
                {
                    return true;
                }
                SceneNode::Group(g) if Self::group_has_effective_mutations(g) => return true,
                _ => {}
            }
        }
        false
    }

    fn find_in_group<'a>(group: &'a GroupNode, node_id: &str) -> Option<&'a SceneNode> {
        for child in &group.children {
            if child.id() == node_id {
                return Some(child.as_ref());
            }
            if let SceneNode::Group(sub) = child.as_ref()
                && let Some(found) = Self::find_in_group(sub, node_id)
            {
                return Some(found);
            }
        }
        None
    }

    fn map_group_children(
        group: &GroupNode,
        visit: &mut impl FnMut(&Arc<SceneNode>) -> NodeVisit,
    ) -> GroupNode {
        let mut next_children = Vec::with_capacity(group.children.len());
        for child in &group.children {
            match visit(child) {
                NodeVisit::Keep => next_children.push(Arc::clone(child)),
                NodeVisit::Replace(next) => next_children.push(next),
                NodeVisit::Remove => {}
                NodeVisit::Descend => {
                    if let SceneNode::Group(sub) = child.as_ref() {
                        let next_sub = Self::map_group_children(sub, visit);
                        next_children.push(Arc::new(SceneNode::Group(next_sub)));
                    } else {
                        next_children.push(Arc::clone(child));
                    }
                }
            }
        }
        group.with_children(next_children)
    }

    fn update_text_frame_in_group(
        group: &GroupNode,
        node_id: &str,
        updated: &mut bool,
        mut f: impl FnMut(&TextFrameNode) -> Option<TextFrameNode>,
    ) -> GroupNode {
        Self::map_group_children(group, &mut |child| match child.as_ref() {
            SceneNode::TextFrame(tf) if tf.id == node_id => match f(tf) {
                Some(next_tf) => {
                    *updated = true;
                    NodeVisit::Replace(Arc::new(SceneNode::TextFrame(Box::new(next_tf))))
                }
                None => NodeVisit::Keep,
            },
            SceneNode::Group(_) => NodeVisit::Descend,
            _ => NodeVisit::Keep,
        })
    }

    fn rebuild_scene(
        &self,
        root: GroupNode,
        bump_revision: bool,
        promote_id: Option<String>,
        removed_spans: Option<Vec<RemovedSpan>>,
    ) -> Self {
        let mut promoted_node_ids = self.promoted_node_ids.clone();
        if let Some(id) = promote_id {
            promoted_node_ids.insert(id);
        }
        Self {
            page_index: self.page_index,
            width_pt: self.width_pt,
            height_pt: self.height_pt,
            revision: self.revision + u64::from(bump_revision),
            root,
            promoted_node_ids,
            removed_spans: removed_spans.unwrap_or_else(|| self.removed_spans.clone()),
            obstacles: Arc::clone(&self.obstacles),
            columns: Arc::clone(&self.columns),
            page_font_keys: Arc::clone(&self.page_font_keys),
            form_font_keys: Arc::clone(&self.form_font_keys),
        }
    }

    /// Promotes `node_id` for live underlay suppression without altering its text or marking a net edit.
    pub fn with_promoted_node(&self, node_id: &str) -> PdfResult<Self> {
        if self.find_node(node_id).is_none() {
            return Err(PdfError::NodeNotFound(node_id.to_string()));
        }
        if self.promoted_node_ids.contains(node_id) {
            return Ok(self.clone());
        }
        Ok(self.rebuild_scene(self.root.clone(), true, Some(node_id.to_string()), None))
    }

    /// Restores `node_id` to its parse-time text, runs, style baseline, alignment, leading,
    /// and highlight state while preserving its promoted status for live underlay suppression.
    pub fn with_reset_text_node(&self, node_id: &str) -> PdfResult<Self> {
        let mut updated = false;
        let new_root = Self::update_text_frame_in_group(&self.root, node_id, &mut updated, |tf| {
            let mut next_tf = tf.clone();
            next_tf.text = (*tf.original_text).clone();
            next_tf.runs = (*tf.original_runs).clone();
            next_tf.style_base_text = Arc::clone(&tf.original_text);
            next_tf.style_base_runs = Arc::clone(&tf.original_runs);
            next_tf.preserved_glyph_positions = None;
            next_tf.alignment = tf.original_alignment;
            next_tf.alignment_dirty = false;
            next_tf.leading_pt = tf.original_leading_pt;
            next_tf.leading_dirty = false;
            next_tf.highlight_color_argb = tf.original_highlight_color_argb;
            if let Some(first) = next_tf.original_runs.first() {
                next_tf.text_state_after.font_key = first.font_key.clone();
            }
            next_tf.bounds_pt = PdfRect {
                left: tf.original_bounds_pt.left + tf.transform.e,
                top: tf.original_bounds_pt.top + tf.transform.f + tf.flow_dy_pt,
                right: tf.original_bounds_pt.right + tf.transform.e,
                bottom: tf.original_bounds_pt.bottom + tf.transform.f + tf.flow_dy_pt,
            };
            next_tf.obstructed_reason = None;
            next_tf.dirty_mask = if next_tf.has_effective_mutation() {
                DirtyMask::GLYPHS | DirtyMask::LAYOUT
            } else {
                DirtyMask::CLEAN
            };
            Some(next_tf)
        });
        if !updated {
            return Err(PdfError::NodeNotFound(node_id.to_string()));
        }
        Ok(self.rebuild_scene(new_root, true, Some(node_id.to_string()), None))
    }

    /// Applies a rich inline style patch (bold/italic/underline/strikethrough/color/size/font_family/highlight/spacing)
    /// to `[start_char..end_char)` while preserving all surrounding runs inside the paragraph.
    pub fn with_inline_style(
        &self,
        atlas: &FontAtlas,
        node_id: &str,
        start_char: usize,
        end_char: usize,
        patch: &InlineStylePatch<'_>,
    ) -> PdfResult<Self> {
        let InlineStylePatch {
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
        } = *patch;
        let mut updated = false;
        let new_root = Self::update_text_frame_in_group(&self.root, node_id, &mut updated, |tf| {
            let mut next_tf = tf.clone();
            let prev_base_fs = next_tf
                .runs
                .first()
                .map(|r| r.font_size_pt)
                .unwrap_or(next_tf.text_state_after.font_size_pt)
                .max(1.0);
            if let Some(ld) = leading_pt {
                next_tf.leading_pt = ld.clamp(1.0, 432.0);
                next_tf.leading_dirty = true;
            }
            let len = next_tf.text.chars().count();
            let s = start_char.min(len);
            let e = end_char.min(len);
            // When modifying/clearing highlights on a partial range, materialize any inherited
            // node-level highlight onto runs that lack a run-level highlight before splitting so
            // untouched runs retain the base highlight.
            if let Some(hl) = highlight_color_argb {
                if s == 0 && e >= len {
                    next_tf.highlight_color_argb = hl;
                } else if let Some(inherited_hl) = next_tf.highlight_color_argb {
                    for run in &mut next_tf.runs {
                        if run.highlight_color_argb.is_none() {
                            run.highlight_color_argb = Some(inherited_hl);
                        }
                    }
                }
            }
            if s < e {
                next_tf.runs = update_runs_in_range(&next_tf.runs, s, e, |mid| {
                    if let Some(b) = bold {
                        mid.is_bold = b;
                        if !b
                            && let Some(graphics) = &mut mid.graphics
                            && graphics.render_mode == 2
                        {
                            graphics.render_mode = 0;
                        }
                    }
                    if let Some(it) = italic {
                        mid.is_italic = it;
                    }
                    if let Some(ul) = underline {
                        mid.is_underline = ul;
                    }
                    if let Some(st) = strikethrough {
                        mid.is_strikethrough = st;
                    }
                    if let Some(c) = color_argb {
                        mid.color_argb = c;
                        if let Some(graphics) = &mut mid.graphics {
                            graphics.fill_requires_source_paint = false;
                            graphics.fill_paint = None;
                        }
                    }
                    if let Some(sz) = font_size_pt {
                        mid.font_size_pt = sz.max(1.0);
                    }
                    if let Some(cs) = char_spacing_pt {
                        mid.char_spacing_pt = cs.clamp(-4.0, 24.0);
                    }
                    if let Some(hl) = highlight_color_argb {
                        mid.highlight_color_argb = hl;
                    }
                    if let Some(fam) = font_family {
                        let bf = crate::text::std14::fallback_bundled_for_family(
                            fam,
                            mid.is_bold,
                            mid.is_italic,
                        );
                        mid.font_key = Arc::from(atlas.unique_resource_name(
                            crate::text::std14::bundled_pdf_font_resource_key(bf),
                        ));
                    } else if bold.is_some() || italic.is_some() {
                        // Resolve inline bold/italic toggles:
                        // 1. If the current atlas handle already matches `(mid.is_bold, mid.is_italic)`,
                        //    keep `mid.font_key` unchanged for byte-exact no-op preservation.
                        // 2. Otherwise, prefer a matching sibling face in the active page/form scope.
                        // 3. Otherwise, switch to the matching styled bundled font (either matching
                        //    the current bundled/Standard-14 family or `fallback_std14_for_style`),
                        //    allocating a collision-free resource name via `atlas.unique_resource_name`.
                        let scoped_font_keys: &[String] = match next_tf.form_instance {
                            Some(inst) => self
                                .form_font_keys
                                .get(&inst)
                                .map(Vec::as_slice)
                                .unwrap_or(&[]),
                            None => self.page_font_keys.as_slice(),
                        };
                        if let Some(h) = atlas.get(&mid.font_key) {
                            if (mid.is_bold, mid.is_italic) != (h.is_bold, h.is_italic) {
                                if let Some(sibling_key) = atlas.find_sibling_font_in_scope(
                                    &mid.font_key,
                                    mid.is_bold,
                                    mid.is_italic,
                                    scoped_font_keys,
                                ) {
                                    mid.font_key = Arc::from(sibling_key);
                                } else if let Some(bf) =
                                    crate::text::std14::bundled_from_fallback_resource_key(
                                        &mid.font_key,
                                    )
                                    .or(h.bundled_font)
                                    .or_else(|| {
                                        crate::text::std14::match_bundled_font(&h.base_font)
                                    })
                                {
                                    let next_bf = crate::text::std14::bundled_with_style(
                                        bf,
                                        mid.is_bold,
                                        mid.is_italic,
                                    );
                                    mid.font_key = Arc::from(atlas.unique_resource_name(
                                        crate::text::std14::bundled_pdf_font_resource_key(next_bf),
                                    ));
                                } else {
                                    let next_std14 = crate::text::std14::fallback_std14_for_style(
                                        h.is_serif,
                                        h.is_mono,
                                        mid.is_bold,
                                        mid.is_italic,
                                    );
                                    mid.font_key = Arc::from(atlas.unique_resource_name(
                                        crate::text::std14::bundled_pdf_font_resource_key(
                                            crate::text::std14::BundledFont::Std14(next_std14),
                                        ),
                                    ));
                                }
                            }
                        } else {
                            let bf = crate::text::std14::bundled_from_fallback_resource_key(
                                &mid.font_key,
                            )
                            .or_else(|| crate::text::std14::match_bundled_font(&mid.font_key));
                            if let Some(bf) = bf {
                                let next_bf = crate::text::std14::bundled_with_style(
                                    bf,
                                    mid.is_bold,
                                    mid.is_italic,
                                );
                                mid.font_key = Arc::from(atlas.unique_resource_name(
                                    crate::text::std14::bundled_pdf_font_resource_key(next_bf),
                                ));
                            }
                        }
                    }
                });
                if (font_family.is_some() || bold.is_some() || italic.is_some())
                    && (next_tf.runs.len() == 1 || (s == 0 && e >= len))
                    && let Some(first) = next_tf.runs.first()
                {
                    next_tf.text_state_after.font_key = first.font_key.clone();
                }
                if highlight_color_argb.is_some() && !(s == 0 && e >= len) {
                    let mut non_empty = next_tf
                        .runs
                        .iter()
                        .filter(|r| r.end_char > r.start_char)
                        .map(|r| r.highlight_color_argb);
                    next_tf.highlight_color_argb = match non_empty.next() {
                        Some(Some(first_hl)) if non_empty.all(|hl| hl == Some(first_hl)) => {
                            Some(first_hl)
                        }
                        _ => None,
                    };
                }
                if leading_pt.is_none() && font_size_pt.is_some() && next_tf.leading_dirty {
                    let new_base_fs = next_tf
                        .runs
                        .first()
                        .map(|r| r.font_size_pt)
                        .unwrap_or(prev_base_fs)
                        .max(1.0);
                    next_tf.leading_pt =
                        (next_tf.leading_pt * (new_base_fs / prev_base_fs)).clamp(1.0, 432.0);
                }
                next_tf.style_base_text = Arc::new(next_tf.text.clone());
                next_tf.style_base_runs = Arc::new(next_tf.runs.clone());
            }
            if next_tf.has_effective_mutation() {
                next_tf.dirty_mask |= DirtyMask::GLYPHS | DirtyMask::LAYOUT;
                if highlight_color_argb.is_some() {
                    next_tf.dirty_mask |= DirtyMask::APPEARANCE;
                }
            } else {
                next_tf.dirty_mask = DirtyMask::CLEAN;
            }
            Some(next_tf)
        });
        if !updated {
            return Err(PdfError::NodeNotFound(node_id.to_string()));
        }
        Ok(self.rebuild_scene(new_root, true, Some(node_id.to_string()), None))
    }

    pub fn with_recolored_vector_node(
        &self,
        node_id: &str,
        fill_argb: Option<u32>,
        stroke_argb: Option<u32>,
        stroke_width_pt: Option<f32>,
    ) -> PdfResult<Self> {
        let mut found = false;
        let mut changed = false;
        let new_root = Self::map_group_children(&self.root, &mut |child| match child.as_ref() {
            SceneNode::VectorPath(vp) if vp.id == node_id => {
                found = true;
                let target_w = stroke_width_pt
                    .map(|w| w.max(0.0))
                    .unwrap_or(vp.stroke_width_pt);
                if vp.fill_color_argb != fill_argb
                    || vp.stroke_color_argb != stroke_argb
                    || (vp.stroke_width_pt - target_w).abs() > 1e-4
                {
                    let mut n = vp.clone();
                    n.fill_color_argb = fill_argb;
                    n.stroke_color_argb = stroke_argb;
                    n.stroke_width_pt = target_w;
                    n.dirty_mask |= DirtyMask::APPEARANCE;
                    changed = true;
                    NodeVisit::Replace(Arc::new(SceneNode::VectorPath(n)))
                } else {
                    NodeVisit::Keep
                }
            }
            SceneNode::Group(_) => NodeVisit::Descend,
            _ => NodeVisit::Keep,
        });
        if !found {
            return Err(PdfError::NodeNotFound(node_id.to_string()));
        }
        Ok(self.rebuild_scene(
            new_root,
            changed,
            changed.then(|| node_id.to_string()),
            None,
        ))
    }

    /// Structural-sharing update: clones only the ancestor path to `node_id`.
    pub(crate) fn with_updated_text_at_caret(
        &self,
        node_id: &str,
        new_text: String,
        caret: Option<usize>,
        font_atlas: &crate::text::font::FontAtlas,
    ) -> PdfResult<Self> {
        let mut updated = false;
        let new_root = Self::update_text_frame_in_group(&self.root, node_id, &mut updated, |tf| {
            let mut next_tf = tf.clone();
            next_tf.runs = if !tf.original_tokens.is_empty() && new_text != tf.text {
                let old: Vec<_> = tf.text.chars().collect();
                let new: Vec<_> = new_text.chars().collect();
                let offsets = unchanged_scalar_offsets(tf, &old, &new, caret, font_atlas);
                next_tf.preserved_glyph_positions = Some(remap_glyph_positions(tf, &offsets));
                if *tf.style_base_text == tf.text && tf.style_base_runs.len() > 1 {
                    update_runs_for_matched_text(&offsets, new.len(), &tf.style_base_runs)
                } else {
                    update_runs_for_text_edit(&tf.style_base_text, &new_text, &tf.style_base_runs)
                }
            } else {
                update_runs_for_text_edit(&tf.style_base_text, &new_text, &tf.style_base_runs)
            };
            next_tf.text = new_text.clone();
            // Advance the style baseline only when all distinct styled runs remain active;
            // if an intermediate backspace/IME replacement temporarily emptied a styled run
            // (e.g. deleting a differently colored token before retyping it), keep the prior
            // baseline so re-entering text restores the run's exact style in real time.
            if next_tf.runs.len() >= tf.style_base_runs.len() && !next_tf.text.is_empty() {
                next_tf.style_base_text = Arc::new(next_tf.text.clone());
                next_tf.style_base_runs = Arc::new(next_tf.runs.clone());
            }
            if next_tf.has_effective_mutation() {
                next_tf.dirty_mask |= DirtyMask::LAYOUT;
            } else {
                next_tf.dirty_mask = DirtyMask::CLEAN;
            }
            Some(next_tf)
        });
        if !updated {
            return Err(PdfError::NodeNotFound(node_id.to_string()));
        }
        Ok(self.rebuild_scene(new_root, true, Some(node_id.to_string()), None))
    }

    /// O(1) transform mutation (`DirtyMask::TRANSFORM`) for moving/scaling any TextFrame, Image,
    /// or VectorPath node without re-shaping glyphs.
    pub fn with_transformed_node(
        &self,
        node_id: &str,
        dx_pt: f32,
        dy_pt: f32,
        scale_x: f32,
        scale_y: f32,
    ) -> PdfResult<Self> {
        let mut updated = false;
        let new_root = Self::map_group_children(&self.root, &mut |child| match child.as_ref() {
            SceneNode::TextFrame(tf) if tf.id == node_id => {
                let mut n = tf.clone();
                let pure_width_reflow = dx_pt.abs() < 1e-4
                    && dy_pt.abs() < 1e-4
                    && (scale_y - 1.0).abs() < 1e-4
                    && (scale_x - 1.0).abs() > 1e-4;
                if pure_width_reflow {
                    let min_w = n.runs.first().map(|r| r.font_size_pt * 2.0).unwrap_or(16.0);
                    let base_w = if n.width_dirty {
                        n.wrap_width_pt
                    } else {
                        n.bounds_pt.width()
                    };
                    n.wrap_width_pt = (base_w * scale_x.max(0.1))
                        .max(min_w)
                        .min((n.page_width_pt - 12.0).max(min_w));
                    n.width_dirty = true;
                    n.dirty_mask |= DirtyMask::LAYOUT;
                } else {
                    let sx = scale_x.max(0.1);
                    let sy = scale_y.max(0.1);
                    n.transform.a *= sx;
                    n.transform.d *= sy;
                    n.transform.e += dx_pt;
                    n.transform.f += dy_pt;
                    n.bounds_pt = PdfRect {
                        left: n.bounds_pt.left + dx_pt,
                        top: n.bounds_pt.top + dy_pt,
                        right: n.bounds_pt.left + dx_pt + n.bounds_pt.width() * sx,
                        bottom: n.bounds_pt.top + dy_pt + n.bounds_pt.height() * sy,
                    };
                    n.dirty_mask |= DirtyMask::TRANSFORM;
                }
                updated = true;
                NodeVisit::Replace(Arc::new(SceneNode::TextFrame(n)))
            }
            SceneNode::Image(img) if img.id == node_id => {
                let mut n = img.clone();
                let sx = scale_x.max(0.05);
                let sy = scale_y.max(0.05);
                n.transform.a *= sx;
                n.transform.d *= sy;
                n.transform.e += dx_pt;
                n.transform.f += dy_pt;
                n.bounds_pt = PdfRect {
                    left: n.bounds_pt.left + dx_pt,
                    top: n.bounds_pt.top + dy_pt,
                    right: n.bounds_pt.left + dx_pt + n.bounds_pt.width() * sx,
                    bottom: n.bounds_pt.top + dy_pt + n.bounds_pt.height() * sy,
                };
                n.dirty_mask |= DirtyMask::TRANSFORM;
                updated = true;
                NodeVisit::Replace(Arc::new(SceneNode::Image(n)))
            }
            SceneNode::VectorPath(vp) if vp.id == node_id => {
                let mut n = vp.clone();
                n.transform.e += dx_pt;
                n.transform.f += dy_pt;
                n.bounds_pt = PdfRect {
                    left: n.bounds_pt.left + dx_pt,
                    top: n.bounds_pt.top + dy_pt,
                    right: n.bounds_pt.right + dx_pt,
                    bottom: n.bounds_pt.bottom + dy_pt,
                };
                n.dirty_mask |= DirtyMask::TRANSFORM;
                updated = true;
                NodeVisit::Replace(Arc::new(SceneNode::VectorPath(n)))
            }
            SceneNode::Group(_) => NodeVisit::Descend,
            _ => NodeVisit::Keep,
        });
        if !updated {
            return Err(PdfError::NodeNotFound(node_id.to_string()));
        }
        Ok(self.rebuild_scene(new_root, true, Some(node_id.to_string()), None))
    }

    /// Resizes a text box's target wrap width for native within-box reflow (preserving font scale).
    pub fn with_text_box_width(&self, node_id: &str, new_width_pt: f32) -> PdfResult<Self> {
        let mut updated = false;
        let new_root = Self::update_text_frame_in_group(&self.root, node_id, &mut updated, |tf| {
            let mut n = tf.clone();
            let min_w = n.runs.first().map(|r| r.font_size_pt * 2.0).unwrap_or(16.0);
            n.wrap_width_pt = new_width_pt
                .max(min_w)
                .min((n.page_width_pt - 12.0).max(min_w));
            n.width_dirty = true;
            n.dirty_mask |= DirtyMask::LAYOUT;
            Some(n)
        });
        if !updated {
            return Err(PdfError::NodeNotFound(node_id.to_string()));
        }
        Ok(self.rebuild_scene(new_root, true, Some(node_id.to_string()), None))
    }

    /// Resizes a text box from its left edge: shifts the left edge by [delta_x_pt] while setting
    /// the new wrap width to [new_width_pt] so the right edge stays anchored.
    pub fn with_text_box_left_resize(
        &self,
        node_id: &str,
        delta_x_pt: f32,
        new_width_pt: f32,
    ) -> PdfResult<Self> {
        let mut updated = false;
        let new_root = Self::update_text_frame_in_group(&self.root, node_id, &mut updated, |tf| {
            let mut n = tf.clone();
            let min_w = n.runs.first().map(|r| r.font_size_pt * 2.0).unwrap_or(16.0);
            n.wrap_width_pt = new_width_pt
                .max(min_w)
                .min((n.page_width_pt - 12.0).max(min_w));
            n.left_offset_pt += delta_x_pt;
            n.width_dirty = true;
            n.dirty_mask |= DirtyMask::LAYOUT | DirtyMask::TRANSFORM;
            Some(n)
        });
        if !updated {
            return Err(PdfError::NodeNotFound(node_id.to_string()));
        }
        Ok(self.rebuild_scene(new_root, true, Some(node_id.to_string()), None))
    }

    /// Sets explicit paragraph alignment (`Left`/`Center`/`Right`/`Justify`) for `node_id`.
    pub fn with_text_alignment(&self, node_id: &str, alignment: TextAlignment) -> PdfResult<Self> {
        let mut updated = false;
        let new_root = Self::update_text_frame_in_group(&self.root, node_id, &mut updated, |tf| {
            let mut n = tf.clone();
            if n.alignment != alignment {
                n.alignment = alignment;
                n.alignment_dirty = true;
                n.dirty_mask |= DirtyMask::LAYOUT;
            }
            Some(n)
        });
        if !updated {
            return Err(PdfError::NodeNotFound(node_id.to_string()));
        }
        Ok(self.rebuild_scene(new_root, true, Some(node_id.to_string()), None))
    }

    /// Applies collision-gated vertical `flow_dy_pt` shifts to sibling nodes and updates the
    /// visual bounds of mutated text frames after re-shaping.
    pub fn with_flow_shifts(
        &self,
        shifts: &std::collections::HashMap<String, f32>,
        any_changed: &mut bool,
    ) -> Self {
        let new_root = Self::map_group_children(&self.root, &mut |child| match child.as_ref() {
            SceneNode::TextFrame(tf) => {
                if let Some(&dy) = shifts.get(&tf.id)
                    && (tf.flow_dy_pt - dy).abs() > 0.25
                {
                    let mut n = tf.clone();
                    let delta_dy = dy - tf.flow_dy_pt;
                    n.flow_dy_pt = dy;
                    n.bounds_pt = PdfRect {
                        left: n.bounds_pt.left,
                        top: n.bounds_pt.top + delta_dy,
                        right: n.bounds_pt.right,
                        bottom: n.bounds_pt.bottom + delta_dy,
                    };
                    if n.has_effective_mutation() {
                        n.dirty_mask |= DirtyMask::TRANSFORM;
                    }
                    *any_changed = true;
                    return NodeVisit::Replace(Arc::new(SceneNode::TextFrame(n)));
                }
                NodeVisit::Keep
            }
            SceneNode::Group(_) => NodeVisit::Descend,
            _ => NodeVisit::Keep,
        });
        if !*any_changed {
            return self.clone();
        }
        self.rebuild_scene(new_root, true, None, None)
    }

    /// Updates a node's runtime `bounds_pt` and flow obstruction state in a single scene pass.
    pub fn with_updated_node_bounds_and_obstruction(
        &self,
        node_id: &str,
        new_bounds: PdfRect,
        reason: Option<String>,
    ) -> Self {
        let mut updated = false;
        let new_root = Self::update_text_frame_in_group(&self.root, node_id, &mut updated, |tf| {
            let mut n = tf.clone();
            n.bounds_pt = new_bounds;
            if n.obstructed_reason != reason {
                n.obstructed_reason = reason.clone();
                if reason.is_some() {
                    n.dirty_mask |= DirtyMask::COLLISION;
                } else {
                    n.dirty_mask &= !DirtyMask::COLLISION;
                }
            }
            Some(n)
        });
        if !updated {
            return self.clone();
        }
        self.rebuild_scene(new_root, false, None, None)
    }

    /// Rotates a `TextFrameNode` around its visual center by `delta_degrees` counter-clockwise.
    pub fn with_rotated_node(&self, node_id: &str, delta_degrees: f32) -> PdfResult<Self> {
        let mut updated = false;
        let mut matrix_err: Option<PdfError> = None;
        let new_root = Self::update_text_frame_in_group(&self.root, node_id, &mut updated, |tf| {
            let Some(inv_ctm) = invert_pdf_matrix(tf.ctm_before) else {
                matrix_err = Some(PdfError::InvalidPdf(format!(
                    "Cannot rotate text node '{node_id}' with singular CTM"
                )));
                return None;
            };
            let mut n = tf.clone();
            let rad = delta_degrees.to_radians();
            let (sin_a, cos_a) = rad.sin_cos();
            let (cx_pdf, cy_pdf) = visual_point_to_pdf(
                n.bounds_pt.center_x(),
                n.bounds_pt.center_y(),
                n.page_crop_box,
                n.page_rotate_deg,
            );
            let to_origin = PdfMatrix {
                a: 1.0,
                b: 0.0,
                c: 0.0,
                d: 1.0,
                e: -cx_pdf,
                f: -cy_pdf,
            };
            let rot_m = PdfMatrix {
                a: cos_a,
                b: sin_a,
                c: -sin_a,
                d: cos_a,
                e: 0.0,
                f: 0.0,
            };
            let back = PdfMatrix {
                a: 1.0,
                b: 0.0,
                c: 0.0,
                d: 1.0,
                e: cx_pdf,
                f: cy_pdf,
            };
            let pivot_rot = to_origin.concat(rot_m).concat(back);
            n.text_matrix_before = n
                .text_matrix_before
                .concat(n.ctm_before)
                .concat(pivot_rot)
                .concat(inv_ctm);
            n.text_matrix_after = n
                .text_matrix_after
                .concat(n.ctm_before)
                .concat(pivot_rot)
                .concat(inv_ctm);
            let lin_rot = PdfMatrix {
                a: n.transform.a * cos_a - n.transform.b * sin_a,
                b: n.transform.a * sin_a + n.transform.b * cos_a,
                c: n.transform.c * cos_a - n.transform.d * sin_a,
                d: n.transform.c * sin_a + n.transform.d * cos_a,
                e: n.transform.e,
                f: n.transform.f,
            };
            n.transform = lin_rot;
            n.dirty_mask |= DirtyMask::TRANSFORM | DirtyMask::LAYOUT;
            Some(n)
        });
        if let Some(err) = matrix_err {
            return Err(err);
        }
        if !updated {
            return Err(PdfError::NodeNotFound(node_id.to_string()));
        }
        Ok(self.rebuild_scene(new_root, true, Some(node_id.to_string()), None))
    }

    /// Removes a scene node from the Z-ordered page tree cleanly and records its removed span.
    pub fn with_deleted_node(&self, node_id: &str) -> PdfResult<Self> {
        let mut removed = false;
        let mut removed_spans = self.removed_spans.clone();
        let new_root = Self::map_group_children(&self.root, &mut |child| {
            if child.id() == node_id {
                removed = true;
                record_removed_span(child.as_ref(), &mut removed_spans);
                NodeVisit::Remove
            } else if matches!(child.as_ref(), SceneNode::Group(_)) {
                NodeVisit::Descend
            } else {
                NodeVisit::Keep
            }
        });
        if !removed {
            return Err(PdfError::NodeNotFound(node_id.to_string()));
        }
        Ok(self.rebuild_scene(
            new_root,
            true,
            Some(format!("deleted:{node_id}")),
            Some(removed_spans),
        ))
    }

    /// Appends a new `TextFrameNode` cleanly onto `PageScene`.
    pub fn with_added_text_node(&self, node: TextFrameNode) -> Self {
        let mut next_children = self.root.children.clone();
        let id = node.id.clone();
        next_children.push(Arc::new(SceneNode::TextFrame(Box::new(node))));
        self.rebuild_scene(self.root.with_children(next_children), true, Some(id), None)
    }

    /// Returns the visual page-space rectangles covered by active redaction boxes.
    ///
    /// Redaction boxes are tracked by their deterministic `p{page}_redact_{revision}` id so
    /// ordinary black vector rectangles (which use the same scene node type) are never treated
    /// as redactions. The compiler uses these rectangles to force a compact full rewrite and to
    /// strip intersecting page annotations and their appearance/payload objects.
    pub fn redaction_rects(&self) -> Vec<PdfRect> {
        let prefix = format!("p{}_redact_", self.page_index);
        let mut out = Vec::new();
        Self::collect_redaction_rects(&self.root, &prefix, &mut out);
        out
    }

    fn collect_redaction_rects(group: &GroupNode, prefix: &str, out: &mut Vec<PdfRect>) {
        for child in &group.children {
            match child.as_ref() {
                SceneNode::VectorPath(vp) if vp.id.starts_with(prefix) => {
                    out.push(vp.bounds_pt);
                }
                SceneNode::Group(sub) => Self::collect_redaction_rects(sub, prefix, out),
                _ => {}
            }
        }
    }

    /// Precision content redaction using shaped per-glyph visual bounds when available:
    /// - `TextFrameNode`: removes only characters intersecting `rect_pt`, preserving uncovered
    ///   text on the left/right/above/below at its original position while physically purging
    ///   redacted characters from the compiled PDF stream.
    /// - `VectorPathNode`: preserves existing redaction boxes and clips stroke-only paths via
    ///   Liang-Barsky line subtraction and de Casteljau curve subdivision so uncovered segments
    ///   survive while covered portions are physically removed.
    /// - `ImageNode`: when listed in `maskable_image_ids` and not nearly fully covered (`< 90%`),
    ///   queues pixel-level masking instead of deleting the entire image.
    pub fn with_redacted_region_precision(
        &self,
        rect_pt: PdfRect,
        fill_color_argb: u32,
        glyph_bounds: Option<&GlyphBoundsMap>,
        space_advances: Option<&HashMap<String, f32>>,
        maskable_image_ids: Option<&HashSet<String>>,
    ) -> (Self, usize) {
        let mut stripped_count = 0usize;
        let mut removed_spans = self.removed_spans.clone();
        let redact_prefix = format!("p{}_redact_", self.page_index);
        let mut filtered_root = Self::map_group_children(&self.root, &mut |child| match child
            .as_ref()
        {
            SceneNode::TextFrame(tf) if tf.bounds_pt.intersects(rect_pt) => {
                let g_boxes = glyph_bounds.and_then(|m| m.get(&tf.id)).map(Vec::as_slice);
                let space_adv = space_advances.and_then(|m| m.get(&tf.id)).copied();
                match redact_text_frame(tf, rect_pt, g_boxes, space_adv) {
                    TextRedactOutcome::Keep => NodeVisit::Keep,
                    TextRedactOutcome::RemoveAll => {
                        stripped_count += 1;
                        record_removed_span(child.as_ref(), &mut removed_spans);
                        NodeVisit::Remove
                    }
                    TextRedactOutcome::Replace(updated_tf) => {
                        stripped_count += 1;
                        NodeVisit::Replace(Arc::new(SceneNode::TextFrame(updated_tf)))
                    }
                }
            }
            SceneNode::Image(img) if img.bounds_pt.intersects(rect_pt) => {
                let (fx, fy) = rect_overlap_fraction(img.bounds_pt, rect_pt);
                let can_mask = maskable_image_ids.is_some_and(|s| s.contains(&img.id));
                if can_mask && (fx * fy) < 0.90 {
                    let mut updated = img.clone();
                    updated.pending_redactions.push(ImageRedactionRect {
                        rect_pt,
                        fill_color_argb,
                    });
                    updated.dirty_mask |= DirtyMask::APPEARANCE;
                    stripped_count += 1;
                    return NodeVisit::Replace(Arc::new(SceneNode::Image(updated)));
                }
                if !should_redact_image(img, rect_pt) {
                    return NodeVisit::Keep;
                }
                stripped_count += 1;
                record_removed_span(child.as_ref(), &mut removed_spans);
                NodeVisit::Remove
            }
            SceneNode::VectorPath(vp) if vp.bounds_pt.intersects(rect_pt) => {
                match redact_vector_path(vp, rect_pt, self.width_pt, self.height_pt, &redact_prefix)
                {
                    VectorRedactOutcome::Keep => NodeVisit::Keep,
                    VectorRedactOutcome::Remove => {
                        stripped_count += 1;
                        record_removed_span(child.as_ref(), &mut removed_spans);
                        NodeVisit::Remove
                    }
                    VectorRedactOutcome::Replace(updated_vp) => {
                        stripped_count += 1;
                        NodeVisit::Replace(Arc::new(SceneNode::VectorPath(updated_vp)))
                    }
                }
            }
            SceneNode::Group(_) => NodeVisit::Descend,
            _ => NodeVisit::Keep,
        });
        let redact_id = format!("p{}_redact_{}", self.page_index, self.revision + 1);
        let redaction_box = VectorPathNode {
            id: redact_id.clone(),
            form_instance: None,
            bounds_pt: rect_pt,
            transform: PdfMatrix::default(),
            segments: vec![
                VectorPathSegment::MoveTo {
                    x: rect_pt.left,
                    y: rect_pt.top,
                },
                VectorPathSegment::LineTo {
                    x: rect_pt.right,
                    y: rect_pt.top,
                },
                VectorPathSegment::LineTo {
                    x: rect_pt.right,
                    y: rect_pt.bottom,
                },
                VectorPathSegment::LineTo {
                    x: rect_pt.left,
                    y: rect_pt.bottom,
                },
                VectorPathSegment::Close,
            ],
            fill_color_argb: Some(fill_color_argb),
            stroke_color_argb: None,
            stroke_width_pt: 0.0,
            ctm_before: PdfMatrix::default(),
            even_odd: false,
            raw_slice: None,
            dirty_mask: DirtyMask::APPEARANCE,
        };
        filtered_root
            .children
            .push(Arc::new(SceneNode::VectorPath(redaction_box)));
        (
            self.rebuild_scene(filtered_root, true, Some(redact_id), Some(removed_spans)),
            stripped_count,
        )
    }
}

pub type GlyphBoundsMap = HashMap<String, Vec<(usize, PdfRect, f32)>>;

enum TextRedactOutcome {
    Keep,
    RemoveAll,
    Replace(Box<TextFrameNode>),
}

fn rect_overlap_fraction(glyph: PdfRect, redact: PdfRect) -> (f32, f32) {
    let gl = glyph.left.min(glyph.right);
    let gr = glyph.left.max(glyph.right);
    let gt = glyph.top.min(glyph.bottom);
    let gb = glyph.top.max(glyph.bottom);
    let rl = redact.left.min(redact.right);
    let rr = redact.left.max(redact.right);
    let rt = redact.top.min(redact.bottom);
    let rb = redact.top.max(redact.bottom);
    let ox = (gr.min(rr) - gl.max(rl)).max(0.0);
    let oy = (gb.min(rb) - gt.max(rt)).max(0.0);
    let gw = (gr - gl).max(0.0);
    let gh = (gb - gt).max(0.0);
    let fx = if gw > 1e-3 {
        ox / gw
    } else if ox > 0.0 {
        1.0
    } else {
        0.0
    };
    let fy = if gh > 1e-3 {
        oy / gh
    } else if oy > 0.0 {
        1.0
    } else {
        0.0
    };
    (fx, fy)
}

fn redact_text_frame(
    tf: &TextFrameNode,
    rect_pt: PdfRect,
    glyph_boxes: Option<&[(usize, PdfRect, f32)]>,
    space_adv_pt: Option<f32>,
) -> TextRedactOutcome {
    // Complex/RTL/CJK scripts cannot be safely re-shaped for partial edits; remove the frame if
    // it meaningfully overlaps the redaction box.
    if tf.read_only_reason().is_some() {
        let (fx, fy) = rect_overlap_fraction(tf.bounds_pt, rect_pt);
        return if fx > 0.10 && fy > 0.15 {
            TextRedactOutcome::RemoveAll
        } else {
            TextRedactOutcome::Keep
        };
    }

    let old_chars: Vec<char> = tf.text.chars().collect();
    if old_chars.is_empty() {
        return TextRedactOutcome::RemoveAll;
    }

    let mut char_hit = vec![false; old_chars.len()];
    let mut char_adv = vec![0.0f32; old_chars.len()];
    let mut used_glyph_boxes = false;

    if let Some(boxes) = glyph_boxes
        && !boxes.is_empty()
    {
        used_glyph_boxes = true;
        for &(char_idx, g_rect, adv) in boxes {
            if char_idx < old_chars.len() {
                let measured_adv = if adv > 0.0 { adv } else { g_rect.width() };
                char_adv[char_idx] = char_adv[char_idx].max(measured_adv);
                let (fx, fy) = rect_overlap_fraction(g_rect, rect_pt);
                // Require >10% horizontal overlap and >15% vertical overlap so touching an
                // adjacent character's side bearing or an adjacent line's ascender padding
                // never deletes uncovered text, while any covered glyph is redacted.
                if fx > 0.10 && fy > 0.15 {
                    char_hit[char_idx] = true;
                }
            }
        }
    }

    if !used_glyph_boxes {
        let (_, fy_frame) = rect_overlap_fraction(tf.bounds_pt, rect_pt);
        if fy_frame <= 0.15 {
            return TextRedactOutcome::Keep;
        }
        let bl = tf.bounds_pt.left.min(tf.bounds_pt.right);
        let br = tf.bounds_pt.left.max(tf.bounds_pt.right);
        let bt = tf.bounds_pt.top.min(tf.bounds_pt.bottom);
        let bb = tf.bounds_pt.top.max(tf.bounds_pt.bottom);
        let bh = (bb - bt).max(1e-3);
        let rl = rect_pt.left.min(rect_pt.right);
        let rr = rect_pt.left.max(rect_pt.right);
        let rt = rect_pt.top.min(rect_pt.bottom);
        let rb = rect_pt.top.max(rect_pt.bottom);

        let mut lines: Vec<(usize, usize)> = Vec::new();
        let mut line_start = 0usize;
        for (i, &ch) in old_chars.iter().enumerate() {
            if ch == '\n' {
                lines.push((line_start, i));
                line_start = i + 1;
            }
        }
        lines.push((line_start, old_chars.len()));
        let line_count = lines.len().max(1);
        let shift_x = tf.transform.e;
        let shift_y = tf.transform.f + tf.flow_dy_pt;
        let use_orig_lines = tf.original_lines.len() == line_count;

        for (li, (l_start, l_end)) in lines.into_iter().enumerate() {
            let line_len = l_end - l_start;
            if line_len == 0 {
                continue;
            }
            let (ly0, ly1, lx0, lx1) = if use_orig_lines {
                let lm = &tf.original_lines[li];
                let mt = lm.bounds_pt.top.min(lm.bounds_pt.bottom) + shift_y;
                let mb = lm.bounds_pt.top.max(lm.bounds_pt.bottom) + shift_y;
                let ml = lm.bounds_pt.left.min(lm.bounds_pt.right) + shift_x;
                let mr = lm.bounds_pt.left.max(lm.bounds_pt.right) + shift_x;
                let (yt, yb) = if mb - mt > 1e-3 {
                    (mt, mb)
                } else {
                    (
                        bt + bh * (li as f32 / line_count as f32),
                        bt + bh * ((li + 1) as f32 / line_count as f32),
                    )
                };
                let (xl, xr) = if mr - ml > 1e-3 { (ml, mr) } else { (bl, br) };
                (yt, yb, xl, xr)
            } else {
                (
                    bt + bh * (li as f32 / line_count as f32),
                    bt + bh * ((li + 1) as f32 / line_count as f32),
                    bl,
                    br,
                )
            };
            let line_h = (ly1 - ly0).max(1e-3);
            let oy = (ly1.min(rb) - ly0.max(rt)).max(0.0);
            if oy / line_h <= 0.15 {
                continue;
            }
            let line_w = (lx1 - lx0).max(1e-3);
            let n = line_len as f32;
            for offset in 0..line_len {
                let idx = l_start + offset;
                let x0 = lx0 + line_w * (offset as f32 / n);
                let x1 = lx0 + line_w * ((offset + 1) as f32 / n);
                let cw = (x1 - x0).max(1e-3);
                char_adv[idx] = cw;
                let ox = (x1.min(rr) - x0.max(rl)).max(0.0);
                if ox / cw > 0.10 {
                    char_hit[idx] = true;
                }
            }
        }
    }

    let mut hit_non_ws = 0usize;
    let mut surviving_non_ws = 0usize;
    for (i, &ch) in old_chars.iter().enumerate() {
        if ch.is_whitespace() {
            continue;
        }
        if char_hit[i] {
            hit_non_ws += 1;
        } else {
            surviving_non_ws += 1;
        }
    }

    if hit_non_ws == 0 {
        return TextRedactOutcome::Keep;
    }
    if surviving_non_ws == 0 {
        return TextRedactOutcome::RemoveAll;
    }

    // Partial redaction: build new_text preserving uncovered characters in place by replacing
    // redacted runs that have surviving text to their right on the same line with width-matched
    // spaces, and omitting trailing redacted runs at line ends.
    let font_size = tf
        .runs
        .first()
        .map(|r| r.font_size_pt)
        .unwrap_or(12.0)
        .max(1.0);
    let space_adv = space_adv_pt
        .filter(|&w| w > 0.5)
        .unwrap_or_else(|| (font_size * 0.28).max(1.5));

    let mut new_text = String::with_capacity(tf.text.len());
    let mut offsets: Vec<Option<usize>> = vec![None; old_chars.len()];
    let mut new_char_len = 0usize;
    let mut line_residual = 0.0f32;
    let mut prev_surviving_non_ws = false;
    let mut i = 0usize;
    while i < old_chars.len() {
        if !char_hit[i] {
            let ch = old_chars[i];
            new_text.push(ch);
            offsets[i] = Some(new_char_len);
            new_char_len += 1;
            if ch == '\n' {
                line_residual = 0.0;
                prev_surviving_non_ws = false;
            } else {
                prev_surviving_non_ws = !ch.is_whitespace();
            }
            i += 1;
            continue;
        }
        // Gather contiguous redacted run on the same line (stopping at '\n').
        let mut run_width = 0.0f32;
        while i < old_chars.len() && char_hit[i] && old_chars[i] != '\n' {
            let w = char_adv[i];
            run_width += if w > 0.1 { w } else { font_size * 0.5 };
            i += 1;
        }
        // Check whether any surviving non-whitespace char follows on the same line.
        let mut has_surviving_after = false;
        let next_is_non_ws = i < old_chars.len()
            && old_chars[i] != '\n'
            && !char_hit[i]
            && !old_chars[i].is_whitespace();
        let mut j = i;
        while j < old_chars.len() && old_chars[j] != '\n' {
            if !char_hit[j] && !old_chars[j].is_whitespace() {
                has_surviving_after = true;
                break;
            }
            j += 1;
        }
        if has_surviving_after {
            let target = run_width + line_residual;
            let min_spaces = if prev_surviving_non_ws && next_is_non_ws {
                1.0
            } else {
                0.0
            };
            let n_spaces = (target / space_adv).round().clamp(min_spaces, 200.0) as usize;
            line_residual = target - (n_spaces as f32) * space_adv;
            for _ in 0..n_spaces {
                new_text.push(' ');
                new_char_len += 1;
            }
            prev_surviving_non_ws = false;
        }
    }

    if new_text.trim().is_empty() {
        return TextRedactOutcome::RemoveAll;
    }

    let mut next_tf = tf.clone();
    next_tf.preserved_glyph_positions = Some(remap_glyph_positions(tf, &offsets));
    next_tf.runs = if !tf.runs.is_empty() {
        update_runs_for_matched_text(&offsets, new_char_len, &tf.runs)
    } else {
        Vec::new()
    };
    next_tf.text = new_text.clone();
    next_tf.style_base_text = Arc::new(new_text);
    next_tf.style_base_runs = Arc::new(next_tf.runs.clone());
    next_tf.dirty_mask |= DirtyMask::LAYOUT | DirtyMask::GLYPHS;
    TextRedactOutcome::Replace(Box::new(next_tf))
}

enum VectorRedactOutcome {
    Keep,
    Remove,
    Replace(VectorPathNode),
}

fn liang_barsky_clip(x0: f32, y0: f32, x1: f32, y1: f32, bounds: [f32; 4]) -> Option<(f32, f32)> {
    let [min_x, min_y, max_x, max_y] = bounds;
    let dx = x1 - x0;
    let dy = y1 - y0;
    let mut t0 = 0.0f32;
    let mut t1 = 1.0f32;
    for (p, q) in [
        (-dx, x0 - min_x),
        (dx, max_x - x0),
        (-dy, y0 - min_y),
        (dy, max_y - y0),
    ] {
        if p.abs() < 1e-6 {
            if q < 0.0 {
                return None;
            }
        } else {
            let r = q / p;
            if p < 0.0 {
                if r > t1 {
                    return None;
                }
                if r > t0 {
                    t0 = r;
                }
            } else {
                if r < t0 {
                    return None;
                }
                if r < t1 {
                    t1 = r;
                }
            }
        }
    }
    (t0 <= t1).then_some((t0, t1))
}

fn segment_intersects_rect(x0: f32, y0: f32, x1: f32, y1: f32, rect: PdfRect, tol: f32) -> bool {
    let min_x = rect.left.min(rect.right) - tol;
    let max_x = rect.left.max(rect.right) + tol;
    let min_y = rect.top.min(rect.bottom) - tol;
    let max_y = rect.top.max(rect.bottom) + tol;
    liang_barsky_clip(x0, y0, x1, y1, [min_x, min_y, max_x, max_y]).is_some()
}

fn push_clipped_line(
    out: &mut Vec<VectorPathSegment>,
    out_cur: &mut Option<(f32, f32)>,
    x0: f32,
    y0: f32,
    x1: f32,
    y1: f32,
) {
    let same_pt =
        |a: (f32, f32), b: (f32, f32)| (a.0 - b.0).abs() <= 1e-3 && (a.1 - b.1).abs() <= 1e-3;
    if !out_cur.is_some_and(|c| same_pt(c, (x0, y0))) {
        out.push(VectorPathSegment::MoveTo { x: x0, y: y0 });
    }
    out.push(VectorPathSegment::LineTo { x: x1, y: y1 });
    *out_cur = Some((x1, y1));
}

fn push_clipped_cubic(
    out: &mut Vec<VectorPathSegment>,
    out_cur: &mut Option<(f32, f32)>,
    p0: (f32, f32),
    p1: (f32, f32),
    p2: (f32, f32),
    p3: (f32, f32),
) {
    let same_pt =
        |a: (f32, f32), b: (f32, f32)| (a.0 - b.0).abs() <= 1e-3 && (a.1 - b.1).abs() <= 1e-3;
    if !out_cur.is_some_and(|c| same_pt(c, p0)) {
        out.push(VectorPathSegment::MoveTo { x: p0.0, y: p0.1 });
    }
    out.push(VectorPathSegment::CubicTo {
        x1: p1.0,
        y1: p1.1,
        x2: p2.0,
        y2: p2.1,
        x3: p3.0,
        y3: p3.1,
    });
    *out_cur = Some(p3);
}

fn subtract_line_segment(
    p0: (f32, f32),
    p1: (f32, f32),
    rect: [f32; 4],
    out: &mut Vec<VectorPathSegment>,
    out_cur: &mut Option<(f32, f32)>,
) -> bool {
    let (x0, y0) = p0;
    let (x1, y1) = p1;
    let Some((t0, t1)) = liang_barsky_clip(x0, y0, x1, y1, rect) else {
        push_clipped_line(out, out_cur, x0, y0, x1, y1);
        return false;
    };
    let dx = x1 - x0;
    let dy = y1 - y0;
    let len = dx.hypot(dy);
    if t0 > 1e-4 && len * t0 >= 0.05 {
        push_clipped_line(out, out_cur, x0, y0, x0 + dx * t0, y0 + dy * t0);
    }
    if t1 < 1.0 - 1e-4 && len * (1.0 - t1) >= 0.05 {
        push_clipped_line(out, out_cur, x0 + dx * t1, y0 + dy * t1, x1, y1);
    }
    true
}

fn subtract_cubic_segment(
    pts: [(f32, f32); 4],
    rect: [f32; 4],
    depth: u8,
    out: &mut Vec<VectorPathSegment>,
    out_cur: &mut Option<(f32, f32)>,
) -> bool {
    let [p0, p1, p2, p3] = pts;
    let [min_x, min_y, max_x, max_y] = rect;
    let c_min_x = p0.0.min(p1.0).min(p2.0).min(p3.0);
    let c_max_x = p0.0.max(p1.0).max(p2.0).max(p3.0);
    let c_min_y = p0.1.min(p1.1).min(p2.1).min(p3.1);
    let c_max_y = p0.1.max(p1.1).max(p2.1).max(p3.1);
    // Convex hull completely outside rect: curve cannot intersect rect.
    if c_max_x < min_x || c_min_x > max_x || c_max_y < min_y || c_min_y > max_y {
        push_clipped_cubic(out, out_cur, p0, p1, p2, p3);
        return false;
    }
    // Convex hull completely inside rect: entire curve lies inside redaction box.
    if c_min_x >= min_x && c_max_x <= max_x && c_min_y >= min_y && c_max_y <= max_y {
        return true;
    }
    if depth >= 6 {
        return subtract_line_segment(p0, p3, rect, out, out_cur);
    }
    let mid = |a: (f32, f32), b: (f32, f32)| ((a.0 + b.0) * 0.5, (a.1 + b.1) * 0.5);
    let p01 = mid(p0, p1);
    let p12 = mid(p1, p2);
    let p23 = mid(p2, p3);
    let p012 = mid(p01, p12);
    let p123 = mid(p12, p23);
    let p0123 = mid(p012, p123);
    let left_hit = subtract_cubic_segment([p0, p01, p012, p0123], rect, depth + 1, out, out_cur);
    let right_hit = subtract_cubic_segment([p0123, p123, p23, p3], rect, depth + 1, out, out_cur);
    left_hit || right_hit
}

fn clip_stroke_path_segments(
    segments: &[VectorPathSegment],
    rect: PdfRect,
    tol: f32,
) -> (Vec<VectorPathSegment>, bool) {
    let min_x = rect.left.min(rect.right) - tol;
    let max_x = rect.left.max(rect.right) + tol;
    let min_y = rect.top.min(rect.bottom) - tol;
    let max_y = rect.top.max(rect.bottom) + tol;

    let mut out: Vec<VectorPathSegment> = Vec::with_capacity(segments.len());
    let mut subpath_raw: Vec<VectorPathSegment> = Vec::new();
    let mut subpath_clipped: Vec<VectorPathSegment> = Vec::new();
    let mut out_cur: Option<(f32, f32)> = None;
    let mut subpath_start: Option<(f32, f32)> = None;
    let mut cur: Option<(f32, f32)> = None;
    let mut subpath_modified = false;
    let mut any_modified = false;

    let flush_subpath = |out: &mut Vec<VectorPathSegment>,
                         raw: &mut Vec<VectorPathSegment>,
                         clipped: &mut Vec<VectorPathSegment>,
                         modified: &mut bool,
                         any_mod: &mut bool| {
        if *modified {
            *any_mod = true;
            out.append(clipped);
            raw.clear();
        } else {
            out.append(raw);
            clipped.clear();
        }
        *modified = false;
    };

    for &seg in segments {
        match seg {
            VectorPathSegment::MoveTo { x, y } => {
                if !subpath_raw.is_empty() || !subpath_clipped.is_empty() {
                    flush_subpath(
                        &mut out,
                        &mut subpath_raw,
                        &mut subpath_clipped,
                        &mut subpath_modified,
                        &mut any_modified,
                    );
                }
                out_cur = None;
                subpath_start = Some((x, y));
                cur = Some((x, y));
                subpath_raw.push(seg);
            }
            VectorPathSegment::LineTo { x, y } => {
                subpath_raw.push(seg);
                if let Some((cx, cy)) = cur
                    && subtract_line_segment(
                        (cx, cy),
                        (x, y),
                        [min_x, min_y, max_x, max_y],
                        &mut subpath_clipped,
                        &mut out_cur,
                    )
                {
                    subpath_modified = true;
                }
                cur = Some((x, y));
            }
            VectorPathSegment::CubicTo {
                x1,
                y1,
                x2,
                y2,
                x3,
                y3,
            } => {
                subpath_raw.push(seg);
                if let Some((cx, cy)) = cur
                    && subtract_cubic_segment(
                        [(cx, cy), (x1, y1), (x2, y2), (x3, y3)],
                        [min_x, min_y, max_x, max_y],
                        0,
                        &mut subpath_clipped,
                        &mut out_cur,
                    )
                {
                    subpath_modified = true;
                }
                cur = Some((x3, y3));
            }
            VectorPathSegment::Close => {
                subpath_raw.push(seg);
                if let (Some((cx, cy)), Some((sx, sy))) = (cur, subpath_start)
                    && subtract_line_segment(
                        (cx, cy),
                        (sx, sy),
                        [min_x, min_y, max_x, max_y],
                        &mut subpath_clipped,
                        &mut out_cur,
                    )
                {
                    subpath_modified = true;
                }
                flush_subpath(
                    &mut out,
                    &mut subpath_raw,
                    &mut subpath_clipped,
                    &mut subpath_modified,
                    &mut any_modified,
                );
                out_cur = None;
                cur = subpath_start;
            }
        }
    }
    if !subpath_raw.is_empty() || !subpath_clipped.is_empty() {
        flush_subpath(
            &mut out,
            &mut subpath_raw,
            &mut subpath_clipped,
            &mut subpath_modified,
            &mut any_modified,
        );
    }
    (out, any_modified)
}

fn compute_segments_bounds(
    segments: &[VectorPathSegment],
    dx: f32,
    dy: f32,
    pad: f32,
) -> Option<PdfRect> {
    let mut min_x = f32::INFINITY;
    let mut min_y = f32::INFINITY;
    let mut max_x = f32::NEG_INFINITY;
    let mut max_y = f32::NEG_INFINITY;
    let mut include = |x: f32, y: f32| {
        min_x = min_x.min(x + dx);
        min_y = min_y.min(y + dy);
        max_x = max_x.max(x + dx);
        max_y = max_y.max(y + dy);
    };
    for seg in segments {
        match *seg {
            VectorPathSegment::MoveTo { x, y } | VectorPathSegment::LineTo { x, y } => {
                include(x, y);
            }
            VectorPathSegment::CubicTo {
                x1,
                y1,
                x2,
                y2,
                x3,
                y3,
            } => {
                include(x1, y1);
                include(x2, y2);
                include(x3, y3);
            }
            VectorPathSegment::Close => {}
        }
    }
    min_x.is_finite().then_some(PdfRect {
        left: min_x - pad,
        top: min_y - pad,
        right: max_x + pad,
        bottom: max_y + pad,
    })
}

fn rect_shifted(rect: PdfRect, dx: f32, dy: f32) -> PdfRect {
    PdfRect {
        left: rect.left + dx,
        top: rect.top + dy,
        right: rect.right + dx,
        bottom: rect.bottom + dy,
    }
}

/// Patch of optional inline text formatting properties applied to a character sub-range.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct InlineStylePatch<'a> {
    pub bold: Option<bool>,
    pub italic: Option<bool>,
    pub underline: Option<bool>,
    pub strikethrough: Option<bool>,
    pub color_argb: Option<u32>,
    pub font_size_pt: Option<f32>,
    pub font_family: Option<&'a str>,
    pub highlight_color_argb: Option<Option<u32>>,
    pub char_spacing_pt: Option<f32>,
    pub leading_pt: Option<f32>,
}

fn visit_path_edges(
    segments: &[VectorPathSegment],
    mut visitor: impl FnMut(f32, f32, f32, f32) -> std::ops::ControlFlow<()>,
) -> std::ops::ControlFlow<()> {
    let mut subpath_start: Option<(f32, f32)> = None;
    let mut cur: Option<(f32, f32)> = None;
    for seg in segments {
        match seg {
            VectorPathSegment::MoveTo { x, y } => {
                subpath_start = Some((*x, *y));
                cur = Some((*x, *y));
            }
            VectorPathSegment::LineTo { x, y } => {
                if let Some((cx, cy)) = cur
                    && visitor(cx, cy, *x, *y).is_break()
                {
                    return std::ops::ControlFlow::Break(());
                }
                cur = Some((*x, *y));
            }
            VectorPathSegment::CubicTo {
                x1,
                y1,
                x2,
                y2,
                x3,
                y3,
            } => {
                if let Some((cx, cy)) = cur {
                    // Approximate the cubic by sampling its control polygon.
                    let pts = [(cx, cy), (*x1, *y1), (*x2, *y2), (*x3, *y3)];
                    for w in pts.windows(2) {
                        if visitor(w[0].0, w[0].1, w[1].0, w[1].1).is_break() {
                            return std::ops::ControlFlow::Break(());
                        }
                    }
                }
                cur = Some((*x3, *y3));
            }
            VectorPathSegment::Close => {
                if let (Some((cx, cy)), Some((sx, sy))) = (cur, subpath_start)
                    && visitor(cx, cy, sx, sy).is_break()
                {
                    return std::ops::ControlFlow::Break(());
                }
                cur = subpath_start;
            }
        }
    }
    std::ops::ControlFlow::Continue(())
}

fn stroke_intersects_rect_with_tol(vp: &VectorPathNode, rect: PdfRect, tol: f32) -> bool {
    let local_rect = rect_shifted(rect, -vp.transform.e, -vp.transform.f);
    visit_path_edges(&vp.segments, |x0, y0, x1, y1| {
        if segment_intersects_rect(x0, y0, x1, y1, local_rect, tol) {
            std::ops::ControlFlow::Break(())
        } else {
            std::ops::ControlFlow::Continue(())
        }
    })
    .is_break()
}

fn point_in_path_edges(px: f32, py: f32, vp: &VectorPathNode) -> bool {
    // Ray-cast along +X across flattened segments to test whether (px, py) lies inside vp.
    let mut inside = false;
    let _ = visit_path_edges(&vp.segments, |x0, y0, x1, y1| {
        let crosses_y = (y0 > py) != (y1 > py);
        if crosses_y {
            let x_int = x0 + (py - y0) * (x1 - x0) / (y1 - y0);
            if px < x_int {
                inside = !inside;
            }
        }
        std::ops::ControlFlow::Continue(())
    });
    inside
}

fn filled_path_intersects_rect(vp: &VectorPathNode, rect: PdfRect) -> bool {
    if vp.segments.is_empty() {
        return vp.bounds_pt.intersects(rect);
    }
    if stroke_intersects_rect_with_tol(vp, rect, 0.0) {
        return true;
    }
    let cx = (rect.left + rect.right) * 0.5 - vp.transform.e;
    let cy = (rect.top + rect.bottom) * 0.5 - vp.transform.f;
    point_in_path_edges(cx, cy, vp)
}

fn extract_axis_aligned_rect(points: &[(f32, f32)]) -> Option<PdfRect> {
    let mut verts: Vec<(f32, f32)> = Vec::with_capacity(points.len());
    for &(x, y) in points {
        if !x.is_finite() || !y.is_finite() {
            return None;
        }
        if let Some(&(px, py)) = verts.last()
            && (x - px).abs() <= 1e-3
            && (y - py).abs() <= 1e-3
        {
            continue;
        }
        verts.push((x, y));
    }
    if verts.len() >= 2 {
        let first = verts[0];
        let last = verts[verts.len() - 1];
        if (first.0 - last.0).abs() <= 1e-3 && (first.1 - last.1).abs() <= 1e-3 {
            verts.pop();
        }
    }
    if verts.len() != 4 {
        return None;
    }
    let mut min_x = f32::INFINITY;
    let mut min_y = f32::INFINITY;
    let mut max_x = f32::NEG_INFINITY;
    let mut max_y = f32::NEG_INFINITY;
    for &(x, y) in &verts {
        min_x = min_x.min(x);
        min_y = min_y.min(y);
        max_x = max_x.max(x);
        max_y = max_y.max(y);
    }
    if (max_x - min_x) <= 1e-4 || (max_y - min_y) <= 1e-4 {
        return None;
    }
    for i in 0..4 {
        let (x0, y0) = verts[i];
        let (x1, y1) = verts[(i + 1) % 4];
        let on_x = (x0 - min_x).abs() <= 1e-3 || (x0 - max_x).abs() <= 1e-3;
        let on_y = (y0 - min_y).abs() <= 1e-3 || (y0 - max_y).abs() <= 1e-3;
        if !on_x || !on_y {
            return None;
        }
        let is_horiz = (y1 - y0).abs() <= 1e-3 && (x1 - x0).abs() > 1e-3;
        let is_vert = (x1 - x0).abs() <= 1e-3 && (y1 - y0).abs() > 1e-3;
        if !is_horiz && !is_vert {
            return None;
        }
    }
    Some(PdfRect {
        left: min_x,
        top: min_y,
        right: max_x,
        bottom: max_y,
    })
}

fn push_rect_subpath(out: &mut Vec<VectorPathSegment>, r: PdfRect) {
    out.push(VectorPathSegment::MoveTo {
        x: r.left,
        y: r.top,
    });
    out.push(VectorPathSegment::LineTo {
        x: r.right,
        y: r.top,
    });
    out.push(VectorPathSegment::LineTo {
        x: r.right,
        y: r.bottom,
    });
    out.push(VectorPathSegment::LineTo {
        x: r.left,
        y: r.bottom,
    });
    out.push(VectorPathSegment::Close);
}

fn clip_filled_thin_rect_segments(
    segments: &[VectorPathSegment],
    rect: PdfRect,
) -> Option<(Vec<VectorPathSegment>, bool)> {
    if segments.is_empty() {
        return None;
    }
    let clip_left = rect.left.min(rect.right);
    let clip_right = rect.left.max(rect.right);
    let clip_top = rect.top.min(rect.bottom);
    let clip_bottom = rect.top.max(rect.bottom);

    let mut subpaths: Vec<PdfRect> = Vec::new();
    let mut current: Vec<(f32, f32)> = Vec::new();

    for &seg in segments {
        match seg {
            VectorPathSegment::MoveTo { x, y } => {
                if !current.is_empty() {
                    subpaths.push(extract_axis_aligned_rect(&current)?);
                    current.clear();
                }
                current.push((x, y));
            }
            VectorPathSegment::LineTo { x, y } => {
                if current.is_empty() {
                    return None;
                }
                current.push((x, y));
            }
            VectorPathSegment::CubicTo { .. } => {
                return None;
            }
            VectorPathSegment::Close => {
                if !current.is_empty() {
                    subpaths.push(extract_axis_aligned_rect(&current)?);
                    current.clear();
                }
            }
        }
    }
    if !current.is_empty() {
        subpaths.push(extract_axis_aligned_rect(&current)?);
    }
    if subpaths.is_empty() {
        return None;
    }

    const MIN_SLIVER_PT: f32 = 0.05;
    let mut out: Vec<VectorPathSegment> = Vec::with_capacity(subpaths.len() * 5);
    let mut any_modified = false;

    for sub in subpaths {
        let ix0 = sub.left.max(clip_left);
        let ix1 = sub.right.min(clip_right);
        let iy0 = sub.top.max(clip_top);
        let iy1 = sub.bottom.min(clip_bottom);

        if ix0 >= ix1 || iy0 >= iy1 {
            push_rect_subpath(&mut out, sub);
            continue;
        }
        any_modified = true;

        // Decompose `sub \ intersection` into up to 4 disjoint axis-aligned strips,
        // dropping slivers smaller than 0.05pt.
        let candidates = [
            // Top strip
            PdfRect {
                left: sub.left,
                top: sub.top,
                right: sub.right,
                bottom: iy0,
            },
            // Bottom strip
            PdfRect {
                left: sub.left,
                top: iy1,
                right: sub.right,
                bottom: sub.bottom,
            },
            // Left strip
            PdfRect {
                left: sub.left,
                top: iy0,
                right: ix0,
                bottom: iy1,
            },
            // Right strip
            PdfRect {
                left: ix1,
                top: iy0,
                right: sub.right,
                bottom: iy1,
            },
        ];
        for piece in candidates {
            if (piece.right - piece.left) >= MIN_SLIVER_PT
                && (piece.bottom - piece.top) >= MIN_SLIVER_PT
            {
                push_rect_subpath(&mut out, piece);
            }
        }
    }

    Some((out, any_modified))
}

fn redact_vector_path(
    vp: &VectorPathNode,
    rect_pt: PdfRect,
    page_width_pt: f32,
    page_height_pt: f32,
    redact_prefix: &str,
) -> VectorRedactOutcome {
    if vp.id.starts_with(redact_prefix) {
        return VectorRedactOutcome::Keep;
    }
    if vp.fill_color_argb.is_none() {
        if vp.stroke_color_argb.is_none() || vp.segments.is_empty() {
            return VectorRedactOutcome::Keep;
        }
        let tol = (vp.stroke_width_pt * 0.25).clamp(0.0, 2.0);
        let local_rect = rect_shifted(rect_pt, -vp.transform.e, -vp.transform.f);
        let (clipped, modified) = clip_stroke_path_segments(&vp.segments, local_rect, tol);
        if !modified {
            return VectorRedactOutcome::Keep;
        }
        if clipped.is_empty() {
            return VectorRedactOutcome::Remove;
        }
        let ctm_det = vp.ctm_before.a * vp.ctm_before.d - vp.ctm_before.b * vp.ctm_before.c;
        if ctm_det.abs() <= 1e-9 || !ctm_det.is_finite() {
            return VectorRedactOutcome::Remove;
        }
        let mut updated = vp.clone();
        let pad = vp.stroke_width_pt.max(0.0) * 0.5;
        updated.bounds_pt = compute_segments_bounds(&clipped, vp.transform.e, vp.transform.f, pad)
            .unwrap_or(vp.bounds_pt);
        updated.segments = clipped;
        updated.dirty_mask |= DirtyMask::APPEARANCE;
        return VectorRedactOutcome::Replace(updated);
    }
    if !filled_path_intersects_rect(vp, rect_pt) {
        return VectorRedactOutcome::Keep;
    }
    let (fx, fy) = rect_overlap_fraction(vp.bounds_pt, rect_pt);
    let vw = vp.bounds_pt.width();
    let vh = vp.bounds_pt.height();
    if (vw <= 3.0 || vh <= 3.0) && !vp.segments.is_empty() {
        let local_rect = rect_shifted(rect_pt, -vp.transform.e, -vp.transform.f);
        if let Some((clipped, modified)) = clip_filled_thin_rect_segments(&vp.segments, local_rect)
        {
            if !modified {
                return VectorRedactOutcome::Keep;
            }
            if clipped.is_empty() {
                return VectorRedactOutcome::Remove;
            }
            let ctm_det = vp.ctm_before.a * vp.ctm_before.d - vp.ctm_before.b * vp.ctm_before.c;
            if ctm_det.abs() <= 1e-9 || !ctm_det.is_finite() {
                return VectorRedactOutcome::Remove;
            }
            let mut updated = vp.clone();
            let pad = if vp.stroke_color_argb.is_some() {
                vp.stroke_width_pt.max(0.0) * 0.5
            } else {
                0.0
            };
            updated.bounds_pt =
                compute_segments_bounds(&clipped, vp.transform.e, vp.transform.f, pad)
                    .unwrap_or(vp.bounds_pt);
            updated.segments = clipped;
            updated.dirty_mask |= DirtyMask::APPEARANCE;
            return VectorRedactOutcome::Replace(updated);
        }
    }
    let should_remove = if vw <= 3.0 || vh <= 3.0 {
        fx > 0.05 && fy > 0.05
    } else if fx <= 0.12 || fy <= 0.15 {
        false
    } else {
        let is_larger_backdrop = (vw > rect_pt.width() * 2.5 || vh > rect_pt.height() * 2.5)
            || (vw >= page_width_pt * 0.75 && vh >= page_height_pt * 0.75);
        !(is_larger_backdrop && (fx * fy) < 0.35)
    };
    if should_remove {
        VectorRedactOutcome::Remove
    } else {
        VectorRedactOutcome::Keep
    }
}

fn should_redact_image(img: &ImageNode, rect_pt: PdfRect) -> bool {
    let (fx, fy) = rect_overlap_fraction(img.bounds_pt, rect_pt);
    if fx * fy >= 0.90 {
        return true;
    }
    // For images that cannot be pixel-masked safely (e.g., JPEG/JPX/CCITT/JBIG2, inline images,
    // masked/non-standard color spaces), remove the whole image on any meaningful overlap (> 0.5pt)
    // so sensitive pixels can never leak, while ignoring hairline boundary grazes.
    img.bounds_pt.intersects_with_min_overlap(rect_pt, 0.5)
}

fn unchanged_scalar_offsets(
    node: &TextFrameNode,
    old: &[char],
    new: &[char],
    caret: Option<usize>,
    font_atlas: &crate::text::font::FontAtlas,
) -> Vec<Option<usize>> {
    use similar::{Algorithm, DiffOp, capture_diff_slices};

    let mut offsets = vec![None; old.len()];
    let hinted_edit = caret.and_then(|new_end| {
        let old_end = new_end.checked_add(old.len())?.checked_sub(new.len())?;
        let start = old_end.min(new_end);
        (old.get(..start)? == new.get(..start)? && old.get(old_end..)? == new.get(new_end..)?)
            .then_some((start, old_end, new_end))
    });
    if let Some((start, old_end, new_end)) = hinted_edit {
        // A caret identifies which copy was inserted/deleted when adjacent characters match.
        for (index, offset) in offsets[..start].iter_mut().enumerate() {
            *offset = Some(index);
        }
        for (index, offset) in offsets[old_end..].iter_mut().enumerate() {
            *offset = Some(new_end + index);
        }
    } else {
        let mut old_start = 0;
        let mut new_start = 0;
        let anchors = source_glyph_anchors(node, old, new, font_atlas);
        for (old_end, new_end) in anchors
            .into_iter()
            .chain(std::iter::once((old.len(), new.len())))
        {
            for op in capture_diff_slices(
                Algorithm::Patience,
                &old[old_start..old_end],
                &new[new_start..new_end],
            ) {
                if let DiffOp::Equal {
                    old_index,
                    new_index,
                    len,
                } = op
                {
                    let start = old_start + old_index;
                    for (index, offset) in offsets[start..start + len].iter_mut().enumerate() {
                        *offset = Some(new_start + new_index + index);
                    }
                }
            }
            if let Some(anchor) = offsets.get_mut(old_end) {
                *anchor = Some(new_end);
            }
            old_start = old_end + 1;
            new_start = new_end + 1;
        }
    }
    offsets
}

fn source_glyph_anchors(
    node: &TextFrameNode,
    old: &[char],
    new: &[char],
    font_atlas: &crate::text::font::FontAtlas,
) -> Vec<(usize, usize)> {
    let mut cached_span_font: Option<(usize, Option<&crate::text::font::PdfFontHandle>)> = None;
    let preferred_positions: HashSet<_> = node
        .original_tokens
        .iter()
        .enumerate()
        .filter(|(_, token)| {
            if token.display_only {
                return true;
            }
            if token.raw_bytes.is_empty() {
                return false;
            }
            let font = match cached_span_font {
                Some((span_idx, font)) if span_idx == token.op_span_index => font,
                _ => {
                    let font_key = node
                        .op_spans
                        .get(token.op_span_index)
                        .map(|op| op.text_state_after.font_key.as_ref())
                        .unwrap_or(node.text_state_after.font_key.as_ref());
                    let resolved = font_atlas.get(font_key);
                    cached_span_font = Some((token.op_span_index, resolved));
                    resolved
                }
            };
            font.is_some_and(|f| {
                f.is_noncanonical_code_parts(
                    token.raw_bytes.as_slice(),
                    token.text.as_str(),
                    token.display_only,
                )
            })
        })
        .filter_map(|(index, _)| node.preserved_glyph_position(index))
        .collect();
    if preferred_positions.is_empty() {
        return Vec::new();
    }

    let mut occurrences: HashMap<char, (Vec<usize>, Vec<usize>)> = preferred_positions
        .iter()
        .filter_map(|&index| old.get(index))
        .map(|&ch| (ch, (Vec::new(), Vec::new())))
        .collect();
    for (index, ch) in old.iter().enumerate() {
        if let Some((before, _)) = occurrences.get_mut(ch) {
            before.push(index);
        }
    }
    for (index, ch) in new.iter().enumerate() {
        if let Some((_, after)) = occurrences.get_mut(ch) {
            after.push(index);
        }
    }

    let mut anchors = Vec::new();
    for (before, after) in occurrences.values() {
        if before.len() == after.len() {
            anchors.extend(
                before
                    .iter()
                    .copied()
                    .zip(after.iter().copied())
                    .filter(|(index, _)| preferred_positions.contains(index)),
            );
        } else if let [index] = before.as_slice()
            && let Some(&nearest) = after
                .iter()
                .min_by_key(|&&candidate| candidate.abs_diff(*index))
        {
            anchors.push((*index, nearest));
        }
    }
    // Keep anchors in reading order. The caret already resolves a direct insertion or deletion
    // of identical characters before this fallback is reached.
    anchors.sort_unstable();
    let mut next = 0;
    anchors.retain(|&(_, new_index)| {
        if new_index < next {
            return false;
        }
        next = new_index + 1;
        true
    });
    anchors
}

fn remap_glyph_positions(node: &TextFrameNode, offsets: &[Option<usize>]) -> Vec<Option<usize>> {
    node.original_tokens
        .iter()
        .enumerate()
        .map(|(index, token)| {
            let old_start = node.preserved_glyph_position(index)?;
            let len = token.text.chars().count();
            let new_start = offsets.get(old_start).copied().flatten()?;
            offsets
                .get(old_start..old_start + len)?
                .iter()
                .enumerate()
                .all(|(index, offset)| *offset == Some(new_start + index))
                .then_some(new_start)
        })
        .collect()
}

fn update_runs_for_matched_text(
    offsets: &[Option<usize>],
    new_len: usize,
    old_runs: &[StyledTextRun],
) -> Vec<StyledTextRun> {
    let mut runs = old_runs.to_vec();
    let mut old_start = 0;
    let mut new_start = 0;
    for (old_end, new_end) in offsets
        .iter()
        .enumerate()
        .filter_map(|(old, new)| new.map(|new| (old, new)))
        .chain(std::iter::once((offsets.len(), new_len)))
    {
        let removed = old_end - old_start;
        if removed != new_end - new_start {
            let current_old_end = new_start + removed;
            let current_new_len = new_end + offsets.len() - old_end;
            runs = update_runs_for_replacement(
                new_start,
                current_old_end,
                new_end,
                current_new_len,
                &runs,
            );
        }
        old_start = old_end + 1;
        new_start = new_end + 1;
    }
    runs
}

/// Updates `StyledTextRun` char boundaries across an inline text edit using a common-prefix /
/// common-suffix diff so mixed-style runs (e.g., regular + bold on one line) are preserved,
/// and reverting back to the original text restores `runs == original_runs`.
pub fn update_runs_for_text_edit(
    old_text: &str,
    new_text: &str,
    old_runs: &[StyledTextRun],
) -> Vec<StyledTextRun> {
    if old_runs.is_empty() {
        return Vec::new();
    }
    let old_chars: Vec<char> = old_text.chars().collect();
    let new_chars: Vec<char> = new_text.chars().collect();
    if old_chars.len() == new_chars.len() {
        return old_runs.to_vec();
    }
    if new_chars.is_empty() {
        let mut empty_run = old_runs[0].clone();
        empty_run.start_char = 0;
        empty_run.end_char = 0;
        return vec![empty_run];
    }

    let mut prefix = 0usize;
    while prefix < old_chars.len()
        && prefix < new_chars.len()
        && old_chars[prefix] == new_chars[prefix]
    {
        prefix += 1;
    }

    let mut suffix = 0usize;
    while suffix < old_chars.len() - prefix
        && suffix < new_chars.len() - prefix
        && old_chars[old_chars.len() - 1 - suffix] == new_chars[new_chars.len() - 1 - suffix]
    {
        suffix += 1;
    }

    update_runs_for_replacement(
        prefix,
        old_chars.len() - suffix,
        new_chars.len() - suffix,
        new_chars.len(),
        old_runs,
    )
}

fn update_runs_for_replacement(
    prefix: usize,
    old_end: usize,
    new_end: usize,
    new_len: usize,
    old_runs: &[StyledTextRun],
) -> Vec<StyledTextRun> {
    let delta = new_end as isize - old_end as isize;

    let Some(template) = (if prefix < old_end {
        old_runs
            .iter()
            .find(|r| prefix >= r.start_char && prefix < r.end_char)
            .or_else(|| old_runs.first())
    } else if prefix > 0 {
        let prev = prefix - 1;
        old_runs
            .iter()
            .find(|r| prev >= r.start_char && prev < r.end_char)
            .or_else(|| old_runs.last())
    } else {
        old_runs.first()
    }) else {
        return Vec::new();
    };

    let mut raw_runs: Vec<StyledTextRun> = Vec::with_capacity(old_runs.len() + 2);
    let mut push_coalesced = |mut run: StyledTextRun| {
        if run.start_char >= run.end_char {
            return;
        }
        if let Some(last) = raw_runs.last_mut()
            && last.end_char == run.start_char
            && last.has_same_style(&run)
        {
            last.end_char = run.end_char;
            return;
        }
        // Keep contiguous even if an old run had a small gap
        if let Some(last) = raw_runs.last()
            && run.start_char < last.end_char
        {
            run.start_char = last.end_char;
        }
        if run.start_char < run.end_char {
            raw_runs.push(run);
        }
    };

    // 1. Prefix runs strictly before `prefix`
    for r in old_runs {
        if r.start_char < prefix {
            let mut left = r.clone();
            left.end_char = r.end_char.min(prefix);
            push_coalesced(left);
        }
    }

    // 2. Inserted run covering `[prefix..new_end)`
    if prefix < new_end {
        let mut mid = template.clone();
        mid.start_char = prefix;
        mid.end_char = new_end;
        push_coalesced(mid);
    }

    // 3. Suffix runs strictly after `old_end`, shifted by `delta`
    for r in old_runs {
        if r.end_char > old_end {
            let mut right = r.clone();
            let s = r.start_char.max(old_end);
            right.start_char = (s as isize + delta).max(0) as usize;
            right.end_char = (r.end_char as isize + delta).max(0) as usize;
            push_coalesced(right);
        }
    }

    if raw_runs.is_empty() {
        let mut fallback = template.clone();
        fallback.start_char = 0;
        fallback.end_char = new_len;
        raw_runs.push(fallback);
    }

    raw_runs
}

fn invert_pdf_matrix(m: PdfMatrix) -> Option<PdfMatrix> {
    let det = m.a * m.d - m.b * m.c;
    if det.abs() < 1e-8 {
        return None;
    }
    let inv = 1.0 / det;
    Some(PdfMatrix {
        a: m.d * inv,
        b: -m.b * inv,
        c: -m.c * inv,
        d: m.a * inv,
        e: (m.c * m.f - m.d * m.e) * inv,
        f: (m.b * m.e - m.a * m.f) * inv,
    })
}

fn record_removed_span(node: &SceneNode, removed_spans: &mut Vec<RemovedSpan>) {
    match node {
        SceneNode::TextFrame(tf) => {
            if !tf.op_spans.is_empty() {
                for op in tf.op_spans.iter() {
                    removed_spans.push(RemovedSpan {
                        form_instance: tf.form_instance,
                        span: op.span,
                        is_text_show: true,
                        show_op_kind: op.show_op_kind,
                        text_state_after: op.text_state_after.as_ref().clone(),
                        line_matrix_after: op.line_matrix_after,
                        text_matrix_after: op.text_matrix_after,
                        has_following_direct_show: op.has_following_direct_show,
                    });
                }
            } else if let Some(span) = tf.show_op_span {
                removed_spans.push(RemovedSpan {
                    form_instance: tf.form_instance,
                    span,
                    is_text_show: true,
                    show_op_kind: tf.show_op_kind,
                    text_state_after: tf.text_state_after.clone(),
                    line_matrix_after: tf.line_matrix_after,
                    text_matrix_after: tf.text_matrix_after,
                    has_following_direct_show: tf.has_following_direct_show,
                });
            }
            for &span in tf.highlight_spans.iter() {
                removed_spans.push(RemovedSpan {
                    form_instance: tf.form_instance,
                    span,
                    is_text_show: false,
                    show_op_kind: ShowOpKind::Tj,
                    text_state_after: TextStateSnapshot::default(),
                    line_matrix_after: PdfMatrix::default(),
                    text_matrix_after: PdfMatrix::default(),
                    has_following_direct_show: false,
                });
            }
            for &span in tf.decoration_spans.iter() {
                removed_spans.push(RemovedSpan {
                    form_instance: tf.form_instance,
                    span,
                    is_text_show: false,
                    show_op_kind: ShowOpKind::Tj,
                    text_state_after: TextStateSnapshot::default(),
                    line_matrix_after: PdfMatrix::default(),
                    text_matrix_after: PdfMatrix::default(),
                    has_following_direct_show: false,
                });
            }
        }
        SceneNode::Image(img) => {
            if let Some(span) = img.raw_slice {
                removed_spans.push(RemovedSpan {
                    form_instance: img.form_instance,
                    span,
                    is_text_show: false,
                    show_op_kind: ShowOpKind::Tj,
                    text_state_after: TextStateSnapshot::default(),
                    line_matrix_after: PdfMatrix::default(),
                    text_matrix_after: PdfMatrix::default(),
                    has_following_direct_show: false,
                });
            }
        }
        SceneNode::VectorPath(vp) => {
            if let Some(span) = vp.raw_slice {
                removed_spans.push(RemovedSpan {
                    form_instance: vp.form_instance,
                    span,
                    is_text_show: false,
                    show_op_kind: ShowOpKind::Tj,
                    text_state_after: TextStateSnapshot::default(),
                    line_matrix_after: PdfMatrix::default(),
                    text_matrix_after: PdfMatrix::default(),
                    has_following_direct_show: false,
                });
            }
        }
        SceneNode::Group(sub) => {
            for child in &sub.children {
                record_removed_span(child.as_ref(), removed_spans);
            }
        }
    }
}

#[derive(Debug, Clone)]
pub struct HistoryEntry {
    pub page_index: usize,
    pub node_id: String,
    pub primary_node_id: Option<String>,
    pub affected_node_ids: Vec<String>,
    pub before: Arc<PageScene>,
    pub after: Arc<PageScene>,
    pub timestamp_ms: u64,
}

/// Bounded in-memory persistent scene history with typing coalescing.
pub struct SceneHistory {
    undo_stack: VecDeque<HistoryEntry>,
    redo_stack: VecDeque<HistoryEntry>,
    max_steps: usize,
    coalesce_window_ms: u64,
}

impl SceneHistory {
    pub fn new(max_steps: usize, coalesce_window_ms: u64) -> Self {
        Self {
            undo_stack: VecDeque::with_capacity(max_steps),
            redo_stack: VecDeque::new(),
            max_steps,
            coalesce_window_ms,
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn push(
        &mut self,
        page_index: usize,
        history_key: String,
        primary_node_id: Option<String>,
        affected_node_ids: Vec<String>,
        before: Arc<PageScene>,
        after: Arc<PageScene>,
        timestamp_ms: u64,
    ) {
        self.redo_stack.clear();
        if let Some(last) = self.undo_stack.back_mut()
            && last.page_index == page_index
            && last.node_id == history_key
            && timestamp_ms.saturating_sub(last.timestamp_ms) <= self.coalesce_window_ms
        {
            last.after = after;
            last.timestamp_ms = timestamp_ms;
            if last.primary_node_id.is_none() {
                last.primary_node_id = primary_node_id;
            }
            if affected_node_ids.len() > 16 {
                let mut seen: HashSet<String> = last.affected_node_ids.iter().cloned().collect();
                for id in affected_node_ids {
                    if seen.insert(id.clone()) {
                        last.affected_node_ids.push(id);
                    }
                }
            } else {
                for id in affected_node_ids {
                    if !last.affected_node_ids.contains(&id) {
                        last.affected_node_ids.push(id);
                    }
                }
            }
            return;
        }
        let mut deduped = Vec::with_capacity(affected_node_ids.len());
        if affected_node_ids.len() > 16 {
            let mut seen = HashSet::with_capacity(affected_node_ids.len());
            for id in affected_node_ids {
                if seen.insert(id.clone()) {
                    deduped.push(id);
                }
            }
        } else {
            for id in affected_node_ids {
                if !deduped.contains(&id) {
                    deduped.push(id);
                }
            }
        }
        self.undo_stack.push_back(HistoryEntry {
            page_index,
            node_id: history_key,
            primary_node_id,
            affected_node_ids: deduped,
            before,
            after,
            timestamp_ms,
        });
        while self.undo_stack.len() > self.max_steps {
            self.undo_stack.pop_front();
        }
    }

    pub fn can_undo(&self) -> bool {
        !self.undo_stack.is_empty()
    }

    pub fn can_redo(&self) -> bool {
        !self.redo_stack.is_empty()
    }

    pub fn references_page(&self, page_index: usize) -> bool {
        self.undo_stack.iter().any(|e| e.page_index == page_index)
            || self.redo_stack.iter().any(|e| e.page_index == page_index)
    }

    pub fn undo(&mut self) -> Option<HistoryEntry> {
        let entry = self.undo_stack.pop_back()?;
        self.redo_stack.push_back(entry.clone());
        Some(entry)
    }

    pub fn redo(&mut self) -> Option<HistoryEntry> {
        let entry = self.redo_stack.pop_back()?;
        self.undo_stack.push_back(entry.clone());
        Some(entry)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_run(start: usize, end: usize, bold: bool) -> StyledTextRun {
        StyledTextRun {
            start_char: start,
            end_char: end,
            font_key: Arc::from("F1"),
            font_size_pt: 12.0,
            color_argb: 0xFF00_0000,
            is_bold: bold,
            is_italic: false,
            is_underline: false,
            is_strikethrough: false,
            char_spacing_pt: 0.0,
            graphics: None,
            highlight_color_argb: None,
        }
    }

    #[test]
    fn inline_glyph_bytes_and_text_storage_and_heap_fallback() {
        let empty = GlyphBytes::empty();
        assert!(empty.is_inline());
        assert!(empty.is_empty());

        for len in 1..=4 {
            let src: Vec<u8> = (0..len as u8).map(|i| 0x41 + i).collect();
            let inline = GlyphBytes::from_slice(&src);
            assert!(inline.is_inline(), "len={len} must be inline");
            assert_eq!(inline.as_slice(), src.as_slice());
            assert_eq!(inline, src);
            assert_eq!(src, inline);
        }

        let long_bytes = [1u8; INLINE_GLYPH_BYTES_CAP + 4];
        let heap_bytes = GlyphBytes::from_slice(&long_bytes);
        assert!(!heap_bytes.is_inline());
        assert_eq!(heap_bytes.as_slice(), &long_bytes);

        let ch_text = GlyphText::from('€');
        assert!(ch_text.is_inline());
        assert_eq!(ch_text, "€");

        let ligature = GlyphText::from("ffi");
        assert!(ligature.is_inline());
        assert_eq!(ligature.as_str(), "ffi");

        let exact_cap = "a".repeat(INLINE_GLYPH_TEXT_CAP);
        let inline_max = GlyphText::from(exact_cap.as_str());
        assert!(inline_max.is_inline());
        assert_eq!(inline_max, exact_cap);

        let long_text = "a".repeat(INLINE_GLYPH_TEXT_CAP + 5);
        let heap_text = GlyphText::from(long_text.as_str());
        assert!(!heap_text.is_inline());
        assert_eq!(heap_text, long_text);
        assert_eq!(long_text, heap_text);
    }

    #[test]
    fn styled_text_run_has_same_style_and_coalescing() {
        let a = sample_run(0, 4, false);
        let mut b = sample_run(4, 8, false);
        b.font_size_pt = 12.0005;
        b.char_spacing_pt = 0.0004;
        assert!(a.has_same_style(&b));

        let mut runs = Vec::new();
        push_coalesced_run(&mut runs, sample_run(0, 0, false));
        assert!(runs.is_empty());
        push_coalesced_run(&mut runs, a);
        push_coalesced_run(&mut runs, b);
        assert_eq!(runs.len(), 1);
        assert_eq!((runs[0].start_char, runs[0].end_char), (0, 8));

        let split = update_runs_in_range(&runs, 2, 6, |r| r.is_bold = true);
        assert_eq!(split.len(), 3);
        assert!(!split[0].is_bold && split[1].is_bold && !split[2].is_bold);

        // Reverting bold on [2, 6) coalesces back into a single run.
        let merged = update_runs_in_range(&split, 2, 6, |r| r.is_bold = false);
        assert_eq!(merged.len(), 1);
        assert_eq!((merged[0].start_char, merged[0].end_char), (0, 8));
    }

    #[test]
    fn outline_and_clip_paths_bbox_handles_empty_non_finite_and_intersection() {
        assert_eq!(outline_ops_bbox(&[]), None);
        assert_eq!(outline_ops_bbox(&[OutlineOp::Close]), None);
        assert_eq!(outline_ops_bbox(&[OutlineOp::MoveTo(f32::NAN, 10.0)]), None);

        let ops = [
            OutlineOp::MoveTo(10.0, 20.0),
            OutlineOp::LineTo(50.0, 20.0),
            OutlineOp::QuadTo(60.0, 40.0, 50.0, 60.0),
            OutlineOp::CubicTo(30.0, 70.0, 15.0, 65.0, 10.0, 60.0),
            OutlineOp::Close,
        ];
        let bbox = outline_ops_bbox(&ops).expect("finite bbox");
        assert_eq!(
            bbox,
            PdfRect {
                left: 10.0,
                top: 20.0,
                right: 60.0,
                bottom: 70.0,
            }
        );

        assert_eq!(clip_paths_bbox(&[]), None);
        let clips = [
            ClipPath {
                ops: vec![OutlineOp::MoveTo(0.0, 0.0), OutlineOp::LineTo(100.0, 100.0)],
                even_odd: false,
            },
            ClipPath {
                ops: vec![OutlineOp::MoveTo(25.0, 10.0), OutlineOp::LineTo(80.0, 90.0)],
                even_odd: false,
            },
        ];
        assert_eq!(
            clip_paths_bbox(&clips),
            Some(PdfRect {
                left: 25.0,
                top: 10.0,
                right: 80.0,
                bottom: 90.0,
            })
        );
    }

    #[test]
    fn paint_number_normalizes_negative_zero_and_non_finite() {
        let zero = PaintNumber::from_real(0.0);
        assert_eq!(PaintNumber::from_real(-0.0), zero);
        assert_eq!(PaintNumber::from_real(f64::NAN), zero);
        assert_eq!(PaintNumber::from_real(f64::INFINITY), zero);
        assert_eq!(PaintNumber::from_real(f64::NEG_INFINITY), zero);
        assert_ne!(PaintNumber::from_real(0.5), zero);
    }

    #[test]
    fn pdf_paint_to_stroke_flips_all_variants() {
        let gray = PdfPaint::DeviceGray {
            is_stroke: false,
            gray: PaintNumber::from_real(0.25),
        };
        assert_eq!(
            gray.to_stroke(),
            PdfPaint::DeviceGray {
                is_stroke: true,
                gray: PaintNumber::from_real(0.25),
            }
        );

        let rgb = PdfPaint::DeviceRgb {
            is_stroke: false,
            components: [
                PaintNumber::Int(1),
                PaintNumber::from_real(0.5),
                PaintNumber::Int(0),
            ],
        };
        assert_eq!(
            rgb.to_stroke(),
            PdfPaint::DeviceRgb {
                is_stroke: true,
                components: [
                    PaintNumber::Int(1),
                    PaintNumber::from_real(0.5),
                    PaintNumber::Int(0),
                ],
            }
        );

        let cmyk = PdfPaint::DeviceCmyk {
            is_stroke: false,
            components: [
                PaintNumber::from_real(0.1),
                PaintNumber::from_real(0.2),
                PaintNumber::from_real(0.3),
                PaintNumber::from_real(0.4),
            ],
        };
        assert_eq!(
            cmyk.to_stroke(),
            PdfPaint::DeviceCmyk {
                is_stroke: true,
                components: [
                    PaintNumber::from_real(0.1),
                    PaintNumber::from_real(0.2),
                    PaintNumber::from_real(0.3),
                    PaintNumber::from_real(0.4),
                ],
            }
        );

        let named_no_comp = PdfPaint::Named {
            color_space_name: Arc::from("CS1"),
            components: None,
        };
        assert_eq!(named_no_comp.to_stroke(), named_no_comp);

        let named_sc = PdfPaint::Named {
            color_space_name: Arc::from("CS2"),
            components: Some(NamedPaintComponents {
                is_stroke: false,
                is_extended: false,
                components: PaintComponents::from_slice(&[PaintNumber::from_real(0.75)]),
            }),
        };
        assert_eq!(
            named_sc.to_stroke(),
            PdfPaint::Named {
                color_space_name: Arc::from("CS2"),
                components: Some(NamedPaintComponents {
                    is_stroke: true,
                    is_extended: false,
                    components: PaintComponents::from_slice(&[PaintNumber::from_real(0.75)]),
                }),
            }
        );

        let five = [
            PaintNumber::Int(1),
            PaintNumber::Int(2),
            PaintNumber::Int(3),
            PaintNumber::Int(4),
            PaintNumber::Int(5),
        ];
        let heap_comps = PaintComponents::from_slice(&five);
        assert!(matches!(heap_comps, PaintComponents::Heap(_)));
        assert_eq!(heap_comps.as_slice(), &five);
        let named_scn_heap = PdfPaint::Named {
            color_space_name: Arc::from("CS5"),
            components: Some(NamedPaintComponents {
                is_stroke: false,
                is_extended: true,
                components: heap_comps.clone(),
            }),
        };
        assert_eq!(
            named_scn_heap.to_stroke(),
            PdfPaint::Named {
                color_space_name: Arc::from("CS5"),
                components: Some(NamedPaintComponents {
                    is_stroke: true,
                    is_extended: true,
                    components: heap_comps,
                }),
            }
        );
    }

    #[test]
    fn source_glyph_anchors_evaluates_noncanonical_codes_lazily() {
        let cmap = b"begincmap\n\
            1 begincodespacerange\n<00> <FF>\nendcodespacerange\n\
            2 beginbfchar\n<61> <0061>\n<01> <0061>\nendbfchar\n\
            endcmap\n";
        let stream = b"BT /F1 12 Tf 72 720 Td <612001> Tj ET\n";
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 6 0 R >>"
                    .to_vec(),
            ),
            (
                4,
                b"<< /Type /Font /Subtype /TrueType /BaseFont /Helvetica /Encoding /WinAnsiEncoding /FirstChar 1 /LastChar 97 /Widths [500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 278 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 500 556] /ToUnicode 5 0 R >>"
                    .to_vec(),
            ),
            (5, crate::test_pdf_builder::stream_obj("", cmap)),
            (6, crate::test_pdf_builder::stream_obj("", stream)),
        ]);

        let mut session =
            crate::session::PdfSession::open(Arc::new(pdf), None).expect("open minimal PDF");
        let scene = session.ensure_page_scene(0).expect("extract scene");
        let node = scene
            .root
            .children
            .iter()
            .find_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf),
                _ => None,
            })
            .expect("expected text frame");
        assert_eq!(node.text, "a a");
        assert_eq!(node.original_tokens.len(), 3);
        assert_eq!(node.original_tokens[0].raw_bytes.as_slice(), &[0x61]);
        assert_eq!(node.original_tokens[2].raw_bytes.as_slice(), &[0x01]);

        let old: Vec<char> = node.text.chars().collect();
        let new: Vec<char> = "xa a".chars().collect();
        let anchors = source_glyph_anchors(node, &old, &new, session.font_atlas());
        assert_eq!(
            anchors,
            vec![(2, 3)],
            "non-canonical code 0x01 for 'a' must be anchored lazily on edit"
        );
    }

    #[test]
    fn glyph_text_inline_and_heap_roundtrip_utf8() {
        let empty = GlyphText::empty();
        assert_eq!(empty.as_str(), "");
        assert_eq!(empty.len(), 0);
        assert!(empty.is_empty());

        let ascii = GlyphText::from_char('A');
        assert_eq!(ascii.as_str(), "A");
        assert_eq!(ascii.len(), 1);

        let euro = GlyphText::from_char('€');
        assert_eq!(euro.as_str(), "€");
        assert_eq!(euro.len(), 3);

        let emoji = GlyphText::from_char('😀');
        assert_eq!(emoji.as_str(), "😀");
        assert_eq!(emoji.len(), 4);

        let ligature = GlyphText::from_str_slice("fi");
        assert_eq!(ligature.as_str(), "fi");
        assert_eq!(ligature.to_string(), "fi");

        let four = GlyphText::from_str_slice("abcd");
        assert_eq!(four.as_str(), "abcd");
        assert_eq!(four.len(), 4);

        let heap_ascii = GlyphText::from_str_slice("abcde");
        assert_eq!(heap_ascii.as_str(), "abcde");
        assert_eq!(heap_ascii.len(), 5);
        assert_eq!(heap_ascii.clone(), GlyphText::from_str_slice("abcde"));

        let heap_utf8 = GlyphText::from_str_slice("€€");
        assert_eq!(heap_utf8.as_str(), "€€");
        assert_eq!(heap_utf8.len(), 6);
        assert_eq!(heap_utf8.to_string(), "€€");
    }

    fn test_text_frame(id: &str, text: &str, bounds_pt: PdfRect) -> TextFrameNode {
        let len = text.chars().count();
        let run = StyledTextRun {
            start_char: 0,
            end_char: len,
            font_key: Arc::from("F1"),
            font_size_pt: 12.0,
            color_argb: 0xFF00_0000,
            is_bold: false,
            is_italic: false,
            is_underline: false,
            is_strikethrough: false,
            char_spacing_pt: 0.0,
            graphics: None,
            highlight_color_argb: None,
        };
        let ts = TextStateSnapshot {
            font_key: Arc::from("F1"),
            font_size_pt: 12.0,
            char_spacing: 0.0,
            word_spacing: 0.0,
            horiz_scale_pct: 100.0,
            leading: 16.0,
            text_rise: 0.0,
            text_render_mode: 0,
        };
        TextFrameNode {
            id: id.to_string(),
            page_index: 0,
            form_instance: None,
            bounds_pt,
            transform: PdfMatrix::default(),
            text: text.to_string(),
            original_text: Arc::new(text.to_string()),
            alignment: TextAlignment::Left,
            runs: vec![run.clone()],
            original_runs: Arc::new(vec![run.clone()]),
            style_base_text: Arc::new(text.to_string()),
            style_base_runs: Arc::new(vec![run]),
            original_tokens: Arc::new(Vec::new()),
            preserved_glyph_positions: None,
            op_spans: Arc::new(Vec::new()),
            show_op_span: None,
            show_op_kind: ShowOpKind::Tj,
            prior_text_render_mode: 0,
            text_matrix_before: PdfMatrix::default(),
            text_matrix_after: PdfMatrix::default(),
            line_matrix_after: PdfMatrix::default(),
            text_state_after: ts,
            ctm_before: PdfMatrix::default(),
            stroke_color_argb: 0xFF00_0000,
            stroke_width_pt: 0.0,
            blend_mode: BlendMode::Normal,
            clip_paths: Arc::new(Vec::new()),
            page_crop_box: [0.0, 0.0, 612.0, 792.0],
            page_rotate_deg: 0,
            page_width_pt: 612.0,
            page_height_pt: 792.0,
            has_following_direct_show: false,
            dirty_mask: DirtyMask::CLEAN,
            original_bounds_pt: bounds_pt,
            wrap_width_pt: bounds_pt.width(),
            column_bounds_pt: None,
            leading_pt: 16.0,
            original_leading_pt: 16.0,
            leading_dirty: false,
            first_line_indent_pt: 0.0,
            hanging_indent_pt: 0.0,
            alignment_dirty: false,
            original_alignment: TextAlignment::Left,
            width_dirty: false,
            left_offset_pt: 0.0,
            flow_dy_pt: 0.0,
            obstructed_reason: None,
            mcid: None,
            structure_tag: None,
            struct_block_id: None,
            highlight_color_argb: None,
            original_highlight_color_argb: None,
            highlight_spans: Arc::new(Vec::new()),
            decoration_spans: Arc::new(Vec::new()),
            graphic_span_ctms: Arc::new(Vec::new()),
            original_lines: Arc::new(Vec::new()),
        }
    }

    #[test]
    fn redact_text_frame_multiline_fallback_preserves_other_lines() {
        let bounds = PdfRect {
            left: 10.0,
            top: 10.0,
            right: 70.0,
            bottom: 50.0,
        };
        let mut tf = test_text_frame("t1", "AAAAAA\nBBBBBB", bounds);

        // 1. Without original_lines: redacting top line leaves bottom line completely intact.
        let top_line_rect = PdfRect {
            left: 10.0,
            top: 10.0,
            right: 70.0,
            bottom: 28.0,
        };
        match redact_text_frame(&tf, top_line_rect, None, None) {
            TextRedactOutcome::Replace(updated) => {
                assert!(!updated.text.contains('A'), "top line must be redacted");
                assert!(
                    updated.text.contains("BBBBBB"),
                    "bottom line must survive untouched: {:?}",
                    updated.text
                );
            }
            _ => panic!("expected partial replacement"),
        }

        // 2. Redacting left half of top line preserves right half of top line and entire bottom line.
        let top_left_rect = PdfRect {
            left: 10.0,
            top: 10.0,
            right: 40.0,
            bottom: 28.0,
        };
        match redact_text_frame(&tf, top_left_rect, None, None) {
            TextRedactOutcome::Replace(updated) => {
                let mut lines = updated.text.split('\n');
                let l0 = lines.next().unwrap_or("");
                let l1 = lines.next().unwrap_or("");
                assert!(
                    l0.contains("AAA") && l0.matches('A').count() < 6,
                    "l0={l0:?}"
                );
                assert_eq!(l1, "BBBBBB", "bottom line must remain exact");
            }
            _ => panic!("expected partial replacement"),
        }

        // 3. With original_lines of unequal widths: line 1 narrower than line 0.
        tf.original_lines = Arc::new(vec![
            OriginalLineMetrics {
                start_char: 0,
                end_char: 6,
                bounds_pt: PdfRect {
                    left: 10.0,
                    top: 10.0,
                    right: 70.0,
                    bottom: 26.0,
                },
                baseline_y_pt: 22.0,
                left_pt: 10.0,
                right_pt: 70.0,
                soft_wrapped_after: false,
            },
            OriginalLineMetrics {
                start_char: 7,
                end_char: 13,
                bounds_pt: PdfRect {
                    left: 10.0,
                    top: 32.0,
                    right: 50.0,
                    bottom: 48.0,
                },
                baseline_y_pt: 44.0,
                left_pt: 10.0,
                right_pt: 50.0,
                soft_wrapped_after: false,
            },
        ]);
        let hit_top_right = PdfRect {
            left: 45.0,
            top: 10.0,
            right: 70.0,
            bottom: 26.0,
        };
        match redact_text_frame(&tf, hit_top_right, None, None) {
            TextRedactOutcome::Replace(updated) => {
                assert!(updated.text.ends_with("\nBBBBBB"), "got {:?}", updated.text);
            }
            _ => panic!("expected partial replacement"),
        }
    }

    #[test]
    fn redact_vector_filled_empty_segments_respects_bounds_and_backdrop() {
        let vp_empty = VectorPathNode {
            id: "v_empty".to_string(),
            form_instance: None,
            bounds_pt: PdfRect {
                left: 10.0,
                top: 10.0,
                right: 30.0,
                bottom: 30.0,
            },
            transform: PdfMatrix::default(),
            segments: Vec::new(),
            fill_color_argb: Some(0xFF00_00FF),
            stroke_color_argb: None,
            stroke_width_pt: 0.0,
            ctm_before: PdfMatrix::default(),
            even_odd: false,
            raw_slice: None,
            dirty_mask: DirtyMask::CLEAN,
        };
        let disjoint_rect = PdfRect {
            left: 100.0,
            top: 100.0,
            right: 120.0,
            bottom: 120.0,
        };
        assert!(
            !filled_path_intersects_rect(&vp_empty, disjoint_rect),
            "empty-segment filled path must not match disjoint redaction bounds"
        );
        assert!(matches!(
            redact_vector_path(&vp_empty, disjoint_rect, 612.0, 792.0, "p0_redact_"),
            VectorRedactOutcome::Keep
        ));
        let large_backdrop = VectorPathNode {
            bounds_pt: PdfRect {
                left: 0.0,
                top: 0.0,
                right: 500.0,
                bottom: 700.0,
            },
            ..vp_empty
        };
        assert!(matches!(
            redact_vector_path(
                &large_backdrop,
                PdfRect {
                    left: 10.0,
                    top: 10.0,
                    right: 60.0,
                    bottom: 40.0,
                },
                612.0,
                792.0,
                "p0_redact_",
            ),
            VectorRedactOutcome::Keep
        ));
    }

    #[test]
    fn redact_text_frame_read_only_script_removes_on_overlap_and_keeps_on_miss() {
        let bounds = PdfRect {
            left: 10.0,
            top: 10.0,
            right: 110.0,
            bottom: 30.0,
        };
        let tf = test_text_frame("rtl", "مرحبا بالعالم", bounds);
        assert!(tf.read_only_reason().is_some());

        let graze = PdfRect {
            left: 108.0,
            top: 10.0,
            right: 130.0,
            bottom: 30.0,
        };
        assert!(matches!(
            redact_text_frame(&tf, graze, None, None),
            TextRedactOutcome::Keep
        ));

        let overlap = PdfRect {
            left: 20.0,
            top: 12.0,
            right: 50.0,
            bottom: 28.0,
        };
        assert!(matches!(
            redact_text_frame(&tf, overlap, None, None),
            TextRedactOutcome::RemoveAll
        ));
    }

    #[test]
    fn redact_text_frame_multi_run_residual_bounds_horizontal_drift_and_translated_bounds() {
        let pdf_content = b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (One AAA Two BBB Three) Tj ET\n";
        let pdf = crate::test_pdf_builder::build_single_page_helvetica_pdf(
            pdf_content,
            612.0,
            792.0,
            false,
            false,
        );

        let mut session =
            crate::session::PdfSession::open(Arc::new(pdf), None).expect("open text pdf");
        let orig_tf = session
            .list_text_nodes(0)
            .expect("list")
            .into_iter()
            .next()
            .expect("tf");
        let orig_node = session
            .ensure_page_scene(0)
            .expect("scene")
            .find_text_node(&orig_tf.id)
            .expect("node")
            .clone();
        let mut atlas = crate::text::font::FontAtlas::new(None);
        let orig_layout =
            crate::text::shaper::PdfTextShaper::shape_frame(&orig_node, &mut atlas, None);
        let word_bounds = |layout: &crate::text::shaper::ShapedTextLayout, needle: &str| {
            let start = orig_node.text.find(needle).expect("needle");
            let end = start + needle.len();
            let gs: Vec<_> = layout
                .glyphs
                .iter()
                .filter(|g| g.char_index >= start && g.char_index < end)
                .collect();
            PdfRect {
                left: gs
                    .iter()
                    .map(|g| g.bounds_pt.left)
                    .fold(f32::INFINITY, f32::min),
                top: gs
                    .iter()
                    .map(|g| g.bounds_pt.top)
                    .fold(f32::INFINITY, f32::min),
                right: gs
                    .iter()
                    .map(|g| g.bounds_pt.right)
                    .fold(f32::NEG_INFINITY, f32::max),
                bottom: gs
                    .iter()
                    .map(|g| g.bounds_pt.bottom)
                    .fold(f32::NEG_INFINITY, f32::max),
            }
        };
        let aaa_rect = word_bounds(&orig_layout, "AAA");
        let bbb_rect = word_bounds(&orig_layout, "BBB");
        let orig_three_left = word_bounds(&orig_layout, "Three").left;

        // Translate the frame first by (30, 20) to verify shifted glyph bounds are hit accurately.
        session
            .transform_node(0, &orig_tf.id, 30.0, 20.0, 1.0, 1.0, 1000)
            .expect("translate");
        // Redacting the old (untranslated) AAA location must miss.
        let (_, miss_count) = session
            .redact_region(0, aaa_rect, 0xFF00_0000, 1001)
            .expect("miss redact");
        assert_eq!(miss_count, 0, "untranslated rect must not hit shifted node");

        // Redacting the shifted AAA and BBB positions must remove both while preserving Three near its shifted x.
        let shifted = |r: PdfRect| PdfRect {
            left: r.left + 30.0,
            top: r.top + 20.0,
            right: r.right + 30.0,
            bottom: r.bottom + 20.0,
        };
        session
            .redact_region(0, shifted(aaa_rect), 0xFF00_0000, 1002)
            .expect("redact AAA");
        session
            .redact_region(0, shifted(bbb_rect), 0xFF00_0000, 1003)
            .expect("redact BBB");

        let updated_node = session
            .get_page_scene(0)
            .expect("scene")
            .find_text_node(&orig_tf.id)
            .expect("updated node")
            .clone();
        assert!(updated_node.text.contains("One"));
        assert!(updated_node.text.contains("Two"));
        assert!(updated_node.text.contains("Three"));
        assert!(!updated_node.text.contains("AAA"));
        assert!(!updated_node.text.contains("BBB"));

        let updated_layout =
            crate::text::shaper::PdfTextShaper::shape_frame(&updated_node, &mut atlas, None);
        let three_start = updated_node.text.find("Three").expect("Three");
        let new_three_left = updated_layout
            .glyphs
            .iter()
            .find(|g| g.char_index == three_start)
            .expect("T glyph")
            .bounds_pt
            .left;
        let drift = (new_three_left - (orig_three_left + 30.0)).abs();
        assert!(
            drift <= 2.5,
            "surviving 'Three' drifted by {drift:.2}pt (orig={}, new={new_three_left})",
            orig_three_left + 30.0
        );
    }

    fn make_filled_rect_vector(
        id: &str,
        rect: PdfRect,
        stroke: Option<(u32, f32)>,
        ctm_before: PdfMatrix,
    ) -> VectorPathNode {
        VectorPathNode {
            id: id.to_string(),
            form_instance: None,
            bounds_pt: rect,
            transform: PdfMatrix::default(),
            ctm_before,
            segments: vec![
                VectorPathSegment::MoveTo {
                    x: rect.left,
                    y: rect.top,
                },
                VectorPathSegment::LineTo {
                    x: rect.right,
                    y: rect.top,
                },
                VectorPathSegment::LineTo {
                    x: rect.right,
                    y: rect.bottom,
                },
                VectorPathSegment::LineTo {
                    x: rect.left,
                    y: rect.bottom,
                },
                VectorPathSegment::Close,
            ],
            stroke_color_argb: stroke.map(|(c, _)| c),
            fill_color_argb: Some(0xFF00_0000),
            stroke_width_pt: stroke.map(|(_, w)| w).unwrap_or(0.0),
            even_odd: false,
            raw_slice: Some((0, 20)),
            dirty_mask: DirtyMask::CLEAN,
        }
    }

    #[test]
    fn redact_filled_thin_rule_splits_trims_and_falls_back_cleanly() {
        // 1. Horizontal thin rule middle split -> 2 surviving rectangles, nothing under redaction box.
        let horiz = make_filled_rect_vector(
            "h_rule",
            PdfRect {
                left: 50.0,
                top: 100.0,
                right: 450.0,
                bottom: 101.0,
            },
            None,
            PdfMatrix::default(),
        );
        let mid_box = PdfRect {
            left: 200.0,
            top: 90.0,
            right: 240.0,
            bottom: 110.0,
        };
        match redact_vector_path(&horiz, mid_box, 612.0, 792.0, "redact_") {
            VectorRedactOutcome::Replace(rep) => {
                assert_ne!(rep.dirty_mask & DirtyMask::APPEARANCE, 0);
                let rects: Vec<PdfRect> = rep
                    .segments
                    .as_chunks::<5>()
                    .0
                    .iter()
                    .map(|c| {
                        let pts: Vec<(f32, f32)> = c
                            .iter()
                            .filter_map(|s| match *s {
                                VectorPathSegment::MoveTo { x, y }
                                | VectorPathSegment::LineTo { x, y } => Some((x, y)),
                                _ => None,
                            })
                            .collect();
                        extract_axis_aligned_rect(&pts).expect("rect subpath")
                    })
                    .collect();
                assert_eq!(rects.len(), 2, "middle split must produce 2 sub-rects");
                assert!((rects[0].left - 50.0).abs() < 1e-3);
                assert!((rects[0].right - 200.0).abs() < 1e-3);
                assert!((rects[1].left - 240.0).abs() < 1e-3);
                assert!((rects[1].right - 450.0).abs() < 1e-3);
                for r in &rects {
                    assert!(
                        !r.intersects(mid_box),
                        "surviving rect must not overlap redaction box"
                    );
                }
            }
            _ => panic!("expected Replace for horizontal middle split"),
        }

        // 2. Edge trim (left side covered, tiny < 0.05pt sliver dropped).
        let left_edge = PdfRect {
            left: 50.03,
            top: 90.0,
            right: 120.0,
            bottom: 110.0,
        };
        match redact_vector_path(&horiz, left_edge, 612.0, 792.0, "redact_") {
            VectorRedactOutcome::Replace(rep) => {
                assert_eq!(rep.segments.len(), 5, "sliver < 0.05pt must be dropped");
                assert!((rep.bounds_pt.left - 120.0).abs() < 1e-3);
                assert!((rep.bounds_pt.right - 450.0).abs() < 1e-3);
            }
            _ => panic!("expected Replace for left edge trim"),
        }

        // 3. Full coverage removal.
        let full_cover = PdfRect {
            left: 40.0,
            top: 90.0,
            right: 460.0,
            bottom: 110.0,
        };
        assert!(matches!(
            redact_vector_path(&horiz, full_cover, 612.0, 792.0, "redact_"),
            VectorRedactOutcome::Remove
        ));

        // 4. Vertical thin rule middle split + stroked padding.
        let vert = make_filled_rect_vector(
            "v_rule",
            PdfRect {
                left: 100.0,
                top: 50.0,
                right: 101.5,
                bottom: 350.0,
            },
            Some((0xFF00_0000, 1.0)),
            PdfMatrix::default(),
        );
        let vert_mid = PdfRect {
            left: 90.0,
            top: 150.0,
            right: 110.0,
            bottom: 200.0,
        };
        match redact_vector_path(&vert, vert_mid, 612.0, 792.0, "redact_") {
            VectorRedactOutcome::Replace(rep) => {
                assert_eq!(
                    rep.segments.len(),
                    10,
                    "vertical middle split -> 2 subpaths"
                );
                // Bounds padded by 0.5 * stroke_width_pt = 0.5pt
                assert!((rep.bounds_pt.left - 99.5).abs() < 1e-3);
                assert!((rep.bounds_pt.right - 102.0).abs() < 1e-3);
                assert!((rep.bounds_pt.top - 49.5).abs() < 1e-3);
                assert!((rep.bounds_pt.bottom - 350.5).abs() < 1e-3);
            }
            _ => panic!("expected Replace for vertical middle split"),
        }

        // 5. Singular CTM falls back to Remove.
        let singular = make_filled_rect_vector(
            "singular_rule",
            horiz.bounds_pt,
            None,
            PdfMatrix {
                a: 0.0,
                b: 0.0,
                c: 0.0,
                d: 0.0,
                e: 0.0,
                f: 0.0,
            },
        );
        assert!(matches!(
            redact_vector_path(&singular, mid_box, 612.0, 792.0, "redact_"),
            VectorRedactOutcome::Remove
        ));

        // 6. Curved subpath falls back to existing removal threshold.
        let mut curved = horiz.clone();
        curved.segments = vec![
            VectorPathSegment::MoveTo { x: 50.0, y: 100.0 },
            VectorPathSegment::CubicTo {
                x1: 150.0,
                y1: 100.0,
                x2: 350.0,
                y2: 101.0,
                x3: 450.0,
                y3: 101.0,
            },
            VectorPathSegment::LineTo { x: 50.0, y: 101.0 },
            VectorPathSegment::Close,
        ];
        assert!(matches!(
            redact_vector_path(&curved, mid_box, 612.0, 792.0, "redact_"),
            VectorRedactOutcome::Remove
        ));

        // 7. Non-rectangular triangle falls back to existing removal threshold.
        let mut tri = horiz.clone();
        tri.segments = vec![
            VectorPathSegment::MoveTo { x: 50.0, y: 100.0 },
            VectorPathSegment::LineTo { x: 450.0, y: 100.0 },
            VectorPathSegment::LineTo { x: 250.0, y: 101.0 },
            VectorPathSegment::Close,
        ];
        assert!(matches!(
            redact_vector_path(&tri, mid_box, 612.0, 792.0, "redact_"),
            VectorRedactOutcome::Remove
        ));
    }

    #[test]
    fn with_flow_shifts_preserves_prior_sibling_edit_growth() {
        let orig = PdfRect {
            left: 72.0,
            top: 200.0,
            right: 280.0,
            bottom: 214.0,
        };
        let grown = PdfRect {
            left: 84.0,
            top: 200.0,
            right: 340.0,
            bottom: 242.0,
        };
        let mut tf = test_text_frame("sib", "Sibling text", orig);
        tf.bounds_pt = grown;
        tf.left_offset_pt = 12.0;
        let scene = PageScene {
            page_index: 0,
            width_pt: 612.0,
            height_pt: 792.0,
            revision: 0,
            root: GroupNode {
                id: "root".to_string(),
                bounds_pt: PdfRect {
                    left: 0.0,
                    top: 0.0,
                    right: 612.0,
                    bottom: 792.0,
                },
                transform: PdfMatrix::default(),
                mcid: None,
                form_meta: None,
                children: vec![Arc::new(SceneNode::TextFrame(Box::new(tf)))],
            },
            promoted_node_ids: HashSet::new(),
            removed_spans: Vec::new(),
            obstacles: Arc::new(Vec::new()),
            columns: Arc::new(Vec::new()),
            page_font_keys: Arc::new(Vec::new()),
            form_font_keys: Arc::new(HashMap::new()),
        };

        let mut shifts = std::collections::HashMap::new();
        shifts.insert("sib".to_string(), 24.0);
        let mut changed = false;
        let shifted1 = scene.with_flow_shifts(&shifts, &mut changed);
        assert!(changed);
        let n1 = shifted1.find_text_node("sib").expect("sib");
        assert!((n1.flow_dy_pt - 24.0).abs() < 1e-3);
        assert!((n1.bounds_pt.left - grown.left).abs() < 1e-3);
        assert!((n1.bounds_pt.right - grown.right).abs() < 1e-3);
        assert!((n1.bounds_pt.top - (grown.top + 24.0)).abs() < 1e-3);
        assert!((n1.bounds_pt.bottom - (grown.bottom + 24.0)).abs() < 1e-3);

        // Apply a second shift delta (24.0 -> 10.0, delta = -14.0).
        shifts.insert("sib".to_string(), 10.0);
        let mut changed2 = false;
        let shifted2 = shifted1.with_flow_shifts(&shifts, &mut changed2);
        assert!(changed2);
        let n2 = shifted2.find_text_node("sib").expect("sib");
        assert!((n2.flow_dy_pt - 10.0).abs() < 1e-3);
        assert!((n2.bounds_pt.left - grown.left).abs() < 1e-3);
        assert!((n2.bounds_pt.right - grown.right).abs() < 1e-3);
        assert!((n2.bounds_pt.top - (grown.top + 10.0)).abs() < 1e-3);
        assert!((n2.bounds_pt.bottom - (grown.bottom + 10.0)).abs() < 1e-3);
    }

    #[test]
    fn with_rotated_node_returns_error_for_singular_ctm() {
        let mut node = test_text_frame(
            "singular_ctm",
            "Singular CTM text",
            PdfRect {
                left: 72.0,
                top: 72.0,
                right: 220.0,
                bottom: 96.0,
            },
        );
        node.ctm_before = PdfMatrix {
            a: 0.0,
            b: 0.0,
            c: 0.0,
            d: 0.0,
            e: 0.0,
            f: 0.0,
        };
        let scene = PageScene {
            page_index: 0,
            width_pt: 612.0,
            height_pt: 792.0,
            revision: 0,
            root: GroupNode {
                id: "page_0_root".to_string(),
                bounds_pt: PdfRect {
                    left: 0.0,
                    top: 0.0,
                    right: 612.0,
                    bottom: 792.0,
                },
                transform: PdfMatrix::default(),
                mcid: None,
                form_meta: None,
                children: vec![Arc::new(SceneNode::TextFrame(Box::new(node)))],
            },
            promoted_node_ids: HashSet::new(),
            removed_spans: Vec::new(),
            obstacles: Arc::new(Vec::new()),
            columns: Arc::new(Vec::new()),
            page_font_keys: Arc::new(Vec::new()),
            form_font_keys: Arc::new(HashMap::new()),
        };

        let err = scene
            .with_rotated_node("singular_ctm", 15.0)
            .expect_err("singular ctm_before must return PdfError");
        assert!(
            matches!(err, PdfError::InvalidPdf(ref msg) if msg.contains("singular CTM")),
            "expected PdfError::InvalidPdf mentioning singular CTM, got {err:?}"
        );
    }

    #[test]
    fn visit_path_edges_handles_move_line_cubic_close_and_multiple_subpaths() {
        let segments = vec![
            VectorPathSegment::MoveTo { x: 0.0, y: 0.0 },
            VectorPathSegment::LineTo { x: 10.0, y: 0.0 },
            VectorPathSegment::CubicTo {
                x1: 12.0,
                y1: 2.0,
                x2: 14.0,
                y2: 8.0,
                x3: 10.0,
                y3: 10.0,
            },
            VectorPathSegment::Close,
            // Line after Close must start from subpath_start (0, 0).
            VectorPathSegment::LineTo { x: 0.0, y: 5.0 },
            // Second subpath.
            VectorPathSegment::MoveTo { x: 20.0, y: 20.0 },
            VectorPathSegment::LineTo { x: 30.0, y: 20.0 },
            VectorPathSegment::Close,
        ];
        let mut edges = Vec::new();
        let flow = visit_path_edges(&segments, |x0, y0, x1, y1| {
            edges.push((x0, y0, x1, y1));
            std::ops::ControlFlow::Continue(())
        });
        assert!(flow.is_continue());
        assert_eq!(
            edges,
            vec![
                (0.0, 0.0, 10.0, 0.0),
                (10.0, 0.0, 12.0, 2.0),
                (12.0, 2.0, 14.0, 8.0),
                (14.0, 8.0, 10.0, 10.0),
                (10.0, 10.0, 0.0, 0.0),
                (0.0, 0.0, 0.0, 5.0),
                (20.0, 20.0, 30.0, 20.0),
                (30.0, 20.0, 20.0, 20.0),
            ]
        );
    }

    #[test]
    fn visit_path_edges_handles_empty_and_leading_segments_without_moveto() {
        let mut empty_edges = Vec::new();
        let empty_flow = visit_path_edges(&[], |x0, y0, x1, y1| {
            empty_edges.push((x0, y0, x1, y1));
            std::ops::ControlFlow::Continue(())
        });
        assert!(empty_flow.is_continue());
        assert!(empty_edges.is_empty());

        // Leading LineTo/CubicTo/Close before any MoveTo:
        // - First LineTo sets cur = (5, 5) without emitting an edge.
        // - Second LineTo emits (5, 5) -> (15, 5) because cur is now Some.
        // - Close does not emit because subpath_start is still None, and resets cur = None.
        // - CubicTo after that sees cur = None, emits nothing, and sets cur = (30, 30).
        // - Final LineTo emits (30, 30) -> (40, 30).
        let segments = vec![
            VectorPathSegment::LineTo { x: 5.0, y: 5.0 },
            VectorPathSegment::LineTo { x: 15.0, y: 5.0 },
            VectorPathSegment::Close,
            VectorPathSegment::CubicTo {
                x1: 18.0,
                y1: 10.0,
                x2: 22.0,
                y2: 20.0,
                x3: 30.0,
                y3: 30.0,
            },
            VectorPathSegment::LineTo { x: 40.0, y: 30.0 },
        ];
        let mut edges = Vec::new();
        let flow = visit_path_edges(&segments, |x0, y0, x1, y1| {
            edges.push((x0, y0, x1, y1));
            std::ops::ControlFlow::Continue(())
        });
        assert!(flow.is_continue());
        assert_eq!(edges, vec![(5.0, 5.0, 15.0, 5.0), (30.0, 30.0, 40.0, 30.0)]);
    }

    #[test]
    fn visit_path_edges_supports_early_break() {
        let segments = vec![
            VectorPathSegment::MoveTo { x: 0.0, y: 0.0 },
            VectorPathSegment::CubicTo {
                x1: 1.0,
                y1: 0.0,
                x2: 2.0,
                y2: 0.0,
                x3: 3.0,
                y3: 0.0,
            },
            VectorPathSegment::LineTo { x: 10.0, y: 0.0 },
        ];
        let mut visited = 0usize;
        let flow = visit_path_edges(&segments, |_, _, _, _| {
            visited += 1;
            if visited == 2 {
                std::ops::ControlFlow::Break(())
            } else {
                std::ops::ControlFlow::Continue(())
            }
        });
        assert!(flow.is_break());
        assert_eq!(visited, 2);
    }
}
