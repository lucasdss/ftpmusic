package com.lucasdss.ftpmusic.app.playback

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

enum class DislikeNoticeKind {
    /** Track or album ban. */
    Mixes,
    Artist,
}

sealed interface DislikeUndo {
    val restoreStar: Boolean

    data class Track(val id: String, override val restoreStar: Boolean) : DislikeUndo
    data class Album(val id: String, override val restoreStar: Boolean) : DislikeUndo
    data class Artist(val id: String, override val restoreStar: Boolean) : DislikeUndo
}

data class DislikeNotice(
    val kind: DislikeNoticeKind,
    val undo: DislikeUndo? = null,
)

/** In-app snackbar events. Notification and Android Auto do not emit. */
@Singleton
class DislikeNoticeBus @Inject constructor() {
    private val _notices = MutableSharedFlow<DislikeNotice>(extraBufferCapacity = 8)
    val notices: SharedFlow<DislikeNotice> = _notices.asSharedFlow()

    fun emit(notice: DislikeNotice) {
        _notices.tryEmit(notice)
    }
}
