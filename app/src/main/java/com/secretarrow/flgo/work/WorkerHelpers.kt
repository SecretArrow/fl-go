package com.secretarrow.flgo.work

import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.notifications.NotificationTiming
import com.secretarrow.flgo.core.notifications.Notifier
import com.secretarrow.flgo.core.util.Formatters
import kotlinx.coroutines.flow.first

/** Days before the snapshot window when the alert starts firing. */
internal const val SNAPSHOT_ALERT_WINDOW_DAYS = 30L

/**
 * Posts the "snapshot approaching" alert when the window is near. Uses the
 * stable notification id so repeated posts replace (never stack) the alert.
 */
internal suspend fun maybePostSnapshotAlert(
    settingsRepo: SettingsRepository,
    notifier: Notifier,
) {
    val prefs = runCatching { settingsRepo.settings.first().notifications }.getOrNull() ?: return
    if (!prefs.snapshotAlertsEnabled) return
    if (NotificationTiming.isQuietHours(prefs)) return
    val daysLeft = Formatters.daysUntil(Formatters.snapshotTargetEpochMs)
    if (daysLeft in 0..SNAPSHOT_ALERT_WINDOW_DAYS) {
        notifier.postSnapshotAlert(enabled = true, daysLeft = daysLeft)
    }
}
