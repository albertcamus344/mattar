//! Shared 2D implicit line geometry (`a*x + b*y + c = 0`, `a^2 + b^2 = 1`) for the scanner.

/// Iteratively reweighted Huber total-least-squares line fit returning `(a, b, c)`
/// with unit normal `a^2 + b^2 == 1`.
///
/// Returns `None` if fewer than 2 points are provided, `iterations == 0`, `delta` is
/// non-positive/non-finite, the weighted sum drops below `min_weight_sum`, or the
/// resulting coefficients are non-finite.
pub(crate) fn fit_huber_line(
    points: &[(f64, f64)],
    delta: f64,
    iterations: usize,
    min_weight_sum: f64,
) -> Option<(f64, f64, f64)> {
    if points.len() < 2 || iterations == 0 || !delta.is_finite() || delta <= 0.0 {
        return None;
    }

    let mut weights = vec![1.0f64; points.len()];
    let mut line = (1.0f64, 0.0f64, 0.0f64);

    for _ in 0..iterations {
        let mut w_sum = 0.0f64;
        let mut mx = 0.0f64;
        let mut my = 0.0f64;
        for (i, &(x, y)) in points.iter().enumerate() {
            let w = weights[i];
            w_sum += w;
            mx += w * x;
            my += w * y;
        }
        if !w_sum.is_finite() || w_sum < min_weight_sum {
            return None;
        }
        mx /= w_sum;
        my /= w_sum;

        let mut sxx = 0.0f64;
        let mut syy = 0.0f64;
        let mut sxy = 0.0f64;
        for (i, &(x, y)) in points.iter().enumerate() {
            let w = weights[i];
            let dx = x - mx;
            let dy = y - my;
            sxx += w * dx * dx;
            syy += w * dy * dy;
            sxy += w * dx * dy;
        }

        // Smallest eigenvector of the 2x2 covariance matrix gives the unit line normal (a, b).
        let theta = 0.5 * (2.0 * sxy).atan2(sxx - syy);
        let na = -theta.sin();
        let nb = theta.cos();
        let nc = -(na * mx + nb * my);
        if !na.is_finite() || !nb.is_finite() || !nc.is_finite() {
            return None;
        }
        line = (na, nb, nc);

        for (i, &(x, y)) in points.iter().enumerate() {
            let r = (na * x + nb * y + nc).abs();
            weights[i] = if r <= delta { 1.0 } else { delta / r };
        }
    }

    Some(line)
}

