package com.secretarrow.flgo.core.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.secretarrow.flgo.core.FlCoreBridge
import com.secretarrow.flgo.core.FlCoreException
import com.secretarrow.flgo.core.data.db.FaucetClaimDao
import com.secretarrow.flgo.core.data.db.FaucetClaimEntity
import com.secretarrow.flgo.core.data.db.FlDatabase
import com.secretarrow.flgo.core.data.db.WalletAccountEntity
import com.secretarrow.flgo.core.data.db.WalletDao
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.FaucetClaimState
import com.secretarrow.flgo.core.data.model.FaucetPoolSnapshot
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.testing.FakeActivityRepository
import com.secretarrow.flgo.testing.FakeFlCoreBridge
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.TEST_ADDRESS
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testFaucetStatusSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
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
 * [FaucetRepositoryImpl.eligibility] rule engine against a real in-memory Room
 * database and the shared testing fakes: every rule mirrors a live server-side
 * limit (verified 2026-12-08) and must fire in the documented order with its
 * honest reason string. The per-IP budget counts GRANTED grants per IP —
 * refused or ambiguous attempts are free — and stays labeled a local estimate.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FaucetEligibilityTest {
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
    }

    @After
    fun tearDown() {
        db.close()
    }

    // ------------------------------------------------------------------
    // Pool budget (rule 6)
    // ------------------------------------------------------------------

    @Test
    fun `an empty starter pool blocks until the pool refills`() =
        runTest {
            insertWalletRow()
            bridge.faucetStatusV2Result = openSnapshot().copy(ordinaryStarterPool = emptyPool(POOL_FREE_AT))

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertFalse(e.eligible)
            assertEquals("The starter pool is empty — it refills automatically", e.reason)
            assertEquals(POOL_FREE_AT, e.nextEligibleAtEpochMs)
            assertEquals(0L, e.poolRemainingFlop)
            assertEquals("starter", e.expectedKind)
        }

    @Test
    fun `an empty refill pool blocks the refill path with the refill pool window`() =
        runTest {
            insertWalletRow(claimState = grantedState(refillEligible = true, lastClaimAtEpochMs = System.currentTimeMillis() - 2 * DAY_MS))
            bridge.faucetStatusV2Result = openSnapshot().copy(refillPool = emptyPool(POOL_FREE_AT))

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertFalse(e.eligible)
            assertEquals("The refill pool is empty — it refills automatically", e.reason)
            assertEquals(POOL_FREE_AT, e.nextEligibleAtEpochMs)
            assertEquals("refill", e.expectedKind)
        }

    // ------------------------------------------------------------------
    // Refill spend gate (rule 7)
    // ------------------------------------------------------------------

    @Test
    fun `refill without the required inference spend is blocked without a window`() =
        runTest {
            // Live recompute: 10 FLOP granted − 9.8 FLOP free = 0.2 spent < 0.5 minimum.
            insertWalletRow(
                claimState = grantedState(refillEligible = false, lastClaimAtEpochMs = System.currentTimeMillis() - 2 * DAY_MS),
                balanceFreeFlop = "9.8",
            )
            bridge.faucetStatusV2Result = openSnapshot().copy(rolloverRequiresSpend = true)

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertFalse(e.eligible)
            assertEquals("Refill requires spending about 0.5 FLOP of test FLOP on inference first", e.reason)
            assertNull("user action is needed — there is no waitable window", e.nextEligibleAtEpochMs)
            assertEquals("refill", e.expectedKind)
        }

    @Test
    fun `the refill gate recomputes from the live balance - a stale refillEligible=false flag does not block`() =
        runTest {
            // 10 FLOP granted − 1.5 FLOP free = 8.5 spent ≥ 0.5 minimum. The
            // persisted refillEligible flag (only refreshed on claim outcomes)
            // still says false — the gate must NOT trust it, or every refill
            // after the first grant would be refused locally forever.
            insertWalletRow(
                claimState = grantedState(refillEligible = false, lastClaimAtEpochMs = System.currentTimeMillis() - 2 * DAY_MS),
                balanceFreeFlop = "1.5",
            )
            bridge.faucetStatusV2Result = openSnapshot().copy(rolloverRequiresSpend = true)

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertTrue("the gate must recompute spent from the current cached balance", e.eligible)
            assertEquals("refill", e.expectedKind)
        }

    @Test
    fun `an unknown refill balance does not block - the server decides`() =
        runTest {
            insertWalletRow(
                claimState = grantedState(refillEligible = null, lastClaimAtEpochMs = System.currentTimeMillis() - 2 * DAY_MS),
                balanceFreeFlop = null,
            )
            bridge.faucetStatusV2Result = openSnapshot().copy(rolloverRequiresSpend = true)

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertTrue(e.eligible)
            assertEquals("refill", e.expectedKind)
        }

    @Test
    fun `a spent previous grant keeps the refill path eligible`() =
        runTest {
            insertWalletRow(claimState = grantedState(refillEligible = true, lastClaimAtEpochMs = System.currentTimeMillis() - 2 * DAY_MS))
            bridge.faucetStatusV2Result = openSnapshot().copy(rolloverRequiresSpend = true)

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertTrue(e.eligible)
        }

    // ------------------------------------------------------------------
    // Per-IP grant budget (rule 8) — grants, not attempts
    // ------------------------------------------------------------------

    @Test
    fun `refused attempts do not consume the IP grant budget`() =
        runTest {
            // claimEligibility hydrates the snapshot itself — point the bridge at
            // the open, funded faucet so the IP rule (not the funding gate) decides.
            bridge.faucetStatusV2Result = openSnapshot()
            insertWalletRow()
            repeat(3) { index -> insertClaimRow(ClaimOutcomeKind.Refused.name, System.currentTimeMillis() - (index + 1) * HOUR_MS) }

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertTrue(e.eligible)
            assertEquals("Ready to claim a starter grant", e.reason)
            assertEquals(0, e.ipGrantsUsedToday)
            assertEquals(3, e.ipGrantsPerDay)
        }

    @Test
    fun `grants outside the rolling day do not consume the IP grant budget`() =
        runTest {
            bridge.faucetStatusV2Result = openSnapshot()
            insertWalletRow()
            // Two grants yesterday (25h ago) plus a refused attempt today.
            repeat(2) { index -> insertClaimRow(ClaimOutcomeKind.Granted.name, System.currentTimeMillis() - (25 + index) * HOUR_MS) }
            insertClaimRow(ClaimOutcomeKind.Refused.name, System.currentTimeMillis() - HOUR_MS)

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertTrue(e.eligible)
            assertEquals(0, e.ipGrantsUsedToday)
        }

    @Test
    fun `three granted grants today exhaust the IP grant budget`() =
        runTest {
            bridge.faucetStatusV2Result = openSnapshot()
            insertWalletRow()
            repeat(3) { index -> insertClaimRow(ClaimOutcomeKind.Granted.name, System.currentTimeMillis() - (index + 1) * HOUR_MS) }
            repo.refreshStatus()

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertFalse(e.eligible)
            assertEquals("Daily IP grant budget likely used on this network (local estimate)", e.reason)
            assertNull("the local estimate cannot know the server's reset moment", e.nextEligibleAtEpochMs)
            assertEquals(3, e.ipGrantsUsedToday)
            assertEquals(3, e.ipGrantsPerDay)
        }

    // ------------------------------------------------------------------
    // Shared daily budget (rule 3)
    // ------------------------------------------------------------------

    @Test
    fun `an exhausted shared daily cap blocks until the next window`() =
        runTest {
            insertWalletRow()
            bridge.faucetStatusV2Result = openSnapshot().copy(dailyCapRemainingFlop = 0, dailyCapNextFreeAtEpochMs = CAP_FREE_AT)

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertFalse(e.eligible)
            assertEquals("Faucet daily budget exhausted — next window opens soon", e.reason)
            assertEquals(CAP_FREE_AT, e.nextEligibleAtEpochMs)
        }

    @Test
    fun `an omitted dailyCap block stays unknown and never blocks claims`() =
        runTest {
            insertWalletRow()
            // The live payload sometimes omits the dailyCap block: with no
            // advertised limit (0) the budget is unknown, not exhausted.
            bridge.faucetStatusV2Result = openSnapshot().copy(dailyCapLimitFlop = 0, dailyCapRemainingFlop = 0)

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertTrue("an unknown shared budget must not block locally", e.eligible)
            assertEquals("Ready to claim a starter grant", e.reason)
        }

    @Test
    fun `fractional remaining amounts do not read as an exhausted budget`() =
        runTest {
            insertWalletRow()
            // Mirrors the live "53924578.75" remaining / "4120000.0" pool that
            // once parsed to 0 and blocked every claim.
            bridge.faucetStatusV2Result =
                openSnapshot().copy(
                    dailyCapLimitFlop = 55_000_000L,
                    dailyCapRemainingFlop = 53_924_578L,
                    ordinaryStarterPool = FaucetPoolSnapshot(limitFlop = 4_900_000L, usedFlop = 780_000L, remainingFlop = 4_120_000L),
                )

            val e = repo.claimEligibility(ACCOUNT_ID)

            assertTrue(e.eligible)
            assertEquals(4_120_000L, e.poolRemainingFlop)
        }

    // ------------------------------------------------------------------
    // Unavailable status (rule 1)
    // ------------------------------------------------------------------

    @Test
    fun `an unavailable faucet status refuses to promise anything`() =
        runTest {
            insertWalletRow()
            // A repo whose /limits fetch fails: nothing cached, nothing claimed.
            val offlineRepo = FaucetRepositoryImpl(UnreachableLimitsBridge(bridge), walletRepository, walletDao, claimDao, activityRepository, retryScheduler)

            val e = offlineRepo.claimEligibility(ACCOUNT_ID)

            assertFalse(e.eligible)
            assertEquals("Faucet status unavailable", e.reason)
            assertNull(e.ipGrantsUsedToday)
            assertNull(e.ipGrantsPerDay)
            assertNull(e.poolRemainingFlop)
        }

    // ------------------------------------------------------------------
    // Fixtures and helpers
    // ------------------------------------------------------------------

    /** Bridge whose /limits call always fails, simulating an unreachable faucet. */
    private class UnreachableLimitsBridge(
        delegate: FlCoreBridge,
    ) : FlCoreBridge by delegate {
        override suspend fun faucetStatusV2(): FaucetStatusSnapshot = throw FlCoreException("limits unreachable")
    }

    /** An open, funded snapshot with the official per-IP caps and non-empty pools. */
    private fun openSnapshot(): FaucetStatusSnapshot = testFaucetStatusSnapshot(status = "open")

    /** A drained pool that reopens at [freeAtEpochMs]. */
    private fun emptyPool(freeAtEpochMs: Long) =
        FaucetPoolSnapshot(
            limitFlop = 500L,
            usedFlop = 500L,
            remainingFlop = 0L,
            nextFreeAtEpochMs = freeAtEpochMs,
        )

    /** The claim state of a wallet whose earlier grant already landed. */
    private fun grantedState(
        refillEligible: Boolean?,
        lastClaimAtEpochMs: Long,
    ) = FaucetClaimState(
        lastOutcomeKind = "Granted",
        lastClaimAtEpochMs = lastClaimAtEpochMs,
        lifetimeGrantedFlop = 10L,
        claimCount = 1,
        refillEligible = refillEligible,
    )

    /** Inserts the wallet row the repository reads and writes claim state on. */
    private suspend fun insertWalletRow(
        claimState: FaucetClaimState? = null,
        balanceFreeFlop: String? = "1.5",
    ) {
        walletDao.upsert(
            WalletAccountEntity(
                id = ACCOUNT_ID,
                name = "Main",
                address = TEST_ADDRESS,
                publicKeyHex = "",
                mnemonicWordCount = 12,
                createdAt = 0L,
                orderIndex = 0,
                balanceFreeFlop = balanceFreeFlop,
                claimStateJson = claimState?.let { json.encodeToString(it) },
            ),
        )
    }

    /** Inserts one audit-trail claim row with the given outcome and timestamp. */
    private suspend fun insertClaimRow(
        outcomeKind: String,
        requestedAtEpochMs: Long,
    ) {
        claimDao.insert(
            FaucetClaimEntity(
                accountId = ACCOUNT_ID,
                address = TEST_ADDRESS,
                nonce = requestedAtEpochMs.toString(),
                signatureHex = "0x" + "aa".repeat(64),
                requestedAtEpochMs = requestedAtEpochMs,
                outcomeKind = outcomeKind,
            ),
        )
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        const val ACCOUNT_ID = "account-1"
        const val HOUR_MS = 3_600_000L
        const val DAY_MS = 86_400_000L
        val POOL_FREE_AT: Long = System.currentTimeMillis() + 3 * HOUR_MS
        val CAP_FREE_AT: Long = System.currentTimeMillis() + 6 * HOUR_MS
    }
}
