//! Exact Adobe Standard-14 AFM glyph widths (1000-em units), kerning pairs, PDF standard
//! encodings (WinAnsi / MacRoman / Standard), Adobe Glyph List subset for `/Differences`,
//! and bundled metric-compatible Liberation TrueType outlines for unembedded Standard-14 fonts.

use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};

// Bundled Liberation TrueType programs (Apache/SIL licensed in assets/fonts/)
// providing exact metric-compatible vector outlines for unembedded PDF Standard-14 fonts.
static LIB_SANS_REG: &[u8] = include_bytes!("../../../../assets/fonts/LiberationSans-Regular.ttf");
static LIB_SANS_BOLD: &[u8] = include_bytes!("../../../../assets/fonts/LiberationSans-Bold.ttf");
static LIB_SANS_ITALIC: &[u8] =
    include_bytes!("../../../../assets/fonts/LiberationSans-Italic.ttf");
static LIB_SANS_BOLD_ITALIC: &[u8] =
    include_bytes!("../../../../assets/fonts/LiberationSans-BoldItalic.ttf");

static LIB_SERIF_REG: &[u8] =
    include_bytes!("../../../../assets/fonts/LiberationSerif-Regular.ttf");
static LIB_SERIF_BOLD: &[u8] = include_bytes!("../../../../assets/fonts/LiberationSerif-Bold.ttf");
static LIB_SERIF_ITALIC: &[u8] =
    include_bytes!("../../../../assets/fonts/LiberationSerif-Italic.ttf");
static LIB_SERIF_BOLD_ITALIC: &[u8] =
    include_bytes!("../../../../assets/fonts/LiberationSerif-BoldItalic.ttf");

static LIB_MONO_REG: &[u8] = include_bytes!("../../../../assets/fonts/LiberationMono-Regular.ttf");
static LIB_MONO_BOLD: &[u8] = include_bytes!("../../../../assets/fonts/LiberationMono-Bold.ttf");
static LIB_MONO_ITALIC: &[u8] =
    include_bytes!("../../../../assets/fonts/LiberationMono-Italic.ttf");
static LIB_MONO_BOLD_ITALIC: &[u8] =
    include_bytes!("../../../../assets/fonts/LiberationMono-BoldItalic.ttf");

static INTER_REG: &[u8] = include_bytes!("../../../../assets/fonts/Inter-Regular.ttf");
static INTER_BOLD: &[u8] = include_bytes!("../../../../assets/fonts/Inter-Bold.ttf");
static INTER_ITALIC: &[u8] = include_bytes!("../../../../assets/fonts/Inter-Italic.ttf");
static INTER_BOLD_ITALIC: &[u8] = include_bytes!("../../../../assets/fonts/Inter-BoldItalic.ttf");

static NOTO_SANS_REG: &[u8] = include_bytes!("../../../../assets/fonts/NotoSans-Regular.ttf");
static NOTO_SANS_BOLD: &[u8] = include_bytes!("../../../../assets/fonts/NotoSans-Bold.ttf");

static SYMBOL_SUBSET: &[u8] =
    include_bytes!("../../../../assets/fonts/DejaVuSans-Symbol-Subset.ttf");
static DINGBATS_SUBSET: &[u8] =
    include_bytes!("../../../../assets/fonts/DejaVuSans-Dingbats-Subset.ttf");

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Std14Font {
    Helvetica,
    HelveticaBold,
    HelveticaOblique,
    HelveticaBoldOblique,
    TimesRoman,
    TimesBold,
    TimesItalic,
    TimesBoldItalic,
    Courier,
    CourierBold,
    CourierOblique,
    CourierBoldOblique,
    Symbol,
    ZapfDingbats,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum BundledFont {
    Std14(Std14Font),
    InterRegular,
    InterBold,
    InterItalic,
    InterBoldItalic,
    NotoSansRegular,
    NotoSansBold,
}

/// Strips a 6-uppercase subset prefix (`ABCDEF+FontName` -> `FontName`) and normalizes aliases.
pub fn strip_subset_prefix(base_font: &str) -> &str {
    let b = base_font.as_bytes();
    if b.len() > 7 && b[6] == b'+' && b[0..6].iter().all(|c| c.is_ascii_uppercase()) {
        &base_font[7..]
    } else {
        base_font
    }
}

/// Matches a PDF `/BaseFont` name (including common Arial/TimesNewRoman/CourierNew aliases)
/// to one of the 14 Adobe Standard PDF fonts.
pub fn match_std14(base_font: &str) -> Option<Std14Font> {
    let clean = strip_subset_prefix(base_font);
    let norm: String = clean
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| c.to_ascii_lowercase())
        .collect();

    match norm.as_str() {
        "helvetica"
        | "arial"
        | "arialmt"
        | "liberationsans"
        | "liberationsansregular"
        | "nimbussans"
        | "nimbussansregular" => Some(Std14Font::Helvetica),
        "helveticabold" | "arialbold" | "arialboldmt" | "liberationsansbold" => {
            Some(Std14Font::HelveticaBold)
        }
        "helveticaoblique"
        | "helveticaitalic"
        | "arialitalic"
        | "arialitalicmt"
        | "liberationsansitalic" => Some(Std14Font::HelveticaOblique),
        "helveticaboldoblique"
        | "helveticabolditalic"
        | "arialbolditalic"
        | "arialbolditalicmt"
        | "liberationsansbolditalic" => Some(Std14Font::HelveticaBoldOblique),

        "timesroman"
        | "times"
        | "timesnewroman"
        | "timesnewromanpsmt"
        | "liberationserif"
        | "liberationserifregular" => Some(Std14Font::TimesRoman),
        "timesbold" | "timesnewromanbold" | "timesnewromanpsboldmt" | "liberationserifbold" => {
            Some(Std14Font::TimesBold)
        }
        "timesitalic"
        | "timesoblique"
        | "timesnewromanitalic"
        | "timesnewromanpsitalicmt"
        | "liberationserifitalic" => Some(Std14Font::TimesItalic),
        "timesbolditalic"
        | "timesboldoblique"
        | "timesnewromanbolditalic"
        | "timesnewromanpsbolditalicmt"
        | "liberationserifbolditalic" => Some(Std14Font::TimesBoldItalic),

        "courier"
        | "couriernew"
        | "couriernewpsmt"
        | "liberationmono"
        | "liberationmonoregular" => Some(Std14Font::Courier),
        "courierbold" | "couriernewbold" | "couriernewpsboldmt" | "liberationmonobold" => {
            Some(Std14Font::CourierBold)
        }
        "courieroblique"
        | "courieritalic"
        | "couriernewitalic"
        | "couriernewpsitalicmt"
        | "liberationmonoitalic" => Some(Std14Font::CourierOblique),
        "courierboldoblique"
        | "courierbolditalic"
        | "couriernewbolditalic"
        | "couriernewpsbolditalicmt"
        | "liberationmonobolditalic" => Some(Std14Font::CourierBoldOblique),

        "symbol" | "symbolmt" => Some(Std14Font::Symbol),
        "zapfdingbats" | "itczapfdingbats" => Some(Std14Font::ZapfDingbats),
        _ => None,
    }
}

/// Returns deterministic, static, metric-compatible bundled Liberation TrueType outline bytes
/// matching a Standard-14 font or style flags.
///
/// Android `PdfRenderer` (PDFium) renders unembedded Standard-14 fonts (`Helvetica`, `Times-Roman`,
/// `Times New Roman`, `Courier`, and their Bold/Italic variants) with built-in Foxit Standard-14
/// outlines whose proportions and metrics match Liberation (unlike Android's `/system/fonts/NotoSerif`
/// or Android 12-16 variable `Roboto` symlinks that default to `wght=400`).
pub fn bundled_outline_ttf(
    std14: Option<Std14Font>,
    is_serif: bool,
    is_mono: bool,
    is_bold: bool,
    is_italic: bool,
) -> &'static [u8] {
    bundled_ttf_bytes(std14, is_serif, is_mono, is_bold, is_italic)
}

pub(crate) fn bundled_ttf_bytes(
    std14: Option<Std14Font>,
    is_serif: bool,
    is_mono: bool,
    is_bold: bool,
    is_italic: bool,
) -> &'static [u8] {
    let bytes: &'static [u8] = match std14 {
        Some(Std14Font::Helvetica) => LIB_SANS_REG,
        Some(Std14Font::HelveticaBold) => LIB_SANS_BOLD,
        Some(Std14Font::HelveticaOblique) => LIB_SANS_ITALIC,
        Some(Std14Font::HelveticaBoldOblique) => LIB_SANS_BOLD_ITALIC,
        Some(Std14Font::TimesRoman) => LIB_SERIF_REG,
        Some(Std14Font::TimesBold) => LIB_SERIF_BOLD,
        Some(Std14Font::TimesItalic) => LIB_SERIF_ITALIC,
        Some(Std14Font::TimesBoldItalic) => LIB_SERIF_BOLD_ITALIC,
        Some(Std14Font::Courier) => LIB_MONO_REG,
        Some(Std14Font::CourierBold) => LIB_MONO_BOLD,
        Some(Std14Font::CourierOblique) => LIB_MONO_ITALIC,
        Some(Std14Font::CourierBoldOblique) => LIB_MONO_BOLD_ITALIC,
        Some(Std14Font::Symbol) => SYMBOL_SUBSET,
        Some(Std14Font::ZapfDingbats) => DINGBATS_SUBSET,
        None => {
            if is_mono {
                match (is_bold, is_italic) {
                    (true, true) => LIB_MONO_BOLD_ITALIC,
                    (true, false) => LIB_MONO_BOLD,
                    (false, true) => LIB_MONO_ITALIC,
                    (false, false) => LIB_MONO_REG,
                }
            } else if is_serif {
                match (is_bold, is_italic) {
                    (true, true) => LIB_SERIF_BOLD_ITALIC,
                    (true, false) => LIB_SERIF_BOLD,
                    (false, true) => LIB_SERIF_ITALIC,
                    (false, false) => LIB_SERIF_REG,
                }
            } else {
                match (is_bold, is_italic) {
                    (true, true) => LIB_SANS_BOLD_ITALIC,
                    (true, false) => LIB_SANS_BOLD,
                    (false, true) => LIB_SANS_ITALIC,
                    (false, false) => LIB_SANS_REG,
                }
            }
        }
    };
    bytes
}

/// Exact Adobe AFM ASCII width tables (codes 32..=126, 95 entries, in 1000-em units).
/// Source: Adobe Core 14 AFM specification (matches PDFium `CFX_Font` Standard-14 tables).
const HELVETICA_ASCII: [u16; 95] = [
    278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278, 556, 556, 556,
    556, 556, 556, 556, 556, 556, 556, 278, 278, 584, 584, 584, 556, 1015, 667, 667, 722, 722, 667,
    611, 778, 722, 278, 500, 667, 556, 833, 722, 778, 667, 778, 722, 667, 611, 722, 667, 944, 667,
    667, 611, 278, 278, 278, 469, 556, 333, 556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500,
    222, 833, 556, 556, 556, 556, 333, 500, 278, 556, 500, 722, 500, 500, 500, 334, 260, 334, 584,
];

const HELVETICA_BOLD_ASCII: [u16; 95] = [
    278, 333, 474, 556, 556, 889, 722, 238, 333, 333, 389, 584, 278, 333, 278, 278, 556, 556, 556,
    556, 556, 556, 556, 556, 556, 556, 333, 333, 584, 584, 584, 611, 975, 722, 722, 722, 722, 667,
    611, 778, 722, 278, 556, 722, 611, 833, 722, 778, 667, 778, 722, 667, 611, 722, 667, 944, 667,
    667, 611, 333, 278, 333, 584, 556, 333, 556, 611, 556, 611, 556, 333, 611, 611, 278, 278, 556,
    278, 889, 611, 611, 611, 611, 389, 556, 333, 611, 556, 778, 556, 556, 500, 389, 280, 389, 584,
];

const TIMES_ROMAN_ASCII: [u16; 95] = [
    250, 333, 408, 500, 500, 833, 778, 180, 333, 333, 500, 564, 250, 333, 250, 278, 500, 500, 500,
    500, 500, 500, 500, 500, 500, 500, 278, 278, 564, 564, 564, 444, 921, 722, 667, 667, 722, 611,
    556, 722, 722, 333, 389, 722, 611, 889, 722, 722, 556, 722, 667, 556, 611, 722, 722, 944, 722,
    722, 611, 333, 278, 333, 469, 500, 333, 444, 500, 444, 500, 444, 333, 500, 500, 278, 278, 500,
    278, 778, 500, 500, 500, 500, 333, 389, 278, 500, 500, 722, 500, 500, 444, 480, 200, 480, 541,
];

const TIMES_BOLD_ASCII: [u16; 95] = [
    250, 333, 555, 500, 500, 1000, 833, 278, 333, 333, 500, 570, 250, 333, 250, 278, 500, 500, 500,
    500, 500, 500, 500, 500, 500, 500, 333, 333, 570, 570, 570, 500, 930, 722, 667, 722, 722, 667,
    611, 778, 778, 389, 500, 778, 667, 944, 722, 778, 611, 778, 722, 556, 667, 722, 722, 1000, 722,
    722, 667, 333, 278, 333, 581, 500, 333, 500, 556, 444, 556, 444, 333, 500, 556, 278, 333, 556,
    278, 833, 556, 500, 556, 556, 444, 389, 333, 556, 500, 722, 500, 500, 444, 394, 220, 394, 520,
];

