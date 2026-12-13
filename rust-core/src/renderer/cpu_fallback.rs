use std::collections::HashMap;

use crate::lut::Lut3D;
use crate::timeline::{
    BlendMode, EvaluatedFramePlan, EvaluatedLayer, HdrTransferMode, MaskKind, VideoEffectKind,
};

/// Input RGBA8 pixel buffer supplied for a layer during CPU fallback rendering or tests.
pub struct CpuSourceFrame<'a> {
    pub width: u32,
    pub height: u32,
    pub rgba: &'a [u8],
    pub matte_width: u32,
    pub matte_height: u32,
    pub matte_alpha: Option<&'a [u8]>, // matte_width * matte_height 8-bit AI person cutout matte
}

/// Deterministic RGBA8 software compositor.
/// Powers both the crash-proof ultimate fallback when Vulkan & OpenGL ES both fail
/// AND deterministic pixel-level regression tests under `cargo test`.
pub fn render_frame_cpu(
    plan: &EvaluatedFramePlan,
    sources: &HashMap<String, CpuSourceFrame<'_>>,
    luts: &HashMap<String, Lut3D>,
    out_width: u32,
    out_height: u32,
) -> Vec<u8> {
    let w = out_width.max(1) as usize;
    let h = out_height.max(1) as usize;
    let mut canvas = vec![0u8; w * h * 4];

    // Fill studio background color
    let bg_a = ((plan.background_color_argb >> 24) & 0xFF) as u8;
    let bg_r = ((plan.background_color_argb >> 16) & 0xFF) as u8;
    let bg_g = ((plan.background_color_argb >> 8) & 0xFF) as u8;
    let bg_b = (plan.background_color_argb & 0xFF) as u8;
    for px in canvas.chunks_exact_mut(4) {
        px[0] = bg_r;
        px[1] = bg_g;
        px[2] = bg_b;
        px[3] = bg_a;
    }

    for layer in &plan.layers {
        if layer.missing_media {
            draw_missing_media_banner(&mut canvas, w, h);
            continue;
        }
        let Some(src) = sources.get(&layer.clip_id) else {
            continue;
        };
        if src.width == 0 || src.height == 0 || src.rgba.len() < (src.width * src.height * 4) as usize {
            continue;
        }
        let lut = layer.color.lut_id.as_deref().and_then(|id| luts.get(id));
        let outgoing = layer
            .outgoing_clip_id
            .as_deref()
            .and_then(|id| sources.get(id));
        composite_layer_cpu(&mut canvas, w, h, layer, src, outgoing, lut);
    }

    canvas
}

