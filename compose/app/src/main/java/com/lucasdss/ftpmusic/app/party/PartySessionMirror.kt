package com.lucasdss.ftpmusic.app.party

import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Latest party session snapshot for host CAS (revision + entryId map).
 * Updated by [PartyPlaybackNode] on welcome/delta; credentials by [PartySessionController].
 */
@Singleton
class PartySessionMirror @Inject constructor() {
    private val creds = AtomicReference<Creds?>(null)
    private val snapshot = AtomicReference<PartySessionDocument?>(null)
    private val _pendingSuggestions = MutableStateFlow<List<PartySuggestion>>(emptyList())
    val pendingSuggestions: StateFlow<List<PartySuggestion>> = _pendingSuggestions.asStateFlow()

    data class Creds(val sessionId: String, val memberToken: String)

    fun setCreds(sessionId: String, memberToken: String) {
        creds.set(Creds(sessionId, memberToken))
    }

    fun clear() {
        creds.set(null)
        snapshot.set(null)
        _pendingSuggestions.value = emptyList()
    }

    fun updateSession(session: PartySessionDocument) {
        snapshot.set(session)
    }

    /** Queue a pending suggestion; replaces any prior pending from the same guest. */
    fun offerSuggestion(suggestion: PartySuggestion) {
        if (suggestion.status != "pending") return
        val withoutSameGuest = _pendingSuggestions.value.filterNot {
            it.id == suggestion.id ||
                (
                    suggestion.suggestedByMemberId.isNotBlank() &&
                        it.suggestedByMemberId == suggestion.suggestedByMemberId
                    )
        }
        _pendingSuggestions.value = withoutSameGuest + suggestion
    }

    fun removeSuggestion(suggestionId: String) {
        _pendingSuggestions.value = _pendingSuggestions.value.filterNot { it.id == suggestionId }
    }

    fun clearPendingSuggestions() {
        _pendingSuggestions.value = emptyList()
    }

    fun credsOrNull(): Creds? = creds.get()

    fun sessionOrNull(): PartySessionDocument? = snapshot.get()

    fun revision(): Long = snapshot.get()?.revision ?: 0L

    /** Map Dual/merged index → session entryId when ordered trackIds match. */
    fun entryIdAtDualIndex(dualTrackIds: List<String>, index: Int): String? {
        val session = snapshot.get() ?: return null
        val sessionIds = session.queue.map { it.trackId }
        if (sessionIds != dualTrackIds) return null
        return session.queue.getOrNull(index)?.entryId
    }

    fun entryIdForTrackId(trackId: String): String? {
        val session = snapshot.get() ?: return null
        // Prefer transport match when duplicates; else first occurrence.
        val transport = session.transport
        if (transport.trackId == trackId && transport.entryId.isNotBlank()) {
            return transport.entryId
        }
        return session.queue.firstOrNull { it.trackId == trackId }?.entryId
    }
}
