use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::Arc;
use thiserror::Error;

use crate::display_list::encode_display_list;
use crate::pdf::compiler::{
    CompiledSaveOutput, LayerPreviewPdfs, PageContentCache, PreviewTemplateCache,
    SaveCompileOptions, SceneToPdfCompiler,
};
use crate::pdf::cos::{CosValue, PdfDocumentReader};
use crate::pdf::parser::PageSceneParser;
use crate::scene::{
    DirtyMask, GroupNode, InlineStylePatch, PageScene, PdfMatrix, PdfRect, SceneHistory, SceneNode,
    StyledTextRun, TextAlignment, TextFrameNode, TextStateSnapshot, visual_point_to_pdf,
};
use crate::text::font::FontAtlas;
use crate::text::shaper::{OriginalTokenTrm, PdfTextShaper, ShapedTextLayout};
use crate::text::subset_font::SubsetFontCache;

#[derive(Debug, Error)]
pub enum PdfError {
    #[error("Invalid PDF structure: {0}")]
    InvalidPdf(String),
    #[error("Page index {0} out of bounds")]
    PageOutOfBounds(usize),
    #[error("Node not found: {0}")]
    NodeNotFound(String),
    #[error("Read-only complex script content: {0}")]
    ReadOnlyScript(String),
    #[error("{0}")]
    Unsupported(String),
    #[error("Layout collision: {0}")]
    LayoutCollision(String),
    #[error("I/O error: {0}")]
    Io(String),
}

pub type PdfResult<T> = Result<T, PdfError>;

/// Platform-agnostic byte source (backed by `mmap` on mobile/desktop, owned `Arc<[u8]>` or `Vec<u8>` in memory).
pub trait ByteSource: Send + Sync {
    fn len(&self) -> usize;
    fn is_empty(&self) -> bool {
        self.len() == 0
    }
    fn as_slice(&self) -> &[u8];
}

impl ByteSource for Vec<u8> {
    fn len(&self) -> usize {
        Vec::len(self)
    }

    fn as_slice(&self) -> &[u8] {
        self.as_slice()
    }
}

impl ByteSource for Arc<[u8]> {
    fn len(&self) -> usize {
        <[u8]>::len(self)
    }

    fn as_slice(&self) -> &[u8] {
        self
    }
}

/// Platform-injected fallback font resolver (Android SystemFonts, iOS CoreText, DirectWrite, WASM fetch).
pub trait SystemFontProvider: Send + Sync {
    fn resolve_fallback_ttf(
        &self,
        family: &str,
        bold: bool,
        italic: bool,
        ch: char,
    ) -> Option<Arc<[u8]>>;
}

/// Save serialization strategy.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SaveMode {
    /// Append modified objects incrementally to preserve existing digital signatures.
    Incremental,
    /// Full rewrite with unreferenced font/XObject resource garbage collection.
    FullOptimize,
}

/// Extracted text node metadata exposed directly to host UI layers so hit-testing and
/// block overlays share the exact same Rust `node_id`s (single source of truth).
#[derive(Debug, Clone)]
pub struct TextNodeSummary {
    pub id: String,
    pub page_index: usize,
    pub text: String,
    pub left_pt: f32,
    pub top_pt: f32,
    pub right_pt: f32,
    pub bottom_pt: f32,
    pub page_width_pt: f32,
    pub page_height_pt: f32,
    pub font_key: String,
    /// User-facing font family (subset prefix stripped) for editing chrome display.
    pub font_family: String,
    pub font_size_pt: f32,
    pub color_argb: u32,
    pub is_bold: bool,
    pub is_italic: bool,
    pub is_underline: bool,
    pub is_strikethrough: bool,
    pub highlight_color_argb: Option<u32>,
    pub char_spacing_pt: f32,
    pub leading_pt: f32,
}

/// Combined summary and detail metadata for a single `TextFrameNode`, built in one scene traversal.
#[derive(Debug, Clone)]
pub struct TextBlockRecord {
    pub summary: TextNodeSummary,
    pub detail: TextNodeDetail,
}

/// Extracted vector path node metadata exposed to host UI layers for selection,
/// drag-to-move, recolor, and deletion via native `mattar-core`.
#[derive(Debug, Clone)]
pub struct VectorNodeSummary {
    pub id: String,
    pub page_index: usize,
    pub left_pt: f32,
    pub top_pt: f32,
    pub right_pt: f32,
    pub bottom_pt: f32,
    pub fill_color_argb: Option<u32>,
    pub stroke_color_argb: Option<u32>,
    pub stroke_width_pt: f32,
}

/// Parameters for inserting a brand-new standalone text box onto a page.
#[derive(Debug, Clone)]
pub struct AddTextRequest {
    pub page_index: usize,
    pub text: String,
    pub x_pt: f32,
    pub y_pt: f32,
    pub width_pt: f32,
    pub font_family: String,
    pub font_size_pt: f32,
    pub color_argb: u32,
    pub alignment: TextAlignment,
    pub bold: bool,
    pub italic: bool,
    pub underline: bool,
    pub strikethrough: bool,
    pub highlight_color_argb: Option<u32>,
    pub letter_spacing_pt: f32,
    pub line_spacing_scale: f32,
    pub timestamp_ms: u64,
}

/// Result of inserting a new text frame, carrying both its assigned `node_id` and `MutationFrame`.
#[derive(Debug, Clone)]
pub struct AddedTextResult {
    pub node_id: String,
    pub frame: MutationFrame,
}

/// Visual geometry for a single line inside a multi-line `TextFrameNode`.
#[derive(Debug, Clone)]
pub struct TextLineSummary {
    pub line_index: u32,
    pub text: String,
    pub left_pt: f32,
    pub top_pt: f32,
    pub right_pt: f32,
    pub bottom_pt: f32,
    pub baseline_pt: f32,
    /// Visual bounding box (CropBox- and `/Rotate`-aware, Y-down page points) for each Unicode
    /// scalar in `text`, or empty when original glyph token geometry is unavailable.
    pub char_bounds: Vec<PdfRect>,
}

/// Ordered per-run character range (Unicode scalar offsets) and style attributes inside a `TextFrameNode`.
#[derive(Debug, Clone, PartialEq)]
pub struct TextRunSummary {
    pub start_char: u32,
    pub end_char: u32,
    pub font_key: String,
    pub font_family: String,
    pub font_size_pt: f32,
    pub color_argb: u32,
    pub is_bold: bool,
    pub is_italic: bool,
    pub is_underline: bool,
    pub is_strikethrough: bool,
    pub highlight_color_argb: Option<u32>,
    pub char_spacing_pt: f32,
}

/// Reconstructed paragraph and column box metadata for a `TextFrameNode`.
#[derive(Debug, Clone)]
pub struct TextNodeDetail {
    pub id: String,
    pub page_index: usize,
    /// `0 = Left`, `1 = Center`, `2 = Right`, `3 = Justify`.
    pub alignment: u8,
    pub wrap_width_pt: f32,
    pub leading_pt: f32,
    pub line_count: u32,
    pub mcid: Option<i32>,
    pub structure_tag: Option<String>,
    pub column_left_pt: f32,
    pub column_right_pt: f32,
    pub rotation_deg: f32,
    pub is_read_only: bool,
    pub read_only_reason: Option<String>,
    pub lines: Vec<TextLineSummary>,
    pub highlight_color_argb: Option<u32>,
    pub is_underline: bool,
    pub is_strikethrough: bool,
    pub char_spacing_pt: f32,
    pub runs: Vec<TextRunSummary>,
}

/// Result returned to Android/iOS/Desktop/WASM hosts after any live scene mutation.
#[derive(Debug, Clone)]
pub struct MutationFrame {
    pub revision: u64,
    pub page_index: usize,
    pub dirty_mask: u32,
    /// Flat little-endian "MTRD" binary buffer for Canvas rendering.
    pub display_list_bytes: Vec<u8>,
    pub can_undo: bool,
    pub can_redo: bool,
    pub needs_static_rebake: bool,
}

/// Revision-keyed compiled PDF payload for rendering a live edited page through PDFium.
/// `page_index` is `0` when compiled as a compact 1-page PDF or the document's `page_index`
/// when catalog-level rendering dependencies require the full incremental revision.
#[derive(Debug, Clone)]
pub struct CompiledPagePreview {
    pub revision: u64,
    pub page_index: usize,
    pub pdf_bytes: Vec<u8>,
}

/// Default maximum number of clean (unpinned) `PageScene`s retained per `PdfSession`.
const DEFAULT_CLEAN_SCENE_CACHE_CAPACITY: usize = 8;

/// Dirty-aware bounded tick-based LRU cache for retained `PageScene` graphs.
///
/// Pages with unsaved mutations (`has_effective_mutations()`), active live-editing promotions
/// (`!promoted_node_ids.is_empty()`), or active `SceneHistory` undo/redo references are pinned
/// and never evicted.
struct PageSceneCache {
    max_clean_entries: usize,
    tick: u64,
    entries: HashMap<usize, (u64, Arc<PageScene>)>,
}

impl PageSceneCache {
    fn new(max_clean_entries: usize) -> Self {
        Self {
            max_clean_entries,
            tick: 0,
            entries: HashMap::new(),
        }
    }

    fn is_pinned(page_index: usize, scene: &PageScene, history: &SceneHistory) -> bool {
        scene.has_effective_mutations()
            || !scene.promoted_node_ids.is_empty()
            || history.references_page(page_index)
    }

    fn get_cloned_and_touch(&mut self, page_index: usize) -> Option<Arc<PageScene>> {
        if let Some((last_used, scene)) = self.entries.get_mut(&page_index) {
            self.tick = self.tick.wrapping_add(1);
            *last_used = self.tick;
            Some(Arc::clone(scene))
        } else {
            None
        }
    }

    fn peek(&self, page_index: usize) -> Option<&Arc<PageScene>> {
        self.entries.get(&page_index).map(|(_, scene)| scene)
    }

    fn insert(
        &mut self,
        page_index: usize,
        scene: Arc<PageScene>,
        history: &SceneHistory,
    ) -> Vec<Arc<PageScene>> {
        self.tick = self.tick.wrapping_add(1);
        self.entries.insert(page_index, (self.tick, scene));
        self.evict_excess_clean(history)
    }

    fn evict_excess_clean(&mut self, history: &SceneHistory) -> Vec<Arc<PageScene>> {
        let mut evicted = Vec::new();
        loop {
            let mut clean_count = 0usize;
            let mut lru_clean: Option<(usize, u64)> = None;
            for (&page_idx, (last_used, scene)) in &self.entries {
                if !Self::is_pinned(page_idx, scene, history) {
                    clean_count += 1;
                    if lru_clean.is_none_or(|(_, min_tick)| *last_used < min_tick) {
                        lru_clean = Some((page_idx, *last_used));
                    }
                }
            }
            if clean_count <= self.max_clean_entries {
                break;
            }
            let Some((evict_page, _)) = lru_clean else {
                break;
            };
            if let Some((_, scene)) = self.entries.remove(&evict_page) {
                evicted.push(scene);
            }
        }
        evicted
    }

    fn fork_pinned(&self) -> Self {
        let mut forked = Self::new(self.max_clean_entries);
        for (&page_idx, &(last_used, ref scene)) in &self.entries {
            if scene.has_effective_mutations() || !scene.promoted_node_ids.is_empty() {
                forked
                    .entries
                    .insert(page_idx, (last_used, Arc::clone(scene)));
                if last_used > forked.tick {
                    forked.tick = last_used;
                }
            }
        }
        forked
    }

    fn values(&self) -> impl Iterator<Item = &Arc<PageScene>> {
        self.entries.values().map(|(_, scene)| scene)
    }

    fn iter(&self) -> impl Iterator<Item = (&usize, &Arc<PageScene>)> {
        self.entries.iter().map(|(idx, (_, scene))| (idx, scene))
    }

    fn to_scene_map(&self) -> HashMap<usize, Arc<PageScene>> {
        self.entries
            .iter()
            .map(|(&idx, (_, scene))| (idx, Arc::clone(scene)))
            .collect()
    }

    #[cfg(test)]
    fn len(&self) -> usize {
        self.entries.len()
    }

    #[cfg(test)]
    fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    #[cfg(test)]
    fn contains_key(&self, page_index: &usize) -> bool {
        self.entries.contains_key(page_index)
    }
}

#[cfg(test)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct SessionCacheStats {
    pub(crate) scene_entries: usize,
    pub(crate) layout_entries: usize,
    pub(crate) page_content_entries: usize,
    pub(crate) page_content_bytes: usize,
    pub(crate) preview_template_entries: usize,
    pub(crate) preview_template_bytes: usize,
}

