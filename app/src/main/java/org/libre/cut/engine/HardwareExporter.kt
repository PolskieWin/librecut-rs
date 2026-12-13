package org.libre.cut.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.libre.cut.engine.ai.PersonCutoutEngine
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

@Serializable
enum class ExportResolution(val label: String, val shortSide: Int) {
    SD_480P("480p", 480),
    HD_720P("720p", 720),
    FHD_1080P("1080p", 1080),
    UHD_4K("4K", 2160),
}

@Serializable
enum class ExportCodec(val label: String, val mime: String) {
    H264("H.264 (AVC)", MediaFormat.MIMETYPE_VIDEO_AVC),
    H265("H.265 (HEVC)", MediaFormat.MIMETYPE_VIDEO_HEVC),
}

@Serializable
data class ExportConfig(
    val resolution: ExportResolution = ExportResolution.FHD_1080P,
    val fps: Int = 30,
    val bitrateMbps: Float = 12f,
    val codec: ExportCodec = ExportCodec.H264,
    val outputFileName: String = "LibreCut_Export.mp4",
)

data class ExportProgress(
    val fraction: Float = 0f,
    val currentFrame: Int = 0,
    val totalFrames: Int = 0,
    val etaSeconds: Int = 0,
    val statusText: String = "",
    val running: Boolean = false,
    val savedUri: Uri? = null,
    val error: String? = null,
)

/**
 * Hardware MediaCodec Surface encoder + MediaMuxer MP4 exporter saving cleanly to
 * Android Gallery (`Movies/LibreCut`) via MediaStore.
 */
