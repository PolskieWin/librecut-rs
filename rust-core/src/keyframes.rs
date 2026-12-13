use crate::timeline::{Clip, EasingKind, EvaluatedTransform, Keyframe};

/// Evaluates a clip's transform at `local_time_us` (microseconds since clip start),
/// interpolating between adjacent keyframes using the outgoing keyframe's easing curve.
pub fn evaluate_transform(clip: &Clip, local_time_us: i64) -> EvaluatedTransform {
    let base = &clip.transform;
    if clip.keyframes.is_empty() {
        return EvaluatedTransform {
            x: base.x,
            y: base.y,
            scale_x: base.scale_x,
            scale_y: base.scale_y,
            rotation_deg: base.rotation_deg,
            opacity: base.opacity.clamp(0.0, 1.0),
            flip_h: base.flip_h,
            flip_v: base.flip_v,
            crop_left: base.crop_left,
            crop_top: base.crop_top,
            crop_right: base.crop_right,
            crop_bottom: base.crop_bottom,
        };
    }

    let mut sorted: Vec<&Keyframe> = clip.keyframes.iter().collect();
    sorted.sort_by_key(|k| k.time_us);

    let (x, y, sx, sy, rot, op) = if local_time_us <= sorted[0].time_us {
        let k = sorted[0];
        (k.x, k.y, k.scale_x, k.scale_y, k.rotation_deg, k.opacity)
    } else if local_time_us >= sorted[sorted.len() - 1].time_us {
        let k = sorted[sorted.len() - 1];
        (k.x, k.y, k.scale_x, k.scale_y, k.rotation_deg, k.opacity)
    } else {
        let mut prev = sorted[0];
        let mut next = sorted[sorted.len() - 1];
        for pair in sorted.windows(2) {
            if local_time_us >= pair[0].time_us && local_time_us <= pair[1].time_us {
                prev = pair[0];
                next = pair[1];
                break;
            }
        }
        let span = (next.time_us - prev.time_us).max(1) as f32;
        let raw_t = ((local_time_us - prev.time_us) as f32 / span).clamp(0.0, 1.0);
        let t = apply_easing(prev.easing, raw_t, prev.bezier_p1, prev.bezier_p2);
        (
            lerp(prev.x, next.x, t),
            lerp(prev.y, next.y, t),
            lerp(prev.scale_x, next.scale_x, t),
            lerp(prev.scale_y, next.scale_y, t),
            lerp(prev.rotation_deg, next.rotation_deg, t),
            lerp(prev.opacity, next.opacity, t),
        )
    };

    EvaluatedTransform {
        x,
        y,
        scale_x: sx.max(0.01),
        scale_y: sy.max(0.01),
        rotation_deg: rot,
        opacity: op.clamp(0.0, 1.0),
        flip_h: base.flip_h,
        flip_v: base.flip_v,
        crop_left: base.crop_left,
        crop_top: base.crop_top,
        crop_right: base.crop_right,
        crop_bottom: base.crop_bottom,
    }
}

pub fn apply_easing(kind: EasingKind, t: f32, p1: [f32; 2], p2: [f32; 2]) -> f32 {
    let t = t.clamp(0.0, 1.0);
    match kind {
        EasingKind::Linear => t,
        EasingKind::EaseIn => t * t * t,
        EasingKind::EaseOut => 1.0 - (1.0 - t).powi(3),
        EasingKind::EaseInOut => {
            if t < 0.5 {
                4.0 * t * t * t
            } else {
                1.0 - (-2.0 * t + 2.0).powi(3) / 2.0
            }
        }
        EasingKind::CubicBezier => eval_cubic_bezier(t, p1[0], p1[1], p2[0], p2[1]),
    }
}

/// Solves x(u) = t with Newton-Raphson (plus bisection fallback) and returns y(u).
fn eval_cubic_bezier(t: f32, x1: f32, y1: f32, x2: f32, y2: f32) -> f32 {
    let x1 = x1.clamp(0.0, 1.0);
    let x2 = x2.clamp(0.0, 1.0);
    let mut lo = 0.0f32;
    let mut hi = 1.0f32;
    let mut u = t;
    for _ in 0..12 {
        let xu = cubic_sample(u, x1, x2);
        let err = xu - t;
        if err.abs() < 1e-5 {
            break;
        }
        if err < 0.0 {
            lo = u;
        } else {
            hi = u;
        }
        let dx = cubic_derivative(u, x1, x2);
        if dx.abs() > 1e-5 {
            let candidate = u - err / dx;
            if candidate > lo && candidate < hi {
                u = candidate;
                continue;
            }
        }
        u = 0.5 * (lo + hi);
    }
    cubic_sample(u, y1, y2)
}

fn cubic_sample(u: f32, p1: f32, p2: f32) -> f32 {
    let inv = 1.0 - u;
    3.0 * inv * inv * u * p1 + 3.0 * inv * u * u * p2 + u * u * u
}

fn cubic_derivative(u: f32, p1: f32, p2: f32) -> f32 {
    let inv = 1.0 - u;
    3.0 * inv * inv * p1 + 6.0 * inv * u * (p2 - p1) + 3.0 * u * u * (1.0 - p2)
}

#[inline]
fn lerp(a: f32, b: f32, t: f32) -> f32 {
    a + (b - a) * t
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::timeline::ClipMediaKind;

    #[test]
    fn interpolates_linear_and_ease_in_out() {
        let mut clip = Clip::new_media("c1", ClipMediaKind::Video, None, "A", 0, 2_000_000);
        clip.keyframes.push(Keyframe {
            time_us: 0,
            x: 0.0,
            y: 0.0,
            scale_x: 1.0,
            scale_y: 1.0,
            rotation_deg: 0.0,
            opacity: 0.0,
            easing: EasingKind::Linear,
            bezier_p1: [0.25, 0.1],
            bezier_p2: [0.25, 1.0],
        });
        clip.keyframes.push(Keyframe {
            time_us: 1_000_000,
            x: 1.0,
            y: -0.5,
            scale_x: 2.0,
            scale_y: 2.0,
            rotation_deg: 90.0,
            opacity: 1.0,
            easing: EasingKind::EaseInOut,
            bezier_p1: [0.25, 0.1],
            bezier_p2: [0.25, 1.0],
        });

        let mid = evaluate_transform(&clip, 500_000);
        assert!((mid.x - 0.5).abs() < 1e-4);
        assert!((mid.y - (-0.25)).abs() < 1e-4);
        assert!((mid.rotation_deg - 45.0).abs() < 1e-4);
        assert!((mid.opacity - 0.5).abs() < 1e-4);

        let bez = apply_easing(EasingKind::CubicBezier, 0.5, [0.42, 0.0], [0.58, 1.0]);
        assert!((bez - 0.5).abs() < 0.02);
    }
}
