package org.libre.cut.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

data class ProjectSummary(
    val id: String,
    val name: String,
    val aspectRatio: AspectRatio,
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationUs: Long,
    val updatedAtMs: Long,
    val clipCount: Int,
    val filePath: String,
    val thumbnailPath: String?,
)

class ProjectRepository(
    private val context: Context,
    private val uriGrants: UriGrantManager,
) {
    private val rootDir = File(context.filesDir, "projects").apply { mkdirs() }

    fun projectFile(id: String): File = File(File(rootDir, id).apply { mkdirs() }, "project.librecut.json")

    fun thumbnailFile(id: String): File = File(File(rootDir, id).apply { mkdirs() }, "thumb.jpg")

    suspend fun listProjects(): List<ProjectSummary> = withContext(Dispatchers.IO) {
        val dirs = rootDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        dirs.mapNotNull { dir ->
            val file = File(dir, "project.librecut.json")
            if (!file.exists()) return@mapNotNull null
            try {
                val model = NativeEngine.json.decodeFromString<ProjectModel>(file.readText())
                val dur = model.tracks.flatMap { it.clips }.maxOfOrNull { it.timelineEndUs } ?: 0L
                val count = model.tracks.sumOf { it.clips.size }
                val thumb = File(dir, "thumb.jpg").takeIf { it.exists() }?.absolutePath
                ProjectSummary(
                    id = model.id,
                    name = model.name,
                    aspectRatio = model.aspectRatio,
                    width = model.width,
                    height = model.height,
                    fps = model.fps,
                    durationUs = dur,
                    updatedAtMs = model.updatedAtMs,
                    clipCount = count,
                    filePath = file.absolutePath,
                    thumbnailPath = thumb,
                )
            } catch (_: Throwable) {
                null
            }
        }.sortedByDescending { it.updatedAtMs }
    }

    suspend fun createNewProject(name: String, aspect: AspectRatio): ProjectSummary = withContext(Dispatchers.IO) {
        val id = "proj_${UUID.randomUUID().toString().take(8)}"
        val file = projectFile(id)
        val now = System.currentTimeMillis()
        val handle = NativeEngine.createProject(id, name.ifBlank { "Untitled Edit" }, aspect, file.absolutePath)
        val model = if (handle > 0L) {
            NativeEngine.nativeSaveAtomic(handle, file.absolutePath)
            val snap = NativeEngine.getSnapshot(handle).getOrNull()
            NativeEngine.destroyProject(handle)
            snap?.project
        } else {
            null
        } ?: ProjectModel(
            id = id,
            name = name.ifBlank { "Untitled Edit" },
            createdAtMs = now,
            updatedAtMs = now,
            aspectRatio = aspect,
            width = if (aspect == AspectRatio.LANDSCAPE_16X9) 1920 else 1080,
            height = if (aspect == AspectRatio.PORTRAIT_9X16) 1920 else 1080,
            fps = 30,
            backgroundColorArgb = 0xFF0A0A0DL,
        ).also {
            file.writeText(NativeEngine.json.encodeToString(it))
        }
        ProjectSummary(
            id = model.id,
            name = model.name,
            aspectRatio = model.aspectRatio,
            width = model.width,
            height = model.height,
            fps = model.fps,
            durationUs = 0L,
            updatedAtMs = model.updatedAtMs,
            clipCount = 0,
            filePath = file.absolutePath,
            thumbnailPath = null,
        )
    }

    suspend fun renameProject(id: String, newName: String) = withContext(Dispatchers.IO) {
        val file = projectFile(id)
        if (!file.exists()) return@withContext
        val model = NativeEngine.json.decodeFromString<ProjectModel>(file.readText())
        val updated = model.copy(name = newName.trim().ifEmpty { model.name }, updatedAtMs = System.currentTimeMillis())
        val tmp = File(file.parentFile, "project.librecut.tmp")
        tmp.writeText(NativeEngine.json.encodeToString(updated))
        tmp.renameTo(file)
    }

    suspend fun duplicateProject(id: String): ProjectSummary? = withContext(Dispatchers.IO) {
        val src = projectFile(id)
        if (!src.exists()) return@withContext null
        val model = NativeEngine.json.decodeFromString<ProjectModel>(src.readText())
        val newId = "proj_${UUID.randomUUID().toString().take(8)}"
        val dst = projectFile(newId)
        val now = System.currentTimeMillis()
        val copy = model.copy(id = newId, name = "${model.name} Copy", createdAtMs = now, updatedAtMs = now)
        dst.writeText(NativeEngine.json.encodeToString(copy))
        val srcThumb = thumbnailFile(id)
        if (srcThumb.exists()) srcThumb.copyTo(thumbnailFile(newId), overwrite = true)
        val uris = copy.tracks.flatMap { it.clips }.mapNotNull { it.sourceUri }
        uriGrants.syncProjectUris(newId, uris)
        listProjects().firstOrNull { it.id == newId }
    }

    suspend fun deleteProject(id: String) = withContext(Dispatchers.IO) {
        File(rootDir, id).deleteRecursively()
        uriGrants.releaseProject(id)
    }
}
