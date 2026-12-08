package com.secretarrow.flgo.feature.airdrop

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.secretarrow.flgo.core.data.model.CampaignPhase
import com.secretarrow.flgo.core.data.model.CampaignStatus
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.TaskCategory
import com.secretarrow.flgo.core.data.model.TaskState
import com.secretarrow.flgo.testing.FakeActivityRepository
import com.secretarrow.flgo.testing.FakeAirdropRepository
import com.secretarrow.flgo.testing.FakeAnnouncementRepository
import com.secretarrow.flgo.testing.FakeCampaignRepository
import com.secretarrow.flgo.testing.FakeFaucetRepository
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.MainDispatcherRule
import com.secretarrow.flgo.testing.networkError
import com.secretarrow.flgo.testing.newTestDataStore
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testAnnouncement
import com.secretarrow.flgo.testing.testCampaign
import com.secretarrow.flgo.testing.testClaimRecord
import com.secretarrow.flgo.testing.testClaimState
import com.secretarrow.flgo.testing.testTask
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class AirdropViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val airdropRepo = FakeAirdropRepository()
    private val campaignRepo = FakeCampaignRepository()
    private val announcementRepo = FakeAnnouncementRepository()
    private val faucetRepo = FakeFaucetRepository()
    private val walletRepo = FakeWalletRepository()
    private val activityRepo = FakeActivityRepository()

    private fun seedCatalog() {
        airdropRepo.tasksFlow.value =
            listOf(
                testTask(id = "s1", category = TaskCategory.Setup, title = "Create a wallet"),
                testTask(id = "d1", category = TaskCategory.Daily, title = "Claim faucet"),
                testTask(id = "a1", category = TaskCategory.Advanced, title = "Understand planck"),
            )
        airdropRepo.progressFlow.value = mapOf("s1" to TaskState(taskId = "s1", done = true))
    }

    private fun vm(): AirdropViewModel = AirdropViewModel(airdropRepo, campaignRepo, announcementRepo, faucetRepo, walletRepo, activityRepo, newTestDataStore("airdropvm"))

    @Test
    fun `content groups tasks by category in enum order`() =
        runTest {
            seedCatalog()
            val vm = vm()

            advanceUntilIdle()
            val state = content(vm)

            assertEquals(
                listOf(TaskCategory.Setup, TaskCategory.Daily, TaskCategory.Advanced),
                state.sections.map { it.category },
            )
            assertEquals(
                listOf("Create a wallet"),
                state.sections
                    .first()
                    .items
                    .map { it.task.title },
            )
            assertTrue(
                state.sections
                    .first()
                    .items
                    .single()
                    .done,
            )
            assertFalse(
                state.sections[1]
                    .items
                    .single()
                    .done,
            )
        }

    @Test
    fun `content counts done and total tasks and exposes the anti-abuse rules`() =
        runTest {
            seedCatalog()
            val vm = vm()

            advanceUntilIdle()
            val state = content(vm)

            assertEquals(1, state.doneCount)
            assertEquals(3, state.totalCount)
            assertEquals(AirdropViewModel.ANTI_ABUSE_RULES, state.rules)
            assertTrue(state.rules.any { it.contains("Self-mining is banned") })
            assertTrue(state.rules.any { it.contains("0.5 FLOP") })
        }

    @Test
    fun `hasWallet follows the wallet list`() =
        runTest {
            seedCatalog()
            val vm = vm()

            advanceUntilIdle()
            assertFalse(content(vm).hasWallet)

            walletRepo.accountsFlow.value = listOf(testAccount())
            advanceUntilIdle()

            assertTrue(content(vm).hasWallet)
        }

    @Test
    fun `a category filter keeps only that section and clears the campaign focus`() =
        runTest {
            seedCatalog()
            campaignRepo.campaignsFlow.value = listOf(testCampaign(checklistTaskIds = listOf("d1")))
            val vm = vm()

            advanceUntilIdle()
            vm.focusCampaign(campaignRepo.campaignsFlow.value.single())
            advanceUntilIdle()
            assertEquals(setOf("d1"), content(vm).highlightedTaskIds)

            vm.setFilter(TaskCategory.Daily)
            advanceUntilIdle()
            val state = content(vm)

            assertEquals(listOf(TaskCategory.Daily), state.sections.map { it.category })
            assertEquals(TaskCategory.Daily, state.selectedFilter)
            assertEquals(1, state.doneCount) // doneCount counts the whole catalog
            assertEquals(3, state.totalCount)
            assertTrue(state.highlightedTaskIds.isEmpty()) // filtering clears the focus

            vm.setFilter(null)
            advanceUntilIdle()

            assertEquals(null, content(vm).selectedFilter)
            assertEquals(3, content(vm).sections.size)
        }

    @Test
    fun `toggleTask optimistically shows done before the repository write lands`() =
        runTest {
            seedCatalog()
            val gate = CompletableDeferred<Unit>()
            airdropRepo.setDoneGate = gate
            val vm = vm()

            advanceUntilIdle()
            vm.toggleTask("d1", done = true)
            advanceUntilIdle()

            // The write is still gated, but the UI already shows the task as done.
            assertEquals(1, airdropRepo.setDoneCalls.size)
            val optimistic = content(vm)
            assertTrue(
                optimistic.sections[1]
                    .items
                    .single()
                    .done,
            )
            assertEquals(2, optimistic.doneCount)

            gate.complete(Unit)
            advanceUntilIdle()

            val settled = content(vm)
            assertTrue(
                settled.sections[1]
                    .items
                    .single()
                    .done,
            )
            assertTrue(
                airdropRepo.progressFlow.value
                    .getValue("d1")
                    .done,
            )
        }

    @Test
    fun `toggleTask persists to the repository and can be undone`() =
        runTest {
            seedCatalog()
            val vm = vm()

            advanceUntilIdle()
            vm.toggleTask("d1", done = true)
            advanceUntilIdle()
            vm.toggleTask("d1", done = false)
            advanceUntilIdle()

            assertEquals(listOf("d1" to true, "d1" to false), airdropRepo.setDoneCalls)
            val state = content(vm)
            assertFalse(
                state.sections[1]
                    .items
                    .single()
                    .done,
            )
            assertEquals(1, state.doneCount)
        }

    @Test
    fun `a failing task write surfaces the inline error and reverts the optimistic toggle`() =
        runTest {
            seedCatalog()
            val gate = CompletableDeferred<Unit>()
            airdropRepo.setDoneGate = gate
            val vm = vm()

            advanceUntilIdle()
            vm.toggleTask("d1", done = true)
            advanceUntilIdle()

            // The write is still gated; the optimistic overlay shows it done.
            assertTrue(
                content(vm)
                    .sections[1]
                    .items
                    .single()
                    .done,
            )

            // The repository write fails: the overlay reverts and the failure is
            // surfaced on the inline banner (never silent).
            gate.completeExceptionally(networkError())
            advanceUntilIdle()

            val state = content(vm)
            val error = state.refreshError
            assertTrue(error != null && error.contains("Could not update the task"))
            assertFalse(
                state.sections[1]
                    .items
                    .single()
                    .done,
            )
            assertEquals(1, state.doneCount)

            // Dismissing clears the banner again.
            vm.dismissRefreshError()
            advanceUntilIdle()
            assertNull(content(vm).refreshError)
        }

    @Test
    fun `retry re-collects the catalog without failing`() =
        runTest {
            seedCatalog()
            val vm = vm()

            advanceUntilIdle()
            vm.retry()
            advanceUntilIdle()

            assertEquals(3, content(vm).totalCount)
        }

    @Test
    fun `campaigns render with phase and status`() =
        runTest {
            seedCatalog()
            campaignRepo.campaignsFlow.value =
                listOf(
                    testCampaign(id = "genesis", status = CampaignStatus.Active, phase = CampaignPhase.Unscored),
                    testCampaign(id = "next", status = CampaignStatus.Upcoming, phase = CampaignPhase.Scored),
                    testCampaign(id = "devnet", status = CampaignStatus.Completed, phase = CampaignPhase.Completed),
                )
            val vm = vm()

            advanceUntilIdle()
            val campaigns = content(vm).campaigns

            assertEquals(listOf("genesis", "next", "devnet"), campaigns.map { it.id })
            assertEquals(
                listOf(CampaignStatus.Active, CampaignStatus.Upcoming, CampaignStatus.Completed),
                campaigns.map { it.status },
            )
            assertEquals(
                listOf(CampaignPhase.Unscored, CampaignPhase.Scored, CampaignPhase.Completed),
                campaigns.map { it.phase },
            )
        }

    @Test
    fun `checklist completion math is exposed as done, total and integer percent`() =
        runTest {
            airdropRepo.tasksFlow.value =
                listOf(
                    testTask(id = "s1", category = TaskCategory.Setup),
                    testTask(id = "d1", category = TaskCategory.Daily),
                    testTask(id = "a1", category = TaskCategory.Advanced),
                    testTask(id = "f1", category = TaskCategory.Safety),
                )
            airdropRepo.progressFlow.value =
                mapOf(
                    "s1" to TaskState(taskId = "s1", done = true),
                    "a1" to TaskState(taskId = "a1", done = true),
                )
            val vm = vm()

            advanceUntilIdle()
            val state = content(vm)

            assertEquals(2, state.doneCount)
            assertEquals(4, state.totalCount)
            assertEquals(50, state.eligibility.taskCompletionPercent)
        }

    @Test
    fun `unseen announcements become seen one by one and via mark all read`() =
        runTest {
            seedCatalog()
            announcementRepo.announcementsFlow.value =
                listOf(
                    testAnnouncement(id = "a1", seen = true),
                    testAnnouncement(id = "a2", seen = false),
                    testAnnouncement(id = "a3", seen = false),
                )
            val vm = vm()

            advanceUntilIdle()
            assertEquals(2, content(vm).unseenAnnouncementCount)

            vm.markAnnouncementSeen(testAnnouncement(id = "a2", seen = false))
            advanceUntilIdle()
            val partiallySeen = content(vm)
            assertEquals(1, partiallySeen.unseenAnnouncementCount)
            assertTrue(partiallySeen.announcements.first { it.id == "a2" }.seen)
            assertFalse(partiallySeen.announcements.first { it.id == "a3" }.seen)

            vm.markAllAnnouncementsSeen()
            advanceUntilIdle()
            assertEquals(1, announcementRepo.markSeenCalls.size)
            val allSeen = content(vm)
            assertEquals(0, allSeen.unseenAnnouncementCount)
            assertTrue(allSeen.announcements.all { it.seen })
        }

    @Test
    fun `eligibility aggregates granted claims and refill readiness for the active wallet`() =
        runTest {
            seedCatalog()
            val account =
                testAccount(id = "acc-1").copy(
                    claimState = testClaimState(claimCount = 3, lifetimeGrantedFlop = 21, refillEligible = true),
                )
            walletRepo.accountsFlow.value = listOf(account)
            walletRepo.activeIdFlow.value = account.id
            faucetRepo.claimsByAccount.value =
                mapOf(
                    "acc-1" to
                        listOf(
                            testClaimRecord(
                                accountId = "acc-1",
                                kind = ClaimOutcomeKind.Granted,
                                amountFlop = 10,
                                requestedAtEpochMs = 30,
                            ),
                            testClaimRecord(
                                accountId = "acc-1",
                                kind = ClaimOutcomeKind.Granted,
                                amountFlop = 10,
                                requestedAtEpochMs = 20,
                            ),
                            testClaimRecord(
                                accountId = "acc-1",
                                kind = ClaimOutcomeKind.Refused,
                                amountFlop = null,
                                requestedAtEpochMs = 10,
                            ),
                        ),
                )
            val vm = vm()

            advanceUntilIdle()
            val eligibility = content(vm).eligibility

            assertTrue(eligibility.hasWallet)
            assertEquals(2, eligibility.faucetClaimCount)
            assertEquals(20, eligibility.grantedFlopTotal)
            assertEquals(3, eligibility.claimCount)
            assertEquals(21, eligibility.lifetimeGrantedFlop)
            assertEquals(true, eligibility.refillEligible)
        }

    @Test
    fun `reward history keeps the newest claims and is empty without a wallet`() =
        runTest {
            seedCatalog()
            val vm = vm()

            advanceUntilIdle()
            assertTrue(content(vm).rewardClaims.isEmpty())

            val account = testAccount(id = "acc-1")
            walletRepo.accountsFlow.value = listOf(account)
            walletRepo.activeIdFlow.value = account.id
            faucetRepo.claimsByAccount.value =
                mapOf(
                    "acc-1" to
                        (1..7).map { index ->
                            testClaimRecord(accountId = "acc-1", requestedAtEpochMs = index * 10L)
                        },
                )
            advanceUntilIdle()
            val rewards = content(vm).rewardClaims

            assertEquals(AirdropViewModel.REWARD_HISTORY_LIMIT, rewards.size)
            // The repository sorts newest first; the history keeps that order.
            assertEquals(
                (7 downTo 3).map { it * 10L },
                rewards.map { it.requestedAtEpochMs },
            )
        }

    @Test
    fun `refresh pulls faucet status and announcements once while in flight`() =
        runTest {
            seedCatalog()
            val vm = vm()

            // init already started one guarded pull; a second call is a no-op.
            vm.refresh()
            advanceUntilIdle()
            assertEquals(1, faucetRepo.refreshStatusCalls.size)
            assertEquals(1, announcementRepo.refreshCalls.size)
            assertNull(content(vm).refreshError)
            assertFalse(content(vm).refreshing)

            vm.refresh()
            advanceUntilIdle()
            assertEquals(2, faucetRepo.refreshStatusCalls.size)
            assertEquals(2, announcementRepo.refreshCalls.size)
        }

    @Test
    fun `a failing refresh surfaces an inline error and stops refreshing`() =
        runTest {
            seedCatalog()
            faucetRepo.refreshStatusError = networkError()
            val vm = vm()

            advanceUntilIdle()
            val state = content(vm)

            assertFalse(state.refreshing)
            val error = state.refreshError
            assertTrue(error != null && error.contains("offline"))
        }

    private suspend fun content(vm: AirdropViewModel): AirdropUiState.Content = vm.uiState.first { it is AirdropUiState.Content } as AirdropUiState.Content
}
