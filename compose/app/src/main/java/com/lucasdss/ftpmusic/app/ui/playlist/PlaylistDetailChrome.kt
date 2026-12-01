package com.lucasdss.ftpmusic.app.ui.playlist

/** Overflow / sync / rename chrome — available even for empty playlists. */
object PlaylistDetailChrome {
    fun showOverflowMenu(trackCount: Int): Boolean = true

    fun showPlayShuffle(trackCount: Int): Boolean = trackCount > 0

    /**
     * Owner gate for public/private toggle (ADR-0175).
     * Unset/blank owner is treated as editable (local create before server owner).
     */
    fun showVisibilityAction(owner: String?, username: String): Boolean {
        val o = owner?.trim().orEmpty()
        if (o.isEmpty()) return true
        return o.equals(username.trim(), ignoreCase = true)
    }

    fun visibilityActionLabel(isPublic: Boolean): String =
        if (isPublic) "Make private" else "Make public"

    fun visibilityActionSubtitle(isPublic: Boolean): String =
        if (isPublic) {
            "Only you and shared links can see it"
        } else {
            "Visible to others on this server"
        }

    /** Detail subtitle: track count plus optional Public badge. */
    fun detailSubtitle(trackCount: Int, isPublic: Boolean): String {
        val base = "$trackCount tracks"
        return if (isPublic) "$base · Public" else base
    }
}
