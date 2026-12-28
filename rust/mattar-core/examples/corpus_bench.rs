//! Per-document benchmark worker for a PDF corpus.
//!
//! Runs a deterministic lifecycle against one PDF and prints a single JSON object:
//! open -> page scan/extract -> baseline saves -> text edit -> add text -> redact,
//! including reopen validation and optional PDFium render comparison.
//!
//! Usage:
//!   MATTAR_PDFIUM_LIB=/path/to/libpdfium.so cargo run --release -p mattar-core \
//!     --example corpus_bench -- <pdf_path> <source>
//!
//! Optional env:
//!   MATTAR_BENCH_MAX_PAGES=N  limit pages scanned per document (0/absent = all, capped at 500)

use std::collections::{HashMap, HashSet};
use std::env;
use std::fs;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Arc;
use std::time::Instant;

use mattar_core::scene::{PdfRect, TextAlignment};
use mattar_core::{
    AddTextRequest, AddedTextResult, ByteSource, PdfError, PdfSession, SaveMode, TextNodeSummary,
};
use pdfium_render::prelude::*;

const WORKER_SCHEMA_VERSION: i64 = 1;
const MAX_PAGES_HARD_CAP: usize = 500;
const MAX_PAGE_FAILURES_RECORDED: usize = 12;
const MAX_CANDIDATES: usize = 40;
const MAX_CANDIDATES_PER_PAGE: usize = 4;
const MAX_CANDIDATE_ATTEMPTS: usize = 10;

// ---------------------------------------------------------------------------
// Minimal JSON writer (avoids changing Cargo.toml/lock for serde_json)
// ---------------------------------------------------------------------------

#[derive(Clone, Debug)]
enum Json {
    Null,
    Bool(bool),
    Num(f64),
    Int(i64),
    Str(String),
    Arr(Vec<Json>),
    Obj(Vec<(String, Json)>),
}

impl Json {
    fn obj(fields: Vec<(&str, Json)>) -> Json {
        Json::Obj(
            fields
                .into_iter()
                .map(|(k, v)| (k.to_string(), v))
                .collect(),
        )
    }

