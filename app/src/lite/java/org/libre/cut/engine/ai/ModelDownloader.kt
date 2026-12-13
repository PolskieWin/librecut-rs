package org.libre.cut.engine.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Lite flavor implementation: explicit user-triggered HTTPS model downloader with mandatory
 * SHA-256 verification before installing into `filesDir/models/`. Zero background networking.
 */
object ModelDownloader {
    val supportsDownloads: Boolean = true

    suspend fun downloadModel(
        context: Context,
        spec: AiModelSpec,
        onProgress: (Float) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val target = ModelCatalog.modelFile(context, spec)
        if (target.exists() && ModelCatalog.computeSha256(target).equals(spec.sha256, ignoreCase = true)) {
            onProgress(1f)
            return@withContext Result.success(Unit)
        }

        val tmp = File(target.parentFile, "${spec.fileName}.download")
        var conn: HttpURLConnection? = null
        return@withContext try {
            conn = (URL(spec.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "LibreCut-RS/1.0")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("HTTP $code downloading ${spec.title}"))
            }
            val total = conn.contentLengthLong.coerceAtLeast(1L)
            var downloaded = 0L
            conn.inputStream.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(65_536)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = inp.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        downloaded += read
                        onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 0.98f))
                    }
                }
            }

            val actualHash = ModelCatalog.computeSha256(tmp)
            if (!actualHash.equals(spec.sha256, ignoreCase = true)) {
                tmp.delete()
                return@withContext Result.failure(
                    SecurityException("SHA-256 mismatch for ${spec.fileName} (expected ${spec.sha256.take(12)}…, got ${actualHash.take(12)}…)")
                )
            }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return@withContext Result.failure(IllegalStateException("Failed saving verified model file"))
            }
            onProgress(1f)
            Result.success(Unit)
        } catch (t: Throwable) {
            tmp.delete()
            Result.failure(t)
        } finally {
            conn?.disconnect()
        }
    }
}
