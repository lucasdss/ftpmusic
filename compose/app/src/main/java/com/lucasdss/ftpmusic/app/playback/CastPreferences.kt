package com.lucasdss.ftpmusic.app.playback

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CastPreferences @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("ftpmusic_cast", Context.MODE_PRIVATE)

    var castFromPhone: Boolean
        get() = prefs.getBoolean("cast_from_phone", false)
        set(value) {
            prefs.edit().putBoolean("cast_from_phone", value).apply()
        }

    /**
     * When true (default), Cast media URLs are rewritten https→http.
     * Nest Hub / Cast Default Media Receiver cannot play HTTPS contentIds
     * against this stack; Traefik must serve `/rest/stream` on :80 without
     * redirecting to websecure.
     */
    var useHttpForCast: Boolean
        get() = prefs.getBoolean("cast_use_http", true)
        set(value) {
            prefs.edit().putBoolean("cast_use_http", value).apply()
        }
}
