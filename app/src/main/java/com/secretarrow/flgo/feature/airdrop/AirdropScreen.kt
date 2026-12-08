package com.secretarrow.flgo.feature.airdrop

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.secretarrow.flgo.core.data.db.ActivityEventEntity
import com.secretarrow.flgo.core.data.model.Announcement
import com.secretarrow.flgo.core.data.model.AnnouncementSource
import com.secretarrow.flgo.core.data.model.Campaign
import com.secretarrow.flgo.core.data.model.CampaignPhase
import com.secretarrow.flgo.core.data.model.CampaignStatus
import com.secretarrow.flgo.core.data.model.ClaimOutcomeKind
import com.secretarrow.flgo.core.data.model.ClaimRecord
import com.secretarrow.flgo.core.data.model.TaskCategory
import com.secretarrow.flgo.core.data.model.TaskDifficulty
import com.secretarrow.flgo.core.data.repo.ActivityKinds
import com.secretarrow.flgo.core.designsystem.BannerSeverity
import com.secretarrow.flgo.core.designsystem.EmptyState
import com.secretarrow.flgo.core.designsystem.ErrorState
import com.secretarrow.flgo.core.designsystem.FlButton
import com.secretarrow.flgo.core.designsystem.FlTextButton
import com.secretarrow.flgo.core.designsystem.InlineBanner
import com.secretarrow.flgo.core.designsystem.LoadingState
import com.secretarrow.flgo.core.designsystem.LocalFlExtraColors
import com.secretarrow.flgo.core.designsystem.ProgressRing
import com.secretarrow.flgo.core.util.Formatters
import com.secretarrow.flgo.nav.Nav

/**
 * Honest notice rendered with every UNSCORED campaign phase (binding copy):
 * activity earns nothing until the announced activation block.
 */
private const val UNSCORED_NOTICE =
    "Current phase: unscored opening — activity earns no vouchers until the announced " +
        "activation block (first eligible block 448,897)"

/** Honest eligibility statement (binding copy, never a reward promise). */
private const val ELIGIBILITY_NOTICE =
    "The testnet is currently UNSCORED. Eligibility rules and conversion ratios are not " +
        "published yet; this app never promises rewards."

/** Honest referral note (binding copy). */
private const val REFERRAL_NOTE =
    "There is no official referral program live yet; creator sign-up is announced for " +
        "later. Treat any 'FLOP points/referral' offer as a scam."

/**
 * Explorer deep-link prefix for granted claim transactions (testnet.flopscan.io,
 * subscan-style /extrinsic/ path — the same explorer the account detail uses).
 */
private const val EXPLORER_TX_URL = "https://testnet.flopscan.io/extrinsic/"

/** Airdrop Participation Center: campaigns, checklist, eligibility, announcements, rewards. */
@Composable
fun AirdropScreen(nav: Nav) {
    val viewModel: AirdropViewModel = hiltViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    when (val s = state) {
        AirdropUiState.Loading -> LoadingState(label = "Loading the participation center…")
        is AirdropUiState.Error -> ErrorState(message = s.message, onRetry = viewModel::retry)
        is AirdropUiState.Content ->
            AirdropContent(
                state = s,
                nav = nav,
                onFilter = viewModel::setFilter,
                onToggle = viewModel::toggleTask,
                onCampaignFocus = viewModel::focusCampaign,
                onAnnouncementTap = { announcement ->
                    viewModel.markAnnouncementSeen(announcement)
                    announcement.url?.let(nav::openExternal)
                },
                onMarkAllRead = viewModel::markAllAnnouncementsSeen,
                onRefresh = viewModel::refresh,
            )
    }
}

/**
 * Every row of the participation center, derived in one place so the LazyColumn
 * item keys and the campaign-focus scroll share a single source of truth.
 */
private sealed interface AirdropRow {
    data object Campaigns : AirdropRow

    data object AiNote : AirdropRow

    data object Progress : AirdropRow

