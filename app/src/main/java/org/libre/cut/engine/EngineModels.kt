package org.libre.cut.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class FfiEnvelope<T>(
    val ok: Boolean,
    val data: T? = null,
    val error: String? = null,
)

@Serializable
enum class GraphicsBackend {
    @SerialName("vulkan") VULKAN,
    @SerialName("open_gl_es") OPENGL_ES,
    @SerialName("cpu_fallback") CPU_FALLBACK;

    val displayName: String
        get() = when (this) {
            VULKAN -> "Vulkan 1.1"
            OPENGL_ES -> "OpenGL ES 3"
            CPU_FALLBACK -> "CPU Software"
        }
}

@Serializable
enum class BackendPreference {
    @SerialName("auto") AUTO,
    @SerialName("force_vulkan") FORCE_VULKAN,
    @SerialName("force_open_gl_es") FORCE_OPENGL_ES,
    @SerialName("force_cpu") FORCE_CPU;

    val label: String
        get() = when (this) {
            AUTO -> "Auto (Best Driver)"
            FORCE_VULKAN -> "Force Vulkan"
            FORCE_OPENGL_ES -> "Force OpenGL ES"
            FORCE_CPU -> "Force CPU"
        }
}

@Serializable
enum class VulkanDeviceKind {
    @SerialName("discrete_gpu") DISCRETE_GPU,
    @SerialName("integrated_gpu") INTEGRATED_GPU,
    @SerialName("virtual_gpu") VIRTUAL_GPU,
    @SerialName("cpu") CPU,
    @SerialName("other") OTHER,
}

@Serializable
data class VulkanProbeInfo(
    val available: Boolean = false,
    @SerialName("api_major") val apiMajor: Int = 0,
    @SerialName("api_minor") val apiMinor: Int = 0,
    @SerialName("api_patch") val apiPatch: Int = 0,
    @SerialName("driver_version") val driverVersion: Long = 0,
    @SerialName("vendor_id") val vendorId: Long = 0,
    @SerialName("device_id") val deviceId: Long = 0,
    @SerialName("device_name") val deviceName: String = "",
    @SerialName("device_kind") val deviceKind: VulkanDeviceKind = VulkanDeviceKind.OTHER,
    @SerialName("has_graphics_queue") val hasGraphicsQueue: Boolean = false,
    @SerialName("has_compute_queue") val hasComputeQueue: Boolean = false,
    @SerialName("has_swapchain_ext") val hasSwapchainExt: Boolean = false,
    @SerialName("has_android_surface_ext") val hasAndroidSurfaceExt: Boolean = false,
    @SerialName("max_image_dimension_2d") val maxImageDimension2d: Int = 0,
    @SerialName("is_software_renderer") val isSoftwareRenderer: Boolean = false,
    val error: String? = null,
)

@Serializable
data class GlesProbeInfo(
    val available: Boolean = false,
    @SerialName("major_version") val majorVersion: Int = 0,
    @SerialName("minor_version") val minorVersion: Int = 0,
    val vendor: String = "",
    val renderer: String = "",
    @SerialName("version_string") val versionString: String = "",
    @SerialName("max_texture_size") val maxTextureSize: Int = 0,
    @SerialName("has_compute_shaders") val hasComputeShaders: Boolean = false,
    @SerialName("has_external_oes") val hasExternalOes: Boolean = false,
    @SerialName("is_software_renderer") val isSoftwareRenderer: Boolean = false,
    val error: String? = null,
)

@Serializable
data class GpuSelectionResult(
    @SerialName("selected_backend") val selectedBackend: GraphicsBackend,
    @SerialName("fallback_chain") val fallbackChain: List<GraphicsBackend>,
    @SerialName("vulkan_score") val vulkanScore: Int,
    @SerialName("gles_score") val glesScore: Int,
    @SerialName("vulkan_usable") val vulkanUsable: Boolean,
    @SerialName("gles_usable") val glesUsable: Boolean,
    @SerialName("decision_reason") val decisionReason: String,
    @SerialName("driver_warnings") val driverWarnings: List<String> = emptyList(),
    @SerialName("preference_used") val preferenceUsed: BackendPreference = BackendPreference.AUTO,
    val vulkan: VulkanProbeInfo = VulkanProbeInfo(),
    val gles: GlesProbeInfo = GlesProbeInfo(),
)