fn collect_group_text_node_ids(group: &GroupNode, out: &mut Vec<String>) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) => out.push(tf.id.clone()),
            SceneNode::Group(sub) => collect_group_text_node_ids(sub, out),
            _ => {}
        }
    }
}

/// Portable editing session owning the PDF reader, retained per-page scene graphs,
/// font atlas, delta-synced outline tracker, and persistent O(1) undo/redo history.
pub struct PdfSession {
    source: Arc<dyn ByteSource>,
    reader: Arc<PdfDocumentReader>,
    scenes: PageSceneCache,
    layouts: HashMap<String, Arc<ShapedTextLayout>>,
    history: SceneHistory,
    font_atlas: FontAtlas,
    synced_outlines: HashSet<u32>,
    page_content_cache: PageContentCache,
    subset_font_cache: SubsetFontCache,
    preview_template_cache: PreviewTemplateCache,
    revision: u64,
}

enum TextFinalizationMode {
    Shaped {
        selection_range: Option<(usize, usize)>,
    },
    Geometric,
}

enum HistoryDirection {
    Undo,
    Redo,
}

struct TextMutationCommit {
    page_index: usize,
    history_key: String,
    before_scene: Arc<PageScene>,
    next_scene: PageScene,
    dirty_mask: u32,
    was_promoted: bool,
    timestamp_ms: u64,
}

struct EditableTextMutation<'a> {
    page_index: usize,
    node_id: &'a str,
    history_suffix: &'a str,
    dirty_mask: u32,
    mode: TextFinalizationMode,
    timestamp_ms: u64,
}

struct AppearanceSceneCommit<'a> {
    page_index: usize,
    node_id: &'a str,
    history_suffix: &'a str,
    before_scene: Arc<PageScene>,
    next_scene: PageScene,
    evict_layout: bool,
    timestamp_ms: u64,
}

impl PdfSession {
    pub fn open(
        source: Arc<dyn ByteSource>,
        font_provider: Option<Arc<dyn SystemFontProvider>>,
    ) -> PdfResult<Self> {
        let reader = Arc::new(PdfDocumentReader::parse(source.as_slice())?);
        Ok(Self {
            source,
            reader,
            scenes: PageSceneCache::new(DEFAULT_CLEAN_SCENE_CACHE_CAPACITY),
            layouts: HashMap::new(),
            history: SceneHistory::new(64, 900),
            font_atlas: FontAtlas::new(font_provider),
            synced_outlines: HashSet::new(),
            page_content_cache: PageContentCache::new(),
            subset_font_cache: SubsetFontCache::new(),
            preview_template_cache: PreviewTemplateCache::new(),
            revision: 1,
        })
    }

    /// Create an independent draft at the current revision without reading the file again.
    ///
    /// Clones only pinned dirty/promoted scenes (and their associated text layouts) and starts
    /// `page_content_cache` and `preview_template_cache` empty so clean pages do not duplicate
    /// native heap caches across drafts.
    pub fn fork_for_edit(&self) -> Self {
        let forked_scenes = self.scenes.fork_pinned();
        let mut retained_node_ids = HashSet::new();
        for scene in forked_scenes.values() {
            let mut ids = Vec::new();
            collect_group_text_node_ids(&scene.root, &mut ids);
            retained_node_ids.extend(ids);
        }
        let forked_layouts = self
            .layouts
            .iter()
            .filter(|(node_id, _)| retained_node_ids.contains(node_id.as_str()))
            .map(|(node_id, layout)| (node_id.clone(), Arc::clone(layout)))
            .collect();
        Self {
            source: Arc::clone(&self.source),
            reader: Arc::clone(&self.reader),
            scenes: forked_scenes,
            layouts: forked_layouts,
            history: SceneHistory::new(64, 900),
            font_atlas: self.font_atlas.fork_for_edit(),
            synced_outlines: HashSet::new(),
            page_content_cache: PageContentCache::new(),
            subset_font_cache: self.subset_font_cache.clone(),
            preview_template_cache: PreviewTemplateCache::new(),
            revision: self.revision,
        }
    }

    pub fn page_count(&self) -> usize {
        self.reader.page_count()
    }

    #[cfg(test)]
    pub(crate) fn reader(&self) -> &Arc<PdfDocumentReader> {
        &self.reader
    }

    #[cfg(test)]
    pub(crate) fn font_atlas(&self) -> &FontAtlas {
        &self.font_atlas
    }

    #[cfg(test)]
    pub(crate) fn cache_entry_stats(&self) -> SessionCacheStats {
        SessionCacheStats {
            scene_entries: self.scenes.len(),
            layout_entries: self.layouts.len(),
            page_content_entries: self.page_content_cache.len(),
            page_content_bytes: self.page_content_cache.total_bytes(),
            preview_template_entries: self.preview_template_cache.len(),
            preview_template_bytes: self.preview_template_cache.total_bytes(),
        }
    }

    fn insert_scene(&mut self, page_index: usize, scene: Arc<PageScene>) {
        let evicted = self.scenes.insert(page_index, scene, &self.history);
        if !evicted.is_empty() && !self.layouts.is_empty() {
            let mut node_ids = Vec::new();
            for evicted_scene in evicted {
                node_ids.clear();
                collect_group_text_node_ids(&evicted_scene.root, &mut node_ids);
                for node_id in &node_ids {
                    self.layouts.remove(node_id);
                }
            }
        }
    }

    fn with_page_scene_readonly<T>(
        &mut self,
        page_index: usize,
        f: impl FnOnce(&PageScene, &FontAtlas) -> T,
    ) -> PdfResult<T> {
        if let Some(scene) = self.scenes.peek(page_index) {
            return Ok(f(scene, &self.font_atlas));
        }
        let pdf_slice = self.reader.pdf_slice(self.source.as_slice());
        let resolved_page = self.reader.page(pdf_slice, page_index)?.clone();
        let owned_content;
        let raw_content: &[u8] = if let Some(cached) = self.page_content_cache.peek(page_index) {
            cached
        } else {
            owned_content = self
                .reader
                .read_page_content_bytes(pdf_slice, &resolved_page)?;
            &owned_content
        };
        let transient_scene = PageSceneParser::parse_page_with_source_and_content(
            &self.reader,
            &self.source,
            &resolved_page,
            raw_content,
            &mut self.font_atlas,
        )?;
        Ok(f(&transient_scene, &self.font_atlas))
    }

    /// Lazily parses and caches the retained Z-ordered `PageScene` for a single page.
    pub fn ensure_page_scene(&mut self, page_index: usize) -> PdfResult<Arc<PageScene>> {
        if let Some(existing) = self.scenes.get_cloned_and_touch(page_index) {
            return Ok(existing);
        }
        let pdf_slice = self.reader.pdf_slice(self.source.as_slice());
        let resolved_page = self.reader.page(pdf_slice, page_index)?.clone();
        let raw_content = if let Some(cached) = self.page_content_cache.get(page_index) {
            cached
        } else {
            let decoded: Arc<[u8]> = Arc::from(
                self.reader
                    .read_page_content_bytes(pdf_slice, &resolved_page)?,
            );
            self.page_content_cache
                .insert(page_index, Arc::clone(&decoded));
            decoded
        };
        let parsed = Arc::new(PageSceneParser::parse_page_with_source_and_content(
            &self.reader,
            &self.source,
            &resolved_page,
            &raw_content,
            &mut self.font_atlas,
        )?);
        self.insert_scene(page_index, Arc::clone(&parsed));
        Ok(parsed)
    }

    /// Lists all `TextFrameNode`s on `page_index` with exact coordinates and styles.
    ///
    /// Reuses an already-cached `PageScene` when present so unsaved edits remain visible;
    /// otherwise parses transiently without pinning the page in `PdfSession` caches.
    pub fn list_text_nodes(&mut self, page_index: usize) -> PdfResult<Vec<TextNodeSummary>> {
        self.with_page_scene_readonly(page_index, |scene, font_atlas| {
            let mut out = Vec::new();
            collect_text_summaries(
                &scene.root,
                scene.width_pt,
                scene.height_pt,
                font_atlas,
                &mut out,
            );
            out
        })
    }

    /// Lists `TextNodeSummary` items on `page_index` ordered by Tagged PDF structure tree
    /// (when present) and visual reading order (`top`, then `left`).
    pub fn list_text_nodes_reading_order(
        &mut self,
        page_index: usize,
    ) -> PdfResult<Vec<TextNodeSummary>> {
        self.with_page_scene_readonly(page_index, |scene, font_atlas| {
            let frames = reading_order_text_frames(&scene.root);
            frames
                .into_iter()
                .filter(|tf| !tf.is_invisible())
                .map(|tf| summarize_text_frame(tf, scene.width_pt, scene.height_pt, font_atlas))
                .collect()
        })
    }

    /// Extracts full plain text for `page_index` in Tagged PDF / visual reading order.
    ///
    /// Reuses an already-cached `PageScene` when present so unsaved edits are reflected;
    /// otherwise parses transiently without retaining the `PageScene` or decompressed content
    /// stream in `PdfSession` caches.
    pub fn extract_page_text(&mut self, page_index: usize) -> PdfResult<String> {
        self.with_page_scene_readonly(page_index, |scene, _| extract_scene_plain_text(scene))
    }

    /// Extracts reading-order plain text for every page of the open document.
    pub fn extract_all_text(&mut self) -> PdfResult<Vec<String>> {
        let total = self.page_count();
        let mut pages = Vec::with_capacity(total);
        for p in 0..total {
            pages.push(self.extract_page_text(p)?);
        }
        Ok(pages)
    }

    /// Lists reconstructed paragraph/column box metadata for every text node on `page_index`.
    pub fn list_text_node_details(&mut self, page_index: usize) -> PdfResult<Vec<TextNodeDetail>> {
        self.with_page_scene_readonly(page_index, |scene, font_atlas| {
            let mut out = Vec::new();
            collect_text_details(&scene.root, font_atlas, &mut out);
            out
        })
    }

    /// Lists combined summary + detail records for every visible `TextFrameNode` on `page_index`
    /// in a single scene traversal.
    pub fn list_text_blocks(
        &mut self,
        page_index: usize,
        reading_order: bool,
    ) -> PdfResult<Vec<TextBlockRecord>> {
        self.with_page_scene_readonly(page_index, |scene, font_atlas| {
            if reading_order {
                let frames = reading_order_text_frames(&scene.root);
                frames
                    .into_iter()
                    .filter(|tf| !tf.is_invisible())
                    .map(|tf| TextBlockRecord {
                        summary: summarize_text_frame(
                            tf,
                            scene.width_pt,
                            scene.height_pt,
                            font_atlas,
                        ),
                        detail: detail_text_frame(tf, font_atlas),
                    })
                    .collect()
            } else {
                let mut out = Vec::new();
                collect_text_blocks(
                    &scene.root,
                    scene.width_pt,
                    scene.height_pt,
                    font_atlas,
                    &mut out,
                );
                out
            }
        })
    }

    /// Extracts combined summary + detail records for every visible `TextFrameNode` across all
    /// pages of the open document in a single call.
    pub fn extract_all_text_blocks(
        &mut self,
        reading_order: bool,
    ) -> PdfResult<Vec<TextBlockRecord>> {
        let total = self.page_count();
        let mut out = Vec::new();
        for p in 0..total {
            out.extend(self.list_text_blocks(p, reading_order)?);
        }
        Ok(out)
    }

    /// Lists all extracted `VectorPathNode`s on `page_index` with visual bounds and colors.
    pub fn list_vector_nodes(&mut self, page_index: usize) -> PdfResult<Vec<VectorNodeSummary>> {
        self.with_page_scene_readonly(page_index, |scene, _| {
            let mut out = Vec::new();
            collect_vector_summaries(&scene.root, page_index, &mut out);
            out
        })
    }

    /// Hit-tests `VectorPathNode`s on `page_index` in reverse Z-order, returning the top-most vector node ID.
    pub fn hit_test_vector(
        &mut self,
        page_index: usize,
        x_pt: f32,
        y_pt: f32,
    ) -> PdfResult<Option<String>> {
        let scene = self.ensure_page_scene(page_index)?;
        Ok(scene.hit_test_vector(x_pt, y_pt).map(|vp| vp.id.clone()))
    }

