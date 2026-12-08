package com.secretarrow.flgo.core.ai

import com.secretarrow.flgo.core.data.model.AirdropTask
import com.secretarrow.flgo.core.data.model.Announcement
import com.secretarrow.flgo.core.data.model.Campaign
import com.secretarrow.flgo.core.data.model.ClaimRecord
import com.secretarrow.flgo.core.data.model.FaucetClaimState
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.core.data.model.GuideContent
import com.secretarrow.flgo.core.data.model.NetworkStats
import com.secretarrow.flgo.core.data.model.TaskState
import com.secretarrow.flgo.testing.TEST_ADDRESS
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testAnnouncement
import com.secretarrow.flgo.testing.testBalance
import com.secretarrow.flgo.testing.testCampaign
import com.secretarrow.flgo.testing.testClaimEligibility
import com.secretarrow.flgo.testing.testClaimRecord
import com.secretarrow.flgo.testing.testFaucetStatusSnapshot
import com.secretarrow.flgo.testing.testNetworkStats
import com.secretarrow.flgo.testing.testTask
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tool catalog shape, ToolExecutor dispatch and the read-only claim plan. */
class AiToolsTest {
    private val fake = FakeAssistantToolContext()
    private val executor = ToolExecutor(fake)

    @Test
    fun `assistant tool specs form a valid OpenAI tools array`() {
        val entries = buildToolsArray(assistantToolSpecs()).filterIsInstance<JsonObject>()

        assertEquals(
            listOf(
                "get_faucet_status",
                "get_wallet_overview",
                "get_task_progress",
                "get_campaigns",
                "get_guide_sections",
                "get_network_stats",
                "get_claim_history",
                "get_announcements",
                "prepare_faucet_claim",
            ),
            entries.map { entry -> entry.objAt("function")!!.field("name") },
        )
        entries.forEach { entry ->
            assertEquals("function", entry.field("type"))
            val function = entry.objAt("function")!!
            assertTrue(function.field("description")!!.isNotEmpty())
            assertEquals("object", function.objAt("parameters")!!.field("type"))
        }
        val prepare = entries.last().objAt("function")!!.objAt("parameters")!!
        assertEquals("accountId", (prepare.arrayAt("required")!!.first() as? JsonPrimitive)?.content)
    }

    @Test
    fun `get_faucet_status returns the cached faucet snapshot`() =
        runTest {
            val root = Json.parseToJsonElement(executor.execute("get_faucet_status", "{}")).jsonObject

            assertEquals("ok", root.field("status"))
            assertEquals(1L, root.longAt("grantFlop"))
            assertEquals(10L, root.longAt("refillFlop"))
            assertEquals(86_400L, root.longAt("cooldownSeconds"))
            assertTrue(root.boolAt("funded") == true)
        }

    @Test
    fun `get_faucet_status reports unavailable without a snapshot`() =
        runTest {
            fake.faucetStatusResult = null

            val root = Json.parseToJsonElement(executor.execute("get_faucet_status", "{}")).jsonObject

            assertTrue(root.field("error")!!.contains("faucet status unavailable"))
        }

    @Test
    fun `get_wallet_overview returns addresses balances and claim states only`() =
        runTest {
            val result = executor.execute("get_wallet_overview", "{}")
            val root = Json.parseToJsonElement(result).jsonObject

            assertEquals("account-1", root.field("activeAccountId"))
            val wallets = root.arrayAt("wallets")!!
            assertEquals(2, wallets.size)
            val first = wallets.first() as? JsonObject
            assertEquals(TEST_ADDRESS, first?.field("address"))
            assertEquals("1.5", first?.field("freeFlop"))
            assertEquals("Granted", first?.objAt("claimState")?.field("lastOutcomeKind"))
            assertNull((wallets[1] as? JsonObject)?.objAt("claimState"))
            // Seeds and DID secrets are structurally absent from the result.
            assertFalse(result.contains("mnemonic", ignoreCase = true))
            assertFalse(result.contains("seed"))
            assertFalse(result.contains("secret"))
        }

    @Test
    fun `get_task_progress returns the checklist with done counts`() =
        runTest {
            val root = Json.parseToJsonElement(executor.execute("get_task_progress", "{}")).jsonObject

            assertEquals("1", root.field("doneCount"))
            assertEquals("2", root.field("totalCount"))
            val tasks = root.arrayAt("tasks")!!
            assertEquals("t1", (tasks.first() as? JsonObject)?.field("taskId"))
            assertEquals("true", (tasks.first() as? JsonObject)?.field("done"))
            assertEquals("Setup", (tasks.first() as? JsonObject)?.field("category"))
            assertEquals("false", (tasks[1] as? JsonObject)?.field("done"))
        }

