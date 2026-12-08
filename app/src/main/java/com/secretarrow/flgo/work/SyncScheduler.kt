package com.secretarrow.flgo.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/** Tightest reminder cadence offered by the settings chips (hours). */
internal const val MIN_REMINDER_CADENCE_HOURS = 6

/** Loosest reminder cadence offered by the settings chips (hours). */
internal const val MAX_REMINDER_CADENCE_HOURS = 48

/**
 * Ceiling for the freshness-critical monitors ([AnnouncementWorker],
 * [ClaimReconcileWorker]): a sparse reminder cadence must never slow
 * announcement detection or unknown-claim reconciliation beyond half a day.
 */
internal const val MONITOR_CADENCE_MAX_HOURS = 12

/**
 * [BalanceSyncWorker] period for the chosen reminder cadence. Out-of-range
 * values (the slider persists any 1..72 preference) are clamped to the chip
 * range 6..48.
 */
internal fun reminderCadenceHours(hours: Int): Int =
    hours.coerceIn(MIN_REMINDER_CADENCE_HOURS, MAX_REMINDER_CADENCE_HOURS)

/**
 * Period for the announcement monitor and the claim reconciler under the
 * chosen reminder cadence, clamped to at most [MONITOR_CADENCE_MAX_HOURS]:
 * only cadences of 6h or 12h change these jobs, a sparser choice is ignored
 * for them on purpose (freshness beats sparseness for monitoring).
 */
internal fun monitorCadenceHours(hours: Int): Int =
    reminderCadenceHours(hours).coerceAtMost(MONITOR_CADENCE_MAX_HOURS)

/** Network constraint shared by every network-bound job in this package. */
internal fun connectedConstraint(): Constraints =
    Constraints
        .Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

/**
 * Delay until the next occurrence of hour:minute (local time); rolls over to
 * the next day when the moment has already passed today.
 */
