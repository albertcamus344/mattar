use std::fs::File;
use std::sync::{Arc, Mutex};

use mattar_core::pdf::compiler::LayerPreviewPdfs;
use mattar_core::scene::{PdfRect, TextAlignment};
use mattar_core::session::CompiledPagePreview;
use mattar_core::{
    AddTextRequest, AddedTextResult, ByteSource, CompiledSaveOutput, InlineStylePatch,
    MutationFrame, PdfError, PdfSession, SaveMode, TextBlockRecord, TextLineSummary,
    TextNodeDetail, TextNodeSummary, TextRunSummary, VectorNodeSummary,
};
use memmap2::Mmap;

uniffi::setup_scaffolding!();

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiPdfError {
    #[error("Invalid PDF: {msg}")]
    InvalidPdf { msg: String },
    #[error("Page out of bounds: {index}")]
    PageOutOfBounds { index: i32 },
    #[error("Node not found: {node_id}")]
    NodeNotFound { node_id: String },
    #[error("Read-only complex script: {msg}")]
    ReadOnlyScript { msg: String },
    #[error("Layout collision: {msg}")]
    LayoutCollision { msg: String },
    #[error("Internal error: {msg}")]
    Internal { msg: String },
    #[error("{msg}")]
    Unsupported { msg: String },
}

