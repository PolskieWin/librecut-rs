package org.libre.cut.engine

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Local in-app Voiceover Recorder capturing 48 kHz 16-bit mono PCM directly into a WAV file
 * inside `filesDir/voiceovers/` with live normalized level metering.
 */
class AudioRecorderEngine(private val context: Context) {
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording

    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level

    @Volatile
    private var stopRequested = false

    fun requestStop() {
        stopRequested = true
    }

    @SuppressLint("MissingPermission")
    suspend fun recordVoiceover(): Result<Pair<File, Long>> = withContext(Dispatchers.IO) {
        val sampleRate = 48_000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            return@withContext Result.failure(IllegalStateException("AudioRecord unavailable on this device"))
        }

        val dir = File(context.filesDir, "voiceovers").apply { mkdirs() }
        val outFile = File(dir, "voice_${System.currentTimeMillis()}.wav")
        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return@withContext Result.failure(IllegalStateException("Microphone initialization failed"))
        }

        stopRequested = false
        _isRecording.value = true
        var totalPcmBytes = 0L

        return@withContext try {
            RandomAccessFile(outFile, "rw").use { raf ->
                // Write 44-byte placeholder WAV header
                raf.write(ByteArray(44))
                val buf = ShortArray(minBuf / 2)
                val byteBuf = ByteArray(buf.size * 2)
                record.startRecording()

                while (isActive && !stopRequested) {
                    val read = record.read(buf, 0, buf.size)
                    if (read > 0) {
                        var peak = 0
                        val bb = ByteBuffer.wrap(byteBuf).order(ByteOrder.LITTLE_ENDIAN)
                        bb.clear()
                        for (i in 0 until read) {
                            val s = buf[i]
                            bb.putShort(s)
                            val a = abs(s.toInt())
                            if (a > peak) peak = a
                        }
                        raf.write(byteBuf, 0, read * 2)
                        totalPcmBytes += read * 2L
                        _level.value = (peak / 32768f).coerceIn(0f, 1f)
                    }
                }
                writeWavHeader(raf, sampleRate, 1, 16, totalPcmBytes)
            }
            val durationUs = ((totalPcmBytes / 2.0) / sampleRate * 1_000_000.0).toLong().coerceAtLeast(100_000L)
            Result.success(outFile to durationUs)
        } catch (t: Throwable) {
            outFile.delete()
            Result.failure(t)
        } finally {
            _isRecording.value = false
            _level.value = 0f
            try { record.stop() } catch (_: Throwable) {}
            try { record.release() } catch (_: Throwable) {}
        }
    }

    private fun writeWavHeader(raf: RandomAccessFile, sr: Int, channels: Int, bits: Int, dataLen: Long) {
        val byteRate = sr * channels * bits / 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt((36 + dataLen).toInt())
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sr)
            putInt(byteRate)
            putShort((channels * bits / 8).toShort())
            putShort(bits.toShort())
            put("data".toByteArray())
            putInt(dataLen.toInt())
        }
        raf.seek(0)
        raf.write(header.array())
    }
}