fn composite_layer_cpu(
    canvas: &mut [u8],
    dst_w: usize,
    dst_h: usize,
    layer: &EvaluatedLayer,
    src: &CpuSourceFrame<'_>,
    outgoing: Option<&CpuSourceFrame<'_>>,
    lut: Option<&Lut3D>,
) {
    let t = &layer.transform;
    let rot = -t.rotation_deg.to_radians();
    let cs = rot.cos();
    let sn = rot.sin();
    let sx = t.scale_x.max(0.01);
    let sy = t.scale_y.max(0.01);

    for y in 0..dst_h {
        let v = (y as f32 + 0.5) / dst_h as f32;
        for x in 0..dst_w {
            let u = (x as f32 + 0.5) / dst_w as f32;
            let cx = u - 0.5 - t.x;
            let cy = v - 0.5 - t.y;
            let rx = cx * cs - cy * sn;
            let ry = cx * sn + cy * cs;
            let mut su = rx / sx + 0.5;
            let mut sv = ry / sy + 0.5;
            if t.flip_h {
                su = 1.0 - su;
            }
            if t.flip_v {
                sv = 1.0 - sv;
            }
            if su < t.crop_left || su > t.crop_right || sv < t.crop_top || sv > t.crop_bottom
                || !(0.0..=1.0).contains(&su)
                || !(0.0..=1.0).contains(&sv)
            {
                continue;
            }

            let mut px = sample_bilinear(src, su, sv);

            // Transition cross-dissolve / dip fallback
            if let (Some(prog), Some(out_src)) = (layer.transition_progress, outgoing) {
                let prev_px = sample_bilinear(out_src, su, sv);
                let p = prog.clamp(0.0, 1.0);
                for c in 0..4 {
                    px[c] = prev_px[c] * (1.0 - p) + px[c] * p;
                }
            }

            // HDR->SDR tone mapping fallback
            match layer.hdr_transfer {
                HdrTransferMode::Sdr => {}
                HdrTransferMode::Hlg | HdrTransferMode::Pq => {
                    for c in 0..3 {
                        let lin = px[c] * px[c];
                        px[c] = (lin / (1.0 + lin * 0.55)).powf(1.0 / 2.2).clamp(0.0, 1.0);
                    }
                }
            }

            // Color grading
            let mut rgb = apply_color_cpu([px[0], px[1], px[2]], su, sv, layer, lut);

            // Core VFX subset (B&W, Sepia, RGB split)
            for fx in &layer.effects {
                let amt = fx.intensity.clamp(0.0, 1.0);
                match fx.kind {
                    VideoEffectKind::BlackAndWhite => {
                        let g = 0.299 * rgb[0] + 0.587 * rgb[1] + 0.114 * rgb[2];
                        rgb = [lerp(rgb[0], g, amt), lerp(rgb[1], g, amt), lerp(rgb[2], g, amt)];
                    }
                    VideoEffectKind::Sepia => {
                        let sr = (0.393 * rgb[0] + 0.769 * rgb[1] + 0.189 * rgb[2]).min(1.0);
                        let sg = (0.349 * rgb[0] + 0.686 * rgb[1] + 0.168 * rgb[2]).min(1.0);
                        let sb = (0.272 * rgb[0] + 0.534 * rgb[1] + 0.131 * rgb[2]).min(1.0);
                        rgb = [lerp(rgb[0], sr, amt), lerp(rgb[1], sg, amt), lerp(rgb[2], sb, amt)];
                    }
                    VideoEffectKind::RgbSplit => {
                        let r_s = sample_bilinear(src, (su + 0.015 * amt).clamp(0.0, 1.0), sv)[0];
                        let b_s = sample_bilinear(src, (su - 0.015 * amt).clamp(0.0, 1.0), sv)[2];
                        rgb[0] = r_s;
                        rgb[2] = b_s;
                    }
                    _ => {}
                }
            }

            let mut alpha = px[3] * t.opacity.clamp(0.0, 1.0);

            // Chroma Key + spill suppression
            if let Some(ck) = &layer.chroma_key {
                if ck.enabled {
                    let dr = rgb[0] - ck.key_r;
                    let dg = rgb[1] - ck.key_g;
                    let db = rgb[2] - ck.key_b;
                    let dist = (dr * dr + dg * dg + db * db).sqrt();
                    let sim = ck.similarity.max(0.01);
                    let sm = ck.smoothness.max(0.01);
                    alpha *= smoothstep(sim, sim + sm, dist);
                    if ck.spill_suppression > 0.001 {
                        let luma = 0.299 * rgb[0] + 0.587 * rgb[1] + 0.114 * rgb[2];
                        let spill = (1.0 - smoothstep(sim, sim + sm * 2.5, dist)) * ck.spill_suppression;
                        rgb = [lerp(rgb[0], luma, spill), lerp(rgb[1], luma, spill), lerp(rgb[2], luma, spill)];
                    }
                }
            }

            // Mask
            if let Some(m) = &layer.mask {
                if m.kind != MaskKind::None {
                    let dx = su - m.center_x;
                    let dy = sv - m.center_y;
                    let mr = -m.rotation_deg.to_radians();
                    let pxm = dx * mr.cos() - dy * mr.sin();
                    let pym = dx * mr.sin() + dy * mr.cos();
                    let f = m.feather.max(0.002);
                    let mut mask_val = match m.kind {
                        MaskKind::None => 1.0,
                        MaskKind::Split => smoothstep(-f, f, pym),
                        MaskKind::Circle => {
                            let rxm = (m.width * 0.5).max(0.01);
                            let rym = (m.height * 0.5).max(0.01);
                            let d = ((pxm / rxm).powi(2) + (pym / rym).powi(2)).sqrt();
                            1.0 - smoothstep(1.0 - f, 1.0 + f, d)
                        }
                        MaskKind::Rectangle => {
                            let d = (pxm.abs() - m.width * 0.5).max(pym.abs() - m.height * 0.5);
                            1.0 - smoothstep(-f, f, d)
                        }
                        MaskKind::Mirror => {
                            let band = (m.height * 0.5).max(0.01);
                            1.0 - smoothstep(band - f, band + f, pym.abs())
                        }
                    };
                    if m.invert {
                        mask_val = 1.0 - mask_val;
                    }
                    alpha *= mask_val;
                }
            }

            // AI Person Cutout matte
            if layer.ai_cutout_enabled && src.matte_width > 0 && src.matte_height > 0 {
                if let Some(matte) = src.matte_alpha {
                    let mw = src.matte_width as usize;
                    let mh = src.matte_height as usize;
                    let mx = ((su * (mw - 1) as f32).round() as usize).min(mw - 1);
                    let my = ((sv * (mh - 1) as f32).round() as usize).min(mh - 1);
                    let midx = my * mw + mx;
                    if midx < matte.len() {
                        let m_val = matte[midx] as f32 / 255.0;
                        let feather = layer.ai_cutout_feather.clamp(0.001, 0.49);
                        alpha *= smoothstep(0.5 - feather, 0.5 + feather, m_val);
                    }
                }
            }

            let dst_idx = (y * dst_w + x) * 4;
            let dst_r = canvas[dst_idx] as f32 / 255.0;
            let dst_g = canvas[dst_idx + 1] as f32 / 255.0;
            let dst_b = canvas[dst_idx + 2] as f32 / 255.0;
            let dst_a = canvas[dst_idx + 3] as f32 / 255.0;

            let blended = blend_rgb([dst_r, dst_g, dst_b], rgb, layer.blend_mode);
            let a = alpha.clamp(0.0, 1.0);
            canvas[dst_idx] = (lerp(dst_r, blended[0], a).clamp(0.0, 1.0) * 255.0).round() as u8;
            canvas[dst_idx + 1] = (lerp(dst_g, blended[1], a).clamp(0.0, 1.0) * 255.0).round() as u8;
            canvas[dst_idx + 2] = (lerp(dst_b, blended[2], a).clamp(0.0, 1.0) * 255.0).round() as u8;
            canvas[dst_idx + 3] = ((dst_a + a * (1.0 - dst_a)).clamp(0.0, 1.0) * 255.0).round() as u8;
        }
    }
}

