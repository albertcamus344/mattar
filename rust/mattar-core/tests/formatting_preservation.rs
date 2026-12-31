//! Formatting-preservation tests for text editing.
//!
//! Focused programmatic fixture: one editable PDF line whose inline text state changes
//! mid-line (horizontal scale `Tz`), painted BEFORE a translucent filled rectangle that
//! overlaps the line. The contracts under test are:
//!
//! 1. A no-op incremental save (including a promote-only session) is byte-identical to the
//!    source PDF.
//! 2. The parsed line exposes the mixed inline state as two distinct inline runs instead of
//!    collapsing them into one uniformly-scaled run.
//! 3. Editing the line and saving incrementally keeps BOTH horizontal scales, the edited
//!    text, and the paint order (the translucent overlay stays painted after the text).
//! 4. The translucent rectangle keeps its alpha and fill color across save/reopen.
//!
//! The fixture is generated in code (no binary assets) following the pattern already used by
//! `save_and_redaction.rs`. Every assertion below only relies on the public
//! `PdfSession` / `PdfDocumentReader` surface and on the PDF bytes themselves, so this file
//! also compiles against the pre-change engine and fails there on behavior (not on a
//! missing API), which keeps it usable as a minimal test case.

use std::sync::Arc;

use mattar_core::pdf::cos::PdfDocumentReader;
use mattar_core::scene::{GroupNode, PageScene, SceneNode, TextFrameNode};
use mattar_core::{PdfSession, SaveMode};

#[path = "support/pdf_builder.rs"]
mod pdf_builder;

use pdf_builder::{build_pdf_with_trailer, stream_obj};

/// Horizontal scale applied to the first inline run of the fixture line.
const FIRST_RUN_HORIZ_SCALE_PCT: f32 = 100.0;
/// Horizontal scale applied to the second inline run of the fixture line.
const SECOND_RUN_HORIZ_SCALE_PCT: f32 = 60.0;
/// Fill alpha of the translucent overlay rectangle (`/ca 0.4` -> round(0.4 * 255) = 102).
const OVERLAY_FILL_ALPHA: u32 = 0x66;
/// Fill RGB of the translucent overlay rectangle (`0.2 0.4 0.8 rg` -> 0x33, 0x66, 0xCC).
const OVERLAY_FILL_RGB: u32 = 0x00_33_66_CC;

/// One editable line with mixed inline text state (`Tz 60` for the second run) followed by a
/// translucent filled rectangle painted later over the line.
fn build_mixed_inline_state_fixture() -> Vec<u8> {
    let content = concat!(
        "BT\n",
        "/F1 12 Tf\n",
        "1 0 0 1 72 700 Tm\n",
        "(Base) Tj\n",
        "60 Tz\n",
        "(Narrow) Tj\n",
        "ET\n",
        "q\n",
        "/GS1 gs\n",
        "0.2 0.4 0.8 rg\n",
        "60 668 200 44 re\n",
        "f\n",
        "Q\n"
    );
    build_pdf_with_trailer(
        vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> /ExtGState << /GS1 6 0 R >> >> /Contents 4 0 R >>".to_vec(),
            ),
            (4, stream_obj("", content.as_bytes())),
            (5, b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec()),
            (6, b"<< /Type /ExtGState /ca 0.4 /CA 0.4 >>".to_vec()),
        ],
        "",
    )
}

fn parse(bytes: &[u8]) -> (PdfDocumentReader, &[u8]) {
    let reader = PdfDocumentReader::parse(bytes).expect("parse PDF");
    let slice = reader.pdf_slice(bytes);
    (reader, slice)
}

fn collect_text_frames<'a>(group: &'a GroupNode, out: &mut Vec<&'a TextFrameNode>) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) => out.push(tf),
            SceneNode::Group(sub) => collect_text_frames(sub, out),
            _ => {}
        }
    }
}

/// Returns the fixture's editable line from a parsed page scene.
fn find_fixture_frame(scene: &PageScene) -> &TextFrameNode {
    let mut frames = Vec::new();
    collect_text_frames(&scene.root, &mut frames);
    frames
        .into_iter()
        .find(|frame| frame.text.contains("Base"))
        .expect("fixture text frame")
}

