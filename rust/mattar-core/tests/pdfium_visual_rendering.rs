//! PDFium visual rendering test suite (PDFium + tiny-skia MTRD v2 Vector Compositor).
//!
//! Renders ground-truth PDF pages via `pdfium-render` against a native Linux `libpdfium.so`,
//! composites live MTRD v2 `skrifa` vector paths onto the `3 Tr` underlay bitmap via `tiny-skia`,
//! and verifies:
//!   1. **Enter-Edit Identity** (Original PDFium vs. Underlay + Live MTRD v2 Composite)
//!   2. **Forced-Splice Round-Trip Identity** (Original PDFium vs. `compile_save_force_splice` PDFium)
//!   3. **Edited Live-vs-Committed Comparison** (Underlay + Live Edited MTRD v2 vs. Saved Edited PDFium)
//!
//! Produces full-page SSIM, cropped edited-line bounding-box SSIM, `outsidePixels`,
//! `previewMaxDeltaPt`, 3-panel PNG diff artifacts (`Expected | Actual | Diff Heatmap`), and
//! a Markdown report at `rust/target/visual-diffs/visual_report.md`.

use std::collections::HashMap;
use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Arc;

use mattar_core::display_list::{FLAG_HAS_HIGHLIGHTS, MAGIC, STYLE_PATH_IN_PAGE_SPACE, VERSION};
use mattar_core::scene::{OutlineOp, PdfMatrix, PdfRect, pdf_point_to_visual};
use mattar_core::{PdfSession, SaveMode};
use pdfium_render::prelude::*;
use tiny_skia::{
    BlendMode as SkiaBlendMode, FillRule, IntSize, Mask, Paint, Path as SkiaPath, PathBuilder,
    Pixmap, Rect, Stroke, Transform,
};

const RENDER_DPI: f32 = 150.0;
const PT_TO_PX: f32 = RENDER_DPI / 72.0;

struct RenderedImage {
    width: usize,
    height: usize,
    /// Tightly packed RGBA8 (straight / opaque-white-composited) pixels.
    rgba: Vec<u8>,
}

struct MtrdDecoded {
    outlines: HashMap<u32, Vec<OutlineOp>>,
    glyphs: Vec<MtrdGlyph>,
    underlines: Vec<MtrdUnderline>,
    clips: Vec<(bool, Vec<OutlineOp>)>,
    highlights: Vec<MtrdHighlight>,
}

struct MtrdHighlight {
    left: f32,
    top: f32,
    right: f32,
    bottom: f32,
    color_argb: u32,
}

struct MtrdGlyph {
    outline_id: u32,
    x_pt: f32,
    baseline_pt: f32,
    font_size_pt: f32,
    color_argb: u32,
    char_utf16: u16,
    render_mode: u8,
    blend_mode: u8,
    style_flags: u8,
    stroke_color_argb: u32,
    stroke_width_pt: f32,
}

struct MtrdUnderline {
    x0: f32,
    y0: f32,
    x1: f32,
    y1: f32,
    stroke_width_pt: f32,
    color_argb: u32,
}

struct DocScoreRow {
    name: String,
    enter_full_ssim: f64,
    enter_line_ssim: f64,
    enter_outside_px: usize,
    preview_max_delta_pt: f32,
    forced_full_ssim: f64,
    forced_line_ssim: f64,
    forced_outside_px: usize,
    edit_line_ssim: f64,
    edit_outside_px: usize,
    passed: bool,
    note: String,
}

fn bind_pdfium() -> Option<Pdfium> {
    let enforce = env::var("MATTAR_VISUAL_ENFORCE").ok().as_deref() == Some("1");

    if let Ok(lib_path) = env::var("MATTAR_PDFIUM_LIB") {
        let p = PathBuf::from(&lib_path);
        match Pdfium::bind_to_library(&p) {
            Ok(bindings) => return Some(Pdfium::new(bindings)),
            Err(e) => {
                if enforce {
                    panic!(
                        "MATTAR_VISUAL_ENFORCE=1 but failed binding MATTAR_PDFIUM_LIB={lib_path}: {e}"
                    );
                }
                eprintln!("Skipping visual parity test: failed binding {lib_path}: {e}");
                return None;
            }
        }
    }

    match Pdfium::bind_to_system_library() {
        Ok(bindings) => Some(Pdfium::new(bindings)),
        Err(e) => {
            if enforce {
                panic!(
                    "MATTAR_VISUAL_ENFORCE=1 but libpdfium.so was not found (set MATTAR_PDFIUM_LIB): {e}"
                );
            }
            eprintln!("Skipping visual parity test (set MATTAR_PDFIUM_LIB to enable): {e}");
            None
        }
    }
}

fn diff_output_dir() -> PathBuf {
    let manifest_dir = Path::new(env!("CARGO_MANIFEST_DIR"));
    let dir = manifest_dir.join("../target/visual-diffs");
    let _ = fs::create_dir_all(&dir);
    dir
}

fn render_page_pdfium(
    pdfium: &Pdfium,
    pdf_bytes: &[u8],
    page_index: usize,
    width_pt: f32,
    height_pt: f32,
) -> RenderedImage {
    let w_px = ((width_pt * PT_TO_PX).round() as usize).max(16);
    let h_px = ((height_pt * PT_TO_PX).round() as usize).max(16);

    let doc = pdfium
        .load_pdf_from_byte_slice(pdf_bytes, None)
        .expect("PDFium failed loading PDF bytes");
    let page = doc
        .pages()
        .get(page_index as u16)
        .expect("PDFium failed fetching page");

    let config = PdfRenderConfig::new()
        .set_target_width(w_px as Pixels)
        .set_target_height(h_px as Pixels)
        .set_clear_color(PdfColor::WHITE)
        .clear_before_rendering(true);

    let bitmap = page
        .render_with_config(&config)
        .expect("PDFium render_with_config failed");
    let bw = bitmap.width() as usize;
    let bh = bitmap.height() as usize;
    let rgba = bitmap.as_rgba_bytes();

    RenderedImage {
        width: bw,
        height: bh,
        rgba,
    }
}

/// Decodes MTRD v2 binary bytes produced by `mattar-core` into outlines, glyphs, underlines, and clips.
fn decode_mtrd(bytes: &[u8]) -> MtrdDecoded {
    let mut pos = 0usize;
    let read_u8 = |p: &mut usize| -> u8 {
        let v = bytes[*p];
        *p += 1;
        v
    };
    let read_u16 = |p: &mut usize| -> u16 {
        let v = u16::from_le_bytes([bytes[*p], bytes[*p + 1]]);
        *p += 2;
        v
    };
    let read_u32 = |p: &mut usize| -> u32 {
        let v = u32::from_le_bytes([bytes[*p], bytes[*p + 1], bytes[*p + 2], bytes[*p + 3]]);
        *p += 4;
        v
    };
    let read_u64 = |p: &mut usize| -> u64 {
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
        v
    };
    let read_f32 = |p: &mut usize| -> f32 { f32::from_bits(read_u32(p)) };

    let read_ops = |p: &mut usize| -> Vec<OutlineOp> {
        let count = read_u32(p) as usize;
        let mut ops = Vec::with_capacity(count);
        for _ in 0..count {
            match read_u8(p) {
                0 => {
                    let x = read_f32(p);
                    let y = read_f32(p);
                    ops.push(OutlineOp::MoveTo(x, y));
                }
                1 => {
                    let x = read_f32(p);
                    let y = read_f32(p);
                    ops.push(OutlineOp::LineTo(x, y));
                }
                2 => {
                    let cx = read_f32(p);
                    let cy = read_f32(p);
                    let x = read_f32(p);
                    let y = read_f32(p);
                    ops.push(OutlineOp::QuadTo(cx, cy, x, y));
                }
                3 => {
                    let c1x = read_f32(p);
                    let c1y = read_f32(p);
                    let c2x = read_f32(p);
                    let c2y = read_f32(p);
                    let x = read_f32(p);
                    let y = read_f32(p);
                    ops.push(OutlineOp::CubicTo(c1x, c1y, c2x, c2y, x, y));
                }
                _ => ops.push(OutlineOp::Close),
            }
        }
        ops
    };

    let magic = read_u32(&mut pos);
    assert_eq!(magic, MAGIC, "Invalid MTRD magic");
    let version = read_u16(&mut pos);
    assert!(
        version == 1 || version == VERSION,
        "Unsupported MTRD version {version}"
    );
    let flags = read_u16(&mut pos);
    let _revision = read_u64(&mut pos);
    let outline_count = read_u32(&mut pos) as usize;
    let glyph_count = read_u32(&mut pos) as usize;
    let caret_count = read_u32(&mut pos) as usize;
    let sel_count = read_u16(&mut pos) as usize;
    let ul_count = read_u16(&mut pos) as usize;
    let is_v2 = version >= VERSION;

    let mut outlines = HashMap::with_capacity(outline_count);
    for _ in 0..outline_count {
        let id = read_u32(&mut pos);
        let ops = read_ops(&mut pos);
        outlines.insert(id, ops);
    }

    let mut glyphs = Vec::with_capacity(glyph_count);
    for _ in 0..glyph_count {
        let outline_id = read_u32(&mut pos);
        let x_pt = read_f32(&mut pos);
        let baseline_pt = read_f32(&mut pos);
        let font_size_pt = read_f32(&mut pos);
        let _rotation_deg = read_f32(&mut pos);
        let color_argb = read_u32(&mut pos);
        let _char_index = read_u32(&mut pos);
        let char_utf16 = read_u16(&mut pos);
        let raw_render = read_u8(&mut pos);
        let style_flags = read_u8(&mut pos);

        let render_mode = if is_v2 {
            raw_render & 0x07
        } else {
            raw_render % 4
        };
        let blend_mode = if is_v2 { (raw_render >> 3) & 0x1F } else { 0 };
        let stroke_color_argb = if is_v2 {
            read_u32(&mut pos)
        } else {
            color_argb
        };
        let stroke_width_pt = if is_v2 { read_f32(&mut pos) } else { 0.0 };
        if is_v2 {
            let _advance_pt = read_f32(&mut pos);
        }

        glyphs.push(MtrdGlyph {
            outline_id,
            x_pt,
            baseline_pt,
            font_size_pt,
            color_argb,
            char_utf16,
            render_mode,
            blend_mode,
            style_flags,
            stroke_color_argb,
            stroke_width_pt,
        });
    }

    // Skip caret stops (20 bytes each) + selection rects (16 bytes each)
    pos += caret_count * 20 + sel_count * 16;

    let mut underlines = Vec::with_capacity(ul_count);
    for _ in 0..ul_count {
        underlines.push(MtrdUnderline {
            x0: read_f32(&mut pos),
            y0: read_f32(&mut pos),
            x1: read_f32(&mut pos),
            y1: read_f32(&mut pos),
            stroke_width_pt: read_f32(&mut pos),
            color_argb: read_u32(&mut pos),
        });
    }

    let mut clips = Vec::new();
    if is_v2 && pos + 2 <= bytes.len() {
        let clip_count = read_u16(&mut pos) as usize;
        for _ in 0..clip_count {
            if pos + 5 > bytes.len() {
                break;
            }
            let even_odd = read_u8(&mut pos) != 0;
            let ops = read_ops(&mut pos);
            clips.push((even_odd, ops));
        }
    }

    let mut highlights = Vec::new();
    if is_v2 && (flags & FLAG_HAS_HIGHLIGHTS) != 0 && pos + 2 <= bytes.len() {
        let hl_count = read_u16(&mut pos) as usize;
        for _ in 0..hl_count {
            if pos + 20 > bytes.len() {
                break;
            }
            highlights.push(MtrdHighlight {
                left: read_f32(&mut pos),
                top: read_f32(&mut pos),
                right: read_f32(&mut pos),
                bottom: read_f32(&mut pos),
                color_argb: read_u32(&mut pos),
            });
        }
    }

    MtrdDecoded {
        outlines,
        glyphs,
        underlines,
        clips,
        highlights,
    }
}