const TIMES_ITALIC_ASCII: [u16; 95] = [
    250, 333, 420, 500, 500, 833, 778, 214, 333, 333, 500, 675, 250, 333, 250, 278, 500, 500, 500,
    500, 500, 500, 500, 500, 500, 500, 333, 333, 675, 675, 675, 500, 920, 611, 611, 667, 722, 611,
    611, 722, 722, 333, 444, 667, 556, 833, 667, 722, 611, 722, 611, 500, 556, 722, 611, 833, 611,
    556, 556, 389, 278, 389, 422, 500, 333, 500, 500, 444, 500, 444, 278, 500, 500, 278, 278, 444,
    278, 722, 500, 500, 500, 500, 389, 389, 278, 500, 444, 667, 444, 444, 389, 400, 275, 400, 541,
];

const TIMES_BOLD_ITALIC_ASCII: [u16; 95] = [
    250, 389, 555, 500, 500, 833, 778, 278, 333, 333, 500, 570, 250, 333, 250, 278, 500, 500, 500,
    500, 500, 500, 500, 500, 500, 500, 333, 333, 570, 570, 570, 500, 832, 667, 667, 667, 722, 667,
    667, 722, 778, 389, 500, 667, 611, 889, 722, 722, 611, 722, 667, 556, 611, 722, 667, 889, 667,
    611, 611, 333, 278, 333, 570, 500, 333, 500, 500, 444, 500, 444, 333, 500, 556, 278, 278, 500,
    278, 778, 556, 500, 500, 500, 389, 389, 278, 556, 444, 667, 500, 444, 389, 348, 220, 348, 570,
];

/// Exact Adobe Core 14 AFM advance widths (1000-em units) for `Std14Font::Symbol`.
fn symbol_afm_width_1000(ch: char) -> Option<f32> {
    let w: u16 = match ch {
        ' ' => 250,
        '!' => 333,
        '\u{2200}' => 713, // universal
        '#' => 500,
        '\u{2203}' => 549, // existential
        '%' => 833,
        '&' => 778,
        '\u{220B}' => 439, // suchthat
        '(' | ')' => 333,
        '\u{2217}' => 500, // asteriskmath
        '+' => 549,
        ',' | '.' => 250,
        '\u{2212}' => 549, // minus
        '/' | ':' | ';' => 278,
        '0'..='9' => 500,
        '<' | '=' | '>' => 549,
        '?' => 444,
        '\u{2245}' => 549,              // congruent
        '\u{0391}' => 722,              // Alpha
        '\u{0392}' => 667,              // Beta
        '\u{03A7}' => 722,              // Chi
        '\u{0394}' | '\u{2206}' => 612, // Delta
        '\u{0395}' => 611,              // Epsilon
        '\u{03A6}' => 763,              // Phi
        '\u{0393}' => 603,              // Gamma
        '\u{0397}' => 722,              // Eta
        '\u{0399}' => 333,              // Iota
        '\u{03D1}' => 631,              // theta1
        '\u{039A}' => 722,              // Kappa
        '\u{039B}' => 686,              // Lambda
        '\u{039C}' => 889,              // Mu
        '\u{039D}' => 722,              // Nu
        '\u{039F}' => 722,              // Omicron
        '\u{03A0}' => 768,              // Pi
        '\u{0398}' => 741,              // Theta
        '\u{03A1}' => 556,              // Rho
        '\u{03A3}' => 592,              // Sigma
        '\u{03A4}' => 611,              // Tau
        '\u{03A5}' => 690,              // Upsilon
        '\u{03C2}' => 439,              // sigma1
        '\u{03A9}' | '\u{2126}' => 768, // Omega
        '\u{039E}' => 645,              // Xi
        '\u{03A8}' => 795,              // Psi
        '\u{0396}' => 611,              // Zeta
        '[' | ']' => 333,
        '\u{2234}' => 863, // therefore
        '\u{22A5}' => 658, // perpendicular
        '_' | '\u{203E}' => 500,
        '\u{03B1}' => 631,              // alpha
        '\u{03B2}' => 549,              // beta
        '\u{03C7}' => 549,              // chi
        '\u{03B4}' => 494,              // delta
        '\u{03B5}' => 439,              // epsilon
        '\u{03C6}' | '\u{03D5}' => 521, // phi / phi1
        '\u{03B3}' => 411,              // gamma
        '\u{03B7}' => 603,              // eta
        '\u{03B9}' => 329,              // iota
        '\u{03BA}' => 549,              // kappa
        '\u{03BB}' => 549,              // lambda
        '\u{03BC}' | '\u{00B5}' => 576, // mu
        '\u{03BD}' => 521,              // nu
        '\u{03BF}' => 549,              // omicron
        '\u{03C0}' => 549,              // pi
        '\u{03B8}' => 521,              // theta
        '\u{03C1}' => 549,              // rho
        '\u{03C3}' => 603,              // sigma
        '\u{03C4}' => 439,              // tau
        '\u{03C5}' => 576,              // upsilon
        '\u{03D6}' => 713,              // omega1
        '\u{03C9}' => 686,              // omega
        '\u{03BE}' => 493,              // xi
        '\u{03C8}' => 686,              // psi
        '\u{03B6}' => 494,              // zeta
        '{' | '}' => 480,
        '|' => 200,
        '\u{223C}' => 549,                                        // similar
        '\u{20AC}' => 750,                                        // Euro
        '\u{03D2}' => 620,                                        // Upsilon1
        '\u{2032}' => 247,                                        // minute
        '\u{2264}' => 549,                                        // lessequal
        '\u{2044}' => 167,                                        // fraction
        '\u{221E}' => 713,                                        // infinity
        '\u{0192}' => 500,                                        // florin
        '\u{2663}' | '\u{2666}' | '\u{2665}' | '\u{2660}' => 753, // club/diamond/heart/spade
        '\u{2194}' | '\u{21D4}' => 1042,                          // arrowboth / arrowdblboth
        '\u{2190}' | '\u{2192}' | '\u{21D0}' | '\u{21D2}' => 987, // left/right arrows
        '\u{2191}' | '\u{2193}' | '\u{21D1}' | '\u{21D3}' => 603, // up/down arrows
        '\u{00B0}' => 400,                                        // degree
        '\u{00B1}' => 549,                                        // plusminus
        '\u{2033}' => 411,                                        // second
        '\u{2265}' => 549,                                        // greaterequal
        '\u{00D7}' => 549,                                        // multiply
        '\u{221D}' => 713,                                        // proportional
        '\u{2202}' => 494,                                        // partialdiff
        '\u{2022}' => 460,                                        // bullet
        '\u{00F7}' => 549,                                        // divide
        '\u{2260}' => 549,                                        // notequal
        '\u{2261}' => 549,                                        // equivalence
        '\u{2248}' => 549,                                        // approxequal
        '\u{2026}' => 1000,                                       // ellipsis
        '\u{23D0}' => 603,                                        // arrowvertex
        '\u{23AF}' => 1000,                                       // arrowhorizex
        '\u{21B5}' => 658,                                        // carriagereturn
        '\u{2135}' => 823,                                        // aleph
        '\u{2111}' => 686,                                        // Ifraktur
        '\u{211C}' => 795,                                        // Rfraktur
        '\u{2118}' => 987,                                        // weierstrass
        '\u{2297}' | '\u{2295}' => 768,                           // circlemultiply / circleplus
        '\u{2205}' => 823,                                        // emptyset
        '\u{2229}' | '\u{222A}' => 768,                           // intersection / union
        '\u{2283}' | '\u{2287}' | '\u{2284}' | '\u{2282}' | '\u{2286}' | '\u{2208}'
        | '\u{2209}' => 713,
        '\u{2220}' => 768,                                        // angle
        '\u{2207}' => 713,                                        // gradient
        '\u{00AE}' | '\u{00A9}' => 790,                           // registered / copyright
        '\u{2122}' => 890,                                        // trademark
        '\u{220F}' => 823,                                        // product
        '\u{221A}' => 549,                                        // radical
        '\u{22C5}' => 250,                                        // dotmath
        '\u{00AC}' => 713,                                        // logicalnot
        '\u{2227}' | '\u{2228}' => 603,                           // logicaland / logicalor
        '\u{25CA}' => 494,                                        // lozenge
        '\u{2329}' | '\u{232A}' | '\u{27E8}' | '\u{27E9}' => 329, // angleleft / angleright
        '\u{2211}' => 713,                                        // summation
        '\u{222B}' => 274,                                        // integral
        '\u{2320}' | '\u{2321}' => 686,                           // integraltp / integralbt
        '\u{23AE}' => 686,                                        // integralex
        '\u{239B}'..='\u{23AD}' => 384,                           // paren/bracket/brace pieces
        _ => return None,
    };
    Some(w as f32)
}

/// Exact Adobe Core 14 AFM advance widths (1000-em units) for `Std14Font::ZapfDingbats`.
fn zapf_dingbats_afm_width_1000(ch: char) -> Option<f32> {
    let w: u16 = match ch {
        ' ' => 278,
        '\u{2701}' => 974,
        '\u{2702}' => 961,
        '\u{2703}' => 974,
        '\u{2704}' => 980,
        '\u{260E}' => 719,
        '\u{2706}' => 789,
        '\u{2707}' => 790,
        '\u{2708}' => 791,
        '\u{2709}' => 690,
        '\u{261B}' => 960,
        '\u{261E}' => 939,
        '\u{270C}' => 549,
        '\u{270D}' => 855,
        '\u{270E}' => 911,
        '\u{270F}' => 933,
        '\u{2710}' => 911,
        '\u{2711}' => 945,
        '\u{2712}' => 974,
        '\u{2713}' => 755,
        '\u{2714}' => 846,
        '\u{2715}' => 762,
        '\u{2716}' => 761,
        '\u{2717}' => 571,
        '\u{2718}' => 677,
        '\u{2719}' => 763,
        '\u{271A}' => 760,
        '\u{271B}' => 759,
        '\u{271C}' => 754,
        '\u{271D}' => 494,
        '\u{271E}' => 552,
        '\u{271F}' => 537,
        '\u{2720}' => 577,
        '\u{2721}' => 692,
        '\u{2722}' => 786,
        '\u{2723}' | '\u{2724}' => 788,
        '\u{2725}' => 790,
        '\u{2726}' => 793,
        '\u{2727}' => 794,
        '\u{2605}' => 816,
        '\u{2729}' => 823,
        '\u{272A}' => 789,
        '\u{272B}' => 841,
        '\u{272C}' => 823,
        '\u{272D}' => 833,
        '\u{272E}' => 816,
        '\u{272F}' => 831,
        '\u{2730}' => 923,
        '\u{2731}' => 744,
        '\u{2732}' => 723,
        '\u{2733}' => 749,
        '\u{2734}' => 790,
        '\u{2735}' => 792,
        '\u{2736}' => 695,
        '\u{2737}' => 776,
        '\u{2738}' => 768,
        '\u{2739}' => 792,
        '\u{273A}' => 759,
        '\u{273B}' => 707,
        '\u{273C}' => 708,
        '\u{273D}' => 682,
        '\u{273E}' => 701,
        '\u{273F}' => 826,
        '\u{2740}' => 815,
        '\u{2741}' | '\u{2742}' => 789,
        '\u{2743}' => 707,
        '\u{2744}' => 687,
        '\u{2745}' => 696,
        '\u{2746}' => 689,
        '\u{2747}' => 786,
        '\u{2748}' => 787,
        '\u{2749}' => 713,
        '\u{274A}' => 791,
        '\u{274B}' => 785,
        '\u{25CF}' => 791,
        '\u{274D}' => 873,
        '\u{25A0}' => 761,
        '\u{274F}' | '\u{2750}' => 762,
        '\u{2751}' | '\u{2752}' => 759,
        '\u{25B2}' | '\u{25BC}' => 892,
        '\u{25C6}' => 788,
        '\u{2756}' => 784,
        '\u{25D7}' => 438,
        '\u{2758}' => 138,
        '\u{2759}' => 277,
        '\u{275A}' => 415,
        '\u{275B}' | '\u{275C}' => 392,
        '\u{275D}' | '\u{275E}' => 668,
        '\u{2761}' => 732,
        '\u{2762}' | '\u{2763}' => 544,
        '\u{2764}' => 910,
        '\u{2765}' => 667,
        '\u{2766}' | '\u{2767}' => 760,
        '\u{2663}' => 776,
        '\u{2666}' => 595,
        '\u{2665}' => 694,
        '\u{2660}' => 626,
        '\u{2460}'..='\u{2469}'
        | '\u{2776}'..='\u{277F}'
        | '\u{2780}'..='\u{2789}'
        | '\u{278A}'..='\u{2793}' => 788,
        '\u{2794}' => 894,
        '\u{2192}' => 838,
        '\u{2194}' => 1016,
        '\u{2195}' => 458,
        '\u{2798}'..='\u{27AF}' => 748,
        '\u{27B1}'..='\u{27BE}' => 927,
        _ => return None,
    };
    Some(w as f32)
}