@Serializable
enum class AspectRatio(val label: String, val ratio: Float) {
    @SerialName("portrait9x16") PORTRAIT_9X16("9:16", 9f / 16f),
    @SerialName("landscape16x9") LANDSCAPE_16X9("16:9", 16f / 9f),
    @SerialName("square1x1") SQUARE_1X1("1:1", 1f),
    @SerialName("social4x5") SOCIAL_4X5("4:5", 4f / 5f),
    @SerialName("cinema21x9") CINEMA_21X9("21:9", 21f / 9f),
}

@Serializable
enum class TrackKind {
    @SerialName("main_video") MAIN_VIDEO,
    @SerialName("overlay_video") OVERLAY_VIDEO,
    @SerialName("text") TEXT,
    @SerialName("sticker") STICKER,
    @SerialName("audio") AUDIO,
}

@Serializable
enum class ClipMediaKind {
    @SerialName("video") VIDEO,
    @SerialName("photo") PHOTO,
    @SerialName("audio") AUDIO,
    @SerialName("text") TEXT,
    @SerialName("sticker") STICKER,
    @SerialName("freeze_frame") FREEZE_FRAME,
}

@Serializable
enum class FitMode {
    @SerialName("fit") FIT,
    @SerialName("fill") FILL,
    @SerialName("crop") CROP,
}

@Serializable
enum class SpeedCurvePreset(val label: String) {
    @SerialName("none") NONE("Constant"),
    @SerialName("montage") MONTAGE("Montage"),
    @SerialName("hero") HERO("Hero"),
    @SerialName("bullet") BULLET("Bullet"),
    @SerialName("jump_cut") JUMP_CUT("Jump Cut"),
    @SerialName("flash_in") FLASH_IN("Flash In"),
    @SerialName("flash_out") FLASH_OUT("Flash Out"),
}

@Serializable
enum class EasingKind(val label: String) {
    @SerialName("linear") LINEAR("Linear"),
    @SerialName("ease_in") EASE_IN("Ease In"),
    @SerialName("ease_out") EASE_OUT("Ease Out"),
    @SerialName("ease_in_out") EASE_IN_OUT("Ease In-Out"),
    @SerialName("cubic_bezier") CUBIC_BEZIER("Bezier"),
}

@Serializable
enum class BlendMode(val label: String) {
    @SerialName("normal") NORMAL("Normal"),
    @SerialName("screen") SCREEN("Screen"),
    @SerialName("multiply") MULTIPLY("Multiply"),
    @SerialName("overlay") OVERLAY("Overlay"),
    @SerialName("add") ADD("Add"),
    @SerialName("darken") DARKEN("Darken"),
    @SerialName("lighten") LIGHTEN("Lighten"),
}

@Serializable
enum class VideoEffectKind(val label: String) {
    @SerialName("glitch") GLITCH("Glitch"),
    @SerialName("rgb_split") RGB_SPLIT("RGB Split"),
    @SerialName("blur") BLUR("Blur"),
    @SerialName("vhs_retro") VHS_RETRO("VHS Retro"),
    @SerialName("shake") SHAKE("Shake"),
    @SerialName("zoom_pulse") ZOOM_PULSE("Zoom Pulse"),
    @SerialName("black_and_white") BLACK_AND_WHITE("B&W"),
    @SerialName("sepia") SEPIA("Sepia"),
    @SerialName("edge_glow") EDGE_GLOW("Edge Glow"),
}

@Serializable
enum class TransitionKind(val label: String) {
    @SerialName("cross_dissolve") CROSS_DISSOLVE("Dissolve"),
    @SerialName("dip_to_black") DIP_TO_BLACK("Dip Black"),
    @SerialName("dip_to_white") DIP_TO_WHITE("Dip White"),
    @SerialName("slide_left") SLIDE_LEFT("Slide L"),
    @SerialName("slide_right") SLIDE_RIGHT("Slide R"),
    @SerialName("slide_up") SLIDE_UP("Slide Up"),
    @SerialName("slide_down") SLIDE_DOWN("Slide Down"),
    @SerialName("zoom_in") ZOOM_IN("Zoom In"),
    @SerialName("zoom_out") ZOOM_OUT("Zoom Out"),
    @SerialName("whip_blur") WHIP_BLUR("Whip Blur"),
    @SerialName("glitch_cut") GLITCH_CUT("Glitch Cut"),
    @SerialName("wipe") WIPE("Wipe"),
    @SerialName("spin") SPIN("Spin"),
}

