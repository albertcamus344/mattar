use crate::scanner::{geometry, QuadSolveResult, ScannerQuad, QUAD_COORD_MAX, QUAD_COORD_MIN};

/// Solves a sub-pixel quadrilateral from a `[0..=255]` probability or binary mask.
///
/// Pipeline:
/// 1. Threshold at 128 and keep the largest 4-connected foreground component.
/// 2. Extract perimeter pixels and compute monotone-chain convex hull.
/// 3. Assign boundary points to the 4 dominant hull sides and refine each side via
///    iteratively reweighted Huber least-squares line fitting (robust to thumb occlusions).
/// 4. Intersect the 4 fitted lines to obtain sub-pixel corners.
pub fn solve_quad_from_mask(mask: &[u8], w: usize, h: usize) -> QuadSolveResult {
    let Some(n) = w.checked_mul(h) else {
        return QuadSolveResult {
            quad: ScannerQuad::full_frame(),
            confidence: 0.0,
            detected: false,
        };
    };
    if w < 16 || h < 16 || mask.len() < n {
        return QuadSolveResult {
            quad: ScannerQuad::full_frame(),
            confidence: 0.0,
            detected: false,
        };
    }

    let mask = &mask[..n];
    // Store 1-based component IDs directly in `visited` so we avoid both `bin: Vec<bool>`
    // and a separate `comp_mask: Vec<bool>` allocation.
    let mut visited = vec![0u32; n];
    let mut queue: Vec<usize> = Vec::with_capacity(n / 4);
    let mut best_comp: Vec<usize> = Vec::new();
    let mut best_comp_id = 0u32;
    let mut next_comp_id = 1u32;

    for i in 0..n {
        if mask[i] < 128 || visited[i] != 0 {
            continue;
        }
        let comp_id = next_comp_id;
        next_comp_id = next_comp_id.wrapping_add(1).max(1);
        queue.clear();
        queue.push(i);
        visited[i] = comp_id;
        let mut head = 0usize;
        while head < queue.len() {
            let cur = queue[head];
            head += 1;
            let cx = cur % w;
            let cy = cur / w;
            if cx > 0 && mask[cur - 1] >= 128 && visited[cur - 1] == 0 {
                visited[cur - 1] = comp_id;
                queue.push(cur - 1);
            }
            if cx + 1 < w && mask[cur + 1] >= 128 && visited[cur + 1] == 0 {
                visited[cur + 1] = comp_id;
                queue.push(cur + 1);
            }
            if cy > 0 && mask[cur - w] >= 128 && visited[cur - w] == 0 {
                visited[cur - w] = comp_id;
                queue.push(cur - w);
            }
            if cy + 1 < h && mask[cur + w] >= 128 && visited[cur + w] == 0 {
                visited[cur + w] = comp_id;
                queue.push(cur + w);
            }
        }
        if queue.len() > best_comp.len() {
            std::mem::swap(&mut best_comp, &mut queue);
            best_comp_id = comp_id;
        }
    }

    let area_ratio = best_comp.len() as f32 / n as f32;
    if !(0.06..=0.98).contains(&area_ratio) {
        return QuadSolveResult {
            quad: ScannerQuad::full_frame(),
            confidence: 0.0,
            detected: false,
        };
    }

    let inv_w = 1.0f64 / (w - 1).max(1) as f64;
    let inv_h = 1.0f64 / (h - 1).max(1) as f64;
    let mut boundary: Vec<(f64, f64)> = Vec::new();
    for &idx in &best_comp {
        let x = idx % w;
        let y = idx / w;
        let is_edge = x == 0
            || y == 0
            || x + 1 == w
            || y + 1 == h
            || visited[idx - 1] != best_comp_id
            || visited[idx + 1] != best_comp_id
            || visited[idx - w] != best_comp_id
            || visited[idx + w] != best_comp_id;
        if is_edge {
            boundary.push((x as f64 * inv_w, y as f64 * inv_h));
        }
    }

    fit_quad_from_boundary(&boundary, best_comp.len(), n)
}