/// Returns the exact Adobe Standard-14 AFM advance width (in 1000-em units) for `ch`.
pub fn std14_width_1000(font: Std14Font, ch: char) -> f32 {
    if matches!(
        font,
        Std14Font::Courier
            | Std14Font::CourierBold
            | Std14Font::CourierOblique
            | Std14Font::CourierBoldOblique
    ) {
        return 600.0;
    }

    if font == Std14Font::Symbol {
        if let Some(w) = symbol_afm_width_1000(ch) {
            return w;
        }
    } else if font == Std14Font::ZapfDingbats {
        if let Some(w) = zapf_dingbats_afm_width_1000(ch) {
            return w;
        }
    }

    let cp = ch as u32;
    if (32..=126).contains(&cp) {
        let idx = (cp - 32) as usize;
        let table = match font {
            Std14Font::Helvetica | Std14Font::HelveticaOblique => &HELVETICA_ASCII,
            Std14Font::HelveticaBold | Std14Font::HelveticaBoldOblique => &HELVETICA_BOLD_ASCII,
            Std14Font::TimesRoman => &TIMES_ROMAN_ASCII,
            Std14Font::TimesBold => &TIMES_BOLD_ASCII,
            Std14Font::TimesItalic => &TIMES_ITALIC_ASCII,
            Std14Font::TimesBoldItalic => &TIMES_BOLD_ITALIC_ASCII,
            _ => &HELVETICA_ASCII,
        };
        return table[idx] as f32;
    }

    if ch == '\u{00A0}' {
        return std14_width_1000(font, ' ');
    }

    if cp > 0x7E && !matches!(font, Std14Font::Symbol | Std14Font::ZapfDingbats) {
        if let Some(face) = bundled_font_face(BundledFont::Std14(font)) {
            if let Some(gid) = face.glyph_index(ch).filter(|g| g.0 != 0) {
                if let Some(w) = face.glyph_hor_advance(gid) {
                    let upem = f32::from(face.units_per_em().max(1));
                    return f32::from(w) * 1000.0 / upem;
                }
            }
        }
    }

    // Extended WinAnsi / typographic punctuation fallback for Symbol, ZapfDingbats, or unmapped code points
    match ch {
        '\u{2013}' => 556.0,                           // en dash
        '\u{2014}' => 1000.0,                          // em dash
        '\u{2018}' | '\u{2019}' | '\u{201A}' => 222.0, // single curly quotes
        '\u{201C}' | '\u{201D}' | '\u{201E}' => 333.0, // double curly quotes
        '\u{2022}' => 350.0,                           // bullet
        '\u{2026}' => 1000.0,                          // ellipsis
        '\u{20AC}' => 556.0,                           // Euro
        '\u{2122}' => 1000.0,                          // trademark
        '\u{FB01}' => std14_width_1000(font, 'f') + std14_width_1000(font, 'i'), // fi
        '\u{FB02}' => std14_width_1000(font, 'f') + std14_width_1000(font, 'l'), // fl
        _ => {
            // Map accented Latin-1 characters to their base ASCII glyph width
            if let Some(base) = strip_latin1_accent(ch) {
                std14_width_1000(font, base)
            } else {
                556.0
            }
        }
    }
}

/// Fallback AFM width lookup when a font is neither embedded nor explicitly named as Standard-14.
pub fn fallback_std14_for_style(
    is_serif: bool,
    is_mono: bool,
    is_bold: bool,
    is_italic: bool,
) -> Std14Font {
    if is_mono {
        match (is_bold, is_italic) {
            (true, true) => Std14Font::CourierBoldOblique,
            (true, false) => Std14Font::CourierBold,
            (false, true) => Std14Font::CourierOblique,
            (false, false) => Std14Font::Courier,
        }
    } else if is_serif {
        match (is_bold, is_italic) {
            (true, true) => Std14Font::TimesBoldItalic,
            (true, false) => Std14Font::TimesBold,
            (false, true) => Std14Font::TimesItalic,
            (false, false) => Std14Font::TimesRoman,
        }
    } else {
        match (is_bold, is_italic) {
            (true, true) => Std14Font::HelveticaBoldOblique,
            (true, false) => Std14Font::HelveticaBold,
            (false, true) => Std14Font::HelveticaOblique,
            (false, false) => Std14Font::Helvetica,
        }
    }
}

/// Shared monospace family classifier that matches genuine monospace font names
/// (`Mono`, `Courier`, `Consolas`, `Menlo`, `FiraCode`, `SourceCodePro`) while
/// rejecting proportional names containing `"unicode"` or `"encode"` (e.g.
/// `ArialUnicodeMS`, `LucidaSansUnicode`, `EncodeSans-Regular`).
pub fn is_monospace_font_name(font_name: &str) -> bool {
    let lower = strip_subset_prefix(font_name).to_ascii_lowercase();
    lower.contains("mono")
        || lower.contains("courier")
        || lower.contains("consolas")
        || lower.contains("menlo")
        || (lower.contains("code") && !lower.contains("unicode") && !lower.contains("encode"))
}

/// Maps a user-facing font family name (`"Helvetica"`, `"Times New Roman"`, `"Courier"`, etc.)
/// plus bold/italic flags to the nearest metric-compatible `Std14Font` face.
pub fn fallback_std14_for_family(font_family: &str, is_bold: bool, is_italic: bool) -> Std14Font {
    let lower = strip_subset_prefix(font_family).to_ascii_lowercase();
    let is_mono = is_monospace_font_name(font_family);
    let is_serif = !is_mono
        && !lower.contains("sans")
        && (lower.contains("serif")
            || lower.contains("times")
            || lower.contains("georgia")
            || lower.contains("palatino")
            || lower.contains("garamond")
            || lower.contains("cambria"));
    fallback_std14_for_style(is_serif, is_mono, is_bold, is_italic)
}

/// Returns the canonical PDF Standard-14 `/BaseFont` name (e.g. `"Times-Bold"`).
pub fn std14_pdf_base_font_name(font: Std14Font) -> &'static str {
    match font {
        Std14Font::Helvetica => "Helvetica",
        Std14Font::HelveticaBold => "Helvetica-Bold",
        Std14Font::HelveticaOblique => "Helvetica-Oblique",
        Std14Font::HelveticaBoldOblique => "Helvetica-BoldOblique",
        Std14Font::TimesRoman => "Times-Roman",
        Std14Font::TimesBold => "Times-Bold",
        Std14Font::TimesItalic => "Times-Italic",
        Std14Font::TimesBoldItalic => "Times-BoldItalic",
        Std14Font::Courier => "Courier",
        Std14Font::CourierBold => "Courier-Bold",
        Std14Font::CourierOblique => "Courier-Oblique",
        Std14Font::CourierBoldOblique => "Courier-BoldOblique",
        Std14Font::Symbol => "Symbol",
        Std14Font::ZapfDingbats => "ZapfDingbats",
    }
}

/// Deterministic PDF `/Resources /Font` resource key injected by `SceneToPdfCompiler`
/// when a user types a character absent from an embedded subsetted font.
pub fn fallback_pdf_font_resource_key(font: Std14Font) -> &'static str {
    match font {
        Std14Font::Helvetica => "MattarStd_Helv",
        Std14Font::HelveticaBold => "MattarStd_HelvB",
        Std14Font::HelveticaOblique => "MattarStd_HelvI",
        Std14Font::HelveticaBoldOblique => "MattarStd_HelvBI",
        Std14Font::TimesRoman => "MattarStd_Times",
        Std14Font::TimesBold => "MattarStd_TimesB",
        Std14Font::TimesItalic => "MattarStd_TimesI",
        Std14Font::TimesBoldItalic => "MattarStd_TimesBI",
        Std14Font::Courier => "MattarStd_Cour",
        Std14Font::CourierBold => "MattarStd_CourB",
        Std14Font::CourierOblique => "MattarStd_CourI",
        Std14Font::CourierBoldOblique => "MattarStd_CourBI",
        Std14Font::Symbol | Std14Font::ZapfDingbats => "MattarStd_Helv",
    }
}

/// Maps a `MattarStd_*` resource key back to its Standard-14 `Std14Font` enum variant.
pub fn std14_from_fallback_resource_key(key: &str) -> Option<Std14Font> {
    let stripped = strip_form_prefix(key);
    match stripped.split('.').next()? {
        "MattarStd_Helv" => Some(Std14Font::Helvetica),
        "MattarStd_HelvB" => Some(Std14Font::HelveticaBold),
        "MattarStd_HelvI" => Some(Std14Font::HelveticaOblique),
        "MattarStd_HelvBI" => Some(Std14Font::HelveticaBoldOblique),
        "MattarStd_Times" => Some(Std14Font::TimesRoman),
        "MattarStd_TimesB" => Some(Std14Font::TimesBold),
        "MattarStd_TimesI" => Some(Std14Font::TimesItalic),
        "MattarStd_TimesBI" => Some(Std14Font::TimesBoldItalic),
        "MattarStd_Cour" => Some(Std14Font::Courier),
        "MattarStd_CourB" => Some(Std14Font::CourierBold),
        "MattarStd_CourI" => Some(Std14Font::CourierOblique),
        "MattarStd_CourBI" => Some(Std14Font::CourierBoldOblique),
        _ => None,
    }
}

fn strip_form_prefix(key: &str) -> &str {
    if let Some(rest) = key.strip_prefix("__fx") {
        if let Some(idx) = rest.find("__") {
            return &rest[idx + 2..];
        }
    }
    key
}

pub fn fallback_bundled_for_family(
    font_family: &str,
    is_bold: bool,
    is_italic: bool,
) -> BundledFont {
    let clean = strip_subset_prefix(strip_form_prefix(font_family));
    let lower = clean.to_ascii_lowercase();
    let norm: String = clean
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| c.to_ascii_lowercase())
        .collect();
    if lower == "inter"
        || lower.starts_with("inter ")
        || lower.starts_with("inter-")
        || lower.starts_with("inter_")
        || matches!(
            norm.as_str(),
            "inter" | "interregular" | "interbold" | "interitalic" | "interbolditalic"
        )
        || norm.starts_with("mattarinter")
    {
        return match (is_bold, is_italic) {
            (true, true) => BundledFont::InterBoldItalic,
            (true, false) => BundledFont::InterBold,
            (false, true) => BundledFont::InterItalic,
            (false, false) => BundledFont::InterRegular,
        };
    }
    if norm.starts_with("notosans") || norm.starts_with("mattarnoto") {
        return if is_bold {
            BundledFont::NotoSansBold
        } else {
            BundledFont::NotoSansRegular
        };
    }
    BundledFont::Std14(fallback_std14_for_family(font_family, is_bold, is_italic))
}

pub fn match_bundled_font(base_font: &str) -> Option<BundledFont> {
    let clean = strip_subset_prefix(strip_form_prefix(base_font));
    let norm: String = clean
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| c.to_ascii_lowercase())
        .collect();
    match norm.as_str() {
        "inter" | "interregular" | "intervariable" => Some(BundledFont::InterRegular),
        "interbold" => Some(BundledFont::InterBold),
        "interitalic" | "interoblique" => Some(BundledFont::InterItalic),
        "interbolditalic" | "interboldoblique" => Some(BundledFont::InterBoldItalic),
        "notosans" | "notosansregular" | "notosansitalic" | "notosansoblique" => {
            Some(BundledFont::NotoSansRegular)
        }
        "notosansbold" | "notosansbolditalic" | "notosansboldoblique" => {
            Some(BundledFont::NotoSansBold)
        }
        _ => match_std14(clean).map(BundledFont::Std14),
    }
}

pub(crate) fn bundled_font_ttf_bytes(font: BundledFont) -> &'static [u8] {
    match font {
        BundledFont::Std14(s) => bundled_ttf_bytes(Some(s), false, false, false, false),
        BundledFont::InterRegular => INTER_REG,
        BundledFont::InterBold => INTER_BOLD,
        BundledFont::InterItalic => INTER_ITALIC,
        BundledFont::InterBoldItalic => INTER_BOLD_ITALIC,
        BundledFont::NotoSansRegular => NOTO_SANS_REG,
        BundledFont::NotoSansBold => NOTO_SANS_BOLD,
    }
}

/// One cache slot per `BundledFont` variant (14 Standard-14 + Inter/Noto styles).
const BUNDLED_FACE_SLOTS: usize = 20;

#[inline]
fn bundled_face_slot(font: BundledFont) -> usize {
    match font {
        BundledFont::Std14(s) => match s {
            Std14Font::Helvetica => 0,
            Std14Font::HelveticaBold => 1,
            Std14Font::HelveticaOblique => 2,
            Std14Font::HelveticaBoldOblique => 3,
            Std14Font::TimesRoman => 4,
            Std14Font::TimesBold => 5,
            Std14Font::TimesItalic => 6,
            Std14Font::TimesBoldItalic => 7,
            Std14Font::Courier => 8,
            Std14Font::CourierBold => 9,
            Std14Font::CourierOblique => 10,
            Std14Font::CourierBoldOblique => 11,
            Std14Font::Symbol => 12,
            Std14Font::ZapfDingbats => 13,
        },
        BundledFont::InterRegular => 14,
        BundledFont::InterBold => 15,
        BundledFont::InterItalic => 16,
        BundledFont::InterBoldItalic => 17,
        BundledFont::NotoSansRegular => 18,
        BundledFont::NotoSansBold => 19,
    }
}

