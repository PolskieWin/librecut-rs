#!/usr/bin/env python3
"""
Procedurally generates 100% original CC0 assets for LibreCut RS:
- 16 cinematic 17x17x17 .cube 3D LUTs in app/src/main/assets/luts/
- 10 CC0 48kHz mono 16-bit WAV SFX in app/src/main/assets/sfx/
- Syncs GLSL ES 300 shaders into app/src/main/assets/shaders/gles/
Zero copyrighted media is ever committed.
"""

import math
import os
import random
import shutil
import struct
import wave

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
LUT_DIR = os.path.join(ASSETS, "luts")
SFX_DIR = os.path.join(ASSETS, "sfx")
GLES_DST = os.path.join(ASSETS, "shaders", "gles")
GLES_SRC = os.path.join(ROOT, "shaders", "gles")


def clamp(v, lo=0.0, hi=1.0):
    return max(lo, min(hi, v))


def s_curve(x, strength=0.35):
    s = x * x * (3.0 - 2.0 * x)
    return x * (1.0 - strength) + s * strength


def luma(r, g, b):
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def sat(r, g, b, amt):
    y = luma(r, g, b)
    return (
        clamp(y + (r - y) * amt),
        clamp(y + (g - y) * amt),
        clamp(y + (b - y) * amt),
    )


LUT_RECIPES = [
    ("01_teal_orange", "Teal & Orange", lambda r, g, b: (
        clamp(s_curve(r, 0.35) + 0.08 * luma(r, g, b) - 0.04 * (1.0 - luma(r, g, b))),
        clamp(s_curve(g, 0.25) + 0.02 * (1.0 - luma(r, g, b))),
        clamp(s_curve(b, 0.30) + 0.11 * (1.0 - luma(r, g, b)) - 0.07 * luma(r, g, b)),
    )),
    ("02_kodak_2383", "Kodak 2383 Print", lambda r, g, b: (
        clamp(s_curve(r, 0.55) * 1.04 + 0.015),
        clamp(s_curve(g, 0.50) * 0.99 + 0.01),
        clamp(s_curve(b, 0.48) * 0.94 + 0.03 * (1.0 - b)),
    )),
    ("03_fuji_eterna", "Fuji Eterna Soft", lambda r, g, b: (
        clamp(0.03 + s_curve(r, 0.20) * 0.92),
        clamp(0.035 + s_curve(g, 0.22) * 0.94),
        clamp(0.04 + s_curve(b, 0.20) * 0.91),
    )),
    ("04_noir_bw", "Noir Monochrome", lambda r, g, b: (
        s_curve(luma(r, g, b), 0.75),
        s_curve(luma(r, g, b), 0.75),
        s_curve(luma(r, g, b), 0.75),
    )),
    ("05_warm_golden", "Warm Golden Hour", lambda r, g, b: (
        clamp(r * 1.12 + 0.03),
        clamp(g * 1.03 + 0.01),
        clamp(b * 0.84),
    )),
    ("06_cyberpunk_neon", "Cyberpunk Neon", lambda r, g, b: (
        clamp(s_curve(r, 0.5) * 1.12 + 0.06 * (1.0 - g)),
        clamp(s_curve(g, 0.4) * 0.88 + 0.05 * b),
        clamp(s_curve(b, 0.5) * 1.18 + 0.05),
    )),
    ("07_matte_vintage", "Matte Vintage 70s", lambda r, g, b: (
        clamp(0.07 + r * 0.86 + 0.02),
        clamp(0.06 + g * 0.84),
        clamp(0.05 + b * 0.78),
    )),
    ("08_bleach_bypass", "Bleach Bypass", lambda r, g, b: sat(
        s_curve(r, 0.8), s_curve(g, 0.8), s_curve(b, 0.8), 0.45
    )),
    ("09_nordic_cold", "Nordic Cold", lambda r, g, b: (
        clamp(r * 0.88),
        clamp(g * 0.98 + 0.01),
        clamp(b * 1.12 + 0.04),
    )),
    ("10_sunset_fade", "Sunset Fade", lambda r, g, b: (
        clamp(0.05 + r * 1.06),
        clamp(0.03 + g * 0.92),
        clamp(0.06 + b * 0.90),
    )),
    ("11_pastel_dream", "Pastel Dream", lambda r, g, b: sat(
        clamp(0.10 + r * 0.86), clamp(0.10 + g * 0.86), clamp(0.12 + b * 0.86), 0.78
    )),
    ("12_moody_forest", "Moody Forest", lambda r, g, b: (
        clamp(s_curve(r, 0.4) * 0.88),
        clamp(s_curve(g, 0.45) * 1.04),
        clamp(s_curve(b, 0.4) * 0.90 + 0.02),
    )),
    ("13_vibrant_pop", "Vibrant Pop", lambda r, g, b: sat(
        s_curve(r, 0.35), s_curve(g, 0.35), s_curve(b, 0.35), 1.38
    )),
    ("14_sepia_archive", "Sepia Archive", lambda r, g, b: (
        clamp(0.393 * r + 0.769 * g + 0.189 * b),
        clamp(0.349 * r + 0.686 * g + 0.168 * b),
        clamp(0.272 * r + 0.534 * g + 0.131 * b),
    )),
    ("15_high_key_studio", "High Key Studio", lambda r, g, b: (
        clamp(math.pow(r, 0.82) * 1.05),
        clamp(math.pow(g, 0.82) * 1.05),
        clamp(math.pow(b, 0.82) * 1.06),
    )),
    ("16_midnight_blue", "Midnight Blue", lambda r, g, b: (
        clamp(s_curve(r, 0.45) * 0.78),
        clamp(s_curve(g, 0.45) * 0.88),
        clamp(s_curve(b, 0.50) * 1.18 + 0.05),
    )),
]