class HardwareExporter(
    private val context: Context,
    private val decoder: MediaDecoder,
) {
    private val cancelled = AtomicBoolean(false)

    fun cancel() {
        cancelled.set(true)
    }

    fun isCodecSupported(mime: String, width: Int, height: Int): Boolean {
        return try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                    try {
                        val caps = info.getCapabilitiesForType(mime).videoCapabilities
                        caps?.isSizeSupported(width, height) == true
                    } catch (_: Throwable) {
                        false
                    }
            }
        } catch (_: Throwable) {
            mime == MediaFormat.MIMETYPE_VIDEO_AVC
        }
    }

    suspend fun exportProject(
        projectFilePath: String,
        project: ProjectModel,
        config: ExportConfig,
        gpuSelection: GpuSelectionResult,
        onProgress: (ExportProgress) -> Unit,
    ): Result<Uri> = withContext(Dispatchers.IO) {
        cancelled.set(false)
        val totalDurationUs = project.tracks
            .flatMap { it.clips }
            .maxOfOrNull { it.timelineEndUs }
            ?.coerceAtLeast(1_000_000L) ?: 1_000_000L

        val (outW, outH) = computeExportDimensions(project.aspectRatio, config.resolution)
        val fps = config.fps.coerceIn(24, 60)
        val totalFrames = ((totalDurationUs / 1_000_000.0) * fps).toInt().coerceAtLeast(1)
        val mime = if (isCodecSupported(config.codec.mime, outW, outH)) {
            config.codec.mime
        } else {
            MediaFormat.MIMETYPE_VIDEO_AVC
        }

        val tmpFile = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var exportHandle = 0L
        var cutoutEngine: PersonCutoutEngine? = null
        val rendererHost = VideoRendererHost(context)
        val startWallMs = System.currentTimeMillis()

        return@withContext try {
            exportHandle = NativeEngine.openProject(projectFilePath)
            if (exportHandle <= 0L) {
                throw IllegalStateException("Failed to open saved project for background export")
            }

            // Preload all .cube LUTs referenced by clips into this isolated native handle
            val loadedLutSizes = HashMap<String, Int>()
            preloadProjectLuts(exportHandle, project, loadedLutSizes)

            // Lazily spin up an isolated PersonCutoutEngine only when any clip uses AI cutout
            if (project.tracks.any { track -> track.clips.any { it.aiCutoutEnabled } }) {
                val engine = PersonCutoutEngine(context)
                if (engine.isModelInstalled) {
                    cutoutEngine = engine
                } else {
                    engine.close()
                }
            }

            val format = MediaFormat.createVideoFormat(mime, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, (config.bitrateMbps.coerceIn(2f, 60f) * 1_000_000f).toInt())
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder = MediaCodec.createEncoderByType(mime)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = encoder.createInputSurface()
            encoder.start()

            // Attach encoder Surface through our unified GPU host (preferring GLES3/Vulkan, safe fallback)
            val exportSelection = gpuSelection.copy(
                fallbackChain = listOf(GraphicsBackend.OPENGL_ES, GraphicsBackend.CPU_FALLBACK)
            )
            rendererHost.attachSurface(exportHandle, inputSurface, outW, outH, exportSelection)

            muxer = MediaMuxer(tmpFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            var muxerStarted = false
            val info = MediaCodec.BufferInfo()
            val frameStepUs = 1_000_000L / fps
            var encodedFrames = 0L

            for (frameIdx in 0 until totalFrames) {
                coroutineContext.ensureActive()
                if (cancelled.get()) {
                    throw InterruptedException("Export cancelled by user")
                }
                val timeUs = frameIdx * frameStepUs
                val plan = NativeEngine.evaluateDrawPlan(exportHandle, timeUs).getOrNull()
                if (plan != null) {
                    val layerBitmaps = HashMap<String, Bitmap>()
                    val outgoingBitmaps = HashMap<String, Bitmap>()
                    val matteMaps = HashMap<String, Pair<Int, Pair<Int, ByteArray>>>()
                    for (layer in plan.layers) {
                        val clip = findClip(project, layer.clipId) ?: continue
                        val bmp = resolveLayerBitmap(clip, layer, outW, outH)
                        if (bmp != null) {
                            layerBitmaps[layer.clipId] = bmp
                            if (clip.aiCutoutEnabled && cutoutEngine != null) {
                                cutoutEngine.computeAlphaMatte(bmp).getOrNull()?.let { matte ->
                                    matteMaps[layer.clipId] = matte
                                }
                            }
                        }
                        val outId = layer.outgoingClipId
                        if (outId != null && layer.outgoingSourceUri != null) {
                            val outClip = findClip(project, outId)
                            if (outClip != null) {
                                decoder.decodeFrameBitmap(
                                    outId,
                                    layer.outgoingSourceUri,
                                    outClip.mediaKind,
                                    layer.outgoingSourceTimeUs,
                                    outW,
                                    outH,
                                )?.let { outgoingBitmaps[outId] = it }
                            }
                        }
                    }

                    rendererHost.renderFrame(
                        engineHandle = exportHandle,
                        timeUs = timeUs,
                        plan = plan,
                        layerBitmaps = layerBitmaps,
                        outgoingBitmaps = outgoingBitmaps,
                        matteAlphaMaps = matteMaps,
                        lutResolver = { lutId ->
                            val size = loadedLutSizes[lutId] ?: 17
                            NativeEngine.nativePackLutStrip(exportHandle, lutId)?.let { size to it }
                        },
                    )
                }

                // Drain encoded output buffers with strictly monotonic presentation timestamps
                while (true) {
                    val idx = encoder.dequeueOutputBuffer(info, 5_000)
                    if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        trackIndex = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    } else if (idx >= 0) {
                        val buf = encoder.getOutputBuffer(idx)
                        if (buf != null && info.size > 0 && muxerStarted && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            info.presentationTimeUs = encodedFrames++ * frameStepUs
                            muxer.writeSampleData(trackIndex, buf, info)
                        }
                        encoder.releaseOutputBuffer(idx, false)
                    } else {
                        break
                    }
                }

                val elapsedSec = ((System.currentTimeMillis() - startWallMs) / 1000.0).coerceAtLeast(0.1)
                val progress = (frameIdx + 1).toFloat() / totalFrames.toFloat()
                val eta = ((elapsedSec / progress.coerceAtLeast(0.01f)) - elapsedSec).toInt().coerceAtLeast(0)
                onProgress(
                    ExportProgress(
                        fraction = progress,
                        currentFrame = frameIdx + 1,
                        totalFrames = totalFrames,
                        etaSeconds = eta,
                        statusText = "Encoding ${outW}x$outH · Frame ${frameIdx + 1}/$totalFrames",
                        running = true,
                    )
                )
            }

            encoder.signalEndOfInputStream()
            var eos = false
            while (!eos) {
                val idx = encoder.dequeueOutputBuffer(info, 25_000)
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && !muxerStarted) {
                    trackIndex = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    muxerStarted = true
                } else if (idx >= 0) {
                    val buf = encoder.getOutputBuffer(idx)
                    if (buf != null && info.size > 0 && muxerStarted && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        info.presentationTimeUs = encodedFrames++ * frameStepUs
                        muxer.writeSampleData(trackIndex, buf, info)
                    }
                    encoder.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) eos = true
                } else if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    break
                }
            }

            rendererHost.detachSurface()
            if (muxerStarted) muxer.stop()
            muxer.release()
            muxer = null
            encoder.stop()
            encoder.release()
            encoder = null

            val savedUri = publishToGallery(tmpFile, config.outputFileName)
            if (savedUri.scheme == "content") {
                tmpFile.delete()
            }
            onProgress(
                ExportProgress(
                    fraction = 1f,
                    currentFrame = totalFrames,
                    totalFrames = totalFrames,
                    etaSeconds = 0,
                    statusText = "Saved to Movies/LibreCut",
                    running = false,
                    savedUri = savedUri,
                )
            )
            Result.success(savedUri)
        } catch (t: Throwable) {
            rendererHost.detachSurface()
            tmpFile.delete()
            onProgress(
                ExportProgress(
                    running = false,
                    error = t.message ?: "Export failed",
                    statusText = t.message ?: "Export failed",
                )
            )
            Result.failure(t)
        } finally {
            try { rendererHost.detachSurface() } catch (_: Throwable) {}
            try { cutoutEngine?.close() } catch (_: Throwable) {}
            if (exportHandle > 0L) {
                NativeEngine.destroyProject(exportHandle)
                exportHandle = 0L
            }
            try { encoder?.stop() } catch (_: Throwable) {}
            try { encoder?.release() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
        }
    }

    private fun preloadProjectLuts(
        handle: Long,
        project: ProjectModel,
        loadedLutSizes: MutableMap<String, Int>,
    ) {
        val lutIds = project.tracks
            .flatMap { it.clips }
            .mapNotNull { it.color.lutId }
            .distinct()
        for (lutId in lutIds) {
            if (loadedLutSizes.containsKey(lutId)) continue
            try {
                val text = context.assets.open("luts/$lutId.cube").bufferedReader().use { it.readText() }
                val size = NativeEngine.loadLutCube(handle, lutId, text).getOrDefault(17)
                loadedLutSizes[lutId] = size
            } catch (_: Throwable) {
                // Skip unavailable LUT asset gracefully
            }
        }
    }

    private suspend fun resolveLayerBitmap(
        clip: ClipModel,
        layer: ShaderLayerUniforms,
        w: Int,
        h: Int,
    ): Bitmap? {
        if (layer.missingMedia) return null
        return when (clip.mediaKind) {
            ClipMediaKind.TEXT -> clip.text?.let {
                TextTextureRenderer.renderTextBitmap(context, it, w, h, layer.effectParams.getOrElse(3) { 0f })
            }
            ClipMediaKind.STICKER -> clip.stickerId?.let {
                TextTextureRenderer.renderStickerBitmap(it, w, h)
            }
            ClipMediaKind.VIDEO, ClipMediaKind.PHOTO, ClipMediaKind.FREEZE_FRAME -> {
                val uri = layer.sourceUri ?: return null
                decoder.decodeFrameBitmap(clip.id, uri, clip.mediaKind, layer.sourceTimeUs, w, h)
            }
            ClipMediaKind.AUDIO -> null
        }
    }

    private fun findClip(project: ProjectModel, clipId: String): ClipModel? {
        for (t in project.tracks) {
            t.clips.firstOrNull { it.id == clipId }?.let { return it }
        }
        return null
    }

    private fun publishToGallery(srcFile: File, displayName: String): Uri {
        val safeName = if (displayName.endsWith(".mp4")) displayName else "$displayName.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, safeName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/LibreCut")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return Uri.fromFile(srcFile)
        context.contentResolver.openOutputStream(uri)?.use { out ->
            FileInputStream(srcFile).use { it.copyTo(out) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
        }
        return uri
    }

    companion object {
        fun computeExportDimensions(aspect: AspectRatio, res: ExportResolution): Pair<Int, Int> {
            val s = res.shortSide
            val (rawW, rawH) = when (aspect) {
                AspectRatio.PORTRAIT_9X16 -> s to (s * 16 / 9)
                AspectRatio.LANDSCAPE_16X9 -> (s * 16 / 9) to s
                AspectRatio.SQUARE_1X1 -> s to s
                AspectRatio.SOCIAL_4X5 -> s to (s * 5 / 4)
                AspectRatio.CINEMA_21X9 -> (s * 21 / 9) to s
            }
            // Align to macroblock multiple of 16 for hardware MediaCodec compatibility
            return ((rawW / 16) * 16).coerceAtLeast(160) to ((rawH / 16) * 16).coerceAtLeast(160)
        }
    }
}