fn ops_to_skia_path(ops: &[OutlineOp]) -> Option<SkiaPath> {
    let mut pb = PathBuilder::new();
    for &op in ops {
        match op {
            OutlineOp::MoveTo(x, y) => pb.move_to(x, y),
            OutlineOp::LineTo(x, y) => pb.line_to(x, y),
            OutlineOp::QuadTo(cx, cy, x, y) => pb.quad_to(cx, cy, x, y),
            OutlineOp::CubicTo(c1x, c1y, c2x, c2y, x, y) => {
                pb.cubic_to(c1x, c1y, c2x, c2y, x, y);
            }
            OutlineOp::Close => pb.close(),
        }
    }
    pb.finish()
}

fn to_skia_blend_mode(code: u8) -> SkiaBlendMode {
    match code {
        1 => SkiaBlendMode::Multiply,
        2 => SkiaBlendMode::Screen,
        3 => SkiaBlendMode::Overlay,
        4 => SkiaBlendMode::Darken,
        5 => SkiaBlendMode::Lighten,
        6 => SkiaBlendMode::ColorDodge,
        7 => SkiaBlendMode::ColorBurn,
        8 => SkiaBlendMode::HardLight,
        9 => SkiaBlendMode::SoftLight,
        10 => SkiaBlendMode::Difference,
        11 => SkiaBlendMode::Exclusion,
        _ => SkiaBlendMode::SourceOver,
    }
}

/// Composites a live MTRD v2 display list directly over a PDFium-rendered underlay bitmap
/// using `tiny-skia`, mirroring the exact Android Canvas vector Path pipeline.
fn composite_mtrd_over_underlay(
    underlay: &RenderedImage,
    mtrd_bytes: &[u8],
    outline_cache: &mut HashMap<u32, Vec<OutlineOp>>,
    page_width_pt: f32,
    page_height_pt: f32,
) -> RenderedImage {
    let decoded = decode_mtrd(mtrd_bytes);
    for (id, ops) in decoded.outlines {
        outline_cache.insert(id, ops);
    }

    let size = IntSize::from_wh(underlay.width as u32, underlay.height as u32)
        .expect("Valid underlay Pixmap size");
    // Convert straight RGBA to premultiplied RGBA for tiny-skia
    let mut premul = underlay.rgba.clone();
    for px in premul.as_chunks_mut::<4>().0 {
        let a = px[3] as u16;
        if a < 255 {
            px[0] = ((px[0] as u16 * a + 127) / 255) as u8;
            px[1] = ((px[1] as u16 * a + 127) / 255) as u8;
            px[2] = ((px[2] as u16 * a + 127) / 255) as u8;
        }
    }
    let mut pixmap = Pixmap::from_vec(premul, size).expect("Pixmap::from_vec failed");

    let sx = underlay.width as f32 / page_width_pt.max(1.0);
    let sy = underlay.height as f32 / page_height_pt.max(1.0);
    let xform = Transform::from_scale(sx, sy);

    // Build intersected clip mask from Section 6 `W`/`W*` clip paths
    let mut clip_mask: Option<Mask> = None;
    for (even_odd, ops) in &decoded.clips {
        let Some(path) = ops_to_skia_path(ops) else {
            continue;
        };
        let rule = if *even_odd {
            FillRule::EvenOdd
        } else {
            FillRule::Winding
        };
        if let Some(existing) = clip_mask.as_mut() {
            existing.intersect_path(&path, rule, true, xform);
        } else if let Some(mut m) = Mask::new(underlay.width as u32, underlay.height as u32) {
            m.fill_path(&path, rule, true, xform);
            clip_mask = Some(m);
        }
    }

    // Section 7: Highlight bands rendered underneath glyphs and decorations
    for hl in &decoded.highlights {
        let Some(rect) = Rect::from_ltrb(hl.left, hl.top, hl.right, hl.bottom) else {
            continue;
        };
        let path = PathBuilder::from_rect(rect);
        let mut paint = Paint {
            anti_alias: true,
            ..Paint::default()
        };
        paint.set_color_rgba8(
            ((hl.color_argb >> 16) & 0xFF) as u8,
            ((hl.color_argb >> 8) & 0xFF) as u8,
            (hl.color_argb & 0xFF) as u8,
            ((hl.color_argb >> 24) & 0xFF) as u8,
        );
        pixmap.fill_path(&path, &paint, FillRule::Winding, xform, clip_mask.as_ref());
    }

    for g in &decoded.glyphs {
        if g.render_mode == 3
            || char::from_u32(g.char_utf16 as u32)
                .map(|c| c.is_whitespace())
                .unwrap_or(false)
        {
            continue;
        }
        if g.outline_id == 0 {
            continue;
        }
        let Some(ops) = outline_cache.get(&g.outline_id) else {
            continue;
        };
        let Some(path) = ops_to_skia_path(ops) else {
            continue;
        };
        let glyph_xform = if (g.style_flags & STYLE_PATH_IN_PAGE_SPACE) != 0 {
            xform
        } else {
            xform.pre_translate(g.x_pt, g.baseline_pt)
        };

        let mut fill_paint = Paint {
            anti_alias: true,
            blend_mode: to_skia_blend_mode(g.blend_mode),
            ..Paint::default()
        };
        fill_paint.set_color_rgba8(
            ((g.color_argb >> 16) & 0xFF) as u8,
            ((g.color_argb >> 8) & 0xFF) as u8,
            (g.color_argb & 0xFF) as u8,
            ((g.color_argb >> 24) & 0xFF) as u8,
        );

        let mut stroke_paint = Paint {
            anti_alias: true,
            blend_mode: to_skia_blend_mode(g.blend_mode),
            ..Paint::default()
        };
        stroke_paint.set_color_rgba8(
            ((g.stroke_color_argb >> 16) & 0xFF) as u8,
            ((g.stroke_color_argb >> 8) & 0xFF) as u8,
            (g.stroke_color_argb & 0xFF) as u8,
            ((g.stroke_color_argb >> 24) & 0xFF) as u8,
        );
        let stroke = Stroke {
            width: if g.stroke_width_pt > 0.01 {
                g.stroke_width_pt
            } else {
                (g.font_size_pt * 0.03).max(0.2)
            },
            ..Stroke::default()
        };

        match g.render_mode {
            1 => {
                pixmap.stroke_path(
                    &path,
                    &stroke_paint,
                    &stroke,
                    glyph_xform,
                    clip_mask.as_ref(),
                );
            }
            2 => {
                pixmap.fill_path(
                    &path,
                    &fill_paint,
                    FillRule::Winding,
                    glyph_xform,
                    clip_mask.as_ref(),
                );
                pixmap.stroke_path(
                    &path,
                    &stroke_paint,
                    &stroke,
                    glyph_xform,
                    clip_mask.as_ref(),
                );
            }
            _ => {
                pixmap.fill_path(
                    &path,
                    &fill_paint,
                    FillRule::Winding,
                    glyph_xform,
                    clip_mask.as_ref(),
                );
            }
        }
    }

    for u in &decoded.underlines {
        let mut pb = PathBuilder::new();
        pb.move_to(u.x0, u.y0);
        pb.line_to(u.x1, u.y1);
        if let Some(path) = pb.finish() {
            let mut paint = Paint {
                anti_alias: true,
                ..Paint::default()
            };
            paint.set_color_rgba8(
                ((u.color_argb >> 16) & 0xFF) as u8,
                ((u.color_argb >> 8) & 0xFF) as u8,
                (u.color_argb & 0xFF) as u8,
                ((u.color_argb >> 24) & 0xFF) as u8,
            );
            let stroke = Stroke {
                width: u.stroke_width_pt.max(0.5),
                ..Stroke::default()
            };
            pixmap.stroke_path(&path, &paint, &stroke, xform, clip_mask.as_ref());
        }
    }

    RenderedImage {
        width: underlay.width,
        height: underlay.height,
        rgba: pixmap.take(),
    }
}

