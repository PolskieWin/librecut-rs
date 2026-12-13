# LibreCut RS Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build LibreCut RS — a crash-proof, 100% local Android (`arm64-v8a`, API 29+) video editor with a Rust core engine, dual Vulkan 1.1 SPIR-V and OpenGL ES 3.0+ GPU compositors backed by automatic runtime GPU driver probing, hardware MediaCodec decode/encode, offline AI Auto-Captions and Person Cutout, and a Jetpack Compose Material 3 Expressive (`1.5.0`) studio UI.

**Architecture:** `rust-core` (`cdylib` + `rlib`, `panic = "unwind"`, 16 KB ELF page-aligned) owns the non-destructive multi-track timeline DAG, unlimited undo/redo commands, keyframe curves, `.cube` 3D LUT parser, 48 kHz PCM audio mixer + DSP + beat-onset detector, deterministic GPU driver capability scorer (`probe.rs`), dynamic Vulkan 1.1 SPIR-V compositor (`vulkan.rs`), OpenGL ES 3.0+ compositor bridge (`gles.rs`), and deterministic RGBA CPU fallback (`cpu_fallback.rs`). Kotlin handles hardware `MediaCodec`/`MediaExtractor`/`MediaMuxer`, `ForegroundService` background export, SAF persistable URI reference counting, EGL/GLES3 shader rendering, ONNX Runtime portrait matting, `whisper.cpp` JNI transcription, and the Material 3 Expressive Compose UI.

**Tech Stack:** Rust 2021 (`jni`, `serde`, `serde_json`, `ash`, `libloading`), GLSL 450 SPIR-V (`glslc`) + GLSL ES 300, CMake (`whisper.cpp` `v1.9.6`), Gradle `9.6.0`, AGP `9.5.1`, Kotlin `2.2.10`, JDK 21, Compose BOM `2026.03.01`, Material 3 `1.5.0` Expressive, Android NDK `27.2.12479018`, `onnxruntime-android:1.32.0`.

**Spec:** `docs/superpowers/specs/2026-12-13-librecut-rs-design.md`

## Global Constraints

- Target ABI: `arm64-v8a` for release APKs; debug builds also compile `x86_64` for GitHub Actions Android Emulator stress tests.
- SDK levels: `minSdk = 29`, `targetSdk = 36`, `compileSdk = 37`, 16 KB ELF page alignment (`-Wl,-z,max-page-size=16384`).
- Flavors & permissions: `full` release APK `<= 100 MB`, declares zero `INTERNET` permission, bundles offline AI models (`ggml-tiny-q5_1.bin` + quantized MODNet ONNX), 16 `.cube` LUTs, CC0 SFX, open-source fonts. `lite` release APK omits bundled AI weights and declares `INTERNET` only in `app/src/lite/AndroidManifest.xml` for user-triggered SHA-256-verified downloads into `filesDir/models/`.
- FFI safety: `panic = "unwind"` in `rust-core/Cargo.toml`; every JNI entrypoint wrapped in `std::panic::catch_unwind` with generation-indexed `HandleTable` validation and structured JSON error responses.
- Concurrency & memory invariants: max 3 concurrent video tracks (1 Main + 2 Overlay/PiP), max 4 buffered frames per decoder, automatic software MediaCodec fallback on hardware slot exhaustion, reverse pre-transcode to `cacheDir/reverse/` with disk precheck, thumbnail cache capped at `48 MB`, `onTrimMemory` flushes caches.
- Surface safety: `ANativeWindow` / `Surface` create/resize/destroy serialized under mutex + epoch counter; `vkDeviceWaitIdle` / EGL teardown completes before `surfaceDestroyed` returns; `0x0` size guarded.
- Dual GPU backend selection: Runtime probe checks both Vulkan (`libvulkan.so`) and OpenGL ES (`EGL14`/`GLES30`) drivers, scores them in Rust `probe.rs` with mobile GPU quirk rules, initializes best backend with live fallthrough `Best GPU -> Alternate GPU -> CPU fallback`, and allows manual override in Settings.
- License: `LGPL-3.0-only`, zero telemetry, zero watermarks, zero committed large binary AI weights in Git.

## Review Focus