@Serializable
enum class MaskKind(val label: String) {
    @SerialName("none") NONE("Off"),
    @SerialName("split") SPLIT("Split"),
    @SerialName("circle") CIRCLE("Circle"),
    @SerialName("rectangle") RECTANGLE("Rectangle"),
    @SerialName("mirror") MIRROR("Mirror"),
}

@Serializable
enum class TextAnimationKind(val label: String) {
    @SerialName("none") NONE("None"),
    @SerialName("fade") FADE("Fade"),
    @SerialName("pop") POP("Pop"),
    @SerialName("slide_up") SLIDE_UP("Slide"),
    @SerialName("typewriter") TYPEWRITER("Typewriter"),
    @SerialName("bounce") BOUNCE("Bounce"),
}

@Serializable
enum class VoicePreset(val label: String) {
    @SerialName("normal") NORMAL("Normal"),
    @SerialName("deep") DEEP("Deep"),
    @SerialName("chipmunk") CHIPMUNK("Chipmunk"),
    @SerialName("echo") ECHO("Echo"),
    @SerialName("lo_fi") LO_FI("Lo-Fi"),
}

@Serializable
enum class HdrTransferMode {
    @SerialName("sdr") SDR,
    @SerialName("hlg") HLG,
    @SerialName("pq") PQ,
}

@Serializable
data class TransformParams(
    val x: Float = 0f,
    val y: Float = 0f,
    @SerialName("scale_x") val scaleX: Float = 1f,
    @SerialName("scale_y") val scaleY: Float = 1f,
    @SerialName("rotation_deg") val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
    @SerialName("flip_h") val flipH: Boolean = false,
    @SerialName("flip_v") val flipV: Boolean = false,
    @SerialName("fit_mode") val fitMode: FitMode = FitMode.FIT,
    @SerialName("crop_left") val cropLeft: Float = 0f,
    @SerialName("crop_top") val cropTop: Float = 0f,
    @SerialName("crop_right") val cropRight: Float = 1f,
    @SerialName("crop_bottom") val cropBottom: Float = 1f,
)

@Serializable
data class Keyframe(
    @SerialName("time_us") val timeUs: Long,
    val x: Float,
    val y: Float,
    @SerialName("scale_x") val scaleX: Float,
    @SerialName("scale_y") val scaleY: Float,
    @SerialName("rotation_deg") val rotationDeg: Float,
    val opacity: Float,
    val easing: EasingKind = EasingKind.EASE_IN_OUT,
    @SerialName("bezier_p1") val bezierP1: List<Float> = listOf(0.25f, 0.1f),
    @SerialName("bezier_p2") val bezierP2: List<Float> = listOf(0.25f, 1.0f),
)

@Serializable
data class ColorAdjust(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val exposure: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val sharpen: Float = 0f,
    val vignette: Float = 0f,
    val fade: Float = 0f,
    val grain: Float = 0f,
    @SerialName("lut_id") val lutId: String? = null,
    @SerialName("lut_intensity") val lutIntensity: Float = 0.85f,
)

@Serializable
data class VideoEffect(
    val kind: VideoEffectKind,
    val intensity: Float = 0.7f,
    val speed: Float = 1.0f,
)

@Serializable
data class TransitionSpec(
    val kind: TransitionKind,
    @SerialName("duration_us") val durationUs: Long = 500_000L,
)

@Serializable
data class ChromaKeySpec(
    val enabled: Boolean = false,
    @SerialName("key_r") val keyR: Float = 0f,
    @SerialName("key_g") val keyG: Float = 0.85f,
    @SerialName("key_b") val keyB: Float = 0.15f,
    val similarity: Float = 0.32f,
    val smoothness: Float = 0.12f,
    @SerialName("spill_suppression") val spillSuppression: Float = 0.45f,
)

