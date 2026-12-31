use std::borrow::Cow;
use std::cell::RefCell;
use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
use std::io::Write;
use std::sync::Arc;

use flate2::{Compress, Compression, FlushCompress, Status};

use crate::pdf::cos::{CosValue, PdfDocumentReader, ResolvedPage};
use crate::scene::{
    pdf_point_to_visual, visual_point_to_pdf, BlendMode, DirtyMask, GroupNode, ImageNode,
    PageScene, PaintNumber, PdfMatrix, PdfPaint, PdfRect, RemovedSpan, SceneNode, TextFrameNode,
    TextOpSpan, TextStateSnapshot, VectorPathNode,
};
use crate::text::shaper::ShapedTextLayout;
use crate::text::subset_font::{
    write_subset_font_with_cache, SubsetFont, SubsetFontCache, SubsetFontIdentity, SubsetFontSource,
};
use crate::{PdfError, PdfResult, SaveMode};

/// Result of compiling a save operation without forcing a full-file copy on incremental saves.
///
/// - `NoChange`: no page had effective mutations (the original PDF bytes are already up to date).
/// - `IncrementalDelta(Vec<u8>)`: append-only incremental update tail whose `xref` offsets are
///   computed relative to `original_bytes.len()`, ready to concatenate directly after the original
///   PDF bytes without allocating a full-file copy in Rust.
/// - `FullDocument(Vec<u8>)`: complete standalone PDF bytes (used for `SaveMode::FullOptimize`,
///   redaction saves, or fallback full rewrites).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CompiledSaveOutput {
    NoChange,
    IncrementalDelta(Vec<u8>),
    FullDocument(Vec<u8>),
}

/// Immutable session-cached single-page preview template holding pre-remapped PDF prefix bytes,
/// frozen object-remapping tables, and already-remapped page resources and attributes.
pub(crate) struct PreviewPageTemplate {
    prefix_bytes: Vec<u8>,
    obj_remap: HashMap<u32, u32>,
    xref_offsets: HashMap<u32, usize>,
    next_obj_num: u32,
    remapped_resources: BTreeMap<String, CosValue>,
    remapped_page_attrs: BTreeMap<String, CosValue>,
}

/// Default byte-length floor at or below which `SaveMode::Incremental` emits rewritten
/// streams uncompressed (`StreamCompression::None`) to avoid paying `zlib_rs::deflate::reset`
/// overhead on tiny incremental streams.
pub(crate) const INCREMENTAL_FLATE_MIN_STREAM_BYTES: usize = 4 * 1024;

/// Default byte-length threshold above which `SaveMode::Incremental` emits rewritten
/// page content streams uncompressed (`StreamCompression::None`) to avoid paying
/// full-stream Flate recompression latency on large-stream PDFs.
pub(crate) const INCREMENTAL_FLATE_MAX_STREAM_BYTES: usize = 64 * 1024;

/// Tiered stream compression policy used across ephemeral previews, incremental saves,
/// and compact full-optimize exports.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum StreamCompression {
    /// Emit raw uncompressed PDF streams without `/Filter /FlateDecode`.
    /// Used for ephemeral in-memory preview PDFs.
    None,
    /// Fast level-1 Flate compression (`Compression::fast()`).
    /// Used for `SaveMode::Incremental` to minimize interactive save latency.
    Fast,
    /// Default level-6 Flate compression (`Compression::default()`).
    /// Used for `SaveMode::FullOptimize` to keep exported files compact.
    Default,
}

impl StreamCompression {
    pub(crate) fn flate_level(self) -> Option<Compression> {
        match self {
            StreamCompression::None => None,
            StreamCompression::Fast => Some(Compression::fast()),
            StreamCompression::Default => Some(Compression::default()),
        }
    }
}

enum RawContentSource<'a> {
    #[cfg(test)]
    None,
    SinglePage {
        page_index: usize,
        bytes: &'a [u8],
    },
    Cache(&'a mut HashMap<usize, Arc<[u8]>>),
}

impl<'a> RawContentSource<'a> {
    fn get_or_read(
        &mut self,
        page_index: usize,
        reader: &PdfDocumentReader,
        pdf_slice: &[u8],
        resolved: &ResolvedPage,
    ) -> PdfResult<Cow<'_, [u8]>> {
        match self {
            RawContentSource::SinglePage {
                page_index: cached_page,
                bytes,
            } if *cached_page == page_index => Ok(Cow::Borrowed(bytes)),
            RawContentSource::Cache(cache) => {
                if let std::collections::hash_map::Entry::Vacant(e) = cache.entry(page_index) {
                    let decoded: Arc<[u8]> =
                        Arc::from(reader.read_page_content_bytes(pdf_slice, resolved)?);
                    e.insert(decoded);
                }
                match cache.get(&page_index) {
                    Some(cached) => Ok(Cow::Borrowed(cached.as_ref())),
                    None => Ok(Cow::Owned(
                        reader.read_page_content_bytes(pdf_slice, resolved)?,
                    )),
                }
            }
            _ => Ok(Cow::Owned(
                reader.read_page_content_bytes(pdf_slice, resolved)?,
            )),
        }
    }
}

/// 1-page scratch PDFs baked by PDFium around promoted live `SceneNode`s so live text editing
/// composites accurately at 60-120 fps with zero background loss or sibling line drift.
#[derive(Debug, Clone)]
pub struct LayerPreviewPdfs {
    /// 1-page PDF containing the full page with only the promoted show-op(s) invisibly suppressed (`3 Tr`).
    pub underlay_pdf: Vec<u8>,
    /// Optional 1-page transparent overlay PDF for content painted strictly above the active node.
    pub overlay_pdf: Option<Vec<u8>>,
}

enum UnderlaySuppression<'a> {
    FormCall {
        span: (usize, usize),
        name: &'a str,
    },
    HideText {
        span: (usize, usize),
        prior_tr: u8,
    },
    Omit {
        span: (usize, usize),
    },
    ShiftText {
        op_span: &'a TextOpSpan,
        node: &'a TextFrameNode,
    },
    ShiftGraphic {
        span: (usize, usize),
        node: &'a TextFrameNode,
    },
}

impl<'a> UnderlaySuppression<'a> {
    fn span(&self) -> (usize, usize) {
        match *self {
            UnderlaySuppression::FormCall { span, .. } => span,
            UnderlaySuppression::HideText { span, .. } => span,
            UnderlaySuppression::Omit { span } => span,
            UnderlaySuppression::ShiftText { op_span, .. } => op_span.span,
            UnderlaySuppression::ShiftGraphic { span, .. } => span,
        }
    }

    fn priority(&self) -> u8 {
        match *self {
            UnderlaySuppression::Omit { .. } => 0,
            UnderlaySuppression::HideText { .. } => 1,
            UnderlaySuppression::FormCall { .. } => 2,
            UnderlaySuppression::ShiftText { .. } | UnderlaySuppression::ShiftGraphic { .. } => 3,
        }
    }
}

enum StreamEdit<'a> {
    InsertBytes {
        offset: usize,
        order: u8,
        bytes: Vec<u8>,
    },
    FormCall {
        span: (usize, usize),
        name: &'a str,
    },
    ReplaceText {
        span: (usize, usize),
        node: &'a TextFrameNode,
    },
    ReplaceTextShow {
        span: (usize, usize),
        bytes: Vec<u8>,
    },
    ShiftText {
        op_span: &'a TextOpSpan,
        node: &'a TextFrameNode,
    },
    ShiftGraphic {
        span: (usize, usize),
        node: &'a TextFrameNode,
    },
    RemoveOwnedSpan {
        span: &'a TextOpSpan,
    },
    OmitSpan {
        span: (usize, usize),
    },
    ReplaceImage {
        span: (usize, usize),
        node: &'a ImageNode,
        override_name: Option<&'a str>,
    },
    ReplaceVector {
        span: (usize, usize),
        node: &'a VectorPathNode,
    },
    RemoveSpan {
        removed: &'a RemovedSpan,
    },
}

impl<'a> StreamEdit<'a> {
    fn span(&self) -> (usize, usize) {
        match self {
            StreamEdit::InsertBytes { offset, .. } => (*offset, *offset),
            StreamEdit::FormCall { span, .. } => *span,
            StreamEdit::ReplaceText { span, .. } => *span,
            StreamEdit::ReplaceTextShow { span, .. } => *span,
            StreamEdit::ShiftText { op_span, .. } => op_span.span,
            StreamEdit::ShiftGraphic { span, .. } => *span,
            StreamEdit::RemoveOwnedSpan { span } => span.span,
            StreamEdit::OmitSpan { span } => *span,
            StreamEdit::ReplaceImage { span, .. } => *span,
            StreamEdit::ReplaceVector { span, .. } => *span,
            StreamEdit::RemoveSpan { removed } => removed.span,
        }
    }

    fn is_insert(&self) -> bool {
        matches!(self, StreamEdit::InsertBytes { .. })
    }

    fn insert_order(&self) -> u8 {
        match self {
            StreamEdit::InsertBytes { order, .. } => *order,
            _ => 0,
        }
    }

    fn priority(&self) -> u8 {
        match self {
            StreamEdit::InsertBytes { .. } => 0,
            StreamEdit::OmitSpan { .. } | StreamEdit::RemoveSpan { .. } => 1,
            StreamEdit::RemoveOwnedSpan { .. } => 2,
            StreamEdit::ReplaceText { .. }
            | StreamEdit::ReplaceTextShow { .. }
            | StreamEdit::ReplaceImage { .. }
            | StreamEdit::ReplaceVector { .. }
            | StreamEdit::FormCall { .. } => 3,
            StreamEdit::ShiftText { .. } | StreamEdit::ShiftGraphic { .. } => 4,
        }
    }
}

/// Deterministic compiler from retained `PageScene` + pre-shaped `ShapedTextLayout` back to
/// ISO 32000-2 PDF bytes, supporting:
/// - Lossless `3 Tr` underlay suppression inside shared `BT..ET` blocks with full inherited `/Resources` cloning
/// - Byte-exact No-Op Edit preservation (`raw_content` untouched when no net mutation occurred)
/// - Exact `Tm`/`Tlm` & text-state re-anchoring after spliced edits inside multi-line `BT..ET` blocks
/// - `SaveMode::Incremental` supporting both classic `xref` tables and PDF 1.5+ `/Type /XRef` streams
/// - `SaveMode::FullOptimize` (Flate-compressed stream rewrite with recursive resource cloning)
pub struct SceneToPdfCompiler;

impl SceneToPdfCompiler {
    /// Compiles a preview PDF for `scene.page_index` returning `(pdf_bytes, target_page_index)`.
    ///
    /// Uses the compact self-contained 1-page PDF (`target_page_index == 0`) — cloning catalog-level
    /// `OCProperties` and `OutputIntents` into the cached page template when present — and falls back
    /// to the exact full `compile_incremental` revision (`target_page_index == scene.page_index`)
    /// only when interactive `AcroForm` or page `Widget` annotations require full document linkage.
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn compile_preview_page_with_raw_and_cache(
        reader: &PdfDocumentReader,
        original_bytes: &[u8],
        scene: &Arc<PageScene>,
        raw_content: &[u8],
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
        subset_font_cache: Option<&mut SubsetFontCache>,
        preview_template_cache: Option<&mut HashMap<usize, Arc<PreviewPageTemplate>>>,
    ) -> PdfResult<(Vec<u8>, usize)> {
        let pdf_slice = reader.pdf_slice(original_bytes);
        let resolved = reader.page(pdf_slice, scene.page_index)?;
        if requires_full_incremental_preview(reader, pdf_slice, resolved) {
            if !scene.has_effective_mutations() {
                return Ok((original_bytes.to_vec(), scene.page_index));
            }
            let page_idx = scene.page_index;
            let mut raw_source = RawContentSource::SinglePage {
                page_index: page_idx,
                bytes: raw_content,
            };
            let bytes = Self::compile_incremental(
                reader,
                original_bytes,
                &[(&page_idx, scene)],
                layouts,
                CompileOptions {
                    force_splice_promoted: false,
                    compression: StreamCompression::Fast,
                    min_flate_stream_bytes: Some(INCREMENTAL_FLATE_MIN_STREAM_BYTES),
                    max_flate_stream_bytes: Some(INCREMENTAL_FLATE_MAX_STREAM_BYTES),
                },
                &mut raw_source,
                subset_font_cache,
            )?;
            return Ok((bytes, page_idx));
        }
        let bytes = Self::compile_single_page_preview_with_raw_and_cache(
            reader,
            original_bytes,
            scene,
            raw_content,
            layouts,
            subset_font_cache,
            preview_template_cache,
        )?;
        Ok((bytes, 0))
    }

    fn compile_single_page_preview_with_raw_and_cache(
        reader: &PdfDocumentReader,
        original_bytes: &[u8],
        scene: &PageScene,
        raw_content: &[u8],
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
        subset_font_cache: Option<&mut SubsetFontCache>,
        preview_template_cache: Option<&mut HashMap<usize, Arc<PreviewPageTemplate>>>,
    ) -> PdfResult<Vec<u8>> {
        let pdf_slice = reader.pdf_slice(original_bytes);
        let resolved = reader.page(pdf_slice, scene.page_index)?;
        if let Some(cache) = preview_template_cache {
            let template = if let Some(existing) = cache.get(&scene.page_index) {
                Arc::clone(existing)
            } else {
                let built = Arc::new(build_preview_page_template(reader, pdf_slice, resolved));
                cache.insert(scene.page_index, Arc::clone(&built));
                built
            };
            return build_single_page_pdf_from_template(
                reader,
                pdf_slice,
                resolved,
                &template,
                SinglePageContent::RewriteForms {
                    scene,
                    raw_content,
                    layouts,
                    underlay: false,
                },
                None,
                StreamCompression::None,
                subset_font_cache,
            );
        }
        build_single_page_pdf(
            reader,
            pdf_slice,
            resolved,
            SinglePageContent::RewriteForms {
                scene,
                raw_content,
                layouts,
                underlay: false,
            },
            None,
            StreamCompression::None,
            subset_font_cache,
        )
    }

    /// Builds a 1-page Underlay PDF and an optional transparent 1-page Overlay PDF when
    /// Z-order annotations (highlights, stamps, markups, ink, watermarks) overlap promoted text.
    pub fn build_layer_preview_pdfs_with_raw(
        reader: &PdfDocumentReader,
        original_pdf: &[u8],
        scene: &PageScene,
        raw_content: &[u8],
    ) -> PdfResult<LayerPreviewPdfs> {
        Self::build_layer_preview_pdfs_with_raw_and_cache(
            reader,
            original_pdf,
            scene,
            raw_content,
            None,
        )
    }

    pub(crate) fn build_layer_preview_pdfs_with_raw_and_cache(
        reader: &PdfDocumentReader,
        original_pdf: &[u8],
        scene: &PageScene,
        raw_content: &[u8],
        preview_template_cache: Option<&mut HashMap<usize, Arc<PreviewPageTemplate>>>,
    ) -> PdfResult<LayerPreviewPdfs> {
        let pdf_slice = reader.pdf_slice(original_pdf);
        let resolved = reader.page(pdf_slice, scene.page_index)?;
        let promoted_rects = collect_promoted_text_rects(&scene.root, &scene.promoted_node_ids);

        let (underlay_annots, overlay_annots) =
            split_overlapping_annots(reader, pdf_slice, resolved, &promoted_rects);
        let annots_override = (!overlay_annots.is_empty()).then_some(underlay_annots);

        let cached_template = preview_template_cache.map(|cache| {
            if let Some(existing) = cache.get(&scene.page_index) {
                Arc::clone(existing)
            } else {
                let built = Arc::new(build_preview_page_template(reader, pdf_slice, resolved));
                cache.insert(scene.page_index, Arc::clone(&built));
                built
            }
        });

        let underlay_pdf = if has_forms(scene) {
            let empty_layouts = HashMap::new();
            let content = SinglePageContent::RewriteForms {
                scene,
                raw_content,
                layouts: &empty_layouts,
                underlay: true,
            };
            if let Some(template) = cached_template.as_deref() {
                build_single_page_pdf_from_template(
                    reader,
                    pdf_slice,
                    resolved,
                    template,
                    content,
                    annots_override,
                    StreamCompression::None,
                    None,
                )?
            } else {
                build_single_page_pdf(
                    reader,
                    pdf_slice,
                    resolved,
                    content,
                    annots_override,
                    StreamCompression::None,
                    None,
                )?
            }
        } else {
            let underlay_stream = Self::suppressed_stream(
                scene,
                resolved.crop_box,
                resolved.rotate_deg,
                raw_content,
                &[],
            );
            let content = SinglePageContent::RawStream(&underlay_stream);
            if let Some(template) = cached_template.as_deref() {
                build_single_page_pdf_from_template(
                    reader,
                    pdf_slice,
                    resolved,
                    template,
                    content,
                    annots_override,
                    StreamCompression::None,
                    None,
                )?
            } else {
                build_single_page_pdf(
                    reader,
                    pdf_slice,
                    resolved,
                    content,
                    annots_override,
                    StreamCompression::None,
                    None,
                )?
            }
        };

        let overlay_pdf = if overlay_annots.is_empty() {
            None
        } else {
            Some(build_single_page_pdf(
                reader,
                pdf_slice,
                resolved,
                SinglePageContent::RawStream(b""),
                Some(overlay_annots),
                StreamCompression::None,
                None,
            )?)
        };

        Ok(LayerPreviewPdfs {
            underlay_pdf,
            overlay_pdf,
        })
    }

    fn suppressed_stream(
        scene: &PageScene,
        crop: [f32; 4],
        rotate: i32,
        raw_content: &[u8],
        calls: &[((usize, usize), String)],
    ) -> Vec<u8> {
        let mut suppressions: Vec<UnderlaySuppression> = Vec::new();
        collect_underlay_suppressions(&scene.root, scene, &mut suppressions);
        for rem in &scene.removed_spans {
            if rem.is_text_show {
                suppressions.push(UnderlaySuppression::HideText {
                    span: rem.span,
                    prior_tr: rem.text_state_after.text_render_mode,
                });
            } else {
                suppressions.push(UnderlaySuppression::Omit { span: rem.span });
            }
        }
        for (span, name) in calls {
            suppressions.push(UnderlaySuppression::FormCall { span: *span, name });
        }
        suppressions.sort_by_key(|op| {
            let (s, e) = op.span();
            (s, op.priority(), e)
        });
        suppressions.dedup_by(|a, b| a.span() == b.span());

        let mut underlay_stream = Vec::with_capacity(raw_content.len() + suppressions.len() * 24);
        let mut cursor = 0usize;

        for op in suppressions {
            let (s, e) = op.span();
            if s < cursor || s >= e || e > raw_content.len() {
                continue;
            }
            underlay_stream.extend_from_slice(&raw_content[cursor..s]);
            match op {
                UnderlaySuppression::FormCall { name, .. } => {
                    write_pdf_name(name, &mut underlay_stream);
                    underlay_stream.extend_from_slice(b" Do");
                }
                UnderlaySuppression::HideText { prior_tr, .. } => {
                    // ISO 32000-1 §9.3.6: Rendering mode 3 ("neither fill nor stroke") keeps
                    // exact Tm/Tlm advancement and T*/'/" line moves intact for all sibling ops
                    // without ever emitting illegal q/Q inside BT..ET.
                    underlay_stream.extend_from_slice(b"\n3 Tr\n");
                    underlay_stream.extend_from_slice(&raw_content[s..e]);
                    let _ = writeln!(underlay_stream, "\n{prior_tr} Tr");
                }
                UnderlaySuppression::Omit { .. } => {
                    underlay_stream.push(b' ');
                }
                UnderlaySuppression::ShiftText { op_span, node } => {
                    emit_shift_text_op(
                        op_span,
                        &raw_content[s..e],
                        crop,
                        rotate,
                        node.flow_dy_pt,
                        &mut underlay_stream,
                    );
                }
                UnderlaySuppression::ShiftGraphic { span, node } => {
                    emit_shift_graphic_op(
                        node.ctm_for_graphic_span(span),
                        &raw_content[s..e],
                        crop,
                        rotate,
                        0.0,
                        node.flow_dy_pt,
                        &mut underlay_stream,
                    );
                }
            }
            cursor = e;
        }
        if cursor < raw_content.len() {
            underlay_stream.extend_from_slice(&raw_content[cursor..]);
        }

        underlay_stream
    }

    #[cfg(test)]
    pub(crate) fn compile_with_options_and_cache(
        reader: &PdfDocumentReader,
        original_bytes: &[u8],
        scenes: &HashMap<usize, Arc<PageScene>>,
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
        mode: SaveMode,
        force_splice_promoted: bool,
        page_content_cache: &mut HashMap<usize, Arc<[u8]>>,
    ) -> PdfResult<Vec<u8>> {
        let mut raw_source = RawContentSource::Cache(page_content_cache);
        Self::compile_with_options_and_source(
            reader,
            original_bytes,
            scenes,
            layouts,
            mode,
            force_splice_promoted,
            &mut raw_source,
            None,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn compile_with_options_and_caches(
        reader: &PdfDocumentReader,
        original_bytes: &[u8],
        scenes: &HashMap<usize, Arc<PageScene>>,
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
        mode: SaveMode,
        force_splice_promoted: bool,
        page_content_cache: &mut HashMap<usize, Arc<[u8]>>,
        subset_font_cache: &mut SubsetFontCache,
    ) -> PdfResult<Vec<u8>> {
        let mut raw_source = RawContentSource::Cache(page_content_cache);
        Self::compile_with_options_and_source(
            reader,
            original_bytes,
            scenes,
            layouts,
            mode,
            force_splice_promoted,
            &mut raw_source,
            Some(subset_font_cache),
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn compile_save_output_with_options_and_caches(
        reader: &PdfDocumentReader,
        original_bytes: &[u8],
        scenes: &HashMap<usize, Arc<PageScene>>,
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
        mode: SaveMode,
        force_splice_promoted: bool,
        page_content_cache: &mut HashMap<usize, Arc<[u8]>>,
        subset_font_cache: &mut SubsetFontCache,
    ) -> PdfResult<CompiledSaveOutput> {
        let mut raw_source = RawContentSource::Cache(page_content_cache);
        Self::compile_save_output_with_options_and_source(
            reader,
            original_bytes,
            scenes,
            layouts,
            mode,
            force_splice_promoted,
            &mut raw_source,
            Some(subset_font_cache),
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn compile_with_options_and_source(
        reader: &PdfDocumentReader,
        original_bytes: &[u8],
        scenes: &HashMap<usize, Arc<PageScene>>,
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
        mode: SaveMode,
        force_splice_promoted: bool,
        raw_source: &mut RawContentSource<'_>,
        subset_font_cache: Option<&mut SubsetFontCache>,
    ) -> PdfResult<Vec<u8>> {
        match Self::compile_save_output_with_options_and_source(
            reader,
            original_bytes,
            scenes,
            layouts,
            mode,
            force_splice_promoted,
            raw_source,
            subset_font_cache,
        )? {
            CompiledSaveOutput::NoChange => Ok(original_bytes.to_vec()),
            CompiledSaveOutput::IncrementalDelta(delta) => {
                let mut out = Vec::with_capacity(original_bytes.len() + delta.len());
                out.extend_from_slice(original_bytes);
                out.extend_from_slice(&delta);
                Ok(out)
            }
            CompiledSaveOutput::FullDocument(bytes) => Ok(bytes),
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn compile_save_output_with_options_and_source(
        reader: &PdfDocumentReader,
        original_bytes: &[u8],
        scenes: &HashMap<usize, Arc<PageScene>>,
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
        mode: SaveMode,
        force_splice_promoted: bool,
        raw_source: &mut RawContentSource<'_>,
        subset_font_cache: Option<&mut SubsetFontCache>,
    ) -> PdfResult<CompiledSaveOutput> {
        let dirty_pages: Vec<(&usize, &Arc<PageScene>)> = scenes
            .iter()
            .filter(|(_, s)| {
                s.has_effective_mutations()
                    || (force_splice_promoted && !s.promoted_node_ids.is_empty())
            })
            .collect();

        if dirty_pages.is_empty() {
            return Ok(CompiledSaveOutput::NoChange);
        }

        // Redaction must never leave the original (unredacted) object graph recoverable through
        // an incremental revision chain. Any page with an active redaction box upgrades the save
        // to a compact full rewrite regardless of the caller's requested mode.
        let redaction_rects: HashMap<usize, Vec<PdfRect>> = scenes
            .iter()
            .filter_map(|(&page_index, scene)| {
                let rects = scene.redaction_rects();
                (!rects.is_empty()).then_some((page_index, rects))
            })
            .collect();
        let effective_mode = if !redaction_rects.is_empty()
            || (mode == SaveMode::Incremental
                && (reader.is_encrypted()
                    || find_last_startxref(reader.pdf_slice(original_bytes)).is_none()))
        {
            SaveMode::FullOptimize
        } else {
            mode
        };

        match effective_mode {
            SaveMode::Incremental => {
                let delta = Self::compile_incremental_delta(
                    reader,
                    original_bytes,
                    &dirty_pages,
                    layouts,
                    CompileOptions {
                        force_splice_promoted,
                        compression: StreamCompression::Fast,
                        min_flate_stream_bytes: Some(INCREMENTAL_FLATE_MIN_STREAM_BYTES),
                        max_flate_stream_bytes: Some(INCREMENTAL_FLATE_MAX_STREAM_BYTES),
                    },
                    raw_source,
                    subset_font_cache,
                )?;
                Ok(CompiledSaveOutput::IncrementalDelta(delta))
            }
            SaveMode::FullOptimize => {
                let bytes = Self::compile_full_optimize(
                    reader,
                    original_bytes,
                    scenes,
                    layouts,
                    &redaction_rects,
                    CompileOptions {
                        force_splice_promoted,
                        compression: StreamCompression::Default,
                        min_flate_stream_bytes: None,
                        max_flate_stream_bytes: None,
                    },
                    raw_source,
                    subset_font_cache,
                )?;
                Ok(CompiledSaveOutput::FullDocument(bytes))
            }
        }
    }

    /// Rewrites a compacted PDF containing only live pages and recursively cloned referenced
    /// font/XObject/ExtGState/ColorSpace resources, stripping redacted streams and old revisions.
    #[allow(clippy::too_many_arguments)]
    fn compile_full_optimize(
        reader: &PdfDocumentReader,
        original_bytes: &[u8],
        scenes: &HashMap<usize, Arc<PageScene>>,
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
        redaction_rects: &HashMap<usize, Vec<PdfRect>>,
        options: CompileOptions,
        raw_source: &mut RawContentSource<'_>,
        mut subset_font_cache: Option<&mut SubsetFontCache>,
    ) -> PdfResult<Vec<u8>> {
        let CompileOptions {
            force_splice_promoted,
            compression,
            ..
        } = options;
        let pdf_slice = reader.pdf_slice(original_bytes);
        let page_count = reader.page_count();
        if page_count == 0 {
            return Ok(original_bytes.to_vec());
        }

        let mut out = Vec::with_capacity(pdf_slice.len());
        out.extend_from_slice(b"%PDF-1.4\n");

        let mut next_obj_num: u32 = 3;
        let mut page_obj_nums: Vec<u32> = Vec::with_capacity(page_count);
        let mut xref_offsets: HashMap<u32, usize> = HashMap::new();
        let mut obj_remap: HashMap<u32, u32> = HashMap::new();
        let mut page_obj_to_index: HashMap<u32, usize> = HashMap::new();

        for page_index in 0..page_count {
            let page_obj = next_obj_num;
            page_obj_nums.push(page_obj);
            next_obj_num += 1;
            if let Ok(resolved) = reader.page(pdf_slice, page_index) {
                if resolved.obj_num > 0 {
                    obj_remap.insert(resolved.obj_num, page_obj);
                    page_obj_to_index.insert(resolved.obj_num, page_index);
                }
            }
        }

        // Redaction is a whole-document operation: intersecting annotations (and their payload
        // objects) must be dropped before any catalog/trailer graph is copied so that later
        // references cannot resurrect them.
        let mut annot_overrides: HashMap<usize, Vec<CosValue>> = HashMap::new();
        let mut excluded_objects: HashSet<u32> = HashSet::new();
        for (&page_index, rects) in redaction_rects {
            if rects.is_empty() {
                continue;
            }
            let resolved = reader.page(pdf_slice, page_index)?;
            let orig_dict = reader.read_page_dict(pdf_slice, resolved).ok_or_else(|| {
                PdfError::InvalidPdf(format!(
                    "Redaction cannot verify page {page_index}: page object is unreadable"
                ))
            })?;
            let Some(annots_raw) = orig_dict.get("Annots") else {
                continue;
            };
            let resolved_annots = reader.resolve(pdf_slice, annots_raw).ok_or_else(|| {
                PdfError::InvalidPdf(format!(
                    "Redaction cannot verify page {page_index}: /Annots is unresolvable"
                ))
            })?;
            let items = resolved_annots.as_array().ok_or_else(|| {
                PdfError::InvalidPdf(format!(
                    "Redaction cannot verify page {page_index}: /Annots is not an array"
                ))
            })?;
            let mut kept = Vec::with_capacity(items.len());
            for item in items {
                let annot = reader.resolve(pdf_slice, item).ok_or_else(|| {
                    PdfError::InvalidPdf(format!(
                        "Redaction cannot verify page {page_index}: annotation is unresolvable"
                    ))
                })?;
                if matches!(annot, CosValue::Null) {
                    continue;
                }
                let annot_dict = annot.as_dict().ok_or_else(|| {
                    PdfError::InvalidPdf(format!(
                        "Redaction cannot verify page {page_index}: annotation is not a dictionary"
                    ))
                })?;
                let bounds = annotation_visual_bounds(
                    reader,
                    pdf_slice,
                    annot_dict,
                    resolved.crop_box,
                    resolved.rotate_deg,
                )?
                .ok_or_else(|| {
                    PdfError::InvalidPdf(format!(
                        "Redaction cannot verify page {page_index}: annotation has no usable /Rect"
                    ))
                })?;
                if rects.iter().any(|redaction| {
                    bounds.intersects_with_min_overlap(*redaction, MIN_REDACTION_ANNOT_OVERLAP_PT)
                }) {
                    if let CosValue::Ref(obj_num, _) = item {
                        excluded_objects.insert(*obj_num);
                    }
                } else {
                    kept.push(item.clone());
                }
            }
            annot_overrides.insert(page_index, kept);
        }

        let is_redacting = !redaction_rects.is_empty();
        let mut catalog_dict: BTreeMap<String, CosValue> = BTreeMap::new();
        catalog_dict.insert("Type".to_string(), CosValue::Name("Catalog".into()));
        catalog_dict.insert("Pages".to_string(), CosValue::Ref(2, 0));
        if let Some(catalog) = reader
            .trailer()
            .get("Root")
            .and_then(|root| reader.resolve(pdf_slice, root))
            .and_then(|v| v.into_dict())
        {
            for (key, value) in &catalog {
                if matches!(key.as_str(), "Type" | "Pages") {
                    continue;
                }
                if is_redacting
                    && matches!(
                        key.as_str(),
                        "StructTreeRoot"
                            | "MarkInfo"
                            | "Metadata"
                            | "Outlines"
                            | "Names"
                            | "PieceInfo"
                            | "Threads"
                            | "PageLabels"
                            | "Dests"
                            | "SpiderInfo"
                            | "Collection"
                            | "AF"
                            | "OpenAction"
                            | "AA"
                    )
                {
                    continue;
                }
                let remapped = if key == "AcroForm" && is_redacting {
                    let mut writer = AcroFormWriter {
                        excluded_objects: &mut excluded_objects,
                        obj_remap: &mut obj_remap,
                        next_obj_num: &mut next_obj_num,
                        xref_offsets: &mut xref_offsets,
                        out: &mut out,
                    };
                    filter_acroform(
                        value,
                        reader,
                        pdf_slice,
                        &page_obj_to_index,
                        redaction_rects,
                        &mut writer,
                    )?
                } else {
                    remap_and_copy_value_with_exclusions(
                        value,
                        reader,
                        pdf_slice,
                        &mut obj_remap,
                        &mut next_obj_num,
                        &mut xref_offsets,
                        &mut out,
                        &excluded_objects,
                        is_redacting,
                    )
                };
                catalog_dict.insert(key.clone(), remapped);
            }
        }

        xref_offsets.insert(1, out.len());
        out.extend_from_slice(b"1 0 obj\n");
        write_cos_value(&CosValue::Dict(catalog_dict), &mut out);
        out.extend_from_slice(b"\nendobj\n");

        xref_offsets.insert(2, out.len());
        out.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [");
        for (idx, p_obj) in page_obj_nums.iter().enumerate() {
            if idx > 0 {
                out.push(b' ');
            }
            let _ = write!(out, "{p_obj} 0 R");
        }
        let _ = write!(out, "] /Count {page_count} >>\nendobj\n");

        let mut shared_subset_fonts = SharedSubsetFontPool::default();
        for page_index in 0..page_count {
            if let Some(scene) = scenes.get(&page_index).filter(|scene| {
                scene.has_effective_mutations()
                    || (force_splice_promoted && !scene.promoted_node_ids.is_empty())
            }) {
                shared_subset_fonts.collect_scene(scene, force_splice_promoted, layouts);
            }
        }
        shared_subset_fonts.emit_all(
            compression,
            &mut next_obj_num,
            &mut out,
            |num, off| {
                xref_offsets.insert(num, off);
            },
            subset_font_cache.as_deref_mut(),
        )?;

        for (page_index, &page_obj) in page_obj_nums.iter().enumerate() {
            let resolved = reader.page(pdf_slice, page_index)?;
            let orig_page = (resolved.obj_num > 0)
                .then(|| reader.read_object(pdf_slice, resolved.obj_num))
                .flatten();
            let orig_dict = orig_page.as_ref().and_then(|obj| obj.as_dict());
            let dirty_scene = scenes.get(&page_index).filter(|scene| {
                scene.has_effective_mutations()
                    || (force_splice_promoted && !scene.promoted_node_ids.is_empty())
            });

            let (contents_value, remapped_resources) = if let Some(scene) = dirty_scene {
                let raw_content =
                    raw_source.get_or_read(page_index, reader, pdf_slice, resolved)?;
                let mut resources = resolved.resources.clone();
                let mut compiler_offsets: Vec<(u32, usize)> = Vec::new();
                let page_has_redactions = redaction_rects
                    .get(&page_index)
                    .is_some_and(|rects| !rects.is_empty());
                let (spliced_stream, _) = FormCompiler {
                    reader,
                    pdf: pdf_slice,
                    scene,
                    layouts,
                    force_splice_promoted,
                    underlay: false,
                    prune_unreferenced_xobjects: page_has_redactions,
                    strip_redaction_keys: is_redacting,
                    scrub_marked_content_text: page_has_redactions,
                    compression,
                    next: &mut next_obj_num,
                    offsets: &mut compiler_offsets,
                    base_offset: 0,
                    header_offset: 0,
                    out: &mut out,
                    obj_remap: Some(&mut obj_remap),
                    xref_offsets: Some(&mut xref_offsets),
                    excluded_objects: &excluded_objects,
                    subset_font_cache: subset_font_cache.as_deref_mut(),
                    shared_subset_fonts: Some(&shared_subset_fonts),
                    top_level_resources_pre_remapped: false,
                    original_top_level_resources: None,
                }
                .rewrite(
                    &scene.root,
                    &raw_content,
                    &mut resources,
                    resolved.crop_box,
                    resolved.rotate_deg,
                    false,
                )?;
                for (obj_num, offset) in compiler_offsets {
                    xref_offsets.insert(obj_num, offset);
                }

                let stream_obj = next_obj_num;
                next_obj_num += 1;
                xref_offsets.insert(stream_obj, out.len());
                write_stream_object(&mut out, stream_obj, &spliced_stream, "", compression)?;

                (
                    Some(CosValue::Ref(stream_obj, 0)),
                    CosValue::Dict(resources),
                )
            } else {
                let remapped_contents = orig_dict.and_then(|d| d.get("Contents")).map(|contents| {
                    remap_and_copy_value_with_exclusions(
                        contents,
                        reader,
                        pdf_slice,
                        &mut obj_remap,
                        &mut next_obj_num,
                        &mut xref_offsets,
                        &mut out,
                        &excluded_objects,
                        is_redacting,
                    )
                });
                let remapped_res = remap_and_copy_value_with_exclusions(
                    &CosValue::Dict(resolved.resources.clone()),
                    reader,
                    pdf_slice,
                    &mut obj_remap,
                    &mut next_obj_num,
                    &mut xref_offsets,
                    &mut out,
                    &excluded_objects,
                    is_redacting,
                );
                (remapped_contents, remapped_res)
            };

            let mut page_dict = BTreeMap::new();
            page_dict.insert("Type".to_string(), CosValue::Name("Page".to_string()));
            page_dict.insert("Parent".to_string(), CosValue::Ref(2, 0));
            page_dict.insert(
                "MediaBox".to_string(),
                CosValue::Array(
                    resolved
                        .media_box
                        .iter()
                        .map(|&v| CosValue::Real(v as f64))
                        .collect(),
                ),
            );
            page_dict.insert(
                "CropBox".to_string(),
                CosValue::Array(
                    resolved
                        .crop_box
                        .iter()
                        .map(|&v| CosValue::Real(v as f64))
                        .collect(),
                ),
            );
            if resolved.rotate_deg != 0 {
                page_dict.insert(
                    "Rotate".to_string(),
                    CosValue::Int(resolved.rotate_deg as i64),
                );
            }
            page_dict.insert("Resources".to_string(), remapped_resources);
            if let Some(contents) = contents_value {
                page_dict.insert("Contents".to_string(), contents);
            }
            let redacted_page = redaction_rects.contains_key(&page_index);
            if let Some(orig_dict) = orig_dict {
                if let Some(kept_annots) = annot_overrides.get(&page_index) {
                    if !kept_annots.is_empty() {
                        let remapped = remap_and_copy_value_with_exclusions(
                            &CosValue::Array(kept_annots.clone()),
                            reader,
                            pdf_slice,
                            &mut obj_remap,
                            &mut next_obj_num,
                            &mut xref_offsets,
                            &mut out,
                            &excluded_objects,
                            is_redacting,
                        );
                        page_dict.insert("Annots".to_string(), remapped);
                    }
                } else if let Some(annots) = orig_dict.get("Annots") {
                    let remapped = remap_and_copy_value_with_exclusions(
                        annots,
                        reader,
                        pdf_slice,
                        &mut obj_remap,
                        &mut next_obj_num,
                        &mut xref_offsets,
                        &mut out,
                        &excluded_objects,
                        is_redacting,
                    );
                    page_dict.insert("Annots".to_string(), remapped);
                }
                for (key, val) in orig_dict {
                    if matches!(
                        key.as_str(),
                        "Type"
                            | "Parent"
                            | "MediaBox"
                            | "CropBox"
                            | "Rotate"
                            | "Resources"
                            | "Contents"
                            | "Annots"
                    ) {
                        continue;
                    }
                    // When redacting, strip structure/article-bead links, associated files, and
                    // additional actions on all pages so no page retains dangling references or
                    // unredacted embedded file/action payloads.
                    if is_redacting && matches!(key.as_str(), "StructParents" | "B" | "AF" | "AA") {
                        continue;
                    }
                    // A redacted page must not retain a thumbnail, private application cache,
                    // or page-level XMP metadata that could still depict or describe removed data.
                    if redacted_page && matches!(key.as_str(), "Thumb" | "PieceInfo" | "Metadata") {
                        continue;
                    }
                    let remapped = remap_and_copy_value_with_exclusions(
                        val,
                        reader,
                        pdf_slice,
                        &mut obj_remap,
                        &mut next_obj_num,
                        &mut xref_offsets,
                        &mut out,
                        &excluded_objects,
                        is_redacting,
                    );
                    page_dict.insert(key.clone(), remapped);
                }
            }

            // Copying page keys may append newly cloned objects, so record the page object's
            // final offset only once all of its remapping work is complete.
            xref_offsets.insert(page_obj, out.len());
            let _ = writeln!(out, "{page_obj} 0 obj");
            write_cos_value(&CosValue::Dict(page_dict), &mut out);
            out.extend_from_slice(b"\nendobj\n");
        }

        let mut trailer_dict: BTreeMap<String, CosValue> = BTreeMap::new();
        for (key, value) in reader.trailer() {
            match key.as_str() {
                "Root" | "Size" | "Prev" | "XRefStm" | "Type" | "W" | "Index" | "Length"
                | "Filter" | "DecodeParms" | "Encrypt" => {}
                "Info" if is_redacting => {}
                _ => {
                    let remapped = remap_and_copy_value_with_exclusions(
                        value,
                        reader,
                        pdf_slice,
                        &mut obj_remap,
                        &mut next_obj_num,
                        &mut xref_offsets,
                        &mut out,
                        &excluded_objects,
                        is_redacting,
                    );
                    trailer_dict.insert(key.clone(), remapped);
                }
            }
        }
        trailer_dict.insert("Size".to_string(), CosValue::Int(next_obj_num as i64));
        trailer_dict.insert("Root".to_string(), CosValue::Ref(1, 0));

        let xref_offset = out.len();
        let _ = write!(out, "xref\n0 {next_obj_num}\n0000000000 65535 f \n");
        for obj_num in 1..next_obj_num {
            if let Some(&off) = xref_offsets.get(&obj_num) {
                let _ = writeln!(out, "{off:010} 00000 n ");
            } else {
                out.extend_from_slice(b"0000000000 65535 f \n");
            }
        }
        out.extend_from_slice(b"trailer\n");
        write_cos_value(&CosValue::Dict(trailer_dict), &mut out);
        let _ = write!(out, "\nstartxref\n{xref_offset}\n%%EOF\n");
        Ok(out)
    }

    fn compile_incremental(
        reader: &PdfDocumentReader,
        original_bytes: &[u8],
        dirty_pages: &[(&usize, &Arc<PageScene>)],
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
        options: CompileOptions,
        raw_source: &mut RawContentSource<'_>,
        subset_font_cache: Option<&mut SubsetFontCache>,
    ) -> PdfResult<Vec<u8>> {
        let delta = Self::compile_incremental_delta(
            reader,
            original_bytes,
            dirty_pages,
            layouts,
            options,
            raw_source,
            subset_font_cache,
        )?;
        let mut out = Vec::with_capacity(original_bytes.len() + delta.len());
        out.extend_from_slice(original_bytes);
        out.extend_from_slice(&delta);
        Ok(out)
    }

    /// Emits only the append-only incremental update tail (without allocating or copying
    /// `original_bytes`), computing all `xref` offsets from `original_bytes.len()`.
    fn compile_incremental_delta(
        reader: &PdfDocumentReader,
        original_bytes: &[u8],
        dirty_pages: &[(&usize, &Arc<PageScene>)],
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
        options: CompileOptions,
        raw_source: &mut RawContentSource<'_>,
        mut subset_font_cache: Option<&mut SubsetFontCache>,
    ) -> PdfResult<Vec<u8>> {
        let CompileOptions {
            force_splice_promoted,
            compression,
            ..
        } = options;
        let pdf_slice = reader.pdf_slice(original_bytes);
        let header_offset = reader.header_offset();
        let base_offset = original_bytes.len();
        let prev_startxref = find_last_startxref(pdf_slice).ok_or_else(|| {
            PdfError::InvalidPdf("Cannot locate startxref for incremental save".to_string())
        })?;

        let trailer_size = reader
            .trailer()
            .get("Size")
            .and_then(|v| v.as_int())
            .and_then(|n| u32::try_from(n).ok());
        let min_next_from_xref = reader
            .max_xref_obj_num()
            .map(|max_obj| max_obj.saturating_add(1));
        let mut next_obj_num = match (trailer_size, min_next_from_xref) {
            (Some(size), Some(from_xref)) => size.max(from_xref),
            (Some(size), None) => size,
            (None, Some(from_xref)) => from_xref,
            (None, None) => 1000,
        }
        .max(1);

        let mut delta = Vec::with_capacity(8192);
        if !original_bytes.ends_with(b"\n") {
            delta.push(b'\n');
        }

        let mut xref_entries: Vec<(u32, usize)> = Vec::new();
        let empty_exclusions = HashSet::new();
        let mut shared_subset_fonts = SharedSubsetFontPool::default();
        for &(_, scene) in dirty_pages {
            shared_subset_fonts.collect_scene(scene, force_splice_promoted, layouts);
        }
        shared_subset_fonts.emit_all(
            compression,
            &mut next_obj_num,
            &mut delta,
            |num, off| {
                xref_entries.push((num, (base_offset + off).saturating_sub(header_offset)));
            },
            subset_font_cache.as_deref_mut(),
        )?;

        let mut inline_parent_updates: BTreeMap<u32, Vec<(usize, CosValue)>> = BTreeMap::new();
        for (&page_index, scene) in dirty_pages {
            let resolved = reader.page(pdf_slice, page_index)?;
            let raw_content = raw_source.get_or_read(page_index, reader, pdf_slice, resolved)?;
            let mut resources = resolved.resources.clone();
            let (spliced_stream, _) = FormCompiler {
                reader,
                pdf: pdf_slice,
                scene,
                layouts,
                force_splice_promoted,
                underlay: false,
                prune_unreferenced_xobjects: false,
                strip_redaction_keys: false,
                scrub_marked_content_text: false,
                compression,
                next: &mut next_obj_num,
                offsets: &mut xref_entries,
                base_offset,
                header_offset,
                out: &mut delta,
                obj_remap: None,
                xref_offsets: None,
                excluded_objects: &empty_exclusions,
                subset_font_cache: subset_font_cache.as_deref_mut(),
                shared_subset_fonts: Some(&shared_subset_fonts),
                top_level_resources_pre_remapped: false,
                original_top_level_resources: None,
            }
            .rewrite(
                &scene.root,
                &raw_content,
                &mut resources,
                resolved.crop_box,
                resolved.rotate_deg,
                false,
            )?;

            // 1. Emit new content stream object (adaptive compression policy for incremental saves)
            let stream_obj_num = next_obj_num;
            next_obj_num += 1;
            let stream_offset = (base_offset + delta.len()).saturating_sub(header_offset);
            xref_entries.push((stream_obj_num, stream_offset));
            let page_compression = options.page_stream_compression(spliced_stream.len());
            write_stream_object(
                &mut delta,
                stream_obj_num,
                &spliced_stream,
                "",
                page_compression,
            )?;

            // 2. Re-emit updated page dictionary pointing `/Contents` at the new stream object.
            // For inline page dicts stored directly inside `/Pages /Kids`, promote the updated
            // page dictionary to a new indirect object and queue an update to its parent `/Pages`.
            if resolved.obj_num > 0 {
                if let Some(CosValue::Dict(mut page_dict)) =
                    reader.read_object(pdf_slice, resolved.obj_num)
                {
                    page_dict.insert("Contents".to_string(), CosValue::Ref(stream_obj_num, 0));
                    if resources != resolved.resources {
                        page_dict.insert("Resources".into(), CosValue::Dict(resources));
                    }
                    let page_offset = (base_offset + delta.len()).saturating_sub(header_offset);
                    xref_entries.push((resolved.obj_num, page_offset));
                    let _ = writeln!(delta, "{} 0 obj", resolved.obj_num);
                    write_cos_value(&CosValue::Dict(page_dict), &mut delta);
                    delta.extend_from_slice(b"\nendobj\n");
                }
            } else if resolved.parent_obj_num > 0 {
                if let Some(kid_index) = resolved.inline_kid_index {
                    if let Some(mut page_dict) = reader.read_page_dict(pdf_slice, resolved) {
                        page_dict.insert("Contents".to_string(), CosValue::Ref(stream_obj_num, 0));
                        if resources != resolved.resources {
                            page_dict.insert("Resources".into(), CosValue::Dict(resources));
                        }
                        let new_page_obj_num = next_obj_num;
                        next_obj_num += 1;
                        let page_offset = (base_offset + delta.len()).saturating_sub(header_offset);
                        xref_entries.push((new_page_obj_num, page_offset));
                        let _ = writeln!(delta, "{new_page_obj_num} 0 obj");
                        write_cos_value(&CosValue::Dict(page_dict), &mut delta);
                        delta.extend_from_slice(b"\nendobj\n");
                        inline_parent_updates
                            .entry(resolved.parent_obj_num)
                            .or_default()
                            .push((kid_index, CosValue::Ref(new_page_obj_num, 0)));
                    }
                }
            }
        }

        for (parent_obj_num, updates) in inline_parent_updates {
            if let Some(CosValue::Dict(mut parent_dict)) =
                reader.read_object(pdf_slice, parent_obj_num)
            {
                if let Some(mut kids) = parent_dict
                    .get("Kids")
                    .and_then(|v| reader.resolve(pdf_slice, v))
                    .and_then(|v| v.as_array().map(|a| a.to_vec()))
                {
                    for (kid_index, new_ref) in updates {
                        if let Some(slot) = kids.get_mut(kid_index) {
                            *slot = new_ref;
                        }
                    }
                    parent_dict.insert("Kids".to_string(), CosValue::Array(kids));
                    let parent_offset = (base_offset + delta.len()).saturating_sub(header_offset);
                    xref_entries.push((parent_obj_num, parent_offset));
                    let _ = writeln!(delta, "{parent_obj_num} 0 obj");
                    write_cos_value(&CosValue::Dict(parent_dict), &mut delta);
                    delta.extend_from_slice(b"\nendobj\n");
                }
            }
        }

        if reader.uses_xref_stream() {
            // PDF 1.5+ Cross-Reference Stream incremental update (required by PDFium/Acrobat when
            // the original document uses /Type /XRef instead of a classic xref table).
            let xref_obj_num = next_obj_num;
            next_obj_num += 1;
            let xref_stream_offset = (base_offset + delta.len()).saturating_sub(header_offset);
            xref_entries.push((xref_obj_num, xref_stream_offset));
            xref_entries.sort_by_key(|(obj, _)| *obj);

            let mut index_arr: Vec<CosValue> = Vec::with_capacity(xref_entries.len() * 2);
            let mut stream_data: Vec<u8> = Vec::with_capacity(xref_entries.len() * 6);
            for &(obj_num, offset) in &xref_entries {
                index_arr.push(CosValue::Int(obj_num as i64));
                index_arr.push(CosValue::Int(1));
                stream_data.push(1u8); // Type 1: uncompressed in-use object
                stream_data.extend_from_slice(&(offset as u32).to_be_bytes());
                stream_data.push(0u8); // Generation 0
            }

            let mut xref_dict = BTreeMap::new();
            xref_dict.insert("Type".to_string(), CosValue::Name("XRef".to_string()));
            xref_dict.insert("Size".to_string(), CosValue::Int(next_obj_num as i64));
            xref_dict.insert("Prev".to_string(), CosValue::Int(prev_startxref as i64));
            xref_dict.insert("Index".to_string(), CosValue::Array(index_arr));
            xref_dict.insert(
                "W".to_string(),
                CosValue::Array(vec![CosValue::Int(1), CosValue::Int(4), CosValue::Int(1)]),
            );
            xref_dict.insert(
                "Length".to_string(),
                CosValue::Int(stream_data.len() as i64),
            );
            for key in ["Root", "Info", "ID"] {
                if let Some(v) = reader.trailer().get(key) {
                    xref_dict.insert(key.to_string(), v.clone());
                }
            }

            let _ = writeln!(delta, "{xref_obj_num} 0 obj");
            write_cos_value(&CosValue::Dict(xref_dict), &mut delta);
            delta.extend_from_slice(b"\nstream\n");
            delta.extend_from_slice(&stream_data);
            let _ = write!(
                delta,
                "\nendstream\nendobj\nstartxref\n{xref_stream_offset}\n%%EOF\n"
            );
        } else {
            // Classic PDF 1.4 incremental `xref` subsections + trailer chaining `/Prev`
            xref_entries.sort_by_key(|(obj, _)| *obj);
            let new_xref_offset = (base_offset + delta.len()).saturating_sub(header_offset);
            delta.extend_from_slice(b"xref\n");
            for (obj_num, offset) in &xref_entries {
                let _ = write!(delta, "{obj_num} 1\n{offset:010} 00000 n \n");
            }

            let mut trailer_dict = reader.trailer().clone();
            trailer_dict.insert("Size".to_string(), CosValue::Int(next_obj_num as i64));
            trailer_dict.insert("Prev".to_string(), CosValue::Int(prev_startxref as i64));
            trailer_dict.remove("XRefStm");
            trailer_dict.remove("Type");
            trailer_dict.remove("W");
            trailer_dict.remove("Index");
            trailer_dict.remove("Length");
            trailer_dict.remove("Filter");
            trailer_dict.remove("DecodeParms");
            delta.extend_from_slice(b"trailer\n");
            write_cos_value(&CosValue::Dict(trailer_dict), &mut delta);
            let _ = write!(delta, "\nstartxref\n{new_xref_offset}\n%%EOF\n");
        }

        Ok(delta)
    }

    /// Rebuilds the page's content stream by copying untouched `raw_content` byte-for-byte
    /// and splicing ONLY effectively mutated show-op spans, deleted spans, and added vector paths.
    ///
    /// - If `!scene.has_effective_mutations()`, returns `raw_content.to_vec()` unchanged (No-Op Identity).
    /// - For mutated `TextFrameNode`s inside shared `BT..ET` blocks, closes `ET`, emits the isolated
    ///   replacement inside `q ... Q` (cancelling enclosing non-identity CTM), reopens `BT`, restores
    ///   exact `text_state_after`, and emits an explicit absolute `Tm` to lock all untouched siblings.
    #[allow(clippy::too_many_arguments)]
    fn splice_stream(
        scene: &PageScene,
        crop_box: [f32; 4],
        rotate_deg: i32,
        raw_content: &[u8],
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
        force_splice_promoted: bool,
        calls: &[((usize, usize), String)],
        ext_gstates: &mut ExtGStateRegistry,
    ) -> Vec<u8> {
        if calls.is_empty()
            && !scene.has_effective_mutations()
            && !(force_splice_promoted && !scene.promoted_node_ids.is_empty())
        {
            return raw_content.to_vec();
        }

        let mut edits: Vec<StreamEdit<'_>> = Vec::new();
        let mut appended_vectors: Vec<&VectorPathNode> = Vec::new();
        let mut appended_texts: Vec<&TextFrameNode> = Vec::new();

        {
            let mut acc = StreamEditAccumulator {
                edits: &mut edits,
                appended_vectors: &mut appended_vectors,
                appended_texts: &mut appended_texts,
            };
            collect_stream_edits(
                &scene.root,
                scene,
                layouts,
                raw_content,
                force_splice_promoted,
                &mut acc,
            );
        }
        for removed in &scene.removed_spans {
            edits.push(StreamEdit::RemoveSpan { removed });
        }
        if !calls.is_empty() {
            let mut replace_image_by_span: HashMap<(usize, usize), usize> = HashMap::new();
            for (idx, edit) in edits.iter().enumerate() {
                if let StreamEdit::ReplaceImage { span, .. } = edit {
                    replace_image_by_span.insert(*span, idx);
                }
            }
            for (span, name) in calls {
                if let Some(&idx) = replace_image_by_span.get(span) {
                    if let StreamEdit::ReplaceImage { override_name, .. } = &mut edits[idx] {
                        *override_name = Some(name);
                    }
                } else {
                    edits.push(StreamEdit::FormCall { span: *span, name });
                }
            }
        }
        let mut deferred_inserts: Vec<StreamEdit<'_>> = Vec::new();
        let mut fallback_after_stream_graphics: Vec<Vec<u8>> = Vec::new();
        for edit in &edits {
            if let StreamEdit::ReplaceText { node, .. } = edit {
                if let Some(layout) = layouts.get(&node.id) {
                    let bt_span = node.op_spans.first().and_then(|op| op.bt_span);
                    let inv_ctm = (!is_identity_matrix(node.ctm_before))
                        .then(|| invert_matrix(node.ctm_before))
                        .flatten();
                    let enclosing_gs = bt_span.map(|_| {
                        if let Some(first_op) = node.op_spans.first() {
                            (
                                ((first_op.color_argb >> 24) & 0xFF) as u8,
                                ((first_op.stroke_color_argb >> 24) & 0xFF) as u8,
                                first_op.blend_mode,
                            )
                        } else {
                            let fill_alpha = node
                                .original_runs
                                .first()
                                .map(|r| ((r.color_argb >> 24) & 0xFF) as u8)
                                .unwrap_or(255);
                            let stroke_alpha = ((node.stroke_color_argb >> 24) & 0xFF) as u8;
                            (fill_alpha, stroke_alpha, node.blend_mode)
                        }
                    });
                    let hl = Self::emit_text_frame_highlights(
                        layout,
                        crop_box,
                        node.highlight_color_argb,
                        if bt_span.is_some() { inv_ctm } else { None },
                        enclosing_gs,
                        ext_gstates,
                    );
                    if !hl.is_empty() {
                        let mut bytes = Vec::with_capacity(hl.len() + 1);
                        bytes.push(b'\n');
                        bytes.extend_from_slice(&hl);
                        let offset = bt_span.map(|(bt_start, _)| bt_start).unwrap_or(0);
                        deferred_inserts.push(StreamEdit::InsertBytes {
                            offset,
                            order: 1,
                            bytes,
                        });
                    }
                    let dec = Self::emit_text_frame_decorations(
                        layout,
                        crop_box,
                        if bt_span.is_some() { inv_ctm } else { None },
                        enclosing_gs,
                        ext_gstates,
                    );
                    if !dec.is_empty() {
                        let mut bytes = Vec::with_capacity(dec.len() + 1);
                        bytes.push(b'\n');
                        bytes.extend_from_slice(&dec);
                        if let Some((_, et_end)) = bt_span {
                            deferred_inserts.push(StreamEdit::InsertBytes {
                                offset: et_end,
                                order: 0,
                                bytes,
                            });
                        } else {
                            fallback_after_stream_graphics.push(bytes);
                        }
                    }
                }
            }
        }
        edits.extend(deferred_inserts);

        edits.sort_by_key(|e| {
            let (s, end) = e.span();
            (s, e.priority(), e.insert_order(), end)
        });
        edits.dedup_by(|a, b| !a.is_insert() && !b.is_insert() && a.span() == b.span());

        let mut out = Vec::with_capacity(raw_content.len() + 1024);
        let mut cursor = 0usize;
        let mut idx = 0usize;

        while idx < edits.len() {
            let edit = &edits[idx];
            let (s, e) = edit.span();
            let is_insert = edit.is_insert();
            if s < cursor || (!is_insert && s >= e) || e > raw_content.len() {
                idx += 1;
                continue;
            }
            out.extend_from_slice(&raw_content[cursor..s]);

            match edit {
                StreamEdit::InsertBytes { bytes, .. } => {
                    out.extend_from_slice(bytes);
                }
                StreamEdit::FormCall { name, .. } => {
                    write_pdf_name(name, &mut out);
                    out.extend_from_slice(b" Do");
                }
                StreamEdit::ReplaceTextShow { bytes, .. } => {
                    out.extend_from_slice(bytes);
                }
                StreamEdit::ReplaceText { node, .. } => {
                    // Stay strictly inside the enclosing BT..ET (ISO 32000-1 Table 9 & §14.6.1):
                    // never emit ET/BT/q/Q/cm here so BDC..EMC and q..Q nesting remain intact.
                    out.push(b'\n');
                    let ctm_scale = node.ctm_before.a.hypot(node.ctm_before.b).max(1e-4);
                    let (
                        anchor_state,
                        anchor_lm,
                        anchor_tm,
                        anchor_direct,
                        anchor_fill_paint,
                        anchor_color_argb,
                        anchor_stroke_paint,
                        anchor_stroke_color_argb,
                        anchor_stroke_width_pt,
                        anchor_blend_mode,
                    ) = if let Some(first_op) = node.op_spans.first() {
                        (
                            first_op.text_state_after.as_ref(),
                            first_op.line_matrix_after,
                            first_op.text_matrix_after,
                            first_op.has_following_direct_show,
                            first_op.fill_paint.as_deref(),
                            first_op.color_argb,
                            first_op.stroke_paint.as_deref(),
                            first_op.stroke_color_argb,
                            first_op.stroke_width_pt,
                            first_op.blend_mode,
                        )
                    } else {
                        (
                            &node.text_state_after,
                            node.line_matrix_after,
                            node.text_matrix_after,
                            node.has_following_direct_show,
                            node.original_runs
                                .first()
                                .and_then(|r| r.graphics.as_ref())
                                .and_then(|g| g.fill_paint.as_ref()),
                            node.original_runs
                                .first()
                                .map(|r| r.color_argb)
                                .unwrap_or(0xFF00_0000),
                            node.original_runs
                                .first()
                                .and_then(|r| r.graphics.as_ref())
                                .and_then(|g| g.stroke_paint.as_ref()),
                            node.stroke_color_argb,
                            node.stroke_width_pt,
                            node.blend_mode,
                        )
                    };
                    let anchor_fill_alpha = ((anchor_color_argb >> 24) & 0xFF) as u8;
                    let anchor_stroke_alpha = ((anchor_stroke_color_argb >> 24) & 0xFF) as u8;

                    if let Some(layout) = layouts.get(&node.id) {
                        let inv_ctm = (!is_identity_matrix(node.ctm_before))
                            .then(|| invert_matrix(node.ctm_before))
                            .flatten();
                        Self::emit_text_frame_text_body(
                            layout,
                            crop_box,
                            inv_ctm,
                            ctm_scale,
                            Some(PaintRestore {
                                fill_paint: anchor_fill_paint,
                                fill_argb: anchor_color_argb,
                                stroke_paint: anchor_stroke_paint,
                                stroke_argb: anchor_stroke_color_argb,
                                stroke_width_local: (anchor_stroke_width_pt / ctm_scale).max(0.0),
                                fill_alpha: anchor_fill_alpha,
                                stroke_alpha: anchor_stroke_alpha,
                                blend_mode: anchor_blend_mode,
                            }),
                            ext_gstates,
                            &mut out,
                        );
                    } else {
                        // Transform-only mutation without reshaping: compose full affine
                        // translation + scale into Tm per TextOpSpan inside BT..ET, restore
                        // per-span PdfPaint color operators, and compensate quote leading.
                        let m_page = visual_affine_to_pdf_matrix(
                            node.original_bounds_pt.left,
                            node.original_bounds_pt.top,
                            node.transform.a,
                            node.transform.d,
                            node.transform.e,
                            node.transform.f + node.flow_dy_pt,
                            crop_box,
                            node.page_rotate_deg,
                        );
                        let inv_enclosing = invert_matrix(node.ctm_before);

                        if !node.op_spans.is_empty() {
                            let mut active_fill: Option<ActivePaint<'_>> = None;
                            let mut active_fill_cs: Option<&str> = None;
                            let mut active_stroke: Option<ActivePaint<'_>> = None;
                            let mut active_stroke_cs: Option<&str> = None;
                            let mut active_stroke_width: Option<f32> = None;
                            let initial_gs =
                                (anchor_fill_alpha, anchor_stroke_alpha, anchor_blend_mode);
                            let mut active_gs = initial_gs;

                            for op_span in node.op_spans.iter() {
                                let (os, oe) = op_span.span;
                                if os >= oe || oe > raw_content.len() {
                                    continue;
                                }
                                let tr = op_span.text_state_after.text_render_mode;
                                let desired_fill_alpha = ((op_span.color_argb >> 24) & 0xFF) as u8;
                                let desired_stroke_alpha = if tr == 1 || tr == 2 {
                                    ((op_span.stroke_color_argb >> 24) & 0xFF) as u8
                                } else {
                                    active_gs.1
                                };
                                let desired_gs =
                                    (desired_fill_alpha, desired_stroke_alpha, op_span.blend_mode);
                                if desired_gs != active_gs {
                                    let force_bm = active_gs.2 != desired_gs.2;
                                    let gs_name = ext_gstates.register(
                                        desired_gs.0,
                                        desired_gs.1,
                                        desired_gs.2,
                                        force_bm,
                                    );
                                    let _ = writeln!(out, "/{gs_name} gs");
                                    active_gs = desired_gs;
                                }
                                emit_paint_ref_if_changed(
                                    false,
                                    op_span.fill_paint.as_deref(),
                                    op_span.color_argb,
                                    &mut active_fill,
                                    &mut active_fill_cs,
                                    &mut out,
                                );
                                if tr == 1
                                    || tr == 2
                                    || op_span.stroke_paint.as_deref() != anchor_stroke_paint
                                {
                                    emit_paint_ref_if_changed(
                                        true,
                                        op_span.stroke_paint.as_deref(),
                                        op_span.stroke_color_argb,
                                        &mut active_stroke,
                                        &mut active_stroke_cs,
                                        &mut out,
                                    );
                                }
                                if tr == 1 || tr == 2 {
                                    let sw_local = (op_span.stroke_width_pt / ctm_scale).max(0.0);
                                    if active_stroke_width
                                        .map(|w| (w - sw_local).abs() > 1e-3)
                                        .unwrap_or(true)
                                    {
                                        out.extend_from_slice(
                                            format!("{sw_local:.4} w\n").as_bytes(),
                                        );
                                        active_stroke_width = Some(sw_local);
                                    }
                                }
                                let base_matrix = quote_compensated_matrix(
                                    op_span.show_op_kind,
                                    op_span.text_matrix_before,
                                    op_span.text_state_after.leading,
                                );
                                let local_xform = if let Some(inv) = inv_enclosing {
                                    op_span.ctm_before.concat(m_page).concat(inv)
                                } else {
                                    m_page
                                };
                                emit_restore_text_state(
                                    &op_span.text_state_after,
                                    base_matrix.concat(local_xform),
                                    &mut out,
                                );
                                out.extend_from_slice(&raw_content[os..oe]);
                                out.push(b'\n');
                            }

                            if active_gs != initial_gs {
                                let force_bm = active_gs.2 != initial_gs.2;
                                let gs_name = ext_gstates.register(
                                    initial_gs.0,
                                    initial_gs.1,
                                    initial_gs.2,
                                    force_bm,
                                );
                                let _ = writeln!(out, "/{gs_name} gs");
                            }

                            if active_fill.is_some() {
                                emit_paint_ref_if_changed(
                                    false,
                                    anchor_fill_paint,
                                    anchor_color_argb,
                                    &mut active_fill,
                                    &mut active_fill_cs,
                                    &mut out,
                                );
                            }
                            if active_stroke.is_some() {
                                emit_paint_ref_if_changed(
                                    true,
                                    anchor_stroke_paint,
                                    anchor_stroke_color_argb,
                                    &mut active_stroke,
                                    &mut active_stroke_cs,
                                    &mut out,
                                );
                            }
                            if let Some(active_sw) = active_stroke_width {
                                let orig_sw_local = (anchor_stroke_width_pt / ctm_scale).max(0.0);
                                if (active_sw - orig_sw_local).abs() > 1e-3 {
                                    out.extend_from_slice(
                                        format!("{orig_sw_local:.4} w\n").as_bytes(),
                                    );
                                }
                            }
                        } else {
                            let base_matrix = quote_compensated_matrix(
                                node.show_op_kind,
                                node.text_matrix_before,
                                node.text_state_after.leading,
                            );
                            let local_xform = if let Some(inv) = inv_enclosing {
                                node.ctm_before.concat(m_page).concat(inv)
                            } else {
                                m_page
                            };
                            emit_restore_text_state(
                                &node.text_state_after,
                                base_matrix.concat(local_xform),
                                &mut out,
                            );
                            out.extend_from_slice(&raw_content[s..e]);
                            out.push(b'\n');
                        }
                    }

                    // Restore both T_lm and T_m independently inside the enclosing BT..ET so
                    // direct show-ops AND subsequent Td/TD/T* siblings stay pixel-locked.
                    emit_restore_text_state_dual(
                        anchor_state,
                        anchor_lm,
                        anchor_tm,
                        anchor_direct,
                        &mut out,
                    );
                }
                StreamEdit::ShiftText { op_span, node } => {
                    // Coalesce contiguous ShiftText spans that share flow_dy_pt, page_rotate_deg,
                    // ctm_before, and uninterrupted BT..ET / BDC..EMC scope so the shift is applied
                    // once at run entry and restored at most once at run exit (elided before ET).
                    let run_entry_preserves_line_matrix = matches!(
                        op_span.show_op_kind,
                        crate::scene::ShowOpKind::Quote | crate::scene::ShowOpKind::DoubleQuote
                    ) || approx_eq_matrix(
                        op_span.line_matrix_after,
                        op_span.text_matrix_before,
                        1e-4,
                    );
                    let mut run_end_idx = idx;
                    let mut last_op = *op_span;
                    let mut last_end = e;
                    let mut scan = idx + 1;
                    while scan < edits.len() {
                        let candidate = &edits[scan];
                        let (ns, ne) = candidate.span();
                        let cand_is_insert = candidate.is_insert();
                        if ns < last_end || (!cand_is_insert && ns >= ne) || ne > raw_content.len()
                        {
                            scan += 1;
                            continue;
                        }
                        let StreamEdit::ShiftText {
                            op_span: next_op,
                            node: next_node,
                        } = candidate
                        else {
                            break;
                        };
                        if !approx_eq_f32(node.flow_dy_pt, next_node.flow_dy_pt, 1e-4)
                            || node.page_rotate_deg != next_node.page_rotate_deg
                            || !approx_eq_matrix(op_span.ctm_before, next_op.ctm_before, 1e-4)
                            || op_span.bt_span.is_none()
                            || op_span.bt_span != next_op.bt_span
                            || op_span.marked_content_depth != next_op.marked_content_depth
                        {
                            break;
                        }
                        if !run_entry_preserves_line_matrix
                            && matches!(
                                next_op.show_op_kind,
                                crate::scene::ShowOpKind::Quote
                                    | crate::scene::ShowOpKind::DoubleQuote
                            )
                        {
                            break;
                        }
                        if !can_coalesce_shift_text_gap(
                            &raw_content[last_end..ns],
                            run_entry_preserves_line_matrix,
                        ) {
                            break;
                        }
                        run_end_idx = scan;
                        last_op = next_op;
                        last_end = ne;
                        scan += 1;
                    }

                    let elide_restore =
                        should_elide_shift_text_restore(&edits, run_end_idx, last_end, raw_content);
                    if run_end_idx == idx && !elide_restore {
                        emit_shift_text_op(
                            op_span,
                            &raw_content[s..e],
                            crop_box,
                            node.page_rotate_deg,
                            node.flow_dy_pt,
                            &mut out,
                        );
                    } else {
                        let shifted_matrix = compute_shifted_text_matrix(
                            op_span,
                            crop_box,
                            node.page_rotate_deg,
                            node.flow_dy_pt,
                        );
                        out.push(b'\n');
                        emit_restore_text_state(
                            &op_span.text_state_after,
                            shifted_matrix,
                            &mut out,
                        );
                        out.extend_from_slice(&raw_content[s..last_end]);
                        if !elide_restore {
                            out.push(b'\n');
                            emit_restore_text_state_dual(
                                &last_op.text_state_after,
                                last_op.line_matrix_after,
                                last_op.text_matrix_after,
                                last_op.has_following_direct_show,
                                &mut out,
                            );
                        }
                    }
                    cursor = last_end;
                    idx = run_end_idx + 1;
                    continue;
                }
                StreamEdit::ShiftGraphic { span, node } => {
                    emit_transform_graphic_op(
                        node.ctm_for_graphic_span(*span),
                        &raw_content[s..e],
                        crop_box,
                        node.page_rotate_deg,
                        node.original_bounds_pt.left,
                        node.original_bounds_pt.top,
                        node.transform.a,
                        node.transform.d,
                        node.transform.e,
                        node.transform.f + node.flow_dy_pt,
                        &mut out,
                    );
                }
                StreamEdit::RemoveOwnedSpan { span } => {
                    // Strip secondary constituent show-op cleanly in place inside the enclosing
                    // BT..ET (without emitting ET/BT so BDC..EMC and q..Q nesting remain untouched),
                    // coalescing consecutive removed spans and eliding restores directly before ET.
                    if should_elide_removed_span_restore(
                        &edits,
                        idx,
                        e,
                        span.show_op_kind,
                        raw_content,
                    ) {
                        out.push(b' ');
                    } else {
                        out.push(b'\n');
                        emit_restore_text_state_dual(
                            &span.text_state_after,
                            span.line_matrix_after,
                            span.text_matrix_after,
                            span.has_following_direct_show,
                            &mut out,
                        );
                    }
                }
                StreamEdit::OmitSpan { .. } => {
                    out.push(b' ');
                }
                StreamEdit::RemoveSpan { removed } => {
                    if removed.is_text_show {
                        // Strip show-op bytes completely while re-anchoring both T_lm and T_m
                        // directly inside the enclosing BT..ET (never breaking BDC..EMC),
                        // coalescing consecutive removed spans and eliding restores directly before ET.
                        if should_elide_removed_span_restore(
                            &edits,
                            idx,
                            e,
                            removed.show_op_kind,
                            raw_content,
                        ) {
                            out.push(b' ');
                        } else {
                            out.push(b'\n');
                            emit_restore_text_state_dual(
                                &removed.text_state_after,
                                removed.line_matrix_after,
                                removed.text_matrix_after,
                                removed.has_following_direct_show,
                                &mut out,
                            );
                        }
                    } else {
                        out.push(b' ');
                    }
                }
                StreamEdit::ReplaceImage {
                    node,
                    override_name,
                    ..
                } => {
                    let op_bytes: Cow<'_, [u8]> = if let Some(name) = override_name {
                        let mut buf = Vec::with_capacity(name.len() + 5);
                        write_pdf_name(name, &mut buf);
                        buf.extend_from_slice(b" Do");
                        Cow::Owned(buf)
                    } else {
                        Cow::Borrowed(&raw_content[s..e])
                    };
                    if invert_matrix(node.ctm_before).is_none() {
                        out.extend_from_slice(&op_bytes);
                    } else {
                        emit_transform_graphic_op(
                            node.ctm_before,
                            &op_bytes,
                            crop_box,
                            rotate_deg,
                            node.original_bounds_pt.left,
                            node.original_bounds_pt.top,
                            node.transform.a,
                            node.transform.d,
                            node.transform.e,
                            node.transform.f,
                            &mut out,
                        );
                    }
                }
                StreamEdit::ReplaceVector { node, .. } => {
                    out.extend_from_slice(b"\nq\n");
                    if !is_identity_matrix(node.ctm_before) {
                        if let Some(inv) = invert_matrix(node.ctm_before) {
                            out.extend_from_slice(
                                format!(
                                    "{:.9} {:.9} {:.9} {:.9} {:.7} {:.7} cm\n",
                                    inv.a, inv.b, inv.c, inv.d, inv.e, inv.f
                                )
                                .as_bytes(),
                            );
                        }
                    }
                    out.extend_from_slice(&Self::emit_vector_path_operators_with_rotate(
                        node,
                        crop_box,
                        rotate_deg,
                        ext_gstates,
                    ));
                    out.extend_from_slice(b"Q\n");
                }
            }
            cursor = e;
            idx += 1;
        }

        if cursor < raw_content.len() {
            out.extend_from_slice(&raw_content[cursor..]);
        }

        let has_appended_tail = !fallback_after_stream_graphics.is_empty()
            || !appended_vectors.is_empty()
            || appended_texts.iter().any(|tf| layouts.contains_key(&tf.id));
        if !has_appended_tail {
            return out;
        }

        let spliced_body = out;
        let mut out = Vec::with_capacity(spliced_body.len() + 1024);
        wrap_spliced_body_in_q_envelope(&spliced_body, &mut out);

        for dec in fallback_after_stream_graphics {
            out.extend_from_slice(&dec);
        }

        // Emit any newly created text frames or clip-escaped edited frames outside enclosing q..Q clips
        for tf in appended_texts {
            if let Some(layout) = layouts.get(&tf.id) {
                out.extend_from_slice(b"\nq\n");
                out.extend_from_slice(&Self::emit_text_frame_inner_operators(
                    layout,
                    crop_box,
                    tf.highlight_color_argb,
                    ext_gstates,
                ));
                out.extend_from_slice(b"Q\n");
            }
        }
        for vp in appended_vectors {
            out.push(b'\n');
            out.extend_from_slice(&Self::emit_vector_path_operators_with_rotate(
                vp,
                crop_box,
                rotate_deg,
                ext_gstates,
            ));
        }

        out
    }

    #[allow(clippy::too_many_arguments)]
    fn emit_highlight_quads(
        out: &mut Vec<u8>,
        hl: u32,
        rects: impl IntoIterator<Item = (f32, f32, f32, f32)>,
        crop_box: [f32; 4],
        page_rotate_deg: i32,
        inv_ctm: Option<PdfMatrix>,
        enclosing_override: bool,
        enclosing_force_bm: bool,
        ext_gstates: &mut ExtGStateRegistry,
    ) {
        let fill_alpha = ((hl >> 24) & 0xFF) as u8;
        let r = ((hl >> 16) & 0xFF) as f32 / 255.0;
        let g = ((hl >> 8) & 0xFF) as f32 / 255.0;
        let b = (hl & 0xFF) as f32 / 255.0;
        let _ = writeln!(out, "/MattarHighlight << /Color {hl} >> BDC\nq");
        if let Some(inv) = inv_ctm {
            let _ = writeln!(
                out,
                "{:.9} {:.9} {:.9} {:.9} {:.7} {:.7} cm",
                inv.a, inv.b, inv.c, inv.d, inv.e, inv.f
            );
        }
        if fill_alpha < 255 || enclosing_override {
            let gs_name =
                ext_gstates.register(fill_alpha, 255, BlendMode::Normal, enclosing_force_bm);
            let _ = writeln!(out, "/{gs_name} gs");
        }
        let _ = writeln!(out, "{r:.4} {g:.4} {b:.4} rg");
        for (l, t, ri, bo) in rects {
            let (x0, y0) = visual_point_to_pdf(l, t, crop_box, page_rotate_deg);
            let (x1, y1) = visual_point_to_pdf(ri, t, crop_box, page_rotate_deg);
            let (x2, y2) = visual_point_to_pdf(ri, bo, crop_box, page_rotate_deg);
            let (x3, y3) = visual_point_to_pdf(l, bo, crop_box, page_rotate_deg);
            let _ = writeln!(
                out,
                "{x0:.3} {y0:.3} m {x1:.3} {y1:.3} l {x2:.3} {y2:.3} l {x3:.3} {y3:.3} l h f"
            );
        }
        out.extend_from_slice(b"Q\nEMC\n");
    }

    #[allow(clippy::too_many_arguments)]
    fn emit_text_frame_highlights(
        layout: &ShapedTextLayout,
        crop_box: [f32; 4],
        highlight_color_argb: Option<u32>,
        inv_ctm: Option<PdfMatrix>,
        enclosing_gs: Option<(u8, u8, BlendMode)>,
        ext_gstates: &mut ExtGStateRegistry,
    ) -> Vec<u8> {
        let mut out = Vec::new();
        let enclosing_override =
            enclosing_gs.is_some_and(|(ca, _, bm)| ca < 255 || bm != BlendMode::Normal);
        let enclosing_force_bm = enclosing_gs.is_some_and(|(_, _, bm)| bm != BlendMode::Normal);
        if !layout.highlight_rects.is_empty() {
            let mut color_groups: Vec<(u32, Vec<&crate::text::shaper::HighlightRect>)> = Vec::new();
            for band in layout.highlight_rects.iter() {
                if let Some((_, group)) =
                    color_groups.iter_mut().find(|(c, _)| *c == band.color_argb)
                {
                    group.push(band);
                } else {
                    color_groups.push((band.color_argb, vec![band]));
                }
            }
            for (hl, bands) in color_groups {
                Self::emit_highlight_quads(
                    &mut out,
                    hl,
                    bands
                        .into_iter()
                        .map(|band| (band.left, band.top, band.right, band.bottom)),
                    crop_box,
                    layout.page_rotate_deg,
                    inv_ctm,
                    enclosing_override,
                    enclosing_force_bm,
                    ext_gstates,
                );
            }
        } else if let Some(hl) = highlight_color_argb {
            if !layout.glyphs.is_empty() {
                let mut line_bands: BTreeMap<usize, crate::scene::PdfRect> = BTreeMap::new();
                for g in layout.glyphs.iter() {
                    line_bands
                        .entry(g.line_index)
                        .and_modify(|r| {
                            r.left = r.left.min(g.bounds_pt.left);
                            r.top = r.top.min(g.bounds_pt.top);
                            r.right = r.right.max(g.bounds_pt.right);
                            r.bottom = r.bottom.max(g.bounds_pt.bottom);
                        })
                        .or_insert(g.bounds_pt);
                }
                Self::emit_highlight_quads(
                    &mut out,
                    hl,
                    line_bands.values().map(|band| {
                        (
                            band.left - 1.5,
                            band.top - 0.5,
                            band.right + 1.5,
                            band.bottom + 1.0,
                        )
                    }),
                    crop_box,
                    layout.page_rotate_deg,
                    inv_ctm,
                    enclosing_override,
                    enclosing_force_bm,
                    ext_gstates,
                );
            }
        }
        out
    }

    fn emit_text_frame_decorations(
        layout: &ShapedTextLayout,
        crop_box: [f32; 4],
        inv_ctm: Option<PdfMatrix>,
        enclosing_gs: Option<(u8, u8, BlendMode)>,
        ext_gstates: &mut ExtGStateRegistry,
    ) -> Vec<u8> {
        let mut out = Vec::new();
        let enclosing_override =
            enclosing_gs.is_some_and(|(_, ca_s, bm)| ca_s < 255 || bm != BlendMode::Normal);
        let enclosing_force_bm = enclosing_gs.is_some_and(|(_, _, bm)| bm != BlendMode::Normal);
        for u in layout.underlines.iter() {
            let kind = if u.is_strikethrough {
                "StrikeOut"
            } else {
                "Underline"
            };
            let stroke_alpha = ((u.color_argb >> 24) & 0xFF) as u8;
            let r = ((u.color_argb >> 16) & 0xFF) as f32 / 255.0;
            let gr = ((u.color_argb >> 8) & 0xFF) as f32 / 255.0;
            let b = (u.color_argb & 0xFF) as f32 / 255.0;
            let (x0, y0) = visual_point_to_pdf(u.x0, u.y0, crop_box, layout.page_rotate_deg);
            let (x1, y1) = visual_point_to_pdf(u.x1, u.y1, crop_box, layout.page_rotate_deg);
            let _ = writeln!(out, "/MattarDecoration << /Kind /{kind} >> BDC\nq");
            if let Some(inv) = inv_ctm {
                let _ = writeln!(
                    out,
                    "{:.9} {:.9} {:.9} {:.9} {:.7} {:.7} cm",
                    inv.a, inv.b, inv.c, inv.d, inv.e, inv.f
                );
            }
            if stroke_alpha < 255 || enclosing_override {
                let gs_name =
                    ext_gstates.register(255, stroke_alpha, BlendMode::Normal, enclosing_force_bm);
                let _ = writeln!(out, "/{gs_name} gs");
            }
            let _ = writeln!(
                out,
                "{r:.4} {gr:.4} {b:.4} RG {:.3} w {:.3} {:.3} m {:.3} {:.3} l S\nQ\nEMC",
                u.stroke_width_pt, x0, y0, x1, y1
            );
        }
        out
    }

    #[allow(clippy::too_many_arguments)]
    fn emit_text_frame_text_body<'a>(
        layout: &'a ShapedTextLayout,
        crop_box: [f32; 4],
        inv_ctm: Option<PdfMatrix>,
        ctm_scale: f32,
        restore_paint: Option<PaintRestore<'a>>,
        ext_gstates: &mut ExtGStateRegistry,
        out: &mut Vec<u8>,
    ) {
        let lin = layout.pdf_text_linear;
        let dir_len = lin.a.hypot(lin.b).max(1e-4);
        let dir_x = lin.a / dir_len;
        let dir_y = lin.b / dir_len;

        let tl_emit = if layout.leading_pt > 1.0 {
            layout.leading_pt
        } else {
            0.0
        };
        let _ = write!(out, "0 Tw\n{tl_emit:.4} TL\n0 Ts\n");

        let initial_gs = match &restore_paint {
            Some(r) => (r.fill_alpha, r.stroke_alpha, r.blend_mode),
            None => (255, 255, BlendMode::Normal),
        };
        let mut active_gs = initial_gs;
        let mut active_font: Option<(&str, f32)> = None;
        let mut active_fill: Option<ActivePaint<'a>> = None;
        let mut active_fill_cs: Option<&'a str> = None;
        let mut active_stroke: Option<ActivePaint<'a>> = None;
        let mut active_stroke_cs: Option<&'a str> = None;
        let mut active_stroke_width: Option<f32> = None;
        let mut active_render_mode: Option<u8> = None;
        let mut active_char_spacing: Option<f32> = None;
        let mut active_horiz_scale: Option<f32> = None;

        // Filter to concrete showable glyphs (ligature continuation slots have empty `encoded_bytes`)
        let emit_glyphs: Vec<&crate::text::shaper::ShapedGlyph> = layout
            .glyphs
            .iter()
            .filter(|g| !g.encoded_bytes.is_empty())
            .collect();

        let mut i = 0usize;
        while i < emit_glyphs.len() {
            let first = emit_glyphs[i];
            let render_mode = first.render_mode.min(3);
            let horiz_scale_pct = first.horiz_scale_pct.max(5.0);
            let horiz_scale = horiz_scale_pct / 100.0;
            let tc = first.char_spacing_pt / horiz_scale;
            if active_horiz_scale != Some(horiz_scale_pct) {
                let _ = writeln!(out, "{horiz_scale_pct:.4} Tz");
                active_horiz_scale = Some(horiz_scale_pct);
            }

            if active_char_spacing
                .map(|c| (c - tc).abs() > 1e-4)
                .unwrap_or(true)
            {
                let _ = writeln!(out, "{tc:.4} Tc");
                active_char_spacing = Some(tc);
            }
            if active_render_mode != Some(render_mode) {
                let _ = writeln!(out, "{render_mode} Tr");
                active_render_mode = Some(render_mode);
            }
            let desired_fill_alpha = ((first.color_argb >> 24) & 0xFF) as u8;
            let desired_stroke_alpha = if render_mode == 1 || render_mode == 2 {
                ((first.stroke_color_argb >> 24) & 0xFF) as u8
            } else {
                active_gs.1
            };
            let desired_gs = (desired_fill_alpha, desired_stroke_alpha, first.blend_mode);
            if desired_gs != active_gs {
                let force_bm = active_gs.2 != desired_gs.2;
                let gs_name =
                    ext_gstates.register(desired_gs.0, desired_gs.1, desired_gs.2, force_bm);
                let _ = writeln!(out, "/{gs_name} gs");
                active_gs = desired_gs;
            }
            emit_paint_if_changed(
                false,
                &first.fill_paint,
                first.color_argb,
                &mut active_fill,
                &mut active_fill_cs,
                out,
            );
            if render_mode == 1 || render_mode == 2 {
                emit_paint_if_changed(
                    true,
                    &first.stroke_paint,
                    first.stroke_color_argb,
                    &mut active_stroke,
                    &mut active_stroke_cs,
                    out,
                );
                let sw = (first.stroke_width_pt / ctm_scale.max(1e-4)).max(0.0);
                if active_stroke_width
                    .map(|w| (w - sw).abs() > 1e-3)
                    .unwrap_or(true)
                {
                    let _ = writeln!(out, "{sw:.4} w");
                    active_stroke_width = Some(sw);
                }
            }
            if active_font
                .map(|(fk, fs)| {
                    fk != first.font_key.as_ref() || (fs - first.font_size_pt).abs() > 1e-3
                })
                .unwrap_or(true)
            {
                write_pdf_name(
                    crate::text::font::strip_form_font_prefix(&first.font_key),
                    out,
                );
                let _ = writeln!(out, " {:.8} Tf", first.font_size_pt);
                active_font = Some((first.font_key.as_ref(), first.font_size_pt));
            }

            let (run_pdf_x, run_pdf_y) = visual_point_to_pdf(
                first.x_pt,
                first.baseline_pt,
                crop_box,
                layout.page_rotate_deg,
            );
            let tm_page = PdfMatrix {
                a: lin.a,
                b: lin.b,
                c: lin.c,
                d: lin.d,
                e: run_pdf_x,
                f: run_pdf_y,
            };
            let tm_emit = if let Some(inv) = inv_ctm {
                tm_page.concat(inv)
            } else {
                tm_page
            };
            let _ = write!(
                out,
                "{:.9} {:.9} {:.9} {:.9} {:.7} {:.7} Tm\n[",
                tm_emit.a, tm_emit.b, tm_emit.c, tm_emit.d, tm_emit.e, tm_emit.f
            );

            // Track PDFium's exact baseline cursor in PDF user points so rounding error never drifts
            let mut pdfium_along = 0.0f32;
            let mut hex_open = false;
            let denom = (first.font_size_pt * horiz_scale).max(1e-4);

            let run_start = i;
            while i < emit_glyphs.len() {
                let g = emit_glyphs[i];
                let same_style = g.line_index == first.line_index
                    && g.font_key == first.font_key
                    && approx_eq_f32(g.font_size_pt, first.font_size_pt, 1e-3)
                    && approx_eq_f32(g.char_spacing_pt, first.char_spacing_pt, 1e-3)
                    && g.horiz_scale_pct == first.horiz_scale_pct
                    && g.color_argb == first.color_argb
                    && g.fill_paint == first.fill_paint
                    && g.blend_mode == first.blend_mode
                    && g.render_mode.min(3) == render_mode
                    && (render_mode == 0
                        || (g.stroke_color_argb == first.stroke_color_argb
                            && g.stroke_paint == first.stroke_paint
                            && approx_eq_f32(g.stroke_width_pt, first.stroke_width_pt, 1e-3)));
                if !same_style && i > run_start {
                    break;
                }

                let (gx_pdf, gy_pdf) =
                    visual_point_to_pdf(g.x_pt, g.baseline_pt, crop_box, layout.page_rotate_deg);
                let dx = gx_pdf - run_pdf_x;
                let dy = gy_pdf - run_pdf_y;
                let perp = (dx * (-dir_y) + dy * dir_x).abs();
                if perp > 0.08 && i > run_start {
                    // Vertical offset (e.g., GPOS mark or baseline shift): start a new Tm
                    break;
                }

                let actual_along = dx * dir_x + dy * dir_y;
                let delta_pt = actual_along - pdfium_along;
                let tj_adjust = -(delta_pt * 1000.0) / denom;
                if tj_adjust.abs() >= 0.5 {
                    let tj_rounded = (tj_adjust * 10.0).round() / 10.0;
                    if hex_open {
                        out.push(b'>');
                        hex_open = false;
                    }
                    let _ = write!(out, " {tj_rounded:.1} ");
                    pdfium_along += (-tj_rounded / 1000.0) * denom;
                }

                if !hex_open {
                    out.push(b'<');
                    hex_open = true;
                }
                push_hex_bytes(&g.encoded_bytes, out);
                pdfium_along += (g.pdf_width_1000 / 1000.0) * denom + first.char_spacing_pt;
                i += 1;
            }

            if hex_open {
                out.push(b'>');
            }
            out.extend_from_slice(b"] TJ\n");
        }

        if let Some(restore) = restore_paint {
            if active_fill.is_some() {
                emit_paint_ref_if_changed(
                    false,
                    restore.fill_paint,
                    restore.fill_argb,
                    &mut active_fill,
                    &mut active_fill_cs,
                    out,
                );
            }
            if active_stroke.is_some() {
                emit_paint_ref_if_changed(
                    true,
                    restore.stroke_paint,
                    restore.stroke_argb,
                    &mut active_stroke,
                    &mut active_stroke_cs,
                    out,
                );
            }
            if let Some(active_sw) = active_stroke_width {
                if (active_sw - restore.stroke_width_local).abs() > 1e-3 {
                    let _ = writeln!(out, "{:.4} w", restore.stroke_width_local);
                }
            }
            if active_gs != initial_gs {
                let force_bm = active_gs.2 != initial_gs.2;
                let gs_name =
                    ext_gstates.register(initial_gs.0, initial_gs.1, initial_gs.2, force_bm);
                let _ = writeln!(out, "/{gs_name} gs");
            }
        }
    }

    pub(crate) fn emit_text_frame_inner_operators(
        layout: &ShapedTextLayout,
        crop_box: [f32; 4],
        highlight_color_argb: Option<u32>,
        ext_gstates: &mut ExtGStateRegistry,
    ) -> Vec<u8> {
        let mut out = Vec::with_capacity(layout.glyphs.len() * 16 + 96);
        out.extend_from_slice(&Self::emit_text_frame_highlights(
            layout,
            crop_box,
            highlight_color_argb,
            None,
            None,
            ext_gstates,
        ));
        out.extend_from_slice(b"BT\n");
        Self::emit_text_frame_text_body(layout, crop_box, None, 1.0, None, ext_gstates, &mut out);
        out.extend_from_slice(b"ET\n");
        out.extend_from_slice(&Self::emit_text_frame_decorations(
            layout,
            crop_box,
            None,
            None,
            ext_gstates,
        ));
        out
    }

    /// Emits PDF vector drawing operators (`m`, `l`, `c`, `h`, `f`/`S`/`B`) for ink strokes,
    /// highlights, shapes, and true redaction boxes.
    pub fn emit_vector_path_operators_with_rotate(
        vp: &VectorPathNode,
        crop_box: [f32; 4],
        rotate_deg: i32,
        ext_gstates: &mut ExtGStateRegistry,
    ) -> Vec<u8> {
        use crate::scene::VectorPathSegment;
        let mut out = Vec::with_capacity(vp.segments.len() * 24 + 96);
        out.extend_from_slice(b"q\n");
        let fill_alpha = vp
            .fill_color_argb
            .map(|c| ((c >> 24) & 0xFF) as u8)
            .unwrap_or(255);
        let stroke_alpha = vp
            .stroke_color_argb
            .map(|c| ((c >> 24) & 0xFF) as u8)
            .unwrap_or(255);
        if vp.raw_slice.is_some() || fill_alpha < 255 || stroke_alpha < 255 {
            let gs_name = ext_gstates.register(fill_alpha, stroke_alpha, BlendMode::Normal, false);
            let _ = writeln!(out, "/{gs_name} gs");
        }
        if let Some(fill) = vp.fill_color_argb {
            let r = ((fill >> 16) & 0xFF) as f32 / 255.0;
            let g = ((fill >> 8) & 0xFF) as f32 / 255.0;
            let b = (fill & 0xFF) as f32 / 255.0;
            let _ = writeln!(out, "{r:.4} {g:.4} {b:.4} rg");
        }
        if let Some(stroke) = vp.stroke_color_argb {
            let r = ((stroke >> 16) & 0xFF) as f32 / 255.0;
            let g = ((stroke >> 8) & 0xFF) as f32 / 255.0;
            let b = (stroke & 0xFF) as f32 / 255.0;
            let _ = writeln!(
                out,
                "{r:.4} {g:.4} {b:.4} RG {:.3} w",
                vp.stroke_width_pt.max(0.25)
            );
        }
        let dx = vp.transform.e;
        let dy = vp.transform.f;
        for seg in &vp.segments {
            match *seg {
                VectorPathSegment::MoveTo { x, y } => {
                    let (px, py) = visual_point_to_pdf(x + dx, y + dy, crop_box, rotate_deg);
                    let _ = writeln!(out, "{px:.3} {py:.3} m");
                }
                VectorPathSegment::LineTo { x, y } => {
                    let (px, py) = visual_point_to_pdf(x + dx, y + dy, crop_box, rotate_deg);
                    let _ = writeln!(out, "{px:.3} {py:.3} l");
                }
                VectorPathSegment::CubicTo {
                    x1,
                    y1,
                    x2,
                    y2,
                    x3,
                    y3,
                } => {
                    let (px1, py1) = visual_point_to_pdf(x1 + dx, y1 + dy, crop_box, rotate_deg);
                    let (px2, py2) = visual_point_to_pdf(x2 + dx, y2 + dy, crop_box, rotate_deg);
                    let (px3, py3) = visual_point_to_pdf(x3 + dx, y3 + dy, crop_box, rotate_deg);
                    let _ = writeln!(
                        out,
                        "{px1:.3} {py1:.3} {px2:.3} {py2:.3} {px3:.3} {py3:.3} c"
                    );
                }
                VectorPathSegment::Close => out.extend_from_slice(b"h\n"),
            }
        }
        match (
            vp.fill_color_argb.is_some(),
            vp.stroke_color_argb.is_some(),
            vp.even_odd,
        ) {
            (true, true, true) => out.extend_from_slice(b"B*\n"),
            (true, true, false) => out.extend_from_slice(b"B\n"),
            (true, false, true) => out.extend_from_slice(b"f*\n"),
            (true, false, false) => out.extend_from_slice(b"f\n"),
            (false, true, _) => out.extend_from_slice(b"S\n"),
            (false, false, _) => out.extend_from_slice(b"n\n"),
        }
        out.extend_from_slice(b"Q\n");
        out
    }
}

struct PaintRestore<'a> {
    fill_paint: Option<&'a PdfPaint>,
    fill_argb: u32,
    stroke_paint: Option<&'a PdfPaint>,
    stroke_argb: u32,
    stroke_width_local: f32,
    fill_alpha: u8,
    stroke_alpha: u8,
    blend_mode: BlendMode,
}

#[derive(Clone, PartialEq, Eq)]
enum ActivePaint<'a> {
    Preserved(&'a PdfPaint),
    Srgb(u32),
}

fn emit_paint_if_changed<'a>(
    is_stroke: bool,
    paint: &'a Option<PdfPaint>,
    fallback_argb: u32,
    active_paint: &mut Option<ActivePaint<'a>>,
    active_cs: &mut Option<&'a str>,
    out: &mut Vec<u8>,
) {
    emit_paint_ref_if_changed(
        is_stroke,
        paint.as_ref(),
        fallback_argb,
        active_paint,
        active_cs,
        out,
    );
}

fn emit_paint_ref_if_changed<'a>(
    is_stroke: bool,
    paint: Option<&'a PdfPaint>,
    fallback_argb: u32,
    active_paint: &mut Option<ActivePaint<'a>>,
    active_cs: &mut Option<&'a str>,
    out: &mut Vec<u8>,
) {
    let next = match paint {
        Some(p) => ActivePaint::Preserved(p),
        None => ActivePaint::Srgb(fallback_argb),
    };
    if active_paint.as_ref() == Some(&next) {
        return;
    }
    match next {
        ActivePaint::Srgb(argb) => {
            let r = ((argb >> 16) & 0xFF) as f32 / 255.0;
            let gr = ((argb >> 8) & 0xFF) as f32 / 255.0;
            let b = (argb & 0xFF) as f32 / 255.0;
            let op = if is_stroke { "RG" } else { "rg" };
            let _ = writeln!(out, "{r:.4} {gr:.4} {b:.4} {op}");
            *active_cs = Some("DeviceRGB");
        }
        ActivePaint::Preserved(PdfPaint::DeviceGray {
            is_stroke: op_is_stroke,
            gray,
        }) => {
            write_paint_number(*gray, out);
            out.extend_from_slice(if *op_is_stroke { b" G\n" } else { b" g\n" });
            *active_cs = None;
        }
        ActivePaint::Preserved(PdfPaint::DeviceRgb {
            is_stroke: op_is_stroke,
            components,
        }) => {
            for &num in components {
                write_paint_number(num, out);
                out.push(b' ');
            }
            out.extend_from_slice(if *op_is_stroke { b"RG\n" } else { b"rg\n" });
            *active_cs = None;
        }
        ActivePaint::Preserved(PdfPaint::DeviceCmyk {
            is_stroke: op_is_stroke,
            components,
        }) => {
            for &num in components {
                write_paint_number(num, out);
                out.push(b' ');
            }
            out.extend_from_slice(if *op_is_stroke { b"K\n" } else { b"k\n" });
            *active_cs = None;
        }
        ActivePaint::Preserved(PdfPaint::Named {
            color_space_name,
            components,
        }) => {
            if components.is_none() || *active_cs != Some(color_space_name.as_ref()) {
                write_pdf_name(color_space_name, out);
                out.extend_from_slice(if is_stroke { b" CS\n" } else { b" cs\n" });
                *active_cs = Some(color_space_name.as_ref());
            }
            if let Some(comp) = components {
                for &num in comp.components.as_slice() {
                    write_paint_number(num, out);
                    out.push(b' ');
                }
                let op: &[u8] = match (comp.is_stroke, comp.is_extended) {
                    (false, false) => b"sc\n",
                    (false, true) => b"scn\n",
                    (true, false) => b"SC\n",
                    (true, true) => b"SCN\n",
                };
                out.extend_from_slice(op);
            }
        }
    }
    *active_paint = Some(next);
}

fn collect_underlay_suppressions<'a>(
    group: &'a GroupNode,
    scene: &PageScene,
    out: &mut Vec<UnderlaySuppression<'a>>,
) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) if scene.promoted_node_ids.contains(&tf.id) => {
                if !tf.op_spans.is_empty() {
                    for op in tf.op_spans.iter() {
                        out.push(UnderlaySuppression::HideText {
                            span: op.span,
                            prior_tr: op.prior_text_render_mode,
                        });
                    }
                } else if let Some(span) = tf.show_op_span {
                    out.push(UnderlaySuppression::HideText {
                        span,
                        prior_tr: tf.prior_text_render_mode,
                    });
                }
                for &span in tf.highlight_spans.iter() {
                    out.push(UnderlaySuppression::Omit { span });
                }
                for &span in tf.decoration_spans.iter() {
                    out.push(UnderlaySuppression::Omit { span });
                }
            }
            SceneNode::TextFrame(tf)
                if !tf.has_content_or_box_mutation() && tf.flow_dy_pt.abs() > 1e-3 =>
            {
                for op in tf.op_spans.iter() {
                    out.push(UnderlaySuppression::ShiftText {
                        op_span: op,
                        node: tf,
                    });
                }
                for &span in tf.highlight_spans.iter() {
                    out.push(UnderlaySuppression::ShiftGraphic { span, node: tf });
                }
                for &span in tf.decoration_spans.iter() {
                    out.push(UnderlaySuppression::ShiftGraphic { span, node: tf });
                }
            }
            SceneNode::Image(img) if scene.promoted_node_ids.contains(&img.id) => {
                if let Some(span) = img.raw_slice {
                    out.push(UnderlaySuppression::Omit { span });
                }
            }
            SceneNode::VectorPath(vp) if scene.promoted_node_ids.contains(&vp.id) => {
                if let Some(span) = vp.raw_slice {
                    out.push(UnderlaySuppression::Omit { span });
                }
            }
            SceneNode::Group(sub) => collect_underlay_suppressions(sub, scene, out),
            _ => {}
        }
    }
}

/// Writes an exact in-place source replacement for one show op and reports whether it applied.
///
/// `Tj` operands are fully re-encoded. `TJ` arrays keep every original numeric kerning/spacing
/// operand, array slot and untouched string literal verbatim; only the encoded glyph bytes of
/// modified string operands change. The replacement byte stream is length-preserving per glyph,
/// so it is distributed across the original operands in stream order.
fn write_replaced_text_show(
    raw_content: &[u8],
    show: &crate::text::shaper::SourceTextShow,
    out: &mut Vec<u8>,
) -> bool {
    if show.op_kind == crate::scene::ShowOpKind::TJ {
        if let Some(bytes) = rewrite_tj_string_operands(raw_content, show.span, &show.encoded_bytes)
        {
            out.extend_from_slice(&bytes);
            return true;
        }
        return false;
    }

    out.push(b'<');
    push_hex_bytes(&show.encoded_bytes, out);
    out.extend_from_slice(b"> Tj");
    true
}

/// Rebuilds a `TJ` show op from its original source bytes, replacing only string operand glyph
/// bytes. Numeric operands and array delimiters are copied exactly; malformed layouts are rejected
/// so the caller can fall back without emitting a corrupt stream.
fn rewrite_tj_string_operands(
    raw_content: &[u8],
    span: (usize, usize),
    replacement: &[u8],
) -> Option<Vec<u8>> {
    let (start, end) = span;
    if start >= end {
        return None;
    }
    // Re-lex only the recorded show-op span so parsing cannot run past it.
    let src = raw_content.get(start..end)?;

    let mut lex = crate::pdf::cos::Lexer::new(src, 0);
    lex.skip_ws_and_comments();
    if lex.pos != 0 || src.get(lex.pos) != Some(&b'[') {
        return None;
    }
    lex.pos += 1;

    let mut out = Vec::with_capacity(src.len() + replacement.len() + 16);
    out.push(b'[');
    let mut consumed = 0usize;
    let mut cursor = 1usize;
    let mut closed = false;
    loop {
        lex.skip_ws_and_comments();
        if lex.pos >= src.len() {
            break;
        }
        if src[lex.pos] == b']' {
            out.extend_from_slice(&src[cursor..lex.pos]);
            lex.pos += 1;
            closed = true;
            break;
        }
        let item_start = lex.pos;
        let value = lex.read_content_object()?;
        let item_end = lex.pos;
        if item_end <= item_start || cursor > item_start {
            return None;
        }
        // Copy the exact inter-operand bytes (whitespace, comments) from the source.
        out.extend_from_slice(&src[cursor..item_start]);
        cursor = item_end;

        if let CosValue::Str(decoded) = value {
            let chunk = replacement.get(consumed..consumed + decoded.len())?;
            consumed += decoded.len();
            if chunk == decoded.as_slice() {
                out.extend_from_slice(&src[item_start..item_end]);
            } else {
                push_patched_string_operand(&src[item_start..item_end], chunk, &mut out);
            }
        } else {
            // Preserve the original numeric spelling (and any non-string operand) byte-exactly.
            out.extend_from_slice(&src[item_start..item_end]);
        }
    }

    if !closed || consumed != replacement.len() {
        return None;
    }

    lex.skip_ws_and_comments();
    if lex.pos >= src.len() || lex.read_keyword_bytes() != Some(b"TJ") {
        return None;
    }
    // `read_keyword_bytes` stops exactly at the operator terminator, which is the span end.
    if lex.pos != src.len() {
        return None;
    }

    out.extend_from_slice(b"] TJ");
    Some(out)
}

/// Emits a patched `TJ` string operand, keeping the original literal form when its bytes are
/// printable and need no escaping; otherwise falls back to a hex string with identical bytes.
fn push_patched_string_operand(original: &[u8], decoded: &[u8], out: &mut Vec<u8>) {
    let literal_safe = original.first() == Some(&b'(')
        && decoded
            .iter()
            .all(|b| (0x20..=0x7E).contains(b) && !matches!(b, b'(' | b')' | b'\\'));
    if literal_safe {
        out.push(b'(');
        out.extend_from_slice(decoded);
        out.push(b')');
        return;
    }
    out.push(b'<');
    push_hex_bytes(decoded, out);
    out.push(b'>');
}

#[derive(Clone, Copy)]
struct CompileOptions {
    force_splice_promoted: bool,
    compression: StreamCompression,
    /// Optional byte floor for Flate-compressing rewritten page content streams.
    /// Streams at or below this limit emit uncompressed (`StreamCompression::None`).
    min_flate_stream_bytes: Option<usize>,
    /// Optional byte ceiling for Flate-compressing rewritten page content streams.
    /// Streams strictly larger than this limit emit uncompressed (`StreamCompression::None`).
    max_flate_stream_bytes: Option<usize>,
}

impl CompileOptions {
    fn page_stream_compression(self, stream_len: usize) -> StreamCompression {
        if let Some(min_limit) = self.min_flate_stream_bytes {
            if stream_len <= min_limit {
                return StreamCompression::None;
            }
        }
        match self.max_flate_stream_bytes {
            Some(limit) if stream_len > limit => StreamCompression::None,
            _ => self.compression,
        }
    }
}

struct StreamEditAccumulator<'a, 'b> {
    edits: &'b mut Vec<StreamEdit<'a>>,
    appended_vectors: &'b mut Vec<&'a VectorPathNode>,
    appended_texts: &'b mut Vec<&'a TextFrameNode>,
}

fn collect_stream_edits<'a>(
    group: &'a GroupNode,
    scene: &PageScene,
    layouts: &HashMap<String, Arc<ShapedTextLayout>>,
    raw_content: &[u8],
    force_splice_promoted: bool,
    acc: &mut StreamEditAccumulator<'a, '_>,
) {
    let StreamEditAccumulator {
        edits,
        appended_vectors,
        appended_texts,
    } = acc;
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf)
                if tf.has_content_or_box_mutation()
                    || scene.loses_shared_decoration(tf)
                    || (force_splice_promoted && scene.promoted_node_ids.contains(&tf.id)) =>
            {
                let escape_clip = layouts
                    .get(&tf.id)
                    .is_some_and(|layout| frame_overflows_original_clip(tf, layout));
                if !escape_clip {
                    if let Some(layout) = layouts.get(&tf.id) {
                        if !layout.source_text_shows.is_empty()
                            && !scene.loses_shared_decoration(tf)
                        {
                            let replacements: Option<Vec<_>> = layout
                                .source_text_shows
                                .iter()
                                .map(|show| {
                                    let mut bytes =
                                        Vec::with_capacity(show.encoded_bytes.len() * 2 + 5);
                                    write_replaced_text_show(raw_content, show, &mut bytes)
                                        .then_some(StreamEdit::ReplaceTextShow {
                                            span: show.span,
                                            bytes,
                                        })
                                })
                                .collect();
                            if let Some(replacements) = replacements {
                                edits.extend(replacements);
                                continue;
                            }
                        }
                    }
                }
                let has_raw_text = !tf.op_spans.is_empty() || tf.show_op_span.is_some();
                if escape_clip && !tf.op_spans.is_empty() {
                    for op in tf.op_spans.iter() {
                        edits.push(StreamEdit::RemoveOwnedSpan { span: op });
                    }
                    appended_texts.push(tf);
                } else if let Some(first_op) = tf.op_spans.first() {
                    edits.push(StreamEdit::ReplaceText {
                        span: first_op.span,
                        node: tf,
                    });
                    for secondary_op in &tf.op_spans[1..] {
                        edits.push(StreamEdit::RemoveOwnedSpan { span: secondary_op });
                    }
                } else if let Some(span) = tf.show_op_span {
                    edits.push(StreamEdit::ReplaceText { span, node: tf });
                } else {
                    appended_texts.push(tf);
                }
                if has_raw_text && !layouts.contains_key(&tf.id) {
                    for &span in tf.highlight_spans.iter() {
                        edits.push(StreamEdit::ShiftGraphic { span, node: tf });
                    }
                    for &span in tf.decoration_spans.iter() {
                        edits.push(StreamEdit::ShiftGraphic { span, node: tf });
                    }
                } else {
                    for &span in tf.highlight_spans.iter() {
                        edits.push(StreamEdit::OmitSpan { span });
                    }
                    for &span in tf.decoration_spans.iter() {
                        edits.push(StreamEdit::OmitSpan { span });
                    }
                }
            }
            SceneNode::TextFrame(tf) if tf.flow_dy_pt.abs() > 1e-3 => {
                if !tf.op_spans.is_empty() {
                    for op in tf.op_spans.iter() {
                        edits.push(StreamEdit::ShiftText {
                            op_span: op,
                            node: tf,
                        });
                    }
                } else if let Some(span) = tf.show_op_span {
                    edits.push(StreamEdit::ReplaceText { span, node: tf });
                }
                for &span in tf.highlight_spans.iter() {
                    edits.push(StreamEdit::ShiftGraphic { span, node: tf });
                }
                for &span in tf.decoration_spans.iter() {
                    edits.push(StreamEdit::ShiftGraphic { span, node: tf });
                }
            }
            SceneNode::Image(img)
                if img.dirty_mask != DirtyMask::CLEAN
                    && !img.xobject_name.is_empty()
                    && (img.pending_redactions.is_empty()
                        || img.transform != PdfMatrix::default()) =>
            {
                if let Some(span) = img.raw_slice {
                    edits.push(StreamEdit::ReplaceImage {
                        span,
                        node: img,
                        override_name: None,
                    });
                }
            }
            SceneNode::VectorPath(vp)
                if vp.dirty_mask != DirtyMask::CLEAN || vp.raw_slice.is_none() =>
            {
                if let Some(span) = vp.raw_slice {
                    edits.push(StreamEdit::ReplaceVector { span, node: vp });
                } else {
                    appended_vectors.push(vp);
                }
            }
            SceneNode::Group(sub) => {
                let mut child_acc = StreamEditAccumulator {
                    edits,
                    appended_vectors,
                    appended_texts,
                };
                collect_stream_edits(
                    sub,
                    scene,
                    layouts,
                    raw_content,
                    force_splice_promoted,
                    &mut child_acc,
                );
            }
            _ => {}
        }
    }
}

fn frame_overflows_original_clip(tf: &TextFrameNode, layout: &ShapedTextLayout) -> bool {
    if tf.clip_paths.is_empty()
        || !tf.has_content_or_box_mutation()
        || tf.op_spans.is_empty()
        || tf.form_instance.is_some()
    {
        return false;
    }
    let Some(clip_bbox) = crate::scene::clip_paths_bbox(&tf.clip_paths) else {
        return false;
    };
    if clip_bbox.left >= clip_bbox.right
        || clip_bbox.top >= clip_bbox.bottom
        || !(tf.original_bounds_pt.left < clip_bbox.right
            && tf.original_bounds_pt.right > clip_bbox.left
            && tf.original_bounds_pt.top < clip_bbox.bottom
            && tf.original_bounds_pt.bottom > clip_bbox.top)
    {
        return false;
    }
    let visual = layout.visual_bounds_pt(tf.bounds_pt);
    visual.right > clip_bbox.right + 0.5
}

fn collect_required_fallback_fonts(
    group: &GroupNode,
    scene: &PageScene,
    force_splice_promoted: bool,
    layouts: &HashMap<String, Arc<ShapedTextLayout>>,
    out: &mut BTreeMap<String, SubsetFont>,
) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf)
                if tf.has_effective_mutation()
                    || (force_splice_promoted && scene.promoted_node_ids.contains(&tf.id)) =>
            {
                if let Some(layout) = layouts.get(&tf.id) {
                    for g in layout.glyphs.iter() {
                        if g.subset_missing && !g.encoded_bytes.is_empty() {
                            let (source, metadata) =
                                if let Some(program) = &g.embedded_subset_program {
                                    (
                                        Some(SubsetFontSource::Embedded(Arc::clone(program))),
                                        g.embedded_subset_metadata.as_deref().cloned(),
                                    )
                                } else {
                                    (
                                        crate::text::std14::bundled_from_fallback_resource_key(
                                            &g.font_key,
                                        )
                                        .map(SubsetFontSource::Bundled),
                                        None,
                                    )
                                };
                            if let Some(source) = source {
                                out.entry(g.font_key.to_string())
                                    .or_insert_with(|| SubsetFont {
                                        source,
                                        metadata,
                                        widths: BTreeMap::new(),
                                    })
                                    .widths
                                    .insert(g.char_utf16, g.pdf_width_1000);
                            }
                        }
                    }
                }
            }
            SceneNode::Group(sub) if sub.form_meta.is_none() => {
                collect_required_fallback_fonts(sub, scene, force_splice_promoted, layouts, out);
            }
            _ => {}
        }
    }
}

struct MergedSubsetFontBucket {
    font: SubsetFont,
    emitted_obj_num: Option<u32>,
}

/// Save-scoped pool that merges required fallback glyphs by logical font identity
/// (`SubsetFontSourceKey` + `metadata_hash`), splitting into a separate bucket only if
/// conflicting `/W` widths exist for the same CID, and emits each merged font once per save.
#[derive(Default)]
struct SharedSubsetFontPool {
    buckets_by_identity: HashMap<SubsetFontIdentity, Vec<usize>>,
    buckets: Vec<MergedSubsetFontBucket>,
}

impl SharedSubsetFontPool {
    fn widths_compatible(existing: &BTreeMap<u16, f32>, incoming: &BTreeMap<u16, f32>) -> bool {
        incoming.iter().all(|(cid, &w)| {
            existing
                .get(cid)
                .is_none_or(|&existing_w| (existing_w - w).abs() <= 1e-3)
        })
    }

    fn widths_contained(existing: &BTreeMap<u16, f32>, required: &BTreeMap<u16, f32>) -> bool {
        required.iter().all(|(cid, &w)| {
            existing
                .get(cid)
                .is_some_and(|&existing_w| (existing_w - w).abs() <= 1e-3)
        })
    }

    fn register_font(&mut self, font: SubsetFont) {
        if font.widths.is_empty() {
            return;
        }
        let identity = font.identity();
        if let Some(indices) = self.buckets_by_identity.get(&identity) {
            for &idx in indices {
                if Self::widths_compatible(&self.buckets[idx].font.widths, &font.widths) {
                    self.buckets[idx].font.widths.extend(font.widths);
                    return;
                }
            }
        }
        let idx = self.buckets.len();
        self.buckets.push(MergedSubsetFontBucket {
            font,
            emitted_obj_num: None,
        });
        self.buckets_by_identity
            .entry(identity)
            .or_default()
            .push(idx);
    }

    fn collect_scope(
        &mut self,
        group: &GroupNode,
        scene: &PageScene,
        force_splice_promoted: bool,
        underlay: bool,
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
    ) {
        let mut scope_fonts = BTreeMap::new();
        collect_required_fallback_fonts(
            group,
            scene,
            force_splice_promoted,
            layouts,
            &mut scope_fonts,
        );
        for (_, font) in scope_fonts {
            self.register_font(font);
        }
        for child in &group.children {
            if let SceneNode::Group(sub) = child.as_ref() {
                if sub.form_meta.is_some()
                    && form_subtree_needs_rewrite(scene, sub, force_splice_promoted, underlay)
                {
                    self.collect_scope(sub, scene, force_splice_promoted, underlay, layouts);
                }
            }
        }
    }

    fn collect_scene(
        &mut self,
        scene: &PageScene,
        force_splice_promoted: bool,
        layouts: &HashMap<String, Arc<ShapedTextLayout>>,
    ) {
        self.collect_scope(&scene.root, scene, force_splice_promoted, false, layouts);
    }

    fn emit_all(
        &mut self,
        compression: StreamCompression,
        next: &mut u32,
        out: &mut Vec<u8>,
        mut offset: impl FnMut(u32, usize),
        mut cache: Option<&mut SubsetFontCache>,
    ) -> PdfResult<()> {
        for bucket in &mut self.buckets {
            if bucket.emitted_obj_num.is_some() {
                continue;
            }
            let type0_obj_num = *next;
            let font_clone = SubsetFont {
                source: match &bucket.font.source {
                    SubsetFontSource::Bundled(b) => SubsetFontSource::Bundled(*b),
                    SubsetFontSource::Embedded(bytes) => {
                        SubsetFontSource::Embedded(Arc::clone(bytes))
                    }
                },
                metadata: bucket.font.metadata.clone(),
                widths: bucket.font.widths.clone(),
            };
            write_subset_font_with_cache(
                font_clone,
                compression,
                next,
                out,
                &mut offset,
                cache.as_deref_mut(),
            )?;
            bucket.emitted_obj_num = Some(type0_obj_num);
        }
        Ok(())
    }

    fn lookup_emitted_obj(&self, font: &SubsetFont) -> Option<u32> {
        let identity = font.identity();
        let indices = self.buckets_by_identity.get(&identity)?;
        for &idx in indices {
            let bucket = &self.buckets[idx];
            if let Some(obj_num) = bucket.emitted_obj_num {
                if Self::widths_contained(&bucket.font.widths, &font.widths) {
                    return Some(obj_num);
                }
            }
        }
        None
    }
}

fn form_subtree_needs_rewrite(
    scene: &PageScene,
    group: &GroupNode,
    force_splice_promoted: bool,
    underlay: bool,
) -> bool {
    if let Some(meta) = &group.form_meta {
        let scope = Some(meta.instance);
        if scene.removed_spans.iter().any(|r| r.form_instance == scope) {
            return true;
        }
    }
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) => {
                if underlay {
                    if scene.promoted_node_ids.contains(&tf.id)
                        || (!tf.has_content_or_box_mutation() && tf.flow_dy_pt.abs() > 1e-3)
                    {
                        return true;
                    }
                } else if tf.has_effective_mutation()
                    || (force_splice_promoted && scene.promoted_node_ids.contains(&tf.id))
                    || scene.loses_shared_decoration(tf)
                {
                    return true;
                }
            }
            SceneNode::Image(img) => {
                if underlay {
                    if scene.promoted_node_ids.contains(&img.id) {
                        return true;
                    }
                } else if img.dirty_mask != DirtyMask::CLEAN {
                    return true;
                }
            }
            SceneNode::VectorPath(vp) => {
                if underlay {
                    if scene.promoted_node_ids.contains(&vp.id) {
                        return true;
                    }
                } else if vp.dirty_mask != DirtyMask::CLEAN || vp.raw_slice.is_none() {
                    return true;
                }
            }
            SceneNode::Group(sub) => {
                if form_subtree_needs_rewrite(scene, sub, force_splice_promoted, underlay) {
                    return true;
                }
            }
        }
    }
    false
}

/// Demand-driven registry of `/ExtGState` resources requested while emitting a page or Form
/// XObject content stream.
#[derive(Debug, Default)]
pub struct ExtGStateRegistry {
    entries: BTreeMap<String, (u8, u8, Option<BlendMode>)>,
}

impl ExtGStateRegistry {
    /// Registers a graphics-state parameter tuple and returns its PDF resource name (without `/`).
    ///
    /// When `blend_mode != BlendMode::Normal` or `force_bm` is true (e.g. overriding/restoring to
    /// `Normal`), `/BM` is recorded so the materialized `/ExtGState` dictionary explicitly sets
    /// the blend mode.
    pub fn register(
        &mut self,
        fill_alpha: u8,
        stroke_alpha: u8,
        blend_mode: BlendMode,
        force_bm: bool,
    ) -> String {
        let bm = if blend_mode != BlendMode::Normal || force_bm {
            Some(blend_mode)
        } else {
            None
        };
        let name = match bm {
            Some(b) => format!(
                "MattarGS_{fill_alpha:02X}_{stroke_alpha:02X}_{}",
                b.to_pdf_name()
            ),
            None => format!("MattarGS_{fill_alpha:02X}_{stroke_alpha:02X}"),
        };
        self.entries
            .entry(name.clone())
            .or_insert((fill_alpha, stroke_alpha, bm));
        name
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    fn into_entries(self) -> BTreeMap<String, (u8, u8, Option<BlendMode>)> {
        self.entries
    }
}

fn has_forms(scene: &PageScene) -> bool {
    scene
        .root
        .children
        .iter()
        .any(|c| matches!(c.as_ref(), SceneNode::Group(g) if g.form_meta.is_some()))
}

// Rewrite a single invocation, allocating a private Form only if its bytes or
// local resources changed. Untouched calls keep the original object and Matrix.
struct FormCompiler<'a> {
    reader: &'a PdfDocumentReader,
    pdf: &'a [u8],
    scene: &'a PageScene,
    layouts: &'a HashMap<String, Arc<ShapedTextLayout>>,
    force_splice_promoted: bool,
    underlay: bool,
    prune_unreferenced_xobjects: bool,
    strip_redaction_keys: bool,
    scrub_marked_content_text: bool,
    compression: StreamCompression,
    next: &'a mut u32,
    offsets: &'a mut Vec<(u32, usize)>,
    base_offset: usize,
    header_offset: usize,
    out: &'a mut Vec<u8>,
    obj_remap: Option<&'a mut HashMap<u32, u32>>,
    xref_offsets: Option<&'a mut HashMap<u32, usize>>,
    excluded_objects: &'a HashSet<u32>,
    subset_font_cache: Option<&'a mut SubsetFontCache>,
    shared_subset_fonts: Option<&'a SharedSubsetFontPool>,
    top_level_resources_pre_remapped: bool,
    original_top_level_resources: Option<&'a BTreeMap<String, CosValue>>,
}

impl FormCompiler<'_> {
    fn original_resources_for_group<'r>(
        &'r self,
        group: &GroupNode,
        resources: &'r BTreeMap<String, CosValue>,
    ) -> &'r BTreeMap<String, CosValue> {
        if group.form_meta.is_none() && self.top_level_resources_pre_remapped {
            self.original_top_level_resources.unwrap_or(resources)
        } else {
            resources
        }
    }

    fn rewrite(
        &mut self,
        group: &GroupNode,
        raw: &[u8],
        resources: &mut BTreeMap<String, CosValue>,
        crop: [f32; 4],
        rotate: i32,
        filter_inherited_xobjects: bool,
    ) -> PdfResult<(Vec<u8>, bool)> {
        let scope = group.form_meta.as_ref().map(|m| m.instance);
        let mut local = PageScene {
            page_index: self.scene.page_index,
            width_pt: self.scene.width_pt,
            height_pt: self.scene.height_pt,
            revision: self.scene.revision,
            root: group.with_children(Vec::new()),
            promoted_node_ids: self.scene.promoted_node_ids.clone(),
            removed_spans: self
                .scene
                .removed_spans
                .iter()
                .filter(|r| r.form_instance == scope)
                .cloned()
                .collect(),
            obstacles: Arc::clone(&self.scene.obstacles),
            columns: Arc::clone(&self.scene.columns),
            page_font_keys: Arc::clone(&self.scene.page_font_keys),
            form_font_keys: Arc::clone(&self.scene.form_font_keys),
        };
        let mut calls = Vec::new();
        let mut xobjects = self.dictionary(resources, "XObject");
        let mut replaced_xobjects: HashMap<String, CosValue> = HashMap::new();
        let mut any_child_changed = false;
        let mut remaining = HashMap::<String, usize>::new();
        for node in &group.children {
            let name = match node.as_ref() {
                SceneNode::Group(g) => g.form_meta.as_ref().map(|m| &m.xobject_name),
                SceneNode::Image(i) if !i.xobject_name.is_empty() => Some(&i.xobject_name),
                _ => None,
            };
            if let Some(name) = name {
                *remaining.entry(name.clone()).or_default() += 1;
            }
        }
        for child in &group.children {
            if let SceneNode::Image(img) = child.as_ref() {
                local.root.children.push(child.clone());
                if !self.underlay && !img.pending_redactions.is_empty() {
                    let span = img.raw_slice.ok_or_else(|| {
                        PdfError::InvalidPdf(format!(
                            "Redaction cannot rewrite image '{}' without source span",
                            img.xobject_name
                        ))
                    })?;
                    let orig_xobjects = self.dictionary(
                        self.original_resources_for_group(group, resources),
                        "XObject",
                    );
                    let orig_val =
                        orig_xobjects
                            .get(&img.xobject_name)
                            .cloned()
                            .ok_or_else(|| {
                                PdfError::InvalidPdf(format!(
                                    "Redaction cannot locate image XObject '/{}'",
                                    img.xobject_name
                                ))
                            })?;
                    let rewritten_img = rewrite_redacted_image_xobject(
                        self.reader,
                        self.pdf,
                        &orig_val,
                        img,
                        crop,
                        rotate,
                        self.compression,
                        self.strip_redaction_keys,
                    )?;
                    any_child_changed = true;
                    let smask_ref = if let Some((mut smask_dict, smask_payload)) =
                        rewritten_img.smask
                    {
                        let smask_num = *self.next;
                        *self.next += 1;
                        if let (Some(obj_remap), Some(xref_offsets)) = (
                            self.obj_remap.as_deref_mut(),
                            self.xref_offsets.as_deref_mut(),
                        ) {
                            let saved_filter = smask_dict.remove("Filter");
                            let saved_length = smask_dict.remove("Length");
                            smask_dict = match remap_and_copy_value_with_exclusions(
                                &CosValue::Dict(std::mem::take(&mut smask_dict)),
                                self.reader,
                                self.pdf,
                                obj_remap,
                                self.next,
                                xref_offsets,
                                self.out,
                                self.excluded_objects,
                                self.strip_redaction_keys,
                            ) {
                                CosValue::Dict(d) => d,
                                _ => BTreeMap::new(),
                            };
                            if let Some(f) = saved_filter {
                                smask_dict.insert("Filter".into(), f);
                            }
                            if let Some(l) = saved_length {
                                smask_dict.insert("Length".into(), l);
                            }
                        }
                        self.offsets.push((
                            smask_num,
                            (self.base_offset + self.out.len()).saturating_sub(self.header_offset),
                        ));
                        let _ = writeln!(self.out, "{smask_num} 0 obj");
                        write_cos_value(&CosValue::Dict(smask_dict), self.out);
                        self.out.extend_from_slice(b"\nstream\n");
                        self.out.extend_from_slice(&smask_payload);
                        self.out.extend_from_slice(b"\nendstream\nendobj\n");
                        Some(CosValue::Ref(smask_num, 0))
                    } else {
                        None
                    };
                    let mut img_dict = rewritten_img.dict;
                    let payload = rewritten_img.payload;
                    let num = *self.next;
                    *self.next += 1;
                    if let (Some(obj_remap), Some(xref_offsets)) = (
                        self.obj_remap.as_deref_mut(),
                        self.xref_offsets.as_deref_mut(),
                    ) {
                        let saved_filter = img_dict.remove("Filter");
                        let saved_length = img_dict.remove("Length");
                        img_dict = match remap_and_copy_value_with_exclusions(
                            &CosValue::Dict(std::mem::take(&mut img_dict)),
                            self.reader,
                            self.pdf,
                            obj_remap,
                            self.next,
                            xref_offsets,
                            self.out,
                            self.excluded_objects,
                            self.strip_redaction_keys,
                        ) {
                            CosValue::Dict(d) => d,
                            _ => BTreeMap::new(),
                        };
                        if let Some(f) = saved_filter {
                            img_dict.insert("Filter".into(), f);
                        }
                        if let Some(l) = saved_length {
                            img_dict.insert("Length".into(), l);
                        }
                    }
                    if let Some(smask_ref) = smask_ref {
                        img_dict.insert("SMask".into(), smask_ref);
                    }
                    self.offsets.push((
                        num,
                        (self.base_offset + self.out.len()).saturating_sub(self.header_offset),
                    ));
                    let _ = writeln!(self.out, "{num} 0 obj");
                    write_cos_value(&CosValue::Dict(img_dict), self.out);
                    self.out.extend_from_slice(b"\nstream\n");
                    self.out.extend_from_slice(&payload);
                    self.out.extend_from_slice(b"\nendstream\nendobj\n");
                    let mut alias = format!("MattarImg{num}");
                    while xobjects.contains_key(&alias) {
                        alias.push('_');
                    }
                    let img_ref = CosValue::Ref(num, 0);
                    xobjects.insert(alias.clone(), img_ref.clone());
                    replaced_xobjects.insert(alias.clone(), img_ref);
                    calls.push((span, alias));
                }
                continue;
            }
            let SceneNode::Group(g) = child.as_ref() else {
                local.root.children.push(child.clone());
                continue;
            };
            let Some(meta) = &g.form_meta else {
                local.root.children.push(child.clone());
                continue;
            };
            if !self.form_subtree_needs_rewrite(g) {
                continue;
            }
            let form = self
                .reader
                .read_object(self.pdf, meta.form_obj_num)
                .ok_or_else(|| PdfError::InvalidPdf("Missing Form XObject".into()))?;
            let content = self.reader.decode_content_stream(self.pdf, &form)?;
            let mut dict = form
                .as_dict()
                .ok_or_else(|| PdfError::InvalidPdf("Form XObject missing dictionary".into()))?
                .clone();
            let had_own_resources = dict.contains_key("Resources");
            let inherited = dict
                .get("Resources")
                .and_then(|v| self.reader.resolve(self.pdf, v))
                .and_then(|v| v.into_dict())
                .unwrap_or_else(|| self.original_resources_for_group(group, resources).clone());
            let mut inner_res = inherited.clone();
            let (edited, child_changed) = self.rewrite(
                g,
                &content,
                &mut inner_res,
                crop,
                rotate,
                !had_own_resources,
            )?;
            if !child_changed && edited == content && inner_res == inherited {
                continue;
            }
            any_child_changed = true;
            let num = *self.next;
            *self.next += 1;
            dict.remove("DecodeParms");
            if self.strip_redaction_keys {
                dict.remove("AF");
                dict.remove("AA");
            }
            let payload: Cow<'_, [u8]> = if self.compression == StreamCompression::Fast
                && edited.len() <= INCREMENTAL_FLATE_MIN_STREAM_BYTES
            {
                dict.remove("Filter");
                Cow::Borrowed(&edited)
            } else if let Some(level) = self.compression.flate_level() {
                let compressed = flate_compress(&edited, level)?;
                dict.insert("Filter".into(), CosValue::Name("FlateDecode".into()));
                Cow::Owned(compressed)
            } else {
                dict.remove("Filter");
                Cow::Borrowed(&edited)
            };
            dict.insert("Length".into(), CosValue::Int(payload.len() as i64));
            if let (Some(obj_remap), Some(xref_offsets)) = (
                self.obj_remap.as_deref_mut(),
                self.xref_offsets.as_deref_mut(),
            ) {
                dict.remove("Resources");
                dict = match remap_and_copy_value_with_exclusions(
                    &CosValue::Dict(std::mem::take(&mut dict)),
                    self.reader,
                    self.pdf,
                    obj_remap,
                    self.next,
                    xref_offsets,
                    self.out,
                    self.excluded_objects,
                    self.strip_redaction_keys,
                ) {
                    CosValue::Dict(remapped_dict) => remapped_dict,
                    _ => BTreeMap::new(),
                };
                if had_own_resources || !inner_res.is_empty() {
                    dict.insert("Resources".into(), CosValue::Dict(inner_res));
                }
            } else if inner_res != inherited {
                if !had_own_resources {
                    // Materializing inherited resources must not introduce a back-reference
                    // to the original unredacted Form through its parent XObject dictionary.
                    let mut objects = self.dictionary(&inner_res, "XObject");
                    let inherited_objects = self.dictionary(&inherited, "XObject");
                    objects.retain(|name, value| {
                        inherited_objects.get(name) != Some(value)
                            || g.children.iter().any(|c| match c.as_ref() {
                                SceneNode::Image(i) => i.xobject_name == *name,
                                SceneNode::Group(child) => child
                                    .form_meta
                                    .as_ref()
                                    .is_some_and(|m| m.xobject_name == *name),
                                _ => false,
                            })
                    });
                    inner_res.insert("XObject".into(), CosValue::Dict(objects));
                }
                dict.insert("Resources".into(), CosValue::Dict(inner_res));
            }
            self.offsets.push((
                num,
                (self.base_offset + self.out.len()).saturating_sub(self.header_offset),
            ));
            writeln!(self.out, "{num} 0 obj").expect("Vec write");
            write_cos_value(&CosValue::Dict(dict), self.out);
            self.out.extend_from_slice(b"\nstream\n");
            self.out.extend_from_slice(&payload);
            self.out.extend_from_slice(b"\nendstream\nendobj\n");
            let use_count = remaining.get_mut(&meta.xobject_name).ok_or_else(|| {
                PdfError::InvalidPdf("Form XObject reference count missing".into())
            })?;
            *use_count -= 1;
            let form_ref = CosValue::Ref(num, 0);
            if *use_count == 0 {
                xobjects.insert(meta.xobject_name.clone(), form_ref.clone());
                replaced_xobjects.insert(meta.xobject_name.clone(), form_ref);
            } else {
                let mut alias = format!("MattarForm{num}");
                while xobjects.contains_key(&alias) {
                    alias.push('_');
                }
                xobjects.insert(alias.clone(), form_ref.clone());
                replaced_xobjects.insert(alias.clone(), form_ref);
                calls.push((meta.do_op_span, alias));
            }
        }
        let mut added_fonts: HashMap<String, CosValue> = HashMap::new();
        let mut added_ext_gs: HashMap<String, CosValue> = HashMap::new();
        let (spliced, changed) = if self.underlay {
            let spliced = SceneToPdfCompiler::suppressed_stream(&local, crop, rotate, raw, &calls);
            let changed = any_child_changed || spliced != raw;
            (spliced, changed)
        } else {
            let mut required = BTreeMap::new();
            collect_required_fallback_fonts(
                &local.root,
                &local,
                self.force_splice_promoted,
                self.layouts,
                &mut required,
            );
            if !required.is_empty() {
                for (name, font) in required {
                    if let Some(shared_id) = self
                        .shared_subset_fonts
                        .and_then(|pool| pool.lookup_emitted_obj(&font))
                    {
                        added_fonts.insert(name, CosValue::Ref(shared_id, 0));
                        continue;
                    }
                    let id = *self.next;
                    write_subset_font_with_cache(
                        font,
                        self.compression,
                        self.next,
                        self.out,
                        |num, off| {
                            self.offsets.push((
                                num,
                                (self.base_offset + off).saturating_sub(self.header_offset),
                            ))
                        },
                        self.subset_font_cache.as_deref_mut(),
                    )?;
                    added_fonts.insert(name, CosValue::Ref(id, 0));
                }
            }
            let mut ext_gstates = ExtGStateRegistry::default();
            let spliced = SceneToPdfCompiler::splice_stream(
                &local,
                crop,
                rotate,
                raw,
                self.layouts,
                self.force_splice_promoted,
                &calls,
                &mut ext_gstates,
            );
            if !ext_gstates.is_empty() {
                for (gs_name, (ca, ca_s, bm)) in ext_gstates.into_entries() {
                    let mut d = BTreeMap::new();
                    d.insert("Type".into(), CosValue::Name("ExtGState".into()));
                    d.insert("ca".into(), CosValue::Real(ca as f64 / 255.0));
                    d.insert("CA".into(), CosValue::Real(ca_s as f64 / 255.0));
                    if let Some(blend_mode) = bm {
                        d.insert("BM".into(), CosValue::Name(blend_mode.to_pdf_name().into()));
                    }
                    let id = *self.next;
                    *self.next += 1;
                    self.offsets.push((
                        id,
                        (self.base_offset + self.out.len()).saturating_sub(self.header_offset),
                    ));
                    writeln!(self.out, "{id} 0 obj").expect("Vec write");
                    write_cos_value(&CosValue::Dict(d), self.out);
                    self.out.extend_from_slice(b"\nendobj\n");
                    added_ext_gs.insert(gs_name, CosValue::Ref(id, 0));
                }
            }
            let changed = any_child_changed
                || !added_fonts.is_empty()
                || !added_ext_gs.is_empty()
                || spliced != raw;
            (spliced, changed)
        };

        let (spliced, mut changed, live_properties) =
            if self.scrub_marked_content_text && !self.underlay {
                let (scrubbed, scrubbed_changed, live_props) =
                    scrub_marked_content_text_stream(spliced);
                (scrubbed, changed || scrubbed_changed, Some(live_props))
            } else {
                (spliced, changed, None)
            };

        if group.form_meta.is_none() && self.top_level_resources_pre_remapped {
            // Fast path for cached single-page preview templates: `resources` already holds
            // pre-remapped resource references pointing into the cached PDF prefix. Merge only
            // newly replaced Form XObjects, newly added subset fonts, and newly added ExtGStates.
            if !replaced_xobjects.is_empty() {
                let mut next_xobjects = match resources.get("XObject") {
                    Some(CosValue::Dict(d)) => d.clone(),
                    _ => BTreeMap::new(),
                };
                for (xk, xv) in replaced_xobjects {
                    next_xobjects.insert(xk, xv);
                }
                resources.insert("XObject".into(), CosValue::Dict(next_xobjects));
            }
            if !added_fonts.is_empty() {
                let mut next_fonts = match resources.get("Font") {
                    Some(CosValue::Dict(d)) => d.clone(),
                    _ => BTreeMap::new(),
                };
                for (fk, fv) in added_fonts {
                    next_fonts.insert(fk, fv);
                }
                resources.insert("Font".into(), CosValue::Dict(next_fonts));
            }
            if !added_ext_gs.is_empty() {
                let mut next_gs = match resources.get("ExtGState") {
                    Some(CosValue::Dict(d)) => d.clone(),
                    _ => BTreeMap::new(),
                };
                for (gk, gv) in added_ext_gs {
                    next_gs.insert(gk, gv);
                }
                resources.insert("ExtGState".into(), CosValue::Dict(next_gs));
            }
        } else if self.obj_remap.is_some() && self.xref_offsets.is_some() {
            if changed
                || group.form_meta.is_none()
                || (self.scrub_marked_content_text && resources.contains_key("Properties"))
            {
                let orig_resources = std::mem::take(resources);
                let orig_fonts = self.dictionary(&orig_resources, "Font");
                let orig_gs = self.dictionary(&orig_resources, "ExtGState");
                let obj_remap = self.obj_remap.as_deref_mut().expect("checked");
                let xref_offsets = self.xref_offsets.as_deref_mut().expect("checked");

                for (k, v) in &orig_resources {
                    if matches!(k.as_str(), "XObject" | "Font" | "ExtGState")
                        || (self.scrub_marked_content_text && k == "Properties")
                    {
                        continue;
                    }
                    resources.insert(
                        k.clone(),
                        remap_and_copy_value_with_exclusions(
                            v,
                            self.reader,
                            self.pdf,
                            obj_remap,
                            self.next,
                            xref_offsets,
                            self.out,
                            self.excluded_objects,
                            self.strip_redaction_keys,
                        ),
                    );
                }

                if filter_inherited_xobjects || self.prune_unreferenced_xobjects {
                    let live_xobjects = collect_live_do_xobjects(&spliced);
                    xobjects.retain(|name, _| live_xobjects.contains(name));
                }
                if let Some(live_props) = &live_properties {
                    if let Some(props_val) = orig_resources.get("Properties") {
                        if let Some(sanitized) = sanitize_properties_resource(
                            props_val,
                            live_props,
                            !xobjects.is_empty(),
                            self.reader,
                            self.pdf,
                            obj_remap,
                            self.next,
                            xref_offsets,
                            self.out,
                            self.excluded_objects,
                            self.strip_redaction_keys,
                        ) {
                            resources.insert("Properties".into(), sanitized);
                        }
                        changed = true;
                    }
                }
                if !xobjects.is_empty() {
                    let mut next_xobjects = BTreeMap::new();
                    for (xk, xv) in xobjects {
                        if let Some(new_ref) = replaced_xobjects.get(&xk) {
                            next_xobjects.insert(xk, new_ref.clone());
                        } else {
                            next_xobjects.insert(
                                xk,
                                remap_and_copy_value_with_exclusions(
                                    &xv,
                                    self.reader,
                                    self.pdf,
                                    obj_remap,
                                    self.next,
                                    xref_offsets,
                                    self.out,
                                    self.excluded_objects,
                                    self.strip_redaction_keys,
                                ),
                            );
                        }
                    }
                    resources.insert("XObject".into(), CosValue::Dict(next_xobjects));
                }

                if added_fonts.is_empty() {
                    if let Some(v) = orig_resources.get("Font") {
                        resources.insert(
                            "Font".into(),
                            remap_and_copy_value_with_exclusions(
                                v,
                                self.reader,
                                self.pdf,
                                obj_remap,
                                self.next,
                                xref_offsets,
                                self.out,
                                self.excluded_objects,
                                self.strip_redaction_keys,
                            ),
                        );
                    }
                } else {
                    let mut next_fonts = BTreeMap::new();
                    for (fk, fv) in orig_fonts {
                        next_fonts.insert(
                            fk,
                            remap_and_copy_value_with_exclusions(
                                &fv,
                                self.reader,
                                self.pdf,
                                obj_remap,
                                self.next,
                                xref_offsets,
                                self.out,
                                self.excluded_objects,
                                self.strip_redaction_keys,
                            ),
                        );
                    }
                    for (fk, fv) in added_fonts {
                        next_fonts.insert(fk, fv);
                    }
                    resources.insert("Font".into(), CosValue::Dict(next_fonts));
                }

                if added_ext_gs.is_empty() {
                    if let Some(v) = orig_resources.get("ExtGState") {
                        resources.insert(
                            "ExtGState".into(),
                            remap_and_copy_value_with_exclusions(
                                v,
                                self.reader,
                                self.pdf,
                                obj_remap,
                                self.next,
                                xref_offsets,
                                self.out,
                                self.excluded_objects,
                                self.strip_redaction_keys,
                            ),
                        );
                    }
                } else {
                    let mut next_gs = BTreeMap::new();
                    for (gk, gv) in orig_gs {
                        next_gs.insert(
                            gk,
                            remap_and_copy_value_with_exclusions(
                                &gv,
                                self.reader,
                                self.pdf,
                                obj_remap,
                                self.next,
                                xref_offsets,
                                self.out,
                                self.excluded_objects,
                                self.strip_redaction_keys,
                            ),
                        );
                    }
                    for (gk, gv) in added_ext_gs {
                        next_gs.insert(gk, gv);
                    }
                    resources.insert("ExtGState".into(), CosValue::Dict(next_gs));
                }
            }
        } else {
            if xobjects != self.dictionary(resources, "XObject") {
                resources.insert("XObject".into(), CosValue::Dict(xobjects));
            }
            if !added_fonts.is_empty() {
                let mut fonts = self.dictionary(resources, "Font");
                fonts.extend(added_fonts);
                resources.insert("Font".into(), CosValue::Dict(fonts));
            }
            if !added_ext_gs.is_empty() {
                let mut ext_gs = self.dictionary(resources, "ExtGState");
                ext_gs.extend(added_ext_gs);
                resources.insert("ExtGState".into(), CosValue::Dict(ext_gs));
            }
        }
        Ok((spliced, changed))
    }

    fn form_subtree_needs_rewrite(&self, group: &GroupNode) -> bool {
        form_subtree_needs_rewrite(self.scene, group, self.force_splice_promoted, self.underlay)
    }

    fn dictionary(
        &self,
        resources: &BTreeMap<String, CosValue>,
        key: &str,
    ) -> BTreeMap<String, CosValue> {
        resources
            .get(key)
            .and_then(|v| self.reader.resolve(self.pdf, v))
            .and_then(|v| v.into_dict())
            .unwrap_or_default()
    }
}

const HEX_UPPER: &[u8; 16] = b"0123456789ABCDEF";

#[inline]
fn push_hex_bytes(bytes: &[u8], out: &mut Vec<u8>) {
    out.reserve(bytes.len() * 2);
    for &byte in bytes {
        out.push(HEX_UPPER[(byte >> 4) as usize]);
        out.push(HEX_UPPER[(byte & 0x0F) as usize]);
    }
}

#[inline]
fn is_pdf_ws_or_delim(b: u8) -> bool {
    matches!(
        b,
        0x00 | b'\t'
            | b'\n'
            | 0x0C
            | b'\r'
            | b' '
            | b'('
            | b')'
            | b'<'
            | b'>'
            | b'['
            | b']'
            | b'{'
            | b'}'
            | b'/'
            | b'%'
    )
}

fn next_operator_is_et(tail: &[u8]) -> bool {
    let mut lex = crate::pdf::cos::Lexer::new(tail, 0);
    lex.skip_ws_and_comments();
    let rest = &tail[lex.pos..];
    rest.starts_with(b"ET") && rest.get(2).is_none_or(|&b| is_pdf_ws_or_delim(b))
}

fn scan_content_gap_operators(between: &[u8], mut allow_op: impl FnMut(&[u8]) -> bool) -> bool {
    let mut lex = crate::pdf::cos::Lexer::new(between, 0);
    while lex.pos < between.len() {
        lex.skip_ws_and_comments();
        if lex.pos >= between.len() {
            break;
        }
        let b = between[lex.pos];
        if b == b'\'' || b == b'"' {
            return false;
        }
        if matches!(
            b,
            b'(' | b'<' | b'[' | b'/' | b'+' | b'-' | b'.' | b'0'..=b'9'
        ) {
            if !lex.skip_content_object() {
                return false;
            }
            continue;
        }
        let Some(op) = lex.read_keyword_bytes() else {
            return false;
        };
        if !allow_op(op) {
            return false;
        }
    }
    true
}

fn can_coalesce_removed_span_gap(between: &[u8]) -> bool {
    scan_content_gap_operators(between, |op| {
        !matches!(
            op,
            b"Tj"
                | b"TJ"
                | b"'"
                | b"\""
                | b"BT"
                | b"ET"
                | b"q"
                | b"Q"
                | b"Do"
                | b"BI"
                | b"ID"
                | b"EI"
        )
    })
}

fn can_coalesce_shift_text_gap(between: &[u8], allow_line_move: bool) -> bool {
    scan_content_gap_operators(between, |op| match op {
        b"Td" | b"TD" | b"T*" => allow_line_move,
        b"Tc" | b"Tw" | b"Tz" | b"TL" | b"Tf" | b"Tr" | b"Ts" => true,
        _ => false,
    })
}

fn should_elide_shift_text_restore(
    edits: &[StreamEdit<'_>],
    run_end_idx: usize,
    span_end: usize,
    raw_content: &[u8],
) -> bool {
    let next_edit = edits[run_end_idx + 1..].iter().find(|next| {
        let (ns, ne) = next.span();
        ns >= span_end && (next.is_insert() || ns < ne) && ne <= raw_content.len()
    });
    if let Some(next) = next_edit {
        let (next_s, _) = next.span();
        return next_operator_is_et(&raw_content[span_end..next_s]);
    }
    next_operator_is_et(&raw_content[span_end..])
}

fn approx_eq_matrix(a: PdfMatrix, b: PdfMatrix, tol: f32) -> bool {
    approx_eq_f32(a.a, b.a, tol)
        && approx_eq_f32(a.b, b.b, tol)
        && approx_eq_f32(a.c, b.c, tol)
        && approx_eq_f32(a.d, b.d, tol)
        && approx_eq_f32(a.e, b.e, tol)
        && approx_eq_f32(a.f, b.f, tol)
}

fn is_removed_text_edit(edit: &StreamEdit<'_>) -> bool {
    match edit {
        StreamEdit::RemoveOwnedSpan { .. } => true,
        StreamEdit::RemoveSpan { removed } => removed.is_text_show,
        _ => false,
    }
}

fn should_elide_removed_span_restore(
    edits: &[StreamEdit<'_>],
    idx: usize,
    span_end: usize,
    show_op_kind: crate::scene::ShowOpKind,
    raw_content: &[u8],
) -> bool {
    if show_op_kind == crate::scene::ShowOpKind::DoubleQuote {
        return false;
    }
    let next_edit = edits[idx + 1..].iter().find(|next| {
        let (ns, ne) = next.span();
        ns >= span_end && (next.is_insert() || ns < ne) && ne <= raw_content.len()
    });
    if let Some(next) = next_edit {
        let (next_s, _) = next.span();
        if next_operator_is_et(&raw_content[span_end..next_s]) {
            return true;
        }
        if is_removed_text_edit(next)
            && can_coalesce_removed_span_gap(&raw_content[span_end..next_s])
        {
            return true;
        }
        return false;
    }
    next_operator_is_et(&raw_content[span_end..])
}

fn emit_restore_text_state(state: &TextStateSnapshot, matrix: PdfMatrix, out: &mut Vec<u8>) {
    write_pdf_name(
        crate::text::font::strip_form_font_prefix(&state.font_key),
        out,
    );
    let _ = write!(
        out,
        " {:.4} Tf\n{:.4} Tc\n{:.4} Tw\n{:.4} Tz\n{:.4} TL\n{} Tr\n{:.4} Ts\n{:.5} {:.5} {:.5} {:.5} {:.4} {:.4} Tm\n",
        state.font_size_pt,
        state.char_spacing,
        state.word_spacing,
        state.horiz_scale_pct,
        state.leading,
        state.text_render_mode,
        state.text_rise,
        matrix.a,
        matrix.b,
        matrix.c,
        matrix.d,
        matrix.e,
        matrix.f
    );
}

/// Restores text state, `T_lm` (`line_matrix_after`), AND `T_m` (`text_matrix_after`)
/// independently. `Tm` restores `T_lm` so subsequent `Td`/`TD`/`T*` siblings stay pixel-locked;
/// when a direct show-op follows (`has_following_direct_show`), emits `[() <tj> ()] TJ` which
/// advances ONLY `T_m` to `text_matrix_after` while leaving `T_lm` untouched (ISO 32000-1 §9.4.4).
fn emit_restore_text_state_dual(
    state: &TextStateSnapshot,
    line_matrix_after: PdfMatrix,
    text_matrix_after: PdfMatrix,
    has_following_direct_show: bool,
    out: &mut Vec<u8>,
) {
    emit_restore_text_state(state, line_matrix_after, out);
    if !has_following_direct_show {
        return;
    }
    let de = text_matrix_after.e - line_matrix_after.e;
    let df = text_matrix_after.f - line_matrix_after.f;
    if de.hypot(df) <= 1e-4 {
        return;
    }
    let axis_sq =
        line_matrix_after.a * line_matrix_after.a + line_matrix_after.b * line_matrix_after.b;
    if axis_sq <= 1e-8 || !axis_sq.is_finite() {
        return;
    }
    let dx = (de * line_matrix_after.a + df * line_matrix_after.b) / axis_sq;
    let denom = state.font_size_pt * (state.horiz_scale_pct / 100.0);
    if denom.abs() <= 1e-5 || !denom.is_finite() {
        return;
    }
    let tj = -(dx * 1000.0) / denom;
    if tj.is_finite() && tj.abs() > 1e-3 {
        let _ = writeln!(out, "[() {tj:.4} ()] TJ");
    }
}

fn quote_compensated_matrix(
    show_op_kind: crate::scene::ShowOpKind,
    text_matrix_before: PdfMatrix,
    leading: f32,
) -> PdfMatrix {
    if matches!(
        show_op_kind,
        crate::scene::ShowOpKind::Quote | crate::scene::ShowOpKind::DoubleQuote
    ) {
        PdfMatrix {
            a: 1.0,
            b: 0.0,
            c: 0.0,
            d: 1.0,
            e: 0.0,
            f: leading,
        }
        .concat(text_matrix_before)
    } else {
        text_matrix_before
    }
}

#[allow(clippy::too_many_arguments)]
fn visual_affine_to_pdf_matrix(
    orig_left: f32,
    orig_top: f32,
    scale_x: f32,
    scale_y: f32,
    dx_vis: f32,
    dy_vis: f32,
    crop_box: [f32; 4],
    rotate_deg: i32,
) -> PdfMatrix {
    let map_pt = |px: f32, py: f32| -> (f32, f32) {
        let (vx, vy) = pdf_point_to_visual(px, py, crop_box, rotate_deg);
        let vx2 = orig_left + dx_vis + (vx - orig_left) * scale_x;
        let vy2 = orig_top + dy_vis + (vy - orig_top) * scale_y;
        visual_point_to_pdf(vx2, vy2, crop_box, rotate_deg)
    };
    let (ox, oy) = map_pt(0.0, 0.0);
    let (ux, uy) = map_pt(1.0, 0.0);
    let (vx, vy) = map_pt(0.0, 1.0);
    PdfMatrix {
        a: ux - ox,
        b: uy - oy,
        c: vx - ox,
        d: vy - oy,
        e: ox,
        f: oy,
    }
}

fn compute_shifted_text_matrix(
    op_span: &TextOpSpan,
    crop_box: [f32; 4],
    rotate_deg: i32,
    flow_dy_pt: f32,
) -> PdfMatrix {
    let (p0x, p0y) = visual_point_to_pdf(0.0, 0.0, crop_box, rotate_deg);
    let (p1x, p1y) = visual_point_to_pdf(0.0, flow_dy_pt, crop_box, rotate_deg);
    let dx_page = p1x - p0x;
    let dy_page = p1y - p0y;
    let (dx_local, dy_local) = if let Some(inv) = invert_matrix(op_span.ctm_before) {
        (
            dx_page * inv.a + dy_page * inv.c,
            dx_page * inv.b + dy_page * inv.d,
        )
    } else {
        (dx_page, dy_page)
    };
    let base_matrix = quote_compensated_matrix(
        op_span.show_op_kind,
        op_span.text_matrix_before,
        op_span.text_state_after.leading,
    );
    base_matrix.concat(PdfMatrix {
        a: 1.0,
        b: 0.0,
        c: 0.0,
        d: 1.0,
        e: dx_local,
        f: dy_local,
    })
}

fn emit_shift_text_op(
    op_span: &TextOpSpan,
    raw_op_bytes: &[u8],
    crop_box: [f32; 4],
    rotate_deg: i32,
    flow_dy_pt: f32,
    out: &mut Vec<u8>,
) {
    let shifted_matrix = compute_shifted_text_matrix(op_span, crop_box, rotate_deg, flow_dy_pt);
    out.push(b'\n');
    emit_restore_text_state(&op_span.text_state_after, shifted_matrix, out);
    out.extend_from_slice(raw_op_bytes);
    out.push(b'\n');
    emit_restore_text_state_dual(
        &op_span.text_state_after,
        op_span.line_matrix_after,
        op_span.text_matrix_after,
        op_span.has_following_direct_show,
        out,
    );
}

fn approx_eq_f32(a: f32, b: f32, tol: f32) -> bool {
    if a == b || (a.is_nan() && b.is_nan()) {
        return true;
    }
    (a - b).abs() <= tol
}

#[allow(clippy::too_many_arguments)]
fn emit_transform_graphic_op(
    ctm_before: PdfMatrix,
    raw_op_bytes: &[u8],
    crop_box: [f32; 4],
    rotate_deg: i32,
    orig_left: f32,
    orig_top: f32,
    scale_x: f32,
    scale_y: f32,
    dx_vis: f32,
    dy_vis: f32,
    out: &mut Vec<u8>,
) {
    if dx_vis.abs() <= 1e-4
        && dy_vis.abs() <= 1e-4
        && (scale_x - 1.0).abs() <= 1e-4
        && (scale_y - 1.0).abs() <= 1e-4
    {
        out.extend_from_slice(raw_op_bytes);
        return;
    }
    let m_page = visual_affine_to_pdf_matrix(
        orig_left, orig_top, scale_x, scale_y, dx_vis, dy_vis, crop_box, rotate_deg,
    );
    let local_xform = if let Some(inv) = invert_matrix(ctm_before) {
        ctm_before.concat(m_page).concat(inv)
    } else {
        m_page
    };
    out.extend_from_slice(b"\nq\n");
    out.extend_from_slice(
        format!(
            "{:.9} {:.9} {:.9} {:.9} {:.7} {:.7} cm\n",
            local_xform.a,
            local_xform.b,
            local_xform.c,
            local_xform.d,
            local_xform.e,
            local_xform.f
        )
        .as_bytes(),
    );
    out.extend_from_slice(raw_op_bytes);
    out.extend_from_slice(b"\nQ\n");
}

fn emit_shift_graphic_op(
    ctm_before: PdfMatrix,
    raw_op_bytes: &[u8],
    crop_box: [f32; 4],
    rotate_deg: i32,
    dx_vis: f32,
    dy_vis: f32,
    out: &mut Vec<u8>,
) {
    if dx_vis.abs() <= 1e-4 && dy_vis.abs() <= 1e-4 {
        out.extend_from_slice(raw_op_bytes);
        return;
    }
    let (p0x, p0y) = visual_point_to_pdf(0.0, 0.0, crop_box, rotate_deg);
    let (p1x, p1y) = visual_point_to_pdf(dx_vis, dy_vis, crop_box, rotate_deg);
    let dx_page = p1x - p0x;
    let dy_page = p1y - p0y;
    let (dx_local, dy_local) = if let Some(inv) = invert_matrix(ctm_before) {
        (
            dx_page * inv.a + dy_page * inv.c,
            dx_page * inv.b + dy_page * inv.d,
        )
    } else {
        (dx_page, dy_page)
    };
    out.extend_from_slice(b"\nq\n");
    let _ = writeln!(out, "1 0 0 1 {dx_local:.4} {dy_local:.4} cm");
    out.extend_from_slice(raw_op_bytes);
    out.extend_from_slice(b"\nQ\n");
}

fn is_identity_matrix(m: PdfMatrix) -> bool {
    (m.a - 1.0).abs() < 1e-4
        && m.b.abs() < 1e-4
        && m.c.abs() < 1e-4
        && (m.d - 1.0).abs() < 1e-4
        && m.e.abs() < 1e-4
        && m.f.abs() < 1e-4
}

fn invert_matrix(m: PdfMatrix) -> Option<PdfMatrix> {
    let det = m.a * m.d - m.b * m.c;
    if det.abs() < 1e-7 || !det.is_finite() {
        return None;
    }
    let inv_det = 1.0 / det;
    Some(PdfMatrix {
        a: m.d * inv_det,
        b: -m.b * inv_det,
        c: -m.c * inv_det,
        d: m.a * inv_det,
        e: (m.c * m.f - m.d * m.e) * inv_det,
        f: (m.b * m.e - m.a * m.f) * inv_det,
    })
}

/// Builds a self-contained 1-page PDF preserving exact `/MediaBox`, `/CropBox`, `/Rotate`, and
/// recursively cloning ALL inherited & direct `/Resources` (fonts, font streams, ToUnicode CMaps,
/// Image & nested Form XObjects with their `/Resources`, ExtGState, ColorSpace, Pattern, Shading).
fn collect_promoted_text_rects(
    group: &GroupNode,
    promoted_ids: &HashSet<String>,
) -> Vec<crate::scene::PdfRect> {
    let mut out = Vec::new();
    for child in &group.children {
        match child.as_ref() {
            SceneNode::Group(g) => out.extend(collect_promoted_text_rects(g, promoted_ids)),
            SceneNode::TextFrame(tf) if promoted_ids.contains(&tf.id) => {
                out.push(tf.bounds_pt);
            }
            _ => {}
        }
    }
    out
}

fn split_overlapping_annots(
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    page: &ResolvedPage,
    promoted_rects: &[crate::scene::PdfRect],
) -> (Vec<CosValue>, Vec<CosValue>) {
    if promoted_rects.is_empty() || page.obj_num == 0 {
        return (Vec::new(), Vec::new());
    }
    let Some(orig_page) = reader.read_object(pdf_slice, page.obj_num) else {
        return (Vec::new(), Vec::new());
    };
    let Some(orig_dict) = orig_page.as_dict() else {
        return (Vec::new(), Vec::new());
    };
    let Some(annots_raw) = orig_dict.get("Annots") else {
        return (Vec::new(), Vec::new());
    };
    let resolved_annots = reader
        .resolve(pdf_slice, annots_raw)
        .unwrap_or_else(|| annots_raw.clone());
    let Some(items) = resolved_annots.as_array() else {
        return (Vec::new(), Vec::new());
    };

    let mut underlay = Vec::with_capacity(items.len());
    let mut overlay = Vec::new();
    for item in items {
        let mut is_overlay = false;
        if let Some(annot_obj) = reader.resolve(pdf_slice, item) {
            if let Some(adict) = annot_obj.as_dict() {
                let subtype = adict
                    .get("Subtype")
                    .and_then(|v| v.as_name())
                    .unwrap_or("Highlight");
                let visual_annot = matches!(
                    subtype,
                    "Highlight"
                        | "Underline"
                        | "Squiggly"
                        | "StrikeOut"
                        | "Stamp"
                        | "Ink"
                        | "Square"
                        | "Circle"
                        | "Polygon"
                        | "PolyLine"
                        | "FreeText"
                        | "Watermark"
                        | "Line"
                );
                if visual_annot {
                    if let Ok(Some(rect)) = annotation_visual_bounds(
                        reader,
                        pdf_slice,
                        adict,
                        page.crop_box,
                        page.rotate_deg,
                    ) {
                        let annot_rect = crate::scene::PdfRect {
                            left: rect.left - 1.0,
                            top: rect.top - 1.0,
                            right: rect.right + 1.0,
                            bottom: rect.bottom + 1.0,
                        };
                        is_overlay = promoted_rects.iter().any(|r| {
                            annot_rect.left < r.right
                                && annot_rect.right > r.left
                                && annot_rect.top < r.bottom
                                && annot_rect.bottom > r.top
                        });
                    }
                }
            }
        }
        if is_overlay {
            overlay.push(item.clone());
        } else {
            underlay.push(item.clone());
        }
    }
    (underlay, overlay)
}

enum SinglePageContent<'a> {
    RewriteForms {
        scene: &'a PageScene,
        raw_content: &'a [u8],
        layouts: &'a HashMap<String, Arc<ShapedTextLayout>>,
        underlay: bool,
    },
    RawStream(&'a [u8]),
}

fn emit_single_page_catalog_and_pages(
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    obj_remap: &mut HashMap<u32, u32>,
    next_obj_num: &mut u32,
    xref_offsets: &mut HashMap<u32, usize>,
    out: &mut Vec<u8>,
) {
    // 2 = Pages
    xref_offsets.insert(2, out.len());
    out.extend_from_slice(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");

    // 1 = Catalog (cloning catalog-level OCProperties and OutputIntents when present so
    // optional content layers and color intents render identically on the 1-page preview path)
    let mut catalog_dict = BTreeMap::new();
    catalog_dict.insert("Type".to_string(), CosValue::Name("Catalog".to_string()));
    catalog_dict.insert("Pages".to_string(), CosValue::Ref(2, 0));

    if let Some(orig_catalog) = reader
        .trailer()
        .get("Root")
        .and_then(|root| reader.resolve(pdf_slice, root))
        .and_then(|v| v.into_dict())
    {
        for key in ["OCProperties", "OutputIntents"] {
            if let Some(val) = orig_catalog.get(key) {
                let remapped = remap_and_copy_value(
                    val,
                    reader,
                    pdf_slice,
                    obj_remap,
                    next_obj_num,
                    xref_offsets,
                    out,
                );
                catalog_dict.insert(key.to_string(), remapped);
            }
        }
    }

    xref_offsets.insert(1, out.len());
    out.extend_from_slice(b"1 0 obj\n");
    write_cos_value(&CosValue::Dict(catalog_dict), out);
    out.extend_from_slice(b"\nendobj\n");
}

fn build_preview_page_template(
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    resolved: &ResolvedPage,
) -> PreviewPageTemplate {
    let mut prefix_bytes = Vec::with_capacity(8192);
    prefix_bytes.extend_from_slice(b"%PDF-1.4\n");

    let mut next_obj_num: u32 = 5;
    let mut xref_offsets: HashMap<u32, usize> = HashMap::new();
    let mut obj_remap: HashMap<u32, u32> = HashMap::new();
    if resolved.obj_num > 0 {
        obj_remap.insert(resolved.obj_num, 3);
    }

    emit_single_page_catalog_and_pages(
        reader,
        pdf_slice,
        &mut obj_remap,
        &mut next_obj_num,
        &mut xref_offsets,
        &mut prefix_bytes,
    );

    // Pre-remap all unmodified page resources into `prefix_bytes`.
    // For Font, XObject, and ExtGState, materialize direct sub-dictionaries so subsequent
    // edits can merge added fonts, replaced Form XObjects, or ExtGStates in O(1) without
    // re-lexing or re-remapping unmodified entries.
    let mut remapped_resources = BTreeMap::new();
    for (k, v) in &resolved.resources {
        if matches!(k.as_str(), "Font" | "XObject" | "ExtGState") {
            if let Some(sub_dict) = reader.resolve(pdf_slice, v).and_then(|val| val.into_dict()) {
                let mut remapped_sub = BTreeMap::new();
                for (sk, sv) in &sub_dict {
                    remapped_sub.insert(
                        sk.clone(),
                        remap_and_copy_value(
                            sv,
                            reader,
                            pdf_slice,
                            &mut obj_remap,
                            &mut next_obj_num,
                            &mut xref_offsets,
                            &mut prefix_bytes,
                        ),
                    );
                }
                remapped_resources.insert(k.clone(), CosValue::Dict(remapped_sub));
                continue;
            }
        }
        remapped_resources.insert(
            k.clone(),
            remap_and_copy_value(
                v,
                reader,
                pdf_slice,
                &mut obj_remap,
                &mut next_obj_num,
                &mut xref_offsets,
                &mut prefix_bytes,
            ),
        );
    }

    // Pre-remap unmodified page attributes (`Annots`, `Group`, `UserUnit`, boxes).
    let mut remapped_page_attrs = BTreeMap::new();
    if resolved.obj_num > 0 {
        if let Some(orig_page) = reader.read_object(pdf_slice, resolved.obj_num) {
            if let Some(orig_dict) = orig_page.as_dict() {
                for key in [
                    "Annots", "Group", "UserUnit", "TrimBox", "BleedBox", "ArtBox",
                ] {
                    if let Some(val) = orig_dict.get(key) {
                        let remapped = remap_and_copy_value(
                            val,
                            reader,
                            pdf_slice,
                            &mut obj_remap,
                            &mut next_obj_num,
                            &mut xref_offsets,
                            &mut prefix_bytes,
                        );
                        remapped_page_attrs.insert(key.to_string(), remapped);
                    }
                }
            }
        }
    }

    PreviewPageTemplate {
        prefix_bytes,
        obj_remap,
        xref_offsets,
        next_obj_num,
        remapped_resources,
        remapped_page_attrs,
    }
}

#[allow(clippy::too_many_arguments)]
fn rewrite_single_page_forms(
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    resolved: &ResolvedPage,
    scene: &PageScene,
    raw_content: &[u8],
    layouts: &HashMap<String, Arc<ShapedTextLayout>>,
    underlay: bool,
    compression: StreamCompression,
    next_obj_num: &mut u32,
    out: &mut Vec<u8>,
    obj_remap: &mut HashMap<u32, u32>,
    xref_offsets: &mut HashMap<u32, usize>,
    subset_font_cache: Option<&mut SubsetFontCache>,
    top_level_resources_pre_remapped: bool,
    original_top_level_resources: Option<&BTreeMap<String, CosValue>>,
    resources: &mut BTreeMap<String, CosValue>,
) -> PdfResult<Vec<u8>> {
    let mut compiler_offsets: Vec<(u32, usize)> = Vec::new();
    let empty_exclusions = HashSet::new();
    let mut subset_font_cache = subset_font_cache;
    let mut shared_subset_fonts = SharedSubsetFontPool::default();
    if !underlay {
        shared_subset_fonts.collect_scene(scene, false, layouts);
        shared_subset_fonts.emit_all(
            compression,
            next_obj_num,
            out,
            |num, off| {
                xref_offsets.insert(num, off);
            },
            subset_font_cache.as_deref_mut(),
        )?;
    }
    let (rewritten_stream, _) = FormCompiler {
        reader,
        pdf: pdf_slice,
        scene,
        layouts,
        force_splice_promoted: false,
        underlay,
        prune_unreferenced_xobjects: false,
        strip_redaction_keys: false,
        scrub_marked_content_text: false,
        compression,
        next: next_obj_num,
        offsets: &mut compiler_offsets,
        base_offset: 0,
        header_offset: 0,
        out,
        obj_remap: Some(obj_remap),
        xref_offsets: Some(xref_offsets),
        excluded_objects: &empty_exclusions,
        subset_font_cache,
        shared_subset_fonts: (!underlay).then_some(&shared_subset_fonts),
        top_level_resources_pre_remapped,
        original_top_level_resources,
    }
    .rewrite(
        &scene.root,
        raw_content,
        resources,
        resolved.crop_box,
        resolved.rotate_deg,
        false,
    )?;
    for (obj_num, offset) in compiler_offsets {
        xref_offsets.insert(obj_num, offset);
    }
    Ok(rewritten_stream)
}

#[allow(clippy::too_many_arguments)]
fn finalize_single_page_pdf(
    resolved: &ResolvedPage,
    stream: &[u8],
    resources_value: CosValue,
    compression: StreamCompression,
    next_obj_num: &mut u32,
    xref_offsets: &mut HashMap<u32, usize>,
    out: &mut Vec<u8>,
    append_extra_page_attrs: impl FnOnce(
        &mut BTreeMap<String, CosValue>,
        &mut u32,
        &mut HashMap<u32, usize>,
        &mut Vec<u8>,
    ),
) -> PdfResult<()> {
    xref_offsets.insert(4, out.len());
    write_stream_object(out, 4, stream, "", compression)?;

    let mut page_dict = BTreeMap::new();
    page_dict.insert("Type".to_string(), CosValue::Name("Page".to_string()));
    page_dict.insert("Parent".to_string(), CosValue::Ref(2, 0));
    page_dict.insert(
        "MediaBox".to_string(),
        CosValue::Array(
            resolved
                .media_box
                .iter()
                .map(|&v| CosValue::Real(v as f64))
                .collect(),
        ),
    );
    page_dict.insert(
        "CropBox".to_string(),
        CosValue::Array(
            resolved
                .crop_box
                .iter()
                .map(|&v| CosValue::Real(v as f64))
                .collect(),
        ),
    );
    if resolved.rotate_deg != 0 {
        page_dict.insert(
            "Rotate".to_string(),
            CosValue::Int(resolved.rotate_deg as i64),
        );
    }
    page_dict.insert("Resources".to_string(), resources_value);
    page_dict.insert("Contents".to_string(), CosValue::Ref(4, 0));
    append_extra_page_attrs(&mut page_dict, next_obj_num, xref_offsets, out);

    xref_offsets.insert(3, out.len());
    out.extend_from_slice(b"3 0 obj\n");
    write_cos_value(&CosValue::Dict(page_dict), out);
    out.extend_from_slice(b"\nendobj\n");

    let xref_offset = out.len();
    let final_next_obj_num = *next_obj_num;
    let _ = write!(out, "xref\n0 {final_next_obj_num}\n0000000000 65535 f \n");
    for obj_num in 1..final_next_obj_num {
        if let Some(&off) = xref_offsets.get(&obj_num) {
            let _ = writeln!(out, "{off:010} 00000 n ");
        } else {
            out.extend_from_slice(b"0000000000 65535 f \n");
        }
    }
    let _ = write!(
        out,
        "trailer\n<< /Size {final_next_obj_num} /Root 1 0 R >>\nstartxref\n{xref_offset}\n%%EOF\n"
    );
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn build_single_page_pdf_from_template(
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    resolved: &ResolvedPage,
    template: &PreviewPageTemplate,
    content: SinglePageContent<'_>,
    annots_override: Option<Vec<CosValue>>,
    compression: StreamCompression,
    subset_font_cache: Option<&mut SubsetFontCache>,
) -> PdfResult<Vec<u8>> {
    let extra_capacity = match &content {
        SinglePageContent::RewriteForms { raw_content, .. } => raw_content.len() + 4096,
        SinglePageContent::RawStream(content_stream) => content_stream.len() + 2048,
    };
    let mut out = Vec::with_capacity(template.prefix_bytes.len() + extra_capacity);
    out.extend_from_slice(&template.prefix_bytes);

    let mut next_obj_num = template.next_obj_num;
    let mut xref_offsets = template.xref_offsets.clone();
    let mut obj_remap = template.obj_remap.clone();

    let (stream, resources_value): (std::borrow::Cow<'_, [u8]>, CosValue) = match content {
        SinglePageContent::RewriteForms {
            scene,
            raw_content,
            layouts,
            underlay,
        } => {
            let mut resources = template.remapped_resources.clone();
            let rewritten_stream = rewrite_single_page_forms(
                reader,
                pdf_slice,
                resolved,
                scene,
                raw_content,
                layouts,
                underlay,
                compression,
                &mut next_obj_num,
                &mut out,
                &mut obj_remap,
                &mut xref_offsets,
                subset_font_cache,
                true,
                Some(&resolved.resources),
                &mut resources,
            )?;
            (
                std::borrow::Cow::Owned(rewritten_stream),
                CosValue::Dict(resources),
            )
        }
        SinglePageContent::RawStream(content_stream) => {
            let resources = if content_stream.is_empty() {
                CosValue::Dict(BTreeMap::new())
            } else {
                CosValue::Dict(template.remapped_resources.clone())
            };
            (std::borrow::Cow::Borrowed(content_stream), resources)
        }
    };

    finalize_single_page_pdf(
        resolved,
        &stream,
        resources_value,
        compression,
        &mut next_obj_num,
        &mut xref_offsets,
        &mut out,
        |page_dict, next_obj_num, xref_offsets, out| {
            for (k, v) in &template.remapped_page_attrs {
                if k == "Annots" && annots_override.is_some() {
                    continue;
                }
                page_dict.insert(k.clone(), v.clone());
            }
            if let Some(ref custom_annots) = annots_override {
                if !custom_annots.is_empty() {
                    let remapped = remap_and_copy_value(
                        &CosValue::Array(custom_annots.clone()),
                        reader,
                        pdf_slice,
                        &mut obj_remap,
                        next_obj_num,
                        xref_offsets,
                        out,
                    );
                    page_dict.insert("Annots".to_string(), remapped);
                }
            }
        },
    )?;
    Ok(out)
}

fn build_single_page_pdf(
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    resolved: &ResolvedPage,
    content: SinglePageContent<'_>,
    annots_override: Option<Vec<CosValue>>,
    compression: StreamCompression,
    subset_font_cache: Option<&mut SubsetFontCache>,
) -> PdfResult<Vec<u8>> {
    let initial_capacity = match &content {
        SinglePageContent::RewriteForms { raw_content, .. } => raw_content.len() + 8192,
        SinglePageContent::RawStream(content_stream) => content_stream.len() + 4096,
    };
    let mut out = Vec::with_capacity(initial_capacity);
    out.extend_from_slice(b"%PDF-1.4\n");

    let mut next_obj_num: u32 = 5;
    let mut xref_offsets: HashMap<u32, usize> = HashMap::new();
    let mut obj_remap: HashMap<u32, u32> = HashMap::new();
    // Map original page object number to our single page object (3 0 R) so annotation `/P`
    // back-references resolve cleanly without cloning unrelated pages.
    if resolved.obj_num > 0 {
        obj_remap.insert(resolved.obj_num, 3);
    }

    // 1 = Catalog (with OCProperties / OutputIntents when present), 2 = Pages, 3 = Page, 4 = Content Stream
    emit_single_page_catalog_and_pages(
        reader,
        pdf_slice,
        &mut obj_remap,
        &mut next_obj_num,
        &mut xref_offsets,
        &mut out,
    );

    let (stream, resources_value): (std::borrow::Cow<'_, [u8]>, CosValue) = match content {
        SinglePageContent::RewriteForms {
            scene,
            raw_content,
            layouts,
            underlay,
        } => {
            let mut resources = resolved.resources.clone();
            let rewritten_stream = rewrite_single_page_forms(
                reader,
                pdf_slice,
                resolved,
                scene,
                raw_content,
                layouts,
                underlay,
                compression,
                &mut next_obj_num,
                &mut out,
                &mut obj_remap,
                &mut xref_offsets,
                subset_font_cache,
                false,
                None,
                &mut resources,
            )?;
            (
                std::borrow::Cow::Owned(rewritten_stream),
                CosValue::Dict(resources),
            )
        }
        SinglePageContent::RawStream(content_stream) => {
            let remapped_resources = if content_stream.is_empty() {
                CosValue::Dict(BTreeMap::new())
            } else {
                remap_and_copy_value(
                    &CosValue::Dict(resolved.resources.clone()),
                    reader,
                    pdf_slice,
                    &mut obj_remap,
                    &mut next_obj_num,
                    &mut xref_offsets,
                    &mut out,
                )
            };
            (
                std::borrow::Cow::Borrowed(content_stream),
                remapped_resources,
            )
        }
    };

    finalize_single_page_pdf(
        resolved,
        &stream,
        resources_value,
        compression,
        &mut next_obj_num,
        &mut xref_offsets,
        &mut out,
        |page_dict, next_obj_num, xref_offsets, out| {
            if resolved.obj_num > 0 {
                if let Some(orig_page) = reader.read_object(pdf_slice, resolved.obj_num) {
                    if let Some(orig_dict) = orig_page.as_dict() {
                        for key in [
                            "Annots", "Group", "UserUnit", "TrimBox", "BleedBox", "ArtBox",
                        ] {
                            if key == "Annots" {
                                if let Some(ref custom_annots) = annots_override {
                                    if !custom_annots.is_empty() {
                                        let remapped = remap_and_copy_value(
                                            &CosValue::Array(custom_annots.clone()),
                                            reader,
                                            pdf_slice,
                                            &mut obj_remap,
                                            next_obj_num,
                                            xref_offsets,
                                            out,
                                        );
                                        page_dict.insert("Annots".to_string(), remapped);
                                    }
                                    continue;
                                }
                            }
                            if let Some(val) = orig_dict.get(key) {
                                let remapped = remap_and_copy_value(
                                    val,
                                    reader,
                                    pdf_slice,
                                    &mut obj_remap,
                                    next_obj_num,
                                    xref_offsets,
                                    out,
                                );
                                page_dict.insert(key.to_string(), remapped);
                            }
                        }
                    }
                }
            }
        },
    )?;
    Ok(out)
}

/// Returns `true` when rendering the page faithfully depends on interactive document-Catalog
/// `AcroForm` state or page `Widget` annotations that require full-document linkage.
/// Catalog-level `OCProperties` and `OutputIntents` are cloned directly into single-page preview
/// templates and therefore do not force a full-PDF incremental preview copy.
fn requires_full_incremental_preview(
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    resolved: &ResolvedPage,
) -> bool {
    if find_last_startxref(pdf_slice).is_none() {
        return false;
    }
    let Some(catalog_obj) = reader
        .trailer()
        .get("Root")
        .and_then(|root| reader.resolve(pdf_slice, root))
    else {
        return true;
    };
    let Some(catalog) = catalog_obj.as_dict() else {
        return true;
    };
    if let Some(acro_form_val) = catalog.get("AcroForm") {
        let Some(acro_form_obj) = reader.resolve(pdf_slice, acro_form_val) else {
            return true;
        };
        let Some(acro_form_dict) = acro_form_obj.as_dict() else {
            return true;
        };
        if acro_form_dict.contains_key("XFA") {
            return true;
        }
    }
    if let Some(page_dict) = reader.read_page_dict(pdf_slice, resolved) {
        if let Some(annots_val) = page_dict.get("Annots") {
            let Some(annots_obj) = reader.resolve(pdf_slice, annots_val) else {
                return true;
            };
            if matches!(annots_obj, CosValue::Null) {
                return false;
            }
            let Some(annots) = annots_obj.as_array() else {
                return true;
            };
            for item in annots {
                let Some(annot_obj) = reader.resolve(pdf_slice, item) else {
                    return true;
                };
                if let Some(adict) = annot_obj.as_dict() {
                    if adict.get("Subtype").and_then(|v| v.as_name()) == Some("Widget") {
                        return true;
                    }
                }
            }
        }
    }
    false
}

/// Resolves an annotation/field `/Rect` and converts it into visual page coordinates so it can
/// be compared against scene-space redaction rectangles on rotated/cropped pages.
fn annotation_visual_bounds(
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    dict: &BTreeMap<String, CosValue>,
    crop_box: [f32; 4],
    rotate_deg: i32,
) -> PdfResult<Option<PdfRect>> {
    let Some(rect_value) = dict.get("Rect") else {
        return Ok(None);
    };
    let resolved = reader
        .resolve(pdf_slice, rect_value)
        .ok_or_else(|| PdfError::InvalidPdf("Annotation /Rect is unresolvable".to_string()))?;
    let array = resolved
        .as_array()
        .ok_or_else(|| PdfError::InvalidPdf("Annotation /Rect is not an array".to_string()))?;
    if array.len() != 4 {
        return Err(PdfError::InvalidPdf(
            "Annotation /Rect must contain exactly four numbers".to_string(),
        ));
    }
    let mut nums = [0.0f32; 4];
    for (idx, value) in array.iter().enumerate() {
        nums[idx] = reader
            .resolve(pdf_slice, value)
            .and_then(|v| v.as_f32())
            .ok_or_else(|| {
                PdfError::InvalidPdf("Annotation /Rect contains a non-numeric entry".to_string())
            })?;
    }
    let corners = [
        crate::scene::pdf_point_to_visual(nums[0], nums[1], crop_box, rotate_deg),
        crate::scene::pdf_point_to_visual(nums[2], nums[1], crop_box, rotate_deg),
        crate::scene::pdf_point_to_visual(nums[2], nums[3], crop_box, rotate_deg),
        crate::scene::pdf_point_to_visual(nums[0], nums[3], crop_box, rotate_deg),
    ];
    let mut bounds = PdfRect {
        left: f32::INFINITY,
        top: f32::INFINITY,
        right: f32::NEG_INFINITY,
        bottom: f32::NEG_INFINITY,
    };
    for (x, y) in corners {
        bounds.left = bounds.left.min(x);
        bounds.top = bounds.top.min(y);
        bounds.right = bounds.right.max(x);
        bounds.bottom = bounds.bottom.max(y);
    }
    Ok(Some(bounds))
}

const MIN_REDACTION_ANNOT_OVERLAP_PT: f32 = 0.5;
const MAX_IMAGE_REDACT_BYTES: usize = 64 * 1024 * 1024;
const MAX_IMAGE_REDACT_DIM: usize = 65_536;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ImagePixelFormat {
    Gray,
    Rgb,
    Cmyk,
}

impl ImagePixelFormat {
    fn components(self) -> usize {
        match self {
            ImagePixelFormat::Gray => 1,
            ImagePixelFormat::Rgb => 3,
            ImagePixelFormat::Cmyk => 4,
        }
    }

    fn fill_bytes(self, fill_color_argb: u32, out: &mut [u8]) {
        let r = ((fill_color_argb >> 16) & 0xFF) as u8;
        let g = ((fill_color_argb >> 8) & 0xFF) as u8;
        let b = (fill_color_argb & 0xFF) as u8;
        match self {
            ImagePixelFormat::Gray => {
                out[0] = ((u32::from(r) * 299 + u32::from(g) * 587 + u32::from(b) * 114 + 500)
                    / 1000) as u8;
            }
            ImagePixelFormat::Rgb => {
                out[0] = r;
                out[1] = g;
                out[2] = b;
            }
            ImagePixelFormat::Cmyk => {
                let max_rgb = r.max(g).max(b);
                if max_rgb == 0 {
                    out[0] = 0;
                    out[1] = 0;
                    out[2] = 0;
                    out[3] = 255;
                } else {
                    let denom = u32::from(max_rgb);
                    out[0] = ((u32::from(max_rgb - r) * 255 + denom / 2) / denom) as u8;
                    out[1] = ((u32::from(max_rgb - g) * 255 + denom / 2) / denom) as u8;
                    out[2] = ((u32::from(max_rgb - b) * 255 + denom / 2) / denom) as u8;
                    out[3] = 255 - max_rgb;
                }
            }
        }
    }
}

#[derive(Debug, Clone)]
enum ImageColorSpaceKind {
    Direct {
        format: ImagePixelFormat,
    },
    Indexed {
        base_format: ImagePixelFormat,
        base_cs: CosValue,
        hival: u8,
        palette: Vec<u8>,
    },
}

impl ImageColorSpaceKind {
    fn output_format(&self) -> ImagePixelFormat {
        match self {
            ImageColorSpaceKind::Direct { format } => *format,
            ImageColorSpaceKind::Indexed { base_format, .. } => *base_format,
        }
    }

    fn encoded_components(&self) -> usize {
        match self {
            ImageColorSpaceKind::Direct { format } => format.components(),
            ImageColorSpaceKind::Indexed { .. } => 1,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ImageStreamCodec {
    RawOrLossless,
    Dct { pdf_color_transform: Option<i64> },
}

struct ParsedStreamRedactionMeta {
    width: usize,
    height: usize,
    bpc: u8,
    color_space: ImageColorSpaceKind,
    invert_samples: bool,
    codec: ImageStreamCodec,
    raw_expected_bytes: usize,
    expanded_bytes: usize,
    decode_budget: usize,
}

struct ParsedImageRedactionMeta {
    base: ParsedStreamRedactionMeta,
    smask: Option<(
        BTreeMap<String, CosValue>,
        CosValue,
        ParsedStreamRedactionMeta,
    )>,
}

struct RewrittenImageXObject {
    dict: BTreeMap<String, CosValue>,
    payload: Vec<u8>,
    smask: Option<(BTreeMap<String, CosValue>, Vec<u8>)>,
}

fn parse_direct_color_space(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    cs_raw: &CosValue,
) -> Option<(ImagePixelFormat, CosValue)> {
    let cs_resolved = reader.resolve(pdf, cs_raw)?;
    match cs_resolved {
        CosValue::Name(name) => match name.as_str() {
            "DeviceGray" | "G" => {
                Some((ImagePixelFormat::Gray, CosValue::Name("DeviceGray".into())))
            }
            "DeviceRGB" | "RGB" => {
                Some((ImagePixelFormat::Rgb, CosValue::Name("DeviceRGB".into())))
            }
            "DeviceCMYK" | "CMYK" => {
                Some((ImagePixelFormat::Cmyk, CosValue::Name("DeviceCMYK".into())))
            }
            _ => None,
        },
        CosValue::Array(items) if items.len() == 1 => {
            let name = reader.resolve(pdf, &items[0])?.as_name()?.to_string();
            match name.as_str() {
                "DeviceGray" | "G" => {
                    Some((ImagePixelFormat::Gray, CosValue::Name("DeviceGray".into())))
                }
                "DeviceRGB" | "RGB" => {
                    Some((ImagePixelFormat::Rgb, CosValue::Name("DeviceRGB".into())))
                }
                "DeviceCMYK" | "CMYK" => {
                    Some((ImagePixelFormat::Cmyk, CosValue::Name("DeviceCMYK".into())))
                }
                _ => None,
            }
        }
        CosValue::Array(items) if items.len() == 2 => {
            let tag = reader.resolve(pdf, &items[0])?.as_name()?.to_string();
            if tag != "ICCBased" {
                return None;
            }
            let icc_stream = reader.resolve(pdf, &items[1])?;
            let CosValue::Stream { dict, .. } = &icc_stream else {
                return None;
            };
            let n = dict
                .get("N")
                .and_then(|v| reader.resolve(pdf, v))
                .and_then(|v| v.as_int())?;
            let format = match n {
                1 => ImagePixelFormat::Gray,
                3 => ImagePixelFormat::Rgb,
                4 => ImagePixelFormat::Cmyk,
                _ => return None,
            };
            Some((format, cs_raw.clone()))
        }
        _ => None,
    }
}

fn parse_image_color_space(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    cs_raw: &CosValue,
    allow_indexed: bool,
) -> Option<ImageColorSpaceKind> {
    if let Some((format, _)) = parse_direct_color_space(reader, pdf, cs_raw) {
        return Some(ImageColorSpaceKind::Direct { format });
    }
    if !allow_indexed {
        return None;
    }
    let cs_resolved = reader.resolve(pdf, cs_raw)?;
    let CosValue::Array(items) = cs_resolved else {
        return None;
    };
    if items.len() != 4 {
        return None;
    }
    let tag = reader.resolve(pdf, &items[0])?.as_name()?.to_string();
    if tag != "Indexed" && tag != "I" {
        return None;
    }
    let (base_format, base_cs) = parse_direct_color_space(reader, pdf, &items[1])?;
    let hival_i64 = reader.resolve(pdf, &items[2])?.as_int()?;
    if !(0..=255).contains(&hival_i64) {
        return None;
    }
    let hival = hival_i64 as u8;
    let base_comps = base_format.components();
    let min_palette_len = (usize::from(hival) + 1) * base_comps;
    let lookup_resolved = reader.resolve(pdf, &items[3])?;
    let palette = match lookup_resolved {
        CosValue::Str(bytes) => bytes,
        CosValue::Stream { .. } => {
            let max_palette_budget = min_palette_len.saturating_add(1024).min(65_536);
            reader
                .decode_stream_with_budget(pdf, &lookup_resolved, max_palette_budget)
                .ok()?
        }
        _ => return None,
    };
    if palette.len() < min_palette_len {
        return None;
    }
    Some(ImageColorSpaceKind::Indexed {
        base_format,
        base_cs,
        hival,
        palette,
    })
}

fn parse_image_stream_filters_and_parms(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    dict: &BTreeMap<String, CosValue>,
) -> Option<ImageStreamCodec> {
    let filter_names: Vec<String> = match dict.get("Filter") {
        None => Vec::new(),
        Some(filter_raw) => match reader.resolve(pdf, filter_raw)? {
            CosValue::Null => Vec::new(),
            CosValue::Name(name) => vec![name],
            CosValue::Array(items) => {
                let mut names = Vec::with_capacity(items.len());
                for item in items {
                    names.push(reader.resolve(pdf, &item)?.as_name()?.to_string());
                }
                names
            }
            _ => return None,
        },
    };

    let mut has_dct = false;
    let mut dct_index: Option<usize> = None;
    for (idx, name) in filter_names.iter().enumerate() {
        match name.as_str() {
            "FlateDecode" | "Fl" | "ASCII85Decode" | "A85" | "ASCIIHexDecode" | "AHx" => {
                if has_dct {
                    // Reject filters chained after DCTDecode.
                    return None;
                }
            }
            "DCTDecode" | "DCT" => {
                if has_dct {
                    return None;
                }
                has_dct = true;
                dct_index = Some(idx);
            }
            _ => return None,
        }
    }

    let mut pdf_color_transform: Option<i64> = None;
    if let Some(dp_raw) = dict.get("DecodeParms") {
        let dp_resolved = reader.resolve(pdf, dp_raw)?;
        let mut check_parms_entry = |entry: &CosValue, is_dct_stage: bool| -> Option<()> {
            match reader.resolve(pdf, entry)? {
                CosValue::Null => Some(()),
                CosValue::Dict(d) => {
                    if is_dct_stage {
                        if let Some(ct_raw) = d.get("ColorTransform") {
                            let ct = reader.resolve(pdf, ct_raw)?.as_int()?;
                            if ct != 0 && ct != 1 {
                                return None;
                            }
                            pdf_color_transform = Some(ct);
                        }
                    } else if let Some(p_raw) = d.get("Predictor") {
                        // Reject non-PNG predictors (e.g., TIFF Predictor 2) because
                        // `cos::apply_decode_parms` only reverses PNG predictors (10..=15).
                        let p = reader.resolve(pdf, p_raw)?.as_int()?;
                        if p != 1 && !(10..=15).contains(&p) {
                            return None;
                        }
                    }
                    Some(())
                }
                _ => None,
            }
        };
        match dp_resolved {
            CosValue::Null => {}
            CosValue::Dict(_) => {
                let is_dct_stage = dct_index == Some(0) && filter_names.len() == 1;
                check_parms_entry(&dp_resolved, is_dct_stage)?;
            }
            CosValue::Array(items) => {
                for (idx, item) in items.iter().enumerate() {
                    check_parms_entry(item, dct_index == Some(idx))?;
                }
            }
            _ => return None,
        }
    }

    if has_dct {
        Some(ImageStreamCodec::Dct {
            pdf_color_transform,
        })
    } else {
        Some(ImageStreamCodec::RawOrLossless)
    }
}

fn parse_stream_redaction_meta(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    dict: &BTreeMap<String, CosValue>,
    allow_indexed: bool,
    require_gray: bool,
) -> Option<ParsedStreamRedactionMeta> {
    if dict
        .get("Subtype")
        .and_then(|v| reader.resolve(pdf, v))
        .and_then(|v| v.as_name().map(str::to_string))
        .as_deref()
        != Some("Image")
    {
        return None;
    }
    if dict
        .get("ImageMask")
        .and_then(|v| reader.resolve(pdf, v))
        .and_then(|v| match v {
            CosValue::Bool(b) => Some(b),
            _ => None,
        })
        == Some(true)
    {
        return None;
    }
    if dict.contains_key("Mask") {
        return None;
    }
    if dict
        .get("SMaskInData")
        .and_then(|v| reader.resolve(pdf, v))
        .and_then(|v| v.as_int())
        .is_some_and(|v| v != 0)
    {
        return None;
    }
    let width = usize::try_from(
        dict.get("Width")
            .and_then(|v| reader.resolve(pdf, v))
            .and_then(|v| v.as_int())?,
    )
    .ok()?;
    let height = usize::try_from(
        dict.get("Height")
            .and_then(|v| reader.resolve(pdf, v))
            .and_then(|v| v.as_int())?,
    )
    .ok()?;
    if width == 0 || height == 0 || width > MAX_IMAGE_REDACT_DIM || height > MAX_IMAGE_REDACT_DIM {
        return None;
    }
    let bpc_i64 = dict
        .get("BitsPerComponent")
        .and_then(|v| reader.resolve(pdf, v))
        .and_then(|v| v.as_int())?;
    let cs_raw = dict.get("ColorSpace")?;
    let color_space = parse_image_color_space(reader, pdf, cs_raw, allow_indexed)?;
    if require_gray
        && !matches!(
            color_space,
            ImageColorSpaceKind::Direct {
                format: ImagePixelFormat::Gray
            }
        )
    {
        return None;
    }
    let is_indexed = matches!(color_space, ImageColorSpaceKind::Indexed { .. });
    let bpc = match bpc_i64 {
        8 => 8u8,
        1 | 2 | 4 if is_indexed => bpc_i64 as u8,
        _ => return None,
    };
    let codec = parse_image_stream_filters_and_parms(reader, pdf, dict)?;
    if matches!(codec, ImageStreamCodec::Dct { .. }) && (bpc != 8 || is_indexed) {
        return None;
    }

    let encoded_comps = color_space.encoded_components();
    let mut invert_samples = false;
    if let Some(decode_raw) = dict.get("Decode") {
        let decode = reader.resolve(pdf, decode_raw)?;
        let arr = decode.as_array()?;
        if arr.len() != encoded_comps * 2 {
            return None;
        }
        if is_indexed {
            let dmin = reader.resolve(pdf, &arr[0])?.as_f32()?;
            let dmax = reader.resolve(pdf, &arr[1])?.as_f32()?;
            let expected_max = ((1u32 << bpc) - 1) as f32;
            if dmin.abs() > 1e-4 || (dmax - expected_max).abs() > 1e-4 {
                return None;
            }
        } else {
            let mut all_normal = true;
            let mut all_inverted = true;
            for i in 0..encoded_comps {
                let dmin = reader.resolve(pdf, &arr[i * 2])?.as_f32()?;
                let dmax = reader.resolve(pdf, &arr[i * 2 + 1])?.as_f32()?;
                if dmin.abs() > 1e-4 || (dmax - 1.0).abs() > 1e-4 {
                    all_normal = false;
                }
                if (dmin - 1.0).abs() > 1e-4 || dmax.abs() > 1e-4 {
                    all_inverted = false;
                }
            }
            if all_inverted {
                invert_samples = true;
            } else if !all_normal {
                return None;
            }
        }
    }

    let row_bits = width
        .checked_mul(encoded_comps)?
        .checked_mul(usize::from(bpc))?;
    let row_bytes = row_bits.div_ceil(8);
    let raw_expected_bytes = row_bytes.checked_mul(height)?;
    let expanded_bytes = width
        .checked_mul(height)?
        .checked_mul(color_space.output_format().components())?;
    let decode_budget = match codec {
        ImageStreamCodec::RawOrLossless => raw_expected_bytes.checked_add(height)?,
        ImageStreamCodec::Dct { .. } => MAX_IMAGE_REDACT_BYTES,
    };
    if expanded_bytes > MAX_IMAGE_REDACT_BYTES
        || raw_expected_bytes > MAX_IMAGE_REDACT_BYTES
        || decode_budget > MAX_IMAGE_REDACT_BYTES
    {
        return None;
    }

    Some(ParsedStreamRedactionMeta {
        width,
        height,
        bpc,
        color_space,
        invert_samples,
        codec,
        raw_expected_bytes,
        expanded_bytes,
        decode_budget,
    })
}

fn parse_image_redaction_meta(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    xobj_val: &CosValue,
    img: &ImageNode,
) -> Option<(
    BTreeMap<String, CosValue>,
    CosValue,
    ParsedImageRedactionMeta,
)> {
    if img.xobject_name.is_empty() || img.raw_slice.is_none() {
        return None;
    }
    if invert_matrix(img.ctm_before).is_none()
        || img.transform.a.abs() <= 1e-6
        || img.transform.d.abs() <= 1e-6
    {
        return None;
    }
    let resolved = reader.resolve(pdf, xobj_val)?;
    let CosValue::Stream { dict, .. } = &resolved else {
        return None;
    };
    let base = parse_stream_redaction_meta(reader, pdf, dict, true, false)?;

    let smask = if let Some(smask_raw) = dict.get("SMask") {
        let smask_resolved = reader.resolve(pdf, smask_raw)?;
        let CosValue::Stream {
            dict: smask_dict, ..
        } = &smask_resolved
        else {
            return None;
        };
        if smask_dict.contains_key("SMask") {
            return None;
        }
        let smask_meta = parse_stream_redaction_meta(reader, pdf, smask_dict, false, true)?;
        let total_expanded = base.expanded_bytes.checked_add(smask_meta.expanded_bytes)?;
        if total_expanded > MAX_IMAGE_REDACT_BYTES {
            return None;
        }
        Some((smask_dict.clone(), smask_resolved, smask_meta))
    } else {
        None
    };

    let dict_clone = dict.clone();
    Some((
        dict_clone,
        resolved,
        ParsedImageRedactionMeta { base, smask },
    ))
}

/// Scans JPEG header markers up to SOS (`FF DA`) and returns the Adobe APP14 color transform
/// code (`0` = unknown/RGB/CMYK, `1` = YCbCr, `2` = YCCK) if an Adobe APP14 marker is present.
fn jpeg_adobe_app14_transform(data: &[u8]) -> Option<u8> {
    if data.len() < 4 || data[0] != 0xFF || data[1] != 0xD8 {
        return None;
    }
    let mut i = 2usize;
    while i + 1 < data.len() {
        if data[i] != 0xFF {
            return None;
        }
        while i < data.len() && data[i] == 0xFF {
            i += 1;
        }
        if i >= data.len() {
            return None;
        }
        let marker = data[i];
        i += 1;
        // Standalone markers without length field (SOI, EOI, RST0..RST7, TEM)
        if marker == 0xD8 || marker == 0xD9 || (0xD0..=0xD7).contains(&marker) || marker == 0x01 {
            continue;
        }
        // Start of Scan: stop scanning headers
        if marker == 0xDA {
            break;
        }
        if i + 1 >= data.len() {
            return None;
        }
        let seg_len = u16::from_be_bytes([data[i], data[i + 1]]) as usize;
        if seg_len < 2 || i + seg_len > data.len() {
            return None;
        }
        let payload = &data[i + 2..i + seg_len];
        if marker == 0xEE && payload.len() >= 12 && payload.starts_with(b"Adobe") {
            return Some(payload[11]);
        }
        i += seg_len;
    }
    None
}

fn decode_dct_pixels(
    jpeg_bytes: &[u8],
    meta: &ParsedStreamRedactionMeta,
    pdf_color_transform: Option<i64>,
) -> PdfResult<Vec<u8>> {
    use zune_jpeg::zune_core::bytestream::ZCursor;
    use zune_jpeg::zune_core::colorspace::ColorSpace;
    use zune_jpeg::zune_core::options::DecoderOptions;
    use zune_jpeg::JpegDecoder;

    let options = DecoderOptions::default()
        .set_max_width(MAX_IMAGE_REDACT_DIM)
        .set_max_height(MAX_IMAGE_REDACT_DIM);
    let mut decoder = JpegDecoder::new_with_options(ZCursor::new(jpeg_bytes), options);
    decoder
        .decode_headers()
        .map_err(|e| PdfError::InvalidPdf(format!("JPEG header decode failed: {e:?}")))?;
    let Some((jw, jh)) = decoder.dimensions() else {
        return Err(PdfError::InvalidPdf(
            "JPEG stream missing dimensions".into(),
        ));
    };
    if jw != meta.width || jh != meta.height {
        return Err(PdfError::InvalidPdf(format!(
            "JPEG dimensions ({jw}x{jh}) do not match PDF image dimensions ({}x{})",
            meta.width, meta.height
        )));
    }
    let Some(input_cs) = decoder.input_colorspace() else {
        return Err(PdfError::InvalidPdf(
            "JPEG stream missing input colorspace".into(),
        ));
    };
    let expected_comps = meta.color_space.encoded_components();
    if input_cs.num_components() != expected_comps {
        return Err(PdfError::InvalidPdf(format!(
            "JPEG component count ({}) does not match PDF color space ({expected_comps})",
            input_cs.num_components()
        )));
    }

    let adobe_transform = jpeg_adobe_app14_transform(jpeg_bytes);
    let mut apply_ycck_to_cmyk = false;
    let out_cs = match expected_comps {
        1 => ColorSpace::Luma,
        3 => {
            let apply_ycbcr = match adobe_transform {
                Some(0) => false,
                Some(1) => true,
                Some(other) => {
                    return Err(PdfError::InvalidPdf(format!(
                        "Unsupported Adobe APP14 transform {other} for 3-component JPEG"
                    )));
                }
                None => pdf_color_transform.unwrap_or(1) != 0,
            };
            if apply_ycbcr {
                ColorSpace::RGB
            } else {
                // Match `input_cs` so zune-jpeg copies raw 3-channel samples without YCbCr->RGB.
                input_cs
            }
        }
        4 => {
            apply_ycck_to_cmyk = match adobe_transform {
                Some(0) => false,
                Some(2) => true,
                Some(other) => {
                    return Err(PdfError::InvalidPdf(format!(
                        "Unsupported Adobe APP14 transform {other} for 4-component JPEG"
                    )));
                }
                None => pdf_color_transform.unwrap_or(0) != 0,
            };
            // Match `input_cs` so zune-jpeg copies all 4 channels verbatim.
            input_cs
        }
        _ => {
            return Err(PdfError::InvalidPdf(
                "Unsupported JPEG component count".into(),
            ));
        }
    };

    decoder.set_options(decoder.options().jpeg_set_out_colorspace(out_cs));
    let mut pixels = decoder
        .decode()
        .map_err(|e| PdfError::InvalidPdf(format!("JPEG decode failed: {e:?}")))?;
    if pixels.len() != meta.raw_expected_bytes {
        return Err(PdfError::InvalidPdf(format!(
            "Decoded JPEG byte length ({}) does not match expected ({})",
            pixels.len(),
            meta.raw_expected_bytes
        )));
    }
    if apply_ycck_to_cmyk {
        for px in pixels.as_chunks_mut::<4>().0 {
            let y = f32::from(px[0]);
            let cb = f32::from(px[1]) - 128.0;
            let cr = f32::from(px[2]) - 128.0;
            let r = (y + 1.402 * cr).round().clamp(0.0, 255.0) as u8;
            let g = (y - 0.344_136 * cb - 0.714_136 * cr)
                .round()
                .clamp(0.0, 255.0) as u8;
            let b = (y + 1.772 * cb).round().clamp(0.0, 255.0) as u8;
            px[0] = 255 - r;
            px[1] = 255 - g;
            px[2] = 255 - b;
        }
    }
    Ok(pixels)
}

fn expand_indexed_samples(
    raw: &[u8],
    width: usize,
    height: usize,
    bpc: u8,
    hival: u8,
    palette: &[u8],
    base_comps: usize,
) -> PdfResult<Vec<u8>> {
    let row_bytes = width
        .checked_mul(usize::from(bpc))
        .map(|bits| bits.div_ceil(8))
        .ok_or_else(|| PdfError::InvalidPdf("Indexed image row size overflow".into()))?;
    let expected_raw = row_bytes
        .checked_mul(height)
        .ok_or_else(|| PdfError::InvalidPdf("Indexed image size overflow".into()))?;
    if raw.len() < expected_raw {
        return Err(PdfError::InvalidPdf(
            "Indexed image stream shorter than expected".into(),
        ));
    }
    let out_len = width
        .checked_mul(height)
        .and_then(|n| n.checked_mul(base_comps))
        .ok_or_else(|| PdfError::InvalidPdf("Expanded indexed image size overflow".into()))?;
    let mut out = vec![0u8; out_len];
    let mask = ((1u16 << bpc) - 1) as u8;
    for row in 0..height {
        let src_row = &raw[row * row_bytes..(row + 1) * row_bytes];
        let dst_row = &mut out[row * width * base_comps..(row + 1) * width * base_comps];
        for col in 0..width {
            let sample = if bpc == 8 {
                src_row[col]
            } else {
                let bit_offset = col * usize::from(bpc);
                let byte = src_row[bit_offset / 8];
                let shift = 8 - usize::from(bpc) - (bit_offset % 8);
                (byte >> shift) & mask
            };
            let idx = usize::from(sample.min(hival));
            let pal_off = idx * base_comps;
            let dst_off = col * base_comps;
            dst_row[dst_off..dst_off + base_comps]
                .copy_from_slice(&palette[pal_off..pal_off + base_comps]);
        }
    }
    Ok(out)
}

fn decode_image_stream_pixels(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    resolved: &CosValue,
    meta: &ParsedStreamRedactionMeta,
) -> PdfResult<Vec<u8>> {
    let mut pixels = match meta.codec {
        ImageStreamCodec::RawOrLossless => {
            let mut decoded =
                reader.decode_stream_with_budget(pdf, resolved, meta.decode_budget)?;
            if decoded.len() < meta.raw_expected_bytes {
                return Err(PdfError::InvalidPdf(
                    "Image stream decoded to fewer bytes than expected".into(),
                ));
            }
            decoded.truncate(meta.raw_expected_bytes);
            decoded
        }
        ImageStreamCodec::Dct {
            pdf_color_transform,
        } => {
            let encoded = reader.decode_stream_with_budget(pdf, resolved, meta.decode_budget)?;
            decode_dct_pixels(&encoded, meta, pdf_color_transform)?
        }
    };

    if meta.invert_samples {
        for b in &mut pixels {
            *b = 255 - *b;
        }
    }

    match &meta.color_space {
        ImageColorSpaceKind::Direct { .. } => Ok(pixels),
        ImageColorSpaceKind::Indexed {
            base_format,
            hival,
            palette,
            ..
        } => expand_indexed_samples(
            &pixels,
            meta.width,
            meta.height,
            meta.bpc,
            *hival,
            palette,
            base_format.components(),
        ),
    }
}

/// Returns true only when an Image XObject (and its optional `/SMask`) can be safely decoded,
/// pixel-masked, and re-encoded within strict memory/codec limits without risking leakage.
pub(crate) fn image_xobject_supports_partial_redaction(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    xobj_val: &CosValue,
    img: &ImageNode,
) -> bool {
    let Some((_, resolved, meta)) = parse_image_redaction_meta(reader, pdf, xobj_val, img) else {
        return false;
    };
    if decode_image_stream_pixels(reader, pdf, &resolved, &meta.base).is_err() {
        return false;
    }
    if let Some((_, smask_resolved, smask_meta)) = &meta.smask {
        if decode_image_stream_pixels(reader, pdf, smask_resolved, smask_meta).is_err() {
            return false;
        }
    }
    true
}

#[allow(clippy::too_many_arguments)]
fn mask_image_pixel_grid(
    pixels: &mut [u8],
    width: usize,
    height: usize,
    comps: usize,
    img: &ImageNode,
    inv_ctm: PdfMatrix,
    crop_box: [f32; 4],
    rotate_deg: i32,
    fill_for_redaction: impl Fn(u32, &mut [u8]),
) {
    let has_transform = (img.transform.a - 1.0).abs() > 1e-4
        || (img.transform.d - 1.0).abs() > 1e-4
        || img.transform.e.abs() > 1e-4
        || img.transform.f.abs() > 1e-4;
    let map_unit_to_visual = |u: f32, v: f32| -> (f32, f32) {
        let (px, py) = img.ctm_before.transform_point(u, v);
        let (vx0, vy0) = pdf_point_to_visual(px, py, crop_box, rotate_deg);
        if has_transform {
            (
                img.original_bounds_pt.left
                    + img.transform.e
                    + (vx0 - img.original_bounds_pt.left) * img.transform.a,
                img.original_bounds_pt.top
                    + img.transform.f
                    + (vy0 - img.original_bounds_pt.top) * img.transform.d,
            )
        } else {
            (vx0, vy0)
        }
    };
    let map_visual_to_unit = |vx: f32, vy: f32| -> (f32, f32) {
        let (vx0, vy0) = if has_transform {
            (
                img.original_bounds_pt.left
                    + (vx - img.original_bounds_pt.left - img.transform.e) / img.transform.a,
                img.original_bounds_pt.top
                    + (vy - img.original_bounds_pt.top - img.transform.f) / img.transform.d,
            )
        } else {
            (vx, vy)
        };
        let (px, py) = visual_point_to_pdf(vx0, vy0, crop_box, rotate_deg);
        inv_ctm.transform_point(px, py)
    };

    let wf = width as f32;
    let hf = height as f32;
    let mut fill = [0u8; 4];

    for redaction in &img.pending_redactions {
        let rl = redaction.rect_pt.left.min(redaction.rect_pt.right);
        let rr = redaction.rect_pt.left.max(redaction.rect_pt.right);
        let rt = redaction.rect_pt.top.min(redaction.rect_pt.bottom);
        let rb = redaction.rect_pt.top.max(redaction.rect_pt.bottom);
        let r_rect = PdfRect {
            left: rl,
            top: rt,
            right: rr,
            bottom: rb,
        };
        fill_for_redaction(redaction.fill_color_argb, &mut fill[..comps]);

        let mut u_min = f32::INFINITY;
        let mut u_max = f32::NEG_INFINITY;
        let mut v_min = f32::INFINITY;
        let mut v_max = f32::NEG_INFINITY;
        for (cx, cy) in [(rl, rt), (rr, rt), (rr, rb), (rl, rb)] {
            let (u, v) = map_visual_to_unit(cx, cy);
            u_min = u_min.min(u);
            u_max = u_max.max(u);
            v_min = v_min.min(v);
            v_max = v_max.max(v);
        }
        if !u_min.is_finite() || !v_min.is_finite() {
            continue;
        }
        let col_start = (u_min * wf).floor().max(0.0) as isize;
        let col_end = (u_max * wf).ceil().min(wf) as isize;
        let row_start = ((1.0 - v_max) * hf).floor().max(0.0) as isize;
        let row_end = ((1.0 - v_min) * hf).ceil().min(hf) as isize;
        let c0 = col_start.saturating_sub(1).max(0) as usize;
        let c1 = (col_end.saturating_add(1).max(0) as usize).min(width);
        let r0 = row_start.saturating_sub(1).max(0) as usize;
        let r1 = (row_end.saturating_add(1).max(0) as usize).min(height);

        let (o_x, o_y) = map_unit_to_visual(0.0, 0.0);
        let (ux, uy) = map_unit_to_visual(1.0 / wf, 0.0);
        let (vx, vy) = map_unit_to_visual(0.0, 1.0 / hf);
        let du_x = ux - o_x;
        let du_y = uy - o_y;
        let dv_x = vx - o_x;
        let dv_y = vy - o_y;

        for row in r0..r1 {
            let v_bot = (height - 1 - row) as f32;
            let row_offset = row * width * comps;
            let row_x = o_x + v_bot * dv_x;
            let row_y = o_y + v_bot * dv_y;
            for col in c0..c1 {
                let cf = col as f32;
                let x0 = row_x + cf * du_x;
                let y0 = row_y + cf * du_y;
                let x1 = x0 + du_x;
                let y1 = y0 + du_y;
                let x2 = x0 + dv_x;
                let y2 = y0 + dv_y;
                let x3 = x1 + dv_x;
                let y3 = y1 + dv_y;
                let px_rect = PdfRect {
                    left: x0.min(x1).min(x2).min(x3),
                    top: y0.min(y1).min(y2).min(y3),
                    right: x0.max(x1).max(x2).max(x3),
                    bottom: y0.max(y1).max(y2).max(y3),
                };
                if px_rect.intersects(r_rect) {
                    let off = row_offset + col * comps;
                    pixels[off..off + comps].copy_from_slice(&fill[..comps]);
                }
            }
        }
    }
}

fn finalize_rewritten_image_dict(
    dict: &mut BTreeMap<String, CosValue>,
    pixels: Vec<u8>,
    meta: &ParsedStreamRedactionMeta,
    compression: StreamCompression,
    strip_redaction_keys: bool,
) -> PdfResult<Vec<u8>> {
    dict.remove("DecodeParms");
    dict.remove("Alternates");
    dict.remove("OPI");
    if meta.invert_samples {
        dict.remove("Decode");
    }
    if let ImageColorSpaceKind::Indexed { base_cs, .. } = &meta.color_space {
        dict.insert("ColorSpace".into(), base_cs.clone());
        dict.insert("BitsPerComponent".into(), CosValue::Int(8));
        dict.remove("Decode");
    }
    if strip_redaction_keys {
        dict.remove("AF");
        dict.remove("AA");
        dict.remove("Metadata");
        dict.remove("PieceInfo");
        dict.remove("StructParent");
    }
    let payload = if let Some(level) = compression.flate_level() {
        dict.insert("Filter".into(), CosValue::Name("FlateDecode".into()));
        flate_compress(&pixels, level)?
    } else {
        dict.remove("Filter");
        pixels
    };
    dict.insert("Length".into(), CosValue::Int(payload.len() as i64));
    Ok(payload)
}

#[allow(clippy::too_many_arguments)]
fn rewrite_redacted_image_xobject(
    reader: &PdfDocumentReader,
    pdf: &[u8],
    xobj_val: &CosValue,
    img: &ImageNode,
    crop_box: [f32; 4],
    rotate_deg: i32,
    compression: StreamCompression,
    strip_redaction_keys: bool,
) -> PdfResult<RewrittenImageXObject> {
    let (mut dict, resolved, meta) = parse_image_redaction_meta(reader, pdf, xobj_val, img)
        .ok_or_else(|| {
            PdfError::InvalidPdf(format!(
                "Image XObject '/{}' is not supported for partial redaction",
                img.xobject_name
            ))
        })?;
    let mut pixels = decode_image_stream_pixels(reader, pdf, &resolved, &meta.base)?;

    let inv_ctm = invert_matrix(img.ctm_before).ok_or_else(|| {
        PdfError::InvalidPdf(format!(
            "Image XObject '/{}' has a non-invertible CTM",
            img.xobject_name
        ))
    })?;

    let out_format = meta.base.color_space.output_format();
    mask_image_pixel_grid(
        &mut pixels,
        meta.base.width,
        meta.base.height,
        out_format.components(),
        img,
        inv_ctm,
        crop_box,
        rotate_deg,
        |argb, dst| out_format.fill_bytes(argb, dst),
    );

    let rewritten_smask = if let Some((mut smask_dict, smask_resolved, smask_meta)) = meta.smask {
        let mut smask_pixels =
            decode_image_stream_pixels(reader, pdf, &smask_resolved, &smask_meta)?;
        mask_image_pixel_grid(
            &mut smask_pixels,
            smask_meta.width,
            smask_meta.height,
            1,
            img,
            inv_ctm,
            crop_box,
            rotate_deg,
            |argb, dst| {
                dst[0] = ((argb >> 24) & 0xFF) as u8;
            },
        );
        let smask_payload = finalize_rewritten_image_dict(
            &mut smask_dict,
            smask_pixels,
            &smask_meta,
            compression,
            strip_redaction_keys,
        )?;
        // Remove the original SMask reference so `FormCompiler::rewrite` never copies the
        // unredacted SMask object during remapping; it will bind the newly emitted SMask ref.
        dict.remove("SMask");
        Some((smask_dict, smask_payload))
    } else {
        None
    };

    let payload = finalize_rewritten_image_dict(
        &mut dict,
        pixels,
        &meta.base,
        compression,
        strip_redaction_keys,
    )?;
    Ok(RewrittenImageXObject {
        dict,
        payload,
        smask: rewritten_smask,
    })
}

fn field_intersects_redaction(
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    dict: &BTreeMap<String, CosValue>,
    page_obj_to_index: &HashMap<u32, usize>,
    redaction_rects: &HashMap<usize, Vec<PdfRect>>,
) -> PdfResult<bool> {
    let Some(page_ref) = dict.get("P").and_then(|v| v.as_ref()) else {
        return Ok(false);
    };
    let Some(&page_index) = page_obj_to_index.get(&page_ref.0) else {
        return Ok(false);
    };
    let Some(rects) = redaction_rects.get(&page_index) else {
        return Ok(false);
    };
    if rects.is_empty() {
        return Ok(false);
    }
    let page = reader.page(pdf_slice, page_index)?;
    let Some(bounds) =
        annotation_visual_bounds(reader, pdf_slice, dict, page.crop_box, page.rotate_deg)?
    else {
        return Ok(false);
    };
    Ok(rects.iter().any(|redaction| {
        bounds.intersects_with_min_overlap(*redaction, MIN_REDACTION_ANNOT_OVERLAP_PT)
    }))
}

struct AcroFormWriter<'a> {
    excluded_objects: &'a mut HashSet<u32>,
    obj_remap: &'a mut HashMap<u32, u32>,
    next_obj_num: &'a mut u32,
    xref_offsets: &'a mut HashMap<u32, usize>,
    out: &'a mut Vec<u8>,
}

/// Wraps a spliced PDF content-stream body in a balanced `q ... Q` envelope so any
/// subsequent appended tail operators execute in the default page graphics state
/// (identity CTM, infinite clipping path, default `ExtGState`, outside any `BT..ET`).
///
/// Scans `body` with the content-stream lexer (skipping literal strings, hex strings,
/// comments, names, arrays, dicts, and `BI..EI` inline image payloads):
/// - Drops unmatched `Q` operators that would pop below depth zero so the outer `q`
///   stays active until stream end.
/// - Closes any dangling `BT` block with `ET` before closing `q` frames.
/// - Emits enough `Q` operators to close all unclosed inner `q` frames plus the outer `q`.
fn wrap_spliced_body_in_q_envelope(body: &[u8], out: &mut Vec<u8>) {
    out.extend_from_slice(b"q\n");
    let mut lex = crate::pdf::cos::Lexer::new(body, 0);
    let mut copy_from = 0usize;
    let mut q_depth = 0usize;
    let mut in_text = false;

    while lex.pos < body.len() {
        lex.skip_ws_and_comments();
        if lex.pos >= body.len() {
            break;
        }
        let token_start = lex.pos;
        let b = body[lex.pos];
        if b.is_ascii_alphabetic() || matches!(b, b'\'' | b'"' | b'*') {
            let op = crate::pdf::parser::read_operator(body, &mut lex.pos);
            let token_end = lex.pos;
            match op {
                b"BI" => {
                    crate::pdf::parser::skip_inline_image(body, &mut lex.pos);
                }
                b"q" => {
                    q_depth += 1;
                }
                b"Q" => {
                    if q_depth > 0 {
                        q_depth -= 1;
                    } else {
                        out.extend_from_slice(&body[copy_from..token_start]);
                        out.push(b' ');
                        copy_from = token_end;
                    }
                }
                b"BT" => {
                    in_text = true;
                }
                b"ET" => {
                    in_text = false;
                }
                _ => {}
            }
        } else {
            let pos_before = lex.pos;
            if !lex.skip_content_object() && lex.pos == pos_before {
                lex.pos += 1;
            }
        }
    }

    out.extend_from_slice(&body[copy_from..]);
    if !out.ends_with(b"\n") {
        out.push(b'\n');
    }
    if in_text {
        out.extend_from_slice(b"ET\n");
    }
    for _ in 0..=q_depth {
        out.extend_from_slice(b"Q\n");
    }
}

/// Scans a content stream for live `/Name Do` XObject invocations.
fn collect_live_do_xobjects(stream: &[u8]) -> HashSet<String> {
    let mut live = HashSet::new();
    let mut lex = crate::pdf::cos::Lexer::new(stream, 0);
    let mut last_name: Option<String> = None;
    while lex.pos < stream.len() {
        lex.skip_ws_and_comments();
        if lex.pos >= stream.len() {
            break;
        }
        let b = stream[lex.pos];
        if b.is_ascii_alphabetic() || matches!(b, b'\'' | b'"' | b'*') {
            let op = crate::pdf::parser::read_operator(stream, &mut lex.pos);
            if op == b"BI" {
                crate::pdf::parser::skip_inline_image(stream, &mut lex.pos);
            } else if op == b"Do" {
                if let Some(name) = last_name.take() {
                    live.insert(name);
                }
            }
            last_name = None;
        } else if b == b'/' {
            last_name = Some(lex.read_name());
        } else {
            let pos_before = lex.pos;
            if !lex.skip_content_object() && lex.pos == pos_before {
                lex.pos += 1;
            }
            last_name = None;
        }
    }
    live
}

const MARKED_CONTENT_TEXT_KEYS: [&str; 3] = ["ActualText", "Alt", "E"];

/// Recursively removes `/ActualText`, `/Alt`, and `/E` keys from a COS value.
/// Returns `true` if any key was removed.
fn strip_marked_content_text_keys_in_cos(val: &mut CosValue) -> bool {
    let mut changed = false;
    match val {
        CosValue::Dict(map) => {
            for key in MARKED_CONTENT_TEXT_KEYS {
                if map.remove(key).is_some() {
                    changed = true;
                }
            }
            for child in map.values_mut() {
                if strip_marked_content_text_keys_in_cos(child) {
                    changed = true;
                }
            }
        }
        CosValue::Array(items) => {
            for item in items.iter_mut() {
                if strip_marked_content_text_keys_in_cos(item) {
                    changed = true;
                }
            }
        }
        _ => {}
    }
    changed
}

/// Scrubs `/ActualText`, `/Alt`, and `/E` keys from inline `BDC` and `DP` property dictionaries
/// while keeping `BDC`/`EMC` nesting balanced and preserving non-text properties such as
/// `/MattarHighlight`, `/MattarDecoration`, and `/OC`. Also collects all live property list names
/// referenced by indirect `BDC`/`DP` operators.
fn scrub_marked_content_text_stream(stream: Vec<u8>) -> (Vec<u8>, bool, HashSet<String>) {
    let mut live_properties = HashSet::new();
    let mut replacements: Vec<(usize, usize, Vec<u8>)> = Vec::new();
    let mut lex = crate::pdf::cos::Lexer::new(&stream, 0);
    let mut last_operand: Option<(usize, usize, CosValue)> = None;

    while lex.pos < stream.len() {
        lex.skip_ws_and_comments();
        if lex.pos >= stream.len() {
            break;
        }
        let tok_start = lex.pos;
        let b = stream[lex.pos];
        if b.is_ascii_alphabetic() || matches!(b, b'\'' | b'"' | b'*') {
            let op = crate::pdf::parser::read_operator(&stream, &mut lex.pos);
            if op == b"BI" {
                crate::pdf::parser::skip_inline_image(&stream, &mut lex.pos);
                last_operand = None;
            } else if matches!(op, b"BDC" | b"DP") {
                if let Some((prop_start, prop_end, prop_val)) = last_operand.take() {
                    match prop_val {
                        CosValue::Dict(map) => {
                            let mut scrubbed = CosValue::Dict(map);
                            if strip_marked_content_text_keys_in_cos(&mut scrubbed) {
                                let mut encoded = Vec::new();
                                write_cos_value(&scrubbed, &mut encoded);
                                replacements.push((prop_start, prop_end, encoded));
                            }
                        }
                        CosValue::Name(name) => {
                            live_properties.insert(name);
                        }
                        _ => {}
                    }
                }
            } else {
                last_operand = None;
            }
        } else if b == b'/' || (b == b'<' && stream.get(lex.pos + 1) == Some(&b'<')) {
            if let Some(val) = lex.read_content_object() {
                let tok_end = lex.pos;
                last_operand = match val {
                    CosValue::Name(_) | CosValue::Dict(_) => Some((tok_start, tok_end, val)),
                    _ => None,
                };
            } else {
                if lex.pos == tok_start {
                    lex.pos += 1;
                }
                last_operand = None;
            }
        } else {
            if !lex.skip_content_object() && lex.pos == tok_start {
                lex.pos += 1;
            }
            last_operand = None;
        }
    }

    if replacements.is_empty() {
        return (stream, false, live_properties);
    }

    let mut out = Vec::with_capacity(stream.len());
    let mut cursor = 0;
    for (start, end, replacement) in replacements {
        out.extend_from_slice(&stream[cursor..start]);
        out.extend_from_slice(&replacement);
        cursor = end;
    }
    out.extend_from_slice(&stream[cursor..]);
    (out, true, live_properties)
}

fn dict_contains_marked_content_text_keys(
    dict: &BTreeMap<String, CosValue>,
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    depth: usize,
    visited: &mut HashSet<u32>,
) -> bool {
    if depth > MAX_ACROFORM_DEPTH {
        return false;
    }
    for (k, v) in dict {
        if MARKED_CONTENT_TEXT_KEYS.contains(&k.as_str()) {
            return true;
        }
        if let CosValue::Ref(obj_num, _) = v {
            if !visited.insert(*obj_num) {
                continue;
            }
        }
        if let Some(resolved) = reader.resolve(pdf_slice, v) {
            match resolved {
                CosValue::Dict(sub) => {
                    if dict_contains_marked_content_text_keys(
                        &sub,
                        reader,
                        pdf_slice,
                        depth + 1,
                        visited,
                    ) {
                        return true;
                    }
                }
                CosValue::Array(items) => {
                    for item in items {
                        if let CosValue::Ref(obj_num, _) = &item {
                            if !visited.insert(*obj_num) {
                                continue;
                            }
                        }
                        if let Some(CosValue::Dict(sub)) = reader.resolve(pdf_slice, &item) {
                            if dict_contains_marked_content_text_keys(
                                &sub,
                                reader,
                                pdf_slice,
                                depth + 1,
                                visited,
                            ) {
                                return true;
                            }
                        }
                    }
                }
                _ => {}
            }
        }
    }
    false
}

#[allow(clippy::too_many_arguments)]
fn sanitize_property_value(
    val: &CosValue,
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    obj_remap: &mut HashMap<u32, u32>,
    next_obj_num: &mut u32,
    xref_offsets: &mut HashMap<u32, usize>,
    out: &mut Vec<u8>,
    excluded_objects: &HashSet<u32>,
    strip_redaction_keys: bool,
    depth: usize,
) -> CosValue {
    if depth > MAX_ACROFORM_DEPTH {
        return CosValue::Null;
    }
    let Some(resolved) = reader.resolve(pdf_slice, val) else {
        return CosValue::Null;
    };
    match resolved {
        CosValue::Dict(dict) => {
            let is_oc_object = matches!(
                dict.get("Type").and_then(|t| t.as_name()),
                Some("OCG" | "OCMD")
            );
            if matches!(val, CosValue::Ref(_, _))
                && is_oc_object
                && !dict_contains_marked_content_text_keys(
                    &dict,
                    reader,
                    pdf_slice,
                    depth,
                    &mut HashSet::new(),
                )
            {
                return remap_and_copy_value_with_exclusions(
                    val,
                    reader,
                    pdf_slice,
                    obj_remap,
                    next_obj_num,
                    xref_offsets,
                    out,
                    excluded_objects,
                    strip_redaction_keys,
                );
            }
            let mut cleaned = BTreeMap::new();
            for (k, v) in &dict {
                if MARKED_CONTENT_TEXT_KEYS.contains(&k.as_str()) {
                    continue;
                }
                if strip_redaction_keys && matches!(k.as_str(), "AF" | "AA" | "OpenAction") {
                    continue;
                }
                let next_val = if k == "OC" {
                    remap_and_copy_value_with_exclusions(
                        v,
                        reader,
                        pdf_slice,
                        obj_remap,
                        next_obj_num,
                        xref_offsets,
                        out,
                        excluded_objects,
                        strip_redaction_keys,
                    )
                } else {
                    sanitize_property_value(
                        v,
                        reader,
                        pdf_slice,
                        obj_remap,
                        next_obj_num,
                        xref_offsets,
                        out,
                        excluded_objects,
                        strip_redaction_keys,
                        depth + 1,
                    )
                };
                cleaned.insert(k.clone(), next_val);
            }
            CosValue::Dict(cleaned)
        }
        CosValue::Array(items) => CosValue::Array(
            items
                .iter()
                .map(|item| {
                    sanitize_property_value(
                        item,
                        reader,
                        pdf_slice,
                        obj_remap,
                        next_obj_num,
                        xref_offsets,
                        out,
                        excluded_objects,
                        strip_redaction_keys,
                        depth + 1,
                    )
                })
                .collect(),
        ),
        _ => remap_and_copy_value_with_exclusions(
            val,
            reader,
            pdf_slice,
            obj_remap,
            next_obj_num,
            xref_offsets,
            out,
            excluded_objects,
            strip_redaction_keys,
        ),
    }
}

/// Sanitizes `/Resources /Properties` on redacted pages and Form XObjects by pruning unreferenced
/// entries and deep-cloning live entries without `/ActualText`, `/Alt`, or `/E` while preserving
/// `/OC` optional content group/membership references.
#[allow(clippy::too_many_arguments)]
fn sanitize_properties_resource(
    props_val: &CosValue,
    live_properties: &HashSet<String>,
    has_live_xobjects: bool,
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    obj_remap: &mut HashMap<u32, u32>,
    next_obj_num: &mut u32,
    xref_offsets: &mut HashMap<u32, usize>,
    out: &mut Vec<u8>,
    excluded_objects: &HashSet<u32>,
    strip_redaction_keys: bool,
) -> Option<CosValue> {
    let resolved = reader.resolve(pdf_slice, props_val)?;
    let props_dict = resolved.as_dict()?;
    let mut sanitized = BTreeMap::new();
    for (name, entry) in props_dict {
        let is_live = live_properties.contains(name);
        if !is_live {
            let preserve_inherited_oc = has_live_xobjects
                && reader
                    .resolve(pdf_slice, entry)
                    .and_then(|v| v.into_dict())
                    .is_some_and(|d| {
                        matches!(
                            d.get("Type").and_then(|t| t.as_name()),
                            Some("OCG" | "OCMD")
                        )
                    });
            if !preserve_inherited_oc {
                continue;
            }
        }
        let cleaned = sanitize_property_value(
            entry,
            reader,
            pdf_slice,
            obj_remap,
            next_obj_num,
            xref_offsets,
            out,
            excluded_objects,
            strip_redaction_keys,
            0,
        );
        sanitized.insert(name.clone(), cleaned);
    }
    if sanitized.is_empty() {
        None
    } else {
        Some(CosValue::Dict(sanitized))
    }
}

const MAX_ACROFORM_DEPTH: usize = 64;

/// Filters an `/AcroForm` dictionary so widgets/fields that intersect a redaction are removed
/// from the field hierarchy (including nested `/Kids`) and any `/XFA` entries (which can retain
/// plaintext copies of redacted form values) are stripped along with their referenced objects,
/// while unaffected fields and standard non-XFA entries stay reachable.
fn filter_acroform(
    value: &CosValue,
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    page_obj_to_index: &HashMap<u32, usize>,
    redaction_rects: &HashMap<usize, Vec<PdfRect>>,
    writer: &mut AcroFormWriter<'_>,
) -> PdfResult<CosValue> {
    let AcroFormWriter {
        excluded_objects,
        obj_remap,
        next_obj_num,
        xref_offsets,
        out,
    } = writer;
    let resolved = reader.resolve(pdf_slice, value).ok_or_else(|| {
        PdfError::InvalidPdf("Redaction cannot verify /AcroForm: dictionary is unresolvable".into())
    })?;
    let dict = resolved.as_dict().ok_or_else(|| {
        PdfError::InvalidPdf("Redaction cannot verify /AcroForm: value is not a dictionary".into())
    })?;
    // Collect all /XFA object references before remapping any other /AcroForm key so that
    // keys ordered before "XFA" cannot copy shared XFA streams into the redacted output.
    if let Some(xfa_entry) = dict.get("XFA") {
        collect_xfa_excluded_objects(xfa_entry, reader, pdf_slice, excluded_objects)?;
    }
    let mut filtered_form = BTreeMap::new();
    for (key, entry) in dict {
        if key == "XFA" {
            continue;
        }
        if key == "Fields" {
            let resolved_fields = reader.resolve(pdf_slice, entry).ok_or_else(|| {
                PdfError::InvalidPdf("Redaction cannot verify /AcroForm /Fields".into())
            })?;
            let fields = resolved_fields.as_array().ok_or_else(|| {
                PdfError::InvalidPdf(
                    "Redaction cannot verify /AcroForm /Fields: not an array".into(),
                )
            })?;
            let mut kept = Vec::with_capacity(fields.len());
            let mut active_ancestors = HashSet::new();
            for field in fields {
                if let Some(filtered) = filter_field_item(
                    field,
                    reader,
                    pdf_slice,
                    page_obj_to_index,
                    redaction_rects,
                    excluded_objects,
                    obj_remap,
                    next_obj_num,
                    xref_offsets,
                    out,
                    &mut active_ancestors,
                    0,
                )? {
                    kept.push(filtered);
                }
            }
            filtered_form.insert(key.clone(), CosValue::Array(kept));
        } else {
            filtered_form.insert(
                key.clone(),
                remap_and_copy_value_with_exclusions(
                    entry,
                    reader,
                    pdf_slice,
                    obj_remap,
                    next_obj_num,
                    xref_offsets,
                    out,
                    excluded_objects,
                    true,
                ),
            );
        }
    }
    Ok(CosValue::Dict(filtered_form))
}

fn collect_xfa_excluded_objects(
    entry: &CosValue,
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    excluded_objects: &mut HashSet<u32>,
) -> PdfResult<()> {
    let mut current = entry.clone();
    let mut seen = HashSet::new();
    while let CosValue::Ref(obj_num, _) = current {
        excluded_objects.insert(obj_num);
        if !seen.insert(obj_num) {
            return Err(PdfError::InvalidPdf(format!(
                "Redaction cannot verify /AcroForm /XFA: cyclic reference to object {obj_num}"
            )));
        }
        current = reader.resolve(pdf_slice, &current).ok_or_else(|| {
            PdfError::InvalidPdf(
                "Redaction cannot verify /AcroForm /XFA: indirect reference is unresolvable".into(),
            )
        })?;
    }
    if let Some(items) = current.as_array() {
        for item in items {
            if let Some((obj_num, _)) = item.as_ref() {
                excluded_objects.insert(obj_num);
            }
        }
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn filter_field_item(
    item: &CosValue,
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    page_obj_to_index: &HashMap<u32, usize>,
    redaction_rects: &HashMap<usize, Vec<PdfRect>>,
    excluded_objects: &mut HashSet<u32>,
    obj_remap: &mut HashMap<u32, u32>,
    next_obj_num: &mut u32,
    xref_offsets: &mut HashMap<u32, usize>,
    out: &mut Vec<u8>,
    active_ancestors: &mut HashSet<u32>,
    depth: usize,
) -> PdfResult<Option<CosValue>> {
    if depth > MAX_ACROFORM_DEPTH {
        return Err(PdfError::InvalidPdf(
            "Redaction cannot verify /AcroForm: field hierarchy exceeds maximum nesting depth"
                .into(),
        ));
    }
    let old_num = item.as_ref().map(|(num, _)| num);
    if let Some(num) = old_num {
        if !active_ancestors.insert(num) {
            return Err(PdfError::InvalidPdf(format!(
                "Redaction cannot verify /AcroForm: cyclic field reference to object {num}"
            )));
        }
    }
    let result = filter_field_item_inner(
        item,
        old_num,
        reader,
        pdf_slice,
        page_obj_to_index,
        redaction_rects,
        excluded_objects,
        obj_remap,
        next_obj_num,
        xref_offsets,
        out,
        active_ancestors,
        depth,
    );
    if let Some(num) = old_num {
        active_ancestors.remove(&num);
    }
    result
}

#[allow(clippy::too_many_arguments)]
fn filter_field_item_inner(
    item: &CosValue,
    old_num: Option<u32>,
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    page_obj_to_index: &HashMap<u32, usize>,
    redaction_rects: &HashMap<usize, Vec<PdfRect>>,
    excluded_objects: &mut HashSet<u32>,
    obj_remap: &mut HashMap<u32, u32>,
    next_obj_num: &mut u32,
    xref_offsets: &mut HashMap<u32, usize>,
    out: &mut Vec<u8>,
    active_ancestors: &mut HashSet<u32>,
    depth: usize,
) -> PdfResult<Option<CosValue>> {
    if old_num.is_some_and(|num| excluded_objects.contains(&num)) {
        return Ok(None);
    }
    let Some(resolved) = reader.resolve(pdf_slice, item) else {
        return Ok(Some(item.clone()));
    };
    let Some(dict) = resolved.as_dict() else {
        return Ok(Some(item.clone()));
    };
    if field_intersects_redaction(reader, pdf_slice, dict, page_obj_to_index, redaction_rects)? {
        if let Some(num) = old_num {
            excluded_objects.insert(num);
        }
        return Ok(None);
    }
    let Some(kids_value) = dict.get("Kids") else {
        // Leaf field/widget: clone it (including /AP and /V payloads) only when it survives.
        return Ok(Some(remap_and_copy_value_with_exclusions(
            item,
            reader,
            pdf_slice,
            obj_remap,
            next_obj_num,
            xref_offsets,
            out,
            excluded_objects,
            true,
        )));
    };
    let resolved_kids = reader.resolve(pdf_slice, kids_value).ok_or_else(|| {
        PdfError::InvalidPdf("Redaction cannot verify /AcroForm field /Kids".into())
    })?;
    let kids = resolved_kids.as_array().ok_or_else(|| {
        PdfError::InvalidPdf("Redaction cannot verify /AcroForm field /Kids: not an array".into())
    })?;

    // Reserve the rebuilt parent object before recursing so `/Parent` back-references from the
    // surviving kids cannot clone the original field (and its removed kids) by accident.
    let reserved_num = old_num.map(|_| {
        let num = *next_obj_num;
        *next_obj_num += 1;
        if let Some(old) = old_num {
            obj_remap.insert(old, num);
        }
        num
    });

    let mut filtered_kids = Vec::with_capacity(kids.len());
    for kid in kids {
        if let Some(next) = filter_field_item(
            kid,
            reader,
            pdf_slice,
            page_obj_to_index,
            redaction_rects,
            excluded_objects,
            obj_remap,
            next_obj_num,
            xref_offsets,
            out,
            active_ancestors,
            depth + 1,
        )? {
            filtered_kids.push(next);
        }
    }
    if filtered_kids.is_empty() {
        if let Some(num) = old_num {
            obj_remap.remove(&num);
            excluded_objects.insert(num);
        }
        return Ok(None);
    }

    let mut rebuilt = BTreeMap::new();
    for (key, entry) in dict {
        if matches!(key.as_str(), "Kids" | "AF" | "AA") {
            continue;
        }
        rebuilt.insert(
            key.clone(),
            remap_and_copy_value_with_exclusions(
                entry,
                reader,
                pdf_slice,
                obj_remap,
                next_obj_num,
                xref_offsets,
                out,
                excluded_objects,
                true,
            ),
        );
    }
    rebuilt.insert("Kids".into(), CosValue::Array(filtered_kids));
    let rebuilt = CosValue::Dict(rebuilt);
    if let Some(new_num) = reserved_num {
        xref_offsets.insert(new_num, out.len());
        let _ = writeln!(out, "{new_num} 0 obj");
        write_cos_value(&rebuilt, out);
        out.extend_from_slice(b"\nendobj\n");
        Ok(Some(CosValue::Ref(new_num, 0)))
    } else {
        Ok(Some(rebuilt))
    }
}

fn remap_and_copy_value(
    val: &CosValue,
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    obj_remap: &mut HashMap<u32, u32>,
    next_obj_num: &mut u32,
    xref_offsets: &mut HashMap<u32, usize>,
    out: &mut Vec<u8>,
) -> CosValue {
    remap_and_copy_value_with_exclusions(
        val,
        reader,
        pdf_slice,
        obj_remap,
        next_obj_num,
        xref_offsets,
        out,
        &HashSet::new(),
        false,
    )
}

/// Identifies object dictionaries (annotations, XObjects, and AcroForm fields) where `/AF` and
/// `/AA` must be stripped during redaction without touching arbitrary resource-name maps.
fn should_strip_af_aa_from_dict(dict: &BTreeMap<String, CosValue>) -> bool {
    if matches!(
        dict.get("Type").and_then(CosValue::as_name),
        Some("Annot" | "XObject")
    ) {
        return true;
    }
    if matches!(
        dict.get("Subtype").and_then(CosValue::as_name),
        Some("Form" | "Image")
    ) {
        return true;
    }
    if dict.contains_key("Subtype") && dict.contains_key("Rect") {
        return true;
    }
    dict.contains_key("FT") || matches!(dict.get("T"), Some(CosValue::Str(_)))
}

// Inline containers are already depth-limited by the COS reader. Walk them in
// document order without imposing a second limit that could discard valid data.
#[allow(clippy::too_many_arguments)]
fn remap_inline_value(
    mut val: CosValue,
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    obj_remap: &mut HashMap<u32, u32>,
    next_obj_num: &mut u32,
    excluded_objects: &HashSet<u32>,
    worklist: &mut VecDeque<(u32, Option<CosValue>)>,
    strip_redaction_keys: bool,
) -> CosValue {
    let mut pending = vec![&mut val];
    while let Some(item) = pending.pop() {
        match item {
            CosValue::Array(items) => pending.extend(items.iter_mut().rev()),
            CosValue::Dict(map) => {
                if strip_redaction_keys && should_strip_af_aa_from_dict(map) {
                    map.remove("AF");
                    map.remove("AA");
                }
                pending.extend(map.values_mut().rev());
            }
            CosValue::Ref(old_num, _) => {
                if excluded_objects.contains(old_num) {
                    *item = CosValue::Null;
                    continue;
                }
                if let Some(&new_num) = obj_remap.get(old_num) {
                    *item = CosValue::Ref(new_num, 0);
                    continue;
                }
                let resolved = reader.read_object(pdf_slice, *old_num);
                // Keep cross-page links from pulling unrelated document trees into a rewrite.
                let object_type = resolved
                    .as_ref()
                    .and_then(CosValue::as_dict)
                    .and_then(|dict| dict.get("Type"))
                    .and_then(CosValue::as_name);
                if matches!(object_type, Some("Page" | "Pages" | "Catalog")) {
                    *item = CosValue::Null;
                    continue;
                }
                let new_num = *next_obj_num;
                *next_obj_num += 1;
                obj_remap.insert(*old_num, new_num);
                worklist.push_back((new_num, resolved));
                *item = CosValue::Ref(new_num, 0);
            }
            _ => {}
        }
    }
    val
}

#[allow(clippy::too_many_arguments)]
fn remap_and_copy_value_with_exclusions(
    val: &CosValue,
    reader: &PdfDocumentReader,
    pdf_slice: &[u8],
    obj_remap: &mut HashMap<u32, u32>,
    next_obj_num: &mut u32,
    xref_offsets: &mut HashMap<u32, usize>,
    out: &mut Vec<u8>,
    excluded_objects: &HashSet<u32>,
    strip_redaction_keys: bool,
) -> CosValue {
    let mut worklist = VecDeque::new();
    let root_remapped = remap_inline_value(
        val.clone(),
        reader,
        pdf_slice,
        obj_remap,
        next_obj_num,
        excluded_objects,
        &mut worklist,
        strip_redaction_keys,
    );

    while let Some((new_num, resolved_opt)) = worklist.pop_front() {
        if let Some(resolved_obj) = resolved_opt {
            match resolved_obj {
                CosValue::Stream {
                    mut dict,
                    data_range,
                } => {
                    let raw_data =
                        if data_range.0 <= data_range.1 && data_range.1 <= pdf_slice.len() {
                            &pdf_slice[data_range.0..data_range.1]
                        } else {
                            &[]
                        };
                    // Replace indirect /Length directly to avoid copying orphan length objects
                    dict.remove("Length");
                    if strip_redaction_keys {
                        dict.remove("AF");
                        dict.remove("AA");
                    }
                    let remapped_dict = match remap_inline_value(
                        CosValue::Dict(dict),
                        reader,
                        pdf_slice,
                        obj_remap,
                        next_obj_num,
                        excluded_objects,
                        &mut worklist,
                        strip_redaction_keys,
                    ) {
                        CosValue::Dict(mut d) => {
                            d.insert("Length".to_string(), CosValue::Int(raw_data.len() as i64));
                            d
                        }
                        _ => BTreeMap::new(),
                    };
                    xref_offsets.insert(new_num, out.len());
                    let _ = writeln!(out, "{new_num} 0 obj");
                    write_cos_value(&CosValue::Dict(remapped_dict), out);
                    out.extend_from_slice(b"\nstream\n");
                    out.extend_from_slice(raw_data);
                    out.extend_from_slice(b"\nendstream\nendobj\n");
                }
                other => {
                    let remapped = remap_inline_value(
                        other,
                        reader,
                        pdf_slice,
                        obj_remap,
                        next_obj_num,
                        excluded_objects,
                        &mut worklist,
                        strip_redaction_keys,
                    );
                    xref_offsets.insert(new_num, out.len());
                    let _ = writeln!(out, "{new_num} 0 obj");
                    write_cos_value(&remapped, out);
                    out.extend_from_slice(b"\nendobj\n");
                }
            }
        } else {
            // Unresolvable reference: emit null object so xref remains strictly valid
            xref_offsets.insert(new_num, out.len());
            let _ = write!(out, "{new_num} 0 obj\nnull\nendobj\n");
        }
    }

    root_remapped
}

thread_local! {
    static FLATE_COMPRESSOR: RefCell<Option<(Compression, Compress)>> = const { RefCell::new(None) };
}

pub(crate) fn flate_compress(data: &[u8], level: Compression) -> PdfResult<Vec<u8>> {
    FLATE_COMPRESSOR.with(|cell| {
        let mut slot = cell.borrow_mut();
        let comp = match slot.as_mut() {
            Some((cached_level, comp)) if *cached_level == level => {
                comp.reset();
                comp
            }
            _ => {
                *slot = Some((level, Compress::new(level, true)));
                &mut slot.as_mut().expect("compressor initialized").1
            }
        };
        let mut out = Vec::with_capacity(data.len() / 2 + 64);
        let mut in_pos = 0usize;
        loop {
            let before_in = comp.total_in();
            let before_out = comp.total_out();
            if out.len() == out.capacity() {
                out.reserve(out.capacity().max(256));
            }
            let status = comp
                .compress_vec(&data[in_pos..], &mut out, FlushCompress::Finish)
                .map_err(|e| PdfError::Io(e.to_string()))?;
            in_pos += (comp.total_in() - before_in) as usize;
            match status {
                Status::StreamEnd => return Ok(out),
                Status::Ok => {
                    if comp.total_in() == before_in && comp.total_out() == before_out {
                        out.reserve(out.capacity().max(256));
                    }
                }
                Status::BufError => {
                    out.reserve(out.capacity().max(256));
                }
            }
        }
    })
}

pub(crate) fn write_precompressed_stream_object(
    out: &mut Vec<u8>,
    obj_num: u32,
    compressed: &[u8],
    extra_dict: &str,
) {
    if extra_dict.is_empty() {
        let _ = write!(
            out,
            "{obj_num} 0 obj\n<< /Length {} /Filter /FlateDecode >>\nstream\n",
            compressed.len()
        );
    } else {
        let _ = write!(
            out,
            "{obj_num} 0 obj\n<< /Length {} /Filter /FlateDecode {extra_dict} >>\nstream\n",
            compressed.len()
        );
    }
    out.extend_from_slice(compressed);
    out.extend_from_slice(b"\nendstream\nendobj\n");
}

pub(crate) fn write_stream_object(
    out: &mut Vec<u8>,
    obj_num: u32,
    data: &[u8],
    extra_dict: &str,
    compression: StreamCompression,
) -> PdfResult<()> {
    let effective_compression = if compression == StreamCompression::Fast
        && data.len() <= INCREMENTAL_FLATE_MIN_STREAM_BYTES
    {
        StreamCompression::None
    } else {
        compression
    };
    if let Some(level) = effective_compression.flate_level() {
        let compressed = flate_compress(data, level)?;
        write_precompressed_stream_object(out, obj_num, &compressed, extra_dict);
        return Ok(());
    } else {
        if extra_dict.is_empty() {
            let _ = write!(
                out,
                "{obj_num} 0 obj\n<< /Length {} >>\nstream\n",
                data.len()
            );
        } else {
            let _ = write!(
                out,
                "{obj_num} 0 obj\n<< /Length {} {extra_dict} >>\nstream\n",
                data.len()
            );
        }
        out.extend_from_slice(data);
    }
    out.extend_from_slice(b"\nendstream\nendobj\n");
    Ok(())
}

fn find_last_startxref(pdf: &[u8]) -> Option<usize> {
    let tail_start = pdf.len().saturating_sub(4096);
    let tail = &pdf[tail_start..];
    let marker = b"startxref";
    let rel = tail.windows(marker.len()).rposition(|w| w == marker)?;
    let rest = &pdf[tail_start + rel + marker.len()..];
    let text = String::from_utf8_lossy(rest);
    text.split_whitespace().next()?.parse::<usize>().ok()
}

fn write_pdf_name(name: &str, out: &mut Vec<u8>) {
    out.push(b'/');
    for &b in name.as_bytes() {
        let needs_escape = !(0x21..=0x7E).contains(&b)
            || matches!(
                b,
                b'#' | b'(' | b')' | b'<' | b'>' | b'[' | b']' | b'{' | b'}' | b'/' | b'%'
            );
        if needs_escape {
            out.push(b'#');
            out.push(HEX_UPPER[(b >> 4) as usize]);
            out.push(HEX_UPPER[(b & 0x0F) as usize]);
        } else {
            out.push(b);
        }
    }
}

fn write_pdf_int(i: i64, out: &mut Vec<u8>) {
    let _ = write!(out, "{i}");
}

fn write_paint_number(num: PaintNumber, out: &mut Vec<u8>) {
    match num {
        PaintNumber::Int(i) => write_pdf_int(i, out),
        PaintNumber::Real(bits) => write_pdf_real(f64::from_bits(bits), out),
    }
}

fn write_pdf_real(r: f64, out: &mut Vec<u8>) {
    if !r.is_finite() || r.abs() < 1e-12 {
        out.push(b'0');
        return;
    }
    let start = out.len();
    let _ = write!(out, "{r:.11}");
    while out.len() > start && out.last() == Some(&b'0') {
        out.pop();
    }
    if out.len() > start && out.last() == Some(&b'.') {
        out.pop();
    }
    if out.len() == start || &out[start..] == b"-0" {
        out.truncate(start);
        out.push(b'0');
    }
}

pub(crate) fn write_cos_value(val: &CosValue, out: &mut Vec<u8>) {
    match val {
        CosValue::Null => out.extend_from_slice(b"null"),
        CosValue::Bool(b) => out.extend_from_slice(if *b { b"true" } else { b"false" }),
        CosValue::Int(i) => write_pdf_int(*i, out),
        CosValue::Real(r) => write_pdf_real(*r, out),
        CosValue::Name(n) => write_pdf_name(n, out),
        CosValue::Str(bytes) => {
            out.push(b'<');
            push_hex_bytes(bytes, out);
            out.push(b'>');
        }
        CosValue::Ref(num, gen) => {
            let _ = write!(out, "{num} {gen} R");
        }
        CosValue::Array(items) => {
            out.push(b'[');
            for (idx, item) in items.iter().enumerate() {
                if idx > 0 {
                    out.push(b' ');
                }
                write_cos_value(item, out);
            }
            out.push(b']');
        }
        CosValue::Dict(map) | CosValue::Stream { dict: map, .. } => {
            out.extend_from_slice(b"<< ");
            for (k, v) in map {
                write_pdf_name(k, out);
                out.push(b' ');
                write_cos_value(v, out);
                out.push(b' ');
            }
            out.extend_from_slice(b">>");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::scene::{FormXObjectMeta, GroupNode, PageScene, PdfMatrix, PdfRect};

    #[test]
    fn underlay_skips_decoding_untouched_form_xobject_and_avoids_incremental_reparse() {
        // Build a 2-page PDF where page 0 references an untouched Form XObject (/BadForm)
        // whose stream claims /Filter /FlateDecode with intentionally invalid zlib bytes.
        // If FormCompiler::rewrite unconditionally decodes untouched Form XObjects,
        // decode_content_stream will fail. With dirty-form pruning, the raw bytes are
        // copied verbatim via remap_and_copy_value in a single pass.
        let bad_payload = b"UNTOUCHED_INVALID_ZLIB_PAYLOAD";
        let page0_stream = b"q /BadForm Do Q\nBT /F1 12 Tf 1 0 0 1 72 700 Tm (Top) Tj ET";
        let page1_stream = b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (PageTwoUnrelated) Tj ET";

        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R 7 0 R] /Count 2 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> /XObject << /BadForm 6 0 R >> >> /Contents 4 0 R >>"
                    .to_vec(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", page0_stream)),
            (
                5,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
            ),
            (
                6,
                crate::test_pdf_builder::stream_obj(
                    "/Type /XObject /Subtype /Form /BBox [0 0 100 100] /Filter /FlateDecode",
                    bad_payload,
                ),
            ),
            (
                7,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 8 0 R >>"
                    .to_vec(),
            ),
            (8, crate::test_pdf_builder::stream_obj("", page1_stream)),
        ]);

        let reader = PdfDocumentReader::parse(&pdf).expect("parse synthetic pdf");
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
                children: vec![Arc::new(SceneNode::Group(GroupNode {
                    id: "form-0".to_string(),
                    bounds_pt: PdfRect::default(),
                    transform: PdfMatrix::default(),
                    mcid: None,
                    form_meta: Some(FormXObjectMeta {
                        form_obj_num: 6,
                        xobject_name: "BadForm".to_string(),
                        instance: 1,
                        do_op_span: (2, 13),
                    }),
                    children: Vec::new(),
                }))],
            },
            promoted_node_ids: HashSet::new(),
            removed_spans: Vec::new(),
            obstacles: Arc::new(Vec::new()),
            columns: Arc::new(Vec::new()),
            page_font_keys: Arc::new(Vec::new()),
            form_font_keys: Arc::new(HashMap::new()),
        };

        let scratch = SceneToPdfCompiler::build_layer_preview_pdfs_with_raw(
            &reader,
            &pdf,
            &scene,
            page0_stream,
        )
        .expect("untouched Form XObject must not be decoded during underlay build");

        assert!(scratch.overlay_pdf.is_none());
        let underlay_reader =
            PdfDocumentReader::parse(&scratch.underlay_pdf).expect("parse underlay");
        assert_eq!(underlay_reader.page_count(), 1);
        let underlay_slice = underlay_reader.pdf_slice(&scratch.underlay_pdf);
        let underlay_page = underlay_reader
            .page(underlay_slice, 0)
            .expect("underlay page 0");
        let xobjs = underlay_page
            .resources
            .get("XObject")
            .and_then(|v| underlay_reader.resolve(underlay_slice, v))
            .and_then(|v| v.into_dict())
            .expect("underlay XObject dict");
        let bad_form_ref = xobjs.get("BadForm").expect("BadForm entry");
        let bad_form_obj = underlay_reader
            .resolve(underlay_slice, bad_form_ref)
            .expect("resolve BadForm");
        match bad_form_obj {
            CosValue::Stream { data_range, .. } => {
                assert_eq!(
                    &underlay_slice[data_range.0..data_range.1],
                    bad_payload,
                    "untouched Form XObject stream bytes must be copied verbatim"
                );
            }
            other => panic!("expected Form XObject stream, got {other:?}"),
        }
        assert!(
            !scratch
                .underlay_pdf
                .windows(b"PageTwoUnrelated".len())
                .any(|w| w == b"PageTwoUnrelated"),
            "1-page underlay must not copy unrelated pages"
        );
    }

    #[test]
    fn build_layer_preview_pdfs_with_raw_has_no_incremental_reparse_fallback() {
        let src = include_str!("compiler.rs");
        let start = src
            .find("pub fn build_layer_preview_pdfs_with_raw(")
            .expect("find build_layer_preview_pdfs_with_raw");
        let end = src[start..]
            .find("fn suppressed_stream(")
            .map(|rel| start + rel)
            .expect("find suppressed_stream");
        let fn_body = &src[start..end];
        assert!(
            !fn_body.contains("compile_incremental"),
            "build_layer_preview_pdfs_with_raw must not fall back to compile_incremental"
        );
        assert!(
            !fn_body.contains("PdfDocumentReader::parse"),
            "build_layer_preview_pdfs_with_raw must not reparse the document"
        );
    }

    #[test]
    fn flate_compress_supports_fast_and_default_levels() {
        use std::io::Read;
        let mut payload = Vec::new();
        for i in 0..128u32 {
            let y = 720 - (i % 50) * 14;
            let _ = writeln!(
                payload,
                "BT /F1 12 Tf 72 {y} Td (Line {i:03}: Hello World! Sample PDF text {i}.) Tj ET"
            );
        }
        let fast = flate_compress(&payload, Compression::fast()).expect("fast flate");
        let default = flate_compress(&payload, Compression::default()).expect("default flate");

        // Both must be valid zlib streams that decompress back to the exact original payload.
        let mut fast_dec = Vec::new();
        flate2::read::ZlibDecoder::new(fast.as_slice())
            .read_to_end(&mut fast_dec)
            .expect("decompress fast");
        let mut default_dec = Vec::new();
        flate2::read::ZlibDecoder::new(default.as_slice())
            .read_to_end(&mut default_dec)
            .expect("decompress default");
        assert_eq!(fast_dec, payload);
        assert_eq!(default_dec, payload);
        assert!(
            default.len() <= fast.len(),
            "default level-6 output ({}) should be at least as compact as level-1 ({})",
            default.len(),
            fast.len()
        );
    }

    #[test]
    fn ephemeral_preview_and_layers_emit_uncompressed_streams() {
        // Minimal valid single-page PDF
        let stream = b"BT /F1 12 Tf 72 720 Td (Hello) Tj ET";
        let pdf = crate::test_pdf_builder::build_single_page_helvetica_pdf(
            stream, 612.0, 792.0, false, false,
        );

        let reader = PdfDocumentReader::parse(&pdf).expect("parse pdf");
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
                children: Vec::new(),
            },
            promoted_node_ids: HashSet::new(),
            removed_spans: Vec::new(),
            obstacles: Arc::new(Vec::new()),
            columns: Arc::new(Vec::new()),
            page_font_keys: Arc::new(Vec::new()),
            form_font_keys: Arc::new(HashMap::new()),
        };
        let layouts = HashMap::new();

        let preview = SceneToPdfCompiler::compile_single_page_preview_with_raw_and_cache(
            &reader, &pdf, &scene, stream, &layouts, None, None,
        )
        .expect("single page preview");
        let preview_reader = PdfDocumentReader::parse(&preview).expect("parse preview");
        let preview_slice = preview_reader.pdf_slice(&preview);
        let preview_obj = preview_reader
            .read_object(preview_slice, 4)
            .expect("preview content stream obj 4");
        assert!(
            preview_obj
                .as_dict()
                .and_then(|d| d.get("Filter"))
                .is_none(),
            "ephemeral preview content stream must omit /Filter /FlateDecode"
        );
        let preview_decoded = preview_reader
            .read_page_content_bytes(
                preview_slice,
                preview_reader.page(preview_slice, 0).expect("page 0"),
            )
            .expect("decode preview content");
        assert_eq!(preview_decoded, stream);

        let previews =
            SceneToPdfCompiler::build_layer_preview_pdfs_with_raw(&reader, &pdf, &scene, stream)
                .expect("layer preview pdfs");
        let underlay_reader =
            PdfDocumentReader::parse(&previews.underlay_pdf).expect("parse underlay");
        let underlay_slice = underlay_reader.pdf_slice(&previews.underlay_pdf);
        let underlay_obj = underlay_reader
            .read_object(underlay_slice, 4)
            .expect("underlay content stream obj 4");
        assert!(
            underlay_obj
                .as_dict()
                .and_then(|d| d.get("Filter"))
                .is_none(),
            "ephemeral underlay content stream must omit /Filter /FlateDecode"
        );
        let underlay_decoded = underlay_reader
            .read_page_content_bytes(
                underlay_slice,
                underlay_reader.page(underlay_slice, 0).expect("page 0"),
            )
            .expect("decode underlay content");
        assert_eq!(underlay_decoded, stream);
    }

    #[test]
    fn compile_incremental_on_hybrid_xref_stm_avoids_obj_collisions_and_preserves_compressed_objects(
    ) {
        // Build a 2-page hybrid-reference PDF whose classic trailer `/Size` (8) is smaller than
        // compressed objects in `/XRefStm` (font obj 12 and untouched page 1 obj 15).
        let page0_stream = b"BT /F1 12 Tf 1 0 0 1 72 720 Tm (HelloHybrid) Tj ET";
        let page1_stream = b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (UntouchedPageTwo) Tj ET";

        let mut pdf = Vec::new();
        pdf.extend_from_slice(b"%PDF-1.5\n");
        let mut classic_in_use: BTreeMap<u32, usize> = BTreeMap::new();

        classic_in_use.insert(1, pdf.len());
        pdf.extend_from_slice(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

        classic_in_use.insert(2, pdf.len());
        pdf.extend_from_slice(
            b"2 0 obj\n<< /Type /Pages /Kids [3 0 R 15 0 R] /Count 2 >>\nendobj\n",
        );

        classic_in_use.insert(4, pdf.len());
        pdf.extend_from_slice(
            format!(
                "4 0 obj\n<< /Length {} >>\nstream\n{}\nendstream\nendobj\n",
                page0_stream.len(),
                std::str::from_utf8(page0_stream).unwrap()
            )
            .as_bytes(),
        );

        classic_in_use.insert(5, pdf.len());
        pdf.extend_from_slice(
            format!(
                "5 0 obj\n<< /Length {} >>\nstream\n{}\nendstream\nendobj\n",
                page1_stream.len(),
                std::str::from_utf8(page1_stream).unwrap()
            )
            .as_bytes(),
        );

        // ObjStm 6 holds compressed Page 0 (obj 3), compressed Font (obj 12), and compressed Page 1 (obj 15).
        let obj_stm_entries: &[(u32, &str)] = &[
            (
                3,
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 12 0 R >> >> /Contents 4 0 R >>",
            ),
            (12, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"),
            (
                15,
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 12 0 R >> >> /Contents 5 0 R >>",
            ),
        ];
        let mut body = Vec::new();
        let mut rel_offsets = Vec::with_capacity(obj_stm_entries.len());
        for (_, obj_src) in obj_stm_entries {
            rel_offsets.push(body.len());
            body.extend_from_slice(obj_src.as_bytes());
            body.push(b'\n');
        }
        let mut header = String::new();
        for ((obj_num, _), rel_off) in obj_stm_entries.iter().zip(rel_offsets.iter()) {
            header.push_str(&format!("{obj_num} {rel_off} "));
        }
        let first = header.len();
        let mut obj_stm_payload = header.into_bytes();
        obj_stm_payload.extend_from_slice(&body);
        let obj_stm_compressed =
            flate_compress(&obj_stm_payload, Compression::default()).expect("compress ObjStm");

        classic_in_use.insert(6, pdf.len());
        pdf.extend_from_slice(
            format!(
                "6 0 obj\n<< /Type /ObjStm /N {} /First {} /Filter /FlateDecode /Length {} >>\nstream\n",
                obj_stm_entries.len(),
                first,
                obj_stm_compressed.len()
            )
            .as_bytes(),
        );
        pdf.extend_from_slice(&obj_stm_compressed);
        pdf.extend_from_slice(b"\nendstream\nendobj\n");

        // Hybrid /XRefStm (obj 7) indexing compressed objs 3, 12, 15 and itself (7).
        let xref_stm_offset = pdf.len();
        let mut xref_stm_raw = Vec::new();
        for (idx, _) in obj_stm_entries.iter().enumerate() {
            xref_stm_raw.push(2u8);
            xref_stm_raw.extend_from_slice(&6u32.to_be_bytes());
            xref_stm_raw.extend_from_slice(&(idx as u16).to_be_bytes());
        }
        xref_stm_raw.push(1u8);
        xref_stm_raw.extend_from_slice(&(xref_stm_offset as u32).to_be_bytes());
        xref_stm_raw.extend_from_slice(&0u16.to_be_bytes());
        let xref_stm_compressed =
            flate_compress(&xref_stm_raw, Compression::default()).expect("compress XRefStm");

        pdf.extend_from_slice(
            format!(
                "7 0 obj\n<< /Type /XRef /Size 16 /W [1 4 2] /Index [3 1 12 1 15 1 7 1] /Filter /FlateDecode /Length {} >>\nstream\n",
                xref_stm_compressed.len()
            )
            .as_bytes(),
        );
        pdf.extend_from_slice(&xref_stm_compressed);
        pdf.extend_from_slice(b"\nendstream\nendobj\n");

        // Classic xref table with `/Size 8` and `f` stub for compressed Page 0 (obj 3).
        let classic_xref_offset = pdf.len();
        pdf.extend_from_slice(b"xref\n0 7\n0000000000 65535 f \n");
        for num in 1..7u32 {
            if let Some(&off) = classic_in_use.get(&num) {
                let _ = writeln!(pdf, "{off:010} 00000 n ");
            } else {
                pdf.extend_from_slice(b"0000000000 65535 f \n");
            }
        }
        pdf.extend_from_slice(
            format!(
                "trailer\n<< /Size 8 /Root 1 0 R /XRefStm {xref_stm_offset} >>\nstartxref\n{classic_xref_offset}\n%%EOF\n"
            )
            .as_bytes(),
        );

        let reader = PdfDocumentReader::parse(&pdf).expect("parse hybrid PDF");
        assert!(!reader.uses_xref_stream());
        assert_eq!(reader.page_count(), 2);

        // Mutate page 0 by removing the `(HelloHybrid) Tj` span via incremental save.
        let remove_start = page0_stream
            .windows(b"(HelloHybrid) Tj".len())
            .position(|w| w == b"(HelloHybrid) Tj")
            .expect("find show op");
        let remove_end = remove_start + b"(HelloHybrid) Tj".len();
        let scene = Arc::new(PageScene {
            page_index: 0,
            width_pt: 612.0,
            height_pt: 792.0,
            revision: 1,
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
                children: Vec::new(),
            },
            promoted_node_ids: HashSet::new(),
            removed_spans: vec![RemovedSpan {
                form_instance: None,
                span: (remove_start, remove_end),
                is_text_show: true,
                show_op_kind: crate::scene::ShowOpKind::Tj,
                text_state_after: TextStateSnapshot::default(),
                line_matrix_after: PdfMatrix::default(),
                text_matrix_after: PdfMatrix::default(),
                has_following_direct_show: false,
            }],
            obstacles: Arc::new(Vec::new()),
            columns: Arc::new(Vec::new()),
            page_font_keys: Arc::new(Vec::new()),
            form_font_keys: Arc::new(HashMap::new()),
        });

        let saved = SceneToPdfCompiler::compile_incremental(
            &reader,
            &pdf,
            &[(&0usize, &scene)],
            &HashMap::new(),
            CompileOptions {
                force_splice_promoted: false,
                compression: StreamCompression::Fast,
                min_flate_stream_bytes: Some(INCREMENTAL_FLATE_MIN_STREAM_BYTES),
                max_flate_stream_bytes: Some(INCREMENTAL_FLATE_MAX_STREAM_BYTES),
            },
            &mut RawContentSource::None,
            None,
        )
        .expect("compile_incremental on hybrid PDF");

        let reopened =
            PdfDocumentReader::parse(&saved).expect("reopen incrementally saved hybrid PDF");
        assert_eq!(reopened.page_count(), 2);
        let last_trailer_pos = saved
            .windows(b"trailer\n".len())
            .rposition(|w| w == b"trailer\n")
            .expect("find appended incremental trailer");
        let last_trailer_str =
            std::str::from_utf8(&saved[last_trailer_pos..]).expect("utf8 trailer tail");
        assert!(
            !last_trailer_str.contains("/XRefStm"),
            "incremental classic trailer must strip /XRefStm: {last_trailer_str}"
        );
        assert!(
            last_trailer_str.contains(&format!("/Prev {classic_xref_offset}")),
            "incremental classic trailer must chain /Prev to prior hybrid xref: {last_trailer_str}"
        );
        let new_size = reopened
            .trailer()
            .get("Size")
            .and_then(|v| v.as_int())
            .expect("new trailer /Size");
        assert!(
            new_size > 16,
            "new /Size ({new_size}) must exceed highest compressed object number (15) + 1"
        );

        // Page 0 points to a newly allocated content stream (> 15) and reflects the edit.
        let page0 = reopened.page(&saved, 0).expect("reopened page 0");
        let page0_dict = reopened
            .read_object(&saved, page0.obj_num)
            .and_then(|v| v.into_dict())
            .expect("reopened page 0 dict");
        let new_stream_num = page0_dict
            .get("Contents")
            .and_then(|v| v.as_ref())
            .map(|(n, _)| n)
            .expect("page 0 Contents ref");
        assert!(
            new_stream_num >= 16,
            "newly allocated stream obj {new_stream_num} must not collide with compressed objs <= 15"
        );
        let reopened_p0_bytes = reopened
            .read_page_content_bytes(&saved, page0)
            .expect("read reopened page 0 content");
        assert!(
            !std::str::from_utf8(&reopened_p0_bytes)
                .unwrap_or_default()
                .contains("HelloHybrid"),
            "reopened page 0 must reflect the incremental edit"
        );

        // Untouched compressed font (12) and untouched compressed page 1 (15) remain intact.
        let font = reopened
            .read_object(&saved, 12)
            .expect("compressed font 12 intact");
        assert_eq!(
            font.as_dict()
                .and_then(|d| d.get("BaseFont"))
                .and_then(|v| v.as_name()),
            Some("Helvetica")
        );
        let page1 = reopened.page(&saved, 1).expect("reopened page 1");
        assert_eq!(page1.obj_num, 15);
        let reopened_p1_bytes = reopened
            .read_page_content_bytes(&saved, page1)
            .expect("read reopened page 1 content");
        assert!(std::str::from_utf8(&reopened_p1_bytes)
            .unwrap_or_default()
            .contains("UntouchedPageTwo"));
    }

    #[test]
    fn splice_stream_coalesces_consecutive_removed_spans_and_elides_before_et() {
        let make_removed = |stream: &[u8], needle: &[u8]| {
            let start = stream
                .windows(needle.len())
                .position(|w| w == needle)
                .expect("find needle");
            RemovedSpan {
                form_instance: None,
                span: (start, start + needle.len()),
                is_text_show: true,
                show_op_kind: crate::scene::ShowOpKind::Tj,
                text_state_after: TextStateSnapshot {
                    font_key: Arc::from("F1"),
                    font_size_pt: 12.0,
                    ..TextStateSnapshot::default()
                },
                line_matrix_after: PdfMatrix {
                    a: 1.0,
                    b: 0.0,
                    c: 0.0,
                    d: 1.0,
                    e: 72.0,
                    f: 700.0,
                },
                text_matrix_after: PdfMatrix {
                    a: 1.0,
                    b: 0.0,
                    c: 0.0,
                    d: 1.0,
                    e: 120.0,
                    f: 700.0,
                },
                has_following_direct_show: false,
            }
        };

        let make_scene = |removed_spans: Vec<RemovedSpan>| PageScene {
            page_index: 0,
            width_pt: 612.0,
            height_pt: 792.0,
            revision: 1,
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
                children: Vec::new(),
            },
            promoted_node_ids: HashSet::new(),
            removed_spans,
            obstacles: Arc::new(Vec::new()),
            columns: Arc::new(Vec::new()),
            page_font_keys: Arc::new(Vec::new()),
            form_font_keys: Arc::new(HashMap::new()),
        };

        // Case 1: Three consecutive removed spans ending immediately before ET -> 0 restores.
        let stream_et = b"BT /F1 12 Tf 72 700 Td (One) Tj 20 0 Td (Two) Tj 20 0 Td (Three) Tj ET";
        let scene_et = make_scene(vec![
            make_removed(stream_et, b"(One) Tj"),
            make_removed(stream_et, b"(Two) Tj"),
            make_removed(stream_et, b"(Three) Tj"),
        ]);
        let mut ext_gstates_et = ExtGStateRegistry::default();
        let spliced_et = SceneToPdfCompiler::splice_stream(
            &scene_et,
            [0.0, 0.0, 612.0, 792.0],
            0,
            stream_et,
            &HashMap::new(),
            false,
            &[],
            &mut ext_gstates_et,
        );
        let spliced_et_str = std::str::from_utf8(&spliced_et).expect("utf8");
        assert_eq!(
            spliced_et_str.matches(" Tm\n").count(),
            0,
            "removed spans ending at ET must emit zero state restores: {spliced_et_str}"
        );

        // Case 2: Three consecutive removed spans followed by an unedited sibling -> exactly 1 restore.
        let stream_sib = b"BT /F1 12 Tf 72 700 Td (One) Tj 20 0 Td (Two) Tj 20 0 Td (Three) Tj 0 -14 Td (Sibling) Tj ET";
        let scene_sib = make_scene(vec![
            make_removed(stream_sib, b"(One) Tj"),
            make_removed(stream_sib, b"(Two) Tj"),
            make_removed(stream_sib, b"(Three) Tj"),
        ]);
        let mut ext_gstates_sib = ExtGStateRegistry::default();
        let spliced_sib = SceneToPdfCompiler::splice_stream(
            &scene_sib,
            [0.0, 0.0, 612.0, 792.0],
            0,
            stream_sib,
            &HashMap::new(),
            false,
            &[],
            &mut ext_gstates_sib,
        );
        let spliced_sib_str = std::str::from_utf8(&spliced_sib).expect("utf8");
        assert_eq!(
            spliced_sib_str.matches(" Tm\n").count(),
            1,
            "consecutive removed spans before an unedited sibling must coalesce to 1 restore: {spliced_sib_str}"
        );
        assert!(spliced_sib_str.contains("(Sibling) Tj"));
    }

    fn build_single_page_pdf_with_objects(
        extra_catalog: &str,
        resources: &str,
        content: &[u8],
        extra_objs: &[(u32, Vec<u8>)],
    ) -> Vec<u8> {
        let mut objects = vec![
            (
                1,
                format!("<< /Type /Catalog /Pages 2 0 R {extra_catalog} >>").into_bytes(),
            ),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                format!(
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources {resources} /Contents 4 0 R >>"
                )
                .into_bytes(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", content)),
        ];
        objects.extend(extra_objs.iter().cloned());
        crate::test_pdf_builder::build_pdf(objects)
    }

    #[test]
    fn redaction_prunes_image_xobject_and_strips_inline_image_canaries() {
        use crate::{PdfSession, SaveMode};

        // 1) Image XObject /Im1 with payload XOBJ_CANARY_DATA placed at PDF [10..60, 100..150]
        // (visual top-down y in [50..100] on a 200pt tall page).
        let xobj_payload = b"XOBJ_CANARY_DATA";
        let mut im1 = format!(
            "<< /Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceGray /BitsPerComponent 8 /Length {} >>\nstream\n",
            xobj_payload.len()
        )
        .into_bytes();
        im1.extend_from_slice(xobj_payload);
        im1.extend_from_slice(b"\nendstream");

        let xobj_pdf = build_single_page_pdf_with_objects(
            "",
            "<< /XObject << /Im1 5 0 R >> >>",
            b"q 50 0 0 50 10 100 cm /Im1 Do Q",
            &[(5, im1)],
        );
        let mut session = PdfSession::open(Arc::new(xobj_pdf), None).expect("open xobj pdf");
        let redact_rect = PdfRect {
            left: 5.0,
            top: 45.0,
            right: 65.0,
            bottom: 105.0,
        };
        let (_frame, stripped) = session
            .redact_region(0, redact_rect, 0xFF00_0000, 1000)
            .expect("redact xobj");
        assert!(stripped >= 1, "expected Image XObject to be stripped");
        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("full optimize save");
        assert!(
            !saved.windows(xobj_payload.len()).any(|w| w == xobj_payload),
            "Image XObject canary bytes must not appear anywhere in compiled PDF"
        );

        // 2) Inline image BI /W 4 /H 4 /CS /G /BPC 8 ID INLINE_CANARY_16 EI
        let inline_content =
            b"q 50 0 0 50 10 100 cm BI /W 4 /H 4 /CS /G /BPC 8 ID INLINE_CANARY_16 EI Q";
        let inline_pdf = build_single_page_pdf_with_objects("", "<< >>", inline_content, &[]);
        let mut session = PdfSession::open(Arc::new(inline_pdf), None).expect("open inline pdf");
        let (_frame, stripped) = session
            .redact_region(0, redact_rect, 0xFF00_0000, 1000)
            .expect("redact inline image");
        assert!(stripped >= 1, "expected inline image to be stripped");
        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("full optimize save");
        let reader = PdfDocumentReader::parse(&saved).expect("parse saved inline pdf");
        let decompressed = reader
            .read_page_content_bytes(&saved, reader.page(&saved, 0).expect("page 0"))
            .expect("read decompressed content");
        assert!(
            !decompressed
                .windows(b"INLINE_CANARY_16".len())
                .any(|w| w == b"INLINE_CANARY_16"),
            "Inline image canary bytes must not appear in decompressed page content stream"
        );
    }

    #[test]
    fn redaction_retains_shared_xobject_for_unredacted_page_and_prunes_when_both_redacted() {
        use crate::{PdfSession, SaveMode};

        let canary = b"SHARED_XOBJ_DATA";
        let stream = b"q 50 0 0 50 10 100 cm /Im1 Do Q";
        let s_body = crate::test_pdf_builder::stream_obj("", stream);
        let im_body = crate::test_pdf_builder::stream_obj(
            "/Type /XObject /Subtype /Image /Width 4 /Height 4 /ColorSpace /DeviceGray /BitsPerComponent 8",
            canary,
        );
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources 7 0 R /Contents 5 0 R >>"
                    .to_vec(),
            ),
            (
                4,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources 7 0 R /Contents 6 0 R >>"
                    .to_vec(),
            ),
            (5, s_body.clone()),
            (6, s_body),
            (7, b"<< /XObject << /Im1 8 0 R >> >>".to_vec()),
            (8, im_body),
        ]);

        let redact_rect = PdfRect {
            left: 5.0,
            top: 45.0,
            right: 65.0,
            bottom: 105.0,
        };

        // Redact only page 0 -> page 1 still references /Im1 so canary is retained.
        let mut session = PdfSession::open(Arc::new(pdf.clone()), None).expect("open shared pdf");
        session
            .redact_region(0, redact_rect, 0xFF00_0000, 1000)
            .expect("redact page 0");
        let saved_partial = session
            .compile_save(SaveMode::FullOptimize)
            .expect("save partial");
        assert!(
            saved_partial.windows(canary.len()).any(|w| w == canary),
            "shared XObject must be retained while page 1 still references it"
        );

        // Redact both page 0 and page 1 -> canary must be completely pruned.
        session
            .redact_region(1, redact_rect, 0xFF00_0000, 1000)
            .expect("redact page 1");
        let saved_both = session
            .compile_save(SaveMode::FullOptimize)
            .expect("save both");
        assert!(
            !saved_both.windows(canary.len()).any(|w| w == canary),
            "shared XObject must be pruned once redacted on all pages"
        );
    }

    #[test]
    fn redaction_rejects_cyclic_acroform_kids_without_stack_overflow() {
        use crate::{PdfSession, SaveMode};

        let pdf = build_single_page_pdf_with_objects(
            "/AcroForm << /Fields [ 5 0 R ] >>",
            "<< >>",
            b"",
            &[(5, b"<< /T (field) /Kids [ 5 0 R ] >>".to_vec())],
        );
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open cyclic acroform pdf");
        let _ = session
            .redact_region(
                0,
                PdfRect {
                    left: 10.0,
                    top: 10.0,
                    right: 50.0,
                    bottom: 50.0,
                },
                0xFF00_0000,
                1,
            )
            .expect("redact region");
        let res = session.compile_save(SaveMode::FullOptimize);
        assert!(
            matches!(res, Err(PdfError::InvalidPdf(_))),
            "expected InvalidPdf on cyclic /AcroForm /Kids, got {res:?}"
        );
    }

    #[test]
    fn redaction_strips_single_stream_xfa_and_preserves_non_xfa_acroform_entries() {
        use crate::{PdfSession, SaveMode};

        let field_canary = "CANARY_ACROFORM_FIELD_SECRET";
        let xfa_canary = "CANARY_XFA_DATASET_SECRET";
        let kept_value = "PUBLIC_NON_REDACTED_VALUE";

        let xfa_xml = format!(
            "<xdp:xdp><xfa:datasets><xfa:data><secret>{xfa_canary}</secret></xfa:data></xfa:datasets></xdp:xdp>"
        );
        let xfa_stream = format!(
            "<< /Length {} >>\nstream\n{}\nendstream",
            xfa_xml.len(),
            xfa_xml
        )
        .into_bytes();

        // Object 5: redacted widget field at PDF rect [10, 120, 90, 160]
        // (top-down page coords on 200x200 page: top=40, bottom=80).
        let redacted_widget = format!(
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (SecretField) /V ({field_canary}) /Rect [10 120 90 160] /P 3 0 R >>"
        )
        .into_bytes();
        // Object 6: unaffected widget field at PDF rect [10, 10, 90, 40]
        // (top-down page coords: top=160, bottom=190).
        let kept_widget = format!(
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (PublicField) /V ({kept_value}) /Rect [10 10 90 40] /P 3 0 R >>"
        )
        .into_bytes();
        let acroform_dict = b"<< /Fields [ 5 0 R 6 0 R ] /XFA 7 0 R /DA (/Helv 12 Tf 0 g) /DR << /Font << >> >> /NeedAppearances true /SigFlags 3 >>".to_vec();

        let pdf = build_single_page_pdf_with_objects(
            "/AcroForm 8 0 R",
            "<< >>",
            b"",
            &[
                (5, redacted_widget),
                (6, kept_widget),
                (7, xfa_stream),
                (8, acroform_dict),
            ],
        );

        let redact_rect = PdfRect {
            left: 5.0,
            top: 35.0,
            right: 95.0,
            bottom: 85.0,
        };
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open xfa pdf");
        session
            .redact_region(0, redact_rect, 0xFF00_0000, 1000)
            .expect("redact region");
        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("compile_save");

        assert!(
            !saved
                .windows(field_canary.len())
                .any(|w| w == field_canary.as_bytes()),
            "redacted field canary must be absent from saved PDF"
        );
        let field_canary_hex: String = field_canary.bytes().map(|b| format!("{b:02X}")).collect();
        assert!(
            !saved
                .windows(field_canary_hex.len())
                .any(|w| w == field_canary_hex.as_bytes()),
            "hex-encoded redacted field canary must be absent from saved PDF"
        );
        assert!(
            !saved
                .windows(xfa_canary.len())
                .any(|w| w == xfa_canary.as_bytes()),
            "single-stream XFA canary must be absent from saved PDF"
        );

        let reader = PdfDocumentReader::parse(&saved).expect("reopen redacted pdf");
        let catalog = reader
            .trailer()
            .get("Root")
            .and_then(|r| reader.resolve(&saved, r))
            .and_then(|v| v.into_dict())
            .expect("catalog dict");
        let acroform = catalog
            .get("AcroForm")
            .and_then(|a| reader.resolve(&saved, a))
            .and_then(|v| v.into_dict())
            .expect("acroform dict");
        assert!(
            !acroform.contains_key("XFA"),
            "/XFA must be stripped from /AcroForm during redaction"
        );
        assert!(acroform.contains_key("DA"), "/DA must be preserved");
        assert!(acroform.contains_key("DR"), "/DR must be preserved");
        assert_eq!(
            acroform.get("NeedAppearances"),
            Some(&CosValue::Bool(true)),
            "/NeedAppearances must be preserved"
        );
        assert_eq!(
            acroform.get("SigFlags"),
            Some(&CosValue::Int(3)),
            "/SigFlags must be preserved"
        );
        let fields = acroform
            .get("Fields")
            .and_then(|f| reader.resolve(&saved, f))
            .and_then(|v| v.as_array().map(|a| a.to_vec()))
            .expect("fields array");
        assert_eq!(fields.len(), 1, "only unaffected field should remain");
        let remaining_field = reader
            .resolve(&saved, &fields[0])
            .and_then(|v| v.into_dict())
            .expect("remaining field dict");
        assert_eq!(
            remaining_field.get("V"),
            Some(&CosValue::Str(kept_value.as_bytes().to_vec())),
            "unaffected field value must be preserved"
        );
    }

    #[test]
    fn redaction_strips_packet_array_xfa_direct_and_indirect_and_excludes_shared_streams() {
        use crate::{PdfSession, SaveMode};

        let field_canary = "CANARY_ACROFORM_FIELD_SECRET";
        let xfa_canary = "CANARY_XFA_DATASET_SECRET";
        let preamble_canary = "CANARY_XFA_PREAMBLE_DATA";

        let preamble_stream = format!(
            "<< /Length {} >>\nstream\n{}\nendstream",
            preamble_canary.len(),
            preamble_canary
        )
        .into_bytes();
        let xfa_xml = format!("<xfa:datasets><secret>{xfa_canary}</secret></xfa:datasets>");
        let datasets_stream = format!(
            "<< /Length {} >>\nstream\n{}\nendstream",
            xfa_xml.len(),
            xfa_xml
        )
        .into_bytes();
        let redacted_widget = format!(
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (SecretField) /V ({field_canary}) /Rect [10 120 90 160] /P 3 0 R >>"
        )
        .into_bytes();

        let redact_rect = PdfRect {
            left: 5.0,
            top: 35.0,
            right: 95.0,
            bottom: 85.0,
        };

        // Case 1: Direct packet array /XFA [ (preamble) 6 0 R (datasets) 7 0 R ], plus a custom
        // AcroForm key ordered before "XFA" that also references object 7 to verify exclusion.
        let direct_acroform = b"<< /CustomAlias 7 0 R /Fields [ 5 0 R ] /XFA [ (preamble) 6 0 R (datasets) 7 0 R ] >>".to_vec();
        let direct_pdf = build_single_page_pdf_with_objects(
            "/AcroForm 8 0 R",
            "<< >>",
            b"",
            &[
                (5, redacted_widget.clone()),
                (6, preamble_stream.clone()),
                (7, datasets_stream.clone()),
                (8, direct_acroform),
            ],
        );

        let mut session =
            PdfSession::open(Arc::new(direct_pdf), None).expect("open direct packet-array xfa pdf");
        session
            .redact_region(0, redact_rect, 0xFF00_0000, 1000)
            .expect("redact region");
        let saved_direct = session
            .compile_save(SaveMode::FullOptimize)
            .expect("compile_save direct");

        assert!(
            !saved_direct
                .windows(field_canary.len())
                .any(|w| w == field_canary.as_bytes()),
            "redacted field canary must be absent (direct packet array)"
        );
        assert!(
            !saved_direct
                .windows(xfa_canary.len())
                .any(|w| w == xfa_canary.as_bytes()),
            "datasets XFA canary must be absent (direct packet array)"
        );
        assert!(
            !saved_direct
                .windows(preamble_canary.len())
                .any(|w| w == preamble_canary.as_bytes()),
            "preamble XFA canary must be absent (direct packet array)"
        );
        let reader = PdfDocumentReader::parse(&saved_direct).expect("reopen direct saved pdf");
        let acroform = reader
            .trailer()
            .get("Root")
            .and_then(|r| reader.resolve(&saved_direct, r))
            .and_then(|v| v.into_dict())
            .and_then(|c| c.get("AcroForm").cloned())
            .and_then(|a| reader.resolve(&saved_direct, &a))
            .and_then(|v| v.into_dict())
            .expect("acroform dict");
        assert!(!acroform.contains_key("XFA"));
        assert_eq!(
            acroform.get("CustomAlias"),
            Some(&CosValue::Null),
            "shared reference to excluded XFA stream must be nullified"
        );

        // Case 2: Indirect packet array /XFA 9 0 R where object 9 is the array.
        let indirect_acroform = b"<< /Fields [ 5 0 R ] /XFA 9 0 R >>".to_vec();
        let xfa_array_obj = b"[ (preamble) 6 0 R (datasets) 7 0 R ]".to_vec();
        let indirect_pdf = build_single_page_pdf_with_objects(
            "/AcroForm 8 0 R",
            "<< >>",
            b"",
            &[
                (5, redacted_widget),
                (6, preamble_stream),
                (7, datasets_stream),
                (8, indirect_acroform),
                (9, xfa_array_obj),
            ],
        );

        let mut session = PdfSession::open(Arc::new(indirect_pdf), None)
            .expect("open indirect packet-array xfa pdf");
        session
            .redact_region(0, redact_rect, 0xFF00_0000, 1000)
            .expect("redact region");
        let saved_indirect = session
            .compile_save(SaveMode::FullOptimize)
            .expect("compile_save indirect");

        assert!(
            !saved_indirect
                .windows(field_canary.len())
                .any(|w| w == field_canary.as_bytes()),
            "redacted field canary must be absent (indirect packet array)"
        );
        assert!(
            !saved_indirect
                .windows(xfa_canary.len())
                .any(|w| w == xfa_canary.as_bytes()),
            "datasets XFA canary must be absent (indirect packet array)"
        );
        assert!(
            !saved_indirect
                .windows(preamble_canary.len())
                .any(|w| w == preamble_canary.as_bytes()),
            "preamble XFA canary must be absent (indirect packet array)"
        );
        let reader = PdfDocumentReader::parse(&saved_indirect).expect("reopen indirect saved pdf");
        let acroform = reader
            .trailer()
            .get("Root")
            .and_then(|r| reader.resolve(&saved_indirect, r))
            .and_then(|v| v.into_dict())
            .and_then(|c| c.get("AcroForm").cloned())
            .and_then(|a| reader.resolve(&saved_indirect, &a))
            .and_then(|v| v.into_dict())
            .expect("acroform dict");
        assert!(!acroform.contains_key("XFA"));
    }

    #[test]
    fn redaction_rejects_unresolvable_indirect_xfa_reference() {
        use crate::{PdfSession, SaveMode};

        let pdf = build_single_page_pdf_with_objects(
            "/AcroForm << /Fields [] /XFA 99 0 R >>",
            "<< >>",
            b"",
            &[],
        );
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open unresolvable xfa pdf");
        session
            .redact_region(
                0,
                PdfRect {
                    left: 10.0,
                    top: 10.0,
                    right: 50.0,
                    bottom: 50.0,
                },
                0xFF00_0000,
                1,
            )
            .expect("redact region");
        let res = session.compile_save(SaveMode::FullOptimize);
        assert!(
            matches!(res, Err(PdfError::InvalidPdf(_))),
            "expected InvalidPdf on unresolvable /AcroForm /XFA ref, got {res:?}"
        );
    }

    fn assert_canary_absent(haystack: &[u8], canary: &[u8], label: &str) {
        assert!(
            !haystack.windows(canary.len()).any(|w| w == canary),
            "{label}: raw canary must not appear in compiled PDF"
        );
        let hex_upper: String = canary.iter().map(|b| format!("{b:02X}")).collect();
        assert!(
            !haystack
                .windows(hex_upper.len())
                .any(|w| w == hex_upper.as_bytes()),
            "{label}: uppercase hex-encoded canary must not appear in compiled PDF"
        );
        let hex_lower: String = canary.iter().map(|b| format!("{b:02x}")).collect();
        assert!(
            !haystack
                .windows(hex_lower.len())
                .any(|w| w == hex_lower.as_bytes()),
            "{label}: lowercase hex-encoded canary must not appear in compiled PDF"
        );
    }

    fn build_pdf_with_af_and_actions() -> Vec<u8> {
        use crate::test_pdf_builder::{build_pdf_with_options, stream_obj, PdfBuildOptions};

        build_pdf_with_options(
            vec![
                (
                    1,
                    b"<< /Type /Catalog /Pages 2 0 R /AF [5 0 R] /OpenAction 7 0 R /AA << /WC 8 0 R >> >>"
                        .to_vec(),
                ),
                (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
                (
                    3,
                    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /Font << /F1 12 0 R >> /XObject << /Fm1 13 0 R >> >> /Contents 4 0 R /AF [9 0 R] /AA << /O 11 0 R >> /Annots [14 0 R] >>"
                        .to_vec(),
                ),
                // Text at PDF (20, 150) => visual (20, 50); Form XObject /Fm1 drawn at (150, 20) => visual (150, 180)
                (
                    4,
                    stream_obj(
                        "",
                        b"BT /F1 12 Tf 20 150 Td (TOP SECRET) Tj ET q 1 0 0 1 150 20 cm /Fm1 Do Q",
                    ),
                ),
                (
                    5,
                    b"<< /Type /Filespec /F (catalog.xml) /EF << /F 6 0 R >> >>".to_vec(),
                ),
                (
                    6,
                    stream_obj("/Type /EmbeddedFile", b"SENSITIVE_AF_CATALOG_CANARY"),
                ),
                (
                    7,
                    b"<< /Type /Action /S /JavaScript /JS (SENSITIVE_OPENACTION_CANARY) >>"
                        .to_vec(),
                ),
                (
                    8,
                    b"<< /Type /Action /S /JavaScript /JS (SENSITIVE_CATALOG_AA_CANARY) >>"
                        .to_vec(),
                ),
                (
                    9,
                    b"<< /Type /Filespec /F (page.xml) /EF << /F 10 0 R >> >>".to_vec(),
                ),
                (
                    10,
                    stream_obj("/Type /EmbeddedFile", b"SENSITIVE_AF_PAGE_CANARY"),
                ),
                (
                    11,
                    b"<< /Type /Action /S /JavaScript /JS (SENSITIVE_PAGE_AA_CANARY) >>".to_vec(),
                ),
                (
                    12,
                    b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
                ),
                (
                    13,
                    stream_obj(
                        "/Type /XObject /Subtype /Form /BBox [0 0 20 20] /AF [15 0 R] /AA << /E 17 0 R >>",
                        b"0 0 10 10 re f",
                    ),
                ),
                // Surviving annotation at PDF [150 10 190 30] (visual top-down y in [170..190])
                (
                    14,
                    b"<< /Type /Annot /Subtype /Text /Rect [150 10 190 30] /Contents (Keep me) /AF [18 0 R] /AA << /E 20 0 R >> >>"
                        .to_vec(),
                ),
                (
                    15,
                    b"<< /Type /Filespec /F (form.xml) /EF << /F 16 0 R >> >>".to_vec(),
                ),
                (
                    16,
                    stream_obj("/Type /EmbeddedFile", b"SENSITIVE_AF_FORM_CANARY"),
                ),
                (
                    17,
                    b"<< /Type /Action /S /JavaScript /JS (SENSITIVE_FORM_AA_CANARY) >>".to_vec(),
                ),
                (
                    18,
                    b"<< /Type /Filespec /F (annot.xml) /EF << /F 19 0 R >> >>".to_vec(),
                ),
                (
                    19,
                    stream_obj("/Type /EmbeddedFile", b"SENSITIVE_AF_ANNOT_CANARY"),
                ),
                (
                    20,
                    b"<< /Type /Action /S /JavaScript /JS (SENSITIVE_ANNOT_AA_CANARY) >>".to_vec(),
                ),
            ],
            PdfBuildOptions {
                version: "1.7",
                ..Default::default()
            },
        )
    }

    #[test]
    fn redaction_strips_af_openaction_and_aa_from_catalog_page_form_and_annots() {
        use crate::{PdfSession, SaveMode};

        let pdf = build_pdf_with_af_and_actions();
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open pdf");
        // Redact only the text region at visual y in [20..80]; leave /Fm1 and Annot at y in [170..190] surviving.
        let text_rect = PdfRect {
            left: 10.0,
            top: 20.0,
            right: 120.0,
            bottom: 80.0,
        };
        let (_frame, stripped) = session
            .redact_region(0, text_rect, 0xFF00_0000, 1000)
            .expect("redact");
        assert!(stripped >= 1, "expected visible text node to be stripped");

        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("compile_save");

        assert!(
            !saved.windows(b"/AF".len()).any(|w| w == b"/AF"),
            "/AF key must not appear in redacted PDF"
        );
        assert!(
            !saved
                .windows(b"/OpenAction".len())
                .any(|w| w == b"/OpenAction"),
            "/OpenAction key must not appear in redacted PDF"
        );
        assert!(
            !saved.windows(b"/AA".len()).any(|w| w == b"/AA"),
            "/AA key must not appear in redacted PDF"
        );

        assert_canary_absent(&saved, b"SENSITIVE_AF_CATALOG_CANARY", "Catalog /AF");
        assert_canary_absent(
            &saved,
            b"SENSITIVE_OPENACTION_CANARY",
            "Catalog /OpenAction",
        );
        assert_canary_absent(&saved, b"SENSITIVE_CATALOG_AA_CANARY", "Catalog /AA");
        assert_canary_absent(&saved, b"SENSITIVE_AF_PAGE_CANARY", "Page /AF");
        assert_canary_absent(&saved, b"SENSITIVE_PAGE_AA_CANARY", "Page /AA");
        assert_canary_absent(&saved, b"SENSITIVE_AF_FORM_CANARY", "Form XObject /AF");
        assert_canary_absent(&saved, b"SENSITIVE_FORM_AA_CANARY", "Form XObject /AA");
        assert_canary_absent(&saved, b"SENSITIVE_AF_ANNOT_CANARY", "Annotation /AF");
        assert_canary_absent(&saved, b"SENSITIVE_ANNOT_AA_CANARY", "Annotation /AA");

        // Verify surviving annotation and Form XObject are still present (just scrubbed of /AF and /AA).
        let reader = PdfDocumentReader::parse(&saved).expect("parse redacted pdf");
        let page0 = reader.page(&saved, 0).expect("page 0");
        let page0_dict = reader
            .read_object(&saved, page0.obj_num)
            .and_then(|v| v.into_dict())
            .expect("page 0 dict");
        let annots = page0_dict
            .get("Annots")
            .and_then(|v| reader.resolve(&saved, v))
            .and_then(|v| v.as_array().map(|a| a.to_vec()))
            .expect("surviving annots");
        assert_eq!(
            annots.len(),
            1,
            "non-intersecting annotation should survive"
        );
        let annot_dict = reader
            .resolve(&saved, &annots[0])
            .and_then(|v| v.into_dict())
            .expect("surviving annot dict");
        assert!(!annot_dict.contains_key("AF"));
        assert!(!annot_dict.contains_key("AA"));

        let xobjects = page0
            .resources
            .get("XObject")
            .and_then(|v| reader.resolve(&saved, v))
            .and_then(|v| v.into_dict())
            .expect("surviving xobjects");
        let fm1_dict = xobjects
            .get("Fm1")
            .and_then(|v| reader.resolve(&saved, v))
            .and_then(|v| v.into_dict())
            .expect("surviving Fm1 form xobject");
        assert!(!fm1_dict.contains_key("AF"));
        assert!(!fm1_dict.contains_key("AA"));
    }

    #[test]
    fn redaction_strips_af_and_aa_from_unredacted_pages_in_multipage_pdf() {
        use crate::{PdfSession, SaveMode};

        use crate::test_pdf_builder::{build_pdf_with_options, stream_obj, PdfBuildOptions};

        let pdf = build_pdf_with_options(
            vec![
                (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
                (2, b"<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>".to_vec()),
                (
                    3,
                    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /Font << /F1 7 0 R >> >> /Contents 5 0 R >>"
                        .to_vec(),
                ),
                (
                    4,
                    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << >> /Contents 6 0 R /AF [8 0 R] /AA << /O 10 0 R >> >>"
                        .to_vec(),
                ),
                (
                    5,
                    stream_obj("", b"BT /F1 12 Tf 20 150 Td (PAGE ZERO SECRET) Tj ET"),
                ),
                (6, stream_obj("", b"")),
                (
                    7,
                    b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
                ),
                (
                    8,
                    b"<< /Type /Filespec /F (p2.xml) /EF << /F 9 0 R >> >>".to_vec(),
                ),
                (
                    9,
                    stream_obj("/Type /EmbeddedFile", b"SENSITIVE_PAGE2_AF_CANARY"),
                ),
                (
                    10,
                    b"<< /Type /Action /S /JavaScript /JS (SENSITIVE_PAGE2_AA_CANARY) >>".to_vec(),
                ),
            ],
            PdfBuildOptions {
                version: "1.7",
                ..Default::default()
            },
        );

        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open multipage pdf");
        let full_page = PdfRect {
            left: 0.0,
            top: 0.0,
            right: 200.0,
            bottom: 200.0,
        };
        let (_frame, stripped) = session
            .redact_region(0, full_page, 0xFF00_0000, 1000)
            .expect("redact page 0");
        assert!(stripped >= 1);

        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("compile_save");
        assert!(!saved.windows(b"/AF".len()).any(|w| w == b"/AF"));
        assert!(!saved.windows(b"/AA".len()).any(|w| w == b"/AA"));
        assert_canary_absent(&saved, b"SENSITIVE_PAGE2_AF_CANARY", "Page 2 /AF");
        assert_canary_absent(&saved, b"SENSITIVE_PAGE2_AA_CANARY", "Page 2 /AA");
    }

    #[test]
    fn non_redacting_full_optimize_preserves_af_openaction_and_aa() {
        use crate::{PdfSession, SaveMode};

        let pdf = build_pdf_with_af_and_actions();
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open pdf");
        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("non-redacting full optimize");

        let reader = PdfDocumentReader::parse(&saved).expect("parse saved pdf");
        let catalog = reader
            .trailer()
            .get("Root")
            .and_then(|root| reader.resolve(&saved, root))
            .and_then(|v| v.into_dict())
            .expect("catalog dict");
        assert!(
            catalog.contains_key("AF"),
            "non-redacting save keeps Catalog /AF"
        );
        assert!(
            catalog.contains_key("OpenAction"),
            "non-redacting save keeps Catalog /OpenAction"
        );
        assert!(
            catalog.contains_key("AA"),
            "non-redacting save keeps Catalog /AA"
        );

        let page0 = reader.page(&saved, 0).expect("page 0");
        let page0_dict = reader
            .read_object(&saved, page0.obj_num)
            .and_then(|v| v.into_dict())
            .expect("page 0 dict");
        assert!(
            page0_dict.contains_key("AF"),
            "non-redacting save keeps Page /AF"
        );
        assert!(
            page0_dict.contains_key("AA"),
            "non-redacting save keeps Page /AA"
        );

        let annots = page0_dict
            .get("Annots")
            .and_then(|v| reader.resolve(&saved, v))
            .and_then(|v| v.as_array().map(|a| a.to_vec()))
            .expect("annots");
        let annot_dict = reader
            .resolve(&saved, &annots[0])
            .and_then(|v| v.into_dict())
            .expect("annot dict");
        assert!(
            annot_dict.contains_key("AF"),
            "non-redacting save keeps Annot /AF"
        );
        assert!(
            annot_dict.contains_key("AA"),
            "non-redacting save keeps Annot /AA"
        );

        let xobjects = page0
            .resources
            .get("XObject")
            .and_then(|v| reader.resolve(&saved, v))
            .and_then(|v| v.into_dict())
            .expect("xobjects");
        let fm1_dict = xobjects
            .get("Fm1")
            .and_then(|v| reader.resolve(&saved, v))
            .and_then(|v| v.into_dict())
            .expect("Fm1 form xobject");
        assert!(
            fm1_dict.contains_key("AF"),
            "non-redacting save keeps Form /AF"
        );
        assert!(
            fm1_dict.contains_key("AA"),
            "non-redacting save keeps Form /AA"
        );

        assert!(
            saved
                .windows(b"SENSITIVE_AF_CATALOG_CANARY".len())
                .any(|w| w == b"SENSITIVE_AF_CATALOG_CANARY"),
            "non-redacting save preserves Catalog /AF payload"
        );
    }

    fn build_letter_page_pdf(resources: &str, content: &[u8]) -> Vec<u8> {
        crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                format!(
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources {resources} /Contents 4 0 R >>"
                )
                .into_bytes(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", content)),
            (
                5,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
            ),
        ])
    }

    fn collect_text_frames(group: &GroupNode) -> Vec<TextFrameNode> {
        let mut out = Vec::new();
        for child in &group.children {
            match child.as_ref() {
                SceneNode::TextFrame(tf) => out.push(tf.as_ref().clone()),
                SceneNode::Group(g) => out.extend(collect_text_frames(g)),
                _ => {}
            }
        }
        out
    }

    fn frame_text(tf: &TextFrameNode) -> String {
        tf.text.clone()
    }

    fn collect_vector_paths(group: &GroupNode) -> Vec<VectorPathNode> {
        let mut out = Vec::new();
        for child in &group.children {
            match child.as_ref() {
                SceneNode::VectorPath(vp) => out.push(vp.clone()),
                SceneNode::Group(g) => out.extend(collect_vector_paths(g)),
                _ => {}
            }
        }
        out
    }

    fn make_add_text_request(
        text: &str,
        x_pt: f32,
        y_pt: f32,
        font_size_pt: f32,
    ) -> crate::AddTextRequest {
        crate::AddTextRequest {
            page_index: 0,
            text: text.to_string(),
            x_pt,
            y_pt,
            width_pt: 240.0,
            font_family: "Helvetica".to_string(),
            font_size_pt,
            color_argb: 0xFF00_0000,
            alignment: crate::scene::TextAlignment::Left,
            bold: false,
            italic: false,
            underline: false,
            strikethrough: false,
            highlight_color_argb: None,
            letter_spacing_pt: 0.0,
            line_spacing_scale: 1.2,
            timestamp_ms: 1000,
        }
    }

    fn assert_reopened_text_and_redaction(
        pdf_bytes: Vec<u8>,
        expected_text: &str,
        expected_text_geom: (f32, f32, f32),
        expected_redact: PdfRect,
        check_unclipped: bool,
        check_opaque: bool,
    ) {
        use crate::PdfSession;

        let (expected_x, expected_y, expected_size) = expected_text_geom;

        let mut reopened = PdfSession::open(Arc::new(pdf_bytes), None).expect("reopen saved pdf");
        let scene = reopened
            .ensure_page_scene(0)
            .expect("parse reopened page 0");

        let frames = collect_text_frames(&scene.root);
        let appended = frames
            .iter()
            .find(|tf| frame_text(tf).contains(expected_text))
            .unwrap_or_else(|| {
                panic!(
                    "expected appended text {expected_text:?} in reopened frames: {:?}",
                    frames.iter().map(frame_text).collect::<Vec<_>>()
                )
            });
        let run = appended
            .original_runs
            .first()
            .expect("appended text frame has at least one run");
        assert!(
            (run.font_size_pt - expected_size).abs() < 0.25,
            "expected font_size_pt≈{expected_size}, got {}",
            run.font_size_pt
        );
        assert!(
            (appended.original_bounds_pt.left - expected_x).abs() < 2.0,
            "expected left≈{expected_x}, got {}",
            appended.original_bounds_pt.left
        );
        assert!(
            (appended.original_bounds_pt.top - expected_y).abs() < 4.0,
            "expected top≈{expected_y}, got {}",
            appended.original_bounds_pt.top
        );
        if check_unclipped {
            assert!(
                appended.clip_paths.is_empty(),
                "appended text frame must not inherit active clip paths, got {}",
                appended.clip_paths.len()
            );
        }
        if check_opaque {
            assert_eq!(
                (run.color_argb >> 24) & 0xFF,
                0xFF,
                "appended text must remain opaque, got color_argb={:#010X}",
                run.color_argb
            );
        }

        let vectors = collect_vector_paths(&scene.root);
        let redaction = vectors
            .iter()
            .find(|vp| {
                (vp.bounds_pt.left - expected_redact.left).abs() < 0.5
                    && (vp.bounds_pt.top - expected_redact.top).abs() < 0.5
                    && (vp.bounds_pt.right - expected_redact.right).abs() < 0.5
                    && (vp.bounds_pt.bottom - expected_redact.bottom).abs() < 0.5
            })
            .unwrap_or_else(|| {
                panic!(
                    "expected redaction box near {expected_redact:?}, got vectors: {:?}",
                    vectors
                        .iter()
                        .map(|v| (v.bounds_pt, v.fill_color_argb))
                        .collect::<Vec<_>>()
                )
            });
        if check_opaque {
            assert_eq!(
                redaction.fill_color_argb,
                Some(0xFF00_0000),
                "appended redaction box must remain opaque black"
            );
        }
    }

    #[test]
    fn appended_text_and_redaction_handle_trailing_ctm() {
        use crate::{PdfSession, SaveMode};

        let content = b"0.5 0 0 0.5 100 100 cm\nBT /F1 12 Tf 1 0 0 1 72 700 Tm (Original) Tj ET\n";
        let pdf = build_letter_page_pdf("<< /Font << /F1 5 0 R >> >>", content);
        let redact_rect = PdfRect {
            left: 170.0,
            top: 79.8,
            right: 308.1,
            bottom: 96.6,
        };

        // 1) Incremental save with appended text only (redaction forces FullOptimize).
        {
            let mut session = PdfSession::open(Arc::new(pdf.clone()), None).expect("open pdf");
            session
                .add_text_node(make_add_text_request(
                    "Hello Trailing CTM",
                    100.0,
                    200.0,
                    12.0,
                ))
                .expect("add text");
            let saved_inc = session
                .compile_save(SaveMode::Incremental)
                .expect("incremental save");
            let mut reopened = PdfSession::open(Arc::new(saved_inc), None).expect("reopen inc");
            let scene = reopened.ensure_page_scene(0).expect("parse inc page");
            let frames = collect_text_frames(&scene.root);
            let appended = frames
                .iter()
                .find(|tf| frame_text(tf).contains("Hello Trailing CTM"))
                .expect("find appended text");
            assert!((appended.original_runs[0].font_size_pt - 12.0).abs() < 0.25);
            assert!((appended.original_bounds_pt.left - 100.0).abs() < 2.0);
            assert!((appended.original_bounds_pt.top - 200.0).abs() < 4.0);
        }

        // 2) FullOptimize save + single-page preview with both appended text and redaction box.
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open pdf");
        session
            .add_text_node(make_add_text_request(
                "Hello Trailing CTM",
                100.0,
                200.0,
                12.0,
            ))
            .expect("add text");
        session
            .redact_region(0, redact_rect, 0xFF00_0000, 1001)
            .expect("redact region");

        let preview = session.compile_preview_page(0).expect("compile preview");
        assert_reopened_text_and_redaction(
            preview.pdf_bytes,
            "Hello Trailing CTM",
            (100.0, 200.0, 12.0),
            redact_rect,
            false,
            false,
        );

        let saved_full = session
            .compile_save(SaveMode::FullOptimize)
            .expect("full optimize save");
        assert_reopened_text_and_redaction(
            saved_full,
            "Hello Trailing CTM",
            (100.0, 200.0, 12.0),
            redact_rect,
            false,
            false,
        );
    }

    #[test]
    fn appended_text_and_redaction_isolated_from_active_clip_path() {
        use crate::{PdfSession, SaveMode};

        let content = b"0 0 20 20 re W n\nBT /F1 12 Tf 1 0 0 1 5 5 Tm (Clipped) Tj ET\n";
        let pdf = build_letter_page_pdf("<< /Font << /F1 5 0 R >> >>", content);
        let redact_rect = PdfRect {
            left: 170.0,
            top: 79.8,
            right: 308.1,
            bottom: 96.6,
        };

        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open clip pdf");
        session
            .add_text_node(make_add_text_request("Unclipped Text", 100.0, 200.0, 12.0))
            .expect("add text");
        session
            .redact_region(0, redact_rect, 0xFF00_0000, 1001)
            .expect("redact region");
        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("save clip pdf");

        assert_reopened_text_and_redaction(
            saved,
            "Unclipped Text",
            (100.0, 200.0, 12.0),
            redact_rect,
            true,
            false,
        );
    }

    #[test]
    fn appended_text_and_redaction_isolated_from_transparent_ext_gstate() {
        use crate::{PdfSession, SaveMode};

        let resources = "<< /Font << /F1 5 0 R >> /ExtGState << /GS1 << /Type /ExtGState /ca 0.2 /CA 0.2 >> >> >>";
        let content = b"/GS1 gs\nBT /F1 12 Tf 1 0 0 1 72 700 Tm (Faint) Tj ET\n";
        let pdf = build_letter_page_pdf(resources, content);
        let redact_rect = PdfRect {
            left: 170.0,
            top: 79.8,
            right: 308.1,
            bottom: 96.6,
        };

        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open gs pdf");
        session
            .add_text_node(make_add_text_request("Opaque Text", 100.0, 200.0, 12.0))
            .expect("add text");
        session
            .redact_region(0, redact_rect, 0xFF00_0000, 1001)
            .expect("redact region");
        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("save gs pdf");

        assert_reopened_text_and_redaction(
            saved,
            "Opaque Text",
            (100.0, 200.0, 12.0),
            redact_rect,
            false,
            true,
        );
    }

    #[test]
    fn appended_content_drops_extra_q_pops_and_preserves_strings_comments_inline_images() {
        use crate::{PdfSession, SaveMode};

        let content = concat!(
            "Q Q\n",
            "0.5 0 0 0.5 100 100 cm\n",
            "% Q comment must stay intact\n",
            "BT /F1 12 Tf 1 0 0 1 72 700 Tm (Literal Q \\(Q\\) text) Tj <51> Tj ET\n",
            "BI /W 2 /H 2 /CS /G /BPC 8 ID Q_BIN_Q EI\n",
            "Q\n"
        )
        .as_bytes();
        let pdf = build_letter_page_pdf("<< /Font << /F1 5 0 R >> >>", content);
        let redact_rect = PdfRect {
            left: 170.0,
            top: 79.8,
            right: 308.1,
            bottom: 96.6,
        };

        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open extra Q pdf");
        session
            .add_text_node(make_add_text_request("After Extra Q", 100.0, 200.0, 12.0))
            .expect("add text");
        session
            .redact_region(0, redact_rect, 0xFF00_0000, 1001)
            .expect("redact region");
        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("save extra Q pdf");

        // Verify literal string, hex string, comment, and inline image payload bytes are untouched.
        let reader = PdfDocumentReader::parse(&saved).expect("parse saved pdf");
        let stream = reader
            .read_page_content_bytes(&saved, reader.page(&saved, 0).expect("page 0"))
            .expect("read content stream");
        assert!(stream
            .windows(b"(Literal Q \\(Q\\) text)".len())
            .any(|w| w == b"(Literal Q \\(Q\\) text)"));
        assert!(stream
            .windows(b"% Q comment must stay intact".len())
            .any(|w| w == b"% Q comment must stay intact"));
        assert!(stream
            .windows(b"ID Q_BIN_Q EI".len())
            .any(|w| w == b"ID Q_BIN_Q EI"));

        assert_reopened_text_and_redaction(
            saved,
            "After Extra Q",
            (100.0, 200.0, 12.0),
            redact_rect,
            false,
            false,
        );
    }

    #[test]
    fn appended_content_closes_unclosed_q_frames() {
        use crate::{PdfSession, SaveMode};

        let content =
            b"q\nq\n0.5 0 0 0.5 100 100 cm\nBT /F1 12 Tf 1 0 0 1 72 700 Tm (Nested) Tj ET\n";
        let pdf = build_letter_page_pdf("<< /Font << /F1 5 0 R >> >>", content);
        let redact_rect = PdfRect {
            left: 170.0,
            top: 79.8,
            right: 308.1,
            bottom: 96.6,
        };

        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open unclosed q pdf");
        session
            .add_text_node(make_add_text_request(
                "After Unclosed q",
                100.0,
                200.0,
                12.0,
            ))
            .expect("add text");
        session
            .redact_region(0, redact_rect, 0xFF00_0000, 1001)
            .expect("redact region");
        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("save unclosed q pdf");

        assert_reopened_text_and_redaction(
            saved,
            "After Unclosed q",
            (100.0, 200.0, 12.0),
            redact_rect,
            false,
            false,
        );
    }

    #[test]
    fn appended_content_closes_unclosed_bt_block() {
        use crate::{PdfSession, SaveMode};

        // Also ends with a comment without trailing newline to ensure ET/Q are not swallowed.
        let content = b"0.5 0 0 0.5 100 100 cm\nBT /F1 12 Tf 1 0 0 1 72 700 Tm (Dangling BT) Tj % eof comment";
        let pdf = build_letter_page_pdf("<< /Font << /F1 5 0 R >> >>", content);
        let redact_rect = PdfRect {
            left: 170.0,
            top: 79.8,
            right: 308.1,
            bottom: 96.6,
        };

        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open unclosed BT pdf");
        session
            .add_text_node(make_add_text_request(
                "After Dangling BT",
                100.0,
                200.0,
                12.0,
            ))
            .expect("add text");
        session
            .redact_region(0, redact_rect, 0xFF00_0000, 1001)
            .expect("redact region");
        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("save unclosed BT pdf");

        let reader = PdfDocumentReader::parse(&saved).expect("parse saved pdf");
        let stream = reader
            .read_page_content_bytes(&saved, reader.page(&saved, 0).expect("page 0"))
            .expect("read content stream");
        let stream_str = String::from_utf8_lossy(&stream);
        assert!(
            stream_str.contains("% eof comment\nET\nQ\n"),
            "expected newline, ET, and Q after dangling BT and trailing comment:\n{stream_str}"
        );

        assert_reopened_text_and_redaction(
            saved,
            "After Dangling BT",
            (100.0, 200.0, 12.0),
            redact_rect,
            false,
            false,
        );
    }

    #[test]
    fn splice_stream_without_appended_tail_remains_unwrapped_byte_exact() {
        let raw = b"0.5 0 0 0.5 100 100 cm\nBT /F1 12 Tf 72 700 Td (Keep) Tj ET";
        let noop_scene = PageScene {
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
                children: Vec::new(),
            },
            promoted_node_ids: HashSet::new(),
            removed_spans: Vec::new(),
            obstacles: Arc::new(Vec::new()),
            columns: Arc::new(Vec::new()),
            page_font_keys: Arc::new(Vec::new()),
            form_font_keys: Arc::new(HashMap::new()),
        };

        // 1) Pure no-op: byte-identical output, no q/Q wrapper.
        let mut ext_gstates = ExtGStateRegistry::default();
        let spliced_noop = SceneToPdfCompiler::splice_stream(
            &noop_scene,
            [0.0, 0.0, 612.0, 792.0],
            0,
            raw,
            &HashMap::new(),
            false,
            &[],
            &mut ext_gstates,
        );
        assert_eq!(spliced_noop.as_slice(), raw);

        // 2) In-place edit only (no appended texts, vectors, or fallback graphics): stays unwrapped.
        let needle = b"(Keep) Tj";
        let start = raw
            .windows(needle.len())
            .position(|w| w == needle)
            .expect("find needle");
        let mut edited_scene = noop_scene;
        edited_scene.revision = 1;
        edited_scene.removed_spans.push(RemovedSpan {
            form_instance: None,
            span: (start, start + needle.len()),
            is_text_show: true,
            show_op_kind: crate::scene::ShowOpKind::Tj,
            text_state_after: TextStateSnapshot::default(),
            line_matrix_after: PdfMatrix::default(),
            text_matrix_after: PdfMatrix::default(),
            has_following_direct_show: false,
        });
        let spliced_inplace = SceneToPdfCompiler::splice_stream(
            &edited_scene,
            [0.0, 0.0, 612.0, 792.0],
            0,
            raw,
            &HashMap::new(),
            false,
            &[],
            &mut ext_gstates,
        );
        assert!(
            !spliced_inplace.starts_with(b"q\n"),
            "in-place edit without appended tail must not be wrapped in q/Q: {:?}",
            String::from_utf8_lossy(&spliced_inplace)
        );
        assert_eq!(
            spliced_inplace.as_slice(),
            b"0.5 0 0 0.5 100 100 cm\nBT /F1 12 Tf 72 700 Td   ET"
        );
    }

    #[test]
    fn can_coalesce_shift_text_gap_allows_relative_ops_and_rejects_interruptions() {
        // Allowed relative positioning and text-state operators when line matrix is preserved.
        assert!(can_coalesce_shift_text_gap(b" 10 0 Td ", true));
        assert!(can_coalesce_shift_text_gap(b" 0 -14 TD ", true));
        assert!(can_coalesce_shift_text_gap(b" T* ", true));
        assert!(can_coalesce_shift_text_gap(
            b" /F2 10 Tf 0.5 Tc 1 Tw 100 Tz 12 TL 0 Tr 0 Ts ",
            true
        ));
        assert!(can_coalesce_shift_text_gap(b"   \n  ", false));

        // Disallow relative line moves when run entry did not preserve line matrix.
        assert!(!can_coalesce_shift_text_gap(b" 10 0 Td ", false));
        assert!(!can_coalesce_shift_text_gap(b" 0 -14 TD ", false));
        assert!(!can_coalesce_shift_text_gap(b" T* ", false));

        // Disallow matrix transforms, graphics-state changes, ET/BT, BDC/EMC, and unshifted siblings.
        assert!(!can_coalesce_shift_text_gap(b" 1 0 0 1 72 600 Tm ", true));
        assert!(!can_coalesce_shift_text_gap(b" q 1 0 0 1 0 5 cm Q ", true));
        assert!(!can_coalesce_shift_text_gap(b" /G1 gs ", true));
        assert!(!can_coalesce_shift_text_gap(b" 0 0 0 rg ", true));
        assert!(!can_coalesce_shift_text_gap(b" ET BT ", true));
        assert!(!can_coalesce_shift_text_gap(
            b" /Span << /MCID 1 >> BDC ",
            true
        ));
        assert!(!can_coalesce_shift_text_gap(b" EMC ", true));
        assert!(!can_coalesce_shift_text_gap(b" (sibling) Tj ", true));
        assert!(!can_coalesce_shift_text_gap(b" [(a) -10 (b)] TJ ", true));
        assert!(!can_coalesce_shift_text_gap(b" (quoted) ' ", true));
        assert!(!can_coalesce_shift_text_gap(b" 0 0 (dquoted) \" ", true));
    }

    #[test]
    fn coalesced_shift_text_emits_single_wrapper_for_contiguous_td_run_and_preserves_positions() {
        use crate::{PdfSession, SaveMode};

        // Fragmented per-character Td run inside a single BT..ET (mirroring fragmented PDF output).
        let stream = concat!(
            "BT /F1 12 Tf 1 0 0 1 72 700 Tm ",
            "(A) Tj 8 0 Td (l) Tj 4 0 Td (p) Tj 8 0 Td (h) Tj 8 0 Td (a) Tj ",
            "10 0 Td (B) Tj 8 0 Td (e) Tj 7 0 Td (t) Tj 5 0 Td (a) Tj ET\n",
        );
        let pdf = build_single_page_pdf_with_objects(
            "",
            "<< /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >>",
            stream.as_bytes(),
            &[],
        );
        let mut session = PdfSession::open(Arc::new(pdf.clone()), None).expect("open");
        let nodes = session.list_text_nodes(0).expect("list");
        assert_eq!(nodes.len(), 1, "expected 1 grouped text frame: {nodes:?}");
        let orig_top = nodes[0].top_pt;
        let orig_left = nodes[0].left_pt;

        let expected_dy = 24.0_f32;
        let mut scene = (*session.get_page_scene(0).expect("scene")).clone();
        let mut shifted_span_count = 0usize;
        for child in &mut scene.root.children {
            if let SceneNode::TextFrame(tf) = Arc::make_mut(child) {
                tf.flow_dy_pt = expected_dy;
                shifted_span_count = tf.op_spans.len();
            }
        }
        assert!(
            shifted_span_count >= 5,
            "expected fragmented op_spans, got {shifted_span_count}"
        );

        let reader = PdfDocumentReader::parse(&pdf).expect("parse original");
        let mut scenes = HashMap::new();
        scenes.insert(0usize, Arc::new(scene));
        let mut page_cache = HashMap::new();
        let saved = SceneToPdfCompiler::compile_with_options_and_cache(
            &reader,
            &pdf,
            &scenes,
            &HashMap::new(),
            SaveMode::Incremental,
            false,
            &mut page_cache,
        )
        .expect("incremental save");

        let saved_reader = PdfDocumentReader::parse(&saved).expect("parse saved");
        let page = saved_reader.page(&saved, 0).expect("page 0");
        let content = saved_reader
            .read_page_content_bytes(saved_reader.pdf_slice(&saved), page)
            .expect("read content");
        let content_str = String::from_utf8_lossy(&content);

        // Coalesced run must emit only ONE shifted Tm wrapper for the entire shifted BT..ET
        // (and elide the trailing restore before ET).
        let tm_count = content_str.matches(" Tm\n").count();
        assert_eq!(
            tm_count, 1,
            "expected coalesced shift before ET to emit exactly 1 Tm op for {shifted_span_count} spans, got {tm_count}:\n{content_str}"
        );

        // Verify reopened text position matches exact shifted coordinates.
        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
        let reopened_nodes = reopened.list_text_nodes(0).expect("reopen list");
        let reopened_bot = reopened_nodes
            .iter()
            .find(|n| n.text.contains("Alpha") || n.text.contains("Beta"))
            .expect("find shifted node");
        assert!(
            (reopened_bot.top_pt - (orig_top + expected_dy)).abs() < 0.5,
            "expected shifted top_pt {}, got {}",
            orig_top + expected_dy,
            reopened_bot.top_pt
        );
        assert!(
            (reopened_bot.left_pt - orig_left).abs() < 0.5,
            "expected preserved left_pt {}, got {}",
            orig_left,
            reopened_bot.left_pt
        );
    }

    #[test]
    fn coalesced_shift_text_falls_back_across_tm_and_preserves_unshifted_sibling() {
        use crate::{PdfSession, SaveMode};

        // Two Tm-separated shifted spans followed by an unshifted sibling in the SAME BT..ET.
        let stream = concat!(
            "BT /F1 12 Tf ",
            "1 0 0 1 72 700 Tm (Shifted1) Tj ",
            "1 0 0 1 130 700 Tm (Shifted2) Tj ",
            "1 0 0 1 360 700 Tm (UnshiftedRight) Tj ",
            "ET\n",
        );
        let pdf = build_single_page_pdf_with_objects(
            "",
            "<< /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >>",
            stream.as_bytes(),
            &[],
        );
        let mut session = PdfSession::open(Arc::new(pdf.clone()), None).expect("open");
        let nodes = session.list_text_nodes(0).expect("list");
        let right_node = nodes
            .iter()
            .find(|n| n.text.contains("UnshiftedRight"))
            .expect("right node")
            .clone();
        let shifted_node = nodes
            .iter()
            .find(|n| n.text.contains("Shifted1"))
            .expect("shifted node")
            .clone();

        let expected_dy = 24.0_f32;
        let mut scene = (*session.get_page_scene(0).expect("scene")).clone();
        for child in &mut scene.root.children {
            if let SceneNode::TextFrame(tf) = Arc::make_mut(child) {
                if tf.id == shifted_node.id {
                    tf.flow_dy_pt = expected_dy;
                }
            }
        }

        let reader = PdfDocumentReader::parse(&pdf).expect("parse original");
        let mut scenes = HashMap::new();
        scenes.insert(0usize, Arc::new(scene));
        let mut page_cache = HashMap::new();
        let saved = SceneToPdfCompiler::compile_with_options_and_cache(
            &reader,
            &pdf,
            &scenes,
            &HashMap::new(),
            SaveMode::Incremental,
            false,
            &mut page_cache,
        )
        .expect("incremental save");

        let mut reopened = PdfSession::open(Arc::new(saved), None).expect("reopen");
        let re_nodes = reopened.list_text_nodes(0).expect("reopen list");
        let re_shifted = re_nodes
            .iter()
            .find(|n| n.text.contains("Shifted1"))
            .expect("reopened shifted");
        let re_right = re_nodes
            .iter()
            .find(|n| n.text.contains("UnshiftedRight"))
            .expect("reopened right");

        assert!(
            (re_shifted.top_pt - (shifted_node.top_pt + expected_dy)).abs() < 0.5,
            "Tm-separated shifted spans must both shift by {expected_dy}: orig={} got={}",
            shifted_node.top_pt,
            re_shifted.top_pt
        );
        assert!(
            (re_right.top_pt - right_node.top_pt).abs() < 0.5,
            "UnshiftedRight sibling in same BT..ET must stay at original y: orig={} got={}",
            right_node.top_pt,
            re_right.top_pt
        );
    }

    fn add_test_note(session: &mut crate::PdfSession) {
        use crate::scene::TextAlignment;
        use crate::AddTextRequest;
        session
            .add_text_node(AddTextRequest {
                page_index: 0,
                text: "note".to_string(),
                x_pt: 20.0,
                y_pt: 20.0,
                width_pt: 120.0,
                font_family: "Helvetica".to_string(),
                font_size_pt: 12.0,
                color_argb: 0xFF000000,
                alignment: TextAlignment::Left,
                bold: false,
                italic: false,
                underline: false,
                strikethrough: false,
                highlight_color_argb: None,
                letter_spacing_pt: 0.0,
                line_spacing_scale: 1.2,
                timestamp_ms: 1_000,
            })
            .expect("add text node");
    }

    #[test]
    fn full_optimize_handles_deep_indirect_reference_chain_without_stack_overflow() {
        use crate::{PdfSession, SaveMode};

        const CHAIN_LEN: u32 = 5_000;
        const CHAIN_START: u32 = 10;
        let mut extra_objs = Vec::with_capacity(CHAIN_LEN as usize);
        for offset in 0..CHAIN_LEN {
            let obj_num = CHAIN_START + offset;
            let body = if offset + 1 < CHAIN_LEN {
                format!("<< /N {} 0 R >>", obj_num + 1).into_bytes()
            } else {
                b"<< /End true >>".to_vec()
            };
            extra_objs.push((obj_num, body));
        }

        let pdf = build_single_page_pdf_with_objects(
            "/CustomChain 10 0 R",
            "<< /Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >>",
            b"BT /F1 12 Tf 72 150 Td (Hello) Tj ET",
            &extra_objs,
        );

        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open chain pdf");
        add_test_note(&mut session);
        let saved = session
            .compile_save(SaveMode::FullOptimize)
            .expect("optimize chain");
        let reader = PdfDocumentReader::parse(&saved).expect("parse optimized chain pdf");
        let slice = reader.pdf_slice(&saved);
        let catalog = reader.resolve(slice, &reader.trailer()["Root"]).unwrap();
        let mut node = reader
            .resolve(slice, &catalog.as_dict().unwrap()["CustomChain"])
            .unwrap();
        for _ in 1..CHAIN_LEN {
            node = reader
                .resolve(slice, &node.as_dict().unwrap()["N"])
                .unwrap();
        }
        assert_eq!(node.as_dict().unwrap()["End"], CosValue::Bool(true));
    }

    #[test]
    fn full_optimize_preserves_deep_inline_containers() {
        for depth in [65, 127] {
            let custom = format!("/Custom {}42{}", "[".repeat(depth), "]".repeat(depth));
            let pdf = build_single_page_pdf_with_objects(&custom, "<< >>", b"q Q", &[]);
            let mut session = crate::PdfSession::open(Arc::new(pdf), None).unwrap();
            add_test_note(&mut session);
            let saved = session.compile_save(crate::SaveMode::FullOptimize).unwrap();
            let reader = PdfDocumentReader::parse(&saved).unwrap();
            let catalog = reader
                .resolve(reader.pdf_slice(&saved), &reader.trailer()["Root"])
                .unwrap();
            let mut value = &catalog.as_dict().unwrap()["Custom"];
            for _ in 0..depth {
                let CosValue::Array(items) = value else {
                    panic!("lost nested array")
                };
                value = &items[0];
            }
            assert_eq!(value, &CosValue::Int(42));
        }
    }

    fn build_metadata_rich_two_page_pdf() -> Vec<u8> {
        use crate::test_pdf_builder::{build_pdf_with_trailer, stream_obj};

        build_pdf_with_trailer(
            vec![
                // 1: Catalog with all sensitive metadata / structure / outline / attachment / private keys
                (
                    1,
                    concat!(
                        "<< /Type /Catalog /Pages 2 0 R ",
                        "/StructTreeRoot 10 0 R ",
                        "/MarkInfo << /Marked true >> ",
                        "/Metadata 12 0 R ",
                        "/Outlines 13 0 R ",
                        "/Names 15 0 R ",
                        "/PieceInfo << /App << /Private (CANARY_CATALOG_PIECEINFO) >> >> ",
                        "/Threads [ 18 0 R ] ",
                        "/PageLabels << /Nums [ 0 << /P (CANARY_PAGELABEL) >> ] >> ",
                        "/Dests << /CANARY_DEST [ 3 0 R /Fit ] >> ",
                        "/SpiderInfo << /V 1.0 /ID (CANARY_SPIDERINFO) >> ",
                        "/Collection << /D (CANARY_COLLECTION) >> ",
                        ">>"
                    )
                    .as_bytes()
                    .to_vec(),
                ),
                // 2: Pages
                (2, b"<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>".to_vec()),
                // 3: Page 0 (will be redacted)
                (
                    3,
                    concat!(
                        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] ",
                        "/Resources << /Font << /F1 5 0 R >> >> ",
                        "/Contents 6 0 R ",
                        "/Metadata 20 0 R ",
                        "/StructParents 0 ",
                        "/B [ 19 0 R ] ",
                        "/Thumb 21 0 R ",
                        "/PieceInfo << /App << /Private (CANARY_PAGE_PIECEINFO) >> >> ",
                        ">>"
                    )
                    .as_bytes()
                    .to_vec(),
                ),
                // 4: Page 1 (unredacted, but must still drop StructParents and B on document redaction)
                (
                    4,
                    concat!(
                        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] ",
                        "/Resources << /Font << /F1 5 0 R >> >> ",
                        "/Contents 7 0 R ",
                        "/StructParents 1 ",
                        "/B [ 19 0 R ] ",
                        ">>"
                    )
                    .as_bytes()
                    .to_vec(),
                ),
                // 5: Standard Helvetica font
                (
                    5,
                    b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
                ),
                // 6: Page 0 content stream (PDF y=700 -> visual y=92)
                (
                    6,
                    stream_obj(
                        "",
                        b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (REDACT-BODY-MARKER) Tj 1 0 0 1 72 500 Tm (KEEP-PAGE-ZERO) Tj ET",
                    ),
                ),
                // 7: Page 1 content stream
                (
                    7,
                    stream_obj("", b"BT /F1 12 Tf 1 0 0 1 72 700 Tm (KEEP-PAGE-ONE) Tj ET"),
                ),
                // 10-11: StructTreeRoot with /ActualText and /Alt canaries
                (10, b"<< /Type /StructTreeRoot /K [ 11 0 R ] >>".to_vec()),
                (
                    11,
                    b"<< /Type /StructElem /S /P /P 10 0 R /Pg 3 0 R /ActualText (CANARY_STRUCT_ACTUALTEXT) /Alt (CANARY_STRUCT_ALT) >>"
                        .to_vec(),
                ),
                // 12: Catalog XMP Metadata stream
                (
                    12,
                    stream_obj(
                        "/Type /Metadata /Subtype /XML",
                        b"<x:xmpmeta><dc:description>CANARY_XMP_METADATA</dc:description></x:xmpmeta>",
                    ),
                ),
                // 13-14: Outlines
                (
                    13,
                    b"<< /Type /Outlines /First 14 0 R /Last 14 0 R /Count 1 >>".to_vec(),
                ),
                (
                    14,
                    b"<< /Title (CANARY_OUTLINE_TITLE) /Parent 13 0 R /Dest [ 3 0 R /Fit ] >>"
                        .to_vec(),
                ),
                // 15-17: Names -> EmbeddedFiles
                (
                    15,
                    b"<< /EmbeddedFiles << /Names [ (CANARY_EMBEDDED_NAME) 16 0 R ] >> >>".to_vec(),
                ),
                (
                    16,
                    b"<< /Type /Filespec /F (CANARY_EMBEDDED_NAME) /EF << /F 17 0 R >> >>".to_vec(),
                ),
                (
                    17,
                    stream_obj("/Type /EmbeddedFile", b"CANARY_EMBEDDED_FILE_BYTES"),
                ),
                // 18-19: Threads and Bead
                (
                    18,
                    b"<< /Type /Thread /I << /Title (CANARY_THREAD_TITLE) >> /F 19 0 R >>".to_vec(),
                ),
                (
                    19,
                    b"<< /Type /Bead /T 18 0 R /P 3 0 R /R [ 0 0 100 100 ] /V 19 0 R /N 19 0 R >>"
                        .to_vec(),
                ),
                // 20: Page 0 Metadata stream
                (
                    20,
                    stream_obj(
                        "/Type /Metadata /Subtype /XML",
                        b"<x:xmpmeta><dc:title>CANARY_PAGE_METADATA</dc:title></x:xmpmeta>",
                    ),
                ),
                // 21: Page 0 Thumb stream
                (
                    21,
                    stream_obj(
                        "/Type /XObject /Subtype /Image /Width 2 /Height 2 /ColorSpace /DeviceGray /BitsPerComponent 8",
                        b"CANARY_THUMB",
                    ),
                ),
                // 22: Trailer Info dictionary
                (
                    22,
                    concat!(
                        "<< /Title (CANARY_TRAILER_INFO_TITLE) ",
                        "/Author (CANARY_TRAILER_INFO_AUTHOR) ",
                        "/Subject (CANARY_TRAILER_INFO_SUBJECT) ",
                        "/Keywords (CANARY_TRAILER_INFO_KEYWORDS) >>"
                    )
                    .as_bytes()
                    .to_vec(),
                ),
            ],
            "/Info 22 0 R",
        )
    }

    #[test]
    fn redaction_strips_sensitive_catalog_page_and_trailer_metadata_while_full_optimize_preserves_it(
    ) {
        use crate::{PdfSession, SaveMode};

        let pdf = build_metadata_rich_two_page_pdf();
        let canaries = [
            "CANARY_STRUCT_ACTUALTEXT",
            "CANARY_STRUCT_ALT",
            "CANARY_XMP_METADATA",
            "CANARY_OUTLINE_TITLE",
            "CANARY_EMBEDDED_NAME",
            "CANARY_EMBEDDED_FILE_BYTES",
            "CANARY_CATALOG_PIECEINFO",
            "CANARY_TRAILER_INFO_TITLE",
            "CANARY_TRAILER_INFO_SUBJECT",
            "CANARY_PAGE_METADATA",
            "CANARY_PAGE_PIECEINFO",
            "CANARY_THUMB",
            "CANARY_THREAD_TITLE",
            "CANARY_PAGELABEL",
            "CANARY_DEST",
            "CANARY_SPIDERINFO",
            "CANARY_COLLECTION",
            "REDACT-BODY-MARKER",
        ];

        // 1) Non-redaction SaveMode::FullOptimize must preserve Catalog, Page, and Trailer metadata.
        {
            let mut session =
                PdfSession::open(Arc::new(pdf.clone()), None).expect("open non-redacted pdf");
            add_test_note(&mut session);
            let opt_pdf = session
                .compile_save(SaveMode::FullOptimize)
                .expect("non-redaction full optimize");
            assert_ne!(opt_pdf, pdf, "must exercise a real rewrite");
            let opt_reader =
                PdfDocumentReader::parse(&opt_pdf).expect("parse non-redacted full optimize pdf");
            let opt_slice = opt_reader.pdf_slice(&opt_pdf);
            assert!(
                opt_reader.trailer().contains_key("Info"),
                "non-redaction FullOptimize must preserve Trailer /Info"
            );
            let opt_catalog = opt_reader
                .trailer()
                .get("Root")
                .and_then(|r| opt_reader.resolve(opt_slice, r))
                .and_then(|v| v.into_dict())
                .expect("opt catalog");
            for key in [
                "StructTreeRoot",
                "MarkInfo",
                "Metadata",
                "Outlines",
                "Names",
                "PieceInfo",
                "Threads",
                "PageLabels",
                "Dests",
                "SpiderInfo",
                "Collection",
            ] {
                assert!(
                    opt_catalog.contains_key(key),
                    "non-redaction FullOptimize must preserve Catalog /{key}"
                );
            }
            let opt_page0 = opt_reader
                .read_object(
                    opt_slice,
                    opt_reader.page(opt_slice, 0).expect("opt page 0").obj_num,
                )
                .and_then(|v| v.into_dict())
                .expect("opt page 0 dict");
            for key in ["Metadata", "StructParents", "B", "Thumb", "PieceInfo"] {
                assert!(
                    opt_page0.contains_key(key),
                    "non-redaction FullOptimize must preserve Page 0 /{key}"
                );
            }
            let opt_lossy = String::from_utf8_lossy(&opt_pdf);
            for marker in [
                "CANARY_STRUCT_ACTUALTEXT",
                "CANARY_XMP_METADATA",
                "CANARY_OUTLINE_TITLE",
                "CANARY_EMBEDDED_FILE_BYTES",
                "CANARY_CATALOG_PIECEINFO",
                "CANARY_TRAILER_INFO_SUBJECT",
                "CANARY_PAGE_METADATA",
            ] {
                let mut encoded = Vec::new();
                write_cos_value(&CosValue::Str(marker.as_bytes().to_vec()), &mut encoded);
                assert!(
                    opt_lossy.contains(marker)
                        || opt_pdf
                            .windows(encoded.len())
                            .any(|window| window == encoded),
                    "non-redaction FullOptimize must preserve canary {marker}"
                );
            }
        }

        // 2) True redaction via redact_region + SaveMode::FullOptimize must strip all sensitive
        //    Catalog, Page, and Trailer metadata without leaving dangling pointers.
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open pdf for redaction");
        let redact_rect = PdfRect {
            left: 60.0,
            top: 75.0,
            right: 260.0,
            bottom: 105.0,
        };
        let (_frame, stripped) = session
            .redact_region(0, redact_rect, 0xFF00_0000, 1000)
            .expect("redact region");
        assert!(
            stripped >= 1,
            "expected redacted text to be stripped, got {stripped}"
        );
        let output_pdf = session
            .compile_save(SaveMode::FullOptimize)
            .expect("redacted full optimize save");

        let output_lossy = String::from_utf8_lossy(&output_pdf);
        let output_upper = output_lossy.to_ascii_uppercase();
        for marker in canaries {
            let hex: String = marker.bytes().map(|b| format!("{b:02X}")).collect();
            assert!(
                !output_lossy.contains(marker) && !output_upper.contains(&hex),
                "redacted PDF must not contain canary {marker} (raw or hex)"
            );
        }

        // Verify structural cleanliness: Catalog, Page 0, Page 1, and Trailer dictionaries.
        let reader = PdfDocumentReader::parse(&output_pdf).expect("parse redacted pdf");
        let slice = reader.pdf_slice(&output_pdf);
        assert!(
            !reader.trailer().contains_key("Info"),
            "redacted PDF trailer must omit /Info"
        );
        let catalog = reader
            .trailer()
            .get("Root")
            .and_then(|r| reader.resolve(slice, r))
            .and_then(|v| v.into_dict())
            .expect("redacted catalog");
        for key in [
            "StructTreeRoot",
            "MarkInfo",
            "Metadata",
            "Outlines",
            "Names",
            "PieceInfo",
            "Threads",
            "PageLabels",
            "Dests",
            "SpiderInfo",
            "Collection",
        ] {
            assert!(
                !catalog.contains_key(key),
                "redacted PDF catalog must omit /{key}"
            );
        }

        let page0 = reader
            .read_object(slice, reader.page(slice, 0).expect("page 0").obj_num)
            .and_then(|v| v.into_dict())
            .expect("page 0 dict");
        for key in ["Thumb", "PieceInfo", "Metadata", "StructParents", "B"] {
            assert!(!page0.contains_key(key), "redacted Page 0 must omit /{key}");
        }

        let page1 = reader
            .read_object(slice, reader.page(slice, 1).expect("page 1").obj_num)
            .and_then(|v| v.into_dict())
            .expect("page 1 dict");
        for key in ["StructParents", "B"] {
            assert!(
                !page1.contains_key(key),
                "unredacted Page 1 in redacted PDF must omit /{key} to avoid dangling pointers"
            );
        }

        // Verify the redacted PDF reopens cleanly via PdfSession::open and preserves unredacted text.
        let mut reopened = PdfSession::open(Arc::new(output_pdf), None).expect("reopen redacted");
        let page0_text: String = reopened
            .list_text_nodes(0)
            .expect("list page 0")
            .into_iter()
            .map(|n| n.text)
            .collect();
        assert!(
            page0_text.contains("KEEP-PAGE-ZERO"),
            "unredacted text on page 0 must survive: {page0_text}"
        );
        assert!(
            !page0_text.contains("REDACT-BODY-MARKER"),
            "redacted text on page 0 must not survive: {page0_text}"
        );
        let page1_text: String = reopened
            .list_text_nodes(1)
            .expect("list page 1")
            .into_iter()
            .map(|n| n.text)
            .collect();
        assert!(
            page1_text.contains("KEEP-PAGE-ONE"),
            "unredacted text on page 1 must survive: {page1_text}"
        );
    }

    fn build_marked_content_redaction_pdf() -> Vec<u8> {
        use crate::test_pdf_builder::{build_pdf_with_options, stream_obj, PdfBuildOptions};

        let to_hex = |s: &str| -> String { s.bytes().map(|b| format!("{b:02X}")).collect() };
        let to_utf16be_hex = |s: &str| -> String {
            let mut out = String::from("FEFF");
            for u in s.encode_utf16() {
                out.push_str(&format!("{u:04X}"));
            }
            out
        };

        let hex_alt = to_hex("CANARY_INLINE_HEX_ALT");
        let utf16_e = to_utf16be_hex("CANARY_UTF16_E");
        let page_stream = format!(
            concat!(
                "/P << /ActualText (CANARY_OUTER_ACTUALTEXT) /MCID 0 >> BDC\n",
                "/Span << /ActualText (CANARY_INLINE_ACTUALTEXT) /Alt <{hex_alt}> /E <{utf16_e}> /OC << /Type /OCMD /P /AllOn >> >> BDC\n",
                "BT /F1 12 Tf 1 0 0 1 72 700 Tm (REDACT-INLINE) Tj ET\n",
                "EMC\n",
                "EMC\n",
                "/Artifact << /ActualText (CANARY_DP_ACTUALTEXT) /E (CANARY_DP_E) >> DP\n",
                "/Span /MC0 BDC\n",
                "BT /F1 12 Tf 1 0 0 1 72 670 Tm (REDACT-PROP) Tj ET\n",
                "EMC\n",
                "/Artifact /MC1 DP\n",
                "/OC /Layer1 BDC\n",
                "/MattarHighlight << /Color 16776960 >> BDC\n",
                "/MattarDecoration << /Kind /Underline >> BDC\n",
                "BT /F1 12 Tf 1 0 0 1 72 500 Tm (KEEP-VISIBLE-TEXT) Tj ET\n",
                "EMC\n",
                "EMC\n",
                "EMC\n",
                "q 1 0 0 1 72 620 cm /Fm1 Do Q\n"
            ),
            hex_alt = hex_alt,
            utf16_e = utf16_e,
        );
        let form_stream = concat!(
            "/Span << /ActualText (CANARY_FORM_INLINE_ACTUALTEXT) /Alt (CANARY_FORM_INLINE_ALT) /E (CANARY_FORM_INLINE_E) >> BDC\n",
            "BT /F1 12 Tf 1 0 0 1 0 0 Tm (FORM-SECRET KEEP-FORM-TAIL) Tj ET\n",
            "EMC\n",
            "/Span /FMC0 BDC\n",
            "BT /F1 12 Tf 1 0 0 1 0 -20 Tm (FORM-PROP-SECRET) Tj ET\n",
            "EMC\n"
        );

        build_pdf_with_options(
            vec![
                // 1: Catalog with OCProperties pointing to OCG 8 0 R
                (
                    1,
                    b"<< /Type /Catalog /Pages 2 0 R /OCProperties << /OCGs [ 8 0 R ] /D << /ON [ 8 0 R ] >> >> >>"
                        .to_vec(),
                ),
                // 2: Pages
                (2, b"<< /Type /Pages /Kids [ 3 0 R ] /Count 1 >>".to_vec()),
                // 3: Page 0 with indirect /Properties (6 0 R) and Form XObject /Fm1 (7 0 R)
                (
                    3,
                    b"<< /Type /Page /Parent 2 0 R /MediaBox [ 0 0 612 792 ] /Resources << /Font << /F1 4 0 R >> /Properties 6 0 R /XObject << /Fm1 7 0 R >> >> /Contents 5 0 R >>"
                        .to_vec(),
                ),
                // 4: Font
                (
                    4,
                    b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
                ),
                // 5: Page 0 content stream
                (5, stream_obj("", page_stream.as_bytes())),
                // 6: Indirect /Resources /Properties dictionary
                (
                    6,
                    b"<< /MC0 9 0 R /MC1 << /ActualText (CANARY_PROP_DP_ACTUALTEXT) /Alt (CANARY_PROP_DP_ALT) /MCID 7 >> /MC_UNUSED << /ActualText (CANARY_UNUSED_PROP) >> /Layer1 8 0 R >>"
                        .to_vec(),
                ),
                // 7: Form XObject with inline BDC and its own /Resources /Properties
                (
                    7,
                    stream_obj(
                        "/Type /XObject /Subtype /Form /BBox [ 0 -40 300 30 ] /Resources << /Font << /F1 4 0 R >> /Properties << /FMC0 10 0 R /FMC_UNUSED << /Alt (CANARY_FORM_UNUSED) >> >> >>",
                        form_stream.as_bytes(),
                    ),
                ),
                // 8: Optional Content Group
                (8, b"<< /Type /OCG /Name (VisibleLayer) >>".to_vec()),
                // 9: Indirect property dictionary for /MC0
                (
                    9,
                    b"<< /ActualText (CANARY_PROP_ACTUALTEXT) /Alt (CANARY_PROP_ALT) /E (CANARY_PROP_E) /OC 8 0 R /MCID 2 >>"
                        .to_vec(),
                ),
                // 10: Indirect property dictionary for Form XObject /FMC0
                (
                    10,
                    b"<< /ActualText (CANARY_FORM_PROP_ACTUALTEXT) /Alt (CANARY_FORM_PROP_ALT) /E (CANARY_FORM_PROP_E) >>"
                        .to_vec(),
                ),
            ],
            PdfBuildOptions {
                version: "1.5",
                ..Default::default()
            },
        )
    }

    fn count_bdc_emc_balance(stream: &[u8]) -> (usize, usize) {
        let mut lex = crate::pdf::cos::Lexer::new(stream, 0);
        let mut bdc = 0usize;
        let mut emc = 0usize;
        while lex.pos < stream.len() {
            lex.skip_ws_and_comments();
            if lex.pos >= stream.len() {
                break;
            }
            let start = lex.pos;
            let b = stream[lex.pos];
            if b.is_ascii_alphabetic() || matches!(b, b'\'' | b'"' | b'*') {
                let op = crate::pdf::parser::read_operator(stream, &mut lex.pos);
                match op {
                    b"BI" => crate::pdf::parser::skip_inline_image(stream, &mut lex.pos),
                    b"BDC" | b"BMC" => bdc += 1,
                    b"EMC" => emc += 1,
                    _ => {}
                }
            } else if lex.read_content_object().is_none() && lex.pos == start {
                lex.pos += 1;
            }
        }
        (bdc, emc)
    }

    #[test]
    fn redaction_strips_marked_content_text_in_inline_bdc_dp_properties_and_form_xobjects() {
        use crate::{PdfSession, SaveMode};

        let pdf = build_marked_content_redaction_pdf();
        let canaries = [
            "CANARY_OUTER_ACTUALTEXT",
            "CANARY_INLINE_ACTUALTEXT",
            "CANARY_INLINE_HEX_ALT",
            "CANARY_UTF16_E",
            "CANARY_DP_ACTUALTEXT",
            "CANARY_DP_E",
            "CANARY_PROP_ACTUALTEXT",
            "CANARY_PROP_ALT",
            "CANARY_PROP_E",
            "CANARY_PROP_DP_ACTUALTEXT",
            "CANARY_PROP_DP_ALT",
            "CANARY_UNUSED_PROP",
            "CANARY_FORM_INLINE_ACTUALTEXT",
            "CANARY_FORM_INLINE_ALT",
            "CANARY_FORM_INLINE_E",
            "CANARY_FORM_PROP_ACTUALTEXT",
            "CANARY_FORM_PROP_ALT",
            "CANARY_FORM_PROP_E",
            "CANARY_FORM_UNUSED",
        ];

        // 1) Non-redaction SaveMode::FullOptimize must preserve all inline BDC/DP and
        //    /Resources /Properties marked-content entries unchanged.
        {
            let mut session =
                PdfSession::open(Arc::new(pdf.clone()), None).expect("open non-redacted pdf");
            add_test_note(&mut session);
            let opt_pdf = session
                .compile_save(SaveMode::FullOptimize)
                .expect("non-redaction full optimize");
            let opt_reader =
                PdfDocumentReader::parse(&opt_pdf).expect("parse non-redacted full optimize");
            let opt_slice = opt_reader.pdf_slice(&opt_pdf);
            let opt_page = opt_reader.page(opt_slice, 0).expect("opt page 0");
            let opt_stream = opt_reader
                .read_page_content_bytes(opt_slice, opt_page)
                .expect("opt page 0 stream");
            let opt_stream_str = String::from_utf8_lossy(&opt_stream);
            assert!(
                opt_stream_str.contains("CANARY_INLINE_ACTUALTEXT"),
                "non-redaction FullOptimize must preserve inline BDC /ActualText"
            );
            assert!(
                opt_stream_str.contains("CANARY_DP_ACTUALTEXT"),
                "non-redaction FullOptimize must preserve inline DP /ActualText"
            );
            let opt_props = opt_page
                .resources
                .get("Properties")
                .and_then(|v| opt_reader.resolve(opt_slice, v))
                .and_then(|v| v.into_dict())
                .expect("non-redaction FullOptimize must preserve /Resources /Properties");
            assert!(
                opt_props.contains_key("MC0") && opt_props.contains_key("MC_UNUSED"),
                "non-redaction FullOptimize must preserve all /Properties entries"
            );
            let opt_mc0 = opt_props
                .get("MC0")
                .and_then(|v| opt_reader.resolve(opt_slice, v))
                .and_then(|v| v.into_dict())
                .expect("opt MC0 dict");
            assert!(
                opt_mc0.contains_key("ActualText")
                    && opt_mc0.contains_key("Alt")
                    && opt_mc0.contains_key("E"),
                "non-redaction FullOptimize must preserve /Properties /MC0 text keys"
            );
        }

        // 2) True redaction (covering full-span inline/prop text AND partial + full text inside
        //    Form XObject /Fm1) + SaveMode::FullOptimize must scrub all marked-content text keys.
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open pdf for redaction");
        // Cover y_pdf ~ 595..715 (y_top ~ 77..197) and x = 60..145 so:
        // - REDACT-INLINE (y=700) and REDACT-PROP (y=670) are fully redacted
        // - FORM-SECRET (x=72..145, y=620) is partially redacted (KEEP-FORM-TAIL survives)
        // - FORM-PROP-SECRET (y=600) is redacted
        // - KEEP-VISIBLE-TEXT (y=500) is untouched
        let redact_rect = PdfRect {
            left: 60.0,
            top: 75.0,
            right: 160.0,
            bottom: 205.0,
        };
        let (_frame, stripped) = session
            .redact_region(0, redact_rect, 0xFF00_0000, 1000)
            .expect("redact region");
        assert!(
            stripped >= 3,
            "expected page + form text to be stripped, got {stripped}"
        );
        let output_pdf = session
            .compile_save(SaveMode::FullOptimize)
            .expect("redacted full optimize save");

        let reader = PdfDocumentReader::parse(&output_pdf).expect("parse redacted pdf");
        let slice = reader.pdf_slice(&output_pdf);
        let page0 = reader.page(slice, 0).expect("redacted page 0");
        let decoded_page_stream = reader
            .read_page_content_bytes(slice, page0)
            .expect("decode redacted page 0 stream");
        let decoded_page_str = String::from_utf8_lossy(&decoded_page_stream);

        // Check raw output PDF bytes (catches indirect objects) AND decoded page/form streams.
        let mut searchable_blobs = vec![output_pdf.clone(), decoded_page_stream.clone()];
        let mut checked_form_props = false;
        if let Some(xobjects) = page0
            .resources
            .get("XObject")
            .and_then(|v| reader.resolve(slice, v))
            .and_then(|v| v.into_dict())
        {
            for xobj_val in xobjects.values() {
                if let Some(xobj) = reader.resolve(slice, xobj_val) {
                    if let Some(xobj_dict) = xobj.as_dict() {
                        if let Some(form_props) = xobj_dict
                            .get("Resources")
                            .and_then(|v| reader.resolve(slice, v))
                            .and_then(|v| v.into_dict())
                            .and_then(|r| r.get("Properties").cloned())
                            .and_then(|v| reader.resolve(slice, &v))
                            .and_then(|v| v.into_dict())
                        {
                            checked_form_props = true;
                            assert!(
                                !form_props.contains_key("FMC_UNUSED"),
                                "unreferenced /FMC_UNUSED must be pruned from Form /Properties"
                            );
                            if let Some(fmc0) = form_props
                                .get("FMC0")
                                .and_then(|v| reader.resolve(slice, v))
                                .and_then(|v| v.into_dict())
                            {
                                for forbidden in ["ActualText", "Alt", "E"] {
                                    assert!(
                                        !fmc0.contains_key(forbidden),
                                        "Form /Properties /FMC0 must strip /{forbidden}"
                                    );
                                }
                            }
                        }
                    }
                    if let Ok(decoded_form) = reader.decode_content_stream(slice, &xobj) {
                        let (fb, fe) = count_bdc_emc_balance(&decoded_form);
                        assert_eq!(
                            fb, fe,
                            "Form XObject BDC/EMC nesting must stay balanced: bdc={fb}, emc={fe}"
                        );
                        searchable_blobs.push(decoded_form);
                    }
                }
            }
        }
        assert!(
            checked_form_props,
            "expected rewritten Form XObject to retain sanitized /Properties"
        );

        for blob in &searchable_blobs {
            let lossy = String::from_utf8_lossy(blob);
            let upper = lossy.to_ascii_uppercase();
            for marker in canaries {
                let hex: String = marker.bytes().map(|b| format!("{b:02X}")).collect();
                let utf16_hex: String = marker.encode_utf16().map(|u| format!("{u:04X}")).collect();
                assert!(
                    !lossy.contains(marker) && !upper.contains(&hex) && !upper.contains(&utf16_hex),
                    "redacted PDF/stream must not contain canary {marker}"
                );
            }
        }

        // Verify BDC/EMC nesting balance and preservation of Mattar markers and /OC.
        let (bdc_count, emc_count) = count_bdc_emc_balance(&decoded_page_stream);
        assert_eq!(
            bdc_count, emc_count,
            "Page BDC/EMC nesting must stay balanced: bdc={bdc_count}, emc={emc_count}"
        );
        assert!(
            decoded_page_str.contains("/MattarHighlight"),
            "redacted page must preserve /MattarHighlight BDC: {decoded_page_str}"
        );
        assert!(
            decoded_page_str.contains("/MattarDecoration"),
            "redacted page must preserve /MattarDecoration BDC: {decoded_page_str}"
        );
        assert!(
            decoded_page_str.contains("/OC"),
            "redacted page must preserve /OC entries: {decoded_page_str}"
        );

        // Verify /Resources /Properties sanitized: MC0/MC1 scrubbed of text keys, /OC preserved,
        // MC_UNUSED pruned, and Layer1 OCG preserved with matching Catalog /OCProperties object.
        let props = page0
            .resources
            .get("Properties")
            .and_then(|v| reader.resolve(slice, v))
            .and_then(|v| v.into_dict())
            .expect("redacted page 0 should retain sanitized /Properties for live BDC/DP/OC");
        assert!(
            !props.contains_key("MC_UNUSED"),
            "unreferenced /MC_UNUSED must be pruned from /Resources /Properties"
        );
        let mc0 = props
            .get("MC0")
            .and_then(|v| reader.resolve(slice, v))
            .and_then(|v| v.into_dict())
            .expect("live /MC0 must remain in /Properties");
        for forbidden in ["ActualText", "Alt", "E"] {
            assert!(
                !mc0.contains_key(forbidden),
                "/Properties /MC0 must strip /{forbidden}"
            );
        }
        assert!(
            mc0.contains_key("OC"),
            "/Properties /MC0 must preserve /OC reference"
        );
        assert!(
            props.contains_key("Layer1"),
            "/Properties must preserve /Layer1 OCG entry"
        );
        let catalog = reader
            .trailer()
            .get("Root")
            .and_then(|r| reader.resolve(slice, r))
            .and_then(|v| v.into_dict())
            .expect("redacted catalog");
        let ocg_ref_in_catalog = catalog
            .get("OCProperties")
            .and_then(|v| reader.resolve(slice, v))
            .and_then(|v| v.into_dict())
            .and_then(|d| d.get("OCGs").cloned())
            .and_then(|v| reader.resolve(slice, &v))
            .and_then(|v| v.as_array().and_then(|a| a.first().cloned()));
        assert_eq!(
            props.get("Layer1").cloned(),
            ocg_ref_in_catalog,
            "/Properties /Layer1 must preserve OCG object identity with Catalog /OCProperties"
        );

        // Verify redacted PDF reopens cleanly and unredacted text survives.
        let mut reopened = PdfSession::open(Arc::new(output_pdf), None).expect("reopen redacted");
        let text: String = reopened
            .list_text_nodes(0)
            .expect("list page 0")
            .into_iter()
            .map(|n| n.text)
            .collect();
        assert!(
            text.contains("KEEP-VISIBLE-TEXT"),
            "unredacted page text must survive: {text}"
        );
        assert!(
            !text.contains("REDACT-INLINE") && !text.contains("REDACT-PROP"),
            "redacted text must not survive: {text}"
        );
    }

    #[test]
    fn emit_paint_ref_if_changed_formats_all_device_and_named_operators() {
        use crate::scene::{NamedPaintComponents, PaintComponents, PaintNumber, PdfPaint};

        let mut out = Vec::new();
        let mut active_paint = None;
        let mut active_cs = None;

        let g_fill = PdfPaint::DeviceGray {
            is_stroke: false,
            gray: PaintNumber::Int(0),
        };
        emit_paint_ref_if_changed(
            false,
            Some(&g_fill),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );
        // Repeating the same paint must be deduplicated.
        emit_paint_ref_if_changed(
            false,
            Some(&g_fill),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );

        let g_stroke = g_fill.to_stroke();
        emit_paint_ref_if_changed(
            true,
            Some(&g_stroke),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );

        let rg_fill = PdfPaint::DeviceRgb {
            is_stroke: false,
            components: [
                PaintNumber::Int(1),
                PaintNumber::from_real(0.5),
                PaintNumber::Int(0),
            ],
        };
        emit_paint_ref_if_changed(
            false,
            Some(&rg_fill),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );

        let rg_stroke = rg_fill.to_stroke();
        emit_paint_ref_if_changed(
            true,
            Some(&rg_stroke),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );

        let k_fill = PdfPaint::DeviceCmyk {
            is_stroke: false,
            components: [
                PaintNumber::from_real(0.2),
                PaintNumber::from_real(0.4),
                PaintNumber::from_real(0.6),
                PaintNumber::from_real(0.1),
            ],
        };
        emit_paint_ref_if_changed(
            false,
            Some(&k_fill),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );

        let k_stroke = k_fill.to_stroke();
        emit_paint_ref_if_changed(
            true,
            Some(&k_stroke),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );

        let cs_only = PdfPaint::Named {
            color_space_name: Arc::from("CS17"),
            components: None,
        };
        emit_paint_ref_if_changed(
            false,
            Some(&cs_only),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );

        let sc_fill = PdfPaint::Named {
            color_space_name: Arc::from("CS17"),
            components: Some(NamedPaintComponents {
                is_stroke: false,
                is_extended: false,
                components: PaintComponents::from_slice(&[PaintNumber::Int(3)]),
            }),
        };
        // Same active_cs ("CS17"), so /CS17 cs must not be re-emitted.
        emit_paint_ref_if_changed(
            false,
            Some(&sc_fill),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );

        let scn_fill = PdfPaint::Named {
            color_space_name: Arc::from("Spot 1"),
            components: Some(NamedPaintComponents {
                is_stroke: false,
                is_extended: true,
                components: PaintComponents::from_slice(&[
                    PaintNumber::from_real(0.25),
                    PaintNumber::from_real(0.75),
                ]),
            }),
        };
        emit_paint_ref_if_changed(
            false,
            Some(&scn_fill),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );

        let sc_stroke = sc_fill.to_stroke();
        emit_paint_ref_if_changed(
            true,
            Some(&sc_stroke),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );

        let scn_stroke = scn_fill.to_stroke();
        emit_paint_ref_if_changed(
            true,
            Some(&scn_stroke),
            0,
            &mut active_paint,
            &mut active_cs,
            &mut out,
        );

        assert_eq!(
            String::from_utf8(out).expect("utf8"),
            concat!(
                "0 g\n",
                "0 G\n",
                "1 0.5 0 rg\n",
                "1 0.5 0 RG\n",
                "0.2 0.4 0.6 0.1 k\n",
                "0.2 0.4 0.6 0.1 K\n",
                "/CS17 cs\n",
                "3 sc\n",
                "/Spot#201 cs\n",
                "0.25 0.75 scn\n",
                "/CS17 CS\n",
                "3 SC\n",
                "/Spot#201 CS\n",
                "0.25 0.75 SCN\n",
            )
        );
    }

    #[test]
    fn write_pdf_real_and_int_handle_edge_cases() {
        let fmt_real = |v: f64| {
            let mut out = Vec::new();
            write_pdf_real(v, &mut out);
            String::from_utf8(out).expect("utf8")
        };
        let fmt_int = |v: i64| {
            let mut out = Vec::new();
            write_pdf_int(v, &mut out);
            String::from_utf8(out).expect("utf8")
        };

        assert_eq!(fmt_real(0.0), "0");
        assert_eq!(fmt_real(-0.0), "0");
        assert_eq!(fmt_real(f64::NAN), "0");
        assert_eq!(fmt_real(f64::INFINITY), "0");
        assert_eq!(fmt_real(f64::NEG_INFINITY), "0");
        assert_eq!(fmt_real(1e-13), "0");
        assert_eq!(fmt_real(-1e-12), "0");
        assert_eq!(fmt_real(42.0), "42");
        assert_eq!(fmt_real(-42.0), "-42");
        assert_eq!(fmt_real(0.500000), "0.5");
        assert_eq!(fmt_real(0.00048828125), "0.00048828125");
        assert_eq!(fmt_real(-0.00048828125), "-0.00048828125");
        assert_eq!(fmt_real(1e60), format!("{:.0}", 1e60_f64));

        assert_eq!(fmt_int(0), "0");
        assert_eq!(fmt_int(123456), "123456");
        assert_eq!(fmt_int(i64::MIN), "-9223372036854775808");
        assert_eq!(fmt_int(i64::MAX), "9223372036854775807");
    }

    #[test]
    fn compile_incremental_delta_matches_full_incremental_and_redaction_stays_full_optimize() {
        let pdf_bytes = build_single_page_pdf_with_objects(
            "",
            "<< /Font << /F1 5 0 R >> >>",
            b"BT /F1 12 Tf 72 720 Td (Original Delta Text) Tj ET\n",
            &[(
                5,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
            )],
        );
        let mut session = crate::PdfSession::open(Arc::new(pdf_bytes.clone()), None).expect("open");

        // 1. Clean session -> NoChange
        assert_eq!(
            session
                .compile_save_delta(SaveMode::Incremental)
                .expect("clean delta"),
            CompiledSaveOutput::NoChange
        );

        // 2. Mutate text -> IncrementalDelta matches compile_save byte-for-byte
        let nodes = session.list_text_nodes(0).expect("list nodes");
        session
            .replace_text(0, &nodes[0].id, "Delta Text".into(), 10, None, 100)
            .expect("replace text");

        let delta = match session
            .compile_save_delta(SaveMode::Incremental)
            .expect("dirty delta")
        {
            CompiledSaveOutput::IncrementalDelta(d) => d,
            other => panic!("expected IncrementalDelta, got {other:?}"),
        };
        let full = session
            .compile_save(SaveMode::Incremental)
            .expect("compile_save");
        let mut combined = Vec::with_capacity(pdf_bytes.len() + delta.len());
        combined.extend_from_slice(&pdf_bytes);
        combined.extend_from_slice(&delta);
        assert_eq!(combined, full);

        // 3. Redaction upgrades SaveMode::Incremental to FullDocument (never IncrementalDelta)
        let rect = PdfRect {
            left: 50.0,
            top: 50.0,
            right: 250.0,
            bottom: 120.0,
        };
        session
            .redact_region(0, rect, 0xFF00_0000, 200)
            .expect("redact_region");
        let redacted_output = session
            .compile_save_delta(SaveMode::Incremental)
            .expect("redacted save delta");
        assert!(
            matches!(redacted_output, CompiledSaveOutput::FullDocument(_)),
            "redaction saves must stay on SaveMode::FullOptimize (FullDocument)"
        );
    }

    #[test]
    fn single_page_pdf_template_matches_direct_and_highlight_branches_emit_expected_quads() {
        let pdf_bytes = build_single_page_pdf_with_objects(
            "",
            "<< /Font << /F1 5 0 R >> >>",
            b"BT /F1 12 Tf 72 720 Td (Hello Template) Tj ET\n",
            &[(
                5,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
            )],
        );
        let reader = Arc::new(PdfDocumentReader::parse(&pdf_bytes).expect("parse pdf"));
        let source: Arc<dyn crate::ByteSource> = Arc::new(pdf_bytes.clone());
        let resolved = reader.page(&pdf_bytes, 0).expect("page 0");
        let raw_content = reader
            .read_page_content_bytes(&pdf_bytes, resolved)
            .expect("raw content");
        let mut atlas = crate::text::font::FontAtlas::new(None);
        let scene = crate::pdf::parser::PageSceneParser::parse_page_with_source_and_content(
            &reader,
            &source,
            resolved,
            &raw_content,
            &mut atlas,
        )
        .expect("parse scene");
        let layouts: HashMap<String, Arc<ShapedTextLayout>> = HashMap::new();

        let template = build_preview_page_template(&reader, &pdf_bytes, resolved);
        let from_template = build_single_page_pdf_from_template(
            &reader,
            &pdf_bytes,
            resolved,
            &template,
            SinglePageContent::RewriteForms {
                scene: &scene,
                raw_content: &raw_content,
                layouts: &layouts,
                underlay: false,
            },
            None,
            StreamCompression::None,
            None,
        )
        .expect("from_template");
        let direct = build_single_page_pdf(
            &reader,
            &pdf_bytes,
            resolved,
            SinglePageContent::RewriteForms {
                scene: &scene,
                raw_content: &raw_content,
                layouts: &layouts,
                underlay: false,
            },
            None,
            StreamCompression::None,
            None,
        )
        .expect("direct");
        assert_eq!(
            from_template, direct,
            "build_single_page_pdf_from_template and build_single_page_pdf must produce byte-identical PDFs for matching inputs"
        );

        // Verify both emit_text_frame_highlights branches (per-run highlight_rects and fallback line-band).
        let text_node = scene
            .root
            .children
            .iter()
            .find_map(|n| match &**n {
                crate::scene::SceneNode::TextFrame(tf) => Some(tf),
                _ => None,
            })
            .expect("text frame");
        let mut base_layout =
            crate::text::shaper::PdfTextShaper::shape_frame(text_node, &mut atlas, 0, None);
        assert!(!base_layout.glyphs.is_empty());

        // Branch 1: per-run highlight_rects
        let mut per_run_layout = base_layout.clone();
        per_run_layout.highlight_rects = Arc::new(vec![crate::text::shaper::HighlightRect {
            left: 72.0,
            top: 60.0,
            right: 140.0,
            bottom: 74.0,
            color_argb: 0x80FF_EE00,
        }]);
        let mut gs_per_run = ExtGStateRegistry::default();
        let per_run_bytes = SceneToPdfCompiler::emit_text_frame_highlights(
            &per_run_layout,
            resolved.crop_box,
            None,
            None,
            None,
            &mut gs_per_run,
        );
        let per_run_str = String::from_utf8_lossy(&per_run_bytes);
        let expected_hl_color: u32 = 0x80FF_EE00;
        assert!(per_run_str.contains(&format!(
            "/MattarHighlight << /Color {expected_hl_color} >> BDC\nq\n"
        )));
        assert!(per_run_str.contains("gs\n"));
        let (px0, py0) = visual_point_to_pdf(72.0, 60.0, resolved.crop_box, resolved.rotate_deg);
        let (px1, py1) = visual_point_to_pdf(140.0, 60.0, resolved.crop_box, resolved.rotate_deg);
        let (px2, py2) = visual_point_to_pdf(140.0, 74.0, resolved.crop_box, resolved.rotate_deg);
        let (px3, py3) = visual_point_to_pdf(72.0, 74.0, resolved.crop_box, resolved.rotate_deg);
        assert!(per_run_str.contains(&format!(
            "{px0:.3} {py0:.3} m {px1:.3} {py1:.3} l {px2:.3} {py2:.3} l {px3:.3} {py3:.3} l h f\n"
        )));
        assert!(per_run_str.ends_with("Q\nEMC\n"));

        // Branch 2: fallback line-band highlight_color_argb when highlight_rects is empty
        base_layout.highlight_rects = Arc::new(Vec::new());
        let mut gs_fallback = ExtGStateRegistry::default();
        let fallback_color: u32 = 0xFFFF_FF00;
        let fallback_bytes = SceneToPdfCompiler::emit_text_frame_highlights(
            &base_layout,
            resolved.crop_box,
            Some(fallback_color),
            None,
            None,
            &mut gs_fallback,
        );
        let fallback_str = String::from_utf8_lossy(&fallback_bytes);
        assert!(fallback_str.contains(&format!(
            "/MattarHighlight << /Color {fallback_color} >> BDC\nq\n"
        )));
        assert!(!fallback_str.contains("gs\n"));
        let mut band = base_layout.glyphs[0].bounds_pt;
        for g in base_layout.glyphs.iter() {
            band.left = band.left.min(g.bounds_pt.left);
            band.top = band.top.min(g.bounds_pt.top);
            band.right = band.right.max(g.bounds_pt.right);
            band.bottom = band.bottom.max(g.bounds_pt.bottom);
        }
        let (x0, y0) = visual_point_to_pdf(
            band.left - 1.5,
            band.top - 0.5,
            resolved.crop_box,
            resolved.rotate_deg,
        );
        let (x1, y1) = visual_point_to_pdf(
            band.right + 1.5,
            band.top - 0.5,
            resolved.crop_box,
            resolved.rotate_deg,
        );
        let (x2, y2) = visual_point_to_pdf(
            band.right + 1.5,
            band.bottom + 1.0,
            resolved.crop_box,
            resolved.rotate_deg,
        );
        let (x3, y3) = visual_point_to_pdf(
            band.left - 1.5,
            band.bottom + 1.0,
            resolved.crop_box,
            resolved.rotate_deg,
        );
        assert!(fallback_str.contains(&format!(
            "{x0:.3} {y0:.3} m {x1:.3} {y1:.3} l {x2:.3} {y2:.3} l {x3:.3} {y3:.3} l h f\n"
        )));
        assert!(fallback_str.ends_with("Q\nEMC\n"));
    }

    #[test]
    fn shared_subset_font_pool_splits_conflicting_cid_widths_into_separate_fonts() {
        use crate::text::std14::{BundledFont, Std14Font};

        let mut pool = SharedSubsetFontPool::default();
        let font_a = SubsetFont {
            source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::Helvetica)),
            metadata: None,
            widths: BTreeMap::from([(0x0041u16, 667.0f32), (0x0042u16, 667.0f32)]),
        };
        let font_b_compat = SubsetFont {
            source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::Helvetica)),
            metadata: None,
            widths: BTreeMap::from([(0x0042u16, 667.0f32), (0x0043u16, 722.0f32)]),
        };
        let font_c_conflict = SubsetFont {
            source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::Helvetica)),
            metadata: None,
            widths: BTreeMap::from([(0x0041u16, 800.0f32)]),
        };

        pool.register_font(SubsetFont {
            source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::Helvetica)),
            metadata: None,
            widths: font_a.widths.clone(),
        });
        pool.register_font(SubsetFont {
            source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::Helvetica)),
            metadata: None,
            widths: font_b_compat.widths.clone(),
        });
        pool.register_font(SubsetFont {
            source: SubsetFontSource::Bundled(BundledFont::Std14(Std14Font::Helvetica)),
            metadata: None,
            widths: font_c_conflict.widths.clone(),
        });

        let mut next = 10u32;
        let mut out = Vec::new();
        let mut offsets = Vec::new();
        pool.emit_all(
            StreamCompression::None,
            &mut next,
            &mut out,
            |num, off| offsets.push((num, off)),
            None,
        )
        .expect("emit_all");

        // Two buckets emitted (6 objects each = 12 objects total):
        // bucket 0 merges font_a + font_b_compat, bucket 1 holds conflicting font_c_conflict.
        assert_eq!(next, 22);
        assert_eq!(offsets.len(), 12);

        let obj_a = pool.lookup_emitted_obj(&font_a).expect("lookup font_a");
        let obj_b = pool
            .lookup_emitted_obj(&font_b_compat)
            .expect("lookup font_b_compat");
        let obj_c = pool
            .lookup_emitted_obj(&font_c_conflict)
            .expect("lookup font_c_conflict");
        assert_eq!(obj_a, obj_b, "compatible fonts must share one Type0 object");
        assert_ne!(
            obj_a, obj_c,
            "conflicting /W width for same CID must emit a separate subset font"
        );
    }

    #[test]
    fn layer_preview_reuses_template_cache_and_emits_empty_overlay_resources() {
        let content = b"BT /F1 12 Tf 72 720 Td (Hello Overlay) Tj ET\n";
        let pdf = crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] \
                  /Resources << /Font << /F1 5 0 R >> /XObject << /Im1 6 0 R >> >> \
                  /Contents 4 0 R /Annots [7 0 R] >>"
                    .to_vec(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", content)),
            (
                5,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
            ),
            (
                6,
                crate::test_pdf_builder::stream_obj(
                    "/Type /XObject /Subtype /Image /Width 1 /Height 1 /ColorSpace /DeviceGray /BitsPerComponent 8",
                    &[0xFF; 64],
                ),
            ),
            (
                7,
                b"<< /Type /Annot /Subtype /Highlight /Rect [70 712 180 735] /QuadPoints [70 735 180 735 70 712 180 712] >>"
                    .to_vec(),
            ),
        ]);

        let reader = Arc::new(PdfDocumentReader::parse(&pdf).expect("parse pdf"));
        let source: Arc<dyn crate::ByteSource> = Arc::new(pdf.clone());
        let resolved = reader.page(&pdf, 0).expect("page 0");
        let mut atlas = crate::text::font::FontAtlas::new(None);
        let mut scene = crate::pdf::parser::PageSceneParser::parse_page_with_source_and_content(
            &reader, &source, resolved, content, &mut atlas,
        )
        .expect("parse page");
        let text_id = scene
            .root
            .children
            .iter()
            .find_map(|c| match c.as_ref() {
                SceneNode::TextFrame(tf) => Some(tf.id.clone()),
                _ => None,
            })
            .expect("find text frame");
        scene.promoted_node_ids.insert(text_id);

        let mut template_cache = HashMap::new();
        let first = SceneToPdfCompiler::build_layer_preview_pdfs_with_raw_and_cache(
            &reader,
            &pdf,
            &scene,
            content,
            Some(&mut template_cache),
        )
        .expect("first layer preview");
        assert!(
            template_cache.contains_key(&0),
            "layer preview must populate preview_template_cache for page 0"
        );
        let ptr_before = Arc::as_ptr(template_cache.get(&0).unwrap());

        let second = SceneToPdfCompiler::build_layer_preview_pdfs_with_raw_and_cache(
            &reader,
            &pdf,
            &scene,
            content,
            Some(&mut template_cache),
        )
        .expect("second layer preview");
        let ptr_after = Arc::as_ptr(template_cache.get(&0).unwrap());
        assert_eq!(
            ptr_before, ptr_after,
            "second layer preview call must reuse the cached PreviewPageTemplate"
        );
        assert_eq!(first.underlay_pdf, second.underlay_pdf);

        let overlay = first
            .overlay_pdf
            .expect("overlapping highlight must emit overlay pdf");
        let overlay_reader = PdfDocumentReader::parse(&overlay).expect("parse overlay");
        let overlay_page = overlay_reader
            .page(overlay_reader.pdf_slice(&overlay), 0)
            .expect("overlay page 0");
        assert!(
            overlay_page.resources.is_empty(),
            "empty RawStream overlay PDF must emit an empty /Resources dictionary, got {:?}",
            overlay_page.resources
        );
    }

    #[test]
    fn requires_full_incremental_preview_gates_on_page_widgets_and_xfa() {
        let page_content = b"BT /F1 12 Tf 72 720 Td (Form doc) Tj ET\n";

        // 1. Non-XFA AcroForm PDF with a Widget on page 0 and NO Widget on page 1.
        let non_xfa_pdf = crate::test_pdf_builder::build_pdf(vec![
            (
                1,
                b"<< /Type /Catalog /Pages 2 0 R /AcroForm 8 0 R >>".to_vec(),
            ),
            (
                2,
                b"<< /Type /Pages /Kids [3 0 R 6 0 R] /Count 2 >>".to_vec(),
            ),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] \
                  /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R /Annots [7 0 R] >>"
                    .to_vec(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", page_content)),
            (
                5,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
            ),
            (
                6,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] \
                  /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R /Annots [9 0 R] >>"
                    .to_vec(),
            ),
            (
                7,
                b"<< /Type /Annot /Subtype /Widget /FT /Tx /T (Name) /Rect [72 680 220 700] >>"
                    .to_vec(),
            ),
            (8, b"<< /Fields [7 0 R] >>".to_vec()),
            (
                9,
                b"<< /Type /Annot /Subtype /Highlight /Rect [72 710 150 726] >>".to_vec(),
            ),
        ]);
        let reader = PdfDocumentReader::parse(&non_xfa_pdf).expect("parse non-xfa");
        let slice = reader.pdf_slice(&non_xfa_pdf);
        let p0 = reader.page(slice, 0).expect("page 0");
        let p1 = reader.page(slice, 1).expect("page 1");
        assert!(
            requires_full_incremental_preview(&reader, slice, p0),
            "page with /Subtype /Widget must require full incremental preview"
        );
        assert!(
            !requires_full_incremental_preview(&reader, slice, p1),
            "non-XFA AcroForm page without /Widget annotations must use fast single-page preview"
        );

        // 2. XFA AcroForm PDF: even a page without widgets must require full incremental preview.
        let xfa_pdf = crate::test_pdf_builder::build_pdf(vec![
            (
                1,
                b"<< /Type /Catalog /Pages 2 0 R /AcroForm 6 0 R >>".to_vec(),
            ),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] \
                  /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>"
                    .to_vec(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", page_content)),
            (
                5,
                b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec(),
            ),
            (6, b"<< /Fields [] /XFA 7 0 R >>".to_vec()),
            (7, crate::test_pdf_builder::stream_obj("", b"<xdp:xdp/>")),
        ]);
        let xfa_reader = PdfDocumentReader::parse(&xfa_pdf).expect("parse xfa");
        let xfa_slice = xfa_reader.pdf_slice(&xfa_pdf);
        let xfa_p0 = xfa_reader.page(xfa_slice, 0).expect("xfa page 0");
        assert!(
            requires_full_incremental_preview(&xfa_reader, xfa_slice, xfa_p0),
            "XFA AcroForm PDF must always require full incremental preview"
        );
    }
}
