use std::f32::consts::PI;

use crate::timeline::{AudioSettings, VoicePreset};

pub const MIX_SAMPLE_RATE: u32 = 48_000;

/// One decoded stereo float PCM clip slice to be mixed into the master 48 kHz output bus.
pub struct AudioTrackSlice<'a> {
    pub samples_interleaved: &'a [f32], // L, R, L, R...
    pub clip_local_time_us: i64,
    pub clip_duration_us: i64,
    pub settings: AudioSettings,
}

/// Mixes multiple audio slices into a 48 kHz interleaved stereo buffer with per-clip gain,
/// fade in/out, 3-band EQ, voice FX presets, and soft-clipping limiter.
pub fn mix_stereo_buffer(slices: &[AudioTrackSlice<'_>], frame_count: usize, sample_rate: u32) -> Vec<f32> {
    let mut master = vec![0.0f32; frame_count * 2];
    if frame_count == 0 || sample_rate == 0 {
        return master;
    }

    for slice in slices {
        if slice.settings.muted || slice.settings.volume <= 0.0001 || slice.samples_interleaved.is_empty() {
            continue;
        }
        let mut processed = apply_voice_preset(
            slice.samples_interleaved,
            frame_count,
            slice.settings.voice_preset,
            sample_rate,
        );
        apply_three_band_eq(
            &mut processed,
            sample_rate as f32,
            slice.settings.eq_low_db,
            slice.settings.eq_mid_db,
            slice.settings.eq_high_db,
        );

        let us_per_frame = 1_000_000.0 / sample_rate as f64;
        for f in 0..frame_count {
            let t_us = slice.clip_local_time_us + (f as f64 * us_per_frame) as i64;
            let fade_gain = compute_fade_gain(
                t_us,
                slice.clip_duration_us,
                slice.settings.fade_in_us,
                slice.settings.fade_out_us,
            );
            let gain = slice.settings.volume.clamp(0.0, 2.0) * fade_gain;
            let i = f * 2;
            if i + 1 < processed.len() {
                master[i] += processed[i] * gain;
                master[i + 1] += processed[i + 1] * gain;
            }
        }
    }

    // Soft-clip limiter (tanh) prevents harsh digital clipping on summed tracks
    for s in &mut master {
        *s = if s.abs() > 0.92 {
            s.tanh()
        } else {
            *s
        };
    }
    master
}

fn compute_fade_gain(local_us: i64, duration_us: i64, fade_in_us: i64, fade_out_us: i64) -> f32 {
    let mut g = 1.0f32;
    if fade_in_us > 0 && local_us < fade_in_us {
        g *= (local_us.max(0) as f32 / fade_in_us as f32).clamp(0.0, 1.0);
    }
    let remain = duration_us - local_us;
    if fade_out_us > 0 && remain < fade_out_us {
        g *= (remain.max(0) as f32 / fade_out_us as f32).clamp(0.0, 1.0);
    }
    g
}

fn apply_voice_preset(
    input: &[f32],
    frame_count: usize,
    preset: VoicePreset,
    sample_rate: u32,
) -> Vec<f32> {
    let total_samples = frame_count * 2;
    let mut out = vec![0.0f32; total_samples];
    let in_frames = input.len() / 2;
    if in_frames == 0 {
        return out;
    }

    match preset {
        VoicePreset::Normal => {
            let copy_len = total_samples.min(input.len());
            out[..copy_len].copy_from_slice(&input[..copy_len]);
        }
        VoicePreset::Deep | VoicePreset::Chipmunk => {
            // Simple linear resampling pitch shift with wrap/clamp
            let ratio = if preset == VoicePreset::Deep { 0.74f32 } else { 1.42f32 };
            for f in 0..frame_count {
                let src_pos = (f as f32 * ratio).min((in_frames - 1) as f32);
                let i0 = src_pos.floor() as usize;
                let i1 = (i0 + 1).min(in_frames - 1);
                let frac = src_pos - i0 as f32;
                out[f * 2] = input[i0 * 2] * (1.0 - frac) + input[i1 * 2] * frac;
                out[f * 2 + 1] = input[i0 * 2 + 1] * (1.0 - frac) + input[i1 * 2 + 1] * frac;
            }
        }
        VoicePreset::Echo => {
            let delay_frames = ((sample_rate as f32) * 0.18) as usize;
            for f in 0..frame_count {
                let (l, r) = if f < in_frames {
                    (input[f * 2], input[f * 2 + 1])
                } else {
                    (0.0, 0.0)
                };
                let (dl, dr) = if f >= delay_frames {
                    let p = (f - delay_frames) * 2;
                    (out[p] * 0.45, out[p + 1] * 0.45)
                } else {
                    (0.0, 0.0)
                };
                out[f * 2] = l + dl;
                out[f * 2 + 1] = r + dr;
            }
        }
        VoicePreset::LoFi => {
            // 6-bit sample-and-hold + low-pass warmth
            let hold = 4usize;
            let mut prev_l = 0.0f32;
            let mut prev_r = 0.0f32;
            for f in 0..frame_count {
                let src_f = (f / hold) * hold;
                let (l, r) = if src_f < in_frames {
                    (input[src_f * 2], input[src_f * 2 + 1])
                } else {
                    (0.0, 0.0)
                };
                let ql = (l * 32.0).round() / 32.0;
                let qr = (r * 32.0).round() / 32.0;
                prev_l = prev_l * 0.6 + ql * 0.4;
                prev_r = prev_r * 0.6 + qr * 0.4;
                out[f * 2] = prev_l;
                out[f * 2 + 1] = prev_r;
            }
        }
    }
    out
}

#[derive(Clone, Copy)]
struct Biquad {
    b0: f32,
    b1: f32,
    b2: f32,
    a1: f32,
    a2: f32,
    z1: f32,
    z2: f32,
}

impl Biquad {
    fn peaking(sample_rate: f32, freq: f32, q: f32, gain_db: f32) -> Self {
        let a = 10.0f32.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * (freq / sample_rate).clamp(0.001, 0.45);
        let cos_w0 = w0.cos();
        let alpha = w0.sin() / (2.0 * q.max(0.1));
        let b0 = 1.0 + alpha * a;
        let b1 = -2.0 * cos_w0;
        let b2 = 1.0 - alpha * a;
        let a0 = 1.0 + alpha / a;
        let a1 = -2.0 * cos_w0;
        let a2 = 1.0 - alpha / a;
        Self {
            b0: b0 / a0,
            b1: b1 / a0,
            b2: b2 / a0,
            a1: a1 / a0,
            a2: a2 / a0,
            z1: 0.0,
            z2: 0.0,
        }
    }

    #[inline]
    fn process(&mut self, x: f32) -> f32 {
        let y = self.b0 * x + self.z1;
        self.z1 = self.b1 * x - self.a1 * y + self.z2;
        self.z2 = self.b2 * x - self.a2 * y;
        y
    }
}

fn apply_three_band_eq(buf: &mut [f32], sample_rate: f32, low_db: f32, mid_db: f32, high_db: f32) {
    if low_db.abs() < 0.05 && mid_db.abs() < 0.05 && high_db.abs() < 0.05 {
        return;
    }
    let mut low_l = Biquad::peaking(sample_rate, 180.0, 0.7, low_db);
    let mut low_r = low_l;
    let mut mid_l = Biquad::peaking(sample_rate, 1200.0, 1.0, mid_db);
    let mut mid_r = mid_l;
    let mut hi_l = Biquad::peaking(sample_rate, 6000.0, 0.7, high_db);
    let mut hi_r = hi_l;

    for chunk in buf.chunks_exact_mut(2) {
        let mut l = chunk[0];
        let mut r = chunk[1];
        if low_db.abs() >= 0.05 {
            l = low_l.process(l);
            r = low_r.process(r);
        }
        if mid_db.abs() >= 0.05 {
            l = mid_l.process(l);
            r = mid_r.process(r);
        }
        if high_db.abs() >= 0.05 {
            l = hi_l.process(l);
            r = hi_r.process(r);
        }
        chunk[0] = l;
        chunk[1] = r;
    }
}

/// Pure-Rust energy-band spectral-flux onset detector that finds rhythmic beat markers (in us)
/// from mono float PCM audio without any external FFT or cloud dependencies.
pub fn detect_beat_markers(mono_samples: &[f32], sample_rate: u32, sensitivity: f32) -> Vec<i64> {
    if mono_samples.is_empty() || sample_rate == 0 {
        return Vec::new();
    }
    let hop = ((sample_rate as usize) / 100).max(64); // 10ms hop
    let win = hop * 2;
    if mono_samples.len() < win {
        return Vec::new();
    }

    // Compute sub-band rectified energy envelope (low + mid + high proxy via 1-pole filters)
    let mut energies = Vec::with_capacity(mono_samples.len() / hop);
    let mut lp = 0.0f32;
    let mut prev_e = 0.0f32;
    let mut flux = Vec::new();

    let mut pos = 0usize;
    while pos + win <= mono_samples.len() {
        let mut bass_e = 0.0f32;
        let mut full_e = 0.0f32;
        for &s in &mono_samples[pos..pos + win] {
            lp = lp * 0.85 + s * 0.15;
            bass_e += lp * lp;
            full_e += s * s;
        }
        let combined = (bass_e * 1.6 + full_e * 0.4) / win as f32;
        let f = (combined - prev_e).max(0.0);
        prev_e = combined;
        energies.push(combined);
        flux.push(f);
        pos += hop;
    }

    if flux.len() < 8 {
        return Vec::new();
    }

    // Adaptive local threshold + refractory window (~240ms min spacing between beats)
    let sens = sensitivity.clamp(0.1, 1.0);
    let multiplier = 2.6 - sens * 1.25; // higher sensitivity -> lower multiplier
    let min_gap_hops = 24usize; // 240ms
    let mut last_beat_hop: Option<usize> = None;
    let mut beats = Vec::new();

    for i in 2..flux.len().saturating_sub(2) {
        let lo = i.saturating_sub(15);
        let hi = (i + 15).min(flux.len());
        let mean: f32 = flux[lo..hi].iter().sum::<f32>() / (hi - lo) as f32;
        let threshold = (mean * multiplier).max(1e-4);

        let is_peak = flux[i] > threshold && flux[i] >= flux[i - 1] && flux[i] >= flux[i + 1];
        if is_peak {
            if let Some(prev) = last_beat_hop {
                if i - prev < min_gap_hops {
                    continue;
                }
            }
            last_beat_hop = Some(i);
            let time_us = ((i * hop) as f64 / sample_rate as f64 * 1_000_000.0).round() as i64;
            beats.push(time_us);
        }
    }

    beats
}

/// Computes downsampled peak amplitudes (`0.0..1.0`) for timeline waveform rendering.
pub fn compute_waveform_peaks(mono_samples: &[f32], bucket_count: usize) -> Vec<f32> {
    if mono_samples.is_empty() || bucket_count == 0 {
        return Vec::new();
    }
    let step = mono_samples.len() as f64 / bucket_count as f64;
    let mut peaks = Vec::with_capacity(bucket_count);
    for b in 0..bucket_count {
        let start = ((b as f64 * step) as usize).min(mono_samples.len() - 1);
        let end = (((b + 1) as f64 * step).ceil() as usize).clamp(start + 1, mono_samples.len());
        let mut peak = 0.0f32;
        for &s in &mono_samples[start..end] {
            peak = peak.max(s.abs());
        }
        peaks.push(peak.clamp(0.0, 1.0));
    }
    peaks
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_periodic_120_bpm_pulses() {
        let sr = 16_000u32;
        let seconds = 4usize;
        let mut pcm = vec![0.0f32; sr as usize * seconds];
        // Inject 8 kick pulses at 0.5s intervals (120 BPM)
        for beat in 0..8 {
            let start = beat * (sr as usize / 2);
            for i in 0..800 {
                if start + i < pcm.len() {
                    let env = 1.0 - (i as f32 / 800.0);
                    let freq = 90.0 * (i as f32 / sr as f32) * 2.0 * PI;
                    pcm[start + i] = freq.sin() * env * 0.9;
                }
            }
        }
        let beats = detect_beat_markers(&pcm, sr, 0.7);
        assert!(beats.len() >= 6 && beats.len() <= 9, "detected {} beats: {:?}", beats.len(), beats);
    }

    #[test]
    fn mixes_tracks_with_fade_and_soft_limiter() {
        let frames = 480;
        let tone = vec![0.8f32; frames * 2];
        let s1 = AudioTrackSlice {
            samples_interleaved: &tone,
            clip_local_time_us: 0,
            clip_duration_us: 1_000_000,
            settings: AudioSettings {
                volume: 1.5,
                fade_in_us: 5_000,
                ..Default::default()
            },
        };
        let mixed = mix_stereo_buffer(&[s1], frames, MIX_SAMPLE_RATE);
        assert_eq!(mixed.len(), frames * 2);
        assert!(mixed[0].abs() < 0.05); // Fade in starts near zero
        assert!(mixed[mixed.len() - 1] <= 1.0 && mixed[mixed.len() - 1] > 0.7); // Soft-limited
    }

    #[test]
    fn waveform_peaks_handles_fewer_samples_than_buckets() {
        let peaks = compute_waveform_peaks(&[0.5, -0.8, 0.2], 96);
        assert_eq!(peaks.len(), 96);
        assert!((peaks[0] - 0.5).abs() < 1e-6);
        assert!(peaks.iter().any(|&p| (p - 0.8).abs() < 1e-6));
        assert!((peaks[95] - 0.2).abs() < 1e-6);
    }
}
