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
}
