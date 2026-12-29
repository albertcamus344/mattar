pub mod clean;
pub mod detect;
pub mod dewarp;
pub mod filters;
mod geometry;
pub mod inpaint;
pub mod quad;
pub mod warp;

/// Input buffer abstraction for scanner stages allowing zero-copy passthrough when given an
/// owned `Vec<u8>` while retaining backwards-compatible `&[u8]` / `&Vec<u8>` call sites.
pub trait RgbaInput {
    fn as_slice(&self) -> &[u8];
    fn into_vec(self) -> Vec<u8>;
}

impl RgbaInput for Vec<u8> {
    #[inline]
    fn as_slice(&self) -> &[u8] {
        Vec::as_slice(self)
    }

    #[inline]
    fn into_vec(self) -> Vec<u8> {
        self
    }
}

impl RgbaInput for &[u8] {
    #[inline]
    fn as_slice(&self) -> &[u8] {
        self
    }

    #[inline]
    fn into_vec(self) -> Vec<u8> {
        self.to_vec()
    }
}

impl RgbaInput for &Vec<u8> {
    #[inline]
    fn as_slice(&self) -> &[u8] {
        Vec::as_slice(self)
    }

    #[inline]
    fn into_vec(self) -> Vec<u8> {
        self.to_vec()
    }
}

impl<const N: usize> RgbaInput for &[u8; N] {
    #[inline]
    fn as_slice(&self) -> &[u8] {
        *self
    }

    #[inline]
    fn into_vec(self) -> Vec<u8> {
        self.to_vec()
    }
}

/// Returns a bounded worker count (capped at 4 for mobile efficiency) for row-parallel loops.
#[cfg(not(target_arch = "wasm32"))]
#[inline]
pub(crate) fn scanner_worker_count(rows: usize, min_rows_per_worker: usize) -> usize {
    if rows < min_rows_per_worker.saturating_mul(2) {
        return 1;
    }
    let avail = std::thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(1)
        .min(4);
    let max_useful = (rows / min_rows_per_worker.max(1)).max(1);
    avail.min(max_useful).max(1)
}

#[cfg(not(target_arch = "wasm32"))]
mod worker_pool {
    use std::sync::{Arc, Condvar, Mutex, OnceLock};

    /// Maximum total concurrent threads (calling thread + up to 3 persistent background workers).
    const MAX_BG_WORKERS: usize = 3;

    struct WorkerJob {
        invoke: unsafe fn(*mut ()),
        data: *mut (),
    }

    // SAFETY: `WorkerJob` is only created from an `F: FnOnce() + Send` slot and executed once on
    // a single worker thread before `run_scanner_tasks` returns.
    unsafe impl Send for WorkerJob {}

    struct PoolState {
        generation: u64,
        jobs: [Option<WorkerJob>; MAX_BG_WORKERS],
        remaining: usize,
        panicked: bool,
    }

    struct PoolShared {
        state: Mutex<PoolState>,
        work_available: Condvar,
        batch_done: Condvar,
    }

    struct ScannerWorkerPool {
        dispatch_lock: Mutex<()>,
        shared: Arc<PoolShared>,
        bg_workers: usize,
    }

    static SCANNER_POOL: OnceLock<ScannerWorkerPool> = OnceLock::new();

