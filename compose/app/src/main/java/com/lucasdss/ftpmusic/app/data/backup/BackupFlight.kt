package com.lucasdss.ftpmusic.app.data.backup

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex

/** One export or restore at a time. The lock dies with the process. */
@Singleton
class BackupFlight @Inject constructor() {
    private val mutex = Mutex()

    suspend fun <T> tryWithLock(block: suspend () -> T): T? {
        if (!mutex.tryLock()) return null
        try {
            return block()
        } finally {
            mutex.unlock()
        }
    }
}
