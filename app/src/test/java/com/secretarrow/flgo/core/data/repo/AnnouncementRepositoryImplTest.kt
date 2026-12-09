package com.secretarrow.flgo.core.data.repo

import com.secretarrow.flgo.core.FlCoreBridge
import com.secretarrow.flgo.core.FlCoreException
import com.secretarrow.flgo.core.chain.AnnouncementClient
import com.secretarrow.flgo.core.data.db.AnnouncementDao
import com.secretarrow.flgo.core.data.db.AnnouncementEntity
import com.secretarrow.flgo.core.data.model.AccountBalance
import com.secretarrow.flgo.core.data.model.AiChatResult
import com.secretarrow.flgo.core.data.model.AiMessage
import com.secretarrow.flgo.core.data.model.AiProviderConfig
import com.secretarrow.flgo.core.data.model.AnnouncementSource
import com.secretarrow.flgo.core.data.model.CoreVersion
import com.secretarrow.flgo.core.data.model.DidKey
import com.secretarrow.flgo.core.data.model.FaucetChainInfo
import com.secretarrow.flgo.core.data.model.FaucetClaimResult
import com.secretarrow.flgo.core.data.model.FaucetClaimV2Result
import com.secretarrow.flgo.core.data.model.FaucetPoolSnapshot
import com.secretarrow.flgo.core.data.model.FaucetStatus
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.core.data.model.MinerInfo
import com.secretarrow.flgo.core.data.model.NetworkStats
import com.secretarrow.flgo.core.net.FlHttp
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [AnnouncementRepositoryImpl] with a fake client, an in-memory DAO and a fake
 * bridge: new-item counting, dedupe across refreshes, faucet transitions,
 * per-source failure isolation and the seen state.
 */
class AnnouncementRepositoryImplTest {
    private lateinit var dao: FakeAnnouncementDao
    private lateinit var client: FakeAnnouncementClient
    private lateinit var bridge: FakeFaucetBridge
    private lateinit var repo: AnnouncementRepositoryImpl

    private val docsPage =
        AnnouncementClient.DocsPage(
            title = "FAQ: Testnet & Launch Timeline",
            url = "https://docs.flop.network/docs/testnet-and-timeline",
            description = "Testnet and mainnet timelines, participation, rewards and launch status.",
        )

    private val sdkRelease =
        AnnouncementClient.ReleaseEntry(
            id = "tag:github.com,2008:Repository/1439232568/sdk/v0.16.0",
            title = "sdk v0.16.0",
            updatedIso = "2026-12-07T15:18:30Z",
            url = "https://github.com/flop-labs/network/releases/tag/sdk%2Fv0.16.0",
        )

    private val cliRelease =
        AnnouncementClient.ReleaseEntry(
            id = "tag:github.com,2008:Repository/1439232568/cli/v0.11.1",
            title = "cli v0.11.1",
            updatedIso = "2026-12-07T15:32:48Z",
            url = "https://github.com/flop-labs/network/releases/tag/cli%2Fv0.11.1",
        )

    @Before
    fun setUp() {
        dao = FakeAnnouncementDao()
        client = FakeAnnouncementClient()
        bridge = FakeFaucetBridge()
        repo = AnnouncementRepositoryImpl(dao, client, bridge)
    }

    @Test
    fun `first refresh stores docs and release items and counts them as new`() =
        runTest {
            client.docsPages = listOf(docsPage)
            client.releases = listOf(sdkRelease)
            bridge.statusV2 = faucetSnapshot(funded = true)

            // 1 docs page + 1 release + the first-observed faucet baseline.
            assertEquals(3, repo.refresh())

            val items = repo.announcements.first()
            assertEquals(3, items.size)
            val docs = items.single { it.source == AnnouncementSource.DOCS }
            assertEquals("Docs updated: FAQ: Testnet & Launch Timeline", docs.title)
            assertEquals("https://docs.flop.network/docs/testnet-and-timeline", docs.url)
            assertEquals("Testnet and mainnet timelines, participation, rewards and launch status.", docs.summary)
            assertTrue(docs.id.startsWith("docs:docs.flop.network/docs/testnet-and-timeline:"))
            val release = items.single { it.source == AnnouncementSource.RELEASES }
            assertEquals("Network release: sdk v0.16.0", release.title)
            assertEquals(Instant.parse("2026-12-07T15:18:30Z").toEpochMilli(), release.publishedAtEpochMs)
            val faucet = items.single { it.source == AnnouncementSource.FAUCET }
            assertEquals("Faucet refilled — balance 75880346 FLOP", faucet.title)
            assertEquals(3, repo.unseenCount.first())
        }

    @Test
    fun `second refresh with the same ids returns zero new items`() =
        runTest {
            bridge.statusV2 = faucetSnapshot(funded = true)
            client.releases = listOf(sdkRelease)

            assertEquals(2, repo.refresh()) // 1 release + the faucet baseline
            assertEquals(0, repo.refresh())
            assertEquals(2, repo.announcements.first().size)
        }

