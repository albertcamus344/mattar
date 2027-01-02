use std::sync::Arc;

use js_sys::Uint8Array;
use mattar_core::{InlineStylePatch, PdfSession, SaveMode};
use wasm_bindgen::prelude::*;

/// WebAssembly session wrapper exposing the exact same `mattar-core` scene graph and
/// flat binary "MTRD" display list buffer as a `Uint8Array`.
#[wasm_bindgen]
pub struct WasmPdfSession {
    session: PdfSession,
}

#[wasm_bindgen]
impl WasmPdfSession {
    #[wasm_bindgen(constructor)]
    pub fn open(pdf_bytes: &[u8]) -> Result<WasmPdfSession, JsValue> {
        let source = Arc::new(pdf_bytes.to_vec());
        let session =
            PdfSession::open(source, None).map_err(|e| JsValue::from_str(&e.to_string()))?;
        Ok(Self { session })
    }

    pub fn page_count(&self) -> u32 {
        self.session.page_count() as u32
    }

    pub fn hit_test(
        &mut self,
        page_index: u32,
        x_pt: f32,
        y_pt: f32,
    ) -> Result<Option<String>, JsValue> {
        self.session
            .hit_test(page_index as usize, x_pt, y_pt)
            .map_err(|e| JsValue::from_str(&e.to_string()))
    }

    pub fn set_selection(
        &mut self,
        page_index: u32,
        node_id: &str,
        caret_index: u32,
        sel_start: Option<u32>,
        sel_end: Option<u32>,
    ) -> Result<Uint8Array, JsValue> {
        let range = match (sel_start, sel_end) {
            (Some(s), Some(e)) => Some((s as usize, e as usize)),
            _ => None,
        };
        let frame = self
            .session
            .set_selection(page_index as usize, node_id, caret_index as usize, range)
            .map_err(|e| JsValue::from_str(&e.to_string()))?;
        Ok(Uint8Array::from(frame.display_list_bytes.as_slice()))
    }

    pub fn replace_text(
        &mut self,
        page_index: u32,
        node_id: &str,
        new_text: String,
        caret_index: u32,
        timestamp_ms: f64,
    ) -> Result<Uint8Array, JsValue> {
        let frame = self
            .session
            .replace_text(
                page_index as usize,
                node_id,
                new_text,
                caret_index as usize,
                None,
                timestamp_ms.max(0.0) as u64,
            )
            .map_err(|e| JsValue::from_str(&e.to_string()))?;
        Ok(Uint8Array::from(frame.display_list_bytes.as_slice()))
    }

    #[allow(clippy::too_many_arguments)]
    pub fn apply_inline_style(
        &mut self,
        page_index: u32,
        node_id: &str,
        start_char: u32,
        end_char: u32,
        bold: Option<bool>,
        italic: Option<bool>,
        underline: Option<bool>,
        strikethrough: Option<bool>,
        color_argb: Option<u32>,
        font_size_pt: Option<f32>,
        font_family: Option<String>,
        highlight_color_argb: Option<u32>,
        clear_highlight: bool,
        char_spacing_pt: Option<f32>,
        leading_pt: Option<f32>,
        timestamp_ms: f64,
    ) -> Result<Uint8Array, JsValue> {
        let hl_opt = if clear_highlight {
            Some(None)
        } else {
            highlight_color_argb.map(Some)
        };
        let patch = InlineStylePatch {
            bold,
            italic,
            underline,
            strikethrough,
            color_argb,
            font_size_pt,
            font_family: font_family.as_deref(),
            highlight_color_argb: hl_opt,
            char_spacing_pt,
            leading_pt,
        };
        let frame = self
            .session
            .apply_inline_style(
                page_index as usize,
                node_id,
                start_char as usize,
                end_char as usize,
                &patch,
                timestamp_ms.max(0.0) as u64,
            )
            .map_err(|e| JsValue::from_str(&e.to_string()))?;
        Ok(Uint8Array::from(frame.display_list_bytes.as_slice()))
    }

    pub fn extract_page_text(&mut self, page_index: u32) -> Result<String, JsValue> {
        self.session
            .extract_page_text(page_index as usize)
            .map_err(|e| JsValue::from_str(&e.to_string()))
    }

    pub fn build_underlay_pdf(&mut self, page_index: u32) -> Result<Uint8Array, JsValue> {
        let previews = self
            .session
            .build_layer_preview_pdfs(page_index as usize)
            .map_err(|e| JsValue::from_str(&e.to_string()))?;
        Ok(Uint8Array::from(previews.underlay_pdf.as_slice()))
    }

    pub fn build_overlay_pdf(&mut self, page_index: u32) -> Result<Option<Uint8Array>, JsValue> {
        let previews = self
            .session
            .build_layer_preview_pdfs(page_index as usize)
            .map_err(|e| JsValue::from_str(&e.to_string()))?;
        Ok(previews
            .overlay_pdf
            .map(|bytes| Uint8Array::from(bytes.as_slice())))
    }

    #[allow(clippy::too_many_arguments)]
    pub fn transform_node(
        &mut self,
        page_index: u32,
        node_id: &str,
        dx_pt: f32,
        dy_pt: f32,
        scale_x: f32,
        scale_y: f32,
        timestamp_ms: f64,
    ) -> Result<u32, JsValue> {
        let frame = self
            .session
            .transform_node(
                page_index as usize,
                node_id,
                dx_pt,
                dy_pt,
                scale_x,
                scale_y,
                timestamp_ms.max(0.0) as u64,
            )
            .map_err(|e| JsValue::from_str(&e.to_string()))?;
        Ok(frame.dirty_mask)
    }

    pub fn delete_node(
        &mut self,
        page_index: u32,
        node_id: &str,
        timestamp_ms: f64,
    ) -> Result<bool, JsValue> {
        let frame = self
            .session
            .delete_node(page_index as usize, node_id, timestamp_ms.max(0.0) as u64)
            .map_err(|e| JsValue::from_str(&e.to_string()))?;
        Ok(frame.needs_static_rebake)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn redact_region(
        &mut self,
        page_index: u32,
        left_pt: f32,
        top_pt: f32,
        right_pt: f32,
        bottom_pt: f32,
        fill_color_argb: u32,
        timestamp_ms: f64,
    ) -> Result<u32, JsValue> {
        let rect = mattar_core::scene::PdfRect {
            left: left_pt,
            top: top_pt,
            right: right_pt,
            bottom: bottom_pt,
        };
        let (_, stripped) = self
            .session
            .redact_region(
                page_index as usize,
                rect,
                fill_color_argb,
                timestamp_ms.max(0.0) as u64,
            )
            .map_err(|e| JsValue::from_str(&e.to_string()))?;
        Ok(stripped as u32)
    }

    pub fn undo(&mut self) -> Option<Uint8Array> {
        self.session
            .undo()
            .map(|f| Uint8Array::from(f.display_list_bytes.as_slice()))
    }

    pub fn redo(&mut self) -> Option<Uint8Array> {
        self.session
            .redo()
            .map(|f| Uint8Array::from(f.display_list_bytes.as_slice()))
    }

    pub fn compile_save(&mut self, incremental: bool) -> Result<Uint8Array, JsValue> {
        let mode = if incremental {
            SaveMode::Incremental
        } else {
            SaveMode::FullOptimize
        };
        let bytes = self
            .session
            .compile_save(mode)
            .map_err(|e| JsValue::from_str(&e.to_string()))?;
        Ok(Uint8Array::from(bytes.as_slice()))
    }
}
