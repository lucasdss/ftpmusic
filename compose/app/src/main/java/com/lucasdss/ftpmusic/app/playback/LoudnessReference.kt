package com.lucasdss.ftpmusic.app.playback

/**
 * Playback loudness reference for remapping ReplayGain 2.0 (−18 LUFS) tags.
 * Symfonium-style remap only — does not re-scan audio.
 */
enum class LoudnessReference(val lufs: Float, val storageKey: String) {
    /** ReplayGain 2.0 / OpenSubsonic default. */
    RG18(-18f, "rg18"),

    /** EBU R128 broadcast reference (−23 LUFS) — 5 dB quieter than RG 2.0. */
    EBU23(-23f, "ebu23"),
    ;

    companion object {
        fun fromStorage(raw: String?): LoudnessReference {
            val key = raw?.trim()?.lowercase().orEmpty()
            return when (key) {
                EBU23.storageKey, "-23", "ebu", "r128" -> EBU23
                else -> RG18
            }
        }

        fun fromLufs(lufs: Float): LoudnessReference =
            if (kotlin.math.abs(lufs - EBU23.lufs) < 0.5f) EBU23 else RG18
    }
}