    @Test
    fun `a new release counts as one new item`() =
        runTest {
            client.releases = listOf(sdkRelease)
            assertEquals(1, repo.refresh())

            client.releases = listOf(sdkRelease, cliRelease)
            assertEquals(1, repo.refresh())
            assertEquals(2, repo.announcements.first().count { it.source == AnnouncementSource.RELEASES })
        }

    @Test
    fun `faucet funded transition emits a FAUCET announcement`() =
        runTest {
            bridge.statusV2 = faucetSnapshot(funded = false)
            assertEquals(1, repo.refresh()) // baseline: funds exhausted

            bridge.statusV2 = faucetSnapshot(funded = true)
            assertEquals(1, repo.refresh()) // transition false → true

            val faucetItems = repo.announcements.first().filter { it.source == AnnouncementSource.FAUCET }
            assertEquals(2, faucetItems.size)
            val refilled = faucetItems.single { it.title.startsWith("Faucet refilled") }
            assertEquals("Faucet refilled — balance 75880346 FLOP", refilled.title)
            assertEquals("https://faucet.flop.network", refilled.url)
            assertTrue(refilled.id.startsWith("faucet:funded:true:"))
            assertTrue(faucetItems.any { it.title == "Faucet funds exhausted — claims paused" })
        }

    @Test
    fun `refill pool exhaustion is announced at most once per day`() =
        runTest {
            bridge.statusV2 = faucetSnapshot(funded = true, refillRemainingFlop = 0)
            assertEquals(2, repo.refresh()) // funded baseline + refill pool exhausted

            assertEquals(0, repo.refresh()) // same UTC day → nothing new

            val refill = repo.announcements.first().single { it.title == "Refill pool exhausted" }
            assertTrue(refill.id.startsWith("faucet:refill-exhausted:"))
        }

    @Test
    fun `a failing docs source does not block releases`() =
        runTest {
            client.docsError = IOException("docs index down")
            client.releases = listOf(sdkRelease)

            assertEquals(1, repo.refresh())

            val items = repo.announcements.first()
            assertEquals(1, items.size)
            assertEquals(AnnouncementSource.RELEASES, items.single().source)
        }

    @Test
    fun `markSeen clears the unseen count and refresh keeps them seen`() =
        runTest {
            client.releases = listOf(sdkRelease)
            assertEquals(1, repo.refresh())
            assertEquals(1, repo.unseenCount.first())

            repo.markSeen()
            assertEquals(0, repo.unseenCount.first())
            assertTrue(repo.announcements.first().all { it.seen })

            // An unchanged refresh must not reset the seen state.
            assertEquals(0, repo.refresh())
            assertTrue(repo.announcements.first().all { it.seen })
        }

    @Test
    fun `unknown source rows map to DOCS instead of crashing the flow`() =
        runTest {
            dao.upsertAll(
                listOf(
                    AnnouncementEntity(
                        id = "legacy",
                        source = "LEGACY_SOURCE",
                        title = "Legacy row",
                        summary = "Written before this repository existed.",
                        publishedAtEpochMs = 1,
                    ),
                ),
            )

            assertEquals(
                AnnouncementSource.DOCS,
                repo.announcements
                    .first()
                    .single()
                    .source,
            )
        }

    @Test
    fun `stable ids outside the observeAll window are not re-alerted`() =
        runTest {
            // 120 seeded releases push the oldest far outside the LIMIT-100
            // window that observeAll() exposes; refresh must still treat them
            // as known ids, or every refresh re-alerts the old rows forever.
            dao.upsertAll(
                (0 until 120).map { index ->
                    AnnouncementEntity(
                        id = "tag:github.com,2008:old/$index",
                        source = AnnouncementSource.RELEASES.name,
                        title = "old release $index",
                        summary = "seeded",
                        publishedAtEpochMs = index.toLong(),
                    )
                },
            )
            dao.markAllSeen()
            client.releases =
                listOf(
                    sdkRelease.copy(id = "tag:github.com,2008:old/0", title = "old release 0"),
                )

            assertEquals(0, repo.refresh())

            // The stored row kept its seen state (no seen=false re-upsert).
            assertEquals(0, repo.unseenCount.first())
            assertEquals(120, dao.allIds().size)
        }

    /** Live-shaped /limits snapshot trimmed to the fields faucet events use. */
    private fun faucetSnapshot(
        funded: Boolean,
        balanceFlop: Long = 75_880_346,
        refillRemainingFlop: Long? = 1_000,
    ): FaucetStatusSnapshot =
        FaucetStatusSnapshot(
            status = if (funded) "open" else "low_balance",
            funded = funded,
            balanceFlop = balanceFlop,
            minBalanceFlop = 5_000,
            dailyCapLimitFlop = 55_000_000,
            dailyCapUsedFlop = 1_075_421,
            dailyCapRemainingFlop = 53_924_579,
            grantFlop = 1,
            refillFlop = 10,
            rolling24hCapFlop = 10,
            minimumRefillSpendFlop = 0.5,
            cooldownSeconds = 86_400,
            pendingGrants = 104,
            chatStarterAvailable = false,
            ordinaryStarterPool = null,
            refillPool =
                refillRemainingFlop?.let { remaining ->
                    FaucetPoolSnapshot(limitFlop = 10_000, usedFlop = 10_000 - remaining, remainingFlop = remaining)
                },
            chatStarterPool = null,
            perClient = null,
            asOfEpochMs = 0,
        )
}