    fn pool() -> &'static ScannerWorkerPool {
        SCANNER_POOL.get_or_init(|| {
            let max_total = std::thread::available_parallelism()
                .map(|n| n.get())
                .unwrap_or(1)
                .min(MAX_BG_WORKERS + 1);
            let target_bg = max_total.saturating_sub(1);
            let shared = Arc::new(PoolShared {
                state: Mutex::new(PoolState {
                    generation: 0,
                    jobs: [None, None, None],
                    remaining: 0,
                    panicked: false,
                }),
                work_available: Condvar::new(),
                batch_done: Condvar::new(),
            });

            let mut spawned = 0usize;
            for worker_idx in 0..target_bg {
                let worker_shared = Arc::clone(&shared);
                let builder = std::thread::Builder::new().name(format!("mattar-scan-{worker_idx}"));
                if builder
                    .spawn(move || worker_loop(worker_idx, worker_shared))
                    .is_ok()
                {
                    spawned += 1;
                }
            }

            ScannerWorkerPool {
                dispatch_lock: Mutex::new(()),
                shared,
                bg_workers: spawned,
            }
        })
    }

    fn worker_loop(worker_idx: usize, shared: Arc<PoolShared>) {
        let mut last_gen = 0u64;
        loop {
            let job = {
                let mut state = shared.state.lock().unwrap_or_else(|e| e.into_inner());
                while state.generation == last_gen || state.jobs[worker_idx].is_none() {
                    state = shared
                        .work_available
                        .wait(state)
                        .unwrap_or_else(|e| e.into_inner());
                }
                last_gen = state.generation;
                state.jobs[worker_idx].take()
            };

            if let Some(job) = job {
                let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    // SAFETY: `run_scanner_tasks` keeps the stack-allocated `bg_slots` alive
                    // until `state.remaining == 0` (enforced even on panic by `BatchWaitGuard`),
                    // and each `worker_idx` has exclusive access to its own slot.
                    unsafe { (job.invoke)(job.data) };
                }));
                let mut state = shared.state.lock().unwrap_or_else(|e| e.into_inner());
                if result.is_err() {
                    state.panicked = true;
                }
                state.remaining -= 1;
                if state.remaining == 0 {
                    shared.batch_done.notify_one();
                }
            }
        }
    }

    unsafe fn invoke_once<F: FnOnce() + Send>(ptr: *mut ()) {
        // SAFETY: `ptr` points to a valid `Option<F>` slot owned exclusively by this worker for
        // the duration of the batch.
        let slot = unsafe { &mut *(ptr as *mut Option<F>) };
        if let Some(f) = slot.take() {
            f();
        }
    }

    struct BatchWaitGuard<'a> {
        shared: &'a PoolShared,
        waited: bool,
    }

    impl<'a> BatchWaitGuard<'a> {
        fn wait(mut self) -> bool {
            let panicked = self.wait_inner();
            self.waited = true;
            panicked
        }

        fn wait_inner(&self) -> bool {
            let mut state = self.shared.state.lock().unwrap_or_else(|e| e.into_inner());
            while state.remaining > 0 {
                state = self
                    .shared
                    .batch_done
                    .wait(state)
                    .unwrap_or_else(|e| e.into_inner());
            }
            state.panicked
        }
    }

    impl Drop for BatchWaitGuard<'_> {
        fn drop(&mut self) {
            if !self.waited {
                let _ = self.wait_inner();
            }
        }
    }

    /// Runs `tasks` across the shared persistent worker pool (calling thread + up to 3 background
    /// workers) and waits for all tasks to complete before returning.
    ///
    /// Falls back to inline execution if `tasks.len() <= 1`, no background workers are available,
    /// or the pool is currently busy on another thread.
    pub(crate) fn run_scanner_tasks<F>(mut tasks: Vec<F>)
    where
        F: FnOnce() + Send,
    {
        if tasks.len() <= 1 {
            for task in tasks {
                task();
            }
            return;
        }

        let pool = pool();
        if pool.bg_workers == 0 {
            for task in tasks {
                task();
            }
            return;
        }

        let Ok(_dispatch_guard) = pool.dispatch_lock.try_lock() else {
            for task in tasks {
                task();
            }
            return;
        };

        let bg_count = (tasks.len() - 1).min(pool.bg_workers);
        let inline_count = tasks.len() - bg_count;
        let mut bg_slots: Vec<Option<F>> = tasks.drain(inline_count..).map(Some).collect();

        {
            let mut state = pool.shared.state.lock().unwrap_or_else(|e| e.into_inner());
            for (idx, slot) in bg_slots.iter_mut().enumerate() {
                state.jobs[idx] = Some(WorkerJob {
                    invoke: invoke_once::<F>,
                    data: (slot as *mut Option<F>).cast::<()>(),
                });
            }
            state.remaining = bg_count;
            state.panicked = false;
            state.generation = state.generation.wrapping_add(1);
        }
        pool.shared.work_available.notify_all();

        let guard = BatchWaitGuard {
            shared: &pool.shared,
            waited: false,
        };

        for task in tasks {
            task();
        }

        let bg_panicked = guard.wait();
        drop(bg_slots);
        if bg_panicked {
            panic!("scanner worker pool task panicked");
        }
    }
}

#[cfg(not(target_arch = "wasm32"))]
pub(crate) use worker_pool::run_scanner_tasks;

