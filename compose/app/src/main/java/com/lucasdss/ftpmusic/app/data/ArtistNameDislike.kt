package com.lucasdss.ftpmusic.app.data

/** Shared artist-name dislike match. Ignore case. Blank names never match. */
object ArtistNameDislike {
    fun matches(name: String?, dislikedNames: Set<String>): Boolean {
        val trimmed = name?.trim().orEmpty()
        if (trimmed.isEmpty() || dislikedNames.isEmpty()) return false
        return dislikedNames.any { it.equals(trimmed, ignoreCase = true) }
    }
}
