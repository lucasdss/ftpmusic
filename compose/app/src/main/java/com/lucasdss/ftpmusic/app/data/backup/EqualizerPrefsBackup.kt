package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import org.json.JSONObject

/**
 * Round-trips [BackupKeys.EQUALIZER_PREFS_NAME] as `equalizer.json`.
 * Null payload (older backups omit the entry) leaves device EQ alone.
 */
object EqualizerPrefsBackup {
    fun apply(context: Context, json: JSONObject?) {
        val prefs = context.getSharedPreferences(
            BackupKeys.EQUALIZER_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        if (json == null) {
            // Older backups omit EQ — leave device curves alone.
            return
        }
        val editor = prefs.edit().clear()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            when (val value = json.get(key)) {
                is Boolean -> editor.putBoolean(key, value)
                // org.json serializes whole floats as Int — never putInt for
                // float keys like preamp (legacyProfile getFloat would ClassCast).
                is Number -> editor.putFloat(key, value.toFloat())
                is String -> editor.putString(key, value)
                else -> editor.putString(key, value.toString())
            }
        }
        // commit() so restore cannot kill the process before EQ prefs land.
        editor.commit()
    }

    /** Copy of current EQ prefs as JSON, including an empty object when none exist. */
    fun snapshot(context: Context): JSONObject {
        val prefs = context.getSharedPreferences(
            BackupKeys.EQUALIZER_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val json = JSONObject()
        for ((key, value) in prefs.all) {
            when (value) {
                null -> Unit
                is String -> json.put(key, value)
                is Boolean -> json.put(key, value)
                is Int -> json.put(key, value)
                is Long -> json.put(key, value)
                is Float -> json.put(key, value.toDouble())
                else -> json.put(key, value.toString())
            }
        }
        return json
    }

    /** Restore a [snapshot], including clearing keys when the snapshot is empty. */
    fun restoreSnapshot(context: Context, json: JSONObject) {
        apply(context, json)
    }
}