/// Returns the parsed bundled TTF face, cached per `BundledFont`.
///
/// The bytes are `include_bytes!` statics, so every cached `Face<'static>` borrows immutable
/// program data and the cache stays bounded to one face per bundled font (max 20 slots).
pub(crate) fn bundled_font_face(
    font: BundledFont,
) -> Option<&'static rustybuzz::ttf_parser::Face<'static>> {
    static FACES: OnceLock<Vec<OnceLock<Option<rustybuzz::ttf_parser::Face<'static>>>>> =
        OnceLock::new();
    let faces = FACES.get_or_init(|| (0..BUNDLED_FACE_SLOTS).map(|_| OnceLock::new()).collect());
    faces[bundled_face_slot(font)]
        .get_or_init(|| rustybuzz::ttf_parser::Face::parse(bundled_font_ttf_bytes(font), 0).ok())
        .as_ref()
}

pub fn bundled_pdf_font_resource_key(font: BundledFont) -> &'static str {
    match font {
        BundledFont::Std14(s) => fallback_pdf_font_resource_key(s),
        BundledFont::InterRegular => "MattarInter_Reg",
        BundledFont::InterBold => "MattarInter_Bold",
        BundledFont::InterItalic => "MattarInter_Ital",
        BundledFont::InterBoldItalic => "MattarInter_BoldItal",
        BundledFont::NotoSansRegular => "MattarNoto_Reg",
        BundledFont::NotoSansBold => "MattarNoto_Bold",
    }
}

pub fn bundled_pdf_base_font_name(font: BundledFont) -> &'static str {
    match font {
        BundledFont::Std14(s) => std14_pdf_base_font_name(s),
        BundledFont::InterRegular => "Inter-Regular",
        BundledFont::InterBold => "Inter-Bold",
        BundledFont::InterItalic => "Inter-Italic",
        BundledFont::InterBoldItalic => "Inter-BoldItalic",
        BundledFont::NotoSansRegular => "NotoSans-Regular",
        BundledFont::NotoSansBold => "NotoSans-Bold",
    }
}

pub fn bundled_from_fallback_resource_key(key: &str) -> Option<BundledFont> {
    let stripped = strip_form_prefix(key);
    let base = stripped.split('.').next()?;
    match base {
        "MattarInter_Reg" => Some(BundledFont::InterRegular),
        "MattarInter_Bold" => Some(BundledFont::InterBold),
        "MattarInter_Ital" => Some(BundledFont::InterItalic),
        "MattarInter_BoldItal" => Some(BundledFont::InterBoldItalic),
        "MattarNoto_Reg" => Some(BundledFont::NotoSansRegular),
        "MattarNoto_Bold" => Some(BundledFont::NotoSansBold),
        _ => std14_from_fallback_resource_key(base).map(BundledFont::Std14),
    }
}

pub fn bundled_width_1000(font: BundledFont, ch: char) -> f32 {
    if let BundledFont::Std14(s) = font {
        return std14_width_1000(s, ch);
    }
    let Some(slot) = bundled_nonstd14_slot(font) else {
        return 556.0;
    };
    let cache = bundled_width_cache();
    let key = ch as u32;
    let Ok(mut cache) = cache[slot].lock() else {
        return compute_bundled_width_1000(font, ch);
    };
    if let Some(&w) = cache.get(&key) {
        return w;
    }
    let width = compute_bundled_width_1000(font, ch);
    if cache.len() >= MAX_BUNDLED_WIDTH_CACHE_ENTRIES {
        cache.clear();
    }
    cache.insert(key, width);
    width
}

/// Bounded per-face memoization of bundled advance widths (only the 6 Inter/Noto faces).
static BUNDLED_WIDTH_CACHE: OnceLock<[Mutex<HashMap<u32, f32>>; 6]> = OnceLock::new();
const MAX_BUNDLED_WIDTH_CACHE_ENTRIES: usize = 2048;

#[inline]
fn bundled_width_cache() -> &'static [Mutex<HashMap<u32, f32>>; 6] {
    BUNDLED_WIDTH_CACHE.get_or_init(|| std::array::from_fn(|_| Mutex::new(HashMap::new())))
}

#[inline]
fn bundled_nonstd14_slot(font: BundledFont) -> Option<usize> {
    match font {
        BundledFont::InterRegular => Some(0),
        BundledFont::InterBold => Some(1),
        BundledFont::InterItalic => Some(2),
        BundledFont::InterBoldItalic => Some(3),
        BundledFont::NotoSansRegular => Some(4),
        BundledFont::NotoSansBold => Some(5),
        BundledFont::Std14(_) => None,
    }
}

fn compute_bundled_width_1000(font: BundledFont, ch: char) -> f32 {
    let eff_ch = if ch == '\t' { ' ' } else { ch };
    if let Some(face) = bundled_font_face(font) {
        let upem = f32::from(face.units_per_em().max(1));
        if let Some(w) = face
            .glyph_index(eff_ch)
            .and_then(|gid| face.glyph_hor_advance(gid))
        {
            return f32::from(w) * 1000.0 / upem;
        }
    }
    556.0
}

pub fn bundled_font_style_flags(font: BundledFont) -> (bool, bool, bool, bool) {
    match font {
        BundledFont::InterRegular | BundledFont::NotoSansRegular => (false, false, false, false),
        BundledFont::InterBold | BundledFont::NotoSansBold => (false, false, true, false),
        BundledFont::InterItalic => (false, false, false, true),
        BundledFont::InterBoldItalic => (false, false, true, true),
        BundledFont::Std14(s) => match s {
            Std14Font::Helvetica | Std14Font::Symbol | Std14Font::ZapfDingbats => {
                (false, false, false, false)
            }
            Std14Font::HelveticaBold => (false, false, true, false),
            Std14Font::HelveticaOblique => (false, false, false, true),
            Std14Font::HelveticaBoldOblique => (false, false, true, true),
            Std14Font::TimesRoman => (true, false, false, false),
            Std14Font::TimesBold => (true, false, true, false),
            Std14Font::TimesItalic => (true, false, false, true),
            Std14Font::TimesBoldItalic => (true, false, true, true),
            Std14Font::Courier => (false, true, false, false),
            Std14Font::CourierBold => (false, true, true, false),
            Std14Font::CourierOblique => (false, true, false, true),
            Std14Font::CourierBoldOblique => (false, true, true, true),
        },
    }
}

pub fn bundled_with_style(font: BundledFont, bold: bool, italic: bool) -> BundledFont {
    match font {
        BundledFont::InterRegular
        | BundledFont::InterBold
        | BundledFont::InterItalic
        | BundledFont::InterBoldItalic => match (bold, italic) {
            (true, true) => BundledFont::InterBoldItalic,
            (true, false) => BundledFont::InterBold,
            (false, true) => BundledFont::InterItalic,
            (false, false) => BundledFont::InterRegular,
        },
        BundledFont::NotoSansRegular | BundledFont::NotoSansBold => {
            if bold {
                BundledFont::NotoSansBold
            } else {
                BundledFont::NotoSansRegular
            }
        }
        BundledFont::Std14(s) => {
            let (is_serif, is_mono, _, _) = bundled_font_style_flags(BundledFont::Std14(s));
            BundledFont::Std14(fallback_std14_for_style(is_serif, is_mono, bold, italic))
        }
    }
}

fn strip_latin1_accent(ch: char) -> Option<char> {
    match ch {
        'À' | 'Á' | 'Â' | 'Ã' | 'Ä' | 'Å' => Some('A'),
        'à' | 'á' | 'â' | 'ã' | 'ä' | 'å' => Some('a'),
        'Ç' => Some('C'),
        'ç' => Some('c'),
        'È' | 'É' | 'Ê' | 'Ë' => Some('E'),
        'è' | 'é' | 'ê' | 'ë' => Some('e'),
        'Ì' | 'Í' | 'Î' | 'Ï' => Some('I'),
        'ì' | 'í' | 'î' | 'ï' => Some('i'),
        'Ñ' => Some('N'),
        'ñ' => Some('n'),
        'Ò' | 'Ó' | 'Ô' | 'Õ' | 'Ö' | 'Ø' => Some('O'),
        'ò' | 'ó' | 'ô' | 'õ' | 'ö' | 'ø' => Some('o'),
        'Ù' | 'Ú' | 'Û' | 'Ü' => Some('U'),
        'ù' | 'ú' | 'û' | 'ü' => Some('u'),
        'Ý' | 'Ÿ' => Some('Y'),
        'ý' | 'ÿ' => Some('y'),
        _ => None,
    }
}

/// Returns true if `ch` is a valid printable/whitespace Unicode scalar for PDF text
/// (rejecting U+FFFD, ASCII controls except `\t` and `\n`, C1 controls, noncharacters,
/// and legacy Microsoft Symbol PUA `U+F000..=U+F0FF`).
pub fn is_valid_pdf_unicode_char(ch: char) -> bool {
    let cp = ch as u32;
    if ch == char::REPLACEMENT_CHARACTER {
        return false;
    }
    if cp <= 0x1F && ch != '\t' && ch != '\n' {
        return false;
    }
    if (0x7F..=0x9F).contains(&cp) {
        return false;
    }
    if (0xF000..=0xF0FF).contains(&cp) {
        return false;
    }
    if (0xFDD0..=0xFDEF).contains(&cp) || (cp & 0xFFFF) >= 0xFFFE {
        return false;
    }
    true
}

/// Returns true if `ch` falls in any Unicode Private Use Area.
pub fn is_pua_char(ch: char) -> bool {
    matches!(
        ch as u32,
        0xE000..=0xF8FF | 0xF0000..=0xFFFFD | 0x100000..=0x10FFFD
    )
}

/// Returns the low byte `0x00..=0xFF` when `ch` is in the legacy Microsoft Symbol PUA (`U+F000..=U+F0FF`).
pub fn ms_symbol_pua_byte(ch: char) -> Option<u8> {
    let cp = ch as u32;
    if (0xF000..=0xF0FF).contains(&cp) {
        Some((cp - 0xF000) as u8)
    } else {
        None
    }
}

/// Decodes a byte under PDF WinAnsiEncoding (ISO 32000-1 Annex D.2).
pub fn decode_winansi_opt(byte: u8) -> Option<char> {
    match byte {
        0..=0x1F => None,
        // Annex D.2 assigns bullet to otherwise unused codes above 0o40.
        0x7F | 0x81 | 0x8D | 0x8F | 0x90 | 0x9D => Some('\u{2022}'),
        _ => Some(decode_winansi(byte)),
    }
}

/// Decodes a byte under PDF MacRomanEncoding, returning `None` for unassigned/control slots.
pub fn decode_macroman_opt(byte: u8) -> Option<char> {
    if byte < 0x20 || byte == 0x7F {
        return None;
    }
    Some(decode_macroman(byte))
}

/// Decodes a byte under PDF WinAnsiEncoding (Windows-1252).
pub fn decode_winansi(byte: u8) -> char {
    match byte {
        0x80 => '\u{20AC}',
        0x82 => '\u{201A}',
        0x83 => '\u{0192}',
        0x84 => '\u{201E}',
        0x85 => '\u{2026}',
        0x86 => '\u{2020}',
        0x87 => '\u{2021}',
        0x88 => '\u{02C6}',
        0x89 => '\u{2030}',
        0x8A => '\u{0160}',
        0x8B => '\u{2039}',
        0x8C => '\u{0152}',
        0x8E => '\u{017D}',
        0x91 => '\u{2018}',
        0x92 => '\u{2019}',
        0x93 => '\u{201C}',
        0x94 => '\u{201D}',
        0x95 => '\u{2022}',
        0x96 => '\u{2013}',
        0x97 => '\u{2014}',
        0x98 => '\u{02DC}',
        0x99 => '\u{2122}',
        0x9A => '\u{0161}',
        0x9B => '\u{203A}',
        0x9C => '\u{0153}',
        0x9E => '\u{017E}',
        0x9F => '\u{0178}',
        other => other as char,
    }
}

/// Encodes a Unicode character into WinAnsiEncoding (Windows-1252), if representable.
pub fn encode_winansi(ch: char) -> Option<u8> {
    let cp = ch as u32;
    if cp < 0x80 || (0xA0..=0xFF).contains(&cp) {
        return Some(cp as u8);
    }
    match ch {
        '\u{20AC}' => Some(0x80),
        '\u{201A}' => Some(0x82),
        '\u{0192}' => Some(0x83),
        '\u{201E}' => Some(0x84),
        '\u{2026}' => Some(0x85),
        '\u{2020}' => Some(0x86),
        '\u{2021}' => Some(0x87),
        '\u{02C6}' => Some(0x88),
        '\u{2030}' => Some(0x89),
        '\u{0160}' => Some(0x8A),
        '\u{2039}' => Some(0x8B),
        '\u{0152}' => Some(0x8C),
        '\u{017D}' => Some(0x8E),
        '\u{2018}' => Some(0x91),
        '\u{2019}' => Some(0x92),
        '\u{201C}' => Some(0x93),
        '\u{201D}' => Some(0x94),
        '\u{2022}' => Some(0x95),
        '\u{2013}' => Some(0x96),
        '\u{2014}' => Some(0x97),
        '\u{02DC}' => Some(0x98),
        '\u{2122}' => Some(0x99),
        '\u{0161}' => Some(0x9A),
        '\u{203A}' => Some(0x9B),
        '\u{0153}' => Some(0x9C),
        '\u{017E}' => Some(0x9E),
        '\u{0178}' => Some(0x9F),
        _ => None,
    }
}