/// Computes Structural Similarity Index (SSIM) on luminance over `[x0..x1, y0..y1]` in 8x8 blocks.
fn compute_ssim_region(
    a: &RenderedImage,
    b: &RenderedImage,
    x0: usize,
    y0: usize,
    x1: usize,
    y1: usize,
) -> f64 {
    let w = a.width.min(b.width);
    let h = a.height.min(b.height);
    let rx0 = x0.min(w);
    let ry0 = y0.min(h);
    let rx1 = x1.min(w);
    let ry1 = y1.min(h);
    if rx1 <= rx0 || ry1 <= ry0 {
        return 1.0;
    }

    let luma = |img: &RenderedImage, x: usize, y: usize| -> f64 {
        let idx = (y * img.width + x) * 4;
        0.299 * img.rgba[idx] as f64
            + 0.587 * img.rgba[idx + 1] as f64
            + 0.114 * img.rgba[idx + 2] as f64
    };

    let c1 = (0.01_f64 * 255.0).powi(2);
    let c2 = (0.03_f64 * 255.0).powi(2);
    let step = 8usize;
    let mut sum_ssim = 0.0f64;
    let mut blocks = 0usize;

    let mut by = ry0;
    while by < ry1 {
        let by_end = (by + step).min(ry1);
        let mut bx = rx0;
        while bx < rx1 {
            let bx_end = (bx + step).min(rx1);
            let mut n = 0.0f64;
            let mut mu_a = 0.0f64;
            let mut mu_b = 0.0f64;
            for y in by..by_end {
                for x in bx..bx_end {
                    mu_a += luma(a, x, y);
                    mu_b += luma(b, x, y);
                    n += 1.0;
                }
            }
            mu_a /= n;
            mu_b /= n;

            let mut var_a = 0.0f64;
            let mut var_b = 0.0f64;
            let mut cov = 0.0f64;
            for y in by..by_end {
                for x in bx..bx_end {
                    let da = luma(a, x, y) - mu_a;
                    let db = luma(b, x, y) - mu_b;
                    var_a += da * da;
                    var_b += db * db;
                    cov += da * db;
                }
            }
            var_a /= n;
            var_b /= n;
            cov /= n;

            let num = (2.0 * mu_a * mu_b + c1) * (2.0 * cov + c2);
            let den = (mu_a * mu_a + mu_b * mu_b + c1) * (var_a + var_b + c2);
            sum_ssim += (num / den).clamp(0.0, 1.0);
            blocks += 1;
            bx += step;
        }
        by += step;
    }

    if blocks == 0 {
        1.0
    } else {
        sum_ssim / blocks as f64
    }
}

/// Counts pixels strictly outside `exclude_px` (`[x0, y0, x1, y1]`) whose max RGB diff exceeds `tol`.
fn count_outside_pixels(
    expected: &RenderedImage,
    actual: &RenderedImage,
    exclude_px: [usize; 4],
    tol: u8,
) -> usize {
    let w = expected.width.min(actual.width);
    let h = expected.height.min(actual.height);
    let mut diff_count = 0usize;
    for y in 0..h {
        let in_y = y >= exclude_px[1] && y < exclude_px[3];
        for x in 0..w {
            if in_y && x >= exclude_px[0] && x < exclude_px[2] {
                continue;
            }
            let ia = (y * expected.width + x) * 4;
            let ib = (y * actual.width + x) * 4;
            let dr = expected.rgba[ia].abs_diff(actual.rgba[ib]);
            let dg = expected.rgba[ia + 1].abs_diff(actual.rgba[ib + 1]);
            let db = expected.rgba[ia + 2].abs_diff(actual.rgba[ib + 2]);
            if dr.max(dg).max(db) > tol {
                diff_count += 1;
            }
        }
    }
    diff_count
}

/// Writes a 3-panel side-by-side PNG artifact (`Expected | Actual | Amplified Diff Heatmap`).
fn save_three_panel_diff(expected: &RenderedImage, actual: &RenderedImage, out_path: &Path) {
    let w = expected.width.min(actual.width);
    let h = expected.height.min(actual.height);
    if w == 0 || h == 0 {
        return;
    }
    let total_w = w * 3;
    let mut buf = vec![255u8; total_w * h * 4];
    for y in 0..h {
        for x in 0..w {
            let ie = (y * expected.width + x) * 4;
            let ia = (y * actual.width + x) * 4;
            // Panel 0: Expected
            let o0 = (y * total_w + x) * 4;
            buf[o0..o0 + 4].copy_from_slice(&expected.rgba[ie..ie + 4]);
            // Panel 1: Actual
            let o1 = (y * total_w + (w + x)) * 4;
            buf[o1..o1 + 4].copy_from_slice(&actual.rgba[ia..ia + 4]);
            // Panel 2: Diff Heatmap (amplified 6x in red/magenta over dimmed grayscale)
            let dr = expected.rgba[ie].abs_diff(actual.rgba[ia]);
            let dg = expected.rgba[ie + 1].abs_diff(actual.rgba[ia + 1]);
            let db = expected.rgba[ie + 2].abs_diff(actual.rgba[ia + 2]);
            let max_d = dr.max(dg).max(db);
            let o2 = (y * total_w + (2 * w + x)) * 4;
            if max_d > 4 {
                let amp = (max_d as u16 * 6).min(255) as u8;
                buf[o2] = 255;
                buf[o2 + 1] = 255u8.saturating_sub(amp);
                buf[o2 + 2] = 255u8.saturating_sub(amp / 2);
                buf[o2 + 3] = 255;
            } else {
                let g = ((expected.rgba[ie] as u16 + 255 * 2) / 3) as u8;
                buf[o2] = g;
                buf[o2 + 1] = g;
                buf[o2 + 2] = g;
                buf[o2 + 3] = 255;
            }
        }
    }
    if let Some(size) = IntSize::from_wh(total_w as u32, h as u32)
        && let Some(pm) = Pixmap::from_vec(buf, size)
    {
        let _ = pm.save_png(out_path);
    }
}

fn rect_pt_to_px(
    rect: PdfRect,
    pad_pt: f32,
    img_w: usize,
    img_h: usize,
    page_w: f32,
    page_h: f32,
) -> [usize; 4] {
    let sx = img_w as f32 / page_w.max(1.0);
    let sy = img_h as f32 / page_h.max(1.0);
    let x0 = ((rect.left - pad_pt) * sx).floor().max(0.0) as usize;
    let y0 = ((rect.top - pad_pt) * sy).floor().max(0.0) as usize;
    let x1 = ((rect.right + pad_pt) * sx).ceil().min(img_w as f32) as usize;
    let y1 = ((rect.bottom + pad_pt) * sy).ceil().min(img_h as f32) as usize;
    [x0.min(img_w), y0.min(img_h), x1.min(img_w), y1.min(img_h)]
}

