package com.lucasdss.ftpmusic.app.party

import org.json.JSONArray
import org.json.JSONObject

internal object PartyJson {
    fun parseHealth(raw: String): PartyHealth {
        val o = JSONObject(raw)
        val caps = mutableListOf<String>()
        val arr = o.optJSONArray("capabilities")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val c = arr.optString(i).trim()
                if (c.isNotEmpty()) caps += c
            }
        }
        return PartyHealth(
            ok = o.optBoolean("ok", false),
            ndReachable = o.optBoolean("ndReachable", false),
            push = o.optString("push", "sse"),
            protocolVersion = o.optInt("protocolVersion", 0),
            version = o.optString("version", ""),
            build = o.optString("build", ""),
            capabilities = caps,
        )
    }

    fun parseCreate(raw: String): PartyCreateResult {
        val o = JSONObject(raw)
        val session = parseSession(o.getJSONObject("session"))
        return PartyCreateResult(
            session = session.copy(spaUrl = o.optString("spaUrl", session.spaUrl)),
            memberToken = o.getString("memberToken"),
            memberId = o.getString("memberId"),
            spaUrl = o.optString("spaUrl", ""),
            eventsUrl = o.optString("eventsUrl", ""),
        )
    }

    fun parseSession(o: JSONObject): PartySessionDocument {
        val queue = mutableListOf<PartyQueueEntry>()
        val arr = o.optJSONArray("queue") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            queue += PartyQueueEntry(
                entryId = e.optString("entryId"),
                trackId = e.optString("trackId"),
                title = e.optString("title"),
                artist = e.optString("artist"),
                coverId = e.optString("coverId"),
                duration = e.optInt("duration"),
                band = e.optString("band", "CONTEXT"),
                queuedBy = e.optString("queuedBy").ifBlank { null },
            )
        }
        val t = o.optJSONObject("transport") ?: JSONObject()
        return PartySessionDocument(
            id = o.getString("id"),
            joinCode = o.optString("joinCode"),
            revision = o.optLong("revision"),
            queue = queue,
            transport = parseTransport(t),
            spaUrl = o.optString("spaUrl", ""),
            listeningMode = PartyListeningMode.fromWire(o.optString("listeningMode", "")),
            members = parseMembers(o.optJSONArray("members")),
        )
    }

    fun parseProjection(raw: String): PartyProjectionEvent {
        val o = JSONObject(raw)
        return PartyProjectionEvent(
            positionMs = if (o.has("positionMs") && !o.isNull("positionMs")) o.optLong("positionMs") else null,
            state = o.optString("state"),
            trackId = o.optString("trackId"),
            entryId = o.optString("entryId"),
            updatedAt = o.optString("updatedAt"),
        )
    }

    private fun parseMembers(arr: JSONArray?): List<PartyMember> {
        if (arr == null) return emptyList()
        val out = mutableListOf<PartyMember>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val memberId = m.optString("memberId")
            if (memberId.isBlank()) continue
            out += PartyMember(
                memberId = memberId,
                username = m.optString("username"),
                displayName = m.optString("displayName"),
                role = m.optString("role", "guest"),
                joinedAt = m.optString("joinedAt"),
            )
        }
        return out
    }

    private fun parseMember(o: JSONObject): PartyMember? {
        val memberId = o.optString("memberId")
        if (memberId.isBlank()) return null
        return PartyMember(
            memberId = memberId,
            username = o.optString("username"),
            displayName = o.optString("displayName"),
            role = o.optString("role", "guest"),
            joinedAt = o.optString("joinedAt"),
        )
    }

    fun createSessionBody(
        displayName: String,
        seedTrackIds: List<String>,
        seedStartIndex: Int,
        seedPositionMs: Long,
        seedPlaying: Boolean,
        listeningMode: PartyListeningMode,
    ): String = JSONObject()
        .put("displayName", displayName)
        .put("listeningMode", listeningMode.wire)
        .apply {
            if (seedTrackIds.isNotEmpty()) {
                put("seedTrackIds", JSONArray(seedTrackIds))
                put("seedStartIndex", seedStartIndex.coerceAtLeast(0))
                put("seedPositionMs", seedPositionMs.coerceAtLeast(0L))
                put("seedPlaying", seedPlaying)
            }
        }
        .toString()

    fun sessionFromWelcomeOrDelta(data: String): PartySessionDocument? {
        val o = JSONObject(data)
        val session = o.optJSONObject("session") ?: return null
        return parseSession(session)
    }

    /**
     * protocolVersion ≥ 2 compact delta: prefer embedded session (escape hatch),
     * else apply `changes` when revision is exactly local+1.
     * Returns null when the client should GET a full snapshot.
     */
    fun applyCompactDelta(
        previous: PartySessionDocument?,
        data: String,
    ): PartySessionDocument? {
        val o = JSONObject(data)
        o.optJSONObject("session")?.let { return parseSession(it) }
        if (previous == null) return null
        val revision = o.optLong("revision", -1L)
        if (revision != previous.revision + 1L) return null
        val changes = o.optJSONArray("changes") ?: return null
        if (changes.length() == 0) return null
        var next = previous.copy(revision = revision)
        for (i in 0 until changes.length()) {
            val ch = changes.optJSONObject(i) ?: return null
            next = applyChange(next, ch) ?: return null
        }
        return next
    }

    private fun applyChange(session: PartySessionDocument, ch: JSONObject): PartySessionDocument? {
        return when (ch.optString("type")) {
            "queue_add" -> {
                val data = ch.optJSONObject("data") ?: return null
                val entry = parseQueueEntry(data) ?: return null
                // Compact v2 requires insert index (PRIORITY may mid-insert).
                if (!data.has("index")) return null
                val index = data.optInt("index", -1)
                if (index < 0) return null
                val queue = session.queue.toMutableList()
                val existing = queue.indexOfFirst { it.entryId == entry.entryId }
                if (existing >= 0) {
                    queue[existing] = entry
                } else {
                    queue.add(index.coerceAtMost(queue.size), entry)
                }
                session.copy(queue = queue)
            }
            "queue_remove" -> {
                val entryId = ch.optJSONObject("data")?.optString("entryId").orEmpty()
                if (entryId.isBlank()) return null
                session.copy(queue = session.queue.filterNot { it.entryId == entryId })
            }
            "queue_move" -> {
                val data = ch.optJSONObject("data") ?: return null
                val entryId = data.optString("entryId")
                val toIndex = data.optInt("toIndex", -1)
                if (entryId.isBlank() || toIndex < 0) return null
                val queue = session.queue.toMutableList()
                val from = queue.indexOfFirst { it.entryId == entryId }
                if (from < 0) return null
                val item = queue.removeAt(from)
                val to = toIndex.coerceAtMost(queue.size)
                queue.add(to, item)
                session.copy(queue = queue)
            }
            "transport" -> {
                val t = ch.optJSONObject("data") ?: return null
                session.copy(transport = parseTransport(t))
            }
            "member_joined" -> {
                val data = ch.optJSONObject("data") ?: return null
                val member = parseMember(data) ?: return null
                val without = session.members.filterNot { it.memberId == member.memberId }
                session.copy(members = without + member)
            }
            "member_kicked" -> {
                val memberId = ch.optJSONObject("data")?.optString("memberId").orEmpty()
                if (memberId.isBlank()) return null
                session.copy(members = session.members.filterNot { it.memberId == memberId })
            }
            // Permissions / playback node not needed on Android host UI.
            "permissions", "playback_node" -> session
            else -> null
        }
    }

    private fun parseQueueEntry(e: JSONObject): PartyQueueEntry? {
        val entryId = e.optString("entryId")
        val trackId = e.optString("trackId")
        if (entryId.isBlank() || trackId.isBlank()) return null
        return PartyQueueEntry(
            entryId = entryId,
            trackId = trackId,
            title = e.optString("title"),
            artist = e.optString("artist"),
            coverId = e.optString("coverId"),
            duration = e.optInt("duration"),
            band = e.optString("band", "CONTEXT"),
            queuedBy = e.optString("queuedBy").ifBlank { null },
        )
    }

    private fun parseTransport(t: JSONObject): PartyTransport =
        PartyTransport(
            state = t.optString("state", "stopped"),
            trackId = t.optString("trackId"),
            entryId = t.optString("entryId"),
            positionMs = t.optLong("positionMs"),
            updatedAt = t.optString("updatedAt"),
            volume = if (t.has("volume") && !t.isNull("volume")) {
                t.optDouble("volume").toFloat().coerceIn(0f, 1f)
            } else {
                null
            },
        )

    fun parseSuggestion(raw: String): PartySuggestion = parseSuggestion(JSONObject(raw))

    fun parseSuggestion(o: JSONObject): PartySuggestion =
        PartySuggestion(
            id = o.getString("id"),
            trackId = o.optString("trackId"),
            title = o.optString("title"),
            artist = o.optString("artist"),
            coverId = o.optString("coverId"),
            duration = o.optInt("duration"),
            suggestedByMemberId = o.optString("suggestedByMemberId"),
            suggestedByName = o.optString("suggestedByName"),
            status = o.optString("status", "pending"),
            action = o.optString("action"),
            kind = o.optString("kind", "track").ifBlank { "track" },
            albumId = o.optString("albumId"),
            trackCount = o.optInt("trackCount"),
        )

    fun parseSuggestionsList(raw: String): List<PartySuggestion> {
        val o = JSONObject(raw)
        val arr = o.optJSONArray("suggestions") ?: JSONArray()
        val out = mutableListOf<PartySuggestion>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            out += parseSuggestion(item)
        }
        return out
    }

    fun parseHistoryList(raw: String): List<PartyHistorySummary> {
        val o = JSONObject(raw)
        val arr = o.optJSONArray("items") ?: JSONArray()
        val out = mutableListOf<PartyHistorySummary>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            out += parseHistorySummary(item)
        }
        return out
    }

    fun parseHistoryDetail(raw: String): PartyHistoryDetail {
        val o = JSONObject(raw)
        val summary = parseHistorySummary(o)
        val playedArr = o.optJSONArray("played") ?: JSONArray()
        val played = mutableListOf<PartyPlayedTrack>()
        for (i in 0 until playedArr.length()) {
            val p = playedArr.optJSONObject(i) ?: continue
            played += PartyPlayedTrack(
                id = p.optString("id"),
                trackId = p.optString("trackId"),
                entryId = p.optString("entryId"),
                title = p.optString("title"),
                artist = p.optString("artist"),
                coverId = p.optString("coverId"),
                duration = p.optInt("duration"),
                startedAt = p.optString("startedAt"),
                endedAt = p.optString("endedAt"),
            )
        }
        val sugArr = o.optJSONArray("suggestions") ?: JSONArray()
        val suggestions = mutableListOf<PartySuggestion>()
        for (i in 0 until sugArr.length()) {
            val s = sugArr.optJSONObject(i) ?: continue
            suggestions += parseSuggestion(s)
        }
        return PartyHistoryDetail(
            summary = summary,
            members = parseMembers(o.optJSONArray("members")),
            played = played,
            suggestions = suggestions,
        )
    }

    private fun parseHistorySummary(o: JSONObject): PartyHistorySummary =
        PartyHistorySummary(
            id = o.getString("id"),
            sessionId = o.optString("sessionId"),
            hostUser = o.optString("hostUser"),
            joinCode = o.optString("joinCode"),
            listeningMode = PartyListeningMode.fromWire(o.optString("listeningMode", "")),
            startedAt = o.optString("startedAt"),
            endedAt = o.optString("endedAt"),
            endReason = o.optString("endReason"),
            memberCount = o.optInt("memberCount"),
            playedCount = o.optInt("playedCount"),
            suggestCount = o.optInt("suggestCount"),
        )

    fun parseResolveResponse(raw: String): PartySessionDocument? {
        val o = JSONObject(raw)
        val session = o.optJSONObject("session") ?: return null
        return parseSession(session)
    }
}
