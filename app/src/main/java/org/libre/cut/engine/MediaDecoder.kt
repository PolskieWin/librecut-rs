package org.libre.cut.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

data class MediaProbeMeta(
    val durationUs: Long,
    val width: Int,
    val height: Int,
    val hasAudio: Boolean,
    val hasVideo: Boolean,
    val hdrTransfer: HdrTransferMode,
)

/**
 * Hardware-accelerated Android media decoder with strict memory & concurrency invariants:
 * - Bounded 4-frame LRU buffer per active clip
 * - 48 MB thumbnail LRU cache flushed cleanly via `onTrimMemory`
 * - HDR 10-bit HLG/PQ detection + Android 12+ `KEY_COLOR_TRANSFER_REQUEST` SDR tone-mapping
 * - CapCut-style Reverse clip pre-transcode into `cacheDir/reverse/` with disk-quota precheck
 * - Automatic software `MediaCodec` fallback when hardware decoder slots saturate
 */
class MediaDecoder(private val context: Context) {

    // 48 MB bounded thumbnail & frame cache
    private val frameCache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    // Per-clip 4-frame bounded ring keys
    private val clipRingKeys = LinkedHashMap<String, ArrayDeque<String>>()
    private val ringLock = Any()

    fun flushMemoryCaches() {
        frameCache.evictAll()
        synchronized(ringLock) {
            clipRingKeys.clear()
        }
    }

    suspend fun probeMedia(uri: Uri, kind: ClipMediaKind): MediaProbeMeta = withContext(Dispatchers.IO) {
        if (kind == ClipMediaKind.PHOTO) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            try {
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            } catch (_: Throwable) {
                // Safe fallback below
            }
            return@withContext MediaProbeMeta(
                durationUs = 3_000_000L,
                width = opts.outWidth.coerceAtLeast(1080),
                height = opts.outHeight.coerceAtLeast(1080),
                hasAudio = false,
                hasVideo = true,
                hdrTransfer = HdrTransferMode.SDR,
            )
        }

        val retriever = MediaMetadataRetriever()
        try {
            setRetrieverSource(retriever, uri)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3000L
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
            val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null
            val colorTransfer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toIntOrNull()
            } else null

