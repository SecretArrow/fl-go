package com.secretarrow.flgo.feature.wallet

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import com.secretarrow.flgo.core.FlCoreBridge
import com.secretarrow.flgo.core.crypto.CryptoVault
import com.secretarrow.flgo.core.data.repo.ActivityRepository
import com.secretarrow.flgo.core.data.repo.AiRepository
import com.secretarrow.flgo.core.data.repo.AirdropRepository
import com.secretarrow.flgo.core.data.repo.AnnouncementRepository
import com.secretarrow.flgo.core.data.repo.CampaignRepository
import com.secretarrow.flgo.core.data.repo.FaucetRepository
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.data.repo.StatsRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.designsystem.FlTheme
import com.secretarrow.flgo.core.notifications.Notifier
import com.secretarrow.flgo.di.BindsModule
import com.secretarrow.flgo.testing.FakeActivityRepository
import com.secretarrow.flgo.testing.FakeAiRepository
import com.secretarrow.flgo.testing.FakeAirdropRepository
import com.secretarrow.flgo.testing.FakeAnnouncementRepository
import com.secretarrow.flgo.testing.FakeCampaignRepository
import com.secretarrow.flgo.testing.FakeCryptoVault
import com.secretarrow.flgo.testing.FakeFaucetRepository
import com.secretarrow.flgo.testing.FakeFlCoreBridge
import com.secretarrow.flgo.testing.FakeNotifier
import com.secretarrow.flgo.testing.FakeSettingsRepository
import com.secretarrow.flgo.testing.FakeStatsRepository
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.HiltTestActivity
import com.secretarrow.flgo.testing.RecordingNav
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testClaimEligibility
import com.secretarrow.flgo.testing.testFaucetStatusSnapshot
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The real WalletScreen with its Hilt-created WalletViewModel, but with every
 * repository interface replaced by in-memory fakes (AirdropScreenTest pattern).
 * Covers the review-then-confirm claim flow and the searchable wallet list.
 */