/// Intersects two implicit 2D lines `a*x + b*y + c = 0`, returning `None` if the lines
/// are nearly parallel (`|det| < det_threshold`) or the intersection is non-finite.
pub(crate) fn intersect_lines(
    l1: (f64, f64, f64),
    l2: (f64, f64, f64),
    det_threshold: f64,
) -> Option<(f64, f64)> {
    let det = l1.0 * l2.1 - l2.0 * l1.1;
    if !det.is_finite() || det.abs() < det_threshold {
        return None;
    }
    let x = (l1.1 * l2.2 - l2.1 * l1.2) / det;
    let y = (l2.0 * l1.2 - l1.0 * l2.2) / det;
    if !x.is_finite() || !y.is_finite() {
        return None;
    }
    Some((x, y))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn line_angle_diff(l1: (f64, f64, f64), l2: (f64, f64, f64)) -> f64 {
        let dot = (l1.0 * l2.0 + l1.1 * l2.1).abs().clamp(0.0, 1.0);
        dot.acos()
    }

    #[test]
    fn fit_huber_line_recovers_line_with_outliers_for_detect_and_quad_params() {
        // True line: y = 0.25*x + 0.2  =>  0.25*x - y + 0.2 = 0
        let norm = (0.25f64 * 0.25 + 1.0).sqrt();
        let true_line = (0.25 / norm, -1.0 / norm, 0.2 / norm);

        let mut pts = Vec::new();
        for i in 0..20 {
            let x = 0.05 + i as f64 * 0.045;
            let y = 0.25 * x + 0.2;
            pts.push((x, y));
        }
        // Add two strong outliers (e.g. thumb occlusion)
        pts.push((0.40, 0.55));
        pts.push((0.60, 0.05));

        let detect_fit = fit_huber_line(&pts, 0.0045, 5, 1e-9).expect("detect params fit");
        let quad_fit = fit_huber_line(&pts, 0.004, 8, 1e-12).expect("quad params fit");

        for (label, fit) in [("detect", detect_fit), ("quad", quad_fit)] {
            let n = (fit.0 * fit.0 + fit.1 * fit.1).sqrt();
            assert!(
                (n - 1.0).abs() < 1e-12,
                "{label} normal not unit length: {n}"
            );
            let ang = line_angle_diff(fit, true_line);
            assert!(ang < 1e-3, "{label} angle error too large: {ang}");
            let residual_at_mid = (fit.0 * 0.5 + fit.1 * (0.25 * 0.5 + 0.2) + fit.2).abs();
            assert!(
                residual_at_mid < 1e-3,
                "{label} residual at midpoint too large: {residual_at_mid}"
            );
        }

        // Degenerate / invalid inputs return None
        assert!(fit_huber_line(&[(0.1, 0.2)], 0.0045, 5, 1e-9).is_none());
        assert!(fit_huber_line(&pts, 0.0045, 0, 1e-9).is_none());
        assert!(fit_huber_line(&pts, 0.0, 5, 1e-9).is_none());

        // Axis-aligned (sxy == 0) horizontal and vertical lines
        let horiz: Vec<(f64, f64)> = (0..10).map(|i| (i as f64 * 0.1, 0.35)).collect();
        let h_fit = fit_huber_line(&horiz, 0.0045, 5, 1e-9).expect("horizontal fit");
        assert!((h_fit.0).abs() < 1e-12 && (h_fit.1.abs() - 1.0).abs() < 1e-12);
        assert!((h_fit.0 * 0.5 + h_fit.1 * 0.35 + h_fit.2).abs() < 1e-12);

        let vert: Vec<(f64, f64)> = (0..10).map(|i| (0.65, i as f64 * 0.1)).collect();
        let v_fit = fit_huber_line(&vert, 0.004, 8, 1e-12).expect("vertical fit");
        assert!((v_fit.0.abs() - 1.0).abs() < 1e-12 && v_fit.1.abs() < 1e-12);
        assert!((v_fit.0 * 0.65 + v_fit.1 * 0.5 + v_fit.2).abs() < 1e-12);
    }

    #[test]
    fn intersect_lines_respects_determinant_threshold_and_finiteness() {
        // Exact perpendicular intersection: x = 0.3, y = 0.7
        let l_vert = (1.0, 0.0, -0.3);
        let l_horiz = (0.0, 1.0, -0.7);
        let (x, y) = intersect_lines(l_vert, l_horiz, 1e-4).expect("perpendicular intersection");
        assert!((x - 0.3).abs() < 1e-12 && (y - 0.7).abs() < 1e-12);

        // Nearly parallel lines with |det| = 1e-6: rejected by detect (1e-4), accepted by quad (1e-9)
        let l1 = (1.0, 0.0, -0.2);
        let l2 = (1.0, 1e-6, -0.2);
        assert!(intersect_lines(l1, l2, 1e-4).is_none());
        let (nx, ny) = intersect_lines(l1, l2, 1e-9).expect("quad threshold accepts det=1e-6");
        assert!((nx - 0.2).abs() < 1e-9 && ny.abs() < 1e-9);

        // Strictly parallel lines rejected by both thresholds
        let p1 = (1.0, 0.0, -0.2);
        let p2 = (1.0, 0.0, -0.8);
        assert!(intersect_lines(p1, p2, 1e-4).is_none());
        assert!(intersect_lines(p1, p2, 1e-9).is_none());

        // Non-finite coefficients return None
        assert!(intersect_lines((f64::NAN, 1.0, 0.0), l_horiz, 1e-9).is_none());
        assert!(intersect_lines((1.0, 0.0, f64::INFINITY), l_horiz, 1e-9).is_none());
    }
}
