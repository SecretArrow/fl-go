package com.secretarrow.flgo.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.secretarrow.flgo.core.data.model.Announcement
import com.secretarrow.flgo.core.data.model.AppSettings
import com.secretarrow.flgo.core.data.model.Campaign
import com.secretarrow.flgo.core.data.model.CampaignStatus
import com.secretarrow.flgo.core.data.model.ClaimEligibility
import com.secretarrow.flgo.core.data.model.FaucetStatusSnapshot
import com.secretarrow.flgo.core.data.model.NetworkStats
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.data.repo.AirdropRepository
import com.secretarrow.flgo.core.data.repo.AnnouncementRepository
import com.secretarrow.flgo.core.data.repo.CampaignRepository
import com.secretarrow.flgo.core.data.repo.FaucetRepository
import com.secretarrow.flgo.core.data.repo.SettingsRepository
import com.secretarrow.flgo.core.data.repo.StatsRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.util.Formatters
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Home dashboard UI state (Loading / Content / Error with retry). */
sealed interface HomeUiState {
    data object Loading : HomeUiState

    data class Content(
        val account: WalletAccount?,
        val tasksDone: Int,
        val tasksTotal: Int,
        val snapshotDaysLeft: Long,
        val faucet: FaucetStatusSnapshot?,
        val faucetSummary: String,
        /** Local, honest readiness of the ACTIVE wallet (null until computed). */
        val claimEligibility: ClaimEligibility?,
        /** The campaign the dashboard highlights (active one, else the first tracked). */
        val campaign: Campaign?,
        /** Newest announcements for the preview card. */
        val announcements: List<Announcement>,
        val unseenAnnouncements: Int,
        val headBlock: Long?,
        val offline: Boolean,
        val refreshing: Boolean,
        val firstRunDone: Boolean,
    ) : HomeUiState

    data class Error(
        val message: String,
    ) : HomeUiState
}

/**
 * Home dashboard: active account + balance, faucet readiness (countdown / ready +
 * pools snapshot) for the ACTIVE wallet, the current campaign phase card, the
 * latest announcements, airdrop task progress and the network head block.
 * Network data is always loaded defensively (runCatching) — a failing faucet or
 * stats call only marks the content [offline][HomeUiState.Content.offline],
 * never crashes.
 */