@Serializable
data class MaskSpec(
    val kind: MaskKind = MaskKind.NONE,
    @SerialName("center_x") val centerX: Float = 0.5f,
    @SerialName("center_y") val centerY: Float = 0.5f,
    val width: Float = 0.6f,
    val height: Float = 0.6f,
    @SerialName("rotation_deg") val rotationDeg: Float = 0f,
    val feather: Float = 0.05f,
    val invert: Boolean = false,
)

@Serializable
data class TextOverlaySpec(
    val content: String = "LibreCut",
    @SerialName("font_id") val fontId: String = "sans-bold",
    @SerialName("font_size_sp") val fontSizeSp: Float = 36f,
    @SerialName("color_argb") val colorArgb: Long = 0xFFFFFFFFL,
    @SerialName("stroke_color_argb") val strokeColorArgb: Long = 0xFF000000L,
    @SerialName("stroke_width") val strokeWidth: Float = 3f,
    @SerialName("shadow_enabled") val shadowEnabled: Boolean = true,
    @SerialName("bg_color_argb") val bgColorArgb: Long = 0x00000000L,
    @SerialName("bg_radius") val bgRadius: Float = 12f,
    @SerialName("letter_spacing") val letterSpacing: Float = 0f,
    @SerialName("line_spacing") val lineSpacing: Float = 1.15f,
    val animation: TextAnimationKind = TextAnimationKind.POP,
    @SerialName("is_caption") val isCaption: Boolean = false,
    @SerialName("highlight_word_index") val highlightWordIndex: Int? = null,
)

@Serializable
data class AudioSettings(
    val volume: Float = 1.0f,
    val muted: Boolean = false,
    @SerialName("fade_in_us") val fadeInUs: Long = 0L,
    @SerialName("fade_out_us") val fadeOutUs: Long = 0L,
    @SerialName("eq_low_db") val eqLowDb: Float = 0f,
    @SerialName("eq_mid_db") val eqMidDb: Float = 0f,
    @SerialName("eq_high_db") val eqHighDb: Float = 0f,
    @SerialName("voice_preset") val voicePreset: VoicePreset = VoicePreset.NORMAL,
)

@Serializable
data class ClipModel(
    val id: String,
    @SerialName("media_kind") val mediaKind: ClipMediaKind,
    @SerialName("source_uri") val sourceUri: String? = null,
    @SerialName("display_name") val displayName: String,
    @SerialName("missing_media") val missingMedia: Boolean = false,
    @SerialName("reversed_cache_path") val reversedCachePath: String? = null,
    @SerialName("timeline_start_us") val timelineStartUs: Long,
    @SerialName("source_in_us") val sourceInUs: Long,
    @SerialName("source_out_us") val sourceOutUs: Long,
    @SerialName("source_duration_us") val sourceDurationUs: Long,
    val speed: Float = 1f,
    @SerialName("speed_curve") val speedCurve: SpeedCurvePreset = SpeedCurvePreset.NONE,
    val reversed: Boolean = false,
    val frozen: Boolean = false,
    @SerialName("hdr_transfer") val hdrTransfer: HdrTransferMode = HdrTransferMode.SDR,
    val transform: TransformParams = TransformParams(),
    val keyframes: List<Keyframe> = emptyList(),
    val color: ColorAdjust = ColorAdjust(),
    val effects: List<VideoEffect> = emptyList(),
    @SerialName("transition_in") val transitionIn: TransitionSpec? = null,
    @SerialName("blend_mode") val blendMode: BlendMode = BlendMode.NORMAL,
    @SerialName("chroma_key") val chromaKey: ChromaKeySpec? = null,
    val mask: MaskSpec? = null,
    @SerialName("ai_cutout_enabled") val aiCutoutEnabled: Boolean = false,
    @SerialName("ai_cutout_feather") val aiCutoutFeather: Float = 0.04f,
    val text: TextOverlaySpec? = null,
    @SerialName("sticker_id") val stickerId: String? = null,
    val audio: AudioSettings = AudioSettings(),
) {
    val timelineDurationUs: Long
        get() {
            val span = (sourceOutUs - sourceInUs).coerceAtLeast(100_000L)
            return (span.toDouble() / speed.coerceIn(0.1f, 10.0f)).toLong().coerceAtLeast(100_000L)
        }

    val timelineEndUs: Long
        get() = timelineStartUs + timelineDurationUs
}

