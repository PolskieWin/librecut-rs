use std::collections::HashMap;

use serde::{Deserialize, Serialize};

use crate::lut::Lut3D;
use crate::timeline::{EvaluatedFramePlan, EvaluatedLayer, MaskKind, VideoEffectKind};

/// Uniform packet matching BOTH `shaders/vulkan/composite.comp` (`LayerParams`)
/// and `shaders/gles/composite.frag` (`uCanvasAndSrc`..`uMatteParams`) 1:1.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ShaderLayerUniforms {
    pub clip_id: String,
    pub source_uri: Option<String>,
    pub missing_media: bool,
    pub source_time_us: i64,
    pub media_kind: String,
    pub canvas_and_src: [f32; 4],
    pub transform0: [f32; 4],
    pub transform1: [f32; 4],
    pub crop_rect: [f32; 4],
    pub color0: [f32; 4],
    pub color1: [f32; 4],
    pub color2: [f32; 4],
    pub lut_params: [f32; 4],
    pub lut_id: Option<String>,
    pub effect_params: [f32; 4],
    pub chroma0: [f32; 4],
    pub chroma1: [f32; 4],
    pub mask0: [f32; 4],
    pub mask1: [f32; 4],
    pub matte_params: [f32; 4],
    pub transition_id: i32,
    pub transition_progress: f32,
    pub outgoing_clip_id: Option<String>,
    pub outgoing_source_uri: Option<String>,
    pub outgoing_source_time_us: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GpuDrawPlan {
    pub time_us: i64,
    pub canvas_width: u32,
    pub canvas_height: u32,
    pub bg_rgba: [f32; 4],
    pub layers: Vec<ShaderLayerUniforms>,
}

/// Converts a Rust `EvaluatedFramePlan` into GPU-ready uniform blocks shared identically
/// between the Vulkan SPIR-V pipeline and the OpenGL ES 3.0+ fragment pipeline.
pub fn build_gpu_draw_plan(
    plan: &EvaluatedFramePlan,
    luts: &HashMap<String, Lut3D>,
) -> GpuDrawPlan {
    let a = ((plan.background_color_argb >> 24) & 0xFF) as f32 / 255.0;
    let r = ((plan.background_color_argb >> 16) & 0xFF) as f32 / 255.0;
    let g = ((plan.background_color_argb >> 8) & 0xFF) as f32 / 255.0;
    let b = (plan.background_color_argb & 0xFF) as f32 / 255.0;

    let layers = plan
        .layers
        .iter()
        .enumerate()
        .map(|(pass_idx, layer)| layer_to_uniforms(layer, plan.canvas_width, plan.canvas_height, pass_idx, luts))
        .collect();

    GpuDrawPlan {
        time_us: plan.time_us,
        canvas_width: plan.canvas_width,
        canvas_height: plan.canvas_height,
        bg_rgba: [r, g, b, a],
        layers,
    }
}

fn layer_to_uniforms(
    layer: &EvaluatedLayer,
    canvas_w: u32,
    canvas_h: u32,
    pass_idx: usize,
    luts: &HashMap<String, Lut3D>,
) -> ShaderLayerUniforms {
    let t = &layer.transform;
    let c = &layer.color;

    let lut_size = c
        .lut_id
        .as_deref()
        .and_then(|id| luts.get(id))
        .map(|l| l.size as f32)
        .unwrap_or(0.0);
    let lut_enabled = if lut_size >= 2.0 && c.lut_intensity > 0.001 { 1.0 } else { 0.0 };

    let primary_fx = layer.effects.first();
    let fx_id = primary_fx
        .map(|e| e.kind.shader_id() as f32)
        .unwrap_or(0.0);
    let fx_intensity = primary_fx.map(|e| e.intensity.clamp(0.0, 1.0)).unwrap_or(0.0);
    let fx_speed = primary_fx.map(|e| e.speed.max(0.1)).unwrap_or(1.0);

    let (ch_en, kr, kg, kb, ch_sim, ch_sm, ch_spill) = if let Some(ck) = &layer.chroma_key {
        if ck.enabled {
            (1.0, ck.key_r, ck.key_g, ck.key_b, ck.similarity, ck.smoothness, ck.spill_suppression)
        } else {
            (0.0, 0.0, 1.0, 0.0, 0.3, 0.1, 0.0)
        }
    } else {
        (0.0, 0.0, 1.0, 0.0, 0.3, 0.1, 0.0)
    };

    let (m_id, m_cx, m_cy, m_w, m_h, m_rot, m_f, m_inv) = if let Some(m) = &layer.mask {
        if m.kind != MaskKind::None {
            (
                m.kind.shader_id() as f32,
                m.center_x,
                m.center_y,
                m.width,
                m.height,
                m.rotation_deg.to_radians(),
                m.feather,
                if m.invert { 1.0 } else { 0.0 },
            )
        } else {
            (0.0, 0.5, 0.5, 1.0, 1.0, 0.0, 0.05, 0.0)
        }
    } else {
        (0.0, 0.5, 0.5, 1.0, 1.0, 0.0, 0.05, 0.0)
    };

    let _ = VideoEffectKind::Glitch; // keep import explicit for shader ID sync

    ShaderLayerUniforms {
        clip_id: layer.clip_id.clone(),
        source_uri: layer.source_uri.clone(),
        missing_media: layer.missing_media,
        source_time_us: layer.source_time_us,
        media_kind: format!("{:?}", layer.media_kind),
        canvas_and_src: [canvas_w as f32, canvas_h as f32, canvas_w as f32, canvas_h as f32],
        transform0: [t.x, t.y, t.scale_x.max(0.01), t.scale_y.max(0.01)],
        transform1: [
            t.rotation_deg.to_radians(),
            t.opacity.clamp(0.0, 1.0),
            if t.flip_h { 1.0 } else { 0.0 },
            if t.flip_v { 1.0 } else { 0.0 },
        ],
        crop_rect: [t.crop_left, t.crop_top, t.crop_right, t.crop_bottom],
        color0: [c.brightness, c.contrast, c.saturation, c.exposure],
        color1: [c.highlights, c.shadows, c.temperature, c.tint],
        color2: [c.sharpen, c.vignette, c.fade, c.grain],
        lut_params: [
            lut_enabled,
            lut_size,
            c.lut_intensity.clamp(0.0, 1.0),
            layer.hdr_transfer.shader_id() as f32,
        ],
        lut_id: c.lut_id.clone(),
        effect_params: [fx_id, fx_intensity, fx_speed, layer.local_time_sec],
        chroma0: [ch_en, kr, kg, kb],
        chroma1: [ch_sim, ch_sm, ch_spill, layer.blend_mode.shader_id() as f32],
        mask0: [m_id, m_cx, m_cy, m_w],
        mask1: [m_h, m_rot, m_f, m_inv],
        matte_params: [
            if layer.ai_cutout_enabled { 1.0 } else { 0.0 },
            layer.ai_cutout_feather,
            0.0,
            pass_idx as f32,
        ],
        transition_id: layer.transition_kind.map(|tk| tk.shader_id()).unwrap_or(-1),
        transition_progress: layer.transition_progress.unwrap_or(0.0),
        outgoing_clip_id: layer.outgoing_clip_id.clone(),
        outgoing_source_uri: layer.outgoing_source_uri.clone(),
        outgoing_source_time_us: layer.outgoing_source_time_us.unwrap_or(0),
    }
}