/// Processes `buf` in disjoint horizontal row chunks of `row_stride` elements each.
/// Uses the shared bounded persistent worker pool (up to 4 threads) on native targets and falls
/// back to inline single-threaded execution on `wasm32` or small images.
fn for_each_row_chunk_slice_mut<T: Send, F>(
    buf: &mut [T],
    rows: usize,
    row_stride: usize,
    min_rows_per_worker: usize,
    f: F,
) where
    F: Fn(usize, &mut [T]) + Sync,
{
    if rows == 0 || row_stride == 0 {
        return;
    }
    let Some(total_elems) = rows.checked_mul(row_stride) else {
        return;
    };
    if buf.len() < total_elems {
        return;
    }
    let slice = &mut buf[..total_elems];

    #[cfg(not(target_arch = "wasm32"))]
    {
        let workers = scanner_worker_count(rows, min_rows_per_worker);
        if workers > 1 {
            let rows_per_chunk = rows.div_ceil(workers);
            let elems_per_chunk = rows_per_chunk * row_stride;
            let f_ref = &f;
            let tasks: Vec<_> = slice
                .chunks_mut(elems_per_chunk)
                .enumerate()
                .map(|(chunk_idx, chunk)| {
                    let y_start = chunk_idx * rows_per_chunk;
                    move || f_ref(y_start, chunk)
                })
                .collect();
            run_scanner_tasks(tasks);
            return;
        }
    }

    #[cfg(target_arch = "wasm32")]
    let _ = min_rows_per_worker;

    f(0, slice);
}

/// Processes `buf` in disjoint horizontal row chunks of `row_stride` bytes each.
/// Uses the shared bounded persistent worker pool (up to 4 threads) on native targets and falls
/// back to inline single-threaded execution on `wasm32` or small images.
pub(crate) fn for_each_row_chunk_mut<F>(
    buf: &mut [u8],
    rows: usize,
    row_stride: usize,
    min_rows_per_worker: usize,
    f: F,
) where
    F: Fn(usize, &mut [u8]) + Sync,
{
    for_each_row_chunk_slice_mut(buf, rows, row_stride, min_rows_per_worker, f);
}

/// Processes uninitialized `buf` in disjoint horizontal row chunks of `row_stride` bytes each
/// so full-frame writers can initialize every output pixel once without pre-zeroing.
pub(crate) fn for_each_row_chunk_uninit_mut<F>(
    buf: &mut [std::mem::MaybeUninit<u8>],
    rows: usize,
    row_stride: usize,
    min_rows_per_worker: usize,
    f: F,
) where
    F: Fn(usize, &mut [std::mem::MaybeUninit<u8>]) + Sync,
{
    for_each_row_chunk_slice_mut(buf, rows, row_stride, min_rows_per_worker, f);
}

/// Shared bounded normalized coordinate range allowing slightly off-frame line intersections
/// without breaking edge collinearity or permitting runaway intersections.
pub const QUAD_COORD_MIN: f32 = -0.15;
pub const QUAD_COORD_MAX: f32 = 1.15;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ScannerQuad {
    pub tl_x: f32,
    pub tl_y: f32,
    pub tr_x: f32,
    pub tr_y: f32,
    pub br_x: f32,
    pub br_y: f32,
    pub bl_x: f32,
    pub bl_y: f32,
}

impl ScannerQuad {
    pub fn full_frame() -> Self {
        Self {
            tl_x: 0.0,
            tl_y: 0.0,
            tr_x: 1.0,
            tr_y: 0.0,
            br_x: 1.0,
            br_y: 1.0,
            bl_x: 0.0,
            bl_y: 1.0,
        }
    }

    pub fn is_within_bounds(&self) -> bool {
        self.points().iter().all(|&(x, y)| {
            x.is_finite()
                && y.is_finite()
                && (QUAD_COORD_MIN..=QUAD_COORD_MAX).contains(&x)
                && (QUAD_COORD_MIN..=QUAD_COORD_MAX).contains(&y)
        })
    }