/// Paint-order indices (within the page scene) of the editable line and of the translucent
/// overlay rectangle. Only leaf scene nodes are counted, so a lower index means "painted
/// earlier".
fn paint_order_indices(scene: &PageScene) -> (Option<usize>, Option<usize>) {
    let mut counter = 0usize;
    let mut text_idx = None;
    let mut vector_idx = None;
    walk_paint_order(&scene.root, &mut counter, &mut text_idx, &mut vector_idx);
    (text_idx, vector_idx)
}

fn walk_paint_order(
    group: &GroupNode,
    counter: &mut usize,
    text_idx: &mut Option<usize>,
    vector_idx: &mut Option<usize>,
) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) => {
                if tf.text.contains("Base") && text_idx.is_none() {
                    *text_idx = Some(*counter);
                }
                *counter += 1;
            }
            SceneNode::VectorPath(vp) => {
                if vp.fill_color_argb.is_some() && vector_idx.is_none() {
                    *vector_idx = Some(*counter);
                }
                *counter += 1;
            }
            SceneNode::Group(sub) => walk_paint_order(sub, counter, text_idx, vector_idx),
            _ => *counter += 1,
        }
    }
}

/// Locates `needle` in `haystack`, failing with the full stream for a readable diagnostic.
fn find_index(haystack: &str, needle: &str) -> usize {
    haystack.find(needle).unwrap_or_else(|| {
        panic!("saved content stream is missing {needle:?}:\n{haystack}");
    })
}

/// Extracts the `BT..ET` block that actually *paints* the first show operator.
///
/// This deliberately ignores the trailing "restore text state" blocks that the incremental
/// splicer emits after the edited text: those blocks re-emit `Tz`/`Tr`/... for the untouched
/// siblings, so scanning the whole stream for a `Tz` value would accept a document whose
/// painted text lost its mixed inline state.
fn painted_text_block(content: &str) -> &str {
    let show_idx = find_index(content, "] TJ");
    let start = content[..show_idx].rfind("BT\n").unwrap_or(0);
    let end = content[show_idx..]
        .find("ET")
        .map(|offset| show_idx + offset)
        .unwrap_or(content.len());
    &content[start..end]
}

/// The page content stream of `pdf` as text.
fn page_content_text(pdf: &[u8]) -> String {
    let (reader, slice) = parse(pdf);
    let page = reader.page(slice, 0).expect("page 0");
    let stream = reader
        .read_page_content_bytes(slice, page)
        .expect("page content bytes");
    String::from_utf8_lossy(&stream).into_owned()
}

#[test]
fn no_op_incremental_save_is_byte_identical() {
    let pdf = build_mixed_inline_state_fixture();
    let mut session = PdfSession::open(Arc::new(pdf.clone()), None).expect("open session");
    let nodes = session.list_text_nodes(0).expect("list text nodes");
    assert_eq!(
        nodes.len(),
        1,
        "fixture must expose exactly one editable line, got {nodes:?}"
    );

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("no-op incremental save");
    assert_eq!(
        saved, pdf,
        "no-op incremental save must be byte-identical to the source PDF"
    );
}

#[test]
fn promote_only_incremental_save_is_byte_identical() {
    let pdf = build_mixed_inline_state_fixture();
    let mut session = PdfSession::open(Arc::new(pdf.clone()), None).expect("open session");
    let target = session
        .list_text_nodes(0)
        .expect("list text nodes")
        .into_iter()
        .find(|node| node.text.contains("Base"))
        .expect("target line");

    // Promotion alone must not dirty the document: it is the first step of every edit.
    session.promote_node(0, &target.id).expect("promote target");
    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("promote-only incremental save");
    assert_eq!(
        saved, pdf,
        "promote-only incremental save must be byte-identical to the source PDF"
    );
}

#[test]
fn parsed_line_exposes_mixed_inline_state_as_distinct_runs() {
    let pdf = build_mixed_inline_state_fixture();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open session");
    let scene = session.ensure_page_scene(0).expect("page scene");
    let frame = find_fixture_frame(&scene);

    assert!(
        frame.text.contains("Base") && frame.text.contains("Narrow"),
        "fixture line must contain both inline fragments, got {:?}",
        frame.text
    );
    assert_eq!(
        frame.runs.len(),
        2,
        "mixed inline state must be preserved as two distinct runs, got {:?}",
        frame
            .runs
            .iter()
            .map(|run| (run.start_char, run.end_char))
            .collect::<Vec<_>>()
    );
    assert_eq!(
        (frame.runs[0].start_char, frame.runs[0].end_char),
        (0, 4),
        "unexpected first inline run bounds"
    );
    assert_eq!(
        (frame.runs[1].start_char, frame.runs[1].end_char),
        (4, 10),
        "unexpected second inline run bounds"
    );
}

