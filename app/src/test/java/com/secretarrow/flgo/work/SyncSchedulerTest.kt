package com.secretarrow.flgo.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.secretarrow.flgo.core.data.model.AppSettings
import com.secretarrow.flgo.testing.FakeSettingsRepository
import com.secretarrow.flgo.testing.testNotifications
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.Executor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Scheduling semantics of [SyncScheduler]: the reminder-cadence clamps, the
 * daily-reminder delay computation, and the real WorkManager enqueue paths
 * (unique names, UPDATE replacement, prefs-driven start-up consistency)
 * against a Robolectric test WorkManager.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SyncSchedulerTest {
    private lateinit var context: Context
    private val settingsRepo = FakeSettingsRepository()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // Workers must never be DISPATCHED in these tests (no Hilt factory,
        // no need to run them): the work executor drops every dispatch so the
        // enqueued work stays ENQUEUED deterministically. Internal database
        // tasks use a direct executor so enqueues complete inline.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration
                .Builder()
                .setExecutor(Executor { /* work is never dispatched here */ })
                .setTaskExecutor(Executor { it.run() })
                .build(),
        )
    }

    private fun infosFor(uniqueName: String): List<WorkInfo> = WorkManager.getInstance(context).getWorkInfosForUniqueWork(uniqueName).get()

    /**
     * States of the still-active (enqueued or running) work under [uniqueName].
     * Cancels and replacements leave finished/cancelled rows behind, so tests
     * assert on active states, not raw row counts.
     */
    private fun activeStatesFor(uniqueName: String): List<WorkInfo.State> =
        infosFor(uniqueName)
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
            .map { it.state }

    // ------------------------------------------------------------------
    // Pure cadence / delay computations
    // ------------------------------------------------------------------

    @Test
    fun `reminder cadence clamps to the chip range`() {
        assertEquals(6, reminderCadenceHours(0))
        assertEquals(6, reminderCadenceHours(1))
        assertEquals(12, reminderCadenceHours(12))
        assertEquals(48, reminderCadenceHours(48))
        assertEquals(48, reminderCadenceHours(72))
    }

    @Test
    fun `monitor cadence follows tight choices and caps at half a day`() {
        assertEquals(6, monitorCadenceHours(6))
        assertEquals(12, monitorCadenceHours(12))
        assertEquals(12, monitorCadenceHours(24))
        assertEquals(12, monitorCadenceHours(48))
    }

    @Test
    fun `next reminder delay points at the requested time`() {
        val morning = LocalDateTime.of(2026, 1, 5, 7, 0)
        assertEquals(Duration.ofHours(2).plusMinutes(30), nextReminderDelay(9, 30, morning))
        // Past the requested moment today: roll over to tomorrow.
        val evening = LocalDateTime.of(2026, 1, 5, 10, 0)
        assertEquals(Duration.ofHours(23), nextReminderDelay(9, 0, evening))
    }

    // ------------------------------------------------------------------
    // WorkManager-backed scheduling
    // ------------------------------------------------------------------

    @Test
    fun `applyReminderCadence re-enqueues the cadence-driven jobs`() {
        SyncScheduler.applyReminderCadence(context, hours = 48)

        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(BalanceSyncWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(AnnouncementWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(ClaimReconcileWorker.UNIQUE_NAME))
    }

    @Test
    fun `applyReminderCadence updates instead of stacking duplicates`() {
        SyncScheduler.applyReminderCadence(context, hours = 6)
        SyncScheduler.applyReminderCadence(context, hours = 24)

        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(BalanceSyncWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(AnnouncementWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(ClaimReconcileWorker.UNIQUE_NAME))
    }

    @Test
    fun `applyReminderCadence leaves the fixed-cadence jobs alone`() {
        SyncScheduler.scheduleAll(context)
        SyncScheduler.applyReminderCadence(context, hours = 48)

        // Stats/opportunity/cooldown are not reminder-cadence driven; their
        // scheduleAll enqueues stay untouched (one active work each).
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(StatsSyncWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(OpportunityWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(FaucetCooldownWorker.UNIQUE_NAME))
    }

    @Test
    fun `scheduleDailyReminder enqueues and a disabled one cancels`() {
        SyncScheduler.scheduleDailyReminder(context, enabled = true, hour = 7, minute = 30)
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(DailyReminderWorker.UNIQUE_NAME))

        SyncScheduler.scheduleDailyReminder(context, enabled = false, hour = 7, minute = 30)
        assertTrue(activeStatesFor(DailyReminderWorker.UNIQUE_NAME).isEmpty())
    }

    @Test
    fun `scheduleAll enqueues every unique job and the prefs pass`() {
        SyncScheduler.scheduleAll(context)

        // Enqueue post-processing can lag one executor loop on Robolectric;
        // give each unique name a bounded moment to land before asserting.
        listOf(
            BalanceSyncWorker.UNIQUE_NAME,
            StatsSyncWorker.UNIQUE_NAME,
            OpportunityWorker.UNIQUE_NAME,
            AnnouncementWorker.UNIQUE_NAME,
            ClaimReconcileWorker.UNIQUE_NAME,
            FaucetCooldownWorker.UNIQUE_NAME,
            DailyReminderWorker.UNIQUE_NAME,
        ).forEach { awaitEnqueued(it) }

        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(BalanceSyncWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(StatsSyncWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(OpportunityWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(AnnouncementWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(ClaimReconcileWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(FaucetCooldownWorker.UNIQUE_NAME))
        assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(DailyReminderWorker.UNIQUE_NAME))
        // The one-time WorkPrefs pass has its own deterministic test below; its
        // transient state under the dropped dispatch executor is uncontrolled
        // (ENQUEUED, RUNNING or already finished), so it is not asserted here.
    }

    /** Waits briefly (bounded) for the unique work to become active. */
    private fun awaitEnqueued(uniqueName: String) {
        val deadline = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < deadline && activeStatesFor(uniqueName).isEmpty()) {
            Thread.sleep(10)
        }
    }

    // ------------------------------------------------------------------
    // WorkPrefsWorker: the start-up prefs read
    // ------------------------------------------------------------------

    @Test
    fun `work prefs worker applies the persisted cadence and reminder`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(
                    notifications =
                        testNotifications(dailyReminderEnabled = true, reminderHour = 20, reminderMinute = 15)
                            .copy(reminderFrequencyHours = 48),
                )
            val worker = prefsWorker()

            assertEquals(ListenableWorker.Result.success(), worker.doWork())

            // The cadence-driven jobs were re-enqueued per the 48h choice and
            // the daily reminder exists with the persisted time.
            assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(BalanceSyncWorker.UNIQUE_NAME))
            assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(AnnouncementWorker.UNIQUE_NAME))
            assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(ClaimReconcileWorker.UNIQUE_NAME))
            assertEquals(listOf(WorkInfo.State.ENQUEUED), activeStatesFor(DailyReminderWorker.UNIQUE_NAME))
        }

    @Test
    fun `work prefs worker cancels a disabled daily reminder`() =
        runTest {
            SyncScheduler.scheduleAll(context) // start-up defaults enqueue the reminder
            settingsRepo.settingsFlow.value =
                AppSettings(notifications = testNotifications(dailyReminderEnabled = false))
            val worker = prefsWorker()

            assertEquals(ListenableWorker.Result.success(), worker.doWork())

            assertTrue(activeStatesFor(DailyReminderWorker.UNIQUE_NAME).isEmpty())
        }

    /** Builds [WorkPrefsWorker] with the test double injected. */
    private fun prefsWorker(): WorkPrefsWorker =
        TestListenableWorkerBuilder<WorkPrefsWorker>(context)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker? = WorkPrefsWorker(appContext, workerParameters, settingsRepo)
                },
            ).build()
}
