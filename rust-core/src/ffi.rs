use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;
use std::sync::{Mutex, OnceLock};

use jni::objects::{JByteArray, JFloatArray, JObject, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use serde::Serialize;

use crate::audio_dsp::{compute_waveform_peaks, detect_beat_markers};
use crate::commands::{CommandEngine, EditCommand};
use crate::lut::Lut3D;
use crate::renderer::cpu_fallback::{render_frame_cpu, CpuSourceFrame};
use crate::renderer::gles::build_gpu_draw_plan;
use crate::renderer::probe::{
    select_best_backend, BackendPreference, GlesProbeInfo, GpuSelectionResult,
};
use crate::renderer::vulkan::{probe_vulkan_driver, VulkanSurfaceSession};
use crate::timeline::{AspectRatio, Project};

/// Generation-indexed HandleTable preventing stale/use-after-free native handles across JNI.
pub struct HandleTable<T> {
    slots: Vec<Slot<T>>,
}

struct Slot<T> {
    generation: u32,
    value: Option<T>,
}

impl<T> HandleTable<T> {
    pub fn new() -> Self {
        Self { slots: Vec::new() }
    }

    pub fn insert(&mut self, val: T) -> i64 {
        for (idx, slot) in self.slots.iter_mut().enumerate() {
            if slot.value.is_none() {
                slot.generation = slot.generation.wrapping_add(1).max(1);
                slot.value = Some(val);
                return pack_handle(idx as u32, slot.generation);
            }
        }
        let idx = self.slots.len() as u32;
        self.slots.push(Slot {
            generation: 1,
            value: Some(val),
        });
        pack_handle(idx, 1)
    }

    pub fn get(&self, handle: i64) -> Result<&T, String> {
        let (idx, gen) = unpack_handle(handle)?;
        let slot = self
            .slots
            .get(idx as usize)
            .ok_or_else(|| format!("Handle index out of range: {handle}"))?;
        if slot.generation != gen {
            return Err(format!("Stale handle generation: {handle}"));
        }
        slot.value
            .as_ref()
            .ok_or_else(|| format!("Handle already destroyed: {handle}"))
    }

    pub fn get_mut(&mut self, handle: i64) -> Result<&mut T, String> {
        let (idx, gen) = unpack_handle(handle)?;
        let slot = self
            .slots
            .get_mut(idx as usize)
            .ok_or_else(|| format!("Handle index out of range: {handle}"))?;
        if slot.generation != gen {
            return Err(format!("Stale handle generation: {handle}"));
        }
        slot.value
            .as_mut()
            .ok_or_else(|| format!("Handle already destroyed: {handle}"))
    }

    pub fn remove(&mut self, handle: i64) -> Result<T, String> {
        let (idx, gen) = unpack_handle(handle)?;
        let slot = self
            .slots
            .get_mut(idx as usize)
            .ok_or_else(|| format!("Handle index out of range: {handle}"))?;
        if slot.generation != gen {
            return Err(format!("Stale handle generation: {handle}"));
        }
        slot.value
            .take()
            .ok_or_else(|| format!("Handle already destroyed: {handle}"))
    }
}

fn pack_handle(index: u32, generation: u32) -> i64 {
    (((generation as u64) << 32) | (index as u64)) as i64
}

fn unpack_handle(handle: i64) -> Result<(u32, u32), String> {
    if handle <= 0 {
        return Err(format!("Invalid null/negative handle: {handle}"));
    }
    let raw = handle as u64;
    let index = (raw & 0xFFFF_FFFF) as u32;
    let gen = (raw >> 32) as u32;
    if gen == 0 {
        return Err(format!("Invalid zero generation handle: {handle}"));
    }
    Ok((index, gen))
}

struct EngineContext {
    engine: CommandEngine,
    luts: HashMap<String, Lut3D>,
    vulkan_session: VulkanSurfaceSession,
}

static TABLE: OnceLock<Mutex<HandleTable<EngineContext>>> = OnceLock::new();

fn global_table() -> &'static Mutex<HandleTable<EngineContext>> {
    TABLE.get_or_init(|| Mutex::new(HandleTable::new()))
}