@Serializable
data class TrackModel(
    val id: String,
    val kind: TrackKind,
    val name: String,
    val muted: Boolean = false,
    val locked: Boolean = false,
    val visible: Boolean = true,
    val clips: List<ClipModel> = emptyList(),
)

@Serializable
data class ProjectModel(
    val id: String,
    val name: String,
    @SerialName("created_at_ms") val createdAtMs: Long,
    @SerialName("updated_at_ms") val updatedAtMs: Long,
    @SerialName("aspect_ratio") val aspectRatio: AspectRatio,
    val width: Int,
    val height: Int,
    val fps: Int,
    @SerialName("background_color_argb") val backgroundColorArgb: Long,
    @SerialName("background_blur") val backgroundBlur: Float = 0f,
    @SerialName("ripple_enabled") val rippleEnabled: Boolean = true,
    val tracks: List<TrackModel> = emptyList(),
    @SerialName("beat_markers_us") val beatMarkersUs: List<Long> = emptyList(),
    @SerialName("next_id_counter") val nextIdCounter: Long = 1L,
)

@Serializable
data class EngineSnapshot(
    val project: ProjectModel,
    @SerialName("can_undo") val canUndo: Boolean,
    @SerialName("can_redo") val canRedo: Boolean,
    @SerialName("undo_depth") val undoDepth: Int,
    @SerialName("redo_depth") val redoDepth: Int,
    @SerialName("total_duration_us") val totalDurationUs: Long,
    @SerialName("referenced_uris") val referencedUris: List<String> = emptyList(),
)

@Serializable
data class ShaderLayerUniforms(
    @SerialName("clip_id") val clipId: String,
    @SerialName("source_uri") val sourceUri: String? = null,
    @SerialName("missing_media") val missingMedia: Boolean = false,
    @SerialName("source_time_us") val sourceTimeUs: Long = 0L,
    @SerialName("media_kind") val mediaKind: String = "Video",
    @SerialName("canvas_and_src") val canvasAndSrc: List<Float>,
    val transform0: List<Float>,
    val transform1: List<Float>,
    @SerialName("crop_rect") val cropRect: List<Float>,
    val color0: List<Float>,
    val color1: List<Float>,
    val color2: List<Float>,
    @SerialName("lut_params") val lutParams: List<Float>,
    @SerialName("lut_id") val lutId: String? = null,
    @SerialName("effect_params") val effectParams: List<Float>,
    val chroma0: List<Float>,
    val chroma1: List<Float>,
    val mask0: List<Float>,
    val mask1: List<Float>,
    @SerialName("matte_params") val matteParams: List<Float>,
    @SerialName("transition_id") val transitionId: Int = -1,
    @SerialName("transition_progress") val transitionProgress: Float = 0f,
    @SerialName("outgoing_clip_id") val outgoingClipId: String? = null,
    @SerialName("outgoing_source_uri") val outgoingSourceUri: String? = null,
    @SerialName("outgoing_source_time_us") val outgoingSourceTimeUs: Long = 0L,
)

@Serializable
data class GpuDrawPlan(
    @SerialName("time_us") val timeUs: Long,
    @SerialName("canvas_width") val canvasWidth: Int,
    @SerialName("canvas_height") val canvasHeight: Int,
    @SerialName("bg_rgba") val bgRgba: List<Float>,
    val layers: List<ShaderLayerUniforms> = emptyList(),
)

@Serializable
data class CaptionSegment(
    @SerialName("start_us") val startUs: Long,
    @SerialName("end_us") val endUs: Long,
    val text: String,
    @SerialName("font_id") val fontId: String? = null,
    @SerialName("color_argb") val colorArgb: Long? = null,
    @SerialName("bg_color_argb") val bgColorArgb: Long? = null,
)
