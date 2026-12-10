package com.secretarrow.flgo.feature.wallet

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.secretarrow.flgo.core.data.model.ClaimEligibility
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.ClaimRecord
import com.secretarrow.flgo.core.data.model.FaucetClaimState
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.data.repo.FaucetRepository
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.util.Formatters
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Faucet claim flow: Idle → Review → (Claiming → Outcome | NeedsWeb | Failed).
 * The claim is ONLY executed after the user confirms the review card —
 * [confirmClaim] is never called implicitly.
 */
sealed interface ClaimFlowUi {
    data object Idle : ClaimFlowUi

    /**
     * Pre-claim review: address, expected grant and the current cooldown state.
     * [accountId] pins the reviewed wallet — [WalletViewModel.confirmClaim]
     * aborts when the active wallet no longer matches (wallet rows stay
     * tappable while the review card is open).
     */
    data class Review(
        val accountId: String,
        val address: String,
        val expectedGrant: String,
        val expectedForWallet: String,
        val cooldownText: String,
        val eligible: Boolean,
    ) : ClaimFlowUi

    data object Claiming : ClaimFlowUi

    /** Typed post-claim outcome; [message] is the reason-specific display text. */
    data class Outcome(
        val record: ClaimRecord,
        val message: String,
    ) : ClaimFlowUi

    /** Captcha-gated pool: the official web faucet must complete this flow. */
    data class NeedsWeb(
        val url: String,
        val message: String,
    ) : ClaimFlowUi

    /** Transport / precondition failure (offline, no wallet). */
    data class Failed(
        val message: String,
    ) : ClaimFlowUi
}

/** Wallet tab UI state (Loading / Content / Error with retry). */
sealed interface WalletUiState {
    data object Loading : WalletUiState

    data class Content(
        val accounts: List<WalletAccount>,
        val visibleAccounts: List<WalletAccount>,
        val activeAccount: WalletAccount?,
        val walletCount: Int,
        val searchQuery: String,
        val faucet: FaucetStatusSnapshot?,
        /** Local starter/refill prediction for the ACTIVE wallet (null until computed). */
        val claimPrediction: ClaimEligibility?,
        val claim: ClaimFlowUi,
        val refreshing: Boolean,
        val offline: Boolean,
        val autoClaimEnabled: Boolean,
        val actionError: String?,
    ) : WalletUiState

    data class Error(
        val message: String,
    ) : WalletUiState
}

/**
 * Wallet hub: searchable multi-wallet list (cap 1000), the active wallet with
 * its claim state, live faucet status and the review-then-execute claim flow.
 * Switching wallets is manual only — the user taps a wallet row.
 */