#[derive(Serialize)]
struct FfiEnvelope<T: Serialize> {
    ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    data: Option<T>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<String>,
}

fn ok_json<T: Serialize>(data: T) -> String {
    serde_json::to_string(&FfiEnvelope {
        ok: true,
        data: Some(data),
        error: None,
    })
    .unwrap_or_else(|e| err_json(&format!("Serialize error: {e}")))
}

fn err_json(msg: &str) -> String {
    serde_json::to_string(&FfiEnvelope::<()> {
        ok: false,
        data: None,
        error: Some(msg.to_string()),
    })
    .unwrap_or_else(|_| "{\"ok\":false,\"error\":\"json_encode_failure\"}".to_string())
}

fn guard_jni_string<F>(env: &mut JNIEnv, f: F) -> jstring
where
    F: FnOnce(&mut JNIEnv) -> Result<String, String>,
{
    let result = catch_unwind(AssertUnwindSafe(|| f(env)));
    let payload = match result {
        Ok(Ok(json)) => json,
        Ok(Err(err)) => err_json(&err),
        Err(_) => err_json("Rust panic caught safely at JNI boundary"),
    };
    env.new_string(payload)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn read_jstring(env: &mut JNIEnv, s: JString) -> Result<String, String> {
    if s.is_null() {
        return Err("Null JNI string argument".to_string());
    }
    env.get_string(&s)
        .map(|js| js.into())
        .map_err(|e| format!("Invalid UTF-8 JNI string: {e}"))
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeVersion(
    mut env: JNIEnv,
    _this: JObject,
) -> jstring {
    guard_jni_string(&mut env, |_| Ok(ok_json(crate::ENGINE_VERSION)))
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeProbeAndSelectGpu(
    mut env: JNIEnv,
    _this: JObject,
    gles_probe_json: JString,
    preference_json: JString,
) -> jstring {
    guard_jni_string(&mut env, |env| {
        let gles_raw = read_jstring(env, gles_probe_json)?;
        let pref_raw = read_jstring(env, preference_json)?;
        let gles: GlesProbeInfo =
            serde_json::from_str(&gles_raw).map_err(|e| format!("Bad GLES probe JSON: {e}"))?;
        let pref: BackendPreference = serde_json::from_str(&pref_raw).unwrap_or_default();
        let vulkan = probe_vulkan_driver();
        let selection: GpuSelectionResult = select_best_backend(&vulkan, &gles, pref);
        Ok(ok_json(selection))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeCreateProject(
    mut env: JNIEnv,
    _this: JObject,
    id: JString,
    name: JString,
    aspect_json: JString,
    autosave_path: JString,
    now_ms: jlong,
) -> jlong {
    let res = catch_unwind(AssertUnwindSafe(|| -> Result<jlong, String> {
        let id_s = read_jstring(&mut env, id)?;
        let name_s = read_jstring(&mut env, name)?;
        let aspect_s = read_jstring(&mut env, aspect_json)?;
        let aspect: AspectRatio =
            serde_json::from_str(&aspect_s).unwrap_or(AspectRatio::Portrait9x16);
        let save_opt = if autosave_path.is_null() {
            None
        } else {
            let p = read_jstring(&mut env, autosave_path)?;
            if p.is_empty() { None } else { Some(p) }
        };
        let project = Project::new(id_s, name_s, aspect, now_ms);
        let engine = CommandEngine::new(project, save_opt);
        let ctx = EngineContext {
            engine,
            luts: HashMap::new(),
            vulkan_session: VulkanSurfaceSession::new(),
        };
        let mut table = global_table()
            .lock()
            .map_err(|_| "Handle table lock poisoned".to_string())?;
        Ok(table.insert(ctx))
    }));
    match res {
        Ok(Ok(handle)) => handle,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeOpenProject(
    mut env: JNIEnv,
    _this: JObject,
    project_path: JString,
) -> jlong {
    let res = catch_unwind(AssertUnwindSafe(|| -> Result<jlong, String> {
        let path_s = read_jstring(&mut env, project_path)?;
        let project = CommandEngine::load(Path::new(&path_s))?;
        let engine = CommandEngine::new(project, Some(path_s));
        let ctx = EngineContext {
            engine,
            luts: HashMap::new(),
            vulkan_session: VulkanSurfaceSession::new(),
        };
        let mut table = global_table()
            .lock()
            .map_err(|_| "Handle table lock poisoned".to_string())?;
        Ok(table.insert(ctx))
    }));
    match res {
        Ok(Ok(handle)) => handle,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeDestroyProject(
    _env: JNIEnv,
    _this: JObject,
    handle: jlong,
) -> jboolean {
    let res = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut table) = global_table().lock() {
            if let Ok(ctx) = table.remove(handle) {
                ctx.vulkan_session.destroy_surface();
                return true;
            }
        }
        false
    }));
    if matches!(res, Ok(true)) { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeGetSnapshot(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
) -> jstring {
    guard_jni_string(&mut env, |_| {
        let table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
        let ctx = table.get(handle)?;
        Ok(ok_json(ctx.engine.snapshot()))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeApplyCommand(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    command_json: JString,
    now_ms: jlong,
) -> jstring {
    guard_jni_string(&mut env, |env| {
        let raw = read_jstring(env, command_json)?;
        let cmd: EditCommand =
            serde_json::from_str(&raw).map_err(|e| format!("Invalid EditCommand JSON: {e}"))?;
        let mut table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
        let ctx = table.get_mut(handle)?;
        let snap = ctx.engine.apply(cmd, now_ms)?;
        Ok(ok_json(snap))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeUndo(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    now_ms: jlong,
) -> jstring {
    guard_jni_string(&mut env, |_| {
        let mut table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
        let ctx = table.get_mut(handle)?;
        let snap = ctx.engine.undo(now_ms)?;
        Ok(ok_json(snap))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeRedo(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    now_ms: jlong,
) -> jstring {
    guard_jni_string(&mut env, |_| {
        let mut table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
        let ctx = table.get_mut(handle)?;
        let snap = ctx.engine.redo(now_ms)?;
        Ok(ok_json(snap))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeSaveAtomic(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    path: JString,
) -> jstring {
    guard_jni_string(&mut env, |env| {
        let path_s = read_jstring(env, path)?;
        let table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
        let ctx = table.get(handle)?;
        ctx.engine.save_atomic(Path::new(&path_s))?;
        Ok(ok_json(true))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeEvaluateDrawPlan(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    time_us: jlong,
) -> jstring {
    guard_jni_string(&mut env, |_| {
        let table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
        let ctx = table.get(handle)?;
        let eval = ctx.engine.project().evaluate_frame(time_us);
        let draw_plan = build_gpu_draw_plan(&eval, &ctx.luts);
        Ok(ok_json(draw_plan))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeLoadLutCube(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    lut_id: JString,
    cube_text: JString,
) -> jstring {
    guard_jni_string(&mut env, |env| {
        let id = read_jstring(env, lut_id)?;
        let text = read_jstring(env, cube_text)?;
        let lut = Lut3D::parse_cube(&text)?;
        let size = lut.size;
        let mut table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
        let ctx = table.get_mut(handle)?;
        ctx.luts.insert(id, lut);
        Ok(ok_json(size))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativePackLutStrip(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    lut_id: JString,
) -> jni::sys::jbyteArray {
    let res = catch_unwind(AssertUnwindSafe(|| -> Result<Vec<u8>, String> {
        let id = read_jstring(&mut env, lut_id)?;
        let table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
        let ctx = table.get(handle)?;
        let lut = ctx
            .luts
            .get(&id)
            .ok_or_else(|| format!("LUT not loaded: {id}"))?;
        let (_w, _h, bytes) = lut.pack_rgba8_strip();
        Ok(bytes)
    }));
    match res {
        Ok(Ok(bytes)) => env
            .byte_array_from_slice(&bytes)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        _ => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeDetectBeats(
    mut env: JNIEnv,
    _this: JObject,
    pcm_mono: JFloatArray,
    sample_rate: jint,
    sensitivity: jni::sys::jfloat,
) -> jstring {
    guard_jni_string(&mut env, |env| {
        if pcm_mono.is_null() {
            return Err("Null PCM array".to_string());
        }
        let len = env
            .get_array_length(&pcm_mono)
            .map_err(|e| format!("PCM length error: {e}"))? as usize;
        let mut buf = vec![0.0f32; len];
        env.get_float_array_region(&pcm_mono, 0, &mut buf)
            .map_err(|e| format!("PCM copy error: {e}"))?;
        let beats = detect_beat_markers(&buf, sample_rate.max(8000) as u32, sensitivity);
        Ok(ok_json(beats))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeComputeWaveform(
    mut env: JNIEnv,
    _this: JObject,
    pcm_mono: JFloatArray,
    buckets: jint,
) -> jstring {
    guard_jni_string(&mut env, |env| {
        if pcm_mono.is_null() {
            return Err("Null PCM array".to_string());
        }
        let len = env
            .get_array_length(&pcm_mono)
            .map_err(|e| format!("PCM length error: {e}"))? as usize;
        let mut buf = vec![0.0f32; len];
        env.get_float_array_region(&pcm_mono, 0, &mut buf)
            .map_err(|e| format!("PCM copy error: {e}"))?;
        let peaks = compute_waveform_peaks(&buf, buckets.clamp(8, 2048) as usize);
        Ok(ok_json(peaks))
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeRenderCpuFrame(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    time_us: jlong,
    out_w: jint,
    out_h: jint,
    primary_clip_id: JString,
    primary_w: jint,
    primary_h: jint,
    primary_rgba: JByteArray,
    matte_w: jint,
    matte_h: jint,
    matte_alpha: JByteArray,
) -> jni::sys::jbyteArray {
    let res = catch_unwind(AssertUnwindSafe(|| -> Result<Vec<u8>, String> {
        let table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
        let ctx = table.get(handle)?;
        let plan = ctx.engine.project().evaluate_frame(time_us);

        let src_bytes = if !primary_rgba.is_null() {
            Some(
                env.convert_byte_array(&primary_rgba)
                    .map_err(|e| format!("RGBA array copy: {e}"))?,
            )
        } else {
            None
        };
        let matte_bytes = if !matte_alpha.is_null() {
            Some(
                env.convert_byte_array(&matte_alpha)
                    .map_err(|e| format!("Matte array copy: {e}"))?,
            )
        } else {
            None
        };
        let clip_id_opt = if !primary_clip_id.is_null() {
            Some(read_jstring(&mut env, primary_clip_id)?)
        } else {
            None
        };

        let mut sources = HashMap::new();
        if let (Some(cid), Some(ref rgba)) = (clip_id_opt, &src_bytes) {
            sources.insert(
                cid,
                CpuSourceFrame {
                    width: primary_w.max(1) as u32,
                    height: primary_h.max(1) as u32,
                    rgba: rgba.as_slice(),
                    matte_width: matte_w.max(0) as u32,
                    matte_height: matte_h.max(0) as u32,
                    matte_alpha: matte_bytes.as_deref(),
                },
            );
        }

        Ok(render_frame_cpu(
            &plan,
            &sources,
            &ctx.luts,
            out_w.max(1) as u32,
            out_h.max(1) as u32,
        ))
    }));

    match res {
        Ok(Ok(bytes)) => env
            .byte_array_from_slice(&bytes)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        _ => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeVulkanAttachSurface(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    surface: JObject,
    width: jint,
    height: jint,
    composite_spv: JByteArray,
    transition_spv: JByteArray,
) -> jstring {
    guard_jni_string(&mut env, |env| {
        #[cfg(target_os = "android")]
        {
            let comp = if !composite_spv.is_null() {
                env.convert_byte_array(&composite_spv).ok()
            } else {
                None
            };
            let trans = if !transition_spv.is_null() {
                env.convert_byte_array(&transition_spv).ok()
            } else {
                None
            };
            let table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
            let ctx = table.get(handle)?;
            let raw_env = env.get_raw() as *mut std::ffi::c_void;
            let raw_surf = surface.as_raw() as *mut std::ffi::c_void;
            let dev_name = ctx.vulkan_session.attach_surface(
                raw_env,
                raw_surf,
                width.max(0) as u32,
                height.max(0) as u32,
                comp.as_deref(),
                trans.as_deref(),
            )?;
            Ok(ok_json(dev_name))
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = (env, handle, surface, width, height, composite_spv, transition_spv);
            Err("Vulkan Android surface only available on Android targets".to_string())
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeVulkanResize(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    width: jint,
    height: jint,
) -> jstring {
    guard_jni_string(&mut env, |_| {
        #[cfg(target_os = "android")]
        {
            let table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
            let ctx = table.get(handle)?;
            let ok = ctx
                .vulkan_session
                .resize(width.max(0) as u32, height.max(0) as u32)?;
            Ok(ok_json(ok))
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = (handle, width, height);
            Ok(ok_json(false))
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeVulkanPresentRgba(
    mut env: JNIEnv,
    _this: JObject,
    handle: jlong,
    width: jint,
    height: jint,
    rgba: JByteArray,
) -> jstring {
    guard_jni_string(&mut env, |env| {
        #[cfg(target_os = "android")]
        {
            if rgba.is_null() {
                return Err("Null RGBA buffer".to_string());
            }
            let bytes = env
                .convert_byte_array(&rgba)
                .map_err(|e| format!("RGBA array copy: {e}"))?;
            let table = global_table().lock().map_err(|_| "Lock poisoned".to_string())?;
            let ctx = table.get(handle)?;
            let presented = ctx.vulkan_session.present_rgba(
                width.max(0) as u32,
                height.max(0) as u32,
                &bytes,
            )?;
            Ok(ok_json(presented))
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = (env, handle, width, height, rgba);
            Ok(ok_json(false))
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_org_libre_cut_engine_NativeEngine_nativeVulkanDestroySurface(
    _env: JNIEnv,
    _this: JObject,
    handle: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(table) = global_table().lock() {
            if let Ok(ctx) = table.get(handle) {
                ctx.vulkan_session.destroy_surface();
            }
        }
    }));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn handle_table_rejects_null_and_stale_generation() {
        let mut t: HandleTable<u32> = HandleTable::new();
        assert!(t.get(0).is_err());
        assert!(t.get(-42).is_err());

        let h1 = t.insert(10);
        assert_eq!(*t.get(h1).unwrap(), 10);
        assert_eq!(t.remove(h1).unwrap(), 10);
        assert!(t.get(h1).is_err());

        let h2 = t.insert(20);
        assert_ne!(h1, h2);
        // Old handle fails generation check even though slot 0 was reused!
        assert!(t.get(h1).is_err());
        assert_eq!(*t.get(h2).unwrap(), 20);
    }

    #[test]
    fn malformed_json_returns_structured_error_envelope() {
        let parsed: Result<EditCommand, _> = serde_json::from_str("{not valid json");
        assert!(parsed.is_err());
        let env = err_json("bad json");
        assert!(env.contains("\"ok\":false"));
        assert!(env.contains("bad json"));
    }
}
