use mattar_core::scanner::{
    self, DewarpStats, FingerRemovalStats, NeuralDewarpGrid, PageDetectResult, ScanFilterKind,
    ScanProcessResult, ScannerOptions, ScannerQuad,
};

use crate::FfiPdfError;

#[derive(Debug, Clone, Copy, uniffi::Record)]
pub struct FfiScannerQuad {
    pub tl_x: f32,
    pub tl_y: f32,
    pub tr_x: f32,
    pub tr_y: f32,
    pub br_x: f32,
    pub br_y: f32,
    pub bl_x: f32,
    pub bl_y: f32,
}

impl From<ScannerQuad> for FfiScannerQuad {
    fn from(q: ScannerQuad) -> Self {
        Self {
            tl_x: q.tl_x,
            tl_y: q.tl_y,
            tr_x: q.tr_x,
            tr_y: q.tr_y,
            br_x: q.br_x,
            br_y: q.br_y,
            bl_x: q.bl_x,
            bl_y: q.bl_y,
        }
    }
}

impl From<FfiScannerQuad> for ScannerQuad {
    fn from(q: FfiScannerQuad) -> Self {
        Self {
            tl_x: q.tl_x,
            tl_y: q.tl_y,
            tr_x: q.tr_x,
            tr_y: q.tr_y,
            br_x: q.br_x,
            br_y: q.br_y,
            bl_x: q.bl_x,
            bl_y: q.bl_y,
        }
    }
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum FfiScanFilterKind {
    Original,
    EnhancedColor,
    BwDocument,
    Grayscale,
    Whiteboard,
    WarmPaper,
}

impl From<FfiScanFilterKind> for ScanFilterKind {
    fn from(v: FfiScanFilterKind) -> Self {
        match v {
            FfiScanFilterKind::Original => ScanFilterKind::Original,
            FfiScanFilterKind::EnhancedColor => ScanFilterKind::EnhancedColor,
            FfiScanFilterKind::BwDocument => ScanFilterKind::BwDocument,
            FfiScanFilterKind::Grayscale => ScanFilterKind::Grayscale,
            FfiScanFilterKind::Whiteboard => ScanFilterKind::Whiteboard,
            FfiScanFilterKind::WarmPaper => ScanFilterKind::WarmPaper,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiScannerOptions {
    pub quad: FfiScannerQuad,
    pub rotation_deg: i32,
    pub filter: FfiScanFilterKind,
    pub clean_page: bool,
    pub clean_strength: f32,
    pub flatten_page: bool,
    pub flatten_strength: f32,
    pub remove_fingers: bool,
    pub max_output_long_edge: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPageDetectResult {
    pub quad: FfiScannerQuad,
    pub secondary_quad: Option<FfiScannerQuad>,
    pub confidence: f32,
    pub detected: bool,
    pub is_book_page: bool,
    pub is_double_page: bool,
}

impl From<PageDetectResult> for FfiPageDetectResult {
    fn from(r: PageDetectResult) -> Self {
        Self {
            quad: r.quad.into(),
            secondary_quad: r.secondary_quad.map(Into::into),
            confidence: r.confidence,
            detected: r.detected,
            is_book_page: r.is_book_page,
            is_double_page: r.is_double_page,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiLivePageDetectResult {
    pub detect: FfiPageDetectResult,
    pub sharpness: f32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiFingerRemovalStats {
    pub fingers_detected: bool,
    pub removed_area_pct: f32,
}

impl From<FingerRemovalStats> for FfiFingerRemovalStats {
    fn from(s: FingerRemovalStats) -> Self {
        Self {
            fingers_detected: s.fingers_detected,
            removed_area_pct: s.removed_area_pct,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiDewarpStats {
    pub applied: bool,
    pub curvature_score: f32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiNeuralDewarpGrid {
    pub grid_w: u32,
    pub grid_h: u32,
    /// Packed little-endian IEEE-754 `f32` coordinates (`grid_w * grid_h * 2 * 4` bytes)
    /// to avoid per-float boxing across UniFFI.
    pub coords_le_bytes: Vec<u8>,
}

impl FfiNeuralDewarpGrid {
    fn into_core(self) -> Result<NeuralDewarpGrid, String> {
        let gw = self.grid_w as usize;
        let gh = self.grid_h as usize;
        if gw < 2 || gh < 2 {
            return Err(format!(
                "Invalid neural dewarp grid dimensions {}x{}",
                self.grid_w, self.grid_h
            ));
        }
        let expected_bytes = gw
            .checked_mul(gh)
            .and_then(|n| n.checked_mul(8))
            .ok_or_else(|| "Neural dewarp grid dimensions overflow".to_string())?;
        if self.coords_le_bytes.len() != expected_bytes {
            return Err(format!(
                "Invalid neural dewarp grid byte length: expected {expected_bytes}, got {}",
                self.coords_le_bytes.len()
            ));
        }
        let mut coords = Vec::with_capacity(gw * gh * 2);
        for &c in self.coords_le_bytes.as_chunks::<4>().0 {
            let v = f32::from_le_bytes(c);
            if !v.is_finite() {
                return Err("Neural dewarp grid contains non-finite coordinate".to_string());
            }
            coords.push(v);
        }
        Ok(NeuralDewarpGrid {
            grid_w: self.grid_w,
            grid_h: self.grid_h,
            coords,
        })
    }
}

impl From<DewarpStats> for FfiDewarpStats {
    fn from(s: DewarpStats) -> Self {
        Self {
            applied: s.applied,
            curvature_score: s.curvature_score,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiScanProcessResult {
    pub width: u32,
    pub height: u32,
    pub rgba: Vec<u8>,
    pub finger_stats: FfiFingerRemovalStats,
    pub dewarp_stats: FfiDewarpStats,
}

impl From<ScanProcessResult> for FfiScanProcessResult {
    fn from(r: ScanProcessResult) -> Self {
        Self {
            width: r.width,
            height: r.height,
            rgba: r.rgba,
            finger_stats: r.finger_stats.into(),
            dewarp_stats: r.dewarp_stats.into(),
        }
    }
}

#[uniffi::export]
pub fn scanner_detect_page_quad_with_sharpness(
    luma: Vec<u8>,
    width: u32,
    height: u32,
    ml_quad: Option<FfiScannerQuad>,
    ml_confidence: f32,
    sharpness_quad: FfiScannerQuad,
) -> FfiLivePageDetectResult {
    let has_ml_quad = ml_quad.is_some();
    let detect_core =
        scanner::detect_page_quad(&luma, width, height, ml_quad.map(Into::into), ml_confidence);
    let target_quad = if !has_ml_quad && detect_core.detected {
        detect_core.quad
    } else {
        sharpness_quad.into()
    };
    let sharpness = scanner::measure_luma_sharpness(&luma, width, height, target_quad);
    FfiLivePageDetectResult {
        detect: detect_core.into(),
        sharpness,
    }
}

#[uniffi::export]
pub fn scanner_refine_quad_highres(
    luma: Vec<u8>,
    width: u32,
    height: u32,
    init_quad: FfiScannerQuad,
) -> FfiScannerQuad {
    scanner::refine_quad_highres(&luma, width, height, init_quad.into()).into()
}

#[uniffi::export]
pub fn scanner_process_page(
    rgba: Vec<u8>,
    width: u32,
    height: u32,
    options: FfiScannerOptions,
    neural_grid: Option<FfiNeuralDewarpGrid>,
) -> Result<FfiScanProcessResult, FfiPdfError> {
    let opts = ScannerOptions {
        quad: options.quad.into(),
        rotation_deg: options.rotation_deg,
        filter: options.filter.into(),
        clean_page: options.clean_page,
        clean_strength: options.clean_strength,
        flatten_page: options.flatten_page,
        flatten_strength: options.flatten_strength,
        remove_fingers: options.remove_fingers,
        max_output_long_edge: options.max_output_long_edge,
    };
    let core_grid = match neural_grid {
        Some(g) => Some(g.into_core().map_err(|msg| FfiPdfError::Internal { msg })?),
        None => None,
    };
    scanner::process_scan_page(rgba, width, height, &opts, None, core_grid.as_ref())
        .map(Into::into)
        .map_err(|msg| FfiPdfError::Internal { msg })
}

#[uniffi::export]
pub fn scanner_apply_tone_and_filter(
    rgba: Vec<u8>,
    width: u32,
    height: u32,
    clean_page: bool,
    clean_strength: f32,
    filter: FfiScanFilterKind,
) -> Result<Vec<u8>, FfiPdfError> {
    scanner::apply_tone_and_filter(
        rgba,
        width,
        height,
        clean_page,
        clean_strength,
        filter.into(),
    )
    .map_err(|msg| FfiPdfError::Internal { msg })
}
