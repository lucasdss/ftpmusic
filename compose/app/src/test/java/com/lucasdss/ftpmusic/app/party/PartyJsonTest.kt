package com.lucasdss.ftpmusic.app.party

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyJsonTest {
    @Test
    fun parseHealth() {
        val h = PartyJson.parseHealth(
            """{"ok":true,"ndReachable":true,"push":"sse","version":"1","protocolVersion":2}""",
        )
        assertTrue(h.ok)
        assertTrue(h.ndReachable)
        assertEquals("sse", h.push)
        assertEquals(2, h.protocolVersion)
        assertTrue(h.isUsable()) // legacy empty capabilities still unlock party
        assertFalse(h.isLibraryUploadAvailable())
    }

    @Test
    fun parseHealth_withCapabilities() {
        val h = PartyJson.parseHealth(
            """
            {
              "ok":true,"ndReachable":true,"push":"sse","version":"1","protocolVersion":2,
              "build":"abc123","capabilities":["party","party.listen_along","library.upload","library.pair"]
            }
            """.trimIndent(),
        )
        assertEquals("1", h.version)
        assertEquals("abc123", h.build)
        assertEquals(4, h.capabilities.size)
        assertTrue(h.isUsable())
        assertTrue(h.isLibraryUploadAvailable())
        assertTrue(h.hasCapability(PartyHealth.CAP_PARTY))
    }

    @Test
    fun parseHealth_partyCapMissing_notUsable() {
        val h = PartyJson.parseHealth(
            """
            {"ok":true,"ndReachable":true,"push":"sse","version":"1","protocolVersion":2,
             "capabilities":["library.upload"]}
            """.trimIndent(),
        )
        assertFalse(h.isUsable())
        assertTrue(h.isLibraryUploadAvailable())
    }

    @Test
    fun parseHealth_missingProtocolVersion_notUsable() {
        val h = PartyJson.parseHealth("""{"ok":true,"ndReachable":true,"push":"sse","version":"1"}""")
        assertEquals(0, h.protocolVersion)
        assertTrue(h.isProtocolOutdated())
        assertTrue(!h.isUsable())
    }

    @Test
    fun parseHealth_protocolOne_notUsable() {
        val h = PartyJson.parseHealth(
            """{"ok":true,"ndReachable":true,"push":"sse","version":"1","protocolVersion":1}""",
        )
        assertEquals(1, h.protocolVersion)
        assertTrue(h.isProtocolOutdated())
        assertTrue(!h.isUsable())
    }

    @Test
    fun parseCreateAndSession() {
        val raw = """
            {
              "session": {
                "id": "sid",
                "joinCode": "aabbccddee",
                "revision": 2,
                "listeningMode": "listen_along",
                "queue": [{"entryId":"e1","trackId":"t1","title":"Song","artist":"Art","band":"PRIORITY","queuedBy":"alice"}],
                "transport": {"state":"paused","trackId":"t1","entryId":"e1","positionMs":12}
              },
              "memberToken": "tok",
              "memberId": "m1",
              "spaUrl": "/party/aabbccddee",
              "eventsUrl": "/rest/ext/party/sessions/sid/events"
            }
        """.trimIndent()
        val created = PartyJson.parseCreate(raw)
        assertEquals("sid", created.session.id)
        assertEquals("tok", created.memberToken)
        assertEquals("/party/aabbccddee", created.spaUrl)
        assertEquals(1, created.session.queue.size)
        assertEquals("PRIORITY", created.session.queue[0].band)
        assertEquals("alice", created.session.queue[0].queuedBy)
        assertEquals("paused", created.session.transport.state)
        assertEquals(PartyListeningMode.ListenAlong, created.session.listeningMode)
    }

    @Test
    fun parseQueueEntryQueuedByBlankBecomesNull() {
        val s = PartyJson.parseSession(
            JSONObject(
                """{"id":"s","joinCode":"c","revision":1,"queue":[{"entryId":"e1","trackId":"t1","queuedBy":""}],"transport":{"state":"stopped"}}""",
            ),
        )
        assertEquals(null, s.queue[0].queuedBy)
    }

    @Test
    fun parseSessionDefaultsListeningMode() {
        val s = PartyJson.parseSession(
            JSONObject(
                """{"id":"s","joinCode":"c","revision":1,"queue":[],"transport":{"state":"stopped"}}""",
            ),
        )
        assertEquals(PartyListeningMode.HostSpeaker, s.listeningMode)
    }

    @Test
    fun createSessionBodyIncludesListeningMode() {
        val raw = PartyJson.createSessionBody(
            displayName = "Host",
            seedTrackIds = listOf("t1"),
            seedStartIndex = 0,
            seedPositionMs = 10L,
            seedPlaying = true,
            listeningMode = PartyListeningMode.ListenAlong,
        )
        val o = JSONObject(raw)
        assertEquals("listen_along", o.getString("listeningMode"))
        assertEquals("Host", o.getString("displayName"))
        assertEquals(true, o.getBoolean("seedPlaying"))
    }

    @Test
    fun sessionFromWelcome() {
        val data = """
            {"protocolVersion":2,"revision":3,"session":{"id":"s","joinCode":"c","revision":3,"queue":[],"transport":{"state":"stopped"}}}
        """.trimIndent()
        val s = PartyJson.sessionFromWelcomeOrDelta(data)!!
        assertEquals("s", s.id)
        assertEquals(3L, s.revision)
    }

    @Test
    fun applyCompactDeltaQueueAndTransport() {
        val prev = PartySessionDocument(
            id = "s",
            joinCode = "c",
            revision = 3,
            queue = listOf(PartyQueueEntry(entryId = "e1", trackId = "t1")),
            transport = PartyTransport(state = "playing", entryId = "e1", trackId = "t1"),
        )
        val data = """
            {
              "revision": 4,
              "changes": [
                {"type":"queue_add","data":{"entryId":"e2","trackId":"t2","title":"B","band":"PRIORITY","index":1}},
                {"type":"transport","data":{"state":"paused","entryId":"e1","trackId":"t1","positionMs":50}}
              ]
            }
        """.trimIndent()
        val next = PartyJson.applyCompactDelta(prev, data)!!
        assertEquals(4L, next.revision)
        assertEquals(2, next.queue.size)
        assertEquals("e2", next.queue[1].entryId)
        assertEquals("paused", next.transport.state)
        assertEquals(50L, next.transport.positionMs)
    }

    @Test
    fun applyCompactDeltaQueueAddMidIndex() {
        val prev = PartySessionDocument(
            id = "s",
            joinCode = "c",
            revision = 3,
            queue = listOf(
                PartyQueueEntry(entryId = "e0", trackId = "cur"),
                PartyQueueEntry(entryId = "eC", trackId = "later"),
            ),
            transport = PartyTransport(state = "playing", entryId = "e0", trackId = "cur"),
        )
        val data = """
            {
              "revision": 4,
              "changes": [
                {"type":"queue_add","data":{"entryId":"eP","trackId":"p1","band":"PRIORITY","index":1}}
              ]
            }
        """.trimIndent()
        val next = PartyJson.applyCompactDelta(prev, data)!!
        assertEquals(listOf("e0", "eP", "eC"), next.queue.map { it.entryId })
    }

    @Test
    fun applyCompactDeltaQueueAddMissingIndexReturnsNull() {
        val prev = PartySessionDocument(
            id = "s",
            joinCode = "c",
            revision = 3,
            queue = listOf(PartyQueueEntry(entryId = "e1", trackId = "t1")),
            transport = PartyTransport(state = "playing", entryId = "e1", trackId = "t1"),
        )
        val data = """
            {
              "revision": 4,
              "changes": [
                {"type":"queue_add","data":{"entryId":"e2","trackId":"t2","band":"PRIORITY"}}
              ]
            }
        """.trimIndent()
        assertEquals(null, PartyJson.applyCompactDelta(prev, data))
    }

    @Test
    fun applyCompactDeltaSameRevisionReturnsNull() {
        val prev = PartySessionDocument(
            id = "s",
            joinCode = "c",
            revision = 4,
            queue = emptyList(),
            transport = PartyTransport(state = "stopped"),
        )
        // Same-rev SSE echo must not apply; caller treats null as ignore-or-resync.
        val data = """{"revision":4,"changes":[{"type":"transport","data":{"state":"playing"}}]}"""
        assertEquals(null, PartyJson.applyCompactDelta(prev, data))
    }

    @Test
    fun applyCompactDelta_seekOmitsZeroPosition_parsesZeroAndIsPure() {
        val prev = PartySessionDocument(
            id = "s",
            joinCode = "c",
            revision = 3,
            queue = listOf(PartyQueueEntry(entryId = "e1", trackId = "t1")),
            transport = PartyTransport(
                state = "playing",
                entryId = "e1",
                trackId = "t1",
                positionMs = 45_000L,
                volume = 0.8f,
            ),
        )
        // Go omitempty drops positionMs=0; optLong reads missing as 0.
        val data = """
            {"revision":4,"changes":[
              {"type":"transport","data":{"state":"playing","entryId":"e1","trackId":"t1","volume":0.8}}
            ]}
        """.trimIndent()
        val next = PartyJson.applyCompactDelta(prev, data)!!
        assertEquals(0L, next.transport.positionMs)
        assertTrue(PartyApplyPolicy.allowSseCompactDeltaCommandSeek(prev, next))
    }

    @Test
    fun applyCompactDelta_seekOmitsVolume_notPureWhenPrevVolumeSet() {
        val prev = PartySessionDocument(
            id = "s",
            joinCode = "c",
            revision = 3,
            queue = listOf(PartyQueueEntry(entryId = "e1", trackId = "t1")),
            transport = PartyTransport(
                state = "playing",
                entryId = "e1",
                trackId = "t1",
                positionMs = 45_000L,
                volume = 0.8f,
            ),
        )
        val data = """
            {"revision":4,"changes":[
              {"type":"transport","data":{"state":"playing","entryId":"e1","trackId":"t1","positionMs":12000}}
            ]}
        """.trimIndent()
        val next = PartyJson.applyCompactDelta(prev, data)!!
        assertEquals(null, next.transport.volume)
        assertFalse(PartyApplyPolicy.isPurePositionSeek(prev.transport, next.transport))
        assertFalse(PartyApplyPolicy.allowSseCompactDeltaCommandSeek(prev, next))
    }

    @Test
    fun applyCompactDeltaRevisionGapReturnsNull() {
        val prev = PartySessionDocument(
            id = "s",
            joinCode = "c",
            revision = 3,
            queue = emptyList(),
            transport = PartyTransport(state = "stopped"),
        )
        val data = """{"revision":5,"changes":[{"type":"transport","data":{"state":"playing"}}]}"""
        assertEquals(null, PartyJson.applyCompactDelta(prev, data))
    }

    @Test
    fun parseSuggestion() {
        val sug = PartyJson.parseSuggestion(
            """
            {
              "id":"sg1",
              "trackId":"t9",
              "title":"Hello",
              "artist":"World",
              "suggestedByMemberId":"g1",
              "suggestedByName":"Ada",
              "status":"pending"
            }
            """.trimIndent(),
        )
        assertEquals("sg1", sug.id)
        assertEquals("t9", sug.trackId)
        assertEquals("Hello", sug.title)
        assertEquals("Ada", sug.suggestedByName)
        assertEquals("pending", sug.status)
        assertEquals("track", sug.kind)
        assertEquals(false, sug.isAlbum)
    }

    @Test
    fun parseAlbumSuggestion() {
        val sug = PartyJson.parseSuggestion(
            """
            {
              "id":"sg2",
              "kind":"album",
              "trackId":"t1",
              "albumId":"al1",
              "trackCount":12,
              "title":"Debut",
              "artist":"Ada",
              "suggestedByMemberId":"g1",
              "suggestedByName":"Ada",
              "status":"pending"
            }
            """.trimIndent(),
        )
        assertEquals("album", sug.kind)
        assertEquals("al1", sug.albumId)
        assertEquals(12, sug.trackCount)
        assertTrue(sug.isAlbum)
    }

    @Test
    fun parseResolveResponse() {
        val session = PartyJson.parseResolveResponse(
            """
            {
              "session": {
                "id":"sid",
                "joinCode":"c",
                "revision":4,
                "listeningMode":"listen_along",
                "queue":[],
                "transport":{"state":"playing"}
              },
              "resolution":{"suggestionId":"sg1","status":"accepted","action":"add"}
            }
            """.trimIndent(),
        )!!
        assertEquals("sid", session.id)
        assertEquals(4L, session.revision)
        assertEquals(PartyListeningMode.ListenAlong, session.listeningMode)
    }

    @Test
    fun applyCompactDeltaMemberJoinedAndKicked() {
        val prev = PartySessionDocument(
            id = "s",
            joinCode = "c",
            revision = 1,
            queue = emptyList(),
            transport = PartyTransport(state = "stopped"),
            members = listOf(PartyMember(memberId = "h", displayName = "Host", role = "host")),
        )
        val joined = """
            {
              "revision": 2,
              "changes": [
                {"type":"member_joined","data":{"memberId":"g1","displayName":"Ada","role":"guest","username":"guest:abcd","joinedAt":"2026-01-01T00:00:00Z"}}
              ]
            }
        """.trimIndent()
        val afterJoin = PartyJson.applyCompactDelta(prev, joined)!!
        assertEquals(2, afterJoin.members.size)
        assertEquals("Ada", afterJoin.members.last().displayName)
        val kicked = """
            {
              "revision": 3,
              "changes": [
                {"type":"member_kicked","data":{"memberId":"g1"}}
              ]
            }
        """.trimIndent()
        val afterKick = PartyJson.applyCompactDelta(afterJoin, kicked)!!
        assertEquals(1, afterKick.members.size)
        assertEquals("h", afterKick.members.first().memberId)
    }

    @Test
    fun parseSuggestionsListAndHistory() {
        val list = PartyJson.parseSuggestionsList(
            """
            {"suggestions":[
              {"id":"a","trackId":"t1","status":"pending","kind":"track"},
              {"id":"b","trackId":"t2","status":"accepted","action":"add","kind":"track"}
            ]}
            """.trimIndent(),
        )
        assertEquals(2, list.size)
        assertEquals("accepted", list[1].status)
        val history = PartyJson.parseHistoryList(
            """
            {"items":[{"id":"h1","sessionId":"s1","hostUser":"host","joinCode":"abc","listeningMode":"listen_along",
              "startedAt":"2026-01-01T00:00:00Z","endedAt":"2026-01-01T01:00:00Z","endReason":"host_ended",
              "memberCount":2,"playedCount":3,"suggestCount":1}]}
            """.trimIndent(),
        )
        assertEquals(1, history.size)
        assertEquals("h1", history.first().id)
        assertEquals(2, history.first().memberCount)
        val detail = PartyJson.parseHistoryDetail(
            """
            {
              "id":"h1","sessionId":"s1","hostUser":"host","joinCode":"abc","listeningMode":"host_speaker",
              "startedAt":"2026-01-01T00:00:00Z","endedAt":"2026-01-01T01:00:00Z","endReason":"host_ended",
              "memberCount":1,"playedCount":1,"suggestCount":0,
              "members":[{"memberId":"h","displayName":"Host","role":"host"}],
              "played":[{"id":"p1","trackId":"t1","title":"Song","artist":"A","startedAt":"2026-01-01T00:10:00Z"}],
              "suggestions":[]
            }
            """.trimIndent(),
        )
        assertEquals("Host", detail.members.first().label)
        assertEquals("Song", detail.played.first().title)
    }
}
