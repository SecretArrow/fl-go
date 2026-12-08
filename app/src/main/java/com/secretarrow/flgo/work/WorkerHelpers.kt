package com.secretarrow.flgo.work

import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.notifications.NotificationTiming
import com.secretarrow.flgo.core.notifications.Notifier
import com.secretarrow.flgo.core.util.Formatters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** Days before the snapshot window when the alert starts firing. */
internal const val SNAPSHOT_ALERT_WINDOW_DAYS = 30L

/**
 * [runCatching] for suspend blocks that never swallows [CancellationException]:
 * coroutine cancellation must always propagate to the caller so WorkManager can
 * stop the worker cleanly. Every other throwable is captured in the returned
 * [kotlin.Result] — use this instead of [runCatching] around suspend calls in
 * workers.
 */
suspend inline fun <T> runSuspendCatching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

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
