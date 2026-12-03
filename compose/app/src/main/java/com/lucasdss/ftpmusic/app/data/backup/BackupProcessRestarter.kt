package com.lucasdss.ftpmusic.app.data.backup

import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Restarts the app process after a successful DB swap restore.
 * Separated for tests — production exits the process.
 */
interface BackupProcessRestarter {
    /** Null if a restart can be started; otherwise an error message. */
    fun ensureCanRestart(context: Context): String?

    /**
     * @return null on success (process exiting or test double finished),
     * or an error message if restart cannot be started.
     */
    fun restart(context: Context): String?

    /**
     * Last resort after DB file swap when [restart] cannot complete.
     * Must not return in production — a live process over a closed/replaced Room is unsafe.
     */
    fun forceExitAfterDbSwap()
}

@Singleton
class DefaultBackupProcessRestarter @Inject constructor() : BackupProcessRestarter {
    override fun ensureCanRestart(context: Context): String? {
        context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return "Could not resolve launch intent for restart"
        return null
    }

    override fun restart(context: Context): String? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return "Could not resolve launch intent for restart"
        launch.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP,
        )
        return try {
            context.startActivity(launch)
            forceExitAfterDbSwap()
            null
        } catch (e: Exception) {
            Log.e(TAG, "startActivity for restart failed: ${e.message}", e)
            e.message ?: e.javaClass.simpleName
        }
    }

    override fun forceExitAfterDbSwap() {
        try {
            Process.killProcess(Process.myPid())
        } finally {
            Runtime.getRuntime().exit(0)
        }
    }

    companion object {
        private const val TAG = "ftpmusic-backup"
    }
}
