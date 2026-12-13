# LibreCut RS

Free, open-source (LGPL-3.0-only), 100% local Android video editor built in **Rust** + **Kotlin Jetpack Compose Material 3 Expressive (`1.5.0`)**, with **dual Vulkan 1.1 SPIR-V & OpenGL ES 3.0+ GPU backends** backed by automatic runtime GPU driver probing.

## Highlights

- **Automatic GPU Driver Probing (Vulkan 1.1 vs OpenGL ES 3.0+ vs CPU):**
  At startup, LibreCut probes both the phone's `libvulkan.so` driver (hardware vs software, API version, compute queue, swapchain support, max texture size) and `EGL14`/`GLES30` driver, scores them against a mobile GPU quirk table in Rust (`rust-core/src/renderer/probe.rs`), and picks the fastest stable backend automatically — with live fallthrough (`Best GPU -> Alternate GPU -> CPU Fallback`) and a manual override + live diagnostics sheet in Settings.
- **Rust Native Core (`liblibrecut_core.so`, 16 KB ELF page-aligned):**
  Non-destructive multi-track timeline DAG (1 Main Video + up to 2 Overlay/PiP + Text + Stickers + Audio), unlimited Undo/Redo with atomic temp-file autosave, keyframe curves (Linear, Ease In/Out, Cubic Bezier), `.cube` 3D LUT parser, 48 kHz float PCM mixer with 3-band EQ, Voice FX presets, spectral-flux Auto Beat Markers, and panic-safe `catch_unwind` JNI boundaries.
- **Full GPU Shader Parity (Vulkan SPIR-V & GLSL ES 300):**
  12 color adjustments + 16 bundled CC0 `.cube` film LUTs, 9 video effects (Glitch, RGB Split, Blur, VHS Retro, Shake, Zoom Pulse, B&W, Sepia, Edge Glow), 13 dual-input transitions, 4 feathered masks, 7 blend modes, Chroma Key + spill suppression, HDR HLG/PQ-to-SDR tone-mapping, and AI alpha matte compositing.
- **Offline AI (Zero Cloud, Zero Telemetry, Zero Watermarks):**
  - **Auto-Captions:** Native `whisper.cpp` (`v1.9.6`) + `ggml-tiny-q5_1.bin`
  - **Person Cutout:** `onnxruntime-android:1.32.0` + quantized MODNet portrait matting ONNX
- **Two Flavors:**
  - `full` (`<= 100 MB`, `arm64-v8a`): All offline AI models pre-bundled, **zero `INTERNET` permission**.
  - `lite` (`~15–20 MB`, `arm64-v8a`): On-demand user-triggered SHA-256-verified model downloads (`INTERNET` declared only in `app/src/lite/AndroidManifest.xml`).
- **Crash-Proof Hardware Media Pipeline:**
  SAF `ACTION_OPEN_DOCUMENT` zero-copy references with persistable URI ref-counting (`<= 512` cap) + Missing Media Relink, bounded 4-frame decode ring + 48 MB thumbnail LRU cache, Reverse clip cache pre-transcode with disk precheck, and Android `mediaProcessing` `ForegroundService` background MP4 export to `Movies/LibreCut`.

## License

GNU Lesser General Public License v3.0 only (`LGPL-3.0-only`). See [LICENSE](LICENSE).
