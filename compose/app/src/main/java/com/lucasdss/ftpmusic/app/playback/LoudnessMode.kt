package com.lucasdss.ftpmusic.app.playback

/**
 * ReplayGain / loudness leveling mode (Symfonium-like).
 * Spec: specs/replaygain-loudness-spec.md
 */
enum class LoudnessMode(val storageKey: String) {
    /** No ReplayGain apply. */
    OFF("off"),

    /**
     * Album gain when the current context is an album; otherwise track gain
     * (Daily Mix, playlist, shuffle, search, etc.).
     */
    AUTOMATIC("automatic"),

    /** Always prefer track gain (fallback album). */
    TRACK("track"),

    /** Always prefer album gain (fallback track). */
    ALBUM("album"),
    ;

    companion object {
        fun fromStorage(raw: String?): LoudnessMode {
            if (raw.isNullOrBlank()) return OFF
            // Migrate legacy boolean toggle.
            when (raw.lowercase()) {
                "true", "1", "on" -> return AUTOMATIC
                "false", "0", "off" -> return OFF
            }
            return entries.firstOrNull { it.storageKey.equals(raw, ignoreCase = true) } ?: OFF
        }

        /** Journal / context types that should use album gain under [AUTOMATIC]. */
        fun isAlbumContext(sourceType: String?): Boolean =
            sourceType.equals("album", ignoreCase = true)
    }
}
