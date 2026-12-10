package com.secretarrow.flgo.feature.wallet

import com.secretarrow.flgo.core.data.model.AppSettings
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.NotificationPrefs
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.testing.FakeFaucetRepository
import com.secretarrow.flgo.testing.FakeSettingsRepository
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.MainDispatcherRule
import com.secretarrow.flgo.testing.TEST_ADDRESS
import com.secretarrow.flgo.testing.networkError
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testClaimEligibility
import com.secretarrow.flgo.testing.testClaimRecord
import com.secretarrow.flgo.testing.testFaucetStatusSnapshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class WalletViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val walletRepo = FakeWalletRepository()
    private val faucetRepo = FakeFaucetRepository()
    private val settingsRepo = FakeSettingsRepository()

    @Test
    fun `content lists accounts with the active one and the faucet status`() =
        runTest {
            val first = testAccount(id = "acc-1", name = "First")
            val second = testAccount(id = "acc-2", name = "Second")
            walletRepo.accountsFlow.value = listOf(first, second)
            walletRepo.activeIdFlow.value = "acc-2"
            faucetRepo.statusFlow.value = testFaucetStatusSnapshot()
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            val state = settledContent(vm)

            assertEquals(listOf("acc-1", "acc-2"), state.accounts.map { it.id })
            assertEquals(2, state.walletCount)
            assertEquals("acc-2", state.activeAccount?.id)
            assertEquals(listOf("acc-1", "acc-2"), state.visibleAccounts.map { it.id })
            assertNotNull(state.faucet)
            assertEquals(ClaimFlowUi.Idle, state.claim)
            assertTrue(!state.offline)
        }

    @Test
    fun `search filters by name case-insensitively and by address`() =
        runTest {
            walletRepo.accountsFlow.value =
                listOf(
                    testAccount(id = "acc-1", name = "Main wallet"),
                    testAccount(id = "acc-2", name = "Backup"),
                    testAccount(id = "acc-3", name = "Other", address = "5UniqueAddress999"),
                )
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.setSearch("backup")
            advanceUntilIdle()
            assertEquals(listOf("acc-2"), settledContent(vm).visibleAccounts.map { it.id })

            vm.setSearch("MAIN")
            advanceUntilIdle()
            assertEquals(listOf("acc-1"), settledContent(vm).visibleAccounts.map { it.id })

            vm.setSearch("uniqueaddress")
            advanceUntilIdle()
            assertEquals(listOf("acc-3"), settledContent(vm).visibleAccounts.map { it.id })

            vm.setSearch("")
            advanceUntilIdle()
            assertEquals(3, settledContent(vm).visibleAccounts.size)
        }

    @Test
    fun `claiming without any wallet fails with guidance instead of a crash`() =
        runTest {
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()

            val claim = settledContent(vm).claim
            assertTrue(claim is ClaimFlowUi.Failed)
            assertEquals(
                "Create or import a wallet before claiming from the faucet.",
                (claim as ClaimFlowUi.Failed).message,
            )
            assertTrue(faucetRepo.claimCalls.isEmpty())
        }

    @Test
    fun `beginClaim opens a review with address, expected grant and cooldown`() =
        runTest {
            setupActiveWallet()
            faucetRepo.statusFlow.value = testFaucetStatusSnapshot(grantFlop = 1, refillFlop = 10, minimumRefillSpendFlop = 0.5)
            faucetRepo.eligibilityResult = testClaimEligibility(eligible = true, expectedKind = "starter")
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()

            val claim = settledContent(vm).claim
            assertTrue(claim is ClaimFlowUi.Review)
            claim as ClaimFlowUi.Review
            assertEquals(TEST_ADDRESS, claim.address)
            assertEquals("1 FLOP starter / 10 FLOP refill (after ≥0.5 FLOP spent on inference)", claim.expectedGrant)
            assertEquals("Eligible now", claim.cooldownText)
            assertTrue(claim.eligible)
            assertTrue(faucetRepo.claimCalls.isEmpty())
        }

    @Test
    fun `confirmClaim aborts when the active wallet changed since the review`() =
        runTest {
            setupActiveWallet()
            faucetRepo.eligibilityResult = testClaimEligibility(eligible = true, expectedKind = "starter")
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            // One persistent subscriber keeps the WhileSubscribed sharing alive
            // across the whole flow, so every live.update reaches uiState.
            val seen = mutableListOf<WalletUiState>()
            val collector = launch { vm.uiState.collect { seen += it } }
            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()
            assertTrue(seen.lastOrNull()?.let { it is WalletUiState.Content && it.claim is ClaimFlowUi.Review } == true)

            // Wallet rows stay tappable while the review card is open: the
            // user switches the active wallet, then confirms the stale review.
            walletRepo.accountsFlow.value =
                listOf(
                    testAccount(id = "acc-1", address = TEST_ADDRESS),
                    testAccount(id = "acc-2", name = "Other", address = "5OtherWalletAddress"),
                )
            walletRepo.activeIdFlow.value = "acc-2"
            advanceUntilIdle()

            vm.confirmClaim()
            advanceUntilIdle()
            collector.cancel()

            val claim = (seen.lastOrNull() as? WalletUiState.Content)?.claim
            assertTrue("expected Failed, got $claim", claim is ClaimFlowUi.Failed)
            assertEquals("The active wallet changed — review the claim again.", (claim as ClaimFlowUi.Failed).message)
            assertTrue(faucetRepo.claimCalls.isEmpty())
        }

    @Test
    fun `confirming the review claims for the active wallet and maps a granted outcome`() =
        runTest {
            setupActiveWallet()
            faucetRepo.claimImpl = { accountId, autoTriggered ->
                testClaimRecord(
                    accountId = accountId,
                    kind = ClaimOutcomeKind.Granted,
                    amountFlop = 10,
                    txHash = "0xdeadbeef",
                )
            }
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()
            val refreshesBeforeClaim = walletRepo.refreshBalanceCalls.size
            vm.confirmClaim()
            advanceUntilIdle()

            val claim = settledContent(vm).claim
            assertTrue(claim is ClaimFlowUi.Outcome)
            claim as ClaimFlowUi.Outcome
            assertEquals(ClaimOutcomeKind.Granted, claim.record.kind)
            assertEquals("Granted 10 FLOP.", claim.message)
            assertEquals(listOf("acc-1" to false), faucetRepo.claimCalls)
            assertEquals(refreshesBeforeClaim + 1, walletRepo.refreshBalanceCalls.size)
            assertEquals("acc-1", walletRepo.refreshBalanceCalls.last())
        }

    @Test
    fun `daily_cap refusal maps to the shared pool retry message`() =
        runTest {
            setupActiveWallet()
            faucetRepo.claimImpl = { accountId, _ ->
                testClaimRecord(
                    accountId = accountId,
                    kind = ClaimOutcomeKind.Refused,
                    reason = "daily_cap",
                    nextFreeAtEpochMs = System.currentTimeMillis() + 3_600_000,
                )
            }
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()
            vm.confirmClaim()
            advanceUntilIdle()

            val claim = settledContent(vm).claim as ClaimFlowUi.Outcome
            assertTrue(claim.message.startsWith("Shared pool full — retry at "))
            assertTrue(claim.message.endsWith("."))
        }

    @Test
    fun `agent_daily_cap refusal maps to the wallet countdown message`() =
        runTest {
            setupActiveWallet()
            faucetRepo.claimImpl = { accountId, _ ->
                testClaimRecord(
                    accountId = accountId,
                    kind = ClaimOutcomeKind.Refused,
                    reason = "agent_daily_cap",
                    nextEligibleAtEpochMs = System.currentTimeMillis() + 7_200_000,
                )
            }
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()
            vm.confirmClaim()
            advanceUntilIdle()

            val claim = settledContent(vm).claim as ClaimFlowUi.Outcome
            assertTrue(claim.message.startsWith("Wallet hit its 24h cap — next claim in "))
            assertTrue(claim.message.contains("h "))
        }

    @Test
    fun `low_balance refusal maps to the faucet-empty message`() =
        runTest {
            setupActiveWallet()
            faucetRepo.claimImpl = { accountId, _ ->
                testClaimRecord(accountId = accountId, kind = ClaimOutcomeKind.Refused, reason = "low_balance")
            }
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()
            vm.confirmClaim()
            advanceUntilIdle()

            assertEquals(
                "Faucet out of funds, we will alert you on refill.",
                (settledContent(vm).claim as ClaimFlowUi.Outcome).message,
            )
        }

    @Test
    fun `faucet_busy refusal maps to the queued auto-retry message`() =
        runTest {
            setupActiveWallet()
            faucetRepo.claimImpl = { accountId, _ ->
                testClaimRecord(
                    accountId = accountId,
                    kind = ClaimOutcomeKind.Refused,
                    reason = "faucet_busy",
                    retryAfterSeconds = 900,
                )
            }
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()
            vm.confirmClaim()
            advanceUntilIdle()

            val claim = settledContent(vm).claim as ClaimFlowUi.Outcome
            assertTrue(claim.message.startsWith("Queue full — auto-retry scheduled at "))
        }

    @Test
    fun `a requires-web outcome opens the web faucet link`() =
        runTest {
            setupActiveWallet()
            faucetRepo.claimImpl = { accountId, _ ->
                testClaimRecord(accountId = accountId, kind = ClaimOutcomeKind.RequiresWeb)
            }
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()
            vm.confirmClaim()
            advanceUntilIdle()

            val claim = settledContent(vm).claim as ClaimFlowUi.NeedsWeb
            assertEquals("https://faucet.flop.network", claim.url)
        }

    @Test
    fun `an unknown outcome maps to the reconciling message`() =
        runTest {
            setupActiveWallet()
            faucetRepo.claimImpl = { accountId, _ ->
                testClaimRecord(accountId = accountId, kind = ClaimOutcomeKind.Unknown)
            }
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()
            vm.confirmClaim()
            advanceUntilIdle()

            assertEquals(
                "Confirming — reconciling with the same signature.",
                (settledContent(vm).claim as ClaimFlowUi.Outcome).message,
            )
        }

    @Test
    fun `an unreachable faucet fails the claim inline`() =
        runTest {
            setupActiveWallet()
            faucetRepo.claimError = networkError()
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()
            vm.confirmClaim()
            advanceUntilIdle()

            assertEquals(
                ClaimFlowUi.Failed("Faucet unreachable — check your connection and try again."),
                settledContent(vm).claim,
            )
        }

    @Test
    fun `dismissClaim clears the flow back to idle`() =
        runTest {
            setupActiveWallet()
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.beginClaim()
            advanceUntilIdle()
            vm.dismissClaim()
            advanceUntilIdle()

            assertEquals(ClaimFlowUi.Idle, settledContent(vm).claim)
        }

    @Test
    fun `setActive records the selection`() =
        runTest {
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.setActive("acc-9")
            advanceUntilIdle()

            assertEquals(listOf("acc-9"), walletRepo.setActiveCalls)
        }

    @Test
    fun `rename and delete call the repository and blank names are refused`() =
        runTest {
            val account = testAccount(id = "acc-1", name = "Old")
            walletRepo.accountsFlow.value = listOf(account)
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            vm.rename("acc-1", "  New name  ")
            advanceUntilIdle()
            assertEquals(listOf("acc-1" to "New name"), walletRepo.renameCalls)

            vm.rename("acc-1", "   ")
            advanceUntilIdle()
            assertEquals("Enter a name before saving.", settledContent(vm).actionError)
            assertEquals(1, walletRepo.renameCalls.size)

            vm.clearActionError()
            advanceUntilIdle()
            assertEquals(null, settledContent(vm).actionError)

            vm.delete("acc-1")
            advanceUntilIdle()
            assertEquals(listOf("acc-1"), walletRepo.deleteCalls)
        }

    @Test
    fun `auto-claim setting is surfaced for the faucet hint`() =
        runTest {
            settingsRepo.settingsFlow.value =
                AppSettings(notifications = NotificationPrefs(autoClaimEnabled = true))
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            assertTrue(settledContent(vm).autoClaimEnabled)
        }

    @Test
    fun `claim prediction tracks the active wallet and switches with it`() =
        runTest {
            walletRepo.accountsFlow.value =
                listOf(
                    testAccount(id = "acc-1", name = "First"),
                    testAccount(id = "acc-2", name = "Second"),
                )
            walletRepo.activeIdFlow.value = "acc-1"
            faucetRepo.eligibilityResult = testClaimEligibility(eligible = true, expectedKind = "starter")
            val vm = WalletViewModel(walletRepo, faucetRepo, settingsRepo)

            advanceUntilIdle()
            val starter = settledContent(vm)
            assertEquals("starter", starter.claimPrediction?.expectedKind)
            assertEquals(true, starter.claimPrediction?.eligible)

            // Switching the active wallet recomputes the prediction for the new one.
            faucetRepo.eligibilityResult =
                testClaimEligibility(
                    eligible = false,
                    reason = "Refill requires spending about 0.5 FLOP of test FLOP on inference first",
                    expectedKind = "refill",
                )
            vm.setActive("acc-2")
            advanceUntilIdle()
            val refill = settledContent(vm)
            assertEquals("acc-2", refill.activeAccount?.id)
            assertEquals("refill", refill.claimPrediction?.expectedKind)
            assertEquals(false, refill.claimPrediction?.eligible)
            assertTrue(faucetRepo.eligibilityCalls.contains("acc-2"))
        }

    private fun setupActiveWallet() {
        val account: WalletAccount = testAccount(id = "acc-1", address = TEST_ADDRESS)
        walletRepo.accountsFlow.value = listOf(account)
        walletRepo.activeIdFlow.value = account.id
    }

    /** First settled content state (refresh finished), skipping the transient one. */
    private suspend fun settledContent(vm: WalletViewModel): WalletUiState.Content = vm.uiState.first { it is WalletUiState.Content && !it.refreshing } as WalletUiState.Content
}