fn draw_missing_media_banner(canvas: &mut [u8], w: usize, h: usize) {
    // Distinct diagonal dark-amber warning stripe pattern so Missing Media never crashes or shows blank black
    for y in 0..h {
        for x in 0..w {
            let stripe = ((x + y) / 16) % 2 == 0;
            let idx = (y * w + x) * 4;
            if stripe {
                canvas[idx] = 56;
                canvas[idx + 1] = 32;
                canvas[idx + 2] = 24;
            } else {
                canvas[idx] = 24;
                canvas[idx + 1] = 20;
                canvas[idx + 2] = 24;
            }
            canvas[idx + 3] = 255;
        }
    }
}

fn apply_color_cpu(mut rgb: [f32; 3], u: f32, v: f32, layer: &EvaluatedLayer, lut: Option<&Lut3D>) -> [f32; 3] {
    let c = &layer.color;
    let exp = 2.0f32.powf(c.exposure);
    for ch in &mut rgb {
        *ch = (*ch * exp + c.brightness - 0.5) * (1.0 + c.contrast) + 0.5;
    }
    rgb[0] += c.temperature * 0.14;
    rgb[2] -= c.temperature * 0.14;
    rgb[1] += c.tint * 0.10;
    let luma = 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2];
    for ch in &mut rgb {
        *ch = lerp(luma, *ch, 1.0 + c.saturation);
        if c.fade > 0.001 {
            *ch = lerp(*ch, 0.08 + *ch * 0.85, c.fade);
        }
        *ch = ch.clamp(0.0, 1.0);
    }
    if let Some(lut3d) = lut {
        if c.lut_intensity > 0.001 {
            let graded = lut3d.sample(rgb[0], rgb[1], rgb[2]);
            let k = c.lut_intensity.clamp(0.0, 1.0);
            rgb = [lerp(rgb[0], graded[0], k), lerp(rgb[1], graded[1], k), lerp(rgb[2], graded[2], k)];
        }
    }
    if c.vignette > 0.001 {
        let d = ((u - 0.5).powi(2) + (v - 0.5).powi(2)).sqrt();
        let vig = smoothstep(0.35, 0.92, d) * c.vignette * 0.85;
        for ch in &mut rgb {
            *ch = (*ch * (1.0 - vig)).clamp(0.0, 1.0);
        }
    }
    rgb
}

fn blend_rgb(base: [f32; 3], top: [f32; 3], mode: BlendMode) -> [f32; 3] {
    let mut out = [0.0f32; 3];
    for i in 0..3 {
        let b = base[i];
        let t = top[i];
        out[i] = match mode {
            BlendMode::Normal => t,
            BlendMode::Screen => 1.0 - (1.0 - b) * (1.0 - t),
            BlendMode::Multiply => b * t,
            BlendMode::Overlay => if b < 0.5 { 2.0 * b * t } else { 1.0 - 2.0 * (1.0 - b) * (1.0 - t) },
            BlendMode::Add => (b + t).min(1.0),
            BlendMode::Darken => b.min(t),
            BlendMode::Lighten => b.max(t),
        };
    }
    out
}

