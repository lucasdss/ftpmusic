package com.lucasdss.ftpmusic.app.party

import org.json.JSONArray
import org.json.JSONObject

internal object PartyJson {
    fun parseHealth(raw: String): PartyHealth {
        val o = JSONObject(raw)
        return PartyHealth(
            ok = o.optBoolean("ok", false),
            ndReachable = o.optBoolean("ndReachable", false),
            push = o.optString("push", "sse"),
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
            )
        }
        val t = o.optJSONObject("transport") ?: JSONObject()
        return PartySessionDocument(
            id = o.getString("id"),
            joinCode = o.optString("joinCode"),
            revision = o.optLong("revision"),
            queue = queue,
            transport = PartyTransport(
                state = t.optString("state", "stopped"),
                trackId = t.optString("trackId"),
                entryId = t.optString("entryId"),
                positionMs = t.optLong("positionMs"),
                volume = if (t.has("volume") && !t.isNull("volume")) {
                    t.optDouble("volume").toFloat().coerceIn(0f, 1f)
                } else {
                    null
                },
            ),
            spaUrl = o.optString("spaUrl", ""),
            listeningMode = PartyListeningMode.fromWire(o.optString("listeningMode", "")),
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
            kind = o.optString("kind", "track").ifBlank { "track" },
            albumId = o.optString("albumId"),
            trackCount = o.optInt("trackCount"),
        )

    fun parseResolveResponse(raw: String): PartySessionDocument? {
        val o = JSONObject(raw)
        val session = o.optJSONObject("session") ?: return null
        return parseSession(session)
    }
}
