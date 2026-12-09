package com.secretarrow.flgo.core.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.secretarrow.flgo.core.FlCoreException
import com.secretarrow.flgo.core.chain.FlConstants
import com.secretarrow.flgo.core.data.db.FaucetClaimDao
import com.secretarrow.flgo.core.data.db.FaucetClaimEntity
import com.secretarrow.flgo.core.data.db.FlDatabase
import com.secretarrow.flgo.core.data.db.WalletAccountEntity
import com.secretarrow.flgo.core.data.db.WalletDao
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.FaucetChainInfo
import com.secretarrow.flgo.core.data.model.FaucetClaimState
import com.secretarrow.flgo.core.data.model.FaucetClaimV2Result
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.testing.FakeActivityRepository
import com.secretarrow.flgo.testing.FakeFlCoreBridge
import com.secretarrow.flgo.testing.FakeWalletRepository
import com.secretarrow.flgo.testing.TEST_ADDRESS
import com.secretarrow.flgo.testing.TEST_MNEMONIC_12
import com.secretarrow.flgo.testing.testAccount
import com.secretarrow.flgo.testing.testFaucetStatusSnapshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [FaucetRepositoryImpl] end-to-end against a REAL in-memory Room database
 * (wallet + faucet_claim tables in one [FlDatabase]), the shared testing fakes
 * for the core bridge / wallet store / activity log, and a recording retry
 * scheduler. No network, no Keystore, no WorkManager.
 *
 * The pipeline under test mirrors the official @flop-labs/sdk contract: chain
 * identity check → local eligibility → sr25519 sign → POST → persist claim
 * record → update wallet claim state → activity log → schedule follow-up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FaucetRepositoryImplTest {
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
        // A wallet with a locally available seed phrase.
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
    // Happy path
    // ------------------------------------------------------------------

    @Test
    fun `claim signs the canonical message, persists a Granted record and schedules a ready check`() =
        runTest {
            insertWalletRow()
            bridge.faucetClaimSignedResult = granted()
            // The eligibility gate reads the cached snapshot, exactly like the
            // UI/worker callers that refreshStatus() before claiming.
            repo.refreshStatus()

            val record = repo.claim(ACCOUNT_ID)

            // The POST carried the signed claim; the signature was produced from the phrase.
            assertEquals(1, bridge.faucetClaimSignedCalls.size)
            val (postedAddress, nonce, signature) = bridge.faucetClaimSignedCalls.single()
            assertEquals(TEST_ADDRESS, postedAddress)
            assertTrue(nonce.toLongOrNull() != null && nonce.length in 1..19 && !nonce.startsWith("0"))
            assertEquals(
                "the claim message must be flop-faucet-agent/v1|<D10 genesis>|<address>|<nonce>",
                listOf("flop-faucet-agent/v1", FlConstants.D10_GENESIS_HASH, TEST_ADDRESS, nonce).joinToString("|"),
                bridge.sr25519SignCalls.single().second,
            )
            assertEquals(TEST_MNEMONIC_12, bridge.sr25519SignCalls.single().first)
            assertEquals(signature, bridge.sr25519SignResult)

            // The record is persisted with the granted outcome.
            assertEquals(ClaimOutcomeKind.Granted, record.kind)
            assertEquals(1L, record.amountFlop)
            assertEquals(nonce, record.nonce)
            assertEquals(signature, record.signatureHex)
            assertTrue(record.reconciled)

            // The wallet row cached the cooldown window and lifetime totals.
            val state = storedClaimState()
            assertEquals("Granted", state.lastOutcomeKind)
            assertEquals(record.requestedAtEpochMs, state.lastClaimAtEpochMs)
            assertEquals(record.requestedAtEpochMs + DAY_MS, state.nextEligibleAtEpochMs)
            assertEquals(1L, state.lifetimeGrantedFlop)
            assertEquals(1, state.claimCount)
            assertEquals(false, state.refillEligible)

            // The activity log received the FAUCET_CLAIM event.
            assertEquals(1, activityRepository.recorded.size)
            assertEquals(ActivityKinds.FAUCET_CLAIM, activityRepository.recorded.single().kind)
            assertEquals(TEST_ADDRESS, activityRepository.recorded.single().address)
            assertEquals("Faucet claim granted: 1 FLOP", activityRepository.recorded.single().detail)

            // The follow-up ready check is scheduled at the cooldown end plus
            // the deterministic +30–120 s nonce jitter.
            val cooldownEnd = record.requestedAtEpochMs + DAY_MS
            val scheduledAt = requireNotNull(retryScheduler.scheduled.single())
            assertTrue(
                "expected $scheduledAt within [$cooldownEnd, ${cooldownEnd + JITTER_MAX_MS}]",
                scheduledAt >= cooldownEnd && scheduledAt <= cooldownEnd + JITTER_MAX_MS,
            )
        }

    @Test
    fun `claim mirrors an advertised asyncClaims flag into the signed POST`() =
        runTest {
            insertWalletRow()
            bridge.faucetChainInfoResult = testnetChainInfo().copy(asyncClaims = true)
            repo.refreshStatus()

            repo.claim(ACCOUNT_ID)

            assertEquals(listOf(true), bridge.faucetClaimSignedAsyncClaims)
        }

    @Test
    fun `claim without an advertised asyncClaims flag posts synchronously`() =
        runTest {
            // A fresh database per test method: a Granted claim arms both the
            // per-wallet cooldown and the per-IP estimate, so the mirror check
            // for the synchronous lane runs on its own wallet + claim history.
            insertWalletRow()
            bridge.faucetChainInfoResult = testnetChainInfo().copy(asyncClaims = null)
            repo.refreshStatus()

            repo.claim(ACCOUNT_ID)

            assertEquals(listOf(false), bridge.faucetClaimSignedAsyncClaims)
        }

    @Test
    fun `a grant_pending outcome persists its receipt and stays open for reconciliation`() =
        runTest {
            insertWalletRow()
            bridge.faucetClaimSignedResult =
                FaucetClaimV2Result(
                    kind = ClaimOutcomeKind.Unknown,
                    reason = "grant_pending",
                    receipt = "0x" + "11".repeat(16),
                    message = "Grant still pending",
                )
            repo.refreshStatus()

            val record = repo.claim(ACCOUNT_ID)

            assertEquals(ClaimOutcomeKind.Unknown, record.kind)
            assertEquals("grant_pending", record.reason)
            assertEquals("0x" + "11".repeat(16), record.receipt)
            assertFalse(record.reconciled)
            // An ambiguous outcome books a one-shot reconcile pass.
            assertEquals(listOf(RECONCILE_ONCE_DELAY_MS), retryScheduler.reconcileScheduled)
        }

    @Test
    fun `reconcile settles a receipt-bearing record on the status lane without re-POSTing`() =
        runTest {
            insertWalletRow()
            val receipt = "0x" + "22".repeat(16)
            val id =
                claimDao.insert(
                    FaucetClaimEntity(
                        accountId = ACCOUNT_ID,
                        address = TEST_ADDRESS,
                        nonce = "1700000000123",
                        signatureHex = UNKNOWN_SIGNATURE,
                        requestedAtEpochMs = System.currentTimeMillis() - 60_000,
                        outcomeKind = ClaimOutcomeKind.Unknown.name,
                        reason = "grant_pending",
                        receipt = receipt,
                        message = "Grant still pending",
                    ),
                )
            bridge.faucetClaimStatusResult =
                FaucetClaimV2Result(
                    kind = ClaimOutcomeKind.Granted,
                    amountFlop = 1L,
                    txHash = "0x" + "ab".repeat(32),
                    transferStatus = "included",
                    receipt = receipt,
                )

            val resolved = repo.reconcile()

            assertEquals(1, resolved)
            assertEquals(listOf(receipt), bridge.faucetClaimStatusCalls)
            assertTrue("a receipt settles read-only — never re-POSTed", bridge.faucetClaimSignedCalls.isEmpty())
            val settled = claimDao.get(id)!!
            assertEquals(ClaimOutcomeKind.Granted.name, settled.outcomeKind)
            assertEquals(1L, settled.amountFlop)
            assertTrue(settled.reconciled)
            assertEquals(receipt, settled.receipt)
        }

    @Test
    fun `reconcile without a receipt keeps re-POSTing the same signed nonce asynchronously`() =
        runTest {
            insertWalletRow()
            insertUnknownRecord(requestedAtEpochMs = System.currentTimeMillis() - 60_000)
            bridge.faucetClaimSignedResult = granted()

            val resolved = repo.reconcile()

            assertEquals(1, resolved)
            assertEquals(listOf(true), bridge.faucetClaimSignedAsyncClaims)
            assertEquals(1, bridge.faucetClaimSignedCalls.size)
            assertEquals(TEST_ADDRESS, bridge.faucetClaimSignedCalls.single().first)
        }

    @Test
    fun `claim surfaces a missing seed phrase as FlCoreException`() =
        runTest {
            insertWalletRow()
            walletRepository.seeds.remove(ACCOUNT_ID)
            repo.refreshStatus()

            val error = runCatching { repo.claim(ACCOUNT_ID) }.exceptionOrNull()

            assertTrue("expected FlCoreException, got $error", error is FlCoreException)
            assertEquals("No recovery phrase stored for this account", error?.message)
            assertTrue(bridge.sr25519SignCalls.isEmpty())
            assertTrue(bridge.faucetClaimSignedCalls.isEmpty())
        }

    // ------------------------------------------------------------------
    // Local refusals (no signature, no POST)
    // ------------------------------------------------------------------

    @Test
    fun `claim refuses locally while the per-wallet cooldown is active`() =
        runTest {
            val cooledState =
                FaucetClaimState(
                    lastOutcomeKind = "Granted",
                    lastClaimAtEpochMs = System.currentTimeMillis(),
                    nextEligibleAtEpochMs = null,
                    lifetimeGrantedFlop = 1L,
                    claimCount = 1,
                )
            insertWalletRow(claimState = cooledState)
            repo.refreshStatus()

            val record = repo.claim(ACCOUNT_ID)

            assertEquals(ClaimOutcomeKind.Refused, record.kind)
            assertEquals("local_ineligible", record.reason)
            assertEquals("Per-wallet 24h cooldown active", record.message)
            assertEquals("", record.nonce)
            assertEquals("", record.signatureHex)
            assertTrue(record.reconciled)
            // Nothing was signed or posted.
            assertTrue(bridge.sr25519SignCalls.isEmpty())
            assertTrue(bridge.faucetClaimSignedCalls.isEmpty())
            // The refusal is in the audit trail and the activity log.
            assertEquals(1, claimDao.observeAll().first().size)
            assertEquals(1, activityRepository.recorded.size)
            assertEquals("Faucet claim refused: Per-wallet 24h cooldown active", activityRepository.recorded.single().detail)
            // The refusal still books the cooldown-end ready check so the
            // auto-claim loop resumes when the window opens, and leaves the
            // cached state untouched.
            assertEquals(listOf(cooledState.lastClaimAtEpochMs + DAY_MS), retryScheduler.scheduled)
            assertEquals(cooledState, storedClaimState())
        }

    @Test
    fun `a local refusal without a retry window schedules a bounded fallback ready check`() =
        runTest {
            insertWalletRow()
            bridge.faucetStatusV2Result = openSnapshot().copy(funded = false)
            repo.refreshStatus()

            val before = System.currentTimeMillis()
            val record = repo.claim(ACCOUNT_ID)

            assertEquals("Faucet is out of funds — wait for a refill", record.message)
            // Out of funds carries no waitable window — the fallback keeps the
            // auto-claim loop alive inside the 15–60 min band.
            val scheduledAt = requireNotNull(retryScheduler.scheduled.single())
            assertTrue(
                "expected a 15–60 min fallback, got $scheduledAt",
                scheduledAt >= before + FALLBACK_MIN_MS && scheduledAt <= before + FALLBACK_MAX_MS,
            )
        }

    @Test
    fun `claim refuses locally while the faucet is unfunded`() =
        runTest {
            insertWalletRow()
            bridge.faucetStatusV2Result = openSnapshot().copy(funded = false)
            repo.refreshStatus()

            val record = repo.claim(ACCOUNT_ID)

            assertEquals(ClaimOutcomeKind.Refused, record.kind)
            assertEquals("local_ineligible", record.reason)
            assertEquals("Faucet is out of funds — wait for a refill", record.message)
            assertTrue(bridge.faucetClaimSignedCalls.isEmpty())
            assertTrue(bridge.sr25519SignCalls.isEmpty())
        }

    @Test
    fun `claim refuses locally once the per-IP daily grant budget is used up`() =
        runTest {
            insertWalletRow()
            // The server counts GRANTED grants per IP, so the local estimate
            // counts only Granted rows — three grants today exhaust it.
            repeat(3) { index ->
                claimDao.insert(
                    FaucetClaimEntity(
                        accountId = ACCOUNT_ID,
                        address = TEST_ADDRESS,
                        nonce = index.toString(),
                        signatureHex = "0x" + "aa".repeat(64),
                        requestedAtEpochMs = System.currentTimeMillis() - 3_600_000L,
                        outcomeKind = ClaimOutcomeKind.Granted.name,
                        amountFlop = 1L,
                        reconciled = true,
                    ),
                )
            }
            repo.refreshStatus()

            val record = repo.claim(ACCOUNT_ID)

            assertEquals(ClaimOutcomeKind.Refused, record.kind)
            assertEquals("local_ineligible", record.reason)
            assertEquals("Daily IP grant budget likely used on this network (local estimate)", record.message)
            assertTrue(bridge.faucetClaimSignedCalls.isEmpty())
            assertTrue(bridge.sr25519SignCalls.isEmpty())
        }

    // ------------------------------------------------------------------
    // Server outcomes
    // ------------------------------------------------------------------

    @Test
    fun `agent_daily_cap refusal persists nextEligibleAtEpochMs and schedules a ready check`() =
        runTest {
            insertWalletRow()
            val nextEligible = System.currentTimeMillis() + 3_600_000L
            bridge.faucetClaimSignedResult =
                FaucetClaimV2Result(
                    kind = ClaimOutcomeKind.Refused,
                    reason = "agent_daily_cap",
                    action = "fix_request",
                    message = "wallet hit the 24h agent cap",
                    nextEligibleAtEpochMs = nextEligible,
                    httpStatus = 429,
                )
            repo.refreshStatus()

            val record = repo.claim(ACCOUNT_ID)

            assertEquals(ClaimOutcomeKind.Refused, record.kind)
            assertEquals("agent_daily_cap", record.reason)
            assertEquals(nextEligible, record.nextEligibleAtEpochMs)
            assertTrue(record.reconciled)
            // The wallet state stores the next window instead of a cooldown end,
            // and a refusal never arms the per-wallet 24h cooldown itself.
            val state = storedClaimState()
            assertEquals("Refused", state.lastOutcomeKind)
            assertEquals(nextEligible, state.nextEligibleAtEpochMs)
            assertEquals("only a Granted outcome starts the cooldown", 0L, state.lastClaimAtEpochMs)
            assertEquals(0L, state.lifetimeGrantedFlop)
            assertEquals(1, state.claimCount)
            // The ready check is scheduled at the server-provided next window
            // plus the deterministic +30–120 s nonce jitter.
            val scheduledAt = requireNotNull(retryScheduler.scheduled.single())
            assertTrue(
                "expected $scheduledAt within [$nextEligible, ${nextEligible + JITTER_MAX_MS}]",
                scheduledAt >= nextEligible && scheduledAt <= nextEligible + JITTER_MAX_MS,
            )
        }

    @Test
    fun `a refused server outcome does not arm the per-wallet cooldown`() =
        runTest {
            insertWalletRow()
            repo.refreshStatus()
            bridge.faucetClaimSignedResult =
                FaucetClaimV2Result(kind = ClaimOutcomeKind.Refused, reason = "rate_limited", message = "slow down", httpStatus = 429)

            val record = repo.claim(ACCOUNT_ID)

            assertEquals(ClaimOutcomeKind.Refused, record.kind)
            val state = storedClaimState()
            assertEquals("Refused", state.lastOutcomeKind)
            assertEquals("only a Granted outcome may start the 24h cooldown", 0L, state.lastClaimAtEpochMs)
            // The wallet is immediately ready again — a refused attempt must
            // never mask the server-mandated retry windows for a full day.
            val eligibility = repo.claimEligibility(ACCOUNT_ID)
            assertTrue("a refusal must not arm the per-wallet cooldown", eligibility.eligible)
        }

    @Test
    fun `Unknown outcome is persisted open with its nonce and signature for reconciliation`() =
        runTest {
            insertWalletRow()
            bridge.faucetClaimSignedResult =
                FaucetClaimV2Result(kind = ClaimOutcomeKind.Unknown, message = "gateway timeout", httpStatus = 503)
            repo.refreshStatus()

            val record = repo.claim(ACCOUNT_ID)

            assertEquals(ClaimOutcomeKind.Unknown, record.kind)
            assertFalse(record.reconciled)
            assertTrue(record.nonce.isNotEmpty())
            assertTrue(record.signatureHex.isNotEmpty())
            assertEquals(
                "Faucet claim outcome unknown — it will be retried with the same signature",
                activityRepository.recorded.single().detail,
            )
            // No definitive answer: the follow-up moment is unknown (null),
            // but a one-shot reconciliation pass is booked for five minutes out.
            assertEquals(listOf<Long?>(null), retryScheduler.scheduled)
            assertEquals(listOf(RECONCILE_ONCE_DELAY_MS), retryScheduler.reconcileScheduled)
        }

    // ------------------------------------------------------------------
    // Reconciliation
    // ------------------------------------------------------------------

    @Test
    fun `reconcile re-POSTs the same nonce and signature and resolves a Granted outcome`() =
        runTest {
            insertWalletRow()
            val requestedAt = System.currentTimeMillis() - 60_000L
            val recordId =
                insertUnknownRecord(requestedAtEpochMs = requestedAt, nonce = "1700000000123")
            bridge.faucetClaimSignedResult = granted()

            val resolved = repo.reconcile()

            assertEquals(1, resolved)
            // The EXACT same address + nonce + signature was repeated — never a new nonce.
            assertEquals(listOf(Triple(TEST_ADDRESS, "1700000000123", UNKNOWN_SIGNATURE)), bridge.faucetClaimSignedCalls)

            val record = claimDao.get(recordId)!!
            assertEquals(ClaimOutcomeKind.Granted.name, record.outcomeKind)
            assertEquals(1L, record.amountFlop)
            assertTrue(record.reconciled)

            // The grant counts towards the lifetime total but not as a new attempt.
            val state = storedClaimState()
            assertEquals("Granted", state.lastOutcomeKind)
            assertEquals(1L, state.lifetimeGrantedFlop)
            assertEquals(0, state.claimCount)
            assertEquals(requestedAt, state.lastClaimAtEpochMs)
        }

    @Test
    fun `reconcile keeps a still-Unknown outcome open for the next pass`() =
        runTest {
            insertWalletRow()
            val recordId =
                insertUnknownRecord(requestedAtEpochMs = System.currentTimeMillis() - 60_000L, nonce = "1700000000123")
            bridge.faucetClaimSignedResult =
                FaucetClaimV2Result(kind = ClaimOutcomeKind.Unknown, message = "still ambiguous", httpStatus = 503)

            val resolved = repo.reconcile()

            assertEquals(0, resolved)
            assertEquals(1, bridge.faucetClaimSignedCalls.size)
            val record = claimDao.get(recordId)!!
            assertEquals(ClaimOutcomeKind.Unknown.name, record.outcomeKind)
            assertFalse(record.reconciled)
        }

    @Test
    fun `reconcile marks records older than 48h stale without POSTing`() =
        runTest {
            insertWalletRow()
            val recordId = insertUnknownRecord(requestedAtEpochMs = System.currentTimeMillis() - 49L * HOUR_MS)
            bridge.faucetClaimSignedResult = granted()

            val resolved = repo.reconcile()

            assertEquals(1, resolved)
            assertTrue("a stale record is never re-POSTed", bridge.faucetClaimSignedCalls.isEmpty())
            val record = claimDao.get(recordId)!!
            assertEquals(ClaimOutcomeKind.Unknown.name, record.outcomeKind)
            assertEquals("stale", record.reason)
            assertEquals("No definitive answer within 48 h — retries abandoned", record.message)
            assertTrue(record.reconciled)
        }

    // ------------------------------------------------------------------
    // Chain identity guard
    // ------------------------------------------------------------------

    @Test
    fun `claim throws when the faucet reports a foreign genesis`() =
        runTest {
            insertWalletRow()
            bridge.faucetChainInfoResult = testnetChainInfo().copy(genesisHash = "0x" + "00".repeat(32))

            val error = runCatching { repo.claim(ACCOUNT_ID) }.exceptionOrNull()

            assertTrue("expected FlCoreException, got $error", error is FlCoreException)
            assertEquals("Faucet chain identity mismatch", error?.message)
            assertTrue(bridge.sr25519SignCalls.isEmpty())
            assertTrue(bridge.faucetClaimSignedCalls.isEmpty())
            assertTrue(claimDao.observeAll().first().isEmpty())
            assertTrue(activityRepository.recorded.isEmpty())
        }

    @Test
    fun `claim throws when the faucet reports a foreign network`() =
        runTest {
            insertWalletRow()
            bridge.faucetChainInfoResult = testnetChainInfo().copy(network = "mainnet")

            val error = runCatching { repo.claim(ACCOUNT_ID) }.exceptionOrNull()

            assertTrue("expected FlCoreException, got $error", error is FlCoreException)
            assertEquals("Faucet chain identity mismatch", error?.message)
            assertTrue(bridge.faucetClaimSignedCalls.isEmpty())
        }

    @Test
    fun `claim throws for an unknown account`() =
        runTest {
            val error = runCatching { repo.claim("no-such-wallet") }.exceptionOrNull()

            assertTrue("expected FlCoreException, got $error", error is FlCoreException)
            assertEquals("Account not found", error?.message)
            assertTrue("the chain is checked only after the account exists", bridge.faucetChainInfoCalls.isEmpty())
        }

    // ------------------------------------------------------------------
    // Status + eligibility
    // ------------------------------------------------------------------

    @Test
    fun `refreshStatus caches the latest snapshot in status`() =
        runTest {
            assertEquals(openSnapshot(), repo.refreshStatus())
            assertEquals(openSnapshot(), repo.status.value)

            bridge.faucetStatusV2Result = openSnapshot().copy(funded = false)
            assertEquals(bridge.faucetStatusV2Result, repo.refreshStatus())
            assertEquals(bridge.faucetStatusV2Result, repo.status.value)
        }

    @Test
    fun `claimEligibility reports the honest local gates`() =
        runTest {
            insertWalletRow()
            // The estimate hydrates the snapshot once for background callers,
            // so the first call already sees the open, funded faucet.
            val ready = repo.claimEligibility(ACCOUNT_ID)
            assertTrue(ready.eligible)
            assertEquals("starter", ready.expectedKind)
            assertEquals("Ready to claim a starter grant", ready.reason)
            assertEquals(0, ready.ipGrantsUsedToday)
            assertEquals(3, ready.ipGrantsPerDay)
            assertNotNull(ready.poolRemainingFlop)

            // A recent grant puts the wallet into its cooldown window (and makes it a refill candidate).
            insertWalletRow(
                claimState =
                    FaucetClaimState(
                        lastOutcomeKind = "Granted",
                        lastClaimAtEpochMs = System.currentTimeMillis(),
                        lifetimeGrantedFlop = 10L,
                        claimCount = 1,
                    ),
            )
            val cooldown = repo.claimEligibility(ACCOUNT_ID)
            assertFalse(cooldown.eligible)
            assertEquals("Per-wallet 24h cooldown active", cooldown.reason)
            assertEquals("refill", cooldown.expectedKind)
            assertNotNull(cooldown.nextEligibleAtEpochMs)
        }

    @Test
    fun `claimEligibility refuses an unknown account`() =
        runTest {
            val eligibility = repo.claimEligibility("no-such-wallet")

            assertFalse(eligibility.eligible)
            assertEquals("Account not found", eligibility.reason)
        }

    // ------------------------------------------------------------------
    // Fixtures and helpers
    // ------------------------------------------------------------------

    /** Inserts the wallet row the repository reads and writes claim state on. */
    private suspend fun insertWalletRow(claimState: FaucetClaimState? = null) {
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
                claimStateJson = claimState?.let { json.encodeToString(it) },
            ),
        )
    }

    /** Inserts an unreconciled Unknown record and returns its id. */
    private suspend fun insertUnknownRecord(
        requestedAtEpochMs: Long,
        nonce: String = "1700000000123",
    ): Long =
        claimDao.insert(
            FaucetClaimEntity(
                accountId = ACCOUNT_ID,
                address = TEST_ADDRESS,
                nonce = nonce,
                signatureHex = UNKNOWN_SIGNATURE,
                requestedAtEpochMs = requestedAtEpochMs,
                outcomeKind = ClaimOutcomeKind.Unknown.name,
                message = "gateway timeout",
            ),
        )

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

    /** An open, funded GET /limits snapshot with the official per-IP caps. */
    private fun openSnapshot(): FaucetStatusSnapshot = testFaucetStatusSnapshot(status = "open")

    private fun granted(): FaucetClaimV2Result =
        FaucetClaimV2Result(
            kind = ClaimOutcomeKind.Granted,
            amountFlop = 1L,
            txHash = "0x" + "ab".repeat(32),
            transferStatus = "included",
        )

    private suspend fun storedClaimState(): FaucetClaimState = requireNotNull(storedClaimStateOrNull())

    private suspend fun storedClaimStateOrNull(): FaucetClaimState? = walletDao.get(ACCOUNT_ID)?.claimStateJson?.let { json.decodeFromString<FaucetClaimState>(it) }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        const val ACCOUNT_ID = "account-1"
        val UNKNOWN_SIGNATURE = "0x" + "aa".repeat(64)
        const val HOUR_MS = 3_600_000L
        const val DAY_MS = 86_400_000L
        const val JITTER_MAX_MS = 120_000L
        const val RECONCILE_ONCE_DELAY_MS = 300_000L
        const val FALLBACK_MIN_MS = 15L * 60 * 1_000
        const val FALLBACK_MAX_MS = 60L * 60 * 1_000
    }
}

/** Recording double for the retry-scheduler side of the claim pipeline. */
class RecordingRetryScheduler : FaucetRetryScheduler {
    /** Every [scheduleReadyCheck] moment in call order (nulls included). */
    val scheduled = mutableListOf<Long?>()

    /** Every [scheduleReconcileCheck] delay in call order. */
    val reconcileScheduled = mutableListOf<Long>()

    override fun scheduleReadyCheck(atEpochMs: Long?) {
        scheduled += atEpochMs
    }

    override fun scheduleReconcileCheck(delayMs: Long) {
        reconcileScheduled += delayMs
    }
}