/** In-memory [AnnouncementDao] (mirrors FakeTaskStateDao's StateFlow pattern). */
private class FakeAnnouncementDao : AnnouncementDao {
    val rows = MutableStateFlow<List<AnnouncementEntity>>(emptyList())

    /** Mirrors the LIMIT-100 window of the real query. */
    override fun observeAll(): Flow<List<AnnouncementEntity>> = rows.map { list -> list.take(100) }

    override suspend fun allIds(): List<String> = rows.value.map { it.id }

    override suspend fun latestFunded(): AnnouncementEntity? = rows.value.filter { it.id.startsWith("faucet:funded:") }.maxByOrNull { it.publishedAtEpochMs }

    override fun observeUnseenCount(): Flow<Int> = rows.map { list -> list.count { !it.seen } }

    override suspend fun upsertAll(items: List<AnnouncementEntity>) {
        val ids = items.mapTo(mutableSetOf()) { it.id }
        rows.value = (rows.value.filterNot { it.id in ids } + items).sortedByDescending { it.publishedAtEpochMs }
    }

    override suspend fun markAllSeen() {
        rows.value = rows.value.map { it.copy(seen = true) }
    }

    override suspend fun latestPublishedAt(): Long? = rows.value.maxOfOrNull { it.publishedAtEpochMs }

    override suspend fun countSince(sinceEpochMs: Long): Int = rows.value.count { it.publishedAtEpochMs > sinceEpochMs }
}

/** Canned docs/releases sources; errors simulate a failing source. */
private class FakeAnnouncementClient : AnnouncementClient(FlHttp()) {
    var docsPages: List<DocsPage> = emptyList()
    var docsError: Exception? = null
    var releases: List<ReleaseEntry> = emptyList()
    var releasesError: Exception? = null

    override fun fetchDocsPages(): List<DocsPage> {
        docsError?.let { throw it }
        return docsPages
    }

    override fun fetchReleases(): List<ReleaseEntry> {
        releasesError?.let { throw it }
        return releases
    }
}

/** [FlCoreBridge] fake with only the faucet v2 status wired up. */
private class FakeFaucetBridge(
    var statusV2: FaucetStatusSnapshot? = null,
) : FlCoreBridge {
    override suspend fun faucetStatusV2(): FaucetStatusSnapshot = statusV2 ?: throw FlCoreException("no snapshot configured")

    override suspend fun version(): CoreVersion = error("not used by AnnouncementRepositoryImpl")

    override suspend fun generateMnemonic(words: Int): String = error("not used by AnnouncementRepositoryImpl")

    override suspend fun verifyMnemonic(mnemonic: String): Boolean = error("not used by AnnouncementRepositoryImpl")

    override suspend fun importWallet(mnemonic: String): String = error("not used by AnnouncementRepositoryImpl")

    override suspend fun balance(address: String): AccountBalance = error("not used by AnnouncementRepositoryImpl")

    override suspend fun faucetStatus(): FaucetStatus = error("not used by AnnouncementRepositoryImpl")

    override suspend fun faucetClaim(address: String): FaucetClaimResult = error("not used by AnnouncementRepositoryImpl")

    override suspend fun faucetChainInfo(): FaucetChainInfo = error("not used by AnnouncementRepositoryImpl")

    override suspend fun faucetClaimSigned(
        address: String,
        nonce: String,
        signatureHex: String,
        asyncClaims: Boolean,
    ): FaucetClaimV2Result = error("not used by AnnouncementRepositoryImpl")

    override suspend fun faucetClaimStatus(receipt: String): FaucetClaimV2Result = error("not used by AnnouncementRepositoryImpl")

    override suspend fun sr25519SignMessage(
        mnemonic: String,
        message: String,
    ): String = error("not used by AnnouncementRepositoryImpl")

    override suspend fun sr25519VerifySignature(
        signatureHex: String,
        message: String,
        publicKeyHex: String,
    ): Boolean = error("not used by AnnouncementRepositoryImpl")

    override suspend fun networkStats(): NetworkStats = error("not used by AnnouncementRepositoryImpl")

    override suspend fun leaderboard(): List<MinerInfo> = error("not used by AnnouncementRepositoryImpl")

    override suspend fun aiChat(
        config: AiProviderConfig,
        messages: List<AiMessage>,
    ): AiChatResult = error("not used by AnnouncementRepositoryImpl")

    override suspend fun aiModels(config: AiProviderConfig): List<String> = error("not used by AnnouncementRepositoryImpl")

    override suspend fun createDid(): DidKey = error("not used by AnnouncementRepositoryImpl")

    override suspend fun didSign(
        secretHex: String,
        message: String,
    ): String = error("not used by AnnouncementRepositoryImpl")

    override suspend fun technocoreSignedUrl(
        secretHex: String,
        room: String,
        nick: String,
        text: String,
    ): String = error("not used by AnnouncementRepositoryImpl")
}