@HiltViewModel
class HomeViewModel
    @Inject
    constructor(
        private val walletRepo: WalletRepository,
        private val campaignRepo: CampaignRepository,
        private val announcementRepo: AnnouncementRepository,
        private val faucetRepo: FaucetRepository,
        private val airdropRepo: AirdropRepository,
        private val statsRepo: StatsRepository,
        private val settingsRepo: SettingsRepository,
    ) : ViewModel() {
        private data class Live(
            // Means "a pull is in flight": refresh() flips it on synchronously
            // (before the pull coroutine is queued) and the pull clears it when
            // done. It must START false so the init pull passes the guard — a
            // pre-set true would swallow the very first pull and leave the
            // dashboard skeletonized (refreshing never cleared) forever.
            val refreshing: Boolean = false,
            val offline: Boolean = false,
            val eligibility: ClaimEligibility? = null,
        )

        /** Newest-first announcement preview for the dashboard card. */
        private data class AnnouncementPreview(
            val latest: List<Announcement>,
            val unseenCount: Int,
        )

        /** Everything around the wallet: stats, campaign, announcements, faucet. */
        private data class Surroundings(
            val stats: NetworkStats?,
            val campaign: Campaign?,
            val announcements: AnnouncementPreview,
            val faucet: FaucetStatusSnapshot?,
        )

        private data class LiveState(
            val settings: AppSettings,
            val refreshing: Boolean,
            val offline: Boolean,
            val eligibility: ClaimEligibility?,
        )

        private val live = MutableStateFlow(Live())
        private val retryTick = MutableStateFlow(0)

        /** The dashboard campaign: the active one, else the first tracked. */
        private val campaignFlow: Flow<Campaign?> =
            campaignRepo.campaigns
                .map { list -> list.firstOrNull { it.status == CampaignStatus.Active } ?: list.firstOrNull() }
                .onStart { emit(null) }

        private val announcementsPreviewFlow: Flow<AnnouncementPreview> =
            announcementRepo.announcements
                .map { list ->
                    AnnouncementPreview(
                        latest = list.take(ANNOUNCEMENT_PREVIEW_COUNT),
                        unseenCount = list.count { !it.seen },
                    )
                }.onStart { emit(AnnouncementPreview(latest = emptyList(), unseenCount = 0)) }

        private val surroundingsFlow: Flow<Surroundings> =
            combine(
                statsRepo.cached.onStart { emit(null) },
                campaignFlow,
                announcementsPreviewFlow,
                faucetRepo.status,
            ) { stats, campaign, announcements, faucet ->
                Surroundings(stats = stats, campaign = campaign, announcements = announcements, faucet = faucet)
            }

        private val liveStateFlow: Flow<LiveState> =
            combine(settingsRepo.settings.onStart { emit(AppSettings()) }, live) { settings, liveState ->
                LiveState(
                    settings = settings,
                    refreshing = liveState.refreshing,
                    offline = liveState.offline,
                    eligibility = liveState.eligibility,
                )
            }

        @OptIn(ExperimentalCoroutinesApi::class)
        val uiState: StateFlow<HomeUiState> =
            retryTick
                .flatMapLatest<Int, HomeUiState> {
                    // Explicit supertype so the terminal .catch can emit the
                    // Error state (retry re-arms because the catch lives inside
                    // the flatMapLatest transform).
                    val content: Flow<HomeUiState> =
                        combine(
                            walletRepo.activeAccount,
                            airdropRepo.taskWithProgress(),
                            surroundingsFlow,
                            liveStateFlow,
                        ) { account, tasks, surroundings, liveState ->
                            HomeUiState.Content(
                                account = account,
                                tasksDone = tasks.count { it.second.done },
                                tasksTotal = tasks.size,
                                snapshotDaysLeft = Formatters.daysUntil(Formatters.snapshotTargetEpochMs),
                                faucet = surroundings.faucet,
                                faucetSummary = surroundings.faucet?.let(::describeFaucet).orEmpty(),
                                claimEligibility = if (account == null) null else liveState.eligibility,
                                campaign = surroundings.campaign,
                                announcements = surroundings.announcements.latest,
                                unseenAnnouncements = surroundings.announcements.unseenCount,
                                headBlock = surroundings.stats?.headBlock,
                                offline = liveState.offline,
                                refreshing = liveState.refreshing,
                                firstRunDone = liveState.settings.firstRunDone,
                            )
                        }
                    content.catch { emit(HomeUiState.Error("Could not load your FL dashboard. ${it.message ?: ""}".trim())) }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState.Loading)

        init {
            refresh()
            observeActiveAccount()
        }

        /**
         * Keeps the claim readiness in sync whenever the active wallet changes.
         * A broken wallet stream must never crash the dashboard — it only
         * degrades the readiness estimate to null until the next Retry.
         */
        private fun observeActiveAccount() {
            viewModelScope.launch {
                try {
                    walletRepo.activeAccount
                        .map { account -> account?.id }
                        .distinctUntilChanged()
                        .collectLatest { accountId ->
                            if (accountId == null) {
                                live.update { state -> state.copy(eligibility = null) }
                            } else {
                                runCatching { faucetRepo.claimEligibility(accountId) }
                                    .onSuccess { eligibility -> live.update { state -> state.copy(eligibility = eligibility) } }
                                    .onFailure { live.update { state -> state.copy(eligibility = null) } }
                            }
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    live.update { state -> state.copy(eligibility = null) }
                }
            }
        }

        /**
         * Refreshes the active account balance, faucet pools + claim readiness and
         * the network stats. Also serves as the retry action for the Error state.
         * Guarded — a second call while a pull is in flight is a no-op. The
         * in-flight flag flips ON synchronously (so a call right after init is
         * already guarded) and is ALWAYS cleared when the pull settles — even if
         * the pull itself throws (a broken wallet stream, for example) — so the
         * Error screen's Retry can never be swallowed by a stuck refreshing flag.
         */
        fun refresh() {
            if (live.value.refreshing) return
            retryTick.value = retryTick.value + 1
            live.update { it.copy(refreshing = true) }
            viewModelScope.launch {
                var offline = false
                try {
                    val account = walletRepo.activeAccount.firstOrNull()
                    if (account != null) {
                        runCatching { walletRepo.refreshBalance(account.id) }.onFailure { offline = true }
                        runCatching { faucetRepo.claimEligibility(account.id) }
                            .onSuccess { eligibility -> live.update { state -> state.copy(eligibility = eligibility) } }
                            .onFailure { offline = true }
                    }
                    runCatching { faucetRepo.refreshStatus() }.onFailure { offline = true }
                    runCatching { statsRepo.refresh() }.onFailure { offline = true }
                    live.update { it.copy(offline = offline) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The pull itself blew up: keep the dashboard honest
                    // (offline) and let the finally below release the in-flight
                    // flag so the Error screen's Retry fires a real pull again.
                    live.update { it.copy(offline = true) }
                } finally {
                    live.update { it.copy(refreshing = false) }
                }
            }
        }

        private fun describeFaucet(faucet: FaucetStatusSnapshot): String {
            val minSpend = Formatters.formatFlop(faucet.minimumRefillSpendFlop.toString())
            val refill = Formatters.formatFlop(faucet.refillFlop.toString())
            val cap = Formatters.formatFlop(faucet.rolling24hCapFlop.toString())
            return "Spend $minSpend FLOP on real inference to unlock $refill FLOP refills, " +
                "capped at $cap FLOP per 24 hours."
        }

        companion object {
            /** Number of announcements shown in the dashboard preview card. */
            const val ANNOUNCEMENT_PREVIEW_COUNT: Int = 3
        }
    }