1. **FFI panic/handle abuse:** Invalid/stale handle IDs, null pointers, or malformed UTF-8/JSON passed across JNI must return structured `{ok:false, error:...}` JSON without aborting the JVM.
2. **Driver probe edge cases:** Devices where Vulkan reports SwiftShader/CPU or a buggy mobile driver (e.g., PowerVR/Mali-T/Adreno 5xx old driver) while GLES3 is hardware-accelerated must pick OpenGL ES 3.x; devices where both fail must cleanly fall back to CPU without crashing.
3. **Surface lifecycle churn & zero dimensions:** Rapid rotation, `surfaceDestroyed` mid-render, or `0x0` surface extents must never dereference a freed `ANativeWindow` or produce a Vulkan/EGL error crash.
4. **SAF missing/revoked URI & 512 grant cap:** Revoked/deleted media URIs must render a non-crashing Missing Media placeholder with Relink; deleting clips/projects must decrement ref counts and release unused persistable grants.
5. **Reverse & export resource boundaries:** Reverse transcode with insufficient free disk space, corrupt/empty media, or mid-export cancellation must fail/cancel cleanly, clean up temp files, and leave the ForegroundService stopped.

---

### Task 1: Repository Scaffold, Gradle 9.6.0, Cargo 16KB Alignment & License