def generate_luts():
    os.makedirs(LUT_DIR, exist_ok=True)
    size = 17
    denom = float(size - 1)
    for slug, title, fn in LUT_RECIPES:
        path = os.path.join(LUT_DIR, f"{slug}.cube")
        lines = [
            f"# LibreCut RS CC0 LUT - {title}",
            f'TITLE "{title}"',
            f"LUT_3D_SIZE {size}",
            "DOMAIN_MIN 0.0 0.0 0.0",
            "DOMAIN_MAX 1.0 1.0 1.0",
        ]
        for b in range(size):
            fb = b / denom
            for g in range(size):
                fg = g / denom
                for r in range(size):
                    fr = r / denom
                    nr, ng, nb = fn(fr, fg, fb)
                    lines.append(f"{nr:.5f} {ng:.5f} {nb:.5f}")
        with open(path, "w", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")


def write_wav(path, samples, sr=48000):
    with wave.open(path, "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sr)
        frames = bytearray()
        for s in samples:
            v = int(max(-1.0, min(1.0, s)) * 32767.0)
            frames.extend(struct.pack("<h", v))
        wf.writeframes(bytes(frames))


def generate_sfx():
    os.makedirs(SFX_DIR, exist_ok=True)
    sr = 48000
    rng = random.Random(20261213)

    # 1. Whoosh (band-swept filtered noise)
    n = int(sr * 0.45)
    lp = 0.0
    whoosh = []
    for i in range(n):
        t = i / n
        env = math.sin(math.pi * t) ** 1.6
        cutoff = 0.04 + 0.25 * math.sin(math.pi * t)
        lp += (rng.uniform(-1, 1) - lp) * cutoff
        whoosh.append(lp * env * 0.9)
    write_wav(os.path.join(SFX_DIR, "whoosh.wav"), whoosh, sr)

    # 2. Pop (fast upward sine pitch drop)
    n = int(sr * 0.12)
    phase = 0.0
    pop = []
    for i in range(n):
        t = i / n
        freq = 220.0 + 620.0 * math.exp(-t * 18.0)
        phase += 2.0 * math.pi * freq / sr
        pop.append(math.sin(phase) * math.exp(-t * 22.0) * 0.85)
    write_wav(os.path.join(SFX_DIR, "pop.wav"), pop, sr)

    # 3. Glitch (stuttered bit-crushed burst)
    n = int(sr * 0.28)
    glitch = []
    for i in range(n):
        t = i / n
        gate = 1.0 if (i // 1200) % 2 == 0 else 0.25
        freq = 180.0 + ((i // 700) % 5) * 310.0
        val = math.sin(2.0 * math.pi * freq * (i / sr))
        val = round(val * 4.0) / 4.0
        glitch.append(val * gate * (1.0 - t) * 0.7)
    write_wav(os.path.join(SFX_DIR, "glitch.wav"), glitch, sr)

    # 4. Bass Drop (sub-bass pitch glide 140Hz -> 36Hz)
    n = int(sr * 0.75)
    phase = 0.0
    bass = []
    for i in range(n):
        t = i / n
        freq = 36.0 + 104.0 * math.exp(-t * 5.0)
        phase += 2.0 * math.pi * freq / sr
        bass.append(math.tanh(math.sin(phase) * 1.4) * (1.0 - t * 0.85) * 0.9)
    write_wav(os.path.join(SFX_DIR, "bass_drop.wav"), bass, sr)

    # 5. Camera Shutter (double crisp click)
    n = int(sr * 0.18)
    shutter = []
    for i in range(n):
        t = i / sr
        e1 = math.exp(-t * 95.0)
        e2 = math.exp(-max(0.0, t - 0.055) * 110.0) if t >= 0.055 else 0.0
        shutter.append(rng.uniform(-1, 1) * (e1 + 0.75 * e2) * 0.85)
    write_wav(os.path.join(SFX_DIR, "camera_shutter.wav"), shutter, sr)

    # 6. Vinyl Scratch (FM chirp)
    n = int(sr * 0.30)
    phase = 0.0
    scratch = []
    for i in range(n):
        t = i / n
        freq = 400.0 + 900.0 * math.sin(t * 2.0 * math.pi * 2.5)
        phase += 2.0 * math.pi * max(80.0, freq) / sr
        scratch.append(math.sin(phase) * math.sin(math.pi * t) * 0.65)
    write_wav(os.path.join(SFX_DIR, "vinyl_scratch.wav"), scratch, sr)

    # 7. Swoosh Rise (rising harmonic sweep)
    n = int(sr * 0.60)
    phase = 0.0
    rise = []
    for i in range(n):
        t = i / n
        freq = 160.0 + 1100.0 * (t ** 2)
        phase += 2.0 * math.pi * freq / sr
        rise.append((0.6 * math.sin(phase) + 0.4 * rng.uniform(-1, 1) * t) * (t ** 1.2) * (1.0 - 0.15 * t) * 0.8)
    write_wav(os.path.join(SFX_DIR, "swoosh_rise.wav"), rise, sr)

    # 8. UI Click
    n = int(sr * 0.04)
    click = [math.sin(2.0 * math.pi * 1400.0 * (i / sr)) * math.exp(-(i / n) * 16.0) * 0.75 for i in range(n)]
    write_wav(os.path.join(SFX_DIR, "ui_click.wav"), click, sr)

    # 9. Ding Chime (bell harmonics)
    n = int(sr * 0.65)
    ding = []
    for i in range(n):
        t = i / sr
        val = (
            math.sin(2.0 * math.pi * 880.0 * t) * math.exp(-t * 5.0)
            + 0.45 * math.sin(2.0 * math.pi * 1760.0 * t) * math.exp(-t * 8.0)
            + 0.25 * math.sin(2.0 * math.pi * 2640.0 * t) * math.exp(-t * 12.0)
        )
        ding.append(val * 0.55)
    write_wav(os.path.join(SFX_DIR, "ding_chime.wav"), ding, sr)

    # 10. Cinematic Boom
    n = int(sr * 1.0)
    phase = 0.0
    lp = 0.0
    boom = []
    for i in range(n):
        t = i / sr
        freq = 44.0 + 60.0 * math.exp(-t * 6.0)
        phase += 2.0 * math.pi * freq / sr
        lp += (rng.uniform(-1, 1) - lp) * 0.06
        boom.append((math.sin(phase) * 0.75 + lp * 0.5) * math.exp(-t * 2.8) * 0.9)
    write_wav(os.path.join(SFX_DIR, "cinematic_boom.wav"), boom, sr)


def sync_gles_shaders():
    os.makedirs(GLES_DST, exist_ok=True)
    for fname in os.listdir(GLES_SRC):
        shutil.copy2(os.path.join(GLES_SRC, fname), os.path.join(GLES_DST, fname))


if __name__ == "__main__":
    generate_luts()
    generate_sfx()
    sync_gles_shaders()
    print(f"Generated {len(LUT_RECIPES)} .cube LUTs, 10 CC0 SFX WAVs, and synced GLES3 shaders.")