    fn ensure_editable_text_node(&self, page_index: usize, node_id: &str) -> PdfResult<()> {
        let scene = self
            .scenes
            .peek(page_index)
            .ok_or(PdfError::PageOutOfBounds(page_index))?;
        if let Some(tf) = scene.find_text_node(node_id) {
            if tf.is_invisible() {
                return Err(PdfError::Unsupported(
                    "Invisible text (render mode 3) is not editable".to_string(),
                ));
            }
            if let Some(script) = tf.read_only_reason() {
                return Err(PdfError::ReadOnlyScript(format!(
                    "{script} text is read-only to preserve script shaping"
                )));
            }
        }
        Ok(())
    }

    /// Promotes `node_id` into live editing mode (for `3 Tr` underlay suppression and initial
    /// MTRD display-list rendering) WITHOUT recording a net text mutation.
    pub fn promote_node(&mut self, page_index: usize, node_id: &str) -> PdfResult<MutationFrame> {
        let current_scene = self.ensure_page_scene(page_index)?;
        self.ensure_editable_text_node(page_index, node_id)?;
        let was_promoted = current_scene.promoted_node_ids.contains(node_id);
        let next_scene = Arc::new(current_scene.with_promoted_node(node_id)?);

        let text_node = next_scene
            .find_text_node(node_id)
            .ok_or_else(|| PdfError::NodeNotFound(node_id.to_string()))?;

        let shaped = Arc::new(PdfTextShaper::shape_frame(
            text_node,
            &mut self.font_atlas,
            None,
        ));

        self.insert_scene(page_index, next_scene);
        self.layouts
            .insert(node_id.to_string(), Arc::clone(&shaped));
        self.synced_outlines.clear();
        self.revision += 1;

        let bytes = encode_display_list(self.revision, &shaped, &mut self.synced_outlines);

        Ok(MutationFrame {
            revision: self.revision,
            page_index,
            dirty_mask: DirtyMask::LAYOUT,
            display_list_bytes: bytes,
            can_undo: self.history.can_undo(),
            can_redo: self.history.can_redo(),
            needs_static_rebake: !was_promoted,
        })
    }

    /// Restores a promoted `TextFrameNode` to its baseline `original_text`, `original_runs`,
    /// `style_base_runs`, and alignment while keeping the node promoted so the 1-page underlay
    /// retains `3 Tr` suppression.
    pub fn reset_text_node(
        &mut self,
        page_index: usize,
        node_id: &str,
        timestamp_ms: u64,
    ) -> PdfResult<MutationFrame> {
        self.mutate_editable_text_node(
            EditableTextMutation {
                page_index,
                node_id,
                history_suffix: "reset",
                dirty_mask: DirtyMask::GLYPHS | DirtyMask::LAYOUT,
                mode: TextFinalizationMode::Shaped {
                    selection_range: None,
                },
                timestamp_ms,
            },
            |scene| scene.with_reset_text_node(node_id),
        )
    }

    fn mutate_editable_text_node(
        &mut self,
        req: EditableTextMutation<'_>,
        transform: impl FnOnce(&PageScene) -> PdfResult<PageScene>,
    ) -> PdfResult<MutationFrame> {
        let EditableTextMutation {
            page_index,
            node_id,
            history_suffix,
            dirty_mask,
            mode,
            timestamp_ms,
        } = req;
        let current_scene = self.ensure_page_scene(page_index)?;
        self.ensure_editable_text_node(page_index, node_id)?;
        let was_promoted = current_scene.promoted_node_ids.contains(node_id);
        let next_scene = transform(&current_scene)?;
        self.finalize_text_mutation(
            node_id,
            mode,
            TextMutationCommit {
                page_index,
                history_key: format!("{node_id}:{history_suffix}"),
                before_scene: current_scene,
                next_scene,
                dirty_mask,
                was_promoted,
                timestamp_ms,
            },
        )
    }

    fn commit_appearance_scene_mutation(
        &mut self,
        commit: AppearanceSceneCommit<'_>,
    ) -> MutationFrame {
        let AppearanceSceneCommit {
            page_index,
            node_id,
            history_suffix,
            before_scene,
            next_scene,
            evict_layout,
            timestamp_ms,
        } = commit;
        let next_scene = Arc::new(next_scene);
        self.history.push(
            page_index,
            format!("{node_id}:{history_suffix}"),
            Some(node_id.to_string()),
            vec![node_id.to_string()],
            before_scene,
            Arc::clone(&next_scene),
            timestamp_ms,
        );
        self.insert_scene(page_index, next_scene);
        if evict_layout {
            self.layouts.remove(node_id);
        }
        self.revision += 1;

        MutationFrame {
            revision: self.revision,
            page_index,
            dirty_mask: DirtyMask::APPEARANCE,
            display_list_bytes: Vec::new(),
            can_undo: self.history.can_undo(),
            can_redo: self.history.can_redo(),
            needs_static_rebake: true,
        }
    }

    pub fn hit_test(
        &mut self,
        page_index: usize,
        x_pt: f32,
        y_pt: f32,
    ) -> PdfResult<Option<String>> {
        let scene = self.ensure_page_scene(page_index)?;
        Ok(scene.hit_test(x_pt, y_pt).map(|n| n.id().to_string()))
    }

    /// Builds 1-page underlay and optional transparent overlay preview PDFs.
    /// Returns `(cache_hits, cache_misses)` for session-scoped outline caching telemetry.
    pub fn cache_stats(&self) -> (u64, u64) {
        self.font_atlas.cache_stats()
    }

    pub fn build_layer_preview_pdfs(&mut self, page_index: usize) -> PdfResult<LayerPreviewPdfs> {
        let scene = self.ensure_page_scene(page_index)?;
        let raw_content = if let Some(cached) = self.page_content_cache.get(page_index) {
            cached
        } else {
            let pdf_slice = self.reader.pdf_slice(self.source.as_slice());
            let resolved = self.reader.page(pdf_slice, page_index)?;
            let decoded: Arc<[u8]> =
                Arc::from(self.reader.read_page_content_bytes(pdf_slice, resolved)?);
            self.page_content_cache
                .insert(page_index, Arc::clone(&decoded));
            decoded
        };
        SceneToPdfCompiler::build_layer_preview_pdfs_with_raw_and_cache(
            &self.reader,
            self.source.as_slice(),
            &scene,
            &raw_content,
            Some(&mut self.preview_template_cache),
        )
    }

    /// O(1) caret/selection update (`DirtyMask::SELECTION`) — never re-shapes glyphs.
    pub fn set_selection(
        &mut self,
        page_index: usize,
        node_id: &str,
        _caret_index: usize,
        selection_range: Option<(usize, usize)>,
    ) -> PdfResult<MutationFrame> {
        let layout = self
            .layouts
            .get(node_id)
            .ok_or_else(|| PdfError::NodeNotFound(node_id.to_string()))?;
        let updated = Arc::new(layout.with_selection(selection_range));
        self.layouts
            .insert(node_id.to_string(), Arc::clone(&updated));
        self.revision += 1;

        let bytes = encode_display_list(self.revision, &updated, &mut self.synced_outlines);
        Ok(MutationFrame {
            revision: self.revision,
            page_index,
            dirty_mask: DirtyMask::SELECTION,
            display_list_bytes: bytes,
            can_undo: self.history.can_undo(),
            can_redo: self.history.can_redo(),
            needs_static_rebake: false,
        })
    }

    fn finalize_text_mutation(
        &mut self,
        node_id: &str,
        mode: TextFinalizationMode,
        commit: TextMutationCommit,
    ) -> PdfResult<MutationFrame> {
        let TextMutationCommit {
            page_index,
            history_key,
            before_scene,
            mut next_scene,
            dirty_mask,
            was_promoted,
            timestamp_ms,
        } = commit;
        let selection_range = match mode {
            TextFinalizationMode::Shaped { selection_range } => selection_range,
            TextFinalizationMode::Geometric => None,
        };
        let shaped = {
            let text_node = next_scene
                .find_text_node(node_id)
                .ok_or_else(|| PdfError::NodeNotFound(node_id.to_string()))?;
            Arc::new(PdfTextShaper::shape_frame(
                text_node,
                &mut self.font_atlas,
                selection_range,
            ))
        };
        if matches!(mode, TextFinalizationMode::Shaped { .. }) && shaped.has_unsupported_glyphs() {
            return Err(PdfError::Unsupported(
                "The selected font and its fallback cannot represent this text".into(),
            ));
        }

        let text_node = next_scene
            .find_text_node(node_id)
            .ok_or_else(|| PdfError::NodeNotFound(node_id.to_string()))?;
        let mut visual_bounds = shaped.visual_bounds_pt(text_node.bounds_pt);
        let is_new_node = text_node.original_text.is_empty();

        // Honor explicit leading as the minimum line-box height. A styled single line (or a
        // short leading line) must grow its layout box downward so a deliberate leading change
        // can gate sibling reflow and obstacle collisions. Multi-line paragraphs already span
        // multiple leading steps, so this is a no-op there. Nodes whose leading was not
        // explicitly set (`leading_dirty == false`, e.g. inherited PDF text leading) are left
        // untouched so existing layout/collision invariants are not disturbed.
        if text_node.leading_dirty && text_node.leading_pt > 0.0 {
            visual_bounds.bottom = visual_bounds
                .bottom
                .max(visual_bounds.top + text_node.leading_pt);
        }

        let (obstructed_reason, out_dirty_mask, needs_static_rebake) = match mode {
            TextFinalizationMode::Shaped { .. } => {
                let flow_outcome = crate::text::flow::apply_collision_gated_paragraph_flow_checked(
                    &next_scene,
                    node_id,
                    visual_bounds,
                );
                // A brand-new floating text box (original_text.is_empty()) must not be inserted into
                // overlapping content: reject with LayoutCollision before any scene mutation, undo
                // history push, or revision bump. Existing edited nodes keep the non-fatal obstruction
                // marking below (DirtyMask::COLLISION + compile_save gating).
                if is_new_node && let Some(reason) = flow_outcome.obstructed_reason.clone() {
                    return Err(PdfError::LayoutCollision(reason));
                }
                next_scene = flow_outcome.scene;
                let out_dirty_mask = if flow_outcome.obstructed_reason.is_some() {
                    dirty_mask | DirtyMask::COLLISION
                } else {
                    dirty_mask
                };
                (
                    flow_outcome.obstructed_reason,
                    out_dirty_mask,
                    !was_promoted || flow_outcome.flow_changed,
                )
            }
            TextFinalizationMode::Geometric => (None, dirty_mask, !was_promoted),
        };

        next_scene = next_scene.with_updated_node_bounds_and_obstruction(
            node_id,
            visual_bounds,
            obstructed_reason,
        );
        let final_scene = Arc::new(next_scene);

        self.history.push(
            page_index,
            history_key,
            Some(node_id.to_string()),
            vec![node_id.to_string()],
            Arc::clone(&before_scene),
            Arc::clone(&final_scene),
            timestamp_ms,
        );
        self.insert_scene(page_index, final_scene);
        self.layouts
            .insert(node_id.to_string(), Arc::clone(&shaped));
        self.revision += 1;

        let bytes = encode_display_list(self.revision, &shaped, &mut self.synced_outlines);

        Ok(MutationFrame {
            revision: self.revision,
            page_index,
            dirty_mask: out_dirty_mask,
            display_list_bytes: bytes,
            can_undo: self.history.can_undo(),
            can_redo: self.history.can_redo(),
            needs_static_rebake,
        })
    }

    /// Applies an inline text edit to `node_id`, re-shaping only the affected paragraph,
    /// pushing an O(1) persistent snapshot onto `SceneHistory`, and encoding an MTRD frame.
    pub fn replace_text(
        &mut self,
        page_index: usize,
        node_id: &str,
        new_text: String,
        caret_index: usize,
        selection_range: Option<(usize, usize)>,
        timestamp_ms: u64,
    ) -> PdfResult<MutationFrame> {
        let current_scene = self.ensure_page_scene(page_index)?;
        self.ensure_editable_text_node(page_index, node_id)?;
        if let Some(script) = crate::scene::unsupported_script_in(&new_text) {
            return Err(PdfError::ReadOnlyScript(format!(
                "{script} input is read-only and cannot be written"
            )));
        }
        let was_promoted = current_scene.promoted_node_ids.contains(node_id);
        let next_scene = current_scene.with_updated_text_at_caret(
            node_id,
            new_text,
            Some(caret_index),
            &self.font_atlas,
        )?;
        self.finalize_text_mutation(
            node_id,
            TextFinalizationMode::Shaped { selection_range },
            TextMutationCommit {
                page_index,
                history_key: node_id.to_string(),
                before_scene: current_scene,
                next_scene,
                dirty_mask: DirtyMask::LAYOUT | DirtyMask::SELECTION,
                was_promoted,
                timestamp_ms,
            },
        )
    }