    @Test
    fun `get_campaigns returns the tracked campaigns`() =
        runTest {
            val result = executor.execute("get_campaigns", "{}")

            assertTrue(result.contains("\"id\":\"genesis\""))
            assertTrue(result.contains("\"phase\":\"Unscored\""))
            assertTrue(result.contains("\"status\":\"Active\""))
        }

    @Test
    fun `get_guide_sections returns the bundled guide`() =
        runTest {
            val result = executor.execute("get_guide_sections", "{}")
            assertTrue(result.contains("\"updatedAt\":\"2026-12-07\""))

            fake.guideResult = null
            val missing = executor.execute("get_guide_sections", "{}")
            assertTrue(missing.contains("guide unavailable"))
        }

    @Test
    fun `get_network_stats returns the cached stats and reports when unsynced`() =
        runTest {
            val result = executor.execute("get_network_stats", "{}")
            assertTrue(result.contains("\"headBlock\":980903"))

            fake.networkStatsResult = null
            val missing = executor.execute("get_network_stats", "{}")
            assertTrue(missing.contains("network stats unavailable"))
        }

    @Test
    fun `get_claim_history filters by account and validates arguments`() =
        runTest {
            val all = executor.execute("get_claim_history", "")
            assertEquals(listOf<String?>(null), fake.claimHistoryCalls)
            assertTrue(all.contains("\"accountId\":\"account-1\""))

            executor.execute("get_claim_history", """{"accountId":"account-2"}""")
            assertEquals(listOf(null, "account-2"), fake.claimHistoryCalls)

            val wrongType = executor.execute("get_claim_history", """{"accountId":42}""")
            assertTrue(wrongType.contains("accountId must be a string"))

            val badJson = executor.execute("get_claim_history", "not json")
            assertTrue(badJson.contains("arguments must be a JSON object"))
        }

    @Test
    fun `get_announcements returns the recent announcements`() =
        runTest {
            val result = executor.execute("get_announcements", "{}")

            assertTrue(result.contains("\"id\":\"ann-1\""))
            assertTrue(result.contains("\"source\":\"DOCS\""))
        }

    @Test
    fun `prepare_faucet_claim returns a plan with eligibility and instruction, never an execution`() =
        runTest {
            val result = executor.execute("prepare_faucet_claim", """{"accountId":"account-1"}""")
            val root = Json.parseToJsonElement(result).jsonObject

            assertEquals("account-1", root.field("accountId"))
            assertEquals(false, root.boolAt("eligible"))
            assertEquals("cooldown active", root.field("reason"))
            assertEquals(86_400_000L, root.longAt("nextEligibleAtEpochMs"))
            assertEquals("starter", root.field("expectedKind"))
            assertEquals(10L, root.longAt("expectedAmountFlop"))
            val instruction = root.field("instruction")!!
            assertTrue(instruction.contains("Wallet tab"))
            assertTrue(instruction.contains("never executes claims"))
            // A plan was built — and nothing else ran: no execution, no transaction fields.
            assertEquals(listOf("account-1"), fake.planCalls)
            assertFalse(result.contains("txHash"))
            assertFalse(result.contains("granted"))

            val missing = executor.execute("prepare_faucet_claim", "{}")
            assertTrue(missing.contains("accountId is required"))
        }

    @Test
    fun `unknown tool returns an error JSON`() =
        runTest {
            val root = Json.parseToJsonElement(executor.execute("no_such_tool", "{}")).jsonObject

            assertEquals("unknown tool", root.field("error"))
        }

    @Test
    fun `provider failures become error JSON instead of crashing`() =
        runTest {
            fake.walletOverviewError = IOException("store broken")

            val root = Json.parseToJsonElement(executor.execute("get_wallet_overview", "{}")).jsonObject

            assertTrue(root.field("error")!!.contains("store broken"))
        }

