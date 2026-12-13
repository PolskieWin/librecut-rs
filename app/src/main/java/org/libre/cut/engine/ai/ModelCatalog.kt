package org.libre.cut.engine.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

data class AiModelSpec(
    val id: String,
    val title: String,
    val description: String,
    val fileName: String,
    val assetPath: String,
    val approxSizeMb: Int,
    val downloadUrl: String,
    val sha256: String,
)

object ModelCatalog {
    val WHISPER_TINY = AiModelSpec(
        id = "whisper_tiny_q5_1",
        title = "Offline Auto-Captions (Whisper Tiny)",
        description = "Multilingual local speech-to-text transcription via whisper.cpp",
        fileName = "ggml-tiny-q5_1.bin",
        assetPath = "models/ggml-tiny-q5_1.bin",
        approxSizeMb = 31,
        downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin",
        sha256 = "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7",
    )

    val PERSON_CUTOUT = AiModelSpec(
        id = "modnet_person_cutout",
        title = "Offline AI Person Cutout (MODNet)",
        description = "Local portrait matting alpha mask via ONNX Runtime",
        fileName = "person_cutout_modnet.onnx",
        assetPath = "models/person_cutout_modnet.onnx",
        approxSizeMb = 7,
        downloadUrl = "https://huggingface.co/Xenova/modnet/resolve/main/onnx/model_quantized.onnx",
        sha256 = "92e49898c3e05a6d7a944fc67a8cb87c4aad754ffb6ebd949528c7d1105fee3a",
    )

    val allModels: List<AiModelSpec> = listOf(WHISPER_TINY, PERSON_CUTOUT)

    fun modelFile(context: Context, spec: AiModelSpec): File {
        val dir = File(context.filesDir, "models").apply { mkdirs() }
        return File(dir, spec.fileName)
    }

    fun isBundledInAssets(context: Context, spec: AiModelSpec): Boolean = try {
        context.assets.open(spec.assetPath).use { true }
    } catch (_: Throwable) {
        false
    }

    fun isModelAvailable(context: Context, spec: AiModelSpec): Boolean {
        val local = modelFile(context, spec)
        return (local.exists() && local.length() > 1024L) || isBundledInAssets(context, spec)
    }

    /**
     * Returns the on-disk File for `spec`, extracting it from bundled `full` APK assets if needed.
     * Never throws if missing (returns `null` so `lite` shows the Download Offline Model card).
     */
    suspend fun resolveOrExtractModel(context: Context, spec: AiModelSpec): File? = withContext(Dispatchers.IO) {
        val target = modelFile(context, spec)
        if (target.exists() && target.length() > 1024L) {
            return@withContext target
        }
        val tmp = File(target.parentFile, "${spec.fileName}.extracting")
        try {
            context.assets.open(spec.assetPath).use { input ->
                tmp.outputStream().use { out ->
                    input.copyTo(out, bufferSize = 65_536)
                }
            }
            if (tmp.renameTo(target)) target else null
        } catch (_: Throwable) {
            tmp.delete()
            null
        }
    }

    fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { inp ->
            val buf = ByteArray(65_536)
            while (true) {
                val read = inp.read(buf)
                if (read <= 0) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