    fn stringify(&self) -> String {
        match self {
            Json::Null => "null".to_string(),
            Json::Bool(b) => b.to_string(),
            Json::Num(n) => {
                if n.is_finite() {
                    format!("{n:.4}")
                } else {
                    "null".to_string()
                }
            }
            Json::Int(n) => n.to_string(),
            Json::Str(s) => {
                let mut out = String::with_capacity(s.len() + 2);
                out.push('"');
                for ch in s.chars() {
                    match ch {
                        '"' => out.push_str("\\\""),
                        '\\' => out.push_str("\\\\"),
                        '\n' => out.push_str("\\n"),
                        '\r' => out.push_str("\\r"),
                        '\t' => out.push_str("\\t"),
                        c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
                        c => out.push(c),
                    }
                }
                out.push('"');
                out
            }
            Json::Arr(items) => {
                let inner: Vec<String> = items.iter().map(Json::stringify).collect();
                format!("[{}]", inner.join(","))
            }
            Json::Obj(fields) => {
                let inner: Vec<String> = fields
                    .iter()
                    .map(|(k, v)| format!("{}:{}", Json::Str(k.clone()).stringify(), v.stringify()))
                    .collect();
                format!("{{{}}}", inner.join(","))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Timing / error helpers
// ---------------------------------------------------------------------------

#[derive(Clone, Debug)]
struct Op {
    ok: bool,
    ms: f64,
    error_kind: String,
    error: String,
}

impl Op {
    fn skipped(reason: &str) -> Op {
        Op {
            ok: false,
            ms: 0.0,
            error_kind: "Skipped".to_string(),
            error: reason.to_string(),
        }
    }

    fn to_json(&self) -> Json {
        Json::obj(vec![
            ("ok", Json::Bool(self.ok)),
            ("ms", Json::Num(self.ms)),
            (
                "error_kind",
                if self.error_kind.is_empty() {
                    Json::Null
                } else {
                    Json::Str(self.error_kind.clone())
                },
            ),
            (
                "error",
                if self.error.is_empty() {
                    Json::Null
                } else {
                    Json::Str(self.error.clone())
                },
            ),
        ])
    }
}

fn truncate_message(s: &str, max_len: usize) -> String {
    let collapsed: String = s.split_whitespace().collect::<Vec<_>>().join(" ");
    if collapsed.chars().count() <= max_len {
        collapsed
    } else {
        let mut out: String = collapsed.chars().take(max_len).collect();
        out.push('…');
        out
    }
}

fn kind_of_pdf_error(err: &PdfError) -> &'static str {
    match err {
        PdfError::InvalidPdf(_) => "InvalidPdf",
        PdfError::PageOutOfBounds(_) => "PageOutOfBounds",
        PdfError::NodeNotFound(_) => "NodeNotFound",
        PdfError::ReadOnlyScript(_) => "ReadOnlyScript",
        PdfError::Unsupported(_) => "Unsupported",
        PdfError::LayoutCollision(_) => "LayoutCollision",
        PdfError::Io(_) => "Io",
    }
}

fn finish_op<T>(start: Instant, res: Result<T, PdfError>) -> (Op, Option<T>) {
    let ms = start.elapsed().as_secs_f64() * 1000.0;
    match res {
        Ok(v) => (
            Op {
                ok: true,
                ms,
                error_kind: String::new(),
                error: String::new(),
            },
            Some(v),
        ),
        Err(e) => (
            Op {
                ok: false,
                ms,
                error_kind: kind_of_pdf_error(&e).to_string(),
                error: truncate_message(&e.to_string(), 240),
            },
            None,
        ),
    }
}

// ---------------------------------------------------------------------------
// PDFium rendering / comparison
// ---------------------------------------------------------------------------

#[derive(Clone)]
struct Rendered {
    width: usize,
    height: usize,
    rgba: Vec<u8>,
}

fn render_dims(width_pt: f32, height_pt: f32) -> (u32, u32) {
    if !width_pt.is_finite() || !height_pt.is_finite() || width_pt <= 0.0 || height_pt <= 0.0 {
        return (612, 792);
    }
    let max_dim = width_pt.max(height_pt);
    let scale = if max_dim > 1200.0 {
        1200.0 / max_dim
    } else {
        1.0
    };
    (
        ((width_pt * scale).round() as u32).clamp(16, 1200),
        ((height_pt * scale).round() as u32).clamp(16, 1200),
    )
}

fn render_pdfium_page(
    pdfium: &Pdfium,
    pdf_bytes: &[u8],
    page_index: usize,
    w_px: u32,
    h_px: u32,
) -> Result<(Rendered, usize), String> {
    let doc = pdfium
        .load_pdf_from_byte_slice(pdf_bytes, None)
        .map_err(|e| e.to_string())?;
    let page_count = doc.pages().len() as usize;
    if page_index >= page_count {
        return Err(format!(
            "page index {page_index} out of bounds (page_count {page_count})"
        ));
    }
    let page = doc
        .pages()
        .get(page_index as u16)
        .map_err(|e| e.to_string())?;
    let config = PdfRenderConfig::new()
        .set_target_width(w_px as Pixels)
        .set_target_height(h_px as Pixels)
        .set_clear_color(PdfColor::WHITE)
        .clear_before_rendering(true);
    let bitmap = page
        .render_with_config(&config)
        .map_err(|e| e.to_string())?;
    Ok((
        Rendered {
            width: bitmap.width() as usize,
            height: bitmap.height() as usize,
            rgba: bitmap.as_rgba_bytes(),
        },
        page_count,
    ))
}

fn compute_scalar_metrics(orig: &Rendered, saved: &Rendered) -> Option<Json> {
    if orig.width != saved.width || orig.height != saved.height {
        return Some(Json::obj(vec![
            ("same_dimensions", Json::Bool(false)),
            ("orig_width", Json::Int(orig.width as i64)),
            ("orig_height", Json::Int(orig.height as i64)),
            ("saved_width", Json::Int(saved.width as i64)),
            ("saved_height", Json::Int(saved.height as i64)),
        ]));
    }
    let w = orig.width;
    let h = orig.height;
    let total_px = w.saturating_mul(h);
    if total_px == 0 || orig.rgba.len() < total_px * 4 || saved.rgba.len() < total_px * 4 {
        return None;
    }

    let mut changed_px = 0usize;
    let mut abs_sum = 0.0f64;
    for i in (0..total_px * 4).step_by(4) {
        let mut max_d = 0i32;
        for c in 0..3 {
            let d = (orig.rgba[i + c] as i32 - saved.rgba[i + c] as i32).abs();
            max_d = max_d.max(d);
            abs_sum += d as f64;
        }
        if max_d > 8 {
            changed_px += 1;
        }
    }
    let changed_frac = changed_px as f64 / total_px as f64;
    let mae = abs_sum / (total_px as f64 * 3.0);

    // 8x8 block SSIM on luminance.
    let to_gray = |r: &Rendered| -> Vec<f64> {
        let mut g = Vec::with_capacity(total_px);
        for i in (0..total_px * 4).step_by(4) {
            g.push(
                0.299 * r.rgba[i] as f64
                    + 0.587 * r.rgba[i + 1] as f64
                    + 0.114 * r.rgba[i + 2] as f64,
            );
        }
        g
    };
    let ga = to_gray(orig);
    let gb = to_gray(saved);
    let c1 = (0.01_f64 * 255.0).powi(2);
    let c2 = (0.03_f64 * 255.0).powi(2);
    let mut ssim_sum = 0.0;
    let mut blocks = 0usize;
    for by in (0..h).step_by(8) {
        let y1 = (by + 8).min(h);
        for bx in (0..w).step_by(8) {
            let x1 = (bx + 8).min(w);
            let n = ((x1 - bx) * (y1 - by)).max(1) as f64;
            let mut sum_a = 0.0;
            let mut sum_b = 0.0;
            let mut sum_aa = 0.0;
            let mut sum_bb = 0.0;
            let mut sum_ab = 0.0;
            for y in by..y1 {
                for x in bx..x1 {
                    let idx = y * w + x;
                    let a = ga[idx];
                    let b = gb[idx];
                    sum_a += a;
                    sum_b += b;
                    sum_aa += a * a;
                    sum_bb += b * b;
                    sum_ab += a * b;
                }
            }
            let mu_a = sum_a / n;
            let mu_b = sum_b / n;
            let var_a = (sum_aa / n - mu_a * mu_a).max(0.0);
            let var_b = (sum_bb / n - mu_b * mu_b).max(0.0);
            let cov = sum_ab / n - mu_a * mu_b;
            let ssim = ((2.0 * mu_a * mu_b + c1) * (2.0 * cov + c2))
                / ((mu_a * mu_a + mu_b * mu_b + c1) * (var_a + var_b + c2));
            ssim_sum += ssim;
            blocks += 1;
        }
    }
    let ssim = if blocks > 0 {
        ssim_sum / blocks as f64
    } else {
        1.0
    };

    Some(Json::obj(vec![
        ("same_dimensions", Json::Bool(true)),
        ("width", Json::Int(w as i64)),
        ("height", Json::Int(h as i64)),
        ("changed_pixel_fraction", Json::Num(changed_frac)),
        ("mean_abs_error", Json::Num(mae)),
        ("ssim", Json::Num(ssim)),
    ]))
}

struct Originals<'a> {
    pdfium: &'a Pdfium,
    bytes: &'a [u8],
    cache: HashMap<usize, Result<Rendered, String>>,
}

impl<'a> Originals<'a> {
    fn new(pdfium: &'a Pdfium, bytes: &'a [u8]) -> Self {
        Self {
            pdfium,
            bytes,
            cache: HashMap::new(),
        }
    }

    fn get(&mut self, page: usize, dims: (f32, f32)) -> Result<Rendered, String> {
        if let Some(entry) = self.cache.get(&page) {
            return entry.clone();
        }
        let (w_px, h_px) = render_dims(dims.0, dims.1);
        let entry = render_pdfium_page(self.pdfium, self.bytes, page, w_px, h_px)
            .map(|(img, _)| img)
            .map_err(|e| truncate_message(&e, 240));
        self.cache.insert(page, entry.clone());
        entry
    }
}

fn original_for_page(
    originals: &mut Option<Originals<'_>>,
    page: usize,
    dims: (f32, f32),
) -> (Option<Rendered>, Option<String>) {
    match originals.as_mut() {
        Some(o) => match o.get(page, dims) {
            Ok(r) => (Some(r), None),
            Err(e) => (None, Some(e)),
        },
        None => (None, None),
    }
}

#[allow(clippy::too_many_arguments)]
fn pdfium_validate(
    pdfium: Option<&Pdfium>,
    bind_error: &str,
    saved_bytes: &[u8],
    expected_pages: usize,
    render_spec: Option<(usize, u32, u32)>,
    original_render: Option<&Rendered>,
    original_render_error: Option<&str>,
) -> Json {
    let Some(pdfium) = pdfium else {
        return Json::obj(vec![
            ("enabled", Json::Bool(false)),
            ("error", Json::Str(bind_error.to_string())),
        ]);
    };
    let t0 = Instant::now();
    let load_res = pdfium.load_pdf_from_byte_slice(saved_bytes, None);
    let load_ms = t0.elapsed().as_secs_f64() * 1000.0;
    match load_res {
        Err(e) => Json::obj(vec![
            ("enabled", Json::Bool(true)),
            ("load_ok", Json::Bool(false)),
            ("load_ms", Json::Num(load_ms)),
            ("error", Json::Str(truncate_message(&e.to_string(), 240))),
        ]),
        Ok(doc) => {
            let page_count = doc.pages().len() as usize;
            let mut fields = vec![
                ("enabled", Json::Bool(true)),
                ("load_ok", Json::Bool(true)),
                ("load_ms", Json::Num(load_ms)),
                ("page_count", Json::Int(page_count as i64)),
                ("page_count_ok", Json::Bool(page_count == expected_pages)),
            ];
            if let Some((page_index, w_px, h_px)) = render_spec {
                let rt0 = Instant::now();
                let render_res = (|| -> Result<Rendered, String> {
                    if page_index >= page_count {
                        return Err(format!("render page {page_index} out of bounds"));
                    }
                    let page = doc
                        .pages()
                        .get(page_index as u16)
                        .map_err(|e| e.to_string())?;
                    let config = PdfRenderConfig::new()
                        .set_target_width(w_px as Pixels)
                        .set_target_height(h_px as Pixels)
                        .set_clear_color(PdfColor::WHITE)
                        .clear_before_rendering(true);
                    let bitmap = page
                        .render_with_config(&config)
                        .map_err(|e| e.to_string())?;
                    Ok(Rendered {
                        width: bitmap.width() as usize,
                        height: bitmap.height() as usize,
                        rgba: bitmap.as_rgba_bytes(),
                    })
                })();
                let render_ms = rt0.elapsed().as_secs_f64() * 1000.0;
                match render_res {
                    Ok(rendered) => {
                        fields.push(("render_ok", Json::Bool(true)));
                        fields.push(("render_ms", Json::Num(render_ms)));
                        fields.push(("rendered_width", Json::Int(rendered.width as i64)));
                        fields.push(("rendered_height", Json::Int(rendered.height as i64)));
                        if let Some(orig) = original_render {
                            fields.push((
                                "pixel_diff",
                                compute_scalar_metrics(orig, &rendered).unwrap_or(Json::Null),
                            ));
                        } else if let Some(err) = original_render_error {
                            fields.push(("original_render_error", Json::Str(err.to_string())));
                        }
                    }
                    Err(e) => {
                        fields.push(("render_ok", Json::Bool(false)));
                        fields.push(("render_ms", Json::Num(render_ms)));
                        fields.push(("render_error", Json::Str(truncate_message(&e, 240))));
                    }
                }
            }
            Json::obj(fields)
        }
    }
}

// ---------------------------------------------------------------------------
// Reopen validation (mattar parser)
// ---------------------------------------------------------------------------

fn validate_reopen(
    saved_bytes: &[u8],
    expected_pages: usize,
    check_page: Option<usize>,
    original_page_text: Option<&str>,
    marker: Option<&str>,
    absent_text: Option<&str>,
) -> Json {
    let t0 = Instant::now();
    let res = PdfSession::open(Arc::new(saved_bytes.to_vec()), None);
    let ms = t0.elapsed().as_secs_f64() * 1000.0;
    match res {
        Err(e) => Json::obj(vec![
            ("ok", Json::Bool(false)),
            ("ms", Json::Num(ms)),
            ("error_kind", Json::Str(kind_of_pdf_error(&e).to_string())),
            ("error", Json::Str(truncate_message(&e.to_string(), 240))),
        ]),
        Ok(mut session) => {
            let page_count = session.page_count();
            let mut fields = vec![
                ("ok", Json::Bool(true)),
                ("ms", Json::Num(ms)),
                ("page_count", Json::Int(page_count as i64)),
                ("page_count_ok", Json::Bool(page_count == expected_pages)),
            ];
            if let Some(page) = check_page {
                if page >= page_count {
                    fields.push(("extract_ok", Json::Bool(false)));
                    fields.push(("extract_error", Json::Str("page out of bounds".into())));
                } else {
                    let et0 = Instant::now();
                    match session.extract_page_text(page) {
                        Ok(text) => {
                            fields.push(("extract_ok", Json::Bool(true)));
                            fields.push((
                                "extract_ms",
                                Json::Num(et0.elapsed().as_secs_f64() * 1000.0),
                            ));
                            fields.push(("text_chars", Json::Int(text.chars().count() as i64)));
                            if let Some(m) = marker {
                                fields.push(("marker_found", Json::Bool(text.contains(m))));
                            }
                            if let Some(orig) = original_page_text {
                                fields.push(("text_changed", Json::Bool(text != orig)));
                                fields.push((
                                    "text_char_delta",
                                    Json::Int(
                                        text.chars().count() as i64 - orig.chars().count() as i64,
                                    ),
                                ));
                            }
                            if let Some(absent) = absent_text {
                                fields.push((
                                    "removed_text_absent",
                                    Json::Bool(!text.contains(absent)),
                                ));
                            }
                        }
                        Err(e) => {
                            fields.push(("extract_ok", Json::Bool(false)));
                            fields.push((
                                "extract_ms",
                                Json::Num(et0.elapsed().as_secs_f64() * 1000.0),
                            ));
                            fields.push((
                                "extract_error_kind",
                                Json::Str(kind_of_pdf_error(&e).to_string()),
                            ));
                            fields.push((
                                "extract_error",
                                Json::Str(truncate_message(&e.to_string(), 240)),
                            ));
                        }
                    }
                }
            }
            Json::obj(fields)
        }
    }
}

// ---------------------------------------------------------------------------
// Worker
// ---------------------------------------------------------------------------

fn bind_pdfium() -> (Option<Pdfium>, bool, String) {
    match env::var("MATTAR_PDFIUM_LIB") {
        Ok(path) if !path.trim().is_empty() => match Pdfium::bind_to_library(&path) {
            Ok(bindings) => (Some(Pdfium::new(bindings)), true, String::new()),
            Err(e) => (None, true, truncate_message(&e.to_string(), 240)),
        },
        _ => match Pdfium::bind_to_system_library() {
            Ok(bindings) => (Some(Pdfium::new(bindings)), true, String::new()),
            Err(e) => (None, false, truncate_message(&e.to_string(), 240)),
        },
    }
}

fn peak_rss_kb() -> i64 {
    fs::read_to_string("/proc/self/status")
        .ok()
        .and_then(|s| {
            s.lines()
                .find(|l| l.starts_with("VmHWM:"))
                .and_then(|l| l.split_whitespace().nth(1))
                .and_then(|v| v.parse::<i64>().ok())
        })
        .unwrap_or(-1)
}

#[derive(Clone)]
struct Candidate {
    page: usize,
    node: TextNodeSummary,
}

struct EditSuccess {
    page: usize,
    node_id: String,
    node_chars: usize,
    original_node_text: String,
    new_text_chars: usize,
    page_dims: (f32, f32),
    original_page_text: String,
}

fn is_usable_repeat_char(c: char) -> bool {
    if matches!(c, '\u{FFFD}' | '\u{25A1}' | '\u{25AF}' | '\u{2423}') {
        return false;
    }
    if !c.is_whitespace() && !c.is_control() && ('\u{E000}'..='\u{F8FF}').contains(&c) {
        return false;
    }
    true
}

fn replacement_strategies(text: &str) -> Vec<(&'static str, String)> {
    let mut out = Vec::new();
    let repeat_char = text
        .chars()
        .find(|c| c.is_ascii_alphanumeric())
        .or_else(|| {
            text.chars()
                .find(|c| c.is_alphanumeric() && is_usable_repeat_char(*c))
        })
        .or_else(|| {
            text.chars()
                .find(|c| !c.is_whitespace() && !c.is_control() && is_usable_repeat_char(*c))
        });
    if let Some(ch) = repeat_char {
        out.push(("append_existing_char", format!("{text}{ch}")));
    } else {
        out.push(("append_novel_char", format!("{text}X")));
    }
    let chars: Vec<char> = text.chars().collect();
    let trimmed_len = text.trim_end().chars().count();
    let drop_len = if trimmed_len > 1 {
        Some(trimmed_len - 1)
    } else if chars.len() > 1 {
        Some(chars.len() - 1)
    } else {
        None
    };
    if let Some(len) = drop_len {
        let shorter: String = chars.iter().take(len).collect();
        if !shorter.trim().is_empty() && shorter != text {
            out.push(("drop_last_char", shorter));
        }
    }
    out
}

fn novel_character(text: &str) -> char {
    for ch in ['X', 'Q', 'Z', '7', '@'] {
        if !text.contains(ch) {
            return ch;
        }
    }
    'X'
}

fn placement_candidates(w: f32, h: f32) -> Vec<(f32, f32)> {
    let box_w = (w - 16.0).clamp(10.0, 120.0);
    let right = (w - 8.0 - box_w).max(8.0);
    let bottom = (h - 20.0).max(8.0);
    let mid_y = (h * 0.5).max(8.0);
    let mid_x = ((w - box_w) * 0.5).max(8.0);
    let raw = [
        (8.0, 8.0),
        (right, 8.0),
        (8.0, bottom),
        (right, bottom),
        (8.0, mid_y),
        (right, mid_y),
        (mid_x, 8.0),
        (mid_x, bottom),
        (mid_x, mid_y),
    ];
    let mut out: Vec<(f32, f32)> = Vec::new();
    for (x, y) in raw {
        let x = x.max(1.0);
        let y = y.max(1.0);
        if out
            .iter()
            .any(|(px, py)| (*px - x).abs() < 0.5 && (*py - y).abs() < 0.5)
        {
            continue;
        }
        out.push((x, y));
    }
    out
}

fn failed_attempt_json(page: usize, node_id: &str, stage: &str, op: &Op) -> Json {
    Json::obj(vec![
        ("page", Json::Int(page as i64)),
        ("node_id", Json::Str(node_id.to_string())),
        ("stage", Json::Str(stage.to_string())),
        ("error_kind", Json::Str(op.error_kind.clone())),
        ("error", Json::Str(op.error.clone())),
    ])
}

fn run_worker(path: &str, source: &str, max_pages_env: usize) -> Json {
    let wall_t0 = Instant::now();
    let pdfium_enabled = env::var("MATTAR_PDFIUM_LIB")
        .map(|v| !v.trim().is_empty())
        .unwrap_or(false);
    let (pdfium, pdfium_attempted, pdfium_bind_error) = if pdfium_enabled {
        bind_pdfium()
    } else {
        (None, false, "PDFium disabled".to_string())
    };

    let read_res = fs::read(path);
    let bytes = match read_res {
        Ok(b) => b,
        Err(e) => {
            return Json::obj(vec![
                ("schema_version", Json::Int(WORKER_SCHEMA_VERSION)),
                ("path", Json::Str(path.to_string())),
                ("source", Json::Str(source.to_string())),
                ("size_bytes", Json::Int(0)),
                (
                    "worker_wall_ms",
                    Json::Num(wall_t0.elapsed().as_secs_f64() * 1000.0),
                ),
                ("peak_rss_kb", Json::Int(peak_rss_kb())),
                ("pdfium_enabled", Json::Bool(pdfium_attempted)),
                ("pdfium_bind_error", Json::Str(pdfium_bind_error)),
                (
                    "open",
                    Json::obj(vec![
                        ("ok", Json::Bool(false)),
                        ("ms", Json::Num(0.0)),
                        ("error_kind", Json::Str("Io".into())),
                        ("error", Json::Str(truncate_message(&e.to_string(), 240))),
                    ]),
                ),
            ]);
        }
    };
    let size_bytes = bytes.len();
    let source_arc: Arc<dyn ByteSource> = Arc::new(bytes.clone());
    let open_t0 = Instant::now();
    let open_res = PdfSession::open(source_arc.clone(), None);
    let (open_op, session_opt) = finish_op(open_t0, open_res);
    let open_json = open_op.to_json();

    let Some(mut session) = session_opt else {
        return Json::obj(vec![
            ("schema_version", Json::Int(WORKER_SCHEMA_VERSION)),
            ("path", Json::Str(path.to_string())),
            ("source", Json::Str(source.to_string())),
            ("size_bytes", Json::Int(size_bytes as i64)),
            (
                "worker_wall_ms",
                Json::Num(wall_t0.elapsed().as_secs_f64() * 1000.0),
            ),
            ("peak_rss_kb", Json::Int(peak_rss_kb())),
            ("pdfium_enabled", Json::Bool(pdfium_attempted)),
            ("pdfium_bind_error", Json::Str(pdfium_bind_error)),
            ("open", open_json),
        ]);
    };

    let mut originals = pdfium.as_ref().map(|p| Originals::new(p, bytes.as_slice()));

    let page_count = session.page_count();
    let mut pages_tested = page_count.min(MAX_PAGES_HARD_CAP);
    if max_pages_env > 0 {
        pages_tested = pages_tested.min(max_pages_env);
    }

    let scan_t0 = Instant::now();
    let mut ok_pages = 0usize;
    let mut failed_pages = 0usize;
    let mut empty_pages = 0usize;
    let mut text_nodes_total = 0usize;
    let mut vector_nodes_total = 0usize;
    let mut text_chars_total = 0usize;
    let mut text_words_total = 0usize;
    let mut text_blocks_total = 0usize;
    let mut extracted_chars_total = 0usize;
    let mut columns_total = 0usize;
    let mut obstacles_total = 0usize;
    let mut unique_fonts: HashSet<String> = HashSet::new();
    let mut scene_ms_sum = 0.0f64;
    let mut text_nodes_ms_sum = 0.0f64;
    let mut extract_ms_sum = 0.0f64;
    let mut vector_ms_sum = 0.0f64;
    let mut blocks_ms_sum = 0.0f64;
    let mut page_failures: Vec<Json> = Vec::new();
    let mut candidates: Vec<Candidate> = Vec::new();
    let mut page_dims: HashMap<usize, (f32, f32)> = HashMap::new();
    let mut page0_text: Option<String> = None;

    for p in 0..pages_tested {
        let st0 = Instant::now();
        let scene_res = session.ensure_page_scene(p);
        scene_ms_sum += st0.elapsed().as_secs_f64() * 1000.0;
        match scene_res {
            Err(e) => {
                failed_pages += 1;
                if page_failures.len() < MAX_PAGE_FAILURES_RECORDED {
                    page_failures.push(Json::obj(vec![
                        ("page", Json::Int(p as i64)),
                        ("stage", Json::Str("scene".into())),
                        ("error_kind", Json::Str(kind_of_pdf_error(&e).to_string())),
                        ("error", Json::Str(truncate_message(&e.to_string(), 240))),
                    ]));
                }
                continue;
            }
            Ok(scene) => {
                ok_pages += 1;
                page_dims.insert(p, (scene.width_pt, scene.height_pt));
                columns_total += scene.columns.len();
                obstacles_total += scene.obstacles.len();
                for fk in scene.page_font_keys.iter() {
                    unique_fonts.insert(fk.clone());
                }
                for keys in scene.form_font_keys.values() {
                    for fk in keys {
                        unique_fonts.insert(fk.clone());
                    }
                }

                let nt0 = Instant::now();
                match session.list_text_nodes(p) {
                    Ok(nodes) => {
                        text_nodes_total += nodes.len();
                        if nodes.is_empty() {
                            empty_pages += 1;
                        }
                        let mut per_page_candidates = 0usize;
                        for node in nodes.iter() {
                            let chars = node.text.chars().count();
                            text_chars_total += chars;
                            text_words_total += node.text.split_whitespace().count();
                            if !node.text.trim().is_empty()
                                && candidates.len() < MAX_CANDIDATES
                                && per_page_candidates < MAX_CANDIDATES_PER_PAGE
                            {
                                candidates.push(Candidate {
                                    page: p,
                                    node: node.clone(),
                                });
                                per_page_candidates += 1;
                            }
                        }
                    }
                    Err(e) => {
                        if page_failures.len() < MAX_PAGE_FAILURES_RECORDED {
                            page_failures.push(Json::obj(vec![
                                ("page", Json::Int(p as i64)),
                                ("stage", Json::Str("list_text_nodes".into())),
                                ("error_kind", Json::Str(kind_of_pdf_error(&e).to_string())),
                                ("error", Json::Str(truncate_message(&e.to_string(), 240))),
                            ]));
                        }
                    }
                }
                text_nodes_ms_sum += nt0.elapsed().as_secs_f64() * 1000.0;

                let vt0 = Instant::now();
                match session.list_vector_nodes(p) {
                    Ok(vecs) => vector_nodes_total += vecs.len(),
                    Err(e) => {
                        if page_failures.len() < MAX_PAGE_FAILURES_RECORDED {
                            page_failures.push(Json::obj(vec![
                                ("page", Json::Int(p as i64)),
                                ("stage", Json::Str("list_vector_nodes".into())),
                                ("error_kind", Json::Str(kind_of_pdf_error(&e).to_string())),
                                ("error", Json::Str(truncate_message(&e.to_string(), 240))),
                            ]));
                        }
                    }
                }
                vector_ms_sum += vt0.elapsed().as_secs_f64() * 1000.0;

                let bt0 = Instant::now();
                match session.list_text_blocks(p, true) {
                    Ok(blocks) => text_blocks_total += blocks.len(),
                    Err(e) => {
                        if page_failures.len() < MAX_PAGE_FAILURES_RECORDED {
                            page_failures.push(Json::obj(vec![
                                ("page", Json::Int(p as i64)),
                                ("stage", Json::Str("list_text_blocks".into())),
                                ("error_kind", Json::Str(kind_of_pdf_error(&e).to_string())),
                                ("error", Json::Str(truncate_message(&e.to_string(), 240))),
                            ]));
                        }
                    }
                }
                blocks_ms_sum += bt0.elapsed().as_secs_f64() * 1000.0;

                let et0 = Instant::now();
                match session.extract_page_text(p) {
                    Ok(text) => {
                        extracted_chars_total += text.chars().count();
                        if p == 0 {
                            page0_text = Some(text);
                        }
                    }
                    Err(e) => {
                        if page_failures.len() < MAX_PAGE_FAILURES_RECORDED {
                            page_failures.push(Json::obj(vec![
                                ("page", Json::Int(p as i64)),
                                ("stage", Json::Str("extract_text".into())),
                                ("error_kind", Json::Str(kind_of_pdf_error(&e).to_string())),
                                ("error", Json::Str(truncate_message(&e.to_string(), 240))),
                            ]));
                        }
                    }
                }
                extract_ms_sum += et0.elapsed().as_secs_f64() * 1000.0;
            }
        }
    }
    let scan_ms = scan_t0.elapsed().as_secs_f64() * 1000.0;

    // ---- Baseline saves (no edits; scenes already parsed) ----
    let page0_render_spec = page_dims.get(&0).map(|(w, h)| {
        let (w_px, h_px) = render_dims(*w, *h);
        (0usize, w_px, h_px)
    });
    let mut baseline_fields = Vec::new();
    for (label, mode) in [
        ("incremental", SaveMode::Incremental),
        ("full", SaveMode::FullOptimize),
    ] {
        let t0 = Instant::now();
        let res = session.compile_save(mode);
        let (op, saved) = finish_op(t0, res);
        let value = match saved {
            Some(saved_bytes) => {
                let check_page = page0_text.as_ref().map(|_| 0usize);
                let reopen = validate_reopen(
                    &saved_bytes,
                    page_count,
                    check_page,
                    page0_text.as_deref(),
                    None,
                    None,
                );
                let mut orig_render: Option<Rendered> = None;
                let mut orig_err: Option<String> = None;
                if let Some((p, _, _)) = page0_render_spec {
                    if let Some(dims) = page_dims.get(&p).copied() {
                        let (r, e) = original_for_page(&mut originals, p, dims);
                        orig_render = r;
                        orig_err = e;
                    }
                }
                let pdfium_val = pdfium_validate(
                    pdfium.as_ref(),
                    &pdfium_bind_error,
                    &saved_bytes,
                    page_count,
                    page0_render_spec,
                    orig_render.as_ref(),
                    orig_err.as_deref(),
                );
                Json::obj(vec![
                    ("op", op.to_json()),
                    ("bytes", Json::Int(saved_bytes.len() as i64)),
                    ("reopen", reopen),
                    ("pdfium", pdfium_val),
                ])
            }
            None => Json::obj(vec![("op", op.to_json())]),
        };
        baseline_fields.push((label, value));
    }
    let baseline_json = Json::Obj(
        baseline_fields
            .into_iter()
            .map(|(k, v)| (k.to_string(), v))
            .collect(),
    );

    // ---- Edit existing text path ----
    let mut edit_session_opt: Option<PdfSession> = None;
    let mut edit_success: Option<EditSuccess> = None;
    let mut edit_fields: Vec<(String, Json)> = Vec::new();
    let mut edit_attempts: Vec<Json> = Vec::new();
    let mut edit_candidates_tried = 0usize;

    if candidates.is_empty() {
        edit_fields.push(("candidates_tried".into(), Json::Int(0)));
        edit_fields.push((
            "skip_reason".into(),
            Json::Str("no non-empty text node found".into()),
        ));
    } else {
        for cand in candidates.iter().take(MAX_CANDIDATE_ATTEMPTS) {
            edit_candidates_tried += 1;
            let mut base_fork = session.fork_for_edit();
            let pt0 = Instant::now();
            let promote_res = base_fork.promote_node(cand.page, &cand.node.id);
            let (promote_op, _) = finish_op(pt0, promote_res);
            if !promote_op.ok {
                edit_attempts.push(failed_attempt_json(
                    cand.page,
                    &cand.node.id,
                    "promote",
                    &promote_op,
                ));
                continue;
            }
            let original_page_text = base_fork.extract_page_text(cand.page).unwrap_or_default();
            let strategies = replacement_strategies(&cand.node.text);
            let mut succeeded = None;
            for (strategy, new_text) in strategies {
                let mut trial = base_fork.fork_for_edit();
                let rt0 = Instant::now();
                let replace_res = trial.replace_text(
                    cand.page,
                    &cand.node.id,
                    new_text.clone(),
                    new_text.chars().count(),
                    None,
                    2000,
                );
                let (replace_op, frame) = finish_op(rt0, replace_res);
                if replace_op.ok {
                    if let Some(reason) = trial.check_text_collision(cand.page, &cand.node.id) {
                        let collision_op = Op {
                            ok: false,
                            ms: replace_op.ms,
                            error_kind: "LayoutCollision".to_string(),
                            error: truncate_message(&reason, 240),
                        };
                        let stage = format!("collision_after_{strategy}");
                        edit_attempts.push(failed_attempt_json(
                            cand.page,
                            &cand.node.id,
                            &stage,
                            &collision_op,
                        ));
                        continue;
                    }
                    succeeded = Some((strategy, new_text, replace_op, frame, trial));
                    break;
                }
                let stage = format!("replace_{strategy}");
                edit_attempts.push(failed_attempt_json(
                    cand.page,
                    &cand.node.id,
                    &stage,
                    &replace_op,
                ));
            }
            let Some((strategy, new_text, replace_op, frame, trial)) = succeeded else {
                continue;
            };
            let dims = page_dims.get(&cand.page).copied().unwrap_or((612.0, 792.0));
            let new_text_chars = new_text.chars().count();
            let success = EditSuccess {
                page: cand.page,
                node_id: cand.node.id.clone(),
                node_chars: cand.node.text.chars().count(),
                original_node_text: cand.node.text.clone(),
                new_text_chars,
                page_dims: dims,
                original_page_text,
            };
            edit_fields.push((
                "candidates_tried".into(),
                Json::Int(edit_candidates_tried as i64),
            ));
            edit_fields.push(("failed_attempts".into(), Json::Arr(edit_attempts.clone())));
            edit_fields.push(("page".into(), Json::Int(success.page as i64)));
            edit_fields.push(("node_id".into(), Json::Str(success.node_id.clone())));
            edit_fields.push(("node_chars".into(), Json::Int(success.node_chars as i64)));
            edit_fields.push((
                "original_node_text".into(),
                Json::Str(truncate_message(&success.original_node_text, 120)),
            ));
            edit_fields.push(("strategy".into(), Json::Str(strategy.to_string())));
            edit_fields.push((
                "new_text_chars".into(),
                Json::Int(success.new_text_chars as i64),
            ));
            edit_fields.push(("promote".into(), promote_op.to_json()));
            edit_fields.push(("replace".into(), replace_op.to_json()));
            if let Some(frame) = frame {
                edit_fields.push((
                    "frame_bytes".into(),
                    Json::Int(frame.display_list_bytes.len() as i64),
                ));
                edit_fields.push((
                    "needs_static_rebake".into(),
                    Json::Bool(frame.needs_static_rebake),
                ));
            }
            edit_success = Some(success);
            edit_session_opt = Some(trial);
            break;
        }
        if edit_success.is_none() {
            edit_fields.push((
                "candidates_tried".into(),
                Json::Int(edit_candidates_tried as i64),
            ));
            edit_fields.push(("failed_attempts".into(), Json::Arr(edit_attempts)));
        }
    }

    if let (Some(mut edit_session), Some(edit)) = (edit_session_opt.take(), edit_success.as_ref()) {
        let collision_after = edit_session.check_text_collision(edit.page, &edit.node_id);
        let fidelity_after = edit_session.check_text_edit_fidelity(edit.page, &edit.node_id);
        edit_fields.push((
            "collision_after".into(),
            collision_after
                .as_deref()
                .map(|s| Json::Str(truncate_message(s, 200)))
                .unwrap_or(Json::Null),
        ));
        edit_fields.push((
            "fidelity_warning_after".into(),
            fidelity_after
                .as_deref()
                .map(|s| Json::Str(truncate_message(s, 200)))
                .unwrap_or(Json::Null),
        ));

        // Inline style operation.
        let style_end = edit.new_text_chars.min(3);
        let st0 = Instant::now();
        let style_res = edit_session.apply_inline_style(
            edit.page,
            &edit.node_id,
            0,
            style_end,
            None,
            None,
            Some(true),
            None,
            Some(0xFFFF_0000),
            None,
            None,
            None,
            None,
            None,
            2001,
        );
        let (style_op, _) = finish_op(st0, style_res);
        edit_fields.push(("style".into(), style_op.to_json()));

        // Layer preview PDFs.
        let swt0 = Instant::now();
        let sw_res = edit_session.build_layer_preview_pdfs(edit.page);
        let (sw_op, sw) = finish_op(swt0, sw_res);
        let mut sw_fields = vec![("op".into(), sw_op.to_json())];
        if let Some(sw) = sw {
            sw_fields.push((
                "underlay_bytes".into(),
                Json::Int(sw.underlay_pdf.len() as i64),
            ));
            sw_fields.push((
                "overlay_bytes".into(),
                sw.overlay_pdf
                    .as_ref()
                    .map(|b| Json::Int(b.len() as i64))
                    .unwrap_or(Json::Null),
            ));
        }
        edit_fields.push(("layer_preview".into(), Json::Obj(sw_fields)));

        // Preview page compile.
        let pvt0 = Instant::now();
        let pv_res = edit_session.compile_preview_page(edit.page);
        let (pv_op, pv) = finish_op(pvt0, pv_res);
        let mut pv_fields = vec![("op".into(), pv_op.to_json())];
        if let Some(pv) = pv {
            pv_fields.push(("bytes".into(), Json::Int(pv.pdf_bytes.len() as i64)));
        }
        edit_fields.push(("preview".into(), Json::Obj(pv_fields)));

        // Probe: edit to a character absent from the original subset font.
        let mut probe_session = session.fork_for_edit();
        let novel = novel_character(&edit.original_node_text);
        let probe_text = format!("{}{novel}", edit.original_node_text);
        let probe_len = probe_text.chars().count();
        let ppt0 = Instant::now();
        let probe_promote = probe_session.promote_node(edit.page, &edit.node_id);
        let (probe_promote_op, _) = finish_op(ppt0, probe_promote);
        let mut probe_fields = vec![
            ("char".into(), Json::Str(novel.to_string())),
            ("promote".into(), probe_promote_op.to_json()),
        ];
        if probe_promote_op.ok {
            let prt0 = Instant::now();
            let probe_replace = probe_session.replace_text(
                edit.page,
                &edit.node_id,
                probe_text,
                probe_len,
                None,
                2002,
            );
            let (probe_replace_op, _) = finish_op(prt0, probe_replace);
            let probe_fidelity = probe_session
                .check_text_collision(edit.page, &edit.node_id)
                .or_else(|| probe_session.check_text_edit_fidelity(edit.page, &edit.node_id));
            probe_fields.push(("replace".into(), probe_replace_op.to_json()));
            probe_fields.push((
                "fidelity_warning".into(),
                probe_fidelity
                    .as_deref()
                    .map(|s| Json::Str(truncate_message(s, 200)))
                    .unwrap_or(Json::Null),
            ));
            if probe_replace_op.ok {
                let pvt0 = Instant::now();
                let probe_preview = probe_session.compile_preview_page(edit.page);
                let (probe_preview_op, _) = finish_op(pvt0, probe_preview);
                probe_fields.push(("preview".into(), probe_preview_op.to_json()));
            }
        }
        edit_fields.push(("novel_char".into(), Json::Obj(probe_fields)));

        // Render the original page once for pixel comparison against saved versions.
        let (orig_render, orig_err) = original_for_page(&mut originals, edit.page, edit.page_dims);
        let (w_px, h_px) = render_dims(edit.page_dims.0, edit.page_dims.1);

        // Save both modes after edits and validate.
        for (label, mode) in [
            ("save_incremental", SaveMode::Incremental),
            ("save_full", SaveMode::FullOptimize),
        ] {
            let t0 = Instant::now();
            let res = edit_session.compile_save(mode);
            let (op, saved) = finish_op(t0, res);
            let value = match saved {
                Some(saved_bytes) => {
                    let reopen = validate_reopen(
                        &saved_bytes,
                        page_count,
                        Some(edit.page),
                        Some(&edit.original_page_text),
                        None,
                        None,
                    );
                    let pdfium_val = pdfium_validate(
                        pdfium.as_ref(),
                        &pdfium_bind_error,
                        &saved_bytes,
                        page_count,
                        Some((edit.page, w_px, h_px)),
                        orig_render.as_ref(),
                        orig_err.as_deref(),
                    );
                    Json::obj(vec![
                        ("op", op.to_json()),
                        ("bytes", Json::Int(saved_bytes.len() as i64)),
                        ("reopen", reopen),
                        ("pdfium", pdfium_val),
                    ])
                }
                None => Json::obj(vec![("op", op.to_json())]),
            };
            edit_fields.push((label.to_string(), value));
        }
    }

    // ---- Add text path (on page 0 if it parsed) ----
    let mut add_fields: Vec<(String, Json)> = Vec::new();
    if let Some(dims) = page_dims.get(&0).copied() {
        add_fields.push(("attempted".into(), Json::Bool(true)));
        let mut add_session: Option<PdfSession> = None;
        let mut add_result: Option<AddedTextResult> = None;
        let mut placement_failures: Vec<Json> = Vec::new();
        let mut last_attempt_op = Op::skipped("no placement attempted");
        let mut placements_tried = 0usize;
        let mut chosen_pos = (8.0f32, 8.0f32);
        let box_w = (dims.0 - 16.0).clamp(10.0, 120.0);
        for (x, y) in placement_candidates(dims.0, dims.1) {
            placements_tried += 1;
            let mut trial = session.fork_for_edit();
            let req = AddTextRequest {
                page_index: 0,
                text: "MATTAR_INSERT".to_string(),
                x_pt: x,
                y_pt: y,
                width_pt: box_w,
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
                timestamp_ms: 3000,
            };
            let t0 = Instant::now();
            let add_res = trial.add_text_node(req);
            let (add_op, added) = finish_op(t0, add_res);
            if add_op.ok {
                if let Some(added) = added {
                    add_session = Some(trial);
                    add_result = Some(added);
                    last_attempt_op = add_op.clone();
                    chosen_pos = (x, y);
                    break;
                }
            }
            placement_failures.push(Json::obj(vec![
                ("x_pt", Json::Num(f64::from(x))),
                ("y_pt", Json::Num(f64::from(y))),
                ("op", add_op.to_json()),
            ]));
            last_attempt_op = add_op;
        }
        add_fields.push((
            "placement_attempts".into(),
            Json::Int(placements_tried as i64),
        ));
        if let (Some(mut add_session), Some(added)) = (add_session, add_result) {
            add_fields.push(("x_pt".into(), Json::Num(f64::from(chosen_pos.0))));
            add_fields.push(("y_pt".into(), Json::Num(f64::from(chosen_pos.1))));
            add_fields.push(("op".into(), last_attempt_op.to_json()));
            if !placement_failures.is_empty() {
                add_fields.push(("placement_failures".into(), Json::Arr(placement_failures)));
            }
            add_fields.push((
                "frame_bytes".into(),
                Json::Int(added.frame.display_list_bytes.len() as i64),
            ));
            let pvt0 = Instant::now();
            let pv_res = add_session.compile_preview_page(0);
            let (pv_op, pv_res) = finish_op(pvt0, pv_res);
            let mut pv_fields = vec![("op".into(), pv_op.to_json())];
            if let Some(pv) = pv_res {
                pv_fields.push(("bytes".into(), Json::Int(pv.pdf_bytes.len() as i64)));
            }
            add_fields.push(("preview".into(), Json::Obj(pv_fields)));

            let (orig_render, orig_err) = original_for_page(&mut originals, 0, dims);
            let (w_px, h_px) = render_dims(dims.0, dims.1);

            let st = Instant::now();
            let save_res = add_session.compile_save(SaveMode::Incremental);
            let (save_op, saved) = finish_op(st, save_res);
            let value = match saved {
                Some(saved_bytes) => {
                    let reopen = validate_reopen(
                        &saved_bytes,
                        page_count,
                        Some(0),
                        None,
                        Some("MATTAR_INSERT"),
                        None,
                    );
                    let pdfium_val = pdfium_validate(
                        pdfium.as_ref(),
                        &pdfium_bind_error,
                        &saved_bytes,
                        page_count,
                        Some((0, w_px, h_px)),
                        orig_render.as_ref(),
                        orig_err.as_deref(),
                    );
                    Json::obj(vec![
                        ("op", save_op.to_json()),
                        ("bytes", Json::Int(saved_bytes.len() as i64)),
                        ("reopen", reopen),
                        ("pdfium", pdfium_val),
                    ])
                }
                None => Json::obj(vec![("op", save_op.to_json())]),
            };
            add_fields.push(("save_incremental".into(), value));
        } else {
            add_fields.push(("op".into(), last_attempt_op.to_json()));
            add_fields.push(("placement_failures".into(), Json::Arr(placement_failures)));
        }
    } else {
        add_fields.push(("attempted".into(), Json::Bool(false)));
        add_fields.push((
            "skip_reason".into(),
            Json::Str("page 0 scene failed to parse".into()),
        ));
    }

    // ---- Redact path ----
    let mut redact_fields: Vec<(String, Json)> = Vec::new();
    if let Some(cand) = candidates.first() {
        let mut redact_session = session.fork_for_edit();
        let node = &cand.node;
        let rect = PdfRect {
            left: node.left_pt - 2.0,
            top: node.top_pt - 2.0,
            right: node.right_pt + 2.0,
            bottom: node.bottom_pt + 2.0,
        };
        let original_page_text = redact_session.extract_page_text(cand.page).ok();
        let node_trimmed = node.text.trim();
        let absent_text = if node_trimmed.chars().count() >= 3
            && original_page_text
                .as_deref()
                .is_some_and(|t| t.contains(node_trimmed))
        {
            Some(node_trimmed.to_string())
        } else {
            None
        };
        let t0 = Instant::now();
        let red_res = redact_session.redact_region(cand.page, rect, 0xFFFF_FFFF, 4000);
        let (red_op, red) = finish_op(t0, red_res);
        redact_fields.push(("attempted".into(), Json::Bool(true)));
        redact_fields.push(("page".into(), Json::Int(cand.page as i64)));
        redact_fields.push((
            "node_chars".into(),
            Json::Int(node.text.chars().count() as i64),
        ));
        redact_fields.push(("op".into(), red_op.to_json()));
        if let Some((frame, stripped)) = red {
            redact_fields.push(("stripped_nodes".into(), Json::Int(stripped as i64)));
            redact_fields.push((
                "frame_bytes".into(),
                Json::Int(frame.display_list_bytes.len() as i64),
            ));
            let st = Instant::now();
            let save_res = redact_session.compile_save(SaveMode::FullOptimize);
            let (save_op, saved) = finish_op(st, save_res);
            let value = match saved {
                Some(saved_bytes) => {
                    let reopen = validate_reopen(
                        &saved_bytes,
                        page_count,
                        Some(cand.page),
                        original_page_text.as_deref(),
                        None,
                        absent_text.as_deref(),
                    );
                    let dims = page_dims.get(&cand.page).copied().unwrap_or((612.0, 792.0));
                    let (orig_render, orig_err) =
                        original_for_page(&mut originals, cand.page, dims);
                    let (w_px, h_px) = render_dims(dims.0, dims.1);
                    let pdfium_val = pdfium_validate(
                        pdfium.as_ref(),
                        &pdfium_bind_error,
                        &saved_bytes,
                        page_count,
                        Some((cand.page, w_px, h_px)),
                        orig_render.as_ref(),
                        orig_err.as_deref(),
                    );
                    Json::obj(vec![
                        ("op", save_op.to_json()),
                        ("bytes", Json::Int(saved_bytes.len() as i64)),
                        ("reopen", reopen),
                        ("pdfium", pdfium_val),
                    ])
                }
                None => Json::obj(vec![("op", save_op.to_json())]),
            };
            redact_fields.push(("save_full".into(), value));
        }
    } else {
        redact_fields.push(("attempted".into(), Json::Bool(false)));
        redact_fields.push((
            "skip_reason".into(),
            Json::Str("no text node candidate".into()),
        ));
    }

    let page_scan = Json::obj(vec![
        ("total_ms", Json::Num(scan_ms)),
        ("ok_pages", Json::Int(ok_pages as i64)),
        ("failed_pages", Json::Int(failed_pages as i64)),
        ("empty_text_pages", Json::Int(empty_pages as i64)),
        ("scene_ms_sum", Json::Num(scene_ms_sum)),
        ("text_nodes_ms_sum", Json::Num(text_nodes_ms_sum)),
        ("extract_ms_sum", Json::Num(extract_ms_sum)),
        ("vector_ms_sum", Json::Num(vector_ms_sum)),
        ("blocks_ms_sum", Json::Num(blocks_ms_sum)),
        ("text_nodes", Json::Int(text_nodes_total as i64)),
        ("vector_nodes", Json::Int(vector_nodes_total as i64)),
        ("text_blocks", Json::Int(text_blocks_total as i64)),
        ("text_chars", Json::Int(text_chars_total as i64)),
        ("text_words", Json::Int(text_words_total as i64)),
        ("extracted_chars", Json::Int(extracted_chars_total as i64)),
        ("columns", Json::Int(columns_total as i64)),
        ("obstacles", Json::Int(obstacles_total as i64)),
        (
            "unique_font_resources",
            Json::Int(unique_fonts.len() as i64),
        ),
        ("page_failures", Json::Arr(page_failures)),
    ]);

    Json::obj(vec![
        ("schema_version", Json::Int(WORKER_SCHEMA_VERSION)),
        ("path", Json::Str(path.to_string())),
        ("source", Json::Str(source.to_string())),
        ("size_bytes", Json::Int(size_bytes as i64)),
        (
            "worker_wall_ms",
            Json::Num(wall_t0.elapsed().as_secs_f64() * 1000.0),
        ),
        ("peak_rss_kb", Json::Int(peak_rss_kb())),
        ("pdfium_enabled", Json::Bool(pdfium_attempted)),
        ("pdfium_bind_error", Json::Str(pdfium_bind_error)),
        ("open", open_json),
        ("page_count", Json::Int(page_count as i64)),
        ("pages_tested", Json::Int(pages_tested as i64)),
        ("pages_truncated", Json::Bool(pages_tested < page_count)),
        ("max_pages_hard_cap", Json::Int(MAX_PAGES_HARD_CAP as i64)),
        ("page_scan", page_scan),
        ("baseline_saves", baseline_json),
        ("edit", Json::Obj(edit_fields)),
        ("add_text", Json::Obj(add_fields)),
        ("redact", Json::Obj(redact_fields)),
    ])
}

fn main() {
    let args: Vec<String> = env::args().collect();
    if args.len() < 3 {
        eprintln!("usage: corpus_bench <pdf_path> <source>");
        std::process::exit(2);
    }
    let path = args[1].clone();
    let source = args[2].clone();
    let max_pages_env = env::var("MATTAR_BENCH_MAX_PAGES")
        .ok()
        .and_then(|v| v.parse::<usize>().ok())
        .unwrap_or(0);

    let result = catch_unwind(AssertUnwindSafe(|| {
        run_worker(&path, &source, max_pages_env)
    }));
    match result {
        Ok(json) => println!("{}", json.stringify()),
        Err(payload) => {
            let msg = if let Some(s) = payload.downcast_ref::<&str>() {
                (*s).to_string()
            } else if let Some(s) = payload.downcast_ref::<String>() {
                s.clone()
            } else {
                "non-string panic payload".to_string()
            };
            let json = Json::obj(vec![
                ("schema_version", Json::Int(WORKER_SCHEMA_VERSION)),
                ("path", Json::Str(path)),
                ("source", Json::Str(source)),
                ("panic", Json::Str(truncate_message(&msg, 400))),
                ("peak_rss_kb", Json::Int(peak_rss_kb())),
            ]);
            println!("{}", json.stringify());
        }
    }
}