@UninstallModules(BindsModule::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = dagger.hilt.android.testing.HiltTestApplication::class, sdk = [36])
class WalletScreenTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<HiltTestActivity>()

    private val fakeWallet = FakeWalletRepository()
    private val fakeFaucet = FakeFaucetRepository()
    private val nav = RecordingNav()

    @BindValue
    @JvmField
    val bridge: FlCoreBridge = FakeFlCoreBridge()

    @BindValue
    @JvmField
    val vault: CryptoVault = FakeCryptoVault()

    @BindValue
    @JvmField
    val walletRepo: WalletRepository = fakeWallet

    @BindValue
    @JvmField
    val faucetRepo: FaucetRepository = fakeFaucet

    @BindValue
    @JvmField
    val activityRepo: ActivityRepository = FakeActivityRepository()

    @BindValue
    @JvmField
    val settingsRepo: SettingsRepository = FakeSettingsRepository()

    @BindValue
    @JvmField
    val airdropRepo: AirdropRepository = FakeAirdropRepository()

    @BindValue
    @JvmField
    val statsRepo: StatsRepository = FakeStatsRepository()

    @BindValue
    @JvmField
    val aiRepo: AiRepository = FakeAiRepository()

    @BindValue
    @JvmField
    val campaignRepo: CampaignRepository = FakeCampaignRepository()

    @BindValue
    @JvmField
    val announcementRepo: AnnouncementRepository = FakeAnnouncementRepository()

    @BindValue
    @JvmField
    val notifier: Notifier = FakeNotifier()

    @Before
    fun setUp() {
        hiltRule.inject()
        fakeWallet.accountsFlow.value =
            listOf(
                testAccount(id = "acc-1", name = "Main wallet"),
                testAccount(id = "acc-2", name = "Backup"),
            )
        fakeWallet.activeIdFlow.value = "acc-1"
        fakeFaucet.statusFlow.value = testFaucetStatusSnapshot()
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(30_000) {
            composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun walletScreen_showsTheActiveWalletAndTheCountBadge() {
        composeRule.setContent { FlTheme { WalletScreen(nav) } }

        waitForText("Main wallet")
        composeRule.onNodeWithText("Main wallet").assertIsDisplayed()
        waitForText("2 / 1000")
        assertTrue(
            composeRule.onAllNodesWithText("2 / 1000", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun walletScreen_claimOpensReviewAndConfirmExecutesTheGrantedOutcome() {
        composeRule.setContent { FlTheme { WalletScreen(nav) } }

        waitForText("Main wallet")
        // Clicks are injected at the node's current position and are lost when that
        // position is outside the window, so every tap below first scrolls its node
        // fully into view (AirdropScreenTest pattern).
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasTestTag("active_claim"))
        composeRule.onNodeWithTag("active_claim").performClick()

        waitForText("Review faucet claim")
        composeRule.onNodeWithText("Review faucet claim").assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodesWithText("1 FLOP starter / 10 FLOP refill", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )

        // Coordinate injection is fragile here (the tall review card grows with
        // animateContentSize and the Robolectric window is short), so the confirm
        // tap is dispatched through the button's OnClick semantics action — the
        // same lambda a real tap would run.
        composeRule.onNodeWithTag("claim_confirm").performSemanticsAction(SemanticsActions.OnClick) { it() }
        // The raw semantics action does not run the Espresso idle sync, so the
        // confirm coroutine stays queued behind the paused Robolectric looper
        // (it suspends on the combine()-based activeAccount.first()). Drain the
        // looper explicitly before waiting for the recorded claim call.
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitUntil(30_000) { fakeFaucet.claimCalls.isNotEmpty() }
        waitForText("Granted 10 FLOP.")
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasText("Granted 10 FLOP.", substring = true))
        composeRule.onNodeWithText("Granted 10 FLOP.", substring = true).assertIsDisplayed()

        assertEquals(listOf("acc-1" to false), fakeFaucet.claimCalls)
    }

    @Test
    fun walletScreen_searchFiltersTheWalletList() {
        composeRule.setContent { FlTheme { WalletScreen(nav) } }

        waitForText("Main wallet")
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasTestTag("wallet_search"))
        composeRule.onNodeWithTag("wallet_search").performTextInput("backup")

        // The filtered row renders below the fold; scroll it into composition first.
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasText("Backup"))
        waitForText("Backup")
        composeRule.onNodeWithText("Backup").assertIsDisplayed()
        // The accounts header switches from the plain count to "filtered of total";
        // it sits above the row, so scroll back up before asserting it.
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasText("1 of 2"))
        waitForText("1 of 2")
        assertTrue(
            composeRule.onAllNodesWithText("1 of 2", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun walletScreen_emptySearchShowsNoMatchBanner() {
        composeRule.setContent { FlTheme { WalletScreen(nav) } }

        waitForText("Main wallet")
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasTestTag("wallet_search"))
        composeRule.onNodeWithTag("wallet_search").performTextInput("nope-nothing")

        // The no-match banner renders below the fold; scroll it into composition.
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasText("No wallets match", substring = true))
        waitForText("No wallets match")
        assertTrue(
            composeRule.onAllNodesWithText("No wallets match", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun walletScreen_modeChipPredictsStarterForAFreshWallet() {
        // The default fake eligibility is a ready starter (fresh wallet) prediction.
        composeRule.setContent { FlTheme { WalletScreen(nav) } }

        waitForText("Main wallet")
        // The chip renders under the readiness chip on the active-wallet card.
        composeRule
            .onNodeWithTag("wallet_list")
            .performScrollToNode(hasTestTag("claim_mode_chip"))
        waitForText("Predicted: starter grant")
        assertTrue(
            composeRule
                .onAllNodesWithText("Predicted: starter grant", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
        // The honest expectation line under the chip.
        waitForText("Starter grant expected")
        assertTrue(
            composeRule
                .onAllNodesWithText("Starter grant expected — first claim for this wallet.", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }

    @Test
    fun walletScreen_modeChipShowsRefillWithTheBlockerReason() {
        // Refill prediction that is currently blocked by the spend gate.
        fakeFaucet.eligibilityResult =
            testClaimEligibility(
                eligible = false,
                reason = "Refill requires spending about 0.5 FLOP of test FLOP on inference first",
                expectedKind = "refill",
            )
        composeRule.setContent { FlTheme { WalletScreen(nav) } }

        waitForText("Main wallet")
        composeRule
            .onNodeWithTag("wallet_list")
            .performScrollToNode(hasTestTag("claim_mode_chip"))
        waitForText("Predicted: refill grant")
        assertTrue(
            composeRule
                .onAllNodesWithText("Predicted: refill grant", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
        // The reason line names the blocker verbatim — the honest local estimate.
        waitForText("Refill requires spending about 0.5 FLOP")
        assertTrue(
            composeRule
                .onAllNodesWithText("Refill requires spending about 0.5 FLOP", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }

    @Test
    fun walletScreen_switcherPanelSwitchesTheActiveWalletManually() {
        composeRule.setContent { FlTheme { WalletScreen(nav) } }

        waitForText("Main wallet")
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasTestTag("toggle_switcher"))
        composeRule.onNodeWithTag("toggle_switcher").performClick()

        waitForText("Search wallets")
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasTestTag("switcher_search"))
        composeRule.onNodeWithTag("switcher_search").performTextInput("Backup")

        // The picker narrows to the one matching wallet; tap it through the click
        // semantics action (coordinate injection is fragile in the short window),
        // the same lambda a real tap would run.
        composeRule
            .onNodeWithTag("switcher_option_acc-2")
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        // The raw semantics action does not run the Espresso idle sync, so the
        // switch coroutine stays queued behind the paused Robolectric looper.
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("acc-2"), fakeWallet.setActiveCalls)
        // The active-wallet check mark moves to the picked wallet's picker row.
        composeRule.waitUntil(30_000) {
            composeRule
                .onAllNodesWithContentDescription("Currently active wallet")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    @Test
    fun walletScreen_switcherSearchWithoutMatchesShowsInlineHint() {
        composeRule.setContent { FlTheme { WalletScreen(nav) } }

        waitForText("Main wallet")
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasTestTag("toggle_switcher"))
        composeRule.onNodeWithTag("toggle_switcher").performClick()

        waitForText("Search wallets")
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasTestTag("switcher_search"))
        composeRule.onNodeWithTag("switcher_search").performTextInput("nope-nothing")

        // The inline no-match hint renders under the picker search field.
        composeRule.onNodeWithTag("wallet_list").performScrollToNode(hasTestTag("switcher_search"))
        waitForText("No wallets match")
        assertTrue(
            composeRule.onAllNodesWithText("No wallets match", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        // The storage counter against the 1000-wallet cap stays in the panel.
        waitForText("2 / 1000 wallets stored")
    }
}
