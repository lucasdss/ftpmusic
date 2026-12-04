package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.party.PartyHostState
import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPartyBrowseTest {

    @Test
    fun `idle children are two start modes`() {
        val kids = AutoPartyBrowse.children(PartyHostState())
        assertEquals(2, kids.size)
        assertEquals(AutoBrowseIds.PARTY_START_LISTEN_ALONG, kids[0].mediaId)
        assertEquals(AutoBrowseIds.PARTY_START_HOST_SPEAKER, kids[1].mediaId)
        assertTrue(kids[0].mediaMetadata.isPlayable == true)
        assertFalse(kids[0].mediaMetadata.isBrowsable == true)
    }

    @Test
    fun `active children show join code`() {
        val kids = AutoPartyBrowse.children(
            PartyHostState(
                active = true,
                joinCode = "aabbccddee",
                listeningMode = PartyListeningMode.ListenAlong,
            ),
        )
        assertEquals(1, kids.size)
        assertEquals(AutoBrowseIds.PARTY_ACTIVE_INFO, kids[0].mediaId)
        assertEquals("Join code aabbccddee", kids[0].mediaMetadata.title.toString())
        assertEquals("Listen along", kids[0].mediaMetadata.artist.toString())
        assertFalse(kids[0].mediaMetadata.isPlayable == true)
    }

    @Test
    fun `starting without code shows wait title`() {
        val item = AutoPartyBrowse.item(
            AutoBrowseIds.PARTY_ACTIVE_INFO,
            PartyHostState(starting = true),
        )!!
        assertEquals("Starting party…", item.mediaMetadata.title.toString())
    }

    @Test
    fun `modeForStartMediaId maps both modes`() {
        assertEquals(
            PartyListeningMode.ListenAlong,
            AutoPartyBrowse.modeForStartMediaId(AutoBrowseIds.PARTY_START_LISTEN_ALONG),
        )
        assertEquals(
            PartyListeningMode.HostSpeaker,
            AutoPartyBrowse.modeForStartMediaId(AutoBrowseIds.PARTY_START_HOST_SPEAKER),
        )
        assertNull(AutoPartyBrowse.modeForStartMediaId(AutoBrowseIds.PARTY))
    }

    @Test
    fun `party folder subtitle reflects state`() {
        assertEquals(
            "Start a party",
            AutoPartyBrowse.partyFolder(PartyHostState()).mediaMetadata.artist.toString(),
        )
        assertEquals(
            "Code deadbeef01",
            AutoPartyBrowse.partyFolder(
                PartyHostState(active = true, joinCode = "deadbeef01"),
            ).mediaMetadata.artist.toString(),
        )
    }
}
