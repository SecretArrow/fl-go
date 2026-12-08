package com.secretarrow.flgo.core.data.repo

import com.secretarrow.flgo.core.FlCoreBridge
import com.secretarrow.flgo.core.FlCoreException
import com.secretarrow.flgo.core.chain.FaucetClientV2
import com.secretarrow.flgo.core.chain.FlConstants
import com.secretarrow.flgo.core.data.db.FaucetClaimDao
import com.secretarrow.flgo.core.data.db.FaucetClaimEntity
import com.secretarrow.flgo.core.data.db.WalletDao
import com.secretarrow.flgo.core.data.model.ClaimEligibility
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.ClaimRecord
import com.secretarrow.flgo.core.data.model.FaucetClaimState
import com.secretarrow.flgo.core.data.model.FaucetClaimV2Result
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.core.data.model.WalletAccount
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * [FaucetRepository] for the official signed agent-claim protocol (the
 * @flop-labs/sdk `claimTestnetAgentFunds` contract, mirrored by
 * [FaucetClientV2]).
 *
 * The repository is deliberately local-first and honest: every eligibility
 * rule below mirrors a server-side limit, the server always re-checks, and
 * refusals are persisted for the audit trail instead of being hidden. Two
 * storage points carry the state:
 * - `faucet_claim` rows ([FaucetClaimDao]) are the full per-attempt history.
 *   Ambiguous `Unknown` outcomes keep their nonce + signature so [reconcile]
 *   can repeat the exact same request — never a fresh nonce.
 * - the wallet row's `claimStateJson` ([WalletDao.updateClaimState]; the row
 *   itself is owned by the multi-wallet store) caches the cooldown window,
 *   lifetime grant total and the local refill estimate.
 *
 * Pipeline of [claim]: chain-identity check → local eligibility → sr25519
 * signature over `flop-faucet-agent/v1|<D10 genesis>|<address>|<nonce>` →
 * POST → persist the [ClaimRecord] → update the wallet claim state → activity
 * log → schedule a follow-up (Retry-After / nextEligibleAt) through
 * [FaucetRetryScheduler]. The seed phrase only ever exists in a local of the
 * signing step: it is never logged, never persisted here, never transmitted.
 */
