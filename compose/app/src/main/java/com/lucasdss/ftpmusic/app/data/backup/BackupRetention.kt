package com.lucasdss.ftpmusic.app.data.backup

/**
 * Automatic generations are `ftpmusic-backup-<epochMillis>.zip`.
 * Manual `yyyyMMdd-HHmmss` exports do not match (hyphenated stamp).
 */
internal object BackupRetention {
    const val MIN_DAYS = 1
    const val MAX_DAYS = 90
    const val DEFAULT_DAYS = 14
    const val DAY_MS = 86_400_000L

    private val NAME = Regex("^ftpmusic-backup-(\\d{10,})\\.zip$")

    fun clampDays(days: Int): Int = days.coerceIn(MIN_DAYS, MAX_DAYS)

    fun epochOf(name: String): Long? =
        NAME.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()

    /**
     * Names to remove. The greatest epoch is always kept, and so is [protectEpoch]
     * when that file was just written.
     */
    fun namesToDelete(
        names: List<String>,
        nowMs: Long,
        days: Int,
        protectEpoch: Long? = null,
    ): List<String> {
        val parsed = names.mapNotNull { name -> epochOf(name)?.let { name to it } }
        if (parsed.isEmpty()) return emptyList()
        val newest = parsed.maxOf { it.second }
        val cutoff = nowMs - clampDays(days) * DAY_MS
        return parsed
            .filter { (_, epoch) ->
                epoch != newest && epoch != protectEpoch && epoch < cutoff
            }
            .map { it.first }
    }
}
