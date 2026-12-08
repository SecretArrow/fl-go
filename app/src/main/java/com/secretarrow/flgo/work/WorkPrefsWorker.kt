package com.secretarrow.flgo.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first

/**
 * One-time start-up pass enqueued by [SyncScheduler.scheduleAll] with REPLACE,
 * so every app start runs it once: it applies the persisted notification prefs
 * on top of the start-up defaults. Without it the defaults (6h/12h/24h
 * periodic cadence, 9:00 reminder, KEEP policy) would silently override what
 * the user configured in Settings — a 48h cadence or a disabled reminder would
 * only take effect again after the next settings change.
 *
 * Runs as soon as WorkManager is initialized (typically seconds after process
 * start); until then the workers self-gate on the same prefs at run time, so a
 * delayed pass never produces a wrong user-visible notification.
 */
@HiltWorker
class WorkPrefsWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val settingsRepo: SettingsRepository,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            val prefs =
                runSuspendCatching { settingsRepo.settings.first().notifications }.getOrNull()
                    ?: return Result.success()
            SyncScheduler.applyReminderCadence(applicationContext, prefs.reminderFrequencyHours)
            SyncScheduler.scheduleDailyReminder(applicationContext, prefs.dailyReminderEnabled, prefs.reminderHour, prefs.reminderMinute)
            return Result.success()
        }

        companion object {
            const val UNIQUE_NAME = "work_prefs_apply"
        }
    }