/// Reusable scratch workspace for [`solve_quad_from_mask_with_bridge_with_workspace`].
///
/// Uses a monotonic generation stamp in `visited` so steady-state frames never zero the
/// `visited` buffer, resetting only on dimension changes or before `u32` wraparound.
#[derive(Debug, Default)]
pub(crate) struct QuadSolveWorkspace {
    visited: Vec<u32>,
    width: usize,
    height: usize,
    next_comp_id: u32,
    queue: Vec<(u16, u16)>,
    best_comp: Vec<(u16, u16)>,
    second_comp: Vec<(u16, u16)>,
    boundary: Vec<(f64, f64)>,
}

impl QuadSolveWorkspace {
    /// Ensures `visited` matches `(w, h)` and returns the starting `comp_id` generation for
    /// this frame. Any pixel with `visited[idx] < frame_gen` is unvisited in the current frame.
    fn prepare(&mut self, w: usize, h: usize) -> u32 {
        let n = w * h;
        let max_new_ids = u32::try_from(n).unwrap_or(u32::MAX);
        if self.width != w || self.height != h || self.visited.len() != n {
            self.visited.clear();
            self.visited.resize(n, 0);
            self.width = w;
            self.height = h;
            self.next_comp_id = 1;
        } else if self.next_comp_id == 0 || u32::MAX - self.next_comp_id <= max_new_ids {
            self.visited.fill(0);
            self.next_comp_id = 1;
        }
        self.queue.clear();
        self.best_comp.clear();
        self.second_comp.clear();
        self.boundary.clear();
        let cap_hint = n / 4;
        if self.queue.capacity() < cap_hint {
            self.queue.reserve(cap_hint - self.queue.capacity());
        }
        self.next_comp_id
    }
}