@HiltViewModel
class WalletViewModel
    @Inject
    constructor(
        private val walletRepo: WalletRepository,
        private val faucetRepo: FaucetRepository,
        private val settingsRepo: SettingsRepository,
    ) : ViewModel() {
        private data class Live(
            val claim: ClaimFlowUi = ClaimFlowUi.Idle,
            val refreshing: Boolean = true,
            val offline: Boolean = false,
            val searchQuery: String = "",
            val actionError: String? = null,
            val eligibility: ClaimEligibility? = null,
        )

        private val live = MutableStateFlow(Live())
        private val retryTick = MutableStateFlow(0)

        @OptIn(ExperimentalCoroutinesApi::class)
        val uiState: StateFlow<WalletUiState> =
            retryTick
                .flatMapLatest<Int, WalletUiState> {
                    combine(
                        walletRepo.accounts,
                        walletRepo.activeAccount,
                        faucetRepo.status,
                        settingsRepo.settings.map { it.notifications.autoClaimEnabled }.distinctUntilChanged(),
                        live,
                    ) { accounts, active, faucet, autoClaim, liveState ->
                        val query = liveState.searchQuery.trim()
                        val visible =
                            if (query.isEmpty()) {
                                accounts
                            } else {
                                accounts.filter { account ->
                                    account.name.contains(query, ignoreCase = true) ||
                                        account.address.contains(query, ignoreCase = true)
                                }
                            }
                        WalletUiState.Content(
                            accounts = accounts,
                            visibleAccounts = visible,
                            activeAccount = active,
                            walletCount = accounts.size,
                            searchQuery = liveState.searchQuery,
                            faucet = faucet,
                            claimPrediction = if (active == null) null else liveState.eligibility,
                            claim = liveState.claim,
                            refreshing = liveState.refreshing,
                            offline = liveState.offline,
                            autoClaimEnabled = autoClaim,
                            actionError = liveState.actionError,
                        )
                    }
                }.catch { emit(WalletUiState.Error("Could not load your wallets. ${it.message ?: ""}".trim())) }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WalletUiState.Loading)

        init {
            refresh()
            observeClaimPrediction()
        }

        /** Reloads the faucet status and the ACTIVE account balance (async, inline). */
        fun refresh() {
            retryTick.value = retryTick.value + 1
            live.update { it.copy(refreshing = true) }
            viewModelScope.launch {
                var offline = false
                try {
                    val active = walletRepo.activeAccount.first()
                    if (active != null) {
                        runCatching { walletRepo.refreshBalance(active.id) }.onFailure { offline = true }
                    }
                    val refreshed = runCatching { faucetRepo.refreshStatus() }.getOrNull()
                    if (refreshed == null) offline = true
                    if (active != null) {
                        runCatching { faucetRepo.claimEligibility(active.id) }
                            .onSuccess { eligibility -> live.update { it.copy(eligibility = eligibility) } }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A DataStore/Room read failure must degrade to the offline
                    // banner, never crash the app or leave refreshing stuck on.
                    offline = true
                } finally {
                    live.update { it.copy(refreshing = false, offline = offline) }
                }
            }
        }

        /**
         * Keeps the starter/refill prediction in sync with the ACTIVE wallet. The
         * account row itself is the key: it re-emits on wallet switches AND on
         * claim-state / balance updates (after a claim or a balance refresh), so
         * the mode chip always reflects the freshest local estimate. A failing
         * eligibility call only clears the prediction — the server keeps the
         * final word on every rule either way.
         */
        private fun observeClaimPrediction() {
            viewModelScope.launch {
                try {
                    walletRepo.activeAccount
                        .distinctUntilChanged()
                        .collectLatest { account ->
                            if (account == null) {
                                live.update { it.copy(eligibility = null) }
                            } else {
                                runCatching { faucetRepo.claimEligibility(account.id) }
                                    .onSuccess { eligibility -> live.update { it.copy(eligibility = eligibility) } }
                                    .onFailure { live.update { it.copy(eligibility = null) } }
                            }
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    live.update { it.copy(eligibility = null) }
                }
            }
        }

        /** Opens the pre-claim review for the active wallet; nothing is signed yet. */
        fun beginClaim() {
            viewModelScope.launch {
                val active =
                    try {
                        walletRepo.activeAccount.first()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        live.update { it.copy(actionError = "Could not read your wallets: ${e.message ?: "unknown error"}.") }
                        return@launch
                    }
                if (active == null) {
                    live.update {
                        it.copy(claim = ClaimFlowUi.Failed("Create or import a wallet before claiming from the faucet."))
                    }
                    return@launch
                }
                val eligibility =
                    runCatching { faucetRepo.claimEligibility(active.id) }.getOrElse {
                        ClaimEligibility(eligible = false, reason = "Eligibility check failed", expectedKind = "starter")
                    }
                live.update {
                    it.copy(
                        claim =
                            ClaimFlowUi.Review(
                                accountId = active.id,
                                address = active.address,
                                expectedGrant = describeExpectedGrant(faucetRepo.status.value),
                                expectedForWallet = describeExpectedForWallet(eligibility),
                                cooldownText = describeCooldown(eligibility, active.claimState),
                                eligible = eligibility.eligible,
                            ),
                    )
                }
            }
        }

        /** Executes the signed claim for the reviewed wallet — always a user action here. */
        fun confirmClaim() {
            val review = live.value.claim as? ClaimFlowUi.Review ?: return
            viewModelScope.launch {
                val active =
                    try {
                        walletRepo.activeAccount.first()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        live.update { it.copy(actionError = "Could not read your wallets: ${e.message ?: "unknown error"}.") }
                        return@launch
                    }
                if (active == null) {
                    live.update {
                        it.copy(claim = ClaimFlowUi.Failed("Create or import a wallet before claiming from the faucet."))
                    }
                    return@launch
                }
                if (active.id != review.accountId) {
                    // Wallet rows stay tappable while the review card is open —
                    // never claim for a wallet the user did not just review.
                    live.update {
                        it.copy(claim = ClaimFlowUi.Failed("The active wallet changed — review the claim again."))
                    }
                    return@launch
                }
                live.update { it.copy(claim = ClaimFlowUi.Claiming) }
                try {
                    val record = faucetRepo.claim(accountId = active.id, autoTriggered = false)
                    live.update { it.copy(claim = mapOutcome(record)) }
                    if ((live.value.claim as? ClaimFlowUi.Outcome)?.record?.kind == ClaimOutcomeKind.Granted) {
                        runCatching { walletRepo.refreshBalance(active.id) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    live.update { it.copy(claim = ClaimFlowUi.Failed("Faucet unreachable — check your connection and try again.")) }
                }
            }
        }

        /** Clears the current claim flow back to idle. */
        fun dismissClaim() {
            live.update { it.copy(claim = ClaimFlowUi.Idle) }
        }

        /** Case-insensitive search over wallet name and address. */
        fun setSearch(query: String) {
            live.update { it.copy(searchQuery = query) }
        }

        /** Marks the account with [id] as the active one (manual switching only). */
        fun setActive(id: String) {
            viewModelScope.launch {
                try {
                    walletRepo.setActive(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    live.update { it.copy(actionError = "Could not switch wallets: ${e.message ?: "unknown error"}.") }
                }
            }
        }

        /** Renames one wallet; a blank name is refused. */
        fun rename(
            id: String,
            name: String,
        ) {
            val trimmed = name.trim()
            if (trimmed.isEmpty()) {
                live.update { it.copy(actionError = "Enter a name before saving.") }
                return
            }
            viewModelScope.launch {
                try {
                    walletRepo.rename(id, trimmed)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    live.update { it.copy(actionError = "Could not rename the wallet: ${e.message ?: "unknown error"}.") }
                }
            }
        }

        /** Deletes one wallet after the user confirmed inline. */
        fun delete(id: String) {
            viewModelScope.launch {
                try {
                    walletRepo.delete(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    live.update { it.copy(actionError = "Could not delete the wallet: ${e.message ?: "unknown error"}.") }
                }
            }
        }

        /** Clears a transient list-action error banner. */
        fun clearActionError() {
            live.update { it.copy(actionError = null) }
        }

        /** Maps a persisted claim record to the typed claim-flow state. */
        private fun mapOutcome(record: ClaimRecord): ClaimFlowUi =
            when (record.kind) {
                ClaimOutcomeKind.RequiresWeb ->
                    ClaimFlowUi.NeedsWeb(
                        url = WEB_FAUCET_URL,
                        message = "This claim must be completed in the web faucet (captcha-gated pool).",
                    )
                else -> ClaimFlowUi.Outcome(record = record, message = describeOutcome(record))
            }

        /** Reason-specific display text for a typed outcome (binding contract wording). */
        private fun describeOutcome(record: ClaimRecord): String {
            val now = Formatters.epochOfNow()
            return when (record.kind) {
                ClaimOutcomeKind.Granted -> "Granted ${record.amountFlop ?: 0} FLOP."
                ClaimOutcomeKind.Unknown ->
                    if (record.reason == "grant_pending") {
                        "Claim accepted and queued — the app follows its receipt in the background."
                    } else {
                        "Confirming — reconciling with the same signature."
                    }
                ClaimOutcomeKind.RequiresWeb -> "This claim must be completed in the web faucet."
                ClaimOutcomeKind.Refused ->
                    when (record.reason) {
                        "daily_cap" -> {
                            val at = record.nextFreeAtEpochMs ?: record.retryAfterSeconds?.let { now + it * 1_000 }
                            if (at != null) "Shared pool full — retry at ${formatClock(at)}." else "Shared pool full — retry later."
                        }
                        "agent_daily_cap" -> {
                            val at = record.nextEligibleAtEpochMs
                            if (at != null && at > now) {
                                "Wallet hit its 24h cap — next claim in ${Formatters.formatCountdown(at - now)}."
                            } else {
                                "Wallet hit its 24h cap — try again later."
                            }
                        }
                        "low_balance" -> "Faucet out of funds, we will alert you on refill."
                        "faucet_busy" -> {
                            val at = record.nextFreeAtEpochMs ?: record.retryAfterSeconds?.let { now + it * 1_000 }
                            if (at != null) "Queue full — auto-retry scheduled at ${formatClock(at)}." else "Queue full — auto-retry scheduled."
                        }
                        else -> {
                            val reason = record.reason?.let { " ($it)" }.orEmpty()
                            val detail = record.message?.takeIf { it.isNotBlank() } ?: "No further details were provided."
                            "The faucet refused this claim$reason. $detail"
                        }
                    }
            }
        }

        private fun describeExpectedGrant(snapshot: FaucetStatusSnapshot?): String {
            val grant = snapshot?.grantFlop ?: DEFAULT_GRANT_FLOP
            val refill = snapshot?.refillFlop ?: DEFAULT_REFILL_FLOP
            val minSpend = snapshot?.minimumRefillSpendFlop ?: DEFAULT_MIN_REFILL_SPEND
            return "$grant FLOP starter / $refill FLOP refill (after ≥$minSpend FLOP spent on inference)"
        }

        private fun describeExpectedForWallet(eligibility: ClaimEligibility): String =
            if (eligibility.expectedKind == "refill") {
                "Refill expected — the previous grant appears spent on inference."
            } else {
                "Starter grant expected — first claim for this wallet."
            }

        private fun describeCooldown(
            eligibility: ClaimEligibility,
            claimState: FaucetClaimState?,
        ): String {
            val now = Formatters.epochOfNow()
            val at = eligibility.nextEligibleAtEpochMs ?: claimState?.nextEligibleAtEpochMs
            return if (at != null && at > now) {
                "Cooldown: ${Formatters.formatCountdown(at - now)} remaining"
            } else {
                "Eligible now"
            }
        }

        private fun formatClock(epochMs: Long): String =
            Instant
                .ofEpochMilli(epochMs)
                .atZone(ZoneId.systemDefault())
                .toLocalTime()
                .format(CLOCK)

        companion object {
            const val WEB_FAUCET_URL = "https://faucet.flop.network"
            private const val DEFAULT_GRANT_FLOP = 1L
            private const val DEFAULT_REFILL_FLOP = 10L
            private const val DEFAULT_MIN_REFILL_SPEND = 0.5
            private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
        }
    }