    /// Inserts a brand-new standalone text box onto `page_index` using bundled subsetted fonts,
    /// supporting multiline wrapping, alignment, colors, underlines, strikethrough, highlights,
    /// letter/line spacing, O(1) undo/redo, and rotation/CropBox-accurate PDF coordinates.
    pub fn add_text_node(&mut self, req: AddTextRequest) -> PdfResult<AddedTextResult> {
        if !req.x_pt.is_finite()
            || !req.y_pt.is_finite()
            || !req.width_pt.is_finite()
            || !req.font_size_pt.is_finite()
            || !req.letter_spacing_pt.is_finite()
            || !req.line_spacing_scale.is_finite()
        {
            return Err(PdfError::InvalidPdf(
                "Text box coordinates, size, and spacing must be finite".to_string(),
            ));
        }
        let normalized_raw = req.text.replace("\r\n", "\n").replace('\r', "\n");
        if normalized_raw.trim().is_empty() {
            return Err(PdfError::InvalidPdf(
                "Text content cannot be empty".to_string(),
            ));
        }
        if let Some(script) = crate::scene::unsupported_script_in(&normalized_raw) {
            return Err(PdfError::ReadOnlyScript(format!(
                "{script} input is read-only and cannot be written"
            )));
        }

        let current_scene = self.ensure_page_scene(req.page_index)?;
        let pdf_slice = self.reader.pdf_slice(self.source.as_slice());
        let resolved_page = self.reader.page(pdf_slice, req.page_index)?.clone();
        let safe_font_size = req.font_size_pt.clamp(4.0, 144.0);
        let box_width = req.width_pt.max(safe_font_size * 2.0);
        let leading_pt = safe_font_size * req.line_spacing_scale.clamp(0.8, 3.0);

        let bundled =
            crate::text::std14::fallback_bundled_for_family(&req.font_family, req.bold, req.italic);
        let base_key = crate::text::std14::bundled_pdf_font_resource_key(bundled);
        let font_key = self.font_atlas.unique_resource_name(base_key);

        let baseline_vx = req.x_pt;
        let baseline_vy = req.y_pt + safe_font_size * 0.85;
        let (p0x, p0y) = visual_point_to_pdf(
            baseline_vx,
            baseline_vy,
            resolved_page.crop_box,
            resolved_page.rotate_deg,
        );
        let (px, py) = visual_point_to_pdf(
            baseline_vx + 1.0,
            baseline_vy,
            resolved_page.crop_box,
            resolved_page.rotate_deg,
        );
        let (qx, qy) = visual_point_to_pdf(
            baseline_vx,
            baseline_vy - 1.0,
            resolved_page.crop_box,
            resolved_page.rotate_deg,
        );
        let text_matrix_before = PdfMatrix {
            a: px - p0x,
            b: py - p0y,
            c: qx - p0x,
            d: qy - p0y,
            e: p0x,
            f: p0y,
        };

        let mut seq = current_scene.revision + 1;
        let mut node_id = format!("p{}_add_{seq}", req.page_index);
        while current_scene.find_node(&node_id).is_some() {
            seq += 1;
            node_id = format!("p{}_add_{seq}", req.page_index);
        }

        let initial_bounds = PdfRect {
            left: req.x_pt,
            top: req.y_pt,
            right: req.x_pt + box_width,
            bottom: req.y_pt + leading_pt,
        };
        let column_rect = PdfRect {
            left: req.x_pt,
            top: req.y_pt,
            right: req.x_pt + box_width,
            bottom: current_scene.height_pt.max(req.y_pt + leading_pt),
        };
        let char_count = normalized_raw.chars().count();
        let font_key: Arc<str> = Arc::from(font_key);
        let run = StyledTextRun {
            start_char: 0,
            end_char: char_count,
            font_key: Arc::clone(&font_key),
            font_size_pt: safe_font_size,
            color_argb: req.color_argb,
            is_bold: req.bold,
            is_italic: req.italic,
            is_underline: req.underline,
            is_strikethrough: req.strikethrough,
            char_spacing_pt: req.letter_spacing_pt,
            graphics: None,
            highlight_color_argb: req.highlight_color_argb,
        };
        let runs = vec![run];
        let text_state_after = TextStateSnapshot {
            font_key,
            font_size_pt: safe_font_size,
            char_spacing: req.letter_spacing_pt,
            word_spacing: 0.0,
            horiz_scale_pct: 100.0,
            leading: leading_pt,
            text_render_mode: 0,
            text_rise: 0.0,
        };

        let new_node = TextFrameNode {
            id: node_id.clone(),
            page_index: req.page_index,
            form_instance: None,
            bounds_pt: initial_bounds,
            transform: PdfMatrix::default(),
            text: normalized_raw.clone(),
            original_text: crate::scene::empty_arc_string(),
            alignment: req.alignment,
            runs: runs.clone(),
            original_runs: crate::scene::empty_arc_runs(),
            style_base_text: Arc::new(normalized_raw),
            style_base_runs: Arc::new(runs),
            original_tokens: crate::scene::empty_arc_tokens(),
            preserved_glyph_positions: None,
            op_spans: crate::scene::empty_arc_op_spans(),
            show_op_span: None,
            show_op_kind: crate::scene::ShowOpKind::TJ,
            prior_text_render_mode: 0,
            text_matrix_before,
            text_matrix_after: text_matrix_before,
            line_matrix_after: text_matrix_before,
            text_state_after,
            ctm_before: PdfMatrix::default(),
            stroke_color_argb: req.color_argb,
            stroke_width_pt: 0.0,
            blend_mode: crate::scene::BlendMode::Normal,
            clip_paths: Arc::new(Vec::new()),
            page_crop_box: resolved_page.crop_box,
            page_rotate_deg: resolved_page.rotate_deg,
            page_width_pt: current_scene.width_pt,
            page_height_pt: current_scene.height_pt,
            has_following_direct_show: false,
            dirty_mask: DirtyMask::LAYOUT | DirtyMask::APPEARANCE,
            original_bounds_pt: initial_bounds,
            wrap_width_pt: box_width,
            column_bounds_pt: Some(column_rect),
            leading_pt,
            original_leading_pt: leading_pt,
            leading_dirty: false,
            first_line_indent_pt: 0.0,
            hanging_indent_pt: 0.0,
            alignment_dirty: false,
            original_alignment: req.alignment,
            width_dirty: true,
            left_offset_pt: 0.0,
            flow_dy_pt: 0.0,
            obstructed_reason: None,
            mcid: None,
            structure_tag: None,
            struct_block_id: None,
            highlight_color_argb: req.highlight_color_argb,
            original_highlight_color_argb: None,
            highlight_spans: Arc::new(Vec::new()),
            decoration_spans: Arc::new(Vec::new()),
            graphic_span_ctms: Arc::new(Vec::new()),
            original_lines: Arc::new(Vec::new()),
        };

        let next_scene = current_scene.with_added_text_node(new_node);
        let frame = self.finalize_text_mutation(
            &node_id,
            TextFinalizationMode::Shaped {
                selection_range: None,
            },
            TextMutationCommit {
                page_index: req.page_index,
                history_key: format!("{node_id}:add"),
                before_scene: current_scene,
                next_scene,
                dirty_mask: DirtyMask::LAYOUT | DirtyMask::APPEARANCE,
                was_promoted: false,
                timestamp_ms: req.timestamp_ms,
            },
        )?;
        Ok(AddedTextResult { node_id, frame })
    }

    /// Applies rich inline formatting to a character sub-range inside `node_id` without flattening
    /// adjacent runs in the paragraph.
    pub fn apply_inline_style(
        &mut self,
        page_index: usize,
        node_id: &str,
        start_char: usize,
        end_char: usize,
        patch: &InlineStylePatch<'_>,
        timestamp_ms: u64,
    ) -> PdfResult<MutationFrame> {
        if patch.font_size_pt.is_some_and(|v| !v.is_finite())
            || patch.char_spacing_pt.is_some_and(|v| !v.is_finite())
            || patch.leading_pt.is_some_and(|v| !v.is_finite())
        {
            return Err(PdfError::InvalidPdf(
                "Inline style font size, character spacing, and leading must be finite".to_string(),
            ));
        }
        let current_scene = self.ensure_page_scene(page_index)?;
        self.ensure_editable_text_node(page_index, node_id)?;
        let was_promoted = current_scene.promoted_node_ids.contains(node_id);
        let next_scene = current_scene.with_inline_style(
            &self.font_atlas,
            node_id,
            start_char,
            end_char,
            patch,
        )?;
        let mut dirty_mask = DirtyMask::GLYPHS | DirtyMask::LAYOUT;
        if patch.highlight_color_argb.is_some() {
            dirty_mask |= DirtyMask::APPEARANCE;
        }
        self.finalize_text_mutation(
            node_id,
            TextFinalizationMode::Shaped {
                selection_range: Some((start_char, end_char)),
            },
            TextMutationCommit {
                page_index,
                history_key: format!("{node_id}:style"),
                before_scene: current_scene,
                next_scene,
                dirty_mask,
                was_promoted,
                timestamp_ms,
            },
        )
    }

    /// Resizes a paragraph/column box's wrap width in page points and reflows lines inside it
    /// with collision-gated vertical flow on sibling paragraphs below.
    pub fn resize_text_box_width(
        &mut self,
        page_index: usize,
        node_id: &str,
        new_width_pt: f32,
        timestamp_ms: u64,
    ) -> PdfResult<MutationFrame> {
        if !new_width_pt.is_finite() {
            return Err(PdfError::InvalidPdf(
                "Text box width must be finite".to_string(),
            ));
        }
        self.mutate_editable_text_node(
            EditableTextMutation {
                page_index,
                node_id,
                history_suffix: "width",
                dirty_mask: DirtyMask::LAYOUT,
                mode: TextFinalizationMode::Shaped {
                    selection_range: None,
                },
                timestamp_ms,
            },
            |scene| scene.with_text_box_width(node_id, new_width_pt),
        )
    }

    /// Resizes a text box from its left handle: shifts left edge by `delta_x_pt` while
    /// reflowing to `new_width_pt`, keeping the right edge anchored.
    pub fn resize_text_box_from_left(
        &mut self,
        page_index: usize,
        node_id: &str,
        delta_x_pt: f32,
        new_width_pt: f32,
        timestamp_ms: u64,
    ) -> PdfResult<MutationFrame> {
        if !delta_x_pt.is_finite() || !new_width_pt.is_finite() {
            return Err(PdfError::InvalidPdf(
                "Text box offset and width must be finite".to_string(),
            ));
        }
        self.mutate_editable_text_node(
            EditableTextMutation {
                page_index,
                node_id,
                history_suffix: "width_left",
                dirty_mask: DirtyMask::LAYOUT | DirtyMask::TRANSFORM,
                mode: TextFinalizationMode::Shaped {
                    selection_range: None,
                },
                timestamp_ms,
            },
            |scene| scene.with_text_box_left_resize(node_id, delta_x_pt, new_width_pt),
        )
    }

    /// Sets explicit paragraph alignment (`Left`/`Center`/`Right`/`Justify`) and reflows `node_id`.
    pub fn set_text_alignment(
        &mut self,
        page_index: usize,
        node_id: &str,
        alignment: TextAlignment,
        timestamp_ms: u64,
    ) -> PdfResult<MutationFrame> {
        self.mutate_editable_text_node(
            EditableTextMutation {
                page_index,
                node_id,
                history_suffix: "align",
                dirty_mask: DirtyMask::LAYOUT,
                mode: TextFinalizationMode::Shaped {
                    selection_range: None,
                },
                timestamp_ms,
            },
            |scene| scene.with_text_alignment(node_id, alignment),
        )
    }

    fn apply_history_transition(&mut self, direction: HistoryDirection) -> Option<MutationFrame> {
        let entry = match direction {
            HistoryDirection::Undo => self.history.undo()?,
            HistoryDirection::Redo => self.history.redo()?,
        };
        let page_index = entry.page_index;
        let primary_id = entry.primary_node_id.as_deref();
        let rebake = primary_id
            .map(|id| flow_positions_differ(&entry.before, &entry.after, id))
            .unwrap_or(true);
        let target_scene = match direction {
            HistoryDirection::Undo => &entry.before,
            HistoryDirection::Redo => &entry.after,
        };
        self.insert_scene(page_index, Arc::clone(target_scene));
        self.revision += 1;

        let mut bytes = Vec::new();
        for affected_id in &entry.affected_node_ids {
            let is_primary = primary_id == Some(affected_id.as_str());
            match target_scene.find_node(affected_id) {
                Some(SceneNode::TextFrame(tf))
                    if is_primary || tf.has_content_or_box_mutation() =>
                {
                    let shaped =
                        Arc::new(PdfTextShaper::shape_frame(tf, &mut self.font_atlas, None));
                    self.layouts
                        .insert(affected_id.clone(), Arc::clone(&shaped));
                    if is_primary {
                        bytes =
                            encode_display_list(self.revision, &shaped, &mut self.synced_outlines);
                    }
                }
                _ => {
                    self.layouts.remove(affected_id);
                }
            }
        }

        Some(MutationFrame {
            revision: self.revision,
            page_index,
            dirty_mask: DirtyMask::LAYOUT,
            display_list_bytes: bytes,
            can_undo: self.history.can_undo(),
            can_redo: self.history.can_redo(),
            needs_static_rebake: rebake,
        })
    }

