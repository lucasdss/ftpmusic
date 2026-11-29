package com.lucasdss.ftpmusic.app.playback

import java.time.Instant
import java.util.ArrayDeque

/**
 * Last-N Bluetooth resume outcomes for Share diagnostics (ADR-0119).
 * Process-scoped; Poweramp-style “last commands” without PII (no MAC, no titles).
 */
object BtResumeEvents {
    const val CAP = 20

    private val lock = Any()
    private val events = ArrayDeque<String>(CAP + 1)

    /**
     * Record a connect-path outcome. [reason] is a short token, e.g.
     * `allow`, `skip`, `selected_null_mac`, `Started`, `NotificationFallback`,
     * `notif_disabled`, `info_notif_disabled`, `warm_a2dp`, `tap_play`,
     * `autoplay`, `autoplay_rebind`, `empty_queue`, `offline_empty`, `skip_playing`,
     * `play_suppressed`, `ignore_remote_stop`, `play_gated`,
     * `route_rebind`, `route_skip_paused`, `route_skip_casting`, `route_skip_no_player`,
     * `route_rebind_debounced`.
     * Path B allow/Started extras include `source=warm|cold` (ADR-0154).
     * Skip/rebind extras include `isPlaying` / `a2dpOut` / `source` for Tesla triage.
     * `route_rebind` is resume-independent: policy-skip + already `isPlaying`.
     */
    fun record(reason: String, extras: String = "") {
        val safeReason = reason.replace('\n', ' ').take(48)
        val safeExtras = extras.replace('\n', ' ').take(80)
        val line = buildString {
            append(Instant.now())
            append(" | ")
            append(safeReason)
            if (safeExtras.isNotBlank()) {
                append(" | ")
                append(safeExtras)
            }
        }
        synchronized(lock) {
            events.addLast(line)
            while (events.size > CAP) events.removeFirst()
        }
    }

    fun clear() {
        synchronized(lock) { events.clear() }
    }

    fun size(): Int = synchronized(lock) { events.size }

    /** Newest-last list for tests / export. */
    fun recent(): List<String> = synchronized(lock) { events.toList() }

    /** Section appended under diagnostics snapshot header. */
    fun snapshotSection(): String {
        val body = recent()
        if (body.isEmpty()) return "btResumeEvents=(empty)\n"
        return buildString {
            appendLine("btResumeEvents=${body.size}")
            body.forEach { appendLine(it) }
        }
    }
}
