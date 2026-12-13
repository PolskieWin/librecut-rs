package org.libre.cut.engine.ai

import android.content.Context

/**
 * Full flavor implementation: AI models are pre-bundled inside APK assets.
 * Zero networking code and zero INTERNET permission in `full`.
 */
object ModelDownloader {
    val supportsDownloads: Boolean = false

    suspend fun downloadModel(
        context: Context,
        spec: AiModelSpec,
        onProgress: (Float) -> Unit,
    ): Result<Unit> {
        val extracted = ModelCatalog.resolveOrExtractModel(context, spec)
        onProgress(1f)
        return if (extracted != null) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException("Bundled model asset missing: ${spec.assetPath}"))
        }
    }
}
