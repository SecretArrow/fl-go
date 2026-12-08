package com.secretarrow.flgo.work

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.secretarrow.flgo.core.data.model.AppSettings
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.NotificationPrefs
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.testing.FakeNotifier
import com.secretarrow.flgo.testing.FakeSettingsRepository
import com.secretarrow.flgo.testing.FakeStatsRepository
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.networkError
import com.secretarrow.flgo.testing.newTestDataStore
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testNotifications
import java.time.LocalTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Worker behavior tests via [TestListenableWorkerBuilder] with a custom [WorkerFactory]
 * that injects fakes. No WorkManager instance and no FlCore JNI involved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WorkersTest {
    private lateinit var context: Context
    private val settingsRepo = FakeSettingsRepository()
    private val notifier = FakeNotifier()
    private val walletRepo = FakeWalletRepository()
    private val statsRepo = FakeStatsRepository()
    private val faucetRepo = FakeFaucetRepository()
    private val announcementRepo = FakeAnnouncementRepository()
    private lateinit var dataStore: DataStore<Preferences>

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        settingsRepo.settingsFlow.value = AppSettings(notifications = testNotifications())
        dataStore = newTestDataStore("workers")
    }

    private inline fun <reified W : ListenableWorker> workerOf(crossinline create: (Context, WorkerParameters) -> W): W =
        TestListenableWorkerBuilder<W>(context)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker? = create(appContext, workerParameters)
                },
            ).build()

    /** Seeds exactly one stored wallet that is also the active one. */
    private fun seedActiveWallet() {
        walletRepo.accountsFlow.value = listOf(testAccount(id = "active"))
        walletRepo.activeIdFlow.value = "active"
    }

    /**
     * Quiet-hours prefs whose two-hour window starting at the current hour
     * safely covers "now" (including the midnight rollover), so the
     * suppression cases stay deterministic without controlling the clock.
     */
    private fun quietNow(): NotificationPrefs {
        val startHour = LocalTime.now().hour
        return testNotifications().copy(
            quietHoursEnabled = true,
            quietStartHour = startHour,
            quietEndHour = (startHour + 2) % 24,
        )
    }

    // ------------------------------------------------------------------
    // DailyReminderWorker
    // ------------------------------------------------------------------

    @Test
    fun `daily reminder worker posts the reminder with the configured hour`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(
                    notifications = testNotifications(dailyReminderEnabled = true, reminderHour = 9, reminderMinute = 30),
                )
            val worker = workerOf { ctx, params -> DailyReminderWorker(ctx, params, settingsRepo, notifier) }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(listOf(true to 9), notifier.dailyReminders)
        }

    @Test
    fun `daily reminder worker stays silent when reminders are disabled`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(
                    notifications = testNotifications(dailyReminderEnabled = false),
                )
            val worker = workerOf { ctx, params -> DailyReminderWorker(ctx, params, settingsRepo, notifier) }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertTrue(notifier.dailyReminders.isEmpty())
        }

    @Test
    fun `daily reminder worker succeeds without posting when settings cannot be read`() =
        runTest {
            settingsRepo.failSettings()
            val worker = workerOf { ctx, params -> DailyReminderWorker(ctx, params, settingsRepo, notifier) }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertTrue(notifier.dailyReminders.isEmpty())
        }

    // ------------------------------------------------------------------
    // FaucetCooldownWorker
    // ------------------------------------------------------------------

    @Test
    fun `faucet cooldown worker posts the faucet-ready notification when the active wallet is eligible`() =
        runTest {
            seedActiveWallet()
            val worker =
                workerOf { ctx, params ->
                    FaucetCooldownWorker(ctx, params, settingsRepo, faucetRepo, walletRepo, notifier)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(listOf("active"), faucetRepo.claimEligibilityCalls)
            assertEquals(1, faucetRepo.refreshStatusCalls.size)
            assertEquals(listOf(true), notifier.faucetReadyCalls)
        }

    @Test
    fun `faucet cooldown worker stays silent when faucet reminders are disabled`() =
        runTest {
            seedActiveWallet()
            settingsRepo.settingsFlow.value =
                AppSettings(
                    notifications = testNotifications(faucetReminderEnabled = false),
                )
            val worker =
                workerOf { ctx, params ->
                    FaucetCooldownWorker(ctx, params, settingsRepo, faucetRepo, walletRepo, notifier)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertTrue(notifier.faucetReadyCalls.isEmpty())
        }

    @Test
    fun `faucet cooldown worker stays silent when the active wallet is not eligible`() =
        runTest {
            seedActiveWallet()
            faucetRepo.claimEligibilityResult = eligible(eligible = false)
            val worker =
                workerOf { ctx, params ->
                    FaucetCooldownWorker(ctx, params, settingsRepo, faucetRepo, walletRepo, notifier)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(listOf("active"), faucetRepo.claimEligibilityCalls)
            assertTrue(notifier.faucetReadyCalls.isEmpty())
        }

    // ------------------------------------------------------------------
    // StatsSyncWorker
    // ------------------------------------------------------------------

    @Test
    fun `stats sync worker refreshes stats and succeeds`() =
        runTest {
            val worker =
                workerOf { ctx, params ->
                    StatsSyncWorker(ctx, params, statsRepo, notifier, settingsRepo)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(1, statsRepo.refreshCalls.size)
        }

    @Test
    fun `stats sync worker retries on IO failures`() =
        runTest {
            statsRepo.refreshImpl = { throw networkError() }
            val worker =
                workerOf { ctx, params ->
                    StatsSyncWorker(ctx, params, statsRepo, notifier, settingsRepo)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.retry(), result)
        }

    @Test
    fun `stats sync worker fails on unrecoverable errors`() =
        runTest {
            statsRepo.refreshImpl = { throw IllegalStateException("corrupt cache") }
            val worker =
                workerOf { ctx, params ->
                    StatsSyncWorker(ctx, params, statsRepo, notifier, settingsRepo)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.failure(), result)
        }

    // ------------------------------------------------------------------
    // BalanceSyncWorker
    // ------------------------------------------------------------------

    @Test
    fun `balance sync worker refreshes every stored account and succeeds`() =
        runTest {
            walletRepo.accountsFlow.value =
                listOf(
                    testAccount(id = "a1"),
                    testAccount(id = "a2"),
                )
            val worker =
                workerOf { ctx, params ->
                    BalanceSyncWorker(ctx, params, walletRepo, notifier, settingsRepo)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(listOf("a1", "a2"), walletRepo.refreshBalanceCalls)
        }

    @Test
    fun `balance sync worker succeeds with an empty wallet list`() =
        runTest {
            val worker =
                workerOf { ctx, params ->
                    BalanceSyncWorker(ctx, params, walletRepo, notifier, settingsRepo)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertTrue(walletRepo.refreshBalanceCalls.isEmpty())
        }

    @Test
    fun `balance sync worker retries when any account refresh fails with an IO error`() =
        runTest {
            walletRepo.accountsFlow.value = listOf(testAccount(id = "a1"))
            walletRepo.refreshBalanceError = networkError()
            val worker =
                workerOf { ctx, params ->
                    BalanceSyncWorker(ctx, params, walletRepo, notifier, settingsRepo)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.retry(), result)
        }

    @Test
    fun `balance sync worker swallows a rejected account and still succeeds`() =
        runTest {
            walletRepo.accountsFlow.value = listOf(testAccount(id = "a1"))
            walletRepo.refreshBalanceError = IllegalStateException("account rejected")
            val worker =
                workerOf { ctx, params ->
                    BalanceSyncWorker(ctx, params, walletRepo, notifier, settingsRepo)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
        }

    @Test
    fun `balance sync worker refreshes many wallets with bounded parallelism`() =
        runTest {
            val probe = ConcurrencyProbeWalletRepository(walletRepo)
            walletRepo.accountsFlow.value = (1..10).map { testAccount(id = "w$it") }
            val worker =
                workerOf { ctx, params ->
                    BalanceSyncWorker(ctx, params, probe, notifier, settingsRepo)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals((1..10).map { "w$it" }, walletRepo.refreshBalanceCalls)
            assertEquals(BalanceSyncWorker.MAX_PARALLEL_REFRESHES, probe.maxInFlight)
        }

    @Test
    fun `balance sync worker keeps syncing other wallets when one fails`() =
        runTest {
            walletRepo.accountsFlow.value = (1..3).map { testAccount(id = "w$it") }
            val flaky = FlakyWalletRepository(walletRepo, failingId = "w2", error = networkError())
            // FlakyWalletRepository throws BEFORE delegating, so the fake's own
            // recording misses the failing attempt — the outer recorder sees
            // every attempt the worker made, failed ones included.
            val attempts = AttemptRecordingWalletRepository(flaky)
            val worker =
                workerOf { ctx, params ->
                    BalanceSyncWorker(ctx, params, attempts, notifier, settingsRepo)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.retry(), result)
            assertEquals(listOf("w1", "w2", "w3"), attempts.refreshAttempts)
        }

    // ------------------------------------------------------------------
    // FaucetReadyWorker
    // ------------------------------------------------------------------

    @Test
    fun `faucet ready worker auto-claims for the active wallet and notifies on grant`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(notifications = testNotifications().copy(autoClaimEnabled = true))
            seedActiveWallet()
            faucetRepo.claimResult = grantedClaim(amountFlop = 1L)
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    FaucetReadyWorker(ctx, params, settingsRepo, walletRepo, faucetRepo, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            // The auto-claim path consults the eligibility engine first...
            assertEquals(listOf("active"), faucetRepo.claimEligibilityCalls)
            assertEquals(listOf("active" to true), faucetRepo.claimCalls)
            assertEquals(listOf(true to 1L), recorder.faucetGrantedCalls)
            assertTrue(recorder.faucetReadyWindowCalls.isEmpty())
        }

    @Test
    fun `faucet ready worker retries a transport-failed auto claim without notifying`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(notifications = testNotifications().copy(autoClaimEnabled = true))
            seedActiveWallet()
            faucetRepo.claimError = networkError()
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    FaucetReadyWorker(ctx, params, settingsRepo, walletRepo, faucetRepo, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.retry(), result)
            assertEquals(listOf("active" to true), faucetRepo.claimCalls)
            assertTrue(recorder.faucetClaimFailedCalls.isEmpty())
            assertTrue(recorder.faucetGrantedCalls.isEmpty())
        }

    @Test
    fun `faucet ready worker notifies a refused auto claim`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(notifications = testNotifications().copy(autoClaimEnabled = true))
            seedActiveWallet()
            faucetRepo.claimResult = grantedClaim(kind = ClaimOutcomeKind.Refused, amountFlop = null)
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    FaucetReadyWorker(ctx, params, settingsRepo, walletRepo, faucetRepo, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(listOf(true), recorder.faucetClaimFailedCalls)
            assertTrue(recorder.faucetGrantedCalls.isEmpty())
        }

    @Test
    fun `faucet ready worker gives up without notifying on an unexpected claim failure`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(notifications = testNotifications().copy(autoClaimEnabled = true))
            seedActiveWallet()
            faucetRepo.claimError = IllegalStateException("claim pipeline bug")
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    FaucetReadyWorker(ctx, params, settingsRepo, walletRepo, faucetRepo, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.failure(), result)
            assertTrue(recorder.faucetClaimFailedCalls.isEmpty())
        }

    @Test
    fun `faucet ready worker retries when the ready-window check fails with a transport error`() =
        runTest {
            seedActiveWallet()
            faucetRepo.claimEligibilityError = networkError()
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    FaucetReadyWorker(ctx, params, settingsRepo, walletRepo, faucetRepo, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.retry(), result)
            assertTrue(recorder.faucetReadyWindowCalls.isEmpty())
        }

    @Test
    fun `faucet ready worker claims during quiet hours but stays silent`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(
                    notifications = quietNow().copy(autoClaimEnabled = true, faucetReadyAlerts = false),
                )
            seedActiveWallet()
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    FaucetReadyWorker(ctx, params, settingsRepo, walletRepo, faucetRepo, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(listOf("active" to true), faucetRepo.claimCalls)
            assertTrue(recorder.faucetGrantedCalls.isEmpty())
            assertTrue(recorder.faucetClaimFailedCalls.isEmpty())
        }

    @Test
    fun `faucet ready worker notifies the open window when eligible without auto-claim`() =
        runTest {
            seedActiveWallet()
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    FaucetReadyWorker(ctx, params, settingsRepo, walletRepo, faucetRepo, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertTrue(faucetRepo.claimCalls.isEmpty())
            assertEquals(listOf("active"), faucetRepo.claimEligibilityCalls)
            assertEquals(listOf(true), recorder.faucetReadyWindowCalls)
        }

    @Test
    fun `faucet ready worker stays silent during quiet hours`() =
        runTest {
            settingsRepo.settingsFlow.value = AppSettings(notifications = quietNow())
            seedActiveWallet()
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    FaucetReadyWorker(ctx, params, settingsRepo, walletRepo, faucetRepo, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(listOf("active"), faucetRepo.claimEligibilityCalls)
            assertTrue(recorder.faucetReadyWindowCalls.isEmpty())
        }

    @Test
    fun `faucet ready worker no-ops when both faucet alerts and auto-claim are off`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(notifications = testNotifications().copy(faucetReadyAlerts = false))
            seedActiveWallet()
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    FaucetReadyWorker(ctx, params, settingsRepo, walletRepo, faucetRepo, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertTrue(faucetRepo.claimCalls.isEmpty())
            assertTrue(faucetRepo.claimEligibilityCalls.isEmpty())
            assertTrue(recorder.faucetReadyWindowCalls.isEmpty())
        }

    // ------------------------------------------------------------------
    // AnnouncementWorker
    // ------------------------------------------------------------------

    @Test
    fun `announcement worker notifies when new items arrive`() =
        runTest {
            announcementRepo.refreshResult = 3
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    AnnouncementWorker(ctx, params, announcementRepo, settingsRepo, dataStore, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(1, announcementRepo.refreshCalls.size)
            assertEquals(listOf(true to 3), recorder.announcementCalls)
        }

    @Test
    fun `announcement worker stays silent when nothing is new`() =
        runTest {
            announcementRepo.refreshResult = 0
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    AnnouncementWorker(ctx, params, announcementRepo, settingsRepo, dataStore, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertTrue(recorder.announcementCalls.isEmpty())
        }

    @Test
    fun `announcement worker stays silent when the pref is off`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(notifications = testNotifications().copy(announcementAlerts = false))
            announcementRepo.refreshResult = 2
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    AnnouncementWorker(ctx, params, announcementRepo, settingsRepo, dataStore, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertTrue(recorder.announcementCalls.isEmpty())
        }

    @Test
    fun `announcement worker tolerates a failing refresh`() =
        runTest {
            announcementRepo.refreshError = networkError()
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    AnnouncementWorker(ctx, params, announcementRepo, settingsRepo, dataStore, recorder)
                }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertTrue(recorder.announcementCalls.isEmpty())
        }

    @Test
    fun `announcement worker parks the alert during quiet hours and posts it on the next run`() =
        runTest {
            settingsRepo.settingsFlow.value = AppSettings(notifications = quietNow())
            announcementRepo.refreshResult = 2
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    AnnouncementWorker(ctx, params, announcementRepo, settingsRepo, dataStore, recorder)
                }

            assertEquals(ListenableWorker.Result.success(), worker.doWork())
            assertTrue(recorder.announcementCalls.isEmpty())

            // Next periodic run, outside quiet hours: the parked alert is delivered.
            settingsRepo.settingsFlow.value = AppSettings(notifications = testNotifications())
            announcementRepo.refreshResult = 0

            assertEquals(ListenableWorker.Result.success(), worker.doWork())
            assertEquals(listOf(true to 2), recorder.announcementCalls)
        }

    @Test
    fun `announcement worker accumulates deferred alerts across quiet runs`() =
        runTest {
            settingsRepo.settingsFlow.value = AppSettings(notifications = quietNow())
            announcementRepo.refreshResult = 2
            val recorder = RecordingNotifier()
            val worker =
                workerOf { ctx, params ->
                    AnnouncementWorker(ctx, params, announcementRepo, settingsRepo, dataStore, recorder)
                }

            worker.doWork()
            announcementRepo.refreshResult = 3
            worker.doWork()

            settingsRepo.settingsFlow.value = AppSettings(notifications = testNotifications())
            announcementRepo.refreshResult = 0

            assertEquals(ListenableWorker.Result.success(), worker.doWork())
            assertEquals(listOf(true to 5), recorder.announcementCalls)
        }

    // ------------------------------------------------------------------
    // ClaimReconcileWorker
    // ------------------------------------------------------------------

    @Test
    fun `claim reconcile worker reconciles and refreshes the faucet status`() =
        runTest {
            faucetRepo.reconcileResult = 2
            val worker = workerOf { ctx, params -> ClaimReconcileWorker(ctx, params, faucetRepo) }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(1, faucetRepo.reconcileCalls.size)
            assertEquals(1, faucetRepo.refreshStatusCalls.size)
        }

    @Test
    fun `claim reconcile worker tolerates failures in both steps`() =
        runTest {
            faucetRepo.reconcileError = networkError()
            faucetRepo.refreshStatusError = IllegalStateException("limits unreachable")
            val worker = workerOf { ctx, params -> ClaimReconcileWorker(ctx, params, faucetRepo) }

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(1, faucetRepo.reconcileCalls.size)
            assertEquals(1, faucetRepo.refreshStatusCalls.size)
        }
}

/**
 * Wraps a [WalletRepository] and records every refreshBalance attempt at the
 * outermost layer, so a wallet whose refresh fails before reaching the
 * delegate is still counted as attempted.
 */
private class AttemptRecordingWalletRepository(
    private val delegate: WalletRepository,
) : WalletRepository by delegate {
    /** Every wallet id passed to [refreshBalance], in call order. */
    val refreshAttempts = mutableListOf<String>()

    override suspend fun refreshBalance(id: String): WalletAccount {
        refreshAttempts += id
        return delegate.refreshBalance(id)
    }
}
