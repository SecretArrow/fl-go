package com.secretarrow.flgo.work

import com.secretarrow.flgo.core.data.model.Announcement
import com.secretarrow.flgo.core.data.model.ClaimEligibility
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.ClaimRecord
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.data.repo.AnnouncementRepository
import com.secretarrow.flgo.core.data.repo.FaucetRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.notifications.Notifier
import com.secretarrow.flgo.testing.FakeNotifier
import com.secretarrow.flgo.testing.TEST_ADDRESS
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf

//
// In-memory doubles for the faucet-v2 and announcement repositories plus a
// notifier wrapper that records the new background notification calls. They
// mirror the observable semantics of the shared testing fakes and live next to
// the worker tests that own them.
//

/** Eligibility builder used by the faucet worker tests. */
internal fun eligible(
    eligible: Boolean = true,
    nextEligibleAtEpochMs: Long? = null,
) = ClaimEligibility(
    eligible = eligible,
    reason = if (eligible) "cooldown over" else "cooldown active",
    nextEligibleAtEpochMs = nextEligibleAtEpochMs,
    expectedKind = "starter",
)

/** Claim record builder used by the faucet worker tests. */
internal fun grantedClaim(
    kind: ClaimOutcomeKind = ClaimOutcomeKind.Granted,
    amountFlop: Long? = 10L,
) = ClaimRecord(
    id = 1L,
    accountId = "account-1",
    address = TEST_ADDRESS,
    nonce = "1000",
    signatureHex = "0x00",
    requestedAtEpochMs = 0L,
    kind = kind,
    amountFlop = amountFlop,
)

/** Status snapshot builder used by the faucet worker tests. */
internal fun testStatusSnapshot() =
    FaucetStatusSnapshot(
        status = "running",
        funded = true,
        balanceFlop = 1_000_000L,
        minBalanceFlop = 100L,
        dailyCapLimitFlop = 10L,
        dailyCapUsedFlop = 1L,
        dailyCapRemainingFlop = 9L,
        grantFlop = 1L,
        refillFlop = 10L,
        rolling24hCapFlop = 10L,
        minimumRefillSpendFlop = 0.5,
        cooldownSeconds = 86_400L,
        pendingGrants = 0,
        chatStarterAvailable = true,
        asOfEpochMs = 0L,
    )

/** In-memory [FaucetRepository] double with per-call recording and fault injection. */
internal class FakeFaucetRepository : FaucetRepository {
    override val status = MutableStateFlow<FaucetStatusSnapshot?>(null)

    val refreshStatusCalls = mutableListOf<Unit>()
    var refreshStatusError: Throwable? = null
    var refreshStatusResult: FaucetStatusSnapshot = testStatusSnapshot()

    val claimEligibilityCalls = mutableListOf<String>()
    var claimEligibilityResult: ClaimEligibility = eligible()
    var claimEligibilityError: Throwable? = null

    val claimCalls = mutableListOf<Pair<String, Boolean>>()
    var claimResult: ClaimRecord = grantedClaim()
    var claimError: Throwable? = null

    val reconcileCalls = mutableListOf<Unit>()
    var reconcileResult: Int = 0
    var reconcileError: Throwable? = null

    override suspend fun refreshStatus(): FaucetStatusSnapshot {
        refreshStatusCalls += Unit
        refreshStatusError?.let { throw it }
        status.value = refreshStatusResult
        return refreshStatusResult
    }

    override suspend fun claimEligibility(accountId: String): ClaimEligibility {
        claimEligibilityCalls += accountId
        claimEligibilityError?.let { throw it }
        return claimEligibilityResult
    }

    override suspend fun claim(
        accountId: String,
        autoTriggered: Boolean,
    ): ClaimRecord {
        claimCalls += accountId to autoTriggered
        claimError?.let { throw it }
        return claimResult
    }

    override fun claimsFor(accountId: String): Flow<List<ClaimRecord>> = flowOf(emptyList())

    override fun recentClaims(): Flow<List<ClaimRecord>> = flowOf(emptyList())

    override suspend fun reconcile(): Int {
        reconcileCalls += Unit
        reconcileError?.let { throw it }
        return reconcileResult
    }
}

/** In-memory [AnnouncementRepository] double. */
internal class FakeAnnouncementRepository : AnnouncementRepository {
    val announcementsFlow = MutableStateFlow<List<Announcement>>(emptyList())
    val unseenCountFlow = MutableStateFlow(0)

    override val announcements: Flow<List<Announcement>> get() = announcementsFlow
    override val unseenCount: Flow<Int> get() = unseenCountFlow

    val refreshCalls = mutableListOf<Unit>()
    var refreshResult: Int = 0
    var refreshError: Throwable? = null

    val markSeenCalls = mutableListOf<Unit>()

    override suspend fun refresh(): Int {
        refreshCalls += Unit
        refreshError?.let { throw it }
        return refreshResult
    }

    override suspend fun markSeen() {
        markSeenCalls += Unit
    }
}

/**
 * [Notifier] wrapper that keeps the shared [FakeNotifier] behavior for the
 * legacy calls and records the background-module additions (the interface
 * declares them as no-op defaults, so a plain FakeNotifier would drop them).
 */
internal class RecordingNotifier(
    private val delegate: Notifier = FakeNotifier(),
) : Notifier by delegate {
    val faucetReadyWindowCalls = mutableListOf<Boolean>()
    val faucetGrantedCalls = mutableListOf<Pair<Boolean, Long>>()
    val faucetClaimFailedCalls = mutableListOf<Boolean>()
    val announcementCalls = mutableListOf<Pair<Boolean, Int>>()

    override fun postFaucetReadyWindow(enabled: Boolean) {
        // Mirror the real notifier: a disabled alert never posts.
        if (!enabled) return
        faucetReadyWindowCalls += enabled
    }

    override fun postFaucetGranted(
        enabled: Boolean,
        amountFlop: Long,
    ) {
        if (!enabled) return
        faucetGrantedCalls += enabled to amountFlop
    }

    override fun postFaucetClaimFailed(enabled: Boolean) {
        if (!enabled) return
        faucetClaimFailedCalls += enabled
    }

    override fun postAnnouncements(
        enabled: Boolean,
        count: Int,
    ) {
        if (!enabled) return
        announcementCalls += enabled to count
    }
}

/** Wraps a [WalletRepository] and fails the refresh of [failingId] only. */
internal class FlakyWalletRepository(
    private val delegate: WalletRepository,
    private val failingId: String,
    private val error: Throwable,
) : WalletRepository by delegate {
    override suspend fun refreshBalance(id: String): WalletAccount = if (id == failingId) throw error else delegate.refreshBalance(id)
}

/** Records how many wallet refreshes overlapped, for the semaphore assertions. */
internal class ConcurrencyProbeWalletRepository(
    private val delegate: WalletRepository,
) : WalletRepository by delegate {
    var inFlight: Int = 0
        private set
    var maxInFlight: Int = 0
        private set

    override suspend fun refreshBalance(id: String): WalletAccount {
        inFlight += 1
        maxInFlight = maxOf(maxInFlight, inFlight)
        try {
            delay(10)
            return delegate.refreshBalance(id)
        } finally {
            inFlight -= 1
        }
    }
}
