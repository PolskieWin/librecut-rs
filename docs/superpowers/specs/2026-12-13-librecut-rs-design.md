# LibreCut RS — Design Specification

**Date:** 2026-12-13
**Target Repository:** `PolskieWin/librecut-rs` (public, LGPL-3.0-only or MIT; default LGPL-3.0-only matching `libre-launcher` & `LibreMobile`)
**Platform:** Android `arm64-v8a` (minSdk 29 / Android 10+, targetSdk 36, compileSdk 36/37, 16 KB ELF page-aligned)

---

## 1. Intent & Why

Rebuild **LibreCut RS** from scratch as a free, 100% local, zero-telemetry Android video editor inspired 1:1 by CapCut's mobile editing workflow, replacing a previous AI-generated prototype that crashed continuously.

**Primary goals:**
- **Crash-free stability first:** Deterministic lifecycle ownership for `ANativeWindow`, Vulkan swapchain recreation, MediaCodec decode/encode queues, and JNI boundaries—zero dangling pointers, zero panics across FFI (`catch_unwind`), bounded memory budgets.
- **Material 3 Expressive UI:** Modern Jetpack Compose + Material 3 `1.5.0` Expressive dark studio theme + dynamic color support, keeping CapCut's muscle-memory layout (preview player on top, multi-track pinch-to-zoom timeline in middle, contextual bottom tool dock).
- **Fast local Vulkan + OpenGL ES + Rust engine with automatic GPU driver probing:** Rust (`rust-core`, `cdylib`, `opt-level = "z"`, LTO, `panic = "unwind"` for FFI `catch_unwind` safety) owns the non-destructive timeline DAG, undo/redo history, keyframe evaluator, audio PCM DSP mixer, LUT/color math, GPU driver scoring selector, and dual GPU compositors (**Vulkan 1.1 SPIR-V** + **OpenGL ES 3.0/3.1 GLSL ES**, with deterministic CPU fallback). At startup, the engine probes the phone's actual Vulkan and OpenGL ES drivers (hardware vs software, API version, compute/texture limits, known mobile GPU driver quirk table, and live initialization smoke test) and automatically picks the fastest stable backend for that device (with optional manual override in Settings). Android hardware `MediaCodec` + `MediaExtractor` + `MediaMuxer` handle H.264/HEVC decode/encode at hardware speed.
- **Full local feature set within ~100 MB APK budget:** Every practical local CapCut editing capability including offline AI Auto-Captions and offline AI Person Cutout / Background Removal, with **zero cloud accounts, zero ads, zero watermarks, zero telemetry** (`full` APK declares **zero `INTERNET` permission**; `lite` flavor declares `INTERNET` permission *only* in its flavor manifest for user-triggered SHA-256-verified in-app model downloads).

**Non-goals:**
- Cloud sync, TikTok account login, online template marketplace, copyright stock music streaming, or server-side AI generation (video-to-anime cloud models, cloud TTS).
- Supporting 32-bit `armeabi-v7a` or Android < 10 (API 29+ guarantees Vulkan 1.1, `AHardwareBuffer`, and modern `MediaCodec` hardware pipelines).

**Anti-goals (would count as failure even if APK builds):**
- Crashing on screen rotation, app background/resume, missing/corrupt media URI, rapid scrubbing, or back-to-back exports.
- Unresponsive UI thread (all decode, render, waveform extraction, AI inference, and export run off the main thread).
- Fake/stubbed buttons that do nothing when tapped.
- Committing large binary AI model weights into Git history (models are fetched/verified by SHA-256 during CI release packaging, keeping the git repo clean).

---

## 2. Constraints

- **APK size ceiling & flavors:**
  - `full` release APK (`arm64-v8a`, `<= 100 MB`): bundles offline AI models (`whisper.cpp` `ggml-tiny-q5_1.bin` + quantized portrait segmentation ONNX), open-source fonts, 16 cinematic `.cube` LUTs, and CC0 sound effects. Declares **zero `INTERNET` permission**.
  - `lite` release APK (`arm64-v8a`, `~15–20 MB`): omits pre-bundled AI weights. Declares `INTERNET` permission *only* inside `app/src/lite/AndroidManifest.xml` to power an explicit user-triggered in-app model downloader (SHA-256 verified against pinned release artifacts into `filesDir/models/`, zero background networking or telemetry).