    /// Instant O(1) persistent scene-tree Undo in RAM.
    pub fn undo(&mut self) -> Option<MutationFrame> {
        self.apply_history_transition(HistoryDirection::Undo)
    }

    /// Instant O(1) persistent scene-tree Redo in RAM.
    pub fn redo(&mut self) -> Option<MutationFrame> {
        self.apply_history_transition(HistoryDirection::Redo)
    }

    /// O(1) move/resize transform on any TextFrame, Image, or VectorPath node.
    #[allow(clippy::too_many_arguments)]
    pub fn transform_node(
        &mut self,
        page_index: usize,
        node_id: &str,
        dx_pt: f32,
        dy_pt: f32,
        scale_x: f32,
        scale_y: f32,
        timestamp_ms: u64,
    ) -> PdfResult<MutationFrame> {
        if !dx_pt.is_finite() || !dy_pt.is_finite() || !scale_x.is_finite() || !scale_y.is_finite()
        {
            return Err(PdfError::InvalidPdf(
                "Transform offsets and scales must be finite".to_string(),
            ));
        }
        let current_scene = self.ensure_page_scene(page_index)?;
        self.ensure_editable_text_node(page_index, node_id)?;
        let was_promoted = current_scene.promoted_node_ids.contains(node_id);
        let is_pure_text_width_reflow = current_scene.find_text_node(node_id).is_some()
            && dx_pt.abs() < 1e-4
            && dy_pt.abs() < 1e-4
            && (scale_y - 1.0).abs() < 1e-4
            && (scale_x - 1.0).abs() > 1e-4;

        let next_scene =
            current_scene.with_transformed_node(node_id, dx_pt, dy_pt, scale_x, scale_y)?;
        if is_pure_text_width_reflow {
            return self.finalize_text_mutation(
                node_id,
                TextFinalizationMode::Shaped {
                    selection_range: None,
                },
                TextMutationCommit {
                    page_index,
                    history_key: format!("{node_id}:width"),
                    before_scene: current_scene,
                    next_scene,
                    dirty_mask: DirtyMask::LAYOUT | DirtyMask::TRANSFORM,
                    was_promoted,
                    timestamp_ms,
                },
            );
        }

        let next_scene = Arc::new(next_scene);
        self.history.push(
            page_index,
            format!("{node_id}:xform"),
            Some(node_id.to_string()),
            vec![node_id.to_string()],
            Arc::clone(&current_scene),
            Arc::clone(&next_scene),
            timestamp_ms,
        );
        self.insert_scene(page_index, next_scene);
        self.revision += 1;

        Ok(MutationFrame {
            revision: self.revision,
            page_index,
            dirty_mask: DirtyMask::TRANSFORM,
            display_list_bytes: Vec::new(),
            can_undo: self.history.can_undo(),
            can_redo: self.history.can_redo(),
            needs_static_rebake: !was_promoted,
        })
    }

    /// Rotates a `TextFrameNode` around its visual center by `delta_degrees` counter-clockwise.
    pub fn rotate_node(
        &mut self,
        page_index: usize,
        node_id: &str,
        delta_degrees: f32,
        timestamp_ms: u64,
    ) -> PdfResult<MutationFrame> {
        if !delta_degrees.is_finite() {
            return Err(PdfError::InvalidPdf(
                "Rotation angle must be finite".to_string(),
            ));
        }
        // Pure geometric rotation: recompute the shaped layout + visual bounds, clear any
        // obstructed_reason, and commit without downward text-reflow collision gating so that
        // rotating a box never triggers a false `LayoutCollision` on siblings below it.
        self.mutate_editable_text_node(
            EditableTextMutation {
                page_index,
                node_id,
                history_suffix: "rotate",
                dirty_mask: DirtyMask::LAYOUT | DirtyMask::TRANSFORM,
                mode: TextFinalizationMode::Geometric,
                timestamp_ms,
            },
            |scene| scene.with_rotated_node(node_id, delta_degrees),
        )
    }

    /// Deletes any scene node from the Z-ordered page tree with O(1) Undo support.
    pub fn delete_node(
        &mut self,
        page_index: usize,
        node_id: &str,
        timestamp_ms: u64,
    ) -> PdfResult<MutationFrame> {
        let current_scene = self.ensure_page_scene(page_index)?;
        self.ensure_editable_text_node(page_index, node_id)?;
        let next_scene = current_scene.with_deleted_node(node_id)?;
        Ok(
            self.commit_appearance_scene_mutation(AppearanceSceneCommit {
                page_index,
                node_id,
                history_suffix: "delete",
                before_scene: current_scene,
                next_scene,
                evict_layout: true,
                timestamp_ms,
            }),
        )
    }

    /// Recolors and/or updates the stroke width of an existing `VectorPathNode` in-place.
    pub fn recolor_vector_node(
        &mut self,
        page_index: usize,
        node_id: &str,
        fill_argb: Option<u32>,
        stroke_argb: Option<u32>,
        stroke_width_pt: Option<f32>,
        timestamp_ms: u64,
    ) -> PdfResult<MutationFrame> {
        if stroke_width_pt.is_some_and(|v| !v.is_finite()) {
            return Err(PdfError::InvalidPdf(
                "Vector stroke width must be finite".to_string(),
            ));
        }
        let current_scene = self.ensure_page_scene(page_index)?;
        let next_scene = current_scene.with_recolored_vector_node(
            node_id,
            fill_argb,
            stroke_argb,
            stroke_width_pt,
        )?;
        Ok(
            self.commit_appearance_scene_mutation(AppearanceSceneCommit {
                page_index,
                node_id,
                history_suffix: "recolor",
                before_scene: current_scene,
                next_scene,
                evict_layout: false,
                timestamp_ms,
            }),
        )
    }
    /// draws a solid redaction box, returning both the `MutationFrame` and count of stripped nodes.
    pub fn redact_region(
        &mut self,
        page_index: usize,
        rect_pt: crate::scene::PdfRect,
        fill_color_argb: u32,
        timestamp_ms: u64,
    ) -> PdfResult<(MutationFrame, usize)> {
        let current_scene = self.ensure_page_scene(page_index)?;
        // Shape intersecting TextFrameNodes first so redaction uses exact per-glyph visual
        // bounds instead of coarse frame AABBs.
        let mut candidate_ids: Vec<String> = Vec::new();
        Self::collect_intersecting_text_ids(&current_scene.root, rect_pt, &mut candidate_ids);
        let mut glyph_bounds: HashMap<String, Vec<(usize, crate::scene::PdfRect, f32)>> =
            HashMap::new();
        let mut space_advances: HashMap<String, f32> = HashMap::new();
        for node_id in &candidate_ids {
            if let Some(tf) = current_scene.find_text_node(node_id) {
                let layout = PdfTextShaper::shape_frame(tf, &mut self.font_atlas, None);
                let mut boxes = Vec::with_capacity(layout.glyphs.len());
                let mut space_adv: Option<f32> = None;
                for g in layout.glyphs.iter() {
                    boxes.push((g.char_index, g.bounds_pt, g.advance_pt));
                    if g.char_utf16 == 0x20 && g.advance_pt > 0.5 && space_adv.is_none() {
                        space_adv = Some(g.advance_pt);
                    }
                }
                if space_adv.is_none()
                    && let Some(first_run) = tf.runs.first()
                {
                    let w_1000 = self.font_atlas.pdf_width_1000(&first_run.font_key, ' ');
                    let horiz_scale = (tf.text_state_after.horiz_scale_pct / 100.0).max(0.05);
                    let est = (w_1000 / 1000.0) * first_run.font_size_pt * horiz_scale
                        + first_run.char_spacing_pt;
                    if est > 0.5 && est.is_finite() {
                        space_adv = Some(est);
                    }
                }
                if let Some(sa) = space_adv {
                    space_advances.insert(node_id.clone(), sa);
                }
                glyph_bounds.insert(node_id.clone(), boxes);
            }
        }
        let mut maskable_image_ids: HashSet<String> = HashSet::new();
        let pdf_slice = self.reader.pdf_slice(self.source.as_slice());
        if let Ok(resolved_page) = self.reader.page(pdf_slice, page_index) {
            Self::collect_maskable_image_ids(
                &self.reader,
                pdf_slice,
                &resolved_page.resources,
                &current_scene.root,
                rect_pt,
                &mut maskable_image_ids,
            );
        }
        let (next, stripped) = current_scene.with_redacted_region_precision(
            rect_pt,
            fill_color_argb,
            Some(&glyph_bounds),
            Some(&space_advances),
            Some(&maskable_image_ids),
        );
        // Re-shape any partially-redacted text frames so `self.layouts` is immediately up to date
        // for both preview and `compile_save`, and drop cached layouts of fully-removed frames.
        for node_id in &candidate_ids {
            match next.find_text_node(node_id) {
                Some(tf) if tf.has_content_or_box_mutation() => {
                    let layout =
                        Arc::new(PdfTextShaper::shape_frame(tf, &mut self.font_atlas, None));
                    self.layouts.insert(node_id.clone(), layout);
                }
                None => {
                    self.layouts.remove(node_id);
                }
                _ => {}
            }
        }
        let next_scene = Arc::new(next);
        self.history.push(
            page_index,
            format!("p{page_index}:redact:{}", self.revision),
            None,
            candidate_ids,
            Arc::clone(&current_scene),
            Arc::clone(&next_scene),
            timestamp_ms,
        );
        self.insert_scene(page_index, next_scene);
        self.revision += 1;

        Ok((
            MutationFrame {
                revision: self.revision,
                page_index,
                dirty_mask: DirtyMask::APPEARANCE,
                display_list_bytes: Vec::new(),
                can_undo: self.history.can_undo(),
                can_redo: self.history.can_redo(),
                needs_static_rebake: true,
            },
            stripped,
        ))
    }

    /// Returns the cached `PageScene` for `page_index` if already parsed.
    pub fn get_page_scene(&self, page_index: usize) -> Option<Arc<PageScene>> {
        self.scenes.peek(page_index).cloned()
    }

    /// Returns the latest `ShapedTextLayout` for `node_id` (used by live compositors & CI).
    pub fn get_layout(&self, node_id: &str) -> Option<Arc<ShapedTextLayout>> {
        self.layouts.get(node_id).cloned()
    }

    /// Returns the collision obstruction message for `node_id` on `page_index`, if any.
    pub fn check_text_collision(&self, page_index: usize, node_id: &str) -> Option<String> {
        self.scenes
            .peek(page_index)
            .and_then(|s| s.find_text_node(node_id))
            .and_then(|tf| tf.obstructed_reason.clone())
    }

    /// Reports an edit that cannot preserve the original font or paint operations.
    pub fn check_text_edit_fidelity(&self, page_index: usize, node_id: &str) -> Option<String> {
        let node = self.scenes.peek(page_index)?.find_text_node(node_id)?;
        if !node.has_effective_mutation() {
            return None;
        }
        let layout = self.layouts.get(node_id)?;
        if node.has_content_or_box_mutation() && layout.source_text_shows.is_empty() {
            for graphics in node.runs.iter().filter_map(|run| run.graphics.as_ref()) {
                let mode = graphics.render_mode;
                if mode > 3 {
                    return Some("This text defines a clipping path and cannot be edited without changing the artwork it clips.".into());
                }
                if (matches!(mode, 0 | 2) && graphics.fill_requires_source_paint)
                    || (matches!(mode, 1 | 2) && graphics.stroke_requires_source_paint)
                {
                    return Some("This color space needs the original text positions. Try a replacement of the same width.".into());
                }
            }
        }
        let orig_chars: Vec<char> = node.original_text.chars().collect();
        let edited_chars: Vec<char> = node.text.chars().collect();
        let prefix = orig_chars
            .iter()
            .zip(&edited_chars)
            .take_while(|(a, b)| a == b)
            .count();
        let suffix = orig_chars[prefix..]
            .iter()
            .rev()
            .zip(edited_chars[prefix..].iter().rev())
            .take_while(|(a, b)| a == b)
            .count();
        let edit_start = prefix;
        let edit_end = edited_chars.len().saturating_sub(suffix);

        for glyph in layout
            .glyphs
            .iter()
            .filter(|glyph| glyph.subset_missing && glyph.embedded_subset_program.is_none())
        {
            if glyph.char_index < edit_start || glyph.char_index >= edit_end {
                continue;
            }
            if let Some(run) = node
                .runs
                .iter()
                .find(|run| glyph.char_index >= run.start_char && glyph.char_index < run.end_char)
                && glyph.font_key.as_ref() != run.font_key.as_ref()
                && node
                    .original_runs
                    .iter()
                    .any(|original| original.font_key == run.font_key)
            {
                let ch = char::from_u32(u32::from(glyph.char_utf16)).unwrap_or('�');
                return Some(format!(
                    "The original font cannot encode '{ch}'. Choose a character available in that font or change the font explicitly."
                ));
            }
        }
        None
    }

