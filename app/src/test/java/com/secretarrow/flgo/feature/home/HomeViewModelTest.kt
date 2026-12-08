package com.secretarrow.flgo.feature.home

import com.secretarrow.flgo.core.data.model.AppSettings
import com.secretarrow.flgo.core.data.model.CampaignPhase
import com.secretarrow.flgo.core.data.model.CampaignStatus
import com.secretarrow.flgo.core.data.model.TaskCategory
import com.secretarrow.flgo.core.data.model.TaskState
import com.secretarrow.flgo.testing.FakeAirdropRepository
import com.secretarrow.flgo.testing.FakeAnnouncementRepository
import com.secretarrow.flgo.testing.FakeCampaignRepository
import com.secretarrow.flgo.testing.FakeFaucetRepository
import com.secretarrow.flgo.testing.FakeSettingsRepository
import com.secretarrow.flgo.testing.FakeStatsRepository
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.MainDispatcherRule
import com.secretarrow.flgo.testing.networkError
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testAnnouncement
import com.secretarrow.flgo.testing.testBalance
import com.secretarrow.flgo.testing.testCampaign
import com.secretarrow.flgo.testing.testClaimEligibility
import com.secretarrow.flgo.testing.testNotifications
import com.secretarrow.flgo.testing.testTask
import java.time.Instant
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val walletRepo = FakeWalletRepository()
    private val campaignRepo = FakeCampaignRepository()
    private val announcementRepo = FakeAnnouncementRepository()
    private val faucetRepo = FakeFaucetRepository()
    private val airdropRepo = FakeAirdropRepository()
    private val statsRepo = FakeStatsRepository()
    private val settingsRepo = FakeSettingsRepository()

    private fun vm() = HomeViewModel(walletRepo, campaignRepo, announcementRepo, faucetRepo, airdropRepo, statsRepo, settingsRepo)

    @Test
    fun `content combines account, tasks, campaign, announcements and faucet readiness`() =
        runTest {
            val account = testAccount(id = "acc-1", balance = testBalance(freeFlop = "12.5"))
            walletRepo.accountsFlow.value = listOf(account)
            walletRepo.activeIdFlow.value = account.id
            airdropRepo.tasksFlow.value =
                listOf(
                    testTask(id = "t1", category = TaskCategory.Setup),
                    testTask(id = "t2", category = TaskCategory.Daily),
                    testTask(id = "t3", category = TaskCategory.Daily),
                )
            airdropRepo.progressFlow.value = mapOf("t1" to TaskState(taskId = "t1", done = true))
            campaignRepo.campaignsFlow.value =
                listOf(
                    testCampaign(id = "next", status = CampaignStatus.Upcoming, phase = CampaignPhase.Scored),
                    testCampaign(id = "genesis", status = CampaignStatus.Active, phase = CampaignPhase.Unscored),
                )
            announcementRepo.announcementsFlow.value =
                listOf(
                    testAnnouncement(id = "a5", seen = true),
                    testAnnouncement(id = "a4", seen = false),
                    testAnnouncement(id = "a3", seen = false),
                    testAnnouncement(id = "a2", seen = true),
                    testAnnouncement(id = "a1", seen = true),
                )
            settingsRepo.settingsFlow.value =
                AppSettings(
                    firstRunDone = true,
                    notifications = testNotifications(),
                )
            val vm = vm()

            advanceUntilIdle()
            val state = settledContent(vm)

            assertEquals("acc-1", state.account?.id)
            assertEquals(1, state.tasksDone)
            assertEquals(3, state.tasksTotal)
            assertTrue(state.firstRunDone)
            assertFalse(state.offline)
            assertFalse(state.refreshing)
            assertEquals("genesis", state.campaign?.id)
            assertEquals(CampaignPhase.Unscored, state.campaign?.phase)
            assertEquals(listOf("a5", "a4", "a3"), state.announcements.map { it.id })
            assertEquals(2, state.unseenAnnouncements)
            assertTrue(state.claimEligibility != null && state.claimEligibility.eligible)
        }

    @Test
    fun `refresh stores the fresh head block, faucet pools and the mechanics summary`() =
        runTest {
            val vm = vm()

            advanceUntilIdle()
            val state = settledContent(vm)

            // FakeStatsRepository.refresh() publishes the stats cache and
            // FakeFaucetRepository.refreshStatus() publishes the pools snapshot.
            assertEquals(980_903L, state.headBlock)
            assertEquals(
                "Spend 0.5 FLOP on real inference to unlock 10 FLOP refills, capped at 10 FLOP per 24 hours.",
                state.faucetSummary,
            )
            assertEquals("ok", state.faucet?.status)
            assertTrue(state.faucet?.funded == true)
            assertEquals(4L, state.faucet?.dailyCapUsedFlop)
            assertEquals(500L, state.faucet?.refillPool?.remainingFlop)
        }

    @Test
    fun `an unreachable faucet marks the dashboard offline but keeps content`() =
        runTest {
            faucetRepo.refreshStatusError = networkError()
            val vm = vm()

            advanceUntilIdle()
            val state = settledContent(vm)

            assertTrue(state.offline)
            assertEquals("", state.faucetSummary)
            assertNull(state.faucet)
        }

    @Test
    fun `a failing stats refresh still marks the dashboard offline`() =
        runTest {
            statsRepo.refreshImpl = { throw networkError() }
            val vm = vm()

            advanceUntilIdle()
            val state = settledContent(vm)

            assertTrue(state.offline)
        }

    @Test
    fun `refreshBalance is invoked for the active account on refresh`() =
        runTest {
            val account = testAccount(id = "acc-1")
            walletRepo.accountsFlow.value = listOf(account)
            walletRepo.activeIdFlow.value = account.id
            val vm = vm()

            advanceUntilIdle()

            assertEquals(listOf("acc-1"), walletRepo.refreshBalanceCalls)
        }

    @Test
    fun `uiState starts as Loading before any subscription`() =
        runTest {
            val vm = vm()

            assertEquals(HomeUiState.Loading, vm.uiState.value)
        }

    @Test
    fun `faucet readiness reports a ready starter claim`() =
        runTest {
            val account = testAccount(id = "acc-1")
            walletRepo.accountsFlow.value = listOf(account)
            walletRepo.activeIdFlow.value = account.id
            faucetRepo.eligibilityResult = testClaimEligibility(eligible = true, expectedKind = "starter")
            val vm = vm()

            advanceUntilIdle()
            val eligibility = settledContent(vm).claimEligibility

            assertTrue(eligibility != null && eligibility.eligible)
            assertEquals("starter", eligibility?.expectedKind)
        }

    @Test
    fun `faucet readiness shows the countdown while the wallet must wait`() =
        runTest {
            val account = testAccount(id = "acc-1")
            walletRepo.accountsFlow.value = listOf(account)
            walletRepo.activeIdFlow.value = account.id
            val nextAt = Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()
            faucetRepo.eligibilityResult =
                testClaimEligibility(
                    eligible = false,
                    reason = "cooldown",
                    nextEligibleAtEpochMs = nextAt,
                    expectedKind = "refill",
                )
            val vm = vm()

            advanceUntilIdle()
            val eligibility = settledContent(vm).claimEligibility

            assertTrue(eligibility != null && !eligibility.eligible)
            assertEquals(nextAt, eligibility?.nextEligibleAtEpochMs)
            assertEquals("refill", eligibility?.expectedKind)
        }

    @Test
    fun `faucet readiness is null while there is no wallet`() =
        runTest {
            val vm = vm()

            advanceUntilIdle()

            assertNull(settledContent(vm).claimEligibility)
        }

    @Test
    fun `refresh is guarded while a faucet pull is in flight`() =
        runTest {
            val vm = vm()

            // init already started one guarded pull; a second call is a no-op.
            vm.refresh()
            advanceUntilIdle()
            assertEquals(1, faucetRepo.refreshStatusCalls.size)

            vm.refresh()
            advanceUntilIdle()
            assertEquals(2, faucetRepo.refreshStatusCalls.size)
        }

    @Test
    fun `a broken wallet stream still clears the refreshing flag so Retry works`() =
        runTest {
            walletRepo.failAccounts = true
            val vm = vm()

            // One persistent subscriber keeps the WhileSubscribed sharing alive
            // across the whole flow, so retry restarts are observable here.
            val seen = mutableListOf<HomeUiState>()
            val collector = launch { vm.uiState.collect { seen += it } }
            advanceUntilIdle()

            // The pull dies on the wallet stream itself — the one statement that
            // sits outside the per-call runCatching guards — so the dashboard
            // lands on the Error state.
            val error = seen.lastOrNull()
            assertTrue("expected Error, got $error", error is HomeUiState.Error)
            assertTrue((error as HomeUiState.Error).message.contains("datastore broken"))

            // Retry (a guarded refresh) must run again, not no-op: the pull
            // re-executes ...
            walletRepo.failAccounts = false
            vm.refresh()
            advanceUntilIdle()
            assertEquals(1, faucetRepo.refreshStatusCalls.size)

            // ... and the dashboard settles back as Content, spinner off.
            collector.cancel()
            val state = seen.lastOrNull()
            assertTrue("expected Content after retry, got $state", state is HomeUiState.Content)
            val content = state as HomeUiState.Content
            assertFalse(content.refreshing)
            assertFalse(content.offline)
        }

    @Test
    fun `the campaign card prefers the active campaign and falls back to the first`() =
        runTest {
            campaignRepo.campaignsFlow.value =
                listOf(
                    testCampaign(id = "next", status = CampaignStatus.Upcoming, phase = CampaignPhase.Scored),
                    testCampaign(id = "genesis", status = CampaignStatus.Active, phase = CampaignPhase.Unscored),
                )
            val vm = vm()

            advanceUntilIdle()
            assertEquals("genesis", settledContent(vm).campaign?.id)

            campaignRepo.campaignsFlow.value =
                listOf(
                    testCampaign(id = "devnet", status = CampaignStatus.Completed, phase = CampaignPhase.Completed),
                )
            advanceUntilIdle()
            assertEquals("devnet", settledContent(vm).campaign?.id)
        }

    /**
     * The dashboard flow replays synthetic default frames (onStart emitters) when
     * a subscriber arrives late, so "not refreshing" alone can match a frame that
     * still holds defaults. Wait for a QUIET state: debounce swallows the burst of
     * initial frames under virtual time and first() then reads the settled values.
     */
    @OptIn(FlowPreview::class)
    private suspend fun settledContent(vm: HomeViewModel): HomeUiState.Content =
        vm.uiState
            .filterIsInstance<HomeUiState.Content>()
            .debounce(250)
            .first { !it.refreshing }
}
