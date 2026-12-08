package com.secretarrow.flgo.work

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Settings-side seam over the WorkManager schedulers: lets [SettingsViewModel]
 * re-apply the notification prefs (daily reminder time / on-off, reminder
 * cadence) without depending on android Context, WorkManager or the
 * [SyncScheduler] object — tests inject a recording fake instead.
 */
interface WorkScheduler {
    /**
     * (Re-)schedules the unique daily reminder work at the configured hour:minute; a
     * disabled reminder cancels the unique work entirely (nothing is
     * resurrected by the app-start enqueue).
     */
    fun scheduleDailyReminder(
        enabled: Boolean,
        hour: Int,
        minute: Int,
    )

    /**
     * Re-enqueues the reminder-cadence-driven periodic jobs (balance sync,
     * announcement monitor, claim reconcile) with the [hours] cadence chosen
     * in Settings. Semantics and clamps: [SyncScheduler.applyReminderCadence].
     */
    fun applyReminderCadence(hours: Int)
}

/** Production [WorkScheduler] delegating to the [SyncScheduler] object. */
@Singleton
class DefaultWorkScheduler
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : WorkScheduler {
        override fun scheduleDailyReminder(
            enabled: Boolean,
            hour: Int,
            minute: Int,
        ) {
            SyncScheduler.scheduleDailyReminder(context, enabled, hour, minute)
        }

        override fun applyReminderCadence(hours: Int) {
            SyncScheduler.applyReminderCadence(context, hours)
        }
    }

@Module
@InstallIn(SingletonComponent::class)
abstract class WorkSchedulerModule {
    @Binds
    @Singleton
    abstract fun bindWorkScheduler(impl: DefaultWorkScheduler): WorkScheduler
}