#[test]
fn edited_line_preserves_mixed_inline_text_state_and_paint_order() {
    let pdf = build_mixed_inline_state_fixture();
    let mut session = PdfSession::open(Arc::new(pdf), None).expect("open session");

    let target = session
        .list_text_nodes(0)
        .expect("list text nodes")
        .into_iter()
        .find(|node| node.text.contains("Base"))
        .expect("target line");

    session.promote_node(0, &target.id).expect("promote target");
    // The edit keeps the "Base" prefix intact, so the first inline run stays [0..4) at 100%
    // scale while the rewritten tail stays in the second, 60%-scaled inline run [4..9).
    let edited_text = "BaseWider";
    session
        .replace_text(
            0,
            &target.id,
            edited_text.to_string(),
            edited_text.chars().count(),
            None,
            1000,
        )
        .expect("edit target line");

    let saved = session
        .compile_save(SaveMode::Incremental)
        .expect("incremental save");

    let content = page_content_text(&saved);
    let painted = painted_text_block(&content);
    assert!(
        painted.contains(&format!("{FIRST_RUN_HORIZ_SCALE_PCT:.4} Tz")),
        "painted text lost the 100% horizontal-scale run:\n{painted}"
    );
    assert!(
        painted.contains(&format!("{SECOND_RUN_HORIZ_SCALE_PCT:.4} Tz")),
        "painted text lost the 60% horizontal-scale run:\n{painted}"
    );
    let painted_tj_count = painted
        .lines()
        .filter(|line| {
            let trimmed = line.trim();
            trimmed.ends_with("] TJ") && !trimmed.starts_with("[()")
        })
        .count();
    assert_eq!(
        painted_tj_count, 2,
        "each inline run must be painted with its own text state:\n{painted}"
    );

    // Paint order: the translucent overlay must still be painted after the text.
    let text_show_idx = find_index(&content, "] TJ");
    let overlay_gs_idx = find_index(&content, "/GS1 gs");
    assert!(
        text_show_idx < overlay_gs_idx,
        "translucent overlay must stay painted after the text:\n{content}"
    );

    // Reopen the saved PDF independently and re-check formatting + overlay state.
    let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen saved PDF");
    let reopened_text = reopened.extract_page_text(0).expect("reopened page text");
    assert!(
        reopened_text.contains(edited_text),
        "edited text did not survive save/reopen: {reopened_text:?}"
    );

    let reopened_scene = reopened.ensure_page_scene(0).expect("reopened page scene");
    let reopened_frame = find_fixture_frame(&reopened_scene);
    assert_eq!(
        reopened_frame.runs.len(),
        2,
        "reopened line must still expose two inline runs, got {:?}",
        reopened_frame
            .runs
            .iter()
            .map(|run| (run.start_char, run.end_char))
            .collect::<Vec<_>>()
    );
    assert_eq!(
        (
            reopened_frame.runs[0].start_char,
            reopened_frame.runs[0].end_char
        ),
        (0, 4),
        "reopened line lost the first inline run bounds"
    );
    assert_eq!(
        (
            reopened_frame.runs[1].start_char,
            reopened_frame.runs[1].end_char
        ),
        (4, 9),
        "reopened line lost the second inline run bounds"
    );

    let (text_idx, vector_idx) = paint_order_indices(&reopened_scene);
    let text_idx = text_idx.expect("reopened scene must expose the editable line");
    let vector_idx = vector_idx.expect("reopened scene must expose the overlay rectangle");
    assert!(
        text_idx < vector_idx,
        "reopened scene must keep the overlay rectangle painted after the text ({text_idx} vs {vector_idx})"
    );

    let vectors = reopened
        .list_vector_nodes(0)
        .expect("reopened vector nodes");
    let overlay = vectors
        .iter()
        .find(|vector| vector.fill_color_argb.is_some())
        .expect("translucent overlay vector");
    let fill = overlay.fill_color_argb.expect("overlay fill color");
    assert_eq!(
        fill >> 24,
        OVERLAY_FILL_ALPHA,
        "translucent overlay alpha must survive save/reopen (fill {fill:#010X})"
    );
    assert_eq!(
        fill & 0x00FF_FFFF,
        OVERLAY_FILL_RGB,
        "translucent overlay fill color must survive save/reopen (fill {fill:#010X})"
    );
}