/// Single-pass 4-connected component solver that returns both:
/// Extracts the foreground quad from a mask with optional two-page spine bridging.
///
/// Packs BFS and component coordinates as `(u16, u16)` (guarded by `w <= u16::MAX` and
/// `h <= u16::MAX`) to eliminate per-pixel `% w` and `/ w` integer divisions, and uses a
/// monotonic generation counter in `ws.visited` to avoid per-frame zeroing.
pub(crate) fn solve_quad_from_mask_with_bridge_with_workspace(
    mask: &[u8],
    w: usize,
    h: usize,
    ws: &mut QuadSolveWorkspace,
) -> (QuadSolveResult, Option<QuadSolveResult>) {
    let empty = QuadSolveResult {
        quad: ScannerQuad::full_frame(),
        confidence: 0.0,
        detected: false,
    };
    let Some(n) = w.checked_mul(h) else {
        return (empty, None);
    };
    if w < 16 || h < 16 || w > u16::MAX as usize || h > u16::MAX as usize || mask.len() < n {
        return (empty, None);
    }

    let mask = &mask[..n];
    let frame_gen = ws.prepare(w, h);
    let mut best_comp_id = 0u32;
    let mut best_bbox = (usize::MAX, 0usize, usize::MAX, 0usize);
    let mut second_comp_id = 0u32;
    let mut second_bbox = (usize::MAX, 0usize, usize::MAX, 0usize);

    for y in 0..h {
        let row = y * w;
        for x in 0..w {
            let i = row + x;
            if mask[i] < 128 || ws.visited[i] >= frame_gen {
                continue;
            }
            let comp_id = ws.next_comp_id;
            ws.next_comp_id += 1;
            ws.queue.clear();
            ws.queue.push((x as u16, y as u16));
            ws.visited[i] = comp_id;
            let mut min_x = x;
            let mut max_x = x;
            let mut min_y = y;
            let mut max_y = y;
            let mut head = 0usize;
            while head < ws.queue.len() {
                let (cx_u16, cy_u16) = ws.queue[head];
                head += 1;
                let cx = cx_u16 as usize;
                let cy = cy_u16 as usize;
                let cur = cy * w + cx;
                min_x = min_x.min(cx);
                max_x = max_x.max(cx);
                min_y = min_y.min(cy);
                max_y = max_y.max(cy);
                if cx > 0 && mask[cur - 1] >= 128 && ws.visited[cur - 1] < frame_gen {
                    ws.visited[cur - 1] = comp_id;
                    ws.queue.push((cx_u16 - 1, cy_u16));
                }
                if cx + 1 < w && mask[cur + 1] >= 128 && ws.visited[cur + 1] < frame_gen {
                    ws.visited[cur + 1] = comp_id;
                    ws.queue.push((cx_u16 + 1, cy_u16));
                }
                if cy > 0 && mask[cur - w] >= 128 && ws.visited[cur - w] < frame_gen {
                    ws.visited[cur - w] = comp_id;
                    ws.queue.push((cx_u16, cy_u16 - 1));
                }
                if cy + 1 < h && mask[cur + w] >= 128 && ws.visited[cur + w] < frame_gen {
                    ws.visited[cur + w] = comp_id;
                    ws.queue.push((cx_u16, cy_u16 + 1));
                }
            }
            let cur_bbox = (min_x, max_x, min_y, max_y);
            if ws.queue.len() > ws.best_comp.len() {
                std::mem::swap(&mut ws.second_comp, &mut ws.best_comp);
                second_comp_id = best_comp_id;
                second_bbox = best_bbox;
                std::mem::swap(&mut ws.best_comp, &mut ws.queue);
                best_comp_id = comp_id;
                best_bbox = cur_bbox;
            } else if ws.queue.len() > ws.second_comp.len() {
                std::mem::swap(&mut ws.second_comp, &mut ws.queue);
                second_comp_id = comp_id;
                second_bbox = cur_bbox;
            }
        }
    }

    let inv_w = 1.0f64 / (w - 1).max(1) as f64;
    let inv_h = 1.0f64 / (h - 1).max(1) as f64;

    let raw_area_ratio = ws.best_comp.len() as f32 / n as f32;
    let raw_result = if (0.06..=0.98).contains(&raw_area_ratio) {
        ws.boundary.clear();
        for &(x_u16, y_u16) in &ws.best_comp {
            let x = x_u16 as usize;
            let y = y_u16 as usize;
            let idx = y * w + x;
            let is_edge = x == 0
                || y == 0
                || x + 1 == w
                || y + 1 == h
                || ws.visited[idx - 1] != best_comp_id
                || ws.visited[idx + 1] != best_comp_id
                || ws.visited[idx - w] != best_comp_id
                || ws.visited[idx + w] != best_comp_id;
            if is_edge {
                ws.boundary.push((x as f64 * inv_w, y as f64 * inv_h));
            }
        }
        fit_quad_from_boundary(&ws.boundary, ws.best_comp.len(), n)
    } else {
        empty
    };

    // Bridge the two largest components when the second component meets minimum size and sits
    // within 8 background gap pixels (step <= 9, matching radius-4 closing) along an overlapping
    // span. Exclude interior spine-facing boundary pixels so crease pixels do not pull outer
    // Huber-fitted edges inward.
    const MAX_BRIDGE_STEP: usize = 9;
    let min_second_pixels = (n / 60).max(24);
    let combined_pixels = ws.best_comp.len() + ws.second_comp.len();
    let combined_area_ratio = combined_pixels as f32 / n as f32;
    if ws.second_comp.len() < min_second_pixels
        || ws.second_comp.len() * 10 < ws.best_comp.len()
        || !(0.06..=0.98).contains(&combined_area_ratio)
    {
        return (raw_result, None);
    }

    let (a_min_x, a_max_x, a_min_y, a_max_y) = best_bbox;
    let (b_min_x, b_max_x, b_min_y, b_max_y) = second_bbox;
    let gap_x = b_min_x
        .saturating_sub(a_max_x)
        .max(a_min_x.saturating_sub(b_max_x));
    let gap_y = b_min_y
        .saturating_sub(a_max_y)
        .max(a_min_y.saturating_sub(b_max_y));
    let overlap_x = a_max_x.min(b_max_x).saturating_sub(a_min_x.max(b_min_x))
        + usize::from(a_max_x >= b_min_x && b_max_x >= a_min_x);
    let overlap_y = a_max_y.min(b_max_y).saturating_sub(a_min_y.max(b_min_y))
        + usize::from(a_max_y >= b_min_y && b_max_y >= a_min_y);
    if gap_x > MAX_BRIDGE_STEP || gap_y > MAX_BRIDGE_STEP || (overlap_x < 8 && overlap_y < 8) {
        return (raw_result, None);
    }

    ws.boundary.clear();
    let mut close_pairs = 0usize;
    let visited = &ws.visited;
    for (comp, self_id, other_id) in [
        (&ws.best_comp, best_comp_id, second_comp_id),
        (&ws.second_comp, second_comp_id, best_comp_id),
    ] {
        for &(x_u16, y_u16) in comp {
            let x = x_u16 as usize;
            let y = y_u16 as usize;
            let idx = y * w + x;
            let left_out = x == 0 || visited[idx - 1] != self_id;
            let right_out = x + 1 == w || visited[idx + 1] != self_id;
            let up_out = y == 0 || visited[idx - w] != self_id;
            let down_out = y + 1 == h || visited[idx + w] != self_id;
            if !(left_out || right_out || up_out || down_out) {
                continue;
            }

            let mut faces_other = false;
            if left_out && x > 0 {
                let max_d = MAX_BRIDGE_STEP.min(x);
                for d in 1..=max_d {
                    if visited[idx - d] == other_id {
                        faces_other = true;
                        break;
                    }
                }
            }
            if !faces_other && right_out && x + 1 < w {
                let max_d = MAX_BRIDGE_STEP.min(w - 1 - x);
                for d in 1..=max_d {
                    if visited[idx + d] == other_id {
                        faces_other = true;
                        break;
                    }
                }
            }
            if !faces_other && up_out && y > 0 {
                let max_d = MAX_BRIDGE_STEP.min(y);
                for d in 1..=max_d {
                    if visited[idx - d * w] == other_id {
                        faces_other = true;
                        break;
                    }
                }
            }
            if !faces_other && down_out && y + 1 < h {
                let max_d = MAX_BRIDGE_STEP.min(h - 1 - y);
                for d in 1..=max_d {
                    if visited[idx + d * w] == other_id {
                        faces_other = true;
                        break;
                    }
                }
            }

            if faces_other {
                close_pairs += 1;
            } else {
                ws.boundary.push((x as f64 * inv_w, y as f64 * inv_h));
            }
        }
    }

    if close_pairs < 6 || ws.boundary.len() < 16 {
        return (raw_result, None);
    }

    let bridged_result = fit_quad_from_boundary(&ws.boundary, combined_pixels, n);
    (raw_result, Some(bridged_result))
}