    /// Compiles a revision-keyed preview PDF for `page_index` using the exact same splicing
    /// and Form/resource compiler as `compile_save`, gating against layout collisions.
    pub fn compile_preview_page(&mut self, page_index: usize) -> PdfResult<CompiledPagePreview> {
        let scene = self.ensure_page_scene(page_index)?;
        if let Some(reason) = find_scene_collision(&scene.root) {
            return Err(PdfError::LayoutCollision(reason));
        }
        fn check_mutated_layouts(
            session: &PdfSession,
            page_index: usize,
            group: &GroupNode,
        ) -> Option<String> {
            for child in &group.children {
                match child.as_ref() {
                    SceneNode::TextFrame(node) => {
                        if session.layouts.contains_key(&node.id)
                            && node.has_effective_mutation()
                            && let Some(reason) =
                                session.check_text_edit_fidelity(page_index, &node.id)
                        {
                            return Some(reason);
                        }
                    }
                    SceneNode::Group(sub) => {
                        if let Some(reason) = check_mutated_layouts(session, page_index, sub) {
                            return Some(reason);
                        }
                    }
                    _ => {}
                }
            }
            None
        }
        if !self.layouts.is_empty()
            && let Some(reason) = check_mutated_layouts(self, page_index, &scene.root)
        {
            return Err(PdfError::Unsupported(reason));
        }
        self.ensure_styled_text_layouts(Some(page_index), false);
        let raw_content = if let Some(cached) = self.page_content_cache.get(page_index) {
            cached
        } else {
            let pdf_slice = self.reader.pdf_slice(self.source.as_slice());
            let resolved = self.reader.page(pdf_slice, page_index)?;
            let decoded: Arc<[u8]> =
                Arc::from(self.reader.read_page_content_bytes(pdf_slice, resolved)?);
            self.page_content_cache
                .insert(page_index, Arc::clone(&decoded));
            decoded
        };
        let (pdf_bytes, target_page_index) =
            SceneToPdfCompiler::compile_preview_page_with_raw_and_cache(
                &self.reader,
                self.source.as_slice(),
                &scene,
                &raw_content,
                &self.layouts,
                Some(&mut self.subset_font_cache),
                Some(&mut self.preview_template_cache),
            )?;
        Ok(CompiledPagePreview {
            revision: self.revision,
            page_index: target_page_index,
            pdf_bytes,
        })
    }

    /// Compiles all dirty/promoted `PageScene`s back into PDF bytes using stream splicing.
    pub fn compile_save(&mut self, mode: SaveMode) -> PdfResult<Vec<u8>> {
        for scene in self.scenes.values() {
            if let Some(reason) = find_scene_collision(&scene.root) {
                return Err(PdfError::LayoutCollision(reason));
            }
        }
        self.ensure_styled_text_layouts(None, false);
        let scenes_map = self.scenes.to_scene_map();
        SceneToPdfCompiler::compile_with_options_and_caches(
            &self.reader,
            self.source.as_slice(),
            &scenes_map,
            &self.layouts,
            SaveCompileOptions {
                mode,
                force_splice_promoted: false,
            },
            &mut self.page_content_cache,
            &mut self.subset_font_cache,
        )
    }

    /// Compiles all dirty/promoted `PageScene`s into a delta-aware save payload (`NoChange`,
    /// `IncrementalDelta`, or `FullDocument`), avoiding copying `original_bytes` on incremental
    /// saves while keeping redaction saves on `SaveMode::FullOptimize`.
    pub fn compile_save_delta(&mut self, mode: SaveMode) -> PdfResult<CompiledSaveOutput> {
        for scene in self.scenes.values() {
            if let Some(reason) = find_scene_collision(&scene.root) {
                return Err(PdfError::LayoutCollision(reason));
            }
        }
        self.ensure_styled_text_layouts(None, false);
        let scenes_map = self.scenes.to_scene_map();
        SceneToPdfCompiler::compile_save_output_with_options_and_caches(
            &self.reader,
            self.source.as_slice(),
            &scenes_map,
            &self.layouts,
            SaveCompileOptions {
                mode,
                force_splice_promoted: false,
            },
            &mut self.page_content_cache,
            &mut self.subset_font_cache,
        )
    }

    /// Compiles PDF bytes forcing promoted nodes through the full `TJ` emitter & `BT..ET`
    /// re-anchoring splice path (bypassing `has_effective_mutations()` short-circuiting for CI).
    pub fn compile_save_force_splice(&mut self, mode: SaveMode) -> PdfResult<Vec<u8>> {
        self.ensure_styled_text_layouts(None, true);
        let scenes_map = self.scenes.to_scene_map();
        SceneToPdfCompiler::compile_with_options_and_caches(
            &self.reader,
            self.source.as_slice(),
            &scenes_map,
            &self.layouts,
            SaveCompileOptions {
                mode,
                force_splice_promoted: true,
            },
            &mut self.page_content_cache,
            &mut self.subset_font_cache,
        )
    }

    /// Ensures a shaped layout exists for every affected text node that carries highlight or
    /// decoration styling (e.g. mutated nodes, nodes losing a shared decoration span when a
    /// sibling is deleted, or promoted nodes during force-splice). Scoped to `target_page` when
    /// set and skipped on clean pages so unmodified styled nodes are not shaped needlessly.
    fn ensure_styled_text_layouts(
        &mut self,
        target_page: Option<usize>,
        force_splice_promoted: bool,
    ) {
        let mut pending: Vec<(usize, String)> = Vec::new();
        let page_needs_shaping = |scene: &PageScene| {
            scene.has_effective_mutations()
                || (force_splice_promoted && !scene.promoted_node_ids.is_empty())
        };
        if let Some(page_index) = target_page {
            if let Some(scene) = self.scenes.peek(page_index)
                && page_needs_shaping(scene)
            {
                Self::gather_styled_text_nodes(
                    &scene.root,
                    scene,
                    force_splice_promoted,
                    &mut pending,
                    page_index,
                );
            }
        } else {
            for (&page_index, scene) in self.scenes.iter() {
                if page_needs_shaping(scene) {
                    Self::gather_styled_text_nodes(
                        &scene.root,
                        scene,
                        force_splice_promoted,
                        &mut pending,
                        page_index,
                    );
                }
            }
        }
        for (page_index, node_id) in pending {
            if self.layouts.contains_key(&node_id) {
                continue;
            }
            let Some(node) = self
                .scenes
                .peek(page_index)
                .and_then(|s| s.find_text_node(&node_id))
            else {
                continue;
            };
            let layout = Arc::new(PdfTextShaper::shape_frame(node, &mut self.font_atlas, None));
            self.layouts.insert(node_id, layout);
        }
    }

    fn collect_maskable_image_ids(
        reader: &PdfDocumentReader,
        pdf_slice: &[u8],
        resources: &BTreeMap<String, CosValue>,
        group: &GroupNode,
        rect_pt: crate::scene::PdfRect,
        out: &mut HashSet<String>,
    ) {
        let xobjects = resources
            .get("XObject")
            .and_then(|v| reader.resolve(pdf_slice, v))
            .and_then(|v| v.as_dict().cloned());
        for child in &group.children {
            match child.as_ref() {
                SceneNode::Image(img)
                    if img.bounds_pt.intersects(rect_pt) && !img.xobject_name.is_empty() =>
                {
                    if let Some(xobj_val) = xobjects.as_ref().and_then(|d| d.get(&img.xobject_name))
                        && crate::pdf::compiler::image_xobject_supports_partial_redaction(
                            reader, pdf_slice, xobj_val, img,
                        )
                    {
                        out.insert(img.id.clone());
                    }
                }
                SceneNode::Group(sub) => {
                    let child_resources = sub
                        .form_meta
                        .as_ref()
                        .and_then(|meta| reader.read_object(pdf_slice, meta.form_obj_num))
                        .and_then(|obj| {
                            obj.as_dict().and_then(|d| {
                                d.get("Resources")
                                    .and_then(|v| reader.resolve(pdf_slice, v))
                                    .and_then(|v| v.as_dict().cloned())
                            })
                        });
                    let next_resources = child_resources.as_ref().unwrap_or(resources);
                    Self::collect_maskable_image_ids(
                        reader,
                        pdf_slice,
                        next_resources,
                        sub,
                        rect_pt,
                        out,
                    );
                }
                _ => {}
            }
        }
    }

    fn collect_intersecting_text_ids(
        group: &GroupNode,
        rect_pt: crate::scene::PdfRect,
        out: &mut Vec<String>,
    ) {
        for child in &group.children {
            match child.as_ref() {
                SceneNode::TextFrame(tf) if tf.bounds_pt.intersects(rect_pt) => {
                    out.push(tf.id.clone());
                }
                SceneNode::Group(sub) => {
                    Self::collect_intersecting_text_ids(sub, rect_pt, out);
                }
                _ => {}
            }
        }
    }

    fn gather_styled_text_nodes(
        group: &GroupNode,
        scene: &PageScene,
        force_splice_promoted: bool,
        out: &mut Vec<(usize, String)>,
        page_index: usize,
    ) {
        for child in &group.children {
            match child.as_ref() {
                SceneNode::TextFrame(tf)
                    if (tf.highlight_color_argb.is_some()
                        || !tf.highlight_spans.is_empty()
                        || tf.runs.iter().any(|r| r.highlight_color_argb.is_some())
                        || !tf.decoration_spans.is_empty())
                        && (tf.has_effective_mutation()
                            || scene.loses_shared_decoration(tf)
                            || (force_splice_promoted
                                && scene.promoted_node_ids.contains(&tf.id))) =>
                {
                    out.push((page_index, tf.id.clone()));
                }
                SceneNode::Group(sub) => {
                    Self::gather_styled_text_nodes(
                        sub,
                        scene,
                        force_splice_promoted,
                        out,
                        page_index,
                    );
                }
                _ => {}
            }
        }
    }
}

fn find_scene_collision(group: &GroupNode) -> Option<String> {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) if tf.obstructed_reason.is_some() => {
                return tf.obstructed_reason.clone();
            }
            SceneNode::Group(g) => {
                if let Some(reason) = find_scene_collision(g) {
                    return Some(reason);
                }
            }
            _ => {}
        }
    }
    None
}

/// Returns the first non-zero character spacing among a frame's runs so sub-range
/// letter-spacing survives save/reopen even when the first run keeps the default.
fn first_nonzero_char_spacing(tf: &TextFrameNode) -> f32 {
    tf.runs
        .iter()
        .map(|r| r.char_spacing_pt)
        .find(|v| v.abs() > 1e-4)
        .unwrap_or(0.0)
}

/// Resolves the user-facing font family for `font_key` by stripping subset prefixes and
/// mapping bundled fallback resource keys back to their families (`MattarInter_*` → `Inter`).
fn display_font_family(font_atlas: &FontAtlas, font_key: &str) -> String {
    use crate::text::std14::{
        BundledFont, bundled_from_fallback_resource_key, match_bundled_font,
        std14_pdf_base_font_name, strip_subset_prefix,
    };
    if let Some(handle) = font_atlas.get(font_key) {
        return strip_subset_prefix(&handle.base_font).to_string();
    }
    if let Some(bundled) =
        bundled_from_fallback_resource_key(font_key).or_else(|| match_bundled_font(font_key))
    {
        return match bundled {
            BundledFont::Std14(std) => {
                strip_subset_prefix(std14_pdf_base_font_name(std)).to_string()
            }
            BundledFont::InterRegular
            | BundledFont::InterBold
            | BundledFont::InterItalic
            | BundledFont::InterBoldItalic => "Inter".to_string(),
            BundledFont::NotoSansRegular | BundledFont::NotoSansBold => "NotoSans".to_string(),
        };
    }
    strip_subset_prefix(font_key).to_string()
}