    data object NoWallet : AirdropRow

    data object Filters : AirdropRow

    data object EmptyTasks : AirdropRow

    data class SectionHeaderRow(
        val section: AirdropCategorySection,
    ) : AirdropRow

    data class TaskRow(
        val item: AirdropTaskItem,
        val highlighted: Boolean,
    ) : AirdropRow

    data object Eligibility : AirdropRow

    data object Announcements : AirdropRow

    data object Rewards : AirdropRow

    data object Referral : AirdropRow

    data object Rules : AirdropRow

    data object Cta : AirdropRow
}

private fun airdropRows(state: AirdropUiState.Content): List<AirdropRow> =
    buildList {
        add(AirdropRow.Campaigns)
        if (state.aiNote != null) add(AirdropRow.AiNote)
        add(AirdropRow.Progress)
        if (!state.hasWallet) add(AirdropRow.NoWallet)
        add(AirdropRow.Filters)
        if (state.sections.isEmpty()) {
            add(AirdropRow.EmptyTasks)
        } else {
            state.sections.forEach { section ->
                add(AirdropRow.SectionHeaderRow(section))
                section.items.forEach { item ->
                    add(AirdropRow.TaskRow(item = item, highlighted = item.task.id in state.highlightedTaskIds))
                }
            }
        }
        add(AirdropRow.Eligibility)
        add(AirdropRow.Announcements)
        add(AirdropRow.Rewards)
        add(AirdropRow.Referral)
        add(AirdropRow.Rules)
        add(AirdropRow.Cta)
    }

private fun rowKey(row: AirdropRow): String =
    when (row) {
        AirdropRow.Campaigns -> "campaigns"
        AirdropRow.AiNote -> "ai-note"
        AirdropRow.Progress -> "progress"
        AirdropRow.NoWallet -> "no-wallet"
        AirdropRow.Filters -> "filters"
        AirdropRow.EmptyTasks -> "empty"
        is AirdropRow.SectionHeaderRow -> "header_${row.section.category.name}"
        is AirdropRow.TaskRow -> row.item.task.id
        AirdropRow.Eligibility -> "eligibility"
        AirdropRow.Announcements -> "announcements"
        AirdropRow.Rewards -> "rewards"
        AirdropRow.Referral -> "referral"
        AirdropRow.Rules -> "rules"
        AirdropRow.Cta -> "cta"
    }

private fun rowContentType(row: AirdropRow): String =
    when (row) {
        AirdropRow.Campaigns -> "campaigns"
        AirdropRow.AiNote -> "ai-note"
        AirdropRow.Progress -> "progress"
        AirdropRow.NoWallet -> "banner"
        AirdropRow.Filters -> "filters"
        AirdropRow.EmptyTasks -> "empty"
        is AirdropRow.SectionHeaderRow -> "section-header"
        is AirdropRow.TaskRow -> "task"
        AirdropRow.Eligibility -> "eligibility"
        AirdropRow.Announcements -> "announcements"
        AirdropRow.Rewards -> "rewards"
        AirdropRow.Referral -> "referral"
        AirdropRow.Rules -> "rules"
        AirdropRow.Cta -> "cta"
    }