- **Toolchain (verified against `PolskieWin/librecar-rs`):**
  - Gradle `9.6.0`, AGP `9.5.1`, Kotlin `2.2.10`, JDK 21
  - Compose BOM `2026.03.01`, `androidx.compose.material3:material3:1.5.0` (Material 3 Expressive)
  - Android NDK `27.2.12479018` (`glslc` for SPIR-V shader compilation + `cargo-ndk` with `-C link-arg=-Wl,-z,max-page-size=16384`)
  - `com.microsoft.onnxruntime:onnxruntime-android:1.32.0` (offline AI segmentation / cutout via XNNPACK/NNAPI)
  - `whisper.cpp` (pure C/C++ built via NDK CMake for offline multilingual speech-to-text captions)
- **Code review gate:** Every major milestone/module is reviewed by a fresh independent code-reviewer subagent before finalizing.
- **Verification environment (Builder Call):** Termux on Android ARM64 lacks local Android SDK/Cargo, so CI on GitHub Actions verifies everything: Rust unit tests (`cargo test`), SPIR-V shader compilation (`glslc`), Android JVM unit tests (`./gradlew testDebugUnitTest`), debug-only `x86_64` ABI instrumented Android Emulator crash-stress tests (`connectedFullDebugAndroidTest` covering activity rotation, background/resume, Vulkan/SwiftShader surface create/destroy churn, JNI roundtrips, missing-URI handling, and synthetic clip hardware-encode smoke test), and `arm64-v8a`-only `assembleFullRelease` / `assembleLiteRelease` APK size and 16 KB ELF alignment checks.

---

## 3. Approaches Considered

### Approach A: Pure FFmpeg Software Pipeline + WebView/XML UI (Rejected)
- Bundles a 60+ MB GPL FFmpeg binary and decodes/filters frames on CPU.
- Slow 1080p/4K scrubbing, high battery/heat, no Vulkan acceleration, doesn't match Material 3 Expressive Compose UI.

### Approach B: Media3 Transformer Only + Minimal Rust Wrapper (Rejected)
- Uses ExoPlayer/Media3 OpenGL ES effects exclusively, making Rust a thin unused shell and lacking Vulkan compute/fragment compositing.
- Harder to match CapCut's custom multi-track non-destructive timeline model, keyframes, and Vulkan shader pipeline cleanly.