fn measure_preview_max_delta_pt(
    session: &PdfSession,
    page_index: usize,
    node_id: &str,
    mtrd_bytes: &[u8],
) -> f32 {
    let Some(scene) = session.get_page_scene(page_index) else {
        return 0.0;
    };
    let Some(tf) = scene.find_text_node(node_id) else {
        return 0.0;
    };
    let decoded = decode_mtrd(mtrd_bytes);

    let mut max_delta = 0.0f32;
    let mut glyph_idx = 0usize;
    for tok in tf.original_tokens.iter() {
        let op_span = tf.op_spans.get(tok.op_span_index);
        let ts = op_span
            .map(|s| s.text_state_after.as_ref())
            .unwrap_or(&tf.text_state_after);
        let tm_before = op_span
            .map(|s| s.text_matrix_before)
            .unwrap_or(tf.text_matrix_before);
        let ctm_before = op_span.map(|s| s.ctm_before).unwrap_or(tf.ctm_before);
        let horiz_scale = (ts.horiz_scale_pct / 100.0).max(0.05);
        let font_mat = PdfMatrix {
            a: ts.font_size_pt * horiz_scale,
            b: 0.0,
            c: 0.0,
            d: ts.font_size_pt,
            e: 0.0,
            f: ts.text_rise,
        };
        let tm_tok = PdfMatrix {
            a: 1.0,
            b: 0.0,
            c: 0.0,
            d: 1.0,
            e: tok.tx_before,
            f: 0.0,
        }
        .concat(tm_before);
        let trm = font_mat.concat(tm_tok.concat(ctm_before));
        let (exp_x, exp_y) =
            pdf_point_to_visual(trm.e, trm.f, tf.page_crop_box, tf.page_rotate_deg);
        if let Some(fg) = decoded.glyphs.get(glyph_idx) {
            let dx = (exp_x - fg.x_pt).abs();
            let dy = (exp_y - fg.baseline_pt).abs();
            max_delta = max_delta.max(dx.max(dy));
        }
        glyph_idx += tok.text.chars().count().max(1);
    }
    max_delta
}

fn make_word_edit(orig: &str) -> String {
    if orig.contains("about") {
        return orig.replacen("about", "on", 1);
    }
    let words: Vec<&str> = orig.split_whitespace().collect();
    if words.len() >= 3 {
        let mut out = words.clone();
        out[1] = "Mattar";
        out.join(" ")
    } else if orig.len() >= 4 {
        format!("{}!", orig.trim_end())
    } else {
        format!("{orig} X")
    }
}

fn synthetic_fidelity_card_pdf() -> Vec<u8> {
    let stream = concat!(
        "q 0.92 0.96 1.0 rg 40 500 500 220 re f Q\n",
        "BT\n",
        "/F1 18 Tf 0.10 0.12 0.18 rg 72 680 Td (Edit the page, not a box) Tj\n",
        "/F1 13 Tf 0 -36 Td (A note about fidelity) Tj\n",
        "/F2 12 Tf 0 -22 Td (Text runs are extracted with their font metrics intact.) Tj\n",
        "ET\n",
        "q 60 400 240 60 re W n 0.1 0.2 0.8 rg 0.1 0.2 0.8 RG 0.4 w BT 2 Tr /F2 14 Tf 72 425 Td (Faux Bold Clipped) Tj ET Q\n",
    );
    let stream_b = stream.as_bytes();
    let mut pdf = Vec::new();
    pdf.extend_from_slice(b"%PDF-1.4\n");
    let off1 = pdf.len();
    pdf.extend_from_slice(b"1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n");
    let off2 = pdf.len();
    pdf.extend_from_slice(b"2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n");
    let off3 = pdf.len();
    pdf.extend_from_slice(b"3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R /F2 6 0 R >> >> /Contents 4 0 R >> endobj\n");
    let off4 = pdf.len();
    pdf.extend_from_slice(format!("4 0 obj << /Length {} >> stream\n", stream_b.len()).as_bytes());
    pdf.extend_from_slice(stream_b);
    pdf.extend_from_slice(b"endstream endobj\n");
    let off5 = pdf.len();
    pdf.extend_from_slice(
        b"5 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >> endobj\n",
    );
    let off6 = pdf.len();
    pdf.extend_from_slice(
        b"6 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj\n",
    );
    let xref_off = pdf.len();
    pdf.extend_from_slice(b"xref\n0 7\n0000000000 65535 f \n");
    for off in [off1, off2, off3, off4, off5, off6] {
        pdf.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
    }
    pdf.extend_from_slice(
        format!("trailer << /Size 7 /Root 1 0 R >>\nstartxref\n{xref_off}\n%%EOF\n").as_bytes(),
    );
    pdf
}

fn synthetic_embedded_fidelity_card_pdf() -> Vec<u8> {
    let ttf_bytes = mattar_core::text::std14::bundled_outline_ttf(
        Some(mattar_core::text::std14::Std14Font::HelveticaBold),
        false,
        false,
        true,
        false,
    );
    let widths_str: String = (32u8..=126u8)
        .map(|b| {
            let w = mattar_core::text::std14::std14_width_1000(
                mattar_core::text::std14::Std14Font::HelveticaBold,
                b as char,
            )
            .round() as u32;
            w.to_string()
        })
        .collect::<Vec<_>>()
        .join(" ");

    let stream = concat!(
        "q 0.92 0.96 1.0 rg 40 500 500 220 re f Q\n",
        "BT\n",
        "/F1 18 Tf 0.10 0.12 0.18 rg 72 680 Td (Edit the page, not a box) Tj\n",
        "/F1 13 Tf 0 -36 Td (A note about fidelity) Tj\n",
        "/F2 12 Tf 0 -22 Td (Text runs are extracted with their font metrics intact.) Tj\n",
        "ET\n",
    );
    let stream_b = stream.as_bytes();
    let mut pdf = Vec::with_capacity(ttf_bytes.len() + 2048);
    pdf.extend_from_slice(b"%PDF-1.4\n");
    let off1 = pdf.len();
    pdf.extend_from_slice(b"1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n");
    let off2 = pdf.len();
    pdf.extend_from_slice(b"2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n");
    let off3 = pdf.len();
    pdf.extend_from_slice(b"3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R /F2 7 0 R >> >> /Contents 4 0 R >> endobj\n");
    let off4 = pdf.len();
    pdf.extend_from_slice(format!("4 0 obj << /Length {} >> stream\n", stream_b.len()).as_bytes());
    pdf.extend_from_slice(stream_b);
    pdf.extend_from_slice(b"endstream endobj\n");
    let off5 = pdf.len();
    pdf.extend_from_slice(
        format!(
            "5 0 obj << /Type /Font /Subtype /TrueType /BaseFont /LiberationSans-Bold /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 126 /Widths [{}] /FontDescriptor 6 0 R >> endobj\n",
            widths_str
        )
        .as_bytes(),
    );
    let off6 = pdf.len();
    pdf.extend_from_slice(
        b"6 0 obj << /Type /FontDescriptor /FontName /LiberationSans-Bold /Flags 32 /FontBBox [-543 -303 1301 1010] /ItalicAngle 0 /Ascent 905 /Descent -212 /CapHeight 728 /StemV 140 /FontFile2 8 0 R >> endobj\n",
    );
    let off7 = pdf.len();
    pdf.extend_from_slice(
        b"7 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj\n",
    );
    let off8 = pdf.len();
    pdf.extend_from_slice(
        format!(
            "8 0 obj << /Length {} /Length1 {} >> stream\n",
            ttf_bytes.len(),
            ttf_bytes.len()
        )
        .as_bytes(),
    );
    pdf.extend_from_slice(ttf_bytes);
    pdf.extend_from_slice(b"\nendstream endobj\n");

    let xref_off = pdf.len();
    pdf.extend_from_slice(b"xref\n0 9\n0000000000 65535 f \n");
    for off in [off1, off2, off3, off4, off5, off6, off7, off8] {
        pdf.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
    }
    pdf.extend_from_slice(
        format!("trailer << /Size 9 /Root 1 0 R >>\nstartxref\n{xref_off}\n%%EOF\n").as_bytes(),
    );
    pdf
}

type CustomEditFn = fn(&str) -> String;

struct EvalEditSpec<'a> {
    preferred_text: Option<&'a str>,
    custom_edit: Option<CustomEditFn>,
    min_runs_after_edit: Option<usize>,
}

