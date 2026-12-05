package com.lucasdss.ftpmusic.app.data.db

/**
 * Shared SplashRouter + [MetadataSyncWorker.start] predicate for incomplete track drain.
 * Ghost-album counts are diagnostic only — not part of this gate.
 *
 * [MetadataSyncWorker.SYNC_OUTCOME_ERROR] stays incomplete when a prior drain stamp
 * is still set: a failed run can replace albums and then record error without
 * clearing [MetadataSyncWorker.PREF_LAST_DRAIN_COMPLETE_MS]. The next [MetadataSyncWorker.start]
 * must FULL-heal that catalog.
 */
object LibraryDrainState {
    fun isDrainIncomplete(lastDrainCompleteMs: Long, lastOutcome: String?): Boolean =
        lastDrainCompleteMs <= 0L ||
            lastOutcome == MetadataSyncWorker.SYNC_OUTCOME_SOFT_STOPPED ||
            lastOutcome == MetadataSyncWorker.SYNC_OUTCOME_ERROR
}