/// Decodes a byte under PDF MacRomanEncoding.
pub fn decode_macroman(byte: u8) -> char {
    if byte < 0x80 {
        return byte as char;
    }
    const TABLE: [char; 128] = [
        'Ä', 'Å', 'Ç', 'É', 'Ñ', 'Ö', 'Ü', 'á', 'à', 'â', 'ä', 'ã', 'å', 'ç', 'é', 'è', 'ê', 'ë',
        'í', 'ì', 'î', 'ï', 'ñ', 'ó', 'ò', 'ô', 'ö', 'õ', 'ú', 'ù', 'û', 'ü', '†', '°', '¢', '£',
        '§', '•', '¶', 'ß', '®', '©', '™', '´', '¨', '≠', 'Æ', 'Ø', '∞', '±', '≤', '≥', '¥', 'µ',
        '∂', '∑', '∏', 'π', '∫', 'ª', 'º', 'Ω', 'æ', 'ø', '¿', '¡', '¬', '√', 'ƒ', '≈', '∆', '«',
        '»', '…', '\u{00A0}', 'À', 'Ã', 'Õ', 'Œ', 'œ', '–', '—', '“', '”', '‘', '’', '÷', '◊', 'ÿ',
        'Ÿ', '⁄', '€', '‹', '›', 'ﬁ', 'ﬂ', '‡', '·', '‚', '„', '‰', 'Â', 'Ê', 'Á', 'Ë', 'È', 'Í',
        'Î', 'Ï', 'Ì', 'Ó', 'Ô', '\u{F8FF}', 'Ò', 'Ú', 'Û', 'Ù', 'ı', 'ˆ', '˜', '¯', '˘', '˙', '˚',
        '¸', '˝', '˛', 'ˇ',
    ];
    TABLE[(byte - 0x80) as usize]
}

/// Encodes a Unicode character into MacRomanEncoding, if representable.
pub fn encode_macroman(ch: char) -> Option<u8> {
    if (ch as u32) < 0x80 {
        return Some(ch as u8);
    }
    (0x80u8..=0xFF).find(|&byte| decode_macroman(byte) == ch)
}

/// Decodes a byte under PDF StandardEncoding (ISO 32000-1 Annex D.2), returning `None` for
/// unassigned slots.
pub fn decode_standard_encoding(byte: u8) -> Option<char> {
    standard_encoding_glyph_name(byte).and_then(glyph_name_to_char)
}

/// Returns the PostScript glyph name for `byte` in PDF StandardEncoding (ISO 32000-1 Annex D.2).
pub fn standard_encoding_glyph_name(byte: u8) -> Option<&'static str> {
    match byte {
        0x27 => Some("quoteright"),
        0x60 => Some("quoteleft"),
        0x20..=0x7E => ascii_glyph_name(byte),
        0xA1 => Some("exclamdown"),
        0xA2 => Some("cent"),
        0xA3 => Some("sterling"),
        0xA4 => Some("fraction"),
        0xA5 => Some("yen"),
        0xA6 => Some("florin"),
        0xA7 => Some("section"),
        0xA8 => Some("currency"),
        0xA9 => Some("quotesingle"),
        0xAA => Some("quotedblleft"),
        0xAB => Some("guillemotleft"),
        0xAC => Some("guilsinglleft"),
        0xAD => Some("guilsinglright"),
        0xAE => Some("fi"),
        0xAF => Some("fl"),
        0xB1 => Some("endash"),
        0xB2 => Some("dagger"),
        0xB3 => Some("daggerdbl"),
        0xB4 => Some("periodcentered"),
        0xB6 => Some("paragraph"),
        0xB7 => Some("bullet"),
        0xB8 => Some("quotesinglbase"),
        0xB9 => Some("quotedblbase"),
        0xBA => Some("quotedblright"),
        0xBB => Some("guillemotright"),
        0xBC => Some("ellipsis"),
        0xBD => Some("perthousand"),
        0xBF => Some("questiondown"),
        0xC1 => Some("grave"),
        0xC2 => Some("acute"),
        0xC3 => Some("circumflex"),
        0xC4 => Some("tilde"),
        0xC5 => Some("macron"),
        0xC6 => Some("breve"),
        0xC7 => Some("dotaccent"),
        0xC8 => Some("dieresis"),
        0xCA => Some("ring"),
        0xCB => Some("cedilla"),
        0xCD => Some("hungarumlaut"),
        0xCE => Some("ogonek"),
        0xCF => Some("caron"),
        0xD0 => Some("emdash"),
        0xE1 => Some("AE"),
        0xE3 => Some("ordfeminine"),
        0xE8 => Some("Lslash"),
        0xE9 => Some("Oslash"),
        0xEA => Some("OE"),
        0xEB => Some("ordmasculine"),
        0xF1 => Some("ae"),
        0xF5 => Some("dotlessi"),
        0xF8 => Some("lslash"),
        0xF9 => Some("oslash"),
        0xFA => Some("oe"),
        0xFB => Some("germandbls"),
        _ => None,
    }
}

/// Returns the PostScript glyph name for `byte` in PDF SymbolEncoding (ISO 32000-1 Annex D.5).
pub fn symbol_encoding_glyph_name(byte: u8) -> Option<&'static str> {
    symbol_encoding_entry(byte).map(|(name, _)| name)
}

/// Decodes a byte under PDF SymbolEncoding (ISO 32000-1 Annex D.5).
pub fn decode_symbol_encoding(byte: u8) -> Option<char> {
    symbol_encoding_entry(byte).map(|(_, ch)| ch)
}

fn symbol_encoding_entry(byte: u8) -> Option<(&'static str, char)> {
    if (0x30..=0x39).contains(&byte) {
        return Some((ascii_glyph_name(byte)?, byte as char));
    }
    match byte {
        0x20 => Some(("space", ' ')),
        0x21 => Some(("exclam", '!')),
        0x22 => Some(("universal", '\u{2200}')),
        0x23 => Some(("numbersign", '#')),
        0x24 => Some(("existential", '\u{2203}')),
        0x25 => Some(("percent", '%')),
        0x26 => Some(("ampersand", '&')),
        0x27 => Some(("suchthat", '\u{220D}')),
        0x28 => Some(("parenleft", '(')),
        0x29 => Some(("parenright", ')')),
        0x2A => Some(("asteriskmath", '\u{2217}')),
        0x2B => Some(("plus", '+')),
        0x2C => Some(("comma", ',')),
        0x2D => Some(("minus", '\u{2212}')),
        0x2E => Some(("period", '.')),
        0x2F => Some(("slash", '/')),
        0x3A => Some(("colon", ':')),
        0x3B => Some(("semicolon", ';')),
        0x3C => Some(("less", '<')),
        0x3D => Some(("equal", '=')),
        0x3E => Some(("greater", '>')),
        0x3F => Some(("question", '?')),
        0x40 => Some(("congruent", '\u{2245}')),
        0x41 => Some(("Alpha", '\u{0391}')),
        0x42 => Some(("Beta", '\u{0392}')),
        0x43 => Some(("Chi", '\u{03A7}')),
        0x44 => Some(("Delta", '\u{0394}')),
        0x45 => Some(("Epsilon", '\u{0395}')),
        0x46 => Some(("Phi", '\u{03A6}')),
        0x47 => Some(("Gamma", '\u{0393}')),
        0x48 => Some(("Eta", '\u{0397}')),
        0x49 => Some(("Iota", '\u{0399}')),
        0x4A => Some(("theta1", '\u{03D1}')),
        0x4B => Some(("Kappa", '\u{039A}')),
        0x4C => Some(("Lambda", '\u{039B}')),
        0x4D => Some(("Mu", '\u{039C}')),
        0x4E => Some(("Nu", '\u{039D}')),
        0x4F => Some(("Omicron", '\u{039F}')),
        0x50 => Some(("Pi", '\u{03A0}')),
        0x51 => Some(("Theta", '\u{0398}')),
        0x52 => Some(("Rho", '\u{03A1}')),
        0x53 => Some(("Sigma", '\u{03A3}')),
        0x54 => Some(("Tau", '\u{03A4}')),
        0x55 => Some(("Upsilon", '\u{03A5}')),
        0x56 => Some(("sigma1", '\u{03C2}')),
        0x57 => Some(("Omega", '\u{03A9}')),
        0x58 => Some(("Xi", '\u{039E}')),
        0x59 => Some(("Psi", '\u{03A8}')),
        0x5A => Some(("Zeta", '\u{0396}')),
        0x5B => Some(("bracketleft", '[')),
        0x5C => Some(("therefore", '\u{2234}')),
        0x5D => Some(("bracketright", ']')),
        0x5E => Some(("perpendicular", '\u{22A5}')),
        0x5F => Some(("underscore", '_')),
        0x60 => Some(("radicalex", '\u{203E}')),
        0x61 => Some(("alpha", '\u{03B1}')),
        0x62 => Some(("beta", '\u{03B2}')),
        0x63 => Some(("chi", '\u{03C7}')),
        0x64 => Some(("delta", '\u{03B4}')),
        0x65 => Some(("epsilon", '\u{03B5}')),
        0x66 => Some(("phi", '\u{03C6}')),
        0x67 => Some(("gamma", '\u{03B3}')),
        0x68 => Some(("eta", '\u{03B7}')),
        0x69 => Some(("iota", '\u{03B9}')),
        0x6A => Some(("phi1", '\u{03D5}')),
        0x6B => Some(("kappa", '\u{03BA}')),
        0x6C => Some(("lambda", '\u{03BB}')),
        0x6D => Some(("mu", '\u{03BC}')),
        0x6E => Some(("nu", '\u{03BD}')),
        0x6F => Some(("omicron", '\u{03BF}')),
        0x70 => Some(("pi", '\u{03C0}')),
        0x71 => Some(("theta", '\u{03B8}')),
        0x72 => Some(("rho", '\u{03C1}')),
        0x73 => Some(("sigma", '\u{03C3}')),
        0x74 => Some(("tau", '\u{03C4}')),
        0x75 => Some(("upsilon", '\u{03C5}')),
        0x76 => Some(("omega1", '\u{03D6}')),
        0x77 => Some(("omega", '\u{03C9}')),
        0x78 => Some(("xi", '\u{03BE}')),
        0x79 => Some(("psi", '\u{03C8}')),
        0x7A => Some(("zeta", '\u{03B6}')),
        0x7B => Some(("braceleft", '{')),
        0x7C => Some(("bar", '|')),
        0x7D => Some(("braceright", '}')),
        0x7E => Some(("similar", '\u{223C}')),
        0xA0 => Some(("Euro", '\u{20AC}')),
        0xA1 => Some(("Upsilon1", '\u{03D2}')),
        0xA2 => Some(("minute", '\u{2032}')),
        0xA3 => Some(("lessequal", '\u{2264}')),
        0xA4 => Some(("fraction", '\u{2044}')),
        0xA5 => Some(("infinity", '\u{221E}')),
        0xA6 => Some(("florin", '\u{0192}')),
        0xA7 => Some(("club", '\u{2663}')),
        0xA8 => Some(("diamond", '\u{2666}')),
        0xA9 => Some(("heart", '\u{2665}')),
        0xAA => Some(("spade", '\u{2660}')),
        0xAB => Some(("arrowboth", '\u{2194}')),
        0xAC => Some(("arrowleft", '\u{2190}')),
        0xAD => Some(("arrowup", '\u{2191}')),
        0xAE => Some(("arrowright", '\u{2192}')),
        0xAF => Some(("arrowdown", '\u{2193}')),
        0xB0 => Some(("degree", '\u{00B0}')),
        0xB1 => Some(("plusminus", '\u{00B1}')),
        0xB2 => Some(("second", '\u{2033}')),
        0xB3 => Some(("greaterequal", '\u{2265}')),
        0xB4 => Some(("multiply", '\u{00D7}')),
        0xB5 => Some(("proportional", '\u{221D}')),
        0xB6 => Some(("partialdiff", '\u{2202}')),
        0xB7 => Some(("bullet", '\u{2022}')),
        0xB8 => Some(("divide", '\u{00F7}')),
        0xB9 => Some(("notequal", '\u{2260}')),
        0xBA => Some(("equivalence", '\u{2261}')),
        0xBB => Some(("approxequal", '\u{2248}')),
        0xBC => Some(("ellipsis", '\u{2026}')),
        0xBD => Some(("arrowvertex", '\u{23D0}')),
        0xBE => Some(("arrowhorizex", '\u{23AF}')),
        0xBF => Some(("carriagereturn", '\u{21B5}')),
        0xC0 => Some(("aleph", '\u{2135}')),
        0xC1 => Some(("Ifraktur", '\u{2111}')),
        0xC2 => Some(("Rfraktur", '\u{211C}')),
        0xC3 => Some(("weierstrass", '\u{2118}')),
        0xC4 => Some(("circlemultiply", '\u{2297}')),
        0xC5 => Some(("circleplus", '\u{2295}')),
        0xC6 => Some(("emptyset", '\u{2205}')),
        0xC7 => Some(("intersection", '\u{2229}')),
        0xC8 => Some(("union", '\u{222A}')),
        0xC9 => Some(("propersuperset", '\u{2283}')),
        0xCA => Some(("reflexsuperset", '\u{2287}')),
        0xCB => Some(("notsubset", '\u{2284}')),
        0xCC => Some(("propersubset", '\u{2282}')),
        0xCD => Some(("reflexsubset", '\u{2286}')),
        0xCE => Some(("element", '\u{2208}')),
        0xCF => Some(("notelement", '\u{2209}')),
        0xD0 => Some(("angle", '\u{2220}')),
        0xD1 => Some(("gradient", '\u{2207}')),
        0xD2 => Some(("registerserif", '\u{00AE}')),
        0xD3 => Some(("copyrightserif", '\u{00A9}')),
        0xD4 => Some(("trademarkserif", '\u{2122}')),
        0xD5 => Some(("product", '\u{220F}')),
        0xD6 => Some(("radical", '\u{221A}')),
        0xD7 => Some(("dotmath", '\u{22C5}')),
        0xD8 => Some(("logicalnot", '\u{00AC}')),
        0xD9 => Some(("logicaland", '\u{2227}')),
        0xDA => Some(("logicalor", '\u{2228}')),
        0xDB => Some(("arrowdblboth", '\u{21D4}')),
        0xDC => Some(("arrowdblleft", '\u{21D0}')),
        0xDD => Some(("arrowdblup", '\u{21D1}')),
        0xDE => Some(("arrowdblright", '\u{21D2}')),
        0xDF => Some(("arrowdbldown", '\u{21D3}')),
        0xE0 => Some(("lozenge", '\u{25CA}')),
        0xE1 => Some(("angleleft", '\u{2329}')),
        0xE2 => Some(("registersans", '\u{00AE}')),
        0xE3 => Some(("copyrightsans", '\u{00A9}')),
        0xE4 => Some(("trademarksans", '\u{2122}')),
        0xE5 => Some(("summation", '\u{2211}')),
        0xE6 => Some(("parenlefttp", '\u{239B}')),
        0xE7 => Some(("parenleftex", '\u{239C}')),
        0xE8 => Some(("parenleftbt", '\u{239D}')),
        0xE9 => Some(("bracketlefttp", '\u{23A1}')),
        0xEA => Some(("bracketleftex", '\u{23A2}')),
        0xEB => Some(("bracketleftbt", '\u{23A3}')),
        0xEC => Some(("bracelefttp", '\u{23A7}')),
        0xED => Some(("braceleftmid", '\u{23A8}')),
        0xEE => Some(("braceleftbt", '\u{23A9}')),
        0xEF => Some(("braceex", '\u{23AA}')),
        0xF0 => Some(("apple", '\u{F8FF}')),
        0xF1 => Some(("angleright", '\u{232A}')),
        0xF2 => Some(("integral", '\u{222B}')),
        0xF3 => Some(("integraltp", '\u{2320}')),
        0xF4 => Some(("integralex", '\u{23AE}')),
        0xF5 => Some(("integralbt", '\u{2321}')),
        0xF6 => Some(("parenrighttp", '\u{239E}')),
        0xF7 => Some(("parenrightex", '\u{239F}')),
        0xF8 => Some(("parenrightbt", '\u{23A0}')),
        0xF9 => Some(("bracketrighttp", '\u{23A4}')),
        0xFA => Some(("bracketrightex", '\u{23A5}')),
        0xFB => Some(("bracketrightbt", '\u{23A6}')),
        0xFC => Some(("bracerighttp", '\u{23AB}')),
        0xFD => Some(("bracerightmid", '\u{23AC}')),
        0xFE => Some(("bracerightbt", '\u{23AD}')),
        _ => None,
    }
}