fn evaluate_document(
    pdfium: &Pdfium,
    name: &str,
    pdf_bytes: Vec<u8>,
    page_index: usize,
    edit_spec: EvalEditSpec<'_>,
    save_all_diffs: bool,
    diff_dir: &Path,
) -> DocScoreRow {
    let EvalEditSpec {
        preferred_text,
        custom_edit,
        min_runs_after_edit,
    } = edit_spec;
    let mut session = PdfSession::open(Arc::new(pdf_bytes.clone()), None)
        .unwrap_or_else(|e| panic!("PdfSession::open failed on {name}: {e}"));
    let scene = session
        .ensure_page_scene(page_index)
        .unwrap_or_else(|e| panic!("ensure_page_scene({page_index}) failed on {name}: {e}"));
    let page_w = scene.width_pt;
    let page_h = scene.height_pt;

    let nodes = session
        .list_text_nodes(page_index)
        .expect("list_text_nodes");
    let target = preferred_text
        .and_then(|pat| nodes.iter().find(|n| n.text.contains(pat)))
        .or_else(|| {
            nodes
                .iter()
                .find(|n| n.text.trim().len() >= 6 && n.text.is_ascii())
        })
        .or_else(|| nodes.iter().find(|n| !n.text.trim().is_empty()));

    let Some(target) = target else {
        return DocScoreRow {
            name: name.to_string(),
            enter_full_ssim: 1.0,
            enter_line_ssim: 1.0,
            enter_outside_px: 0,
            preview_max_delta_pt: 0.0,
            forced_full_ssim: 1.0,
            forced_line_ssim: 1.0,
            forced_outside_px: 0,
            edit_line_ssim: 1.0,
            edit_outside_px: 0,
            passed: true,
            note: format!("No editable text on page {page_index}"),
        };
    };

    let target_id = target.id.clone();
    let target_rect = PdfRect {
        left: target.left_pt,
        top: target.top_pt,
        right: target.right_pt,
        bottom: target.bottom_pt,
    };

    // Render Original (Rest) ground truth via PDFium
    let orig_img = render_page_pdfium(pdfium, &pdf_bytes, page_index, page_w, page_h);
    let line_crop_px = rect_pt_to_px(
        target_rect,
        4.0,
        orig_img.width,
        orig_img.height,
        page_w,
        page_h,
    );
    let line_excl_px = rect_pt_to_px(
        target_rect,
        6.0,
        orig_img.width,
        orig_img.height,
        page_w,
        page_h,
    );
    let safe_slug: String = name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() { c } else { '_' })
        .collect();

    // -------------------------------------------------------------------------
    // GATE A: Enter-Edit Identity (Original vs. Underlay + Live MTRD v2 Vector)
    // -------------------------------------------------------------------------
    let promo_frame = session
        .promote_node(page_index, &target_id)
        .unwrap_or_else(|e| panic!("promote_node failed on {name}: {e}"));
    let previews = session
        .build_layer_preview_pdfs(page_index)
        .unwrap_or_else(|e| panic!("build_layer_preview_pdfs failed on {name}: {e}"));
    // Underlay preview PDF is always a single-page PDF (page index 0).
    let underlay_img = render_page_pdfium(pdfium, &previews.underlay_pdf, 0, page_w, page_h);

    let mut outline_cache = HashMap::new();
    let live_entry_img = composite_mtrd_over_underlay(
        &underlay_img,
        &promo_frame.display_list_bytes,
        &mut outline_cache,
        page_w,
        page_h,
    );

    let enter_full_ssim = compute_ssim_region(
        &orig_img,
        &live_entry_img,
        0,
        0,
        orig_img.width,
        orig_img.height,
    );
    let enter_line_ssim = compute_ssim_region(
        &orig_img,
        &live_entry_img,
        line_crop_px[0],
        line_crop_px[1],
        line_crop_px[2],
        line_crop_px[3],
    );
    let enter_outside_px = count_outside_pixels(&orig_img, &live_entry_img, line_excl_px, 12);
    let preview_max_delta_pt = measure_preview_max_delta_pt(
        &session,
        page_index,
        &target_id,
        &promo_frame.display_list_bytes,
    );

    // -------------------------------------------------------------------------
    // GATE B: Forced-Splice Round-Trip Identity (Original vs. Forced-Splice PDFium)
    // -------------------------------------------------------------------------
    let forced_pdf = session
        .compile_save_force_splice(SaveMode::Incremental)
        .unwrap_or_else(|e| panic!("compile_save_force_splice failed on {name}: {e}"));
    let forced_img = render_page_pdfium(pdfium, &forced_pdf, page_index, page_w, page_h);

    let forced_full_ssim = compute_ssim_region(
        &orig_img,
        &forced_img,
        0,
        0,
        orig_img.width,
        orig_img.height,
    );
    let forced_line_ssim = compute_ssim_region(
        &orig_img,
        &forced_img,
        line_crop_px[0],
        line_crop_px[1],
        line_crop_px[2],
        line_crop_px[3],
    );
    let forced_outside_px = count_outside_pixels(&orig_img, &forced_img, line_excl_px, 12);

    // -------------------------------------------------------------------------
    // GATE C: Edited Live-vs-Committed Parity (Underlay + Live Edited vs. Saved PDFium)
    // -------------------------------------------------------------------------
    let edited_text = custom_edit
        .map(|f| f(&target.text))
        .unwrap_or_else(|| make_word_edit(&target.text));
    let edit_frame = session
        .replace_text(
            page_index,
            &target_id,
            edited_text.clone(),
            edited_text.len(),
            None,
            2000,
        )
        .unwrap_or_else(|e| panic!("replace_text failed on {name}: {e}"));
    if let Some(min_runs) = min_runs_after_edit {
        let actual_runs = session
            .get_page_scene(page_index)
            .and_then(|s| s.find_text_node(&target_id).map(|tf| tf.runs.len()))
            .unwrap_or(0);
        assert!(
            actual_runs >= min_runs,
            "{name}: expected at least {min_runs} preserved style runs after text-only edit, got {actual_runs}"
        );
    }
    let live_edited_img = composite_mtrd_over_underlay(
        &underlay_img,
        &edit_frame.display_list_bytes,
        &mut outline_cache,
        page_w,
        page_h,
    );
    let saved_edited_pdf = session
        .compile_save(SaveMode::Incremental)
        .unwrap_or_else(|e| panic!("compile_save failed on {name}: {e}"));
    let committed_edited_img =
        render_page_pdfium(pdfium, &saved_edited_pdf, page_index, page_w, page_h);

    // Union original bbox and edited layout bbox for crop region
    let edited_rect = session
        .get_layout(&target_id)
        .map(|l| {
            let mut min_x = target_rect.left;
            let mut min_y = target_rect.top;
            let mut max_x = target_rect.right;
            let mut max_y = target_rect.bottom;
            for g in l.glyphs.iter() {
                min_x = min_x.min(g.bounds_pt.left);
                min_y = min_y.min(g.bounds_pt.top);
                max_x = max_x.max(g.bounds_pt.right);
                max_y = max_y.max(g.bounds_pt.bottom);
            }
            PdfRect {
                left: min_x,
                top: min_y,
                right: max_x,
                bottom: max_y,
            }
        })
        .unwrap_or(target_rect);
    let edit_crop_px = rect_pt_to_px(
        edited_rect,
        4.0,
        orig_img.width,
        orig_img.height,
        page_w,
        page_h,
    );
    let edit_excl_px = rect_pt_to_px(
        edited_rect,
        6.0,
        orig_img.width,
        orig_img.height,
        page_w,
        page_h,
    );

    let edit_line_ssim = compute_ssim_region(
        &committed_edited_img,
        &live_edited_img,
        edit_crop_px[0],
        edit_crop_px[1],
        edit_crop_px[2],
        edit_crop_px[3],
    );
    let edit_outside_px = count_outside_pixels(&orig_img, &committed_edited_img, edit_excl_px, 12);

    // Pass criteria: no unintended diffs outside edited line and matching line rendering
    let passed = forced_outside_px == 0
        && edit_outside_px == 0
        && enter_outside_px == 0
        && preview_max_delta_pt <= 0.15
        && forced_full_ssim >= 0.995
        && enter_full_ssim >= 0.990
        && forced_line_ssim >= 0.95
        && enter_line_ssim >= 0.88
        && edit_line_ssim >= 0.88;

    if !passed || save_all_diffs {
        save_three_panel_diff(
            &orig_img,
            &live_entry_img,
            &diff_dir.join(format!("{safe_slug}_enter_edit.png")),
        );
        save_three_panel_diff(
            &orig_img,
            &forced_img,
            &diff_dir.join(format!("{safe_slug}_forced_splice.png")),
        );
        save_three_panel_diff(
            &committed_edited_img,
            &live_edited_img,
            &diff_dir.join(format!("{safe_slug}_edited_live_vs_commit.png")),
        );
    }

    let note = format!(
        "target={:?} -> {:?} ({})",
        truncate_preview(&target.text, 24),
        truncate_preview(&edited_text, 24),
        if passed { "PASS" } else { "CHECK" }
    );

    DocScoreRow {
        name: name.to_string(),
        enter_full_ssim,
        enter_line_ssim,
        enter_outside_px,
        preview_max_delta_pt,
        forced_full_ssim,
        forced_line_ssim,
        forced_outside_px,
        edit_line_ssim,
        edit_outside_px,
        passed,
        note,
    }
}

fn truncate_preview(s: &str, max_chars: usize) -> String {
    let mut out: String = s.chars().take(max_chars).collect();
    if s.chars().count() > max_chars {
        out.push('…');
    }
    out
}