fn fit_quad_from_boundary(
    boundary: &[(f64, f64)],
    comp_pixels: usize,
    n: usize,
) -> QuadSolveResult {
    if boundary.len() < 16 {
        return QuadSolveResult {
            quad: ScannerQuad::full_frame(),
            confidence: 0.0,
            detected: false,
        };
    }

    let area_ratio = comp_pixels as f32 / n as f32;
    let hull = convex_hull(boundary);
    let Some(init_corners) = extract_max_area_quad(&hull) else {
        return QuadSolveResult {
            quad: ScannerQuad::full_frame(),
            confidence: 0.0,
            detected: false,
        };
    };

    // Assign each boundary point to its nearest initial quad side and fit a Huber-robust line
    let mut side_pts: [Vec<(f64, f64)>; 4] = [Vec::new(), Vec::new(), Vec::new(), Vec::new()];
    for &pt in boundary {
        let mut best_side = 0usize;
        let mut best_dist = f64::MAX;
        for s in 0..4 {
            let a = init_corners[s];
            let b = init_corners[(s + 1) % 4];
            let d = point_to_segment_dist(pt, a, b);
            if d < best_dist {
                best_dist = d;
                best_side = s;
            }
        }
        if best_dist < 0.09 {
            side_pts[best_side].push(pt);
        }
    }

    let mut lines = [(0.0f64, 0.0f64, 0.0f64); 4];
    let mut inlier_total = 0usize;
    for s in 0..4 {
        let a = init_corners[s];
        let b = init_corners[(s + 1) % 4];
        if side_pts[s].len() >= 6 {
            lines[s] = geometry::fit_huber_line(&side_pts[s], 0.004, 8, 1e-12)
                .unwrap_or_else(|| line_from_points(a, b));
            inlier_total += side_pts[s].len();
        } else {
            lines[s] = line_from_points(a, b);
        }
    }

    let mut refined = init_corners;
    let mut all_ok = true;
    let bound_min = QUAD_COORD_MIN as f64;
    let bound_max = QUAD_COORD_MAX as f64;
    for i in 0..4 {
        let prev_line = lines[(i + 3) % 4];
        let curr_line = lines[i];
        if let Some((ix, iy)) = geometry::intersect_lines(prev_line, curr_line, 1e-9) {
            if (bound_min..=bound_max).contains(&ix) && (bound_min..=bound_max).contains(&iy) {
                refined[i] = (ix, iy);
            } else {
                all_ok = false;
            }
        } else {
            all_ok = false;
        }
    }

    let final_pts = if all_ok { refined } else { init_corners };
    let quad = order_corners(final_pts);
    let visible_area = quad.visible_intersection_area();
    if !quad.is_within_bounds() || !quad.is_convex() || quad.area() < 0.06 || visible_area < 0.06 {
        return QuadSolveResult {
            quad: ScannerQuad::full_frame(),
            confidence: 0.0,
            detected: false,
        };
    }

    let fill_ratio = (area_ratio / visible_area.max(1e-4)).clamp(0.0, 1.25);
    let rect_fit = (1.0 - (1.0 - fill_ratio).abs()).clamp(0.0, 1.0);
    let inlier_ratio = (inlier_total as f32 / boundary.len().max(1) as f32).clamp(0.0, 1.0);
    let confidence = (rect_fit * 0.55 + inlier_ratio * 0.45).clamp(0.0, 1.0);

    QuadSolveResult {
        quad,
        confidence,
        detected: confidence >= 0.45,
    }
}