/// Returns the PostScript glyph name for `byte` in PDF ZapfDingbatsEncoding (ISO 32000-1 Annex D.6).
pub fn zapf_dingbats_glyph_name(byte: u8) -> Option<&'static str> {
    zapf_dingbats_entry(byte).map(|(name, _)| name)
}

/// Decodes a byte under PDF ZapfDingbatsEncoding (ISO 32000-1 Annex D.6).
pub fn decode_zapf_dingbats_encoding(byte: u8) -> Option<char> {
    zapf_dingbats_entry(byte).map(|(_, ch)| ch)
}

fn zapf_dingbats_entry(byte: u8) -> Option<(&'static str, char)> {
    match byte {
        0x20 => Some(("space", ' ')),
        0x21 => Some(("a1", '\u{2701}')),
        0x22 => Some(("a2", '\u{2702}')),
        0x23 => Some(("a3", '\u{2703}')),
        0x24 => Some(("a4", '\u{2704}')),
        0x25 => Some(("a5", '\u{260E}')),
        0x26 => Some(("a6", '\u{2706}')),
        0x27 => Some(("a7", '\u{2707}')),
        0x28 => Some(("a8", '\u{2708}')),
        0x29 => Some(("a9", '\u{2709}')),
        0x2A => Some(("a10", '\u{261B}')),
        0x2B => Some(("a11", '\u{261E}')),
        0x2C => Some(("a12", '\u{270C}')),
        0x2D => Some(("a13", '\u{270D}')),
        0x2E => Some(("a14", '\u{270E}')),
        0x2F => Some(("a15", '\u{270F}')),
        0x30 => Some(("a16", '\u{2710}')),
        0x31 => Some(("a17", '\u{2711}')),
        0x32 => Some(("a18", '\u{2712}')),
        0x33 => Some(("a19", '\u{2713}')),
        0x34 => Some(("a20", '\u{2714}')),
        0x35 => Some(("a21", '\u{2715}')),
        0x36 => Some(("a22", '\u{2716}')),
        0x37 => Some(("a23", '\u{2717}')),
        0x38 => Some(("a24", '\u{2718}')),
        0x39 => Some(("a25", '\u{2719}')),
        0x3A => Some(("a26", '\u{271A}')),
        0x3B => Some(("a27", '\u{271B}')),
        0x3C => Some(("a28", '\u{271C}')),
        0x3D => Some(("a29", '\u{271D}')),
        0x3E => Some(("a30", '\u{271E}')),
        0x3F => Some(("a31", '\u{271F}')),
        0x40 => Some(("a32", '\u{2720}')),
        0x41 => Some(("a33", '\u{2721}')),
        0x42 => Some(("a34", '\u{2722}')),
        0x43 => Some(("a35", '\u{2723}')),
        0x44 => Some(("a36", '\u{2724}')),
        0x45 => Some(("a37", '\u{2725}')),
        0x46 => Some(("a38", '\u{2726}')),
        0x47 => Some(("a39", '\u{2727}')),
        0x48 => Some(("a40", '\u{2605}')),
        0x49 => Some(("a41", '\u{2729}')),
        0x4A => Some(("a42", '\u{272A}')),
        0x4B => Some(("a43", '\u{272B}')),
        0x4C => Some(("a44", '\u{272C}')),
        0x4D => Some(("a45", '\u{272D}')),
        0x4E => Some(("a46", '\u{272E}')),
        0x4F => Some(("a47", '\u{272F}')),
        0x50 => Some(("a48", '\u{2730}')),
        0x51 => Some(("a49", '\u{2731}')),
        0x52 => Some(("a50", '\u{2732}')),
        0x53 => Some(("a51", '\u{2733}')),
        0x54 => Some(("a52", '\u{2734}')),
        0x55 => Some(("a53", '\u{2735}')),
        0x56 => Some(("a54", '\u{2736}')),
        0x57 => Some(("a55", '\u{2737}')),
        0x58 => Some(("a56", '\u{2738}')),
        0x59 => Some(("a57", '\u{2739}')),
        0x5A => Some(("a58", '\u{273A}')),
        0x5B => Some(("a59", '\u{273B}')),
        0x5C => Some(("a60", '\u{273C}')),
        0x5D => Some(("a61", '\u{273D}')),
        0x5E => Some(("a62", '\u{273E}')),
        0x5F => Some(("a63", '\u{273F}')),
        0x60 => Some(("a64", '\u{2740}')),
        0x61 => Some(("a65", '\u{2741}')),
        0x62 => Some(("a66", '\u{2742}')),
        0x63 => Some(("a67", '\u{2743}')),
        0x64 => Some(("a68", '\u{2744}')),
        0x65 => Some(("a69", '\u{2745}')),
        0x66 => Some(("a70", '\u{2746}')),
        0x67 => Some(("a71", '\u{2747}')),
        0x68 => Some(("a72", '\u{2748}')),
        0x69 => Some(("a73", '\u{2749}')),
        0x6A => Some(("a74", '\u{274A}')),
        0x6B => Some(("a75", '\u{274B}')),
        0x6C => Some(("a76", '\u{25CF}')),
        0x6D => Some(("a77", '\u{274D}')),
        0x6E => Some(("a78", '\u{25A0}')),
        0x6F => Some(("a79", '\u{274F}')),
        0x70 => Some(("a81", '\u{2750}')),
        0x71 => Some(("a82", '\u{2751}')),
        0x72 => Some(("a83", '\u{2752}')),
        0x73 => Some(("a84", '\u{25B2}')),
        0x74 => Some(("a97", '\u{25BC}')),
        0x75 => Some(("a98", '\u{25C6}')),
        0x76 => Some(("a99", '\u{2756}')),
        0x77 => Some(("a100", '\u{25D7}')),
        0x78 => Some(("a101", '\u{2758}')),
        0x79 => Some(("a102", '\u{2759}')),
        0x7A => Some(("a103", '\u{275A}')),
        0x7B => Some(("a104", '\u{275B}')),
        0x7C => Some(("a105", '\u{275C}')),
        0x7D => Some(("a106", '\u{275D}')),
        0x7E => Some(("a107", '\u{275E}')),
        0x80 => Some(("a89", '\u{2768}')),
        0x81 => Some(("a90", '\u{2769}')),
        0x82 => Some(("a93", '\u{276A}')),
        0x83 => Some(("a94", '\u{276B}')),
        0x84 => Some(("a91", '\u{276C}')),
        0x85 => Some(("a92", '\u{276D}')),
        0x86 => Some(("a205", '\u{276E}')),
        0x87 => Some(("a85", '\u{276F}')),
        0x88 => Some(("a206", '\u{2770}')),
        0x89 => Some(("a86", '\u{2771}')),
        0x8A => Some(("a87", '\u{2772}')),
        0x8B => Some(("a88", '\u{2773}')),
        0x8C => Some(("a95", '\u{2774}')),
        0x8D => Some(("a96", '\u{2775}')),
        0xA1 => Some(("a108", '\u{2761}')),
        0xA2 => Some(("a109", '\u{2762}')),
        0xA3 => Some(("a110", '\u{2763}')),
        0xA4 => Some(("a111", '\u{2764}')),
        0xA5 => Some(("a112", '\u{2765}')),
        0xA6 => Some(("a113", '\u{2766}')),
        0xA7 => Some(("a114", '\u{2767}')),
        0xA8 => Some(("a115", '\u{2663}')),
        0xA9 => Some(("a116", '\u{2666}')),
        0xAA => Some(("a117", '\u{2665}')),
        0xAB => Some(("a118", '\u{2660}')),
        0xAC => Some(("a119", '\u{2460}')),
        0xAD => Some(("a120", '\u{2461}')),
        0xAE => Some(("a121", '\u{2462}')),
        0xAF => Some(("a122", '\u{2463}')),
        0xB0 => Some(("a123", '\u{2464}')),
        0xB1 => Some(("a124", '\u{2465}')),
        0xB2 => Some(("a125", '\u{2466}')),
        0xB3 => Some(("a126", '\u{2467}')),
        0xB4 => Some(("a127", '\u{2468}')),
        0xB5 => Some(("a128", '\u{2469}')),
        0xB6 => Some(("a129", '\u{2776}')),
        0xB7 => Some(("a130", '\u{2777}')),
        0xB8 => Some(("a131", '\u{2778}')),
        0xB9 => Some(("a132", '\u{2779}')),
        0xBA => Some(("a133", '\u{277A}')),
        0xBB => Some(("a134", '\u{277B}')),
        0xBC => Some(("a135", '\u{277C}')),
        0xBD => Some(("a136", '\u{277D}')),
        0xBE => Some(("a137", '\u{277E}')),
        0xBF => Some(("a138", '\u{277F}')),
        0xC0 => Some(("a139", '\u{2780}')),
        0xC1 => Some(("a140", '\u{2781}')),
        0xC2 => Some(("a141", '\u{2782}')),
        0xC3 => Some(("a142", '\u{2783}')),
        0xC4 => Some(("a143", '\u{2784}')),
        0xC5 => Some(("a144", '\u{2785}')),
        0xC6 => Some(("a145", '\u{2786}')),
        0xC7 => Some(("a146", '\u{2787}')),
        0xC8 => Some(("a147", '\u{2788}')),
        0xC9 => Some(("a148", '\u{2789}')),
        0xCA => Some(("a149", '\u{278A}')),
        0xCB => Some(("a150", '\u{278B}')),
        0xCC => Some(("a151", '\u{278C}')),
        0xCD => Some(("a152", '\u{278D}')),
        0xCE => Some(("a153", '\u{278E}')),
        0xCF => Some(("a154", '\u{278F}')),
        0xD0 => Some(("a155", '\u{2790}')),
        0xD1 => Some(("a156", '\u{2791}')),
        0xD2 => Some(("a157", '\u{2792}')),
        0xD3 => Some(("a158", '\u{2793}')),
        0xD4 => Some(("a159", '\u{2794}')),
        0xD5 => Some(("a160", '\u{2192}')),
        0xD6 => Some(("a161", '\u{2194}')),
        0xD7 => Some(("a162", '\u{2195}')),
        0xD8 => Some(("a163", '\u{2798}')),
        0xD9 => Some(("a164", '\u{2799}')),
        0xDA => Some(("a165", '\u{279A}')),
        0xDB => Some(("a166", '\u{279B}')),
        0xDC => Some(("a167", '\u{279C}')),
        0xDD => Some(("a168", '\u{279D}')),
        0xDE => Some(("a169", '\u{279E}')),
        0xDF => Some(("a170", '\u{279F}')),
        0xE0 => Some(("a171", '\u{27A0}')),
        0xE1 => Some(("a172", '\u{27A1}')),
        0xE2 => Some(("a173", '\u{27A2}')),
        0xE3 => Some(("a174", '\u{27A3}')),
        0xE4 => Some(("a175", '\u{27A4}')),
        0xE5 => Some(("a176", '\u{27A5}')),
        0xE6 => Some(("a177", '\u{27A6}')),
        0xE7 => Some(("a178", '\u{27A7}')),
        0xE8 => Some(("a179", '\u{27A8}')),
        0xE9 => Some(("a180", '\u{27A9}')),
        0xEA => Some(("a181", '\u{27AA}')),
        0xEB => Some(("a182", '\u{27AB}')),
        0xEC => Some(("a183", '\u{27AC}')),
        0xED => Some(("a184", '\u{27AD}')),
        0xEE => Some(("a185", '\u{27AE}')),
        0xEF => Some(("a186", '\u{27AF}')),
        0xF1 => Some(("a187", '\u{27B1}')),
        0xF2 => Some(("a188", '\u{27B2}')),
        0xF3 => Some(("a189", '\u{27B3}')),
        0xF4 => Some(("a190", '\u{27B4}')),
        0xF5 => Some(("a191", '\u{27B5}')),
        0xF6 => Some(("a192", '\u{27B6}')),
        0xF7 => Some(("a193", '\u{27B7}')),
        0xF8 => Some(("a194", '\u{27B8}')),
        0xF9 => Some(("a195", '\u{27B9}')),
        0xFA => Some(("a196", '\u{27BA}')),
        0xFB => Some(("a197", '\u{27BB}')),
        0xFC => Some(("a198", '\u{27BC}')),
        0xFD => Some(("a199", '\u{27BD}')),
        0xFE => Some(("a200", '\u{27BE}')),
        _ => None,
    }
}