#[test]
fn pdfium_visual_edit_rendering() {
    let Some(pdfium) = bind_pdfium() else {
        return;
    };

    let save_all_diffs = env::var("MATTAR_SAVE_DIFFS").ok().as_deref() == Some("1");
    let diff_dir = diff_output_dir();

    let mut rows: Vec<DocScoreRow> = Vec::new();
    let mut failures: Vec<String> = Vec::new();

    // 1a. Synthetic unembedded Standard-14 card ("A note about fidelity" -> "A note on fidelity")
    // PDFium substitutes Linux system font (Nimbus/DejaVu + FreeType hinting) while Mattar renders
    // bundled Liberation Sans Bold with exact Adobe Standard-14 AFM advances.
    let mut synthetic_std14 = evaluate_document(
        &pdfium,
        "synthetic_std14_fidelity_card.pdf",
        synthetic_fidelity_card_pdf(),
        0,
        EvalEditSpec {
            preferred_text: Some("A note about fidelity"),
            custom_edit: None,
            min_runs_after_edit: None,
        },
        save_all_diffs,
        &diff_dir,
    );
    if synthetic_std14.forced_line_ssim < 0.99
        || synthetic_std14.enter_line_ssim < 0.88
        || synthetic_std14.edit_line_ssim < 0.88
    {
        synthetic_std14.passed = false;
    }
    rows.push(synthetic_std14);

    // 1b. Synthetic embedded TrueType card (/FontFile2 LiberationSans-Bold.ttf)
    // Both PDFium and skrifa render the exact same embedded font bytes -> apples-to-apples T_rm check.
    let mut synthetic_embedded = evaluate_document(
        &pdfium,
        "synthetic_embedded_fidelity_card.pdf",
        synthetic_embedded_fidelity_card_pdf(),
        0,
        EvalEditSpec {
            preferred_text: Some("A note about fidelity"),
            custom_edit: None,
            min_runs_after_edit: None,
        },
        save_all_diffs,
        &diff_dir,
    );
    if synthetic_embedded.forced_line_ssim < 0.99
        || synthetic_embedded.enter_line_ssim < 0.93
        || synthetic_embedded.edit_line_ssim < 0.93
    {
        synthetic_embedded.passed = false;
    }
    rows.push(synthetic_embedded);

    // 2. Always build, write, and print the full Markdown report before asserting thresholds
    let mut md = String::new();
    md.push_str("## Visual Rendering Report (PDFium 150 DPI + tiny-skia MTRD v2)\n\n");
    md.push_str("| Document | Enter-Edit Full SSIM | Enter-Edit Line SSIM | Forced-Splice Full SSIM | Forced-Splice Line SSIM | Edit Live-vs-Commit Line SSIM | Outside Px (E/F/C) | `previewMaxDeltaPt` | Status |\n");
    md.push_str("|---|---:|---:|---:|---:|---:|---:|---:|---|\n");

    for r in &rows {
        let status = if r.passed { "PASS" } else { "FAIL" };
        md.push_str(&format!(
            "| {} | {:.4} | {:.4} | {:.4} | {:.4} | {:.4} | {}/{}/{} | {:.3} pt | {} |\n",
            r.name,
            r.enter_full_ssim,
            r.enter_line_ssim,
            r.forced_full_ssim,
            r.forced_line_ssim,
            r.edit_line_ssim,
            r.enter_outside_px,
            r.forced_outside_px,
            r.edit_outside_px,
            r.preview_max_delta_pt,
            status,
        ));
        if !r.passed {
            failures.push(format!(
                "{} (enter_line={:.4}, forced_line={:.4}, edit_line={:.4}, out={}/{}/{}, delta={:.3}pt, {})",
                r.name,
                r.enter_line_ssim,
                r.forced_line_ssim,
                r.edit_line_ssim,
                r.enter_outside_px,
                r.forced_outside_px,
                r.edit_outside_px,
                r.preview_max_delta_pt,
                r.note,
            ));
        }
    }

    let avg_enter_line = rows.iter().map(|r| r.enter_line_ssim).sum::<f64>() / rows.len() as f64;
    let avg_forced_line = rows.iter().map(|r| r.forced_line_ssim).sum::<f64>() / rows.len() as f64;
    let avg_edit_line = rows.iter().map(|r| r.edit_line_ssim).sum::<f64>() / rows.len() as f64;
    let max_delta = rows
        .iter()
        .map(|r| r.preview_max_delta_pt)
        .fold(0.0f32, f32::max);
    md.push_str(&format!(
        "\n**Corpus Averages ({} docs):** Enter-Edit Line SSIM = `{:.4}`, Forced-Splice Line SSIM = `{:.4}`, Edit Live-vs-Commit Line SSIM = `{:.4}`, Max `previewMaxDeltaPt` = `{:.3} pt`.\n",
        rows.len(),
        avg_enter_line,
        avg_forced_line,
        avg_edit_line,
        max_delta,
    ));

    let scorecard_path = diff_dir.join("visual_report.md");
    let _ = fs::write(&scorecard_path, &md);
    println!("\n{md}");

    if !failures.is_empty() {
        panic!(
            "visual rendering check failed on {} document(s):\n  - {}",
            failures.len(),
            failures.join("\n  - ")
        );
    }
}

#[test]
fn pdfium_shared_form_roundtrip() {
    let Some(pdfium) = bind_pdfium() else { return };
    fn stream(dictionary: &str, body: &str) -> String {
        format!(
            "<< {dictionary} /Length {} >>\nstream\n{body}\nendstream",
            body.len()
        )
    }
    let objects = [
        "<< /Type /Catalog /Pages 2 0 R >>".into(),
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".into(),
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 480 300] /Resources << /XObject << /Stamp 5 0 R >> >> /Contents 4 0 R >>".into(),
        stream("", "q 1 0 0 1 24 80 cm /Stamp Do Q q 1 0 0 1 250 80 cm /Stamp Do Q"),
        stream("/Type /XObject /Subtype /Form /BBox [0 0 160 100] /Matrix [1 0.2 0 1 0 0] /Resources << /XObject << /Inner 6 0 R >> >>", "/Inner Do"),
        stream("/Type /XObject /Subtype /Form /BBox [0 0 160 100] /Matrix [0.96 0.28 -0.28 0.96 10 4] /Resources << /Font << /F1 7 0 R >> >>", "BT /F1 18 Tf 1 0 0 1 5 30 Tm (Stamp) Tj ET"),
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".into()
    ];
    let mut pdf = String::from("%PDF-1.4\n");
    let mut offsets = Vec::new();
    for (i, obj) in objects.iter().enumerate() {
        offsets.push(pdf.len());
        pdf.push_str(&format!("{} 0 obj\n{obj}\nendobj\n", i + 1));
    }
    let xref = pdf.len();
    pdf.push_str("xref\n0 8\n0000000000 65535 f \n");
    for offset in offsets {
        pdf.push_str(&format!("{offset:010} 00000 n \n"));
    }
    pdf.push_str(&format!(
        "trailer\n<< /Size 8 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n"
    ));
    let bytes = pdf.into_bytes();
    let original = render_page_pdfium(&pdfium, &bytes, 0, 480., 300.);
    let mut session = PdfSession::open(Arc::new(bytes), None).unwrap();
    let nodes = session.list_text_nodes(0).unwrap();
    assert_eq!(nodes.len(), 2);
    let id = &nodes[0].id;
    session
        .replace_text(0, id, "Alfa".into(), 4, None, 1000)
        .unwrap();
    let layout = session.get_layout(id).unwrap();
    for mode in [SaveMode::Incremental, SaveMode::FullOptimize] {
        let saved = session.compile_save(mode).unwrap();
        let bitmap = render_page_pdfium(&pdfium, &saved, 0, 480., 300.);
        let doc = pdfium.load_pdf_from_byte_slice(&saved, None).unwrap();
        let page = doc.pages().get(0).unwrap();
        let text = page.text().unwrap();
        let visible: Vec<_> = text
            .chars()
            .iter()
            .filter_map(|c| {
                let ch = c.unicode_char()?;
                (!ch.is_whitespace()).then(|| (ch, c.origin().unwrap()))
            })
            .collect();
        assert_eq!(
            visible.iter().map(|(ch, _)| ch).collect::<String>(),
            "AlfaStamp"
        );
        let mut worst = 0.0_f32;
        for ((_, (x, y)), g) in visible.iter().take(4).zip(layout.glyphs.iter()) {
            worst = worst.max((g.x_pt - x.value).hypot(g.baseline_pt - (300.0 - y.value)));
        }
        assert!(worst <= 0.15, "{mode:?}: {worst:.4} pt");
        assert_eq!(
            count_outside_pixels(
                &original,
                &bitmap,
                [0, 0, original.width / 2, original.height],
                0
            ),
            0
        );
        println!(
            "nested rotated/skewed Form, {mode:?}: {worst:.4} pt max PDFium origin drift, 0 changed pixels in sibling half"
        );
    }
}

fn render_page_pdfium_transparent(
    pdfium: &Pdfium,
    pdf_bytes: &[u8],
    page_index: usize,
    width_pt: f32,
    height_pt: f32,
) -> RenderedImage {
    let w_px = ((width_pt * PT_TO_PX).round() as usize).max(16);
    let h_px = ((height_pt * PT_TO_PX).round() as usize).max(16);
    let doc = pdfium
        .load_pdf_from_byte_slice(pdf_bytes, None)
        .expect("PDFium failed loading transparent overlay PDF bytes");
    let page = doc
        .pages()
        .get(page_index as u16)
        .expect("PDFium failed fetching overlay page");
    let config = PdfRenderConfig::new()
        .set_target_width(w_px as Pixels)
        .set_target_height(h_px as Pixels)
        .set_clear_color(PdfColor::new(0, 0, 0, 0))
        .clear_before_rendering(true);
    let bitmap = page
        .render_with_config(&config)
        .expect("PDFium transparent render failed");
    RenderedImage {
        width: bitmap.width() as usize,
        height: bitmap.height() as usize,
        rgba: bitmap.as_rgba_bytes(),
    }
}

