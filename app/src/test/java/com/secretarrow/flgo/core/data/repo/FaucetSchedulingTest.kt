package com.secretarrow.flgo.core.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.secretarrow.flgo.core.chain.FlConstants
import com.secretarrow.flgo.core.data.db.FaucetClaimDao
import com.secretarrow.flgo.core.data.db.FaucetClaimEntity
import com.secretarrow.flgo.core.data.db.FlDatabase
import com.secretarrow.flgo.core.data.db.WalletAccountEntity
import com.secretarrow.flgo.core.data.db.WalletDao
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.FaucetChainInfo
import com.secretarrow.flgo.core.data.model.FaucetClaimV2Result
import com.secretarrow.flgo.testing.FakeActivityRepository
import com.secretarrow.flgo.testing.FakeFlCoreBridge
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.TEST_ADDRESS
import com.secretarrow.flgo.testing.TEST_MNEMONIC_12
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testFaucetStatusSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The combined follow-up window of [FaucetRepositoryImpl.claim]: ONE scheduled
 * ready-check per outcome — the latest of the wallet cooldown, the server's
 * Retry-After / nextEligibleAt / nextFreeAt, the pool and daily-cap windows —
 * with a deterministic +30–120 s nonce jitter, capped at 24 h; refusals with
 * no window fall back to the last granted grant + per-IP cooldown; Unknown
 * outcomes additionally book a five-minute one-shot reconcile pass.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FaucetSchedulingTest {
    private lateinit var bridge: FakeFlCoreBridge
    private lateinit var walletRepository: FakeWalletRepository
    private lateinit var walletDao: WalletDao
    private lateinit var claimDao: FaucetClaimDao
    private lateinit var activityRepository: FakeActivityRepository
    private lateinit var retryScheduler: RecordingRetryScheduler
    private lateinit var db: FlDatabase
    private lateinit var repo: FaucetRepositoryImpl

    @Before
    fun setUp() {
        bridge = FakeFlCoreBridge()
        walletRepository = FakeWalletRepository()
        activityRepository = FakeActivityRepository()
        retryScheduler = RecordingRetryScheduler()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FlDatabase::class.java).allowMainThreadQueries().build()
        walletDao = db.walletDao()
        claimDao = db.faucetClaimDao()
        repo = FaucetRepositoryImpl(bridge, walletRepository, walletDao, claimDao, activityRepository, retryScheduler)
        walletRepository.accountsFlow.value = listOf(testAccount(id = ACCOUNT_ID, name = "Main", address = TEST_ADDRESS))
        walletRepository.seeds[ACCOUNT_ID] = TEST_MNEMONIC_12
        // The bridge defaults to the D10 testnet identity and an open, funded faucet.
        bridge.faucetChainInfoResult = testnetChainInfo()
        bridge.faucetStatusV2Result = openSnapshot()
    }

    @After
    fun tearDown() {
        db.close()
    }

    // ------------------------------------------------------------------
    // Combined windows
    // ------------------------------------------------------------------

    @Test
    fun `a refusal with only Retry-After schedules now plus 600s and the jitter`() =
        runTest {
            insertWalletRow()
            repo.refreshStatus()
            bridge.faucetClaimSignedResult = refused(retryAfterSeconds = 600L)

            val record = repo.claim(ACCOUNT_ID)

            // No ready-check alternative exists, so the combined window is the
            // Retry-After offset + the deterministic +30–120 s nonce jitter.
            val retryAt = record.requestedAtEpochMs + 600_000L
            val scheduledAt = requireNotNull(retryScheduler.scheduled.single())
            assertTrue(
                "expected $scheduledAt within [$retryAt + 30s, $retryAt + 120s]",
                scheduledAt >= retryAt + 30_000L && scheduledAt <= retryAt + 120_000L,
            )
            assertTrue("a definitive refusal books no reconcile pass", retryScheduler.reconcileScheduled.isEmpty())
        }

    @Test
    fun `a granted claim schedules the snapshot cooldown end plus the jitter`() =
        runTest {
            insertWalletRow()
            repo.refreshStatus()
            bridge.faucetClaimSignedResult = granted()

            val record = repo.claim(ACCOUNT_ID)

            val cooldownEnd = record.requestedAtEpochMs + COOLDOWN_SECONDS * 1_000L
            val scheduledAt = requireNotNull(retryScheduler.scheduled.single())
            assertTrue(
                "expected $scheduledAt within [$cooldownEnd, $cooldownEnd + 120s]",
                scheduledAt >= cooldownEnd && scheduledAt <= cooldownEnd + 120_000L,
            )
        }

    @Test
    fun `a refusal without any window falls back to the last granted grant plus the IP cooldown`() =
        runTest {
            insertWalletRow()
            repo.refreshStatus()
            // A grant to a DIFFERENT wallet one hour ago — same IP to the faucet.
            insertClaimRow(accountId = "other-wallet", requestedAtEpochMs = System.currentTimeMillis() - HOUR_MS)
            bridge.faucetClaimSignedResult = refused(retryAfterSeconds = null)

            val record = repo.claim(ACCOUNT_ID)

            val fallbackEnd = System.currentTimeMillis() - HOUR_MS + IP_COOLDOWN_SECONDS * 1_000L
            val scheduledAt = requireNotNull(retryScheduler.scheduled.single())
            assertTrue(
                "expected $scheduledAt within [$fallbackEnd, $fallbackEnd + 120s]",
                scheduledAt >= fallbackEnd && scheduledAt <= fallbackEnd + 120_000L,
            )
            assertEquals(1, activityRepository.recorded.size)
        }

    @Test
    fun `far-future windows are capped at 24 hours out`() =
        runTest {
            insertWalletRow()
            repo.refreshStatus()
            val before = System.currentTimeMillis()
            val threeDaysOut = before + 3 * DAY_MS
            bridge.faucetClaimSignedResult = refused(nextEligibleAtEpochMs = threeDaysOut)

            val record = repo.claim(ACCOUNT_ID)

            assertEquals(threeDaysOut, record.nextEligibleAtEpochMs)
            val scheduledAt = requireNotNull(retryScheduler.scheduled.single())
            assertTrue(
                "expected $scheduledAt capped at [now + 24h, now + 24h + 5s]",
                scheduledAt >= before + DAY_MS && scheduledAt <= before + DAY_MS + 5_000L,
            )
        }

    @Test
    fun `an unknown outcome books a five-minute one-shot reconcile pass`() =
        runTest {
            insertWalletRow()
            repo.refreshStatus()
            bridge.faucetClaimSignedResult = FaucetClaimV2Result(kind = ClaimOutcomeKind.Unknown, message = "gateway timeout", httpStatus = 503)

            val record = repo.claim(ACCOUNT_ID)

            assertEquals(ClaimOutcomeKind.Unknown, record.kind)
            assertEquals(listOf<Long?>(null), retryScheduler.scheduled)
            assertEquals(listOf(RECONCILE_ONCE_DELAY_MS), retryScheduler.reconcileScheduled)
        }

    // ------------------------------------------------------------------
    // Fixtures and helpers
    // ------------------------------------------------------------------

    /** A GET /chain answer bound to the D10 testnet genesis. */
    private fun testnetChainInfo() =
        FaucetChainInfo(
            network = "testnet",
            chain = "FLOP Testnet",
            genesisHash = FlConstants.D10_GENESIS_HASH,
            ss58Format = 42,
            decimals = 18,
            tokenSymbol = "FLOP",
            rpc = "https://rpc.flop.network",
        )

    /** The default snapshot: open, funded, open pools, 86400 s cooldown, per-IP caps. */
    private fun openSnapshot() = testFaucetStatusSnapshot(status = "open")

    private fun granted() =
        FaucetClaimV2Result(
            kind = ClaimOutcomeKind.Granted,
            amountFlop = 1L,
            txHash = "0x" + "ab".repeat(32),
            transferStatus = "included",
        )

    /** A server refusal with optional protocol windows (never agent_daily_cap). */
    private fun refused(
        retryAfterSeconds: Long? = null,
        nextEligibleAtEpochMs: Long? = null,
    ) = FaucetClaimV2Result(
        kind = ClaimOutcomeKind.Refused,
        reason = "rate_limited",
        action = "retry_later",
        message = "slow down",
        retryAfterSeconds = retryAfterSeconds,
        nextEligibleAtEpochMs = nextEligibleAtEpochMs,
        httpStatus = 429,
    )

    /** Inserts the wallet row the repository reads and writes claim state on. */
    private suspend fun insertWalletRow() {
        walletDao.upsert(
            WalletAccountEntity(
                id = ACCOUNT_ID,
                name = "Main",
                address = TEST_ADDRESS,
                publicKeyHex = "",
                mnemonicWordCount = 12,
                createdAt = 0L,
                orderIndex = 0,
                balanceFreeFlop = "1.5",
            ),
        )
    }

    /** Inserts one Granted audit row for [accountId] at [requestedAtEpochMs]. */
    private suspend fun insertClaimRow(
        accountId: String,
        requestedAtEpochMs: Long,
    ) {
        claimDao.insert(
            FaucetClaimEntity(
                accountId = accountId,
                address = TEST_ADDRESS,
                nonce = requestedAtEpochMs.toString(),
                signatureHex = "0x" + "aa".repeat(64),
                requestedAtEpochMs = requestedAtEpochMs,
                outcomeKind = ClaimOutcomeKind.Granted.name,
                amountFlop = 1L,
                reconciled = true,
            ),
        )
    }

    private companion object {
        const val ACCOUNT_ID = "account-1"
        const val HOUR_MS = 3_600_000L
        const val DAY_MS = 86_400_000L
        const val COOLDOWN_SECONDS = 86_400L
        const val IP_COOLDOWN_SECONDS = 86_400L
        const val RECONCILE_ONCE_DELAY_MS = 300_000L
    }
}