impl From<PdfError> for FfiPdfError {
    fn from(value: PdfError) -> Self {
        match value {
            PdfError::InvalidPdf(msg) => FfiPdfError::InvalidPdf { msg },
            PdfError::PageOutOfBounds(index) => FfiPdfError::PageOutOfBounds {
                index: index as i32,
            },
            PdfError::NodeNotFound(node_id) => FfiPdfError::NodeNotFound { node_id },
            PdfError::ReadOnlyScript(msg) => FfiPdfError::ReadOnlyScript { msg },
            PdfError::LayoutCollision(msg) => FfiPdfError::LayoutCollision { msg },
            PdfError::Io(msg) => FfiPdfError::Internal { msg },
            PdfError::Unsupported(msg) => FfiPdfError::Unsupported { msg },
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTextNode {
    pub id: String,
    pub page_index: i32,
    pub text: String,
    pub left_pt: f32,
    pub top_pt: f32,
    pub right_pt: f32,
    pub bottom_pt: f32,
    pub page_width_pt: f32,
    pub page_height_pt: f32,
    pub font_key: String,
    pub font_family: String,
    pub font_size_pt: f32,
    pub color_argb: i32,
    pub is_bold: bool,
    pub is_italic: bool,
    pub is_underline: bool,
    pub is_strikethrough: bool,
    pub highlight_color_argb: Option<i32>,
    pub char_spacing_pt: f32,
    pub leading_pt: f32,
}

impl From<TextNodeSummary> for FfiTextNode {
    fn from(n: TextNodeSummary) -> Self {
        Self {
            id: n.id,
            page_index: n.page_index as i32,
            text: n.text,
            left_pt: n.left_pt,
            top_pt: n.top_pt,
            right_pt: n.right_pt,
            bottom_pt: n.bottom_pt,
            page_width_pt: n.page_width_pt,
            page_height_pt: n.page_height_pt,
            font_key: n.font_key,
            font_family: n.font_family,
            font_size_pt: n.font_size_pt,
            color_argb: n.color_argb as i32,
            is_bold: n.is_bold,
            is_italic: n.is_italic,
            is_underline: n.is_underline,
            is_strikethrough: n.is_strikethrough,
            highlight_color_argb: n.highlight_color_argb.map(|c| c as i32),
            char_spacing_pt: n.char_spacing_pt,
            leading_pt: n.leading_pt,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiRect {
    pub left_pt: f32,
    pub top_pt: f32,
    pub right_pt: f32,
    pub bottom_pt: f32,
}

impl From<PdfRect> for FfiRect {
    fn from(r: PdfRect) -> Self {
        Self {
            left_pt: r.left,
            top_pt: r.top,
            right_pt: r.right,
            bottom_pt: r.bottom,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTextLineSummary {
    pub line_index: i32,
    pub text: String,
    pub left_pt: f32,
    pub top_pt: f32,
    pub right_pt: f32,
    pub bottom_pt: f32,
    pub baseline_pt: f32,
    pub char_bounds: Vec<FfiRect>,
}

impl From<TextLineSummary> for FfiTextLineSummary {
    fn from(l: TextLineSummary) -> Self {
        Self {
            line_index: l.line_index as i32,
            text: l.text,
            left_pt: l.left_pt,
            top_pt: l.top_pt,
            right_pt: l.right_pt,
            bottom_pt: l.bottom_pt,
            baseline_pt: l.baseline_pt,
            char_bounds: l.char_bounds.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTextRunSummary {
    pub start_char: i32,
    pub end_char: i32,
    pub font_key: String,
    pub font_family: String,
    pub font_size_pt: f32,
    pub color_argb: i32,
    pub is_bold: bool,
    pub is_italic: bool,
    pub is_underline: bool,
    pub is_strikethrough: bool,
    pub highlight_color_argb: Option<i32>,
    pub char_spacing_pt: f32,
}

impl From<TextRunSummary> for FfiTextRunSummary {
    fn from(r: TextRunSummary) -> Self {
        Self {
            start_char: r.start_char as i32,
            end_char: r.end_char as i32,
            font_key: r.font_key,
            font_family: r.font_family,
            font_size_pt: r.font_size_pt,
            color_argb: r.color_argb as i32,
            is_bold: r.is_bold,
            is_italic: r.is_italic,
            is_underline: r.is_underline,
            is_strikethrough: r.is_strikethrough,
            highlight_color_argb: r.highlight_color_argb.map(|c| c as i32),
            char_spacing_pt: r.char_spacing_pt,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTextBlock {
    pub summary: FfiTextNode,
    pub detail: FfiTextNodeDetail,
}

impl From<TextBlockRecord> for FfiTextBlock {
    fn from(r: TextBlockRecord) -> Self {
        Self {
            summary: r.summary.into(),
            detail: r.detail.into(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTextNodeDetail {
    pub id: String,
    pub page_index: i32,
    pub alignment: i32,
    pub wrap_width_pt: f32,
    pub leading_pt: f32,
    pub line_count: i32,
    pub mcid: Option<i32>,
    pub structure_tag: Option<String>,
    pub column_left_pt: f32,
    pub column_right_pt: f32,
    pub rotation_deg: f32,
    pub is_read_only: bool,
    pub read_only_reason: Option<String>,
    pub lines: Vec<FfiTextLineSummary>,
    pub highlight_color_argb: Option<i32>,
    pub is_underline: bool,
    pub is_strikethrough: bool,
    pub char_spacing_pt: f32,
    pub runs: Vec<FfiTextRunSummary>,
}

impl From<TextNodeDetail> for FfiTextNodeDetail {
    fn from(d: TextNodeDetail) -> Self {
        Self {
            id: d.id,
            page_index: d.page_index as i32,
            alignment: d.alignment as i32,
            wrap_width_pt: d.wrap_width_pt,
            leading_pt: d.leading_pt,
            line_count: d.line_count as i32,
            mcid: d.mcid,
            structure_tag: d.structure_tag,
            column_left_pt: d.column_left_pt,
            column_right_pt: d.column_right_pt,
            rotation_deg: d.rotation_deg,
            is_read_only: d.is_read_only,
            read_only_reason: d.read_only_reason,
            lines: d.lines.into_iter().map(Into::into).collect(),
            highlight_color_argb: d.highlight_color_argb.map(|c| c as i32),
            is_underline: d.is_underline,
            is_strikethrough: d.is_strikethrough,
            char_spacing_pt: d.char_spacing_pt,
            runs: d.runs.into_iter().map(Into::into).collect(),
        }
    }
}

/// Extracted vector path node metadata exposed to host UI layers for selection,
/// drag-to-move, recolor, and deletion via native `mattar-core`.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiVectorNode {
    pub id: String,
    pub page_index: i32,
    pub left_pt: f32,
    pub top_pt: f32,
    pub right_pt: f32,
    pub bottom_pt: f32,
    pub fill_color_argb: Option<i32>,
    pub stroke_color_argb: Option<i32>,
    pub stroke_width_pt: f32,
}

impl From<VectorNodeSummary> for FfiVectorNode {
    fn from(v: VectorNodeSummary) -> Self {
        Self {
            id: v.id,
            page_index: v.page_index as i32,
            left_pt: v.left_pt,
            top_pt: v.top_pt,
            right_pt: v.right_pt,
            bottom_pt: v.bottom_pt,
            fill_color_argb: v.fill_color_argb.map(|c| c as i32),
            stroke_color_argb: v.stroke_color_argb.map(|c| c as i32),
            stroke_width_pt: v.stroke_width_pt,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiAddTextRequest {
    pub page_index: i32,
    pub text: String,
    pub x_pt: f32,
    pub y_pt: f32,
    pub width_pt: f32,
    pub font_family: String,
    pub font_size_pt: f32,
    pub color_argb: i32,
    pub alignment: i32,
    pub bold: bool,
    pub italic: bool,
    pub underline: bool,
    pub strikethrough: bool,
    pub highlight_color_argb: Option<i32>,
    pub letter_spacing_pt: f32,
    pub line_spacing_scale: f32,
    pub timestamp_ms: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiAddedTextResult {
    pub node_id: String,
    pub frame: FfiMutationFrame,
}

impl From<AddedTextResult> for FfiAddedTextResult {
    fn from(r: AddedTextResult) -> Self {
        Self {
            node_id: r.node_id,
            frame: r.frame.into(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiMutationFrame {
    pub revision: i64,
    pub page_index: i32,
    pub dirty_mask: i32,
    /// Flat little-endian "MTRD" binary buffer read directly by Kotlin `DisplayListCodec`.
    pub display_list_bytes: Vec<u8>,
    pub can_undo: bool,
    pub can_redo: bool,
    pub needs_static_rebake: bool,
}

impl From<MutationFrame> for FfiMutationFrame {
    fn from(f: MutationFrame) -> Self {
        Self {
            revision: f.revision as i64,
            page_index: f.page_index as i32,
            dirty_mask: f.dirty_mask as i32,
            display_list_bytes: f.display_list_bytes,
            can_undo: f.can_undo,
            can_redo: f.can_redo,
            needs_static_rebake: f.needs_static_rebake,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiLayerPreviewPdfs {
    /// 1-page scratch PDF containing static content beneath the active node.
    pub underlay_pdf: Vec<u8>,
    /// Optional 1-page transparent overlay PDF for content painted above the active node.
    pub overlay_pdf: Option<Vec<u8>>,
}

impl From<LayerPreviewPdfs> for FfiLayerPreviewPdfs {
    fn from(s: LayerPreviewPdfs) -> Self {
        Self {
            underlay_pdf: s.underlay_pdf,
            overlay_pdf: s.overlay_pdf,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPagePreview {
    pub revision: i64,
    pub page_index: i32,
    pub pdf_bytes: Vec<u8>,
}

impl From<CompiledPagePreview> for FfiPagePreview {
    fn from(p: CompiledPagePreview) -> Self {
        Self {
            revision: p.revision as i64,
            page_index: p.page_index as i32,
            pdf_bytes: p.pdf_bytes,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiRedactionResult {
    pub frame: FfiMutationFrame,
    pub stripped_node_count: i32,
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum FfiSaveMode {
    Incremental,
    FullOptimize,
}

impl From<FfiSaveMode> for SaveMode {
    fn from(m: FfiSaveMode) -> Self {
        match m {
            FfiSaveMode::Incremental => SaveMode::Incremental,
            FfiSaveMode::FullOptimize => SaveMode::FullOptimize,
        }
    }
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum FfiCompiledSave {
    NoChange,
    IncrementalDelta { delta_bytes: Vec<u8> },
    FullDocument { pdf_bytes: Vec<u8> },
}

impl From<CompiledSaveOutput> for FfiCompiledSave {
    fn from(output: CompiledSaveOutput) -> Self {
        match output {
            CompiledSaveOutput::NoChange => FfiCompiledSave::NoChange,
            CompiledSaveOutput::IncrementalDelta(delta_bytes) => {
                FfiCompiledSave::IncrementalDelta { delta_bytes }
            }
            CompiledSaveOutput::FullDocument(pdf_bytes) => {
                FfiCompiledSave::FullDocument { pdf_bytes }
            }
        }
    }
}

/// Read-only memory-mapped byte source backed by `memmap2::Mmap`.
struct MmapByteSource(Mmap);

impl ByteSource for MmapByteSource {
    fn len(&self) -> usize {
        self.0.len()
    }

    fn as_slice(&self) -> &[u8] {
        &self.0
    }
}

/// Thread-safe UniFFI handle wrapping `PdfSession` for Android/iOS/Desktop hosts.
#[derive(uniffi::Object)]
pub struct MattarDocumentHandle {
    session: Mutex<PdfSession>,
}

#[uniffi::export]
impl MattarDocumentHandle {
    #[uniffi::constructor]
    pub fn open_bytes(pdf_bytes: Vec<u8>) -> Result<Arc<Self>, FfiPdfError> {
        let source = Arc::new(pdf_bytes);
        let session = PdfSession::open(source, None)?;
        Ok(Arc::new(Self {
            session: Mutex::new(session),
        }))
    }

    #[uniffi::constructor]
    pub fn open_file(path: String) -> Result<Arc<Self>, FfiPdfError> {
        let file = File::open(&path).map_err(|err| FfiPdfError::Internal {
            msg: format!("Failed to open PDF file '{path}': {err}"),
        })?;
        let metadata = file.metadata().map_err(|err| FfiPdfError::Internal {
            msg: format!("Failed to read metadata for '{path}': {err}"),
        })?;
        if metadata.len() == 0 {
            return Err(FfiPdfError::InvalidPdf {
                msg: format!("PDF file '{path}' is empty"),
            });
        }
        // SAFETY: The mapping is strictly read-only, zero-length files are rejected above,
        // and Mattar writes edits via atomic temp-file replacement (`Files.move`) rather than
        // mutating an open mapped file in place. However, external processes modifying or
        // truncating the underlying file while mapped remains undefined behavior (SIGBUS or
        // torn reads) under POSIX mmap semantics.
        let mmap = unsafe { Mmap::map(&file) }.map_err(|err| FfiPdfError::Internal {
            msg: format!("Failed to memory-map PDF file '{path}': {err}"),
        })?;
        let source: Arc<dyn ByteSource> = Arc::new(MmapByteSource(mmap));
        let session = PdfSession::open(source, None)?;
        Ok(Arc::new(Self {
            session: Mutex::new(session),
        }))
    }

    pub fn fork_for_edit(&self) -> Result<Arc<Self>, FfiPdfError> {
        let session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(Arc::new(Self {
            session: Mutex::new(session.fork_for_edit()),
        }))
    }

    pub fn page_count(&self) -> i32 {
        self.session
            .lock()
            .map(|s| s.page_count() as i32)
            .unwrap_or(0)
    }

    pub fn list_text_nodes(&self, page_index: i32) -> Result<Vec<FfiTextNode>, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .list_text_nodes(page_index.max(0) as usize)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_text_nodes_reading_order(
        &self,
        page_index: i32,
    ) -> Result<Vec<FfiTextNode>, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .list_text_nodes_reading_order(page_index.max(0) as usize)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn extract_page_text(&self, page_index: i32) -> Result<String, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session.extract_page_text(page_index.max(0) as usize)?)
    }

    pub fn extract_all_text(&self) -> Result<Vec<String>, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session.extract_all_text()?)
    }

    pub fn add_text_node(
        &self,
        request: FfiAddTextRequest,
    ) -> Result<FfiAddedTextResult, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        let alignment = match request.alignment {
            1 => TextAlignment::Center,
            2 => TextAlignment::Right,
            3 => TextAlignment::Justify,
            _ => TextAlignment::Left,
        };
        Ok(session
            .add_text_node(AddTextRequest {
                page_index: request.page_index.max(0) as usize,
                text: request.text,
                x_pt: request.x_pt,
                y_pt: request.y_pt,
                width_pt: request.width_pt,
                font_family: request.font_family,
                font_size_pt: request.font_size_pt,
                color_argb: request.color_argb as u32,
                alignment,
                bold: request.bold,
                italic: request.italic,
                underline: request.underline,
                strikethrough: request.strikethrough,
                highlight_color_argb: request.highlight_color_argb.map(|c| c as u32),
                letter_spacing_pt: request.letter_spacing_pt,
                line_spacing_scale: request.line_spacing_scale,
                timestamp_ms: request.timestamp_ms.max(0) as u64,
            })?
            .into())
    }

    pub fn list_text_node_details(
        &self,
        page_index: i32,
    ) -> Result<Vec<FfiTextNodeDetail>, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .list_text_node_details(page_index.max(0) as usize)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_text_blocks(
        &self,
        page_index: i32,
        reading_order: bool,
    ) -> Result<Vec<FfiTextBlock>, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .list_text_blocks(page_index.max(0) as usize, reading_order)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn extract_all_text_blocks(
        &self,
        reading_order: bool,
    ) -> Result<Vec<FfiTextBlock>, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .extract_all_text_blocks(reading_order)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_vector_nodes(&self, page_index: i32) -> Result<Vec<FfiVectorNode>, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .list_vector_nodes(page_index.max(0) as usize)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn recolor_vector_node(
        &self,
        page_index: i32,
        node_id: String,
        fill_argb: Option<i32>,
        stroke_argb: Option<i32>,
        stroke_width_pt: Option<f32>,
        timestamp_ms: i64,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .recolor_vector_node(
                page_index.max(0) as usize,
                &node_id,
                fill_argb.map(|c| c as u32),
                stroke_argb.map(|c| c as u32),
                stroke_width_pt,
                timestamp_ms.max(0) as u64,
            )?
            .into())
    }

    pub fn promote_node(
        &self,
        page_index: i32,
        node_id: String,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .promote_node(page_index.max(0) as usize, &node_id)?
            .into())
    }

    pub fn reset_text_node(
        &self,
        page_index: i32,
        node_id: String,
        timestamp_ms: i64,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .reset_text_node(
                page_index.max(0) as usize,
                &node_id,
                timestamp_ms.max(0) as u64,
            )?
            .into())
    }

    pub fn build_layer_preview_pdfs(
        &self,
        page_index: i32,
    ) -> Result<FfiLayerPreviewPdfs, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .build_layer_preview_pdfs(page_index.max(0) as usize)?
            .into())
    }

    pub fn set_selection(
        &self,
        page_index: i32,
        node_id: String,
        caret_index: i32,
        selection_start: Option<i32>,
        selection_end: Option<i32>,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        let range = match (selection_start, selection_end) {
            (Some(s), Some(e)) => Some((s.max(0) as usize, e.max(0) as usize)),
            _ => None,
        };
        Ok(session
            .set_selection(
                page_index.max(0) as usize,
                &node_id,
                caret_index.max(0) as usize,
                range,
            )?
            .into())
    }

    #[allow(clippy::too_many_arguments)]
    pub fn replace_text(
        &self,
        page_index: i32,
        node_id: String,
        new_text: String,
        caret_index: i32,
        selection_start: Option<i32>,
        selection_end: Option<i32>,
        timestamp_ms: i64,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        let range = match (selection_start, selection_end) {
            (Some(s), Some(e)) => Some((s.max(0) as usize, e.max(0) as usize)),
            _ => None,
        };
        Ok(session
            .replace_text(
                page_index.max(0) as usize,
                &node_id,
                new_text,
                caret_index.max(0) as usize,
                range,
                timestamp_ms.max(0) as u64,
            )?
            .into())
    }

    #[allow(clippy::too_many_arguments)]
    pub fn apply_inline_style(
        &self,
        page_index: i32,
        node_id: String,
        start_char: i32,
        end_char: i32,
        bold: Option<bool>,
        italic: Option<bool>,
        underline: Option<bool>,
        strikethrough: Option<bool>,
        color_argb: Option<i32>,
        font_size_pt: Option<f32>,
        font_family: Option<String>,
        highlight_color_argb: Option<i32>,
        clear_highlight: bool,
        char_spacing_pt: Option<f32>,
        leading_pt: Option<f32>,
        timestamp_ms: i64,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        let hl_opt = if clear_highlight {
            Some(None)
        } else {
            highlight_color_argb.map(|c| c as u32).map(Some)
        };
        let patch = InlineStylePatch {
            bold,
            italic,
            underline,
            strikethrough,
            color_argb: color_argb.map(|c| c as u32),
            font_size_pt,
            font_family: font_family.as_deref(),
            highlight_color_argb: hl_opt,
            char_spacing_pt,
            leading_pt,
        };
        Ok(session
            .apply_inline_style(
                page_index.max(0) as usize,
                &node_id,
                start_char.max(0) as usize,
                end_char.max(0) as usize,
                &patch,
                timestamp_ms.max(0) as u64,
            )?
            .into())
    }

    #[allow(clippy::too_many_arguments)]
    pub fn transform_node(
        &self,
        page_index: i32,
        node_id: String,
        dx_pt: f32,
        dy_pt: f32,
        scale_x: f32,
        scale_y: f32,
        timestamp_ms: i64,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .transform_node(
                page_index.max(0) as usize,
                &node_id,
                dx_pt,
                dy_pt,
                scale_x,
                scale_y,
                timestamp_ms.max(0) as u64,
            )?
            .into())
    }

    pub fn resize_text_box_width(
        &self,
        page_index: i32,
        node_id: String,
        new_width_pt: f32,
        timestamp_ms: i64,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .resize_text_box_width(
                page_index.max(0) as usize,
                &node_id,
                new_width_pt,
                timestamp_ms.max(0) as u64,
            )?
            .into())
    }

    pub fn resize_text_box_from_left(
        &self,
        page_index: i32,
        node_id: String,
        delta_x_pt: f32,
        new_width_pt: f32,
        timestamp_ms: i64,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .resize_text_box_from_left(
                page_index.max(0) as usize,
                &node_id,
                delta_x_pt,
                new_width_pt,
                timestamp_ms.max(0) as u64,
            )?
            .into())
    }

    pub fn check_text_collision(
        &self,
        page_index: i32,
        node_id: String,
    ) -> Result<Option<String>, FfiPdfError> {
        let session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session.check_text_collision(page_index.max(0) as usize, &node_id))
    }

    pub fn set_text_alignment(
        &self,
        page_index: i32,
        node_id: String,
        alignment: i32,
        timestamp_ms: i64,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        let mapped = match alignment {
            1 => TextAlignment::Center,
            2 => TextAlignment::Right,
            3 => TextAlignment::Justify,
            _ => TextAlignment::Left,
        };
        Ok(session
            .set_text_alignment(
                page_index.max(0) as usize,
                &node_id,
                mapped,
                timestamp_ms.max(0) as u64,
            )?
            .into())
    }

    pub fn delete_node(
        &self,
        page_index: i32,
        node_id: String,
        timestamp_ms: i64,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .delete_node(
                page_index.max(0) as usize,
                &node_id,
                timestamp_ms.max(0) as u64,
            )?
            .into())
    }

    pub fn rotate_node(
        &self,
        page_index: i32,
        node_id: String,
        delta_degrees: f32,
        timestamp_ms: i64,
    ) -> Result<FfiMutationFrame, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .rotate_node(
                page_index.max(0) as usize,
                &node_id,
                delta_degrees,
                timestamp_ms.max(0) as u64,
            )?
            .into())
    }

    #[allow(clippy::too_many_arguments)]
    pub fn redact_region(
        &self,
        page_index: i32,
        left_pt: f32,
        top_pt: f32,
        right_pt: f32,
        bottom_pt: f32,
        fill_color_argb: i32,
        timestamp_ms: i64,
    ) -> Result<FfiRedactionResult, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        let rect = mattar_core::scene::PdfRect {
            left: left_pt,
            top: top_pt,
            right: right_pt,
            bottom: bottom_pt,
        };
        let (frame, stripped) = session.redact_region(
            page_index.max(0) as usize,
            rect,
            fill_color_argb as u32,
            timestamp_ms.max(0) as u64,
        )?;
        Ok(FfiRedactionResult {
            frame: frame.into(),
            stripped_node_count: stripped as i32,
        })
    }

    pub fn undo(&self) -> Result<Option<FfiMutationFrame>, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session.undo().map(Into::into))
    }

    pub fn check_text_edit_fidelity(
        &self,
        page_index: i32,
        node_id: String,
    ) -> Result<Option<String>, FfiPdfError> {
        let session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session.check_text_edit_fidelity(page_index.max(0) as usize, &node_id))
    }

    pub fn compile_preview_page(&self, page_index: i32) -> Result<FfiPagePreview, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session
            .compile_preview_page(page_index.max(0) as usize)?
            .into())
    }

    pub fn compile_save(&self, mode: FfiSaveMode) -> Result<Vec<u8>, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session.compile_save(mode.into())?)
    }

    pub fn compile_save_delta(&self, mode: FfiSaveMode) -> Result<FfiCompiledSave, FfiPdfError> {
        let mut session = self.session.lock().map_err(|_| FfiPdfError::Internal {
            msg: "Session mutex poisoned".to_string(),
        })?;
        Ok(session.compile_save_delta(mode.into())?.into())
    }
}

mod scanner_ffi;
pub use scanner_ffi::*;

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    fn unique_temp_path(label: &str) -> PathBuf {
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        std::env::temp_dir().join(format!(
            "mattar_ffi_{label}_{}_{nanos}.pdf",
            std::process::id()
        ))
    }

    fn sample_fixture_pdf(label: &str) -> PathBuf {
        let path = unique_temp_path(label);
        let stream =
            "BT /F1 12 Tf 1 0 0 1 72 720 Tm (Sample PDF text) Tj 0 -18 Td (Second line) Tj ET\n";
        let obj1 = "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n";
        let obj2 = "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n";
        let obj3 = "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>\nendobj\n";
        let obj4 = "4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n";
        let obj5 = format!(
            "5 0 obj\n<< /Length {} >>\nstream\n{stream}endstream\nendobj\n",
            stream.len()
        );
        // Include an untouched metadata object so the incremental delta stays smaller than the file.
        let padding = "x".repeat(2048);
        let obj6 = format!("6 0 obj\n<< /Title (Sample) /Subject ({padding}) >>\nendobj\n");
        let mut pdf = String::from("%PDF-1.4\n");
        let mut offsets = vec![0usize];
        for obj in [obj1, obj2, obj3, obj4, obj5.as_str(), obj6.as_str()] {
            offsets.push(pdf.len());
            pdf.push_str(obj);
        }
        let xref_offset = pdf.len();
        pdf.push_str("xref\n0 7\n0000000000 65535 f \n");
        for off in &offsets[1..] {
            pdf.push_str(&format!("{off:010} 00000 n \n"));
        }
        pdf.push_str(&format!(
            "trailer\n<< /Size 7 /Root 1 0 R /Info 6 0 R >>\nstartxref\n{xref_offset}\n%%EOF\n"
        ));
        std::fs::write(&path, pdf.as_bytes()).expect("write synthetic pdf");
        path
    }

    #[test]
    fn open_file_reads_valid_pdf_and_supports_fork_for_edit() {
        let fixture = sample_fixture_pdf("open_fork");
        let path = fixture.to_string_lossy().into_owned();
        let handle = MattarDocumentHandle::open_file(path).expect("open_file should succeed");
        let _ = std::fs::remove_file(&fixture);
        assert!(handle.page_count() >= 1);

        let nodes = handle
            .list_text_nodes(0)
            .expect("list_text_nodes should succeed");
        assert!(!nodes.is_empty());

        let forked = handle
            .fork_for_edit()
            .expect("fork_for_edit should share mapped ByteSource");
        assert_eq!(forked.page_count(), handle.page_count());
        let forked_nodes = forked
            .list_text_nodes(0)
            .expect("forked list_text_nodes should succeed");
        assert_eq!(forked_nodes.len(), nodes.len());
    }

    #[test]
    fn open_file_rejects_empty_file_as_invalid_pdf() {
        let path = unique_temp_path("empty");
        std::fs::write(&path, []).expect("create empty file");
        let result = MattarDocumentHandle::open_file(path.to_string_lossy().into_owned());
        let _ = std::fs::remove_file(&path);
        assert!(matches!(result, Err(FfiPdfError::InvalidPdf { .. })));
    }

    #[test]
    fn open_file_rejects_missing_file_as_internal_error() {
        let path = unique_temp_path("missing");
        let result = MattarDocumentHandle::open_file(path.to_string_lossy().into_owned());
        assert!(matches!(result, Err(FfiPdfError::Internal { .. })));
    }

    #[test]
    fn open_file_rejects_corrupt_file_as_invalid_pdf() {
        let path = unique_temp_path("corrupt");
        std::fs::write(&path, b"not a valid pdf file").expect("create corrupt file");
        let result = MattarDocumentHandle::open_file(path.to_string_lossy().into_owned());
        let _ = std::fs::remove_file(&path);
        assert!(matches!(result, Err(FfiPdfError::InvalidPdf { .. })));
    }

    #[test]
    fn compile_save_delta_returns_no_change_and_valid_incremental_delta() {
        let fixture = sample_fixture_pdf("save_delta");
        let original_bytes = std::fs::read(&fixture).expect("read sample pdf");
        let handle = MattarDocumentHandle::open_file(fixture.to_string_lossy().into_owned())
            .expect("open_file should succeed");
        let _ = std::fs::remove_file(&fixture);

        // Unmodified session returns NoChange.
        let clean = handle
            .compile_save_delta(FfiSaveMode::Incremental)
            .expect("clean compile_save_delta");
        assert!(matches!(clean, FfiCompiledSave::NoChange));

        // Mutate a text node and verify IncrementalDelta matches compile_save byte-for-byte.
        let nodes = handle.list_text_nodes(0).expect("list text nodes");
        let target = nodes
            .iter()
            .find(|n| n.text.is_ascii() && n.text.trim().len() >= 4)
            .expect("editable text node");
        handle
            .replace_text(
                0,
                target.id.clone(),
                "Delta".to_string(),
                5,
                None,
                None,
                1000,
            )
            .expect("replace_text");

        let delta_payload = handle
            .compile_save_delta(FfiSaveMode::Incremental)
            .expect("dirty compile_save_delta");
        let delta_bytes = match delta_payload {
            FfiCompiledSave::IncrementalDelta { delta_bytes } => delta_bytes,
            other => panic!("expected IncrementalDelta, got {other:?}"),
        };
        assert!(!delta_bytes.is_empty());
        assert!(delta_bytes.len() < original_bytes.len());

        let full_save = handle
            .compile_save(FfiSaveMode::Incremental)
            .expect("compile_save");
        let mut combined = Vec::with_capacity(original_bytes.len() + delta_bytes.len());
        combined.extend_from_slice(&original_bytes);
        combined.extend_from_slice(&delta_bytes);
        assert_eq!(combined, full_save);

        // Reopen combined PDF via FFI and verify edited text is present.
        let reopened = MattarDocumentHandle::open_bytes(combined).expect("reopen delta-saved PDF");
        let page0_text = reopened.extract_page_text(0).expect("extract page 0");
        assert!(page0_text.contains("Delta"));
    }
}
