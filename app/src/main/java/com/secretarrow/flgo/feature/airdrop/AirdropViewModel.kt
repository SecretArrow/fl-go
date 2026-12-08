package com.secretarrow.flgo.feature.airdrop

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.secretarrow.flgo.core.data.db.ActivityEventEntity
import com.secretarrow.flgo.core.data.model.AirdropTask
import com.secretarrow.flgo.core.data.model.Announcement
import com.secretarrow.flgo.core.data.model.Campaign
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.ClaimRecord
import com.secretarrow.flgo.core.data.model.TaskCategory
import com.secretarrow.flgo.core.data.model.TaskState
import com.secretarrow.flgo.core.data.model.WalletAccount
import com.secretarrow.flgo.core.data.repo.ActivityRepository
import com.secretarrow.flgo.core.data.repo.AirdropRepository
import com.secretarrow.flgo.core.data.repo.AnnouncementRepository
import com.secretarrow.flgo.core.data.repo.CampaignRepository
import com.secretarrow.flgo.core.data.repo.FaucetRepository
import com.secretarrow.flgo.core.data.repo.WalletRepository
import com.secretarrow.flgo.core.util.Formatters
import com.secretarrow.flgo.work.AiNoteStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One task combined with its done state. */
data class AirdropTaskItem(
    val task: AirdropTask,
    val done: Boolean,
)

/** One category with its (filter-applied) tasks. */
data class AirdropCategorySection(
    val category: TaskCategory,
    val items: List<AirdropTaskItem>,
)

/** Honest, local eligibility snapshot for the active wallet (never a reward promise). */
data class EligibilityPanel(
    val hasWallet: Boolean,
    val taskCompletionPercent: Int,
    /** Claim records with a Granted outcome for the active wallet. */
    val faucetClaimCount: Int,
    /** Sum of Granted amounts for the active wallet (FLOP). */
    val grantedFlopTotal: Long,
    /** Lifetime claim count cached on the wallet row (falls back to the local log). */
    val claimCount: Int,
    /** Lifetime granted FLOP cached on the wallet row (falls back to the local log). */
    val lifetimeGrantedFlop: Long,
    /** Spend detection from the wallet claim state; null = not established yet. */
    val refillEligible: Boolean?,
)

/** Airdrop tab UI state (Loading / Content / Error with retry). */
sealed interface AirdropUiState {
    data object Loading : AirdropUiState

    data class Content(
        val campaigns: List<Campaign>,
        val highlightedTaskIds: Set<String>,
        val sections: List<AirdropCategorySection>,
        val selectedFilter: TaskCategory?,
        val doneCount: Int,
        val totalCount: Int,
        val hasWallet: Boolean,
        val rules: List<String>,
        val aiNote: String? = null,
        val aiNoteAt: Long? = null,
        val announcements: List<Announcement> = emptyList(),
        val unseenAnnouncementCount: Int = 0,
        val eligibility: EligibilityPanel =
            EligibilityPanel(
                hasWallet = false,
                taskCompletionPercent = 0,
                faucetClaimCount = 0,
                grantedFlopTotal = 0,
                claimCount = 0,
                lifetimeGrantedFlop = 0,
                refillEligible = null,
            ),
        val rewardClaims: List<ClaimRecord> = emptyList(),
        val recentActivity: List<ActivityEventEntity> = emptyList(),
        val refreshing: Boolean = false,
        val refreshError: String? = null,
    ) : AirdropUiState

    data class Error(
        val message: String,
    ) : AirdropUiState
}

/**
 * Airdrop Participation Center: tracked campaigns (phase badges), the personalized
 * checklist with progress, ecosystem announcements with seen-state, the honest
 * local eligibility panel, reward history and the anti-abuse rules. Network data
 * (faucet status, announcements) is loaded defensively — a failing refresh only
 * surfaces as [AirdropUiState.Content.refreshError], never a dead screen. A failed
 * checklist write reverts its optimistic toggle and surfaces the same banner.
 */