**Files:**
- Create: `LICENSE` (LGPL-3.0-only), `.gitignore`, `.cargo/config.toml`, `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `gradle/wrapper/gradle-wrapper.properties`, `gradle/wrapper/gradle-wrapper.jar`, `gradlew`, `gradlew.bat`, `app/build.gradle.kts`, `app/proguard-rules.pro`, `app/src/main/AndroidManifest.xml`, `app/src/lite/AndroidManifest.xml`, `app/src/full/AndroidManifest.xml`, `app/src/main/res/values/strings.xml`, `app/src/main/res/values/themes.xml`

**Interfaces:**
- Produces: Multi-flavor Gradle project (`full`, `lite`), Cargo workspace config with 16 KB alignment flags, and flavor-isolated `INTERNET` permission.

- [ ] **Step 1:** Initialize git repository in `librecut-rs`, copy LGPL-3.0-only license, configure `.gitignore` (excluding downloaded AI weights, build outputs, `jniLibs` binaries).
- [ ] **Step 2:** Create `.cargo/config.toml` with `-C link-arg=-Wl,-z,max-page-size=16384` for `aarch64-linux-android` and `x86_64-linux-android`.
- [ ] **Step 3:** Create Gradle 9.6.0 wrapper files, `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`, `gradle.properties`, and `app/build.gradle.kts` with `full`/`lite` flavors, Compose Material 3 `1.5.0`, ONNX Runtime `1.32.0`, CMake hook for `native-whisper`, and manifest XML files (verifying zero `INTERNET` in `main` and `full`, `INTERNET` only in `lite`).
- [ ] **Step 4:** Commit scaffold.

---

### Task 2: Rust Core Engine — Timeline DAG, Commands, Keyframes, 3D LUTs & Audio DSP

**Files:**
- Create: `rust-core/Cargo.toml`, `rust-core/src/lib.rs`, `rust-core/src/timeline.rs`, `rust-core/src/commands.rs`, `rust-core/src/keyframes.rs`, `rust-core/src/lut.rs`, `rust-core/src/audio_dsp.rs`

**Interfaces:**
- Produces:
  - `Project`, `Track`, `TrackKind`, `Clip`, `ClipMediaKind`, `TransformParams`, `ColorAdjust`, `VideoEffect`, `TransitionSpec`, `MaskSpec`, `ChromaKeySpec`, `BlendMode`, `TextOverlaySpec`, `AudioSettings`, `VoicePreset`, `Keyframe`, `EasingKind`, `AspectRatio`
  - `CommandEngine`: `apply(&mut self, cmd: EditCommand) -> Result<ProjectSnapshot, EngineError>`, `undo()`, `redo()`, `save_atomic(path)`, `load(path)`
  - `evaluate_clip_transform(clip: &Clip, local_time_us: i64) -> EvaluatedTransform`
  - `Lut3D::parse_cube(text: &str) -> Result<Lut3D, String>` & `Lut3D::sample(r, g, b) -> [f32; 3]`
  - `AudioMixer::mix_buffer(...)`, `apply_eq_and_voice_fx(...)`, `detect_beat_markers(samples: &[f32], sample_rate: u32) -> Vec<i64>`

- [ ] **Step 1:** Implement `timeline.rs` with full non-destructive model, track concurrency validation (`MAX_CONCURRENT_VIDEO_TRACKS = 3`), clip operations (add, split, trim, delete, duplicate, reorder, ripple, freeze, speed `0.1x..10.0x`, reverse flag, relink URI, missing-media marker), and serde JSON schema.
- [ ] **Step 2:** Implement `keyframes.rs` (Linear, EaseIn, EaseOut, EaseInOut, CubicBezier interpolation) and `commands.rs` (unlimited undo/redo history stack + atomic temp-file-then-rename autosave).
- [ ] **Step 3:** Implement `lut.rs` (`.cube` 3D LUT parser supporting `LUT_3D_SIZE`, `DOMAIN_MIN`/`DOMAIN_MAX`, comments, and trilinear interpolation).
- [ ] **Step 4:** Implement `audio_dsp.rs` (48 kHz float PCM multi-track mixer, 0–200% gain, linear fade in/out, 3-band biquad EQ, voice FX presets: Normal/Deep/Chipmunk/Echo/LoFi, and spectral-flux/energy-flux beat onset detector returning microsecond beat timestamps).
- [ ] **Step 5:** Add comprehensive Rust unit tests covering all timeline mutations, concurrency caps, undo/redo, keyframe easing, `.cube` parsing, audio mixing, voice FX, and beat detection.
- [ ] **Step 6:** Commit Rust core domain modules.

---

### Task 3: Dual GPU Backend — Driver Prober, Vulkan 1.1 SPIR-V, OpenGL ES 3.0+, CPU Fallback & Panic-Safe JNI FFI

**Files:**
- Create: `rust-core/src/renderer/mod.rs`, `rust-core/src/renderer/probe.rs`, `rust-core/src/renderer/vulkan.rs`, `rust-core/src/renderer/gles.rs`, `rust-core/src/renderer/cpu_fallback.rs`, `rust-core/src/ffi.rs`
- Create: `shaders/vulkan/composite.comp`, `shaders/vulkan/transition.comp`, `shaders/gles/fullscreen.vert`, `shaders/gles/composite.frag`, `shaders/gles/transition.frag`

**Interfaces:**
- Consumes: `timeline`, `commands`, `keyframes`, `lut`, `audio_dsp`
- Produces:
  - `GpuProbeReport`, `VulkanProbeInfo`, `GlesProbeInfo`, `GraphicsBackend` (`Vulkan`, `OpenGlEs`, `CpuFallback`), `BackendPreference` (`Auto`, `ForceVulkan`, `ForceOpenGlEs`, `ForceCpu`)
  - `select_best_backend(vulkan: &VulkanProbeInfo, gles: &GlesProbeInfo, pref: BackendPreference) -> GpuSelectionResult`
  - `VulkanRenderer`: dynamic `libvulkan.so` loading via `ash::Entry::load()`, physical device enumeration & live probe (`probe_vulkan_driver()`), surface epoch mutex, swapchain extent clamping + `0x0` guard, `vkDeviceWaitIdle` before surface teardown, SPIR-V compute/copy pipeline
  - `GlesShaderBridge`: prepares uniform packets, packed 3D LUT atlas, and render plans for `GlesCompositor`
  - `CpuCompositor`: deterministic RGBA software compositor (transforms, crop, color/LUT, blend modes, chroma key, masks, AI alpha matte, transitions)
  - Panic-safe JNI exports in `ffi.rs` (`org.libre.cut.engine.NativeEngine`): handle lifecycle, project commands, timeline evaluation, GPU driver probing & selection, LUT loading, audio DSP + beat detection, Vulkan surface bind/resize/render/destroy, CPU software render fallback.

- [ ] **Step 1:** Implement `probe.rs` with full mobile GPU driver scoring heuristics (Adreno 6xx+/7xx+, Mali-G7x/Immortalis, Xclipse, PowerVR/IMG, Mali-T, Adreno 5xx, SwiftShader/emulator detection, API version, compute support, max texture size, ordered fallback chain) + unit tests for every driver profile class.
- [ ] **Step 2:** Write GLSL 450 Vulkan compute shaders (`shaders/vulkan/composite.comp`, `shaders/vulkan/transition.comp`) and matching GLSL ES 300 shaders (`shaders/gles/fullscreen.vert`, `shaders/gles/composite.frag`, `shaders/gles/transition.frag`) with full parity across all 9 VFX, 12 transitions, 4 masks, color/12 adjustments, 3D LUT, 7 blend modes, chroma key + spill suppression, AI alpha matte, and HLG/PQ HDR->SDR tone mapping.
- [ ] **Step 3:** Implement `vulkan.rs` (dynamic `libvulkan.so` probing + safe Android surface/swapchain lifecycle + embedded SPIR-V loading with clean fallback), `gles.rs`, `cpu_fallback.rs` (with deterministic pixel tests), and `renderer/mod.rs`.
- [ ] **Step 4:** Implement `ffi.rs` with generation-indexed `HandleTable`, `std::panic::catch_unwind` on every JNI function, and unit tests for invalid handles, stale generations, and malformed JSON.
- [ ] **Step 5:** Commit renderer, shaders, and FFI.

---

### Task 4: Native `whisper.cpp` JNI Bridge & Procedural Bundled Assets (16 LUTs, CC0 SFX, Shaders, Fonts)

**Files:**
- Create: `native-whisper/CMakeLists.txt`, `native-whisper/whisper_jni.cpp`
- Create: `scripts/generate_assets.py` (generates 16 cinematic `.cube` LUTs and CC0 procedural WAV SFX), `app/src/main/assets/luts/*.cube`, `app/src/main/assets/sfx/*.wav`, `app/src/main/assets/shaders/gles/*`

**Interfaces:**
- Produces: `liblibrecut_whisper.so` JNI symbols for `org.libre.cut.engine.ai.AutoCaptionEngine` (gracefully builds a clean stub-free dynamic bridge or links full `whisper.cpp` `v1.9.6` when `WHISPER_CPP_DIR` is present in CI), plus 16 real `.cube` LUTs, 10 CC0 SFX WAV files, and GLES shaders in `assets/`.

- [ ] **Step 1:** Write `native-whisper/CMakeLists.txt` and `native-whisper/whisper_jni.cpp` using `whisper_init_from_file_with_params`, `whisper_full`, segment start/end/text extraction into JSON, and 16 KB page alignment (`-Wl,-z,max-page-size=16384`).
- [ ] **Step 2:** Write `scripts/generate_assets.py` and run it locally with `python3` to generate 16 distinct cinematic 17x17x17 `.cube` LUTs (Teal & Orange, Kodak 2383, Fuji Eterna, Noir B&W, Warm Golden, Cyberpunk Neon, Matte Vintage, Bleach Bypass, Nordic Cold, Sunset Fade, Pastel Dream, Moody Forest, Vibrant Pop, Sepia Archive, High Key Studio, Midnight Blue) and 10 CC0 WAV sound effects (Whoosh, Pop, Glitch, Bass Drop, Camera Shutter, Vinyl Scratch, Swoosh Rise, Click UI, Ding Chime, Cinematic Boom), plus copy GLES shaders into `app/src/main/assets/shaders/gles/`.
- [ ] **Step 3:** Commit native-whisper and bundled assets.

---

### Task 5: Android Media Engine, Dual GPU Host (Vulkan + OpenGL ES), Export Service, SAF Grants & Offline AI

**Files:**
- Create:
  - `app/src/main/java/org/libre/cut/engine/NativeEngine.kt`
  - `app/src/main/java/org/libre/cut/engine/EngineModels.kt`
  - `app/src/main/java/org/libre/cut/engine/GpuDriverProbe.kt`
  - `app/src/main/java/org/libre/cut/engine/GlesCompositor.kt`
  - `app/src/main/java/org/libre/cut/engine/VideoRendererHost.kt`
  - `app/src/main/java/org/libre/cut/engine/UriGrantManager.kt`
  - `app/src/main/java/org/libre/cut/engine/MediaDecoder.kt`
  - `app/src/main/java/org/libre/cut/engine/TextTextureRenderer.kt`
  - `app/src/main/java/org/libre/cut/engine/AudioRecorderEngine.kt`
  - `app/src/main/java/org/libre/cut/engine/HardwareExporter.kt`
  - `app/src/main/java/org/libre/cut/engine/ExportForegroundService.kt`
  - `app/src/main/java/org/libre/cut/engine/ProjectRepository.kt`
  - `app/src/main/java/org/libre/cut/engine/ai/ModelCatalog.kt`
  - `app/src/main/java/org/libre/cut/engine/ai/PersonCutoutEngine.kt`
  - `app/src/main/java/org/libre/cut/engine/ai/AutoCaptionEngine.kt`
  - `app/src/full/java/org/libre/cut/engine/ai/ModelDownloader.kt`
  - `app/src/lite/java/org/libre/cut/engine/ai/ModelDownloader.kt`

**Interfaces:**
- Consumes: `NativeEngine` JNI bindings, `app/src/main/assets/`
- Produces: Complete non-blocking coroutine/worker-thread media engine, automatic GPU driver probing + Vulkan/GLES3/CPU surface renderer host, hardware MediaCodec decode/reverse/export pipeline, background `ExportForegroundService`, SAF URI ref-counter (`<= 512` grants), offline ONNX MODNet matting, and offline `whisper.cpp` auto-captions.

- [ ] **Step 1:** Implement `EngineModels.kt` and `NativeEngine.kt` with typed `@Serializable` DTOs matching Rust JSON structures 1:1.
- [ ] **Step 2:** Implement `GpuDriverProbe.kt` (live EGL14/GLES30 PBuffer probe + Rust `libvulkan.so` probe -> Rust `selectBestBackend`), `GlesCompositor.kt` (full EGL14 + GLES30 shader pipeline executing `composite.frag` & `transition.frag` with 3D/tiled LUT, 9 VFX, 12 transitions, 4 masks, blend, chroma key, AI matte, HDR->SDR, clean teardown), and `VideoRendererHost.kt` (serialized mutex + epoch surface lifecycle with automatic live fallthrough `Best GPU -> Alternate GPU -> CPU`).
- [ ] **Step 3:** Implement `UriGrantManager.kt`, `MediaDecoder.kt` (4-frame bounded ring buffer, 3-track cap, software codec fallback, API 31+ `KEY_COLOR_TRANSFER_REQUEST` HDR->SDR, reverse pre-transcode to `cacheDir/reverse/` with disk-space check, 48 MB LRU thumbnail cache + `onTrimMemory`), `TextTextureRenderer.kt`, and `AudioRecorderEngine.kt`.
- [ ] **Step 4:** Implement `HardwareExporter.kt`, `ExportForegroundService.kt` (`mediaProcessing` foreground service + progress notification + cancel action + `MediaStore` `Movies/LibreCut` output), `ProjectRepository.kt`, and AI modules (`ModelCatalog.kt`, `PersonCutoutEngine.kt`, `AutoCaptionEngine.kt`, flavor-specific `ModelDownloader.kt` where `full` has zero networking and `lite` downloads with SHA-256 verification).
- [ ] **Step 5:** Commit Android engine layer.

---

### Task 6: Material 3 Expressive (`1.5.0`) Studio UI — Theme, Hub, Editor, Timeline, Tool Docks & Settings

**Files:**
- Create:
  - `app/src/main/java/org/libre/cut/MainActivity.kt`
  - `app/src/main/java/org/libre/cut/LibreCutApp.kt`
  - `app/src/main/java/org/libre/cut/ui/theme/Theme.kt`
  - `app/src/main/java/org/libre/cut/ui/hub/HubScreen.kt`
  - `app/src/main/java/org/libre/cut/ui/editor/EditorViewModel.kt`
  - `app/src/main/java/org/libre/cut/ui/editor/EditorScreen.kt`
  - `app/src/main/java/org/libre/cut/ui/editor/PreviewViewport.kt`
  - `app/src/main/java/org/libre/cut/ui/editor/TimelineCanvas.kt`
  - `app/src/main/java/org/libre/cut/ui/editor/ToolDocks.kt`
  - `app/src/main/java/org/libre/cut/ui/editor/ExportSheet.kt`
  - `app/src/main/java/org/libre/cut/ui/settings/DriverSettingsSheet.kt`

**Interfaces:**
- Consumes: `ProjectRepository`, `VideoRendererHost`, `GpuDriverProbe`, `MediaDecoder`, `HardwareExporter`, `ExportForegroundService`, `PersonCutoutEngine`, `AutoCaptionEngine`, `ModelDownloader`
- Produces: Complete CapCut-inspired dark studio Material 3 Expressive (`1.5.0`) UI with `MaterialExpressiveTheme` + `MotionScheme.expressive()`, zero fake/stub buttons, GPU driver diagnostics & backend selector sheet, multi-track pinch-to-zoom timeline with audio waveform & beat markers, contextual bottom tool dock (Edit, Audio, Text/Captions, Effects, Color/LUT, Transitions, Cutout/Mask/Chroma, Stickers/Canvas), and live Export sheet.

- [ ] **Step 1:** Implement `Theme.kt` (`MaterialExpressiveTheme`, `MotionScheme.expressive()`, Studio Dark + Dynamic Color + Copper/Amber/Cyan expressive accents) and `LibreCutApp.kt` (`onTrimMemory` hook).
- [ ] **Step 2:** Implement `HubScreen.kt` (project gallery cards, new project with aspect ratio picker, rename/duplicate/delete, GPU driver badge pill opening `DriverSettingsSheet`, offline AI model manager).
- [ ] **Step 3:** Implement `EditorViewModel.kt` (reactive immutable state from Rust core, SAF picker, relink missing media, undo/redo, playback loop, scrubbing, keyframe CRUD, reverse transcode progress, voiceover recording, auto-captions, AI cutout, beat detection, export binding).
- [ ] **Step 4:** Implement `PreviewViewport.kt` (`SurfaceView` bound to `VideoRendererHost` + overlay bounding box drag/pinch + live active GPU backend badge), `TimelineCanvas.kt` (pinch-to-zoom multi-track canvas, playhead scrub, snap, trim handles, waveforms, beat markers, missing-media badge), `ToolDocks.kt` (every tool functional and wired to `EditorViewModel`), `ExportSheet.kt`, `DriverSettingsSheet.kt`, and `EditorScreen.kt` + `MainActivity.kt`.
- [ ] **Step 5:** Commit UI layer.

---

### Task 7: Unit Tests, Instrumented Emulator Crash-Stress Tests, CI Pipeline & Verification

**Files:**
- Create:
  - `app/src/test/java/org/libre/cut/EngineUnitTest.kt`
  - `app/src/androidTest/java/org/libre/cut/CrashStressInstrumentedTest.kt`
  - `.github/workflows/build.yml`
  - `README.md`

**Interfaces:**
- Produces: JVM unit tests, Android Emulator crash-stress tests (rotation, background/resume, Vulkan/GLES/SwiftShader surface create/destroy churn, JNI roundtrips, missing-URI handling, synthetic MediaCodec encode smoke test), and full GitHub Actions CI verifying Rust tests, SPIR-V `glslc` compilation, NDK build (`arm64-v8a` + debug `x86_64`), Whisper `v1.9.6` CMake build, SHA-256 verified AI model fetch for `full` flavor, JVM tests, Emulator instrumented tests, `full` (<= 100 MB, zero `INTERNET` check, 16 KB ELF alignment check) and `lite` APK builds.

- [ ] **Step 1:** Write JVM unit tests (`EngineUnitTest.kt`) and Android Emulator instrumented stress tests (`CrashStressInstrumentedTest.kt`).
- [ ] **Step 2:** Write `.github/workflows/build.yml` and `README.md`.
- [ ] **Step 3:** Dispatch fresh code-reviewer subagent to audit Rust core/FFI/shaders and Android Kotlin/Compose/CI; fix all reported issues.
- [ ] **Step 4:** Create `PolskieWin/librecut-rs` on GitHub, push `main`, monitor GitHub Actions until every check passes green, and fix any CI failure until 100% verified.