/// Computes Laplacian variance inside the bounding box of `quad` as a fast focus/blur metric.
/// Uses adaptive striding on high-resolution frames so live preview stays O(<= ~360x360) samples.
pub fn measure_luma_sharpness(luma: &[u8], w: usize, h: usize, quad: ScannerQuad) -> f32 {
    let Some(n) = w.checked_mul(h) else {
        return 0.0;
    };
    if w < 8 || h < 8 || luma.len() < n || !quad.is_finite() {
        return 0.0;
    }
    let pts = quad.points();
    let min_x = pts
        .iter()
        .map(|p| p.0)
        .fold(1.0f32, f32::min)
        .clamp(0.0, 1.0);
    let max_x = pts
        .iter()
        .map(|p| p.0)
        .fold(0.0f32, f32::max)
        .clamp(0.0, 1.0);
    let min_y = pts
        .iter()
        .map(|p| p.1)
        .fold(1.0f32, f32::min)
        .clamp(0.0, 1.0);
    let max_y = pts
        .iter()
        .map(|p| p.1)
        .fold(0.0f32, f32::max)
        .clamp(0.0, 1.0);

    let x0 = ((min_x * (w - 1) as f32) as usize).clamp(1, w - 2);
    let x1 = ((max_x * (w - 1) as f32) as usize)
        .clamp(x0 + 1, w - 1)
        .min(w - 2);
    let y0 = ((min_y * (h - 1) as f32) as usize).clamp(1, h - 2);
    let y1 = ((max_y * (h - 1) as f32) as usize)
        .clamp(y0 + 1, h - 1)
        .min(h - 2);

    let span_x = x1 - x0 + 1;
    let span_y = y1 - y0 + 1;
    let step = (span_x.max(span_y) / 360).max(1);

    let mut sum = 0.0f64;
    let mut sum_sq = 0.0f64;
    let mut count = 0u64;

    for y in (y0..=y1).step_by(step) {
        let row = y * w;
        for x in (x0..=x1).step_by(step) {
            let c = luma[row + x] as f64;
            let lap = -4.0 * c
                + luma[row + x - 1] as f64
                + luma[row + x + 1] as f64
                + luma[row - w + x] as f64
                + luma[row + w + x] as f64;
            sum += lap;
            sum_sq += lap * lap;
            count += 1;
        }
    }
    if count == 0 {
        return 0.0;
    }
    let mean = sum / count as f64;
    ((sum_sq / count as f64) - mean * mean).max(0.0) as f32
}

fn convex_hull(points: &[(f64, f64)]) -> Vec<(f64, f64)> {
    let mut sorted = points.to_vec();
    sorted.sort_by(|a, b| a.0.total_cmp(&b.0).then_with(|| a.1.total_cmp(&b.1)));
    if sorted.len() <= 3 {
        return sorted;
    }
    let cross = |o: (f64, f64), a: (f64, f64), b: (f64, f64)| -> f64 {
        (a.0 - o.0) * (b.1 - o.1) - (a.1 - o.1) * (b.0 - o.0)
    };

    let mut lower: Vec<(f64, f64)> = Vec::new();
    for &p in &sorted {
        while lower.len() >= 2 && cross(lower[lower.len() - 2], lower[lower.len() - 1], p) <= 0.0 {
            lower.pop();
        }
        lower.push(p);
    }
    let mut upper: Vec<(f64, f64)> = Vec::new();
    for &p in sorted.iter().rev() {
        while upper.len() >= 2 && cross(upper[upper.len() - 2], upper[upper.len() - 1], p) <= 0.0 {
            upper.pop();
        }
        upper.push(p);
    }
    lower.pop();
    upper.pop();
    lower.extend(upper);
    lower
}