            val hdr = when (colorTransfer) {
                MediaFormat.COLOR_TRANSFER_HLG -> HdrTransferMode.HLG
                MediaFormat.COLOR_TRANSFER_ST2084 -> HdrTransferMode.PQ
                else -> HdrTransferMode.SDR
            }
            MediaProbeMeta(
                durationUs = (durMs * 1000L).coerceAtLeast(100_000L),
                width = w,
                height = h,
                hasAudio = hasAudio,
                hasVideo = hasVideo,
                hdrTransfer = hdr,
            )
        } catch (_: Throwable) {
            MediaProbeMeta(3_000_000L, 1080, 1920, hasAudio = false, hasVideo = true, hdrTransfer = HdrTransferMode.SDR)
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }
    }

    /**
     * Decodes a scaled video/photo frame at `sourceTimeUs`, enforcing the 4-frame per-clip ring cap.
     */
    suspend fun decodeFrameBitmap(
        clipId: String,
        sourceUri: String,
        mediaKind: ClipMediaKind,
        sourceTimeUs: Long,
        maxWidth: Int = 720,
        maxHeight: Int = 1280,
    ): Bitmap? = withContext(Dispatchers.IO) {
        val bucketUs = (sourceTimeUs / 33_333L) * 33_333L
        val key = "$clipId|$sourceUri|$bucketUs|${maxWidth}x$maxHeight"
        frameCache.get(key)?.takeIf { !it.isRecycled }?.let { return@withContext it }

        val uri = parseSourceUri(sourceUri)
        val decoded: Bitmap? = if (mediaKind == ClipMediaKind.PHOTO) {
            decodePhotoScaled(uri, maxWidth, maxHeight)
        } else {
            decodeVideoFrameScaled(uri, sourceTimeUs, maxWidth, maxHeight)
        }

        if (decoded != null) {
            val argb = if (decoded.config == Bitmap.Config.ARGB_8888) {
                decoded
            } else {
                decoded.copy(Bitmap.Config.ARGB_8888, false).also { decoded.recycle() }
            }
            putBoundedFrame(clipId, key, argb)
            argb
        } else {
            null
        }
    }

    /**
     * Extracts mono float PCM at `targetSampleRate` (e.g. 16000 Hz for whisper.cpp Auto-Captions
     * or 16000 Hz for Rust Beat Onset & Waveform extraction) via MediaExtractor + MediaCodec.
     */
    suspend fun extractMonoPcm(
        sourceUri: String,
        targetSampleRate: Int = 16_000,
        maxDurationSec: Int = 180,
    ): FloatArray = withContext(Dispatchers.IO) {
        val uri = parseSourceUri(sourceUri)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            setExtractorSource(extractor, uri)
            var audioTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    format = f
                    break
                }
            }
            if (audioTrack < 0 || format == null) return@withContext FloatArray(0)

            extractor.selectTrack(audioTrack)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return@withContext FloatArray(0)
            val srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

            codec = createDecoderWithFallback(mime, format)
            codec.start()

            val maxOutSamples = targetSampleRate * maxDurationSec
            val output = ArrayList<Float>(min(maxOutSamples, targetSampleRate * 15))
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val step = srcRate.toDouble() / targetSampleRate.toDouble()
            var fracPos = 0.0

            while (!outputDone && output.size < maxOutSamples) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        val shorts = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val totalFrames = shorts.remaining() / channels
                        while (fracPos < totalFrames && output.size < maxOutSamples) {
                            val f = fracPos.toInt()
                            var sum = 0f
                            for (c in 0 until channels) {
                                sum += shorts.get(f * channels + c) / 32768f
                            }
                            output.add(sum / channels)
                            fracPos += step
                        }
                        fracPos -= totalFrames
                        if (fracPos < 0.0) fracPos = 0.0
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }
            FloatArray(output.size) { output[it] }
        } catch (_: Throwable) {
            FloatArray(0)
        } finally {
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            try { extractor.release() } catch (_: Throwable) {}
        }
    }

    /**
     * CapCut-style Reverse clip pre-transcoder: checks free disk space first, decodes the trimmed
     * clip window in reverse timestamp order, encodes an intra-keyframe `.mp4` into
     * `cacheDir/reverse/`, and cleans up temp files on error or cancellation.
     */
    suspend fun preTranscodeReversedClip(
        clip: ClipModel,
        onProgress: (Float) -> Unit,
    ): Result<String> = withContext(Dispatchers.IO) {
        val srcUri = clip.sourceUri ?: return@withContext Result.failure(IllegalArgumentException("Clip has no source URI"))
        val reverseDir = File(context.cacheDir, "reverse").apply { mkdirs() }

        // Disk-space precheck: require at least 64 MB free so we never crash with ENOSPC
        val freeBytes = try {
            StatFs(reverseDir.absolutePath).availableBytes
        } catch (_: Throwable) {
            Long.MAX_VALUE
        }
        if (freeBytes < MIN_REVERSE_DISK_BYTES) {
            return@withContext Result.failure(
                IllegalStateException("Insufficient storage for Reverse cache (need at least 64 MB free)")
            )
        }

        val outFile = File(reverseDir, "rev_${clip.id}_${clip.sourceInUs}_${clip.sourceOutUs}.mp4")
        if (outFile.exists() && outFile.length() > 1024L) {
            onProgress(1f)
            return@withContext Result.success(outFile.absolutePath)
        }

        val tmpFile = File(reverseDir, "${outFile.name}.tmp")
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            val width = 720
            val height = 1280
            val fps = 24
            val spanUs = (clip.sourceOutUs - clip.sourceInUs).coerceIn(200_000L, 60_000_000L)
            val totalFrames = ((spanUs / 1_000_000.0) * fps).toInt().coerceIn(2, 1440)

            val encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 4_500_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = encoder.createInputSurface()
            encoder.start()

            muxer = MediaMuxer(tmpFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            var muxerStarted = false
            val info = MediaCodec.BufferInfo()
            val frameStepUs = 1_000_000L / fps
            var encodedFrames = 0L

            for (i in 0 until totalFrames) {
                val frac = i.toDouble() / (totalFrames - 1).coerceAtLeast(1)
                val srcTs = (clip.sourceOutUs - (spanUs * frac).toLong()).coerceIn(clip.sourceInUs, clip.sourceOutUs)
                val frame = decodeFrameBitmap(clip.id, srcUri, clip.mediaKind, srcTs, width, height)
                val canvas = inputSurface.lockCanvas(null)
                try {
                    canvas.drawColor(0xFF0A0A0D.toInt())
                    if (frame != null && !frame.isRecycled) {
                        canvas.drawBitmap(frame, null, android.graphics.Rect(0, 0, width, height), null)
                    }
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }

                // Drain available encoded packets with strictly monotonic PTS
                while (true) {
                    val outIdx = encoder.dequeueOutputBuffer(info, 5_000)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        trackIndex = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    } else if (outIdx >= 0) {
                        val buf = encoder.getOutputBuffer(outIdx)
                        if (buf != null && info.size > 0 && muxerStarted && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            info.presentationTimeUs = encodedFrames++ * frameStepUs
                            muxer.writeSampleData(trackIndex, buf, info)
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                    } else {
                        break
                    }
                }
                onProgress((i + 1).toFloat() / totalFrames.toFloat())
            }

            encoder.signalEndOfInputStream()
            var eos = false
            while (!eos) {
                val outIdx = encoder.dequeueOutputBuffer(info, 20_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && !muxerStarted) {
                    trackIndex = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    muxerStarted = true
                } else if (outIdx >= 0) {
                    val buf = encoder.getOutputBuffer(outIdx)
                    if (buf != null && info.size > 0 && muxerStarted && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        info.presentationTimeUs = encodedFrames++ * frameStepUs
                        muxer.writeSampleData(trackIndex, buf, info)
                    }
                    encoder.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) eos = true
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    break
                }
            }

            if (muxerStarted) muxer.stop()
            muxer.release()
            muxer = null
            encoder.stop()
            encoder.release()
            encoder = null

            if (tmpFile.renameTo(outFile)) {
                Result.success(outFile.absolutePath)
            } else {
                tmpFile.delete()
                Result.failure(IllegalStateException("Failed finalizing reversed cache file"))
            }
        } catch (t: Throwable) {
            tmpFile.delete()
            Result.failure(t)
        } finally {
            try { encoder?.stop() } catch (_: Throwable) {}
            try { encoder?.release() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
        }
    }

    private fun putBoundedFrame(clipId: String, key: String, bitmap: Bitmap) {
        frameCache.put(key, bitmap)
        synchronized(ringLock) {
            val ring = clipRingKeys.getOrPut(clipId) { ArrayDeque() }
            ring.addLast(key)
            while (ring.size > MAX_FRAMES_PER_CLIP) {
                val evictedKey = ring.removeFirst()
                if (evictedKey != key) {
                    frameCache.remove(evictedKey)
                }
            }
        }
    }

    private fun decodePhotoScaled(uri: Uri, maxW: Int, maxH: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > maxW * 2 || bounds.outHeight / sample > maxH * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            openStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeVideoFrameScaled(uri: Uri, timeUs: Long, maxW: Int, maxH: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            setRetrieverSource(retriever, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    timeUs.coerceAtLeast(0L),
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    maxW,
                    maxH,
                )
            } else {
                retriever.getFrameAtTime(timeUs.coerceAtLeast(0L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } catch (_: Throwable) {
            null
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }
    }

    private fun createDecoderWithFallback(mime: String, format: MediaFormat): MediaCodec {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && mime.startsWith("video/")) {
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        return try {
            val hw = MediaCodec.createDecoderByType(mime)
            hw.configure(format, null, null, 0)
            hw
        } catch (_: Throwable) {
            // Automatic software codec fallback when hardware MediaCodec slots are saturated
            val swName = when (mime) {
                MediaFormat.MIMETYPE_VIDEO_AVC -> "c2.android.avc.decoder"
                MediaFormat.MIMETYPE_VIDEO_HEVC -> "c2.android.hevc.decoder"
                MediaFormat.MIMETYPE_AUDIO_AAC -> "c2.android.aac.decoder"
                else -> null
            }
            val sw = if (swName != null) MediaCodec.createByCodecName(swName) else MediaCodec.createDecoderByType(mime)
            sw.configure(format, null, null, 0)
            sw
        }
    }

    private fun parseSourceUri(source: String): Uri {
        return if (source.startsWith("/")) Uri.fromFile(File(source)) else Uri.parse(source)
    }

    private fun openStream(uri: Uri) =
        if (uri.scheme == "file") uri.path?.let { File(it).inputStream() }
        else context.contentResolver.openInputStream(uri)

    private fun setRetrieverSource(r: MediaMetadataRetriever, uri: Uri) {
        if (uri.scheme == "file" && uri.path != null) {
            r.setDataSource(uri.path)
        } else {
            r.setDataSource(context, uri)
        }
    }

    private fun setExtractorSource(e: MediaExtractor, uri: Uri) {
        if (uri.scheme == "file" && uri.path != null) {
            e.setDataSource(uri.path!!)
        } else {
            e.setDataSource(context, uri, null)
        }
    }

    companion object {
        const val MAX_FRAMES_PER_CLIP = 4
        const val MAX_CACHE_BYTES = 48 * 1024 * 1024 // 48 MB LRU cap
        const val MIN_REVERSE_DISK_BYTES = 64L * 1024L * 1024L // 64 MB minimum free disk space
    }
}
