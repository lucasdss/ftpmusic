package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import java.time.Instant
import java.util.ArrayDeque

/**
 * Last-N Bluetooth resume outcomes for Share diagnostics (ADR-0119).
 * Process memory + optional SecureStorage ring so car-connect crumbs survive
 * process death (no MAC/titles).
 */
object BtResumeEvents {
    const val CAP = 20

    private val lock = Any()
    private val events = ArrayDeque<String>(CAP + 1)

    @Volatile
    private var storage: SecureStorage? = null

    /**
     * Bind persistence and hydrate from disk. Call once from Application.onCreate.
     */
    fun bind(storage: SecureStorage) {
        this.storage = storage
        hydrateLocked(storage)
    }

    /**
     * Record a connect-path outcome. [reason] is a short token, e.g.
     * `allow`, `skip`, `selected_null_mac`, `Started`, `NotificationFallback`,
     * `notif_disabled`, `info_notif_disabled`, `warm_a2dp`, `tap_play`,
     * `autoplay`, `autoplay_rebind`, `empty_queue`, `offline_empty`, `skip_playing`,
     * `play_suppressed`, `ignore_remote_stop`, `play_gated`,
     * `route_rebind`, `route_skip_paused`, `route_skip_casting`, `route_skip_no_player`,
     * `route_rebind_debounced`, `tip_pending`.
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
            persistLocked()
        }
    }

    fun clear() {
        synchronized(lock) {
            events.clear()
            persistLocked()
        }
    }

    /** Test helper: drop memory + unbind storage so unit tests stay isolated. */
    fun resetForTests() {
        synchronized(lock) {
            events.clear()
            storage = null
        }
    }

    fun size(): Int = synchronized(lock) { events.size }

    /** Newest-last list for tests / export. */
    fun recent(): List<String> = synchronized(lock) { events.toList() }

    /** Settings line for Share header (no secrets). */
    fun settingsSnapshotLine(storage: SecureStorage): String {
        val enabled = BtResumeStorage.isEnabled(storage)
        val mode = BtResumeStorage.mode(storage).name.lowercase()
        val allowlistN = BtResumeStorage.allowlist(storage).size
        val ignore = BtResumeStorage.ignoreRemoteStop(storage)
        val tipShown = storage.get(SecureStorage.KEY_BT_AUTOPLAY_TIP_SHOWN)
            ?.toBooleanStrictOrNull() == true
        return "btResume enabled=$enabled mode=$mode allowlistN=$allowlistN " +
            "ignoreRemoteStop=$ignore tipShown=$tipShown"
    }

    /** Section appended under diagnostics snapshot header. */
    fun snapshotSection(storageOverride: SecureStorage? = null): String {
        val store = storageOverride ?: storage
        val settings = if (store != null) settingsSnapshotLine(store) else ""
        val body = recent()
        return buildString {
            if (settings.isNotBlank()) appendLine(settings)
            if (body.isEmpty()) {
                appendLine("btResumeEvents=(empty)")
            } else {
                appendLine("btResumeEvents=${body.size}")
                body.forEach { appendLine(it) }
            }
        }
    }

    private fun hydrateLocked(storage: SecureStorage) {
        val raw = storage.get(SecureStorage.KEY_BT_RESUME_EVENTS).orEmpty()
        if (raw.isBlank()) return
        synchronized(lock) {
            if (events.isNotEmpty()) return
            raw.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
                .takeLast(CAP)
                .forEach { events.addLast(it) }
        }
    }

    private fun persistLocked() {
        val s = storage ?: return
        s.put(SecureStorage.KEY_BT_RESUME_EVENTS, events.joinToString("\n"))
    }
}