internal fun nextReminderDelay(
    hour: Int,
    minute: Int,
    now: LocalDateTime,
): Duration {
    var nextRun = now.toLocalDate().atTime(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
    if (!nextRun.isAfter(now)) nextRun = nextRun.plusDays(1)
    return Duration.between(now, nextRun)
}

/**
 * Central WorkManager scheduling. Every job is unique periodic work, so calling
 * [scheduleAll] repeatedly (e.g. on every app start) never stacks duplicates.
 *
 * - BalanceSyncWorker: every 6h, requires a connection (UPDATE policy);
 * - StatsSyncWorker: every 12h, requires a connection (UPDATE policy);
 * - OpportunityWorker: every 12h, connected, opt-in (no-ops when disabled);
 * - AnnouncementWorker: every 6h, connected (UPDATE policy);
 * - ClaimReconcileWorker: every 6h, connected (UPDATE policy);
 * - FaucetCooldownWorker: every 24h, connected (UPDATE policy);
 * - DailyReminderWorker: every 24h with an initial delay to the next reminder
 *   hour. scheduleAll enqueues the default 9:00 slot with KEEP so a time
 *   configured in Settings survives restarts; the settings screen reschedules
 *   through [scheduleDailyReminder] / [cancelDailyReminder] on change.
 *
 * After these defaults, [scheduleAll] enqueues the one-time
 * [WorkPrefsWorker] (REPLACE) which applies the persisted notification prefs —
 * the reminder cadence via [applyReminderCadence] and the daily reminder time /
 * on-off state via [scheduleDailyReminder] — so the stored settings win over
 * the start-up defaults within seconds of every app start.
 *
 * One-time faucet follow-ups are NOT scheduled here: the unique
 * "faucet-ready-check" ([FaucetReadyWorker]) and "faucet-reconcile-once"
 * ([ClaimReconcileWorker]) passes are enqueued on demand by
 * [FaucetRetrySchedulerImpl].
 */
object SyncScheduler {
    fun scheduleAll(context: Context) {
        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniquePeriodicWork(
            BalanceSyncWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<BalanceSyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(connectedConstraint())
                .build(),
        )
        workManager.enqueueUniquePeriodicWork(
            OpportunityWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<OpportunityWorker>(12, TimeUnit.HOURS)
                .setConstraints(connectedConstraint())
                .build(),
        )
        workManager.enqueueUniquePeriodicWork(
            StatsSyncWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<StatsSyncWorker>(12, TimeUnit.HOURS)
                .setConstraints(connectedConstraint())
                .build(),
        )
        workManager.enqueueUniquePeriodicWork(
            AnnouncementWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<AnnouncementWorker>(6, TimeUnit.HOURS)
                .setConstraints(connectedConstraint())
                .build(),
        )
        workManager.enqueueUniquePeriodicWork(
            ClaimReconcileWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<ClaimReconcileWorker>(6, TimeUnit.HOURS)
                .setConstraints(connectedConstraint())
                .build(),
        )
        workManager.enqueueUniquePeriodicWork(
            FaucetCooldownWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<FaucetCooldownWorker>(24, TimeUnit.HOURS)
                .setConstraints(connectedConstraint())
                .build(),
        )
        workManager.enqueueUniquePeriodicWork(
            DailyReminderWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            buildDailyReminderRequest(hour = 9, minute = 0),
        )
        workManager.enqueueUniqueWork(
            WorkPrefsWorker.UNIQUE_NAME,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<WorkPrefsWorker>().build(),
        )
    }

    /**
     * (Re-)schedules the daily reminder at the configured hour:minute; cancels the unique
     * work entirely when [enabled] is false, so a disabled reminder is never
     * resurrected by the start-up KEEP enqueue in [scheduleAll].
     */
    fun scheduleDailyReminder(
        context: Context,
        enabled: Boolean,
        hour: Int,
        minute: Int,
    ) {
        if (!enabled) {
            cancelDailyReminder(context)
            return
        }
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            DailyReminderWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
            buildDailyReminderRequest(hour, minute),
        )
    }

    fun cancelDailyReminder(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(DailyReminderWorker.UNIQUE_NAME)
    }

    /**
     * Re-enqueues the cadence-driven periodic jobs with
     * [ExistingPeriodicWorkPolicy.UPDATE] using the reminder cadence the user
     * picked in Settings:
     * - BalanceSyncWorker runs at the chosen cadence (6..48h, clamped);
     * - AnnouncementWorker and ClaimReconcileWorker run at the chosen cadence
     *   clamped to [MONITOR_CADENCE_MAX_HOURS] — monitoring freshness must not
     *   degrade beyond half a day even for a 24h/48h reminder choice.
     * The remaining periodic jobs (stats/opportunity at 12h, faucet cooldown
     * at 24h) are not reminder-cadence driven and keep their fixed periods.
     */
    fun applyReminderCadence(
        context: Context,
        hours: Int,
    ) {
        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniquePeriodicWork(
            BalanceSyncWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            buildBalanceSyncRequest(reminderCadenceHours(hours)),
        )
        val monitorHours = monitorCadenceHours(hours)
        workManager.enqueueUniquePeriodicWork(
            AnnouncementWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            buildAnnouncementRequest(monitorHours),
        )
        workManager.enqueueUniquePeriodicWork(
            ClaimReconcileWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            buildClaimReconcileRequest(monitorHours),
        )
    }

    private fun buildBalanceSyncRequest(hours: Int): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<BalanceSyncWorker>(hours.toLong(), TimeUnit.HOURS)
            .setConstraints(connectedConstraint())
            .build()

    private fun buildAnnouncementRequest(hours: Int): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<AnnouncementWorker>(hours.toLong(), TimeUnit.HOURS)
            .setConstraints(connectedConstraint())
            .build()

    private fun buildClaimReconcileRequest(hours: Int): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<ClaimReconcileWorker>(hours.toLong(), TimeUnit.HOURS)
            .setConstraints(connectedConstraint())
            .build()

    private fun buildDailyReminderRequest(
        hour: Int,
        minute: Int,
    ): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<DailyReminderWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(
                nextReminderDelay(hour, minute, LocalDateTime.now()).toMillis(),
                TimeUnit.MILLISECONDS,
            ).build()
}