@Composable
private fun AirdropContent(
    state: AirdropUiState.Content,
    nav: Nav,
    onFilter: (TaskCategory?) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onCampaignFocus: (Campaign) -> Unit,
    onAnnouncementTap: (Announcement) -> Unit,
    onMarkAllRead: () -> Unit,
    onRefresh: () -> Unit,
) {
    val listState = rememberLazyListState()
    val rows = remember(state) { airdropRows(state) }
    // Tapping a campaign highlights its checklist tasks and scrolls to the first one.
    LaunchedEffect(state.highlightedTaskIds) {
        if (state.highlightedTaskIds.isNotEmpty()) {
            val index =
                rows.indexOfFirst { row ->
                    row is AirdropRow.TaskRow && row.item.task.id in state.highlightedTaskIds
                }
            if (index >= 0) listState.animateScrollToItem(index)
        }
    }
    LazyColumn(
        state = listState,
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("airdrop_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(
            items = rows,
            key = { row -> rowKey(row) },
            contentType = { row -> rowContentType(row) },
        ) { row ->
            when (row) {
                AirdropRow.Campaigns ->
                    CampaignsSection(
                        campaigns = state.campaigns,
                        refreshing = state.refreshing,
                        onFocus = onCampaignFocus,
                        onOpenSource = nav::openExternal,
                    )
                AirdropRow.AiNote -> AiNoteCard(note = state.aiNote.orEmpty(), noteAt = state.aiNoteAt)
                AirdropRow.Progress -> ProgressHeader(state = state)
                AirdropRow.NoWallet ->
                    InlineBanner(
                        text = "Create a testnet wallet to start completing tasks.",
                        severity = BannerSeverity.Info,
                        action = { FlTextButton(text = "Create wallet", onClick = { nav.openCreateWallet() }) },
                    )
                AirdropRow.Filters ->
                    Row(
                        modifier =
                            Modifier
                                .horizontalScroll(rememberScrollState())
                                .testTag("airdrop_filters"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = state.selectedFilter == null,
                            onClick = { onFilter(null) },
                            label = { Text(text = "All") },
                        )
                        TaskCategory.entries.forEach { category ->
                            FilterChip(
                                selected = state.selectedFilter == category,
                                onClick = { onFilter(category) },
                                label = { Text(text = category.name) },
                            )
                        }
                    }
                AirdropRow.EmptyTasks ->
                    EmptyState(
                        title = "No tasks here",
                        body = "Switch filters or check back later — new tasks are added as the airdrop evolves.",
                    )
                is AirdropRow.SectionHeaderRow ->
                    SectionTitle(
                        title = row.section.category.name,
                        subtitle = "${row.section.items.count { it.done }} of ${row.section.items.size} done",
                    )
                is AirdropRow.TaskRow ->
                    TaskCard(
                        item = row.item,
                        highlighted = row.highlighted,
                        onToggle = { done -> onToggle(row.item.task.id, done) },
                        nav = nav,
                    )
                AirdropRow.Eligibility ->
                    EligibilityCard(
                        eligibility = state.eligibility,
                        doneCount = state.doneCount,
                        totalCount = state.totalCount,
                    )
                AirdropRow.Announcements ->
                    AnnouncementsCard(
                        announcements = state.announcements,
                        unseenCount = state.unseenAnnouncementCount,
                        refreshing = state.refreshing,
                        onAnnouncementTap = onAnnouncementTap,
                        onMarkAllRead = onMarkAllRead,
                        onRefresh = onRefresh,
                    )
                AirdropRow.Rewards ->
                    RewardsCard(claims = state.rewardClaims, activity = state.recentActivity, onOpenTx = nav::openExternal)
                AirdropRow.Referral -> ReferralNoteCard()
                AirdropRow.Rules -> RulesCard(rules = state.rules)
                AirdropRow.Cta ->
                    FlButton(
                        text = "Open full guide",
                        onClick = { nav.openGuide() },
                        modifier = Modifier.fillMaxWidth(),
                    )
            }
        }
    }
}

@Composable
private fun SectionTitle(
    title: String,
    subtitle: String,
) {
    Column(
        modifier = Modifier.padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FlCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .padding(16.dp),
    ) {
        content()
    }
}

