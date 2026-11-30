package com.lucasdss.ftpmusic.app.party

/**
 * Process-local bridge so [com.lucasdss.ftpmusic.app.playback.MediaActionReceiver]
 * can route party transport without Hilt (mirrors ReactionCommandBridge).
 */
object PartyTransportBridge {
    @Volatile
    var handler: Handler? = null

    fun interface Handler {
        fun onControl(op: Op)
    }

    enum class Op {
        PLAY_PAUSE,
        SKIP_NEXT,
        SKIP_PREV,
    }

    fun dispatch(op: Op): Boolean {
        val h = handler ?: return false
        h.onControl(op)
        return true
    }
}