fn extract_max_area_quad(hull: &[(f64, f64)]) -> Option<[(f64, f64); 4]> {
    let n = hull.len();
    if n < 4 {
        return None;
    }
    if n == 4 {
        return Some([hull[0], hull[1], hull[2], hull[3]]);
    }

    let i0 = (0..n).min_by(|&a, &b| (hull[a].0 + hull[a].1).total_cmp(&(hull[b].0 + hull[b].1)))?;
    let i1 = (0..n)
        .filter(|&k| k != i0)
        .max_by(|&a, &b| (hull[a].0 - hull[a].1).total_cmp(&(hull[b].0 - hull[b].1)))?;
    let i2 = (0..n)
        .filter(|&k| k != i0 && k != i1)
        .max_by(|&a, &b| (hull[a].0 + hull[a].1).total_cmp(&(hull[b].0 + hull[b].1)))?;
    let i3 = (0..n)
        .filter(|&k| k != i0 && k != i1 && k != i2)
        .min_by(|&a, &b| (hull[a].0 - hull[a].1).total_cmp(&(hull[b].0 - hull[b].1)))?;
    let mut idx = [i0, i1, i2, i3];

    let quad_area = |a: (f64, f64), b: (f64, f64), c: (f64, f64), d: (f64, f64)| -> f64 {
        ((a.0 * b.1 - b.0 * a.1)
            + (b.0 * c.1 - c.0 * b.1)
            + (c.0 * d.1 - d.0 * c.1)
            + (d.0 * a.1 - a.0 * d.1))
            .abs()
            * 0.5
    };

    for _ in 0..3 {
        let mut improved = false;
        for c in 0..4 {
            let mut best_i = idx[c];
            let mut best_area = quad_area(hull[idx[0]], hull[idx[1]], hull[idx[2]], hull[idx[3]]);
            for k in 0..n {
                if k == idx[(c + 1) % 4] || k == idx[(c + 2) % 4] || k == idx[(c + 3) % 4] {
                    continue;
                }
                let prev = idx[c];
                idx[c] = k;
                let a = quad_area(hull[idx[0]], hull[idx[1]], hull[idx[2]], hull[idx[3]]);
                if a > best_area + 1e-6 {
                    best_area = a;
                    best_i = k;
                    improved = true;
                }
                idx[c] = prev;
            }
            idx[c] = best_i;
        }
        if !improved {
            break;
        }
    }

    let pts = [hull[idx[0]], hull[idx[1]], hull[idx[2]], hull[idx[3]]];
    // Order clockwise around centroid
    let cx = (pts[0].0 + pts[1].0 + pts[2].0 + pts[3].0) * 0.25;
    let cy = (pts[0].1 + pts[1].1 + pts[2].1 + pts[3].1) * 0.25;
    let mut ordered = pts.to_vec();
    ordered.sort_by(|a, b| {
        (a.1 - cy)
            .atan2(a.0 - cx)
            .total_cmp(&(b.1 - cy).atan2(b.0 - cx))
    });
    let tl = (0..4)
        .min_by(|&a, &b| (ordered[a].0 + ordered[a].1).total_cmp(&(ordered[b].0 + ordered[b].1)))?;
    Some([
        ordered[tl],
        ordered[(tl + 1) % 4],
        ordered[(tl + 2) % 4],
        ordered[(tl + 3) % 4],
    ])
}

