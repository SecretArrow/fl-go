package com.secretarrow.flgo.core.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.secretarrow.flgo.MainActivity
import com.secretarrow.flgo.R
import com.secretarrow.flgo.core.util.Formatters
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Notification contract. Implementations must check in-app prefs AND system
 * permission before posting, and reuse stable IDs per logical notification so
 * updates replace (never stack) notifications.
 */
interface Notifier {
    fun ensureChannels()

    fun areNotificationsEnabled(): Boolean

    fun postDailyReminder(
        enabled: Boolean,
        hour: Int,
    )

    fun postFaucetReady(enabled: Boolean)

    fun postSnapshotAlert(
        enabled: Boolean,
        daysLeft: Long,
    )

    fun postAiInsight(enabled: Boolean)

    /**
     * "Your faucet claim window is open" alert for the active wallet
     * (faucet channel, fl://wallet). Posted by the faucet ready worker.
     */
    fun postFaucetReadyWindow(enabled: Boolean) {
        // No-op default: lets hand-written Notifier doubles stay
        // source-compatible while SystemNotifier provides the real posting.
    }

    /**
     * "Auto-claim granted" outcome alert (faucet channel, fl://wallet).
     * [amountFlop] is the granted amount in FLOP.
     */
    fun postFaucetGranted(
        enabled: Boolean,
        amountFlop: Long,
    ) {
        // No-op default: lets hand-written Notifier doubles stay
        // source-compatible while SystemNotifier provides the real posting.
    }

    /** "Auto-claim failed" outcome alert (faucet channel, fl://wallet). */
    fun postFaucetClaimFailed(enabled: Boolean) {
        // No-op default: lets hand-written Notifier doubles stay
        // source-compatible while SystemNotifier provides the real posting.
    }

    /**
     * "N ecosystem updates" alert (alerts channel, fl://airdrop).
     * [count] is the number of newly detected announcements.
     */
    fun postAnnouncements(
        enabled: Boolean,
        count: Int,
    ) {
        // No-op default: lets hand-written Notifier doubles stay
        // source-compatible while SystemNotifier provides the real posting.
    }

    fun cancelAll()
}

/** Stable channel + notification ids. */
object NotifIds {
    const val CHANNEL_REMINDERS = "fl_reminders"
    const val CHANNEL_FAUCET = "fl_faucet"
    const val CHANNEL_ALERTS = "fl_alerts"
    const val CHANNEL_SYNC = "fl_sync"
    const val ID_DAILY = 1001
    const val ID_FAUCET = 1002
    const val ID_SNAPSHOT = 1003
    const val ID_SYNC = 1004
    const val ID_AI_INSIGHT = 1005
    const val ID_FAUCET_READY = 1006
    const val ID_FAUCET_GRANTED = 1007
    const val ID_FAUCET_CLAIM_FAILED = 1008
    const val ID_ANNOUNCEMENTS = 1009
}

/**
 * Default implementation. Uses the compat builder, immutable PendingIntents and
 * deep links back into the right screen (fl://airdrop etc.).
 */
