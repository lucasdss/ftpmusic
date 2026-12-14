package com.lucasdss.ftpmusic.app.ui.library

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.sync.LibrarySyncService
import java.util.concurrent.atomic.AtomicBoolean

/**
 * First-login sync session flag + terminal complete/error notification.
 *
 * Ongoing progress uses the existing [LibrarySyncService] FGS (id 7102) so the
 * user sees one sync notification. This object only posts a one-shot terminal
 * notice after the FGS tears down.
 */
object FirstLoginSyncNotifier {
    /** Distinct from [LibrarySyncService.NOTIFICATION_ID] so FGS remove does not wipe it. */
    const val TERMINAL_NOTIFICATION_ID = 7103

    private val active = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
        LibrarySyncService.ensureChannel(context.applicationContext)
        // Drop the old dual-channel ongoing notification if a prior build left it.
        NotificationManagerCompat.from(context.applicationContext).cancel(1102)
    }

    fun setActive(value: Boolean) {
        active.set(value)
    }

    fun isActive(): Boolean = active.get()

    /** No-op: progress copy lives on the FGS while sync runs. */
    fun onStatus(@Suppress("UNUSED_PARAMETER") status: com.lucasdss.ftpmusic.app.data.db.SyncStatus) = Unit

    fun onComplete(done: FirstSyncBannerState.Done) {
        active.set(false)
        val ctx = appContext ?: return
        val builder = baseBuilder(ctx)
            .setContentTitle(ctx.getString(R.string.sync_banner_notif_complete_title))
            .setContentText(
                ctx.getString(
                    R.string.sync_banner_notif_complete_text,
                    done.albums,
                    done.tracks,
                ),
            )
            .setOngoing(false)
            .setAutoCancel(true)
        notify(ctx, builder)
    }

    fun onError() {
        active.set(false)
        val ctx = appContext ?: return
        val builder = baseBuilder(ctx)
            .setContentTitle(ctx.getString(R.string.sync_banner_notif_error_title))
            .setContentText(ctx.getString(R.string.sync_banner_notif_error_text))
            .setOngoing(false)
            .setAutoCancel(true)
        notify(ctx, builder)
    }

    private fun baseBuilder(ctx: Context): NotificationCompat.Builder {
        val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            ?: Intent().apply { setPackage(ctx.packageName) }
        val pi = PendingIntent.getActivity(
            ctx,
            0,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(ctx, LibrarySyncService.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(pi)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
    }

    private fun notify(ctx: Context, builder: NotificationCompat.Builder) {
        try {
            NotificationManagerCompat.from(ctx).notify(TERMINAL_NOTIFICATION_ID, builder.build())
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS denied — Home banner still works.
        }
    }
}
