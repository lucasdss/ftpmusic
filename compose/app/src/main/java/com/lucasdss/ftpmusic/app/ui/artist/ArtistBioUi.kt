package com.lucasdss.ftpmusic.app.ui.artist

/**
 * Artist About affordance (ADR-0188): show on-art About when bio and/or public
 * rating exist. Full text lives in the sheet — never inline teaser chrome.
 */
object ArtistBioUi {
    fun shouldShowAbout(biography: String?, publicRating: Double?): Boolean {
        if (publicRating != null) return true
        return !biography.isNullOrBlank()
    }
}
