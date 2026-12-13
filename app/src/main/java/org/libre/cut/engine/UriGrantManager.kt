package org.libre.cut.engine

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.serialization.encodeToString
import java.io.File

/**
 * Tracks project-wide SAF persistable URI grants (`ACTION_OPEN_DOCUMENT`) so LibreCut never
 * duplicates source video files onto disk and stays safely below Android's 512 grant cap.
 */
class UriGrantManager(private val context: Context) {
    private val indexFile = File(context.filesDir, "uri_grant_refs.json")
    private val lock = Any()

    fun takeGrantForProject(projectId: String, uri: Uri): Boolean = synchronized(lock) {
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // Transient URI or already granted — verify readability below
        }
        val refs = loadRefMap()
        val set = refs.getOrPut(projectId) { mutableSetOf() }
        set.add(uri.toString())
        saveRefMap(refs)
        enforceGrantCap(refs)
        isUriReadable(uri)
    }

    fun syncProjectUris(projectId: String, activeUris: Collection<String>) = synchronized(lock) {
        val refs = loadRefMap()
        val previous = refs[projectId].orEmpty()
        val next = activeUris.filter { it.startsWith("content://") }.toMutableSet()
        if (next.isEmpty()) {
            refs.remove(projectId)
        } else {
            refs[projectId] = next
        }
        saveRefMap(refs)

        val stillUsedAnywhere = refs.values.flatten().toSet()
        for (removed in previous) {
            if (removed !in stillUsedAnywhere) {
                releaseSafGrant(removed)
            }
        }
    }

    fun releaseProject(projectId: String) = syncProjectUris(projectId, emptyList())

    fun isUriReadable(uri: Uri): Boolean {
        if (uri.scheme == "file") {
            return uri.path?.let { File(it).exists() } ?: false
        }
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (_: Throwable) {
            false
        }
    }

    fun queryDisplayName(uri: Uri): String {
        if (uri.scheme == "file") {
            return uri.lastPathSegment ?: "Media"
        }
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: uri.lastPathSegment ?: "Media"
        } catch (_: Throwable) {
            uri.lastPathSegment ?: "Media"
        }
    }

    private fun enforceGrantCap(refs: Map<String, Set<String>>) {
        val activeSet = refs.values.flatten().toSet()
        val held = try {
            context.contentResolver.persistedUriPermissions
        } catch (_: Throwable) {
            return
        }
        if (held.size <= MAX_SAFE_GRANTS) return
        // Release oldest unreferenced grants first
        for (perm in held) {
            val s = perm.uri.toString()
            if (s !in activeSet) {
                releaseSafGrant(s)
            }
        }
    }

    private fun releaseSafGrant(uriString: String) {
        try {
            val uri = Uri.parse(uriString)
            context.contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Throwable) {
            // Already revoked by user/system
        }
    }

    private fun loadRefMap(): MutableMap<String, MutableSet<String>> {
        if (!indexFile.exists()) return mutableMapOf()
        return try {
            val decoded = NativeEngine.json.decodeFromString<Map<String, List<String>>>(indexFile.readText())
            decoded.mapValues { it.value.toMutableSet() }.toMutableMap()
        } catch (_: Throwable) {
            mutableMapOf()
        }
    }

    private fun saveRefMap(map: Map<String, Set<String>>) {
        try {
            val tmp = File(indexFile.parentFile, "${indexFile.name}.tmp")
            val serializable = map.mapValues { it.value.toList() }
            tmp.writeText(NativeEngine.json.encodeToString(serializable))
            tmp.renameTo(indexFile)
        } catch (_: Throwable) {
            // Non-fatal
        }
    }

    companion object {
        const val MAX_SAFE_GRANTS = 480
    }
}
