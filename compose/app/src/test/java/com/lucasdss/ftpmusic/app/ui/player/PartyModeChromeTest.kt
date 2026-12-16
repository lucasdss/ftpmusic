package com.lucasdss.ftpmusic.app.ui.player

import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import com.lucasdss.ftpmusic.app.ui.FtpColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyModeChromeTest {

    @Test
    fun `HostSpeaker uses theme primary speaker chrome`() {
        assertEquals(
            FtpColors.Classic.primary,
            PartyModeChrome.accent(PartyListeningMode.HostSpeaker),
        )
        assertEquals(
            FtpColors.Futuristic.primary,
            PartyModeChrome.accent(PartyListeningMode.HostSpeaker, FtpColors.Futuristic),
        )
        assertEquals(PartyModeChrome.IconKind.Speaker, PartyModeChrome.iconKind(PartyListeningMode.HostSpeaker))
    }

    @Test
    fun `ListenAlong uses theme secondary headphones chrome`() {
        assertEquals(
            FtpColors.Classic.secondary,
            PartyModeChrome.accent(PartyListeningMode.ListenAlong),
        )
        assertEquals(
            FtpColors.Futuristic.secondary,
            PartyModeChrome.accent(PartyListeningMode.ListenAlong, FtpColors.Futuristic),
        )
        assertEquals(
            PartyModeChrome.IconKind.Headphones,
            PartyModeChrome.iconKind(PartyListeningMode.ListenAlong),
        )
    }

    @Test
    fun `liveBannerText includes mode and optional join code`() {
        assertEquals(
            "Party live · Shared speaker",
            PartyModeChrome.liveBannerText("Party live", "Shared speaker", null),
        )
        assertEquals(
            "Party live · Listen along · Code abcd",
            PartyModeChrome.liveBannerText("Party live", "Listen along", "Code abcd"),
        )
        assertTrue(
            PartyModeChrome.liveBannerText("Party live", "Shared speaker", "").let {
                !it.contains("· ·") && it.endsWith("Shared speaker")
            },
        )
    }
}
