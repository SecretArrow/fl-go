package com.secretarrow.flgo.work

import android.content.Context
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
 * Ecosystem announcement watch (periodic 6h, connected): refreshes the docs /
 * releases / faucet sources through [AnnouncementRepository.refresh] and posts
 * one alert (alerts channel, fl://airdrop) when new items arrived, the
 * announcement pref is on and quiet hours allow it. A failed refresh is
 * tolerated — the next run retries.
 */
@HiltWorker
class AnnouncementWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val announcementRepo: AnnouncementRepository,
        private val settingsRepo: SettingsRepository,
        private val notifier: Notifier,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            val prefs =
                runCatching { settingsRepo.settings.first().notifications }.getOrNull()
                    ?: return Result.success()
            val newCount = runCatching { announcementRepo.refresh() }.getOrDefault(0)
            if (newCount > 0 && !NotificationTiming.isQuietHours(prefs)) {
                notifier.postAnnouncements(enabled = prefs.announcementAlerts, count = newCount)
            }
            return Result.success()
        }

        companion object {
            const val UNIQUE_NAME = "announcement_watch"
        }
    }
