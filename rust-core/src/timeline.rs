use serde::{Deserialize, Serialize};

pub const MAX_CONCURRENT_VIDEO_TRACKS: usize = 3;
pub const MIN_CLIP_DURATION_US: i64 = 100_000; // 0.1s
pub const MIN_SPEED: f32 = 0.1;
pub const MAX_SPEED: f32 = 10.0;
pub const MIN_TRANSITION_US: i64 = 100_000; // 0.1s
pub const MAX_TRANSITION_US: i64 = 2_000_000; // 2.0s

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AspectRatio {
    Portrait9x16,
    Landscape16x9,
    Square1x1,
    Social4x5,
    Cinema21x9,
}

impl AspectRatio {
    pub fn default_dimensions(self) -> (u32, u32) {
        match self {
            AspectRatio::Portrait9x16 => (1080, 1920),
            AspectRatio::Landscape16x9 => (1920, 1080),
            AspectRatio::Square1x1 => (1080, 1080),
            AspectRatio::Social4x5 => (1080, 1350),
            AspectRatio::Cinema21x9 => (2520, 1080),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TrackKind {
    MainVideo,
    OverlayVideo,
    Text,
    Sticker,
    Audio,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ClipMediaKind {
    Video,
    Photo,
    Audio,
    Text,
    Sticker,
    FreezeFrame,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum FitMode {
    #[default]
    Fit,
    Fill,
    Crop,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum SpeedCurvePreset {
    #[default]
    None,
    Montage,
    Hero,
    Bullet,
    JumpCut,
    FlashIn,
    FlashOut,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum EasingKind {
    #[default]
    Linear,
    EaseIn,
    EaseOut,
    EaseInOut,
    CubicBezier,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum BlendMode {
    #[default]
    Normal,
    Screen,
    Multiply,
    Overlay,
    Add,
    Darken,
    Lighten,
}

impl BlendMode {
    pub fn shader_id(self) -> i32 {
        match self {
            BlendMode::Normal => 0,
            BlendMode::Screen => 1,
            BlendMode::Multiply => 2,
            BlendMode::Overlay => 3,
            BlendMode::Add => 4,
            BlendMode::Darken => 5,
            BlendMode::Lighten => 6,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum VideoEffectKind {
    Glitch,
    RgbSplit,
    Blur,
    VhsRetro,
    Shake,
    ZoomPulse,
    BlackAndWhite,
    Sepia,
    EdgeGlow,
}

impl VideoEffectKind {
    pub fn shader_id(self) -> i32 {
        match self {
            VideoEffectKind::Glitch => 1,
            VideoEffectKind::RgbSplit => 2,
            VideoEffectKind::Blur => 3,
            VideoEffectKind::VhsRetro => 4,
            VideoEffectKind::Shake => 5,
            VideoEffectKind::ZoomPulse => 6,
            VideoEffectKind::BlackAndWhite => 7,
            VideoEffectKind::Sepia => 8,
            VideoEffectKind::EdgeGlow => 9,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TransitionKind {
    CrossDissolve,
    DipToBlack,
    DipToWhite,
    SlideLeft,
    SlideRight,
    SlideUp,
    SlideDown,
    ZoomIn,
    ZoomOut,
    WhipBlur,
    GlitchCut,
    Wipe,
    Spin,
}

impl TransitionKind {
    pub fn shader_id(self) -> i32 {
        match self {
            TransitionKind::CrossDissolve => 0,
            TransitionKind::DipToBlack => 1,
            TransitionKind::DipToWhite => 2,
            TransitionKind::SlideLeft => 3,
            TransitionKind::SlideRight => 4,
            TransitionKind::SlideUp => 5,
            TransitionKind::SlideDown => 6,
            TransitionKind::ZoomIn => 7,
            TransitionKind::ZoomOut => 8,
            TransitionKind::WhipBlur => 9,
            TransitionKind::GlitchCut => 10,
            TransitionKind::Wipe => 11,
            TransitionKind::Spin => 12,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum MaskKind {
    #[default]
    None,
    Split,
    Circle,
    Rectangle,
    Mirror,
}

impl MaskKind {
    pub fn shader_id(self) -> i32 {
        match self {
            MaskKind::None => 0,
            MaskKind::Split => 1,
            MaskKind::Circle => 2,
            MaskKind::Rectangle => 3,
            MaskKind::Mirror => 4,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum TextAnimationKind {
    #[default]
    None,
    Fade,
    Pop,
    SlideUp,
    Typewriter,
    Bounce,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum VoicePreset {
    #[default]
    Normal,
    Deep,
    Chipmunk,
    Echo,
    LoFi,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum HdrTransferMode {
    #[default]
    Sdr,
    Hlg,
    Pq,
}

impl HdrTransferMode {
    pub fn shader_id(self) -> i32 {
        match self {
            HdrTransferMode::Sdr => 0,
            HdrTransferMode::Hlg => 1,
            HdrTransferMode::Pq => 2,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TransformParams {
    pub x: f32,
    pub y: f32,
    pub scale_x: f32,
    pub scale_y: f32,
    pub rotation_deg: f32,
    pub opacity: f32,
    pub flip_h: bool,
    pub flip_v: bool,
    pub fit_mode: FitMode,
    pub crop_left: f32,
    pub crop_top: f32,
    pub crop_right: f32,
    pub crop_bottom: f32,
}

impl Default for TransformParams {
    fn default() -> Self {
        Self {
            x: 0.0,
            y: 0.0,
            scale_x: 1.0,
            scale_y: 1.0,
            rotation_deg: 0.0,
            opacity: 1.0,
            flip_h: false,
            flip_v: false,
            fit_mode: FitMode::Fit,
            crop_left: 0.0,
            crop_top: 0.0,
            crop_right: 1.0,
            crop_bottom: 1.0,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Keyframe {
    pub time_us: i64,
    pub x: f32,
    pub y: f32,
    pub scale_x: f32,
    pub scale_y: f32,
    pub rotation_deg: f32,
    pub opacity: f32,
    pub easing: EasingKind,
    #[serde(default = "default_bezier")]
    pub bezier_p1: [f32; 2],
    #[serde(default = "default_bezier_p2")]
    pub bezier_p2: [f32; 2],
}

fn default_bezier() -> [f32; 2] {
    [0.25, 0.1]
}

fn default_bezier_p2() -> [f32; 2] {
    [0.25, 1.0]
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ColorAdjust {
    pub brightness: f32,  // -1.0..1.0
    pub contrast: f32,    // -1.0..1.0
    pub saturation: f32,  // -1.0..1.0
    pub exposure: f32,    // -2.0..2.0
    pub highlights: f32,  // -1.0..1.0
    pub shadows: f32,     // -1.0..1.0
    pub temperature: f32, // -1.0..1.0
    pub tint: f32,        // -1.0..1.0
    pub sharpen: f32,     // 0.0..1.0
    pub vignette: f32,    // 0.0..1.0
    pub fade: f32,        // 0.0..1.0
    pub grain: f32,       // 0.0..1.0
    pub lut_id: Option<String>,
    pub lut_intensity: f32, // 0.0..1.0
}

impl Default for ColorAdjust {
    fn default() -> Self {
        Self {
            brightness: 0.0,
            contrast: 0.0,
            saturation: 0.0,
            exposure: 0.0,
            highlights: 0.0,
            shadows: 0.0,
            temperature: 0.0,
            tint: 0.0,
            sharpen: 0.0,
            vignette: 0.0,
            fade: 0.0,
            grain: 0.0,
            lut_id: None,
            lut_intensity: 0.85,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct VideoEffect {
    pub kind: VideoEffectKind,
    pub intensity: f32,
    pub speed: f32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TransitionSpec {
    pub kind: TransitionKind,
    pub duration_us: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ChromaKeySpec {
    pub enabled: bool,
    pub key_r: f32,
    pub key_g: f32,
    pub key_b: f32,
    pub similarity: f32,
    pub smoothness: f32,
    pub spill_suppression: f32,
}

impl Default for ChromaKeySpec {
    fn default() -> Self {
        Self {
            enabled: false,
            key_r: 0.0,
            key_g: 0.85,
            key_b: 0.15,
            similarity: 0.32,
            smoothness: 0.12,
            spill_suppression: 0.45,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct MaskSpec {
    pub kind: MaskKind,
    pub center_x: f32,
    pub center_y: f32,
    pub width: f32,
    pub height: f32,
    pub rotation_deg: f32,
    pub feather: f32,
    pub invert: bool,
}

impl Default for MaskSpec {
    fn default() -> Self {
        Self {
            kind: MaskKind::None,
            center_x: 0.5,
            center_y: 0.5,
            width: 0.6,
            height: 0.6,
            rotation_deg: 0.0,
            feather: 0.05,
            invert: false,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TextOverlaySpec {
    pub content: String,
    pub font_id: String,
    pub font_size_sp: f32,
    pub color_argb: u32,
    pub stroke_color_argb: u32,
    pub stroke_width: f32,
    pub shadow_enabled: bool,
    pub bg_color_argb: u32,
    pub bg_radius: f32,
    pub letter_spacing: f32,
    pub line_spacing: f32,
    pub animation: TextAnimationKind,
    pub is_caption: bool,
    pub highlight_word_index: Option<usize>,
}

impl Default for TextOverlaySpec {
    fn default() -> Self {
        Self {
            content: "LibreCut".to_string(),
            font_id: "sans-bold".to_string(),
            font_size_sp: 36.0,
            color_argb: 0xFFFFFFFF,
            stroke_color_argb: 0xFF000000,
            stroke_width: 3.0,
            shadow_enabled: true,
            bg_color_argb: 0x00000000,
            bg_radius: 12.0,
            letter_spacing: 0.0,
            line_spacing: 1.15,
            animation: TextAnimationKind::Pop,
            is_caption: false,
            highlight_word_index: None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct AudioSettings {
    pub volume: f32, // 0.0..2.0
    pub muted: bool,
    pub fade_in_us: i64,
    pub fade_out_us: i64,
    pub eq_low_db: f32,
    pub eq_mid_db: f32,
    pub eq_high_db: f32,
    pub voice_preset: VoicePreset,
}

impl Default for AudioSettings {
    fn default() -> Self {
        Self {
            volume: 1.0,
            muted: false,
            fade_in_us: 0,
            fade_out_us: 0,
            eq_low_db: 0.0,
            eq_mid_db: 0.0,
            eq_high_db: 0.0,
            voice_preset: VoicePreset::Normal,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Clip {
    pub id: String,
    pub media_kind: ClipMediaKind,
    pub source_uri: Option<String>,
    pub display_name: String,
    #[serde(default)]
    pub missing_media: bool,
    #[serde(default)]
    pub reversed_cache_path: Option<String>,
    pub timeline_start_us: i64,
    pub source_in_us: i64,
    pub source_out_us: i64,
    pub source_duration_us: i64,
    #[serde(default = "default_speed")]
    pub speed: f32,
    #[serde(default)]
    pub speed_curve: SpeedCurvePreset,
    #[serde(default)]
    pub reversed: bool,
    #[serde(default)]
    pub frozen: bool,
    #[serde(default)]
    pub hdr_transfer: HdrTransferMode,
    #[serde(default)]
    pub transform: TransformParams,
    #[serde(default)]
    pub keyframes: Vec<Keyframe>,
    #[serde(default)]
    pub color: ColorAdjust,
    #[serde(default)]
    pub effects: Vec<VideoEffect>,
    #[serde(default)]
    pub transition_in: Option<TransitionSpec>,
    #[serde(default)]
    pub blend_mode: BlendMode,
    #[serde(default)]
    pub chroma_key: Option<ChromaKeySpec>,
    #[serde(default)]
    pub mask: Option<MaskSpec>,
    #[serde(default)]
    pub ai_cutout_enabled: bool,
    #[serde(default = "default_cutout_feather")]
    pub ai_cutout_feather: f32,
    #[serde(default)]
    pub text: Option<TextOverlaySpec>,
    #[serde(default)]
    pub sticker_id: Option<String>,
    #[serde(default)]
    pub audio: AudioSettings,
}

fn default_speed() -> f32 {
    1.0
}

fn default_cutout_feather() -> f32 {
    0.04
}

impl Clip {
    pub fn new_media(
        id: impl Into<String>,
        media_kind: ClipMediaKind,
        source_uri: Option<String>,
        display_name: impl Into<String>,
        timeline_start_us: i64,
        duration_us: i64,
    ) -> Self {
        let dur = duration_us.max(MIN_CLIP_DURATION_US);
        Self {
            id: id.into(),
            media_kind,
            source_uri,
            display_name: display_name.into(),
            missing_media: false,
            reversed_cache_path: None,
            timeline_start_us: timeline_start_us.max(0),
            source_in_us: 0,
            source_out_us: dur,
            source_duration_us: dur,
            speed: 1.0,
            speed_curve: SpeedCurvePreset::None,
            reversed: false,
            frozen: false,
            hdr_transfer: HdrTransferMode::Sdr,
            transform: TransformParams::default(),
            keyframes: Vec::new(),
            color: ColorAdjust::default(),
            effects: Vec::new(),
            transition_in: None,
            blend_mode: BlendMode::Normal,
            chroma_key: None,
            mask: None,
            ai_cutout_enabled: false,
            ai_cutout_feather: 0.04,
            text: None,
            sticker_id: None,
            audio: AudioSettings::default(),
        }
    }

    pub fn timeline_duration_us(&self) -> i64 {
        let src_span = (self.source_out_us - self.source_in_us).max(MIN_CLIP_DURATION_US);
        let speed = self.speed.clamp(MIN_SPEED, MAX_SPEED) as f64;
        ((src_span as f64) / speed).round().max(MIN_CLIP_DURATION_US as f64) as i64
    }

    pub fn timeline_end_us(&self) -> i64 {
        self.timeline_start_us + self.timeline_duration_us()
    }

    /// Maps a timeline timestamp within this clip to the exact source media timestamp.
    pub fn source_time_at(&self, timeline_us: i64) -> i64 {
        let local_us = (timeline_us - self.timeline_start_us).clamp(0, self.timeline_duration_us());
        if self.frozen || self.media_kind == ClipMediaKind::FreezeFrame {
            return self.source_in_us;
        }
        let duration = self.timeline_duration_us().max(1) as f64;
        let normalized = (local_us as f64 / duration).clamp(0.0, 1.0);
        let warped = apply_speed_curve(self.speed_curve, normalized);
        let src_span = (self.source_out_us - self.source_in_us).max(0) as f64;
        if self.reversed {
            let offset = (src_span * warped).round() as i64;
            (self.source_out_us - offset).clamp(self.source_in_us, self.source_out_us)
        } else {
            let offset = (src_span * warped).round() as i64;
            (self.source_in_us + offset).clamp(self.source_in_us, self.source_out_us)
        }
    }
}

fn apply_speed_curve(curve: SpeedCurvePreset, t: f64) -> f64 {
    let t = t.clamp(0.0, 1.0);
    match curve {
        SpeedCurvePreset::None => t,
        SpeedCurvePreset::Montage => 0.5 - 0.5 * (std::f64::consts::PI * t).cos(),
        SpeedCurvePreset::Hero => {
            if t < 0.3 {
                t * 1.6
            } else if t < 0.7 {
                0.48 + (t - 0.3) * 0.25
            } else {
                0.58 + (t - 0.7) * 1.4
            }
            .clamp(0.0, 1.0)
        }
        SpeedCurvePreset::Bullet => {
            if t < 0.2 {
                t * 2.0
            } else if t < 0.8 {
                0.4 + (t - 0.2) * 0.3333
            } else {
                0.6 + (t - 0.8) * 2.0
            }
            .clamp(0.0, 1.0)
        }
        SpeedCurvePreset::JumpCut => (t * t * (3.0 - 2.0 * t)).clamp(0.0, 1.0),
        SpeedCurvePreset::FlashIn => (1.0 - (1.0 - t).powi(3)).clamp(0.0, 1.0),
        SpeedCurvePreset::FlashOut => t.powi(3).clamp(0.0, 1.0),
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Track {
    pub id: String,
    pub kind: TrackKind,
    pub name: String,
    pub muted: bool,
    pub locked: bool,
    pub visible: bool,
    pub clips: Vec<Clip>,
}

impl Track {
    pub fn new(id: impl Into<String>, kind: TrackKind, name: impl Into<String>) -> Self {
        Self {
            id: id.into(),
            kind,
            name: name.into(),
            muted: false,
            locked: false,
            visible: true,
            clips: Vec::new(),
        }
    }

    pub fn sort_clips(&mut self) {
        self.clips.sort_by_key(|c| c.timeline_start_us);
    }

    pub fn repack_ripple(&mut self) {
        self.sort_clips();
        let mut cursor = 0i64;
        for clip in &mut self.clips {
            clip.timeline_start_us = cursor;
            cursor = clip.timeline_end_us();
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Project {
    pub id: String,
    pub name: String,
    pub created_at_ms: i64,
    pub updated_at_ms: i64,
    pub aspect_ratio: AspectRatio,
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub background_color_argb: u32,
    pub background_blur: f32,
    pub ripple_enabled: bool,
    pub tracks: Vec<Track>,
    #[serde(default)]
    pub beat_markers_us: Vec<i64>,
    #[serde(default)]
    pub next_id_counter: u64,
}

impl Project {
    pub fn new(id: impl Into<String>, name: impl Into<String>, aspect: AspectRatio, now_ms: i64) -> Self {
        let (width, height) = aspect.default_dimensions();
        Self {
            id: id.into(),
            name: name.into(),
            created_at_ms: now_ms,
            updated_at_ms: now_ms,
            aspect_ratio: aspect,
            width,
            height,
            fps: 30,
            background_color_argb: 0xFF0A0A0D,
            background_blur: 0.0,
            ripple_enabled: true,
            tracks: vec![
                Track::new("track_main", TrackKind::MainVideo, "Main Video"),
                Track::new("track_overlay_1", TrackKind::OverlayVideo, "Overlay 1"),
                Track::new("track_overlay_2", TrackKind::OverlayVideo, "Overlay 2"),
                Track::new("track_text", TrackKind::Text, "Text & Captions"),
                Track::new("track_sticker", TrackKind::Sticker, "Stickers"),
                Track::new("track_audio", TrackKind::Audio, "Audio"),
            ],
            beat_markers_us: Vec::new(),
            next_id_counter: 1,
        }
    }

    pub fn alloc_id(&mut self, prefix: &str) -> String {
        let n = self.next_id_counter;
        self.next_id_counter += 1;
        format!("{prefix}_{n}")
    }

    pub fn total_duration_us(&self) -> i64 {
        self.tracks
            .iter()
            .flat_map(|t| t.clips.iter())
            .map(Clip::timeline_end_us)
            .max()
            .unwrap_or(0)
    }

    pub fn find_track(&self, track_id: &str) -> Option<&Track> {
        self.tracks.iter().find(|t| t.id == track_id)
    }

    pub fn find_track_mut(&mut self, track_id: &str) -> Option<&mut Track> {
        self.tracks.iter_mut().find(|t| t.id == track_id)
    }

    pub fn find_clip(&self, clip_id: &str) -> Option<(&Track, &Clip)> {
        for track in &self.tracks {
            if let Some(clip) = track.clips.iter().find(|c| c.id == clip_id) {
                return Some((track, clip));
            }
        }
        None
    }

    pub fn find_clip_mut(&mut self, clip_id: &str) -> Option<(&mut Track, usize)> {
        for track in &mut self.tracks {
            if let Some(idx) = track.clips.iter().position(|c| c.id == clip_id) {
                return Some((track, idx));
            }
        }
        None
    }

    /// Enforces the hard ceiling of MAX_CONCURRENT_VIDEO_TRACKS (1 Main + 2 Overlay/PiP)
    /// across the entire timeline using sweep-line counting.
    pub fn validate_video_concurrency(&self) -> Result<(), String> {
        let mut events: Vec<(i64, i32)> = Vec::new();
        for track in &self.tracks {
            if !track.visible {
                continue;
            }
            if matches!(track.kind, TrackKind::MainVideo | TrackKind::OverlayVideo) {
                for clip in &track.clips {
                    if matches!(clip.media_kind, ClipMediaKind::Video | ClipMediaKind::Photo | ClipMediaKind::FreezeFrame) {
                        events.push((clip.timeline_start_us, 1));
                        events.push((clip.timeline_end_us(), -1));
                    }
                }
            }
        }
        // End events (-1) before start events (+1) at identical timestamp
        events.sort_by(|a, b| a.0.cmp(&b.0).then(a.1.cmp(&b.1)));
        let mut active = 0i32;
        for (ts, delta) in events {
            active += delta;
            if active as usize > MAX_CONCURRENT_VIDEO_TRACKS {
                return Err(format!(
                    "Video track concurrency limit exceeded ({active} > {MAX_CONCURRENT_VIDEO_TRACKS}) at {ts}us"
                ));
            }
        }
        Ok(())
    }

    /// Returns unique SAF source URIs currently referenced by any clip in the project.
    pub fn referenced_source_uris(&self) -> Vec<String> {
        let mut uris = Vec::new();
        for track in &self.tracks {
            for clip in &track.clips {
                if let Some(uri) = &clip.source_uri {
                    if !uri.is_empty() && !uris.contains(uri) {
                        uris.push(uri.clone());
                    }
                }
            }
        }
        uris
    }

    /// Builds an ordered compositor layer plan for a specific timeline timestamp.
    pub fn evaluate_frame(&self, time_us: i64) -> EvaluatedFramePlan {
        let mut layers = Vec::new();
        let mut video_count = 0usize;

        for track in &self.tracks {
            if !track.visible || track.kind == TrackKind::Audio {
                continue;
            }
            let is_video_track = matches!(track.kind, TrackKind::MainVideo | TrackKind::OverlayVideo);
            for (idx, clip) in track.clips.iter().enumerate() {
                if time_us < clip.timeline_start_us || time_us >= clip.timeline_end_us() {
                    continue;
                }
                if is_video_track {
                    if video_count >= MAX_CONCURRENT_VIDEO_TRACKS {
                        continue;
                    }
                    video_count += 1;
                }

                let local_us = time_us - clip.timeline_start_us;
                let eval_transform = crate::keyframes::evaluate_transform(clip, local_us);

                // Check if transitioning in from previous adjacent clip on the same track
                let mut transition_progress: Option<f32> = None;
                let mut transition_kind: Option<TransitionKind> = None;
                let mut outgoing_clip_id: Option<String> = None;
                let mut outgoing_source_uri: Option<String> = None;
                let mut outgoing_source_time_us: Option<i64> = None;

                if let Some(trans) = &clip.transition_in {
                    let dur = trans.duration_us.clamp(MIN_TRANSITION_US, MAX_TRANSITION_US);
                    if local_us < dur && idx > 0 {
                        let prev = &track.clips[idx - 1];
                        if (clip.timeline_start_us - prev.timeline_end_us()).abs() <= 50_000 {
                            transition_progress = Some((local_us as f32 / dur as f32).clamp(0.0, 1.0));
                            transition_kind = Some(trans.kind);
                            outgoing_clip_id = Some(prev.id.clone());
                            outgoing_source_uri = prev.reversed_cache_path.clone().or_else(|| prev.source_uri.clone());
                            outgoing_source_time_us = Some(prev.source_time_at(prev.timeline_end_us()));
                        }
                    }
                }

                layers.push(EvaluatedLayer {
                    track_id: track.id.clone(),
                    track_kind: track.kind,
                    clip_id: clip.id.clone(),
                    media_kind: clip.media_kind,
                    source_uri: clip.reversed_cache_path.clone().or_else(|| clip.source_uri.clone()),
                    missing_media: clip.missing_media,
                    source_time_us: clip.source_time_at(time_us),
                    local_time_sec: (local_us as f32) / 1_000_000.0,
                    transform: eval_transform,
                    color: clip.color.clone(),
                    effects: clip.effects.clone(),
                    blend_mode: clip.blend_mode,
                    chroma_key: clip.chroma_key.clone(),
                    mask: clip.mask.clone(),
                    hdr_transfer: clip.hdr_transfer,
                    ai_cutout_enabled: clip.ai_cutout_enabled,
                    ai_cutout_feather: clip.ai_cutout_feather,
                    text: clip.text.clone(),
                    sticker_id: clip.sticker_id.clone(),
                    transition_kind,
                    transition_progress,
                    outgoing_clip_id,
                    outgoing_source_uri,
                    outgoing_source_time_us,
                });
            }
        }

        EvaluatedFramePlan {
            time_us,
            canvas_width: self.width,
            canvas_height: self.height,
            background_color_argb: self.background_color_argb,
            background_blur: self.background_blur,
            layers,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EvaluatedTransform {
    pub x: f32,
    pub y: f32,
    pub scale_x: f32,
    pub scale_y: f32,
    pub rotation_deg: f32,
    pub opacity: f32,
    pub flip_h: bool,
    pub flip_v: bool,
    pub crop_left: f32,
    pub crop_top: f32,
    pub crop_right: f32,
    pub crop_bottom: f32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EvaluatedLayer {
    pub track_id: String,
    pub track_kind: TrackKind,
    pub clip_id: String,
    pub media_kind: ClipMediaKind,
    pub source_uri: Option<String>,
    pub missing_media: bool,
    pub source_time_us: i64,
    pub local_time_sec: f32,
    pub transform: EvaluatedTransform,
    pub color: ColorAdjust,
    pub effects: Vec<VideoEffect>,
    pub blend_mode: BlendMode,
    pub chroma_key: Option<ChromaKeySpec>,
    pub mask: Option<MaskSpec>,
    pub hdr_transfer: HdrTransferMode,
    pub ai_cutout_enabled: bool,
    pub ai_cutout_feather: f32,
    pub text: Option<TextOverlaySpec>,
    pub sticker_id: Option<String>,
    pub transition_kind: Option<TransitionKind>,
    pub transition_progress: Option<f32>,
    pub outgoing_clip_id: Option<String>,
    pub outgoing_source_uri: Option<String>,
    pub outgoing_source_time_us: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct EvaluatedFramePlan {
    pub time_us: i64,
    pub canvas_width: u32,
    pub canvas_height: u32,
    pub background_color_argb: u32,
    pub background_blur: f32,
    pub layers: Vec<EvaluatedLayer>,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn enforces_max_three_concurrent_video_tracks() {
        let mut p = Project::new("p1", "Test", AspectRatio::Portrait9x16, 1000);
        p.tracks[0].clips.push(Clip::new_media("c1", ClipMediaKind::Video, Some("content://1".into()), "A", 0, 5_000_000));
        p.tracks[1].clips.push(Clip::new_media("c2", ClipMediaKind::Video, Some("content://2".into()), "B", 1_000_000, 3_000_000));
        p.tracks[2].clips.push(Clip::new_media("c3", ClipMediaKind::Video, Some("content://3".into()), "C", 2_000_000, 2_000_000));
        assert!(p.validate_video_concurrency().is_ok());

        // Add a 4th video track overlapping at t=2.5s
        let mut extra = Track::new("track_overlay_3", TrackKind::OverlayVideo, "Overlay 3");
        extra.clips.push(Clip::new_media("c4", ClipMediaKind::Video, Some("content://4".into()), "D", 2_500_000, 1_000_000));
        p.tracks.push(extra);
        assert!(p.validate_video_concurrency().is_err());
    }

    #[test]
    fn speed_and_reverse_map_source_time_accurately() {
        let mut clip = Clip::new_media("c1", ClipMediaKind::Video, Some("content://1".into()), "A", 1_000_000, 4_000_000);
        clip.speed = 2.0;
        assert_eq!(clip.timeline_duration_us(), 2_000_000);
        assert_eq!(clip.source_time_at(2_000_000), 2_000_000);

        clip.reversed = true;
        assert_eq!(clip.source_time_at(1_000_000), 4_000_000);
        assert_eq!(clip.source_time_at(2_000_000), 2_000_000);
        assert_eq!(clip.source_time_at(3_000_000), 0);
    }

    #[test]
    fn evaluates_adjacent_clip_transition() {
        let mut p = Project::new("p1", "Test", AspectRatio::Landscape16x9, 0);
        let c1 = Clip::new_media("c1", ClipMediaKind::Video, Some("content://a".into()), "A", 0, 2_000_000);
        let mut c2 = Clip::new_media("c2", ClipMediaKind::Video, Some("content://b".into()), "B", 2_000_000, 2_000_000);
        c2.transition_in = Some(TransitionSpec { kind: TransitionKind::WhipBlur, duration_us: 1_000_000 });
        p.tracks[0].clips.push(c1);
        p.tracks[0].clips.push(c2);

        let plan = p.evaluate_frame(2_500_000);
        assert_eq!(plan.layers.len(), 1);
        assert_eq!(plan.layers[0].transition_kind, Some(TransitionKind::WhipBlur));
        assert!((plan.layers[0].transition_progress.unwrap() - 0.5).abs() < 1e-4);
        assert_eq!(plan.layers[0].outgoing_clip_id.as_deref(), Some("c1"));
    }
}
