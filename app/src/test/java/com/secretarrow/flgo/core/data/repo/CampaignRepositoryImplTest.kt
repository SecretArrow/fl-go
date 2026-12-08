package com.secretarrow.flgo.core.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.secretarrow.flgo.core.data.model.CampaignPhase
import com.secretarrow.flgo.core.data.model.CampaignStatus
import com.secretarrow.flgo.testing.FakeTaskStateDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [CampaignRepositoryImpl] with the real bundled campaigns.json asset
 * (mirrors [AirdropRepositoryImplTest]) plus an inline-JSON constructor path
 * for field, default and malformed-input coverage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CampaignRepositoryImplTest {
    private lateinit var context: Context
    private lateinit var repo: CampaignRepositoryImpl

    /** Small inline catalog exercising every field and the parse defaults. */
    private val inlineCampaignsJson =
        """
        {
          "updatedAt": "2026-12-08",
          "campaigns": [
            {
              "id": "inline-campaign",
              "title": "Inline Campaign",
              "status": "Upcoming",
              "phase": "Scored",
              "summary": "Settled spend earns vouchers.",
              "sourceUrl": "https://example.com/campaign",
              "sourceLabel": "Example docs",
              "checklistTaskIds": ["task-a", "task-b"],
              "rewardSummary": "Example rewards",
              "keyDates": [
                {"label": "Official date", "url": "https://example.com/date", "estimate": false},
                {"label": "Guessed date", "url": "https://example.com/guess", "estimate": true}
              ],
              "estimate": false
            },
            {
              "id": "minimal-campaign",
              "summary": "Only the required fields."
            }
          ]
        }
        """.trimIndent()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        repo = CampaignRepositoryImpl(context)
    }

    @Test
    fun `loads the bundled campaign catalog`() =
        runTest {
            val campaigns = repo.campaigns.first()

            assertEquals(5, campaigns.size)
            assertEquals(
                listOf(
                    "genesis-testnet",
                    "voucher-campaign",
                    "validator-onboarding",
                    "mining-onboarding",
                    "devnet-campaign",
                ),
                campaigns.map { it.id },
            )
        }

    @Test
    fun `genesis campaign parses status phase rewards and key dates`() =
        runTest {
            val genesis = repo.campaigns.first().single { it.id == "genesis-testnet" }

            assertEquals("FLOP Testnet — Genesis Campaign", genesis.title)
            assertEquals(CampaignStatus.Active, genesis.status)
            assertEquals(CampaignPhase.Unscored, genesis.phase)
            assertEquals("https://docs.flop.network/docs/testnet-and-timeline", genesis.sourceUrl)
            assertEquals("FLOP docs", genesis.sourceLabel)
            assertTrue(genesis.summary.contains("24 November 2026"))
            assertTrue(genesis.summary.contains("448,897"))
            assertEquals(
                "Genesis airdrop pool: 4,400,000,000 FLOP (24.3% of year-10 supply) — miners 1.2B, agents 1.2B, validator bonds 1.2B, reserve/incentives 800M.",
                genesis.rewardSummary,
            )
            assertEquals(3, genesis.keyDates.size)
            assertTrue(genesis.keyDates[0].label.contains("official"))
        }

    @Test
    fun `estimate flags are parsed and surfaced honestly`() =
        runTest {
            val campaigns = repo.campaigns.first()

            val genesis = campaigns.single { it.id == "genesis-testnet" }
            // The genesis campaign contains community-estimated dates → the
            // campaign-level estimate flag is derived as true.
            assertTrue(genesis.estimate)
            assertEquals(
                listOf("Snapshot expected ~late February 2027 (estimate)", "Genesis expected Q1 2027 (estimate)"),
                genesis.keyDates.filter { it.label.endsWith("(estimate)") }.map { it.label },
            )
            assertEquals("https://docs.flop.network/docs/testnet-and-timeline", genesis.keyDates[0].url)

            val voucher = campaigns.single { it.id == "voucher-campaign" }
            assertEquals(CampaignStatus.Upcoming, voucher.status)
            assertEquals(CampaignPhase.Scored, voucher.phase)
            assertFalse(voucher.estimate)
            // Dates absent — nothing was invented.
            assertTrue(voucher.keyDates.isEmpty())

            assertEquals(CampaignStatus.Active, campaigns.single { it.id == "validator-onboarding" }.status)
            assertEquals(CampaignStatus.Active, campaigns.single { it.id == "mining-onboarding" }.status)
            val devnet = campaigns.single { it.id == "devnet-campaign" }
            assertEquals(CampaignStatus.Completed, devnet.status)
            assertEquals(CampaignPhase.Completed, devnet.phase)
            assertTrue(devnet.keyDates.isEmpty())
        }

    @Test
    fun `checklist task ids reference the bundled tasks_json catalog`() =
        runTest {
            val taskIds =
                AirdropRepositoryImpl(context, FakeTaskStateDao())
                    .tasks
                    .first()
                    .map { it.id }
                    .toSet()
            val campaigns = repo.campaigns.first()

            assertTrue(campaigns.flatMap { it.checklistTaskIds }.all { it in taskIds })
            val genesis = campaigns.single { it.id == "genesis-testnet" }
            assertTrue(genesis.checklistTaskIds.containsAll(listOf("create-wallet", "daily-faucet", "inference-spend")))
        }

    @Test
    fun `inline campaigns json parses fields and defaults`() =
        runTest {
            val inlineRepo = CampaignRepositoryImpl { inlineCampaignsJson }

            val campaigns = inlineRepo.campaigns.first()
            assertEquals(2, campaigns.size)

            val full = campaigns[0]
            assertEquals("Inline Campaign", full.title)
            assertEquals(CampaignStatus.Upcoming, full.status)
            assertEquals(CampaignPhase.Scored, full.phase)
            assertEquals("https://example.com/campaign", full.sourceUrl)
            assertEquals(listOf("task-a", "task-b"), full.checklistTaskIds)
            assertEquals("Example rewards", full.rewardSummary)
            assertEquals("Official date", full.keyDates[0].label)
            // The estimated key date keeps its marker in the TaskLink label.
            assertEquals("Guessed date (estimate)", full.keyDates[1].label)
            // A campaign with any estimated key date is itself flagged as an estimate.
            assertTrue(full.estimate)

            val minimal = campaigns[1]
            assertEquals("minimal-campaign", minimal.id)
            // Unknown/absent status and phase fall back to Active/Unscored.
            assertEquals(CampaignStatus.Active, minimal.status)
            assertEquals(CampaignPhase.Unscored, minimal.phase)
            assertFalse(minimal.estimate)
            assertNull(minimal.rewardSummary)
            assertTrue(minimal.checklistTaskIds.isEmpty())
            assertTrue(minimal.keyDates.isEmpty())
        }

    @Test
    fun `malformed json degrades to an empty catalog`() =
        runTest {
            val brokenRepo = CampaignRepositoryImpl { "not json {" }

            assertTrue(brokenRepo.campaigns.first().isEmpty())
        }
}