### Approach C: Hybrid Rust Engine + Dual Vulkan 1.1 / OpenGL ES 3.0+ Compositor (Auto Driver Probe) + Android Hardware MediaCodec + Compose Material 3 Expressive UI (Selected)
- **Rust (`rust-core`):** Single source of truth for timeline state, clip split/trim/ripple/speed/reverse/freeze, keyframe curves (linear, ease-in/out, cubic bezier), undo/redo command stack, project JSON persistence, multi-track 48 kHz float PCM audio mixer (volume, fade, pitch/voice FX, beat-onset detector), `.cube` 3D LUT parser, GPU driver probe & backend scorer (`renderer/probe.rs`), and dual GPU compositors (**Vulkan 1.1 SPIR-V** + **OpenGL ES 3.0+ GLSL ES**) for transforms, crop, color grading, 12 transitions, 9 VFX, blend modes, chroma key, 4 masks with feathering, AI alpha matte compositing, and text/sticker overlay blitting.
- **Android Hardware Media Layer (Kotlin + JNI):** `MediaExtractor` + hardware `MediaCodec` decoder -> `ImageReader` / `AHardwareBuffer` (bounded to **4 frames per active decoder**, with a hard cap of **3 concurrent active video tracks** — 1 Main Video + up to 2 simultaneous Overlay/PiP clips — and automatic software-codec fallback if a SoC runs out of hardware decoder slots) -> Rust GPU compositor (Vulkan or OpenGL ES) -> hardware `MediaCodec` Surface encoder -> `MediaMuxer` MP4 (`+faststart`, 720p/1080p/4K, 24/30/60 fps).
- **Color Pipeline (Builder Call):** 8-bit SDR sRGB (`VK_FORMAT_R8G8B8A8_UNORM` / `GL_RGBA8`, SDR H.264/HEVC) end-to-end for consistent `.cube` LUT/color grading and broad device compatibility. 10-bit HLG/PQ HDR camera clips are automatically tone-mapped to SDR via hardware `MediaFormat.KEY_COLOR_TRANSFER_REQUEST` on Android 12+ (API 31+) and via a GPU HLG/PQ-to-SDR tone-mapping shader pass on Android 10–11 (API 29–30).
- **Automatic GPU Driver Probing & Dual Vulkan + OpenGL ES Backends (User Decision — replaces Builder Call #3):** At runtime, LibreCut probes both the device's Vulkan 1.1+ driver (`libvulkan.so`: device type, vendor/device ID, driver version, API version, compute/graphics queue, swapchain/Android surface extensions, max image dimension) and OpenGL ES 3.0+ driver (`EGL14`/`GLES30`: vendor, renderer, GLES version, max texture size, software vs hardware renderer, compute/external-OES support). `renderer/probe.rs` scores both candidates against a mobile GPU driver quality/quirk table (preferring Vulkan on modern Adreno 6xx+/7xx+, Mali-G7x/Immortalis, Xclipse; preferring OpenGL ES 3.x on older Adreno 5xx, PowerVR Rogue/IMG, Mali-T, early/broken Vulkan drivers, or when Vulkan is SwiftShader CPU emulation while GLES is hardware) and verifies live surface/pipeline init with automatic fallthrough: `Best GPU -> Alternate GPU -> cpu_fallback.rs`. Both Vulkan SPIR-V and GLES3 GLSL ES shaders achieve full feature parity across all 9 VFX, 12 transitions, 4 masks, color/LUT, blend, chroma key, and AI matte. Users can inspect the detected GPU/driver report and override `Auto / Vulkan / OpenGL ES / CPU` in Settings.
- **Offline AI Modules (within 100 MB `full` budget):**
  - **Auto-Captions:** Extract 16 kHz mono PCM from timeline audio -> `whisper.cpp` native JNI + `ggml-tiny-q5_1.bin` (~32 MB, multilingual) -> word/segment-timed Text track clips automatically placed on the timeline with editable styles.
  - **AI Person Cutout:** `onnxruntime-android:1.32.0` + quantized portrait segmentation ONNX (~6–12 MB) producing an 8-bit alpha mask texture passed straight into the Vulkan compositor shader for edge-feathered background removal / custom background replacement.
- **Jetpack Compose + Material 3 Expressive UI:** Zero-lag reactive UI subscribing to immutable snapshots from `rust-core`, with spring-animated bottom sheets, expressive pill toolbars, pinch-to-zoom timeline canvas, real-time audio waveforms, and safe lifecycle hooks.

**Why Approach C wins:** It fulfills every user requirement (100% local, Rust core, Vulkan fast rendering, Material 3 Expressive UI, rich ~100 MB offline CapCut feature set) while directly eliminating the three root causes of crashes in AI-built Android video editors (surface lifecycle races, unbounded decode RAM, and unguarded FFI panics).

---

## 4. Feature Matrix (CapCut 1:1 Local Core + ~100 MB Offline Extras)

### Hub & Project Management
- Project gallery (auto-saved thumbnails, duration, resolution, aspect ratio, rename, duplicate, delete).
- Non-destructive JSON project format (`project.librecut.json`, atomic temp-file save) + crash-recovery autosave after every edit command.
- Aspect ratio & canvas settings (`9:16`, `16:9`, `1:1`, `4:5`, `21:9`, background color/blur fill).

### Multi-Track Timeline & Editing
- **Source media storage (User Decision):** Reference original gallery files via SAF `ACTION_OPEN_DOCUMENT` (`takePersistableUriPermission`) for zero duplicate disk usage. A project-wide URI reference counter tracks active grants and releases unused grants when projects/clips are deleted so the app stays safely within Android's 512 persistable URI grant cap. If a referenced file is moved, deleted, or loses permission, the timeline shows a non-crashing "Missing Media" placeholder clip with a one-tap **Relink Clip** action.
- Tracks: **Main Video**, **Overlay / PiP** (up to 2 simultaneous video overlays at any timestamp — 3 concurrent video tracks total including Main Video — Builder Call), **Text & Captions**, **Stickers / Shapes**, **Audio / Voiceover / SFX**.
- Clip operations: Add media (SAF `ACTION_OPEN_DOCUMENT` photo/video/audio picker, zero broad storage permission needed), **Split**, **Trim** (edge drag handles), **Delete**, **Duplicate**, **Reorder**, **Ripple toggle**, **Freeze frame**, **Speed** (`0.1x–10x` constant + speed curve presets), **Reverse** (Builder Call: CapCut-style pre-transcode of the trimmed range to a temporary reversed/intra-keyframe `.mp4` in `cacheDir/reverse/` with disk-space precheck, progress UI, and clean cache eviction recovery rather than unbounded in-RAM GOP buffering), **Crop / Rotate / Flip / Fit / Fill**.
- Unlimited **Undo / Redo** command stack owned in Rust.
- Pinch-to-zoom timeline scale, snap-to-playhead & clip edges, frame-accurate stepping (`-1f` / `+1f`).

### Keyframes, Visual Effects, Color & Transitions
- **Keyframe animation** per clip on `position X/Y`, `scale`, `rotation`, `opacity` with easing curves (Linear, Ease In, Ease Out, Ease In-Out).
- **Color & Adjust (Vulkan shader):** Brightness, Contrast, Saturation, Exposure, Highlights, Shadows, Temperature/Warmth, Tint, Sharpen, Vignette, Fade, Grain + **16 bundled `.cube` film LUTs** (adjustable intensity).
- **Video Effects (Vulkan shader):** Glitch, RGB Split / Chromatic Aberration, Gaussian/Motion Blur, VHS Retro, Shake, Zoom Pulse, Black & White, Sepia, Edge Glow.
- **Transitions between clips (Vulkan dual-input shader):** Cross Dissolve, Dip to Black/White, Slide Left/Right/Up/Down, Zoom In/Out, Whip Blur, Glitch Cut, Wipe, Spin (adjustable `0.1s–2.0s` duration).
- **Compositing & Cutout:** Blend modes (Normal, Screen, Multiply, Overlay, Add/Linear Dodge, Darken, Lighten), **Chroma Key** (color picker + similarity + smoothness + spill suppression), **Masks** (Split, Circle, Rectangle, Mirror with feather & invert), and **Offline AI Person Cutout** (ONNX alpha mask).

### Text, Stickers & Offline Auto-Captions
- Rich text overlays rendered via Android `Canvas`/`StaticLayout` to RGBA bitmap textures uploaded to Vulkan: 10+ bundled open-source fonts, color, stroke/outline, drop shadow, rounded background box, letter/line spacing, and preset animations (Fade, Pop, Slide, Typewriter, Bounce).
- **Offline Auto-Captions:** One-tap `whisper.cpp` transcription of video/audio tracks generating editable timed caption clips + bold TikTok-style word highlight presets.
- Vector/bitmap stickers & basic shapes (arrows, callouts, badges).

### Audio & Beat Sync
- Extract audio from video clip, import local audio, in-app voiceover recorder (`AudioRecord` -> WAV/PCM).
- Volume (`0%–200%`), Mute, Fade In / Fade Out, Audio Speed sync, simple 3-band EQ & voice presets (Normal, Deep, Chipmunk, Echo, Lo-Fi) implemented in pure Rust PCM DSP.
- **Local Auto Beat Markers:** Pure Rust spectral-flux onset detector placing snap-friendly beat markers on audio tracks (no cloud required).

### Fast Hardware Export
- Resolution (`480p`, `720p`, `1080p`, `4K` when supported by device `MediaCodec`), FPS (`24`, `30`, `60`), Bitrate presets (`Low`, `Standard`, `High`, custom Mbps), Codec (`H.264 AVC` default, `H.265 HEVC` optional).
- **Background & Screen-Off Export (User Decision):** Hosted in an Android `ForegroundService` (`foregroundServiceType="mediaProcessing"` with `FOREGROUND_SERVICE_MEDIA_PROCESSING` on API 35+, requesting `POST_NOTIFICATIONS` on Android 13+ with graceful degraded operation if denied) displaying a live progress notification with a Cancel action so long exports continue safely when the user switches apps or locks the screen.
- Live progress bar, ETA, frame counter, cancel button, and clean save to Android Gallery (`MediaStore` -> `Movies/LibreCut`).

---

## 5. Crash-Prevention Architecture (Mandatory Invariants)

1. **FFI Safety Boundary (`rust-core/src/ffi.rs`):** Every `extern "C"` JNI entrypoint wraps execution in `std::panic::catch_unwind`, validates null pointers/handles via a generation-indexed `HandleTable`, and returns structured JSON error codes—never aborts the JVM.
2. **Surface Lifecycle State Machine:** `ANativeWindow` acquisition/release is serialized behind a single mutex + epoch counter. On `surfaceDestroyed`, Vulkan waits idle (`vkDeviceWaitIdle`) and destroys swapchain/surface *before* returning from the Android callback so `ANativeWindow` is never used after free.
3. **Swapchain Error Handling:** `VK_ERROR_OUT_OF_DATE_KHR` and `VK_SUBOPTIMAL_KHR` trigger clean in-place swapchain rebuild with `min(maxImageExtent, max(minImageExtent, requested))` clamping and zero-size (`0x0`) skip guards.
4. **Bounded Memory & Hardware Slots (Builder Call):** Each active video decoder caps its ring buffer at 4 frames, with a hard ceiling of 3 concurrent video tracks (Main + 2 Overlay/PiP) and automatic software-codec fallback if hardware `MediaCodec` slots saturate; Reverse clips pre-transcode to `cacheDir/reverse/` with disk-quota checks; thumbnail strip uses an LRU disk+memory cache capped at `48 MB`; `onTrimMemory` flushes decode and thumbnail caches cleanly.
5. **Graceful Degradation & Missing Media:** Missing optional AI model files in `lite` show an explicit **"Download Offline Model"** card (SHA-256 verified, user-initiated) instead of crashing with `FileNotFoundException`; moved/deleted SAF source URIs render a safe "Offline Media" card with a **Relink** picker instead of throwing `SecurityException` or `IOException`.

---

## 6. High-Level Module Map

```text
librecut-rs/
├── .cargo/config.toml                  # 16 KB page alignment for arm64-v8a
├── .github/workflows/build.yml         # Rust tests, SPIR-V compile, NDK build, Whisper+ONNX fetch, Gradle tests, Full+Lite APKs
├── rust-core/                          # Pure Rust native engine (liblibrecut_core.so)
│   ├── Cargo.toml
│   └── src/
│       ├── lib.rs                      # Module root & version info
│       ├── timeline.rs                 # Non-destructive Project/Track/Clip/Effect/Keyframe DAG + JSON serde
│       ├── commands.rs                 # Undo/Redo command engine + atomic autosave
│       ├── keyframes.rs                # Bezier/easing interpolation evaluator
│       ├── lut.rs                      # .cube 3D LUT parser & trilinear evaluator
│       ├── audio_dsp.rs                # Multi-track 48kHz PCM mixer, fades, 3-band EQ, voice FX, beat onset detector
│       ├── renderer/
│       │   ├── mod.rs                  # Frame graph compositor interface (Auto driver probe -> Vulkan / GLES3 / CPU)
│       │   ├── probe.rs                # GPU driver capability prober, quirk table & deterministic backend scorer
│       │   ├── vulkan.rs               # Dynamic Vulkan 1.1 loader, swapchain/pipeline + surface lifecycle guards
│       │   ├── gles.rs                 # OpenGL ES 3.0/3.1 shader program state, uniform/LUT/effect compositor bridge
│       │   └── cpu_fallback.rs         # Deterministic RGBA software compositor (also powers cargo unit tests!)
│       └── ffi.rs                      # Panic-safe JNI bridge (handle table, JSON DTOs, buffer blits, driver probe)
├── shaders/                            # Shaders for both GPU backends
│   ├── vulkan/                         # GLSL 450 compute shaders compiled to SPIR-V via NDK glslc
│   │   ├── composite.comp              # Layer transform, crop, color grading, LUT, 9 VFX, blend, 4 masks, chroma key, AI matte, HDR->SDR
│   │   └── transition.comp             # 12 dual-input clip transitions
│   └── gles/                           # GLSL ES 300 fragment/vertex shaders (bundled in assets/shaders/gles/)
│       ├── fullscreen.vert             # Full-screen quad vertex shader
│       ├── composite.frag              # Full parity with Vulkan composite.comp
│       └── transition.frag             # Full parity with Vulkan transition.comp
├── native-whisper/                     # Lightweight CMake wrapper around whisper.cpp for offline auto-captions
├── app/                                # Android Kotlin + Jetpack Compose (Material 3 Expressive)
│   └── src/main/
│       ├── assets/                     # Bundled fonts, 16 .cube LUTs, CC0 SFX, GLES3 shaders; CI populates models/ for full flavor
│       └── java/org/libre/cut/
│           ├── MainActivity.kt         # Edge-to-edge Material 3 Expressive host
│           ├── engine/
│           │   ├── NativeEngine.kt     # Typed JNI wrapper around liblibrecut_core.so
│           │   ├── GpuDriverProbe.kt   # Runtime Vulkan + EGL/GLES3 driver interrogation -> Rust scorer -> active backend
│           │   ├── GlesCompositor.kt   # EGL14 + GLES30/31 real-time preview & export Surface compositor
│           │   ├── VideoRendererHost.kt # Unified Surface host dispatching to Vulkan / GlesCompositor / CpuFallback with safe lifecycle
│           │   ├── MediaDecoder.kt     # Hardware MediaExtractor + MediaCodec frame/audio extractor + HDR->SDR & Reverse cache
│           │   ├── HardwareExporter.kt # Hardware MediaCodec Surface encoder + MediaMuxer pipeline
│           │   ├── ExportForegroundService.kt # Background/screen-off mediaProcessing export service + notification
│           │   ├── UriGrantManager.kt  # SAF persistable URI ref-counter (<=512 cap) + missing-media relink check
│           │   ├── TextTextureRenderer.kt # Canvas/StaticLayout styled text & caption RGBA rasterizer
│           │   └── ai/
│           │       ├── ModelDownloader.kt      # lite-only SHA-256 verified on-demand downloader (no-op in full)
│           │       ├── PersonCutoutEngine.kt   # ONNX Runtime offline background removal
│           │       └── AutoCaptionEngine.kt    # whisper.cpp offline speech-to-text captions
│           └── ui/
│               ├── theme/              # Material 3 Expressive Copper/Studio theme + Dynamic Color
│               ├── hub/                # Project gallery & new project creation
│               └── editor/             # Preview viewport, multi-track timeline, bottom tool docks, export sheet
└── docs/superpowers/
    ├── specs/2026-12-13-librecut-rs-design.md
    └── plans/2026-12-13-librecut-rs.md
```

---

## 7. Settled Builder Calls & What's Left to the Builder

### Settled Builder Calls (Review & Veto Allowed)
1. **CI Instrumented Crash-Stress Testing:** Debug builds include `x86_64` native libs solely for GitHub Actions Android Emulator (`connectedFullDebugAndroidTest`) lifecycle/rotation/Vulkan-SwiftShader/JNI/encode stress verification; release APKs ship `arm64-v8a` only.
2. **Reverse Cache & Multi-Track Concurrency Cap:** Reverse pre-transcodes the trimmed range to a temporary reversed `.mp4` in `cacheDir/reverse/` (checking free disk space first). Video playback caps active concurrent video tracks at 3 (1 Main + 2 Overlay/PiP), 4 buffered frames per decoder, with automatic software `MediaCodec` fallback when hardware decoder slots are exhausted.
3. **Dual Vulkan 1.1 + OpenGL ES 3.0+ with Runtime Driver Probing (User Decision):** Probes both Vulkan (`libvulkan.so`) and OpenGL ES (`EGL14`/`GLES30`) drivers on the device, scores hardware stability/capabilities in Rust `probe.rs`, picks the best backend automatically (with live init fallthrough `Best GPU -> Alternate GPU -> CPU fallback`), and exposes the driver diagnostics + manual backend selector in Settings. Both Vulkan SPIR-V and GLES3 GLSL ES shaders implement all 9 VFX, 12 transitions, 4 masks, color/LUT, blend, chroma key, HDR->SDR, and AI matte.
4. **8-Bit SDR Pipeline with Automatic HDR Tone-Mapping:** Internal rendering and export run in 8-bit SDR sRGB; 10-bit HLG/PQ HDR camera clips tone-map automatically to SDR via `KEY_COLOR_TRANSFER_REQUEST` on API 31+ and a Vulkan tone-mapping shader pass on API 29–30.

### Left to the Builder
- Exact Compose component animations, icon selections, and layout dimensions (within Material 3 Expressive dark studio guidelines).
- Exact `.cube` LUT coefficient presets and CC0 procedural SFX generation script so no copyrighted media is ever committed.
- Choice of exact pinned `whisper.cpp` commit hash and public MIT/Apache-2.0 portrait segmentation ONNX model URL (with SHA-256 verification in CI).
