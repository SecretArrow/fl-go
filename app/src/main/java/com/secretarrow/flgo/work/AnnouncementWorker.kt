package com.secretarrow.flgo.work

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.secretarrow.flgo.core.data.repo.AnnouncementRepository
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.notifications.NotificationTiming
import com.secretarrow.flgo.core.notifications.Notifier
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first

/**
 * DataStore-backed parking spot for announcement alerts silenced by quiet
 * hours. [AnnouncementWorker] persists the skipped alert count here and
 * delivers it on the first run outside the quiet window — a refresh that lands
 * inside quiet hours is never lost (the repository has already persisted and
 * marked the rows seen, so without this marker the alert would be gone).
 */
object PendingAnnouncementAlerts {
    private val KEY_COUNT = intPreferencesKey("announcement_pending_alert_count")

    /** Parks [count] alerts on top of any pending ones (no-op for non-positive counts). */
    suspend fun add(
        dataStore: DataStore<Preferences>,
        count: Int,
    ) {
        if (count <= 0) return
        runSuspendCatching {
            dataStore.edit { prefs -> prefs[KEY_COUNT] = (prefs[KEY_COUNT] ?: 0) + count }
        }
    }

    /** Returns the parked count and clears it (0 when nothing is parked or the store fails). */
    suspend fun take(dataStore: DataStore<Preferences>): Int {
        val stored = runSuspendCatching { dataStore.data.first()[KEY_COUNT] }.getOrNull() ?: return 0
        if (stored > 0) {
            runSuspendCatching { dataStore.edit { prefs -> prefs.remove(KEY_COUNT) } }
        }
        return stored
    }
}

/**
 * Ecosystem announcement watch (periodic, connected): refreshes the docs /
 * releases / faucet sources through [AnnouncementRepository.refresh] and posts
 * one alert (alerts channel, fl://airdrop) when new items arrived, the
 * announcement pref is on and quiet hours allow it. A refresh that lands
 * inside quiet hours parks its alert count in [PendingAnnouncementAlerts]; the
 * next run outside quiet hours posts the parked count together with any fresh
 * items. A failed refresh is tolerated — the next run retries.
 */
@HiltWorker
class AnnouncementWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val announcementRepo: AnnouncementRepository,
        private val settingsRepo: SettingsRepository,
        private val dataStore: DataStore<Preferences>,
        private val notifier: Notifier,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            val prefs =
                runCatching { settingsRepo.settings.first().notifications }.getOrNull()
                    ?: return Result.success()
            val newCount = runSuspendCatching { announcementRepo.refresh() }.getOrDefault(0)
            if (NotificationTiming.isQuietHours(prefs)) {
                PendingAnnouncementAlerts.add(dataStore, newCount)
                return Result.success()
            }
            val count = newCount + PendingAnnouncementAlerts.take(dataStore)
            if (count > 0) {
                notifier.postAnnouncements(enabled = prefs.announcementAlerts, count = count)
            }
            return Result.success()
        }

        companion object {
            const val UNIQUE_NAME = "announcement_watch"
        }
    }