    /// Computes the visible intersection area of this quad with the unit frame `[0.0, 1.0]^2`
    /// using stack-allocated Sutherland-Hodgman polygon clipping.
    pub fn visible_intersection_area(&self) -> f32 {
        type Point2 = (f32, f32);
        type IntersectFn = fn(Point2, Point2) -> Point2;

        let mut poly = [(0.0f32, 0.0f32); 8];
        let mut len = 4usize;
        let pts = self.points();
        for (i, &p) in pts.iter().enumerate() {
            if !p.0.is_finite() || !p.1.is_finite() {
                return 0.0;
            }
            poly[i] = p;
        }

        let clip_half_plane = |input: &[Point2; 8],
                               in_len: usize,
                               output: &mut [Point2; 8],
                               inside: fn(Point2) -> bool,
                               intersect: IntersectFn|
         -> usize {
            if in_len == 0 {
                return 0;
            }
            let mut out_len = 0usize;
            let mut prev = input[in_len - 1];
            let mut prev_in = inside(prev);
            for &curr in &input[..in_len] {
                let curr_in = inside(curr);
                if curr_in {
                    if !prev_in && out_len < output.len() {
                        output[out_len] = intersect(prev, curr);
                        out_len += 1;
                    }
                    if out_len < output.len() {
                        output[out_len] = curr;
                        out_len += 1;
                    }
                } else if prev_in && out_len < output.len() {
                    output[out_len] = intersect(prev, curr);
                    out_len += 1;
                }
                prev = curr;
                prev_in = curr_in;
            }
            out_len
        };

        let mut tmp = [(0.0f32, 0.0f32); 8];
        // x >= 0.0
        len = clip_half_plane(
            &poly,
            len,
            &mut tmp,
            |p| p.0 >= 0.0,
            |a, b| {
                let dx = b.0 - a.0;
                let t = if dx.abs() > 1e-9 { -a.0 / dx } else { 0.0 };
                (0.0, a.1 + (b.1 - a.1) * t)
            },
        );
        // x <= 1.0
        len = clip_half_plane(
            &tmp,
            len,
            &mut poly,
            |p| p.0 <= 1.0,
            |a, b| {
                let dx = b.0 - a.0;
                let t = if dx.abs() > 1e-9 {
                    (1.0 - a.0) / dx
                } else {
                    0.0
                };
                (1.0, a.1 + (b.1 - a.1) * t)
            },
        );
        // y >= 0.0
        len = clip_half_plane(
            &poly,
            len,
            &mut tmp,
            |p| p.1 >= 0.0,
            |a, b| {
                let dy = b.1 - a.1;
                let t = if dy.abs() > 1e-9 { -a.1 / dy } else { 0.0 };
                (a.0 + (b.0 - a.0) * t, 0.0)
            },
        );
        // y <= 1.0
        len = clip_half_plane(
            &tmp,
            len,
            &mut poly,
            |p| p.1 <= 1.0,
            |a, b| {
                let dy = b.1 - a.1;
                let t = if dy.abs() > 1e-9 {
                    (1.0 - a.1) / dy
                } else {
                    0.0
                };
                (a.0 + (b.0 - a.0) * t, 1.0)
            },
        );

        if len < 3 {
            return 0.0;
        }
        let mut s = 0.0f32;
        for i in 0..len {
            let (ax, ay) = poly[i];
            let (bx, by) = poly[(i + 1) % len];
            s += ax * by - bx * ay;
        }
        (s * 0.5).abs()
    }

    pub fn is_full_frame(&self) -> bool {
        const EPS: f32 = 1e-4;
        self.tl_x.abs() <= EPS
            && self.tl_y.abs() <= EPS
            && (self.tr_x - 1.0).abs() <= EPS
            && self.tr_y.abs() <= EPS
            && (self.br_x - 1.0).abs() <= EPS
            && (self.br_y - 1.0).abs() <= EPS
            && self.bl_x.abs() <= EPS
            && (self.bl_y - 1.0).abs() <= EPS
    }

    pub fn points(&self) -> [(f32, f32); 4] {
        [
            (self.tl_x, self.tl_y),
            (self.tr_x, self.tr_y),
            (self.br_x, self.br_y),
            (self.bl_x, self.bl_y),
        ]
    }

    pub fn is_finite(&self) -> bool {
        self.points()
            .iter()
            .all(|&(x, y)| x.is_finite() && y.is_finite())
    }

    pub fn area(&self) -> f32 {
        if !self.is_finite() {
            return 0.0;
        }
        let pts = self.points();
        let mut s = 0.0f32;
        for i in 0..4 {
            let (ax, ay) = pts[i];
            let (bx, by) = pts[(i + 1) % 4];
            s += ax * by - bx * ay;
        }
        (s * 0.5).abs()
    }