@HiltViewModel
class AirdropViewModel
    @Inject
    constructor(
        private val airdropRepo: AirdropRepository,
        private val campaignRepo: CampaignRepository,
        private val announcementRepo: AnnouncementRepository,
        private val faucetRepo: FaucetRepository,
        private val walletRepo: WalletRepository,
        private val activityRepo: ActivityRepository,
        private val dataStore: DataStore<Preferences>,
    ) : ViewModel() {
        private data class Checklist(
            val sections: List<AirdropCategorySection>,
            val doneCount: Int,
            val totalCount: Int,
            val selectedFilter: TaskCategory?,
            val highlightedTaskIds: Set<String>,
        )

        private data class ActiveWallet(
            val account: WalletAccount?,
            val claims: List<ClaimRecord>,
        )

        private data class Context(
            val refreshing: Boolean,
            val refreshError: String?,
            val aiNote: String?,
            val aiNoteAt: Long?,
            val recentActivity: List<ActivityEventEntity>,
        )

        private data class RefreshState(
            val refreshing: Boolean = false,
            val error: String? = null,
        )

        private val filter = MutableStateFlow<TaskCategory?>(null)
        private val pending = MutableStateFlow<Map<String, TaskState>>(emptyMap())
        private val highlightedTaskIds = MutableStateFlow<Set<String>>(emptySet())
        private val seenOverlay = MutableStateFlow<Set<String>>(emptySet())
        private val refreshState = MutableStateFlow(RefreshState())
        private val retryTick = MutableStateFlow(0)
        private val aiNote = MutableStateFlow<Pair<String, Long>?>(null)

        init {
            viewModelScope.launch {
                runCatching { AiNoteStore.read(dataStore) }.onSuccess { aiNote.value = it }
            }
            refresh()
        }

        /** Checklist data: tasks + progress + filter + campaign focus, pre-combined. */
        private val checklistFlow: Flow<Checklist> =
            combine(
                airdropRepo.tasks,
                airdropRepo.progress,
                filter,
                pending,
                highlightedTaskIds,
            ) { catalog, progress, selected, pendingOverlay, highlight ->
                val effective =
                    if (pendingOverlay.isEmpty()) {
                        progress
                    } else {
                        progress.toMutableMap().apply {
                            pendingOverlay.forEach { (id, pendingState) ->
                                if (progress[id]?.done != pendingState.done) put(id, pendingState)
                            }
                        }
                    }
                Checklist(
                    sections =
                        TaskCategory.entries
                            .filter { category -> selected == null || category == selected }
                            .mapNotNull { category ->
                                catalog
                                    .filter { it.category == category }
                                    .takeIf { it.isNotEmpty() }
                                    ?.let { tasks ->
                                        AirdropCategorySection(
                                            category = category,
                                            items = tasks.map { AirdropTaskItem(task = it, done = effective[it.id]?.done ?: false) },
                                        )
                                    }
                            },
                    doneCount = catalog.count { effective[it.id]?.done == true },
                    totalCount = catalog.size,
                    selectedFilter = selected,
                    highlightedTaskIds = highlight,
                )
            }

        /**
         * Announcements with a session-scoped per-item seen overlay applied, so
         * tapping one item marks exactly that item (the repository currently only
         * offers a mark-all API; "Mark all read" persists through it).
         */
        private val announcementsFlow: Flow<List<Announcement>> =
            combine(announcementRepo.announcements, seenOverlay) { list, seen ->
                list.map { announcement ->
                    if (announcement.id in seen) announcement.copy(seen = true) else announcement
                }
            }

        /** The active wallet together with its claim history (eligibility + rewards). */
        @OptIn(ExperimentalCoroutinesApi::class)
        private val activeWalletFlow: Flow<ActiveWallet> =
            walletRepo.activeAccount.flatMapLatest { account ->
                if (account == null) {
                    flowOf(ActiveWallet(account = null, claims = emptyList()))
                } else {
                    faucetRepo
                        .claimsFor(account.id)
                        .catch { emit(emptyList()) }
                        .map { claims -> ActiveWallet(account = account, claims = claims) }
                }
            }

        /** Refresh/ai-note context plus the recent activity log. */
        private val contextFlow: Flow<Context> =
            combine(refreshState, aiNote, activityRepo.recent) { refresh, note, activity ->
                Context(
                    refreshing = refresh.refreshing,
                    refreshError = refresh.error,
                    aiNote = note?.first,
                    aiNoteAt = note?.second,
                    recentActivity = activity,
                )
            }

        @OptIn(ExperimentalCoroutinesApi::class)
        val uiState: StateFlow<AirdropUiState> =
            retryTick
                .flatMapLatest<Int, AirdropUiState> {
                    // Explicit supertype so the terminal .catch can emit the
                    // Error state (retry re-arms because the catch lives inside
                    // the flatMapLatest transform).
                    val content: Flow<AirdropUiState> =
                        combine(
                            checklistFlow,
                            campaignRepo.campaigns,
                            announcementsFlow,
                            activeWalletFlow,
                            contextFlow,
                        ) { checklist, campaigns, announcements, wallet, context ->
                            val granted = wallet.claims.filter { it.kind == ClaimOutcomeKind.Granted }
                            val claimState = wallet.account?.claimState
                            AirdropUiState.Content(
                                campaigns = campaigns,
                                highlightedTaskIds = checklist.highlightedTaskIds,
                                sections = checklist.sections,
                                selectedFilter = checklist.selectedFilter,
                                doneCount = checklist.doneCount,
                                totalCount = checklist.totalCount,
                                hasWallet = wallet.account != null,
                                rules = ANTI_ABUSE_RULES,
                                aiNote = context.aiNote,
                                aiNoteAt = context.aiNoteAt,
                                announcements = announcements,
                                unseenAnnouncementCount = announcements.count { !it.seen },
                                eligibility =
                                    EligibilityPanel(
                                        hasWallet = wallet.account != null,
                                        taskCompletionPercent =
                                            if (checklist.totalCount == 0) {
                                                0
                                            } else {
                                                checklist.doneCount * 100 / checklist.totalCount
                                            },
                                        faucetClaimCount = granted.size,
                                        grantedFlopTotal = granted.sumOf { it.amountFlop ?: 0L },
                                        claimCount = claimState?.claimCount ?: granted.size,
                                        lifetimeGrantedFlop = claimState?.lifetimeGrantedFlop ?: granted.sumOf { it.amountFlop ?: 0L },
                                        refillEligible = claimState?.refillEligible,
                                    ),
                                rewardClaims = wallet.claims.take(REWARD_HISTORY_LIMIT),
                                recentActivity = context.recentActivity.take(ACTIVITY_LIMIT),
                                refreshing = context.refreshing,
                                refreshError = context.refreshError,
                            )
                        }
                    content.catch { emit(AirdropUiState.Error("Could not load the participation center. ${it.message ?: ""}".trim())) }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AirdropUiState.Loading)

        /** null selects every category; switching filters clears the campaign focus. */
        fun setFilter(category: TaskCategory?) {
            filter.value = category
            highlightedTaskIds.value = emptySet()
        }

        /**
         * Marks a task done/undone. The UI reflects it immediately through the
         * [pending] overlay while the repository write lands in DataStore. A
         * failed write reverts the optimistic toggle and surfaces the inline
         * [AirdropUiState.Content.refreshError] banner — the checkbox never
         * silently lies about the persisted state.
         */
        fun toggleTask(
            taskId: String,
            done: Boolean,
        ) {
            pending.value =
                pending.value +
                (
                    taskId to
                        TaskState(
                            taskId = taskId,
                            done = done,
                            doneAtEpochMs = if (done) Formatters.epochOfNow() else null,
                        )
                )
            viewModelScope.launch {
                try {
                    airdropRepo.setDone(taskId, done)
                    if (refreshState.value.error == TASK_UPDATE_ERROR) {
                        // A successful write means the store is reachable again:
                        // clear the stale task-failure banner (a refresh banner is
                        // left for its own Retry/Dismiss).
                        refreshState.value = refreshState.value.copy(error = null)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    refreshState.value = refreshState.value.copy(error = TASK_UPDATE_ERROR)
                } finally {
                    pending.value = pending.value - taskId
                }
            }
        }

        /** Clears the inline refresh / task-write error (the banner's Dismiss action). */
        fun dismissRefreshError() {
            refreshState.value = refreshState.value.copy(error = null)
        }

        /** Focuses a campaign's checklist: shows every category and highlights its tasks. */
        fun focusCampaign(campaign: Campaign) {
            filter.value = null
            highlightedTaskIds.value = campaign.checklistTaskIds.toSet()
        }

        /** Marks a single announcement as seen (session overlay until persisted). */
        fun markAnnouncementSeen(announcement: Announcement) {
            if (!announcement.seen) {
                seenOverlay.value = seenOverlay.value + announcement.id
            }
        }

        /** Persists the seen-state of every announcement through the repository. */
        fun markAllAnnouncementsSeen() {
            seenOverlay.value = emptySet()
            viewModelScope.launch {
                runCatching { announcementRepo.markSeen() }
            }
        }

        /**
         * Pulls the faucet status and detects new announcements. Guarded — a second
         * call while one pull is in flight is a no-op.
         */
        fun refresh() {
            if (refreshState.value.refreshing) return
            refreshState.value = RefreshState(refreshing = true)
            viewModelScope.launch {
                val faucetError = runCatching { faucetRepo.refreshStatus() }.exceptionOrNull()
                val announcementError = runCatching { announcementRepo.refresh() }.exceptionOrNull()
                val cause = faucetError ?: announcementError
                refreshState.value =
                    RefreshState(
                        refreshing = false,
                        error = cause?.let { "Couldn't refresh — ${it.message ?: "network error"}." },
                    )
            }
        }

        /** Re-collects the underlying flows (retry action for the Error state). */
        fun retry() {
            retryTick.value = retryTick.value + 1
        }

        companion object {
            /** Inline-banner message when a checklist write fails (offline or store error). */
            const val TASK_UPDATE_ERROR: String = "Could not update the task — you may be offline."

            /** Anti-abuse rules that must always be shown with the task list. */
            val ANTI_ABUSE_RULES: List<String> =
                listOf(
                    "Self-mining is banned — Agent vouchers come from genuine inference, not from mining to wallets you control.",
                    "Wash-spending is not credited — circular or simulated transactions never count toward voucher eligibility.",
                    "Wallet splitting is not allowed — spreading one identity across multiple wallets to farm vouchers disqualifies the entire allocation.",
                    "Refill mechanics: at least 0.5 FLOP of settled inference spend unlocks a 10 FLOP refill, capped at 10 FLOP per 24 hours (86400s cooldown).",
                )

            /** Newest claim records rendered in the reward history section. */
            const val REWARD_HISTORY_LIMIT: Int = 5

            /** Newest activity events rendered in the reward history section. */
            const val ACTIVITY_LIMIT: Int = 4
        }
    }
