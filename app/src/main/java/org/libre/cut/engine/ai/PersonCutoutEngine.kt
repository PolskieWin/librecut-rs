package org.libre.cut.engine.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer

/**
 * Offline AI Person Cutout / Background Removal powered by ONNX Runtime (`1.32.0`)
 * + quantized MODNet portrait segmentation model (Apache-2.0, ~6.6 MB).
 * Produces an 8-bit alpha matte texture (`256x256` or `512x512`) consumed directly by both
 * the Vulkan SPIR-V and OpenGL ES 3.0 compositor shaders.
 */
class PersonCutoutEngine(private val context: Context) {
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var inputName: String = "input"

    val isModelInstalled: Boolean
        get() = ModelCatalog.isModelAvailable(context, ModelCatalog.PERSON_CUTOUT)

    suspend fun computeAlphaMatte(frame: Bitmap): Result<Pair<Int, Pair<Int, ByteArray>>> = withContext(Dispatchers.Default) {
        try {
            val ortSession = ensureSession()
                ?: return@withContext Result.failure(
                    IllegalStateException("Offline AI Person Cutout model is not installed. Download it from Models.")
                )
            val ortEnv = env ?: OrtEnvironment.getEnvironment()

            // Resize to 256x256 (multiple of 32 for MODNet) for fast mobile real-time matting
            val size = 256
            val scaled = Bitmap.createScaledBitmap(frame, size, size, true)
            val pixels = IntArray(size * size)
            scaled.getPixels(pixels, 0, size, 0, 0, size, size)
            if (scaled !== frame) scaled.recycle()

            // NCHW float32 normalized to [-1.0, 1.0] per MODNet preprocessor_config.json
            val plane = size * size
            val floatBuf = FloatBuffer.allocate(3 * plane)
            for (i in 0 until plane) {
                val p = pixels[i]
                val r = ((p ushr 16) and 0xFF) / 255f
                val g = ((p ushr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                floatBuf.put(i, (r - 0.5f) / 0.5f)
                floatBuf.put(plane + i, (g - 0.5f) / 0.5f)
                floatBuf.put(2 * plane + i, (b - 0.5f) / 0.5f)
            }
            floatBuf.rewind()

            val shape = longArrayOf(1L, 3L, size.toLong(), size.toLong())
            OnnxTensor.createTensor(ortEnv, floatBuf, shape).use { inputTensor ->
                ortSession.run(mapOf(inputName to inputTensor)).use { result ->
                    val outTensor = result[0] as OnnxTensor
                    val outFloats = outTensor.floatBuffer
                    val alpha = ByteArray(plane)
                    val count = minOf(plane, outFloats.remaining())
                    for (i in 0 until count) {
                        val v = (outFloats.get(i).coerceIn(0f, 1f) * 255f).toInt()
                        alpha[i] = v.toByte()
                    }
                    Result.success(size to (size to alpha))
                }
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun ensureSession(): OrtSession? {
        session?.let { return it }
        val file = ModelCatalog.resolveOrExtractModel(context, ModelCatalog.PERSON_CUTOUT) ?: return null
        val ortEnv = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val created = ortEnv.createSession(file.absolutePath, opts)
        env = ortEnv
        session = created
        inputName = created.inputNames.firstOrNull() ?: "input"
        return created
    }

    fun close() {
        try { session?.close() } catch (_: Throwable) {}
        session = null
    }
}