fn run_has_visible_text(text: &str, start_char: usize, end_char: usize) -> bool {
    if end_char <= start_char {
        return false;
    }
    text.chars()
        .skip(start_char)
        .take(end_char - start_char)
        .any(|c| !c.is_whitespace())
}

fn all_non_empty_runs<F>(tf: &TextFrameNode, pred: F) -> bool
where
    F: Fn(&crate::scene::StyledTextRun) -> bool,
{
    let mut saw_visible = false;
    let mut all_visible_match = true;
    let mut saw_non_empty = false;
    let mut all_non_empty_match = true;
    let mut char_iter = tf.text.chars();
    let mut char_pos = 0usize;
    let mut sorted = true;
    let mut prev_start = 0usize;
    for run in &tf.runs {
        if run.end_char > run.start_char {
            if run.start_char < prev_start {
                sorted = false;
                break;
            }
            prev_start = run.start_char;
        }
    }
    for run in &tf.runs {
        if run.end_char > run.start_char {
            saw_non_empty = true;
            if !pred(run) {
                all_non_empty_match = false;
            }
            let has_visible = if sorted && run.start_char >= char_pos {
                while char_pos < run.start_char {
                    if char_iter.next().is_none() {
                        break;
                    }
                    char_pos += 1;
                }
                let mut found = false;
                while char_pos < run.end_char {
                    match char_iter.next() {
                        Some(c) => {
                            char_pos += 1;
                            if !c.is_whitespace() {
                                found = true;
                                break;
                            }
                        }
                        None => break,
                    }
                }
                found
            } else {
                run_has_visible_text(&tf.text, run.start_char, run.end_char)
            };
            if has_visible {
                saw_visible = true;
                if !pred(run) {
                    all_visible_match = false;
                }
            }
        }
    }
    if saw_visible {
        all_visible_match
    } else {
        saw_non_empty && all_non_empty_match
    }
}

fn summarize_text_frame(
    tf: &TextFrameNode,
    page_width_pt: f32,
    page_height_pt: f32,
    font_atlas: &FontAtlas,
) -> TextNodeSummary {
    let first_run = tf.runs.first();
    let font_key = first_run
        .map(|r| r.font_key.as_ref())
        .unwrap_or(tf.text_state_after.font_key.as_ref())
        .to_string();
    TextNodeSummary {
        id: tf.id.clone(),
        page_index: tf.page_index,
        text: tf.text.clone(),
        left_pt: tf.bounds_pt.left,
        top_pt: tf.bounds_pt.top,
        right_pt: tf.bounds_pt.right,
        bottom_pt: tf.bounds_pt.bottom,
        page_width_pt,
        page_height_pt,
        font_family: display_font_family(font_atlas, &font_key),
        font_key,
        font_size_pt: first_run
            .map(|r| r.font_size_pt)
            .unwrap_or(tf.text_state_after.font_size_pt),
        color_argb: first_run.map(|r| r.color_argb).unwrap_or(0xFF00_0000),
        is_bold: all_non_empty_runs(tf, |r| r.is_bold),
        is_italic: all_non_empty_runs(tf, |r| r.is_italic),
        is_underline: all_non_empty_runs(tf, |r| r.is_underline),
        is_strikethrough: all_non_empty_runs(tf, |r| r.is_strikethrough),
        highlight_color_argb: tf.highlight_color_argb,
        char_spacing_pt: first_nonzero_char_spacing(tf),
        leading_pt: tf.leading_pt,
    }
}

fn gather_text_frames<'a>(group: &'a GroupNode, out: &mut Vec<&'a TextFrameNode>) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) if !tf.text.trim().is_empty() => out.push(tf),
            SceneNode::Group(sub) => gather_text_frames(sub, out),
            _ => {}
        }
    }
}

fn reading_order_text_frames(group: &GroupNode) -> Vec<&TextFrameNode> {
    let mut frames = Vec::new();
    gather_text_frames(group, &mut frames);
    frames.sort_by_key(|tf| {
        let has_no_struct = tf.struct_block_id.is_none();
        let struct_id = tf.struct_block_id.unwrap_or(usize::MAX);
        let y_band = (tf.bounds_pt.top / 6.0).round() as i32;
        let x_pos = (tf.bounds_pt.left * 10.0).round() as i32;
        (has_no_struct, struct_id, y_band, x_pos)
    });
    frames
}

fn extract_scene_plain_text(scene: &PageScene) -> String {
    let frames = reading_order_text_frames(&scene.root);
    frames
        .into_iter()
        .map(|tf| tf.text.trim())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join("\n")
}

fn collect_text_summaries(
    group: &GroupNode,
    page_width_pt: f32,
    page_height_pt: f32,
    font_atlas: &FontAtlas,
    out: &mut Vec<TextNodeSummary>,
) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) => {
                if tf.text.trim().is_empty() || tf.is_invisible() {
                    continue;
                }
                out.push(summarize_text_frame(
                    tf,
                    page_width_pt,
                    page_height_pt,
                    font_atlas,
                ));
            }
            SceneNode::Group(sub) => {
                collect_text_summaries(sub, page_width_pt, page_height_pt, font_atlas, out)
            }
            _ => {}
        }
    }
}

fn compute_original_char_bounds(
    tf: &TextFrameNode,
    total_chars: usize,
    fallback_font_size: f32,
) -> Vec<Option<PdfRect>> {
    let mut char_boxes: Vec<Option<PdfRect>> = vec![None; total_chars];
    if tf.original_tokens.is_empty() || total_chars == 0 {
        return char_boxes;
    }
    let crop = tf.page_crop_box;
    let rot = tf.page_rotate_deg;
    for tok in tf.original_tokens.iter() {
        let token_trm = OriginalTokenTrm::for_token(tf, tok, fallback_font_size);
        let char_count = tok.text.chars().count().max(1);
        for part in 0..char_count {
            let ci = tok.char_index + part;
            if ci >= total_chars {
                break;
            }
            let (_, _, glyph_bounds) = token_trm.part_trm_and_bounds(part, char_count, crop, rot);
            char_boxes[ci] = Some(glyph_bounds);
        }
    }
    char_boxes
}

fn synthesize_gap_box(
    prev: Option<PdfRect>,
    next: Option<PdfRect>,
    line_bounds: PdfRect,
) -> PdfRect {
    match (prev, next) {
        (Some(p), Some(n)) => {
            let pcx = (p.left + p.right) * 0.5;
            let pcy = (p.top + p.bottom) * 0.5;
            let ncx = (n.left + n.right) * 0.5;
            let ncy = (n.top + n.bottom) * 0.5;
            if (ncx - pcx).abs() >= (ncy - pcy).abs() {
                let (x0, x1) = if ncx >= pcx {
                    (p.right, n.left)
                } else {
                    (n.right, p.left)
                };
                PdfRect {
                    left: x0.min(x1),
                    top: p.top.min(n.top),
                    right: x0.max(x1),
                    bottom: p.bottom.max(n.bottom),
                }
            } else {
                let (y0, y1) = if ncy >= pcy {
                    (p.bottom, n.top)
                } else {
                    (n.bottom, p.top)
                };
                PdfRect {
                    left: p.left.min(n.left),
                    top: y0.min(y1),
                    right: p.right.max(n.right),
                    bottom: y0.max(y1),
                }
            }
        }
        (Some(p), None) => PdfRect {
            left: p.right,
            top: p.top,
            right: p.right,
            bottom: p.bottom,
        },
        (None, Some(n)) => PdfRect {
            left: n.left,
            top: n.top,
            right: n.left,
            bottom: n.bottom,
        },
        (None, None) => PdfRect {
            left: line_bounds.left,
            top: line_bounds.top,
            right: line_bounds.left,
            bottom: line_bounds.bottom,
        },
    }
}

fn build_line_char_bounds(slice: &[Option<PdfRect>], line_bounds: PdfRect) -> Vec<PdfRect> {
    if slice.is_empty() || !slice.iter().any(Option::is_some) {
        return Vec::new();
    }
    let mut out = Vec::with_capacity(slice.len());
    let mut last_known: Option<PdfRect> = None;
    let mut next_known_idx = 0usize;
    for (idx, maybe_rect) in slice.iter().enumerate() {
        if let Some(rect) = *maybe_rect {
            out.push(rect);
            last_known = Some(rect);
        } else {
            if next_known_idx <= idx {
                next_known_idx = idx + 1;
                while next_known_idx < slice.len() && slice[next_known_idx].is_none() {
                    next_known_idx += 1;
                }
            }
            let next_known = slice.get(next_known_idx).copied().flatten();
            out.push(synthesize_gap_box(last_known, next_known, line_bounds));
        }
    }
    out
}

fn build_text_line_summaries(tf: &TextFrameNode) -> Vec<TextLineSummary> {
    let font_size = tf
        .runs
        .first()
        .map(|r| r.font_size_pt)
        .unwrap_or(tf.text_state_after.font_size_pt)
        .max(1.0);
    if !tf.original_lines.is_empty() && !tf.has_effective_mutation() {
        let chars: Vec<char> = tf.text.chars().collect();
        let total = chars.len();
        let all_char_bounds = compute_original_char_bounds(tf, total, font_size);
        return tf
            .original_lines
            .iter()
            .enumerate()
            .map(|(idx, lm)| {
                let s = lm.start_char.min(total);
                let e = lm.end_char.clamp(s, total);
                let line_text: String = chars[s..e].iter().collect();
                let char_bounds = build_line_char_bounds(&all_char_bounds[s..e], lm.bounds_pt);
                TextLineSummary {
                    line_index: idx as u32,
                    text: line_text,
                    left_pt: lm.bounds_pt.left,
                    top_pt: lm.bounds_pt.top,
                    right_pt: lm.bounds_pt.right,
                    bottom_pt: lm.bounds_pt.bottom,
                    baseline_pt: lm.baseline_y_pt,
                    char_bounds,
                }
            })
            .collect();
    }

    let raw_lines: Vec<&str> = tf.text.split('\n').collect();
    let count = raw_lines.len().max(1);
    let line_h = (tf.bounds_pt.height() / count as f32).max(font_size);
    raw_lines
        .into_iter()
        .enumerate()
        .map(|(idx, line)| {
            let top = tf.bounds_pt.top + idx as f32 * line_h;
            let bottom = (top + line_h).min(tf.bounds_pt.bottom.max(top + line_h));
            TextLineSummary {
                line_index: idx as u32,
                text: line.to_string(),
                left_pt: tf.bounds_pt.left,
                top_pt: top,
                right_pt: tf.bounds_pt.right,
                bottom_pt: bottom,
                baseline_pt: top + font_size * 0.85,
                char_bounds: Vec::new(),
            }
        })
        .collect()
}

fn detail_text_frame(tf: &TextFrameNode, font_atlas: &FontAtlas) -> TextNodeDetail {
    let alignment_code = match tf.alignment {
        TextAlignment::Left => 0,
        TextAlignment::Center => 1,
        TextAlignment::Right => 2,
        TextAlignment::Justify => 3,
    };
    let col = tf.column_bounds_pt.unwrap_or(tf.bounds_pt);
    let ro_reason = tf.read_only_reason().map(str::to_string);
    let comb = tf.text_matrix_before.concat(tf.ctm_before);
    let rotation_deg =
        crate::scene::pdf_visual_baseline_angle_deg(comb, tf.page_crop_box, tf.page_rotate_deg);
    let lines = build_text_line_summaries(tf);
    let runs = tf
        .runs
        .iter()
        .filter(|r| r.end_char > r.start_char)
        .map(|r| TextRunSummary {
            start_char: r.start_char as u32,
            end_char: r.end_char as u32,
            font_family: display_font_family(font_atlas, &r.font_key),
            font_key: r.font_key.to_string(),
            font_size_pt: r.font_size_pt,
            color_argb: r.color_argb,
            is_bold: r.is_bold,
            is_italic: r.is_italic,
            is_underline: r.is_underline,
            is_strikethrough: r.is_strikethrough,
            highlight_color_argb: r.highlight_color_argb,
            char_spacing_pt: r.char_spacing_pt,
        })
        .collect();
    TextNodeDetail {
        id: tf.id.clone(),
        page_index: tf.page_index,
        alignment: alignment_code,
        wrap_width_pt: tf.wrap_width_pt,
        leading_pt: tf.leading_pt,
        line_count: lines.len().max(1) as u32,
        mcid: tf.mcid,
        structure_tag: tf.structure_tag.clone(),
        column_left_pt: col.left,
        column_right_pt: col.right,
        rotation_deg,
        is_read_only: ro_reason.is_some(),
        read_only_reason: ro_reason,
        lines,
        highlight_color_argb: tf.highlight_color_argb,
        is_underline: all_non_empty_runs(tf, |r| r.is_underline),
        is_strikethrough: all_non_empty_runs(tf, |r| r.is_strikethrough),
        char_spacing_pt: first_nonzero_char_spacing(tf),
        runs,
    }
}

