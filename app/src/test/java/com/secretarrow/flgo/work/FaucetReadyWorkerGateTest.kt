package com.secretarrow.flgo.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.secretarrow.flgo.core.data.model.AppSettings
import com.secretarrow.flgo.testing.FakeSettingsRepository
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.networkError
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testNotifications
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The [FaucetReadyWorker] auto-claim gate: the eligibility engine is consulted
 * BEFORE anything is signed — an ineligible (or uncheckable) active wallet is
 * skipped without a claim POST and without notifications. Quiet-hours and
 * happy-path behavior stay covered by [WorkersTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FaucetReadyWorkerGateTest {
    private lateinit var context: Context
    private val settingsRepo = FakeSettingsRepository()
    private val walletRepo = FakeWalletRepository()
    private val faucetRepo = FakeFaucetRepository()
    private val recorder = RecordingNotifier()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        settingsRepo.settingsFlow.value = AppSettings(notifications = testNotifications().copy(autoClaimEnabled = true))
        walletRepo.accountsFlow.value = listOf(testAccount(id = "active"))
        walletRepo.activeIdFlow.value = "active"
    }

    @Test
    fun `an ineligible active wallet is skipped before anything is signed`() =
        runTest {
            faucetRepo.claimEligibilityResult = eligible(eligible = false)

            val result = readyWorker().doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(listOf("active"), faucetRepo.claimEligibilityCalls)
            assertTrue("no claim POST for an ineligible wallet", faucetRepo.claimCalls.isEmpty())
            assertTrue(recorder.faucetGrantedCalls.isEmpty())
            assertTrue(recorder.faucetClaimFailedCalls.isEmpty())
        }

    @Test
    fun `a transport-failing eligibility check retries without a claim POST`() =
        runTest {
            faucetRepo.claimEligibilityError = networkError()

            val result = readyWorker().doWork()

            // Transport failure: the check is retried (never consumed) and no
            // user-facing notification fires.
            assertEquals(ListenableWorker.Result.retry(), result)
            assertEquals(listOf("active"), faucetRepo.claimEligibilityCalls)
            assertTrue(faucetRepo.claimCalls.isEmpty())
            assertTrue(recorder.faucetGrantedCalls.isEmpty())
            assertTrue(recorder.faucetClaimFailedCalls.isEmpty())
        }

    /** Builds [FaucetReadyWorker] with the test doubles injected. */
    private fun readyWorker(): FaucetReadyWorker =
        TestListenableWorkerBuilder<FaucetReadyWorker>(context)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker? = FaucetReadyWorker(appContext, workerParameters, settingsRepo, walletRepo, faucetRepo, recorder)
                },
            ).build()
}