@Singleton
class SystemNotifier
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : Notifier {
        private val manager = NotificationManagerCompat.from(context)

        override fun ensureChannels() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channels =
                    listOf(
                        NotificationChannel(
                            NotifIds.CHANNEL_REMINDERS,
                            context.getString(R.string.channel_reminders),
                            NotificationManager.IMPORTANCE_HIGH,
                        ).apply { description = context.getString(R.string.channel_reminders_desc) },
                        NotificationChannel(
                            NotifIds.CHANNEL_FAUCET,
                            context.getString(R.string.channel_faucet),
                            NotificationManager.IMPORTANCE_DEFAULT,
                        ).apply { description = context.getString(R.string.channel_faucet_desc) },
                        NotificationChannel(
                            NotifIds.CHANNEL_ALERTS,
                            context.getString(R.string.channel_alerts),
                            NotificationManager.IMPORTANCE_HIGH,
                        ).apply { description = context.getString(R.string.channel_alerts_desc) },
                        NotificationChannel(
                            NotifIds.CHANNEL_SYNC,
                            context.getString(R.string.channel_sync),
                            NotificationManager.IMPORTANCE_LOW,
                        ).apply { description = context.getString(R.string.channel_sync_desc) },
                    )
                manager.createNotificationChannels(channels)
            }
        }

        override fun areNotificationsEnabled(): Boolean = manager.areNotificationsEnabled()

        private fun pendingIntent(route: String): PendingIntent {
            val intent =
                Intent(context, MainActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    data = Uri.parse("fl://$route")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            return PendingIntent.getActivity(
                context,
                route.hashCode(),
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        private fun post(
            id: Int,
            channel: String,
            title: String,
            text: String,
            route: String,
        ) {
            // Explicit POST_NOTIFICATIONS gate (Android 13+); areNotificationsEnabled()
            // covers older versions and revoked-channel states.
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            if (!areNotificationsEnabled()) return
            val notification =
                NotificationCompat
                    .Builder(context, channel)
                    .setSmallIcon(R.drawable.ic_stat_fl)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setContentIntent(pendingIntent(route))
                    .setAutoCancel(true)
                    .build()
            runCatching { manager.notify(id, notification) }
        }

        override fun postDailyReminder(
            enabled: Boolean,
            hour: Int,
        ) {
            if (!enabled) return
            post(
                NotifIds.ID_DAILY,
                NotifIds.CHANNEL_REMINDERS,
                context.getString(R.string.notif_daily_title),
                context.getString(R.string.notif_daily_text),
                "airdrop",
            )
        }

        override fun postFaucetReady(enabled: Boolean) {
            if (!enabled) return
            post(
                NotifIds.ID_FAUCET,
                NotifIds.CHANNEL_FAUCET,
                context.getString(R.string.notif_faucet_title),
                context.getString(R.string.notif_faucet_text),
                "wallet",
            )
        }

        override fun postSnapshotAlert(
            enabled: Boolean,
            daysLeft: Long,
        ) {
            if (!enabled) return
            post(
                NotifIds.ID_SNAPSHOT,
                NotifIds.CHANNEL_ALERTS,
                context.getString(R.string.notif_snapshot_title),
                context.getString(R.string.notif_snapshot_text, daysLeft),
                "guide",
            )
        }

        override fun postAiInsight(enabled: Boolean) {
            if (!enabled) return
            post(
                NotifIds.ID_AI_INSIGHT,
                NotifIds.CHANNEL_ALERTS,
                context.getString(R.string.notif_ai_title),
                context.getString(R.string.notif_ai_text),
                "airdrop",
            )
        }

        override fun postFaucetReadyWindow(enabled: Boolean) {
            if (!enabled) return
            post(
                NotifIds.ID_FAUCET_READY,
                NotifIds.CHANNEL_FAUCET,
                context.getString(R.string.notif_faucet_ready_title),
                context.getString(R.string.notif_faucet_ready_text),
                "wallet",
            )
        }

        override fun postFaucetGranted(
            enabled: Boolean,
            amountFlop: Long,
        ) {
            if (!enabled) return
            post(
                NotifIds.ID_FAUCET_GRANTED,
                NotifIds.CHANNEL_FAUCET,
                context.getString(R.string.notif_faucet_granted_title),
                context.getString(R.string.notif_faucet_granted_text, Formatters.formatFlop(amountFlop.toString())),
                "wallet",
            )
        }

        override fun postFaucetClaimFailed(enabled: Boolean) {
            if (!enabled) return
            post(
                NotifIds.ID_FAUCET_CLAIM_FAILED,
                NotifIds.CHANNEL_FAUCET,
                context.getString(R.string.notif_faucet_claim_failed_title),
                context.getString(R.string.notif_faucet_claim_failed_text),
                "wallet",
            )
        }

        override fun postAnnouncements(
            enabled: Boolean,
            count: Int,
        ) {
            if (!enabled) return
            post(
                NotifIds.ID_ANNOUNCEMENTS,
                NotifIds.CHANNEL_ALERTS,
                context.getString(R.string.notif_announcements_title),
                context.getString(R.string.notif_announcements_text, count),
                "airdrop",
            )
        }

        override fun cancelAll() {
            manager.cancelAll()
        }
    }