    pub fn is_convex(&self) -> bool {
        if !self.is_finite() {
            return false;
        }
        let pts = self.points();
        let mut sign = 0.0f32;
        for i in 0..4 {
            let (ax, ay) = pts[i];
            let (bx, by) = pts[(i + 1) % 4];
            let (cx, cy) = pts[(i + 2) % 4];
            let cross = (bx - ax) * (cy - by) - (by - ay) * (cx - bx);
            if !cross.is_finite() || cross.abs() < 1e-6 {
                return false;
            }
            if sign == 0.0 {
                sign = cross;
            } else if sign * cross < 0.0 {
                return false;
            }
        }
        true
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ScanFilterKind {
    Original,
    EnhancedColor,
    BwDocument,
    Grayscale,
    Whiteboard,
    WarmPaper,
}

#[derive(Debug, Clone)]
pub struct ScannerOptions {
    pub quad: ScannerQuad,
    pub rotation_deg: i32,
    pub filter: ScanFilterKind,
    pub clean_page: bool,
    pub clean_strength: f32,
    pub flatten_page: bool,
    pub flatten_strength: f32,
    pub remove_fingers: bool,
    pub max_output_long_edge: u32,
}

#[derive(Debug, Clone)]
pub struct QuadSolveResult {
    pub quad: ScannerQuad,
    pub confidence: f32,
    pub detected: bool,
}

#[derive(Debug, Clone)]
pub struct PageDetectResult {
    pub quad: ScannerQuad,
    pub secondary_quad: Option<ScannerQuad>,
    pub confidence: f32,
    pub detected: bool,
    pub is_book_page: bool,
    pub spine_detected: bool,
    pub is_double_page: bool,
}

#[derive(Debug, Clone, Default)]
pub struct FingerRemovalStats {
    pub fingers_detected: bool,
    pub removed_area_pct: f32,
}

#[derive(Debug, Clone, Default)]
pub struct DewarpStats {
    pub applied: bool,
    pub curvature_score: f32,
}

#[derive(Debug, Clone)]
pub struct NeuralDewarpGrid {
    pub grid_w: u32,
    pub grid_h: u32,
    pub coords: Vec<f32>,
}

#[derive(Debug, Clone)]
pub struct ScanProcessResult {
    pub width: u32,
    pub height: u32,
    pub rgba: Vec<u8>,
    pub finger_stats: FingerRemovalStats,
    pub dewarp_stats: DewarpStats,
}

/// Solves a sub-pixel document quadrilateral from a probability or binary mask (`0..=255`).
pub fn solve_quad_from_mask(mask: &[u8], width: u32, height: u32) -> QuadSolveResult {
    quad::solve_quad_from_mask(mask, width as usize, height as usize)
}

/// Unified mode-free page & book-spine boundary solver combining LSD, angled spine-valley
/// scoring (±25°), adaptive paper-mask contour, and optional ML corner fusion.
pub fn detect_page_quad(
    luma: &[u8],
    width: u32,
    height: u32,
    ml_quad: Option<ScannerQuad>,
    ml_confidence: f32,
) -> PageDetectResult {
    detect::detect_page_quad(
        luma,
        width as usize,
        height as usize,
        ml_quad,
        ml_confidence,
    )
}

/// High-resolution post-capture Huber edge & spine refinement.
pub fn refine_quad_highres(
    luma: &[u8],
    width: u32,
    height: u32,
    init_quad: ScannerQuad,
) -> ScannerQuad {
    detect::refine_quad_highres(luma, width as usize, height as usize, init_quad)
}

/// Computes Laplacian variance sharpness inside the axis-aligned bounding box of `quad`.
/// Higher values indicate sharper focus; motion-blurred or out-of-focus frames score low.
pub fn measure_luma_sharpness(luma: &[u8], width: u32, height: u32, quad: ScannerQuad) -> f32 {
    quad::measure_luma_sharpness(luma, width as usize, height as usize, quad)
}

/// Executes the full native Rust document-processing pipeline on an RGBA8888 buffer.
///
/// When `options.flatten_page` is enabled and `neural_grid` is provided, perspective unwarping,
/// orthogonal rotation, and neural grid dewarping are composed into a single Catmull-Rom bicubic
/// resampling pass (preserving the flat-page bypass threshold). When `neural_grid` is `None`,
/// falls back to the Rust dual-cue geometric dewarper.
pub fn process_scan_page(
    rgba: impl RgbaInput,
    width: u32,
    height: u32,
    options: &ScannerOptions,
    external_finger_mask: Option<&[u8]>,
    neural_grid: Option<&NeuralDewarpGrid>,
) -> Result<ScanProcessResult, String> {
    let w = width as usize;
    let h = height as usize;
    let Some(pixel_count) = w.checked_mul(h) else {
        return Err("Invalid RGBA buffer dimensions".to_string());
    };
    let Some(expected_bytes) = pixel_count.checked_mul(4) else {
        return Err("Invalid RGBA buffer dimensions".to_string());
    };
    if w < 16 || h < 16 || rgba.as_slice().len() != expected_bytes {
        return Err("Invalid RGBA buffer dimensions".to_string());
    }
    if let Some(ext) = external_finger_mask {
        if ext.len() != pixel_count {
            return Err("Invalid external finger mask dimensions".to_string());
        }
    }

    let max_edge = options.max_output_long_edge.clamp(128, 3200) as usize;
    let rot = ((options.rotation_deg % 360) + 360) % 360;
    let flatten_strength = if options.flatten_strength.is_finite() {
        options.flatten_strength.clamp(0.0, 1.0)
    } else {
        0.0
    };
    let clean_strength = if options.clean_strength.is_finite() {
        options.clean_strength.clamp(0.0, 1.0)
    } else {
        0.0
    };

    // 1-3. Single-pass bicubic resampling composing perspective homography, orthogonal rotation
    // (0 / 90 / 180 / 270), and page flattening:
    // - When an on-device neural grid is provided, fuse warp + rotation + neural grid dewarp.
    // - Otherwise, compose warp + rotation + content-driven 33x33 geometric dewarp (preview-estimated,
    //   automatically bypassing flat pages).
    let (mut buf, cur_w, cur_h, dewarp_stats, warped_mask): (
        Vec<u8>,
        usize,
        usize,
        DewarpStats,
        Option<Vec<u8>>,
    ) = if let Some(grid) = neural_grid.filter(|_| options.flatten_page && flatten_strength > 0.02)
    {
        let (out, cw, ch, dstats) = warp::warp_rotate_and_dewarp_fused(
            rgba,
            w,
            h,
            options.quad,
            rot,
            max_edge,
            grid,
            flatten_strength,
        );
        let m = external_finger_mask
            .filter(|_| options.remove_fingers)
            .map(|ext| {
                warp::warp_mask_rotate_and_dewarp_fused(
                    ext,
                    w,
                    h,
                    options.quad,
                    rot,
                    max_edge,
                    grid,
                    flatten_strength,
                    dstats.applied,
                )
            });
        (out, cw, ch, dstats, m)
    } else if let Some(prepared) = warp::prepare_warp(w, h, options.quad, max_edge, rot) {
        let mut dewarp_stats = DewarpStats::default();
        let (grid, spine_bias, curvature_axis) = if options.flatten_page
            && flatten_strength > 0.02
            && prepared.dst_w >= 64
            && prepared.dst_h >= 64
        {
            let (ww, wh) = dewarp::preview_dimensions(prepared.dst_w, prepared.dst_h);
            let (preview_luma, spine_bias) = warp::sample_warped_preview_luma_and_spine_bias(
                rgba.as_slice(),
                w,
                h,
                &prepared,
                ww,
                wh,
            );
            let plan =
                dewarp::estimate_dewarp_plan(&preview_luma, ww, wh, spine_bias, flatten_strength);
            dewarp_stats = plan.stats;
            (plan.grid, plan.spine_bias, plan.curvature_axis)
        } else {
            (None, 0.0, dewarp::CurvatureAxis::Horizontal)
        };

        let mut out = warp::warp_with_optional_dewarp_bicubic(rgba, w, h, &prepared, grid.as_ref());
        if dewarp_stats.applied {
            dewarp::apply_spine_gutter_lift_for_axis(
                &mut out,
                prepared.dst_w,
                prepared.dst_h,
                spine_bias,
                curvature_axis,
                flatten_strength,
            );
        }
        let m = external_finger_mask
            .filter(|_| options.remove_fingers)
            .map(|ext| warp::warp_mask_with_optional_dewarp(ext, w, h, &prepared, grid.as_ref()));
        (out, prepared.dst_w, prepared.dst_h, dewarp_stats, m)
    } else {
        let mut dewarp_stats = DewarpStats::default();
        let (mut fallback, mut cw, mut ch) = if w.max(h) > max_edge {
            let scale = max_edge as f64 / w.max(h) as f64;
            let nw = (w as f64 * scale).round().max(1.0) as usize;
            let nh = (h as f64 * scale).round().max(1.0) as usize;
            (
                warp::resize_rgba_bilinear(rgba.as_slice(), w, h, nw, nh)
                    .unwrap_or_else(|| rgba.into_vec()),
                nw,
                nh,
            )
        } else {
            (rgba.into_vec(), w, h)
        };
        let mut m = external_finger_mask
            .filter(|_| options.remove_fingers)
            .map(|ext| {
                if w.max(h) > max_edge {
                    warp::resize_mask_nearest(ext, w, h, cw, ch).unwrap_or_else(|| ext.to_vec())
                } else {
                    ext.to_vec()
                }
            });
        if rot != 0 {
            let (rotated, rw, rh) = warp::rotate_rgba_90(&fallback, cw, ch, rot);
            fallback = rotated;
            m = m.map(|mask_buf| warp::rotate_mask_90(&mask_buf, cw, ch, rot).0);
            cw = rw;
            ch = rh;
        }
        if options.flatten_page && flatten_strength > 0.02 {
            let (dewarped, stats) = dewarp::flatten_page(fallback, cw, ch, flatten_strength);
            fallback = dewarped;
            dewarp_stats = stats;
        }
        (fallback, cw, ch, dewarp_stats, m)
    };

    // 4. Border-connected thumb/finger auto-removal via Telea Fast Marching inpainting
    let mut finger_stats = FingerRemovalStats::default();
    if options.remove_fingers {
        let stats = inpaint::remove_border_fingers(&mut buf, cur_w, cur_h, warped_mask.as_deref());
        finger_stats = stats;
    }

    // 5. CIE LAB L*-channel shadow removal & illumination normalization
    let precomputed_hist = if options.clean_page && clean_strength > 0.02 {
        clean::clean_page_lab_with_luma_hist(&mut buf, cur_w, cur_h, clean_strength, options.filter)
    } else {
        None
    };

    // 6. Adaptive document filters (reusing the luma histogram accumulated during cleaning)
    filters::apply_filter_with_hist(
        &mut buf,
        cur_w,
        cur_h,
        options.filter,
        precomputed_hist.as_ref(),
        !options.clean_page,
    );

    Ok(ScanProcessResult {
        width: cur_w as u32,
        height: cur_h as u32,
        rgba: buf,
        finger_stats,
        dewarp_stats,
    })
}

/// Applies only stages 5-6 (CIE LAB shadow/illumination cleaning and document filter)
/// in-place to an owned, already warped, rotated, dewarped, and finger-removed RGBA8888 buffer.
///
/// Produces byte-identical output to `process_scan_page` for the same `clean_page`,
/// `clean_strength`, and `filter` parameters without cloning the input buffer.
pub fn apply_tone_and_filter(
    mut rgba: Vec<u8>,
    width: u32,
    height: u32,
    clean_page: bool,
    clean_strength: f32,
    filter: ScanFilterKind,
) -> Result<Vec<u8>, String> {
    let w = width as usize;
    let h = height as usize;
    let Some(expected_bytes) = w.checked_mul(h).and_then(|n| n.checked_mul(4)) else {
        return Err("Invalid RGBA buffer dimensions".to_string());
    };
    if w < 16 || h < 16 || rgba.len() != expected_bytes {
        return Err("Invalid RGBA buffer dimensions".to_string());
    }
    let clean_strength = if clean_strength.is_finite() {
        clean_strength.clamp(0.0, 1.0)
    } else {
        0.0
    };

    let precomputed_hist = if clean_page && clean_strength > 0.02 {
        clean::clean_page_lab_with_luma_hist(
            &mut rgba,
            w,
            h,
            clean_strength.clamp(0.0, 1.0),
            filter,
        )
    } else {
        None
    };
    filters::apply_filter_with_hist(
        &mut rgba,
        w,
        h,
        filter,
        precomputed_hist.as_ref(),
        !clean_page,
    );
    Ok(rgba)
}
