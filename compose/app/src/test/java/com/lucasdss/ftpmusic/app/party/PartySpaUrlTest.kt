package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertEquals
import org.junit.Test

class PartySpaUrlTest {
    @Test
    fun absoluteSpaUrl_prefixesRelativePath() {
        assertEquals(
            "https://music.example/party/ABC12",
            PartyApiClient.absoluteSpaUrl("/party/ABC12", "https://music.example/"),
        )
        assertEquals(
            "https://music.example/party/ABC12",
            PartyApiClient.absoluteSpaUrl("party/ABC12", "https://music.example"),
        )
    }

    @Test
    fun absoluteSpaUrl_keepsAbsolute() {
        assertEquals(
            "https://cdn.example/party/X",
            PartyApiClient.absoluteSpaUrl("https://cdn.example/party/X", "https://music.example"),
        )
    }

    @Test
    fun absoluteSpaUrl_blankBaseLeavesRelative() {
        assertEquals("/party/ABC12", PartyApiClient.absoluteSpaUrl("/party/ABC12", ""))
    }
}