    @Test
    fun `buildFaucetClaimPlan maps eligibility and status into an honest plan`() {
        val account = testAccount(id = "account-1", balance = testBalance(freeFlop = "1.5"))

        val starter = buildFaucetClaimPlan(account, testClaimEligibility(eligible = true), testFaucetStatusSnapshot())
        assertTrue(starter.eligible)
        assertEquals("starter", starter.expectedKind)
        assertEquals(1L, starter.expectedAmountFlop)
        assertTrue(starter.instruction.contains("never executes claims"))

        val refill =
            buildFaucetClaimPlan(
                account,
                testClaimEligibility(eligible = false, reason = "cooldown", nextEligibleAtEpochMs = 5L, expectedKind = "refill"),
                testFaucetStatusSnapshot(),
            )
        assertFalse(refill.eligible)
        assertEquals(5L, refill.nextEligibleAtEpochMs)
        assertEquals(10L, refill.expectedAmountFlop)

        val offline = buildFaucetClaimPlan(account, testClaimEligibility(), null)
        assertNull(offline.expectedAmountFlop)
    }
}

/** In-memory [AssistantToolContext] with call recording for the filtering tools. */
private class FakeAssistantToolContext : AssistantToolContext {
    var faucetStatusResult: FaucetStatusSnapshot? = testFaucetStatusSnapshot()
    var walletOverviewResult: WalletOverview =
        WalletOverview(
            activeAccountId = "account-1",
            wallets =
                listOf(
                    ToolWallet(
                        accountId = "account-1",
                        name = "Account 1",
                        address = TEST_ADDRESS,
                        freeFlop = "1.5",
                        reservedFlop = "0",
                        claimState =
                            FaucetClaimState(
                                lastOutcomeKind = "Granted",
                                lastClaimAtEpochMs = 0L,
                                nextEligibleAtEpochMs = 86_400_000L,
                                lifetimeGrantedFlop = 10,
                                claimCount = 1,
                                refillEligible = false,
                            ),
                    ),
                    ToolWallet(accountId = "account-2", name = "Account 2", address = "5SecondAddress"),
                ),
        )
    var walletOverviewError: Throwable? = null
    var taskProgressResult: List<Pair<AirdropTask, TaskState>> =
        listOf(
            testTask(id = "t1", title = "Create a wallet") to TaskState(taskId = "t1", done = true),
            testTask(id = "t2", title = "Claim from the faucet") to TaskState(taskId = "t2", done = false),
        )
    var campaignsResult: List<Campaign> = listOf(testCampaign())
    var guideResult: GuideContent? = GuideContent(updatedAt = "2026-12-07", sections = emptyList())
    var networkStatsResult: NetworkStats? = testNetworkStats()
    var claimHistoryResult: List<ClaimRecord> = listOf(testClaimRecord(accountId = "account-1"))
    var announcementsResult: List<Announcement> = listOf(testAnnouncement())
    var planResult: FaucetClaimPlan =
        FaucetClaimPlan(
            accountId = "account-1",
            address = TEST_ADDRESS,
            walletName = "Account 1",
            eligible = false,
            reason = "cooldown active",
            nextEligibleAtEpochMs = 86_400_000L,
            expectedKind = "starter",
            expectedAmountFlop = 10,
            instruction = CLAIM_PLAN_INSTRUCTION,
        )

    val claimHistoryCalls = mutableListOf<String?>()
    val planCalls = mutableListOf<String>()

    override suspend fun faucetStatus(): FaucetStatusSnapshot? = faucetStatusResult

    override suspend fun walletOverview(): WalletOverview {
        walletOverviewError?.let { throw it }
        return walletOverviewResult
    }

    override suspend fun taskProgress(): List<Pair<AirdropTask, TaskState>> = taskProgressResult

    override suspend fun campaigns(): List<Campaign> = campaignsResult

    override suspend fun guide(): GuideContent? = guideResult

    override suspend fun networkStats(): NetworkStats? = networkStatsResult

    override suspend fun claimHistory(accountId: String?): List<ClaimRecord> {
        claimHistoryCalls += accountId
        return claimHistoryResult
    }

    override suspend fun announcements(): List<Announcement> = announcementsResult

    override suspend fun faucetClaimPlan(accountId: String): FaucetClaimPlan {
        planCalls += accountId
        return planResult
    }
}

private fun JsonObject.field(key: String): String? = (this[key] as? JsonPrimitive)?.content

private fun JsonObject.longAt(key: String): Long? = field(key)?.toLongOrNull()

private fun JsonObject.boolAt(key: String): Boolean? = field(key)?.let { it == "true" }

private fun JsonObject.objAt(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.arrayAt(key: String): JsonArray? = this[key] as? JsonArray
