use std::fs;
use std::path::Path;

use serde::{Deserialize, Serialize};

use crate::timeline::{
    AspectRatio, AudioSettings, BlendMode, ChromaKeySpec, Clip, ClipMediaKind, ColorAdjust,
    HdrTransferMode, Keyframe, MaskSpec, Project, SpeedCurvePreset, TextOverlaySpec, TrackKind,
    TransformParams, TransitionSpec, VideoEffect, MAX_SPEED, MAX_TRANSITION_US,
    MIN_CLIP_DURATION_US, MIN_SPEED, MIN_TRANSITION_US,
};

const MAX_UNDO_DEPTH: usize = 200;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum EditCommand {
    SetProjectMeta {
        name: Option<String>,
        aspect_ratio: Option<AspectRatio>,
        fps: Option<u32>,
        background_color_argb: Option<u32>,
        background_blur: Option<f32>,
        ripple_enabled: Option<bool>,
    },
    AddClip {
        track_id: String,
        media_kind: ClipMediaKind,
        source_uri: Option<String>,
        display_name: String,
        timeline_start_us: Option<i64>,
        duration_us: i64,
        hdr_transfer: Option<HdrTransferMode>,
        text: Option<TextOverlaySpec>,
        sticker_id: Option<String>,
    },
    SplitClip {
        clip_id: String,
        split_time_us: i64,
    },
    TrimClip {
        clip_id: String,
        new_source_in_us: i64,
        new_source_out_us: i64,
        new_timeline_start_us: Option<i64>,
    },
    MoveClip {
        clip_id: String,
        target_track_id: Option<String>,
        new_timeline_start_us: i64,
    },
    DeleteClip {
        clip_id: String,
    },
    DuplicateClip {
        clip_id: String,
    },
    ReorderMainClip {
        clip_id: String,
        new_index: usize,
    },
    FreezeFrame {
        clip_id: String,
        freeze_at_us: i64,
        freeze_duration_us: i64,
    },
    SetSpeed {
        clip_id: String,
        speed: f32,
        speed_curve: SpeedCurvePreset,
    },
    SetReverse {
        clip_id: String,
        reversed: bool,
        reversed_cache_path: Option<String>,
    },
    SetTransform {
        clip_id: String,
        transform: TransformParams,
    },
    UpsertKeyframe {
        clip_id: String,
        keyframe: Keyframe,
    },
    RemoveKeyframe {
        clip_id: String,
        time_us: i64,
    },
    SetColor {
        clip_id: String,
        color: ColorAdjust,
    },
    SetEffects {
        clip_id: String,
        effects: Vec<VideoEffect>,
    },
    SetTransitionIn {
        clip_id: String,
        transition: Option<TransitionSpec>,
    },
    SetCompositing {
        clip_id: String,
        blend_mode: BlendMode,
        chroma_key: Option<ChromaKeySpec>,
        mask: Option<MaskSpec>,
        ai_cutout_enabled: bool,
        ai_cutout_feather: f32,
    },
    SetText {
        clip_id: String,
        text: TextOverlaySpec,
    },
    SetAudio {
        clip_id: String,
        audio: AudioSettings,
    },
    SetTrackState {
        track_id: String,
        muted: Option<bool>,
        locked: Option<bool>,
        visible: Option<bool>,
    },
    MarkMissingMedia {
        clip_id: String,
        missing: bool,
    },
    RelinkClip {
        clip_id: String,
        new_source_uri: String,
        new_display_name: Option<String>,
    },
    SetBeatMarkers {
        markers_us: Vec<i64>,
    },
    ReplaceCaptions {
        captions: Vec<CaptionSegmentInput>,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CaptionSegmentInput {
    pub start_us: i64,
    pub end_us: i64,
    pub text: String,
    pub font_id: Option<String>,
    pub color_argb: Option<u32>,
    pub bg_color_argb: Option<u32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EngineSnapshot {
    pub project: Project,
    pub can_undo: bool,
    pub can_redo: bool,
    pub undo_depth: usize,
    pub redo_depth: usize,
    pub total_duration_us: i64,
    pub referenced_uris: Vec<String>,
}

pub struct CommandEngine {
    project: Project,
    undo_stack: Vec<Project>,
    redo_stack: Vec<Project>,
    autosave_path: Option<String>,
}

impl CommandEngine {
    pub fn new(project: Project, autosave_path: Option<String>) -> Self {
        Self {
            project,
            undo_stack: Vec::new(),
            redo_stack: Vec::new(),
            autosave_path,
        }
    }

    pub fn project(&self) -> &Project {
        &self.project
    }

    pub fn snapshot(&self) -> EngineSnapshot {
        EngineSnapshot {
            total_duration_us: self.project.total_duration_us(),
            referenced_uris: self.project.referenced_source_uris(),
            project: self.project.clone(),
            can_undo: !self.undo_stack.is_empty(),
            can_redo: !self.redo_stack.is_empty(),
            undo_depth: self.undo_stack.len(),
            redo_depth: self.redo_stack.len(),
        }
    }

    pub fn apply(&mut self, cmd: EditCommand, now_ms: i64) -> Result<EngineSnapshot, String> {
        let mut candidate = self.project.clone();
        apply_command_to_project(&mut candidate, cmd)?;
        candidate.validate_video_concurrency()?;
        candidate.updated_at_ms = now_ms;

        // Commit state into undo stack
        if self.undo_stack.len() >= MAX_UNDO_DEPTH {
            self.undo_stack.remove(0);
        }
        self.undo_stack.push(self.project.clone());
        self.redo_stack.clear();
        self.project = candidate;
        self.autosave_if_configured()?;
        Ok(self.snapshot())
    }

    pub fn undo(&mut self, now_ms: i64) -> Result<EngineSnapshot, String> {
        let Some(previous) = self.undo_stack.pop() else {
            return Err("Nothing to undo".to_string());
        };
        self.redo_stack.push(self.project.clone());
        self.project = previous;
        self.project.updated_at_ms = now_ms;
        self.autosave_if_configured()?;
        Ok(self.snapshot())
    }

    pub fn redo(&mut self, now_ms: i64) -> Result<EngineSnapshot, String> {
        let Some(next) = self.redo_stack.pop() else {
            return Err("Nothing to redo".to_string());
        };
        self.undo_stack.push(self.project.clone());
        self.project = next;
        self.project.updated_at_ms = now_ms;
        self.autosave_if_configured()?;
        Ok(self.snapshot())
    }

    pub fn save_atomic(&self, path: &Path) -> Result<(), String> {
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).map_err(|e| format!("Failed creating project dir: {e}"))?;
        }
        let json = serde_json::to_string_pretty(&self.project)
            .map_err(|e| format!("Project serialize error: {e}"))?;
        let tmp_path = path.with_extension("librecut.tmp");
        fs::write(&tmp_path, json.as_bytes()).map_err(|e| format!("Temp write error: {e}"))?;
        fs::rename(&tmp_path, path).map_err(|e| format!("Atomic rename error: {e}"))?;
        Ok(())
    }

    pub fn load(path: &Path) -> Result<Project, String> {
        let raw = fs::read_to_string(path).map_err(|e| format!("Project read error: {e}"))?;
        serde_json::from_str(&raw).map_err(|e| format!("Project JSON parse error: {e}"))
    }

    fn autosave_if_configured(&self) -> Result<(), String> {
        if let Some(path) = &self.autosave_path {
            self.save_atomic(Path::new(path))?;
        }
        Ok(())
    }
}

fn apply_command_to_project(project: &mut Project, cmd: EditCommand) -> Result<(), String> {
    match cmd {
        EditCommand::SetProjectMeta {
            name,
            aspect_ratio,
            fps,
            background_color_argb,
            background_blur,
            ripple_enabled,
        } => {
            if let Some(n) = name {
                let trimmed = n.trim();
                if !trimmed.is_empty() {
                    project.name = trimmed.to_string();
                }
            }
            if let Some(ar) = aspect_ratio {
                project.aspect_ratio = ar;
                let (w, h) = ar.default_dimensions();
                project.width = w;
                project.height = h;
            }
            if let Some(f) = fps {
                project.fps = match f {
                    24 | 30 | 60 => f,
                    _ => f.clamp(24, 60),
                };
            }
            if let Some(bg) = background_color_argb {
                project.background_color_argb = bg;
            }
            if let Some(blur) = background_blur {
                project.background_blur = blur.clamp(0.0, 1.0);
            }
            if let Some(ripple) = ripple_enabled {
                project.ripple_enabled = ripple;
            }
        }

        EditCommand::AddClip {
            track_id,
            media_kind,
            source_uri,
            display_name,
            timeline_start_us,
            duration_us,
            hdr_transfer,
            text,
            sticker_id,
        } => {
            let clip_id = project.alloc_id("clip");
            let ripple = project.ripple_enabled;
            let track = project
                .find_track_mut(&track_id)
                .ok_or_else(|| format!("Track not found: {track_id}"))?;
            if track.locked {
                return Err(format!("Track is locked: {track_id}"));
            }
            let default_start = track
                .clips
                .iter()
                .map(Clip::timeline_end_us)
                .max()
                .unwrap_or(0);
            let start = timeline_start_us.unwrap_or(default_start).max(0);
            let mut clip = Clip::new_media(
                clip_id,
                media_kind,
                source_uri,
                display_name,
                start,
                duration_us,
            );
            if let Some(hdr) = hdr_transfer {
                clip.hdr_transfer = hdr;
            }
            if let Some(t) = text {
                clip.text = Some(t);
            }
            if let Some(s) = sticker_id {
                clip.sticker_id = Some(s);
            }
            track.clips.push(clip);
            if track.kind == TrackKind::MainVideo && ripple {
                track.repack_ripple();
            } else {
                track.sort_clips();
            }
        }

        EditCommand::SplitClip {
            clip_id,
            split_time_us,
        } => {
            let new_id = project.alloc_id("clip");
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            if track.locked {
                return Err("Cannot split clip on locked track".to_string());
            }
            let clip = &track.clips[idx];
            let start = clip.timeline_start_us;
            let end = clip.timeline_end_us();
            if split_time_us <= start + MIN_CLIP_DURATION_US
                || split_time_us >= end - MIN_CLIP_DURATION_US
            {
                return Err("Split time is too close to clip boundary".to_string());
            }
            let split_src = clip.source_time_at(split_time_us);
            let mut left = clip.clone();
            let mut right = clip.clone();
            right.id = new_id;
            right.timeline_start_us = split_time_us;
            right.transition_in = None;

            if clip.reversed {
                left.source_in_us = split_src;
                right.source_out_us = split_src;
            } else {
                left.source_out_us = split_src;
                right.source_in_us = split_src;
            }

            // Partition keyframes around split offset
            let local_split = split_time_us - start;
            left.keyframes.retain(|k| k.time_us <= local_split);
            right.keyframes.retain(|k| k.time_us >= local_split);
            for k in &mut right.keyframes {
                k.time_us -= local_split;
            }

            track.clips[idx] = left;
            track.clips.insert(idx + 1, right);
        }

        EditCommand::TrimClip {
            clip_id,
            new_source_in_us,
            new_source_out_us,
            new_timeline_start_us,
        } => {
            let ripple = project.ripple_enabled;
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            if track.locked {
                return Err("Track is locked".to_string());
            }
            let clip = &mut track.clips[idx];
            let max_dur = clip.source_duration_us.max(MIN_CLIP_DURATION_US);
            let clamped_in = new_source_in_us.clamp(0, max_dur - MIN_CLIP_DURATION_US);
            let clamped_out = new_source_out_us.clamp(clamped_in + MIN_CLIP_DURATION_US, max_dur);
            clip.source_in_us = clamped_in;
            clip.source_out_us = clamped_out;
            if let Some(ts) = new_timeline_start_us {
                clip.timeline_start_us = ts.max(0);
            }
            if track.kind == TrackKind::MainVideo && ripple {
                track.repack_ripple();
            } else {
                track.sort_clips();
            }
        }

        EditCommand::MoveClip {
            clip_id,
            target_track_id,
            new_timeline_start_us,
        } => {
            let ripple = project.ripple_enabled;
            let (src_track_idx, clip_idx) = project
                .tracks
                .iter()
                .enumerate()
                .find_map(|(ti, t)| {
                    t.clips
                        .iter()
                        .position(|c| c.id == clip_id)
                        .map(|ci| (ti, ci))
                })
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            if project.tracks[src_track_idx].locked {
                return Err("Source track is locked".to_string());
            }
            let mut clip = project.tracks[src_track_idx].clips.remove(clip_idx);
            clip.timeline_start_us = new_timeline_start_us.max(0);

            let dst_track_idx = if let Some(tid) = target_track_id {
                project
                    .tracks
                    .iter()
                    .position(|t| t.id == tid)
                    .ok_or_else(|| format!("Target track not found: {tid}"))?
            } else {
                src_track_idx
            };
            if project.tracks[dst_track_idx].locked {
                return Err("Target track is locked".to_string());
            }
            project.tracks[dst_track_idx].clips.push(clip);
            if project.tracks[dst_track_idx].kind == TrackKind::MainVideo && ripple {
                project.tracks[dst_track_idx].repack_ripple();
            } else {
                project.tracks[dst_track_idx].sort_clips();
            }
        }

        EditCommand::DeleteClip { clip_id } => {
            let ripple = project.ripple_enabled;
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            if track.locked {
                return Err("Track is locked".to_string());
            }
            track.clips.remove(idx);
            if track.kind == TrackKind::MainVideo && ripple {
                track.repack_ripple();
            }
        }

        EditCommand::DuplicateClip { clip_id } => {
            let new_id = project.alloc_id("clip");
            let ripple = project.ripple_enabled;
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            if track.locked {
                return Err("Track is locked".to_string());
            }
            let mut dup = track.clips[idx].clone();
            dup.id = new_id;
            dup.timeline_start_us = track.clips[idx].timeline_end_us();
            dup.transition_in = None;
            track.clips.insert(idx + 1, dup);
            if track.kind == TrackKind::MainVideo && ripple {
                track.repack_ripple();
            } else {
                track.sort_clips();
            }
        }

        EditCommand::ReorderMainClip { clip_id, new_index } => {
            let main = project
                .tracks
                .iter_mut()
                .find(|t| t.kind == TrackKind::MainVideo)
                .ok_or_else(|| "Main video track missing".to_string())?;
            if main.locked {
                return Err("Main track is locked".to_string());
            }
            let old_idx = main
                .clips
                .iter()
                .position(|c| c.id == clip_id)
                .ok_or_else(|| format!("Clip not in MainVideo: {clip_id}"))?;
            let clip = main.clips.remove(old_idx);
            let target = new_index.min(main.clips.len());
            main.clips.insert(target, clip);
            // Re-assign sequential timestamps directly without resorting by old timestamps
            let mut cursor = 0i64;
            for c in &mut main.clips {
                c.timeline_start_us = cursor;
                cursor = c.timeline_end_us();
            }
        }

        EditCommand::FreezeFrame {
            clip_id,
            freeze_at_us,
            freeze_duration_us,
        } => {
            let new_id = project.alloc_id("freeze");
            let ripple = project.ripple_enabled;
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            if track.locked {
                return Err("Track is locked".to_string());
            }
            let src_clip = &track.clips[idx];
            let frame_src_us = src_clip.source_time_at(freeze_at_us);
            let dur = freeze_duration_us.max(MIN_CLIP_DURATION_US);
            let mut frozen = src_clip.clone();
            frozen.id = new_id;
            frozen.media_kind = ClipMediaKind::FreezeFrame;
            frozen.frozen = true;
            frozen.display_name = format!("{} (Freeze)", src_clip.display_name);
            frozen.source_in_us = frame_src_us;
            frozen.source_out_us = frame_src_us + dur;
            frozen.source_duration_us = frozen.source_out_us;
            frozen.speed = 1.0;
            frozen.timeline_start_us = src_clip.timeline_end_us();
            frozen.transition_in = None;
            track.clips.insert(idx + 1, frozen);
            if track.kind == TrackKind::MainVideo && ripple {
                track.repack_ripple();
            }
        }

        EditCommand::SetSpeed {
            clip_id,
            speed,
            speed_curve,
        } => {
            let ripple = project.ripple_enabled;
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            track.clips[idx].speed = speed.clamp(MIN_SPEED, MAX_SPEED);
            track.clips[idx].speed_curve = speed_curve;
            if track.kind == TrackKind::MainVideo && ripple {
                track.repack_ripple();
            }
        }

        EditCommand::SetReverse {
            clip_id,
            reversed,
            reversed_cache_path,
        } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            track.clips[idx].reversed = reversed;
            track.clips[idx].reversed_cache_path = if reversed { reversed_cache_path } else { None };
        }

        EditCommand::SetTransform { clip_id, transform } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            track.clips[idx].transform = transform;
        }

        EditCommand::UpsertKeyframe { clip_id, keyframe } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            let kfs = &mut track.clips[idx].keyframes;
            if let Some(existing) = kfs.iter_mut().find(|k| (k.time_us - keyframe.time_us).abs() < 16_000) {
                *existing = keyframe;
            } else {
                kfs.push(keyframe);
                kfs.sort_by_key(|k| k.time_us);
            }
        }

        EditCommand::RemoveKeyframe { clip_id, time_us } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            track.clips[idx]
                .keyframes
                .retain(|k| (k.time_us - time_us).abs() >= 16_000);
        }

        EditCommand::SetColor { clip_id, color } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            track.clips[idx].color = color;
        }

        EditCommand::SetEffects { clip_id, effects } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            track.clips[idx].effects = effects;
        }

        EditCommand::SetTransitionIn {
            clip_id,
            transition,
        } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            track.clips[idx].transition_in = transition.map(|mut t| {
                t.duration_us = t.duration_us.clamp(MIN_TRANSITION_US, MAX_TRANSITION_US);
                t
            });
        }

        EditCommand::SetCompositing {
            clip_id,
            blend_mode,
            chroma_key,
            mask,
            ai_cutout_enabled,
            ai_cutout_feather,
        } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            let c = &mut track.clips[idx];
            c.blend_mode = blend_mode;
            c.chroma_key = chroma_key;
            c.mask = mask;
            c.ai_cutout_enabled = ai_cutout_enabled;
            c.ai_cutout_feather = ai_cutout_feather.clamp(0.0, 0.5);
        }

        EditCommand::SetText { clip_id, text } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            track.clips[idx].display_name = text.content.chars().take(24).collect();
            track.clips[idx].text = Some(text);
        }

        EditCommand::SetAudio { clip_id, audio } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            let mut sanitized = audio;
            sanitized.volume = sanitized.volume.clamp(0.0, 2.0);
            sanitized.eq_low_db = sanitized.eq_low_db.clamp(-12.0, 12.0);
            sanitized.eq_mid_db = sanitized.eq_mid_db.clamp(-12.0, 12.0);
            sanitized.eq_high_db = sanitized.eq_high_db.clamp(-12.0, 12.0);
            track.clips[idx].audio = sanitized;
        }

        EditCommand::SetTrackState {
            track_id,
            muted,
            locked,
            visible,
        } => {
            let track = project
                .find_track_mut(&track_id)
                .ok_or_else(|| format!("Track not found: {track_id}"))?;
            if let Some(m) = muted {
                track.muted = m;
            }
            if let Some(l) = locked {
                track.locked = l;
            }
            if let Some(v) = visible {
                track.visible = v;
            }
        }

        EditCommand::MarkMissingMedia { clip_id, missing } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            track.clips[idx].missing_media = missing;
        }

        EditCommand::RelinkClip {
            clip_id,
            new_source_uri,
            new_display_name,
        } => {
            let (track, idx) = project
                .find_clip_mut(&clip_id)
                .ok_or_else(|| format!("Clip not found: {clip_id}"))?;
            track.clips[idx].source_uri = Some(new_source_uri);
            track.clips[idx].missing_media = false;
            if let Some(name) = new_display_name {
                track.clips[idx].display_name = name;
            }
        }

        EditCommand::SetBeatMarkers { mut markers_us } => {
            markers_us.sort_unstable();
            markers_us.dedup();
            project.beat_markers_us = markers_us;
        }

        EditCommand::ReplaceCaptions { captions } => {
            let mut new_clips = Vec::with_capacity(captions.len());
            for seg in captions {
                let dur = (seg.end_us - seg.start_us).max(MIN_CLIP_DURATION_US);
                let id = project.alloc_id("cap");
                let mut clip = Clip::new_media(
                    id,
                    ClipMediaKind::Text,
                    None,
                    seg.text.chars().take(24).collect::<String>(),
                    seg.start_us.max(0),
                    dur,
                );
                let mut spec = TextOverlaySpec::default();
                spec.content = seg.text;
                spec.is_caption = true;
                spec.font_size_sp = 28.0;
                spec.bg_color_argb = seg.bg_color_argb.unwrap_or(0xCC0E0F14);
                spec.color_argb = seg.color_argb.unwrap_or(0xFFFFFFFF);
                if let Some(fid) = seg.font_id {
                    spec.font_id = fid;
                }
                clip.transform.y = 0.34;
                clip.text = Some(spec);
                new_clips.push(clip);
            }
            let text_track = project
                .tracks
                .iter_mut()
                .find(|t| t.kind == TrackKind::Text)
                .ok_or_else(|| "Text track not found".to_string())?;
            text_track
                .clips
                .retain(|c| c.text.as_ref().map(|t| !t.is_caption).unwrap_or(true));
            text_track.clips.extend(new_clips);
            text_track.sort_clips();
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn split_undo_redo_and_atomic_save_work() {
        let project = Project::new("proj_1", "Demo", AspectRatio::Portrait9x16, 100);
        let mut engine = CommandEngine::new(project, None);

        let snap = engine
            .apply(
                EditCommand::AddClip {
                    track_id: "track_main".into(),
                    media_kind: ClipMediaKind::Video,
                    source_uri: Some("content://media/1".into()),
                    display_name: "clip1.mp4".into(),
                    timeline_start_us: None,
                    duration_us: 4_000_000,
                    hdr_transfer: None,
                    text: None,
                    sticker_id: None,
                },
                200,
            )
            .unwrap();
        let clip_id = snap.project.tracks[0].clips[0].id.clone();

        let snap2 = engine
            .apply(
                EditCommand::SplitClip {
                    clip_id,
                    split_time_us: 1_500_000,
                },
                300,
            )
            .unwrap();
        assert_eq!(snap2.project.tracks[0].clips.len(), 2);
        assert_eq!(snap2.project.tracks[0].clips[0].timeline_duration_us(), 1_500_000);
        assert_eq!(snap2.project.tracks[0].clips[1].timeline_duration_us(), 2_500_000);

        let undone = engine.undo(400).unwrap();
        assert_eq!(undone.project.tracks[0].clips.len(), 1);
        assert!(undone.can_redo);

        let redone = engine.redo(500).unwrap();
        assert_eq!(redone.project.tracks[0].clips.len(), 2);

        let tmp = std::env::temp_dir().join("librecut_atomic_test.librecut.json");
        engine.save_atomic(&tmp).unwrap();
        let loaded = CommandEngine::load(&tmp).unwrap();
        assert_eq!(loaded.tracks[0].clips.len(), 2);
        let _ = fs::remove_file(&tmp);
    }

    #[test]
    fn missing_media_and_relink_preserve_timeline_integrity() {
        let mut engine = CommandEngine::new(Project::new("p", "Relink", AspectRatio::Square1x1, 0), None);
        let s = engine
            .apply(
                EditCommand::AddClip {
                    track_id: "track_main".into(),
                    media_kind: ClipMediaKind::Video,
                    source_uri: Some("content://old/uri".into()),
                    display_name: "old.mp4".into(),
                    timeline_start_us: None,
                    duration_us: 2_000_000,
                    hdr_transfer: None,
                    text: None,
                    sticker_id: None,
                },
                1,
            )
            .unwrap();
        let cid = s.project.tracks[0].clips[0].id.clone();
        let s = engine.apply(EditCommand::MarkMissingMedia { clip_id: cid.clone(), missing: true }, 2).unwrap();
        assert!(s.project.tracks[0].clips[0].missing_media);

        let s = engine
            .apply(
                EditCommand::RelinkClip {
                    clip_id: cid,
                    new_source_uri: "content://new/uri".into(),
                    new_display_name: Some("relinked.mp4".into()),
                },
                3,
            )
            .unwrap();
        assert!(!s.project.tracks[0].clips[0].missing_media);
        assert_eq!(s.referenced_uris, vec!["content://new/uri".to_string()]);
    }
}