fn collect_text_blocks(
    group: &GroupNode,
    page_width_pt: f32,
    page_height_pt: f32,
    font_atlas: &FontAtlas,
    out: &mut Vec<TextBlockRecord>,
) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) => {
                if tf.text.trim().is_empty() || tf.is_invisible() {
                    continue;
                }
                out.push(TextBlockRecord {
                    summary: summarize_text_frame(tf, page_width_pt, page_height_pt, font_atlas),
                    detail: detail_text_frame(tf, font_atlas),
                });
            }
            SceneNode::Group(sub) => {
                collect_text_blocks(sub, page_width_pt, page_height_pt, font_atlas, out)
            }
            _ => {}
        }
    }
}

fn collect_text_details(group: &GroupNode, font_atlas: &FontAtlas, out: &mut Vec<TextNodeDetail>) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::TextFrame(tf) => {
                if tf.text.trim().is_empty() || tf.is_invisible() {
                    continue;
                }
                out.push(detail_text_frame(tf, font_atlas));
            }
            SceneNode::Group(sub) => collect_text_details(sub, font_atlas, out),
            _ => {}
        }
    }
}

fn collect_vector_summaries(
    group: &GroupNode,
    page_index: usize,
    out: &mut Vec<VectorNodeSummary>,
) {
    for child in &group.children {
        match child.as_ref() {
            SceneNode::VectorPath(vp) => {
                out.push(VectorNodeSummary {
                    id: vp.id.clone(),
                    page_index,
                    left_pt: vp.bounds_pt.left,
                    top_pt: vp.bounds_pt.top,
                    right_pt: vp.bounds_pt.right,
                    bottom_pt: vp.bounds_pt.bottom,
                    fill_color_argb: vp.fill_color_argb,
                    stroke_color_argb: vp.stroke_color_argb,
                    stroke_width_pt: vp.stroke_width_pt,
                });
            }
            SceneNode::Group(sub) => collect_vector_summaries(sub, page_index, out),
            _ => {}
        }
    }
}

fn flow_positions_differ(a: &PageScene, b: &PageScene, exclude_id: &str) -> bool {
    let mut map_a: HashMap<&str, f32> = HashMap::new();
    fn gather<'a>(g: &'a GroupNode, exclude_id: &str, out: &mut HashMap<&'a str, f32>) {
        for c in &g.children {
            match c.as_ref() {
                SceneNode::TextFrame(tf) if tf.id != exclude_id => {
                    out.insert(tf.id.as_str(), tf.flow_dy_pt);
                }
                SceneNode::Group(sub) => gather(sub, exclude_id, out),
                _ => {}
            }
        }
    }
    gather(&a.root, exclude_id, &mut map_a);
    let mut map_b: HashMap<&str, f32> = HashMap::new();
    gather(&b.root, exclude_id, &mut map_b);
    if map_a.len() != map_b.len() {
        return true;
    }
    map_a.iter().any(|(k, va)| {
        map_b
            .get(k)
            .map(|vb| (va - vb).abs() > 0.25)
            .unwrap_or(true)
    })
}

#[cfg(test)]
mod char_bounds_tests {
    use super::*;
    use crate::scene::pdf_point_to_visual;

    fn build_pdf_with_crop_and_rotate(
        crop_box: [f32; 4],
        rotate_deg: i32,
        stream: &[u8],
    ) -> Vec<u8> {
        let mut pdf = Vec::new();
        pdf.extend_from_slice(b"%PDF-1.4\n");
        let mut offsets = vec![0usize];

        let mut push_obj = |body: &[u8]| {
            offsets.push(pdf.len());
            pdf.extend_from_slice(body);
        };

        push_obj(b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        push_obj(b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        let page_obj = format!(
            "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /CropBox [{} {} {} {}] /Rotate {} /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>\nendobj\n",
            crop_box[0], crop_box[1], crop_box[2], crop_box[3], rotate_deg
        );
        push_obj(page_obj.as_bytes());
        let mut stream_obj =
            format!("4 0 obj\n<< /Length {} >>\nstream\n", stream.len()).into_bytes();
        stream_obj.extend_from_slice(stream);
        stream_obj.extend_from_slice(b"\nendstream\nendobj\n");
        push_obj(&stream_obj);
        push_obj(b"5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");

        let xref_offset = pdf.len();
        let count = offsets.len();
        pdf.extend_from_slice(format!("xref\n0 {count}\n0000000000 65535 f \n").as_bytes());
        for off in &offsets[1..] {
            pdf.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
        }
        pdf.extend_from_slice(
            format!("trailer\n<< /Size {count} /Root 1 0 R >>\nstartxref\n{xref_offset}\n%%EOF\n")
                .as_bytes(),
        );
        pdf
    }

    #[test]
    fn text_line_summary_char_bounds_respect_crop_box_and_rotations() {
        let crop = [50.0, 60.0, 550.0, 740.0];
        let stream = b"BT /F1 12 Tf 120 680 Td (Hello World) Tj ET";
        for rot in [0, 90, 180, 270] {
            let pdf = build_pdf_with_crop_and_rotate(crop, rot, stream);
            let mut session = PdfSession::open(Arc::new(pdf), None).expect("open pdf");
            let details = session.list_text_node_details(0).expect("list details");
            assert_eq!(details.len(), 1, "expected 1 text node for rot={rot}");
            let line = &details[0].lines[0];
            assert_eq!(line.text, "Hello World");
            assert_eq!(
                line.char_bounds.len(),
                line.text.chars().count(),
                "char_bounds length must match scalar count for rot={rot}"
            );

            // Verify first glyph origin aligns with pdf_point_to_visual(120, 680, crop, rot)
            let (vx0, vy0) = pdf_point_to_visual(120.0, 680.0, crop, rot);
            let first = line.char_bounds[0];
            assert!(
                vx0 >= first.left - 15.0 && vx0 <= first.right + 15.0,
                "first char X mismatch for rot={rot}: expected near {vx0}, got {:?}",
                first
            );
            assert!(
                vy0 >= first.top - 15.0 && vy0 <= first.bottom + 15.0,
                "first char Y mismatch for rot={rot}: expected near {vy0}, got {:?}",
                first
            );

            // Verify non-space characters have positive width and height and progress monotonically
            let last = line.char_bounds[line.char_bounds.len() - 1];
            match rot {
                0 => {
                    assert!(first.left < last.left, "rot=0 should advance left->right");
                    assert!(
                        (first.left - (120.0 - crop[0])).abs() < 1.5,
                        "rot=0 should subtract CropBox.left"
                    );
                }
                90 => {
                    assert!(first.top < last.top, "rot=90 should advance top->bottom");
                }
                180 => {
                    assert!(
                        first.right > last.right,
                        "rot=180 should advance right->left"
                    );
                }
                270 => {
                    assert!(
                        first.bottom > last.bottom,
                        "rot=270 should advance bottom->top"
                    );
                }
                _ => unreachable!(),
            }
        }
    }

    #[test]
    fn text_line_summary_char_bounds_synthesize_gap_spaces() {
        let crop = [0.0, 0.0, 612.0, 792.0];
        let stream = b"BT /F1 12 Tf 72 700 Td (Alpha) Tj 60 0 Td (Beta) Tj ET";
        let pdf = build_pdf_with_crop_and_rotate(crop, 0, stream);
        let mut session = PdfSession::open(Arc::new(pdf), None).expect("open pdf");
        let details = session.list_text_node_details(0).expect("list details");
        assert!(!details.is_empty());
        for detail in &details {
            for line in &detail.lines {
                assert_eq!(line.char_bounds.len(), line.text.chars().count());
                for rect in &line.char_bounds {
                    assert!(rect.left.is_finite() && rect.top.is_finite());
                    assert!(rect.right.is_finite() && rect.bottom.is_finite());
                    assert!(rect.right >= rect.left);
                    assert!(rect.bottom >= rect.top);
                }
            }
        }
    }

    #[test]
    fn compute_original_char_bounds_matches_shaper_trm_across_edge_cases() {
        use crate::scene::{GlyphBytes, GlyphText, OriginalGlyphToken};
        use crate::text::shaper::OriginalTokenTrm;

        let crop = [0.0, 0.0, 612.0, 792.0];
        let stream = b"BT /F1 12 Tf 100 650 Td (Afi) Tj ET";
        let base_pdf = build_pdf_with_crop_and_rotate(crop, 0, stream);
        let mut session = PdfSession::open(Arc::new(base_pdf), None).expect("open pdf");
        let scene = session.ensure_page_scene(0).expect("scene");
        let base_tf = scene
            .root
            .children
            .iter()
            .find_map(|n| match n.as_ref() {
                SceneNode::TextFrame(tf) => Some((**tf).clone()),
                _ => None,
            })
            .expect("parsed TextFrameNode");

        let make_frame = |rot: i32, horiz_scale_pct: f32, with_span: bool| -> TextFrameNode {
            let mut tf = base_tf.clone();
            tf.page_crop_box = crop;
            tf.page_rotate_deg = rot;
            tf.text_state_after.horiz_scale_pct = horiz_scale_pct;
            if with_span {
                let mut span = tf.op_spans[0].clone();
                let mut ts = (*span.text_state_after).clone();
                ts.horiz_scale_pct = horiz_scale_pct;
                span.text_state_after = Arc::new(ts);
                tf.op_spans = Arc::new(vec![span]);
            } else {
                tf.op_spans = Arc::new(Vec::new());
            }
            tf.original_tokens = Arc::new(vec![
                OriginalGlyphToken {
                    char_index: 0,
                    text: GlyphText::from("A"),
                    raw_code: b'A' as u32,
                    raw_bytes: GlyphBytes::from_slice(b"A"),
                    op_span_index: 0,
                    tx_before: 0.0,
                    tx_advance: 8.0,
                    pdf_width_1000: 667.0,
                    tj_adjust_1000: 0.0,
                    display_only: false,
                },
                OriginalGlyphToken {
                    char_index: 1,
                    text: GlyphText::from("fi"),
                    raw_code: 0xFB01,
                    raw_bytes: GlyphBytes::from_slice(&[0x01]),
                    op_span_index: 0,
                    tx_before: 8.0,
                    tx_advance: 16.0,
                    pdf_width_1000: 1333.0,
                    tj_adjust_1000: 0.0,
                    display_only: false,
                },
            ]);
            tf
        };

        for (rot, horiz_scale_pct, with_span) in [
            (0, 100.0, true),
            (0, 2.0, true),     // below 5% horizontal scale clamp
            (0, 100.0, false),  // missing op_spans fallback
            (90, 100.0, true),  // rotated page
            (180, 100.0, true), // rotated page
            (270, 1.0, false),  // rotated + clamped + missing op_spans
        ] {
            let tf = make_frame(rot, horiz_scale_pct, with_span);
            let boxes = compute_original_char_bounds(&tf, 3, 0.5);
            assert_eq!(boxes.len(), 3);
            let single_trm = OriginalTokenTrm::for_token(&tf, &tf.original_tokens[0], 0.5);
            let (_, _, expected_0) =
                single_trm.part_trm_and_bounds(0, 1, tf.page_crop_box, tf.page_rotate_deg);
            assert_eq!(boxes[0], Some(expected_0));

            let multi_trm = OriginalTokenTrm::for_token(&tf, &tf.original_tokens[1], 0.5);
            let (_, _, expected_1) =
                multi_trm.part_trm_and_bounds(0, 2, tf.page_crop_box, tf.page_rotate_deg);
            let (_, _, expected_2) =
                multi_trm.part_trm_and_bounds(1, 2, tf.page_crop_box, tf.page_rotate_deg);
            assert_eq!(boxes[1], Some(expected_1));
            assert_eq!(boxes[2], Some(expected_2));
            if horiz_scale_pct < 5.0 {
                let expected_a = tf.text_state_after.font_size_pt * 0.05;
                assert!((single_trm.tok_font_mat.a - expected_a).abs() < 1e-5);
            }
            if !with_span {
                // Fallback font size 0.5 must be clamped to 1.0.
                assert!((single_trm.eff_font_size_pt - 1.0).abs() < 1e-5);
            }
        }
    }
}

#[cfg(test)]
mod tests;