@Composable
private fun CampaignsSection(
    campaigns: List<Campaign>,
    refreshing: Boolean,
    onFocus: (Campaign) -> Unit,
    onOpenSource: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(title = "Campaigns", subtitle = "Official phases — estimates are labeled")
        when {
            campaigns.isEmpty() && refreshing -> SkeletonCard()
            campaigns.isEmpty() ->
                FlCard {
                    Text(
                        text = "No campaigns published yet — tracked campaigns from the official docs land here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            else ->
                campaigns.forEach { campaign ->
                    CampaignCard(campaign = campaign, onFocus = onFocus, onOpenSource = onOpenSource)
                }
        }
    }
}

@Composable
private fun CampaignCard(
    campaign: Campaign,
    onFocus: (Campaign) -> Unit,
    onOpenSource: (String) -> Unit,
) {
    FlCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = campaign.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusChip(status = campaign.status)
                PhaseBadge(phase = campaign.phase)
            }
            if (campaign.phase == CampaignPhase.Unscored) {
                InlineBanner(text = UNSCORED_NOTICE, severity = BannerSeverity.Warning)
            }
            Text(
                text = campaign.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            campaign.rewardSummary?.let { reward ->
                Text(
                    text = "Rewards: $reward",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (campaign.keyDates.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    campaign.keyDates.forEach { date ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = date.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (campaign.estimate) {
                                EstimateTag()
                            }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FlTextButton(text = "Open source", onClick = { onOpenSource(campaign.sourceUrl) })
                if (campaign.checklistTaskIds.isNotEmpty()) {
                    FlTextButton(
                        text = "View checklist (${campaign.checklistTaskIds.size})",
                        onClick = { onFocus(campaign) },
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusChip(status: CampaignStatus) {
    val color =
        when (status) {
            CampaignStatus.Active -> MaterialTheme.colorScheme.tertiary
            CampaignStatus.Upcoming -> MaterialTheme.colorScheme.secondary
            CampaignStatus.Completed -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    Text(
        text = status.name,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier =
            Modifier
                .background(color.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun PhaseBadge(phase: CampaignPhase) {
    val extra = LocalFlExtraColors.current
    val color =
        when (phase) {
            CampaignPhase.Unscored -> extra.warning
            CampaignPhase.Scored -> MaterialTheme.colorScheme.primary
            CampaignPhase.Completed -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    Text(
        text = "PHASE: ${phaseLabel(phase)}",
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier =
            Modifier
                .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

private fun phaseLabel(phase: CampaignPhase): String =
    when (phase) {
        CampaignPhase.Unscored -> "unscored opening"
        CampaignPhase.Scored -> "scored vouchers"
        CampaignPhase.Completed -> "completed"
    }

@Composable
private fun EstimateTag() {
    Text(
        text = "estimate",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
            Modifier
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun AiNoteCard(
    note: String,
    noteAt: Long?,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.tertiaryContainer, RoundedCornerShape(18.dp))
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "AI opportunity insight",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
        Text(
            text = note,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
        noteAt?.let {
            Text(
                text = Formatters.formatRelativeTime(it),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

@Composable
private fun ProgressHeader(state: AirdropUiState.Content) {
    FlCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                val fraction = if (state.totalCount == 0) 0f else state.doneCount.toFloat() / state.totalCount
                ProgressRing(fraction = fraction, modifier = Modifier.size(64.dp))
                Text(
                    text = "${state.doneCount}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Airdrop progress",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${state.doneCount} of ${state.totalCount} tasks done",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        LinearProgressIndicator(
            progress = { if (state.totalCount == 0) 0f else state.doneCount.toFloat() / state.totalCount },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun EligibilityCard(
    eligibility: EligibilityPanel,
    doneCount: Int,
    totalCount: Int,
) {
    FlCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Eligibility",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Local, honest view — nothing is scored on-chain yet",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!eligibility.hasWallet) {
                Text(
                    text = "Create a wallet to track your task, claim and spend activity.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = "Tasks complete: $doneCount of $totalCount (${eligibility.taskCompletionPercent}%)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text =
                        "Faucet claims: ${eligibility.claimCount} · " +
                            "${Formatters.formatFlop(eligibility.lifetimeGrantedFlop.toString())} FLOP granted lifetime",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = refillReadinessLine(eligibility.refillEligible),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            InlineBanner(text = ELIGIBILITY_NOTICE, severity = BannerSeverity.Warning)
        }
    }
}

private fun refillReadinessLine(refillEligible: Boolean?): String =
    when (refillEligible) {
        true -> "Spend detected: refill pool ready for this wallet."
        false -> "Spend detected: none yet — settled inference spend of at least 0.5 FLOP unlocks the 10 FLOP refill pool."
        null -> "Spend detection: not established yet — run one inference session to establish it."
    }

@Composable
private fun AnnouncementsCard(
    announcements: List<Announcement>,
    unseenCount: Int,
    refreshing: Boolean,
    onAnnouncementTap: (Announcement) -> Unit,
    onMarkAllRead: () -> Unit,
    onRefresh: () -> Unit,
) {
    FlCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Announcements",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Docs, releases and faucet events",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (unseenCount > 0) {
                    Text(
                        text = "$unseenCount new",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier =
                            Modifier
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    FlTextButton(text = "Mark all read", onClick = onMarkAllRead)
                }
                IconButton(onClick = onRefresh) {
                    if (refreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh faucet status and announcements",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            when {
                announcements.isEmpty() && refreshing -> SkeletonLines(lines = 3)
                announcements.isEmpty() ->
                    Text(
                        text = "No announcements yet — new docs changes, releases and faucet events land here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                else ->
                    announcements.forEachIndexed { index, announcement ->
                        AnnouncementRow(announcement = announcement, onTap = onAnnouncementTap)
                        if (index < announcements.lastIndex) {
                            RowDivider()
                        }
                    }
            }
        }
    }
}

@Composable
private fun AnnouncementRow(
    announcement: Announcement,
    onTap: (Announcement) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { onTap(announcement) }
                .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SourceChip(source = announcement.source)
            if (!announcement.seen) {
                Box(
                    modifier =
                        Modifier
                            .size(8.dp)
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = Formatters.formatRelativeTime(announcement.publishedAtEpochMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = announcement.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = announcement.summary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SourceChip(source: AnnouncementSource) {
    val color =
        when (source) {
            AnnouncementSource.DOCS -> MaterialTheme.colorScheme.primary
            AnnouncementSource.RELEASES -> MaterialTheme.colorScheme.secondary
            AnnouncementSource.FAUCET -> MaterialTheme.colorScheme.tertiary
        }
    Text(
        text = source.name,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier =
            Modifier
                .background(color.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun RowDivider() {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    )
}

@Composable
private fun RewardsCard(
    claims: List<ClaimRecord>,
    activity: List<ActivityEventEntity>,
    onOpenTx: (String) -> Unit,
) {
    FlCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Reward history",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Granted faucet claims and device activity",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (claims.isEmpty() && activity.isEmpty()) {
                Text(
                    text = "Nothing recorded yet — claims and activity from this device appear here.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            claims.forEach { claim -> ClaimRow(claim = claim, onOpenTx = onOpenTx) }
            if (activity.isNotEmpty()) {
                RowDivider()
                activity.forEach { event -> ActivityRow(event = event) }
            }
            InlineBanner(
                text = "There is no official reward API yet — amounts shown are testnet faucet grants, not allocations.",
                severity = BannerSeverity.Info,
            )
        }
    }
}

@Composable
private fun ClaimRow(
    claim: ClaimRecord,
    onOpenTx: (String) -> Unit,
) {
    val amountLabel =
        when (claim.kind) {
            ClaimOutcomeKind.Granted ->
                "+${Formatters.formatFlop((claim.amountFlop ?: 0L).toString())} FLOP"
            ClaimOutcomeKind.Refused -> "Refused"
            ClaimOutcomeKind.Unknown -> "Unconfirmed"
            ClaimOutcomeKind.RequiresWeb -> "Web claim required"
        }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = amountLabel,
            style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
            color =
                if (claim.kind == ClaimOutcomeKind.Granted) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            modifier = Modifier.width(132.dp),
        )
        Text(
            text = claim.kind.name,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = Formatters.formatRelativeTime(claim.requestedAtEpochMs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        claim.txHash?.let { hash ->
            FlTextButton(text = "tx ${hash.take(8)}…", onClick = { onOpenTx(EXPLORER_TX_URL + hash) })
        }
    }
}

@Composable
private fun ActivityRow(event: ActivityEventEntity) {
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = "${activityLabel(event.kind)} · ${event.detail}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = Formatters.formatRelativeTime(event.occurredAt),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun activityLabel(kind: String): String =
    when (kind) {
        ActivityKinds.BALANCE_CHANGED -> "Balance changed"
        ActivityKinds.NONCE_CHANGED -> "Nonce changed"
        ActivityKinds.FAUCET_CLAIM -> "Faucet claim"
        ActivityKinds.TASK_DONE -> "Task done"
        ActivityKinds.WALLET_CREATED -> "Wallet created"
        ActivityKinds.WALLET_IMPORTED -> "Wallet imported"
        else -> kind
    }

@Composable
private fun ReferralNoteCard() {
    val extra = LocalFlExtraColors.current
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(extra.warningContainer, RoundedCornerShape(18.dp))
                .border(1.dp, extra.warning.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Referral program",
            style = MaterialTheme.typography.titleSmall,
            color = extra.onWarningContainer,
        )
        Text(
            text = REFERRAL_NOTE,
            style = MaterialTheme.typography.bodyMedium,
            color = extra.onWarningContainer,
        )
    }
}

@Composable
private fun RulesCard(rules: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(
            title = "Rules & anti-abuse",
            subtitle = "Breaking any rule disqualifies the allocation",
        )
        rules.forEach { rule ->
            InlineBanner(text = rule, severity = BannerSeverity.Warning)
        }
    }
}

@Composable
private fun TaskCard(
    item: AirdropTaskItem,
    highlighted: Boolean,
    onToggle: (Boolean) -> Unit,
    nav: Nav,
) {
    val borderColor by animateColorAsState(
        targetValue =
            if (highlighted) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        label = "taskBorder",
    )
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                .border(
                    1.dp,
                    if (highlighted) borderColor.copy(alpha = 0.8f) else borderColor,
                    RoundedCornerShape(18.dp),
                )
                .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Checkbox(
                checked = item.done,
                onCheckedChange = onToggle,
                modifier = Modifier.testTag("task_done_${item.task.id}"),
            )
            Column(
                modifier = Modifier.padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = item.task.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = item.task.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val detail = item.task.detail
        if (!detail.isNullOrBlank()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DifficultyBadge(difficulty = item.task.difficulty)
            Text(
                text = "",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
            )
            item.task.links.forEach { link ->
                FlTextButton(text = link.label, onClick = { nav.openExternal(link.url) })
            }
        }
    }
}

@Composable
private fun DifficultyBadge(difficulty: TaskDifficulty) {
    val extra = LocalFlExtraColors.current
    val color =
        when (difficulty) {
            TaskDifficulty.Easy -> MaterialTheme.colorScheme.tertiary
            TaskDifficulty.Medium -> extra.warning
            TaskDifficulty.Hard -> MaterialTheme.colorScheme.error
        }
    Text(
        text = difficulty.name,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier =
            Modifier
                .background(color.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** Pulsing placeholder lines for async sections (announcements, campaigns). */
@Composable
private fun SkeletonLines(
    lines: Int,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.12f,
        animationSpec = infiniteRepeatable(animationSpec = tween(durationMillis = 900), repeatMode = RepeatMode.Reverse),
        label = "skeletonAlpha",
    )
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        repeat(lines) { index ->
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth(if (index == lines - 1) 0.6f else 1f)
                        .height(14.dp)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha),
                            RoundedCornerShape(7.dp),
                        ),
            )
        }
    }
}

@Composable
private fun SkeletonCard() {
    FlCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SkeletonLines(lines = 3)
        }
    }
}
