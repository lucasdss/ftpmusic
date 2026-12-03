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
    private val _suggestions = MutableStateFlow<List<PartySuggestion>>(emptyList())
    val suggestions: StateFlow<List<PartySuggestion>> = _suggestions.asStateFlow()
    private val _pendingSuggestions = MutableStateFlow<List<PartySuggestion>>(emptyList())
    val pendingSuggestions: StateFlow<List<PartySuggestion>> = _pendingSuggestions.asStateFlow()
    private val _resolvedSuggestions = MutableStateFlow<List<PartySuggestion>>(emptyList())
    val resolvedSuggestions: StateFlow<List<PartySuggestion>> = _resolvedSuggestions.asStateFlow()
    private val _members = MutableStateFlow<List<PartyMember>>(emptyList())
    val members: StateFlow<List<PartyMember>> = _members.asStateFlow()

    private val _queuedByByTrackId = MutableStateFlow<Map<String, String>>(emptyMap())
    val queuedByByTrackId: StateFlow<Map<String, String>> = _queuedByByTrackId.asStateFlow()

    data class Creds(val sessionId: String, val memberToken: String)

    fun setCreds(sessionId: String, memberToken: String) {
        creds.set(Creds(sessionId, memberToken))
    }

    fun clear() {
        creds.set(null)
        snapshot.set(null)
        publishSuggestions(emptyList())
        _members.value = emptyList()
        _queuedByByTrackId.value = emptyMap()
    }

    fun updateSession(session: PartySessionDocument) {
        snapshot.set(session)
        _members.value = session.members
        val labels = session.members.flatMap { m ->
            listOf(m.memberId to m.label, m.username to m.label)
        }.toMap()
        _queuedByByTrackId.value = session.queue.mapNotNull { entry ->
            val by = entry.queuedBy?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            entry.trackId to (labels[by] ?: by)
        }.toMap()
    }

    /** Replace the full suggestion log (GET resync). */
    fun replaceSuggestions(list: List<PartySuggestion>) {
        publishSuggestions(list)
    }

    /** Queue a pending suggestion; replaces any prior pending from the same guest. */
    fun offerSuggestion(suggestion: PartySuggestion) {
        if (!suggestion.isPending) {
            markSuggestionStatus(suggestion.id, suggestion.status, suggestion.action)
            return
        }
        val withoutSameGuest = _suggestions.value.filterNot {
            it.id == suggestion.id ||
                (
                    it.isPending &&
                        suggestion.suggestedByMemberId.isNotBlank() &&
                        it.suggestedByMemberId == suggestion.suggestedByMemberId
                    )
        }
        publishSuggestions(withoutSameGuest + suggestion)
    }

    fun markSuggestionStatus(suggestionId: String, status: String, action: String = "") {
        publishSuggestions(
            _suggestions.value.map { sug ->
                if (sug.id == suggestionId) {
                    sug.copy(status = status, action = action.ifBlank { sug.action })
                } else {
                    sug
                }
            },
        )
    }

    fun removeSuggestion(suggestionId: String) {
        publishSuggestions(_suggestions.value.filterNot { it.id == suggestionId })
    }

    fun clearPendingSuggestions() {
        publishSuggestions(_suggestions.value.filterNot { it.isPending })
    }

    private fun publishSuggestions(list: List<PartySuggestion>) {
        _suggestions.value = list
        _pendingSuggestions.value = list.filter { it.isPending }
        _resolvedSuggestions.value = list.filterNot { it.isPending }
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
