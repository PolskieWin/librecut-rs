package org.libre.cut.engine.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.libre.cut.engine.CaptionSegment
import org.libre.cut.engine.NativeEngine

@Serializable
private data class WhisperResponse(
    val ok: Boolean,
    val segments: List<CaptionSegment> = emptyList(),
    val error: String? = null,
)

/**
 * Offline multilingual Auto-Captions powered by native `whisper.cpp` (`liblibrecut_whisper.so`)
 * + `ggml-tiny-q5_1.bin`. Zero cloud calls.
 */
class AutoCaptionEngine(private val context: Context) {

    @Volatile
    private var nativeLoaded: Boolean = false

    init {
        nativeLoaded = try {
            System.loadLibrary("librecut_whisper")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    private external fun nativeIsWhisperBuilt(): Boolean
    private external fun nativeTranscribePcm(modelPath: String, pcm16k: FloatArray, language: String): String

    val isModelInstalled: Boolean
        get() = ModelCatalog.isModelAvailable(context, ModelCatalog.WHISPER_TINY)

    val isNativeWhisperAvailable: Boolean
        get() = nativeLoaded && try { nativeIsWhisperBuilt() } catch (_: Throwable) { false }

    suspend fun transcribe(
        pcm16kMono: FloatArray,
        languageCode: String = "auto",
    ): Result<List<CaptionSegment>> = withContext(Dispatchers.Default) {
        if (!nativeLoaded) {
            return@withContext Result.failure(IllegalStateException("Native Whisper library failed to load"))
        }
        if (pcm16kMono.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("No audio track found to transcribe"))
        }
        val modelFile = ModelCatalog.resolveOrExtractModel(context, ModelCatalog.WHISPER_TINY)
            ?: return@withContext Result.failure(
                IllegalStateException("Offline Whisper model not installed. Download it from Models.")
            )

        return@withContext try {
            val raw = nativeTranscribePcm(modelFile.absolutePath, pcm16kMono, languageCode)
            val parsed = NativeEngine.json.decodeFromString<WhisperResponse>(raw)
            if (parsed.ok) {
                Result.success(parsed.segments)
            } else {
                Result.failure(IllegalStateException(parsed.error ?: "Whisper transcription failed"))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