fn sample_bilinear(src: &CpuSourceFrame<'_>, u: f32, v: f32) -> [f32; 4] {
    let fx = u.clamp(0.0, 1.0) * (src.width - 1) as f32;
    let fy = v.clamp(0.0, 1.0) * (src.height - 1) as f32;
    let x0 = fx.floor() as u32;
    let y0 = fy.floor() as u32;
    let x1 = (x0 + 1).min(src.width - 1);
    let y1 = (y0 + 1).min(src.height - 1);
    let dx = fx - x0 as f32;
    let dy = fy - y0 as f32;

    let p00 = px_at(src, x0, y0);
    let p10 = px_at(src, x1, y0);
    let p01 = px_at(src, x0, y1);
    let p11 = px_at(src, x1, y1);

    let mut out = [0.0f32; 4];
    for c in 0..4 {
        let top = lerp(p00[c], p10[c], dx);
        let bot = lerp(p01[c], p11[c], dx);
        out[c] = lerp(top, bot, dy);
    }
    out
}

#[inline]
fn px_at(src: &CpuSourceFrame<'_>, x: u32, y: u32) -> [f32; 4] {
    let i = ((y * src.width + x) * 4) as usize;
    [
        src.rgba[i] as f32 / 255.0,
        src.rgba[i + 1] as f32 / 255.0,
        src.rgba[i + 2] as f32 / 255.0,
        src.rgba[i + 3] as f32 / 255.0,
    ]
}

#[inline]
fn lerp(a: f32, b: f32, t: f32) -> f32 {
    a + (b - a) * t
}

#[inline]
fn smoothstep(edge0: f32, edge1: f32, x: f32) -> f32 {
    let t = ((x - edge0) / (edge1 - edge0).max(1e-6)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::timeline::{AspectRatio, ChromaKeySpec, Clip, ClipMediaKind, Project};

    #[test]
    fn cpu_compositor_applies_chroma_key_and_ai_matte() {
        let mut p = Project::new("p", "PixelTest", AspectRatio::Square1x1, 0);
        p.background_color_argb = 0xFF0000FF; // solid blue canvas
        let mut clip = Clip::new_media("c1", ClipMediaKind::Video, None, "GreenScreen", 0, 1_000_000);
        clip.chroma_key = Some(ChromaKeySpec {
            enabled: true,
            key_r: 0.0,
            key_g: 1.0,
            key_b: 0.0,
            similarity: 0.3,
            smoothness: 0.1,
            spill_suppression: 0.5,
        });
        p.tracks[0].clips.push(clip);

        // Pure green source -> keyed out -> canvas blue shines through
        let green = vec![0u8, 255, 0, 255].repeat(16);
        let mut sources = HashMap::new();
        sources.insert(
            "c1".to_string(),
            CpuSourceFrame {
                width: 4,
                height: 4,
                rgba: &green,
                matte_width: 0,
                matte_height: 0,
                matte_alpha: None,
            },
        );

        let plan = p.evaluate_frame(500_000);
        let out = render_frame_cpu(&plan, &sources, &HashMap::new(), 4, 4);
        assert_eq!(&out[0..4], &[0, 0, 255, 255]);
    }

    #[test]
    fn cpu_compositor_scales_lower_res_ai_matte() {
        let mut p = Project::new("p", "MatteScaleTest", AspectRatio::Square1x1, 0);
        p.background_color_argb = 0xFF0000FF; // blue background
        let mut clip = Clip::new_media("c1", ClipMediaKind::Video, None, "Subject", 0, 1_000_000);
        clip.ai_cutout_enabled = true;
        clip.ai_cutout_feather = 0.05;
        p.tracks[0].clips.push(clip);

        // 4x4 solid red source with a 2x2 matte (left half opaque 255, right half transparent 0)
        let red = vec![255u8, 0, 0, 255].repeat(16);
        let matte = vec![255u8, 0, 255, 0];
        let mut sources = HashMap::new();
        sources.insert(
            "c1".to_string(),
            CpuSourceFrame {
                width: 4,
                height: 4,
                rgba: &red,
                matte_width: 2,
                matte_height: 2,
                matte_alpha: Some(&matte),
            },
        );

        let plan = p.evaluate_frame(500_000);
        let out = render_frame_cpu(&plan, &sources, &HashMap::new(), 4, 4);
        // Top-left pixel (x=0, y=0) -> matte 255 -> red
        assert_eq!(&out[0..4], &[255, 0, 0, 255]);
        // Top-right pixel (x=3, y=0) -> matte 0 -> blue background
        assert_eq!(&out[12..16], &[0, 0, 255, 255]);
    }

    #[test]
    fn missing_media_renders_non_crashing_pattern() {
        let mut p = Project::new("p", "Missing", AspectRatio::Square1x1, 0);
        let mut clip = Clip::new_media("c1", ClipMediaKind::Video, Some("content://gone".into()), "Gone", 0, 1_000_000);
        clip.missing_media = true;
        p.tracks[0].clips.push(clip);

        let plan = p.evaluate_frame(200_000);
        let out = render_frame_cpu(&plan, &HashMap::new(), &HashMap::new(), 32, 32);
        assert_eq!(out.len(), 32 * 32 * 4);
        assert_eq!(out[3], 255);
    }
}