@Singleton
class FaucetRepositoryImpl
    @Inject
    constructor(
        private val bridge: FlCoreBridge,
        private val walletRepository: WalletRepository,
        private val walletDao: WalletDao,
        private val claimDao: FaucetClaimDao,
        private val activityRepository: ActivityRepository,
        private val retryScheduler: FaucetRetryScheduler,
    ) : FaucetRepository {
        private val statusFlow = MutableStateFlow<FaucetStatusSnapshot?>(null)

        /** Serializes claim pipelines so a double-tap can never double-sign. */
        private val claimMutex = Mutex()

        override val status: StateFlow<FaucetStatusSnapshot?> = statusFlow.asStateFlow()

        /**
         * GET /limits → fresh snapshot. A failure propagates as an exception and
         * the flow keeps the last good value (callers show stale-but-labeled
         * data instead of pretending nothing was known).
         */
        override suspend fun refreshStatus(): FaucetStatusSnapshot =
            withContext(Dispatchers.IO) {
                val snapshot = bridge.faucetStatusV2()
                statusFlow.value = snapshot
                snapshot
            }

        /**
         * Local, honest eligibility estimate for one wallet. Never a promise —
         * the server has the final word on every rule checked here.
         */
        override suspend fun claimEligibility(accountId: String): ClaimEligibility =
            withContext(Dispatchers.IO) {
                // Background callers (FaucetReadyWorker) may run before any
                // status fetch in this process — hydrate the snapshot once.
                if (statusFlow.value == null) {
                    runCatching { refreshStatus() }
                }
                val account = walletRepository.getAccount(accountId)
                account?.let { eligibility(it, statusFlow.value) }
                    ?: ClaimEligibility(
                        eligible = false,
                        reason = REASON_ACCOUNT_MISSING,
                        expectedKind = EXPECTED_KIND_STARTER,
                    )
            }

        /**
         * The full claim pipeline for one wallet. [autoTriggered] marks a
         * background (opt-in auto-claim) call; the pipeline is identical — the
         * local eligibility gate below is what makes both callers skip the POST
         * when claiming would be pointless.
         */
        override suspend fun claim(
            accountId: String,
            autoTriggered: Boolean,
        ): ClaimRecord =
            withContext(Dispatchers.IO) {
                claimMutex.withLock {
                    val account =
                        walletRepository.getAccount(accountId)
                            ?: throw FlCoreException("Account not found")
                    // Bind the endpoint to the D10 testnet before anything is
                    // signed (defends against DNS hijack / stale endpoints).
                    val chain = bridge.faucetChainInfo()
                    if (chain.network != NETWORK_TESTNET || !chain.genesisHash.equals(FlConstants.D10_GENESIS_HASH, ignoreCase = true)) {
                        throw FlCoreException("Faucet chain identity mismatch")
                    }
                    val eligibility =
                        run {
                            // Same hydration rule as claimEligibility: the one-time
                            // ready-check may be the first faucet call of a process.
                            if (statusFlow.value == null) {
                                runCatching { refreshStatus() }
                            }
                            eligibility(account, statusFlow.value)
                        }
                    if (!eligibility.eligible) {
                        refusedLocally(account, eligibility.reason)
                    } else {
                        val nonce = System.currentTimeMillis().toString()
                        val message =
                            listOf(FaucetClientV2.CLAIM_MESSAGE_PREFIX, FlConstants.D10_GENESIS_HASH, account.address, nonce)
                                .joinToString("|")
                        // revealMnemonic already throws a clear FlCoreException
                        // when the seed is not locally available; it propagates.
                        val mnemonic = walletRepository.revealMnemonic(accountId)
                        val signatureHex = bridge.sr25519SignMessage(mnemonic, message)
                        val result = bridge.faucetClaimSigned(account.address, nonce, signatureHex)
                        val record = persistClaim(account, nonce, signatureHex, result)
                        val walletState = applyOutcomeToWallet(record, result, countAttempt = true)
                        activityRepository.record(
                            accountId = accountId,
                            address = account.address,
                            kind = ActivityKinds.FAUCET_CLAIM,
                            detail = activityDetail(result, result.tier),
                            freeFlop = null,
                            nonce = null,
                        )
                        retryScheduler.scheduleReadyCheck(
                            walletState.nextEligibleAtEpochMs
                                ?: result.retryAfterSeconds?.let { record.requestedAtEpochMs + it * MILLIS_PER_SECOND },
                        )
                        record
                    }
                }
            }

        override fun claimsFor(accountId: String): Flow<List<ClaimRecord>> = claimDao.observeForAccount(accountId).map { rows -> rows.map { it.toRecord() } }

        override fun recentClaims(): Flow<List<ClaimRecord>> = claimDao.observeAll().map { rows -> rows.map { it.toRecord() } }

        /**
         * Closes ambiguous claims by repeating the SAME address + nonce +
         * signature. `Granted`/`Refused` (and captcha-gated `RequiresWeb`) are
         * settled; a still-`Unknown` answer stays open for the next pass.
         * Records older than 48 h are marked reconciled with reason `stale`
         * (their outcome stays Unknown — that is the honest answer) so nothing
         * retries forever. Returns how many records were closed this pass.
         */
        override suspend fun reconcile(): Int =
            withContext(Dispatchers.IO) {
                var resolved = 0
                val now = System.currentTimeMillis()
                for (record in claimDao.allUnreconciled()) {
                    if (now - record.requestedAtEpochMs > RECONCILE_STALE_MS) {
                        claimDao.markOutcome(
                            id = record.id,
                            outcomeKind = record.outcomeKind,
                            amountFlop = null,
                            txHash = null,
                            transferStatus = null,
                            reason = STALE_REASON,
                            action = null,
                            message = "No definitive answer within 48 h — retries abandoned",
                            retryAfterSeconds = null,
                            nextEligibleAtEpochMs = null,
                            nextFreeAtEpochMs = null,
                            rewardGuidance = null,
                            inferenceSpendUrl = null,
                            reconciled = true,
                        )
                        resolved++
                        continue
                    }
                    val result = bridge.faucetClaimSigned(record.address, record.nonce, record.signatureHex)
                    val settled = result.kind != ClaimOutcomeKind.Unknown
                    claimDao.markOutcome(
                        id = record.id,
                        outcomeKind = result.kind.name,
                        amountFlop = result.amountFlop,
                        txHash = result.txHash,
                        transferStatus = result.transferStatus,
                        reason = result.reason,
                        action = result.action,
                        message = result.message,
                        retryAfterSeconds = result.retryAfterSeconds,
                        nextEligibleAtEpochMs = result.nextEligibleAtEpochMs,
                        nextFreeAtEpochMs = result.nextFreeAtEpochMs,
                        rewardGuidance = result.rewardGuidance,
                        inferenceSpendUrl = result.inferenceSpendUrl,
                        reconciled = settled,
                    )
                    if (settled) {
                        if (result.kind == ClaimOutcomeKind.Granted) {
                            applyOutcomeToWallet(record, result, countAttempt = false)
                        }
                        resolved++
                    }
                }
                resolved
            }

        // ------------------------------------------------------------------
        // Eligibility (local, honest — the server re-checks every rule)
        // ------------------------------------------------------------------

        /**
         * Rule order: missing status snapshot → funding → per-wallet cooldown →
         * stored next-eligible window → per-IP rolling-day attempt cap. The
         * attempt cap counts every persisted attempt (all outcomes, all
         * accounts) because this device is exactly one IP to the faucet.
         */
        private suspend fun eligibility(
            account: WalletAccount,
            snapshot: FaucetStatusSnapshot?,
        ): ClaimEligibility {
            val state = claimStateOf(account.id)
            val expectedKind =
                if (state == null || state.lifetimeGrantedFlop <= 0L) EXPECTED_KIND_STARTER else EXPECTED_KIND_REFILL
            val now = System.currentTimeMillis()
            val dailyAttempts = claimDao.observeAll().first().count { it.requestedAtEpochMs >= now - ROLLING_DAY_MS }
            val cooldownEnd = state?.lastClaimAtEpochMs?.plus((snapshot?.cooldownSeconds ?: 0L) * MILLIS_PER_SECOND)
            val storedWindow = state?.nextEligibleAtEpochMs
            val blocker =
                when {
                    snapshot == null -> REASON_STATUS_UNAVAILABLE to null
                    !snapshot.funded || snapshot.status != FAUCET_STATUS_OPEN -> REASON_OUT_OF_FUNDS to null
                    cooldownEnd != null && cooldownEnd > now -> REASON_COOLDOWN to cooldownEnd
                    storedWindow != null && storedWindow > now -> REASON_NEXT_WINDOW to storedWindow
                    dailyAttempts >= (snapshot.perClient?.ipGrantsPerDay ?: DEFAULT_IP_GRANTS_PER_DAY) -> REASON_IP_CAP to null
                    else -> null
                }
            return if (blocker == null) {
                ClaimEligibility(eligible = true, reason = "Ready to claim a $expectedKind grant", expectedKind = expectedKind)
            } else {
                ClaimEligibility(eligible = false, reason = blocker.first, nextEligibleAtEpochMs = blocker.second, expectedKind = expectedKind)
            }
        }

        /** The wallet row's cached claim state; corrupt JSON degrades to "unknown". */
        private suspend fun claimStateOf(accountId: String): FaucetClaimState? = decodeClaimState(walletDao.get(accountId)?.claimStateJson)

        private fun decodeClaimState(raw: String?): FaucetClaimState? = raw?.let { runCatching { json.decodeFromString<FaucetClaimState>(it) }.getOrNull() }

        // ------------------------------------------------------------------
        // Claim outcome bookkeeping
        // ------------------------------------------------------------------

        /** Persists a local refusal (nothing was signed or sent) for the audit trail. */
        private suspend fun refusedLocally(
            account: WalletAccount,
            reason: String,
        ): ClaimRecord {
            val id =
                claimDao.insert(
                    FaucetClaimEntity(
                        accountId = account.id,
                        address = account.address,
                        nonce = "",
                        signatureHex = "",
                        requestedAtEpochMs = System.currentTimeMillis(),
                        outcomeKind = ClaimOutcomeKind.Refused.name,
                        reason = LOCAL_REFUSAL_REASON,
                        message = reason,
                        reconciled = true,
                    ),
                )
            activityRepository.record(
                accountId = account.id,
                address = account.address,
                kind = ActivityKinds.FAUCET_CLAIM,
                detail = "Faucet claim refused: $reason",
                freeFlop = null,
                nonce = null,
            )
            return claimDao.get(id) ?: throw FlCoreException("Claim record could not be stored")
        }

        /** Persists one POST outcome; Unknown keeps its nonce + signature for [reconcile]. */
        private suspend fun persistClaim(
            account: WalletAccount,
            nonce: String,
            signatureHex: String,
            result: FaucetClaimV2Result,
        ): ClaimRecord {
            val id =
                claimDao.insert(
                    FaucetClaimEntity(
                        accountId = account.id,
                        address = account.address,
                        nonce = nonce,
                        signatureHex = signatureHex,
                        requestedAtEpochMs = System.currentTimeMillis(),
                        outcomeKind = result.kind.name,
                        amountFlop = result.amountFlop,
                        txHash = result.txHash,
                        transferStatus = result.transferStatus,
                        reason = result.reason,
                        action = result.action,
                        message = result.message,
                        retryAfterSeconds = result.retryAfterSeconds,
                        nextEligibleAtEpochMs = result.nextEligibleAtEpochMs,
                        nextFreeAtEpochMs = result.nextFreeAtEpochMs,
                        rewardGuidance = result.rewardGuidance,
                        inferenceSpendUrl = result.inferenceSpendUrl,
                        reconciled = result.kind != ClaimOutcomeKind.Unknown,
                    ),
                )
            return claimDao.get(id) ?: throw FlCoreException("Claim record could not be stored")
        }

        /**
         * Folds one outcome into the wallet's cached claim state. [countAttempt]
         * is true for the original pipeline and false for reconciliation, which
         * never counts the same POST twice. A record older than the state's last
         * claim (a late-resolved 5xx) only adds its confirmed grant amount — the
         * newer claim's timing stands.
         */
        private suspend fun applyOutcomeToWallet(
            record: FaucetClaimEntity,
            result: FaucetClaimV2Result,
            countAttempt: Boolean,
        ): FaucetClaimState {
            val row = walletDao.get(record.accountId)
            val previous = decodeClaimState(row?.claimStateJson)
            val freeFlop = row?.balanceFreeFlop?.toDoubleOrNull()
            val snapshot = statusFlow.value
            val granted = result.kind == ClaimOutcomeKind.Granted
            val grantedAmount = if (granted) result.amountFlop ?: 0L else 0L
            val newerState = previous?.takeIf { it.lastClaimAtEpochMs > record.requestedAtEpochMs }
            val candidate =
                FaucetClaimState(
                    lastOutcomeKind = result.kind.name,
                    lastClaimAtEpochMs = record.requestedAtEpochMs,
                    nextEligibleAtEpochMs =
                        when {
                            newerState != null -> newerState.nextEligibleAtEpochMs
                            granted -> record.requestedAtEpochMs + (snapshot?.cooldownSeconds ?: 0L) * MILLIS_PER_SECOND
                            result.reason == AGENT_DAILY_CAP -> result.nextEligibleAtEpochMs
                            else -> null
                        },
                    lifetimeGrantedFlop = (previous?.lifetimeGrantedFlop ?: 0L) + grantedAmount,
                    claimCount = (previous?.claimCount ?: 0) + if (countAttempt) 1 else 0,
                    refillEligible = refillEstimate(previous, freeFlop, granted, snapshot),
                )
            val state = newerState?.copy(lifetimeGrantedFlop = candidate.lifetimeGrantedFlop) ?: candidate
            walletDao.updateClaimState(record.accountId, json.encodeToString(state))
            return state
        }

        /**
         * Honest local refill estimate: the previous grant counts as spent on
         * inference once the cached free balance dropped at least
         * `minimumRefillSpendFlop` below everything the faucet ever granted.
         * Unknown balance → unknown (null); a grant that just arrived resets it.
         */
        private fun refillEstimate(
            previous: FaucetClaimState?,
            freeFlop: Double?,
            granted: Boolean,
            snapshot: FaucetStatusSnapshot?,
        ): Boolean? =
            when {
                granted -> false
                previous == null || previous.lifetimeGrantedFlop <= 0L -> false
                freeFlop == null -> null
                else -> previous.lifetimeGrantedFlop - freeFlop >= (snapshot?.minimumRefillSpendFlop ?: DEFAULT_MIN_REFILL_SPEND_FLOP)
            }

        /**
         * Human activity-log detail for one POST outcome. The live success
         * payload also carries a `tier` (e.g. "anon_agent") which is appended
         * when present.
         */
        private fun activityDetail(
            result: FaucetClaimV2Result,
            tier: String? = null,
        ): String =
            when (result.kind) {
                ClaimOutcomeKind.Granted ->
                    buildString {
                        append("Faucet claim granted: ${result.amountFlop ?: 0L} FLOP")
                        tier?.let { append(" (tier $it)") }
                    }
                ClaimOutcomeKind.Refused -> "Faucet claim refused: ${result.reason ?: result.message ?: "unknown reason"}"
                ClaimOutcomeKind.RequiresWeb -> "Faucet claim requires the web faucet (captcha-gated pool)"
                ClaimOutcomeKind.Unknown -> "Faucet claim outcome unknown — it will be retried with the same signature"
            }

        /** Maps a stored row to its public view (legacy outcome names degrade to Unknown). */
        private fun FaucetClaimEntity.toRecord(): ClaimRecord =
            ClaimRecord(
                id = id,
                accountId = accountId,
                address = address,
                nonce = nonce,
                signatureHex = signatureHex,
                requestedAtEpochMs = requestedAtEpochMs,
                kind = runCatching { ClaimOutcomeKind.valueOf(outcomeKind) }.getOrDefault(ClaimOutcomeKind.Unknown),
                amountFlop = amountFlop,
                txHash = txHash,
                transferStatus = transferStatus,
                reason = reason,
                action = action,
                message = message,
                retryAfterSeconds = retryAfterSeconds,
                nextEligibleAtEpochMs = nextEligibleAtEpochMs,
                nextFreeAtEpochMs = nextFreeAtEpochMs,
                rewardGuidance = rewardGuidance,
                inferenceSpendUrl = inferenceSpendUrl,
                reconciled = reconciled,
            )

        companion object {
            /** Same tolerant Json the rest of the app uses for stored models. */
            private val json = Json { ignoreUnknownKeys = true }

            private const val NETWORK_TESTNET = "testnet"
            private const val FAUCET_STATUS_OPEN = "open"
            private const val EXPECTED_KIND_STARTER = "starter"
            private const val EXPECTED_KIND_REFILL = "refill"
            private const val REASON_ACCOUNT_MISSING = "Account not found"
            private const val REASON_STATUS_UNAVAILABLE = "Faucet status unavailable"
            private const val REASON_OUT_OF_FUNDS = "Faucet is out of funds — wait for a refill"
            private const val REASON_COOLDOWN = "Per-wallet 24h cooldown active"
            private const val REASON_NEXT_WINDOW = "Next claim window not open yet"
            private const val REASON_IP_CAP = "Daily IP grant limit reached"
            private const val LOCAL_REFUSAL_REASON = "local_ineligible"
            private const val STALE_REASON = "stale"
            private const val AGENT_DAILY_CAP = "agent_daily_cap"
            private const val DEFAULT_IP_GRANTS_PER_DAY = 3
            private const val DEFAULT_MIN_REFILL_SPEND_FLOP = 0.5
            private const val MILLIS_PER_SECOND = 1_000L
            private const val ROLLING_DAY_MS = 24L * 60 * 60 * 1_000
            private const val RECONCILE_STALE_MS = 48L * 60 * 60 * 1_000
        }
    }