fn order_corners(pts: [(f64, f64); 4]) -> ScannerQuad {
    let cx = (pts[0].0 + pts[1].0 + pts[2].0 + pts[3].0) * 0.25;
    let cy = (pts[0].1 + pts[1].1 + pts[2].1 + pts[3].1) * 0.25;
    let mut v = pts.to_vec();
    v.sort_by(|a, b| {
        (a.1 - cy)
            .atan2(a.0 - cx)
            .total_cmp(&(b.1 - cy).atan2(b.0 - cx))
    });
    let tl = (0..4)
        .min_by(|&a, &b| (v[a].0 + v[a].1).total_cmp(&(v[b].0 + v[b].1)))
        .unwrap_or(0);
    ScannerQuad {
        tl_x: v[tl].0 as f32,
        tl_y: v[tl].1 as f32,
        tr_x: v[(tl + 1) % 4].0 as f32,
        tr_y: v[(tl + 1) % 4].1 as f32,
        br_x: v[(tl + 2) % 4].0 as f32,
        br_y: v[(tl + 2) % 4].1 as f32,
        bl_x: v[(tl + 3) % 4].0 as f32,
        bl_y: v[(tl + 3) % 4].1 as f32,
    }
}

fn point_to_segment_dist(p: (f64, f64), a: (f64, f64), b: (f64, f64)) -> f64 {
    let vx = b.0 - a.0;
    let vy = b.1 - a.1;
    let len_sq = vx * vx + vy * vy;
    if len_sq < 1e-12 {
        return ((p.0 - a.0).powi(2) + (p.1 - a.1).powi(2)).sqrt();
    }
    let t = (((p.0 - a.0) * vx + (p.1 - a.1) * vy) / len_sq).clamp(0.0, 1.0);
    let px = a.0 + t * vx;
    let py = a.1 + t * vy;
    ((p.0 - px).powi(2) + (p.1 - py).powi(2)).sqrt()
}

fn line_from_points(a: (f64, f64), b: (f64, f64)) -> (f64, f64, f64) {
    let la = a.1 - b.1;
    let lb = b.0 - a.0;
    let norm = (la * la + lb * lb).sqrt().max(1e-12);
    let na = la / norm;
    let nb = lb / norm;
    let nc = -(na * a.0 + nb * a.1);
    (na, nb, nc)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_split_book_mask(w: usize, h: usize) -> Vec<u8> {
        let mut mask = vec![0u8; w * h];
        for y in (h / 8)..(h * 7 / 8) {
            for x in (w / 10)..(w * 9 / 10) {
                let dist_mid = x.abs_diff(w / 2);
                if dist_mid > 2 {
                    mask[y * w + x] = 255;
                }
            }
        }
        mask
    }

    #[test]
    fn quad_solve_workspace_reuses_buffers_and_handles_wraparound_and_resize() {
        let mut ws = QuadSolveWorkspace::default();
        let mask_a = make_split_book_mask(160, 120);
        let (raw1, bridged1) =
            solve_quad_from_mask_with_bridge_with_workspace(&mask_a, 160, 120, &mut ws);
        assert!(raw1.detected);
        assert!(bridged1.as_ref().is_some_and(|b| b.detected));

        let visited_ptr = ws.visited.as_ptr();
        let gen_after_first = ws.next_comp_id;

        // Steady-state frame at the same resolution must reuse the visited buffer and advance generation.
        let (raw2, bridged2) =
            solve_quad_from_mask_with_bridge_with_workspace(&mask_a, 160, 120, &mut ws);
        assert_eq!(ws.visited.as_ptr(), visited_ptr);
        assert!(ws.next_comp_id > gen_after_first);
        assert!((raw1.confidence - raw2.confidence).abs() < 1e-6);
        assert_eq!(
            bridged1.as_ref().map(|b| b.detected),
            bridged2.as_ref().map(|b| b.detected)
        );

        // Force generation-counter wraparound before the next frame.
        ws.next_comp_id = u32::MAX - 8;
        let (raw3, bridged3) =
            solve_quad_from_mask_with_bridge_with_workspace(&mask_a, 160, 120, &mut ws);
        assert!(raw3.detected);
        assert!(bridged3.as_ref().is_some_and(|b| b.detected));
        assert!(ws.next_comp_id < 16);

        // Dimension change must cleanly resize and solve without stale data.
        let mask_b = make_split_book_mask(120, 160);
        let (raw4, bridged4) =
            solve_quad_from_mask_with_bridge_with_workspace(&mask_b, 120, 160, &mut ws);
        assert!(raw4.detected);
        assert!(bridged4.as_ref().is_some_and(|b| b.detected));
        assert_eq!(ws.width, 120);
        assert_eq!(ws.height, 160);
    }
}
