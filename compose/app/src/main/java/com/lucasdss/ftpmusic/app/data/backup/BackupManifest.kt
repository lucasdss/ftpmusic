package com.lucasdss.ftpmusic.app.data.backup

import org.json.JSONArray
import org.json.JSONObject

data class BackupManifest(
    val schemaVersion: Int,
    val appVersion: String,
    val roomDbVersion: Int,
    val createdAt: Long,
    val includeSecrets: Boolean,
    val downloadedTrackIds: List<String>,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("schemaVersion", schemaVersion)
        .put("appVersion", appVersion)
        .put("roomDbVersion", roomDbVersion)
        .put("createdAt", createdAt)
        .put("includeSecrets", includeSecrets)
        .put("downloadedTrackIds", JSONArray(downloadedTrackIds))

    companion object {
        const val CURRENT_SCHEMA = 1

        fun fromJson(raw: String): BackupManifest {
            val json = JSONObject(raw)
            val ids = mutableListOf<String>()
            val arr = json.optJSONArray("downloadedTrackIds")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i).trim()
                    if (id.isNotEmpty()) ids.add(id)
                }
            }
            return BackupManifest(
                schemaVersion = json.getInt("schemaVersion"),
                appVersion = json.optString("appVersion", ""),
                roomDbVersion = json.getInt("roomDbVersion"),
                createdAt = json.optLong("createdAt", 0L),
                includeSecrets = json.optBoolean("includeSecrets", false),
                downloadedTrackIds = ids,
            )
        }
    }
}

sealed class BackupValidation {
    data class Ok(val manifest: BackupManifest) : BackupValidation()

    data class Failed(val reason: String) : BackupValidation()
}

fun validateManifestForRestore(
    manifest: BackupManifest,
    currentRoomVersion: Int,
    maxSchemaVersion: Int = BackupManifest.CURRENT_SCHEMA,
): BackupValidation {
    if (manifest.schemaVersion < 1 || manifest.schemaVersion > maxSchemaVersion) {
        return BackupValidation.Failed("Unsupported backup schema ${manifest.schemaVersion}")
    }
    if (manifest.roomDbVersion > currentRoomVersion) {
        return BackupValidation.Failed(
            "Backup database v${manifest.roomDbVersion} is newer than this app (v$currentRoomVersion)",
        )
    }
    if (manifest.roomDbVersion < 1) {
        return BackupValidation.Failed("Invalid roomDbVersion")
    }
    return BackupValidation.Ok(manifest)
}
