package org.libre.cut.engine

import android.view.Surface
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

object NativeEngine {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Volatile
    var isNativeLoaded: Boolean = false
        private set

    init {
        isNativeLoaded = try {
            System.loadLibrary("librecut_core")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    external fun nativeVersion(): String
    external fun nativeProbeAndSelectGpu(glesProbeJson: String, preferenceJson: String): String
    external fun nativeCreateProject(
        id: String,
        name: String,
        aspectJson: String,
        autosavePath: String,
        nowMs: Long,
    ): Long
    external fun nativeOpenProject(projectPath: String): Long
    external fun nativeDestroyProject(handle: Long): Boolean
    external fun nativeGetSnapshot(handle: Long): String
    external fun nativeApplyCommand(handle: Long, commandJson: String, nowMs: Long): String
    external fun nativeUndo(handle: Long, nowMs: Long): String
    external fun nativeRedo(handle: Long, nowMs: Long): String
    external fun nativeSaveAtomic(handle: Long, path: String): String
    external fun nativeEvaluateDrawPlan(handle: Long, timeUs: Long): String
    external fun nativeLoadLutCube(handle: Long, lutId: String, cubeText: String): String
    external fun nativePackLutStrip(handle: Long, lutId: String): ByteArray?
    external fun nativeDetectBeats(pcmMono: FloatArray, sampleRate: Int, sensitivity: Float): String
    external fun nativeComputeWaveform(pcmMono: FloatArray, buckets: Int): String
    external fun nativeRenderCpuFrame(
        handle: Long,
        timeUs: Long,
        outW: Int,
        outH: Int,
        primaryClipId: String?,
        primaryW: Int,
        primaryH: Int,
        primaryRgba: ByteArray?,
        matteW: Int,
        matteH: Int,
        matteAlpha: ByteArray?,
    ): ByteArray?
    external fun nativeVulkanAttachSurface(
        handle: Long,
        surface: Surface,
        width: Int,
        height: Int,
        compositeSpv: ByteArray?,
        transitionSpv: ByteArray?,
    ): String
    external fun nativeVulkanResize(handle: Long, width: Int, height: Int): String
    external fun nativeVulkanPresentRgba(handle: Long, width: Int, height: Int, rgba: ByteArray): String
    external fun nativeVulkanDestroySurface(handle: Long)

    inline fun <reified T> unwrap(rawJson: String): Result<T> {
        return try {
            val env = json.decodeFromString<FfiEnvelope<T>>(rawJson)
            if (env.ok && env.data != null) {
                Result.success(env.data)
            } else {
                Result.failure(IllegalStateException(env.error ?: "Unknown native error"))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun probeAndSelectGpu(gles: GlesProbeInfo, pref: BackendPreference): GpuSelectionResult {
        if (!isNativeLoaded) {
            return fallbackSelectOnJvm(gles, pref)
        }
        val glesJson = json.encodeToString(gles)
        val prefJson = json.encodeToString(pref)
        return unwrap<GpuSelectionResult>(nativeProbeAndSelectGpu(glesJson, prefJson))
            .getOrElse { fallbackSelectOnJvm(gles, pref) }
    }

    fun createProject(id: String, name: String, aspect: AspectRatio, autosavePath: String): Long {
        if (!isNativeLoaded) return 0L
        return nativeCreateProject(id, name, json.encodeToString(aspect), autosavePath, System.currentTimeMillis())
    }

    fun openProject(path: String): Long {
        if (!isNativeLoaded) return 0L
        return nativeOpenProject(path)
    }

    fun destroyProject(handle: Long) {
        if (isNativeLoaded && handle > 0L) {
            nativeDestroyProject(handle)
        }
    }

    fun getSnapshot(handle: Long): Result<EngineSnapshot> {
        if (!isNativeLoaded || handle <= 0L) return Result.failure(IllegalStateException("Engine not loaded"))
        return unwrap(nativeGetSnapshot(handle))
    }

    fun applyCommand(handle: Long, command: JsonObject): Result<EngineSnapshot> {
        if (!isNativeLoaded || handle <= 0L) return Result.failure(IllegalStateException("Engine not loaded"))
        return unwrap(nativeApplyCommand(handle, command.toString(), System.currentTimeMillis()))
    }

    fun undo(handle: Long): Result<EngineSnapshot> {
        if (!isNativeLoaded || handle <= 0L) return Result.failure(IllegalStateException("Engine not loaded"))
        return unwrap(nativeUndo(handle, System.currentTimeMillis()))
    }

    fun redo(handle: Long): Result<EngineSnapshot> {
        if (!isNativeLoaded || handle <= 0L) return Result.failure(IllegalStateException("Engine not loaded"))
        return unwrap(nativeRedo(handle, System.currentTimeMillis()))
    }

    fun evaluateDrawPlan(handle: Long, timeUs: Long): Result<GpuDrawPlan> {
        if (!isNativeLoaded || handle <= 0L) return Result.failure(IllegalStateException("Engine not loaded"))
        return unwrap(nativeEvaluateDrawPlan(handle, timeUs))
    }

    fun loadLutCube(handle: Long, lutId: String, cubeText: String): Result<Int> {
        if (!isNativeLoaded || handle <= 0L) return Result.failure(IllegalStateException("Engine not loaded"))
        return unwrap(nativeLoadLutCube(handle, lutId, cubeText))
    }

    fun detectBeats(pcmMono: FloatArray, sampleRate: Int, sensitivity: Float = 0.65f): List<Long> {
        if (!isNativeLoaded || pcmMono.isEmpty()) return emptyList()
        return unwrap<List<Long>>(nativeDetectBeats(pcmMono, sampleRate, sensitivity))
            .getOrDefault(emptyList())
    }

    fun computeWaveform(pcmMono: FloatArray, buckets: Int = 96): List<Float> {
        if (!isNativeLoaded || pcmMono.isEmpty()) return emptyList()
        return unwrap<List<Float>>(nativeComputeWaveform(pcmMono, buckets))
            .getOrDefault(emptyList())
    }

    /** Pure-JVM fallback scorer used only during host unit tests when `.so` isn't loaded. */
    internal fun fallbackSelectOnJvm(gles: GlesProbeInfo, pref: BackendPreference): GpuSelectionResult {
        val glesUsable = gles.available && gles.majorVersion >= 3 && gles.maxTextureSize >= 2048
        val chain = when (pref) {
            BackendPreference.FORCE_CPU -> listOf(GraphicsBackend.CPU_FALLBACK)
            else -> if (glesUsable) {
                listOf(GraphicsBackend.OPENGL_ES, GraphicsBackend.CPU_FALLBACK)
            } else {
                listOf(GraphicsBackend.CPU_FALLBACK)
            }
        }
        return GpuSelectionResult(
            selectedBackend = chain.first(),
            fallbackChain = chain,
            vulkanScore = -100,
            glesScore = if (glesUsable) 55 else -100,
            vulkanUsable = false,
            glesUsable = glesUsable,
            decisionReason = "Host JVM fallback: selected ${chain.first().displayName}",
            preferenceUsed = pref,
            gles = gles,
        )
    }

    // Typed command builders matching Rust EditCommand serde tags 1:1
    fun cmdAddClip(
        trackId: String,
        mediaKind: ClipMediaKind,
        sourceUri: String?,
        displayName: String,
        timelineStartUs: Long? = null,
        durationUs: Long,
        hdrTransfer: HdrTransferMode = HdrTransferMode.SDR,
        text: TextOverlaySpec? = null,
        stickerId: String? = null,
    ): JsonObject = buildJsonObject {
        put("type", "add_clip")
        put("track_id", trackId)
        put("media_kind", json.encodeToJsonElement(mediaKind))
        if (sourceUri != null) put("source_uri", sourceUri)
        put("display_name", displayName)
        if (timelineStartUs != null) put("timeline_start_us", timelineStartUs)
        put("duration_us", durationUs)
        put("hdr_transfer", json.encodeToJsonElement(hdrTransfer))
        if (text != null) put("text", json.encodeToJsonElement(text))
        if (stickerId != null) put("sticker_id", stickerId)
    }

    fun cmdSplitClip(clipId: String, splitTimeUs: Long): JsonObject = buildJsonObject {
        put("type", "split_clip")
        put("clip_id", clipId)
        put("split_time_us", splitTimeUs)
    }

    fun cmdTrimClip(
        clipId: String,
        newSourceInUs: Long,
        newSourceOutUs: Long,
        newTimelineStartUs: Long? = null,
    ): JsonObject = buildJsonObject {
        put("type", "trim_clip")
        put("clip_id", clipId)
        put("new_source_in_us", newSourceInUs)
        put("new_source_out_us", newSourceOutUs)
        if (newTimelineStartUs != null) put("new_timeline_start_us", newTimelineStartUs)
    }

    fun cmdMoveClip(clipId: String, newStartUs: Long, targetTrackId: String? = null): JsonObject =
        buildJsonObject {
            put("type", "move_clip")
            put("clip_id", clipId)
            put("new_timeline_start_us", newStartUs)
            if (targetTrackId != null) put("target_track_id", targetTrackId)
        }

    fun cmdDeleteClip(clipId: String): JsonObject = buildJsonObject {
        put("type", "delete_clip")
        put("clip_id", clipId)
    }

    fun cmdDuplicateClip(clipId: String): JsonObject = buildJsonObject {
        put("type", "duplicate_clip")
        put("clip_id", clipId)
    }

    fun cmdReorderMainClip(clipId: String, newIndex: Int): JsonObject = buildJsonObject {
        put("type", "reorder_main_clip")
        put("clip_id", clipId)
        put("new_index", newIndex)
    }

    fun cmdFreezeFrame(clipId: String, freezeAtUs: Long, durationUs: Long = 2_000_000L): JsonObject =
        buildJsonObject {
            put("type", "freeze_frame")
            put("clip_id", clipId)
            put("freeze_at_us", freezeAtUs)
            put("freeze_duration_us", durationUs)
        }

    fun cmdSetSpeed(clipId: String, speed: Float, curve: SpeedCurvePreset): JsonObject =
        buildJsonObject {
            put("type", "set_speed")
            put("clip_id", clipId)
            put("speed", speed)
            put("speed_curve", json.encodeToJsonElement(curve))
        }

    fun cmdSetReverse(clipId: String, reversed: Boolean, reversedCachePath: String?): JsonObject =
        buildJsonObject {
            put("type", "set_reverse")
            put("clip_id", clipId)
            put("reversed", reversed)
            if (reversedCachePath != null) put("reversed_cache_path", reversedCachePath)
        }

    fun cmdSetTransform(clipId: String, transform: TransformParams): JsonObject = buildJsonObject {
        put("type", "set_transform")
        put("clip_id", clipId)
        put("transform", json.encodeToJsonElement(transform))
    }

    fun cmdUpsertKeyframe(clipId: String, keyframe: Keyframe): JsonObject = buildJsonObject {
        put("type", "upsert_keyframe")
        put("clip_id", clipId)
        put("keyframe", json.encodeToJsonElement(keyframe))
    }

    fun cmdRemoveKeyframe(clipId: String, timeUs: Long): JsonObject = buildJsonObject {
        put("type", "remove_keyframe")
        put("clip_id", clipId)
        put("time_us", timeUs)
    }

    fun cmdSetColor(clipId: String, color: ColorAdjust): JsonObject = buildJsonObject {
        put("type", "set_color")
        put("clip_id", clipId)
        put("color", json.encodeToJsonElement(color))
    }

    fun cmdSetEffects(clipId: String, effects: List<VideoEffect>): JsonObject = buildJsonObject {
        put("type", "set_effects")
        put("clip_id", clipId)
        put("effects", json.encodeToJsonElement(effects))
    }

    fun cmdSetTransitionIn(clipId: String, transition: TransitionSpec?): JsonObject = buildJsonObject {
        put("type", "set_transition_in")
        put("clip_id", clipId)
        if (transition != null) put("transition", json.encodeToJsonElement(transition))
    }

    fun cmdSetCompositing(
        clipId: String,
        blendMode: BlendMode,
        chromaKey: ChromaKeySpec?,
        mask: MaskSpec?,
        aiCutoutEnabled: Boolean,
        aiCutoutFeather: Float,
    ): JsonObject = buildJsonObject {
        put("type", "set_compositing")
        put("clip_id", clipId)
        put("blend_mode", json.encodeToJsonElement(blendMode))
        if (chromaKey != null) put("chroma_key", json.encodeToJsonElement(chromaKey))
        if (mask != null) put("mask", json.encodeToJsonElement(mask))
        put("ai_cutout_enabled", aiCutoutEnabled)
        put("ai_cutout_feather", aiCutoutFeather)
    }

    fun cmdSetText(clipId: String, text: TextOverlaySpec): JsonObject = buildJsonObject {
        put("type", "set_text")
        put("clip_id", clipId)
        put("text", json.encodeToJsonElement(text))
    }

    fun cmdSetAudio(clipId: String, audio: AudioSettings): JsonObject = buildJsonObject {
        put("type", "set_audio")
        put("clip_id", clipId)
        put("audio", json.encodeToJsonElement(audio))
    }

    fun cmdSetProjectMeta(
        name: String? = null,
        aspectRatio: AspectRatio? = null,
        fps: Int? = null,
        backgroundColorArgb: Long? = null,
        backgroundBlur: Float? = null,
        rippleEnabled: Boolean? = null,
    ): JsonObject = buildJsonObject {
        put("type", "set_project_meta")
        if (name != null) put("name", name)
        if (aspectRatio != null) put("aspect_ratio", json.encodeToJsonElement(aspectRatio))
        if (fps != null) put("fps", fps)
        if (backgroundColorArgb != null) put("background_color_argb", backgroundColorArgb)
        if (backgroundBlur != null) put("background_blur", backgroundBlur)
        if (rippleEnabled != null) put("ripple_enabled", rippleEnabled)
    }

    fun cmdMarkMissingMedia(clipId: String, missing: Boolean): JsonObject = buildJsonObject {
        put("type", "mark_missing_media")
        put("clip_id", clipId)
        put("missing", missing)
    }

    fun cmdRelinkClip(clipId: String, newUri: String, newName: String?): JsonObject = buildJsonObject {
        put("type", "relink_clip")
        put("clip_id", clipId)
        put("new_source_uri", newUri)
        if (newName != null) put("new_display_name", newName)
    }

    fun cmdSetBeatMarkers(markersUs: List<Long>): JsonObject = buildJsonObject {
        put("type", "set_beat_markers")
        put("markers_us", json.encodeToJsonElement(markersUs))
    }

    fun cmdReplaceCaptions(captions: List<CaptionSegment>): JsonObject = buildJsonObject {
        put("type", "replace_captions")
        put("captions", json.encodeToJsonElement(captions))
    }
}