/// Returns the PostScript glyph name for `byte` in PDF WinAnsiEncoding.
pub fn winansi_glyph_name(byte: u8) -> Option<&'static str> {
    if (0x20..=0x7E).contains(&byte) {
        return ascii_glyph_name(byte);
    }
    match byte {
        0x7F | 0x81 | 0x8D | 0x8F | 0x90 | 0x9D => Some("bullet"),
        0x80 => Some("Euro"),
        0x82 => Some("quotesinglbase"),
        0x83 => Some("florin"),
        0x84 => Some("quotedblbase"),
        0x85 => Some("ellipsis"),
        0x86 => Some("dagger"),
        0x87 => Some("daggerdbl"),
        0x88 => Some("circumflex"),
        0x89 => Some("perthousand"),
        0x8A => Some("Scaron"),
        0x8B => Some("guilsinglleft"),
        0x8C => Some("OE"),
        0x8E => Some("Zcaron"),
        0x91 => Some("quoteleft"),
        0x92 => Some("quoteright"),
        0x93 => Some("quotedblleft"),
        0x94 => Some("quotedblright"),
        0x95 => Some("bullet"),
        0x96 => Some("endash"),
        0x97 => Some("emdash"),
        0x98 => Some("tilde"),
        0x99 => Some("trademark"),
        0x9A => Some("scaron"),
        0x9B => Some("guilsinglright"),
        0x9C => Some("oe"),
        0x9E => Some("zcaron"),
        0x9F => Some("Ydieresis"),
        0xA0 => Some("space"),
        0xA1..=0xFF => char_to_agl_glyph_name(byte as char),
        _ => None,
    }
}

/// Returns the PostScript glyph name for `byte` in PDF MacRomanEncoding.
pub fn macroman_glyph_name(byte: u8) -> Option<&'static str> {
    if (0x20..=0x7E).contains(&byte) {
        return ascii_glyph_name(byte);
    }
    if byte >= 0x80 {
        return char_to_agl_glyph_name(decode_macroman(byte));
    }
    None
}

fn ascii_glyph_name(byte: u8) -> Option<&'static str> {
    const NAMES: [&str; 95] = [
        "space",
        "exclam",
        "quotedbl",
        "numbersign",
        "dollar",
        "percent",
        "ampersand",
        "quotesingle",
        "parenleft",
        "parenright",
        "asterisk",
        "plus",
        "comma",
        "hyphen",
        "period",
        "slash",
        "zero",
        "one",
        "two",
        "three",
        "four",
        "five",
        "six",
        "seven",
        "eight",
        "nine",
        "colon",
        "semicolon",
        "less",
        "equal",
        "greater",
        "question",
        "at",
        "A",
        "B",
        "C",
        "D",
        "E",
        "F",
        "G",
        "H",
        "I",
        "J",
        "K",
        "L",
        "M",
        "N",
        "O",
        "P",
        "Q",
        "R",
        "S",
        "T",
        "U",
        "V",
        "W",
        "X",
        "Y",
        "Z",
        "bracketleft",
        "backslash",
        "bracketright",
        "asciicircum",
        "underscore",
        "grave",
        "a",
        "b",
        "c",
        "d",
        "e",
        "f",
        "g",
        "h",
        "i",
        "j",
        "k",
        "l",
        "m",
        "n",
        "o",
        "p",
        "q",
        "r",
        "s",
        "t",
        "u",
        "v",
        "w",
        "x",
        "y",
        "z",
        "braceleft",
        "bar",
        "braceright",
        "asciitilde",
    ];
    NAMES.get((byte as usize).checked_sub(0x20)?).copied()
}

/// Canonical Adobe Glyph List (AGL) subset covering ASCII, Latin-1/MacRoman/WinAnsi/StandardEncoding,
/// ligatures, and common typography symbols.
const AGL_ENTRIES: &[(&str, char)] = &[
    ("space", ' '),
    ("nbspace", '\u{00A0}'),
    ("nonbreakingspace", '\u{00A0}'),
    ("exclam", '!'),
    ("quotedbl", '"'),
    ("numbersign", '#'),
    ("dollar", '$'),
    ("percent", '%'),
    ("ampersand", '&'),
    ("quotesingle", '\''),
    ("parenleft", '('),
    ("parenright", ')'),
    ("asterisk", '*'),
    ("plus", '+'),
    ("comma", ','),
    ("hyphen", '-'),
    ("minus", '-'),
    ("sfthyphen", '\u{00AD}'),
    ("period", '.'),
    ("slash", '/'),
    ("zero", '0'),
    ("one", '1'),
    ("two", '2'),
    ("three", '3'),
    ("four", '4'),
    ("five", '5'),
    ("six", '6'),
    ("seven", '7'),
    ("eight", '8'),
    ("nine", '9'),
    ("colon", ':'),
    ("semicolon", ';'),
    ("less", '<'),
    ("equal", '='),
    ("greater", '>'),
    ("question", '?'),
    ("at", '@'),
    ("bracketleft", '['),
    ("backslash", '\\'),
    ("bracketright", ']'),
    ("asciicircum", '^'),
    ("underscore", '_'),
    ("grave", '`'),
    ("braceleft", '{'),
    ("bar", '|'),
    ("braceright", '}'),
    ("asciitilde", '~'),
    ("exclamdown", '\u{00A1}'),
    ("cent", '\u{00A2}'),
    ("sterling", '\u{00A3}'),
    ("currency", '\u{00A4}'),
    ("yen", '\u{00A5}'),
    ("brokenbar", '\u{00A6}'),
    ("section", '\u{00A7}'),
    ("dieresis", '\u{00A8}'),
    ("copyright", '\u{00A9}'),
    ("ordfeminine", '\u{00AA}'),
    ("guillemotleft", '\u{00AB}'),
    ("logicalnot", '\u{00AC}'),
    ("registered", '\u{00AE}'),
    ("macron", '\u{00AF}'),
    ("degree", '\u{00B0}'),
    ("plusminus", '\u{00B1}'),
    ("twosuperior", '\u{00B2}'),
    ("threesuperior", '\u{00B3}'),
    ("acute", '\u{00B4}'),
    ("mu", '\u{00B5}'),
    ("micro", '\u{00B5}'),
    ("paragraph", '\u{00B6}'),
    ("periodcentered", '\u{00B7}'),
    ("cedilla", '\u{00B8}'),
    ("onesuperior", '\u{00B9}'),
    ("ordmasculine", '\u{00BA}'),
    ("guillemotright", '\u{00BB}'),
    ("onequarter", '\u{00BC}'),
    ("onehalf", '\u{00BD}'),
    ("threequarters", '\u{00BE}'),
    ("questiondown", '\u{00BF}'),
    ("Agrave", '\u{00C0}'),
    ("Aacute", '\u{00C1}'),
    ("Acircumflex", '\u{00C2}'),
    ("Atilde", '\u{00C3}'),
    ("Adieresis", '\u{00C4}'),
    ("Aring", '\u{00C5}'),
    ("AE", '\u{00C6}'),
    ("Ccedilla", '\u{00C7}'),
    ("Egrave", '\u{00C8}'),
    ("Eacute", '\u{00C9}'),
    ("Ecircumflex", '\u{00CA}'),
    ("Edieresis", '\u{00CB}'),
    ("Igrave", '\u{00CC}'),
    ("Iacute", '\u{00CD}'),
    ("Icircumflex", '\u{00CE}'),
    ("Idieresis", '\u{00CF}'),
    ("Eth", '\u{00D0}'),
    ("Ntilde", '\u{00D1}'),
    ("Ograve", '\u{00D2}'),
    ("Oacute", '\u{00D3}'),
    ("Ocircumflex", '\u{00D4}'),
    ("Otilde", '\u{00D5}'),
    ("Odieresis", '\u{00D6}'),
    ("multiply", '\u{00D7}'),
    ("Oslash", '\u{00D8}'),
    ("Ugrave", '\u{00D9}'),
    ("Uacute", '\u{00DA}'),
    ("Ucircumflex", '\u{00DB}'),
    ("Udieresis", '\u{00DC}'),
    ("Yacute", '\u{00DD}'),
    ("Thorn", '\u{00DE}'),
    ("germandbls", '\u{00DF}'),
    ("agrave", '\u{00E0}'),
    ("aacute", '\u{00E1}'),
    ("acircumflex", '\u{00E2}'),
    ("atilde", '\u{00E3}'),
    ("adieresis", '\u{00E4}'),
    ("aring", '\u{00E5}'),
    ("ae", '\u{00E6}'),
    ("ccedilla", '\u{00E7}'),
    ("egrave", '\u{00E8}'),
    ("eacute", '\u{00E9}'),
    ("ecircumflex", '\u{00EA}'),
    ("edieresis", '\u{00EB}'),
    ("igrave", '\u{00EC}'),
    ("iacute", '\u{00ED}'),
    ("icircumflex", '\u{00EE}'),
    ("idieresis", '\u{00EF}'),
    ("eth", '\u{00F0}'),
    ("ntilde", '\u{00F1}'),
    ("ograve", '\u{00F2}'),
    ("oacute", '\u{00F3}'),
    ("ocircumflex", '\u{00F4}'),
    ("otilde", '\u{00F5}'),
    ("odieresis", '\u{00F6}'),
    ("divide", '\u{00F7}'),
    ("oslash", '\u{00F8}'),
    ("ugrave", '\u{00F9}'),
    ("uacute", '\u{00FA}'),
    ("ucircumflex", '\u{00FB}'),
    ("udieresis", '\u{00FC}'),
    ("yacute", '\u{00FD}'),
    ("thorn", '\u{00FE}'),
    ("ydieresis", '\u{00FF}'),
    ("dotlessi", '\u{0131}'),
    ("Lslash", '\u{0141}'),
    ("lslash", '\u{0142}'),
    ("OE", '\u{0152}'),
    ("oe", '\u{0153}'),
    ("Scaron", '\u{0160}'),
    ("scaron", '\u{0161}'),
    ("Ydieresis", '\u{0178}'),
    ("Zcaron", '\u{017D}'),
    ("zcaron", '\u{017E}'),
    ("florin", '\u{0192}'),
    ("circumflex", '\u{02C6}'),
    ("caron", '\u{02C7}'),
    ("breve", '\u{02D8}'),
    ("dotaccent", '\u{02D9}'),
    ("ring", '\u{02DA}'),
    ("ogonek", '\u{02DB}'),
    ("tilde", '\u{02DC}'),
    ("hungarumlaut", '\u{02DD}'),
    ("Omega", '\u{03A9}'),
    ("Delta", '\u{2206}'),
    ("pi", '\u{03C0}'),
    ("endash", '\u{2013}'),
    ("emdash", '\u{2014}'),
    ("quoteleft", '\u{2018}'),
    ("quoteright", '\u{2019}'),
    ("quotesinglbase", '\u{201A}'),
    ("quotedblleft", '\u{201C}'),
    ("quotedblright", '\u{201D}'),
    ("quotedblbase", '\u{201E}'),
    ("dagger", '\u{2020}'),
    ("daggerdbl", '\u{2021}'),
    ("bullet", '\u{2022}'),
    ("ellipsis", '\u{2026}'),
    ("perthousand", '\u{2030}'),
    ("guilsinglleft", '\u{2039}'),
    ("guilsinglright", '\u{203A}'),
    ("fraction", '\u{2044}'),
    ("Euro", '\u{20AC}'),
    ("trademark", '\u{2122}'),
    ("partialdiff", '\u{2202}'),
    ("product", '\u{220F}'),
    ("summation", '\u{2211}'),
    ("radical", '\u{221A}'),
    ("infinity", '\u{221E}'),
    ("integral", '\u{222B}'),
    ("approxequal", '\u{2248}'),
    ("notequal", '\u{2260}'),
    ("lessequal", '\u{2264}'),
    ("greaterequal", '\u{2265}'),
    ("lozenge", '\u{25CA}'),
    ("apple", '\u{F8FF}'),
    ("fi", '\u{FB01}'),
    ("fl", '\u{FB02}'),
];