fn alpha_composite_over(base: &RenderedImage, overlay: &RenderedImage) -> RenderedImage {
    assert_eq!(base.width, overlay.width);
    assert_eq!(base.height, overlay.height);
    let mut out = base.rgba.clone();
    for px in (0..out.len()).step_by(4) {
        let sa = overlay.rgba[px + 3] as f32 / 255.0;
        if sa <= 0.0 {
            continue;
        }
        let inv = 1.0 - sa;
        for c in 0..3 {
            let sr = overlay.rgba[px + c] as f32;
            let dr = out[px + c] as f32;
            out[px + c] = (sr * sa + dr * inv).round().clamp(0.0, 255.0) as u8;
        }
        out[px + 3] = 255;
    }
    RenderedImage {
        width: base.width,
        height: base.height,
        rgba: out,
    }
}

fn percentile_ms(samples: &mut [f64], p: f64) -> f64 {
    if samples.is_empty() {
        return 0.0;
    }
    samples.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
    let idx = (((samples.len() - 1) as f64) * p).round() as usize;
    samples[idx.min(samples.len() - 1)]
}

#[test]
fn pdfium_performance_and_overlay_rendering() {
    let Some(pdfium) = bind_pdfium() else {
        eprintln!(
            "Skipping pdfium_performance_and_overlay_rendering (libpdfium.so not configured)"
        );
        return;
    };

    // 1. Transparent overlay compositing check (Highlight above live edited text)
    let content = b"BT /F1 18 Tf 1 0 0 1 48 120 Tm (Overlay Parity Test) Tj ET";
    let mut ov_pdf = Vec::new();
    ov_pdf.extend_from_slice(b"%PDF-1.4\n");
    let mut offs = Vec::new();
    let mut push_obj = |body: &[u8]| {
        offs.push(ov_pdf.len());
        ov_pdf.extend_from_slice(body);
    };
    push_obj(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
    push_obj(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
    push_obj(b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 360 200] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R /Annots [6 0 R] >>\nendobj\n");
    push_obj(
        format!(
            "4 0 obj\n<< /Length {} >>\nstream\n{}\nendstream\nendobj\n",
            content.len(),
            std::str::from_utf8(content).unwrap()
        )
        .as_bytes(),
    );
    push_obj(b"5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");
    push_obj(b"6 0 obj\n<< /Type /Annot /Subtype /Highlight /Rect [44 114 235 142] /QuadPoints [44 142 235 142 44 114 235 114] /C [1 0.92 0.23] /CA 0.45 >>\nendobj\n");
    let xref = ov_pdf.len();
    ov_pdf
        .extend_from_slice(format!("xref\n0 {}\n0000000000 65535 f \n", offs.len() + 1).as_bytes());
    for o in &offs {
        ov_pdf.extend_from_slice(format!("{o:010} 00000 n \n").as_bytes());
    }
    ov_pdf.extend_from_slice(
        format!(
            "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n",
            offs.len() + 1
        )
        .as_bytes(),
    );

    let orig_ov = render_page_pdfium(&pdfium, &ov_pdf, 0, 360.0, 200.0);
    let mut ov_session = PdfSession::open(Arc::new(ov_pdf), None).expect("open overlay pdf");
    let ov_nodes = ov_session.list_text_nodes(0).expect("list overlay nodes");
    let ov_id = ov_nodes[0].id.clone();
    let promote_frame = ov_session
        .promote_node(0, &ov_id)
        .expect("promote overlay node");
    let previews = ov_session
        .build_layer_preview_pdfs(0)
        .expect("build layer previews");
    let overlay_bytes = previews
        .overlay_pdf
        .as_ref()
        .expect("overlapping Highlight annotation must emit transparent overlay_pdf");

    let underlay_img = render_page_pdfium(&pdfium, &previews.underlay_pdf, 0, 360.0, 200.0);
    let mut ov_outline_cache = HashMap::new();
    let live_mid = composite_mtrd_over_underlay(
        &underlay_img,
        &promote_frame.display_list_bytes,
        &mut ov_outline_cache,
        360.0,
        200.0,
    );
    let overlay_img = render_page_pdfium_transparent(&pdfium, overlay_bytes, 0, 360.0, 200.0);
    let live_composited = alpha_composite_over(&live_mid, &overlay_img);
    let overlay_ssim = compute_ssim_region(
        &orig_ov,
        &live_composited,
        0,
        0,
        orig_ov.width,
        orig_ov.height,
    );
    assert!(
        overlay_ssim >= 0.98,
        "Transparent overlay compositing SSIM too low: {overlay_ssim:.4}"
    );

    // 2. Warm Session-Scoped Latency Benchmarks (Keystroke, Underlay Bake, Incremental Save)
    let bench_pdf = synthetic_fidelity_card_pdf();
    let mut bench_session = PdfSession::open(Arc::new(bench_pdf), None).expect("open bench pdf");
    let bench_nodes = bench_session.list_text_nodes(0).expect("list bench nodes");
    let target = bench_nodes
        .iter()
        .find(|n| n.text.len() >= 8)
        .expect("bench text node");
    let target_id = target.id.clone();
    let base_text = target.text.clone();
    bench_session
        .promote_node(0, &target_id)
        .expect("promote bench");
    // Warm up caches once
    let _ = bench_session
        .replace_text(
            0,
            &target_id,
            format!("{base_text} a"),
            base_text.len() + 2,
            None,
            1000,
        )
        .expect("warm edit");
    let _ = bench_session
        .build_layer_preview_pdfs(0)
        .expect("warm layer previews");

    let mut keystroke_ms = Vec::with_capacity(20);
    for i in 0..20 {
        let next_text = if i % 2 == 0 {
            format!("{base_text} ab")
        } else {
            format!("{base_text} abc")
        };
        let next_len = next_text.len();
        let t0 = std::time::Instant::now();
        bench_session
            .replace_text(
                0,
                &target_id,
                next_text,
                next_len,
                None,
                2000 + i as u64 * 100,
            )
            .expect("bench keystroke");
        keystroke_ms.push(t0.elapsed().as_secs_f64() * 1000.0);
    }

    let mut underlay_ms = Vec::with_capacity(10);
    for _ in 0..10 {
        let t0 = std::time::Instant::now();
        let _ = bench_session
            .build_layer_preview_pdfs(0)
            .expect("bench layer previews");
        underlay_ms.push(t0.elapsed().as_secs_f64() * 1000.0);
    }

    let mut save_ms = Vec::with_capacity(10);
    for _ in 0..10 {
        let t0 = std::time::Instant::now();
        let _ = bench_session
            .compile_save(SaveMode::Incremental)
            .expect("bench incremental save");
        save_ms.push(t0.elapsed().as_secs_f64() * 1000.0);
    }

    let (cache_hits, cache_misses) = bench_session.cache_stats();
    let ks_p50 = percentile_ms(&mut keystroke_ms, 0.50);
    let ks_p95 = percentile_ms(&mut keystroke_ms, 0.95);
    let ul_p50 = percentile_ms(&mut underlay_ms, 0.50);
    let ul_p95 = percentile_ms(&mut underlay_ms, 0.95);
    let sv_p50 = percentile_ms(&mut save_ms, 0.50);
    let sv_p95 = percentile_ms(&mut save_ms, 0.95);

    assert!(
        cache_hits > 0,
        "Expected warm session outline cache hits > 0"
    );

    // 3. Archive per-commit JSON benchmark trend artifact
    let diff_dir = diff_output_dir();
    let git_sha = env::var("GITHUB_SHA").unwrap_or_else(|_| "local".to_string());
    let trend_json = format!(
        "{{\n  \"git_sha\": \"{git_sha}\",\n  \"overlay_ssim\": {overlay_ssim:.6},\n  \"cache_hits\": {cache_hits},\n  \"cache_misses\": {cache_misses},\n  \"keystroke_p50_ms\": {ks_p50:.3},\n  \"keystroke_p95_ms\": {ks_p95:.3},\n  \"underlay_bake_p50_ms\": {ul_p50:.3},\n  \"underlay_bake_p95_ms\": {ul_p95:.3},\n  \"incremental_save_p50_ms\": {sv_p50:.3},\n  \"incremental_save_p95_ms\": {sv_p95:.3}\n}}\n"
    );
    let trend_path = diff_dir.join("benchmark_trend.json");
    let _ = fs::write(&trend_path, &trend_json);
    println!(
        "CI: overlay_ssim={overlay_ssim:.4} cache_hits={cache_hits}/{cache_misses} keystroke_p95={ks_p95:.3}ms underlay_p95={ul_p95:.3}ms save_p95={sv_p95:.3}ms -> {}",
        trend_path.display()
    );
}

#[test]
fn mtrd_v2_section7_highlight_decode_and_composite_test() {
    let content = b"BT /F1 14 Tf 1 0 0 1 72 720 Tm (Highlight Composite) Tj ET";
    let mut pdf = Vec::new();
    pdf.extend_from_slice(b"%PDF-1.4\n");
    let mut offs = Vec::new();
    let mut push_obj = |body: &[u8]| {
        offs.push(pdf.len());
        pdf.extend_from_slice(body);
    };
    push_obj(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
    push_obj(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
    push_obj(b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>\nendobj\n");
    push_obj(
        format!(
            "4 0 obj\n<< /Length {} >>\nstream\n{}\nendstream\nendobj\n",
            content.len(),
            std::str::from_utf8(content).unwrap()
        )
        .as_bytes(),
    );
    push_obj(b"5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");
    let xref = pdf.len();
    pdf.extend_from_slice(format!("xref\n0 {}\n0000000000 65535 f \n", offs.len() + 1).as_bytes());
    for o in &offs {
        pdf.extend_from_slice(format!("{o:010} 00000 n \n").as_bytes());
    }
    pdf.extend_from_slice(
        format!(
            "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n",
            offs.len() + 1
        )
        .as_bytes(),
    );

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list");
    let node_id = nodes[0].id.clone();
    let frame = session
        .apply_inline_style(
            0,
            &node_id,
            0,
            nodes[0].text.chars().count(),
            None,
            None,
            Some(true),
            Some(true),
            None,
            None,
            Some("Inter"),
            Some(Some(0xFFFF_EE58)),
            None,
            None,
            1000,
        )
        .expect("apply_inline_style");
    let decoded = decode_mtrd(&frame.display_list_bytes);
    assert!(
        !decoded.highlights.is_empty(),
        "MTRD v2 Section 7 must decode highlight_rects"
    );
    assert_eq!(decoded.highlights[0].color_argb, 0xFFFF_EE58);
    assert!(
        decoded.underlines.len() >= 2,
        "Must decode both underline and strikethrough segments"
    );

    let blank_bg = RenderedImage {
        width: 612,
        height: 792,
        rgba: vec![255u8; 612 * 792 * 4],
    };
    let mut cache = HashMap::new();
    let composited = composite_mtrd_over_underlay(
        &blank_bg,
        &frame.display_list_bytes,
        &mut cache,
        612.0,
        792.0,
    );
    assert!(
        composited
            .rgba
            .as_chunks::<4>()
            .0
            .iter()
            .any(|px| px[0] > 200 && px[1] > 200 && px[2] < 150),
        "Composited MTRD image must render yellow Section 7 highlight pixels"
    );
}

#[test]
fn pdfium_highlight_decoration_fonts_and_vector_rendering() {
    let Some(pdfium) = bind_pdfium() else {
        return;
    };

    let content = b"q 0.2 0.4 0.8 rg 1 0.1 0.1 RG 2 w 60 620 120 40 re B Q\nBT /F1 14 Tf 1 0 0 1 60 710 Tm (Visual M1 Test) Tj ET\n";
    let mut pdf = Vec::new();
    pdf.extend_from_slice(b"%PDF-1.4\n");
    let mut offs = Vec::new();
    let mut push_obj = |body: &[u8]| {
        offs.push(pdf.len());
        pdf.extend_from_slice(body);
    };
    push_obj(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
    push_obj(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
    push_obj(b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 800] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>\nendobj\n");
    push_obj(
        format!(
            "4 0 obj\n<< /Length {} >>\nstream\n{}\nendstream\nendobj\n",
            content.len(),
            std::str::from_utf8(content).unwrap()
        )
        .as_bytes(),
    );
    push_obj(b"5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");
    let xref = pdf.len();
    pdf.extend_from_slice(format!("xref\n0 {}\n0000000000 65535 f \n", offs.len() + 1).as_bytes());
    for o in &offs {
        pdf.extend_from_slice(format!("{o:010} 00000 n \n").as_bytes());
    }
    pdf.extend_from_slice(
        format!(
            "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n",
            offs.len() + 1
        )
        .as_bytes(),
    );

    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open");
    let nodes = session.list_text_nodes(0).expect("list text");
    let vecs = session.list_vector_nodes(0).expect("list vecs");
    assert_eq!(vecs.len(), 1);

    let style_frame = session
        .apply_inline_style(
            0,
            &nodes[0].id,
            0,
            nodes[0].text.chars().count(),
            Some(true),
            Some(false),
            Some(true),
            Some(true),
            Some(0xFF11_2233),
            None,
            Some("NotoSans"),
            Some(Some(0xFFFF_F176)),
            None,
            None,
            1000,
        )
        .expect("style");
    session
        .recolor_vector_node(
            0,
            &vecs[0].id,
            Some(0xFF22_AA44),
            Some(0xFF00_0000),
            Some(3.0),
            1100,
        )
        .expect("recolor");

    let previews = session.build_layer_preview_pdfs(0).expect("layer_preview");
    let bg = render_page_pdfium(&pdfium, &previews.underlay_pdf, 0, 400.0, 800.0);
    let mut cache = HashMap::new();
    let live = composite_mtrd_over_underlay(
        &bg,
        &style_frame.display_list_bytes,
        &mut cache,
        400.0,
        800.0,
    );
    let saved = session.compile_save(SaveMode::Incremental).expect("save");
    let committed = render_page_pdfium(&pdfium, &saved, 0, 400.0, 800.0);
    let line_box = rect_pt_to_px(
        PdfRect {
            left: 50.0,
            top: 60.0,
            right: 260.0,
            bottom: 120.0,
        },
        4.0,
        committed.width,
        committed.height,
        400.0,
        800.0,
    );
    let ssim = compute_ssim_region(
        &live,
        &committed,
        line_box[0],
        line_box[1],
        line_box[2],
        line_box[3],
    );
    assert!(
        ssim >= 0.85,
        "Live vs committed highlight/decor SSIM too low: {ssim:.4}"
    );
}

#[test]
fn revision_preview_matches_reopened_save_over_translucent_artwork() {
    let Some(pdfium) = bind_pdfium() else {
        return;
    };

    for has_hidden_layer in [false, true] {
        let layer_catalog = if has_hidden_layer {
            " /OCProperties << /OCGs [9 0 R] /D << /BaseState /ON /OFF [9 0 R] >> >>"
        } else {
            ""
        };
        let overlay = if has_hidden_layer {
            "/OC /Layer BDC /Art Do EMC"
        } else {
            "/Art Do"
        };
        let text_and_art =
            format!("BT /F1 14 Tf 14 34 Td (Fidelity) Tj 70 Tz 3 Ts (12) Tj ET\n{overlay}\n");
        let art = "q /GS gs 0.15 0.6 0.2 rg 19 32 38 18 re f Q\n";
        let objects = [
            format!("<< /Type /Catalog /Pages 2 0 R{layer_catalog} >>"),
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 108 72] >>".into(),
            "<< /Type /Page /Parent 2 0 R >>".into(),
            "<< /Type /Page /Parent 2 0 R /Contents 5 0 R /Resources << /Font << /F1 6 0 R >> /XObject << /Art 8 0 R >> /Properties << /Layer 9 0 R >> >> >>".into(),
            format!("<< /Length {} >>\nstream\n{text_and_art}endstream", text_and_art.len()),
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".into(),
            "<< /Type /ExtGState /ca 0.55 >>".into(),
            format!("<< /Type /XObject /Subtype /Form /BBox [0 0 108 72] /Resources << /ExtGState << /GS 7 0 R >> >> /Length {} >>\nstream\n{art}endstream", art.len()),
            "<< /Type /OCG /Name (Artwork) >>".into(),
        ];
        let mut source = b"%PDF-1.5\n".to_vec();
        let mut offsets = Vec::new();
        for (index, object) in objects.iter().enumerate() {
            offsets.push(source.len());
            source.extend_from_slice(format!("{} 0 obj\n{object}\nendobj\n", index + 1).as_bytes());
        }
        let xref = source.len();
        let size = offsets.len() + 1;
        source.extend_from_slice(format!("xref\n0 {size}\n0000000000 65535 f \n").as_bytes());
        for offset in offsets {
            source.extend_from_slice(format!("{offset:010} 00000 n \n").as_bytes());
        }
        source.extend_from_slice(
            format!("trailer\n<< /Size {size} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n")
                .as_bytes(),
        );

        let original_pixels = render_page_pdfium(&pdfium, &source, 1, 108.0, 72.0).rgba;
        let mut document = PdfSession::open(Arc::new(source.clone()), None).expect("open PDF");
        let nodes = document.list_text_nodes(1).expect("list text nodes");
        let node = nodes
            .iter()
            .find(|node| node.text.starts_with("Fidelity"))
            .expect("editable text");
        let mut draft = document.fork_for_edit();
        draft
            .replace_text(
                1,
                &node.id,
                node.text.replacen("Fidelity", "Updated", 1),
                7,
                None,
                0,
            )
            .expect("edit text");

        let preview = draft.compile_preview_page(1).expect("compile preview");
        let edited_pixels =
            render_page_pdfium(&pdfium, &preview.pdf_bytes, preview.page_index, 108.0, 72.0).rgba;
        let saved = draft
            .compile_save(SaveMode::Incremental)
            .expect("save edited PDF");
        assert_eq!(
            edited_pixels,
            render_page_pdfium(&pdfium, &saved, 1, 108.0, 72.0).rgba
        );
        assert_ne!(edited_pixels, original_pixels, "edit should be visible");

        assert!(draft.undo().is_some());
        let undone = draft
            .compile_save(SaveMode::Incremental)
            .expect("save undone PDF");
        assert_eq!(undone, source);
        assert!(draft.redo().is_some());
        assert_eq!(
            draft
                .compile_save(SaveMode::Incremental)
                .expect("save redone PDF"),
            saved
        );
        assert_eq!(
            document
                .compile_save(SaveMode::Incremental)
                .expect("base session remains clean"),
            source
        );
    }
}
