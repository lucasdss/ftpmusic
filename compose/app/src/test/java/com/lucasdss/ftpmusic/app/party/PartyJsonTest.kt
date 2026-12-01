package com.lucasdss.ftpmusic.app.party

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyJsonTest {
    @Test
    fun parseHealth() {
        val h = PartyJson.parseHealth("""{"ok":true,"ndReachable":true,"push":"sse","version":"1"}""")
        assertTrue(h.ok)
        assertTrue(h.ndReachable)
        assertEquals("sse", h.push)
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
                "queue": [{"entryId":"e1","trackId":"t1","title":"Song","artist":"Art","band":"PRIORITY"}],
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
        assertEquals("paused", created.session.transport.state)
        assertEquals(PartyListeningMode.ListenAlong, created.session.listeningMode)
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
        val data = """{"protocolVersion":1,"revision":3,"session":{"id":"s","joinCode":"c","revision":3,"queue":[],"transport":{"state":"stopped"}}}"""
        val s = PartyJson.sessionFromWelcomeOrDelta(data)!!
        assertEquals("s", s.id)
        assertEquals(3L, s.revision)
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
}