static AGL_MAP: OnceLock<HashMap<&'static str, char>> = OnceLock::new();
static AGL_REVERSE_MAP: OnceLock<HashMap<char, &'static str>> = OnceLock::new();
static ZAPF_NAME_MAP: OnceLock<HashMap<&'static str, char>> = OnceLock::new();

fn agl_name_to_char(name: &str) -> Option<char> {
    let map = AGL_MAP.get_or_init(|| AGL_ENTRIES.iter().copied().collect());
    map.get(name).copied()
}

/// Resolves standardized ZapfDingbats glyph names (`a1`..`a206`, ISO 32000-1 Annex D.6)
/// which are not part of the general Adobe Glyph List (`glyphlist.txt`).
fn zapf_dingbats_name_to_char(name: &str) -> Option<char> {
    let bytes = name.as_bytes();
    if bytes.len() < 2 || bytes[0] != b'a' || !bytes[1].is_ascii_digit() {
        return None;
    }
    let map = ZAPF_NAME_MAP.get_or_init(|| {
        let mut m = HashMap::with_capacity(206);
        m.insert("a201", '\u{2728}');
        m.insert("a202", '\u{2753}');
        m.insert("a203", '\u{2754}');
        m.insert("a204", '\u{2755}');
        for b in 0x21u8..=0xFE {
            if let Some((zname, ch)) = zapf_dingbats_entry(b) {
                m.insert(zname, ch);
            }
        }
        m
    });
    map.get(name).copied()
}

/// Maps a Unicode character to its canonical PostScript / Adobe Glyph List name.
pub fn char_to_agl_glyph_name(ch: char) -> Option<&'static str> {
    let cp = ch as u32;
    if (0x20..=0x7E).contains(&cp) {
        return ascii_glyph_name(cp as u8);
    }
    let map = AGL_REVERSE_MAP.get_or_init(|| {
        let mut m = HashMap::with_capacity(AGL_ENTRIES.len());
        for &(name, c) in AGL_ENTRIES {
            m.entry(c).or_insert(name);
        }
        m
    });
    map.get(&ch).copied()
}

fn is_allowed_agl_scalar(ch: char) -> bool {
    is_valid_pdf_unicode_char(ch) || (is_pua_char(ch) && ms_symbol_pua_byte(ch).is_none())
}

fn single_glyph_name_to_unicode(component: &str) -> Option<String> {
    if component.is_empty() || matches!(component, ".notdef" | ".null" | "nonmarkingreturn") {
        return None;
    }
    if component.len() == 1 {
        let b = component.as_bytes()[0];
        if b.is_ascii_alphabetic() {
            return Some((b as char).to_string());
        }
        return None;
    }
    if let Some(ch) = agl_name_to_char(component) {
        if is_allowed_agl_scalar(ch) {
            return Some(ch.to_string());
        }
    }
    if let Some(ch) = zapf_dingbats_name_to_char(component) {
        return Some(ch.to_string());
    }
    if let Some(ch) = read_fonts::ps::agl::name_to_char(component) {
        if is_allowed_agl_scalar(ch) {
            return Some(ch.to_string());
        }
        return None;
    }
    let collected: String = read_fonts::ps::agl::name_to_chars(component).collect();
    if !collected.is_empty() && collected.chars().all(is_allowed_agl_scalar) {
        return Some(collected);
    }
    None
}

/// Maps Adobe Glyph List names (via `read-fonts` full AGL + ZapfDingbats `a1..a206`, handling
/// `.variant` suffixes, `uniXXXXYYYY` ligatures, `uXXXXX`, and `_`-separated ligatures) to Unicode.
pub fn glyph_name_to_unicode(name: &str) -> Option<String> {
    if name.is_empty() || matches!(name, ".notdef" | ".null" | "nonmarkingreturn") {
        return None;
    }
    let (base, _) = read_fonts::ps::agl::split_variant(name);
    if base.is_empty() {
        return None;
    }
    if let Some(single) = single_glyph_name_to_unicode(base) {
        return Some(single);
    }
    if base.contains('_') {
        let mut out = String::new();
        for part in base.split('_') {
            let resolved = single_glyph_name_to_unicode(part)?;
            out.push_str(&resolved);
        }
        if !out.is_empty() {
            return Some(out);
        }
    }
    None
}

/// Maps Adobe Glyph List names (used in PDF `/Encoding /Differences`) to single Unicode characters.
pub fn glyph_name_to_char(name: &str) -> Option<char> {
    let s = glyph_name_to_unicode(name)?;
    let mut chars = s.chars();
    let ch = chars.next()?;
    if chars.next().is_none() {
        Some(ch)
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const NON_STD14_FONTS: [BundledFont; 6] = [
        BundledFont::InterRegular,
        BundledFont::InterBold,
        BundledFont::InterItalic,
        BundledFont::InterBoldItalic,
        BundledFont::NotoSansRegular,
        BundledFont::NotoSansBold,
    ];

    fn fresh_face(font: BundledFont) -> rustybuzz::ttf_parser::Face<'static> {
        rustybuzz::ttf_parser::Face::parse(bundled_font_ttf_bytes(font), 0)
            .expect("bundled TTF parses")
    }

    fn direct_width(font: BundledFont, ch: char) -> f32 {
        if let BundledFont::Std14(s) = font {
            return std14_width_1000(s, ch);
        }
        let face = fresh_face(font);
        let eff_ch = if ch == '\t' { ' ' } else { ch };
        face.glyph_index(eff_ch)
            .and_then(|gid| face.glyph_hor_advance(gid))
            .map(|w| f32::from(w) * 1000.0 / f32::from(face.units_per_em().max(1)))
            .unwrap_or(556.0)
    }

    #[test]
    fn bundled_width_cache_matches_direct_lookup_for_every_face() {
        let chars = [
            'A',
            'z',
            '0',
            ' ',
            'é',
            '€',
            '—',
            '\t',
            '\u{4E00}',
            '\u{1F600}',
        ];
        for font in NON_STD14_FONTS
            .into_iter()
            .chain([BundledFont::Std14(Std14Font::Helvetica)])
        {
            for ch in chars {
                let expected = direct_width(font, ch);
                assert_eq!(
                    bundled_width_1000(font, ch),
                    expected,
                    "{font:?} {ch:?} uncached"
                );
                assert_eq!(
                    bundled_width_1000(font, ch),
                    expected,
                    "{font:?} {ch:?} cached"
                );
            }
        }
    }

    #[test]
    fn bundled_face_cache_matches_fresh_parse_metrics() {
        for font in NON_STD14_FONTS {
            let cached = bundled_font_face(font).expect("cached face");
            let cached_again = bundled_font_face(font).expect("cached face again");
            assert!(
                std::ptr::eq(cached, cached_again),
                "{font:?} face must be cached"
            );
            let fresh = fresh_face(font);
            assert_eq!(cached.units_per_em(), fresh.units_per_em(), "{font:?}");
            for ch in ['A', 'z', '0', 'é', '\u{4E00}'] {
                let cached_gid = cached.glyph_index(ch).map(|gid| gid.0);
                let fresh_gid = fresh.glyph_index(ch).map(|gid| gid.0);
                assert_eq!(cached_gid, fresh_gid, "{font:?} {ch:?}");
                let cached_advance = cached_gid
                    .and_then(|gid| cached.glyph_hor_advance(rustybuzz::ttf_parser::GlyphId(gid)));
                let fresh_advance = fresh_gid
                    .and_then(|gid| fresh.glyph_hor_advance(rustybuzz::ttf_parser::GlyphId(gid)));
                assert_eq!(cached_advance, fresh_advance, "{font:?} {ch:?}");
            }
        }
    }

    #[test]
    fn std14_width_1000_matches_cached_liberation_hmtx_for_non_ascii() {
        let proportional_faces = [
            Std14Font::Helvetica,
            Std14Font::HelveticaBold,
            Std14Font::HelveticaOblique,
            Std14Font::HelveticaBoldOblique,
            Std14Font::TimesRoman,
            Std14Font::TimesBold,
            Std14Font::TimesItalic,
            Std14Font::TimesBoldItalic,
        ];
        let courier_faces = [
            Std14Font::Courier,
            Std14Font::CourierBold,
            Std14Font::CourierOblique,
            Std14Font::CourierBoldOblique,
        ];
        let non_ascii_chars = [
            '\u{2018}', '\u{2019}', '\u{201C}', '\u{201D}', '\u{2013}', '\u{2014}', '\u{2026}',
            'Æ', 'Œ', 'é', 'Ü', '€',
        ];

        for font in proportional_faces {
            let face = bundled_font_face(BundledFont::Std14(font)).expect("cached Liberation face");
            let upem = f32::from(face.units_per_em().max(1));
            for ch in non_ascii_chars {
                let gid = face
                    .glyph_index(ch)
                    .filter(|g| g.0 != 0)
                    .expect("Liberation glyph mapped");
                let expected =
                    f32::from(face.glyph_hor_advance(gid).expect("hmtx advance")) * 1000.0 / upem;
                let actual = std14_width_1000(font, ch);
                assert!(
                    (actual - expected).abs() < 1e-4,
                    "{font:?} U+{:04X} ({ch:?}): actual={actual} expected={expected}",
                    ch as u32
                );
            }
            // U+00A0 stays mapped to the exact Adobe AFM space width.
            assert_eq!(
                std14_width_1000(font, '\u{00A0}'),
                std14_width_1000(font, ' ')
            );
        }

        // Courier variants remain fixed at 600.0 for ASCII and non-ASCII.
        for font in courier_faces {
            for ch in ['A', ' ', '\u{00A0}', '\u{2014}', 'Æ', 'Œ', 'é'] {
                assert_eq!(std14_width_1000(font, ch), 600.0, "{font:?} {ch:?}");
            }
        }

        // Face-specific widths differ across TimesRoman / TimesBold / TimesItalic / HelveticaBold.
        assert_ne!(
            std14_width_1000(Std14Font::TimesRoman, 'Æ'),
            std14_width_1000(Std14Font::Helvetica, 'Æ')
        );
        assert_ne!(
            std14_width_1000(Std14Font::TimesRoman, '\u{201C}'),
            std14_width_1000(Std14Font::TimesBold, '\u{201C}')
        );
        assert_ne!(
            std14_width_1000(Std14Font::TimesRoman, 'Œ'),
            std14_width_1000(Std14Font::TimesItalic, 'Œ')
        );
        assert_ne!(
            std14_width_1000(Std14Font::Helvetica, '\u{201C}'),
            std14_width_1000(Std14Font::HelveticaBold, '\u{201C}')
        );

        // Exact Adobe AFM ASCII widths are preserved.
        assert_eq!(std14_width_1000(Std14Font::Helvetica, 'A'), 667.0);
        assert_eq!(std14_width_1000(Std14Font::HelveticaBold, 'A'), 722.0);
        assert_eq!(std14_width_1000(Std14Font::TimesRoman, ' '), 250.0);
        assert_eq!(std14_width_1000(Std14Font::TimesItalic, 'A'), 611.0);
        assert_eq!(std14_width_1000(Std14Font::TimesBoldItalic, 'A'), 667.0);

        // Symbol, ZapfDingbats, and unmapped code points use existing fallback logic.
        assert_eq!(std14_width_1000(Std14Font::Symbol, '\u{2014}'), 1000.0);
        assert_eq!(std14_width_1000(Std14Font::ZapfDingbats, '\u{201C}'), 333.0);
        assert_eq!(std14_width_1000(Std14Font::Helvetica, '\u{4E00}'), 556.0);
    }
}
